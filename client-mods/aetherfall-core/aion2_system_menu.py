"""Bind Aion 2 system-menu symbols to the native labeled actions."""

from pathlib import Path
from xml.etree import ElementTree as ET


DIALOG = 'system_menu_dialog'
DIALOG_ID = 31
ART = 'Textures/UI/AetherfallAion2/desktop/system-menu'
SPRITE_PREFIX = 'Resource/Sprite/HUD/UT_HUD_Btn_SystemMenu_'
ACTIONS = (
    ('quit_game', 'Power', 'QUIT_GAME'),
    ('logout', 'Logout', 'LOGOUT'),
    ('goto_select', 'CharSelect', 'GOTO_SELECT'),
    ('option', 'Setting', 'OPTION'),
)
CELL = 32
ICON = 16


def icon_name(action):
    return f'af_aion2_system_{action}_icon'


def add_skins(category):
    for row, (action, _, _) in enumerate(ACTIONS):
        ET.SubElement(category, 'Skin', name=icon_name(action), type='single',
                      texture=ART, src_image=f'0,{row * CELL},{CELL},{CELL}')


def add_widgets(root):
    if root.get('type') != 'dlg_system_menu':
        raise ValueError('Native system menu changed class')
    for action, _, label in ACTIONS:
        [button] = root.findall(f"Widget[@name='{action}'][@type='button']")
        if button.get('text') != 'STR_SYSTEM_MENU_DIALOG__' + label:
            raise ValueError(f'Native system menu changed action {action}')
        x, y, _, height = map(int, button.attrib['frame'].split(','))
        left = x - ICON - 7
        if left < 0 or height < ICON:
            raise ValueError(f'Native system menu lacks an icon margin for {action}')
        name = icon_name(action)
        widget = ET.SubElement(root, 'Widget', name=name, type='image',
                               frame=f'{left},{y + (height - ICON) // 2},{ICON},{ICON}',
                               flag='not_active;not_visible')
        ET.SubElement(widget, 'Skin', name=name, state='0')


def generate(donor, target):
    from PIL import Image, ImageOps
    from options_skin import dds

    atlas = Image.new('RGBA', (CELL, len(ACTIONS) * CELL))
    files = []
    for row, (action, icon, label) in enumerate(ACTIONS):
        file = SPRITE_PREFIX + icon + '_Sprite.png'
        sprite = donor/'sprites'/file
        with Image.open(sprite) as source:
            image = source.convert('RGBA')
        image = image.crop(image.getchannel('A').getbbox())
        image = ImageOps.contain(image, (CELL - 4, CELL - 4), Image.Resampling.LANCZOS)
        atlas.alpha_composite(image, ((CELL-image.width)//2, row*CELL+(CELL-image.height)//2))
        files.append((action, label, file, sprite))
    texture = Path(target)/'system-menu.dds'
    texture.write_bytes(dds(*atlas.size, lambda x, y: atlas.getpixel((x, y))))
    return texture, files

