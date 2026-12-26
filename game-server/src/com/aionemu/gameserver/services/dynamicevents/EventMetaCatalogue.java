package com.aionemu.gameserver.services.dynamicevents;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.aionemu.commons.utils.Json;
import com.aionemu.gameserver.model.Race;

/** Loads and validates zone meta definitions from config/dynamic-events/metas.json. */
public final class EventMetaCatalogue {

	private static final Logger log = LoggerFactory.getLogger(EventMetaCatalogue.class);
	public static final Path FILE = Path.of("config/dynamic-events/metas.json");
	private static volatile List<EventMeta> metas = List.of();
	private static volatile Map<Integer, EventMeta> byMap = Map.of();

	public static final class Catalog {
		public List<EventMeta> metas = new ArrayList<>();
	}

	public static List<EventMeta> all() {
		return metas;
	}

	public static EventMeta byMap(int mapId) {
		return byMap.get(mapId);
	}

	public static void load() {
		List<EventMeta> loaded = load(FILE);
		var mapIndex = new LinkedHashMap<Integer, EventMeta>();
		for (EventMeta m : loaded)
			mapIndex.put(m.map, m);
		metas = loaded;
		byMap = Map.copyOf(mapIndex);
		log.info("Dynamic events: {} zone meta(s) loaded from {}", loaded.size(), FILE);
	}

	static List<EventMeta> load(Path file) {
		if (!Files.isRegularFile(file))
			return List.of();
		try {
			return parse(Files.readString(file, StandardCharsets.UTF_8));
		} catch (IOException | RuntimeException e) {
			log.warn("Rejected zone metas file {}: {}", file, e.getMessage());
			return List.of();
		}
	}

	static List<EventMeta> parse(String json) {
		String trimmed = json == null ? "" : json.stripLeading();
		List<EventMeta> raw;
		if (trimmed.startsWith("[")) {
			EventMeta[] arr = Json.read(json, EventMeta[].class);
			raw = arr == null ? List.of() : Arrays.asList(arr);
		} else {
			Catalog cat = Json.read(json, Catalog.class);
			raw = cat == null || cat.metas == null ? List.of() : cat.metas;
		}
		var result = new ArrayList<EventMeta>(raw.size());
		var ids = new HashSet<String>();
		var maps = new HashSet<Integer>();
		for (EventMeta meta : raw) {
			validate(meta);
			require(ids.add(meta.id), "duplicate meta id " + meta.id);
			require(maps.add(meta.map), "duplicate meta map " + meta.map);
			result.add(meta);
		}
		return List.copyOf(result);
	}

	static void validate(EventMeta m) {
		require(m != null, "meta must not be null");
		require(m.id != null && m.id.matches("[a-z0-9-]{1,34}"), "meta id must be 1-34 lower-case letters, digits or dashes");
		require(m.map > 0, "meta map must be positive");
		Race f;
		try {
			f = m.faction();
		} catch (RuntimeException e) {
			throw new IllegalArgumentException("invalid race for meta " + m.id);
		}
		require(f == Race.ELYOS || f == Race.ASMODIANS, "meta faction must be ELYOS or ASMODIANS");
		require(m.title != null && !m.title.isBlank() && m.title.length() <= 60, "meta title must be 1-60 chars");
		require(m.landmark != null && !m.landmark.isBlank() && m.landmark.length() <= 60, "meta landmark must be 1-60 chars");
		require(m.bossNpcId > 0 && m.bossLevel >= 1 && m.bossLevel <= 65, "invalid boss template or level for " + m.id);
		require(Float.isFinite(m.x) && Float.isFinite(m.y) && Float.isFinite(m.z), "invalid landmark coordinates for " + m.id);
		require(m.preEventCount >= 1 && m.preEventCount <= 4, "preEventCount must be 1-4 for " + m.id);
		require(m.namedDrop >= 0, "namedDrop must be non-negative");
		if (m.schedule != null)
			require(m.schedule.everyMinutes >= 30 && m.schedule.everyMinutes <= 1440 && 1440 % m.schedule.everyMinutes == 0
				&& m.schedule.atMinute >= 0 && m.schedule.atMinute < m.schedule.everyMinutes, "invalid schedule for meta " + m.id);
		require(m.phases != null && m.phases.size() <= 4, "at most 4 boss phases for " + m.id);
		int last = 100;
		for (int p : m.phases) {
			require(p > 0 && p < last, "meta boss phases must fall from 99 to 1 for " + m.id);
			last = p;
		}
		for (String notice : List.of(m.announcePre, m.announceBoss, m.announceWin, m.announceFail))
			require(notice != null && !notice.isBlank() && notice.length() <= 180, "meta notices must be 1-180 chars for " + m.id);
		EventCatalogue.validate(m.bossChain());
	}

	private static void require(boolean value, String reason) {
		if (!value)
			throw new IllegalArgumentException(reason);
	}

	private EventMetaCatalogue() {
	}
}
