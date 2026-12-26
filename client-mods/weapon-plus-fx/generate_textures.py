"""Procedural high-craft DDS texture generator for Aetherfall Weapon +X FX.

Produces crisp power-of-two A8R8G8B8 DDS textures under textures/ matching each
CryEngine blend mode:
  - blend=2 (ONE, ONE): opaque black background, vivid RGB glow, alpha=255
  - blend=0 (SRC_ALPHA, INV_SRC_ALPHA): rich obsidian dark RGB, smooth alpha cutout
  - blend=7 (ONE, INV_SRC_ALPHA premultiplied): dark RGB core with HIGH alpha
    (punches obsidian shadow) + bright neon RGB rim with LOW alpha (blazes on top)
"""
from __future__ import annotations

import math
import sys
from pathlib import Path

import numpy as np
from PIL import Image, ImageFilter

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "client-mods" / "custom-skills"))
from dds_util import encode_rgba_to_dds  # noqa: E402

OUT_DIR = Path(__file__).resolve().parent / "textures"


def _fbm(h: int, w: int, octaves: int = 5, base_freq: int = 4, seed: int = 1337, tileable: bool = True) -> np.ndarray:
    """Fast smooth value-noise fBM in [0, 1] using numpy + PIL bicubic upsampling."""
    rng = np.random.default_rng(seed)
    acc = np.zeros((h, w), dtype=np.float32)
    amp = 1.0
    total = 0.0
    for o in range(octaves):
        freq = base_freq * (2 ** o)
        gh = max(2, min(h, freq))
        gw = max(2, min(w, freq))
        grid = rng.random((gh, gw), dtype=np.float32)
        if tileable:
            # Wrap-pad 2 cells so bicubic interpolation tiles seamlessly
            pad = np.pad(grid, ((2, 2), (2, 2)), mode="wrap")
            im = Image.fromarray((pad * 255.0).astype(np.uint8), mode="L")
            up = im.resize((int(round(w * (gw + 4) / gw)), int(round(h * (gh + 4) / gh))), Image.Resampling.BICUBIC)
            arr = np.asarray(up, dtype=np.float32) / 255.0
            y0 = int(round(2 * h / gh))
            x0 = int(round(2 * w / gw))
            layer = arr[y0 : y0 + h, x0 : x0 + w]
            if layer.shape != (h, w):
                layer = np.asarray(Image.fromarray((layer * 255.0).astype(np.uint8)).resize((w, h), Image.Resampling.BICUBIC), dtype=np.float32) / 255.0
        else:
            im = Image.fromarray((grid * 255.0).astype(np.uint8), mode="L")
            layer = np.asarray(im.resize((w, h), Image.Resampling.BICUBIC), dtype=np.float32) / 255.0
        acc += layer * amp
        total += amp
        amp *= 0.5
    acc /= max(total, 1e-6)
    mn, mx = float(acc.min()), float(acc.max())
    return (acc - mn) / max(mx - mn, 1e-6)


def _coords(n: int) -> tuple[np.ndarray, np.ndarray, np.ndarray, np.ndarray]:
    lin = np.linspace(-1.0, 1.0, n, dtype=np.float32)
    yy, xx = np.meshgrid(lin, lin, indexing="ij")
    rr = np.sqrt(xx * xx + yy * yy)
    ang = np.arctan2(yy, xx)
    return xx, yy, rr, ang


def _gaussian_blur(arr: np.ndarray, radius: float) -> np.ndarray:
    if radius <= 0:
        return arr
    im = Image.fromarray(np.clip(arr * 255.0, 0, 255).astype(np.uint8), mode="L")
    return np.asarray(im.filter(ImageFilter.GaussianBlur(radius=radius)), dtype=np.float32) / 255.0


def _save_rgba_dds(name: str, rgba: np.ndarray) -> Path:
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    h, w, c = rgba.shape
    assert c == 4
    buf = np.clip(np.rint(rgba * 255.0), 0, 255).astype(np.uint8)
    # Zero border ring on alpha-blended textures? Keep border alpha=0 cleanly in each generator.
    dds = encode_rgba_to_dds(w, h, buf.tobytes())
    out = OUT_DIR / name
    out.write_bytes(dds)
    return out


def make_mist_glint() -> Path:
    """256x256 additive crisp silver-cyan blade glint & diamond core shimmer."""
    n = 256
    xx, yy, rr, _ = _coords(n)
    noise = _fbm(n, n, octaves=4, base_freq=6, seed=101, tileable=False)
    core = np.exp(-rr * rr * 18.0)
    halo = np.exp(-rr * rr * 5.2) * (0.7 + 0.35 * noise)
    spike_v = np.exp(-(xx * xx * 260.0 + yy * yy * 2.1))
    spike_h = np.exp(-(yy * yy * 220.0 + xx * xx * 6.5)) * 0.75
    diag1 = np.exp(-(((xx + yy) * 0.707) ** 2 * 240.0 + ((xx - yy) * 0.707) ** 2 * 10.0)) * 0.45
    diag2 = np.exp(-(((xx - yy) * 0.707) ** 2 * 240.0 + ((xx + yy) * 0.707) ** 2 * 10.0)) * 0.45
    lum = np.clip(core * 1.1 + halo * 0.45 + spike_v * 0.95 + spike_h + diag1 + diag2, 0.0, 1.0)
    mask = np.clip(1.0 - np.clip((rr - 0.78) / 0.22, 0.0, 1.0), 0.0, 1.0) ** 1.6
    lum *= mask
    rgba = np.zeros((n, n, 4), dtype=np.float32)
    rgba[..., 0] = np.clip(lum * 0.88 + core * 0.25, 0.0, 1.0)
    rgba[..., 1] = np.clip(lum * 0.97 + core * 0.15, 0.0, 1.0)
    rgba[..., 2] = np.clip(lum * 1.00, 0.0, 1.0)
    rgba[..., 3] = 1.0
    return _save_rgba_dds("af_mist_glint.dds", rgba)


def make_ice_mote() -> Path:
    """128x128 additive faceted sparkling ice crystal mote."""
    n = 128
    xx, yy, rr, _ = _coords(n)
    diam = np.abs(xx) * 1.45 + np.abs(yy) * 1.05
    crystal = np.clip(1.0 - diam * 1.85, 0.0, 1.0) ** 1.4
    rim = np.exp(-((diam - 0.34) ** 2) * 180.0) * 0.55
    glow = np.exp(-rr * rr * 14.0) * 0.75
    lum = np.clip(crystal * 1.0 + rim + glow, 0.0, 1.0)
    edge = np.clip(1.0 - np.clip((rr - 0.72) / 0.28, 0.0, 1.0), 0.0, 1.0) ** 1.8
    lum *= edge
    rgba = np.zeros((n, n, 4), dtype=np.float32)
    rgba[..., 0] = np.clip(lum * 0.82 + crystal * 0.22, 0.0, 1.0)
    rgba[..., 1] = np.clip(lum * 0.96 + crystal * 0.08, 0.0, 1.0)
    rgba[..., 2] = np.clip(lum * 1.00, 0.0, 1.0)
    rgba[..., 3] = 1.0
    return _save_rgba_dds("af_ice_mote.dds", rgba)


def make_star_spark() -> Path:
    """128x128 additive razor-sharp 4-point diamond spark (tintable white-hot)."""
    n = 128
    xx, yy, rr, _ = _coords(n)
    core = np.exp(-rr * rr * 48.0)
    sx = np.exp(-(yy * yy * 420.0 + xx * xx * 3.8))
    sy = np.exp(-(xx * xx * 420.0 + yy * yy * 3.8))
    halo = np.exp(-rr * rr * 10.0) * 0.48
    lum = np.clip(core * 1.2 + (sx + sy) * 0.9 + halo, 0.0, 1.0)
    edge = np.clip(1.0 - np.clip((rr - 0.76) / 0.24, 0.0, 1.0), 0.0, 1.0) ** 1.5
    lum *= edge
    rgba = np.zeros((n, n, 4), dtype=np.float32)
    rgba[..., 0] = lum
    rgba[..., 1] = lum
    rgba[..., 2] = lum
    rgba[..., 3] = 1.0
    return _save_rgba_dds("af_star_spark.dds", rgba)


def make_aether_ribbon() -> Path:
    """256x256 additive silky dual-wave flowing blade energy ribbon (tintable)."""
    n = 256
    xx, yy, rr, _ = _coords(n)
    n1 = _fbm(n, n, octaves=5, base_freq=5, seed=202, tileable=False)
    n2 = _fbm(n, n, octaves=4, base_freq=8, seed=203, tileable=False)
    wave_a = 0.22 * np.sin(xx * 4.1 + (n1 - 0.5) * 1.8)
    wave_b = -0.18 * np.sin(xx * 3.4 + 0.9 + (n2 - 0.5) * 1.6)
    band_a = np.exp(-((yy - wave_a) ** 2) * 32.0) * (0.75 + 0.45 * n1)
    core_a = np.exp(-((yy - wave_a) ** 2) * 190.0)
    band_b = np.exp(-((yy - wave_b) ** 2) * 42.0) * (0.55 + 0.55 * n2)
    wisp = np.exp(-(yy * yy * 7.5)) * (n1 ** 1.6) * 0.55
    taper_x = np.clip(1.0 - np.abs(xx) ** 1.9, 0.0, 1.0) ** 1.4
    taper_y = np.clip(1.0 - np.abs(yy) ** 2.6, 0.0, 1.0)
    lum = np.clip((band_a * 0.85 + core_a * 0.95 + band_b * 0.65 + wisp) * taper_x * taper_y, 0.0, 1.0)
    rgba = np.zeros((n, n, 4), dtype=np.float32)
    # Keep high neutral/silver luminance so PRT vertex color vividly tints emerald/cyan/violet
    rgba[..., 0] = np.clip(lum * 0.94 + core_a * taper_x * 0.25, 0.0, 1.0)
    rgba[..., 1] = np.clip(lum * 0.98 + core_a * taper_x * 0.12, 0.0, 1.0)
    rgba[..., 2] = np.clip(lum * 1.00, 0.0, 1.0)
    rgba[..., 3] = 1.0
    return _save_rgba_dds("af_aether_ribbon.dds", rgba)


def make_ember_flame() -> Path:
    """256x256 additive living curling flame tongue (white-gold core -> orange -> amber)."""
    n = 256
    xx, yy, _, _ = _coords(n)
    # y goes -1 (top tip) to +1 (bottom base)
    n1 = _fbm(n, n, octaves=5, base_freq=5, seed=303, tileable=False)
    n2 = _fbm(n, n, octaves=4, base_freq=10, seed=304, tileable=False)
    t = np.clip((yy + 0.92) / 1.84, 0.0, 1.0)  # 0 at tip, 1 at base
    sway = (n1 - 0.5) * 0.42 * (1.0 - t * 0.5) + (n2 - 0.5) * 0.16
    width = 0.08 + 0.36 * np.sin(np.clip(t * math.pi * 0.92, 0.0, math.pi))
    dist = np.abs(xx + sway) / np.maximum(width, 0.04)
    shape = np.clip(1.0 - dist ** 1.75, 0.0, 1.0)
    fade_v = np.clip(np.sin(t * math.pi), 0.0, 1.0) ** 0.7
    flicker = 0.65 + 0.55 * n1 * (0.6 + 0.4 * n2)
    density = np.clip(shape * fade_v * flicker * 1.15, 0.0, 1.0)
    density = _gaussian_blur(density, 1.1)
    core = np.clip((density - 0.48) / 0.52, 0.0, 1.0) ** 1.3
    rgba = np.zeros((n, n, 4), dtype=np.float32)
    rgba[..., 0] = np.clip(density * 1.45, 0.0, 1.0)
    rgba[..., 1] = np.clip(density ** 1.45 * 0.85 + core * 0.45, 0.0, 1.0)
    rgba[..., 2] = np.clip(core ** 1.9 * 0.85 + density ** 4.0 * 0.25, 0.0, 1.0)
    rgba[..., 3] = 1.0
    return _save_rgba_dds("af_ember_flame.dds", rgba)


def make_frost_shard() -> Path:
    """256x256 additive faceted electric-cyan crystal shard burst."""
    n = 256
    xx, yy, rr, ang = _coords(n)
    # 3 crisp overlapping crystal shards
    shards = np.zeros((n, n), dtype=np.float32)
    for deg, sx, sy, ox, oy, w in (
        (0.0, 0.0, 0.0, 0.0, 0.0, 1.0),
        (28.0, 0.06, -0.04, 0.0, 0.0, 0.65),
        (-31.0, -0.05, 0.05, 0.0, 0.0, 0.65),
    ):
        th = math.radians(deg)
        xr = (xx - sx) * math.cos(th) - (yy - sy) * math.sin(th)
        yr = (xx - sx) * math.sin(th) + (yy - sy) * math.cos(th)
        d = np.abs(xr) * 4.4 + np.abs(yr) * 1.15
        body = np.clip(1.0 - d, 0.0, 1.0) ** 0.9
        facet = (0.65 + 0.35 * np.sign(xr)) * body
        edge = np.exp(-((d - 0.82) ** 2) * 320.0) * 0.9
        spine = np.exp(-(xr * xr * 520.0 + yr * yr * 2.5)) * np.clip(1.0 - np.abs(yr), 0.0, 1.0)
        shards = np.maximum(shards, np.clip(facet * 0.55 + edge + spine * 0.95, 0.0, 1.0) * w)
    halo = np.exp(-rr * rr * 7.5) * 0.35
    mask = np.clip(1.0 - np.clip((rr - 0.80) / 0.20, 0.0, 1.0), 0.0, 1.0) ** 1.6
    lum = np.clip((shards + halo) * mask, 0.0, 1.0)
    rgba = np.zeros((n, n, 4), dtype=np.float32)
    rgba[..., 0] = np.clip(lum * 0.55 + (shards ** 2.4) * 0.55, 0.0, 1.0)
    rgba[..., 1] = np.clip(lum * 0.95 + (shards ** 2.4) * 0.15, 0.0, 1.0)
    rgba[..., 2] = np.clip(lum * 1.05, 0.0, 1.0)
    rgba[..., 3] = 1.0
    return _save_rgba_dds("af_frost_shard.dds", rgba)


def make_void_smoke() -> Path:
    """256x256 TRUE alpha-blended (blend=0) dense obsidian dark-aura wisps (NO sphere!)."""
    n = 256
    xx, yy, rr, _ = _coords(n)
    n1 = _fbm(n, n, octaves=6, base_freq=5, seed=414, tileable=False)
    n2 = _fbm(n, n, octaves=5, base_freq=10, seed=417, tileable=False)
    wx = xx + (n1 - 0.5) * 0.42
    wy = yy + (n2 - 0.5) * 0.40
    # Rich ragged torn ink streamers sweeping past the blade (denser & darker for v12!)
    s1 = np.exp(-(((wy - 0.24 - 0.20 * np.sin(wx * 3.4 + 0.5)) / 0.13) ** 2))
    s2 = np.exp(-(((wy + 0.24 + 0.18 * np.sin(wx * 3.0 - 0.6)) / 0.125) ** 2))
    s3 = np.exp(-(((wx + 0.08 - 0.22 * np.sin(wy * 3.6 + 1.0)) / 0.11) ** 2)) * 0.80
    streaks = np.maximum(np.maximum(s1, s2), s3)
    filaments = np.clip((n1 * 0.52 + n2 * 0.48 - 0.28) * 2.6, 0.0, 1.0)
    taper = np.clip(1.0 - (xx * xx * 1.08 + yy * yy * 1.15), 0.0, 1.0) ** 1.25
    alpha = np.clip(streaks * filaments * taper * 1.65, 0.0, 1.0)
    alpha = _gaussian_blur(alpha, 0.70)
    alpha *= np.clip((0.94 - np.maximum(np.abs(xx), np.abs(yy))) / 0.16, 0.0, 1.0)
    rim = np.clip(1.0 - alpha, 0.0, 1.0) * np.clip(alpha * 2.6, 0.0, 1.0)
    rgba = np.zeros((n, n, 4), dtype=np.float32)
    rgba[..., 0] = 0.008 + rim * 0.08
    rgba[..., 1] = 0.002 + rim * 0.015
    rgba[..., 2] = 0.018 + rim * 0.18
    rgba[..., 3] = np.clip(alpha * 0.90, 0.0, 1.0)
    return _save_rgba_dds("af_void_smoke.dds", rgba)


def _draw_bolt_field(
    w: int,
    h: int,
    seed: int,
    branches: list[tuple[tuple[float, float], tuple[float, float], float, int, float]],
) -> np.ndarray:
    """Rasterize crisp anti-aliased jagged lightning distance field in [0, 1]."""
    rng = np.random.default_rng(seed)
    field = np.zeros((h, w), dtype=np.float32)
    lx = np.linspace(-1.0, 1.0, w, dtype=np.float32)
    ly = np.linspace(-1.0, 1.0, h, dtype=np.float32)
    yy, xx = np.meshgrid(ly, lx, indexing="ij")

    def subdiv(p0, p1, disp, depth, segs):
        if depth <= 0:
            segs.append((p0, p1))
            return
        mx = 0.5 * (p0[0] + p1[0])
        my = 0.5 * (p0[1] + p1[1])
        dx, dy = p1[0] - p0[0], p1[1] - p0[1]
        ln = max(math.hypot(dx, dy), 1e-5)
        nx, ny = -dy / ln, dx / ln
        jitter = float(rng.uniform(-disp, disp))
        mid = (mx + nx * jitter, my + ny * jitter)
        subdiv(p0, mid, disp * 0.55, depth - 1, segs)
        subdiv(mid, p1, disp * 0.55, depth - 1, segs)

    for p0, p1, disp, depth, thickness in branches:
        segs: list[tuple[tuple[float, float], tuple[float, float]]] = []
        subdiv(p0, p1, disp, depth, segs)
        dmin = np.full((h, w), 10.0, dtype=np.float32)
        for (ax, ay), (bx, by) in segs:
            abx, aby = bx - ax, by - ay
            denom = abx * abx + aby * aby + 1e-8
            t = np.clip(((xx - ax) * abx + (yy - ay) * aby) / denom, 0.0, 1.0)
            px = ax + t * abx
            py = ay + t * aby
            d = np.hypot(xx - px, (yy - py) * (h / float(w)))
            dmin = np.minimum(dmin, d)
        field = np.maximum(field, np.exp(-(dmin / thickness) ** 1.55))
    return field


def make_rift_crack() -> Path:
    """256x256 premultiplied-alpha (blend=7) razor-sharp obsidian space-tear with violet edge."""
    n = 256
    _, _, rr, _ = _coords(n)
    main = _draw_bolt_field(
        n,
        n,
        seed=515,
        branches=[
            ((-0.88, 0.16), (0.88, -0.18), 0.16, 5, 0.017),
            ((-0.34, 0.05), (-0.56, -0.44), 0.10, 4, 0.008),
            ((0.20, -0.02), (0.50, 0.42), 0.09, 4, 0.008),
            ((-0.06, 0.02), (0.14, -0.40), 0.08, 3, 0.006),
        ],
    )
    spine = _draw_bolt_field(
        n,
        n,
        seed=515,
        branches=[((-0.88, 0.16), (0.88, -0.18), 0.16, 5, 0.014)],
    )
    # Tight crisp halo (NO fat blurred disk or HDR white blowout!) so pitch-black core reads boldly!
    tight_glow = _gaussian_blur(main, 1.8) * 0.58
    outer_glow = _gaussian_blur(main, 4.0) * 0.20
    core_mask = np.clip((spine - 0.32) / 0.22, 0.0, 1.0)
    edge_glow = np.clip((main - 0.18) / 0.46, 0.0, 1.0) * (1.0 - core_mask)
    fade = np.clip((0.92 - rr) / 0.14, 0.0, 1.0)
    core_mask *= fade
    tight_glow *= fade
    outer_glow *= fade
    edge_glow *= fade
    rgba = np.zeros((n, n, 4), dtype=np.float32)
    rgba[..., 0] = np.clip((outer_glow * 0.42 + tight_glow * 0.62 + edge_glow * 0.78) * (1.0 - core_mask * 0.96), 0.0, 1.0)
    rgba[..., 1] = np.clip((outer_glow * 0.06 + tight_glow * 0.14 + edge_glow * 0.28) * (1.0 - core_mask * 0.96), 0.0, 1.0)
    rgba[..., 2] = np.clip((outer_glow * 0.80 + tight_glow * 0.92 + edge_glow * 0.94) * (1.0 - core_mask * 0.96), 0.0, 1.0)
    rgba[..., 3] = np.clip(core_mask * 1.0 + edge_glow * 0.14, 0.0, 1.0)
    return _save_rgba_dds("af_rift_crack.dds", rgba)


def _draw_connected_bolt_field(
    w: int,
    h: int,
    seed: int,
    main_chains: list[list[tuple[tuple[float, float], tuple[float, float], float, int, float]]],
    fork_specs: list[tuple[int, float, tuple[float, float], float, int, float]],
) -> tuple[np.ndarray, np.ndarray]:
    """Rasterize jagged lightning chains + forks anchored EXACTLY to subdivided chain vertices."""
    rng = np.random.default_rng(seed)
    lx = np.linspace(-1.0, 1.0, w, dtype=np.float32)
    ly = np.linspace(-1.0, 1.0, h, dtype=np.float32)
    yy, xx = np.meshgrid(ly, lx, indexing="ij")

    def subdiv(p0, p1, disp, depth, segs):
        if depth <= 0:
            segs.append((p0, p1))
            return
        mx = 0.5 * (p0[0] + p1[0])
        my = 0.5 * (p0[1] + p1[1])
        dx, dy = p1[0] - p0[0], p1[1] - p0[1]
        ln = max(math.hypot(dx, dy), 1e-5)
        nx, ny = -dy / ln, dx / ln
        jitter = float(rng.uniform(-disp, disp))
        mid = (mx + nx * jitter, my + ny * jitter)
        subdiv(p0, mid, disp * 0.55, depth - 1, segs)
        subdiv(mid, p1, disp * 0.55, depth - 1, segs)

    def accum(field, segs, thickness):
        dmin = np.full((h, w), 10.0, dtype=np.float32)
        for (ax, ay), (bx, by) in segs:
            abx, aby = bx - ax, by - ay
            denom = abx * abx + aby * aby + 1e-8
            t = np.clip(((xx - ax) * abx + (yy - ay) * aby) / denom, 0.0, 1.0)
            px = ax + t * abx
            py = ay + t * aby
            d = np.hypot(xx - px, (yy - py) * (h / float(w)))
            dmin = np.minimum(dmin, d)
        return np.maximum(field, np.exp(-(dmin / thickness) ** 1.55))

    main_field = np.zeros((h, w), dtype=np.float32)
    spine_field = np.zeros((h, w), dtype=np.float32)
    chain_pts: list[list[tuple[float, float]]] = []
    for ci, chain in enumerate(main_chains):
        pts: list[tuple[float, float]] = []
        for p0, p1, disp, depth, thickness in chain:
            segs: list[tuple[tuple[float, float], tuple[float, float]]] = []
            subdiv(p0, p1, disp, depth, segs)
            main_field = accum(main_field, segs, thickness)
            if ci == 0:
                spine_field = accum(spine_field, segs, thickness)
            for s0, s1 in segs:
                if not pts:
                    pts.append(s0)
                pts.append(s1)
        chain_pts.append(pts)

    for ci, frac, end_pt, disp, depth, thickness in fork_specs:
        pts = chain_pts[ci]
        idx = max(1, min(len(pts) - 2, int(round(frac * (len(pts) - 1)))))
        anchor = pts[idx]
        segs = []
        subdiv(anchor, end_pt, disp, depth, segs)
        main_field = accum(main_field, segs, thickness)
    return main_field, spine_field


def make_lightning_cut(name: str, seed: int, rim_rgb: tuple[float, float, float], hot_rgb: tuple[float, float, float]) -> Path:
    """512x256 elongated premultiplied-alpha (blend=7) razor-sharp arcing weapon lightning.

    Authored like Aion's zap05.dds: hollow middle so the weapon blade stays visible between
    delicate forked perimeter arcs weaving lengthwise along the weapon, with a thin dark
    obsidian crack spine and tight controlled glow (zero puffy white bloom donut/disk!).
    """
    w, h = 512, 256
    lx = np.linspace(-1.0, 1.0, w, dtype=np.float32)
    ly = np.linspace(-1.0, 1.0, h, dtype=np.float32)
    yy, xx = np.meshgrid(ly, lx, indexing="ij")
    main_chains = [
        [
            ((-0.90, 0.08), (-0.34, -0.48), 0.14, 5, 0.0062),
            ((-0.34, -0.48), (0.30, -0.42), 0.14, 5, 0.0068),
            ((0.30, -0.42), (0.90, 0.06), 0.14, 5, 0.0056),
        ],
        [
            ((-0.84, 0.22), (-0.18, 0.52), 0.13, 5, 0.0054),
            ((-0.18, 0.52), (0.48, 0.34), 0.13, 5, 0.0050),
            ((0.48, 0.34), (0.86, 0.04), 0.12, 4, 0.0042),
        ],
    ]
    fork_specs = [
        (0, 0.22, (-0.72, -0.82), 0.10, 4, 0.0032),
        (0, 0.52, (0.20, -0.84), 0.09, 4, 0.0030),
        (0, 0.78, (0.76, -0.70), 0.10, 4, 0.0030),
        (1, 0.34, (-0.30, 0.86), 0.09, 3, 0.0028),
        (1, 0.68, (0.60, 0.80), 0.09, 3, 0.0028),
    ]
    main, void_spine = _draw_connected_bolt_field(w, h, seed=seed, main_chains=main_chains, fork_specs=fork_specs)
    dark_core = np.clip((void_spine - 0.50) / 0.22, 0.0, 1.0)
    hot_edge = np.clip((main - 0.28) / 0.44, 0.0, 1.0) * (1.0 - dark_core * 0.96)
    tight_glow = _gaussian_blur(main, 1.8) * 0.42 * (1.0 - dark_core * 0.90)
    outer_glow = _gaussian_blur(main, 4.0) * 0.16 * (1.0 - dark_core * 0.78)
    fade_x = np.clip((0.96 - np.abs(xx)) / 0.10, 0.0, 1.0)
    fade_y = np.clip((0.96 - np.abs(yy)) / 0.12, 0.0, 1.0)
    fade = fade_x * fade_y
    dark_core *= fade
    hot_edge *= fade
    tight_glow *= fade
    outer_glow *= fade

    rr0, rg0, rb0 = rim_rgb
    hr0, hg0, hb0 = hot_rgb
    rgba = np.zeros((h, w, 4), dtype=np.float32)
    rgba[..., 0] = np.clip(outer_glow * rr0 + tight_glow * rr0 * 0.95 + hot_edge * hr0 * 0.78, 0.0, 1.0)
    rgba[..., 1] = np.clip(outer_glow * rg0 + tight_glow * rg0 * 0.95 + hot_edge * hg0 * 0.78, 0.0, 1.0)
    rgba[..., 2] = np.clip(outer_glow * rb0 + tight_glow * rb0 * 0.95 + hot_edge * hb0 * 0.78, 0.0, 1.0)
    rgba[..., 3] = np.clip(dark_core * 0.99 + hot_edge * 0.12, 0.0, 1.0)
    return _save_rgba_dds(name, rgba)


def make_eclipse_core() -> Path:
    """256x256 premultiplied-alpha (blend=7) solar-eclipse singularity flare (+20 THE BANG)."""
    n = 256
    xx, yy, rr, ang = _coords(n)
    noise = _fbm(n, n, octaves=5, base_freq=8, seed=707, tileable=False)
    # Pitch-black event horizon disc
    horizon = np.clip((0.23 - rr) / 0.04, 0.0, 1.0)
    # Blinding white-gold photon ring right on the edge of the black hole
    ring = np.exp(-((rr - 0.25) ** 2) * 620.0)
    corona = np.exp(-((rr - 0.29) ** 2) * 28.0) * (0.65 + 0.65 * noise) * (rr >= 0.21)
    # Deep royal-violet outer lensing halo
    violet = np.exp(-((rr - 0.45) ** 2) * 16.0) * (0.55 + 0.55 * noise) * (rr >= 0.24)
    # 4 razor diffraction spikes radiating out from the photon ring
    s1 = np.exp(-(yy * yy * 480.0 + xx * xx * 2.4)) * (rr >= 0.22)
    s2 = np.exp(-(xx * xx * 480.0 + yy * yy * 2.4)) * (rr >= 0.22)
    spikes = (s1 + s2) * 0.95
    fade = np.clip((0.94 - rr) / 0.18, 0.0, 1.0)
    corona *= fade
    violet *= fade
    spikes *= fade

    # Premultiplied alpha: inside horizon -> RGB=0, A=0.98 (true black hole!); gold ring -> royal violet!
    rgba = np.zeros((n, n, 4), dtype=np.float32)
    rgba[..., 0] = np.clip(ring * 1.15 + corona * 1.05 + violet * 0.34 + spikes * 1.05, 0.0, 1.0)
    rgba[..., 1] = np.clip(ring * 0.90 + corona * 0.62 + violet * 0.09 + spikes * 0.84, 0.0, 1.0)
    rgba[..., 2] = np.clip(ring * 0.38 + corona * 0.10 + violet * 0.98 + spikes * 0.48, 0.0, 1.0)
    rgba[..., 3] = np.clip(horizon * 0.99 + ring * 0.18, 0.0, 1.0)
    return _save_rgba_dds("af_eclipse_core.dds", rgba)


def make_warp_noise() -> Path:
    """256x256 seamless curl-fBM noise for AionMaterial_Warp NoiseMap01/02 (.a channel).

    CGRCAionMaterial_Common.csi computes (tex2D(NoiseMap, uv).a - 0.5) * 2.0 * amount,
    so the alpha channel MUST span [0, 1] centered around 0.5 with zero flat clamp.
    """
    n = 256
    n1 = _fbm(n, n, octaves=5, base_freq=4, seed=808, tileable=True)
    n2 = _fbm(n, n, octaves=4, base_freq=8, seed=809, tileable=True)
    wave = np.clip(0.65 * n1 + 0.35 * n2, 0.0, 1.0)
    # Stretch cleanly across full [0, 1] range centered at 0.5
    wave = np.clip((wave - float(wave.mean())) * 1.85 + 0.5, 0.0, 1.0)
    rgba = np.zeros((n, n, 4), dtype=np.float32)
    rgba[..., 0] = wave
    rgba[..., 1] = n1
    rgba[..., 2] = n2
    rgba[..., 3] = wave
    return _save_rgba_dds("af_warp_noise.dds", rgba)


def make_warp_mask() -> Path:
    """256x256 soft radial-ripple BaseMap ($Diffuse) for AionMaterial_Warp.

    CGRCAionMaterial_Common.csi uses Luminance(rgb) as screen-UV warp offset and
    saturate(a * 10.0) as mask alpha, so RGB carries smooth radial waves and A fades
    strictly to 0 at all borders/corners (zero hard UV-edge seam).
    """
    n = 256
    _, _, rr, _ = _coords(n)
    n1 = _fbm(n, n, octaves=5, base_freq=5, seed=812, tileable=False)
    # Keep inner ripple strictly inside radius 0.68 so noise UV jitter never clips border
    env = np.clip((0.76 - rr) / 0.30, 0.0, 1.0) ** 1.6
    ripple = 0.55 + 0.45 * np.sin(rr * 18.0 + n1 * 4.2)
    lum = np.clip(env * (0.45 + 0.55 * ripple) * (0.65 + 0.45 * n1), 0.0, 1.0)
    # Strict zero-alpha outer frame so saturate(a * 10.0) hits 0.0 cleanly inside the quad
    alpha = np.clip((0.72 - rr) / 0.36, 0.0, 1.0) ** 2.2
    rgba = np.zeros((n, n, 4), dtype=np.float32)
    rgba[..., 0] = lum
    rgba[..., 1] = lum
    rgba[..., 2] = lum
    rgba[..., 3] = alpha
    return _save_rgba_dds("af_warp_mask.dds", rgba)


def main() -> int:
    paths = [
        make_mist_glint(),
        make_ice_mote(),
        make_star_spark(),
        make_aether_ribbon(),
        make_ember_flame(),
        make_frost_shard(),
        make_void_smoke(),
        make_rift_crack(),
        make_lightning_cut(
            "af_lightning_cut_violet.dds",
            seed=606,
            rim_rgb=(0.45, 0.58, 1.00),
            hot_rgb=(0.86, 0.72, 1.00),
        ),
        make_lightning_cut(
            "af_lightning_cut_celestial.dds",
            seed=609,
            rim_rgb=(0.76, 0.34, 1.00),
            hot_rgb=(1.00, 0.90, 0.45),
        ),
        make_eclipse_core(),
        make_warp_noise(),
        make_warp_mask(),
    ]
    for p in paths:
        print(f"generated {p.name:34s} {p.stat().st_size:8d} B")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
