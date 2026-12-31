"""Prepare Moonielite's Full HUD palettes from a read-only themed client.

Generate only an external deployment stage; never call the donor's live apply/remove
commands or alter the player's desired/applied state. The existing launcher remains
the sole runtime theme switcher.
"""
import argparse
import gzip
import hashlib
import importlib.util
import json
import os
import shutil
import sys
import tempfile
from pathlib import Path


HERE = Path(__file__).resolve().parent
DONOR = HERE / 'aion-ui-theme.py'
DONOR_BLOB = '8825bae8d5a5867f1d16d47c58b15143ea7e69be'
MOD = Path('Mods/AetherfallUI')
UI_PAK = Path('Textures/ui/ui.pak')


def sha(data):
    return hashlib.sha256(data).hexdigest()


def git_blob(data):
    return hashlib.sha1(f'blob {len(data)}\0'.encode() + data).hexdigest()


def load_module(name, path):
    spec = importlib.util.spec_from_file_location(name, path)
    module = importlib.util.module_from_spec(spec)
    sys.modules[name] = module
    spec.loader.exec_module(module)
    return module


def source_interface(donor, client, manifest):
    # The donor's constructor assumes a repack folder with Client/. The read-only
    # adapter uses the explicitly selected original client; no discovery or writes.
    ui = donor.Interface.__new__(donor.Interface)
    ui.client = os.fspath(client)
    ui.tree = donor.Tree(ui.client)
    ui.dir = os.fspath(client / MOD)
    ui.manifest_path = os.fspath(client / MOD / 'manifest.json')
    ui.payload_dir = os.fspath(client / MOD / 'payloads')
    ui.manifest = manifest
    ui.themes = manifest['themes']
    return ui


def prepare(client, output):
    client, output = client.resolve(), output.resolve()
    repo = HERE.parents[1]
    if output == client or client in output.parents or output == repo or repo in output.parents:
        raise ValueError('Output must be an external staging directory, not the client or source folder')
    if output.exists() and any(output.iterdir()):
        raise ValueError('Output must be fresh and empty')
    donor_bytes = DONOR.read_bytes()
    if git_blob(donor_bytes) != DONOR_BLOB:
        raise ValueError('Pinned PR #9 donor has changed')
    donor = load_module('aetherfall_pr9_donor', DONOR)
    manifest_path = client / MOD / 'manifest.json'
    original_manifest = manifest_path.read_bytes()
    manifest = json.loads(original_manifest.decode('utf-8-sig'))
    ui = source_interface(donor, client, manifest)
    themes = ui.themes
    existing_ids = [t['id'] for t in themes['list']]
    if not {'aether', 'ember', 'gold', 'ice', 'jade'} <= set(existing_ids):
        raise ValueError('A current themed interface baseline is required; the legacy builder is not supported')
    if set(existing_ids) & set(donor.THEMES):
        raise ValueError('This baseline already includes the contributor palettes; rebuild from a clean stock-themed baseline')
    archive = client / UI_PAK
    original_pak = archive.read_bytes()
    old_layout = donor.pak_layout(original_pak)
    old_members = {r['name'].lower(): r for r in old_layout['records']}
    if len(old_members) != len(old_layout['records']):
        raise ValueError('Case-colliding UI archive entries; stage refused')
    state = json.loads((client / MOD / 'state.json').read_text(encoding='utf-8-sig'))
    applied = state.get('Applied')
    if applied not in ('off', 'on', 'layout'):
        raise ValueError('Unknown applied interface state; stage refused')
    stock_hashes = ui.stock_hashes()
    entries = manifest['archives'][donor.UI_PAK]['entries']
    taken = {n.lower() for n in entries}
    art = {n: v for n, v in ui.loose_art().items() if n.lower() not in taken}
    hues = donor.saved_shades({})
    built = {}
    for theme_id in donor.THEMES:
        print('Generating ' + donor.THEMES[theme_id]['name'], flush=True)
        built[theme_id] = donor.build_theme(ui, art, theme_id, hues[theme_id])
    art = {name: v for name, v in art.items() if any(name in b[donor.UI_PAK] for b in built.values())}
    if not art or any(n.lower() in old_members for n in art):
        raise ValueError('Missing or colliding switchable loose artwork; stage refused')
    contents, layouts = {}, {}
    for theme_id, archives in built.items():
        for path, items in archives.items():
            for name, data in items.items():
                digest = sha(data)
                contents[digest] = data
                layouts.setdefault(theme_id, {}).setdefault(path, {})[name] = digest
    for name, variants in art.items():
        hashes = [sha(data) for data in variants]
        contents.update(zip(hashes, variants))
        entries[name] = dict(zip(('off', 'on', 'layout'), hashes))
    # Preserve the currently applied state and all existing compressed members.
    additions = {name: variants[('off', 'on', 'layout').index(applied)] for name, variants in art.items()}
    new_pak = donor.rebuild_pak(original_pak, old_layout, {}, additions, set())
    new_layout = donor.pak_layout(new_pak)
    new_members = {r['name'].lower(): r for r in new_layout['records']}
    if set(new_members) != set(old_members) | {n.lower() for n in additions}:
        raise ValueError('Unexpected archive member changes')
    for name, record in old_members.items():
        if donor.member_raw(original_pak, record) != donor.member_raw(new_pak, new_members[name]):
            raise ValueError('Existing compressed archive member changed: ' + name)
    for name, data in additions.items():
        if donor.member_variant(new_pak, new_members[name.lower()])[1] != data:
            raise ValueError('Added artwork did not round-trip: ' + name)
    for theme_id, palette in donor.THEMES.items():
        themes['list'].append({'id': theme_id, 'name': palette['name']})
        themes['layout'][theme_id] = layouts[theme_id]

    output.mkdir(parents=True, exist_ok=True)
    paths = []

    def write(path, data):
        target = output / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(data)
        paths.append(path.as_posix())

    for digest, data in sorted(contents.items()):
        if digest in stock_hashes:
            # Existing manifest references remain in the original payload store.
            ui.payload(digest)
        else:
            write(MOD / 'payloads' / (digest + '.gz'), gzip.compress(data, 6, mtime=0))
    write(MOD / 'manifest.json', donor.dump(manifest))
    write(UI_PAK, new_pak)

    # Rebuild the exact shared Companion artwork index against staged ui.pak and
    # untouched source archive siblings, using the existing canonical recipe.
    index = load_module('aetherfall_pr9_art_index', HERE.parent / 'native-icon-bridge' / 'prepare_ui_art.py')
    with tempfile.TemporaryDirectory(prefix='aetherfall-pr9-index-') as tmp:
        root = Path(tmp)
        for relative in index.RECIPE['archives']:
            target = root / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            source = output / UI_PAK if Path(relative) == UI_PAK else client / relative
            shutil.copyfile(source, target)
        data, index_report = index.build(root)
        write(Path('bin64/AionUiArt.index'), data)

    if manifest_path.read_bytes() != original_manifest or archive.read_bytes() != original_pak:
        raise ValueError('Source changed during preparation; discard stage and rebuild')
    receipt = {'feature': 'PR #9, Full HUD colour themes', 'donorBlob': DONOR_BLOB,
               'baseline': {str(MOD / 'manifest.json'): sha(original_manifest), str(UI_PAK): sha(original_pak)},
               'unchangedCompressedMembers': len(old_members), 'addedArchiveMembers': len(additions),
               'stockThemes': existing_ids, 'themes': list(donor.THEMES), 'index': index_report,
               'files': {path: sha((output / path).read_bytes()) for path in paths}}
    (output / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n', encoding='utf-8')
    print(json.dumps({k: v for k, v in receipt.items() if k != 'files'}, indent=2), flush=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--client', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    prepare(args.client, args.output)
