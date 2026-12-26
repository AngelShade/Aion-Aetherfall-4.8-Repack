# How-To: Safe Server Feature, Handler, Static Data & Config Delivery

> **Diátaxis How-To.** Step-by-step recipe for modifying Java server modules, static XML, isolated script handlers, HTTP web windows, SQL tables, or `aetherfall-mods.properties` + Aetherfall Hub settings cleanly and reversibly.

---

## Before Editing

1. Complete [PRE_EDIT_CHAIN_TRACE.md](PRE_EDIT_CHAIN_TRACE.md).
2. Review [SERVER_ARCHITECTURE.md](../architecture/SERVER_ARCHITECTURE.md) and [CLIENT_SERVER_CONTRACTS.md](../architecture/CLIENT_SERVER_CONTRACTS.md).
3. If diagnosing a live server issue first, run a bounded log summary:
   ```powershell
   python tools/summarize-server-log.py target-deploy/game-server/log/server_console.log
   ```

---

## Workflow A: Adding or Modifying a Server Mod Setting (with Hub Parity)

1. Declare the `@Property(key = "...", defaultValue = "...")` field in the owning config class registered in `Config.CONFIGS` (`game-server/src/com/aionemu/gameserver/configs/Config.java`).
2. Add the documented default to the owning `.properties` file under `game-server/config/...`.
3. Add the matching **commented-out** entry to `game-server/config/aetherfall-mods.properties` (remember: `aetherfall-mods.properties` loads *after* `mygs.properties`, ships with 0 active overrides so existing installs stay unchanged until edited, and is preserved by `tools/distribution/player_settings.py`).
4. If the setting is player-facing, expose it in `tools/distribution/gui/HubModsConfig.cs` (and presets if appropriate), rebuild `Aetherfall Hub.exe` via `tools/distribution/gui/build-setup.ps1`, and verify **zero unknown keys** against the built GameServer JAR.
5. Note that any config default change only affects installs that didn't already override the key.

---

## Workflow B: Editing Static XML, Script Handlers, or SQL

1. **Static XML (`game-server/data/static_data/`):**
   - Validate every modified XML file against its `.xsd` schema offline (`tools/check-source-static-data.py` or `xmllint`/Python XSD validator).
   - If modifying skill motion times, keep source and deployed resources consistent with [docs/MOTION_TIMES.md](../MOTION_TIMES.md).
   - When delivering to `target-deploy/game-server/`, copy XML files with **fresh mtimes** so `XmlMerger` automatically refreshes its cache on next boot.
2. **Script Handlers (`game-server/data/handlers/`):**
   - Never import classes across the **5 isolated compilation contexts** (`ai`, `instance`, `quest`, `zone`, combined `commands`). Put shared helpers in `game-server/src/` (core JAR).
   - **New chat commands (`admincommands`, `playercommands`, `consolecommands`):** Every handler alias **must** also have a matching access-level entry in `game-server/config/administration/commands.properties` (and delivered to `target-deploy/game-server/config/administration/commands.properties`, e.g., `mane = 0`), or `ChatCommand.getLevel()` aborts `GameServer` startup with `NullPointerException: Missing access level`.
   - Compile modified handlers offline against the freshly built `game-server` + `commons` JARs using `javac -Xlint:deprecation,unchecked -Werror`.
   - Copy modified `.java` handler files with **fresh mtimes** so `ScriptCompilerCache` recompiles them cleanly.
3. **Database / SQL (`MariaDB`):**
   - Keep persistent gameplay/bot state in native SQL (`game-server/dao/`), never JSON/properties shadow files.
   - Update `game-server/sql/aion_gs.sql` (for fresh installs) and use explicit guarded DDL (e.g., `CREATE TABLE IF NOT EXISTS ...`) or documented migration steps where existing databases must upgrade cleanly — Setup patches do not run arbitrary SQL scripts.

---

## Workflow C: Build, Verify & Deliver to Original Dev Server

1. **Build once normally into a fresh external `OutputRoot`:**
   ```powershell
   powershell -NoProfile -File .\tools\build-components.ps1 `
     -Modules game-server `
     -OutputRoot "<AION_DEV_ROOT>/staging/target/<SCOPE-DATE>"
   ```
   *(Include `login-server,chat-server` whenever `commons` or cross-server packets/libraries change.)*
2. **Verify offline:**
   - Confirm Maven `BUILD SUCCESS` and `python tools/build-manifest.py verify ...`.
   - Run only the focused suites matching your change: `python tools/check-source-build.py --only <SuiteName>`.
   - Verify handler `javac` / XSD validation / `javap` checks as applicable.
3. **Deliver to `target-deploy/` (Original Dev only unless Repack was explicitly requested):**
   - Confirm full Windows CIM process enumeration shows `0` running processes for the target JAR before replacing it (owner standing authorization covers starting, stopping, and restarting the original `GameServer` and client: attempt graceful shutdown first, force-terminate only if proven deadlocked/unresponsive).
   - Back up every overwritten file into `<AION_DEV_ROOT>/archives/server/backups/<SCOPE-DATE>/`.
   - Copy exact builder outputs (preserve `mygs.properties`, DB contents, characters, maps).
   - Read back SHA-256 hashes of every copied file, write `receipt.json`, update affected `docs/INSTALLED_MODS.json` entries, add a player-facing line to `CHANGELOG.md` (`## Next update`) if player-visible, run `python tools/distribution/sync_release_text.py check`, update `project-notes/current-state.md`, and promote any new architectural contract into `docs/architecture/`.
