"""UE5 AnimSequence/AnimMontage JSON -> Aion 4.8 CryEngine .caf retargeter and binary compiler."""
from __future__ import annotations

import json
import math
import os
import struct
import zlib
from dataclasses import dataclass
from pathlib import Path

from pak_ops import read_pak

AION2_TO_AION48_BONES: dict[str, str] = {
    "Bip001": "Bip01",
    "Bip001-Pelvis": "Bip01 Pelvis",
    "Bip001-Spine": "Bip01 Spine",
    "Bip001-Spine2": "Bip01 Spine1",
    "Bip001-Neck": "Bip01 Neck",
    "Bip001-Head": "Bip01 Head",
    "Bip001-L-Clavicle": "Bip01 L Clavicle",
    "Bip001-L-UpperArm": "Bip01 L UpperArm",
    "Bip001-L-Forearm": "Bip01 L Forearm",
    "Bip001-L-Hand": "Bip01 L Hand",
    "Bip001-L-Finger0": "Bip01 L Finger0",
    "Bip001-L-Finger01": "Bip01 L Finger01",
    "Bip001-L-Finger1": "Bip01 L Finger1",
    "Bip001-L-Finger11": "Bip01 L Finger11",
    "Bip001-L-Finger2": "Bip01 L Finger2",
    "Bip001-L-Finger21": "Bip01 L Finger21",
    "Bip001-R-Clavicle": "Bip01 R Clavicle",
    "Bip001-R-UpperArm": "Bip01 R UpperArm",
    "Bip001-R-Forearm": "Bip01 R Forearm",
    "Bip001-R-Hand": "Bip01 R Hand",
    "Bip001-R-Finger0": "Bip01 R Finger0",
    "Bip001-R-Finger01": "Bip01 R Finger01",
    "Bip001-R-Finger1": "Bip01 R Finger1",
    "Bip001-R-Finger11": "Bip01 R Finger11",
    "Bip001-R-Finger2": "Bip01 R Finger2",
    "Bip001-R-Finger21": "Bip01 R Finger21",
    "Bip001-L-Thigh": "Bip01 L Thigh",
    "Bip001-L-Calf": "Bip01 L Calf",
    "Bip001-L-Foot": "Bip01 L Foot",
    "Bip001-L-Toe0": "Bip01 L Toe0",
    "Bip001-R-Thigh": "Bip01 R Thigh",
    "Bip001-R-Calf": "Bip01 R Calf",
    "Bip001-R-Foot": "Bip01 R Foot",
    "Bip001-R-Toe0": "Bip01 R Toe0",
}

AION48_TO_AION2_BONES: dict[str, str] = {v: k for k, v in AION2_TO_AION48_BONES.items()}

PRIMARY_CHILD_PAIRS: dict[str, tuple[str, str]] = {
    "Bip01 Pelvis": ("Bip01 Spine", "Bip001-Spine"),
    "Bip01 Spine": ("Bip01 Spine1", "Bip001-Spine2"),
    "Bip01 Spine1": ("Bip01 Neck", "Bip001-Neck"),
    "Bip01 Neck": ("Bip01 Head", "Bip001-Head"),
    "Bip01 L Clavicle": ("Bip01 L UpperArm", "Bip001-L-UpperArm"),
    "Bip01 R Clavicle": ("Bip01 R UpperArm", "Bip001-R-UpperArm"),
    "Bip01 L UpperArm": ("Bip01 L Forearm", "Bip001-L-Forearm"),
    "Bip01 L Forearm": ("Bip01 L Hand", "Bip001-L-Hand"),
    "Bip01 L Hand": ("Bip01 L Finger1", "Bip001-L-Finger1"),
    "Bip01 R UpperArm": ("Bip01 R Forearm", "Bip001-R-Forearm"),
    "Bip01 R Forearm": ("Bip01 R Hand", "Bip001-R-Hand"),
    "Bip01 R Hand": ("Bip01 R Finger1", "Bip001-R-Finger1"),
    "Bip01 L Thigh": ("Bip01 L Calf", "Bip001-L-Calf"),
    "Bip01 L Calf": ("Bip01 L Foot", "Bip001-L-Foot"),
    "Bip01 L Foot": ("Bip01 L Toe0", "Bip001-L-Toe0"),
    "Bip01 R Thigh": ("Bip01 R Calf", "Bip001-R-Calf"),
    "Bip01 R Calf": ("Bip01 R Foot", "Bip001-R-Foot"),
    "Bip01 R Foot": ("Bip01 R Toe0", "Bip001-R-Toe0"),
}

FK_CHECK_LIMBS: list[tuple[str, str, str, str]] = [
    ("Bip01 Pelvis", "Bip01 Spine1", "Bip001-Pelvis", "Bip001-Spine2"),
    ("Bip01 Spine1", "Bip01 Head", "Bip001-Spine2", "Bip001-Head"),
    ("Bip01 L UpperArm", "Bip01 L Forearm", "Bip001-L-UpperArm", "Bip001-L-Forearm"),
    ("Bip01 L Forearm", "Bip01 L Hand", "Bip001-L-Forearm", "Bip001-L-Hand"),
    ("Bip01 R UpperArm", "Bip01 R Forearm", "Bip001-R-UpperArm", "Bip001-R-Forearm"),
    ("Bip01 R Forearm", "Bip01 R Hand", "Bip001-R-Forearm", "Bip001-R-Hand"),
    ("Bip01 L Thigh", "Bip01 L Calf", "Bip001-L-Thigh", "Bip001-L-Calf"),
    ("Bip01 L Calf", "Bip01 L Foot", "Bip001-L-Calf", "Bip001-L-Foot"),
    ("Bip01 R Thigh", "Bip01 R Calf", "Bip001-R-Thigh", "Bip001-R-Calf"),
    ("Bip01 R Calf", "Bip01 R Foot", "Bip001-R-Calf", "Bip001-R-Foot"),
]

Vec3 = tuple[float, float, float]
Quat = tuple[float, float, float, float]
Mat3 = tuple[Vec3, Vec3, Vec3]

_IDENT3: Mat3 = ((1.0, 0.0, 0.0), (0.0, 1.0, 0.0), (0.0, 0.0, 1.0))


def _v_add(a: Vec3, b: Vec3) -> Vec3:
    return (a[0] + b[0], a[1] + b[1], a[2] + b[2])


def _v_sub(a: Vec3, b: Vec3) -> Vec3:
    return (a[0] - b[0], a[1] - b[1], a[2] - b[2])


def _v_scale(a: Vec3, s: float) -> Vec3:
    return (a[0] * s, a[1] * s, a[2] * s)


def _v_dot(a: Vec3, b: Vec3) -> float:
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]


def _v_cross(a: Vec3, b: Vec3) -> Vec3:
    return (a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])


def _v_len(a: Vec3) -> float:
    return math.sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2])


def _v_norm(a: Vec3) -> Vec3:
    l = _v_len(a)
    if l < 1e-12:
        return (1.0, 0.0, 0.0)
    return (a[0] / l, a[1] / l, a[2] / l)


def _m_vec(m: Mat3, v: Vec3) -> Vec3:
    return (
        m[0][0] * v[0] + m[0][1] * v[1] + m[0][2] * v[2],
        m[1][0] * v[0] + m[1][1] * v[1] + m[1][2] * v[2],
        m[2][0] * v[0] + m[2][1] * v[1] + m[2][2] * v[2],
    )


def _m_t(m: Mat3) -> Mat3:
    return (
        (m[0][0], m[1][0], m[2][0]),
        (m[0][1], m[1][1], m[2][1]),
        (m[0][2], m[1][2], m[2][2]),
    )


def _m_mul(a: Mat3, b: Mat3) -> Mat3:
    return (
        (
            a[0][0] * b[0][0] + a[0][1] * b[1][0] + a[0][2] * b[2][0],
            a[0][0] * b[0][1] + a[0][1] * b[1][1] + a[0][2] * b[2][1],
            a[0][0] * b[0][2] + a[0][1] * b[1][2] + a[0][2] * b[2][2],
        ),
        (
            a[1][0] * b[0][0] + a[1][1] * b[1][0] + a[1][2] * b[2][0],
            a[1][0] * b[0][1] + a[1][1] * b[1][1] + a[1][2] * b[2][1],
            a[1][0] * b[0][2] + a[1][1] * b[1][2] + a[1][2] * b[2][2],
        ),
        (
            a[2][0] * b[0][0] + a[2][1] * b[1][0] + a[2][2] * b[2][0],
            a[2][0] * b[0][1] + a[2][1] * b[1][1] + a[2][2] * b[2][1],
            a[2][0] * b[0][2] + a[2][1] * b[1][2] + a[2][2] * b[2][2],
        ),
    )


def _ue_pos_to_cry(p: Vec3) -> Vec3:
    """Apply S = diag(1, -1, 1) mapping UE5 (X=L, Y=Fwd, Z=Up) to Aion 4.8 (X=L, Y=-Fwd, Z=Up)."""
    return (p[0], -p[1], p[2])


def _ue_mat_to_cry(m: Mat3) -> Mat3:
    """Compute S @ m @ S for S = diag(1, -1, 1) (preserves det=+1 proper rotations)."""
    return (
        (m[0][0], -m[0][1], m[0][2]),
        (-m[1][0], m[1][1], -m[1][2]),
        (m[2][0], -m[2][1], m[2][2]),
    )


def _q_norm(q: Quat) -> Quat:
    l = math.sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3])
    if l < 1e-12:
        return (0.0, 0.0, 0.0, 1.0)
    return (q[0] / l, q[1] / l, q[2] / l, q[3] / l)


def _q_conj(q: Quat) -> Quat:
    return (-q[0], -q[1], -q[2], q[3])


def _q_mul(a: Quat, b: Quat) -> Quat:
    ax, ay, az, aw = a
    bx, by, bz, bw = b
    return (
        aw * bx + ax * bw + ay * bz - az * by,
        aw * by - ax * bz + ay * bw + az * bx,
        aw * bz + ax * by - ay * bx + az * bw,
        aw * bw - ax * bx - ay * by - az * bz,
    )


def _q_rot(q: Quat, v: Vec3) -> Vec3:
    r = _q_mul(_q_mul(q, (v[0], v[1], v[2], 0.0)), _q_conj(q))
    return (r[0], r[1], r[2])


def _q_to_mat(q: Quat) -> Mat3:
    x, y, z, w = _q_norm(q)
    return (
        (1.0 - 2.0 * (y * y + z * z), 2.0 * (x * y - z * w), 2.0 * (x * z + y * w)),
        (2.0 * (x * y + z * w), 1.0 - 2.0 * (x * x + z * z), 2.0 * (y * z - x * w)),
        (2.0 * (x * z - y * w), 2.0 * (y * z + x * w), 1.0 - 2.0 * (x * x + y * y)),
    )


def _mat_to_q(m: Mat3) -> Quat:
    tr = m[0][0] + m[1][1] + m[2][2]
    if tr > 0.0:
        s = math.sqrt(tr + 1.0) * 2.0
        w = 0.25 * s
        x = (m[2][1] - m[1][2]) / s
        y = (m[0][2] - m[2][0]) / s
        z = (m[1][0] - m[0][1]) / s
    elif m[0][0] > m[1][1] and m[0][0] > m[2][2]:
        s = math.sqrt(1.0 + m[0][0] - m[1][1] - m[2][2]) * 2.0
        w = (m[2][1] - m[1][2]) / s
        x = 0.25 * s
        y = (m[0][1] + m[1][0]) / s
        z = (m[0][2] + m[2][0]) / s
    elif m[1][1] > m[2][2]:
        s = math.sqrt(1.0 + m[1][1] - m[0][0] - m[2][2]) * 2.0
        w = (m[0][2] - m[2][0]) / s
        x = (m[0][1] + m[1][0]) / s
        y = 0.25 * s
        z = (m[1][2] + m[2][1]) / s
    else:
        s = math.sqrt(1.0 + m[2][2] - m[0][0] - m[1][1]) * 2.0
        w = (m[1][0] - m[0][1]) / s
        x = (m[0][2] + m[2][0]) / s
        y = (m[1][2] + m[2][1]) / s
        z = 0.25 * s
    return _q_norm((x, y, z, w))


def _q_slerp(q0: Quat, q1: Quat, t: float) -> Quat:
    dot = q0[0] * q1[0] + q0[1] * q1[1] + q0[2] * q1[2] + q0[3] * q1[3]
    if dot < 0.0:
        q1 = (-q1[0], -q1[1], -q1[2], -q1[3])
        dot = -dot
    if dot > 0.9995:
        return _q_norm((
            q0[0] + t * (q1[0] - q0[0]),
            q0[1] + t * (q1[1] - q0[1]),
            q0[2] + t * (q1[2] - q0[2]),
            q0[3] + t * (q1[3] - q0[3]),
        ))
    theta0 = math.acos(max(-1.0, min(1.0, dot)))
    theta = theta0 * t
    sin0 = math.sin(theta0)
    s0 = math.cos(theta) - dot * math.sin(theta) / sin0
    s1 = math.sin(theta) / sin0
    return _q_norm((
        s0 * q0[0] + s1 * q1[0],
        s0 * q0[1] + s1 * q1[1],
        s0 * q0[2] + s1 * q1[2],
        s0 * q0[3] + s1 * q1[3],
    ))


def _rot_between_vectors(u_from: Vec3, u_to: Vec3) -> Mat3:
    a = _v_norm(u_from)
    b = _v_norm(u_to)
    dot = max(-1.0, min(1.0, _v_dot(a, b)))
    if dot > 0.999999:
        return _IDENT3
    if dot < -0.999999:
        ortho = _v_cross(a, (1.0, 0.0, 0.0))
        if _v_len(ortho) < 1e-6:
            ortho = _v_cross(a, (0.0, 1.0, 0.0))
        ax = _v_norm(ortho)
        return _q_to_mat((ax[0], ax[1], ax[2], 0.0))
    c = _v_cross(a, b)
    q = _q_norm((c[0], c[1], c[2], 1.0 + dot))
    return _q_to_mat(q)


@dataclass
class CgfSkeleton:
    pc: str
    names: list[str]
    name_to_idx: dict[str, int]
    parents: dict[int, int]
    ctrl_ids: dict[int, int]
    world_bind_mats: list[Mat3]
    world_bind_pos: list[Vec3]


@dataclass
class DonorCaf:
    pc: str
    filename: str
    file_type: int
    file_ver: int
    bones: list[str]
    ctrl_order: list[tuple[int, int, int]]  # (chunk_id, chunk_ver, ctrl_id)
    ctrl_keys: dict[int, list[tuple[int, float, float, float, float, float, float, float]]]
    timing_blob: bytearray
    timing_id: int
    timing_ver: int
    motion_blob: bytearray
    motion_id: int
    motion_ver: int
    bones_blob: bytes
    bones_id: int
    bones_ver: int


def load_cgf_skeleton(client_dir: Path, pc: str) -> CgfSkeleton:
    mesh_pak = client_dir / "objects" / "pc" / pc / "mesh" / "Mesh_Meshes_000.pak"
    with read_pak(mesh_pak) as zf:
        cgf_name = next((n for n in zf.namelist() if n.lower() == f"{pc}.cgf"), None)
        if not cgf_name:
            raise FileNotFoundError(f"{pc}.cgf not found inside {mesh_pak}")
        data = zf.read(cgf_name)

    sig, ftype, fver, tbl_off = struct.unpack_from("<8sIII", data, 0)
    if sig != b"NCAion\x00\x00":
        raise ValueError(f"Unexpected CGF signature in {cgf_name}: {sig!r}")
    num_chunks, = struct.unpack_from("<I", data, tbl_off)
    chunks = sorted([struct.unpack_from("<IIII", data, tbl_off + 4 + i * 16) for i in range(num_chunks)], key=lambda c: c[2])

    names: list[str] = []
    parents: dict[int, int] = {}
    ctrl_ids: dict[int, int] = {}
    init_blob = b""
    for idx, (ct, cv, coff, cid) in enumerate(chunks):
        nxt = chunks[idx + 1][2] if idx + 1 < len(chunks) else tbl_off
        blob = data[coff:nxt]
        if ct == 0xCCCC0005:
            names = [x.decode("ascii", "ignore") for x in blob[4:].split(b"\x00") if x]
        elif ct == 0xCCCC0003:
            nb, = struct.unpack_from("<I", blob, 16)
            for bi in range(nb):
                bid, pid, _, ctrl_id = struct.unpack_from("<iiiI", blob, 20 + bi * 152)
                parents[bid] = pid
                ctrl_ids[bid] = ctrl_id
        elif ct == 0xCCCC0012:
            init_blob = blob

    _, nb = struct.unpack_from("<II", init_blob, 0)
    world_mats: list[Mat3] = []
    world_pos: list[Vec3] = []
    for bi in range(nb):
        m = struct.unpack_from("<12f", init_blob, 8 + bi * 48)
        r_mat = (
            (m[0], m[3], m[6]),
            (m[1], m[4], m[7]),
            (m[2], m[5], m[8]),
        )
        world_mats.append(r_mat)
        world_pos.append((m[9], m[10], m[11]))

    return CgfSkeleton(
        pc=pc,
        names=names,
        name_to_idx={nm: i for i, nm in enumerate(names)},
        parents=parents,
        ctrl_ids=ctrl_ids,
        world_bind_mats=world_mats,
        world_bind_pos=world_pos,
    )


def parse_caf_bytes(pc: str, filename: str, data: bytes) -> DonorCaf:
    sig, ftype, fver, tbl_off = struct.unpack_from("<8sIII", data, 0)
    if sig != b"NCAion\x00\x00":
        raise ValueError(f"Invalid CAF signature in {filename}: {sig!r}")
    num_chunks, = struct.unpack_from("<I", data, tbl_off)
    chunks = sorted([struct.unpack_from("<IIII", data, tbl_off + 4 + i * 16) for i in range(num_chunks)], key=lambda c: c[2])

    bones: list[str] = []
    ctrl_order: list[tuple[int, int, int]] = []
    ctrl_keys: dict[int, list[tuple[int, float, float, float, float, float, float, float]]] = {}
    timing_blob = bytearray()
    timing_id = 0
    timing_ver = 0
    motion_blob = bytearray()
    motion_id = 0
    motion_ver = 0
    bones_blob = b""
    bones_id = 0
    bones_ver = 0

    for idx, (ct, cv, coff, cid) in enumerate(chunks):
        nxt = chunks[idx + 1][2] if idx + 1 < len(chunks) else tbl_off
        blob = data[coff:nxt]
        if ct == 0xCCCC0005:
            bones_blob = blob
            bones_id = cid
            bones_ver = cv
            bones = [x.decode("ascii", "ignore") for x in blob[4:].split(b"\x00") if x]
        elif ct == 0xCCCC000E:
            timing_blob = bytearray(blob)
            timing_id = cid
            timing_ver = cv
        elif ct == 0xCCCC0014:
            motion_blob = bytearray(blob)
            motion_id = cid
            motion_ver = cv
        elif ct == 0xCCCC000D:
            nkeys, ctrl_id = struct.unpack_from("<II", blob, 0)
            keys = [struct.unpack_from("<ifffffff", blob, 8 + k * 32) for k in range(nkeys)]
            ctrl_order.append((cid, cv, ctrl_id))
            ctrl_keys[ctrl_id] = keys

    return DonorCaf(
        pc=pc,
        filename=filename,
        file_type=ftype,
        file_ver=fver,
        bones=bones,
        ctrl_order=ctrl_order,
        ctrl_keys=ctrl_keys,
        timing_blob=timing_blob,
        timing_id=timing_id,
        timing_ver=timing_ver,
        motion_blob=motion_blob,
        motion_id=motion_id,
        motion_ver=motion_ver,
        bones_blob=bones_blob,
        bones_id=bones_id,
        bones_ver=bones_ver,
    )


def resolve_cal_caf_name(client_dir: Path, pc: str, cal_key: str) -> str:
    """Look up a .cal key (e.g. cfire_bow_ThroughShot_001) and return its bare .caf filename."""
    cal_pak = client_dir / "objects" / "pc" / pc / "mesh" / "Mesh_Meshes_000.pak"
    with read_pak(cal_pak) as zf:
        cal_member = next(n for n in zf.namelist() if n.lower() == f"{pc}.cal")
        cal_text = zf.read(cal_member).decode("ascii", "ignore")
    target = cal_key.lower()
    for line in cal_text.splitlines():
        s = line.strip()
        if not s or s.startswith("//") or "=" not in s:
            continue
        k, v = s.split("=", 1)
        if k.strip().lower() == target:
            val = v.split("//", 1)[0].strip().replace("/", "\\")
            return Path(val).name
    raise KeyError(f"{cal_key} not found in {pc}.cal")


def load_donor_caf(client_dir: Path, pc: str, caf_or_cal_key: str) -> DonorCaf:
    target_name = caf_or_cal_key
    if not target_name.lower().endswith(".caf"):
        target_name = resolve_cal_caf_name(client_dir, pc, caf_or_cal_key)
    target_low = target_name.lower()

    anim_dir = client_dir / "objects" / "pc" / pc / "animation"
    for pak_path in sorted(anim_dir.glob("Animation_Animations_*.pak")):
        with read_pak(pak_path) as zf:
            for member in zf.namelist():
                if Path(member).name.lower() == target_low:
                    return parse_caf_bytes(pc, Path(member).name, zf.read(member))
    raise FileNotFoundError(f"Donor CAF '{target_name}' not found under {anim_dir}")


def _compute_ue5_world_frames(a2_anim: dict, sample_times: list[float]) -> tuple[list[Mat3], dict[str, list[Mat3]], dict[str, list[Vec3]]]:
    """Compute UE5 bind world rotations and per-sample world matrices & positions per UE5 bone."""
    bones = a2_anim["bones"]
    duration = float(a2_anim.get("duration", 0.0))
    n_src = int(a2_anim.get("numFrames", 1))
    max_t = duration if duration > 1e-5 else max(0.0, (n_src - 1) / 30.0)

    ref_mats: list[Mat3] = []
    for bi, b in enumerate(bones):
        pid = int(b["parent"])
        rq = _q_norm(tuple(float(v) for v in b["refQuat"]))  # type: ignore[arg-type]
        rloc = _q_to_mat(rq)
        if pid < 0:
            ref_mats.append(rloc)
        else:
            ref_mats.append(_m_mul(ref_mats[pid], rloc))

    world_mats: dict[str, list[Mat3]] = {b["name"]: [] for b in bones}
    world_pos: dict[str, list[Vec3]] = {b["name"]: [] for b in bones}

    for t in sample_times:
        f_float = 0.0 if max_t <= 1e-6 or n_src <= 1 else max(0.0, min(1.0, t / max_t)) * (n_src - 1)
        f0 = int(math.floor(f_float))
        f1 = min(n_src - 1, f0 + 1)
        alpha = f_float - f0

        wm_frame: list[Mat3] = []
        wp_frame: list[Vec3] = []
        for bi, b in enumerate(bones):
            pid = int(b["parent"])
            fr0 = b["frames"][f0]
            fr1 = b["frames"][f1]
            p0 = fr0["pos"]
            p1 = fr1["pos"]
            p: Vec3 = (
                p0[0] + alpha * (p1[0] - p0[0]),
                p0[1] + alpha * (p1[1] - p0[1]),
                p0[2] + alpha * (p1[2] - p0[2]),
            )
            q = _q_slerp(tuple(fr0["quat"]), tuple(fr1["quat"]), alpha)  # type: ignore[arg-type]
            rloc = _q_to_mat(q)
            if pid < 0:
                wm_frame.append(rloc)
                wp_frame.append(p)
            else:
                wm_frame.append(_m_mul(wm_frame[pid], rloc))
                rp = _m_vec(wm_frame[pid], p)
                wp_frame.append(_v_add(wp_frame[pid], rp))
            bname = b["name"]
            world_mats[bname].append(wm_frame[bi])
            world_pos[bname].append(wp_frame[bi])

    return ref_mats, world_mats, world_pos


def write_caf_from_donor(donor: DonorCaf, ctrl_out: dict[int, list[tuple[int, float, float, float, float, float, float, float]]]) -> bytes:
    """Serialize a CryEngine NCAion v0x750 .caf preserving donor chunk order and bone list."""
    sample_keys = next(iter(ctrl_out.values()))
    n_frames = len(sample_keys)

    chunks_raw: list[tuple[int, int, int, bytes]] = []
    for cid, cv, ctrl_id in donor.ctrl_order:
        keys = ctrl_out[ctrl_id]
        buf = bytearray(8 + len(keys) * 32)
        struct.pack_into("<II", buf, 0, len(keys), ctrl_id)
        for idx, k in enumerate(keys):
            struct.pack_into("<ifffffff", buf, 8 + idx * 32, *k)
        chunks_raw.append((0xCCCC000D, cv, cid, bytes(buf)))

    # Motion header chunk 0xcccc0014: keep original flags while updating frame count & Bip01 key0 qw
    motion_buf = bytearray(donor.motion_blob)
    if len(motion_buf) >= 20:
        bip01_cid = zlib.crc32(b"Bip01") & 0xFFFFFFFF
        bip01_keys = ctrl_out.get(bip01_cid)
        struct.pack_into("<I", motion_buf, 0, n_frames)
        if bip01_keys:
            qw_val = bip01_keys[0][7]
            struct.pack_into("<f", motion_buf, 16, qw_val)
    chunks_raw.append((0xCCCC0014, donor.motion_ver, donor.motion_id, bytes(motion_buf)))

    # Timing chunk 0xcccc000e: secs_per_tick=1/4800, ticks_per_frame=160, range=[0..nFrames-1]
    timing_buf = bytearray(donor.timing_blob)
    if len(timing_buf) >= 68:
        struct.pack_into("<fii", timing_buf, 16, 1.0 / 4800.0, 160, 0)
        struct.pack_into("<iii", timing_buf, 56, 0, max(0, n_frames - 1), 0)
    chunks_raw.append((0xCCCC000E, donor.timing_ver, donor.timing_id, bytes(timing_buf)))

    chunks_raw.append((0xCCCC0005, donor.bones_ver, donor.bones_id, donor.bones_blob))

    offset = 20
    table: list[tuple[int, int, int, int]] = []
    body = bytearray()
    for ctype, cver, cid, blob in chunks_raw:
        table.append((ctype, cver, offset, cid))
        body.extend(blob)
        offset += len(blob)

    header = struct.pack("<8sIII", b"NCAion\x00\x00", donor.file_type, donor.file_ver, offset)
    tbl_bytes = bytearray(4 + len(table) * 16)
    struct.pack_into("<I", tbl_bytes, 0, len(table))
    for i, entry in enumerate(table):
        struct.pack_into("<IIII", tbl_bytes, 4 + i * 16, *entry)
    return header + bytes(body) + bytes(tbl_bytes)


def retarget_aion2_to_caf(
    a2_anim: dict,
    cgf: CgfSkeleton,
    donor: DonorCaf,
    *,
    is_flying: bool = False,
    trim_tail_idle: bool = False,
    max_duration: float | None = None,
) -> tuple[bytes, dict]:
    """Retarget an exported Aion 2 UE5 AnimMontage/Sequence JSON onto an Aion 4.8 CGF+CAF skeleton."""
    a2_duration = float(a2_anim.get("duration", 0.0))
    seg_start = float(a2_anim.get("animStartTime", 0.0))
    seg_end = float(a2_anim.get("animEndTime", a2_duration))
    if seg_end <= seg_start:
        seg_end = a2_duration if a2_duration > 0.0 else max(0.0, (int(a2_anim.get("numFrames", 1)) - 1) / 30.0)
    play_rate = abs(float(a2_anim.get("animPlayRate", 1.0)))
    if play_rate < 1e-4:
        play_rate = 1.0
    eff_dur = max(1.0 / 30.0, (seg_end - seg_start) / play_rate)
    if max_duration is not None and float(max_duration) > 0.25 and eff_dur > float(max_duration):
        eff_dur = float(max_duration)
        seg_end = seg_start + eff_dur * play_rate
    n_out = max(2, int(round(eff_dur * 30.0)) + 1)
    sample_times = [seg_start + (i * (seg_end - seg_start) / max(1, n_out - 1)) for i in range(n_out)]

    ue_ref_mats, ue_world_mats, ue_world_pos = _compute_ue5_world_frames(a2_anim, sample_times)
    ue_name_to_idx = {b["name"]: b["index"] for b in a2_anim["bones"]}

    # UE5 bind world positions for anatomical child vectors & leg scaling
    ue_ref_pos: list[Vec3] = []
    for bi, b in enumerate(a2_anim["bones"]):
        pid = int(b["parent"])
        p = tuple(float(v) for v in b["refPos"])  # type: ignore[arg-type]
        if pid < 0:
            ue_ref_pos.append(p)  # type: ignore[arg-type]
        else:
            rp = _m_vec(ue_ref_mats[pid], p)  # type: ignore[arg-type]
            ue_ref_pos.append(_v_add(ue_ref_pos[pid], rp))

    # Build rest-pose alignment matrices R_align(t) mapping CGF bone vectors -> UE5-in-Cry bone vectors
    align_mats: dict[str, Mat3] = {}
    for t_name, (t_child, s_child) in PRIMARY_CHILD_PAIRS.items():
        s_name = AION48_TO_AION2_BONES.get(t_name)
        if not s_name or s_name not in ue_name_to_idx or s_child not in ue_name_to_idx:
            continue
        if t_name not in cgf.name_to_idx or t_child not in cgf.name_to_idx:
            continue
        ti = cgf.name_to_idx[t_name]
        tci = cgf.name_to_idx[t_child]
        si = ue_name_to_idx[s_name]
        sci = ue_name_to_idx[s_child]
        u_dst = _v_sub(cgf.world_bind_pos[tci], cgf.world_bind_pos[ti])
        u_src_cry = _ue_pos_to_cry(_v_sub(ue_ref_pos[sci], ue_ref_pos[si]))
        align_mats[t_name] = _rot_between_vectors(u_dst, u_src_cry)

    # Precompute R_src_bind_cry(s)^T @ (R_align(t) @ R_dst_bind_cry(t))? Easier:
    # R_dst_world(t, f) = (R_src_cry(s, f) @ R_src_bind_cry(s)^T) @ (R_align(t) @ R_dst_bind_cry(t))
    aligned_bind_dst: dict[str, Mat3] = {}
    src_bind_cry_t: dict[str, Mat3] = {}
    for s_name, t_name in AION2_TO_AION48_BONES.items():
        if s_name not in ue_name_to_idx or t_name not in cgf.name_to_idx:
            continue
        si = ue_name_to_idx[s_name]
        ti = cgf.name_to_idx[t_name]
        s_bind_cry = _ue_mat_to_cry(ue_ref_mats[si])
        src_bind_cry_t[t_name] = _m_t(s_bind_cry)
        ra = align_mats.get(t_name, _IDENT3)
        aligned_bind_dst[t_name] = _m_mul(ra, cgf.world_bind_mats[ti])

    # Leg length ratio (Pelvis -> Foot) for vertical grounding accuracy
    def _dist(a: Vec3, b: Vec3) -> float:
        return _v_len(_v_sub(a, b))

    a2_leg = _dist(ue_ref_pos[ue_name_to_idx["Bip001-L-Thigh"]], ue_ref_pos[ue_name_to_idx["Bip001-L-Calf"]]) + _dist(
        ue_ref_pos[ue_name_to_idx["Bip001-L-Calf"]], ue_ref_pos[ue_name_to_idx["Bip001-L-Foot"]]
    )
    a48_leg = _dist(cgf.world_bind_pos[cgf.name_to_idx["Bip01 L Thigh"]], cgf.world_bind_pos[cgf.name_to_idx["Bip01 L Calf"]]) + _dist(
        cgf.world_bind_pos[cgf.name_to_idx["Bip01 L Calf"]], cgf.world_bind_pos[cgf.name_to_idx["Bip01 L Foot"]]
    )
    leg_scale = a48_leg / max(1e-4, a2_leg)

    # First pass: compute desired CryEngine world rotation & local rotation for every CGF bone at every frame
    local_rots_all: dict[int, list[Quat]] = {}
    local_pos_all: dict[int, list[Vec3]] = {}
    prev_q: dict[int, Quat] = {}

    # Track non-mapped bone base local poses from donor CAF (frame 0)
    donor_f0_pos: dict[int, Vec3] = {}
    donor_f0_q: dict[int, Quat] = {}
    for bi in range(len(cgf.names)):
        cid = cgf.ctrl_ids[bi]
        keys = donor.ctrl_keys.get(cid)
        if keys:
            _, px, py, pz, qx, qy, qz, qw = keys[0]
            donor_f0_pos[bi] = (px, py, pz)
            donor_f0_q[bi] = _q_conj(_q_norm((qx, qy, qz, qw)))
        else:
            donor_f0_pos[bi] = (0.0, 0.0, 0.0)
            donor_f0_q[bi] = (0.0, 0.0, 0.0, 1.0)

    # Compute local rotations frame-by-frame in parent-first order (CGF indices are topological: parent < child)
    world_mats_frame: list[list[Mat3]] = []
    for f in range(n_out):
        wm_f: list[Mat3] = [_IDENT3] * len(cgf.names)
        for bi, t_name in enumerate(cgf.names):
            pid = cgf.parents[bi]
            p_mat = wm_f[pid] if pid >= 0 else _IDENT3
            s_name = AION48_TO_AION2_BONES.get(t_name)
            if s_name and s_name in ue_world_mats and t_name in aligned_bind_dst:
                s_cry = _ue_mat_to_cry(ue_world_mats[s_name][f])
                delta = _m_mul(s_cry, src_bind_cry_t[t_name])
                w_mat = _m_mul(delta, aligned_bind_dst[t_name])
            else:
                w_mat = _m_mul(p_mat, _q_to_mat(donor_f0_q[bi]))
            wm_f[bi] = w_mat
            r_loc = _m_mul(_m_t(p_mat), w_mat)
            q_loc = _mat_to_q(r_loc)
            pq = prev_q.get(bi)
            if pq is not None and (pq[0] * q_loc[0] + pq[1] * q_loc[1] + pq[2] * q_loc[2] + pq[3] * q_loc[3]) < 0.0:
                q_loc = (-q_loc[0], -q_loc[1], -q_loc[2], -q_loc[3])
            prev_q[bi] = q_loc
            local_rots_all.setdefault(bi, []).append(q_loc)
        world_mats_frame.append(wm_f)

    # Second pass: compute FK with Bip01.pos = (0,0,0) to ground Bip01.z accurately and track UE5 horizontal motion
    bip001_0 = _ue_pos_to_cry(ue_world_pos["Bip001"][0])
    # Horizontal displacement clamp (max 35cm from origin so server hitbox & character don't desync visually)
    max_horiz = 35.0
    toe_l_idx = cgf.name_to_idx["Bip01 L Toe0"]
    toe_r_idx = cgf.name_to_idx["Bip01 R Toe0"]
    foot_l_idx = cgf.name_to_idx["Bip01 L Foot"]
    foot_r_idx = cgf.name_to_idx["Bip01 R Foot"]

    bip01_positions: list[Vec3] = []
    raw_max_horiz = 0.0
    max_jump_z = 0.0
    for f in range(n_out):
        # Local translations for all non-root bones are donor_f0_pos
        wp: list[Vec3] = [(0.0, 0.0, 0.0)] * len(cgf.names)
        for bi in range(len(cgf.names)):
            pid = cgf.parents[bi]
            if pid < 0:
                wp[bi] = (0.0, 0.0, 0.0)
            else:
                rp = _m_vec(world_mats_frame[f][pid], donor_f0_pos[bi])
                wp[bi] = _v_add(wp[pid], rp)

        if is_flying:
            hip_z = donor_f0_pos[0][2] + (ue_world_pos["Bip001"][f][2] - ue_world_pos["Bip001"][0][2]) * leg_scale
        else:
            # Target floor offset from UE5 lowest foot/toe point at this frame (~0cm planted, >0 if jumping)
            ue_min_z = min(
                ue_world_pos["Bip001-L-Toe0"][f][2],
                ue_world_pos["Bip001-R-Toe0"][f][2],
                ue_world_pos["Bip001-L-Foot"][f][2] - 10.0,
                ue_world_pos["Bip001-R-Foot"][f][2] - 10.0,
            )
            max_jump_z = max(max_jump_z, max(0.0, ue_min_z))
            a48_rel_min_z = min(wp[toe_l_idx][2], wp[toe_r_idx][2])
            desired_foot_z = max(-2.0, min(120.0, ue_min_z))
            hip_z = desired_foot_z - a48_rel_min_z
        # Track UE5 Bip001 horizontal displacement scaled cleanly with max 35cm clamp
        bip001_f = _ue_pos_to_cry(ue_world_pos["Bip001"][f])
        dx = (bip001_f[0] - bip001_0[0]) * leg_scale
        dy = (bip001_f[1] - bip001_0[1]) * leg_scale
        horiz = math.hypot(dx, dy)
        raw_max_horiz = max(raw_max_horiz, horiz)
        if horiz > max_horiz and horiz > 1e-6:
            scale = max_horiz / horiz
            dx *= scale
            dy *= scale
        bip01_positions.append((dx, dy, hip_z))

    # Smooth return-to-origin envelope on final 25% of frames when a dash/lunge ends far from origin,
    # preventing CryEngine from snapping the character back to (0,0) when blending into idle.
    end_horiz = math.hypot(bip01_positions[-1][0], bip01_positions[-1][1]) if bip01_positions else 0.0
    eased_return = False
    if end_horiz > 10.0 and n_out >= 8:
        eased_return = True
        fade_start = int(n_out * 0.75)
        span = max(1, (n_out - 1) - fade_start)
        for f in range(fade_start, n_out):
            t = (f - fade_start) / span
            w = 0.5 * (1.0 + math.cos(math.pi * t))
            px, py, pz = bip01_positions[f]
            bip01_positions[f] = (px * w, py * w, pz)

    # Build ctrl_id -> CryEngine CAF keys (stored with conjugated local quaternion!)
    ctrl_out: dict[int, list[tuple[int, float, float, float, float, float, float, float]]] = {}
    for bi in range(len(cgf.names)):
        cid = cgf.ctrl_ids[bi]
        keys: list[tuple[int, float, float, float, float, float, float, float]] = []
        for f in range(n_out):
            px, py, pz = bip01_positions[f] if bi == 0 else donor_f0_pos[bi]
            qx, qy, qz, qw = _q_conj(local_rots_all[bi][f])
            keys.append((f * 160, px, py, pz, qx, qy, qz, qw))
        ctrl_out[cid] = keys

    # Ensure every controller in donor CAF gets populated (even if any extra bone isn't in CGF)
    for _, _, cid in donor.ctrl_order:
        if cid not in ctrl_out:
            dkeys = donor.ctrl_keys[cid]
            px, py, pz, qx, qy, qz, qw = dkeys[0][1:]
            ctrl_out[cid] = [(f * 160, px, py, pz, qx, qy, qz, qw) for f in range(n_out)]

    caf_bytes = write_caf_from_donor(donor, ctrl_out)
    meta = {
        "num_frames": n_out,
        "duration": round((n_out - 1) / 30.0, 6),
        "sample_times": sample_times,
        "ue_world_pos": ue_world_pos,
        "raw_max_horiz_cm": round(raw_max_horiz, 1),
        "end_horiz_cm": round(end_horiz, 1),
        "max_jump_z_cm": round(max_jump_z, 1),
        "eased_return": eased_return,
    }
    return caf_bytes, meta


def verify_compiled_caf(
    caf_bytes: bytes,
    cgf: CgfSkeleton,
    a2_anim: dict,
    sample_times: list[float],
    hitpoint_time: float,
    *,
    donor: DonorCaf | None = None,
    is_flying: bool = False,
    ue_world_pos: dict[str, list[Vec3]] | None = None,
    max_arm_leg_err_deg: float = 5.0,
    max_spine_err_deg: float = 25.0,
) -> dict:
    """Re-parse written CAF and verify structural integrity, bone lengths, grounding, and FK alignment."""
    parsed = parse_caf_bytes(cgf.pc, "verify.caf", caf_bytes)
    n_frames = len(next(iter(parsed.ctrl_keys.values())))
    assert n_frames == len(sample_times), f"Frame count mismatch: {n_frames} != {len(sample_times)}"

    # Check timing chunk global range & bone CRCs
    gstart, gend, _ = struct.unpack_from("<iii", parsed.timing_blob, 56)
    assert gstart == 0 and gend == n_frames - 1, f"Bad GlobalRange [{gstart}..{gend}] for n_frames={n_frames}"
    for b in parsed.bones:
        expected_cid = zlib.crc32(b.encode("ascii")) & 0xFFFFFFFF
        assert expected_cid in parsed.ctrl_keys, f"Missing controller CRC for bone {b}"

    # Validate unit quaternions, finiteness & hemisphere continuity
    for cid, keys in parsed.ctrl_keys.items():
        assert len(keys) == n_frames
        prev = None
        for idx, (t, px, py, pz, qx, qy, qz, qw) in enumerate(keys):
            assert t == idx * 160
            vals = (px, py, pz, qx, qy, qz, qw)
            assert all(math.isfinite(v) for v in vals), f"Non-finite key at ctrl {cid} frame {idx}"
            qn = math.sqrt(qx * qx + qy * qy + qz * qz + qw * qw)
            assert abs(qn - 1.0) < 1e-3, f"Unnormalized quat {qn} at ctrl {cid} frame {idx}"
            if prev is not None:
                dot = prev[0] * qx + prev[1] * qy + prev[2] * qz + prev[3] * qw
                assert dot >= -1e-4, f"Quaternion hemisphere flip dot={dot:.4f} at ctrl {cid} frame {idx}"
            prev = (qx, qy, qz, qw)

    # FK verification across key frames: 0, hit_frame, mid, end
    if ue_world_pos is None:
        _, _, ue_world_pos = _compute_ue5_world_frames(a2_anim, sample_times)
    dur = (n_frames - 1) / 30.0
    hit_f = max(0, min(n_frames - 1, int(round(hitpoint_time * 30.0))))
    check_frames = sorted({0, hit_f, n_frames // 2, n_frames - 1})

    # Reference bone segment lengths (prefer donor frame-0 local lengths when available)
    ref_lengths = {}
    for bi in range(1, len(cgf.names)):
        pid = cgf.parents[bi]
        donor_len = None
        if donor is not None:
            d_keys = donor.ctrl_keys.get(cgf.ctrl_ids[bi])
            if d_keys:
                donor_len = _v_len(d_keys[0][1:4])
        ref_lengths[bi] = donor_len if donor_len is not None else _v_len(_v_sub(cgf.world_bind_pos[bi], cgf.world_bind_pos[pid]))

    idx_head = cgf.name_to_idx["Bip01 Head"]
    idx_pelvis = cgf.name_to_idx["Bip01 Pelvis"]
    idx_toe_l = cgf.name_to_idx["Bip01 L Toe0"]
    idx_toe_r = cgf.name_to_idx["Bip01 R Toe0"]

    max_err_deg = 0.0
    worst_limb = ""
    max_len_err = 0.0
    frame_reports = {}

    for f in check_frames:
        wp: list[Vec3] = [(0.0, 0.0, 0.0)] * len(cgf.names)
        wq: list[Quat] = [(0.0, 0.0, 0.0, 1.0)] * len(cgf.names)
        for bi in range(len(cgf.names)):
            pid = cgf.parents[bi]
            cid = cgf.ctrl_ids[bi]
            keys = parsed.ctrl_keys.get(cid)
            if keys:
                _, px, py, pz, qx, qy, qz, qw = keys[f]
                p, q = (px, py, pz), _q_conj((qx, qy, qz, qw))
            else:
                p, q = (0.0, 0.0, 0.0), (0.0, 0.0, 0.0, 1.0)
            if pid < 0:
                wp[bi], wq[bi] = p, q
            else:
                rp = _q_rot(wq[pid], p)
                wp[bi] = _v_add(wp[pid], rp)
                wq[bi] = _q_mul(wq[pid], q)
                seg_len = _v_len(_v_sub(wp[bi], wp[pid]))
                if keys and cgf.names[bi].startswith("Bip01") and ref_lengths[bi] > 1.0:
                    max_len_err = max(max_len_err, abs(seg_len - ref_lengths[bi]))

        head_z = wp[idx_head][2]
        pelvis_z = wp[idx_pelvis][2]
        min_foot_z = min(wp[idx_toe_l][2], wp[idx_toe_r][2])
        ue_head_z = ue_world_pos["Bip001-Head"][f][2]
        ue_pelvis_z = ue_world_pos["Bip001-Pelvis"][f][2]
        ue_min_foot_z = min(ue_world_pos["Bip001-L-Toe0"][f][2], ue_world_pos["Bip001-R-Toe0"][f][2])
        if ue_head_z > ue_pelvis_z + 20.0:
            assert head_z > pelvis_z + 10.0, f"Frame {f}: character inverted (head_z={head_z:.1f}, pelvis_z={pelvis_z:.1f})"
        if ue_min_foot_z < ue_pelvis_z - 25.0:
            assert min_foot_z < pelvis_z - 15.0, f"Frame {f}: feet too high (min_foot_z={min_foot_z:.1f}, pelvis_z={pelvis_z:.1f})"
        if not is_flying:
            expected_ue_min_z = max(
                -2.0,
                min(
                    120.0,
                    min(
                        ue_world_pos["Bip001-L-Toe0"][f][2],
                        ue_world_pos["Bip001-R-Toe0"][f][2],
                        ue_world_pos["Bip001-L-Foot"][f][2] - 10.0,
                        ue_world_pos["Bip001-R-Foot"][f][2] - 10.0,
                    ),
                ),
            )
            assert abs(min_foot_z - expected_ue_min_z) < 18.0, (
                f"Frame {f}: foot grounding mismatch (min_foot_z={min_foot_z:.1f} vs expected {expected_ue_min_z:.1f})"
            )

        limb_errs = {}
        for t_a, t_b, s_a, s_b in FK_CHECK_LIMBS:
            va = wp[cgf.name_to_idx[t_a]]
            vb = wp[cgf.name_to_idx[t_b]]
            ua = _v_sub(vb, va)
            ub = _ue_pos_to_cry(_v_sub(ue_world_pos[s_b][f], ue_world_pos[s_a][f]))
            cos_a = max(-1.0, min(1.0, _v_dot(_v_norm(ua), _v_norm(ub))))
            ang = math.degrees(math.acos(cos_a))
            label = f"{t_a}->{t_b}"
            limb_errs[label] = round(ang, 2)
            is_spine = ("Spine" in t_a or "Spine" in t_b or "Head" in t_b)
            limit = max_spine_err_deg if is_spine else max_arm_leg_err_deg
            assert ang <= limit, f"Limb angular error {ang:.2f} deg exceeds {limit} deg on {label}@f{f}"
            if ang > max_err_deg:
                max_err_deg = ang
                worst_limb = f"{label}@f{f}"

        frame_reports[f] = {
            "head_z": round(head_z, 2),
            "pelvis_z": round(pelvis_z, 2),
            "min_toe_z": round(min_foot_z, 2),
            "l_hand": [round(x, 2) for x in wp[cgf.name_to_idx["Bip01 L Hand"]]],
            "r_hand": [round(x, 2) for x in wp[cgf.name_to_idx["Bip01 R Hand"]]],
            "limb_errs_deg": limb_errs,
        }

    len_limit = 0.05 if donor is not None else 1.5
    assert max_len_err < len_limit, f"Bone length distortion detected: {max_len_err:.3f} cm"

    return {
        "pc": cgf.pc,
        "frames": n_frames,
        "duration": round(dur, 4),
        "max_len_err_cm": round(max_len_err, 4),
        "max_limb_err_deg": round(max_err_deg, 2),
        "worst_limb": worst_limb,
        "frame_reports": frame_reports,
    }


def infer_hitpoint_time(
    a2_anim: dict,
    explicit_hitpoint: float | None = None,
    *,
    sound_shot_times: list[float] | None = None,
    fx_release_time: float | None = None,
) -> float:
    """Infer primary release/impact time (seconds) from Sound cues, AnimMontage notifies, FX, or hand extension."""
    hp, _ = infer_hitpoint_with_source(
        a2_anim,
        explicit_hitpoint,
        sound_shot_times=sound_shot_times,
        fx_release_time=fx_release_time,
    )
    return hp


def infer_hitpoint_with_source(
    a2_anim: dict,
    explicit_hitpoint: float | None = None,
    *,
    sound_shot_times: list[float] | None = None,
    fx_release_time: float | None = None,
) -> tuple[float, str]:
    """Return (hitpoint_seconds, source_label) combining official Aion 2 Sound, Montage, FX, and FK hand peak."""
    duration = float(a2_anim.get("duration", 0.0))
    seg_start = float(a2_anim.get("animStartTime", 0.0))
    seg_end = float(a2_anim.get("animEndTime", duration))
    if seg_end <= seg_start:
        seg_end = duration
    play_rate = max(1e-4, abs(float(a2_anim.get("animPlayRate", 1.0))))
    eff_dur = max(0.1, (seg_end - seg_start) / play_rate)

    if explicit_hitpoint is not None:
        return round(max(0.05, min(eff_dur - 0.05, float(explicit_hitpoint))), 6), "explicit"

    # 1. Official Aion 2 _Sound.uasset shot/impact cue timestamps in active window [0.12s, 0.85*eff_dur]
    valid_snd = sorted(
        float(t)
        for t in (sound_shot_times or [])
        if 0.12 <= float(t) <= min(eff_dur - 0.06, eff_dur * 0.85)
    )
    if valid_snd:
        # For two-strike sound combos, prefer primary strike or peak follow-up inside first 65% of clip
        idx = 1 if len(valid_snd) >= 2 and valid_snd[0] < 0.22 and valid_snd[1] <= eff_dur * 0.65 else 0
        return round(valid_snd[idx], 6), "aion2_sound"

    # 2. AnimMontage notifies with clear priority:
    #   a) Explicit weapon shoot/shot events >= 0.12s (e.g. PC_Bow_Shoot_1P, PC_OR_Shot_1P)
    #   b) Weapon swing/slash/hit events >= 0.15s (e.g. PC_Gsword_Whs_, PC_Dagger_Whs_)
    #   c) Any other non-Vo / non-Footstep notify >= 0.12s
    notifies = a2_anim.get("notifies", [])
    shoot_times: list[float] = []
    swing_times: list[float] = []
    other_times: list[float] = []
    for n in notifies:
        t = float(n.get("time", -1.0))
        if t < seg_start or t > seg_end:
            continue
        rel_t = (t - seg_start) / play_rate
        if rel_t < 0.12 or rel_t > eff_dur * 0.85:
            continue
        nm = str(n.get("name", "")).lower()
        ev = str(n.get("event", "")).lower()
        if "footstep" in nm or "footstep" in ev or "_vo_" in ev:
            continue
        if any(k in ev for k in ("shoot", "shot")):
            shoot_times.append(rel_t)
        elif any(k in ev or k in nm for k in ("whs", "swing", "slash", "impact", "hit", "atk")) and not ev.startswith(("gf_spell", "gm_spell")):
            swing_times.append(rel_t)
        elif ev:
            other_times.append(rel_t)

    if shoot_times:
        return round(sorted(shoot_times)[0], 6), "montage_shoot"
    if swing_times:
        sw = sorted(swing_times)
        idx = 1 if len(sw) >= 2 and sw[1] <= eff_dur * 0.65 else 0
        return round(sw[idx], 6), "montage_swing"
    if other_times:
        return round(sorted(other_times)[0], 6), "montage_notify"

    # 3. _Fx.uasset primary release burst timestamp
    if fx_release_time is not None and 0.10 <= float(fx_release_time) <= min(eff_dur - 0.06, eff_dur * 0.82):
        return round(float(fx_release_time), 6), "aion2_fx"

    # 4. Fallback: frame with maximum forward hand extension (+Y_ue) in [0.15s, 0.70*eff_dur]
    n_src = int(a2_anim.get("numFrames", 1))
    sample_times = [seg_start + (i * (seg_end - seg_start) / max(1, n_src - 1)) for i in range(n_src)]
    _, _, ue_pos = _compute_ue5_world_frames(a2_anim, sample_times)
    best_t = min(0.40, eff_dur * 0.40)
    best_y = -1e9
    for idx, t in enumerate(sample_times):
        rel_t = (t - seg_start) / play_rate
        if 0.15 <= rel_t <= eff_dur * 0.70:
            hand_y = max(ue_pos["Bip001-L-Hand"][idx][1], ue_pos["Bip001-R-Hand"][idx][1])
            if hand_y > best_y:
                best_y = hand_y
                best_t = rel_t
    return round(best_t, 6), "hand_extension"


def analyze_aion2_anim(
    a2_anim: dict,
    *,
    sound_shot_times: list[float] | None = None,
    fx_release_time: float | None = None,
    endure_end_ms: int = 0,
) -> dict:
    """Audit an exported Aion 2 UE5 montage for hitpoint timing, root displacement, leaps, flips, and idle tail."""
    duration = float(a2_anim.get("duration", 0.0))
    seg_start = float(a2_anim.get("animStartTime", 0.0))
    seg_end = float(a2_anim.get("animEndTime", duration))
    if seg_end <= seg_start:
        seg_end = duration
    play_rate = max(1e-4, abs(float(a2_anim.get("animPlayRate", 1.0))))
    eff_dur = round(max(1.0 / 30.0, (seg_end - seg_start) / play_rate), 6)

    hp_time, hp_src = infer_hitpoint_with_source(
        a2_anim,
        sound_shot_times=sound_shot_times,
        fx_release_time=fx_release_time,
    )

    n_src = max(2, int(a2_anim.get("numFrames", 2)))
    step = max(1, n_src // 45)
    sample_times = [seg_start + (i * (seg_end - seg_start) / max(1, n_src - 1)) for i in range(0, n_src, step)]
    if sample_times[-1] < seg_end:
        sample_times.append(seg_end)
    _, _, ue_pos = _compute_ue5_world_frames(a2_anim, sample_times)

    b0 = ue_pos["Bip001"][0]
    raw_max_horiz = 0.0
    max_jump_z = 0.0
    has_flip = False
    for idx in range(len(sample_times)):
        bf = ue_pos["Bip001"][idx]
        raw_max_horiz = max(raw_max_horiz, math.hypot(bf[0] - b0[0], bf[1] - b0[1]))
        min_z = min(
            ue_pos["Bip001-L-Toe0"][idx][2],
            ue_pos["Bip001-R-Toe0"][idx][2],
            ue_pos["Bip001-L-Foot"][idx][2] - 10.0,
            ue_pos["Bip001-R-Foot"][idx][2] - 10.0,
        )
        max_jump_z = max(max_jump_z, max(0.0, min_z))
        if ue_pos["Bip001-Head"][idx][2] <= ue_pos["Bip001-Pelvis"][idx][2] + 20.0:
            has_flip = True
    end_b = ue_pos["Bip001"][-1]
    end_horiz = math.hypot(end_b[0] - b0[0], end_b[1] - b0[1])

    flags: list[str] = []
    if raw_max_horiz > 80.0:
        flags.append("dash_root_clamped")
    if end_horiz > 15.0:
        flags.append("return_eased")
    if max_jump_z > 50.0:
        flags.append("leap")
    if has_flip:
        flags.append("acrobatic_flip")

    # Trim oversized standing-idle tail (>2.2s clips whose Design EndureEnd finishes much earlier)
    trimmed_dur = eff_dur
    if eff_dur > 2.2 and endure_end_ms > 0:
        cand = round(max(hp_time + 0.45, (endure_end_ms / 1000.0) + 0.55), 4)
        if cand + 0.35 < eff_dur:
            trimmed_dur = cand
            flags.append("tail_trimmed")

    out: dict = {
        "animation_length": trimmed_dur,
        "hitpoint_time": round(min(hp_time, max(0.12, trimmed_dur - 0.08)), 6),
        "hitpoint_source": hp_src,
        "raw_max_horiz_cm": round(raw_max_horiz, 1),
        "end_horiz_cm": round(end_horiz, 1),
        "max_jump_z_cm": round(max_jump_z, 1),
        "has_flip": has_flip,
        "flags": flags,
    }
    if trimmed_dur < eff_dur:
        out["max_duration"] = trimmed_dur
    return out
