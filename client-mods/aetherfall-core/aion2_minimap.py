"""Alternate decoration for the native 4.8 radar canvas."""

from xml.etree import ElementTree as ET

from codec import binary_xml, encode_binary_xml


LAYOUTS = {
    'Data/ui/game_hud_s1/game_hud_s1.pak': ('radar_dialog.xml',),
    'Data/ui/game_hud_s2/game_hud_s2.pak': ('radar_dialog.xml',),
    'L10N/enu/data/data.pak': ('ui/game_hud_s1/radar_dialog.xml', 'ui/game_hud_s2/radar_dialog.xml'),
}
STOCK_WIDGET = 'af_minimap_border'
STOCK_SKIN = 'v5_hud_radar_wnd'
FRAME_WIDGET = 'af_minimap_aion2_border'
FRAME_SKIN = 'af_aion2_minimap_frame'
FRAME_TEXTURE = 'Textures/UI/AetherfallAion2/minimap/radar-frame'


def patch_layout(payload):
    """Retain native widget ordinals, map surfaces and zoom event bindings."""
    root = binary_xml(payload)
    borders = root.findall(f"Widget[@name='{STOCK_WIDGET}']")
    if root.get('name') != 'radar_dialog' or root.get('type') != 'dlg_radar' or len(borders) != 1:
        raise ValueError('Expected the Aetherfall radar layout')
    stock = borders[0]
    if (stock.get('type') != 'image' or stock.get('flag') != 'not_active'
            or [skin.get('name') for skin in stock.findall('Skin')] != [STOCK_SKIN]):
        raise ValueError('Unrecognized native minimap frame')
    if root.find(f".//Widget[@name='{FRAME_WIDGET}']") is not None:
        raise ValueError('Aion 2 minimap frame already present')
    alternate = ET.SubElement(
        root, 'Widget', name=FRAME_WIDGET, type='image', frame=stock.attrib['frame'],
        flag='not_active;not_visible',
    )
    ET.SubElement(alternate, 'Skin', name=FRAME_SKIN)
    return encode_binary_xml(root)


def add_skins(root):
    """Use the installed radar skin's native five-pixel margins and a clear centre."""
    category = root.find(".//Category[@name='hud']")
    if root.tag != 'SkinLibrary' or category is None:
        raise ValueError('Expected a native HUD skin library')
    stock = category.findall(f"Skin[@name='{STOCK_SKIN}']")
    if len(stock) != 1 or stock[0].get('type') != 'tiled':
        raise ValueError('Unrecognized native radar skin')
    if root.find(f".//Skin[@name='{FRAME_SKIN}']") is not None:
        raise ValueError('Aion 2 radar skin already present')

    attributes = dict(stock[0].attrib)
    attributes.update(name=FRAME_SKIN, texture=FRAME_TEXTURE, src_image='0,0,16,16')
    columns = (('left', 0, 5, 5), ('middle', 5, 6, 0), ('right', 11, 5, 5))
    rows = (('top', 0, 5, 5), ('middle', 5, 6, 0), ('bottom', 11, 5, 5))
    for horizontal, x, width, border_width in columns:
        for vertical, y, height, border_height in rows:
            part = horizontal + '_' + vertical
            if attributes.get('size_' + part) != f'{border_width},{border_height}':
                raise ValueError('Native radar skin margins changed')
            attributes['src_' + part] = f'{x},{y},{width},{height}'
    ET.SubElement(category, 'Skin', attributes)
