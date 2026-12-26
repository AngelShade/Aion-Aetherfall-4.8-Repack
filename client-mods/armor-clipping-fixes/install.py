"""Guarded installer, verifier, and rollback tool for armor-clipping-fixes.

Checks full CIM Win32_Process closure, verifies staged and live hashes before writing,
takes verified external backups, installs atomically with rollback on error, re-parses
all 12 installed .cgf meshes directly from the live client PAKs, and records
Mods/ArmorClippingFixes/installed.json.
"""
from __future__ import annotations

import argparse
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import cgf_repair as cr

ALLOWED_PREFIXES = (
    "objects/pc/lf/mesh/Mesh_Meshes_",
    "objects/pc/df/mesh/Mesh_Meshes_",
)


def sha256_file(path: Path) -> str:
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def assert_client_closed() -> None:
    cmd = [
        "pwsh",
        "-NoProfile",
        "-Command",
        "Get-CimInstance Win32_Process | Where-Object { $_.Name -match '^(aion\\.bin|aion\\.exe)$' } | Select-Object -ExpandProperty ProcessId",
    ]
    res = subprocess.run(cmd, capture_output=True, text=True, check=False)
    if res.returncode != 0:
        raise RuntimeError(f"Could not inspect running processes via CIM: {res.stderr.strip()}")
    pids = [ln.strip() for ln in res.stdout.splitlines() if ln.strip()]
    if pids:
        raise RuntimeError(f"Close Aion normally before changing mesh archives (running PIDs: {', '.join(pids)})")


def atomic_copy(src: Path, dst: Path) -> None:
    fd, tmp = tempfile.mkstemp(prefix=".armor-clip-", dir=dst.parent)
    os.close(fd)
    tmp_path = Path(tmp)
    try:
        shutil.copy2(src, tmp_path)
        os.replace(tmp_path, dst)
    except BaseException:
        tmp_path.unlink(missing_ok=True)
        raise


def verify_live_cgfs(client: Path, manifest: dict) -> int:
    verified = 0
    expected_by_member = {m["member"]: m["repaired_sha256"] for m in manifest["meshes"]}
    for arc in manifest["archives"]:
        live_pak = client / arc["path"]
        with cr.read_pak(live_pak) as z:
            for member in arc["changedEntries"]:
                raw = z.read(member)
                if hashlib.sha256(raw).hexdigest() != expected_by_member[member]:
                    raise ValueError(f"Installed member hash mismatch: {arc['path']}::{member}")
                cr.verify_cgf_bytes(raw)
                verified += 1
    return verified


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--client", type=Path, required=True)
    parser.add_argument("--package", type=Path)
    parser.add_argument("--backup-root", type=Path)
    parser.add_argument("--verify-only", action="store_true")
    parser.add_argument("--restore", action="store_true")
    args = parser.parse_args()

    client = args.client.resolve()
    state_path = client / "Mods" / "ArmorClippingFixes" / "installed.json"

    if args.restore:
        if not state_path.is_file():
            raise FileNotFoundError(f"No installed receipt at {state_path}")
        state = json.loads(state_path.read_text(encoding="utf-8-sig"))
        if state.get("restored"):
            print("ArmorClippingFixes already restored.")
            return
        assert_client_closed()
        backup_root = Path(state["backupRoot"]).resolve()
        for arc in state["archives"]:
            live = client / arc["path"]
            bak = backup_root / arc["path"]
            if sha256_file(live) != arc["stagedSha256"]:
                raise RuntimeError(f"Live archive changed since install: {arc['path']}. Aborting restore.")
            if sha256_file(bak) != arc["originalSha256"]:
                raise RuntimeError(f"Backup verification failed: {bak}. Aborting restore.")
        for arc in state["archives"]:
            atomic_copy(backup_root / arc["path"], client / arc["path"])
            if sha256_file(client / arc["path"]) != arc["originalSha256"]:
                raise RuntimeError(f"Restored hash mismatch: {arc['path']}")
        state["restored"] = True
        state["restoredAt"] = datetime.now(timezone.utc).isoformat()
        state_path.write_text(json.dumps(state, indent=2) + "\n", encoding="utf-8")
        print(f"Restored {len(state['archives'])} archives from {backup_root}.")
        return

    if not args.package:
        raise ValueError("Pass --package <staged package directory>")
    package = args.package.resolve()
    manifest = json.loads((package / "manifest.json").read_text(encoding="utf-8-sig"))
    if manifest.get("schema") != 1 or manifest.get("name") != "ArmorClippingFixes":
        raise ValueError("Unsupported manifest")
    if Path(manifest["clientRoot"]).resolve() != client:
        raise ValueError("Package belongs to a different client root")

    n_orig = 0
    n_inst = 0
    for arc in manifest["archives"]:
        rel = arc["path"]
        if not any(rel.startswith(p) for p in ALLOWED_PREFIXES) or not rel.endswith(".pak"):
            raise ValueError(f"Unexpected archive path: {rel}")
        staged = package / rel
        if sha256_file(staged) != arc["stagedSha256"]:
            raise ValueError(f"Staged archive checksum failed: {rel}")
        live_hash = sha256_file(client / rel)
        if live_hash == arc["originalSha256"]:
            n_orig += 1
        elif live_hash == arc["stagedSha256"]:
            n_inst += 1
        else:
            raise RuntimeError(f"Live archive hash differs from both original and staged: {rel}")

    if args.verify_only:
        if n_inst == len(manifest["archives"]):
            n_cgf = verify_live_cgfs(client, manifest)
            print(f"Verified {len(manifest['archives'])} archives installed and {n_cgf} live .cgf meshes valid.")
        else:
            print(f"Verified {len(manifest['archives'])} archives: {n_orig} original / {n_inst} installed.")
        return

    if n_inst == len(manifest["archives"]):
        n_cgf = verify_live_cgfs(client, manifest)
        print(f"Already installed ({len(manifest['archives'])} archives, {n_cgf} .cgf meshes verified).")
        return
    if n_orig != len(manifest["archives"]):
        raise RuntimeError("Mixed archive states detected; no files changed.")
    if not args.backup_root:
        raise ValueError("Pass --backup-root <new external backup folder>")

    backup_root = args.backup_root.resolve()
    repo_root = Path(__file__).resolve().parents[2]
    if backup_root == client or client in backup_root.parents or backup_root == repo_root or repo_root in backup_root.parents:
        raise ValueError("Backup folder must be outside both the client and repository")
    if backup_root.exists():
        raise ValueError(f"Use a fresh external backup folder (already exists): {backup_root}")

    assert_client_closed()
    for arc in manifest["archives"]:
        rel = arc["path"]
        bak = backup_root / rel
        bak.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(client / rel, bak)
        if sha256_file(bak) != arc["originalSha256"]:
            raise RuntimeError(f"Backup hash verification failed: {rel}")

    completed = []
    try:
        for arc in manifest["archives"]:
            rel = arc["path"]
            completed.append(arc)
            atomic_copy(package / rel, client / rel)
            if sha256_file(client / rel) != arc["stagedSha256"]:
                raise RuntimeError(f"Post-copy hash mismatch: {rel}")
    except BaseException:
        for arc in completed:
            atomic_copy(backup_root / arc["path"], client / arc["path"])
        raise

    n_cgf = verify_live_cgfs(client, manifest)
    state = {
        "schema": 1,
        "name": "ArmorClippingFixes",
        "packageId": manifest["packageId"],
        "appliedAt": datetime.now(timezone.utc).isoformat(),
        "packagePath": str(package),
        "backupRoot": str(backup_root),
        "restored": False,
        "archives": manifest["archives"],
        "meshes": manifest["meshes"],
    }
    state_path.parent.mkdir(parents=True, exist_ok=True)
    state_path.write_text(json.dumps(state, indent=2) + "\n", encoding="utf-8")
    (backup_root / "receipt.json").write_text(json.dumps(state, indent=2) + "\n", encoding="utf-8")
    print(
        f"Installed {len(manifest['archives'])} archives and verified {n_cgf} live .cgf meshes "
        f"(packageId={manifest['packageId']}, backup={backup_root})."
    )


if __name__ == "__main__":
    main()
