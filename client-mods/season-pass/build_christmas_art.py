"""Build native Aetherfall Christmas (Solorius Starlight) 32-bit BGRA DDS textures.

Every generated texture is 100% Power-of-Two (POT) and sized to match its actual
on-screen aspect ratio so CryEngine 1's XRenderD3D9.dll never NPOT-resamples or
stretches borders into blurry blocks:
  - Atmospheric backdrop (`backdrop.dds` 1024x512) removes perimeter filigree so
    the bottom footer sits cleanly on dark midnight aurora with zero text clutter.
  - Wide hero cathedral banner (`hero_banner.dds` 2048x256) preserves full spires
    and glowing Solorius arch at natural aspect ratio between hero text and card.
  - Text-bearing containers (`panel` 2048x1024, `topbar` 2048x64, `summary_card`
    512x64, `level_card` 512x256, `track_free`/`track_premium`/`track_advanced`
    256x256, `mission_row`/`mission_done` 2048x128,
    `hist_row`/`hist_row_over` 2048x128, `finale_bg` 2048x128, `modal_bg`
    1024x512, `box_slot*` 256x64) use crisp thin frost-gold glass bevels drawn at
    1:1 pixel density with zero intrusive corner snowflakes behind text.
  - Painted reward grid cards (`card_*` 512x256) and portrait Unlock Pass cards
    (`pass_*` 512x512) use high-res POT 9-slicing of `art/plate_*.jpg` with a
    soft dark interior scrim for high-contrast typography.
"""
from __future__ import annotations

import math
from pathlib import Path
import struct

from PIL import Image, ImageDraw, ImageEnhance, ImageFilter

HERE = Path(__file__).resolve().parent
ART = HERE / 'art'
PREFIX = 'Textures/UI/AetherfallSeasonPass/'


def _is_pow2(n: int) -> bool:
    return n > 0 and (n & (n - 1)) == 0


def encode_dds(img: Image.Image) -> bytes:
    """Encode a PIL RGBA image as an uncompressed 32-bit A8R8G8B8 (BGRA) POT DDS."""
    rgba = img.convert('RGBA')
    w, h = rgba.size
    if not (_is_pow2(w) and _is_pow2(h)):
        raise ValueError(f'Season Pass DDS must be Power-of-Two, got {w}x{h}')
    pitch = w * 4
    header = bytearray(128)
    header[0:4] = b'DDS '
    struct.pack_into('<I', header, 4, 124)
    struct.pack_into('<I', header, 8, 0x0000100F)   # CAPS|HEIGHT|WIDTH|PITCH|PIXELFORMAT
    struct.pack_into('<I', header, 12, h)
    struct.pack_into('<I', header, 16, w)
    struct.pack_into('<I', header, 20, pitch)
    struct.pack_into('<I', header, 76, 32)
    struct.pack_into('<I', header, 80, 0x00000041)  # DDPF_RGB | DDPF_ALPHAPIXELS
    struct.pack_into('<I', header, 88, 32)
    struct.pack_into('<I', header, 92, 0x00FF0000)  # R
    struct.pack_into('<I', header, 96, 0x0000FF00)  # G
    struct.pack_into('<I', header, 100, 0x000000FF) # B
    struct.pack_into('<I', header, 104, 0xFF000000) # A
    struct.pack_into('<I', header, 108, 0x00001000) # DDSCAPS_TEXTURE
    r, g, b, a = rgba.split()
    bgra = Image.merge('RGBA', (b, g, r, a)).tobytes()
    return bytes(header) + bgra


def _load(name: str) -> Image.Image:
    p = ART / name
    if not p.is_file():
        raise FileNotFoundError(f'Missing Solorius source artwork: {p}')
    return Image.open(p).convert('RGBA')


def _vgrad(w: int, h: int, top: tuple[int, int, int, int], bot: tuple[int, int, int, int]) -> Image.Image:
    col = Image.new('RGBA', (1, h))
    px = col.load()
    denom = max(1, h - 1)
    for y in range(h):
        t = y / denom
        px[0, y] = tuple(int(top[i] + (bot[i] - top[i]) * t) for i in range(4))
    return col.resize((w, h), Image.Resampling.BILINEAR)


def _hgrad(w: int, h: int, left: tuple[int, int, int, int], right: tuple[int, int, int, int]) -> Image.Image:
    row = Image.new('RGBA', (w, 1))
    px = row.load()
    denom = max(1, w - 1)
    for x in range(w):
        t = x / denom
        px[x, 0] = tuple(int(left[i] + (right[i] - left[i]) * t) for i in range(4))
    return row.resize((w, h), Image.Resampling.BILINEAR)


def _nine_slice(src: Image.Image, out_w: int, out_h: int,
                src_corner: int, dst_corner: int,
                top_center_keep: int = 0) -> Image.Image:
    """Recompose a painted ornamental plate into any POT size with 1:1 square corners."""
    sw, sh = src.size
    sc = min(src_corner, sw // 3, sh // 3)
    dc = min(dst_corner, out_w // 3, out_h // 3)
    res = Image.new('RGBA', (out_w, out_h), (0, 0, 0, 255))

    def paste_patch(box, target_box):
        tw = target_box[2] - target_box[0]
        th = target_box[3] - target_box[1]
        if tw <= 0 or th <= 0:
            return
        patch = src.crop(box).resize((tw, th), Image.Resampling.LANCZOS)
        res.paste(patch, (target_box[0], target_box[1]))

    paste_patch((sc, sc, sw - sc, sh - sc), (dc, dc, out_w - dc, out_h - dc))
    paste_patch((sc, sh - sc, sw - sc, sh), (dc, out_h - dc, out_w - dc, out_h))
    paste_patch((0, sc, sc, sh - sc), (0, dc, dc, out_h - dc))
    paste_patch((sw - sc, sc, sw, sh - sc), (out_w - dc, dc, out_w, out_h - dc))

    if top_center_keep > 0:
        scale = dc / max(1, sc)
        s_mid = min(top_center_keep, (sw - 2 * sc) // 2)
        d_mid = max(8, min(int(round(s_mid * scale)), (out_w - 2 * dc) // 2))
        sx0, sx1 = sw // 2 - s_mid, sw // 2 + s_mid
        dx0, dx1 = out_w // 2 - d_mid, out_w // 2 + d_mid
        if sx0 > sc and dx0 > dc:
            paste_patch((sc, 0, sx0, sc), (dc, 0, dx0, dc))
            paste_patch((sx1, 0, sw - sc, sc), (dx1, 0, out_w - dc, dc))
        paste_patch((sx0, 0, sx1, sc), (dx0, 0, dx1, dc))
    else:
        paste_patch((sc, 0, sw - sc, sc), (dc, 0, out_w - dc, dc))

    paste_patch((0, 0, sc, sc), (0, 0, dc, dc))
    paste_patch((sw - sc, 0, sw, sc), (out_w - dc, 0, out_w, dc))
    paste_patch((0, sh - sc, sc, sh), (0, out_h - dc, dc, out_h))
    paste_patch((sw - sc, sh - sc, sw, sh), (out_w - dc, out_h - dc, out_w, out_h))
    return res


def _tint_grade_glow(img: Image.Image, rgb: tuple[int, int, int], strength: float = 0.16) -> Image.Image:
    """Fast radial tint glow generated at 1/4 resolution and smoothly upscaled."""
    w, h = img.size
    gw, gh = max(32, w // 4), max(16, h // 4)
    overlay = Image.new('RGBA', (gw, gh), (0, 0, 0, 0))
    px = overlay.load()
    cx, cy = gw * 0.5, gh * 0.34
    rx, ry = gw * 0.55, gh * 0.55
    for y in range(gh):
        dy = (y - cy) / ry
        for x in range(gw):
            dx = (x - cx) / rx
            d = math.hypot(dx, dy)
            if d < 1.0:
                a = int(255 * strength * ((1.0 - d) ** 1.8))
                px[x, y] = (rgb[0], rgb[1], rgb[2], a)
    if (gw, gh) != (w, h):
        overlay = overlay.resize((w, h), Image.Resampling.BILINEAR)
    return Image.alpha_composite(img, overlay)


def _apply_readability_scrim(img: Image.Image, inset_x: int, inset_y: int,
                             alpha: int = 108, radius: int = 10) -> Image.Image:
    """Soft dark navy center scrim inside painted cards so text & icons stay crisp."""
    w, h = img.size
    scrim = Image.new('RGBA', (w, h), (0, 0, 0, 0))
    d = ImageDraw.Draw(scrim)
    d.rounded_rectangle([inset_x, inset_y, w - 1 - inset_x, h - 1 - inset_y],
                        radius=radius, fill=(6, 11, 22, alpha))
    scrim = scrim.filter(ImageFilter.GaussianBlur(radius=4))
    return Image.alpha_composite(img, scrim)


def _draw_glass_frame(w: int, h: int,
                      top: tuple[int, int, int], bot: tuple[int, int, int],
                      border_outer: tuple[int, int, int], border_inner: tuple[int, int, int],
                      corner_accent: tuple[int, int, int],
                      glow_top: int = 24, corner: int = 10,
                      left_bar: tuple[int, int, int] | None = None,
                      top_aura: tuple[int, int, int] | None = None) -> Image.Image:
    """Crisp 1:1 dark Solorius glass frame with thin metallic frost-gold bevel.

    Total frame border stays strictly inside the outer 6-10 px rim so text,
    buttons, and progress bars never collide with ornate scrollwork.
    """
    img = _vgrad(w, h, (*top, 255), (*bot, 255))
    if top_aura is not None:
        img = _tint_grade_glow(img, top_aura, 0.14)
    if glow_top > 0:
        sheen_h = max(4, min(h // 2, 48))
        sheen = _vgrad(w, sheen_h, (235, 244, 255, glow_top), (235, 244, 255, 0))
        img.alpha_composite(sheen, (0, 2))
    d = ImageDraw.Draw(img)
    # 1 px deep outer shadow, 2 px metallic bevel, 1 px recessed dark groove, 1 px inner hairline
    d.rectangle([0, 0, w - 1, h - 1], outline=(5, 9, 18, 255), width=1)
    d.rectangle([1, 1, w - 2, h - 2], outline=(*border_outer, 255), width=2)
    d.rectangle([3, 3, w - 4, h - 4], outline=(6, 10, 18, 235), width=1)
    d.rectangle([4, 4, w - 5, h - 5], outline=(*border_inner, 195), width=1)
    # Subtle bright top highlight line
    if w > 24:
        d.line([(corner + 6, 2), (w - corner - 7, 2)], fill=(*corner_accent, 185), width=1)
    # Clean, compact metallic corner brackets strictly in the outer rim
    c = max(6, min(corner, h // 4, w // 12))
    for (x0, y0, sx, sy) in ((2, 2, 1, 1), (w - 3, 2, -1, 1), (2, h - 3, 1, -1), (w - 3, h - 3, -1, -1)):
        d.line([(x0, y0), (x0 + sx * c, y0)], fill=(*corner_accent, 255), width=2)
        d.line([(x0, y0), (x0, y0 + sy * c)], fill=(*corner_accent, 255), width=2)
        jx, jy = x0 + sx * 3, y0 + sy * 3
        d.rectangle([jx - 1, jy - 1, jx, jy], fill=(255, 246, 214, 235))
    if left_bar is not None and h > 16:
        bar_w = max(4, min(6, w // 320))
        d.rectangle([5, 7, 5 + bar_w, h - 8], fill=(*left_bar, 245))
        # Soft horizontal fade from the left accent bar
        fade_w = min(140, w // 8)
        fade = _hgrad(fade_w, h - 14, (*left_bar, 42), (*left_bar, 0))
        img.alpha_composite(fade, (6 + bar_w, 7))
    return img


def _draw_bevel_button(w: int, h: int, top: tuple[int, int, int], bot: tuple[int, int, int],
                       border_outer: tuple[int, int, int], border_inner: tuple[int, int, int],
                       corner_accent: tuple[int, int, int], glow_top: int = 44,
                       underline: tuple[int, int, int] | None = None) -> Image.Image:
    img = _vgrad(w, h, (*top, 255), (*bot, 255))
    sheen = _vgrad(w, max(4, h // 2), (255, 248, 224, glow_top), (255, 248, 224, 0))
    img.alpha_composite(sheen, (0, 2))
    d = ImageDraw.Draw(img)
    d.rectangle([0, 0, w - 1, h - 1], outline=(*border_outer, 255), width=2)
    d.rectangle([2, 2, w - 3, h - 3], outline=(*border_inner, 220), width=1)
    d.line([(8, 2), (w - 9, 2)], fill=(*corner_accent, 210), width=1)
    c = max(6, min(11, h // 5))
    for (x0, y0, sx, sy) in ((3, 3, 1, 1), (w - 4, 3, -1, 1), (3, h - 4, 1, -1), (w - 4, h - 4, -1, -1)):
        d.line([(x0, y0), (x0 + sx * c, y0)], fill=(*corner_accent, 255), width=2)
        d.line([(x0, y0), (x0, y0 + sy * c)], fill=(*corner_accent, 255), width=2)
        d.point((x0 + sx * 2, y0 + sy * 2), fill=(255, 248, 220, 240))
    if underline is not None:
        d.rectangle([8, h - 6, w - 9, h - 3], fill=(*underline, 255))
    return img


def _make_backdrop(w: int = 1024, h: int = 512) -> Image.Image:
    """Borderless midnight-aurora atmospheric canvas cropped cleanly inside bg_aurora's outer frame."""
    src = _load('bg_aurora.jpg')
    sw, sh = src.size
    # Crop strictly inside bg_aurora's perimeter scrollwork so footer & edges sit on clean aurora sky.
    inner = src.crop((int(sw * 0.11), int(sh * 0.11), int(sw * 0.89), int(sh * 0.89)))
    bg = inner.resize((w, h), Image.Resampling.LANCZOS)
    # Gentle edge darkening for crisp UI contrast without any visible border line
    shade = _vgrad(w, h, (5, 10, 22, 72), (4, 8, 18, 128))
    return Image.alpha_composite(bg, shade)


def _make_rarity_well(grade_rgb: tuple[int, int, int], rim_rgb: tuple[int, int, int],
                      size: int = 128, glow: float = 0.42) -> Image.Image:
    """Crisp beveled Aion item-grade icon socket pedestal (128x128 POT)."""
    img = _vgrad(size, size, (8, 13, 24, 255), (4, 7, 14, 255))
    halo = Image.new('RGBA', (size, size), (0, 0, 0, 0))
    px = halo.load()
    half = (size - 1) / 2.0
    for y in range(size):
        ny = abs((y - half) / half)
        for x in range(size):
            nx = abs((x - half) / half)
            edge = max(nx, ny)
            center = 1.0 - min(1.0, math.hypot(nx, ny))
            a_edge = max(0.0, (edge - 0.62) / 0.38) ** 1.7 * glow
            a_ctr = (center ** 1.5) * (glow * 0.45)
            a = min(255, int(255 * (a_edge + a_ctr)))
            if a > 0:
                px[x, y] = (grade_rgb[0], grade_rgb[1], grade_rgb[2], a)
    img = Image.alpha_composite(img, halo)
    d = ImageDraw.Draw(img)
    d.rectangle([0, 0, size - 1, size - 1], outline=(10, 14, 22, 255), width=2)
    d.rectangle([2, 2, size - 3, size - 3], outline=(*rim_rgb, 255), width=4)
    d.rectangle([6, 6, size - 7, size - 7], outline=(*grade_rgb, 235), width=2)
    d.rectangle([8, 8, size - 9, size - 9], outline=(6, 10, 18, 220), width=2)
    for (cx, cy) in ((6, 6), (size - 7, 6), (6, size - 7), (size - 7, size - 7)):
        d.polygon([(cx, cy - 5), (cx + 5, cy), (cx, cy + 5), (cx - 5, cy)],
                  fill=(*rim_rgb, 255), outline=(255, 252, 240, 230))
    return img


def _make_close_btn(bg_top, bg_bot, rim, x_col, size: int = 64) -> Image.Image:
    img = _draw_bevel_button(size, size, bg_top, bg_bot, rim, (40, 28, 34), (245, 224, 168), glow_top=52)
    hi = Image.new('RGBA', (size * 2, size * 2), (0, 0, 0, 0))
    hd = ImageDraw.Draw(hi)
    pad = int(size * 0.58)
    end = size * 2 - pad
    hd.line([(pad, pad + 3), (end, end + 3)], fill=(8, 4, 8, 210), width=10)
    hd.line([(end, pad + 3), (pad, end + 3)], fill=(8, 4, 8, 210), width=10)
    hd.line([(pad, pad), (end, end)], fill=(*x_col, 255), width=8)
    hd.line([(end, pad), (pad, end)], fill=(*x_col, 255), width=8)
    hi = hi.resize((size, size), Image.Resampling.LANCZOS)
    return Image.alpha_composite(img, hi)


def _make_seal_claimed(size: int = 64) -> Image.Image:
    """Crisp circular emerald-and-gold Solorius check medallion (64x64 POT)."""
    hi = Image.new('RGBA', (size * 2, size * 2), (0, 0, 0, 0))
    d = ImageDraw.Draw(hi)
    s = size * 2
    m = 10
    d.ellipse([m, m, s - m, s - m], fill=(16, 62, 48, 242), outline=(232, 198, 118, 255), width=8)
    d.ellipse([m + 9, m + 9, s - m - 9, s - m - 9], outline=(112, 232, 178, 200), width=3)
    pts = [(int(s * 0.29), int(s * 0.52)), (int(s * 0.45), int(s * 0.68)), (int(s * 0.72), int(s * 0.35))]
    d.line([(x, y + 4) for x, y in pts], fill=(6, 22, 16, 210), width=12, joint='curve')
    d.line(pts, fill=(246, 232, 178, 255), width=10, joint='curve')
    return hi.resize((size, size), Image.Resampling.LANCZOS)


def _make_seal_locked(size: int = 64) -> Image.Image:
    """Crisp frost-silver padlock badge for locked cards (64x64 POT)."""
    hi = Image.new('RGBA', (size * 2, size * 2), (0, 0, 0, 0))
    d = ImageDraw.Draw(hi)
    s = size * 2
    d.ellipse([10, 10, s - 10, s - 10], fill=(10, 17, 30, 224), outline=(146, 174, 208, 235), width=6)
    d.arc([40, 28, 88, 74], start=180, end=360, fill=(208, 226, 246, 245), width=8)
    d.line([(44, 50), (44, 64)], fill=(208, 226, 246, 245), width=8)
    d.line([(84, 50), (84, 64)], fill=(208, 226, 246, 245), width=8)
    d.rounded_rectangle([34, 62, 94, 98], radius=9, fill=(44, 62, 88, 255), outline=(218, 196, 146, 245), width=5)
    d.ellipse([57, 73, 71, 87], fill=(238, 218, 168, 255))
    return hi.resize((size, size), Image.Resampling.LANCZOS)


def _make_crest(filename: str, size: int = 128) -> Image.Image:
    src = _load(filename)
    w, h = src.size
    side = min(w, h)
    src = src.crop(((w - side) // 2, (h - side) // 2, (w + side) // 2, (h + side) // 2))
    src = src.resize((size, size), Image.Resampling.LANCZOS)
    px = src.load()
    cx, cy = size / 2.0, size / 2.0
    max_r = size * 0.48
    for y in range(size):
        for x in range(size):
            r, g, b, _ = px[x, y]
            lum = max(r, g, b)
            dist = math.hypot(x - cx, y - cy)
            if dist > max_r:
                a = 0
            elif lum < 16:
                a = 0
            elif lum < 44:
                a = int((lum - 16) / 28.0 * 255)
            else:
                a = 255
            if dist > max_r * 0.90:
                fade = max(0.0, (max_r - dist) / (max_r * 0.10))
                a = int(a * fade)
            px[x, y] = (r, g, b, a)
    return src


def _make_hero_banner(w: int = 2048, h: int = 256) -> Image.Image:
    """High-res 2048x256 POT banner keeping the Solorius winter cathedral crisp & un-squished.

    Composes the full cathedral spires + glowing Solorius arch cleanly into the
    scenic center-right window (between left hero text and right Level Card) over
    deep starry northern-lights sky with a sleek 2 px frost-gold border.
    """
    src = _load('hero_banner.jpg')
    sw, sh = src.size

    # Base sky: left starry aurora section stretched smoothly across full banner width
    sky_crop = src.crop((0, int(sh * 0.04), int(sw * 0.50), int(sh * 0.62)))
    banner = sky_crop.resize((w, h), Image.Resampling.LANCZOS)
    banner = ImageEnhance.Brightness(banner).enhance(0.68)

    # Cathedral + glowing archway showcase crop (preserving full top spire and arch!)
    # Aspect ratio of crop is ~1.58:1; on a 2048x256 texture stretched ~1.25x horizontally on 1080p,
    # sizing the pasted art to ~600x256 keeps the cathedral naturally proportioned and razor-sharp.
    art_crop = src.crop((int(sw * 0.24), int(sh * 0.03), sw, int(sh * 0.84)))
    aw, ah = art_crop.size
    art_w = min(int(w * 0.44), max(480, int(round(h * (aw / ah) * 1.15))))
    cathedral = art_crop.resize((art_w, h), Image.Resampling.LANCZOS)
    cathedral = ImageEnhance.Contrast(cathedral).enhance(1.06)
    cathedral = ImageEnhance.Color(cathedral).enhance(1.08)

    # Smooth horizontal feather mask so the cathedral blends seamlessly into the aurora sky
    mask = Image.new('L', (art_w, h), 255)
    mpx = mask.load()
    fade_l = int(art_w * 0.24)
    fade_r = int(art_w * 0.20)
    for x in range(art_w):
        if x < fade_l:
            val = int(255 * ((x / max(1, fade_l)) ** 1.4))
        elif x > art_w - fade_r:
            val = int(255 * (((art_w - x) / max(1, fade_r)) ** 1.3))
        else:
            val = 255
        for y in range(h):
            mpx[x, y] = val

    # Place cathedral so the main spires sit centered around u=0.58 (open gap between left text & SPLevelCard)
    paste_x = int(w * 0.41)
    banner.paste(cathedral, (paste_x, 0), mask)

    # Directional readability scrim: dark left 42% for crisp typography, clear cathedral 44..74%, soft right under SPLevelCard
    shade = Image.new('RGBA', (w, h), (0, 0, 0, 0))
    spx = shade.load()
    for x in range(w):
        u = x / max(1, w - 1)
        if u < 0.36:
            a = int(172 - u * 85)
        elif u < 0.48:
            t = (u - 0.36) / 0.12
            a = int(141 * (1.0 - t) + 10 * t)
        elif u < 0.72:
            a = 10
        else:
            t = (u - 0.72) / 0.28
            a = int(10 + 148 * (t ** 1.15))
        for y in range(h):
            vb = int(46 * ((y / max(1, h - 1)) ** 2.4))
            spx[x, y] = (5, 10, 22, min(225, a + vb))
    banner = Image.alpha_composite(banner, shade)

    # Crisp thin frost-gold frame (only 4 px total rim, zero intrusive scrollwork!)
    d = ImageDraw.Draw(banner)
    d.rectangle([0, 0, w - 1, h - 1], outline=(6, 10, 18, 255), width=1)
    d.rectangle([1, 1, w - 2, h - 2], outline=(198, 168, 108, 255), width=2)
    d.rectangle([3, 3, w - 4, h - 4], outline=(112, 162, 212, 175), width=1)
    for (x0, y0, sx, sy) in ((4, 4, 1, 1), (w - 5, 4, -1, 1), (4, h - 5, 1, -1), (w - 5, h - 5, -1, -1)):
        d.line([(x0, y0), (x0 + sx * 14, y0)], fill=(242, 216, 156, 255), width=2)
        d.line([(x0, y0), (x0, y0 + sy * 14)], fill=(242, 216, 156, 255), width=2)
    return banner


def _make_rail_node(w: int, h: int, top, bot, border, accent, star: bool = False) -> Image.Image:
    img = _draw_bevel_button(w, h, top, bot, border, (14, 24, 42), accent, glow_top=52)
    if star:
        d = ImageDraw.Draw(img)
        for sx in (20, w - 21):
            cy = h // 2
            d.polygon([(sx, cy - 8), (sx + 3, cy - 2), (sx + 8, cy), (sx + 3, cy + 2),
                       (sx, cy + 8), (sx - 3, cy + 2), (sx - 8, cy), (sx - 3, cy - 2)],
                      fill=(255, 232, 158, 255))
    return img


def _make_xp_fill(w: int = 512, h: int = 32) -> Image.Image:
    base = _hgrad(w, h, (168, 118, 36, 255), (252, 224, 134, 255))
    sheen = _vgrad(w, h, (255, 252, 234, 105), (90, 52, 10, 40))
    img = Image.alpha_composite(base, sheen)
    d = ImageDraw.Draw(img)
    d.line([(0, 1), (w - 1, 1)], fill=(255, 246, 206, 220), width=1)
    d.line([(0, h - 2), (w - 1, h - 2)], fill=(118, 76, 20, 220), width=1)
    return img


def _make_divider(w: int = 1024, h: int = 8) -> Image.Image:
    img = Image.new('RGBA', (w, h), (0, 0, 0, 0))
    px = img.load()
    mid = w / 2.0
    for x in range(w):
        fade = max(0.0, 1.0 - (abs(x - mid) / mid) ** 1.45)
        a = int(225 * fade)
        px[x, h // 2] = (224, 194, 126, a)
        px[x, h // 2 - 1] = (140, 184, 228, int(a * 0.45))
    return img


def _make_qty_pill(w: int = 64, h: int = 32) -> Image.Image:
    img = Image.new('RGBA', (w, h), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    d.rounded_rectangle([1, 2, w - 2, h - 3], radius=8,
                        fill=(8, 13, 24, 240), outline=(218, 186, 114, 248), width=2)
    return img


def build_all() -> dict[str, bytes]:
    """Generate every Solorius Starlight native POT DDS texture as `{rel_path: dds_bytes}`."""
    plate_free = _load('plate_free.jpg')
    plate_prem = _load('plate_premium.jpg')
    plate_adv = _load('plate_advanced.jpg')
    plate_ready = _load('plate_ready.jpg')
    plate_mile = _load('plate_milestone.jpg')

    # Painted 512x256 POT reward grid cards (refined corners + dark interior scrim for crisp text!)
    def make_card(plate: Image.Image, dst_corner: int = 44, top_star: int = 0) -> Image.Image:
        base = _nine_slice(plate, 512, 256, src_corner=210, dst_corner=dst_corner, top_center_keep=top_star)
        return _apply_readability_scrim(base, inset_x=26, inset_y=20, alpha=102, radius=10)

    card_free = make_card(plate_free, 44)
    card_prem = make_card(plate_prem, 44)
    card_adv = make_card(plate_adv, 44)
    card_ready = make_card(plate_ready, 46)
    card_mile = make_card(plate_mile, 42, top_star=120)

    card_claimed = ImageEnhance.Brightness(ImageEnhance.Color(card_free).enhance(0.55)).enhance(0.74)
    card_claimed = _tint_grade_glow(card_claimed, (64, 186, 152), 0.14)
    card_locked = ImageEnhance.Brightness(ImageEnhance.Color(card_free).enhance(0.35)).enhance(0.54)
    card_hover = ImageEnhance.Brightness(card_ready).enhance(1.08)

    # Painted 512x512 POT Unlock Pass showcase cards (1:1 corners + clean dark text interior!)
    def make_pass_card(plate: Image.Image) -> Image.Image:
        base = _nine_slice(plate, 512, 512, src_corner=180, dst_corner=62)
        return _apply_readability_scrim(base, inset_x=38, inset_y=36, alpha=118, radius=12)

    pass_free = make_pass_card(plate_free)
    pass_prem = make_pass_card(plate_prem)
    pass_adv = make_pass_card(plate_adv)

    # Crisp 1:1 POT sleek glass frames for all text-bearing panels & wide rows (zero stretched scrollwork!)
    panel_main = _draw_glass_frame(
        2048, 1024, (9, 16, 30), (6, 11, 22),
        (178, 150, 96), (76, 110, 152), (236, 210, 148),
        glow_top=18, corner=14,
    )
    panel_top = _draw_glass_frame(
        2048, 64, (13, 23, 42), (8, 15, 28),
        (178, 150, 96), (78, 114, 158), (236, 210, 148),
        glow_top=26, corner=8,
    )
    panel_summary = _draw_glass_frame(
        512, 64, (14, 24, 44), (9, 16, 30),
        (146, 164, 192), (62, 92, 130), (218, 194, 136),
        glow_top=22, corner=8, left_bar=(126, 178, 228),
    )
    panel_level = _draw_glass_frame(
        512, 256, (12, 22, 40), (7, 13, 26),
        (206, 176, 112), (86, 128, 176), (246, 220, 158),
        glow_top=28, corner=10, top_aura=(102, 168, 224),
    )
    panel_modal = _draw_glass_frame(
        1024, 512, (12, 22, 40), (7, 13, 25),
        (214, 182, 114), (88, 126, 172), (250, 224, 162),
        glow_top=24, corner=12, top_aura=(96, 154, 214),
    )
    panel_finale = _draw_glass_frame(
        2048, 128, (18, 26, 44), (10, 16, 30),
        (216, 180, 106), (112, 102, 76), (252, 226, 156),
        glow_top=24, corner=10, top_aura=(232, 186, 98),
    )
    mission_row = _draw_glass_frame(
        2048, 128, (12, 21, 38), (8, 14, 26),
        (106, 134, 168), (52, 76, 108), (194, 178, 134),
        glow_top=18, corner=8, left_bar=(116, 172, 226),
    )
    mission_done = _draw_glass_frame(
        2048, 128, (14, 38, 36), (8, 24, 26),
        (210, 180, 108), (74, 154, 122), (246, 220, 154),
        glow_top=22, corner=8, left_bar=(92, 224, 168),
    )
    hist_row = _draw_glass_frame(
        2048, 128, (12, 21, 38), (8, 14, 26),
        (114, 142, 176), (54, 80, 114), (206, 184, 132),
        glow_top=18, corner=8, left_bar=(168, 196, 228),
    )
    hist_row_over = _draw_glass_frame(
        2048, 128, (20, 34, 58), (12, 22, 40),
        (228, 196, 122), (96, 132, 174), (252, 228, 164),
        glow_top=28, corner=8, left_bar=(244, 210, 124),
    )
    box_slot = _draw_glass_frame(
        256, 64, (14, 24, 42), (9, 16, 30),
        (108, 136, 172), (52, 76, 108), (192, 176, 132),
        glow_top=18, corner=6,
    )
    box_slot_over = _draw_glass_frame(
        256, 64, (24, 38, 64), (14, 24, 44),
        (232, 198, 120), (96, 132, 174), (252, 228, 164),
        glow_top=30, corner=6,
    )
    # Slim 512x64 POT glass strips for Level 30 Finale cards (Rewards strip & Unlock Pass cards)
    fin_free = _draw_glass_frame(
        512, 64, (15, 25, 44), (9, 16, 30),
        (146, 172, 204), (62, 92, 130), (214, 228, 244),
        glow_top=20, corner=6, left_bar=(148, 206, 246),
    )
    fin_prem = _draw_glass_frame(
        512, 64, (12, 34, 34), (8, 22, 24),
        (188, 168, 104), (66, 138, 114), (236, 214, 152),
        glow_top=22, corner=6, left_bar=(88, 218, 164),
    )
    fin_adv = _draw_glass_frame(
        512, 64, (36, 18, 28), (22, 10, 18),
        (218, 182, 108), (132, 72, 78), (252, 226, 158),
        glow_top=24, corner=6, left_bar=(244, 196, 104),
    )
    fin_ready = _draw_glass_frame(
        512, 64, (44, 34, 18), (24, 18, 10),
        (248, 212, 124), (168, 132, 66), (255, 242, 186),
        glow_top=32, corner=6, left_bar=(255, 222, 126),
    )
    fin_claimed = _draw_glass_frame(
        512, 64, (12, 28, 28), (8, 18, 20),
        (114, 164, 146), (52, 98, 86), (174, 214, 192),
        glow_top=14, corner=6, left_bar=(92, 208, 162),
    )
    fin_hover = _draw_glass_frame(
        512, 64, (30, 42, 66), (16, 26, 46),
        (246, 212, 132), (118, 152, 192), (255, 240, 182),
        glow_top=34, corner=6, left_bar=(252, 224, 144),
    )

    # Themed 256x256 POT glass frames for the 3 left track header cards (Free / Premium / Advanced)
    track_free = _draw_glass_frame(
        256, 256, (14, 24, 46), (8, 15, 30),
        (156, 184, 218), (72, 108, 152), (222, 238, 255),
        glow_top=24, corner=10, left_bar=(136, 206, 250), top_aura=(104, 178, 238),
    )
    track_prem = _draw_glass_frame(
        256, 256, (11, 34, 34), (7, 21, 24),
        (198, 172, 104), (68, 146, 118), (242, 218, 148),
        glow_top=24, corner=10, left_bar=(92, 224, 168), top_aura=(74, 198, 148),
    )
    track_adv = _draw_glass_frame(
        256, 256, (38, 16, 26), (22, 9, 17),
        (224, 186, 108), (146, 74, 82), (255, 228, 158),
        glow_top=24, corner=10, left_bar=(248, 198, 104), top_aura=(228, 128, 112),
    )

    xp_bg = _vgrad(512, 32, (6, 11, 22, 255), (12, 20, 36, 255))
    xpd = ImageDraw.Draw(xp_bg)
    xpd.rectangle([0, 0, 511, 31], outline=(78, 104, 138, 255), width=2)
    xpd.rectangle([2, 2, 509, 29], outline=(4, 8, 16, 235), width=1)

    images: dict[str, Image.Image] = {
        # Window & panels (100% POT!)
        'window': Image.new('RGBA', (64, 64), (6, 11, 22, 255)),
        'backdrop': _make_backdrop(1024, 512),
        'topbar': panel_top,
        'panel': panel_main,
        'summary_card': panel_summary,
        'level_card': panel_level,
        'hero_banner': _make_hero_banner(2048, 256),
        'finale_bg': panel_finale,
        'modal_bg': panel_modal,
        'modal_shade': Image.new('RGBA', (64, 64), (3, 7, 15, 214)),

        # Crests & Track Header Frames (128x128 & 256x256 POT)
        'crest_free': _make_crest('crest_free.jpg', 128),
        'crest_premium': _make_crest('crest_premium.jpg', 128),
        'crest_advanced': _make_crest('crest_advanced.jpg', 128),
        'track_free': track_free,
        'track_premium': track_prem,
        'track_advanced': track_adv,

        # Painted landscape reward grid cards (512x256 POT)
        'card_free': card_free,
        'card_premium': card_prem,
        'card_advanced': card_adv,
        'card_milestone': card_mile,
        'card_ready': card_ready,
        'card_claimed': card_claimed,
        'card_locked': card_locked,
        'card_hover': card_hover,

        # Painted portrait Unlock Pass showcase cards (512x512 POT)
        'pass_free': pass_free,
        'pass_premium': pass_prem,
        'pass_advanced': pass_adv,

        # Aion item-grade beveled icon pedestals (128x128 POT)
        'icon_well': _make_rarity_well((176, 198, 224), (168, 194, 224), 128, 0.34),
        'well_common': _make_rarity_well((184, 200, 220), (168, 186, 210), 128, 0.32),
        'well_rare': _make_rarity_well((96, 214, 118), (118, 228, 136), 128, 0.44),
        'well_legend': _make_rarity_well((92, 168, 255), (122, 188, 255), 128, 0.48),
        'well_unique': _make_rarity_well((246, 204, 96), (252, 220, 126), 128, 0.50),
        'well_epic': _make_rarity_well((246, 148, 66), (255, 174, 96), 128, 0.52),
        'well_mythic': _make_rarity_well((206, 124, 248), (226, 156, 255), 128, 0.56),
        'qty_pill': _make_qty_pill(64, 32),
        'seal_claimed': _make_seal_claimed(64),
        'seal_locked': _make_seal_locked(64),

        # Connected level progression rail (256x64 & 64x16 POT)
        'lvl_reached': _make_rail_node(256, 64, (44, 58, 84), (24, 34, 54), (218, 184, 108), (246, 218, 148), False),
        'lvl_current': _make_rail_node(256, 64, (94, 68, 24), (48, 34, 12), (252, 220, 124), (255, 244, 194), True),
        'lvl_future': _make_rail_node(256, 64, (18, 28, 46), (10, 17, 30), (88, 114, 148), (144, 174, 210), False),
        'lvl_milestone': _make_rail_node(256, 64, (28, 46, 82), (16, 26, 52), (238, 198, 110), (255, 232, 162), True),
        'rail_line_lit': _vgrad(64, 16, (250, 222, 138, 255), (164, 116, 40, 255)),
        'rail_line_dim': _vgrad(64, 16, (62, 86, 118, 210), (26, 40, 62, 210)),

        # Tabs & Buttons (256x64 POT)
        'tab': _draw_bevel_button(256, 64, (18, 30, 50), (10, 18, 32), (82, 108, 142), (34, 52, 78), (148, 178, 214), 26),
        'tab_over': _draw_bevel_button(256, 64, (28, 46, 74), (16, 28, 48), (176, 156, 108), (74, 104, 142), (236, 212, 152), 48),
        'tab_active': _draw_bevel_button(256, 64, (42, 38, 28), (20, 26, 42), (236, 198, 114), (112, 92, 52), (255, 234, 170), 60, underline=(248, 210, 118)),

        'btn': _draw_bevel_button(256, 64, (24, 38, 62), (12, 22, 38), (114, 142, 178), (44, 64, 94), (186, 208, 234), 32),
        'btn_over': _draw_bevel_button(256, 64, (36, 56, 88), (20, 34, 56), (218, 188, 122), (84, 112, 148), (248, 224, 162), 54),
        'btn_down': _draw_bevel_button(256, 64, (16, 26, 44), (24, 38, 60), (192, 160, 98), (58, 78, 108), (222, 192, 128), 18),
        'btn_disabled': _draw_bevel_button(256, 64, (16, 22, 34), (11, 16, 26), (56, 68, 86), (26, 34, 46), (88, 102, 120), 12),

        'btn_gold': _draw_bevel_button(256, 64, (128, 30, 44), (72, 14, 24), (238, 198, 112), (166, 68, 78), (255, 234, 170), 58),
        'btn_gold_over': _draw_bevel_button(256, 64, (158, 42, 58), (94, 20, 32), (255, 226, 148), (204, 96, 104), (255, 246, 204), 76),
        'btn_gold_down': _draw_bevel_button(256, 64, (88, 18, 30), (116, 26, 40), (206, 166, 86), (126, 44, 56), (234, 200, 126), 24),

        'btn_emerald': _draw_bevel_button(256, 64, (20, 86, 68), (10, 48, 38), (226, 194, 116), (62, 146, 118), (250, 230, 164), 56),
        'btn_emerald_over': _draw_bevel_button(256, 64, (30, 112, 88), (16, 66, 52), (250, 222, 144), (92, 182, 150), (255, 244, 196), 74),
        'btn_emerald_down': _draw_bevel_button(256, 64, (12, 56, 44), (20, 76, 60), (192, 160, 92), (42, 108, 86), (224, 196, 128), 24),

        # Bespoke painted Solorius Close button (64x64 POT)
        'btn_close': _make_close_btn((86, 24, 34), (48, 12, 20), (218, 184, 110), (248, 234, 198), 64),
        'btn_close_over': _make_close_btn((138, 36, 50), (78, 18, 28), (252, 224, 146), (255, 250, 234), 64),
        'btn_close_down': _make_close_btn((62, 16, 24), (82, 22, 32), (192, 158, 92), (226, 206, 164), 64),

        # Progress bar, Missions, History rows, Finale strips, Box Slots, Divider (all POT)
        'xp_bg': xp_bg,
        'xp_fill': _make_xp_fill(512, 32),
        'mission_row': mission_row,
        'mission_done': mission_done,
        'hist_row': hist_row,
        'hist_row_over': hist_row_over,
        'fin_free': fin_free,
        'fin_premium': fin_prem,
        'fin_advanced': fin_adv,
        'fin_ready': fin_ready,
        'fin_claimed': fin_claimed,
        'fin_hover': fin_hover,
        'box_slot': box_slot,
        'box_slot_over': box_slot_over,
        'divider': _make_divider(1024, 8),
    }
    return {PREFIX + name + '.dds': encode_dds(img) for name, img in images.items()}


def write_all(root: Path) -> list[Path]:
    written: list[Path] = []
    for rel, data in build_all().items():
        dst = root / rel
        dst.parent.mkdir(parents=True, exist_ok=True)
        dst.write_bytes(data)
        written.append(dst)
    return written


if __name__ == '__main__':
    out = HERE / 'out_dds'
    files = write_all(out)
    print(f'Wrote {len(files)} Solorius Starlight POT DDS textures to {out}')
