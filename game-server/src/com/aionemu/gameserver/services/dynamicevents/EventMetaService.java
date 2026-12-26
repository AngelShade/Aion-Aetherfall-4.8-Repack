package com.aionemu.gameserver.services.dynamicevents;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.aionemu.gameserver.configs.main.DynamicEventConfig;
import com.aionemu.gameserver.model.ChatType;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.network.aion.serverpackets.SM_MESSAGE;
import com.aionemu.gameserver.utils.PacketSendUtility;
import com.aionemu.gameserver.world.World;

/**
 * Zone meta events and fixed-landmark World Bosses (Phase 4): chains won or lost on a map build warband pressure;
 * reaching threshold (or the map's scheduled window) launches parallel pre-events across beats, then summons the map's
 * World Boss at its fixed landmark with a map-wide announcement and double-scale World Event Chest.
 */
public final class EventMetaService {

	private static final Logger log = LoggerFactory.getLogger(EventMetaService.class);

	public enum Phase { BUILDING, PRE_EVENTS, WORLD_BOSS, COOLDOWN }

	static final class MapState {
		final EventMeta meta;
		int pressure;
		Phase phase = Phase.BUILDING;
		long phaseStarted, phaseDeadline, cooldownUntil;
		boolean launchingPreEvents;
		final Set<Long> preEventKeys = ConcurrentHashMap.newKeySet();
		int preTotal, preDone, preWon;
		long bossEventKey;
		String lastScheduleSlot;

		MapState(EventMeta meta) {
			this.meta = meta;
		}
	}

	private static final Map<Integer, MapState> BY_MAP = new ConcurrentHashMap<>();
	private static final Map<String, MapState> BY_ID = new ConcurrentHashMap<>();

	public static synchronized void initialize() {
		EventMetaCatalogue.load();
		BY_MAP.clear();
		BY_ID.clear();
		for (EventMeta m : EventMetaCatalogue.all()) {
			var state = new MapState(m);
			BY_MAP.put(m.map, state);
			BY_ID.put(m.id, state);
		}
	}

	static int nextPressure(int current, boolean won, int winGain, int lossGain, int threshold) {
		int gain = Math.max(0, won ? winGain : lossGain);
		return Math.clamp(Math.max(0, current) + gain, 0, Math.max(1, threshold));
	}

	static boolean shouldStartByPressure(boolean enabled, Phase phase, int pressure, int threshold, long now, long cooldownUntil) {
		return enabled && phase == Phase.BUILDING && now >= cooldownUntil && pressure >= Math.max(1, threshold);
	}

	static String scheduleSlot(LocalDate date, LocalTime time, EventChain.Schedule schedule) {
		if (date == null || time == null || schedule == null)
			return null;
		int slot = DynamicEventService.slot(time.toSecondOfDay() / 60, schedule.everyMinutes, schedule.atMinute);
		return slot < 0 ? null : date + ":" + slot;
	}

	static int nextScheduleMinutes(LocalTime now, EventChain.Schedule schedule) {
		if (now == null || schedule == null || schedule.everyMinutes <= 0)
			return -1;
		int minute = now.toSecondOfDay() / 60;
		int period = schedule.everyMinutes;
		int at = Math.floorMod(schedule.atMinute, period);
		int pos = Math.floorMod(minute, period);
		int diff = at - pos;
		return diff >= 0 ? diff : diff + period;
	}

	static List<MapState> states() {
		var list = new ArrayList<>(BY_MAP.values());
		list.sort(Comparator.comparingInt(s -> s.meta.map));
		return List.copyOf(list);
	}

	static MapState stateOf(int mapId) {
		return BY_MAP.get(mapId);
	}

	public static boolean activeOnMap(int mapId) {
		MapState s = BY_MAP.get(mapId);
		return s != null && (s.phase == Phase.PRE_EVENTS || s.phase == Phase.WORLD_BOSS);
	}

	/** Semicolon-separated "map:x:y:z" entries for every active World Boss across Atreia, for the World Map pin feed. */
	static String activeBossesLine() {
		var sb = new StringBuilder();
		for (MapState s : states()) {
			synchronized (s) {
				if (s.phase != Phase.WORLD_BOSS)
					continue;
				if (!sb.isEmpty())
					sb.append(';');
				sb.append(s.meta.map).append(':').append(Math.round(s.meta.x)).append(':').append(Math.round(s.meta.y)).append(':').append(Math.round(s.meta.z));
			}
		}
		return sb.toString();
	}

	public static String journalLine(int mapId) {
		MapState s = BY_MAP.get(mapId);
		if (s == null)
			return "";
		synchronized (s) {
			int threshold = Math.max(1, DynamicEventConfig.META_PRESSURE_THRESHOLD);
			return switch (s.phase) {
				case BUILDING -> "Zone Meta (" + s.meta.title + "): warband pressure " + s.pressure + "/" + threshold + ".";
				case PRE_EVENTS -> "Zone Meta (" + s.meta.title + "): frontline pre-events active (" + s.preDone + "/" + Math.max(1, s.preTotal) + " finished).";
				case WORLD_BOSS -> "Zone Meta (" + s.meta.title + "): World Boss active at " + s.meta.landmark + "!";
				case COOLDOWN -> {
					long mins = Math.max(1, (s.cooldownUntil - System.currentTimeMillis() + 59_999L) / 60_000L);
					yield "Zone Meta (" + s.meta.title + "): area recovering (" + mins + " min cooldown).";
				}
			};
		}
	}

	/** Called when a non-meta dynamic event chain finishes on a map: builds warband pressure and may start the zone meta. */
	static void onChainFinished(int mapId, boolean won, long now) {
		if (!DynamicEventConfig.META_ENABLED)
			return;
		MapState state = BY_MAP.get(mapId);
		if (state == null)
			return;
		int threshold = Math.max(1, DynamicEventConfig.META_PRESSURE_THRESHOLD);
		int before, after;
		boolean trigger;
		synchronized (state) {
			if (state.phase != Phase.BUILDING || now < state.cooldownUntil)
				return;
			before = state.pressure;
			after = nextPressure(before, won, DynamicEventConfig.META_PRESSURE_WIN, DynamicEventConfig.META_PRESSURE_LOSS, threshold);
			state.pressure = after;
			trigger = shouldStartByPressure(true, state.phase, after, threshold, now, state.cooldownUntil);
		}
		if (trigger) {
			beginMeta(state, now, "warband pressure");
			return;
		}
		int pctBefore = before * 100 / threshold, pctAfter = after * 100 / threshold;
		if (pctBefore < 50 && pctAfter >= 50 || pctBefore < 75 && pctAfter >= 75)
			mapNotice(state.meta, state.meta.title + " warband pressure is rising (" + after + "/" + threshold + ").", false);
	}

	/** Periodic tick from DynamicEventService: clears cooldowns, fires map schedules, and advances pre-event/boss phases. */
	static void tick(long now) {
		if (BY_MAP.isEmpty())
			return;
		LocalDate date = LocalDate.now();
		LocalTime time = LocalTime.now();
		for (MapState state : BY_MAP.values()) {
			boolean startScheduled = false, escalateToBoss = false, resetDeadBoss = false;
			List<Long> timedOutPreKeys = null;
			long bossCheckKey = 0;
			synchronized (state) {
				if (state.phase == Phase.COOLDOWN && now >= state.cooldownUntil) {
					state.phase = Phase.BUILDING;
					state.pressure = 0;
				}
				if (state.phase == Phase.BUILDING && DynamicEventConfig.META_ENABLED && now >= state.cooldownUntil && state.meta.schedule != null) {
					String slot = scheduleSlot(date, time, state.meta.schedule);
					if (slot != null && !slot.equals(state.lastScheduleSlot) && hasFactionPlayer(state.meta)) {
						state.lastScheduleSlot = slot;
						startScheduled = true;
					}
				} else if (state.phase == Phase.PRE_EVENTS && !state.launchingPreEvents) {
					state.preEventKeys.removeIf(key -> !DynamicEventService.isActive(key));
					if (state.preEventKeys.isEmpty() || now >= state.phaseDeadline) {
						if (!state.preEventKeys.isEmpty()) {
							timedOutPreKeys = new ArrayList<>(state.preEventKeys);
							state.preEventKeys.clear();
						}
						escalateToBoss = true;
					}
				} else if (state.phase == Phase.WORLD_BOSS) {
					bossCheckKey = state.bossEventKey;
					if (bossCheckKey > 0 && now - state.phaseStarted > 5_000 && !DynamicEventService.isActive(bossCheckKey))
						resetDeadBoss = true;
				}
			}
			if (startScheduled)
				beginMeta(state, now, "scheduled assault");
			else if (escalateToBoss) {
				if (timedOutPreKeys != null)
					for (long key : timedOutPreKeys)
						DynamicEventService.abortEvent(key);
				spawnWorldBoss(state, now);
			} else if (resetDeadBoss)
				onBossFinished(state.meta.id, false, now);
		}
	}

	private static boolean beginMeta(MapState state, long now, String reason) {
		if (!DynamicEventConfig.META_ENABLED)
			return false;
		synchronized (state) {
			if (state.phase != Phase.BUILDING && state.phase != Phase.COOLDOWN)
				return false;
			state.phase = Phase.PRE_EVENTS;
			state.launchingPreEvents = true;
			state.pressure = Math.max(1, DynamicEventConfig.META_PRESSURE_THRESHOLD);
			state.phaseStarted = now;
			state.phaseDeadline = now + Math.max(60, DynamicEventConfig.META_PRE_EVENT_TIMEOUT_SECONDS) * 1000L;
			state.preEventKeys.clear();
			state.preTotal = state.preDone = state.preWon = 0;
			state.bossEventKey = 0;
		}
		log.info("Dynamic event meta '{}' starting on map {} ({})", state.meta.title, state.meta.map, reason);
		mapNotice(state.meta, state.meta.announcePre, true);

		List<PendingPre> planned;
		try {
			var anchors = DynamicEventService.bots().metaAnchors(state.meta.map, state.meta.faction(), state.meta.preEventCount);
			var chains = EventCatalogue.chains();
			planned = new ArrayList<>(anchors.size());
			for (var anchor : anchors) {
				EventChain chain = pickPreChain(state.meta, chains, anchor.level());
				if (chain != null) {
					long key = DynamicEventService.allocateKey();
					planned.add(new PendingPre(key, anchor, chain));
				}
			}
			if (planned.isEmpty()) {
				synchronized (state) {
					state.launchingPreEvents = false;
				}
				spawnWorldBoss(state, now);
				return true;
			}
			synchronized (state) {
				if (state.phase != Phase.PRE_EVENTS) {
					state.launchingPreEvents = false;
					return false;
				}
				state.preTotal = planned.size();
				for (PendingPre p : planned) {
					DynamicEventService.reserveKey(p.key());
					state.preEventKeys.add(p.key());
				}
				state.launchingPreEvents = false;
			}
		} finally {
			synchronized (state) {
				state.launchingPreEvents = false;
			}
		}
		for (PendingPre p : planned)
			DynamicEventService.launchMetaPreEvent(p.key(), p.anchor(), p.chain(), state.meta.id);
		return true;
	}

	private record PendingPre(long key, DynamicEvent.Anchor anchor, EventChain chain) {
	}

	private static EventChain pickPreChain(EventMeta meta, List<EventChain> all, int level) {
		if (meta.preEventChains != null && !meta.preEventChains.isEmpty()) {
			var filtered = all.stream().filter(c -> meta.preEventChains.contains(c.id) && EventChain.WARDEN.equals(c.trigger) && c.levels(level)).toList();
			if (!filtered.isEmpty())
				return DynamicEventService.pick(filtered, level, ThreadLocalRandom.current().nextInt(1 << 20), EventChain.WARDEN);
		}
		return DynamicEventService.pick(all, level, ThreadLocalRandom.current().nextInt(1 << 20), EventChain.WARDEN);
	}

	static void onPreEventFinished(String metaId, long eventKey, boolean won, long now) {
		if (metaId == null)
			return;
		MapState state = BY_ID.get(metaId);
		if (state == null)
			return;
		boolean escalate = false;
		int done, total;
		synchronized (state) {
			if (state.phase != Phase.PRE_EVENTS || !state.preEventKeys.remove(eventKey))
				return;
			state.preDone++;
			if (won)
				state.preWon++;
			done = state.preDone;
			total = Math.max(done, state.preTotal);
			if (state.preEventKeys.isEmpty())
				escalate = true;
		}
		if (!escalate) {
			mapNotice(state.meta, state.meta.title + ": frontline engagement completed (" + done + "/" + total + ").", false);
			return;
		}
		spawnWorldBoss(state, now);
	}

	private static void spawnWorldBoss(MapState state, long now) {
		long bossKey;
		synchronized (state) {
			if (state.phase == Phase.WORLD_BOSS)
				return;
			state.phase = Phase.WORLD_BOSS;
			state.launchingPreEvents = false;
			state.phaseStarted = now;
			state.phaseDeadline = now + Math.max(60, DynamicEventConfig.META_BOSS_TIME_SECONDS) * 1000L;
			state.preEventKeys.clear();
			bossKey = DynamicEventService.allocateKey();
			DynamicEventService.reserveKey(bossKey);
			state.bossEventKey = bossKey;
		}
		String bossPin = com.aionemu.gameserver.utils.ChatUtil.position(state.meta.landmark, state.meta.map, state.meta.x, state.meta.y, state.meta.z);
		mapNotice(state.meta, state.meta.announceBoss, state.meta.announceBoss + " " + bossPin + " (Check the red circle on your map!)", true);
		log.info("Dynamic event meta '{}' spawning World Boss NPC {} at {} (map {})", state.meta.title, state.meta.bossNpcId, state.meta.landmark, state.meta.map);
		DynamicEventService.launchMetaBoss(bossKey, state.meta);
	}

	static void onBossFinished(String metaId, boolean won, long now) {
		if (metaId == null)
			return;
		MapState state = BY_ID.get(metaId);
		if (state == null)
			return;
		synchronized (state) {
			if (state.phase == Phase.COOLDOWN)
				return;
			state.phase = Phase.COOLDOWN;
			state.launchingPreEvents = false;
			state.pressure = 0;
			state.preEventKeys.clear();
			state.bossEventKey = 0;
			state.cooldownUntil = now + Math.max(1, DynamicEventConfig.META_COOLDOWN_MINUTES) * 60_000L;
		}
		mapNotice(state.meta, won ? state.meta.announceWin : state.meta.announceFail, true);
	}

	private static boolean hasFactionPlayer(EventMeta meta) {
		for (Player p : World.getInstance().getAllPlayers())
			if (!p.isPlayerBot() && p.isOnline() && p.isSpawned() && !p.isInInstance() && p.getWorldId() == meta.map && p.getRace() == meta.faction())
				return true;
		return false;
	}

	private static void mapNotice(EventMeta meta, String text, boolean banner) {
		mapNotice(meta, text, text, banner);
	}

	private static void mapNotice(EventMeta meta, String bannerText, String chatText, boolean banner) {
		if ((bannerText == null || bannerText.isBlank()) && (chatText == null || chatText.isBlank()))
			return;
		for (Player p : World.getInstance().getAllPlayers()) {
			if (p.isPlayerBot() || !p.isOnline() || !p.isSpawned() || p.getWorldId() != meta.map)
				continue;
			if (banner && bannerText != null && !bannerText.isBlank())
				PacketSendUtility.sendPacket(p, new SM_MESSAGE(0, null, bannerText, ChatType.BRIGHT_YELLOW_CENTER));
			if (chatText != null && !chatText.isBlank())
				PacketSendUtility.sendMessage(p, "[World Meta] " + chatText);
		}
	}

	// ----- GM controls -----

	public static String forceStart(int mapId) {
		MapState state = BY_MAP.get(mapId);
		if (state == null)
			return "No zone meta is configured for map " + mapId + ".";
		synchronized (state) {
			if (state.phase == Phase.PRE_EVENTS || state.phase == Phase.WORLD_BOSS)
				return state.meta.title + " is already active (" + state.phase + ").";
			state.phase = Phase.BUILDING;
			state.cooldownUntil = 0;
		}
		long now = System.currentTimeMillis();
		return beginMeta(state, now, "GM command") ? "Started zone meta '" + state.meta.title + "' on map " + mapId + "."
			: "Could not start zone meta on map " + mapId + ".";
	}

	public static String forceBoss(int mapId) {
		MapState state = BY_MAP.get(mapId);
		if (state == null)
			return "No zone meta is configured for map " + mapId + ".";
		List<Long> preKeys;
		synchronized (state) {
			if (state.phase == Phase.WORLD_BOSS)
				return state.meta.title + " World Boss is already active.";
			preKeys = new ArrayList<>(state.preEventKeys);
			state.preEventKeys.clear();
		}
		for (long key : preKeys)
			DynamicEventService.abortEvent(key);
		spawnWorldBoss(state, System.currentTimeMillis());
		return "Spawned World Boss for '" + state.meta.title + "' at " + state.meta.landmark + " (map " + mapId + ").";
	}

	public static String forceStop(int mapId) {
		MapState state = BY_MAP.get(mapId);
		if (state == null)
			return "No zone meta is configured for map " + mapId + ".";
		List<Long> keys = new ArrayList<>();
		synchronized (state) {
			keys.addAll(state.preEventKeys);
			if (state.bossEventKey > 0)
				keys.add(state.bossEventKey);
			state.preEventKeys.clear();
			state.launchingPreEvents = false;
			state.bossEventKey = 0;
			state.pressure = 0;
			state.phase = Phase.BUILDING;
			state.cooldownUntil = 0;
		}
		for (long key : keys)
			DynamicEventService.abortEvent(key);
		return "Stopped zone meta '" + state.meta.title + "' on map " + mapId + ".";
	}

	public static String addPressure(int mapId, int delta) {
		MapState state = BY_MAP.get(mapId);
		if (state == null)
			return "No zone meta is configured for map " + mapId + ".";
		int threshold = Math.max(1, DynamicEventConfig.META_PRESSURE_THRESHOLD);
		int after;
		boolean start;
		long now = System.currentTimeMillis();
		synchronized (state) {
			if (state.phase == Phase.COOLDOWN) {
				state.phase = Phase.BUILDING;
				state.cooldownUntil = 0;
			}
			if (state.phase != Phase.BUILDING)
				return state.meta.title + " is currently in " + state.phase + ".";
			after = Math.clamp((long) state.pressure + delta, 0, threshold);
			state.pressure = after;
			start = shouldStartByPressure(DynamicEventConfig.META_ENABLED, state.phase, after, threshold, now, 0);
		}
		if (start) {
			beginMeta(state, now, "GM pressure");
			return state.meta.title + " reached " + after + "/" + threshold + " and began!";
		}
		return state.meta.title + " pressure is now " + after + "/" + threshold + ".";
	}

	public static List<String> statusLines() {
		var lines = new ArrayList<String>();
		long now = System.currentTimeMillis();
		int threshold = Math.max(1, DynamicEventConfig.META_PRESSURE_THRESHOLD);
		LocalTime time = LocalTime.now();
		for (MapState state : states()) {
			synchronized (state) {
				String cd = state.phase == Phase.COOLDOWN ? " (" + Math.max(1, (state.cooldownUntil - now + 59_999L) / 60_000L) + "m cd)" : "";
				int next = nextScheduleMinutes(time, state.meta.schedule);
				lines.add(state.meta.map + " [" + state.meta.faction() + "] " + state.meta.title + " @ " + state.meta.landmark
					+ ": " + state.phase + cd + ", pressure=" + state.pressure + "/" + threshold
					+ (next >= 0 ? ", nextTimer=" + next + "m" : ""));
			}
		}
		return lines;
	}

	private EventMetaService() {
	}
}
