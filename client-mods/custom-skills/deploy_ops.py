"""Validated end-to-end build, XSD/JAXB check, backup, and original-only delivery."""
from __future__ import annotations

import datetime
import json
import os
import shutil
import subprocess
import tempfile
import zipfile
from pathlib import Path

from client_gen import stage_client, validate_client_vfx_refs
from pak_ops import (
    DEFAULT_CLIENT,
    ROOT,
    ensure_client_closed,
    install_staged_client,
    sha,
)
from server_gen import (
    DEFAULT_PACKAGES_DIR,
    STATIC_DATA,
    SkillPackage,
    load_packages,
    resolve_classes,
    validate_packages,
    write_server_outputs,
)

SERVER_AFFECTED_RELS = (
    "data/static_data/static_data.xml",
    "data/static_data/skills/custom_motion_times/custom_motion_times.xml",
    "data/static_data/skills/custom_skills/custom_skills.xml",
    "data/static_data/skill_tree/custom_skill_tree.xml",
    "data/static_data/items/custom_skill_items/custom_skill_items.xml",
    "libs/game-server-4.8-SNAPSHOT.jar",
)


def running_server_processes(server_deploy_dir: Path) -> list[dict]:
    """Return running GameServer Java processes via CIM (ignoring unrelated Java tools/Login/Chat)."""
    cmd = (
        "Get-CimInstance Win32_Process | "
        "Where-Object { $_.Name -in 'java.exe','javaw.exe' } | "
        "Select-Object ProcessId,Name,CommandLine | ConvertTo-Json -Compress"
    )
    proc = subprocess.run(["powershell", "-NoProfile", "-Command", cmd], capture_output=True, text=True, check=True)
    text = proc.stdout.strip()
    if not text:
        return []
    parsed = json.loads(text)
    rows = parsed if isinstance(parsed, list) else [parsed]
    deploy_norm = str(server_deploy_dir.resolve()).lower()
    matches: list[dict] = []
    for row in rows:
        cl = str(row.get("CommandLine") or "").lower()
        if "gameserver" in cl or "game-server" in cl or deploy_norm in cl:
            matches.append({"ProcessId": row.get("ProcessId"), "Name": row.get("Name")})
    return matches


def ensure_server_closed(server_deploy_dir: Path) -> None:
    """Abort server replacement if any GameServer process is running."""
    procs = running_server_processes(server_deploy_dir)
    if procs:
        summary = ", ".join(f"{p.get('Name')} (PID {p.get('ProcessId')})" for p in procs)
        raise RuntimeError(f"Refusing server modification while GameServer is running: {summary}")


def _unpack_built_game_server(output_root: Path) -> Path:
    zip_path = output_root / "game-server" / "game-server.zip"
    if not zip_path.is_file():
        raise FileNotFoundError(f"Expected builder assembly archive missing: {zip_path}")
    unpacked_parent = output_root / "unpacked"
    gs_dir = unpacked_parent / "game-server"
    if not gs_dir.is_dir():
        unpacked_parent.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(zip_path) as zf:
            zf.extractall(unpacked_parent)
    if not (gs_dir / "data" / "static_data" / "static_data.xml").is_file():
        raise FileNotFoundError(f"Unpacked assembly missing static_data.xml under {gs_dir}")
    return gs_dir


def verify_server_static_data(built_server_dir: Path, packages: list[SkillPackage]) -> str:
    """Run real XmlMerger + static_data.xsd validation + JAXB StaticData load on built outputs."""
    checks_payload = []
    for pkg in packages:
        d = pkg.data
        acq = d.get("acquisition", "autolearn")
        classes = resolve_classes(d)
        race = str(d.get("race", "ALL")).upper()
        for rank in d["ranks"]:
            checks_payload.append({
                "skill_id": int(rank["skill_id"]),
                "min_level": int(rank["min_level"]),
                "classes": classes,
                "race": race,
                "autolearn": acq in ("autolearn", "autolearn+skillbook"),
                "item_id": int(rank["item"]["item_id"]) if rank.get("item") else None,
                "motion": str((d.get("motion") or {}).get("name") or "").strip().lower(),
            })

    java_src = """import java.io.File;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.xml.transform.sax.SAXSource;
import org.xml.sax.InputSource;
import com.aionemu.gameserver.configs.main.CustomConfig;
import com.aionemu.gameserver.dataholders.StaticData;
import com.aionemu.gameserver.dataholders.loadingutils.XmlMerger;
import com.aionemu.gameserver.model.PlayerClass;
import com.aionemu.gameserver.model.Race;
import com.aionemu.gameserver.services.SkillLearnService;
import com.aionemu.gameserver.skillengine.model.SkillLearnTemplate;
import com.aionemu.gameserver.utils.ThreadPoolManager;
import com.aionemu.gameserver.utils.xml.JAXBUtil;
import com.aionemu.gameserver.utils.xml.XmlUtil;

public class VerifyCustomSkillsXml {
    public static void main(String[] args) {
        try {
            run(args);
            System.exit(0);
        } catch (Throwable t) {
            t.printStackTrace(System.err);
            System.exit(1);
        }
    }

    private static void run(String[] args) throws Exception {
        File mainXml = new File(args[0]);
        File xsd = new File(args[1]);
        File outXml = new File(args[2]);
        Path specFile = Path.of(args[3]);
        ThreadPoolManager.getInstance();
        CustomConfig.ENABLE_AION2_SKILLS = true;
        long t0 = System.currentTimeMillis();
        XmlMerger.MergeResult res = new XmlMerger(mainXml, outXml).merge();
        if (!res.waitUntilFileIsWritten()) {
            throw new IllegalStateException("waitUntilFileIsWritten returned false");
        }
        try (Reader r = res.newReader()) {
            XmlUtil.getSchema(xsd.getPath()).newValidator().validate(new SAXSource(new InputSource(r)));
        }
        StaticData sd;
        try (Reader r = res.newReader()) {
            sd = JAXBUtil.deserialize(r, StaticData.class);
        }
        long len = Files.size(outXml.toPath());
        for (String line : Files.readAllLines(specFile, StandardCharsets.UTF_8)) {
            if (line.isBlank()) continue;
            String[] f = line.split("\\\\|", -1);
            int sid = Integer.parseInt(f[0]);
            int minLvl = Integer.parseInt(f[1]);
            String[] clsNames = f[2].split(",");
            String raceStr = f[3];
            boolean auto = Boolean.parseBoolean(f[4]);
            int itemId = f[5].isEmpty() ? 0 : Integer.parseInt(f[5]);
            String motionName = f.length > 6 ? f[6] : "";
            if (sd.skillData.getSkillTemplate(sid) == null) {
                throw new AssertionError("Missing skill template " + sid);
            }
            if (!motionName.isEmpty() && sd.motionData.getMotionTime(motionName) == null) {
                throw new AssertionError("Missing motion_time " + motionName + " for skill " + sid);
            }
            if (!SkillLearnService.isCustomSkillId(sid)) {
                throw new AssertionError("SkillLearnService.isCustomSkillId false for " + sid);
            }
            Race checkRace = "ASMODIANS".equals(raceStr) ? Race.ASMODIANS : Race.ELYOS;
            for (String cname : clsNames) {
                PlayerClass pc = PlayerClass.valueOf(cname);
                boolean inTree = false;
                for (SkillLearnTemplate t : sd.skillTreeData.getTemplatesFor(pc, minLvl, checkRace)) {
                    if (t.getSkillId() == sid && (!auto || t.isAutolearn())) {
                        inTree = true;
                    }
                }
                if (!inTree) {
                    throw new AssertionError("Missing skill_tree entry for " + sid + " class=" + pc + " lvl=" + minLvl);
                }
            }
            if (itemId > 0 && sd.itemData.getItemTemplate(itemId) == null) {
                throw new AssertionError("Missing item template " + itemId);
            }
        }
        System.out.println("VALIDATED static_data.xml (" + len + " bytes) + JAXB StaticData OK in "
            + (System.currentTimeMillis() - t0) + " ms: skills=" + sd.skillData.size()
            + ", items=" + sd.itemData.size() + ", tree=" + sd.skillTreeData.size()
            + ", motions=" + sd.motionData.size());
        ThreadPoolManager.getInstance().shutdown();
        System.exit(0);
    }
}
"""
    main_xml = built_server_dir / "data/static_data/static_data.xml"
    xsd_xml = built_server_dir / "data/static_data/static_data.xsd"
    libs_glob = str(built_server_dir / "libs" / "*")

    with tempfile.TemporaryDirectory(prefix="af-verify-static-") as td:
        tdp = Path(td)
        java_file = tdp / "VerifyCustomSkillsXml.java"
        java_file.write_text(java_src, encoding="utf-8")
        spec_lines = [
            f"{c['skill_id']}|{c['min_level']}|{','.join(c['classes'])}|{c['race']}|{'true' if c['autolearn'] else 'false'}|{c['item_id'] or ''}|{c['motion']}"
            for c in checks_payload
        ]
        spec_file = tdp / "checks.tsv"
        spec_file.write_text("\n".join(spec_lines) + "\n", encoding="utf-8")
        merged_xml = tdp / "merged_static_data.xml"

        subprocess.run(["javac", "-cp", libs_glob, str(java_file)], check=True, capture_output=True, text=True)
        run = subprocess.run(
            ["java", "-cp", f"{tdp};{libs_glob}", "VerifyCustomSkillsXml", str(main_xml), str(xsd_xml), str(merged_xml), str(spec_file)],
            cwd=str(built_server_dir),
            check=True,
            capture_output=True,
            text=True,
        )
        return run.stdout.strip()


def _install_server_outputs(
    built_server_dir: Path,
    server_deploy_dir: Path,
    backup_root: Path,
    tag: str,
    build_output_root: Path,
) -> Path | None:
    ensure_server_closed(server_deploy_dir)

    to_copy: list[tuple[str, Path, Path, bool, str | None]] = []
    for rel in SERVER_AFFECTED_RELS:
        src = built_server_dir / rel
        if not src.is_file():
            raise FileNotFoundError(f"Expected built server file missing: {src}")
        src_sha = sha(src.read_bytes())
        dst = server_deploy_dir / rel
        existed = dst.is_file()
        before_sha = sha(dst.read_bytes()) if existed else None
        if before_sha == src_sha:
            continue
        to_copy.append((rel, src, dst, existed, before_sha))

    if not to_copy:
        return None

    session_dir = backup_root / f"custom-skills-{tag}"
    if session_dir.exists():
        raise FileExistsError(f"Server backup dir already exists: {session_dir}")
    session_dir.mkdir(parents=True, exist_ok=False)

    receipt_files: list[dict] = []
    for rel, src, dst, existed, before_sha in to_copy:
        backup_path = session_dir / "backup" / rel
        if existed:
            backup_path.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(dst, backup_path)
            assert sha(backup_path.read_bytes()) == before_sha, f"Server backup hash mismatch: {rel}"

        dst.parent.mkdir(parents=True, exist_ok=True)
        tmp = dst.with_name(dst.name + ".customskills-new")
        shutil.copy2(src, tmp)
        os.replace(tmp, dst)

        after_sha = sha(dst.read_bytes())
        expected_sha = sha(src.read_bytes())
        assert after_sha == expected_sha, f"Post-copy server hash mismatch on {rel}"
        receipt_files.append({
            "path": rel,
            "existed": existed,
            "beforeSha256": before_sha,
            "afterSha256": after_sha,
            "backupPath": str(backup_path) if existed else None,
        })

    receipt = {
        "feature": f"custom-skills-{tag}",
        "installedAt": datetime.datetime.now().isoformat(),
        "buildOutputRoot": str(build_output_root.resolve()),
        "targetDeploy": str(server_deploy_dir.resolve()),
        "files": receipt_files,
    }
    receipt_path = session_dir / "receipt.json"
    receipt_path.write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
    return receipt_path


def verify_graphics_overhaul(client_dir: Path) -> str | None:
    """Run Mods/GraphicsOverhaul/Install-GraphicsOverhaul.ps1 -VerifyOnly when present."""
    gfx_dir = client_dir / "Mods" / "GraphicsOverhaul"
    script = gfx_dir / "Install-GraphicsOverhaul.ps1"
    queue_path = gfx_dir / "queued.json"
    if not script.is_file() or not queue_path.is_file():
        return None
    queue = json.loads(queue_path.read_text(encoding="utf-8-sig"))
    pkg_id = str(queue.get("packageId", "")).strip()
    if not pkg_id:
        return None
    pkg_path = gfx_dir / "packages" / pkg_id
    if not pkg_path.is_dir():
        return None
    proc = subprocess.run(
        [
            "pwsh", "-NoProfile", "-NonInteractive", "-File", str(script),
            "-ClientPath", str(client_dir),
            "-PackagePath", str(pkg_path),
            "-VerifyOnly",
        ],
        cwd=str(client_dir),
        stdin=subprocess.DEVNULL,
        capture_output=True,
        text=True,
        check=True,
    )
    return proc.stdout.strip()


def _log(msg: str) -> None:
    print(f"[deploy] {msg}", flush=True)


def deploy_all(
    *,
    packages_dir: Path = DEFAULT_PACKAGES_DIR,
    static_data: Path = STATIC_DATA,
    client_dir: Path = DEFAULT_CLIENT,
    server_deploy_dir: Path,
    workspace_root: Path,
    tag: str | None = None,
    build_only: bool = False,
    server_only: bool = False,
    client_only: bool = False,
    skip_server_build: bool = False,
    build_output_root: Path | None = None,
) -> dict:
    """Validate, build normal server/client outputs, verify offline, and deliver to original server & client."""
    if server_only and client_only:
        raise ValueError("Cannot specify both server_only and client_only")

    stamp = tag or datetime.datetime.now().strftime("%Y%m%d-%H%M%S")
    packages = load_packages(packages_dir)
    _log(f"[1/6] Validating {len(packages)} skill package(s): {[p.slug for p in packages]}")
    errs = validate_packages(packages, static_data)
    if not server_only:
        errs.extend(validate_client_vfx_refs(packages, client_dir))
    if errs:
        raise ValueError("Validation failed: " + "; ".join(errs))

    result: dict[str, object] = {
        "tag": stamp,
        "packages": [p.slug for p in packages],
        "buildOnly": build_only,
        "writtenXmls": [],
        "serverBuildRoot": None,
        "staticDataCheck": None,
        "clientStageDir": None,
        "clientStagedFiles": [],
        "serverReceipt": None,
        "clientReceipt": None,
        "graphicsVerify": None,
    }

    built_server_dir: Path | None = None
    out_root: Path | None = build_output_root

    if not client_only:
        written = write_server_outputs(packages, static_data)
        result["writtenXmls"] = [str(p) for p in written]

        if not skip_server_build:
            out_root = workspace_root / "staging" / "target" / f"custom-skills-{stamp}"
            _log(f"[2/6] Building game-server via tools/build-components.ps1 -> {out_root}")
            builder = ROOT / "tools" / "build-components.ps1"
            env = dict(os.environ)
            env["AION_DEV_ROOT"] = str(workspace_root.resolve())
            proc = subprocess.run(
                [
                    "pwsh", "-NoProfile", "-File", str(builder),
                    "-Modules", "game-server",
                    "-OutputRoot", str(out_root),
                ],
                cwd=str(ROOT),
                env=env,
                capture_output=True,
                text=True,
                check=True,
            )
            if "BUILD SUCCESS" not in proc.stdout and "OK: normal Maven component output:" not in proc.stdout:
                raise RuntimeError(f"Unexpected build-components output:\n{proc.stdout}\n{proc.stderr}")
        elif out_root is None:
            raise ValueError("--skip-server-build requires --build-output when deploying server outputs")

        assert out_root is not None
        result["serverBuildRoot"] = str(out_root)
        _log("[3/6] Unpacking assembly and running XmlMerger + static_data.xsd + JAXB StaticData verification...")
        built_server_dir = _unpack_built_game_server(out_root)
        result["staticDataCheck"] = verify_server_static_data(built_server_dir, packages)
        _log(f"      {result['staticDataCheck']}")

    client_stage_dir: Path | None = None
    client_manifest: dict | None = None
    if not server_only:
        client_stage_dir = workspace_root / "staging" / "client" / f"custom-skills-{stamp}"
        if client_stage_dir.exists():
            raise FileExistsError(f"Client stage dir already exists: {client_stage_dir}")
        _log(f"[4/6] Staging client PAKs and compiling custom VFX -> {client_stage_dir}")
        client_manifest = stage_client(packages, client_stage_dir, client_dir)
        result["clientStageDir"] = str(client_stage_dir)
        result["clientStagedFiles"] = [f["path"] for f in client_manifest.get("files", [])]

    if build_only:
        return result

    # Pre-flight closed-process checks before modifying any live server or client files.
    if not client_only:
        ensure_server_closed(server_deploy_dir)
    if not server_only and client_manifest is not None and client_manifest.get("files"):
        ensure_client_closed()

    if not client_only and built_server_dir is not None and out_root is not None:
        _log(f"[5/6] Installing affected server files to {server_deploy_dir}")
        srv_receipt = _install_server_outputs(
            built_server_dir=built_server_dir,
            server_deploy_dir=server_deploy_dir,
            backup_root=workspace_root / "archives" / "server" / "backups",
            tag=stamp,
            build_output_root=out_root,
        )
        result["serverReceipt"] = str(srv_receipt) if srv_receipt else "no_changes"

    if not server_only and client_stage_dir is not None and client_manifest is not None:
        if client_manifest.get("files"):
            _log(f"[5/6] Installing staged client PAKs ({result['clientStagedFiles']}) to {client_dir}")
            ensure_client_closed()
            cli_receipt = install_staged_client(
                client_stage_dir,
                workspace_root / "archives" / "client",
                client_dir,
            )
            result["clientReceipt"] = str(cli_receipt)
        else:
            result["clientReceipt"] = "no_changes"
        _log("[6/6] Running non-interactive Mods/GraphicsOverhaul verification...")
        result["graphicsVerify"] = verify_graphics_overhaul(client_dir)

    return result
