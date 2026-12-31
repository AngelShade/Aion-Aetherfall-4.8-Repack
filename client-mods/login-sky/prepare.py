"""Prepare Moonie's exact PR #10 look from the verified 0.98.28 Classic v8 stage.

The contributed script is invoked unchanged on an isolated copy. No current client
or release files are written; install only Client paths in the output receipt.
"""
import argparse
import hashlib
import json
import runpy
from pathlib import Path
import shutil
import subprocess
import sys

BASE = {
    "Levels/login_classic/Level.pak": "d01ffa79f1e11713362612c1a20b6d6fd74333a2f61e64cd1e6db7a588da0411",
    "Data/skybox/xml/login_classic.xml": "c4e994c04470729dabff9af5e7eaf104b657e86ace3dbfb9289eeb7ffd666bc2",
}
PICTURES = tuple("Data/skybox/login_classic/" + name for name in (
    "lf1daylight_12.dds", "lf1daylight_34.dds", "lf1daylight_5.dds", "login_clouds.dds"))
HERE = Path(__file__).resolve().parent


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def enable_level_clouds(path, script):
    """Keep the donor mission intact. 4.8 also checks the level's render flag."""
    pak = runpy.run_path(str(script))
    branding = runpy.run_path(str(HERE.parent / "login-branding/prepare_classic_login.py"))
    data = path.read_bytes()
    layout = pak["pak_layout"](data)
    record = pak["find_member"](layout, "leveldata.xml")
    original = pak["member_variant"](data, record)[1]
    text, count = branding["enable_sky_clouds"](original.decode("utf-8"))
    if count != 1:
        raise ValueError("Unexpected Classic v8 level render settings")
    changes = {record["name"]: text.encode("utf-8")}
    built = pak["rebuild_pak"](data, layout, changes, {}, set())
    for old, new in zip(layout["records"], pak["pak_layout"](built)["records"], strict=True):
        expected = changes.get(old["name"], pak["member_variant"](data, old)[1])
        if old["name"] != new["name"] or pak["member_variant"](built, new)[1] != expected:
            raise ValueError("Unexpected Classic level change: " + old["name"])
    path.write_bytes(built)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--baseline", type=Path, required=True, help="exact external Classic Login v8 stage from 0.98.28")
    p.add_argument("--classic", type=Path, required=True, help="local 1.x Data/skybox folder or client")
    p.add_argument("--output", type=Path, required=True, help="fresh external output")
    args = p.parse_args()
    base, classic, out = (x.resolve() for x in (args.baseline, args.classic, args.output))
    if out == base or base in out.parents or HERE.parents[1] == out or HERE.parents[1] in out.parents:
        raise SystemExit("Use a separate external output; never write into the baseline or repository")
    if out.exists() and any(out.iterdir()):
        raise SystemExit("Output must be fresh and empty")
    for rel, expected in BASE.items():
        if digest(base / rel) != expected:
            raise SystemExit(f"Not the exact 0.98.28 baseline: {rel}")
    if not classic.exists():
        raise SystemExit("Local classic sky source is unavailable")
    for rel in BASE:
        target = out / "Client" / rel
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(base / rel, target)
    script = HERE / "aion-login-sky.py"
    subprocess.run([sys.executable, str(script), "apply", "--repack", str(out), "--classic", str(classic)], check=True)
    source = out / "Client/Mods/LoginSky/state.json"
    validated = json.loads(source.read_text(encoding="utf-8"))
    if not validated.get("classic") or validated.get("flare"):
        raise SystemExit("Unexpected contributed appearance options")
    records = {}
    for rel in (*BASE, *PICTURES):
        path = out / "Client" / rel
        records[rel] = {"sha256": digest(path), "size": path.stat().st_size}
        if rel in BASE:
            if validated["files"]["Client/" + rel]["before"] != BASE[rel] or validated["files"]["Client/" + rel]["after"] != records[rel]["sha256"]:
                raise SystemExit(f"Contributor's output receipt disagrees: {rel}")
        elif validated["added"][Path(rel).name] != records[rel]["sha256"]:
            raise SystemExit(f"Contributor's picture receipt disagrees: {rel}")
    level = "Levels/login_classic/Level.pak"
    donor_level = records[level]["sha256"]
    path = out / "Client" / level
    enable_level_clouds(path, script)
    records[level] = {"sha256": digest(path), "size": path.stat().st_size}
    receipt = {"feature": "Classic login original purple sky, Moonie PR #10", "baseline": BASE,
               "donorLevelSha256": donor_level, "levelRenderSkyCloud": True,
               "donorScriptSha256": digest(script), "classic": True, "flare": False,
               "files": records, "installOnly": list(records)}
    (out / "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(receipt, indent=2))


if __name__ == "__main__":
    main()
