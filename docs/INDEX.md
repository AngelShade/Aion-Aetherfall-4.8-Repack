# Aion Aetherfall 4.8 — Developer Documentation Index

> **Single entry point for the entire project.** Every developer and AI agent must locate the affected chains here **before** editing code, assets, configs, or build scripts.

This documentation follows **arc42** (full system blueprint), **C4 L1–L3** (visual dependency views), **Diátaxis** (strict split between Architecture/Explanation, Reference, and How-To Runbooks), **MADR ADRs** (architectural decisions), and **Interface Control Documents (ICDs)** (cross-boundary contracts). Historical session/incident reports are kept strictly out of top-level living docs in `docs/archive/` and `project-notes/agent-history/`.

---

## Start Here: Task Routing Table ("About to Change X? Read Y First")

| If you are touching… | Read these canonical docs FIRST | Key hidden chains to watch |
| :--- | :--- | :--- |
| **Any client behavior, `Game.dll`, `AetherfallCore.dll`, or native hook** | [Client Runtime & Hook Atlas](architecture/CLIENT_RUNTIME_AND_HOOKS.md), [Client Hook & PAK Safe Workflow](guides/CLIENT_HOOK_AND_PAK_SAFE_WORKFLOW.md) | 0 spare PE headers left in `Game.dll`; `WndProc` vs `0x171ee0` polling; `UIScreen` 4-slot vtable; `UIHTMLView::SetHTML` frees buttons; `UIButton::SetText` self-aliasing; `PlayerChar` `STATE_TALK` FSM |
| **Client UI, Lua HUD (`/afui`), movers, unit frames, or options** | [Client Runtime & Hook Atlas](architecture/CLIENT_RUNTIME_AND_HOOKS.md), [Aetherfall Core Architecture](../client-mods/aetherfall-core/ARCHITECTURE.md), [Client Assets & Guards](architecture/CLIENT_ASSETS_AND_GUARDS.md) | `load_order.json` (103 flattened files in `RelicCalc.pak`); 5-file signing cohort (`Addon.key`/`.sig`); startup XML vs `AFUI_LAZY`; 20-window plugin budget; Wardrobe timer ownership |
| **Client PAKs, layouts, strings, icons, skins, DXVK, or Launcher** | [Client Assets, Signing & Guards Matrix](architecture/CLIENT_ASSETS_AND_GUARDS.md), [Client Mods Catalog](../client-mods/README.md) | Launcher overwrites/composes `data.pak` & `ui.pak`; `bin64/AionUiArt.index` & `AionIconBridge.index` rebuild; `Mods/GraphicsMenu` schema-2 ownership guard (`dxvk/client_ownership.py`); English string keys (`???` hazard) |
| **In-game web windows (Shop, Market, Wardrobe, Companions, Codex, Pass, Account, Journey)** | [Client-Server Contracts (ICD)](architecture/CLIENT_SERVER_CONTRACTS.md), [In-Game Windows](INGAME_WINDOWS.md), [Aetherfall UI Style](AETHERFALL_UI_STYLE.md) | Session token + metadata handshake in `AionIconBridge.dll` (`web_endpoint.h`); shared `MarketplaceService` HTTP server (`:8091`); action nonces; `WindowTextScale`; offline shell fallback |
| **GameServer, LoginServer, ChatServer, or Commons Java code** | [Server Architecture](architecture/SERVER_ARCHITECTURE.md), [Server Feature & Config Workflow](guides/SERVER_FEATURE_AND_CONFIG_WORKFLOW.md) | `NIO_READ_WRITE_THREADS == 1` thread-safety invariant; 5 isolated script handler compile contexts (no cross-classpath sharing); `XmlMerger`/XSD/JAXB validation; MariaDB SQL truth |
| **Server configs, mod toggles, or Aetherfall Hub Mods Config** | [Server Architecture](architecture/SERVER_ARCHITECTURE.md), [Client-Server Contracts (ICD)](architecture/CLIENT_SERVER_CONTRACTS.md) | Precedence: defaults → `mygs.properties` → `aetherfall-mods.properties` → active events; 1:1 key parity with `HubModsConfig.cs` (134 keys); `player_settings.py` merge rules |
| **Playerbots, Companions, Navmesh, or Road Systems** | [Server Architecture](architecture/SERVER_ARCHITECTURE.md), [Playerbots Current Status](PLAYERBOTS_CURRENT_STATUS.md), [Playerbots Overview](PLAYERBOTS.md) | Native SQL persistence (no JSON shadow DBs); owned alts vs generated world bots; Recast4j navmesh & landing authority; bounded scheduling (no whole-population locks) |
| **Quests, Spawns, Items, Skills, Motion Times, or Events** | [Server Architecture](architecture/SERVER_ARCHITECTURE.md), [Client-Server Contracts (ICD)](architecture/CLIENT_SERVER_CONTRACTS.md), [Motion Times](MOTION_TIMES.md) | Static XML + XSD schema validation; client `data.pak` / `custom-quests` / `custom-skills` parity; `talk_distance` client vs server; handler `javac -Xlint:deprecation,unchecked -Werror` |
| **Builds, Original Delivery, Repack Sync, Patches, Hub, Website, or Discord** | [Build, Delivery & Release Pipeline](architecture/BUILD_AND_DELIVERY.md), [Tools Catalog](../tools/README.md) | Strict destination separation (Source → Original → Repack → Patch → Release); `client_assets.py` allowlist; `player_settings.py` preserve list; `CHANGELOG.md` `## Next update` ↔ Discord bot |

---

## Documentation Map

### 1. System Architecture & Contracts (`docs/architecture/`) — *Living Reference & Explanation*
Updated in the same change whenever system structure, hooks, contracts, or pipelines evolve.

| Document | Scope (arc42 / C4 / ICD coverage) |
| :--- | :--- |
| [SYSTEM_OVERVIEW.md](architecture/SYSTEM_OVERVIEW.md) | **arc42 §§1–4, 7, 10–12 / C4 L1–L2:** Full ecosystem topology (Source, Original Dev, Repack, External Workspace, Hub, Website, Discord, GitHub Releases), global quality goals, constraints, risks, and glossary. |
| [CLIENT_RUNTIME_AND_HOOKS.md](architecture/CLIENT_RUNTIME_AND_HOOKS.md) | **arc42 §§5–6, 8 / C4 L3:** Live `Game.dll` PE section map (11 sections, 0 spare headers), all 10 custom/patched DLLs, input pipelines (`WndProc` vs `0x171ee0`), UI widget/vtable/lifetime invariants, `PlayerChar` state machine, Lua 5.1 bridge, all 35 `aetherfall-core` hook headers, and Awesomium/WebKit bridge. |
| [CLIENT_ASSETS_AND_GUARDS.md](architecture/CLIENT_ASSETS_AND_GUARDS.md) | **Ownership & Writer Matrix:** Every shared client runtime file (`Game.dll`, `data.pak`, `ui.pak`, `RelicCalc.pak`, `Addon.key`/`.sig`, `AionUiArt.index`, `AionIconBridge.index`, `DXVK`, `Mods/*`), exact writer order, Launcher startup chain, and hash guards (`GraphicsMenu`, `AetherfallUI`). |
| [SERVER_ARCHITECTURE.md](architecture/SERVER_ARCHITECTURE.md) | **arc42 §§5–6, 8 / C4 L3:** All 4 Maven modules (`commons`, `login-server`, `chat-server`, `game-server`), exact boot/shutdown sequences, `XmlMerger`/XSD/JAXB static data, 5 isolated handler compile contexts, config override hierarchy, embedded HTTP server, MariaDB schemas, and Playerbots architecture. |
| [CLIENT_SERVER_CONTRACTS.md](architecture/CLIENT_SERVER_CONTRACTS.md) | **Interface Control Document (ICD):** Every cross-boundary invariant across Client ↔ GameServer packets & HTTP, LoginServer ↔ GameServer ↔ ChatServer, Server ↔ Aetherfall Hub config keys, Original ↔ Repack/Patch manifests, and Repo ↔ Website/Discord. |
| [BUILD_AND_DELIVERY.md](architecture/BUILD_AND_DELIVERY.md) | **arc42 §7 / Deployment & Release Pipeline:** Unified source-to-production flow covering Maven builds, native client builds, verification checks, Original delivery, Repack sync, cumulative chunked patches, Setup Hub, Website, Discord, and staging retention. |

### 2. Component Catalogs (Co-located with Source)
| Document | Scope |
| :--- | :--- |
| [client-mods/README.md](../client-mods/README.md) | Complete classified catalog of **all 48 `client-mods/` directories** (Active Core, Native Bridges, Graphics/Launcher, Data/Content PAKs, Research/Diagnostics, Legacy/Superseded). |
| [tools/README.md](../tools/README.md) | Complete classified catalog of **all 47 root `tools/` scripts** and all 6 tool subdirectories (`distribution/`, `distribution/gui/` Hub, `java/`, `navmesh/`, `website/`, `decomposable-items/`, `base-camps/`, `codex/`, `motion-times/`). |
| [client-mods/aetherfall-core/ARCHITECTURE.md](../client-mods/aetherfall-core/ARCHITECTURE.md) | Lua modular interface contract (`AF` Core, Modules, DB, Movers, Config, Skin, 11 timer phases, lint/trace tests). |
| [client-mods/aetherfall-core/API.md](../client-mods/aetherfall-core/API.md) | Lua API surface (`AFCore.*`), 20-window plugin budget, and widget catalog. |
| [client-mods/game-dll-research/CODE_MAP.md](../client-mods/game-dll-research/CODE_MAP.md) | Guide to the external Ghidra/reconstructed `Game.dll` code map. |
| [website/README-AETHERFALL.md](../website/README-AETHERFALL.md) | Standalone Laravel/Filament website build, native MariaDB adapter, and `local/` isolation contract. |

### 3. Operational Runbooks & How-To Guides (`docs/guides/`) — *Diátaxis How-To*
| Document | Purpose |
| :--- | :--- |
| [PRE_EDIT_CHAIN_TRACE.md](guides/PRE_EDIT_CHAIN_TRACE.md) | Mandatory **5-Point Chain-Trace Gate** checklist before editing any client, server, contract, or distribution path. |
| [CLIENT_HOOK_AND_PAK_SAFE_WORKFLOW.md](guides/CLIENT_HOOK_AND_PAK_SAFE_WORKFLOW.md) | Step-by-step recipe for safe `AetherfallCore.dll`, `Game.dll`, Lua, PAK, string, and icon edits without breaking guards or signatures. |
| [SERVER_FEATURE_AND_CONFIG_WORKFLOW.md](guides/SERVER_FEATURE_AND_CONFIG_WORKFLOW.md) | Step-by-step recipe for adding/fixing server services, static XML, isolated handlers, HTTP endpoints, SQL tables, and Hub-exposed mod toggles. |

### 4. Architecture Decision Records (`docs/adr/`) — *MADR Log*
| ADR | Decision Recorded |
| :--- | :--- |
| [ADR Index](adr/README.md) | MADR template and decision index. |
| [ADR-0001](adr/ADR-0001-client-runtime-hooks-and-pe-constraints.md) | Runtime hooks in `AetherfallCore.dll` + Win32 `SetWindowSubclass` instead of new `Game.dll` PE sections or raw `.text` patches. |
| [ADR-0002](adr/ADR-0002-aetherfall-core-vs-aetherfall-ui-ownership.md) | Ownership split between `aetherfall-core` (active modular HUD/Core) and `aetherfall-ui` (skin switcher), plus startup XML shell reality. |
| [ADR-0003](adr/ADR-0003-server-config-precedence-and-hub-parity.md) | Unified `aetherfall-mods.properties` override tier after `mygs.properties` with verified 1:1 parity to Aetherfall Hub. |
| [ADR-0004](adr/ADR-0004-documentation-architecture-and-anti-drift.md) | Full-project living docs (`arc42` + `C4` + `Diátaxis` + `ICD`), session-log archival, and automated drift verification (`tools/check-docs.py`). |

### 5. Evergreen Feature Specifications (`docs/*.md`)
Keep feature behavior contracts cleanly indexed here (anchored at their existing paths so build/packaging scripts never break):
- **Client & UI:** [AETHERFALL_UI_STYLE.md](AETHERFALL_UI_STYLE.md), [INGAME_WINDOWS.md](INGAME_WINDOWS.md), [CLIENT_MOD_LAYOUT.md](CLIENT_MOD_LAYOUT.md), [AETHERFALL_UI_ELVUI_MAP.md](AETHERFALL_UI_ELVUI_MAP.md), [AETHERFALL_UI_MOD_PLAN.md](AETHERFALL_UI_MOD_PLAN.md)
- **Economy, Stores & Progression:** [CENTRAL_MARKET.md](CENTRAL_MARKET.md), [ECONOMY_PRICING.md](ECONOMY_PRICING.md), [CASH_SHOP.md](CASH_SHOP.md), [WARDROBE.md](WARDROBE.md), [SEASON_PASS.md](SEASON_PASS.md), [SEASON_PASS_REWARDS.md](SEASON_PASS_REWARDS.md), [MAGICAL_QUEST_REWARDS.md](MAGICAL_QUEST_REWARDS.md), [REDEEM_QUEST_REWARDS.md](REDEEM_QUEST_REWARDS.md), [RESTORED_REWARD_BOXES.md](RESTORED_REWARD_BOXES.md)
- **World, Combat & Quests:** [MOB_SCALING.md](MOB_SCALING.md), [MOTION_TIMES.md](MOTION_TIMES.md), [POETA_JOURNEY.md](POETA_JOURNEY.md), [LEGACY_ELTNEN_CAMPAIGNS.md](LEGACY_ELTNEN_CAMPAIGNS.md), [QUEST_SPAWN_REPAIRS.md](QUEST_SPAWN_REPAIRS.md), [QUEST_SPAWN_PLAYER_REPORT.md](QUEST_SPAWN_PLAYER_REPORT.md), [SARPAN_RESTORATION.md](SARPAN_RESTORATION.md), [DECOMPOSABLE_PR_REVIEW.md](DECOMPOSABLE_PR_REVIEW.md), [BEYONDAIONSHARP_COMPARISON.md](BEYONDAIONSHARP_COMPARISON.md), [BEYONDAIONSHARP_QUEST_PLAN.md](BEYONDAIONSHARP_QUEST_PLAN.md), [LAN_PLAY.md](LAN_PLAY.md)
- **Playerbots:** [PLAYERBOTS_CURRENT_STATUS.md](PLAYERBOTS_CURRENT_STATUS.md), [PLAYERBOTS.md](PLAYERBOTS.md), [PLAYERBOTS_CLASS_STRATEGIES.md](PLAYERBOTS_CLASS_STRATEGIES.md), [PLAYERBOTS_SAVED_PARTIES.md](PLAYERBOTS_SAVED_PARTIES.md), [PLAYERBOTS_ROAD_RESIDENTS.md](PLAYERBOTS_ROAD_RESIDENTS.md), [PLAYERBOTS_SKILL_ADAPTER_SURVEY.md](PLAYERBOTS_SKILL_ADAPTER_SURVEY.md), [PLAYERBOTS_NAVIGATION_CPU_061.md](PLAYERBOTS_NAVIGATION_CPU_061.md), [PLAYERBOTS_NAVIGATION_MEMORY.md](PLAYERBOTS_NAVIGATION_MEMORY.md), [PLAYERBOTS_PORT_SCOPE.md](PLAYERBOTS_PORT_SCOPE.md), [PLAYERBOTS_SUBSYSTEM_INVENTORY.md](PLAYERBOTS_SUBSYSTEM_INVENTORY.md)
- **Changelogs & Generated Inventories (Never Treat as Architecture):** [CHANGELOG.md](../CHANGELOG.md) (player-facing), [CHANGELOG-technical.md](CHANGELOG-technical.md) (dev history), `INSTALLED_MODS.json` / `INSTALLED_MODS.md` (auto-generated runtime snapshots — verify against live disk).

### 6. Continuity State & Historical Archives (Local, Gitignored)
- **Live dashboard (active versions, open items, recent deliveries):** [project-notes/current-state.md](../project-notes/current-state.md)
- **Historical delivery snapshots:** [project-notes/agent-history/INDEX.md](../project-notes/agent-history/INDEX.md)
- **Archived dated session/audit reports (2026):** `docs/archive/sessions-2026/` (read only when an active doc leaves a concrete historical question unresolved).

---

## Documentation Verification (Docs-as-Code)

Run the repository documentation & anti-drift verifier after adding or modifying docs, client mods, hooks, or agent skills:

```powershell
python tools/check-docs.py
```

It validates: (1) all internal markdown links in living docs resolve, (2) all `client-mods/*` directories are cataloged in `client-mods/README.md`, (3) all `client-mods/aetherfall-core/*.h` hook headers are listed in `docs/architecture/CLIENT_RUNTIME_AND_HOOKS.md`, (4) `plugins/aion-48-development-studio/skills/` and `.opencode/skills/` stay synchronized, and (5) no new undated/dated session clutter accumulates in top-level `docs/`.
