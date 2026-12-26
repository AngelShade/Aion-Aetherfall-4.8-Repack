"""Standalone interactive [F] interact prompt dialog (AFHInteract).

With expanded plugin dialog slots (plugin_dialogs.h, 65 slots), AFHInteract owns its own
dialog cleanly so UnitFrames canvas visibility never collides with it, and clicking the
pill triggers AFCore.TriggerInteract() directly via AFHFInteractBtn.

Baked DDS assets live in art/action-interact/ (matching the Event Assistant's painted
slate-navy and brushed champagne-gold Aetherfall UI style). `assets()` reads only the
baked DDS files so client preparation needs no image library.
"""
from pathlib import Path
import re
import xml.etree.ElementTree as E

ART = Path(__file__).resolve().parents[1] / 'art' / 'action-interact'
PREFIX = 'Textures/UI/AetherfallInteract'
NAME = 'AFHFInteract'
DIALOG = 'AFHInteract'
SIZES = {
    'panel-l': (48, 80),
    'panel-m': (64, 80),
    'panel-r': (48, 80),
    'keycap': (64, 64),
    'sep': (8, 48),
    'hit': (4, 4),
}
# Declaration order is drawing order: invisible clickable button underneath, then 3-slice painted panel, keycap, separator, and text.
IMAGES = ('PanelL', 'PanelM', 'PanelR', 'KeyBG', 'Sep')
TEXTS = (('Key', 'center'), ('Verb', 'left'), ('Name', 'left'))


def dialog():
    """Standalone interactive [F] interact prompt dialog (AFHInteract). Starts hidden."""
    root = E.Element('Dialog', name=DIALOG, frame='0,0,228,38', flag='transparent;not_visible;not_movable')
    btn = E.SubElement(root, 'Widget', type='button', style='pushbutton', name=NAME + 'Btn',
                       frame='0,0,1,1', font='ui_default', flag='not_visible')
    E.SubElement(E.SubElement(btn, 'Scripts'), 'OnClick').text = 'AFUI_InteractClick();'
    for part in IMAGES:
        E.SubElement(root, 'Widget', type='image', name=NAME + part,
                     frame='0,0,1,1', flag='not_active;not_visible')
    for part, align in TEXTS:
        E.SubElement(root, 'Widget', type='static', name=NAME + part,
                     frame='0,0,1,1', font='ui_default', HAlign=align, scroll_type='invisible',
                     flag='not_active;not_visible;truncate;not_multiline;not_wordwrap')
    return root


def widgets(parent=None):
    """Retained compatibility shim: AFHInteract is now its own standalone dialog (no AFHFrames children)."""
    if parent is not None:
        return parent
    return []


def update_xml(payload):
    """Reconcile standalone AFHInteract (stripping any legacy AFHFInteract* inside AFHFrames) and Screen.widget_cnt."""
    if payload.count(b'</Screen>') != 1:
        raise ValueError('Unexpected HUD XML for the interact prompt')
    updated = re.sub(rb'\s*<Widget\s+[^>]*\bname=["\']' + NAME.encode() + rb'[A-Za-z]+["\'][^>]*/>', b'', payload)
    pattern = rb'<Dialog\s+[^>]*\bname=["\']' + DIALOG.encode() + rb'["\'][^>]*?(?:/\s*>|>.*?</Dialog>)'
    matches = list(re.finditer(pattern, updated, re.S))
    if len(matches) > 1:
        raise ValueError('Duplicate AFHInteract dialog in HUD XML')
    replacement = E.tostring(dialog(), encoding='utf-8')
    if matches:
        updated = re.sub(pattern, lambda _: replacement, updated, count=1, flags=re.S)
    else:
        updated = updated.replace(b'</Screen>', replacement + b'\n</Screen>')
    total = sum(1 for node in E.fromstring(updated).iter() if node.tag in ('Dialog', 'Widget'))
    if not re.search(rb'<Screen\b[^>]*\bwidget_cnt=["\']\d+["\']', updated):
        raise ValueError('HUD XML has no widget count')
    return re.sub(rb'(<Screen\b[^>]*\bwidget_cnt=)["\']\d+["\']',
                  lambda match: match[1] + b'"' + str(total).encode() + b'"', updated, count=1)


def assets():
    result = {}
    for name, (width, height) in SIZES.items():
        data = (ART / f'{name}.dds').read_bytes()
        if len(data) != 128 + width * height * 4 or data[:4] != b'DDS ':
            raise ValueError('Unexpected baked interact texture: ' + name)
        result[f'{PREFIX}/{name}.dds'] = data
    return result


def bake():
    import sys
    from PIL import Image
    sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
    from options_skin import dds
    for name, (width, height) in SIZES.items():
        if name == 'hit':
            (ART / f'{name}.dds').write_bytes(dds(width, height, lambda x, y: (0, 0, 0, 0)))
            print('baked', name, (width, height))
            continue
        source = Image.open(ART / f'{name}.png').convert('RGBA')
        if source.size != (width, height):
            source = source.convert('RGBa').resize((width, height), Image.LANCZOS).convert('RGBA')
        pixels = source.load()
        (ART / f'{name}.dds').write_bytes(dds(width, height, lambda x, y: pixels[x, y]))
        print('baked', name, source.size)


if __name__ == '__main__':
    bake()
