# ADR-0001: Native Client Hooks in `AetherfallCore.dll` & Win32 `SetWindowSubclass`

* **Status:** accepted
* **Date:** 2026-12-07 *(codifying established architecture from `AetherfallCore` 1.2–1.3.58)*
* **Scope:** Client (`bin64/Game.dll`, `bin64/AetherfallCore.dll`, `client-mods/aetherfall-core/`)

## Context and Problem Statement
`bin64/Game.dll` is a protected 64-bit PE32+ Aion 4.8 NA binary (image base `0x10000000`, Themida sections `edvvzuuy`/`isizrpai`). Cumulative client mods (`.aicons`, `.agfx`, `.asb`, `.mkt`, `.rlogin`, `.rreturn`) have exhausted **all spare PE section headers** (11/11 sections occupied). Furthermore, static on-disk `.text` patching of `Game.dll` breaks `Mods/GraphicsMenu` Ownership Schema 2 hashes, requires updating active/package/restore images together, and proved fragile for input interception (`0x29400` call-site patching).

## Decision Drivers
* Preserve byte-identical on-disk `Game.dll` across ongoing client feature work (zero hash churn for `GraphicsMenu` / `Renderer` guards).
* Intercept discrete keyboard/mouse events ahead of `Game.dll`'s `WndProc (0x562b0)` without touching `.text` on disk.
* Allow rapid, reversible DLL-only rebuilds (`prepare.py --dll-only`) with deterministic offline byte-guard verification.

## Considered Options
1. Continue appending static PE imports / new sections to `Game.dll` per feature.
2. Consolidate all new native runtime hooks into `bin64/AetherfallCore.dll`, using Win32 `SetWindowSubclass` for discrete UI input and byte-guarded runtime `VirtualProtect` relays for engine internals (`0x625d5 -> 0x171ee0`, `0x546db`, `0x6fc803`, etc.).

## Decision Outcome
**Option 2.** `Game.dll` retains its frozen static import cohort (`AionIconBridge.dll`, `AionGraphicsMenu.dll`, `AionSpeechBubbles.dll`, `AionMarketShortcut.dll`, `AionRememberLogin.dll`, `AionLootRoll.dll`, `AetherfallCore.dll`). All new native capabilities live in modular C++ headers inside `client-mods/aetherfall-core/` compiled into `bin64/AetherfallCore.dll`.

### Consequences
* **Good:** On-disk `Game.dll` stays untouched; `prepare.py --dll-only` delivers reversible 2-file updates (`AetherfallCore.dll` + `InstalledMods.json`); every hook verifies exact original bytes before patching.
* **Trade-offs / Guardrails:** Because runtime hooks share one DLL and target closed-source internals, every hook header MUST be registered in [CLIENT_RUNTIME_AND_HOOKS.md](../architecture/CLIENT_RUNTIME_AND_HOOKS.md) and validated by `/W4 /WX` offline byte-guard tests (`verify_action_interact.exe`, `verify_interact_hwnd.exe`).
