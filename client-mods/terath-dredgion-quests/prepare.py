"""Align client Terath Dredgion quest max-level caps (30600-30604, 30610-30614) with server.

Server quest_data.xml raised maxlevel_permitted from 60 to 65 for all 10 active
Terath Dredgion quests on 26 Dec 2026 so Lv 61-65 players can take and complete
them. Client Data/Quest/Quest.pak -> quest.xml and Data/Special01/Quest/Quest.pak
-> quest_special01.xml (loaded by Game.dll 0x99100 when [0x134e410] != 0) must
both raise maxlevel_permitted to 65 so Lv 61-65 characters keep quest icons /
level-eligibility markers in normal and special-server modes.

Stages quest archives only; never modifies the live client.
All unrelated quest records and all untouched compressed PAK members (including
central metadata apart from relocated offsets) are preserved byte-identically.
"""
import argparse
import hashlib
import json
from pathlib import Path
import sys
from xml.etree import ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'client-mods/expanded-warehouse'))
sys.path.insert(0, str(ROOT / 'client-mods/bundle-opening'))
from codec import binary_xml, encode_binary_xml, read_pak
from prepare_client import parts, rebuild

QUEST_ARCHIVE = 'Data/Quest/Quest.pak'
QUEST_ENTRY = 'quest.xml'
SPECIAL01_ARCHIVE = 'Data/Special01/Quest/Quest.pak'
SPECIAL01_ENTRY = 'quest_special01.xml'
TARGETS = (
    (QUEST_ARCHIVE, QUEST_ENTRY),
    (SPECIAL01_ARCHIVE, SPECIAL01_ENTRY),
)
SERVER_QUEST_XML = ROOT / 'game-server/data/static_data/quest_data/quest_data.xml'

# Active Terath Dredgion quests (Elyos 30600-30604, Asmodians 30610-30614).
# Unused retail Lv 61-65 duplicates 80601-80610 already have min=61, max=65.
TERATH_QUEST_IDS = (
    '30600', '30601', '30602', '30603', '30604',
    '30610', '30611', '30612', '30613', '30614',
)
DUPLICATE_61_65_IDS = tuple(str(qid) for qid in range(80601, 80611))

RACE_MAP = {
    'ELYOS': 'pc_light',
    'ASMODIANS': 'pc_dark',
}


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def verify_server_alignment(server_root: ET.Element, client_tree: ET.Element, ids=TERATH_QUEST_IDS) -> dict:
    by_id = {q.findtext('id'): q for q in client_tree}
    report = {}
    for qid in ids:
        sq = server_root.find(f"quest[@id='{qid}']")
        assert sq is not None, f'Missing server quest {qid}'
        cq = by_id.get(qid)
        assert cq is not None, f'Missing client quest {qid}'
        s_race = sq.get('race_permitted')
        assert RACE_MAP.get(s_race) == cq.findtext('race_permitted'), f'Race mismatch for Q{qid}'
        s_min = sq.get('minlevel_permitted')
        s_max = sq.get('maxlevel_permitted')
        s_rep = sq.get('max_repeat_count')
        assert s_min == cq.findtext('minlevel_permitted'), f'Min level mismatch for Q{qid}'
        assert s_rep == cq.findtext('max_repeat_count'), f'Repeat count mismatch for Q{qid}'
        assert s_max == '65', f'Expected server maxlevel_permitted=65 for Q{qid}, got {s_max!r}'
        report[qid] = {
            'name': sq.get('name'),
            'race': s_race,
            'minlevel_permitted': s_min,
            'maxlevel_permitted': s_max,
            'client_level': cq.findtext('client_level'),
        }
    return report


def check_custom_quests_isolation(client: Path, target_ids: set[str]) -> list[str]:
    state_path = client / 'Mods/CustomQuests/installed.json'
    if not state_path.is_file():
        return []
    state = json.loads(state_path.read_text(encoding='utf-8-sig'))
    owned_qids = sorted(k[2:] for k in state.get('Owned', {}) if k.startswith('q:'))
    overlap = target_ids.intersection(owned_qids)
    assert not overlap, f'Terath quests overlap CustomQuests owned records: {sorted(overlap)}'
    return owned_qids


def verify_pak_preservation(original: bytes, patched: bytes, expected_quest_xml: bytes, expected_names: list[str], quest_entry: str = QUEST_ENTRY) -> dict:
    old_local, old_central, old_end, old_ver = parts(original)
    new_local, new_central, new_end, new_ver = parts(patched)
    assert old_ver == new_ver, f'PAK version changed: {old_ver} -> {new_ver}'
    assert list(old_local) == list(new_local) == expected_names, 'PAK member order changed'
    assert list(old_central) == list(new_central) == expected_names, 'PAK central order changed'
    assert old_end[:8] == new_end[:8] and old_end[16:] == new_end[16:] or len(old_end) == len(new_end), 'Unexpected EOCD length change'
    assert old_end[8:12] == new_end[8:12], 'EOCD entry count changed'

    preserved_members = []
    for name in expected_names:
        if name == quest_entry:
            continue
        assert old_local[name][0] == new_local[name][0], f'Untouched compressed local entry changed: {name}'
        # Bytes 42..46 in central directory header store relativeOffsetOfLocalHeader.
        assert old_central[name][:42] == new_central[name][:42], f'Untouched central metadata changed: {name}'
        assert old_central[name][46:] == new_central[name][46:], f'Untouched central metadata changed: {name}'
        preserved_members.append(name)

    with read_pak_bytes(patched) as check:
        assert check.namelist() == expected_names
        assert check.testzip() is None
        assert check.read(quest_entry) == expected_quest_xml
    with read_pak_bytes(original) as orig_zip, read_pak_bytes(patched) as new_zip:
        for name in preserved_members:
            assert orig_zip.read(name) == new_zip.read(name), f'Decoded payload changed: {name}'

    return {'pakVersion': new_ver, 'preservedMembers': preserved_members}


def read_pak_bytes(data: bytes):
    import tempfile
    with tempfile.NamedTemporaryFile(suffix='.pak', delete=False) as tmp:
        tmp.write(data)
        tmp_path = Path(tmp.name)
    try:
        zf = read_pak(tmp_path)
    finally:
        tmp_path.unlink(missing_ok=True)
    return zf


def find_unexpected_special_paks(client: Path) -> list[str]:
    data_dir = client / 'Data'
    if not data_dir.is_dir():
        return []
    known = {rel.lower() for rel, _ in TARGETS}
    unexpected = []
    for candidate in sorted(data_dir.glob('Special*/Quest/Quest.pak')):
        rel = candidate.relative_to(client).as_posix()
        if rel.lower() not in known:
            unexpected.append(rel)
    return unexpected


def _prepare_archive(client: Path, output: Path, rel: str, quest_entry: str, server_root: ET.Element, target_set: set[str], custom_owned: list[str], require_custom_owned: bool) -> dict:
    archive = client / rel
    assert archive.is_file(), f'Missing quest archive: {rel}'
    original = archive.read_bytes()

    with read_pak(archive) as source:
        names = source.namelist()
        assert quest_entry in names, f'{quest_entry} missing from {rel}'
        infos = {entry.filename: entry for entry in source.infolist()}
        raw_quest_xml = source.read(quest_entry)
        tree = binary_xml(raw_quest_xml)
        before_elems = [ET.tostring(q) for q in tree]

        # Cross-check active 306xx quests and untouched 806xx duplicates against server.
        server_report = verify_server_alignment(server_root, tree, TERATH_QUEST_IDS)
        verify_server_alignment(server_root, tree, DUPLICATE_61_65_IDS)

        changes = {}
        seen = set()
        for index, quest in enumerate(tree):
            qid = quest.findtext('id')
            if qid not in target_set:
                continue
            seen.add(qid)
            max_el = quest.find('maxlevel_permitted')
            assert max_el is not None, f'{rel} Q{qid} missing maxlevel_permitted'
            old_val = max_el.text
            assert old_val in ('60', '65'), f'Unexpected maxlevel_permitted for {rel} Q{qid}: {old_val!r}'
            if old_val != '65':
                max_el.text = '65'
            changes[qid] = {
                'name': server_report[qid]['name'],
                'race': server_report[qid]['race'],
                'minlevel_permitted': server_report[qid]['minlevel_permitted'],
                'client_level': server_report[qid]['client_level'],
                'before_maxlevel_permitted': old_val,
                'after_maxlevel_permitted': '65',
            }
            expected = ET.fromstring(before_elems[index])
            expected.find('maxlevel_permitted').text = '65'
            assert ET.tostring(quest) == ET.tostring(expected), f'Unexpected field change on {rel} Q{qid}'

        assert seen == target_set, f'Missing quests in {rel}: {sorted(target_set - seen)}'
        for index, quest in enumerate(tree):
            if quest.findtext('id') not in target_set:
                assert ET.tostring(quest) == before_elems[index], f'Unrelated quest changed in {rel}: {quest.findtext("id")}'

        changed_count = sum(1 for v in changes.values() if v['before_maxlevel_permitted'] != v['after_maxlevel_permitted'])
        if changed_count:
            encoded = encode_binary_xml(tree)
            roundtrip = binary_xml(encoded)
            assert ET.tostring(roundtrip) == ET.tostring(tree), f'Native binary XML roundtrip failed for {rel}'
            patched, _ = rebuild(original, {quest_entry: encoded}, infos)
            expected_entry_bytes = encoded
        else:
            patched = original
            expected_entry_bytes = raw_quest_xml
        pak_info = verify_pak_preservation(original, patched, expected_entry_bytes, names, quest_entry)

    # Confirm patched archive keeps every CustomQuests owned quest intact when present.
    with read_pak_bytes(patched) as check:
        checked_tree = binary_xml(check.read(quest_entry))
        by_id = {q.findtext('id'): q for q in checked_tree}
        for qid in TERATH_QUEST_IDS:
            assert by_id[qid].findtext('maxlevel_permitted') == '65', f'Staged {rel} Q{qid} maxlevel_permitted != 65'
        for qid in DUPLICATE_61_65_IDS:
            assert by_id[qid].findtext('minlevel_permitted') == '61'
            assert by_id[qid].findtext('maxlevel_permitted') == '65'
        if require_custom_owned:
            for qid in custom_owned:
                assert qid in by_id, f'CustomQuests owned quest missing in {rel}: Q{qid}'
        if 'data_driven_quest.xml' in names:
            ddq = binary_xml(check.read('data_driven_quest.xml'))
            assert not any(el.findtext('id') in target_set for el in ddq), f'Unexpected 306xx entry in {rel}|data_driven_quest.xml'

    staged = output / rel
    staged.parent.mkdir(parents=True, exist_ok=True)
    staged.write_bytes(patched)

    return {
        'path': rel,
        'entry': quest_entry,
        'staged': str(staged),
        'beforeSha256': sha256(original),
        'afterSha256': sha256(patched),
        'beforeBytes': len(original),
        'afterBytes': len(patched),
        'pakVersion': pak_info['pakVersion'],
        'changedQuests': changes,
        'changedQuestCount': changed_count,
        'totalQuests': len(before_elems),
        'otherQuestsPreserved': len(before_elems) - len(target_set),
        'preservedMembers': pak_info['preservedMembers'],
    }


def prepare(client: Path, output: Path, server_xml: Path = SERVER_QUEST_XML) -> dict:
    assert not output.exists(), f'Use a fresh staging directory: {output}'
    assert client != output and client not in output.parents, 'Stage outside the client folder'

    unexpected = find_unexpected_special_paks(client)
    assert not unexpected, f'Unexpected Special* Quest.pak archives found: {unexpected}'

    server_root = ET.parse(server_xml).getroot()
    target_set = set(TERATH_QUEST_IDS)
    custom_owned = check_custom_quests_isolation(client, target_set)

    archives = []
    for rel, quest_entry in TARGETS:
        if rel == SPECIAL01_ARCHIVE and not (client / rel).is_file():
            continue
        archives.append(_prepare_archive(
            client, output, rel, quest_entry, server_root, target_set, custom_owned,
            require_custom_owned=(rel == QUEST_ARCHIVE),
        ))

    primary = archives[0]
    manifest = {
        'feature': 'terath-dredgion-lv61-65-quest-icons-v2',
        'client': str(client),
        'serverQuestXml': str(server_xml),
        'path': primary['path'],
        'staged': primary['staged'],
        'beforeSha256': primary['beforeSha256'],
        'afterSha256': primary['afterSha256'],
        'beforeBytes': primary['beforeBytes'],
        'afterBytes': primary['afterBytes'],
        'pakVersion': primary['pakVersion'],
        'changedQuests': primary['changedQuests'],
        'changedQuestCount': primary['changedQuestCount'],
        'totalQuests': primary['totalQuests'],
        'otherQuestsPreserved': primary['otherQuestsPreserved'],
        'preservedMembers': primary['preservedMembers'],
        'archives': archives,
        'totalChangedQuestCount': sum(a['changedQuestCount'] for a in archives),
        'customQuestsOwnedChecked': custom_owned,
        'lifecyclePerformed': False,
    }
    (output / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n', encoding='utf-8')
    return manifest


def verify_staged(client: Path, output: Path, server_xml: Path = SERVER_QUEST_XML) -> dict:
    manifest = json.loads((output / 'manifest.json').read_text(encoding='utf-8'))
    archives = manifest.get('archives') or [{
        'path': manifest['path'],
        'entry': QUEST_ENTRY,
        'beforeSha256': manifest['beforeSha256'],
        'afterSha256': manifest['afterSha256'],
        'totalQuests': manifest['totalQuests'],
    }]
    server_root = ET.parse(server_xml).getroot()
    target_set = set(TERATH_QUEST_IDS)
    for rec in archives:
        rel = rec['path']
        quest_entry = rec['entry']
        archive = client / rel
        staged = output / rel
        original = archive.read_bytes()
        patched = staged.read_bytes()
        assert sha256(original) == rec['beforeSha256'], f'Live {rel} hash differs from staged baseline'
        assert sha256(patched) == rec['afterSha256'], f'Staged {rel} hash differs from manifest'
        with read_pak(archive) as orig_zip, read_pak(staged) as new_zip:
            names = orig_zip.namelist()
            old_tree = binary_xml(orig_zip.read(quest_entry))
            new_tree = binary_xml(new_zip.read(quest_entry))
            assert len(old_tree) == len(new_tree) == rec['totalQuests']
            verify_server_alignment(server_root, new_tree, TERATH_QUEST_IDS)
            verify_server_alignment(server_root, new_tree, DUPLICATE_61_65_IDS)
            for old_q, new_q in zip(old_tree, new_tree):
                qid = old_q.findtext('id')
                assert qid == new_q.findtext('id')
                if qid in target_set:
                    assert new_q.findtext('maxlevel_permitted') == '65'
                    old_q.find('maxlevel_permitted').text = '65'
                assert ET.tostring(old_q) == ET.tostring(new_q), f'Unexpected diff in {rel} Q{qid}'
            verify_pak_preservation(original, patched, new_zip.read(quest_entry), names, quest_entry)
    return manifest


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--client', required=True, type=Path)
    parser.add_argument('--output', required=True, type=Path)
    parser.add_argument('--server-xml', type=Path, default=SERVER_QUEST_XML)
    parser.add_argument('--verify-only', action='store_true')
    args = parser.parse_args()
    client = args.client.resolve(strict=True)
    output = args.output.resolve()
    server_xml = args.server_xml.resolve(strict=True)
    manifest = verify_staged(client, output, server_xml) if args.verify_only else prepare(client, output, server_xml)
    print(json.dumps(manifest, indent=2))


if __name__ == '__main__':
    main()
