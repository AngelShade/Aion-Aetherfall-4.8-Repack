"""Skin native title, ranking and group controls using the existing atlas switch."""

import argparse
from copy import deepcopy
import gzip
from io import BytesIO
import json
from pathlib import Path
from xml.etree import ElementTree as ET

from aion2_atlas_catalog import ARCHIVE, PLAYER_PANEL_ATLASES, digest
from aion2_skill import stock_theme_payloads
from codec import binary_xml, encode_binary_xml, read_pak


LIST_DIALOGS = ('abyss_rank_dialog', 'party_match_dialog', 'indun_colltime_dialog')
LAYOUTS = {
    'Data/ui/game/game.pak': tuple(name+'.xml' for name in LIST_DIALOGS),
    'L10N/enu/data/data.pak': tuple('ui/game/'+name+'.xml' for name in LIST_DIALOGS),
}
NATIVE_STOCK = 'Textures/UI/v5_hud_s2'
ASSETS = Path(__file__).resolve().parent / 'assets/aion2/native'
PROVENANCE = ASSETS / 'player-panel-provenance.json'
TITLE_CONTROLS = (
    ('title_list', 'treeview', 'v5_treeview_frame'),
    ('stat_title_list', 'treeview', 'v5_treeview_frame'),
    ('title_desc', 'htmlview', 'v5_staticbox'),
    ('title_stat', 'htmlview', 'v5_staticbox'),
)
RANK_CONTROLS = (
    ('page_info', 'rank_info', 'v5_tabpage2'),
    ('page_light_user', 'light_user_list', 'v5_tabpage'),
    ('page_dark_user', 'dark_user_list', 'v5_tabpage'),
    ('page_info_special', 'rank_info', 'v5_tabpage2'),
    ('page_light_user_special', 'light_user_list', 'v5_tabpage'),
    ('page_dark_user_special', 'dark_user_list', 'v5_tabpage'),
    ('page_light_guild', 'light_guild_list', 'v5_tabpage'),
    ('page_dark_guild', 'dark_guild_list', 'v5_tabpage'),
)
GROUP_CONTROLS = (
    ('offer_page', 'offer_list', 6),
    ('seek_page', 'seek_list', 6),
    ('instance_offer_page', 'instance_offer_list', 7),
)
COOLDOWN_CONTROLS = (('my_cooltime_list', 6), ('party_cooltime_list', 4))
PRESETS = {
    'title': ('v5_tabpage', 'v5_treeview_frame', 'v5_staticbox'),
    'abyss': ('v5_tabpage', 'v5_tabpage2', 'v5_listview_ex'),
    'group': ('v5_tabpage', 'v5_listview_ex'),
}
SKINS = {
    'v5_tabpage': (309, 84, 24, 24),
    'v5_tabpage2': (309, 84, 24, 24),
    'v5_static_bg': (335, 84, 24, 24),
    'v5_static_bg4': (361, 84, 24, 24),
    'v5_row_even': (330, 110, 16, 16),
    'v5_row_odd': (348, 110, 16, 16),
    'v5_item_mouseover': (900, 84, 24, 20),
    'v5_item_selected': (978, 84, 24, 20),
    'v5_header_up': (488, 84, 32, 22),
    'v5_header_over': (590, 84, 32, 22),
    'v5_header_down': (556, 84, 32, 22),
}
DONORS = {
    'title-decoration': ('FWindow_Title', 'Img_Deco_T_1',
                         'Sprite/Common_Deco/UT_Common_Deco_Popup_Top_L_Sprite'),
    'title-row': ('FWindow_Title_TitleListItem', 'Img_BG',
                  'Sprite/FWindow_Title/UT_FWindow_Title_Slot_Sprite'),
    'title-selected': ('FWindow_Title_TitleCategoryListItem', 'Img_Select_Line2',
                       'Texture/UIFX/UT_Common_Slot_Frame_FX'),
    'abyss-panel': ('FWindow_Abyss_Main', 'P_Img_BG', 'Texture/BG/UT_BG_Abyss_ContentBG_02'),
    'abyss-decoration': ('FWindow_Abyss_Main', 'Img_Deco_T_1',
                         'Sprite/FWindow_Abyss/UT_FWindow_Abyss_DecoL_Sprite'),
    'abyss-header': ('FWindow_RankingMain_SlotRankInfo', 'Img_RankBG',
                     'Sprite/FWindow_Ranking/UT_FWindow_Ranking_RankBG_Sprite'),
    'group-panel': ('FWindow_PartyDungeon', 'Img_BG', 'Texture/ETC/UT_PartyDungeon_List_BG'),
    'group-track': ('FWindow_PartyDungeon', 'Img_GaugeBG',
                    'Sprite/FWindow_PartyDungeon/UT_FWindow_PartyDungeon_Gague_BG_Sprite'),
    'group-header': ('FWindow_PartyDungeon', 'Img_Title1', 'Texture/ETC/UT_GradationH'),
}
ART = {
    'title': {
        'v5_tabpage': ('title-decoration', .35),
        'v5_static_bg': ('title-row', .68),
        'v5_static_bg4': ('title-row', .68),
        'v5_row_even': ('title-row', .54),
        'v5_row_odd': ('title-row', .34),
        'v5_item_mouseover': ('title-selected', .22),
        'v5_item_selected': ('title-selected', .34),
    },
    'abyss': {
        'v5_tabpage': ('abyss-decoration', .45),
        'v5_tabpage2': ('abyss-decoration', .45),
        'v5_static_bg4': ('abyss-panel', .34),
        'v5_row_even': ('abyss-panel', .40),
        'v5_row_odd': ('abyss-panel', .24),
        'v5_item_mouseover': ('abyss-header', .35),
        'v5_item_selected': ('abyss-header', .60),
        'v5_header_up': ('abyss-header', .50),
        'v5_header_over': ('abyss-header', .67),
        'v5_header_down': ('abyss-header', .35),
    },
    'group': {
        'v5_tabpage': ('group-panel', .54),
        'v5_static_bg4': ('group-panel', .58),
        'v5_row_even': ('group-track', .48),
        'v5_row_odd': ('group-track', .28),
        'v5_item_mouseover': ('group-header', .32),
        'v5_item_selected': ('group-header', .22),
        'v5_header_up': ('group-header', .56),
        'v5_header_over': ('group-header', .34),
        'v5_header_down': ('group-header', .68),
    },
}


def prefix(surface):
    return f'af_aion2_{surface}_'


def one(root, selector):
    nodes = root.findall(selector)
    if len(nodes) != 1:
        raise ValueError(f'Expected one native player panel control: {selector}')
    return nodes[0]


def rebind(widget, surface, name):
    if widget.get('preset') != name:
        raise ValueError(f"Native preset changed for {widget.get('name')}")
    widget.set('preset', prefix(surface) + name)


def patch_title(root):
    if (root.tag, root.get('type'), root.get('name')) != ('Dialog', 'dlg_player_info', 'player_info_dialog'):
        raise ValueError('Expected the native player title tab')
    tabs = one(root, "Widget[@name='tabsheet'][@type='tabsheet']")
    page = one(tabs, "Widget[@name='tabpage_title'][@type='tabpage']")
    for name, kind, preset in TITLE_CONTROLS:
        rebind(one(page, f"Widget[@name='{name}'][@type='{kind}']"), 'title', preset)
    for button, key in (('btn_change_title', 'TITLE_CHANGE'), ('btn_clear_title', 'TITLE_CLEAR')):
        action = one(page, f"Widget[@name='{button}'][@type='button']")
        if action.get('text') != 'STR_PLAYER_INFO_DIALOG__' + key:
            raise ValueError(f'Native title action label changed: {button}')
    rebind(page, 'title', 'v5_tabpage')


def bind_list(parent, surface, name, columns=None):
    data = one(parent, f"Widget[@name='{name}'][@type='listviewex']")
    count = len(data.findall('Column'))
    if count == 0 or columns is not None and count != columns:
        raise ValueError(f'Native list columns changed for {name}')
    rebind(data, surface, 'v5_listview_ex')


def patch_layout(payload):
    root = binary_xml(payload)
    identity = root.get('name'), root.get('type')
    if root.tag != 'Dialog':
        raise ValueError('Expected a native player panel')
    if identity == ('abyss_rank_dialog', 'dlg_abyss_rank'):
        tabs = one(root, "Widget[@name='tabsheet'][@type='tabsheet']")
        for page_name, list_name, preset in RANK_CONTROLS:
            page = one(tabs, f"Widget[@name='{page_name}'][@type='tabpage']")
            bind_list(page, 'abyss', list_name)
            rebind(page, 'abyss', preset)
    elif identity == ('party_match_dialog', 'dlg_party_match'):
        tabs = one(root, "Widget[@name='tabsheet'][@type='tabsheet']")
        for page_name, list_name, columns in GROUP_CONTROLS:
            page = one(tabs, f"Widget[@name='{page_name}'][@type='tabpage']")
            bind_list(page, 'group', list_name, columns)
            rebind(page, 'group', 'v5_tabpage')
    elif identity == ('indun_colltime_dialog', 'dlg_indun_cooltime'):
        for list_name, columns in COOLDOWN_CONTROLS:
            bind_list(root, 'group', list_name, columns)
    else:
        raise ValueError('Unexpected native player panel')
    return encode_binary_xml(root)


def add_skins(root):
    name = 'Aion2PlayerPanels'
    if root.tag != 'SkinLibrary' or root.find(f"Category[@name='{name}']") is not None:
        raise ValueError('Unexpected native skin library for title and Abyss rankings')
    category = ET.SubElement(root, 'Category', name=name)
    for surface, atlas in PLAYER_PANEL_ATLASES.items():
        namespace = prefix(surface)
        for skin in ART[surface]:
            node = deepcopy(one(root, f".//Skin[@name='{skin}']"))
            rect = tuple(map(int, node.attrib['src_image'].split(',')))
            if rect != SKINS[skin] or node.get('texture') != NATIVE_STOCK or node.get('type') != 'tiled':
                raise ValueError(f'Native atlas geometry changed for player panel skin {skin}')
            node.attrib.update(name=namespace + skin, texture='Textures/UI/' + atlas.name)
            category.append(node)
        used = set()
        for preset in PRESETS[surface]:
            node = deepcopy(one(root, f".//Preset[@name='{preset}']"))
            node.set('name', namespace + preset)
            for state in node.findall('SkinRef'):
                skin = state.get('name')
                if skin in ART[surface]:
                    state.set('name', namespace + skin)
                    used.add(skin)
            category.append(node)
        if used != ART[surface].keys():
            raise ValueError(f'Unused or missing native skin roles for {surface}')


def donor_inputs(compiled, full):
    from PIL import Image

    def asset(name):
        return f'Widget/FWindow/{name}.json'

    wanted = {asset(name) for name, _, _ in DONORS.values()}
    with gzip.open(compiled, 'rt', encoding='utf-8') as stream:
        trees = {row['asset']: row for row in map(json.loads, stream) if row['asset'] in wanted}
    images, provenance = {}, {}
    for role, (name, widget, resource) in DONORS.items():
        tree = trees[asset(name)]
        [definition] = [w for w in tree['widgets'] if w['name'] == widget]
        ref = '/Game/UI/Resource/' + resource
        if ref not in {value.rsplit('.', 1)[0] for value in definition['externalRefs']}:
            raise ValueError(f'Donor art changed for {name}/{widget}')
        folder = 'sprites' if resource.startswith('Sprite/') else 'donor-export/AION2/Content/UI'
        path = f'{folder}/Resource/{resource}.png'
        raw = (full / path).read_bytes()
        with Image.open(BytesIO(raw)) as image:
            rgba = image.convert('RGBA')
        tint_hex = None
        colour = definition.get('properties', {}).get('ColorAndOpacity')
        if isinstance(colour, dict) and colour.get('Hex'):
            candidate = colour['Hex'][-6:]
            if candidate.upper() != 'FFFFFF':
                tr, tg, tb = bytes.fromhex(candidate)
                r, g, b, a = rgba.split()
                rgba = Image.merge('RGBA', (
                    r.point(lambda v: round(v * tr / 255)),
                    g.point(lambda v: round(v * tg / 255)),
                    b.point(lambda v: round(v * tb / 255)),
                    a,
                ))
                tint_hex = candidate
        images[role] = rgba
        entry = {
            'tree': asset(name), 'treeSha256': tree['sha256'], 'widget': widget,
            'index': definition['index'], 'slot': definition['slot'],
            'source': path, 'sourceSha256': digest(raw),
        }
        if tint_hex is not None:
            entry['tint'] = tint_hex
        provenance[role] = entry
    return images, provenance


def render_atlas(data, art, images):
    from PIL import Image
    from dds import is_bgra32, replace_pixels

    if not is_bgra32(data):
        raise ValueError('Expected the stock BGRA texture format')
    with Image.open(BytesIO(data)) as image:
        atlas = image.convert('RGBA')
    if atlas.size != (1024, 512):
        raise ValueError('Native player panel atlas size changed')
    regions = {SKINS[skin]: rule for skin, rule in art.items()}
    for (x, y, w, h), (role, opacity) in regions.items():
        box = x, y, x+w, y+h
        old = atlas.crop(box)
        layer = images[role].resize((w, h), Image.Resampling.LANCZOS)
        layer.putalpha(layer.getchannel('A').point(lambda alpha: round(alpha * opacity)))
        result = Image.alpha_composite(old, layer)
        result.putalpha(old.getchannel('A'))
        atlas.paste(result, box)
    return replace_pixels(data, atlas)


def staged_files():
    return {name for atlas in PLAYER_PANEL_ATLASES.values() for _, name in atlas.files()}


def verify_inputs(archive, folder, manifest):
    expected = json.loads(PROVENANCE.read_bytes())['themes']
    stock = stock_theme_payloads(archive, folder, manifest)
    for surface, atlas in PLAYER_PANEL_ATLASES.items():
        for theme, name in atlas.files():
            hashes = expected[surface][theme]
            if (hashes['stock'] != digest(stock[theme])
                    or hashes['shared'] != digest((ASSETS / f'v5_hud_s2-{theme}.dds').read_bytes())
                    or hashes['donor'] != digest((ASSETS / name).read_bytes())):
                raise ValueError(f'Stale native {surface} texture adaptation for {theme}')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--client', type=Path, required=True)
    parser.add_argument('--compiled', type=Path, required=True)
    parser.add_argument('--donor', type=Path, required=True)
    args = parser.parse_args()
    images, evidence = donor_inputs(args.compiled, args.donor)
    folder = args.client / 'Mods/AetherfallUI'
    manifest = json.loads((folder / 'manifest.json').read_bytes())
    with read_pak(args.client / ARCHIVE) as archive:
        stock = stock_theme_payloads(archive, folder, manifest)
    themes = {}
    for surface, atlas in PLAYER_PANEL_ATLASES.items():
        result = {}
        for theme, name in atlas.files():
            data = (ASSETS / f'v5_hud_s2-{theme}.dds').read_bytes()
            alternate = render_atlas(data, ART[surface], images)
            if alternate == data:
                raise ValueError(f'Missing {surface} art pixels for {theme}')
            (ASSETS / name).write_bytes(alternate)
            result[theme] = {'stock': digest(stock[theme]), 'shared': digest(data),
                             'donor': digest(alternate)}
        themes[surface] = result
    PROVENANCE.write_text(json.dumps({'donor': evidence, 'themes': themes}, indent=2) + '\n', encoding='utf-8')


if __name__ == '__main__':
    main()
