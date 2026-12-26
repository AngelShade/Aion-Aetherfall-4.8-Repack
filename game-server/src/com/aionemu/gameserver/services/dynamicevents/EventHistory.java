package com.aionemu.gameserver.services.dynamicevents;

import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntFunction;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.aionemu.commons.database.DatabaseFactory;
import com.aionemu.gameserver.dao.DynamicEventDAO;
import com.aionemu.gameserver.dao.DynamicEventDAO.HistoryEntry;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.utils.ThreadPoolManager;

/** Per-character dynamic event win counts by map and chain, backed by dynamic_event_history and cached in memory. */
public final class EventHistory {

	private static final Logger log = LoggerFactory.getLogger(EventHistory.class);
	private static final int MAX_CACHED_PLAYERS = 256;
	private static final Map<Integer, Map<String, HistoryEntry>> CACHE = new ConcurrentHashMap<>();
	private static final Set<Integer> LOADING = ConcurrentHashMap.newKeySet();

	public record MapSummary(int mapId, String mapName, int totalWins, int bossWins, long lastWon, List<HistoryEntry> entries) {
	}

	/** Records a completed event win in SQL off the tick and updates this character's cache immediately. */
	public static void recordWin(int playerId, int mapId, String chainId, String chainTitle, boolean worldBoss, long now) {
		if (playerId <= 0 || mapId <= 0 || chainId == null || chainId.isBlank())
			return;
		String cleanTitle = chainTitle == null ? chainId : chainTitle.length() > 80 ? chainTitle.substring(0, 80) : chainTitle;
		String cleanChain = chainId.length() > 48 ? chainId.substring(0, 48) : chainId;
		Map<String, HistoryEntry> loaded = CACHE.get(playerId);
		if (loaded != null) {
			String key = mapId + ":" + cleanChain;
			loaded.compute(key, (_, old) -> old == null
				? new HistoryEntry(mapId, cleanChain, cleanTitle, 1, worldBoss, now)
				: new HistoryEntry(mapId, cleanChain, cleanTitle, old.wins() + 1, worldBoss || old.worldBoss(), Math.max(old.lastWon(), now)));
		}
		ThreadPoolManager.getInstance().execute(() -> {
			try (var c = DatabaseFactory.getConnection()) {
				DynamicEventDAO.recordWin(c, playerId, mapId, cleanChain, cleanTitle, worldBoss, now);
			} catch (SQLException e) {
				log.warn("Dynamic event history write skipped for {}: {}", playerId, e.toString());
			}
		});
	}

	/** Cached or SQL-loaded win history for one character. Returns empty list cleanly when SQL is unavailable. */
	public static List<HistoryEntry> entries(int playerId) {
		if (playerId <= 0)
			return List.of();
		Map<String, HistoryEntry> cached = CACHE.get(playerId);
		if (cached == null) {
			if (CACHE.size() >= MAX_CACHED_PLAYERS)
				CACHE.clear();
			var map = new ConcurrentHashMap<String, HistoryEntry>();
			try (var c = DatabaseFactory.getConnection()) {
				for (HistoryEntry entry : DynamicEventDAO.loadHistory(c, playerId))
					map.put(entry.mapId() + ":" + entry.chainId(), entry);
				CACHE.putIfAbsent(playerId, map);
			} catch (Exception e) {
				log.debug("Dynamic event history unavailable for {}: {}", playerId, e.toString());
				return List.of();
			}
			cached = CACHE.get(playerId);
		}
		return cached == null ? List.of() : List.copyOf(cached.values());
	}

	/** Preloads this character's win history into memory off the calling thread when not cached yet. */
	public static void warmAsync(int playerId) {
		if (playerId <= 0 || CACHE.containsKey(playerId) || !LOADING.add(playerId))
			return;
		ThreadPoolManager.getInstance().execute(() -> {
			try {
				entries(playerId);
			} finally {
				LOADING.remove(playerId);
			}
		});
	}

	/** Non-blocking win count on this map from memory cache only; returns 0 until loaded. */
	public static int cachedWinsOnMap(int playerId, int mapId) {
		if (playerId <= 0)
			return 0;
		Map<String, HistoryEntry> cached = CACHE.get(playerId);
		if (cached == null || cached.isEmpty())
			return 0;
		int sum = 0;
		for (HistoryEntry entry : cached.values())
			if (entry.mapId() == mapId)
				sum += entry.wins();
		return sum;
	}

	/** Total dynamic events won by this character on the given map. */
	public static int winsOnMap(int playerId, int mapId) {
		return winsOnMap(entries(playerId), mapId);
	}

	static int winsOnMap(List<HistoryEntry> rows, int mapId) {
		int sum = 0;
		for (HistoryEntry entry : rows)
			if (entry.mapId() == mapId)
				sum += entry.wins();
		return sum;
	}

	static int totalWins(List<HistoryEntry> rows) {
		int sum = 0;
		for (HistoryEntry entry : rows)
			sum += entry.wins();
		return sum;
	}

	static int totalBossWins(List<HistoryEntry> rows) {
		int sum = 0;
		for (HistoryEntry entry : rows)
			if (entry.worldBoss())
				sum += entry.wins();
		return sum;
	}

	/** Groups character wins per map, ordered by most total wins, then latest win, then map ID. */
	public static List<MapSummary> summarizeByMap(List<HistoryEntry> rows, IntFunction<String> mapNameResolver) {
		if (rows == null || rows.isEmpty())
			return List.of();
		var byMap = new LinkedHashMap<Integer, List<HistoryEntry>>();
		for (HistoryEntry entry : rows)
			byMap.computeIfAbsent(entry.mapId(), _ -> new ArrayList<>()).add(entry);
		var summaries = new ArrayList<MapSummary>(byMap.size());
		for (var mapEntry : byMap.entrySet()) {
			int mapId = mapEntry.getKey();
			var list = new ArrayList<>(mapEntry.getValue());
			list.sort(Comparator.comparingInt(HistoryEntry::wins).thenComparingLong(HistoryEntry::lastWon).reversed().thenComparing(HistoryEntry::chainId));
			int wins = 0, bossWins = 0;
			long lastWon = 0;
			for (HistoryEntry e : list) {
				wins += e.wins();
				if (e.worldBoss())
					bossWins += e.wins();
				lastWon = Math.max(lastWon, e.lastWon());
			}
			String name = mapNameResolver == null ? "Map " + mapId : mapNameResolver.apply(mapId);
			summaries.add(new MapSummary(mapId, name == null || name.isBlank() ? "Map " + mapId : name, wins, bossWins, lastWon, List.copyOf(list)));
		}
		summaries.sort(Comparator.comparingInt(MapSummary::totalWins).thenComparingLong(MapSummary::lastWon).reversed().thenComparingInt(MapSummary::mapId));
		return List.copyOf(summaries);
	}

	static String mapName(int mapId) {
		if (DataManager.WORLD_MAPS_DATA == null)
			return "Map " + mapId;
		var map = DataManager.WORLD_MAPS_DATA.getTemplate(mapId);
		return map == null || map.getName() == null || map.getName().isBlank() ? "Map " + mapId : map.getName();
	}

	private EventHistory() {
	}
}
