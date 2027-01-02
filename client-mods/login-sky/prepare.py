"""Prepare Moonie's PR #10 sky variants from the verified 0.98.28 Classic v8 stage.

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
import xml.etree.ElementTree as ET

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
    """Keep the donor mission intact. 4.8 also checks the level render flag."""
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


def set_login_cloud_motion(path):
    """Keep the original cloud mask visible against the blue sky on 4.8 without glare."""
    data = path.read_bytes()
    params, = ET.fromstring(data).findall("./Skybox[@Name='Weather.Login']/Params")
    if params.get("cloud_texture") != r"data\skybox\login_classic\login_clouds.dds":
        raise ValueError("Unexpected Classic login cloud texture")
    # Keep the weather entries used by character creation byte-identical.
    start = data.index(b"<Params ", data.index(b'Name="Weather.Login"'))
    end = data.index(b"/>", start)
    block = data[start:end]
    for key, value in {
        "cloud_speed0": "2.5", "cloud_speed1": "1.5",
        "cloud_tex_uv0": "0.055,0.055", "cloud_tex_uv1": "0.09,0.09",
        "use_cloud3d": "0",
        "use_lensflare": "0",
    }.items():
        old = f'{key}="{params.attrib[key]}"'.encode()
        if block.count(old) != 1:
            raise ValueError(f"Unexpected Classic login cloud setting: {key}")
        block = block.replace(old, f'{key}="{value}"'.encode())
    path.write_bytes(data[:start] + block + data[end:])


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--baseline", type=Path, required=True, help="exact external Classic Login v8 stage from 0.98.28")
    variant = p.add_mutually_exclusive_group(required=True)
    variant.add_argument("--classic", type=Path, help="1.x skybox folder or client for the authentic purple/lavender sky and 1.x clouds")
    variant.add_argument("--cloud-only", type=Path, help="1.x client root for unmodified 1.x clouds over the stock blue sky")
    p.add_argument("--output", type=Path, required=True, help="fresh external output")
    args = p.parse_args()
    base, out = args.baseline.resolve(), args.output.resolve()
    source = (args.classic or args.cloud_only).resolve()
    if out == source or source in out.parents:
        raise SystemExit("Never stage inside the source client")
    if out == base or base in out.parents or HERE.parents[1] == out or HERE.parents[1] in out.parents:
        raise SystemExit("Use a separate external output; never write into the baseline or repository")
    if out.exists() and any(out.iterdir()):
        raise SystemExit("Output must be fresh and empty")
    for rel, expected in BASE.items():
        if digest(base / rel) != expected:
            raise SystemExit(f"Not the exact 0.98.28 baseline: {rel}")
    if not source.exists():
        raise SystemExit("Local classic sky source is unavailable")
    for rel in BASE:
        target = out / "Client" / rel
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(base / rel, target)
    script = HERE / "aion-login-sky.py"
    command = [sys.executable, str(script), "apply", "--repack", str(out)]
    if args.classic:
        command.extend(["--classic", str(source)])
    subprocess.run(command, check=True)
    state = out / "Client/Mods/LoginSky/state.json"
    validated = json.loads(state.read_text(encoding="utf-8"))
    pictures = PICTURES if args.classic else ("Data/skybox/login_classic/login_clouds.dds",)
    if (validated.get("classic") != bool(args.classic) or validated.get("flare")
            or set(validated["added"]) != {Path(rel).name for rel in pictures}):
        raise SystemExit("Unexpected contributed appearance options")
    records = {}
    for rel in (*BASE, *pictures):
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
    inputs = {}
    if args.cloud_only:
        # Use the unmodified visible clouds from the original 1.x client (no glare/sun override).
        pak = "Data/skybox/login/login/login.pak"
        codec = runpy.run_path(str(HERE.parent / "expanded-warehouse/codec.py"))
        with codec["read_pak"](source / pak) as archive:
            cloud = archive.read("login_clouds.dds")
        if not cloud.startswith(b"DDS ") or runpy.run_path(str(script))["see_through"](cloud):
            raise ValueError("A visible 1.x login_clouds.dds is required")
        inputs[pak] = digest(source / pak)
        source_cloud = hashlib.sha256(cloud).hexdigest()
        texture = out / "Client" / pictures[0]
        texture.write_bytes(cloud)
        records[pictures[0]] = {"sha256": digest(texture), "size": len(cloud)}
        sky = "Data/skybox/xml/login_classic.xml"
        path = out / "Client" / sky
        set_login_cloud_motion(path)
        records[sky] = {"sha256": digest(path), "size": path.stat().st_size}
    label = "purple 1.x sky" if args.classic else "blue sky with 1.x clouds"
    receipt = {"feature": f"Classic login {label}, Moonie PR #10", "baseline": BASE,
               "sourceArchives": inputs,
               "donorLevelSha256": donor_level, "levelRenderSkyCloud": True,
               "donorScriptSha256": digest(script), "classic": bool(args.classic), "flare": False,
               "files": records, "installOnly": list(records)}
    if args.cloud_only:
        receipt["sourceCloudSha256"] = source_cloud
    (out / "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(receipt, indent=2))


if __name__ == "__main__":
    main()
