"""Add a passive donor rim to native quick slots."""

from xml.etree import ElementTree as ET

from codec import binary_xml, encode_binary_xml


BARS = tuple(f'quickbar_dialog_{name}.xml' for name in ('alt', 'ctrl', 'extra', 'sep'))
LAYOUTS = {
    'Data/ui/game/game.pak': BARS,
    'Data/ui/game_hud_s1/game_hud_s1.pak': ('quickbar_dialog.xml',),
    'Data/ui/game_hud_s2/game_hud_s2.pak': ('quickbar_dialog.xml',),
    'L10N/enu/data/data.pak': (
        *(f'ui/game/{name}' for name in BARS),
        'ui/game_hud_s1/quickbar_dialog.xml',
        'ui/game_hud_s2/quickbar_dialog.xml',
    ),
}
RIM_SKIN = 'af_aion2_quickslot_rim'


def patch_layout(payload):
    root = binary_xml(payload)
    if not (root.tag == 'Dialog' and root.attrib['name'].startswith('quickbar_dialog')):
        raise ValueError('Expected a native quickbar dialog')
    candidates = [(container, [node for node in container.findall("Widget[@type='itemview']")
                              if node.get('name', '').startswith('shortcut')])
                  for container in root.findall("Widget[@type='container']")]
    groups = [(container, slots) for container, slots in candidates if slots]
    if len(groups) != 1:
        raise ValueError('Expected a single native shortcut itemview group')
    container, slots = groups[0]
    expected = {f'shortcut{index}' for index in range(1, 13)}
    if len(slots) != len(expected) or {node.get('name') for node in slots} != expected:
        raise ValueError('Expected exactly twelve native quick slots')
    if any(node.get('name', '').startswith('bg_aion2shortcut') for node in container):
        raise ValueError('Quick slot artwork already present')
    for slot in slots:
        image = ET.SubElement(container, 'Widget', type='image',
                              name='bg_aion2' + slot.attrib['name'], frame=slot.attrib['frame'],
                              flag='not_active;not_visible')
        ET.SubElement(image, 'Skin', name=RIM_SKIN)
    return encode_binary_xml(root)


def add_skins(root):
    category = root.find(".//Category[@name='hud']")
    if root.tag != 'SkinLibrary' or category is None or root.find(f".//Skin[@name='{RIM_SKIN}']") is not None:
        raise ValueError('Expected the installed HUD skin library without the donor rim')
    ET.SubElement(category, 'Skin', name=RIM_SKIN, type='single',
                  texture='Textures/UI/AetherfallAion2/actionbars/quickslot-rim', src_image='0,0,64,64')
