"""Restore removed Aion 4.7.5 Balaurea maps (600020000..600070000) in client PAKs.

All 6 3D Levels, radar tiles, strings, cutscenes, voices, and loading screens remain
intact inside the Aion 4.8 NA client. This generator stages patched copies of:
  - Data/world/World.pak           (WorldId.xml + zonemap.xml + client_world_ldf5_under.xml)
  - Textures/ui/ui.pak             (worldmap_dragon_1.dds + worldmap_dragon_bb.dds)
  - Data/ui/ui.pak                 (UI_Preload.xml skins for all 6 restored zones)
  - Data/ui/game/game.pak          (new_map_dialog.xml + zonemap_dialog.xml)
  - L10N/enu/data/data.pak         (ui/ui_preload.xml + ui/game/{new_map,zonemap}_dialog.xml)
  - Data/FlightPath/FlightPath.pak (fly_path.xml + .seq routes for IDs 163..273)

Every untouched archive entry is copied byte-identically (raw compressed stream + CRC +
metadata preserved). Never modifies Game.dll, Pub.key, or the live client directly.
"""
from __future__ import annotations

import argparse
import binascii
import hashlib
import io
import json
import math
import re
import struct
import subprocess
import sys
import xml.etree.ElementTree as ET
import zipfile
import zlib
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / 'expanded-warehouse'))
from codec import KEYS, binary_xml, encode_binary_xml, read_pak  # noqa: E402

RESTORED_WORLD_IDS = [
    ('600020000', 'LDF4a', '1'),
    ('600030000', 'LDF4b', '1'),
    ('600040000', 'Tiamat_Down', '1'),
    ('600050000', 'LDF5a', '1'),
    ('600060000', 'LDF5b', '1'),
    ('600070000', 'LDF5_Under', '0'),
    # Solo campaign quest instances referenced by restored Sarpan/Tiamaranta/Danaria quests (#117/#118/#119).
    ('300330000', 'idldf4a', '0'),
    ('300390000', 'idldf4a_lehpar', '0'),
    ('300400000', 'idldf4b_tiamat', '0'),
    ('300410000', 'idldf4a_intro', '0'),
    ('300900000', 'IDRuneweapon_Q', '0'),
    ('301000000', 'IDLDF5RE_solo_Q', '0'),
]

# Non-overlapping layout on the 590x590 Balaurea map alongside all 7 active 4.8 zones:
#   Existing 4.8: lf4 (106,190,158,101), df4 (361,151,191,77), underpass (226,222,123,90),
#                 ldf4_advance (272,254,166,96), lf5 (192,351,114,71), df5 (310,360,114,71),
#                 ldf5_fortress (73,413,197,72)
ZONES = [
    {
        'key': 'ldf4a',
        'label': 'Sarpan',
        'tooltip': 'STR_ZONE_MAP_DRAGON_LDF4A',
        'frame': (194, 48, 154, 86),
        'text_frame': (168, 114, 206, 22),
        'mini_frame': (71, 14, 39, 22),
        'atlas_src': (599, 340, 154, 86),
        'mini_src': (4, 162, 39, 22),
        'radar': ('ldf4a', 24),
        'tint': (152, 134, 92),
        'accent': (176, 158, 112),
        'shape': 'sarpan',
        'text_skin': ('Textures/UI/v5_L10N', '818,459,206,22'),
    },
    {
        'key': 'ldf4b',
        'label': 'Tiamaranta',
        'tooltip': 'STR_ZONE_MAP_DRAGON_LDF4B',
        'frame': (356, 36, 162, 92),
        'text_frame': (334, 108, 206, 22),
        'mini_frame': (111, 11, 41, 23),
        'atlas_src': (768, 340, 162, 92),
        'mini_src': (48, 162, 41, 23),
        'radar': ('ldf4b', 24),
        'tint': (138, 106, 78),
        'accent': (172, 120, 74),
        'shape': 'tiamaranta',
        'text_skin': ('Textures/UI/v5_L10N', '818,484,206,22'),
    },
    {
        'key': 'tiamat_down',
        'label': "Tiamaranta's Eye",
        'tooltip': 'STR_ZONE_NAME_Tiamat_Down',
        'frame': (444, 248, 126, 86),
        'text_frame': (384, 314, 206, 22),
        'mini_frame': (135, 63, 32, 22),
        'atlas_src': (599, 444, 126, 86),
        'mini_src': (94, 162, 32, 22),
        'radar': ('tiamat_down', 19),
        'tint': (116, 94, 78),
        'accent': (168, 92, 62),
        'shape': 'eye',
        'text_skin': ('Textures/UI/worldmap_dragon_1', '599,650,206,22'),
        'text_align': 'center_shifted',
    },
    {
        'key': 'ldf5a',
        'label': 'Katalam',
        'tooltip': 'STR_ZONE_MAP_DRAGON_LDF5A',
        'frame': (36, 492, 162, 82),
        'text_frame': (14, 554, 206, 22),
        'mini_frame': (31, 125, 41, 21),
        'atlas_src': (740, 444, 162, 82),
        'mini_src': (132, 162, 41, 21),
        'radar': ('ldf5a', 24),
        'tint': (136, 126, 94),
        'accent': (178, 174, 152),
        'shape': 'katalam',
        'text_skin': ('Textures/UI/v5_L10N', '609,151,206,22'),
    },
    {
        'key': 'ldf5b',
        'label': 'Danaria',
        'tooltip': 'STR_ZONE_MAP_DRAGON_LDF5B',
        'frame': (214, 492, 164, 82),
        'text_frame': (193, 554, 206, 22),
        'mini_frame': (76, 125, 41, 21),
        'atlas_src': (599, 544, 164, 82),
        'mini_src': (178, 162, 41, 21),
        'radar': ('ldf5b', 24),
        'tint': (128, 114, 86),
        'accent': (156, 134, 96),
        'shape': 'danaria',
        'text_skin': ('Textures/UI/v5_L10N', '609,176,206,22'),
    },
    {
        'key': 'ldf5_under',
        'label': 'Idian Depths',
        'tooltip': 'STR_ZONE_MAP_DRAGON_LDF5_UNDER',
        'frame': (398, 456, 158, 92),
        'text_frame': (374, 528, 206, 22),
        'mini_frame': (122, 116, 40, 23),
        'atlas_src': (778, 544, 158, 92),
        'mini_src': (4, 192, 40, 23),
        'radar': ('ldf5_under', 12),
        'tint': (108, 102, 112),
        'accent': (142, 132, 164),
        'shape': 'idian',
        'text_skin': ('Textures/UI/v5_L10N', '609,201,206,22'),
    },
]

EXISTING_48_FULL = {
    'lf4': (106, 190, 158, 101),
    'df4': (361, 151, 191, 77),
    'underpass': (226, 222, 123, 90),
    'ldf4_advance': (272, 254, 166, 96),
    'lf5': (192, 351, 114, 71),
    'df5': (310, 360, 114, 71),
    'ldf5_fortress': (73, 413, 197, 72),
}

EXISTING_48_MINI = {
    'lf4': (49, 49, 41, 25),
    'df4': (113, 39, 48, 20),
    'underpass': (79, 57, 32, 24),
    'ldf4_advance': (90, 65, 43, 25),
    'ldf5_fortress': (40, 104, 51, 19),
    'lf5': (70, 90, 29, 18),
    'df5': (99, 91, 29, 19),
}


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def parse_pak_raw(path: Path):
    """Parse an Aion v1/v2 PAK into raw member tuples preserving untouched bytes verbatim."""
    raw = path.read_bytes()
    pos = 0
    version = None
    entries = []
    while pos < len(raw):
        sig = raw[pos:pos + 4]
        if sig == b'\xaf\xb4\xfc\xfb':
            fields = struct.unpack_from('<4sHHHHHIIIHH', raw, pos)
            method = fields[3]
            crc, comp_sz, uncomp_sz, name_len, extra_len = fields[6:]
            name_start = pos + 30
            data_start = name_start + name_len + extra_len
            name_bytes = raw[name_start:name_start + name_len]
            extra_bytes = raw[name_start + name_len:data_start]
            payload = raw[data_start:data_start + comp_sz]
            if version is None and uncomp_sz:
                for cand, table in enumerate(KEYS, 1):
                    key_off = (comp_sz & 31) * 32 if cand == 1 else comp_sz & 1023
                    probe = bytearray(payload)
                    for i in range(min(32, comp_sz)):
                        probe[i] ^= table[key_off + i]
                    try:
                        plain = zlib.decompress(probe, -15) if method == 8 else bytes(probe)
                    except zlib.error:
                        continue
                    if len(plain) == uncomp_sz and binascii.crc32(plain) == crc:
                        version = cand
                        break
            entries.append({
                'name_bytes': name_bytes,
                'name': name_bytes.decode('utf-8', 'surrogateescape'),
                'extra': extra_bytes,
                'local_header': raw[pos:pos + 30],
                'payload': payload,
                'crc': crc,
                'comp_sz': comp_sz,
                'uncomp_sz': uncomp_sz,
                'method': method,
            })
            pos = data_start + comp_sz
        elif sig == b'\xaf\xb4\xfe\xfd':
            break
        else:
            raise ValueError(f'{path}: unexpected signature {sig.hex()} at {pos}')
    if version is None:
        raise ValueError(f'{path}: unable to detect PAK key version')
    cd_entries = {}
    while pos < len(raw):
        sig = raw[pos:pos + 4]
        if sig == b'\xaf\xb4\xfe\xfd':
            fields = struct.unpack_from('<4sHHHHHHIIIHHHHHII', raw, pos)
            name_len, extra_len, comment_len = fields[10:13]
            end = pos + 46 + name_len + extra_len + comment_len
            name = raw[pos + 46:pos + 46 + name_len].decode('utf-8', 'surrogateescape')
            cd_entries[name] = raw[pos:end]
            pos = end
        elif sig == b'\xaf\xb4\xfa\xf9':
            break
        else:
            raise ValueError(f'{path}: unexpected CD signature {sig.hex()} at {pos}')
    return version, entries, cd_entries


def encode_payload(plain: bytes, version: int, method: int = 8) -> tuple[bytes, int, int]:
    if method == 8:
        comp = zlib.compressobj(level=6, method=zlib.DEFLATED, wbits=-15)
        raw_comp = comp.compress(plain) + comp.flush()
    else:
        raw_comp = plain
    crc = binascii.crc32(plain) & 0xFFFFFFFF
    table = KEYS[version - 1]
    comp_sz = len(raw_comp)
    key_off = (comp_sz & 31) * 32 if version == 1 else comp_sz & 1023
    enc = bytearray(raw_comp)
    for i in range(min(32, comp_sz)):
        enc[i] ^= table[key_off + i]
    return bytes(enc), crc, len(plain)


def replace_pak_entries(src_pak: Path, dst_pak: Path, replacements: dict[str, bytes],
                        methods: dict[str, int] | None = None) -> dict:
    """Write dst_pak replacing/adding named entries while copying untouched members verbatim."""
    methods = methods or {}
    version, entries, cd_entries = parse_pak_raw(src_pak)
    existing_lower = {e['name'].lower(): e['name'] for e in entries}
    pending = {k.lower(): (k, v) for k, v in replacements.items()}
    out = bytearray()
    cd_out = bytearray()
    count = 0
    replaced_names = []
    untouched_hashes = {}

    for e in entries:
        lkey = e['name'].lower()
        offset = len(out)
        if lkey in pending:
            _, plain = pending.pop(lkey)
            method = methods.get(e['name'], methods.get(lkey, e['method']))
            enc, crc, uncomp_sz = encode_payload(plain, version, method)
            comp_sz = len(enc)
            hdr = bytearray(e['local_header'])
            struct.pack_into('<H', hdr, 8, method)
            struct.pack_into('<III', hdr, 14, crc, comp_sz, uncomp_sz)
            out.extend(hdr)
            out.extend(e['name_bytes'])
            out.extend(e['extra'])
            out.extend(enc)
            cd = bytearray(cd_entries[e['name']])
            struct.pack_into('<H', cd, 10, method)
            struct.pack_into('<III', cd, 16, crc, comp_sz, uncomp_sz)
            struct.pack_into('<I', cd, 42, offset)
            cd_out.extend(cd)
            replaced_names.append(e['name'])
        else:
            out.extend(e['local_header'])
            out.extend(e['name_bytes'])
            out.extend(e['extra'])
            out.extend(e['payload'])
            cd = bytearray(cd_entries[e['name']])
            struct.pack_into('<I', cd, 42, offset)
            cd_out.extend(cd)
            untouched_hashes[e['name']] = sha256_bytes(e['payload'])
        count += 1

    added_names = []
    for lkey, (orig_name, plain) in pending.items():
        if orig_name.lower() in existing_lower:
            continue
        offset = len(out)
        name_bytes = orig_name.encode('utf-8')
        method = methods.get(orig_name, methods.get(lkey, 8))
        enc, crc, uncomp_sz = encode_payload(plain, version, method)
        comp_sz = len(enc)
        lh = struct.pack('<4sHHHHHIIIHH', b'\xaf\xb4\xfc\xfb', 20, 0, method, 0, 0,
                         crc, comp_sz, uncomp_sz, len(name_bytes), 0)
        out.extend(lh)
        out.extend(name_bytes)
        out.extend(enc)
        cd = struct.pack('<4sHHHHHHIIIHHHHHII', b'\xaf\xb4\xfe\xfd', 20, 20, 0, method, 0, 0,
                         crc, comp_sz, uncomp_sz, len(name_bytes), 0, 0, 0, 0, 0, offset)
        cd_out.extend(cd)
        cd_out.extend(name_bytes)
        added_names.append(orig_name)
        count += 1

    cd_offset = len(out)
    out.extend(cd_out)
    eocd = struct.pack('<4sHHHHIIH', b'\xaf\xb4\xfa\xf9', 0, 0, count, count, len(cd_out), cd_offset, 0)
    out.extend(eocd)
    dst_pak.parent.mkdir(parents=True, exist_ok=True)
    dst_pak.write_bytes(out)

    # Verify untouched payloads are byte-identical AND archive parses back cleanly.
    v2, entries2, _ = parse_pak_raw(dst_pak)
    assert v2 == version
    for e2 in entries2:
        if e2['name'] in untouched_hashes:
            assert sha256_bytes(e2['payload']) == untouched_hashes[e2['name']], f'Untouched changed: {e2["name"]}'
    with read_pak(dst_pak) as z:
        assert z.testzip() is None, f'Corrupt CRC in {dst_pak}'
    return {
        'pak_version': version,
        'entries': count,
        'untouched_verified': len(untouched_hashes),
        'replaced': replaced_names,
        'added': added_names,
        'sha256': sha256_bytes(bytes(out)),
        'size': len(out),
    }


def check_no_overlap(existing: dict[str, tuple[int, int, int, int]], added: dict[str, tuple[int, int, int, int]], label: str):
    all_rects = {**existing, **added}
    added_names = list(added)
    for i, na in enumerate(added_names):
        a = all_rects[na]
        ax0, ay0, ax1, ay1 = a[0], a[1], a[0] + a[2], a[1] + a[3]
        for nb, b in all_rects.items():
            if nb == na:
                continue
            bx0, by0, bx1, by1 = b[0], b[1], b[0] + b[2], b[1] + b[3]
            if ax0 < bx1 and ax1 > bx0 and ay0 < by1 and ay1 > by0:
                raise AssertionError(f'{label}: overlap between {na} {a} and {nb} {b}')


def load_radar_silhouette(client: Path, folder: str, grid: int) -> Image.Image:
    """Stitch Aion radar tiles into a small color map for cartographic texturing."""
    tiles = {}
    prefix = 'radamap_area_tiamat_down_r/' if folder == 'tiamat_down' else f'{folder}/'
    for pak in sorted((client / 'Textures/ui/zonemap').glob('*.pak')):
        with read_pak(pak) as z:
            for n in z.namelist():
                nl = n.lower().replace('\\', '/')
                if prefix in nl and nl.endswith('.dds'):
                    if folder != 'tiamat_down' and 'radar_' not in nl:
                        continue
                    m = re.search(r'_(\d+)\.dds$', nl)
                    if m:
                        im = Image.open(io.BytesIO(z.read(n))).convert('RGBA')
                        tiles[int(m.group(1))] = im.transpose(Image.Transpose.FLIP_TOP_BOTTOM)
    if not tiles:
        raise ValueError(f'No radar tiles found for {folder}')
    if folder == 'tiamat_down':
        gw, gh = 19, 18
        cell = 16
        canvas = Image.new('RGBA', (gw * cell, gh * cell), (0, 0, 0, 0))
        for idx, im in tiles.items():
            canvas.paste(im.resize((cell, cell), Image.Resampling.BILINEAR), ((idx % gw) * cell, (idx // gw) * cell))
        return canvas
    cell = 12
    canvas = Image.new('RGBA', (grid * cell, grid * cell), (0, 0, 0, 0))
    for idx, im in tiles.items():
        r = idx // grid
        c = idx % grid
        canvas.paste(im.resize((cell, cell), Image.Resampling.BILINEAR), (c * cell, r * cell))
    return canvas


def build_island_mask(w: int, h: int, shape: str) -> Image.Image:
    """Create a jagged, hand-inked Balaurea-style rocky island silhouette with fjords and capes."""
    pad = 7
    mask = Image.new('L', (w, h), 0)
    d = ImageDraw.Draw(mask)
    cx, cy = w / 2.0, h / 2.0
    rx, ry = (w - 2 * pad) / 2.0, (h - 2 * pad) / 2.0

    seed_map = {
        'sarpan': (101, [(0.0, 0.04, 0.72, 0.64), (-0.42, -0.08, 0.44, 0.46), (0.44, 0.10, 0.44, 0.40), (-0.08, -0.34, 0.36, 0.32)]),
        'tiamaranta': (202, [(-0.04, 0.04, 0.68, 0.64), (0.42, -0.14, 0.44, 0.46), (-0.42, 0.16, 0.40, 0.38), (0.14, 0.32, 0.34, 0.30)]),
        'eye': (303, [(0.0, 0.0, 0.66, 0.68), (-0.34, -0.12, 0.32, 0.34), (0.34, 0.12, 0.32, 0.34), (0.04, -0.44, 0.28, 0.28)]),
        'katalam': (404, [(-0.18, 0.04, 0.56, 0.68), (0.34, -0.04, 0.50, 0.60), (-0.46, -0.18, 0.34, 0.34), (0.12, 0.36, 0.36, 0.28)]),
        'danaria': (505, [(0.0, 0.04, 0.72, 0.62), (-0.44, -0.10, 0.38, 0.42), (0.42, 0.16, 0.42, 0.38), (0.20, -0.32, 0.30, 0.30)]),
        'idian': (606, [(-0.06, 0.02, 0.68, 0.64), (0.38, -0.12, 0.38, 0.42), (-0.40, 0.20, 0.38, 0.38), (0.02, -0.38, 0.30, 0.30)]),
    }
    seed, blobs = seed_map[shape]
    rng = np.random.default_rng(seed)
    for bx, by, brx, bry in blobs:
        px, py = cx + bx * rx, cy + by * ry
        prx, pry = brx * rx, bry * ry
        pts = []
        steps = 64
        phases = rng.uniform(0, math.tau, 5)
        for i in range(steps):
            a = i * math.tau / steps
            wob = (
                1.0
                + 0.14 * math.sin(3 * a + phases[0])
                + 0.10 * math.sin(5 * a + phases[1])
                + 0.08 * math.cos(8 * a + phases[2])
                + 0.06 * math.sin(13 * a + phases[3])
                + 0.04 * math.cos(19 * a + phases[4])
            )
            pts.append((px + math.cos(a) * prx * wob, py + math.sin(a) * pry * wob))
        d.polygon(pts, fill=255)

    for _ in range(3):
        ang = rng.uniform(0, math.tau)
        nx = cx + math.cos(ang) * rx * 0.88
        ny = cy + math.sin(ang) * ry * 0.88
        nrx = rng.uniform(6, 12)
        nry = rng.uniform(5, 10)
        d.polygon([
            (nx - nrx, ny - nry * 0.4), (nx, ny - nry), (nx + nrx * 0.8, ny), (nx - nrx * 0.2, ny + nry * 0.8)
        ], fill=0)

    arr = np.asarray(mask, dtype=np.float32)
    return Image.fromarray(np.where(arr > 127, 255, 0).astype(np.uint8), mode='L')


def sample_mountain_texture(base_map: Image.Image, w: int, h: int, shape: str) -> Image.Image:
    """Tile/crop real hand-inked NCSoft mountain brushwork from unlabeled Balaurea rock patches."""
    patches = {
        'sarpan': (450, 356, 128, 80),
        'tiamaranta': (22, 305, 118, 92),
        'eye': (445, 360, 116, 86),
        'katalam': (18, 310, 112, 86),
        'danaria': (446, 354, 128, 84),
        'idian': (24, 308, 116, 88),
    }
    x0, y0, pw, ph = patches[shape]
    crop = base_map.crop((x0, y0, x0 + pw, y0 + ph)).convert('RGB')
    if shape in ('tiamaranta', 'danaria', 'idian'):
        crop = crop.transpose(Image.Transpose.FLIP_LEFT_RIGHT)
    if shape in ('eye', 'katalam'):
        crop = crop.transpose(Image.Transpose.FLIP_TOP_BOTTOM)
    return crop.resize((w, h), Image.Resampling.BICUBIC)


def paint_cartographic_island(radar: Image.Image, base_map: Image.Image, spec: dict) -> tuple[Image.Image, Image.Image]:
    """Return (island_rgba, highlight_rgba) textured with real NCSoft mountain inkwork."""
    _, _, w, h = spec['frame']
    mask = build_island_mask(w, h, spec['shape'])
    m_arr = np.asarray(mask, dtype=np.float32) / 255.0

    mtn = np.asarray(sample_mountain_texture(base_map, w, h, spec['shape']), dtype=np.float32)
    mtn_luma = (mtn[:, :, 0] * 0.299 + mtn[:, :, 1] * 0.587 + mtn[:, :, 2] * 0.114) / 255.0
    rad = np.asarray(radar.resize((w, h), Image.Resampling.BICUBIC).convert('RGB'), dtype=np.float32)
    tint = np.array(spec['tint'], dtype=np.float32)
    accent = np.array(spec['accent'], dtype=np.float32)
    styled = tint[None, None, :] * (mtn_luma[:, :, None] / 0.44) * 0.85 + accent[None, None, :] * np.clip(mtn_luma - 0.52, 0.0, 1.0)[:, :, None] * 0.65
    rgb = mtn * 0.52 + styled * 0.34 + rad * 0.14

    dil1 = np.asarray(mask.filter(ImageFilter.MaxFilter(3)), dtype=np.float32) / 255.0
    ero1 = np.asarray(mask.filter(ImageFilter.MinFilter(3)), dtype=np.float32) / 255.0
    inner_bevel = np.clip(m_arr - np.asarray(mask.filter(ImageFilter.MinFilter(5)), dtype=np.float32) / 255.0, 0.0, 1.0)
    ink_line = np.clip(dil1 - ero1, 0.0, 1.0)

    yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
    d2 = ((xx - w * 0.5) / (w * 0.28)) ** 2 + ((yy - h * 0.46) / (h * 0.28)) ** 2
    focal = np.exp(-d2 * 1.4)[:, :, None]
    focal_col = {
        'sarpan': np.array([210.0, 198.0, 138.0]),
        'tiamaranta': np.array([208.0, 96.0, 48.0]),
        'eye': np.array([224.0, 102.0, 44.0]),
        'katalam': np.array([206.0, 214.0, 218.0]),
        'danaria': np.array([108.0, 168.0, 188.0]),
        'idian': np.array([154.0, 122.0, 198.0]),
    }[spec['shape']]
    rgb = rgb * (1.0 - focal * 0.24) + focal_col[None, None, :] * (focal * 0.24)
    rgb = rgb * (1.0 - inner_bevel[:, :, None] * 0.16)
    ink = np.array([42.0, 32.0, 22.0], dtype=np.float32)
    rgb = rgb * (1.0 - ink_line[:, :, None] * 0.90) + ink[None, None, :] * (ink_line[:, :, None] * 0.90)

    out = Image.new('RGBA', (w, h), (0, 0, 0, 0))
    shadow = Image.new('RGBA', (w, h), (24, 18, 12, 0))
    shadow.putalpha(Image.fromarray((np.asarray(mask.filter(ImageFilter.GaussianBlur(3.0)), dtype=np.float32) * 0.52).astype(np.uint8), mode='L'))
    out.alpha_composite(shadow, (2, 3))

    outer_rip = np.asarray(mask.filter(ImageFilter.MaxFilter(5)), dtype=np.float32) / 255.0
    rip_ring = np.clip(outer_rip - dil1, 0.0, 1.0)
    rip = Image.new('RGBA', (w, h), (192, 178, 146, 0))
    rip.putalpha(Image.fromarray((rip_ring * 125.0).astype(np.uint8), mode='L'))
    out.alpha_composite(rip)

    land_alpha = (np.clip(m_arr + ink_line * 0.72, 0.0, 1.0) * 255.0).astype(np.uint8)
    land = Image.fromarray(np.dstack([np.clip(rgb, 0, 255).astype(np.uint8), land_alpha]), mode='RGBA')
    out.alpha_composite(land)

    gold_tint = np.array([232.0, 198.0, 78.0], dtype=np.float32)
    hl_rgb = gold_tint[None, None, :] * (mtn_luma[:, :, None] / 0.46) * 0.72 + rgb * 0.28
    hl_rgb = hl_rgb * (1.0 - ink_line[:, :, None] * 0.75) + np.array([96.0, 70.0, 20.0])[None, None, :] * (ink_line[:, :, None] * 0.75)
    hl_alpha = (np.clip(m_arr * 0.90 + ink_line * 0.65, 0.0, 1.0) * 255.0).astype(np.uint8)
    hl = Image.fromarray(np.dstack([np.clip(hl_rgb, 0, 255).astype(np.uint8), hl_alpha]), mode='RGBA')
    return out, hl


def render_gold_label(text: str, size: tuple[int, int] = (206, 22), font_path: Path = Path('C:/Windows/Fonts/georgia.ttf'),
                      center_x: int | None = None) -> Image.Image:
    """Render a delicate cream-gold serif map label matching L10N/enu ui/v5_l10n.dds."""
    w, h = size
    im = Image.new('RGBA', size, (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    font = ImageFont.truetype(str(font_path), 14)
    bbox = d.textbbox((0, 0), text, font=font, stroke_width=1)
    cx = (w / 2.0) if center_x is None else float(center_x)
    tx = cx - (bbox[2] - bbox[0]) / 2.0 - bbox[0]
    tx = max(2.0, min(tx, w - (bbox[2] - bbox[0]) - 2.0 - bbox[0]))
    ty = (h - (bbox[3] - bbox[1])) / 2.0 - bbox[1]
    d.text((tx, ty + 1), text, font=font, fill=(38, 30, 16, 150))
    d.text((tx, ty), text, font=font, fill=(246, 240, 214, 255), stroke_width=1, stroke_fill=(116, 98, 52, 220))
    return im

def pack_bgra32_dds(image: Image.Image, template_header: bytes) -> bytes:
    """Write uncompressed 32-bit BGRA DDS preserving the original 128-byte CryEngine header."""
    if len(template_header) != 128 or template_header[:4] != b'DDS ':
        raise ValueError('Invalid DDS template header')
    rgba = np.asarray(image.convert('RGBA'), dtype=np.uint8)
    h, w = struct.unpack_from('<II', template_header, 12)
    if rgba.shape[:2] != (h, w):
        raise ValueError(f'DDS size mismatch: got {rgba.shape[:2]}, expected {(h, w)}')
    bgra = rgba[:, :, [2, 1, 0, 3]]
    return template_header + bgra.tobytes()


def update_world_id(raw: bytes) -> bytes:
    root = binary_xml(raw)
    existing = {el.get('id') for el in root.findall('data')}
    added = 0
    for wid, cname, pvp in RESTORED_WORLD_IDS:
        if wid in existing:
            continue
        attrs = {
            'cool_time': '180' if wid != '600070000' else '15',
            'except_intersvr': '3',
            'except_specialize': '1',
            'id': wid,
            'max_user': '200',
            'no_return_battlefield': '1',
            'pve_attack_ratio_magical_dark': '0',
            'pve_attack_ratio_magical_light': '0',
            'pve_attack_ratio_physical_dark': '0',
            'pve_attack_ratio_physical_light': '0',
            'pve_defend_ratio_magical_dark': '0',
            'pve_defend_ratio_magical_light': '0',
            'pve_defend_ratio_physical_dark': '0',
            'pve_defend_ratio_physical_light': '0',
            'show_pvp_option_area': pvp,
            'show_pvp_state': pvp,
        }
        el = ET.Element('data', attrs)
        el.text = cname
        root.append(el)
        added += 1
    if added == 0:
        return raw
    return encode_binary_xml(root)


def update_under_world_xml(raw_stub: bytes, raw_light: bytes) -> bytes:
    """Populate the empty 673-byte client_world_ldf5_under.xml stub from LDF5_Under_L."""
    stub = binary_xml(raw_stub)
    light = binary_xml(raw_light)
    for tag in ('subzones', 'npc_infos'):
        dst = stub.find(tag)
        src = light.find(tag)
        if dst is not None and src is not None:
            dst.clear()
            for child in list(src):
                dst.append(child)
    return encode_binary_xml(stub)


def update_zonemap_xml(raw: bytes) -> bytes:
    """Ensure all 6 restored maps exist in zonemap.xml with <map_category>dragon</map_category>."""
    root = binary_xml(raw)
    by_id = {el.findtext('id'): el for el in root.findall('zonemap')}

    # 600040000 Tiamat_Down exists in 4.8 zonemap.xml without <map_category>dragon</map_category>.
    td = by_id.get('600040000')
    if td is not None:
        cat = td.find('map_category')
        if cat is None:
            ET.SubElement(td, 'map_category').text = 'dragon'
        else:
            cat.text = 'dragon'

    # 600070000 LDF5_Under is absent in 4.8 zonemap.xml (only 210090000/220100000 exist).
    under = by_id.get('600070000')
    if under is None:
        el = ET.SubElement(root, 'zonemap')
        ET.SubElement(el, 'id').text = '600070000'
        ET.SubElement(el, 'name').text = 'LDF5_Under'
        ET.SubElement(el, 'world_width').text = '1536'
        ET.SubElement(el, 'world_height').text = '1536'
        ET.SubElement(el, 'map_category').text = 'dragon'
    else:
        cat = under.find('map_category')
        if cat is None:
            ET.SubElement(under, 'map_category').text = 'dragon'
        else:
            cat.text = 'dragon'

    # Sanity-assert all 6 restored maps belong to the dragon (Balaurea) category.
    after = {el.findtext('id'): el.findtext('map_category') for el in root.findall('zonemap')}
    for wid in ('600020000', '600030000', '600040000', '600050000', '600060000', '600070000'):
        assert after.get(wid) == 'dragon', f'zonemap.xml missing dragon category for {wid}: {after.get(wid)!r}'
    return encode_binary_xml(root)


def update_ui_preload(raw: bytes) -> bytes:
    root = binary_xml(raw)
    skins = {el.get('name'): el for el in root.iter('Skin')}
    for spec in ZONES:
        key = spec['key']
        ax, ay, aw, ah = spec['atlas_src']
        mx, my, mw, mh = spec['mini_src']
        for name, tex, rect in [
            (f'new_map_highlight_zone_{key}', 'Textures/UI/worldmap_dragon_1', f'{ax},{ay},{aw},{ah}'),
            (f'new_mini_map_highlight_zone_{key}', 'Textures/UI/worldmap_dragon_BB', f'{mx},{my},{mw},{mh}'),
            (f'map_zone_text_{key}', spec['text_skin'][0], spec['text_skin'][1]),
        ]:
            el = skins.get(name)
            if el is None:
                el = ET.SubElement(root, 'Skin', {'name': name, 'src_image': rect, 'texture': tex})
                skins[name] = el
            else:
                el.set('texture', tex)
                el.set('src_image', rect)
    return encode_binary_xml(root)


def update_map_dialog_xml(raw: bytes, include_text_widgets: bool) -> bytes:
    root = binary_xml(raw)
    restored_keys = {z['key'] for z in ZONES}

    full_container = next(el for el in root.iter('Widget') if el.get('name') == 'region_dragon_container')
    mini_container = next(el for el in root.iter('Widget') if el.get('name') == 'mini_region_dragon_container')

    def remove_old(container, prefixes):
        for child in list(container):
            nm = child.get('name') or ''
            if any(nm == p + k for p in prefixes for k in restored_keys):
                container.remove(child)

    remove_old(full_container, ('highlight_zone_', 'text_', 'zone_'))
    remove_old(mini_container, ('mini_highlight_zone_', 'mini_zone_'))

    # Insert highlights before text before buttons so hit buttons always sit on top.
    for spec in ZONES:
        k = spec['key']
        fx, fy, fw, fh = spec['frame']
        hl = ET.Element('Widget', {'flag': 'not_visible', 'frame': f'{fx},{fy},{fw},{fh}', 'name': f'highlight_zone_{k}', 'type': 'image'})
        ET.SubElement(hl, 'Skin', {'name': f'new_map_highlight_zone_{k}'})
        full_container.append(hl)
    if include_text_widgets:
        for spec in ZONES:
            k = spec['key']
            tx, ty, tw, th = spec['text_frame']
            tw_el = ET.Element('Widget', {'frame': f'{tx},{ty},{tw},{th}', 'name': f'text_{k}', 'type': 'image'})
            ET.SubElement(tw_el, 'Skin', {'name': f'map_zone_text_{k}'})
            full_container.append(tw_el)
    for spec in ZONES:
        k = spec['key']
        fx, fy, fw, fh = spec['frame']
        full_container.append(ET.Element('Widget', {'frame': f'{fx},{fy},{fw},{fh}', 'name': f'zone_{k}', 'type': 'button'}))

    for spec in ZONES:
        k = spec['key']
        mx, my, mw, mh = spec['mini_frame']
        hl = ET.Element('Widget', {'flag': 'not_visible', 'frame': f'{mx},{my},{mw},{mh}', 'name': f'mini_highlight_zone_{k}', 'type': 'image'})
        ET.SubElement(hl, 'Skin', {'name': f'new_mini_map_highlight_zone_{k}'})
        mini_container.append(hl)
    for spec in ZONES:
        k = spec['key']
        mx, my, mw, mh = spec['mini_frame']
        mini_container.append(ET.Element('Widget', {'frame': f'{mx},{my},{mw},{mh}', 'name': f'mini_zone_{k}', 'tooltip': spec['tooltip'], 'type': 'button'}))

    return encode_binary_xml(root)


# Authentic NCSoft 4.x flight-transporter .seq files still intact inside stock 4.8 NA FlightPath.pak.
AUTHENTIC_FLIGHT_SEQS = {
    '171': 'ldf4b_turbatutofortli_001.seq',
    '248': 'ldf5a_loptoltw_001.seq',
    '249': 'ldf5a_ltwtolop_001.seq',
    '250': 'ldf5a_ltwtoshuspot01_001.seq',
    '251': 'ldf5a_shuspot01toltw_001.seq',
    '252': 'ldf5a_doptodtw_001.seq',
    '253': 'ldf5a_dtwtodop_001.seq',
    '254': 'ldf5a_dtwtoshuspot02_001.seq',
    '255': 'ldf5a_shuspot02todtw_001.seq',
    '262': 'ldf5b_dtwtoshuspot02_001.seq',
}

FLIGHT_WORLD_MAP = {
    '600020000': ('LDF4a', 'ldf4a', 3072),
    '600030000': ('LDF4b', 'ldf4b', 3072),
    '600040000': ('Tiamat_Down', 'tiamat_down', 1536),
    '600050000': ('LDF5a', 'ldf5a', 3072),
    '600060000': ('LDF5b', 'ldf5b', 3072),
    '600070000': ('LDF5_Under', 'ldf5_under', 1536),
}


def load_live_flypaths(repo: Path) -> list[dict]:
    root = ET.parse(repo / 'game-server/data/static_data/flypath_template.xml').getroot()
    routes = []
    for el in root.findall('flypath_location'):
        sw = el.get('sworld')
        if sw not in FLIGHT_WORLD_MAP:
            continue
        wname = FLIGHT_WORLD_MAP[sw][0]
        routes.append({
            'id': el.get('id'),
            'sx': float(el.get('sx')), 'sy': float(el.get('sy')), 'sz': float(el.get('sz')),
            'sworld': wname,
            'sworld_id': sw,
            'ex': float(el.get('ex')), 'ey': float(el.get('ey')), 'ez': float(el.get('ez')),
            'eworld': FLIGHT_WORLD_MAP.get(el.get('eworld'), (wname,))[0],
            'time': float(el.get('time', '30')),
        })
    return routes


def load_git_flypaths(repo: Path, commit: str) -> list[dict]:
    raw = subprocess.check_output(
        ['git', '-C', str(repo), 'show', f'{commit}:game-server/data/static_data/flypath_template.xml'],
        stderr=subprocess.DEVNULL,
    )
    root = ET.fromstring(raw)
    routes = []
    for el in root.findall('flypath_location'):
        sw = el.get('sworld')
        if sw not in FLIGHT_WORLD_MAP:
            continue
        wname = FLIGHT_WORLD_MAP[sw][0]
        routes.append({
            'id': el.get('id'),
            'sx': float(el.get('sx')), 'sy': float(el.get('sy')), 'sz': float(el.get('sz')),
            'sworld': wname,
            'sworld_id': sw,
            'ex': float(el.get('ex')), 'ey': float(el.get('ey')), 'ez': float(el.get('ez')),
            'eworld': FLIGHT_WORLD_MAP.get(el.get('eworld'), (wname,))[0],
            'time': float(el.get('time', '30')),
        })
    return routes


def _vec_norm(v: tuple[float, float, float]) -> tuple[float, float, float]:
    l = math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
    return (v[0] / l, v[1] / l, v[2] / l) if l > 1e-9 else (0.0, 1.0, 0.0)


def _vec_cross(a: tuple[float, float, float], b: tuple[float, float, float]) -> tuple[float, float, float]:
    return (a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])


def _mat_to_q_wxyz(c0: tuple[float, float, float], c1: tuple[float, float, float],
                    c2: tuple[float, float, float]) -> tuple[float, float, float, float]:
    m00, m10, m20 = c0
    m01, m11, m21 = c1
    m02, m12, m22 = c2
    tr = m00 + m11 + m22
    if tr > 0.0:
        s = math.sqrt(tr + 1.0) * 2.0
        q = (0.25 * s, (m21 - m12) / s, (m02 - m20) / s, (m10 - m01) / s)
    elif m00 > m11 and m00 > m22:
        s = math.sqrt(1.0 + m00 - m11 - m22) * 2.0
        q = ((m21 - m12) / s, 0.25 * s, (m01 + m10) / s, (m02 + m20) / s)
    elif m11 > m22:
        s = math.sqrt(1.0 + m11 - m00 - m22) * 2.0
        q = ((m02 - m20) / s, (m01 + m10) / s, 0.25 * s, (m12 + m21) / s)
    else:
        s = math.sqrt(1.0 + m22 - m00 - m11) * 2.0
        q = ((m10 - m01) / s, (m02 + m20) / s, (m12 + m21) / s, 0.25 * s)
    qn = math.sqrt(sum(c * c for c in q))
    return tuple(c / qn for c in q)


def cry_look_quat(fwd: tuple[float, float, float],
                  prev_q: tuple[float, float, float, float] | None = None) -> tuple[float, float, float, float]:
    """Build CryEngine TrackView (w, x, y, z) quaternion using verified B_col-Y (local -Y forward)."""
    f = _vec_norm(fwd)
    c1 = (-f[0], -f[1], -f[2])
    up = (0.0, 0.0, 1.0) if abs(c1[2]) <= 0.99 else (1.0, 0.0, 0.0)
    c0 = _vec_norm(_vec_cross(c1, up))
    c2 = _vec_cross(c0, c1)
    q = _mat_to_q_wxyz(c0, c1, c2)
    if prev_q is not None and sum(a * b for a, b in zip(q, prev_q)) < 0.0:
        q = (-q[0], -q[1], -q[2], -q[3])
    return q


def load_flight_h32(client: Path, level_dir: str, world_size: int = 3072):
    """Load terrain/land_map.h32 from Levels/<level_dir>/Level.pak returning footprint_max(x, y)."""
    pak_path = client / f'Levels/{level_dir}/Level.pak'
    ver, entries, _ = parse_pak_raw(pak_path)
    table = KEYS[ver - 1]
    data = None
    for e in entries:
        if e['name'].lower().replace('\\', '/') == 'terrain/land_map.h32':
            p = bytearray(e['payload'])
            key_off = (e['comp_sz'] & 31) * 32 if ver == 1 else e['comp_sz'] & 1023
            for i in range(min(32, e['comp_sz'])):
                p[i] ^= table[key_off + i]
            data = zlib.decompress(p, -15) if e['method'] == 8 else bytes(p)
            break
    if data is None:
        raise KeyError(f'terrain/land_map.h32 not found in {pak_path}')
    side = int(round((len(data) // 3) ** 0.5))
    assert side * side * 3 == len(data), f'Unexpected h32 size {len(data)} in {level_dir}'
    step = world_size / side

    def sample(x: float, y: float) -> float:
        ix = max(0, min(side - 1, int(x / step)))
        iy = max(0, min(side - 1, int(y / step)))
        return struct.unpack_from('<H', data, (ix * side + iy) * 3)[0] / 32.0

    def footprint_max(x: float, y: float) -> float:
        return max(
            sample(x, y),
            sample(x - 2.0, y), sample(x + 2.0, y),
            sample(x, y - 2.0), sample(x, y + 2.0),
        )

    return footprint_max


def build_flight_trajectory(route: dict, hfn=None) -> tuple[list[tuple[float, float, float]], list[tuple[float, float, float]]]:
    """Compute smooth, terrain-cleared (solo_pts, cam_pts) matching stock 4.8 flight transporters."""
    dur = max(2.0, route['time'])
    sx, sy, sz = route['sx'], route['sy'], route['sz']
    ex, ey, ez = route['ex'], route['ey'], route['ez']
    dxy = math.hypot(ex - sx, ey - sy)
    n_keys = max(16, min(32, int(round(dur / 2.2))))
    step_dense = max(2.0, min(5.0, dxy / max(n_keys * 8, 80)))
    n_dense = max(n_keys * 8, int(round(dxy / max(step_dense, 1e-6))))
    xs = [sx + (ex - sx) * (i / n_dense) for i in range(n_dense + 1)]
    ys = [sy + (ey - sy) * (i / n_dense) for i in range(n_dense + 1)]
    ds = dxy / n_dense

    z0 = sz
    if hfn is not None and sz < hfn(sx, sy) + 0.2 and (hfn(sx, sy) - sz) < 1.5:
        z0 = min(sz + 0.8, hfn(sx, sy) + 0.3)
    z1 = ez
    if hfn is not None and ez < hfn(ex, ey) + 0.2 and (hfn(ex, ey) - ez) < 1.5:
        z1 = min(ez + 0.8, hfn(ex, ey) + 0.3)

    zs = []
    for i in range(n_dense + 1):
        t = i / n_dense
        z_lin = z0 * (1.0 - t) + z1 * t
        dist_end = min(t, 1.0 - t) * dxy
        ramp = min(1.0, dist_end / 120.0)
        base_arc = min(38.0, max(16.0, dxy * 0.035)) * math.sin(math.pi * t)
        z_req = z_lin + base_arc
        if hfn is not None and 0 < i < n_dense:
            h_loc = max(
                hfn(xs[i], ys[i]),
                hfn(xs[i] + 10.0, ys[i]), hfn(xs[i] - 10.0, ys[i]),
                hfn(xs[i], ys[i] + 10.0), hfn(xs[i], ys[i] - 10.0),
                hfn(xs[i] + 18.0, ys[i]), hfn(xs[i] - 18.0, ys[i]),
                hfn(xs[i], ys[i] + 18.0), hfn(xs[i], ys[i] - 18.0),
            )
            clr = 2.0 + 24.0 * ramp
            z_req = max(z_req, h_loc + clr)
        zs.append(z_req)

    # Forward & backward slope-limit passes (tan(30 deg) ~= 0.58) for smooth ramps over ridges.
    max_slope = 0.58
    for i in range(1, n_dense):
        zs[i] = max(zs[i], zs[i - 1] - max_slope * ds)
    for i in range(n_dense - 1, 0, -1):
        zs[i] = max(zs[i], zs[i + 1] - max_slope * ds)
    zs[0] = z0
    zs[-1] = z1
    for _ in range(12):
        nxt = [z0]
        for i in range(1, n_dense):
            nxt.append(max(zs[i], 0.25 * zs[i - 1] + 0.5 * zs[i] + 0.25 * zs[i + 1]))
        nxt.append(z1)
        zs = nxt

    solo_pts: list[tuple[float, float, float]] = []
    for k in range(n_keys + 1):
        if k == 0:
            solo_pts.append((sx, sy, z0))
        elif k == n_keys:
            solo_pts.append((ex, ey, z1))
        else:
            u = k / n_keys
            c_idx = int(round(u * n_dense))
            half_w = max(1, int(round(0.55 * n_dense / n_keys)))
            lo = max(1, c_idx - half_w)
            hi = min(n_dense - 1, c_idx + half_w)
            solo_pts.append((xs[c_idx], ys[c_idx], max(zs[lo:hi + 1])))

    cam_pts: list[tuple[float, float, float]] = []
    for k in range(len(solo_pts)):
        u = k / n_keys
        p = solo_pts[k]
        p_prev = solo_pts[max(0, k - 1)]
        p_next = solo_pts[min(len(solo_pts) - 1, k + 1)]
        dx, dy = p_next[0] - p_prev[0], p_next[1] - p_prev[1]
        lxy = max(1e-6, math.hypot(dx, dy))
        ux, uy = dx / lxy, dy / lxy
        back = 5.0 + 4.5 * math.sin(math.pi * u)
        cx = p[0] - ux * back
        cy = p[1] - uy * back
        cz = p[2] + 1.8 + 1.4 * math.sin(math.pi * u)
        if hfn is not None:
            cz = max(cz, hfn(cx, cy) + 4.0)
        cam_pts.append((cx, cy, cz))

    if hfn is not None:
        for _ in range(3):
            for i in range(len(cam_pts) - 1):
                a, b = cam_pts[i], cam_pts[i + 1]
                for s in (0.25, 0.5, 0.75):
                    px = a[0] + (b[0] - a[0]) * s
                    py = a[1] + (b[1] - a[1]) * s
                    pz = a[2] + (b[2] - a[2]) * s
                    req = hfn(px, py) + 2.5
                    if pz < req:
                        lift = req - pz
                        cam_pts[i] = (a[0], a[1], a[2] + lift)
                        cam_pts[i + 1] = (b[0], b[1], b[2] + lift)
                        a, b = cam_pts[i], cam_pts[i + 1]
    return solo_pts, cam_pts


def _fmt_vec3(v: tuple[float, float, float]) -> str:
    return f'{v[0]:.2f},{v[1]:.2f},{v[2]:.2f}'


def _fmt_quat(q: tuple[float, float, float, float]) -> str:
    return f'{q[0]:.6f},{q[1]:.6f},{q[2]:.6f},{q[3]:.6f}'


def make_trackview_seq(name: str, route: dict, hfn=None) -> bytes:
    """Build a stock-4.8-compliant CryEngine TrackView .seq XML with soloself, Cam_01, wings, anims, audio & FX."""
    dur = max(2.0, route['time'])
    last_t = max(1.0, dur - 0.20)
    solo_pts, cam_pts = build_flight_trajectory(route, hfn)
    n_keys = len(solo_pts) - 1
    times = [0.0 if k == 0 else (last_t if k == n_keys else last_t * (k / n_keys)) for k in range(n_keys + 1)]

    # Build continuous (w, x, y, z) quaternion tracks.
    cam_rots: list[tuple[float, float, float, float]] = []
    solo_rots: list[tuple[float, float, float, float]] = []
    prev_cq = None
    prev_sq = None
    for k in range(n_keys + 1):
        s_pt, c_pt = solo_pts[k], cam_pts[k]
        aim = (s_pt[0] - c_pt[0], s_pt[1] - c_pt[1], s_pt[2] - c_pt[2])
        cq = cry_look_quat(aim, prev_cq)
        cam_rots.append(cq)
        prev_cq = cq

        p_prev = solo_pts[max(0, k - 1)]
        p_next = solo_pts[min(n_keys, k + 1)]
        tx, ty, tz = p_next[0] - p_prev[0], p_next[1] - p_prev[1], p_next[2] - p_prev[2]
        txy = max(1e-6, math.hypot(tx, ty))
        dz_clamped = max(-0.38 * txy, min(0.38 * txy, tz))
        sq = cry_look_quat((tx, ty, dz_clamped), prev_sq)
        solo_rots.append(sq)
        prev_sq = sq

    cam_pos_keys = []
    cam_rot_keys = []
    solo_pos_keys = []
    solo_rot_keys = []
    for k in range(n_keys + 1):
        tm = f'{times[k]:.4f}' if 0 < k < n_keys else (f'0' if k == 0 else f'{last_t:.4f}')
        tens = ' tens="1"' if (k == 0 or k == n_keys) else ''
        cam_pos_keys.append(f'    <Key ignorePhys="1"{tens} time="{tm}" value="{_fmt_vec3(cam_pts[k])}" />')
        cam_rot_keys.append(f'    <Key{tens} time="{tm}" value="{_fmt_quat(cam_rots[k])}" />')
        solo_pos_keys.append(f'    <Key ignorePhys="1"{tens} time="{tm}" value="{_fmt_vec3(solo_pts[k])}" />')
        solo_rot_keys.append(f'    <Key ignorePhys="1"{tens} time="{tm}" value="{_fmt_quat(solo_rots[k])}" />')

    # Animation track (ParamId="21") alternating PFflyF_001 and PFglide_001 every ~10 s.
    anim_keys = ['    <Key anim="PFflyF_001" length="0.9333334" loop="1" time="0" />']
    flap_intervals: list[tuple[float, float]] = []
    t_cur = 0.0
    is_flap = True
    while t_cur < last_t - 2.0:
        seg_end = min(last_t, t_cur + 10.0)
        if is_flap:
            flap_intervals.append((t_cur, seg_end))
        if seg_end < last_t - 2.0:
            is_flap = not is_flap
            if is_flap:
                anim_keys.append(f'    <Key anim="PFflyF_001" blend="0.30000001" length="0.9333334" loop="1" time="{seg_end:.4f}" />')
            else:
                anim_keys.append(f'    <Key anim="PFglide_001" blend="0.30000001" length="1.3333334" loop="1" time="{seg_end:.4f}" />')
        t_cur = seg_end

    # Wing-flap sound tracks (ParamId="9" and "10") staggered during flapping intervals.
    snd9_keys = []
    snd10_keys = []
    for a, b in flap_intervals:
        t9 = a + 0.2
        while t9 < min(b, last_t - 0.5):
            snd9_keys.append(
                f'    <Key desc="" duration="1.2410001" fadeoutStart="0" fadeoutTime="0" '
                f'filename="sounds\\cutscene\\path\\path_wing.ogg" InRadius="10" Is3D="1" Loop="0" '
                f'OutRadius="100" pan="127" Stream="0" time="{t9:.4f}" volume="255" />'
            )
            t9 += 2.0
        t10 = a + 1.2
        while t10 < min(b, last_t - 0.5):
            snd10_keys.append(
                f'    <Key desc="" duration="1.2410001" fadeoutStart="0" fadeoutTime="0" '
                f'filename="sounds\\cutscene\\path\\path_wing.ogg" InRadius="10" Is3D="1" Loop="0" '
                f'OutRadius="100" pan="127" Stream="0" time="{t10:.4f}" volume="255" />'
            )
            t10 += 2.0

    fx_start_clear = min(7.0, last_t)
    fx_end_t = max(0.0, last_t - 1.0)
    cam_end_pos = _fmt_vec3(cam_pts[-1])
    cam_end_rot = _fmt_quat(cam_rots[-1])
    solo_start_pos = _fmt_vec3(solo_pts[0])
    solo_end_pos = _fmt_vec3(solo_pts[-1])
    solo_end_rot = _fmt_quat(solo_rots[-1])
    dur_s = f'{dur:.2f}'
    last_s = f'{last_t:.4f}'

    snd9_block = (
        f'   <Track EndTime="{dur_s}" Flags="0" ParamId="9" StartTime="0" >\r\n'
        + '\r\n'.join(snd9_keys) + '\r\n'
        f'   </Track>\r\n'
    ) if snd9_keys else ''
    snd10_block = (
        f'   <Track EndTime="{dur_s}" Flags="0" ParamId="10" StartTime="0" >\r\n'
        + '\r\n'.join(snd10_keys) + '\r\n'
        f'   </Track>\r\n'
    ) if snd10_keys else ''

    body = (
        f'<Sequence EndTime="{dur_s}" Flags="0" Name="{name}" StartTime="0" TextFile="" >\r\n'
        f' <Nodes>\r\n'
        f'  <Node GroupName="default" Id="0" Name="Scene" NodeClass="0" Type="2" >\r\n'
        f'   <Track EndTime="{dur_s}" Flags="0" ParamId="8" StartTime="0" >\r\n'
        f'    <Key node="Cam_01" time="0" />\r\n'
        f'   </Track>\r\n'
        f'  </Node>\r\n'
        f'  <Node EntityClass="CameraSource" EntityClassId="117" FOV="80" GroupName="default" Id="752265370" '
        f'Name="Cam_01" NodeClass="0" Pos="{cam_end_pos}" Rotate="{cam_end_rot}" Scale="1,1,1" Type="3" >\r\n'
        f'   <Track Flags="0" ParamId="1" >\r\n'
        + '\r\n'.join(cam_pos_keys) + '\r\n'
        f'   </Track>\r\n'
        f'   <Track Flags="0" ParamId="2" >\r\n'
        + '\r\n'.join(cam_rot_keys) + '\r\n'
        f'   </Track>\r\n'
        f'   <Track Flags="0" ParamId="0" >\r\n'
        f'    <Key time="0" value="80" />\r\n'
        f'   </Track>\r\n'
        f'  </Node>\r\n'
        f'  <Node EntityClass="BasicEntity" EntityClassId="4" GroupName="default" Id="-1434417701" '
        f'Name="soloself" NodeClass="0" ObjectName="objects\\pc\\dm\\mesh\\dm.cgf" '
        f'Pos="{solo_end_pos}" Rotate="{solo_end_rot}" Scale="1,1,1" Type="1" >\r\n'
        f'   <Track EndTime="{dur_s}" Flags="0" ParamId="7" StartTime="0" >\r\n'
        f'    <Key fadeTime="0" time="0" />\r\n'
        f'    <Key fadeTime="0" time="0" />\r\n'
        f'    <Key fadeTime="0" time="{last_s}" />\r\n'
        f'   </Track>\r\n'
        f'   <Track EndTime="{dur_s}" Flags="0" ParamId="4" StartTime="0" >\r\n'
        f'    <Key event="Attach" time="0" to="Wing_bone" what="wing" />\r\n'
        f'   </Track>\r\n'
        f'   <Track Flags="0" ParamId="1" >\r\n'
        + '\r\n'.join(solo_pos_keys) + '\r\n'
        f'   </Track>\r\n'
        f'   <Track Flags="0" ParamId="2" >\r\n'
        + '\r\n'.join(solo_rot_keys) + '\r\n'
        f'   </Track>\r\n'
        f'   <Track EndTime="{dur_s}" Flags="0" ParamId="21" StartTime="0" >\r\n'
        + '\r\n'.join(anim_keys) + '\r\n'
        f'   </Track>\r\n'
        + snd9_block
        + snd10_block
        + f'   <Track EndTime="{dur_s}" Flags="0" ParamId="59" StartTime="0" >\r\n'
        f'    <Key bonename="GB_Body" effect="sys_pathfly.pathfly.body" scale="1" time="0" />\r\n'
        f'    <Key bonename="" scale="1" time="{last_s}" />\r\n'
        f'   </Track>\r\n'
        f'   <Track EndTime="{dur_s}" Flags="0" ParamId="106" StartTime="0" >\r\n'
        f'    <Key bonename="Bip01 Spine" effect="sys_pathfly.pathfly.sprite" scale="1" time="0" />\r\n'
        f'    <Key bonename="" scale="1" time="{last_s}" />\r\n'
        f'   </Track>\r\n'
        f'  </Node>\r\n'
        f'  <Node EntityClass="ParticleEffect" EntityClassId="153" GroupName="default" Id="-647672659" '
        f'Name="Effect_start" NodeClass="0" Pos="{solo_start_pos}" Rotate="1,0,0,0" Scale="1,1,1" Type="1" >\r\n'
        f'   <Track Flags="0" ParamId="1" >\r\n'
        f'    <Key cont="-1" ignorePhys="1" time="0" value="{solo_start_pos}" />\r\n'
        f'    <Key time="{last_s}" value="{solo_start_pos}" />\r\n'
        f'   </Track>\r\n'
        f'   <Track Flags="0" ParamId="2" >\r\n'
        f'    <Key time="0" value="1,0,0,0" />\r\n'
        f'   </Track>\r\n'
        f'   <Track EndTime="{dur_s}" Flags="0" ParamId="59" StartTime="0" >\r\n'
        f'    <Key bonename="" effect="skill_healing.healing.hit_fast" scale="3" time="0" />\r\n'
        f'    <Key bonename="" scale="1" time="{fx_start_clear:.4f}" />\r\n'
        f'   </Track>\r\n'
        f'   <Track EndTime="{dur_s}" Flags="0" ParamId="106" StartTime="0" >\r\n'
        f'    <Key bonename="" effect="skill_healing.healing.hit_party" scale="3" time="0" />\r\n'
        f'    <Key bonename="" scale="1" time="{fx_start_clear:.4f}" />\r\n'
        f'   </Track>\r\n'
        f'  </Node>\r\n'
        f'  <Node EntityClass="ParticleEffect" EntityClassId="153" GroupName="default" Id="2072228721" '
        f'Name="Effect_end" NodeClass="0" Pos="{solo_end_pos}" Rotate="1,0,0,0" Scale="1,1,1" Type="1" >\r\n'
        f'   <Track Flags="0" ParamId="1" >\r\n'
        f'    <Key time="{last_s}" value="{solo_end_pos}" />\r\n'
        f'   </Track>\r\n'
        f'   <Track Flags="0" ParamId="2" >\r\n'
        f'    <Key time="{last_s}" value="1,0,0,0" />\r\n'
        f'   </Track>\r\n'
        f'   <Track EndTime="{dur_s}" Flags="0" ParamId="59" StartTime="0" >\r\n'
        f'    <Key bonename="" effect="skill_healing.healing.hit_fast" scale="3" time="{fx_end_t:.4f}" />\r\n'
        f'   </Track>\r\n'
        f'   <Track EndTime="{dur_s}" Flags="0" ParamId="106" StartTime="0" >\r\n'
        f'    <Key bonename="" effect="skill_healing.healing.hit_party" scale="3" time="{fx_end_t:.4f}" />\r\n'
        f'   </Track>\r\n'
        f'  </Node>\r\n'
        f' </Nodes>\r\n'
        f'</Sequence>\r\n'
    )
    return body.encode('utf-8')


def _parse_seq_soloself_bounds(seq_bytes: bytes) -> tuple[tuple[float, float, float], tuple[float, float, float], float]:
    root = ET.fromstring(seq_bytes.decode('utf-8', 'replace'))
    solo = next((nd for nd in root.findall('.//Node') if (nd.get('Name') or '').lower() == 'soloself'), None)
    assert solo is not None, 'Authentic flight .seq missing soloself node'
    tr1 = next((tr for tr in solo.findall('Track') if tr.get('ParamId') == '1'), None)
    assert tr1 is not None, 'Authentic flight .seq soloself missing ParamId=1 position track'
    keys = tr1.findall('Key')
    assert keys, 'Authentic flight .seq soloself ParamId=1 has no keys'
    s_pos = tuple(map(float, keys[0].get('value').split(',')))
    e_pos = tuple(map(float, keys[-1].get('value').split(',')))
    dur = float(root.get('EndTime'))
    return s_pos, e_pos, dur


def _load_windpath_ids(repo: Path) -> set[str]:
    ws_root = ET.parse(repo / 'game-server/data/static_data/windstreams/windstreams.xml').getroot()
    return {
        loc.get('id')
        for ws in ws_root.findall('windstream')
        if ws.get('mapid') in FLIGHT_WORLD_MAP
        for loc in ws.findall('locations/location')
        if loc.get('fly_path') == 'WIND_PATH'
    }


def _set_path_group_fields(pg: ET.Element, seq_name: str, sx: float, sy: float, sz: float, sworld: str,
                           ex: float, ey: float, ez: float, eworld: str, fly_time: float) -> None:
    _set_child_text(pg, 'fixed_camera', 'false')
    p = pg.find('path')
    if p is None:
        p = ET.SubElement(pg, 'path')
    _set_child_text(p, 'id', '1')
    _set_child_text(p, 'file', seq_name)
    st = pg.find('start')
    if st is None:
        st = ET.SubElement(pg, 'start')
    _set_child_text(st, 'x', f'{sx:.2f}')
    _set_child_text(st, 'y', f'{sy:.2f}')
    _set_child_text(st, 'z', f'{sz:.2f}')
    _set_child_text(st, 'world', sworld)
    en = pg.find('end')
    if en is None:
        en = ET.SubElement(pg, 'end')
    _set_child_text(en, 'x', f'{ex:.2f}')
    _set_child_text(en, 'y', f'{ey:.2f}')
    _set_child_text(en, 'z', f'{ez:.2f}')
    _set_child_text(en, 'world', eworld)
    _set_child_text(pg, 'fly_time', f'{fly_time:.2f}')


def stage_flight_seqs_only(client: Path, repo: Path, stage: Path, flypath_commit: str | None = None) -> dict:
    """Rebuild all 57 restored non-windstream flight .seq entries in Data/FlightPath/FlightPath.pak.

    Re-links 10 authentic NCSoft .seq files intact in stock 4.8 and generates terrain-cleared
    full-soloself TrackView XMLs for the remaining 47 routes. Never touches WIND_PATH entries,
    client_airports.xml, or client_airline.xml.
    """
    routes = load_git_flypaths(repo, flypath_commit) if flypath_commit else load_live_flypaths(repo)
    windpath_ids = _load_windpath_ids(repo)
    hmaps = {
        mid: load_flight_h32(client, ldir, wsize)
        for mid, (_wn, ldir, wsize) in FLIGHT_WORLD_MAP.items()
        if wsize == 3072
    }

    fp_src = client / 'Data/FlightPath/FlightPath.pak'
    fp_replacements: dict[str, bytes] = {}
    relinked: list[dict] = []
    rebuilt: list[dict] = []
    with read_pak(fp_src) as z:
        fp_names_lower = {n.lower(): n for n in z.namelist()}
        fp_root = binary_xml(z.read('fly_path.xml'))
        pg_by_id = {pg.findtext('group_id'): pg for pg in fp_root}

        for r in routes:
            gid = r['id']
            if gid in windpath_ids:
                continue
            pg = pg_by_id.get(gid)
            if pg is not None and pg.find('wind') is not None:
                raise AssertionError(f'Refusing to touch fly_path group_id={gid} with <wind> child')
            if pg is None:
                pg = ET.SubElement(fp_root, 'path_group')
                _set_child_text(pg, 'group_id', gid)

            if gid in AUTHENTIC_FLIGHT_SEQS:
                auth_fn = AUTHENTIC_FLIGHT_SEQS[gid]
                real_name = fp_names_lower.get(auth_fn.lower())
                assert real_name is not None, f'Missing authentic flight seq {auth_fn} in FlightPath.pak'
                s_pos, e_pos, dur = _parse_seq_soloself_bounds(z.read(real_name))
                _set_path_group_fields(
                    pg, real_name,
                    s_pos[0], s_pos[1], s_pos[2], r['sworld'],
                    e_pos[0], e_pos[1], e_pos[2], r['eworld'],
                    dur,
                )
                relinked.append({
                    'id': gid, 'world': r['sworld'], 'file': real_name,
                    'start': [round(v, 2) for v in s_pos], 'end': [round(v, 2) for v in e_pos],
                    'fly_time': round(dur, 2),
                })
            else:
                seq_name = f"af_{r['sworld'].lower()}_{gid}.seq"
                hfn = hmaps.get(r['sworld_id'])
                solo_pts, cam_pts = build_flight_trajectory(r, hfn)
                seq_bytes = make_trackview_seq(seq_name[:-4], r, hfn)
                # Validate XML structure + required nodes immediately.
                rt = ET.fromstring(seq_bytes.decode('utf-8'))
                assert any(nd.get('Name') == 'soloself' for nd in rt.findall('.//Node'))
                assert any(nd.get('Name') == 'Cam_01' for nd in rt.findall('.//Node'))
                fp_replacements[seq_name] = seq_bytes
                _set_path_group_fields(
                    pg, seq_name,
                    solo_pts[0][0], solo_pts[0][1], solo_pts[0][2], r['sworld'],
                    solo_pts[-1][0], solo_pts[-1][1], solo_pts[-1][2], r['eworld'],
                    r['time'],
                )
                rebuilt.append({
                    'id': gid, 'world': r['sworld'], 'file': seq_name,
                    'keys': len(solo_pts), 'fly_time': round(r['time'], 2),
                })

        fp_replacements['fly_path.xml'] = encode_binary_xml(fp_root)

    fp_rep = replace_pak_entries(fp_src, stage / 'Data/FlightPath/FlightPath.pak', fp_replacements)
    print(f'OK: staged FlightPath.pak (flight-seqs-only: relinked={len(relinked)}, rebuilt={len(rebuilt)})', fp_rep)
    return {
        'archives': {'Data/FlightPath/FlightPath.pak': fp_rep},
        'relinked': relinked,
        'rebuilt': rebuilt,
    }


# Exact world-map pin layout on the bottom half (y=240..480, x=0..400) of
# Textures/ui/ui.pak::teleport_world_{light,dark}_dragon.dds — verified zero overlap
# with all existing 4.8 pins (LF4 127,278 / Port 122,302 / LF5 Ship 128,323 / LF5 160,365 /
# Levinshor 209,320 / Kaldor 100,386 / DF4 285,277 / Port 275,282 / DF5 Ship 263,326 / DF5 216,368).
WORLD_TELEPORT_AIRPORTS = {
    '315': ('LDF4a_Airport_ZONE_OP',   'STR_LDF4a_Airport_ZONE_OP',   'all',   206, 288),
    '137': ('LDF4a_Airport_ZONE_Li',   'STR_LDF4a_Airport_ZONE_Li',   'light', 170, 308),
    '138': ('LDF4a_Airport_ZONE_Da',   'STR_LDF4a_Airport_ZONE_Da',   'dark',  242, 308),
    '201': ('LDF4b_Airport_ZONE_OP_L', 'STR_LDF4b_Airport_ZONE_OP_L', 'light', 302, 334),
    '202': ('LDF4b_Airport_ZONE_OP_D', 'STR_LDF4b_Airport_ZONE_OP_D', 'dark',  302, 334),
    '299': ('LDF5a_Airport_ZONE_OP_L', 'STR_LDF5a_Airport_ZONE_OP_L', 'light',  78, 434),
    '300': ('LDF5a_Airport_ZONE_OP_D', 'STR_LDF5a_Airport_ZONE_OP_D', 'dark',   78, 434),
    '301': ('LDF5b_Airport_ZONE_OP_L', 'STR_LDF5b_Airport_ZONE_OP_L', 'light', 308, 412),
    '302': ('LDF5b_Airport_ZONE_OP_D', 'STR_LDF5b_Airport_ZONE_OP_D', 'dark',  308, 412),
}

# World-map hub airlines (airline_id -> (airline_world, cur_airport_name))
WORLD_HUB_AIRLINES = {
    '11': ('Light_dragon', 'LDF4a_Airport_ZONE_OP'),
    '60': ('Dark_dragon',  'LDF4a_Airport_ZONE_OP'),
    '12': ('Light_dragon', 'LDF4b_Airport_ZONE_OP_L'),
    '61': ('Dark_dragon',  'LDF4b_Airport_ZONE_OP_D'),
    '13': ('Light_dragon', 'LDF5a_Airport_ZONE_OP_L'),
    '62': ('Dark_dragon',  'LDF5a_Airport_ZONE_OP_D'),
    '14': ('Light_dragon', 'LDF5b_Airport_ZONE_OP_L'),
    '63': ('Dark_dragon',  'LDF5b_Airport_ZONE_OP_D'),
}

EXISTING_WORLD_HUB_IDS = ('1', '50', '7', '56', '8', '57', '1131', '1132', '1147', '1162')

MAP_ID_TO_ZONE_KEY = {
    '600020000': 'LDF4a',
    '600030000': 'LDF4b',
    '600050000': 'LDF5a',
    '600060000': 'LDF5b',
}

SPAWN_FILES = {
    '600020000': '600020000_Sarpan.xml',
    '600030000': '600030000_Tiamaranta.xml',
    '600050000': '600050000_Katalam.xml',
    '600060000': '600060000_Danaria.xml',
}


def project_zone_map_pos(wx: float, wy: float) -> tuple[int, int]:
    """Project 3072x3072 CryEngine world coords onto 400x480 teleport_<zone>.dds canvas.

    Calibrated from stock 4.8 LF5/DF5 internal airports: ui_x tracks +wy (East), ui_y tracks +wx (South).
    """
    ux = round(10.0 + 360.0 * (wy / 3072.0))
    uy = round(88.0 + 344.0 * (wx / 3072.0))
    return max(12, min(388, ux)), max(92, min(438, uy))


def _set_child_text(parent: ET.Element, tag: str, text: str) -> None:
    el = parent.find(tag)
    if el is None:
        el = ET.SubElement(parent, tag)
    el.text = str(text)


def load_npc_spawns_for_maps(repo: Path) -> dict[str, tuple[str, float, float]]:
    spawns: dict[str, tuple[str, float, float]] = {}
    spawn_dir = repo / 'game-server/data/static_data/spawns/Npcs'
    for mapid, fname in SPAWN_FILES.items():
        path = spawn_dir / fname
        if not path.is_file():
            continue
        root = ET.parse(path).getroot()
        for sp in root.findall('.//spawn'):
            nid = sp.get('npc_id')
            spot = sp.find('spot')
            if nid and spot is not None and spot.get('x') and spot.get('y'):
                spawns.setdefault(nid, (mapid, float(spot.get('x')), float(spot.get('y'))))
    return spawns


def update_flightpath_teleports(client: Path, repo: Path, flypath_commit: str,
                                ap_raw: bytes, al_raw: bytes, fp_raw: bytes) -> tuple[bytes, bytes, dict]:
    """Restore 4.7.5 Balaurea airports & airlines in client_airports.xml / client_airline.xml.

    Matches game-server/data/static_data/npc_teleporter.xml & teleport_location.xml 1-for-1
    while keeping all existing 4.8 airports/airlines/quest gates intact.
    """
    ap_root = binary_xml(ap_raw)
    al_root = binary_xml(al_raw)
    fp_root = binary_xml(fp_raw)
    live_fp_gids = {el.findtext('group_id') for el in fp_root if el.findtext('group_id')}

    # Load server teleport tables.
    tl_root = ET.parse(repo / 'game-server/data/static_data/teleport_location.xml').getroot()
    nt_root = ET.parse(repo / 'game-server/data/static_data/npc_teleporter.xml').getroot()
    tl_by_id = {el.get('loc_id'): dict(el.attrib) for el in tl_root}

    # Load NPC -> airlines_name mapping from Data/NPCs/NPCs.pak (both npc and monster tables).
    npc_airlines = {}
    with read_pak(client / 'Data/NPCs/NPCs.pak') as z:
        for member in ('client_npcs_npc.xml', 'client_npcs_monster.xml'):
            for el in binary_xml(z.read(member)):
                nid = el.findtext('id')
                aname = el.findtext('airlines_name') or ''
                if nid and aname:
                    npc_airlines[nid] = aname

    # Load client string keys from L10N/enu/data/data.pak::strings/client_strings_level.xml.
    with read_pak(client / 'L10N/enu/data/data.pak') as z:
        sl_root = binary_xml(z.read('strings/client_strings_level.xml'))
    str_by_id = {s.findtext('id'): s.findtext('name') for s in sl_root.iter('string') if s.findtext('id')}

    # Load flightpath endpoints from git to supply coordinates for 25 loc_ids lacking posX/posY.
    fp_git_raw = subprocess.check_output(
        ['git', '-C', str(repo), 'show', f'{flypath_commit}:game-server/data/static_data/flypath_template.xml'],
        stderr=subprocess.DEVNULL,
    )
    fp_git_by_id = {e.get('id'): dict(e.attrib) for e in ET.fromstring(fp_git_raw).findall('flypath_location')}
    npc_spawns = load_npc_spawns_for_maps(repo)

    # Index existing airports and airlines.
    ap_by_id = {el.findtext('id'): el for el in ap_root}
    ap_by_name = {el.findtext('name').lower(): el for el in ap_root}
    al_by_id = {el.findtext('id'): el for el in al_root}

    # Gather every flight_id referenced per loc_id in npc_teleporter.xml.
    loc_to_fids: dict[str, list[str]] = {}
    for el in nt_root:
        for loc in el.findall('.//telelocation'):
            fid = loc.get('teleportid')
            if fid and fid != '0':
                loc_to_fids.setdefault(loc.get('loc_id'), []).append(fid)

    def resolve_world_xy(loc_id: str) -> tuple[float, float]:
        info = tl_by_id[loc_id]
        if info.get('posX') and info.get('posY'):
            wx, wy = float(info['posX']), float(info['posY'])
            if wx != 0.0 or wy != 0.0:
                return wx, wy
        for fid in loc_to_fids.get(loc_id, []):
            key = fid[:-3] if fid.endswith('001') and fid[:-3] in fp_git_by_id else fid
            if key in fp_git_by_id:
                r = fp_git_by_id[key]
                return float(r['ex']), float(r['ey'])
        raise ValueError(f'Unable to resolve world coords for loc_id={loc_id} ({info})')

    def ensure_airport(aid: str, name: str, desc: str, race: str, ux: int, uy: int) -> str:
        if aid in ap_by_id:
            existing = ap_by_id[aid]
            return existing.findtext('name')
        if name in ap_by_name:
            raise ValueError(f'Airport name collision: {name} (wanted id={aid}, existing id={ap_by_name[name].findtext("id")})')
        el = ET.SubElement(ap_root, 'client_airport')
        _set_child_text(el, 'id', aid)
        _set_child_text(el, 'name', name)
        _set_child_text(el, 'desc', desc)
        _set_child_text(el, 'race', race)
        _set_child_text(el, 'ui_map_pos_x', str(ux))
        _set_child_text(el, 'ui_map_pos_y', str(uy))
        ap_by_id[aid] = el
        ap_by_name[name] = el
        return name

    def ensure_restored_loc_airport(loc_id: str) -> str:
        if loc_id in ap_by_id:
            return ap_by_id[loc_id].findtext('name')
        if loc_id in WORLD_TELEPORT_AIRPORTS:
            name, desc, race, ux, uy = WORLD_TELEPORT_AIRPORTS[loc_id]
            return ensure_airport(loc_id, name, desc, race, ux, uy)
        info = tl_by_id[loc_id]
        mapid = info['mapid']
        zkey = MAP_ID_TO_ZONE_KEY[mapid]
        desc = str_by_id.get(info.get('name_id'))
        if not desc:
            raise ValueError(f'Missing client string for loc_id={loc_id} name_id={info.get("name_id")}')
        wx, wy = resolve_world_xy(loc_id)
        ux, uy = project_zone_map_pos(wx, wy)
        return ensure_airport(loc_id, f'AF_{zkey}_Airport_{loc_id}', desc, 'all', ux, uy)

    added_airports_before = len(ap_root)
    added_airlines_before = len(al_root)

    # 1. Ensure all 9 world-map hub airports exist first.
    for lid in WORLD_TELEPORT_AIRPORTS:
        ensure_restored_loc_airport(lid)

    # 2. Identify every server template to sync/add (all existing world hubs + new world hubs + internal restored).
    restored_mapids = set(MAP_ID_TO_ZONE_KEY)
    server_templates = {}
    target_tids = set(EXISTING_WORLD_HUB_IDS) | set(WORLD_HUB_AIRLINES) | {'1173', '1174'}
    for el in nt_root:
        tid = el.get('teleportId')
        locs = list(el.findall('.//telelocation'))
        server_templates[tid] = (el, locs)
        if tid in target_tids:
            continue
        if any(tl_by_id.get(l.get('loc_id'), {}).get('mapid') in restored_mapids for l in locs):
            target_tids.add(tid)

    # Reserve clean unused airport IDs for internal airline cur_airport_name markers ("You are here").
    next_cur_id = 9200
    while str(next_cur_id) in ap_by_id:
        next_cur_id += 1

    def resolve_airline_route_fpg(loc_el: ET.Element, tid: str) -> int:
        if (loc_el.get('type') or 'REGULAR').upper() != 'FLIGHT':
            return 0
        fid = loc_el.get('teleportid') or '0'
        if fid == '0':
            return 0
        gid = fid[:-3] if fid.endswith('001') and fid[:-3] in live_fp_gids else fid
        if gid not in live_fp_gids:
            raise ValueError(f'Missing fly_path group_id={gid} (fid={fid}) for tid={tid} loc={loc_el.get("loc_id")}')
        return int(gid)

    def sync_airline_routes(al_el: ET.Element, tid: str, locs: list[ET.Element]) -> int:
        lst = al_el.find('airline_list')
        if lst is None:
            lst = ET.SubElement(al_el, 'airline_list')
        existing_dsts = {d.findtext('airport_name') for d in lst.findall('data')}
        added = 0
        for loc_el in locs:
            lid = loc_el.get('loc_id')
            dst_name = ensure_restored_loc_airport(lid)
            if dst_name in existing_dsts:
                continue
            price = int(loc_el.get('price') or '0')
            price_pvp = int(loc_el.get('pricePvp') or str(price))
            fpg = resolve_airline_route_fpg(loc_el, tid)
            data = ET.SubElement(lst, 'data')
            _set_child_text(data, 'airport_name', dst_name)
            _set_child_text(data, 'fee', str(price))
            _set_child_text(data, 'pvpon_fee', str(price_pvp))
            _set_child_text(data, 'required_quest', '0')
            _set_child_text(data, 'flight_path_group_id', str(fpg))
            existing_dsts.add(dst_name)
            added += 1
        return added

    added_routes = 0
    synced_existing_ids = []
    added_airline_ids = []
    for tid in sorted(target_tids, key=int):
        tmpl_el, locs = server_templates[tid]
        nids = (tmpl_el.get('npc_ids') or '').split()
        if tid in EXISTING_WORLD_HUB_IDS:
            assert tid in al_by_id, f'Expected existing client_airline id={tid}'
            added_routes += sync_airline_routes(al_by_id[tid], tid, locs)
            synced_existing_ids.append(tid)
            continue

        assert tid not in al_by_id, f'Unexpected collision adding client_airline id={tid}'
        anames = [npc_airlines.get(n, '') for n in nids if npc_airlines.get(n)]
        if not anames:
            raise ValueError(f'No airlines_name in NPCs.pak for tid={tid} npcs={nids}')
        airline_name = anames[0]
        if any(a != airline_name for a in anames):
            raise ValueError(f'Inconsistent airlines_name for tid={tid}: {anames}')

        if tid in WORLD_HUB_AIRLINES:
            airline_world, cur_name = WORLD_HUB_AIRLINES[tid]
        else:
            # Determine internal zone from NPC spawn or first destination map.
            mapid = None
            wx = wy = None
            for n in nids:
                if n in npc_spawns:
                    mapid, wx, wy = npc_spawns[n]
                    break
            if mapid is None:
                mapid = tl_by_id[locs[0].get('loc_id')]['mapid']
            airline_world = MAP_ID_TO_ZONE_KEY[mapid]
            # Place "You are here" cur_airport_name marker at NPC spawn, or first destination fallback.
            if wx is not None and wy is not None:
                ux, uy = project_zone_map_pos(wx, wy)
            else:
                fx, fy = resolve_world_xy(locs[0].get('loc_id'))
                ux, uy = project_zone_map_pos(fx, fy)
            first_desc = str_by_id.get(tl_by_id[locs[0].get('loc_id')].get('name_id'), f'STR_ZONE_MAP_DRAGON_{airline_world.upper()}')
            cur_name = ensure_airport(str(next_cur_id), f'AF_CUR_{tid}_{airline_world}', first_desc, 'all', ux, uy)
            next_cur_id += 1

        # Pre-ensure every destination airport exists before appending airline.
        for loc_el in locs:
            ensure_restored_loc_airport(loc_el.get('loc_id'))

        new_al = ET.SubElement(al_root, 'client_airline')
        _set_child_text(new_al, 'id', tid)
        _set_child_text(new_al, 'name', airline_name)
        _set_child_text(new_al, 'need_confirm', '1')
        _set_child_text(new_al, 'airline_world', airline_world)
        _set_child_text(new_al, 'cur_airport_name', cur_name)
        ET.SubElement(new_al, 'airline_list')
        al_by_id[tid] = new_al
        added_routes += sync_airline_routes(new_al, tid, locs)
        added_airline_ids.append(tid)

    # Strict post-conditions: zero duplicate IDs/names, zero dangling airport refs
    # (case-insensitive for untouched stock 4.8 entries such as airline 1001 LF2A_Airport_ZONE),
    # and 100% parity on all 20 world-hub/reassigned tids.
    ap_ids_all = [el.findtext('id') for el in ap_root]
    ap_names_all = [el.findtext('name') for el in ap_root]
    assert len(ap_ids_all) == len(set(ap_ids_all)), 'Duplicate client_airport id'
    assert len(ap_names_all) == len(set(ap_names_all)), 'Duplicate client_airport name'
    al_ids_all = [el.findtext('id') for el in al_root]
    assert len(al_ids_all) == len(set(al_ids_all)), 'Duplicate client_airline id'
    ap_name_lower = {nm.lower(): nm for nm in ap_names_all}
    ap_name_to_id = {el.findtext('name').lower(): el.findtext('id') for el in ap_root}
    ap_by_name_lower = {el.findtext('name').lower(): el for el in ap_root}
    for el in al_root:
        cur = el.findtext('cur_airport_name')
        if cur:
            assert cur.lower() in ap_name_lower, f'Dangling cur_airport_name={cur} in airline id={el.findtext("id")}'
        for d in el.findall('airline_list/data'):
            dst = d.findtext('airport_name')
            assert dst.lower() in ap_name_lower, f'Dangling airport_name={dst} in airline id={el.findtext("id")}'
    for tid in sorted(set(EXISTING_WORLD_HUB_IDS) | set(WORLD_HUB_AIRLINES) | {'1173', '1174'}, key=int):
        _, locs = server_templates[tid]
        srv_lids = {l.get('loc_id') for l in locs}
        cli_lids = {ap_name_to_id[d.findtext('airport_name').lower()] for d in al_by_id[tid].findall('airline_list/data')}
        assert srv_lids.issubset(cli_lids), f'Parity mismatch on tid={tid}: missing {sorted(srv_lids - cli_lids)}'

    # Verify zero overlap on Light_dragon & Dark_dragon pins (minimum pairwise center distance >= 22 px).
    for world in ('Light_dragon', 'Dark_dragon'):
        seen = {}
        for el in al_root:
            if el.findtext('airline_world') != world:
                continue
            for nm in [el.findtext('cur_airport_name')] + [d.findtext('airport_name') for d in el.findall('airline_list/data')]:
                if not nm:
                    continue
                a = ap_by_name_lower[nm.lower()]
                lid = a.findtext('id')
                seen[lid] = (int(a.findtext('ui_map_pos_x')), int(a.findtext('ui_map_pos_y')), nm)
        new_ids = set(WORLD_TELEPORT_AIRPORTS) & set(seen)
        for nid in sorted(new_ids):
            nx, ny, nnm = seen[nid]
            for oid, (ox, oy, onm) in seen.items():
                if oid == nid:
                    continue
                if oid in new_ids and nx == ox and ny == oy:
                    continue  # faction-mirrored pairs (e.g. 201/202) never appear on same airline
                dist = math.hypot(nx - ox, ny - oy)
                assert dist >= 22.0, f'{world} pin overlap: {nid}({nnm})@{nx},{ny} vs {oid}({onm})@{ox},{oy} dist={dist:.1f}px'

    new_ap_bytes = encode_binary_xml(ap_root)
    new_al_bytes = encode_binary_xml(al_root)
    stats = {
        'airports_before': added_airports_before,
        'airports_after': len(ap_root),
        'airports_added': len(ap_root) - added_airports_before,
        'airlines_before': added_airlines_before,
        'airlines_after': len(al_root),
        'airlines_added': len(al_root) - added_airlines_before,
        'routes_added': added_routes,
        'existing_hubs_synced': synced_existing_ids,
        'added_airline_ids': added_airline_ids,
    }
    return new_ap_bytes, new_al_bytes, stats


def render_teleport_previews(client: Path, ap_bytes: bytes, al_bytes: bytes, preview_dir: Path) -> list[str]:
    """Render visual pin-overlay PNGs for Light_dragon, Dark_dragon, and internal zone teleport maps."""
    preview_dir.mkdir(parents=True, exist_ok=True)
    ap_root = binary_xml(ap_bytes)
    al_root = binary_xml(al_bytes)
    ap_by_name = {el.findtext('name').lower(): el for el in ap_root}
    font_path = Path('C:/Windows/Fonts/arial.ttf')
    font = ImageFont.truetype(str(font_path), 11) if font_path.is_file() else ImageFont.load_default()
    saved = []

    with read_pak(client / 'Textures/ui/ui.pak') as z:
        world_tex = {
            'Light_dragon': ('teleport_world_light_dragon.dds', '1', 'teleport_world_light_dragon_v3.png'),
            'Dark_dragon': ('teleport_world_dark_dragon.dds', '50', 'teleport_world_dark_dragon_v3.png'),
        }
        for world, (dds_name, hub_tid, out_name) in world_tex.items():
            raw = z.read(dds_name)
            im = Image.open(io.BytesIO(raw)).convert('RGBA').crop((0, 0, 400, 480))
            d = ImageDraw.Draw(im)
            hub = next(el for el in al_root if el.findtext('id') == hub_tid)
            cur = ap_by_name[hub.findtext('cur_airport_name').lower()]
            cx, cy = int(cur.findtext('ui_map_pos_x')), int(cur.findtext('ui_map_pos_y'))
            # Draw dashed yellow lines from capital teleporter to every destination pin
            dsts = [ap_by_name[x.findtext('airport_name').lower()] for x in hub.findall('airline_list/data')]
            for a in dsts:
                px, py = int(a.findtext('ui_map_pos_x')), int(a.findtext('ui_map_pos_y'))
                dist = math.hypot(px - cx, py - cy)
                steps = max(2, int(dist // 8))
                for s in range(0, steps, 2):
                    t0, t1 = s / steps, min(1.0, (s + 1) / steps)
                    d.line((cx + (px - cx) * t0, cy + (py - cy) * t0,
                            cx + (px - cx) * t1, cy + (py - cy) * t1),
                           fill=(255, 224, 92, 200), width=1)
            # Also draw secondary world pins (Port/Ship/Levinshor/Kaldor) for overlap verification
            sec_lids = set()
            for el in al_root:
                if el.findtext('airline_world') == world:
                    for x in el.findall('airline_list/data'):
                        sec_lids.add(ap_by_name[x.findtext('airport_name').lower()].findtext('id'))
            hub_lids = {a.findtext('id') for a in dsts}
            for a in ap_root:
                lid = a.findtext('id')
                if lid not in sec_lids or lid in hub_lids:
                    continue
                px, py = int(a.findtext('ui_map_pos_x')), int(a.findtext('ui_map_pos_y'))
                d.ellipse((px - 4, py - 4, px + 4, py + 4), fill=(96, 196, 255, 220), outline=(0, 0, 0, 255))
                d.text((px + 6, py - 6), f'{lid}', fill=(160, 225, 255, 255), font=font)
            # Draw hub pins: restored in gold, stock 4.8 in cyan-white
            for a in dsts:
                lid = a.findtext('id')
                px, py = int(a.findtext('ui_map_pos_x')), int(a.findtext('ui_map_pos_y'))
                is_new = lid in WORLD_TELEPORT_AIRPORTS
                fill = (255, 204, 48, 255) if is_new else (112, 224, 255, 255)
                label = f"{lid}:{a.findtext('desc').split('_')[-1] if not is_new else WORLD_TELEPORT_AIRPORTS[lid][0].split('_')[0]}"
                if lid == '315': label = '315:Sarpan'
                elif lid == '137': label = '137:Griffoen'
                elif lid == '138': label = '138:Habrok'
                elif lid in ('201', '202'): label = f'{lid}:Tiamaranta'
                elif lid in ('299', '300'): label = f'{lid}:Katalam'
                elif lid in ('301', '302'): label = f'{lid}:Danaria'
                elif lid in ('313', '314'): label = f'{lid}:Ingg/Gelk'
                elif lid in ('400', '415'): label = f'{lid}:Cyg/Ensh'
                d.ellipse((px - 5, py - 5, px + 5, py + 5), fill=fill, outline=(0, 0, 0, 255))
                tx = px - 72 if px > 300 else px + 7
                d.text((tx + 1, py - 5), label, fill=(0, 0, 0, 255), font=font)
                d.text((tx, py - 6), label, fill=(255, 240, 140, 255) if is_new else (210, 245, 255, 255), font=font)
            d.ellipse((cx - 5, cy - 5, cx + 5, cy + 5), fill=(80, 255, 120, 255), outline=(0, 0, 0, 255))
            out_path = preview_dir / out_name
            im.save(out_path)
            saved.append(str(out_path))

    # Internal zone map overlays (saved under preview_dir/internal/)
    internal_dir = preview_dir / 'internal'
    internal_dir.mkdir(parents=True, exist_ok=True)
    with read_pak(client / 'L10N/enu/textures/textures.pak') as z:
        for zkey in ('LDF4a', 'LDF4b', 'LDF5a', 'LDF5b'):
            raw = z.read(f'ui/zonemap/teleport_{zkey.lower()}.dds')
            im = Image.open(io.BytesIO(raw)).convert('RGBA').crop((0, 0, 400, 480))
            d = ImageDraw.Draw(im)
            for a in ap_root:
                nm = a.findtext('name') or ''
                if nm.startswith(f'AF_{zkey}_Airport_'):
                    px, py = int(a.findtext('ui_map_pos_x')), int(a.findtext('ui_map_pos_y'))
                    d.ellipse((px - 4, py - 4, px + 4, py + 4), fill=(255, 204, 48, 255), outline=(0, 0, 0, 255))
                    d.text((px + 5, py - 5), a.findtext('id'), fill=(255, 245, 180, 255), font=font)
            im.save(internal_dir / f'teleport_{zkey.lower()}_v3.png')
    return saved


WORLD_ID_EXTRA_INSTANCES = [
    ('300260000', 'IDElemental_1', '0'),
    ('300270000', 'IDElemental_2', '0'),
    ('300310000', 'IDRaksha', '0'),
    ('300380000', 'IDLDF4A_Raid', '0'),
    ('301010000', 'IDShulack_Rose_Solo_01', '0'),
    ('301020000', 'IDShulack_Rose_Solo_02', '0'),
    ('301030000', 'IDShulack_Rose_01', '0'),
    ('301040000', 'IDShulack_Rose_02', '0'),
    ('301050000', 'IDShulack_Rose_03', '0'),
]

# Missing 4.7.5 instances absent from BOTH Data/world/World.pak and Data/USA/world/world.pak
# (verified 1-for-1 against staging/aion-475-ref/game-server/data/static_data/instance_cooltimes/instance_cooltimes.xml
#  and L10N/enu/data/data.pak::strings/client_strings_level.xml).
MISSING_COOLTIME_INSTANCES = [
    # (id, name, desc, max_member, min_lv, tbl_id, f2p_tbl_id, sync_id, reset_type, reset_val, maxcount)
    ('47',  'IDElemental_1',          'STR_ZONE_NAME_IDElemental_1',          '12', '57', '47', '1047', '47', 'Daily', '900', '1'),
    ('48',  'IDElemental_2',          'STR_ZONE_NAME_IDElemental_2',          '12', '57', '48', '1048', '48', 'Daily', '900', '1'),
    ('56',  'IDRaksha',               'STR_ZONE_NAME_IDRaksha',               '6',  '56', '56', '1056', '56', 'Daily', '900', '5'),
    ('64',  'IDLDF4A_Raid',           'STR_ZONE_NAME_IDLDF4A_Raid',           '12', '57', '62', '1062', '62', 'Daily', '900', '1'),
    ('98',  'IDShulack_Rose_Solo_01', 'STR_ZONE_NAME_IDShulack_Rose_Solo_01', '1',  '60', '89', '1089', '89', 'Daily', '900', '1'),
    ('101', 'IDShulack_Rose_Solo_02', 'STR_ZONE_NAME_IDShulack_Rose_Solo_02', '1',  '60', '95', '1095', '95', 'Daily', '900', '1'),
    ('105', 'IDShulack_Rose_01',      'STR_ZONE_NAME_IDShulack_Rose_01',      '3',  '60', '89', '1089', '89', 'Daily', '900', '1'),
    ('106', 'IDShulack_Rose_02',      'STR_ZONE_NAME_IDShulack_Rose_02',      '3',  '60', '95', '1095', '95', 'Daily', '900', '1'),
    ('107', 'IDShulack_Rose_03',      'STR_ZONE_NAME_IDShulack_Rose_03',      '3',  '60', '98', '1098', '98', 'Daily', '900', '1'),
]

COOLTIME_MENTOR_OVERRIDES = {
    '64': 'FALSE',
}

COOLTIME2_ENTRIES = [
    # (tbl_id, name, type, value, maxcount)
    ('47',   'IDElemental_1',              'Daily', '900', '1'),
    ('1047', 'F2P_IDElemental_1',          'Daily', '900', '1'),
    ('48',   'IDElemental_2',              'Daily', '900', '1'),
    ('1048', 'F2P_IDElemental_2',          'Daily', '900', '1'),
    ('56',   'IDRaksha',                   'Daily', '900', '5'),
    ('1056', 'F2P_IDRaksha',               'Daily', '900', '5'),
    ('62',   'IDLDF4A_Raid',               'Daily', '900', '1'),
    ('1062', 'F2P_IDLDF4A_Raid',           'Daily', '900', '1'),
    ('89',   'IDShulack_Rose_Solo_01',     'Daily', '900', '1'),
    ('1089', 'F2P_IDShulack_Rose_Solo_01', 'Daily', '900', '1'),
    ('95',   'IDShulack_Rose_Solo_02',     'Daily', '900', '1'),
    ('1095', 'F2P_IDShulack_Rose_Solo_02', 'Daily', '900', '1'),
    ('98',   'IDShulack_Rose_03',          'Daily', '900', '1'),
    ('1098', 'F2P_IDShulack_Rose_03',      'Daily', '900', '1'),
]

MISSING_ZONEMAP_INSTANCES = [
    # (id, name, world_width, world_height) — matches IDTiamat_2 / IDShulack_Rose_01 (no map_category).
    ('300380000', 'IDLDF4A_Raid', '1024', '1024'),
]

MISSING_MATCHMAKERS = [
    # The existing Sarpan entrance NPCs already reference these native masks.
    ('319', 'IDElemental_1_Instance_Match', 'IDElemental_1_INSTANCE_FORCEMATCH',
     'STR_ZONE_NAME_IDElemental_1', 'STR_INSTANCE_DUNGEON_PARTY_MATCH_DESC',
     'IDElemental_1', '1', '57', '65', '0', '1', '12', '1'),
    ('320', 'IDElemental_2_Instance_Match', 'IDElemental_2_INSTANCE_FORCEMATCH',
     'STR_ZONE_NAME_IDElemental_2', 'STR_INSTANCE_DUNGEON_PARTY_MATCH_DESC',
     'IDElemental_2', '1', '57', '65', '0', '1', '12', '1'),
    # Sarpan's 730451 looks up mask 312 for the World Map tooltip and group finder.
    ('312', 'IDRaksha_Instance_Match', 'IDRaksha_INSTANCE_PARTYMATCH',
     'STR_ZONE_NAME_IDRaksha', 'STR_INSTANCE_DUNGEON_PARTY_MATCH_DESC',
     'IDRaksha', '1', '56', '65', '0', '1', '6', '1'),
    # Modeled verbatim after authentic 322 (IDTiamat_2_Instance_Match) for 12-player Alliance LFG.
    # Referenced by client_npcs_npc.xml::730489 (<custom_match_maker>321</custom_match_maker>) and server auto_group.xml id=321.
    (
        '321',
        'IDLDF4A_Raid_Instance_Match',
        'IDLDF4A_Raid_INSTANCE_FORCEMATCH',
        'STR_ZONE_NAME_IDLDF4A_Raid',
        'STR_INSTANCE_DUNGEON_PARTY_MATCH_DESC',
        'IDLDF4A_Raid',
        '1',
        '57',
        '65',
        '0',
        '1',
        '12',
        '1',
    ),
]

RAKSANG_QUEST_MIN_LEVELS = {
    # The two unused Fate rows (18706/28706) were disabled even before the map was retired.
    **{str(base + offset): '56' for base in (18700, 28700) for offset in range(37) if offset != 6},
    '41121': '55', '41560': '60', '41561': '60',
}

MUADA_QUEST_MIN_LEVELS = {
    '41119': '57',  # [Alliance] The Empress Must Die (Betios 205766)
    '41125': '55',  # [Alliance] Murder Muada (Betios 205766)
}

ELEMENTAL_QUEST_MIN_LEVELS = {
    **{str(q): '58' for q in (
        30400, 30401, 30402, 30403, 30404, 30405, 30406, 30407, 30408, 30409,
        30410, 30411, 30412, 30413, 30415, 30419, 30420, 30421,
        30450, 30451, 30452, 30453, 30454, 30455, 30456, 30457, 30458, 30459,
        30460, 30461, 30462, 30463, 30466, 30470, 30471, 30472,
    )},
    '41123': '55', '41124': '55',
}

WORLD_POI_SPECS = [
    ('600020000', 'ldf4a',       'STR_LDF4a_SZ_',       '600020000_Sarpan.xml',           3072, True,  18),
    ('600030000', 'ldf4b',       'STR_LDF4b_SZ_',       '600030000_Tiamaranta.xml',       3072, True,  20),
    ('600040000', 'tiamat_down', 'STR_Tiamat_Down_SZ_', "600040000_Tiamaranta's_Eye.xml", 1536, True,  10),
    ('600050000', 'ldf5a',       'STR_LDF5a_SZ_',       '600050000_Katalam.xml',          3072, True,  18),
    ('600060000', 'ldf5b',       'STR_LDF5b_SZ_',       '600060000_Danaria.xml',          3072, True,  18),
    ('600070000', 'ldf5_under',  '',                    '600070000_Idian_Depths.xml',     1536, False,  0),
]

MAIN_REGION_KEY_RE = re.compile(r'^STR_[A-Za-z0-9]+_SZ_(?:[A-Z]\d?|OP|\d{4}(?:_A)?)$', re.I)
MINOR_SUBZONE_KEY_RE = re.compile(r'(?:_OP_\d+|_v\d+|_bossroom|_room|_hall|_warehouse|_armory|_bazaar|_residential|_capitol|_boarding|_gate\d*|_camp\d*|_outpost\d*)$', re.I)
MINOR_SUBZONE_NAME_RE = re.compile(r'(?:boarding|residential|warehouse|armory|bazaar|capitol|square|outskirts|dungeon_caverns|mephitic|bossroom|rampart|encampment|abyss_castle_area_|dredgion_incursion|incursion_zone)', re.I)


def _polygon_area(pts: list[tuple[float, float]]) -> float:
    area = 0.0
    n = len(pts)
    for i in range(n):
        x0, y0 = pts[i]
        x1, y1 = pts[(i + 1) % n]
        area += x0 * y1 - x1 * y0
    return abs(area) * 0.5


def select_main_subzone_names(candidates: list[dict], wsize: int, max_main: int) -> set[str]:
    """Pick clean, non-overlapping major region labels for ui_map='main' (matching stock 4.8 density).

    Every non-selected subzone stays intact with ui_map='zoom' so polygon zone detection
    and zoomed-in map labels continue to work without stacking indoor names on World Map / N overlay.
    """
    map_px = 512.0
    edge_pad_x = 46.0
    edge_pad_y = 18.0
    pad_x = 12.0
    pad_y = 6.0

    def sort_key(c: dict):
        sk = c['str_key']
        zn = c['zname']
        label = c['label']
        # Rank tier: 0 = canonical region/city/fortress, 1 = other open-world area, 2 = minor/indoor/rampart.
        if MAIN_REGION_KEY_RE.match(sk) and not MINOR_SUBZONE_NAME_RE.search(zn) and label.lower() != 'kamar outskirts':
            tier = 0
        elif MINOR_SUBZONE_KEY_RE.search(sk) or MINOR_SUBZONE_NAME_RE.search(zn) or c['area'] < (wsize * wsize * 0.008):
            tier = 2
        else:
            tier = 1
        # Keep Kamar (STR_LDF4a_SZ_OP) and major fortresses right at the top of tier 0.
        hub_bonus = 1 if re.search(r'_SZ_(?:OP|\d{4}(?:_A)?)$', sk, re.I) else 0
        return (tier, -hub_bonus, -c['area'], -c['prio'], zn)

    ranked = sorted(candidates, key=sort_key)
    selected: set[str] = set()
    used_strings: set[str] = set()
    used_labels: set[str] = set()
    boxes: list[tuple[float, float, float, float]] = []

    for c in ranked:
        if len(selected) >= max_main:
            break
        label = c['label'].strip()
        sk = c['str_key']
        if not label or sk in used_strings or label.lower() in used_labels:
            continue
        # Never promote tiny indoor/boarding/rampart rooms to main view.
        if MINOR_SUBZONE_KEY_RE.search(sk) or MINOR_SUBZONE_NAME_RE.search(c['zname']):
            continue
        # World X -> vertical screen Y (North->South), World Y -> horizontal screen X (West->East).
        sx = (c['cy'] / wsize) * map_px
        sy = (c['cx'] / wsize) * map_px
        half_w = max(24.0, len(label) * 3.25)
        half_h = 8.5
        if sx - half_w < 8.0 or sx + half_w > map_px - 8.0 or sy - half_h < 10.0 or sy + half_h > map_px - 10.0:
            # Prefer interior centroids that will not clip on World Map / overlay edges.
            if sx < edge_pad_x or sx > map_px - edge_pad_x or sy < edge_pad_y or sy > map_px - edge_pad_y:
                continue
        x0, y0, x1, y1 = sx - half_w - pad_x, sy - half_h - pad_y, sx + half_w + pad_x, sy + half_h + pad_y
        if any(x0 < bx1 and x1 > bx0 and y0 < by1 and y1 > by0 for bx0, by0, bx1, by1 in boxes):
            continue
        selected.add(c['zname'])
        used_strings.add(sk)
        used_labels.add(label.lower())
        boxes.append((x0, y0, x1, y1))
    return selected

FORTRESS_ZONE_STRINGS = {
    '5011': 'STR_LDF5a_SZ_5011',
    '6011': 'STR_LDF5b_SZ_6011_A',
    '6021': 'STR_LDF5b_SZ_6021_A',
    '4011': 'STR_LDF4b_SZ_4011_A',
    '4021': 'STR_LDF4b_SZ_4021_A',
    '4031': 'STR_LDF4b_SZ_4031_A',
    '4041': 'STR_LDF4b_SZ_4041_A',
}


def _norm_zone_name(s: str) -> str:
    s = s.lower().replace('\\n', ' ').replace("'", '').replace('\u2019', '')
    s = re.sub(r'[^a-z0-9 ]+', ' ', s)
    return re.sub(r'\s+', ' ', s).strip()


def update_world_id_with_list(raw: bytes, entries: list[tuple[str, str, str]]) -> bytes:
    root = binary_xml(raw)
    existing = {el.get('id') for el in root.findall('data')}
    added = 0
    for wid, cname, pvp in entries:
        if wid in existing:
            continue
        is_inst = wid.startswith('30')
        attrs = {
            'cool_time': '15' if wid == '600070000' else ('0' if is_inst else '180'),
            'except_intersvr': '3',
            'except_specialize': '1',
            'id': wid,
            'max_user': '200',
            'no_return_battlefield': '0' if is_inst else '1',
            'pve_attack_ratio_magical_dark': '0',
            'pve_attack_ratio_magical_light': '0',
            'pve_attack_ratio_physical_dark': '0',
            'pve_attack_ratio_physical_light': '0',
            'pve_defend_ratio_magical_dark': '0',
            'pve_defend_ratio_magical_light': '0',
            'pve_defend_ratio_physical_dark': '0',
            'pve_defend_ratio_physical_light': '0',
            'show_pvp_option_area': pvp,
            'show_pvp_state': pvp,
        }
        el = ET.Element('data', attrs)
        el.text = cname
        root.append(el)
        added += 1
    if added == 0:
        return raw
    return encode_binary_xml(root)


def update_instance_cooltimes(ct1_raw: bytes, ct2_raw: bytes, valid_str_keys: set[str]) -> tuple[bytes, bytes, dict]:
    ct1 = binary_xml(ct1_raw)
    ct2 = binary_xml(ct2_raw)
    have1 = {el.findtext('id') for el in ct1}
    have1_names = {(el.findtext('name') or '').lower() for el in ct1}
    have2 = {el.findtext('id') for el in ct2}
    added1 = 0
    for cid, cname, desc, max_m, min_lv, tbl_id, f2p_id, sync_id, _rt, _rv, _mc in MISSING_COOLTIME_INSTANCES:
        assert desc in valid_str_keys, f'Missing client string {desc}'
        if cid in have1 or cname.lower() in have1_names:
            continue
        el = ET.SubElement(ct1, 'client_instance_cooltime')
        for tag, val in [
            ('id', cid),
            ('name', cname),
            ('desc', desc),
            ('indun_type', 'normal'),
            ('race', 'both'),
            ('max_member_light', max_m),
            ('max_member_dark', max_m),
            ('enter_min_level_light', min_lv),
            ('enter_min_level_dark', min_lv),
            ('can_enter_mentor', COOLTIME_MENTOR_OVERRIDES.get(cid, 'TRUE')),
            ('coolt_tbl_id', tbl_id),
            ('f2p_coolt_tbl_id', f2p_id),
            ('coolt_sync_id', sync_id),
        ]:
            ET.SubElement(el, tag).text = val
        have1.add(cid)
        have1_names.add(cname.lower())
        added1 += 1

    added2 = 0
    for tid, tname, ttype, tval, tmax in COOLTIME2_ENTRIES:
        if tid in have2:
            continue
        el = ET.SubElement(ct2, 'client_instance_cooltime2')
        for tag, val in [
            ('id', tid),
            ('name', tname),
            ('type', ttype),
            ('value', tval),
            ('maxcount', tmax),
        ]:
            ET.SubElement(el, tag).text = val
        have2.add(tid)
        added2 += 1

    # Sanity-assert unique IDs.
    ids1 = [el.findtext('id') for el in ct1]
    ids2 = [el.findtext('id') for el in ct2]
    assert len(ids1) == len(set(ids1)), 'Duplicate client_instance_cooltime id'
    assert len(ids2) == len(set(ids2)), 'Duplicate client_instance_cooltime2 id'
    return (
        encode_binary_xml(ct1) if added1 else ct1_raw,
        encode_binary_xml(ct2) if added2 else ct2_raw,
        {'cooltime1_added': added1, 'cooltime2_added': added2, 'cooltime1_total': len(ct1), 'cooltime2_total': len(ct2)},
    )


def _polygon_centroid(pts: list[tuple[float, float]]) -> tuple[float, float]:
    area = 0.0
    cx = 0.0
    cy = 0.0
    n = len(pts)
    for i in range(n):
        x0, y0 = pts[i]
        x1, y1 = pts[(i + 1) % n]
        cross = x0 * y1 - x1 * y0
        area += cross
        cx += (x0 + x1) * cross
        cy += (y0 + y1) * cross
    if abs(area) < 1e-3:
        return sum(x for x, _ in pts) / n, sum(y for _, y in pts) / n
    area *= 0.5
    return cx / (6.0 * area), cy / (6.0 * area)


def populate_client_world_pois(
    world_raw: bytes,
    mapid: str,
    zone_key: str,
    str_prefix: str,
    spawn_filename: str,
    wsize: int,
    max_main_labels: int,
    replace_subzones: bool,
    repo: Path,
    visible_npcs: dict[str, dict],
    sz_tables: dict[str, dict[str, str]],
    all_ldf_by_norm: dict[str, str],
    valid_str_keys: set[str],
    str_by_key: dict[str, str],
) -> tuple[bytes, dict]:
    """Populate authentic <subzones> and <npc_infos> into Data/world/World.pak::client_world_<map>.xml.

    Marks only ~10-20 non-overlapping major regions as ui_map='main' (matching stock 4.8 Inggison/
    Gelkmaros/Cygnea/Enshar) and all secondary/indoor subzones as ui_map='zoom'.
    """
    root = binary_xml(world_raw)
    sz_parent = root.find('subzones')
    if sz_parent is None:
        sz_parent = ET.SubElement(root, 'subzones')
    ni_parent = root.find('npc_infos')
    if ni_parent is None:
        ni_parent = ET.SubElement(root, 'npc_infos')

    # 1. Subzones (from game-server/data/static_data/zones/zones_<mapid>.xml matched to authentic client STR_* keys).
    added_subzones = 0
    main_subzones = 0
    zoom_subzones = 0
    if replace_subzones:
        zones_path = repo / f'game-server/data/static_data/zones/zones_{mapid}.xml'
        zroot = ET.parse(zones_path).getroot()
        pref_map = sz_tables.get(str_prefix, {})
        sz_parent.clear()
        skip_tokens = ('DUEL_', 'ITEMUSEAREA', 'FLYINGZONE', 'LIMITAREA', 'SENSORYAREA', 'NOGLIDEAREA', 'PVP_')
        candidates = []
        for z_el in zroot:
            zname = z_el.get('name') or ''
            zupper = zname.upper()
            if any(tok in zupper for tok in skip_tokens):
                continue
            pts_el = z_el.find('points')
            if pts_el is None:
                continue
            raw_pts = [(float(p.get('x')), float(p.get('y'))) for p in pts_el.findall('point')]
            if len(raw_pts) < 3:
                continue
            str_key = None
            if z_el.get('zone_type') == 'FORT':
                sid = z_el.get('siege_id') or ''
                cand = FORTRESS_ZONE_STRINGS.get(sid)
                if cand and cand in valid_str_keys:
                    str_key = cand
            else:
                base = zname.replace(f'_{mapid}', '')
                c1 = _norm_zone_name(base)
                c2 = _norm_zone_name(re.sub(r'_\d+$', '', base))
                c3 = _norm_zone_name(re.sub(r'_(area|zone|room|hall|chamber|sub|main|part)\d*$', '', base, flags=re.I))
                str_key = pref_map.get(c1) or pref_map.get(c2) or pref_map.get(c3)
                if not str_key:
                    str_key = all_ldf_by_norm.get(c1) or all_ldf_by_norm.get(c2)
            if not str_key:
                continue
            bottom = float(pts_el.get('bottom') or '0')
            top = float(pts_el.get('top') or '1000')
            prio = int(z_el.get('priority') or '10')
            cx, cy = _polygon_centroid(raw_pts)
            candidates.append({
                'zname': zname,
                'str_key': str_key,
                'label': str_by_key.get(str_key, ''),
                'raw_pts': raw_pts,
                'bottom': bottom,
                'top': top,
                'prio': prio,
                'area': _polygon_area(raw_pts),
                'cx': cx,
                'cy': cy,
                'cz': 0.5 * (bottom + top),
            })

        main_names = select_main_subzone_names(candidates, wsize, max_main_labels)
        for c in candidates:
            is_main = c['zname'] in main_names
            ui_map = 'main' if is_main else 'zoom'
            if is_main:
                main_subzones += 1
            else:
                zoom_subzones += 1
            sz = ET.SubElement(sz_parent, 'subzone')
            ET.SubElement(sz, 'name').text = c['zname']
            ET.SubElement(sz, 'priority').text = str(c['prio'])
            ET.SubElement(sz, 'string').text = c['str_key']
            ET.SubElement(sz, 'breath_area').text = 'FALSE'
            ET.SubElement(sz, 'power_area').text = 'FALSE'
            ET.SubElement(sz, 'ui_map').text = ui_map
            ET.SubElement(sz, 'fatigue_korea').text = 'FALSE'
            pi = ET.SubElement(sz, 'points_info')
            ET.SubElement(pi, 'type').text = 'polygon'
            pts_node = ET.SubElement(pi, 'points')
            for px, py in c['raw_pts']:
                d = ET.SubElement(pts_node, 'data')
                ET.SubElement(d, 'x').text = f'{px:.6f}'
                ET.SubElement(d, 'y').text = f'{py:.6f}'
            ET.SubElement(pi, 'bottom').text = f'{c["bottom"]:.6f}'
            ET.SubElement(pi, 'top').text = f'{c["top"]:.6f}'
            mps = ET.SubElement(sz, 'map_points')
            mp = ET.SubElement(mps, 'map_point')
            ET.SubElement(mp, 'x').text = f'{c["cx"]:.6f}'
            ET.SubElement(mp, 'y').text = f'{c["cy"]:.6f}'
            ET.SubElement(mp, 'z').text = f'{c["cz"]:.6f}'
            added_subzones += 1
    else:
        for sz in sz_parent.findall('subzone'):
            um = sz.findtext('ui_map') or ''
            if um == 'main' and sz.find('map_points/map_point') is not None:
                main_subzones += 1
            elif um == 'zoom':
                zoom_subzones += 1

    # 2. NPC POIs (preserve existing entries when replace_subzones=False, e.g. ldf5_under_l).
    seen_npc_pts: set[tuple[str, int, int]] = set()
    existing_ni = len(ni_parent)
    for n in ni_parent.findall('npc_info'):
        nid = n.findtext('nameid') or ''
        pos = n.find('pos')
        if nid and pos is not None:
            seen_npc_pts.add((nid, round(float(pos.findtext('x') or '0')), round(float(pos.findtext('y') or '0'))))

    added_npcs = 0
    for subdir in ('Npcs', 'Bases'):
        sp_path = repo / 'game-server/data/static_data/spawns' / subdir / spawn_filename
        if not sp_path.is_file():
            continue
        sp_root = ET.parse(sp_path).getroot()
        for sp in sp_root.findall('.//spawn'):
            nid = sp.get('npc_id') or ''
            if nid not in visible_npcs:
                continue
            for spot in sp.findall('spot'):
                sx, sy, sz_v = float(spot.get('x') or '0'), float(spot.get('y') or '0'), float(spot.get('z') or '0')
                if sx == 0.0 and sy == 0.0:
                    continue
                dedup_key = (nid, round(sx), round(sy))
                if dedup_key in seen_npc_pts:
                    continue
                seen_npc_pts.add(dedup_key)
                movetype = 'true' if spot.get('walker_id') else 'false'
                ni = ET.SubElement(ni_parent, 'npc_info')
                ET.SubElement(ni, 'movetype').text = movetype
                ET.SubElement(ni, 'nameid').text = nid
                pos = ET.SubElement(ni, 'pos')
                ET.SubElement(pos, 'x').text = f'{sx:.6f}'
                ET.SubElement(pos, 'y').text = f'{sy:.6f}'
                ET.SubElement(pos, 'z').text = f'{sz_v:.6f}'
                added_npcs += 1

    return encode_binary_xml(root), {
        'zone': zone_key,
        'mapid': mapid,
        'subzones_total': len(sz_parent),
        'subzones_added': added_subzones,
        'subzones_main': main_subzones,
        'subzones_zoom': zoom_subzones,
        'npc_infos_before': existing_ni,
        'npc_infos_added': added_npcs,
        'npc_infos_total': len(ni_parent),
    }


def render_world_poi_previews(client: Path, world_pak_path: Path, visible_npcs: dict[str, dict],
                              str_by_key: dict[str, str], preview_dir: Path) -> list[str]:
    """Render World Map subzone label previews (ui_map='main' only) for Sarpan and all 6 restored maps."""
    preview_dir.mkdir(parents=True, exist_ok=True)
    font_path = Path('C:/Windows/Fonts/arial.ttf')
    font_sm = ImageFont.truetype(str(font_path), 11) if font_path.is_file() else ImageFont.load_default()
    font_xs = ImageFont.truetype(str(font_path), 9) if font_path.is_file() else ImageFont.load_default()
    font_md = ImageFont.truetype(str(font_path), 13) if font_path.is_file() else ImageFont.load_default()

    rendered = {}
    with read_pak(world_pak_path) as wz:
        for _mid, zkey, _sp, _sfn, wsize, _rsz, _mm in WORLD_POI_SPECS:
            tex_path = client / 'L10N/enu/textures/textures.pak'
            base_im = Image.new('RGBA', (512, 512), (28, 30, 34, 255))
            if zkey in ('ldf4a', 'ldf4b', 'ldf5a', 'ldf5b'):
                with read_pak(tex_path) as tz:
                    tname = f'ui/zonemap/teleport_{zkey}.dds'
                    if tname in tz.namelist():
                        base_im = Image.open(io.BytesIO(tz.read(tname))).convert('RGBA')
            root = binary_xml(wz.read(f'client_world_{zkey}.xml'))
            overlay = Image.new('RGBA', base_im.size, (0, 0, 0, 0))
            od = ImageDraw.Draw(overlay)
            if zkey in ('ldf4a', 'ldf4b', 'ldf5a', 'ldf5b'):
                def to_px(wx, wy, s=wsize):
                    return 10.0 + 360.0 * (wy / s), 88.0 + 344.0 * (wx / s)
            else:
                def to_px(wx, wy, s=wsize):
                    return 24.0 + 464.0 * (wy / s), 24.0 + 464.0 * (wx / s)
            main_sz = [sz for sz in root.findall('subzones/subzone')
                       if sz.findtext('ui_map') == 'main' and sz.find('map_points/map_point') is not None]
            zoom_sz = [sz for sz in root.findall('subzones/subzone') if sz.findtext('ui_map') == 'zoom']
            for sz in main_sz:
                pts = [to_px(float(d.findtext('x')), float(d.findtext('y'))) for d in sz.findall('points_info/points/data')]
                if len(pts) >= 3:
                    od.polygon(pts, fill=(100, 180, 255, 22), outline=(140, 200, 255, 110))
            base_im.alpha_composite(overlay)
            bd = ImageDraw.Draw(base_im)
            fnt = font_sm if zkey == 'ldf4a' else font_xs
            for sz in main_sz:
                mp = sz.find('map_points/map_point')
                sk = sz.findtext('string') or ''
                txt = str_by_key.get(sk, '')
                if mp is None or not txt:
                    continue
                px, py = to_px(float(mp.findtext('x')), float(mp.findtext('y')))
                bb = bd.textbbox((0, 0), txt, font=fnt)
                tw, th = bb[2] - bb[0], bb[3] - bb[1]
                tx = max(4.0, min(base_im.width - tw - 4.0, px - tw / 2.0))
                ty = max(14.0, min(base_im.height - th - 26.0, py - th / 2.0))
                bd.text((tx, ty), txt, fill=(255, 250, 224, 255), font=fnt, stroke_width=2, stroke_fill=(12, 12, 16, 235))
            bd.text((12, 462), f'{zkey}: {len(main_sz)} main / {len(zoom_sz)} zoom ({len(root.findall("subzones/subzone"))} total)', fill=(255, 245, 190, 255), font=font_md)
            rendered[zkey] = base_im

    sarpan_path = preview_dir / 'classic_maps_v5_sarpan_clean_labels.png'
    rendered['ldf4a'].crop((0, 0, 400, 480)).save(sarpan_path)

    grid = Image.new('RGBA', (1200, 960), (20, 22, 26, 255))
    order = ['ldf4a', 'ldf4b', 'tiamat_down', 'ldf5a', 'ldf5b', 'ldf5_under']
    for idx, zkey in enumerate(order):
        gx, gy = (idx % 3) * 400, (idx // 3) * 480
        grid.paste(rendered[zkey].crop((0, 0, 400, 480)), (gx, gy))
    grid_path = preview_dir / 'classic_maps_v5_all6_clean_labels.png'
    grid.save(grid_path)
    return [str(sarpan_path), str(grid_path)]


def stage_world_pois(client: Path, repo: Path, stage: Path, preview_dir: Path | None) -> dict:
    # Load client strings + visible NPC metadata once.
    with read_pak(client / 'L10N/enu/data/data.pak') as lz:
        sl_root = binary_xml(lz.read('strings/client_strings_level.xml'))
    valid_str_keys: set[str] = set()
    str_by_key: dict[str, str] = {}
    sz_tables: dict[str, dict[str, str]] = {}
    all_ldf_by_norm: dict[str, str] = {}
    for s in sl_root.iter('string'):
        nm = s.findtext('name') or ''
        bd = s.findtext('body') or ''
        if not nm:
            continue
        valid_str_keys.add(nm)
        str_by_key[nm] = bd
        if not bd:
            continue
        nb = _norm_zone_name(bd)
        for _mid, _zk, pref, _sfn, _ws, _rsz, _mm in WORLD_POI_SPECS:
            if pref and nm.lower().startswith(pref.lower()):
                sz_tables.setdefault(pref, {}).setdefault(nb, nm)
        if nm.lower().startswith(('str_ldf4a', 'str_ldf4b', 'str_tiamat_down', 'str_ldf5a', 'str_ldf5b', 'str_zone_name_ldf5')):
            all_ldf_by_norm.setdefault(nb, nm)

    with read_pak(client / 'Data/NPCs/NPCs.pak') as nz:
        npcs_root = binary_xml(nz.read('client_npcs_npc.xml'))
    visible_npcs: dict[str, dict] = {}
    hidden_ui = {'none', 'monster', 'fobj_notitle', 'general_norotate_notitle'}
    for el in npcs_root:
        nid = el.findtext('id') or ''
        if not nid:
            continue
        if el.findtext('hide_map') == '1':
            continue
        ui = (el.findtext('ui_type') or '').lower()
        if ui in hidden_ui:
            continue
        visible_npcs[nid] = {
            'ui': el.findtext('ui_type') or '',
            'func': el.findtext('npc_function_type') or '',
            'airlines': el.findtext('airlines_name') or '',
        }

    # 1. Data/world/World.pak
    world_src = client / 'Data/world/World.pak'
    world_replacements: dict[str, bytes] = {}
    poi_stats = []
    with read_pak(world_src) as wz:
        wlow = {n.lower(): n for n in wz.namelist()}
        world_replacements[wlow['worldid.xml']] = update_world_id_with_list(
            wz.read(wlow['worldid.xml']), RESTORED_WORLD_IDS + WORLD_ID_EXTRA_INSTANCES
        )
        new_ct1, new_ct2, ct_stats = update_instance_cooltimes(
            wz.read(wlow['client_instance_cooltime.xml']),
            wz.read(wlow['client_instance_cooltime2.xml']),
            valid_str_keys,
        )
        world_replacements[wlow['client_instance_cooltime.xml']] = new_ct1
        world_replacements[wlow['client_instance_cooltime2.xml']] = new_ct2
        for mapid, zkey, pref, sfn, wsize, rsz, max_main in WORLD_POI_SPECS:
            wname = wlow[f'client_world_{zkey}.xml']
            new_xml, st = populate_client_world_pois(
                wz.read(wname), mapid, zkey, pref, sfn, wsize, max_main, rsz, repo,
                visible_npcs, sz_tables, all_ldf_by_norm, valid_str_keys, str_by_key,
            )
            world_replacements[wname] = new_xml
            poi_stats.append(st)
    world_rep = replace_pak_entries(world_src, stage / 'Data/world/World.pak', world_replacements)
    print('OK: staged Data/world/World.pak', world_rep)
    print('OK: cooltimes (World.pak)', ct_stats)
    for st in poi_stats:
        print('  POI:', st)

    # 2. Data/USA/world/world.pak (shadows client_instance_cooltime*.xml in NA client)
    usa_src = client / 'Data/USA/world/world.pak'
    with read_pak(usa_src) as uz:
        ulow = {n.lower(): n for n in uz.namelist()}
        u_ct1, u_ct2, u_stats = update_instance_cooltimes(
            uz.read(ulow['client_instance_cooltime.xml']),
            uz.read(ulow['client_instance_cooltime2.xml']),
            valid_str_keys,
        )
    usa_rep = replace_pak_entries(usa_src, stage / 'Data/USA/world/world.pak', {
        ulow['client_instance_cooltime.xml']: u_ct1,
        ulow['client_instance_cooltime2.xml']: u_ct2,
    })
    print('OK: staged Data/USA/world/world.pak', usa_rep)
    print('OK: cooltimes (USA/world.pak)', u_stats)

    previews = []
    if preview_dir is not None:
        previews = render_world_poi_previews(client, stage / 'Data/world/World.pak', visible_npcs, str_by_key, preview_dir)
        print('OK: wrote world POI previews', previews)

    return {
        'archives': {
            'Data/world/World.pak': world_rep,
            'Data/USA/world/world.pak': usa_rep,
        },
        'cooltimes_world': ct_stats,
        'cooltimes_usa': u_stats,
        'world_pois': poi_stats,
        'world_id_extra_instances': WORLD_ID_EXTRA_INSTANCES,
        'previews': previews,
    }


RESTORED_HOTSPOTS = [
    # (id, name, desc_str_key, world, x, y, z, dir, race, base_gold)
    # Exact 1-for-1 match to game-server/data/static_data/hotspot_template.xml IDs 87..142.
    # Sarpan (600020000, LDF4a, base=11500)
    ('87',  'HOTSPOT_LDF4A_KAMAR_L',       'STR_LDF4a_SZ_OP',             'LDF4a',       1367.46, 1464.06,  599.50, 0, 'light', 11500),
    ('88',  'HOTSPOT_LDF4A_KAMAR_D',       'STR_LDF4a_SZ_OP',             'LDF4a',       1380.72, 1461.55,  599.38, 0, 'dark',  11500),
    ('89',  'HOTSPOT_LDF4A_GRIFFOEN_L',    'STR_LDF4a_SZ_OP_19',          'LDF4a',       1219.12, 1361.55, 1358.90, 0, 'light', 11500),
    ('90',  'HOTSPOT_LDF4A_HABROK_D',      'STR_LDF4a_SZ_OP_20',          'LDF4a',       1511.91, 1559.22, 1359.12, 0, 'dark',  11500),
    ('91',  'HOTSPOT_LDF4A_HUSHBLADE_L',   'STR_LDF4a_SZ_D_01',           'LDF4a',       2757.89, 2067.25,  551.10, 0, 'light', 11500),
    ('92',  'HOTSPOT_LDF4A_FATEBOUND_D',   'STR_LDF4a_SZ_D_02',           'LDF4a',       2830.07, 2251.89,  569.18, 0, 'dark',  11500),
    ('93',  'HOTSPOT_LDF4A_EAST_SEAL_L',   'STR_LDF4a_SZ_A4_01',          'LDF4a',       1453.77, 2470.44,  484.40, 0, 'light', 11500),
    ('94',  'HOTSPOT_LDF4A_EAST_SEAL_D',   'STR_LDF4a_SZ_A4_01',          'LDF4a',       1453.77, 2470.44,  484.40, 0, 'dark',  11500),
    ('95',  'HOTSPOT_LDF4A_WEST_SEAL_L',   'STR_LDF4a_SZ_A3_01',          'LDF4a',       1930.19,  838.02,  563.63, 0, 'light', 11500),
    ('96',  'HOTSPOT_LDF4A_WEST_SEAL_D',   'STR_LDF4a_SZ_A3_01',          'LDF4a',       1930.19,  838.02,  563.63, 0, 'dark',  11500),
    ('97',  'HOTSPOT_LDF4A_DEST_SEAL_L',   'STR_LDF4a_SZ_C1',             'LDF4a',       2780.45, 1334.73,  207.72, 0, 'light', 11500),
    ('98',  'HOTSPOT_LDF4A_DEST_SEAL_D',   'STR_LDF4a_SZ_C1',             'LDF4a',       2780.45, 1334.73,  207.72, 0, 'dark',  11500),
    ('99',  'HOTSPOT_LDF4A_GARLDAR_L',     'STR_LDF4a_SZ_A2_01',          'LDF4a',        550.58, 1103.70,  658.47, 0, 'light', 11500),
    ('100', 'HOTSPOT_LDF4A_GARLDAR_D',     'STR_LDF4a_SZ_A2_01',          'LDF4a',        550.58, 1103.70,  658.47, 0, 'dark',  11500),
    ('101', 'HOTSPOT_LDF4A_HERBALIST_L',   'STR_LDF4a_SZ_B1_01',          'LDF4a',        982.55,  528.39,  652.53, 0, 'light', 11500),
    ('102', 'HOTSPOT_LDF4A_HERBALIST_D',   'STR_LDF4a_SZ_B1_01',          'LDF4a',        982.55,  528.39,  652.53, 0, 'dark',  11500),
    ('103', 'HOTSPOT_LDF4A_NALOTIA_L',     'STR_LDF4a_SZ_A2_05',          'LDF4a',        205.59,  288.74,  712.80, 0, 'light', 11500),
    ('104', 'HOTSPOT_LDF4A_NALOTIA_D',     'STR_LDF4a_SZ_A2_05',          'LDF4a',        205.59,  288.74,  712.80, 0, 'dark',  11500),
    ('105', 'HOTSPOT_LDF4A_JOTUN_EXP_L',   'STR_LDF4a_SZ_B2_01',          'LDF4a',        947.97, 2227.10,  534.14, 0, 'light', 11500),
    ('106', 'HOTSPOT_LDF4A_JOTUN_EXP_D',   'STR_LDF4a_SZ_B2_01',          'LDF4a',        947.97, 2227.10,  534.14, 0, 'dark',  11500),
    ('107', 'HOTSPOT_LDF4A_SE_SEAL_L',     'STR_LDF4a_SZ_C2_01',          'LDF4a',       2385.52, 2474.67,  575.19, 0, 'light', 11500),
    ('108', 'HOTSPOT_LDF4A_SE_SEAL_D',     'STR_LDF4a_SZ_C2_01',          'LDF4a',       2385.52, 2474.67,  575.19, 0, 'dark',  11500),
    # Tiamaranta (600030000, LDF4b, base=13000)
    ('109', 'HOTSPOT_LDF4B_RANCORA_L',     'STR_LDF4b_SZ_OP',             'LDF4b',        142.80, 1593.75,  295.71, 0, 'light', 13000),
    ('110', 'HOTSPOT_LDF4B_RANCORA_D',     'STR_LDF4b_SZ_OP',             'LDF4b',        148.58, 1879.11,  295.05, 0, 'dark',  13000),
    ('111', 'HOTSPOT_LDF4B_NOTUS_L',       'STR_LDF4b_SZ_T2_S1',          'LDF4b',       1705.25,  506.39,  257.46, 0, 'light', 13000),
    ('112', 'HOTSPOT_LDF4B_NOTUS_D',       'STR_LDF4b_SZ_T2_S1',          'LDF4b',       1705.25,  506.39,  257.46, 0, 'dark',  13000),
    ('113', 'HOTSPOT_LDF4B_CINDERCONE_L',  'STR_LDF4b_SZ_T3_S1',          'LDF4b',       1369.20, 2706.85,  256.86, 0, 'light', 13000),
    ('114', 'HOTSPOT_LDF4B_CINDERCONE_D',  'STR_LDF4b_SZ_T3_S1',          'LDF4b',       1369.20, 2706.85,  256.86, 0, 'dark',  13000),
    ('115', 'HOTSPOT_LDF4B_PETRO_L',       'STR_LDF4b_SZ_T4_S1',          'LDF4b',       2573.19, 1511.40,  233.24, 0, 'light', 13000),
    ('116', 'HOTSPOT_LDF4B_PETRO_D',       'STR_LDF4b_SZ_T4_S1',          'LDF4b',       2573.19, 1511.40,  233.24, 0, 'dark',  13000),
    ('117', 'HOTSPOT_LDF4B_GURRIK_L',      'STR_LDF4b_SZ_C1_S1',          'LDF4b',        755.58, 2360.50,  109.14, 0, 'light', 13000),
    ('118', 'HOTSPOT_LDF4B_GURRIK_D',      'STR_LDF4b_SZ_C1_S1',          'LDF4b',        755.58, 2360.50,  109.14, 0, 'dark',  13000),
    ('119', 'HOTSPOT_LDF4B_BLACKCLOUD_L',  'STR_LDF4b_SZ_C2_S1',          'LDF4b',       2751.41, 1037.16,  159.05, 0, 'light', 13000),
    ('120', 'HOTSPOT_LDF4B_BLACKCLOUD_D',  'STR_LDF4b_SZ_C2_S1',          'LDF4b',       2751.41, 1037.16,  159.05, 0, 'dark',  13000),
    # Tiamaranta's Eye (600040000, Tiamat_Down, base=14500)
    ('121', 'HOTSPOT_TIAMAT_DOWN_ENTRY_L', 'STR_ZONE_NAME_Tiamat_Down',   'Tiamat_Down',  754.12,  207.76, 1201.52, 0, 'light', 14500),
    ('122', 'HOTSPOT_TIAMAT_DOWN_ENTRY_D', 'STR_ZONE_NAME_Tiamat_Down',   'Tiamat_Down',  754.59, 1328.11, 1201.52, 0, 'dark',  14500),
    # Katalam (600050000, LDF5a, base=16000)
    ('123', 'HOTSPOT_LDF5A_KAISINEL_L',    'STR_LDF5a_Airport_SUB_OP_L',  'LDF5a',        403.67, 2714.11,  142.46, 0, 'light', 16000),
    ('124', 'HOTSPOT_LDF5A_DANUAR_D',      'STR_LDF5a_Airport_SUB_OP_D',  'LDF5a',        359.56,  381.91,  282.00, 0, 'dark',  16000),
    ('125', 'HOTSPOT_LDF5A_CRERUNERK_L',   'STR_LDF5a_Airport_SUB_E7_D',  'LDF5a',       2786.38, 2576.81,  259.13, 0, 'light', 16000),
    ('126', 'HOTSPOT_LDF5A_MAIRINERK_D',   'STR_LDF5a_Airport_SUB_E3_D',  'LDF5a',       2867.10,  286.16,  295.58, 0, 'dark',  16000),
    ('127', 'HOTSPOT_LDF5A_DETACHMENT_L',  'STR_LDF5a_Airport_SUB_E5_L',  'LDF5a',       2916.83, 1864.65,  396.13, 0, 'light', 16000),
    ('128', 'HOTSPOT_LDF5A_BATTLEGRP_D',   'STR_LDF5a_Airport_SUB_E5_D',  'LDF5a',       2955.89, 1504.82,  420.20, 0, 'dark',  16000),
    ('129', 'HOTSPOT_LDF5A_PRIMEVAL_L',    'STR_LDF5a_A5_v04',            'LDF5a',        963.10, 2784.73,  205.24, 0, 'light', 16000),
    ('130', 'HOTSPOT_LDF5A_PRIMEVAL_D',    'STR_LDF5a_A5_v04',            'LDF5a',        770.53, 2614.90,  215.09, 0, 'dark',  16000),
    ('131', 'HOTSPOT_LDF5A_BERITRAN_L',    'STR_LDF5a_A1_v03',            'LDF5a',        967.71,  396.23,  187.12, 0, 'light', 16000),
    ('132', 'HOTSPOT_LDF5A_BERITRAN_D',    'STR_LDF5a_A1_v03',            'LDF5a',       1064.83,  344.30,  186.41, 0, 'dark',  16000),
    # Danaria (600060000, LDF5b, base=17500)
    ('133', 'HOTSPOT_LDF5B_PANDARUNERK_L', 'STR_LDF5b_SZ_E3',             'LDF5b',       2562.78, 1488.65,   91.76, 0, 'light', 17500),
    ('134', 'HOTSPOT_LDF5B_PANDARUNERK_D', 'STR_LDF5b_SZ_E3',             'LDF5b',       2515.79, 1499.52,   87.05, 0, 'dark',  17500),
    ('135', 'HOTSPOT_LDF5B_BERITRAS_L',    'STR_LDF5b_Airport_SUB_C1_L',  'LDF5b',        987.50, 2778.33,  298.00, 0, 'light', 17500),
    ('136', 'HOTSPOT_LDF5B_BATTLEGRP_D',   'STR_LDF5b_Airport_SUB_B1_D',  'LDF5b',        842.09,  264.58,  465.13, 0, 'dark',  17500),
    ('137', 'HOTSPOT_LDF5B_DETACHMENT_L',  'STR_LDF5a_Airport_SUB_E5_L',  'LDF5b',         49.74, 1935.51,  519.13, 0, 'light', 17500),
    ('138', 'HOTSPOT_LDF5B_BATTLEGRP_O_D', 'STR_LDF5a_Airport_SUB_E5_D',  'LDF5b',         48.74, 1593.09,  520.65, 0, 'dark',  17500),
    ('139', 'HOTSPOT_LDF5B_SAURO_L',       'STR_LDF5b_SZ_D2',             'LDF5b',       2735.66,  371.68,  250.36, 0, 'light', 17500),
    ('140', 'HOTSPOT_LDF5B_SAURO_D',       'STR_LDF5b_SZ_D2',             'LDF5b',       2625.31,  340.09,  231.73, 0, 'dark',  17500),
    # Idian Depths (600070000, LDF5_Under, base=18000)
    ('141', 'HOTSPOT_LDF5_UNDER_L',        'STR_ZONE_NAME_LDF5_Under',    'LDF5_Under',   686.49,  695.99,  514.90, 0, 'light', 18000),
    ('142', 'HOTSPOT_LDF5_UNDER_D',        'STR_ZONE_NAME_LDF5_Under',    'LDF5_Under',   681.91,  843.65,  514.90, 0, 'dark',  18000),
]

EXTRA_TELEPORTER_SPAWN_IDS = {
    'ldf5a': [
        ('spawns/Bases/600050000_Katalam.xml', {'730683'}),
        ('spawns/Sieges/600050000_Katalam.xml', {'730664', '730665', '730666', '730667'}),
    ],
    'ldf5b': [
        ('spawns/Sieges/600060000_Danaria.xml', {'801740', '801741', '801742', '801743', '801744', '801745'}),
    ],
}


def update_hotspots_xml(raw: bytes, valid_str_keys: set[str], valid_worlds: set[str]) -> tuple[bytes, dict]:
    """Append restored balaurea hotspot teleport entries (87..142) keeping 13..86 verbatim."""
    root = binary_xml(raw)
    before = len(root)
    existing_ids = {el.findtext('id') for el in root}
    existing_names = {el.findtext('name') for el in root}
    added = 0
    for hid, hname, hdesc, hworld, hx, hy, hz, hdir, hrace, base_gold in RESTORED_HOTSPOTS:
        assert hdesc in valid_str_keys, f'Missing hotspot string key: {hdesc}'
        assert hworld in valid_worlds, f'Missing WorldId.xml world name: {hworld}'
        assert hrace in ('light', 'dark'), f'Invalid hotspot race: {hrace}'
        if hid in existing_ids:
            continue
        assert hname not in existing_names, f'Duplicate hotspot name: {hname}'
        el = ET.SubElement(root, 'client_zonemap_hotspot')
        ET.SubElement(el, 'id').text = hid
        ET.SubElement(el, 'name').text = hname
        ET.SubElement(el, 'desc').text = hdesc
        ET.SubElement(el, 'world').text = hworld
        ET.SubElement(el, 'x').text = f'{hx:.6f}'
        ET.SubElement(el, 'y').text = f'{hy:.6f}'
        ET.SubElement(el, 'z').text = f'{hz:.6f}'
        ET.SubElement(el, 'dir').text = str(hdir)
        ET.SubElement(el, 'race').text = hrace
        ET.SubElement(el, 'required_base_gold').text = str(base_gold)
        ET.SubElement(el, 'required_distance_gold').text = f'{base_gold / 1000.0:.6f}'
        ET.SubElement(el, 'recommend_level').text = '0'
        existing_ids.add(hid)
        existing_names.add(hname)
        added += 1
    ids_all = [el.findtext('id') for el in root]
    assert len(ids_all) == len(set(ids_all)), 'Duplicate hotspot id after update'
    return (encode_binary_xml(root) if added else raw), {
        'hotspots_before': before,
        'hotspots_added': added,
        'hotspots_total': len(root),
    }


def append_extra_teleporter_npc_infos(world_raw: bytes, repo: Path, sources: list[tuple[str, set[str]]]) -> tuple[bytes, int]:
    """Add missing spawn locations without altering subzones or existing POIs."""
    root = binary_xml(world_raw)
    ni_parent = root.find('npc_infos')
    if ni_parent is None:
        ni_parent = ET.SubElement(root, 'npc_infos')
    seen = set()
    for n in ni_parent.findall('npc_info'):
        nid = n.findtext('nameid') or ''
        pos = n.find('pos')
        if nid and pos is not None:
            seen.add((nid, round(float(pos.findtext('x') or '0')), round(float(pos.findtext('y') or '0'))))
    added = 0
    for rel_path, wanted_ids in sources:
        sp_path = repo / 'game-server/data/static_data' / rel_path
        sp_root = ET.parse(sp_path).getroot()
        for sp in sp_root.findall('.//spawn'):
            nid = sp.get('npc_id') or ''
            if nid not in wanted_ids:
                continue
            for spot in sp.findall('spot'):
                sx, sy, sz_v = float(spot.get('x') or '0'), float(spot.get('y') or '0'), float(spot.get('z') or '0')
                key = (nid, round(sx), round(sy))
                if key in seen:
                    continue
                seen.add(key)
                ni = ET.SubElement(ni_parent, 'npc_info')
                ET.SubElement(ni, 'movetype').text = 'true' if spot.get('walker_id') else 'false'
                ET.SubElement(ni, 'nameid').text = nid
                pos = ET.SubElement(ni, 'pos')
                ET.SubElement(pos, 'x').text = f'{sx:.6f}'
                ET.SubElement(pos, 'y').text = f'{sy:.6f}'
                ET.SubElement(pos, 'z').text = f'{sz_v:.6f}'
                added += 1
    return (encode_binary_xml(root) if added else world_raw), added


def render_hotspot_previews(client: Path, world_pak_path: Path, preview_dir: Path) -> list[str]:
    """Render all-6 restored map overview showing Elyos (cyan) and Asmodian (magenta) Hotspot pins."""
    preview_dir.mkdir(parents=True, exist_ok=True)
    font_path = Path('C:/Windows/Fonts/arial.ttf')
    font_xs = ImageFont.truetype(str(font_path), 9) if font_path.is_file() else ImageFont.load_default()
    font_md = ImageFont.truetype(str(font_path), 13) if font_path.is_file() else ImageFont.load_default()
    world_to_spec = {
        'LDF4a': ('ldf4a', 3072),
        'LDF4b': ('ldf4b', 3072),
        'Tiamat_Down': ('tiamat_down', 1536),
        'LDF5a': ('ldf5a', 3072),
        'LDF5b': ('ldf5b', 3072),
        'LDF5_Under': ('ldf5_under', 1536),
    }
    with read_pak(world_pak_path) as wz:
        hs_root = binary_xml(wz.read('client_zonemap_hotspot.xml'))
        by_world: dict[str, list[ET.Element]] = {}
        for el in hs_root:
            by_world.setdefault(el.findtext('world') or '', []).append(el)

        grid = Image.new('RGBA', (1200, 960), (20, 22, 26, 255))
        with read_pak(client / 'L10N/enu/textures/textures.pak') as tz:
            for idx, (wname, (zkey, wsize)) in enumerate(world_to_spec.items()):
                base_im = Image.new('RGBA', (400, 480), (26, 30, 36, 255))
                if zkey in ('ldf4a', 'ldf4b', 'ldf5a', 'ldf5b'):
                    tname = f'ui/zonemap/teleport_{zkey}.dds'
                    if tname in tz.namelist():
                        base_im = Image.open(io.BytesIO(tz.read(tname))).convert('RGBA').crop((0, 0, 400, 480))
                    def to_px(wx, wy, s=wsize):
                        return 10.0 + 360.0 * (wy / s), 88.0 + 344.0 * (wx / s)
                else:
                    def to_px(wx, wy, s=wsize):
                        return 24.0 + 352.0 * (wy / s), 48.0 + 352.0 * (wx / s)
                wxml = binary_xml(wz.read(f'client_world_{zkey}.xml'))
                d = ImageDraw.Draw(base_im)
                for sz in wxml.findall('subzones/subzone'):
                    pts = [to_px(float(p.findtext('x')), float(p.findtext('y'))) for p in sz.findall('points_info/points/data')]
                    if len(pts) >= 3:
                        d.polygon(pts, outline=(120, 175, 220, 80))
                # Draw Siege/Base teleporters as small gold squares
                extra_ids = set()
                for _rp, sids in EXTRA_TELEPORTER_SPAWN_IDS.get(zkey, []):
                    extra_ids |= sids
                for ni in wxml.findall('npc_infos/npc_info'):
                    if (ni.findtext('nameid') or '') in extra_ids:
                        px, py = to_px(float(ni.findtext('pos/x')), float(ni.findtext('pos/y')))
                        d.rectangle((px - 3, py - 3, px + 3, py + 3), fill=(255, 215, 64, 255), outline=(0, 0, 0, 255))
                # Draw Hotspot pins (offset slightly if light & dark share coords)
                seen_pos = {}
                rows = by_world.get(wname, [])
                for el in rows:
                    hid = el.findtext('id') or ''
                    race = el.findtext('race') or ''
                    wx, wy = float(el.findtext('x')), float(el.findtext('y'))
                    px, py = to_px(wx, wy)
                    k = (round(px), round(py))
                    if k in seen_pos:
                        px += 6 if race == 'dark' else -6
                    seen_pos[k] = True
                    col = (80, 225, 255, 255) if race == 'light' else (255, 110, 235, 255)
                    d.ellipse((px - 5, py - 5, px + 5, py + 5), fill=col, outline=(0, 0, 0, 255))
                    d.text((px + 6, py - 5), hid, fill=col, font=font_xs, stroke_width=1, stroke_fill=(0, 0, 0, 255))
                d.text((10, 456), f'{zkey} ({wname}): {len(rows)} hotspots (cyan=Elyos, mag=Asmo)', fill=(255, 245, 190, 255), font=font_md)
                gx, gy = (idx % 3) * 400, (idx // 3) * 480
                grid.paste(base_im, (gx, gy))
    out_path = preview_dir / 'classic_maps_v6_all6_hotspots.png'
    grid.save(out_path)
    return [str(out_path)]


def stage_hotspots_only(client: Path, repo: Path, stage: Path, preview_dir: Path | None) -> dict:
    with read_pak(client / 'L10N/enu/data/data.pak') as lz:
        valid_str_keys = {s.findtext('name') for s in binary_xml(lz.read('strings/client_strings_level.xml')).iter('string') if s.findtext('name')}
    world_src = client / 'Data/world/World.pak'
    replacements: dict[str, bytes] = {}
    extra_npc_stats: dict[str, int] = {}
    with read_pak(world_src) as wz:
        wlow = {n.lower(): n for n in wz.namelist()}
        valid_worlds = {el.text for el in binary_xml(wz.read(wlow['worldid.xml'])).findall('data') if el.text}
        new_hs, hs_stats = update_hotspots_xml(wz.read(wlow['client_zonemap_hotspot.xml']), valid_str_keys, valid_worlds)
        replacements[wlow['client_zonemap_hotspot.xml']] = new_hs
        for zkey, sources in EXTRA_TELEPORTER_SPAWN_IDS.items():
            wname = wlow[f'client_world_{zkey}.xml']
            new_xml, n_added = append_extra_teleporter_npc_infos(wz.read(wname), repo, sources)
            if n_added:
                replacements[wname] = new_xml
            extra_npc_stats[zkey] = n_added
    world_rep = replace_pak_entries(world_src, stage / 'Data/world/World.pak', replacements)
    print('OK: staged Data/world/World.pak (hotspots-only)', world_rep)
    print('OK: hotspots', hs_stats, 'extra_npc_infos', extra_npc_stats)
    previews = render_hotspot_previews(client, stage / 'Data/world/World.pak', preview_dir) if preview_dir else []
    if previews:
        print('OK: wrote hotspot preview', previews)
    return {
        'archives': {'Data/world/World.pak': world_rep},
        'hotspots': hs_stats,
        'extra_teleporter_npcs_added': extra_npc_stats,
        'previews': previews,
    }


def update_zonemap_instances(raw: bytes, entries: list[tuple[str, str, str, str]]) -> tuple[bytes, dict]:
    root = binary_xml(raw)
    have_ids = {el.findtext('id') for el in root}
    have_names = {(el.findtext('name') or '').lower() for el in root}
    added = 0
    for wid, name, ww, wh in entries:
        if wid in have_ids or name.lower() in have_names:
            continue
        el = ET.SubElement(root, 'zonemap')
        ET.SubElement(el, 'id').text = wid
        ET.SubElement(el, 'name').text = name
        ET.SubElement(el, 'world_width').text = ww
        ET.SubElement(el, 'world_height').text = wh
        have_ids.add(wid)
        have_names.add(name.lower())
        added += 1
    ids = [el.findtext('id') for el in root]
    assert len(ids) == len(set(ids)), 'Duplicate zonemap id'
    return (encode_binary_xml(root) if added else raw), {'added': added, 'total': len(root)}


def update_matchmakers(raw: bytes, valid_str_keys: set[str]) -> tuple[bytes, dict]:
    root = binary_xml(raw)
    have_ids = {el.findtext('id') for el in root}
    added = 0
    days = ('mon', 'tue', 'wed', 'thu', 'fri', 'sat', 'sun')
    for mid, name, insname, desc, desc_info, worldname, mtype, min_lv, max_lv, reg_grp, reg_fast, max_u, sp in MISSING_MATCHMAKERS:
        assert desc in valid_str_keys, f'Missing matchmaker desc key: {desc}'
        assert desc_info in valid_str_keys, f'Missing matchmaker desc_info key: {desc_info}'
        if mid in have_ids:
            continue
        el = ET.SubElement(root, 'client_matchmaker')
        for tag, val in [
            ('id', mid),
            ('name', name),
            ('insname', insname),
            ('desc', desc),
            ('desc_info', desc_info),
            ('worldname', worldname),
            ('matchmaker_type', mtype),
            ('min_pc_lvl', min_lv),
            ('max_pc_lvl', max_lv),
            ('register_group', reg_grp),
            ('register_fast', reg_fast),
            ('max_user', max_u),
            ('special_purpose', sp),
        ]:
            ET.SubElement(el, tag).text = val
        for d in days:
            for half in ('am', 'pm'):
                for h in range(12):
                    ET.SubElement(el, f'{d}_{half}{h}').text = '1'
        have_ids.add(mid)
        added += 1
    ids = [el.findtext('id') for el in root]
    assert len(ids) == len(set(ids)), 'Duplicate client_matchmaker id'
    return (encode_binary_xml(root) if added else raw), {'added': added, 'total': len(root)}


def patch_quest_pak_verbatim(src_pak: Path, dst_pak: Path, entry_name: str, quest_min_levels: dict[str, str]) -> dict:
    sys.path.insert(0, str(HERE.parent / 'bundle-opening'))
    from prepare_client import parts, rebuild  # noqa: E402
    original = src_pak.read_bytes()
    old_local, old_central, old_end, old_ver = parts(original)
    with read_pak(src_pak) as zf:
        infos = {entry.filename: entry for entry in zf.infolist()}
        raw_entry = zf.read(entry_name)
    root = binary_xml(raw_entry)
    before_elems = [ET.tostring(q) for q in root]
    changed = {}
    for q in root:
        qid = q.findtext('id') or ''
        if qid not in quest_min_levels:
            continue
        ml = q.find('minlevel_permitted')
        assert ml is not None, f'Missing minlevel_permitted on Q{qid}'
        old_val = ml.text
        new_val = quest_min_levels[qid]
        ml.text = new_val
        changed[qid] = {'old_minlevel': old_val, 'new_minlevel': new_val, 'maxlevel': q.findtext('maxlevel_permitted'), 'client_level': q.findtext('client_level')}
    assert set(changed) == set(quest_min_levels), f'Missing quests in {src_pak}::{entry_name}: {set(quest_min_levels) - set(changed)}'
    for idx, q in enumerate(root):
        if (q.findtext('id') or '') not in quest_min_levels:
            assert ET.tostring(q) == before_elems[idx], f'Unrelated quest changed: {q.findtext("id")}'
    new_plain = encode_binary_xml(root)
    assert ET.tostring(binary_xml(new_plain)) == ET.tostring(root), f'Binary XML roundtrip failed: {src_pak}::{entry_name}'
    patched, _ = rebuild(original, {entry_name: new_plain}, infos)
    new_local, new_central, new_end, new_ver = parts(patched)
    assert old_ver == new_ver, f'PAK version changed on {src_pak}'
    assert list(old_local) == list(new_local), f'PAK member order changed on {src_pak}'
    assert old_end[8:12] == new_end[8:12], f'EOCD count changed on {src_pak}'
    for name in old_local:
        if name == entry_name:
            continue
        assert old_local[name][0] == new_local[name][0], f'Untouched member bytes changed: {name}'
        assert old_central[name][:42] == new_central[name][:42], f'Untouched central metadata changed: {name}'
        assert old_central[name][46:] == new_central[name][46:], f'Untouched central metadata changed: {name}'
    dst_pak.parent.mkdir(parents=True, exist_ok=True)
    dst_pak.write_bytes(patched)
    with read_pak(dst_pak) as check_zf:
        assert check_zf.testzip() is None, f'testzip failed on {dst_pak}'
    return {
        'size': len(patched),
        'sha256': sha256_bytes(patched),
        'entry': entry_name,
        'untouched_members_verified': len(old_local) - 1,
        'quests': changed,
    }


def stage_instance(client: Path, stage: Path, quest_levels: dict[str, str]) -> dict:
    # Check CustomQuests isolation first.
    cq_state = client / 'Mods/CustomQuests/installed.json'
    if cq_state.is_file():
        owned = {k[2:] for k in json.loads(cq_state.read_text(encoding='utf-8-sig')).get('Owned', {}) if k.startswith('q:')}
        overlap = owned & set(quest_levels)
        assert not overlap, f'Instance quests overlap CustomQuests: {sorted(overlap)}'

    with read_pak(client / 'L10N/enu/data/data.pak') as lz:
        valid_str_keys: set[str] = set()
        for se in ('strings/client_strings_level.xml', 'strings/client_strings_ui.xml'):
            for s in binary_xml(lz.read(se)).iter('string'):
                nm = s.findtext('name')
                if nm:
                    valid_str_keys.add(nm)

    # 1. Data/world/World.pak
    world_src = client / 'Data/world/World.pak'
    with read_pak(world_src) as wz:
        wlow = {n.lower(): n for n in wz.namelist()}
        new_wid = update_world_id_with_list(wz.read(wlow['worldid.xml']), RESTORED_WORLD_IDS + WORLD_ID_EXTRA_INSTANCES)
        new_zm, zm_stats = update_zonemap_instances(wz.read(wlow['zonemap.xml']), MISSING_ZONEMAP_INSTANCES)
        new_ct1, new_ct2, ct_stats = update_instance_cooltimes(
            wz.read(wlow['client_instance_cooltime.xml']),
            wz.read(wlow['client_instance_cooltime2.xml']),
            valid_str_keys,
        )
        new_mm, mm_stats = update_matchmakers(wz.read(wlow['client_matchmaker.xml']), valid_str_keys)
        instance_pois = {}
        poi_sources = ()
        if quest_levels == RAKSANG_QUEST_MIN_LEVELS:
            poi_sources = (('client_world_idraksha.xml', '300310000_Raksang.xml'),)
        elif quest_levels == ELEMENTAL_QUEST_MIN_LEVELS:
            poi_sources = (
                ('client_world_idelemental_1.xml', '300260000_Elementis_Forest.xml'),
                ('client_world_idelemental_2.xml', '300270000_Argent_Manor.xml'),
            )
        spawn_root = Path(__file__).resolve().parents[2] / 'game-server/data/static_data/spawns/Instances'
        for world_member, spawn_file in poi_sources:
            world = wlow[world_member]
            groups = ET.parse(spawn_root / spawn_file).findall('.//spawn')
            wanted = {e.attrib['npc_id'] for e in groups}
            level = binary_xml(wz.read(world))
            infos = level.find('npc_infos')
            if infos is None:
                infos = ET.SubElement(level, 'npc_infos')
            # Use server-owned spawn coordinates while retaining unrelated native locators.
            infos[:] = [node for node in infos if node.findtext('nameid') not in wanted]
            for group in groups:
                for spot in group.findall('spot'):
                    node = ET.SubElement(infos, 'npc_info')
                    ET.SubElement(node, 'movetype').text = 'true' if spot.get('walker_id') else 'false'
                    ET.SubElement(node, 'nameid').text = group.attrib['npc_id']
                    pos = ET.SubElement(node, 'pos')
                    for axis in 'xyz':
                        ET.SubElement(pos, axis).text = spot.attrib[axis]
            instance_pois[world] = encode_binary_xml(level)
    entries = {
        wlow['worldid.xml']: new_wid,
        wlow['zonemap.xml']: new_zm,
        wlow['client_instance_cooltime.xml']: new_ct1,
        wlow['client_instance_cooltime2.xml']: new_ct2,
        wlow['client_matchmaker.xml']: new_mm,
    }
    entries.update(instance_pois)
    world_rep = replace_pak_entries(world_src, stage / 'Data/world/World.pak', entries)
    print('OK: staged Data/world/World.pak', world_rep['sha256'], 'size=', world_rep['size'], 'ct=', ct_stats, 'zm=', zm_stats, 'mm=', mm_stats)

    # 2. Data/USA/world/world.pak (shadows client_instance_cooltime*.xml & client_matchmaker.xml in NA client)
    usa_src = client / 'Data/USA/world/world.pak'
    with read_pak(usa_src) as uz:
        ulow = {n.lower(): n for n in uz.namelist()}
        u_ct1, u_ct2, u_ct_stats = update_instance_cooltimes(
            uz.read(ulow['client_instance_cooltime.xml']),
            uz.read(ulow['client_instance_cooltime2.xml']),
            valid_str_keys,
        )
        u_mm, u_mm_stats = update_matchmakers(uz.read(ulow['client_matchmaker.xml']), valid_str_keys)
    usa_rep = replace_pak_entries(usa_src, stage / 'Data/USA/world/world.pak', {
        ulow['client_instance_cooltime.xml']: u_ct1,
        ulow['client_instance_cooltime2.xml']: u_ct2,
        ulow['client_matchmaker.xml']: u_mm,
    })
    print('OK: staged Data/USA/world/world.pak', usa_rep['sha256'], 'size=', usa_rep['size'], 'ct=', u_ct_stats, 'mm=', u_mm_stats)

    # 3. Data/Quest/Quest.pak + Data/Special01/Quest/Quest.pak
    q_rep = patch_quest_pak_verbatim(client / 'Data/Quest/Quest.pak', stage / 'Data/Quest/Quest.pak', 'quest.xml', quest_levels)
    print('OK: staged Data/Quest/Quest.pak', q_rep['sha256'], 'size=', q_rep['size'], 'quests=', q_rep['quests'])
    sq_rep = patch_quest_pak_verbatim(client / 'Data/Special01/Quest/Quest.pak', stage / 'Data/Special01/Quest/Quest.pak', 'quest_special01.xml', quest_levels)
    print('OK: staged Data/Special01/Quest/Quest.pak', sq_rep['sha256'], 'size=', sq_rep['size'], 'quests=', sq_rep['quests'])

    return {
        'archives': {
            'Data/world/World.pak': world_rep,
            'Data/USA/world/world.pak': usa_rep,
            'Data/Quest/Quest.pak': q_rep,
            'Data/Special01/Quest/Quest.pak': sq_rep,
        },
        'cooltimes_world': ct_stats,
        'cooltimes_usa': u_ct_stats,
        'zonemap_instances': zm_stats,
        'matchmakers_world': mm_stats,
        'matchmakers_usa': u_mm_stats,
        'quests': quest_levels,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--client', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--preview-dir', type=Path, default=None)
    parser.add_argument('--flypath-repo', type=Path, default=HERE.parents[1])
    parser.add_argument('--flypath-commit', default=None)
    parser.add_argument('--flight-seqs-only', action='store_true',
                        help='Stage only Data/FlightPath/FlightPath.pak rebuilding the 57 non-windstream restored flight .seq routes (10 authentic + 47 full soloself terrain-cleared).')
    parser.add_argument('--teleports-only', action='store_true',
                        help='Stage only Data/FlightPath/FlightPath.pak with restored 4.7.5 airports & airlines (preserving fly_path.xml).')
    parser.add_argument('--world-pois-only', action='store_true',
                        help='Stage Data/world/World.pak + Data/USA/world/world.pak with subzones, NPC POIs, cooltimes, and WorldId entries.')
    parser.add_argument('--hotspots-only', action='store_true',
                        help='Stage only Data/world/World.pak appending restored hotspots (87..142) and missing Siege/Base teleporter npc_infos.')
    instances = parser.add_mutually_exclusive_group()
    instances.add_argument('--raksang-only', action='store_true',
                           help='Restore group Raksang (300310000) in both world and both quest archives.')
    instances.add_argument('--muada-trencher-only', action='store_true',
                        help='Stage World.pak, USA/world/world.pak, Quest.pak, and Special01/Quest/Quest.pak for Muada\'s Trencher (300380000).')
    instances.add_argument('--elemental-only', action='store_true',
                           help='Restore Elementis Forest and Argent Manor quest and world data.')
    args = parser.parse_args()

    client = args.client
    stage = args.output
    stage.mkdir(parents=True, exist_ok=True)

    if args.muada_trencher_only or args.raksang_only or args.elemental_only:
        if args.raksang_only:
            mode, quest_levels = 'raksang-only', RAKSANG_QUEST_MIN_LEVELS
        elif args.elemental_only:
            mode, quest_levels = 'elemental-only', ELEMENTAL_QUEST_MIN_LEVELS
        else:
            mode, quest_levels = 'muada-trencher-only', MUADA_QUEST_MIN_LEVELS
        res = stage_instance(client, stage, quest_levels)
        manifest = {
            'stage': str(stage),
            'mode': mode,
            **res,
            'guards': {
                'game_dll_untouched': True,
                'pub_key_untouched': True,
                'aetherfall_core_untouched': True,
                'l10n_untouched': True,
                'textures_untouched': True,
                'flightpath_untouched': True,
                'aetherfall_ui_untouched': True,
                'graphics_menu_untouched': True,
                'aion_ui_art_index_untouched': True,
            },
        }
        (stage / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n', encoding='utf-8')
        print('OK: manifest written to', stage / 'manifest.json')
        return

    if args.hotspots_only:
        res = stage_hotspots_only(client, args.flypath_repo, stage, args.preview_dir)
        manifest = {
            'stage': str(stage),
            'mode': 'hotspots-only',
            **res,
            'guards': {
                'game_dll_untouched': True,
                'pub_key_untouched': True,
                'l10n_untouched': True,
                'textures_untouched': True,
                'flightpath_untouched': True,
                'usa_world_untouched': True,
            },
        }
        (stage / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n', encoding='utf-8')
        print('OK: manifest written to', stage / 'manifest.json')
        return

    if args.world_pois_only:
        res = stage_world_pois(client, args.flypath_repo, stage, args.preview_dir)
        manifest = {
            'stage': str(stage),
            'mode': 'world-pois-only',
            **res,
            'guards': {
                'game_dll_untouched': True,
                'pub_key_untouched': True,
                'l10n_untouched': True,
                'textures_untouched': True,
                'flightpath_untouched': True,
            },
        }
        (stage / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n', encoding='utf-8')
        print('OK: manifest written to', stage / 'manifest.json')
        return

    if args.flight_seqs_only:
        res = stage_flight_seqs_only(client, args.flypath_repo, stage, args.flypath_commit)
        manifest = {
            'stage': str(stage),
            'mode': 'flight-seqs-only',
            **res,
            'guards': {
                'game_dll_untouched': True,
                'pub_key_untouched': True,
                'l10n_untouched': True,
                'textures_untouched': True,
                'world_pak_untouched': True,
                'windstreams_untouched': True,
                'client_airports_untouched': True,
                'client_airline_untouched': True,
            },
        }
        (stage / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n', encoding='utf-8')
        print('OK: manifest written to', stage / 'manifest.json')
        return

    if args.teleports_only:
        fp_src = client / 'Data/FlightPath/FlightPath.pak'
        with read_pak(fp_src) as z:
            ap_raw = z.read('client_airports.xml')
            al_raw = z.read('client_airline.xml')
            fp_raw = z.read('fly_path.xml')
        new_ap, new_al, tp_stats = update_flightpath_teleports(
            client, args.flypath_repo, args.flypath_commit or '72e0fcadab', ap_raw, al_raw, fp_raw
        )
        fp_rep = replace_pak_entries(fp_src, stage / 'Data/FlightPath/FlightPath.pak', {
            'client_airports.xml': new_ap,
            'client_airline.xml': new_al,
        })
        print('OK: staged FlightPath.pak (teleports-only)', fp_rep)
        print('OK: teleport stats', tp_stats)
        previews = []
        if args.preview_dir is not None:
            previews = render_teleport_previews(client, new_ap, new_al, args.preview_dir)
            print('OK: wrote teleport previews', previews)
        manifest = {
            'stage': str(stage),
            'mode': 'teleports-only',
            'teleports': tp_stats,
            'previews': previews,
            'archives': {'Data/FlightPath/FlightPath.pak': fp_rep},
            'guards': {
                'game_dll_untouched': True,
                'pub_key_untouched': True,
                'l10n_untouched': True,
                'textures_untouched': True,
                'fly_path_xml_untouched': True,
            },
        }
        (stage / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n', encoding='utf-8')
        print('OK: manifest written to', stage / 'manifest.json')
        return

    # 1. Verify ZERO bounding-box overlap between restored zones and all 13 zones (full & mini).
    added_full = {spec['key']: spec['frame'] for spec in ZONES}
    added_mini = {spec['key']: spec['mini_frame'] for spec in ZONES}
    check_no_overlap(EXISTING_48_FULL, added_full, 'full_map_590x590')
    check_no_overlap(EXISTING_48_MINI, added_mini, 'mini_map_148x148')
    print(f'OK: zero overlap for {len(added_full)} restored zones against {len(EXISTING_48_FULL)} existing 4.8 zones (full + mini)')

    # 2. Data/world/World.pak
    world_src = client / 'Data/world/World.pak'
    with read_pak(world_src) as z:
        low = {n.lower(): n for n in z.namelist()}
        new_world_id = update_world_id(z.read(low['worldid.xml']))
        new_zonemap = update_zonemap_xml(z.read(low['zonemap.xml']))
        new_under = update_under_world_xml(
            z.read(low['client_world_ldf5_under.xml']),
            z.read(low['client_world_ldf5_under_l.xml']),
        )
    world_rep = replace_pak_entries(world_src, stage / 'Data/world/World.pak', {
        'WorldId.xml': new_world_id,
        'zonemap.xml': new_zonemap,
        'client_world_ldf5_under.xml': new_under,
    })
    print('OK: staged World.pak', world_rep)

    # 3. Textures/ui/ui.pak (composite islands + highlights + Tiamaranta's Eye label)
    tex_src = client / 'Textures/ui/ui.pak'
    with read_pak(tex_src) as z:
        orig_full_dds = z.read('worldmap_dragon_1.dds')
        orig_mini_dds = z.read('worldmap_dragon_bb.dds')
    full_img = Image.open(io.BytesIO(orig_full_dds)).convert('RGBA')
    orig_base_map = full_img.crop((0, 0, 590, 590)).copy()
    mini_img = Image.open(io.BytesIO(orig_mini_dds)).convert('RGBA')
    full_hdr, mini_hdr = orig_full_dds[:128], orig_mini_dds[:128]

    hover_overlay = Image.new('RGBA', (590, 590), (0, 0, 0, 0))
    for spec in ZONES:
        rad = load_radar_silhouette(client, spec['radar'][0], spec['radar'][1])
        island, highlight = paint_cartographic_island(rad, orig_base_map, spec)
        fx, fy, fw, fh = spec['frame']
        full_img.alpha_composite(island, (fx, fy))
        hover_overlay.alpha_composite(highlight, (fx, fy))

        ax, ay, aw, ah = spec['atlas_src']
        assert (aw, ah) == highlight.size
        full_img.paste(highlight, (ax, ay))

        # Mini map sits at offset (22, 2) inside 200x196 mini_region_dragon_container.
        mx, my, mw, mh = spec['mini_frame']
        mini_island = island.resize((mw, mh), Image.Resampling.LANCZOS)
        mini_hl = highlight.resize((mw, mh), Image.Resampling.LANCZOS)
        mini_img.alpha_composite(mini_island, (mx - 22, my - 2))
        smx, smy, smw, smh = spec['mini_src']
        assert (smw, smh) == mini_hl.size
        mini_img.paste(mini_hl, (smx, smy))

    eye_label = render_gold_label("Tiamaranta's Eye", (206, 22), center_x=123)
    full_img.paste(eye_label, (599, 650))

    tex_rep = replace_pak_entries(tex_src, stage / 'Textures/ui/ui.pak', {
        'worldmap_dragon_1.dds': pack_bgra32_dds(full_img, full_hdr),
        'worldmap_dragon_bb.dds': pack_bgra32_dds(mini_img, mini_hdr),
    })
    print('OK: staged Textures/ui/ui.pak', tex_rep)

    # 4. Data/ui/ui.pak (UI_Preload.xml)
    ui_preload_src = client / 'Data/ui/ui.pak'
    with read_pak(ui_preload_src) as z:
        new_preload = update_ui_preload(z.read('UI_Preload.xml'))
    ui_preload_rep = replace_pak_entries(ui_preload_src, stage / 'Data/ui/ui.pak', {
        'UI_Preload.xml': new_preload,
    })
    print('OK: staged Data/ui/ui.pak', ui_preload_rep)

    # 5. Data/ui/game/game.pak (new_map_dialog.xml + zonemap_dialog.xml)
    game_ui_src = client / 'Data/ui/game/game.pak'
    with read_pak(game_ui_src) as z:
        new_map_xml = update_map_dialog_xml(z.read('new_map_dialog.xml'), include_text_widgets=True)
        new_zone_xml = update_map_dialog_xml(z.read('zonemap_dialog.xml'), include_text_widgets=False)
    game_ui_rep = replace_pak_entries(game_ui_src, stage / 'Data/ui/game/game.pak', {
        'new_map_dialog.xml': new_map_xml,
        'zonemap_dialog.xml': new_zone_xml,
    })
    print('OK: staged Data/ui/game/game.pak', game_ui_rep)

    # 5b. L10N/enu/data/data.pak (higher VFS priority than Data/ui/* — required for clicks/hover/highlights!)
    enu_src = client / 'L10N/enu/data/data.pak'
    with read_pak(enu_src) as z:
        enu_low = {n.lower(): n for n in z.namelist()}
        enu_preload = update_ui_preload(z.read(enu_low['ui/ui_preload.xml']))
        enu_new_map = update_map_dialog_xml(z.read(enu_low['ui/game/new_map_dialog.xml']), include_text_widgets=True)
        enu_zone_map = update_map_dialog_xml(z.read(enu_low['ui/game/zonemap_dialog.xml']), include_text_widgets=False)
    enu_rep = replace_pak_entries(enu_src, stage / 'L10N/enu/data/data.pak', {
        enu_low['ui/ui_preload.xml']: enu_preload,
        enu_low['ui/game/new_map_dialog.xml']: enu_new_map,
        enu_low['ui/game/zonemap_dialog.xml']: enu_zone_map,
    })
    print('OK: staged L10N/enu/data/data.pak', enu_rep)

    # 6. Data/FlightPath/FlightPath.pak (all 90 missing routes matching server flypath_template.xml)
    fp_src = client / 'Data/FlightPath/FlightPath.pak'
    routes = load_git_flypaths(args.flypath_repo, args.flypath_commit) if args.flypath_commit else load_live_flypaths(args.flypath_repo)
    windpath_ids = _load_windpath_ids(args.flypath_repo)
    hmaps = {
        mid: load_flight_h32(client, ldir, wsize)
        for mid, (_wn, ldir, wsize) in FLIGHT_WORLD_MAP.items()
        if wsize == 3072
    }
    with read_pak(fp_src) as z:
        fp_names = {n.lower(): n for n in z.namelist()}
        fp_root = binary_xml(z.read('fly_path.xml'))
        existing_fp_ids = {el.findtext('group_id') for el in fp_root}
        fp_replacements = {}
        added_fp = 0
        for r in routes:
            if r['id'] in existing_fp_ids:
                continue
            pg = ET.SubElement(fp_root, 'path_group')
            ET.SubElement(pg, 'group_id').text = r['id']
            if r['id'] not in windpath_ids and r['id'] in AUTHENTIC_FLIGHT_SEQS:
                auth_name = fp_names[AUTHENTIC_FLIGHT_SEQS[r['id']].lower()]
                s_pos, e_pos, dur = _parse_seq_soloself_bounds(z.read(auth_name))
                _set_path_group_fields(
                    pg, auth_name,
                    s_pos[0], s_pos[1], s_pos[2], r['sworld'],
                    e_pos[0], e_pos[1], e_pos[2], r['eworld'],
                    dur,
                )
            else:
                seq_name = f"af_{r['sworld'].lower()}_{r['id']}.seq"
                hfn = hmaps.get(r['sworld_id'])
                if seq_name.lower() not in fp_names:
                    fp_replacements[seq_name] = make_trackview_seq(seq_name[:-4], r, hfn)
                _set_path_group_fields(
                    pg, seq_name,
                    r['sx'], r['sy'], r['sz'], r['sworld'],
                    r['ex'], r['ey'], r['ez'], r['eworld'],
                    r['time'],
                )
            added_fp += 1
        fp_replacements['fly_path.xml'] = encode_binary_xml(fp_root)
        ap_raw = z.read('client_airports.xml')
        al_raw = z.read('client_airline.xml')
    new_ap, new_al, tp_stats = update_flightpath_teleports(
        client, args.flypath_repo, args.flypath_commit or '72e0fcadab', ap_raw, al_raw, fp_replacements['fly_path.xml']
    )
    fp_replacements['client_airports.xml'] = new_ap
    fp_replacements['client_airline.xml'] = new_al
    fp_rep = replace_pak_entries(fp_src, stage / 'Data/FlightPath/FlightPath.pak', fp_replacements)
    print(f'OK: staged FlightPath.pak (+{added_fp} routes, teleports={tp_stats})', fp_rep)

    # 7. Write visual previews (exact base map + labels, and hover highlight + hitbox overlay).
    if args.preview_dir is not None:
        args.preview_dir.mkdir(parents=True, exist_ok=True)
        with read_pak(client / 'L10N/enu/textures/textures.pak') as z:
            v5 = Image.open(io.BytesIO(z.read('ui/v5_l10n.dds'))).convert('RGBA')
        base_map = full_img.crop((0, 0, 590, 590)).copy()
        with read_pak(stage / 'Data/ui/ui.pak') as z:
            preload = binary_xml(z.read('UI_Preload.xml'))
            text_skins = {el.get('name'): el for el in preload.iter('Skin') if (el.get('name') or '').startswith('map_zone_text_')}
        label_layer = Image.new('RGBA', (590, 590), (0, 0, 0, 0))
        with read_pak(stage / 'Data/ui/game/game.pak') as z:
            nmd = binary_xml(z.read('new_map_dialog.xml'))
            rc = next(el for el in nmd.iter('Widget') if el.get('name') == 'region_dragon_container')
            for ch in rc:
                nm = ch.get('name') or ''
                if nm.startswith('text_'):
                    sk = text_skins.get('map_zone_' + nm)
                    if sk is None:
                        continue
                    x, y, _, _ = map(int, ch.get('frame').split(','))
                    sx, sy, sw, sh = map(int, sk.get('src_image').split(','))
                    src_img = v5 if 'v5_l10n' in sk.get('texture').lower() else full_img
                    label_layer.alpha_composite(src_img.crop((sx, sy, sx + sw, sy + sh)), (x, y))
        base_map.alpha_composite(label_layer)
        base_map.save(args.preview_dir / 'classic_maps_balaurea_preview.png')

        # Render hover state matching in-game z-order: map -> highlights -> labels.
        debug_map = full_img.crop((0, 0, 590, 590)).copy()
        debug_map.alpha_composite(hover_overlay)
        debug_map.alpha_composite(label_layer)
        dd = ImageDraw.Draw(debug_map)
        for nm, (x, y, w, h) in EXISTING_48_FULL.items():
            dd.rectangle((x, y, x + w, y + h), outline=(96, 204, 255, 255), width=2)
        for spec in ZONES:
            x, y, w, h = spec['frame']
            dd.rectangle((x, y, x + w, y + h), outline=(255, 224, 92, 255), width=2)
        # Attach mini map preview on the right side.
        combo = Image.new('RGBA', (590 + 210, 590), (24, 22, 18, 255))
        combo.paste(debug_map, (0, 0))
        mini_preview = Image.new('RGBA', (200, 196), (34, 30, 24, 255))
        mini_preview.alpha_composite(mini_img.crop((0, 0, 148, 148)), (22, 2))
        md = ImageDraw.Draw(mini_preview)
        for nm, (x, y, w, h) in EXISTING_48_MINI.items():
            md.rectangle((x, y, x + w, y + h), outline=(96, 204, 255, 255), width=1)
        for spec in ZONES:
            x, y, w, h = spec['mini_frame']
            md.rectangle((x, y, x + w, y + h), outline=(255, 224, 92, 255), width=1)
        combo.paste(mini_preview, (595, 20))
        combo.save(args.preview_dir / 'classic_maps_balaurea_hover_overlay.png')
        print('OK: wrote visual previews to', args.preview_dir)

    manifest = {
        'stage': str(stage),
        'restored_worlds': RESTORED_WORLD_IDS,
        'zones': [{'key': z['key'], 'label': z['label'], 'frame': z['frame'], 'mini_frame': z['mini_frame']} for z in ZONES],
        'archives': {
            'Data/world/World.pak': world_rep,
            'Textures/ui/ui.pak': tex_rep,
            'Data/ui/ui.pak': ui_preload_rep,
            'Data/ui/game/game.pak': game_ui_rep,
            'L10N/enu/data/data.pak': enu_rep,
            'Data/FlightPath/FlightPath.pak': fp_rep,
        },
        'guards': {
            'game_dll_untouched': True,
            'pub_key_untouched': True,
            'requires_aion_ui_art_index_rebuild': True,
            'requires_aetherfall_ui_manifest_check': True,
        },
    }
    (stage / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n', encoding='utf-8')
    print('OK: manifest written to', stage / 'manifest.json')


if __name__ == '__main__':
    main()
