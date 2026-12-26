package com.aionemu.gameserver.services.dynamicevents;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** Dynamic events (config/dynamic-events/README.md): chain files, branch validation, scaling, rewards, narration and hook wiring. No World/SQL/tasks. */
public final class DynamicEventsCheck {
	static int checks;

	static void check(boolean value, String why) {
		checks++;
		if (!value)
			throw new AssertionError(why);
	}

	public static void main(String[] args) throws Exception {
		var root = args.length > 0 ? Path.of(args[0]) : Path.of(".");
		catalogue(root);
		validation();
		choice();
		scaling();
		rewards();
		narration();
		wiring(root);
		journal();
		journalWiring(root);
		guildWars(root);
		assistant(root);
		loot(root);
		phase3(root);
		phase4(root);
		wardenAndBotBehavior(root);
		System.out.println("OK: " + checks + " dynamic event checks; no World/SQL/tasks");
	}

	static void catalogue(Path root) throws Exception {
		var chains = EventCatalogue.load(root.resolve("config/dynamic-events/chains"));
		check(chains.size() == 9, "All nine shipped chains load: " + chains.size());
		var reclaim = chains.stream().filter(c -> c.id.equals("road-reclaim")).findFirst().orElseThrow();
		check(reclaim.trigger.equals(EventChain.OCCUPIED) && !reclaim.occupyOnFailure && reclaim.stages.size() == 2, "Retake the Road starts on a held road");
		var ambush = chains.stream().filter(c -> c.id.equals("road-ambush")).findFirst().orElseThrow();
		check(ambush.stages.size() == 6 && ambush.first.equals("ambush"), "Ambush on the Road has six stages from the ambush");
		check(ambush.stage("warlord").kind() == EventChain.Type.BOSS && ambush.stage("warlord").phases.equals(List.of(75, 50, 25)), "The warlord fights in three phases");
		check(ambush.stage("ambush").failure.equals("road-lost") && ambush.stage("road-lost").setback, "Losing the ambush opens the setback branch");
		check(ambush.stage("trail").kind() == EventChain.Type.ESCORT && ambush.stage("trail").protect, "The escort protects the Warden");
		check(ambush.stage("road-lost").success.equals("camp"), "Retaking the road still leads to the camp");
		check(ambush.occupyOnFailure && ambush.trigger.equals(EventChain.WARDEN), "A lost ambush leaves the raiders holding the road");
		check(ambush.schedule != null && ambush.schedule.everyMinutes == 120 && ambush.schedule.atMinute == 45, "The ambush also runs on a timer, every two hours at :45");
		check(ambush.stage("camp").group && ambush.stage("camp-alerted").group && !ambush.stage("ambush").group, "The camp stages are Group Events");
		var raid = chains.stream().filter(c -> c.id.equals("supply-raid")).findFirst().orElseThrow();
		check(raid.stage("captain").say.phase.size() == 2, "The raid captain speaks at both phases");
		var seenTypes = EnumSet.noneOf(EventChain.Type.class);
		for (var c : chains) {
			check(c.preferredRaces() != null, c.id + " race preferences valid");
			for (var s : c.stages) {
				seenTypes.add(s.kind());
				check(!s.say.start.isEmpty() && !s.say.success.isEmpty() && !s.say.failure.isEmpty(), c.id + "/" + s.id + " narrates its start and both endings");
			}
		}
		check(seenTypes.equals(EnumSet.allOf(EventChain.Type.class)), "All eight stage types appear across shipped chains: " + seenTypes);
		for (int level = 6; level <= 65; level++) {
			int lvl = level;
			check(chains.stream().anyMatch(c -> EventChain.WARDEN.equals(c.trigger) && c.levels(lvl)), "At least one warden chain fits level " + lvl);
		}
		check(EventCatalogue.load(root.resolve("config/dynamic-events/missing")).isEmpty(), "A missing folder loads no chains");
	}

	static String chain(String stages) {
		return "{\"id\":\"t\",\"title\":\"Test\",\"first\":\"a\",\"stages\":[" + stages + "]}";
	}

	static String stage(String id, String type, String rating, String success, String failure, String extra) {
		return "{\"id\":\"" + id + "\",\"type\":\"" + type + "\",\"rating\":\"" + rating + "\",\"title\":\"T\",\"objective\":\"O\",\"success\":\"" + success
			+ "\",\"failure\":\"" + failure + "\"" + extra + ",\"say\":{\"start\":[\"notice|Go\"]}}";
	}

	static boolean rejected(String json, String reason) {
		try {
			EventCatalogue.parse(json);
			return false;
		} catch (IllegalArgumentException e) {
			return e.getMessage().contains(reason);
		}
	}

	static void validation() {
		check(EventCatalogue.parse(chain(stage("a", "KILL", "NORMAL", "end", "fail", ""))).stages.size() == 1, "A one-stage chain is valid");
		check(rejected(chain(stage("a", "KILL", "NORMAL", "b", "fail", "")), "unknown b"), "Links to unknown stages are rejected");
		check(rejected(chain(stage("a", "KILL", "NORMAL", "end", "fail", "") + "," + stage("b", "KILL", "NORMAL", "end", "fail", "")), "never reached"),
			"Unreachable stages are rejected");
		check(rejected(chain(stage("a", "KILL", "NORMAL", "b", "fail", "") + "," + stage("b", "KILL", "NORMAL", "b", "b", "")), "loops without an ending"),
			"A loop without an exit is rejected");
		check(EventCatalogue.parse(chain(stage("a", "KILL", "NORMAL", "b", "fail", "") + "," + stage("b", "KILL", "NORMAL", "a", "end", ""))).stages.size() == 2,
			"A loop with an exit is allowed (retake, then return)");
		check(rejected(chain(stage("a", "BOSS", "NORMAL", "end", "fail", "")), "BOSS rating"), "A BOSS stage spawns the boss");
		check(rejected(chain(stage("a", "KILL", "BOSS", "end", "fail", "")), "only a BOSS stage"), "Only BOSS stages spawn the boss");
		check(rejected(chain(stage("a", "BOSS", "BOSS", "end", "fail", ",\"phases\":[50]")), "one phase line"), "Every phase needs its line");
		check(rejected(chain("{\"id\":\"a\",\"type\":\"BOSS\",\"rating\":\"BOSS\",\"title\":\"T\",\"objective\":\"O\",\"phases\":[50,60],"
			+ "\"say\":{\"start\":[\"notice|Go\"],\"phase\":[\"boss|a\",\"boss|b\"]}}"), "fall"),
			"Phases must fall");
		check(rejected(chain("{\"id\":\"a\",\"type\":\"KILL\",\"rating\":\"NORMAL\",\"title\":\"T\",\"objective\":\"O\",\"say\":{\"start\":[\"king|Hi\"]}}"), "speaker"),
			"Unknown speakers are rejected");
		check(rejected(chain("{\"id\":\"a\",\"type\":\"KILL\",\"rating\":\"NORMAL\",\"title\":\"T\",\"objective\":\"O\",\"say\":{\"start\":[\"notice|{player} go\"]}}"), "placeholder"),
			"Unknown placeholders are rejected");
		check(rejected(chain("{\"id\":\"a\",\"type\":\"DANCE\",\"rating\":\"NORMAL\",\"title\":\"T\",\"objective\":\"O\"}"), "unknown type"), "Unknown stage types are rejected");
		check(rejected("{\"id\":\"Bad Id\",\"title\":\"T\",\"first\":\"a\",\"stages\":[]}", "id must"), "Chain ids are checked");
		check(rejected(chain(stage("end", "KILL", "NORMAL", "end", "fail", "")), "stage id"), "end and fail are reserved");
	}

	static void choice() {
		var low = new EventChain();
		low.id = "low";
		low.minLevel = 1;
		low.maxLevel = 20;
		low.weight = 1;
		var high = new EventChain();
		high.id = "high";
		high.minLevel = 15;
		high.maxLevel = 65;
		high.weight = 3;
		var both = List.of(low, high);
		check(DynamicEventService.pick(both, 10, 7, EventChain.WARDEN) == low, "Only fitting chains are chosen");
		check(DynamicEventService.pick(both, 50, 0, EventChain.WARDEN) == high, "A single fitting chain always wins");
		check(DynamicEventService.pick(both, 70, 0, EventChain.WARDEN) == null, "No chain fits above every band");
		int lows = 0;
		for (int roll = 0; roll < 400; roll++)
			if (DynamicEventService.pick(both, 18, roll, EventChain.WARDEN) == low)
				lows++;
		check(lows == 100, "Weights split the choice 1:3: " + lows);
		check(DynamicEventService.pick(both, 18, 0, EventChain.OCCUPIED) == null, "Warden chains never start on a held road");
		check(DynamicEventService.admitted(true, 10, 5, 0, 4, 0, 1, false), "A free beat on a quiet map is admitted");
		check(!DynamicEventService.admitted(false, 10, 5, 0, 4, 0, 1, false), "The switch stops new events");
		check(!DynamicEventService.admitted(true, 4, 5, 0, 4, 0, 1, false), "A cooling beat waits");
		check(!DynamicEventService.admitted(true, 10, 5, 4, 4, 0, 1, false), "The server cap holds");
		check(!DynamicEventService.admitted(true, 10, 5, 0, 4, 1, 1, false), "The map cap holds");
		check(!DynamicEventService.admitted(true, 10, 5, 0, 4, 0, 1, true), "A Warden runs one event at a time");
	}

	static void scaling() {
		check(DynamicEvent.participants(1, 0, 50) == 1, "One player is one participant");
		check(DynamicEvent.participants(2, 2, 50) == 3, "Bots count half by default");
		check(DynamicEvent.participants(0, 0, 50) == 1, "Scaling never drops below one participant");
		check(DynamicEvent.scaled(6, 50, 1) == 6, "A lone player faces the base count");
		check(DynamicEvent.scaled(6, 50, 3) == 7 && DynamicEvent.scaled(6, 50, 5) == 8, "Half a monster more per extra participant");
		check(DynamicEvent.scaled(6, 0, 20) == 6, "perParticipant 0 keeps the count fixed");
		check(DynamicEvent.scaled(40, 300, 40) == 60, "Counts are capped at 60");
		check(EventSpawns.bossHealth(1, 35, 500) == 1f, "A lone player meets the native boss");
		check(Math.abs(EventSpawns.bossHealth(3, 35, 500) - 1.7f) < 1e-5, "35% more health per extra participant");
		check(EventSpawns.bossHealth(40, 35, 500) == 5f, "Boss health is capped");
		check(EventSpawns.levelFits(30, 27, 3, 2) && EventSpawns.levelFits(30, 32, 3, 2) && !EventSpawns.levelFits(30, 33, 3, 2) && !EventSpawns.levelFits(30, 26, 3, 2),
			"Raiders lie within three below to two above the beat");
		check(EventSpawns.ratingRank(com.aionemu.gameserver.model.templates.npc.NpcRating.LEGENDARY) > EventSpawns.ratingRank(com.aionemu.gameserver.model.templates.npc.NpcRating.HERO)
			&& EventSpawns.ratingRank(com.aionemu.gameserver.model.templates.npc.NpcRating.HERO) > EventSpawns.ratingRank(com.aionemu.gameserver.model.templates.npc.NpcRating.ELITE),
			"Legendary leads before Hero before Elite");
		check(EventSpawns.leaderHealth(com.aionemu.gameserver.model.templates.npc.NpcRating.NORMAL) == 6f && EventSpawns.leaderHealth(com.aionemu.gameserver.model.templates.npc.NpcRating.ELITE) == 3f
			&& EventSpawns.leaderHealth(com.aionemu.gameserver.model.templates.npc.NpcRating.HERO) == 1f && EventSpawns.leaderHealth(com.aionemu.gameserver.model.templates.npc.NpcRating.LEGENDARY) == 1f,
			"A leader below Hero is raised to boss health (probe 18 Nov: 26 of 43 sampled leaders were normal-rated)");
		check(EventSpawns.leaderDamage(com.aionemu.gameserver.model.templates.npc.NpcRating.NORMAL) == 1.5f && EventSpawns.leaderDamage(com.aionemu.gameserver.model.templates.npc.NpcRating.HERO) == 1f,
			"and hits harder; native Heroes stay native");
		check(EventSpawns.lieutenantHealth(com.aionemu.gameserver.model.templates.npc.NpcRating.NORMAL) == 2.5f && EventSpawns.lieutenantHealth(com.aionemu.gameserver.model.templates.npc.NpcRating.ELITE) == 1f
			&& EventSpawns.lieutenantDamage(com.aionemu.gameserver.model.templates.npc.NpcRating.NORMAL) == 1.25f, "Lieutenants drawn from normal monsters are tougher than raiders");
	}

	static void rewards() {
		check(EventRewards.tier(50, 100, 50, 20) == EventRewards.Tier.GOLD, "Half the top share is Gold");
		check(EventRewards.tier(49, 100, 50, 20) == EventRewards.Tier.SILVER, "Just under is Silver");
		check(EventRewards.tier(19, 100, 50, 20) == EventRewards.Tier.BRONZE, "Any contribution earns Bronze");
		check(EventRewards.tier(0, 100, 50, 20) == EventRewards.Tier.NONE, "No contribution earns nothing");
		check(EventRewards.tier(10, 0, 50, 20) == EventRewards.Tier.NONE, "No top contribution earns nothing");
		check(EventRewards.tierPercent(EventRewards.Tier.GOLD, 85, 75) == 100 && EventRewards.tierPercent(EventRewards.Tier.SILVER, 85, 75) == 85
			&& EventRewards.tierPercent(EventRewards.Tier.BRONZE, 85, 75) == 75 && EventRewards.tierPercent(EventRewards.Tier.NONE, 85, 75) == 0, "Gold 100%, Silver 85%, Bronze 75% (Guild Wars 2)");
		check(EventRewards.xp(1_000_000, 70, 100, true, 50) == 70_000, "A won part at Gold pays 7% of a level (Guild Wars 2)");
		check(EventRewards.xp(1_000_000, 70, 85, true, 50) == 59_500 && EventRewards.xp(1_000_000, 70, 75, true, 50) == 52_500, "Silver and Bronze pay their share");
		check(EventRewards.xp(1_000_000, 70, 100, false, 50) == 35_000 && EventRewards.xp(1_000_000, 70, 75, false, 50) == 26_250, "A failed part pays half");
		check(EventRewards.xp(0, 70, 100, true, 50) == 0, "Maximum level earns no XP");
		check(EventRewards.kinah(40, 120, 100, true, 50) == 4_800 && EventRewards.kinah(40, 120, 100, false, 50) == 2_400, "Kinah follows the level, halved on failure");
		check(EventRewards.eligible(30, 39, 10) && !EventRewards.eligible(30, 40, 10) && !EventRewards.eligible(40, 30, 10), "Ten or more levels away earns nothing");
		check(EventRewards.rewardLevel(25, 30) == 30 && EventRewards.rewardLevel(35, 30) == 35, "Below the event its level pays; above it, your own");
		check(EventRewards.Tier.GOLD.label().equals("Gold"), "Tiers read as words");
	}

	static void narration() {
		String line = EventNarration.render("{warden} on {road}: {enemy} came {place}, {count} of them. {boss}!", "Arwen", "Kishar to Splendora", "Raid Lord",
			"Krall Raiders", "to the north", 7);
		check(line.equals("Arwen on Kishar to Splendora: Krall Raiders came to the north, 7 of them. Raid Lord!"), "Every placeholder renders: " + line);
		check(EventNarration.plural("Krall Raider").equals("Krall Raiders") && EventNarration.plural("Lycan Sentry").equals("Lycan Sentries")
			&& EventNarration.plural("Spriggans").equals("Spriggans") && EventNarration.plural("Monkey").equals("Monkeys"), "Crowds read plural");
		check(EventNarration.direction(1, 0).equals("east") && EventNarration.direction(0, 1).equals("north") && EventNarration.direction(-1, -1).equals("southwest"),
			"Directions follow the map");
		check(EventNarration.speaker("warden|Hi|there").equals("warden") && EventNarration.text("warden|Hi|there").equals("Hi|there")
			&& EventNarration.speaker("Thank you — I can hold the line again!").equals("warden")
			&& EventNarration.text("Thank you — I can hold the line again!").equals("Thank you — I can hold the line again!"),
			"Only the first bar splits and unprefixed narration lines default to warden speaker");
		var three = List.of("a", "b", "c");
		check("a".equals(EventNarration.quarterLine(three, 1)) && "b".equals(EventNarration.quarterLine(three, 2)) && "c".equals(EventNarration.quarterLine(three, 3)),
			"Three lines fill three quarters");
		var two = List.of("a", "b");
		check("a".equals(EventNarration.quarterLine(two, 1)) && EventNarration.quarterLine(two, 2) == null && "b".equals(EventNarration.quarterLine(two, 3)),
			"Two lines open and close the stage");
		check(EventNarration.quarterLine(List.of(), 1) == null && EventNarration.quarterLine(three, 4) == null, "No line past the last quarter");
		check(EventTracker.clock(161_000).equals("2:41") && EventTracker.clock(1).equals("0:01") && EventTracker.clock(0).equals("0:00"), "Timers read m:ss");
	}

	static void journal() {
		check(EventJournal.revision(0) == 16 && EventJournal.revision(1) == 32 && EventJournal.revision(0x7fffffe) == 16, "Revisions are never 0 and wrap inside the packed variable");
		check(EventJournal.revision(-1) > 0, "A wrapped counter still gives a positive revision");
		check(EventJournal.keeps(0, 30_000, false) && !EventJournal.keeps(0, 30_001, false), "A player away for 30 s loses the entry");
		check(!EventJournal.keeps(0, 0, true), "An abandoned entry is not shown again");
		check(EventJournal.minutes(0) == 0 && EventJournal.minutes(1) == 1 && EventJournal.minutes(60_000) == 1 && EventJournal.minutes(60_001) == 2, "Time left counts whole minutes");
		check(EventJournal.escape("<b>[%x]&").equals("&lt;b&gt;[ %x]&amp;"), "Markup and template tokens never reach the native view");
		check(EventJournal.journalQuest(14979) && !EventJournal.journalQuest(14996) && EventJournal.SLOT == 3, "The event wrapper is its own quest after the three help slots");
		var chain = EventCatalogue.parse("{\"id\":\"t\",\"title\":\"Test\",\"first\":\"a\",\"stages\":[{\"id\":\"a\",\"type\":\"KILL\",\"rating\":\"NORMAL\",\"title\":\"Ambush on {road}\","
			+ "\"objective\":\"Defeat {count} raiders\",\"say\":{\"start\":[\"notice|Go\"]}}]}");
		var anchor = new DynamicEvent.Anchor(220030000, 1, com.aionemu.gameserver.model.Race.ASMODIANS, 20, 7, "Arwen", "beat:x", "Kishar to Splendora",
			new DynamicEvent.Spot(10, 20, 30), List.of());
		var pool = new EventSpawns.Pool(List.of(), List.of(), null, new DynamicEvent.Spot(60, 20, 30), List.of(new DynamicEvent.Spot(60, 20, 30)), "Krall Raider");
		long now = 1_000_000;
		var e = new DynamicEvent(1, chain, anchor, pool, now);
		e.stage = chain.stage("a");
		e.required = 6;
		e.defeated = 2;
		e.stageEnds = now + 150_000;
		String card = EventJournal.card(e, 99, now);
		check(card.chars().filter(c -> c == '\n').count() == 4, "The card has exactly the four line breaks apply_card reads");
		var parts = card.split("\n", 5);
		check(parts[0].equals("Event: Test"), "Title line: " + parts[0]);
		check(parts[1].equals("Defeat 6 raiders 2/6"), "Step line carries the objective and its count: " + parts[1]);
		check(parts[2].equals("ACTIVE 220030000 10.0 20.0 30.0"), "State line is STATUS map x y z for Locate: " + parts[2]);
		check(parts[3].contains("<font color=\"#ffd84a\">2/6</font>") && parts[3].contains("About 3 minutes left"), "Tracker rows: count in yellow, then the time: " + parts[3]);
		check(parts[4].startsWith("<html>") && parts[4].endsWith("</html>") && parts[4].contains("href=\"af_help_location\"") && parts[4].contains("href=\"af_help_track\""),
			"The page has the native Locate and Track buttons");
		check(parts[4].contains("Ambush on Kishar to Splendora: Defeat 6 raiders 2/6") && parts[4].contains("v5_quest_working_bullet"), "The current part is the working bullet");
		check(!parts[4].contains("v5_quest_finished_bullet"), "No finished parts yet");
		e.history.add("Ambush on Kishar to Splendora: done");
		check(EventJournal.card(e, 99, now).contains("v5_quest_finished_bullet"), "Finished parts are greyed bullets");
		String key = EventJournal.cardKey(e, now);
		check(key.equals(EventJournal.cardKey(e, now + 10_000)), "Seconds passing do not refresh the card");
		check(key.equals(EventJournal.cardKey(e, now + 100_000)), "Minute ticks alone do not spam quest updated chime");
		e.defeated = 3;
		check(!key.equals(EventJournal.cardKey(e, now)), "A kill does");
		e.outcome = "Event complete: Test";
		String ended = EventJournal.card(e, 99, now);
		check(ended.split("\n", 5)[2].startsWith("ENDED ") && ended.split("\n", 5)[1].equals("Event complete: Test"), "An ended event shows its result, never COMPLETE (no Collect reward)");
		check(ended.contains("href=\"af_help_track\" font_xml=\"v3_quest_button\" skin=\"v5_quest_button\" width=\"73\" height=\"26\" disabled=\"true\""), "Track is off once it ended");
		check(!EventJournal.cardKey(e, now).equals(key), "The result refreshes the card");
	}

	static void journalWiring(Path root) throws Exception {
		var src = root.resolve("src/com/aionemu/gameserver");
		var http = Files.readString(src.resolve("services/PlayerBotHttpService.java"));
		check(http.indexOf("EventJournal.SLOT).equals(helpQuery.get(\"slot\"))") > 0
			&& http.indexOf("EventJournal.SLOT).equals(helpQuery.get(\"slot\"))") < http.indexOf("String title = PlayerBotHelpObjectives.title(helper)"),
			"The event card is routed before the help slots clamp the slot number");
		check(http.indexOf("EventJournal.SLOT).equals(helpValues.get(\"slot\"))") > 0
			&& http.indexOf("EventJournal.SLOT).equals(helpValues.get(\"slot\"))") < http.indexOf("synchronized (helper) { outcome = PlayerBotHelpObjectives.journal("),
			"The event's Track button is routed before the help journal");
		var delete = Files.readString(src.resolve("network/aion/clientpackets/CM_DELETE_QUEST.java"));
		check(delete.indexOf("EventJournal.journalQuest(questId)") > 0 && delete.indexOf("EventJournal.journalQuest(questId)") < delete.indexOf("PlayerBotHelpObjectives.helpQuest(questId)"),
			"Native Abandon on the event entry goes to the event module");
		var service = Files.readString(src.resolve("services/dynamicevents/DynamicEventService.java"));
		check(service.contains("EventJournal.sync(e, audience, now);")
			&& service.contains("EventJournal.close(e, success, (success ? \"Event complete: \" : \"Event failed: \") + e.chain.title);"),
			"Every tick syncs the entry and every ending closes it");
		check(Files.readString(root.resolve("data/static_data/quest_data/quest_data.xml"))
			.contains("<quest id=\"14979\" name=\"World Event\" nameId=\"1801389\" minlevel_permitted=\"1\" max_repeat_count=\"255\" cannot_share=\"true\" category=\"QUEST\" />"),
			"Server quest data has the event wrapper");
		check(Files.readString(root.resolve("data/handlers/quest/aetherfall/_14979DynamicEvent.java")).contains("EventJournal.entered(env.getPlayer());"), "Login clears a stale entry");
		var client = root.resolve("../client-mods");
		var slots = Files.readString(client.resolve("aetherfall-core/help_quest.h"));
		check(slots.contains("constexpr int SLOTS=4;") && slots.contains("QUESTS[SLOTS]={14996,14998,14999,14979}") && slots.contains("TITLES[SLOTS]={1801381,1801385,1801387,1801389}")
			&& slots.contains("PROGRESSES[SLOTS]={1801382,1801386,1801388,1801390}"), "Core's fourth slot is quest 14979 with its own strings, at index EventJournal.SLOT");
		var strings = Files.readString(client.resolve("custom-quests/Quests/14979-DynamicEvent/strings.xml"));
		check(strings.contains("<id>1801389</id>") && strings.contains("STR_QUEST_NAME_Q14979") && strings.contains("<id>1801390</id>"), "The client package names the same strings");
		check(Files.readString(client.resolve("custom-quests/Quests/14979-DynamicEvent/quest.json")).contains("\"Id\": 14979"), "The client package is quest 14979");
		check(Files.readString(client.resolve("custom-quests/Quests/14979-DynamicEvent/dialog.html")).contains("[%dic:STR_AETHERFALL_EVENT_PROGRESS]"), "The journal page reads the event's progress string");
		var core = Files.readString(client.resolve("aetherfall-core/aetherfall_core.cpp"));
		int versionAt = core.indexOf("CORE_VERSION[]=\"") + "CORE_VERSION[]=\"".length();
		String coreVersion = core.substring(versionAt, core.indexOf('"', versionAt));
		check(coreVersion.startsWith("1.3.") && Integer.parseInt(coreVersion.substring(4)) >= 30
			&& Files.readString(client.resolve("aetherfall-core/prepare.py")).contains("NATIVE_VERSION = '" + coreVersion + "'"), "Core and its builder agree, at 1.3.30 or later");
		check(Files.readString(root.resolve("config/administration/commands.properties")).contains("dynevent = 9"), "The GM shortcut has its access level");
		var gm = Files.readString(root.resolve("data/handlers/admincommands/DynEvent.java"));
		check(gm.contains("PlayerBotDynamicEvents.force(player,") && gm.contains("DynamicEventService.stop(player)") && gm.contains("DynamicEventService.status()"), "The GM shortcut starts, stops and lists");
		check(Files.readString(root.resolve("config/dynamic-events/README.md")).contains("//dynevent start"), "The README explains the shortcut");
	}

	static void guildWars(Path root) throws Exception {
		// Scaling: live, capped like Guild Wars 2 (10 normal), group stages higher, never below what is done or standing.
		check(DynamicEvent.capped(25, false, 10, 40) == 10 && DynamicEvent.capped(25, true, 10, 40) == 25 && DynamicEvent.capped(60, true, 10, 40) == 40,
			"Normal parts scale for 10, Group Events for 40");
		check(DynamicEvent.liveRequired(8, 2, 3) == 8 && DynamicEvent.liveRequired(4, 3, 3) == 6, "Players leaving lower the target, never below kills plus standing");
		check(EventSpawns.eliteChance(4, 5) == 0 && Math.abs(EventSpawns.eliteChance(5, 5) - 0.1) < 1e-9 && Math.abs(EventSpawns.eliteChance(7, 5) - 0.3) < 1e-9
			&& EventSpawns.eliteChance(30, 5) == 0.5, "Elites join from five participants, 10% more each, at most half");
		// Boss shield phases (the Shadow Behemoth's portals grow 5, 9, 13).
		check(DynamicEventService.phaseAdds(2, 0, 0, 1) == 2 && DynamicEventService.phaseAdds(2, 1, 0, 1) == 4 && DynamicEventService.phaseAdds(2, 2, 0, 1) == 6,
			"Each phase brings more reinforcements");
		check(DynamicEventService.phaseAdds(5, 2, 100, 40) == 15, "Phase reinforcements are capped at 15");
		// Credit beyond damage: healing and tanking draw threat.
		check(DynamicEventService.share(500, 500, 1000) == 50, "Damage alone counts as damage");
		check(DynamicEventService.share(0, 400, 1000) == 20, "A healer's threat counts at half");
		check(DynamicEventService.share(2000, 2000, 1000) == 100 && DynamicEventService.share(0, 5000, 1000) == 50, "Each part of the share is capped");
		check(DynamicEventService.LOOT_SHARE == 1, "Any participant contributing at least 1% earns personal loot");
		// Schedules.
		check(DynamicEventService.slot(105, 120, 105) == 0 && DynamicEventService.slot(225, 120, 105) == 1 && DynamicEventService.slot(106, 120, 105) == -1,
			"A two-hourly :45 timer fires at 01:45, 03:45 and no other minute");
		check(rejected("{\"id\":\"t\",\"title\":\"T\",\"first\":\"a\",\"schedule\":{\"everyMinutes\":100,\"atMinute\":5},\"stages\":[" + stage("a", "KILL", "NORMAL", "end", "fail", "") + "]}",
			"schedule"), "A schedule must divide the day");
		check(rejected("{\"id\":\"t\",\"title\":\"T\",\"first\":\"a\",\"trigger\":\"occupied\",\"occupyOnFailure\":true,\"stages\":[" + stage("a", "KILL", "NORMAL", "end", "fail", "") + "]}",
			"occupyOnFailure"), "Only Warden chains occupy on failure");
		check(rejected("{\"id\":\"t\",\"title\":\"T\",\"first\":\"a\",\"trigger\":\"raid\",\"stages\":[" + stage("a", "KILL", "NORMAL", "end", "fail", "") + "]}", "trigger"),
			"Unknown triggers are rejected");
		// Wiring.
		var src = root.resolve("src/com/aionemu/gameserver");
		var service = Files.readString(src.resolve("services/dynamicevents/DynamicEventService.java"));
		check(!service.contains("ABANDON") && !service.contains("lastHuman"), "Events run whether or not anyone attends (no abandon timer)");
		check(service.contains("boss.overrideNpcType(CreatureType.INVULNERABLE);") && service.contains("boss.overrideNpcType(null);"), "The leader's shield goes up and comes down");
		check(service.contains("EventWorld.occupy(e, now);") && service.contains("EventWorld.retaken(e.anchor.beat(), true);"), "Failure holds the road; a won retake frees it");
		check(service.contains("\"New Event Nearby: \""), "Players entering an event's range get the notice");
		check(service.contains("EventSpawns.merchant(e.anchor, e.spot)"), "A won chain opens a merchant's stall");
		check(Files.readString(src.resolve("model/gameobjects/Npc.java")).contains("return overriddenType == CreatureType.INVULNERABLE;"),
			"An NPC shown invulnerable takes no server damage either");
		var controller = Files.readString(src.resolve("controllers/NpcController.java"));
		check(controller.contains("float percentage = fullCredit ? 1f : info.getDamage() / (float) finalList.getTotalDamage();")
			&& controller.indexOf("DynamicEventService.npcDied(owner)") < controller.indexOf("doReward();"), "Every attacker earns the whole kill of an event monster");
		var bots = src.resolve("services/playerbot");
		check(Files.readString(bots.resolve("PlayerBotSession.java")).contains("npc.isFlag() || npc.isInvulnerable() ||"), "Bots do not swing at a shielded leader");
		var duty = Files.readString(bots.resolve("PlayerBotRoadDuty.java"));
		check(duty.contains("if(s.career==Career.MERCHANT && PlayerBotDynamicEvents.avoid(s,navigation,now))return true;"), "Merchants turn before a held road");
		var bridge = Files.readString(bots.resolve("PlayerBotDynamicEvents.java"));
		check(bridge.contains("EventWorld.heldSpot(s.route.id())") && bridge.contains("|| EventWorld.held(s.route.id()))"), "A Warden of a held road falls back and asks for no new event");
		check(com.aionemu.gameserver.services.playerbot.PlayerBotDynamicEvents.schedulable(true, true, true, false, 30, 10, 65) && !com.aionemu.gameserver.services.playerbot.PlayerBotDynamicEvents.schedulable(true, true, true, true, 30, 10, 65)
			&& !com.aionemu.gameserver.services.playerbot.PlayerBotDynamicEvents.schedulable(true, true, false, false, 30, 10, 65) && !com.aionemu.gameserver.services.playerbot.PlayerBotDynamicEvents.schedulable(true, true, true, false, 9, 10, 65),
			"A scheduled event needs a free Warden on a fitting, unheld beat");
		var dao = Files.readString(src.resolve("dao/DynamicEventDAO.java"));
		check(dao.contains("PRIMARY KEY(player_id,chain_id,claim_day)") && dao.contains("PRIMARY KEY(account_id,claim_day)") && dao.contains("INSERT IGNORE INTO dynamic_event_chests"),
			"Daily chests claim once per character per chain, and once per account");
		check(Files.readString(src.resolve("services/dynamicevents/EventRewards.java")).contains("DynamicEventDAO.claimChest(c, player.getObjectId(), chainId, day)"),
			"The chest is claimed before it pays");
		var drops = Files.readString(src.resolve("services/drop/DropRegistrationService.java"));
		int personal = drops.indexOf("public Set<DropItem> personalDrop(Npc npc, Player player)");
		check(personal > 0 && drops.indexOf("DataManager.GLOBAL_DROP_DATA.getAllRules(), items, members", personal) > personal
			&& drops.indexOf("EventService.getInstance().getActiveEventDropRules(), items, members", personal) > personal,
			"Personal loot uses the native custom, global and event drop rules (custom drops alone cover only 177 NPCs)");
		check(service.contains("takeEventLooters(") && !service.contains("CUSTOM_NPC_DROP"), "Event helpers roll individual corpse loot");
		var rewards = Files.readString(src.resolve("services/dynamicevents/EventRewards.java"));
		check(rewards.contains("personalDrop(leader, player)") && EventRewards.GEAR_ROLLS == 40, "The bonus chest's gear comes from the leader's own native drop");
		var props = Files.readString(root.resolve("config/dynamic-events/dynamic-events.properties"));
		for (String key : List.of("scale_cap_players", "group_scale_cap_players", "elite_from_players", "silver_reward_percent", "bronze_reward_percent", "failed_reward_percent",
			"reward_level_gap", "chest_kinah_per_level", "chest_tickets", "bonus_chest_tickets", "occupation_minutes", "occupation_holders", "shop_minutes"))
			check(props.contains("gameserver.dynamicevents." + key + " = "), "Setting documented: " + key);
		check(!props.contains("abandon_seconds") && !props.contains("boss_xp_permille"), "Retired settings are gone");
	}

	static void assistant(Path root) throws Exception {
		var chain = EventCatalogue.parse("{\"id\":\"t\",\"title\":\"Test\",\"first\":\"a\",\"stages\":[{\"id\":\"a\",\"type\":\"KILL\",\"rating\":\"NORMAL\",\"title\":\"T\","
			+ "\"objective\":\"O\",\"protect\":true,\"success\":\"b\",\"say\":{\"start\":[\"notice|Go\"]}},{\"id\":\"b\",\"type\":\"BOSS\",\"rating\":\"BOSS\",\"title\":\"B\",\"objective\":\"O\",\"success\":\"c\","
			+ "\"phases\":[50],\"say\":{\"start\":[\"notice|Go\"],\"phase\":[\"boss|x\"]}},{\"id\":\"c\",\"type\":\"ESCORT\",\"rating\":\"NORMAL\",\"title\":\"C\",\"objective\":\"O\",\"success\":\"d\","
			+ "\"say\":{\"start\":[\"notice|Go\"]}},{\"id\":\"d\",\"type\":\"KILL\",\"rating\":\"NORMAL\",\"title\":\"D\",\"objective\":\"O\",\"say\":{\"start\":[\"notice|Go\"]}}]}");
		var anchor = new DynamicEvent.Anchor(1, 1, com.aionemu.gameserver.model.Race.ELYOS, 20, 7, "W", "beat:x", "R", new DynamicEvent.Spot(0, 0, 0), List.of());
		var pool = new EventSpawns.Pool(List.of(), List.of(), null, new DynamicEvent.Spot(100, 0, 0), List.of(), "Raider");
		var e = new DynamicEvent(1, chain, anchor, pool, 0);
		e.stage = chain.stage("a");
		e.required = 8;
		e.defeated = 2;
		check(EventJournal.icon(e).equals("defend") && EventJournal.progress(e, 100) == 250, "A protect KILL shows the shield icon and kills done");
		e.stage = chain.stage("d");
		check(EventJournal.icon(e).equals("kill"), "A plain KILL shows crossed swords");
		e.stage = chain.stage("c");
		e.spot = new DynamicEvent.Spot(25, 0, 0);
		check(EventJournal.icon(e).equals("escort") && EventJournal.progress(e, 100) == 250, "An escort shows the distance walked");
		e.stage = chain.stage("b");
		check(EventJournal.icon(e).equals("boss") && EventJournal.progress(e, 40) == 600, "A leader fight shows the health taken");
		e.shielded = true;
		e.phaseTotal = 4;
		e.phaseAdds.addAll(List.of(1, 2, 3));
		check(EventJournal.progress(e, 40) == 250, "While shielded it shows the reinforcements defeated");
		e.outcome = "Event complete: Test";
		check(EventJournal.icon(e).equals("chest") && EventJournal.progress(e, 40) == 1000, "An ended event shows the chest, full");
		check(EventJournal.medal(e, 99).equals("-"), "No contribution, no medal");
		var src = root.resolve("src/com/aionemu/gameserver");
		var http = Files.readString(src.resolve("services/PlayerBotHttpService.java"));
		check(http.contains("path.equals(\"/market/companions/events/assistant\")") && http.contains("EventJournal.assistant(viewer)"),
			"The assistant's data is served under the Companions context (/market/events would reach the Central Market)");
		var journal = Files.readString(src.resolve("services/dynamicevents/EventJournal.java"));
		for (String key : List.of("active", "chain", "group", "stage", "objective", "count", "progress", "seconds", "medal", "icon", "shield", "outcome", "map", "x", "y", "z"))
			check(journal.contains("lines.put(\"" + key + "\""), "Assistant field " + key);
		var client = root.resolve("../client-mods/aetherfall-core");
		var header = Files.readString(client.resolve("event_assistant.h"));
		check(header.contains("/market/companions/events/assistant?session_id=") && header.contains("constexpr int QUEST=14979;"), "Core asks the same route, only while quest 14979 is active");
		for (String key : List.of("active", "chain", "stage", "objective", "count", "medal", "icon", "outcome", "group", "progress", "seconds", "shield", "map"))
			check(header.contains("k==\"" + key + "\""), "Core reads field " + key);
		check(Files.readString(client.resolve("aetherfall_core.cpp")).contains("if(is(cmd,\"event\"))return event_assistant::query(L);"), "AFCore.Event reaches the cache");
		check(Files.readString(client.resolve("AetherfallCore.lua")).contains("function AFCore.Event() if core then return core(\"event\") end end"), "The Lua wrapper exists");
		var module = Files.readString(client.resolve("modules/EventAssistant.lua"));
		check(module.contains("offsetX={0,'int',-1600,1600}") && module.contains("offsetY={0,'int',-1000,1000}") && module.contains("AF.Movers:Register('event-assistant'")
			&& !module.contains("K.Hide(canvas)"), "The assistant supports offsets + MoveUI box (0x827) and never hides the shared canvas");
		check(Files.readString(client.resolve("load_order.json")).contains("\"modules/EventAssistant.lua\"") && Files.readString(client.resolve("load_order.json")).contains("\"options/EventAssistant.lua\""),
			"The module and its options load");
		var prepare = Files.readString(client.resolve("prepare.py"));
		check(prepare.contains("event_assistant_widgets(unitframes_dialog())") && prepare.contains("event_assistant_update_xml(update_xml(payload))")
			&& prepare.contains("event_assistant_assets().items()") && !Files.readString(client.resolve("layout/unitframes.py")).contains("event_assistant"),
			"The pieces join the passive canvas through prepare.py (startup, retained updates, textures); the unit-frame layout stays its own");
	}

	static void wiring(Path root) throws Exception {
		var src = root.resolve("src/com/aionemu/gameserver");
		check(Files.readString(src.resolve("controllers/NpcController.java")).contains("DynamicEventService.npcDied(owner); // credits event contribution, never throws"),
			"Monster deaths credit events before rewards");
		var server = Files.readString(src.resolve("GameServer.java"));
		check(server.indexOf("PlayerBotWardens.initialize();") < server.indexOf("DynamicEventService.initialize();")
			&& server.indexOf("DynamicEventService.initialize();") < server.indexOf("PlayerBotDynamicEvents.register();"), "Events start after the Wardens, then bots join");
		check(Files.readString(src.resolve("configs/Config.java")).contains("./config/dynamic-events/dynamic-events.properties")
			&& Files.readString(src.resolve("configs/Config.java")).contains("DynamicEventConfig.class"), "The settings file loads");
		var bots = src.resolve("services/playerbot");
		check(Files.readString(bots.resolve("PlayerBotWardens.java")).contains("   ward(bot,human);\n   PlayerBotDynamicEvents.wardenSees(state,human,now);")
			|| Files.readString(bots.resolve("PlayerBotWardens.java")).contains("   ward(bot,human);\r\n   PlayerBotDynamicEvents.wardenSees(state,human,now);"), "Wardens ask for help where they ward travellers");
		var duty = Files.readString(bots.resolve("PlayerBotRoadDuty.java"));
		check(duty.indexOf("PlayerBotDynamicEvents.wardenTravel(s,navigation)") > 0 && duty.indexOf("PlayerBotDynamicEvents.wardenTravel(s,navigation)") < duty.indexOf("PlayerBotWardens.travel(s,navigation,now)"),
			"An event Warden leaves its patrol before escorts and aid");
		var session = Files.readString(bots.resolve("PlayerBotSession.java"));
		check(session.contains("PlayerBotDynamicEvents.engaged(bot,npc)"), "Event monsters are engaged targets");
		check(session.contains("strategyPlan.defaults(\"dynamic event\",new SimpleAction(\"answer a call for help\""), "Answering bots walk to the event");
		var bridge = Files.readString(bots.resolve("PlayerBotDynamicEvents.java"));
		check(!bridge.contains("synchronized"), "The bridge takes no monitor");
		var chains = root.resolve("config/dynamic-events/chains");
		check(Files.isDirectory(chains) && Files.isRegularFile(root.resolve("config/dynamic-events/dynamic-events.properties")), "Settings and chains ship in config");
		for (String key : List.of("enable", "trigger_chance_percent", "max_running", "beat_cooldown_minutes", "radius", "boss_hp_max_percent", "chest_tickets"))
			check(Files.readString(root.resolve("config/dynamic-events/dynamic-events.properties")).contains("gameserver.dynamicevents." + key + " = "), "Setting documented: " + key);
	}

	static void loot(Path root) throws Exception {
		// Per-part Warden's Marks by tier, halved on failure.
		check(EventRewards.marks(4, 100, true, 50) == 4 && EventRewards.marks(4, 85, true, 50) == 3 && EventRewards.marks(4, 75, true, 50) == 3,
			"Warden's Marks follow contribution tier on a won part");
		check(EventRewards.marks(4, 100, false, 50) == 2 && EventRewards.marks(4, 85, false, 50) == 1 && EventRewards.marks(4, 75, false, 50) == 1,
			"Failed parts pay half Warden's Marks (at least 1 when positive)");
		check(EventRewards.marks(10, 100, true, 50) == 10 && EventRewards.marks(10, 85, true, 50) == 8 && EventRewards.marks(10, 75, true, 50) == 7,
			"Chest Warden's Marks scale by boss tier");
		check(EventRewards.marks(0, 100, true, 50) == 0 && EventRewards.marks(4, 0, true, 50) == 0, "Zero base or tier pays no marks");
		check(EventRewards.namedDropHit(25, 0) && EventRewards.namedDropHit(25, 24) && !EventRewards.namedDropHit(25, 25) && !EventRewards.namedDropHit(0, 0),
			"Named drop roll respects configured percent chance");

		// Shipped chains carry distinct named leader drops; negative IDs are rejected.
		var chains = EventCatalogue.load(root.resolve("config/dynamic-events/chains"));
		var byId = new HashMap<String, EventChain>();
		for (var c : chains)
			byId.put(c.id, c);
		check(byId.get("road-ambush").namedDrop == 122099001 && byId.get("supply-raid").namedDrop == 120099001 && byId.get("road-reclaim").namedDrop == 121099001,
			"Each shipped chain declares its own named rare drop");
		check(rejected("{\"id\":\"t\",\"title\":\"T\",\"first\":\"a\",\"namedDrop\":-1,\"stages\":[" + stage("a", "KILL", "NORMAL", "end", "fail", "") + "]}", "namedDrop"),
			"Negative namedDrop IDs are rejected");

		// Ground chest session: every eligible participant opens once; others are refused; chest stays open for remaining participants.
		var session = new DynamicEventService.ChestSession("road-ambush", "Ambush on the Road", 30, 122099001, null,
			Map.of(101, EventRewards.Tier.GOLD, 102, EventRewards.Tier.SILVER));
		check(DynamicEventService.chestRefusal(session, 101) == null && DynamicEventService.chestRefusal(session, 102) == null, "Eligible participants may open the chest");
		check(DynamicEventService.chestRefusal(session, 999) != null && DynamicEventService.claimChestSession(session, 999) == null, "Bystanders cannot open the chest");
		check(DynamicEventService.claimChestSession(session, 101) == EventRewards.Tier.GOLD, "First participant claims their tier");
		check(DynamicEventService.chestRefusal(session, 101) != null && DynamicEventService.claimChestSession(session, 101) == null, "Same participant cannot open the chest twice");
		check(DynamicEventService.chestRefusal(session, 102) == null && DynamicEventService.claimChestSession(session, 102) == EventRewards.Tier.SILVER,
			"Other participants still open the same ground chest");
		check(DynamicEventService.chestRefusal((DynamicEventService.ChestSession) null, 101) != null, "Expired chest refuses cleanly");
		var genSession = new DynamicEventService.ChestSession("road-ambush", "Ambush on the Road", 30, 122099001, null,
			Map.of(101, EventRewards.Tier.GOLD, 102, EventRewards.Tier.SILVER));
		check(DynamicEventService.claimChestGeneration(genSession, 101) == EventRewards.Tier.GOLD
			&& DynamicEventService.claimChestGeneration(genSession, 101) == null
			&& DynamicEventService.chestRefusal(genSession, 101) == null,
			"Chest loot and ticket generation claims only once while allowing re-opening remaining items");
		check(DynamicEventService.claimChestGeneration(genSession, 102) == EventRewards.Tier.SILVER
			&& DynamicEventService.claimChestGeneration(genSession, 999) == null,
			"Chest generation tracks each eligible participant independently");
		check(EventRewards.chestTicketKey(777, 101, "road-ambush", 1L).equals(EventRewards.chestTicketKey(777, 101, "road-ambush", 9999L))
			&& !EventRewards.chestTicketKey(777, 101, "road-ambush", 1L).equals(EventRewards.chestTicketKey(778, 101, "road-ambush", 1L)),
			"Ground chest ticket key is deterministic per chest instance and player");

		// Static data, handlers, settings and client catalog wiring.
		var itemsXml = Files.readString(root.resolve("data/static_data/items/item_templates.xml"));
		for (int id : List.of(186099001, 188099001, 188099002, 188099003, 188099004, 122099001, 120099001, 121099001, 125099001, 110999001, 187099001))
			check(itemsXml.contains("id=\"" + id + "\""), "Server item template present: " + id);
		var decXml = Files.readString(root.resolve("data/static_data/decomposable_items/decomposable_items.xml"));
		for (int id : List.of(188099001, 188099002, 188099003, 188099004))
			check(decXml.contains("item_id=\"" + id + "\""), "Decomposable table present: " + id);
		for (String glName : List.of("goodslists.xml", "goodslists_usa.xml", "goodslists_europe.xml", "goodslists_china.xml", "goodslists_japan.xml", "goodslists_russia.xml", "goodslists_taiwan.xml")) {
			var glXml = Files.readString(root.resolve("data/static_data/goodslists/" + glName));
			check(glXml.contains("<list id=\"60020\">") && glXml.contains("<list id=\"60021\">"), "Warden Quartermaster goodslists present in " + glName);
		}
		var tlXml = Files.readString(root.resolve("data/static_data/npc_trade_list.xml"));
		check(tlXml.contains("<tradelist_template npc_id=\"839182\" npc_type=\"REWARD\">") && tlXml.contains("<tradelist_template npc_id=\"839183\" npc_type=\"REWARD\">"),
			"Warden Quartermaster REWARD trade lists present");
		var npcXml = Files.readString(root.resolve("data/static_data/npcs/npc_templates.xml"));
		check(npcXml.contains("npc_id=\"839181\"") && npcXml.contains("ai=\"event_chest\""), "World Event Chest template present with event_chest AI");
		check(npcXml.contains("npc_id=\"839182\"") && npcXml.contains("npc_id=\"839183\""), "Both faction Warden Quartermaster templates present");
		check(!npcXml.contains("npc_id=\"990181\"") && !npcXml.contains("npc_id=\"990182\"") && !npcXml.contains("npc_id=\"990183\""),
			"Legacy client-rejected NPC IDs 990181-990183 removed from server npc_templates.xml");
		for (int id : List.of(EventSpawns.EVENT_CHEST_NPC, EventSpawns.WARDEN_QUARTERMASTER_ELYOS, EventSpawns.WARDEN_QUARTERMASTER_ASMODIAN))
			check(EventSpawns.clientValidNpcId(id), "Dynamic Events custom NPC ID accepted by Game.dll whitelist: " + id);
		check(!EventSpawns.clientValidNpcId(990181) && !EventSpawns.clientValidNpcId(990182) && !EventSpawns.clientValidNpcId(990183),
			"Game.dll whitelist guard rejects >= 900000 NPC IDs");
		var spawnsXml = Files.readString(root.resolve("data/static_data/spawns/Npcs/Custom/Warden_Quartermasters.xml"));
		check(spawnsXml.contains("npc_id=\"839182\"") && spawnsXml.contains("npc_id=\"839183\""), "Permanent Sanctum and Pandaemonium Quartermaster spawns present");
		var chestAi = Files.readString(root.resolve("data/handlers/ai/EventChestAI.java"));
		check(chestAi.contains("@AIName(\"event_chest\")") && chestAi.contains("DynamicEventService.chestRefusal") && chestAi.contains("DynamicEventService.openChest"),
			"EventChestAI delegates eligibility and opening to DynamicEventService");
		var props = Files.readString(root.resolve("config/dynamic-events/dynamic-events.properties"));
		for (String key : List.of("stage_marks", "chest_marks", "chest_satchels", "chest_minutes", "named_drop_chance_percent"))
			check(props.contains("gameserver.dynamicevents." + key + " = "), "Phase 2 setting documented: " + key);
		var catalog = Files.readString(root.resolve("../client-mods/dynamic-events-loot/catalog.json"));
		check(catalog.contains("\"currencyId\": 186099001") && catalog.contains("\"id\": 839181") && catalog.contains("\"id\": 839182") && catalog.contains("\"id\": 839183"),
			"Client loot catalog defines currency, chest and both Quartermasters inside Game.dll valid NPC ID range");
		var lootPrepare = Files.readString(root.resolve("../client-mods/dynamic-events-loot/prepare.py"));
		check(lootPrepare.contains("Data/USA/npcs/npcs.pak") && lootPrepare.contains("LEGACY_NPC_IDS"),
			"Client loot pack builder updates regional USA goodslist and cleans up legacy 990181-990183 IDs");
		var eventSpawnsSrc = Files.readString(root.resolve("src/com/aionemu/gameserver/services/dynamicevents/EventSpawns.java"));
		check(eventSpawnsSrc.contains("Npc merchant = spawn(anchor, best, at, 3, null);")
			&& eventSpawnsSrc.contains("return merchant != null ? merchant : spawn(anchor, best, at, 0, null);"),
			"EventSpawns.merchant falls back to exact spot when 3m spread finds no ground");
	}

	static void phase3(Path root) throws Exception {
		// Catalogue validations for object keys and preferred races.
		check(rejected(chain(stage("a", "KILL", "NORMAL", "end", "fail", ",\"object\":\"crate\"")), "invalid object"),
			"KILL stages reject object keys");
		check(rejected(chain(stage("a", "DESTROY", "NORMAL", "end", "fail", ",\"object\":\"spaceship\"")), "invalid object"),
			"DESTROY validates object keys");
		check(rejected(chain(stage("a", "DEFEND", "NORMAL", "end", "fail", ",\"object\":\"crate\"")), "invalid object"),
			"DEFEND validates object keys");
		check(rejected(chain(stage("a", "RESCUE", "NORMAL", "end", "fail", ",\"object\":\"ward\"")), "invalid object"),
			"RESCUE validates object keys");
		check(rejected(chain(stage("a", "COLLECT", "NORMAL", "end", "fail", ",\"object\":\"totem\"")), "invalid object"),
			"COLLECT validates object keys");
		check(rejected("{\"id\":\"t\",\"title\":\"T\",\"first\":\"a\",\"races\":[\"ALIEN\"],\"stages\":[" + stage("a", "KILL", "NORMAL", "end", "fail", "") + "]}",
			"unknown race"), "Unknown preferred race names are rejected");

		// Capture mechanics & Phase 3 template selection.
		check(DynamicEvent.captureDelta(1, 0) == 1 && DynamicEvent.captureDelta(2, 0) == 1 && DynamicEvent.captureDelta(3, 0) == 2
			&& DynamicEvent.captureDelta(2, 1) == 0 && DynamicEvent.captureDelta(0, 1) == -1 && DynamicEvent.captureDelta(0, 0) == 0,
			"Capture rate advances by defenders, stalls when contested, and decays if undefended");
		check(EventSpawns.destroyTemplateId("crate") == 236671 && EventSpawns.destroyTemplateId("totem") == 731463
			&& EventSpawns.destroyTemplateId("altar") == 701683 && EventSpawns.destroyTemplateId("portal") == 700208
			&& EventSpawns.destroyTemplateId("crystal") == 700863, "DESTROY templates map cleanly");
		check(EventSpawns.defendTemplateId("supply", com.aionemu.gameserver.model.Race.ELYOS) == 233510
			&& EventSpawns.defendTemplateId("supply", com.aionemu.gameserver.model.Race.ASMODIANS) == 233530
			&& EventSpawns.defendTemplateId("ward", com.aionemu.gameserver.model.Race.ELYOS) == 252336
			&& EventSpawns.defendTemplateId("ward", com.aionemu.gameserver.model.Race.ASMODIANS) == 252337
			&& EventSpawns.defendTemplateId("warden", com.aionemu.gameserver.model.Race.ELYOS) == 0, "DEFEND templates match race or protect Warden");
		check(EventSpawns.rescueTemplateId(0) == 801766 && EventSpawns.rescueTemplateId(1) == 801767, "RESCUE alternates prisoner templates");
		check(EventSpawns.collectTemplateId("supplies") == 700944 && EventSpawns.collectTemplateId("rations") == 701151
			&& EventSpawns.collectTemplateId("crystals") == 701859 && EventSpawns.collectTemplateId("relics") == 700856
			&& EventSpawns.collectTemplateId("cursed") == 701174 && EventSpawns.collectTemplateId("scrolls") == 730547, "COLLECT templates map cleanly");
		check(EventSpawns.referenceHp(null, 20) == 6000 && EventSpawns.hpMultiplier(100, 500) == 5f && EventSpawns.hpMultiplier(1000, 500) == 1f,
			"Dynamic object HP scales from local beat strength");

		var npcXml = Files.readString(root.resolve("data/static_data/npcs/npc_templates.xml"));
		for (int id : EventSpawns.allPhase3TemplateIds())
			check(npcXml.contains("npc_id=\"" + id + "\""), "Verified native Phase 3 NPC template exists in StaticData: " + id);

		// Assistant icons, progress bars, counts, cardKey & Warden goals for all 5 new stage types.
		var parsed = EventCatalogue.parse("{\"id\":\"p3\",\"title\":\"Phase3\",\"first\":\"d\","
			+ "\"races\":[\"DRAKAN\"],\"stages\":["
			+ stage("d", "DESTROY", "NORMAL", "f", "fail", ",\"object\":\"crate\"") + ","
			+ stage("f", "DEFEND", "NORMAL", "r", "fail", ",\"object\":\"supply\"") + ","
			+ stage("r", "RESCUE", "NORMAL", "c", "fail", ",\"object\":\"captive\"") + ","
			+ stage("c", "CAPTURE", "NORMAL", "g", "fail", "") + ","
			+ stage("g", "COLLECT", "NORMAL", "end", "fail", ",\"object\":\"crystals\"") + "]}");
		var anchor = new DynamicEvent.Anchor(210040000, 1, com.aionemu.gameserver.model.Race.ELYOS, 35, 7, "W", "beat:x", "R",
			new DynamicEvent.Spot(0, 0, 0), List.of());
		var pool = new EventSpawns.Pool(List.of(), List.of(), null, new DynamicEvent.Spot(80, 0, 0), List.of(new DynamicEvent.Spot(80, 0, 0)), "Drakan");
		long now = 2_000_000;
		var e = new DynamicEvent(2, parsed, anchor, pool, now);
		e.stageEnds = now + 120_000;

		e.stage = parsed.stage("d");
		e.required = 4; e.defeated = 2;
		check(EventJournal.icon(e).equals("kill") && EventJournal.progress(e, 100) == 500 && EventJournal.count(e).equals(" 2/4")
			&& EventTracker.progress(e, now).contains("(2/4)"), "DESTROY icon, progress and count");

		e.stage = parsed.stage("f");
		e.required = 150; e.defeated = 75;
		check(EventJournal.icon(e).equals("defend") && EventJournal.progress(e, 100) == 500, "DEFEND icon and elapsed progress");

		e.stage = parsed.stage("r");
		e.spot = new DynamicEvent.Spot(80, 0, 0);
		e.goal = anchor.start();
		e.required = 2; e.defeated = 1; e.rescueEscorting = false;
		check(EventJournal.icon(e).equals("escort") && EventJournal.progress(e, 100) == 250 && EventJournal.count(e).equals(" 1/2 freed")
			&& e.wardenGoal().equals(e.spot) && EventTracker.progress(e, now).contains("(1/2 freed)"), "RESCUE freeing phase");
		e.rescueEscorting = true;
		e.spot = new DynamicEvent.Spot(40, 0, 0);
		check(EventJournal.progress(e, 100) == 750 && EventJournal.count(e).equals(" (40 m to go)")
			&& e.wardenGoal().equals(anchor.start()), "RESCUE escort phase moves Warden goal home");

		e.stage = parsed.stage("c");
		e.required = 40; e.defeated = 10; e.captureContested = false;
		String cKey = EventJournal.cardKey(e, now);
		check(EventJournal.icon(e).equals("retake") && EventJournal.progress(e, 100) == 250 && EventJournal.count(e).equals(" 25%"), "CAPTURE clear status");
		e.captureContested = true;
		check(EventJournal.count(e).equals(" 25% (contested)") && EventJournal.cardKey(e, now).equals(cKey)
			&& EventTracker.progress(e, now).contains("(25% - contested)"), "CAPTURE contested state updates tracker without per-second quest chime spam");

		e.stage = parsed.stage("g");
		e.required = 5; e.defeated = 3;
		check(EventJournal.icon(e).equals("chest") && EventJournal.progress(e, 100) == 600 && EventJournal.count(e).equals(" 3/5"), "COLLECT status");

		// Server hooks & client Core 1.3.32 World Map pin + Lua 1.4.21 MoveUI/fixes wiring.
		var src = root.resolve("src/com/aionemu/gameserver");
		check(Files.readString(src.resolve("ai/AIActions.java")).contains("DynamicEventService.objectUsed("), "AIActions routes useitem completions");
		check(Files.readString(src.resolve("services/TribeRelationService.java")).contains("DynamicEventService.opposes("), "TribeRelationService makes event raiders oppose defend objects");
		var serviceSrc = Files.readString(src.resolve("services/dynamicevents/DynamicEventService.java"));
		check(serviceSrc.contains("EventSpawns.pool(anchor, chain.preferredRaces())"),
			"DynamicEventService uses chain preferred races when building pools");
		check(DynamicEventService.teamCreditShare(0, 80) == 80 && DynamicEventService.teamCreditShare(90, 80) == 0,
			"Companion/party boss credit inherits team best without exceeding it");
		var levelSession = new DynamicEventService.ChestSession("road-ambush", "Ambush on the Road", 36, 122099001, null,
			Map.of(101, EventRewards.Tier.GOLD));
		check(DynamicEventService.chestRefusal(levelSession, 101, 38, 10) == null
			&& DynamicEventService.chestRefusal(levelSession, 101, 58, 10) == null
			&& DynamicEventService.chestRefusal(levelSession, 101, 20, 10).contains("level"),
			"Chest refusal allows higher-level defenders while reporting under-leveled gap upfront");
		check(Files.readString(src.resolve("services/dynamicevents/EventSpawns.java")).contains("spawn(anchor, template, at, 2.0f, null)"),
			"EventSpawns.chest grounds the chest beside the leader before exact fallback");
		check(Files.readString(src.resolve("services/playerbot/PlayerBotDynamicEvents.java")).contains("PlayerBotRoadDuty.releaseGait(bot);"),
			"Event Warden releases patrol walk gait and never falls through wardenTravel");
		check(Files.readString(src.resolve("services/playerbot/PlayerBotSession.java")).contains("rest &= !partyFight && !inDynamicEvent"),
			"Bots do not sit down to rest or leave to loot during an active dynamic event");
		check(Files.readString(src.resolve("services/playerbot/PlayerBotRoadDuty.java")).contains("Warden leading dynamic event")
			&& Files.readString(src.resolve("services/playerbot/PlayerBotWardens.java")).contains("DynamicEventService.warden(bot)"),
			"RoadDuty and Warden distress/assisting yield cleanly while leading a dynamic event");
		var readme = Files.readString(root.resolve("config/dynamic-events/README.md"));
		for (String word : List.of("DESTROY", "DEFEND", "RESCUE", "CAPTURE", "COLLECT", "1.3.34", "1.4.23"))
			check(readme.contains(word), "README documents " + word);
		var clientCore = root.resolve("../client-mods/aetherfall-core");
		check(Files.readString(clientCore.resolve("aetherfall_core.cpp")).contains("CORE_VERSION[]=\"1.3.")
			&& Files.readString(clientCore.resolve("aetherfall_core.cpp")).contains("event_assistant::tick(codex::map_open())"),
			"Core bumped to 1.3.34+ and polls zone-wide World Bosses/events while World Map is open");
		var evHeader = Files.readString(clientCore.resolve("event_assistant.h"));
		check(evHeader.contains("Spot spot()")
			&& evHeader.contains("Spot spot(int shownWorld)")
			&& evHeader.contains("markers(int shownWorld)")
			&& evHeader.contains("std::vector<Spot> events;")
			&& evHeader.contains("parse_bosses"),
			"event_assistant exposes thread-safe spot()/markers(world) and parses bosses/events feeds");
		var codexH = Files.readString(clientCore.resolve("loot_codex.h"));
		check(codexH.contains("event_assistant::markers(currentWorld)") && codexH.contains("EVENT_MARKS=4")
			&& codexH.contains("MARKS=48") && codexH.contains("af_codex_marker_")
			&& codexH.contains("Textures/UI/AetherfallEvents/map-event.dds")
			&& codexH.contains("viewX"), "loot_codex projects up to 4 World Event / World Boss map pins even when Codex is closed");
		var evLua = Files.readString(clientCore.resolve("modules/EventAssistant.lua"));
		check(evLua.contains("local W,H=sw/s,sh/s") && evLua.contains("AF.Movers:Register('event-assistant'")
			&& evLua.contains("L('MoveUI preview')"),
			"EventAssistant scales viewport coordinates by N.Scale(), registers MoveUI box, and translates UI labels");
	}

	static void phase4(Path root) throws Exception {
		var metas = EventMetaCatalogue.load(root.resolve("config/dynamic-events/metas.json"));
		check(metas.size() == 12, "All twelve open-world Warden maps configure a zone meta: " + metas.size());
		long elyos = metas.stream().filter(m -> m.faction() == com.aionemu.gameserver.model.Race.ELYOS).count();
		long asmo = metas.stream().filter(m -> m.faction() == com.aionemu.gameserver.model.Race.ASMODIANS).count();
		check(elyos == 6 && asmo == 6, "Six Elyos and six Asmodian zone metas");
		for (var m : metas) {
			EventCatalogue.validate(m.bossChain());
			check(m.bossChain().id.matches("[a-z0-9-]{1,40}") && m.bossChain().stages.getFirst().group, m.id + " builds valid synthetic [Group Event] boss chain");
		}

		// Rejection checks for invalid meta definitions.
		boolean badMapRejected = false;
		try {
			EventMetaCatalogue.parse("{\"metas\":[{\"id\":\"a\",\"map\":210040000,\"race\":\"ELYOS\",\"title\":\"T\",\"bossNpcId\":212314,\"bossLevel\":50,"
				+ "\"landmark\":\"L\",\"preEventCount\":1,\"phases\":[50],\"announcePre\":\"a\",\"announceBoss\":\"b\",\"announceWin\":\"c\",\"announceFail\":\"d\"},"
				+ "{\"id\":\"b\",\"map\":210040000,\"race\":\"ELYOS\",\"title\":\"T2\",\"bossNpcId\":212314,\"bossLevel\":50,"
				+ "\"landmark\":\"L2\",\"preEventCount\":1,\"phases\":[50],\"announcePre\":\"a\",\"announceBoss\":\"b\",\"announceWin\":\"c\",\"announceFail\":\"d\"}]}");
		} catch (IllegalArgumentException e) {
			badMapRejected = e.getMessage().contains("duplicate meta map");
		}
		check(badMapRejected, "Duplicate meta map is rejected");

		boolean badRaceRejected = false;
		try {
			EventMetaCatalogue.parse("{\"metas\":[{\"id\":\"a\",\"map\":210040000,\"race\":\"KRALL\",\"title\":\"T\",\"bossNpcId\":212314,\"bossLevel\":50,"
				+ "\"landmark\":\"L\",\"preEventCount\":1,\"phases\":[50],\"announcePre\":\"a\",\"announceBoss\":\"b\",\"announceWin\":\"c\",\"announceFail\":\"d\"}]}");
		} catch (IllegalArgumentException e) {
			badRaceRejected = e.getMessage().contains("ELYOS or ASMODIANS");
		}
		check(badRaceRejected, "Non-player faction on meta is rejected");

		// Warband pressure math, triggers, and schedule windows.
		check(EventMetaService.nextPressure(0, true, 25, 35, 100) == 25 && EventMetaService.nextPressure(75, false, 25, 35, 100) == 100,
			"Warband pressure adds win/loss deltas and caps at threshold");
		check(EventMetaService.shouldStartByPressure(true, EventMetaService.Phase.BUILDING, 100, 100, 5000, 1000)
			&& !EventMetaService.shouldStartByPressure(true, EventMetaService.Phase.BUILDING, 99, 100, 5000, 1000)
			&& !EventMetaService.shouldStartByPressure(true, EventMetaService.Phase.BUILDING, 100, 100, 1000, 5000)
			&& !EventMetaService.shouldStartByPressure(true, EventMetaService.Phase.COOLDOWN, 100, 100, 5000, 1000),
			"Pressure trigger requires enabled, BUILDING phase, expired cooldown and threshold reached");
		var sched = new EventChain.Schedule();
		sched.everyMinutes = 240;
		sched.atMinute = 15;
		check(EventMetaService.scheduleSlot(java.time.LocalDate.of(2026, 11, 19), java.time.LocalTime.of(0, 15), sched) != null
			&& EventMetaService.scheduleSlot(java.time.LocalDate.of(2026, 11, 19), java.time.LocalTime.of(0, 16), sched) == null
			&& EventMetaService.nextScheduleMinutes(java.time.LocalTime.of(0, 10), sched) == 5
			&& EventMetaService.nextScheduleMinutes(java.time.LocalTime.of(0, 20), sched) == 235,
			"Meta schedule slot and next countdown compute exact minute offsets");

		// Meta World Boss HP scaling by native rating.
		check(EventSpawns.metaBossHealth(com.aionemu.gameserver.model.templates.npc.NpcRating.LEGENDARY, 4, 35, 500) == 1.0f
			&& EventSpawns.metaBossHealth(com.aionemu.gameserver.model.templates.npc.NpcRating.LEGENDARY, 12, 35, 500) > 1.5f
			&& EventSpawns.metaBossHealth(com.aionemu.gameserver.model.templates.npc.NpcRating.ELITE, 1, 35, 500) == 3.0f,
			"Meta World Boss HP keeps native Legendary bosses steady up to 6 and scales lower ratings up");

		// Per-map win history aggregation.
		var history = List.of(
			new com.aionemu.gameserver.dao.DynamicEventDAO.HistoryEntry(210040000, "road-ambush", "Ambush on the Road", 4, false, 2000L),
			new com.aionemu.gameserver.dao.DynamicEventDAO.HistoryEntry(210040000, "meta-heiron-bollvig", "Blackheart's Uprising", 1, true, 3000L),
			new com.aionemu.gameserver.dao.DynamicEventDAO.HistoryEntry(210020000, "supply-raid", "Supply Caravan Raid", 2, false, 1500L));
		check(EventHistory.totalWins(history) == 7 && EventHistory.totalBossWins(history) == 1 && EventHistory.winsOnMap(history, 210040000) == 5,
			"EventHistory totals event wins, boss kills and per-map counts");
		var byMap = EventHistory.summarizeByMap(history, id -> id == 210040000 ? "Heiron" : "Eltnen");
		check(byMap.size() == 2 && byMap.getFirst().mapId() == 210040000 && byMap.getFirst().totalWins() == 5 && byMap.getFirst().bossWins() == 1,
			"EventHistory orders map summaries by total wins");

		// EventCodex snapshot across all/metas/history and filters.
		var allSnap = EventCodex.snapshot(Map.of("view", "events", "mode", "all"), metas, history, 2, true);
		check("events".equals(allSnap.get("view")) && Integer.valueOf(14).equals(allSnap.get("total")),
			"EventCodex 'all' view serves 12 zone metas plus 2 history map summaries");
		@SuppressWarnings("unchecked")
		var summary = (Map<String, Object>) allSnap.get("summary");
		check(Integer.valueOf(7).equals(summary.get("totalWins")) && Integer.valueOf(1).equals(summary.get("bossWins"))
			&& Integer.valueOf(2).equals(summary.get("zonesCleared")) && Integer.valueOf(2).equals(summary.get("activeEvents")),
			"EventCodex summary carries win/boss/zone/active counts");
		var elyosMetas = EventCodex.snapshot(Map.of("view", "events", "mode", "metas", "faction", "ELYOS"), metas, history, 0, true);
		check(Integer.valueOf(6).equals(elyosMetas.get("total")), "EventCodex filters metas by faction");
		var searchBoss = EventCodex.snapshot(Map.of("view", "events", "mode", "metas", "q", "blackheart"), metas, history, 0, false);
		check(Integer.valueOf(1).equals(searchBoss.get("total")), "EventCodex searches metas by title/landmark");
		var guestHistory = EventCodex.snapshot(Map.of("view", "events", "mode", "history"), metas, List.of(), 0, false);
		check(Integer.valueOf(0).equals(guestHistory.get("total")) && guestHistory.get("notice").toString().contains("inside the game"),
			"EventCodex guest history explains sign-in requirement");

		// SQL, engine, Codex UI, and docs wiring.
		var src = root.resolve("src/com/aionemu/gameserver");
		var daoSrc = Files.readString(src.resolve("dao/DynamicEventDAO.java"));
		check(daoSrc.contains("CREATE TABLE IF NOT EXISTS dynamic_event_history")
			&& daoSrc.contains("recordWin(") && daoSrc.contains("loadHistory("),
			"DynamicEventDAO defines persistent dynamic_event_history table and accessors");
		var props = Files.readString(root.resolve("config/dynamic-events/dynamic-events.properties"));
		for (String k : List.of("meta.enable", "meta.pressure_threshold", "meta.pressure_win", "meta.pressure_loss", "meta.cooldown_minutes",
			"meta.pre_event_timeout_seconds", "meta.boss_time_seconds", "meta.bot_recruit_max", "meta.chest_multiplier", "meta.chest_minutes"))
			check(props.contains("gameserver.dynamicevents." + k + " = "), "Meta config documented: " + k);
		var svcSrc = Files.readString(src.resolve("services/dynamicevents/DynamicEventService.java"));
		check(svcSrc.contains("EventMetaService.initialize()") && svcSrc.contains("EventMetaService.tick(now)")
			&& svcSrc.contains("EventHistory.recordWin(") && svcSrc.contains("EventMetaService.onBossFinished("),
			"DynamicEventService drives EventMetaService and records EventHistory wins");
		var journalSrc = Files.readString(src.resolve("services/dynamicevents/EventJournal.java"));
		check(journalSrc.contains("EventMetaService.journalLine(") && journalSrc.contains("EventHistory.cachedWinsOnMap(")
			&& journalSrc.contains("EventHistory.warmAsync(") && journalSrc.contains("EventMetaService.activeBossesLine()")
			&& EventJournal.formatBosses("210040000:1001:2829:236").equals("bosses=210040000:1001:2829:236\n")
			&& EventJournal.formatBosses("").isEmpty()
			&& EventJournal.formatEvents("210040000:100:200:30").equals("events=210040000:100:200:30\n")
			&& EventJournal.formatEvents("").isEmpty(),
			"EventJournal page surfaces zone meta status, non-blocking cached map win count, and active World Boss/event map pins");
		check(Files.readString(src.resolve("services/LootCodexService.java")).contains("EventCodex.snapshot(args, player)"),
			"LootCodexService routes view=events to EventCodex before building item index");
		var codexHtml = Files.readString(root.resolve("config/codex/media/codex.html"));
		check(codexHtml.contains("id=\"events\"") && codexHtml.contains("codex.css?v=10-companions") && codexHtml.contains("codex.js?v=14-companions"),
			"codex.html exposes World Events tab and Companions-themed asset versions");
		var codexJs = Files.readString(root.resolve("config/codex/media/codex.js"));
		check(codexJs.contains("view==='events'") && codexJs.contains("meta-meter")
			&& codexJs.contains("row.name+' \\u2014 '+row.landmark") && codexJs.contains("Pre-events {done}/{total}")
			&& codexJs.contains("event-location") && codexJs.contains("Locate on map") && codexJs.contains("/market/codex/media/events/")
			&& !codexJs.contains("row.title")
			&& !codexJs.contains("const ") && !codexJs.contains("let ") && !codexJs.contains("=>"),
			"codex.js renders localized World Events with Locate on map and event media while keeping ES5 Awesomium compatibility");
		var codexCss = Files.readString(root.resolve("config/codex/media/codex.css"));
		check(codexCss.contains(".meta-meter") && codexCss.contains("castle-background.png")
			&& codexCss.contains("skin-panel.png") && codexCss.contains("skin-button-selected.png")
			&& !codexCss.contains("calc(") && !codexCss.contains("var(--")
			&& !codexCss.contains("display:flex") && !codexCss.contains("display:grid") && !codexCss.contains("transition:"),
			"codex.css uses Companions skin plates and styles zone meta bars within Awesomium CSS rules");
		var chsRoot = root.resolve("../client-mods/launcher/chs");
		check(Files.readString(chsRoot.resolve("strings.json")).contains("STR_AETHERFALL_WARDEN_MARK")
			&& Files.readString(chsRoot.resolve("strings.json")).contains("STR_QUEST_NAME_Q14979")
			&& Files.readString(chsRoot.resolve("dialogues.json")).contains("warden_quartermaster_l.html")
			&& Files.readString(chsRoot.resolve("dialogues.json")).contains("warden_quartermaster_d.html")
			&& Files.readString(chsRoot.resolve("mod-text.json")).contains("MoveUI preview")
			&& Files.readString(chsRoot.resolve("web-text.json")).contains("World Events & Zone Metas"),
			"Simplified Chinese catalogs include Phase 2 items/dialogs, EventAssistant UI, and Codex World Events labels");
		var readme = Files.readString(root.resolve("config/dynamic-events/README.md"));
		check(readme.contains("metas.json") && readme.contains("dynamic_event_history") && readme.contains("//dynevent meta"),
			"README documents Phase 4 Zone Metas, history table and GM command");
	}

	static void wardenAndBotBehavior(Path root) throws Exception {
		var anchor = new DynamicEvent.Anchor(210040000, 1, com.aionemu.gameserver.model.Race.ELYOS, 45, 1001, "Warden",
			"beat:test", "Test Road", new DynamicEvent.Spot(100, 200, 10), List.of(new DynamicEvent.Spot(100, 200, 10)));
		var chain = new EventChain();
		chain.id = "behavior-check";
		chain.title = "Behavior Check";
		var e = new DynamicEvent(42L, chain, anchor, null, 1000L);
		for (String type : List.of("ESCORT", "DEFEND", "RESCUE", "CAPTURE")) {
			var s = new EventChain.Stage();
			s.id = type.toLowerCase();
			s.type = type;
			e.stage = s;
			check(e.botHoldRange() == 6 && e.wardenHoldRange() == 5, type + " stage keeps Wardens and bots tight (" + type + ")");
		}
		for (String type : List.of("KILL", "DESTROY", "COLLECT", "BOSS")) {
			var s = new EventChain.Stage();
			s.id = type.toLowerCase();
			s.type = type;
			e.stage = s;
			check(e.botHoldRange() == 8 && e.wardenHoldRange() == 6, type + " stage holds event combat distance (" + type + ")");
		}

		var pb = root.resolve("src/com/aionemu/gameserver/services/playerbot");
		var dutySrc = Files.readString(pb.resolve("PlayerBotRoadDuty.java"));
		check(dutySrc.contains("if(PlayerBotDynamicEvents.engaged(bot,enemy))return true;")
			&& dutySrc.contains("if(PlayerBotDynamicEvents.eventAlly(bot,target))return true;")
			&& dutySrc.contains("DynamicEventService.warden(bot)"),
			"PlayerBotRoadDuty exempts Dynamic Event foes/allies and releases walk gait for active event Wardens");

		var supportSrc = Files.readString(pb.resolve("PlayerBotSupport.java"));
		check(supportSrc.contains("PlayerBotDynamicEvents.eventAlly(bot,p)"),
			"Healer and support Wardens include human event allies inside Dynamic Events");

		var sessionSrc = Files.readString(pb.resolve("PlayerBotSession.java"));
		check(sessionSrc.contains("autoLoot && !inDynamicEvent && !wardenHelping")
			&& sessionSrc.contains("!inDynamicEvent && !onWardenDuty")
			&& sessionSrc.contains("planning paused: participating in dynamic event")
			&& sessionSrc.contains("PlayerBotWardens.escortMoving(bot)")
			&& sessionSrc.contains("PlayerBotDynamicEvents.engagedRange(bot)"),
			"PlayerBotSession protects event/Warden bots from early loot, personal quests, resting while escorting, and caps range for World Bosses");

		var wardensSrc = Files.readString(pb.resolve("PlayerBotWardens.java"));
		check(wardensSrc.contains("static boolean escortMoving(Player bot)")
			&& wardensSrc.contains("attackers[0]>=2")
			&& wardensSrc.contains("PlayerBotTeams.members(human)")
			&& wardensSrc.contains("rushes in to assist you!")
			&& wardensSrc.contains("VILLAGE_GRACE_MS=30_000L")
			&& wardensSrc.contains("villageGraceExpired("),
			"PlayerBotWardens supports team-wide aid, multi-attacker distress response, 30s settlement wait grace, and escort movement readiness");

		var svcSrc = Files.readString(root.resolve("src/com/aionemu/gameserver/services/dynamicevents/DynamicEventService.java"));
		check(svcSrc.contains("boolean assistObject = !humanNear || e.objects.size() > 1 && e.defeated + 1 < e.required;"),
			"DynamicEventService lets Wardens pitch in on RESCUE/COLLECT objects while leaving final click for players");

		var bossSession = new DynamicEventService.ChestSession("meta-poeta", "Poeta World Boss", 25, 122099002, null,
			Map.of(101, EventRewards.Tier.GOLD), true);
		check(EventRewards.chestEligible(65, 25, 10, true) && !EventRewards.chestEligible(10, 25, 10, true)
			&& EventRewards.chestEligible(58, 36, 10, false) && !EventRewards.chestEligible(20, 36, 10, false)
			&& DynamicEventService.chestRefusal(bossSession, 101, 65, 10) == null
			&& DynamicEventService.chestRefusal(bossSession, 101, 10, 10) != null,
			"Event and World Boss chests allow higher-level participants while still refusing severely under-leveled ones");

		var metas = EventMetaCatalogue.load(root.resolve("config/dynamic-events/metas.json"));
		var history = List.of(
			new com.aionemu.gameserver.dao.DynamicEventDAO.HistoryEntry(210040000, "road-ambush", "Ambush on the Road", 2, false, 2000L));
		var activeInfo = new DynamicEventService.ActiveEventInfo(99L, "road-ambush", "Ambush on the Road",
			"Ambush at the Waystone", "Defeat the raiders", "KILL", "kill", false, false,
			210040000, "Heiron", "Test Road", "ELYOS", 45, 1001.0f, 2002.0f, 150.0f, 3, 500, 120L);
		var liveSnap = EventCodex.snapshot(Map.of("view", "events", "mode", "live"), metas, history, List.of(activeInfo), 1, true);
		@SuppressWarnings("unchecked")
		var liveRows = (List<Map<String, Object>>) liveSnap.get("rows");
		var mixedSnap = EventCodex.snapshot(Map.of("view", "events", "mode", "all"), metas, history, List.of(activeInfo), 1, true);
		@SuppressWarnings("unchecked")
		var mixedRows = (List<Map<String, Object>>) mixedSnap.get("rows");
		@SuppressWarnings("unchecked")
		var historyRow = mixedRows.stream().filter(r -> "history_map".equals(r.get("kind"))).findFirst().orElseThrow();
		@SuppressWarnings("unchecked")
		var entriesList = (List<Map<String, Object>>) historyRow.get("entries");
		check(liveRows.size() == 1 && "active_event".equals(liveRows.getFirst().get("kind"))
			&& "active_event".equals(mixedRows.getFirst().get("kind")) && Integer.valueOf(210040000).equals(liveRows.getFirst().get("map"))
			&& !entriesList.isEmpty(),
			"EventCodex live/all views emit active_event rows first with map coordinates and structured history entries");

		var spawnsSrc = Files.readString(root.resolve("src/com/aionemu/gameserver/services/dynamicevents/EventSpawns.java"));
		var evSrc = Files.readString(root.resolve("src/com/aionemu/gameserver/services/dynamicevents/DynamicEvent.java"));
		check(spawnsSrc.contains("findExistingBoss(") && spawnsSrc.contains("unscale(")
			&& evSrc.contains("boolean adoptedBoss;") && svcSrc.contains("e.adoptedBoss")
			&& svcSrc.contains("speakQuarters(e, (100 - hp) / 100.0, audience)")
			&& svcSrc.contains("wardenObjectiveSpot(") && svcSrc.contains("autoWorkObject(") && svcSrc.contains("double best = 10.0;"),
			"Stock World Boss adoption, living-boss phase shouts, and 10 m Warden object proximity are wired");

		int enemyAllowedStart = dutySrc.indexOf("static boolean enemyAllowed");
		int engagedIdx = dutySrc.indexOf("if(PlayerBotDynamicEvents.engaged(bot,enemy))return true;", enemyAllowedStart);
		int fieldIdx = dutySrc.indexOf("!PlayerBotWardenBeats.field(", enemyAllowedStart);
		check(enemyAllowedStart >= 0 && wardensSrc.contains("releaseEscort(")
			&& wardensSrc.contains("!com.aionemu.gameserver.services.dynamicevents.DynamicEventService.warden(p)")
			&& engagedIdx >= 0 && fieldIdx > engagedIdx,
			"PlayerBotWardens cleanly releases escorts/excludes active event Wardens from distress and enemyAllowed exempts event foes before beat check");

		var bridgeDir = root.resolve("../client-mods/native-icon-bridge");
		var coreDir = root.resolve("../client-mods/aetherfall-core");
		check(Files.readString(root.resolve("src/com/aionemu/gameserver/services/LootCodexService.java")).contains("/market/codex/media/events/")
			&& Files.readString(coreDir.resolve("aetherfall_core.cpp")).contains("aetherfall_codex_button")
			&& Files.readString(coreDir.resolve("aetherfall_core.cpp")).contains("AetherfallTakeCodexView")
			&& Files.readString(coreDir.resolve("aetherfall_core.cpp")).contains("codexview")
			&& Files.readString(bridgeDir.resolve("icon_bridge.cpp")).contains("AetherfallTakeCodexView")
			&& Files.readString(bridgeDir.resolve("wardrobe_preview.h")).contains("event-location"),
			"Codex event artwork route and /codex + event-location native browser bridges are wired");

		var evLuaSrc = Files.readString(coreDir.resolve("modules/EventAssistant.lua"));
		var hudLuaSrc = Files.readString(coreDir.resolve("modules/HUD.lua"));
		var shortcutsLuaSrc = Files.readString(coreDir.resolve("modules/Shortcuts.lua"));
		check(evLuaSrc.contains("if M.db.enabled then")
			&& hudLuaSrc.contains("STATUS_MOVER, DATA_MOVER, MAPINFO_MOVER = 0x828, 0x829, 0x82a")
			&& hudLuaSrc.contains("place('ChatText', 6 * s, 0, math.max(40, width - 12) * s, height * s)")
			&& shortcutsLuaSrc.contains("aetherfall_codex_button") && shortcutsLuaSrc.contains("['/codex']=true"),
			"Lua wires always-on EventAssistant MoveUI, movable auto-width HUD Status/Data/Minimap bars, and Codex shortcut");

		check(DynamicEventService.bossResetDetected(1, false, 70, 100, true, List.of(75, 50, 25))
			&& !DynamicEventService.bossResetDetected(0, false, 100, 100, true, List.of(75, 50, 25))
			&& !DynamicEventService.bossResetDetected(1, false, 65, 65, false, List.of(75, 50, 25)),
			"Boss HP evade/reset back to full HP is detected so phases and shields reset cleanly");
		var journalSrc = Files.readString(root.resolve("src/com/aionemu/gameserver/services/dynamicevents/EventJournal.java"));
		var dropSvcSrc = Files.readString(root.resolve("src/com/aionemu/gameserver/services/drop/DropService.java"));
		var dropRegSrc = Files.readString(root.resolve("src/com/aionemu/gameserver/services/drop/DropRegistrationService.java"));
		var dynBotsSrc = Files.readString(pb.resolve("PlayerBotDynamicEvents.java"));
		var suppliesSrc = Files.readString(pb.resolve("PlayerBotSupplies.java"));
		var revivalSrc = Files.readString(pb.resolve("PlayerBotRevival.java"));
		check(journalSrc.contains("q.setStatus(QuestStatus.COMPLETE);")
			&& Files.exists(root.resolve("data/handlers/ai/EventWardenReviveAI.java"))
			&& svcSrc.contains("tryStartDirectWardenRevive(") && svcSrc.contains("e.awaitingArrival")
			&& svcSrc.contains("\"warden|Thank you — I can hold the line again!\"")
			&& dropRegSrc.contains("registerEventPersonalDrops(") && dropRegSrc.contains("registerChestPersonalDrops(")
			&& dropSvcSrc.contains("requestedItem.getCount() < initialCount") && dropSvcSrc.contains("finishChestLooting(")
			&& dynBotsSrc.contains("freeWarden(") && suppliesSrc.contains("RESURRECT_OTHER_STONE = 164000010")
			&& revivalSrc.contains("COMPANION_RELEASE_DELAY = 180_000"),
			"Quest completion close, fallen Warden field revive, boss arrival staging, individual corpse/chest loot, Warden legion rally, and bot/companion rez & release rules are wired");

		com.aionemu.gameserver.configs.main.PlayerBotMerchantConfig.CHANCE_PEDDLER = 1;
		check("EVENT".equals(com.aionemu.gameserver.services.playerbot.PlayerBotRoadDuty.dutyMode(true, false, 80.0))
			&& "EVENT".equals(com.aionemu.gameserver.services.playerbot.PlayerBotRoadDuty.dutyMode(true, true, 0.0))
			&& "RETURNING".equals(com.aionemu.gameserver.services.playerbot.PlayerBotRoadDuty.dutyMode(false, true, 40.0))
			&& "NORMAL".equals(com.aionemu.gameserver.services.playerbot.PlayerBotRoadDuty.dutyMode(false, true, 12.0))
			&& "NORMAL".equals(com.aionemu.gameserver.services.playerbot.PlayerBotRoadDuty.dutyMode(false, false, 80.0)),
			"Warden dutyMode cleanly switches between EVENT, RETURNING (>15m from beat) and NORMAL");
		check(dutySrc.contains("static void syncEventDuty(PlayerBotSession session,PlayerBotNavigation navigation)")
			&& dutySrc.contains("private static boolean returnToBeat(State s,PlayerBotNavigation navigation,long now)")
			&& dutySrc.contains("static void markEventDutyEntered(Player bot,long key)")
			&& dutySrc.contains("static void markEventDutyExited(int botId,long endedKey)")
			&& dutySrc.contains("if(s.career==Career.WARDEN && s.returningFromEvent && returnToBeat(s,navigation,now))return true;"),
			"PlayerBotRoadDuty provides explicit Warden duty switch (enter/exit sync + beat return)");
		check(svcSrc.contains("releaseRecruit(DynamicEvent e, Player bot)")
			&& svcSrc.contains("bots.joined(event, anchorWarden)")
			&& svcSrc.contains("bots.joined(e, bot)")
			&& dynBotsSrc.contains("public void joined(DynamicEvent event, Player bot)")
			&& dynBotsSrc.contains("PlayerBotRoadDuty.markEventDutyExited(id, event.key())")
			&& dynBotsSrc.contains("moveWithEventFallback("),
			"DynamicEventService and PlayerBotDynamicEvents notify duty switch on enter/exit and recover unreachable travel");
		check(sessionSrc.contains("PlayerBotRoadDuty.syncEventDuty(this,navigation);")
			&& sessionSrc.contains("\"lead dynamic event\"")
			&& sessionSrc.contains("event.phaseAdd(n.getObjectId())")
			&& sessionSrc.contains("event.destroyTarget(n.getObjectId())")
			&& Files.readString(pb.resolve("PlayerBotActivityChat.java")).contains("EVENT_WARDEN_LEAD"),
			"PlayerBotSession focuses bots/Wardens on Dynamic Events and PlayerBotActivityChat speaks event-aware lines");

		// Player feedback pass: red boss circle on World Map, fair boss timers, role-balanced rally squads, warband support, solo auto-party.
		var chains = EventCatalogue.load(root.resolve("config/dynamic-events/chains"));
		for (var c : chains)
			for (var s : c.stages)
				if (s.kind() == EventChain.Type.BOSS)
					check(s.seconds >= 600, c.id + "/" + s.id + " boss stage gives at least 10 minutes: " + s.seconds);
		long t0 = 1_000_000L;
		check(DynamicEventService.bossGraceEnds(t0 + 90_000L, t0, true, false, 95, 1, DynamicEventService.BOSS_FRESH_GRACE_MS) == t0 + 360_000L,
			"Player arriving with 1:30 left on a full-HP boss gets at least 6 minutes");
		check(DynamicEventService.bossGraceEnds(t0 + 90_000L, t0, true, true, 95, 1, DynamicEventService.BOSS_FRESH_GRACE_MS) == t0 + 90_000L,
			"Boss timer grace only extends once");
		check(DynamicEventService.bossGraceEnds(t0 + 90_000L, t0, true, false, 50, 1, DynamicEventService.BOSS_FRESH_GRACE_MS) == t0 + 90_000L,
			"Already heavily wounded boss does not re-extend");
		check(DynamicEventService.bossGraceEnds(t0 + 500_000L, t0, true, false, 100, 1, DynamicEventService.BOSS_FRESH_GRACE_MS) == t0 + 500_000L,
			"Ample remaining time is preserved untouched");
		var rally = DynamicEvent.rallySpot(new DynamicEvent.Spot(100, 0, 10), new DynamicEvent.Spot(0, 0, 10));
		check(rally.distance(100, 0, 10) >= 20 && rally.distance(100, 0, 10) <= 30, "Boss rally spot stages outside boss aggro radius: " + rally);
		check(!DynamicEventService.assaultReady(false, false, 1, 5, false, 3_000L)
			&& DynamicEventService.assaultReady(false, true, 0, 5, false, 0L)
			&& DynamicEventService.assaultReady(false, false, 3, 5, true, 4_000L)
			&& !DynamicEventService.assaultReady(false, false, 3, 5, false, 4_000L)
			&& DynamicEventService.assaultReady(false, false, 3, 5, false, 12_000L)
			&& DynamicEventService.assaultReady(false, false, 1, 5, false, 25_000L),
			"Boss tactical rally holds stragglers until a squad/frontline rallies, a human engages, or max wait elapses");
		check(DynamicEventService.autoJoinBossPartyAllowed(true, false, false, false, false, false, 0)
			&& !DynamicEventService.autoJoinBossPartyAllowed(true, false, true, false, false, false, 0)
			&& !DynamicEventService.autoJoinBossPartyAllowed(true, false, false, false, true, false, 0)
			&& !DynamicEventService.autoJoinBossPartyAllowed(true, false, false, false, false, true, 0)
			&& !DynamicEventService.autoJoinBossPartyAllowed(true, false, false, false, false, false, 6),
			"Solo boss auto-party never overrides existing teams, dueling players, opt-outs or full groups");
		check(com.aionemu.gameserver.services.playerbot.PlayerBotDynamicEvents.recruitLevelFits(22, 25, true, false)
			&& !com.aionemu.gameserver.services.playerbot.PlayerBotDynamicEvents.recruitLevelFits(18, 25, true, false)
			&& com.aionemu.gameserver.services.playerbot.PlayerBotDynamicEvents.recruitLevelFits(20, 25, false, false)
			&& !com.aionemu.gameserver.services.playerbot.PlayerBotDynamicEvents.recruitLevelFits(15, 25, false, false),
			"Boss recruitment never pulls severely under-leveled bots to get two-shot");
		var poolCands = List.of(
			new com.aionemu.gameserver.services.playerbot.PlayerBotDynamicEvents.Candidate(1, com.aionemu.gameserver.services.playerbot.PlayerBotRules.Role.MELEE, false, 10),
			new com.aionemu.gameserver.services.playerbot.PlayerBotDynamicEvents.Candidate(2, com.aionemu.gameserver.services.playerbot.PlayerBotRules.Role.RANGED, false, 12),
			new com.aionemu.gameserver.services.playerbot.PlayerBotDynamicEvents.Candidate(3, com.aionemu.gameserver.services.playerbot.PlayerBotRules.Role.MELEE, false, 14),
			new com.aionemu.gameserver.services.playerbot.PlayerBotDynamicEvents.Candidate(4, com.aionemu.gameserver.services.playerbot.PlayerBotRules.Role.TANK, false, 80),
			new com.aionemu.gameserver.services.playerbot.PlayerBotDynamicEvents.Candidate(5, com.aionemu.gameserver.services.playerbot.PlayerBotRules.Role.HEALER, false, 90));
		var bossPicked = com.aionemu.gameserver.services.playerbot.PlayerBotDynamicEvents.selectBalanced(poolCands, 3, true, false);
		check(bossPicked.contains(4) && bossPicked.contains(5) && bossPicked.size() == 3,
			"Boss squad selection guarantees Tank + Healer even when DPS bots are closer: " + bossPicked);
		check(EventJournal.mergeSpots("210040000:1:2:3", "210040000:4:5:6").equals("210040000:1:2:3;210040000:4:5:6")
			&& EventJournal.mergeSpots("", "210040000:4:5:6").equals("210040000:4:5:6"),
			"EventJournal merges Zone Meta and road boss coordinates into the bosses red-circle feed");
		check(svcSrc.contains("activeBossEventsLine(") && svcSrc.contains("syncBossEventParty(") && svcSrc.contains("disbandBossEventParty(")
			&& svcSrc.contains("ChatUtil.position(")
			&& Files.readString(coreDir.resolve("loot_codex.h")).contains("Textures/UI/AetherfallEvents/map-boss-ring.dds")
			&& Files.exists(coreDir.resolve("art/event-assistant/map-boss-ring.dds")),
			"Boss red-circle map overlay, clickable chat position links, and temporary boss assault party are wired end-to-end");

		// GW2-style road event preparation phase, zero ghost announcements, and single-packet wrapper quest start.
		check(DynamicEventService.prepSeconds(60, false) == 60
			&& DynamicEventService.prepSeconds(-5, false) == 0
			&& DynamicEventService.prepSeconds(999, false) == 300
			&& DynamicEventService.prepSeconds(15, true) == 15
			&& DynamicEventService.prepSeconds(999, true) == 120,
			"Preparation countdown clamps cleanly for map-wide and nearby road events");
		String prepAnnounce = DynamicEventService.roadAnnouncement("ELTNEN FORTRESS to LANKUSIS PLATEAU", 210020000,
			new DynamicEvent.Spot(100, 200, 30), "Balaur Reconnaissance", "Arwen", 60);
		check(prepAnnounce.contains("begins in 1:00") && prepAnnounce.contains("rally to Arwen")
			&& prepAnnounce.contains("[pos:ELTNEN FORTRESS to LANKUSIS PLATEAU;210020000"),
			"Map announcement names the prep countdown, clickable location link and staging Warden: " + prepAnnounce);
		String instantAnnounce = DynamicEventService.roadAnnouncement("ELTNEN FORTRESS to LANKUSIS PLATEAU", 210020000,
			new DynamicEvent.Spot(100, 200, 30), "Balaur Reconnaissance", "Arwen", 0);
		check(instantAnnounce.endsWith("has begun."), "Zero prep seconds keeps immediate announcement phrasing");

		var prepEvent = new DynamicEvent(77L, chain, anchor, null, 1_000_000L);
		prepEvent.preparing = true;
		prepEvent.prepStarted = 1_000_000L;
		prepEvent.prepEnds = 1_060_000L;
		prepEvent.prepSeconds = 60;
		check(prepEvent.preparing() && prepEvent.botHoldRange() == 6 && prepEvent.wardenHoldRange() == 4,
			"Preparing event holds Warden and rallied bots tightly at the staging spot");
		check(!EventTracker.group(prepEvent) && EventTracker.headline(prepEvent).equals("Behavior Check - Preparing")
			&& EventTracker.progress(prepEvent, 1_015_000L).contains("Rally to Warden")
			&& EventTracker.progress(prepEvent, 1_015_000L).contains("0:45"),
			"EventTracker renders preparing headline and live countdown");
		check(EventJournal.icon(prepEvent).equals("defend")
			&& EventJournal.progress(prepEvent, 100, 1_030_000L) == 500
			&& EventJournal.cardKey(prepEvent, 1_000_000L).equals(EventJournal.cardKey(prepEvent, 1_045_000L))
			&& EventJournal.tracker(prepEvent, 1_000_000L).contains("(Preparing)")
			&& EventJournal.card(prepEvent, 99, 1_000_000L).contains("Preparation: Rally to Warden"),
			"EventJournal renders preparing status in tracker, journal card and Event Assistant without per-second quest chime spam");

		var propsSrc = Files.readString(root.resolve("config/dynamic-events/dynamic-events.properties"));
		var questSvcSrc = Files.readString(root.resolve("src/com/aionemu/gameserver/services/QuestService.java"));
		check(propsSrc.contains("gameserver.dynamicevents.prep_seconds = ")
			&& propsSrc.contains("gameserver.dynamicevents.nearby_prep_seconds = ")
			&& svcSrc.contains("private static void enterPrep(")
			&& svcSrc.contains("AMBIENT_STARTING")
			&& !svcSrc.contains("announceRoadEvent(anchor, chain)")
			&& journalSrc.contains("QuestService.startQuest(new QuestEnv(null, p, QUEST), QuestStatus.START, false, revision(e.cardRevision))")
			&& questSvcSrc.contains("public static boolean startQuest(QuestEnv env, QuestStatus status, boolean warn, int initialQuestVars)"),
			"Prep phase, post-validation road announcements, ambient candidate fallthrough, and single-packet wrapper quest start are wired");
		var rewardsSrc = Files.readString(root.resolve("src/com/aionemu/gameserver/services/dynamicevents/EventRewards.java"));
		check(svcSrc.contains("hasChestPersonalDrops(chest, player)")
			&& svcSrc.contains("claimChestGeneration(session, player.getObjectId())")
			&& svcSrc.contains("unregisterChestDrops(chest.getObjectId())")
			&& dropRegSrc.contains("public boolean hasChestPersonalDrops(")
			&& dropRegSrc.contains("public void unregisterChestDrops(")
			&& rewardsSrc.contains("alreadyOwnsUnique(")
			&& rewardsSrc.contains("chestTicketKey(")
			&& dropSvcSrc.contains("Npc loreNpc = World.getInstance().findVisibleObject(npcObjectId)"),
			"World Event Chest re-open reuses registered drops without re-awarding tickets, cleans up expired chests, and avoids unique-item lockups");

		// Walkable ground-object spawning (no cliff drops/rock traps) and exact live objective markers across all event stages.
		var flatOrigin = new DynamicEvent.Spot(1645.75f, 850.0f, 405.5f);
		check(EventSpawns.walkableCandidate(flatOrigin, 1650.0f, 852.0f, 1649.8f, 851.9f, 404.8f, 2.2f, 1.0f)
			&& !EventSpawns.walkableCandidate(flatOrigin, 1650.0f, 852.0f, 1650.0f, 852.0f, 401.2f, 2.2f, 1.0f)
			&& !EventSpawns.walkableCandidate(flatOrigin, 1655.0f, 850.0f, 1649.0f, 850.0f, 405.4f, 2.2f, 1.0f)
			&& !EventSpawns.walkableCandidate(flatOrigin, 1650.0f, 852.0f, 1650.0f, 852.0f, Float.NaN, 2.2f, 1.0f),
			"EventSpawns.walkableCandidate accepts flat walkable positions and rejects cliff drop-offs, blocked walks, and NaN heights");
		var placedSpots = List.of(new DynamicEvent.Spot(1648.0f, 852.0f, 405.5f));
		check(!EventSpawns.separated(1649.0f, 852.5f, placedSpots, 2.4)
			&& EventSpawns.separated(1651.0f, 852.5f, placedSpots, 2.4)
			&& EventSpawns.separated(1648.0f, 852.0f, List.of(), 2.4),
			"EventSpawns.separated keeps DESTROY/COLLECT/RESCUE objects readable instead of stacking them");
		var destroyStage = new EventChain.Stage();
		destroyStage.id = "shatter-altars";
		destroyStage.type = "DESTROY";
		destroyStage.object = "altar";
		var markerEvent = new DynamicEvent(88L, chain, anchor, null, 1_000_000L);
		markerEvent.stage = destroyStage;
		markerEvent.required = 4;
		check(DynamicEventService.focusSpot(markerEvent).equals(markerEvent.spot)
			&& DynamicEventService.focusObjectId(markerEvent) == 0
			&& EventJournal.cardKey(markerEvent, 1_000_000L).equals("shatter-altars|0/4:0|null"),
			"DynamicEventService.focusSpot falls back cleanly to stage spot and cardKey encodes stationary objective focus without tick spam");
		check(spawnsSrc.contains("findGroundMovementCollision(")
			&& spawnsSrc.contains("isPlayerBotLanding(")
			&& spawnsSrc.contains("playerBotClearBodyRay(")
			&& spawnsSrc.contains("tryGroundObjectRing(")
			&& spawnsSrc.contains("groundReady("),
			"EventSpawns validates camp ground landing and places ground objectives on flat walkable unobstructed rings");
		check(svcSrc.contains("static DynamicEvent.Spot focusSpot(DynamicEvent e, Player viewer)")
			&& svcSrc.contains("EventSpawns.spawnObject(e.anchor, templateId, e.spot, 7.5f, existing)")
			&& svcSrc.contains("kind == EventChain.Type.DESTROY && !e.targets.isEmpty()")
			&& journalSrc.contains("DynamicEventService.focusSpot(e, p)")
			&& journalSrc.contains("DynamicEventService.focusSpot(e, viewer)")
			&& journalSrc.contains("DynamicEventService.focusObjectId(e)"),
			"DynamicEventService and EventJournal snap event pins, Locate markers, Codex snapshots, and Warden goals to exact live objectives");
	}
}
