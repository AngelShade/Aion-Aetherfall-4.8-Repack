"""Stage exact normal Maven outputs and install Dynamic Events Phase 2 server files with closure/hash guards."""
import argparse
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import zipfile

ROOT = Path(__file__).resolve().parents[2]
SERVER = ROOT / 'target-deploy/game-server'

AFFECTED_FILES = (
    'libs/game-server-4.8-SNAPSHOT.jar',
    'config/dynamic-events/dynamic-events.properties',
    'config/dynamic-events/README.md',
    'config/dynamic-events/chains/road-ambush.json',
    'config/dynamic-events/chains/supply-raid.json',
    'config/dynamic-events/chains/road-reclaim.json',
    'data/handlers/ai/EventChestAI.java',
    'data/static_data/items/item_templates.xml',
    'data/static_data/decomposable_items/decomposable_items.xml',
    'data/static_data/goodslists/goodslists.xml',
    'data/static_data/goodslists/goodslists_usa.xml',
    'data/static_data/goodslists/goodslists_europe.xml',
    'data/static_data/goodslists/goodslists_china.xml',
    'data/static_data/goodslists/goodslists_japan.xml',
    'data/static_data/goodslists/goodslists_russia.xml',
    'data/static_data/goodslists/goodslists_taiwan.xml',
    'data/static_data/npc_trade_list.xml',
    'data/static_data/npcs/npc_templates.xml',
    'data/static_data/spawns/Npcs/Custom/Warden_Quartermasters.xml',
)


def sha_bytes(data):
    return hashlib.sha256(data).hexdigest()


def digest(path):
    return sha_bytes(path.read_bytes()) if path.exists() else None


def save(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, indent=2) + '\n', encoding='utf-8')


def prepare(build, output, extra_files=()):
    assert not output.exists() and not output.is_relative_to(ROOT), 'Use a fresh external output folder'
    subprocess.run(['python', str(ROOT / 'tools/build-manifest.py'), 'verify', '--build', str(build)], check=True)
    normal = json.loads((build / 'build-manifest.json').read_text(encoding='utf-8'))
    output.mkdir(parents=True)
    manifest = dict(
        feature='dynamic-events-loot',
        component='server',
        build=str(build),
        originalOnly=True,
        installed=False,
        gameplayVerified=False,
        files=[],
        preserved={},
    )
    selected = list(AFFECTED_FILES) + [f for f in extra_files if f not in AFFECTED_FILES]
    with zipfile.ZipFile(build / 'game-server/game-server.zip') as assembly:
        for rel in selected:
            data = assembly.read('game-server/' + rel)
            if not rel.endswith('.jar'):
                assert sha_bytes(data) == normal['inputs']['game-server/' + rel], 'Assembly/input mismatch: ' + rel
                assert sha_bytes(data) == digest(ROOT / 'game-server' / rel), 'Source changed after build: ' + rel
            else:
                assert sha_bytes(data) == digest(build / 'game-server/game-server-4.8-SNAPSHOT.jar'), 'JAR mismatch'
            live = SERVER / rel
            if digest(live) == sha_bytes(data):
                manifest['preserved'][rel] = sha_bytes(data)
                continue
            staged = output / rel
            staged.parent.mkdir(parents=True, exist_ok=True)
            staged.write_bytes(data)
            manifest['files'].append(dict(
                path=rel,
                destination=str(live),
                before=digest(live),
                after=sha_bytes(data),
            ))
        for name in assembly.namelist():
            if not name.startswith('game-server/libs/') or not name.endswith('.jar') or name.endswith('/game-server-4.8-SNAPSHOT.jar'):
                continue
            rel = name.removeprefix('game-server/')
            current = SERVER / rel
            if name.endswith('/commons-4.8-SNAPSHOT.jar'):
                import io
                with zipfile.ZipFile(current) as old, zipfile.ZipFile(io.BytesIO(assembly.read(name))) as new:
                    payload = lambda z: {n: z.read(n) for n in z.namelist() if not n.startswith('META-INF/')}
                    assert payload(old) == payload(new), 'Commons payload changed; reconcile dependency'
            else:
                assert digest(current) == sha_bytes(assembly.read(name)), 'Dependency changed: ' + rel
            manifest['preserved'][rel] = digest(current)
    save(output / 'manifest.json', manifest)
    print(f"Prepared server delivery for dynamic-events-loot: {len(manifest['files'])} affected files staged. Live server untouched.")


def server_closed():
    query = "Get-CimInstance Win32_Process -ErrorAction Stop | Where-Object { $_.Name -match '^javaw?\\.exe$' } | Select-Object Name,ProcessId,CommandLine | ConvertTo-Json -Compress"
    result = subprocess.run(['powershell.exe', '-NoProfile', '-Command', query], capture_output=True, text=True, check=True)
    procs = json.loads(result.stdout) if result.stdout.strip() else []
    if isinstance(procs, dict):
        procs = [procs]
    for p in procs:
        cmd = p.get('CommandLine') or ''
        if not cmd or 'com.aionemu.gameserver.GameServer' in cmd:
            raise RuntimeError('GameServer is running or its closure cannot be verified: ' + str(p))
    return procs


def install(stage, backup):
    assert not backup.exists() and not backup.is_relative_to(ROOT), 'Use a fresh external backup folder'
    m = json.loads((stage / 'manifest.json').read_text(encoding='utf-8'))
    assert m['feature'] == 'dynamic-events-loot' and m['component'] == 'server' and not m['installed']
    subprocess.run(['python', str(ROOT / 'tools/build-manifest.py'), 'verify', '--build', m['build']], check=True)
    for e in m['files']:
        assert digest(Path(e['destination'])) == e['before'], 'Live file changed since staging: ' + e['destination']
        assert digest(stage / e['path']) == e['after'], 'Staged file changed: ' + e['path']
    for rel, expected in m['preserved'].items():
        assert digest(SERVER / rel) == expected, 'Preserved server file changed: ' + rel
    m['processSnapshot'] = server_closed()
    backup.mkdir(parents=True)
    for e in m['files']:
        dest = Path(e['destination'])
        if e['before'] is not None:
            b = backup / e['path']
            b.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(dest, b)
            assert digest(b) == e['before']
    save(backup / 'rollback-manifest.json', m)
    copied = []
    try:
        for e in m['files']:
            dest = Path(e['destination'])
            assert digest(dest) == e['before'], 'Destination changed during backup: ' + str(dest)
            dest.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(stage / e['path'], dest)
            assert digest(dest) == e['after']
            copied.append(e)
    except Exception as error:
        for e in reversed(copied):
            dest = Path(e['destination'])
            if e['before'] is None:
                if dest.exists():
                    dest.unlink()
            else:
                shutil.copy2(backup / e['path'], dest)
        raise RuntimeError('Server install failed and rolled back: ' + str(error)) from error
    m.update(installed=True, installedAt=datetime.now(timezone.utc).isoformat(), backup=str(backup), componentsStarted=False)
    save(backup / 'receipt.json', m)
    save(stage / 'manifest.json', m)
    inv_path = ROOT / 'docs/INSTALLED_MODS.json'
    inv = json.loads(inv_path.read_text(encoding='utf-8-sig'))
    inv.setdefault('serverReceipts', []).append(str(backup / 'receipt.json'))
    save(inv_path, inv)
    print(f"Installed dynamic-events-loot server: {len(m['files'])} files copied and verified. Receipt: {backup / 'receipt.json'}")


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest='mode', required=True)
    prep = sub.add_parser('prepare')
    prep.add_argument('--build', type=Path, required=True)
    prep.add_argument('--output', type=Path, required=True)
    prep.add_argument('--extra', action='append', default=[], help='Additional assembly-relative server files to stage in the same delivery')
    inst = sub.add_parser('install')
    inst.add_argument('--stage', type=Path, required=True)
    inst.add_argument('--backup', type=Path, required=True)
    args = parser.parse_args()
    if args.mode == 'prepare':
        prepare(args.build.resolve(strict=True), args.output.resolve(), tuple(args.extra))
    else:
        install(args.stage.resolve(strict=True), args.backup.resolve())
