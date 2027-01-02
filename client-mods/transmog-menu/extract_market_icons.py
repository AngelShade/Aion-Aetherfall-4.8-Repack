"""Extract original client artwork once per DDS; map item IDs without duplicating PNGs."""
import argparse, csv, hashlib, io, re, struct, sys, xml.etree.ElementTree as ET, zipfile
from pathlib import Path

parser = argparse.ArgumentParser()
parser.add_argument('--archive', type=Path, required=True)
parser.add_argument('--templates', type=Path, required=True)
parser.add_argument('--output', type=Path, required=True)
parser.add_argument('--codec-directory',type=Path)
parser.add_argument('--native-index', type=Path, help='Reconcile the existing TSV with the current, verified AionIconBridge.index; do not extract PNGs')
args = parser.parse_args()
if args.native_index:
    # Native icons are served from Items.pak. The server still needs the ID map
    # for catalogue admission, including items added after the original extraction.
    header = struct.Struct('<8sIIQ32s')
    record = struct.Struct('<IIIIIHH32s')
    raw = args.native_index.read_bytes()
    magic, count, assets, size, digest = header.unpack_from(raw)
    end = header.size + count * 8
    if magic != b'AICON002' or len(raw) != end + assets * record.size:
        raise ValueError('Invalid native item icon index')
    with args.archive.open('rb') as archive:
        if size != args.archive.stat().st_size or hashlib.file_digest(archive, 'sha256').digest() != digest:
            raise ValueError('Native item icon index does not match Items.pak')
    mapping = dict(struct.iter_unpack('<II', raw[header.size:end]))
    if len(mapping) != count or any(index >= assets for index in mapping.values()):
        raise ValueError('Invalid native item icon mapping')
    templates = {int(e.get('id')) for e in ET.parse(args.templates).getroot() if e.get('id')}
    destination = args.output / 'icon_sources.tsv'
    with destination.open(encoding='utf-8', newline='') as source:
        rows = {int(row[0]): row for row in list(csv.reader(source, delimiter='\t'))[1:]}
    missing = sorted((templates & mapping.keys()) - rows.keys())
    if missing:
        # Match the indexed data offset to the actual encrypted PAK local header,
        # not to a guessed prototype or similarly named icon.
        sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'expanded-warehouse'))
        from codec import read_pak
        data = args.archive.read_bytes()
        with read_pak(args.archive) as archive:
            names = {}
            for entry in archive.infolist():
                if not entry.filename.lower().endswith('.dds'):
                    continue
                offset = entry.header_offset
                name_size, extra_size = struct.unpack_from('<HH', data, offset + 26)
                names[offset + 30 + name_size + extra_size] = entry
            for item in missing:
                start, compressed, length, crc, *_ = record.unpack_from(raw, end + mapping[item] * record.size)
                entry = names[start]
                if (entry.compress_size, entry.file_size, entry.CRC) != (compressed, length, crc):
                    raise ValueError(f'Native icon asset mismatch for {item}')
                rows[item] = [str(item), Path(entry.filename).stem.lower()+'.png', 'exact', entry.filename]
        with destination.open('w', encoding='utf-8', newline='') as target:
            writer = csv.writer(target, delimiter='\t', lineterminator='\n')
            writer.writerow(('item_id', 'file', 'match', 'client_icon'))
            writer.writerows(rows[item] for item in sorted(rows))
    print(f'{len(missing)} native client item mappings added; {len(rows)} mapped server IDs. Existing rows preserved.')
    sys.exit(0)
if not args.codec_directory:
    parser.error('--codec-directory is required for PNG extraction')
from PIL import Image
from normalize_market_icons import normalize
sys.path.insert(0,str(args.codec_directory))
from fire_temple_probe import binary_xml
items = {e.get('id'): e.attrib for e in ET.parse(args.templates).getroot()}
output = args.output
(output / 'icons').mkdir(parents=True, exist_ok=True)
pattern = re.compile(rb'(?:[0-9]\x00){9}\x00\x00')
with zipfile.ZipFile(args.archive) as z:
    icons = {Path(n).stem.lower(): n for n in z.namelist() if n.lower().endswith('.dds')}
    records = {}
    for filename in z.namelist():
        if not filename.startswith('client_items_') or not filename.endswith('.xml'): continue
        root=binary_xml(z.read(filename))
        for record in root:
            item=record.findtext('id')
            if item not in items or item in records: continue
            words=[node.text or '' for node in record.iter()]
            icon = next((w.lower().removesuffix('.dds') for w in words if w.lower().removesuffix('.dds') in icons), None)
            if icon: records[item] = icon
    extracted = set()
    rows = []
    for item, icon in sorted(records.items()):
        original = icons.get(icon+'_64', icons[icon])
        name = Path(original).stem.lower()+'.png'
        if name not in extracted:
            with Image.open(io.BytesIO(z.read(original))) as image:
                normalize(image).resize((64,64), Image.Resampling.LANCZOS).save(output/'icons'/name, optimize=True)
            extracted.add(name)
        rows.append((item,name,'exact',original))
    with (output/'icon_sources.tsv').open('w',encoding='utf-8',newline='') as f:
        w=csv.writer(f,delimiter='\t',lineterminator='\n');w.writerow(('item_id','file','match','client_icon'));w.writerows(rows)
    missing=[(id,t['name'],t.get('item_group','')) for id,t in items.items() if id not in records]
    report=args.output.parents[2]/'target/central-market-validation/missing-client-items.tsv'
    report.parent.mkdir(parents=True,exist_ok=True)
    with report.open('w',encoding='utf-8',newline='') as f: csv.writer(f,delimiter='\t').writerows(missing)
    print(f'{len(records)} verified client item icons; {len(extracted)} distinct PNGs; {len(missing)} server templates absent from the client icon mapping.')
