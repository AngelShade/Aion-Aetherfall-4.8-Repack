# Sarpan restoration

Status on 30 Dec 2026, checked against source commit `5e7dc1c` (0.98.27).
Sarpan is playable to walk around in with the server data and one added client entry. The flight teleporters are broken, and geodata and quests are missing. Tiamaranta, Katalam and Danaria are not started.

## Findings

- The client still has full-size map folders under `Client/Levels`: `ldf4a`, `LDF4b`, `tiamat_down`, `ldf5a`, `ldf5b`, `ldf5_under`.
- Before this change the server had none of the maps: `world_maps.xml` had no entry for them, and there were no spawns, zones, portals, flight paths or geodata.
- The server still has every NPC and gatherable template these maps used, and the quest entries. The quests sampled have `minlevel_permitted="99"`, and 177 of the 178 quests with `quest_zone="Sarpan"` do.
- `beyond-aion/aion-server`, branch `4.7.5` (GPL-3.0, same code family), still has the server data for all of them. It has no `.geo` files.

| Map | Id | Client folder |
|---|---|---|
| Sarpan | 600020000 | ldf4a |
| Tiamaranta | 600030000 | LDF4b |
| Tiamaranta's Eye | 600040000 | tiamat_down |
| Katalam | 600050000 | ldf5a |
| Danaria | 600060000 | ldf5b |
| Idian Depths (old) | 600070000 | ldf5_under |

## Server changes

The server data is in `game-server/data/static_data`. The client also needs the changes listed below.

- `WorldMapType.java`: new constant `SARPAN(600020000)`. **This is required.** `WorldPosition.getClientWorldId()` and `SM_PLAYER_SPAWN` call `WorldMapType.getWorld(id).isPersonal()` without a null check, so a map that is missing from the enum throws a NullPointerException.
- `world_maps.xml`: the map entry. `drop_type` is `BALAUREA`, because `TIAMARANTA_SARPAN` no longer exists. Please review that choice.
- New files: spawns (Npcs and Gather), `npc_walker/600020000_Sarpan.xml`, `zones/zones_600020000.xml` (it also holds the map's weather and quest zones).
- Added entries: `teleport_location`, `flypath_template`, `npc_teleporter`, `portal_loc`, `portal_template2`, `windstreams`, `weather_table`, `staticdoor_templates`.
- The Sanctum (203726) and Pandaemonium (204191) teleporters get location 315, Sarpan.

### Format changes from 4.7.5 to 4.8

- Spawns: one `<spawn>` per NPC id in a map. Two exact repeats were dropped (217964, 799531).
- Walkers: no `step` attribute.
- Portals: `<portal_req min_level kinah_req>` became the attributes `min_level` and `kinah` on `portal_path`. `instance` and `player_count` are gone.
- Windstreams: `GEYSER` is now `WIND_BOX`, `ONE_WAY` is now `WIND_PATH`.
- Weather: `state` was added, following the pattern of the existing entries.
- Static doors: `doorid` is now `id`, `state` is decimal, and `mesh` and `<box>` are gone.

### Left out on purpose

- Portals 730488, 730377, 730383, 730451 and 730489: their instance maps are not on the server.
- NPC 205631 (Black Cloud Traders agent): spawning it activates faction 14, whose daily quests need NPCs in Tiamaranta. Add it back with that map.
- Teleporter destinations that no longer exist (locations 201, 202, 299, 300, 301, 302).
- Custom AIs `debarim`, `ancient_windstream_activator` and `giantastriclox`. Those NPCs use the AI in the current templates.
- Instance exits and return-scroll destinations that used to lead to Sarpan.

## What was tested

- Every changed XML file validates against its XSD, and the merged `static_data.xml` validates at startup.
- The 0.98.27 server jar, with only `WorldMapType` replaced, starts with the data. Sarpan loads with 4,567 NPCs, 1,064 gatherables, 310 walkers and 3 doors. The quest handler analysis reports no errors.
- The test ran with an empty database, no login server and playerbots off.

## In-game results (30 Dec 2026, installed 0.98.27 repack, level 65 admin character)

| Checked | Result |
|---|---|
| Entering Sarpan (server data and client change 1) | Works |
| Terrain, region name, minimap, map and NPC names | Work |
| Private stores | Work |
| NPC shops (Dena, Kahrun's Symbol accessories) | The list opens; nothing was bought |
| Flight teleporter (800006, teleporter 650) | **Broken**: the window opens with no destinations. See client change 2 |
| Dialogs in general, combat, boss drops, gathering, city teleporters | Not checked yet |

Kahrun's Symbols (186000143) should be obtainable: `rules_sandstorm_targets.xml` drops them from bosses such as 218078, 218183, 218080, 218082, 217964 and 218004, which this change spawns. 11 "Sandstorm" and 20 "Dark Cloudy Merchants" quests that mention them are not level locked.

## Client changes needed

**The server data must not be released without change 1.** The Sanctum and Pandaemonium teleporters offer Sarpan, and a client without the change refuses the map.

### 1. Map list: `WorldId.xml` in `Data/World/World.pak` (confirmed in game)

The repack's file has no entry for 600020000 or the other removed maps. Without it the client refuses the map with "The region data in this client is incomplete and the game is shutting down", and the character can be left saved in Sarpan.

`client-mods/sarpan-restoration/prepare.py` adds one `<data>` element to `WorldId.xml` in `World.pak` (values follow the 600010000 `Underpass` entry, with its PvP display flags off; they are not taken from an official Sarpan entry):

```xml
<data id="600020000" except_intersvr="3" except_specialize="1" no_return_battlefield="0"
      pve_attack_ratio_magical_dark="0" pve_attack_ratio_magical_light="0"
      pve_attack_ratio_physical_dark="0" pve_attack_ratio_physical_light="0"
      pve_defend_ratio_magical_dark="0" pve_defend_ratio_magical_light="0"
      pve_defend_ratio_physical_dark="0" pve_defend_ratio_physical_light="0"
      show_pvp_option_area="0" show_pvp_state="0">LDF4a</data>
```

The other removed maps will need entries too.

### 2. Flight routes: `Data/FlightPath/FlightPath.pak` (cause found, fix not built yet)

The client still has the NPCs. In `client_npcs_npc.xml`, `airlines_name` still points to the Sarpan routes (`LDF4a_SUB_OP`, `LDF4a_SUB_A2`, `LDF4a_ZONE_Teleport_Li` and so on). What they point to is gone:

- `client_airports.xml`: airports 132 to 136, 193, 205 to 208 (flights) and 315 (Sarpan itself) are missing.
- `client_airline.xml`: airlines 650 to 659 are missing.
- The `ldf4a_*.seq` flight recordings are missing. `fly_path.xml` has no Sarpan path groups.

The server side of these routes is already in place: `npc_teleporter.xml` 650 to 659, `teleport_location.xml` and `flypath_template.xml`. The client's ids, names and path groups must match it.

The planned fix is to take the missing entries and flights from an older client that still has them, and to compare their ids and fees with the server.

If those files can't be used, `type="REGULAR"` destinations with landing coordinates would give instant teleports instead of flights. They would still need the client's airport and airline entries.

### 3. Map data: `client_world_ldf4a.xml` in `World.pak` (not started)

The repack's copy is a stub with its subzones emptied, as are those of Tiamaranta, Tiamaranta's Eye, Katalam and Danaria. Subzone names and map search may be incomplete.

## Characters stuck in Sarpan

`TeleportService` sets the server-side position before it sends `SM_PLAYER_SPAWN`. After the client refuses the map, the character can therefore be saved in Sarpan. Move such characters back in the `players` table before removing the map: `createPosition` throws on an unknown map, so they could not log in.

## Still to do for Sarpan

1. **Flight routes**, then the rest of the in-game check. Access level 1 or higher: `//moveto 600020000 1374 1455 600`.
2. **Geodata.** `data/geo/600020000.geo` and its terrain PNG are missing. Until they exist, there is no line-of-sight blocking or ground height on this map, and monsters can move through terrain. Three "No geometry found for door" warnings are expected. Generate the files from the client with `beyond-aion/aion-geobuilder`. `models.mesh` is shared by all maps and must contain the meshes of the new ones, so rebuild the set together and compare it with the existing maps.
3. **Quests.** Restore the level requirements from the 4.7.5 `quest_data.xml`, port the scripts and handlers in `quest/sarpan` (54 files there), and check that the client's quest data also allows them.
4. **Playerbots.** Nothing was checked about bots travelling to or on the map.

## Order for the other maps

Tiamaranta next (roads connect it to Sarpan), with its Eye. Then Katalam and Danaria together: they need the old siege, base, assault and mercenary data, and those formats changed the most. The current Idian Depths maps (210090000 and 220100000) replaced 600070000, so that one may not be needed.

## Credits

Data from beyond-aion/aion-server (GPL-3.0). Keep that credit when merging. No NCSoft client files are included.
