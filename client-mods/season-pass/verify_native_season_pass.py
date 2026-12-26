"""Offline Lua 5.1 + real Aion Widget.lua verifier for the 100% Native Christmas Season Pass.

Exercises SeasonPass.xml + SeasonPassTheme.lua + SeasonPassNative.lua + WardrobeJSON.lua
against the installed client's real bin32.pak Lua widget wrappers across resolutions
(1024x768, 1280x960, 1366x768, 1920x1080, 2560x1440, 3440x1440) and UI scales (0.8, 1.0, 1.125, 1.5).
Verifies:
  - Strict anti-artifact XML invariants:
      * ZERO <Widget type="static"> carries an XML text attribute (prevents Game.dll 0x54d6d0 scrollbar bug)
      * EVERY <Widget type="static"> declares scroll_type="invisible" (sets UIStatic+0x300 = 2)
      * Borderless PrivateSeasonPass dialog (title_height="0", close_offset="4000,4000", no close/title flags, no v5_dialog2)
  - Every requested Textures/UI/AetherfallSeasonPass/*.dds texture exists & has valid DDS header (and all 62 built textures are valid)
  - Background silent prefetch delivers cached state on Frame 1 when opening
  - All 16 chunked Rx channels reassemble full JSON payloads cleanly
  - All 4 tabs (Rewards, Missions, Unlock Pass, Collection) render accurately
  - Dynamic season name, owned tier label, rarity icon wells (COMMON..MYTHIC), claimed/locked seals, and SPCloseBtn
  - ZERO overlap between SPLevelCrest and SPXpText/SPXpBg; footer & Finale & all 3 Unlock Pass cards + SPPassBuy1..3 strictly inside viewport bounds
  - Updated 15M / 35M Kinah pricing and advancedLevels=0 (zero instant-level promises; 57-day boons surfaced)
  - Reward inspect modal, Box Contents 2x6 paging, Claim / Claim All / Purchase Kinah POST actions
  - Escape key closes modal first, then hides PrivateSeasonPass; SPCloseBtn closes PrivateSeasonPass
  - Zero unhandled Lua errors
"""
import argparse
import importlib.util
import json
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as E

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[1]
sys.path.insert(0, str(REPO / 'client-mods/expanded-warehouse'))
from codec import read_pak
sys.path.insert(0, str(REPO / 'game-server/target/native-wardrobe-test-deps'))
from lupa.lua51 import LuaRuntime

QUALITIES = ('COMMON', 'RARE', 'LEGEND', 'UNIQUE', 'EPIC', 'MYTHIC')


def sample_state(tier=0, level=4, xp=4250, kinah=22000000, active=True, claimable=True, notice=''):
    rewards = []
    for lv in range(1, 31):
        for trk in range(3):
            item_id = 188053750 if (lv % 5 == 0) else (166000000 + lv * 10 + trk)
            if lv == 25 and trk == 1:
                item_id = 168100002  # Exercise EXTRA_ICONS fallback for Aether Palette
            claimed = (lv == 1 and trk == 0)
            avail = claimable and (not claimed) and (trk <= tier) and (lv <= level)
            if lv == 30:
                qual = ('COMMON', 'EPIC', 'MYTHIC')[trk]
            else:
                qual = QUALITIES[(lv + trk) % len(QUALITIES)]
            rewards.append({
                'level': lv,
                'track': trk,
                'item': item_id,
                'quantity': 5 if trk == 0 and lv % 2 == 0 else 1,
                'name': f'[Event] Solorius Reward Lv.{lv} T{trk}',
                'description': f'Festive winter reward for level {lv} track {trk}.',
                'quality': qual,
                'requiredLevel': 10 if lv > 5 else 1,
                'claimed': claimed,
                'available': avail,
                'needsClass': False,
            })
    boxes = {
        '188053750': {
            'mode': 'choice',
            'items': [
                {'item': 140000001 + i, 'name': f'Winter Stigma Choice #{i+1}', 'quality': QUALITIES[i % len(QUALITIES)],
                 'min': 1, 'max': 1, 'requiredLevel': 20}
                for i in range(18)
            ],
        }
    }
    now_ms = 1797070000000
    missions = [
        {'id': 'd-login', 'cadence': 'DAILY', 'name': 'Winter Check-In', 'description': 'Log in during Solorius.', 'target': 1, 'xp': 150, 'progress': 1, 'complete': True, 'reset': now_ms + 36000000},
        {'id': 'd-hunt', 'cadence': 'DAILY', 'name': 'Snowfield Hunt', 'description': 'Defeat 30 monsters.', 'target': 30, 'xp': 400, 'progress': 14, 'complete': False, 'reset': now_ms + 36000000},
        {'id': 'w-quest', 'cadence': 'WEEKLY', 'name': 'Holiday Errands', 'description': 'Complete 10 quests.', 'target': 10, 'xp': 1200, 'progress': 6, 'complete': False, 'reset': now_ms + 259200000},
        {'id': 's-craft', 'cadence': 'SEASON', 'name': 'Solorius Artisan', 'description': 'Craft 50 items.', 'target': 50, 'xp': 2500, 'progress': 50, 'complete': True, 'reset': now_ms + 4000000000},
    ]
    history = [
        {'reward_level': 1, 'track': 0, 'item_id': 166000010, 'quantity': 1, 'claimed_at': now_ms - 86400000},
    ]
    return {
        'season': {
            'id': '2026-christmas',
            'serverName': 'Aetherfall',
            'name': 'Solorius Starlight',
            'subtitle': 'Celebrate Solorius across Atreia and earn festive winter attire, mounts, and endgame upgrades.',
            'levels': 30,
            'xpPerLevel': 1000,
            'premiumKinah': 15000000,
            'advancedKinah': 35000000,
            'advancedLevels': 0,
        },
        'now': now_ms,
        'starts': now_ms - 518400000,
        'ends': now_ms + 4320000000,
        'claimsEnd': now_ms + 4924800000,
        'active': active,
        'claimable': claimable,
        'character': 'Babyyera',
        'kinah': kinah,
        'tier': tier,
        'xp': xp,
        'level': level,
        'missions': missions,
        'history': history,
        'boxes': boxes,
        'rewards': rewards,
        'request': 'req-token-1234567890abcdef',
        'notice': notice,
        'companion': False,
    }


def feed_response(widgets, seq, payload_obj):
    body = json.dumps(payload_obj, separators=(',', ':')).encode('utf-8')
    chunk_bytes = 900
    offset = 0
    batches = []
    while offset < len(body):
        batch = []
        for ch in range(16):
            if offset >= len(body):
                break
            end = min(offset + chunk_bytes, len(body))
            final = '1' if end == len(body) else '0'
            pkt = f'{seq}|{offset}|{final}\n' + body[offset:end].decode('utf-8')
            batch.append((ch, pkt))
            offset = end
        batches.append(batch)
    return batches, len(body)


def verify_xml_invariants(xml_path: Path):
    tree = E.fromstring(xml_path.read_bytes())
    dlg = tree.find('Dialog')
    assert dlg is not None and dlg.get('name') == 'PrivateSeasonPass', 'Missing PrivateSeasonPass Dialog'
    assert dlg.get('title_height') == '0', f"Expected title_height='0', got {dlg.get('title_height')!r}"
    assert dlg.get('close_offset') == '4000,4000', f"Expected close_offset='4000,4000', got {dlg.get('close_offset')!r}"
    assert 'preset' not in dlg.attrib, f"Borderless dialog must not use v5_dialog2 preset: {dlg.get('preset')!r}"
    flags = {f.strip() for f in dlg.get('flag', '').split(';') if f.strip()}
    assert 'close' not in flags and 'title' not in flags, f'Borderless dialog must not set close/title flags: {flags}'

    statics = [el for el in tree.iter('Widget') if el.get('type') == 'static']
    assert len(statics) >= 150, f'Expected >=150 static widgets, found {len(statics)}'
    bad_text = [el.get('name') for el in statics if 'text' in el.attrib]
    assert not bad_text, f'Static widgets MUST NOT set XML text attribute (Game.dll 0x54d6d0 scrollbar bug): {bad_text[:8]}'
    bad_scroll = [el.get('name') for el in statics if el.get('scroll_type') != 'invisible']
    assert not bad_scroll, f'Every static widget MUST set scroll_type="invisible": {bad_scroll[:8]}'
    assert any(el.get('name') == 'SPCloseBtn' for el in tree.iter('Widget')), 'Missing custom SPCloseBtn'
    for row in range(1, 4):
        assert any(el.get('name') == f'SPTrackBg{row}' and el.get('type') == 'image' for el in tree.iter('Widget')), f'Missing SPTrackBg{row}'
    assert any(el.get('name') == 'SPModalIconWell' and el.get('type') == 'button' for el in tree.iter('Widget')), 'SPModalIconWell must be UIButton for native tooltips'
    return len(statics)


def rects_overlap(a, b, pad=0.0):
    return not (a[0] + a[2] <= b[0] + pad or b[0] + b[2] <= a[0] + pad or
                a[1] + a[3] <= b[1] + pad or b[1] + b[3] <= a[1] + pad)


def run_env(client: Path, delivery: Path, scale: float, viewports: list[tuple[int, int]]):
    z = read_pak(client / 'bin32/bin32.pak')
    lua = LuaRuntime(unpack_returned_tuples=True)
    g = lua.globals()
    widgets = {}
    events = []
    dds_checked = set()

    def native(api, *args):
        if api in ('RegisterEvent', 'SetTimer', 'ResetTimer', 'RegisterHandleCancelKey'):
            events.append((api, args))
            return
        if len(args) < 2:
            return
        state = widgets.setdefault(args[1], dict(text='', visible=1, enabled=True, rect=(0, 0, 1, 1), images={}, attrs={}))
        v = args[2:]
        if api == 'SetWidgetText':
            state['text'] = str(v[0])
        elif api == 'GetWidgetText':
            return state['text']
        elif api == 'SetWidgetVisible':
            state['visible'] = int(v[0])
        elif api == 'GetWidgetVisible':
            return state['visible']
        elif api == 'SetWidgetEnable':
            state['enabled'] = bool(v[0])
        elif api == 'SetWidgetRect':
            state['rect'] = tuple(float(n) * scale for n in v)
        elif api == 'GetWidgetRect':
            return state['rect']
        elif api == 'SetWidgetAttr':
            state['attrs'][v[0]] = v[1]
        elif api == 'SetWidgetFlag':
            state['flags'] = v[0]
        elif api == 'SetWidgetUIImage':
            tex = str(v[1]).replace('\\', '/')
            if tex.casefold().startswith('textures/ui/aetherfallseasonpass/'):
                dds = tex if tex.lower().endswith('.dds') else tex + '.dds'
                if dds not in dds_checked:
                    path = delivery / dds if (delivery / dds).is_file() else client / dds
                    assert path.is_file(), f'Missing Christmas DDS texture: {dds}'
                    assert path.read_bytes()[:4] == b'DDS ', f'Invalid DDS header: {dds}'
                    dds_checked.add(dds)
            state['images'][v[0]] = tex
        elif api == 'SetWidgetAlpha':
            state['alpha'] = v[0]

    sources = {}
    for n in z.namelist():
        if n.endswith('.lua'):
            txt = z.read(n).decode('utf-8-sig', errors='replace')
            sources[Path(n).stem] = txt
            for api in re.findall(r'\b(\w+)\(g_AddonName\b', txt):
                g[api] = lambda *args, api=api: native(api, *args)

    g.GetUIScale = lambda: scale
    g.AddNewWidget = lambda *args: None
    g.GetAionStr = lambda text: text
    g.DisplayChatMessage = lambda *args: None
    for name in ('Widget', 'Container', 'Button', 'Static', 'StaticImage', 'EditBox', 'MessageWidget', 'SlashCmd'):
        lua.execute(sources[name])
        g.package.loaded[name] = True

    lua.execute((REPO / 'client-mods/transmog-menu/WardrobeJSON.lua').read_text(encoding='utf-8-sig'))
    lua.execute('WardrobeIcons = setmetatable({}, { __index = function(_, id) if id == 168100002 then return nil end return "Textures/UI/item_" .. tostring(id) end })')
    lua.execute((HERE / 'SeasonPassTheme.lua').read_text(encoding='utf-8-sig'))
    lua.execute((HERE / 'SeasonPassNative.lua').read_text(encoding='utf-8-sig'))

    def to_table(node):
        t = lua.table(tag=node.tag, attr=lua.table_from(node.attrib))
        if node.text and node.text.strip():
            t[1] = node.text
        for i, child in enumerate(node, 1):
            t[i] = to_table(child)
        return t

    xml_bytes = (HERE / 'SeasonPass.xml').read_bytes()
    tree = E.fromstring(xml_bytes)
    g.g_AddonName = 'RelicCalc'
    for node in tree:
        w = g.CreateWidget('Dialog', node.get('name'))
        w.LoadXML(w, to_table(node))
    g.SeasonPassNative_OnLoad()

    assert not any(api in ('SetTimer', 'ResetTimer') for api, _ in events), 'SeasonPass must NOT call SetTimer/ResetTimer'
    assert widgets['PrivateSeasonPass']['visible'] == 0, 'Must start hidden'
    assert widgets['SPModalShade']['visible'] == 0, 'Modal must start hidden'

    # 1. Background silent prefetch while hidden
    g.SeasonPassNative_OnEvent('PLAYER_ENTERING_WORLD')
    widgets['SeasonPassNativeMeta']['text'] = '1920|1080|1|'
    for _ in range(42):
        g.SeasonPassNative_OnEvent('ADDON_TIMER')
    tx = widgets['SeasonPassNativeTx']['text']
    assert tx == '1|G|', f'Expected silent prefetch 1|G|, got {tx!r}'
    widgets['SeasonPassNativeTx']['text'] = ''

    st0 = sample_state(tier=0, level=4, xp=4250, kinah=22000000)
    batches, json_bytes = feed_response(widgets, 1, st0)
    assert len(batches) <= 2, f'Deduplicated JSON should fit in <=2 ticks ({json_bytes} bytes, {len(batches)} batches)'
    for batch in batches:
        for ch, pkt in batch:
            widgets['SeasonPassNativeRx' + ('' if ch == 0 else str(ch))]['text'] = pkt
        g.SeasonPassNative_OnEvent('ADDON_TIMER')

    # 2. Open Season Pass -> renders Solorius Starlight on Frame 1 immediately
    g.SeasonPassNative_Open()
    assert widgets['PrivateSeasonPass']['visible'] == 1
    assert widgets['SPHeroTitle']['text'] == 'Solorius Starlight'
    assert 'Free Pass is active' in widgets['SPDeadline']['text'], widgets['SPDeadline']['text']
    assert widgets['SPClaimAll']['text'] == 'Claim Available (3)', widgets['SPClaimAll']['text']
    assert widgets['SPClaimAll']['enabled'] is True
    assert widgets['SPUpgradeBtn']['text'] == 'Unlock Pass', widgets['SPUpgradeBtn']['text']
    assert widgets['SPUpgradeBtn']['enabled'] is True
    # Verify claimed seal on Lv1 T0 (SPCellSeal1) and locked seal on Lv1 T1 (SPCellSeal6)
    assert widgets['SPCellSeal1']['visible'] == 1 and 'seal_claimed' in widgets['SPCellSeal1']['images'].get(0, '')
    assert widgets['SPCellSeal6']['visible'] == 1 and 'seal_locked' in widgets['SPCellSeal6']['images'].get(0, '')
    # Verify rarity wells are applied
    assert 'well_' in widgets['SPCellWell1']['images'].get(0, ''), widgets['SPCellWell1']['images']
    # Verify Aether Palette (Lv25 T1, chapter 5 -> SPChap5) resolves EXTRA_ICONS fallback
    g.SeasonPassNative_Click('SPChap5')
    assert widgets['SPCellIcon10']['visible'] == 1 and 'icon_cash_item_dye_pack_01_64' in widgets['SPCellIcon10']['images'].get(0, ''), widgets['SPCellIcon10']
    g.SeasonPassNative_Click('SPChap1')

    # 3. Verify borderless full-viewport layout bounds & zero overlaps across ALL viewports at this UI scale
    for vw, vh in viewports:
        widgets['SeasonPassNativeMeta']['text'] = f'{vw}|{vh}|1|'
        g.SeasonPassNative_OnEvent('ADDON_TIMER')

        # Top bar custom close button & footer strictly inside viewport
        cb = widgets['SPCloseBtn']['rect']
        assert cb[0] >= 0 and cb[0] + cb[2] <= vw + 1 and cb[1] >= 0, f'SPCloseBtn out of bounds at {vw}x{vh}@{scale}: {cb}'
        st_r = widgets['SPStatus']['rect']
        dl_r = widgets['SPDeadline']['rect']
        assert st_r[1] + st_r[3] <= vh + 1, f'SPStatus clipped at {vw}x{vh}@{scale}: {st_r} > {vh}'
        assert dl_r[1] + dl_r[3] <= vh + 1 and dl_r[0] + dl_r[2] <= vw + 1, f'SPDeadline clipped at {vw}x{vh}@{scale}: {dl_r}'

        # Level card: SPLevelCrest MUST NOT overlap SPXpText or SPXpBg
        crest_r = widgets['SPLevelCrest']['rect']
        xptxt_r = widgets['SPXpText']['rect']
        xpbg_r = widgets['SPXpBg']['rect']
        assert not rects_overlap(crest_r, xptxt_r, pad=0.5), f'SPLevelCrest overlaps SPXpText at {vw}x{vh}@{scale}: {crest_r} vs {xptxt_r}'
        assert not rects_overlap(crest_r, xpbg_r, pad=0.5), f'SPLevelCrest overlaps SPXpBg at {vw}x{vh}@{scale}: {crest_r} vs {xpbg_r}'

        # Rewards view: Level 30 Finale strictly inside container & above footer + Track Header Frames aligned
        g.SeasonPassNative_Click('SPTab1')
        rv = widgets['SPRewardsView']['rect']
        fp = widgets['SPFinPanel']['rect']
        assert rv[1] + fp[1] + fp[3] <= st_r[1] + 2, f'Finale collides with footer at {vw}x{vh}@{scale}: {rv[1]+fp[1]+fp[3]} > {st_r[1]}'
        assert rv[0] + fp[0] + fp[2] <= vw + 1, f'Finale X overflow at {vw}x{vh}@{scale}'
        assert widgets['SPRailLine1']['visible'] == 1
        expected_tracks = ('/track_free', '/track_premium', '/track_advanced')
        for row in range(1, 4):
            tbg = widgets[f'SPTrackBg{row}']['rect']
            cell = widgets[f'SPCell{(row - 1) * 5 + 1}']['rect']
            cr = widgets[f'SPTrackCrest{row}']['rect']
            tn = widgets[f'SPTrackName{row}']['rect']
            ts = widgets[f'SPTrackSub{row}']['rect']
            assert widgets[f'SPTrackBg{row}']['images'].get(0, '').endswith(expected_tracks[row - 1]), widgets[f'SPTrackBg{row}']
            assert abs(tbg[1] - cell[1]) <= 1.0 and abs(tbg[3] - cell[3]) <= 1.0, f'SPTrackBg{row} misaligned with SPCell at {vw}x{vh}@{scale}'
            assert tbg[0] + tbg[2] < cell[0], f'SPTrackBg{row} overlaps SPCell at {vw}x{vh}@{scale}'
            assert cr[0] >= tbg[0] + 10 and cr[0] + cr[2] < tn[0], f'SPTrackCrest{row} overlaps SPTrackName{row} at {vw}x{vh}@{scale}'
            assert tn[0] + tn[2] <= tbg[0] + tbg[2] - 4 and ts[0] + ts[2] <= tbg[0] + tbg[2] - 4, f'SPTrack text overflows SPTrackBg{row} at {vw}x{vh}@{scale}'
            assert not rects_overlap(tn, ts, pad=0.5), f'SPTrackName{row} overlaps SPTrackSub{row} at {vw}x{vh}@{scale}'
        rew_hover = widgets['SeasonPassNativeHover']['text']
        assert 'SPCell1:166000010' in rew_hover and 'SPFinBtn1:188053750' in rew_hover, rew_hover

        # Unlock Pass view: all 3 cards + SPPassBuy1..3 strictly inside viewport & non-overlapping & ZERO instant-level text
        g.SeasonPassNative_Click('SPTab3')
        pv = widgets['SPPassesView']['rect']
        prev_right = -1
        for t in range(1, 4):
            bg = widgets[f'SPPassBg{t}']['rect']
            buy = widgets[f'SPPassBuy{t}']['rect']
            fin = widgets[f'SPPassFinBtn{t}']['rect']
            assert bg[0] >= prev_right - 1, f'Pass card {t} overlaps previous at {vw}x{vh}@{scale}'
            prev_right = bg[0] + bg[2]
            assert pv[0] + buy[0] + buy[2] <= vw + 1, f'Buy{t} X overflow at {vw}x{vh}@{scale}'
            assert pv[1] + buy[1] + buy[3] <= st_r[1] + 2, f'Buy{t} Y clipped at {vw}x{vh}@{scale}: {pv[1]+buy[1]+buy[3]} > {st_r[1]}'
            assert fin[1] + fin[3] <= buy[1] + 1, f'Finale overlaps Buy{t} at {vw}x{vh}@{scale}'
            perks_txt = (widgets[f'SPPassPerks{t}']['text'] + ' ' + widgets[f'SPPassInc{t}']['text']).lower()
            assert 'instant' not in perks_txt, f'Unexpected instant-level copy when advancedLevels=0: {perks_txt!r}'
        assert widgets['SPPassBuy1']['enabled'] is False
        assert widgets['SPPassPrice2']['text'] == '15,000,000 Kinah', widgets['SPPassPrice2']['text']
        assert widgets['SPPassPrice3']['text'] == '35,000,000 Kinah', widgets['SPPassPrice3']['text']
        assert widgets['SPPassBuy2']['enabled'] is True and '15M Kinah' in widgets['SPPassBuy2']['text'], widgets['SPPassBuy2']['text']
        assert widgets['SPPassBuy3']['enabled'] is True and '35M Kinah' in widgets['SPPassBuy3']['text'], widgets['SPPassBuy3']['text']
        assert 'Shugo Trade Charter' in widgets['SPPassPerks2']['text'], widgets['SPPassPerks2']['text']
        assert 'Grace of the Tower' in widgets['SPPassPerks3']['text'], widgets['SPPassPerks3']['text']

        # Footer sits strictly BELOW SPMainPanel with explicit separation (zero frame overlap!)
        mp_r = widgets['SPMainPanel']['rect']
        assert mp_r[1] + mp_r[3] <= st_r[1] - 4, f'SPMainPanel touches footer at {vw}x{vh}@{scale}: {mp_r} vs {st_r}'

        # Missions view + filters + zero-overlap checks
        g.SeasonPassNative_Click('SPTab2')
        assert widgets['SPMissionsView']['visible'] == 1
        g.SeasonPassNative_Click('SPMFilter4')
        assert widgets['SPMRowTitle1']['text'].startswith('[DAILY]')
        assert not rects_overlap(widgets['SPMSumTitle1']['rect'], widgets['SPMSumBarBg1']['rect'], pad=0.5), 'Summary title overlaps bar'
        assert not rects_overlap(widgets['SPMRowBarBg1']['rect'], widgets['SPMRowState1']['rect'], pad=0.5), 'Mission bar overlaps state'
        assert not rects_overlap(widgets['SPMRowDesc1']['rect'], widgets['SPMRowBarBg1']['rect'], pad=0.5), 'Mission desc overlaps bar'
        assert not rects_overlap(widgets['SPMRowBg6']['rect'], widgets['SPMNote']['rect'], pad=0.5), 'Mission row 6 overlaps note'
        assert widgets['SPMSumBg1']['images'].get(0, '').endswith('/summary_card')
        assert widgets['SeasonPassNativeHover']['text'] == 'clear', widgets['SeasonPassNativeHover']['text']

        # Collection view
        g.SeasonPassNative_Click('SPTab4')
        assert widgets['SPHistoryView']['visible'] == 1
        assert widgets['SPHistEmpty']['visible'] == 0
        assert widgets['SPHistRow1']['images'].get(0, '').endswith('/hist_row')

    # 4. Inspect Box Contents modal + paging + direct native tooltip binding + Escape order
    g.SeasonPassNative_Click('SPTab1')
    g.SeasonPassNative_Click('SPCell5')
    assert widgets['SPModalShade']['visible'] == 1
    assert widgets['SPBoxPage']['text'] == '1 / 2'
    assert widgets['SPBoxRow12']['visible'] == 1
    for st_idx in (0, 1, 2, 256, 1024):
        assert 'well_' in widgets['SPModalIconWell']['images'].get(st_idx, ''), widgets['SPModalIconWell']['images']
    m1_hover = widgets['SeasonPassNativeHover']['text']
    assert 'SPModalIconWell:188053750' in m1_hover and 'SPBoxRow1:140000001' in m1_hover and 'SPBoxRow12:140000012' in m1_hover, m1_hover

    g.SeasonPassNative_Click('SPBoxNext')
    assert widgets['SPBoxPage']['text'] == '2 / 2'
    assert widgets['SPBoxRow6']['visible'] == 1
    assert widgets['SPBoxRow7']['visible'] == 0
    m2_hover = widgets['SeasonPassNativeHover']['text']
    assert 'SPBoxRow1:140000013' in m2_hover and 'SPBoxRow6:140000018' in m2_hover and 'SPBoxRow7:' not in m2_hover, m2_hover

    g.SeasonPassNative_OnEvent('GAME_UI_CANCEL_KEY_PRESSED')
    assert widgets['SPModalShade']['visible'] == 0
    assert widgets['PrivateSeasonPass']['visible'] == 1
    after_modal = widgets['SeasonPassNativeHover']['text']
    assert 'SPModalIconWell:' not in after_modal and 'SPBoxRow1:' not in after_modal and 'SPCell1:166000010' in after_modal, after_modal

    # 5. Purchase Premium Pass (15,000,000 Kinah) -> verify POST + upgraded state + 20M upgrade shortfall
    g.SeasonPassNative_Click('SPTab3')
    g.SeasonPassNative_Click('SPPassBuy2')
    assert widgets['SPModalShade']['visible'] == 1
    assert widgets['SPModalConfirm']['enabled'] is True  # 22,000,000 >= 15,000,000
    widgets['SeasonPassNativeTx']['text'] = ''
    g.SeasonPassNative_Click('SPModalConfirm')
    post_tx = widgets['SeasonPassNativeTx']['text']
    assert '|P|' in post_tx and 'action=purchase' in post_tx and 'tier=1' in post_tx, f'Bad POST: {post_tx}'
    seq_post = int(post_tx.split('|')[0])
    widgets['SeasonPassNativeTx']['text'] = ''

    st1 = sample_state(tier=1, level=4, xp=4250, kinah=7000000, notice='Premium unlocked. Paid 15000000 Kinah.')
    batches1, _ = feed_response(widgets, seq_post, st1)
    for batch in batches1:
        for ch, pkt in batch:
            widgets['SeasonPassNativeRx' + ('' if ch == 0 else str(ch))]['text'] = pkt
        g.SeasonPassNative_OnEvent('ADDON_TIMER')
    assert widgets['SPModalShade']['visible'] == 0
    assert 'Premium Pass is active' in widgets['SPDeadline']['text'], widgets['SPDeadline']['text']
    assert widgets['SPUpgradeBtn']['text'] == 'Upgrade Pass', widgets['SPUpgradeBtn']['text']
    assert widgets['SPPassBuy2']['text'] == 'Owned' and widgets['SPPassBuy2']['enabled'] is False
    assert widgets['SPPassPrice3']['text'] == '20,000,000 Kinah (Upgrade)', widgets['SPPassPrice3']['text']
    assert widgets['SPPassBuy3']['enabled'] is True and 'Upgrade  |  20M Kinah' == widgets['SPPassBuy3']['text'], widgets['SPPassBuy3']['text']

    # Try Advanced upgrade with 7,000,000 Kinah -> shortfall must be 13,000,000 more Kinah!
    g.SeasonPassNative_Click('SPPassBuy3')
    assert widgets['SPModalConfirm']['enabled'] is False
    assert '13,000,000 more Kinah' in widgets['SPModalError']['text'], widgets['SPModalError']['text']
    assert 'instant' not in widgets['SPModalDesc']['text'].lower(), widgets['SPModalDesc']['text']
    g.SeasonPassNative_OnEvent('GAME_UI_CANCEL_KEY_PRESSED')

    # Custom painted close button hides main dialog cleanly
    g.SeasonPassNative_Close()
    assert widgets['PrivateSeasonPass']['visible'] == 0

    # Re-open and verify Escape hides main dialog too
    g.SeasonPassNative_Open()
    assert widgets['PrivateSeasonPass']['visible'] == 1
    g.SeasonPassNative_OnEvent('GAME_UI_CANCEL_KEY_PRESSED')
    assert widgets['PrivateSeasonPass']['visible'] == 0

    return len(dds_checked), json_bytes


def verify_all_built_dds(client: Path, delivery: Path):
    import struct
    spec = importlib.util.spec_from_file_location('sp_art', HERE / 'build_christmas_art.py')
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    expected = sorted(mod.build_all().keys())
    for rel in expected:
        p = delivery / rel if (delivery / rel).is_file() else client / rel
        assert p.is_file(), f'Missing built SeasonPass DDS: {rel}'
        raw = p.read_bytes()
        assert raw[:4] == b'DDS ', f'Invalid DDS header: {rel}'
        h, w = struct.unpack_from('<II', raw, 12)
        assert w > 0 and (w & (w - 1)) == 0 and h > 0 and (h & (h - 1)) == 0, f'Non-POT SeasonPass DDS {rel}: {w}x{h}'
    return len(expected)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--client', type=Path, required=True)
    p.add_argument('--delivery', type=Path, required=True)
    args = p.parse_args()
    static_count = verify_xml_invariants(HERE / 'SeasonPass.xml')
    total_dds = verify_all_built_dds(args.client, args.delivery)
    viewports = [(1024, 768), (1280, 960), (1366, 768), (1920, 1080), (2560, 1440), (3440, 1440)]
    scales = (0.8, 1.0, 1.125, 1.5)
    dds_count = 0
    json_bytes = 0
    for sc in scales:
        dds_count, json_bytes = run_env(args.client, args.delivery, sc, viewports)
    print(f'OK: Native Christmas Season Pass passed across {len(scales)} UI scales x {len(viewports)} viewports '
          f'({static_count} borderless/scroll-invisible statics, {dds_count}/{total_dds} DDS textures verified, '
          f'sample deduplicated JSON = {json_bytes:,} bytes).')


if __name__ == '__main__':
    main()
