"""Add optional Aion 2 icons to native title and attendance actions."""

from pathlib import Path
from xml.etree import ElementTree as ET


ART = 'Textures/UI/AetherfallAion2/desktop/character-panels'
CELL = 32
SIZE = 16
ICONS = {
    'player_info_dialog': {
        'id': 30,
        'type': 'dlg_player_info',
        'name': 'af_aion2_title_apply_icon',
        'host': 'tabsheet/tabpage_title',
        'target': 'btn_change_title',
        'target_type': 'button',
        'sprite': 'FWindow_Title/UT_FWindow_Title_Icon_Apply_Sprite.png',
    },
    'login_event_dialog': {
        'id': 426,
        'type': 'dlg_login_event',
        'name': 'af_aion2_attendance_icon',
        'host': 'tabsheet/page_continue',
        'target': 'title',
        'target_type': 'static',
        'sprite': 'Common/UT_Common_Icon_Schedule_Sprite.png',
    },
}
WINDOWS = {row['id']: (layout, (row['name'],)) for layout, row in ICONS.items()}


def add_widgets(root):
    spec = ICONS[root.attrib['name']]
    if root.get('type') != spec['type']:
        raise ValueError('Native character panel changed class')
    host = root
    for part in spec['host'].split('/'):
        [host] = host.findall(f"Widget[@name='{part}']")
    [target] = host.findall(
        f"Widget[@name='{spec['target']}'][@type='{spec['target_type']}']"
    )
    x, y, _, height = map(int, target.attrib['frame'].split(','))
    left = x - SIZE - 7
    if left < 0 or height < SIZE:
        raise ValueError('Native character panel has no room for the icon')
    name = spec['name']
    widget = ET.SubElement(host, 'Widget', name=name, type='image',
                           frame=f'{left},{y + (height - SIZE) // 2},{SIZE},{SIZE}',
                           flag='not_active;not_visible')
    ET.SubElement(widget, 'Skin', name=name, state='0')


def add_skins(category):
    for row, spec in enumerate(ICONS.values()):
        ET.SubElement(category, 'Skin', name=spec['name'], type='single',
                      texture=ART, src_image=f'0,{row * CELL},{CELL},{CELL}')


def generate(donor, target):
    from PIL import Image, ImageOps
    from options_skin import dds

    atlas = Image.new('RGBA', (CELL, len(ICONS) * CELL))
    sources = []
    for row, spec in enumerate(ICONS.values()):
        file = 'Resource/Sprite/' + spec['sprite']
        sprite = donor/'sprites'/file
        with Image.open(sprite) as source:
            image = source.convert('RGBA')
        image = image.crop(image.getchannel('A').getbbox())
        image = ImageOps.contain(image, (CELL - 4, CELL - 4), Image.Resampling.LANCZOS)
        atlas.alpha_composite(image, ((CELL-image.width)//2, row*CELL+(CELL-image.height)//2))
        sources.append((spec['name'], file, sprite))
    texture = Path(target)/'character-panels.dds'
    texture.write_bytes(dds(*atlas.size, lambda x, y: atlas.getpixel((x, y))))
    return texture, sources

