# How-To: Safe Client Hook, Lua, PAK & Asset Delivery

> **Diátaxis How-To.** Step-by-step recipe for changing `AetherfallCore.dll`, Lua HUD modules, `data.pak`, `ui.pak`, `RelicCalc.pak`, or loose client artwork without breaking `Game.dll`, signatures, icons, or Launcher guards.

---

## Before Editing

1. Complete [PRE_EDIT_CHAIN_TRACE.md](PRE_EDIT_CHAIN_TRACE.md).
2. Read the exact affected section in [CLIENT_RUNTIME_AND_HOOKS.md](../architecture/CLIENT_RUNTIME_AND_HOOKS.md) and [CLIENT_ASSETS_AND_GUARDS.md](../architecture/CLIENT_ASSETS_AND_GUARDS.md).
3. If your work involves `Game.dll` addresses, verify them against:
   - External code map `<AION_DEV_ROOT>/reconstruction/GameDll-map-*/START_HERE.md` (local path in `project-notes/current-state.md`)
   - Live `<ORIGINAL_CLIENT>/bin64/Game.dll` bytes (read-only).

---

## Workflow A: Adding or Modifying a Native Hook in `AetherfallCore.dll`

1. **Never add a PE section to `Game.dll`** (0 spare headers remain). Implement the hook as a self-contained header under `client-mods/aetherfall-core/<feature>.h` and wire it in `aetherfall_core.cpp`.
2. **Guard every patch site byte-for-byte:** Before calling `VirtualProtect` to write a runtime relay, verify the exact original bytes at the target RVA. Fail gracefully (log/counter, no crash) if bytes do not match.
3. **Prefer Win32 `SetWindowSubclass` over `.text` hooks** for discrete keyboard/mouse events (`WM_KEYDOWN`/`WM_CHAR`/`WM_KEYUP`), and remember that `W`/`A`/`S`/`D`/`Up`/`Down` movement polls `GetAsyncKeyState` via `0x625d5 -> 0x171ee0`.
4. **Update offline native verifiers:** Add byte-guard & safety assertions to `verify_action_interact.cpp` / `verify_interact_hwnd.cpp` (or a focused verifier) and compile with MSVC `/W4 /WX`.
5. **Build externally (DLL-only when Lua/PAKs didn't change):**
   ```powershell
   python client-mods/aetherfall-core/prepare.py `
     --client "<ORIGINAL_CLIENT>" `
     --dll-only `
     --output "<AION_DEV_ROOT>/builds/<SCOPE>"
   ```
6. **Verify client closure & install via guarded installer:**
   - Confirm full Windows CIM process enumeration shows `0` `aion.bin`, `aion.exe`, and `Aetherfall Launcher.exe` processes.
   - Run `client-mods/aetherfall-core/install.py` pointing at a fresh backup folder under `archives/client/backups/<SCOPE>/`.
   - Confirm standing checks (`graphics`, `custom-quests`, `interface` `rc=0`) and on-disk SHA-256 readback.
7. **Update living docs:** Register any new header or proven RVA in [CLIENT_RUNTIME_AND_HOOKS.md](../architecture/CLIENT_RUNTIME_AND_HOOKS.md) and run `python tools/check-docs.py`.

---

## Workflow B: Editing `aetherfall-core` Lua Modules or Startup XML

1. Follow the strict layer contract in [client-mods/aetherfall-core/ARCHITECTURE.md](../../client-mods/aetherfall-core/ARCHITECTURE.md):
   - No shared mutable state across modules; declare every setting in `defaults` (undeclared `M.db` fields raise runtime errors).
   - Register new Lua files in `client-mods/aetherfall-core/load_order.json` (103+ files; flattened on build).
   - Drive regression tests through shipped XML `OnClick`/`OnEvent` + shared timer (`tests/lint.py`, `tests/packaging.py`, `tests/unitframes.py`, `tests/options.py`, `tests/isolated.py`, `measure_calls.py`; run `tests/trace` for shared Core/DB changes).
2. **Build plugin-only externally:**
   ```powershell
   python client-mods/aetherfall-core/prepare.py `
     --client "<ORIGINAL_CLIENT>" `
     --update --plugin-only `
     --output "<AION_DEV_ROOT>/builds/<SCOPE>"
   ```
3. **Install full 5-file signing cohort together** (`RelicCalc.pak`, `RelicCalc.pak.sig`, `Addon.key`, `bin32/bin32.pak.sig`, `Data/func_pet/func_pet.pak.sig`; never modify `Pub.key`), verify RSA/SHA-1 signatures, and confirm standing checks pass.

---

## Workflow C: Editing `L10N/enu/data/data.pak`, `game.pak`, `ui.pak`, or Loose DDS Art

1. Always use the shared codec (`client-mods/expanded-warehouse/codec.py`) and preserve exact compressed bytes of untouched archive members.
2. Always resolve new UI labels/tooltips through **English string-table keys** (`client_strings_ui.xml`) — never raw literal text (can display as `???`). For non-English locales, update the source language pack (`client-mods/launcher/<lang>/`), never a composed output archive.
3. **Refresh dependent indexes & guards in the same delivery:**
   - UI archive (`ui.pak` / `game.pak` / UI XML) changed → run `python client-mods/native-icon-bridge/prepare_ui_art.py --client <client> --verify`.
   - Item/skill icon archive changed → run `python client-mods/native-icon-bridge/prepare_index.py` for `bin64/AionIconBridge.index`.
   - `page_screen` or `Game.dll` touched → verify `dxvk/client_ownership.py` Schema 2.
   - New loose `Textures/UI/Aetherfall*/*.dds` added → register in `tools/distribution/client_assets.py` so Repack sync includes them.
4. Run Launcher final writers/checks (`--custom-quests-sync`, `--aetherfall-interface`) and record final hashes **after the final writer completes**.

---

## Final Reporting Checklist
- Separate **(a) offline verification**, **(b) installed on-disk hash readbacks & receipt path**, and **(c) pending live in-game acceptance** for the owner.
- Add a player-worded bullet under `## Next update` in `CHANGELOG.md` for player-visible changes (skip for internal-only diagnostics) and run `python tools/distribution/sync_release_text.py check`.
