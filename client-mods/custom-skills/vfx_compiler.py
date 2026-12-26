"""Aion 4.8 FXC, PRT, and namelist index compiler & inspector."""
from __future__ import annotations

import struct
from dataclasses import dataclass
from pathlib import Path

from pak_ops import read_pak

FXC_HEADER_SIZE = 15
FXC_RECORD_SIZE = 1394
PRT_HEADER_SIZE = 15
PRT_RECORD_SIZE = 2235


def aion_hash(name: str) -> int:
    """CryEngine / Aion reflected CRC32 (init 0, no final XOR, uppercase ASCII)."""
    crc = 0
    for byte in name.upper().encode("ascii"):
        crc ^= byte
        for _ in range(8):
            crc = (crc >> 1) ^ 0xEDB88320 if (crc & 1) else (crc >> 1)
    return crc & 0xFFFFFFFF


def _read_cstr(buf: bytes | bytearray, start: int, length: int) -> str:
    chunk = bytes(buf[start : start + length])
    return chunk.split(b"\x00", 1)[0].decode("ascii", "replace")


def _write_cstr(buf: bytearray, start: int, length: int, text: str) -> None:
    encoded = text.encode("ascii")
    if len(encoded) >= length:
        raise ValueError(f"String {text!r} exceeds fixed {length - 1}-byte field")
    buf[start : start + length] = encoded + b"\x00" * (length - len(encoded))


@dataclass
class FxcRecord:
    raw: bytearray

    @property
    def name(self) -> str:
        return _read_cstr(self.raw, 0, 64)

    @name.setter
    def name(self, value: str) -> None:
        _write_cstr(self.raw, 0, 64, value)

    @property
    def bone(self) -> str:
        return _read_cstr(self.raw, 64, 64)

    @bone.setter
    def bone(self, value: str) -> None:
        _write_cstr(self.raw, 64, 64, value)

    @property
    def prt_ref(self) -> str:
        return _read_cstr(self.raw, 128, 256)

    @prt_ref.setter
    def prt_ref(self, value: str) -> None:
        _write_cstr(self.raw, 128, 256, value)

    @property
    def shader_ref(self) -> str:
        return _read_cstr(self.raw, 384, 64)

    @shader_ref.setter
    def shader_ref(self, value: str) -> None:
        _write_cstr(self.raw, 384, 64, value)

    @property
    def start_delay(self) -> float:
        return struct.unpack_from("<f", self.raw, 592)[0]

    @start_delay.setter
    def start_delay(self, value: float) -> None:
        struct.pack_into("<f", self.raw, 592, float(value))

    @property
    def duration(self) -> float:
        return struct.unpack_from("<f", self.raw, 596)[0]

    @duration.setter
    def duration(self, value: float) -> None:
        struct.pack_into("<f", self.raw, 596, float(value))

    @property
    def scale(self) -> float:
        return struct.unpack_from("<f", self.raw, 600)[0]

    @scale.setter
    def scale(self, value: float) -> None:
        struct.pack_into("<f", self.raw, 600, float(value))


class FxcFile:
    def __init__(self, version: int, unk: int, records: list[FxcRecord]):
        self.version = version
        self.unk = unk
        self.records = records

    @classmethod
    def parse(cls, data: bytes) -> "FxcFile":
        if data[:3] != b"FXC":
            raise ValueError("Invalid FXC magic")
        version, unk, count = struct.unpack_from("<III", data, 3)
        expected = FXC_HEADER_SIZE + count * FXC_RECORD_SIZE
        if len(data) != expected:
            raise ValueError(f"Unexpected FXC length {len(data)} != {expected}")
        recs = [
            FxcRecord(bytearray(data[FXC_HEADER_SIZE + i * FXC_RECORD_SIZE : FXC_HEADER_SIZE + (i + 1) * FXC_RECORD_SIZE]))
            for i in range(count)
        ]
        return cls(version, unk, recs)

    def to_bytes(self) -> bytes:
        header = b"FXC" + struct.pack("<III", self.version, self.unk, len(self.records))
        return header + b"".join(bytes(r.raw) for r in self.records)


@dataclass
class PrtRecord:
    raw: bytearray

    @property
    def name(self) -> str:
        return _read_cstr(self.raw, 0, 64)

    @name.setter
    def name(self, value: str) -> None:
        _write_cstr(self.raw, 0, 64, value)

    @property
    def texture(self) -> str:
        return _read_cstr(self.raw, 64, 64)

    @texture.setter
    def texture(self, value: str) -> None:
        _write_cstr(self.raw, 64, 64, value)

    @property
    def mesh(self) -> str:
        return _read_cstr(self.raw, 128, 64)

    @mesh.setter
    def mesh(self, value: str) -> None:
        _write_cstr(self.raw, 128, 64, value)

    @property
    def sub_prt_ref(self) -> str:
        return _read_cstr(self.raw, 384, 64)

    @sub_prt_ref.setter
    def sub_prt_ref(self, value: str) -> None:
        _write_cstr(self.raw, 384, 64, value)

    @property
    def sound(self) -> str:
        return _read_cstr(self.raw, 0x85E, 64)

    @sound.setter
    def sound(self, value: str) -> None:
        _write_cstr(self.raw, 0x85E, 64, value)

    @property
    def start_color(self) -> tuple[float, float, float, float]:
        return struct.unpack_from("<4f", self.raw, 0x3BC)

    @start_color.setter
    def start_color(self, rgba: tuple[float, float, float, float]) -> None:
        struct.pack_into("<4f", self.raw, 0x3BC, *rgba)

    @property
    def end_color(self) -> tuple[float, float, float, float]:
        return struct.unpack_from("<4f", self.raw, 0x3CC)

    @end_color.setter
    def end_color(self, rgba: tuple[float, float, float, float]) -> None:
        struct.pack_into("<4f", self.raw, 0x3CC, *rgba)

    @property
    def scales(self) -> tuple[float, ...]:
        return struct.unpack_from("<6f", self.raw, 0x4F8)

    @scales.setter
    def scales(self, vals: tuple[float, ...]) -> None:
        struct.pack_into("<6f", self.raw, 0x4F8, *vals)


class PrtFile:
    def __init__(self, version: int, unk: int, records: list[PrtRecord]):
        self.version = version
        self.unk = unk
        self.records = records

    @classmethod
    def parse(cls, data: bytes) -> "PrtFile":
        if data[:3] != b"CRY":
            raise ValueError("Invalid PRT magic")
        version, unk, count = struct.unpack_from("<III", data, 3)
        expected = PRT_HEADER_SIZE + count * PRT_RECORD_SIZE
        if len(data) != expected:
            raise ValueError(f"Unexpected PRT length {len(data)} != {expected}")
        recs = [
            PrtRecord(bytearray(data[PRT_HEADER_SIZE + i * PRT_RECORD_SIZE : PRT_HEADER_SIZE + (i + 1) * PRT_RECORD_SIZE]))
            for i in range(count)
        ]
        return cls(version, unk, recs)

    def to_bytes(self) -> bytes:
        header = b"CRY" + struct.pack("<III", self.version, self.unk, len(self.records))
        return header + b"".join(bytes(r.raw) for r in self.records)


@dataclass
class IndexBucket:
    flag: int
    file_hash: int
    entries: list[tuple[int, int]]  # (record_hash, rv)


class NamelistIndex:
    """Lossless reader/writer for fxc/namelist_fxc.index and prt/namelist_prt.index."""

    def __init__(self, header: bytes, count_offset: int, buckets: list[IndexBucket], tail: bytes):
        self.header = bytearray(header)
        self.count_offset = count_offset
        self.buckets = buckets
        self.tail = tail

    @classmethod
    def parse_fxc(cls, raw: bytes) -> "NamelistIndex":
        return cls._parse(raw, header_len=22, count_offset=10)

    @classmethod
    def parse_prt(cls, raw: bytes) -> "NamelistIndex":
        return cls._parse(raw, header_len=4, count_offset=2)

    @classmethod
    def _parse(cls, raw: bytes, header_len: int, count_offset: int) -> "NamelistIndex":
        bucket_count = struct.unpack_from("<H", raw, count_offset)[0]
        pos = header_len
        buckets: list[IndexBucket] = []
        for _ in range(bucket_count):
            flag, cnt, fh = struct.unpack_from("<HHI", raw, pos)
            pos += 8
            entries = [struct.unpack_from("<II", raw, pos + j * 8) for j in range(cnt)]
            pos += cnt * 8
            buckets.append(IndexBucket(flag=flag, file_hash=fh, entries=entries))
        return cls(raw[:header_len], count_offset, buckets, raw[pos:])

    def find_bucket(self, file_stem: str) -> IndexBucket | None:
        fh = aion_hash(file_stem)
        for bucket in self.buckets:
            if bucket.file_hash == fh:
                return bucket
        return None

    def upsert_bucket(
        self,
        new_file_stem: str,
        donor_file_stem: str,
        old_to_new_records: dict[str, str],
    ) -> None:
        donor_bucket = self.find_bucket(donor_file_stem)
        donor_rvs = {rh: rv for rh, rv in donor_bucket.entries} if donor_bucket else {}
        flag = donor_bucket.flag if donor_bucket else 1

        new_fh = aion_hash(new_file_stem)
        entries = sorted(
            ((aion_hash(new_name), donor_rvs.get(aion_hash(old_name), 0)) for old_name, new_name in old_to_new_records.items()),
            key=lambda item: item[0],
        )
        updated = IndexBucket(flag=flag, file_hash=new_fh, entries=entries)
        self.buckets = [b for b in self.buckets if b.file_hash != new_fh]
        self.buckets.append(updated)
        self.buckets.sort(key=lambda b: b.file_hash)

    def to_bytes(self) -> bytes:
        hdr = bytearray(self.header)
        struct.pack_into("<H", hdr, self.count_offset, len(self.buckets))
        out = [bytes(hdr)]
        for bucket in self.buckets:
            out.append(struct.pack("<HHI", bucket.flag, len(bucket.entries), bucket.file_hash))
            for rh, rv in bucket.entries:
                out.append(struct.pack("<II", rh, rv))
        out.append(self.tail)
        return b"".join(out)


def _replace_prefix_ci(text: str, old_prefix: str, new_prefix: str) -> str:
    if text.lower().startswith(old_prefix.lower()):
        return new_prefix + text[len(old_prefix) :]
    return text


def _remap_record_name(old_name: str, old_stem: str, new_stem: str, max_len: int = 63) -> str:
    """Remap a CryEngine stem.suffix record name while guaranteeing <= max_len ASCII bytes."""
    replaced = _replace_prefix_ci(old_name, old_stem, new_stem)
    if len(replaced.encode("ascii")) <= max_len:
        return replaced
    suffix = replaced[len(new_stem) + 1 :] if "." in replaced else replaced
    tag = f"_{aion_hash(old_name):08x}"
    prefix = f"{new_stem}."
    keep = max(1, max_len - len(prefix) - len(tag))
    return f"{prefix}{suffix[:keep]}{tag}"


_MAJOR_FXC_PHASES = {
    "cast", "fire", "ammo", "hit", "hit_ex", "hit_ex1", "pre", "interval",
    "cast_ori", "fire_ori", "interval_ori", "cast_2", "cast_3",
    "cast_skeleton", "fire_skeleton", "ammo_skeleton", "hit_skeleton", "hit_human",
}


def _fxc_phase_of_header(rec: FxcRecord) -> str | None:
    if rec.prt_ref or rec.bone or "." not in rec.name:
        return None
    tail = rec.name.rsplit(".", 1)[-1].lower()
    if tail in _MAJOR_FXC_PHASES:
        if tail.startswith("cast"):
            return "cast"
        if tail.startswith("fire"):
            return "fire"
        if tail.startswith("ammo"):
            return "ammo"
        if tail.startswith("hit"):
            return "hit"
        return tail
    return None


def clone_fxc_library(
    donor_bytes: bytes,
    donor_stem: str,
    new_stem: str,
    prt_stem_map: dict[str, str],
    bone_overrides: dict[str, str] | None = None,
    *,
    merge_cast_into_fire: bool = False,
    sync_fire_hitpoint: float | None = None,
    sync_cast_duration: float | None = None,
    fxc_scale_mul: float | None = None,
) -> tuple[bytes, dict[str, str]]:
    """Clone an FXC file under a new library name, remapping PRT references and syncing phase timings."""
    fxc = FxcFile.parse(donor_bytes)
    bone_overrides = bone_overrides or {}
    old_to_new: dict[str, str] = {}
    new_records: list[FxcRecord] = []

    for rec in fxc.records:
        cloned = FxcRecord(bytearray(rec.raw))
        old_name = rec.name
        new_name = _remap_record_name(old_name, donor_stem, new_stem)
        cloned.name = new_name
        old_to_new[old_name] = new_name

        if old_name in bone_overrides:
            cloned.bone = bone_overrides[old_name]

        prt_ref = rec.prt_ref
        if prt_ref and "." in prt_ref:
            ref_stem = prt_ref.split(".", 1)[0]
            for old_prt, new_prt in prt_stem_map.items():
                if ref_stem.lower() == old_prt.lower():
                    cloned.prt_ref = _remap_record_name(prt_ref, old_prt, new_prt)
                    break

        if fxc_scale_mul is not None and cloned.prt_ref and "sound" not in cloned.name.lower():
            if cloned.scale > 0.0:
                cloned.scale = round(cloned.scale * fxc_scale_mul, 4)

        new_records.append(cloned)

    # Partition records into phase spans [(phase_name, header_idx, children_list)]
    spans: list[tuple[str, FxcRecord, list[FxcRecord]]] = []
    cur_phase = "root"
    cur_hdr: FxcRecord | None = None
    cur_children: list[FxcRecord] = []
    for rec in new_records:
        ph = _fxc_phase_of_header(rec)
        if ph is not None:
            if cur_hdr is not None:
                spans.append((cur_phase, cur_hdr, cur_children))
            cur_phase = ph
            cur_hdr = rec
            cur_children = []
        else:
            if cur_hdr is None:
                cur_hdr = rec
            else:
                cur_children.append(rec)
    if cur_hdr is not None:
        spans.append((cur_phase, cur_hdr, cur_children))

    # Optional: on instant skills (cast_duration == 0), move non-UI/non-looping-sound .cast emitters into the primary .fire group
    if merge_cast_into_fire:
        fire_span = next((s for s in spans if s[0] == "fire"), None)
        cast_span = next((s for s in spans if s[0] == "cast"), None)
        if fire_span is not None and cast_span is not None:
            kept_cast: list[FxcRecord] = []
            moved_to_fire: list[FxcRecord] = []
            target_window = max(0.12, (sync_fire_hitpoint or 0.4) * 0.65)
            cast_vis_delays = [
                c.start_delay for c in cast_span[2]
                if c.prt_ref and "sound" not in c.name.lower() and "cast_ui" not in c.prt_ref.lower()
            ]
            max_cd = max(cast_vis_delays, default=0.0)
            for c in cast_span[2]:
                nl = c.name.lower()
                pl = c.prt_ref.lower()
                if c.prt_ref and "sound" not in nl and "cast_ui" not in pl:
                    if max_cd > target_window and c.start_delay > 0.0:
                        c.start_delay = round(c.start_delay * (target_window / max_cd), 4)
                    if c.duration <= 0.0 or c.duration > 1.8:
                        c.duration = 1.2
                    moved_to_fire.append(c)
                else:
                    kept_cast.append(c)
            cast_span[2][:] = kept_cast
            fire_span[2][:0] = moved_to_fire

    # Sync .fire child delays so late fire bursts (authored for 0.8s..1.2s donor motions) align with Aion 2 hitpoint_time
    if sync_fire_hitpoint is not None and sync_fire_hitpoint > 0.0:
        for ph, hdr, children in spans:
            if ph != "fire":
                continue
            vis_delays = [c.start_delay for c in children if c.prt_ref and "sound" not in c.name.lower()]
            max_fd = max(vis_delays, default=0.0)
            if max_fd > sync_fire_hitpoint + 0.05:
                ratio = sync_fire_hitpoint / max_fd
                for c in children:
                    if c.start_delay > 0.0:
                        c.start_delay = round(c.start_delay * ratio, 4)

    # Sync .cast child delays for casted skills (e.g. 1.0s cast_duration on a donor authored for 3.0s..4.0s cast)
    if sync_cast_duration is not None and sync_cast_duration > 0.0:
        max_allowed = sync_cast_duration * 0.65
        for ph, hdr, children in spans:
            if ph != "cast":
                continue
            if hdr.duration > sync_cast_duration + 0.5:
                hdr.duration = round(sync_cast_duration + 0.4, 4)
            vis_delays = [c.start_delay for c in children if c.prt_ref and "sound" not in c.name.lower()]
            max_cd = max(vis_delays, default=0.0)
            if max_cd > max_allowed and max_cd > 1e-4:
                ratio = max_allowed / max_cd
                for c in children:
                    if c.start_delay > 0.0:
                        c.start_delay = round(c.start_delay * ratio, 4)
                    if c.duration > sync_cast_duration + 0.5:
                        c.duration = round(sync_cast_duration + 0.3, 4)

    # Ensure .hit child effects trigger promptly on impact (<= 0.08s delay)
    for ph, hdr, children in spans:
        if ph == "hit":
            for c in children:
                if c.start_delay > 0.08:
                    c.start_delay = round(min(0.05, c.start_delay * 0.25), 4)

    rebuilt: list[FxcRecord] = []
    for _, hdr, children in spans:
        rebuilt.append(hdr)
        rebuilt.extend(children)

    return FxcFile(fxc.version, fxc.unk, rebuilt).to_bytes(), old_to_new


def _apply_vibrant_colorize(
    rgba: tuple[float, float, float, float],
    norm_rgb: tuple[float, float, float],
    has_tinted_tex: bool,
) -> tuple[float, float, float, float]:
    sr, sg, sb, sa = rgba
    mx = max(sr, sg, sb)
    if mx <= 1e-3:
        return (0.0, 0.0, 0.0, sa)
    mn = min(sr, sg, sb)
    v = min(1.0, mx / 255.0)
    white_w = ((mn / mx) ** 2) * (0.60 if has_tinted_tex else 0.35)
    nr, ng, nb = norm_rgb
    if has_tinted_tex:
        # Texture is already tinted to norm_rgb; keep vertex color bright so additive multiply (Tex * Vert) stays vivid
        r = (nr * 0.45 + 255.0 * 0.55) * (1.0 - white_w) + 255.0 * white_w
        g = (ng * 0.45 + 255.0 * 0.55) * (1.0 - white_w) + 255.0 * white_w
        b = (nb * 0.45 + 255.0 * 0.55) * (1.0 - white_w) + 255.0 * white_w
    else:
        # 3D CGF mesh or untextured emitter relies on vertex color for its hue
        r = nr * (1.0 - white_w) + 255.0 * white_w
        g = ng * (1.0 - white_w) + 255.0 * white_w
        b = nb * (1.0 - white_w) + 255.0 * white_w
    return (
        max(0.0, min(255.0, r * v)),
        max(0.0, min(255.0, g * v)),
        max(0.0, min(255.0, b * v)),
        sa,
    )


def clone_prt_library(
    donor_bytes: bytes,
    donor_stem: str,
    new_stem: str,
    texture_remap: dict[str, str] | None = None,
    colorize_rgb: tuple[float, float, float] | None = None,
    color_mul: tuple[float, float, float, float] | None = None,
    scale_mul: float | None = None,
    prt_stem_map: dict[str, str] | None = None,
) -> tuple[bytes, dict[str, str], list[str]]:
    """Clone a PRT file under a new library name with sub-PRT remapping, texture retargeting, vibrant tinting, and scaling."""
    prt = PrtFile.parse(donor_bytes)
    texture_remap_ci = {k.lower().replace("/", "\\"): v for k, v in (texture_remap or {}).items()}
    stem_map = dict(prt_stem_map or {donor_stem: new_stem})
    stem_map.setdefault(donor_stem, new_stem)
    old_to_new: dict[str, str] = {}
    referenced_textures: list[str] = []
    new_records: list[PrtRecord] = []

    norm_rgb: tuple[float, float, float] | None = None
    if colorize_rgb is not None:
        peak = max(float(colorize_rgb[0]), float(colorize_rgb[1]), float(colorize_rgb[2]), 1.0)
        norm_rgb = (
            float(colorize_rgb[0]) * 255.0 / peak,
            float(colorize_rgb[1]) * 255.0 / peak,
            float(colorize_rgb[2]) * 255.0 / peak,
        )

    for rec in prt.records:
        cloned = PrtRecord(bytearray(rec.raw))
        old_name = rec.name
        new_name = _remap_record_name(old_name, donor_stem, new_stem)
        cloned.name = new_name
        old_to_new[old_name] = new_name

        # Remap chained/spawned sub-PRT emitter reference at offset 384..448
        sub_ref = rec.sub_prt_ref
        if sub_ref and "." in sub_ref:
            sub_stem = sub_ref.split(".", 1)[0]
            for old_ps, new_ps in stem_map.items():
                if sub_stem.lower() == old_ps.lower():
                    cloned.sub_prt_ref = _remap_record_name(sub_ref, old_ps, new_ps)
                    break

        tex = rec.texture
        has_tinted_tex = False
        if tex:
            norm = tex.lower().replace("/", "\\")
            if norm in texture_remap_ci:
                cloned.texture = texture_remap_ci[norm]
                has_tinted_tex = True
            referenced_textures.append(cloned.texture)

        if norm_rgb is not None:
            cloned.start_color = _apply_vibrant_colorize(cloned.start_color, norm_rgb, has_tinted_tex)
            cloned.end_color = _apply_vibrant_colorize(cloned.end_color, norm_rgb, has_tinted_tex)

        if color_mul is not None:
            rm, gm, bm, am = color_mul
            sr, sg, sb, sa = cloned.start_color
            er, eg, eb, ea = cloned.end_color
            cloned.start_color = (
                max(0.0, min(255.0, sr * rm)),
                max(0.0, min(255.0, sg * gm)),
                max(0.0, min(255.0, sb * bm)),
                max(0.0, min(255.0, sa * am)),
            )
            cloned.end_color = (
                max(0.0, min(255.0, er * rm)),
                max(0.0, min(255.0, eg * gm)),
                max(0.0, min(255.0, eb * bm)),
                max(0.0, min(255.0, ea * am)),
            )

        if scale_mul is not None:
            cloned.scales = tuple(v * scale_mul if v > 0.0 else v for v in cloned.scales)

        new_records.append(cloned)

    return PrtFile(prt.version, prt.unk, new_records).to_bytes(), old_to_new, referenced_textures


def inspect_fx_library(meshes_pak: Path, fxc_name: str) -> dict:
    """Return structured FXC -> PRT -> texture/mesh/sound inspection data for a donor FXC."""
    stem = Path(fxc_name).stem.lower()
    with read_pak(meshes_pak) as zf:
        by_lower = {n.lower(): n for n in zf.namelist()}
        fxc_key = by_lower.get(f"fxc/{stem}.fxc")
        if fxc_key is None:
            raise FileNotFoundError(f"FXC not found in {meshes_pak}: fxc/{stem}.fxc")
        fxc = FxcFile.parse(zf.read(fxc_key))
        prt_stems = sorted({
            r.prt_ref.split(".", 1)[0].lower()
            for r in fxc.records
            if r.prt_ref and "." in r.prt_ref
        })
        prts: dict[str, list[dict]] = {}
        for ps in prt_stems:
            pkey = by_lower.get(f"prt/{ps}.prt")
            if pkey is None:
                continue
            pfile = PrtFile.parse(zf.read(pkey))
            prts[pkey] = [
                {
                    "name": pr.name,
                    "texture": pr.texture,
                    "mesh": pr.mesh,
                    "sound": pr.sound,
                    "start_color": [round(x, 2) for x in pr.start_color],
                    "end_color": [round(x, 2) for x in pr.end_color],
                }
                for pr in pfile.records
            ]
        return {
            "fxc_file": fxc_key,
            "records": [
                {
                    "name": r.name,
                    "bone": r.bone,
                    "prt_ref": r.prt_ref,
                    "shader_ref": r.shader_ref,
                }
                for r in fxc.records
            ],
            "prt_files": prts,
        }
