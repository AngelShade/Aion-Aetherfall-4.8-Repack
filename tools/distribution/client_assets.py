"""Complete native feature assets shared by original-to-repack sync and packaging.

An incremental InstalledMods entry can describe only the latest delivery. The
asset manifest retains the complete rendered texture cohort independently.
"""
import argparse
import hashlib
import json
from pathlib import Path
from runpy import run_path
import struct
import sys
import zipfile
import xml.etree.ElementTree as ET

FEATURES = {'PlayerBotPull': ('Mods/PlayerBotBar/assets.json', 'Textures/ui/AetherfallSummon')}
CLIENT_MODS = Path(__file__).resolve().parents[2] / 'client-mods'
# The launcher reads every input, including empty monster guidance CSVs.
QUEST_INPUTS = ('quest.json', 'quest.xml', 'registration.xml', 'strings.xml',
                'dialog.html', 'quest_script_monster.csv')


def read(path):
    return json.loads(path.read_text(encoding='utf-8-sig'))


def sha(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def texture_format(path):
    with path.open('rb') as stream:
        header = stream.read(128)
    if len(header) != 128 or header[:4] != b'DDS ' or struct.unpack_from('<I', header, 4)[0] != 124:
        raise ValueError('Invalid native DDS texture: ' + str(path))
    if header[84:88] not in (b'DXT1', b'DXT5'):
        raise ValueError('Unsupported recruitment DDS format: ' + str(path))
    return header[84:88].decode('ascii')


def build_manifest(client, feature):
    manifest, folder = FEATURES[feature]
    paths = sorted((Path(client) / folder).glob('*.dds'), key=lambda path: path.name.casefold())
    if not paths:
        raise ValueError('No rendered native assets: ' + folder)
    records = [dict(path=path.relative_to(client).as_posix(), bytes=path.stat().st_size,
                    sha256=sha(path), format=texture_format(path)) for path in paths]
    return dict(schema=1, feature=feature, files=records)


def classic_login_sky_records(client):
    """Validate PR #10's cloud-only blue sky or its optional four-file 1.x sky."""
    client = Path(client)
    xml = client / 'Data/skybox/xml/login_classic.xml'
    if not xml.is_file():
        return []
    prefix = 'data/skybox/login_classic/'
    expected = {prefix + name for name in (
        'lf1daylight_12.dds', 'lf1daylight_34.dds', 'lf1daylight_5.dds', 'login_clouds.dds')}
    root = ET.parse(xml)
    referenced = {v.replace('\\', '/').casefold() for element in root.iter()
                  for v in element.attrib.values() if v.replace('\\', '/').casefold().startswith(prefix)}
    if not referenced:
        return []
    if referenced == {prefix + 'login_clouds.dds'}:
        params = root.find(".//Skybox[@Name='Weather.Login']/Params")
        faces = ('lf1daylight_12.dds', 'lf1daylight_34.dds', 'lf1daylight_5.dds')
        if (params is None or params.get('cloud_texture', '').replace('\\', '/').casefold() not in referenced
                or any(params.get(f'skybox_texture{i}', '').replace('\\', '/').casefold()
                       != 'data/skybox/lf1/lf1_daylight/' + face for i, face in enumerate(faces))):
            raise ValueError('Invalid Classic Login stock blue sky references')
    elif referenced != expected:
        raise ValueError('Incomplete Classic Login loose sky texture cohort')
    records = []
    for name in sorted(referenced):
        rel = 'Data/' + name.removeprefix('data/')
        target = client / rel
        if not target.is_file():
            raise ValueError('Classic Login loose sky texture is missing: ' + rel)
        with target.open('rb') as stream:
            header = stream.read(128)
        if len(header) != 128 or header[:4] != b'DDS ' or struct.unpack_from('<I', header, 4)[0] != 124:
            raise ValueError('Invalid Classic Login DDS texture: ' + rel)
        records.append(dict(path=rel, bytes=target.stat().st_size, sha256=sha(target)))
    return records


def asset_records(client):
    client = Path(client)
    inventory = read(client / 'Mods/InstalledMods.json')
    records = []
    for feature, (relative, folder) in FEATURES.items():
        manifest = client / relative
        if feature not in inventory.get('features', {}) and not manifest.is_file():
            continue
        if not manifest.is_file():
            raise ValueError('Complete native asset manifest is missing: ' + relative)
        data = read(manifest)
        if data.get('schema') != 1 or data.get('feature') != feature or not data.get('files'):
            raise ValueError('Invalid native feature asset manifest: ' + relative)
        seen = set()
        for record in data['files']:
            path = str(record['path']).replace('\\', '/')
            key = path.casefold()
            if (key in seen or '..' in Path(path).parts or Path(path).is_absolute() or
                    not key.startswith(folder.casefold() + '/') or not key.endswith('.dds')):
                raise ValueError('Invalid native asset path: ' + path)
            seen.add(key)
            records.append(dict(record, path=path))
        records.append(dict(path=relative, bytes=manifest.stat().st_size, sha256=sha(manifest)))
    plugin = client / 'Plugin/RelicCalc/RelicCalc.pak'
    if plugin.is_file():
        read_pak = (zipfile.ZipFile if zipfile.is_zipfile(plugin)
                    else run_path(str(CLIENT_MODS / 'expanded-warehouse/codec.py'))['read_pak'])
        with read_pak(plugin) as archive:
            skin = 'core_Skin.lua'
            shortcuts = 'modules_Shortcuts.lua'
            members = set(archive.namelist())
            uses_options_assets = skin in members and b'Textures/UI/AetherfallOptions/' in archive.read(skin)
            uses_codex_shortcut = shortcuts in members and b'aetherfall_codex_button' in archive.read(shortcuts)
        core = CLIENT_MODS / 'aetherfall-core'
        if uses_options_assets:
            assets = run_path(str(core / 'options_skin.py'))['assets']()
            records.extend(dict(path=path, bytes=len(data), sha256=hashlib.sha256(data).hexdigest())
                           for path, data in assets.items())
        if 'modules_UnitFrames.lua' in members:
            sys.path.insert(0, str(core))
            try:
                assets = run_path(str(core / 'layout/unitframes.py'))['assets']()
            finally:
                sys.path.pop(0)
            records.extend(dict(path=path, bytes=len(data), sha256=hashlib.sha256(data).hexdigest())
                           for path, data in assets.items())
        if 'modules_MoverEditor.lua' in members:
            mover = run_path(str(core / 'mover_editor.py'))
            data = mover['line_texture']()
            records.append(dict(path=mover['LINE_PATH'], bytes=len(data), sha256=hashlib.sha256(data).hexdigest()))
        if 'modules_EventAssistant.lua' in members:
            assets = run_path(str(core / 'layout/event_assistant.py'))['assets']()
            records.extend(dict(path=path, bytes=len(data), sha256=hashlib.sha256(data).hexdigest())
                           for path, data in assets.items())
        if 'modules_ActionInteract.lua' in members:
            assets = run_path(str(core / 'layout/action_interact.py'))['assets']()
            records.extend(dict(path=path, bytes=len(data), sha256=hashlib.sha256(data).hexdigest())
                           for path, data in assets.items())
        if 'modules_Appearance.lua' in members:
            aion2_root = core / 'assets/aion2'
            for path in sorted(aion2_root.rglob('*.dds')):
                data = path.read_bytes()
                records.append(dict(
                    path='Textures/UI/AetherfallAion2/' + path.relative_to(aion2_root).as_posix(),
                    bytes=len(data),
                    sha256=hashlib.sha256(data).hexdigest(),
                ))
        if 'SeasonPassTheme.lua' in members:
            saved_path = list(sys.path)
            try:
                sp_art = run_path(str(CLIENT_MODS / 'season-pass/build_christmas_art.py'))
                assets = sp_art['build_all']()
            finally:
                sys.path[:] = saved_path
            records.extend(dict(path=path, bytes=len(data), sha256=hashlib.sha256(data).hexdigest())
                           for path, data in assets.items())
        if uses_codex_shortcut:
            saved_path = list(sys.path)
            try:
                codex = run_path(str(core / 'codex_shortcut.py'))
                _, data = codex['artwork']()
            finally:
                sys.path[:] = saved_path
            records.append(dict(path=codex['TEXTURE'], bytes=len(data), sha256=hashlib.sha256(data).hexdigest()))
    companion_art = 'bin64/AionUiArt.index'
    if (client / companion_art).is_file() or any(
            row['path'].casefold() == companion_art.casefold()
            for rows in inventory.get('features', {}).values() for row in rows):
        build = run_path(str(CLIENT_MODS / 'native-icon-bridge/prepare_ui_art.py'))['build']
        data, _ = build(client)
        records.append(dict(path=companion_art, bytes=len(data), sha256=hashlib.sha256(data).hexdigest()))
    classic_login_assets = (
        'Sounds/music/aetherfall_login_bgm.ogg',
        'Sounds/music/aetherfall_login_bgm_light.ogg',
        'Sounds/music/aetherfall_login_bgm_dark.ogg',
        'Data/skybox/xml/login_classic.xml',
        'Levels/login_classic/Level.pak',
        'Levels/login_classic/leveletc.pak',
        'Levels/login_classic/levellm.pak',
        'Levels/login_classic/login.pak',
        'Levels/login_classic/terrainlm.pak',
    )
    login_features = inventory.get('features', {})
    has_login_theme = 'LoginTheme' in login_features
    for rel in classic_login_assets:
        if rel == 'Sounds/music/aetherfall_login_bgm.ogg':
            if not (has_login_theme or (client / rel).is_file()):
                continue
            source = CLIENT_MODS / 'login-branding/assets/aetherfall_login_bgm.ogg'
            if not source.is_file():
                raise ValueError('Maintained login BGM asset is missing: ' + str(source))
            data = source.read_bytes()
            records.append(dict(path=rel, bytes=len(data), sha256=hashlib.sha256(data).hexdigest()))
            continue
        if rel.startswith('Sounds/music/'):
            source = CLIENT_MODS / 'login-branding/assets' / Path(rel).name
            if not (client / rel).is_file():
                continue
            if not source.is_file():
                raise ValueError('Maintained login BGM asset is missing: ' + str(source))
            data = source.read_bytes()
            records.append(dict(path=rel, bytes=len(data), sha256=hashlib.sha256(data).hexdigest()))
            continue
        # Classic level PAKs and sibling skybox XML are generated by
        # client-mods/login-branding/prepare_classic_login.py; validate their
        # presence/integrity together whenever any Classic scene file is installed.
        scene_root = client / 'Levels/login_classic'
        skybox_xml = client / 'Data/skybox/xml/login_classic.xml'
        if not (scene_root.is_dir() or skybox_xml.is_file()):
            continue
        target = client / rel
        if not target.is_file():
            raise ValueError('Classic login scene asset is missing: ' + rel)
        records.append(dict(path=rel, bytes=target.stat().st_size, sha256=sha(target)))
    records.extend(classic_login_sky_records(client))
    armor_state = client / 'Mods/ArmorClippingFixes/installed.json'
    if armor_state.is_file():
        armor = read(armor_state)
        if armor.get('schema') != 1 or armor.get('name') != 'ArmorClippingFixes' or not armor.get('archives'):
            raise ValueError('Invalid ArmorClippingFixes state: Mods/ArmorClippingFixes/installed.json')
        if not armor.get('restored'):
            for arc in armor['archives']:
                rel = str(arc['path']).replace('\\', '/')
                if '..' in Path(rel).parts or Path(rel).is_absolute() or not rel.endswith('.pak'):
                    raise ValueError('Invalid ArmorClippingFixes archive path: ' + rel)
                records.append(dict(path=rel, bytes=int(arc['stagedBytes']), sha256=str(arc['stagedSha256'])))
        records.append(dict(path='Mods/ArmorClippingFixes/installed.json',
                            bytes=armor_state.stat().st_size, sha256=sha(armor_state)))
    return records


def validate_client_assets(client, entries=None):
    client = Path(client)
    indexed = None if entries is None else {
        entry['path'].replace('\\', '/').casefold().removeprefix('client/'): entry for entry in entries}
    records = asset_records(client)
    for record in records:
        relative = record['path']
        path = client / relative
        if not path.is_file() or path.stat().st_size != record['bytes'] or sha(path) != record['sha256']:
            raise ValueError('Native feature asset is missing or changed: ' + relative)
        if 'format' in record and texture_format(path) != record['format']:
            raise ValueError('Native asset format differs: ' + relative)
        if indexed is not None:
            entry = indexed.get(relative.casefold())
            if entry is None or any(entry[field] != record[field] for field in ('sha256', 'bytes')):
                raise ValueError('Native feature asset is absent from the cumulative inventory: ' + relative)
    quests = client / 'Mods/CustomQuests/Quests'
    for manifest in sorted(quests.rglob('quest.json')):
        for name in QUEST_INPUTS:
            path = manifest.with_name(name)
            relative = path.relative_to(client).as_posix()
            if not path.is_file():
                raise ValueError('Custom quest input is missing: ' + relative)
            if indexed is not None:
                entry = indexed.get(relative.casefold())
                if entry is None or entry['bytes'] != path.stat().st_size or entry['sha256'] != sha(path):
                    raise ValueError('Custom quest input is absent or differs in the cumulative inventory: ' + relative)
    return records


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--client', type=Path, required=True)
    parser.add_argument('--feature', choices=FEATURES, default='PlayerBotPull')
    parser.add_argument('--output', type=Path, help='Prepare the complete rendered-asset manifest externally')
    args = parser.parse_args()
    if args.output:
        value = build_manifest(args.client, args.feature)
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(json.dumps(value, indent=2) + '\n', encoding='utf-8')
        print('Prepared', len(value['files']), 'native assets:', args.output)
    else:
        print('Verified', len(validate_client_assets(args.client)), 'native feature assets and manifests.')
