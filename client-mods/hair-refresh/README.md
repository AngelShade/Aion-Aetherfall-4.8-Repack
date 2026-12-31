# Refreshed hairstyles from Aion 7.7

Aion 7.7 repainted the original hairstyles and rebuilt their models. This tool brings those versions into the 4.8
client. The styles keep their numbers, so characters who wear them get the new look by themselves.

The models and textures come from your own 7.7 client. This folder holds no game files.

## Use

Python 3 only, no other packages. Close the game and the launcher first.

```
python3 client-mods/hair-refresh/aion-hair-refresh.py compare --source <7.7 client> --repack <repack folder>
python3 client-mods/hair-refresh/aion-hair-refresh.py apply --new-bones --source <7.7 client> --repack <repack folder>
python3 client-mods/hair-refresh/aion-hair-refresh.py status --repack <repack folder>
python3 client-mods/hair-refresh/aion-hair-refresh.py remove --repack <repack folder>
```

- `compare` changes nothing. It writes `hair-compare.html`, with a picture of each old style next to its 7.7 version.
- `apply` takes style names too, such as `lf012`, or `lf` for all Elyos female styles. The last `apply` counts.
- `--new-bones` includes `lf001`. Its bones changed, and 4.8 has animations for the old ones. It looks right in game.
- `remove` puts the original models back and deletes the added textures.

To keep the old version of a style as an extra one in the character creator:

```
python3 client-mods/hair-refresh/aion-hair-refresh.py add-old df054 lf053 --repack <repack folder>
python3 client-mods/hair-refresh/aion-hair-refresh.py drop-old df054 --repack <repack folder>
```

Before `drop-old`, give characters who wear the extra style another one, or they have no hair model.

After a repack update, run `apply` again, then `add-old` without a style name. The extra styles keep their numbers.

## How it works

- 7.7's textures don't fit the 4.8 models, because the texture layout changed. So the tool always takes both.
- 7.7 keeps player files in `Objects/PC2`. Its models replace the entries in the `objects/pc` archives, and its textures
  are added as loose files in `objects/pc2`. Existing texture files are never overwritten.
- New model data goes at the end of an archive, and the old data stays in place, so `remove` can restore the archive.
- `add-old` gives the old model a free number from 127 downward and adds it to `createinfos_ncwest.xml` and
  `createinfos.xml`. It rebuilds those two archives without leftovers, because the launcher's `QuestPak` reader stops at
  duplicate entries.
- Records are kept in `Mods/HairTextures`.

## Known limits

- Only styles in the client's own archives change. The styles added by `HairStyles5x` stay as they are.
- The creator thumbnails still show the old look.
- `InstalledMods.json` isn't updated, so the launcher's Mods page doesn't list this mod.

## Checked

- On copies of the archives with twelve real styles: `apply`, an interrupted `apply` and `remove`. The archives matched
  the originals byte for byte afterwards.
- With the 0.98.30 creator lists: `add-old`, a simulated update, `drop-old`, and a strict read like `QuestPak`'s.
- In game on Linux: the 7.7 styles including `lf001`, and the launcher starts after `add-old`.
- Not run on Windows.
