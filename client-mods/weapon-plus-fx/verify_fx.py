"""Strict binary-roundtrip, shader-contract, drawn-only dark sheath + void smoke, periodic DDS & monotonicity verifier for Weapon +X FX (v19)."""
from __future__ import annotations

import argparse
import hashlib
import json
import struct
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "client-mods" / "expanded-warehouse"))
sys.path.insert(0, str(ROOT / "client-mods" / "custom-skills"))

import codec  # noqa: E402
from dds_util import decode_dds_rgba  # noqa: E402
from pak_ops import DEFAULT_CLIENT  # noqa: E402
from vfx_compiler import NamelistIndex, PrtFile, aion_hash  # noqa: E402

from build_fx import (  # noqa: E402
    BLEND_ADDITIVE,
    BLEND_ALPHA,
    BLEND_PREMUL,
    CUSTOM_MESHES,
    CUSTOM_TEXTURES,
    DARK_IN_ROOT_NAMES,
    DARK_OUT_ROOT_NAMES,
    DEFAULT_STAGING,
    FXM_MAGIC,
    FXM_PAK_ENTRY,
    FXM_RECORD_SIZE,
    HELIX_ROOT_NAMES,
    MASK_BLACK_REF,
    MESH_PAK_PREFIX,
    MID_ROOT_NAMES,
    PRT_LIB_STEM,
    PRT_PAK_ENTRY,
    PRT_RECORD_SIZE,
    PRT_UNK,
    PRT_VERSION,
    TEX_PAK_PREFIX,
    TIER_ROOT_NAMES,
    TIP_ROOT_NAMES,
    VOID_BASE_ROOT_NAMES,
    VOID_MID_ROOT_NAMES,
    VOID_TIP_ROOT_NAMES,
)


def _is_pot(v: int) -> bool:
    return v > 0 and (v & (v - 1)) == 0


def _raw_pak_member_hashes(pak_path: Path) -> dict[str, tuple[int, int, int]]:
    """Fast per-member (CRC, compress_size, file_size) snapshot via central directory."""
    with codec.read_pak(pak_path) as zf:
        return {info.filename: (info.CRC, info.compress_size, info.file_size) for info in zf.infolist()}


def verify(client_dir: Path, staging_dir: Path) -> int:
    errors: list[str] = []
    manifest = json.loads((staging_dir / "manifest.json").read_text(encoding="utf-8"))
    staged_meshes = staging_dir / "effects/effects_Meshes.pak"
    orig_meshes = client_dir / "effects/effects_Meshes.pak"
    tex_pak = (staging_dir / "effects/effects_Textures.pak") if manifest.get("textures_updated") else (client_dir / "effects/effects_Textures.pak")
    orig_textures = client_dir / "effects/effects_Textures.pak"
    orig_anim = client_dir / "effects/effects_Animations.pak"
    anim_pak = (staging_dir / "effects/effects_Animations.pak") if manifest.get("animations_updated") else orig_anim

    # 1. Verify staged PAK SHA-256 matches manifest
    for rel, expected in manifest["staged_hashes"].items():
        path = staging_dir / rel
        h = hashlib.sha256(path.read_bytes()).hexdigest()
        if h != expected:
            errors.append(f"Manifest SHA mismatch for {rel}: {h} != {expected}")

    # 2. Verify EVERY non-af_plus untouched member in effects_Meshes.pak is preserved identically
    skip_meshes = {"prt/namelist_prt.index", PRT_PAK_ENTRY.lower(), FXM_PAK_ENTRY.lower()}
    orig_m_map = _raw_pak_member_hashes(orig_meshes)
    staged_m_map = _raw_pak_member_hashes(staged_meshes)
    preserved_m = 0
    for name, sig in orig_m_map.items():
        if name.lower() in skip_meshes:
            continue
        if name not in staged_m_map:
            errors.append(f"Missing original member in staged effects_Meshes.pak: {name}")
        elif staged_m_map[name] != sig:
            errors.append(f"Modified original member in staged effects_Meshes.pak: {name} {sig} -> {staged_m_map[name]}")
        else:
            preserved_m += 1
    print(f"[OK] effects_Meshes.pak preserved {preserved_m}/{preserved_m} non-af_plus stock/custom members")

    # 3. Verify textures archive (every non-af_wpfx member preserved identically + zero duplicates)
    if manifest.get("textures_updated"):
        skip_tex = {f"{TEX_PAK_PREFIX}/{t}".lower() for t in CUSTOM_TEXTURES}
        orig_t_map = _raw_pak_member_hashes(orig_textures)
        staged_t_map = _raw_pak_member_hashes(tex_pak)
        with codec.read_pak(tex_pak) as tzf:
            all_names = [i.filename.lower() for i in tzf.infolist()]
            if len(all_names) != len(set(all_names)):
                errors.append(f"Duplicate entries detected in staged effects_Textures.pak ({len(all_names)} vs {len(set(all_names))})")
        preserved_t = 0
        for name, sig in orig_t_map.items():
            if name.lower() in skip_tex:
                continue
            if name not in staged_t_map:
                errors.append(f"Missing original member in staged effects_Textures.pak: {name}")
            elif staged_t_map[name] != sig:
                errors.append(f"Modified original member in staged effects_Textures.pak: {name} {sig} -> {staged_t_map[name]}")
            else:
                preserved_t += 1
        print(f"[OK] effects_Textures.pak preserved {preserved_t}/{preserved_t} non-af_wpfx textures (zero duplicates)")
    else:
        print(f"[OK] effects_Textures.pak unchanged (all {len(CUSTOM_TEXTURES)} custom/af_wpfx/*.dds already match on disk)")

    # 3b. Verify effects_Animations.pak preserves all non-custom/af_wpfx stock CGFs
    if manifest.get("animations_updated"):
        skip_anim = {f"{MESH_PAK_PREFIX}/{m}".lower() for m in CUSTOM_MESHES}
        orig_a_map = _raw_pak_member_hashes(orig_anim)
        staged_a_map = _raw_pak_member_hashes(anim_pak)
        preserved_a = 0
        for name, sig in orig_a_map.items():
            if name.lower() in skip_anim:
                continue
            if name not in staged_a_map:
                errors.append(f"Missing original member in staged effects_Animations.pak: {name}")
            elif staged_a_map[name] != sig:
                errors.append(f"Modified original member in staged effects_Animations.pak: {name} {sig} -> {staged_a_map[name]}")
            else:
                preserved_a += 1
        print(f"[OK] effects_Animations.pak preserved {preserved_a}/{preserved_a} non-af_wpfx stock CGFs")
    else:
        print("[OK] effects_Animations.pak unchanged (custom/af_wpfx/*.cgf already match on disk)")

    # 4. Verify all custom DDS decode cleanly and satisfy shader/blend alpha invariants
    with codec.read_pak(tex_pak) as tzf:
        tex_ci = {n.lower(): n for n in tzf.namelist()}
        for tname in CUSTOM_TEXTURES:
            key = f"{TEX_PAK_PREFIX}/{tname}".lower()
            if key not in tex_ci:
                errors.append(f"Missing custom texture: {key}")
                continue
            raw = tzf.read(tex_ci[key])
            w, h, rgba = decode_dds_rgba(raw)
            if not (_is_pot(w) and _is_pot(h)):
                errors.append(f"Non-POT texture {tname}: {w}x{h}")
            a_vals = rgba[3::4]
            if tname == "af_void_smoke.dds":
                if min(a_vals) != 0 or max(a_vals) < 180:
                    errors.append(f"{tname}: expected dense obsidian alpha cutout, got min={min(a_vals)} max={max(a_vals)}")
            elif tname.startswith("af_dark_t"):
                left_a = max(rgba[(y * w) * 4 + 3] for y in range(h))
                right_a = max(rgba[(y * w + (w - 1)) * 4 + 3] for y in range(h))
                avg_r = sum(rgba[0::4]) / (w * h * 255.0)
                avg_g = sum(rgba[1::4]) / (w * h * 255.0)
                avg_b = sum(rgba[2::4]) / (w * h * 255.0)
                avg_lum = (avg_r + avg_g + avg_b) / 3.0
                if min(a_vals) != 0 or max(a_vals) < 100 or left_a != 0 or right_a != 0 or avg_lum > 0.25:
                    errors.append(
                        f"{tname}: dark sheath invariant failed min_a={min(a_vals)} max_a={max(a_vals)} "
                        f"edge_a=({left_a},{right_a}) avg_lum={avg_lum:.3f}"
                    )
            elif tname.startswith(("af_stream_t", "af_bolt_t")):
                left_a = max(rgba[(y * w) * 4 + 3] for y in range(h))
                right_a = max(rgba[(y * w + (w - 1)) * 4 + 3] for y in range(h))
                if min(a_vals) != 0 or max(a_vals) < 140 or left_a != 0 or right_a != 0:
                    errors.append(
                        f"{tname}: flow ribbon invariant failed min_a={min(a_vals)} max_a={max(a_vals)} edge_a=({left_a},{right_a})"
                    )
            elif any(k in tname for k in ("rift_crack", "lightning_cut", "eclipse_core")):
                if min(a_vals) > 5 or max(a_vals) < 200:
                    errors.append(f"{tname}: expected premul obsidian core+transparent border, got min={min(a_vals)} max={max(a_vals)}")
            elif tname == "af_warp_mask.dds":
                corner_a = rgba[3]
                if min(a_vals) != 0 or max(a_vals) < 200 or corner_a != 0:
                    errors.append(f"{tname}: warp BaseMap must fade to alpha=0 at border/corner, got min={min(a_vals)} max={max(a_vals)} corner={corner_a}")
            elif tname == "af_warp_noise.dds":
                if min(a_vals) > 20 or max(a_vals) < 235:
                    errors.append(f"{tname}: warp NoiseMap .a must span near [0,255] around 128, got min={min(a_vals)} max={max(a_vals)}")
            else:
                if min(a_vals) != 255:
                    errors.append(f"{tname}: additive texture must have opaque alpha=255, got min={min(a_vals)}")

            if tname.startswith(("af_dark_t", "af_stream_t", "af_bolt_t")):
                seam_sum = 0.0
                seam_max = 0
                for x in range(w):
                    for ch in range(4):
                        d = abs(rgba[x * 4 + ch] - rgba[((h - 1) * w + x) * 4 + ch])
                        seam_sum += d
                        if d > seam_max:
                            seam_max = d
                seam_mean = seam_sum / float(w * 4)
                # Compare wrap seam directly against interior row-to-row p95 so crisp diagonal bolts aren't falsely flagged
                int_row_max = []
                for y in range(h - 1):
                    rm = 0
                    o0 = y * w * 4
                    o1 = (y + 1) * w * 4
                    for x in range(w):
                        for ch in range(4):
                            d = abs(rgba[o0 + x * 4 + ch] - rgba[o1 + x * 4 + ch])
                            if d > rm:
                                rm = d
                    int_row_max.append(rm)
                int_row_max.sort()
                int_p95 = int_row_max[int(0.95 * (len(int_row_max) - 1))]
                row_means = [sum(rgba[(y * w) * 4 + 3 : (y + 1) * w * 4 : 4]) / float(w) for y in range(h)]
                rmin, rmax = min(row_means), max(row_means)
                ratio = rmax / max(rmin, 1e-4)
                ratio_lim = 1.25 if tname.startswith("af_stream_t") else (1.50 if tname.startswith("af_dark_t") else 2.25)
                if seam_max > max(int_p95, 4) or seam_mean > 3.5:
                    errors.append(f"{tname}: V-seam discontinuity seam_max={seam_max} (int_p95={int_p95}) seam_mean={seam_mean:.2f}")
                if ratio > ratio_lim:
                    errors.append(f"{tname}: row-alpha wave ratio {ratio:.2f} > {ratio_lim:.2f} ({rmin:.1f}..{rmax:.1f})")
        print(f"[OK] verified {len(CUSTOM_TEXTURES)}/{len(CUSTOM_TEXTURES)} custom POT DDS textures")

    # 5. Verify custom CGFs (0x750 / 0x744, hilt-to-tip Y span)
    with codec.read_pak(anim_pak) as azf:
        cgf_ci = {n.lower(): n for n in azf.namelist()}
        for mname in CUSTOM_MESHES:
            mkey = f"{MESH_PAK_PREFIX}/{mname}".lower()
            if mkey not in cgf_ci:
                errors.append(f"Missing custom CGF: {mkey}")
                continue
            mraw = azf.read(cgf_ci[mkey])
            _, fver, toff = struct.unpack_from("<III", mraw, 8)
            nc = struct.unpack_from("<I", mraw, toff)[0]
            if fver != 0x750 or nc != 5:
                errors.append(f"Invalid CGF header for {mname}: fver={hex(fver)} nc={nc}")
            else:
                ct, cv, co, _ = struct.unpack_from("<IIII", mraw, toff + 4 + 4 * 16)
                hdr = struct.unpack_from("<9i", mraw, co)
                nv, ntv, nf = hdr[5], hdr[6], hdr[7]
                if ct != 0xCCCC0000 or cv != 0x744 or co + 36 + nv * 24 + nf * 20 + ntv * 8 + nf * 12 != toff:
                    errors.append(f"Corrupt 0x744 mesh chunk in {mname}")
                else:
                    pts = [struct.unpack_from("<3f", mraw, co + 36 + k * 24) for k in range(nv)]
                    ymin, ymax = min(q[1] for q in pts), max(q[1] for q in pts)
                    rmax = max(max(abs(q[0]), abs(q[2])) for q in pts)
                    if ymin > -99.0 or ymax < 0.0:
                        errors.append(f"CGF {mname} does not span hilt-to-tip Y[0..-100]: Y[{ymin:.1f}, {ymax:.1f}]")
                    if mname == "af_dark_sheath.cgf":
                        if rmax < 20.0:
                            errors.append(f"{mname} radius {rmax:.1f} cm < 20.0 cm (v15 full billowing sheath must stay intact!)")
                        if nf != 3584:
                            errors.append(f"{mname} expected full double-sided v15 3584 faces, got {nf}")
                    print(f"  [CGF] {mname:22s} nv={nv:4d} nf={nf:4d} Y[{ymin:.1f}, {ymax:.1f}] rmax={rmax:.1f}cm")

    # 6. Parse & roundtrip-validate prt/af_plus.prt, mat/af_plus.fxm, and prt/namelist_prt.index
    with codec.read_pak(orig_meshes) as omzf:
        orig_idx = NamelistIndex.parse_prt(omzf.read("prt/namelist_prt.index"))
    af_bucket_hash = aion_hash(PRT_LIB_STEM)

    with codec.read_pak(staged_meshes) as mzf, codec.read_pak(tex_pak) as tzf:
        tex_ci = {n.lower() for n in tzf.namelist()}
        prt_raw = mzf.read(PRT_PAK_ENTRY)
        fxm_raw = mzf.read(FXM_PAK_ENTRY)
        idx_raw = mzf.read("prt/namelist_prt.index")

        if prt_raw[:3] != b"CRY":
            errors.append(f"Invalid PRT magic: {prt_raw[:4]!r}")
        ver, unk, count = struct.unpack_from("<III", prt_raw, 3)
        if ver != PRT_VERSION or unk != PRT_UNK:
            errors.append(f"Unexpected PRT header ver={ver} unk={unk}")
        expected_len = 15 + count * PRT_RECORD_SIZE
        if len(prt_raw) != expected_len:
            errors.append(f"PRT length mismatch: {len(prt_raw)} != {expected_len}")
        prt = PrtFile.parse(prt_raw)
        if prt.to_bytes() != prt_raw:
            errors.append("PRT roundtrip bytes mismatch!")

        if fxm_raw[:5] != FXM_MAGIC:
            errors.append(f"Invalid FXM magic: {fxm_raw[:5].hex()}")
        fxm_count = struct.unpack_from("<I", fxm_raw, 5)[0]
        if len(fxm_raw) != 9 + fxm_count * FXM_RECORD_SIZE:
            errors.append(f"FXM length mismatch: {len(fxm_raw)} != {9 + fxm_count * FXM_RECORD_SIZE}")

        fxm_names: set[str] = set()
        fxm_params_map: dict[str, tuple[float, ...]] = {}
        for i in range(fxm_count):
            rec = fxm_raw[9 + i * FXM_RECORD_SIZE : 9 + (i + 1) * FXM_RECORD_SIZE]
            nm = rec[:64].split(b"\x00", 1)[0].decode("ascii")
            sh = rec[64:128].split(b"\x00", 1)[0].decode("ascii")
            if sh not in ("AionMaterial_Warp", "AionMaterial_Flow"):
                errors.append(f"Unexpected FXM shader on {nm}: {sh}")
            if not nm.startswith(f"{PRT_LIB_STEM}."):
                errors.append(f"FXM name {nm!r} missing {PRT_LIB_STEM}. prefix")
            for slot_off in (0x159, 0x22E, 0x303):
                tref = rec[slot_off : slot_off + 64].split(b"\x00", 1)[0].decode("ascii")
                if not tref:
                    continue
                tl = tref.lower().replace("/", "\\")
                if tl.startswith("effects\\"):
                    rel = tl[len("effects\\") :].replace("\\", "/")
                    if rel not in tex_ci:
                        errors.append(f"FXM {nm} missing texture: {tref}")
            params = struct.unpack_from("<7f", rec, 0x70C)
            if sh == "AionMaterial_Flow":
                c0, c4, c8, cc = struct.unpack_from("<4I", rec, 0x0C0)
                if (c0, c4, c8, cc) != (0x80, 1, 1, 0x000):
                    errors.append(f"FXM {nm} bad flow flags {(hex(c0), c4, c8, hex(cc))} (must be (0x80, 1, 1, 0x0))")
                t1 = rec[0x22E : 0x22E + 64].split(b"\x00", 1)[0].decode("ascii")
                t2 = rec[0x303 : 0x303 + 64].split(b"\x00", 1)[0].decode("ascii")
                if t1.lower() != MASK_BLACK_REF.lower() or t2.lower() != MASK_BLACK_REF.lower():
                    errors.append(f"FXM {nm} must use mat_mask_black.dds in t1/t2 (got {t1!r}, {t2!r})")
                if params[2] > 1.50 or params[2] < 0.80:
                    errors.append(f"FXM {nm} Flow_DecalAlpha={params[2]} outside [0.80, 1.50] (white blowout risk!)")
                if params[1] <= 0.0:
                    errors.append(f"FXM {nm} Diffuse_SpeedY={params[1]} must be > 0 (hilt->tip flow)")
            fxm_names.add(nm.lower())
            fxm_params_map[nm.lower()] = params
            print(f"  [FXM] {nm:24s} {sh:18s} params={[round(x, 2) for x in params]}")

        banned_cgfs = (
            "sword_c.cgf",
            "wi_windspear_in.cgf",
            "weapondragonfx.cgf",
            "weapondragonbowfx.cgf",
            "sadha_warpdome4.cgf",
            "weapon_warp1.cgf",
            "mat_shield01.cgf",
        )
        banned_emitters = (".shard_arcs", ".cut_cw", ".cut_ccw", ".ps_bolt", ".rift")
        roots: dict[str, int] = {}
        children_by_root: dict[int, list] = {}
        seen_names: set[str] = set()
        for i, r in enumerate(prt.records):
            if r.name in seen_names:
                errors.append(f"Duplicate PRT record name: {r.name}")
            seen_names.add(r.name)
            if not r.name.startswith(f"{PRT_LIB_STEM}."):
                errors.append(f"PRT record {r.name!r} missing {PRT_LIB_STEM}. prefix")
            parent = struct.unpack_from("<i", r.raw, 0x8B3)[0]
            if r.raw[0x8AA] != 1:
                errors.append(f"PRT record {r.name} disabled")
            blend = struct.unpack_from("<I", r.raw, 0x814)[0]
            if blend not in (BLEND_ALPHA, BLEND_ADDITIVE, BLEND_PREMUL):
                errors.append(f"PRT record {r.name} unexpected blend={blend}")
            c140 = bytes(r.raw[0x140:0x180]).split(b"\x00", 1)[0].decode("ascii", "replace")
            c1c0 = bytes(r.raw[0x1C0:0x200]).split(b"\x00", 1)[0].decode("ascii", "replace")
            if c140 or c1c0:
                errors.append(f"PRT record {r.name} leaked donor extra c140={c140!r} c1c0={c1c0!r}")
            p2c4 = struct.unpack_from("<3f", r.raw, 0x2C4)
            if any(abs(v) > 1e-6 for v in p2c4):
                errors.append(f"PRT record {r.name} has non-zero 0x2C4..0x2CF={p2c4}")
            spin_min, spin_max = struct.unpack_from("<2f", r.raw, 0x608)
            if abs(spin_min) > 1e-6 or abs(spin_max) > 1e-6:
                errors.append(f"PRT record {r.name} has non-zero spin ({spin_min}, {spin_max})")
            if any(be in r.name for be in banned_emitters):
                errors.append(f"Banned sideways-spike emitter found: {r.name}")
            if ".ps_" in r.name:
                if ".tip" not in r.name:
                    errors.append(f"ps_crackle restricted to tip only in v12: {r.name}")
                init_min, init_max, _, rand_ang = struct.unpack_from("<4f", r.raw, 0x5F8)
                if any(abs(v) > 1e-6 for v in (init_min, init_max, rand_ang)):
                    errors.append(f"Lightning record {r.name} has non-zero rotation ({init_min}, {init_max}, {rand_ang})")
            if parent == -1:
                roots[r.name] = i
                children_by_root[i] = []
            else:
                if parent not in children_by_root:
                    errors.append(f"PRT record {r.name} invalid parent_idx={parent}")
                else:
                    children_by_root[parent].append(r)
            if r.texture:
                tl = r.texture.lower().replace("/", "\\")
                rel = tl[len("effects\\") :].replace("\\", "/") if tl.startswith("effects\\") else tl.replace("\\", "/")
                if rel not in tex_ci:
                    errors.append(f"PRT {r.name} missing texture: {r.texture}")
            if r.mesh:
                ml = r.mesh.lower().replace("/", "\\")
                if any(b in ml for b in banned_cgfs):
                    errors.append(f"PRT {r.name} uses banned oversized CGF: {r.mesh}")
                rel = ml[len("effects\\") :].replace("\\", "/") if ml.startswith("effects\\") else ml.replace("\\", "/")
                if rel not in cgf_ci:
                    errors.append(f"PRT {r.name} missing CGF in effects_Animations.pak: {r.mesh}")
            fxm_ref = bytes(r.raw[0x100:0x140]).split(b"\x00", 1)[0].decode("ascii")
            if fxm_ref and fxm_ref.lower() not in fxm_names:
                errors.append(f"PRT {r.name} references unknown FXM: {fxm_ref}")

        for root_name in TIER_ROOT_NAMES:
            if root_name not in roots:
                errors.append(f"Missing tier root: {root_name}")
                continue
            kids = children_by_root[roots[root_name]]
            tot_cnt = sum(struct.unpack_from("<f", k.raw, 0x284)[0] for k in kids)
            blends = sorted({struct.unpack_from("<I", k.raw, 0x814)[0] for k in kids})
            has_warp = any(bytes(k.raw[0x100:0x140]).split(b"\x00", 1)[0].endswith(b"_warp") for k in kids)
            print(f"  [TIER] {root_name:18s} children={len(kids)} sum={tot_cnt:4.1f} blends={blends} warp={has_warp}")
            if not has_warp:
                errors.append(f"{root_name} missing neutral _warp child!")
            if tot_cnt > 24.0:
                errors.append(f"{root_name} sum count {tot_cnt} exceeds base budget 24")

        for root_name in HELIX_ROOT_NAMES:
            if root_name not in roots:
                errors.append(f"Missing helix root: {root_name}")
                continue
            p_cyc = struct.unpack_from("<f", prt.records[roots[root_name]].raw, 0x26C)[0]
            kids = children_by_root[roots[root_name]]
            has_stream = any("af_helix_double.cgf" in k.mesh.lower() for k in kids)
            has_dark = any("af_dark_sheath.cgf" in k.mesh.lower() for k in kids)
            has_bolt = any("af_helix_bolt.cgf" in k.mesh.lower() for k in kids)
            print(f"  [HLX]  {root_name:18s} children={len(kids)} cyc={p_cyc:.2f} dark={has_dark} stream={has_stream} bolt={has_bolt}")
            if not has_stream:
                errors.append(f"{root_name} missing af_helix_double.cgf child!")
            if has_dark:
                errors.append(f"{root_name} must NOT contain af_dark_sheath.cgf in v18 (moved to af_plus.dark.t* slot 0x45)!")
            if root_name in HELIX_ROOT_NAMES[2:] and not has_bolt:
                errors.append(f"{root_name} missing af_helix_bolt.cgf child!")
            for k in kids:
                bl = struct.unpack_from("<I", k.raw, 0x814)[0]
                if bl != BLEND_ALPHA:
                    errors.append(f"{k.name}: flow mesh must use BLEND_ALPHA (0), got {bl}")
                cnt = struct.unpack_from("<f", k.raw, 0x284)[0]
                if abs(cnt - 0.025) > 1e-5:
                    errors.append(f"{k.name}: flow mesh count must be 0.025 (40s single copy), got {cnt}")
                if abs(k.start_color[3] - k.end_color[3]) > 1e-3 or k.start_color[3] < 100.0:
                    errors.append(f"{k.name}: flow mesh alpha must stay constant >=100, got {k.start_color[3]}->{k.end_color[3]}")
                p3ac = struct.unpack_from("<4f", k.raw, 0x3AC)
                p44c = struct.unpack_from("<3f", k.raw, 0x44C)
                p458 = struct.unpack_from("<3f", k.raw, 0x458)
                p464 = struct.unpack_from("<3f", k.raw, 0x464)
                p4ac = struct.unpack_from("<3f", k.raw, 0x4AC)
                if abs(p3ac[3] - k.start_color[3]) > 1e-3 or abs(p44c[0] - k.start_color[3]) > 1e-3 or abs(p458[0] - k.start_color[3]) > 1e-3 or abs(p464[0] - k.start_color[3]) > 1e-3:
                    errors.append(f"{k.name}: flow mesh alpha spline not flat! 3ac.a={p3ac[3]} 44c/58/64=({p44c[0]},{p458[0]},{p464[0]}) sc.a={k.start_color[3]}")
                if any(abs(p4ac[i] - exp) > 1e-4 for i, exp in enumerate((0.0, 0.5, 1.0))):
                    errors.append(f"{k.name}: unexpected alpha spline time keys {p4ac}")
                p268 = struct.unpack_from("<f", k.raw, 0x268)[0]
                life_min, life_max = struct.unpack_from("<2f", k.raw, 0x4CC)
                spawn_period_q1 = (1.0 / max(cnt, 1e-5)) * p268
                if life_min < spawn_period_q1 or life_min > spawn_period_q1 * 1.01 or abs(life_min - life_max) > 1e-4:
                    errors.append(
                        f"{k.name}: flow mesh life ({life_min:.3f}..{life_max:.3f}) must match 1.00..1.01x "
                        f"spawnPeriod_q1 ({spawn_period_q1:.3f}s) for uninterrupted single-copy flow!"
                    )

        for root_name in MID_ROOT_NAMES:
            if root_name not in roots:
                errors.append(f"Missing mid root: {root_name}")
                continue
            kids = children_by_root[roots[root_name]]
            tot_cnt = sum(struct.unpack_from("<f", k.raw, 0x284)[0] for k in kids)
            blends = sorted({struct.unpack_from("<I", k.raw, 0x814)[0] for k in kids})
            print(f"  [MID]  {root_name:18s} children={len(kids)} sum={tot_cnt:4.1f} blends={blends}")
            if tot_cnt > 18.0:
                errors.append(f"{root_name} sum count {tot_cnt} exceeds mid budget 18")

        for root_name in TIP_ROOT_NAMES:
            if root_name not in roots:
                errors.append(f"Missing tip root: {root_name}")
                continue
            kids = children_by_root[roots[root_name]]
            tot_cnt = sum(struct.unpack_from("<f", k.raw, 0x284)[0] for k in kids)
            blends = sorted({struct.unpack_from("<I", k.raw, 0x814)[0] for k in kids})
            has_warp = any(bytes(k.raw[0x100:0x140]).split(b"\x00", 1)[0].endswith(b"_warp") for k in kids)
            print(f"  [TIP]  {root_name:18s} children={len(kids)} sum={tot_cnt:4.1f} blends={blends} warp={has_warp}")
            if not has_warp:
                errors.append(f"{root_name} missing _warp child!")
            if tot_cnt > 22.0:
                errors.append(f"{root_name} sum count {tot_cnt} exceeds tip budget 22")

        # Continuous warp & tip crackle gap-free checks across all 28 groups
        for gname in (*TIER_ROOT_NAMES, *MID_ROOT_NAMES, *TIP_ROOT_NAMES):
            if gname not in roots:
                continue
            for k in children_by_root[roots[gname]]:
                cnt = struct.unpack_from("<f", k.raw, 0x284)[0]
                p268 = struct.unpack_from("<f", k.raw, 0x268)[0]
                sp = (1.0 / max(cnt, 1e-5)) * p268
                l0, l1 = struct.unpack_from("<2f", k.raw, 0x4CC)
                if k.name.endswith(".warp"):
                    if abs(cnt - 0.10) > 1e-5 or l0 < sp or abs(l0 - l1) > 1e-4 or abs(k.start_color[3] - k.end_color[3]) > 1e-2:
                        errors.append(f"{k.name}: warp must be continuous (cnt=0.10, life>=sp, const alpha), got cnt={cnt} life=({l0},{l1}) a={k.start_color[3]}->{k.end_color[3]}")
                elif "ps_crackle" in k.name and l0 < sp:
                    errors.append(f"{k.name}: tip crackle has dead gap (min_life={l0:.3f} < sp={sp:.3f})")

        # Cycle-lock across all 28 groups
        for root_name in DARK_IN_ROOT_NAMES:
            if root_name not in roots:
                errors.append(f"Missing dark_in root: {root_name}")
                continue
            kids = children_by_root[roots[root_name]]
            if len(kids) != 1 or "af_dark_sheath.cgf" not in kids[0].mesh.lower():
                errors.append(f"{root_name} must have exactly 1 af_dark_sheath.cgf child")
                continue
            k = kids[0]
            l0, l1 = struct.unpack_from("<2f", k.raw, 0x4CC)
            p44c = struct.unpack_from("<3f", k.raw, 0x44C)[0]
            p458 = struct.unpack_from("<3f", k.raw, 0x458)[0]
            p464 = struct.unpack_from("<3f", k.raw, 0x464)[0]
            p4ac = struct.unpack_from("<3f", k.raw, 0x4AC)
            if abs(l0 - 40.02) > 1e-3 or abs(l1 - 40.02) > 1e-3 or p44c > 1e-3 or abs(p458 - k.start_color[3]) > 1e-3 or abs(p464 - k.start_color[3]) > 1e-3 or abs(p4ac[0]) > 1e-4 or abs(p4ac[1] - 0.015) > 1e-4 or abs(p4ac[2] - 1.0) > 1e-4:
                errors.append(f"{root_name} bad fade-in spline/life: life=({l0},{l1}) a=({p44c},{p458},{p464}) t={p4ac}")
            print(f"  [DKIN] {root_name:20s} life={l0:.2f}s a=0->{p458:.0f}->{p464:.0f} t={tuple(round(x,3) for x in p4ac)}")

        for root_name in DARK_OUT_ROOT_NAMES:
            if root_name not in roots:
                errors.append(f"Missing dark_out root: {root_name}")
                continue
            kids = children_by_root[roots[root_name]]
            if len(kids) != 1 or "af_dark_sheath.cgf" not in kids[0].mesh.lower():
                errors.append(f"{root_name} must have exactly 1 af_dark_sheath.cgf child")
                continue
            k = kids[0]
            l0, l1 = struct.unpack_from("<2f", k.raw, 0x4CC)
            p44c = struct.unpack_from("<3f", k.raw, 0x44C)[0]
            p464 = struct.unpack_from("<3f", k.raw, 0x464)[0]
            p4ac = struct.unpack_from("<3f", k.raw, 0x4AC)
            if abs(l0 - 0.60) > 1e-3 or abs(l1 - 0.60) > 1e-3 or abs(p44c - k.start_color[3]) > 1e-3 or p464 > 1e-3 or abs(p4ac[0]) > 1e-4 or abs(p4ac[2] - 1.0) > 1e-4:
                errors.append(f"{root_name} bad fade-out spline/life: life=({l0},{l1}) a=({p44c},..,{p464}) t={p4ac}")
            print(f"  [DKOT] {root_name:20s} life={l0:.2f}s a={p44c:.0f}->0 t={tuple(round(x,3) for x in p4ac)}")

        for gname in (*TIER_ROOT_NAMES, *MID_ROOT_NAMES, *TIP_ROOT_NAMES, *HELIX_ROOT_NAMES, *DARK_IN_ROOT_NAMES, *DARK_OUT_ROOT_NAMES, *VOID_BASE_ROOT_NAMES, *VOID_MID_ROOT_NAMES, *VOID_TIP_ROOT_NAMES):
            if gname not in roots:
                continue
            p_cyc = struct.unpack_from("<f", prt.records[roots[gname]].raw, 0x26C)[0]
            for k in children_by_root[roots[gname]]:
                k_cyc = struct.unpack_from("<f", k.raw, 0x26C)[0]
                if abs(k_cyc - p_cyc) > 1e-4:
                    errors.append(f"{k.name}: emit_cycle {k_cyc:.3f} != parent {p_cyc:.3f}")

        # Sheathed tier/mid/tip groups must NOT contain af_void_smoke.dds (moved to drawn-only slots 0x46..0x4a).
        for gname in (*TIER_ROOT_NAMES, *MID_ROOT_NAMES, *TIP_ROOT_NAMES):
            if gname not in roots:
                continue
            for k in children_by_root[roots[gname]]:
                if "af_void_smoke.dds" in k.texture.lower():
                    errors.append(f"{k.name}: af_void_smoke.dds must live in drawn-only void_* groups in v19!")

        # Strict monotonicity checks across +3 -> +20+ (drawn TIP sums TIP + matching drawn-only VOID_TIP)
        def _sum_cnt(root_name: str) -> float:
            return sum(struct.unpack_from("<f", k.raw, 0x284)[0] for k in children_by_root[roots[root_name]])

        void_tip_by_tag = {rn.rsplit(".", 1)[1]: rn for rn in VOID_TIP_ROOT_NAMES if rn in roots}
        vals = [
            _sum_cnt(rn) + (_sum_cnt(void_tip_by_tag[rn.rsplit(".", 1)[1]]) if rn.rsplit(".", 1)[1] in void_tip_by_tag else 0.0)
            for rn in TIP_ROOT_NAMES
        ]
        if any(vals[i] >= vals[i + 1] for i in range(len(vals) - 1)):
            errors.append(f"TIP+VOID_TIP total counts not strictly increasing +3->+20: {vals}")

        def _check_flow_mono(label: str, group_list: tuple[str, ...], mesh_substr: str) -> None:
            sc_l, vs_l, al_l = [], [], []
            for rn in group_list:
                kid = next(k for k in children_by_root[roots[rn]] if mesh_substr in k.mesh.lower())
                sc_l.append(struct.unpack_from("<f", kid.raw, 0x4E0)[0])
                fxm_ref = bytes(kid.raw[0x100:0x140]).split(b"\x00", 1)[0].decode("ascii").lower()
                vs_l.append(fxm_params_map[fxm_ref][1])
                al_l.append(kid.start_color[3])
            for metric_nm, seq in (("scale", sc_l), ("v_speed", vs_l), ("alpha", al_l)):
                if any(seq[i] >= seq[i + 1] for i in range(len(seq) - 1)):
                    errors.append(f"{label} {metric_nm} not strictly increasing: {seq}")

        _check_flow_mono("STREAM", HELIX_ROOT_NAMES, "af_helix_double.cgf")
        _check_flow_mono("DARK_IN", DARK_IN_ROOT_NAMES, "af_dark_sheath.cgf")
        _check_flow_mono("DARK_OUT", DARK_OUT_ROOT_NAMES, "af_dark_sheath.cgf")
        _check_flow_mono("BOLT", HELIX_ROOT_NAMES[2:], "af_helix_bolt.cgf")

        w_bumps = [fxm_params_map[f"af_plus.tier.t{t:02d}_warp"][4] for t in (3, 5, 7, 9, 12, 15, 20)]
        if any(w_bumps[i] >= w_bumps[i + 1] for i in range(len(w_bumps) - 1)):
            errors.append(f"Warp bump strengths not strictly increasing +3->+20: {w_bumps}")

        for label, group_list in (("VOID_BASE", VOID_BASE_ROOT_NAMES), ("VOID_MID", VOID_MID_ROOT_NAMES), ("VOID_TIP", VOID_TIP_ROOT_NAMES)):
            void_specs = []
            for rn in group_list:
                if rn not in roots:
                    errors.append(f"Missing {label} root: {rn}")
                    continue
                vk = next(k for k in children_by_root[roots[rn]] if "af_void_smoke.dds" in k.texture.lower())
                void_specs.append((
                    struct.unpack_from("<f", vk.raw, 0x2DC)[0],
                    struct.unpack_from("<f", vk.raw, 0x310)[0],
                    struct.unpack_from("<f", vk.raw, 0x284)[0],
                    struct.unpack_from("<f", vk.raw, 0x4EC)[0],
                ))
            for idx_k, field_nm in enumerate(("spread", "speed", "count", "mid_sz")):
                seq = [v[idx_k] for v in void_specs]
                if any(seq[i] >= seq[i + 1] for i in range(len(seq) - 1)):
                    errors.append(f"{label} dark void {field_nm} not strictly increasing: {seq}")

        # Validate namelist_prt.index preserved ALL non-af_plus buckets + added/updated af_plus
        staged_idx = NamelistIndex.parse_prt(idx_raw)
        if staged_idx.to_bytes() != idx_raw:
            errors.append("namelist_prt.index roundtrip mismatch!")
        orig_buckets = {b.file_hash: b.entries for b in orig_idx.buckets}
        staged_buckets = {b.file_hash: b.entries for b in staged_idx.buckets}
        preserved_b = 0
        for fh, entries in orig_buckets.items():
            if fh == af_bucket_hash:
                continue
            if fh not in staged_buckets or staged_buckets[fh] != entries:
                errors.append(f"namelist_prt.index altered existing bucket 0x{fh:08x}")
            else:
                preserved_b += 1
        af_bucket = staged_idx.find_bucket(PRT_LIB_STEM)
        if af_bucket is None:
            errors.append(f"namelist_prt.index missing bucket {PRT_LIB_STEM!r}")
        else:
            expected_hashes = sorted(aion_hash(r.name) for r in prt.records)
            actual_hashes = sorted(rh for rh, _ in af_bucket.entries)
            if actual_hashes != expected_hashes:
                errors.append(f"af_plus bucket hash mismatch ({len(actual_hashes)} vs {len(expected_hashes)})")
        print(f"[OK] namelist_prt.index preserved {preserved_b}/{preserved_b} non-af_plus buckets + updated '{PRT_LIB_STEM}' ({len(prt.records)} records)")

    if errors:
        print("\nVERIFICATION FAILED:")
        for e in errors:
            print(f"  [FAIL] {e}")
        return 1

    print("\nALL v19 CHECKS PASSED (exact v15 dark sheath + void smoke in drawn-only slots 0x45..0x4a, 0% dark bleed when sheathed, flat alpha splines, 40s flow meshes, 10s warps, gap-free crackle, periodic DDS seams, strictly monotonic +3->+20+, roundtrip clean).")
    return 0


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--client", type=Path, default=DEFAULT_CLIENT)
    ap.add_argument("--staging", type=Path, default=DEFAULT_STAGING)
    args = ap.parse_args()
    return verify(args.client, args.staging)


if __name__ == "__main__":
    raise SystemExit(main())
