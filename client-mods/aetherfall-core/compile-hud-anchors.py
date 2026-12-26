"""Compile authored Aion 2 point anchors for matched native HUD owners."""

import argparse
import hashlib
import json
from pathlib import Path


LAYER = 'HUD_Layer'
PLAYER = 'HUD_UserInfo'
SLOTS = {
    'chat': (LAYER, '100_EditableBox_Chat', 'Can_Over100'),
    'party': (LAYER, '180_EditableBox_PartyForce', 'Can_Over100'),
    'radar': (LAYER, '210_EditableBox_Minimap', 'Can_Over100'),
    'start': (LAYER, '120_EditableBox_Menu', 'Can_Over100'),
    'target': (LAYER, '170_EditableBox_Target', 'Can_Over100'),
    'target_assist': (LAYER, '173_EditableBox_TargetTarget', 'Can_Over100'),
    'target_buff': (LAYER, '175_EditableBox_TargetAbnormal', 'Can_Over100'),
    'skill_delay': (LAYER, '105_EditableBox_Gauge', 'Can_Over100'),
    'buff_status': (PLAYER, '192_EditableBox_AbnormalBuff', 'Can'),
    'debuff_status': (PLAYER, '191_EditableBox_AbnormalDebuff', 'Can'),
}


def field(data, prefix, axis, default=0):
    return float(data.get(prefix, {}).get(axis, default))


def locate(objects, asset, name, parent):
    prefix = '/Game/UI/Widget/HUD/' + asset + '.'

    def local_index(reference):
        path = reference.get('ObjectPath', '')
        suffix = path.removeprefix(prefix)
        return int(suffix) if path.startswith(prefix) and suffix.isdigit() else None

    matches = []
    for index, slot in enumerate(objects):
        if slot['Type'] != 'CanvasPanelSlot':
            continue
        props = slot.get('Properties', {})
        child = local_index(props.get('Content', {}))
        owner = local_index(props.get('Parent', {}))
        if child is None or owner is None:
            continue
        if objects[child]['Name'] == name and objects[owner]['Name'] == parent:
            matches.append((index, props['LayoutData']))
    if len(matches) != 1:
        raise ValueError(f'Expected one donor anchor for {asset}/{parent}/{name}')
    index, data = matches[0]
    minimum = tuple(field(data.get('Anchors', {}), 'Minimum', axis) for axis in ('X', 'Y'))
    maximum = tuple(field(data.get('Anchors', {}), 'Maximum', axis) for axis in ('X', 'Y'))
    if minimum != maximum:
        raise ValueError(f'{name} has a stretched anchor')
    left, top = (field(data, 'Offsets', side) for side in ('Left', 'Top'))
    pivot = tuple(field(data, 'Alignment', axis) for axis in ('X', 'Y'))
    return (*minimum, left, top, *pivot), index


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('widget_root', type=Path)
    parser.add_argument('output', type=Path)
    args = parser.parse_args()
    files = {name: args.widget_root/'HUD'/(name+'.json') for name in (LAYER, PLAYER)}
    objects = {name: json.loads(path.read_bytes()) for name, path in files.items()}
    anchors = {}
    evidence = {}
    for role, (asset, child, parent) in SLOTS.items():
        anchor, index = locate(objects[asset], asset, child, parent)
        anchors[role] = anchor
        evidence[role] = {'asset': asset, 'slot': index, 'name': child, 'parent': parent}
    health, health_slot = locate(objects[PLAYER], PLAYER, '194_EditableBox_HP', 'Can')
    mana, mana_slot = locate(objects[PLAYER], PLAYER, '193_EditableBox_MP', 'Can')
    if health[:2] != mana[:2] or health[3] != mana[3]:
        raise ValueError('Player gauge pair no longer shares its donor dock')
    anchors['basic_status'] = (*health[:2], (health[2]+mana[2])/2, health[3], .5, 0)
    evidence['basic_status'] = {'asset': PLAYER, 'healthSlot': health_slot, 'manaSlot': mana_slot}
    # Align the stock cast gauge to the nested donor cast widget's bottom edge.
    cast, cast_slot = locate(objects[LAYER], LAYER, 'SkillCasting', 'Can_Gauge')
    group = anchors['skill_delay']
    if cast[:2] != (.5, 1) or cast[4:] != (.5, 1) or group[4:] != (.5, 1):
        raise ValueError('Cast-gauge layout no longer composes on the bottom-center anchor')
    anchors['skill_delay'] = (*group[:2], group[2]+cast[2], group[3]+cast[3], *group[4:])
    evidence['skill_delay']['childSlot'] = cast_slot

    rows = ['-- Generated from donor HUD canvas slots by compile-hud-anchors.py.',
            'AF.Skin.Aion2Anchors = {']
    for role, values in sorted(anchors.items()):
        row = ', '.join(format(value, 'g') for value in values)
        rows.append(f'    {role} = {{{row}}},')
    rows.append('}')
    (args.output/'Aion2Anchors.lua').write_text('\n'.join(rows)+'\n', encoding='utf-8')
    record = {'inputs': {name: hashlib.sha256(path.read_bytes()).hexdigest()
                         for name, path in files.items()}, 'anchors': anchors, 'sourceSlots': evidence}
    (args.output/'hud-anchor-provenance.json').write_text(json.dumps(record, indent=2)+'\n', encoding='utf-8')
    print(f'Compiled {len(anchors)} donor anchors for native HUD owners.')


if __name__ == '__main__':
    main()
