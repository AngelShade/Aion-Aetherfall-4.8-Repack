"""Restore Windstreams (WIND_PATH .wif/.seq + <wind>) and WindBoxes (<windboxs>) for Classic Maps v8.

Targets original dev client PAKs only (stages offline; never modifies live client, Game.dll, or Pub.key):
  - Data/FlightPath/FlightPath.pak:
      * Re-link Katalam 241..244 to the 4 authentic LDF5a_*_WindPath_001.{seq,wif} files already in 4.8 NA.
      * Extract exact 3D curved tube centerlines from authentic .cgf meshes + brush.lst Matrix34 transforms
        for ALL Tiamaranta (203..217, 15 meshes), Tiamaranta's Eye (218..220, 5 meshes), and Danaria
        (245..246, 268..273, 17 meshes) windpaths.
      * Generate dense terrain-cleared paths for meshless Sarpan 163 (activator-gated) and Tiamaranta
        chasm shafts 164..165.
      * Emit 100% stock-compliant .wif files verified against Game.dll disassembly:
          - minId = max(0, min_i - 1), maxId = max_i on every core <Sector> (Game.dll 0x42eb51/0x42ed04)
          - exact 3x3 closure <Sector> set with column-major neighbor bitmask tested strictly against
            core sectors (Game.dll 0x42ec40..0x42ed60; 2,535/2,535 match on stock 4.8 .wif files)
          - >= 60 points on every windpath (Game.dll 0x42eda8..0x42ee15 requires >= seg*3 + 6 + 41 = 47)
          - stock pitch sign atan2(-dz, dxy), per-mesh Scale width matching real tube radius,
            BasicEntity TrackView .seq, and synced fly_path.xml <start>/<end>.
  - Data/world/World.pak:
      * Populate client_world_ldf4a.xml <windboxs> (6 Winbox* entities from Levels/ldf4a/Level.pak).
      * Populate client_world_ldf4b.xml <windboxs> (12 Particle_windbox01..12 from Levels/ldf4b/Level.pak).
      * Emit CW polygon rings (matching 38/42 stock 4.8 windboxes) while preserving all v6 hotspots,
        v5 clean labels, v4 POIs/cooltimes/WorldId, and v2 zonemap verbatim.
"""
from __future__ import annotations

import argparse
import heapq
import json
import math
import re
import struct
import subprocess
import sys
import xml.etree.ElementTree as ET
import zlib
from collections import defaultdict, deque
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path[:0] = [str(HERE), str(HERE.parent / 'expanded-warehouse')]
from codec import KEYS, binary_xml, encode_binary_xml, read_pak  # noqa: E402
from prepare_classic_maps import parse_pak_raw, replace_pak_entries  # noqa: E402

# Authentic 4.7.5 Katalam windpath files still present inside 4.8 NA FlightPath.pak.
AUTHENTIC_KATALAM_WIFS = {
    '241': ('ldf5a_op_d_windpath_001.seq', 'LDF5a_OP_D_WindPath_001.wif'),
    '242': ('ldf5a_op_l_windpath_001.seq', 'LDF5a_OP_L_WindPath_001.wif'),
    '243': ('ldf5a_e3_windpath_001.seq', 'LDF5a_E3_WindPath_001.wif'),
    '244': ('ldf5a_e8_windpath_001.seq', 'LDF5a_E8_WindPath_001.wif'),
}

WORLD_SIZES = {
    '600020000': ('LDF4a', 'ldf4a', 3072, True),
    '600030000': ('LDF4b', 'ldf4b', 3072, True),
    '600040000': ('Tiamat_Down', 'tiamat_down', 1536, False),
    '600050000': ('LDF5a', 'ldf5a', 3072, True),
    '600060000': ('LDF5b', 'ldf5b', 3072, True),
}

# Verified 1:1 mapping from server windpath group_id -> authentic client .cgf mesh chain(s)
# placed in Levels/<level>/Level.pak::brush.lst (all 37/37 meshes have identity rotation).
WINDPATH_CGF_CHAINS: dict[str, list[str]] = {
    # Tiamaranta (600030000, LDF4b) — Objects/npc/level_object/Mesh_Meshes_010.pak
    '203': ['ldf4b_t1_windpath_001.cgf'],
    '204': ['ldf4b_t1_windpath_002.cgf'],
    '205': ['ldf4b_t2_windpath_001.cgf'],
    '206': ['ldf4b_t2_windpath_002.cgf'],
    '207': ['ldf4b_t3_windpath_001.cgf'],
    '208': ['ldf4b_t3_windpath_002.cgf'],
    '209': ['ldf4b_t4_windpath_001.cgf'],
    '210': ['ldf4b_t4_windpath_002.cgf'],
    '211': ['ldf4b_c1_windpath_001.cgf'],
    '212': ['ldf4b_c2_windpath_001.cgf'],
    '213': ['ldf4b_c2_windpath_002.cgf'],
    '214': ['ldf4b_t2tot4_windpath_001.cgf'],
    '215': ['ldf4b_t4tot2_windpath_001.cgf'],
    '216': ['ldf4b_t3tot4_windpath_001.cgf'],
    '217': ['ldf4b_t4tot3_windpath_001.cgf'],
    # Tiamaranta's Eye (600040000, Tiamat_Down) — Objects/npc/level_object/Mesh_Meshes_010.pak
    '218': ['tdown_windpath_001.cgf'],
    '219': ['tdown_windpath_002.cgf'],
    '220': ['tdown_windpath_003.cgf', 'tdown_windpath_003_1.cgf', 'tdown_windpath_003_2.cgf'],
    # Danaria (600060000, LDF5b) — Levels/common/Mesh_Meshes_{138,148}.pak
    '245': ['ldf5b_windpath_01a.cgf', 'ldf5b_windpath_01b.cgf', 'ldf5b_windpath_01c.cgf', 'ldf5b_windpath_01d.cgf'],
    '246': ['ldf5b_windpath_02a.cgf', 'ldf5b_windpath_02b.cgf', 'ldf5b_windpath_02c.cgf', 'ldf5b_windpath_02d.cgf'],
    '268': ['ldf5b_windpath_03_01.cgf', 'ldf5b_windpath_03_02.cgf'],
    '269': ['ldf5b_windpath_04_01.cgf'],
    '270': ['ldf5b_windpath_05_01.cgf', 'ldf5b_windpath_05_02.cgf'],
    '271': ['ldf5b_windpath_06_01.cgf'],
    '272': ['ldf5b_windpath_07_01.cgf', 'ldf5b_windpath_07_02.cgf'],
    '273': ['ldf5b_windpath_08_01.cgf'],
}

CGF_PAKS_BY_LEVEL = {
    'ldf4b': ['Objects/npc/level_object/Mesh_Meshes_010.pak'],
    'tiamat_down': ['Objects/npc/level_object/Mesh_Meshes_010.pak'],
    'ldf5b': [
        'Levels/common/Mesh_Meshes_138.pak',
        'Levels/common/Mesh_Meshes_148.pak',
    ],
}

# Column-major 3x3 neighbor offsets matching Game.dll 0x42ec40..0x42ed60
# and verified 2,535/2,535 (0 errors) across all stock 4.8 .wif files.
NEIGHBOR_OFFSETS = [
    (-1, -1), (0, -1), (1, -1),
    (-1, 0),           (1, 0),
    (-1, 1),  (0, 1),  (1, 1),
]

# Authentic Sarpan Winbox* entity names mapped deterministically to server WIND_BOX ids 1..6.
SARPAN_WINBOX_ORDER = [
    ('1', 'Winbox4'),
    ('2', 'Winbox5'),
    ('3', 'Winbox6'),
    ('4', 'Winbox7'),
    ('5', 'Winbox8'),
    ('6', 'Winbox_B2'),
]

MIN_WIF_POINTS = 60  # Game.dll 0x42eda8..0x42ee15 hard minimum is 6 + 41 = 47.


def extract_pak_member(pak_path: Path, member_name: str) -> bytes:
    """Read a single member from an Aion PAK even when header paths use backslashes."""
    ver, entries, _ = parse_pak_raw(pak_path)
    table = KEYS[ver - 1]
    tl = member_name.lower()
    for e in entries:
        if e['name'].lower() == tl:
            p = bytearray(e['payload'])
            key_off = (e['comp_sz'] & 31) * 32 if ver == 1 else e['comp_sz'] & 1023
            for i in range(min(32, e['comp_sz'])):
                p[i] ^= table[key_off + i]
            return zlib.decompress(p, -15) if e['method'] == 8 else bytes(p)
    raise KeyError(f'{member_name} not found in {pak_path}')


def load_h32(client: Path, level_dir: str, world_size: int):
    data = extract_pak_member(client / f'Levels/{level_dir}/Level.pak', 'terrain/land_map.h32')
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


def load_brush_windpath_instances(client: Path, level_dir: str) -> dict[str, tuple[float, ...]]:
    """Parse CRY\\x01 brush.lst and return {cgf_basename_lower: Matrix34(12 floats)}."""
    b = extract_pak_member(client / f'Levels/{level_dir}/Level.pak', 'brush.lst')
    assert b[:3] == b'CRY', f'Unexpected brush.lst header in {level_dir}: {b[:4]!r}'
    pos = 3
    _ver1, _ver2, n_mtls = struct.unpack_from('<III', b, pos)
    pos += 12
    for _ in range(n_mtls):
        pos += struct.unpack_from('<I', b, pos)[0]
    n_models = struct.unpack_from('<I', b, pos)[0]
    pos += 4
    wind_models: dict[int, str] = {}
    for i in range(n_models):
        sz = struct.unpack_from('<I', b, pos)[0]
        assert sz == 160, f'Unexpected brush.lst model record size {sz} in {level_dir}'
        path = b[pos + 4:pos + 132].split(b'\x00', 1)[0].decode('ascii', 'replace')
        if 'windpath' in path.lower():
            wind_models[i] = Path(path).name.lower()
        pos += sz
    n_inst = struct.unpack_from('<I', b, pos)[0]
    pos += 4
    stride = (len(b) - pos) // n_inst
    assert (len(b) - pos) % n_inst == 0 and stride == 104, f'Unexpected brush.lst stride {stride} in {level_dir}'
    out: dict[str, tuple[float, ...]] = {}
    for k in range(n_inst):
        ioff = pos + k * stride
        mid = struct.unpack_from('<I', b, ioff + 8)[0]
        if mid in wind_models:
            out[wind_models[mid]] = struct.unpack_from('<12f', b, ioff + 24)
    return out


def parse_cgf_mesh_m(raw: bytes) -> tuple[list[tuple[float, float, float]], list[tuple[int, int, int]]]:
    """Parse CryEngine 0xCCCC0000 v0x744 mesh chunk converting cm -> meters."""
    _ftype, _fver, tbl_off, _ = struct.unpack_from('<4I', raw, 8)
    n_chunks = struct.unpack_from('<I', raw, tbl_off)[0]
    pos = tbl_off + 4
    verts: list[tuple[float, float, float]] = []
    faces: list[tuple[int, int, int]] = []
    for _ in range(n_chunks):
        ctype, cver, coff, _cid = struct.unpack_from('<4I', raw, pos)
        pos += 16
        if ctype == 0xCCCC0000 and cver == 0x744:
            nv, _nt, nf, _ = struct.unpack_from('<4i', raw, coff + 20)
            voff = coff + 36
            for k in range(nv):
                vx, vy, vz = struct.unpack_from('<3f', raw, voff + k * 24)
                verts.append((vx * 0.01, vy * 0.01, vz * 0.01))
            foff = voff + nv * 24
            for k in range(nf):
                v0, v1, v2, _, _ = struct.unpack_from('<5i', raw, foff + k * 20)
                faces.append((v0, v1, v2))
    assert verts and faces, 'CGF contained no v0x744 mesh geometry'
    return verts, faces


def extract_tube_centerline(
    wverts: list[tuple[float, float, float]],
    faces: list[tuple[int, int, int]],
    start_hint: tuple[float, float, float],
    bucket_m: float = 8.0,
) -> tuple[list[tuple[float, float, float]], list[float]]:
    """Extract ordered centerline along a tube mesh via Dijkstra geodesic bucketing from start_hint."""
    key_to_wid: dict[tuple[int, int, int], int] = {}
    wsum: list[list[float]] = []
    wcnt: list[int] = []
    old_to_new: list[int] = []
    for x, y, z in wverts:
        k = (round(x * 20), round(y * 20), round(z * 20))
        wid = key_to_wid.get(k)
        if wid is None:
            wid = len(wsum)
            key_to_wid[k] = wid
            wsum.append([x, y, z])
            wcnt.append(1)
        else:
            wsum[wid][0] += x
            wsum[wid][1] += y
            wsum[wid][2] += z
            wcnt[wid] += 1
        old_to_new.append(wid)
    pts = [(s[0] / c, s[1] / c, s[2] / c) for s, c in zip(wsum, wcnt)]
    adj: list[set[int]] = [set() for _ in range(len(pts))]
    for a, b, c in faces:
        wa, wb, wc = old_to_new[a], old_to_new[b], old_to_new[c]
        if wa == wb or wb == wc or wc == wa:
            continue
        adj[wa].add(wb); adj[wb].add(wa)
        adj[wb].add(wc); adj[wc].add(wb)
        adj[wc].add(wa); adj[wa].add(wc)

    # Keep largest connected component.
    comp_seen: set[int] = set()
    best_comp: set[int] = set()
    for i in range(len(pts)):
        if i in comp_seen or not adj[i]:
            continue
        q = deque([i])
        comp_seen.add(i)
        comp = {i}
        while q:
            u = q.popleft()
            for v in adj[u]:
                if v not in comp_seen:
                    comp_seen.add(v)
                    q.append(v)
                    comp.add(v)
        if len(comp) > len(best_comp):
            best_comp = comp

    s0 = min(best_comp, key=lambda i: math.dist(pts[i], start_hint))
    seeds = [u for u in best_comp if math.dist(pts[u], pts[s0]) <= 8.0]
    dist: dict[int, float] = {s: 0.0 for s in seeds}
    pq: list[tuple[float, int]] = [(0.0, s) for s in seeds]
    heapq.heapify(pq)
    while pq:
        d, u = heapq.heappop(pq)
        if d > dist[u]:
            continue
        pu = pts[u]
        for v in adj[u]:
            nd = d + math.dist(pu, pts[v])
            if nd < dist.get(v, 1e18):
                dist[v] = nd
                heapq.heappush(pq, (nd, v))

    buckets: dict[int, list[tuple[float, float, float]]] = defaultdict(list)
    for u, d in dist.items():
        buckets[int(d // bucket_m)].append(pts[u])
    line: list[tuple[float, float, float]] = []
    rads: list[float] = []
    for b in sorted(buckets):
        vs = buckets[b]
        if len(vs) < 3 and line:
            continue
        cx = sum(v[0] for v in vs) / len(vs)
        cy = sum(v[1] for v in vs) / len(vs)
        cz = sum(v[2] for v in vs) / len(vs)
        rad = sum(math.dist(v, (cx, cy, cz)) for v in vs) / len(vs)
        line.append((cx, cy, cz))
        rads.append(rad)
    assert len(line) >= 2, 'Extracted centerline too short'
    return line, rads


def smooth_and_resample(
    raw_pts: list[tuple[float, float, float]],
    step_m: float,
    min_pts: int = MIN_WIF_POINTS,
) -> list[tuple[float, float, float]]:
    """Deduplicate near-overlapping joints, lightly smooth interior points, and arc-length resample."""
    dedup = [raw_pts[0]]
    for p in raw_pts[1:]:
        if math.dist(p, dedup[-1]) >= 0.5:
            dedup.append(p)
    assert len(dedup) >= 2, 'Polyline collapsed during deduplication'

    sm = list(dedup)
    if len(sm) > 4:
        for _ in range(2):
            nxt = [sm[0]]
            for i in range(1, len(sm) - 1):
                nxt.append((
                    0.25 * sm[i - 1][0] + 0.5 * sm[i][0] + 0.25 * sm[i + 1][0],
                    0.25 * sm[i - 1][1] + 0.5 * sm[i][1] + 0.25 * sm[i + 1][1],
                    0.25 * sm[i - 1][2] + 0.5 * sm[i][2] + 0.25 * sm[i + 1][2],
                ))
            nxt.append(sm[-1])
            sm = nxt

    cum = [0.0]
    for i in range(len(sm) - 1):
        cum.append(cum[-1] + math.dist(sm[i], sm[i + 1]))
    total_len = cum[-1]
    n_steps = max(min_pts - 1, min(1100, int(round(total_len / step_m))))

    out: list[tuple[float, float, float]] = []
    j = 0
    for k in range(n_steps + 1):
        s = total_len * (k / n_steps)
        while j < len(cum) - 2 and cum[j + 1] < s:
            j += 1
        span = max(1e-9, cum[j + 1] - cum[j])
        t = max(0.0, min(1.0, (s - cum[j]) / span))
        a, b = sm[j], sm[j + 1]
        out.append((a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t, a[2] + (b[2] - a[2]) * t))
    return out


def build_sectors(pts: list[tuple[float, float, float]], world_size: int) -> list[dict]:
    """Build exact 3x3-closure <Sector> records with minId/maxId and core-only neighbor bitmask."""
    gw = world_size // 64
    by_cell: dict[tuple[int, int], list[int]] = defaultdict(list)
    for i, (x, y, _z) in enumerate(pts):
        cx = max(0, min(gw - 1, int(x // 64.0)))
        cy = max(0, min(gw - 1, int(y // 64.0)))
        by_cell[(cx, cy)].append(i)

    core_secs = set(by_cell)
    closure: set[tuple[int, int]] = set()
    for cx, cy in core_secs:
        for dx in (-1, 0, 1):
            for dy in (-1, 0, 1):
                nx, ny = cx + dx, cy + dy
                if 0 <= nx < gw and 0 <= ny < gw:
                    closure.add((nx, ny))

    out = []
    for ix, iy in sorted(closure, key=lambda rc: rc[0] * gw + rc[1]):
        mask = 0
        for bit, (dx, dy) in enumerate(NEIGHBOR_OFFSETS):
            if (ix + dx, iy + dy) in core_secs:
                mask |= (1 << bit)
        rec = {'index': ix * gw + iy, 'neighbor': mask}
        if (ix, iy) in by_cell:
            plist = by_cell[(ix, iy)]
            rec['minId'] = max(0, min(plist) - 1)
            rec['maxId'] = max(plist)
        out.append(rec)
    return out


def build_wif_and_seq(
    base_name: str,
    pts: list[tuple[float, float, float]],
    dur: float,
    world_size: int,
    scale_width: float,
) -> tuple[bytes, bytes]:
    assert len(pts) >= MIN_WIF_POINTS, f'{base_name}: {len(pts)} < {MIN_WIF_POINTS} points'
    sectors = build_sectors(pts, world_size)
    zs = [p[2] for p in pts]

    lines = ['<Windinfo>']
    for s in sectors:
        if 'minId' in s:
            lines.append(
                f' <Sector index="{s["index"]}" maxId="{s["maxId"]}" minId="{s["minId"]}" neighbor="{s["neighbor"]}" />'
            )
        else:
            lines.append(f' <Sector index="{s["index"]}" neighbor="{s["neighbor"]}" />')
    lines.append(f' <Height max="{max(zs) + 10.0:.5f}" min="{min(zs) - 10.0:.5f}" />')

    for i, (x, y, z) in enumerate(pts):
        nxt = pts[i + 1] if i + 1 < len(pts) else pts[i]
        prv = pts[i - 1] if i > 0 else pts[i]
        dx, dy, dz = nxt[0] - prv[0], nxt[1] - prv[1], nxt[2] - prv[2]
        dxy = max(1e-6, math.hypot(dx, dy))
        # Stock .wif convention (verified against lf4_windpath_001.wif & LDF5a_OP_D_WindPath_001.wif):
        # descending (dz < 0) gives positive pitch; atan2(-dz, dxy).
        pitch = math.degrees(math.atan2(-dz, dxy)) % 360.0
        yaw = (math.degrees(math.atan2(dy, dx)) + 90.0) % 360.0
        lines.append(f' <Point Ang="{pitch:.5f},0,{yaw:.5f}" Pos="{x:.5f},{y:.5f},{z:.5f}" />')
    lines.append(f' <Scale width="{scale_width:g}" />')
    lines.append('</Windinfo>\r\n')
    wif_bytes = '\r\n'.join(lines).encode('utf-8')

    # Stock BasicEntity TrackView .seq matching LDF5a_OP_D_WindPath_001.seq / DF4_WindPath_001.seq.
    seq_dur = max(2.0, dur)
    sx, sy, sz = pts[0]
    p1 = pts[min(1, len(pts) - 1)]
    yaw0 = math.atan2(p1[1] - sy, p1[0] - sx)
    qz, qw = math.sin(yaw0 / 2.0), math.cos(yaw0 / 2.0)
    stride = max(1, len(pts) // 40)
    key_indices = list(range(0, len(pts), stride))
    if key_indices[-1] != len(pts) - 1:
        key_indices.append(len(pts) - 1)
    k_lines = []
    for ki in key_indices:
        tm = seq_dur * (ki / (len(pts) - 1))
        px, py, pz = pts[ki]
        k_lines.append(f'    <Key ignorePhys="1" time="{tm:.5f}" value="{px:.2f},{py:.2f},{pz:.2f}" />')
    seq_str = (
        f'<Sequence EndTime="{seq_dur:.6f}" Flags="0" Name="{base_name}" StartTime="0" TextFile="" >\r\n'
        f' <Nodes>\r\n'
        f'  <Node GroupName="default" Id="0" Name="Scene" NodeClass="0" Type="2" >\r\n'
        f'   <Track EndTime="{seq_dur:.6f}" Flags="0" ParamId="8" StartTime="0" >\r\n'
        f'    <Key node="Camera_A" time="0" />\r\n'
        f'   </Track>\r\n'
        f'  </Node>\r\n'
        f'  <Node EntityClass="BasicEntity" EntityClassId="4" GroupName="default" Id="1823902540" '
        f'Name="windpath" NodeClass="0" ObjectName="objects\\pc\\lm\\mesh\\lm.cgf" '
        f'Pos="{sx:.2f},{sy:.2f},{sz:.2f}" Rotate="0,0,{qz:.6f},{qw:.6f}" Scale="5,1,1" Type="1" >\r\n'
        f'   <Track EndTime="{seq_dur:.6f}" Flags="0" ParamId="7" StartTime="0" >\r\n'
        f'    <Key fadeTime="0" time="0" />\r\n'
        f'    <Key fadeTime="0" time="0" />\r\n'
        f'   </Track>\r\n'
        f'   <Track Flags="0" ParamId="1" >\r\n'
        + '\r\n'.join(k_lines) + '\r\n'
        f'   </Track>\r\n'
        f'   <Track Flags="0" ParamId="3" >\r\n'
        f'    <Key time="0" value="5,1,1" />\r\n'
        f'    <Key time="{seq_dur:.6f}" value="5,1,1" />\r\n'
        f'   </Track>\r\n'
        f'  </Node>\r\n'
        f' </Nodes>\r\n'
        f'</Sequence>\r\n'
    )
    return wif_bytes, seq_str.encode('utf-8')


def build_terrain_cleared_pts(
    sx: float, sy: float, sz: float,
    ex: float, ey: float, ez: float,
    h_fn,
    step_m: float,
) -> list[tuple[float, float, float]]:
    dist_xy = math.hypot(ex - sx, ey - sy)
    dist3 = math.sqrt((ex - sx) ** 2 + (ey - sy) ** 2 + (ez - sz) ** 2)
    steps = max(MIN_WIF_POINTS - 1, min(900, int(round(dist3 / step_m))))
    raw_pts = []
    for i in range(steps + 1):
        t = i / steps
        x = sx + (ex - sx) * t
        y = sy + (ey - sy) * t
        z_lin = sz + (ez - sz) * t
        if h_fn is not None and dist_xy >= 60.0:
            z = max(z_lin, h_fn(x, y) + (6.0 if 0 < i < steps else 3.0))
        else:
            z = z_lin
        raw_pts.append((x, y, z))
    pts = list(raw_pts)
    if len(pts) > 4:
        for _ in range(3):
            nxt = [pts[0]]
            for i in range(1, len(pts) - 1):
                z_s = 0.25 * pts[i - 1][2] + 0.5 * pts[i][2] + 0.25 * pts[i + 1][2]
                nxt.append((pts[i][0], pts[i][1], max(pts[i][2], z_s)))
            nxt.append(pts[-1])
            pts = nxt
    return pts


def validate_wif_xml(wif_bytes: bytes, world_size: int) -> dict:
    root = ET.fromstring(wif_bytes.decode('utf-8'))
    secs = root.findall('Sector')
    pts = [tuple(map(float, p.get('Pos').split(','))) for p in root.findall('Point')]
    assert len(pts) >= MIN_WIF_POINTS, f'Too few points: {len(pts)}'
    gw = world_size // 64
    by_cell: dict[tuple[int, int], list[int]] = defaultdict(list)
    for i, (x, y, _z) in enumerate(pts):
        by_cell[(max(0, min(gw - 1, int(x // 64.0))), max(0, min(gw - 1, int(y // 64.0))))].append(i)
    core = set(by_cell)
    expected_closure = {
        (cx + dx, cy + dy)
        for cx, cy in core
        for dx in (-1, 0, 1)
        for dy in (-1, 0, 1)
        if 0 <= cx + dx < gw and 0 <= cy + dy < gw
    }
    seen_rc = set()
    mm_cnt = 0
    for s in secs:
        idx = int(s.get('index'))
        r, c = idx // gw, idx % gw
        seen_rc.add((r, c))
        nb = int(s.get('neighbor'))
        expected_nb = sum((1 << b) for b, (dr, dc) in enumerate(NEIGHBOR_OFFSETS) if (r + dr, c + dc) in core)
        assert nb == expected_nb, f'neighbor mismatch at idx={idx}: got {nb}, expected {expected_nb}'
        if (r, c) in core:
            assert s.get('minId') is not None and s.get('maxId') is not None
            mn, mx = int(s.get('minId')), int(s.get('maxId'))
            assert 0 <= mn <= mx < len(pts)
            assert (mx // 3) >= (mn // 3)
            mm_cnt += 1
        else:
            assert s.get('minId') is None and s.get('maxId') is None
    assert seen_rc == expected_closure
    assert mm_cnt == len(core)
    return {'points': len(pts), 'sectors': len(secs), 'core_sectors': mm_cnt}


def populate_windboxes(world_raw: bytes, entries: list[tuple[str, str, float, float, float, float]]) -> tuple[bytes, int]:
    root = binary_xml(world_raw)
    wb_parent = root.find('windboxs')
    if wb_parent is None:
        wb_parent = ET.SubElement(root, 'windboxs')
    wb_parent.clear()
    radius = 8.0
    for wid, wname, wx, wy, wz, uph in entries:
        wb = ET.SubElement(wb_parent, 'windbox')
        ET.SubElement(wb, 'id').text = str(wid)
        ET.SubElement(wb, 'name').text = wname
        ET.SubElement(wb, 'force').text = '14.700000'
        ET.SubElement(wb, 'maxupspeed').text = '0.000000'
        ET.SubElement(wb, 'upheight').text = f'{uph:.6f}'
        ET.SubElement(wb, 'ai_pattern').text = 'false'
        ET.SubElement(wb, 'start_time').text = '0'
        ET.SubElement(wb, 'end_time').text = '0'
        ET.SubElement(wb, 'life_time').text = '0'
        ET.SubElement(wb, 'always_enabled').text = 'true'
        pi = ET.SubElement(wb, 'points_info')
        pts_el = ET.SubElement(pi, 'points')
        # CW winding (-k) matching 38/42 stock 4.8 windboxes.
        poly = []
        for k in range(8):
            ang = -k * (math.tau / 8.0)
            px = wx + math.cos(ang) * radius
            py = wy + math.sin(ang) * radius
            poly.append((px, py))
            d = ET.SubElement(pts_el, 'data')
            ET.SubElement(d, 'x').text = f'{px:.6f}'
            ET.SubElement(d, 'y').text = f'{py:.6f}'
        area2 = sum(poly[i][0] * poly[(i + 1) % 8][1] - poly[(i + 1) % 8][0] * poly[i][1] for i in range(8))
        assert area2 < 0, f'{wname} expected CW polygon, got area2={area2}'
        ET.SubElement(pi, 'bottom').text = f'{wz - 5.0:.6f}'
        ET.SubElement(pi, 'top').text = f'{wz + uph * 0.5:.6f}'
    return encode_binary_xml(root), len(entries)


def _set_vec3(parent: ET.Element, tag: str, x: float, y: float, z: float, world: str) -> None:
    el = parent.find(tag)
    if el is None:
        el = ET.SubElement(parent, tag)
    for k, v in (('x', f'{x:.2f}'), ('y', f'{y:.2f}'), ('z', f'{z:.2f}'), ('world', world)):
        c = el.find(k)
        if c is None:
            c = ET.SubElement(el, k)
        c.text = v


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--client', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--repo', type=Path, default=HERE.parents[1])
    parser.add_argument('--flypath-commit', default='72e0fcadab')
    args = parser.parse_args()

    client, repo, stage = args.client, args.repo, args.output
    stage.mkdir(parents=True, exist_ok=True)

    # Load server windstreams.xml WIND_PATH & WIND_BOX IDs (600020000..600060000).
    ws_root = ET.parse(repo / 'game-server/data/static_data/windstreams/windstreams.xml').getroot()
    windpath_rows: dict[str, tuple[str, str]] = {}
    windbox_ids: dict[str, list[str]] = {}
    for ws in ws_root.findall('windstream'):
        mid = ws.get('mapid')
        if mid not in WORLD_SIZES:
            continue
        for loc in ws.findall('locations/location'):
            if loc.get('fly_path') == 'WIND_PATH':
                windpath_rows[loc.get('id')] = (mid, loc.get('state') or '1')
            elif loc.get('fly_path') == 'WIND_BOX':
                windbox_ids.setdefault(mid, []).append(loc.get('id'))

    # Load exact endpoints/durations from git flypath_template.xml.
    fp_git_raw = subprocess.check_output(
        ['git', '-C', str(repo), 'show', f'{args.flypath_commit}:game-server/data/static_data/flypath_template.xml'],
        stderr=subprocess.DEVNULL,
    )
    fp_git = {el.get('id'): dict(el.attrib) for el in ET.fromstring(fp_git_raw).findall('flypath_location')}

    # Load heightmaps for meshless outdoor paths (Sarpan 163).
    hmaps = {mid: load_h32(client, ldir, wsize) for mid, (_wn, ldir, wsize, uh) in WORLD_SIZES.items() if uh}

    # Preload brush.lst transforms & CGF archives once per level.
    brush_by_level = {ldir: load_brush_windpath_instances(client, ldir) for ldir in CGF_PAKS_BY_LEVEL}
    cgf_cache: dict[tuple[str, str], tuple[list[tuple[float, float, float]], list[tuple[int, int, int]]]] = {}
    for ldir, rel_paks in CGF_PAKS_BY_LEVEL.items():
        for rel_pak in rel_paks:
            with read_pak(client / rel_pak) as z:
                for n in z.namelist():
                    if n.lower().endswith('.cgf') and 'windpath' in n.lower():
                        bn = Path(n).name.lower()
                        if bn in brush_by_level[ldir] and (ldir, bn) not in cgf_cache:
                            cgf_cache[(ldir, bn)] = parse_cgf_mesh_m(z.read(n))

    # 1. Data/FlightPath/FlightPath.pak
    fp_src = client / 'Data/FlightPath/FlightPath.pak'
    fp_replacements: dict[str, bytes] = {}
    relinked = []
    generated = []
    with read_pak(fp_src) as z:
        fp_names_lower = {n.lower(): n for n in z.namelist()}
        fp_root = binary_xml(z.read('fly_path.xml'))
        al_root = binary_xml(z.read('client_airline.xml'))
        airline_fpgs = {
            d.findtext('flight_path_group_id')
            for el in al_root
            for d in el.findall('airline_list/data')
            if (d.findtext('flight_path_group_id') or '0') != '0'
        }
        overlap = set(windpath_rows) & airline_fpgs
        assert not overlap, f'WIND_PATH IDs referenced by client_airline.xml: {sorted(overlap)}'

        pg_by_id = {pg.findtext('group_id'): pg for pg in fp_root}
        for gid in sorted(windpath_rows, key=int):
            mid, state = windpath_rows[gid]
            wname, ldir, wsize, _uh = WORLD_SIZES[mid]
            pg = pg_by_id.get(gid)
            assert pg is not None, f'Missing group_id={gid} in fly_path.xml'

            if gid in AUTHENTIC_KATALAM_WIFS:
                seq_fn, wif_fn = AUTHENTIC_KATALAM_WIFS[gid]
                assert seq_fn.lower() in fp_names_lower, f'Missing authentic {seq_fn}'
                assert wif_fn.lower() in fp_names_lower, f'Missing authentic {wif_fn}'
                relinked.append({'id': gid, 'world': wname, 'seq': seq_fn, 'wif': wif_fn, 'state': state})
            else:
                r = fp_git[gid]
                sx, sy, sz = float(r['sx']), float(r['sy']), float(r['sz'])
                ex, ey, ez = float(r['ex']), float(r['ey']), float(r['ez'])
                dur = float(r.get('time', '30'))
                base = f'af_{ldir}_windpath_{gid}'
                seq_fn = f'{base}.seq'
                wif_fn = f'{base}.wif'

                if gid in WINDPATH_CGF_CHAINS:
                    meshes = WINDPATH_CGF_CHAINS[gid]
                    hint = (sx, sy, sz)
                    chain_pts: list[tuple[float, float, float]] = []
                    all_rads: list[float] = []
                    all_wverts_sample: list[tuple[float, float, float]] = []
                    for mesh_fn in meshes:
                        m = brush_by_level[ldir][mesh_fn]
                        verts, faces = cgf_cache[(ldir, mesh_fn)]
                        wverts = [
                            (
                                m[0] * x + m[1] * y + m[2] * zc + m[3],
                                m[4] * x + m[5] * y + m[6] * zc + m[7],
                                m[8] * x + m[9] * y + m[10] * zc + m[11],
                            )
                            for x, y, zc in verts
                        ]
                        seg, rads = extract_tube_centerline(wverts, faces, hint, bucket_m=8.0)
                        chain_pts.extend(seg)
                        all_rads.extend(rads)
                        all_wverts_sample.extend(wverts[::25])
                        hint = seg[-1]
                    pts = smooth_and_resample(chain_pts, step_m=2.5, min_pts=MIN_WIF_POINTS)
                    avg_rad = sum(all_rads) / len(all_rads)
                    scale_width = 6.0 if avg_rad > 4.5 else 5.0
                    source = 'cgf:' + '+'.join(meshes)
                    # Measure sampled tube surface distance to final centerline for regression proof.
                    surfs = [min(math.dist(v, p) for p in pts) for v in all_wverts_sample]
                    fit_mean = round(sum(surfs) / len(surfs), 2)
                    fit_max = round(max(surfs), 2)
                    start_err = round(math.dist(pts[0], (sx, sy, sz)), 2)
                    end_err = round(math.dist(pts[-1], (ex, ey, ez)), 2)
                else:
                    # Sarpan 163 (no brush.lst mesh) and Tiamaranta chasm vertical shafts 164..165.
                    dist_xy = math.hypot(ex - sx, ey - sy)
                    step_m = 1.5 if dist_xy < 60.0 else 2.5
                    pts = build_terrain_cleared_pts(sx, sy, sz, ex, ey, ez, hmaps.get(mid), step_m=step_m)
                    avg_rad = 5.0
                    scale_width = 5.0
                    source = 'endpoints+h32'
                    fit_mean = None
                    fit_max = None
                    start_err = round(math.dist(pts[0], (sx, sy, sz)), 2)
                    end_err = round(math.dist(pts[-1], (ex, ey, ez)), 2)

                wif_bytes, seq_bytes = build_wif_and_seq(base, pts, dur, wsize, scale_width)
                ET.fromstring(seq_bytes.decode('utf-8'))
                val = validate_wif_xml(wif_bytes, wsize)
                fp_replacements[wif_fn] = wif_bytes
                fp_replacements[seq_fn] = seq_bytes

                # Sync fly_path.xml <start>/<end> to the exact .wif centerline endpoints.
                _set_vec3(pg, 'start', pts[0][0], pts[0][1], pts[0][2], wname)
                _set_vec3(pg, 'end', pts[-1][0], pts[-1][1], pts[-1][2], wname)

                total_len = sum(math.dist(pts[i], pts[i + 1]) for i in range(len(pts) - 1))
                generated.append({
                    'id': gid,
                    'world': wname,
                    'seq': seq_fn,
                    'wif': wif_fn,
                    'source': source,
                    'state': state,
                    'length_m': round(total_len, 1),
                    'avg_tube_rad_m': round(avg_rad, 2),
                    'scale_width': scale_width,
                    'fit_mean_m': fit_mean,
                    'fit_max_m': fit_max,
                    'start_err_m': start_err,
                    'end_err_m': end_err,
                    **val,
                })

            # Rewrite <path_group> to match stock gid=160 schema (with <wind><id>1</id><file>*.wif</file></wind>).
            path_el = pg.find('path')
            if path_el is None:
                path_el = ET.SubElement(pg, 'path')
                ET.SubElement(path_el, 'id').text = '1'
                ET.SubElement(path_el, 'file').text = seq_fn
            else:
                f_el = path_el.find('file')
                if f_el is None:
                    f_el = ET.SubElement(path_el, 'file')
                f_el.text = seq_fn

            wind_el = pg.find('wind')
            if wind_el is None:
                wind_el = ET.Element('wind')
                ET.SubElement(wind_el, 'id').text = '1'
                ET.SubElement(wind_el, 'file').text = wif_fn
                p_idx = list(pg).index(path_el)
                pg.insert(p_idx + 1, wind_el)
            else:
                if wind_el.find('id') is None:
                    ET.SubElement(wind_el, 'id')
                wind_el.find('id').text = '1'
                wf_el = wind_el.find('file')
                if wf_el is None:
                    wf_el = ET.SubElement(wind_el, 'file')
                wf_el.text = wif_fn

        fp_replacements['fly_path.xml'] = encode_binary_xml(fp_root)

    fp_rep = replace_pak_entries(fp_src, stage / 'Data/FlightPath/FlightPath.pak', fp_replacements)
    print(f'OK: staged FlightPath.pak (relinked={len(relinked)}, generated={len(generated)})', fp_rep)
    for g in generated:
        print(
            f'  gid={g["id"]:>3s} {g["world"]:11s} {g["source"]:32s} pts={g["points"]:4d} '
            f'len={g["length_m"]:6.1f}m sec={g["core_sectors"]:2d}/{g["sectors"]:3d} '
            f'rad={g["avg_tube_rad_m"]:.2f} w={g["scale_width"]:g} fit={g["fit_mean_m"]}/{g["fit_max_m"]} '
            f's_err={g["start_err_m"]} e_err={g["end_err_m"]}'
        )

    # 2. Data/world/World.pak (<windboxs> for Sarpan 1..6 and Tiamaranta 1..12, CW rings)
    sarpan_entries = []
    m4a = ET.fromstring(extract_pak_member(client / 'Levels/ldf4a/Level.pak', 'mission_mission0.xml').decode('utf-8', 'ignore'))
    by_name = {el.get('Name'): el.get('Pos') for el in m4a.iter() if el.get('Name') and el.get('Pos')}
    for wid, ename in SARPAN_WINBOX_ORDER:
        assert ename in by_name, f'Missing {ename} in Levels/ldf4a/Level.pak'
        wx, wy, wz = map(float, by_name[ename].split(','))
        sarpan_entries.append((wid, f'LDF4a_WindBox_{wid}', wx, wy, wz, 90.0))
    assert sorted(windbox_ids['600020000'], key=int) == [e[0] for e in sarpan_entries]

    tiam_entries = []
    m4b = ET.fromstring(extract_pak_member(client / 'Levels/ldf4b/Level.pak', 'mission_mission0.xml').decode('utf-8', 'ignore'))
    for el in m4b.iter():
        nm = el.get('Name') or ''
        m = re.fullmatch(r'Particle_windbox0?(\d+)', nm, re.I)
        if m and el.get('Pos'):
            wx, wy, wz = map(float, el.get('Pos').split(','))
            tiam_entries.append((str(int(m.group(1))), f'LDF4b_WindBox_{int(m.group(1)):02d}', wx, wy, wz, 110.0))
    tiam_entries.sort(key=lambda t: int(t[0]))
    assert sorted(windbox_ids['600030000'], key=int) == [e[0] for e in tiam_entries]

    world_src = client / 'Data/world/World.pak'
    world_replacements = {}
    with read_pak(world_src) as wz:
        wlow = {n.lower(): n for n in wz.namelist()}
        new_4a, n4a = populate_windboxes(wz.read(wlow['client_world_ldf4a.xml']), sarpan_entries)
        new_4b, n4b = populate_windboxes(wz.read(wlow['client_world_ldf4b.xml']), tiam_entries)
        world_replacements[wlow['client_world_ldf4a.xml']] = new_4a
        world_replacements[wlow['client_world_ldf4b.xml']] = new_4b
    world_rep = replace_pak_entries(world_src, stage / 'Data/world/World.pak', world_replacements)
    print(f'OK: staged World.pak (ldf4a windboxs={n4a} CW, ldf4b windboxs={n4b} CW)', world_rep)

    manifest = {
        'stage': str(stage),
        'mode': 'windstreams-v8-cgf-centerlines',
        'relinked_authentic_katalam': relinked,
        'generated_windpaths': generated,
        'windboxes': {
            'ldf4a': [{'id': e[0], 'name': e[1], 'x': e[2], 'y': e[3], 'z': e[4], 'upheight': e[5], 'winding': 'CW'} for e in sarpan_entries],
            'ldf4b': [{'id': e[0], 'name': e[1], 'x': e[2], 'y': e[3], 'z': e[4], 'upheight': e[5], 'winding': 'CW'} for e in tiam_entries],
        },
        'archives': {
            'Data/FlightPath/FlightPath.pak': fp_rep,
            'Data/world/World.pak': world_rep,
        },
        'guards': {
            'game_dll_untouched': True,
            'pub_key_untouched': True,
            'l10n_untouched': True,
            'textures_untouched': True,
            'usa_world_untouched': True,
            'client_airline_untouched': True,
            'client_airports_untouched': True,
        },
    }
    (stage / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n', encoding='utf-8')
    print('OK: manifest written to', stage / 'manifest.json')


if __name__ == '__main__':
    main()
