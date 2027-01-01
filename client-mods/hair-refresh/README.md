# Refreshed hairstyles from Aion 7.7

Aion 7.7 repainted the original hairstyles and rebuilt their models. This tool adds those versions to the 4.8 character
creator as separate styles. The old styles don't change.

The models and textures come from your own 7.7 client. This folder holds no game files.

## Use

Python 3 only, no other packages. Close the game and the launcher first.

```
python3 client-mods/hair-refresh/aion-hair-refresh.py compare --source <7.7 client> --repack <repack folder>
python3 client-mods/hair-refresh/aion-hair-refresh.py add-new --source <7.7 client> --repack <repack folder>
python3 client-mods/hair-refresh/aion-hair-refresh.py status --repack <repack folder>
python3 client-mods/hair-refresh/aion-hair-refresh.py drop-new --repack <repack folder>
```

- `compare` changes nothing. It writes `hair-compare.html`, with a picture of each old style next to its 7.7 version.
- `add-new` adds all of them, or only the ones you name, such as `lf012`, or `lf` for all Elyos female styles.
- `drop-new` takes them out again. First give characters who wear one another hairstyle, or they have no hair model.
- After a repack update, run the same `add-new` command again. The styles keep their numbers.

### In place of the old styles

`apply --new-bones` puts 7.7's versions in place of the old ones instead, so existing characters get the new look.
`remove` undoes it. With `apply`, `add-old df054` keeps the old version of a style as an extra one, and
`drop-old df054` takes that out again. `apply` and `add-new` can't be used at the same time.

## Numbers

7.7's version of a style gets the old number plus 130: `lf012` becomes `lf142`. That gives 131 to 200, which the styles
of `HairStyles5x` (up to 121) don't use. 200 is the highest number that works: `Game.dll` shows style 1 for anything
above it. The server stores the number as an `int` and sends it as an unsigned byte, so it needs no change.

## How it works

- 7.7's textures don't fit the 4.8 models, because the texture layout changed. So the tool always takes both.
- `add-new` only adds loose files: models in `objects/pc`, textures in `objects/pc2` and creator pictures in
  `Data/Preset/icons`. Existing files are never overwritten.
- It adds the styles to `createinfos_ncwest.xml` and `createinfos.xml`, each in the old style's category. It rebuilds
  those two archives without leftovers, because the launcher's `QuestPak` reader stops at duplicate entries.
- 7.7 has the same creator pictures as 4.8, so the extra styles use the old picture with a gold mark in the corner.
- Records are kept in `Mods/HairTextures`.

## Checked

- On copies of the archives with twelve real styles and the 0.98.30 creator lists: `add-new`, a simulated update,
  `drop-new`, `apply`, `add-old` and their undo commands, and a strict read like `QuestPak`'s.
- In game on Linux: 7.7's models and textures, put in place of the old ones with `apply`.
- Not checked in game yet: style numbers above 127, and a creator list this long.
- Not run on Windows.

## Known limits

- Only styles in the client's own archives are brought over, not the ones added by `HairStyles5x`.
- `lf001` has hair animations of its own in 4.8. The extra version doesn't use them.
- `InstalledMods.json` isn't updated, so the launcher's Mods page doesn't list this mod.
