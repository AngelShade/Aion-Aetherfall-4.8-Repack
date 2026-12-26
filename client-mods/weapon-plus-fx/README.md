# Aetherfall Weapon +X FX (`client-mods/weapon-plus-fx/`)

100% additive **v19 drawn-only smooth fade-in/out exact `v15` full-volume dark aura sheath (`slot 0x45`) & void smoke billboards (`slots 0x46..0x4a`, `AetherfallCore.dll 1.3.101`), uninterrupted continuous `BLEND_ALPHA` tight handle-to-tip flowing coils (`slot 0x44`), seamless periodic DDS textures, gap-free warps & tip crackle, zero stray `.rift`/sideways spikes & monotonic `+3..+20+`** CryEngine particle, CGF mesh, shader (`.fxm`), and texture (`.dds`) assets layered **on top** of stock `sys_weapon.enhance.*` glows and socketed Godstones.

Zero stock `.prt`, `.fxm`, `.cgf`, or `.dds` entries are modified or removed.

## v19 / v18 / v17 / v15 / v14 / v13 / v12 Root-Cause Fixes (Proven in `Cry3DEngine.dll`, `XRenderD3D9.dll`, `CGRCAionMaterial_Flow.crycg` & `AionMaterial_Flow.csi`)

Loaded automatically on first `Game.dll + 0x20a380(I3DEngine*, name)` call via `I3DEngine::vtbl[0x1e8]("Effects\\prt", "af_plus")` (material lookup `Effects\mat\af_plus.fxm`), with an additive `af_plus` bucket (`131` records, `23` FXMs, `46` root emitters: `7 tier + 7 mid + 7 tip + 7 helix + 4 dark + 4 dark_out + 3 void_base + 4 void_mid + 3 void_tip`) registered in `prt/namelist_prt.index`.

- **v19 drawn-only `af_void_smoke.dds` (`slots 0x46..0x4a`, `AetherfallCore.dll 1.3.101`):** `v18` cleared all sharp diagonal dark sheath slices across the torso/bra/stomach/thighs in Character Select (`dark_fade=drawn:0,p:0,in:0,out:0,clr:0`), leaving only the soft black haze on neck/shoulder/waist/pedestal from `af_void_smoke.dds` (`*.void`/`*.void_hint`). `v19` moves all `af_void_smoke.dds` children out of `tier`/`mid`/`tip` into drawn-only groups at their exact `v15` anchors, sizes, spread, speed, count, and alpha (`af_plus.void_base.t{12,15,20}` on `slot 0x46`, `af_plus.void_mid.t{09,12,15,20}` on `slots 0x47..0x49`, `af_plus.void_tip.t{12,15,20}` on `slot 0x4a`). Sheathed weapons (Character Select, town/peace stance) show **0%** dark sheath AND **0%** void smoke; drawn weapons restore **100%** of `v15`. Updates `effects_Meshes.pak` and `bin64/AetherfallCore.dll` (`effects_Animations.pak` & `effects_Textures.pak` unchanged).

- **v18 smooth draw/sheathe dark sheath (replaces `v17` global cull hooks):** `af_dark_sheath.cgf` is restored to **100% exact `v15`** double-sided `3584` faces (`r_mid=13.8/20.8 cm`, `Y[+8,-108]`), moved out of `slot 0x44` (`af_plus.helix.t*`, now pure `stream` + `bolt` shown both sheathed & drawn) into dedicated `slot 0x45` pairs (`+9/+12/+15/+20`): `af_plus.dark.t{09,12,15,20}` (`life=40.02 s`, spline `0 -> full` at `t=0.015` = `0.60 s`, then flat hold) and `af_plus.dark_out.t{09,12,15,20}` (`life=0.60 s`, `count=0.025`, spline `full -> 0.45*full -> 0`). `AetherfallCore.dll 1.3.100` drives `slot 0x45` from `PlayerChar+0x2d8` (`1|7` Combat/Flying Combat, verified `Game.dll 0x1b5db`), retiring the `Cry3DEngine`/`XRenderD3D9` global cull hooks. Sheathed weapons (Character Select, town/peace stance) show **0%** dark sheath (zero torso bleed-through); drawn weapons smoothly ramp up to full `v15` 360-degree dark aura and smoothly fade out over `0.60 s` when sheathed (`700 ms` clean detach). Updates `effects_Meshes.pak`, `effects_Animations.pak`, and `bin64/AetherfallCore.dll` (`effects_Textures.pak` unchanged).

- **v15 uninterrupted playloop fix:**
  1. **Donor `255 -> 11 -> 255` half-life alpha dip (`Cry3DEngine.dll 0x5e67e..0x5e718` & `0x7b580..0x7b685`):** `_clone_prt(d_helix)` inherited `sys_weapon.enhance.awakening10`'s (`sw[689]`) 8-key `Vec3` spline at `prt+0x44c..0x4ab` (time keys `0x4ac..0x4cb = (0.0, 0.5, 1.0)`) set to `255 -> 11 -> 255`. `Cry3DEngine` multiplies `.x` by `1/255` and writes it directly into `MaterialFxAlpha`, fading all 16 flow meshes down to `4.3%` opacity at half-life regardless of `0x3bc / 0x3cc` (`sc_a == ec_a`). `v15` locks both `0x3ac` (`case 3`) and `0x44c/0x458/0x464` (`case 9`) to constant per-tier `alpha`, and matches stock `env_portal.portal.center4` (`count = 0.025`, `life = 40.02 s` — 1 uninterrupted GPU-scrolled copy from frame 0, half the fill-rate, zero `1->2` ramp-up or `2->3` blip every second; `XRenderD3D9 0x23d890` `Comp 'time 1'` confirmed unwrapped global frame time `[renderer+0x570]*param`, `Cry3DEngine 0x1e3b39` `e_particles_lod` default `1.0f`).
  2. **Warp & tip crackle gaps:** switched all 17 `.warp` emitters to stock `env_portal.portal.warp1` (`count = 0.10`, `life = 10.05 s`, constant alpha, eliminating `-0.650..-0.016 s` dead gaps and `1.0x -> 0.45x` fade snaps) and raised `tip{09..20}.ps_crackle` to `count = 3.2..4.4`, `life = (0.34, 0.46..0.48)` (`life_min >= sp_q1`).
  3. **Seamless periodic DDS textures (`generate_helix_cgfs.py`):** replaced `af_bolt_t*`'s `sin(pi * i / n_seg)` pinch with pure integer-harmonic periodic Fourier waves, tiled `af_dark_t*` and `af_bolt_t*` `3x` vertically before `GaussianBlur` to eliminate Pillow's edge-clamp seam, and smoothed row-alpha modulation (`af_stream_t*` `ratio = 1.03..1.10`, `af_dark_t*` `1.16..1.40`). `verify_fx.py` enforces flat `case 3`/`case 9` splines, `40.02 s` flow meshes, `10.05 s` warps, gap-free `ps_crackle`, and `seam_max <= int_p95` across all 16 flow DDSs. Updates `effects_Meshes.pak` and `effects_Textures.pak` (`effects_Animations.pak` unchanged).
- **v14 ~1 s blink / dead-gap fix (superseded by v15):** `CryAnimation.dll 0x18886d` and `Cry3DEngine.dll 0x515f5 / 0x592c0 / 0x5eb80` compute `spawnPeriod` from `(1.0 / count) / max(0.01, q) * [params+0x28]` (`prt+0x268 = 1.0f`), **NOT** `emit_cycle` (`prt+0x26c`). `v13`'s `life = 0.632..0.918 s` left `266..368 ms` dead gaps every `1.000 s`; `v14` moved to `life = 2.02 s` (`count = 1.0`), still revealing `sw[689]`'s `255 -> 11 -> 255` spline dip fixed in `v15`.
- **v13 stray purple twig fix:** Removed all 6 floating `af_rift_crack.dds` billboard emitters (`af_plus.{t12,t15,t20}.rift` at the hilt and `af_plus.{tip12,tip15,tip20}.rift` past the tip), added `.rift` to `verify_fx.py`'s banned emitters list, and shifted that budget into richer billowing obsidian `af_void_smoke.dds` (`+12..+20+`, preserving strict monotonicity). `af_rift_crack.dds` stays unused in `effects_Textures.pak` so only `effects_Meshes.pak` changes.

- **Why v11 blew out white:** `AionMaterial_Flow` does **not** multiply output RGB by `Ambient.rgb` (only `Ambient.a` multiplies alpha). Cloning `sys_weapon.enhance.flow20` inherited `+0x0cc = 0x400` (`%TYPE_NODRAWDIFFUSE`) and paired it with `flow_decalalpha = 2.8..7.4`, `bl = 2` (`BLEND_ADDITIVE`), and untinted white textures (`s_tex` in all 3 slots).
- **v12 `AionMaterial_Flow` contract (`mat/af_plus.fxm`, enforced by `verify_fx.py`):**
  - `bl = 0` (`BLEND_ALPHA` = `SRC_ALPHA, ONE_MINUS_SRC_ALPHA`, matching `AionMaterial_Flow.csi` and stock `awakening10`).
  - `+0x0c0..0x0cc = (0x80, 1, 1, 0x000)`: clears `0x001` normalmap, `0x200` `UseAge` reset, `0x400` `NoDrawDiffuse`, and `0x800` `UseDiffuseMask`.
  - `$MaterialMap` (`0x22E`, `FlowMap`) = `effects\v3\mat\mat_mask_black.dds` and `$Custom2` (`0x303`, `MaskMap`) = `effects\v3\mat\mat_mask_black.dds` so output is exact `tex2D($Diffuse, uv - time * (u, v)) * Flow_DecalAlpha` (`0.92..1.36`, zero additive double-layer or HDR white blowout).
  - Pre-tinted seamless POT `A8R8G8B8` DDS textures (`29` total under `custom/af_wpfx/`: `13` particle/warp + `4` obsidian dark sheaths + `7` plasma streams + `5` lightning coils). Positive `Diffuse_SpeedY` scrolls nonstop **hilt -> tip**.
- **3 blade-length double-sided CryTek `0x750 / 0x744` CGFs (`slot 0x44` @ `FX_Trail_End`, scaled by `span_m`, `generate_helix_cgfs.py`):**
  - `af_dark_sheath.cgf` (`Y = [+8, -108] cm`, `r_mid = 13.8/20.8 cm`, `3584` double-sided faces, `slot 0x45`): exact `v15` counter-spiraling curved ribbons wrapping the entire blade volume (**smoothly fades in on draw, fades out on sheathe via `AetherfallCore.dll 1.3.100`**).
  - `af_helix_double.cgf` (`Y = [0, -100] cm`): tight blade-hugging twin energy spiral + two gently twisted straight edge streams (matches Aion's Power Shard handle-to-tip flow).
  - `af_helix_bolt.cgf` (`Y = [0, -100] cm`): 3 tight continuous braided lightning coils with minimal meander (**zero sideways spikes**).
- **Sideways-spike cleanup (`tier` / `mid` / `tip`):** removed all `cut_cw`/`cut_ccw` and `mid`/`tier` `ps_bolt` billboard spikes plus `mid` `rift_crack` bursts (enforced by `verify_fx.py`). Kept calm outward `af_void_smoke.dds` (`bl = 0`, denser pitch-black ink wisps, `A = 0..230`) on `+12/+15/+20+`, restrained Power Shard `ps_crackle` (`sb[3]`, `rot = 0`) exclusively at the **tip** (`+9..+20+`), subtle `af_eclipse_core.dds` at hilt & tip on `+20+`, and symmetric `mat_warpcyl01.cgf` `AionMaterial_Warp` refraction (`4.0 -> 62.0`).
- **Zero weapon-shaped or oversized CGFs:** `verify_fx.py` strictly bans `sword_c.cgf`, `wi_windspear_in.cgf`, `WeaponDragonFX.cgf`, `WeaponDragonBowFX.cgf`, `sadha_warpdome4.cgf`, `weapon_warp1.cgf`, and `mat_shield01.cgf`, plus leaked `c140`/`c1c0` extras.

| Tier | Plus | Hilt / Spine / Tip Particles | Dark Sheath (`af_dark_sheath`, `life=40.02s`) | Stream (`af_helix_double`, `life=40.02s`) | Coil (`af_helix_bolt`, `life=40.02s`) | Warp Bump |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| 1 | `+3..+4` | Mist Glint (subtle glint + ice motes) | — | `0.92` / `v=0.42` / `a=115` | — | `4.0` |
| 2 | `+5..+6` | Aether Gale (emerald ribbon + star sparks) | — | `0.96` / `v=0.58` / `a=138` | — | `8.0` |
| 3 | `+7..+8` | Emberforge (ember flames + sparks) | — | `1.00` / `v=0.78` / `a=160` | `1.02` / `v=1.15` / `a=132` | `13.0` |
| 4 | `+9..+11` | Glacial Sovereign (void hint + frost shards + tip crackle) | `0.92` / `v=0.38` / `a=120` | `1.04` / `v=1.00` / `a=180` | `1.06` / `v=1.45` / `a=162` | `19.0` |
| 5 | `+12..+14` | Abyssal Eclipse (outward obsidian smoke + tip crackle) | `1.00` / `v=0.52` / `a=178` | `1.08` / `v=1.25` / `a=200` | `1.10` / `v=1.80` / `a=192` | `30.0` |
| 6 | `+15..+19` | Stormcaller (wider obsidian smoke + cyan tip crackle) | `1.09` / `v=0.68` / `a=214` | `1.13` / `v=1.55` / `a=220` | `1.15` / `v=2.25` / `a=220` | `44.0` |
| 7 | `+20+` | Celestial Rupture (eclipse core + roaring obsidian smoke + gold-violet tip crackle) | `1.20` / `v=0.88` / `a=245` | `1.18` / `v=1.95` / `a=242` | `1.22` / `v=2.80` / `a=244` | `62.0` |

## Emitter Roots (`46` total)

- `af_plus.tier.t03..t20` (`slot 0x0c` @ `FX_Trail_End`, fallback `FX_enhance_0`)
- `af_plus.mid.t03..t20` (`slots 0x41..0x43` @ `__af_sp_25/33/50/67/75`)
- `af_plus.tip.t03..t20` (`slot 0x0b` @ `FX_Trail_Front`, `span_m >= 0.20 m`)
- `af_plus.helix.t03..t20` (`slot 0x44` @ `FX_Trail_End`, scaled by `span_m` — `stream` + `bolt`, always active)
- `af_plus.dark.t09..t20` / `af_plus.dark_out.t09..t20` (`slot 0x45` @ `FX_Trail_End`, scaled by `span_m` — smooth `0.60 s` draw fade-in & sheathe fade-out)
- `af_plus.void_base.t12..t20` (`slot 0x46` @ `FX_Trail_End`), `af_plus.void_mid.t09..t20` (`slots 0x47..0x49` @ `__af_sp_*`), `af_plus.void_tip.t12..t20` (`slot 0x4a` @ `FX_Trail_Front`) — drawn-only exact `v15` `af_void_smoke.dds` billboards

## Reverse-Engineered Binary Format Notes

- **`.prt` (`CRY\x02`)**: 15-byte header `b"CRY" + <III(2, 1856, count)` + `count * 2235` byte records (`0x2C4..0x2CF` = `(0,0,0)` spawn-delay floats; `0x814` blend enum `0`=alpha, `2`=additive, `7`=premul; `0x8AA`=1; `0x8B3`=parent index).
- **`.fxm` (`EFM\xff\x02`)**: 9-byte header + `count * 1936` byte records (`0x0C0..0x0CC` shader flag mask, `0x159` `$Diffuse`, `0x22E` `$MaterialMap`/`FlowMap`, `0x303` `$Custom2`/`MaskMap`, `0x70C` float params).

## Optional Runtime Config (`Mods/AetherfallUI/weapon-plus-fx.cfg`)

Supports `0`/`1`, `enabled=0/1`, `mat=0/1`, `spine=0/1` (all default `1`).

## Usage

```powershell
python client-mods/weapon-plus-fx/generate_textures.py
python client-mods/weapon-plus-fx/generate_helix_cgfs.py
python client-mods/weapon-plus-fx/build_fx.py
python client-mods/weapon-plus-fx/verify_fx.py
python client-mods/weapon-plus-fx/build_fx.py --install
```
