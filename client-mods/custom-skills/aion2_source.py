"""Aion 2 local PAK inspector, official icon extractor, and automated skill importer."""
from __future__ import annotations

import colorsys
import json
import os
import re
import subprocess
import tempfile
import zlib
from pathlib import Path

from anim_compiler import analyze_aion2_anim, infer_hitpoint_time
from dds_util import decode_png_rgba
from server_gen import DEFAULT_PACKAGES_DIR, ROMAN_RANKS, STATIC_DATA, allocate_next_ids, load_packages, resolve_classes, validate_packages

ICON_DIR_VPATH = "AION2/Content/UI/Resource/Texture/Skill"
PROJECTILE_VPATH = "AION2/Content/Act/Player/01_FX_Common/04_Projectile"
COMBAT_FX_VPATH = "AION2/Content/Act/Player/01_FX_Common/02_Combat"
CATALOG_PATH = Path(__file__).resolve().parent / "aion2_catalog.json"


def load_aion2_catalog(extra_catalog: Path | None = None) -> dict:
    """Load built-in aion2_catalog.json merged with optional %LOCALAPPDATA% and --catalog overlays."""
    merged: dict = {"presets": {}, "skills": {}}
    candidates: list[Path] = [CATALOG_PATH]
    local_app = os.environ.get("LOCALAPPDATA")
    if local_app:
        candidates.append(Path(local_app) / "AionCustomSkills" / "aion2_catalog_extra.json")
    if extra_catalog is not None:
        candidates.append(Path(extra_catalog))
    for path in candidates:
        if not path.is_file():
            continue
        loaded = json.loads(path.read_text(encoding="utf-8"))
        if isinstance(loaded.get("presets"), dict):
            merged["presets"].update(loaded["presets"])
        if isinstance(loaded.get("skills"), dict):
            merged["skills"].update(loaded["skills"])
    return merged


def _infer_element_from_rgb(rgb: list[int]) -> str:
    r, g, b = rgb[0] / 255.0, rgb[1] / 255.0, rgb[2] / 255.0
    h, s, v = colorsys.rgb_to_hsv(r, g, b)
    deg = h * 360.0
    if s < 0.20:
        return "LIGHT" if v > 0.65 else "DARK"
    if deg < 35 or deg >= 335:
        return "FIRE"
    if 35 <= deg < 70:
        return "EARTH"
    if 70 <= deg < 165:
        return "WIND"
    if 165 <= deg < 255:
        return "WATER"
    return "DARK"

AION2_CLASSES: dict[str, dict] = {
    "GLADIATOR": {
        "id_prefix": 11,
        "icon_prefix": "ICON_GL",
        "act_dir": "05_Gladiator",
        "wpn_dir": "GS",
        "act_class": "Gladiator",
        "weapons": ["GREATSWORD", "DAGGER", "MACE", "POLEARM", "STAFF", "SWORD"],
        "default_attack_motion": "chainatk1",
        "donor_motion": "ChainATK1",
        "donor_weapon": "2hand",
        "default_attack_vfx": {
            "donor_fxc": "FC_FI_BladeShock",
            "merge_cast_into_fire": True,
            "fire_fx_suffix": "G1.fire",
            "fire_fx_bone": "weapongroup",
            "ammo_fx_suffix": "G1.ammo",
            "ammo_bone": "ground",
            "ammo_fx_type": 0,
            "hit_fx_suffix": "G1.hit",
            "hit_fx_bone": "ground",
            "hit_fx_attacker_oriented": 1,
            "trail_tex": "fxtrail_skill_fgt",
        },
        "default_proj_vfx": {
            "donor_fxc": "FC_FI_BladeShock",
            "merge_cast_into_fire": True,
            "fire_fx_suffix": "G1.fire",
            "fire_fx_bone": "weapongroup",
            "ammo_fx_suffix": "G1.ammo",
            "ammo_bone": "ground",
            "hit_fx_suffix": "G1.hit",
            "hit_fx_bone": "ground",
            "ammo_fx_type": 0,
            "hit_fx_attacker_oriented": 1,
            "trail_tex": "fxtrail_skill_fgt",
        },
    },
    "TEMPLAR": {
        "id_prefix": 12,
        "icon_prefix": "ICON_TE",
        "act_dir": "08_Templar",
        "wpn_dir": "SW",
        "act_class": "Templar",
        "weapons": ["GREATSWORD", "DAGGER", "MACE", "POLEARM", "STAFF", "SWORD"],
        "default_attack_motion": "hackatk",
        "donor_motion": "HackATK",
        "donor_weapon": "1hand",
        "default_buff_motion": "phburst",
        "default_attack_vfx": {
            "donor_fxc": "FC_KN_GodPunishment",
            "fire_fx_suffix": "G1.fire",
            "fire_fx_bone": "weapongroup",
            "hit_fx_suffix": "G1.hit",
            "hit_fx_bone": "FX_HIT_fix",
            "hit_fx_ex1_suffix": "HStg.hit",
            "trail_tex": "fxtrail_skill_knt",
        },
        "default_buff_vfx": {
            "donor_fxc": "FC_KN_InvinsibleProtect",
            "fire_fx_suffix": "G1.fire",
            "hit_fx_suffix": "G1.hit",
            "hit_fx_bone": "foot",
        },
    },
    "ASSASSIN": {
        "id_prefix": 13,
        "icon_prefix": "ICON_AS",
        "act_dir": "09_Assassin",
        "wpn_dir": "DA",
        "act_class": "Assassin",
        "weapons": ["GREATSWORD", "DAGGER", "MACE", "POLEARM", "STAFF", "SWORD"],
        "default_attack_motion": "hurtatk2",
        "donor_motion": "HurtATK2",
        "donor_weapon": "dagger",
        "default_attack_vfx": {
            "donor_fxc": "FC_AS_dagger",
            "fire_fx_suffix": "DeathBringer.fire",
            "fire_fx_bone": "weapongroup",
            "hit_fx_suffix": "DeathBringer.hit",
            "hit_fx_bone": "ground",
            "hit_fx_ex1_suffix": "DeathBringer.hit_ex",
            "trail_tex": "fxtrail_skill_fgt",
        },
    },
    "RANGER": {
        "id_prefix": 14,
        "icon_prefix": "ICON_RA",
        "act_dir": "10_Ranger",
        "wpn_dir": "BW",
        "act_class": "Ranger",
        "weapons": ["BOW"],
        "default_attack_motion": "throughshot",
        "donor_motion": "ThroughShot",
        "donor_weapon": "bow",
        "default_attack_vfx": {
            "donor_fxc": "fc_ra_explosionarrow",
            "fire_fx_suffix": "G1.Fire",
            "fire_fx_bone": "bip01 r finger11",
            "ammo_fx_suffix": "G1.ammo",
            "ammo_bone": "bip01 r finger11",
            "hit_fx_suffix": "G1.hit",
            "hit_fx_bone": "FX_Hit_fix",
            "ammo_fx_type": 0,
            "hit_fx_attacker_oriented": 1,
        },
        "default_proj_vfx": {
            "donor_fxc": "FC_RA_AncientArrow",
            "fire_fx_suffix": "AncientArrow.fire",
            "fire_fx_bone": "bip01 r finger11",
            "ammo_fx_suffix": "AncientArrow.ammo",
            "ammo_bone": "bip01 r finger11",
            "hit_fx_suffix": "AncientArrow.hit",
            "hit_fx_bone": "FX_Hit_fix",
            "ammo_fx_type": 0,
            "hit_fx_attacker_oriented": 1,
        },
    },
    "SORCERER": {
        "id_prefix": 15,
        "icon_prefix": "ICON_SO",
        "act_dir": "07_Sorcerer",
        "wpn_dir": "MB",
        "act_class": "Sorcerer",
        "weapons": [],
        "default_attack_motion": "pointfire3",
        "donor_motion": "NormalFire",
        "donor_weapon": "orb",
        "default_attack_vfx": {
            "donor_fxc": "FC_WI_MagicalFlame",
            "cast_fx_suffix": "G1.cast",
            "cast_fx_bone": "GB_FINGER",
            "fire_fx_suffix": "G1.fire",
            "fire_fx_bone": "GB_FINGER",
            "ammo_fx_suffix": "G1.ammo",
            "ammo_bone": "ground",
            "hit_fx_suffix": "G1.hit",
            "hit_fx_bone": "ground",
            "ammo_fx_type": 0,
            "hit_fx_attacker_oriented": 1,
        },
        "default_proj_vfx": {
            "donor_fxc": "FC_WI_MagicalFlame",
            "cast_fx_suffix": "G1.cast",
            "cast_fx_bone": "GB_FINGER",
            "fire_fx_suffix": "G1.fire",
            "fire_fx_bone": "GB_FINGER",
            "ammo_fx_suffix": "G1.ammo",
            "ammo_bone": "ground",
            "hit_fx_suffix": "G1.hit",
            "hit_fx_bone": "ground",
            "ammo_fx_type": 0,
            "hit_fx_attacker_oriented": 1,
        },
    },
    "SPIRIT_MASTER": {
        "id_prefix": 16,
        "icon_prefix": "ICON_EL",
        "act_dir": "12_Elementalist",
        "wpn_dir": "OR",
        "act_class": "Elementalist",
        "weapons": [],
        "default_attack_motion": "soulsteal",
        "donor_motion": "NormalFire",
        "donor_weapon": "orb",
        "default_attack_vfx": {
            "donor_fxc": "FC_WI_ZeroPoint",
            "merge_cast_into_fire": True,
            "fire_fx_suffix": "G1.fire",
            "fire_fx_bone": "bip01 r finger11",
            "ammo_fx": "FC_WI_IceLance.G1.ammo",
            "ammo_bone": "bip01 r finger11",
            "hit_fx_suffix": "G1.hit",
            "hit_fx_bone": "FX_HIT_fix",
            "ammo_fx_type": 0,
            "hit_fx_attacker_oriented": 1,
        },
    },
    "CLERIC": {
        "id_prefix": 17,
        "icon_prefix": "ICON_CL",
        "act_dir": "06_Cleric",
        "wpn_dir": "MA",
        "act_class": "Cleric",
        "weapons": [],
        "default_attack_motion": "normalfire",
        "donor_motion": "NormalFire",
        "donor_weapon": "mace",
        "default_buff_motion": "buff",
        "default_attack_vfx": {
            "donor_fxc": "fc_pr_calllightning",
            "merge_cast_into_fire": True,
            "fire_fx_suffix": "G1.fire",
            "fire_fx_bone": "GB_FINGER",
            "ammo_fx": "fc_pr_HarshPain.G1.ammo",
            "ammo_bone": "Bip01 R Hand",
            "hit_fx_suffix": "G1.hit",
            "hit_fx_bone": "FX_HIT_pos",
            "ammo_fx_type": 0,
            "hit_fx_attacker_oriented": 1,
        },
        "default_buff_vfx": {
            "donor_fxc": "FC_PR_Circle",
            "fire_fx_suffix": "holy.fire",
            "hit_fx_suffix": "holy.hit",
            "hit_fx_bone": "foot",
        },
    },
    "CHANTER": {
        "id_prefix": 18,
        "icon_prefix": "ICON_CH",
        "act_dir": "11_Chanter",
        "wpn_dir": "ST",
        "act_class": "Chanter",
        "weapons": ["GREATSWORD", "DAGGER", "MACE", "POLEARM", "STAFF", "SWORD"],
        "default_attack_motion": "hackatk",
        "donor_motion": "HackATK",
        "donor_weapon": "staff",
        "default_buff_motion": "alterfire",
        "default_attack_vfx": {
            "donor_fxc": "FC_CH_PowerAttack",
            "fire_fx_suffix": "G1.fire",
            "fire_fx_bone": "weapongroup",
            "ammo_fx_suffix": "G1.ammo",
            "ammo_bone": "ground",
            "hit_fx_suffix": "G1.hit",
            "hit_fx_bone": "foot",
            "ammo_fx_type": 0,
            "hit_fx_attacker_oriented": 1,
            "trail_tex": "fxtrail_skill_c",
        },
        "default_buff_vfx": {
            "donor_fxc": "fc_ch_ImprovedPAtk",
            "fire_fx_suffix": "G1.fire",
            "hit_fx_suffix": "G1.hit",
            "hit_fx_bone": "foot",
        },
    },
}

_PREFIX_TO_CLASS = {v["id_prefix"]: k for k, v in AION2_CLASSES.items()}

# 56 verified, authentic Aion 4.8 high-density multi-mesh donor FXC presets (7 per class).
# Every entry has modern 2235-byte PRTs, valid suffixes in effects_Meshes.pak, and authentic bones from client_skills.xml.
CLASS_VFX_POOLS: dict[str, list[dict]] = {
    "GLADIATOR": [
        {
            "tags": {"attack", "melee", "proj", "wave", "aoe", "cleave"},
            "vfx": {
                "donor_fxc": "FC_FI_BladeShock",
                "cast_fx_suffix": "G1.cast",
                "cast_fx_bone": "bip01 spine1_fix",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "weapongroup",
                "ammo_fx_suffix": "G1.ammo",
                "ammo_bone": "ground",
                "ammo_fx_type": 0,
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "ground",
                "hit_fx_attacker_oriented": 1,
                "trail_tex": "fxtrail_skill_fgt",
            },
        },
        {
            "tags": {"attack", "melee", "heavy", "charge", "slam", "aoe"},
            "vfx": {
                "donor_fxc": "fc_fi_chargingshock",
                "cast_fx_suffix": "G5.cast_3",
                "cast_fx_bone": "foot",
                "fire_fx_suffix": "G5.fire_3",
                "fire_fx_bone": "foot",
                "hit_fx_suffix": "G5.hit",
                "hit_fx_bone": "FX_HIT_fix",
                "trail_tex": "fxtrail_skill_fgt",
            },
        },
        {
            "tags": {"attack", "melee", "heavy", "pierce", "burst"},
            "vfx": {
                "donor_fxc": "fc_fi_burserklance",
                "cast_fx_suffix": "G1.cast",
                "cast_fx_bone": "bip01 spine1_fix",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "foot",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "FX_HIT_fix",
                "trail_tex": "fxtrail_skill_fgt",
            },
        },
        {
            "tags": {"attack", "melee", "cleave", "burst"},
            "vfx": {
                "donor_fxc": "fc_fi_cruelblow",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "weapongroup",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "FX_HIT_fix",
                "hit_fx_ex1_suffix": "G1.hit_Ex",
                "trail_tex": "fxtrail_skill_fgt",
            },
        },
        {
            "tags": {"attack", "melee", "slam", "heavy"},
            "vfx": {
                "donor_fxc": "FC_FI_GateCrush",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "weapongroup",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "FX_HIT_fix",
                "hit_fx_ex1_suffix": "G1.hit_Ex",
                "trail_tex": "fxtrail_WA",
            },
        },
        {
            "tags": {"attack", "melee", "aoe", "spin", "ground", "wind"},
            "vfx": {
                "donor_fxc": "fc_fi_whirltornado",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "ground",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "ground",
                "trail_tex": "fxtrail_skill_fgt",
            },
        },
        {
            "tags": {"buff", "heal", "shield"},
            "vfx": {
                "donor_fxc": "fc_fi_fortitude",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "GB_FINGER",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "FX_HIT_fix",
            },
        },
    ],
    "TEMPLAR": [
        {
            "tags": {"attack", "melee", "heavy", "slam", "aoe"},
            "vfx": {
                "donor_fxc": "FC_KN_GodPunishment",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "weapongroup",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "FX_HIT_fix",
                "hit_fx_ex1_suffix": "HStg.hit",
                "trail_tex": "fxtrail_skill_knt",
            },
        },
        {
            "tags": {"attack", "melee", "cleave", "burst"},
            "vfx": {
                "donor_fxc": "fc_kn_slashdown",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "weapongroup",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "ground",
                "hit_fx_ex1_suffix": "G1.hit_ex1",
                "trail_tex": "fxtrail_skill_knt",
            },
        },
        {
            "tags": {"attack", "melee", "light", "holy", "aoe"},
            "vfx": {
                "donor_fxc": "FC_KN_Jment",
                "fire_fx_suffix": "divine.fire",
                "fire_fx_bone": "weapongroup",
                "hit_fx_suffix": "divine.hit",
                "hit_fx_bone": "ground",
                "trail_tex": "fxtrail_WA",
            },
        },
        {
            "tags": {"attack", "melee", "heavy", "burst"},
            "vfx": {
                "donor_fxc": "fc_kn_executionalstrike",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "weapongroup",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "foot",
                "trail_tex": "fxtrail_skill_knt",
            },
        },
        {
            "tags": {"attack", "melee", "aoe", "ground", "dark", "debuff"},
            "vfx": {
                "donor_fxc": "fc_kn_powersink",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "foot",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "foot",
            },
        },
        {
            "tags": {"attack", "melee", "wind", "lightning", "water"},
            "vfx": {
                "donor_fxc": "fc_kn_thunderblade",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "weapongroup",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "foot",
                "trail_tex": "fxtrail_skill_knt",
            },
        },
        {
            "tags": {"buff", "shield", "heal"},
            "vfx": {
                "donor_fxc": "FC_KN_InvinsibleProtect",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "foot",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "foot",
            },
        },
    ],
    "ASSASSIN": [
        {
            "tags": {"attack", "melee", "burst", "aoe"},
            "vfx": {
                "donor_fxc": "FC_AS_dagger",
                "fire_fx_suffix": "DeathBringer.fire",
                "fire_fx_bone": "weapongroup",
                "hit_fx_suffix": "DeathBringer.hit",
                "hit_fx_bone": "ground",
                "hit_fx_ex1_suffix": "DeathBringer.hit_ex",
                "trail_tex": "fxtrail_skill_fgt",
            },
        },
        {
            "tags": {"attack", "melee", "heavy", "dark", "slam"},
            "vfx": {
                "donor_fxc": "fc_as_shadowdrop",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "weapongroup",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "FX_HIT_fix",
                "trail_tex": "fxtrail_skill_fgt",
            },
        },
        {
            "tags": {"attack", "melee", "aoe", "ground", "dash"},
            "vfx": {
                "donor_fxc": "fc_AS_ReturnAttack",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "ground",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "FX_Hit_fix",
                "trail_tex": "fxtrail_skill_fgt",
            },
        },
        {
            "tags": {"attack", "melee", "flurry", "cleave"},
            "vfx": {
                "donor_fxc": "fc_as_backslash",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "weaponbody",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "FX_Hit_fix",
                "hit_fx_ex1_suffix": "G1.hit_ex",
                "trail_tex": "fxtrail_skill_fgt",
            },
        },
        {
            "tags": {"attack", "melee", "pierce", "burst"},
            "vfx": {
                "donor_fxc": "fc_as_backstrike",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "weaponbody",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "FX_Hit_fix",
                "hit_fx_ex1_suffix": "G1.hit_ex",
                "trail_tex": "fxtrail_skill_fgt",
            },
        },
        {
            "tags": {"attack", "melee", "debuff", "wind", "earth"},
            "vfx": {
                "donor_fxc": "fc_as_venomslash",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "weaponbody",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "FX_Hit_fix",
                "hit_fx_ex1_suffix": "G1.hit_ex",
                "trail_tex": "fxtrail_skill_fgt",
            },
        },
        {
            "tags": {"buff", "heal", "shield"},
            "vfx": {
                "donor_fxc": "fc_as_senseboost",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "ground",
            },
        },
    ],
    "RANGER": [
        {
            "tags": {"attack", "proj", "heavy", "fire", "aoe"},
            "vfx": {
                "donor_fxc": "FC_RA_AncientArrow",
                "fire_fx_suffix": "AncientArrow.fire",
                "fire_fx_bone": "bip01 r finger11",
                "ammo_fx_suffix": "AncientArrow.ammo",
                "ammo_bone": "bip01 r finger11",
                "hit_fx_suffix": "AncientArrow.hit",
                "hit_fx_bone": "FX_Hit_fix",
                "ammo_fx_type": 0,
                "hit_fx_attacker_oriented": 1,
            },
        },
        {
            "tags": {"attack", "proj", "fire", "burst"},
            "vfx": {
                "donor_fxc": "fc_ra_explosionarrow",
                "fire_fx_suffix": "G1.Fire",
                "fire_fx_bone": "bip01 r finger11",
                "ammo_fx_suffix": "G1.ammo",
                "ammo_bone": "bip01 r finger11",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "FX_Hit_fix",
                "ammo_fx_type": 0,
                "hit_fx_attacker_oriented": 1,
            },
        },
        {
            "tags": {"attack", "proj", "heavy", "charge", "aoe", "fire"},
            "vfx": {
                "donor_fxc": "fc_ra_massexplosionarrow",
                "cast_fx_suffix": "G1.cast",
                "cast_fx_bone": "foot",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "bip01 r finger11",
                "ammo_fx_suffix": "G1.ammo",
                "ammo_bone": "bip01 r finger11",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "foot",
                "ammo_fx_type": 0,
                "hit_fx_attacker_oriented": 1,
            },
        },
        {
            "tags": {"attack", "proj", "burst", "wind", "water"},
            "vfx": {
                "donor_fxc": "fc_ra_finalfire",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "bip01 r finger11",
                "ammo_fx_suffix": "G1.ammo",
                "ammo_bone": "bip01 r finger11",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "FX_Hit_fix",
                "ammo_fx_type": 0,
                "hit_fx_attacker_oriented": 1,
            },
        },
        {
            "tags": {"attack", "proj", "dark", "debuff"},
            "vfx": {
                "donor_fxc": "fc_ra_drainshot",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "Bip01 L Finger2",
                "ammo_fx_suffix": "G1.ammo",
                "ammo_bone": "Bip01 R Finger2",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "FX_Hit_fix",
                "ammo_fx_type": 0,
                "hit_fx_attacker_oriented": 1,
            },
        },
        {
            "tags": {"attack", "proj", "light", "earth", "debuff"},
            "vfx": {
                "donor_fxc": "fc_ra_sealingarrow",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "Bip01 L Finger2",
                "ammo_fx_suffix": "G1.ammo",
                "ammo_bone": "bip01 r finger11",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "FX_Hit_fix",
                "ammo_fx_type": 0,
                "hit_fx_attacker_oriented": 1,
            },
        },
        {
            "tags": {"attack", "proj", "aoe", "multi"},
            "vfx": {
                "donor_fxc": "FC_RA_Arrowstorm",
                "fire_fx_suffix": "Arrowstorm.fire",
                "fire_fx_bone": "Bip01 R Finger2",
                "ammo_fx_suffix": "Arrowstorm.ammo",
                "ammo_bone": "Bip01 R Hand",
                "hit_fx_suffix": "Arrowstorm.hit",
                "hit_fx_bone": "FX_Hit_fix",
                "ammo_fx_type": 0,
                "hit_fx_attacker_oriented": 1,
            },
        },
        {
            "tags": {"buff", "heal", "shield"},
            "vfx": {
                "donor_fxc": "fc_ra_restorewing",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "FX_HIT_fix",
            },
        },
    ],
    "SORCERER": [
        {
            "tags": {"attack", "proj", "fire", "aoe", "heavy"},
            "vfx": {
                "donor_fxc": "FC_WI_MagicalFlame",
                "cast_fx_suffix": "G1.cast",
                "cast_fx_bone": "GB_FINGER",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "GB_FINGER",
                "ammo_fx_suffix": "G1.ammo",
                "ammo_bone": "ground",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "ground",
                "ammo_fx_type": 0,
                "hit_fx_attacker_oriented": 1,
            },
        },
        {
            "tags": {"attack", "proj", "water", "ice", "aoe"},
            "vfx": {
                "donor_fxc": "FC_WI_ZeroPoint",
                "cast_fx_suffix": "G1.cast",
                "cast_fx_bone": "Bip01 R finger11",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "bip01 r finger11",
                "ammo_fx": "FC_WI_IceLance.G1.ammo",
                "ammo_bone": "bip01 r finger11",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "FX_HIT_fix",
                "ammo_fx_type": 0,
                "hit_fx_attacker_oriented": 1,
            },
        },
        {
            "tags": {"attack", "fire", "heavy", "burst"},
            "vfx": {
                "donor_fxc": "fc_wi_flamestrike",
                "cast_fx_suffix": "G1.cast",
                "cast_fx_bone": "GB_FINGER",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "GB_FINGER",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "FX_HIT_fix",
            },
        },
        {
            "tags": {"attack", "fire", "aoe", "burst"},
            "vfx": {
                "donor_fxc": "FC_WI_ChainBurn",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "GB_FINGER",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "FX_Hit_fix",
            },
        },
        {
            "tags": {"attack", "wind", "lightning", "beam"},
            "vfx": {
                "donor_fxc": "fc_wi_windcutter",
                "cast_fx_suffix": "G1.cast",
                "cast_fx_bone": "GB_FINGER",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "GB_FINGER",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "fx_hit_fix",
            },
        },
        {
            "tags": {"attack", "wind", "water", "aoe", "heavy", "ground"},
            "vfx": {
                "donor_fxc": "fc_wi_raisingstorm",
                "cast_fx_suffix": "G1.cast",
                "cast_fx_bone": "GB_FINGER",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "foot",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "fx_hit_fix",
            },
        },
        {
            "tags": {"attack", "proj", "light", "dark", "earth"},
            "vfx": {
                "donor_fxc": "fc_wi_magicalchain",
                "cast_fx_suffix": "G1.cast",
                "cast_fx_bone": "Bip01 R finger11",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "bip01 r finger11",
                "ammo_fx_suffix": "G1.ammo",
                "ammo_bone": "bip01 r finger11",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "fx_hit_fix",
                "ammo_fx_type": 0,
                "hit_fx_attacker_oriented": 1,
            },
        },
        {
            "tags": {"buff", "shield", "heal"},
            "vfx": {
                "donor_fxc": "FC_EL_EtherInfusion",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "ground",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "ground",
            },
        },
    ],
    "SPIRIT_MASTER": [
        {
            "tags": {"attack", "proj", "water", "ice", "aoe"},
            "vfx": {
                "donor_fxc": "FC_WI_ZeroPoint",
                "cast_fx_suffix": "G1.cast",
                "cast_fx_bone": "Bip01 R finger11",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "bip01 r finger11",
                "ammo_fx": "FC_WI_IceLance.G1.ammo",
                "ammo_bone": "bip01 r finger11",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "FX_HIT_fix",
                "ammo_fx_type": 0,
                "hit_fx_attacker_oriented": 1,
            },
        },
        {
            "tags": {"attack", "debuff", "dark", "fire", "aoe", "heavy"},
            "vfx": {
                "donor_fxc": "fc_el_hellcurse",
                "cast_fx_suffix": "G1.cast",
                "cast_fx_bone": "GB_FINGER",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "GB_FINGER",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "foot",
            },
        },
        {
            "tags": {"attack", "dark", "beam", "burst"},
            "vfx": {
                "donor_fxc": "fc_el_counthpmpdrain",
                "cast_fx_suffix": "G1.cast",
                "cast_fx_bone": "Rwaist_bone",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "Rwaist_bone",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "fx_hit_fix",
            },
        },
        {
            "tags": {"attack", "debuff", "earth", "wind"},
            "vfx": {
                "donor_fxc": "FC_EL_Bind",
                "cast_fx_suffix": "G1.cast",
                "cast_fx_bone": "GB_FINGER",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "GB_FINGER",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "FX_HIT_pos",
            },
        },
        {
            "tags": {"attack", "debuff", "dark", "burst"},
            "vfx": {
                "donor_fxc": "fc_el_despaircurse",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "GB_FINGER",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "FX_HIT_fix",
            },
        },
        {
            "tags": {"attack", "debuff", "aoe", "ground"},
            "vfx": {
                "donor_fxc": "fc_el_enervationcurse",
                "cast_fx_suffix": "G1.cast",
                "cast_fx_bone": "Rwaist_bone",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "GB_FINGER",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "ground",
            },
        },
        {
            "tags": {"buff", "shield", "heal"},
            "vfx": {
                "donor_fxc": "FC_EL_EtherInfusion",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "ground",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "ground",
            },
        },
    ],
    "CLERIC": [
        {
            "tags": {"attack", "proj", "beam", "wind", "lightning", "water"},
            "vfx": {
                "donor_fxc": "fc_pr_calllightning",
                "cast_fx_suffix": "G1.cast",
                "cast_fx_bone": "GB_FINGER",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "GB_FINGER",
                "ammo_fx": "fc_pr_HarshPain.G1.ammo",
                "ammo_bone": "Bip01 R Hand",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "FX_HIT_pos",
                "ammo_fx_type": 0,
                "hit_fx_attacker_oriented": 1,
            },
        },
        {
            "tags": {"attack", "proj", "light", "fire", "burst"},
            "vfx": {
                "donor_fxc": "fc_pr_holyexplosion",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "GB_FINGER",
                "ammo_fx_suffix": "G1.ammo",
                "ammo_bone": "Bip01 R Hand",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "FX_HIT",
                "ammo_fx_type": 0,
                "hit_fx_attacker_oriented": 1,
            },
        },
        {
            "tags": {"attack", "light", "burst", "dark"},
            "vfx": {
                "donor_fxc": "fc_PR_RaiseRepentance",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "Rwaist_bone",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "FX_Hit_fix",
            },
        },
        {
            "tags": {"attack", "earth", "aoe", "ground", "heavy"},
            "vfx": {
                "donor_fxc": "FC_PR_Tremor",
                "cast_fx_suffix": "G1.cast",
                "cast_fx_bone": "GB_FINGER",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "GB_FINGER",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "ground",
            },
        },
        {
            "tags": {"attack", "light", "heavy", "aoe"},
            "vfx": {
                "donor_fxc": "FC_PR_Holyword",
                "cast_fx_suffix": "G1.cast",
                "cast_fx_bone": "GB_FINGER",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "GB_FINGER",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "ground",
            },
        },
        {
            "tags": {"heal", "aoe", "buff"},
            "vfx": {
                "donor_fxc": "fc_pr_holylightwave",
                "cast_fx_suffix": "G1.cast",
                "cast_fx_bone": "Rwaist_bone",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "FX_HIT",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "foot",
            },
        },
        {
            "tags": {"heal", "buff", "shield"},
            "vfx": {
                "donor_fxc": "fc_pr_holylight",
                "cast_fx_suffix": "G1.cast",
                "cast_fx_bone": "Rwaist_bone",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "bip01 spine1_fix",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "ground",
            },
        },
    ],
    "CHANTER": [
        {
            "tags": {"attack", "melee", "proj", "wave", "aoe"},
            "vfx": {
                "donor_fxc": "FC_CH_PowerAttack",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "weapongroup",
                "ammo_fx_suffix": "G1.ammo",
                "ammo_bone": "ground",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "foot",
                "ammo_fx_type": 0,
                "hit_fx_attacker_oriented": 1,
                "trail_tex": "fxtrail_skill_c",
            },
        },
        {
            "tags": {"attack", "melee", "proj", "heavy", "slam"},
            "vfx": {
                "donor_fxc": "FC_CH_Strike",
                "fire_fx_suffix": "mortal.fire",
                "fire_fx_bone": "weapongroup",
                "ammo_fx_suffix": "mortal.ammo",
                "ammo_bone": "ground",
                "hit_fx_suffix": "mortal.hit",
                "hit_fx_bone": "ground",
                "ammo_fx_type": 0,
                "hit_fx_attacker_oriented": 1,
                "trail_tex": "fxtrail_skill_c",
            },
        },
        {
            "tags": {"attack", "melee", "flurry", "wind"},
            "vfx": {
                "donor_fxc": "FC_CH_Sonic",
                "fire_fx_suffix": "G2.chainatk2_fire",
                "fire_fx_bone": "weapongroup",
                "hit_fx_suffix": "G2.chainatk2_hit",
                "hit_fx_bone": "FX_HIT_fix",
                "trail_tex": "fxtrail_skill_c",
            },
        },
        {
            "tags": {"attack", "melee", "aoe", "ground", "earth"},
            "vfx": {
                "donor_fxc": "fc_ch_soaredrock",
                "fire_fx_suffix": "SoaredRock.fire",
                "fire_fx_bone": "weapongroup",
                "hit_fx_suffix": "SoaredRock.hit",
                "hit_fx_bone": "ground",
                "trail_tex": "fxtrail_skill_c",
            },
        },
        {
            "tags": {"attack", "melee", "pierce", "burst"},
            "vfx": {
                "donor_fxc": "fc_ch_rapidthrust",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "weapongroup",
                "hit_fx_suffix": "G1.hit",
                "hit_fx_bone": "FX_HIT_fix",
                "trail_tex": "fxtrail_skill_c",
            },
        },
        {
            "tags": {"buff", "shield"},
            "vfx": {
                "donor_fxc": "fc_ch_wall",
                "fire_fx_suffix": "Angelic.fire",
                "fire_fx_bone": "Bip01 R Finger2",
                "hit_fx_suffix": "Angelic.hit",
                "hit_fx_bone": "foot",
            },
        },
        {
            "tags": {"heal", "buff"},
            "vfx": {
                "donor_fxc": "FC_CH_Providence",
                "cast_fx_suffix": "G1.cast",
                "cast_fx_bone": "ground",
                "fire_fx_suffix": "G1.fire",
                "fire_fx_bone": "ground",
                "hit_fx_suffix": "G1.Hit",
                "hit_fx_bone": "ground",
            },
        },
    ],
}


def load_local_paths(**overrides: str | Path | None) -> dict[str, str]:
    """Load non-committed external tool paths from overrides, env vars, or %LOCALAPPDATA%."""
    data: dict[str, str] = {}
    local_app = os.environ.get("LOCALAPPDATA")
    if local_app:
        cfg_file = Path(local_app) / "AionCustomSkills" / "local-paths.json"
        if cfg_file.is_file():
            loaded = json.loads(cfg_file.read_text(encoding="utf-8"))
            if isinstance(loaded, dict):
                data.update({str(k): str(v) for k, v in loaded.items() if v is not None})

    env_map = {
        "uex_exe": os.environ.get("AION2_UEX_EXE"),
        "uex_config": os.environ.get("AION2_UEX_CONFIG") or os.environ.get("UEX_PROFILES"),
        "uex_profile": os.environ.get("AION2_UEX_PROFILE"),
        "workspace_root": os.environ.get("AION_DEV_WORKSPACE"),
        "client_dir": os.environ.get("AION_CLIENT_DIR"),
        "server_deploy_dir": os.environ.get("AION_SERVER_DEPLOY"),
    }
    for k, val in env_map.items():
        if val:
            data[k] = val
    for k, val in overrides.items():
        if val is not None:
            data[k] = str(val)
    data.setdefault("uex_profile", "aion2")
    return data


class UexSession:
    """Line-delimited JSON IPC client for a persistent uex.exe serve process."""

    def __init__(self, uex_exe: str | Path, uex_config: str | Path, profile: str = "aion2"):
        self.uex_exe = Path(uex_exe)
        self.uex_config = Path(uex_config)
        self.profile = profile
        if not self.uex_exe.is_file():
            raise FileNotFoundError(
                f"uex.exe not found at {self.uex_exe}; configure %LOCALAPPDATA%\\AionCustomSkills\\local-paths.json"
            )
        if not self.uex_config.exists():
            raise FileNotFoundError(
                f"uex config not found at {self.uex_config}; configure %LOCALAPPDATA%\\AionCustomSkills\\local-paths.json"
            )
        self._proc: subprocess.Popen[str] | None = None
        self._next_id = 1
        self._list_cache: dict[str, list[dict]] = {}
        self._dat_status_cache: str | None = None

    def __enter__(self) -> "UexSession":
        self._proc = subprocess.Popen(
            [str(self.uex_exe), "--config", str(self.uex_config), "serve"],
            stdin=subprocess.PIPE,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            text=True,
            encoding="utf-8",
            bufsize=1,
        )
        assert self._proc.stdout is not None
        ready = self._proc.stdout.readline().strip()
        if not ready:
            stderr = self._proc.stderr.read() if self._proc.stderr else ""
            raise RuntimeError(f"uex serve exited before ready: {stderr}")
        parsed = json.loads(ready)
        if not parsed.get("ok"):
            raise RuntimeError(f"uex serve init failed: {parsed}")
        return self

    def __exit__(self, exc_type, exc, tb) -> None:
        if self._proc is None:
            return
        try:
            if self._proc.poll() is None and self._proc.stdin:
                self._proc.stdin.write(json.dumps({"id": self._next_id, "cmd": "shutdown"}) + "\n")
                self._proc.stdin.flush()
                self._proc.wait(timeout=5)
        except Exception:
            self._proc.kill()
        finally:
            self._proc = None

    def request(self, cmd: str, profile: str | None = None, **args: object) -> object:
        if self._proc is None or self._proc.stdin is None or self._proc.stdout is None:
            raise RuntimeError("UexSession must be used inside a 'with' context")
        rid = self._next_id
        self._next_id += 1
        req = {"id": rid, "cmd": cmd, "profile": profile or self.profile, "args": args}
        self._proc.stdin.write(json.dumps(req) + "\n")
        self._proc.stdin.flush()
        line = self._proc.stdout.readline()
        if not line:
            stderr = self._proc.stderr.read() if self._proc.stderr else ""
            raise RuntimeError(f"uex serve EOF on {cmd}: {stderr}")
        resp = json.loads(line)
        if not resp.get("ok"):
            raise RuntimeError(f"uex {cmd} error: {resp.get('error')}")
        return resp["result"]

    def list(self, path: str) -> list[dict]:
        if path not in self._list_cache:
            self._list_cache[path] = list(self.request("list", path=path))  # type: ignore[arg-type]
        return list(self._list_cache[path])

    def search(self, pattern: str, regex: bool = False, limit: int = 200) -> dict:
        return dict(self.request("search", pattern=pattern, regex=regex, limit=limit))  # type: ignore[arg-type]

    def preview(self, asset: str, max_bytes: int = 200_000) -> str:
        return str(self.request("preview", asset=asset, maxBytes=max_bytes))

    def preview_texture(self, asset: str, out_path: Path) -> Path:
        out_path.parent.mkdir(parents=True, exist_ok=True)
        res = str(self.request("preview-texture", asset=asset, out=str(out_path)))
        return Path(res)

    def export_anim(self, asset: str, out_path: Path) -> dict:
        out_path.parent.mkdir(parents=True, exist_ok=True)
        res = self.request("export-anim", asset=asset, out=str(out_path))
        return dict(res)  # type: ignore[arg-type]


def normalize_aion2_class(class_name: str) -> str:
    key = class_name.strip().upper().replace(" ", "_")
    aliases = {"ELEMENTALIST": "SPIRIT_MASTER", "SM": "SPIRIT_MASTER", "SORC": "SORCERER", "SIN": "ASSASSIN", "GLAD": "GLADIATOR"}
    key = aliases.get(key, key)
    if key not in AION2_CLASSES:
        raise ValueError(f"Unsupported Aion 2 class {class_name!r}; valid: {sorted(AION2_CLASSES)}")
    return key


def parse_aion2_skill_ref(
    skill_id: int | None = None,
    class_name: str | None = None,
    slot: int | None = None,
    passive: bool = False,
) -> tuple[str, int, bool]:
    """Resolve (AION2_CLASS, slot_num, is_passive) from an 8-digit Aion 2 ID or class/slot."""
    if skill_id is not None:
        prefix = skill_id // 1_000_000
        if prefix not in _PREFIX_TO_CLASS:
            raise ValueError(f"Unknown Aion 2 class prefix {prefix} in skill ID {skill_id}")
        slot_num = (skill_id // 10_000) % 100
        if slot_num <= 0:
            raise ValueError(f"Cannot derive skill slot from Aion 2 skill ID {skill_id}")
        inferred_class = _PREFIX_TO_CLASS[prefix]
        if class_name and normalize_aion2_class(class_name) != inferred_class:
            raise ValueError(f"Skill ID {skill_id} belongs to {inferred_class}, not {class_name}")
        return inferred_class, slot_num, passive
    if not class_name or slot is None:
        raise ValueError("Provide either Aion 2 skill ID (--id) or both --class and --slot")
    return normalize_aion2_class(class_name), int(slot), passive


def _resolve_icon_asset(icon_names: set[str], icon_prefix: str, slot: int, passive: bool) -> str | None:
    candidates = (
        [
            f"{icon_prefix}_SKILL_Passive_{slot:03d}.uasset",
            f"{icon_prefix}_Passive_{slot:03d}.uasset",
        ]
        if passive
        else [f"{icon_prefix}_SKILL_{slot:03d}.uasset"]
    )
    by_ci = {n.lower(): n for n in icon_names}
    for cand in candidates:
        if cand.lower() in by_ci:
            return f"{ICON_DIR_VPATH}/{by_ci[cand.lower()]}"
    return None


def list_class_skills(session: UexSession, class_name: str) -> list[dict]:
    """Enumerate extractable Aion 2 active & passive skill slots for an Aion 2 class."""
    cls = normalize_aion2_class(class_name)
    meta = AION2_CLASSES[cls]
    prefix = meta["icon_prefix"]
    act_cls = meta["act_class"]
    id_pfx = meta["id_prefix"]

    icons = {e["name"] for e in session.list(ICON_DIR_VPATH) if not e.get("dir")}
    acts = {e["name"].lower() for e in session.list(f"AION2/Content/Act/Player/{meta['act_dir']}/{meta['wpn_dir']}") if not e.get("dir")}
    projs = {e["name"].lower() for e in session.list(PROJECTILE_VPATH) if not e.get("dir")}
    hits = {e["name"].lower() for e in session.list(COMBAT_FX_VPATH) if not e.get("dir")}

    rows: list[dict] = []
    act_re = re.compile(rf"^{re.escape(prefix)}_SKILL_(\d+)\.uasset$", re.IGNORECASE)
    pas_re = re.compile(rf"^{re.escape(prefix)}(?:_SKILL)?_Passive_(\d+)\.uasset$", re.IGNORECASE)

    for fname in sorted(icons):
        m_act = act_re.match(fname)
        m_pas = pas_re.match(fname) if not m_act else None
        if not m_act and not m_pas:
            continue
        is_pas = m_pas is not None
        slot = int((m_pas or m_act).group(1))  # type: ignore[union-attr]
        a2_id = None if is_pas else int(f"{id_pfx}{slot:02d}0000")
        stem = f"{act_cls}_Skill{slot:03d}".lower()
        rows.append({
            "class": cls,
            "aion2_id": a2_id,
            "slot": slot,
            "passive": is_pas,
            "icon_asset": f"{ICON_DIR_VPATH}/{fname}",
            "has_act": f"{stem}.uasset" in acts,
            "has_casting": f"{stem}_casting.uasset" in acts or f"{stem}_charging.uasset" in acts,
            "has_projectile": any(p.startswith(f"proj_{stem}") for p in projs),
            "has_hit": any(h.startswith(f"se_{stem}_hit") for h in hits),
        })
    rows.sort(key=lambda r: (r["passive"], r["slot"]))
    return rows


def _ue_asset_to_vpath(asset_ref: str | None) -> str | None:
    if not asset_ref or "/Game/" not in asset_ref:
        return None
    rel = asset_ref.split("/Game/", 1)[1].split(".", 1)[0].strip("/")
    return f"Aion2/Content/{rel}.uasset"


def _extract_act_montages(session: UexSession, act_vpath: str | None) -> tuple[str | None, str | None]:
    if not act_vpath:
        return None, None
    try:
        exps = json.loads(session.preview(act_vpath, max_bytes=200_000))
    except Exception:
        return None, None
    for exp in exps:
        if exp.get("Type") == "AionActTask_Animation":
            props = exp.get("Properties") or {}
            m = _ue_asset_to_vpath((props.get("AnimMontageAssetForMale") or {}).get("AssetPathName"))
            f = _ue_asset_to_vpath((props.get("AnimMontageAssetForFemale") or {}).get("AssetPathName"))
            return m, f
    return None, None


def inspect_aion2_skill(
    session: UexSession,
    class_name: str,
    slot: int,
    passive: bool = False,
) -> dict:
    """Inspect Aion 2 icon, Act/Design/Fx/Projectile/Hit assets for a given class + slot."""
    cls = normalize_aion2_class(class_name)
    meta = AION2_CLASSES[cls]
    act_cls = meta["act_class"]
    slot_tag = f"Skill{slot:03d}"

    icons = {e["name"] for e in session.list(ICON_DIR_VPATH) if not e.get("dir")}
    icon_asset = _resolve_icon_asset(icons, meta["icon_prefix"], slot, passive)

    act_dir_vpath = f"AION2/Content/Act/Player/{meta['act_dir']}/{meta['wpn_dir']}"
    fx_act_dir_vpath = f"AION2/Content/FX/Act/Player/{meta['act_dir']}/{meta['wpn_dir']}"
    snd_act_dir_vpath = f"AION2/Content/Sound/Act/Player/{meta['act_dir']}/{meta['wpn_dir']}"
    act_files = {e["name"].lower(): e["name"] for e in session.list(act_dir_vpath) if not e.get("dir")}
    try:
        fx_act_files = {e["name"].lower(): e["name"] for e in session.list(fx_act_dir_vpath) if not e.get("dir")}
    except Exception:
        fx_act_files = {}
    try:
        snd_act_files = {e["name"].lower(): e["name"] for e in session.list(snd_act_dir_vpath) if not e.get("dir")}
    except Exception:
        snd_act_files = {}
    proj_files = {e["name"].lower(): e["name"] for e in session.list(PROJECTILE_VPATH) if not e.get("dir")}
    combat_files = {e["name"].lower(): e["name"] for e in session.list(COMBAT_FX_VPATH) if not e.get("dir")}

    act_key = f"{act_cls}_{slot_tag}".lower()
    fly_act_key = f"{act_cls}_Fly_{slot_tag}".lower()
    act_asset = f"{act_dir_vpath}/{act_files[act_key + '.uasset']}" if f"{act_key}.uasset" in act_files else None
    fly_act_asset = f"{act_dir_vpath}/{act_files[fly_act_key + '.uasset']}" if f"{fly_act_key}.uasset" in act_files else None
    design_asset = f"{act_dir_vpath}/{act_files[act_key + '_design.uasset']}" if f"{act_key}_design.uasset" in act_files else None
    fx_asset = f"{fx_act_dir_vpath}/{fx_act_files[act_key + '_fx.uasset']}" if f"{act_key}_fx.uasset" in fx_act_files else None
    sound_asset = f"{snd_act_dir_vpath}/{snd_act_files[act_key + '_sound.uasset']}" if f"{act_key}_sound.uasset" in snd_act_files else None

    m_ground, f_ground = _extract_act_montages(session, act_asset)
    m_fly, f_fly = _extract_act_montages(session, fly_act_asset)

    def _is_windup_montage(vpath: str | None) -> bool:
        if not vpath:
            return False
        low = vpath.lower()
        return low.endswith("_charging_am.uasset") or low.endswith("_start_am.uasset")

    # Extract windup/cast/channeling loop montages first when present
    m_cast = f_cast = mf_cast = ff_cast = None
    for sfx in ("_charging.uasset", "_casting.uasset", "_loop.uasset", "_start.uasset"):
        if m_cast is None and f_cast is None and f"{act_key}{sfx}" in act_files:
            m_cast, f_cast = _extract_act_montages(session, f"{act_dir_vpath}/{act_files[act_key + sfx]}")
        if mf_cast is None and ff_cast is None and f"{fly_act_key}{sfx}" in act_files:
            mf_cast, ff_cast = _extract_act_montages(session, f"{act_dir_vpath}/{act_files[fly_act_key + sfx]}")

    if _is_windup_montage(f_ground) or _is_windup_montage(m_ground):
        m_cast = m_cast or m_ground
        f_cast = f_cast or f_ground

    # Probe sibling release Act files when base act_asset lacks a release montage
    release_suffixes = (
        "_shot1.uasset", "_shot0.uasset", "_max.uasset", "_smash.uasset",
        "_charge.uasset", "_02.uasset", "_end.uasset", "_sub.uasset", "_t1.uasset",
    )
    if (not m_ground and not f_ground) or _is_windup_montage(f_ground) or _is_windup_montage(m_ground):
        for sfx in release_suffixes:
            cand_k = f"{act_key}{sfx}"
            if cand_k in act_files:
                cm, cf = _extract_act_montages(session, f"{act_dir_vpath}/{act_files[cand_k]}")
                if (cm or cf) and not (_is_windup_montage(cm) or _is_windup_montage(cf)):
                    m_ground, f_ground = cm, cf
                    break
    if (not m_fly and not f_fly) or _is_windup_montage(f_fly) or _is_windup_montage(m_fly):
        for sfx in release_suffixes:
            cand_k = f"{fly_act_key}{sfx}"
            if cand_k in act_files:
                cm, cf = _extract_act_montages(session, f"{act_dir_vpath}/{act_files[cand_k]}")
                if (cm or cf) and not (_is_windup_montage(cm) or _is_windup_montage(cf)):
                    m_fly, f_fly = cm, cf
                    break

    # Direct AM folder fallback (e.g., Cleric Skill025 where Act only contains AionActContainer)
    if not m_ground and not f_ground:
        for pc_tag, is_f in (("GF", True), ("GM", False)):
            am_dir = f"AION2/Content/Character/Player/{pc_tag}/Ani/{act_cls}/{meta['wpn_dir']}/AM"
            try:
                am_files = {e["name"].lower(): e["name"] for e in session.list(am_dir) if not e.get("dir")}
            except Exception:
                am_files = {}
            target_am = f"{pc_tag.lower()}_{act_cls.lower()}_{meta['wpn_dir'].lower()}_{slot_tag.lower()}_am.uasset"
            if target_am in am_files:
                vpath = f"{am_dir}/{am_files[target_am]}"
                if is_f:
                    f_ground = vpath
                else:
                    m_ground = vpath

    proj_matches = sorted(f"{PROJECTILE_VPATH}/{v}" for k, v in proj_files.items() if k.startswith(f"proj_{act_key}") and not k.endswith("_design.uasset"))
    hit_matches = sorted(f"{COMBAT_FX_VPATH}/{v}" for k, v in combat_files.items() if k.startswith(f"se_{act_key}") and "_hit" in k and not k.endswith("_design.uasset"))

    cast_time_hint_ms = 0
    release_time_ms = 0
    endure_end_ms = 0
    fx_task_types: list[str] = []
    sound_events: list[dict] = []
    sound_shot_times: list[float] = []
    if design_asset:
        try:
            d_exports = json.loads(session.preview(design_asset, max_bytes=120_000))
            for exp in d_exports:
                for sec in (exp.get("Properties") or {}).get("Sections") or []:
                    for link in sec.get("TaskLinks") or []:
                        tname = str((link.get("TaskBase") or {}).get("ObjectName", ""))
                        at_ms = int(round(float(link.get("ActivationTime", 0.0)) * 1000))
                        if "EndureEnd" in tname:
                            endure_end_ms = max(endure_end_ms, at_ms)
        except Exception:
            pass

    if fx_asset:
        try:
            f_exports = json.loads(session.preview(fx_asset, max_bytes=150_000))
            fx_task_types = sorted({
                str(exp.get("Type", "")).replace("AionActTask_", "")
                for exp in f_exports
                if str(exp.get("Type", "")).startswith("AionActTask_")
            })
            times: list[float] = []
            for exp in f_exports:
                for sec in (exp.get("Properties") or {}).get("Sections") or []:
                    for link in sec.get("TaskLinks") or []:
                        t = float(link.get("ActivationTime", 0.0))
                        if t > 0.05:
                            times.append(t)
            if times:
                release_time_ms = int(round(min(times) * 1000))
        except Exception:
            pass

    if sound_asset:
        try:
            s_exports = json.loads(session.preview(sound_asset, max_bytes=60_000))
            by_name: dict[str, str] = {}
            for exp in s_exports:
                if exp.get("Type") == "AionActTask_AkPostEvent":
                    raw_ev = str(((exp.get("Properties") or {}).get("Event") or {}).get("ObjectName", ""))
                    ev_name = raw_ev.split("'")[-2] if "'" in raw_ev else raw_ev
                    if exp.get("Name") and ev_name:
                        by_name[str(exp["Name"])] = ev_name
            for exp in s_exports:
                for sec in (exp.get("Properties") or {}).get("Sections") or []:
                    for link in sec.get("TaskLinks") or []:
                        tb = str((link.get("TaskBase") or {}).get("ObjectName", ""))
                        t = round(float(link.get("ActivationTime", 0.0)), 6)
                        for nm, ev in by_name.items():
                            if nm in tb:
                                sound_events.append({"time": t, "event": ev})
                                ev_low = ev.lower()
                                if any(k in ev_low for k in ("_shot", "_fire", "_hit", "_atk", "_g1_", "_g2_")) and "_ca_" not in ev_low:
                                    sound_shot_times.append(t)
            sound_shot_times.sort()
        except Exception:
            pass

    has_casting = f"{act_key}_casting.uasset" in act_files
    has_charging = f"{act_key}_charging.uasset" in act_files
    has_channeling = f"{act_key}_channeling.uasset" in act_files or f"{act_key}_loop.uasset" in act_files

    if has_channeling:
        cast_time_hint_ms = 1200
    elif has_charging or has_casting:
        cast_time_hint_ms = 1000

    # Opportunistic Skill.dat check (cached on UexSession; non-fatal if key_manifest keys rotated).
    cached_dat = getattr(session, "_dat_status_cache", None)
    if cached_dat is not None:
        dat_status = cached_dat
    else:
        try:
            session.preview("AION2/Content/Data/Table/Skill.dat", max_bytes=1024)
            dat_status = "readable"
        except Exception as exc:
            dat_status = f"encrypted ({str(exc).splitlines()[0][:120]})"
        if hasattr(session, "_dat_status_cache"):
            session._dat_status_cache = dat_status

    return {
        "class": cls,
        "aion2_id": None if passive else int(f"{meta['id_prefix']}{slot:02d}0000"),
        "slot": slot,
        "passive": passive,
        "icon_asset": icon_asset,
        "act_asset": act_asset,
        "fly_act_asset": fly_act_asset,
        "animations": {
            "male": m_ground,
            "female": f_ground,
            "fly_male": m_fly,
            "fly_female": f_fly,
        },
        "cast_animations": {
            "male": m_cast,
            "female": f_cast,
            "fly_male": mf_cast,
            "fly_female": ff_cast,
        },
        "design_asset": design_asset,
        "fx_asset": fx_asset,
        "sound_asset": sound_asset,
        "fx_task_types": fx_task_types,
        "sound_events": sound_events,
        "sound_shot_times": sound_shot_times,
        "projectile_assets": proj_matches,
        "hit_assets": hit_matches,
        "has_casting": has_casting,
        "has_charging": has_charging,
        "has_channeling": has_channeling,
        "timing_ms": {
            "cast_hint": cast_time_hint_ms,
            "fx_release_hint": release_time_ms,
            "endure_end": endure_end_ms,
        },
        "dat_status": dat_status,
    }


def extract_aion2_icon(
    session: UexSession,
    class_name: str,
    slot: int,
    out_png: Path,
    passive: bool = False,
    icon_asset_override: str | None = None,
) -> Path:
    """Export official Aion 2 skill icon UTexture directly as PNG."""
    cls = normalize_aion2_class(class_name)
    meta = AION2_CLASSES[cls]
    asset = icon_asset_override
    if not asset:
        icons = {e["name"] for e in session.list(ICON_DIR_VPATH) if not e.get("dir")}
        asset = _resolve_icon_asset(icons, meta["icon_prefix"], slot, passive)
    if not asset:
        raise FileNotFoundError(f"Aion 2 icon not found for {cls} slot {slot} (passive={passive})")
    out = session.preview_texture(asset, out_png)
    w, h, _ = decode_png_rgba(out.read_bytes())
    if w <= 0 or h <= 0:
        raise ValueError(f"Extracted Aion 2 icon PNG is invalid: {out}")
    return out


def sample_icon_accent_rgb(png_path: Path) -> list[int]:
    """Sample dominant vibrant accent color from an Aion 2 skill icon for VFX tinting."""
    w, h, rgba = decode_png_rgba(png_path.read_bytes())
    r_sum = g_sum = b_sum = weight_sum = 0.0
    for i in range(0, w * h * 4, 4):
        r, g, b, a = rgba[i], rgba[i + 1], rgba[i + 2], rgba[i + 3]
        if a < 64:
            continue
        mx = max(r, g, b) / 255.0
        mn = min(r, g, b) / 255.0
        _, s, v = colorsys.rgb_to_hsv(r / 255.0, g / 255.0, b / 255.0)
        if v < 0.25 or s < 0.20:
            continue
        weight = (s * v) * (a / 255.0)
        r_sum += r * weight
        g_sum += g * weight
        b_sum += b * weight
        weight_sum += weight
    if weight_sum <= 1e-6:
        return [255, 210, 140]
    raw_r = r_sum / weight_sum
    raw_g = g_sum / weight_sum
    raw_b = b_sum / weight_sum
    peak = max(raw_r, raw_g, raw_b, 1.0)
    scale = 255.0 / peak
    return [
        max(0, min(255, int(round(raw_r * scale)))),
        max(0, min(255, int(round(raw_g * scale)))),
        max(0, min(255, int(round(raw_b * scale)))),
    ]


def _slugify(text: str) -> str:
    slug = re.sub(r"[^a-z0-9]+", "_", text.strip().lower()).strip("_")
    return slug or "custom_skill"


def _camel_group(name: str) -> str:
    parts = re.findall(r"[A-Za-z0-9]+", name)
    return "AF_" + "".join(p[:1].upper() + p[1:] for p in parts)


_VFX_POOLS_JSON_CACHE: dict[str, list[dict]] | None = None


def _get_class_vfx_pool(cls: str) -> list[dict]:
    global _VFX_POOLS_JSON_CACHE
    if _VFX_POOLS_JSON_CACHE is None:
        pools_file = Path(__file__).with_name("aion2_vfx_pools.json")
        if pools_file.is_file():
            try:
                _VFX_POOLS_JSON_CACHE = json.loads(pools_file.read_text(encoding="utf-8"))
            except Exception:
                _VFX_POOLS_JSON_CACHE = {}
        else:
            _VFX_POOLS_JSON_CACHE = {}
    return (_VFX_POOLS_JSON_CACHE or {}).get(cls) or CLASS_VFX_POOLS.get(cls, [])


def _select_vfx_and_motion(
    cls: str,
    meta: dict,
    sub_type: str,
    has_projectile: bool,
    weapons: list[str],
    accent_rgb: list[int],
    fxc_stem: str,
    slug: str,
    cast_duration: int = 0,
    element: str = "NONE",
    is_aoe: bool = False,
    is_beam: bool = False,
    is_heavy: bool = False,
    used_donors_for_class: dict[str, int] | set[str] | None = None,
    motion_override: str | None = None,
    donor_fxc_override: str | None = None,
    skill_name: str = "",
) -> tuple[dict, dict]:
    if motion_override:
        motion = {"name": motion_override.lower()}
    elif sub_type in ("BUFF", "HEAL"):
        motion = {"name": str(meta.get("default_buff_motion") or "buff").lower()}
    elif cls == "TEMPLAR" and any(w in ("GREATSWORD", "POLEARM") for w in weapons):
        motion = {"name": "chainatk1"}
    else:
        motion = {"name": str(meta["default_attack_motion"]).lower()}

    pool = _get_class_vfx_pool(cls)
    if isinstance(used_donors_for_class, dict):
        used_counts = {k.lower(): int(v) for k, v in used_donors_for_class.items()}
    else:
        used_counts = {u.lower(): 1 for u in (used_donors_for_class or set())}

    if donor_fxc_override:
        ov_low = donor_fxc_override.lower()
        pool_match = next(
            (dict(p["vfx"]) for p in pool if str(p["vfx"].get("donor_fxc", "")).lower() == ov_low),
            None,
        )
        if pool_match is not None:
            base_vfx = pool_match
        else:
            atk_vfx = dict(meta["default_attack_vfx"])
            proj_vfx = dict(meta.get("default_proj_vfx") or atk_vfx)
            if ov_low == str(atk_vfx.get("donor_fxc", "")).lower():
                base_vfx = atk_vfx
            elif ov_low == str(proj_vfx.get("donor_fxc", "")).lower():
                base_vfx = proj_vfx
            elif has_projectile:
                base_vfx = {
                    **proj_vfx,
                    "donor_fxc": donor_fxc_override,
                    "fire_fx_suffix": "G1.Fire" if ov_low == "fc_ra_explosionarrow" else "G1.fire",
                    "ammo_fx_suffix": "G1.ammo",
                    "hit_fx_suffix": "G1.hit",
                }
            else:
                base_vfx = {"donor_fxc": donor_fxc_override, "fire_fx_suffix": "G1.fire", "hit_fx_suffix": "G1.hit"}
    elif pool:
        # Score every verified donor FXC in this class's pool by archetype fit + strict per-class uniqueness
        elem_low = element.lower()
        sub_low = sub_type.lower()
        want_support = sub_low in ("buff", "heal")
        name_words = [w.lower() for w in re.findall(r"[A-Za-z]{4,}", skill_name or slug)]
        best_vfx = None
        best_score = -100_000.0
        for idx, entry in enumerate(pool):
            tags = set(entry.get("tags") or set())
            evfx = entry["vfx"]
            donor_low = str(evfx.get("donor_fxc", "")).lower()
            kw = str(entry.get("keywords") or donor_low).lower()
            is_entry_support = bool(tags & {"buff", "heal", "shield"}) and "attack" not in tags
            score = -350.0 * used_counts.get(donor_low, 0)
            if "fixed_wing_mesh" in tags:
                score -= 500.0
            if want_support == is_entry_support:
                score += 45.0
            elif want_support and bool(tags & {"buff", "heal", "shield"}):
                score += 25.0
            if want_support:
                if sub_low in tags:
                    score += 20.0
            else:
                if has_projectile and "proj" in tags:
                    score += 24.0
                elif not has_projectile and "melee" in tags:
                    score += 14.0
                if is_aoe and (tags & {"aoe", "ground", "wave", "spin"}):
                    score += 12.0
                if is_beam and (tags & {"beam", "lightning"}):
                    score += 18.0
                if is_heavy and (tags & {"heavy", "slam", "burst", "charge"}):
                    score += 10.0
                if elem_low and elem_low != "none" and elem_low in tags:
                    score += 14.0
                if sub_low == "debuff" and "debuff" in tags:
                    score += 10.0
            for nw in name_words:
                if nw in kw:
                    score += 50.0
                elif nw[:4] in kw:
                    score += 20.0
            score += float(entry.get("richness", 40)) * 0.15 - idx * 0.01
            if score > best_score:
                best_score = score
                best_vfx = dict(evfx)
        base_vfx = best_vfx if best_vfx is not None else dict(meta["default_attack_vfx"])
    elif sub_type in ("BUFF", "HEAL") and meta.get("default_buff_vfx"):
        base_vfx = dict(meta["default_buff_vfx"])
    elif has_projectile and meta.get("default_proj_vfx"):
        base_vfx = dict(meta["default_proj_vfx"])
    else:
        base_vfx = dict(meta["default_attack_vfx"])

    if len(fxc_stem) > 20:
        prt_tag = f"{fxc_stem[:14]}_{zlib.crc32(slug.encode('utf-8')) & 0xFFFF:04x}"
        new_prt = f"sk_{prt_tag}"
    else:
        new_prt = f"skill_{fxc_stem}"
    vfx: dict = {
        "fxc_stem": fxc_stem,
        "new_prt": new_prt,
        "clone_all_prts": True,
        "colorize_rgb": accent_rgb,
        "scale_mul": 1.2,
        "fxc_scale_mul": 1.15,
        "texture_colorize": True,
        **base_vfx,
    }
    if cast_duration <= 0 and vfx.get("cast_fx_suffix"):
        vfx.pop("cast_fx_suffix", None)
        vfx.pop("cast_fx_bone", None)
        vfx["merge_cast_into_fire"] = True
    elif cast_duration > 0 and vfx.get("merge_cast_into_fire"):
        vfx.pop("merge_cast_into_fire", None)
        vfx.setdefault("cast_fx_suffix", "G1.cast")
        vfx.setdefault("cast_fx_bone", vfx.get("fire_fx_bone", "foot"))
    return motion, vfx


def _scale_effect_template(tmpl: dict, rank_idx: int, elem: str, eff_id_iter: list[int]) -> dict:
    """Instantiate one effect template for rank index i (0-based), scaling values and assigning effectid."""
    eff = dict(tmpl)
    etype = str(eff.get("type", "")).lower()
    if "value" in eff and isinstance(eff["value"], (int, float)):
        rate = float(eff.pop("rank_scale", 0.52 if etype in ("skillatk", "spellatkinstant", "healinstant", "shield") else 0.35))
        eff["value"] = int(round(float(eff["value"]) * (1.0 + rate * rank_idx)))
    if "changes" in eff and isinstance(eff["changes"], list):
        scaled_changes = []
        for ch in eff["changes"]:
            c2 = dict(ch)
            if "rank_delta" in c2:
                delta = int(c2.pop("rank_delta"))
                c2["value"] = int(c2["value"]) + delta * rank_idx
            scaled_changes.append(c2)
        eff["changes"] = scaled_changes
    needs_eid = etype not in ("skillatk", "spellatkinstant", "healinstant", "mphealinstant")
    if needs_eid and "effectid" not in eff and eff_id_iter:
        eff["effectid"] = eff_id_iter.pop(0)
    if etype in ("skillatk", "spellatkinstant", "bleed", "poison") and "element" not in eff and elem != "NONE":
        eff["element"] = elem
    return eff


def import_aion2_skill(
    *,
    uex_exe: str | Path,
    uex_config: str | Path,
    uex_profile: str = "aion2",
    packages_dir: Path = DEFAULT_PACKAGES_DIR,
    static_data_dir: Path = STATIC_DATA,
    extra_catalog: Path | None = None,
    skill_id: int | None = None,
    class_name: str | None = None,
    slot: int | None = None,
    passive: bool = False,
    spec_json: Path | None = None,
    name: str | None = None,
    slug: str | None = None,
    description: str | None = None,
    abnormal_description: str | None = None,
    sub_type: str | None = None,
    skill_type: str | None = None,
    element: str | None = None,
    acquisition: str = "autolearn+skillbook",
    ranks_count: int = 6,
    min_levels: list[int] | None = None,
    cooldown: int | None = None,
    cast_duration: int | None = None,
    target_range: int | None = None,
    aoe_radius: int | None = None,
    aoe_maxcount: int = 4,
    base_damage: int | None = None,
    base_mp: int | None = None,
    move_casting: bool | None = None,
    donor_fxc: str | None = None,
    motion_name: str | None = None,
    bleed_value: int | None = None,
    deboost_heal_pct: int | None = None,
    update_existing: bool = False,
    session: UexSession | None = None,
    _validate: bool = True,
) -> Path:
    """Import an Aion 2 skill using official Aion 2 icon/act/sound/fx assets and write a validated skill.json."""
    file_spec = json.loads(spec_json.read_text(encoding="utf-8")) if spec_json else {}
    cls, slot_num, is_pas = parse_aion2_skill_ref(
        skill_id=skill_id or file_spec.get("aion2_id"),
        class_name=class_name or file_spec.get("class"),
        slot=slot if slot is not None else file_spec.get("slot"),
        passive=passive or bool(file_spec.get("passive", False)),
    )
    meta = AION2_CLASSES[cls]
    resolved_a2_id = None if is_pas else int(f"{meta['id_prefix']}{slot_num:02d}0000")
    catalog_entry = (
        (load_aion2_catalog(extra_catalog).get("skills") or {}).get(str(resolved_a2_id), {})
        if resolved_a2_id
        else {}
    )
    spec = {**catalog_entry, **file_spec}

    cand_name = name or spec.get("name") or f"{cls.title().replace('_', ' ')} Skill {slot_num:03d}"
    cand_slug = slug or spec.get("slug") or _slugify(cand_name)

    # Protect custom handcrafted drill_dart package (14050000 / RANGER slot 5) from overwriting.
    drill_json = packages_dir / "drill_dart" / "skill.json"
    if (resolved_a2_id == 14050000 or cand_slug == "drill_dart") and drill_json.is_file():
        return drill_json

    existing_pkgs = load_packages(packages_dir)
    existing_match = None
    if resolved_a2_id is not None:
        existing_match = next(
            (p for p in existing_pkgs if (p.data.get("aion2_source") or {}).get("aion2_id") == resolved_a2_id),
            None,
        )
    if existing_match is None:
        slug_hit = next((p for p in existing_pkgs if p.slug == cand_slug), None)
        if slug_hit is not None:
            hit_id = (slug_hit.data.get("aion2_source") or {}).get("aion2_id")
            if hit_id is None or hit_id == resolved_a2_id:
                existing_match = slug_hit

    if existing_match is not None and not update_existing:
        raise FileExistsError(f"Package {existing_match.slug!r} already exists at {existing_match.folder}; pass --update to overwrite")

    if existing_match is not None:
        pkg_slug = existing_match.slug
    elif any(p.slug == cand_slug for p in existing_pkgs):
        pkg_slug = f"{cand_slug}_{cls.lower()}_{slot_num:02d}"
    else:
        pkg_slug = cand_slug

    shared_anim_cache = Path(os.environ.get("LOCALAPPDATA") or tempfile.gettempdir()) / "AionCustomSkills" / "anim_cache"

    def _extract_with(sess: UexSession) -> tuple[dict, str, str, Path, Path, dict]:
        insp = inspect_aion2_skill(sess, cls, slot_num, passive=is_pas)
        p_dir = packages_dir / pkg_slug
        p_dir.mkdir(parents=True, exist_ok=True)
        ic_out = p_dir / "icon.png"
        extract_aion2_icon(sess, cls, slot_num, ic_out, passive=is_pas, icon_asset_override=insp.get("icon_asset"))
        anim_probe_info: dict = {}
        probe_asset = (insp.get("animations") or {}).get("female") or (insp.get("animations") or {}).get("male")
        if probe_asset and not motion_name:
            try:
                shared_anim_cache.mkdir(parents=True, exist_ok=True)
                safe_name = str(probe_asset).replace("/", "__").replace(":", "_") + ".json"
                cached_json = shared_anim_cache / safe_name
                if not cached_json.is_file():
                    sess.export_anim(probe_asset, cached_json)
                a2_doc = json.loads(cached_json.read_text(encoding="utf-8"))
                fx_rel_ms = int((insp.get("timing_ms") or {}).get("fx_release_hint") or 0)
                endure_ms = int((insp.get("timing_ms") or {}).get("endure_end") or 0)
                anim_probe_info = analyze_aion2_anim(
                    a2_doc,
                    sound_shot_times=insp.get("sound_shot_times") or [],
                    fx_release_time=(fx_rel_ms / 1000.0) if fx_rel_ms > 0 else None,
                    endure_end_ms=endure_ms,
                )
            except Exception:
                anim_probe_info = {}
        return insp, cand_name, pkg_slug, p_dir, ic_out, anim_probe_info

    if session is not None:
        inspected, skill_name, pkg_slug, pkg_dir, icon_out, anim_probe = _extract_with(session)
    else:
        with UexSession(uex_exe, uex_config, uex_profile) as sess:
            inspected, skill_name, pkg_slug, pkg_dir, icon_out, anim_probe = _extract_with(sess)

    accent_rgb = sample_icon_accent_rgb(icon_out)
    fx_tasks = set(inspected.get("fx_task_types") or [])
    has_real_proj = bool(inspected["projectile_assets"])
    has_hits = bool(inspected["hit_assets"])
    is_beam = "BeamParticle" in fx_tasks
    is_charge = bool(inspected.get("has_charging"))
    is_channel = bool(inspected.get("has_channeling"))
    is_heavy = bool(fx_tasks & {"CameraShake", "PostProcess", "PostProcMaterial"}) or is_charge
    has_ground_fx = bool(fx_tasks & {"DecalParticle", "GeoParticle"})
    has_multi_hit = len(inspected["hit_assets"]) >= 4 or any("hit_add" in h.lower() for h in inspected["hit_assets"])
    is_magical = cls in ("SORCERER", "SPIRIT_MASTER", "CLERIC")

    # Forensic sub_type classification when not explicitly specified by catalog/CLI:
    # Aion 2 non-hostile buffs/heals have zero SE_*_Hit and zero Proj_* assets.
    if sub_type or spec.get("sub_type"):
        resolved_sub = str(sub_type or spec["sub_type"]).upper()
    elif is_pas:
        resolved_sub = "BUFF"
    elif not has_hits and not has_real_proj:
        resolved_sub = "HEAL" if (cls == "CLERIC" or (cls == "CHANTER" and inspected.get("has_casting"))) else "BUFF"
    else:
        resolved_sub = "ATTACK"

    has_proj = (
        has_real_proj
        or (resolved_sub == "ATTACK" and cls in ("RANGER", "SORCERER", "SPIRIT_MASTER"))
    )
    resolved_stype = (skill_type or spec.get("skill_type") or ("MAGICAL" if (is_magical or resolved_sub in ("HEAL", "BUFF")) else "PHYSICAL")).upper()
    resolved_acq = spec.get("acquisition", acquisition)
    resolved_elem = (element or spec.get("element") or _infer_element_from_rgb(accent_rgb)).upper()

    if target_range is not None:
        resolved_range = target_range
    elif spec.get("range") is not None:
        resolved_range = int(spec["range"])
    elif resolved_sub == "HEAL":
        resolved_range = 23
    elif resolved_sub == "BUFF":
        resolved_range = 0
    elif has_proj or is_magical or is_beam:
        resolved_range = 20
    else:
        resolved_range = 4

    if aoe_radius is not None:
        resolved_aoe = aoe_radius
    elif spec.get("aoe_radius") is not None:
        resolved_aoe = int(spec["aoe_radius"])
    elif resolved_sub in ("BUFF", "HEAL"):
        resolved_aoe = 0
    elif has_ground_fx:
        resolved_aoe = 5
    elif has_multi_hit or cls in ("GLADIATOR", "TEMPLAR", "ASSASSIN", "CHANTER"):
        resolved_aoe = 4
    else:
        resolved_aoe = 0

    resolved_aoe_max = int(spec.get("aoe_maxcount", aoe_maxcount))
    default_cd = 120 if resolved_sub == "BUFF" else (100 if is_heavy else 60)
    resolved_cd = cooldown if cooldown is not None else int(spec.get("cooldown", default_cd))
    resolved_cast = cast_duration if cast_duration is not None else int(spec.get("cast_duration", inspected["timing_ms"]["cast_hint"]))
    resolved_move = move_casting if move_casting is not None else bool(spec.get("move_casting", True if is_charge else (resolved_cast == 0)))
    resolved_bleed = bleed_value if bleed_value is not None else spec.get("bleed")
    resolved_deboost = deboost_heal_pct if deboost_heal_pct is not None else spec.get("deboost_heal")
    weapons = [w.upper() for w in (spec.get("weapon") or ([] if resolved_sub in ("BUFF", "HEAL") else meta["weapons"]))]

    levels = min_levels or spec.get("min_levels") or [10 + 10 * i for i in range(ranks_count)]
    n_ranks = len(levels)

    # Collect donor FXC usage counts across other packages of this same class for strict VFX diversity
    used_donors_for_class: dict[str, int] = {}
    used_groups: set[str] = set()
    used_motions: set[str] = set()
    for ep in existing_pkgs:
        if ep is existing_match or ep.slug == pkg_slug:
            continue
        if ep.data.get("group"):
            used_groups.add(str(ep.data["group"]).upper())
        em = ep.data.get("motion") or {}
        if em.get("client_name") or em.get("name"):
            used_motions.add(str(em.get("client_name") or em.get("name")).lower())
        if cls in resolve_classes(ep.data):
            dfx = str((ep.data.get("vfx") or {}).get("donor_fxc") or "").strip().lower()
            if dfx:
                used_donors_for_class[dfx] = used_donors_for_class.get(dfx, 0) + 1

    spec_eff_templates = spec.get("effects_template")
    emit_channel_dot = (resolved_sub == "ATTACK") and is_channel and not spec_eff_templates and (resolved_stype == "MAGICAL" or not resolved_bleed)
    emit_charge_bonus = (resolved_sub == "ATTACK") and is_charge and not is_channel and not spec_eff_templates and not (resolved_stype == "MAGICAL" and resolved_bleed)
    if spec_eff_templates:
        need_eff_ids = sum(
            1
            for et in spec_eff_templates
            if str(et.get("type", "")).lower() not in ("skillatk", "spellatkinstant", "healinstant", "mphealinstant")
            and "effectid" not in et
        )
    elif resolved_sub == "BUFF":
        need_eff_ids = 1
    elif resolved_sub == "HEAL":
        need_eff_ids = 0
    else:
        need_eff_ids = (
            (1 if resolved_bleed else 0)
            + (1 if resolved_deboost else 0)
            + (1 if emit_channel_dot else 0)
            + (1 if emit_charge_bonus else 0)
        )

    if existing_match and update_existing:
        ed = existing_match.data
        existing_eids: list[int] = []
        for eff in (ed.get("ranks") or [{}])[0].get("effects") or []:
            if isinstance(eff.get("effectid"), int) and eff["effectid"] not in existing_eids:
                existing_eids.append(eff["effectid"])
        if len(existing_eids) < need_eff_ids:
            extra_alloc = allocate_next_ids(existing_pkgs, static_data_dir, 1, 1, "autolearn", need_eff_ids - len(existing_eids))
            existing_eids.extend(extra_alloc["effect_ids"])
        alloc = {
            "skill_ids": [int(r["skill_id"]) for r in ed["ranks"]][:n_ranks],
            "cooldown_id": int(ed["cooldown_id"]),
            "learn_ids": [int(r["learn_id"]) for r in ed["ranks"]][:n_ranks],
            "string_id": int(ed["string_id"]),
            "item_ids": [int(r["item"]["item_id"]) for r in ed["ranks"] if r.get("item")][:n_ranks],
            "effect_ids": existing_eids[:need_eff_ids],
        }
        if len(alloc["skill_ids"]) < n_ranks:
            alloc = allocate_next_ids(existing_pkgs, static_data_dir, n_ranks, 1, resolved_acq, need_eff_ids)
    else:
        alloc = allocate_next_ids(existing_pkgs, static_data_dir, n_ranks, 1, resolved_acq, need_eff_ids)

    cand_group = spec.get("group") or _camel_group(skill_name)
    if existing_match is not None and existing_match.data.get("group"):
        group = str(existing_match.data["group"])
    elif cand_group.upper() in used_groups:
        group = f"{cand_group}_{cls[:2].title()}{slot_num:02d}"
    else:
        group = cand_group

    spec_motion = spec.get("motion") if isinstance(spec.get("motion"), dict) else {}
    motion, vfx = _select_vfx_and_motion(
        cls=cls,
        meta=meta,
        sub_type=resolved_sub,
        has_projectile=has_proj,
        weapons=weapons,
        accent_rgb=accent_rgb,
        fxc_stem=f"FC_{group}",
        slug=pkg_slug,
        cast_duration=resolved_cast,
        element=resolved_elem,
        is_aoe=resolved_aoe > 0,
        is_beam=is_beam,
        is_heavy=is_heavy,
        used_donors_for_class=used_donors_for_class,
        motion_override=motion_name or (spec.get("motion") if isinstance(spec.get("motion"), str) else spec_motion.get("name")),
        donor_fxc_override=donor_fxc or spec.get("donor_fxc") or (spec.get("vfx") or {}).get("donor_fxc"),
        skill_name=skill_name,
    )
    anims = inspected.get("animations") or {}
    cast_anims = inspected.get("cast_animations") or {}
    anim_motion_fields = {
        k: v
        for k, v in (anim_probe or {}).items()
        if k in ("animation_length", "hitpoint_time", "max_duration")
    }
    if not motion_name and (anims.get("female") or anims.get("male")):
        camel = "".join(p[:1].upper() + p[1:] for p in re.findall(r"[A-Za-z0-9]+", skill_name))
        if existing_match is not None and (existing_match.data.get("motion") or {}).get("client_name"):
            default_cm = str(existing_match.data["motion"]["client_name"])
        else:
            cand_cm = f"A2{camel[:24]}"
            if cand_cm.lower() in used_motions or len(camel) > 20:
                default_cm = f"A2{cls[:2].title()}{slot_num:02d}{camel[:18]}"
            else:
                default_cm = cand_cm
        client_motion = str(spec_motion.get("client_name") or default_cm)
        motion = {
            "name": client_motion.lower(),
            "client_name": client_motion,
            "custom_motion": True,
            "aion2_female": anims.get("female") or anims.get("male"),
            "aion2_male": anims.get("male") or anims.get("female"),
            "donor_motion": spec_motion.get("donor_motion") or meta.get("donor_motion", "HackATK"),
            "donor_weapon": spec_motion.get("donor_weapon") or meta.get("donor_weapon", "1hand"),
            **({} if not anims.get("fly_female") else {"aion2_fly_female": anims["fly_female"]}),
            **({} if not anims.get("fly_male") else {"aion2_fly_male": anims["fly_male"]}),
            **({} if not (resolved_cast > 0 and (cast_anims.get("female") or cast_anims.get("male"))) else {
                "aion2_cast_female": cast_anims.get("female") or cast_anims.get("male"),
                "aion2_cast_male": cast_anims.get("male") or cast_anims.get("female"),
            }),
            **anim_motion_fields,
            **({"attach_arrow": True} if "BOW" in weapons and resolved_sub == "ATTACK" else {}),
            **spec_motion,
        }
        motion["name"] = str(motion["client_name"]).lower()
    if (resolved_bleed or emit_channel_dot or (emit_charge_bonus and resolved_stype == "MAGICAL")) and "interval_hit_fx" not in vfx:
        vfx["interval_hit_fx"] = "FC_STS.sts.Bleed_int"
        vfx["interval_hit_fx_bone"] = "FX_HIT"

    default_dmg = 310 if is_charge else (280 if is_heavy else 210)
    dmg_base = base_damage if base_damage is not None else int(spec.get("base_damage", default_dmg))
    mp_base = base_mp if base_mp is not None else int(spec.get("base_mp", 55 if is_heavy else 45))
    eff_ids = list(alloc["effect_ids"])

    if spec.get("ranks"):
        ranks_out = spec["ranks"]
    else:
        ranks_out = []
        atk_type = "spellatkinstant" if resolved_stype == "MAGICAL" else "skillatk"
        for i in range(n_ranks):
            rnum = i + 1
            roman = ROMAN_RANKS.get(rnum, str(rnum))
            if spec_eff_templates:
                rank_eids = list(eff_ids)
                effs = [_scale_effect_template(et, i, resolved_elem, rank_eids) for et in spec_eff_templates]
            elif resolved_sub == "HEAL":
                heal_val = int(round(max(dmg_base, 360) * (1.0 + 0.55 * i)))
                effs = [{"type": "healinstant", "value": heal_val, "element": "WATER", "noresist": True}]
            elif resolved_sub == "BUFF":
                if cls in ("TEMPLAR", "SORCERER", "SPIRIT_MASTER"):
                    sh_val = int(round(max(dmg_base * 2, 480) * (1.0 + 0.55 * i)))
                    effs = [{
                        "type": "shield",
                        "value": sh_val,
                        "hitvalue": 100,
                        "percent": True,
                        "hittype": "EVERYHIT",
                        "duration2": 15000,
                        "effectid": eff_ids[0],
                        "noresist": True,
                    }]
                else:
                    stat_name = "BOOST_MAGICAL_SKILL" if is_magical else "PHYSICAL_ATTACK"
                    stat_val = (60 if is_magical else 20) + (25 if is_magical else 8) * i
                    effs = [{
                        "type": "statup",
                        "duration2": 15000,
                        "effectid": eff_ids[0],
                        "noresist": True,
                        "changes": [{"stat": stat_name, "func": "ADD", "value": stat_val}],
                    }]
            else:
                dmg = int(round(dmg_base * (1.0 + 0.52 * i)))
                atk_eff: dict = {"type": atk_type, "value": dmg, "hoptype": "DAMAGE"}
                if resolved_elem != "NONE":
                    atk_eff["element"] = resolved_elem
                effs = [atk_eff]
                e_cursor = 0
                if resolved_bleed:
                    b_eff: dict = {
                        "type": "bleed",
                        "checktime": 1000,
                        "value": int(round(int(resolved_bleed) * (1.0 + 0.35 * i))),
                        "duration2": 6000,
                        "effectid": eff_ids[e_cursor],
                        "accmod2": 300,
                        "preeffect": 1,
                    }
                    if resolved_elem != "NONE":
                        b_eff["element"] = resolved_elem
                    effs.append(b_eff)
                    e_cursor += 1
                if resolved_deboost:
                    d_eff: dict = {
                        "type": "deboostheal",
                        "duration2": 6000,
                        "effectid": eff_ids[e_cursor],
                        "noresist": True,
                        "accmod2": 300,
                        "preeffect": 1,
                        "changes": [{"stat": "HEAL_SKILL_DEBOOST", "func": "PERCENT", "value": -abs(int(resolved_deboost))}],
                    }
                    if resolved_elem != "NONE":
                        d_eff["element"] = resolved_elem
                    effs.append(d_eff)
                    e_cursor += 1
                if emit_channel_dot:
                    dot_type = "spellatk" if resolved_stype == "MAGICAL" else "bleed"
                    dot_val = int(round(max(40, dmg_base * 0.32) * (1.0 + 0.38 * i)))
                    c_eff: dict = {
                        "type": dot_type,
                        "checktime": 1000,
                        "value": dot_val,
                        "duration2": 5000,
                        "effectid": eff_ids[e_cursor],
                        "accmod2": 300,
                        "preeffect": 1,
                    }
                    if resolved_elem != "NONE":
                        c_eff["element"] = resolved_elem
                    effs.append(c_eff)
                    e_cursor += 1
                if emit_charge_bonus:
                    if resolved_stype == "MAGICAL":
                        cb_eff: dict = {
                            "type": "bleed",
                            "checktime": 1000,
                            "value": int(round(65 * (1.0 + 0.35 * i))),
                            "duration2": 6000,
                            "effectid": eff_ids[e_cursor],
                            "accmod2": 300,
                            "preeffect": 1,
                        }
                        if resolved_elem != "NONE":
                            cb_eff["element"] = resolved_elem
                        effs.append(cb_eff)
                    else:
                        effs.append({
                            "type": "stumble",
                            "duration2": 3000,
                            "effectid": eff_ids[e_cursor],
                            "accmod2": 300,
                            "preeffect": 1,
                        })
                    e_cursor += 1
            rank_obj: dict = {
                "skill_id": alloc["skill_ids"][i],
                "learn_id": alloc["learn_ids"][i],
                "rank": rnum,
                "min_level": int(levels[i]),
                "mp": mp_base + 10 * i,
                "effects": effs,
            }
            if resolved_acq in ("skillbook", "stigma", "autolearn+skillbook"):
                is_stigma = resolved_acq == "stigma"
                prefix_name = "" if is_stigma else "Skill Book: "
                rank_obj["item"] = {
                    "item_id": alloc["item_ids"][i],
                    "string_id": int(alloc["string_id"]) + 10 + 2 * i,
                    "name": f"{prefix_name}{skill_name} {roman}",
                    "description": f"Learn the {cls.title().replace('_', ' ')} skill {skill_name} {roman}.",
                    "price": 5000 * (2**i),
                    "quality": "LEGEND" if is_stigma else "RARE",
                    "icon": "reuse:Icon_Item_Enhanced_Stigma01" if is_stigma else "reuse:icon_item_Skillbook_r01",
                }
            ranks_out.append(rank_obj)

    if resolved_sub == "HEAL":
        default_ft, default_rel = "TARGETORME", "FRIEND"
    elif resolved_sub == "BUFF":
        default_ft, default_rel = "ME", "FRIEND"
    else:
        default_ft, default_rel = "TARGET", "ENEMY"

    tgt: dict = {
        "first_target": default_ft,
        "relation": default_rel,
        "type": "AREA" if resolved_aoe > 0 else "ONLYONE",
        "range": resolved_range,
        "awr": resolved_sub in ("ATTACK", "DEBUFF") and resolved_range <= 5 and not has_proj,
    }
    if resolved_aoe > 0:
        tgt["maxcount"] = resolved_aoe_max
        tgt["effective_range"] = resolved_aoe
        tgt["effective_altitude"] = resolved_aoe

    if description or spec.get("description"):
        default_desc = str(description or spec["description"])
    elif resolved_sub == "HEAL":
        default_desc = "Restores [%e1.Heal_Instant.Heal] HP to a friendly target within [%First_Target_Valid_Distance]m."
    elif resolved_sub == "BUFF":
        first_eff_type = str((ranks_out[0].get("effects") or [{}])[0].get("type", "")).lower()
        if first_eff_type == "shield":
            default_desc = "Creates a protective barrier absorbing up to [%e1.Shield.ShieldValue] damage for 15s."
        else:
            default_desc = "Empowers the caster's combat power for 15s."
    else:
        aoe_clause = f" to up to {resolved_aoe_max} enemies within {resolved_aoe}m" if resolved_aoe > 0 else " to a target within [%First_Target_Valid_Distance]m"
        extra_clause = ""
        if emit_channel_dot:
            extra_clause = " and channels periodic damage over 5s"
        elif emit_charge_bonus:
            extra_clause = " and inflicts Stumble" if resolved_stype != "MAGICAL" else " and scorches over 6s"
        if resolved_stype == "MAGICAL":
            dmg_tok = "[%e1.SpellATK_Instant.FixDamage]"
        else:
            dmg_tok = "[%e1.SkillATK_Instant.MinDamage]-[%e1.SkillATK_Instant.MaxDamage]"
        default_desc = (
            f"Deals {dmg_tok} "
            f"{'' if resolved_elem == 'NONE' else resolved_elem.title() + ' '}damage{aoe_clause}{extra_clause}."
        )

    anim_flags = list((anim_probe or {}).get("flags") or [])
    if is_beam:
        anim_flags.append("beam")
    if inspected.get("has_channeling"):
        anim_flags.append("channel")
    if inspected.get("has_charging"):
        anim_flags.append("charge")
    if has_multi_hit:
        anim_flags.append("multi_hit")

    auto_abnormal = abnormal_description or spec.get("abnormal_description")
    if not auto_abnormal and resolved_sub == "ATTACK":
        if emit_channel_dot:
            auto_abnormal = "Taking periodic damage every 1s."
        elif emit_charge_bonus:
            auto_abnormal = "Stumbled from a charged impact." if resolved_stype != "MAGICAL" else "Burning for 6s."

    pkg_data: dict = {
        "slug": pkg_slug,
        "group": group,
        "stack": spec.get("stack", group),
        "name": skill_name,
        "description": default_desc,
        "string_id": alloc["string_id"],
        "cooldown_id": alloc["cooldown_id"],
        "class": cls,
        "race": spec.get("race", "ALL"),
        "acquisition": resolved_acq,
        "skill_type": resolved_stype,
        "sub_type": resolved_sub,
        "hostile_type": spec.get("hostile_type", "DIRECT" if resolved_sub in ("ATTACK", "DEBUFF") else "INDIRECT"),
        "weapon": weapons,
        "move_casting": resolved_move,
        "cooldown": resolved_cd,
        "cast_duration": resolved_cast,
        "target": spec.get("target", tgt),
        "motion": motion,
        "icon": "icon.png",
        "vfx": spec.get("vfx", vfx),
        "ranks": ranks_out,
        "aion2_source": {
            "aion2_id": inspected["aion2_id"],
            "class": cls,
            "slot": slot_num,
            "passive": is_pas,
            "catalog_matched": bool(catalog_entry),
            "icon_asset": inspected["icon_asset"],
            "act_asset": inspected["act_asset"],
            "sound_asset": inspected.get("sound_asset"),
            "fx_task_types": inspected.get("fx_task_types") or [],
            "projectile_assets": inspected["projectile_assets"],
            "hit_assets": inspected["hit_assets"],
            "anim_audit": {
                "hitpoint_source": (anim_probe or {}).get("hitpoint_source"),
                "raw_max_horiz_cm": (anim_probe or {}).get("raw_max_horiz_cm"),
                "max_jump_z_cm": (anim_probe or {}).get("max_jump_z_cm"),
                "has_flip": (anim_probe or {}).get("has_flip", False),
                "flags": anim_flags,
            },
            "dat_status": inspected["dat_status"],
        },
    }
    if has_proj:
        pkg_data["ammospeed"] = int(spec.get("ammospeed", 60 if is_beam else 45))
    if resolved_sub == "HEAL":
        pkg_data["skill_category"] = spec.get("skill_category", "HEAL")
    has_status_eff = any(
        str(e.get("type", "")).lower() not in ("skillatk", "spellatkinstant", "healinstant", "mphealinstant")
        for e in (ranks_out[0].get("effects") or [])
    )
    if resolved_sub == "BUFF" or (has_status_eff and resolved_sub == "HEAL"):
        pkg_data["tslot"] = spec.get("tslot", "BUFF")
        pkg_data["dispel_category"] = spec.get("dispel_category", "BUFF")
        pkg_data["req_dispel_level"] = 1
        pkg_data["req_dispel_count"] = 10
        if auto_abnormal:
            pkg_data["abnormal_description"] = auto_abnormal
    elif resolved_sub == "DEBUFF" or resolved_bleed or resolved_deboost or has_status_eff or auto_abnormal:
        pkg_data["tslot"] = spec.get("tslot", "DEBUFF")
        pkg_data["dispel_category"] = spec.get("dispel_category", "DEBUFF_PHYSICAL" if resolved_stype == "PHYSICAL" else "DEBUFF_MENTAL")
        pkg_data["req_dispel_level"] = 1
        pkg_data["req_dispel_count"] = 10
        if auto_abnormal:
            pkg_data["abnormal_description"] = auto_abnormal

    out_json = pkg_dir / "skill.json"
    out_json.write_text(json.dumps(pkg_data, indent=2) + "\n", encoding="utf-8")

    if _validate:
        errs = validate_packages(load_packages(packages_dir), static_data_dir)
        if errs:
            raise ValueError("Imported skill validation failed: " + "; ".join(errs))
    return out_json


def import_aion2_batch(
    *,
    uex_exe: str | Path,
    uex_config: str | Path,
    uex_profile: str = "aion2",
    packages_dir: Path = DEFAULT_PACKAGES_DIR,
    static_data_dir: Path = STATIC_DATA,
    extra_catalog: Path | None = None,
    skill_ids: list[int] | None = None,
    preset: str | None = None,
    acquisition: str = "autolearn+skillbook",
    ranks_count: int = 6,
    min_levels: list[int] | None = None,
    update_existing: bool = False,
) -> list[Path]:
    """Import a batch or preset of Aion 2 skills in a single UexSession."""
    ids = list(skill_ids or [])
    catalog = load_aion2_catalog(extra_catalog)
    if preset:
        presets = catalog.get("presets") or {}
        if preset not in presets:
            raise ValueError(f"Unknown preset {preset!r}; available: {sorted(presets)}")
        ids.extend(int(x) for x in presets[preset])
    if not ids:
        raise ValueError("No Aion 2 skill IDs specified for batch import")

    written: list[Path] = []
    existing_pkgs = load_packages(packages_dir)
    existing_by_a2: dict[int, Path] = {}
    for p in existing_pkgs:
        a2id = (p.data.get("aion2_source") or {}).get("aion2_id")
        if a2id:
            existing_by_a2[int(a2id)] = p.folder / "skill.json"
        if p.slug == "drill_dart":
            existing_by_a2[14050000] = p.folder / "skill.json"
    existing_slugs = {p.slug for p in existing_pkgs}
    catalog_skills = catalog.get("skills") or {}

    import server_gen as _sg
    _orig_scan = _sg._scan_base_server_ids
    _cached_scan = _orig_scan(static_data_dir)
    _sg._scan_base_server_ids = lambda sdd=static_data_dir: _cached_scan if sdd == static_data_dir else _orig_scan(sdd)
    try:
        with UexSession(uex_exe, uex_config, uex_profile) as sess:
            for sid in ids:
                sid_int = int(sid)
                if sid_int == 14050000 and 14050000 in existing_by_a2:
                    written.append(existing_by_a2[14050000])
                    continue
                if not update_existing and sid_int in existing_by_a2:
                    written.append(existing_by_a2[sid_int])
                    continue
                cat = catalog_skills.get(str(sid_int)) or {}
                cand_slug = cat.get("slug") or (_slugify(cat["name"]) if cat.get("name") else None)
                if not update_existing and cand_slug and cand_slug in existing_slugs:
                    written.append(packages_dir / cand_slug / "skill.json")
                    continue
                out = import_aion2_skill(
                    uex_exe=uex_exe,
                    uex_config=uex_config,
                    uex_profile=uex_profile,
                    packages_dir=packages_dir,
                    static_data_dir=static_data_dir,
                    extra_catalog=extra_catalog,
                    skill_id=sid_int,
                    acquisition=acquisition,
                    ranks_count=ranks_count,
                    min_levels=min_levels,
                    update_existing=update_existing,
                    session=sess,
                    _validate=False,
                )
                existing_by_a2[sid_int] = out
                existing_slugs.add(out.parent.name)
                written.append(out)
        errs = validate_packages(load_packages(packages_dir), static_data_dir)
        if errs:
            raise ValueError("Batch imported skill validation failed: " + "; ".join(errs))
    finally:
        _sg._scan_base_server_ids = _orig_scan
    return written
