"""Pure-Python DDS/PNG icon and particle texture codec & tinter for Aion 4.8."""
from __future__ import annotations

import io
import struct
import zlib
from pathlib import Path

try:
    from PIL import Image  # type: ignore
except ImportError:
    Image = None  # Pure-Python PNG/DDS path works with zero third-party deps

try:
    import numpy as np  # type: ignore
except ImportError:
    np = None


def _paeth(a: int, b: int, c: int) -> int:
    p = a + b - c
    pa = abs(p - a)
    pb = abs(p - b)
    pc = abs(p - c)
    if pa <= pb and pa <= pc:
        return a
    return b if pb <= pc else c


def decode_png_rgba(raw: bytes) -> tuple[int, int, bytearray]:
    """Decode an 8-bit (or <8-bit non-interlaced) PNG into (width, height, rgba_bytes)."""
    if Image is not None:
        im = Image.open(io.BytesIO(raw)).convert("RGBA")
        return im.width, im.height, bytearray(im.tobytes())

    if raw[:8] != b"\x89PNG\r\n\x1a\n":
        raise ValueError("Not a PNG file")
    pos = 8
    width = height = bit_depth = color_type = interlace = 0
    idat = bytearray()
    palette: list[tuple[int, int, int, int]] = []
    trns = b""

    while pos + 8 <= len(raw):
        length = struct.unpack_from(">I", raw, pos)[0]
        ctype = raw[pos + 4 : pos + 8]
        data = raw[pos + 8 : pos + 8 + length]
        pos += 12 + length
        if ctype == b"IHDR":
            width, height, bit_depth, color_type, comp, flt, interlace = struct.unpack(">IIBBBBB", data)
            if comp != 0 or flt != 0 or interlace != 0:
                raise ValueError("Unsupported PNG compression/filter/interlace without Pillow")
            if bit_depth != 8:
                raise ValueError(f"Unsupported PNG bit depth {bit_depth} without Pillow (expected 8-bit)")
        elif ctype == b"PLTE":
            palette = [(data[i], data[i + 1], data[i + 2], 255) for i in range(0, len(data), 3)]
        elif ctype == b"tRNS":
            trns = data
        elif ctype == b"IDAT":
            idat.extend(data)
        elif ctype == b"IEND":
            break

    if color_type == 3 and trns:
        for i, a in enumerate(trns):
            if i < len(palette):
                r, g, b, _ = palette[i]
                palette[i] = (r, g, b, a)

    channels = {0: 1, 2: 3, 3: 1, 4: 2, 6: 4}.get(color_type)
    if channels is None:
        raise ValueError(f"Unsupported PNG color type {color_type}")

    decompressed = zlib.decompress(bytes(idat))
    stride = width * channels
    prev = bytearray(stride)
    out = bytearray(width * height * 4)
    idx = 0
    for y in range(height):
        flt = decompressed[idx]
        idx += 1
        row = bytearray(decompressed[idx : idx + stride])
        idx += stride
        if flt == 1:
            for i in range(channels, stride):
                row[i] = (row[i] + row[i - channels]) & 0xFF
        elif flt == 2:
            for i in range(stride):
                row[i] = (row[i] + prev[i]) & 0xFF
        elif flt == 3:
            for i in range(stride):
                left = row[i - channels] if i >= channels else 0
                row[i] = (row[i] + ((left + prev[i]) >> 1)) & 0xFF
        elif flt == 4:
            for i in range(stride):
                left = row[i - channels] if i >= channels else 0
                up = prev[i]
                upleft = prev[i - channels] if i >= channels else 0
                row[i] = (row[i] + _paeth(left, up, upleft)) & 0xFF
        elif flt != 0:
            raise ValueError(f"Unknown PNG scanline filter {flt}")

        out_base = y * width * 4
        if color_type == 6:
            out[out_base : out_base + width * 4] = row
        elif color_type == 2:
            for x in range(width):
                s = x * 3
                d = out_base + x * 4
                out[d : d + 4] = bytes((row[s], row[s + 1], row[s + 2], 255))
        elif color_type == 0:
            for x in range(width):
                v = row[x]
                d = out_base + x * 4
                out[d : d + 4] = bytes((v, v, v, 255))
        elif color_type == 4:
            for x in range(width):
                v, a = row[x * 2], row[x * 2 + 1]
                d = out_base + x * 4
                out[d : d + 4] = bytes((v, v, v, a))
        elif color_type == 3:
            for x in range(width):
                r, g, b, a = palette[row[x]]
                d = out_base + x * 4
                out[d : d + 4] = bytes((r, g, b, a))
        prev = row

    return width, height, out


def _rgb565(c: int) -> tuple[int, int, int]:
    r = ((c >> 11) & 31) * 255 // 31
    g = ((c >> 5) & 63) * 255 // 63
    b = (c & 31) * 255 // 31
    return r, g, b


def _decode_dxt_color_block(c0: int, c1: int, bits: int, four_color: bool) -> list[tuple[int, int, int]]:
    r0, g0, b0 = _rgb565(c0)
    r1, g1, b1 = _rgb565(c1)
    if four_color or c0 > c1:
        pal = [
            (r0, g0, b0),
            (r1, g1, b1),
            ((2 * r0 + r1) // 3, (2 * g0 + g1) // 3, (2 * b0 + b1) // 3),
            ((r0 + 2 * r1) // 3, (g0 + 2 * g1) // 3, (b0 + 2 * b1) // 3),
        ]
    else:
        pal = [
            (r0, g0, b0),
            (r1, g1, b1),
            ((r0 + r1) // 2, (g0 + g1) // 2, (b0 + b1) // 2),
            (0, 0, 0),
        ]
    out = []
    for i in range(16):
        out.append(pal[(bits >> (2 * i)) & 3])
    return out


def decode_dds_rgba(raw: bytes) -> tuple[int, int, bytearray]:
    """Decode uncompressed (A8R8G8B8 / R8G8B8 / X8R8G8B8) or DXT1/3/5 DDS into (w, h, rgba)."""
    if raw[:4] != b"DDS ":
        raise ValueError("Not a DDS file")
    if Image is not None:
        try:
            im = Image.open(io.BytesIO(raw)).convert("RGBA")
            return im.width, im.height, bytearray(im.tobytes())
        except Exception:
            pass
    height, width = struct.unpack_from("<II", raw, 12)
    pf_flags, fourcc, rgb_bits, rmask, gmask, bmask, amask = struct.unpack_from("<7I", raw, 80)
    data = raw[128:]
    out = bytearray(width * height * 4)

    if fourcc == 0:
        bpp = rgb_bits // 8
        if bpp not in (3, 4):
            raise ValueError(f"Unsupported uncompressed DDS bpp={rgb_bits}")
        has_alpha = (pf_flags & 0x1) != 0 and amask != 0
        for i in range(width * height):
            s = i * bpp
            b0, g0, r0 = data[s], data[s + 1], data[s + 2]
            a0 = data[s + 3] if (bpp == 4 and has_alpha) else 255
            if rmask == 0xFF and bmask == 0xFF0000:
                r0, b0 = b0, r0
            d = i * 4
            out[d : d + 4] = bytes((r0, g0, b0, a0))
        return width, height, out

    bw = max(1, (width + 3) // 4)
    bh = max(1, (height + 3) // 4)
    if fourcc == 0x31545844:  # DXT1
        off = 0
        for by in range(bh):
            for bx in range(bw):
                c0, c1, bits = struct.unpack_from("<HHI", data, off)
                off += 8
                cols = _decode_dxt_color_block(c0, c1, bits, four_color=False)
                for py in range(4):
                    y = by * 4 + py
                    if y >= height:
                        continue
                    for px in range(4):
                        x = bx * 4 + px
                        if x >= width:
                            continue
                        idx = py * 4 + px
                        r, g, b = cols[idx]
                        a = 0 if (c0 <= c1 and ((bits >> (2 * idx)) & 3) == 3) else 255
                        d = (y * width + x) * 4
                        out[d : d + 4] = bytes((r, g, b, a))
        return width, height, out

    if fourcc == 0x33545844:  # DXT3
        off = 0
        for by in range(bh):
            for bx in range(bw):
                arow = struct.unpack_from("<Q", data, off)[0]
                c0, c1, bits = struct.unpack_from("<HHI", data, off + 8)
                off += 16
                cols = _decode_dxt_color_block(c0, c1, bits, four_color=True)
                for py in range(4):
                    y = by * 4 + py
                    if y >= height:
                        continue
                    for px in range(4):
                        x = bx * 4 + px
                        if x >= width:
                            continue
                        idx = py * 4 + px
                        r, g, b = cols[idx]
                        a = ((arow >> (4 * idx)) & 0xF) * 17
                        d = (y * width + x) * 4
                        out[d : d + 4] = bytes((r, g, b, a))
        return width, height, out

    if fourcc == 0x35545844:  # DXT5
        off = 0
        for by in range(bh):
            for bx in range(bw):
                a0, a1 = data[off], data[off + 1]
                abits = int.from_bytes(data[off + 2 : off + 8], "little")
                c0, c1, bits = struct.unpack_from("<HHI", data, off + 8)
                off += 16
                if a0 > a1:
                    apal = [a0, a1] + [((6 - k) * a0 + (k + 1) * a1) // 7 for k in range(6)]
                else:
                    apal = [a0, a1] + [((4 - k) * a0 + (k + 1) * a1) // 5 for k in range(4)] + [0, 255]
                cols = _decode_dxt_color_block(c0, c1, bits, four_color=True)
                for py in range(4):
                    y = by * 4 + py
                    if y >= height:
                        continue
                    for px in range(4):
                        x = bx * 4 + px
                        if x >= width:
                            continue
                        idx = py * 4 + px
                        r, g, b = cols[idx]
                        a = apal[(abits >> (3 * idx)) & 7]
                        d = (y * width + x) * 4
                        out[d : d + 4] = bytes((r, g, b, a))
        return width, height, out

    raise ValueError(f"Unsupported DDS FourCC 0x{fourcc:08x}")


def encode_rgba_to_dds(width: int, height: int, rgba: bytes | bytearray) -> bytes:
    """Encode RGBA pixel buffer into Aion-compatible 32-bit uncompressed A8R8G8B8 DDS."""
    if len(rgba) != width * height * 4:
        raise ValueError(f"Expected {width * height * 4} bytes, got {len(rgba)}")
    pitch = width * 4
    # DDS_HEADER (124 bytes) + magic (4 bytes) = 128 bytes
    header = bytearray(128)
    header[0:4] = b"DDS "
    struct.pack_into("<7I", header, 4, 124, 0x1007, height, width, pitch, 0, 0)
    struct.pack_into("<8I", header, 76, 32, 0x41, 0, 32, 0x00FF0000, 0x0000FF00, 0x000000FF, 0xFF000000)
    struct.pack_into("<I", header, 108, 0x1000)

    # Convert RGBA -> BGRA
    bgra = bytearray(len(rgba))
    bgra[0::4] = rgba[2::4]
    bgra[1::4] = rgba[1::4]
    bgra[2::4] = rgba[0::4]
    bgra[3::4] = rgba[3::4]
    return bytes(header) + bytes(bgra)


def _resize_rgba(w: int, h: int, rgba: bytearray, target_w: int, target_h: int) -> bytearray:
    if w == target_w and h == target_h:
        return rgba
    if Image is not None:
        im = Image.frombytes("RGBA", (w, h), bytes(rgba)).resize((target_w, target_h), Image.Resampling.LANCZOS)
        return bytearray(im.tobytes())
    # Pure-Python bilinear fallback
    out = bytearray(target_w * target_h * 4)
    for dy in range(target_h):
        sy = (dy + 0.5) * h / target_h - 0.5
        y0 = max(0, min(h - 1, int(sy)))
        y1 = min(h - 1, y0 + 1)
        wy = max(0.0, sy - y0)
        for dx in range(target_w):
            sx = (dx + 0.5) * w / target_w - 0.5
            x0 = max(0, min(w - 1, int(sx)))
            x1 = min(w - 1, x0 + 1)
            wx = max(0.0, sx - x0)
            i00 = (y0 * w + x0) * 4
            i10 = (y0 * w + x1) * 4
            i01 = (y1 * w + x0) * 4
            i11 = (y1 * w + x1) * 4
            d = (dy * target_w + dx) * 4
            for c in range(4):
                v = (
                    rgba[i00 + c] * (1 - wx) * (1 - wy)
                    + rgba[i10 + c] * wx * (1 - wy)
                    + rgba[i01 + c] * (1 - wx) * wy
                    + rgba[i11 + c] * wx * wy
                )
                out[d + c] = max(0, min(255, int(round(v))))
    return out


def load_image_rgba(path: Path) -> tuple[int, int, bytearray]:
    """Load a PNG or DDS file into (width, height, rgba_bytes)."""
    raw = path.read_bytes()
    if raw[:4] == b"DDS ":
        return decode_dds_rgba(raw)
    if raw[:8] == b"\x89PNG\r\n\x1a\n":
        return decode_png_rgba(raw)
    if Image is not None:
        im = Image.open(io.BytesIO(raw)).convert("RGBA")
        return im.width, im.height, bytearray(im.tobytes())
    raise ValueError(f"Unsupported image format (use PNG or DDS): {path}")


def _decode_icon_source(source: Path | bytes) -> tuple[int, int, bytearray]:
    """Decode PNG/DDS/other Pillow-supported image bytes or Path into (w, h, rgba)."""
    raw = source.read_bytes() if isinstance(source, Path) else source
    if raw[:4] == b"DDS ":
        return decode_dds_rgba(raw)
    if raw[:8] == b"\x89PNG\r\n\x1a\n":
        return decode_png_rgba(raw)
    if Image is not None:
        im = Image.open(io.BytesIO(raw)).convert("RGBA")
        return im.width, im.height, bytearray(im.tobytes())
    raise ValueError("Unsupported icon image format without Pillow (expected PNG or DDS)")


def _pack_aion_40x40_in_64x64(w: int, h: int, rgba: bytearray) -> bytearray:
    """Pack an icon into Aion's native 40x40 top-left UV slot inside a 64x64 RGBA buffer."""
    if w == 64 and h == 64:
        outer_transparent = all(
            rgba[(y * 64 + x) * 4 + 3] == 0
            for y in range(64)
            for x in range(64)
            if x >= 40 or y >= 40
        )
        if outer_transparent:
            return bytearray(rgba)

    icon40 = _resize_rgba(w, h, rgba, 40, 40)
    out = bytearray(64 * 64 * 4)
    for y in range(40):
        src_off = y * 40 * 4
        dst_off = y * 64 * 4
        out[dst_off : dst_off + 40 * 4] = icon40[src_off : src_off + 40 * 4]
        # Clamp right-edge RGB into col x=40 with alpha=0 to avoid dark bilinear fringes.
        edge_r, edge_g, edge_b = icon40[src_off + 39 * 4 : src_off + 39 * 4 + 3]
        clamp_off = (y * 64 + 40) * 4
        out[clamp_off : clamp_off + 4] = bytes((edge_r, edge_g, edge_b, 0))

    # Clamp bottom-edge RGB into row y=40 (x=0..40) with alpha=0.
    for x in range(40):
        src_off = (39 * 40 + x) * 4
        dst_off = (40 * 64 + x) * 4
        out[dst_off : dst_off + 4] = bytes((icon40[src_off], icon40[src_off + 1], icon40[src_off + 2], 0))
    c_off = (39 * 40 + 39) * 4
    out[(40 * 64 + 40) * 4 : (40 * 64 + 40) * 4 + 4] = bytes((icon40[c_off], icon40[c_off + 1], icon40[c_off + 2], 0))

    for cx, cy in ((0, 0), (39, 0), (0, 39), (39, 39)):
        out[(cy * 64 + cx) * 4 + 3] = 0
    return out


def make_skill_icon_dds_pair(source: Path | bytes) -> tuple[bytes, bytes]:
    """Convert an icon PNG or DDS into (64x64_normal_dds, 64x64_gray_dds) packed in Aion's 40x40 UV slot."""
    w, h, rgba = _decode_icon_source(source)
    rgba64 = _pack_aion_40x40_in_64x64(w, h, rgba)
    if Image is not None:
        im64 = Image.frombytes("RGBA", (64, 64), bytes(rgba64))
        lum = im64.convert("L")
        alpha = im64.getchannel("A")
        gray_im = Image.merge("RGBA", (lum, lum, lum, alpha))
        return encode_rgba_to_dds(64, 64, rgba64), encode_rgba_to_dds(64, 64, gray_im.tobytes())
    gray = bytearray(len(rgba64))
    for i in range(0, len(rgba64), 4):
        lum = min(255, int(round(0.299 * rgba64[i] + 0.587 * rgba64[i + 1] + 0.114 * rgba64[i + 2])))
        gray[i] = lum
        gray[i + 1] = lum
        gray[i + 2] = lum
        gray[i + 3] = rgba64[i + 3]
    return encode_rgba_to_dds(64, 64, rgba64), encode_rgba_to_dds(64, 64, gray)


def make_item_icon_dds_pair(source: Path | bytes) -> tuple[bytes, bytes]:
    """Convert an item icon into (64x64_with_40x40_uv, 64x64_full_dds) for Items.pak."""
    w, h, rgba = _decode_icon_source(source)
    packed40 = _pack_aion_40x40_in_64x64(w, h, rgba)
    full64 = _resize_rgba(w, h, rgba, 64, 64)
    return encode_rgba_to_dds(64, 64, packed40), encode_rgba_to_dds(64, 64, full64)


def tint_particle_dds(
    raw: bytes,
    rgba_mul: tuple[float, float, float, float] = (1.0, 1.0, 1.0, 1.0),
    colorize_rgb: tuple[int, int, int] | None = None,
) -> bytes:
    """Recolor/tint a DDS or PNG particle texture while preserving peak brightness and hot white cores."""
    if raw[:4] == b"DDS ":
        w, h, rgba = decode_dds_rgba(raw)
    else:
        w, h, rgba = decode_png_rgba(raw)
    rm, gm, bm, am = rgba_mul
    if colorize_rgb is not None:
        peak = max(float(colorize_rgb[0]), float(colorize_rgb[1]), float(colorize_rgb[2]), 1.0)
        nr = float(colorize_rgb[0]) * 255.0 / peak
        ng = float(colorize_rgb[1]) * 255.0 / peak
        nb = float(colorize_rgb[2]) * 255.0 / peak
    else:
        nr = ng = nb = 255.0

    if np is not None:
        arr = np.frombuffer(rgba, dtype=np.uint8).reshape(-1, 4).astype(np.float32)
        if colorize_rgb is not None:
            rgb = arr[:, :3]
            mx = rgb.max(axis=1)
            mn = rgb.min(axis=1)
            nz = mx > 0.0
            v = mx / 255.0
            ratio = np.zeros_like(mx)
            ratio[nz] = mn[nz] / mx[nz]
            white_w = (ratio * ratio) * 0.45
            tr = (nr * (1.0 - white_w) + 255.0 * white_w) * v
            tg = (ng * (1.0 - white_w) + 255.0 * white_w) * v
            tb = (nb * (1.0 - white_w) + 255.0 * white_w) * v
            arr[:, 0] = np.clip(np.rint(tr * rm), 0, 255)
            arr[:, 1] = np.clip(np.rint(tg * gm), 0, 255)
            arr[:, 2] = np.clip(np.rint(tb * bm), 0, 255)
        else:
            arr[:, 0] = np.clip(np.rint(arr[:, 0] * rm), 0, 255)
            arr[:, 1] = np.clip(np.rint(arr[:, 1] * gm), 0, 255)
            arr[:, 2] = np.clip(np.rint(arr[:, 2] * bm), 0, 255)
        arr[:, 3] = np.clip(np.rint(arr[:, 3] * am), 0, 255)
        return encode_rgba_to_dds(w, h, arr.astype(np.uint8).tobytes())

    out = bytearray(len(rgba))
    for i in range(0, len(rgba), 4):
        r, g, b, a = rgba[i], rgba[i + 1], rgba[i + 2], rgba[i + 3]
        if colorize_rgb is not None:
            mx = max(r, g, b)
            if mx > 0:
                mn = min(r, g, b)
                v = mx / 255.0
                # Preserve bright white/hot centers while shifting outer glow to the normalized target hue
                white_w = ((mn / mx) ** 2) * 0.45
                tr = (nr * (1.0 - white_w) + 255.0 * white_w) * v
                tg = (ng * (1.0 - white_w) + 255.0 * white_w) * v
                tb = (nb * (1.0 - white_w) + 255.0 * white_w) * v
            else:
                tr = tg = tb = 0.0
        else:
            tr, tg, tb = float(r), float(g), float(b)
        out[i] = max(0, min(255, int(round(tr * rm))))
        out[i + 1] = max(0, min(255, int(round(tg * gm))))
        out[i + 2] = max(0, min(255, int(round(tb * bm))))
        out[i + 3] = max(0, min(255, int(round(a * am))))
    return encode_rgba_to_dds(w, h, out)
