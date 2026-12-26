"""CLI entrypoint for Aion 4.8 Custom Skills Forge."""
from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

from aion2_source import (  # noqa: E402
    UexSession,
    extract_aion2_icon,
    import_aion2_batch,
    import_aion2_skill,
    inspect_aion2_skill,
    list_class_skills,
    load_local_paths,
    parse_aion2_skill_ref,
)
from client_gen import stage_client, validate_client_vfx_refs  # noqa: E402
from deploy_ops import deploy_all  # noqa: E402
from pak_ops import (  # noqa: E402
    DEFAULT_CLIENT,
    install_staged_client,
    rollback_from_receipt,
    sync_graphics_overhaul_from_receipt,
)
from server_gen import (  # noqa: E402
    DEFAULT_PACKAGES_DIR,
    STATIC_DATA,
    list_motions,
    load_packages,
    validate_packages,
    write_server_outputs,
)
from vfx_compiler import inspect_fx_library  # noqa: E402


def _require_uex_paths(args: argparse.Namespace) -> tuple[str, str, str]:
    paths = load_local_paths(
        uex_exe=getattr(args, "uex_exe", None),
        uex_config=getattr(args, "uex_config", None),
        uex_profile=getattr(args, "uex_profile", None),
    )
    if not paths.get("uex_exe") or not paths.get("uex_config"):
        raise SystemExit(
            "ERROR: uex_exe/uex_config not configured. Set %LOCALAPPDATA%\\AionCustomSkills\\local-paths.json "
            "or pass --uex-exe / --uex-config."
        )
    return paths["uex_exe"], paths["uex_config"], paths["uex_profile"]


def _parse_bool(val: str) -> bool:
    v = val.strip().lower()
    if v in ("1", "true", "yes", "y"):
        return True
    if v in ("0", "false", "no", "n"):
        return False
    raise argparse.ArgumentTypeError(f"Expected boolean value, got {val!r}")


def cmd_validate(args: argparse.Namespace) -> int:
    pkgs = load_packages(args.packages_dir)
    errs = validate_packages(pkgs, args.static_data)
    if args.verify_client:
        errs.extend(validate_client_vfx_refs(pkgs, args.client))
    if errs:
        for e in errs:
            print("ERROR:", e, file=sys.stderr)
        return 1
    suffix = " (+ client VFX refs)" if args.verify_client else ""
    print(f"OK: {len(pkgs)} package(s) validated cleanly with zero base-data collisions{suffix}.")
    return 0


def cmd_inspect_fx(args: argparse.Namespace) -> int:
    meshes = args.client / "effects/effects_Meshes.pak"
    info = inspect_fx_library(meshes, args.fxc_name)
    print(json.dumps(info, indent=2))
    return 0


def cmd_list_motions(args: argparse.Namespace) -> int:
    names = list_motions(args.static_data, weapon=args.weapon)
    for n in names:
        print(n)
    print(f"Total: {len(names)}", file=sys.stderr)
    return 0


def cmd_build_server(args: argparse.Namespace) -> int:
    pkgs = load_packages(args.packages_dir)
    errs = validate_packages(pkgs, args.static_data)
    if errs:
        for e in errs:
            print("ERROR:", e, file=sys.stderr)
        return 1
    written = write_server_outputs(pkgs, args.output_static_data or args.static_data)
    for p in written:
        print("Wrote:", p)
    return 0


def cmd_stage_client(args: argparse.Namespace) -> int:
    pkgs = load_packages(args.packages_dir)
    errs = validate_packages(pkgs, args.static_data)
    errs.extend(validate_client_vfx_refs(pkgs, args.client))
    if errs:
        for e in errs:
            print("ERROR:", e, file=sys.stderr)
        return 1
    manifest = stage_client(pkgs, args.output, args.client)
    print(f"Staged {len(manifest['files'])} client file(s) to {args.output}:")
    for f in manifest["files"]:
        print(f"  {f['path']} -> {f['staged'][:12]}...")
    return 0


def cmd_install_client(args: argparse.Namespace) -> int:
    receipt = install_staged_client(args.stage, args.backup_root, args.client)
    print("Installed safely; receipt:", receipt)
    return 0


def cmd_rollback_client(args: argparse.Namespace) -> int:
    rollback_from_receipt(args.receipt)
    print("Rolled back cleanly from:", args.receipt)
    return 0


def cmd_sync_graphics_overhaul(args: argparse.Namespace) -> int:
    receipt = sync_graphics_overhaul_from_receipt(args.receipt, args.backup_root)
    print("Synced GraphicsOverhaul cleanly; receipt:", receipt)
    return 0


def cmd_aion2_list(args: argparse.Namespace) -> int:
    uex_exe, uex_cfg, profile = _require_uex_paths(args)
    with UexSession(uex_exe, uex_cfg, profile) as sess:
        rows = list_class_skills(sess, args.class_name)
    if args.json:
        print(json.dumps(rows, indent=2))
        return 0
    for r in rows:
        kind = "PASSIVE" if r["passive"] else f"id={r['aion2_id']}"
        flags = " ".join(
            tag for flag, tag in (
                ("has_act", "act"),
                ("has_casting", "cast"),
                ("has_projectile", "proj"),
                ("has_hit", "hit"),
            ) if r[flag]
        )
        print(f"{r['class']:13s} slot={r['slot']:03d} ({kind:11s}) [{flags:18s}] icon={Path(r['icon_asset']).name}")
    print(f"Total: {len(rows)}", file=sys.stderr)
    return 0


def cmd_aion2_inspect(args: argparse.Namespace) -> int:
    uex_exe, uex_cfg, profile = _require_uex_paths(args)
    cls, slot, passive = parse_aion2_skill_ref(
        skill_id=args.id,
        class_name=args.class_name,
        slot=args.slot,
        passive=args.passive,
    )
    with UexSession(uex_exe, uex_cfg, profile) as sess:
        info = inspect_aion2_skill(sess, cls, slot, passive=passive)
    print(json.dumps(info, indent=2))
    return 0


def cmd_aion2_extract_icon(args: argparse.Namespace) -> int:
    uex_exe, uex_cfg, profile = _require_uex_paths(args)
    cls, slot, passive = parse_aion2_skill_ref(
        skill_id=args.id,
        class_name=args.class_name,
        slot=args.slot,
        passive=args.passive,
    )
    out_png = args.out if args.out else (args.packages_dir / args.into / "icon.png")
    with UexSession(uex_exe, uex_cfg, profile) as sess:
        written = extract_aion2_icon(sess, cls, slot, out_png, passive=passive)
    print("Extracted Aion 2 icon:", written)
    return 0


def _print_import_summary(out_json: Path) -> None:
    d = json.loads(out_json.read_text(encoding="utf-8"))
    src = d.get("aion2_source") or {}
    aud = src.get("anim_audit") or {}
    vfx = d.get("vfx") or {}
    mot = d.get("motion") or {}
    flags = ",".join(aud.get("flags") or []) or "clean"
    cat_tag = "catalog" if src.get("catalog_matched") else "auto-inferred"
    print(
        f"Imported {d['name']!r} [{d['class']} {d['sub_type']}/{d['skill_type']}] ({cat_tag}) -> {out_json}\n"
        f"  donor_fxc={vfx.get('donor_fxc')} hitpoint={mot.get('hitpoint_time')}s ({aud.get('hitpoint_source')}) "
        f"len={mot.get('animation_length')}s flags=[{flags}]"
    )


def cmd_aion2_import(args: argparse.Namespace) -> int:
    uex_exe, uex_cfg, profile = _require_uex_paths(args)
    levels = [int(x.strip()) for x in args.levels.split(",") if x.strip()] if args.levels else None
    if args.preset or args.ids:
        id_list = [int(x.strip()) for x in args.ids.split(",") if x.strip()] if args.ids else []
        written = import_aion2_batch(
            uex_exe=uex_exe,
            uex_config=uex_cfg,
            uex_profile=profile,
            packages_dir=args.packages_dir,
            static_data_dir=args.static_data,
            extra_catalog=args.catalog,
            skill_ids=id_list,
            preset=args.preset,
            acquisition=args.acquisition,
            ranks_count=args.ranks,
            min_levels=levels,
            update_existing=args.update,
        )
        for p in written:
            _print_import_summary(p)
        return 0
    out_json = import_aion2_skill(
        uex_exe=uex_exe,
        uex_config=uex_cfg,
        uex_profile=profile,
        packages_dir=args.packages_dir,
        static_data_dir=args.static_data,
        extra_catalog=args.catalog,
        skill_id=args.id,
        class_name=args.class_name,
        slot=args.slot,
        passive=args.passive,
        spec_json=args.spec_json,
        name=args.name,
        slug=args.slug,
        description=args.desc,
        abnormal_description=args.abnormal_desc,
        sub_type=args.sub_type,
        skill_type=args.skill_type,
        element=args.element,
        acquisition=args.acquisition,
        ranks_count=args.ranks,
        min_levels=levels,
        cooldown=args.cooldown,
        cast_duration=args.cast_duration,
        target_range=args.range,
        aoe_radius=args.aoe_radius,
        aoe_maxcount=args.aoe_max,
        base_damage=args.damage,
        base_mp=args.mp,
        move_casting=args.move_casting,
        donor_fxc=args.donor_fxc,
        motion_name=args.motion,
        bleed_value=args.bleed,
        deboost_heal_pct=args.deboost_heal,
        update_existing=args.update,
    )
    _print_import_summary(out_json)
    return 0


def cmd_deploy(args: argparse.Namespace) -> int:
    paths = load_local_paths(
        workspace_root=args.workspace_root,
        server_deploy_dir=args.server_deploy,
        client_dir=args.client,
    )
    ws_str = paths.get("workspace_root")
    srv_str = paths.get("server_deploy_dir")
    cli_str = paths.get("client_dir") or str(DEFAULT_CLIENT)
    if not ws_str:
        raise SystemExit(
            "ERROR: workspace_root not configured. Set %LOCALAPPDATA%\\AionCustomSkills\\local-paths.json "
            "or pass --workspace-root."
        )
    if not args.client_only and not srv_str:
        raise SystemExit(
            "ERROR: server_deploy_dir not configured. Set %LOCALAPPDATA%\\AionCustomSkills\\local-paths.json "
            "or pass --server-deploy."
        )
    summary = deploy_all(
        packages_dir=args.packages_dir,
        static_data=args.static_data,
        client_dir=Path(cli_str),
        server_deploy_dir=Path(srv_str or "."),
        workspace_root=Path(ws_str),
        tag=args.tag,
        build_only=args.build_only,
        server_only=args.server_only,
        client_only=args.client_only,
        skip_server_build=args.skip_server_build,
        build_output_root=args.build_output,
    )
    print(json.dumps(summary, indent=2))
    return 0


def _add_uex_args(p: argparse.ArgumentParser) -> None:
    p.add_argument("--uex-exe", type=Path, help="Override path to uex.exe")
    p.add_argument("--uex-config", type=Path, help="Override path to uex profiles JSON")
    p.add_argument("--uex-profile", help="Override uex profile name (default: aion2)")


def _add_aion2_ref_args(p: argparse.ArgumentParser) -> None:
    p.add_argument("--id", type=int, help="8-digit Aion 2 skill ID (e.g. 14050000)")
    p.add_argument("--class", dest="class_name", help="Aion 2 class (e.g. RANGER, SORCERER)")
    p.add_argument("--slot", type=int, help="Aion 2 skill icon slot number (e.g. 5)")
    p.add_argument("--passive", action="store_true", help="Look up passive icon slot")


def build_parser() -> argparse.ArgumentParser:
    p = argparse.ArgumentParser(description=__doc__)
    sub = p.add_subparsers(dest="command", required=True)

    v = sub.add_parser("validate", help="Validate custom skill packages against base server data")
    v.add_argument("--packages-dir", type=Path, default=DEFAULT_PACKAGES_DIR)
    v.add_argument("--static-data", type=Path, default=STATIC_DATA)
    v.add_argument("--verify-client", action="store_true", help="Also verify donor FXCs and suffixes in effects_Meshes.pak")
    v.add_argument("--client", type=Path, default=DEFAULT_CLIENT)
    v.set_defaults(func=cmd_validate)

    fx = sub.add_parser("inspect-fx", help="Dump FXC -> PRT -> DDS/OGG dependency tree for a donor FXC")
    fx.add_argument("fxc_name", help="Donor FXC filename or stem (e.g. fc_ra_explosionarrow)")
    fx.add_argument("--client", type=Path, default=DEFAULT_CLIENT)
    fx.set_defaults(func=cmd_inspect_fx)

    lm = sub.add_parser("list-motions", help="List available motion names from motion_times.xml")
    lm.add_argument("--weapon", help="Optional weapon filter (e.g. bow, sword, dagger, staff)")
    lm.add_argument("--static-data", type=Path, default=STATIC_DATA)
    lm.set_defaults(func=cmd_list_motions)

    bs = sub.add_parser("build-server", help="Generate server custom_skills.xml, custom_skill_tree.xml, custom_skill_items.xml")
    bs.add_argument("--packages-dir", type=Path, default=DEFAULT_PACKAGES_DIR)
    bs.add_argument("--static-data", type=Path, default=STATIC_DATA)
    bs.add_argument("--output-static-data", type=Path, help="Optional alternate static_data root for dry-run tests")
    bs.set_defaults(func=cmd_build_server)

    sc = sub.add_parser("stage-client", help="Stage patched client PAKs into an external output directory")
    sc.add_argument("--output", type=Path, required=True)
    sc.add_argument("--client", type=Path, default=DEFAULT_CLIENT)
    sc.add_argument("--packages-dir", type=Path, default=DEFAULT_PACKAGES_DIR)
    sc.add_argument("--static-data", type=Path, default=STATIC_DATA)
    sc.set_defaults(func=cmd_stage_client)

    ic = sub.add_parser("install-client", help="Install a verified external stage with backup and closed-process check")
    ic.add_argument("--stage", type=Path, required=True)
    ic.add_argument("--backup-root", type=Path, required=True)
    ic.add_argument("--client", type=Path, default=DEFAULT_CLIENT)
    ic.set_defaults(func=cmd_install_client)

    rc = sub.add_parser("rollback-client", help="Restore client files from an install receipt.json")
    rc.add_argument("--receipt", type=Path, required=True)
    rc.set_defaults(func=cmd_rollback_client)

    sg = sub.add_parser(
        "sync-graphics-overhaul",
        help="Sync Mods/GraphicsOverhaul package archives and manifest from an existing install receipt",
    )
    sg.add_argument("--receipt", type=Path, required=True)
    sg.add_argument("--backup-root", type=Path, required=True)
    sg.set_defaults(func=cmd_sync_graphics_overhaul)

    a2l = sub.add_parser("aion2-list", help="List Aion 2 class skill slots & assets from local Aion 2 PAKs")
    a2l.add_argument("--class", dest="class_name", required=True, help="Class name (GLADIATOR, TEMPLAR, ASSASSIN, RANGER, SORCERER, SPIRIT_MASTER, CLERIC, CHANTER)")
    a2l.add_argument("--json", action="store_true", help="Output JSON")
    _add_uex_args(a2l)
    a2l.set_defaults(func=cmd_aion2_list)

    a2i = sub.add_parser("aion2-inspect", help="Inspect Aion 2 skill icon, Act, Projectile, and Hit assets")
    _add_aion2_ref_args(a2i)
    _add_uex_args(a2i)
    a2i.set_defaults(func=cmd_aion2_inspect)

    a2x = sub.add_parser("aion2-extract-icon", help="Extract official Aion 2 skill icon PNG via uex.exe")
    _add_aion2_ref_args(a2x)
    tgt = a2x.add_mutually_exclusive_group(required=True)
    tgt.add_argument("--out", type=Path, help="Explicit output PNG path")
    tgt.add_argument("--into", help="Package slug to write packages/<slug>/icon.png")
    a2x.add_argument("--packages-dir", type=Path, default=DEFAULT_PACKAGES_DIR)
    _add_uex_args(a2x)
    a2x.set_defaults(func=cmd_aion2_extract_icon)

    a2m = sub.add_parser("aion2-import", help="Import one or more Aion 2 skills (official icon + Act/VFX presets + free IDs) into custom skill packages")
    _add_aion2_ref_args(a2m)
    a2m.add_argument("--preset", help="Import a built-in Aion 2 preset batch (e.g. signature-8)")
    a2m.add_argument("--ids", help="Comma-separated list of Aion 2 skill IDs to import in batch")
    a2m.add_argument("--name", help="Skill display name")
    a2m.add_argument("--slug", help="Package directory slug")
    a2m.add_argument("--desc", help="Skill description template")
    a2m.add_argument("--abnormal-desc", help="Abnormal debuff description")
    a2m.add_argument("--sub-type", help="ATTACK, BUFF, DEBUFF, HEAL")
    a2m.add_argument("--skill-type", help="PHYSICAL or MAGICAL")
    a2m.add_argument("--spec-json", type=Path, help="Optional JSON file overriding skill stats/effects/ranks")
    a2m.add_argument("--catalog", type=Path, help="Optional extra Aion 2 catalog JSON overlay merged over aion2_catalog.json")
    a2m.add_argument("--ranks", type=int, default=6, help="Number of skill ranks (default: 6)")
    a2m.add_argument("--levels", help="Comma-separated min levels per rank (e.g. 10,20,30,40,50,60)")
    a2m.add_argument("--acquisition", default="autolearn+skillbook", choices=["autolearn", "skillbook", "stigma", "autolearn+skillbook"])
    a2m.add_argument("--element", help="NONE, FIRE, WATER, EARTH, WIND, LIGHT, DARK")
    a2m.add_argument("--damage", type=int, help="Rank 1 base damage")
    a2m.add_argument("--mp", type=int, help="Rank 1 MP cost")
    a2m.add_argument("--cooldown", type=int, help="Cooldown in tenths of a second (e.g. 50 = 5.0s)")
    a2m.add_argument("--cast-duration", type=int, help="Cast duration in ms (0 = instant)")
    a2m.add_argument("--range", type=int, help="Target range in meters")
    a2m.add_argument("--aoe-radius", type=int, help="AoE radius in meters (0 = single target)")
    a2m.add_argument("--aoe-max", type=int, default=4, help="AoE max target count (default: 4)")
    a2m.add_argument("--donor-fxc", help="Override donor FXC stem in effects_Meshes.pak")
    a2m.add_argument("--motion", help="Override Aion 4.8 motion_times.xml name")
    a2m.add_argument("--bleed", type=int, help="Optional Rank 1 bleed tick damage")
    a2m.add_argument("--deboost-heal", type=int, help="Optional incoming heal reduction %% (e.g. 60)")
    a2m.add_argument("--move-casting", type=_parse_bool, help="Override move_casting (true|false)")
    a2m.add_argument("--update", action="store_true", help="Overwrite existing package keeping its allocated IDs")
    a2m.add_argument("--packages-dir", type=Path, default=DEFAULT_PACKAGES_DIR)
    a2m.add_argument("--static-data", type=Path, default=STATIC_DATA)
    _add_uex_args(a2m)
    a2m.set_defaults(func=cmd_aion2_import)

    dp = sub.add_parser("deploy", help="Validate, build normal server/client outputs, verify XSD/JAXB, and install to original server + client")
    dp.add_argument("--tag", help="Fresh build/backup tag (default: timestamp)")
    dp.add_argument("--build-only", action="store_true", help="Build, stage, and verify offline without touching live server or client")
    dp.add_argument("--server-only", action="store_true", help="Only build/verify/install server outputs")
    dp.add_argument("--client-only", action="store_true", help="Only stage/verify/install client PAKs")
    dp.add_argument("--skip-server-build", action="store_true", help="Reuse an existing normal build via --build-output")
    dp.add_argument("--build-output", type=Path, help="Existing normal build OutputRoot when using --skip-server-build")
    dp.add_argument("--workspace-root", type=Path, help="Override external Aion Development Workspace path")
    dp.add_argument("--server-deploy", type=Path, help="Override original target-deploy/game-server path")
    dp.add_argument("--client", type=Path, help="Override original client directory")
    dp.add_argument("--packages-dir", type=Path, default=DEFAULT_PACKAGES_DIR)
    dp.add_argument("--static-data", type=Path, default=STATIC_DATA)
    dp.set_defaults(func=cmd_deploy)

    return p


def main() -> int:
    parser = build_parser()
    args = parser.parse_args()
    return args.func(args)


if __name__ == "__main__":
    raise SystemExit(main())
