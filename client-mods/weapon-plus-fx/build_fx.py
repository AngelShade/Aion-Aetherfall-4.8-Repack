"""Build additive v19 whole-weapon Silkroad Aetherfall Weapon +X CryEngine assets.

v19 architecture (moves ALL dark layers — af_dark_sheath.cgf AND af_void_smoke.dds — to drawn-only smooth fade):
  - Restores exact v15 visuals for every single emitter when drawn: full double-sided `af_dark_sheath.cgf`
    (`3584` faces, `r_mid=13.8/20.8 cm`, `Y[+8,-108]`), full `af_void_smoke.dds` sizes/spread/speed/count/alpha,
    `af_helix_double.cgf`, `af_helix_bolt.cgf`, `af_plus.fxm`, and all 29 DDS textures.
  - Moves `af_void_smoke.dds` out of `tier`/`mid`/`tip` into dedicated drawn-only groups at their exact v15 anchors:
      * `af_plus.void_base.t{12,15,20}` (slot 0x46 @ `FX_Trail_End`, `fit_scale`)
      * `af_plus.void_mid.t{09,12,15,20}` (slots 0x47..0x49 @ `__af_sp_*`, `mid_scale`)
      * `af_plus.void_tip.t{12,15,20}` (slot 0x4a @ `FX_Trail_Front`, `fit_scale`)
    alongside `af_plus.dark.t{09,12,15,20}` / `af_plus.dark_out.t{09,12,15,20}` (slot 0x45, 0.60 s fade-in/out).
  - Driven by `AetherfallCore.dll 1.3.101` (`PlayerChar+0x2d8` posture `1|7`), giving 0% dark bleed on Character Select
    and peace stance (neck/fur/bra/stomach/thighs/pedestal completely clean) and 100% v15 dark aura while drawn.

Usage:
  python build_fx.py [--client <path>] [--staging <external_dir>]
  python build_fx.py --install --staging <external_dir> --client <path> --backup-root <external_backup_dir>
"""
from __future__ import annotations

import argparse
import datetime
import hashlib
import json
import os
import shutil
import struct
import subprocess
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
MOD_DIR = Path(__file__).resolve().parent
TEX_DIR = MOD_DIR / "textures"
MESH_DIR = MOD_DIR / "meshes"

sys.path.insert(0, str(ROOT / "client-mods" / "expanded-warehouse"))
sys.path.insert(0, str(ROOT / "client-mods" / "custom-skills"))

import codec  # noqa: E402
from pak_ops import DEFAULT_CLIENT, patch_pak  # noqa: E402
from vfx_compiler import (  # noqa: E402
    NamelistIndex,
    PrtFile,
    PrtRecord,
    aion_hash,
)

_DEV_ROOT = os.environ.get("AION_DEV_ROOT")
DEFAULT_STAGING = (Path(_DEV_ROOT) / "staging" / "weapon-plus-fx") if _DEV_ROOT else None
DEFAULT_BACKUP_ROOT = (Path(_DEV_ROOT) / "backups" / "weapon-plus-fx") if _DEV_ROOT else None

PRT_VERSION = 2
PRT_UNK = 1856
PRT_RECORD_SIZE = 2235
FXM_MAGIC = b"\x45\x46\x4d\xff\x02"
FXM_RECORD_SIZE = 1936

PRT_LIB_STEM = "af_plus"
PRT_PAK_ENTRY = f"prt/{PRT_LIB_STEM}.prt"
FXM_PAK_ENTRY = f"mat/{PRT_LIB_STEM}.fxm"
TEX_PAK_PREFIX = "custom/af_wpfx"
TEX_REF_PREFIX = r"effects\custom\af_wpfx"
MESH_PAK_PREFIX = "custom/af_wpfx"

BASE_WARP_MESH_REF = r"effects\v3\cgf\mat_warpcyl01.cgf"
TIP_WARP_MESH_REF = r"effects\v3\cgf\mat_warpcyl01.cgf"
DARK_SHEATH_MESH_REF = r"effects\custom\af_wpfx\af_dark_sheath.cgf"
HELIX_DOUBLE_MESH_REF = r"effects\custom\af_wpfx\af_helix_double.cgf"
HELIX_BOLT_MESH_REF = r"effects\custom\af_wpfx\af_helix_bolt.cgf"
MASK_BLACK_REF = r"effects\v3\mat\mat_mask_black.dds"

CUSTOM_MESHES: tuple[str, ...] = (
    "af_dark_sheath.cgf",
    "af_helix_double.cgf",
    "af_helix_bolt.cgf",
)

TIER_ROOT_NAMES: tuple[str, ...] = (
    "af_plus.tier.t03",
    "af_plus.tier.t05",
    "af_plus.tier.t07",
    "af_plus.tier.t09",
    "af_plus.tier.t12",
    "af_plus.tier.t15",
    "af_plus.tier.t20",
)

MID_ROOT_NAMES: tuple[str, ...] = (
    "af_plus.mid.t03",
    "af_plus.mid.t05",
    "af_plus.mid.t07",
    "af_plus.mid.t09",
    "af_plus.mid.t12",
    "af_plus.mid.t15",
    "af_plus.mid.t20",
)

TIP_ROOT_NAMES: tuple[str, ...] = (
    "af_plus.tip.t03",
    "af_plus.tip.t05",
    "af_plus.tip.t07",
    "af_plus.tip.t09",
    "af_plus.tip.t12",
    "af_plus.tip.t15",
    "af_plus.tip.t20",
)

HELIX_ROOT_NAMES: tuple[str, ...] = (
    "af_plus.helix.t03",
    "af_plus.helix.t05",
    "af_plus.helix.t07",
    "af_plus.helix.t09",
    "af_plus.helix.t12",
    "af_plus.helix.t15",
    "af_plus.helix.t20",
)

DARK_IN_ROOT_NAMES: tuple[str, ...] = (
    "af_plus.dark.t09",
    "af_plus.dark.t12",
    "af_plus.dark.t15",
    "af_plus.dark.t20",
)

DARK_OUT_ROOT_NAMES: tuple[str, ...] = (
    "af_plus.dark_out.t09",
    "af_plus.dark_out.t12",
    "af_plus.dark_out.t15",
    "af_plus.dark_out.t20",
)

VOID_BASE_ROOT_NAMES: tuple[str, ...] = (
    "af_plus.void_base.t12",
    "af_plus.void_base.t15",
    "af_plus.void_base.t20",
)

VOID_MID_ROOT_NAMES: tuple[str, ...] = (
    "af_plus.void_mid.t09",
    "af_plus.void_mid.t12",
    "af_plus.void_mid.t15",
    "af_plus.void_mid.t20",
)

VOID_TIP_ROOT_NAMES: tuple[str, ...] = (
    "af_plus.void_tip.t12",
    "af_plus.void_tip.t15",
    "af_plus.void_tip.t20",
)

# Blend enum verified directly from Cry3DEngine.dll 0x1f01c0 (rec offset 0x814 / ParticleParams +0x5d4)
BLEND_ALPHA = 0        # 0x10000065: SRCALPHA | INVSRCALPHA (dark obsidian wisps / sheaths / warp)
BLEND_ADDITIVE = 2     # 0x00000022: ONE | ONE (glowing sparks, motes, tip crackle)
BLEND_PREMUL = 7       # 0x00000062: ONE | INVSRCALPHA (dark core + neon rim)

CUSTOM_TEXTURES: tuple[str, ...] = (
    "af_mist_glint.dds",
    "af_ice_mote.dds",
    "af_star_spark.dds",
    "af_aether_ribbon.dds",
    "af_ember_flame.dds",
    "af_frost_shard.dds",
    "af_void_smoke.dds",
    "af_rift_crack.dds",
    "af_lightning_cut_violet.dds",
    "af_lightning_cut_celestial.dds",
    "af_eclipse_core.dds",
    "af_warp_noise.dds",
    "af_warp_mask.dds",
    "af_dark_t09.dds",
    "af_dark_t12.dds",
    "af_dark_t15.dds",
    "af_dark_t20.dds",
    "af_stream_t03.dds",
    "af_stream_t05.dds",
    "af_stream_t07.dds",
    "af_stream_t09.dds",
    "af_stream_t12.dds",
    "af_stream_t15.dds",
    "af_stream_t20.dds",
    "af_bolt_t07.dds",
    "af_bolt_t09.dds",
    "af_bolt_t12.dds",
    "af_bolt_t15.dds",
    "af_bolt_t20.dds",
)


def _write_cstr(buf: bytearray, offset: int, size: int, text: str) -> None:
    enc = text.encode("ascii")
    if len(enc) >= size:
        raise ValueError(f"String {text!r} ({len(enc)} B) exceeds field size {size - 1}")
    buf[offset : offset + size] = enc + b"\x00" * (size - len(enc))


def _set_prt_str(rec: PrtRecord, offset: int, text: str) -> None:
    _write_cstr(rec.raw, offset, 64, text)


def _set_prt_fxm(rec: PrtRecord, fxm_name: str) -> None:
    _set_prt_str(rec, 0x100, fxm_name)


def _clear_prt_mesh_extras(rec: PrtRecord) -> None:
    _set_prt_str(rec, 0x140, "")
    _set_prt_str(rec, 0x1C0, "")


def _set_prt_blend(rec: PrtRecord, blend: int) -> None:
    struct.pack_into("<I", rec.raw, 0x814, blend)


def _set_prt_count(rec: PrtRecord, count: float) -> None:
    struct.pack_into("<f", rec.raw, 0x284, float(count))


def _set_prt_emit_cycle(rec: PrtRecord, seconds: float) -> None:
    struct.pack_into("<f", rec.raw, 0x26C, float(seconds))


def _set_prt_spread(rec: PrtRecord, val: float) -> None:
    struct.pack_into("<f", rec.raw, 0x2DC, float(val))


def _set_prt_delay_zero(rec: PrtRecord) -> None:
    # Cry3DEngine.dll 0x4f7be / 0x54a7a: 0x2C4..0x2CF are spawn-delay timing floats;
    # non-zero 0x2C8 skips immediate vtbl[0x78] emit and delays into vtbl[0x70].
    struct.pack_into("<3f", rec.raw, 0x2C4, 0.0, 0.0, 0.0)


def _set_prt_speed(rec: PrtRecord, val: float) -> None:
    struct.pack_into("<f", rec.raw, 0x310, float(val))


def _set_prt_life(rec: PrtRecord, life_min: float, life_max: float) -> None:
    struct.pack_into("<2f", rec.raw, 0x4CC, float(life_min), float(life_max))


def _set_prt_size_curve(
    rec: PrtRecord,
    start: tuple[float, float, float],
    mid: tuple[float, float, float],
    end: tuple[float, float, float],
) -> None:
    struct.pack_into("<9f", rec.raw, 0x4E0, *start, *mid, *end)


def _set_prt_rot(
    rec: PrtRecord,
    init_min: float,
    init_max: float,
    rand_angle: float,
    spin_min: float,
    spin_max: float,
) -> None:
    struct.pack_into(
        "<6f",
        rec.raw,
        0x5F8,
        float(init_min),
        float(init_max),
        0.0,
        float(rand_angle),
        float(spin_min),
        float(spin_max),
    )


def _set_prt_tail(rec: PrtRecord, parent_idx: int, enabled: int = 1) -> None:
    rec.raw[0x8AA] = enabled & 0xFF
    struct.pack_into("<i", rec.raw, 0x8AB, -1)
    struct.pack_into("<i", rec.raw, 0x8AF, 0)
    struct.pack_into("<i", rec.raw, 0x8B3, parent_idx)
    struct.pack_into("<i", rec.raw, 0x8B7, 0)


def _set_prt_alpha_spline_keys(
    rec: PrtRecord,
    base_alpha: float,
    keys: tuple[tuple[float, float], ...],
) -> None:
    """Write explicit case-3 constant alpha + case-9 (t, alpha) spline keyframes (0..8 keys)."""
    a = float(base_alpha)
    struct.pack_into("<4f", rec.raw, 0x3AC, 255.0, 255.0, 255.0, a)
    struct.pack_into("<8f", rec.raw, 0x42C, 0.0, -1.0, -1.0, -1.0, -1.0, -1.0, -1.0, -1.0)
    rec.raw[0x44C:0x4AC] = b"\x00" * 0x60
    tvals = [-1.0] * 8
    for idx, (tk, av) in enumerate(keys[:8]):
        struct.pack_into("<3f", rec.raw, 0x44C + idx * 12, float(av), 0.0, 0.0)
        tvals[idx] = float(tk)
    struct.pack_into("<8f", rec.raw, 0x4AC, *tvals)


def _set_prt_flat_alpha_spline(rec: PrtRecord, alpha: float) -> None:
    """Lock BOTH Cry3DEngine case-3 color spline (0x3ac) and case-9 alpha spline (0x44c) to constant alpha.

    Overrides donor sys_weapon.enhance.awakening10's 255 -> 11 -> 255 half-life dip at 0x44c/0x458/0x464
    (proven in Cry3DEngine.dll 0x5e67e..0x5e718 & 0x7b580..0x7b685).
    """
    _set_prt_alpha_spline_keys(rec, alpha, ((0.0, alpha), (0.5, alpha), (1.0, alpha)))


def _set_prt_view_dist(rec: PrtRecord, dist: float = 95.0, lod: float = 1.0, fade: float = 10.0) -> None:
    struct.pack_into("<3f", rec.raw, 0x89E, float(dist), float(lod), float(fade))


def _clone_prt(src: PrtRecord) -> PrtRecord:
    rec = PrtRecord(bytearray(src.raw))
    rec.sound = ""
    _clear_prt_mesh_extras(rec)
    _set_prt_delay_zero(rec)
    return rec


def _tex_ref(filename: str) -> str:
    return f"{TEX_REF_PREFIX}\\{filename}"


def _build_fxm_warp(
    template: bytes,
    name: str,
    flow01: tuple[float, float],
    flow02: tuple[float, float],
    bump: float,
    noise01: float,
    noise02: float,
) -> bytes:
    rec = bytearray(template)
    assert len(rec) == FXM_RECORD_SIZE
    _write_cstr(rec, 0x000, 64, name)
    _write_cstr(rec, 0x040, 64, "AionMaterial_Warp")
    _write_cstr(rec, 0x159, 64, _tex_ref("af_warp_mask.dds"))
    _write_cstr(rec, 0x22E, 64, _tex_ref("af_warp_noise.dds"))
    _write_cstr(rec, 0x303, 64, _tex_ref("af_warp_noise.dds"))
    struct.pack_into(
        "<7f",
        rec,
        0x70C,
        float(flow01[0]),
        float(flow01[1]),
        float(flow02[0]),
        float(flow02[1]),
        float(bump),
        float(noise01),
        float(noise02),
    )
    return bytes(rec)


def _build_fxm_flow(
    template: bytes,
    name: str,
    u_speed: float,
    v_speed: float,
    decal_alpha: float,
    diffuse_tex: str,
) -> bytes:
    """Build pure single-layer scrolling AionMaterial_Flow (zero blowout, zero age reset).

    Verified in CGRCAionMaterial_Flow.crycg & AionMaterial_Flow.csi:
      - `+0x0c0..0x0cc = (0x80, 1, 1, 0x000)`: clears 0x001 normalmap, 0x200 UseAge reset,
        0x400 NoDrawDiffuse, and 0x800 UseDiffuseMask.
      - `$MaterialMap` (0x22E FlowMap) = mat_mask_black.dds and `$Custom2` (0x303 MaskMap)
        = mat_mask_black.dds so `flowColor * rgbaMask.r == 0` and `rgbaMask.rgb * 0.01 == 0`.
      - Output is exact `tex2D($Diffuse, uv - time * (u_speed, v_speed)) * decal_alpha`
        blended with `SRC_ALPHA ONE_MINUS_SRC_ALPHA` (`PRT bl = 0`).
    """
    rec = bytearray(template)
    assert len(rec) == FXM_RECORD_SIZE
    _write_cstr(rec, 0x000, 64, name)
    _write_cstr(rec, 0x040, 64, "AionMaterial_Flow")
    struct.pack_into("<4I", rec, 0x0C0, 0x80, 1, 1, 0x000)
    _write_cstr(rec, 0x159, 64, diffuse_tex)
    _write_cstr(rec, 0x22E, 64, MASK_BLACK_REF)
    _write_cstr(rec, 0x303, 64, MASK_BLACK_REF)
    struct.pack_into(
        "<6f",
        rec,
        0x70C,
        float(u_speed),
        float(v_speed),
        float(decal_alpha),
        0.0,
        1.0,
        1.0,
    )
    return bytes(rec)


def _find_fxm_record(fxm_raw: bytes, target_name: str) -> bytes:
    for off in range(9, len(fxm_raw) - FXM_RECORD_SIZE + 1, FXM_RECORD_SIZE):
        nm = fxm_raw[off : off + 64].split(b"\x00", 1)[0].decode("latin1", "ignore")
        if nm == target_name:
            return fxm_raw[off : off + FXM_RECORD_SIZE]
    raise KeyError(f"FXM template {target_name!r} not found")


def _build_assets(meshes_pak: Path) -> tuple[bytes, bytes, list[str], dict]:
    """Build v15 FX: uninterrupted flat-alpha flow meshes (40s single copy), gap-free warp & tip crackle, obsidian dark aura."""
    with codec.read_pak(meshes_pak) as zf:
        sw = PrtFile.parse(zf.read("prt/sys_weapon.prt"))
        sb = PrtFile.parse(zf.read("prt/sys_boost.prt"))
        ep = PrtFile.parse(zf.read("prt/env_portal.prt"))
        env_fxm = zf.read("mat/env_mrt.fxm")
        sw_fxm = zf.read("mat/sys_weapon.fxm")

    d_group = sw.records[686]
    d_glow = sw.records[687]
    d_ring = sw.records[688]
    d_spark = sw.records[680]
    d_zap = sw.records[683]
    d_helix = sw.records[689]  # stock sys_weapon.enhance.awakening10 weapon-locked bl=0 mesh emitter
    d_warp = ep.records[2]
    sb_elec1 = sb.records[3]   # Effects\sys\s_frboomani_01.dds (0x00011004, bl=2, crisp tip crackle)

    fxm_warp_tpl = env_fxm[9 : 9 + FXM_RECORD_SIZE]
    fxm_flow_tpl = _find_fxm_record(sw_fxm, "sys_weapon.enhance.flow20")

    # 7 AionMaterial_Warp + 4 dark obsidian sheaths + 7 plasma streams + 5 lightning coils = 23 FXMs
    fxm_records = [
        _build_fxm_warp(fxm_warp_tpl, "af_plus.tier.t03_warp", (0.04, 0.22), (0.00, 0.11), 4.0, 0.70, 0.42),
        _build_fxm_warp(fxm_warp_tpl, "af_plus.tier.t05_warp", (0.10, 0.34), (-0.07, 0.18), 8.0, 0.95, 0.58),
        _build_fxm_warp(fxm_warp_tpl, "af_plus.tier.t07_warp", (0.14, 0.64), (-0.10, 0.42), 13.0, 1.30, 0.84),
        _build_fxm_warp(fxm_warp_tpl, "af_plus.tier.t09_warp", (0.24, 0.46), (-0.18, 0.32), 19.0, 1.60, 1.10),
        _build_fxm_warp(fxm_warp_tpl, "af_plus.tier.t12_warp", (0.36, 0.72), (-0.28, 0.52), 30.0, 2.05, 1.60),
        _build_fxm_warp(fxm_warp_tpl, "af_plus.tier.t15_warp", (0.64, 1.15), (-0.50, 0.88), 44.0, 2.55, 2.15),
        _build_fxm_warp(fxm_warp_tpl, "af_plus.tier.t20_warp", (1.05, 1.68), (-0.86, 1.34), 62.0, 3.10, 2.70),
        # Dark obsidian whole-weapon aura sheaths (decal_alpha=1.00 keeps pure pitch-black core!)
        _build_fxm_flow(fxm_flow_tpl, "af_plus.helix.t09_dark", 0.05, 0.38, 1.00, _tex_ref("af_dark_t09.dds")),
        _build_fxm_flow(fxm_flow_tpl, "af_plus.helix.t12_dark", 0.07, 0.52, 1.00, _tex_ref("af_dark_t12.dds")),
        _build_fxm_flow(fxm_flow_tpl, "af_plus.helix.t15_dark", 0.10, 0.68, 1.00, _tex_ref("af_dark_t15.dds")),
        _build_fxm_flow(fxm_flow_tpl, "af_plus.helix.t20_dark", 0.13, 0.88, 1.00, _tex_ref("af_dark_t20.dds")),
        # Silky blade-hugging continuous energy streams (decal_alpha 0.92..1.32, zero blowout)
        _build_fxm_flow(fxm_flow_tpl, "af_plus.helix.t03_flow", 0.00, 0.42, 0.92, _tex_ref("af_stream_t03.dds")),
        _build_fxm_flow(fxm_flow_tpl, "af_plus.helix.t05_flow", 0.00, 0.58, 0.98, _tex_ref("af_stream_t05.dds")),
        _build_fxm_flow(fxm_flow_tpl, "af_plus.helix.t07_flow", 0.00, 0.78, 1.05, _tex_ref("af_stream_t07.dds")),
        _build_fxm_flow(fxm_flow_tpl, "af_plus.helix.t09_flow", 0.00, 1.00, 1.10, _tex_ref("af_stream_t09.dds")),
        _build_fxm_flow(fxm_flow_tpl, "af_plus.helix.t12_flow", 0.00, 1.25, 1.16, _tex_ref("af_stream_t12.dds")),
        _build_fxm_flow(fxm_flow_tpl, "af_plus.helix.t15_flow", 0.00, 1.55, 1.24, _tex_ref("af_stream_t15.dds")),
        _build_fxm_flow(fxm_flow_tpl, "af_plus.helix.t20_flow", 0.00, 1.95, 1.32, _tex_ref("af_stream_t20.dds")),
        # Continuous braided handle-to-tip lightning coils (decal_alpha 1.05..1.36, dark-core crisp)
        _build_fxm_flow(fxm_flow_tpl, "af_plus.helix.t07_bolt", 0.00, 1.15, 1.05, _tex_ref("af_bolt_t07.dds")),
        _build_fxm_flow(fxm_flow_tpl, "af_plus.helix.t09_bolt", 0.00, 1.45, 1.12, _tex_ref("af_bolt_t09.dds")),
        _build_fxm_flow(fxm_flow_tpl, "af_plus.helix.t12_bolt", 0.00, 1.80, 1.18, _tex_ref("af_bolt_t12.dds")),
        _build_fxm_flow(fxm_flow_tpl, "af_plus.helix.t15_bolt", 0.00, 2.25, 1.26, _tex_ref("af_bolt_t15.dds")),
        _build_fxm_flow(fxm_flow_tpl, "af_plus.helix.t20_bolt", 0.00, 2.80, 1.36, _tex_ref("af_bolt_t20.dds")),
    ]
    fxm_bytes = FXM_MAGIC + struct.pack("<I", len(fxm_records)) + b"".join(fxm_records)

    records: list[PrtRecord] = []
    tier_summary: list[dict] = []
    mid_summary: list[dict] = []
    tip_summary: list[dict] = []
    helix_summary: list[dict] = []

    def begin_group(root_name: str, emit_cycle: float) -> int:
        idx = len(records)
        hdr = _clone_prt(d_group)
        hdr.name = root_name
        hdr.texture = ""
        hdr.mesh = ""
        _set_prt_fxm(hdr, "")
        _set_prt_emit_cycle(hdr, emit_cycle)
        _set_prt_view_dist(hdr, 95.0)
        _set_prt_tail(hdr, -1, enabled=1)
        records.append(hdr)
        return idx

    def _parent_cyc(parent: int) -> float:
        return struct.unpack_from("<f", records[parent].raw, 0x26C)[0]

    def add_sprite(
        parent: int,
        donor: PrtRecord,
        name: str,
        tex: str,
        blend: int,
        count: float,
        life: tuple[float, float],
        sz_start: tuple[float, float, float],
        sz_mid: tuple[float, float, float],
        sz_end: tuple[float, float, float],
        sc: tuple[float, float, float, float],
        ec: tuple[float, float, float, float],
        *,
        spread: float = 0.04,
        speed: float = 0.04,
        rot: tuple[float, float, float, float, float] | None = None,
        emit_cycle: float | None = None,
        view_dist: float = 90.0,
    ) -> None:
        r = _clone_prt(donor)
        r.name = name
        r.texture = tex
        r.mesh = ""
        _set_prt_fxm(r, "")
        _set_prt_blend(r, blend)
        _set_prt_count(r, count)
        _set_prt_emit_cycle(r, _parent_cyc(parent) if emit_cycle is None else emit_cycle)
        _set_prt_delay_zero(r)
        _set_prt_spread(r, spread)
        _set_prt_speed(r, speed)
        _set_prt_life(r, life[0], life[1])
        _set_prt_size_curve(r, sz_start, sz_mid, sz_end)
        r.start_color = sc
        r.end_color = ec
        if rot is not None:
            _set_prt_rot(r, *rot)
        _set_prt_view_dist(r, view_dist)
        _set_prt_tail(r, parent, enabled=1)
        records.append(r)

    def add_boost_elec(
        parent: int,
        donor: PrtRecord,
        name: str,
        tex: str,
        count: float,
        life: tuple[float, float],
        sz_start: tuple[float, float, float],
        sz_mid: tuple[float, float, float],
        sz_end: tuple[float, float, float],
        sc: tuple[float, float, float, float],
        ec: tuple[float, float, float, float],
        *,
        spread: float = 0.05,
        speed: float = 0.10,
        view_dist: float = 90.0,
    ) -> None:
        """Clone native sys_boost.prt Power Shard tip crackle (zero rotation/spin)."""
        add_sprite(
            parent,
            donor,
            name,
            tex,
            BLEND_ADDITIVE,
            count,
            life,
            sz_start,
            sz_mid,
            sz_end,
            sc,
            ec,
            spread=spread,
            speed=speed,
            rot=(0.0, 0.0, 0.0, 0.0, 0.0),
            view_dist=view_dist,
        )

    def add_neutral_warp(
        parent: int,
        name: str,
        mesh_ref: str,
        fxm_name: str,
        scale_val: float,
        alpha_start: float,
        *,
        count: float = 0.10,
        life: float = 10.05,
        emit_cycle: float | None = None,
        rot: tuple[float, float, float, float, float] = (0.0, 0.0, 360.0, 0.0, 0.0),
        view_dist: float = 65.0,
    ) -> None:
        # Stock env_portal.portal.warp1 pattern (count=0.10 -> sp=10.0s, life=10.05s) with constant
        # alpha eliminates every -0.650..-0.016s dead gap and 1.0x->0.45x fade snap.
        del count, life
        r = _clone_prt(d_warp)
        r.name = name
        r.texture = ""
        r.mesh = mesh_ref
        _set_prt_fxm(r, fxm_name)
        _set_prt_blend(r, BLEND_ALPHA)
        _set_prt_count(r, 0.10)
        _set_prt_emit_cycle(r, _parent_cyc(parent) if emit_cycle is None else emit_cycle)
        _set_prt_delay_zero(r)
        _set_prt_spread(r, 0.0)
        _set_prt_speed(r, 0.0)
        _set_prt_life(r, 10.05, 10.05)
        s0 = scale_val
        s1 = round(scale_val * 1.14, 4)
        _set_prt_size_curve(r, (s0, s0, s0), (s1, s1, s1), (s0, s0, s0))
        const_a = round(float(alpha_start) * 0.80, 2)
        r.start_color = (255.0, 255.0, 255.0, const_a)
        r.end_color = (255.0, 255.0, 255.0, const_a)
        _set_prt_rot(r, *rot)
        _set_prt_view_dist(r, view_dist)
        _set_prt_tail(r, parent, enabled=1)
        records.append(r)

    def add_flow_mesh(
        parent: int,
        name: str,
        mesh_ref: str,
        fxm_name: str,
        scale_xyz: tuple[float, float, float],
        alpha: float,
        *,
        life: float = 40.02,
        alpha_keys: tuple[tuple[float, float], ...] | None = None,
        view_dist: float = 95.0,
    ) -> None:
        """Mount a BLEND_ALPHA AionMaterial_Flow CGF (count=0.025, default life=40.02s, configurable case-9 spline)."""
        cyc = _parent_cyc(parent)
        r = _clone_prt(d_helix)
        r.name = name
        r.texture = ""
        r.mesh = mesh_ref
        _set_prt_fxm(r, fxm_name)
        _set_prt_blend(r, BLEND_ALPHA)
        _set_prt_count(r, 0.025)
        _set_prt_emit_cycle(r, cyc)
        _set_prt_delay_zero(r)
        _set_prt_spread(r, 0.0)
        _set_prt_speed(r, 0.0)
        _set_prt_life(r, life, life)
        _set_prt_size_curve(r, scale_xyz, scale_xyz, scale_xyz)
        r.start_color = (255.0, 255.0, 255.0, float(alpha))
        r.end_color = (255.0, 255.0, 255.0, float(alpha))
        if alpha_keys is None:
            _set_prt_flat_alpha_spline(r, alpha)
        else:
            _set_prt_alpha_spline_keys(r, alpha, alpha_keys)
        _set_prt_rot(r, 0.0, 0.0, 0.0, 0.0, 0.0)
        _set_prt_view_dist(r, view_dist)
        _set_prt_tail(r, parent, enabled=1)
        records.append(r)

    def _finish(lst: list[dict], tier: int, plus: str, root_name: str, start_idx: int) -> None:
        lst.append({"tier": tier, "plus": plus, "root": root_name, "children": len(records) - start_idx - 1})

    PS_CRACKLE = r"Effects\sys\s_frboomani_01.dds"

    # =========================================================================
    # 1. BASE / HILT COLLAR (slot 0x0c @ FX_Trail_End, fallback FX_enhance_0)
    #    Clean collar glow + calm outward obsidian wisps (+12..+20+) + warp.
    #    NO sideways cut_cw / ps_bolt spike billboards!
    # =========================================================================

    p = begin_group("af_plus.tier.t03", 0.90)
    add_sprite(p, d_glow, "af_plus.t03.glint", _tex_ref("af_mist_glint.dds"), BLEND_ADDITIVE, 1.3, (1.10, 1.55), (0.06, 0.09, 1.0), (0.10, 0.13, 1.0), (0.05, 0.08, 1.0), (175.0, 232.0, 255.0, 115.0), (130.0, 210.0, 255.0, 75.0), spread=0.03, speed=0.02, rot=(0, 360, 360, 0, 0))
    add_sprite(p, d_spark, "af_plus.t03.motes", _tex_ref("af_ice_mote.dds"), BLEND_ADDITIVE, 1.8, (1.05, 1.50), (0.024, 0.024, 0.0), (0.044, 0.044, 0.0), (0.016, 0.016, 0.0), (205.0, 242.0, 255.0, 155.0), (120.0, 210.0, 255.0, 60.0), spread=0.04, speed=0.06)
    add_neutral_warp(p, "af_plus.t03.warp", BASE_WARP_MESH_REF, "af_plus.tier.t03_warp", 0.09, 50.0, count=0.50, life=1.40, rot=(90.0, 90.0, 360.0, 0.0, 0.0), view_dist=50.0)
    _finish(tier_summary, 1, "+3", "af_plus.tier.t03", p)

    p = begin_group("af_plus.tier.t05", 0.85)
    add_sprite(p, d_ring, "af_plus.t05.ribbon", _tex_ref("af_aether_ribbon.dds"), BLEND_ADDITIVE, 1.9, (1.05, 1.45), (0.08, 0.11, 1.0), (0.12, 0.16, 1.0), (0.07, 0.10, 1.0), (96.0, 246.0, 200.0, 145.0), (60.0, 212.0, 238.0, 95.0), spread=0.04, speed=0.04, rot=(0, 360, 360, 0, 0))
    add_sprite(p, d_spark, "af_plus.t05.sparks", _tex_ref("af_star_spark.dds"), BLEND_ADDITIVE, 2.4, (0.95, 1.40), (0.026, 0.026, 0.0), (0.052, 0.052, 0.0), (0.016, 0.016, 0.0), (155.0, 255.0, 224.0, 185.0), (80.0, 230.0, 255.0, 70.0), spread=0.05, speed=0.08)
    add_neutral_warp(p, "af_plus.t05.warp", BASE_WARP_MESH_REF, "af_plus.tier.t05_warp", 0.10, 68.0, count=0.58, life=1.40, rot=(90.0, 90.0, 360.0, 0.0, 0.0), view_dist=55.0)
    _finish(tier_summary, 2, "+5", "af_plus.tier.t05", p)

    p = begin_group("af_plus.tier.t07", 0.80)
    add_sprite(p, d_spark, "af_plus.t07.flame", _tex_ref("af_ember_flame.dds"), BLEND_ADDITIVE, 2.6, (0.95, 1.35), (0.08, 0.12, 0.0), (0.14, 0.19, 0.0), (0.06, 0.10, 0.0), (255.0, 185.0, 92.0, 175.0), (255.0, 82.0, 20.0, 95.0), spread=0.05, speed=0.11, rot=(-18, 18, 36, 0, 0))
    add_sprite(p, d_spark, "af_plus.t07.embers", _tex_ref("af_star_spark.dds"), BLEND_ADDITIVE, 3.0, (0.90, 1.35), (0.030, 0.030, 0.0), (0.056, 0.056, 0.0), (0.016, 0.016, 0.0), (255.0, 224.0, 130.0, 200.0), (255.0, 102.0, 24.0, 85.0), spread=0.06, speed=0.14)
    add_neutral_warp(p, "af_plus.t07.warp", BASE_WARP_MESH_REF, "af_plus.tier.t07_warp", 0.11, 88.0, count=0.65, life=1.35, rot=(90.0, 90.0, 360.0, 0.0, 0.0), view_dist=60.0)
    _finish(tier_summary, 3, "+7", "af_plus.tier.t07", p)

    p = begin_group("af_plus.tier.t09", 0.76)
    add_sprite(p, d_ring, "af_plus.t09.wave", _tex_ref("af_aether_ribbon.dds"), BLEND_ADDITIVE, 2.2, (0.95, 1.35), (0.09, 0.13, 1.0), (0.15, 0.20, 1.0), (0.09, 0.13, 1.0), (88.0, 218.0, 255.0, 165.0), (44.0, 162.0, 255.0, 110.0), spread=0.05, speed=0.05, rot=(0, 360, 360, 0, 0))
    add_sprite(p, d_zap, "af_plus.t09.shards", _tex_ref("af_frost_shard.dds"), BLEND_ADDITIVE, 1.8, (0.80, 1.15), (0.07, 0.10, 1.0), (0.12, 0.16, 1.0), (0.06, 0.08, 1.0), (175.0, 240.0, 255.0, 175.0), (85.0, 200.0, 255.0, 95.0), spread=0.05, speed=0.05, rot=(0, 0, 0, 0, 0))
    add_sprite(p, d_spark, "af_plus.t09.sparks", _tex_ref("af_star_spark.dds"), BLEND_ADDITIVE, 2.6, (0.85, 1.30), (0.028, 0.028, 0.0), (0.056, 0.056, 0.0), (0.016, 0.016, 0.0), (195.0, 248.0, 255.0, 205.0), (80.0, 195.0, 255.0, 90.0), spread=0.06, speed=0.12)
    add_neutral_warp(p, "af_plus.t09.warp", BASE_WARP_MESH_REF, "af_plus.tier.t09_warp", 0.12, 115.0, count=0.72, life=1.35, rot=(90.0, 90.0, 360.0, 0.0, 0.0), view_dist=65.0)
    _finish(tier_summary, 4, "+9", "af_plus.tier.t09", p)

    p = begin_group("af_plus.tier.t12", 0.72)
    add_sprite(p, d_spark, "af_plus.t12.sparks", _tex_ref("af_star_spark.dds"), BLEND_ADDITIVE, 2.6, (0.85, 1.30), (0.028, 0.028, 0.0), (0.052, 0.052, 0.0), (0.015, 0.015, 0.0), (206.0, 128.0, 255.0, 195.0), (132.0, 42.0, 235.0, 85.0), spread=0.08, speed=0.14)
    add_neutral_warp(p, "af_plus.t12.warp", BASE_WARP_MESH_REF, "af_plus.tier.t12_warp", 0.14, 165.0, count=0.78, life=1.35, rot=(90.0, 90.0, 360.0, 0.0, 0.0), view_dist=70.0)
    _finish(tier_summary, 5, "+12", "af_plus.tier.t12", p)

    p = begin_group("af_plus.tier.t15", 0.68)
    add_sprite(p, d_spark, "af_plus.t15.sparks", _tex_ref("af_star_spark.dds"), BLEND_ADDITIVE, 3.0, (0.85, 1.30), (0.030, 0.030, 0.0), (0.056, 0.056, 0.0), (0.016, 0.016, 0.0), (168.0, 224.0, 255.0, 205.0), (108.0, 140.0, 255.0, 95.0), spread=0.10, speed=0.17)
    add_neutral_warp(p, "af_plus.t15.warp", BASE_WARP_MESH_REF, "af_plus.tier.t15_warp", 0.16, 195.0, count=0.85, life=1.35, rot=(90.0, 90.0, 360.0, 0.0, 0.0), view_dist=75.0)
    _finish(tier_summary, 6, "+15", "af_plus.tier.t15", p)

    p = begin_group("af_plus.tier.t20", 0.62)
    add_sprite(p, d_glow, "af_plus.t20.eclipse", _tex_ref("af_eclipse_core.dds"), BLEND_PREMUL, 1.1, (1.10, 1.50), (0.14, 0.14, 1.0), (0.22, 0.22, 1.0), (0.17, 0.17, 1.0), (255.0, 255.0, 255.0, 255.0), (255.0, 255.0, 255.0, 145.0), spread=0.03, speed=0.02, rot=(0, 360, 360, 0, 0))
    add_sprite(p, d_spark, "af_plus.t20.vortex", _tex_ref("af_star_spark.dds"), BLEND_ADDITIVE, 3.6, (0.85, 1.30), (0.032, 0.032, 0.0), (0.062, 0.062, 0.0), (0.018, 0.018, 0.0), (255.0, 214.0, 108.0, 215.0), (182.0, 96.0, 255.0, 105.0), spread=0.13, speed=0.22)
    add_neutral_warp(p, "af_plus.t20.warp", BASE_WARP_MESH_REF, "af_plus.tier.t20_warp", 0.19, 225.0, count=0.95, life=1.35, rot=(90.0, 90.0, 360.0, 0.0, 0.0), view_dist=80.0)
    _finish(tier_summary, 7, "+20", "af_plus.tier.t20", p)

    # =========================================================================
    # 2. SPINE WISPS (slots 0x41..0x43 @ __af_sp_25..75)
    #    ZERO lightning billboards or rifts along the spine (continuous lightning
    #    lives on af_helix_bolt.cgf!). Rich calm outward obsidian dark wisps!
    # =========================================================================

    p = begin_group("af_plus.mid.t03", 0.90)
    add_sprite(p, d_spark, "af_plus.mid03.motes", _tex_ref("af_ice_mote.dds"), BLEND_ADDITIVE, 1.4, (1.00, 1.45), (0.022, 0.022, 0.0), (0.042, 0.042, 0.0), (0.014, 0.014, 0.0), (205.0, 242.0, 255.0, 145.0), (120.0, 210.0, 255.0, 55.0), spread=0.04, speed=0.05)
    _finish(mid_summary, 1, "+3", "af_plus.mid.t03", p)

    p = begin_group("af_plus.mid.t05", 0.85)
    add_sprite(p, d_spark, "af_plus.mid05.sparks", _tex_ref("af_star_spark.dds"), BLEND_ADDITIVE, 2.0, (0.95, 1.35), (0.024, 0.024, 0.0), (0.048, 0.048, 0.0), (0.015, 0.015, 0.0), (155.0, 255.0, 224.0, 175.0), (80.0, 230.0, 255.0, 65.0), spread=0.05, speed=0.07)
    _finish(mid_summary, 2, "+5", "af_plus.mid.t05", p)

    p = begin_group("af_plus.mid.t07", 0.80)
    add_sprite(p, d_spark, "af_plus.mid07.flame", _tex_ref("af_ember_flame.dds"), BLEND_ADDITIVE, 1.8, (0.85, 1.25), (0.07, 0.11, 0.0), (0.12, 0.16, 0.0), (0.05, 0.09, 0.0), (255.0, 185.0, 92.0, 150.0), (255.0, 82.0, 20.0, 80.0), spread=0.05, speed=0.09, rot=(-18, 18, 36, 0, 0))
    add_sprite(p, d_spark, "af_plus.mid07.embers", _tex_ref("af_star_spark.dds"), BLEND_ADDITIVE, 2.0, (0.85, 1.25), (0.026, 0.026, 0.0), (0.050, 0.050, 0.0), (0.015, 0.015, 0.0), (255.0, 224.0, 130.0, 185.0), (255.0, 102.0, 24.0, 75.0), spread=0.06, speed=0.11)
    _finish(mid_summary, 3, "+7", "af_plus.mid.t07", p)

    p = begin_group("af_plus.mid.t09", 0.76)
    add_sprite(p, d_zap, "af_plus.mid09.shards", _tex_ref("af_frost_shard.dds"), BLEND_ADDITIVE, 1.2, (0.80, 1.15), (0.06, 0.08, 1.0), (0.11, 0.14, 1.0), (0.05, 0.07, 1.0), (175.0, 240.0, 255.0, 155.0), (85.0, 200.0, 255.0, 80.0), spread=0.05, speed=0.04, rot=(0, 0, 0, 0, 0))
    add_sprite(p, d_spark, "af_plus.mid09.sparks", _tex_ref("af_star_spark.dds"), BLEND_ADDITIVE, 2.0, (0.85, 1.25), (0.026, 0.026, 0.0), (0.052, 0.052, 0.0), (0.015, 0.015, 0.0), (195.0, 248.0, 255.0, 195.0), (80.0, 195.0, 255.0, 85.0), spread=0.06, speed=0.11)
    _finish(mid_summary, 4, "+9", "af_plus.mid.t09", p)

    p = begin_group("af_plus.mid.t12", 0.72)
    add_sprite(p, d_spark, "af_plus.mid12.sparks", _tex_ref("af_star_spark.dds"), BLEND_ADDITIVE, 2.0, (0.80, 1.25), (0.024, 0.024, 0.0), (0.048, 0.048, 0.0), (0.014, 0.014, 0.0), (206.0, 128.0, 255.0, 190.0), (132.0, 42.0, 235.0, 80.0), spread=0.08, speed=0.13)
    add_neutral_warp(p, "af_plus.mid12.warp", BASE_WARP_MESH_REF, "af_plus.tier.t12_warp", 0.12, 150.0, count=0.68, life=1.30, rot=(90.0, 90.0, 360.0, 0.0, 0.0), view_dist=65.0)
    _finish(mid_summary, 5, "+12", "af_plus.mid.t12", p)

    p = begin_group("af_plus.mid.t15", 0.68)
    add_sprite(p, d_spark, "af_plus.mid15.sparks", _tex_ref("af_star_spark.dds"), BLEND_ADDITIVE, 2.4, (0.82, 1.25), (0.026, 0.026, 0.0), (0.052, 0.052, 0.0), (0.015, 0.015, 0.0), (168.0, 224.0, 255.0, 200.0), (108.0, 140.0, 255.0, 90.0), spread=0.10, speed=0.16)
    add_neutral_warp(p, "af_plus.mid15.warp", BASE_WARP_MESH_REF, "af_plus.tier.t15_warp", 0.15, 180.0, count=0.76, life=1.30, rot=(90.0, 90.0, 360.0, 0.0, 0.0), view_dist=70.0)
    _finish(mid_summary, 6, "+15", "af_plus.mid.t15", p)

    p = begin_group("af_plus.mid.t20", 0.62)
    add_sprite(p, d_spark, "af_plus.mid20.vortex", _tex_ref("af_star_spark.dds"), BLEND_ADDITIVE, 3.0, (0.82, 1.25), (0.030, 0.030, 0.0), (0.058, 0.058, 0.0), (0.016, 0.016, 0.0), (255.0, 214.0, 108.0, 210.0), (182.0, 96.0, 255.0, 100.0), spread=0.13, speed=0.22)
    add_neutral_warp(p, "af_plus.mid20.warp", BASE_WARP_MESH_REF, "af_plus.tier.t20_warp", 0.18, 210.0, count=0.86, life=1.30, rot=(90.0, 90.0, 360.0, 0.0, 0.0), view_dist=75.0)
    _finish(mid_summary, 7, "+20", "af_plus.mid.t20", p)

    # =========================================================================
    # 3. TIP ACCENT (slot 0x0b @ FX_Trail_Front, span_m >= 0.20 m)
    #    Restrained crisp Power Shard tip crackle (+9..+20+, zero rotation,
    #    matching f_5_144.jpg's crackling tip spark!) + outward dark void + warp.
    # =========================================================================

    p = begin_group("af_plus.tip.t03", 0.90)
    add_sprite(p, d_glow, "af_plus.tip03.glint", _tex_ref("af_mist_glint.dds"), BLEND_ADDITIVE, 1.3, (1.05, 1.45), (0.05, 0.07, 1.0), (0.09, 0.12, 1.0), (0.04, 0.06, 1.0), (185.0, 236.0, 255.0, 120.0), (130.0, 210.0, 255.0, 75.0), spread=0.03, speed=0.02, rot=(0, 360, 360, 0, 0))
    add_sprite(p, d_spark, "af_plus.tip03.motes", _tex_ref("af_ice_mote.dds"), BLEND_ADDITIVE, 1.6, (0.95, 1.35), (0.022, 0.022, 0.0), (0.044, 0.044, 0.0), (0.015, 0.015, 0.0), (200.0, 242.0, 255.0, 160.0), (120.0, 210.0, 255.0, 60.0), spread=0.03, speed=0.05)
    add_neutral_warp(p, "af_plus.tip03.warp", TIP_WARP_MESH_REF, "af_plus.tier.t03_warp", 0.10, 52.0, count=0.50, life=1.35, rot=(90.0, 90.0, 360.0, 0.0, 0.0), view_dist=50.0)
    _finish(tip_summary, 1, "+3", "af_plus.tip.t03", p)

    p = begin_group("af_plus.tip.t05", 0.85)
    add_sprite(p, d_ring, "af_plus.tip05.ribbon", _tex_ref("af_aether_ribbon.dds"), BLEND_ADDITIVE, 1.8, (0.95, 1.35), (0.07, 0.10, 1.0), (0.12, 0.16, 1.0), (0.07, 0.10, 1.0), (105.0, 248.0, 204.0, 155.0), (64.0, 210.0, 235.0, 95.0), spread=0.04, speed=0.04, rot=(0, 360, 360, 0, 0))
    add_sprite(p, d_spark, "af_plus.tip05.sparks", _tex_ref("af_star_spark.dds"), BLEND_ADDITIVE, 2.2, (0.90, 1.30), (0.026, 0.026, 0.0), (0.052, 0.052, 0.0), (0.016, 0.016, 0.0), (155.0, 255.0, 224.0, 185.0), (80.0, 230.0, 255.0, 70.0), spread=0.04, speed=0.08)
    add_neutral_warp(p, "af_plus.tip05.warp", TIP_WARP_MESH_REF, "af_plus.tier.t05_warp", 0.12, 72.0, count=0.58, life=1.35, rot=(90.0, 90.0, 360.0, 0.0, 0.0), view_dist=55.0)
    _finish(tip_summary, 2, "+5", "af_plus.tip.t05", p)

    p = begin_group("af_plus.tip.t07", 0.80)
    add_sprite(p, d_spark, "af_plus.tip07.flame", _tex_ref("af_ember_flame.dds"), BLEND_ADDITIVE, 2.3, (0.90, 1.25), (0.08, 0.12, 0.0), (0.14, 0.19, 0.0), (0.06, 0.10, 0.0), (255.0, 190.0, 96.0, 185.0), (255.0, 82.0, 20.0, 95.0), spread=0.04, speed=0.10, rot=(-18, 18, 36, 0, 0))
    add_sprite(p, d_spark, "af_plus.tip07.embers", _tex_ref("af_star_spark.dds"), BLEND_ADDITIVE, 2.6, (0.85, 1.25), (0.028, 0.028, 0.0), (0.056, 0.056, 0.0), (0.016, 0.016, 0.0), (255.0, 224.0, 130.0, 205.0), (255.0, 102.0, 24.0, 85.0), spread=0.05, speed=0.12)
    add_neutral_warp(p, "af_plus.tip07.warp", TIP_WARP_MESH_REF, "af_plus.tier.t07_warp", 0.13, 90.0, count=0.65, life=1.35, rot=(90.0, 90.0, 360.0, 0.0, 0.0), view_dist=60.0)
    _finish(tip_summary, 3, "+7", "af_plus.tip.t07", p)

    p = begin_group("af_plus.tip.t09", 0.76)
    add_sprite(p, d_zap, "af_plus.tip09.shards", _tex_ref("af_frost_shard.dds"), BLEND_ADDITIVE, 2.4, (0.80, 1.15), (0.07, 0.10, 1.0), (0.13, 0.16, 1.0), (0.06, 0.08, 1.0), (175.0, 240.0, 255.0, 185.0), (85.0, 200.0, 255.0, 100.0), spread=0.05, speed=0.04, rot=(0, 0, 0, 0, 0))
    add_boost_elec(p, sb_elec1, "af_plus.tip09.ps_crackle", PS_CRACKLE, 3.2, (0.34, 0.46), (0.025, 0.025, 0.0), (0.05, 0.05, 1.0), (0.10, 0.10, 1.0), (120.0, 218.0, 255.0, 165.0), (65.0, 150.0, 255.0, 0.0), spread=0.04, speed=0.08)
    add_sprite(p, d_glow, "af_plus.tip09.core", _tex_ref("af_mist_glint.dds"), BLEND_ADDITIVE, 1.8, (0.95, 1.30), (0.08, 0.10, 1.0), (0.13, 0.16, 1.0), (0.07, 0.09, 1.0), (145.0, 228.0, 255.0, 175.0), (72.0, 188.0, 255.0, 110.0), spread=0.03, speed=0.02)
    add_neutral_warp(p, "af_plus.tip09.warp", TIP_WARP_MESH_REF, "af_plus.tier.t09_warp", 0.14, 120.0, count=0.72, life=1.35, rot=(90.0, 90.0, 360.0, 0.0, 0.0), view_dist=65.0)
    _finish(tip_summary, 4, "+9", "af_plus.tip.t09", p)

    p = begin_group("af_plus.tip.t12", 0.72)
    add_boost_elec(p, sb_elec1, "af_plus.tip12.ps_crackle", PS_CRACKLE, 3.2, (0.34, 0.48), (0.025, 0.03, 0.0), (0.055, 0.055, 1.0), (0.12, 0.12, 1.0), (188.0, 118.0, 255.0, 180.0), (112.0, 48.0, 240.0, 0.0), spread=0.04, speed=0.10)
    add_sprite(p, d_spark, "af_plus.tip12.sparks", _tex_ref("af_star_spark.dds"), BLEND_ADDITIVE, 2.4, (0.82, 1.25), (0.026, 0.026, 0.0), (0.050, 0.050, 0.0), (0.014, 0.014, 0.0), (210.0, 130.0, 255.0, 210.0), (138.0, 40.0, 240.0, 95.0), spread=0.07, speed=0.14)
    add_neutral_warp(p, "af_plus.tip12.warp", TIP_WARP_MESH_REF, "af_plus.tier.t12_warp", 0.14, 170.0, count=0.78, life=1.35, rot=(90.0, 90.0, 360.0, 0.0, 0.0), view_dist=70.0)
    _finish(tip_summary, 5, "+12", "af_plus.tip.t12", p)

    p = begin_group("af_plus.tip.t15", 0.68)
    add_boost_elec(p, sb_elec1, "af_plus.tip15.ps_crackle", PS_CRACKLE, 3.8, (0.34, 0.48), (0.03, 0.03, 0.0), (0.06, 0.06, 1.0), (0.14, 0.14, 1.0), (118.0, 224.0, 255.0, 195.0), (72.0, 148.0, 255.0, 0.0), spread=0.05, speed=0.12)
    add_sprite(p, d_spark, "af_plus.tip15.sparks", _tex_ref("af_star_spark.dds"), BLEND_ADDITIVE, 2.8, (0.82, 1.25), (0.028, 0.028, 0.0), (0.054, 0.054, 0.0), (0.016, 0.016, 0.0), (176.0, 228.0, 255.0, 215.0), (108.0, 150.0, 255.0, 100.0), spread=0.09, speed=0.18)
    add_neutral_warp(p, "af_plus.tip15.warp", TIP_WARP_MESH_REF, "af_plus.tier.t15_warp", 0.16, 200.0, count=0.85, life=1.35, rot=(90.0, 90.0, 360.0, 0.0, 0.0), view_dist=75.0)
    _finish(tip_summary, 6, "+15", "af_plus.tip.t15", p)

    p = begin_group("af_plus.tip.t20", 0.62)
    add_sprite(p, d_glow, "af_plus.tip20.eclipse", _tex_ref("af_eclipse_core.dds"), BLEND_PREMUL, 1.1, (1.10, 1.50), (0.14, 0.14, 1.0), (0.22, 0.22, 1.0), (0.17, 0.17, 1.0), (255.0, 255.0, 255.0, 255.0), (255.0, 255.0, 255.0, 145.0), spread=0.03, speed=0.02, rot=(0, 360, 360, 0, 0))
    add_boost_elec(p, sb_elec1, "af_plus.tip20.ps_crackle", PS_CRACKLE, 4.4, (0.34, 0.48), (0.03, 0.035, 0.0), (0.065, 0.065, 1.0), (0.16, 0.16, 1.0), (255.0, 218.0, 118.0, 205.0), (188.0, 96.0, 255.0, 0.0), spread=0.06, speed=0.14)
    add_sprite(p, d_spark, "af_plus.tip20.vortex", _tex_ref("af_star_spark.dds"), BLEND_ADDITIVE, 3.4, (0.82, 1.25), (0.032, 0.032, 0.0), (0.062, 0.062, 0.0), (0.018, 0.018, 0.0), (255.0, 220.0, 116.0, 225.0), (186.0, 98.0, 255.0, 110.0), spread=0.12, speed=0.22)
    add_neutral_warp(p, "af_plus.tip20.warp", TIP_WARP_MESH_REF, "af_plus.tier.t20_warp", 0.20, 230.0, count=0.95, life=1.35, rot=(90.0, 90.0, 360.0, 0.0, 0.0), view_dist=80.0)
    _finish(tip_summary, 7, "+20", "af_plus.tip.t20", p)

    # =========================================================================
    # 4. CONTINUOUS WHOLE-BLADE FLOWING SHEATHS & COILS (slot 0x44 @ FX_Trail_End)
    #    All BLEND_ALPHA (`bl = 0`), `+0x0cc = 0x000`, `t1=t2=mat_mask_black.dds`,
    #    count=0.025 (sp=40.0s), life=40.02s, flat case-3/case-9 alpha spline (ZERO 255->11->255 dip!):
    #      1. af_dark_sheath.cgf  (+9 hint -> +20+ roaring emanating obsidian cloak)
    #      2. af_helix_double.cgf (tight twin spiral + unbroken blade-edge streams)
    #      3. af_helix_bolt.cgf   (3 continuous lightning coils, ZERO sideways spikes)
    #    Single-copy alphas tuned to match v14's approved peak look with strictly monotonic +3 -> +20+.
    # =========================================================================

    p = begin_group("af_plus.helix.t03", 0.90)
    add_flow_mesh(p, "af_plus.helix03.stream", HELIX_DOUBLE_MESH_REF, "af_plus.helix.t03_flow", (0.92, 1.0, 0.92), 115.0)
    _finish(helix_summary, 1, "+3", "af_plus.helix.t03", p)

    p = begin_group("af_plus.helix.t05", 0.85)
    add_flow_mesh(p, "af_plus.helix05.stream", HELIX_DOUBLE_MESH_REF, "af_plus.helix.t05_flow", (0.96, 1.0, 0.96), 138.0)
    _finish(helix_summary, 2, "+5", "af_plus.helix.t05", p)

    p = begin_group("af_plus.helix.t07", 0.80)
    add_flow_mesh(p, "af_plus.helix07.stream", HELIX_DOUBLE_MESH_REF, "af_plus.helix.t07_flow", (1.00, 1.0, 1.00), 160.0)
    add_flow_mesh(p, "af_plus.helix07.bolt", HELIX_BOLT_MESH_REF, "af_plus.helix.t07_bolt", (1.02, 1.0, 1.02), 132.0)
    _finish(helix_summary, 3, "+7", "af_plus.helix.t07", p)

    p = begin_group("af_plus.helix.t09", 0.76)
    add_flow_mesh(p, "af_plus.helix09.stream", HELIX_DOUBLE_MESH_REF, "af_plus.helix.t09_flow", (1.04, 1.0, 1.04), 180.0)
    add_flow_mesh(p, "af_plus.helix09.bolt", HELIX_BOLT_MESH_REF, "af_plus.helix.t09_bolt", (1.06, 1.0, 1.06), 162.0)
    _finish(helix_summary, 4, "+9", "af_plus.helix.t09", p)

    p = begin_group("af_plus.helix.t12", 0.72)
    add_flow_mesh(p, "af_plus.helix12.stream", HELIX_DOUBLE_MESH_REF, "af_plus.helix.t12_flow", (1.08, 1.0, 1.08), 200.0)
    add_flow_mesh(p, "af_plus.helix12.bolt", HELIX_BOLT_MESH_REF, "af_plus.helix.t12_bolt", (1.10, 1.0, 1.10), 192.0)
    _finish(helix_summary, 5, "+12", "af_plus.helix.t12", p)

    p = begin_group("af_plus.helix.t15", 0.68)
    add_flow_mesh(p, "af_plus.helix15.stream", HELIX_DOUBLE_MESH_REF, "af_plus.helix.t15_flow", (1.13, 1.0, 1.13), 220.0)
    add_flow_mesh(p, "af_plus.helix15.bolt", HELIX_BOLT_MESH_REF, "af_plus.helix.t15_bolt", (1.15, 1.0, 1.15), 220.0)
    _finish(helix_summary, 6, "+15", "af_plus.helix.t15", p)

    p = begin_group("af_plus.helix.t20", 0.62)
    add_flow_mesh(p, "af_plus.helix20.stream", HELIX_DOUBLE_MESH_REF, "af_plus.helix.t20_flow", (1.18, 1.0, 1.18), 242.0)
    add_flow_mesh(p, "af_plus.helix20.bolt", HELIX_BOLT_MESH_REF, "af_plus.helix.t20_bolt", (1.22, 1.0, 1.22), 244.0)
    _finish(helix_summary, 7, "+20", "af_plus.helix.t20", p)

    # =========================================================================
    # 5. DRAWN-ONLY DARK OBSIDIAN SHEATH (slot 0x45 @ FX_Trail_End, exact v15 full volume)
    #    - `af_plus.dark.t{09,12,15,20}`: fades 0 -> full over 0.60s (t=0.015), then holds flat 40.02s.
    #    - `af_plus.dark_out.t{09,12,15,20}`: fades full -> 0.45*full -> 0 over 0.60s (single play).
    # =========================================================================
    dark_in_summary: list[dict] = []
    dark_out_summary: list[dict] = []
    for tier_idx, plus_lbl, tag, cyc, sc_xz, alpha in (
        (4, "+9",  "09", 0.76, 0.92, 120.0),
        (5, "+12", "12", 0.72, 1.00, 178.0),
        (6, "+15", "15", 0.68, 1.09, 214.0),
        (7, "+20", "20", 0.62, 1.20, 245.0),
    ):
        rn_in = f"af_plus.dark.t{tag}"
        p = begin_group(rn_in, cyc)
        add_flow_mesh(
            p, f"af_plus.dark{tag}.sheath", DARK_SHEATH_MESH_REF, f"af_plus.helix.t{tag}_dark",
            (sc_xz, 1.0, sc_xz), alpha,
            life=40.02, alpha_keys=((0.0, 0.0), (0.015, alpha), (1.0, alpha)),
        )
        _finish(dark_in_summary, tier_idx, plus_lbl, rn_in, p)

        rn_out = f"af_plus.dark_out.t{tag}"
        p = begin_group(rn_out, cyc)
        add_flow_mesh(
            p, f"af_plus.dark_out{tag}.sheath", DARK_SHEATH_MESH_REF, f"af_plus.helix.t{tag}_dark",
            (sc_xz, 1.0, sc_xz), alpha,
            life=0.60, alpha_keys=((0.0, alpha), (0.5, alpha * 0.45), (1.0, 0.0)),
        )
        _finish(dark_out_summary, tier_idx, plus_lbl, rn_out, p)

    # =========================================================================
    # 6. DRAWN-ONLY VOID SMOKE BILLBOARDS (slots 0x46 / 0x47..0x49 / 0x4a)
    #    Exact v15 af_void_smoke.dds anchors, sizes, spread, speed, count & alpha.
    # =========================================================================
    void_base_summary: list[dict] = []
    void_mid_summary: list[dict] = []
    void_tip_summary: list[dict] = []

    p = begin_group("af_plus.void_base.t12", 0.72)
    add_sprite(p, d_spark, "af_plus.vb12.void", _tex_ref("af_void_smoke.dds"), BLEND_ALPHA, 4.2, (1.20, 1.75), (0.18, 0.18, 0.0), (0.36, 0.36, 0.0), (0.44, 0.44, 0.0), (255.0, 255.0, 255.0, 255.0), (255.0, 255.0, 255.0, 125.0), spread=0.14, speed=0.14, rot=(0, 360, 360, 0, 0))
    _finish(void_base_summary, 5, "+12", "af_plus.void_base.t12", p)
    p = begin_group("af_plus.void_base.t15", 0.68)
    add_sprite(p, d_spark, "af_plus.vb15.void", _tex_ref("af_void_smoke.dds"), BLEND_ALPHA, 5.6, (1.25, 1.85), (0.22, 0.22, 0.0), (0.46, 0.46, 0.0), (0.56, 0.56, 0.0), (255.0, 255.0, 255.0, 255.0), (255.0, 255.0, 255.0, 145.0), spread=0.20, speed=0.22, rot=(0, 360, 360, 0, 0))
    _finish(void_base_summary, 6, "+15", "af_plus.void_base.t15", p)
    p = begin_group("af_plus.void_base.t20", 0.62)
    add_sprite(p, d_spark, "af_plus.vb20.void", _tex_ref("af_void_smoke.dds"), BLEND_ALPHA, 7.0, (1.30, 1.95), (0.27, 0.27, 0.0), (0.58, 0.58, 0.0), (0.68, 0.68, 0.0), (255.0, 255.0, 255.0, 255.0), (255.0, 255.0, 255.0, 165.0), spread=0.27, speed=0.30, rot=(0, 360, 360, 0, 0))
    _finish(void_base_summary, 7, "+20", "af_plus.void_base.t20", p)

    p = begin_group("af_plus.void_mid.t09", 0.76)
    add_sprite(p, d_spark, "af_plus.vm09.void_hint", _tex_ref("af_void_smoke.dds"), BLEND_ALPHA, 1.6, (1.05, 1.50), (0.12, 0.12, 0.0), (0.24, 0.24, 0.0), (0.30, 0.30, 0.0), (255.0, 255.0, 255.0, 140.0), (255.0, 255.0, 255.0, 60.0), spread=0.10, speed=0.10, rot=(0, 360, 360, 0, 0))
    _finish(void_mid_summary, 4, "+9", "af_plus.void_mid.t09", p)
    p = begin_group("af_plus.void_mid.t12", 0.72)
    add_sprite(p, d_spark, "af_plus.vm12.void", _tex_ref("af_void_smoke.dds"), BLEND_ALPHA, 3.4, (1.20, 1.75), (0.17, 0.17, 0.0), (0.34, 0.34, 0.0), (0.42, 0.42, 0.0), (255.0, 255.0, 255.0, 255.0), (255.0, 255.0, 255.0, 120.0), spread=0.14, speed=0.14, rot=(0, 360, 360, 0, 0))
    _finish(void_mid_summary, 5, "+12", "af_plus.void_mid.t12", p)
    p = begin_group("af_plus.void_mid.t15", 0.68)
    add_sprite(p, d_spark, "af_plus.vm15.void", _tex_ref("af_void_smoke.dds"), BLEND_ALPHA, 4.6, (1.25, 1.85), (0.21, 0.21, 0.0), (0.44, 0.44, 0.0), (0.54, 0.54, 0.0), (255.0, 255.0, 255.0, 255.0), (255.0, 255.0, 255.0, 140.0), spread=0.20, speed=0.22, rot=(0, 360, 360, 0, 0))
    _finish(void_mid_summary, 6, "+15", "af_plus.void_mid.t15", p)
    p = begin_group("af_plus.void_mid.t20", 0.62)
    add_sprite(p, d_spark, "af_plus.vm20.void", _tex_ref("af_void_smoke.dds"), BLEND_ALPHA, 5.8, (1.30, 1.95), (0.26, 0.26, 0.0), (0.56, 0.56, 0.0), (0.66, 0.66, 0.0), (255.0, 255.0, 255.0, 255.0), (255.0, 255.0, 255.0, 160.0), spread=0.27, speed=0.30, rot=(0, 360, 360, 0, 0))
    _finish(void_mid_summary, 7, "+20", "af_plus.void_mid.t20", p)

    p = begin_group("af_plus.void_tip.t12", 0.72)
    add_sprite(p, d_spark, "af_plus.vt12.void", _tex_ref("af_void_smoke.dds"), BLEND_ALPHA, 3.8, (1.20, 1.75), (0.17, 0.17, 0.0), (0.34, 0.34, 0.0), (0.42, 0.42, 0.0), (255.0, 255.0, 255.0, 255.0), (255.0, 255.0, 255.0, 120.0), spread=0.14, speed=0.14, rot=(0, 360, 360, 0, 0))
    _finish(void_tip_summary, 5, "+12", "af_plus.void_tip.t12", p)
    p = begin_group("af_plus.void_tip.t15", 0.68)
    add_sprite(p, d_spark, "af_plus.vt15.void", _tex_ref("af_void_smoke.dds"), BLEND_ALPHA, 5.2, (1.25, 1.85), (0.21, 0.21, 0.0), (0.44, 0.44, 0.0), (0.54, 0.54, 0.0), (255.0, 255.0, 255.0, 255.0), (255.0, 255.0, 255.0, 140.0), spread=0.20, speed=0.22, rot=(0, 360, 360, 0, 0))
    _finish(void_tip_summary, 6, "+15", "af_plus.void_tip.t15", p)
    p = begin_group("af_plus.void_tip.t20", 0.62)
    add_sprite(p, d_spark, "af_plus.vt20.void", _tex_ref("af_void_smoke.dds"), BLEND_ALPHA, 6.6, (1.30, 1.95), (0.27, 0.27, 0.0), (0.56, 0.56, 0.0), (0.66, 0.66, 0.0), (255.0, 255.0, 255.0, 255.0), (255.0, 255.0, 255.0, 165.0), spread=0.27, speed=0.30, rot=(0, 360, 360, 0, 0))
    _finish(void_tip_summary, 7, "+20", "af_plus.void_tip.t20", p)

    prt_bytes = PrtFile(PRT_VERSION, PRT_UNK, records).to_bytes()
    rec_names = [r.name for r in records]
    meta = {
        "version": 19,
        "prt_entry": PRT_PAK_ENTRY,
        "fxm_entry": FXM_PAK_ENTRY,
        "prt_records": len(records),
        "fxm_records": len(fxm_records),
        "tiers": tier_summary,
        "mids": mid_summary,
        "tips": tip_summary,
        "helices": helix_summary,
        "dark_in": dark_in_summary,
        "dark_out": dark_out_summary,
        "void_base": void_base_summary,
        "void_mid": void_mid_summary,
        "void_tip": void_tip_summary,
        "textures": [f"{TEX_PAK_PREFIX}/{t}" for t in CUSTOM_TEXTURES],
        "meshes": [f"{MESH_PAK_PREFIX}/{m}" for m in CUSTOM_MESHES],
    }
    return prt_bytes, fxm_bytes, rec_names, meta


def _sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(4 * 1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def _ensure_client_closed() -> None:
    cmd = (
        "$p = Get-Process -Name aion,aion.bin -ErrorAction SilentlyContinue; "
        "if ($p) { "
        "  foreach ($proc in $p) { try { $null = $proc.CloseMainWindow() } catch {} }; "
        "  Start-Sleep -Seconds 3; "
        "  $p2 = Get-Process -Name aion,aion.bin -ErrorAction SilentlyContinue; "
        "  if ($p2) { $p2 | Stop-Process -Force; Start-Sleep -Seconds 2 }; "
        "  $p3 = Get-Process -Name aion,aion.bin -ErrorAction SilentlyContinue; "
        "  if ($p3) { Write-Output ($p3.Id -join ',') } "
        "}"
    )
    res = subprocess.run(["powershell", "-NoProfile", "-Command", cmd], capture_output=True, text=True)
    if res.stdout.strip():
        raise RuntimeError(f"Failed to close Aion client processes: {res.stdout.strip()}")


def _pak_entries_need_update(pak_path: Path, entries: dict[str, bytes]) -> bool:
    with codec.read_pak(pak_path) as zf:
        by_l = {n.lower(): n for n in zf.namelist()}
        for key, data in entries.items():
            actual = by_l.get(key.lower())
            if actual is None or zf.read(actual) != data:
                return True
    return False


def stage(client_dir: Path, staging_dir: Path) -> dict:
    staging_dir.mkdir(parents=True, exist_ok=True)
    meshes_pak = client_dir / "effects/effects_Meshes.pak"
    textures_pak = client_dir / "effects/effects_Textures.pak"
    anim_pak = client_dir / "effects/effects_Animations.pak"
    if not meshes_pak.is_file() or not textures_pak.is_file() or not anim_pak.is_file():
        raise FileNotFoundError(f"Missing effects PAKs under {client_dir / 'effects'}")

    tex_bytes: dict[str, bytes] = {}
    for name in CUSTOM_TEXTURES:
        tp = TEX_DIR / name
        if not tp.is_file():
            raise FileNotFoundError(f"Missing generated texture {tp}; run generate_textures.py / generate_helix_cgfs.py first")
        tex_bytes[f"{TEX_PAK_PREFIX}/{name}"] = tp.read_bytes()

    prt_bytes, fxm_bytes, rec_names, meta = _build_assets(meshes_pak)

    loose_dir = staging_dir / "loose"
    loose_dir.mkdir(parents=True, exist_ok=True)
    (loose_dir / "af_plus.prt").write_bytes(prt_bytes)
    (loose_dir / "af_plus.fxm").write_bytes(fxm_bytes)

    with codec.read_pak(meshes_pak) as zf:
        mesh_ci = {n.lower(): n for n in zf.namelist()}
        idx_key = mesh_ci["prt/namelist_prt.index"]
        idx = NamelistIndex.parse_prt(zf.read(idx_key))
        replacements: dict[str, bytes] = {}
        additions: dict[str, bytes] = {}
        if PRT_PAK_ENTRY.lower() in mesh_ci:
            replacements[mesh_ci[PRT_PAK_ENTRY.lower()]] = prt_bytes
        else:
            additions[PRT_PAK_ENTRY] = prt_bytes
        if FXM_PAK_ENTRY.lower() in mesh_ci:
            replacements[mesh_ci[FXM_PAK_ENTRY.lower()]] = fxm_bytes
        else:
            additions[FXM_PAK_ENTRY] = fxm_bytes

    idx.upsert_bucket(PRT_LIB_STEM, "sys_weapon", {n: n for n in rec_names})
    idx_bytes = idx.to_bytes()
    replacements[idx_key] = idx_bytes
    (loose_dir / "namelist_prt.index").write_bytes(idx_bytes)

    meshes_raw = meshes_pak.read_bytes()
    staged_meshes_raw, _ = patch_pak(
        meshes_raw,
        replacements=replacements,
        additions=additions,
        compress_type=zipfile.ZIP_DEFLATED,
    )
    staged_meshes = staging_dir / "effects" / "effects_Meshes.pak"
    staged_meshes.parent.mkdir(parents=True, exist_ok=True)
    staged_meshes.write_bytes(staged_meshes_raw)

    source_hashes = {"effects/effects_Meshes.pak": hashlib.sha256(meshes_raw).hexdigest()}
    staged_hashes = {"effects/effects_Meshes.pak": hashlib.sha256(staged_meshes_raw).hexdigest()}
    staged_sizes = {"effects/effects_Meshes.pak": len(staged_meshes_raw)}

    need_tex = _pak_entries_need_update(textures_pak, tex_bytes)
    if need_tex:
        with codec.read_pak(textures_pak) as tzf:
            tex_ci = {n.lower(): n for n in tzf.namelist()}
        tex_repl: dict[str, bytes] = {}
        tex_add: dict[str, bytes] = {}
        for key, data in tex_bytes.items():
            if key.lower() in tex_ci:
                tex_repl[tex_ci[key.lower()]] = data
            else:
                tex_add[key] = data
        tex_raw = textures_pak.read_bytes()
        staged_tex_raw, _ = patch_pak(
            tex_raw,
            replacements=tex_repl or None,
            additions=tex_add or None,
            compress_type=zipfile.ZIP_DEFLATED,
        )
        staged_tex = staging_dir / "effects" / "effects_Textures.pak"
        staged_tex.write_bytes(staged_tex_raw)
        source_hashes["effects/effects_Textures.pak"] = hashlib.sha256(tex_raw).hexdigest()
        staged_hashes["effects/effects_Textures.pak"] = hashlib.sha256(staged_tex_raw).hexdigest()
        staged_sizes["effects/effects_Textures.pak"] = len(staged_tex_raw)
    else:
        print(f"  effects_Textures.pak already has all {len(CUSTOM_TEXTURES)} matching custom/af_wpfx/*.dds (unchanged)")

    mesh_bytes: dict[str, bytes] = {}
    for mname in CUSTOM_MESHES:
        mp = MESH_DIR / mname
        if not mp.is_file():
            raise FileNotFoundError(f"Missing generated mesh {mp}; run generate_helix_cgfs.py first")
        mesh_bytes[f"{MESH_PAK_PREFIX}/{mname}"] = mp.read_bytes()
    need_anim = _pak_entries_need_update(anim_pak, mesh_bytes)
    if need_anim:
        with codec.read_pak(anim_pak) as azf:
            anim_ci = {n.lower(): n for n in azf.namelist()}
        a_repl: dict[str, bytes] = {}
        a_add: dict[str, bytes] = {}
        for key, data in mesh_bytes.items():
            if key.lower() in anim_ci:
                a_repl[anim_ci[key.lower()]] = data
            else:
                a_add[key] = data
        anim_raw = anim_pak.read_bytes()
        staged_anim_raw, _ = patch_pak(
            anim_raw,
            replacements=a_repl or None,
            additions=a_add or None,
            compress_type=zipfile.ZIP_DEFLATED,
        )
        staged_anim = staging_dir / "effects" / "effects_Animations.pak"
        staged_anim.write_bytes(staged_anim_raw)
        source_hashes["effects/effects_Animations.pak"] = hashlib.sha256(anim_raw).hexdigest()
        staged_hashes["effects/effects_Animations.pak"] = hashlib.sha256(staged_anim_raw).hexdigest()
        staged_sizes["effects/effects_Animations.pak"] = len(staged_anim_raw)
    else:
        print("  effects_Animations.pak already has matching custom/af_wpfx/*.cgf (unchanged)")

    manifest = {
        "built_at": datetime.datetime.now(datetime.timezone.utc).isoformat(),
        "version": 19,
        "source_client": str(client_dir),
        "staging_dir": str(staging_dir),
        "source_hashes": source_hashes,
        "staged_hashes": staged_hashes,
        "staged_sizes": staged_sizes,
        "textures_updated": need_tex,
        "animations_updated": need_anim,
        "prt_sha256": hashlib.sha256(prt_bytes).hexdigest(),
        "fxm_sha256": hashlib.sha256(fxm_bytes).hexdigest(),
        "af_plus_bucket_hash": f"0x{aion_hash(PRT_LIB_STEM):08x}",
        "meta": meta,
    }
    (staging_dir / "manifest.json").write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    print(f"STAGED v19 OK -> {staging_dir}")
    print(f"  af_plus.prt: {len(prt_bytes)} B ({meta['prt_records']} records)")
    print(f"  af_plus.fxm: {len(fxm_bytes)} B ({meta['fxm_records']} records)")
    print(f"  effects_Meshes.pak: {len(meshes_raw)} -> {len(staged_meshes_raw)} B")
    return manifest


def install(client_dir: Path, staging_dir: Path, backup_root: Path) -> dict:
    _ensure_client_closed()
    manifest_path = staging_dir / "manifest.json"
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    stamp = datetime.datetime.now(datetime.timezone.utc).strftime("%Y%m%d-%H%M%S")
    backup_dir = backup_root / stamp
    backup_dir.mkdir(parents=True, exist_ok=True)

    receipt_files: dict[str, dict] = {}
    for rel in manifest["staged_hashes"]:
        src = staging_dir / rel
        dst = client_dir / rel
        bak = backup_dir / Path(rel).name
        if not src.is_file():
            raise FileNotFoundError(f"Missing staged file: {src}")
        cur_sha = _sha256_file(dst)
        expected_src_sha = manifest["source_hashes"][rel]
        if cur_sha != expected_src_sha:
            raise RuntimeError(f"Client {rel} changed since staging (live={cur_sha}, staged_base={expected_src_sha})")
        shutil.copy2(dst, bak)
        shutil.copy2(src, dst)
        copied_sha = _sha256_file(dst)
        expected_sha = manifest["staged_hashes"][rel]
        if copied_sha != expected_sha:
            raise RuntimeError(f"Copied SHA mismatch for {rel}: {copied_sha} != {expected_sha}")
        receipt_files[rel] = {
            "before_sha256": cur_sha,
            "after_sha256": copied_sha,
            "size": dst.stat().st_size,
            "backup": str(bak),
        }

    receipt = {
        "installed_at": datetime.datetime.now(datetime.timezone.utc).isoformat(),
        "version": manifest.get("version", 19),
        "client_dir": str(client_dir),
        "staging_dir": str(staging_dir),
        "backup_dir": str(backup_dir),
        "files": receipt_files,
    }
    receipt_path = backup_dir / "receipt.json"
    receipt_path.write_text(json.dumps(receipt, indent=2), encoding="utf-8")

    gfx_dir = client_dir / "Mods" / "GraphicsOverhaul"
    if (gfx_dir / "queued.json").is_file() and (gfx_dir / "installed.json").is_file():
        custom_skills_dir = str(Path(__file__).resolve().parents[1] / "custom-skills")
        if custom_skills_dir not in sys.path:
            sys.path.insert(0, custom_skills_dir)
        import pak_ops

        adapted = {
            "feature": "weapon-plus-fx",
            "clientRoot": str(client_dir),
            "files": [
                {
                    "path": rel,
                    "beforeSha256": info["before_sha256"],
                    "afterSha256": info["after_sha256"],
                    "backupPath": info["backup"],
                }
                for rel, info in receipt_files.items()
            ],
        }
        adapted_path = backup_dir / "receipt-pak-ops.json"
        adapted_path.write_text(json.dumps(adapted, indent=2) + "\n", encoding="utf-8")
        try:
            gfx_receipt = pak_ops.sync_graphics_overhaul_from_receipt(adapted_path, backup_root / "gfx-sync")
            print(f"  graphics-overhaul synced: {gfx_receipt}")
        except RuntimeError as exc:
            if "No matching active GraphicsOverhaul archives" not in str(exc):
                raise

    print(f"INSTALLED OK -> {client_dir}")
    print(f"  receipt: {receipt_path}")
    return receipt


def main() -> int:
    ap = argparse.ArgumentParser(description="Build/stage/install additive Aetherfall Weapon +X CryEngine assets (v19).")
    ap.add_argument("--client", type=Path, default=DEFAULT_CLIENT)
    ap.add_argument("--staging", type=Path, default=DEFAULT_STAGING, required=DEFAULT_STAGING is None)
    ap.add_argument("--backup-root", type=Path, default=DEFAULT_BACKUP_ROOT)
    ap.add_argument("--install", action="store_true", help="Install already-staged PAKs into --client with backup & receipt.")
    args = ap.parse_args()
    if args.install:
        if args.backup_root is None:
            ap.error("--backup-root (or AION_DEV_ROOT) is required with --install.")
        install(args.client, args.staging, args.backup_root)
    else:
        stage(args.client, args.staging)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
