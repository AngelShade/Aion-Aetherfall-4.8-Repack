"""Generate v12 custom 100% additive CryTek v0x750/0x744 flowing blade CGFs + pre-tinted DDS textures.

Verified against `CGRCAionMaterial_Flow.crycg` and `AionMaterial_Flow.csi`:
  - `AionMaterial_Flow` does NOT multiply output RGB by `Ambient.rgb` (only `Ambient.a`
    multiplies alpha), so ALL tier colors MUST be pre-tinted directly into `$Diffuse` DDS.
  - Default `RendState` is `SRC_ALPHA ONE_MINUS_SRC_ALPHA` (`PRT bl=0`), allowing true
    darkening obsidian alpha-blended whole-weapon aura sheaths (`af_dark_sheath.cgf`).
  - `uv.y` runs `0` (hilt `Y=0`) -> `v_tiles` (tip `Y=-100 cm`); positive `Diffuse_SpeedY`
    scrolls patterns continuously hilt -> tip with zero reset when `%TYPE_USEAGETIME` (0x200)
    is cleared (`+0x0cc = 0x000`).

Generates 3 weapon-agnostic double-sided CGFs under `meshes/`:
  - `af_dark_sheath.cgf`: volumetric curved counter-spiraling obsidian mist ribbons wrapping
    the entire weapon (`Y = [+8, -108] cm`), radiating outward for real whole-weapon dark aura.
  - `af_helix_double.cgf`: tight blade-hugging twin energy spiral + two gently twisted edge
    streams (`Y = [0, -100] cm`) for unbroken Power-Shard-style handle-to-tip glow.
  - `af_helix_bolt.cgf`: 3 tight blade-hugging continuous lightning coils (`Y = [0, -100] cm`)
    with minimal organic meander — ZERO sideways spikes poking off the blade.

Generates 16 seamless POT A8R8G8B8 DDS textures under `textures/`:
  - `af_dark_t09, t12, t15, t20.dds` (256x512, seamless U & V obsidian mist + rim veins)
  - `af_stream_t03, t05, t07, t09, t12, t15, t20.dds` (256x512, seamless V plasma edge streams)
  - `af_bolt_t07, t09, t12, t15, t20.dds` (256x512, seamless V razor-sharp forked lightning)
"""
from __future__ import annotations

import math
import os
import pathlib
import random
import struct
import sys
import tempfile

import numpy as np
from PIL import Image, ImageDraw, ImageFilter

ROOT = pathlib.Path(__file__).resolve().parents[2]
MOD_DIR = pathlib.Path(__file__).resolve().parent
MESH_DIR = MOD_DIR / "meshes"
TEX_DIR = MOD_DIR / "textures"

sys.path.insert(0, str(ROOT / "client-mods" / "expanded-warehouse"))
sys.path.insert(0, str(ROOT / "client-mods" / "custom-skills"))

import codec  # noqa: E402
from dds_util import encode_rgba_to_dds  # noqa: E402
from pak_ops import DEFAULT_CLIENT  # noqa: E402

Vert = tuple[float, float, float, float, float, float]
UV = tuple[float, float]
Face = tuple[int, int, int]


def _normalize(v: tuple[float, float, float]) -> tuple[float, float, float]:
    ln = math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
    if ln <= 1e-8:
        return (1.0, 0.0, 0.0)
    return (v[0] / ln, v[1] / ln, v[2] / ln)


def _cross(a: tuple[float, float, float], b: tuple[float, float, float]) -> tuple[float, float, float]:
    return (
        a[1] * b[2] - a[2] * b[1],
        a[2] * b[0] - a[0] * b[2],
        a[0] * b[1] - a[1] * b[0],
    )


def _append_ribbon_strand(
    verts: list[Vert],
    uvs: list[UV],
    faces: list[Face],
    *,
    turns: float,
    segments: int,
    r_start: float,
    r_end: float,
    r_bulge: float,
    half_width: float,
    y_start: float,
    y_end: float,
    v_tiles: float,
    phase: float,
    v_offset: float = 0.0,
    ang_jitter: float = 0.0,
    rad_jitter: float = 0.0,
    y_jitter: float = 0.0,
    rng: random.Random | None = None,
) -> None:
    centers: list[tuple[float, float, float]] = []
    for i in range(segments + 1):
        t = i / segments
        env = math.sin(t * math.pi)
        ang = phase + t * turns * 2.0 * math.pi
        r = r_start * (1.0 - t) + r_end * t + r_bulge * env
        y = y_start * (1.0 - t) + y_end * t
        if rng is not None and 0 < i < segments:
            ang += rng.uniform(-ang_jitter, ang_jitter)
            r = max(2.2, r + rng.uniform(-rad_jitter, rad_jitter) * env)
            y += rng.uniform(-y_jitter, y_jitter)
        centers.append((r * math.cos(ang), y, r * math.sin(ang)))

    base_v = len(verts)
    for i in range(segments + 1):
        t = i / segments
        p_prev = centers[max(0, i - 1)]
        p_next = centers[min(segments, i + 1)]
        tangent = _normalize((p_next[0] - p_prev[0], p_next[1] - p_prev[1], p_next[2] - p_prev[2]))
        radial = _normalize((centers[i][0], 0.0, centers[i][2]))
        side = _normalize(_cross(tangent, radial))
        env = 0.28 + 0.72 * math.sin(t * math.pi)
        hw = half_width * env
        if rng is not None and 0 < i < segments and rad_jitter > 0.0:
            hw *= rng.uniform(0.84, 1.18)
        cx, cy, cz = centers[i]
        nx, ny, nz = radial
        verts.append((cx - side[0] * hw, cy - side[1] * hw, cz - side[2] * hw, nx, ny, nz))
        verts.append((cx + side[0] * hw, cy + side[1] * hw, cz + side[2] * hw, nx, ny, nz))
        v_coord = t * v_tiles + v_offset
        uvs.append((0.0, v_coord))
        uvs.append((1.0, v_coord))

    for i in range(segments):
        a = base_v + i * 2
        b = a + 1
        c = a + 2
        d = a + 3
        faces.append((a, b, c))
        faces.append((b, d, c))
        faces.append((c, b, a))
        faces.append((c, d, b))


def _append_curved_sheath_ribbon(
    verts: list[Vert],
    uvs: list[UV],
    faces: list[Face],
    *,
    turns: float,
    segments: int,
    cols: int,
    arc_rad: float,
    r_start: float,
    r_mid: float,
    r_end: float,
    y_start: float,
    y_end: float,
    v_tiles: float,
    phase: float,
    v_offset: float,
    inward_only: bool = False,
) -> None:
    """Append a broad curved cylindrical-arc ribbon wrapping around the blade volume."""
    base_v = len(verts)
    for i in range(segments + 1):
        t = i / segments
        # Smooth bell profile: narrow at pommel/hilt, billowing along blade, pinched at trailing tip
        if t < 0.35:
            u = t / 0.35
            r = r_start + (r_mid - r_start) * math.sin(u * math.pi * 0.5)
        else:
            u = (t - 0.35) / 0.65
            r = r_end + (r_mid - r_end) * (0.5 + 0.5 * math.cos(u * math.pi))
        pinch = 0.24 + 0.76 * (math.sin(t * math.pi) ** 0.75)
        y = y_start * (1.0 - t) + y_end * t
        ang_c = phase + t * turns * 2.0 * math.pi
        v_coord = t * v_tiles + v_offset
        for j in range(cols + 1):
            frac = j / cols  # 0..1 across ribbon width
            ang = ang_c + (frac - 0.5) * arc_rad * pinch
            # Slight organic radial ripple so silhouette breathes instead of looking like a cone
            rr = r + 1.3 * math.sin(t * math.pi * 5.0 + frac * math.pi * 2.0) * math.sin(t * math.pi)
            nx = math.cos(ang)
            nz = math.sin(ang)
            verts.append((rr * nx, y, rr * nz, nx, 0.0, nz))
            uvs.append((frac, v_coord))

    stride = cols + 1
    for i in range(segments):
        for j in range(cols):
            a = base_v + i * stride + j
            b = a + 1
            c = a + stride
            d = c + 1
            if not inward_only:
                faces.append((a, b, c))
                faces.append((b, d, c))
            faces.append((c, b, a))
            faces.append((c, d, b))


def _build_dark_sheath_geom() -> tuple[list[Vert], list[UV], list[Face]]:
    verts: list[Vert] = []
    uvs: list[UV] = []
    faces: list[Face] = []
    # Exact v15 full-volume obsidian sheath (r_mid=13.8/20.8 cm, Y[+8,-108], double-sided 3584 faces).
    # Lives in dedicated slot 0x45 (`af_plus.dark.t*` / `af_plus.dark_out.t*`) so AetherfallCore 1.3.100
    # smoothly fades it in on weapon draw and smoothly fades it out when sheathed (0% in CharSelect/peace).
    for k, ph in enumerate((0.0, math.pi)):
        _append_curved_sheath_ribbon(
            verts, uvs, faces,
            turns=0.85, segments=56, cols=4, arc_rad=1.95,
            r_start=7.5, r_mid=13.8, r_end=1.6,
            y_start=6.0, y_end=-105.0, v_tiles=2.1,
            phase=ph, v_offset=k * 0.43,
            inward_only=False,
        )
    # Outer emanating obsidian shroud (exact v15 billowing silhouette)
    for k, ph in enumerate((math.pi * 0.5, math.pi * 1.5)):
        _append_curved_sheath_ribbon(
            verts, uvs, faces,
            turns=-0.65, segments=56, cols=4, arc_rad=1.75,
            r_start=11.0, r_mid=20.8, r_end=2.6,
            y_start=8.0, y_end=-108.0, v_tiles=1.75,
            phase=ph, v_offset=k * 0.51 + 0.19,
            inward_only=False,
        )
    return verts, uvs, faces


def _build_double_helix_geom() -> tuple[list[Vert], list[UV], list[Face]]:
    verts: list[Vert] = []
    uvs: list[UV] = []
    faces: list[Face] = []
    # Tight twin counter-phase plasma spirals wrapping blade cleanly hilt-to-tip
    for k, ph in enumerate((0.0, math.pi)):
        _append_ribbon_strand(
            verts, uvs, faces,
            turns=2.0, segments=96,
            r_start=9.0, r_end=4.0, r_bulge=1.5, half_width=1.95,
            y_start=0.0, y_end=-100.0, v_tiles=2.4,
            phase=ph, v_offset=k * 0.37,
        )
    # Gently twisted continuous edge streams hugging blade edges (Power Shard f_5_144 flow!)
    for k, ph in enumerate((math.pi * 0.5, math.pi * 1.5)):
        _append_ribbon_strand(
            verts, uvs, faces,
            turns=0.35, segments=64,
            r_start=6.4, r_end=2.7, r_bulge=1.1, half_width=2.15,
            y_start=0.0, y_end=-100.0, v_tiles=2.0,
            phase=ph, v_offset=k * 0.52 + 0.13,
        )
    return verts, uvs, faces


def _build_lightning_coil_geom() -> tuple[list[Vert], list[UV], list[Face]]:
    verts: list[Vert] = []
    uvs: list[UV] = []
    faces: list[Face] = []
    rng = random.Random(20261224)
    # 3 tight continuous lightning coils racing handle-to-tip (minimal meander, ZERO spikes!)
    for k in range(3):
        ph = k * (2.0 * math.pi / 3.0)
        _append_ribbon_strand(
            verts, uvs, faces,
            turns=2.25 if k < 2 else -1.55,
            segments=128,
            r_start=10.4, r_end=4.6, r_bulge=1.6, half_width=1.75,
            y_start=0.0, y_end=-100.0, v_tiles=3.2,
            phase=ph, v_offset=k * 0.31,
            ang_jitter=0.055, rad_jitter=0.85, y_jitter=0.35,
            rng=rng,
        )
    return verts, uvs, faces


def _pack_cgf_from_donor(
    donor_raw: bytes,
    node_name: str,
    verts: list[Vert],
    uvs: list[UV],
    faces: list[Face],
) -> bytes:
    """Clone donor header + chunks 0..3 verbatim, swap chunk[4] MeshChunk (0x744), rebuild table."""
    magic = donor_raw[:8]
    ftype, fver, toff = struct.unpack_from("<III", donor_raw, 8)
    nc = struct.unpack_from("<I", donor_raw, toff)[0]
    chunks = [struct.unpack_from("<IIII", donor_raw, toff + 4 + i * 16) for i in range(nc)]
    assert nc == 5 and chunks[4][0] == 0xCCCC0000 and chunks[4][1] == 0x744, f"Unexpected donor chunks: {chunks}"

    prefix = bytearray(donor_raw[: chunks[4][2]])
    node_off = chunks[2][2]
    nb = node_name.encode("ascii")[:63]
    prefix[node_off + 16 : node_off + 80] = nb + b"\x00" * (64 - len(nb))

    nv, ntv, nf = len(verts), len(uvs), len(faces)
    mesh_off = len(prefix)
    mesh_hdr = struct.pack("<9i", -859045888, 0x744, mesh_off, 4, 0, nv, ntv, nf, -1)
    v_bytes = b"".join(struct.pack("<6f", *v) for v in verts)
    f_bytes = b"".join(struct.pack("<5i", f[0], f[1], f[2], 0, 1) for f in faces)
    uv_bytes = b"".join(struct.pack("<2f", *uv) for uv in uvs)
    tf_bytes = b"".join(struct.pack("<3i", *f) for f in faces)
    mesh_chunk = mesh_hdr + v_bytes + f_bytes + uv_bytes + tf_bytes

    new_toff = mesh_off + len(mesh_chunk)
    prefix[:20] = magic + struct.pack("<III", ftype, fver, new_toff)
    new_table = bytearray(struct.pack("<I", nc))
    for i, (ct, cv, co, cid) in enumerate(chunks):
        new_table += struct.pack("<IIII", ct, cv, mesh_off if i == 4 else co, cid)
    return bytes(prefix) + mesh_chunk + bytes(new_table)


def _tileable_fbm(h: int, w: int, octaves: int = 5, base_freq: int = 4, seed: int = 101) -> np.ndarray:
    """Periodic 2D fBM in [0, 1] seamlessly tiling across BOTH X and Y."""
    rng = np.random.default_rng(seed)
    acc = np.zeros((h, w), dtype=np.float32)
    amp = 1.0
    total = 0.0
    for o in range(octaves):
        gh = max(2, min(h, base_freq * (2 ** o)))
        gw = max(2, min(w, max(2, (base_freq // 2)) * (2 ** o)))
        grid = rng.random((gh, gw), dtype=np.float32)
        pad = np.pad(grid, ((2, 2), (2, 2)), mode="wrap")
        im = Image.fromarray((pad * 255.0).astype(np.uint8), mode="L")
        up_h = int(round(h * (gh + 4) / gh))
        up_w = int(round(w * (gw + 4) / gw))
        arr = np.asarray(im.resize((up_w, up_h), Image.Resampling.BICUBIC), dtype=np.float32) / 255.0
        y0 = int(round(2 * h / gh))
        x0 = int(round(2 * w / gw))
        layer = arr[y0 : y0 + h, x0 : x0 + w]
        if layer.shape != (h, w):
            layer = np.asarray(Image.fromarray((layer * 255.0).astype(np.uint8)).resize((w, h), Image.Resampling.BICUBIC), dtype=np.float32) / 255.0
        acc += layer * amp
        total += amp
        amp *= 0.52
    acc /= max(total, 1e-6)
    mn, mx = float(acc.min()), float(acc.max())
    return (acc - mn) / max(mx - mn, 1e-6)


def _generate_dark_sheath_dds(
    name: str,
    *,
    seed: int,
    max_alpha: float,
    density_thresh: float,
    core_rgb: tuple[float, float, float],
    rim_rgb: tuple[float, float, float],
    rim_strength: float,
    w: int = 256,
    h: int = 512,
) -> bytes:
    """Seamless obsidian dark-aura ribbon (pitch-black core, torn wispy edges, subtle rim veins)."""
    n1 = _tileable_fbm(h, w, octaves=5, base_freq=6, seed=seed)
    n2 = _tileable_fbm(h, w, octaves=4, base_freq=12, seed=seed + 17)
    ys = np.linspace(0.0, 2.0 * math.pi, h, endpoint=False, dtype=np.float32)[:, None]
    xs = np.linspace(-1.0, 1.0, w, dtype=np.float32)[None, :]

    # Two undulating vertical dark plumes inside each curved ribbon with soft fade to 0 at edges
    sway = 0.24 * np.sin(ys * 2.0 + 0.4) + 0.14 * np.sin(ys * 3.0 + (n1 - 0.5) * 3.2)
    band = np.exp(-((np.abs(xs - sway) / 0.58) ** 2.2))
    wisps = np.clip((n1 * 0.58 + n2 * 0.42 - density_thresh) * 2.55, 0.0, 1.0)
    edge_fade = np.clip((1.0 - np.abs(xs)) / 0.24, 0.0, 1.0) ** 1.45
    alpha = np.clip(band * (0.35 + 0.85 * wisps) * edge_fade, 0.0, 1.0)
    # Tile vertically 3x before GaussianBlur so V=0 and V=h-1 wrap identically (no clamp seam)
    alpha_pad = np.concatenate([alpha, alpha, alpha], axis=0)
    alpha_pad = np.asarray(
        Image.fromarray((alpha_pad * 255.0).astype(np.uint8), mode="L").filter(ImageFilter.GaussianBlur(radius=1.2)),
        dtype=np.float32,
    ) / 255.0
    alpha = alpha_pad[h : 2 * h]
    # Keep gentle organic variation without a harsh pulsing bright/dark wave scrolling past
    row_mean = alpha.mean(axis=1)
    global_mean = float(row_mean.mean())
    if global_mean > 1e-4:
        k = np.linspace(-1.0, 1.0, 33, dtype=np.float32)
        kern = np.exp(-((k / 0.45) ** 2))
        kern /= kern.sum()
        pad_rm = np.pad(row_mean, (16, 16), mode="wrap")
        smooth_rm = np.convolve(pad_rm, kern, mode="valid")
        gain = np.clip((global_mean / np.maximum(smooth_rm, global_mean * 0.4)) ** 0.85, 0.76, 1.38)
        alpha = np.clip(alpha * gain[:, None], 0.0, 1.0)
    # Force strict zero-alpha border on left/right edges so ribbon edges never show hard seams
    alpha *= np.clip((0.96 - np.abs(xs)) / 0.18, 0.0, 1.0)

    # Keep vast majority of every wisp deep obsidian pitch-black ink with whisper-thin rim veins!
    vein = (np.abs(n2 - 0.52) < 0.05).astype(np.float32) * wisps
    rim_band = ((1.0 - alpha) ** 2.2) * np.clip(alpha * 3.0, 0.0, 1.0)
    rim = np.clip((rim_band * 1.15 + vein * 0.25) * rim_strength, 0.0, 1.0)
    r = np.clip(core_rgb[0] * (1.0 - rim) + rim_rgb[0] * rim, 0.0, 1.0)
    g = np.clip(core_rgb[1] * (1.0 - rim) + rim_rgb[1] * rim, 0.0, 1.0)
    b = np.clip(core_rgb[2] * (1.0 - rim) + rim_rgb[2] * rim, 0.0, 1.0)
    a = np.clip(alpha * max_alpha, 0.0, 1.0)
    rgba = np.rint(np.stack([r, g, b, a], axis=-1) * 255.0).astype(np.uint8)
    out = encode_rgba_to_dds(w, h, rgba.tobytes())
    (TEX_DIR / name).write_bytes(out)
    return out


def _generate_stream_dds(
    name: str,
    *,
    core_rgb: tuple[float, float, float],
    edge_rgb: tuple[float, float, float],
    dark_edge_rgb: tuple[float, float, float] | None = None,
    max_alpha: float = 0.85,
    seed: int = 301,
    w: int = 256,
    h: int = 512,
) -> bytes:
    """Pre-tinted seamless vertical-tiling plasma stream for BLEND_ALPHA (zero white blowout)."""
    xs = np.linspace(-1.0, 1.0, w, dtype=np.float32)[None, :]
    ys = np.linspace(0.0, 2.0 * math.pi, h, endpoint=False, dtype=np.float32)[:, None]
    n1 = _tileable_fbm(h, w, octaves=4, base_freq=8, seed=seed)

    wobble = 0.09 * np.sin(ys * 1.0 + 0.3) + 0.05 * np.sin(ys * 2.0 + 1.4) + (n1 - 0.5) * 0.10
    dx = np.abs(xs - wobble)
    core = np.exp(-((dx / 0.16) ** 2.0))
    halo = np.exp(-((dx / 0.44) ** 1.6)) * (0.86 + 0.14 * np.sin(ys * 3.0 + xs * 2.2))
    edge_fade = np.clip((0.96 - np.abs(xs)) / 0.22, 0.0, 1.0) ** 1.35
    pulse = 0.95 + 0.05 * np.sin(ys * 4.0)

    density = np.clip((core * 0.92 + halo * 0.68) * pulse * edge_fade, 0.0, 1.0)
    # Smooth residual row-alpha variance so scrolling energy flows silkily with no pulse wave
    d_mean = density.mean(axis=1)
    dg = float(d_mean.mean())
    if dg > 1e-4:
        gain = np.clip((dg / np.maximum(d_mean, dg * 0.5)) ** 0.85, 0.82, 1.25)
        density = np.clip(density * gain[:, None], 0.0, 1.0)
    mix_c = np.clip(core * 1.15, 0.0, 1.0)
    r = edge_rgb[0] * (1.0 - mix_c) + core_rgb[0] * mix_c
    g = edge_rgb[1] * (1.0 - mix_c) + core_rgb[1] * mix_c
    b = edge_rgb[2] * (1.0 - mix_c) + core_rgb[2] * mix_c

    if dark_edge_rgb is not None:
        # Frame the vivid plasma stream with a thin obsidian shadow halo for true dark-energy contrast!
        sh_band = np.exp(-((dx / 0.62) ** 1.8)) * edge_fade
        sh_w = np.clip((sh_band - core * 0.95) * 1.25, 0.0, 1.0) * (1.0 - core * 0.85)
        r = r * (1.0 - sh_w * 0.75) + dark_edge_rgb[0] * (sh_w * 0.75)
        g = g * (1.0 - sh_w * 0.75) + dark_edge_rgb[1] * (sh_w * 0.75)
        b = b * (1.0 - sh_w * 0.75) + dark_edge_rgb[2] * (sh_w * 0.75)
        density = np.maximum(density, sh_band * 0.62)

    a = np.clip(density * max_alpha, 0.0, 1.0)
    # Enforce strict zero alpha on texture U borders
    a *= np.clip((0.97 - np.abs(xs)) / 0.14, 0.0, 1.0)
    rgba = np.rint(np.stack([np.clip(r, 0, 1), np.clip(g, 0, 1), np.clip(b, 0, 1), a], axis=-1) * 255.0).astype(np.uint8)
    out = encode_rgba_to_dds(w, h, rgba.tobytes())
    (TEX_DIR / name).write_bytes(out)
    return out


def _generate_bolt_dds(
    name: str,
    *,
    seed: int,
    core_rgb: tuple[float, float, float],
    rim_rgb: tuple[float, float, float],
    dark_core: bool,
    max_alpha: float,
    thickness_scale: float = 1.0,
    w: int = 256,
    h: int = 512,
) -> bytes:
    """Pre-tinted seamless vertical-tiling forked lightning flowing lengthwise along V."""
    rng = random.Random(seed)
    # Render onto a 3*h canvas and crop [h:2*h] AFTER GaussianBlur so V=0 and V=h-1 match identically.
    img_dark = Image.new("L", (w, h * 3), 0)
    img_core = Image.new("L", (w, h * 3), 0)
    img_halo = Image.new("L", (w, h * 3), 0)
    dd = ImageDraw.Draw(img_dark)
    dc = ImageDraw.Draw(img_core)
    dh = ImageDraw.Draw(img_halo)

    def draw_chain(pts: list[tuple[float, float]], wd: int, wc: int, wh: int, vc: int, vh: int) -> None:
        for off in (-h, 0, h, 2 * h, 3 * h):
            shifted = [(x, y + off) for x, y in pts]
            if wd > 0:
                dd.line(shifted, fill=255, width=wd, joint="curve")
            dc.line(shifted, fill=vc, width=wc, joint="curve")
            dh.line(shifted, fill=vh, width=wh, joint="curve")

    n_seg = 64

    def periodic_wave(amp: float, freqs: tuple[int, ...], phase_spread: float = 2.0 * math.pi) -> list[float]:
        # Pure integer-harmonic Fourier sum => exact C-infinity wrap across y=0..h with ZERO center pinch!
        terms = [(k, rng.uniform(0.35, 1.0) / (k ** 0.55), rng.uniform(0.0, phase_spread)) for k in freqs]
        raw_vals = [
            sum(a * math.sin(k * (2.0 * math.pi * i / n_seg) + ph) for k, a, ph in terms)
            for i in range(n_seg)
        ]
        peak = max(max(abs(v) for v in raw_vals), 1e-6)
        vals = [w * 0.5 + (v / peak) * amp for v in raw_vals]
        vals.append(vals[0])  # exact closure at y = h
        return vals

    main_xs = periodic_wave(26.0, (1, 2, 3, 5, 8))
    main: list[tuple[float, float]] = [(main_xs[i], i * (h / n_seg)) for i in range(n_seg + 1)]
    tw = max(1, int(round(thickness_scale)))
    # Draw continuous closed loop by repeating the chain across 0, h, 2*h cleanly
    main_3h = [(main_xs[i % n_seg], i * (h / n_seg)) for i in range(n_seg * 3 + 1)]
    if dark_core:
        dd.line(main_3h, fill=255, width=int(round(4 * thickness_scale)), joint="curve")
    dc.line(main_3h, fill=255, width=max(2, int(round(4 * thickness_scale))), joint="curve")
    dh.line(main_3h, fill=225, width=max(10, int(round(22 * thickness_scale))), joint="curve")

    # Secondary twin braided arc wrapping periodically along the main arc (NO pinch at V=0/1!)
    twin_xs = periodic_wave(31.0, (1, 3, 4, 6, 9))
    twin_3h = [(twin_xs[i % n_seg], i * (h / n_seg)) for i in range(n_seg * 3 + 1)]
    dc.line(twin_3h, fill=230, width=max(2, int(round(3 * thickness_scale))), joint="curve")
    dh.line(twin_3h, fill=175, width=max(8, int(round(14 * thickness_scale))), joint="curve")

    # Tight forward-angling forks evenly staggered along the periodic loop (smooth energy density!)
    for idx_f, i in enumerate(range(0, n_seg, 4)):
        sx, sy = main[i]
        side = -1.0 if idx_f % 2 == 0 else 1.0
        fork = [(sx, sy)]
        fx, fy = sx, sy
        for _ in range(3):
            fx += side * rng.uniform(5.0, 11.0)
            fy += rng.uniform(11.0, 18.0)
            fork.append((max(22.0, min(w - 22.0, fx)), fy))
        draw_chain(fork, 0, max(1, tw + 1), max(6, int(round(9 * thickness_scale))), 225, 165)

    halo = np.asarray(img_halo.filter(ImageFilter.GaussianBlur(radius=5.2)), dtype=np.float32)[h : 2 * h] / 255.0
    core = np.asarray(img_core.filter(ImageFilter.GaussianBlur(radius=0.8)), dtype=np.float32)[h : 2 * h] / 255.0
    dark = (
        np.asarray(img_dark.filter(ImageFilter.GaussianBlur(radius=0.6)), dtype=np.float32)[h : 2 * h] / 255.0
        if dark_core
        else np.zeros((h, w), dtype=np.float32)
    )

    xs = np.linspace(-1.0, 1.0, w, dtype=np.float32)[None, :]
    x_fade = np.clip((0.96 - np.abs(xs)) / 0.16, 0.0, 1.0)
    halo *= x_fade
    core *= x_fade
    dark *= x_fade

    # Premul-style contrast inside BLEND_ALPHA: halo -> rim_rgb, bright edge -> core_rgb, center crack -> dark obsidian!
    r = rim_rgb[0] * halo * 1.15 + core_rgb[0] * core * 0.90
    g = rim_rgb[1] * halo * 1.15 + core_rgb[1] * core * 0.90
    b = rim_rgb[2] * halo * 1.15 + core_rgb[2] * core * 0.90
    if dark_core:
        # Punch crisp obsidian hairline inside the thickest spine of the bolt
        spine = np.clip((dark - 0.55) / 0.30, 0.0, 1.0) * 0.72
        r = r * (1.0 - spine) + 0.015 * spine
        g = g * (1.0 - spine) + 0.005 * spine
        b = b * (1.0 - spine) + 0.035 * spine
    a = np.clip(np.maximum(core * 1.0 + halo * 0.72, dark * 0.92) * max_alpha, 0.0, 1.0)
    a *= np.clip((0.97 - np.abs(xs)) / 0.12, 0.0, 1.0)
    rgba = np.rint(np.stack([np.clip(r, 0, 1), np.clip(g, 0, 1), np.clip(b, 0, 1), a], axis=-1) * 255.0).astype(np.uint8)
    out = encode_rgba_to_dds(w, h, rgba.tobytes())
    (TEX_DIR / name).write_bytes(out)
    return out


def _render_preview(
    items: list[tuple[str, list[Vert], list[Face], tuple[int, int, int]]],
    out_path: pathlib.Path,
) -> None:
    img = Image.new("RGB", (1440, 660), (22, 26, 38))
    draw = ImageDraw.Draw(img)
    col_w = 360
    for col, (title, verts, faces, color) in enumerate(items):
        ox = col * col_w + col_w // 2
        oy = 90
        sc = 4.5
        draw.polygon(
            [(ox - 16, oy), (ox + 16, oy), (ox + 12, oy + 400), (ox, oy + 455), (ox - 12, oy + 400)],
            fill=(110, 128, 158),
            outline=(180, 198, 224),
        )
        draw.line([(ox - 40, oy), (ox + 40, oy)], fill=(150, 165, 190), width=6)
        draw.text((ox - 140, 20), title, fill=(235, 240, 255))
        for a, b, c in faces:
            pa, pb, pc = verts[a], verts[b], verts[c]
            za = (pa[2] + pb[2] + pc[2]) / 3.0
            bright = 0.50 + 0.50 * max(0.0, min(1.0, (za + 20.0) / 40.0))
            col_rgb = tuple(int(min(255, ch * bright)) for ch in color)
            draw.polygon(
                [(ox + pa[0] * sc, oy - pa[1] * sc), (ox + pb[0] * sc, oy - pb[1] * sc), (ox + pc[0] * sc, oy - pc[1] * sc)],
                fill=col_rgb,
            )

    # 4th panel: combined t20 silhouette preview
    ox = 3 * col_w + col_w // 2
    oy = 90
    sc = 4.5
    draw.polygon(
        [(ox - 16, oy), (ox + 16, oy), (ox + 12, oy + 400), (ox, oy + 455), (ox - 12, oy + 400)],
        fill=(110, 128, 158),
        outline=(180, 198, 224),
    )
    draw.line([(ox - 40, oy), (ox + 40, oy)], fill=(150, 165, 190), width=6)
    draw.text((ox - 140, 20), "Combined v12 (dark+flow+coil)", fill=(235, 240, 255))
    for _, verts, faces, color in items:
        for a, b, c in faces:
            pa, pb, pc = verts[a], verts[b], verts[c]
            za = (pa[2] + pb[2] + pc[2]) / 3.0
            bright = 0.50 + 0.50 * max(0.0, min(1.0, (za + 20.0) / 40.0))
            col_rgb = tuple(int(min(255, ch * bright)) for ch in color)
            draw.polygon(
                [(ox + pa[0] * sc, oy - pa[1] * sc), (ox + pb[0] * sc, oy - pb[1] * sc), (ox + pc[0] * sc, oy - pc[1] * sc)],
                fill=col_rgb,
            )
    img.save(out_path)


def main() -> int:
    MESH_DIR.mkdir(parents=True, exist_ok=True)
    TEX_DIR.mkdir(parents=True, exist_ok=True)

    anim_pak = DEFAULT_CLIENT / "effects" / "effects_Animations.pak"
    with codec.read_pak(anim_pak) as zf:
        donor_raw = zf.read("share/cgf/helix.cgf")

    v_s, uv_s, f_s = _build_dark_sheath_geom()
    cgf_sheath = _pack_cgf_from_donor(donor_raw, "af_dark_sheath", v_s, uv_s, f_s)
    (MESH_DIR / "af_dark_sheath.cgf").write_bytes(cgf_sheath)

    v_d, uv_d, f_d = _build_double_helix_geom()
    cgf_double = _pack_cgf_from_donor(donor_raw, "af_helix_double", v_d, uv_d, f_d)
    (MESH_DIR / "af_helix_double.cgf").write_bytes(cgf_double)

    v_b, uv_b, f_b = _build_lightning_coil_geom()
    cgf_bolt = _pack_cgf_from_donor(donor_raw, "af_helix_bolt", v_b, uv_b, f_b)
    (MESH_DIR / "af_helix_bolt.cgf").write_bytes(cgf_bolt)

    # 4 dark obsidian whole-weapon sheath textures (seamless U & V, BLEND_ALPHA darkening!)
    dark_specs = [
        ("af_dark_t09.dds", dict(seed=901, max_alpha=0.45, density_thresh=0.40, core_rgb=(0.012, 0.020, 0.048), rim_rgb=(0.12, 0.48, 0.85), rim_strength=0.28)),
        ("af_dark_t12.dds", dict(seed=902, max_alpha=0.78, density_thresh=0.30, core_rgb=(0.008, 0.003, 0.022), rim_rgb=(0.42, 0.12, 0.85), rim_strength=0.32)),
        ("af_dark_t15.dds", dict(seed=903, max_alpha=0.88, density_thresh=0.24, core_rgb=(0.006, 0.003, 0.018), rim_rgb=(0.24, 0.42, 0.96), rim_strength=0.36)),
        ("af_dark_t20.dds", dict(seed=904, max_alpha=0.95, density_thresh=0.19, core_rgb=(0.004, 0.001, 0.012), rim_rgb=(0.60, 0.20, 0.95), rim_strength=0.40)),
    ]
    for nm, kw in dark_specs:
        raw = _generate_dark_sheath_dds(nm, **kw)
        print(f"  tex {nm:20s} {len(raw):7d} B")

    # 7 pre-tinted silky blade-hugging energy stream textures (seamless V)
    stream_specs = [
        ("af_stream_t03.dds", dict(seed=303, core_rgb=(0.76, 0.94, 1.00), edge_rgb=(0.38, 0.72, 0.95), dark_edge_rgb=None, max_alpha=0.62)),
        ("af_stream_t05.dds", dict(seed=305, core_rgb=(0.55, 1.00, 0.84), edge_rgb=(0.14, 0.78, 0.72), dark_edge_rgb=None, max_alpha=0.70)),
        ("af_stream_t07.dds", dict(seed=307, core_rgb=(1.00, 0.82, 0.34), edge_rgb=(0.94, 0.34, 0.06), dark_edge_rgb=None, max_alpha=0.78)),
        ("af_stream_t09.dds", dict(seed=309, core_rgb=(0.62, 0.95, 1.00), edge_rgb=(0.10, 0.58, 0.98), dark_edge_rgb=(0.02, 0.06, 0.16), max_alpha=0.82)),
        ("af_stream_t12.dds", dict(seed=312, core_rgb=(0.82, 0.42, 1.00), edge_rgb=(0.44, 0.08, 0.86), dark_edge_rgb=(0.02, 0.005, 0.05), max_alpha=0.86)),
        ("af_stream_t15.dds", dict(seed=315, core_rgb=(0.52, 0.88, 1.00), edge_rgb=(0.36, 0.22, 0.96), dark_edge_rgb=(0.015, 0.005, 0.04), max_alpha=0.88)),
        ("af_stream_t20.dds", dict(seed=320, core_rgb=(1.00, 0.78, 0.26), edge_rgb=(0.58, 0.16, 0.96), dark_edge_rgb=(0.01, 0.003, 0.03), max_alpha=0.92)),
    ]
    for nm, kw in stream_specs:
        raw = _generate_stream_dds(nm, **kw)
        print(f"  tex {nm:20s} {len(raw):7d} B")

    # 5 pre-tinted continuous razor-sharp forked lightning textures (seamless V)
    bolt_specs = [
        ("af_bolt_t07.dds", dict(seed=707, core_rgb=(1.00, 0.86, 0.42), rim_rgb=(0.95, 0.42, 0.08), dark_core=False, max_alpha=0.68, thickness_scale=0.85)),
        ("af_bolt_t09.dds", dict(seed=709, core_rgb=(0.76, 0.97, 1.00), rim_rgb=(0.14, 0.64, 1.00), dark_core=False, max_alpha=0.78, thickness_scale=0.92)),
        ("af_bolt_t12.dds", dict(seed=712, core_rgb=(0.90, 0.60, 1.00), rim_rgb=(0.54, 0.14, 0.96), dark_core=True, max_alpha=0.86, thickness_scale=1.00)),
        ("af_bolt_t15.dds", dict(seed=715, core_rgb=(0.82, 0.96, 1.00), rim_rgb=(0.30, 0.42, 1.00), dark_core=True, max_alpha=0.92, thickness_scale=1.10)),
        ("af_bolt_t20.dds", dict(seed=720, core_rgb=(1.00, 0.90, 0.45), rim_rgb=(0.76, 0.34, 1.00), dark_core=True, max_alpha=0.96, thickness_scale=1.22)),
    ]
    for nm, kw in bolt_specs:
        raw = _generate_bolt_dds(nm, **kw)
        print(f"  tex {nm:20s} {len(raw):7d} B")

    _dev_root = os.environ.get("AION_DEV_ROOT")
    preview_path = (
        pathlib.Path(_dev_root) / "staging" / "weapon-plus-fx" / "v12_sheath_preview.png"
        if _dev_root
        else pathlib.Path(tempfile.gettempdir()) / "weapon-plus-fx" / "v12_sheath_preview.png"
    )
    preview_path.parent.mkdir(parents=True, exist_ok=True)
    _render_preview(
        [
            ("af_dark_sheath.cgf (Y[+8,-108],in)", v_s, f_s, (16, 10, 32)),
            ("af_helix_double.cgf (tight+edges)", v_d, f_d, (168, 72, 255)),
            ("af_helix_bolt.cgf (3 coils, 0 spikes)", v_b, f_b, (255, 204, 88)),
        ],
        preview_path,
    )

    print(f"af_dark_sheath.cgf:  {len(cgf_sheath)} B ({len(v_s)}v, {len(f_s)}f)")
    print(f"af_helix_double.cgf: {len(cgf_double)} B ({len(v_d)}v, {len(f_d)}f)")
    print(f"af_helix_bolt.cgf:   {len(cgf_bolt)} B ({len(v_b)}v, {len(f_b)}f)")
    print(f"preview:             {preview_path}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
