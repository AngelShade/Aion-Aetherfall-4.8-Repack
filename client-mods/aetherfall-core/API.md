# Aetherfall Core: Lua API for Aion 4.8 addons

Aetherfall Core gives plugin addons (`Plugin/<name>/<name>.pak`) the game data the
stock Lua API does not expose. You don't need to hook the client, read packets or
know any engine internals: call these functions from Lua. Install the core once
(`bin64/AetherfallCore.dll` + `AetherfallCore.lua`); every addon can then use it.

Check availability first. Every function returns `nil` when the core is missing.

```lua
if AFCore and AFCore.Loaded() then ... end
```

## Player and target data

| Function | Returns |
| --- | --- |
| `AFCore.Money()` | Kinah in the bag inventory |
| `AFCore.Exp()` | current XP (within the level), XP needed for the level, recoverable XP, repose current, repose max |
| `AFCore.FPS()` | engine frame rate |
| `AFCore.Unit(unit)` | object id, name, level, hp, max hp, mp, max mp: `"target"` or `"targettarget"` |
| `AFCore.PlayerId()` | the connected player's native object id, or `nil` when unavailable |
| `AFCore.NumAuras(unit)` | buff/debuff count: `"player"`, `"target"`, `"targettarget"` |
| `AFCore.Aura(unit, i)` | skill id, name, level, slot (0 buff, 1 debuff, 2 chant, 3/4 special, 5 boost), native remaining s, total (`nil`), raw remaining ms, effector, time mode |
| `AFCore.SkillName(id)` | localized skill name |

The stock API still covers names, levels, HP/MP, class, zone, map position and
party (`UnitName`, `UnitHP`, `GetZoneText`, `GetPlayerMapPosition`, ...).

Since 1.2.34, `NumAuras` returns `nil` when the bridge/unit data is unavailable,
and `0` only for an available empty list. Use `for i = 1, (AFCore.NumAuras(unit) or 0)`
when an unavailable unit should simply be skipped. Aura remaining time comes directly
from the native effect record; mode `2` means native remaining milliseconds, mode `0`
means no positive timed duration. Untimed effects return `nil` remaining. Original
total duration is not exposed by this native record and always returns `nil`.
No countdown is inferred from observation history or the Windows uptime clock.

`AFCore.Version()` returns protocol version `1` and a string containing the actual
native bridge build, for example `AetherfallCore 1.2.34`.

## Native windows

Camera controls use `AFCore.CameraSetting(name)` for the current and pre-override
native value, and `AFCore.SetCameraSetting(name, value)` to apply a bounded integer
or `-1` to restore Native. Only `"fov"` (60–170) and `"distance"` (5–50) are accepted.
Queries return `nil` and writes return `false` when the installed ABI is unavailable.
These UI-thread calls update the native variable's local numeric/string values;
they do not open the console or run commands. Call on changes, never per frame.

Native windows are addressed by dialog type id. `AFCore.DIALOG` names the common
ones (`basic_status`, `target`, `target_assist`, `party`, `radar`, `start`,
`shortcut`, `shortcut_ctrl`, `shortcut_alt`, `chat`, `chat_input`, `exp_bar`,
`buff_status`, `debuff_status`, `target_buff`, `skill_delay`, `target_delay`).

| Function | Returns / does |
| --- | --- |
| `AFCore.Dialog(id)` | layout name, x, y, width, height (screen pixels), shown, class RVA, instance identity, native flags (movable bit `0x8`). Instance identities are session-only. |
| `AFCore.Rect(id[, widget, kind])` | absolute pixel rectangle, using the client's conversion through all parent containers and native offsets (`kind`: `"itemview"`, `"static"`, `"image"`, `"button"`, `"container"`, `"flygauge"`, `"gauge"`, `"any"`), and effective shown |
| `AFCore.Slot(id, i[, prefix])` | item view `prefix..i` (default `shortcut`): type, template id, id, count, gauge value, gauge max, shown |
| `AFCore.Gauge(id, widget)` | value, max, shown (for example the cast bars' `"delay"`) |
| `AFCore.Text(id, widget)` | text of a static widget |
| `AFCore.SetText(id, widget, text)` | Updates an existing native static label through the stock widget text setter; bounded UTF-8 (256 bytes), resolves the widget on each UI-thread call and skips identical text. Missing labels return false. |
| `AFCore.Move(id, x, y[, w, h])` | moves a native window (pixels), as the engine does; preserves zero-sized canvases such as Target Auras. False means no placement was applied. |
| `AFCore.Backdrop(id, alpha[, widget, kind, recursive])` | Applies a 0–1 multiplier to the selected native skin at drawing time. 1.2.67 covers relative/absolute float-colour and byte-RGBA draw delegates; 1.2.65 missed the byte paths. Zero skips that skin draw; setting 1 releases the selection. Native animation alpha/RGB and widget state remain native; text and item icons are not changed. Defaults to nonrecursive. Buttons, flight and foreground gauges are excluded; explicitly named background gauges are supported. Optional recursion admits named backdrop children only, with depth/node bounds. Retained selections validate the current dialog, path and native class before use. |
| `AFCore.PruneBackdrops()` | Releases destroyed/replaced backdrop selections. A hidden, still-owned widget retains its selection for the first draw on reopening; active geometry pins remain held. Called before refreshing visible opacity settings. |
| `AFCore.ClearBackdrops()` | Releases all backdrop selections when the interface is disabled or the character leaves/changes. Native colours were never overwritten, so no colour restoration is needed. |
| `AFCore.SetShown(id, on)` | shows or hides a native window |
| `AFCore.WidgetShown(id, widget, on)` | shows or hides one widget of a native window by path (core 1.3.8); false when it does not exist |
| `AFCore.Portrait(id, host[, source])` | Core 1.3.22: `host` is a supported addon Container. Creates/reuses its native-owned `Model` child through the native XML factory (portrait camera, proportional viewport sizing); only the host is pinned. Numeric source is the expected selected object ID, for NPCs, players and bots, with visible player gear; string source retains the cached party-bot look. Nil clears without creating a child. False plus reason 1–9 for target/model failures or 10–15 for host/owner/XML creation failures. Player and NPC identities never resolve by display name. |
| `AFCore.UnitClass(unit[, name])` | Core 1.3.22: class ID 0–16 and native localized class name. `unit`: `player`, `target`, `targettarget`, or `party` with its row's member name. Nil for NPCs, unresolved entities or unknown party members. Target classes require a matching native character entity, not an unchecked snapshot fallback. |
| `AFCore.PartyFrames(on[, refresh])` | Retains the existing native party-overlay attachment. Core 1.3.22 `refresh=true` invokes the saved native aura-layout delegate once after changed row geometry, without reacquiring the owner or scanning UI dialogs. |
| `AFCore.Translate(text)` | the selected language pack's caption for an exact English caption or format string, else the text itself (core 1.3.18); also `AFTranslate` |
| `AFCore.Scale()` | engine UI scale, screen width, screen height (pixels) |
| `AFCore.ModPath(name)` | path under `Mods/AetherfallUI/`, whatever the client's working folder |
| `AFCore.Cursor()` | mouse x, y (screen pixels), left button down, Shift down, right button down, Ctrl down, Alt down (Core 1.3.104; backward-compatible); nil when the game is not in front. |
| `AFCore.Wheel([owner])` | Core 1.3.105: atomic per-owner `WM_MOUSEWHEEL` notch delta (`>0` up, `<0` down, `0` none). Omit `owner` for `'AFUIOptions'` (backward-compatible). Supported owners: `'AFUIOptions'`, `'PrivateSeasonPass'`, `'PrivateWardrobe'` (inside `WardrobeScroll` and strictly outside `WardrobePreviewFrame` so 3D zoom stays owned by `wardrobe_mouse.h`), and `'DlgNewMap'` (inside visible `af_codex_panel`). Auto-cleared per owner when its surface closes. |
| `AFCore.KeyPoll([owner])` | Core 1.3.105: atomic per-owner bitmask of latched UI keys (`1`=Enter on focused EditBox, `2`=Left, `4`=Right, `8`=Up, `16`=Down while `AFUIMovers` is open and no text box has focus, `32`=Shift). Omit `owner` for `'AFUIOptions'`/`'AFUIMovers'` (backward-compatible); `'PrivateWardrobe'` latches Enter in `PrivateWardrobe`/`WardrobeConfirm`; `'DlgNewMap'` latches Enter in `af_codex_panel`. |
| `AFCore.ShowLocation(map, x, y, z)` | Core 1.3.104: opens the World Map and pans/pins the requested world coordinate via `codex::show_location`. |
| `AFCore.TriggerInteract()` | Core 1.3.104: triggers the nearby `[F]` interact action (`Talk`/`Loot`/`Gather`/`Use`) directly on the UI thread. |
| `AFCore.ToggleDialog(id)` | Core 1.3.104: toggles one allowlisted native game window (`27, 30, 31, 174, 184, 193, 229, 322, 333`) via Game.dll's prolog-guarded dispatcher (`0x952ce0`). |
| `AFCore.Clipboard([text])` | Core 1.3.104: UI-thread Win32 UTF-8 clipboard writer (with `text`, max 32 KiB) or reader (no argument, returns UTF-8 string or `nil`). |
| `AFCore.ActionInteract()` / `SetActionInteract(key, on)` | Query (`autoTarget`, `nearbyInteract`, `dialogKeys`) or toggle Aion 2 forward auto-target, nearby `[F]` interact, and BDO NPC dialogue hotkeys. |
| `AFCore.InteractPrompt()` | Nearby interactable prompt state (`active`, `verb`, `name`, `distance`, `actionCode`, `objectId`). |
| `AFCore.BotBinds()` | Pipe-delimited live Companion Command keybinds from native `Options -> Key Mapping`. |
| `AFCore.PluginSlots()` | Active stock plugin dialog slot capacity (`20`, `0x20e..0x221`) and expansion flag (`0`). |
| `AFCore.DestroyDialog(name)` | Core 1.3.110+: queues/runs UI-thread-safe teardown of a non-HUD plugin dialog (`0x20e..0x221`); returns `true` if queued/destroyed, `false` otherwise. |
| `AFCore.PluginSlotStats()` | Core 1.3.110+: live slot counters `used, total, free, destroyed_count` (`total == 20`). |
| `AFCore.SaveFile(name, text)` | writes `Mods/AetherfallUI/<name>` (`[A-Za-z0-9_.-]`, ending `.cfg`, at most 32 KiB); true when written |

Plugin Lua dialogs use pixels divided by `GetUIScale()`. To place your frame on a
native widget, call `AFCore.Rect` and divide each value by `GetUIScale()`.
The shown results of `Rect`, `Slot` and `Gauge` include the owning dialog and all
parent containers, so locally shown content under a hidden bar/container is false.

## Window budget: 20 stock slots for all plugins (`plugin_dialogs.h`)

Stock Aion gives every plugin together **20 window slots** (`0x20e..0x221` inside `g_Dialogs[0..0x224]`, checked via `AFCore.IsPluginSlot(id)` and `AFCore.PluginSlots()`). Slots `0x206..0x20d` are stock Character Creation dialogs (`create_char_preset_dialog`..`create_char_edit_dialog`), `0x1bc..0x1e8` are reserved by stock `UIMessageBox` (`0x9542f0`/`0x52c72e`), and `0x1e9..0x1eb` by `0x536020`.
The Interface uses **6 always-mounted startup HUD dialogs** (`AFHTop`, `AFHChat`, `AFHMap`, `AFHFrames` incl. `AFHTargetDPFill`, standalone interactive `AFHEvent`, and standalone interactive `AFHInteract`) plus `PlayerBotBar` and 4 shared/auto-probe WebView hosts (`PrivateWarehouse`, `PrivateCashShop`, `PrivateJourney`, `PrivateCompanions` incl. Account mode) = **11 permanent slots** (leaving **9 free stock slots** for lazy panels; 476 startup widgets, `-88%` vs 3,979). Rarely-opened dialogs (`AFUIOptions`, `AFUIMovers`, `PrivateSeasonPass`, `PrivateWardrobe` with inline `WardrobeConfirm`, `RelicCalc`, `PlayerBotPull`) live in `core/DialogPool.lua` (`AetherfallLazy.lua` / `PlayerBotBar.lua`), load on demand, and undergo slot-budget LRU eviction via `AFCore.DestroyDialog(name)` when `free <= 2` (`AFCore.PluginSlotStats()`). `AFHTop` (`modules/Lifecycle.lua`) owns RelicCalc's single shared `0.05s` `ADDON_TIMER`, `PrivateMenus_Register()`, and `BrokerSwap.Tick()`.
Still group repetitive frames (movers, unit-frame parts, option cells) inside one window as child widgets instead of one window per frame, and drag them with `AFCore.Cursor()`.
`/afcore` lists the slots in use.

## Writing a plugin that loads

The client's plugin loader aborts a whole XML file at the first attribute it does
not know. Use only this vocabulary (taken from plugins that load):

- `Dialog`: `name`, `frame`, `text`, `preset`, `flag`, `title_height`, `title_offset`, `close_preset`, `close_offset`, `shadow_offset`
- `Widget`: `type`, `style`, `name`, `frame`, `preset`, `flag`, `text`, `font`, `tooltip`, `HAlign`, `scroll_type`
- dialog flags: `title`, `close`, `not_visible`, `not_movable`; static widgets: `not_active;truncate;not_multiline;not_wordwrap`
- `Scripts` with `OnLoad`, `OnEvent`, `OnClick`

Register events with `dialog:RegisterEvent('ADDON_TIMER')` (RelicCalc's shared
20 Hz one-shot chain). Consumers never call `SetTimer`/`ResetTimer`; the existing
Wardrobe owner controls the single chain and recovers it on world entry. An
explicit editor request may call `WardrobeNative_ResumeTimer()` to replace a
lost chain without adding another. `WardrobeNative_TimerStatus()` returns its
tick count, resume count and last timer-body error. Set `g_AddonName` in every
handler. Slash commands: `SlashCmdList.NAME = fn; SLASH_NAME1 = '/cmd'`. Use distinctive
names such as `/afcore`: in game, short ones such as `/aui` and `/ec` never reached
their handler (the native chat parser appears to claim them).
The client's Lua `io` can open and read files but has no `write`. Save settings with
`AFCore.SaveFile` and read them back with `io.open(AFCore.ModPath(name), 'r')`.
`SaveValue` only accepts the game's social keys.

`/afcore` prints everything above for the current character, plus a diagnosis of
which interface parts loaded.

## Window control (core 1.2.16 and later)

All positions are screen pixels (the engine's screen size from `AFCore.Scale()`).

| Function | What it does |
|---|---|
| `AFCore.Move(dialog, x, y[, w, h])` | Native SetRect of a game window (top-left, optional size). |
| `AFCore.Pin(dialog, x, y[, mode, clamp, w, h, widget, kind])` | Keeps a window (or one of its widgets) at a spot whenever the game re-places it, applied at once. Modes: 0 top-left, 1 top-right, 2 bottom-left, 3 bottom-right corner at x,y; 4 beside the mouse (x,y offset); 5 off screen. `clamp` keeps it on screen; `w,h` above 0 replace the game's size. `widget` is a name, `"#n"` (the dialog's n-th child) or `"#n/name"`; `kind`: `"button"`, `"container"`, `"itemview"`, `"static"`, `"flygauge"`, `"any"`. `AFCore.Pin(dialog, nil x6, widget)` releases one pin, `AFCore.Pin()` all. Widget spots are relative to their parent. |
| `AFCore.PinInfo(dialog[, widget])` | pinned, SetRect calls caught, times the game recreated the window, shown. |
| `AFCore.Event()` | Native 1.3.31. The World Event around the player, or false: active, chain, stage, objective, count, progress (0-1), seconds left, medal (`G`/`S`/`B`/`-`), icon key, group, shield, outcome, map, x, y, z. Cached; the native worker asks the server only while quest 14979 is in the journal. |
| `AFCore.PinRestore(dialog)` | Native 1.3.28. The bridge keeps the rect each object had before its first size (`w,h` above 0) or off-screen (mode 5) pin, beyond the pin itself. This gives the dialog back that size and its widgets that size and spot, also when an earlier interface session left them resized (the plugin's Lua restarts on a re-login, the dialogs do not). Those widget pins are dropped; the dialog's own pin keeps its spot and stops sizing. Returns how many rects changed; nil on an older native build. |
| `AFCore.TipPin(template, wmode, wx, wy, umode, ux, uy, clamp)` | Configures world/UI placement of live outer tooltips. Pass `0` to apply both policies before any named template exists (native 1.2.70); this is the normal placement path. Named shared `tooltip_proto` calls remain supported; skill templates remain untouched inner layouts. Modes match `Pin`, with -1 meaning native placement. Both native modes release the guarded class hooks. |
| `AFCore.Gaps(dialog, on)` | The window takes the mouse only over its pinned widgets (the start menu's spread-out buttons). |
| `AFCore.HitTest(dialog, x, y)` | Whether the window takes the mouse at that point, as the game asks it. |
| `AFCore.Movable(dialog, on)` | The native "movable" flag: drag the window by its frame (the world map). |
| `AFCore.SetShown(dialog, on)` | Native show/hide. |
| `AFCore.Dialog(dialog)` | layout name, x, y, w, h, shown, class (vtable RVA), session-only instance identity, native flags (`0x8` movable). The original seven return fields retain their order. |
| `AFCore.PopupOwner(dialog)` | Read-only owner dialog type for a verified native popup menu; nil for other classes or an unavailable owner. Does not create, move or hook windows. |
| `AFCore.Cursor()` | mouse x, y, left down, Shift, right down, Ctrl, Alt (nil when the game is not in front). |
| `AFCore.Command(text)` | One line through the chat box as if typed and sent, e.g. `"/say .broker"`. |
| `AFCore.SaveFile(name, text)` / `AFCore.ReadFile(name)` | Bounded `name.cfg` files in `Mods/AetherfallUI`. |

`/afcore test` runs these against the live game and prints PASS/FAIL lines; `/afcore watch`
lists every game window that opens during 15 seconds with its class (to identify windows such
as tooltips).

## Complete resource catalogue and live widget tree (1.2.51)

`AFCore.UI` contains generated `layouts`, `presets`, `skins`, `nativeTypes`,
`widgetTypes` and per-resource `sources` hashes. Definitions remain available
when a window is closed. Base, English, HUD1/HUD2 and plugin variants remain
separate. A definition's `nativeIds` is empty when native mapping is unverified;
the catalogue is not a claim that every definition creates a dialog slot.

- `AFCore.Layouts([name])`: sorted resource records (`key`, `definition`). Each
  definition includes its source, root attributes and widgets with ordinal
  `path`, `parent`, attributes and direct skin references. Preset child
  declarations remain in their own definitions; live enumeration includes
  instantiated and dynamically added controls.
- `AFCore.FrameCatalog()`: verified movable native previews derived from this
  catalogue, preferring the active English ordinary-window layout.
- `AFCore.FindDialogs([name])`: current matching native slots, without opening
  any window or retaining instance pointers.
- `AFCore.Widget(id[, path[, childIndex]])`: one live node, or its direct child.
  Returns a table with `name`, native numeric `type`, `flags`, `localRect`,
  screen `rect`, and effective `shown`; unavailable nodes return nil.
- `AFCore.Children(id[, path, first, limit])`: at most 64 direct children per
  call, with ordinal paths and a next-page index. Stop when no next page exists.

A plain name retains native recursive lookup. A path such as `#4/btn_zoom`,
`#4/#1`, or `item_shop_container/item_shop` follows exact parent relationships.
Duplicate sibling names require ordinal paths. Rect, Pin, Backdrop and sparse
hit testing use the same resolver. Their kind argument also accepts a verified
numeric widget type from `Widget`; unknown kind strings do not become gauges.
Geometry uses the existing native coordinate conversion and effective visibility.
Inspection performs no layout, painting or window creation.

`/afcore ui` summarizes the catalogue. `/afcore inspect 14 #4/btn_zoom` reports
one current control and a bounded child list. The build's external
`ui-registry-report.json` records counts, unresolved mappings and source parse
issues. The shipped English Gatha file has mismatched `preset` tag case; the
catalogue records its case-only parse normalization without changing that file.
