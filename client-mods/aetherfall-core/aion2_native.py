"""Compose the opt-in native appearance with AFUI's existing archive ownership."""

from collections import defaultdict
import gzip
import hashlib
import json
from pathlib import Path

from codec import binary_xml, encode_binary_xml
from client_ownership import independent, verify
import aion2_actionbars
import aion2_desktop_windows
import aion2_minimap
import aion2_shortcuts
import aion2_skill
import aion2_player_panels
import aion2_quest_panels
from aion2_atlas_catalog import ARCHIVE, PLAYER_PANEL_ATLASES, QUEST_ATLAS, Atlas, native_header, read_source


INTERFACE = 'Mods/AetherfallUI'
PRELOAD = {
    'Data/ui/ui.pak': 'UI_Preload.xml',
    'L10N/enu/data/data.pak': 'ui/ui_preload.xml',
}


def digest(data):
    return hashlib.sha256(data).hexdigest()


def preload(payload):
    root = binary_xml(payload)
    for feature in (aion2_actionbars, aion2_minimap, aion2_shortcuts, aion2_desktop_windows,
                    aion2_skill, aion2_player_panels):
        feature.add_skins(root)
    return encode_binary_xml(root)


def transforms():
    members = defaultdict(dict)
    for archive, name in PRELOAD.items():
        members[archive][name] = preload
    for feature in (aion2_actionbars, aion2_minimap, aion2_shortcuts, aion2_desktop_windows,
                    aion2_skill, aion2_player_panels):
        for archive, names in feature.LAYOUTS.items():
            for name in names:
                if name in members[archive]:
                    raise ValueError(f'Two native appearance owners claim {archive}|{name}')
                members[archive][name] = feature.patch_layout
    return members


def verify_atlas_inputs(client, read_pak):
    source = Path(__file__).resolve().parent
    assets = source/'assets/aion2/native'
    provenance = json.loads((assets/'provenance.json').read_text(encoding='utf-8'))
    docks = json.loads((assets.parent/'window-dock-provenance.json').read_text(encoding='utf-8'))
    folder = client/INTERFACE
    manifest = json.loads((folder/'manifest.json').read_text(encoding='utf-8-sig'))
    state = json.loads((folder/'state.json').read_text(encoding='utf-8-sig'))

    def verify_stored_payload(expected_sha):
        blob = folder/'payloads'/(expected_sha + '.gz')
        return blob.is_file() and digest(gzip.decompress(blob.read_bytes())) == expected_sha

    locale_entries = manifest.get('archives', {}).get('L10N/enu/data/data.pak', {}).get('entries', {})
    with read_pak(client/'Data/ui/ui.pak') as base, read_pak(client/'L10N/enu/data/data.pak') as locale:
        live_preloads = [
            ('Data/ui/ui.pak', 'UI_Preload.xml', base.read('UI_Preload.xml')),
            ('L10N/enu/data/data.pak', 'ui/ui_preload.xml', locale.read('ui/ui_preload.xml')),
        ]
        hashes = [digest(raw) for _, _, raw in live_preloads]
        for record in docks.values():
            member = record['nativeMember']
            live_hash = digest(locale.read(member))
            if live_hash == record['nativeSha256']:
                continue
            # Already-patched Aion 2 client: verify stock 'off' payload and active 'layout' ownership.
            entry = locale_entries.get(member)
            if (entry and entry.get('off') == record['nativeSha256']
                    and entry.get('layout') == live_hash
                    and verify_stored_payload(record['nativeSha256'])):
                continue
            raise ValueError(f'Native window layout changed for {record["layout"]}; regenerate the Aion 2 dock')
    if hashes != provenance['preloadHashes']:
        # Already-patched Aion 2 client: verify owned layout match, stored pre-Aion2 provenance blob,
        # and presence of Aion 2 preload categories in the active preload XML.
        for (archive, member, raw), live_hash, expected_hash in zip(
                live_preloads, hashes, provenance['preloadHashes']):
            entry = manifest.get('archives', {}).get(archive, {}).get('entries', {}).get(member)
            cats = {c.get('name') for c in binary_xml(raw).findall('Category')}
            if not (entry and entry.get('layout') == live_hash
                    and verify_stored_payload(expected_hash)
                    and 'Aion2DesktopWindows' in cats):
                raise ValueError('Native UI preload changed; regenerate the Aion 2 atlas adaptations')
    atlases = [Atlas(**entry) for entry in provenance['atlases']]
    if (source/'aion2_atlas_catalog.h').read_text(encoding='utf-8') != native_header(atlases):
        raise ValueError('Native atlas catalogue differs from the generated provenance')
    expected_files = {file for atlas in atlases for _, file in atlas.files()}
    if (expected_files != provenance['files'].keys()
            or expected_files | aion2_skill.staged_files() | aion2_player_panels.staged_files()
            | aion2_quest_panels.staged_files()
            != {p.name for p in assets.glob('*.dds')}):
        raise ValueError('Native atlas files differ from the generated catalogue')
    applied_theme = state.get('AppliedTheme', 'aether')
    with read_pak(client/ARCHIVE) as textures:
        aion2_skill.verify_inputs(textures, folder, manifest)
        aion2_player_panels.verify_inputs(textures, folder, manifest)
        aion2_quest_panels.verify_inputs(textures, folder, manifest)
        extra_archives = {}
        try:
            for atlas in atlases:
                active = None
                active_archive, active_member = textures, atlas.member
                for theme, file in atlas.files():
                    record = provenance['files'][file]
                    if record['member']!=atlas.member or record['theme']!=theme:
                        raise ValueError(f'Invalid native atlas provenance for {file}')
                    source_archive = record.get('sourceArchive')
                    if source_archive:
                        if source_archive not in extra_archives:
                            extra_archives[source_archive] = read_pak(client/source_archive)
                        original = extra_archives[source_archive].read(record['sourceMember'])
                    else:
                        original = read_source(textures, folder, manifest, atlas.member, theme)
                    if digest(original)!=record['original'] or digest((assets/file).read_bytes())!=record['alternate']:
                        raise ValueError(f'Native atlas {file} changed; regenerate the Aion 2 atlas adaptations')
                    if not atlas.themed or theme==applied_theme:
                        active = record['original']
                        if source_archive:
                            active_archive, active_member = extra_archives[source_archive], record['sourceMember']
                if digest(active_archive.read(active_member))!=active:
                    raise ValueError(f'Active Full HUD atlas differs for {atlas.member}')
        finally:
            for opened in extra_archives.values():
                opened.close()


def prepare(client, output, stage, original, extend_archive, read_pak, parts):
    state = json.loads(original(INTERFACE + '/state.json'))
    if state['Applied'] != 'layout':
        raise ValueError('The native appearance build requires the installed Full HUD layout as input')
    if not independent(client):
        raise ValueError('The native appearance build requires the independently owned Graphics resources')
    verify(client)
    verify_atlas_inputs(client, read_pak)
    aion2_shortcuts.verify_inputs(client)
    manifest_path = INTERFACE + '/manifest.json'
    manifest = json.loads(original(manifest_path))
    def store(data):
        key = digest(data)
        blob = INTERFACE + '/payloads/' + key + '.gz'
        previous = original(blob)
        if previous is None:
            stage(blob, gzip.compress(data, mtime=0))
        elif gzip.decompress(previous) != data:
            raise ValueError(f'Existing interface payload differs at {blob}')
        return key

    archive_paths = []
    for archive, names in transforms().items():
        source = original(archive)
        entries = manifest['archives'][archive]['entries']
        replacements = {}
        with read_pak(client / archive) as old:
            for name, transform in names.items():
                for theme in manifest.get('themes', {}).get('layout', {}).values():
                    if name in theme.get(archive, {}):
                        raise ValueError(f'Unmerged layout theme variant for {archive}|{name}')
                active = old.read(name)
                entry = entries.get(name)
                if entry is None:
                    if not any(name in feature.LAYOUTS.get(archive, ())
                               for feature in (aion2_desktop_windows, aion2_skill, aion2_player_panels)):
                        raise ValueError(f'No Full HUD owner for {archive}|{name}')
                    # These stock members are unowned in every launcher mode.
                    # Keep the exact active native member for both stock modes.
                    stock = store(active)
                    entry = entries[name] = {'off': stock, 'on': stock, 'layout': stock}
                if digest(active) != entry['layout']:
                    raise ValueError(f'Active Full HUD layout differs for {archive}|{name}')
                after = transform(active)
                if after == active:
                    raise ValueError(f'Expected a new appearance resource for {archive}|{name}')
                replacements[name] = after
                entry['layout'] = store(after)
        changed = extend_archive(source, replacements, {})
        old_records, new_records = parts(source)[0], parts(changed)[0]
        if old_records.keys() != new_records.keys():
            raise ValueError(f'Native archive member names changed for {archive}')
        for name in old_records:
            if name not in replacements and old_records[name][0] != new_records[name][0]:
                raise ValueError(f'Unrelated compressed member changed for {archive}|{name}')
        stage(archive, changed)
        archive_paths.append(archive)

    archive_paths.append(aion2_skill.prepare_texture_archive(
        client, output, stage, original, extend_archive, read_pak, parts, manifest, state, store,
        additional_atlases=(*PLAYER_PANEL_ATLASES.values(), QUEST_ATLAS),
    ))
    companion_index = aion2_skill.prepare_companion_index(client, output, stage, original)
    stage(manifest_path, json.dumps(manifest, indent=2).encode())
    verify(client, archives={name: output / name for name in archive_paths})
    return [*archive_paths, manifest_path, *([companion_index] if companion_index else [])]
