"""Declarative custom skill package loader, collision validator, and server XML generator."""
from __future__ import annotations

import json
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
STATIC_DATA = ROOT / "game-server" / "data" / "static_data"
DEFAULT_PACKAGES_DIR = Path(__file__).resolve().parent / "packages"

RESERVED_RANGES = {
    "skill_id": (5000, 6655),
    "cooldown_id": (3000, 4999),
    "learn_id": (5000, 9999),
    "string_id": (2900000, 2999999),
    "skillbook_item_id": (169950000, 169959999),
    "stigma_item_id": (140900000, 140999999),
    "effect_id": (155001, 159999),
}

# Authoritative class table covering server skill_tree, client_skill_learns, client_items_etc, and restrict index.
PLAYER_CLASSES: dict[str, dict[str, object]] = {
    "WARRIOR":       {"server": "WARRIOR",       "learn": "WARRIOR",       "item_tag": "warrior",      "restrict_idx": 0},
    "GLADIATOR":     {"server": "GLADIATOR",     "learn": "FIGHTER",       "item_tag": "fighter",      "restrict_idx": 1},
    "TEMPLAR":       {"server": "TEMPLAR",       "learn": "KNIGHT",        "item_tag": "knight",       "restrict_idx": 2},
    "SCOUT":         {"server": "SCOUT",         "learn": "SCOUT",         "item_tag": "scout",        "restrict_idx": 3},
    "ASSASSIN":      {"server": "ASSASSIN",      "learn": "ASSASSIN",      "item_tag": "assassin",     "restrict_idx": 4},
    "RANGER":        {"server": "RANGER",        "learn": "RANGER",        "item_tag": "ranger",       "restrict_idx": 5},
    "MAGE":          {"server": "MAGE",          "learn": "MAGE",          "item_tag": "mage",         "restrict_idx": 6},
    "SORCERER":      {"server": "SORCERER",      "learn": "WIZARD",        "item_tag": "wizard",       "restrict_idx": 7},
    "SPIRIT_MASTER": {"server": "SPIRIT_MASTER", "learn": "ELEMENTALLIST", "item_tag": "elementalist", "restrict_idx": 8},
    "PRIEST":        {"server": "PRIEST",        "learn": "PRIEST",        "item_tag": "cleric",       "restrict_idx": 9},
    "CLERIC":        {"server": "CLERIC",        "learn": "CLERIC",        "item_tag": "priest",       "restrict_idx": 10},
    "CHANTER":       {"server": "CHANTER",       "learn": "CHANTER",       "item_tag": "chanter",      "restrict_idx": 11},
    "ENGINEER":      {"server": "ENGINEER",      "learn": "ENGINEER",      "item_tag": "engineer",     "restrict_idx": 12},
    "RIDER":         {"server": "RIDER",         "learn": "RIDER",         "item_tag": "rider",        "restrict_idx": 13},
    "GUNNER":        {"server": "GUNNER",        "learn": "GUNNER",        "item_tag": "gunner",       "restrict_idx": 14},
    "ARTIST":        {"server": "ARTIST",        "learn": "ARTIST",        "item_tag": "artist",       "restrict_idx": 15},
    "BARD":          {"server": "BARD",          "learn": "BARD",          "item_tag": "bard",         "restrict_idx": 16},
}

ITEM_CLASS_TAGS = [
    "warrior", "scout", "mage", "cleric", "engineer", "artist",
    "fighter", "knight", "assassin", "ranger", "wizard", "elementalist",
    "chanter", "priest", "gunner", "bard", "rider",
]

ROMAN_RANKS = {1: "I", 2: "II", 3: "III", 4: "IV", 5: "V", 6: "VI", 7: "VII", 8: "VIII", 9: "IX", 10: "X"}

WEAPON_REQUIRED_CLIENT_TAGS = {
    "BOW": "required_bow",
    "SWORD": "required_sword",
    "DAGGER": "required_dagger",
    "MACE": "required_mace",
    "ORB": "required_orb",
    "BOOK": "required_book",
    "SPELLBOOK": "required_book",
    "GREATSWORD": "required_2hsword",
    "POLEARM": "required_polearm",
    "STAFF": "required_staff",
    "GUN": "required_gun",
    "CANNON": "required_cannon",
    "HARP": "required_harp",
    "KEYBLADE": "required_keyblade",
}

SERVER_WEAPON_NAMES = {
    "BOW": "BOW",
    "SWORD": "SWORD",
    "DAGGER": "DAGGER",
    "MACE": "MACE",
    "ORB": "ORB",
    "BOOK": "SPELLBOOK",
    "SPELLBOOK": "SPELLBOOK",
    "GREATSWORD": "GREATSWORD",
    "POLEARM": "POLEARM",
    "STAFF": "STAFF",
    "GUN": "GUN",
    "CANNON": "CANNON",
    "HARP": "HARP",
    "KEYBLADE": "KEYBLADE",
}

MOTION_TIME_WEAPONS = (
    "dagger", "polearm", "1hand", "mace", "book", "cannon", "harp", "staff",
    "2weapon", "bow", "2hand", "2gun", "1gun", "keyblade", "orb", "noweapon",
)

MOTION_TIME_RACES = (
    "asmodian_female", "asmodian_male", "elyos_female", "elyos_male",
)


def is_custom_motion(motion: dict) -> bool:
    """Return True when a skill motion defines custom ported animation data."""
    return bool(motion.get("custom_motion") or motion.get("aion2_female") or motion.get("aion2_male"))


@dataclass
class SkillPackage:
    slug: str
    folder: Path
    data: dict


def _in_range(val: int, bounds: tuple[int, int]) -> bool:
    return bounds[0] <= val <= bounds[1]


def load_packages(packages_dir: Path | None = None) -> list[SkillPackage]:
    """Load all skill.json packages from packages_dir sorted by slug."""
    base = packages_dir or DEFAULT_PACKAGES_DIR
    if not base.exists():
        return []
    packages: list[SkillPackage] = []
    for folder in sorted(p for p in base.iterdir() if p.is_dir()):
        manifest = folder / "skill.json"
        if not manifest.is_file():
            continue
        data = json.loads(manifest.read_text(encoding="utf-8"))
        packages.append(SkillPackage(slug=data.get("slug") or folder.name, folder=folder, data=data))
    return packages


def load_motion_names(static_data_dir: Path = STATIC_DATA) -> set[str]:
    """Return lowercase motion_time names from server motion_times.xml."""
    names: set[str] = set()
    mt_path = static_data_dir / "skills" / "motion_times.xml"
    for _, el in ET.iterparse(mt_path, events=("end",)):
        if el.tag == "motion_time":
            nm = el.get("name")
            if nm:
                names.add(nm.lower())
            el.clear()
    return names


def list_motions(static_data_dir: Path = STATIC_DATA, weapon: str | None = None) -> list[str]:
    """List sorted available motion names from motion_times.xml, optionally filtered by weapon."""
    mt_path = static_data_dir / "skills" / "motion_times.xml"
    results: list[str] = []
    w_filter = weapon.lower() if weapon else None
    for _, el in ET.iterparse(mt_path, events=("end",)):
        if el.tag == "motion_time":
            nm = el.get("name")
            if nm:
                if w_filter is None or any((c.get("weapon") or "").lower() == w_filter for c in el):
                    results.append(nm)
            el.clear()
    return sorted(set(results))


def _scan_base_server_ids(static_data_dir: Path) -> tuple[set[int], set[str], set[str], set[int]]:
    """Collect base skill IDs, groups, stacks, and item IDs from base static XMLs."""
    skill_ids: set[int] = set()
    groups: set[str] = set()
    stacks: set[str] = set()
    item_ids: set[int] = set()

    for _, el in ET.iterparse(static_data_dir / "skills" / "skill_templates.xml", events=("end",)):
        if el.tag == "skill_template":
            sid = el.get("skill_id")
            if sid and sid.isdigit():
                skill_ids.add(int(sid))
            if el.get("group"):
                groups.add(el.get("group").upper())
            if el.get("stack"):
                stacks.add(el.get("stack").upper())
            el.clear()

    for _, el in ET.iterparse(static_data_dir / "items" / "item_templates.xml", events=("end",)):
        if el.tag == "item_template":
            iid = el.get("id")
            if iid and iid.isdigit():
                item_ids.add(int(iid))
            el.clear()

    return skill_ids, groups, stacks, item_ids


def resolve_classes(spec: dict) -> list[str]:
    """Normalize package class/classes specification into canonical server PlayerClass names."""
    raw = spec.get("classes") if "classes" in spec else [spec.get("class")]
    out = []
    for entry in raw:
        if not entry:
            continue
        key = str(entry).strip().upper()
        if key not in PLAYER_CLASSES:
            raise ValueError(f"Unknown player class {entry!r}; valid: {sorted(PLAYER_CLASSES)}")
        out.append(key)
    if not out:
        raise ValueError("Skill package must specify at least one class")
    return out


def validate_packages(packages: list[SkillPackage], static_data_dir: Path = STATIC_DATA) -> list[str]:
    """Validate all custom packages for ID bounds, collisions, acquisition integrity, and motion validity."""
    errors: list[str] = []
    if not packages:
        return errors

    base_skill_ids, base_groups, base_stacks, base_item_ids = _scan_base_server_ids(static_data_dir)
    valid_motions = load_motion_names(static_data_dir)

    seen_skill_ids: set[int] = set()
    seen_cooldown_ids: set[int] = set()
    seen_learn_ids: set[int] = set()
    seen_string_ids: set[int] = set()
    seen_item_ids: set[int] = set()
    seen_groups: set[str] = set()
    seen_effect_ids: dict[int, str] = {}

    for pkg in packages:
        d = pkg.data
        prefix = f"[{pkg.slug}]"
        acq = d.get("acquisition", "autolearn")
        if acq not in ("autolearn", "skillbook", "stigma", "autolearn+skillbook"):
            errors.append(
                f"{prefix} Invalid acquisition {acq!r} (expected autolearn|skillbook|stigma|autolearn+skillbook)"
            )

        try:
            classes = resolve_classes(d)
        except ValueError as exc:
            errors.append(f"{prefix} {exc}")
            classes = []

        race = str(d.get("race", "ALL")).upper()
        if race not in ("ALL", "ELYOS", "ASMODIANS"):
            errors.append(f"{prefix} Invalid race {race!r}")

        group = str(d.get("group", "")).strip()
        if not group:
            errors.append(f"{prefix} Missing required 'group'")
        else:
            if group.upper() in base_groups or group.upper() in seen_groups:
                errors.append(f"{prefix} Group {group!r} collides with existing/other skill group")
            seen_groups.add(group.upper())

        stack = str(d.get("stack", group)).strip()
        if stack.upper() in base_stacks:
            errors.append(f"{prefix} Stack {stack!r} collides with base skill stack")

        cd_id = d.get("cooldown_id")
        if not isinstance(cd_id, int) or not _in_range(cd_id, RESERVED_RANGES["cooldown_id"]):
            errors.append(f"{prefix} cooldown_id {cd_id!r} outside {RESERVED_RANGES['cooldown_id']}")
        elif cd_id in seen_cooldown_ids:
            errors.append(f"{prefix} Duplicate cooldown_id {cd_id}")
        else:
            seen_cooldown_ids.add(cd_id)

        str_id = d.get("string_id")
        if not isinstance(str_id, int) or not _in_range(str_id, RESERVED_RANGES["string_id"]):
            errors.append(f"{prefix} string_id {str_id!r} outside {RESERVED_RANGES['string_id']}")
        else:
            for offset in (0, 1) + ((2,) if d.get("abnormal_description") else ()):
                sid = str_id + offset
                if sid in seen_string_ids or not _in_range(sid, RESERVED_RANGES["string_id"]):
                    errors.append(f"{prefix} String ID {sid} collides or exceeds range")
                seen_string_ids.add(sid)

        motion = d.get("motion") or {}
        mname = str(motion.get("name", "")).strip().lower()
        if not mname:
            errors.append(f"{prefix} Missing motion.name")
        elif is_custom_motion(motion):
            cname = str(motion.get("client_name") or "").strip()
            if not cname or cname.lower() != mname:
                errors.append(f"{prefix} Custom motion requires matching motion.client_name ({cname!r} vs {mname!r})")
            ht = motion.get("hitpoint_time")
            al = motion.get("animation_length")
            if ht is not None and (not isinstance(ht, (int, float)) or float(ht) <= 0.0):
                errors.append(f"{prefix} Custom motion hitpoint_time must be > 0, got {ht!r}")
            if al is not None and (not isinstance(al, (int, float)) or float(al) <= 0.0):
                errors.append(f"{prefix} Custom motion animation_length must be > 0, got {al!r}")
            if ht is not None and al is not None and float(ht) >= float(al):
                errors.append(f"{prefix} Custom motion hitpoint_time ({ht}) must be < animation_length ({al})")
        elif mname not in valid_motions:
            errors.append(f"{prefix} motion.name {mname!r} not found in motion_times.xml")

        vfx = d.get("vfx") or {}
        ammo_fx_type = vfx.get("ammo_fx_type", d.get("ammo_fx_type"))
        if ammo_fx_type is not None and ammo_fx_type not in (0, 1):
            errors.append(f"{prefix} ammo_fx_type must be 0 or 1, got {ammo_fx_type!r}")

        weapons = d.get("weapon") or []
        if isinstance(weapons, str):
            weapons = [weapons]
        for w in weapons:
            if str(w).upper() not in SERVER_WEAPON_NAMES:
                errors.append(f"{prefix} Invalid weapon {w!r}; valid: {sorted(SERVER_WEAPON_NAMES)}")

        icon_spec = d.get("icon")
        if icon_spec and not str(icon_spec).startswith("reuse:"):
            icon_path = pkg.folder / str(icon_spec)
            if not icon_path.is_file():
                errors.append(f"{prefix} Missing icon asset: {icon_path}")

        ranks = d.get("ranks") or []
        if not ranks:
            errors.append(f"{prefix} Must define at least one rank in 'ranks'")

        for idx, r in enumerate(ranks, 1):
            sid = r.get("skill_id")
            if not isinstance(sid, int) or not _in_range(sid, RESERVED_RANGES["skill_id"]):
                errors.append(f"{prefix} rank[{idx}] skill_id {sid!r} outside {RESERVED_RANGES['skill_id']}")
            elif sid in base_skill_ids or sid in seen_skill_ids:
                errors.append(f"{prefix} rank[{idx}] skill_id {sid} collides")
            else:
                seen_skill_ids.add(sid)

            # One learn entry per class on client_skill_learns
            learn_ids = r.get("learn_ids") if "learn_ids" in r else [r.get("learn_id")]
            if len(learn_ids) < len(classes):
                errors.append(f"{prefix} rank[{idx}] requires {len(classes)} learn_id(s), got {len(learn_ids)}")
            for lid in learn_ids:
                if not isinstance(lid, int) or not _in_range(lid, RESERVED_RANGES["learn_id"]):
                    errors.append(f"{prefix} rank[{idx}] learn_id {lid!r} outside {RESERVED_RANGES['learn_id']}")
                elif lid in seen_learn_ids:
                    errors.append(f"{prefix} rank[{idx}] duplicate learn_id {lid}")
                else:
                    seen_learn_ids.add(lid)

            item = r.get("item")
            has_book = acq in ("skillbook", "autolearn+skillbook")
            if (has_book or acq == "stigma") and item is not None:
                iid = item.get("item_id")
                bounds = RESERVED_RANGES["skillbook_item_id"] if has_book else RESERVED_RANGES["stigma_item_id"]
                if not isinstance(iid, int) or not _in_range(iid, bounds):
                    errors.append(f"{prefix} rank[{idx}] item_id {iid!r} outside {bounds}")
                elif iid in base_item_ids or iid in seen_item_ids:
                    errors.append(f"{prefix} rank[{idx}] item_id {iid} collides")
                else:
                    seen_item_ids.add(iid)

                istr = item.get("string_id")
                if not isinstance(istr, int) or not _in_range(istr, RESERVED_RANGES["string_id"]):
                    errors.append(f"{prefix} rank[{idx}] item.string_id {istr!r} outside {RESERVED_RANGES['string_id']}")
                else:
                    for off in (0, 1):
                        if (istr + off) in seen_string_ids:
                            errors.append(f"{prefix} rank[{idx}] item string ID {istr + off} collides")
                        seen_string_ids.add(istr + off)

                i_icon = item.get("icon")
                if i_icon and not str(i_icon).startswith("reuse:"):
                    ip = pkg.folder / str(i_icon)
                    if not ip.is_file():
                        errors.append(f"{prefix} rank[{idx}] missing item icon: {ip}")
            elif (has_book or acq == "stigma") and idx == 1 and item is None:
                errors.append(f"{prefix} acquisition={acq!r} requires at least rank[1].item")

            for eff in r.get("effects") or []:
                eid = eff.get("effectid")
                if eid is not None:
                    if not isinstance(eid, int) or eid <= 0:
                        errors.append(f"{prefix} rank[{idx}] invalid effectid {eid!r}")
                    elif eid in seen_effect_ids and seen_effect_ids[eid] != pkg.slug:
                        errors.append(
                            f"{prefix} rank[{idx}] effectid {eid} collides with package {seen_effect_ids[eid]!r}"
                        )
                    else:
                        seen_effect_ids[eid] = pkg.slug

        # Validate tooltip placeholders against Game.dll 0x9b3800 token rules so raw [e1.X.Y] never ships.
        for field_name in ("description", "abnormal_description"):
            txt = str(d.get(field_name) or "")
            if not txt:
                continue
            # Reject malformed/unclosed [%... placeholders.
            pos = 0
            while True:
                start = txt.find("[%", pos)
                if start == -1:
                    break
                end = txt.find("]", start + 2)
                if end == -1 or "[%" in txt[start + 2 : end]:
                    errors.append(f"{prefix} {field_name} has unclosed or nested tooltip token at offset {start}")
                    break
                tok = txt[start + 2 : end]
                if " " in tok:
                    errors.append(f"{prefix} {field_name} has whitespace inside tooltip token '[%{tok}]'")
                tok_l = tok.lower()
                if tok_l.endswith(".shield.value"):
                    errors.append(f"{prefix} {field_name} uses invalid token '[%{tok}]' (use Shield.ShieldValue)")
                elif tok_l.endswith(".heal_instant.value"):
                    errors.append(f"{prefix} {field_name} uses invalid token '[%{tok}]' (use Heal_Instant.Heal)")
                elif tok_l.endswith((".spellatk_instant.mindamage", ".spellatk_instant.maxdamage")):
                    errors.append(
                        f"{prefix} {field_name} uses physical-scaled '[%{tok}]' (use SpellATK_Instant.FixDamage)"
                    )
                pos = end + 1

    return errors


def _alloc_contiguous_block(lo: int, hi: int, used: set[int], count: int, align: int = 1) -> int:
    """Return the lowest start ID in [lo..hi] with count free slots (optionally step-aligned)."""
    if count <= 0:
        return lo
    cand = lo if align <= 1 else lo + ((-lo) % align)
    while cand + count - 1 <= hi:
        if all((cand + offset) not in used for offset in range(count)):
            return cand
        cand += align if align > 1 else 1
    raise ValueError(f"Exhausted reserved ID range [{lo}..{hi}] for count={count}")


def allocate_next_ids(
    packages: list[SkillPackage],
    static_data_dir: Path = STATIC_DATA,
    num_ranks: int = 6,
    num_classes: int = 1,
    acquisition: str = "autolearn+skillbook",
    num_effect_ids: int = 0,
    ignore_slug: str | None = None,
) -> dict[str, object]:
    """Allocate the next collision-free custom skill, learn, cooldown, string, item, and effect IDs."""
    base_skill_ids, _, _, base_item_ids = _scan_base_server_ids(static_data_dir)
    used_skills = set(base_skill_ids)
    used_items = set(base_item_ids)
    used_cooldowns: set[int] = set()
    used_learns: set[int] = set()
    used_strings: set[int] = set()
    used_effects: set[int] = set()

    for pkg in packages:
        if ignore_slug and pkg.slug == ignore_slug:
            continue
        d = pkg.data
        if isinstance(d.get("cooldown_id"), int):
            used_cooldowns.add(d["cooldown_id"])
        if isinstance(d.get("string_id"), int):
            sid0 = d["string_id"]
            used_strings.update(range(sid0, sid0 + 20))
        for r in d.get("ranks") or []:
            if isinstance(r.get("skill_id"), int):
                used_skills.add(r["skill_id"])
            for lid in (r.get("learn_ids") if "learn_ids" in r else [r.get("learn_id")]):
                if isinstance(lid, int):
                    used_learns.add(lid)
            item = r.get("item")
            if item:
                if isinstance(item.get("item_id"), int):
                    used_items.add(item["item_id"])
                if isinstance(item.get("string_id"), int):
                    used_strings.update((item["string_id"], item["string_id"] + 1))
            for eff in r.get("effects") or []:
                if isinstance(eff.get("effectid"), int):
                    used_effects.add(eff["effectid"])

    sk_lo, sk_hi = RESERVED_RANGES["skill_id"]
    cd_lo, cd_hi = RESERVED_RANGES["cooldown_id"]
    lr_lo, lr_hi = RESERVED_RANGES["learn_id"]
    st_lo, st_hi = RESERVED_RANGES["string_id"]
    bk_lo, bk_hi = RESERVED_RANGES["skillbook_item_id"]
    sg_lo, sg_hi = RESERVED_RANGES["stigma_item_id"]
    ef_lo, ef_hi = RESERVED_RANGES["effect_id"]

    sk_start = _alloc_contiguous_block(sk_lo + 1, sk_hi, used_skills, num_ranks)
    cooldown_id = _alloc_contiguous_block(cd_lo + 1, cd_hi, used_cooldowns, 1)
    lr_start = _alloc_contiguous_block(lr_lo + 1, lr_hi, used_learns, num_ranks * num_classes)
    str_start = _alloc_contiguous_block(st_lo, st_hi, used_strings, 10 + 2 * num_ranks, align=20)

    item_ids: list[int] = []
    if acquisition in ("skillbook", "autolearn+skillbook"):
        it_start = _alloc_contiguous_block(bk_lo + 1, bk_hi, used_items, num_ranks)
        item_ids = list(range(it_start, it_start + num_ranks))
    elif acquisition == "stigma":
        it_start = _alloc_contiguous_block(sg_lo + 1, sg_hi, used_items, num_ranks)
        item_ids = list(range(it_start, it_start + num_ranks))

    effect_ids: list[int] = []
    if num_effect_ids > 0:
        ef_start = _alloc_contiguous_block(ef_lo, ef_hi, used_effects, num_effect_ids)
        effect_ids = list(range(ef_start, ef_start + num_effect_ids))

    return {
        "skill_ids": list(range(sk_start, sk_start + num_ranks)),
        "cooldown_id": cooldown_id,
        "learn_ids": list(range(lr_start, lr_start + num_ranks * num_classes)),
        "string_id": str_start,
        "item_ids": item_ids,
        "effect_ids": effect_ids,
    }


def _append_effect_element(parent: ET.Element, eff: dict, idx: int) -> None:
    """Serialize one declarative effect dict into a server <effects> child element."""
    if "tag" in eff:
        tag = str(eff["tag"])
        attrs = {str(k): str(v) for k, v in (eff.get("attrs") or {}).items()}
        attrs.setdefault("e", str(idx))
        node = ET.SubElement(parent, tag, attrs)
        for child in eff.get("children") or []:
            ET.SubElement(node, str(child["tag"]), {str(k): str(v) for k, v in (child.get("attrs") or {}).items()})
        return

    etype = str(eff["type"]).lower()
    if etype == "spellatk" and eff.get("checktime") is None:
        etype = "spellatkinstant"
    elif etype == "heal" and eff.get("checktime") is None:
        etype = "healinstant"
    elif etype == "mpheal" and eff.get("checktime") is None:
        etype = "mphealinstant"

    attrs: dict[str, str] = {"e": str(eff.get("e", idx))}
    passthrough = (
        "value", "delta", "element", "accmod1", "accmod2", "critprobmod2", "critadddmg2",
        "hoptype", "hopb", "hopa", "duration1", "duration2", "randomtime", "effectid",
        "noresist", "cannotmiss", "preeffect", "preeffect_prob", "hp_percent", "mp_percent",
        "percent", "max_damage", "checktime", "maxstat", "hitdelta", "hitvalue", "hittype",
        "radius", "minradius", "hitcount", "skill_id", "resurrect_percent", "resistchance",
        "noadjust",
    )
    for key in passthrough:
        if key in eff and eff[key] is not None:
            val = eff[key]
            attrs[key] = ("true" if val else "false") if isinstance(val, bool) else str(val)

    node = ET.SubElement(parent, etype, attrs)
    for ch in eff.get("changes") or []:
        c_attrs = {"stat": str(ch["stat"]), "func": str(ch["func"]), "value": str(ch["value"])}
        if "delta" in ch and ch["delta"] is not None:
            c_attrs["delta"] = str(ch["delta"])
        ET.SubElement(node, "change", c_attrs)


def build_custom_skills_xml(packages: list[SkillPackage]) -> bytes:
    """Generate server custom_skills.xml (<skill_data>) bytes."""
    root = ET.Element(
        "skill_data",
        {
            "xmlns:xsi": "http://www.w3.org/2001/XMLSchema-instance",
            "xsi:noNamespaceSchemaLocation": "../skills.xsd",
        },
    )

    for pkg in packages:
        d = pkg.data
        acq = d.get("acquisition", "autolearn")
        stigma_tier = int(d.get("stigma_tier", 1))
        stigma_attr = None
        if acq == "stigma":
            stigma_attr = "BASIC" if stigma_tier <= 1 else "ADVANCED"

        group = str(d["group"])
        stack = str(d.get("stack", group))
        weapons = d.get("weapon")
        if isinstance(weapons, str):
            weapons = [weapons]

        tgt = d.get("target") or {}
        motion = d.get("motion") or {}
        chain = d.get("chain")

        for rank in d["ranks"]:
            rnum = int(rank.get("rank", 1))
            attrs: dict[str, str] = {
                "skill_id": str(rank["skill_id"]),
                "name": str(d["name"]),
                "nameId": str(d["string_id"]),
                "cooldownId": str(d["cooldown_id"]),
                "group": group,
                "stack": stack,
                "lvl": str(rnum),
                "skilltype": str(d.get("skill_type", "PHYSICAL")).upper(),
                "skillsubtype": str(d.get("sub_type", "ATTACK")).upper(),
                "tslot": str(d.get("tslot", "NONE")).upper(),
                "activation": str(d.get("activation", "ACTIVE")).upper(),
                "cooldown": str(rank.get("cooldown", d.get("cooldown", 100))),
                "duration": str(rank.get("cast_duration", d.get("cast_duration", 0))),
            }
            if d.get("dispel_category"):
                attrs["dispel_category"] = str(d["dispel_category"]).upper()
                if d.get("req_dispel_level") is not None:
                    attrs["req_dispel_level"] = str(d["req_dispel_level"])
                if d.get("req_dispel_count") is not None:
                    attrs["req_dispel_count"] = str(d["req_dispel_count"])
            if d.get("ammospeed") is not None:
                attrs["ammospeed"] = str(d["ammospeed"])
            if stigma_attr:
                attrs["stigma"] = stigma_attr
            if d.get("cancel_rate", 20) is not None:
                attrs["cancel_rate"] = str(d.get("cancel_rate", 20))
            if d.get("skill_category") and str(d["skill_category"]).upper() != "NONE":
                attrs["skill_category"] = str(d["skill_category"]).upper()
            if d.get("hostile_type"):
                attrs["hostile_type"] = str(d["hostile_type"]).upper()
            if d.get("apply_magical_skill_boost_bonus"):
                attrs["apply_magical_skill_boost_bonus"] = "true"
            if d.get("apply_magical_critical"):
                attrs["apply_magical_critical"] = "true"
            if chain and chain.get("prob"):
                attrs["chain_skill_prob"] = str(chain["prob"])

            tmpl = ET.SubElement(root, "skill_template", attrs)

            prop_attrs = {
                "first_target": str(tgt.get("first_target", "TARGET")).upper(),
                "target_relation": str(tgt.get("relation", "ENEMY")).upper(),
                "target_type": str(tgt.get("type", "ONLYONE")).upper(),
            }
            if tgt.get("range") is not None:
                prop_attrs["first_target_range"] = str(tgt["range"])
            if tgt.get("awr"):
                prop_attrs["awr"] = "true"
            if tgt.get("maxcount"):
                prop_attrs["target_maxcount"] = str(tgt["maxcount"])
            if tgt.get("effective_range"):
                prop_attrs["effective_range"] = str(tgt["effective_range"])
            if tgt.get("effective_altitude"):
                prop_attrs["effective_altitude"] = str(tgt["effective_altitude"])
            ET.SubElement(tmpl, "properties", prop_attrs)

            if weapons or chain:
                sc = ET.SubElement(tmpl, "startconditions")
                if weapons:
                    srv_weapons = [SERVER_WEAPON_NAMES[str(w).upper()] for w in weapons]
                    ET.SubElement(sc, "weapon", {"weapon": " ".join(srv_weapons)})
                if chain:
                    ch_attrs = {"category": str(chain["category"])}
                    if chain.get("time"):
                        ch_attrs["time"] = str(chain["time"])
                    if chain.get("selfcount"):
                        ch_attrs["selfcount"] = str(chain["selfcount"])
                    ET.SubElement(sc, "chain", ch_attrs)

            if not d.get("move_casting", True):
                uc = ET.SubElement(tmpl, "useconditions")
                ET.SubElement(uc, "move_casting", {"allow": "false"})

            mp = rank.get("mp", 0)
            if mp:
                ec = ET.SubElement(tmpl, "endconditions")
                mp_attrs = {"value": str(mp)}
                if rank.get("mp_delta") is not None:
                    mp_attrs["delta"] = str(rank["mp_delta"])
                ET.SubElement(ec, "mp", mp_attrs)

            effs = ET.SubElement(tmpl, "effects")
            for idx, eff in enumerate(rank.get("effects") or [], 1):
                _append_effect_element(effs, eff, idx)

            mot_attrs = {"name": str(motion["name"]).lower()}
            if motion.get("speed") is not None:
                mot_attrs["speed"] = str(motion["speed"])
            if motion.get("instant_skill"):
                mot_attrs["instant_skill"] = "true"
            ET.SubElement(tmpl, "motion", mot_attrs)

    ET.indent(root, space="\t")
    return ('<?xml version="1.0" encoding="UTF-8"?>\n' + ET.tostring(root, encoding="unicode") + "\n").encode("utf-8")


def build_custom_skill_tree_xml(packages: list[SkillPackage]) -> bytes:
    """Generate server custom_skill_tree.xml (<skill_tree>) bytes."""
    root = ET.Element(
        "skill_tree",
        {
            "xmlns:xsi": "http://www.w3.org/2001/XMLSchema-instance",
            "xsi:noNamespaceSchemaLocation": "skill_tree.xsd",
        },
    )

    for pkg in packages:
        d = pkg.data
        acq = d.get("acquisition", "autolearn")
        race = str(d.get("race", "ALL")).upper()
        classes = resolve_classes(d)
        prev_rank_sid: int | None = None

        for rank in d["ranks"]:
            sid = int(rank["skill_id"])
            min_lvl = int(rank["min_level"])
            for cls in classes:
                attrs: dict[str, str] = {
                    "skillId": str(sid),
                    "minLevel": str(min_lvl),
                    "classId": cls,
                }
                if prev_rank_sid is not None:
                    attrs["skillLearn"] = str(prev_rank_sid)
                if acq in ("autolearn", "autolearn+skillbook"):
                    attrs["autolearn"] = "true"
                elif acq == "stigma":
                    attrs["stigma"] = str(int(d.get("stigma_tier", 1)))
                if race in ("ELYOS", "ASMODIANS"):
                    attrs["race"] = race
                if rank.get("skill_level", 1) != 1:
                    attrs["skillLevel"] = str(rank["skill_level"])
                ET.SubElement(root, "skill", attrs)
            prev_rank_sid = sid

    ET.indent(root, space="\t")
    return ('<?xml version="1.0" encoding="UTF-8"?>\n' + ET.tostring(root, encoding="unicode") + "\n").encode("utf-8")


def build_custom_skill_items_xml(packages: list[SkillPackage]) -> bytes:
    """Generate server custom_skill_items.xml (<item_templates>) bytes for skillbooks & stigmas."""
    root = ET.Element(
        "item_templates",
        {
            "xmlns:xsi": "http://www.w3.org/2001/XMLSchema-instance",
            "xsi:noNamespaceSchemaLocation": "../item_templates.xsd",
        },
    )

    for pkg in packages:
        d = pkg.data
        acq = d.get("acquisition", "autolearn")
        if acq == "autolearn":
            continue
        classes = resolve_classes(d)
        race = str(d.get("race", "ALL")).upper()
        group = str(d["group"])

        for rank in d["ranks"]:
            item = rank.get("item")
            if item is None:
                continue
            rnum = int(rank.get("rank", 1))
            min_lvl = int(rank["min_level"])

            restrict = ["0"] * 17
            for cls in classes:
                restrict[int(PLAYER_CLASSES[cls]["restrict_idx"])] = str(min_lvl)

            is_stigma = acq == "stigma"
            book_tag = "stigma" if is_stigma else "skillbook"
            roman = ROMAN_RANKS.get(rnum, str(rnum))
            default_item_name = f"{d['name']} {roman}"
            attrs: dict[str, str] = {
                "id": str(item["item_id"]),
                "name": str(item.get("name", default_item_name)),
                "level": str(min_lvl),
                "cName": f"af_{book_tag}_{pkg.slug}_g{rnum}",
                "mask": "4222" if is_stigma else "4168",
                "item_group": "STIGMA" if is_stigma else "SKILLBOOK",
                "quality": str(item.get("quality", "LEGEND" if is_stigma else "RARE")).upper(),
                "price": str(item.get("price", 5000)),
                "restrict": " ".join(restrict),
                "desc": str(item["string_id"]),
            }
            if race in ("ELYOS", "ASMODIANS"):
                attrs["race"] = race
            if not is_stigma:
                attrs["activate_target"] = "STANDALONE"
                attrs["activate_count"] = "1"

            el = ET.SubElement(root, "item_template", attrs)
            if not is_stigma:
                acts = ET.SubElement(el, "actions")
                ET.SubElement(
                    acts,
                    "skilllearn",
                    {
                        "skillid": str(rank["skill_id"]),
                        "class": classes[0],
                        "level": str(min_lvl),
                    },
                )
                ET.SubElement(el, "uselimits", {"usedelayid": "51"})
            else:
                ET.SubElement(
                    el,
                    "stigma",
                    {
                        "gain_skill_group1": group,
                        "chargeable": "true" if item.get("chargeable", False) else "false",
                    },
                )

    ET.indent(root, space="\t")
    return (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>\n'
        + ET.tostring(root, encoding="unicode")
        + "\n"
    ).encode("utf-8")


def build_custom_motion_times_xml(packages: list[SkillPackage]) -> bytes:
    """Generate server custom_motion_times.xml (<motion_times>) bytes for custom motions."""
    root = ET.Element(
        "motion_times",
        {
            "xmlns:xsi": "http://www.w3.org/2001/XMLSchema-instance",
            "xsi:noNamespaceSchemaLocation": "../motion_times.xsd",
        },
    )

    seen_motions: set[str] = set()
    for pkg in packages:
        motion = pkg.data.get("motion") or {}
        if not is_custom_motion(motion):
            continue
        mname = str(motion.get("name", "")).strip().lower()
        if not mname or mname in seen_motions:
            continue
        seen_motions.add(mname)
        anim_len = float(motion.get("animation_length") or 1.5)
        hit_time = float(motion.get("hitpoint_time") or min(0.45, anim_len * 0.4))

        mt_el = ET.SubElement(root, "motion_time", {"name": mname})
        for race_tag in MOTION_TIME_RACES:
            for wpn in MOTION_TIME_WEAPONS:
                ET.SubElement(
                    mt_el,
                    race_tag,
                    {
                        "weapon": wpn,
                        "id": "1",
                        "min": f"{hit_time:.7g}",
                        "max": f"{hit_time:.7g}",
                        "animation_length": f"{anim_len:.7g}",
                    },
                )

    ET.indent(root, space="\t")
    return ('<?xml version="1.0" encoding="UTF-8"?>\n' + ET.tostring(root, encoding="unicode") + "\n").encode("utf-8")


def write_server_outputs(packages: list[SkillPackage], static_data_dir: Path = STATIC_DATA) -> list[Path]:
    """Write generated custom XMLs into isolated server static_data targets."""
    skills_out = static_data_dir / "skills" / "custom_skills" / "custom_skills.xml"
    motions_out = static_data_dir / "skills" / "custom_motion_times" / "custom_motion_times.xml"
    tree_out = static_data_dir / "skill_tree" / "custom_skill_tree.xml"
    items_out = static_data_dir / "items" / "custom_skill_items" / "custom_skill_items.xml"

    skills_out.parent.mkdir(parents=True, exist_ok=True)
    motions_out.parent.mkdir(parents=True, exist_ok=True)
    tree_out.parent.mkdir(parents=True, exist_ok=True)
    items_out.parent.mkdir(parents=True, exist_ok=True)

    skills_out.write_bytes(build_custom_skills_xml(packages))
    motions_out.write_bytes(build_custom_motion_times_xml(packages))
    tree_out.write_bytes(build_custom_skill_tree_xml(packages))
    items_out.write_bytes(build_custom_skill_items_xml(packages))
    return [skills_out, motions_out, tree_out, items_out]
