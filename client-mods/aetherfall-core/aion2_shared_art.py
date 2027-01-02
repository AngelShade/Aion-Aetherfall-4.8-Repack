"""Adapt donor textures to the exact UV rectangles in 4.8 shared skin atlases."""

import argparse
from collections import defaultdict
from io import BytesIO
import json
from pathlib import Path
import sys

import numpy as np
from PIL import Image, ImageChops, ImageEnhance, ImageOps
from aion2_atlas_catalog import ARCHIVE, Atlas, digest, native_header, read_source
from codec import binary_xml, read_pak
import aion2_desktop_art


COMMON = 'Resource/Sprite/Common/'
HUD = 'Resource/Sprite/HUD/'
SLOT = 'Resource/Sprite/Common_Slot/'
SPRITES = {
    'close': COMMON + 'UT_Common_Icon_Close_Popup_Sprite.png',
    'radio-on': COMMON + 'UT_Common_Btn_Radio_On_Sprite.png',
    'radio-off': COMMON + 'UT_Common_Btn_Radio_Off_Sprite.png',
    'map-side': COMMON + 'UT_Common_SideBG_Sprite.png',
    'xp': HUD + 'UT_HUD_Exp_FG_Sprite.png',
    'xp-bg': HUD + 'UT_HUD_Exp_BG_Sprite.png',
    'slot': SLOT + 'UT_Common_Slot_QuickSlotItem_Empty_Sprite.png',
    'page-right': COMMON + 'UT_Common_Icon_PageControl_Arrow_Right_Sprite.png',
    'plus': COMMON + 'UT_Common_Icon_Plus_Sprite.png',
    'minus': COMMON + 'UT_Common_Icon_Minus_Sprite.png',
    'mail': HUD + 'UT_HUD_Btn_Menu_Post_Sprite.png',
    'map-position': 'Resource/Sprite/FWindow_WorldMap/UT_FWindow_WorldMap_Btn_MyPos_Sprite.png',
    'lock': COMMON + 'UT_Common_Icon_Lock_White_Sprite.png',
    'settings': COMMON + 'UT_Common_Icon_Setting_Sprite.png',
    'map': 'Resource/Sprite/FWindow_WorldMap/UT_FWindow_WorldMap_Btn_Map_Sprite.png',
}
ROLE = {
    'v5_dialog': 'window', 'v5_dialog2': 'window', 'v5_msgbox': 'window',
    'v5_tabpage': 'panel', 'v5_tabpage2': 'panel', 'v5_tabpage3': 'panel',
    'v5_chat_tabpage': 'panel',
    'v5_tooltip': 'panel', 'v5_tooltip2': 'panel', 'v5_tooltip3': 'panel',
    'v5_static_bg': 'chat-input', 'v5_static_bg2': 'chat-input',
    'v5_static_bg3': 'panel', 'v5_static_bg4': 'panel', 'v5_container_bg2': 'panel',
    'v5_chat_write_frame': 'chat-input', 'v5_editbox_bg': 'input',
    'v5_button_up': 'button', 'v5_num_button_up': 'button',
    'v5_button_over': 'button-hover', 'v5_num_button_over': 'button-hover',
    'v5_button_down': 'button-pressed', 'v5_num_button_down': 'button-pressed',
    'v5_button_default_up': 'button-selected', 'v5_button_disabled': 'button-disabled',
    'v5_header_up': 'button', 'v5_header_over': 'button-hover',
    'v5_header_down': 'button-pressed', 'v5_header_disable': 'button-disabled',
    'v5_tabbutton2_up': 'tab-normal', 'v5_tabbutton_up': 'tab-normal',
    'v5_tabbutton_up2': 'tab-normal', 'v5_inv_tab_up2': 'tab-normal',
    'v5_chat_tab_up': 'tab-normal',
    'v5_tabbutton2_over': 'tab-hover', 'v5_tabbutton_over': 'tab-hover',
    'v5_tabbutton2_down': 'tab-selected', 'v5_tabbutton_down': 'tab-selected',
    'v5_chat_tab_down': 'tab-selected', 'v5_inv_tab_down': 'tab-selected',
    'v5_scroll_bg': 'slider-track', 'v5_scroll_slider_disable': 'slider-track',
    'v5_chat_scroll_slider_bg': 'slider-track',
    'v5_scroll_slider_up': 'slider-thumb', 'v5_scroll_slider_over': 'slider-thumb',
    'v5_scroll_slider_down': 'slider-thumb',
    'v5_slider_button_up': 'slider-thumb', 'v5_slider_button_over': 'slider-thumb-hover',
    'v5_slider_button_down': 'slider-thumb-pressed',
    'v5_slider2_button_up': 'slider-thumb', 'v5_slider2_button_over': 'slider-thumb-hover',
    'v5_slider2_button_down': 'slider-thumb-pressed',
    'v5_check_up': 'check-on', 'v5_check_disabled': 'check-on-disabled',
    'v5_radio_check': 'radio-on', 'v5_radio_uncheck': 'radio-off',
    'v5_close_up': 'close', 'v5_close_over': 'close-hover', 'v5_close_down': 'close-pressed',
    'v5_slot_bg': 'slot', 'v5_slot_filled_bg': 'slot',
    'v5_quickbar_slot_bg': 'slot',
    'v5_row_odd': 'panel', 'v5_row_even': 'row-even',
    'v5_item_mouseover': 'button-hover', 'v5_row_mouseover': 'button-hover',
    'v5_item_selected': 'button-selected', 'v5_row_selected': 'button-selected',
    'v5_row_multiselected': 'button-selected-hover',
    'v5_exp_bar': 'xp', 'v5_exp_bar_temp': 'xp-pending', 'v5_exp_bar_bg': 'xp-bg',
    'new_map_frame': 'map-frame', 'new_map_btn_bg': 'map-side',
}
ROLE.update(v5_uncheck_up='check-off', v5_slide_bg='slider-track', v5_close_x='close', v5_mailicon='mail')
for suffix, state in (('up',''), ('over','-hover'), ('down','-pressed')):
    for name, role in (
        ('v5_next_page','page-right'), ('v5_button_next_page','page-right'),
        ('v5_prev_page','page-left'), ('v5_button_prev_page','page-left'),
        ('v5_last_page','page-last'), ('v5_first_page','page-first'),
        ('v5_plus','plus'), ('v5_plus2','plus'), ('v5_scroll_plus','plus'),
        ('v5_minus','minus'), ('v5_minus2','minus'), ('v5_scroll_minus','minus'),
        ('new_map_btn_my_pos','map-position'), ('v5_map_zoom_in','plus'),
        ('v5_map_zoom_out','minus'), ('v5_map_btn','map'),
        ('v5_chat_menu','settings'), ('v5_shortcut_lock','lock'),
    ):
        ROLE[f'{name}_{suffix}'] = role+state
ROLE['v5_scroll_plus_disable']='plus-disabled'
ROLE['v5_scroll_minus_disable']='minus-disabled'
ROLE.update(aion2_desktop_art.ROLES)
# Restrict changes to the three exact grade glyphs on the locale sheet.
# The maintained palette still excludes this sheet.
INSTANCE_RANK_ATLAS = 'v5_l10n'
INSTANCE_RANK_ARCHIVE = 'L10N/enu/textures/textures.pak'
INSTANCE_RANK_MEMBER = 'ui/v5_l10n.dds'
INSTANCE_RANK_TEXTURES = {
    'instance-rank-' + grade.lower(): f'Texture/ETC/UT_DungeonClearRank_{grade}.png'
    for grade in ('S', 'A', 'B')
}
INSTANCE_RANK_ROLES = {
    'v5_indun_account_rank_' + grade: 'instance-rank-' + grade
    for grade in ('s', 'a', 'b')
}
ROLE.update(INSTANCE_RANK_ROLES)
GLYPHS = {'close', 'plus', 'minus', 'page-left', 'page-right', 'page-first', 'page-last',
          'mail', 'map-position', 'lock', 'settings', 'map'}
GLYPHS.update(aion2_desktop_art.SPRITES.keys() - aion2_desktop_art.BACKGROUND_SPRITES)
GLYPHS.update(INSTANCE_RANK_TEXTURES)
GLYPH_STATES = {'-hover':1.24, '-pressed':.73, '-disabled':.42}
PRESERVED_LOBBY_BUTTONS = frozenset({
    'v5_select_quit_button_up', 'v5_select_quit_button_over', 'v5_select_quit_button_down',
    'v5_select_option_button_up', 'v5_select_option_button_over',
    'v5_select_option_button_down', 'v5_select_option_button_disable',
    'v5_select_delete_button_up', 'v5_select_delete_button_over',
    'v5_select_delete_button_down', 'v5_select_delete_button_disable',
    'v5_select_restore_button_up', 'v5_select_restore_button_over',
    'v5_select_restore_button_down', 'v5_select_restore_button_disable',
    'v5_select_create_button_up', 'v5_select_create_button_over',
    'v5_select_create_button_down', 'v5_select_create_button_disable',
})


def preserve_stock_skins(grid, roles, skins, sheet):
    if grid is None or sheet != 'v5_loginstage':
        return
    keep = roles.index('keep')
    height, width = grid.shape
    for skin in skins:
        if skin['sheet'] != sheet or skin['name'] not in PRESERVED_LOBBY_BUTTONS:
            continue
        for x, y, w, h in skin['rects']:
            x2, y2 = min(x + w, width), min(y + h, height)
            if x < x2 and y < y2:
                grid[y:y2, x:x2] = keep

def bitmap(path):
    with Image.open(path) as image:
        return image.convert('RGBA')


def rectangle(node):
    value = node.get('src_image')
    if value is None:
        return None
    x, y, w, h = map(int, value.split(','))
    if w > 0 and h > 0:
        return x, y, x+w, y+h


def intersects(first, second):
    return first[0] < second[2] and second[0] < first[2] and first[1] < second[3] and second[1] < first[3]


def collect(base, locale, allowed):
    seen = defaultdict(lambda: defaultdict(set))
    for raw in (base, locale):
        for skin in binary_xml(raw).iter('Skin'):
            source = (skin.get('texture') or '').casefold()
            atlas = source.rsplit('/', 1)[-1]
            rect = rectangle(skin)
            if atlas in allowed and rect:
                seen[atlas][rect].add(skin.attrib['name'])
    mappings = {}
    skipped = []
    for atlas, definitions in seen.items():
        mappings[atlas] = {}
        for rect, names in definitions.items():
            roles = {ROLE[name] for name in names if name in ROLE}
            if not roles:
                continue
            if len(roles) != 1:
                raise ValueError(f'Conflicting visual roles at {atlas} {rect}: {sorted(roles)}')
            overlap = set().union(*(other_names for other, other_names in definitions.items()
                                   if other != rect and intersects(other, rect)))
            if overlap:
                skipped.append({'atlas': atlas, 'rect': list(rect),
                                'skins': sorted(names), 'partialOverlap': sorted(overlap)})
            else:
                mappings[atlas][rect] = (next(iter(roles)), sorted(names))
    return mappings, skipped


def glyph_role(role):
    for suffix in GLYPH_STATES:
        if role.endswith(suffix):
            return role[:-len(suffix)], GLYPH_STATES[suffix]
    return role, 1


def render_role(role, size, images):
    glyph, brightness = glyph_role(role)
    if glyph in GLYPHS:
        if glyph in ('page-first','page-last'):
            key = 'page-left' if glyph=='page-first' else 'page-right'
        else:
            key = glyph
        art = images[key]
        margin = 8 if glyph == 'close' else 4
        extent = (max(1, size[0] - margin), max(1, size[1] - margin))
        if glyph not in aion2_desktop_art.SPRITES:
            extent = (min(extent),) * 2
        fitted = ImageOps.contain(art, extent, Image.Resampling.LANCZOS)
        if brightness != 1:
            fitted = ImageEnhance.Brightness(fitted).enhance(brightness)
        canvas = Image.new('RGBA',size)
        center = (size[0]-fitted.width)//2
        if glyph=='page-first': center += 1
        elif glyph=='page-last': center -= 1
        top = (size[1]-fitted.height)//2
        canvas.alpha_composite(fitted,(center,top))
        if glyph in ('page-first','page-last'):
            colour = ImageEnhance.Brightness(images['tab-selected']).enhance(brightness)
            stroke = colour.crop((colour.width//2,colour.height-3,colour.width//2+1,colour.height-1))
            x = max(0,center-2) if glyph=='page-first' else min(size[0]-2,center+fitted.width)
            canvas.alpha_composite(stroke.resize((2,fitted.height),Image.Resampling.NEAREST),(x,top))
        return canvas
    return images[role].resize(size, Image.Resampling.LANCZOS)


def donor_ramp(images):
    """Derive a shared neutral ramp from the adapted donor control artwork."""
    stops = [(0.0, (0, 0, 0))]
    for level, name, quantile in (
        (0.14, 'window', .25), (0.32, 'panel', .75), (0.48, 'button', .75),
        (0.64, 'tab-selected', .90), (0.82, 'close', .55), (1.0, 'close', .95),
    ):
        pixels = np.asarray(images[name], dtype=np.float32).reshape(-1, 4)
        opaque = pixels[pixels[:, 3] > 180, :3]
        if not len(opaque):
            raise ValueError(f'No opaque pixels in donor art for {name}')
        ordered = opaque[np.argsort(opaque @ [0.299, 0.587, 0.114])]
        color = ordered[round((len(ordered)-1)*quantile)]
        # Maintain increasing brightness between adjacent sampled swatches.
        color = np.maximum(stops[-1][1], color)
        stops.append((level, color.tolist()))
    return np.stack([np.interp(np.linspace(0, 1, 256), [x for x, _ in stops],
                               [color[channel] for _, color in stops]) for channel in range(3)], axis=-1)


def apply_donor_palette(source, grid, roles, ramp):
    """Preserve alpha, luminance structure and saturated gameplay colors."""
    pixels = np.array(source)
    rgb = pixels[..., :3].astype(np.float32)
    value = rgb.max(-1)
    saturation = (value-rgb.min(-1))/np.maximum(value, 1)
    strength = np.clip((0.40-saturation)/.27, 0, 1)
    # AFUI's common glass is already blue. The established frame and control
    # regions can reuse the donor accent without changing colored indicators.
    cool = np.clip((rgb[..., 2]-rgb[..., 0]-8)/30, 0, 1)
    cool *= np.clip((120-value)/50, 0, 1)
    chrome = np.isin(grid, [roles.index(x) for x in ('window','frame','control','slot')])
    strength = np.maximum(strength, cool * chrome)
    mask = (grid >= 0) & (grid != roles.index('keep')) & (pixels[..., 3] > 0)
    weight = (strength[mask]*.86)[:, None]
    selected = rgb[mask]
    luma = np.clip(np.rint(selected @ [0.299, 0.587, 0.114]), 0, 255).astype(np.uint8)
    pixels[..., :3][mask] = np.rint(selected*(1-weight) + ramp[luma]*weight).astype(np.uint8)
    return Image.fromarray(pixels)


def transform(data, size, regions, art, grid, roles, ramp):
    # The maintained AFUI launcher uses a 32-bit BGRA atlas. Preserve its DDS
    # header and byte-identical pixels outside the reviewed source rectangles.
    from dds import is_bgra32, replace_pixels
    if not is_bgra32(data):
        raise ValueError('Expected native 32-bit BGRA DDS')
    source = bitmap(BytesIO(data))
    if source.size != size:
        raise ValueError(f'Native atlas dimensions changed: {source.size}')
    result = source.copy() if grid is None else apply_donor_palette(source, grid, roles, ramp)
    for rect, (role, _) in regions.items():
        old = source.crop(rect)
        alternative = render_role(role, old.size, art)
        if role in aion2_desktop_art.TEXTURES:
            alternative.putalpha(ImageChops.multiply(old.getchannel('A'), alternative.getchannel('A')))
        elif glyph_role(role)[0] not in GLYPHS and role not in (
            'check-off','check-on','check-on-disabled','radio-on','radio-off',
            'slider-thumb','slider-thumb-hover','slider-thumb-pressed',
        ):
            alternative.putalpha(old.getchannel('A'))
        result.paste(alternative, rect)
    return replace_pixels(data, result)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--client', type=Path, required=True)
    parser.add_argument('--donor', type=Path, required=True, help='full Aion 2 extraction staging directory')
    parser.add_argument('--client-mods', type=Path, required=True, help='maintained AFUI skin library')
    args = parser.parse_args()
    sys.path.insert(0, str(args.client_mods/'aetherfall-ui'))
    import dds
    import library
    import recolor
    source = Path(__file__).resolve().parent
    target = source/'assets/aion2/native'
    target.mkdir(parents=True, exist_ok=True)
    art = {}
    inputs = {}
    for key, path in (SPRITES | aion2_desktop_art.SPRITES).items():
        sprite = args.donor/'sprites'/path
        art[key] = bitmap(sprite)
        inputs[key] = {'source':str(path), 'sha256':digest(sprite.read_bytes())}
    donor_textures = args.donor/'donor-export/AION2/Content/UI/Resource'
    for key, path in (aion2_desktop_art.TEXTURES | INSTANCE_RANK_TEXTURES).items():
        texture = donor_textures/path
        art[key] = bitmap(texture)
        inputs[key] = {'source':path, 'sha256':digest(texture.read_bytes())}
        if key == 'tab-line':
            tr, tg, tb = 255, 252, 247
            r, g, b, a = art[key].split()
            art[key] = Image.merge('RGBA', (
                r.point(lambda v: round(v * tr / 255)),
                g.point(lambda v: round(v * tg / 255)),
                b.point(lambda v: round(v * tb / 255)),
                a.point(lambda v: round(v * 0.50)),
            ))
            inputs[key].update(tint='FFFCF7', opacity=0.5)
        if key in INSTANCE_RANK_TEXTURES:
            bounds = art[key].getchannel('A').getbbox()
            if not bounds:
                raise ValueError(f'Donor instance rank {key} has no visible pixels')
            art[key] = art[key].crop(bounds)
    controls = source/'assets/aion2/controls'
    for name in ('window','panel','input','button-hover','button-pressed','button-selected','button-disabled',
                 'tab-normal','tab-hover','tab-selected','slider-track','slider-thumb',
                 'check-off','check-on','check-on-disabled','button-selected-hover'):
        path = controls/(name+'.dds')
        art[name] = bitmap(path)
        inputs[name] = {'source':path.relative_to(source).as_posix(), 'sha256':digest(path.read_bytes())}
    path = source/'assets/aion2/options-button-face.dds'
    art['button'] = bitmap(path)
    inputs['button'] = {'source':path.relative_to(source).as_posix(), 'sha256':digest(path.read_bytes())}
    gradient = args.donor/'donor-export/AION2/Content/UI/Resource/Texture/ETC/UT_GradationV.png'
    gray = ImageOps.flip(bitmap(gradient)).getchannel('A')
    chat = Image.new('RGBA', gray.size,(12,14,16,255))
    chat.putalpha(gray)
    chat_base = Image.new('RGBA',gray.size,(5,6,8,255))
    chat_base.alpha_composite(chat)
    art['chat-input'] = chat_base
    inputs['chat-input'] = {'source':'HUD_Chat.Img_InputBG / UT_GradationV', 'sha256':digest(gradient.read_bytes())}
    art['page-left'] = ImageOps.mirror(art['page-right'])
    art['row-even'] = ImageEnhance.Brightness(art['panel']).enhance(.8)
    art['xp-pending'] = ImageEnhance.Brightness(art['xp']).enhance(.6)
    art['slider-thumb-hover'] = ImageEnhance.Brightness(art['slider-thumb']).enhance(1.2)
    art['slider-thumb-pressed'] = ImageEnhance.Brightness(art['slider-thumb']).enhance(.8)
    art['map-frame'] = art['window'].resize((655,680),Image.Resampling.LANCZOS)
    map_side = art['map-side'].resize((74,680),Image.Resampling.LANCZOS)
    art['map-frame'].alpha_composite(map_side,(0,0))
    art['map-frame'].alpha_composite(ImageOps.mirror(map_side),(581,0))
    inputs['map-frame'] = {'source':'FWindow_WorldMap side panel / UT_Common_SideBG + Popup_Template backdrop'}
    client = args.client
    with read_pak(client/'Data/ui/ui.pak') as base, read_pak(client/'L10N/enu/data/data.pak') as locale:
        base_xml, locale_xml = base.read('UI_Preload.xml'), locale.read('ui/ui_preload.xml')
    config, rules = recolor.load_rules()
    allowed = set(config['sheets']['include']) - set(config['sheets']['never'])
    skins = library.union({'base':binary_xml(base_xml),'locale':binary_xml(locale_xml)})
    mappings, skipped = collect(base_xml, locale_xml, allowed | {INSTANCE_RANK_ATLAS})
    rank_mappings = mappings.get(INSTANCE_RANK_ATLAS, {})
    if ({role for role, _ in rank_mappings.values()} != set(INSTANCE_RANK_ROLES.values())
            or len(rank_mappings) != len(INSTANCE_RANK_ROLES)):
        raise ValueError('Native locale rank rectangles are missing or overlap other skins')
    for raw in (base_xml, locale_xml):
        preset = binary_xml(raw).find(".//Preset[@name='v5_indun_rank']")
        states = {node.get('state'): node.get('name') for node in preset.iter('SkinRef')}
        if [states.get(str(index)) for index in (1, 2, 3)] != list(INSTANCE_RANK_ROLES):
            raise ValueError('Native instance rank states changed')
    if not mappings.get('v5_hud_s2') or not mappings.get('v5_map'):
        raise ValueError('Shared native skin definitions were not found')
    folder=client/'Mods/AetherfallUI'
    manifest=json.loads((folder/'manifest.json').read_text(encoding='utf-8-sig'))
    variants = {member for archives in manifest['themes']['layout'].values()
                for member in archives.get(ARCHIVE, {})}
    ramp = donor_ramp(art)
    files, atlases, palette_skins, excluded = {}, [], {}, {}
    with read_pak(client/ARCHIVE) as archive, read_pak(client/INSTANCE_RANK_ARCHIVE) as locale_textures:
        members = {item.lower().removesuffix('.dds'):item for item in archive.namelist()
                   if item.lower().endswith('.dds')}
        locale_rank_stock = locale_textures.read(INSTANCE_RANK_MEMBER)
        for name in sorted(allowed | {INSTANCE_RANK_ATLAS}):
            member = members.get(name)
            if member is None:
                excluded[name] = 'missing stock DDS member'
                continue
            stock = locale_rank_stock if name == INSTANCE_RANK_ATLAS else read_source(
                archive, folder, manifest, member, 'aether')
            if not dds.is_bgra32(stock):
                excluded[name] = 'compressed stock DDS requires a separate codec'
                continue
            header = dds.header(stock)
            size = header['width'], header['height']
            atlas = Atlas(member, *size, member in variants)
            exact = mappings.get(name, {})
            grid, roles = (None, None) if name == INSTANCE_RANK_ATLAS else (
                recolor.role_map(skins, name, size, rules, config['default'])
            )
            preserve_stock_skins(grid, roles, skins, name)
            adapted = {}
            for theme, file in atlas.files():
                raw = stock if theme=='aether' else read_source(archive, folder, manifest, member, theme)
                output = transform(raw, size, exact, art, grid, roles, ramp)
                adapted[file] = (output, theme, digest(raw))
            if all(digest(output)==original for output, _, original in adapted.values()):
                excluded[name] = 'no supported native skin pixels changed'
                continue
            atlases.append(atlas)
            palette_skins[name] = [
                {'skin':s['name'], 'role':role, 'rects':s['rects']}
                for s in skins if s['sheet']==name
                if name != INSTANCE_RANK_ATLAS
                and not (name == 'v5_loginstage' and s['name'] in PRESERVED_LOBBY_BUTTONS)
                and (role := recolor.classify(s, rules, config['default'])) != 'keep'
            ]
            for file, (output, theme, original) in adapted.items():
                (target/file).write_bytes(output)
                record = {'member':member, 'theme':theme, 'original':original,
                          'alternate':digest(output), 'dimensions':size}
                if name == INSTANCE_RANK_ATLAS:
                    record['sourceArchive'] = INSTANCE_RANK_ARCHIVE
                    record['sourceMember'] = INSTANCE_RANK_MEMBER
                files[file] = record
    (source/'aion2_atlas_catalog.h').write_text(native_header(atlases),encoding='utf-8')
    report={'donorSteamBuild':26581260,'inputs':inputs,
            'preloadHashes':[digest(base_xml),digest(locale_xml)],'files':files,'partialOverlap':skipped,
            'atlases':[vars(atlas) for atlas in atlases], 'excluded':excluded,
            'paletteSkins':palette_skins, 'rulesHash':digest((args.client_mods/'aetherfall-ui/roles.json').read_bytes()),
            'mappings':{atlas:[{'region':list(rect),'art':role,'skins':names}
                               for rect,(role,names) in sorted(regions.items())] for atlas,regions in mappings.items()}}
    (target/'provenance.json').write_text(json.dumps(report,indent=2)+'\n',encoding='utf-8')
    print(json.dumps({'atlasSheets':len(atlases),'payloads':len(files),'exactRegions':sum(map(len,mappings.values())),
                      'paletteSkinDeclarations':sum(map(len,palette_skins.values())),
                      'excluded':excluded,'skippedPartialOverlap':len(skipped)},indent=2))


if __name__=='__main__':
    main()
