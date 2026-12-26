# Dynamic Events

World events built on Guild Wars 2's dynamic event system, as the official Guild Wars 2 wiki
describes it (pages Dynamic event, Meta event, Secrets in the Swamp, Defeat the shadow
behemoth, World boss). A Road Warden on its beat calls for help, the event grows through
several parts, and a won chain ends with a boss fight. Failure is a branch, not an end: a
lost part opens a recovery event, and a lost chain leaves the raiders holding the road.
Everyone nearby (players and world bots) takes part without signing up, and rewards follow
each person's contribution.

## How it follows Guild Wars 2

| Guild Wars 2 | Here |
| --- | --- |
| Events start when players come near, from NPCs, or on timers | A Warden that sees a player asks for help; a held road starts its retake when a player comes near; a chain can also have a timer (`schedule`) |
| "Once an event has triggered, it will develop whether or not a player attends it" | Events never give up for lack of players; the Warden and bots fight on, and the outcome stands |
| Outcomes change the area (raiders occupy a fort until players retake it), and can last until a server reset | A lost chain leaves guards on the road; its Warden falls back, merchants turn before it, and "Retake the Road" waits for players; a restart clears it |
| Scaling at once with everyone around: more enemies, higher counts, veterans and elites; most events scale for up to 10 players, group events and bosses much higher | Live rescaling every wave and every 10 s for the boss; Elites join from 5 participants; normal parts cap at 10, Group Events and bosses at 40 |
| [Group Event] label for harder events | Camp stages and every boss fight read "[Group Event]" |
| Shadow Behemoth: untargetable until its portals (5, 9, 13) fall, at 75/50/25% | The leader is shielded at each phase until its reinforcements fall; each phase brings more |
| Everyone who participates gets 100% of the XP and their own loot ("as if they were the only participant") | Event monsters pay every attacker the whole kill; other helpers roll personal loot by the native drop calculation (custom, global and event rules; `DropRegistrationService.personalDrop`) |
| Credit from damage, healing, reviving and objectives | Damage, plus half of the threat drawn beyond it (healing, tanking), shared across online in-area party/alliance/companion squad members (`teamCreditShare`), plus walking with the Warden on an escort; Wardens leading an event release walk gait, keep goal lock, and suppress out-of-combat sit/loot/distress detours |
| Rewards per event by medal: Gold 100%, Silver 85%, Bronze 75%; a failed event pays half; 7% of a level at the event's level; 10+ levels away earns nothing | The same, paying XP, Kinah and Warden's Marks (account-bound currency `186099001`) for every part including recovery parts (chest refusal also reports the level-gap message upfront) |
| World boss chest once per character per day, bonus chest with guaranteed rare gear once per account per day | Defeated leader spawns a World Event Chest (`839181`, `EventChestAI`, grounded 2 m beside the leader with exact-spot fallback) for 5 minutes that each participant opens once for their daily chest (Kinah, Warden's Marks, Raider's Satchel `188099001`, Recruitment Ticket, chance at the chain's named rare drop) plus the daily account bonus chest (Superior-or-better gear from the leader's native drop, falling back to the chain's named drop, then Recruitment Tickets); Zone Meta World Boss chests welcome higher-level participants too (`EventRewards.chestEligible`) |
| "New Event Nearby" when entering an event's range; event assistant; map markers | Centre-screen "New Event Nearby" on entering; the World Event journal and tracker entry; World Event Assistant HUD (`1.4.23` UI-scale clamp, always-on MoveUI `0x827` live preview & CHS localization); up to 4 simultaneous World Map pins for live road events and Zone Meta World Bosses (`loot_codex.h` + `event_assistant.h` `events`/`bosses` feeds in Core `1.3.34`); movable HUD Codex shortcut button (`/codex`), Companions-themed Codex World Events tab (`Live Now` + `Locate on map`) |
| After an event, NPCs talk, move on, or open temporary shops | The Warden and bots speak and cheer; a faction Warden Quartermaster (`839182` Elyos / `839183` Asmodian) opens a temporary Warden's Mark stall at the won event (and stands permanently in Sanctum and Pandaemonium) selling Raider's Satchels, level-banded consumable/manastone packs and Warden cosmetics |

Not copied: Guild Wars 2 lowers stronger players to the event's level (Aion has no such
system, so the reward level gap applies instead), and draws a custom event area circle or
arbitrary minimap pin (`DlgRadar::Draw` at `Game.dll` `0x866880` has no native dynamic minimap
icon list beyond static POIs at `0x1325f48`, party members, live spawned actors, and the
single `/where` Locate beacon; live event NPCs appear natively as radar entities).

## Module layout

The feature is its own module. It reads the Warden and bot systems through one bridge and
changes nothing in them beyond single-line hooks.

| Part | File | Role |
| --- | --- | --- |
| Settings | `config/dynamic-events/dynamic-events.properties`, `configs/main/DynamicEventConfig.java` | Switches, ranges, timers, scaling, rewards |
| Chains | `config/dynamic-events/chains/*.json` | Data-driven event chains: stages, branches, narration |
| Catalogue | `services/dynamicevents/EventCatalogue.java`, `EventChain.java` | Loads and validates chain files |
| Engine | `services/dynamicevents/DynamicEventService.java`, `DynamicEvent.java` | Start, tick, stages, branches, scaling, shields, credit, loot, schedules, clean-up |
| Zone Metas | `config/dynamic-events/metas.json`, `EventMeta.java`, `EventMetaCatalogue.java`, `EventMetaService.java` | Regional warband pressure, parallel pre-events, fixed-landmark World Bosses, staggered 4h timers |
| World state | `services/dynamicevents/EventWorld.java` | Roads the raiders hold after a lost chain, and their retake |
| Daily chests & history | `dao/DynamicEventDAO.java`, `services/dynamicevents/EventHistory.java` | Once-a-day claims (`dynamic_event_chests`, `dynamic_event_bonus`) and persistent per-map win history (`dynamic_event_history`) |
| Spawns | `services/dynamicevents/EventSpawns.java` | Picks native monsters of the map, spawns waves, objects/captives/defend targets, scales the boss |
| Narration | `services/dynamicevents/EventNarration.java` | Warden and boss speech, centre-screen notices, emotes |
| Rewards | `services/dynamicevents/EventRewards.java` | Gold/Silver/Bronze tiers, per-part XP and Kinah, leader and bonus chests |
| Chat lines | `services/dynamicevents/EventTracker.java` | Headline and live objective in chat |
| Journal & Codex | `services/dynamicevents/EventJournal.java`, `EventCodex.java` | Quest-journal card (wrapper quest 14979), Assistant feed, and Codex World Events & Zone Metas tab |
| Bot bridge | `services/dynamicevents/EventBots.java` (contract), `services/playerbot/PlayerBotDynamicEvents.java` | Warden trigger, bot recruitment, travel and targeting |

Hooks outside the module (one line each): `GameServer` start-up, `NpcController.onDie`,
`PlayerBotWardens.observe`, `PlayerBotRoadDuty.travel`, `PlayerBotSession` enemy selection
and its world-travel strategy, `Config` loading of the settings file, the card route in
`PlayerBotHttpService`, native Abandon in `CM_DELETE_QUEST`, full kill credit in
`NpcController.doReward`, `Npc.isInvulnerable` (an NPC shown invulnerable takes no server damage),
`AIActions.handleUseItemFinish` (`DynamicEventService.objectUsed` for `RESCUE`/`COLLECT` objects),
`TribeRelationService.isHostile` (`DynamicEventService.opposes` so raiders attack `DEFEND` objectives),
merchants avoiding a held road in `PlayerBotRoadDuty.travel`, and its read-only `all()` for the
schedule's Warden choice.

Other files of the feature: the wrapper quest's server template (`quest_data.xml`, quest 14979)
and handler (`data/handlers/quest/aetherfall/_14979DynamicEvent.java`), its client package
(`client-mods/custom-quests/Quests/14979-DynamicEvent`), the fourth card slot in Aetherfall
Core (`client-mods/aetherfall-core/help_quest.h`, `event_assistant.h`, `loot_codex.h`),
Phase 2 loot templates/AI (`EventChestAI.java`, NPCs `839181–839183`, custom items/goodslists),
and the GM shortcut (`data/handlers/admincommands/DynEvent.java`).

## How a chain runs

1. **Trigger & Preparation.** A public Road Warden on a field beat sees a player of its faction.
   With the configured chance, and when the beat, map and server are under their limits and off
   cooldown, the Warden validates the local monster pool and begins a chain whose level band fits
   the beat (`trigger: warden`), opening with a short preparation rally (`nearby_prep_seconds`,
   15 s default). On maps with online open-world players, periodic ambient road triggers
   (`ambient_interval_minutes`) and scheduled chains (`schedule`) also validate a fitting monster
   pool before announcing — falling through to other road beats if one spot has no eligible
   monsters — and enter a Guild Wars 2–style preparation phase (`prep_seconds`, 60 s default)
   during which the Warden halts patrol at the staging point, calls allied Wardens and world bots
   to rally, shows the event pin on the World Map (`M`), Event Assistant HUD and Codex with a live
   countdown, and then launches Stage 1 when the timer finishes. A held road starts a
   `trigger: occupied` chain immediately when a player of its faction comes near.
2. **Stages.** Each stage has a type:
   - `KILL`: defeat a number of attackers that arrive in waves. With `protect`, the Warden
     must survive.
   - `ESCORT`: the Warden walks to the reported camp of the nearest native elite; ambushes
     spring on the way.
   - `DESTROY`: shatter spawned native destructible objects (`crate`, `totem`, `altar`,
     `portal`, `crystal`) guarded by waves of raiders.
   - `DEFEND`: protect a spawned faction objective (`supply`, `ward`) or the Warden (`warden`)
     until the assault timer expires.
   - `RESCUE`: free spawned captive prisoners (`captive`), then escort the Warden back to safety.
   - `CAPTURE`: hold an area clear of enemies (`<= 20 m`) to fill the capture progress bar.
   - `COLLECT`: gather spawned native objective crates/crystals/relics (`supplies`, `rations`,
     `crystals`, `relics`, `cursed`, `scrolls`) around the area.
   - `BOSS`: the chain's leader appears at the camp. At each health phase it speaks, shields
     itself and calls reinforcements; the shield breaks when they fall.
3. **Branches.** Every stage names its `success` and `failure` stage. A failure stage can lead
   back into the chain (retake the road, salvage supplies, rescue scouts), or end it. A chain with
   `occupyOnFailure` that ends in failure leaves the raiders holding the road.
4. **Scaling.** Counts and boss/objective health follow the participants around right now (players
   count 1, bots count `bot_weight`), up to the normal or group cap.
5. **Rewards.** Every part pays its participants when it ends, by tier, and half if it failed.
6. **End.** Spawned monsters and objects are removed, the Warden returns to its beat, and the
   beat cools down. A won chain opens a merchant's stall (and spawns a World Event Chest if a boss fell).

Running events and held roads are world state, not saved progress: a restart clears them, as
a Guild Wars 2 server reset does. Rewards are paid when earned; Recruitment Tickets go through
the ticket ledger with once-only keys, and the daily chests are claimed in SQL.

## Monsters

Monsters come from native spawn data of the event's map: hostile to the Warden's race, not
aerial, and close to the beat's level. When a chain specifies preferred `races` (such as
undead, Balaur or elementals), matching local spawns are preferred before falling back to
the map's general hostile pool. Raiders share the tribe of the camp's elite where the map
allows it, so one event looks like one enemy faction. The boss is the strongest native
template of that tribe in the level band (Hero or Legendary first), using its own
standalone event or Zone Meta boss scaler (`gameserver.dynamicevents.boss.*` /
`gameserver.dynamicevents.meta.boss.*`) and **never** stacking with open-world
`WorldMobScaler`. Surviving adopted native bosses restore open-world scaling when released.

## Writing a chain

A chain file holds `id`, `title`, `minLevel`, `maxLevel`, `weight`, `trigger` (`warden`, the
default, or `occupied`), `occupyOnFailure`, optional `namedDrop`, optional `races` (array of
native `Race` names), an optional `schedule` (`everyMinutes` dividing a day, `atMinute` below it),
`first` (stage id) and `stages`. A stage holds `id`, `type` (`KILL`, `ESCORT`, `DESTROY`, `DEFEND`,
`RESCUE`, `CAPTURE`, `COLLECT`, or `BOSS`), optional `object` (target key for `DESTROY`/`DEFEND`/`RESCUE`/`COLLECT`),
`title`, `objective`, `count`, `perParticipant`, `wave`, `seconds`, `protect`, `setback`,
`group`, `success`, `failure`, `rating` (`NORMAL`, `ELITE` or `BOSS`), `phases` (boss only:
health percents; `count` is the first phase's reinforcements) and `say` (narration lines). Narration lines are
`speaker|text`, where the speaker is `warden`, `boss`, `notice` or `bots`. Placeholders:
`{warden}`, `{road}`, `{boss}`, `{enemy}`, `{place}`, `{count}`. Use `end` as a stage id
to finish the chain with success, `fail` to finish without one.

The loader rejects a chain with unknown stage links, unreachable stages, a loop without an
exit, or narration with an unknown speaker; the server log names the file and reason.

## What players see

- "New Event Nearby" in the centre of the screen when you walk into a running event.
- A centre-screen notice and chat narration when the event starts, at each stage and at the end.
- The leader's shield going up and breaking, in the centre of the screen.
- Raiders standing guard on a road that was lost, and its Warden waiting at the far end.
- The Warden and the boss speaking in chat bubbles and shouts, and the Warden pointing,
  saluting and cheering.
- World bots nearby answering the call in chat and joining the fight.
- Stage progress in chat at each quarter, and a final contribution tier.
- The boss's native target frame with its scaled health.
- A **World Event** entry in the quest journal and tracker while you are in the area: the
  current objective with its count, the time left in minutes, finished parts greyed out,
  your contribution tier so far, and Locate and Track buttons. It shows the result for
  20 seconds after the event ends, then leaves. Moving away for 30 seconds removes it;
  coming back adds it again. Abandon removes it for that event only; your help still counts.
- A **World Events** section in the Companions-themed Aetherfall Codex (also opened directly from the movable HUD Codex shortcut button or `/codex`) showing `Live Now` active events with one-click **Locate on map**, every zone's warband pressure gauge, active meta phase or next scheduled timer, World Boss spawn link, and your character's persistent per-map and World Boss completion counts (`dynamic_event_history`).
- Simplified Chinese (`client-mods/launcher/chs/`) localization across Phase 2 rewards/Quartermaster dialogs, `EventAssistant` HUD/MoveUI labels, and the Codex World Events tab.

## Zone Meta Events and World Bosses

1. **Warband Pressure & Schedule.** Each open-world Warden map in `config/dynamic-events/metas.json`
   builds warband pressure whenever road events end (`meta.pressure_win`, `meta.pressure_loss`).
   Reaching `meta.pressure_threshold` (or the map's staggered 240-minute `schedule` with a
   faction player present on the map) starts that zone's meta assault.
2. **Parallel Pre-Events.** Up to `preEventCount` free Road Wardens on distinct field beats
   launch simultaneous pre-events across the map with a map-wide announcement.
3. **World Boss & Double Chest.** Once all pre-events finish (or `meta.pre_event_timeout_seconds`
   elapses), the zone's native Legendary/Hero World Boss awakens at its fixed landmark (adopting
   an already-live stock world boss within 120 m without duplicating it, and unscaling rather
   than despawning if it survives), announced map-wide with a 100 m arena radius and up to
   `meta.bot_recruit_max` free world bots rallying.
   Opening the World Map (`M`) pins up to 4 active World Bosses and road events anywhere on the
   displayed map via Core `1.3.34` (`event_assistant::markers(world)` + `EventJournal.assistant`
   `bosses`/`events` feeds) even before entering the event radius.
   Defeating the World Boss spawns a ground chest lasting `meta.chest_minutes` (10 min default)
   paying `meta.chest_multiplier`x Kinah, Warden's Marks, Raider's Satchels and Tickets, and double
   named-drop odds, then puts that zone meta on a `meta.cooldown_minutes` recovery cooldown.

## Testing with a GM character

`//dynevent start` makes your targeted Road Warden (on duty, on the road, out of combat)
start a fitting chain at once, skipping the chance roll, the beat cooldown and the caps.
`//dynevent start road-ambush` picks a chain. `//dynevent stop` ends the event around you
without rewards; `//dynevent status` lists the loaded chains and running events.
`//dynevent meta status|start [mapId]|boss [mapId]|stop [mapId]|pressure <n> [mapId]`
inspects or triggers Zone Meta assaults and World Bosses directly. Access level 9
(`config/administration/commands.properties`). Normal play never needs it.

## Gameplay flow, individual loot, fallen Warden revival & bot recovery

- **Tracker & quest completion (`EventJournal`)**: Quest wrapper `14979` triggers like a normal
  quest upon entering an event area and refreshes only on discrete stage/objective milestones
  (no per-second `DEFEND`/`CAPTURE`/`ESCORT` chime spam). Won events close `14979` as
  `QuestStatus.COMPLETE` so the client never reports "Quest failed".
- **Individual corpse & World Event Chest loot (`DropRegistrationService`, `DropService`, `EventChestAI`)**:
  Every event monster corpse and the final **World Event Chest** (`839181`, spawned on every won
  event chain) use individual personal loot (`personalBound = true`), never party/alliance loot.
  Opening `839181` opens the native Aion Loot Window (`SM_LOOT_ITEMLIST`) containing each eligible
  participant's personal Kinah, Warden's Marks, Raider's Satchel, named rare drop roll, leader
  drops, and bonus gear.
- **Boss arrival staging, anti-duplication & reset recovery (`DynamicEventService`, `EventSpawns`)**:
  `BOSS` stages at `pool.camp()` wait (`awaitingArrival`) until the Road Warden, a participating
  player, or the Warden vanguard arrives within 38m of the camp, adopt any existing same-template
  living boss within 45m (120m for Zone Meta World Bosses) to prevent duplicate spawns, and reset
  shield/phase state if a boss evades and regenerates back to full HP.
- **Fallen Road Warden field revival (`EventWardenReviveAI`, `DynamicEventService`)**: If a Road
  Warden falls during an event, an interactive aid beacon (`701859`, `event_warden_revive`) spawns
  beside them for a 45s grace window; any allied player can channel a 3s field revival by clicking
  either the aid beacon or the fallen Road Warden within 6m (or inviting them to group), without
  needing a Resurrection spell.
- **Warden legion rally & bot/Companion resurrection (`PlayerBotDynamicEvents`, `PlayerBotSupplies`, `PlayerBotRevival`)**:
  Active events rally fellow `<... Road Wardens>` legion Wardens across the map alongside free
  world bots. Autonomous world bots and Wardens stock `Elemental Stone of Resurrection` (`164000010`)
  and `Reviving Elemental Stone` (`161000003`) to resurrect fallen allies, self-resurrect after 12s,
  or release after 35s. Party/alliance Companions keep resurrection strictly party-only and wait
  3 minutes (`180_000 ms`) when dead before releasing and teleporting back to the party/alliance
  via `PlayerBotRecall.automatic`.
- **Boss discoverability, fair timers, tactical rally & temporary assault party (Core `1.3.43`)**:
  All active World Bosses and road-chain `BOSS` stages stream through `EventJournal.assistant`
  `bosses=` and render as scaled crimson zone circles (`Textures/UI/AetherfallEvents/map-boss-ring.dds`,
  65 m radius clamped to 56–160 px) on the World Map (`M`), alongside clickable `[pos:...]` links
  in event/boss chat announcements. All chain `BOSS` stages allow at least 10 minutes (`600 s`) and
  extend once to at least `6:00` (`BOSS_FRESH_GRACE_MS`) when a player arrives at an undefeated
  boss (HP >= 80%). Boss bot recruitment enforces survivable level floors (`eventLevel - 3`),
  prioritizes Tank + Healer roles (`selectBalanced`), stages bots ~26 m outside boss aggro
  (`rallySpot` / `assaultReady`) so squads attack together instead of trickling in singly, and
  shares party-scoped heals/buffs/mantras across allied event defenders (`PlayerBotSupport.publicSupportMembers`).
  Solo, living, non-dueling players entering a boss's 65 m circle automatically join a temporary
  native Boss Event Party with event bots (never altering existing parties; leaving opts out for
  that event) which disbands cleanly as soon as the boss fight ends.
