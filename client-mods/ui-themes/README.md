# Extra interface themes

Three more colour themes for the Aetherfall Interface's Full HUD, next to Aether, Ember, Gold, Ice and Jade:

| Id | Name | Panels | Highlights |
| :--- | :--- | :--- | :--- |
| `pinkpurple` | Pink & purple | purple (hue 278) | pink (hue 325) |
| `babypastel` | Baby blue & pink | baby blue (hue 203), lightened | baby pink (hue 342), softened |
| `black` | Minimal black | black and grey | white and grey |

They cover the classic look, the Aion 2 look and the Wardrobe.

## Use

Python 3 only, no other packages. Close the game and the launcher first.

```
python3 client-mods/ui-themes/aion-ui-theme.py apply pinkpurple --repack <repack folder>
python3 client-mods/ui-themes/aion-ui-theme.py status --repack <repack folder>
python3 client-mods/ui-themes/aion-ui-theme.py remove --repack <repack folder>
```

`apply` adds all three themes and selects the one you name. After that they can be switched in the launcher like the
stock themes. `--panel` and `--accent` set other hues for a coloured theme. Run `apply` again after a repack update,
because the update replaces `manifest.json`. `remove` puts every stock entry back.

## How it works

- The recoloured art is made on the player's machine from the installed interface. This folder holds no game art.
- `apply` adds payloads to `Mods/AetherfallUI/payloads` and the themes to `themes.list` and `themes.layout` in
  `manifest.json`. The launcher applies the selected theme on Play, as it does for its own themes.
- The Aion 2 look and the Wardrobe use loose files, which themes can't switch. `apply` adds 104 copies of them to
  `Textures/ui/ui.pak`, where the game looks first. The loose files don't change.
- `Mods/AetherfallUI/aion-ui-theme.json` records what was added, so `remove` can take it out.
- A new theme is one line in `THEMES`, plus an optional swatch in `client-mods/launcher/ModsWindow.cs`.

## Checked

With the 0.98.27 interface files (interface 1.3.11) and `client-mods/launcher/AetherfallInterface.cs`, for each theme:
apply, Play, switch to Gold and back, then remove. After `remove`, every archive entry and `manifest.json` matched the
originals. All three themes have also been tested in game.

## Known limits

- The themes show in the Full HUD state only.
- Text colours set inside `AetherfallCore.dll`, such as the top bar and minimap text, don't change.
