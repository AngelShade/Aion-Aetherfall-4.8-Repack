"""Patch L10N/enu/data/data.pak to expose Interact/Dialogue & Companion Command keybinds in Aion's native Options -> Key Mapping."""
import hashlib
import sys
from pathlib import Path
from xml.etree import ElementTree as ET

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path.insert(0, str(ROOT / 'client-mods/expanded-warehouse'))
sys.path.insert(0, str(ROOT / 'client-mods/bundle-opening'))
from codec import binary_xml, encode_binary_xml, read_pak  # noqa: E402
from prepare_client import parts, rebuild  # noqa: E402

ARCHIVE = 'L10N/enu/data/data.pak'
STRINGS_MEMBER = 'strings/client_strings_ui.xml'
ORDERS_MEMBER = 'ui/keymaporders.xml'
KEYMAPS_MEMBER = 'ui/keymaps.xml'

TITLE_NAME = 'STR_KEYMAP_TITLE_AETHERFALL_DIALOG'
BOT_TITLE_NAME = 'STR_KEYMAP_TITLE_AETHERFALL_BOTS'
CONTROL_TAB = 'STR_GLOBAL_OPTION_UI_SUBTAB_CONTROL'

STRINGS = [
    ('990100410', TITLE_NAME, 'Interact & NPC Dialogue'),
    ('990100411', 'STR_KEYMAP_AETHERFALL_INTERACT', 'Interact / Dialogue Confirm'),
    ('990100412', 'STR_KEYMAP_AETHERFALL_DIALOG_UP', 'Dialogue Option Up'),
    ('990100413', 'STR_KEYMAP_AETHERFALL_DIALOG_DOWN', 'Dialogue Option Down'),
    ('990100414', 'STR_KEYMAP_AETHERFALL_DIALOG_BACK', 'Dialogue Back'),
    ('990100420', BOT_TITLE_NAME, 'Companion Commands'),
    ('990100421', 'STR_KEYMAP_AETHERFALL_BOT_ATTACK', 'Companion: Attack'),
    ('990100422', 'STR_KEYMAP_AETHERFALL_BOT_FOLLOW', 'Companion: Follow'),
    ('990100423', 'STR_KEYMAP_AETHERFALL_BOT_STAY', 'Companion: Stay'),
    ('990100424', 'STR_KEYMAP_AETHERFALL_BOT_SUMMON', 'Companion: Summon'),
    ('990100425', 'STR_KEYMAP_AETHERFALL_BOT_GUARD', 'Companion: Guard'),
    ('990100426', 'STR_KEYMAP_AETHERFALL_BOT_PASSIVE', 'Companion: Passive'),
    ('990100427', 'STR_KEYMAP_AETHERFALL_BOT_PULL', 'Companion: Pull'),
    ('990100428', 'STR_KEYMAP_AETHERFALL_BOT_MARK_KILL', 'Companion: Mark Kill'),
    ('990100429', 'STR_KEYMAP_AETHERFALL_BOT_MARK_CC', 'Companion: Mark CC'),
    ('990100430', 'STR_KEYMAP_AETHERFALL_BOT_MARK_CLEAR', 'Companion: Clear Marks'),
    ('990100431', 'STR_KEYMAP_AETHERFALL_BOT_FORM_CIRCLE', 'Companion: Formation Circle'),
    ('990100432', 'STR_KEYMAP_AETHERFALL_BOT_FORM_BOX', 'Companion: Formation Box'),
    ('990100433', 'STR_KEYMAP_AETHERFALL_BOT_FORM_LINE', 'Companion: Formation Line'),
    ('990100434', 'STR_KEYMAP_AETHERFALL_BOT_FORM_SPREAD', 'Companion: Formation Spread'),
    ('990100435', 'STR_KEYMAP_AETHERFALL_BOT_DIST_CLOSE', 'Companion: Distance Close (2m)'),
    ('990100436', 'STR_KEYMAP_AETHERFALL_BOT_DIST_NORMAL', 'Companion: Distance Normal (4m)'),
    ('990100437', 'STR_KEYMAP_AETHERFALL_BOT_DIST_FAR', 'Companion: Distance Far (8m)'),
    ('990100438', 'STR_KEYMAP_AETHERFALL_BOT_COMPANIONS', 'Companion: Open Companions'),
]

FUNCS = [
    'TriggerToggleDialog_prophet',
    'TriggerTacticsSign_0',
    'TriggerTacticsSignSelect_0',
    'TriggerToggleDialog_inventory_large',
]

BOT_FUNCS = [
    'TriggerAetherfallBot_Attack',
    'TriggerAetherfallBot_Follow',
    'TriggerAetherfallBot_Stay',
    'TriggerAetherfallBot_Summon',
    'TriggerAetherfallBot_Guard',
    'TriggerAetherfallBot_Passive',
    'TriggerAetherfallBot_Pull',
    'TriggerAetherfallBot_MarkKill',
    'TriggerAetherfallBot_MarkCC',
    'TriggerAetherfallBot_MarkClear',
    'TriggerAetherfallBot_FormCircle',
    'TriggerAetherfallBot_FormBox',
    'TriggerAetherfallBot_FormLine',
    'TriggerAetherfallBot_FormSpread',
    'TriggerAetherfallBot_DistClose',
    'TriggerAetherfallBot_DistNormal',
    'TriggerAetherfallBot_DistFar',
    'TriggerAetherfallBot_Companions',
]

DEFAULT_BINDINGS = [
    ('f', 'TriggerToggleDialog_prophet'),
    ('up', 'TriggerTacticsSign_0'),
    ('w', 'TriggerTacticsSign_0'),
    ('down', 'TriggerTacticsSignSelect_0'),
    ('s', 'TriggerTacticsSignSelect_0'),
    ('backspace', 'TriggerToggleDialog_inventory_large'),
]


def _sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def _patch_strings(raw: bytes) -> bytes:
    root = binary_xml(raw)
    assert encode_binary_xml(root) == raw, 'Native client_strings_ui.xml round-trip failed'
    by_id = {e.findtext('id'): e for e in root.iter('string')}
    for sid, name, body in STRINGS:
        node = by_id.get(sid)
        if node is None:
            node = ET.SubElement(root, 'string')
            ET.SubElement(node, 'id').text = sid
            ET.SubElement(node, 'name').text = name
            ET.SubElement(node, 'body').text = body
        else:
            node.find('name').text = name
            node.find('body').text = body
    encoded = encode_binary_xml(root)
    check = binary_xml(encoded)
    check_map = {e.findtext('id'): (e.findtext('name'), e.findtext('body')) for e in check.iter('string')}
    for sid, name, body in STRINGS:
        assert check_map.get(sid) == (name, body), f'String verification failed for {sid}'
    return encoded


def _patch_orders(raw: bytes) -> bytes:
    root = binary_xml(raw)
    assert encode_binary_xml(root) == raw, 'Native ui/keymaporders.xml round-trip failed'
    cat = next((c for c in root.findall('category') if c.get('name') == CONTROL_TAB), None)
    assert cat is not None, f'Missing {CONTROL_TAB} category in ui/keymaporders.xml'
    # Remove any prior copy of our sections before appending cleanly at the end of Controls.
    for existing in list(cat.findall('title')):
        if existing.get('name') in (TITLE_NAME, BOT_TITLE_NAME):
            cat.remove(existing)
    title = ET.SubElement(cat, 'title', {'name': TITLE_NAME})
    for fn in FUNCS:
        ET.SubElement(title, 'func').text = fn
    bot_title = ET.SubElement(cat, 'title', {'name': BOT_TITLE_NAME})
    for fn in BOT_FUNCS:
        ET.SubElement(bot_title, 'func').text = fn
    encoded = encode_binary_xml(root)
    check = binary_xml(encoded)
    check_cat = next(c for c in check.findall('category') if c.get('name') == CONTROL_TAB)
    check_titles = [t for t in check_cat.findall('title') if t.get('name') == TITLE_NAME]
    check_bot_titles = [t for t in check_cat.findall('title') if t.get('name') == BOT_TITLE_NAME]
    assert len(check_titles) == 1 and len(check_bot_titles) == 1
    assert [f.text for f in check_titles[0].findall('func')] == FUNCS
    assert [f.text for f in check_bot_titles[0].findall('func')] == BOT_FUNCS
    return encoded


def _patch_keymaps(raw: bytes) -> bytes:
    # Game.dll FUN_1016e910 keeps a fixed 235-int (0x3ac-byte) per-trigger slot counter on stack;
    # default bindings written to ui/keymaps.xml must only reference stock-range slots (< 235).
    assert all(fn in FUNCS and fn not in BOT_FUNCS for _, fn in DEFAULT_BINDINGS), (
        'ui/keymaps.xml DEFAULT_BINDINGS must stay within stock trigger indices (< 235)'
    )
    root = binary_xml(raw)
    assert encode_binary_xml(root) == raw, 'Native ui/keymaps.xml round-trip failed'
    ours = set(FUNCS) | set(BOT_FUNCS)
    for row in list(root.findall('keymap')):
        if row.findtext('func') in ours:
            root.remove(row)
    for key, fn in DEFAULT_BINDINGS:
        row = ET.SubElement(root, 'keymap')
        ET.SubElement(row, 'key').text = key
        ET.SubElement(row, 'func').text = fn
    encoded = encode_binary_xml(root)
    check = binary_xml(encoded)
    got = [(r.findtext('key'), r.findtext('func')) for r in check.findall('keymap') if r.findtext('func') in ours]
    assert got == DEFAULT_BINDINGS, f'Unexpected keymaps verification: {got}'
    return encoded


def prepare(client: Path, stage, original, _extend_archive, _read_pak):
    raw = original(ARCHIVE)
    assert raw is not None, f'Missing {ARCHIVE}'
    pak_path = client / ARCHIVE
    with read_pak(pak_path) as source:
        by_lower = {e.filename.lower(): e for e in source.infolist()}
        members = {}
        for target, fn in (
            (STRINGS_MEMBER, _patch_strings),
            (ORDERS_MEMBER, _patch_orders),
            (KEYMAPS_MEMBER, _patch_keymaps),
        ):
            info = by_lower[target.lower()]
            members[info.filename] = fn(source.read(info.filename))
        result, _ = rebuild(raw, members, {e.filename: e for e in source.infolist()})
    old, _, _, version = parts(raw)
    new, _, _, changed_version = parts(result)
    assert version == changed_version and old.keys() == new.keys()
    changed_names = set(members)
    assert all(old[n][0] == new[n][0] for n in old if n not in changed_names), 'Unrelated compressed member changed in data.pak'
    stage(ARCHIVE, result)
    return dict(
        archive=ARCHIVE,
        patchedMembers=sorted(changed_names),
        preservedCompressedMembers=len(old) - len(changed_names),
        beforeSha256=_sha(raw),
        afterSha256=_sha(result),
    )
