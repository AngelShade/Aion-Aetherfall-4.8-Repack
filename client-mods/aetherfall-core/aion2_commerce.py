"""Adapt Aion 2 commerce art to the corresponding native desktop controls."""

import argparse
from dataclasses import dataclass
import gzip
import hashlib
import json
from pathlib import Path
from xml.etree import ElementTree as ET

from codec import encode_binary_xml


PREFIX = 'af_aion2_commerce_'
ATLAS = 'Textures/UI/AetherfallAion2/commerce/commerce'
REGIONS = {
    'side': (0, 0, 250, 8),
    'divider': (0, 10, 250, 8),
    'shop_rule': (0, 20, 250, 8),
    'count': (0, 30, 110, 25),
    'crest': (114, 30, 24, 26),
    'broker': (142, 30, 26, 26),
    'mail_bullet': (170, 30, 12, 12),
}


@dataclass(frozen=True)
class Art:
    parent: str
    name: str
    skin: str
    frame: tuple
    anchor: str = ''

    @property
    def path(self):
        name = PREFIX + self.name
        # The stock broker page and image have no name. Find the unique
        # addon name there so generated native children cannot shift lookup.
        if not self.parent or '#' in self.parent:
            return name
        return f'{self.parent}/{name}'


# The legacy native shops keep their original tabs and list controls. Panels
# receive art in their open gutters, and the tab crests sit past the tab buttons.
MAIL_LIST = Art('tabsheet/page_list', 'mail_list_line', 'divider', (3, 4, 394, 2))
LETTER = (
    Art('', 'letter_sender', 'mail_bullet', (1, 19, 7, 7)),
    Art('', 'letter_subject', 'mail_bullet', (1, 47, 7, 7)),
    Art('', 'letter_body', 'mail_bullet', (1, 75, 7, 7)),
    Art('', 'letter_attachments', 'mail_bullet', (1, 418, 7, 7)),
    Art('', 'letter_body_top', 'divider', (8, 64, 383, 2)),
    Art('', 'letter_body_bottom', 'divider', (8, 341, 383, 2)),
    Art('', 'letter_actions', 'divider', (8, 449, 383, 3)),
)
OWNERS = {
    27: ('inventory_dialog', 'dlg_inventory', (
        Art('bottom', 'inventory_divider', 'side', (5, 30, 546, 6)),
        Art('bottom', 'inventory_count', 'count', (55, 37, 110, 25)),
    )),
    28: ('inventory_attach_dialog', 'dlg_inventory_attach', (
        Art('bottom', 'inventory_attach_count', 'count', (53, 2, 66, 25)),
    )),
    181: ('trade_dialog', 'dlg_trade', (
        Art('', 'shop_rule', 'shop_rule', (5, 553, 390, 3), 'bottom'),
    )),
    187: ('vendor_dialog', 'dlg_vendor', (
        Art('', 'broker_crest', 'broker', (688, 1, 26, 22)),
        Art('vendor_tab_frame/#2/#1', 'broker_line', 'divider', (0, 0, None, 3)),
    )),
    235: ('mailbox_dialog', 'dlg_mailbox', (
        Art('', 'mail_crest', 'crest', (354, 2, 22, 23)),
        MAIL_LIST,
        Art('tabsheet/page_write', 'mail_write_line', 'divider', (3, 289, 394, 3)),
        Art('tabsheet/page_goods', 'mail_goods_line', 'divider', (3, 4, 394, 2)),
    )),
    236: ('letter_dialog', 'dlg_letter', LETTER),
    239: ('inventory_other_dialog', 'dlg_inventory_other', (
        Art('bottom', 'inventory_other_count', 'count', (55, 3, 66, 25)),
    )),
    244: ('mailbox_other_dialog', 'dlg_mailbox_other', (
        Art('', 'mail_crest', 'crest', (354, 2, 22, 23)),
        MAIL_LIST,
    )),
    245: ('letter_other_dialog', 'dlg_letter_other', LETTER),
    247: ('warehouse_dialog', 'dlg_warehouse', (
        Art('personal_container', 'storage_crest', 'crest', (517, 0, 24, 26)),
        Art('guild_container', 'storage_guild_crest', 'crest', (517, 0, 24, 26)),
        Art('personal_container', 'storage_personal_line', 'side', (15, 55, 560, 3)),
        Art('personal_container/account_container', 'storage_account_line', 'side', (15, 55, 560, 4)),
    )),
}
NAMES = {name: (kind, entries) for name, kind, entries in OWNERS.values()}
WINDOWS = {
    id: (name, tuple(art.path for art in entries))
    for id, (name, _, entries) in OWNERS.items()
}
PARENT_TYPES = {
    'bottom': 'container',
    'vendor_tab_frame': 'tabsheet',
    'vendor_tab_frame/#2': 'tabpage',
    'vendor_tab_frame/#2/#1': 'image',
    'tabsheet': 'tabsheet',
    'tabsheet/page_list': 'tabpage',
    'tabsheet/page_write': 'tabpage',
    'tabsheet/page_goods': 'tabpage',
    'personal_container': 'container',
    'guild_container': 'container',
    'personal_container/account_container': 'container',
}
LETTER_CONTROLS = {
    'letter_sender': ('static', 'v5_staticbox'),
    'letter_title': ('static', 'v5_staticbox'),
    'letter_content': ('static', 'v5_staticbox'),
    'letter_money': ('static', 'v5_staticbox'),
    'btn_read': ('button', 'v5_button'),
}
GUARDS = {
    'inventory_dialog': {
        'inv_container/inv_scrollable/inv0/list0': ('listview', 'v5_listview'),
        'bottom/slot_count': ('static', None),
        'bottom/inventory_search': ('editbox', 'v5_editbox'),
    },
    'inventory_attach_dialog': {
        'inv_tabsheet/#2/list0': ('listview', 'v5_listview'),
        'bottom/slot_count': ('static', None),
    },
    'inventory_other_dialog': {
        'inv0/list0': ('listview', 'v5_listview'),
        'bottom/slot_count': ('static', None),
    },
    'letter_dialog': {
        **LETTER_CONTROLS,
        'letter_item': ('listview', 'v5_listview_single'),
        'btn_takeall': ('button', 'v5_button'),
        'btn_reply': ('button', 'v5_button'),
    },
    'letter_other_dialog': {
        **LETTER_CONTROLS,
        'letter_item': ('listview', 'v5_listview_single2'),
    },
    'trade_dialog': {
        'main_tab_sheet/main_tab': ('tab', 'v5_tab'),
        'main_tab_sheet/buy_kina_page/item_list': ('listview', 'v5_listview_frame'),
        'sell_junk': ('button', 'v5_button'),
    },
    'vendor_dialog': {
        'vendor_tab_frame/vendor_tab': ('tab', 'v5_tab'),
        'vendor_tab_frame/#2/#1': ('image', 'v5_staticbox'),
        'vendor_tab_frame/#2/search_ctn/search_edit': ('editbox', 'v5_editbox'),
    },
    'mailbox_dialog': {
        'tabsheet/#1/mb_tab_goods': ('tabbutton', 'v5_tabbutton'),
        'tabsheet/page_list/mail_list': ('listview', 'v5_listview_sel_frame'),
        'tabsheet/page_write/input_content': ('editbox', 'v5_editbox'),
    },
    'mailbox_other_dialog': {
        'tabsheet/#1/mb_tab_list': ('tabbutton', 'v5_tabbutton'),
        'tabsheet/page_list/mail_list': ('listview', 'v5_listview_sel_frame'),
    },
    'warehouse_dialog': {
        'personal_container/personal_warehouse': ('listview', 'v5_listview_frame'),
        'personal_container/account_container/account_warehouse': ('listview', 'v5_listview_frame'),
        'guild_container/guild_warehouse': ('listview', 'v5_listview_frame'),
    },
}


def find_path(root, path):
    parent = root
    for part in path.split('/') if path else ():
        if part.startswith('#'):
            children = parent.findall('Widget')
            index = int(part[1:]) - 1
            matches = children[index:index+1]
        else:
            matches = parent.findall(f"Widget[@name='{part}']")
        if len(matches) != 1:
            raise ValueError(f'Unexpected native owner {root.get("name")}:{path}')
        parent = matches[0]
    return parent


def rect(widget):
    return tuple(map(int, widget.attrib['frame'].split(',')))


def patch_layout(root):
    name = root.get('name')
    if root.tag != 'Dialog' or name not in NAMES:
        raise ValueError('Unexpected native commerce layout')
    kind, entries = NAMES[name]
    if root.get('type') != kind or any(
        node.get('name', '').startswith(PREFIX) for node in root.iter('Widget')
    ):
        raise ValueError(f'Unexpected layout or duplicate donor art for {name}')
    for path, expected in GUARDS[name].items():
        widget = find_path(root, path)
        if (widget.get('type'), widget.get('preset')) != expected:
            raise ValueError(f'Native commerce control changed for {name}:{path}')

    for art in entries:
        parent = find_path(root, art.parent)
        if art.parent and parent.get('type') != PARENT_TYPES[art.parent]:
            raise ValueError(f'Native commerce art host changed for {name}:{art.parent}')
        _, _, host_width, host_height = rect(parent)
        x, y, width, height = art.frame
        if width is None:
            width = host_width
        if not (0 <= x < x + width <= host_width and 0 <= y < y + height <= host_height):
            raise ValueError(f'Donor art exceeds native host for {name}:{art.path}')
        widget = ET.SubElement(parent, 'Widget', name=PREFIX + art.name, type='image',
                               frame=f'{x},{y},{width},{height}', flag='not_active;not_visible')
        if art.anchor:
            widget.set('v_pos_align', art.anchor)
        ET.SubElement(widget, 'Skin', name=PREFIX + art.skin, state='0')
    return encode_binary_xml(root)


def add_skins(root):
    category = 'Aion2Commerce'
    if root.tag != 'SkinLibrary' or root.find(f"Category[@name='{category}']") is not None:
        raise ValueError('Unexpected native skin library for Aion 2 commerce')
    skins = ET.SubElement(root, 'Category', name=category)
    for name, rectangle in REGIONS.items():
        ET.SubElement(skins, 'Skin', name=PREFIX + name, type='single', texture=ATLAS,
                      src_image=','.join(map(str, rectangle)))


COMMON = 'Resource/Sprite/Common/'
TABLINE = 'Resource/Texture/ETC/UT_GradationBH'
STORAGE_BG = COMMON + 'UT_Common_SideBG_Sprite'
F_WINDOW = 'Widget/FWindow/'
DONORS = {
    'inventory_side': ('Widget/Popup/Popup_Inventory.json', 'Img_Gradation', 'Brush', STORAGE_BG, 0),
    'storage_side': (F_WINDOW + 'FWindow_Storage.json', 'Img_GradationR', 'Brush', STORAGE_BG, 0),
    'mail_line': (F_WINDOW + 'FWindow_Post.json', 'Img_TabLine', 'Brush', TABLINE, 0),
    'broker_line': (F_WINDOW + 'FWindow_Trade.json', 'Img_TabLine', 'Brush', TABLINE, 0),
    'shop_rule': (F_WINDOW + 'FWindow_NPCShop.json', 'Img_Line', 'Brush',
                  COMMON + 'UT_Common_ItemTooltip_Line_Sprite', 1),
    'count': ('Widget/Common/Common_Inventory.json', 'Bord_Count', 'Background',
              COMMON + 'UT_Common_InvenCount_BG_Sprite', 0),
    'crest': ('Widget/Common/Common_GNB.json', 'Img_Deco', 'Brush',
              COMMON + 'UT_Common_GNB_Deco_Sprite', 0),
    'mail_bullet': (F_WINDOW + 'FWindow_Post_Read.json', 'Img_Bullet_01', 'Brush',
                    COMMON + 'UT_Common_Icon_Bullet_Popup_Sprite', 0),
    'broker': (F_WINDOW + 'FWindow_Trade.json', 'P_Img_Icon', 'Brush',
               'Resource/Sprite/FWindow_Trade/UT_FWindow_Trade_Icon_TitleServer_Sprite', 1),
}


def donor_sources(compiled, full):
    with gzip.open(compiled, 'rt', encoding='utf-8') as stream:
        assets = {record[0] for record in DONORS.values()}
        trees = {tree['asset']: tree for tree in map(json.loads, stream) if tree['asset'] in assets}
    sources = {}
    for key, (asset, widget, prop, resource, export) in DONORS.items():
        tree = trees[asset]
        [node] = [node for node in tree['widgets'] if node['name'] == widget]
        brush = node['properties'][prop]
        if brush['ResourceObject']['ObjectPath'] != f'/Game/UI/{resource}.{export}':
            raise ValueError(f'Aion 2 donor changed for {asset}:{widget}')
        folder = 'sprites' if '/Sprite/' in resource else 'donor-export/AION2/Content/UI'
        file = f'{folder}/{resource}.png'
        sources[key] = dict(asset=asset, assetSha256=tree['sha256'], widget=widget,
                            index=node['index'], slot=node['slot'], resource=file,
                            sha256=hashlib.sha256((full / file).read_bytes()).hexdigest())
    return sources


def write_art(compiled, donor, target):
    from PIL import Image, ImageOps
    from options_skin import dds

    sources = donor_sources(compiled, donor)

    def source(key):
        with Image.open(donor / sources[key]['resource']) as image:
            return image.convert('RGBA')

    def render(key, size):
        return source(key).resize(size, Image.Resampling.LANCZOS)

    def opacity(image, factor):
        image.putalpha(image.getchannel('A').point(lambda value: round(value * factor)))
        return image

    art = {}
    side = render('inventory_side', (125, 8))
    art['side'] = Image.new('RGBA', (250, 8))
    art['side'].paste(side, (0, 0))
    art['side'].paste(ImageOps.mirror(side), (125, 0))
    # The light rule remains visible against both dark variants of the native shell.
    art['side'].alpha_composite(opacity(render('mail_line', (250, 2)), 0.25), (0, 5))
    art['divider'] = opacity(render('mail_line', (250, 8)), 0.28)
    art['shop_rule'] = opacity(render('shop_rule', (250, 8)), 0.50)

    # The native text paints first, so the donor rim leaves the full digit
    # area transparent. Its gold ends stay at the donor's natural aspect.
    count = source('count')
    rim = Image.new('RGBA', (110, 25))
    rim.paste(count.crop((0, 0, 20, 30)).resize((17, 25), Image.Resampling.LANCZOS), (0, 0))
    rim.paste(count.crop((20, 0, 50, 30)).resize((76, 25), Image.Resampling.LANCZOS), (17, 0))
    rim.paste(count.crop((50, 0, 70, 30)).resize((17, 25), Image.Resampling.LANCZOS), (93, 0))
    alpha = rim.getchannel('A')
    alpha.paste(0, (0, 2, 109, 22))
    rim.putalpha(alpha)
    art['count'] = rim

    for key in ('crest', 'broker', 'mail_bullet'):
        _, _, width, height = REGIONS[key]
        rgba = source(key)
        icon = ImageOps.contain(rgba.crop(rgba.getbbox()), (width - 2, height - 2),
                                Image.Resampling.LANCZOS)
        art[key] = Image.new('RGBA', (width, height))
        art[key].paste(icon, ((width - icon.width) // 2, (height - icon.height) // 2))
    # Read mail uses this tint in the donor brush; keep the exported sprite alpha.
    bullet_alpha = art['mail_bullet'].getchannel('A')
    art['mail_bullet'] = Image.new('RGBA', art['mail_bullet'].size, '#9df7ff')
    art['mail_bullet'].putalpha(bullet_alpha)

    atlas = Image.new('RGBA', (256, 64))
    for name, (x, y, width, height) in REGIONS.items():
        if art[name].size != (width, height):
            raise ValueError(f'Unexpected atlas art dimensions for {name}')
        atlas.paste(art[name], (x, y))

    target.mkdir(parents=True, exist_ok=True)
    data = dds(*atlas.size, lambda x, y: atlas.getpixel((x, y)))
    (target / 'commerce.dds').write_bytes(data)
    (target / 'provenance.json').write_text(json.dumps({
        'source': sources, 'assets': {'commerce.dds': hashlib.sha256(data).hexdigest()},
        'windows': WINDOWS, 'regions': REGIONS,
    }, indent=2) + '\n', encoding='utf-8')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--compiled', type=Path, required=True)
    parser.add_argument('--donor', type=Path, required=True)
    args = parser.parse_args()
    write_art(args.compiled, args.donor, Path(__file__).resolve().parent / 'assets/aion2/commerce')


if __name__ == '__main__':
    main()
