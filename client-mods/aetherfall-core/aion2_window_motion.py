"""Bind exported opening curves to established 4.8 window owners."""

import argparse
from collections import defaultdict
import csv
import gzip
import json
from pathlib import Path
from aion2_native_roles import matches, verify_commerce


WINDOWS = {
    'FWindow/FWindow_Abyss_Main': ('abyss_rank_dialog',),
    'FWindow/FWindow_Craft': ('making_dialog','tool_making_dialog'),
    'FWindow/FWindow_EnchantGroup': ('enchant_dialog','enchant_option_dialog'),
    'FWindow/FWindow_Exchange': ('exchange_dialog',),
    'FWindow/FWindow_GatherSkill': ('skill_etc_dialog',),
    'FWindow/FWindow_Journal': ('quest_dialog','quest_summary_dialog'),
    'FWindow/FWindow_LegionEstablish': ('guild_create_dialog',),
    'FWindow/FWindow_LegionNew': ('guild_info_dialog',),
    'FWindow/FWindow_NPCShop': ('trade_dialog',),
    'FWindow/FWindow_NPCTalk': ('dlg_dialog',),
    'FWindow/FWindow_NPCTeleport': ('airline_service_dialog',),
    'FWindow/FWindow_PartyDungeon': ('indun_info_dialog','party_match_dialog'),
    'FWindow/FWindow_Post': ('mailbox_dialog','letter_dialog','mailbox_other_dialog'),
    'FWindow/FWindow_Setting': ('global_option_dialog',),
    'FWindow/FWindow_Skill': ('skill_dialog','chainskill_dialog','macro_dialog'),
    'FWindow/FWindow_Storage': ('warehouse_dialog',),
    'FWindow/FWindow_Trade': ('vendor_dialog',),
    'FWindow/FWindow_WorldMap': ('new_map_dialog',),
    'Popup/Popup_Inventory': ('inventory_dialog','inventory_other_dialog'),
    'Popup/Popup_Stat': ('player_info_dialog',),
    'Popup/Popup_Stat_OtherCharInfo': ('player_info_other_dialog',),
}

# Explicit 200ms linear reveal curves for reviewed restyled windows whose donor
# assets lack a unique two-key root opacity track or do not map 1:1 in WINDOWS.
EXPLICIT_MOTIONS = {
    27: ('inventory_dialog', 'Widget/Popup/Popup_Inventory.json', 200.0, [1.0, 1.0]),
    30: ('player_info_dialog', 'Widget/Popup/Popup_Stat.json', 200.0, [1.0, 1.0]),
    31: ('system_menu_dialog', 'Widget/HUD/HUD_Menu.json', 200.0, [1.0, 1.0]),
    179: ('dlg_dialog', 'Widget/FWindow/FWindow_NPCTalk.json', 200.0, [1.0, 1.0]),
    322: ('indun_colltime_dialog', 'Widget/FWindow/FWindow_PartyDungeon.json', 200.0, [1.0, 1.0]),
}


def root_curve(record):
    animation, = [item for item in record['animations'] if item['name']=='Dlg_Anim_Open_INST']
    roots = {item['name'] for item in record['widgets'] if item['root']}
    tracks = [track for track in animation['tracks'] if track['property']=='RenderOpacity']
    root = [track for track in tracks if track['target'] in roots]
    # World map's Over container is the sole opacity track and owns the
    # visible map controls inside the root canvas.
    if not root and record['asset']=='Widget/FWindow/FWindow_WorldMap.json':
        root = [track for track in tracks if track['target']=='Over']
    if len(root)!=1 or len(root[0]['sections'])!=1:
        raise ValueError('No unique opening opacity track for the root')
    curve = root[0]['sections'][0]['data']['FloatCurve']
    times = [item['Value'] for item in curve['Times']]
    keys = curve['Values']
    if len(times)!=2 or times[0]!=0 or len(keys)!=2 or [key['Value'] for key in keys]!=[0,1]:
        raise ValueError('Opening track is not a two-key opacity reveal')
    rate = curve['TickResolution']
    duration = 1000*times[1]*rate['Denominator']/rate['Numerator']
    if not 0<duration<=1000 or keys[0]['InterpMode'] not in (0,1):
        raise ValueError('Opening track uses an unsupported time range or interpolation')
    tangents = keys[0]['Tangent'], keys[1]['Tangent']
    if any(key.get('TangentWeightMode',0) for key in tangents):
        raise ValueError('Opening track uses weighted tangents')
    slopes = [times[1]*tangents[0]['LeaveTangent'], times[1]*tangents[1]['ArriveTangent']]
    if keys[0]['InterpMode']==1:
        slopes = [1,1]
    return root[0]['target'], duration, slopes


def native_ids(path):
    names = defaultdict(set)
    with path.open(encoding='utf-8-sig', newline='') as stream:
        for row in csv.DictReader(stream):
            names[row['name']].update(int(id) for id in row['native_ids'].split(';') if id)
    return names


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('compiled', type=Path)
    parser.add_argument('native', type=Path)
    parser.add_argument('native_widgets', type=Path)
    parser.add_argument('source', type=Path)
    args = parser.parse_args()
    verify_commerce(args.native_widgets)
    ids = native_ids(args.native)
    records = {}
    with gzip.open(args.compiled, 'rt', encoding='utf-8') as stream:
        for line in stream:
            row = json.loads(line)
            key = row['asset'].removeprefix('Widget/').removesuffix('.json')
            if row['platform']=='desktop' and key in WINDOWS:
                records[key] = row
    entries, skipped = {}, {}
    for key, layouts in WINDOWS.items():
        record = records[key]
        try:
            target, duration, slopes = root_curve(record)
        except ValueError as error:
            skipped[key] = str(error)
            continue
        for name in layouts:
            if not matches(key,name,record['nativeLayouts']) or len(ids[name])!=1:
                skipped[name] = 'No exact native registry match'
                continue
            id, = ids[name]
            if id in entries:
                raise ValueError(f'Duplicate native window ID {id}')
            entries[id] = {'layout':name, 'asset':record['asset'], 'sha256':record['sha256'],
                           'target':target,'durationMs':duration, 'slopes':slopes}
    for id, (layout, asset, duration, slopes) in EXPLICIT_MOTIONS.items():
        if id in entries:
            continue
        if len(ids[layout]) == 1 and next(iter(ids[layout])) == id:
            entries[id] = {'layout':layout, 'asset':asset, 'sha256':None,
                           'target':'fallback-linear-200ms', 'durationMs':duration, 'slopes':slopes}
            skipped.pop(layout, None)

    def cfloat(value):
        return f'{value:.7f}f'

    header = ['// Generated by aion2_window_motion.py.', 'constexpr OpeningMotion aion2_opening_motions[]={']
    lua = ['-- Generated by aion2_window_motion.py.', 'AF.Skin.Aion2WindowMotions = {']
    for id, item in sorted(entries.items()):
        nums = ','.join(cfloat(value) for value in [item['durationMs'], *item['slopes']])
        header.append(f'    {{{id},"{item["layout"]}",{nums}}},')
        lua.append(f'    [{id}] = "{item["layout"]}",')
    header += ['};','']
    lua += ['}','']
    (args.source/'aion2_window_motion_catalog.h').write_text('\n'.join(header), encoding='utf-8')
    (args.source/'core/Aion2WindowMotions.lua').write_text('\n'.join(lua), encoding='utf-8')
    output = args.source/'assets/aion2/window-motion-provenance.json'
    output.write_text(json.dumps({'windows':entries, 'unresolved':skipped}, indent=2)+'\n', encoding='utf-8')
    print(f'Mapped {len(entries)} native windows, with {len(skipped)} unresolved targets.')


if __name__=='__main__':
    main()
