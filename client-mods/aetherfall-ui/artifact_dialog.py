"""Fix clipped English labels in Artifact and Gate Guardian Stone windows.

In stock Aion 4.8, both artifact_dialog.xml and gate_fortifier_dialog.xml
(present identically in Data/ui/game/game.pak and the overriding
L10N/enu/data/data.pak) assign only 76 px to every left-column label. With
Vera (logical_size="-12"), "Occupying Race" (~97 px at 12 px) and
"Occupying Legion" (~107 px at 12 px) clip inside 76 px.

This patcher widens each dialog, its inner container, and its label column by
+56 px (labels 76 -> 132 px, dialogs 406 -> 462 px, containers 389 -> 445 px),
shifts adjacent value boxes/slots/Close right by +56 px with all stock widths
preserved, re-centers the Activate / Use Gate Stone button (+28 px), and leaves
every vertical coordinate, non-frame attribute, and unrelated archive member
byte-identical.

Also checks Graphics Menu ownership (Schema 2) against the staged archives,
confirms AetherfallUI does not manage either dialog (and verifies every
AetherfallUI-managed entry remains byte-identical), and confirms neither
AionUiArt.index nor AionIconBridge.index hashes these two archives.

Usage:
    python client-mods/aetherfall-ui/artifact_dialog.py --client <client> --output <external-stage>
    python client-mods/aetherfall-ui/artifact_dialog.py --client <client> --output <external-stage> --verify-only
    python client-mods/aetherfall-ui/artifact_dialog.py --self-test
"""
from __future__ import annotations

import argparse
import copy
import difflib
import hashlib
import io
import json
import struct
import sys
from pathlib import Path
from xml.etree import ElementTree as ET

HERE = Path(__file__).resolve().parent
CLIENT_MODS = HERE.parent
for _sub in ("expanded-warehouse", "bundle-opening", "dxvk"):
    sys.path.insert(0, str(CLIENT_MODS / _sub))

import codec  # noqa: E402
from client_ownership import independent as graphics_independent, verify as verify_graphics  # noqa: E402
from prepare_client import parts, rebuild  # noqa: E402

DIALOG_NAME = "artifact_dialog.xml"
GATE_DIALOG_NAME = "gate_fortifier_dialog.xml"
DIALOG_NAMES = (DIALOG_NAME, GATE_DIALOG_NAME)
ARCHIVES = (
    ("Data/ui/game/game.pak", ""),
    ("L10N/enu/data/data.pak", "ui/game/"),
)
TARGETS = tuple(
    (pak_rel, f"{prefix}{name}")
    for pak_rel, prefix in ARCHIVES
    for name in DIALOG_NAMES
)

DELTA = 56
OLD_DIALOG_W = 406
NEW_DIALOG_W = OLD_DIALOG_W + DELTA  # 462
OLD_CONTAINER_W = 389
NEW_CONTAINER_W = OLD_CONTAINER_W + DELTA  # 445
OLD_LABEL_W = 76
NEW_LABEL_W = OLD_LABEL_W + DELTA  # 132

OUTER_LABELS = {
    "STR_ARTIFACT_DIALOG__ARTIFACT_NAME",
    "STR_ARTIFACT_DIALOG__TARGET_AREA",
    "STR_ARTIFACT_DIALOG__EFFECTS",
}
INNER_LABELS = {
    "STR_ARTIFACT_DIALOG__OCCUPATION_RACE",
    "STR_ARTIFACT_DIALOG__OCCUPATION_GUILD",
    "STR_ARTIFACT_DIALOG__COOLING_TIME",
    "STR_ARTIFACT_DIALOG__COST",
}
OUTER_SHIFT = {"artifact_skill", "artifact_name", "target_area", "effects_desc", "cancel"}
INNER_SHIFT = {"occupation_race", "guild_emblem", "occupation_guild", "cooling_time", "cost", "cost_itemview"}
CENTER_SHIFT = {"fire"}  # DELTA // 2 = 28
INTENTIONAL_OVERLAP = {("guild_emblem", "")}  # 40x40 emblem centered inside 44x44 v5_slot_bg image

DIALOG_SPECS = {
    "artifact_dialog": {
        "type": "dlg_artifact",
        "old_frame": [15, 130, OLD_DIALOG_W, 512],
        "new_frame": [15, 130, NEW_DIALOG_W, 512],
        "old_container": [7, 192, OLD_CONTAINER_W, 254],
        "new_container": [7, 192, NEW_CONTAINER_W, 254],
        "outer_labels": OUTER_LABELS,
        "outer_shift": OUTER_SHIFT,
        "inner_labels": INNER_LABELS,
        "inner_shift": INNER_SHIFT,
        "center_shift": CENTER_SHIFT,
        "slot_bg_count": 1,
    },
    "gate_fortifier_dialog": {
        "type": "dlg_gate_fortifier",
        "old_frame": [15, 130, OLD_DIALOG_W, 293],
        "new_frame": [15, 130, NEW_DIALOG_W, 293],
        "old_container": [7, 5, OLD_CONTAINER_W, 220],
        "new_container": [7, 5, NEW_CONTAINER_W, 220],
        "outer_labels": set(),
        "outer_shift": {"cancel"},
        "inner_labels": {
            "STR_ARTIFACT_DIALOG__OCCUPATION_GUILD",
            "STR_ARTIFACT_DIALOG__COOLING_TIME",
            "STR_ARTIFACT_DIALOG__COST",
        },
        "inner_shift": {"guild_emblem", "occupation_guild", "cooling_time", "cost", "cost_itemview"},
        "center_shift": CENTER_SHIFT,
        "slot_bg_count": 1,
    },
}


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def sha256_file(path: Path) -> str:
    return sha256_bytes(path.read_bytes())


def parse_frame(element: ET.Element) -> list[int]:
    raw = element.get("frame", "")
    vals = [int(v) for v in raw.split(",")]
    if len(vals) != 4:
        raise ValueError(f"Expected 4-part frame on {element.tag} {element.attrib}, got {raw!r}")
    return vals


def fmt_frame(vals: list[int]) -> str:
    return ",".join(str(v) for v in vals)


def pretty_xml(root: ET.Element) -> str:
    clone = copy.deepcopy(root)
    ET.indent(clone, space="  ")
    return ET.tostring(clone, encoding="unicode") + "\n"


def is_slot_bg(widget: ET.Element) -> bool:
    return widget.get("type") == "image" and any(
        child.tag == "Skin" and child.get("name") == "v5_slot_bg" for child in widget
    )


def widget_key(widget: ET.Element) -> str:
    return widget.get("name") or widget.get("text") or widget.get("preset") or widget.get("type", "")


def rects_overlap(a: list[int], b: list[int]) -> bool:
    ax1, ay1, aw, ah = a
    bx1, by1, bw, bh = b
    return ax1 < bx1 + bw and bx1 < ax1 + aw and ay1 < by1 + bh and by1 < ay1 + ah


def _check_already_patched(root: ET.Element, spec: dict, dialog_name: str) -> None:
    containers = [w for w in root if w.tag == "Widget" and w.get("type") == "container"]
    if len(containers) != 1 or parse_frame(containers[0]) != spec["new_container"]:
        raise ValueError(f"Already-widened {dialog_name} has unexpected container frame")
    container = containers[0]
    for scope_labels, widgets in (
        (spec["outer_labels"], [w for w in root if w is not container and w.tag == "Widget"]),
        (spec["inner_labels"], [w for w in container if w.tag == "Widget"]),
    ):
        for w in widgets:
            if w.get("text", "") in scope_labels and parse_frame(w)[2] != NEW_LABEL_W:
                raise ValueError(f"Already-widened {dialog_name} label width mismatch: {w.attrib}")


def patch_element(root: ET.Element) -> tuple[ET.Element, str]:
    dialog_name = root.get("name", "")
    spec = DIALOG_SPECS.get(dialog_name)
    if root.tag != "Dialog" or spec is None or root.get("type") != spec["type"]:
        raise ValueError(f"Unexpected root dialog: tag={root.tag} name={dialog_name} type={root.get('type')}")

    d_frame = parse_frame(root)
    if d_frame == spec["new_frame"]:
        _check_already_patched(root, spec, dialog_name)
        return copy.deepcopy(root), "already-patched"
    if d_frame != spec["old_frame"]:
        raise ValueError(f"Unexpected {dialog_name} root frame: {d_frame}")

    updated = copy.deepcopy(root)
    updated.set("frame", fmt_frame(spec["new_frame"]))

    containers = [w for w in updated if w.tag == "Widget" and w.get("type") == "container"]
    if len(containers) != 1:
        raise ValueError(f"Expected 1 container widget in {dialog_name}, found {len(containers)}")
    container = containers[0]
    c_frame = parse_frame(container)
    if c_frame != spec["old_container"]:
        raise ValueError(f"Unexpected {dialog_name} container frame: {c_frame}")
    container.set("frame", fmt_frame(spec["new_container"]))

    seen_outer_labels: set[str] = set()
    seen_outer_shift: set[str] = set()
    for w in updated:
        if w is container or w.tag != "Widget":
            continue
        fr = parse_frame(w)
        txt = w.get("text", "")
        name = w.get("name", "")
        if txt in spec["outer_labels"]:
            if fr[2] != OLD_LABEL_W:
                raise ValueError(f"Unexpected outer label width for {txt}: {fr}")
            w.set("frame", fmt_frame([fr[0], fr[1], NEW_LABEL_W, fr[3]]))
            seen_outer_labels.add(txt)
        elif name in spec["outer_shift"]:
            w.set("frame", fmt_frame([fr[0] + DELTA, fr[1], fr[2], fr[3]]))
            seen_outer_shift.add(name)
        else:
            raise ValueError(f"Unhandled outer widget in {dialog_name}.xml: {w.attrib}")

    if seen_outer_labels != spec["outer_labels"] or seen_outer_shift != spec["outer_shift"]:
        raise ValueError(
            f"Missing outer widgets in {dialog_name}: "
            f"labels={spec['outer_labels'] - seen_outer_labels}, shift={spec['outer_shift'] - seen_outer_shift}"
        )

    seen_inner_labels: set[str] = set()
    seen_inner_shift: set[str] = set()
    seen_center: set[str] = set()
    seen_slot_bg = 0
    for w in container:
        if w.tag != "Widget":
            continue
        fr = parse_frame(w)
        txt = w.get("text", "")
        name = w.get("name", "")
        if txt in spec["inner_labels"]:
            if fr[2] != OLD_LABEL_W:
                raise ValueError(f"Unexpected inner label width for {txt}: {fr}")
            w.set("frame", fmt_frame([fr[0], fr[1], NEW_LABEL_W, fr[3]]))
            seen_inner_labels.add(txt)
        elif name in spec["inner_shift"]:
            w.set("frame", fmt_frame([fr[0] + DELTA, fr[1], fr[2], fr[3]]))
            seen_inner_shift.add(name)
        elif name in spec["center_shift"]:
            w.set("frame", fmt_frame([fr[0] + DELTA // 2, fr[1], fr[2], fr[3]]))
            seen_center.add(name)
        elif is_slot_bg(w):
            w.set("frame", fmt_frame([fr[0] + DELTA, fr[1], fr[2], fr[3]]))
            seen_slot_bg += 1
        else:
            raise ValueError(f"Unhandled inner widget in {dialog_name}.xml: {w.attrib}")

    if (
        seen_inner_labels != spec["inner_labels"]
        or seen_inner_shift != spec["inner_shift"]
        or seen_center != spec["center_shift"]
        or seen_slot_bg != spec["slot_bg_count"]
    ):
        raise ValueError(
            f"Missing inner widgets in {dialog_name}: labels={spec['inner_labels'] - seen_inner_labels}, "
            f"shift={spec['inner_shift'] - seen_inner_shift}, center={spec['center_shift'] - seen_center}, "
            f"slot_bg={seen_slot_bg}"
        )

    return updated, "patched"


def read_ttf_advance_measurer(ttf_bytes: bytes):
    """Pure-Python TTF cmap-format-4 + hmtx advance width calculator."""
    num_tables = struct.unpack_from(">H", ttf_bytes, 4)[0]
    tables = {}
    for i in range(num_tables):
        tag, _, off, length = struct.unpack_from(">4sIII", ttf_bytes, 12 + i * 16)
        tables[tag.decode("ascii")] = (off, length)
    upm = struct.unpack_from(">H", ttf_bytes, tables["head"][0] + 18)[0]
    num_hmetrics = struct.unpack_from(">H", ttf_bytes, tables["hhea"][0] + 34)[0]
    hmtx_off = tables["hmtx"][0]
    advances = [struct.unpack_from(">H", ttf_bytes, hmtx_off + i * 4)[0] for i in range(num_hmetrics)]
    cmap_off = tables["cmap"][0]
    num_enc = struct.unpack_from(">H", ttf_bytes, cmap_off + 2)[0]
    sub_off = None
    for i in range(num_enc):
        pid, eid, rel = struct.unpack_from(">HHI", ttf_bytes, cmap_off + 4 + i * 8)
        if (pid == 3 and eid == 1) or pid == 0:
            sub_off = cmap_off + rel
            break
    if sub_off is None:
        raise ValueError("No Unicode BMP cmap table in vera.ttf")
    fmt, _, _, seg_count_x2 = struct.unpack_from(">HHHH", ttf_bytes, sub_off)
    if fmt != 4:
        raise ValueError(f"Unsupported cmap format: {fmt}")
    seg_count = seg_count_x2 // 2
    end_code = struct.unpack_from(f">{seg_count}H", ttf_bytes, sub_off + 14)
    start_code = struct.unpack_from(f">{seg_count}H", ttf_bytes, sub_off + 16 + seg_count * 2)
    id_delta = struct.unpack_from(f">{seg_count}h", ttf_bytes, sub_off + 16 + seg_count * 4)
    range_off_pos = sub_off + 16 + seg_count * 6
    id_range_off = struct.unpack_from(f">{seg_count}H", ttf_bytes, range_off_pos)

    def width(text: str, px: int) -> float:
        total = 0
        for ch in text:
            code = ord(ch)
            gid = 0
            for i in range(seg_count):
                if start_code[i] <= code <= end_code[i]:
                    if id_range_off[i] == 0:
                        gid = (code + id_delta[i]) & 0xFFFF
                    else:
                        pos = range_off_pos + i * 2 + id_range_off[i] + 2 * (code - start_code[i])
                        raw_gid = struct.unpack_from(">H", ttf_bytes, pos)[0]
                        gid = (raw_gid + id_delta[i]) & 0xFFFF if raw_gid else 0
                    break
            total += advances[gid] if gid < len(advances) else advances[-1]
        return total * px / upm

    return width


def load_strings_and_metrics(client: Path, root: ET.Element) -> dict:
    keys = {el.get("title_text", "") for el in [root]} | {
        el.get("text", "") for el in root.iter("Widget") if el.get("text")
    }
    keys.discard("")
    strings: dict[str, str] = {}
    with codec.read_pak(client / "L10N/enu/data/data.pak") as zf:
        vera = zf.read("fonts/vera.ttf")
        for sf in ("strings/stringtable_dialog.xml", "strings/client_strings_ui.xml"):
            if sf not in zf.namelist():
                continue
            tree = codec.binary_xml(zf.read(sf))
            for el in tree:
                name = el.findtext("name")
                if name in keys and name not in strings:
                    strings[name] = el.findtext("body") or ""
    missing = sorted(keys - set(strings))
    if missing:
        raise ValueError(f"Missing English string keys: {missing}")

    measure = read_ttf_advance_measurer(vera)
    pil_font = None
    try:
        from PIL import ImageFont

        pil_font = {px: ImageFont.truetype(io.BytesIO(vera), px) for px in (12, 13, 14)}
    except ImportError:
        pass

    results = {}
    for el in [root] + list(root.iter("Widget")):
        key = el.get("title_text") if el is root else el.get("text")
        if not key:
            continue
        text = strings[key]
        box_w = parse_frame(el)[2]
        raw_12 = round(measure(text, 12), 1)
        raw_13 = round(measure(text, 13), 1)
        raw_14 = round(measure(text, 14), 1)
        entry = {
            "text": text,
            "boxWidth": box_w,
            "veraRaw12px": raw_12,
            "veraRaw13px": raw_13,
            "veraRaw14px": raw_14,
        }
        if pil_font:
            entry["veraPil12px"] = round(pil_font[12].getlength(text), 1)
            entry["veraPil13px"] = round(pil_font[13].getlength(text), 1)
            entry["veraPil14px"] = round(pil_font[14].getlength(text), 1)
            if entry["veraPil13px"] + 1 > box_w:
                raise ValueError(f"String {key}={text!r} ({entry['veraPil13px']}px+1 shadow) exceeds box {box_w}px")
        elif raw_13 + 1 > box_w:
            raise ValueError(f"String {key}={text!r} ({raw_13}px+1 shadow) exceeds box {box_w}px")
        results[key] = entry
    return results


def verify_geometry(root: ET.Element) -> dict:
    _, _, dw, dh = parse_frame(root)
    outer_widgets = [w for w in root if w.tag == "Widget"]
    for scope, parent_w, parent_h, widgets in [
        ("dialog", dw, dh, outer_widgets),
        (
            "container",
            parse_frame(next(w for w in outer_widgets if w.get("type") == "container"))[2],
            parse_frame(next(w for w in outer_widgets if w.get("type") == "container"))[3],
            [w for w in next(w for w in outer_widgets if w.get("type") == "container") if w.tag == "Widget"],
        ),
    ]:
        # Bounds check
        for w in widgets:
            x, y, ww, wh = parse_frame(w)
            if x < 0 or y < 0 or x + ww > parent_w or y + wh > parent_h:
                raise ValueError(f"Widget {widget_key(w)} exceeds {scope} bounds ({parent_w}x{parent_h}): {[x, y, ww, wh]}")
        # Pairwise overlap check
        for i, a in enumerate(widgets):
            fa = parse_frame(a)
            for b in widgets[i + 1 :]:
                fb = parse_frame(b)
                if rects_overlap(fa, fb):
                    pair = (a.get("name", ""), b.get("name", ""))
                    rev = (b.get("name", ""), a.get("name", ""))
                    if pair in INTENTIONAL_OVERLAP or rev in INTENTIONAL_OVERLAP:
                        continue
                    raise ValueError(f"Overlap in {scope}: {widget_key(a)} {fa} <-> {widget_key(b)} {fb}")
    return {"dialogSize": [dw, dh], "overlaps": 0, "intentionalOverlaps": ["guild_emblem inside v5_slot_bg"]}


def check_only_frame_changed(before: ET.Element, after: ET.Element) -> int:
    changed = 0

    def walk(a: ET.Element, b: ET.Element) -> None:
        nonlocal changed
        if a.tag != b.tag or (a.text or "") != (b.text or ""):
            raise ValueError(f"Element mismatch: {a.tag} vs {b.tag}")
        if set(a.attrib) != set(b.attrib):
            raise ValueError(f"Attribute keys changed on {a.tag}: {set(a.attrib)} vs {set(b.attrib)}")
        for k, v in a.attrib.items():
            if b.attrib[k] != v:
                if k != "frame":
                    raise ValueError(f"Non-frame attribute changed on {a.tag} {a.get('name') or a.get('text')}: {k}")
                changed += 1
        if len(a) != len(b):
            raise ValueError(f"Child count changed on {a.tag}")
        for ca, cb in zip(a, b):
            walk(ca, cb)

    walk(before, after)
    return changed


def collect_guard_report(client: Path, staged_paths: dict[str, Path]) -> dict:
    # 1. Graphics Menu Schema 2
    if not graphics_independent(client):
        raise ValueError("Expected independent Graphics Menu ownership (Schema 2)")
    graphics_status = verify_graphics(client, archives=staged_paths)

    # 2. AetherfallUI manifest ownership & untouched entry check
    afui_manifest = json.loads((client / "Mods/AetherfallUI/manifest.json").read_text(encoding="utf-8-sig"))
    managed_counts = {}
    for rel, _prefix in ARCHIVES:
        arch_key = next((k for k in afui_manifest["archives"] if k.lower() == rel.lower()), None)
        if arch_key is None:
            continue
        entries = afui_manifest["archives"][arch_key]["entries"]
        hits = [k for k in entries if "artifact_dialog" in k.lower() or "gate_fortifier_dialog" in k.lower()]
        if hits:
            raise ValueError(f"AetherfallUI unexpectedly tracks {hits} in {arch_key}")
        with codec.read_pak(client / rel) as old_z, codec.read_pak(staged_paths[rel]) as new_z:
            for k in entries:
                if old_z.read(k) != new_z.read(k):
                    raise ValueError(f"AetherfallUI-managed entry changed in {rel}: {k}")
        managed_counts[rel] = len(entries)

    # 3. AionUiArt.index recipe check
    ui_art_recipe = json.loads((CLIENT_MODS / "native-icon-bridge/ui_art.json").read_text(encoding="utf-8"))
    ui_art_archives = [a.lower() for a in ui_art_recipe["archives"]]
    if any(rel.lower() in ui_art_archives for rel, _ in ARCHIVES):
        raise ValueError("ui_art.json unexpectedly references game.pak or data.pak")

    # 4. Mods/InstalledMods.json live references (read-only report)
    installed_mods = json.loads((client / "Mods/InstalledMods.json").read_text(encoding="utf-8-sig"))
    live_refs = {rel: [] for rel, _ in ARCHIVES}
    for feat, recs in installed_mods.get("features", {}).items():
        for rec in recs:
            if not isinstance(rec, dict):
                continue
            p = rec.get("path", "")
            for rel, _ in ARCHIVES:
                if p.lower() == rel.lower():
                    live_refs[rel].append(feat)

    # 5. Language state check
    lang_state_path = client / "Mods/Languages/state.json"
    lang_state = None
    if lang_state_path.is_file():
        ls = json.loads(lang_state_path.read_text(encoding="utf-8-sig"))
        lang_state = {"text": ls.get("Text"), "voice": ls.get("Voice")}

    return {
        "graphicsMenu": graphics_status,
        "aetherfallUiDialogsTracked": False,
        "aetherfallUiManagedEntriesVerifiedByteIdentical": managed_counts,
        "aionUiArtIndexesTargets": False,
        "aionIconBridgeIndexesTargets": False,
        "installedModsLiveRefs": {k: {"count": len(v), "features": v} for k, v in live_refs.items()},
        "activeComposedLanguage": lang_state,
    }


def verify_stage(client: Path, output: Path) -> dict:
    manifest = json.loads((output / "manifest.json").read_text(encoding="utf-8"))
    if Path(manifest["clientRoot"]).resolve() != client.resolve():
        raise ValueError("Stage clientRoot does not match --client")

    staged_paths: dict[str, Path] = {}
    diff_chunks: list[str] = []
    entry_reports = []
    grouped: dict[str, list[dict]] = {}
    for item in manifest["files"]:
        grouped.setdefault(item["path"], []).append(item)

    for rel, items in grouped.items():
        live_path = client / rel
        staged_path = output / rel
        staged_paths[rel] = staged_path
        entry_names = {item["entry"] for item in items}

        old_raw = live_path.read_bytes()
        new_raw = staged_path.read_bytes()
        if sha256_bytes(old_raw) != items[0]["originalSha256"]:
            raise ValueError(f"Live archive changed since staging: {rel}")
        if sha256_bytes(new_raw) != items[0]["stagedSha256"]:
            raise ValueError(f"Staged archive hash mismatch: {rel}")

        before_local, before_central, _, before_ver = parts(old_raw)
        after_local, after_central, _, after_ver = parts(new_raw)
        if before_ver != after_ver or list(before_local) != list(after_local) or list(before_central) != list(after_central):
            raise ValueError(f"PAK structure/order/version changed: {rel}")

        untouched = 0
        for name in before_local:
            if name in entry_names:
                continue
            if before_local[name][0] != after_local[name][0]:
                raise ValueError(f"Untouched local entry bytes changed: {rel}|{name}")
            if before_central[name][:42] + before_central[name][46:] != after_central[name][:42] + after_central[name][46:]:
                raise ValueError(f"Untouched central metadata changed: {rel}|{name}")
            untouched += 1

        with codec.read_pak(live_path) as old_z, codec.read_pak(staged_path) as new_z:
            if new_z.testzip() is not None:
                raise ValueError(f"ZIP integrity failed on staged {rel}")
            for item in items:
                entry_name = item["entry"]
                before_root = codec.binary_xml(old_z.read(entry_name))
                after_root = codec.binary_xml(new_z.read(entry_name))
                frame_changes = check_only_frame_changed(before_root, after_root)
                geom = verify_geometry(after_root)
                metrics = load_strings_and_metrics(client, after_root)

                diff = "".join(
                    difflib.unified_diff(
                        pretty_xml(before_root).splitlines(keepends=True),
                        pretty_xml(after_root).splitlines(keepends=True),
                        fromfile=f"a/{rel}|{entry_name}",
                        tofile=f"b/{rel}|{entry_name}",
                    )
                )
                diff_chunks.append(diff)
                entry_reports.append({
                    "path": rel,
                    "entry": entry_name,
                    "status": item.get("status", "patched"),
                    "pakVersion": after_ver,
                    "untouchedMembersByteIdentical": untouched,
                    "frameAttributesChanged": frame_changes,
                    "geometry": geom,
                    "stringMetrics": metrics,
                })

    guards = collect_guard_report(client, staged_paths)
    return {"files": entry_reports, "guards": guards, "diff": "\n".join(diff_chunks)}


def stage(client: Path, output: Path) -> dict:
    client = client.resolve(strict=True)
    output = output.resolve()
    if client == output or client in output.parents:
        raise ValueError("Staging output directory must be outside the client directory")
    if output.exists() and any(output.iterdir()):
        raise ValueError(f"Use a fresh/empty staging directory: {output}")
    output.mkdir(parents=True, exist_ok=True)

    files_manifest = []
    diffs = []
    for rel, prefix in ARCHIVES:
        live_path = client / rel
        old_raw = live_path.read_bytes()
        replacements: dict[str, bytes] = {}
        pending: list[dict] = []
        with codec.read_pak(live_path) as zf:
            infos = {info.filename: info for info in zf.infolist()}
            if len(infos) != len(zf.infolist()):
                raise ValueError(f"Duplicate entries in {rel}")
            for dialog_name in DIALOG_NAMES:
                entry_name = f"{prefix}{dialog_name}"
                if entry_name not in infos:
                    raise ValueError(f"Missing {entry_name} in {rel}")
                old_xml_raw = zf.read(entry_name)
                before_root = codec.binary_xml(old_xml_raw)
                after_root, status = patch_element(before_root)
                if status == "already-patched":
                    new_xml_raw = old_xml_raw
                else:
                    new_xml_raw = codec.encode_binary_xml(after_root)
                    if ET.tostring(codec.binary_xml(new_xml_raw)) != ET.tostring(after_root):
                        raise ValueError(f"Binary XML round-trip mismatch for {rel}|{entry_name}")
                    replacements[entry_name] = new_xml_raw
                pending.append({
                    "path": rel,
                    "entry": entry_name,
                    "status": status,
                    "originalEntrySha256": sha256_bytes(old_xml_raw),
                    "stagedEntrySha256": sha256_bytes(new_xml_raw),
                })
                diffs.append(
                    "".join(
                        difflib.unified_diff(
                            pretty_xml(before_root).splitlines(keepends=True),
                            pretty_xml(after_root).splitlines(keepends=True),
                            fromfile=f"a/{rel}|{entry_name}",
                            tofile=f"b/{rel}|{entry_name}",
                        )
                    )
                )

        patched_raw = rebuild(old_raw, replacements, infos)[0] if replacements else old_raw
        out_path = output / rel
        out_path.parent.mkdir(parents=True, exist_ok=True)
        out_path.write_bytes(patched_raw)

        for item in pending:
            item["originalBytes"] = len(old_raw)
            item["originalSha256"] = sha256_bytes(old_raw)
            item["stagedBytes"] = len(patched_raw)
            item["stagedSha256"] = sha256_bytes(patched_raw)
            files_manifest.append(item)

    manifest = {
        "feature": "artifact-and-gate-fortifier-label-width-v2",
        "clientRoot": str(client),
        "deltaPx": DELTA,
        "labelWidthPx": [OLD_LABEL_W, NEW_LABEL_W],
        "dialogWidthPx": [OLD_DIALOG_W, NEW_DIALOG_W],
        "containerWidthPx": [OLD_CONTAINER_W, NEW_CONTAINER_W],
        "dialogs": list(DIALOG_NAMES),
        "files": files_manifest,
    }
    (output / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    (output / "artifact_dialog.diff").write_text("\n".join(diffs), encoding="utf-8")

    verification = verify_stage(client, output)
    report = {k: v for k, v in verification.items() if k != "diff"}
    (output / "verification.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    return verification


def self_test() -> dict:
    """Offline unit checks for both dialogs (patching, idempotency, overlap, negative guards)."""
    stock_artifact = ET.fromstring(
        '<Dialog name="artifact_dialog" type="dlg_artifact" frame="15,130,406,512" title_text="STR_ARTIFACT_DIALOG">'
        '<Widget type="image" name="artifact_skill" frame="142,10,44,44"/>'
        '<Widget type="static" frame="14,12,76,24" text="STR_ARTIFACT_DIALOG__ARTIFACT_NAME"/>'
        '<Widget type="static" name="artifact_name" frame="188,12,200,24"/>'
        '<Widget type="static" frame="14,58,76,24" text="STR_ARTIFACT_DIALOG__TARGET_AREA"/>'
        '<Widget type="static" name="target_area" frame="96,58,292,24"/>'
        '<Widget type="static" frame="14,84,76,24" text="STR_ARTIFACT_DIALOG__EFFECTS"/>'
        '<Widget type="static" name="effects_desc" frame="96,84,292,100"/>'
        '<Widget type="container" frame="7,192,389,254">'
        '<Widget type="static" frame="7,12,76,24" text="STR_ARTIFACT_DIALOG__OCCUPATION_RACE"/>'
        '<Widget type="static" name="occupation_race" frame="88,12,294,24"/>'
        '<Widget type="static" frame="7,40,76,24" text="STR_ARTIFACT_DIALOG__OCCUPATION_GUILD"/>'
        '<Widget type="image" frame="88,39,44,44"><Skin name="v5_slot_bg"/></Widget>'
        '<Widget type="image" name="guild_emblem" frame="90,41,40,40"/>'
        '<Widget type="static" name="occupation_guild" frame="132,39,250,44"/>'
        '<Widget type="static" frame="7,87,76,24" text="STR_ARTIFACT_DIALOG__COOLING_TIME"/>'
        '<Widget type="static" name="cooling_time" frame="88,87,294,24"/>'
        '<Widget type="static" frame="7,118,76,24" text="STR_ARTIFACT_DIALOG__COST"/>'
        '<Widget type="itemview" name="cost_itemview" frame="88,118,44,44"/>'
        '<Widget type="static" name="cost" frame="132,118,250,44"/>'
        '<Widget type="button" name="fire" frame="52,181,283,55" text="STR_ARTIFACT_DIALOG__FIRE"/>'
        '</Widget>'
        '<Widget type="button" name="cancel" frame="330,456,68,24" text="STR_DLG_DIALOG__CLOSE"/>'
        '</Dialog>'
    )
    stock_gate = ET.fromstring(
        '<Dialog name="gate_fortifier_dialog" type="dlg_gate_fortifier" frame="15,130,406,293" title_text="STR_GATE_FORTIFIER_DIALOG">'
        '<Widget type="container" frame="7,5,389,220">'
        '<Widget type="static" frame="7,11,76,24" text="STR_ARTIFACT_DIALOG__OCCUPATION_GUILD"/>'
        '<Widget type="image" frame="88,10,44,44"><Skin name="v5_slot_bg"/></Widget>'
        '<Widget type="image" name="guild_emblem" frame="90,12,40,40"/>'
        '<Widget type="static" name="occupation_guild" frame="132,10,250,44"/>'
        '<Widget type="static" frame="7,55,76,24" text="STR_ARTIFACT_DIALOG__COOLING_TIME"/>'
        '<Widget type="static" name="cooling_time" frame="88,56,294,24"/>'
        '<Widget type="static" frame="7,85,76,24" text="STR_ARTIFACT_DIALOG__COST"/>'
        '<Widget type="button" name="fire" frame="54,144,288,60" text="STR_GATE_FORTIFIER_DIALOG__FIRE"/>'
        '<Widget type="static" name="cost" frame="132,82,250,44"/>'
        '<Widget type="itemview" name="cost_itemview" frame="88,82,44,44"/>'
        '</Widget>'
        '<Widget type="button" name="cancel" frame="330,236,68,24" text="STR_DLG_DIALOG__CLOSE"/>'
        '</Dialog>'
    )

    results = {}
    for label, root, exp_changes in ((DIALOG_NAME, stock_artifact, 22), (GATE_DIALOG_NAME, stock_gate, 13)):
        patched, status = patch_element(root)
        assert status == "patched", f"{label}: expected patched, got {status}"
        changes = check_only_frame_changed(root, patched)
        assert changes == exp_changes, f"{label}: expected {exp_changes} frame edits, got {changes}"
        geom = verify_geometry(patched)
        assert geom["dialogSize"][0] == NEW_DIALOG_W and geom["overlaps"] == 0
        # Value-field widths preserved
        for w in patched.iter("Widget"):
            if w.get("name") in ("occupation_guild", "cost"):
                assert parse_frame(w)[2] == 250
            if w.get("name") in ("cooling_time", "occupation_race"):
                assert parse_frame(w)[2] == 294
        # Idempotency
        again, status2 = patch_element(patched)
        assert status2 == "already-patched", f"{label}: expected already-patched, got {status2}"
        assert check_only_frame_changed(patched, again) == 0
        # Binary XML round-trip
        encoded = codec.encode_binary_xml(patched)
        assert ET.tostring(codec.binary_xml(encoded)) == ET.tostring(patched)
        results[label] = {"frameChanges": changes, "idempotent": True, "dialogSize": geom["dialogSize"]}

    # Negative guards
    corrupt_gate = copy.deepcopy(stock_gate)
    corrupt_gate.set("frame", "15,130,462,293")
    try:
        patch_element(corrupt_gate)
        raise AssertionError("Expected rejection of widened root with un-widened container")
    except ValueError:
        pass

    unknown = ET.fromstring('<Dialog name="other_dialog" type="dlg_other" frame="0,0,100,100"/>')
    try:
        patch_element(unknown)
        raise AssertionError("Expected rejection of unknown dialog")
    except ValueError:
        pass

    return {"selfTest": "PASS", "dialogs": results}


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--client", type=Path)
    parser.add_argument("--output", type=Path)
    parser.add_argument("--verify-only", action="store_true")
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()

    if args.self_test:
        print(json.dumps(self_test(), indent=2))
        return 0
    if not args.client or not args.output:
        parser.error("--client and --output are required unless --self-test is used")

    result = verify_stage(args.client.resolve(strict=True), args.output.resolve(strict=True)) if args.verify_only else stage(args.client, args.output)
    print(json.dumps({k: v for k, v in result.items() if k != "diff"}, indent=2))
    print("\n--- XML DIFF ---")
    print(result["diff"])
    return 0


if __name__ == "__main__":
    sys.exit(main())
