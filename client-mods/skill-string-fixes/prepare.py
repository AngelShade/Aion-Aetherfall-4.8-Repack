"""Fix broken native English skill tooltip placeholders in L10N/ENU/data/data.pak."""
import argparse
import hashlib
import json
import sys
from pathlib import Path
from xml.etree import ElementTree as ET

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path.insert(0, str(ROOT / 'client-mods/dxvk'))
sys.path.insert(0, str(ROOT / 'client-mods/expanded-warehouse'))
sys.path.insert(0, str(ROOT / 'client-mods/bundle-opening'))
sys.path.insert(0, str(ROOT / 'client-mods/transmog-menu'))
from client_ownership import independent as _owned_graphics, verify as _verify_graphics  # noqa: E402
from codec import binary_xml, encode_binary_xml, read_pak  # noqa: E402
from graphics_compat import owned_renderer_backup  # noqa: E402
from prepare_client import parts, rebuild  # noqa: E402

RELATIVE = 'L10N/ENU/data/data.pak'
MEMBER = 'strings/client_strings_skill.xml'
FIXES = {
    '2287657': (
        'STR_SKILLN_FI_BerserkStance_DESC',
        'Increases your [%e1.StatUp.StatName] by [%e1.StatUp.Value]%% for [%e1.StatUp.RemainTime] '
        'while decreasing your [%e2.StatDown.StatName] by [%e2.StatDown.Value ]and '
        '[%e3.StatDown.StatName] by [%e3.StatDown.Value]%%.',
        'Increases your [%e1.StatUp.StatName] by [%e1.StatUp.Value]%% for [%e1.StatUp.RemainTime] '
        'while decreasing your [%e2.StatDown.StatName] by [%e2.StatDown.Value] and '
        '[%e3.StatDown.StatName] by [%e3.StatDown.Value]%%.',
    ),
    '2287218': (
        'STR_SKILLN_AS_StrikingIntention_DESC',
        'Boosts the effect of any [%e1.OneTimeBoostSkillAttack.AttackType] used right after a skill by '
        '[%e1.OneTimeBoostSkillAttack.BonusRate]%%, and increases your [%e2.StatUp.StatName] by '
        '[%e2.StatUp.Value, and [%e2.StatUp.StatName2] ] by [%e2.StatUp.Value2], and also boosts your '
        '[%e2.StatUp.StatName3], [%e3.StatUp.StatName], and [%e3.StatUp.StatName2] by [%e2.StatUp.Value3]. '
        'Lasts for [%e1.OneTimeBoostSkillAttack.RemainTime].',
        'Boosts the effect of any [%e1.OneTimeBoostSkillAttack.AttackType] used right after a skill by '
        '[%e1.OneTimeBoostSkillAttack.BonusRate]%%, and increases your [%e2.StatUp.StatName] by '
        '[%e2.StatUp.Value], and [%e2.StatUp.StatName2] by [%e2.StatUp.Value2], and also boosts your '
        '[%e2.StatUp.StatName3], [%e3.StatUp.StatName], and [%e3.StatUp.StatName2] by [%e2.StatUp.Value3]. '
        'Lasts for [%e1.OneTimeBoostSkillAttack.RemainTime].',
    ),
    '2287073': (
        'STR_SkillN_KN_CounterOffensive_Abnormal',
        'Increases [%e1.StatUp.StatName] by [%e1.StatUp.Value]%%, [%e1.StatUp.StatName2]  by '
        '[%e1.StatUp.Value2, and [%e1.StatUp.StatName3] by [%e1.StatUp.Value3].',
        'Increases [%e1.StatUp.StatName] by [%e1.StatUp.Value]%%, [%e1.StatUp.StatName2] by '
        '[%e1.StatUp.Value2], and [%e1.StatUp.StatName3] by [%e1.StatUp.Value3].',
    ),
    '2287038': (
        'STR_SkillN_KN_BloodySlash_DESC',
        'Consumes your HP to inflict [%e1.SkillATK_Instant.MinDamage] - [%e1.SkillATK_Instant.MaxDamage] '
        'physical damage on a target within [%First_Target_Valid_Distance]m. Inflicts an additional '
        '[%e1.SpellATK_Instant.AddDamage] damage if the target is a Balaur.\r\nRepeat Activation 3 times.',
        'Consumes your HP to inflict [%e1.SkillATK_Instant.MinDamage] - [%e1.SkillATK_Instant.MaxDamage] '
        'physical damage on a target within [%First_Target_Valid_Distance]m. Inflicts an additional '
        '[%e1.SkillATK_Instant.AddDamage] damage if the target is a Balaur.\r\nRepeat Activation 3 times.',
    ),
    '2286938': (
        'STR_SkillN_KN_InvinsibleShield_Abnormal',
        'Can block [%e1.AlwaysDodge.Count] attacks with shield defense.',
        'Can block [%e1.AlwaysBlock.Count] attacks with shield defense.',
    ),
    '2286607': (
        'STR_SKILLN_GU_SurvivalInstinct_DESC',
        'Removes 2 abnormal conditions and increases [%e2.StatUp.StatName] by [%e2.StatUp.Value]%% '
        'for [%e2.StatUp.RemainTime].',
        'Removes 2 abnormal conditions and increases [%e3.StatUp.StatName] by [%e3.StatUp.Value]%% '
        'for [%e3.StatUp.RemainTime].',
    ),
    '2286608': (
        'STR_SKILLN_GU_SurvivalInstinct_Abnormal',
        '[%e2.StatUp.StatName] has increased by [%e2.StatUp.Value]%%.',
        '[%e3.StatUp.StatName] has increased by [%e3.StatUp.Value]%%.',
    ),
    '2286616': (
        'STR_SKILLN_Gu_RapidStance_Abnormal',
        '[%e1.StatUp.StatName] has increased by [%e1.StatUp.Value]%%.',
        '[%e1.StatBoost.StatName] has increased by [%e1.StatBoost.RateValue]%%.',
    ),
    '2287483': (
        'STR_SKILLN_EL_Disenchantment_DESC',
        'Removes [%e1.DispelBuff.Value] moderate magical buffs and Spiritmaster debuffs from a target '
        'within [%First_Target_Valid_Distance]m and from enemies within 25m of the target.',
        'Removes [%e1.DispelBuffCounterATK.DispelCount] moderate magical buffs and Spiritmaster debuffs '
        'from a target within [%First_Target_Valid_Distance]m and from enemies within 25m of the target.',
    ),
}


def sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def load_json(path: Path):
    return json.loads(path.read_text(encoding='utf-8-sig'))


def patch_archive(path: Path):
    raw = path.read_bytes()
    with read_pak(path) as source:
        native = source.read(MEMBER)
        root = binary_xml(native)
        before_rows = list(root.iter('string'))
        assert encode_binary_xml(root) == native, 'Native client_strings_skill.xml roundtrip failed'
        matched = set()
        for row in before_rows:
            sid = row.findtext('id')
            if sid not in FIXES:
                continue
            expected_name, broken_body, fixed_body = FIXES[sid]
            assert row.findtext('name') == expected_name, f'Unexpected skill string name for {sid}'
            body = row.find('body')
            assert body is not None and body.text in (broken_body, fixed_body), (
                f'Unexpected skill string body for {sid}: {body.text if body is not None else None!r}'
            )
            body.text = fixed_body
            matched.add(sid)
        assert matched == set(FIXES), f'Missing skill string IDs: {set(FIXES) - matched}'
        encoded = encode_binary_xml(root)
        verify_root = binary_xml(encoded)
        verify_rows = list(verify_root.iter('string'))
        assert len(verify_rows) == len(before_rows), 'Skill string count changed'
        for sid, (expected_name, _, fixed_body) in FIXES.items():
            hits = [r for r in verify_rows if r.findtext('id') == sid]
            assert len(hits) == 1 and hits[0].findtext('name') == expected_name and hits[0].findtext('body') == fixed_body
        result, _ = rebuild(raw, {MEMBER: encoded}, {e.filename: e for e in source.infolist()})
    old, _, _, version = parts(raw)
    new, _, _, changed_version = parts(result)
    assert version == changed_version and old.keys() == new.keys()
    assert all(old[n][0] == new[n][0] for n in old if n != MEMBER), 'Unrelated compressed member changed'
    return result, dict(
        preservedCompressedMembers=len(old) - 1,
        skillStrings=len(before_rows),
        fixedIds=sorted(FIXES),
        beforeMemberSha256=sha(native),
        afterMemberSha256=sha(encoded),
    )


def prepare(client: Path, output: Path):
    assert not output.exists() and not output.is_relative_to(client) and not output.is_relative_to(ROOT), 'Use fresh external staging'
    assert not (client.parent / 'REPACK.json').exists(), 'Original client only'
    state = load_json(client / 'Mods/GraphicsMenu/installed.json')
    package = load_json(client / 'Mods/GraphicsMenu/package/manifest.json')
    assert not state.get('restoredAt') and state['files'] == package['files']
    independent_graphics = _owned_graphics(client)
    if independent_graphics:
        _verify_graphics(client)
    baseline = client if independent_graphics else owned_renderer_backup(client, state['backupRoot'])
    active, active_checks = patch_archive(client / RELATIVE)
    restored, restore_checks = (active, active_checks) if independent_graphics else patch_archive(baseline / RELATIVE)

    output.mkdir(parents=True)
    records = []

    def stage(relative: str, data: bytes):
        target = output / relative
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(data)
        current = client / relative
        records.append(dict(path=relative, original=sha(current.read_bytes()), staged=sha(data), bytes=len(data)))

    stage(RELATIVE, active)
    if not independent_graphics:
        stage('Mods/GraphicsMenu/package/' + RELATIVE, active)
        stage(baseline.relative_to(client).as_posix() + '/' + RELATIVE, restored)
        for entries in (state['files'], package['files']):
            next(e for e in entries if e['path'].casefold() == RELATIVE.casefold()).update(installed=sha(active), original=sha(restored))
        for relative, data in [('Mods/GraphicsMenu/installed.json', state), ('Mods/GraphicsMenu/package/manifest.json', package)]:
            stage(relative, (json.dumps(data, indent=2) + '\n').encode('utf-8'))

    installed = load_json(client / 'Mods/InstalledMods.json')
    for entries in installed.get('features', {}).values():
        for entry in entries:
            if entry.get('path', '').casefold() == RELATIVE.casefold():
                entry.update(installedSha256=sha(active), bytes=len(active))
    installed.setdefault('features', {})['SkillStringFixes'] = [
        dict(path=RELATIVE, installedSha256=sha(active), bytes=len(active))
    ]
    stage('Mods/InstalledMods.json', (json.dumps(installed, indent=2) + '\n').encode('utf-8'))

    with read_pak(output / RELATIVE) as check:
        assert check.testzip() is None, 'Staged data.pak failed CRC check'
        checked_root = binary_xml(check.read(MEMBER))
        by_sid = {r.findtext('id'): r.findtext('body') for r in checked_root.iter('string')}
        for sid, (_, _, fixed_body) in FIXES.items():
            assert by_sid.get(sid) == fixed_body, f'Staged data.pak verification failed for {sid}'

    manifest = dict(
        feature='skill-string-fixes',
        clientRoot=str(client),
        originalOnly=True,
        files=records,
        validation=dict(active=active_checks, restore=restore_checks),
        installed=False,
    )
    (output / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n', encoding='utf-8')
    print(json.dumps(dict(staged=len(records), checks=active_checks), indent=2))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--client', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    prepare(args.client.resolve(strict=True), args.output.resolve())
