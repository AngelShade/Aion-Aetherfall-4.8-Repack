package com.aionemu.gameserver.services.dynamicevents;

import java.time.LocalTime;
import java.util.*;

import com.aionemu.gameserver.configs.main.DynamicEventConfig;
import com.aionemu.gameserver.dao.DynamicEventDAO.HistoryEntry;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.templates.npc.NpcTemplate;

/** Snapshot provider for the Aetherfall Codex World Events & Zone Metas tab (/market/codex/state?view=events). */
public final class EventCodex {

	public static Map<String, Object> snapshot(Map<String, String> args, Player player) {
		List<HistoryEntry> history = player == null ? List.of() : EventHistory.entries(player.getObjectId());
		var live = DynamicEventService.activeSnapshots();
		return snapshot(args, metaList(), history, live, live.size(), player != null);
	}

	static Map<String, Object> snapshot(Map<String, String> args, List<EventMeta> metas, List<HistoryEntry> history, int activeEvents, boolean signedIn) {
		return snapshot(args, metas, history, List.of(), activeEvents, signedIn);
	}

	static Map<String, Object> snapshot(Map<String, String> args, List<EventMeta> metas, List<HistoryEntry> history,
		List<DynamicEventService.ActiveEventInfo> liveEvents, int activeEvents, boolean signedIn) {
		String mode = args.getOrDefault("mode", "all");
		if (!mode.equals("all") && !mode.equals("live") && !mode.equals("metas") && !mode.equals("history"))
			mode = "all";
		String faction = args.getOrDefault("faction", "").strip().toUpperCase(Locale.ROOT);
		String q = args.getOrDefault("q", "").strip().toLowerCase(Locale.ROOT);
		if (q.length() > 100)
			throw new IllegalArgumentException("Search is too long.");
		int page = integer(args, "page", 0);
		int pageSize = Math.clamp(integer(args, "pageSize", 24), 4, 48);

		var summaries = EventHistory.summarizeByMap(history, EventHistory::mapName);
		var winsByMap = new HashMap<Integer, Integer>();
		var bossWinsByMap = new HashMap<Integer, Integer>();
		for (var ms : summaries) {
			winsByMap.put(ms.mapId(), ms.totalWins());
			bossWinsByMap.put(ms.mapId(), ms.bossWins());
		}

		long now = System.currentTimeMillis();
		LocalTime nowTime = LocalTime.now();
		int threshold = Math.max(1, DynamicEventConfig.META_PRESSURE_THRESHOLD);
		int activeMetas = 0;
		for (var st : EventMetaService.states())
			if (st.phase == EventMetaService.Phase.PRE_EVENTS || st.phase == EventMetaService.Phase.WORLD_BOSS)
				activeMetas++;

		var rows = new ArrayList<Map<String, Object>>();
		if (mode.equals("all") || mode.equals("live")) {
			for (var ev : liveEvents) {
				if (!faction.isEmpty() && !ev.race().equalsIgnoreCase(faction))
					continue;
				if (!q.isEmpty() && !ev.chainTitle().toLowerCase(Locale.ROOT).contains(q)
					&& !ev.stageTitle().toLowerCase(Locale.ROOT).contains(q)
					&& !ev.mapName().toLowerCase(Locale.ROOT).contains(q)
					&& !ev.road().toLowerCase(Locale.ROOT).contains(q))
					continue;
				var row = new LinkedHashMap<String, Object>();
				row.put("kind", "active_event");
				row.put("id", ev.mapId());
				row.put("eventKey", ev.key());
				row.put("chainId", ev.chainId());
				row.put("name", ev.chainTitle());
				row.put("stage", ev.stageTitle());
				row.put("objective", ev.objective());
				row.put("stageType", ev.stageType());
				row.put("icon", ev.icon());
				row.put("group", ev.group());
				row.put("metaBoss", ev.metaBoss());
				row.put("map", ev.mapId());
				row.put("mapName", ev.mapName());
				row.put("road", ev.road());
				row.put("race", ev.race());
				row.put("level", ev.level());
				row.put("x", ev.x());
				row.put("y", ev.y());
				row.put("z", ev.z());
				row.put("participants", ev.participants());
				row.put("progress", ev.progress());
				row.put("seconds", ev.secondsLeft());
				rows.add(row);
			}
		}
		if (mode.equals("all") || mode.equals("metas")) {
			for (EventMeta meta : metas) {
				if (!faction.isEmpty() && !meta.race.equalsIgnoreCase(faction))
					continue;
				String mapName = EventHistory.mapName(meta.map);
				String bossName = bossName(meta);
				if (!q.isEmpty() && !meta.title.toLowerCase(Locale.ROOT).contains(q) && !meta.landmark.toLowerCase(Locale.ROOT).contains(q)
					&& !mapName.toLowerCase(Locale.ROOT).contains(q) && !bossName.toLowerCase(Locale.ROOT).contains(q))
					continue;
				EventMetaService.MapState state = EventMetaService.stateOf(meta.map);
				String phase = EventMetaService.Phase.BUILDING.name();
				int pressure = 0, preDone = 0, preTotal = meta.preEventCount, cooldownMins = 0;
				if (state != null) {
					synchronized (state) {
						phase = state.phase.name();
						pressure = state.pressure;
						preDone = state.preDone;
						preTotal = Math.max(meta.preEventCount, state.preTotal);
						if (state.phase == EventMetaService.Phase.COOLDOWN)
							cooldownMins = (int) Math.max(1, (state.cooldownUntil - now + 59_999L) / 60_000L);
					}
				}
				var row = new LinkedHashMap<String, Object>();
				row.put("kind", "meta");
				row.put("id", meta.map);
				row.put("metaId", meta.id);
				row.put("name", meta.title);
				row.put("mapName", mapName);
				row.put("race", meta.race);
				row.put("landmark", meta.landmark);
				row.put("x", meta.x);
				row.put("y", meta.y);
				row.put("z", meta.z);
				row.put("bossId", meta.bossNpcId);
				row.put("bossName", bossName);
				row.put("bossLevel", meta.bossLevel);
				row.put("phase", phase);
				row.put("pressure", pressure);
				row.put("threshold", threshold);
				row.put("preDone", preDone);
				row.put("preTotal", preTotal);
				row.put("cooldownMinutes", cooldownMins);
				row.put("nextTimerMinutes", EventMetaService.nextScheduleMinutes(nowTime, meta.schedule));
				row.put("playerWins", winsByMap.getOrDefault(meta.map, 0));
				row.put("playerBossWins", bossWinsByMap.getOrDefault(meta.map, 0));
				rows.add(row);
			}
		}

		if (signedIn && (mode.equals("all") || mode.equals("history"))) {
			for (var ms : summaries) {
				if (!q.isEmpty() && !ms.mapName().toLowerCase(Locale.ROOT).contains(q)
					&& ms.entries().stream().noneMatch(e -> e.chainTitle().toLowerCase(Locale.ROOT).contains(q)))
					continue;
				var row = new LinkedHashMap<String, Object>();
				row.put("kind", "history_map");
				row.put("id", ms.mapId());
				row.put("name", ms.mapName());
				row.put("wins", ms.totalWins());
				row.put("bossWins", ms.bossWins());
				row.put("lastWon", ms.lastWon());
				row.put("detail", formatChainBreakdown(ms.entries()));
				var entryList = new ArrayList<Map<String, Object>>();
				int limit = Math.min(5, ms.entries().size());
				for (int i = 0; i < limit; i++) {
					HistoryEntry he = ms.entries().get(i);
					var item = new LinkedHashMap<String, Object>();
					item.put("chainTitle", he.chainTitle());
					item.put("wins", he.wins());
					item.put("worldBoss", he.worldBoss());
					entryList.add(item);
				}
				row.put("entries", entryList);
				row.put("extraCount", Math.max(0, ms.entries().size() - limit));
				rows.add(row);
			}
		}

		int total = rows.size();
		int pages = Math.max(1, (total + pageSize - 1) / pageSize);
		page = Math.min(page, pages - 1);
		int from = page * pageSize;
		int to = Math.min(total, from + pageSize);

		var summary = new LinkedHashMap<String, Object>();
		summary.put("totalWins", EventHistory.totalWins(history));
		summary.put("bossWins", EventHistory.totalBossWins(history));
		summary.put("zonesCleared", summaries.size());
		summary.put("activeEvents", activeEvents);
		summary.put("activeMetas", activeMetas);

		var result = new LinkedHashMap<String, Object>();
		result.put("view", "events");
		result.put("id", 0);
		result.put("mode", mode);
		result.put("title", "World Events & Zone Metas");
		result.put("signedIn", signedIn);
		result.put("summary", summary);
		result.put("total", total);
		result.put("page", page);
		result.put("pages", pages);
		result.put("rows", rows.subList(from, to));
		result.put("notice", !signedIn && mode.equals("history")
			? "Open the Codex from inside the game to view your character's event completion history."
			: "Winning or losing road events raises a zone's warband pressure until its World Boss emerges. Scheduled timers also awaken each meta.");
		return result;
	}

	private static List<EventMeta> metaList() {
		var states = EventMetaService.states();
		if (!states.isEmpty())
			return states.stream().map(s -> s.meta).toList();
		return EventMetaCatalogue.all();
	}

	private static String bossName(EventMeta meta) {
		if (DataManager.NPC_DATA == null)
			return meta.landmark + " Boss";
		NpcTemplate npc = DataManager.NPC_DATA.getNpcTemplate(meta.bossNpcId);
		if (npc == null || npc.getName() == null || npc.getName().isBlank())
			return "Boss " + meta.bossNpcId;
		String name = npc.getName().strip();
		if (!name.equals(name.toLowerCase(Locale.ROOT)))
			return name;
		var out = new StringBuilder(name.length());
		boolean start = true;
		for (char c : name.toCharArray()) {
			out.append(start ? Character.toUpperCase(c) : c);
			start = c == ' ' || c == '-' || c == '(';
		}
		return out.toString();
	}

	private static String formatChainBreakdown(List<HistoryEntry> entries) {
		var parts = new ArrayList<String>();
		int limit = Math.min(5, entries.size());
		for (int i = 0; i < limit; i++) {
			HistoryEntry e = entries.get(i);
			parts.add(e.chainTitle() + (e.worldBoss() ? " [World Boss]" : "") + " ×" + e.wins());
		}
		if (entries.size() > limit)
			parts.add("+" + (entries.size() - limit) + " more");
		return String.join(" · ", parts);
	}

	private static int integer(Map<String, String> args, String name, int fallback) {
		String raw = args.get(name);
		if (raw == null || raw.isBlank())
			return fallback;
		int v = Integer.parseInt(raw);
		if (v < 0)
			throw new IllegalArgumentException("Invalid " + name);
		return v;
	}

	private EventCodex() {
	}
}
