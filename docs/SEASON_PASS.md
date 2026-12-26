# Aetherfall Season Pass

**Solorius Starlight (`2026-christmas`)** is Aetherfall's character-owned 30-level winter Season Pass. The window is a **100% native borderless Aion UI dialog** (`PrivateSeasonPass` in `Plugin/RelicCalc/RelicCalc.pak`, backed by `season_pass_native_ui.h` in `bin64/AionIconBridge.dll`) with **zero HTML, zero CSS, and zero Awesomium/WebKit**. Painted Solorius dark-fantasy key art, themed Free/Premium/Advanced track header frames, filigree reward plates, Aion item-rarity icon sockets (`COMMON` through `MYTHIC`), painted claimed/locked seals, and custom buttons live in `Textures/UI/AetherfallSeasonPass/*.dds` (**74** 100% Power-of-Two 32-bit BGRA DDS textures built in `client-mods/season-pass/build_christmas_art.py`).

Open the outlined gold ticket above Central Market, **Additional Functions → Aetherfall Season Pass**, or enter `/seasonpass`. A background WinHTTP state prefetch runs silently after entering the world so opening the Season Pass renders live data on Frame 1 with zero blank wait, `< 1 ms` native tab/chapter/filter/modal switching, native `WardrobeIcons` item icons (with `EXTRA_ICONS` coverage for account items such as `Aether Palette`), and direct native Aion item tooltips bound onto every interactive reward/finale/history/box widget (`Game.dll` `0x131820` + `0x5ad590`/`0x5ad3f0`).

| Pass | Kinah from character Inventory | Included |
| --- | ---: | --- |
| Free | 0 | Automatically active; 30 festive & utility rewards; all missions |
| Premium | 15,000,000 | Free + Premium tracks + 57-day **Shugo Trade Charter** (`+30%` All XP, `+5%` Central Market net return) |
| Advanced Premium | 35,000,000 | All 3 tracks + 57-day **Shugo Trade Charter** + 57-day **Grace of the Tower** (`+20%` Drop Rate, `+20,000` Market Warehouse) |
| Premium → Advanced | 20,000,000 | Only the price difference; upgrades to full Advanced track & boons |

**Zero instant levels (`advancedLevels=0`):** Every Season Pass level from 1 to 30 is earned strictly through gameplay missions—paid tracks unlock extra rewards and season boons without pay-to-skip level boosts. Already earned paid rewards become claimable immediately after upgrading. Entitlements, progress, and claims are specific to this character and season. Purchases are final and close at the season deadline.

## Active season and missions

The active Solorius winter season (`2026-christmas` — **Solorius Starlight**) runs **6 December 2026 – 31 January 2027**, `Europe/Bucharest` (end-exclusive at `2027-02-01T00:00:00`). Claims remain open through **7 February 2027** (`2027-02-08T00:00:00`). Each level needs 1,000 XP, for 30,000 total. Daily PvE missions alone can finish the track in 28 days; weekly and season milestones accelerate it. PvP is optional.

Credit comes from authoritative gameplay hooks: normal quest turn-ins, solo and nearby group/league NPC kill rewards, successful gathering, completed crafts excluding morphs, enemy-faction PvP kills and elapsed online minutes. Reconnecting cannot repeat the daily login reward. Remaining online across midnight also earns the next day's login credit. Killing creatures more than ten levels below the character does not count. A rival counts once per 30 minutes; same-account and same-faction kills never count, and rival levels must be within ten. One NPC death cannot grant duplicate league credit. Login/playtime progress does not accrue offline.

Daily counters reset at local midnight, weekly counters on Monday, and season counters at the season boundary. Completed missions award XP automatically once per period, without a separate claim click. The grace period displays final mission counters and disables new progression and purchases.

## Rewards, box previews and delivery

There are 90 reworked Solorius Starlight rewards, one per track per level, using verified Aion 4.8 templates and native icons with disciplined anti-handout pacing (no Mythic endgame weapons, tightly capped Omegas, Temperings, Assured Felicitous aids, Ceramium boxes, and Plumes). Milestones highlight festive Solorius headwear, winter outfits, emote/furniture collections, Snowy Radama & Stormwing permanent companions, and class-matched chargeable stigma bundles. Level 30 awards **Dashing Solorius Costume** on Free, permanent **Snowkissed Aetherboard** mount on Premium, and permanent Mythic level-65 **Trillirunerk's Ice Flame Feather** wings on Advanced. Clicking any reward opens the inline native Inspect modal showing full box contents (2×6 paged grid with native icons and live hover tooltips) before claiming. See [reward totals and provenance](SEASON_PASS_REWARDS.md).

`SeasonPassService.snapshot()` caches static box previews per `(itemId, race, playerClass, level)`, includes item `quality` for rarity socket framing, and emits a deduplicated top-level `boxes` map in `/market/pass/state`, keeping JSON payloads compact (~15–18 KB) so all 16 acknowledged 900-byte Rx channels in `season_pass_native_ui.h` deliver full season state in 1–2 ticks.

Individual claim and **Claim Available (N)** deliver each reward as one Black Cloud mail attachment. Claim-all requires enough room for the whole selection within the 200-letter mailbox limit. The claim record, item row, mail, and durable request receipt commit in one transaction. Purchases similarly commit the Kinah debit, entitlement, and account boons cleanly.

## Native JSON API and security

`SeasonPassHttpService` serves **only** the pure JSON API (`/market/pass/state` GET and `/market/pass/action` POST); all legacy HTML/CSS/JS/PNG routes (`/market/pass`, `/market/pass/media/*`) are retired and return `404`. (Shared Account window PNGs moved to `game-server/config/account/media/` owned directly by `AccountHttpService`.)

Requests require an active online game session (`session_id` from `Game.dll + 0x130c8f0`) over the server-owned `aetherfall_web` origin, plus a connection-bound idempotent `request` token for every `POST /market/pass/action` mutation. See [window connections](INGAME_WINDOWS.md).

## Configuration and scheduling a new season

`game-server/config/season-pass/season.properties` defines the season ID, server name, title, subtitle, timezone, dates, XP curve, Kinah prices (`premiumKinah=15000000`, `advancedKinah=35000000`), and boost (`advancedLevels=0`). `missions.tsv` defines targets, cadence and XP. `rewards.tsv` defines all 90 exact items and quantities across 7 columns (`level`, `track`, `item_id`, `count`, `name`, `description`, `class_bundle` = `NONE`/`NORMAL`/`GREATER`/`MAJOR`). `schema.sql` creates five InnoDB tables automatically when the marketplace starts.

To launch a future season after the claim grace period finishes, configure a **new unique ID**, update `season.properties`/missions/rewards, and restart GameServer. Prior-season rows remain preserved in SQL.

## Build and verification

- **Client build (normal cohort):** `python client-mods/aetherfall-core/prepare.py --client "<Aion 4.8 NA>" --output "<fresh external dir>" --update --plugin-only --season-pass-native-update` stages `bin64/AionIconBridge.dll`, `Plugin/RelicCalc/RelicCalc.pak` (+ 5-file signing cohort, including `SeasonPass.xml`, `SeasonPassTheme.lua`, `SeasonPassNative.lua`, `modules_CustomWindows.lua`), all **74** `Textures/UI/AetherfallSeasonPass/*.dds` textures, and refreshed `Mods/InstalledMods.json`.
- **Server build:** `pwsh -File tools/build-components.ps1 -Modules game-server` into a fresh external `OutputRoot`.
- **Offline verification:**

```powershell
python client-mods/season-pass/verify_rewards.py
javac -encoding UTF-8 -cp "game-server/target/classes;target-deploy/game-server/libs/*" -d "<external-dir>/check-classes" game-server/test/com/aionemu/gameserver/services/SeasonPassCheck.java
java -cp "<external-dir>/check-classes;game-server/target/classes;target-deploy/game-server/libs/*" com.aionemu.gameserver.services.SeasonPassCheck
python client-mods/season-pass/verify_native_season_pass.py --client "<Aion 4.8 NA>" --delivery "<staged-dir>"
```

`verify_rewards.py` validates all 90 slots, 33 class stigma bundles, non-empty boxes, permanent pets/mounts/wings, and anti-handout caps. `SeasonPassCheck` verifies active season boundaries, DST resets, 15M/35M Kinah upgrade pricing with `advancedLevels=0`, claim gates, all 90 rewards/icons/qualities, anonymous 403/405 guards, and 404 retirement of legacy HTML/CSS/JS routes. `verify_native_season_pass.py` runs `SeasonPass.xml` + `SeasonPassTheme.lua` + `SeasonPassNative.lua` on the client's real Lua 5.1 widget wrappers across 6 resolutions (`1024×768`..`3440×1440`) and 4 UI scales (`0.8`..`1.5`), proving zero XML static text attributes, universal `scroll_type="invisible"`, borderless dialog flags, all 74 valid POT DDS textures, aligned `SPTrackBg1..3` track frames, direct native tooltip bindings (including `SPModalIconWell` and `SPBoxRow1..12`), zero crest/XP overlap, visible footer & Lv 30 Finale & Unlock Pass cards, rarity wells, claimed/locked seals, and `SPCloseBtn`/`Escape` close handling.
