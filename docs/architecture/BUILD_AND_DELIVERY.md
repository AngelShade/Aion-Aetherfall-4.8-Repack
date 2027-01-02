# Build, Verification, Delivery & Release Pipeline

> **arc42 §7 (Deployment & Operations).**
> Single authoritative pipeline reconciling `AGENTS.md`, `project-notes/workflow.md`, `docs/BUILD_DELIVERY_WORKFLOW.md`, `tools/distribution/README.md`, and `Aion Development Workspace/README.md`.

---

## 1. Non-Negotiable Safety Gates (Apply to Every Build & Delivery)

1. **Default Destination = Original Dev Only.** Source (`<REPO_ROOT>`), Original Dev (`<REPO_ROOT>/target-deploy` + `<ORIGINAL_CLIENT>`, resolved in `project-notes/current-state.md`), Maintained Repack, Installed Test Copy, Prepared Patch, and Public Release are separate. Never touch Repack, Patch, Website, or Publish without an explicit request.
2. **External Output Root Always.** Every build, stage, backup, and receipt goes under `<AION_DEV_ROOT>` (via `AION_DEV_ROOT` / `.aion-dev/workspace-root.txt`) — **never** inside Git or runtime folders. Rollback backups belong in `archives/`, throwaway builds in `staging/`.
3. **Process Closure Before Replacing Binaries.** Under `AGENTS.md` standing authorization (updated 26 December 2026), agents may start/boot (showing `GameServer`'s normal console window), stop, restart, back up, and install into the original dev servers and client, attach non-destructive diagnostic probes, and run external automated gameplay / bot-vs-bot verification fixtures (preserving player DB/credentials and keeping `Game.dll`/`Pub.key`/repacks untouched). Attempt graceful shutdown first (`CTRL_C_EVENT` for servers; `CloseMainWindow` for `aion.bin`, force-stop if stuck on quit prompt; force-terminate servers only if proven deadlocked/unresponsive). Verify affected processes (`aion.bin`, `aion.exe`, `Aetherfall Launcher.exe`, `GameServer`/`java.exe`, `Aetherfall Hub.exe`) are closed via full Windows CIM enumeration before replacing binaries; an inaccessible process list is **not** proof of closure.
4. **No Delivery Shortcuts.** Always build from maintained source through the normal builder. Never patch compiled JAR classes, restore override JARs, or use runtime attach agents as a delivery mechanism.
5. **Explicit Acceptance Boundary.** Compilation, offline tests, and verified SHA-256 readbacks prove **build & delivery**, never live gameplay acceptance. Always report offline checks and pending live acceptance separately.

---

## 2. Server Build, Verification & Original Delivery

### Standard Server Build (Default Workflow)
```powershell
powershell -NoProfile -File .\tools\build-components.ps1 `
  -Modules game-server `
  -OutputRoot "<AION_DEV_ROOT>/staging/target/<SCOPE-DATE>"
```
*(Use `-Modules 'game-server,login-server,chat-server'` when `commons` or multi-server contracts change. Maven tests are skipped by default; inspect the tail of `maven.log` and verify `build-manifest.py verify`.)*

### Focused Offline Verification (Run Only What Matches Your Change)
- **Static XML / XSD:** Validate edited XML against its `.xsd` or run `python tools/check-source-static-data.py`.
- **Script Handlers:** Compile edited `game-server/data/handlers/<context>/*.java` with `javac -Xlint:deprecation,unchecked -Werror` against the newly built `game-server` + `commons` JARs (respecting the 5 isolated contexts).
- **Focused Build Suites:** `python tools/check-source-build.py --only <SuiteName>` (runs suites in parallel; no full suites or browser tests unless the change touches web media/shared release gates).
- **Server Logs (Read-Only Triage):** `python tools/summarize-server-log.py target-deploy/game-server/log/server_console.log` (reads at most last 8 MiB / 30,000 lines).

### Original Dev Server Delivery
1. Confirm full CIM process closure of affected server JVM(s).
2. Back up overwritten files into `archives/server/backups/<SCOPE-DATE>/`.
3. Copy exact builder outputs (`libs/game-server-4.8-SNAPSHOT.jar`, changed `config/*`, changed `data/static_data/*` or `data/handlers/*` with fresh mtimes so `XmlMerger`/`ScriptCompilerCache` auto-refresh).
4. Verify SHA-256 readbacks on every copied file, update affected `docs/INSTALLED_MODS.json` entries, write `receipt.json`, update `CHANGELOG.md` (`## Next update` for player-visible changes) and `project-notes/current-state.md`.

*(Note on `tools/release-game-server.py`: This is the heavy full-gate canonical release runner documented historically in [docs/BUILD_DELIVERY_WORKFLOW.md](../BUILD_DELIVERY_WORKFLOW.md) that runs full handler compilation, browser WebKit checks, static-data bootstrap, and method-preservation audits. For focused day-to-day repairs, `AGENTS.md` and `project-notes/workflow.md` use `tools/build-components.ps1` + focused checks matching the changed behavior.)*

---

## 3. Client Build, Verification & Original Delivery

### Aetherfall Core (`AetherfallCore.dll` & Lua `RelicCalc.pak`)
- **DLL-only change:**
  ```powershell
  python client-mods/aetherfall-core/prepare.py --client "<ORIGINAL_CLIENT>" --dll-only --output "<AION_DEV_ROOT>/builds/<SCOPE>"
  ```
- **Lua-only change:**
  ```powershell
  python client-mods/aetherfall-core/prepare.py --client "<ORIGINAL_CLIENT>" --update --plugin-only --output "<AION_DEV_ROOT>/builds/<SCOPE>"
  ```
- **Native Keymap / PAK / Aion 2 / Codex switches:** Add only the specific generator switch (`--keymap-update`, `--codex-update`, `--event-assets`, etc.) so unrelated generated files stay untouched.
- **Focused Offline Checks:**
  - Native C++ hooks: `verify_action_interact.exe` + `verify_interact_hwnd.exe` (`/W4 /WX`, live `Game.dll` byte guards).
  - Lua interface: `tests/lint.py`, `tests/packaging.py`, `tests/unitframes.py` / `tests/options.py` / `tests/isolated.py`, `measure_calls.py`, and `tests/trace` when shared Core/DB/persistence changes.
  - UI/Item archive edits: `python client-mods/native-icon-bridge/prepare_ui_art.py --client <client> --verify` (UI PAKs) or `prepare_index.py` (item PAKs).
- **Install:** Use the guarded `client-mods/aetherfall-core/install.py` (checks CIM closure, backs up to `archives/client/backups/`, copies exact cohort, runs standing `graphics` / `custom-quests` / `interface` checks, verifies final hashes AFTER final writer).

### Other Client Components
- **Launcher (`Aetherfall Launcher.exe`):** `client-mods/launcher/build.ps1`
- **Aetherfall UI Skin (`Mods/AetherfallUI`):** `client-mods/aetherfall-ui/build.py` + `install.py`
- **Native Icon Bridge (`AionIconBridge.dll`):** `client-mods/native-icon-bridge/build_bridge.py` + `verify_bridge.py`
- **Navmesh (Recast4j):** `tools/navmesh/Generate-AionNavmesh.ps1`

---

## 4. Aetherfall Hub, Repack Sync, Patch & Publication (Explicit Request Only)

1. **Aetherfall Hub (`Aetherfall Hub.exe`):** Built via `tools/distribution/gui/build-setup.ps1` (supports `--preview --config` visual verification).
2. **Original → Repack Sync:** Maintained scripts under `tools/distribution/` (`sync_current_repack.py`, `client_assets.py`, `player_settings.py`, `repack_population.py`, `repack_market.py`), resolving paths through `tools/distribution/release_workspace.py --layout`. Always preserves repack settings, DB files, and protected configs; updates `CHANGELOG.md`, `release.json`, `REPACK.json`, `FILES.json`, `InstalledMods.json`.
3. **Cumulative Chunked Patch (Local Preparation):** `tools/distribution/build_patch.py` / `chunked_patch.py` / `build_downloader.py` with `--prepared --no-upload`. Diffs against active base **`0.98.14` `FILES.json`** (`baseline-files-0.98.14.json` via `release-layout.json`; legacy `0.86` kept locally for rollback & `v0.98.23`) and verifies all chunk SHA-256s and reassembly readbacks. `Update-Repack.ps1` blocks pre-`0.98.14` installs from applying a `0.98.14`-based patch directly.
   The chunk builder reads small files concurrently in bounded batches and writes them in inventory order. It checks size and SHA-256 against `FILES.json` during packing. The preflight recovers stock defaults for modified player-owned settings where needed.
4. **Release Text & Changelog Guard:** `python tools/distribution/sync_release_text.py check` enforces `CHANGELOG.md` and `docs/CHANGELOG-technical.md` rules.
5. **Public GitHub Release & Hub Channel Cutover (Separate Explicit Request):** `tools/distribution/publish_update.py` / `publish.py`, uploading chunked patch, Setup, Downloader, and language ZIPs, then updating `latest-update.json` and verifying unauthenticated `Range: bytes=0-0` reachability.
   Chunk uploads run concurrently. A retry reuses an existing release asset only when GitHub reports the expected size and SHA-256. The Hub channel advances after the upload checks pass.
6. **Standalone Website (`website/`):** Built via `tools/website/build_website.py` (preserves external `local/settings.env`, `local/instance.id`, SQLite CMS); static export pushed to Vercel via `python tools/website/export_vercel.py --push`.
7. **Discord Notification:** `Aetherfall Discord` bot watches `CHANGELOG.md` & GitHub releases (`#changelog` 0.98.5 gold embed + `#whats-cooking` pin).
8. **RaGEZONE Release Thread (Built-In Browser):** On every published repack release, use the built-in `browser` subagent to post the formatted update reply and update OP `#1` (`post-9509325`: version, GitHub link, Latest Release post link) on `https://forum.ragezone.com/threads/repack-source-aetherfall-repack-playerbots-beyond-aion-4-8.1275529/`.

---

## 5. Staging Retention & Cleanup (Owner-Approved 7 Nov 2026)

- `staging/` is throwaway build output; permanent rollbacks live in `archives/`.
- Run `python tools/clean_staging.py` (dry run -> writes plan to `diagnostics/staging-cleanup`) at the end of sessions that add builds or when `staging/` exceeds 20 GB; apply only with `--apply <PLAN>` after owner approval.
- **Never `rmtree` or mirror-delete `staging/` by hand** — some delivery folders hold junctions pointing into the live client, which `clean_staging.py` safely skips.
