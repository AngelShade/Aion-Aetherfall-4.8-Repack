"""Render the native NPC quest and journal details with optional Aion 2 artwork."""

import argparse
from copy import deepcopy
import gzip
from io import BytesIO
import json
from pathlib import Path
from xml.etree import ElementTree as ET

from aion2_atlas_catalog import ARCHIVE, QUEST_ATLAS, digest
from aion2_skill import stock_theme_payloads
from codec import read_pak


PREFIX = 'af_aion2_quest_panel_'
REWARD_PRESET = PREFIX + 'confirm'
ROOT = Path(__file__).resolve().parent / 'assets/aion2'
NATIVE = ROOT / 'native'
ART = ROOT / 'quest'
ART_NAME = 'quest-panels.dds'
SOURCE_ATLAS = 'Textures/UI/v5_hud_s2'
TEXTURE = 'Textures/UI/AetherfallAion2/quest/quest-panels'
PANELS = {
    179: ('dlg_dialog', 'dlg_dialog', 'html_view', (8, 6, 384, 435), (0, 0, 400, 455)),
    185: ('quest_summary_dialog', 'dlg_quest_summary', 'quest_summary', (23, 32, 339, 383), (0, 0, 406, 427)),
}
WINDOWS = {i: (name, (PREFIX + name,)) for i, (name, *_) in PANELS.items()}
LAYOUTS = {name: (kind, html, frame, art) for name, kind, html, frame, art in PANELS.values()}
REGIONS = {
    'v5_button_up': (924, 2, 48, 24),
    'v5_button_over': (102, 84, 48, 24),
    'v5_button_down': (52, 84, 48, 24),
    'v5_button_default_up': (974, 2, 48, 24),
    'v5_button_disabled': (2, 84, 48, 24),
}
WEIGHTS = {'v5_button_up': .46, 'v5_button_over': .60, 'v5_button_down': .30,
           'v5_button_default_up': .58, 'v5_button_disabled': .18}
DONORS = {
    'gradient': ('Widget/FWindow/FWindow_NPCTalk_QuestInfo.json', 'Img_Divider_B',
                 'Texture/ETC/UT_GradationV'),
    'bullet': ('Widget/FWindow/FWindow_NPCTalk_QuestInfo.json', 'Img_Bullet',
               'Sprite/Common/UT_Common_Icon_Bullet_Popup_Sprite'),
    'main-button': ('Widget/Button/Button_Text_1.json', 'P_Img_Button', 'Texture/UIFX/UT_Common_Btn_Main'),
}


def one(root, selector):
    found = root.findall(selector)
    if len(found) != 1:
        raise ValueError(f'Expected one native quest-panel resource: {selector}')
    return found[0]


def frame(widget):
    return tuple(map(int, widget.attrib['frame'].split(',')))


def add_widgets(root):
    name = root.get('name')
    kind, html_name, expected, art = LAYOUTS[name]
    html = one(root, f"Widget[@name='{html_name}'][@type='htmlview']")
    if (root.get('type'), frame(html), html.get('skin_type')) != (kind, expected, 'parchment'):
        raise ValueError('Native NPC or journal quest text geometry changed')
    if name == 'dlg_dialog':
        confirm = one(root, "Widget[@name='ok'][@type='button'][@preset='v5_button']")
        if (confirm.get('text'), confirm.get('flag'), frame(confirm)) != (
            'STR_DLG_DIALOG__OK', 'not_visible', (261, 455, 68, 24),
        ):
            raise ValueError('Native quest confirmation control changed')
        confirm.set('preset', REWARD_PRESET)
    else:
        for action, x in (('location', 23), ('track', 137), ('claim', 251)):
            button = one(root, f"Widget[@name='af_help_{action}'][@type='button']")
            label = f'STR_AETHERFALL_HELP_JOURNAL_{action.upper()}'
            if (button.get('text'), button.get('tooltip'), frame(button)) != (label, label, (x, 428, 111, 24)):
                raise ValueError('The native Aetherfall help journal control changed')
    name = PREFIX + name
    image = ET.SubElement(root, 'Widget', name=name, type='image',
                          frame=','.join(map(str, art)), flag='not_active;not_visible')
    ET.SubElement(image, 'Skin', name=name, state='0')


def add_skins(root):
    name = 'Aion2QuestPanels'
    if root.tag != 'SkinLibrary' or root.find(f"Category[@name='{name}']") is not None:
        raise ValueError('Unexpected native quest-panel skin library')
    category = ET.SubElement(root, 'Category', name=name)
    for row, (name, _) in enumerate(WINDOWS.values()):
        ET.SubElement(category, 'Skin', name=PREFIX + name, type='single',
                      texture=TEXTURE, src_image=f'{row * 512},0,512,512')
    for skin, box in REGIONS.items():
        original = one(root, f".//Skin[@name='{skin}']")
        if (original.get('texture'), original.get('type'),
                tuple(map(int, original.attrib['src_image'].split(',')))) != (SOURCE_ATLAS, 'tiled', box):
            raise ValueError(f'Native quest confirmation artwork geometry changed: {skin}')
        clone = deepcopy(original)
        clone.attrib.update(name=PREFIX + skin, texture='Textures/UI/' + QUEST_ATLAS.name)
        category.append(clone)
    preset = deepcopy(one(root, ".//Preset[@name='v5_button']"))
    refs = preset.findall('SkinRef')
    if {ref.get('name') for ref in refs} != REGIONS.keys():
        raise ValueError('Native quest confirmation state mapping changed')
    for ref in refs:
        ref.set('name', PREFIX + ref.get('name'))
    preset.set('name', REWARD_PRESET)
    category.append(preset)


def donor_inputs(compiled, full):
    from PIL import Image

    wanted = {name for name, _, _ in DONORS.values()} | {'Widget/FWindow/FWindow_NPCTalk_QuestInfo.json'}
    with gzip.open(compiled, 'rt', encoding='utf-8') as stream:
        trees = {row['asset']: row for row in map(json.loads, stream) if row['asset'] in wanted}
    quest = trees['Widget/FWindow/FWindow_NPCTalk_QuestInfo.json']
    [accept] = [node for node in quest['widgets'] if node['name'] == 'P_Btn_Accept']
    if not any(ref.startswith('/Game/UI/Widget/Button/Button_Text_1.') for ref in accept['externalRefs']):
        raise ValueError('Donor quest confirmation no longer uses the main button style')
    images, evidence = {}, {}
    for role, (asset, widget, resource) in DONORS.items():
        tree = trees[asset]
        [node] = [item for item in tree['widgets'] if item['name'] == widget]
        if '/Game/UI/Resource/' + resource not in {ref.rsplit('.', 1)[0] for ref in node['externalRefs']}:
            raise ValueError(f'Donor quest artwork changed: {asset}/{widget}')
        folder = 'sprites' if resource.startswith('Sprite/') else 'donor-export/AION2/Content/UI'
        file = f'{folder}/Resource/{resource}.png'
        raw = (full / file).read_bytes()
        with Image.open(BytesIO(raw)) as image:
            images[role] = image.convert('RGBA')
        evidence[role] = {'tree': asset, 'treeSha256': tree['sha256'], 'widget': widget,
                          'index': node['index'], 'slot': node['slot'],
                          'source': file, 'sourceSha256': digest(raw)}
        if role != 'main-button':
            tint = node['properties']['ColorAndOpacity']
            evidence[role]['tint'] = tint['Hex'][-6:]
    evidence['confirmation'] = {'tree': quest['asset'], 'treeSha256': quest['sha256'],
                                'widget': accept['name'], 'index': accept['index']}
    return images, evidence


def render_panels(images, evidence):
    from PIL import Image, ImageOps

    def artwork(role, size, opacity=1):
        mask = images[role].getchannel('A').resize(size, Image.Resampling.LANCZOS)
        rgb = tuple(bytes.fromhex(evidence[role]['tint']))
        tile = Image.new('RGBA', size, (*rgb, 0))
        tile.putalpha(mask.point(lambda alpha: round(alpha * opacity)))
        return tile

    def native_frame(name, size):
        art = Image.new('RGBA', size)
        if name == 'dlg_dialog':
            rules = ((3, 0, 394, 4), (3, 444, 394, 4))
            rails = ((0, 7, 6, 434), (394, 7, 6, 434))
        else:
            rules = ((22, 29, 338, 2), (22, 423, 340, 3))
            rails = ((5, 31, 12, 381), (390, 31, 12, 381))
        for x, y, width, height in rules:
            half = artwork('gradient', (width // 2, height), .94)
            art.alpha_composite(half, (x, y))
            art.alpha_composite(ImageOps.mirror(half), (x + half.width, y))
        for x, y, width, height in rails:
            rail = artwork('gradient', (width, height), .54)
            art.alpha_composite(rail, (x, y))
        # The donor's cyan section bullet is placed in the empty footer,
        # outside the native text, scroll area and any action rectangle.
        bullet = artwork('bullet', (8, 8), .95)
        if name == 'dlg_dialog':
            art.alpha_composite(bullet, (9, 446))
        else:
            art.alpha_composite(bullet, (8, 414))
        return art

    atlas = Image.new('RGBA', (1024, 512))
    for row, (name, _, _, _, (_, _, w, h)) in enumerate(PANELS.values()):
        panel = native_frame(name, (w, h))
        atlas.paste(panel.resize((512, 512), Image.Resampling.NEAREST), (row * 512, 0))
    return atlas


def render_confirm(data, donor):
    from PIL import Image, ImageEnhance
    from dds import is_bgra32, replace_pixels

    if not is_bgra32(data):
        raise ValueError('Expected the verified BGRA native quest button atlas')
    with Image.open(BytesIO(data)) as source:
        atlas = source.convert('RGBA')
    if atlas.size != (QUEST_ATLAS.width, QUEST_ATLAS.height):
        raise ValueError('Native quest button atlas dimensions changed')
    for name, (x, y, w, h) in REGIONS.items():
        box = x, y, x+w, y+h
        native = atlas.crop(box)
        layer = donor.resize((w, h), Image.Resampling.LANCZOS)
        layer = ImageEnhance.Brightness(layer).enhance(.50)
        layer.putalpha(layer.getchannel('A').point(lambda alpha: round(alpha * WEIGHTS[name])))
        painted = Image.alpha_composite(native, layer)
        painted.putalpha(native.getchannel('A'))
        atlas.paste(painted, box)
    return replace_pixels(data, atlas)


def staged_files():
    return {name for _, name in QUEST_ATLAS.files()}


def verify_inputs(archive, folder, manifest):
    record = json.loads((ART / 'provenance.json').read_bytes())
    if record['frames'] != digest((ART / ART_NAME).read_bytes()):
        raise ValueError('The native quest frame art changed')
    stock = stock_theme_payloads(archive, folder, manifest)
    for theme, name in QUEST_ATLAS.files():
        expected = record['themes'][theme]
        shared = NATIVE / f'v5_hud_s2-{theme}.dds'
        if expected != {
            'stock': digest(stock[theme]), 'shared': digest(shared.read_bytes()),
            'donor': digest((NATIVE / name).read_bytes()),
        }:
            raise ValueError(f'The verified quest confirmation artwork changed: {theme}')


def main():
    from options_skin import dds

    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--client', type=Path, required=True)
    parser.add_argument('--compiled', type=Path, required=True)
    parser.add_argument('--donor', type=Path, required=True)
    args = parser.parse_args()
    images, evidence = donor_inputs(args.compiled, args.donor)
    atlas = render_panels(images, evidence)
    frames = dds(*atlas.size, lambda x, y: atlas.getpixel((x, y)))
    (ART / ART_NAME).write_bytes(frames)
    folder = args.client / 'Mods/AetherfallUI'
    manifest = json.loads((folder / 'manifest.json').read_bytes())
    with read_pak(args.client / ARCHIVE) as archive:
        stock = stock_theme_payloads(archive, folder, manifest)
    themes = {}
    for theme, name in QUEST_ATLAS.files():
        shared = (NATIVE / f'v5_hud_s2-{theme}.dds').read_bytes()
        art = render_confirm(shared, images['main-button'])
        if art == shared:
            raise ValueError(f'Donor quest confirmation art is empty in {theme}')
        (NATIVE / name).write_bytes(art)
        themes[theme] = {'stock': digest(stock[theme]), 'shared': digest(shared), 'donor': digest(art)}
    (ART / 'provenance.json').write_text(json.dumps({
        'source': evidence, 'frames': digest(frames), 'themes': themes,
    }, indent=2) + '\n', encoding='utf-8')


if __name__ == '__main__':
    main()
