"""Generate UTF-16 Enhance.xml for the sculpted 780x585 floating Enhancement Altar.

Zero stock v5_dialog2 chrome, zero duplicate [X] buttons, NOT full screen:
  - Uses our custom 3D-lit obsidian & forged bronze-gold `altar_bg.dds`.
  - Artwork anchors are measured on the final 780x585 background.
  - Stone and supplement sockets have independent anchors in the painted plate.
  - Every static widget omits initial `text` and sets `scroll_type="invisible"` so
    Game.dll never spawns orphaned scrollbar arrows.
"""
from pathlib import Path
import xml.etree.ElementTree as ET

HERE = Path(__file__).resolve().parent
GEAR_CENTER = (515, 292)
STONE_CENTER = (402, 412)
SUPPLEMENT_CENTER = (632, 420)
EFFECT_SIZE = 384
EFFECT_ORIGIN = tuple(axis - EFFECT_SIZE // 2 for axis in GEAR_CENTER)

def centered(center, side):
    return center[0] - side // 2, center[1] - side // 2, side, side


def build_xml() -> bytes:
    root = ET.Element('Screen')
    dlg = ET.SubElement(root, 'Dialog', {
        'name': 'PrivateEnhance',
        'frame': '180,100,780,585',
        'close_offset': '4000,4000',
        'flag': 'not_visible',
        'title_height': '0',
    })
    scripts = ET.SubElement(dlg, 'Scripts')
    ET.SubElement(scripts, 'OnLoad').text = 'EnhanceNative_OnLoad();'
    ET.SubElement(scripts, 'OnEvent').text = 'EnhanceNative_OnEvent(event, ...);'

    def edit(name):
        return ET.SubElement(dlg, 'Widget', {
            'type': 'editbox', 'name': name, 'frame': '0,0,1,1',
            'font': 'ui_default', 'flag': 'not_visible',
        })

    def img(name, x, y, w, h, flag='not_active'):
        return ET.SubElement(dlg, 'Widget', {
            'type': 'image', 'name': name, 'frame': f'{x},{y},{w},{h}', 'flag': flag,
        })

    def lbl(name, x, y, w, h, font='ui_default', align=None, valign='middle', multiline=False, extra_flag=None):
        fl = 'not_active;multiline;wordwrap' if multiline else 'not_active;truncate;not_multiline;not_wordwrap'
        if extra_flag:
            fl = fl + ';' + extra_flag
        attrs = {
            'type': 'static', 'name': name, 'frame': f'{x},{y},{w},{h}',
            'font': font, 'flag': fl, 'scroll_type': 'invisible',
        }
        if align:
            attrs['HAlign'] = align
        if valign:
            attrs['VAlign'] = valign
        return ET.SubElement(dlg, 'Widget', attrs)

    def btn(name, x, y, w, h, text='', click='EnhanceNative_Click(this.name);', font='ui_default', align='center', extra_flag=None):
        attrs = {
            'type': 'button', 'style': 'pushbutton', 'name': name,
            'frame': f'{x},{y},{w},{h}', 'font': font,
        }
        if text:
            attrs['text'] = text
        if align:
            attrs['HAlign'] = align
        if extra_flag:
            attrs['flag'] = extra_flag
        el = ET.SubElement(dlg, 'Widget', attrs)
        sc = ET.SubElement(el, 'Scripts')
        ET.SubElement(sc, 'OnClick').text = click
        return el

    # Hidden IPC channels (16-channel chunked WinHTTP bridge)
    for nm in ('EnhanceNativeTx', 'EnhanceNativeMeta', 'EnhanceNativeHover', 'EnhanceNativeIcons', 'EnhanceNativeSound'):
        edit(nm)
    for i in range(16):
        edit('EnhanceNativeRx' if i == 0 else f'EnhanceNativeRx{i}')

    # 1. Sculpted obsidian & bronze-gold altar base plate
    img('ENAltarBg', 0, 0, 780, 585)

    # 2. Header bar & single sculpted circular close button
    lbl('ENTitle', 165, 13, 250, 26, font='ui_default', align='left')
    lbl('ENBrand', 415, 13, 195, 26, font='ui_default', align='right')
    btn('ENCloseBtn', 732, 14, 28, 28, '', click='EnhanceNative_Close();')

    # 3. Left drawer: Tabs, 7 rarity-bordered gear cards, pager, Stored Blessings bank
    btn('ENTabEquip', 40, 62, 102, 26, 'Equipped')
    btn('ENTabBag', 148, 62, 102, 26, 'Inventory')

    for i in range(1, 8):
        ry = 96 + (i - 1) * 48
        btn(f'ENGearRow{i}', 40, ry, 210, 44, '', align='left')
        img(f'ENGearWell{i}', 45, ry + 5, 34, 34)
        img(f'ENGearIcon{i}', 48, ry + 8, 28, 28)
        lbl(f'ENGearName{i}', 86, ry + 5, 158, 18, font='ui_default')
        lbl(f'ENGearSub{i}', 86, ry + 23, 158, 16, font='ui_default')

    btn('ENGearPrev', 40, 434, 38, 20, '<', extra_flag='not_visible')
    lbl('ENGearPage', 82, 434, 126, 20, align='center', extra_flag='not_visible')
    btn('ENGearNext', 212, 434, 38, 20, '>', extra_flag='not_visible')

    # Blessings stay together along the bottom of the inventory panel.
    img('ENBlessBg', 36, 457, 218, 82)
    lbl('ENBlessTitle', 44, 461, 129, 22)
    btn('ENStoreBlessBtn', 180, 463, 66, 20, 'Store')
    for i in range(1, 5):
        vx = 43 + (i - 1) * 51
        btn(f'ENBlessSlot{i}', vx, 487, 48, 23, '', font='ui_default', extra_flag='not_visible')
    lbl('ENBlessHint', 43, 514, 202, 18, align='center')

    # One row of controls beside a centered readout within the altar header.
    btn('ENModeToggle', 294, 58, 76, 22, 'Mode')
    btn('ENRatesBtn', 661, 58, 39, 22, 'Rates')
    btn('ENRefresh', 706, 58, 38, 22, 'Sync')
    img('ENReadoutBg', 374, 47, 282, 76)
    lbl('ENItemName', 381, 49, 268, 18, align='center')
    lbl('ENItemTier', 381, 66, 268, 16, align='center')
    lbl('ENChanceBig', 387, 80, 256, 28, font='credit_team', align='center')
    lbl('ENChanceBreak', 381, 107, 268, 14, align='center')

    # Put the moving light behind the gear and material icons.
    img('ENVfxRing', *EFFECT_ORIGIN, EFFECT_SIZE, EFFECT_SIZE, flag='not_active;not_visible')

    img('ENAnvilWell', *centered(GEAR_CENTER, 60), flag='not_active;not_visible')
    img('ENAnvilIcon', *centered(GEAR_CENTER, 52), flag='not_active;not_visible')
    btn('ENAnvilIconBtn', *centered(GEAR_CENTER, 60), extra_flag='not_visible')
    lbl('ENAnvilPlus', 475, 326, 80, 16, align='center')
    lbl('ENReveal', 386, 342, 258, 24, font='credit_team', align='center', extra_flag='not_visible')

    # The painted material sockets are at different heights.
    for slot, center, caption in (('Stone', STONE_CENTER, 446), ('Supp', SUPPLEMENT_CENTER, 451)):
        x, y = center
        img('EN' + slot + 'Well', *centered(center, 46), flag='not_active;not_visible')
        img('EN' + slot + 'Icon', *centered(center, 38), flag='not_active;not_visible')
        btn('EN' + slot + 'IconBtn', *centered(center, 46), extra_flag='not_visible')
        btn('EN' + slot + 'Prev', x - 53, y - 10, 20, 20, '<', extra_flag='not_visible')
        btn('EN' + slot + 'Next', x + 33, y - 10, 20, 20, '>', extra_flag='not_visible')
        lbl('EN' + slot + 'Lbl', x - 80, caption, 160, 16, align='center')

    # 10. Sculpted Guarantee Bar inside trough (368,495,290,10) + Risk / Kinah lines
    lbl('ENPityText', 300, 472, 214, 18, font='ui_default', align='left')
    lbl('ENItemRisk', 518, 472, 216, 18, font='ui_default', align='right')
    img('ENPityFill', 377, 496, 1, 7)

    # 11. Bottom Action Plinth: Empyrean Ward | ENHANCE | Skip Anim
    btn('ENWardBtn', 298, 518, 146, 34, 'Empyrean Ward: OFF')
    btn('ENEnhanceBtn', 452, 518, 174, 34, 'ENHANCE', font='ui_default')
    btn('ENSkipBtn', 634, 518, 100, 34, 'Anim: ON')

    # Status toast & Kinah line right inside lower bezel
    img('ENFooterBg', 31, 554, 716, 23)
    lbl('ENStatus', 41, 556, 555, 19, align='left')
    lbl('ENKinah', 603, 556, 134, 19, align='right')

    # 12. Sculpted Enhancement Rates Overlay (toggled by [Rates])
    img('ENRatesBg', 292, 84, 448, 420, flag='not_active;not_visible')
    lbl('ENRatesTitle', 310, 96, 356, 22, font='ui_default', align='left', extra_flag='not_visible')
    btn('ENRatesClose', 672, 94, 54, 24, 'Close', click='EnhanceNative_ToggleRates();', extra_flag='not_visible')
    lbl('ENRatesCfg', 310, 120, 412, 18, font='ui_default', align='left', extra_flag='not_visible')
    lbl('ENRatesHdr', 310, 142, 412, 18, font='ui_default', align='left', extra_flag='not_visible')
    for i in range(1, 13):
        ry = 164 + (i - 1) * 24
        lbl(f'ENRateRow{i}', 310, ry, 412, 22, font='ui_default', align='left', extra_flag='not_visible')
    lbl('ENRatesFoot', 310, 464, 412, 26, font='ui_default', align='center', extra_flag='not_visible')

    ET.indent(root, space='  ')
    return ET.tostring(root, encoding='utf-16', xml_declaration=True)


if __name__ == '__main__':
    out = HERE / 'Enhance.xml'
    out.write_bytes(build_xml())
    print(f'Generated {out} ({out.stat().st_size} bytes)')
