"""Stage verified female armor clipping fixes outside the source tree and client folder.

Never modifies the live client. Reads stock PAK archives, repairs all 12 LOD0/LOD1/LOD2
meshes for Courageous Greaves (PL_V001_Leg) and [Event] Dynasty Heavy Armor
(CL_Cash_L2HeavyArmor01_body), repacks each archive preserving every untouched entry
byte-identically, verifies every output member, and writes manifest.json.
"""
from __future__ import annotations

import argparse
from collections import defaultdict
import copy
from datetime import datetime, timezone
import hashlib
import io
import json
from pathlib import Path
import sys
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import cgf_repair as cr


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--client", type=Path, required=True, help="Path to Aion client root")
    parser.add_argument("--output", type=Path, required=True, help="New external package folder")
    parser.add_argument("--originals", type=Path, help="Optional backup root if rebuilding over an installed package")
    args = parser.parse_args()

    client = args.client.resolve()
    out = args.output.resolve()
    originals = args.originals.resolve() if args.originals else None
    repo_root = Path(__file__).resolve().parents[2]
    if out == client or client in out.parents or out == repo_root or repo_root in out.parents:
        raise ValueError("Output folder must be outside both the client and repository")
    if out.exists():
        raise ValueError(f"Use a fresh output folder (already exists): {out}")

    def source_of(rel: str) -> Path:
        if originals and (originals / rel).is_file():
            return originals / rel
        return client / rel

    print("Loading LF & DF pose suites (walk, run, combat polearm/2H run, back-run, slider stress)...", flush=True)
    _, lf_poses = cr.build_pose_suite(client, "lf")
    _, df_poses = cr.build_pose_suite(client, "df")
    print(f"Loaded {len(lf_poses)} LF poses and {len(df_poses)} DF poses.", flush=True)

    changed_by_pak: dict[str, dict[str, bytes]] = defaultdict(dict)
    metrics_list: list[dict] = []

    for kind, race, pak_rel, member in cr.JOBS:
        src_pak = source_of(pak_rel)
        with cr.read_pak(src_pak) as z:
            actual = next((n for n in z.namelist() if n.lower() == member.lower()), None)
            if actual is None:
                raise FileNotFoundError(f"Missing {member} in {src_pak}")
            raw = z.read(actual)
        poses = lf_poses if race == "lf" else df_poses
        if kind == "courageous":
            repaired, metrics = cr.repair_courageous_leg(raw, poses, actual)
        else:
            repaired, metrics = cr.repair_dynasty_body(raw, poses, actual, race)
        metrics["archive"] = pak_rel
        metrics["original_sha256"] = sha256_bytes(raw)
        metrics["repaired_sha256"] = sha256_bytes(repaired)
        metrics["original_bytes"] = len(raw)
        metrics["repaired_bytes"] = len(repaired)
        changed_by_pak[pak_rel][actual] = repaired
        metrics_list.append(metrics)
        b = metrics["before"]
        a = metrics["after"]
        print(
            f"  [{actual:34s}] rest {b['rest_cm']:+.2f}->{a['rest_cm']:+.2f}cm | "
            f"walk {b['walk_cm']:+.2f}->{a['walk_cm']:+.2f}cm | "
            f"max {b['max_cm']:+.2f}->{a['max_cm']:+.2f}cm",
            flush=True,
        )

    out.mkdir(parents=True)
    manifest = {
        "schema": 1,
        "name": "ArmorClippingFixes",
        "createdAt": datetime.now(timezone.utc).isoformat(),
        "clientRoot": str(client),
        "archives": [],
        "meshes": metrics_list,
    }

    for pak_rel, replacements in sorted(changed_by_pak.items()):
        src_pak = source_of(pak_rel)
        orig_pak_bytes = src_pak.read_bytes()
        with cr.read_pak(src_pak) as z:
            infos = z.infolist()
            if len({i.filename for i in infos}) != len(infos):
                raise ValueError(f"Duplicate entries in {pak_rel}")
            buf = io.BytesIO()
            with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as dst:
                for info in infos:
                    dst.writestr(copy.copy(info), replacements.get(info.filename, z.read(info)))
        encoded = cr.encode_pak(buf.getvalue())
        staged = out / pak_rel
        staged.parent.mkdir(parents=True, exist_ok=True)
        staged.write_bytes(encoded)

        # Verify entry order, byte-identical preservation of all untouched entries, and round-trip CGF validity
        with cr.read_pak(staged) as built, cr.read_pak(src_pak) as base:
            if [i.filename for i in built.infolist()] != [i.filename for i in base.infolist()]:
                raise ValueError(f"Entry order changed in {pak_rel}")
            for info in base.infolist():
                got = built.read(info.filename)
                expected = replacements.get(info.filename, base.read(info))
                if got != expected:
                    raise ValueError(f"Entry mismatch in {pak_rel}::{info.filename}")
                if info.filename in replacements:
                    cr.verify_cgf_bytes(got)

        if src_pak.read_bytes() != orig_pak_bytes:
            raise ValueError(f"Source archive changed during build: {pak_rel}")

        manifest["archives"].append(
            {
                "path": pak_rel,
                "originalBytes": len(orig_pak_bytes),
                "stagedBytes": len(encoded),
                "originalSha256": sha256_bytes(orig_pak_bytes),
                "stagedSha256": sha256_bytes(encoded),
                "changedEntries": sorted(replacements),
                "totalEntries": len(infos),
            }
        )
        print(f"Packed & verified {pak_rel}: {len(replacements)}/{len(infos)} entries updated", flush=True)

    manifest["packageId"] = sha256_bytes(json.dumps(manifest["archives"], sort_keys=True).encode())[:16]
    (out / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    print(f"\nStaged packageId={manifest['packageId']} at {out}", flush=True)


if __name__ == "__main__":
    main()
