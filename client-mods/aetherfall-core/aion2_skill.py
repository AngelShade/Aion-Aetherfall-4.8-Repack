"""Bind the Aion 2 skill backdrop to the existing 4.8 skill list frames."""

import argparse
from copy import deepcopy
import gzip
from io import BytesIO
import json
from pathlib import Path
from shutil import copyfile
from tempfile import TemporaryDirectory
from xml.etree import ElementTree as ET

from aion2_atlas_catalog import ARCHIVE, SKILL_ATLAS, digest, read_source
from codec import binary_xml, encode_binary_xml, read_pak


LAYOUTS = {
    'Data/ui/game/game.pak': ('skill_dialog.xml',),
    'L10N/enu/data/data.pak': ('ui/game/skill_dialog.xml',),
}
PAGE_LISTS = (
    ('page_active', 'active_skill_list', 'v5_tabpage'),
    ('page_passive', 'passive_skill_list', 'v5_tabpage2'),
    ('page_produce', 'produce_skill_list', 'v5_tabpage2'),
    ('page_social', 'social_skill_list', 'v5_tabpage2'),
    ('page_pseudo', 'pseudo_skill_list', 'v5_tabpage2'),
)
PRESETS = {
    'v5_tabpage': ('v5_tabpage', '0'),
    'v5_tabpage2': ('v5_tabpage2', '0'),
    'v5_listview_frame': ('v5_static_bg4', 'frame'),
}
NATIVE_REGIONS = {
    'v5_tabpage': (309, 84, 24, 24),
    'v5_tabpage2': (309, 84, 24, 24),
    'v5_static_bg4': (361, 84, 24, 24),
}
STOCK = 'v5_hud_s2.dds'
COMPANION_ARCHIVE = 'Textures/ui/skill_bg/skill_bg.pak'
COMPANION_INDEX = 'bin64/AionUiArt.index'
STOCK_TEXTURE = 'Textures/UI/v5_hud_s2'
ALIAS_TEXTURE = 'Textures/UI/' + SKILL_ATLAS.name
PREFIX = 'af_aion2_skill_'
DONOR_TREE = 'Widget/FWindow/FWindow_Skill.json'
DONOR_WIDGET = 'Img_BlackBG'
DONOR_TEXTURE = 'Resource/Texture/BG/UT_BG_SkillBlack'
ASSETS = Path(__file__).resolve().parent / 'assets/aion2/native'
PROVENANCE = ASSETS / 'skill-panel-provenance.json'


def one(parent, selector):
    nodes = parent.findall(selector)
    if len(nodes) != 1:
        raise ValueError(f'Expected one native skill resource: {selector}')
    return nodes[0]


def add_skins(root):
    if root.tag != 'SkinLibrary' or root.find("Category[@name='Aion2SkillPanel']") is not None:
        raise ValueError('Unexpected native skin library for the skill panel')
    category = ET.SubElement(root, 'Category', name='Aion2SkillPanel')
    for name, box in NATIVE_REGIONS.items():
        original = one(root, f".//Skin[@name='{name}']")
        rect = tuple(map(int, original.attrib['src_image'].split(',')))
        if rect != box or original.get('texture') != STOCK_TEXTURE or original.get('type') != 'tiled':
            raise ValueError(f'Native skill frame geometry or texture changed: {name}')
        skin = deepcopy(original)
        skin.attrib.update(name=PREFIX + name, texture=ALIAS_TEXTURE)
        category.append(skin)

    for name, (skin, state) in PRESETS.items():
        preset = deepcopy(one(root, f".//Preset[@name='{name}']"))
        frame = one(preset, f"SkinRef[@name='{skin}'][@state='{state}']")
        frame.set('name', PREFIX + skin)
        preset.set('name', PREFIX + name)
        category.append(preset)


def patch_layout(payload):
    root = binary_xml(payload)
    if (root.tag, root.get('type'), root.get('name')) != ('Dialog', 'dlg_skill', 'skill_dialog'):
        raise ValueError('Expected the native skill dialog')
    tabsheet = one(root, "Widget[@name='tabsheet'][@type='tabsheet']")
    for page_name, list_name, preset in PAGE_LISTS:
        page = one(tabsheet, f"Widget[@name='{page_name}'][@type='tabpage'][@preset='{preset}']")
        skills = one(page, f"Widget[@name='{list_name}'][@type='listview'][@preset='v5_listview_frame']")
        page.set('preset', PREFIX + preset)
        skills.set('preset', PREFIX + 'v5_listview_frame')
    return encode_binary_xml(root)


def staged_files():
    return {name for _, name in SKILL_ATLAS.files()}


def stock_theme_payloads(archive, folder, manifest):
    return {theme: read_source(archive, folder, manifest, STOCK, theme)
            for theme, _ in SKILL_ATLAS.files()}


def verify_inputs(archive, folder, manifest):
    record = json.loads(PROVENANCE.read_text(encoding='utf-8'))
    stock = stock_theme_payloads(archive, folder, manifest)
    for theme, name in SKILL_ATLAS.files():
        expected = record['themes'][theme]
        shared = ASSETS / f'v5_hud_s2-{theme}.dds'
        if (digest(stock[theme]) != expected['stock'] or digest(shared.read_bytes()) != expected['shared']
                or digest((ASSETS / name).read_bytes()) != expected['donor']):
            raise ValueError(f'Skill backdrop differs from its verified input for {theme}')


def prepare_texture_archive(client, output, stage, original, extend_archive, read_pak, parts,
                            manifest, state, store, additional_atlases=()):
    # The launcher resolves theme payloads for archive entries. Mirror the
    # native stock atlas in every theme so the disabled appearance is exact.
    entries = manifest['archives'][ARCHIVE]['entries']
    aliases = [atlas.member for atlas in (SKILL_ATLAS, *additional_atlases)]
    if set(aliases) & entries.keys():
        raise ValueError('A native Aion 2 atlas alias is already registered')
    variants = manifest['themes']
    default = variants['default']
    theme = state.get('AppliedTheme') or default
    with read_pak(client / ARCHIVE) as archive:
        if set(aliases) & set(archive.namelist()):
            raise ValueError('A native Aion 2 atlas alias already exists')
        stock = stock_theme_payloads(archive, client / 'Mods/AetherfallUI', manifest)
    hashes = {key: store(data) for key, data in stock.items()}
    for member in aliases:
        entries[member] = {
            'off': entries[STOCK]['off'], 'on': entries[STOCK]['on'], 'layout': hashes[default],
        }
        for key, value in hashes.items():
            if key != default:
                variants['layout'][key][ARCHIVE][member] = value

    raw = original(ARCHIVE)
    changed = extend_archive(raw, {}, dict.fromkeys(aliases, stock[theme]))
    before, after = parts(raw)[0], parts(changed)[0]
    if list(after) != [*before, *aliases] or any(before[key][0] != after[key][0] for key in before):
        raise ValueError('Adding the Aion 2 atlas aliases changed an existing texture member')
    stage(ARCHIVE, changed)
    with read_pak(output / ARCHIVE) as archive:
        if any(archive.read(member) != stock[theme] for member in aliases):
            raise ValueError('A staged Aion 2 atlas alias differs from the active native theme')
    return ARCHIVE


def prepare_companion_index(client, output, stage, original):
    installed = original(COMPANION_INDEX)
    if installed is None:
        return None
    from prepare_ui_art import RECIPE, build

    if RECIPE['archives'] != [ARCHIVE, COMPANION_ARCHIVE] or not installed.startswith(b'AIART001'):
        raise ValueError('The installed companion artwork index format or inputs changed')
    # Index the staged texture archive and the retained companion skill art
    # through the same recipe that the original client launcher uses.
    with TemporaryDirectory(prefix='companion-art-', dir=output.parent) as work:
        overlay = Path(work)
        for source, relative in ((output, ARCHIVE), (client, COMPANION_ARCHIVE)):
            target = overlay / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            copyfile(source / relative, target)
        data, _ = build(overlay)
    stage(COMPANION_INDEX, data)
    return COMPANION_INDEX


def donor_image(trees, exports):
    from PIL import Image

    with gzip.open(trees, 'rt', encoding='utf-8') as stream:
        [tree] = [item for item in map(json.loads, stream) if item['asset'] == DONOR_TREE]
    [widget] = [item for item in tree['widgets'] if item['name'] == DONOR_WIDGET]
    properties = widget['properties']
    texture = properties['Brush']['ResourceObject']['ObjectPath']
    if texture.rsplit('.', 1)[0] != f'/Game/UI/{DONOR_TEXTURE}':
        raise ValueError('The donor skill backdrop texture changed')
    colour = properties['ColorAndOpacity']
    if any(colour[channel] != 0 for channel in ('R', 'G', 'B')):
        raise ValueError('The donor skill backdrop tint changed')
    data = (exports / f'{DONOR_TEXTURE}.png').read_bytes()
    with Image.open(BytesIO(data)) as image:
        mask = image.convert('RGBA').getchannel('A')
    return mask.point(lambda alpha: round(alpha * colour['A'])), {
        'tree': DONOR_TREE, 'treeSha256': tree['sha256'],
        'widget': DONOR_WIDGET, 'index': widget['index'], 'slot': widget['slot'],
        'texture': DONOR_TEXTURE, 'textureSha256': digest(data), 'opacity': colour['A'],
    }


def render_skill_atlas(data, mask):
    from PIL import Image
    from dds import is_bgra32, replace_pixels

    if not is_bgra32(data):
        raise ValueError('Expected the original BGRA atlas dimensions and texture format')
    with Image.open(BytesIO(data)) as source:
        atlas = source.convert('RGBA')
    if atlas.size != (SKILL_ATLAS.width, SKILL_ATLAS.height):
        raise ValueError('Native skill frame atlas dimensions changed')
    for x, y, w, h in sorted(set(NATIVE_REGIONS.values())):
        box = x, y, x + w, y + h
        native = atlas.crop(box)
        art = Image.new('RGBA', (w, h), (0, 0, 0, 255))
        shaded = Image.composite(art, native, mask.resize((w, h), Image.Resampling.LANCZOS))
        shaded.putalpha(native.getchannel('A'))
        atlas.paste(shaded, box)
    return replace_pixels(data, atlas)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--client', required=True, type=Path)
    parser.add_argument('--compiled', required=True, type=Path)
    parser.add_argument('--exports', required=True, type=Path)
    args = parser.parse_args()
    mask, donor = donor_image(args.compiled, args.exports)
    folder = args.client / 'Mods/AetherfallUI'
    manifest = json.loads((folder / 'manifest.json').read_text(encoding='utf-8-sig'))
    with read_pak(args.client / ARCHIVE) as archive:
        stock = stock_theme_payloads(archive, folder, manifest)

    themes = {}
    for theme, name in SKILL_ATLAS.files():
        base = (ASSETS / f'v5_hud_s2-{theme}.dds').read_bytes()
        result = render_skill_atlas(base, mask)
        if result == base:
            raise ValueError(f'Skill backdrop has no pixels on {theme}')
        (ASSETS / name).write_bytes(result)
        themes[theme] = {'stock': digest(stock[theme]), 'shared': digest(base), 'donor': digest(result)}
    PROVENANCE.write_text(json.dumps({
        'donor': donor, 'themes': themes, 'stockRegions': NATIVE_REGIONS,
    }, indent=2) + '\n', encoding='utf-8')


if __name__ == '__main__':
    main()
