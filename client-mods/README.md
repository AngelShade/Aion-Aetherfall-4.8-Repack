# Client Mods Catalog (`client-mods/`)

> **Complete classified index of all 53 directories under `client-mods/`.**
> Before modifying any client mod, read [Client Runtime & Hook Atlas](../docs/architecture/CLIENT_RUNTIME_AND_HOOKS.md) and [Client Assets & Guards Matrix](../docs/architecture/CLIENT_ASSETS_AND_GUARDS.md).
> Kept in sync by `python tools/check-docs.py`.

---

## 1. Core Runtime, Shared Libraries & UI Architecture (5)

| Directory | Status | Role & Primary Entry Points | Runtime Targets |
| :--- | :--- | :--- | :--- |
| **`aetherfall-core`** | **Active Core** | Primary C++ native hook container (`aetherfall_core.cpp` + 35 `.h`) and modular Lua 5.1 HUD/options/unitframes/Aion 2 UI (`load_order.json`, 105 files). Build/install: `prepare.py` (`--dll-only`, `--update --plugin-only`, `--keymap-update`, `--season-pass-native-update`, `--wardrobe-update`, etc.) + `install.py`. See [ARCHITECTURE.md](aetherfall-core/ARCHITECTURE.md), [API.md](aetherfall-core/API.md). | `bin64/AetherfallCore.dll`, `Plugin/RelicCalc/RelicCalc.pak` (+ 5-file signing cohort), `L10N/enu/data/data.pak`, `Textures/UI/Aetherfall*` |
| **`aetherfall-ui`** | **Active Skin** *(HUD superseded by `aetherfall-core`)* | Switchable Aetherfall UI colour skin & layout preset (`build.py`, `install.py`, `recolor.py`). Historical `/aui` HUD plugin code lives here for reference; active Lua HUD lives in `aetherfall-core` ([ADR-0002](../docs/adr/ADR-0002-aetherfall-core-vs-aetherfall-ui-ownership.md)). | `Mods/AetherfallUI/`, `Textures/ui/ui.pak`, `Data/ui/game/game.pak`, `L10N/enu/data/data.pak` |
| **`native-icon-bridge`** | **Active Core Bridge** | Builds `AionIconBridge.dll` (`build_bridge.py`, `icon_bridge.cpp`, `wardrobe_*.h`, `season_pass_native_ui.h`), owns `web_endpoint.h` session metadata receiver, Awesomium hooks, Wardrobe 3D preview, native Season Pass WinHTTP/tooltip bridge, item-icon index (`prepare_index.py`), UI-art index (`prepare_ui_art.py --verify`), and offline web shells (`prepare_shells.py`). | `bin64/AionIconBridge.dll`, `bin64/AionIconBridge.index`, `bin64/AionUiArt.index`, `Game.dll` (`.aicons`) |
| **`launcher`** | **Active Core** | C# WPF `Aetherfall Launcher.exe` (`build.ps1`, 18 `.cs` files incl. in-process `StartupChecks.cs`): fast stamp-cached startup checks, GPU selector, mod toggles, locale pack composition (`Languages.cs`, `chs/`), AetherfallUI swapper, CustomQuests sync, CompanionArt index verify, multiclient support. | `Aetherfall Launcher.exe`, `Mods/Launcher/`, `Mods/Languages/`, `L10N/*`, `Textures/ui/ui.pak`, `bin64/AionUiArt.index` |
| **`shared`** | **Shared C++ Headers** | Cross-DLL C++ headers included by multiple native bridges: `web_endpoint.h` (session-bound server endpoint) and `mod_text_catalog.h` (localized native mod text). | Compiled into `AetherfallCore.dll`, `AionIconBridge.dll`, `AionSpeechBubbles.dll`, `AionRememberLogin.dll`, `AionLootRoll.dll` |

---

## 2. Dedicated Native DLL Bridges & System Hooks (8)

| Directory | Status | Role & Primary Entry Points | Runtime Targets |
| :--- | :--- | :--- | :--- |
| **`dxvk`** | **Active** | Global DXVK/Vulkan graphics profile, `AionGraphicsMenu.dll` (`graphics_menu.cpp`, `build_graphics_menu.py`), native cursor fix (`downloads/cursor-sources/`), and **Ownership Schema 2 verifier** (`client_ownership.py`, `ClientOwnership.cs`). | `bin64/d3d9.dll`, `bin64/AionGraphicsMenu.dll`, `bin64/Game.dll` (`.agfx` + `0x551c96`), `bin64/XRenderD3D9.dll` (`0x1202d7`), `DXVK/renderer.ini`, `Mods/GraphicsMenu/`, `Mods/Renderer/` |
| **`camera-fix`** | **Active** | Camera-fix cursor/mouse mode (`Install.ps1`, `camera_fix_mode.patch`, uses `dxvk/downloads/cursor-sources/aion_version.cpp` + `aion_camera_fix.cpp`). | `bin64/version.dll`, `bin64/mods.ini` |
| **`remember-login`** | **Active** | Remembered account/password (`WinCred`), Login Return fix, Launcher startup visibility gate (`startup_gate.h`), and in-process DX9 NVIDIA multithreading crash guard (`dx9_nv_guard.h`). | `bin64/AionRememberLogin.dll`, `bin64/Game.dll` (`.rlogin` + `.rreturn`) |
| **`speech-bubbles`** | **Active** | Shared speech bubble styles (`speech_bubbles.cpp`) + shared PE helper **`loader_permissions.py` (`writable_iats`)**. | `bin64/AionSpeechBubbles.dll`, `bin64/Game.dll` (`.asb`), `SpeechBubbles.ini`, `Textures/UI/asb_*` |
| **`market-shortcut`** | **Active** | Central Market HUD shortcut bridge (`market_shortcut.cpp`). | `bin64/AionMarketShortcut.dll`, `bin64/Game.dll` (`.mkt`), `L10N/enu/data/data.pak` |
| **`loot-roll`** | **Active** | Enhanced native `dlg_loot_roll` UI & voting (`loot_roll.cpp`). | `bin64/AionLootRoll.dll`, `bin64/Game.dll` (`.rreturn`), `Mods/LootRoll/` |
| **`free-flight`** | **Active** | Client free-flight setting installer (`Install-FreeFlight.ps1`). | `Mods/FreeFlight/`, `bin64/aion.bin` config |
| **`native-session-compat`** | **Active Compat** | Native session compatibility & signing-cohort helper (`prepare.py`). | Signing cohort & session compat records |

---

## 3. Feature Windows, Shortcuts, Warehouses & Menus (13)

| Directory | Status | Role & Primary Entry Points | Runtime Targets |
| :--- | :--- | :--- | :--- |
| **`transmog-menu`** | **Active Core Helper** | Service menu (Wardrobe, Broker, Cash Shop, Central Market), unified inventory (189/288), `WardrobeNative.lua` / `PrivateMenus.lua`, AND shared **`graphics_compat.py`** compatibility helper. | `Plugin/RelicCalc/RelicCalc.pak` (signing cohort), `L10N/enu/data/data.pak`, `Mods/GraphicsMenu` compatibility |
| **`expanded-warehouse`** | **Active Core Helper** | Expanded Character (360) & Account (540) warehouses + search controls; hosts the **shared PAK/binary-XML codec `codec.py`** imported across the repo. | `L10N/enu/data/data.pak`, `Data/ui/game/game.pak`, `Plugin/RelicCalc/RelicCalc.pak` |
| **`playerbots`** | **Active** | Player Companions client window, `playerbot_bar.h`, summon/recruitment assets (`Textures/ui/AetherfallSummon`), `PlayerBotBar.ini`. | `Plugin/RelicCalc/RelicCalc.pak`, `L10N/enu/data/data.pak`, `Mods/PlayerBotBar/`, `Textures/ui/AetherfallSummon/` |
| **`account-window`** | **Active** | Aetherfall Account & Fame window integration. | `Mods/AccountWindow/`, `Plugin/RelicCalc/RelicCalc.pak`, `L10N/enu/data/data.pak` |
| **`account-boons`** | **Active** | Aetherfall Boons UI inside Profile > Account (`install.py`). | `Mods/AetherfallBoons/`, `L10N/enu/data/data.pak` |
| **`broker-swap`** | **Active** | Broker / Central Market swap integration. | `Plugin/RelicCalc/RelicCalc.pak`, `AionIconBridge.dll` / `AetherfallCore.dll` config |
| **`loot-codex`** | **Active** | Native Codex UI assets, map integration, and artwork (`Textures/UI/AetherfallCodex`). | `L10N/enu/data/data.pak`, `Data/ui/game/game.pak`, `Textures/UI/AetherfallCodex/` |
| **`season-pass`** | **Active** | 100% native Aetherfall Christmas Season Pass (*Solorius Starlight*) XML/Lua UI (`SeasonPass.xml`, `SeasonPassTheme.lua`, `SeasonPassNative.lua`), 74 POT `.dds` builder (`build_christmas_art.py`), and offline reward/layout verifiers. | `Plugin/RelicCalc/RelicCalc.pak`, `Textures/UI/AetherfallSeasonPass/*.dds` |
| **`enhancement`** | **Active** | Compact floating sculpted Enhancement Altar (`PrivateEnhance`, `780×585`, movable, borderless, non-fullscreen): `build_enhance_art.py` (55 POT DDS incl. multi-frame success/fail/ward/charge VFX), `generate_xml.py` (`Enhance.xml`), and `EnhanceNative.lua` (Enchant, Temper, Manastone, Amplify, Retune mode cycling, Supplements, live Rates table, Blessing Stacks, Guarantee bar, Empyrean Ward, `?sig=1` auto-sync), driven by `enhance_native_ui.h` in `AionIconBridge.dll`. | `Plugin/RelicCalc/RelicCalc.pak`, `Textures/UI/AetherfallEnhance/*.dds`, `bin64/AionIconBridge.dll` |
| **`service-shortcuts`** | **Active** | Player Companions, Choose Your Journey, Wardrobe & Codex HUD shortcuts (`verify_native.py`, artwork). | `L10N/enu/data/data.pak`, `Plugin/RelicCalc/RelicCalc.pak`, `Textures/UI/` |
| **`stigma-profile`** | **Active** | Stigma build controls inside the Profile window. | `Mods/StigmaProfile/`, `L10N/enu/data/data.pak`, `Plugin/RelicCalc/RelicCalc.pak` |
| **`login-branding`** | **Active** | Aetherfall login screen branding & subtitle artwork (`assets/aetherfall-subtitle.png`). | `Textures/ui/Aetherfall*`, `L10N/enu/data/data.pak`, `Plugin/RelicCalc/RelicCalc.pak` |
| **`market-performance`** | **Reference / Tuning** | Cash Shop and Central Market browser performance analysis & notes (`BROWSE.md`, `QUANTITY.md`, `WEB_SESSION.md`). | `AionIconBridge.dll` / server web media tuning |
| **`hotspot-timing`** | **Active** | Statue / hotspot teleport progress bar timing alignment. | `L10N/enu/data/data.pak`, signing cohort |

---

## 4. Client Data, Quests, Skills, Items & NPC Restoration PAKs (16)

| Directory | Status | Role & Primary Entry Points | Runtime Targets |
| :--- | :--- | :--- | :--- |
| **`classic-maps`** | **Active** | Restores 4.7.5 Sarpan, Tiamaranta, Tiamaranta's Eye, Katalam, Danaria, and unified Idian Depths (+ 6 solo campaign quest instances) in `WorldId.xml`, composite Balaurea World Map & minimap UI, and 90 flight paths (`prepare_classic_maps.py`). | `Data/world/World.pak`, `Textures/ui/ui.pak`, `Data/ui/ui.pak`, `Data/ui/game/game.pak`, `Data/FlightPath/FlightPath.pak`, `bin64/AionUiArt.index` |
| **`custom-quests`** | **Active** | Client-side custom quest pipeline (`writing-on-wall/`, *The Unbroken Field*, etc.) consumed by Launcher `--custom-quests-sync`. | `Mods/CustomQuests/`, `L10N/enu/data/data.pak` |
| **`custom-skills`** | **Active** | Custom Skills Forge (Aion 2 skill IDs `5000..6655`, client XML/strings/icons). | `L10N/enu/data/data.pak`, `bin64/AionIconBridge.index` |
| **`boss-classification`** | **Active** | Lannok & Triroan boss rank/classification client data (`install.py`). | Client NPC data PAKs |
| **`bundle-opening`** | **Active** | Removes client-side reuse cooldown on decomposable bundles. | `L10N/enu/data/data.pak`, signing cohort |
| **`consumable-stacking`** | **Active** | Raises client consumable stack limits to match server. | Client item PAKs + `bin64/AionIconBridge.index` |
| **`dynamic-events-loot`** | **Active** | Client item/string/UI definitions for Dynamic Events chests & rewards. | `L10N/enu/data/data.pak`, `Mods/CustomQuests/` |
| **`legacy-eltnen`** | **Active** | Client data supporting restored legacy Eltnen campaign quests. | Client quest/string PAKs |
| **`npc-restoration`** | **Active** | Protectorate merchants and Ceramium exchange client NPC strings/dialogs. | `L10N/enu/data/data.pak` |
| **`protectors-hall-statue`** | **Active** | Protectors Hall teleport statue client strings & data (`prepare.py`, `statue.json`). | `L10N/enu/data/data.pak` |
| **`quest-descriptions`** | **Active** | Restored/fixed quest journal description strings. | `L10N/enu/data/data.pak` |
| **`quest-red-journal`** | **Active** | *The Unfinished Entry* (quest 3999) custom quest pack. | `Mods/CustomQuests/`, `L10N/enu/data/data.pak` |
| **`quest-rewards`** | **Active** | Quest reward preview/string adjustments. | Client quest data PAKs |
| **`quest-zirius`** | **Active** | *Cursed Zirius* (quest 3057) client quest data. | Client quest data PAKs |
| **`skill-string-fixes`** | **Active** | Client skill description/string corrections. | `L10N/enu/data/data.pak` |
| **`terath-dredgion-quests`** | **Active** | Aligns `maxlevel_permitted` (`60 -> 65`) for active Terath Dredgion quests `30600-30604` & `30610-30614` (`prepare.py`, `--verify-only`) using shared `codec.py`. | `Data/Quest/Quest.pak` |

---

## 5. Visual Overhauls, Textures & Character Art (7)

| Directory | Status | Role & Primary Entry Points | Runtime Targets |
| :--- | :--- | :--- | :--- |
| **`ui-themes`** | **Active Optional** | Moonielite's three Full HUD colour themes (PR #9); `prepare.py` generates a guarded, additive stage from the current themed interface, preserving all stock themes and player selections. `aion-ui-theme.py` is the exact donor source. | `Mods/AetherfallUI/`, `Textures/ui/ui.pak`, `bin64/AionUiArt.index`; launcher swatches and existing interface switcher |
| **`armor-clipping-fixes`** | **Active** | CryEngine 1 (`.cgf`) geometry & bone-weight clipping fixes for female Courageous Greaves (`PL_V001_Leg`) and `[Event] Dynasty Heavy Armor` (`CL_Cash_L2HeavyArmor01_body`) across `LOD0`–`LOD2` (`cgf_repair.py`, `prepare.py`, `install.py`). | `objects/pc/{lf,df}/mesh/Mesh_Meshes_{028,030}.pak`, `Mods/ArmorClippingFixes/` |
| **`login-sky`** | **Active Optional** | Moonie PR #10 on Classic v8 via `prepare.py`. Use `--cloud-only` for the blue sky with moving 1.x clouds or `--classic` for the purple 1.x sky. | `Levels/login_classic/Level.pak`, `Data/skybox/xml/login_classic.xml`, `Data/skybox/login_classic/*.dds` |
| **`visual-overhaul`** | **Active Optional** | Global visual & ReShade post-FX packages (`build_global_package.py`, `InstallGlobal.ps1`, `RestoreGlobal.ps1`, `VerifyGlobal.ps1`). | `Mods/GraphicsOverhaul/`, `Mods/VisualOverhaul/`, `Levels/`, `effects/`, `DXVK/` |
| **`texture-upscale`** | **Active Optional** | Optional 2x HD world texture pack builder & switcher (offered via Hub **Mods & tools**). | `Mods/TextureUpscale/`, `Mods/GraphicsOverhaul/` |
| **`realistic-skin`** | **In Progress** | Character skin/face/hair/armour overhaul (**read `project-notes/realistic-skin-handoff.md` before touching!**). | `Mods/RealisticSkin/` |
| **`weapon-plus-fx`** | **Active** | Additive 7-tier +X weapon VFX (`af_plus.prt`, `af_plus.fxm`, 3 blade-length flowing CGFs, 29 procedural DDS textures, `generate_textures.py`, `generate_helix_cgfs.py`, `build_fx.py`, `verify_fx.py`): escalates `+3..+20+` with `BLEND_ALPHA` obsidian whole-weapon dark aura sheath, tight flowing energy/lightning coils, and `AionMaterial_Warp` refraction without modifying stock emitters. | `effects/effects_Meshes.pak`, `effects/effects_Textures.pak`, `effects/effects_Animations.pak` |

---

## 6. Binary Research & Diagnostics (4)

| Directory | Status | Role & Primary Entry Points | Runtime Targets |
| :--- | :--- | :--- | :--- |
| **`game-dll-research`** | **Active Reference Tooling** | Ghidra + Python recovery pipeline (`build_code_map.py`, `analyze.py`, `query.py`, `CODE_MAP.md`) generating the external `GameDll-map-20261027` code map (never modifies the live client). | External `reconstruction/GameDll-map-*` |
| **`diagnostics`** | **Active Tooling** | Client inventory generator (`inventory_mods.py`) producing `Mods/InstalledMods.json` and `docs/INSTALLED_MODS.json`. | `Mods/InstalledMods.json`, `docs/INSTALLED_MODS.json` |
| **`browser-flash`** | **Diagnostic / Research** | Passive Awesomium frame probe (`frame_probe.cpp` -> `AionBrowserProbe.dll`) used to investigate browser page flash. | Diagnostic only (not shipped by default) |
| **`browser-replacement`** | **Research / Audit** | Audit scripts (`audit.py`) evaluating browser engine replacement constraints for Awesomium 4.8 NA. | Research only |
