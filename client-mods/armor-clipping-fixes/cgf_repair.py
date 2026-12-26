"""CryEngine 1 (NCAion) .cgf/.caf parser, exact LBS simulator, lossless writer, and armor clipping repairs.

Repairs female armor clipping on:
  1. Courageous / Durable Courageous Greaves (PL_V001_Leg):
     lfpl_v001_leg*.cgf and dfpl_v001_leg*.cgf (LOD0, LOD1, LOD2)
  2. [Event] Dynasty Heavy Armor (CL_Cash_L2HeavyArmor01_body):
     lfcl_cash_l2heavyarmor01_body*.cgf and dfcl_cash_l2heavyarmor01_body*.cgf (LOD0, LOD1, LOD2)
"""
from __future__ import annotations

from collections import defaultdict, deque
import math
from pathlib import Path
from runpy import run_path
import struct
import numpy as np

CODEC_PATH = Path(__file__).resolve().parents[1] / "expanded-warehouse" / "codec.py"
_CODEC = run_path(str(CODEC_PATH))
read_pak = _CODEC["read_pak"]
encode_pak = _CODEC["encode_pak"]

JOBS = (
    ("courageous", "lf", "objects/pc/lf/mesh/Mesh_Meshes_028.pak", "lfpl_v001_leg.cgf"),
    ("courageous", "lf", "objects/pc/lf/mesh/Mesh_Meshes_028.pak", "lfpl_v001_leg_lod1.cgf"),
    ("courageous", "lf", "objects/pc/lf/mesh/Mesh_Meshes_028.pak", "lfpl_v001_leg_lod2.cgf"),
    ("courageous", "df", "objects/pc/df/mesh/Mesh_Meshes_028.pak", "dfpl_v001_leg.cgf"),
    ("courageous", "df", "objects/pc/df/mesh/Mesh_Meshes_028.pak", "dfpl_v001_leg_lod1.cgf"),
    ("courageous", "df", "objects/pc/df/mesh/Mesh_Meshes_028.pak", "dfpl_v001_leg_lod2.cgf"),
    ("dynasty", "lf", "objects/pc/lf/mesh/Mesh_Meshes_030.pak", "lfcl_cash_l2heavyarmor01_body.cgf"),
    ("dynasty", "lf", "objects/pc/lf/mesh/Mesh_Meshes_030.pak", "lfcl_cash_l2heavyarmor01_body_lod1.cgf"),
    ("dynasty", "lf", "objects/pc/lf/mesh/Mesh_Meshes_030.pak", "lfcl_cash_l2heavyarmor01_body_lod2.cgf"),
    ("dynasty", "df", "objects/pc/df/mesh/Mesh_Meshes_030.pak", "dfcl_cash_l2heavyarmor01_body.cgf"),
    ("dynasty", "df", "objects/pc/df/mesh/Mesh_Meshes_030.pak", "dfcl_cash_l2heavyarmor01_body_lod1.cgf"),
    ("dynasty", "df", "objects/pc/df/mesh/Mesh_Meshes_030.pak", "dfcl_cash_l2heavyarmor01_body_lod2.cgf"),
)


def parse_cgf(data: bytes) -> dict:
    if data[:6] != b"NCAion":
        raise ValueError("Not an NCAion .cgf binary")
    table_off = struct.unpack_from("<I", data, 16)[0]
    count = struct.unpack_from("<I", data, table_off)[0]
    entries = [struct.unpack_from("<IIII", data, table_off + 4 + i * 16) for i in range(count)]
    offsets = sorted(set([e[2] for e in entries] + [table_off, len(data)]))
    off_next = {offsets[i]: offsets[i + 1] for i in range(len(offsets) - 1)}

    bone_names: list[str] = []
    bone_init_pos: list[np.ndarray] = []
    bone_entities: dict[int, tuple[int, int]] = {}
    mesh = None
    node_tm = None

    for ctype, cver, coff, cid in entries:
        clen = off_next.get(coff, len(data)) - coff
        if ctype == 0xCCCC0005:  # BoneNameList
            if struct.unpack_from("<I", data, coff)[0] == 0xCCCC0005:
                n_bones = struct.unpack_from("<I", data, coff + 16)[0]
                sdata = data[coff + 20 : coff + clen]
            else:
                n_bones = struct.unpack_from("<I", data, coff)[0]
                sdata = data[coff + 4 : coff + clen]
            bone_names = [s.decode("latin1", errors="replace") for s in sdata.split(b"\x00") if s][:n_bones]
        elif ctype == 0xCCCC0012:  # BoneInitialPos
            _, n_bones = struct.unpack_from("<II", data, coff)
            for i in range(n_bones):
                m = struct.unpack_from("<12f", data, coff + 8 + i * 48)
                M = np.eye(4, dtype=np.float64)
                M[0, :3] = m[0:3]
                M[1, :3] = m[3:6]
                M[2, :3] = m[6:9]
                M[3, :3] = m[9:12]
                bone_init_pos.append(M)
        elif ctype == 0xCCCC0003:  # BoneAnim
            off = coff + (16 if struct.unpack_from("<I", data, coff)[0] == 0xCCCC0003 else 0)
            n_bones = struct.unpack_from("<I", data, off)[0]
            rec_size = (coff + clen - (off + 4)) // max(1, n_bones)
            for i in range(n_bones):
                boff = off + 4 + i * rec_size
                bid, pid, _, ctrl_id = struct.unpack_from("<iiiI", data, boff)
                bone_entities[bid] = (pid, ctrl_id)
        elif ctype == 0xCCCC000B and node_tm is None:  # Node 0x823
            tm = struct.unpack_from("<16f", data, coff + 100)
            node_tm = np.array(tm, dtype=np.float64).reshape(4, 4)
        elif ctype == 0xCCCC0000:  # Mesh 0x744
            has_bone, _, _ = struct.unpack_from("<BBH", data, coff + 16)
            n_verts, n_tverts, n_faces, _ = struct.unpack_from("<IIII", data, coff + 20)
            p = coff + 36
            raw_v = np.frombuffer(data, dtype="<f4", count=n_verts * 6, offset=p).reshape(n_verts, 6)
            p += n_verts * 24
            verts = raw_v[:, :3].astype(np.float64).copy()
            norms = raw_v[:, 3:6].astype(np.float64).copy()
            faces_raw = np.frombuffer(data, dtype="<u4", count=n_faces * 5, offset=p).reshape(n_faces, 5)
            p += n_faces * 20
            uvs = np.frombuffer(data, dtype="<f4", count=n_tverts * 2, offset=p).reshape(n_tverts, 2).astype(np.float64).copy()
            p += n_tverts * 8
            uv_faces = (
                np.frombuffer(data, dtype="<u4", count=n_faces * 3, offset=p).reshape(n_faces, 3).copy()
                if n_tverts
                else np.zeros((0, 3), dtype=np.uint32)
            )
            p += (n_faces * 12) if n_tverts else 0
            links_offset = p
            links = []
            if has_bone:
                for _ in range(n_verts):
                    nl = struct.unpack_from("<I", data, p)[0]
                    p += 4
                    vl = []
                    for _ in range(nl):
                        bid, ox, oy, oz, w = struct.unpack_from("<Iffff", data, p)
                        p += 20
                        vl.append((bid, np.array([ox, oy, oz], dtype=np.float64), w))
                    links.append(vl)
                if p != coff + clen:
                    raise ValueError(f"Unexpected trailing bytes after BoneLinks: {(coff + clen) - p}")
            mesh = {
                "verts": verts,
                "norms": norms,
                "faces": faces_raw[:, :3].copy(),
                "mat_ids": faces_raw[:, 3].copy(),
                "sm_groups": faces_raw[:, 4].copy(),
                "uvs": uvs,
                "uv_faces": uv_faces,
                "links": links,
                "has_bone": has_bone,
                "coff": coff,
                "clen": clen,
                "links_offset": links_offset,
            }
    return {
        "bone_names": bone_names,
        "bone_init_pos": bone_init_pos,
        "bone_entities": bone_entities,
        "mesh": mesh,
        "node_tm": node_tm,
        "entries": entries,
    }


def parse_caf(data: bytes) -> dict:
    table_off = struct.unpack_from("<I", data, 16)[0]
    count = struct.unpack_from("<I", data, table_off)[0]
    entries = [struct.unpack_from("<IIII", data, table_off + 4 + i * 16) for i in range(count)]
    tracks = {}
    tpf = 160
    rstart, rend = 0, 0
    for ctype, cver, coff, _ in entries:
        if ctype == 0xCCCC000E:
            _, tpf = struct.unpack_from("<fi", data, coff + 16)
            rstart, rend = struct.unpack_from("<ii", data, coff + 56)
        elif ctype == 0xCCCC000D and cver == 0x0829:
            nkeys, ctrl_id = struct.unpack_from("<II", data, coff)
            keys = []
            for k in range(nkeys):
                t, px, py, pz, qx, qy, qz, qw = struct.unpack_from("<ifffffff", data, coff + 8 + k * 32)
                keys.append((t, np.array([px, py, pz], dtype=np.float64), np.array([qx, qy, qz, qw], dtype=np.float64)))
            tracks[ctrl_id] = keys
    return {"tracks": tracks, "tpf": tpf, "start": rstart, "end": rend}


def _quat_to_rot_row_conj(q: np.ndarray) -> np.ndarray:
    x, y, z, w = -float(q[0]), -float(q[1]), -float(q[2]), float(q[3])
    n = math.sqrt(x * x + y * y + z * z + w * w)
    if n > 0:
        x, y, z, w = x / n, y / n, z / n, w / n
    R_col = np.array(
        [
            [1 - 2 * (y * y + z * z), 2 * (x * y - z * w), 2 * (x * z + y * w)],
            [2 * (x * y + z * w), 1 - 2 * (x * x + z * z), 2 * (y * z - x * w)],
            [2 * (x * z - y * w), 2 * (y * z + x * w), 1 - 2 * (x * x + y * y)],
        ],
        dtype=np.float64,
    )
    return R_col.T


def eval_pose_matrices(cgf: dict, caf: dict, frame_idx: int) -> list[np.ndarray]:
    n = len(cgf["bone_names"])
    init = cgf["bone_init_pos"]
    ents = cgf["bone_entities"]
    tracks = caf["tracks"]
    world: list[np.ndarray | None] = [None] * n

    def get_world(bid: int) -> np.ndarray:
        if world[bid] is not None:
            return world[bid]
        pid, ctrl_id = ents.get(bid, (-1, 0))
        if ctrl_id in tracks and tracks[ctrl_id]:
            keys = tracks[ctrl_id]
            _, pos, quat = keys[min(frame_idx, len(keys) - 1)]
            L = np.eye(4, dtype=np.float64)
            L[:3, :3] = _quat_to_rot_row_conj(quat)
            L[3, :3] = pos
        else:
            L = init[bid] @ np.linalg.inv(init[pid]) if 0 <= pid < n else init[bid].copy()
        W = (L @ get_world(pid)) if 0 <= pid < n else L
        world[bid] = W
        return W

    for i in range(n):
        get_world(i)
    return world


def skin_mesh(cgf: dict, bone_mats: list[np.ndarray]) -> np.ndarray:
    links = cgf["mesh"]["links"]
    out = np.zeros((len(links), 3), dtype=np.float64)
    for vi, vl in enumerate(links):
        p = np.zeros(3, dtype=np.float64)
        for bid, off, w in vl:
            M = bone_mats[bid]
            p += w * (off @ M[:3, :3] + M[3, :3])
        out[vi] = p
    return out


def _read_pak_member(client: Path, pak_rel: str, member: str) -> bytes:
    with read_pak(client / pak_rel) as z:
        actual = next((n for n in z.namelist() if n.lower() == member.lower()), None)
        if actual is None:
            raise FileNotFoundError(f"{pak_rel}::{member}")
        return z.read(actual)


def build_pose_suite(client: Path, race: str) -> tuple[dict, list[tuple[str, list[np.ndarray]]]]:
    if race == "lf":
        skel = parse_cgf(_read_pak_member(client, "objects/pc/lf/mesh/Mesh_Meshes_000.pak", "lf.cgf"))
        caf_specs = (
            ("walk", "objects/pc/lf/animation/Animation_Animations_004.pak", "lf_nwalk_001_loop.caf"),
            ("run", "objects/pc/lf/animation/Animation_Animations_003.pak", "lf_nrun_001_loop.caf"),
            ("pole", "objects/pc/lf/animation/Animation_Animations_002.pak", "lf_crun_polearm_001_loop.caf"),
            ("2h", "objects/pc/lf/animation/Animation_Animations_002.pak", "lf_crun_2hand_001_loop.caf"),
            ("runb", "objects/pc/lf/animation/Animation_Animations_002.pak", "lf_crunb_polearm_001_loop.caf"),
        )
    else:
        skel = parse_cgf(_read_pak_member(client, "objects/pc/df/mesh/Mesh_Meshes_000.pak", "df.cgf"))
        caf_specs = (
            ("run", "objects/pc/df/animation/Animation_Animations_000.pak", "df_nrun_001_loop.caf"),
            ("pole", "objects/pc/df/animation/Animation_Animations_000.pak", "df_crun_polearm_001_loop.caf"),
            ("2h", "objects/pc/df/animation/Animation_Animations_000.pak", "df_crun_2hand_001_loop.caf"),
            ("walk", "objects/pc/lf/animation/Animation_Animations_004.pak", "lf_nwalk_001_loop.caf"),
        )

    poses: list[tuple[str, list[np.ndarray]]] = [("rest", skel["bone_init_pos"])]
    for name, pak, mem in caf_specs:
        caf = parse_caf(_read_pak_member(client, pak, mem))
        nfr = caf["end"] - caf["start"] + 1
        step = 2 if nfr > 16 else 1
        for f in range(0, nfr, step):
            poses.append((f"{name}_f{f}", eval_pose_matrices(skel, caf, f)))

    # Add synthetic thigh-slider thickness stress pose on peak stride
    _, peak_W = poses[len(poses) // 3]
    bn = skel["bone_names"]
    stress_W = [M.copy() for M in peak_W]
    for bname in ("Bip01 L Thigh", "Bip01 R Thigh"):
        idx = bn.index(bname)
        stress_W[idx] = np.diag([1.0, 1.08, 1.08, 1.0]) @ stress_W[idx]
    poses.append(("slider_stress", stress_W))
    return skel, poses


def get_comps(cgf: dict) -> list[list[int]]:
    faces = cgf["mesh"]["faces"]
    n = len(cgf["mesh"]["verts"])
    adj: list[list[int]] = [[] for _ in range(n)]
    for a, b, c in faces:
        adj[a].extend((b, c))
        adj[b].extend((a, c))
        adj[c].extend((a, b))
    seen = [False] * n
    comps = []
    for i in range(n):
        if seen[i]:
            continue
        q = deque([i])
        seen[i] = True
        comp = []
        while q:
            u = q.popleft()
            comp.append(u)
            for nb in adj[u]:
                if not seen[nb]:
                    seen[nb] = True
                    q.append(nb)
        comps.append(comp)
    comps.sort(key=len, reverse=True)
    return comps


def comp_facing(verts: np.ndarray, faces: np.ndarray, comp: list[int]) -> float:
    cs = set(comp)
    dots = []
    for a, b, c in faces:
        if a in cs:
            p0, p1, p2 = verts[a], verts[b], verts[c]
            n = np.cross(p1 - p0, p2 - p0)
            nl = np.linalg.norm(n)
            if nl > 1e-8:
                cen = (p0 + p1 + p2) / 3.0
                rad = np.array([cen[0], cen[1], 0.0])
                rl = np.linalg.norm(rad)
                if rl > 1e-4:
                    dots.append(np.dot(n / nl, rad / rl))
    return float(np.mean(dots)) if dots else 0.0


def comp_uv_box(cgf: dict, comp: list[int]) -> tuple[float, float, float, float]:
    cs = set(comp)
    uvs = cgf["mesh"]["uvs"]
    uvf = cgf["mesh"]["uv_faces"]
    us, vs = [], []
    for fi, (a, _, _) in enumerate(cgf["mesh"]["faces"]):
        if a in cs:
            for ti in uvf[fi]:
                us.append(uvs[ti][0])
                vs.append(uvs[ti][1])
    if not us:
        return (0.0, 0.0, 0.0, 0.0)
    return (float(min(us)), float(max(us)), float(min(vs)), float(max(vs)))


def comp_faces_local(all_faces: np.ndarray, comp: list[int]) -> np.ndarray:
    s = set(comp)
    remap = {v: i for i, v in enumerate(comp)}
    return np.array(
        [(remap[a], remap[b], remap[c]) for a, b, c in all_faces if a in s and b in s and c in s],
        dtype=np.int32,
    )


def comp_adj_local(comp: list[int], local_faces: np.ndarray) -> list[list[int]]:
    adj = [set() for _ in range(len(comp))]
    for a, b, c in local_faces:
        adj[a].add(b); adj[a].add(c)
        adj[b].add(a); adj[b].add(c)
        adj[c].add(a); adj[c].add(b)
    return [sorted(s) for s in adj]


def compute_vertex_normals(verts: np.ndarray, faces: np.ndarray) -> np.ndarray:
    vn = np.zeros_like(verts, dtype=np.float64)
    p0 = verts[faces[:, 0]]
    p1 = verts[faces[:, 1]]
    p2 = verts[faces[:, 2]]
    fn = np.cross(p1 - p0, p2 - p0)
    for k in range(3):
        np.add.at(vn, faces[:, k], fn)
    lens = np.linalg.norm(vn, axis=1, keepdims=True)
    bad = lens[:, 0] < 1e-10
    vn = vn / np.maximum(lens, 1e-12)
    if np.any(bad):
        vn[bad] = np.array([0.0, 0.0, 1.0])
    return vn


def boundary_edge_verts_and_mask(faces_loc: np.ndarray):
    edge_cnt: dict[tuple[int, int], int] = defaultdict(int)
    for a, b, c in faces_loc:
        for u, v in ((a, b), (b, c), (c, a)):
            k = (min(int(u), int(v)), max(int(u), int(v)))
            edge_cnt[k] += 1
    b_edges = {k for k, cnt in edge_cnt.items() if cnt == 1}
    b_verts = {v for e in b_edges for v in e}
    return b_edges, b_verts


def closest_point_on_triangles(pts: np.ndarray, surf_v: np.ndarray, surf_f: np.ndarray, b_edges=None, b_verts=None):
    A = surf_v[surf_f[:, 0]]
    B = surf_v[surf_f[:, 1]]
    C = surf_v[surf_f[:, 2]]
    raw_fn = np.cross(B - A, C - A)
    fn = raw_fn / np.maximum(np.linalg.norm(raw_fn, axis=1, keepdims=True), 1e-12)
    vn = compute_vertex_normals(surf_v, surf_f)
    vn0, vn1, vn2 = vn[surf_f[:, 0]], vn[surf_f[:, 1]], vn[surf_f[:, 2]]
    ab = B - A
    ac = C - A

    P = pts[:, None, :]
    ap = P - A[None, :, :]
    bp = P - B[None, :, :]
    cp = P - C[None, :, :]

    d1 = np.einsum("tk,ntk->nt", ab, ap)
    d2 = np.einsum("tk,ntk->nt", ac, ap)
    d3 = np.einsum("tk,ntk->nt", ab, bp)
    d4 = np.einsum("tk,ntk->nt", ac, bp)
    d5 = np.einsum("tk,ntk->nt", ab, cp)
    d6 = np.einsum("tk,ntk->nt", ac, cp)

    vc = d1 * d4 - d3 * d2
    vb = d5 * d2 - d1 * d6
    va = d3 * d6 - d5 * d4

    denom = np.maximum(va + vb + vc, 1e-12)
    v_b = vb / denom
    w_b = vc / denom
    u_b = 1.0 - v_b - w_b

    m_a = (d1 <= 0) & (d2 <= 0)
    m_b = (d3 >= 0) & (d4 <= d3) & (~m_a)
    m_c = (d6 >= 0) & (d5 <= d6) & (~m_a) & (~m_b)
    m_ab = (vc <= 0) & (d1 >= 0) & (d3 <= 0) & (~m_a) & (~m_b) & (~m_c)
    m_ac = (vb <= 0) & (d2 >= 0) & (d6 <= 0) & (~m_a) & (~m_b) & (~m_c) & (~m_ab)
    m_bc = (va <= 0) & ((d4 - d3) >= 0) & ((d5 - d6) >= 0) & (~m_a) & (~m_b) & (~m_c) & (~m_ab) & (~m_ac)

    t_ab = np.clip(d1 / np.maximum(d1 - d3, 1e-12), 0.0, 1.0)
    t_ac = np.clip(d2 / np.maximum(d2 - d6, 1e-12), 0.0, 1.0)
    t_bc = np.clip((d4 - d3) / np.maximum((d4 - d3) + (d5 - d6), 1e-12), 0.0, 1.0)

    u = np.where(m_a, 1.0, np.where(m_b | m_c | m_bc, 0.0, np.where(m_ab, 1.0 - t_ab, np.where(m_ac, 1.0 - t_ac, u_b))))
    v = np.where(m_b, 1.0, np.where(m_a | m_c | m_ac, 0.0, np.where(m_ab, t_ab, np.where(m_bc, 1.0 - t_bc, v_b))))
    w = 1.0 - u - v

    closest = u[:, :, None] * A[None, :, :] + v[:, :, None] * B[None, :, :] + w[:, :, None] * C[None, :, :]
    delta = P - closest
    d2_all = np.einsum("ntk,ntk->nt", delta, delta)
    best_tri = np.argmin(d2_all, axis=1)
    idx_n = np.arange(len(pts))
    out_d = np.sqrt(d2_all[idx_n, best_tri])
    out_cp = closest[idx_n, best_tri]
    out_bary = np.stack([u[idx_n, best_tri], v[idx_n, best_tri], w[idx_n, best_tri]], axis=1)

    bm_a = m_a[idx_n, best_tri]
    bm_b = m_b[idx_n, best_tri]
    bm_c = m_c[idx_n, best_tri]
    bm_ab = m_ab[idx_n, best_tri]
    bm_ac = m_ac[idx_n, best_tri]
    bm_bc = m_bc[idx_n, best_tri]
    is_in = ~(bm_a | bm_b | bm_c | bm_ab | bm_ac | bm_bc)

    n_interp = out_bary[:, 0:1] * vn0[best_tri] + out_bary[:, 1:2] * vn1[best_tri] + out_bary[:, 2:3] * vn2[best_tri]
    n_interp /= np.maximum(np.linalg.norm(n_interp, axis=1, keepdims=True), 1e-12)
    out_n = np.where(is_in[:, None], fn[best_tri], n_interp)
    out_sd = np.einsum("nk,nk->n", pts - out_cp, out_n)

    on_open_b = np.zeros(len(pts), dtype=bool)
    if b_edges is not None:
        tang = np.sqrt(np.maximum(out_d * out_d - out_sd * out_sd, 0.0))
        for pi in range(len(pts)):
            if is_in[pi] or tang[pi] < 0.35:
                continue
            ta, tb, tc = int(surf_f[best_tri[pi], 0]), int(surf_f[best_tri[pi], 1]), int(surf_f[best_tri[pi], 2])
            if bm_ab[pi] and (min(ta, tb), max(ta, tb)) in b_edges:
                on_open_b[pi] = True
            elif bm_ac[pi] and (min(ta, tc), max(ta, tc)) in b_edges:
                on_open_b[pi] = True
            elif bm_bc[pi] and (min(tb, tc), max(tb, tc)) in b_edges:
                on_open_b[pi] = True
            elif (bm_a[pi] and ta in b_verts) or (bm_b[pi] and tb in b_verts) or (bm_c[pi] and tc in b_verts):
                on_open_b[pi] = True
    return out_d, out_sd, out_cp, out_n, best_tri.astype(np.int32), out_bary, on_open_b


def normalize_weights(wdict: dict[int, float], max_links: int = 4) -> list[tuple[int, float]]:
    items = [(int(b), float(w)) for b, w in wdict.items() if w > 1e-4]
    items.sort(key=lambda kv: -kv[1])
    items = items[:max_links]
    tot = sum(w for _, w in items)
    if tot <= 0:
        raise ValueError("Empty bone weights")
    return [(b, w / tot) for b, w in items]


def _build_pose_deltas(bone_init_pos, poses):
    inv_init = np.array([np.linalg.inv(M) for M in bone_init_pos], dtype=np.float64)
    return [(pname, inv_init @ np.array(bmats, dtype=np.float64)) for pname, bmats in poses]


def _pack_subset_weights(weight_dicts, indices):
    n = len(indices)
    bids = np.zeros((n, 4), dtype=np.int32)
    ws = np.zeros((n, 4), dtype=np.float64)
    for k, vi in enumerate(indices):
        for j, (b, w) in enumerate(list(weight_dicts[vi].items())[:4]):
            bids[k, j] = b
            ws[k, j] = w
    return bids, ws


def _skin_subset_fast(pts_rest, bids, ws, deltas):
    M = deltas[bids]
    rot = np.einsum("ni,nkij->nkj", pts_rest, M[:, :, :3, :3]) + M[:, :, 3, :3]
    return np.einsum("nk,nkj->nj", ws, rot)


def rewrite_cgf_mesh(orig_bytes: bytes, new_world_verts: np.ndarray, new_weight_dicts: list[dict[int, float]]) -> bytes:
    """Losslessly rewrite ChunkType_Mesh (0xCCCC0000) preserving every other chunk byte-identically."""
    cgf = parse_cgf(orig_bytes)
    m = cgf["mesh"]
    bone_init_pos = cgf["bone_init_pos"]
    v_raw_orig = m["verts"]
    v_lbs_orig = skin_mesh(cgf, bone_init_pos)

    node_tm = cgf["node_tm"]
    if node_tm is not None:
        scale = np.array(
            [np.linalg.norm(node_tm[0, :3]), np.linalg.norm(node_tm[1, :3]), np.linalg.norm(node_tm[2, :3])],
            dtype=np.float64,
        )
        scale = np.where(scale > 1e-4, scale, 1.0)
    else:
        scale = np.ones(3, dtype=np.float64)

    new_raw_verts = v_raw_orig + (new_world_verts - v_lbs_orig) / scale
    moved = np.linalg.norm(new_world_verts - v_lbs_orig, axis=1) > 1e-4
    comp_normals = compute_vertex_normals(new_raw_verts, m["faces"])
    new_norms = m["norms"].copy()
    for vi in np.where(moved)[0]:
        new_norms[vi] = -comp_normals[vi] if np.dot(comp_normals[vi], m["norms"][vi]) < 0 else comp_normals[vi]

    inv_mats = [np.linalg.inv(M) for M in bone_init_pos]
    new_links = []
    for vi in range(len(new_world_verts)):
        p = new_world_verts[vi]
        vl = []
        for bid, w in normalize_weights(new_weight_dicts[vi]):
            M_inv = inv_mats[bid]
            off = p @ M_inv[:3, :3] + M_inv[3, :3]
            vl.append((bid, off, w))
        new_links.append(vl)

    table_off = struct.unpack_from("<I", orig_bytes, 16)[0]
    count = struct.unpack_from("<I", orig_bytes, table_off)[0]
    entries = [struct.unpack_from("<IIII", orig_bytes, table_off + 4 + i * 16) for i in range(count)]
    sorted_idx = sorted(range(count), key=lambda i: entries[i][2])
    chunk_bounds = {}
    for k, ei in enumerate(sorted_idx):
        start = entries[ei][2]
        end = entries[sorted_idx[k + 1]][2] if k + 1 < count else table_off
        chunk_bounds[ei] = (start, end)
    if table_off + 4 + count * 16 != len(orig_bytes):
        raise ValueError("Unexpected trailing bytes after chunk table")

    mesh_ei = next(i for i, e in enumerate(entries) if e[0] == 0xCCCC0000)
    m_start, _ = chunk_bounds[mesh_ei]
    n_verts = len(new_raw_verts)
    n_faces = len(m["faces"])

    mesh_hdr = bytearray(orig_bytes[m_start : m_start + 36])
    v_buf = np.empty((n_verts, 6), dtype="<f4")
    v_buf[:, :3] = new_raw_verts.astype("<f4")
    v_buf[:, 3:6] = new_norms.astype("<f4")
    mid_bytes = orig_bytes[m_start + 36 + n_verts * 24 : m["links_offset"]]
    link_parts = []
    for vl in new_links:
        link_parts.append(struct.pack("<I", len(vl)))
        for bid, off, w in vl:
            link_parts.append(struct.pack("<Iffff", bid, float(off[0]), float(off[1]), float(off[2]), float(w)))
    new_mesh_chunk = bytes(mesh_hdr) + v_buf.tobytes() + mid_bytes + b"".join(link_parts)

    out_chunks = bytearray(orig_bytes[: entries[sorted_idx[0]][2]])
    new_entries = list(entries)
    for ei in sorted_idx:
        ctype, cver, old_off, cid = entries[ei]
        c_start, c_end = chunk_bounds[ei]
        new_off = len(out_chunks)
        raw_c = bytearray(new_mesh_chunk if ei == mesh_ei else orig_bytes[c_start:c_end])
        if len(raw_c) >= 16 and struct.unpack_from("<IIII", raw_c, 0) == (ctype, cver, old_off, cid):
            struct.pack_into("<I", raw_c, 8, new_off)
        out_chunks.extend(raw_c)
        new_entries[ei] = (ctype, cver, new_off, cid)

    new_table_off = len(out_chunks)
    struct.pack_into("<I", out_chunks, 16, new_table_off)
    out_chunks.extend(struct.pack("<I", count))
    for ctype, cver, new_off, cid in new_entries:
        out_chunks.extend(struct.pack("<IIII", ctype, cver, new_off, cid))
    out_bytes = bytes(out_chunks)

    # Strict round-trip verification
    verify_cgf_bytes(out_bytes, expected_verts=new_world_verts, expected_bone_names=cgf["bone_names"], expected_faces=n_faces)
    return out_bytes


def verify_cgf_bytes(data: bytes, expected_verts=None, expected_bone_names=None, expected_faces=None) -> dict:
    chk = parse_cgf(data)
    table_off = struct.unpack_from("<I", data, 16)[0]
    count = struct.unpack_from("<I", data, table_off)[0]
    if table_off + 4 + count * 16 != len(data):
        raise ValueError("Invalid chunk table end")
    m = chk["mesh"]
    if m is None or not m["has_bone"]:
        raise ValueError("Missing skinned mesh chunk")
    if expected_bone_names is not None and chk["bone_names"] != expected_bone_names:
        raise ValueError("BoneNameList changed")
    if expected_faces is not None and len(m["faces"]) != expected_faces:
        raise ValueError("Face count changed")
    if not np.all(np.isfinite(m["verts"])) or not np.all(np.isfinite(m["norms"])):
        raise ValueError("Non-finite vertex or normal values")
    nb = len(chk["bone_names"])
    for vl in m["links"]:
        if not (1 <= len(vl) <= 4):
            raise ValueError(f"Invalid bone link count: {len(vl)}")
        if abs(sum(w for _, _, w in vl) - 1.0) > 1e-4:
            raise ValueError("Bone weights not normalized")
        if any(not (0 <= bid < nb) or w <= 0 for bid, _, w in vl):
            raise ValueError("Invalid bone ID or weight")
    lbs_v = skin_mesh(chk, chk["bone_init_pos"])
    if expected_verts is not None:
        max_err = float(np.linalg.norm(lbs_v - expected_verts, axis=1).max())
        if max_err >= 5e-4:
            raise ValueError(f"Round-trip LBS error {max_err:.5f}cm")
    return chk


def transfer_skirt_weights(world_verts, weight_dicts, bn, body_comp, skirt_comp, skirt_faces_loc, pin_mask):
    b_pelvis = bn.index("Bip01 Pelvis")
    b_spine = bn.index("Bip01 Spine")
    b_lthigh = bn.index("Bip01 L Thigh")
    b_rthigh = bn.index("Bip01 R Thigh")
    b_lcalf = bn.index("Bip01 L Calf")
    b_rcalf = bn.index("Bip01 R Calf")
    allowed_core = {b_pelvis, b_spine, b_lthigh, b_rthigh, b_lcalf, b_rcalf}

    body_pts = world_verts[body_comp]
    adj = comp_adj_local(skirt_comp, skirt_faces_loc)

    new_w = []
    for loc_i, vi in enumerate(skirt_comp):
        if pin_mask[loc_i]:
            wd = {b: w for b, w in weight_dicts[vi].items() if b in allowed_core}
            new_w.append(dict(normalize_weights(wd or {b_pelvis: 1.0})))
            continue
        p = world_verts[vi]
        d = np.linalg.norm(body_pts - p, axis=1)
        order = np.argsort(d)[:10]
        acc: dict[int, float] = defaultdict(float)
        for k in order:
            bvi = body_comp[k]
            bp = world_verts[bvi]
            if p[0] > 1.5 and bp[0] < -1.0:
                continue
            if p[0] < -1.5 and bp[0] > 1.0:
                continue
            gw = math.exp(-0.5 * (d[k] / 3.0) ** 2)
            for bid, w in weight_dicts[bvi].items():
                if bid not in allowed_core:
                    continue
                if p[0] > 1.5 and bid in (b_rthigh, b_rcalf):
                    continue
                if p[0] < -1.5 and bid in (b_lthigh, b_lcalf):
                    continue
                acc[bid] += gw * w
        if not acc:
            acc[b_pelvis] = 1.0
        tot = sum(acc.values())
        wd = {b: w / tot for b, w in acc.items()}
        if abs(p[0]) < 0.8:
            avg = 0.5 * (wd.get(b_lthigh, 0.0) + wd.get(b_rthigh, 0.0))
            if avg > 0.01:
                wd[b_lthigh] = avg
                wd[b_rthigh] = avg
            else:
                wd.pop(b_lthigh, None)
                wd.pop(b_rthigh, None)
        new_w.append(dict(normalize_weights(wd)))

    for _ in range(2):
        sm = []
        for loc_i in range(len(skirt_comp)):
            if pin_mask[loc_i] or not adj[loc_i]:
                sm.append(new_w[loc_i])
                continue
            p = world_verts[skirt_comp[loc_i]]
            acc = defaultdict(float)
            for b, w in new_w[loc_i].items():
                acc[b] += 0.65 * w
            nbr_w = 0.35 / len(adj[loc_i])
            for nb in adj[loc_i]:
                for b, w in new_w[nb].items():
                    if p[0] > 1.5 and b in (b_rthigh, b_rcalf):
                        continue
                    if p[0] < -1.5 and b in (b_lthigh, b_lcalf):
                        continue
                    acc[b] += nbr_w * w
            sm.append(dict(normalize_weights(acc)))
        new_w = sm

    for loc_i, vi in enumerate(skirt_comp):
        weight_dicts[vi] = new_w[loc_i]


def solve_shell_clearance(
    world_verts,
    weight_dicts,
    bone_init_pos,
    poses,
    inner_comp,
    outer_comp,
    outer_faces_loc,
    pin_mask,
    target_rest_clear=0.65,
    target_anim_clear=0.40,
    max_iters=10,
    smooth_lambda=0.35,
    z_filter=(85.0, 104.0),
    max_near_dist=3.0,
):
    adj = comp_adj_local(outer_comp, outer_faces_loc)
    inner_sub = [v for v in inner_comp if z_filter[0] <= world_verts[v, 2] <= z_filter[1]]
    if not inner_sub:
        return 0.0, 0.0
    orig_outer = world_verts[outer_comp].copy()
    vn_rest = compute_vertex_normals(orig_outer, outer_faces_loc)
    rad = orig_outer.copy()
    rad[:, 2] = 0.0
    rad /= np.maximum(np.linalg.norm(rad, axis=1, keepdims=True), 1e-6)
    push_dir = 0.75 * vn_rest + 0.25 * rad
    push_dir /= np.maximum(np.linalg.norm(push_dir, axis=1, keepdims=True), 1e-6)

    hop = np.full(len(outer_comp), 99)
    q = deque()
    for i, is_p in enumerate(pin_mask):
        if is_p:
            hop[i] = 0
            q.append(i)
    while q:
        u = q.popleft()
        for nb in adj[u]:
            if hop[nb] > hop[u] + 1:
                hop[nb] = hop[u] + 1
                q.append(nb)
    mobility = np.where(hop == 0, 0.0, np.where(hop == 1, 0.7, 1.0))

    disp = np.zeros(len(outer_comp), dtype=np.float64)
    pose_deltas = _build_pose_deltas(bone_init_pos, poses)
    in_bids, in_ws = _pack_subset_weights(weight_dicts, inner_sub)
    out_bids, out_ws = _pack_subset_weights(weight_dicts, outer_comp)
    in_rest = world_verts[inner_sub].copy()
    in_posed = [_skin_subset_fast(in_rest, in_bids, in_ws, d) for _, d in pose_deltas]
    b_edges, b_verts = boundary_edge_verts_and_mask(outer_faces_loc)

    for it in range(max_iters):
        cur_outer = orig_outer + disp[:, None] * push_dir
        world_verts[outer_comp] = cur_outer
        needed = np.zeros(len(outer_comp), dtype=np.float64)
        for pi_idx, (pname, deltas) in enumerate(pose_deltas):
            tgt = target_rest_clear if pname == "rest" else target_anim_clear
            iv = in_posed[pi_idx]
            ov = _skin_subset_fast(cur_outer, out_bids, out_ws, deltas)
            d, sd, _, _, tri_idx, bary, on_ob = closest_point_on_triangles(iv, ov, outer_faces_loc, b_edges, b_verts)
            near = (d < max_near_dist) & (~on_ob)
            viol = np.where(near, sd + tgt, 0.0)
            for bi in np.where(viol > 0.02)[0]:
                req = float(viol[bi])
                tri = outer_faces_loc[tri_idx[bi]]
                bw = bary[bi]
                for k in range(3):
                    vi_loc = int(tri[k])
                    if mobility[vi_loc] > 0:
                        w_eff = max(float(bw[k]), 0.35)
                        needed[vi_loc] = max(needed[vi_loc], req * min(1.15, 0.75 + 0.4 * w_eff))
        if needed.max() < 0.03:
            break
        disp = np.maximum(disp, disp + 0.85 * needed * mobility)
        if it < max_iters - 2:
            sm = disp.copy()
            for i in range(len(outer_comp)):
                if mobility[i] > 0 and adj[i]:
                    nbr_avg = float(np.mean([disp[nb] for nb in adj[i]]))
                    sm[i] = max(disp[i] * 0.92, (1.0 - smooth_lambda) * disp[i] + smooth_lambda * nbr_avg)
            disp = sm * mobility
        disp = np.minimum(disp, 2.8)

    world_verts[outer_comp] = orig_outer + disp[:, None] * push_dir
    return float(disp.max()), float(np.median(disp[disp > 0.01])) if np.any(disp > 0.01) else 0.0


def lock_inner_lining(world_verts, weight_dicts, outer_comp, outer_faces_loc, inner_comp, inset=0.16):
    if not inner_comp:
        return
    ov = world_verts[outer_comp]
    iv = world_verts[inner_comp]
    _, _, cp, n_cl, tri_idx, bary, _ = closest_point_on_triangles(iv, ov, outer_faces_loc)
    for k, vi in enumerate(inner_comp):
        world_verts[vi] = cp[k] - inset * n_cl[k]
        tri = outer_faces_loc[tri_idx[k]]
        acc: dict[int, float] = defaultdict(float)
        for j in range(3):
            gv = outer_comp[int(tri[j])]
            for bid, w in weight_dicts[gv].items():
                acc[bid] += float(bary[k, j]) * w
        weight_dicts[vi] = dict(normalize_weights(acc))


def measure_penetration_suite(world_verts, weight_dicts, bone_init_pos, poses, inner_comp, outer_comp, outer_faces_loc, z_filter=(85.0, 104.0), max_near_dist=3.0):
    inner_sub = [v for v in inner_comp if z_filter[0] <= world_verts[v, 2] <= z_filter[1]]
    pose_deltas = _build_pose_deltas(bone_init_pos, poses)
    in_bids, in_ws = _pack_subset_weights(weight_dicts, inner_sub)
    out_bids, out_ws = _pack_subset_weights(weight_dicts, outer_comp)
    in_rest = world_verts[inner_sub]
    out_rest = world_verts[outer_comp]
    b_edges, b_verts = boundary_edge_verts_and_mask(outer_faces_loc)
    worst_all = -999.0
    worst_walk = -999.0
    worst_rest = -999.0
    poking_frames = 0
    for pname, deltas in pose_deltas:
        iv = _skin_subset_fast(in_rest, in_bids, in_ws, deltas)
        ov = _skin_subset_fast(out_rest, out_bids, out_ws, deltas)
        d, sd, _, _, _, _, on_ob = closest_point_on_triangles(iv, ov, outer_faces_loc, b_edges, b_verts)
        near = (d < max_near_dist) & (~on_ob)
        if near.any():
            mx = float(sd[near].max())
            worst_all = max(worst_all, mx)
            if pname == "rest":
                worst_rest = mx
            if pname.startswith("walk"):
                worst_walk = max(worst_walk, mx)
            if mx > 0.02:
                poking_frames += 1
    return worst_rest, worst_walk, worst_all, poking_frames


def repair_courageous_leg(raw_bytes: bytes, poses, label: str) -> tuple[bytes, dict]:
    cgf = parse_cgf(raw_bytes)
    bn = cgf["bone_names"]
    v = skin_mesh(cgf, cgf["bone_init_pos"]).copy()
    wdicts = [{b: float(w) for b, _, w in vl} for vl in cgf["mesh"]["links"]]
    faces = cgf["mesh"]["faces"]
    comps = get_comps(cgf)

    body_c = skirt_out = skirt_in = belt_L_out = belt_L_in = belt_R_out = belt_R_in = None
    for comp in comps:
        u0, u1, v0, v1 = comp_uv_box(cgf, comp)
        fdot = comp_facing(v, faces, comp)
        if u0 < 0.15 and v1 > 0.80 and len(comp) >= 40:
            body_c = comp
        elif u0 > 0.70 and u1 > 0.95:
            if fdot >= 0:
                skirt_out = comp
            else:
                skirt_in = comp
        elif 0.25 <= u0 <= 0.35 and 0.65 <= u1 <= 0.78 and 0.10 <= v0 <= 0.20:
            if fdot >= 0:
                belt_L_out = comp
            else:
                belt_L_in = comp
        elif u1 < 0.25 and 0.38 <= v0 <= 0.46:
            if fdot >= 0:
                belt_R_out = comp
            else:
                belt_R_in = comp

    if body_c is None or skirt_out is None:
        raise ValueError(f"Expected components not found in {label}")
    skirt_f = comp_faces_local(faces, skirt_out)

    b_rest, b_walk, b_all, b_pf = measure_penetration_suite(v, wdicts, cgf["bone_init_pos"], poses, body_c, skirt_out, skirt_f, z_filter=(85.0, 104.0))
    bi_all = measure_penetration_suite(v, wdicts, cgf["bone_init_pos"], poses, skirt_in, skirt_out, skirt_f, z_filter=(85.0, 105.0))[2] if skirt_in else None

    body_pts = v[body_c]
    pin_mask = np.array([v[vi, 2] >= 102.2 and float(np.linalg.norm(body_pts - v[vi], axis=1).min()) < 0.35 for vi in skirt_out], dtype=bool)
    transfer_skirt_weights(v, wdicts, bn, body_c, skirt_out, skirt_f, pin_mask)

    is_coarse_lod = len(skirt_out) < 40
    max_d, med_d = solve_shell_clearance(
        v, wdicts, cgf["bone_init_pos"], poses, body_c, skirt_out, skirt_f, pin_mask,
        target_rest_clear=0.90 if is_coarse_lod else 0.65,
        target_anim_clear=0.60 if is_coarse_lod else 0.40,
        max_iters=12 if is_coarse_lod else 10,
        z_filter=(85.0, 104.0), max_near_dist=3.0,
    )
    if skirt_in:
        lock_inner_lining(v, wdicts, skirt_out, skirt_f, skirt_in, inset=0.20)
    for b_out, b_in in ((belt_L_out, belt_L_in), (belt_R_out, belt_R_in)):
        if b_out:
            bf = comp_faces_local(faces, b_out)
            solve_shell_clearance(
                v, wdicts, cgf["bone_init_pos"], poses, skirt_out, b_out, bf, np.zeros(len(b_out), dtype=bool),
                target_rest_clear=0.28, target_anim_clear=0.18, max_iters=6, z_filter=(85.0, 106.0), max_near_dist=2.5,
            )
            if b_in:
                lock_inner_lining(v, wdicts, b_out, bf, b_in, inset=0.08)

    a_rest, a_walk, a_all, a_pf = measure_penetration_suite(v, wdicts, cgf["bone_init_pos"], poses, body_c, skirt_out, skirt_f, z_filter=(85.0, 104.0))
    ai_all = measure_penetration_suite(v, wdicts, cgf["bone_init_pos"], poses, skirt_in, skirt_out, skirt_f, z_filter=(85.0, 105.0))[2] if skirt_in else None
    out_bytes = rewrite_cgf_mesh(raw_bytes, v, wdicts)
    metrics = {
        "member": label,
        "before": {"rest_cm": round(b_rest, 3), "walk_cm": round(b_walk, 3), "max_cm": round(b_all, 3), "poking_frames": b_pf, "lining_max_cm": round(bi_all, 3) if bi_all is not None else None},
        "after": {"rest_cm": round(a_rest, 3), "walk_cm": round(a_walk, 3), "max_cm": round(a_all, 3), "poking_frames": a_pf, "lining_max_cm": round(ai_all, 3) if ai_all is not None else None},
        "displacement": {"max_cm": round(max_d, 3), "median_cm": round(med_d, 3)},
    }
    return out_bytes, metrics


def repair_dynasty_body(raw_bytes: bytes, poses, label: str, race: str) -> tuple[bytes, dict]:
    cgf = parse_cgf(raw_bytes)
    bn = cgf["bone_names"]
    v = skin_mesh(cgf, cgf["bone_init_pos"]).copy()
    wdicts = [{b: float(w) for b, _, w in vl} for vl in cgf["mesh"]["links"]]
    faces = cgf["mesh"]["faces"]
    comps = get_comps(cgf)

    body_c = ruffle_c = peplum_out = peplum_in = None
    skirt_outs, skirt_ins, tassets_out, tassets_in = [], [], [], []
    for comp in comps:
        u0, u1, v0, v1 = comp_uv_box(cgf, comp)
        pts = v[comp]
        zmin, zmax = float(pts[:, 2].min()), float(pts[:, 2].max())
        fdot = comp_facing(v, faces, comp)
        if 0.45 <= u0 <= 0.55 and 0.80 <= u1 <= 0.90 and zmin < 45 and zmax > 98:
            body_c = comp
        elif (race == "lf" and u0 > 0.90 and v1 < 0.35 and len(comp) >= 20) or (race == "df" and 0.65 <= u0 <= 0.70 and v0 > 0.78 and len(comp) >= 20):
            (skirt_outs if fdot >= 0 else skirt_ins).append(comp)
        elif race == "lf" and u0 > 0.94 and 0.45 <= v0 <= 0.55 and 0.75 <= v1 <= 0.85 and len(comp) >= 15:
            ruffle_c = comp
        elif u1 > 0.95 and v0 >= 0.38 and v1 > 0.90 and zmin < 90 and zmax > 102 and len(comp) >= 15:
            if fdot >= 0:
                peplum_out = comp
            else:
                peplum_in = comp
        elif 0.78 <= u0 <= 0.84 and 0.86 <= u1 <= 0.92 and v1 < 0.50 and 65 <= zmin <= 90 and len(comp) >= 5:
            (tassets_out if fdot >= 0 else tassets_in).append(comp)

    if body_c is None or not skirt_outs:
        raise ValueError(f"Expected components not found in {label}")
    skirt_out = skirt_outs[0]
    extra_skirt_shells = skirt_outs[1:] + skirt_ins
    skirt_f = comp_faces_local(faces, skirt_out)

    b_rest, b_walk, b_all, b_pf = measure_penetration_suite(v, wdicts, cgf["bone_init_pos"], poses, body_c, skirt_out, skirt_f, z_filter=(85.5, 104.0))

    pin_mask = np.array([v[vi, 2] >= 102.2 for vi in skirt_out], dtype=bool)
    pts_s = v[skirt_out]
    r_idx = [i for i in range(len(skirt_out)) if pts_s[i, 0] < -2.0]
    r_mir = pts_s[r_idx].copy()
    r_mir[:, 0] *= -1.0
    for i, vi in enumerate(skirt_out):
        if pin_mask[i] or pts_s[i, 0] <= 2.0:
            continue
        dyz = np.hypot(r_mir[:, 1] - pts_s[i, 1], r_mir[:, 2] - pts_s[i, 2])
        nb = np.argsort(dyz)[:3]
        if dyz[nb[0]] < 3.0:
            r_self = math.hypot(pts_s[i, 0], pts_s[i, 1])
            r_target = float(np.mean(np.hypot(r_mir[nb, 0], r_mir[nb, 1])))
            if r_target > r_self + 0.10:
                scale_r = min(r_target / max(r_self, 1e-4), 1.09)
                v[vi, 0] *= scale_r
                v[vi, 1] *= scale_r

    transfer_skirt_weights(v, wdicts, bn, body_c, skirt_out, skirt_f, pin_mask)

    is_coarse_lod = len(skirt_out) < 40
    max_d, med_d = solve_shell_clearance(
        v, wdicts, cgf["bone_init_pos"], poses, body_c, skirt_out, skirt_f, pin_mask,
        target_rest_clear=0.90 if is_coarse_lod else 0.65,
        target_anim_clear=0.60 if is_coarse_lod else 0.40,
        max_iters=12 if is_coarse_lod else 10,
        z_filter=(85.5, 104.0), max_near_dist=3.0,
    )
    for es in extra_skirt_shells:
        lock_inner_lining(v, wdicts, skirt_out, skirt_f, es, inset=0.14)

    if ruffle_c is not None:
        rf = comp_faces_local(faces, ruffle_c)
        r_pin = np.array([v[vi, 2] >= 102.4 for vi in ruffle_c], dtype=bool)
        transfer_skirt_weights(v, wdicts, bn, skirt_out, ruffle_c, rf, r_pin)
        solve_shell_clearance(
            v, wdicts, cgf["bone_init_pos"], poses, body_c + skirt_out, ruffle_c, rf, r_pin,
            target_rest_clear=0.35, target_anim_clear=0.25, max_iters=8, z_filter=(88.0, 104.0), max_near_dist=2.8,
        )

    if peplum_out is not None:
        pf = comp_faces_local(faces, peplum_out)
        p_pin = np.array([v[vi, 2] >= 103.5 for vi in peplum_out], dtype=bool)
        transfer_skirt_weights(v, wdicts, bn, body_c, peplum_out, pf, p_pin)
        under_peplum = skirt_out + (ruffle_c if ruffle_c is not None else [])
        solve_shell_clearance(
            v, wdicts, cgf["bone_init_pos"], poses, under_peplum, peplum_out, pf, p_pin,
            target_rest_clear=0.32, target_anim_clear=0.22, max_iters=8, z_filter=(86.0, 106.0), max_near_dist=2.5,
        )
        if peplum_in is not None:
            lock_inner_lining(v, wdicts, peplum_out, pf, peplum_in, inset=0.08)

    b_lthigh = bn.index("Bip01 L Thigh")
    b_rthigh = bn.index("Bip01 R Thigh")
    b_pelvis = bn.index("Bip01 Pelvis")
    for is_left in (True, False):
        side_outs = [t for t in tassets_out if (float(np.mean(v[t, 0])) > 0) == is_left]
        side_ins = [t for t in tassets_in if (float(np.mean(v[t, 0])) > 0) == is_left]
        if not side_outs:
            continue
        merged_out = [vi for t in side_outs for vi in t]
        merged_in = [vi for t in side_ins for vi in t]
        mf = comp_faces_local(faces, merged_out)
        th_b = b_lthigh if is_left else b_rthigh
        for vi in merged_out:
            w_p = float(np.clip((v[vi, 2] - 90.0) / 14.0, 0.0, 0.35))
            wdicts[vi] = dict(normalize_weights({th_b: 1.0 - w_p, b_pelvis: w_p}))
        pts_m = v[merged_out].copy()
        under_tasset = body_c + skirt_out + (ruffle_c if ruffle_c is not None else [])
        solve_shell_clearance(
            v, wdicts, cgf["bone_init_pos"], poses, under_tasset, merged_out, mf, np.zeros(len(merged_out), dtype=bool),
            target_rest_clear=0.40, target_anim_clear=0.25, max_iters=6, z_filter=(68.0, 100.0), max_near_dist=2.5,
        )
        d_orig = np.linalg.norm(pts_m[:, None, :] - pts_m[None, :, :], axis=2)
        for i in range(len(merged_out)):
            partners = np.where((d_orig[i] < 0.25) & (np.arange(len(merged_out)) != i))[0]
            if len(partners) > 0:
                group = [i] + list(partners)
                best_j = max(group, key=lambda idx: math.hypot(v[merged_out[idx], 0], v[merged_out[idx], 1]))
                delta_best = v[merged_out[best_j]] - pts_m[best_j]
                for idx in group:
                    v[merged_out[idx]] = pts_m[idx] + delta_best
        if merged_in:
            lock_inner_lining(v, wdicts, merged_out, mf, merged_in, inset=0.08)

    a_rest, a_walk, a_all, a_pf = measure_penetration_suite(v, wdicts, cgf["bone_init_pos"], poses, body_c, skirt_out, skirt_f, z_filter=(85.5, 104.0))
    out_bytes = rewrite_cgf_mesh(raw_bytes, v, wdicts)
    metrics = {
        "member": label,
        "before": {"rest_cm": round(b_rest, 3), "walk_cm": round(b_walk, 3), "max_cm": round(b_all, 3), "poking_frames": b_pf},
        "after": {"rest_cm": round(a_rest, 3), "walk_cm": round(a_walk, 3), "max_cm": round(a_all, 3), "poking_frames": a_pf},
        "displacement": {"max_cm": round(max_d, 3), "median_cm": round(med_d, 3)},
    }
    return out_bytes, metrics
