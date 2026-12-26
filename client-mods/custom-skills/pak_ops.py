"""Shared PAK archive patching, native icon index update, and safe install/rollback helpers."""
from __future__ import annotations

import binascii
import copy
import datetime
import hashlib
import io
import json
import os
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import zipfile
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
_CODEC_DIR = ROOT / "client-mods" / "expanded-warehouse"
_BUNDLE_DIR = ROOT / "client-mods" / "bundle-opening"
_BRIDGE_DIR = ROOT / "client-mods" / "native-icon-bridge"

for _d in (_CODEC_DIR, _BUNDLE_DIR, _BRIDGE_DIR):
    _s = str(_d)
    if _s not in sys.path:
        sys.path.insert(0, _s)

from codec import KEYS, binary_xml, encode_binary_xml, read_pak  # noqa: E402
from prepare_client import PROTECTED, encrypted_zip, index_for, parts, sha  # noqa: E402
from prepare_index import RECORD as ICON_RECORD, prepare as build_icon_bridge_index  # noqa: E402

DEFAULT_CLIENT = Path(
    os.environ.get("AION_CLIENT_DIR")
    or (Path.home() / "Downloads" / "Aion Client Development Server 4.8 NA")
)
DEFAULT_ZIP_TIME = (2026, 11, 21, 0, 0, 0)
GAME_PROCESSES = ("aion.bin", "aion.exe")
CLIENT_PROCESSES = (*GAME_PROCESSES, "Aetherfall Launcher.exe")


def read_pak_bytes(raw: bytes):
    """Open an in-memory PAK buffer with codec.read_pak."""
    fd, tmp = tempfile.mkstemp(suffix=".pak")
    try:
        Path(tmp).write_bytes(raw)
    except Exception:
        import os
        os.close(fd)
        Path(tmp).unlink(missing_ok=True)
        raise
    import os
    os.close(fd)
    # Note: caller uses context manager; return a helper wrapper that deletes temp file on exit
    class _TempPak:
        def __enter__(self):
            self._zf = read_pak(tmp)
            return self._zf.__enter__()

        def __exit__(self, exc_type, exc, tb):
            try:
                return self._zf.__exit__(exc_type, exc, tb)
            finally:
                Path(tmp).unlink(missing_ok=True)

    return _TempPak()


def get_pak_infos(pak_path: Path) -> dict[str, zipfile.ZipInfo]:
    """Return ZipInfo metadata keyed by exact archive member name."""
    with read_pak(pak_path) as zf:
        return {info.filename: info for info in zf.infolist()}


def patch_pak(
    raw: bytes,
    replacements: dict[str, bytes] | None = None,
    additions: dict[str, bytes] | None = None,
    infos: dict[str, zipfile.ZipInfo] | None = None,
    compress_type: int = zipfile.ZIP_DEFLATED,
) -> tuple[bytes, dict[int, int]]:
    """Patch an Aion PAK archive cleanly while preserving all untouched records byte-for-byte.

    Case-insensitive matching avoids duplicate entries when re-staging over a previously patched PAK.
    """
    replacements = dict(replacements or {})
    additions = dict(additions or {})
    original, central, end, version = parts(raw)
    assert version is not None, "Failed to detect PAK version"

    existing_ci = {name.lower(): name for name in original}
    normalized_replacements: dict[str, bytes] = {}
    true_additions: dict[str, bytes] = {}

    for name, data in replacements.items():
        actual = existing_ci.get(name.lower())
        if actual is None:
            raise KeyError(f"Replacement target missing in PAK: {name}")
        normalized_replacements[actual] = data

    for name, data in additions.items():
        actual = existing_ci.get(name.lower())
        if actual is not None:
            normalized_replacements[actual] = data
        else:
            true_additions[name] = data

    if not normalized_replacements and not true_additions:
        identity = {start: start for _, start, _ in original.values()}
        return raw, identity

    temp = io.BytesIO()
    with zipfile.ZipFile(temp, "w") as archive:
        for name, data in normalized_replacements.items():
            if infos and name in infos:
                info = copy.copy(infos[name])
            else:
                info = zipfile.ZipInfo(name, date_time=DEFAULT_ZIP_TIME)
                info.compress_type = compress_type
            archive.writestr(info, data)
        for name, data in true_additions.items():
            info = zipfile.ZipInfo(name, date_time=DEFAULT_ZIP_TIME)
            info.compress_type = compress_type
            archive.writestr(info, data)

    patched_local, patched_central, _, _ = parts(encrypted_zip(temp.getvalue(), version))

    result = bytearray()
    offsets: dict[str, int] = {}
    data_offsets: dict[int, int] = {}

    for name, (record, start, offset) in original.items():
        entry = patched_local.get(name, (record, start, offset))
        offsets[name] = len(result)
        data_offsets[start] = len(result) + entry[1] - entry[2]
        result += entry[0]

    for name in true_additions:
        entry = patched_local[name]
        offsets[name] = len(result)
        result += entry[0]

    central_start = len(result)
    for name, record in original.items():
        crec = bytearray(patched_central.get(name, central[name]))
        struct.pack_into("<I", crec, 42, offsets[name])
        result += crec

    for name in true_additions:
        crec = bytearray(patched_central[name])
        struct.pack_into("<I", crec, 42, offsets[name])
        result += crec

    central_size = len(result) - central_start
    total_entries = len(original) + len(true_additions)
    if total_entries > 0xFFFF:
        raise OverflowError(f"PAK entry count {total_entries} exceeds ZIP16 limit")

    end_buf = bytearray(end)
    struct.pack_into("<HHII", end_buf, 8, total_entries, total_entries, central_size, central_start)
    result += end_buf
    return bytes(result), data_offsets


def rebuild_items_icon_index(staged_items_pak_bytes: bytes, output_index_path: Path) -> dict:
    """Build a fresh AionIconBridge.index matching a staged Data/Items/Items.pak."""
    with tempfile.TemporaryDirectory(prefix="aion-icon-idx-") as tmp:
        fake_client = Path(tmp)
        items_path = fake_client / "Data/Items/Items.pak"
        items_path.parent.mkdir(parents=True, exist_ok=True)
        items_path.write_bytes(staged_items_pak_bytes)
        return build_icon_bridge_index(fake_client, output_index_path)


def update_items_icon_index(
    old_index_bytes: bytes,
    old_items_pak: bytes,
    new_items_pak: bytes,
    data_offsets: dict[int, int],
    new_item_icons: dict[int, str],
) -> bytes:
    """Incrementally shift existing AICON002 offsets and register custom item icons."""
    shifted, _ = index_for(old_index_bytes, old_items_pak, new_items_pak, data_offsets)
    magic, item_count, tex_count, pak_len, pak_sha = struct.unpack_from("<8sIIQ32s", shifted, 0)
    assert magic == b"AICON002"
    items_off = 56
    records_off = items_off + item_count * 8
    rec_sz = ICON_RECORD.size
    assert len(shifted) == records_off + tex_count * rec_sz

    item_map: dict[int, int] = {}
    for i in range(item_count):
        iid, tidx = struct.unpack_from("<II", shifted, items_off + i * 8)
        if iid not in new_item_icons:
            item_map[iid] = tidx

    records = [shifted[records_off + i * rec_sz : records_off + (i + 1) * rec_sz] for i in range(tex_count)]
    by_start = {struct.unpack_from("<I", rec, 0)[0]: idx for idx, rec in enumerate(records)}

    local, _, _, version = parts(new_items_pak)
    assert version is not None
    local_ci = {name.lower(): name for name in local}
    key_table = KEYS[version - 1]

    for item_id, dds_name in new_item_icons.items():
        actual_name = local_ci[dds_name.lower()]
        rec_bytes, start, hdr_off = local[actual_name]
        if start in by_start:
            item_map[item_id] = by_start[start]
            continue

        sig, _, flags, method, _, _, crc, compressed, size, _, _ = struct.unpack_from("<4sHHHHHIIIHH", rec_bytes, 0)
        if flags & 8 or method not in (0, 8) or sig != bytes.fromhex("afb4fcfb"):
            raise ValueError(f"Unsupported custom DDS archive entry: {actual_name}")
        key_offset = (compressed & 31) * 32 if version == 1 else compressed & 1023
        keybytes = key_table[key_offset : key_offset + min(32, compressed)]
        trial = bytearray(new_items_pak[start : start + compressed])
        for i, val in enumerate(keybytes):
            trial[i] ^= val
        plain = zlib.decompress(trial, -15) if method == 8 else trial
        if len(plain) != size or binascii.crc32(plain) != crc or plain[:4] != b"DDS ":
            raise ValueError(f"DDS verification failed for {actual_name}")
        side = 64 if Path(actual_name).stem.lower().endswith("_64") else 40
        h, w = struct.unpack_from("<II", plain, 12)
        if w < side or h < side:
            raise ValueError(f"DDS smaller than icon side {side}: {actual_name}")
        new_rec = ICON_RECORD.pack(start, compressed, size, crc, side, method, len(keybytes), keybytes.ljust(32, b"\0"))
        tidx = len(records)
        records.append(new_rec)
        by_start[start] = tidx
        item_map[item_id] = tidx

    header = struct.pack("<8sIIQ32s", b"AICON002", len(item_map), len(records), pak_len, pak_sha)
    pairs = b"".join(struct.pack("<II", iid, tidx) for iid, tidx in sorted(item_map.items()))
    return header + pairs + b"".join(records)


def _running_processes(names: tuple[str, ...]) -> list[dict]:
    """Return matching running processes via CIM."""
    quoted = ",".join(f"'{n}'" for n in names)
    cmd = (
        "Get-CimInstance Win32_Process | "
        f"Where-Object {{ $_.Name -in {quoted} }} | "
        "Select-Object ProcessId,Name | ConvertTo-Json -Compress"
    )
    proc = subprocess.run(["powershell", "-NoProfile", "-Command", cmd], capture_output=True, text=True, check=True)
    text = proc.stdout.strip()
    if not text:
        return []
    parsed = json.loads(text)
    return parsed if isinstance(parsed, list) else [parsed]


def running_client_processes() -> list[dict]:
    """Return running game or launcher processes via CIM."""
    return _running_processes(CLIENT_PROCESSES)


def running_game_processes() -> list[dict]:
    """Return running game client binaries (aion.bin/aion.exe) via CIM."""
    return _running_processes(GAME_PROCESSES)


def ensure_client_closed() -> None:
    """Abort if any target client or launcher process is currently running."""
    procs = running_client_processes()
    if procs:
        summary = ", ".join(f"{p.get('Name')} (PID {p.get('ProcessId')})" for p in procs)
        raise RuntimeError(f"Refusing client modification while game/launcher is running: {summary}")


def ensure_game_closed() -> None:
    """Abort if Aion game executable (aion.bin/aion.exe) is currently running."""
    procs = running_game_processes()
    if procs:
        summary = ", ".join(f"{p.get('Name')} (PID {p.get('ProcessId')})" for p in procs)
        raise RuntimeError(f"Refusing GraphicsOverhaul sync while game is running: {summary}")


def _atomic_copy(src: Path, dst: Path) -> None:
    """Copy src to dst atomically via a sibling temp file."""
    dst.parent.mkdir(parents=True, exist_ok=True)
    tmp = dst.with_name(dst.name + ".customskills-new")
    shutil.copy2(src, tmp)
    os.replace(tmp, dst)


def _atomic_write_bytes(data: bytes, dst: Path) -> None:
    """Write bytes to dst atomically via a sibling temp file."""
    dst.parent.mkdir(parents=True, exist_ok=True)
    tmp = dst.with_name(dst.name + ".customskills-new")
    tmp.write_bytes(data)
    os.replace(tmp, dst)


def _norm_rel(path: str) -> str:
    return path.replace("\\", "/").strip("/")


def _plan_graphics_overhaul_sync(
    target_client: Path, updates: list[dict]
) -> tuple[str | None, dict | None, list[dict]]:
    """Plan shared GraphicsOverhaul package updates matching TextureUpscale's verifier contract.

    Returns (manifest_rel_path, updated_manifest_dict, archive_plans).
    archive_plans items contain: pkg_rel, pkg_path, source_path, before, after.
    """
    gfx_dir = target_client / "Mods" / "GraphicsOverhaul"
    queue_path = gfx_dir / "queued.json"
    installed_path = gfx_dir / "installed.json"
    if not queue_path.is_file() or not installed_path.is_file():
        return None, None, []

    queue = json.loads(queue_path.read_text(encoding="utf-8-sig"))
    installed = json.loads(installed_path.read_text(encoding="utf-8-sig"))
    package_id = str(queue.get("packageId", ""))
    if not re.fullmatch(r"[a-f0-9]{16}", package_id):
        raise ValueError(f"Invalid GraphicsOverhaul packageId: {package_id!r}")
    if installed.get("packageId") != package_id or installed.get("restored"):
        raise RuntimeError(
            f"GraphicsOverhaul state mismatch (queued={package_id}, installed={installed.get('packageId')}, "
            f"restored={installed.get('restored')})."
        )

    manifest_rel = f"Mods/GraphicsOverhaul/packages/{package_id}/manifest.json"
    manifest_path = target_client / manifest_rel
    if not manifest_path.is_file():
        raise FileNotFoundError(f"Missing GraphicsOverhaul manifest: {manifest_path}")
    manifest = json.loads(manifest_path.read_text(encoding="utf-8-sig"))
    if manifest.get("schema") != 1:
        raise ValueError(f"Unsupported GraphicsOverhaul manifest schema: {manifest.get('schema')!r}")
    if Path(manifest["clientRoot"]).resolve() != target_client.resolve():
        raise ValueError(
            f"GraphicsOverhaul manifest clientRoot mismatch: {manifest['clientRoot']} != {target_client}"
        )

    by_rel_ci = {_norm_rel(f["path"]).lower(): f for f in manifest.get("files", [])}
    archive_plans: list[dict] = []

    for upd in updates:
        rel_ci = _norm_rel(upd["path"]).lower()
        entry = by_rel_ci.get(rel_ci)
        if entry is None:
            continue
        if upd.get("before") is None:
            raise ValueError(f"Cannot sync newly created file to GraphicsOverhaul without prior hash: {entry['path']}")

        pkg_rel = f"Mods/GraphicsOverhaul/packages/{package_id}/{_norm_rel(entry['path'])}"
        pkg_path = target_client / pkg_rel
        if not pkg_path.is_file():
            raise FileNotFoundError(f"Missing GraphicsOverhaul package archive: {pkg_path}")

        pkg_hash = sha(pkg_path.read_bytes()).lower()
        staged_expected = str(entry["staged"]).lower()
        before_expected = str(upd["before"]).lower()
        after_hash = str(upd["after"]).lower()

        if pkg_hash != staged_expected:
            raise ValueError(
                f"GraphicsOverhaul package checksum mismatch on {entry['path']}: "
                f"actual={pkg_hash}, manifest={staged_expected}"
            )
        if pkg_hash != before_expected:
            raise ValueError(
                f"Shared GraphicsOverhaul package baseline differs for {entry['path']}: "
                f"package={pkg_hash}, before={before_expected}"
            )

        existing_changed = list(entry.get("changedEntries") or [])
        added_changed = [c for c in (upd.get("changed_entries") or []) if c]
        merged_changed = sorted(set(existing_changed) | set(added_changed))

        entry["staged"] = after_hash
        entry["changedEntries"] = merged_changed

        archive_plans.append({
            "pkg_rel": pkg_rel,
            "pkg_path": pkg_path,
            "source_path": Path(upd["source_path"]),
            "before": pkg_hash,
            "after": after_hash,
        })

    if not archive_plans:
        return None, None, []
    return manifest_rel, manifest, archive_plans


def _validate_backup_root(backup_root: Path, target_client: Path) -> None:
    resolved_backup = backup_root.resolve()
    if resolved_backup.is_relative_to(target_client.resolve()) or resolved_backup.is_relative_to(ROOT.resolve()):
        raise ValueError("backup_root must live outside both the repo and client directories")


def install_staged_client(stage_dir: Path, backup_root: Path, client_dir: Path | None = None) -> Path:
    """Install a staged custom-skills payload after verifying hashes, processes, and external backups."""
    manifest_path = stage_dir / "manifest.json"
    if not manifest_path.is_file():
        raise FileNotFoundError(f"Missing manifest.json in stage: {stage_dir}")
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    target_client = (client_dir or Path(manifest["clientRoot"])).resolve()
    if str(target_client) != manifest["clientRoot"]:
        raise ValueError(f"Stage was built for {manifest['clientRoot']}, not {target_client}")
    _validate_backup_root(backup_root, target_client)

    ensure_client_closed()

    gfx_updates: list[dict] = []
    for entry in manifest["files"]:
        rel = entry["path"]
        live_path = target_client / rel
        staged_path = stage_dir / rel
        if not staged_path.is_file():
            raise FileNotFoundError(f"Missing staged file: {staged_path}")
        if sha(staged_path.read_bytes()) != entry["staged"]:
            raise ValueError(f"Staged file hash mismatch: {rel}")
        if live_path.is_file():
            if sha(live_path.read_bytes()) != entry["original"]:
                raise ValueError(f"Live client file changed since staging: {rel}")
        elif entry["original"] is not None:
            raise FileNotFoundError(f"Live client file disappeared since staging: {rel}")
        gfx_updates.append({
            "path": rel,
            "before": entry["original"],
            "after": entry["staged"],
            "source_path": staged_path,
            "changed_entries": entry.get("changedEntries") or [],
        })

    for prot in manifest.get("preserved", []):
        p = target_client / prot["path"]
        if not p.is_file() or sha(p.read_bytes()) != prot["sha256"]:
            raise ValueError(f"Preserved client file changed since staging: {prot['path']}")

    gfx_manifest_rel, updated_gfx_manifest, gfx_plans = _plan_graphics_overhaul_sync(target_client, gfx_updates)

    stamp = datetime.datetime.now().strftime("%Y%m%d-%H%M%S")
    session_dir = backup_root / f"custom-skills-{stamp}"
    session_dir.mkdir(parents=True, exist_ok=False)

    receipt_files = []
    staged_backups: list[tuple[Path, str]] = []

    # Back up GraphicsOverhaul targets first with hash verification before modifying any file.
    if gfx_plans and gfx_manifest_rel is not None and updated_gfx_manifest is not None:
        for gp in gfx_plans:
            bpath = session_dir / "backup" / gp["pkg_rel"]
            bpath.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(gp["pkg_path"], bpath)
            assert sha(bpath.read_bytes()) == gp["before"], f"Backup hash mismatch: {gp['pkg_rel']}"
            staged_backups.append((gp["pkg_path"], gp["before"]))

        gfx_manifest_path = target_client / gfx_manifest_rel
        gfx_manifest_orig_hash = sha(gfx_manifest_path.read_bytes())
        gfx_manifest_bpath = session_dir / "backup" / gfx_manifest_rel
        gfx_manifest_bpath.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(gfx_manifest_path, gfx_manifest_bpath)
        assert sha(gfx_manifest_bpath.read_bytes()) == gfx_manifest_orig_hash, (
            f"Backup hash mismatch: {gfx_manifest_rel}"
        )

    for entry in manifest["files"]:
        rel = entry["path"]
        live_path = target_client / rel
        staged_path = stage_dir / rel
        backup_path = session_dir / "backup" / rel
        existed = live_path.is_file()
        before_hash = sha(live_path.read_bytes()) if existed else None
        if existed:
            backup_path.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(live_path, backup_path)
            assert sha(backup_path.read_bytes()) == before_hash, f"Backup hash mismatch: {rel}"
        _atomic_copy(staged_path, live_path)
        after_hash = sha(live_path.read_bytes())
        assert after_hash == entry["staged"], f"Post-copy hash mismatch on {rel}"
        receipt_files.append({
            "path": rel,
            "existed": existed,
            "beforeSha256": before_hash,
            "afterSha256": after_hash,
            "backupPath": str(backup_path) if existed else None,
        })

    if gfx_plans and gfx_manifest_rel is not None and updated_gfx_manifest is not None:
        for gp in gfx_plans:
            _atomic_copy(gp["source_path"], gp["pkg_path"])
            after_pkg_hash = sha(gp["pkg_path"].read_bytes())
            assert after_pkg_hash == gp["after"], f"Post-copy hash mismatch on {gp['pkg_rel']}"
            receipt_files.append({
                "path": gp["pkg_rel"],
                "existed": True,
                "beforeSha256": gp["before"],
                "afterSha256": after_pkg_hash,
                "backupPath": str(session_dir / "backup" / gp["pkg_rel"]),
            })

        gfx_manifest_path = target_client / gfx_manifest_rel
        new_manifest_bytes = (json.dumps(updated_gfx_manifest, indent=2) + "\n").encode("utf-8")
        _atomic_write_bytes(new_manifest_bytes, gfx_manifest_path)
        after_manifest_hash = sha(gfx_manifest_path.read_bytes())
        receipt_files.append({
            "path": gfx_manifest_rel,
            "existed": True,
            "beforeSha256": gfx_manifest_orig_hash,
            "afterSha256": after_manifest_hash,
            "backupPath": str(gfx_manifest_bpath),
        })

    receipt = {
        "feature": manifest["feature"],
        "installedAt": datetime.datetime.now().isoformat(),
        "clientRoot": str(target_client),
        "stageDir": str(stage_dir.resolve()),
        "files": receipt_files,
        "ownedIds": manifest["ownedIds"],
    }
    receipt_path = session_dir / "receipt.json"
    receipt_path.write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
    return receipt_path


def _added_pak_members(backup_pak: Path | None, live_pak: Path) -> list[str]:
    if not live_pak.is_file():
        return []
    live_names = get_pak_infos(live_pak)
    if backup_pak is None or not backup_pak.is_file():
        return []
    orig_ci = {name.lower() for name in get_pak_infos(backup_pak)}
    return sorted(name for name in live_names if name.lower() not in orig_ci)


def sync_graphics_overhaul_from_receipt(receipt_path: Path, backup_root: Path) -> Path:
    """Sync Mods/GraphicsOverhaul package archives and manifest from an already-installed receipt."""
    if not receipt_path.is_file():
        raise FileNotFoundError(f"Receipt not found: {receipt_path}")
    receipt = json.loads(receipt_path.read_text(encoding="utf-8"))
    target_client = Path(receipt["clientRoot"]).resolve()
    _validate_backup_root(backup_root, target_client)

    ensure_game_closed()

    gfx_updates: list[dict] = []
    for entry in receipt["files"]:
        rel = entry["path"]
        live_path = target_client / rel
        if not live_path.is_file():
            raise FileNotFoundError(f"Expected installed client file missing: {live_path}")
        actual_live = sha(live_path.read_bytes())
        if actual_live != entry["afterSha256"]:
            raise ValueError(
                f"Live file hash differs from install receipt for {rel}: "
                f"actual={actual_live}, receipt={entry['afterSha256']}"
            )
        backup_pak = Path(entry["backupPath"]) if entry.get("backupPath") else None
        changed = _added_pak_members(backup_pak, live_path) if rel.lower().endswith(".pak") else []
        gfx_updates.append({
            "path": rel,
            "before": entry["beforeSha256"],
            "after": entry["afterSha256"],
            "source_path": live_path,
            "changed_entries": changed,
        })

    gfx_manifest_rel, updated_gfx_manifest, gfx_plans = _plan_graphics_overhaul_sync(target_client, gfx_updates)
    if not gfx_plans or gfx_manifest_rel is None or updated_gfx_manifest is None:
        raise RuntimeError("No matching active GraphicsOverhaul archives require syncing for this receipt.")

    stamp = datetime.datetime.now().strftime("%Y%m%d-%H%M%S")
    session_dir = backup_root / f"custom-skills-gfx-sync-{stamp}"
    session_dir.mkdir(parents=True, exist_ok=False)

    receipt_files = []
    backup_records: list[tuple[dict, Path]] = []
    for gp in gfx_plans:
        bpath = session_dir / "backup" / gp["pkg_rel"]
        bpath.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(gp["pkg_path"], bpath)
        if sha(bpath.read_bytes()) != gp["before"]:
            raise ValueError(f"Backup hash mismatch: {gp['pkg_rel']}")
        backup_records.append((gp, bpath))

    gfx_manifest_path = target_client / gfx_manifest_rel
    gfx_manifest_orig_hash = sha(gfx_manifest_path.read_bytes())
    gfx_manifest_bpath = session_dir / "backup" / gfx_manifest_rel
    gfx_manifest_bpath.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(gfx_manifest_path, gfx_manifest_bpath)
    if sha(gfx_manifest_bpath.read_bytes()) != gfx_manifest_orig_hash:
        raise ValueError(f"Backup hash mismatch: {gfx_manifest_rel}")

    completed: list[tuple[Path, Path]] = []
    try:
        for gp, bpath in backup_records:
            _atomic_copy(gp["source_path"], gp["pkg_path"])
            after_pkg_hash = sha(gp["pkg_path"].read_bytes())
            if after_pkg_hash != gp["after"]:
                raise ValueError(f"Post-copy hash mismatch on {gp['pkg_rel']}")
            completed.append((bpath, gp["pkg_path"]))
            receipt_files.append({
                "path": gp["pkg_rel"],
                "existed": True,
                "beforeSha256": gp["before"],
                "afterSha256": after_pkg_hash,
                "backupPath": str(bpath),
            })

        new_manifest_bytes = (json.dumps(updated_gfx_manifest, indent=2) + "\n").encode("utf-8")
        _atomic_write_bytes(new_manifest_bytes, gfx_manifest_path)
        after_manifest_hash = sha(gfx_manifest_path.read_bytes())
        completed.append((gfx_manifest_bpath, gfx_manifest_path))
        receipt_files.append({
            "path": gfx_manifest_rel,
            "existed": True,
            "beforeSha256": gfx_manifest_orig_hash,
            "afterSha256": after_manifest_hash,
            "backupPath": str(gfx_manifest_bpath),
        })
    except Exception:
        for src_bkp, dst_live in completed:
            _atomic_copy(src_bkp, dst_live)
        raise

    sync_receipt = {
        "feature": "custom-skills-gfx-sync-v1",
        "syncedAt": datetime.datetime.now().isoformat(),
        "clientRoot": str(target_client),
        "sourceReceipt": str(receipt_path.resolve()),
        "files": receipt_files,
        "ownedIds": receipt.get("ownedIds", {}),
    }
    out_receipt_path = session_dir / "receipt.json"
    out_receipt_path.write_text(json.dumps(sync_receipt, indent=2) + "\n", encoding="utf-8")
    return out_receipt_path


def rollback_from_receipt(receipt_path: Path) -> None:
    """Restore backed-up client files from a receipt.json written by install_staged_client."""
    receipt = json.loads(receipt_path.read_text(encoding="utf-8"))
    target_client = Path(receipt["clientRoot"])
    ensure_client_closed()

    for entry in receipt["files"]:
        live_path = target_client / entry["path"]
        if entry["existed"]:
            bpath = Path(entry["backupPath"])
            if not bpath.is_file():
                raise FileNotFoundError(f"Backup missing: {bpath}")
            if sha(bpath.read_bytes()) != entry["beforeSha256"]:
                raise ValueError(f"Backup hash mismatch: {bpath}")
        if live_path.is_file() and sha(live_path.read_bytes()) != entry["afterSha256"]:
            raise ValueError(f"Live file was modified externally since install: {entry['path']}")

    for entry in receipt["files"]:
        live_path = target_client / entry["path"]
        if entry["existed"]:
            shutil.copy2(Path(entry["backupPath"]), live_path)
            assert sha(live_path.read_bytes()) == entry["beforeSha256"]
        elif live_path.exists():
            live_path.unlink()
