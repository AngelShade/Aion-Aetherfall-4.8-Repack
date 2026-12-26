# System Overview & Full Ecosystem Architecture

> **arc42 Sections 1–4, 7, 10–12 | C4 Levels 1 & 2.**
> High-level blueprint of the entire Aion Aetherfall 4.8 project: what exists, how every container connects, hard technical/operational constraints, deployment destinations, known risks, and project glossary.

---

## 1. Introduction & Goals (arc42 §1)

**Aion Aetherfall 4.8** is a solo- and small-group-friendly Aion 4.8 NA private-server & modded-client distribution built on the Java 25 Beyond Aion 4.8 emulator, extended with:
- **Party Companions & World Playerbots** (owned alts + generated world population with SQL persistence, questing, crafting, dungeons, legions, road merchants, wardens, and dynamic events).
- **Modernized Native 4.8 Client** (modular Lua 5.1 `aetherfall-core` HUD/options/unitframes, native `AetherfallCore.dll` QoL hooks, DXVK/Vulkan graphics menu, native Wardrobe 3D preview, Aetherfall Launcher with live locale & theme switching, and authenticated in-game web windows).
- **Turnkey Windows Distribution** (Aetherfall Setup & Server Control Hub, cumulative chunked patching from base `0.98.14` [legacy `0.86` kept locally for rollback & `v0.98.23`], optional HD textures & language packs, standalone Laravel website, and Discord release/community automation).

### Top Architectural Quality Goals
1. **Chain Integrity & Zero Silent Regression:** Changing one client mod, PAK, DLL, or server service must never silently break another mod's hash guard, signature cohort, icon index, or packet/HTTP contract.
2. **Native-First Player UX:** All normal gameplay uses in-game native windows, labeled buttons, and native `Options -> Key Mapping`; slash/dot commands stay optional shortcuts.
3. **Strict Destination Isolation:** Source, Original Dev, Maintained Repack, Installed Test Copy, Prepared Patch, and Public Release are separate environments with explicit promotion gates and rollback backups.
4. **Offline Verifiability:** Because the owner handles final in-game acceptance, every code or binary change must be backed by deterministic offline checks (compilation, XSD/JAXB, byte-guard verification, hash readback, contract checks) while explicitly stating what remains unproven until live play.

---

## 2. Architectural Constraints (arc42 §2)

| Constraint | Concrete Technical Reality |
| :--- | :--- |
| **Closed-source protected native client** | `bin64/Game.dll` is a 64-bit PE32+ binary (image base `0x10000000`) with Themida sections (`edvvzuuy`, `isizrpai`) and **zero spare PE section headers remaining** (all 11 slots used). New hooks belong in `AetherfallCore.dll` via byte-guarded runtime relays or Win32 `SetWindowSubclass`, not new `Game.dll` sections. |
| **Native PAK signing cohort** | `Game.dll` verifies RSA/SHA-1 signatures on plugin/core PAKs using `Addon.key` (`Plugin/RelicCalc/RelicCalc.pak.sig`, `bin32/bin32.pak.sig`, `Data/func_pet/func_pet.pak.sig`). All cohort members must stay signed by the same `Addon.key`; `Pub.key` is never replaced. |
| **Single-threaded GameServer NIO invariant** | `GameServer.initNioServer()` hard-fails if `gameserver.network.nio.threads > 1` (`GameServer` gameplay state is not multi-NIO-thread safe). Blocking web/DB UI traffic runs on a separate 8-thread `"WebUI-HTTP"` daemon pool. |
| **5 isolated server script contexts** | `game-server/data/handlers/` compiles into 5 isolated classpaths (`ai`, `instance`, `quest`, `zone`, and combined `commands`). Scripts in one context cannot import classes from another; shared contracts belong in `game-server` core JAR. |
| **Runtime platform & toolchain** | 64-bit Windows; **JDK 25**, **Maven**, **Python 3**, **MSVC (`cl.exe`)** for native C++ DLLs, **.NET/C#** for Launcher & Aetherfall Hub, **MariaDB** (local dev + portable repack port `33306`), **PHP/Laravel/Vite** for standalone Website, **Node.js** for Discord bot. |
| **Original dev live process & safety rules** | Standing authorization (`AGENTS.md`, updated 26 December 2026) covers starting/booting (showing `GameServer`'s normal console window), stopping, restarting, backing up, and installing into the original dev servers/client, plus attaching non-destructive diagnostic probes and running external automated gameplay / bot-vs-bot verification fixtures. Attempt graceful shutdown first (`CTRL_C_EVENT` for servers; `CloseMainWindow` for `aion.bin`, force-stop if stuck on quit prompt; force-terminate servers only if proven deadlocked/unresponsive) and verify closure via full Windows CIM process enumeration before replacing binaries. Keep temporary harnesses external, preserve player accounts/characters/DB/credentials, and keep `Game.dll`/`Pub.key`/repacks untouched. |

---

## 3. System Context & Container Topology (arc42 §3 & §7 | C4 L1–L2)

```mermaid
flowchart TB
    Player["Player (Windows x64)"]
    Owner["Project Owner / Maintainer"]

    subgraph DevSource["1. Maintained Source Repository (<REPO_ROOT>, branch 4.8)"]
        JavaSrc["Server Modules: commons + login-server + chat-server + game-server"]
        ClientSrc["client-mods/ (47 feature & native hook modules)"]
        ToolsSrc["tools/ (build, verification, navmesh, distribution, Hub GUI, website)"]
        WebSrc["website/ (Laravel/Filament standalone portal)"]
    end

    subgraph Runtime["2. Runtime Installations (Original Dev OR Portable Repack)"]
        Hub["Aetherfall Hub.exe (WPF Setup, Server Control, Mods Config)"]
        Launcher["Aetherfall Launcher.exe (C# Theme/Locale/Quest/GPU prep)"]
        Client["aion.bin + Game.dll + 10 Mod/Proxy DLLs + PAKs + Awesomium WebKit"]
        LS["LoginServer (Auth + Account DB)"]
        GS["GameServer (World + Handlers + Playerbots + Embedded HTTP :8091 + Status HTTP)"]
        CS["ChatServer (Channels + ChatLog)"]
        DB[("MariaDB: aion_ls + aion_gs + aion_cs")]
    end

    subgraph External["3. External Dev Workspace & Public Channels"]
        ExtWS["<AION_DEV_ROOT> (staging, archives, builds, diagnostics, reconstruction, references)"]
        Site["Standalone Aetherfall Website (PHP + SQLite CMS + MariaDB adapter)"]
        GH["GitHub Releases + MEGA/GDrive/Torrent + latest-update.json"]
        Disc["Aetherfall Discord Bot (Node.js: #changelog, #whats-cooking, trackers)"]
    end

    Owner --> DevSource
    DevSource -->|"build-components.ps1 / prepare.py / build-setup.ps1"| ExtWS
    ExtWS -->|"Backed-up affected-file copy + hash readback"| Runtime
    Player --> Hub
    Hub -->|"Starts/stops & edits aetherfall-mods.properties"| GS
    Hub -->|"Launches"| Launcher
    Launcher -->|"Composes L10N, AetherfallUI, CustomQuests, AionUiArt.index, GraphicsMenu guards"| Client
    Client <-->|"TCP Aion Auth Protocol"| LS
    Client <-->|"TCP Aion Game Protocol (190 CM / 244 SM)"| GS
    Client <-->|"Authenticated HTTP/HTTPS (:8091)"| GS
    Client <-->|"TCP Chat Protocol"| CS
    LS <-->|"Internal LS-GS Bridge"| GS
    GS <-->|"Internal GS-CS Bridge"| CS
    LS & GS & CS <--> DB
    Site <-->|"Read/Auth MariaDB + /website/status"| GS
    Site <--> DB
    ExtWS -->|"Explicit publish only"| GH
    Hub -.->|"Downloads patches from"| GH
    DevSource -.->|"CHANGELOG.md Next update"| Disc
    GH -.->|"Release watch"| Disc
```

---

## 4. Physical Destination Map (arc42 §7)

Every destination is strictly distinct. Work defaults to **Original Dev only** unless the user explicitly asks for Repack, Patch, Website, or Publish.

| Destination | Physical Location | Purpose & Guard Rules |
| :--- | :--- | :--- |
| **Maintained Source** | `<REPO_ROOT>` (branch `4.8`) | Authoritative code, static XML, handlers, client mod sources, tools, and living docs. Never store builds, backups, logs, or credentials inside Git. |
| **Original Dev Server** | `<REPO_ROOT>/target-deploy/` (`game-server`, `login-server`, `chat-server`) | Owner's live local dev server. Preserves `mygs.properties`, `aetherfall-mods.properties`, DB contents, characters, and maps. |
| **Original Dev Client** | `<ORIGINAL_CLIENT>` *(local path in `project-notes/current-state.md`)* | Owner's live local dev client. Always newer than or equal to the Repack; never overwrite from an older repack. |
| **External Dev Workspace** | `<AION_DEV_ROOT>` *(resolved via `AION_DEV_ROOT` / `.aion-dev/workspace-root.txt`)* | Holds `staging/` (rebuildable build outputs, cleaned via `tools/clean_staging.py`), `archives/` (rollback backups & delivery receipts), `builds/`, `diagnostics/`, `reconstruction/` (Ghidra `GameDll-map-*`), and `references/` (pinned WoW Playerbots donor repos). |
| **Maintained Repack** | Resolved via `tools/distribution/release_workspace.py --layout` (`Maintenance/release-layout.json`) | Portable client + server + Java + MariaDB (port `33306`) package updated only on explicit request. Preserves repack-specific defaults (e.g., `hiring.level_kinah=50`, `tickets.help_requests=3`, portable connection settings). |
| **Prepared Patch & Release** | External release workspace -> GitHub `AngelShade/Aion-Aetherfall-4.8-Repack` | Cumulative chunked patch diffed against active base `0.98.14` `FILES.json` (`release-layout.json`; legacy `0.86` kept locally for rollback & `v0.98.23`), plus `Aetherfall-Setup.exe`, `Aetherfall-Downloader.zip`, optional language/HD packs, and `latest-update.json`. |
| **Standalone & Public Website** | External `Aetherfall Website` (`tools/website/build_website.py`) + Vercel static export (`tools/website/export_vercel.py` → `AngelShade/aetherfall-website` → `https://aetherfall-website.vercel.app`) | Separate PHP/Laravel app with its own `local/` SQLite CMS, uploads, and secrets (never bundled into repack); static export publishes `0.98.14` Google Drive downloads + `0.98.23` feature copy. |
| **Discord Automation** | External `Aetherfall Discord` (`aetherfall-bot.mjs`) | Watches `CHANGELOG.md` `## Next update` and GitHub releases; manages `#changelog` (gold embed 0.98.5 template), `#whats-cooking`, and bug/suggestion forums. |

---

## 5. Solution Strategy & Crosscutting Principles (arc42 §4 & §8)

1. **Extend Existing Native Owners:** Put keybinds in native `Options -> Key Mapping` (via reclaimed `cat==17` triggers), surveys in native `SM_QUESTIONNAIRE`, tooltips in native `DlgTooltipEx`, and UI features in `aetherfall-core` modules — never build duplicate parallel UI controllers or per-tick replay hacks.
2. **Change-Driven Runtime Work:** Client UI hooks and Lua modules do zero per-tick scans of all dialogs/layouts when nothing changed; per-draw callbacks do zero string/path lookups. Server bot scheduling avoids whole-population locks and synchronous creation bursts.
3. **Fix Shipped Paths, Not Local State:** Never hide a bug by hand-editing the owner's local `.cfg`/`.properties`/DB rows; if saved data must change, ship a versioned one-time migration and test against an old save.
4. **Byte-Guarded Native Interception:** Every native `Game.dll` hook validates expected original bytes before patching and degrades safely if bytes diverge; every asset/PAK replacement verifies dependent indexes and hash guards in the same transaction.
5. **Reversible Delivery with External Receipts:** Every delivery backs up overwritten files to `archives/`, copies exact normal builder outputs, verifies SHA-256 readback, updates only affected `docs/INSTALLED_MODS.json` / `Mods/InstalledMods.json` entries, and records a pointer in `project-notes/current-state.md`.

---

## 6. Known Architectural Risks & Technical Debt (arc42 §11)

| Risk / Debt Item | Impact | Current Mitigation |
| :--- | :--- | :--- |
| **Zero spare PE section headers in `Game.dll`** | Any new mod trying to append a PE section will corrupt or fail to patch `Game.dll`. | Route all new native hooks through `AetherfallCore.dll` runtime relays (`VirtualProtect` + byte guards) or Win32 `SetWindowSubclass` ([ADR-0001](../adr/ADR-0001-client-runtime-hooks-and-pe-constraints.md)). |
| **Closed-source `Game.dll` state machines** | Undocumented callers of `ExitState`/`CloseAllNpcDialogs` or object lifetimes can break targetless or synthetic actions. | Require full call-graph/RVA inspection in `GameDll-map` + live disassembly before editing, and record every proven discovery in [CLIENT_RUNTIME_AND_HOOKS.md](CLIENT_RUNTIME_AND_HOOKS.md). |
| **Multi-writer shared PAKs (`data.pak`, `ui.pak`, `RelicCalc.pak`)** | Rebuilding one mod without reconciling Launcher, `AetherfallUI`, `GraphicsMenu`, or `AionUiArt.index` breaks other features. | Follow the [Shared-File Ownership Matrix](CLIENT_ASSETS_AND_GUARDS.md) and always run standing checks (`graphics`, `custom-quests`, `interface`, `prepare_ui_art.py --verify`). |
| **Legacy `aetherfall-ui` vs active `aetherfall-core`** | Two directories both mention "Aetherfall Interface"; `aetherfall-ui` holds skin switching + historical HUD docs while `aetherfall-core` owns live HUD/Core. | Explicit ownership split documented in [ADR-0002](../adr/ADR-0002-aetherfall-core-vs-aetherfall-ui-ownership.md) and [client-mods/README.md](../../client-mods/README.md). |
| **Deferred bulk workspace migration** | Historical `target/`, `output/`, and old backup folders remain in repo via compatibility junctions (`migration-plan.json` deferred Oct 7, 2026). | Do not move/delete historical holds or junctions unless explicitly requested; write all *new* outputs to external `AION_DEV_ROOT`. |
| **External donor parity gaps** | Playerbots & BeyondAionSharp ports are ongoing; retail parity is incomplete. | Always inspect pinned donor source in `references/` before claiming parity; never trust a worklist label alone. |

---

## 7. Glossary (arc42 §12)

| Term | Meaning in Aion Aetherfall 4.8 |
| :--- | :--- |
| **Original (Dev)** | The owner's live development client (`<ORIGINAL_CLIENT>`) and server (`<REPO_ROOT>/target-deploy`). Default target for repairs. |
| **Repack** | The portable distributable bundle (`Client/`, `Server/`, `Control/`, `Aetherfall Hub.exe`) built from verified Original outputs only on explicit request. |
| **Signing Cohort** | The 5 files bound to one `Addon.key`: `Plugin/RelicCalc/RelicCalc.pak`, `RelicCalc.pak.sig`, `Addon.key`, `bin32/bin32.pak.sig`, `Data/func_pet/func_pet.pak.sig`. Must always roll together. |
| **Aetherfall Core (`aetherfall-core`)** | The active native C++ bridge (`bin64/AetherfallCore.dll`) + modular Lua 5.1 HUD/options/unitframes addon shipped inside `Plugin/RelicCalc/RelicCalc.pak`. |
| **Aetherfall UI (`aetherfall-ui`)** | The switchable UI skin/recolor package managed by `Mods/AetherfallUI/` and `Aetherfall Launcher.exe` (`--aetherfall-interface`). |
| **Ownership Schema 2** | `Mods/GraphicsMenu/ownership.json` verified by `dxvk/client_ownership.py` — validates `AionGraphicsMenu.dll`, `Game.dll` hooks/import, native cursor NOPs, and `page_screen` XML widgets. |
| **Web Session Handshake** | GameServer sends versioned window endpoint metadata before the native web-session token response; `AionIconBridge.dll` (`web_endpoint.h`) binds all in-game web windows & native HTTP calls to that session. |
| **Owned Alt vs Generated Bot** | Owned alts are the player's own characters recruited as companions (must preserve class, level, gear, skills, appearance); generated bots are autonomous SQL-backed world population characters. |
| **5 Handler Contexts** | Separate `javac` compilation classpaths in GameServer: `ai`, `instance`, `quest`, `zone`, and combined `commands` (`admincommands` + `playercommands` + `consolecommands`). |
| **Staging vs Archives** | `staging/` in the external workspace is throwaway rebuildable build output (cleaned by `tools/clean_staging.py`); `archives/` holds permanent rollback backups and delivery receipts. |
