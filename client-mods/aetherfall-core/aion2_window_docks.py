"""Compile authored donor placements for existing, compact 4.8 windows."""

import argparse
from collections import defaultdict
import csv
import gzip
import hashlib
import json
from pathlib import Path
from aion2_native_roles import matches, verify_commerce
from codec import binary_xml, read_pak


# For each matched window, the donor layout provides either a point anchor,
# an aligned slot, or the left pane of an authored commerce row.
WINDOWS = {
    'inventory_dialog': ('Popup/Popup_Inventory', 'P_ItemTooltip_Inven', 'P_ItemTooltip_Inven'),
    'exchange_dialog': ('FWindow/FWindow_Exchange', 'Popup', 'Popup'),
    'airline_service_dialog': ('FWindow/FWindow_NPCTeleport', 'AionSizeBox_1', 'AionSizeBox_1'),
    'warehouse_dialog': ('FWindow/FWindow_Storage', 'P_ItemTooltip', 'Can_Contents'),
    'trade_dialog': ('FWindow/FWindow_NPCShop', 'P_ItemTooltip', 'Can_Contents'),
    'quest_dialog': ('FWindow/FWindow_Journal', 'HBox_Tab', 'HBox_Tab'),
    'mailbox_dialog': ('FWindow/FWindow_Post', 'HBox_Tab', 'HBox_Tab'),
    'skill_dialog': ('FWindow/FWindow_Skill', 'P_HBox_MainTab', 'P_HBox_MainTab'),
    'enchant_dialog': ('FWindow/FWindow_EnchantGroup', 'P_TabPanel', 'P_TabPanel'),
    'guild_info_dialog': ('FWindow/FWindow_LegionNew', 'HBox_Tab', 'VBox_Tab'),
    'vendor_dialog': ('FWindow/FWindow_Trade', None, 'Can_TabList'),
    'party_match_dialog': ('FWindow/FWindow_PartyDungeon', 'P_HBox_MainTab', 'Scroll_Tab'),
}

ALIGN = {'Left':0, 'Center':.5, 'Right':1, 'Top':0, 'Bottom':1}


def slot_axis(widget, axis):
    slot = widget['slotProperties'] or {}
    layout = slot.get('LayoutData')
    axis_key, size_key = ('Left','Right') if axis=='X' else ('Top','Bottom')
    if layout is not None:
        limits = layout.get('Anchors') or {}
        minimum = limits.get('Minimum', {}).get(axis,0)
        maximum = limits.get('Maximum', {}).get(axis,0)
        offset = layout.get('Offsets', {}).get(axis_key,0)
        pivot = layout.get('Alignment', {}).get(axis,0)
        if minimum==maximum:
            return minimum, offset, pivot
        if axis=='Y' and axis_key in layout.get('Offsets', {}):
            return minimum, offset, 0
        raise ValueError(f'Stretched slot with no {axis} placement at {widget["name"]}')
    field = 'HorizontalAlignment' if axis=='X' else 'VerticalAlignment'
    key = slot.get(field, '').rsplit('_',1)[-1]
    padding = slot.get('Padding') or {}
    if key in ALIGN:
        pivot = ALIGN[key]
        if pivot==1:
            return 1, -padding.get(size_key,0), 1
        if pivot==.5:
            return .5, (padding.get(axis_key,0)-padding.get(size_key,0))/2, .5
        return 0, padding.get(axis_key,0), 0
    if axis=='Y' and 'Top' in padding:
        return 0, padding['Top'], 0
    raise ValueError(f'Unsupported {axis} alignment at {widget["name"]}')


def named(record, name):
    widget, = (node for node in record['widgets'] if node['name']==name)
    return widget


def left_commerce_pane(record, widget):
    parent, = (node for node in record['widgets'] if node['index']==widget['parent'])
    inventory = named(record,'P_ItemTooltip_Inven')
    assert inventory['parent']==parent['index'] and parent['type']=='AionHorizontalBox'
    slots = [int(ref['ObjectPath'].rsplit('.',1)[-1]) for ref in parent['properties']['Slots']]
    assert slots.index(widget['slot']) < slots.index(inventory['slot'])
    return 0,0,0


def axis(record, name, dimension):
    if name is None:
        return None, None
    widget = named(record,name)
    values = (left_commerce_pane(record,widget) if dimension=='X' and name=='P_ItemTooltip'
              else slot_axis(widget,dimension))
    return values, {'widget':name,'index':widget['index'],'slot':widget['slot']}


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('compiled',type=Path)
    parser.add_argument('native',type=Path)
    parser.add_argument('native_widgets',type=Path)
    parser.add_argument('source',type=Path)
    parser.add_argument('--client',type=Path,required=True)
    args=parser.parse_args()
    verify_commerce(args.native_widgets)
    ids=defaultdict(set)
    with args.native.open(encoding='utf-8-sig',newline='') as stream:
        for row in csv.DictReader(stream):
            ids[row['name']].update(int(key) for key in row['native_ids'].split(';') if key)
    requested={asset for asset,_,_ in WINDOWS.values()}
    donor={}
    with gzip.open(args.compiled,'rt',encoding='utf-8') as stream:
        for line in stream:
            row=json.loads(line)
            key=row['asset'].removeprefix('Widget/').removesuffix('.json')
            if row['platform']=='desktop' and key in requested:
                donor[key]=row
    rows={}
    with read_pak(args.client/'L10N/enu/data/data.pak') as locale:
        for native,(asset,x_name,y_name) in WINDOWS.items():
            record=donor[asset]
            assert matches(asset,native,record['nativeLayouts']), native
            member=f'ui/game/{native}.xml'
            payload=locale.read(member)
            layout=binary_xml(payload)
            if layout.get('name')!=native or 'movable' not in layout.get('flag','').split(';'):
                raise ValueError(f'Expected a movable ENU dialog for {native}')
            key,=ids[native]
            x,x_source=axis(record,x_name,'X')
            y,y_source=axis(record,y_name,'Y')
            if key in rows:
                raise ValueError(f'Duplicate window ID {key}')
            rows[key]={'layout':native,'asset':record['asset'],'sha256':record['sha256'],
                       'nativeMember':member,'nativeSha256':hashlib.sha256(payload).hexdigest(),
                       'x':x,'y':y,'xSource':x_source,'ySource':y_source}

    def lua_axis(values):
        return '{'+', '.join(format(v,'g') for v in values)+'}' if values is not None else 'nil'

    lines=['-- Generated by aion2_window_docks.py.', 'AF.Skin.Aion2WindowDocks = {']
    for key,row in sorted(rows.items()):
        lines.append(f'    [{key}] = {{"{row["layout"]}", {lua_axis(row["x"])}, {lua_axis(row["y"])} }},')
    lines+=['}','']
    (args.source/'core/Aion2WindowDocks.lua').write_text('\n'.join(lines),encoding='utf-8')
    provenance=args.source/'assets/aion2/window-dock-provenance.json'
    provenance.write_text(json.dumps(rows,indent=2)+'\n',encoding='utf-8')
    print(f'Compiled donor docks for {len(rows)} native windows.')


if __name__=='__main__':
    main()
