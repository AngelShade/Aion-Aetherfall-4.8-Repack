"""Build native sculpted BDO-style Enhancement Altar 32-bit BGRA POT DDS assets.

All output textures live under `Textures/UI/AetherfallEnhance/*.dds` and are
100% Power-of-Two (POT) so CryEngine 1's XRenderD3D9.dll renders them cleanly
with zero NPOT resampling artifacts.

Generates:
  - `altar_bg.dds` (1024x1024): cropped sculpted obsidian & bronze-gold altar plate
    with a matched subtle sculpted Supplement socket on the lower-right edge of the ring.
  - Sculpted button plates (`btn_gold*`, `btn_dark*`, `btn_ward*`, `btn_close*`)
  - Drawer gear card plates (`row_normal`, `row_over`, `row_sel`)
  - Rarity icon socket wells (`well_common`, `well_rare`, `well_legend`, `well_unique`, `well_epic`, `well_mythic`)
  - Progress bar fills (`bar_fill_cyan`, `bar_fill_gold`) & dark overlay panel (`rates_panel`)
  - Transparent altar-aligned particles from enhance_feedback.py.
"""
from __future__ import annotations

import math
from pathlib import Path
import struct

import numpy as np
from PIL import Image, ImageDraw, ImageFilter

HERE = Path(__file__).resolve().parent
ART = HERE / 'art'
PREFIX = 'Textures/UI/AetherfallEnhance/'
WINDOW_W, WINDOW_H = 780, 585


def _is_pow2(n: int) -> bool:
    return n > 0 and (n & (n - 1)) == 0


def encode_dds(img: Image.Image) -> bytes:
    rgba = img.convert('RGBA')
    w, h = rgba.size
    if not (_is_pow2(w) and _is_pow2(h)):
        raise ValueError(f'Enhancement DDS must be POT, got {w}x{h}')
    pitch = w * 4
    header = bytearray(128)
    header[0:4] = b'DDS '
    struct.pack_into('<I', header, 4, 124)
    struct.pack_into('<I', header, 8, 0x0000100F)
    struct.pack_into('<I', header, 12, h)
    struct.pack_into('<I', header, 16, w)
    struct.pack_into('<I', header, 20, pitch)
    struct.pack_into('<I', header, 76, 32)
    struct.pack_into('<I', header, 80, 0x00000041)
    struct.pack_into('<I', header, 88, 32)
    struct.pack_into('<I', header, 92, 0x00FF0000)
    struct.pack_into('<I', header, 96, 0x0000FF00)
    struct.pack_into('<I', header, 100, 0x000000FF)
    struct.pack_into('<I', header, 104, 0xFF000000)
    struct.pack_into('<I', header, 108, 0x00001000)
    r, g, b, a = rgba.split()
    return bytes(header) + Image.merge('RGBA', (b, g, r, a)).tobytes()


def _crop_altar() -> Image.Image:
    plate = Image.open(ART / 'altar_plate.jpg').convert('RGBA')
    arr = np.array(plate.convert('RGB'))
    mask = arr.max(axis=2) > 20
    ys, xs = np.where(mask)
    bbox = (int(xs.min()), int(ys.min()), int(xs.max()) + 1, int(ys.max()) + 1)
    return plate.crop(bbox)


def _vgrad(w: int, h: int, top: tuple[int, int, int, int], bot: tuple[int, int, int, int]) -> Image.Image:
    col = Image.new('RGBA', (1, h))
    px = col.load()
    denom = max(1, h - 1)
    for y in range(h):
        t = y / denom
        px[0, y] = tuple(int(top[i] + (bot[i] - top[i]) * t) for i in range(4))
    return col.resize((w, h), Image.Resampling.BILINEAR)


def _bevel_plate(
    w: int, h: int,
    top: tuple[int, int, int, int], bot: tuple[int, int, int, int],
    border: tuple[int, int, int, int], highlight: tuple[int, int, int, int],
    radius: int = 6, inner_glow: tuple[int, int, int, int] | None = None,
) -> Image.Image:
    base = Image.new('RGBA', (w, h), (0, 0, 0, 0))
    fill = _vgrad(w, h, top, bot)
    mask = Image.new('L', (w, h), 0)
    ImageDraw.Draw(mask).rounded_rectangle([1, 1, w - 2, h - 2], radius=radius, fill=255)
    base.paste(fill, (0, 0), mask)
    d = ImageDraw.Draw(base)
    if inner_glow:
        d.rounded_rectangle([3, 3, w - 4, h - 4], radius=max(2, radius - 2), outline=inner_glow, width=2)
    d.rounded_rectangle([1, 1, w - 2, h - 2], radius=radius, outline=border, width=2)
    d.line([(radius + 2, 3), (w - radius - 3, 3)], fill=highlight, width=1)
    return base


def _close_button(size: int, bg: tuple[int, int, int, int], ring: tuple[int, int, int, int], xcol: tuple[int, int, int, int]) -> Image.Image:
    im = Image.new('RGBA', (size, size), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    d.ellipse([2, 2, size - 3, size - 3], fill=bg, outline=ring, width=3)
    d.ellipse([6, 6, size - 7, size - 7], outline=(ring[0], ring[1], ring[2], 95), width=1)
    pad = size // 3
    w = max(3, size // 12)
    d.line([(pad, pad), (size - pad, size - pad)], fill=xcol, width=w)
    d.line([(size - pad, pad), (pad, size - pad)], fill=xcol, width=w)
    return im


def _well(size: int, edge: tuple[int, int, int], glow: tuple[int, int, int]) -> Image.Image:
    im = Image.new('RGBA', (size, size), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    d.rounded_rectangle([1, 1, size - 2, size - 2], radius=6, fill=(10, 15, 22, 220), outline=(*edge, 255), width=3)
    d.rounded_rectangle([5, 5, size - 6, size - 6], radius=4, outline=(*glow, 130), width=2)
    return im


def _build_altar_bg() -> Image.Image:
    cropped = _crop_altar()
    # Slightly darken far-left drawer interior and top bar center for ultra-high text contrast,
    # while leaving the sculpted bronze-gold ring and glowing conduit completely crisp.
    im = cropped.resize((WINDOW_W, WINDOW_H), Image.Resampling.LANCZOS).convert('RGBA')
    overlay = Image.new('RGBA', (WINDOW_W, WINDOW_H), (0, 0, 0, 0))
    d = ImageDraw.Draw(overlay)
    # Subtle inner vignette for left drawer cards readability
    d.rounded_rectangle([32, 54, 258, 542], radius=4, fill=(6, 10, 16, 48))
    # Subtle dark scrim behind top crown % readout
    d.rounded_rectangle([360, 46, 670, 128], radius=10, fill=(6, 10, 16, 72))
    # Mirror-balanced sculpted Supplement pedestal on lower-right side of ring (608, 396, 48x48)
    sx, sy, sw = 608, 396, 48
    d.rounded_rectangle([sx - 4, sy - 4, sx + sw + 4, sy + sw + 4], radius=7, fill=(14, 18, 25, 225), outline=(140, 114, 68, 220), width=2)
    d.rounded_rectangle([sx - 1, sy - 1, sx + sw + 1, sy + sw + 1], radius=5, outline=(95, 192, 208, 125), width=1)
    # Subtle action plinth darkening at bottom right so buttons sit solidly grounded
    d.rounded_rectangle([294, 514, 738, 558], radius=6, fill=(6, 10, 16, 95))
    out = Image.alpha_composite(im, overlay)
    return out.resize((1024, 1024), Image.Resampling.LANCZOS)


def build_all() -> dict[str, bytes]:
    assets: dict[str, bytes] = {}
    def put(name: str, img: Image.Image) -> None:
        assets[PREFIX + name + '.dds'] = encode_dds(img)

    # 1. Sculpted altar base plate
    put('altar_bg', _build_altar_bg())

    # 2. Sculpted buttons (256x64 POT for crisp wide bevels)
    put('btn_gold', _bevel_plate(256, 64, (194, 148, 68, 255), (108, 76, 28, 255), (242, 214, 144, 255), (255, 240, 198, 220), radius=7, inner_glow=(255, 226, 152, 70)))
    put('btn_gold_over', _bevel_plate(256, 64, (222, 174, 84, 255), (132, 92, 34, 255), (255, 232, 168, 255), (255, 250, 225, 245), radius=7, inner_glow=(255, 240, 175, 110)))
    put('btn_gold_down', _bevel_plate(256, 64, (140, 100, 38, 255), (86, 58, 20, 255), (218, 186, 112, 255), (235, 206, 145, 140), radius=7))
    put('btn_gold_dis', _bevel_plate(256, 64, (58, 62, 68, 230), (34, 38, 44, 230), (96, 102, 110, 200), (120, 126, 134, 100), radius=7))

    put('btn_dark', _bevel_plate(256, 64, (28, 40, 56, 240), (14, 22, 32, 240), (122, 102, 66, 220), (185, 210, 230, 95), radius=6))
    put('btn_dark_over', _bevel_plate(256, 64, (40, 58, 80, 245), (20, 32, 46, 245), (156, 214, 228, 235), (215, 245, 252, 150), radius=6))
    put('btn_dark_down', _bevel_plate(256, 64, (16, 26, 38, 245), (10, 16, 24, 245), (110, 170, 188, 220), (130, 190, 210, 90), radius=6))
    put('btn_dark_sel', _bevel_plate(256, 64, (34, 62, 84, 250), (16, 34, 48, 250), (143, 227, 236, 255), (220, 250, 255, 170), radius=6, inner_glow=(120, 220, 240, 75)))

    put('btn_ward_on', _bevel_plate(256, 64, (26, 78, 98, 250), (12, 42, 58, 250), (140, 236, 250, 255), (220, 252, 255, 200), radius=6, inner_glow=(110, 228, 246, 95)))
    put('btn_ward_on_over', _bevel_plate(256, 64, (34, 98, 122, 255), (16, 54, 72, 255), (185, 248, 255, 255), (240, 255, 255, 220), radius=6, inner_glow=(150, 240, 255, 120)))

    # 3. Close button (64x64 POT)
    put('btn_close', _close_button(64, (18, 24, 34, 240), (176, 144, 86, 255), (235, 214, 165, 255)))
    put('btn_close_over', _close_button(64, (54, 28, 30, 250), (240, 202, 124, 255), (255, 240, 210, 255)))
    put('btn_close_down', _close_button(64, (36, 16, 18, 250), (200, 164, 96, 255), (220, 195, 150, 255)))

    # 4. Left drawer gear cards (256x64 POT)
    put('row_normal', _bevel_plate(256, 64, (18, 26, 36, 225), (11, 16, 24, 225), (72, 82, 96, 180), (120, 140, 165, 65), radius=5))
    put('row_over', _bevel_plate(256, 64, (28, 42, 58, 240), (16, 26, 38, 240), (143, 214, 228, 220), (195, 238, 248, 120), radius=5))
    put('row_sel', _bevel_plate(256, 64, (38, 52, 68, 248), (22, 30, 42, 248), (238, 204, 128, 255), (255, 236, 180, 160), radius=5, inner_glow=(238, 198, 112, 65)))

    # 5. Rarity socket wells (64x64 POT)
    for name, edge, glow in (
        ('well_common', (158, 170, 184), (210, 220, 232)),
        ('well_rare',   (112, 198, 96),  (148, 238, 130)),
        ('well_legend', (88, 164, 238),  (132, 204, 255)),
        ('well_unique', (232, 190, 96),  (255, 222, 136)),
        ('well_epic',   (234, 146, 72),  (255, 186, 112)),
        ('well_mythic', (198, 118, 236), (232, 164, 255)),
    ):
        put(name, _well(64, edge, glow))

    # 6. Progress bar fills & Rates modal overlay
    put('bar_fill_cyan', _vgrad(256, 16, (165, 242, 252, 255), (42, 148, 186, 255)))
    put('bar_fill_gold', _vgrad(256, 16, (255, 238, 176, 255), (204, 148, 48, 255)))
    put('rates_panel', _bevel_plate(512, 512, (12, 18, 28, 248), (8, 12, 20, 248), (196, 160, 92, 255), (242, 220, 160, 150), radius=8, inner_glow=(92, 176, 198, 55)))
    put('slot_empty', _bevel_plate(64, 64, (12, 18, 26, 190), (8, 12, 18, 190), (96, 82, 56, 170), (140, 126, 92, 70), radius=5))

    # Insets use subdued colors and a shallow edge so they read as part of the altar.
    panel = ((20, 29, 37, 223), (10, 17, 24, 246), (118, 102, 69, 175), (154, 174, 176, 75))
    put('readout_inset', _bevel_plate(512, 128, *panel, radius=9))
    put('bless_inset', _bevel_plate(256, 128, *panel, radius=7))
    put('footer_inset', _bevel_plate(1024, 32, *panel, radius=6))

    from enhance_feedback import build_feedback
    assets.update(build_feedback())
    return assets


if __name__ == '__main__':
    out_dir = HERE / 'preview_dds'
    out_dir.mkdir(exist_ok=True)
    built = build_all()
    total = sum(len(v) for v in built.values())
    print(f'Built {len(built)} POT DDS assets ({total / 1048576:.2f} MB uncompressed)')
    for k in sorted(built)[:12]:
        print(' ', k, len(built[k]), 'B')
