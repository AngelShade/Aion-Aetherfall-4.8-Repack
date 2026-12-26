"""Generate UTF-8 SeasonPass.xml for the 100% native Aetherfall Christmas Season Pass dialog.

Engine invariants enforced here (verified in Game.dll):
  1. Borderless fullscreen dialog (`title_height="0"`, `close_offset="4000,4000"`, NO `close`
     or `title` flags, NO `v5_dialog2` chrome) so `UIDialog::CreateCloseButton (0x4ad7c0)`
     never spawns an orphaned duplicate `[X]` button and the footer is never clipped.
     A single painted Solorius close button (`SPCloseBtn`) lives in our top header bar.
  2. ZERO `<Widget type="static">` widgets carry an initial `text="..."` XML attribute, and
     EVERY static widget sets `scroll_type="invisible"` (`param_1[0x60] = 2`), preventing
     `Widget:LoadXML()` (`frame 1x1 -> SetText -> SetFlag`) from ever creating orphaned
     vertical `UIScrollBar` arrows (`UIStatic::UpdateText 0x54d6d0`).
"""
from pathlib import Path
import xml.etree.ElementTree as ET

HERE = Path(__file__).resolve().parent


def build_xml() -> bytes:
    root = ET.Element('Screen')
    dlg = ET.SubElement(root, 'Dialog', {
        'name': 'PrivateSeasonPass',
        'frame': '0,0,1280,960',
        'close_offset': '4000,4000',
        'flag': 'not_visible;not_movable;fittoscreenwidth;fittoscreenheight',
        'title_height': '0',
    })
    scripts = ET.SubElement(dlg, 'Scripts')
    ET.SubElement(scripts, 'OnLoad').text = 'SeasonPassNative_OnLoad();'
    ET.SubElement(scripts, 'OnEvent').text = 'SeasonPassNative_OnEvent(event, ...);'

    def img(parent, name, flag='not_active'):
        return ET.SubElement(parent, 'Widget', {
            'type': 'image', 'name': name, 'frame': '0,0,1,1', 'flag': flag,
        })

    def lbl(parent, name, font='ui_default', align=None, valign=None, multiline=False, extra_flag=None):
        fl = 'not_active;multiline;wordwrap' if multiline else 'not_active;truncate;not_multiline;not_wordwrap'
        if extra_flag:
            fl = fl + ';' + extra_flag
        attrs = {
            'type': 'static',
            'name': name,
            'frame': '0,0,1,1',
            'font': font,
            'flag': fl,
            'scroll_type': 'invisible',
        }
        if align:
            attrs['HAlign'] = align
        if valign:
            attrs['VAlign'] = valign
        return ET.SubElement(parent, 'Widget', attrs)

    def btn(parent, name, text='', click='SeasonPassNative_Click(this.name);', font='ui_default', align='center', extra_flag=None):
        attrs = {
            'type': 'button', 'style': 'pushbutton', 'name': name,
            'frame': '0,0,1,1', 'font': font, 'preset': 'v5_button',
        }
        if text:
            attrs['text'] = text
        if align:
            attrs['HAlign'] = align
        if extra_flag:
            attrs['flag'] = extra_flag
        w = ET.SubElement(parent, 'Widget', attrs)
        if click:
            s = ET.SubElement(w, 'Scripts')
            ET.SubElement(s, 'OnClick').text = click
        return w

    def box(parent, name):
        return ET.SubElement(parent, 'Widget', {
            'type': 'editbox', 'name': name, 'frame': '0,0,1,1',
            'font': 'ui_default', 'flag': 'not_visible',
        })

    def cont(parent, name, visible=True, active=True):
        flags = []
        if not visible:
            flags.append('not_visible')
        if not active:
            flags.append('not_active')
        flags.append('transparent')
        return ET.SubElement(parent, 'Widget', {
            'type': 'container', 'name': name, 'frame': '0,0,1,1', 'flag': ';'.join(flags),
        })

    # 1. Hidden Native Bridge Mailboxes (16 Rx channels for fast JSON delivery)
    for m in ('SeasonPassNativeTx', 'SeasonPassNativeMeta', 'SeasonPassNativeHover', 'SeasonPassNativeIcons', 'SeasonPassNativeRx'):
        box(dlg, m)
    for i in range(1, 16):
        box(dlg, f'SeasonPassNativeRx{i}')

    # 2. Full Window Aurora Backdrop + Top Header Bar (with bespoke painted Close button)
    img(dlg, 'SPBackdrop')
    img(dlg, 'SPTopBar')
    lbl(dlg, 'SPBrand', valign='middle')
    lbl(dlg, 'SPCharInfo', align='right', valign='middle')
    btn(dlg, 'SPRefresh', 'Refresh')
    btn(dlg, 'SPCloseBtn', '', click='SeasonPassNative_Close();')

    # 3. Solorius Starlight Hero Banner + Frosted-Gold Level & XP Card
    img(dlg, 'SPHeroBanner')
    lbl(dlg, 'SPHeroKicker', valign='middle')
    lbl(dlg, 'SPHeroTitle', font='credit_team', valign='middle')
    lbl(dlg, 'SPHeroSub', valign='middle')
    lbl(dlg, 'SPHeroDates', valign='middle')
    lbl(dlg, 'SPHeroPerks', valign='middle')

    img(dlg, 'SPLevelCard')
    img(dlg, 'SPLevelCrest')
    lbl(dlg, 'SPLevelCap', valign='middle')
    lbl(dlg, 'SPLevelNum', font='credit_team', valign='middle')
    lbl(dlg, 'SPTierBadge', align='right', valign='middle')
    lbl(dlg, 'SPXpText', valign='middle')
    lbl(dlg, 'SPPctText', align='right', valign='middle')
    img(dlg, 'SPXpBg')
    img(dlg, 'SPXpFill')
    lbl(dlg, 'SPNextRew', valign='middle')
    btn(dlg, 'SPUpgradeBtn', 'Upgrade Pass')

    # 4. Navigation Tabs + Claim All Button + Main Content Panel
    img(dlg, 'SPMainPanel')
    btn(dlg, 'SPTab1', 'Rewards')
    btn(dlg, 'SPTab2', 'Missions')
    btn(dlg, 'SPTab3', 'Unlock Pass')
    btn(dlg, 'SPTab4', 'Collection')
    btn(dlg, 'SPClaimAll', 'No rewards to claim')
    img(dlg, 'SPNavDiv')

    # 5. View 1: Rewards Track (5 levels x 3 tracks = 15 painted cards + Connected Rail + Finale)
    v_rew = cont(dlg, 'SPRewardsView', visible=True)
    for i in range(1, 7):
        btn(v_rew, f'SPChap{i}', f'{(i-1)*5+1}-{i*5}')
    btn(v_rew, 'SPMyLevel', 'My Level')
    btn(v_rew, 'SPPrevPage', '<')
    lbl(v_rew, 'SPPageLbl', align='center', valign='middle')
    btn(v_rew, 'SPNextPage', '>')

    for seg in range(1, 5):
        img(v_rew, f'SPRailLine{seg}')
    for col in range(1, 6):
        img(v_rew, f'SPLvlHdr{col}')
        lbl(v_rew, f'SPLvlTxt{col}', align='center', valign='middle')

    for row in range(1, 4):
        img(v_rew, f'SPTrackBg{row}')
        img(v_rew, f'SPTrackCrest{row}')
        lbl(v_rew, f'SPTrackName{row}', valign='middle')
        lbl(v_rew, f'SPTrackSub{row}', valign='middle')

    for i in range(1, 16):
        btn(v_rew, f'SPCell{i}', '')
        img(v_rew, f'SPCellWell{i}')
        img(v_rew, f'SPCellIcon{i}')
        img(v_rew, f'SPCellQtyBg{i}')
        lbl(v_rew, f'SPCellQty{i}', align='center', valign='middle')
        img(v_rew, f'SPCellSeal{i}')
        lbl(v_rew, f'SPCellName{i}', align='center', valign='middle', multiline=True)
        lbl(v_rew, f'SPCellState{i}', align='center', valign='middle')

    img(v_rew, 'SPFinPanel')
    lbl(v_rew, 'SPFinTitle', valign='middle')
    lbl(v_rew, 'SPFinHint', align='right', valign='middle')
    for t in range(1, 4):
        btn(v_rew, f'SPFinBtn{t}', '')
        img(v_rew, f'SPFinWell{t}')
        img(v_rew, f'SPFinIcon{t}')
        lbl(v_rew, f'SPFinTag{t}', valign='middle')
        lbl(v_rew, f'SPFinName{t}', valign='middle')

    # 6. View 2: Missions (3 summary cards + 4 cadence filters + 6 painted mission rows per page)
    v_mis = cont(dlg, 'SPMissionsView', visible=False)
    for i in range(1, 4):
        img(v_mis, f'SPMSumBg{i}')
        lbl(v_mis, f'SPMSumTitle{i}', valign='middle')
        lbl(v_mis, f'SPMSumVal{i}', align='right', valign='middle')
        img(v_mis, f'SPMSumBarBg{i}')
        img(v_mis, f'SPMSumBarFill{i}')
    for i, cap in enumerate(('Daily', 'Weekly', 'Season', 'All'), 1):
        btn(v_mis, f'SPMFilter{i}', cap)
    lbl(v_mis, 'SPMReset', valign='middle')
    btn(v_mis, 'SPMPrev', '<')
    lbl(v_mis, 'SPMPage', align='center', valign='middle')
    btn(v_mis, 'SPMNext', '>')
    for i in range(1, 7):
        img(v_mis, f'SPMRowBg{i}')
        lbl(v_mis, f'SPMRowTitle{i}', valign='middle')
        lbl(v_mis, f'SPMRowDesc{i}', valign='middle')
        img(v_mis, f'SPMRowBarBg{i}')
        img(v_mis, f'SPMRowBarFill{i}')
        lbl(v_mis, f'SPMRowXp{i}', align='right', valign='middle')
        lbl(v_mis, f'SPMRowProg{i}', align='right', valign='middle')
        lbl(v_mis, f'SPMRowState{i}', align='right', valign='middle')
    lbl(v_mis, 'SPMNote', valign='middle')

    # 7. View 3: Unlock Pass (3 tall painted portrait cards — buttons always strictly inside screen!)
    v_pass = cont(dlg, 'SPPassesView', visible=False)
    lbl(v_pass, 'SPPassHead', valign='middle')
    for t in range(1, 4):
        img(v_pass, f'SPPassBg{t}')
        img(v_pass, f'SPPassCrest{t}')
        lbl(v_pass, f'SPPassTag{t}', align='center', valign='middle')
        lbl(v_pass, f'SPPassName{t}', font='credit_team', align='center', valign='middle')
        lbl(v_pass, f'SPPassPrice{t}', align='center', valign='middle')
        lbl(v_pass, f'SPPassInc{t}', align='center', valign='middle', multiline=True)
        lbl(v_pass, f'SPPassPerks{t}', multiline=True)
        btn(v_pass, f'SPPassFinBtn{t}', '')
        img(v_pass, f'SPPassFinWell{t}')
        img(v_pass, f'SPPassFinIcon{t}')
        lbl(v_pass, f'SPPassFinTag{t}', valign='middle')
        lbl(v_pass, f'SPPassFinTxt{t}', valign='middle')
        btn(v_pass, f'SPPassBuy{t}', '')

    # 8. View 4: Collection History (8 rows per page)
    v_hist = cont(dlg, 'SPHistoryView', visible=False)
    lbl(v_hist, 'SPHistInfo', valign='middle')
    btn(v_hist, 'SPHistPrev', '<')
    lbl(v_hist, 'SPHistPage', align='center', valign='middle')
    btn(v_hist, 'SPHistNext', '>')
    lbl(v_hist, 'SPHistEmpty', align='center', valign='middle')
    for i in range(1, 9):
        btn(v_hist, f'SPHistRow{i}', '')
        img(v_hist, f'SPHistWell{i}')
        img(v_hist, f'SPHistIcon{i}')
        lbl(v_hist, f'SPHistName{i}', valign='middle')
        lbl(v_hist, f'SPHistSub{i}', valign='middle')
        lbl(v_hist, f'SPHistDate{i}', align='right', valign='middle')

    # 9. Footer Status Bar
    lbl(dlg, 'SPStatus', valign='middle')
    lbl(dlg, 'SPDeadline', align='right', valign='middle')

    # 10. Inline Inspect / Box Contents & Confirmation Modal Overlay
    modal = cont(dlg, 'SPModalShade', visible=False)
    btn(modal, 'SPModalScrim', '', click='SeasonPassNative_CloseModal();')
    img(modal, 'SPModalCard')
    lbl(modal, 'SPModalKicker', valign='middle')
    lbl(modal, 'SPModalTitle', font='credit_team', valign='middle')
    btn(modal, 'SPModalClose', '', click='SeasonPassNative_CloseModal();')
    btn(modal, 'SPModalIconWell', '', click='')
    img(modal, 'SPModalIcon')
    lbl(modal, 'SPModalMeta', valign='middle')
    lbl(modal, 'SPModalDesc', multiline=True)
    lbl(modal, 'SPBoxHeader', valign='middle')
    btn(modal, 'SPBoxPrev', '<')
    lbl(modal, 'SPBoxPage', align='center', valign='middle')
    btn(modal, 'SPBoxNext', '>')
    for i in range(1, 13):
        btn(modal, f'SPBoxRow{i}', '', click='')
        img(modal, f'SPBoxIcon{i}')
        lbl(modal, f'SPBoxName{i}', valign='middle')
    lbl(modal, 'SPModalNote', multiline=True)
    lbl(modal, 'SPModalError', multiline=True)
    btn(modal, 'SPModalCancel', 'Back', click='SeasonPassNative_CloseModal();')
    btn(modal, 'SPModalConfirm', 'Confirm')

    count = sum(1 for n in root.iter() if n.tag in ('Dialog', 'Widget'))
    root.set('widget_cnt', str(count))
    ET.indent(root, '  ')
    return ET.tostring(root, encoding='utf-8', xml_declaration=True) + b'\n'


def main():
    data = build_xml()
    out = HERE / 'SeasonPass.xml'
    out.write_bytes(data)
    root = ET.fromstring(data.decode('utf-8'))
    print(f"OK: wrote {out} ({len(data):,} bytes, widget_cnt={root.get('widget_cnt')})")


if __name__ == '__main__':
    main()
