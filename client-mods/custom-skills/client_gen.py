"""Non-destructive client PAK staging, installation, and rollback for custom skills."""
from __future__ import annotations

from collections import Counter, defaultdict
import copy
import hashlib
import json
import os
import re
import xml.etree.ElementTree as ET
import zlib
from pathlib import Path

from anim_compiler import (
    infer_hitpoint_time,
    load_cgf_skeleton,
    load_donor_caf,
    retarget_aion2_to_caf,
    verify_compiled_caf,
)
from dds_util import make_item_icon_dds_pair, make_skill_icon_dds_pair, tint_particle_dds
from pak_ops import (
    DEFAULT_CLIENT,
    PROTECTED,
    ROOT,
    binary_xml,
    encode_binary_xml,
    get_pak_infos,
    patch_pak,
    read_pak,
    rebuild_items_icon_index,
    sha,
    update_items_icon_index,
)
from server_gen import (
    ITEM_CLASS_TAGS,
    PLAYER_CLASSES,
    RESERVED_RANGES,
    ROMAN_RANKS,
    SkillPackage,
    WEAPON_REQUIRED_CLIENT_TAGS,
    is_custom_motion,
    resolve_classes,
)
from vfx_compiler import FxcFile, NamelistIndex, PrtFile, clone_fxc_library, clone_prt_library

CLIENT_SKILL_SUBTYPE = {
    "ATTACK": "Attack",
    "BUFF": "Buff",
    "DEBUFF": "Debuff",
    "HEAL": "Heal",
    "CHANT": "Chant",
    "SUMMON": "Summon",
    "NONE": "None",
}

CLIENT_FIRST_TARGET = {
    "TARGET": "Target",
    "TARGETORME": "TargetorMe",
    "ME": "Me",
    "MYPARTY": "MyParty",
    "POINT": "Point",
}

CLIENT_TARGET_RELATION = {
    "ENEMY": "Enemy",
    "FRIEND": "Friend",
    "MYPARTY": "MyParty",
    "ALL": "All",
}

CLIENT_TARGET_TYPE = {
    "ONLYONE": "OnlyOne",
    "AREA": "Area",
    "PARTY": "Party",
}

CLIENT_RACE_LEARN = {
    "ALL": "All",
    "ELYOS": "PC_LIGHT",
    "ASMODIANS": "PC_DARK",
}

CLIENT_RACE_ITEM = {
    "ALL": "pc_light pc_dark",
    "ELYOS": "pc_light",
    "ASMODIANS": "pc_dark",
}


def _sub(parent: ET.Element, tag: str, text: object) -> ET.Element:
    el = ET.SubElement(parent, tag)
    el.text = str(text)
    return el


def _client_skill_name(pkg: SkillPackage, rank: dict) -> str:
    return f"AF_{pkg.data['group']}_G{int(rank.get('rank', 1))}"


def _client_icon_name(pkg: SkillPackage, rank: dict) -> str:
    icon_spec = rank.get("icon") or pkg.data.get("icon") or ""
    if str(icon_spec).startswith("reuse:"):
        return str(icon_spec)[len("reuse:") :]
    return f"LIVE_AF_{pkg.slug}_G{int(rank.get('rank', 1))}"


def _vfx_fx_refs(pkg: SkillPackage, rank: dict) -> dict[str, str]:
    """Resolve fire_fx / ammo_fx / hit_fx / hit_fx_ex1 / cast_fx / status_fx / trail_tex strings for a skill rank."""
    vfx = pkg.data.get("vfx") or {}
    rank_vfx = rank.get("vfx") or {}
    merged = {**vfx, **rank_vfx}
    refs: dict[str, str] = {}
    stem = merged.get("fxc_stem")
    if stem:
        if merged.get("fire_fx_suffix"):
            refs["fire_fx"] = f"{stem}.{merged['fire_fx_suffix']}"
        if merged.get("ammo_fx_suffix"):
            refs["ammo_fx"] = f"{stem}.{merged['ammo_fx_suffix']}"
        if merged.get("hit_fx_suffix"):
            refs["hit_fx"] = f"{stem}.{merged['hit_fx_suffix']}"
        if merged.get("hit_fx_ex1_suffix"):
            refs["hit_fx_ex1"] = f"{stem}.{merged['hit_fx_ex1_suffix']}"
        if merged.get("cast_fx_suffix"):
            refs["cast_fx"] = f"{stem}.{merged['cast_fx_suffix']}"
    for k in (
        "fire_fx", "fire_fx_bone", "ammo_fx", "ammo_bone", "hit_fx", "hit_fx_bone", "hit_fx_ex1",
        "cast_fx", "cast_fx_bone", "interval_hit_fx", "interval_hit_fx_bone", "status_fx", "trail_tex",
    ):
        if merged.get(k):
            refs[k] = str(merged[k])
    return refs


def _build_motion_case_map(cs_root: ET.Element) -> dict[str, str]:
    """Build lowercase -> most frequent canonical <motion_name> map from base client_skills."""
    counts: dict[str, Counter[str]] = defaultdict(Counter)
    for e in cs_root:
        mn = (e.findtext("motion_name") or "").strip()
        if mn:
            counts[mn.lower()][mn] += 1
    return {lower: ctr.most_common(1)[0][0] for lower, ctr in counts.items()}


def _emit_effect_common(
    el: ET.Element,
    pfx: str,
    eff: dict,
    *,
    default_remain: bool = False,
    allow_checktime: bool = False,
) -> None:
    if eff.get("noresist"):
        _sub(el, f"{pfx}_noresist", 1)
    if allow_checktime and eff.get("checktime") is not None:
        _sub(el, f"{pfx}_checktime", eff["checktime"])
    if eff.get("duration2") is not None or eff.get("duration1") is not None or default_remain:
        _sub(el, f"{pfx}_remain1", eff.get("duration1", 0))
        _sub(el, f"{pfx}_remain2", eff.get("duration2", 0))
    if eff.get("randomtime") is not None:
        _sub(el, f"{pfx}_randomtime", eff["randomtime"])
    if eff.get("effectid") is not None:
        _sub(el, f"{pfx}_effectid", eff["effectid"])
    _sub(el, f"{pfx}_target_type", "Target_Only")
    if eff.get("preeffect"):
        _sub(el, f"{pfx}_cond_preeffect", f"e{eff['preeffect']}")
        _sub(el, f"{pfx}_cond_preeffect_prob1", 0)
        _sub(el, f"{pfx}_cond_preeffect_prob2", eff.get("preeffect_prob", 100))


def _build_client_skill_element(
    pkg: SkillPackage,
    rank: dict,
    motion_case_map: dict[str, str] | None = None,
) -> ET.Element:
    d = pkg.data
    rnum = int(rank.get("rank", 1))
    group = str(d["group"])
    sub_type = str(d.get("sub_type", "ATTACK")).upper()
    stype = str(d.get("skill_type", "PHYSICAL")).upper()
    tgt = d.get("target") or {}
    motion = d.get("motion") or {}

    el = ET.Element("skill_base_client")
    _sub(el, "id", rank["skill_id"])
    _sub(el, "name", _client_skill_name(pkg, rank))
    _sub(el, "desc", f"STR_SKILLN_{group}")
    _sub(el, "desc_long", f"STR_SKILLN_{group}_DESC")
    if d.get("abnormal_description"):
        _sub(el, "desc_abnormal", f"STR_SKILLN_{group}_Abnormal")

    tag_map = {"ATTACK": "STR_SKILLTAG_Attack", "BUFF": "STR_SKILLTAG_Buff", "DEBUFF": "STR_SKILLTAG_Debuff", "HEAL": "STR_SKILLTAG_Heal"}
    _sub(el, "skill_tag", d.get("skill_tag", tag_map.get(sub_type, "STR_SKILLTAG_Attack")))
    _sub(el, "type", "Magical" if stype == "MAGICAL" else "Physical")
    _sub(el, "sub_type", CLIENT_SKILL_SUBTYPE.get(sub_type, "Attack"))
    _sub(el, "skill_category", d.get("client_skill_category", "SKILLCTG_NONE"))
    _sub(el, "ultra_skill", 0)
    _sub(el, "ultra_transfer", 0)

    chain = d.get("chain")
    if chain and chain.get("category"):
        _sub(el, "chain_category_name", chain["category"])
        if chain.get("selfcount"):
            _sub(el, "self_chain_count", chain["selfcount"])
    _sub(el, "chain_category_level", rnum)
    _sub(el, "skill_group_name", group)
    if chain and chain.get("time"):
        _sub(el, "chain_time", chain["time"])
    _sub(el, "skillicon_name", _client_icon_name(pkg, rank))
    _sub(el, "delay_id", d["cooldown_id"])
    _sub(el, "activation_attribute", str(d.get("activation", "ACTIVE")).title())

    mp = int(rank.get("mp", 0))
    if mp:
        _sub(el, "cost_parameter", "MP")
        if rank.get("mp_delta") is not None:
            _sub(el, "cost_end_lv", rank["mp_delta"])
        _sub(el, "cost_end", mp)

    weapons = d.get("weapon") or []
    if isinstance(weapons, str):
        weapons = [weapons]
    uses_bow = any(w.upper() == "BOW" for w in weapons)
    if uses_bow:
        _sub(el, "use_arrow_count", 1)

    tslot = str(d.get("tslot", "NONE")).upper()
    _sub(el, "target_slot", tslot.title() if tslot != "NONE" else "None")
    _sub(el, "target_stop", 1 if sub_type == "BUFF" else 0)
    _sub(el, "hostile_type", str(d.get("hostile_type", "DIRECT" if sub_type == "ATTACK" else "INDIRECT")).title())
    for w in weapons:
        ctag = WEAPON_REQUIRED_CLIENT_TAGS.get(w.upper())
        if ctag:
            _sub(el, ctag, 1)

    _sub(el, "delay_type", 0)
    cooldown_tenths = int(rank.get("cooldown", d.get("cooldown", 100)))
    _sub(el, "delay_time", cooldown_tenths * 100)
    _sub(el, "first_target", CLIENT_FIRST_TARGET.get(str(tgt.get("first_target", "TARGET")).upper(), "Target"))
    _sub(el, "first_target_valid_distance", tgt.get("range", 0 if tgt.get("awr") else 20))
    if tgt.get("maxcount"):
        _sub(el, "target_maxcount", tgt["maxcount"])
    _sub(el, "target_range", CLIENT_TARGET_TYPE.get(str(tgt.get("type", "ONLYONE")).upper(), "OnlyOne"))
    if str(tgt.get("type", "")).upper() == "AREA" and str(tgt.get("first_target", "TARGET")).upper() == "TARGET":
        _sub(el, "target_range_area_type", tgt.get("area_type", "FireBall"))
        if tgt.get("effective_range") is not None:
            _sub(el, "target_range_opt1", tgt["effective_range"])
        _sub(el, "target_range_opt3", tgt.get("effective_altitude", 4))
    _sub(el, "target_species_restriction", "All")
    _sub(el, "target_relation_restriction", CLIENT_TARGET_RELATION.get(str(tgt.get("relation", "ENEMY")).upper(), "Enemy"))
    _sub(el, "cancel_rate", d.get("cancel_rate", 20))
    _sub(el, "obstacle", 4)
    _sub(el, "add_wpn_range", 1 if tgt.get("awr") else 0)

    cast_dur = int(rank.get("cast_duration", d.get("cast_duration", 0)))
    if cast_dur > 0:
        _sub(el, "casting_delay", cast_dur)
    if d.get("move_casting", True):
        _sub(el, "move_casting", 1)
    if motion.get("instant_skill"):
        _sub(el, "instant_skill", 1)

    _sub(el, "auto_attack", "attack" if sub_type in ("ATTACK", "DEBUFF") else "maintain")
    _sub(el, "peace_skill", 0 if sub_type in ("ATTACK", "DEBUFF") else 1)
    m_raw = str(motion["name"]).strip()
    m_client = motion.get("client_name") or (motion_case_map or {}).get(m_raw.lower()) or m_raw.capitalize()
    _sub(el, "motion_name", m_client)
    if motion.get("speed") is not None:
        _sub(el, "motion_play_speed", motion["speed"])
    _sub(el, "show_weapon", 1)

    fx = _vfx_fx_refs(pkg, rank)
    vfx_cfg = {**(d.get("vfx") or {}), **(rank.get("vfx") or {})}
    ammo_fx_type = int(vfx_cfg.get("ammo_fx_type", d.get("ammo_fx_type", 0)))
    if "cast_fx" in fx:
        _sub(el, "cast_fx", fx["cast_fx"])
        _sub(el, "cast_fx_bone", fx.get("cast_fx_bone", "foot"))
    if "fire_fx" in fx:
        _sub(el, "fire_fx", fx["fire_fx"])
        _sub(el, "fire_fx_bone", fx.get("fire_fx_bone", "bip01 r finger11"))
    if "ammo_fx" in fx:
        _sub(el, "ammo_bone", fx.get("ammo_bone", "bip01 r finger11"))
        if uses_bow:
            _sub(el, "use_arrow", 1)
        _sub(el, "ammo_fx", fx["ammo_fx"])
        _sub(el, "ammo_speed", d.get("ammospeed", 40))
        _sub(el, "ammo_fx_type", ammo_fx_type)
    if "hit_fx" in fx:
        _sub(el, "hit_fx", fx["hit_fx"])
        _sub(el, "hit_fx_bone", fx.get("hit_fx_bone", "FX_Hit_fix"))
    if "hit_fx_ex1" in fx:
        _sub(el, "hit_fx_ex1", fx["hit_fx_ex1"])
    hfao = vfx_cfg.get("hit_fx_attacker_oriented")
    if hfao is None and "ammo_fx" in fx and ammo_fx_type == 0 and sub_type == "ATTACK":
        hfao = 1
    if hfao:
        _sub(el, "hit_fx_attacker_oriented", 1 if hfao is True else int(hfao))
    if "interval_hit_fx" in fx:
        _sub(el, "interval_hit_fx", fx["interval_hit_fx"])
        _sub(el, "interval_hit_fx_bone", fx.get("interval_hit_fx_bone", "FX_HIT"))
    if "status_fx" in fx:
        _sub(el, "status_fx", fx["status_fx"])
    if "trail_tex" in fx:
        _sub(el, "trail_tex", fx["trail_tex"])

    # Populate primary effect fields for client tooltip interpolation ([%e1.SkillATK_Instant.MinDamage] etc.)
    effects = rank.get("effects") or []
    for idx, eff in enumerate(effects[:4], 1):
        pfx = f"effect{idx}"
        etype = str(eff.get("type") or eff.get("tag") or "").lower()
        if etype == "skillatk":
            _sub(el, f"{pfx}_type", "SkillATK_Instant")
            _sub(el, f"{pfx}_target_type", "Target_Only")
            _sub(el, f"{pfx}_reserved1", 0)
            _sub(el, f"{pfx}_reserved2", 0)
            _sub(el, f"{pfx}_reserved3", 0)
            _sub(el, f"{pfx}_reserved4", eff.get("value", 0))
            _sub(el, f"{pfx}_reserved5", 0)
            _sub(el, f"{pfx}_reserved6", 100)
            if eff.get("element"):
                _sub(el, f"{pfx}_reserved10", str(eff["element"]).title())
            _sub(el, f"{pfx}_reserved11", 0)
            _sub(el, f"{pfx}_reserved15", 1)
            _sub(el, f"{pfx}_critical_prob_mod2", eff.get("critprobmod2", 100))
            _sub(el, f"{pfx}_hop_type", "Damage")
        elif etype == "spellatkinstant" or (etype == "spellatk" and eff.get("checktime") is None):
            _sub(el, f"{pfx}_type", "SpellATK_Instant")
            _sub(el, f"{pfx}_target_type", "Target_Only")
            _sub(el, f"{pfx}_reserved1", 0)
            _sub(el, f"{pfx}_reserved2", eff.get("value", 0))
            _sub(el, f"{pfx}_reserved6", 0)
            if eff.get("element"):
                _sub(el, f"{pfx}_reserved10", str(eff["element"]).title())
            _sub(el, f"{pfx}_reserved11", 100)
            _sub(el, f"{pfx}_reserved12", 100)
            _sub(el, f"{pfx}_reserved15", 1)
            _sub(el, f"{pfx}_critical_prob_mod2", eff.get("critprobmod2", 100))
        elif etype == "spellatk":
            _sub(el, f"{pfx}_type", "SpellATK")
            _emit_effect_common(el, pfx, eff, allow_checktime=True)
            _sub(el, f"{pfx}_reserved8", 0)
            _sub(el, f"{pfx}_reserved9", eff.get("value", 0))
            if eff.get("element"):
                _sub(el, f"{pfx}_reserved10", str(eff["element"]).title())
        elif etype in ("statup", "statdown"):
            _sub(el, f"{pfx}_type", "StatUp" if etype == "statup" else "StatDown")
            _emit_effect_common(el, pfx, eff)
            changes = eff.get("changes") or []
            if changes:
                _sub(el, f"{pfx}_reserved1", 0)
                val = changes[0].get("value", 0)
                _sub(el, f"{pfx}_reserved2", abs(int(val)) if etype == "statdown" else val)
                if etype == "statdown" and str(changes[0].get("func", "")).upper() == "PERCENT":
                    _sub(el, f"{pfx}_reserved6", 1)
            if eff.get("element"):
                _sub(el, f"{pfx}_reserved10", str(eff["element"]).title())
        elif etype == "bleed":
            _sub(el, f"{pfx}_type", "Bleed")
            _emit_effect_common(el, pfx, eff, allow_checktime=True)
            _sub(el, f"{pfx}_reserved1", 0)
            _sub(el, f"{pfx}_reserved2", eff.get("value", 0))
            if eff.get("element"):
                _sub(el, f"{pfx}_reserved10", str(eff["element"]).title())
        elif etype == "poison":
            _sub(el, f"{pfx}_type", "Poison")
            _emit_effect_common(el, pfx, eff, allow_checktime=True)
            _sub(el, f"{pfx}_reserved8", 0)
            _sub(el, f"{pfx}_reserved9", eff.get("value", 0))
            if eff.get("element"):
                _sub(el, f"{pfx}_reserved10", str(eff["element"]).title())
        elif etype == "deboostheal":
            _sub(el, f"{pfx}_type", "DeboostHealAmount")
            _emit_effect_common(el, pfx, eff)
            _sub(el, f"{pfx}_reserved1", 0)
            changes = eff.get("changes") or []
            val = abs(int(changes[0].get("value", 60))) if changes else int(eff.get("value", 60))
            _sub(el, f"{pfx}_reserved2", val)
        elif etype in ("stun", "stumble", "spin", "root", "snare", "slow"):
            client_type = {
                "stun": "Stun",
                "stumble": "Stumble",
                "spin": "Spin",
                "root": "Root",
                "snare": "Snare",
                "slow": "Slow",
            }[etype]
            _sub(el, f"{pfx}_type", client_type)
            _emit_effect_common(el, pfx, eff)
            changes = eff.get("changes") or []
            if etype in ("snare", "slow", "root", "stumble"):
                val = changes[0].get("value", eff.get("value", 50 if etype != "root" else 100)) if changes else eff.get("value", 50 if etype != "root" else 100)
                if etype in ("snare", "slow"):
                    _sub(el, f"{pfx}_reserved1", 0)
                    _sub(el, f"{pfx}_reserved2", abs(int(val)) if etype == "snare" else val)
                    _sub(el, f"{pfx}_reserved6", 1)
                else:
                    _sub(el, f"{pfx}_reserved2", val)
            if eff.get("element"):
                _sub(el, f"{pfx}_reserved10", str(eff["element"]).title())
        elif etype == "shield":
            _sub(el, f"{pfx}_type", "Shield")
            _emit_effect_common(el, pfx, eff)
            _sub(el, f"{pfx}_reserved1", 0)
            _sub(el, f"{pfx}_reserved2", eff.get("hitvalue", 50))
            _sub(el, f"{pfx}_reserved6", 1 if eff.get("percent", True) else 0)
            _sub(el, f"{pfx}_reserved7", 0)
            _sub(el, f"{pfx}_reserved8", eff.get("value", 0))
        elif etype in ("healinstant", "heal", "mphealinstant", "mpheal"):
            is_mp = etype.startswith("mp")
            instant = etype.endswith("instant") or eff.get("checktime") is None
            ctype = ("MPHeal_Instant" if instant else "MPHeal") if is_mp else ("Heal_Instant" if instant else "Heal")
            _sub(el, f"{pfx}_type", ctype)
            if instant:
                if eff.get("noresist", True):
                    _sub(el, f"{pfx}_noresist", 1)
                _sub(el, f"{pfx}_target_type", "Target_Only")
                _sub(el, f"{pfx}_reserved2", eff.get("value", 0))
                _sub(el, f"{pfx}_reserved6", 0)
                _sub(el, f"{pfx}_reserved10", str(eff.get("element", "water")).lower())
            else:
                _emit_effect_common(el, pfx, eff, allow_checktime=True)
                _sub(el, f"{pfx}_reserved8", 0)
                _sub(el, f"{pfx}_reserved9", eff.get("value", 0))

    for extra_tag, extra_val in (d.get("client_extra") or {}).items():
        _sub(el, extra_tag, extra_val)

    return el


def _build_client_item_element(pkg: SkillPackage, rank: dict) -> ET.Element:
    d = pkg.data
    acq = d.get("acquisition", "autolearn")
    item = rank["item"]
    rnum = int(rank.get("rank", 1))
    min_lvl = int(rank["min_level"])
    classes = resolve_classes(d)
    race = str(d.get("race", "ALL")).upper()

    el = ET.Element("client_item")
    _sub(el, "id", item["item_id"])
    if acq == "stigma":
        cname = f"AF_STIGMA_{pkg.slug}_g{rnum}"
        str_name = f"STR_AF_STIGMA_{pkg.slug.upper()}_G{rnum}"
        default_icon = item.get("icon_name", "Icon_Item_Enhanced_Stigma01")
    else:
        cname = f"af_skillbook_{pkg.slug}_g{rnum}"
        str_name = f"STR_AF_SKILLBOOK_{pkg.slug.upper()}_G{rnum}"
        default_icon = item.get("icon_name", "icon_item_Skillbook_r01")

    icon_spec = item.get("icon")
    if icon_spec and not str(icon_spec).startswith("reuse:"):
        icon_name = f"icon_item_af_{pkg.slug}_g{rnum}"
    elif icon_spec and str(icon_spec).startswith("reuse:"):
        icon_name = str(icon_spec)[len("reuse:") :]
    else:
        icon_name = default_icon

    _sub(el, "name", cname)
    _sub(el, "desc", str_name)
    _sub(el, "desc_long", f"{str_name}_DESC")
    _sub(el, "item_type", "normal")
    if acq != "stigma":
        _sub(el, "skill_to_learn", _client_skill_name(pkg, rank))
    _sub(el, "icon_name", icon_name)
    _sub(el, "price", item.get("price", 5000))

    if acq != "stigma":
        _sub(el, "activation_mode", "Both")
        _sub(el, "activation_count", 1)
        _sub(el, "breakdown", 1)
        _sub(el, "activate_target", "standalone")
        _sub(el, "use_delay_type_id", 51)
        _sub(el, "use_delay", 0)

    _sub(el, "max_stack_count", 1)
    _sub(el, "equipment_slots", "none")
    _sub(el, "quality", str(item.get("quality", "legend" if acq == "stigma" else "rare")).lower())
    _sub(el, "level", min_lvl)
    _sub(el, "lore", "FALSE")
    _sub(el, "can_exchange", "TRUE")
    _sub(el, "can_sell_to_npc", "TRUE")
    _sub(el, "can_deposit_to_character_warehouse", "TRUE")
    _sub(el, "can_deposit_to_account_warehouse", "TRUE")
    _sub(el, "can_deposit_to_guild_warehouse", "FALSE")
    _sub(el, "breakable", "TRUE")
    _sub(el, "soul_bind", "FALSE")
    _sub(el, "remove_when_logout", "FALSE")
    _sub(el, "quest", 0)
    _sub(el, "gender_permitted", "all")

    allowed_tags = {str(PLAYER_CLASSES[c]["item_tag"]) for c in classes}
    for tag in ITEM_CLASS_TAGS:
        _sub(el, tag, min_lvl if tag in allowed_tags else 0)

    if acq == "stigma":
        _sub(el, "no_enchant", "TRUE")
        _sub(el, "stigma_type", item.get("stigma_type", "Enhanced1"))
        _sub(el, "gain_skill_group1", d["group"])
        _sub(el, "motion_name", "Enchant")
        _sub(el, "ui_sound_type", "Sounds/item/item_gen_mineral")
    else:
        _sub(el, "bonus_apply", "inventory")
        _sub(el, "motion_name", "useup")
        _sub(el, "use_fx", "sys_useitem.fire_potion.fire")
        _sub(el, "use_fx_bone", "Bip01 Spine1")
        _sub(el, "ui_sound_type", "Sounds/item/item_pap_skill")

    _sub(el, "cash_item", 0)
    _sub(el, "can_split", "FALSE")
    _sub(el, "item_drop_permitted", "FALSE")
    _sub(el, "oversea_only", 0)
    _sub(el, "race_permitted", CLIENT_RACE_ITEM.get(race, "pc_light pc_dark"))
    return el


def _validate_donor_fxc_suffixes(
    vfx: dict,
    donor_fxc: FxcFile,
    pkg_slug: str,
    donor_fxc_stem: str,
) -> list[str]:
    """Verify configured FXC suffixes exist in donor_fxc and return any error messages."""
    record_names_ci = {r.name.lower() for r in donor_fxc.records if r.name}
    groups = [
        r.name for r in donor_fxc.records
        if not r.prt_ref and not r.bone and "." in r.name
    ]
    errors: list[str] = []
    for key in ("fire_fx_suffix", "ammo_fx_suffix", "hit_fx_suffix", "hit_fx_ex1_suffix", "cast_fx_suffix"):
        suffix = vfx.get(key)
        if not suffix:
            continue
        expected = f"{donor_fxc_stem}.{suffix}".lower()
        if expected not in record_names_ci:
            errors.append(
                f"[{pkg_slug}] VFX {key}={suffix!r} missing in {donor_fxc_stem}.fxc "
                f"(available groups: {groups})"
            )
    return errors


ALL_CAL_WEAPONS = (
    "1gun", "1hand", "2gun", "2hand", "2weapon", "book", "bow", "cannon",
    "dagger", "harp", "hth", "keyblade", "mace", "noweapon", "orb", "polearm", "staff",
)
MELEE_CAL_WEAPONS = ("2hand", "1hand", "2weapon", "dagger", "mace", "polearm", "staff", "noweapon", "hth")
CAL_BLOCK_START = "// BEGIN CUSTOM SKILLS FORGE"
CAL_BLOCK_END = "// END CUSTOM SKILLS FORGE"


def _cal_weapons_for_package(pkg: SkillPackage) -> tuple[str, ...]:
    weapons = [str(w).upper() for w in (pkg.data.get("weapon") or [])]
    if weapons == ["BOW"]:
        return ("bow",)
    if not weapons:
        return ALL_CAL_WEAPONS
    if "BOW" not in weapons:
        return MELEE_CAL_WEAPONS
    return ALL_CAL_WEAPONS


def _load_or_export_a2_anim(sess: object | None, asset_vpath: str, cache_dir: Path) -> dict:
    safe_name = asset_vpath.replace("/", "__").replace(":", "_") + ".json"
    cached = cache_dir / safe_name
    if cached.is_file():
        return json.loads(cached.read_text(encoding="utf-8"))
    local_app = os.environ.get("LOCALAPPDATA")
    if local_app:
        shared_cached = Path(local_app) / "AionCustomSkills" / "anim_cache" / safe_name
        if shared_cached.is_file():
            return json.loads(shared_cached.read_text(encoding="utf-8"))
    if sess is None:
        raise FileNotFoundError(f"Cached Aion 2 animation JSON missing and UexSession unavailable: {cached}")
    sess.export_anim(asset_vpath, cached)  # type: ignore[attr-defined]
    return json.loads(cached.read_text(encoding="utf-8"))


def _compile_custom_animations(
    packages: list[SkillPackage],
    client_dir: Path,
    anim_cache_dir: Path,
) -> tuple[dict[str, dict[str, bytes]], dict[str, dict]]:
    """Compile verified LF/LM .caf bytes + timing metadata for all packages with custom Aion 2 motions."""
    custom_pkgs = [p for p in packages if is_custom_motion(p.data.get("motion") or {})]
    if not custom_pkgs:
        return {}, {}

    from aion2_source import UexSession, load_local_paths  # lazy import to avoid config requirement when unused

    paths = load_local_paths()
    use_uex = bool(paths.get("uex_exe") and paths.get("uex_config"))
    cgf_cache = {pc: load_cgf_skeleton(client_dir, pc) for pc in ("lf", "lm")}
    donor_cache: dict[tuple[str, str], object] = {}

    def _get_donor(pc: str, cal_key: str):
        k = (pc, cal_key.lower())
        if k not in donor_cache:
            donor_cache[k] = load_donor_caf(client_dir, pc, cal_key)
        return donor_cache[k]

    caf_additions: dict[str, dict[str, bytes]] = {
        "objects/pc/lf/animation/Animation_Animations_000.pak": {},
        "objects/pc/lm/animation/Animation_Animations_000.pak": {},
    }
    compiled_specs: dict[str, dict] = {}

    anim_cache_dir.mkdir(parents=True, exist_ok=True)
    compiled_caf_dir = anim_cache_dir / "compiled_caf_v2"
    compiled_caf_dir.mkdir(parents=True, exist_ok=True)

    ctx = UexSession(paths["uex_exe"], paths["uex_config"], paths.get("uex_profile", "aion2")) if use_uex else None
    try:
        sess = ctx.__enter__() if ctx is not None else None
        for pkg in custom_pkgs:
            mot = pkg.data["motion"]
            client_name = str(mot["client_name"])
            mname_low = client_name.lower()
            if mname_low in compiled_specs:
                continue

            donor_motion = str(mot.get("donor_motion") or "HackATK")
            donor_wpn = str(mot.get("donor_weapon") or "1hand")
            explicit_hp = mot.get("hitpoint_time")
            weapons_cal = _cal_weapons_for_package(pkg)

            gender_assets = {
                "lf": {
                    "cfire": mot.get("aion2_female") or mot.get("aion2_male"),
                    "xfire": mot.get("aion2_fly_female") or mot.get("aion2_female") or mot.get("aion2_male"),
                },
                "lm": {
                    "cfire": mot.get("aion2_male") or mot.get("aion2_female"),
                    "xfire": mot.get("aion2_fly_male") or mot.get("aion2_male") or mot.get("aion2_female"),
                },
            }

            durations: dict[str, float] = {}
            inferred_hps: dict[str, float] = {}
            max_dur = float(mot["max_duration"]) if mot.get("max_duration") is not None else None
            for pc in ("lf", "lm"):
                cgf = cgf_cache[pc]
                pak_rel = f"objects/pc/{pc}/animation/Animation_Animations_000.pak"
                pfx = pc.upper()
                for mode in ("cfire", "xfire"):
                    asset_vpath = gender_assets[pc][mode]
                    donor_key = f"{mode}_{donor_wpn}_{donor_motion}_001"
                    try:
                        donor = _get_donor(pc, donor_key)
                    except KeyError:
                        fallback_w = "bow" if donor_wpn == "bow" else ("orb" if donor_wpn in ("book", "mace", "orb") else "1hand")
                        fallback_m = "ThroughShot" if fallback_w == "bow" else ("NormalFire" if fallback_w == "orb" else "HackATK")
                        donor_key = f"{mode}_{fallback_w}_{fallback_m}_001"
                        donor = _get_donor(pc, donor_key)

                    is_fly = mode == "xfire" and bool(mot.get("aion2_fly_female") or mot.get("aion2_fly_male"))
                    cache_sig = f"{asset_vpath}|{pc}|{mode}|{donor_key}|{is_fly}|{max_dur}|{explicit_hp}"
                    ckey = hashlib.sha256(cache_sig.encode("utf-8")).hexdigest()[:32]
                    c_caf_path = compiled_caf_dir / f"{ckey}.caf"
                    c_meta_path = compiled_caf_dir / f"{ckey}.json"

                    if c_caf_path.is_file() and c_meta_path.is_file():
                        caf_bytes = c_caf_path.read_bytes()
                        c_meta = json.loads(c_meta_path.read_text(encoding="utf-8"))
                        dur_val = float(c_meta["duration"])
                        hp_val = float(c_meta["hp_val"])
                    else:
                        a2_doc = _load_or_export_a2_anim(sess, str(asset_vpath), anim_cache_dir)
                        hp_val = infer_hitpoint_time(a2_doc, float(explicit_hp) if explicit_hp is not None else None)
                        caf_bytes, meta = retarget_aion2_to_caf(
                            a2_doc, cgf, donor, is_flying=is_fly, max_duration=max_dur
                        )  # type: ignore[arg-type]
                        verify_compiled_caf(
                            caf_bytes,
                            cgf,
                            a2_doc,
                            meta["sample_times"],
                            hp_val,
                            donor=donor,
                            is_flying=is_fly,
                            ue_world_pos=meta.get("ue_world_pos"),
                        )
                        dur_val = float(meta["duration"])
                        c_caf_path.write_bytes(caf_bytes)
                        c_meta_path.write_text(
                            json.dumps({"duration": dur_val, "hp_val": float(hp_val)}),
                            encoding="utf-8",
                        )

                    caf_fname = f"{pfx}_{mode}_{client_name}_001.caf"
                    caf_additions[pak_rel][caf_fname] = caf_bytes
                    durations[f"{pc}_{mode}"] = dur_val
                    inferred_hps[f"{pc}_{mode}"] = hp_val

            cast_assets = {
                "lf": mot.get("aion2_cast_female") or mot.get("aion2_cast_male"),
                "lm": mot.get("aion2_cast_male") or mot.get("aion2_cast_female"),
            }
            has_custom_cast = bool(cast_assets["lf"] or cast_assets["lm"])
            cast_durations: dict[str, float] = {}
            if has_custom_cast:
                for pc in ("lf", "lm"):
                    cgf = cgf_cache[pc]
                    pak_rel = f"objects/pc/{pc}/animation/Animation_Animations_000.pak"
                    pfx = pc.upper()
                    c_asset = cast_assets[pc]
                    cdonor_key = f"ccast_{donor_wpn}_{donor_motion}_001"
                    try:
                        cdonor = _get_donor(pc, cdonor_key)
                    except KeyError:
                        cdonor_key = f"cfire_{donor_wpn}_{donor_motion}_001"
                        try:
                            cdonor = _get_donor(pc, cdonor_key)
                        except KeyError:
                            cdonor_key = f"{pfx}_cidle_001_loop.caf"
                            cdonor = _get_donor(pc, cdonor_key)

                    csig = f"{c_asset}|{pc}|ccast|{cdonor_key}|False|1.5|0.5"
                    ckey = hashlib.sha256(csig.encode("utf-8")).hexdigest()[:32]
                    c_caf_path = compiled_caf_dir / f"{ckey}.caf"
                    c_meta_path = compiled_caf_dir / f"{ckey}.json"
                    if c_caf_path.is_file() and c_meta_path.is_file():
                        ccaf_bytes = c_caf_path.read_bytes()
                        c_meta = json.loads(c_meta_path.read_text(encoding="utf-8"))
                        cdur_val = float(c_meta["duration"])
                    else:
                        a2_cdoc = _load_or_export_a2_anim(sess, str(c_asset), anim_cache_dir)
                        ccaf_bytes, cmeta = retarget_aion2_to_caf(
                            a2_cdoc, cgf, cdonor, is_flying=False, max_duration=1.5
                        )  # type: ignore[arg-type]
                        chp = min(0.5, max(0.1, float(cmeta["duration"]) * 0.4))
                        verify_compiled_caf(
                            ccaf_bytes,
                            cgf,
                            a2_cdoc,
                            cmeta["sample_times"],
                            chp,
                            donor=cdonor,
                            is_flying=False,
                            ue_world_pos=cmeta.get("ue_world_pos"),
                        )
                        cdur_val = float(cmeta["duration"])
                        c_caf_path.write_bytes(ccaf_bytes)
                        c_meta_path.write_text(
                            json.dumps({"duration": cdur_val, "hp_val": chp}),
                            encoding="utf-8",
                        )
                    caf_additions[pak_rel][f"{pfx}_ccast_{client_name}_001.caf"] = ccaf_bytes
                    cast_durations[pc] = cdur_val

            compiled_specs[mname_low] = {
                "client_name": client_name,
                "weapons_cal": weapons_cal,
                "donor_motion": donor_motion,
                "donor_weapon": donor_wpn,
                "attach_arrow": bool(mot.get("attach_arrow", False)) or ("bow" in weapons_cal and len(weapons_cal) == 1),
                "is_melee": ("bow" not in weapons_cal) and donor_wpn not in ("orb", "book", "mace"),
                "duration": float(mot.get("animation_length") or durations["lf_cfire"]),
                "fly_duration": durations["lf_xfire"],
                "hitpoint_time": float(explicit_hp if explicit_hp is not None else inferred_hps["lf_cfire"]),
                "fly_hitpoint_time": float(explicit_hp if explicit_hp is not None else inferred_hps["lf_xfire"]),
                "has_custom_cast": has_custom_cast,
                "cast_duration": cast_durations.get("lf", 1.6666667),
            }
    finally:
        if ctx is not None:
            ctx.__exit__(None, None, None)

    return caf_additions, compiled_specs


def _patch_cal_text(cal_text: str, pc: str, anim_specs: dict[str, dict]) -> str:
    """Idempotently replace Custom Skills Forge .cal block using PC\\LF or PC\\LM animation paths."""
    pattern = re.compile(
        rf"\r?\n?{re.escape(CAL_BLOCK_START)}.*?{re.escape(CAL_BLOCK_END)}\r?\n?",
        re.DOTALL,
    )
    cleaned = pattern.sub("\n", cal_text).rstrip() + "\n"

    anim_pc = "LF" if pc in ("lf", "df") else "LM"
    existing_map: dict[str, str] = {}
    for line in cleaned.splitlines():
        s = line.strip()
        if not s or s.startswith("//") or "=" not in s:
            continue
        k, v = s.split("=", 1)
        existing_map[k.strip().lower()] = v.split("//", 1)[0].strip()

    lines_out = ["", CAL_BLOCK_START]
    for spec in anim_specs.values():
        cname = spec["client_name"]
        dw = spec["donor_weapon"]
        dm = spec["donor_motion"]
        custom_cast_path = (
            f"PC\\{anim_pc}\\Animation\\{anim_pc}_ccast_{cname}_001.caf"
            if spec.get("has_custom_cast")
            else None
        )
        default_cidle = existing_map.get(f"ccast_{dw}_{dm.lower()}_001") or f"PC\\{anim_pc}\\Animation\\{anim_pc}_cidle_001_loop.caf"
        default_xidle = existing_map.get(f"xcast_{dw}_{dm.lower()}_001") or f"PC\\{anim_pc}\\Animation\\{anim_pc}_xidle_001_loop.caf"
        for wpn in spec["weapons_cal"]:
            lines_out.append(f"cfire_{wpn}_{cname}_001\t\t\t\t= PC\\{anim_pc}\\Animation\\{anim_pc}_cfire_{cname}_001.caf")
            lines_out.append(f"xfire_{wpn}_{cname}_001\t\t\t\t= PC\\{anim_pc}\\Animation\\{anim_pc}_xfire_{cname}_001.caf")
            c_idle = custom_cast_path or existing_map.get(f"ccast_{wpn}_{dm.lower()}_001") or default_cidle
            x_idle = custom_cast_path or existing_map.get(f"xcast_{wpn}_{dm.lower()}_001") or default_xidle
            lines_out.append(f"ccast_{wpn}_{cname}_001\t\t\t\t= {c_idle}")
            lines_out.append(f"xcast_{wpn}_{cname}_001\t\t\t\t= {x_idle}")
    lines_out.append(CAL_BLOCK_END)
    return cleaned + "\r\n".join(lines_out) + "\r\n"


def _build_marker_entry(
    marker_name: str,
    anim_len: float,
    hit_time: float,
    donor_el: ET.Element | None,
    *,
    attach_arrow: bool,
    is_melee: bool,
    is_cast: bool = False,
) -> ET.Element:
    if donor_el is not None:
        el = copy.deepcopy(donor_el)
    else:
        el = ET.Element("animation")
    el.set("animation_length", f"{anim_len:.7g}")
    el.set("name", marker_name)

    if is_cast:
        el[:] = [ET.Element("skillfx", {"TOOL_ParamId": "29", "when": "0"})]
        return el

    kept: list[ET.Element] = []
    has_skillfx = False
    for child in list(el):
        if child.tag in ("hitpoint", "attach", "detach"):
            continue
        if child.tag == "skillfx":
            has_skillfx = True
            child.set("when", "0")
            kept.append(child)
            continue
        if "when" in child.attrib:
            w = float(child.attrib["when"])
            child.set("when", f"{min(w, max(0.0, anim_len - 0.05)):.7g}")
        if "duration" in child.attrib:
            d = float(child.attrib["duration"])
            child.set("duration", f"{min(d, max(0.05, anim_len)):.7g}")
        kept.append(child)

    el[:] = []
    if attach_arrow:
        att_t = min(0.15, max(0.03, hit_time * 0.4))
        el.append(ET.Element("attach", {"len": "1", "to": "Rhand_bone", "TOOL_ParamId": "36", "what": "arrow", "when": f"{att_t:.7g}"}))
        el.append(ET.Element("detach", {"len": "1", "to": "Rhand_bone", "TOOL_ParamId": "113", "what": "arrow", "when": f"{hit_time:.7g}"}))
    if not has_skillfx:
        el.append(ET.Element("skillfx", {"TOOL_ParamId": "29", "when": "0"}))
    hp_attrs = {"TOOL_ParamId": "40", "when": f"{hit_time:.7g}"}
    if is_melee:
        hp_attrs["hand"] = "right"
    el.append(ET.Element("hitpoint", hp_attrs))
    for k in kept:
        el.append(k)
    return el


def _patch_animation_markers_xml(raw_xml_bytes: bytes, anim_specs: dict[str, dict]) -> bytes:
    root = binary_xml(raw_xml_bytes)
    custom_prefixes = tuple(f"_{m}_001" for m in anim_specs)

    by_name: dict[str, ET.Element] = {}
    cleaned_children: list[ET.Element] = []
    for child in root:
        nm_low = (child.attrib.get("name") or "").lower()
        if any(nm_low.endswith(sfx) for sfx in custom_prefixes) and nm_low.startswith(("cfire_", "xfire_", "ccast_", "xcast_")):
            continue
        cleaned_children.append(child)
        by_name.setdefault(nm_low, child)
    root[:] = cleaned_children

    for spec in anim_specs.values():
        cname = spec["client_name"]
        dw = spec["donor_weapon"]
        dm = spec["donor_motion"].lower()
        for wpn in spec["weapons_cal"]:
            for mode in ("cfire", "xfire"):
                alen = spec["fly_duration"] if mode == "xfire" else spec["duration"]
                ht = spec["fly_hitpoint_time"] if mode == "xfire" else spec["hitpoint_time"]
                donor_el = by_name.get(f"{mode}_{wpn}_{dm}_001") or by_name.get(f"{mode}_{dw}_{dm}_001")
                root.append(_build_marker_entry(
                    f"{mode}_{wpn}_{cname}_001",
                    alen,
                    ht,
                    donor_el,
                    attach_arrow=spec["attach_arrow"],
                    is_melee=spec["is_melee"],
                    is_cast=False,
                ))
            cast_len = float(spec.get("cast_duration") or 1.6666667)
            root.append(_build_marker_entry(
                f"ccast_{wpn}_{cname}_001", cast_len, 0.0, None, attach_arrow=False, is_melee=False, is_cast=True
            ))
            root.append(_build_marker_entry(
                f"xcast_{wpn}_{cname}_001", cast_len, 0.0, None, attach_arrow=False, is_melee=False, is_cast=True
            ))

    return encode_binary_xml(root)


def validate_client_vfx_refs(packages: list[SkillPackage], client_dir: Path = DEFAULT_CLIENT) -> list[str]:
    """Validate that every package's donor FXC and configured suffixes exist in effects_Meshes.pak."""
    vfx_pkgs = [p for p in packages if (p.data.get("vfx") or {}).get("donor_fxc")]
    if not vfx_pkgs:
        return []
    meshes_pak = client_dir / "effects/effects_Meshes.pak"
    if not meshes_pak.is_file():
        return [f"Missing client meshes archive: {meshes_pak}"]
    errors: list[str] = []
    with read_pak(meshes_pak) as mzf:
        mesh_ci = {n.lower(): n for n in mzf.namelist()}
        for pkg in vfx_pkgs:
            vfx = pkg.data["vfx"]
            donor_stem = Path(str(vfx["donor_fxc"])).stem
            donor_key = mesh_ci.get(f"fxc/{donor_stem.lower()}.fxc")
            if donor_key is None:
                errors.append(f"[{pkg.slug}] Donor FXC not found: fxc/{donor_stem}.fxc")
                continue
            donor_fxc = FxcFile.parse(mzf.read(donor_key))
            errors.extend(_validate_donor_fxc_suffixes(vfx, donor_fxc, pkg.slug, donor_stem))
    return errors


PRESERVED_PER_PKG_SLUGS = frozenset({
    "drill_dart",
    "crushing_wave",
    "pummel",
    "flash_slice",
    "griffon_arrow",
    "flame_scattershot",
    "cold_shock",
    "thunder_and_lightning",
    "resonance_crush",
})


def _custom_prt_tex_paths(slug: str, fname: str) -> tuple[str, str]:
    """Return (pak_tex_key, prt_tex_ref) guaranteed to fit CryEngine's 63-byte PrtRecord.texture field."""
    pak_key = f"custom/{slug}/{fname}"
    prt_ref = f"effects\\custom\\{slug}\\{fname}"
    if len(prt_ref.encode("ascii")) <= 63:
        return pak_key, prt_ref
    h = zlib.crc32(f"{slug}/{fname}".encode("utf-8")) & 0xFFFFFFFF
    stem = Path(fname).stem[:24]
    short_slug = slug[:12]
    compact_name = f"{stem}_{h:08x}.dds"
    return f"c/{short_slug}/{compact_name}", f"effects\\c\\{short_slug}\\{compact_name}"


def _shared_tinted_tex_paths(actual_tex_key: str, q_rgb: tuple[int, int, int] | None, color_mul: tuple[float, ...] | None) -> tuple[str, str]:
    """Return content-addressed shared (pak_tex_key, prt_tex_ref) for deduplicated tinted particle DDS textures."""
    stem = Path(actual_tex_key).stem.lower()[:20]
    h = zlib.crc32(f"{actual_tex_key.lower()}:{q_rgb}:{color_mul}".encode("utf-8")) & 0xFFFFFFFF
    fname = f"{stem}_{h:08x}.dds"
    return f"c/s/{fname}", f"effects\\c\\s\\{fname}"


def _compile_vfx_packages(
    packages: list[SkillPackage],
    client_dir: Path,
) -> tuple[dict[str, bytes], dict[str, bytes]]:
    """Compile custom FXC, PRT, namelist indexes, and tinted particle DDS files."""
    vfx_pkgs = [p for p in packages if (p.data.get("vfx") or {}).get("donor_fxc")]
    if not vfx_pkgs:
        return {}, {}

    meshes_pak = client_dir / "effects/effects_Meshes.pak"
    textures_pak = client_dir / "effects/effects_Textures.pak"
    mesh_replacements: dict[str, bytes] = {}
    mesh_additions: dict[str, bytes] = {}
    tex_additions: dict[str, bytes] = {}
    donor_raw_dds_cache: dict[str, bytes] = {}

    with read_pak(meshes_pak) as mzf, read_pak(textures_pak) as tzf:
        mesh_ci = {n.lower(): n for n in mzf.namelist()}
        tex_ci = {n.lower(): n for n in tzf.namelist()}

        fxc_index = NamelistIndex.parse_fxc(mzf.read(mesh_ci["fxc/namelist_fxc.index"]))
        prt_index = NamelistIndex.parse_prt(mzf.read(mesh_ci["prt/namelist_prt.index"]))

        for pkg in vfx_pkgs:
            vfx = pkg.data["vfx"]
            donor_fxc_stem = Path(str(vfx["donor_fxc"])).stem
            new_fxc_stem = str(vfx.get("fxc_stem") or f"FC_AF_{pkg.slug}")

            donor_fxc_key = mesh_ci.get(f"fxc/{donor_fxc_stem.lower()}.fxc")
            if donor_fxc_key is None:
                raise FileNotFoundError(f"[{pkg.slug}] Donor FXC not found: fxc/{donor_fxc_stem}.fxc")
            donor_fxc_bytes = mzf.read(donor_fxc_key)
            donor_fxc = FxcFile.parse(donor_fxc_bytes)
            suffix_errs = _validate_donor_fxc_suffixes(vfx, donor_fxc, pkg.slug, donor_fxc_stem)
            if suffix_errs:
                raise ValueError("; ".join(suffix_errs))

            # Collect all PRT stems referenced by donor FXC
            ref_prts: list[str] = []
            for rec in donor_fxc.records:
                if rec.prt_ref and "." in rec.prt_ref:
                    ps = rec.prt_ref.split(".", 1)[0]
                    if ps.lower() not in {x.lower() for x in ref_prts}:
                        ref_prts.append(ps)

            primary_donor_prt = str(vfx.get("donor_prt") or (ref_prts[0] if ref_prts else ""))
            base_new_prt = str(vfx.get("new_prt") or f"skill_AF_{pkg.slug}")
            clone_all = bool(vfx.get("clone_all_prts", True))

            prt_stem_map: dict[str, str] = {}
            extra_idx = 1
            for ps in ref_prts:
                if ps.lower() == primary_donor_prt.lower():
                    prt_stem_map[ps] = base_new_prt
                elif clone_all:
                    prt_stem_map[ps] = f"{base_new_prt}_{extra_idx}"
                    extra_idx += 1

            colorize = tuple(float(x) for x in vfx["colorize_rgb"]) if vfx.get("colorize_rgb") else None
            color_mul = tuple(float(x) for x in vfx["color_mul"]) if vfx.get("color_mul") else None
            scale_mul = float(vfx["scale_mul"]) if vfx.get("scale_mul") is not None else None
            tex_colorize = bool(vfx.get("texture_colorize", bool(colorize or color_mul)))
            explicit_tex_map = {k.lower().replace("/", "\\"): v for k, v in (vfx.get("texture_overrides") or {}).items()}
            keep_per_pkg_tex = (pkg.slug in PRESERVED_PER_PKG_SLUGS) or bool(explicit_tex_map)
            q_rgb = tuple(min(255, (int(c) // 8) * 8) for c in colorize) if colorize else None

            for old_prt_stem, new_prt_stem in prt_stem_map.items():
                donor_prt_key = mesh_ci.get(f"prt/{old_prt_stem.lower()}.prt")
                if donor_prt_key is None:
                    continue
                donor_prt_bytes = mzf.read(donor_prt_key)
                donor_prt = PrtFile.parse(donor_prt_bytes)

                texture_remap: dict[str, str] = {}
                for prec in donor_prt.records:
                    tpath = prec.texture
                    if not tpath:
                        continue
                    norm_tpath = tpath.lower().replace("/", "\\")
                    if norm_tpath in explicit_tex_map:
                        override = explicit_tex_map[norm_tpath]
                        local_tex = pkg.folder / override
                        if local_tex.is_file():
                            tex_name = local_tex.stem.lower() + ".dds"
                            pak_tex_key, prt_tex_ref = _custom_prt_tex_paths(pkg.slug, tex_name)
                            raw_in = local_tex.read_bytes()
                            tex_additions[pak_tex_key] = (
                                raw_in if raw_in[:4] == b"DDS " else tint_particle_dds(raw_in)
                            )
                            texture_remap[norm_tpath] = prt_tex_ref
                        else:
                            texture_remap[norm_tpath] = override
                    elif tex_colorize:
                        # Strip leading "effects\" because effects_Textures.pak is rooted under effects/
                        rel_pak = norm_tpath[len("effects\\") :] if norm_tpath.startswith("effects\\") else norm_tpath
                        rel_pak_slash = rel_pak.replace("\\", "/")
                        actual_tex_key = tex_ci.get(rel_pak_slash)
                        if actual_tex_key is not None:
                            if keep_per_pkg_tex:
                                fname = Path(rel_pak_slash).name.lower()
                                if not fname.endswith(".dds"):
                                    fname = Path(fname).stem + ".dds"
                                pak_tex_key, prt_tex_ref = _custom_prt_tex_paths(pkg.slug, fname)
                                tint_rgb = tuple(int(c) for c in colorize) if colorize else None
                            else:
                                pak_tex_key, prt_tex_ref = _shared_tinted_tex_paths(actual_tex_key, q_rgb, color_mul)
                                tint_rgb = q_rgb
                            if pak_tex_key not in tex_additions:
                                if actual_tex_key not in donor_raw_dds_cache:
                                    donor_raw_dds_cache[actual_tex_key] = tzf.read(actual_tex_key)
                                tex_additions[pak_tex_key] = tint_particle_dds(
                                    donor_raw_dds_cache[actual_tex_key],
                                    rgba_mul=color_mul or (1.0, 1.0, 1.0, 1.0),
                                    colorize_rgb=tint_rgb,
                                )
                            texture_remap[norm_tpath] = prt_tex_ref

                new_prt_bytes, prt_rec_map, _ = clone_prt_library(
                    donor_prt_bytes,
                    donor_stem=old_prt_stem,
                    new_stem=new_prt_stem,
                    texture_remap=texture_remap,
                    colorize_rgb=colorize,
                    color_mul=color_mul,
                    scale_mul=scale_mul,
                    prt_stem_map=prt_stem_map,
                )
                mesh_additions[f"prt/{new_prt_stem.lower()}.prt"] = new_prt_bytes
                prt_index.upsert_bucket(new_prt_stem, old_prt_stem, prt_rec_map)

            mot_cfg = pkg.data.get("motion") or {}
            hp_time = float(mot_cfg["hitpoint_time"]) if mot_cfg.get("hitpoint_time") is not None else None
            cast_dur_ms = int(pkg.data.get("cast_duration") or 0)
            cast_dur_sec = cast_dur_ms / 1000.0 if cast_dur_ms > 0 else None
            merge_cast = bool(vfx.get("merge_cast_into_fire", False))
            fxc_scale = float(vfx["fxc_scale_mul"]) if vfx.get("fxc_scale_mul") is not None else None

            new_fxc_bytes, fxc_rec_map = clone_fxc_library(
                donor_fxc_bytes,
                donor_stem=donor_fxc_stem,
                new_stem=new_fxc_stem,
                prt_stem_map=prt_stem_map,
                bone_overrides=vfx.get("bone_overrides"),
                merge_cast_into_fire=merge_cast,
                sync_fire_hitpoint=hp_time,
                sync_cast_duration=cast_dur_sec,
                fxc_scale_mul=fxc_scale,
            )
            mesh_additions[f"fxc/{new_fxc_stem.lower()}.fxc"] = new_fxc_bytes
            fxc_index.upsert_bucket(new_fxc_stem, donor_fxc_stem, fxc_rec_map)

        mesh_replacements[mesh_ci["fxc/namelist_fxc.index"]] = fxc_index.to_bytes()
        mesh_replacements[mesh_ci["prt/namelist_prt.index"]] = prt_index.to_bytes()

    return (mesh_replacements, mesh_additions), tex_additions


def stage_client(
    packages: list[SkillPackage],
    output_dir: Path,
    client_dir: Path = DEFAULT_CLIENT,
) -> dict:
    """Stage patched client archives into output_dir without mutating client_dir or repo."""
    out = output_dir.resolve()
    cli = client_dir.resolve()
    if out == cli or cli in out.parents:
        raise ValueError("Staging output_dir must be external to the client directory")
    if out == ROOT or ROOT in out.parents:
        raise ValueError("Staging output_dir must be external to the repository")
    out.mkdir(parents=True, exist_ok=True)

    sk_lo, sk_hi = RESERVED_RANGES["skill_id"]
    lr_lo, lr_hi = RESERVED_RANGES["learn_id"]
    st_lo, st_hi = RESERVED_RANGES["string_id"]
    bk_lo, bk_hi = RESERVED_RANGES["skillbook_item_id"]
    sg_lo, sg_hi = RESERVED_RANGES["stigma_item_id"]

    # 1. Data/skills/skills.pak
    skills_pak_rel = "Data/skills/skills.pak"
    skills_pak_path = cli / skills_pak_rel
    skills_raw = skills_pak_path.read_bytes()
    skills_infos = get_pak_infos(skills_pak_path)
    with read_pak(skills_pak_path) as zf:
        cs_root = binary_xml(zf.read("client_skills.xml"))
        cl_root = binary_xml(zf.read("client_skill_learns.xml"))

    cs_root[:] = [
        e for e in cs_root
        if not (
            (e.findtext("id") or "").isdigit()
            and ((sk_lo <= int(e.findtext("id")) <= sk_hi) or (55000 <= int(e.findtext("id")) <= 59999))
        )
    ]
    cl_root[:] = [
        e for e in cl_root
        if not (
            (e.findtext("id") or "").isdigit()
            and ((lr_lo <= int(e.findtext("id")) <= lr_hi) or (60000 <= int(e.findtext("id")) <= 69999))
        )
    ]
    motion_case_map = _build_motion_case_map(cs_root)

    skill_icon_additions: dict[str, bytes] = {}
    for pkg in packages:
        d = pkg.data
        classes = resolve_classes(d)
        race_learn = CLIENT_RACE_LEARN[str(d.get("race", "ALL")).upper()]
        acq = d.get("acquisition", "autolearn")
        stigma_disp = str(int(d.get("stigma_tier", 1))) if acq == "stigma" else "0"

        for rank in d["ranks"]:
            cs_root.append(_build_client_skill_element(pkg, rank, motion_case_map=motion_case_map))

            learn_ids = rank.get("learn_ids") if "learn_ids" in rank else [rank["learn_id"]]
            for cls, lid in zip(classes, learn_ids):
                le = ET.Element("client_skill_learn")
                _sub(le, "id", lid)
                _sub(le, "name", lid)
                _sub(le, "race", race_learn)
                _sub(le, "class", PLAYER_CLASSES[cls]["learn"])
                _sub(le, "pc_level", rank["min_level"])
                _sub(le, "skill", _client_skill_name(pkg, rank))
                _sub(le, "skill_level", rank.get("skill_level", 1))
                if acq in ("autolearn", "autolearn+skillbook"):
                    _sub(le, "autolearn", "TRUE")
                _sub(le, "ui_display", 1)
                _sub(le, "stigma_display", stigma_disp)
                cl_root.append(le)

            icon_spec = rank.get("icon") or d.get("icon")
            if icon_spec and not str(icon_spec).startswith("reuse:"):
                icon_path = pkg.folder / str(icon_spec)
                norm_dds, gray_dds = make_skill_icon_dds_pair(icon_path)
                iname = _client_icon_name(pkg, rank).lower()
                skill_icon_additions[f"{iname}.dds"] = norm_dds
                skill_icon_additions[f"{iname}_gray.dds"] = gray_dds

    skills_patched, _ = patch_pak(
        skills_raw,
        replacements={
            "client_skills.xml": encode_binary_xml(cs_root),
            "client_skill_learns.xml": encode_binary_xml(cl_root),
        },
        additions=skill_icon_additions,
        infos=skills_infos,
    )

    # 2. L10N/enu/Data/data.pak
    data_pak_rel = "L10N/enu/Data/data.pak"
    data_pak_path = cli / data_pak_rel
    data_raw = data_pak_path.read_bytes()
    data_infos = get_pak_infos(data_pak_path)
    with read_pak(data_pak_path) as zf:
        sk_str_root = binary_xml(zf.read("strings/client_strings_skill.xml"))
        it_str_root = binary_xml(zf.read("strings/client_strings_item3.xml"))

    sk_str_root[:] = [
        e for e in sk_str_root
        if not ((e.findtext("id") or "").isdigit() and st_lo <= int(e.findtext("id")) <= st_hi)
    ]
    it_str_root[:] = [
        e for e in it_str_root
        if not ((e.findtext("id") or "").isdigit() and st_lo <= int(e.findtext("id")) <= st_hi)
    ]

    has_items = False
    for pkg in packages:
        d = pkg.data
        group = str(d["group"])
        sid = int(d["string_id"])

        e_name = ET.Element("string")
        _sub(e_name, "id", sid)
        _sub(e_name, "name", f"STR_SKILLN_{group}")
        _sub(e_name, "body", d["name"])
        sk_str_root.append(e_name)

        e_desc = ET.Element("string")
        _sub(e_desc, "id", sid + 1)
        _sub(e_desc, "name", f"STR_SKILLN_{group}_DESC")
        _sub(e_desc, "body", d.get("description", ""))
        sk_str_root.append(e_desc)

        if d.get("abnormal_description"):
            e_abn = ET.Element("string")
            _sub(e_abn, "id", sid + 2)
            _sub(e_abn, "name", f"STR_SKILLN_{group}_Abnormal")
            _sub(e_abn, "body", d["abnormal_description"])
            sk_str_root.append(e_abn)

        acq = d.get("acquisition", "autolearn")
        if acq in ("skillbook", "stigma", "autolearn+skillbook"):
            for rank in d["ranks"]:
                item = rank.get("item")
                if not item:
                    continue
                has_items = True
                rnum = int(rank.get("rank", 1))
                roman = ROMAN_RANKS.get(rnum, str(rnum))
                if acq == "stigma":
                    str_key = f"STR_AF_STIGMA_{pkg.slug.upper()}_G{rnum}"
                    default_body = f"{d['name']} {roman}"
                    default_desc = f"Imbues the Stigma slot with {d['name']} {roman}."
                else:
                    str_key = f"STR_AF_SKILLBOOK_{pkg.slug.upper()}_G{rnum}"
                    default_body = f"Skill Book: {d['name']} {roman}"
                    default_desc = f"Learn {d['name']} {roman}."

                isid = int(item["string_id"])
                ie1 = ET.Element("string")
                _sub(ie1, "id", isid)
                _sub(ie1, "name", str_key)
                _sub(ie1, "body", item.get("name", default_body))
                it_str_root.append(ie1)

                ie2 = ET.Element("string")
                _sub(ie2, "id", isid + 1)
                _sub(ie2, "name", f"{str_key}_DESC")
                _sub(ie2, "body", item.get("description", default_desc))
                it_str_root.append(ie2)

    data_replacements = {"strings/client_strings_skill.xml": encode_binary_xml(sk_str_root)}
    if has_items:
        data_replacements["strings/client_strings_item3.xml"] = encode_binary_xml(it_str_root)
    data_patched, _ = patch_pak(data_raw, replacements=data_replacements, infos=data_infos)

    staged_payloads: dict[str, tuple[bytes, bytes | None]] = {
        skills_pak_rel: (skills_patched, skills_raw),
        data_pak_rel: (data_patched, data_raw),
    }
    changed_entries: dict[str, list[str]] = {
        skills_pak_rel: sorted(["client_skills.xml", "client_skill_learns.xml", *skill_icon_additions.keys()]),
        data_pak_rel: sorted(data_replacements.keys()),
    }

    # 3. Optional Data/Items/Items.pak + bin64/AionIconBridge.index
    if has_items:
        items_pak_rel = "Data/Items/Items.pak"
        items_pak_path = cli / items_pak_rel
        items_raw = items_pak_path.read_bytes()
        items_infos = get_pak_infos(items_pak_path)
        with read_pak(items_pak_path) as zf:
            etc_root = binary_xml(zf.read("client_items_etc.xml"))

        etc_root[:] = [
            e for e in etc_root
            if not (
                (e.findtext("id") or "").isdigit()
                and (
                    (bk_lo <= int(e.findtext("id")) <= bk_hi)
                    or (sg_lo <= int(e.findtext("id")) <= sg_hi)
                )
            )
        ]

        item_icon_additions: dict[str, bytes] = {}
        new_item_icons: dict[int, str] = {}
        existing_items_ci = {name.lower(): name for name in items_infos}
        for pkg in packages:
            acq = pkg.data.get("acquisition", "autolearn")
            if acq not in ("skillbook", "stigma", "autolearn+skillbook"):
                continue
            for rank in pkg.data["ranks"]:
                item = rank.get("item")
                if not item:
                    continue
                item_el = _build_client_item_element(pkg, rank)
                etc_root.append(item_el)
                icon_spec = item.get("icon")
                if icon_spec and not str(icon_spec).startswith("reuse:"):
                    icon40_dds, icon64_dds = make_item_icon_dds_pair(pkg.folder / str(icon_spec))
                    iname = f"icon_item_af_{pkg.slug}_g{int(rank.get('rank', 1))}"
                    item_icon_additions[f"{iname}.dds"] = icon40_dds
                    item_icon_additions[f"{iname}_64.dds"] = icon64_dds
                    new_item_icons[int(item["item_id"])] = f"{iname}_64.dds"
                else:
                    icon_stem = (item_el.findtext("icon_name") or "").lower().removesuffix(".dds")
                    resolved = existing_items_ci.get(f"{icon_stem}_64.dds") or existing_items_ci.get(f"{icon_stem}.dds")
                    if resolved:
                        new_item_icons[int(item["item_id"])] = resolved

        items_patched, items_offsets = patch_pak(
            items_raw,
            replacements={"client_items_etc.xml": encode_binary_xml(etc_root)},
            additions=item_icon_additions,
            infos=items_infos,
        )
        staged_payloads[items_pak_rel] = (items_patched, items_raw)
        changed_entries[items_pak_rel] = sorted(["client_items_etc.xml", *item_icon_additions.keys()])

        idx_rel = "bin64/AionIconBridge.index"
        idx_out = out / idx_rel
        idx_path = cli / idx_rel
        if idx_path.is_file():
            idx_orig = idx_path.read_bytes()
            idx_new = update_items_icon_index(idx_orig, items_raw, items_patched, items_offsets, new_item_icons)
            idx_out.parent.mkdir(parents=True, exist_ok=True)
            idx_out.write_bytes(idx_new)
            staged_payloads[idx_rel] = (idx_new, idx_orig)
        else:
            rebuild_items_icon_index(items_patched, idx_out)
            staged_payloads[idx_rel] = (idx_out.read_bytes(), None)

    # 4. Optional VFX (effects/effects_Meshes.pak & effects/effects_Textures.pak)
    (mesh_rep, mesh_add), tex_add = _compile_vfx_packages(packages, cli)
    if mesh_rep or mesh_add:
        mpak_rel = "effects/effects_Meshes.pak"
        mpak_path = cli / mpak_rel
        mraw = mpak_path.read_bytes()
        minfos = get_pak_infos(mpak_path)
        mpatched, _ = patch_pak(mraw, replacements=mesh_rep, additions=mesh_add, infos=minfos)
        staged_payloads[mpak_rel] = (mpatched, mraw)
        changed_entries[mpak_rel] = sorted(set(mesh_rep) | set(mesh_add))

    if tex_add:
        tpak_rel = "effects/effects_Textures.pak"
        tpak_path = cli / tpak_rel
        traw = tpak_path.read_bytes()
        tinfos = get_pak_infos(tpak_path)
        tpatched, _ = patch_pak(traw, additions=tex_add, infos=tinfos)
        staged_payloads[tpak_rel] = (tpatched, traw)
        changed_entries[tpak_rel] = sorted(tex_add.keys())

    # 5. Optional Custom Aion 2 Animations (.caf, .cal, and animationmarkers.pak)
    anim_cache_dir = out.parent / "_anim_cache"
    caf_adds, anim_specs = _compile_custom_animations(packages, cli, anim_cache_dir)
    if anim_specs:
        for pak_rel, additions in caf_adds.items():
            if not additions:
                continue
            pak_path = cli / pak_rel
            raw = pak_path.read_bytes()
            infos = get_pak_infos(pak_path)
            patched, _ = patch_pak(raw, additions=additions, infos=infos)
            staged_payloads[pak_rel] = (patched, raw)
            changed_entries[pak_rel] = sorted(additions.keys())

        for pc in ("lf", "df", "lm", "dm"):
            cal_pak_rel = f"objects/pc/{pc}/mesh/Mesh_Meshes_000.pak"
            cal_pak_path = cli / cal_pak_rel
            raw = cal_pak_path.read_bytes()
            infos = get_pak_infos(cal_pak_path)
            with read_pak(cal_pak_path) as czf:
                cal_member = next(n for n in czf.namelist() if n.lower() == f"{pc}.cal")
                new_cal = _patch_cal_text(czf.read(cal_member).decode("ascii", "ignore"), pc, anim_specs).encode("ascii")
            patched, _ = patch_pak(raw, replacements={cal_member: new_cal}, infos=infos)
            staged_payloads[cal_pak_rel] = (patched, raw)
            changed_entries[cal_pak_rel] = [cal_member]

        markers_rel = "Data/animationmarkers/animationmarkers.pak"
        markers_path = cli / markers_rel
        mraw = markers_path.read_bytes()
        minfos = get_pak_infos(markers_path)
        m_reps: dict[str, bytes] = {}
        with read_pak(markers_path) as mzf:
            for fn in ("lf.xml", "lm.xml", "df.xml", "dm.xml", "_lm.xml"):
                if fn in mzf.namelist():
                    m_reps[fn] = _patch_animation_markers_xml(mzf.read(fn), anim_specs)
        mpatched, _ = patch_pak(mraw, replacements=m_reps, infos=minfos)
        staged_payloads[markers_rel] = (mpatched, mraw)
        changed_entries[markers_rel] = sorted(m_reps.keys())

    # Write staged payloads & manifest.json (skip unchanged archives)
    manifest_files = []
    changed_rels: set[str] = set()
    for rel, (new_bytes, orig_bytes) in staged_payloads.items():
        if orig_bytes is not None and new_bytes == orig_bytes:
            continue
        changed_rels.add(rel)
        dst = out / rel
        dst.parent.mkdir(parents=True, exist_ok=True)
        dst.write_bytes(new_bytes)
        file_entry: dict[str, object] = {
            "path": rel,
            "original": sha(orig_bytes) if orig_bytes is not None else None,
            "staged": sha(new_bytes),
        }
        if rel in changed_entries:
            file_entry["changedEntries"] = changed_entries[rel]
        manifest_files.append(file_entry)

    preserved = [
        {"path": prot, "sha256": sha((cli / prot).read_bytes())}
        for prot in PROTECTED
        if prot not in changed_rels and (cli / prot).is_file()
    ]

    manifest = {
        "feature": "custom-skills-forge-v1",
        "clientRoot": str(cli),
        "packages": [p.slug for p in packages],
        "ownedIds": {
            "skills": [r["skill_id"] for p in packages for r in p.data["ranks"]],
            "strings": [p.data["string_id"] for p in packages],
            "items": [
                r["item"]["item_id"]
                for p in packages
                for r in p.data["ranks"]
                if r.get("item")
            ],
        },
        "files": manifest_files,
        "preserved": preserved,
    }
    (out / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    return manifest


def stage_client_skill_strings_only(
    packages: list[SkillPackage],
    output_dir: Path,
    client_dir: Path = DEFAULT_CLIENT,
) -> dict:
    """Stage only custom skill strings (strings/client_strings_skill.xml) in L10N/enu/Data/data.pak."""
    out = output_dir.resolve()
    cli = client_dir.resolve()
    if out == cli or cli in out.parents:
        raise ValueError("Staging output_dir must be external to the client directory")
    if out == ROOT or ROOT in out.parents:
        raise ValueError("Staging output_dir must be external to the repository")
    out.mkdir(parents=True, exist_ok=True)

    st_lo, st_hi = RESERVED_RANGES["string_id"]
    data_pak_rel = "L10N/enu/Data/data.pak"
    data_pak_path = cli / data_pak_rel
    data_raw = data_pak_path.read_bytes()
    data_infos = get_pak_infos(data_pak_path)
    with read_pak(data_pak_path) as zf:
        sk_str_root = binary_xml(zf.read("strings/client_strings_skill.xml"))

    sk_str_root[:] = [
        e for e in sk_str_root
        if not ((e.findtext("id") or "").isdigit() and st_lo <= int(e.findtext("id")) <= st_hi)
    ]

    for pkg in packages:
        d = pkg.data
        group = str(d["group"])
        sid = int(d["string_id"])

        e_name = ET.Element("string")
        _sub(e_name, "id", sid)
        _sub(e_name, "name", f"STR_SKILLN_{group}")
        _sub(e_name, "body", d["name"])
        sk_str_root.append(e_name)

        e_desc = ET.Element("string")
        _sub(e_desc, "id", sid + 1)
        _sub(e_desc, "name", f"STR_SKILLN_{group}_DESC")
        _sub(e_desc, "body", d.get("description", ""))
        sk_str_root.append(e_desc)

        if d.get("abnormal_description"):
            e_abn = ET.Element("string")
            _sub(e_abn, "id", sid + 2)
            _sub(e_abn, "name", f"STR_SKILLN_{group}_Abnormal")
            _sub(e_abn, "body", d["abnormal_description"])
            sk_str_root.append(e_abn)

    data_patched, _ = patch_pak(
        data_raw,
        replacements={"strings/client_strings_skill.xml": encode_binary_xml(sk_str_root)},
        infos=data_infos,
    )
    dst = out / data_pak_rel
    dst.parent.mkdir(parents=True, exist_ok=True)
    dst.write_bytes(data_patched)
    manifest = {
        "feature": "custom-skills-strings-v1",
        "clientRoot": str(cli),
        "packages": [p.slug for p in packages],
        "files": [
            {
                "path": data_pak_rel,
                "original": sha(data_raw),
                "staged": sha(data_patched),
                "changedEntries": ["strings/client_strings_skill.xml"],
            }
        ],
    }
    (out / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    return manifest
