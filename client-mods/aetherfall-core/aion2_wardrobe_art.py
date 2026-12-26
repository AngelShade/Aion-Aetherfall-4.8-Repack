"""Generate Aion 2 obsidian-slate and champagne-gold DDS surfaces for native Wardrobe."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import struct

import numpy as np
from PIL import Image


_DEV_ROOT = os.environ.get('AION_DEV_ROOT')
DEFAULT_DONOR = (
    Path(_DEV_ROOT) / 'staging/aion2-full-interface-20261111/sprites/Resource/Sprite/FWindow_Skin'
    if _DEV_ROOT else None
)
DEFAULT_OUTPUT = Path(__file__).resolve().parent / 'assets/aion2/wardrobe'
PREFIX = 'Textures/UI/AetherfallAion2/wardrobe'

DONORS = {
    'frame': 'UT_FWindow_Skin_Bg_Frame_Sprite.png',
    'set_bg': 'UT_FWindow_Skin_Bg_Frame_Set_Sprite.png',
    'rays': 'UT_FWindow_Skin_Bg_Frame_Bottom_Sprite.png',
    'halo': 'UT_FWindow_Skin_SkinCombine_SlotBG_Sprite.png',
    'gold_btn': 'UT_FWindow_Skin_Bg_Btn_Sprite.png',
    'slot_select': 'UT_FWindow_Skin_ShopSlot_Select_Sprite.png',
}

SURFACES = {
    'window': ('#12141a', '#0d0f14', '#2c3240', 128, 128),
    'panel': ('#1a1d26', '#14171f', '#485266', 256, 128),
    'preview': ('#12151e', '#0b0d13', '#4a556a', 256, 512),
    'field': ('#0e1118', '#0e1118', '#4b566c', 256, 40),
    'card': ('#1d212c', '#171a23', '#3b4354', 256, 80),
    'card_over': ('#283244', '#202838', '#8da9cc', 256, 80),
    'card_selected': ('#2d3d56', '#222e42', '#b8d4f4', 256, 80),
    'button': ('#242936', '#1c202b', '#4d586e', 192, 40),
    'button_over': ('#303a4d', '#262f40', '#8ca4c4', 192, 40),
    'button_down': ('#171b24', '#1d2330', '#6e85a6', 192, 40),
    'button_selected': ('#2f405a', '#233147', '#a8c7ec', 192, 40),
    'button_disabled': ('#181b22', '#14171d', '#2c323e', 192, 40),
    'primary': ('#5f5133', '#4a3e26', '#c4ab74', 192, 40),
    'primary_over': ('#72613d', '#5b4d2f', '#e5ce96', 192, 40),
    'primary_down': ('#463b24', '#56492d', '#a8905c', 192, 40),
}


def sha(data):
    return hashlib.sha256(data).hexdigest()


def rgb(value):
    return np.array(tuple(bytes.fromhex(value.removeprefix('#'))), dtype=np.float32)


def luminance(color):
    channels = []
    for c in color:
        v = float(c) / 255.0
        channels.append(v / 12.92 if v <= 0.04045 else ((v + 0.055) / 1.055) ** 2.4)
    return 0.2126 * channels[0] + 0.7152 * channels[1] + 0.0722 * channels[2]


def contrast(a, b):
    light, dark = sorted((luminance(a), luminance(b)), reverse=True)
    return (light + 0.05) / (dark + 0.05)


def pack_dds(rgba):
    height, width, channels = rgba.shape
    assert channels == 4
    bgra = np.ascontiguousarray(rgba[:, :, [2, 1, 0, 3]], dtype=np.uint8)
    header = [124, 0x100F, height, width, width * 4, 0, 0] + [0] * 11
    header += [32, 0x41, 0, 32, 0xFF0000, 0xFF00, 0xFF, 0xFF000000, 0x1000, 0, 0, 0, 0]
    return b'DDS ' + struct.pack('<31I', *header) + bgra.tobytes()


def gradient_canvas(width, height, top, bottom):
    t = np.linspace(0.0, 1.0, height, dtype=np.float32)[:, None, None]
    fill = rgb(top)[None, None, :] * (1.0 - t) + rgb(bottom)[None, None, :] * t
    out = np.empty((height, width, 4), dtype=np.float32)
    out[:, :, :3] = np.broadcast_to(fill, (height, width, 3))
    out[:, :, 3] = 255.0
    return out


def donor_modulation(path, width, height, strength=0.14):
    sprite = Image.open(path).convert('RGBA').resize((width, height), Image.Resampling.BICUBIC)
    arr = np.asarray(sprite, dtype=np.float32)
    luma = (0.299 * arr[:, :, 0] + 0.587 * arr[:, :, 1] + 0.114 * arr[:, :, 2]) / 255.0
    alpha = arr[:, :, 3] / 255.0
    if np.any(alpha > 0.1):
        mean = float(np.mean(luma[alpha > 0.1]))
    else:
        mean = float(np.mean(luma))
    return 1.0 + (luma - mean) * alpha * strength


def apply_border(img, border_hex, thickness=1, inner_top_hex=None):
    h, w, _ = img.shape
    edge = rgb(border_hex)
    for k in range(thickness):
        img[k, :, :3] = edge
        img[h - 1 - k, :, :3] = edge
        img[:, k, :3] = edge
        img[:, w - 1 - k, :3] = edge
    if inner_top_hex and h > thickness + 2 and w > thickness * 2 + 2:
        img[thickness, thickness + 1:w - thickness - 1, :3] = (
            img[thickness, thickness + 1:w - thickness - 1, :3] * 0.55 + rgb(inner_top_hex) * 0.45
        )


def make_window(donor_dir):
    top, bottom, border, w, h = SURFACES['window']
    img = gradient_canvas(w, h, top, bottom)
    img[0, :, :3] = rgb(border)
    img[-1, :, :3] = rgb('#1b202b')
    img[:, 0, :3] = rgb('#1d222e')
    img[:, -1, :3] = rgb('#1d222e')
    return pack_dds(np.clip(np.rint(img), 0, 255).astype(np.uint8))


def make_panel(donor_dir):
    top, bottom, border, w, h = SURFACES['panel']
    img = gradient_canvas(w, h, top, bottom)
    mod = donor_modulation(donor_dir / DONORS['frame'], w, h, strength=0.08)
    img[:, :, :3] *= mod[:, :, None]
    apply_border(img, border, thickness=1, inner_top_hex='#262c3a')
    return pack_dds(np.clip(np.rint(img), 0, 255).astype(np.uint8))


def make_preview(donor_dir):
    top, bottom, border, w, h = SURFACES['preview']
    img = gradient_canvas(w, h, top, bottom)

    # Mirror the Aion 2 sunburst rays symmetrically around the centerline (x = w // 2).
    half_rays = Image.open(donor_dir / DONORS['rays']).convert('RGBA')
    left_rays = half_rays.resize((w // 2, h), Image.Resampling.BICUBIC)
    right_rays = left_rays.transpose(Image.Transpose.FLIP_LEFT_RIGHT)
    rays = Image.new('RGBA', (w, h))
    rays.paste(left_rays, (0, 0))
    rays.paste(right_rays, (w // 2, 0))
    r_arr = np.asarray(rays, dtype=np.float32)
    r_alpha = (r_arr[:, :, 3:4] / 255.0) * 0.42
    img[:, :, :3] = img[:, :, :3] * (1.0 - r_alpha) + r_arr[:, :, :3] * r_alpha

    # Soften upper area and add the subtle astral pedestal halo behind the character.
    halo_size = min(w - 24, 212)
    halo = Image.open(donor_dir / DONORS['halo']).convert('RGBA').resize((halo_size, halo_size), Image.Resampling.BICUBIC)
    h_arr = np.asarray(halo, dtype=np.float32)
    # Suppress the dark center disc so only the metallic filigree ring reads softly behind the avatar.
    yy, xx = np.mgrid[0:halo_size, 0:halo_size]
    dist = np.hypot(xx - (halo_size - 1) / 2.0, yy - (halo_size - 1) / 2.0) / (halo_size / 2.0)
    ring_mask = np.clip((dist - 0.56) / 0.14, 0.12, 1.0)[:, :, None]
    h_alpha = (h_arr[:, :, 3:4] / 255.0) * ring_mask * 0.28
    hx, hy = (w - halo_size) // 2, int(h * 0.54)
    region = img[hy:hy + halo_size, hx:hx + halo_size, :3]
    img[hy:hy + halo_size, hx:hx + halo_size, :3] = region * (1.0 - h_alpha) + h_arr[:, :, :3] * h_alpha

    apply_border(img, border, thickness=1, inner_top_hex='#272f40')
    # Delicate gold corner ticks on the dressing chamber frame.
    gold = rgb('#c4ab74')
    for corner_y, corner_x, dy, dx in ((0, 0, 1, 1), (0, w - 1, 1, -1), (h - 1, 0, -1, 1), (h - 1, w - 1, -1, -1)):
        for step in range(8):
            img[corner_y, corner_x + dx * step, :3] = gold
            img[corner_y + dy * step, corner_x, :3] = gold
    return pack_dds(np.clip(np.rint(img), 0, 255).astype(np.uint8))


def make_field(donor_dir):
    top, bottom, border, w, h = SURFACES['field']
    img = gradient_canvas(w, h, top, bottom)
    apply_border(img, border, thickness=1, inner_top_hex='#1c2330')
    return pack_dds(np.clip(np.rint(img), 0, 255).astype(np.uint8))


def make_card(name, donor_dir):
    top, bottom, border, w, h = SURFACES[name]
    img = gradient_canvas(w, h, top, bottom)
    mod = donor_modulation(donor_dir / DONORS['set_bg'], w, h, strength=0.14)
    img[:, :, :3] *= mod[:, :, None]
    apply_border(img, border, thickness=1, inner_top_hex='#34425a' if name != 'card' else '#29303f')
    if name == 'card':
        img[1:h - 1, 1:3, :3] = rgb('#4e5970')
    elif name == 'card_over':
        img[1:h - 1, 1:3, :3] = rgb('#7fa6d6')
    elif name == 'card_selected':
        img[1:h - 1, 1:4, :3] = rgb('#9ed6ff')
    return pack_dds(np.clip(np.rint(img), 0, 255).astype(np.uint8))


def make_button(name, donor_dir):
    top, bottom, border, w, h = SURFACES[name]
    img = gradient_canvas(w, h, top, bottom)
    if name.startswith('primary'):
        mod = donor_modulation(donor_dir / DONORS['gold_btn'], w, h, strength=0.16)
        img[:, :, :3] *= mod[:, :, None]
    apply_border(img, border, thickness=1, inner_top_hex='#364158' if not name.startswith('primary') else '#8d794c')
    if name == 'button_selected':
        img[h - 3:h - 1, 2:w - 2, :3] = rgb('#9cc8f5')
    return pack_dds(np.clip(np.rint(img), 0, 255).astype(np.uint8))


def make_selection(donor_dir):
    size = 64
    sprite = Image.open(donor_dir / DONORS['slot_select']).convert('RGBA').resize((size, size), Image.Resampling.BICUBIC)
    arr = np.asarray(sprite, dtype=np.float32)
    yy, xx = np.mgrid[0:size, 0:size]
    edge = np.minimum(np.minimum(xx, size - 1 - xx), np.minimum(yy, size - 1 - yy))
    out = np.zeros((size, size, 4), dtype=np.uint8)
    border_mask = edge < 2
    ice_cyan = np.array([152, 224, 255], dtype=np.float32)
    sampled = np.clip(arr[:, :, :3] * 0.45 + ice_cyan * 0.55, 0, 255).astype(np.uint8)
    out[border_mask, :3] = sampled[border_mask]
    out[border_mask, 3] = 255
    return pack_dds(out)


def verify_surfaces(built):
    text_colors = {
        'button_over': (255, 245, 219),
        'primary_over': (255, 245, 219),
        'card_over': (255, 245, 219),
        'button_selected': (237, 212, 165),
        'card_selected': (237, 212, 165),
    }
    default_text = (230, 235, 245)
    muted_text = (171, 184, 204)
    for name, (top, bottom, _, _, _) in SURFACES.items():
        if name == 'button_disabled':
            continue
        fg = text_colors.get(name, default_text)
        ratio = min(contrast(fg, tuple(int(c) for c in rgb(top))), contrast(fg, tuple(int(c) for c in rgb(bottom))))
        assert ratio >= 4.5, f'{name} text contrast {ratio:.2f} < 4.5'
    for name in ('window', 'panel', 'preview', 'field', 'card'):
        top, bottom, _, _, _ = SURFACES[name]
        ratio = min(contrast(muted_text, tuple(int(c) for c in rgb(top))), contrast(muted_text, tuple(int(c) for c in rgb(bottom))))
        assert ratio >= 4.5, f'{name} muted text contrast {ratio:.2f} < 4.5'
    for filename, data in built.items():
        assert data[:4] == b'DDS ' and struct.unpack_from('<I', data, 4)[0] == 124
        h, w = struct.unpack_from('<II', data, 12)
        assert len(data) == 128 + w * h * 4
        alpha = set(data[131::4])
        if filename == 'selection.dds':
            assert alpha == {0, 255}, 'selection.dds must keep interior transparent'
        else:
            assert alpha == {255}, f'{filename} must be opaque'


def generate(donor_dir=DEFAULT_DONOR, output_dir=DEFAULT_OUTPUT):
    if donor_dir is None:
        raise ValueError('Pass --donor or set AION_DEV_ROOT to locate the Aion 2 donor sprites.')
    donor_dir = Path(donor_dir)
    output_dir = Path(output_dir)
    for key, rel in DONORS.items():
        if not (donor_dir / rel).is_file():
            raise FileNotFoundError(f'Missing Aion 2 donor sprite ({key}): {donor_dir / rel}')

    built = {
        'window.dds': make_window(donor_dir),
        'panel.dds': make_panel(donor_dir),
        'preview.dds': make_preview(donor_dir),
        'field.dds': make_field(donor_dir),
        'selection.dds': make_selection(donor_dir),
    }
    for name in ('card', 'card_over', 'card_selected'):
        built[f'{name}.dds'] = make_card(name, donor_dir)
    for name in ('button', 'button_over', 'button_down', 'button_selected', 'button_disabled',
                 'primary', 'primary_over', 'primary_down'):
        built[f'{name}.dds'] = make_button(name, donor_dir)

    verify_surfaces(built)
    output_dir.mkdir(parents=True, exist_ok=True)
    for filename, payload in built.items():
        (output_dir / filename).write_bytes(payload)

    provenance = {
        'prefix': PREFIX,
        'donors': {
            key: {'file': rel, 'sha256': sha((donor_dir / rel).read_bytes())}
            for key, rel in DONORS.items()
        },
        'outputs': {
            filename: {'bytes': len(payload), 'sha256': sha(payload)}
            for filename, payload in sorted(built.items())
        },
    }
    (output_dir / 'provenance.json').write_text(json.dumps(provenance, indent=2), encoding='utf-8')
    return built, provenance


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--donor', type=Path, default=DEFAULT_DONOR, required=DEFAULT_DONOR is None)
    parser.add_argument('--output', type=Path, default=DEFAULT_OUTPUT)
    args = parser.parse_args()
    built, _ = generate(args.donor, args.output)
    total_kb = sum(len(v) for v in built.values()) / 1024.0
    print(f'Generated {len(built)} Aion 2 Wardrobe DDS surfaces ({total_kb:.1f} KB) in {args.output}')


if __name__ == '__main__':
    main()
