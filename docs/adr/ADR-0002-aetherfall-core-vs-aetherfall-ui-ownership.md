# ADR-0002: Ownership Split Between `aetherfall-core` and `aetherfall-ui` (and Startup XML)

* **Status:** accepted
* **Date:** 2026-12-07
* **Scope:** Client UI (`client-mods/aetherfall-core/`, `client-mods/aetherfall-ui/`, `client-mods/launcher/`)

## Context and Problem Statement
Two folders under `client-mods/` both describe "Aetherfall Interface":
1. `client-mods/aetherfall-ui/` was built first for the switchable UI colour skin (`Mods/AetherfallUI/`, `/aui` early HUD, `profile-*.cfg`).
2. `client-mods/aetherfall-core/` evolved into the full modular Core DLL + Lua 5.1 interface (`/afui`, 103 files in `load_order.json`, `ui-<sha1>.{0,1}.cfg`, `afui-account.{0,1}.cfg`).
In addition, `aetherfall-core/ARCHITECTURE.md` historically claimed that `AFUIOptions` was built lazily via `AFUI_LAZY` with no options dialog in startup XML, whereas live `prepare.py:screens()` emits `AFUIOptions`, `AFUIMovers`, and `AFHFrames` in startup XML so native clicks, keyboard input, and `Escape` work reliably.

## Decision Drivers
* Eliminate confusion over which directory owns the active Lua HUD vs the switchable UI skin.
* Ensure documentation matches the real XML input/lifecycle path shipped by `prepare.py`.

## Decision Outcome
1. **`client-mods/aetherfall-core/`** is the sole active owner of the native bridge (`AetherfallCore.dll`), modular Lua 5.1 HUD, unit frames, action bars, movers, options window, profiles, and Aion 2 UI adaptations.
2. **`client-mods/aetherfall-ui/`** owns the switchable UI texture/colour skin package (`Mods/AetherfallUI/` applied by `Aetherfall Launcher.exe --aetherfall-interface`). Its historical `/aui` HUD plugin code is retained only for reference/compatibility and must not receive new HUD features.
3. **Startup XML shells (`AFUIOptions`, `AFUIMovers`, `AFHFrames`)** remain in startup XML emitted by `prepare.py:screens()`, while `core/Config.lua` evaluates `options/*.lua` option-tree factories lazily on demand.

### Consequences
* **Good:** Clear single ownership for both skin recolouring and Lua runtime; native `Escape`/keyboard/click routing remains reliable without late-created shell bugs.
* **Trade-offs / Guardrails:** Any future proposal to defer XML shell creation requires a live native input proof (clicks, keyboard, Escape) and queue-budget verification via `measure_calls.py`.
