"""Prepare and install Dynamic Events Phase 2 loot, ground chest and Warden Quartermaster client resources.

Follows the writing-on-wall update_loot.py and npc-restoration prepare.py pipelines:
- Clones native prototypes for Items.pak (11 custom items) and Npcs.pak (3 custom NPCs + 2 goodslists)
- Rebuilds bin64/AionIconBridge.index and verifies exact +11 item delta with zero existing changes
- Adds English item/NPC strings to L10N/ENU/data/data.pak and Data/Strings/Strings.pak
- Adds Warden Quartermaster dialog HTML pages to L10N/ENU/data/data.pak
- Preserves every unrelated compressed archive member and every unrelated XML record
- Requires normal client closure before installation and verifies Graphics, Custom Quests and Interface guards
"""
import argparse
import copy
from datetime import datetime, timezone
import hashlib
import importlib.util
import json
from pathlib import Path
import runpy
import shutil
import struct
import subprocess
import sys
import xml.etree.ElementTree as ET

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path.insert(0, str(ROOT / 'client-mods/dxvk'))
from client_ownership import independent as _owned_graphics

NATIVE = runpy.run_path(str(ROOT / 'client-mods/quest-red-journal/prepare.py'))
read_pak = NATIVE['read_pak']
binary_xml = NATIVE['binary_xml']
encode_binary_xml = NATIVE['encode_binary_xml']
encode_html = NATIVE['encode_html']
decode_html = NATIVE['decode_html']
extend_archive = NATIVE['extend_archive']
parts = NATIVE['parts']

ITEMS = 'Data/Items/Items.pak'
NPCS = 'Data/Npcs/Npcs.pak'
USA_NPCS = 'Data/USA/npcs/npcs.pak'
STRINGS = 'Data/Strings/Strings.pak'
ENGLISH = 'L10N/ENU/data/data.pak'
INDEX = 'bin64/AionIconBridge.index'
LEGACY_NPC_IDS = ('990181', '990182', '990183')


def valid_client_npc_id(nid):
    # Game.dll+0xa13ff6..0xa14029 silently drops client_npcs entries outside these ranges.
    return (150000 <= nid <= 299999) or (600000 <= nid <= 899999)


def sha_bytes(data):
    return hashlib.sha256(data).hexdigest()


def sha(path):
    return sha_bytes(path.read_bytes()) if path.exists() else None


def save(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, indent=2) + '\n', encoding='utf-8')


def copy_file(src, dst):
    dst.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(src, dst)


def normalize(node):
    return node.tag, tuple(sorted(node.attrib.items())), (node.text or ''), tuple(normalize(c) for c in node)


def set_field(node, key, value):
    child = node.find(key)
    if child is None:
        child = ET.SubElement(node, key)
    child.text = str(value)


def load_module(name, path):
    spec = importlib.util.spec_from_file_location(name, path)
    value = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(value)
    return value


def dialog_html(greeting):
    return (
        '<?xml version="1.0" encoding="UTF-16" ?>\r\n'
        '<HtmlPages>\r\n'
        '  <HtmlPage name="select_quest">\r\n'
        '    <Contents cdata="true">\r\n'
        '        <html>\r\n'
        '        <body>\r\n'
        '          <p>' + greeting + '</p>\r\n'
        '        </body>\r\n'
        '        </html>\r\n'
        '    </Contents>\r\n'
        '    <npcfuncs>\r\n'
        '      <trade_buy>Browse Warden\'s Mark Goods</trade_buy>\r\n'
        '    </npcfuncs>\r\n'
        '  </HtmlPage>\r\n'
        '  <HtmlPage name="select1">\r\n'
        '    <Contents cdata="true">\r\n'
        '        <html>\r\n'
        '        <body>\r\n'
        '          <p>' + greeting + '</p>\r\n'
        '        </body>\r\n'
        '        </html>\r\n'
        '    </Contents>\r\n'
        '    <Selects>\r\n'
        '      <Act href="HACTION_FINISH_DIALOG">"Farewell."</Act>\r\n'
        '    </Selects>\r\n'
        '  </HtmlPage>\r\n'
        '</HtmlPages>\r\n'
    )


def validate_server(catalog):
    static = ROOT / 'game-server/data/static_data'
    items_xml = ET.parse(static / 'items/item_templates.xml').getroot()
    by_item = {int(e.attrib['id']): e for e in items_xml}
    for item in catalog['items']:
        e = by_item.get(item['id'])
        assert e is not None, f"Missing server item_template {item['id']}"
        assert e.attrib.get('name') == item['name'], f"Server item name mismatch for {item['id']}"
        assert e.attrib.get('cName') == item['clientName'], f"Server item cName mismatch for {item['id']}"
        assert e.attrib.get('desc') == str(item['nameStringId']), f"Server item desc mismatch for {item['id']}"
        if 'markPrice' in item:
            acq = e.find('acquisition')
            assert acq is not None and acq.attrib.get('type') == 'REWARD', f"Missing REWARD acquisition for {item['id']}"
            assert acq.attrib.get('item') == str(catalog['currencyId']), f"Wrong currency on {item['id']}"
            assert acq.attrib.get('count') == str(item['markPrice']), f"Wrong price on {item['id']}"

    dec_xml = ET.parse(static / 'decomposable_items/decomposable_items.xml').getroot()
    dec_ids = {int(e.attrib['item_id']) for e in dec_xml if 'item_id' in e.attrib}
    for iid in (188099001, 188099002, 188099003, 188099004):
        assert iid in dec_ids, f"Missing decomposable_items entry {iid}"

    gl_xml = ET.parse(static / 'goodslists/goodslists.xml').getroot()
    by_gl = {int(e.attrib['id']): [int(c.attrib['id']) for c in e.findall('item')] for e in gl_xml if 'id' in e.attrib}
    for gl in catalog['goodslists']:
        assert by_gl.get(gl['id']) == gl['itemIds'], f"Server goodslist {gl['id']} mismatch"

    tl_xml = ET.parse(static / 'npc_trade_list.xml').getroot()
    by_tl = {int(e.attrib['npc_id']): (e.attrib.get('npc_type'), [int(c.attrib['id']) for c in e.findall('tradelist')])
             for e in tl_xml if 'npc_id' in e.attrib}
    npc_xml = ET.parse(static / 'npcs/npc_templates.xml').getroot()
    by_npc = {int(e.attrib['npc_id']): e for e in npc_xml if 'npc_id' in e.attrib}
    for npc in catalog['npcs']:
        assert valid_client_npc_id(npc['id']), f"Client Game.dll rejects NPC ID {npc['id']}"
        e = by_npc.get(npc['id'])
        assert e is not None, f"Missing server npc_template {npc['id']}"
        assert e.attrib.get('name_id') == str(npc['nameStringId']), f"Server npc name_id mismatch for {npc['id']}"
        if npc['role'] == 'chest':
            assert e.attrib.get('ai') == 'event_chest', f"Chest NPC {npc['id']} must use ai=event_chest"
        elif npc['role'] == 'quartermaster':
            assert e.attrib.get('title_id') == str(npc['titleStringId']), f"Quartermaster title_id mismatch {npc['id']}"
            assert by_tl.get(npc['id']) == ('REWARD', npc['goodslists']), f"Quartermaster trade_list mismatch {npc['id']}"
    for legacy in LEGACY_NPC_IDS:
        assert int(legacy) not in by_npc, f"Legacy client-rejected NPC {legacy} still in server npc_templates.xml"
        assert int(legacy) not in by_tl, f"Legacy client-rejected NPC {legacy} still in server npc_trade_list.xml"

    spawns = ET.parse(static / 'spawns/Npcs/Custom/Warden_Quartermasters.xml').getroot()
    spawn_ids = {int(s.attrib['npc_id']) for s in spawns.findall('.//spawn')}
    qm_ids = {n['id'] for n in catalog['npcs'] if n['role'] == 'quartermaster'}
    assert qm_ids.issubset(spawn_ids), f'Missing permanent Warden Quartermaster spawns: {qm_ids - spawn_ids}'
    for legacy in LEGACY_NPC_IDS:
        assert int(legacy) not in spawn_ids, f"Legacy client-rejected NPC {legacy} still in Warden_Quartermasters.xml"
    return True


def patch_pak(source_path, target_path, replacements, additions, table_ids, removed_ids=None):
    removed_ids = removed_ids or {}
    before = source_path.read_bytes()
    patched = extend_archive(before, replacements, additions)
    target_path.parent.mkdir(parents=True, exist_ok=True)
    target_path.write_bytes(patched)
    old, _, _, ov = parts(before)
    new, _, _, nv = parts(patched)
    assert ov == nv, f'Version changed on {source_path.name}'
    assert set(old) | set(additions) == set(new), f'Unexpected archive member delta on {source_path.name}'
    assert all(old[n][0] == new[n][0] for n in old if n not in replacements), f'Unrelated compressed member changed in {source_path.name}'
    with read_pak(source_path) as a, read_pak(target_path) as b:
        for member, ids in table_ids.items():
            orig = binary_xml(a.read(member))
            res = binary_xml(b.read(member))
            rem = set(removed_ids.get(member, ()))
            changed = set(ids) | rem
            untouched = {n.findtext('id'): normalize(n) for n in res if n.findtext('id') not in changed}
            expected = {n.findtext('id'): normalize(n) for n in orig if n.findtext('id') not in changed}
            assert untouched == expected, f'Unrelated XML row changed in {member}'
            res_ids = {n.findtext('id') for n in res}
            assert set(ids).issubset(res_ids), f'Missing added/updated IDs in {member}'
            assert not ((rem - set(ids)) & res_ids), f'Removed IDs still present in {member}'
            assert len(res) == len(expected) + len(ids), f'Row count mismatch in {member}'
        for name, raw in additions.items():
            assert b.read(name) == raw, f'Added member mismatch: {name}'
    return dict(
        changedMembers=sorted(replacements),
        addedMembers=sorted(additions),
        preservedCompressedMembers=len(old) - len(replacements),
        unrelatedTableRowsPreserved=True,
    )


def prepare(client, output):
    assert not output.exists() and not output.is_relative_to(ROOT) and not output.is_relative_to(client), 'Use a fresh external output folder'
    catalog = json.loads((HERE / 'catalog.json').read_text(encoding='utf-8'))
    validate_server(catalog)
    output.mkdir(parents=True)

    captured, writes = {}, []

    def watch(path):
        captured[str(path)] = sha(path)

    def stage_write(target, staged_source):
        watch(target)
        dst = output / 'payload' / str(len(writes))
        copy_file(staged_source, dst)
        writes.append(dict(
            target=str(target),
            relative=target.relative_to(client).as_posix(),
            stage=dst.relative_to(output).as_posix(),
            before=captured[str(target)],
            after=sha(dst),
        ))

    for rel in (ITEMS, NPCS, USA_NPCS, STRINGS, ENGLISH, INDEX, 'Mods/InstalledMods.json',
                'bin64/Game.dll', 'bin64/AetherfallCore.dll', 'bin64/AionIconBridge.dll',
                'Plugin/RelicCalc/RelicCalc.pak'):
        watch(client / rel)

    active = output / 'active'
    validation = {}
    changed_rel = []

    def build_item_node(proto, item):
        added = copy.deepcopy(proto)
        set_field(added, 'id', item['id'])
        set_field(added, 'name', item['clientName'])
        set_field(added, 'desc', item['nameKey'])
        set_field(added, 'desc_long', item['descriptionKey'])
        for tag in ('extra_currency_item', 'extra_currency_item_count', 'abyss_item', 'abyss_item_count', 'abyss_point'):
            node = added.find(tag)
            if node is not None:
                added.remove(node)
        for k, v in item.get('overrides', {}).items():
            set_field(added, k, v)
        if 'markPrice' in item:
            set_field(added, 'extra_currency_item', catalog['currencyClientName'])
            set_field(added, 'extra_currency_item_count', item['markPrice'])
        return added

    # 1. Patch Data/Items/Items.pak (skip rewrite when all 11 items already match identically)
    items_by_xml = {}
    for item in catalog['items']:
        items_by_xml.setdefault(item['xmlFile'], []).append(item)
    item_replacements = {}
    item_table_ids = {}
    with read_pak(client / ITEMS) as z:
        for xml_file, entries in items_by_xml.items():
            tree = binary_xml(z.read(xml_file))
            by_id = {n.findtext('id'): n for n in tree}
            by_name = {(n.findtext('name') or '').lower(): n.findtext('id') for n in tree}
            xml_changed = False
            for item in entries:
                proto = by_id.get(str(item['prototype']))
                assert proto is not None, f"Prototype {item['prototype']} not found in {xml_file}"
                expected = build_item_node(proto, item)
                existing = by_id.get(str(item['id']))
                if existing is not None:
                    if normalize(existing) == normalize(expected):
                        continue
                    tree[list(tree).index(existing)] = expected
                    xml_changed = True
                else:
                    assert item['clientName'].lower() not in by_name, f"Client item name already exists: {item['clientName']}"
                    tree.append(expected)
                    xml_changed = True
            if xml_changed:
                encoded = encode_binary_xml(tree)
                assert ET.tostring(binary_xml(encoded)) == ET.tostring(tree), f'Binary XML roundtrip failed: {xml_file}'
                item_replacements[xml_file] = encoded
                item_table_ids[xml_file] = {str(i['id']) for i in entries}
    if item_replacements:
        validation[ITEMS] = patch_pak(client / ITEMS, active / ITEMS, item_replacements, {}, item_table_ids)
        changed_rel.append(ITEMS)
    else:
        validation[ITEMS] = dict(alreadyUpToDate=True, verifiedItemIds=len(catalog['items']))

    # 2. Rebuild bin64/AionIconBridge.index if Items.pak changed or any custom item mapping is missing
    old_index = (client / INDEX).read_bytes()
    magic, old_count, textures, length, digest = struct.unpack_from('<8sIIQ32s', old_index)
    assert magic == b'AICON002' and length == (client / ITEMS).stat().st_size and digest == bytes.fromhex(sha(client / ITEMS))
    old_mapping = dict(struct.iter_unpack('<II', old_index[56:56 + old_count * 8]))
    index_up_to_date = (not item_replacements) and all(
        old_mapping.get(item['id']) == old_mapping.get(item['prototype']) for item in catalog['items']
    )
    if index_up_to_date:
        validation['nativeItemIconIndex'] = dict(alreadyUpToDate=True, verifiedItemIds=len(catalog['items']))
    else:
        if not item_replacements:
            copy_file(client / ITEMS, active / ITEMS)
        indexer = load_module('dyn_icon_index', ROOT / 'client-mods/native-icon-bridge/prepare_index.py')
        validation['nativeItemIconIndex'] = indexer.prepare(active, active / INDEX)
        new_index = (active / INDEX).read_bytes()
        _, new_count, new_textures, _, _ = struct.unpack_from('<8sIIQ32s', new_index)
        new_mapping = dict(struct.iter_unpack('<II', new_index[56:56 + new_count * 8]))
        expected_added = sum(1 for item in catalog['items'] if item['id'] not in old_mapping)
        assert new_count == old_count + expected_added and textures == new_textures, (old_count, new_count, textures, new_textures)
        for item in catalog['items']:
            assert new_mapping.get(item['id']) == old_mapping[item['prototype']], f"Icon mapping mismatch for {item['id']}"
        for k, v in old_mapping.items():
            assert new_mapping.get(k) == v, f'Existing icon mapping changed for {k}'
        for i in range(textures):
            a, b = 56 + old_count * 8 + i * 56, 56 + new_count * 8 + i * 56
            assert old_index[a + 4:a + 56] == new_index[b + 4:b + 56]
        changed_rel.append(INDEX)

    # 3. Patch Data/Npcs/Npcs.pak (client_npc_goodslist.xml + client_npcs_npc.xml) and Data/USA/npcs/npcs.pak
    # Note: cc.ini sets country code 1 (USA), so Game.dll+0x8eea0 opens Data/USA/npcs/npcs.pak's
    # client_npc_goodslist.xml INSTEAD of Data/Npcs/Npcs.pak's copy; both must carry 60020/60021.
    item_by_id = {i['id']: i for i in catalog['items']}
    gl_by_id = {g['id']: g for g in catalog['goodslists']}

    def ensure_goodslists(raw_goods):
        goods = binary_xml(raw_goods)
        by_gl_id = {n.findtext('id'): n for n in goods}
        native_descs = {n.findtext('desc') for n in goods}
        changed = False
        for gl in catalog['goodslists']:
            assert gl['description'] in native_descs, f"Unknown native goodslist desc: {gl['description']}"
            expected = ET.Element('client_npc_goodslist')
            for k, v in (('id', gl['id']), ('name', gl['name']), ('desc', gl['description']), ('use_category', gl['category'])):
                set_field(expected, k, v)
            listing = ET.SubElement(expected, 'goods_list')
            for iid in gl['itemIds']:
                set_field(ET.SubElement(listing, 'data'), 'item', item_by_id[iid]['clientName'])
            existing = by_gl_id.get(str(gl['id']))
            if existing is not None:
                if normalize(existing) == normalize(expected):
                    continue
                goods[list(goods).index(existing)] = expected
                changed = True
            else:
                goods.append(expected)
                changed = True
        if not changed:
            return None
        encoded = encode_binary_xml(goods)
        assert ET.tostring(binary_xml(encoded)) == ET.tostring(goods)
        return encoded

    def build_npc_node(proto, npc):
        added = copy.deepcopy(proto)
        set_field(added, 'id', npc['id'])
        set_field(added, 'name', npc['clientName'])
        set_field(added, 'desc', npc['nameKey'])
        for k, v in npc.get('overrides', {}).items():
            set_field(added, k, v)
        if npc['role'] == 'quartermaster':
            set_field(added, 'npc_title', npc['titleKey'])
            for tag in ('quest_ai_name', 'ment', 'trade_info', 'abyss_trade_info', 'extra_currency_trade_info'):
                old_node = added.find(tag)
                if old_node is not None:
                    added.remove(old_node)
            tabs = ET.SubElement(ET.SubElement(added, 'extra_currency_trade_info'), 'tab_list')
            for gid in npc['goodslists']:
                set_field(ET.SubElement(tabs, 'data'), 'etab', gl_by_id[gid]['name'])
        return added

    npc_replacements = {}
    npc_table_ids = {}
    npc_removed_ids = {}
    with read_pak(client / NPCS) as z:
        encoded_gl = ensure_goodslists(z.read('client_npc_goodslist.xml'))
        if encoded_gl is not None:
            npc_replacements['client_npc_goodslist.xml'] = encoded_gl
            npc_table_ids['client_npc_goodslist.xml'] = {str(g['id']) for g in catalog['goodslists']}

        orig_npcs_raw = z.read('client_npcs_npc.xml')
        npcs_tree = binary_xml(orig_npcs_raw)
        by_npc_id = {n.findtext('id'): n for n in npcs_tree}
        target_ids = {str(n['id']) for n in catalog['npcs']}
        remove_ids = set(LEGACY_NPC_IDS) | target_ids
        removed_legacy = set(LEGACY_NPC_IDS)
        built_npcs = []
        for npc in sorted(catalog['npcs'], key=lambda entry: entry['id']):
            assert valid_client_npc_id(npc['id']), f"Client Game.dll rejects NPC ID {npc['id']}"
            proto = by_npc_id.get(str(npc['prototype']))
            assert proto is not None, f"NPC prototype {npc['prototype']} not found in client_npcs_npc.xml"
            built_npcs.append((npc['id'], build_npc_node(proto, npc)))
        # Also migrate legacy 990180 (Protectors Hall Teleport Statue) if present and statue.json moved it to a valid ID.
        statue_spec_path = ROOT / 'client-mods/protectors-hall-statue/statue.json'
        migrated_statue = None
        if statue_spec_path.is_file():
            statue_spec = json.loads(statue_spec_path.read_text(encoding='utf-8'))
            statue_id = int(statue_spec['npcId'])
            if '990180' in by_npc_id and statue_id != 990180 and valid_client_npc_id(statue_id):
                statue_mod = load_module('protectors_hall_statue_prep', ROOT / 'client-mods/protectors-hall-statue/prepare.py')
                statue_mod.validate_server()
                statue_node = copy.deepcopy(by_npc_id['990180'])
                set_field(statue_node, 'id', statue_id)
                built_npcs.append((statue_id, statue_node))
                built_npcs.sort(key=lambda pair: pair[0])
                target_ids.add(str(statue_id))
                remove_ids.update({'990180', str(statue_id)})
                removed_legacy.add('990180')
                migrated_statue = f'990180->{statue_id}'
        already_clean = (
            not (removed_legacy & set(by_npc_id))
            and all(str(nid) in by_npc_id and normalize(by_npc_id[str(nid)]) == normalize(node) for nid, node in built_npcs)
        )
        if not already_clean:
            for child in list(npcs_tree):
                if child.findtext('id') in remove_ids:
                    npcs_tree.remove(child)
            # Insert in ascending numeric <id> order so client_npcs_npc.xml stays strictly sorted.
            for nid, node in built_npcs:
                insert_at = next(
                    (idx for idx, existing in enumerate(npcs_tree) if int(existing.findtext('id')) > nid),
                    len(npcs_tree),
                )
                npcs_tree.insert(insert_at, node)
            final_ids = [int(n.findtext('id')) for n in npcs_tree]
            assert final_ids == sorted(final_ids) and len(final_ids) == len(set(final_ids)), 'client_npcs_npc.xml is not strictly sorted/unique'
            assert not ({int(x) for x in removed_legacy} & set(final_ids)), f'Legacy NPC IDs still present: {removed_legacy}'
            assert all(valid_client_npc_id(nid) for nid in final_ids), 'client_npcs_npc.xml still contains Game.dll-rejected NPC IDs'
            encoded_npcs = encode_binary_xml(npcs_tree)
            assert ET.tostring(binary_xml(encoded_npcs)) == ET.tostring(npcs_tree)
            npc_replacements['client_npcs_npc.xml'] = encoded_npcs
            npc_table_ids['client_npcs_npc.xml'] = target_ids
            npc_removed_ids['client_npcs_npc.xml'] = removed_legacy
    if npc_replacements:
        validation[NPCS] = patch_pak(
            client / NPCS,
            active / NPCS,
            npc_replacements,
            {},
            npc_table_ids,
            npc_removed_ids,
        )
        validation[NPCS]['removedLegacyNpcIds'] = sorted(removed_legacy)
        validation[NPCS]['clientNpcsStrictlySorted'] = True
        validation[NPCS]['allClientNpcIdsGameDllValid'] = True
        if migrated_statue:
            validation[NPCS]['migratedStatueNpcId'] = migrated_statue
        changed_rel.append(NPCS)
    else:
        validation[NPCS] = dict(alreadyUpToDate=True, verifiedNpcIds=[n['id'] for n in catalog['npcs']])

    assert (client / USA_NPCS).is_file(), f'Missing regional USA goodslist archive: {USA_NPCS}'
    with read_pak(client / USA_NPCS) as z:
        usa_encoded_gl = ensure_goodslists(z.read('client_npc_goodslist.xml'))
    if usa_encoded_gl is not None:
        validation[USA_NPCS] = patch_pak(
            client / USA_NPCS,
            active / USA_NPCS,
            {'client_npc_goodslist.xml': usa_encoded_gl},
            {},
            {'client_npc_goodslist.xml': {str(g['id']) for g in catalog['goodslists']}},
        )
        changed_rel.append(USA_NPCS)
    else:
        validation[USA_NPCS] = dict(alreadyUpToDate=True, verifiedGoodslistIds=[g['id'] for g in catalog['goodslists']])

    # 4. Patch strings in L10N/ENU/data/data.pak (+ dialog HTMLs) and Data/Strings/Strings.pak (skip if up to date)
    item_strings = []
    for item in catalog['items']:
        item_strings.append((str(item['nameStringId']), item['nameKey'], item['name']))
        item_strings.append((str(item['descriptionStringId']), item['descriptionKey'], item['description']))
    npc_strings = []
    seen_npc_str = set()
    for npc in catalog['npcs']:
        npc_strings.append((str(npc['nameStringId']), npc['nameKey'], npc['name']))
        if 'titleStringId' in npc and str(npc['titleStringId']) not in seen_npc_str:
            seen_npc_str.add(str(npc['titleStringId']))
            npc_strings.append((str(npc['titleStringId']), npc['titleKey'], npc['title']))

    def ensure_strings(raw, rows):
        tree = binary_xml(raw)
        by_id = {n.findtext('id'): n for n in tree}
        by_key = {n.findtext('name'): n for n in tree}
        changed = False
        for sid, key, body in rows:
            existing = by_id.get(sid)
            if existing is not None:
                if existing.findtext('name') == key and existing.findtext('body') == body:
                    continue
                set_field(existing, 'name', key)
                set_field(existing, 'body', body)
                changed = True
            else:
                assert key not in by_key, f'String key collision: {sid} / {key}'
                node = ET.SubElement(tree, 'string')
                for k, v in (('id', sid), ('name', key), ('body', body)):
                    ET.SubElement(node, k).text = v
                changed = True
        if not changed:
            return None
        encoded = encode_binary_xml(tree)
        assert ET.tostring(binary_xml(encoded)) == ET.tostring(tree)
        return encoded

    dialog_expected = {}
    for npc in catalog['npcs']:
        if npc['role'] == 'quartermaster':
            html = dialog_html(npc['greeting'])
            raw = encode_html(html, Path(npc['dialogFile']).name)
            assert decode_html(raw, Path(npc['dialogFile']).name) == html
            dialog_expected[npc['dialogFile']] = raw

    en_replacements = {}
    en_additions = {}
    en_table_ids = {}
    with read_pak(client / ENGLISH) as z:
        members = set(z.namelist())
        enc_item_str = ensure_strings(z.read('strings/client_strings_item.xml'), item_strings)
        if enc_item_str is not None:
            en_replacements['strings/client_strings_item.xml'] = enc_item_str
            en_table_ids['strings/client_strings_item.xml'] = {r[0] for r in item_strings}
        enc_npc_str = ensure_strings(z.read('strings/client_strings_npc.xml'), npc_strings)
        if enc_npc_str is not None:
            en_replacements['strings/client_strings_npc.xml'] = enc_npc_str
            en_table_ids['strings/client_strings_npc.xml'] = {r[0] for r in npc_strings}
        for dpath, raw in dialog_expected.items():
            if dpath in members:
                if z.read(dpath) != raw:
                    en_replacements[dpath] = raw
            else:
                en_additions[dpath] = raw
    if en_replacements or en_additions:
        validation[ENGLISH] = patch_pak(
            client / ENGLISH,
            active / ENGLISH,
            en_replacements,
            en_additions,
            en_table_ids,
        )
        changed_rel.append(ENGLISH)
    else:
        validation[ENGLISH] = dict(alreadyUpToDate=True, verifiedStrings=len(item_strings) + len(npc_strings), verifiedDialogs=len(dialog_expected))

    str_replacements = {}
    str_table_ids = {}
    with read_pak(client / STRINGS) as z:
        enc_item_str = ensure_strings(z.read('client_strings_item.xml'), item_strings)
        if enc_item_str is not None:
            str_replacements['client_strings_item.xml'] = enc_item_str
            str_table_ids['client_strings_item.xml'] = {r[0] for r in item_strings}
        enc_npc_str = ensure_strings(z.read('client_strings_npc.xml'), npc_strings)
        if enc_npc_str is not None:
            str_replacements['client_strings_npc.xml'] = enc_npc_str
            str_table_ids['client_strings_npc.xml'] = {r[0] for r in npc_strings}
    if str_replacements:
        validation[STRINGS] = patch_pak(
            client / STRINGS,
            active / STRINGS,
            str_replacements,
            {},
            str_table_ids,
        )
        changed_rel.append(STRINGS)
    else:
        validation[STRINGS] = dict(alreadyUpToDate=True, verifiedStrings=len(item_strings) + len(npc_strings))

    for rel in changed_rel:
        stage_write(client / rel, active / rel)

    mods = json.loads((client / 'Mods/InstalledMods.json').read_text(encoding='utf-8-sig'))
    by_name = {e['relative'].casefold(): e for e in writes}
    seen_paths = set()
    for entries in mods.get('features', {}).values():
        for entry in entries:
            key = entry['path'].casefold()
            seen_paths.add(key)
            updated = by_name.get(key)
            if updated:
                entry.update(installedSha256=updated['after'], bytes=(output / updated['stage']).stat().st_size)
    # Register any newly modified native client PAK (such as Data/USA/npcs/npcs.pak) under NativeClientAssets.
    native_assets = mods.setdefault('features', {}).setdefault('NativeClientAssets', [])
    for e in writes:
        key = e['relative'].casefold()
        if key not in seen_paths and key.startswith('data/'):
            native_assets.append(dict(
                path=e['relative'],
                installedSha256=e['after'],
                bytes=(output / e['stage']).stat().st_size,
            ))
            seen_paths.add(key)
    mods_staged = output / 'metadata/Mods/InstalledMods.json'
    save(mods_staged, mods)
    stage_write(client / 'Mods/InstalledMods.json', mods_staged)

    assert _owned_graphics(client), 'Expected schema-2 independent Graphics ownership'
    assert all(sha(Path(p)) == v for p, v in captured.items()), 'Installed client baseline changed during preparation'

    manifest = dict(
        feature=catalog['feature'],
        originalOnly=True,
        client=str(client),
        itemIds=[i['id'] for i in catalog['items']],
        npcIds=[n['id'] for n in catalog['npcs']],
        goodslistIds=[g['id'] for g in catalog['goodslists']],
        files=writes,
        liveInputs=captured,
        sourceHashes={
            'client-mods/dynamic-events-loot/catalog.json': sha(HERE / 'catalog.json'),
            'client-mods/dynamic-events-loot/prepare.py': sha(HERE / 'prepare.py'),
        },
        validation=validation,
        installed=False,
        coreChanged=False,
        gameplayVerified=False,
    )
    save(output / 'manifest.json', manifest)
    print(f"Prepared {catalog['feature']}: {len(catalog['items'])} items, {len(catalog['npcs'])} NPCs, {len(catalog['goodslists'])} goodslists ({len(writes)} client files). Live client untouched.")


def closed():
    query = "Get-CimInstance Win32_Process -ErrorAction Stop | Where-Object { $_.Name -match '^(aion|aion_x64|aion_x86|aetherfall.*launcher)(\\.exe|\\.bin)$' } | Select-Object Name,ExecutablePath | ConvertTo-Json -Compress"
    result = subprocess.run(['powershell.exe', '-NoProfile', '-Command', query], capture_output=True, text=True, check=True)
    procs = json.loads(result.stdout) if result.stdout.strip() else []
    if isinstance(procs, dict):
        procs = [procs]
    if procs:
        raise RuntimeError('Close the Aion client and launcher normally before installation: ' + str(procs))
    return procs


def install(stage, backup):
    manifest = json.loads((stage / 'manifest.json').read_text(encoding='utf-8'))
    assert manifest['feature'] == 'dynamic-events-loot' and not manifest['installed']
    client = Path(manifest['client'])
    assert not backup.exists() and not backup.is_relative_to(ROOT) and not backup.is_relative_to(client), 'Use a fresh external backup folder'
    for rel, expected in manifest['sourceHashes'].items():
        assert sha(ROOT / rel) == expected, 'Source changed: ' + rel
    for path_str, expected in manifest['liveInputs'].items():
        assert sha(Path(path_str)) == expected, 'Live file changed since preparation: ' + path_str
    files = manifest['files']
    for e in files:
        assert Path(e['target']).is_relative_to(client)
        assert sha(stage / e['stage']) == e['after']
    closure_before = closed()
    backup.mkdir(parents=True)
    cq_ledger = client / 'Mods/CustomQuests/installed.json'
    cq_backup = backup / 'custom-quests-installed.before.json'
    copy_file(cq_ledger, cq_backup)
    cq_owned_before = json.loads(cq_ledger.read_text(encoding='utf-8-sig'))['Owned']
    for i, e in enumerate(files):
        if e['before'] is not None:
            copy_file(Path(e['target']), backup / 'files' / str(i))
            e['backup'] = str(backup / 'files' / str(i))
    targets = {e['target'].casefold() for e in files}
    preserved = {p: v for p, v in manifest['liveInputs'].items() if p.casefold() not in targets}
    receipt = dict(
        feature=manifest['feature'],
        status='prepared',
        originalOnly=True,
        stage=str(stage),
        files=files,
        closure=closure_before,
        preserved=preserved,
        validation=manifest['validation'],
        coreChanged=False,
        componentsStarted=False,
        gameplayVerified=False,
        repackChanged=False,
    )
    save(backup / 'receipt.json', receipt)
    receipt['closureBeforeCopy'] = closed()
    copied = []
    try:
        for e in files:
            assert sha(Path(e['target'])) == e['before'], 'Newer installed file detected: ' + e['target']
            copy_file(stage / e['stage'], Path(e['target']))
            copied.append(e)
        checks_mod = load_module('dyn_client_checks', ROOT / 'client-mods/aetherfall-core/install.py')
        receipt['clientChecks'] = checks_mod.checks(client, backup)
        assert all(c['rc'] == 0 for c in receipt['clientChecks'].values()), receipt['clientChecks']
        assert all(sha(Path(e['target'])) == e['after'] for e in files)
        assert all(sha(Path(p)) == v for p, v in preserved.items())
        assert json.loads(cq_ledger.read_text(encoding='utf-8-sig'))['Owned'] == cq_owned_before, 'Custom Quests Owned ledger changed'
    except Exception as error:
        receipt.update(status='failed', error=str(error))
        save(backup / 'receipt.json', receipt)
        closed()
        for e in reversed(copied):
            if sha(Path(e['target'])) == e['after']:
                copy_file(Path(e['backup']), Path(e['target']))
        if cq_backup.exists():
            copy_file(cq_backup, cq_ledger)
        receipt['status'] = 'rolled-back'
        save(backup / 'receipt.json', receipt)
        raise

    receipt.update(status='installed', installedAt=datetime.now(timezone.utc).isoformat(), copiedHashesVerified=len(files))
    save(backup / 'receipt.json', receipt)

    inventory_path = ROOT / 'docs/INSTALLED_MODS.json'
    inventory = json.loads(inventory_path.read_text(encoding='utf-8-sig'))
    known = {e['path'].casefold(): e for e in inventory['clientFiles']}
    for e in files:
        rel = e['relative']
        if rel.casefold() in known:
            known[rel.casefold()]['sha256'] = e['after']
        elif rel.casefold() == USA_NPCS.casefold():
            entry = dict(path=rel, sha256=e['after'])
            inventory['clientFiles'].append(entry)
            known[rel.casefold()] = entry
    if 'mods/customquests/installed.json' in known and cq_ledger.exists():
        known['mods/customquests/installed.json']['sha256'] = sha(cq_ledger)
    inventory['lastDynamicEventsLootDelivery'] = dict(
        installedAt=receipt['installedAt'],
        receipt=str(backup / 'receipt.json'),
        stage=str(stage),
        originalOnly=True,
        itemIds=manifest['itemIds'],
        npcIds=manifest['npcIds'],
        goodslistIds=manifest['goodslistIds'],
        coreChanged=False,
        gameplayAcceptance='Owner: Warden Marks, Raider Satchel decompose, named leader drops, ground chest interaction and Warden Quartermaster shop pending',
    )
    inventory.setdefault('clientReceipts', []).append(str(backup / 'receipt.json'))
    save(inventory_path, inventory)

    manifest.update(installed=True, receipt=str(backup / 'receipt.json'))
    save(stage / 'manifest.json', manifest)
    print(f"Installed {manifest['feature']}; {len(files)} client hashes and compatibility checks passed. Receipt: {backup / 'receipt.json'}")


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest='mode', required=True)
    prep = sub.add_parser('prepare')
    prep.add_argument('--client', type=Path, required=True)
    prep.add_argument('--output', type=Path, required=True)
    inst = sub.add_parser('install')
    inst.add_argument('--stage', type=Path, required=True)
    inst.add_argument('--backup', type=Path, required=True)
    args = parser.parse_args()
    if args.mode == 'prepare':
        prepare(args.client.resolve(strict=True), args.output.resolve())
    else:
        install(args.stage.resolve(strict=True), args.backup.resolve())
