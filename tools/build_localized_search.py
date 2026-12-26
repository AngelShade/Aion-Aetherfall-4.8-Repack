"""Generate compact authentic 4.8 Chinese item/NPC search lookup from the managed CHS pack."""
import argparse
import gzip
import hashlib
import json
import os
import sys
from pathlib import Path
from xml.etree import ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'client-mods/expanded-warehouse'))
import codec  # noqa: E402

_CLIENT_DIR = os.environ.get('AION_CLIENT_DIR')
DEFAULT_PACK = (
    Path(_CLIENT_DIR) / 'Mods/Languages/Packs/chs/data/data.pak'
    if _CLIENT_DIR else None
)
DEFAULT_OUT = ROOT / 'game-server/config/localized-search/zh-cn.tsv.gz'
STRING_MEMBERS = (
    'strings/client_strings_item.xml',
    'strings/client_strings_item2.xml',
    'strings/client_strings_item3.xml',
    'strings/client_strings_npc.xml',
    'strings/client_strings_monster.xml',
)


def clean(value: str) -> str:
    return ' '.join(value.replace('\t', ' ').split())


def build(pack_path: Path, out_path: Path):
    by_id = {}
    with codec.read_pak(pack_path) as archive:
        available = set(archive.namelist())
        for member in STRING_MEMBERS:
            if member not in available:
                raise FileNotFoundError(f'Missing {member} in {pack_path}')
            root = codec.binary_xml(archive.read(member))
            for row in root.iter('string'):
                sid = row.findtext('id')
                body = clean(row.findtext('body') or '')
                if sid and sid.isdigit() and body:
                    by_id[int(sid)] = body

    used_ids = set()
    item_root = ET.parse(ROOT / 'game-server/data/static_data/items/item_templates.xml').getroot()
    for item in item_root.iter('item_template'):
        desc = item.attrib.get('desc')
        if desc and desc.isdigit():
            used_ids.add(int(desc))
    npc_root = ET.parse(ROOT / 'game-server/data/static_data/npcs/npc_templates.xml').getroot()
    for npc in npc_root.iter('npc_template'):
        nid = npc.attrib.get('name_id')
        if nid and nid.isdigit():
            used_ids.add(int(nid))

    matched = sorted((sid, by_id[sid]) for sid in used_ids if sid in by_id)
    payload = ('\n'.join(f'{sid}\t{name}' for sid, name in matched) + '\n').encode('utf-8')
    compressed = gzip.compress(payload, compresslevel=9, mtime=0)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_bytes(compressed)
    print(json.dumps(dict(
        entries=len(matched),
        rawBytes=len(payload),
        gzBytes=len(compressed),
        sha256=hashlib.sha256(compressed).hexdigest(),
        output=str(out_path),
    ), indent=2))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--pack', type=Path, default=DEFAULT_PACK, required=DEFAULT_PACK is None)
    parser.add_argument('--output', type=Path, default=DEFAULT_OUT)
    args = parser.parse_args()
    build(args.pack.resolve(strict=True), args.output.resolve())
