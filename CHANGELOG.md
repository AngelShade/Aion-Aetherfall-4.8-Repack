# Aion Aetherfall 4.8 Repack — Changelog

## Next update

Fixes for Share Mode windows, Central Market startup, enemy bot spawn protection, Companions faction filtering, and Balaurea Flight Transporters.

### New

### Improved

- Moved the Login Theme option from Sound Options to Options -> System Settings (below NCPing).
- Improved Chanters using Rage Spell to focus on damage and buffs over healing, and DPS Chanters to use Attack Speed scrolls.

### Fixed

- Fixed Flight Transporters in Sarpan, Tiamaranta, Katalam, and Danaria moving only the camera and leaving characters stuck hovering at departure.
- Kept the standard glowing blue circular Quit, Options, Create, Delete, and Restore buttons on the login and character select screens in Aion 2 mode (removing the blank grey Quit circle and unframed icons), and retried transient startup atlas loads so fresh launch and reconnect look identical.

- Fixed in-game web windows opening as a white page on first open in Share Mode until closed and reopened.
- Fixed Central Market failing to start on fresh databases or older upgrades with an unavailable error.
- Fixed enemy bots staying transparent and untargetable while moving, casting, or attacking after teleporting or reviving.
- Fixed PvP kill quests stopping on enemy bot kills when Bots Count as Players in PvP is turned off.
- Filtered the Companions roster, saved parties, and recycling targets to your active character's faction (showing a note when other-faction companions or saved parties are hidden on the account), and updated recruitment refusals to report the exact reason (such as a faction mismatch).

## 0.98.34 - World Map Codex fix for shared servers and server library sync (2 January 2027)

World Map Codex now connects properly on shared servers, with unified server libraries and updated Central Market item icons.

### Fixed

- Fixed World Map Codex showing a missing window connection error on shared servers and when loading before the window bridge initializes.
- Unified shared server libraries across Login, Game, and Chat servers and added missing Central Market item icons.

## 0.98.33 - Elementis Forest and Argent Manor return with a Share Server fix for hosts (2 January 2027)

Elementis Forest and Argent Manor return with a Share Server fix for hosts.

### New

- Restored Elementis Forest and Argent Manor in Sarpan for level 57+ alliances of up to 12, along with their quests, rewards and companion paths.

### Fixed

- Fixed companions disappearing from the chamber when you approach Slave Akhbana in Beshmundir Temple.
- Fixed a server startup error when daily fortress sieges include midnight.
- Fixed connecting to your shared server from the host PC. Choose **Use Local Login** in the Hub on routers without NAT loopback.

## 0.98.32 - Share Server in the Hub and secure in-game windows for friends (1 January 2027)

Share Server in the Hub and secure in-game windows for friends.

### New

- Open Servers in the Hub and choose Share Server. Once the checks pass, copy the address and send it to your friends.
- Friends can join through the updated launcher with your address and login port. First login creates their account when automatic registration is enabled.

### Improved

- In group Raksang, nearby companions on Follow or Passive can follow you through the Mirrors of Projection.
- Companions hold damaging attacks while Illusion Master Sharik reflects damage.

### Fixed

- Central Market, Shop, Companions and other in-game windows can now connect securely to a shared server without a separate app.

### For server hosts

- Update the full repack and each guest client. Share Server needs a public IPv4 address. Anyone who reaches your address can try to join.
- The Hub checks TCP 2106, 7777, 10241 and 8443 by default. Routers without UPnP need manual forwarding. Keep HTTP port 8091 private.
- Stop Sharing restores your previous settings and removes the rules the Hub created. Earlier and manual forwards remain in place.

## 0.98.31 - Enhancement Altar, group Raksang, and fixes for Central Market, Wardrobe, and companions (1 January 2027)

Enhancement Altar, group Raksang, and fixes for Central Market, Wardrobe, and companions.

### New

- Open Enhancement from Additional Functions to enchant and temper gear, socket Manastones, amplify +25 gear, or retune it with scrolls.
- The altar shows your success rates, Blessing Stacks, Stored Blessings, Guarantee progress, and Empyrean Ward protection. It uses Aion item icons and enchantment sounds.
- Right-click enchanting and tempering share Blessing Stacks, guarantee progress, and the +10 safety floor; Empyrean Ward protection applies inside the Enhancement Altar.
- The altar updates when your inventory or Kinah changes.
- Enter group Raksang from Satrakand at level 56. Follow quests through Raksha’s prison, then return to Sarpan for rewards.

### Improved

- Central Market opens faster, responds more quickly to searches and filters, and loads item icons as you browse the catalog.

- Playerbots have walking routes for group Raksang and 18 other maps. Companions can load routes on large maps that previously exceeded their memory limit.

### Fixed

- Fixed a client crash that could occur when Central Market opened with an oversized browser window.
- Gear, stones, and supplements now sit inside their painted altar sockets. The upgrade chance, stored Blessings, and result have dedicated panels.
- Gear, stones, and supplements now display their original Aion icons in the Enhancement Altar.
- Trying on Wardrobe skins keeps your category. Selected cards update, and locked skins show when you need an Appearance Unlock item.
- Wardrobe can recover missing item data automatically without repeating an unlock or applying an outfit twice.
- The map and Group Finder show Raksang’s level and party details.
- In group Raksang, companions can open the jail door near the first seal and follow you to the correct floor through the Execution Ground portal.
- Summon brings fallen companions to you before reviving them out of combat. They stop automatically regrouping if they die again during resurrection.
- Chanter companions prefer Blessing of Rock once learned and can replace Protectorate's Prayer with it.
- Active Tiamaranta gates now take your faction to the Eye.
- In the solo Crucible Challenge, keep opening Arminos' chests until you collect all three rewards or defeat a trap enemy.
- Beritra now leaves a treasure chest after a hard-mode victory in Drakenspire Depths.
- Arena bots wait for the gates and can recover from a failed move when they respawn.
- Baranath and Chantra Dredgion now end when the Captain dies even if the player who dealt the most damage has left.
- Bots at the Gravity Control Room now try another route when they stop making progress.

## 0.98.30 - Classic 1.x purple sky, Muada's Trencher, Online Central Market, and HUD colour themes (31 December 2026)

Restored the authentic Aion 1.x purple sky and drifting clouds on Classic login, added three Full HUD colour themes and opt-in Cross-Repack Online Central Market, restored Muada's Trencher, and fixed Choose Your Journey.

### New

- In the launcher, open Mods → Aetherfall Interface → Full HUD to choose Pink & purple, Baby blue & pink, or Minimal black.
- Added opt-in Cross-Repack Online Central Market (off by default in Aetherfall Hub) with separate Online and Offline order rows.
- Added Online/Offline buy and sell selectors, My Orders and Trade History badges, and a live read-only marketplace website page.
- Restored Muada's Trencher in Sarpan with map tooltip, Group/Alliance recruitment, portals, Empress Muada fight, loot, scrolls, and quests.

### Fixed

- Restored the original Aion 1.x purple sky and drifting 1.x clouds on Classic login, removing the left-side white glare.
- Fixed Choose Your Journey backgrounds and panels to fill every step cleanly with properly proportioned class portraits.

## 0.98.29 - Classic login clouds, wind, golden-hour view, and Balaurea windstreams (31 December 2026)

Updated the Classic 1.x login screen with drifting dusk clouds, cool wind, golden-hour sunlight, and a wider vista, and fixed Balaurea windstreams and Sarpan's activator.

### Fixed

- Enabled drifting dusk clouds, cool wind across grass, blossoms, and petals, and warm golden-hour sunlight on the Classic 1.x login screen.
- Zoomed out the Classic 1.x login camera framing Sanctum's spires, cliffs, cherry blossoms, and waterfalls without changing Character Select or Class Select lighting.
- Fixed windstreams across Sarpan, Tiamaranta, Tiamaranta's Eye, and Danaria so gliding follows curved glowing tunnels, including loops and vertical shafts.
- Aligned Sarpan and Tiamaranta vertical WindBoxes to match stock zones so updraft lift matches expected zone layout.
- Fixed Sarpan's Ancient Windstream Activator so defeating it opens its switch door and activates Sarpan's windstream without duplicate spawns.

## 0.98.28 - Classic 1.x login, 4.7.5 Balaurea maps, Steel Rose, and dungeon/PvP fixes (30 December 2026)

Added the Classic 1.x login theme switcher and upgraded class presets, restored six 4.7.5 Balaurea maps and all five Steel Rose decks, and fixed PvP, dungeon, Rentus, Beshmundir, and UI issues.

### New

- Added the classic 1.x login scene, authentic selector and creator expanded for Technist and Muse, and original music, switchable live in Options.
- Restored Sarpan, Tiamaranta, Tiamaranta's Eye, Katalam, Danaria, and Idian Depths with clickable World Map and Teleport map pins, minimaps, quests, bases, and sieges.
- Restored Steel Rose Solo and Group dungeons (all five decks) with spawns, patrols, loot rules, geometry, portals, exits, and World Map entries.
- Restored clean World Map and overlay subzone labels, NPC icons, 56 Hotspot Teleport statues, Siege/Base teleporters, and instance cooltimes across restored Balaurea maps.
- Restored Windstreams across Katalam, Danaria, Tiamaranta, and Tiamaranta's Eye plus vertical updraft WindBoxes in Sarpan and Tiamaranta.

### Fixed

- Fixed the Companion Recruitment reveal screen Skip and Continue buttons so they show their labels properly instead of blank dark boxes.
- Fixed moving the Interact prompt in /moveui so the button stays aligned with the placed box instead of shifting to the right.
- Fixed the Create Character right-hand Customize Face button clipping off the screen edge.
- Fixed the Login Options Apply cursor freeze and resolved Classic 1.x Character Select and Creation dark shading, black horizon banding, and camera framing.
- Fixed Classic 1.x Select Class camera hijacks, rock clipping, character occlusion, overexposed lighting, black horizon banding, and upgraded all 24 class preview appearances.
- Fixed Sarpan and Kaldor teleport statues and Rentus quest Q30513 showing missing HTML dialog errors instead of opening their proper windows or portals.
- Fixed Rentus Base's Collapsed Stone Wall quest block, removed the invisible bridge barrier, and fixed Captain Xasta, Kuhara, and Vasharti encounters.
- Stopped companion bots from attacking decorative or non-combat dungeon props while keeping boss adds and quest targets attackable.
- Fixed Beshmundir Temple Find Group entries spawning empty with no mobs or bosses, and fixed Normal mode at the Silentera Canyon entrance.
- Fixed Rentus Base quests Powerful Rangers, Never Bow Down, Seal Their Doom, and Moment of Crisis failing to open their NPC dialogs.
- Fixed Arena of Chaos and PvP Arena preparation barriers, pre-match damage and death protection, respawn flow, and match-end exits.
- Fixed Iron Wall Warfront finishing cleanly when Pashid dies without a recorded top-player damage entry.
- Fixed Free-For-All same-race enemies being treated as allies by bot PvP logic and weighted Battleground objective picks by floor height.
- Fixed Illuminary Obelisk Shield Generators locking after aborts or deaths and allowed bot operators to charge generators reliably.
- Fixed Infinity Shard tank bots dropping melee contact during Hyperion's shield phase and pulling unengaged upper-platform generators.
- Fixed Danuar Reliquary bots halting landing-drop dodges during Vengeful Orbs and added cast cancellation against fake clones.
- Fixed Sauro Supply Base Guard Captain Ahuradim generator task tracking across resets and deaths.
- Fixed Dark Poeta Marabata mirror approach range to match the safe eight-metre boundary and added line-of-sight checks before Steel Rake feeding.

## 0.98.27 - 24/7 Arenas, Abyss ranks, rifts, bounties, weapon switching, and bot PvP mastery (29 December 2026)

Added 24/7 Arenas, Abyss ranks, always-open rifts, Rift-Slayer bounties, optional siege modes, and companion weapon switching alongside major bot PvP, class, and open-world upgrades.

### New

- Added 24/7 PvP Arenas (Solo, Chaos, Harmony, Glory) by default while keeping human entry tickets and Dredgion/Battleground schedules, toggleable in Aetherfall Hub.
- Added an independent Aetherfall Hub toggle for bot kills counting toward PvP kill quests, with same-account cross-faction anti-farm protection.
- Added varied Abyss ranks for independent world bots across Soldier through top ladder ranks with matching AP/GP; owned alts and companions stay untouched.
- Added always-open 24/7 faction rifts by default, with Aetherfall Hub controls for duration, max per map, reopen interval, and unlimited entries.
- Added optional daily fortress schedules and GW2-style camp-hold fortress unlocks (both off by default) with world alerts and bot recapture rallies.
- Added Rift-Slayer Conqueror bounty alerts with Defender map markers, clickable zone map-pin links, bot hunters, and bonus bounty AP.
- Added a Switch weapon set button in Companions and matching bot chat shortcuts to swap main and off-hand weapons in combat.

### Improved

- Improved group and world PvP bots to focus-fire together, hunt enemy healers, purge buffs, and hold attacks or swap targets off Reflect and Invulnerability.
- Improved team crowd-control and interrupt coordination during PvP without breaking Sleep or Zzz targets, while keeping obstacle-safe kiting and outnumbered retreats toward allies outside duels.
- Improved bots in combat to drink Greater Healing Potions immediately when Silenced, Diseased, or controlled, and to restore their combat target after self-buffs or heals.
- Improved healer and support triage to prioritize Disease anti-heal and role-aware cleanses, focus-fire pre-healing, and Tank- or Healer-first safe resurrection casts.
- Improved Chanter bots to cover emergency off-heals when the main Cleric struggles, and Cleric bots to use proactive shields and Penance for MP.
- Improved proactive defensive cooldowns across Gladiator, Chanter, Spiritmaster, Cleric, Gunner, Songweaver, and Aethertech bots, separating Remove Shock from five-minute survival cooldowns.
- Improved ranged bots to peel attackers within 10 metres and melee or Assassin bots to flank behind targets, preserving community class rules.
- Improved Assassin Rune Burst to interrupt enemy heal or resurrection casts from one rune, Songweavers to restore low-MP allies, and Tanks to peel healers first.
- Improved Earth Spirit bots to keep using defensive heal, cleanse, and shield orders during threat holds without breaking the hold with offensive orders.
- Improved open-world siege bots with a global artifact cap prioritizing Fortresses, Agents, and Outposts to reduce dogpiles and cross-map pulling.
- Improved open-world questing, goal-hunt targeting, crafting preparation, and travel selection while keeping all existing companion commands, duel isolation, and Spiritmaster, Ranger, and Chanter rules.

### Fixed

- Fixed open-world siege pillar defenders idling instead of switching targets or handling flight elevation properly.
- Fixed faction rift bot entry failing on portal geometry checks and prevented idle reward collection from pulling bots away from active rift portals.
- Fixed Kaldor base bot target discovery and squad coordination while keeping dormant hub and camp bots safely parked out of aggro range.
- Fixed Road Merchant shop status checks, stock snapshots, asynchronous price handling, and cleanup when bots unload.

## 0.98.26 - Dredgion bot teams, crash fixes, /1000 quest cap, open-world bots, and Launcher updates (29 December 2026)

Fixed top-bar and Return crashes, raised the Quest log total display to /1000, upgraded Dredgion and open-world bot teams, enabled flying Spiritmaster spirits, sped up Brusthonin quest respawns, and updated Launcher and Hub.

### Improved

- Raised the Quest log total display to /1000 instead of the old hardcoded /40 cap so quest counts match the server limit.
- Sped up monster respawns to 90 seconds for Brusthonin quests Scarecrow's Request and Plague-spreading Porgus.
- Added a graphics-card picker, faster cached startup checks, and updated language choices and Chinese text in Aetherfall Launcher.
- Improved Dredgion bot teams to claim Armories first, coordinate bulkhead, Gravity, and Captain pushes, use speed scrolls, and focus, peel, or regroup in PvP.
- Balanced Dredgion and battleground bot teams around healer, tank, support, and DPS roles, prioritizing Surkanas, cabin defense, and tighter midship intercepts.
- Improved Dredgion bot squads to regroup in 4–6 player waves, advance past Nuclear Control toward Weapons Deck and Captain, and trigger Chantra/Terath cabin portals.
- Preferred better-geared available bots within each role for 6v6 Dredgion and battleground teams, and smoothed long-range objective approach pathing.
- Improved Dredgion bots to focus Balaur healing spirits and healers, let tanks lead Armory pulls, push spawned Baranath Captains, and walk ramps without backtracking.
- Improved open-world siege, artifact, base, and rift bot squads with better flight handling, elevation checks, and faster gear-hunt checks.

### Fixed

- Fixed top-bar clicks crashing the client under Wine/Proton when opening windows or tracking locations.
- Fixed a Return skill crash and stale nearby players, bots, or NPCs remaining visible after same-map Return teleports.
- Fixed recruited alt characters overshooting your level from replayed quest XP when level matching is enabled, keeping non-XP rewards.
- Fixed Spiritmaster bot spirits staying grounded instead of following their flying master or keeping altitude after mid-air resummons.
- Kept Aetherfall Launcher and Aetherfall Hub at their fixed window size under Linux/Wine.
- Fixed floating Baranath Magus (Weapons Deck) and Supervisor Lakhane (Barracks) spawns in Dredgion so they stand on the floor.
- Fixed Dredgion bot teams stalling on mid-match looting or tank-threat checks against one-damage devices.
- Fixed Dredgions, battlegrounds, and arenas inheriting PvE dungeon health and damage scaling; PvE dungeons keep their scaling.
- Fixed Dredgion auto-respawn cutting off an active teammate resurrection cast, and removed an orphaned out-of-bounds spawn in Terath Dredgion.
- Fixed Dredgion bot pack-hold freezes, backward ramp route snaps, and Chantra/Terath teams stalling outside locked Captain's Cabin doors without their portal.
- Fixed road merchant stock lookups, Warden cleanup, and rift-entry timeouts, and stopped bots from sleeping near aggressive monsters.

## 0.98.25 - Original 1.x login music, stock window slots, and on-demand window fixes (27 December 2026)

Restored the original Aion 1.x login music, fixed Aion 2 login styling, fixed blank Companions openings, restored stock window slots, and fixed on-demand window controls.

### Improved

- Restored the original Aion 1.x login music on login and character-selection screens (audio only), falling back to the 4.8 music if missing.

### Fixed

- Fixed Aion 2 window styling and layout updates failing at login before Wardrobe or Season Pass opened.
- Fixed Companions opening to a blank dark window when launched without arguments.
- Restored the 20 stock plugin window slots so Character Creation windows are never overwritten.
- Reset Wardrobe and Season Pass icons, layouts, and close tracking cleanly after on-demand windows unload.
- Fixed Options window drag-resize cleanup when the dialog is not currently open.
- Restored clicks, tabs, checkboxes, sliders, dropdowns, Escape, and X close buttons across Options, MoveUI, Wardrobe, Season Pass, RelicCalc, and Companion Pull.
- Restored Wardrobe Filter and 3D preview initialization when Wardrobe opens on demand.

## 0.98.24 - Interactive controls across the HUD, options window, MoveUI, World Event tracker, and Unit Frames, plus Dredgion, battleground, arena, and Lv 65 dungeon bot fixes (26 December 2026)

Interactive controls across the HUD, options window, MoveUI, World Event tracker, and Unit Frames, plus Dredgion, battleground, arena, and Lv 65 dungeon bot fixes.

### New

- Added mouse-wheel scrolling in Season Pass pages, Wardrobe lists (outside 3D preview zoom), and Loot Codex.
- Added Enter-key submit or search in Wardrobe, Loot Codex, Companions, and Central Market.
- Added slash search focus and Escape shortcuts in Cash Shop, Central Market, and Choose Your Journey.
- Added a Dismiss button for active companions, a clear button on Companions search, and Cancel on Help Request abandon prompts.
- Added keyboard tab navigation (R to refresh, arrows, Home, End) in Account.
- Added clickable data bar and minimap coordinates with tooltips to open the World Map, Inventory, Skills, Profile, Legion, Find Group, Instance Info, or active event.
- Added clipboard Copy and Paste buttons for profile share codes, a Delete button for saved account profiles, and a two-click Reset page button.
- Added a Button spacing slider for Action Bars 1–4, mouse-wheel scrolling in the options window, right-click option reset, and Enter-to-apply in search and number boxes.
- Added interactive Map and collapse buttons to the World Event tracker, a clickable nearby interact prompt pill, and hover tooltips on World Map event markers.
- Added MoveUI arrow-key nudging (hold Shift for 10 px), Escape to cancel, plain right-click to open Setup, and Shift+right-click to reset a frame.
- Added debuff and buff HP bar colors on Unit Frames (debuffs override buffs; chants and VIP boosts ignored), customizable in Unit Frames options.

### Improved

- Improved Aion 2 window opening fades across Inventory, Character Info, System Menu, NPC Dialogue, and Instance Cooldowns; Wardrobe follows the active layout.
- Improved Loot Roll to save dragged roll positions across sessions, and kept Graphics applies from overwriting launcher renderer changes.
- Improved options window layout so controls no longer overlap across resolutions, search results show their full path, and toggle labels respond to clicks.
- Improved Unit Frames with targeted party highlighting, mirrored player leader badges, live profile switching, and adjusted target distance and loot-chest placement.
- Improved stability by reducing background tooltip scans and scoping scrolling, key polling, and window checks to active interfaces.
- Improved Danuar Reliquary bots to focus real Modor clones, clear adds, and dodge vengeful orbs.
- Improved Infinity Shard bots to clear guards and resonators before Hyperion while honoring active Ide shields.
- Improved Illuminary Obelisk bots to protect and charge Shield Generators safely, prioritize healers, and dodge line attacks.
- Improved Sauro Supply Base bots to clear drones and Sheba adds first, respect Ahuradim's shield, and hug Moriata.
- Reduced startup interface load by ~88% by loading Options, MoveUI, Season Pass, Wardrobe, RelicCalc, and Companion Pull only on first open.
- Closed on-demand windows now unload automatically when dialog slots run low, so other windows keep opening reliably.

### Fixed

- Fixed Season Pass retry loops, dropped requests, and locked close buttons; allowed Purchase and Claim to override background refreshes and removed dead reward clicks.
- Fixed Escape inside Wardrobe confirmations closing Wardrobe, blocked background scrolling behind confirmations, and kept unsaved drafts after failed edits or shop errors.
- Fixed NPC dialogue Enter leaking into chat, quest detail clipping on the left edge, and Loot Codex Reset leaving stale filters.
- Fixed Companion bar rapid clicks dropping commands or disabling Hire Details after a transient failure.
- Fixed Choose Your Journey clipping on shorter viewports, Companions width on embedded browsers, localized select-all search, and Account Refresh hangs on timeouts.
- Fixed Launcher hiding mod-switch errors on Play, failing without custom quest packs, and keeping missing language choices; updated the Vulkan restart message.
- Fixed stranded scrollbars on static labels in the options, MoveUI, World Event, and interact windows, and fixed the MoveUI box-click reset accident.
- Fixed the World Event tracker and interact prompt visibility colliding with Unit Frames, and fixed action bar and decimal-step drift issues.
- Fixed Unit Frames vertical height scaling and Shift-click shortcuts on the data bar and Kinah readout.
- Fixed modded menu buttons and slash commands failing silently after a crash left an empty plugin folder behind.
- Fixed pressing Escape in the options window, MoveUI, or Season Pass opening the Quit Menu instead of closing the active window.
- Fixed the standalone F interact prompt rendering as a blank dark button over its artwork and text.
- Fixed opening a Mail letter overlapping the Mail window on the first frame or under older saved letter positions.
- Fixed Dredgion scoring: PvP death penalties deduct only from the defeated player, comeback bonuses cap at 2.5×, and scoreboards show draws accurately.
- Fixed Dredgion bosses and teleporters: rare bosses award full points, and Chantra supply-room teleporters no longer overlap.
- Fixed Dredgion quests and drops: Terath uses live Lv 56–65 NPCs, Baranath brig quests stay open to all, and ship quests track their ship.
- Fixed Dredgion queuing so unanswered invites expire after 2 minutes, failed enters release slots for backfill, and each ship opens individually.
- Fixed Dredgion bots to buff and heal inside the cabin before gates open, ignore friendly shields, and break blocking bulkheads including Chantra's Gravity door.
- Fixed Dredgion bots to follow portals and teammates, use instant attacks on 1-damage devices, recover to 60% HP and 40% MP, and stay active.
- Fixed Dredgion bots cancelling portals between 35% and 50% HP or running open-world chores on arrival.
- Fixed Chantra Dredgion supply-room teleporters so arrivals land on open deck space instead of trapping players inside Storage Surkanas.
- Fixed Dredgion bots getting stuck in start cabins chasing patrolling guards or attacking intact Gravity bulkheads, routing around via outer corridors instead.
- Fixed Dredgion cabin doors (100 HP), shields, and Gravity bulkheads (120 HP) so teams breach them quickly, fixing Baranath's barrier levels.
- Fixed Dredgion bots flying into the ceiling, ignoring Captain's Cabin portals, splitting into separate plans, and solo-pulling hallway packs.
- Fixed bots freezing permanently after using portals or channeled objects.
- Fixed generated playerbots spawning with zero HP and MP potions in their bags.
- Fixed road-duty merchants and wardens refusing to attack Surkanas, heal allies, or fight PvP inside Dredgions, battlegrounds, and arenas.
- Fixed Dredgion bots getting stuck on hero room guards instead of destroying 50-HP Surkanas, failing Captain's Cabin portal approaches, or leaping off same-floor ledges.
- Fixed Terath Dredgion quest icons missing for Lv 61–65 characters on quests 30600–30604 and 30610–30614, including special-server mode.
- Fixed clipped "Occupying Race" and "Occupying Legion" labels in the Abyss Artifact and Gate Guardian Stone windows without shrinking value boxes.
- Fixed weapon and shield enhancement auras missing in Wardrobe, Character Info, and Inspect 3D previews.
- Fixed targetless F NPC dialogues closing unexpectedly when clicking interact or dialogue options while holding right-click camera pan.
- Cleaned up Loot Codex target name flags and removed an unused hidden browser box from the World Map.
- Fixed Kamar Battlefield: removed the extra wait timer, split alliances at start, scored General Varga before ending, and fixed Rampager height.
- Fixed Kamar Battlefield supply chests and siege tanks to keep chests lootable, drop keys, enforce faction rules, and respawn destroyed tanks.
- Fixed Engulfed Ophidan Bridge: kept teleporters inside, fixed the north quest NPC, scored Freidr, Avran, and Crushers, and added key and scroll drops.
- Fixed Iron Wall Warfront: opened real start doors, spawned faction statues and quest NPCs, rebuilt gate and Pashid scoring, and fixed mob levels.
- Fixed Idgel Dome: faction-locked Flame Vent levers, populated six supply chest spots, scored the Sheban Elite Medic, and restored Kunax's skill rotation.
- Fixed PvP Arenas: stopped entry score overflow and double-teleports, replaced Harmony Training spawns with working rings, and fixed refunds, ties, and Glory medals.
- Fixed shared battleground and arena scoring, queueing, and bots: PvP-only penalties, balanced arena demand, in-match revival, pre-gate buffs, hazard dodging, and objective filters.
- Fixed road-duty Merchant/Warden bots and PvP-leaning bots stopping idle inside battlegrounds and arenas.
- Fixed a client crash when opening teleport or confirmation popups caused by an expanded interface window overlapping the confirmation pool.
- Fixed random crashes during window loading, event updates, and UI reloads (including under Wine/Proton) from concurrent access and teardown order.
- Moved Wardrobe confirmation popups inside the Wardrobe window and combined Account with Companions, keeping separate saved positions and existing slash commands.

## 0.98.23 - Weapon Enhancement Auras, Hub Controls, Dungeon XP, German Voices & Fixes (24 December 2026)

Enhancement auras for weapons and shields, new Aetherfall Hub controls for dungeon XP, inventory slots, housing rent, and admin access, an optional German voice pack, per-tier scaling, and gameplay fixes.

### New

- Added a Dungeon XP Multiplier in Aetherfall Hub to raise, lower, or disable XP earned inside instances, excluding personal studios.
- Added Aetherfall Hub sliders for starting and maximum inventory cube slots, with extra Kinah expander tiers and non-destructive downsizing on login.
- Added a Remove Admin button beside Make Admin in Aetherfall Hub to return an admin account to normal player status.
- Added an Aetherfall Hub toggle to enable or disable +X weapon and shield enhancement visual auras.
- Added Aetherfall Hub housing rent controls for weekly, monthly, or off billing with overdue grace days and four-month monthly prepaying.
- Added +3 to +20+ weapon and shield enhancement auras with glowing blades, flowing energy coils, swing trails, and tooltip details.
- Added dark obsidian cloaks and void smoke on drawn +9 to +20+ weapons, fading when sheathed, keeping stock glows and Godstones intact.
- Added an optional German voice pack for download and selection in Aetherfall Hub and the launcher, keeping English audio for missing lines.

### Improved

- Open-world scaling now splits into Normal/Junk, Elite, Hero, and Legendary controls, with Hero and Legendary off by default.
- Road Warden event bosses and Zone Meta World Bosses now use standalone scalers instead of stacking with open-world group scaling.
- Shugo Trade Charter now also grants free Plastic Surgery and gender switches without consuming a ticket.

### Fixed

- Fixed the Protectors Hall Teleport Statue showing a load error instead of its teleport dialog when you click it.
- Fixed the female Chest slider stopping short of its full minimum and maximum range for new and existing characters.
- Fixed Plastic Surgery and gender-switch dialogs failing when opened with F or without a ticket; ticketless visits stay preview-only.
- Fixed generated world bots spawning with collapsed minimum body proportions instead of neutral defaults; existing faces, owned alts, and player characters stay unchanged.
- Fixed the mixed-race server-merge notice reappearing on login after you already typed OK and confirmed it for that account and server.
- Fixed Read Mail opening on top of the Mail window so it now sits beside Mail while keeping Mail draggable.
- Fixed Kisk binding getting stuck after dismissing or walking away from a multi-member prompt, and cleared stale Kisk UI after expiry.
- Fixed a spurious death dialog on a Kisk's last charge, prison or event escapes via Kisk revive, and a disbanded-legion Kisk error.

### For server hosts

- Set `gameserver.instance.xp_multiplier` (default `1.0`, `0` disables XP, Repose drain, and XP messages, max `100`) in `config/main/instance.properties`, `aetherfall-mods.properties`, or Hub Mods Config.
- Toggle Weapon `+X` auras with `gameserver.weapon.plus_fx.enable` in `aetherfall-mods.properties` or Hub Mods Config, or `Mods/AetherfallUI/weapon-plus-fx.cfg` on the client.
- Set `gameserver.cube.starting_slots` and `gameserver.cube.max_slots` (`0` uses mode defaults) in `config/main/custom.properties` or Hub Mods Config.
- Set `gameserver.housing.pay.period` (`WEEKLY` / `MONTHLY`) and `gameserver.housing.pay.grace_days` (default `14`) in `config/main/housing.properties` or Hub Mods Config.
- `Control/Make-Admin.ps1` now accepts `-AccessLevel 0` (remove admin) or `9` (grant admin, default).
- Optional German voice pack archive (`deu-voice` `0.98.23`): `Aetherfall-Language-deu-voice-0.98.23.zip`, registered in `Client/Mods/Languages/catalog.json`.

## 0.98.22 - Companion Web Stability, Wine Launcher Fix, Playerbots & Sieges (22 December 2026)

Companion web-window and Wine launcher fixes, full-ecosystem playerbot sieges, smoother navigation and combat responsiveness, new party chat commands, and major server scaling and stability improvements.

### Improved

- Faster companion combat reactions (250 ms), mid-cast stopcasting for dead targets or emergencies, PvE instant casts while moving, and quicker animation-lock recovery (180 ms).
- Relaxed healer DPS weaving above 70% HP, matched PvP chains and supplies, safe default companion AoE, and zero deliberate cast mistakes by default.
- Added companion party and whisper commands (focus heal, healer dps, save mana, flee) plus natural commands for owned alts and Temporary Bots.
- Added rate-limited companion callouts (pull, low MP, resurrection), occasional town greetings and emotes, and higher open-world bot party caps (6/map, 16/race).
- Improved companion following with 1.5x catch-up, leader movement prediction, smoother formation spacing, prompt corner pathing, target-velocity chase lead, and single-pass water checks.
- Smoother bot movement with fewer collision checks, pre-sent corners, widened navmesh snaps, AoE avoidance, 20 m ranged kiting, and 3D Abyss flight steering.
- Short combat maneuvers (retreat, kite, strafe, spread, facing, pull returns) now stay local instead of triggering long-distance travel, keeping unrelated walks intact.
- Scaled bot decisions, per-owner companion lanes, sleeping-bot tasks, and checkpoints with CPU cores and database headroom, keeping background saves off active combat.
- Reduced server overhead with awake-only scheduling, non-blocking saves, coalesced group movement, parallel map updates, throttled polling, skipped idle checkpoints, and database batching.
- Autonomous sieges now cover Levinshor Agent Fight (8011), Inggison (2111) and Gelkmaros (3111) Outposts, Balaur-assaulted Artifacts, Ahserion's Flight (400030000), and contested open-world bases.
- Unified siege targeting to prioritize commanders, towers, gates, shields, and bosses, skip interactive NPCs, and never hit your own Ahserion corridor shield.
- Expanded siege weapon targeting to cover enemy fortress gates, shield generators, guard towers, Dredgion commanders, Agent bosses, and fortress or artifact protectors.

### Fixed

- Improved stability when opening, resizing, or closing in-game web windows (Companions, Central Market, Wardrobe) and serving window artwork.
- Fixed the Aetherfall Launcher crashing on startup under Wine/Proton when uppercase and lowercase proxy environment variables are both set.
- Fixed a playerbot deadlock where casting a skill while rooted or crowd-controlled could freeze bot processing and block server shutdown.
- Fixed low-HP players and playerbots becoming permanently untargetable to normal attacks and single-target skills after resisted, cancelled, or delayed lethal hits.
- Fixed false floor-missing stops across Eltnen, Sanctum, Poeta, Reshanta, and Heiron by probing nearby floor heights first, plus gravity falls off steep lips.
- Fixed multi-layer cliff navmesh planning, added 3-strike self-healing for stale learned obstacles (persisted on shutdown), and isolated Central Market visits from combat.
- Fixed siege bots stalling on unreachable parapet defenders, 24-member Clerics pausing offense for distant allies, and out-of-mana casters skipping ranged auto-attacks.
- Fixed siege bots clipping beneath fortress ramps via ledge leaps, adding automatic rally recovery for grounded bots trapped under overlapping floors.
- Fixed flying siege bots staying stuck mid-air after ending flight or sieges, kept them inside valid map regions, and stopped deferred-scan error logs.
- Fixed detached siege, Ahserion, and dynamic-event deaths closing sleeping camps, short navmesh paths misreporting failures, and swing waits logging as idle combat.
- Smoothed the Sanctum flat-deck bridge crossing and moved world equipment-goal scans onto a low-priority background task.

### For server hosts

- Zero deliberate cast mistakes ships as default (`world.mistake_multiplier = 0.0`); MariaDB/MySQL prepared-statement and batching driver settings are enabled.
- Experimental whole-route travel and targeted move tracing are disabled in the live config; learned obstacle removals persist on server shutdown.
- Siege weapon targeting updates apply across `SiegeWeaponController` (gates, shield generators, guard towers, Dredgion commanders, Agent bosses, and protectors).

## 0.98.21 - Full Playerbot Fortress Sieges, 5.x Hairstyles, Bust Slider & Physics, Asmodian Skin & Mane Customization, Hub Config Search, and Gameplay Fixes (20 December 2026)

Full 48v48 playerbot fortress sieges with siege weapons and Panesterra Belus, 114 Aion 5.x hairstyles, expanded female Chest slider and real-time bust physics, Asmodian warm skin tones and back mane/tail toggles, optional In-Combat PvE DP, Hub Mods Config search, Spiritmaster AI and target-mark improvements, Central Market and Item Shop speedups, Dredgion navigation fixes, resolution/HUD save and mouse-stutter fixes, and Character Creation and boss-combat fixes.

### New

- Added 114 Aion 5.x hairstyles (43 female and 14 male per race) with models, textures, physics, and icons to Character Creation and Plastic Surgery.
- Expanded Asmodian skin tones in Character Creation and Plastic Surgery to include warmer shades alongside existing cool tones.
- Asmodians can now hide or show their back mane and tail in Character Creation, Plastic Surgery, Game Options, Wardrobe, or with .mane.
- Added a Fear target mark for Spiritmaster companions using the party Skull brand or .bot mark fear.
- Expanded the female Chest slider up to 5.0 with rounded, lifted proportional scaling while keeping the neutral midpoint unchanged.
- Added real-time spring-damper bust physics driven by movement, animations, and breathing with size-based bounce weight (opt-out via environment flag).
- Added optional In-Combat PvE DP with separate general and boss gain multipliers, toggled in Aetherfall Hub.
- Reorganized Aetherfall Hub (0.90.1220.1) Mods Config into an anchored side window with cross-tab search, grouped sections, pill toggles, and sliders.

### Improved

- Fortress sieges across 14 scheduled fortresses plus Panesterra Belus now run autonomously with up to 48 role-balanced bots per faction in Leagues.
- Attacking siege bots deploy real Aion siege weapons against gates and bosses, fight opposing factions, and converge on the same outer gate.
- Siege bots fly between Reshanta islands with shield-dome avoidance, vertical climbs, obstacle steering, wall-trap recovery, and landing for ground combat.
- Siege bots focus player targets, active threats, and guard towers first, pass friendly gates, and pause market checks, rewards, and idle chatter.
- Siege bots respawn at 100% HP at forward camps after 35 seconds without leaving alliances on shield deaths; rewards rank humans first.
- Reconnecting players are automatically re-invited into active fortress siege alliances.
- Merchant bots now open automatic private shops on flat town-square stalls instead of cliffside endpoints and rotate routes after each stop.
- Idle town bots now roam freely between NPCs, plazas, and merchant stalls, rotating unseen between settlements every 15-30 minutes.
- Merchant shops now use natural varied titles, prefer unique stock across nearby stalls, and vary prices around Central Market anchors.
- Expanded playerbot activity chat to 11,448 lines with a 24-hour, 256-line no-repeat history per bot.
- Raised travelling and town-square Road Merchant allocation to 30% of generated world residents without reassigning Wardens or owned characters.
- Reduced Central Market background contention by spacing maintenance passes, skipping idle variant updates, and adding lookup indexes.
- Sped up Black Cloud Marketplace (/shop) browsing by pre-indexing sections, throttling repeated checks, and skipping unchanged panes.
- Spiritmaster companions now hold Fear in PvE unless you mark a target with Skull, while world PvP Spiritmasters use Fear off cooldown.
- Spiritmasters now prefer Earth Spirit once learned, use Earth Wall of Protection for party healing and cleansing, and heal injured spirits with Healing Spirit.
- Spiritmasters now prioritize Weaken Spirit into Ritual Push, avoid refreshing active DoTs early, and match dispels to enemy shields and stacked buffs.
- Companions now skip obsolete lower skill ranks and early Mage spells at higher levels, while Rangers stay at bow range instead of running into melee.

### Fixed

- Fixed "Invalid character name." appearing when opening Character Creation or creating Elyos characters after adding the Asmodian back mane option.
- Fixed a client crash in Character Creation (Body Detail) and Game Options after adding the Asmodian back mane checkbox.
- Fixed players and playerbots becoming untargetable (Invalid target.) after low-HP revives, and stopped off-map bots from occupying siege roster slots.
- Fixed game stuttering when moving the mouse on high-polling-rate mice or under Linux/Proton.
- Closed the empty gap between the custom Party frame and buff icons by hiding the unused voice-chat button by default.
- Added assignable Header left, centre, and right text slots on Unit Frames (including the strip beside the Party flight wheel).
- Fixed companions set to Upgrades (need-only) rolling Greed on unusable gear; they now pass unless it is an upgrade or quest item.
- Fixed companion Auto Enchant failing to buy market stones, freezing daily allowances, moving slowly, or skipping Stay/Guard; default budgets raised to 50,000,000 Kinah.
- Fixed party bots delaying mana potions in combat; out of combat, they buy and restock HP/MP potions ahead of buffs.
- Fixed ultrawide and 4K monitor resolutions resetting on restart, saved Options changes immediately on Apply or OK, and fixed HUD saves in long install folders.
- Fixed enemy Dredgion bots staying in the safe zone across all three ships and raised cross-ship shield-generator and cabin-door trip limits.
- Fixed Baranath Captain's Cabin door targeting, skipped its broken teleporter generator, stopped opening resets after wipes, and paused Pass/Market checks inside Dredgion.
- Fixed bots getting stuck on low takeoff curbs, narrow ledges, and flanking climbs, adding wall-checked ledge leaps inside Dredgion without phasing.
- Fixed blocked-step stops on sloped hillsides, tiny steps, and sloping caves, plus starboard engineering Surkana targeting and Terath portal stalls.
- Fixed party and alliance target brands so numbered marks 1-6, Zzz sleep, and Skull fear match the in-game icons.
- Fixed Central Market preorders on enhanced gear and Black Cloud items stalling at default prices, with live seller-floor notices in the Buy dialog.
- Companions and world bots can now list looted untradeable surplus gear on the Central Market alongside players.
- Fixed melee companions (including Templars and Chanters) freezing on instance bosses or ignoring panel commands after forced-movement effects.
- Fixed Chanters and other companions with charged skills pausing for up to 7 seconds after releasing skills like Leaping Flash.
- Fixed an ineligible or busy companion blocking Attack and Follow/Stay/Guard/Passive orders for the rest of your party.

### For server hosts

- Repack ships with dual-race creation off (`gameserver.character.creation.mode = 0` in `config/main/gameserver.properties`) and In-Combat PvE DP off (`rates.properties` / Hub).
- Bust physics can be disabled with `AETHERFALL_DISABLE_BUST_PHYSICS=1`.
- Siege tuning (`per_faction = 48`, `weapons = true`, `weapons_per_faction = 6`, `detached = true`, `humans_first_rewards = true`) lives in `config/playerbots/pvp.properties`.
- Road merchant ratio (`career_percent = 30`, `promote_none_to_merchant = true`) lives in `config/playerbots/road-merchants.properties`; expanded chat lines ship in `config/playerbots/activity-chat.tsv`.
- Central Market indexes (`real_open`, `buy_ref`, `sell_ref` in `config/central-market/schema.sql`) and `player_appearance.hide_mane` apply automatically on server startup.
- Chat repeat window (`chat.activity.repeat_hours = 24`) and town rotation interval live in `config/playerbots/features.properties`.

## 0.98.20 - Solorius Christmas Season Pass, rebindable Companion Commands in Key Mapping, Market Warehouse stacking, broader Central Market stock, Hub server port controls, Spiritmaster companion improvements, and quick-loot and targeting fixes (12 December 2026)

Solorius Christmas Season Pass, rebindable Companion Commands in Key Mapping, Market Warehouse stacking, broader Central Market stock, Hub server port controls, Spiritmaster companion improvements, and quick-loot and targeting fixes.

### New

- Added all 18 Companion Commands to Options -> Key Mapping, working even with the Companion bar collapsed and showing bound keys in button tooltips.
- Rebuilt the Solorius Starlight Season Pass (through January 31) with painted artwork, rarity-framed rewards, reworked 90-slot Solorius prizes, and 15M/35M Kinah passes without instant-level skips.
- Stackable items now merge automatically in Market Warehouse when transferred, collected, or cancelled, and existing split stacks consolidate on startup.
- Aetherfall Hub now includes a Server Ports tab to customize login, game, chat, bridge, and web ports without editing config files by hand.

### Improved

- Sped up Client Launcher startup by running mod checks in-process without rehashing unchanged archives and prioritizing client startup until the login screen appears.
- Central Market simulation now stocks untradeable player items and slowly stocks Black Cloud items while keeping player and companion trading fast.
- Spiritmaster companions now send their spirits into melee immediately, use instant and cooldown attacks before Flame Bolt, and avoid pulling aggro off party tanks.

### Fixed

- Fixed Season Pass label scrollbar arrows, duplicate close buttons, overlapping XP text, clipped footers and Unlock Pass buttons, and stale Free Pass labels.
- Fixed Spiritmaster companions spamming spirit re-summons until out of mana, blowing up spirits with Kamikaze, or leaving spirits stranded after combat and catch-up teleports.
- Fixed You Gotta Stop Umkata stalling after killing Umkata, restored its cutscene and grave feedback, and auto-recovered stuck characters.
- Fixed Pollution Resolution skipping Lepios, corrupting the Bubblegut kill counter after talking to him, and failing to replenish spent Slime Immunity Medicine.
- Fixed pressing F near a lootable corpse so quick-loot collects items cleanly instead of stalling or dropping target.
- Fixed Aion 2 forward auto-targeting switching targets mid-fight once you attack, damage, or pull a monster.
- Fixed client crashes when hovering empty slots or moving and pinning the Shift+F1 Builder panel.
- The Client Launcher now refreshes server status as soon as you save connection settings.
- Fixed Central Market failing to start when combining existing Market Warehouse stacks.
- Fixed female armor clipping on Courageous Greaves and Dynasty Heavy Armor while walking or running across all detail levels.
- Fixed nearby F-key interact prompting to talk with Ranger traps, summoned spirits, and other non-talkable creatures.
- Fixed missing or unexpanded numbers in skill tooltips across custom Aion 2 skills and seven stock class skills.
- Fixed the World Event Assistant tracker clipping status text and timers into its bottom border by resizing the panel to fit.
- Fixed an NVIDIA DirectX 9 driver crash while exploring by disabling unsafe multithreaded driver queuing inside the game client.
- Fixed a client crash on entering the world when loading key mappings after expanding the keybind table.
- Fixed the background bleeding outside the ornate window borders in Aetherfall Hub and the Client Launcher, including the Launcher Mods overlay.
- Fixed modded game windows stopping after relogging, teleporting, or heavy event bursts.
- Fixed pixelated Season Pass frames, overlapping text on mission rows and borders, unframed Free/Premium/Advanced track labels, and missing item hover tooltips.

## 0.98.19 - Solorius Festival and Frozen Magic, Aetherfall Hub Mods Config editor and presets, optional forward auto-targeting and [F] interact with in-game Key Mapping, Simplified Chinese search, and gameplay fixes (7 December 2026)

Solorius Festival and Frozen Magic, Aetherfall Hub Mods Config editor and presets, optional forward auto-targeting and [F] interact with in-game Key Mapping, Simplified Chinese search, and gameplay fixes.

### New

- Solorius Festival and Frozen Magic now replace Halloween through January 11, bringing festive cities, snowball enchanting, Granker King, and daily December Advent survey gifts.
- Aetherfall Hub now includes a Mods Config editor with Default, Vanilla+, and Hardcore Grind presets for server mods, prices, and rates.
- Server hosts can now toggle custom stores, scale store prices, cap Road Merchant gear, hide crafted bot gear, and toggle low-level drop penalties.
- Optional Aion 2-style forward auto-targeting and nearby F-key interact prompts can now be toggled on or off in Interface Controls.
- NPC dialogue windows now support rebindable option selection, interact/confirm, and back keys directly in the game's Options -> Key Mapping menu.

### Improved

- Redesigned the nearby [F] interact prompt with painted slate-and-gold Aetherfall artwork and compact text alignment matching the Event Assistant.
- World Event stage rewards and victory spoils now show a center-screen highlight alongside the chat summary so earned rewards are easier to spot.
- Companions and world bots with auto-enchanting enabled now prioritize weapons toward +15 and automatically socket class-appropriate manastones.
- Companions and bots now deal 25% more PvE damage against monsters and bosses by default, tunable by server hosts without affecting PvP.
- Simplified Chinese search now works across Central Market, Market Warehouse, Black Cloud Marketplace, Wardrobe, Loot Codex, and Companions class filters.
- Updated Simplified Chinese translations across Wardrobe and the newer Companions controls, including junk selling, Market Price buying, reward boxes, and item use.

### Fixed

- Fixed nearby F-key interaction, auto-target blocking or stealing targets onto NPCs while moving, and dialogue hotkeys 1-9 firing hotbar skills.
- F now opens nearby NPC dialogue without changing your target or immediately closing it.
- Fixed crashes and truncated button labels when using NPC dialogue hotkeys.
- Bots no longer cast interruptible out-of-combat recovery skills such as Herb Treatment mid-fight, and random duelists check gear power first.
- Spiritmaster bot summons now chase and attack smoothly around corners without stalling or retreating during Fear and Paralyze.
- Dynamic Event altars, supplies, and captives now use nearby walkable ground where available, with live markers tracking each remaining objective.
- Auto-loot pets now pick up your quest items and eligible party drops even when teammates or companions also receive quest drops.
- Open-world ground monsters that previously spawned or patrolled in mid-air now stand and walk on terrain while leaving flying creatures unchanged.
- The World Map's Atreia globe and mini-region overlay now keep their dark backing readable even when window opacity is lowered.
- Dragging the Move UI panel and rearranging interface frames now runs more smoothly with fewer per-tick updates.
- Ascending a recruited account alt from the Companions window now saves its class permanently so it stays ascended after relogging.
- Fixed the F1 GM Panel title-grant command failing permission checks and rejecting valid title IDs above 263.
- Declining simple-accept quests such as Perento's quests at New Heiron Gate now closes the dialogue cleanly instead of showing a missing dialogue page.
- Fixed the Gladiator Berserking skill tooltip displaying a raw placeholder instead of the accuracy penalty value.
- Enemy bots invading through faction rifts now move into line of sight and engage players on their own, even with companions present.
- Dredgion bots now properly clear guards around static Surkanas and attack scoring Balaur monsters along their path to earn points.
- Owned companions can now be summoned and catch up in Dredgion after doors open, and ally bots stay with their human leader.
- Fixed Baranath Dredgion Surkana scoring, Adhati spawn alerts, and side spawns; clearing any Captain's Cabin Surkana now summons the Captain.
- Fixed World Event Chests duplicating Recruitment Tickets on re-open and prevented already-owned unique items from locking the chest window.
- Restored Frozen Magic daily quests, fixed +7 Snowball upgrade odds, added Levinshor snowball drops, and polished Solorius quest dialogues and Granker King chests.

## 0.98.18 - Faster companion menus, bag cleanup, companion purchases, unrestricted Central Market, live tooltip prices, event countdowns, and bug fixes (29 November 2026)

Faster companion menus, bag cleanup, companion purchases, unrestricted Central Market, live tooltip prices, event countdowns, and bug fixes.

### New

- Sell companion junk, party junk, or individual sellable items directly from the Companions window without a nearby merchant.
- Open safe reward boxes in batches and discard unwanted breakable items with confirmation from a companion's Inventory tab.
- Buy unequipped items directly from your companions (including Ticket Recruits) in the Companions window at their live Central Market price.
- Hovering items in game now shows live Central Market reference price, lowest Sell listing, and highest Buy order directly inside the item tooltip.

### Improved

- Companions stop looting low-value junk below 15 free slots while still collecting Kinah, quest items, upgrades, reward boxes, and valuables.
- The Companions Equipment menu now loads sub-tabs on demand and updates item selections in place so full bags stay responsive.
- All player items are now tradable on the Central Market regardless of bound, timed, or modified state, clearing soulbound status on trade.
- Road world events now begin with a 60-second preparation countdown (15 seconds nearby) while the Road Warden halts patrol and rallies defenders.

### Fixed

- Companion warehouse Deposit, Deposit whole stack, Withdraw, and Legion deposit buttons now work anywhere outside combat without needing a nearby keeper.
- Warden Quartermasters, post-event stalls, World Event Chests, and the Protectors Hall Teleport Statue now appear in game with working Quartermaster shops.
- World bots now follow hilly terrain smoothly, rally to World Bosses without false blocked steps, and save companion inventories without database lock deadlocks.
- Level-9 world bots now finish Ascension, patrol roads smoothly, visit craft workbenches, and avoid Central Market or Daeva Pass lock errors.
- Find Group companions now stay through Stormwing in Beshmundir Temple, the portal boss in Dark Poeta, and the key boss in Sauro Supply Base.
- Road world event alerts no longer announce events in chat that cannot start on that stretch of road.
- Accepting a companion Help Request, World Event, or Road Bounty now shows one clean quest notice without duplicate updates or overlapping banners.

## 0.98.17 - World Event boss battles, companion inventory use and post-pass loot rolls, classic Codex shortcut, graphics and GPU improvements, Chanter mantra swapping, and bug fixes (26 November 2026)

World Event boss battles, companion inventory use and post-pass loot rolls, classic Codex shortcut, graphics and GPU improvements, Chanter mantra swapping, and bug fixes.

### New

- Companions now have an After Pass loot roll option in Equipment rules that waits for players before rolling on class items.
- Use consumables such as XP amulets, scrolls, potions, and titles directly from a companion or alt's bag in the Companions window.
- A Codex button now appears on the classic interface shortcut bar next to Wardrobe.

### Improved

- Find Group instance listings and LFG chat now show the required level right after each instance name.
- Active World Bosses and event bosses now show a red circle on the World Map, with clickable location links in chat.
- Event boss fights now give at least ten minutes, extend when you arrive at a fresh boss, and bots rally together with tanks and healers.
- Walking into an active event boss circle solo now places you in a temporary assault party with nearby defenders that disbands when the fight ends.
- Quest and field Bronze, Silver, Gold, Platinum, and Mithril Coin Chests and Coin Lockboxes now drop three times as many coins.
- Chanter companions swap to speed mantras while travelling, switch back for battle, and save Word of Wind for bosses, big pulls, and PvP.
- Vulkan mode now automatically prefers your dedicated graphics card on dual-GPU laptops and desktops.

### Fixed

- Lowering the server max level no longer stops the Black Cloud Marketplace, Central Market, and other in-game windows from starting.
- Pollution Resolution in Verteron now gives you Slime Immunity Medicine when accepted or on login, lets you dispel Poisonous Bubblegut, and credits the kill.
- Healer bots, Chanter mantras, party area heals, Road Wardens, and bystanders no longer heal, buff, or interfere during player duels.
- Bot road merchants now carry only gear from their own region and remove misplaced items such as Rentus Base gear in Verteron.
- The launcher now keeps your in-game graphics settings across launches instead of resetting them, with a Restore High Quality defaults button in Launch settings.
- Bots only send random duel challenges to players within five levels of them, while your own duel requests still work at any level.

## 0.98.16 - Road Wardens have new calls for help, from rescuing captives to rallying a whole zone against a World Boss (23 November 2026)

Road Wardens have new calls for help, from rescuing captives to rallying a whole zone against a World Boss. You can also switch Full HUD to the new Aion 2 interface look at any time.

### New

- Six new road events send you to free prisoners, defend an outpost, break a siege or gather supplies under attack.
- Across twelve Warden maps, battles along the roads can build into simultaneous assaults and draw a World Boss to a local landmark.
- Open the World Map to find active road events and World Bosses, even before you reach the fighting.
- The World Event Assistant shows the current objective and your contribution. You can position its display in MoveUI.
- The Codex has a World Events page where you can check on zones and see how recent battles ended.
- Spend Warden's Marks on satchels, supplies and cosmetics at a Warden Quartermaster. Look for one after a victory or in your capital.
- If a Road Warden falls, click the Warden or the nearby beacon within 45 seconds to revive them. Any allied player can help.
- Switch between the classic interface and the new Aion 2 look anytime from Interface Options, General, Appearance while using Full HUD.

### Improved

- A victory leaves a World Event Chest on the ground. Open it for your personal rewards, including your own roll for rare loot.
- Looting a World Event Chest sends items that do not fit in your bags to your mailbox.
- Road Wardens rally others from their legion. Healers support players fighting alongside them, and Wardens help free captives and collect supplies.
- Road Wardens protect your party and Companions during escorts, and rush to help when several enemies attack you.
- Road Warden escorts last up to 20 minutes. Entering a settlement gives you 30 seconds to return before your escort ends.
- Companions give their party three minutes to revive them before releasing and returning. World bots and Wardens can use resurrection stones on fallen allies.
- Simplified Chinese now covers the World Event Assistant, the Codex event pages and Quartermaster dialogue.
- Regular road events trigger much more often across active maps, while World Boss battles keep their existing pace.
- Accepting a companion Help Request in the Companions window now automatically joins their party when possible.
- Bots in a World Event now stay focused on the event instead of normal errands and talk about the battle in progress.
- Road Wardens cleanly pause normal road patrols during World Events and resume their route smoothly once the event ends.

### Fixed

- The quest tracker updates when an event objective advances. Holding or defending a position no longer makes it flash and chime every second.
- Winning a world event closes its quest as completed, so you no longer get a quest failure message after your victory.
- Camp bosses wait for someone to reach the fight. A boss that retreats to full health resets its shield and reinforcements for the next attempt.
- Bots avoid landing beneath the terrain when crossing uneven ground, while keeping routes through real caves and buildings.
- Picking up ordinary party loot skips members whose bags are full, reducing repeated clicks.
- Outremus opens the turn-in dialogue for The Remaining Faithful in Inggison.
- The Aion 2 interface look now renders frames, buttons, maps, Wardrobe, Season Pass, and Companions windows cleanly in matching obsidian and gold.
- Find Group, Instance Cooldown, and Title headers and tab dividers stay dark and readable when using the Aion 2 interface look.
- Towns, fortresses, and field zones stay naturally spread out at full world bot populations instead of crowding near teleporters or forming idle bot parties.
- Nearby NPCs and real players now appear ahead of world bots in busy towns and fortresses, so NPCs show their normal equipment right away.
- Road Wardens no longer get stuck inside monster camps such as Manduri Village during Ambush on the Road.
- Targeted area attacks no longer fire on dead enemies or friendly targets, saving your mana and cooldowns.
- Fixed a client crash that could happen when loading nearby characters while switching characters or opening game windows.
- Unmoved shortcut buttons now take nearby open slots instead of stacking on top of buttons you moved in MoveUI.
- Accounts with membership now display the VIP icon, title, and benefits description in the top-left buff bar instead of a black square.
- Right-click camera rotation and Character Select turning now use smooth raw mouse input with an on/off toggle in Interface Options, Camera.
- The Aetherfall Interface now positions and renders HUD windows immediately on world entry and zone changes instead of waiting several seconds.
- Hardened client teardown against a null-pointer crash during shutdown or disconnect.
- Bot Help Request kill and loot objectives now update in your quest journal and tracker right away instead of waiting for a save.
- Party portraits now show nearby party members in their live armor and weapons, and properly frame out-of-range members.
- Companions and world bots now summon and load cleanly even when optional custom skills are switched off.
- Re-inviting a playerbot after an earlier help party disbanded no longer loops join and leave messages from prior party members.

## 0.98.15 - Stigma slots show from character creation, and Road Wardens can call you into world events (18 November 2026)

Stigma slots show from character creation, and Road Wardens can call you into world events.

### New

- Road Wardens may call for help and start a world event: beat an ambush, follow the Warden to the raiders' camp and defeat their leader.
- If the Warden falls or the camp is warned, the event takes another turn. Rewards follow how much you helped, from Bronze to Gold.
- Lose an event and the raiders hold that road: its Warden falls back and merchants avoid it until you retake it.
- Event leaders shield themselves at each phase until their reinforcements fall. Their chest opens once a day, with a bonus chest once per account.
- Everyone who fights an event's monsters gets full XP and their own loot. Each part pays by contribution, and half if it fails.
- The Ambush on the Road also starts every two hours at :45 near players out on the roads. Events show in your quest journal.

### Improved

- Travelling merchant bots set up shop at each end of their road and stay a while. Select one and it stops for you.
- With optional whole-route travel enabled, bots keep their path through brief stops and finish near NPCs on isolated patches of ground.

### Fixed

- Bots no longer walk into walls or go back and forth near stairs and doorways, such as on the way to Sanctum's teleporters.
- Bots no longer stop at small rocks and creases in the ground on open maps.
- Bots no longer stutter on the spot when a skill they try to use keeps failing.
- Bots no longer stand still switching between two destinations when one of them cannot be reached.
- Bots finish the trip they started before heading somewhere else, instead of changing their mind on the way.
- Bots following a party leader walk along with the group smoothly instead of starting and stopping at every step.
- Bots give up sooner on gathering spots, crafting stations and NPCs they cannot walk to, and pick another one.
- Bots no longer stay stuck at spots where the ground cannot be crossed; they remember the spot and walk around it.
- Bots no longer kill the small harmless critters in towns and along roads for experience.
- Bots in towns no longer stack on one spot at teleport statues, vendors or warehouses; each takes its own place and then moves on.
- The Stigma page shows all six slots from character creation. Unavailable slots stay visible and disabled.
- Resized target and party frames keep the size you set after you log in again without closing the game.
- Hovering a stigma shows its skill details beside the stigma's tooltip instead of hidden underneath it.
- Aethertech merchant bots leave their mech and put their weapon away before opening their shop, so you can browse it.
- Merchant bots no longer stay at the first spot someone walked up to them forever; they move on after their stop.

## 0.98.14 - Wardrobe gets one-step unlocking and double-click try-on (15 November 2026)

Wardrobe gets one-step unlocking and double-click try-on. The High Quality graphics profile also stops capping you at 60 FPS.

### New

- Wardrobe's **Unlock All Ready** button unlocks every appearance whose item you hold: one Appearance Unlock each, or free with a Shugo Trade Charter.

### Improved

- Double-click an appearance, dye or saved outfit in Wardrobe to try it on in the preview.
- The High Quality graphics profile removes the game's hidden 60 FPS cap. Only Vertical Sync and Fixed FPS limit your frame rate.
- The Map Codex lists more creatures that appear only during encounters, quests or events.
- With the optional Simplified Chinese text pack, the Companions window translates catch-up requests, quest status, item bonuses and map directions.

### Fixed

- The Hub spends less time assembling and installing updates with many small files.
- With a Shugo Trade Charter, Wardrobe's Unlock Appearance button now works even when you have no Appearance Unlocks.
- Auto Arrange in your character and account warehouses sorts items again instead of freezing the game with “There is no space in the warehouse.”
- Verify Files no longer reports files that Aion or the launcher change on purpose, such as interface themes, companion art or choosing DX9, as damaged.
- The launcher updates custom quests on every PC again instead of failing on a backup folder that only existed on our machine.

## 0.98.13 - Live portraits, faster bot startup and expanded Simplified Chinese text (14 November 2026)

Live portraits, faster bot startup and expanded Simplified Chinese text. The Interface refresh adds frame controls and reduces HUD overhead that can affect FPS.

Already on 0.98.13? Follow the Interface repair steps in the GitHub release notes. Earlier versions can use **Update Repack** in the Hub.

### New

- The optional Simplified Chinese text pack adds translations for Companions, Journey, Central Market, Wardrobe and other custom windows.
- After updating the repack, update Simplified Chinese text from the Hub's Languages page.
- Set the width and height of the player, target, target of target and party frames, and adjust the individual bars.
- The player, target and party portraits have a separate background opacity setting.

### Improved

- Set shared text colours or choose a custom colour for each player, target, target of target and party frame. Colours apply immediately.
- Choose from seven text presets (9–16 px), including Standard (no shadow). Larger text gets taller rows.
- Use a shared text size across your unit frames or choose a separate size for each frame.
- Move the class icon, level and dead or unavailable text in each frame’s Header tab.
- Move the gear label and rank stars together on target and party frames, and adjust the loot chest on the target frame.
- **FPS and HUD performance.** Unit frames skip redraws when their display stays the same, and HUD and target readouts reuse values.
- Extra 3D portrait surfaces are created when a portrait needs them, reducing work when the client starts.
- Bots on the custom unit frames now show a painted gear crest beside their gear label, one for each quality from Poor to Excellent.
- Custom unit frames support live 3D portraits for your character, your selected target and party bots.
- Your portrait shows your character's face, hair and visible gear.
- Up to 120 world bots can be allocated around a player.
- Bots can start filling the world faster after a server restart.

### Fixed

- Fixed the target portrait space repeatedly opening and closing.
- Creatures without a supported 3D portrait keep full-width target bars, without an empty portrait slot.
- Party bots keep their identity and portraits through brief gaps in party updates.
- The target header starts after the Codex loot chest so the chest has room beside the text.
- MoveUI selection boxes follow the visible size of your custom unit frames.
- Fixed the world slowly emptying of bots after the first wave logged in.
- Fixed stale target frames after clearing a target and frozen unit frames when a companion became your target's target.
- Fixed party selection outlines and buffs staying behind when you move the custom party frame.
- Backdrop opacity no longer dims the 3D portrait. Each portrait shows its own character.
- Your own row in the party frame uses the custom frame again when your name is long.
- Your own party row shows your character's 3D portrait when portraits are enabled.
- Fixed companions being dismissed after a wipe when there was no safe spot beside you; they now wait and regroup once you move.
- Fixed the server freezing in repeated pauses when companions regrouped while a saved party was being applied.
- Fixed Dredgion bots giving up on a route because a door had been closed in an earlier match.
- Fixed companions dying in a Dredgion being dismissed; they now revive at the ship's own revive point.
- Fixed Road Warden companies sometimes failing to form.
- Road Wardens with assignments no longer use settlement parking when returning to the field around Splendora and Kishar.
- Fixed Aturam Sky Fortress never counting as a finished run: defeating Popuchin now ends the run for your bot helpers and its run rewards.
- Fixed Right Wing Chamber and Sulfur Tree Nest never counting as finished: opening the golden treasure box now ends the run for your bot helpers.
- Fixed a bot stalling at a profession trainer when the trainer refused to teach it a new gathering or crafting skill.
- Gulkalla now opens the final report for “You Gotta Stop Umkata” when you speak to him with the last objective complete.

## 0.98.12 - Custom unit frames, interface profiles and Find Group help (11 November 2026)

Customize your unit frames and six action bars with shareable profiles. Follow bot help requests in your quest journal and update the optional Russian and HD texture packs from the Hub.

- New unit frames for you, your target, its target and your party offer flat bars, class colours, custom text, DP numbers and bot rank stars.
- The Interface shortcut has a new outlined cog icon.
- The Companions window has matching button, tab and class artwork after the Interface update.
- New Aetherfall Interface options window: categories, tabs, sliders, dropdowns, check boxes, a colour picker and search, in a flat dark style.
- Interface profiles: create, rename, copy and delete named profiles, share them across your characters, and export or import them as a code.
- Saved interface profiles take up less space, so you can keep more profiles before reaching the storage limit.
- New groups and alliances default to Leader loot.
- Companions follow at their normal speed by default, with extra catch-up acceleration disabled.
- Instance entry and waiting windows, including Dredgion's, stay on screen.
- Dredgion and other battleground queues can fill both sides with bots. Your companions join you when you use Group Entry.
- An empty world-bot database can recover a missing starting record. If existing bot data blocks recovery, the server log identifies it.
- Recruited alts and companions now equip bind-on-equip gear you give them, binding it as they put it on.
- Temporary Bots leave unbound gear and merchant stock alone, and wait for room in their cube before swapping to a two-handed weapon.
- Season Pass purchases save your inventory and return the same purchase result if you retry.
- Each of the six action bars now has its own page; bars 5 and 6 can be switched on and off separately.
- More interface settings: data panel position and size, clock and number formats, target readouts, per-bar opacity, and more HUD parts you can hide.
- Ticket recruits now have their own face, body, height and gender, instead of copying the character that recruited them.
- Fixed quest items that only drop in one area, like the Dukaki Amulet in Verteron, never dropping. Thanks to baTbjk1903.
- Fixed the server and the launcher failing to start on Windows set to Turkish. Thanks to baTbjk1903.
- Fixed the Hub pausing at Play because Road Bounty and two Find Group help quests were missing required files.
- Russian NPC quest dialogue uses larger, dark brown text on parchment. Apply the core update, then update Russian text from the Hub's Languages page.
- Bots now count as real players in PvP: killing one, or dying to one, gives Abyss kills, kill-quest progress, Abyss Points and XP.
- Bots walk smoothly again instead of stopping every few steps, and no longer hop back and forth on one spot.
- Bots keep walking while they work out a long route, instead of standing still first.
- Companions no longer lag behind and then jump forward when they start following you.
- Bots that get stuck near you now go and do something else instead of standing idle.
- Bots near you now say in chat what they are up to, like which quest they are handing in or that they are stuck.
- Bots walking up to a quest NPC no longer get pulled back and forth on the way.
- Road Wardens no longer jitter on the spot when a quest points outside their patrol.
- Inviting a bot that can't join now tells you why, for example that it is on road duty.
- Bots that have already ascended no longer crowd the starting zones Poeta and Ishalgen.
- Joining a bot's Find Group help post now tracks it for you: chat guides you and counts your progress.
- Help requests pay your Recruitment Ticket progress the moment the bot hands its quest in.
- Finishing a help request no longer shows "quest failed" next to "Request complete"; the quest now closes as completed.
- If you leave a bot's Find Group party, the bots stay together and keep at it, and you can rejoin them from Find Group.
- Your Find Group help request now fills the quest window and tracker, with its objectives, location and reward.
- Quest details now open straight beside the quest journal instead of jumping there.
- A help request with its objectives done now completes after a relog or with the bot offline; nobody walks the bot to its quest giver.
- Help request details now look like a normal quest: same title and colours, Locate and Track under the objectives, and Collect reward in the journal.
- The quest tracker now checks more than 14 quests, and its checked and history tabs show up to 1000 (they stopped at 14 and 7).
- You can now help up to three bots at once; each request has its own quest, buttons and Help requests entry.
- Help requests now show their objectives and counts under their title in the quest tracker.
- Helping a bot now completes a few seconds after the last objective while in its party; the bot then hands the quest in itself.
- Some bots are the type to kick you right before they hand in their quest and keep the credit. Choose who you help.
- Bots who challenge you to a duel now walk up, ask face to face, wait for your answer and fight back properly.
- Beating a world bot in a duel pays a small Kinah purse and some Abyss Points.
- PvP bots now fight on the move: instants no longer root them, ranged bots kite melee, and skilled melee circle to your flank.
- Skilled PvP bots interrupt your casts, save stuns and big skills for the kill, and defend only when in danger. Lower ranks react slower.
- You get XP and DP again in a party with higher-level helper bots; only the other players' levels count against you now.
- Help request counters in the quest tracker now update as soon as the quest journal does.
- Bots keep joining your Find Group party after you take the lead or start a fight, even if the bot that posted it dies.
- Accepting a Find Group travel window during a fight no longer removes you from the party; finish the fight and say 'tp'.
- Relogging no longer breaks your Find Group help party: the bots wait five minutes for you and take you back when you return.
- Relogging during a bot dungeon run, or while its bots wait at the entrance, no longer sends them home; they hold for five minutes.
- Road Wardens now patrol Cygnea and Enshar too, on long roads between their camps.
- Road Wardens walk much longer roads in Poeta and Altgard, passing through villages without stopping or fighting there.
- Enchanted and tempered gear offered on the Central Market can now be bought; those purchases used to fail.
- Boxes are priced by what they really contain, so cheap boxes no longer hold furniture or rewards worth millions.
- Food, drinks and potions that held one per slot, such as Fancy Club Beverage, Zest Tea and Fine Bracing Water, now stack to 1,000.
- The Black Cloud Marketplace no longer sells level enchantment stones, Stigma Shards or GM items; use the Alpha to Epsilon stones.
- Black Cloud Marketplace: ancient manastones cost a quarter, power shards undercut the merchant, and level 65 mythic wings cost ten times more.
- The Central Market no longer lists the All Altered State Dispelling Potion, and level 65 mythic gear there costs ten times more.
- Bootleg weapons and armour on the Central Market are now priced like the gear they copy instead of a few hundred thousand Kinah.
- The market's own traders no longer stock or buy Black Cloud Marketplace goods; players can still trade them.
- Crafted gear, furniture and other craft-only goods on the Central Market are now worth at least the materials they take.
- Items once tied to a merchant who never appears, such as level 60 manastones, now have real Central Market prices you can sell at.
- Untranslated placeholder items, GM items and the Unused Pet no longer appear in the Central Market, merchant bots or Black Cloud Marketplace.
- Black Cloud Marketplace scrolls, foods, emotes and pets that town merchants sell now cost at most three times the merchant price.
- Merchant bots now price rare gear near its Central Market value; purple items used to cost up to 22 times more.
- Joining a bot's dungeon run now names the dungeon, its bosses and pay, announces each boss kill, and shows your tickets at the end.
- Group dungeons are now tougher: bosses and elite monsters have more health and hit harder.
- In the Dredgion, bots now go for the Surkanas worth the most, back you up on yours, and open the hatches.
- Dredgion bots only take down the captain when it wins for your side, and call out each target in team chat.
- Bots now play the objectives in Kamar Battlefield, Engulfed Ophidan Bridge, Iron Wall Warfront and Idgel Dome too.
- There they go for the kills, supplies, capture points and generators worth the most, and only take down the boss when it wins.
- Bots shopping for gear upgrades no longer slow the server while they choose.
- In the arenas, bots now use relics, flame throwers and floor shifters and fight the arena monsters for points when no opponent is near.
- An Agent fight now draws every bot on its map, and sieges, artifacts, outposts, Agent fights and Balaur assaults are reported separately.
- Enemy bots now fight you on shared maps such as the Abyss, and enemy bots invade your homeland through open rifts.
- Bots on empty maps now rest at towns and outposts, so far fewer of them die while nobody is around.
- Companions no longer snap back while catching up to you.
- World bots now buy gear they can wear on the Central Market with their own Kinah, so their equipment improves over time.
- Bots out of your sight now think less often, so busy maps run lighter. Bots you can see behave exactly as before.
- Bots near you now take quests in your area instead of leaving, and bots on quiet maps hand in finished quests while you are away.
- After a Find Group dungeon's final boss, the bots say goodbye in party chat and play a victory, clap, thank or salute emote.
- Merchant bots now sell power shards and other stackable goods in stacks, priced per unit, and you can buy as many as you need.
- A bot's gear quality and combat rank now show inside the target window, and party members' names take their gear colour with rank stars.
- Bots now enchant weapons and armour with their own stones and Kinah, including world bots on quiet maps.
- You can buy enchanted and tempered gear on the Central Market, with rarer stock at higher levels.
- Boxes and bundles now reflect their rewards in market prices, and items found inside boxes have more useful prices.
- Crafting bots no longer stand still for minutes in towns while waiting to reach a workbench.
- Bots no longer walk on invisible floors, so they stop appearing to fly in places like Sanctum.
- Stuck bots now leap far less often.
- Each world bot now follows its own Stigma build, so bots of one class differ in skills and gear.
- Crafting bots you see now walk to real trainers and workbenches to do their work.
- World bots can now pass their expert and master crafting quests at the real cost, even on maps with no players.
- Bots with a chosen Stigma build now seek and wear gear that suits that build.
- Beshmundir and Gelkmaros repeat quests now pay bonus supplies, and the Warped Rift event pays potions for your level.
- Rift Stones and alliance General hunts now pay medals, and General hunts have a small chance of armour for your class.
- The Swimsuit Swap event quest now gives you the swimsuit.
- Buying, selling and moving items on the Central Market now respond far faster.
- Setup now checks free space first, names the short drive, and downloads to your game drive when the Setup drive is full.
- Ticket recruiting now plays a different animation for better results: emerald for Good, lightning for Great and gold for Excellent, each building longer.
- Recruit results no longer flash on screen before the summoning animation starts.
- Companions now finish walking to a quest corpse or object instead of stepping back and forth between it and you.
- Male and female companions now have their own portraits for every class, on recruit results, cards and profiles.
- Free bots passing your fight now join in against elite monsters, or when your health is low. The kill and its rewards stay yours.
- Bots now travel across their map to hunt monsters that drop the gear they want.
- Bots no longer dive down elevator shafts or sink through town floors when they get stuck.
- Falling a long way now ends when you hit the floor, instead of partway down.
- Road Wardens who belong to a player's legion now stay on patrol.
- Large companion parties keep their line formation close, and companions can equip stat-bearing remodel armor they own or earn.
- The companion equipment window lets you inspect equipped Stigmas and other items outside the paperdoll.
- Road Wardens can still offer rescue after you reconnect while dead from a monster attack.
- Bots no longer pile up on rock ledges. A stuck bot leaps down, or moves to a new hunting spot if that fails.
- New bots start out against monsters they can beat, instead of dying and reappearing over and over in starter zones.
- Bots hunt elite monsters for the gear they want, and ask for help when one is too strong for them.
- Bots buy gear on the Central Market with budgets that match their level.
- Bots keep fighting instead of healing themselves too early, and no longer stand around for hours on empty maps.
- Summon now works while your Find Group party waits at a dungeon, brings everyone who can come, and explains who couldn't.
- Targeting yourself or a monster no longer blocks Summon.
- Dungeon parties from Find Group keep filling after you join, and late arrivals wait with the group instead of teleporting to you.
- Faces catch the light with more natural depth around the eyes, nose and lips.
- You can now move the Spirit Bar with Move UI, and it no longer hides its Pet Auto-attack button behind your first action bar.
- Monsters no longer gain Razorlight Veil and other self-buffs from your skills.
- Exploding monsters no longer hit you with their own self-destruct damage.

### New

- See a bot's gear rarity and combat rank beside the target and party windows, and in the Find Group hire question.
- World bots now have real trades. They gather and craft even on maps with no player, using real materials and their own Kinah.
- Bots trade through the Central Market: gatherers keep it stocked, and crafters post buy orders you can sell into.
- Bots differ in how they trade. Some sell little and often, while hoarders build up big stocks and sell in large lots.
- Open Help requests from Find Group to review companions' requests, keep accepted objectives after reconnecting, and track, locate, abandon or collect rewards.
- Invite a Road Warden for a free escort toward either end of the road, lasting up to 15 minutes.
- Take a daily Road Bounty from a Warden for XP and Kinah. Every third completed bounty earns a Recruitment Ticket.
- Nearby Road Wardens answer monster distress, offer safe roadside resurrection and share a protective blessing.

### Improved

- Bots now use traps, totems, servants, summoned areas, dashes and stealth in real fights, and their Stigma builds include these skills.
- Game updates and other mods are less likely to stop Aion launching when you use the Vulkan option or cursor fix.
- Fire Temple, Nochsana, Beshmundir, Empyrean Crucible and 15 more dungeons can now pay Recruitment Tickets and teach your companions when you finish them.
- Road Wardens walk longer roads outside settlements, wear regional company names and titles, and report nearby threats when selected.
- Road Wardens spread out along roads. Extra Wardens return to ordinary field activity until a patrol place opens.
- Warden help leaves your loot intact. Earn full XP and bounty credit when your team deals at least a fifth of the combined damage.
- World companions now hunt monsters that drop the gear they want, and companions after the same item split up.
- Help requests now use a tidy board you can filter and page through, showing each request's map and level range.
- The Party quest tracker now shows where to go for every quest, with a button that marks it on your map.
- Repainted base player faces and bare bodies in much higher resolution, with sharper eyes, silky skin and a soft sheen. Face variations are sharper too.

### Fixed

- The Nether Dragon King's Sealed Box from the Season Pass lets you choose your weapon or shield again, as it promises.
- World bots fill the world properly again. A bot with nowhere to land could hold all the others up.
- A Map Made of Stone now gives you its random crafting design.
- Pollution Solution now gives you its crafting materials, and fortress quests pay their bonus medals.
- You have the intended time to use a chain skill after the previous skill hits.
- You leave the world as soon as quitting finishes; losing your connection keeps your character in the world for ten seconds.
- You can finish affected campaign quests without missing conversations or stalled steps.
- You land reliably after flight transports, including Ascension and early campaign flights.
- You can progress through Empyrean Crucible's revised stages, bosses and bonus rounds with your companions.
- You take corrected fall damage, return to your bind point immediately after a lethal fall, and avoid fall damage from lifts.
- Server hosts can still adjust fall damage amounts and heights in the server settings.
- You can complete escort quests when the follower reaches its destination.
- You see other players start, stop, glide and move on platforms correctly.
- You get five full minutes to duel after the countdown, and teleporting ends your duel.

- Fixed warehouse deposits stopping before all slots were filled and items disappearing when you dragged them.
- Fixed Monodia in Henor Village so you can take the quest Desperation from her instead of getting a load error.
- Fixed travelling merchant shops so you receive purchased items and see a reason when a purchase is refused.
- Fixed companion help requests causing errors when world companions arrive, and reduced pauses during companion decisions, companion trading and Central Market updates.
- Fixed long server freezes when too many world companions filled the game server's memory.
- Fixed world companions staying idle without a destination and getting stranded in areas unsuitable for their level.
- Fixed world companions skipping their equipment goal refresh.
- Fixed Show location doing nothing on Help requests.
- Fixed the Party quest tracker showing no turn-in location when the NPC is on another map.
- Fixed the game server taking minutes to stop after using Find Group invitations, which made the Hub's Stop buttons look stuck.
- Fixed Central Market errors appearing in the server log when the game server stops.

- Fixed a "load fail" message when you confirm a quest reward again at an NPC offering a follow-up quest.
- Fixed companions drawing and sheathing their weapon over and over between buffs and heals.
- Updated optional HD world textures correct dotted patterns and harsh lamp glow. Install the ZIP inside the RAR from the Hub.

## 0.98.11 - New Companions collection, Recruitment Tickets and road merchants (2 November 2026)

Build your Companions collection, watch each new recruit's reveal, and choose who joins your party. Road Wardens, regional merchants and new Journey chapters give you more to discover as you play.

Your characters, progress and settings carry over.

### New
- **Companions collection:** browse illustrated companion cards, filter and sort your collection, and open an Overview to see each companion's details.
- **Recruitment Tickets:** spend tickets shared across your account to recruit companions. Your results stay in your collection until you invite them into your party.
- **Earn Recruitment Tickets:** complete challenging instances or win PvP matches to earn tickets for your account.
- **50 starter tickets:** your account receives them once when you first open the ticket wallet, including through Companions. Existing accounts receive them too.
- **Recruitment reveal:** see your new companion's appearance in an animated reveal. Use Continue or Skip to move through the results.
- **Companion recycling:** recycle a Ticket Recruit for Ticket credit, Learning XP for another chosen Ticket Recruit, and Kinah. Review the rewards before confirming.
- **Hire world companions:** check a companion's hiring price and confirm the cost before inviting them into your party.
- **Gear plans:** save equipment presets and see which pieces your companion still needs.
- **Stigma builds:** choose from four builds for each advanced companion class.
- **Collection rewards:** grow your collection's Renown, earn Kinah stipends, and follow companion progress through Chronicle and Season Pass goals.
- **Share gear:** transfer earned or gifted equipment between active Ticket Recruits in your collection.
- **Road Wardens:** meet companions who patrol roads and fight nearby monsters. Invite one to escort you along the road.
- **Regional merchants:** browse changing regional stock. Merchants in Oriel and Pernon also sell housing goods.
- **Companion quest goals:** follow companion-help objectives in your quest journal and tracker, with more room for active quests.
- **Journey chapters:** follow six chapters covering recruitment, companion growth, party help and fighting together, with titles to earn along the way.

### Improved
- **Companions look after their rewards:** while idle, they claim Pass rewards and stipends, collect Daeva Pass reward mail, and open reward boxes.
- **Party orders:** companions prioritize your orders and combat. Recruited road companions pause their patrol duties while helping you.
- **Companion windows:** read clearer Benefits, mission, reward and party-quest pages, with collection actions available directly on companion cards.
- **Find Group:** use clearer companion listings, party vacancies and party-filling offers to find help for your group.
- **Journey:** enjoy updated artwork and reopen the continuation page whenever you want to pick it up again.
- **Loot windows:** move the loot-roll rows together. Rows close gaps after rolls finish and wrap to fit shorter screens.

### Fixed
- **Recruitment artwork:** fixed the red “Replace Me” screen during companion recruitment.
- **Warden patrols:** road Wardens now choose roads that have monsters to fight.
- **Journey connections:** fixed opening Journey when you connect to a server on another computer.
- **Quest conversations:** corrected F, 1 and Enter controls when speaking with NPCs.
- **Pollution Resolution:** repaired Lepios's quest conversation and moved a trapped Cantas Coast Sea Starturtle out of collision.
- **Warehouse:** corrected right-click item transfers.

### For server hosts
- **Temporary Bots:** free recruitment is off by default, including saved Temporary Bots. Ticket recruitment and recruiting your account characters are available.
- **Enable free recruitment:** in `Server/game-server/config/playerbots/playerbots.properties`, set `gameserver.playerbots.generated.enable = true`, then restart GameServer.
- **Turn it off again:** set `gameserver.playerbots.generated.enable = false`. This also blocks recruiting missing Temporary Bots from saved parties.
- **Starter grant:** in `Server/game-server/config/playerbots/features.properties`, `gameserver.playerbots.tickets.starting = 50` controls the once-per-account grant. Set `0` to disable future grants.
- **Existing ticket balances:** starter tickets add to your balance once. Changing the grant amount or relogging does not award them again.
- **Shared server address:** in `Server/server-address.properties`, set `server.address` to the IP address or hostname your players connect to, then restart the servers.

## 0.98.9 - Language packs use space on the game's drive (1 November 2026)

You can use optional languages without their temporary files filling your system drive.

### Fixed
- **Language-pack storage:** language preparation now uses the game's drive. Pressing Play also removes temporary files left by earlier versions.

## 0.98.8 - Clearer installation help when files are missing (31 October 2026)

Setup now explains when you have opened an update folder instead of a complete game installation.

### Improved
- **Incomplete installations:** choose Use Existing Repack to find your game, or INSTALL to download the full game into another folder.
- **Installation checks:** Setup checks essential game files before saying you are up to date.

### Fixed
- **Missing installer tools:** Setup downloads the tools it needs when you open an update folder without them.

## 0.98.7 - More languages and smaller update downloads (30 October 2026)

Choose your preferred text and voices, and download only the parts of an update you need. The Hub shows how much is left and lets you pause language downloads.

### New
- **More text languages:** download German, French, Spanish, Russian or Simplified Chinese text and NPC dialogue from the Hub's Languages page.
- **Separate voice choices:** choose English, Korean or Japanese voices independently of your text language. Korean text is also available.
- **Offline language packs:** use Install ZIP in the Hub to install a supported language pack you have already downloaded.

### Improved
- **Smaller updates:** updates reuse matching installed files and completed downloads, so you download less when updating or retrying.
- **Clear download progress:** see percentage, speed, time remaining and package counts, followed by separate installation progress.
- **Language selection:** choose installed languages in the Hub or launcher. Your selection saves immediately for your next Play.
- **Language downloads:** see pack sizes and download progress, with pause and resume controls.
- **Older HD downloads:** install recognized older HD texture ZIPs directly through the Hub.
- **Launch settings:** Save settings now uses the same gold button style as Apply languages.

### Fixed
- **Hub upgrades:** older Hubs continue the game update after upgrading themselves. New installations check for the latest update before finishing.

## 0.98.5 - Map Codex, Wardrobe dyes and camera controls (29 October 2026)

Find where gear drops, build an account-wide dye palette, and adjust your camera. Find Group also makes it easier to fill a party away from dungeon entrances.

### New
- **Map Codex:** search items and creatures, inspect drops, and mark recorded creature or merchant locations on your map.
- **Connected Codex views:** move between the map and Central Market Codex without losing your searches, filters or place in the results.
- **Wardrobe dye collection:** register permanent dyes to unlock their colours across your account, then preview and apply them through Wardrobe.
- **Dyes in saved outfits:** save palette colours with your outfits and apply or remove registered colours for free.
- **Aether Palette:** earn it on the Season Pass free track at level 19 to unlock the full dye palette.
- **Camera controls:** adjust your field of view and maximum zoom in Aetherfall Interface's Camera options.
- **Share interface layouts:** export and import profile codes to save or share your window positions and interface choices.
- **Text and voices:** choose English or Korean text, and English, Korean or Japanese voices independently in the launcher.

### Improved
- **Find Group:** post or apply for dungeon groups away from entrances, browse companion groups, and receive party-fill and travel offers.
- **Window positions:** Companions, Account and Marketplace remember where you drag them for each character.
- **Companion lists:** scroll saved parties and see clearer labels for Temporary Bots, Account Alts and World Bots.
- **Codex browsing:** use clearer filters, creature details, item tooltips and Back navigation when looking for drops.

### Fixed
- **Stigma controls:** restored equipment controls in Profile.
- **Account boons:** corrected slots, timers and Permanent labels.
- **Wardrobe:** fixed repeated Apply Changes requests.
- **Marketplace filters:** fixed clicking the maximum-level and maximum-price fields.
- **Quests and monsters:** repaired Gulkalla's You Gotta Stop Umkata conversation and corrected misplaced or overlapping monsters.
- **Companion spirits:** improved recovery when spirits stop following or become stuck.

## 0.98.4 - Clearer windows and smoother camera turning (27 October 2026)

Read larger text in Aetherfall windows and arrange your interface more easily. Camera turning follows your mouse without the earlier snapping.

Your characters, progress and settings carry over.

### Improved
- **Larger text:** Account, Season Pass, Wardrobe, Marketplace, Journey and Companions use a larger shared text size.
- **Companion priorities:** companions focus on party combat before looting or quests, and collect nearby loot while you stand still.
- **Smoother windows:** window positions and transparency stay steady through loading screens and zone changes.

### Fixed
- **Camera and tooltips:** corrected right-click turning, pointer speed and tooltip positioning. Older world-tooltip Mover choices switch to Cursor once.
- **Interface layout:** Move UI Reset restores window positions, shortcut bars move together correctly, and the quest tracker can move vertically.
- **Remember Login:** the startup window appears correctly in the taskbar and Alt+Tab.

### For server hosts
- **Window text size:** in `Server/game-server/config/main/html.properties`, set `gameserver.html.window.text.scale`; `100` is the new default and `0` restores the previous size.

## 0.98.3 - Reliable tooltips and quitting (26 October 2026)

Tooltips work from your first hover on a new character. This update also repairs a crash at the end of the quit countdown.

### Fixed
- **Quit countdown:** fixed a crash when quitting after interface windows had been closed or recreated.
- **First-use tooltips:** world and interface tooltips follow your selected mode immediately on new characters.
- **Find Group:** restored companion recruitment announcements in the Find Group chat channel.
- **Boons and target display:** corrected Aetherfall Boons item information and restored missing target DP-bar artwork.

## 0.97 - The Unbroken Field quest story (25 October 2026)

Continue The Writing on the Wall with The Unbroken Field, a sixteen-quest story across Verteron. Follow new objectives, conversations and rewards.

### New
- **The Unbroken Field:** play sixteen Verteron quests with new dialogue, quest items and rewards.

### Improved
- **Quest tracking:** see clearer target markers and progress when hovering over quest targets.
- **Group difficulty:** monsters respond to nearby parties and alliances, including companion groups, and show their updated health before combat.

### Fixed
- **Quest progress:** corrected item collection, conversations and completion pages.
- **Window opening:** fixed windows jumping or briefly appearing without your saved transparency.
- **Inventory and menus:** corrected inventory sizing and placement, disappearing menu buttons, and missing artwork after theme changes.
- **Account and Companions:** corrected Account Details and companion-window text sizing.

## 0.96.6 - A livelier world, tougher monsters and better loot collection (24 October 2026)

Meet world companions forming legions and gathering near active areas. Open-world monsters gain adjustable difficulty, and companion recovery and loot collection work more reliably.

### New
- **World companion legions:** generated world companions can form legions and join dungeon queues.
- **Nearby activity:** world companions visit active player areas, with more visits to cities.
- **Open-world difficulty:** monsters start with doubled HP and 1.25 times PvE damage, with extra difficulty for nearby parties and alliances.
- **Move the countdown:** position the Countdown Timer through MoveUI, even before a timer appears.

### Improved
- **World population:** generated world companions refresh over time, with gear, skills and quests suited to their levels.
- **Water safety:** world companions avoid deep water and try to reach shore before resting.
- **Field recovery:** companions use recovery skills, Treatment and supplies before sitting, and continue adventuring when healthy.
- **Loot collection:** companions find nearby corpses and collect won items and Kinah more reliably before travelling onward.

### Fixed
- **Verteron quests:** repaired gathering and hunting progress, Kato's appearance after Bubblegut, and Khidia's Plumis scouting route.
- **Quest drops:** closing a corpse no longer breaks quest-item collection. Shared quest drops go to a player who needs them before a companion.
- **Window backgrounds:** corrected chat and companion command-bar transparency.

## 0.95 - A new Marketplace window and companion PvP (24 October 2026)

Browse the Black Cloud Marketplace in a movable window and review purchases before buying. Companions can also help with faction fights, while world companions travel through open rifts.

### New
- **Marketplace window:** move and resize the shop, browse categories, inspect items, review purchases and check your purchase history.
- **Companion PvP:** companions help with your attacks and orders, and defend against enemy players, world companions and pets.
- **Rift travel:** world companions can journey through open rifts and bring their parties along.

### Improved
- **Class combat:** improved skill choices for Ranger, Gunner, Songweaver and Aethertech companions.
- **World travel:** world companions avoid routes that previously blocked them and travel more smoothly between areas.
- **Interface editing:** improved window selection, snapping, Save and Cancel, tooltip placement, and menu controls.
- **Setup downloads:** downloads make better use of working mirrors and explain failures more clearly.

### Fixed
- **Dungeon encounters:** repaired Taloc's Hollow progression and boss mechanics, Gellmar's Protective Barrier, and Macunbello's encounter.
- **Quest progress:** restored affected quest items, conversations and rewards in Altgard, Pandaemonium, Morheim and Beluslan, including Abyss-entry quests.
- **Companion travel:** corrected spirit following, stair spacing and world-party formations.
- **Camera and screenshots:** corrected jumps when starting a camera drag and restored Print Screen's game screenshot action.
- **Camp raiders:** fixed raiders stopping after their first movement step.

## 0.94 - Account Fame, companion windows and optional HD textures (22 October 2026)

Build Fame across your account and manage companions in their own window. You can also reshape your interface and choose optional HD world textures.

### New
- **Account Fame:** earn Combat, Life and Legend progress, tier bonuses and daily Kinah stipends. Track Fame, Boons and Chronicle in Account.
- **Companions window:** manage gear, Stigma builds and party Pull, Kill, Crowd Control and Clear orders in a movable, resizable window.
- **Aetherfall Interface:** save HUD profiles, change action-bar layouts, and arrange windows with snapping and screen guides in MoveUI.
- **Launcher themes:** choose themes and browse your installed modifications in the launcher's Mods window.
- **Optional HD textures:** download and install the HD world-texture pack through the Hub's Mods & tools page, or switch back to standard textures.

### Fixed
- **Equipment exchanges:** restored Noble Garden shops, Protectorate, Recruit and Commando exchanges, and faction Ceramium fragment exchanges.
- **Interface placement:** corrected overlapping item comparisons, map tooltips, and target and aura movement controls.

## 0.93.2 - Protectors Hall travel and closer companions (18 October 2026)

Use the new Protectors Hall teleport statue in Sanctum. Companions catch up more directly, and Cursed Zirius's quest works through its day and night stages.

### New
- **Protectors Hall statue:** travel through Sanctum's connected city routes using the new statue and its map marker.

### Improved
- **Companion catch-up:** companions take more direct routes toward you and regroup more readily when you stop.
- **Teleport timing:** the progress bar matches the teleport's actual casting time.

### Fixed
- **Cursed Zirius:** repaired day and night forms, the low-health spring cure, and the human reward NPC.

## 0.93.1 - Better following on slopes and lifts (18 October 2026)

Your companions follow more reliably across changing ground and regroup after a fight. Saved parties are easier to recruit when space is tight.

### Improved
- **Companion following:** improved movement on slopes, structures and changing floors, plus regrouping when you stop or combat ends.

### Fixed
- **Saved parties:** fixed recruitment failing when the full formation could not fit nearby.
- **Attack orders:** explicit attacks work in Passive mode and explain why an order cannot be followed.
- **Lifts:** corrected waiting and riding behavior.
- **Dangerous Probability:** repaired the quest's reward and payment step.
- **Companion window:** removed an unwanted dark rectangle from the header.

## 0.93 - Stigma controls and better companion travel (18 October 2026)

Equip and remove Stigmas from Profile, or open Upgrade to charge them. Your party also gains clearer distance controls and better travel routes.

### New
- **Profile Stigmas:** equip or remove Stigmas and open the charging window with Upgrade.
- **Party distance:** use the 2, 4 and 8 metre buttons to set companion spacing together.
- **Travel routes:** companions gain more routes between areas, including lifts and suitable jumps or drops.

### Improved
- **Following:** companions adjust their spacing to your movement speed and continue travelling between actions.

### Fixed
- **Quest rewards:** restored missing magical reward choices.
- **Stigma labels:** corrected buttons and tooltips displaying question marks.
- **Stopping servers:** Setup's Stop buttons now close finished server consoles instead of leaving repeated confirmation prompts.

## 0.92.2 - Pet interactions restored (18 October 2026)

You can use the previous pet interactions again after the recent reaction changes caused problems.

### Fixed
- **Pet interactions:** restored the earlier pet reactions and interaction behavior.

## 0.92.1 - Broker stock returns on fresh installations (17 October 2026)

New installations can fill their broker markets again. Existing installations with missing market sellers are repaired when you start the servers.

### Fixed
- **Missing broker sellers:** restored the market sellers needed to stock both factions' brokers.

## 0.92 - Legion invitations and better lift travel (17 October 2026)

Ask companions by name about legion invitations, and ride lifts with a less crowded party. Quest reward previews now match the permanent rewards you receive.

### New
- **Legion invitations:** address a companion by name to ask to join its legion.

### Improved
- **Lift travel:** companions queue with space between them, use separate riding positions, and step off at their destination.

### Fixed
- **Quest previews:** corrected previews for the permanent Ninja motion card and Tiamat Whelp egg.
- **Companion windows:** corrected unreadable Saved Parties text and made room for loot-roll controls.
- **Pet reactions:** corrected rejected interactions and restored varied mood reactions; these reaction changes were later reversed in 0.92.2.
- **Companion ranks:** fixed saving newly earned ranks and later rank changes.
- **Setup updates:** prevented older updates replacing newer versions and made update failures stay visible.

## 0.90 - Permanent quest rewards and clearer server controls (17 October 2026)

Earn a permanent Ninja motion card and a Tiamat Whelp from two quests. Setup gives you clearer startup and shutdown controls.

### Improved
- **Seriphim's Teachings:** you now receive the permanent Ninja motion card, including idle, run, jump and rest motions.
- **A Passion for Pets:** you now receive a permanent level 1 Tiamat Whelp egg, with auto-loot and food, drink and scroll support.
- **Server controls:** use separate Stop buttons for each server and clearer startup choices, with the database shutdown button last.
- **Startup messages:** see which stage failed and read longer error details by hovering over the message.

### Fixed
- **Starting servers:** fixed Setup getting stuck after the database started instead of continuing to start the servers.

## 0.89 - World companions start across both factions (17 October 2026)

World companions can be created for both factions even when everyone online is playing in only one faction's homeland.

### Fixed
- **World population:** corrected repeated companion creation failures when the only online players were in the opposing faction's area.

## 0.88 - World companions start on fresh installations (17 October 2026)

World companions now appear when you start a newly installed repack.

### Fixed
- **First startup:** repaired fresh installations where the world-companion population could not start.

## 0.87 - Multiclient and installation repairs (17 October 2026)

You can launch another game client by reopening the launcher and pressing Play. Use a separate account for each session.

### Fixed
- **Multiclient:** restored launching more than one game client.
- **Setup detection:** completed installations are recognized correctly instead of prompting you to download the full game again.
- **Launcher warnings:** corrected false warnings about missing modifications.
- **Season Pass:** repaired errors when reading Pass dates and times.
- **Patrols:** corrected respawning patrols and their formations.

## 0.86 - Welcome to Aetherfall (17 October 2026)

Install Aion 4.8 with its servers in one Windows folder. Build a companion party, share quests with your alts, and meet independent adventurers around the world.

### New
- **Complete game setup:** download, install, launch and update through the graphical Setup, with pause and resume support.
- **Party companions:** recruit your offline account characters or Temporary Bots, then manage their roles, formations, skills, gear and combat behavior.
- **Shared quests:** your grouped alts catch up on completed quests and share new completions, earning the usual XP, Kinah and class-suited rewards.
- **Journey choices:** begin at level 1 or take the level 10 ascension route with your companions.
- **Larger groups:** recruit companions into parties and alliances, with summon, recall and resurrection controls.
- **Companion services:** trade gear and Kinah, manage companion mail and warehouses, and choose equipment and supply policies.
- **Independent adventurers:** world companions quest, fight, gather, craft and visit towns, with saved characters and progress.
- **Loot rolls:** use compact Need, Greed and Pass windows with item pictures, tooltips, timers and displayed choices.
- **Central Market:** buy and sell items, check trade history, and collect market purchases.
- **More character services:** browse the Cash Shop, customize appearances in Wardrobe, and earn Season Pass rewards.
- **More storage:** use 189 base inventory slots, expand up to 288, and search warehouses with 360 character slots and 540 account slots.
- **Launcher options:** choose graphics settings, use remembered login and speech bubbles, and open Aetherfall services from the game menu.
- **Repeat dungeon visits:** dungeon entry limits are off by default, so you can return more often once you meet the other entry requirements.

### Improved
- **Party combat:** companions use class-specific attacks, healing, support and positioning, and follow you across changing terrain or while gliding.
- **MuMu hunts:** affected MuMu quest targets and Rampaging Mosbears return sooner after being defeated.

### Fixed
- **Dungeon progression:** repaired affected quests, bosses and exits in Theobomos Lab and Adma Stronghold, along with several Steel Rake encounter mechanics.
- **Bosses and drops:** corrected Lannok and Triroan's boss displays and restored Silikor's drops.
