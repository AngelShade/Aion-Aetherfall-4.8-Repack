# Pre-Edit 5-Point Chain-Trace Gate (Mandatory Runbook)

> **Diátaxis How-To.** Run this 5-point gate **before** proposing or writing any code, XML, PAK, config, or build edit anywhere in the repository. It exists specifically to eliminate "assumed how it works" bugs across client, server, launcher, Hub, and repack boundaries.

---

## The 5 Mandatory Checks

### 1. Real Entry Point & Full Execution Chain
- Start at [docs/INDEX.md](../INDEX.md) and open the matching `docs/architecture/*.md` map.
- Trace from the **real shipped entry point** through live code — never assume a sibling path is the owner:
  - **Client input:** Is this discrete (`WndProc 0x562b0 -> 0x170e20`, `kind=0`) or continuous hold-polling (`0x625d5 -> 0x171ee0`, `kind=3`, bypasses `WndProc`)?
  - **Client Lua/XML:** Does the shipped XML `OnClick`/`OnEvent` and Wardrobe timer actually route to this callback (`RelicCalc.pak`), or does a direct Lua call bypass real input?
  - **Client native state:** Which `PlayerChar` / `CGame` / `UIDialog` function *actually* dispatches this state (e.g., `UpdateStateTalk 0x54690`, not `0x652f0`)?
  - **Server:** Does the request enter via NIO packet (`CM_*`), embedded HTTP (`MarketplaceService :8091`), a scheduled `ThreadPoolManager` task, or a dynamic script handler?

### 2. Owner, State Machine, Thread & Lifetime Invariants
- **Client Native C++:**
  - Verify exact RTTI class & vtable size before any virtual call (`UIScreen [0x1378e58]` has only 4 slots; `0x200c` is `UIExtensible`, not an editbox).
  - Never cache raw `UIButton*` across frames (`UIHTMLView::SetHTML` frees them; `readable()` passes on freed CRT heap `0xCDCDCDCD`).
  - Never pass interior string pointers into `UIButton::SetText (0x4a52a0)`.
  - Keep all widget/CVar access on the **UI thread**; keep HTTP/disk I/O off the UI thread.
  - Check whether an existing owner already enforces this policy (keybinds → native `Options -> Key Mapping`; tooltips → `tooltip_classes.h`; opacity → `backdrops.h`; movers → `AF.Movers`).
- **Server Java:**
  - Respect single-NIO-thread safety (`NIO_READ_WRITE_THREADS == 1`) and isolate blocking HTTP/SQL work on `"WebUI-HTTP"`.
  - Respect the **5 isolated handler contexts** (`ai`, `instance`, `quest`, `zone`, `commands`) — never import across handler contexts.
  - Respect native MariaDB SQL ownership (never create JSON/properties shadow databases for persistent bot/player state).
  - Respect owned-alt preservation rules vs generated world bots.

### 3. Shared-File Writers, Hash Guards & Signatures
Check [CLIENT_ASSETS_AND_GUARDS.md](../architecture/CLIENT_ASSETS_AND_GUARDS.md) before touching any shared file:
- **`Game.dll`:** Zero spare PE section headers remain; check `dxvk/client_ownership.py` (Schema 2) & `transmog-menu/graphics_compat.py`.
- **`Plugin/RelicCalc/RelicCalc.pak`:** Must ship the complete **5-file signing cohort** (`RelicCalc.pak`, `.sig`, `Addon.key`, `bin32.pak.sig`, `func_pet.pak.sig`; never touch `Pub.key`) and preserve exact compressed bytes of untouched members.
- **`L10N/enu/data/data.pak` / `Data/ui/game/game.pak` / `Textures/ui/ui.pak`:** Check `Mods/GraphicsMenu` (`page_screen`), `Mods/AetherfallUI` SHA-256 stamps, Launcher `--language-sync` / `--custom-quests-sync` / `--aetherfall-interface`, English string-table keys (`???` risk), and rebuild `bin64/AionUiArt.index` (`prepare_ui_art.py --verify`) or `bin64/AionIconBridge.index` (`prepare_index.py`).
- **Server configs & static XML:** Check config override order (`defaults -> mygs.properties -> aetherfall-mods.properties -> active events`), copy XML/handlers with **fresh mtimes** for `XmlMerger`/`ScriptCompilerCache`, and validate XSDs.

### 4. Cross-Boundary Contract Impact
Check [CLIENT_SERVER_CONTRACTS.md](../architecture/CLIENT_SERVER_CONTRACTS.md):
- Does this change affect **talk distance**, **slot caps** (`189/288/360/540`), **skill IDs (`5000..6655`)**, **motion times**, **custom quests**, **keymap persistence**, **web-session handshake**, **`aetherfall-mods.properties` ↔ `HubModsConfig.cs`**, **localized search**, **`tools/distribution/client_assets.py`**, **`player_settings.py`**, or **`CHANGELOG.md` `## Next update`**?
- If yes, plan and verify **both sides** of the contract in the same task (or explicitly record the remaining coupled side).

### 5. Living-Doc Promotion (Anti-Drift)
- Whenever your work proves a **new `Game.dll` RVA, vtable layout, state transition, hook header, HTTP route, config key, or cross-system constraint**, update the matching canonical file under `docs/architecture/` **in the same change** — never leave structural discoveries buried only inside `project-notes/current-state.md`.
- Run `python tools/check-docs.py` before finishing.
