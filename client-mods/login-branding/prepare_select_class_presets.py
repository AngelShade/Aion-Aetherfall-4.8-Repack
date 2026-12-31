"""Upgrade the 24 Select Class / Create Character preset XMLs inside Data/custompreset/custompreset.pak.

Source-proven in Game.dll (ImageBase 0x10000000):
  - REBUILD_CLASS_SEL (0x2fe5c0 -> 0x2feed9) calls 0xa26890 ("preset_%s.xml", 0xc7afe0) for
    all 24 "<l|d><m|f><warrior|scout|mage|cleric|engineer|artist>" preview slots.
  - Create Character class selection (0x699239, 0x69a249) reads the same 24 XMLs.
  - All 3 callers of clamp_body_scale 0x74eb0 (0x294356, 0x302e75, 0x367bff) convert the returned
    float via cvttss2si(v * 100.0f + 0.5f) - 100 with no separate clamp, so signed int8
    detail[30] = +95..+100 maps directly to bust_slider.h's full 1.95f..2.00f ceiling and
    drives bust_physics.h spring simulation automatically.
  - Each of the 24 class presets copies a verified adult 4.8 creator preset verbatim (scale,
    face/hair, colors, and full detail[0..42]). Females override ONLY detail[30] (bust) to
    +95..+100; males stay 100% verbatim (detail[30]=0).
  - All other 1,091 entries (including bodytypes.xml with bust max=5.0) are preserved verbatim.

Usage:
  python client-mods/login-branding/prepare_select_class_presets.py \
      --client "<path-to-4.8-client>" \
      --output "<path-to-fresh-staging-dir>"
"""
import argparse
import hashlib
import io
import json
import struct
import sys
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "expanded-warehouse"))
from codec import binary_xml, encode_binary_xml, encode_pak, read_pak  # noqa: E402

DETAIL_BYTES = 43

# Verified adult 4.8 creator donors (scale >= 0.97, npc_head_type=0, npc_hair_type=0, d[37]=d[42]=0).
# Every selected preset copies donor scale, face/hair, colors, and full detail[0..42] verbatim.
# Female presets override ONLY detail[30] (bust) to +95..+100 (1.95x..2.00x via bust_slider.h).
# Male donors naturally have detail[30] == 0, so detail[0..42] is 100% byte-for-byte verbatim.
PRESET_SPECS = {
    # --- Elyos Female (6 unique faces/hairs, authentic sculpted adult donors, bust +95..+100) ---
    "preset_lfwarrior.xml":  dict(donor="preset_lf42.xml", bust=98),
    "preset_lfscout.xml":    dict(donor="preset_lf44.xml", bust=96),
    "preset_lfmage.xml":     dict(donor="preset_lf36.xml", bust=100),
    "preset_lfcleric.xml":   dict(donor="preset_lf33.xml", bust=97),
    "preset_lfengineer.xml": dict(donor="preset_lf48.xml", bust=99),
    "preset_lfartist.xml":   dict(donor="preset_lf57.xml", bust=95),
    # --- Asmodian Female (6 unique faces/hairs, authentic adult donors, bust +95..+100) ---
    "preset_dfwarrior.xml":  dict(donor="preset_df30.xml", bust=99),
    "preset_dfscout.xml":    dict(donor="preset_df38.xml", bust=96),
    "preset_dfmage.xml":     dict(donor="preset_df33.xml", bust=100),
    "preset_dfcleric.xml":   dict(donor="preset_df36.xml", bust=97),
    "preset_dfengineer.xml": dict(donor="preset_df40.xml", bust=98),
    "preset_dfartist.xml":   dict(donor="preset_df46.xml", bust=95),
    # --- Elyos Male (100% verbatim donor scale & detail[0..42], bust == 0) ---
    "preset_lmwarrior.xml":  dict(donor="preset_lm46.xml"),
    "preset_lmscout.xml":    dict(donor="preset_lm48.xml"),
    "preset_lmmage.xml":     dict(donor="preset_lm49.xml"),
    "preset_lmcleric.xml":   dict(donor="preset_lm51.xml"),
    "preset_lmengineer.xml": dict(donor="preset_lm47.xml"),
    "preset_lmartist.xml":   dict(donor="preset_lm42.xml"),
    # --- Asmodian Male (100% verbatim donor scale & detail[0..42], bust == 0) ---
    "preset_dmwarrior.xml":  dict(donor="preset_dm52.xml"),
    "preset_dmscout.xml":    dict(donor="preset_dm53.xml"),
    "preset_dmmage.xml":     dict(donor="preset_dm54.xml"),
    "preset_dmcleric.xml":   dict(donor="preset_dm55.xml"),
    "preset_dmengineer.xml": dict(donor="preset_dm57.xml"),
    "preset_dmartist.xml":   dict(donor="preset_dm46.xml"),
}

COPY_TAGS = (
    "scale",
    "hair_type",
    "face_type",
    "feat_type1",
    "feat_type2",
    "bump_type",
    "expression_type",
    "hair_color",
    "lip_color",
    "eye_color",
    "skin_color",
)


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def parse_xml(raw: bytes) -> ET.Element:
    return binary_xml(raw) if raw[:1] == b"\x80" else ET.fromstring(raw)


def set_tag(parent: ET.Element, tag: str, value: str) -> None:
    el = parent.find(tag)
    if el is None:
        el = ET.SubElement(parent, tag)
    el.text = value


def build_updated_entry(target_name: str, target_raw: bytes, donor_raw: bytes, spec: dict):
    tgt_root = parse_xml(target_raw)
    don_root = parse_xml(donor_raw)
    tp = next(tgt_root.iter("custom_preset"))
    dp = next(don_root.iter("custom_preset"))

    # Refuse NPC-only head/hair overrides or mismatched pc_type.
    if (dp.findtext("npc_head_type") or "0").strip() not in ("", "0"):
        raise ValueError(f"{spec['donor']} has non-zero npc_head_type")
    if (dp.findtext("npc_hair_type") or "0").strip() not in ("", "0"):
        raise ValueError(f"{spec['donor']} has non-zero npc_hair_type")
    t_pc = (tp.findtext("pc_type") or "").strip()
    d_pc = (dp.findtext("pc_type") or "").strip()
    if t_pc != d_pc:
        raise ValueError(f"{target_name} ({t_pc}) != donor {spec['donor']} ({d_pc})")

    # Keep original target's identity tags (<name>, <desc>, <version>, <pc_type>, <pc_class>).
    for tag in COPY_TAGS:
        val = (dp.findtext(tag) or "").strip()
        if tag in ("bump_type", "expression_type") and not val:
            val = "0"
        if val != "":
            set_tag(tp, tag, val)

    scale = float((dp.findtext("scale") or "0").strip())
    if scale < 0.96 or scale > 1.08:
        raise ValueError(f"{spec['donor']} unexpected non-standard scale {scale}")

    for npc_tag in ("npc_head_type", "npc_hair_type", "npc_face_type", "npc_feature_type1", "npc_feature_type2"):
        set_tag(tp, npc_tag, "0")

    det_hex = (dp.findtext("detail") or "").strip().lower()
    if len(det_hex) != DETAIL_BYTES * 2:
        raise ValueError(f"{spec['donor']} invalid detail length {len(det_hex)}")
    donor_detail = bytes.fromhex(det_hex)
    if donor_detail[37] != 0 or donor_detail[42] != 0:
        raise ValueError(f"{spec['donor']} has non-zero reserved bytes d37={donor_detail[37]} d42={donor_detail[42]}")

    detail = bytearray(donor_detail)
    if t_pc in ("pc_lf", "pc_df"):
        bust_target = int(spec["bust"])
        if not (94 <= bust_target <= 100):
            raise ValueError(f"{target_name} female bust {bust_target} outside 94..100")
        detail[30] = bust_target & 0xFF
        # Prove every byte except detail[30] stayed byte-identical to the creator preset.
        for i in range(DETAIL_BYTES):
            if i != 30 and detail[i] != donor_detail[i]:
                raise AssertionError(f"{target_name} mutated byte {i}")
    elif t_pc in ("pc_lm", "pc_dm"):
        if "bust" in spec:
            raise ValueError(f"{target_name} male preset must not override bust")
        bust_val = struct.unpack_from("<b", detail, 30)[0]
        if bust_val != 0:
            raise ValueError(f"{spec['donor']} male donor has non-zero bust={bust_val}")
        if bytes(detail) != donor_detail:
            raise AssertionError(f"{target_name} male detail drifted from donor")
    else:
        raise ValueError(f"{target_name} unexpected pc_type={t_pc}")

    bust_val = struct.unpack_from("<b", detail, 30)[0]
    new_hex = detail.hex().upper()
    set_tag(tp, "detail", new_hex)

    encoded = encode_binary_xml(tgt_root)
    rt = binary_xml(encoded)
    rp = next(rt.iter("custom_preset"))
    assert (rp.findtext("pc_type") or "").strip() == t_pc
    assert (rp.findtext("detail") or "").strip().upper() == new_hex
    assert len(bytes.fromhex((rp.findtext("detail") or "").strip())) == DETAIL_BYTES

    body = list(struct.unpack_from("<12b", detail, 25))
    meta = {
        "file": target_name,
        "donor": spec["donor"],
        "pc_type": t_pc,
        "face_type": int((rp.findtext("face_type") or "0").strip()),
        "hair_type": int((rp.findtext("hair_type") or "0").strip()),
        "scale": float((rp.findtext("scale") or "1").strip()),
        "breast": body[4],
        "bust": bust_val,
        "body": body,
        "donorDetailVerbatimExceptBust": True,
    }
    return encoded, meta


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--client", type=Path, required=True, help="Client root containing Data/custompreset/custompreset.pak")
    parser.add_argument("--source-pak", type=Path, default=None, help="Optional explicit source custompreset.pak")
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()

    src_pak = args.source_pak or (args.client / "Data" / "custompreset" / "custompreset.pak")
    if not src_pak.is_file():
        raise FileNotFoundError(src_pak)

    src_sha = sha256_bytes(src_pak.read_bytes())
    updated_meta = []
    untouched = 0
    replaced = 0

    buf = io.BytesIO()
    with read_pak(src_pak) as src_zip:
        by_lower = {name.replace("\\", "/").lower(): name for name in src_zip.namelist()}
        missing = [k for k in PRESET_SPECS if k not in by_lower]
        missing_donors = [s["donor"] for s in PRESET_SPECS.values() if s["donor"].lower() not in by_lower]
        if missing or missing_donors:
            raise KeyError(f"Missing targets={missing} donors={missing_donors}")

        replacements = {}
        for key, spec in PRESET_SPECS.items():
            t_raw = src_zip.read(by_lower[key])
            d_raw = src_zip.read(by_lower[spec["donor"].lower()])
            enc, meta = build_updated_entry(key, t_raw, d_raw, spec)
            replacements[by_lower[key]] = enc
            updated_meta.append(meta)

        with zipfile.ZipFile(buf, "w", compression=zipfile.ZIP_DEFLATED) as dst_zip:
            for info in src_zip.infolist():
                zi = zipfile.ZipInfo(filename=info.filename, date_time=info.date_time)
                zi.compress_type = info.compress_type
                zi.external_attr = info.external_attr
                if info.filename in replacements:
                    dst_zip.writestr(zi, replacements[info.filename])
                    replaced += 1
                else:
                    dst_zip.writestr(zi, src_zip.read(info.filename))
                    untouched += 1

    pak_bytes = bytes(encode_pak(buf.getvalue()))
    out_pak = args.output / "Data" / "custompreset" / "custompreset.pak"
    out_pak.parent.mkdir(parents=True, exist_ok=True)
    out_pak.write_bytes(pak_bytes)

    with read_pak(src_pak) as src_zip, read_pak(out_pak) as chk_zip:
        src_names = src_zip.namelist()
        chk_names = chk_zip.namelist()
        assert src_names == chk_names, "Entry list changed!"
        for name in src_names:
            low = name.replace("\\", "/").lower()
            if low in PRESET_SPECS:
                el = binary_xml(chk_zip.read(name))
                p = next(el.iter("custom_preset"))
                raw = bytes.fromhex((p.findtext("detail") or "").strip())
                assert len(raw) == DETAIL_BYTES and raw[37] == 0 and raw[42] == 0
                # Re-verify byte-for-byte against donor inside the final output archive.
                spec = PRESET_SPECS[low]
                don_el = binary_xml(chk_zip.read(by_lower[spec["donor"].lower()]))
                don_p = next(don_el.iter("custom_preset"))
                don_raw = bytes.fromhex((don_p.findtext("detail") or "").strip())
                if "bust" in spec:
                    assert all(raw[i] == don_raw[i] for i in range(DETAIL_BYTES) if i != 30)
                    assert struct.unpack_from("<b", raw, 30)[0] == spec["bust"]
                else:
                    assert raw == don_raw
                assert float(p.findtext("scale")) == float(don_p.findtext("scale"))
            else:
                assert src_zip.read(name) == chk_zip.read(name), f"Untouched entry mutated: {name}"
        bt = binary_xml(chk_zip.read(by_lower["bodytypes.xml"]))
        bust_el = next(el for el in bt.iter("BodyScale") if el.get("name") == "bust")
        assert bust_el.get("max") == "5.0", f"bodytypes.xml bust max drifted: {bust_el.get('max')}"

    out_sha = sha256_bytes(pak_bytes)
    manifest = {
        "feature": "SelectClassPresets",
        "version": "2.0.0",
        "sourcePak": str(src_pak),
        "sourceSha256": src_sha,
        "outputPak": "Data/custompreset/custompreset.pak",
        "outputSize": len(pak_bytes),
        "outputSha256": out_sha,
        "totalEntries": replaced + untouched,
        "replacedEntries": replaced,
        "untouchedByteIdentical": untouched,
        "presets": updated_meta,
    }
    (args.output / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    print(f"OK: {out_pak} ({len(pak_bytes)} B, sha256={out_sha})")
    print(f"  replaced={replaced}, untouched_byte_identical={untouched}, bodytypes.xml bust max=5.0 verified")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
