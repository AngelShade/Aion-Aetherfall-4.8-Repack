"""Codex HUD shortcut button: layout XML, skins, loose RGBA DDS art, and /codex menu registration.

Follows aetherfall_broker_button / aetherfall_menu_button ownership:
- UI_Preload.xml / ui/ui_preload.xml add aetherfall_codex_{up,over,down} and preset
  aetherfall_codex_button across all AetherfallUI variants (off/on/layout), plus tiled
  af_shortcut_aetherfall_codex_* skins wherever AetherfallShortcutGeometry exists.
- start_dialog.xml adds aetherfall_codex_button at 13,36,34,34 in the layout variant
  (1070,230,202,106), and right of wardrobe_menu_button on the classic top shortcut row
  in off/on (184,19,34,32 in s1; 197,1,34,32 in s2, positioned/clicked via AionMarketShortcut.dll).
- Artwork is staged as a loose DDS so Textures/ui/ui.pak and AionUiArt.index stay untouched.
"""
import copy
from datetime import datetime
import gzip
import hashlib
import json
from pathlib import Path
import struct
import sys
from xml.etree import ElementTree as E

from PIL import Image, ImageEnhance

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'dxvk'))
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'expanded-warehouse'))
from codec import binary_xml, encode_binary_xml

HERE = Path(__file__).resolve().parent
ASSET = HERE.parent / 'service-shortcuts/assets/codex-outlined.png'
TEXTURE = 'Textures/UI/AetherfallCodex/codex-shortcut.dds'
TEXTURE_REF = 'Textures/UI/AetherfallCodex/codex-shortcut'
WIDGET_NAME = 'aetherfall_codex_button'
FRAME = '13,36,34,34'
TOOLTIP = 'STR_AETHERFALL_CODEX'

START_DIALOGS = {
    'Data/ui/game_hud_s1/game_hud_s1.pak': ['start_dialog.xml'],
    'Data/ui/game_hud_s2/game_hud_s2.pak': ['start_dialog.xml'],
    'L10N/enu/data/data.pak': ['ui/game_hud_s1/start_dialog.xml', 'ui/game_hud_s2/start_dialog.xml'],
}
PRELOADS = {
    'Data/ui/ui.pak': ['UI_Preload.xml'],
    'L10N/enu/data/data.pak': ['ui/ui_preload.xml'],
}
STRINGS_ENTRY = ('L10N/enu/data/data.pak', 'strings/client_strings_ui.xml')


def sha(data):
    return hashlib.sha256(data).hexdigest()


def artwork():
    """Bake codex-outlined.png into a 128x128 3-state RGBA DDS + XML Skin/Preset definitions."""
    image = Image.open(ASSET).convert('RGBA')
    if image.getchannel('A').getextrema() != (0, 255):
        raise ValueError('Codex shortcut artwork requires genuine transparency')
    alpha = image.getchannel('A').point(lambda value: 255 if value > 0 else 0)
    image = image.crop(alpha.getbbox())
    image.thumbnail((32, 30), Image.Resampling.LANCZOS)
    atlas = Image.new('RGBA', (128, 128), (0, 0, 0, 0))
    defs = []
    for index, (state, brightness) in enumerate([('up', 1.0), ('over', 1.28), ('down', 0.72)]):
        icon = ImageEnhance.Brightness(image).enhance(brightness)
        atlas.alpha_composite(icon, (index * 40 + (34 - icon.width) // 2, (32 - icon.height) // 2))
        defs.append(E.Element(
            'Skin', name='aetherfall_codex_' + state,
            src_image=f'{index * 40},0,34,32', texture=TEXTURE_REF,
        ))
    preset = E.Element('Preset', name=WIDGET_NAME, type='button')
    for state in ('up', 'over', 'down'):
        E.SubElement(preset, 'SkinRef', main_state='0', name='aetherfall_codex_' + state, sub_state=state)
    defs.append(preset)
    # Match service-shortcuts/prepare.py uncompressed 32-bit RGBA DDS layout.
    header = [124, 0x100f, 128, 128, 512, 0, 0] + [0] * 11 + [
        32, 0x41, 0, 32, 0xff, 0xff00, 0xff0000, 0xff000000, 0x1000, 0, 0, 0, 0
    ]
    return defs, b'DDS ' + struct.pack('<31I', *header) + atlas.tobytes()


def library(payload, defs):
    """Idempotently register aetherfall_codex_* skins/presets (and af_shortcut_* tiled copies in layout)."""
    root = binary_xml(payload)
    category = root.find(".//Category[@name='version5']")
    if category is None:
        raise ValueError('Expected version5 skin category in UI_Preload')
    shortcut_cat = root.find(".//Category[@name='AetherfallShortcutGeometry']")
    has_base = category.find(f"Preset[@name='{WIDGET_NAME}']") is not None
    has_tiled = shortcut_cat is None or shortcut_cat.find(f"Preset[@name='af_shortcut_{WIDGET_NAME}']") is not None
    if has_base and has_tiled:
        return payload
    for parent in root.iter():
        for child in list(parent):
            name = child.get('name', '')
            if name.startswith('aetherfall_codex_') or name.startswith('af_shortcut_aetherfall_codex_'):
                parent.remove(child)
    category.extend(copy.deepcopy(defs))
    if shortcut_cat is not None:
        tiled_preset = E.Element('Preset', name='af_shortcut_' + WIDGET_NAME, type='button')
        for node in defs:
            if node.tag == 'Skin':
                skin = copy.deepcopy(node)
                skin.set('name', 'af_shortcut_' + node.get('name'))
                source = skin.get('src_image')
                skin.set('type', 'tiled')
                skin.set('src_middle_middle', source)
                for part in ('left_top', 'middle_top', 'right_top',
                             'left_middle', 'middle_middle', 'right_middle',
                             'left_bottom', 'middle_bottom', 'right_bottom'):
                    skin.set('size_' + part, '0,0')
                shortcut_cat.append(skin)
            elif node.tag == 'Preset':
                for ref in node.findall('SkinRef'):
                    sub = copy.deepcopy(ref)
                    sub.set('name', 'af_shortcut_' + ref.get('name'))
                    tiled_preset.append(sub)
        shortcut_cat.append(tiled_preset)
    return encode_binary_xml(root)


def hud(payload):
    """Idempotently add aetherfall_codex_button (13,36,34,34) to the layout start_dialog.xml."""
    root = binary_xml(payload)
    if root.get('name') != 'start_dialog':
        raise ValueError('Expected native start_dialog')
    if root.find("Widget[@name='aetherfall_menu_button']") is None:
        raise ValueError('Codex HUD shortcut expects the layout start_dialog variant')
    use_tiled = any((w.get('preset') or '').startswith('af_shortcut_') for w in root.findall('Widget'))
    preset = 'af_shortcut_' + WIDGET_NAME if use_tiled else WIDGET_NAME
    existing_nodes = root.findall(f"Widget[@name='{WIDGET_NAME}']")
    if (len(existing_nodes) == 1
            and existing_nodes[0].get('frame') == FRAME
            and existing_nodes[0].get('preset') == preset
            and existing_nodes[0].get('tooltip') == TOOLTIP
            and existing_nodes[0].get('flag') == 'visible'):
        return payload
    for existing in list(existing_nodes):
        root.remove(existing)
    dw, dh = [float(v) for v in root.get('frame').split(',')[2:]]
    bx, by, bw, bh = [float(v) for v in FRAME.split(',')]
    if bx < 0 or by < 0 or bx + bw > dw or by + bh > dh:
        raise ValueError('Codex shortcut falls outside start_dialog bounds')
    for node in root.findall('Widget'):
        frame = node.get('frame')
        if not frame:
            continue
        wx, wy, ww, wh = [float(v) for v in frame.split(',')]
        if not (bx + bw <= wx or wx + ww <= bx or by + bh <= wy or wy + wh <= by):
            raise ValueError('Codex shortcut overlaps existing widget: ' + str(node.get('name')))
    E.SubElement(
        root, 'Widget',
        name=WIDGET_NAME, type='button', frame=FRAME,
        flag='visible', preset=preset, tooltip=TOOLTIP,
    )
    return encode_binary_xml(root)


def hud_classic(payload):
    """Idempotently add aetherfall_codex_button right of wardrobe_menu_button in classic off/on start_dialog.xml.

    Native start_dialog root width (165 in s1, 323 in s2) stays untouched so the painted
    flight-control ring does not stretch; AionMarketLayout aligns the top shortcut row
    at scale and AionMarketCommand dispatches /codex.
    """
    root = binary_xml(payload)
    if root.get('name') != 'start_dialog':
        raise ValueError('Expected native start_dialog')
    if root.find("Widget[@name='aetherfall_menu_button']") is not None:
        raise ValueError('Classic Codex HUD shortcut expects the non-layout start_dialog variant')
    wardrobe = root.find("Widget[@name='wardrobe_menu_button']")
    if wardrobe is None or not wardrobe.get('frame'):
        raise ValueError('Classic Codex HUD shortcut expects wardrobe_menu_button on the shortcut row')
    wx0, wy0, ww0, wh0 = [int(round(float(v))) for v in wardrobe.get('frame').split(',')]
    bx, by, bw, bh = wx0 + 40, wy0, ww0, wh0
    target_frame = f'{bx},{by},{bw},{bh}'
    existing_nodes = root.findall(f"Widget[@name='{WIDGET_NAME}']")
    if (len(existing_nodes) == 1
            and existing_nodes[0].get('frame') == target_frame
            and existing_nodes[0].get('preset') == WIDGET_NAME
            and existing_nodes[0].get('tooltip') == TOOLTIP
            and existing_nodes[0].get('flag') == 'visible'):
        return payload
    for existing in list(existing_nodes):
        root.remove(existing)
    if bx < 0 or by < 0 or bw <= 0 or bh <= 0:
        raise ValueError('Invalid classic Codex shortcut frame')
    for node in root.findall('Widget'):
        frame = node.get('frame')
        if not frame:
            continue
        nx, ny, nw, nh = [float(v) for v in frame.split(',')]
        if not (bx + bw <= nx or nx + nw <= bx or by + bh <= ny or ny + nh <= by):
            raise ValueError('Classic Codex shortcut overlaps existing widget: ' + str(node.get('name')))
    E.SubElement(
        root, 'Widget',
        name=WIDGET_NAME, type='button', frame=target_frame,
        flag='visible', preset=WIDGET_NAME, tooltip=TOOLTIP,
    )
    return encode_binary_xml(root)


def menus(payload):
    """Extend installed PrivateMenus.lua with PrivateCodex_Open() and /codex idempotently."""
    text = payload.decode('utf-8-sig')
    addition = '''function PrivateCodex_Open()
    -- Game.dll only authenticates exact window addresses, so this opens the normal
    -- Central Market route; the native bridge rewrites that navigation to /market/codex.
    if AetherfallCore then AetherfallCore('codexview') end
    PrivateWarehouse:Show();
    PrivateWarehouse:SetText(privateMenuText("Aetherfall Codex"));
    PrivateWarehouse:SetRect(0, 0, 1280, 960);
    PrivateWarehouseBrowser:LoadUrlWithWebAuth(PRIVATE_CENTRAL_MARKET_URL);
end'''
    if 'function PrivateCodex_Open()' in text:
        start = text.index('function PrivateCodex_Open()')
        end = text.index('\nend', start) + len('\nend')
        text = text[:start] + addition + text[end:]
    else:
        anchor = 'function PrivateMenus_Register()'
        if text.count(anchor) != 1:
            raise ValueError('PrivateMenus owner changed')
        text = text.replace(anchor, addition + '\n\n' + anchor, 1)
    if 'SLASH_PRIVATECODEX1' not in text:
        anchor = '    SLASH_PRIVATEHELPREQUESTS1 = "/helprequests";'
        if text.count(anchor) != 1:
            raise ValueError('PrivateMenus /helprequests registration changed')
        reg_fn = 'registerPrivateMenu' if 'local function registerPrivateMenu(' in text else 'RegisterMenu'
        text = text.replace(
            anchor,
            anchor
            + '\n    SlashCmdList["PRIVATECODEX"] = PrivateCodex_Open;\n'
            + '    SLASH_PRIVATECODEX1 = "/codex";\n'
            + f'    {reg_fn}("Aetherfall Codex", SLASH_PRIVATECODEX1, "aetherfall_codex_up");',
            1,
        )
    return text.encode('utf-8')


def prepare(client, stage, original, extend_archive, read_pak):
    """Stage start_dialog/preload variants, manifest payloads, and loose DDS for the Codex HUD button."""
    state = json.loads(original('Mods/AetherfallUI/state.json'))
    if state['Applied'] != state['Desired']:
        raise ValueError('Apply the selected Aetherfall interface before adding the Codex shortcut')
    applied = state['Applied']
    manifest = json.loads(original('Mods/AetherfallUI/manifest.json'))
    from client_ownership import independent, verify as verify_parts
    independent_graphics = independent(client)
    if independent_graphics:
        verify_parts(client)
    graphics = json.loads(original('Mods/GraphicsMenu/installed.json'))
    package = json.loads(original('Mods/GraphicsMenu/package/manifest.json'))
    if graphics.get('restoredAt') or graphics['files'] != package['files']:
        raise ValueError('Graphics recovery ownership differs')

    # Verify STR_AETHERFALL_CODEX already exists in English strings before referencing it.
    with read_pak(client / STRINGS_ENTRY[0]) as z:
        strings_root = binary_xml(z.read(STRINGS_ENTRY[1]))
        if not any(e.findtext('name') == TOOLTIP for e in strings_root):
            raise ValueError('Missing English tooltip string: ' + TOOLTIP)

    defs, dds = artwork()
    replacements = {}
    rels = sorted(set(START_DIALOGS) | set(PRELOADS))
    for rel in rels:
        source = original(rel)
        changes = {}
        tasks = []
        for entry in PRELOADS.get(rel, ()):
            preload_fn = lambda data: library(data, defs)
            tasks.append((entry, {'off': preload_fn, 'on': preload_fn, 'layout': preload_fn}))
        for entry in START_DIALOGS.get(rel, ()):
            tasks.append((entry, {'off': hud_classic, 'on': hud_classic, 'layout': hud}))
        with read_pak(client / rel) as z:
            entries = manifest['archives'][rel]['entries']
            for entry, variant_transforms in tasks:
                if entry not in entries:
                    raise ValueError('Missing AetherfallUI manifest entry: ' + rel + '|' + entry)
                owned = entries[entry]
                payload = z.read(entry)
                if sha(payload) != owned[applied]:
                    raise ValueError('Active member differs from its owned interface payload: ' + entry)
                active_digest = owned[applied]
                done = {}
                for variant in ('off', 'on', 'layout'):
                    transform = variant_transforms.get(variant)
                    if transform is None:
                        continue
                    digest = owned[variant]
                    key = (digest, id(transform))
                    if key not in done:
                        blob = original('Mods/AetherfallUI/payloads/' + digest + '.gz')
                        if blob is None or sha(gzip.decompress(blob)) != digest:
                            raise ValueError('Missing owned interface payload: ' + entry + ' ' + variant)
                        replacement = transform(gzip.decompress(blob))
                        new_digest = sha(replacement)
                        done[key] = (new_digest, replacement)
                        if new_digest != digest:
                            blob_rel = 'Mods/AetherfallUI/payloads/' + new_digest + '.gz'
                            original(blob_rel)
                            stage(blob_rel, gzip.compress(replacement, mtime=0))
                    new_digest, replacement = done[key]
                    if new_digest != digest and digest == active_digest and variant == applied:
                        changes[entry] = replacement
                    owned[variant] = new_digest
        if changes:
            replacements[rel] = changes
            data = extend_archive(source, changes, {})
            stage(rel, data)
            if not independent_graphics:
                record = next((e for e in graphics['files'] if e['path'].lower() == rel.lower()), None)
                if record:
                    package_rel = 'Mods/GraphicsMenu/package/' + record['path']
                    if sha(source) != record['installed'] or sha(original(package_rel)) != record['installed']:
                        raise ValueError('Active/package Graphics hashes differ: ' + rel)
                    stage(package_rel, data)
                    for rows in (graphics['files'], package['files']):
                        next(e for e in rows if e['path'].lower() == rel.lower())['installed'] = sha(data)
    if not independent_graphics and replacements:
        sys.path.insert(0, str(HERE.parent / 'transmog-menu'))
        from graphics_compat import owned_renderer_backup
        old_backup = owned_renderer_backup(client, graphics['backupRoot'])
        new_backup = 'Mods/Backups/Renderer/service-menu-graphics-' + datetime.now().strftime('%Y%m%d-%H%M%S-%f')
        for record in graphics['files']:
            if record.get('original') is None:
                continue
            rel = record['path']
            baseline = original((old_backup / rel).relative_to(client).as_posix())
            if sha(baseline) != record['original']:
                raise ValueError('Graphics restore baseline changed: ' + rel)
            changes = next((c for r, c in replacements.items() if r.lower() == rel.lower()), None)
            if changes:
                baseline = extend_archive(baseline, changes, {})
                for rows in (graphics['files'], package['files']):
                    next(e for e in rows if e['path'].lower() == rel.lower())['original'] = sha(baseline)
            stage(new_backup + '/' + rel, baseline)
        graphics['backupRoot'] = str(client / new_backup)
        stage('Mods/GraphicsMenu/installed.json', json.dumps(graphics, indent=2).encode())
        stage('Mods/GraphicsMenu/package/manifest.json', json.dumps(package, indent=2).encode())
    stage('Mods/AetherfallUI/manifest.json', json.dumps(manifest, indent=2).encode())
    if original(TEXTURE) != dds:
        stage(TEXTURE, dds)
    return replacements
