# Repository Tools Catalog (`tools/`)

> **Complete classified index of all scripts and subpackages under `tools/`.**
> See [Build, Delivery & Release Pipeline](../docs/architecture/BUILD_AND_DELIVERY.md) for exact command workflows and safety rules.

---

## 1. Core Server Build, Delivery & Log Diagnostics (`tools/`)

| Tool | Purpose |
| :--- | :--- |
| **`build-components.ps1`** | Normal Maven reactor builder (`commons`, `game-server`, `login-server`, `chat-server`) outputting packages + manifests into a fresh external `-OutputRoot`. |
| **`build-manifest.py`** | Generates and verifies SHA-256 source/artifact manifests (`verify`) produced by `build-components.ps1`. |
| **`summarize-server-log.py`** | Bounded read-only triage for `server_console.log`, `server_errors.log`, and `server_warnings.log` (caps at 8 MiB / 30,000 lines, groups WARN/ERROR + stack frames). |
| **`clean_staging.py`** | Junction-safe external `staging/` retention cleaner (dry-run writes plan to `diagnostics/staging-cleanup`; `--apply PLAN` deletes only approved paths). |
| **`check-docs.py`** | Documentation & anti-drift verifier (checks broken internal links, `client-mods/` catalog coverage, `aetherfall-core/*.h` hook coverage, and `plugins/` vs `.opencode/` skill parity). |
| **`release-game-server.py`** | Full-gate canonical GameServer release orchestrator (`prepare-source-release.py`, `deliver-source-component.py`, `install-source-build-offline.py`, `verify-source-delivery.py`, `test-source-release-methods.py`). |

---

## 2. Offline Verification & Regression Checkers (`tools/`)

| Tool | What It Verifies |
| :--- | :--- |
| **`check-source-build.py`** | Parallel runner for focused Java regression suites (`--only <SuiteName>`) against a freshly built GameServer JAR. |
| **`check-source-static-data.py`** | Isolated production `XmlMerger` + XSD + JAXB static-data load check (`tools/java/StaticDataBuildCheck.java`). |
| **`check-source-browser.py`** | Offscreen WebKit regression check for companion web media extracted from builder JAR. |
| **`check-database-shutdown.py`** | Verifies safe MariaDB shutdown sequence (`tools/java/DatabaseShutdownCheck.java`). |
| **`check-playerbot-ui-behavior.py`** | Offline checks for Companion window UI logic; paired with Node menu checks (`check-companion-creation-menu.cjs`, `check-legion-menu.cjs`, `check-mail-menu.cjs`, `check-warehouse-menu.cjs`). |
| **`check-npc-restoration.py`** | Validates restored Protectorate merchants & Ceramium exchanges. |
| **`check-player-skill-cancellation.py`** | Verifies skill cancellation behavior (`tools/java/PlayerSkillCancellationCheck.java`). |
| **`quest-handler-inventory.py`**, **`QuestHandlerActionInventory.java`**, **`test-quest-action-inventory.py`**, **`native-quest-fixtures.json`** | Audits quest handler dialogue/action coverage against native fixtures. |
| **`verify-raid-delivery.py`** | Offline verification for raid/instance delivery slices. |

---

## 3. Playerbots, World Data, Client Layout & Search Helpers (`tools/`)

| Tool | Purpose |
| :--- | :--- |
| **`build_localized_search.py`** | Builds `game-server/config/localized-search/zh-cn.tsv.gz` from client language packs for non-English search. |
| **`build-warden-beats.py`**, **`prepare-warden-quest.py`** | Builds Road Warden patrol beats (`tools/java/PlayerBotWardenBeatBuilder.java`) and warden quest data. |
| **`configure-companion-limit.py`**, **`configure-playerbot-field.py`**, **`configure-playerbot-level-spread.py`**, **`document-playerbot-config.py`**, **`move-playerbot-configuration.py`**, **`playerbot-config-paths.py`**, **`review-playerbot-population-config.py`** | Guarded Playerbots configuration management, documentation generation, and path migration tools. |
| **`migrate-playerbot-population.py`**, **`rename-playerbot-names.py`**, **`test-population-migration.py`** | SQL population/name migration helpers (`tools/java/PlayerBot*Migration*.java`). |
| **`client_mod_layout.py`**, **`organize-original-client-mods.py`**, **`organize-repack-client-mods.py`** | Standardizes client `Mods/<feature>` folder structure (`docs/CLIENT_MOD_LAYOUT.md`). |
| **`update-repack.py`** | Top-level repack update wrapper delegating to `tools/distribution/`. |
| **`dev-workspace.local.json`** | Local gitignored workspace root pointer. |

---

## 4. Tool Subdirectories (`tools/*/`)

| Subdirectory | Contents & Role |
| :--- | :--- |
| **`tools/distribution/`** | Complete Repack, Patch, Language Pack, and Release pipeline: `release_workspace.py` (`Maintenance/release-layout.json`), `sync_current_repack.py`, `client_assets.py` (native loose DDS allowlist), `player_settings.py` (11 `KEEP` files + `.properties` merge), `build_patch.py`, `chunked_patch.py`, `build_downloader.py`, `build_language_packs.py`, `optional_languages.py`, `optional_textures.py`, `repack_market.py`, `repack_population.py`, `repack_recovery.py`, `stock_defaults.py`, `setup_version.py`, `sync_release_text.py` (`check`), `release_notes.py`, `publish_update.py`, `publish.py`. See [tools/distribution/README.md](distribution/README.md). |
| **`tools/distribution/gui/`** | C# WPF **Aetherfall Setup & Server Control Hub** (`Aetherfall Hub.exe` / `Aetherfall-Setup.exe`): `SetupApp.cs`, `SetupWindow.xaml`, `ServerControl.cs`, `HubModsConfig.cs` (71 settings in `aetherfall-mods.properties`), `HubServerPorts.cs` (`Server Ports` tab), `HubMods.cs`, `HubLanguages.cs`, `HubVerify.cs`, `OriginalInstallation.cs`, `RepackInstallation.cs`, `RepackVerification.cs`, `InstallSpace.cs`, `build-setup.ps1`. See [ORIGINAL_HUB.md](distribution/gui/ORIGINAL_HUB.md). |
| **`tools/java/`** | 10 standalone Java verification/migration sources (`StaticDataBuildCheck`, `DatabaseShutdownCheck`, `PlayerSkillCancellationCheck`, `PlayerBot*Check`, `PopulationCatalogBuildCheck`, `PlayerBotWardenBeatBuilder`, `PlayerBot*Migration`). |
| **`tools/navmesh/`** | Recast4j Aion navmesh builder (`Generate-AionNavmesh.ps1`, `pom.xml`, `animated-platforms.py`, `verification/Verify{Batch,Map}.java`) + root release scripts (`navmesh-release.py`, `navmesh-animated-release.py`, `navmesh-topology-release.py`). See [tools/navmesh/README.md](navmesh/README.md). |
| **`tools/website/`** | Standalone Laravel website packager (`build_website.py`, `build_repack_catalog.py`, `native-website.sql`, `Website.cmd`, `Website.ps1`, `Website Tools.cmd`, `Admin.cmd`) and Vercel static exporter/auto-sync (`export_vercel.py`, `watch_vercel.py`, `Publish Website to Vercel.cmd`, `Start Website Auto-Sync.cmd`). |
| **`tools/decomposable-items/`** | Decomposable item bundle capture, preparation, installation, and verification (`prepare_bundle.py`, `verify.py`, `sources.json`). |
| **`tools/base-camps/`** | Legacy base camp static-data research and preparation (`research.py`, `prepare_data.py`, `apply_source_data.py`). |
| **`tools/codex/`** | `ScriptedSpawnCatalog.java` — extracts scripted spawn locations for Loot Codex. |
| **`tools/motion-times/`** | `recover.py` — recovers and validates 4.8 skill motion times (`docs/MOTION_TIMES.md`, `docs/motion-times/recovered-4.8.json`). |
