# Classic login sky

Fixes the sky of the classic (1.x) login scene added in 0.98.28, which showed a plain blue sky with hardly any clouds.

## What was wrong

1. In `Levels/login_classic/Level.pak`, `mission_mission0.xml`, the zones `TZ_Login_Light` and `TZ_Login_Dark` in
   `TimeofDayEnvSystem` have empty `cloud2d` and `cloud3d` fields. The older `TimeEnvSystem` block still names
   `login_classic.Weather.Login` for both.
2. The 4.8 client's `login_clouds.dds` is fully transparent.
3. `Weather.Login` uses `lf1daylight_12`, `_34` and `_5.dds`. The 4.8 versions are plain blue. The 1.x versions have the
   purple and pink sky and the distant tower with its beam of light.

## Use

Python 3 only, no other packages. Close the game and the launcher first.

```
python3 client-mods/login-sky/aion-login-sky.py apply --classic <folder> --repack <repack folder>
python3 client-mods/login-sky/aion-login-sky.py status --repack <repack folder>
python3 client-mods/login-sky/aion-login-sky.py remove --repack <repack folder>
```

`<folder>` is a 1.x client, or a folder with these two files from its `Data/skybox`: `lf1_daylight.pak` and `login.pak`.
They are game files, so they aren't included here. Without `--classic`, the 4.8 sky stays and the script draws its own
clouds. Run `apply` again after a repack update. `remove` puts the original files back.

## How it works

- `apply` fills in the cloud fields, sets `Render_SkyCloud` as the 4.8 login scene does, and points `Weather.Login` at
  new files in `Data/skybox/login_classic/`. The stock sky files, which other maps use, don't change.
- The originals and `state.json` are kept in `Mods/LoginSky/`.

## Checked

With the 0.98.28 files: apply, changing options, an update in between, and remove, which left every file as it was.
Tested in game with the 1.x sky files: the clouds, the purple sky and the tower's light show.

## Known limits

- With bloom on, the sun and the clouds are washed out. With bloom off they look like the original.
- The floating fortress is still darker than in the original.
- `--flare` sets the 1.x sun flare, but showed no pink sun glow in a game test. It is off by default.
