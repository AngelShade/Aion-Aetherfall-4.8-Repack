# Companion and Journey HUD artwork

## Codex shortcut

`assets/codex-outlined.png` (`1024x1024` RGBA with genuine `(0, 255)` alpha transparency) was authored with built-in image generation (`codex_outlined_v2_1795125649630.jpg`, exterior flood-filled to transparent alpha) using `assets/journey-outlined.png` and `assets/interface-outlined.png` as style references. Build the Codex artwork and HUD control with `../aetherfall-core/prepare_codex_shortcut.py`.

Prompt

> Create one standalone production raster HUD shortcut icon for AETHERFALL CODEX in an Aion 4.8 fantasy MMORPG. Match the hand-painted polished brushed silver and saturated warm gold metalwork, pale-cyan crystal accents, directional upper-left highlights, deep navy recesses, dimensional bevels, and thick continuous near-black outer silhouette contour. Subject: a compact, slightly open fantasy archive tome / gilded field codex facing forward with brushed bright silver metal corner clasps, warm gold spine/page trim, deep navy/slate cover, cream pages, and a single crisp glowing pale-cyan four-point Aetherfall star emblem centered on the tome. True transparent background, no tile, no backing plate, no text or letters, no cast shadow outside the contour.

## Interface shortcut

The original `assets/interface-outlined.png` was made with built-in image generation.
The atlas builder uses the same outlined, transparent normal, hover and pressed
states as the other shortcuts. Build the Interface artwork with
`../aetherfall-core/prepare_shortcut_icon.py`.

Prompt

> Create one standalone production raster HUD shortcut icon for the Aetherfall Interface settings in an Aion 4.8 fantasy MMORPG. Subject: a compact round six-tooth silver and gold settings gear, with a single large faceted pale-cyan four-point Aetherfall star set into the center as a jewel. The teeth should look like simple chunky medieval metalwork, with a clear gear silhouette and a thin warm-gold bevel around polished silver facets. Match the project's hand-painted inventory shortcut style: brushed bright silver, saturated warm gold trim, cyan crystal accents, directional upper-left highlights, deep navy recesses, dimensional bevels, and a continuous near-black silhouette contour. Strong readable silhouette designed for an approximately 32 by 32 pixel in-game button; the central four-point cyan star should be large enough to read at that size. Render directly facing forward, no tilt, centered, compact and square, with modest transparent margin on every side. Keep outer near-black contour thick enough to survive downscaling and interior design simple. True transparent background with preserved alpha. No square tile, no backing plate outside the cog, no text, no letters, no particles, no separate floating stars, no cast shadow outside the outline, no screenshot. Only one finished icon.

## Companion and Journey shortcuts

Built-in imagegen originals,13October2026. Style reference only:
`../market-shortcut/assets/scales-outlined.png`. The source PNGs are copied
unchanged from the generated-images directory; no generated asset is referenced
only outside the project. Production atlas packing crops transparent margins,
resizes to32x30 within34x32 native controls and makes the same1/1.28/.72 brightness
states used by the Season Pass ticket. The originals remain unchanged.

Companion original: exec-d5d1de00-11a2-4388-ba4b-cf1f4b6bcd0a.png.
Journey original: exec-d9539deb-9d4d-4e18-a7d2-a9b9743f0884.png.

## Companion prompt

Use case: stylized-concept. Create one production Aion4.8 fantasy MMORPG HUD
shortcut icon for PLAYER COMPANIONS. The supplied weighing-scales image is a
STYLE REFERENCE only. Match its hand-painted polished silver and gold metal,
pale turquoise accent,top-left highlights,dimensional bevel and strong continuous
near-black outer contour. Subject:three simple armored companion busts,one larger
silver helmet at the front with two smaller helmets behind,joined as one compact
party silhouette;subtle gold edging and one small cyan gem. Clear readable party/
group symbolism at34x32 pixels,chunky simple silhouette,restrained details. Center
the full object with transparent margins. Outline should remain visibly about
1.5pixels when reduced to34pixels. True transparent background,no tile,no badge
background,no text or lettering,no UI screenshot,no weighing scales,no extra
separate objects. Produce only one icon.

## Journey prompt

Use case: stylized-concept. Create one production Aion4.8 fantasy MMORPG HUD
shortcut icon for CHOOSE YOUR JOURNEY. Supplied weighing-scales image is STYLE
REFERENCE only. Match its hand-painted polished silver and warm gold metal,pale
turquoise accent,dimensional bevels,top-left highlights and strong continuous
near-black outer contour. Subject:a single open ivory parchment map with softly
curled ends,bearing one large silver and gold four-point compass star with a small
cyan gemstone center. Compact simple readable adventure/map silhouette at34x32
pixels;restrained chunky details,no tiny unreadable markings. Full centered
object with transparent margin. Thick black contour should remain about1.5pixels
when reduced to34pixels. Truly transparent background. No text,letters,numbers,
UI screenshot,square tile,background frame,scales,extra floating objects or
destination labels. Only one standalone icon.

## Retrieved earlier conversation details

“Add special speech bubbles”,01a0f85f-28f2-73b3-ad72-40f565ff6830:the user requested
black contours for visibility,Central Market native English tooltip instead of
`???`,and routing the existing Shop icon to its embedded game window. Revision2
preserved native hooks/stock model key and signed all addon packages together.
“Add a full season pass”,01a0ff04-dcdd-7e60-a1ec-ed1e73d1421f and maintained
`../season-pass/ARTWORK.md` establish the matching outlined ticket,three states,
native34x32 button and2px gap. These new icons use the same materials and contour.
