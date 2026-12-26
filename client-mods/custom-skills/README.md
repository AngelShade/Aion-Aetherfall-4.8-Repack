# Custom Skills Forge (`client-mods/custom-skills`)

Build, port from Aion 2, validate, and deploy brand-new player skills (IDs `5000-6655`) end-to-end across server static data, class skill trees, client skill tables, official Aion 2 icons, animations, and custom CryEngine VFX — **without modifying any base skill, skill tree entry, item, or base VFX**.

## Reserved ID Ranges

- **Skill IDs**: `5000 - 6655` (native Player Class Skill Bucket 0 limit `< 0x1a00` in `Game.dll`)
- **Cooldown / Delay IDs**: `3000 - 4999`
- **Client Skill Learn IDs**: `5000 - 9999`
- **String IDs** (`nameId`, `desc`, item strings): `2900000 - 2999999` (20-ID aligned blocks per skill)
- **Skillbook Item IDs**: `169950000 - 169959999`
- **Stigma Item IDs**: `140900000 - 140999999`
- **Custom Effect IDs**: `155001 - 159999`

## Local Machine Tooling Config (Outside Git)

Store machine-specific paths and `uex.exe` profile pointers outside the repository in `%LOCALAPPDATA%\AionCustomSkills\local-paths.json` (never commit AES keys or local paths):

```json
{
  "uex_exe": "<path-to-uex.exe>",
  "uex_config": "<path-to-profiles.json>",
  "uex_profile": "aion2",
  "workspace_root": "<path-to-external-dev-workspace>",
  "client_dir": "<path-to-original-aion-4.8-client>",
  "server_deploy_dir": "<path-to-original-target-deploy-game-server>"
}
```

## Animation & Projectile Timing Rules

- **Real Aion 2 Animation Compiler (`anim_compiler.py`)**: Ports UE5 ACL-compressed `AnimMontage`/`AnimSequence` assets (exported via `uex` `export-anim` + `CUE4Parse-Natives.dll`) into verified Aion 4.8 CryEngine `.caf` animations (`NCAion\0\0` v`0x750`, `S = diag(1, -1, 1)` basis mapping + analytical rest-pose limb alignment + `GlobalRange` / bone CRC verification), registers `cfire_`/`xfire_`/`ccast_`/`xcast_` entries in `lf.cal`/`df.cal`/`lm.cal`/`dm.cal`, writes single-hitpoint markers into `Data/animationmarkers/animationmarkers.pak`, and generates isolated server `skills/custom_motion_times/custom_motion_times.xml` (imported alongside base `motion_times.xml` via `static_data.xml`).
- **Exotic Animation Stabilization & Multi-Source Hitpoints (`analyze_aion2_anim`)**: Combines official Aion 2 `_Sound.uasset` `*_Shot*_1P`/`*_Fire*_1P` cues, `AnimMontage` notifies, `_Fx.uasset` burst timing, and hand peak extension to set `hitpoint_time` automatically; eases non-returning dash/lunge horizontal drift back to origin over the final 25% of frames; trims oversized standing-idle recovery tails past `_Design.uasset`'s `EndureEnd`; validates acrobatic flips against the source UE5 spine pose; and records an `anim_audit` report on every imported package.
- **`ammo_fx_type`**: Defaults to `0` (straight flat trajectory toward target) instead of `1` (45-degree sky-lobbing arc). Pair straight projectiles with `hit_fx_attacker_oriented: 1`.
- **`motion.name` / `motion.client_name`**: Automatically resolves canonical casing in `client_skills.xml` (`A2DrillDart`, `ThroughShot`, `ChainATK1`, etc.) while keeping lowercase names in server `skill_templates.xml` (`a2drilldart`, `throughshot`, etc.).
- **Synchronized projectile release**: Avoid setting `"instant_skill": true` on projectile skills — `Skill.java` applies damage/DoTs at `t = 0 ms` when `instant_skill` is true, before bow release or arrow arrival, and `<instant_skill>1</instant_skill>` clips the client animation while moving.
- **Suffix verification**: `validate --verify-client` and `stage-client` verify that `fire_fx_suffix`, `ammo_fx_suffix`, `hit_fx_suffix`, `hit_fx_ex1_suffix`, and `cast_fx_suffix` exist verbatim (case-insensitive) in the donor `.fxc`.

## Aion 2 Skill Extraction & Porting

`aion2_source.py` connects to local Aion 2 PAKs via `uex.exe serve` to inspect Act/Design/Fx/Sound/Projectile/Hit assets, extract official `UTexture` skill icons directly to `packages/<slug>/icon.png`, sample peak-normalized icon accent colors, forensically classify `ATTACK` / `HEAL` / `BUFF` skills (including ground AoE, beam, heavy burst, and cast vs instant handling), select a distinct verified donor FXC from the 58-entry `CLASS_VFX_POOLS` (avoiding duplicate shapes within the same class), and allocate collision-free IDs automatically. Optional catalog overlays can be placed in `%LOCALAPPDATA%\AionCustomSkills\aion2_catalog_extra.json` or passed with `--catalog <file>`:

```bash
python client-mods/custom-skills/skill_forge.py aion2-list --class RANGER
python client-mods/custom-skills/skill_forge.py aion2-inspect --id 14050000
python client-mods/custom-skills/skill_forge.py aion2-extract-icon --id 14050000 --into drill_dart

# Zero-flag standalone import (auto-resolves from aion2_catalog.json + optional --catalog + local Aion 2 .uasset forensics)
python client-mods/custom-skills/skill_forge.py aion2-import --id 14060000
python client-mods/custom-skills/skill_forge.py aion2-import --ids 14100000,17100000,16040000

# One-command batch import across all 8 Aion 2 classes
python client-mods/custom-skills/skill_forge.py aion2-import --preset signature-8
```

## One-Command Validated Build & Original-Only Deploy

`deploy` runs package validation, donor FXC verification, server XML generation, normal Maven build (`tools/build-components.ps1 -Modules game-server`), full `XmlMerger` + `static_data.xsd` + JAXB `StaticData` verification, client PAK staging (skipping unchanged archives), CIM closed-process checks, atomic backup & copy to the original server and original client, automatic `Mods/GraphicsOverhaul` package/manifest sync, and `Install-GraphicsOverhaul.ps1 -VerifyOnly`:

```bash
python client-mods/custom-skills/skill_forge.py validate --verify-client
python client-mods/custom-skills/skill_forge.py deploy --build-only
python client-mods/custom-skills/skill_forge.py deploy --tag my-skill-20261121
```

## Low-Level Subcommands & Acquisition Modes

```bash
python client-mods/custom-skills/skill_forge.py list-motions --weapon bow
python client-mods/custom-skills/skill_forge.py inspect-fx fc_ra_explosionarrow
python client-mods/custom-skills/skill_forge.py build-server
python client-mods/custom-skills/skill_forge.py stage-client --output <external-stage-dir>
python client-mods/custom-skills/skill_forge.py install-client --stage <external-stage-dir> --backup-root <external-backups-dir>
python client-mods/custom-skills/skill_forge.py sync-graphics-overhaul --receipt <receipt.json> --backup-root <external-backups-dir>
python client-mods/custom-skills/skill_forge.py rollback-client --receipt <receipt.json>
```

- **Acquisition modes**: `"autolearn"`, `"skillbook"`, `"autolearn+skillbook"`, `"stigma"`.
- **Icon UV layout**: `dds_util.make_skill_icon_dds_pair` packs all custom skill icons (including extracted Aion 2 PNGs) into the top-left `40x40` (`0..39`) UV slot inside `64x64` A8R8G8B8 DDS with clamped borders and 4 cleared outer corners; `make_item_icon_dds_pair` produces `40x40`-in-`64x64` `{name}.dds` and full `64x64` `{name}_64.dds`.
