package com.aionemu.gameserver.services.dynamicevents;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.aionemu.commons.database.DatabaseFactory;
import com.aionemu.gameserver.configs.main.DynamicEventConfig;
import com.aionemu.gameserver.custom.mobscaling.WorldMobScaler;
import com.aionemu.gameserver.dao.DynamicEventDAO;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.controllers.observer.ItemUseObserver;
import com.aionemu.gameserver.model.ChatType;
import com.aionemu.gameserver.model.CreatureType;
import com.aionemu.gameserver.model.EmotionId;
import com.aionemu.gameserver.model.EmotionType;
import com.aionemu.gameserver.model.TaskId;
import com.aionemu.gameserver.model.drop.DropItem;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.team.TeamType;
import com.aionemu.gameserver.model.team.TemporaryPlayerTeam;
import com.aionemu.gameserver.model.team.group.PlayerGroup;
import com.aionemu.gameserver.model.team.group.PlayerGroupService;
import com.aionemu.gameserver.network.aion.serverpackets.SM_EMOTION;
import com.aionemu.gameserver.network.aion.serverpackets.SM_MESSAGE;
import com.aionemu.gameserver.network.aion.serverpackets.SM_USE_OBJECT;
import com.aionemu.gameserver.services.DuelService;
import com.aionemu.gameserver.services.drop.DropRegistrationService;
import com.aionemu.gameserver.services.player.PlayerReviveService;
import com.aionemu.gameserver.services.playerbot.PlayerBotDynamicEvents;
import com.aionemu.gameserver.services.playerbot.PlayerBotRoadDuty;
import com.aionemu.gameserver.utils.ChatUtil;
import com.aionemu.gameserver.utils.PacketSendUtility;
import com.aionemu.gameserver.utils.PositionUtil;
import com.aionemu.gameserver.utils.ThreadPoolManager;
import com.aionemu.gameserver.world.World;

/**
 * Runs dynamic event chains the way Guild Wars 2 does (config/dynamic-events/README.md): once started an event develops
 * whether or not anyone attends, its outcome changes the road, it rescales as people come and go, and everyone who helps
 * earns credit, loot and a tier reward. One timer ticks every running event once a second; monster deaths only record
 * credit, and every stage change happens in the tick under the event's monitor.
 */
public final class DynamicEventService {

	private static final Logger log = LoggerFactory.getLogger(DynamicEventService.class);
	private static final long TICK_MS = 1000, RESCALE_MS = 10_000, FULL_CREDIT_MS = 30_000, AMBIENT_SCAN_MS = 10_000, AMBIENT_WARMUP_MS = 90_000;
	/** How long a downed Road Warden may wait for field revival before a protect stage fails. */
	static final long WARDEN_DOWN_GRACE_MS = 45_000;
	/** Minimum time guaranteed once a player arrives at a healthy boss, and tactical rally wait thresholds for bot squads. */
	static final long BOSS_FRESH_GRACE_MS = 360_000L, BOSS_RALLY_SOFT_MS = 12_000L, BOSS_RALLY_MAX_MS = 25_000L;
	/** Share of a monster's health (damage or support) a participant needs for personal loot from it. */
	static final double LOOT_SHARE = 1;
	record EventKillLooters(long until, List<Player> looters) {
	}
	private static final Map<Long, DynamicEvent> RUNNING = new ConcurrentHashMap<>();
	private static final Map<String, Long> BEAT_READY = new ConcurrentHashMap<>();
	private static final Map<Integer, DynamicEvent> BY_MONSTER = new ConcurrentHashMap<>();
	/** Active Road-Chain and Zone Meta bosses exempted from WorldMobScaler while owned by EventSpawns scaling. */
	private static final Set<Integer> EVENT_BOSSES = ConcurrentHashMap.newKeySet();
	private static final Map<Integer, DynamicEvent> BY_OBJECT = new ConcurrentHashMap<>();

	public static boolean isEventBoss(int objectId) {
		return EVENT_BOSSES.contains(objectId);
	}
	private static final Map<Integer, DynamicEvent> BY_DEFEND = new ConcurrentHashMap<>();
	private static final Map<Integer, DynamicEvent> BY_REVIVE_BEACON = new ConcurrentHashMap<>();
	private static final Map<Integer, DynamicEvent> BY_BOT = new ConcurrentHashMap<>();
	/** Active World Event ground chests (chest NPC objectId -> per-participant claim session). */
	private static final Map<Integer, ChestSession> CHESTS = new ConcurrentHashMap<>();
	/** Event monsters that just died: NpcController.doReward pays every attacker the whole kill (Guild Wars 2: no kill stealing). */
	private static final Map<Integer, Long> FULL_CREDIT = new ConcurrentHashMap<>();
	/** Individual human looters who contributed to a defeated event monster. */
	private static final Map<Integer, EventKillLooters> EVENT_LOOTERS = new ConcurrentHashMap<>();
	private static final Map<String, String> SCHEDULED = new ConcurrentHashMap<>();
	private static final Map<String, Long> NEXT_AMBIENT = new ConcurrentHashMap<>();
	private static volatile long nextAmbientScanAt;
	private static final Set<String> STARTING = ConcurrentHashMap.newKeySet();
	private static final Set<String> AMBIENT_STARTING = ConcurrentHashMap.newKeySet();
	private static final Set<Long> LAUNCHING_KEYS = ConcurrentHashMap.newKeySet();
	private static final AtomicLong SEQUENCE = new AtomicLong();
	private static final AtomicLong STARTED = new AtomicLong(), WON = new AtomicLong(), LOST = new AtomicLong();
	private static volatile EventBots bots = EventBots.NONE;
	private static volatile boolean ticking;

	public static synchronized void initialize() {
		EventCatalogue.load();
		EventMetaService.initialize();
		try (var c = DatabaseFactory.getConnection()) {
			DynamicEventDAO.prepare(c);
		} catch (java.sql.SQLException e) {
			log.error("Dynamic event chest storage unavailable; chests will retry when claimed", e);
		}
		if (!ticking) {
			ticking = true;
			ThreadPoolManager.getInstance().scheduleAtFixedRate(DynamicEventService::tick, TICK_MS, TICK_MS);
		}
		if (!DynamicEventConfig.ENABLED)
			log.info("Dynamic events are switched off (gameserver.dynamicevents.enable)");
	}

	public static int runningCount() {
		return RUNNING.size();
	}

	public static void bots(EventBots provider) {
		bots = provider == null ? EventBots.NONE : provider;
	}

	static EventBots bots() {
		return bots;
	}

	public static String summary() {
		return "dynamic events: running=" + RUNNING.size() + ", started=" + STARTED.get() + ", won=" + WON.get() + ", lost=" + LOST.get() + ", roads held="
			+ EventWorld.count();
	}

	// ----- queries for the bot bridge and the native hooks -----

	public record ActiveEventInfo(long key, String chainId, String chainTitle, String stageTitle, String objective, String stageType,
		String icon, boolean group, boolean metaBoss, int mapId, String mapName, String road, String race, int level,
		float x, float y, float z, int participants, int progress, long secondsLeft) {
	}

	/** Live snapshots of all currently running road events and Zone Meta World Bosses, for the Codex World Events tab. */
	public static List<ActiveEventInfo> activeSnapshots() {
		long now = System.currentTimeMillis();
		var list = new ArrayList<ActiveEventInfo>();
		for (DynamicEvent e : RUNNING.values())
			synchronized (e) {
				if (e.finished || (!e.preparing && e.stage == null))
					continue;
				var mapTemplate = DataManager.WORLD_MAPS_DATA == null ? null : DataManager.WORLD_MAPS_DATA.getTemplate(e.anchor.map());
				String mapName = mapTemplate == null ? "Map " + e.anchor.map() : mapTemplate.getName();
				int hp = 100;
				if (!e.preparing && e.stage.kind() == EventChain.Type.BOSS && World.getInstance().findVisibleObject(e.boss) instanceof Npc boss)
					hp = boss.getLifeStats().getHpPercentage();
				int progress = EventJournal.progress(e, hp, now);
				int humans = (int) e.contributions.values().stream().filter(c -> !c.bot).count();
				String stageTitle = e.preparing ? "Preparing" : EventNarration.render(e, e.stage.title);
				String objective = e.preparing ? "Rally to " + e.anchor.wardenName() + " before the raid begins"
					: EventNarration.render(e, e.stage.objective) + EventJournal.count(e);
				String stageType = e.preparing ? "PREP" : e.stage.type;
				long endsAt = e.preparing ? e.prepEnds : e.stageEnds;
				var focus = focusSpot(e);
				list.add(new ActiveEventInfo(e.key, e.chain.id, e.chain.title, stageTitle, objective, stageType, EventJournal.icon(e),
					EventTracker.group(e), e.metaBoss, e.anchor.map(), mapName, e.anchor.road(), e.anchor.race().name(),
					e.anchor.level(), focus.x(), focus.y(), focus.z(), Math.max(humans, e.joined.size()), progress,
					Math.max(0L, (endsAt - now + 999L) / 1000L)));
			}
		list.sort(Comparator.comparing(ActiveEventInfo::metaBoss).reversed().thenComparingInt(ActiveEventInfo::mapId).thenComparingLong(ActiveEventInfo::key));
		return List.copyOf(list);
	}

	/**
	 * Exact live objective coordinates for markers, Locate, World Map pins, and chat links (called under synchronized(e)):
	 * snaps directly to the nearest living DESTROY target, COLLECT/RESCUE object, BOSS, DEFEND target, or KILL raider
	 * instead of leaving pins on an approximate camp center.
	 */
	static DynamicEvent.Spot focusSpot(DynamicEvent e) {
		return focusSpot(e, null);
	}

	static DynamicEvent.Spot focusSpot(DynamicEvent e, Player viewer) {
		if (e == null)
			return null;
		Npc target = focusNpc(e, viewer);
		return target != null ? new DynamicEvent.Spot(target.getX(), target.getY(), target.getZ()) : e.spot;
	}

	/** Deterministic object id of the primary stationary objective (0 if none), used by EventJournal.cardKey to refresh Locate pins on spawn/clear. */
	static int focusObjectId(DynamicEvent e) {
		if (e == null || e.preparing || e.stage == null)
			return 0;
		return switch (e.stage.kind()) {
			case DESTROY, COLLECT, DEFEND -> {
				Npc n = focusNpc(e, null);
				yield n != null ? n.getObjectId() : 0;
			}
			case RESCUE -> {
				if (e.rescueEscorting)
					yield 0;
				Npc n = focusNpc(e, null);
				yield n != null ? n.getObjectId() : 0;
			}
			default -> 0;
		};
	}

	private static Npc focusNpc(DynamicEvent e, Player viewer) {
		if (e.preparing || e.stage == null || DataManager.WORLD_MAPS_DATA == null)
			return null;
		float refX = viewer != null && viewer.isSpawned() && viewer.getWorldId() == e.anchor.map() ? viewer.getX() : e.spot.x();
		float refY = viewer != null && viewer.isSpawned() && viewer.getWorldId() == e.anchor.map() ? viewer.getY() : e.spot.y();
		float refZ = viewer != null && viewer.isSpawned() && viewer.getWorldId() == e.anchor.map() ? viewer.getZ() : e.spot.z();
		return switch (e.stage.kind()) {
			case DESTROY -> nearestLiveNpc(e.targets, refX, refY, refZ);
			case COLLECT -> nearestLiveNpc(e.objects, refX, refY, refZ);
			case RESCUE -> e.rescueEscorting ? null : nearestLiveNpc(e.objects, refX, refY, refZ);
			case BOSS -> e.boss != 0 && World.getInstance().findVisibleObject(e.boss) instanceof Npc boss && boss.isSpawned() && !boss.isDead() ? boss : null;
			case DEFEND -> e.defendTarget != 0 && World.getInstance().findVisibleObject(e.defendTarget) instanceof Npc obj && obj.isSpawned() && !obj.isDead() ? obj : null;
			case KILL -> nearestLiveNpc(e.alive, refX, refY, refZ);
			case ESCORT, CAPTURE -> null;
		};
	}

	private static Npc nearestLiveNpc(Set<Integer> ids, float refX, float refY, float refZ) {
		if (ids == null || ids.isEmpty())
			return null;
		Npc best = null;
		double bestDist = Double.MAX_VALUE;
		for (int id : ids) {
			if (!(World.getInstance().findVisibleObject(id) instanceof Npc npc) || !npc.isSpawned() || npc.isDead())
				continue;
			double dx = npc.getX() - refX, dy = npc.getY() - refY, dz = npc.getZ() - refZ;
			double d = dx * dx + dy * dy + dz * dz;
			if (d < bestDist || (d == bestDist && (best == null || npc.getObjectId() < best.getObjectId()))) {
				bestDist = d;
				best = npc;
			}
		}
		return best;
	}

	/** Semicolon-separated "map:x:y:z" entries for non-boss live road events of this race, for World Map (M) pins. */
	static String activeEventsLine(com.aionemu.gameserver.model.Race race) {
		var sb = new StringBuilder();
		for (DynamicEvent e : RUNNING.values())
			synchronized (e) {
				if (e.finished || e.metaBoss || (!e.preparing && (e.stage == null || e.stage.kind() == EventChain.Type.BOSS))
					|| (race != null && e.anchor.race() != race))
					continue;
				var focus = focusSpot(e);
				if (!sb.isEmpty())
					sb.append(';');
				sb.append(e.anchor.map()).append(':').append(Math.round(focus.x())).append(':').append(Math.round(focus.y())).append(':').append(Math.round(focus.z()));
			}
		return sb.toString();
	}

	/** Semicolon-separated "map:x:y:z" entries for live road-chain BOSS stages of this race, rendered as red map circles. */
	static String activeBossEventsLine(com.aionemu.gameserver.model.Race race) {
		var sb = new StringBuilder();
		for (DynamicEvent e : RUNNING.values())
			synchronized (e) {
				if (e.finished || e.preparing || e.stage == null || e.metaBoss || e.stage.kind() != EventChain.Type.BOSS || (race != null && e.anchor.race() != race))
					continue;
				var focus = focusSpot(e);
				if (!sb.isEmpty())
					sb.append(';');
				sb.append(e.anchor.map()).append(':').append(Math.round(focus.x())).append(':').append(Math.round(focus.y())).append(':').append(Math.round(focus.z()));
			}
		return sb.toString();
	}

	/** Whether this bot is currently fighting inside its event's temporary Boss Event Party. */
	public static boolean inEventGroup(Player bot) {
		DynamicEvent e = eventOf(bot);
		if (e == null || bot == null || !bot.isInGroup())
			return false;
		PlayerGroup g = e.eventGroup;
		return g != null && g == bot.getPlayerGroup();
	}

	/** Nearest interactive or destructible objective coordinates for a Warden heading to work on DESTROY / RESCUE / COLLECT stages, else its normal goal. */
	public static DynamicEvent.Spot wardenObjectiveSpot(DynamicEvent e) {
		if (e == null)
			return null;
		synchronized (e) {
			if (e.finished)
				return null;
			if (e.preparing)
				return e.spot;
			if (e.stage == null)
				return null;
			var kind = e.stage.kind();
			Player warden = e.anchor.warden() > 0 ? World.getInstance().getPlayer(e.anchor.warden()) : null;
			if (kind == EventChain.Type.DESTROY && !e.targets.isEmpty()) {
				Npc best = focusNpc(e, warden);
				if (best != null)
					return new DynamicEvent.Spot(best.getX(), best.getY(), best.getZ());
			}
			if ((kind == EventChain.Type.RESCUE && !e.rescueEscorting || kind == EventChain.Type.COLLECT)
				&& e.alive.isEmpty() && !e.objects.isEmpty()) {
				Npc best = focusNpc(e, warden);
				if (best != null)
					return new DynamicEvent.Spot(best.getX(), best.getY(), best.getZ());
			}
			return e.wardenGoal();
		}
	}

	public static DynamicEvent eventOf(Player bot) {
		DynamicEvent e = bot == null ? null : BY_BOT.get(bot.getObjectId());
		return e == null || e.finished() ? null : e;
	}

	public static DynamicEvent eventOf(Npc monster) {
		DynamicEvent e = monster == null ? null : BY_MONSTER.get(monster.getObjectId());
		return e == null || e.finished() ? null : e;
	}

	public static boolean warden(Player bot) {
		DynamicEvent e = eventOf(bot);
		return e != null && (e.anchor.warden() == bot.getObjectId() || PlayerBotRoadDuty.publicWarden(bot) || PlayerBotRoadDuty.inEventDuty(bot));
	}

	/** Releases a non-anchor recruited bot that cannot reach the event spot so it never stays frozen. */
	public static boolean releaseRecruit(DynamicEvent e, Player bot) {
		if (e == null || bot == null || e.anchor.warden() == bot.getObjectId())
			return false;
		boolean removed;
		synchronized (e) {
			removed = e.recruits.remove(bot.getObjectId());
			BY_BOT.remove(bot.getObjectId(), e);
			if (e.eventGroup != null && bot.getPlayerGroup() == e.eventGroup)
				PlayerGroupService.removePlayer(bot);
		}
		return removed;
	}

	/** For TribeRelationService.isHostile: event raiders oppose that event's defendable objective NPC, and vice versa. */
	public static boolean opposes(Creature a, Creature b) {
		if (!(a instanceof Npc first) || !(b instanceof Npc second))
			return false;
		DynamicEvent e1 = BY_MONSTER.get(first.getObjectId());
		DynamicEvent d2 = BY_DEFEND.get(second.getObjectId());
		if (e1 != null && e1 == d2 && !e1.finished())
			return true;
		DynamicEvent e2 = BY_MONSTER.get(second.getObjectId());
		DynamicEvent d1 = BY_DEFEND.get(first.getObjectId());
		return e2 != null && e2 == d1 && !e2.finished();
	}

	/** Called by AIActions.handleUseItemFinish: completes a RESCUE captive or COLLECT object interaction. Never throws. */
	public static void objectUsed(Npc npc, Player player) {
		if (npc == null)
			return;
		try {
			DynamicEvent e = BY_OBJECT.remove(npc.getObjectId());
			if (e == null)
				return;
			synchronized (e) {
				if (e.finished || !e.objects.remove(npc.getObjectId()))
					return;
				if (npc.isSpawned())
					npc.getController().delete();
				advanceObject(e, player);
			}
		} catch (RuntimeException error) {
			log.warn("Dynamic event object interaction for {} skipped: {}", npc.getObjectId(), error.toString());
		}
	}

	private static void advanceObject(DynamicEvent e, Player player) {
		e.defeated++;
		if (player != null) {
			var c = e.contributions.computeIfAbsent(player.getObjectId(), id -> new DynamicEvent.Contribution(id, player.isPlayerBot(), player.getName()));
			c.stage += 35;
			c.chain += 35;
		}
		var audience = audience(e);
		boolean rescue = e.stage.kind() == EventChain.Type.RESCUE;
		String prefix = player != null && player.isPlayerBot()
			? "[Event] " + player.getName() + (rescue ? " freed a captive! (" : " secured an objective! (")
			: rescue ? "[Event] Freed a captive! (" : "[Event] Objective collected! (";
		String msg = prefix + Math.min(e.defeated, e.required) + "/" + e.required + ")";
		for (Player p : audience)
			PacketSendUtility.sendMessage(p, msg);
	}

	/** For NpcController.doReward: true once for an event monster that just died; every attacker then earns the whole kill. */
	public static boolean fullCredit(Npc npc) {
		Long until = FULL_CREDIT.remove(npc.getObjectId());
		return until != null && until >= System.currentTimeMillis();
	}

	/** Individual human participants who dealt damage/contributed to an event monster that just died. */
	public static List<Player> takeEventLooters(Npc npc) {
		if (npc == null)
			return List.of();
		EventKillLooters entry = EVENT_LOOTERS.remove(npc.getObjectId());
		return entry != null && entry.until() >= System.currentTimeMillis() ? entry.looters() : List.of();
	}

	// ----- trigger -----

	/** Weighted choice among chains with this trigger whose level band holds the level; roll in [0, total weight). */
	static EventChain pick(List<EventChain> chains, int level, int roll, String trigger) {
		var fitting = chains.stream().filter(c -> c.trigger.equals(trigger) && c.levels(level)).toList();
		int total = fitting.stream().mapToInt(c -> c.weight).sum();
		if (total <= 0)
			return null;
		int at = Math.floorMod(roll, total);
		for (var c : fitting) {
			if (at < c.weight)
				return c;
			at -= c.weight;
		}
		return null;
	}

	/** Limits a new event must pass: switch, beat cooldown, server and map caps, Warden not already in an event. */
	static boolean admitted(boolean enabled, long now, long beatReady, int running, int maxRunning, int onMap, int maxPerMap, boolean wardenBusy) {
		return enabled && now >= beatReady && running < maxRunning && onMap < maxPerMap && !wardenBusy;
	}

	private static boolean admitted(DynamicEvent.Anchor anchor, long now, boolean ignoreBeat) {
		if (EventMetaService.activeOnMap(anchor.map()))
			return false;
		int onMap = (int) RUNNING.values().stream().filter(e -> e.anchor.map() == anchor.map()).count();
		return admitted(DynamicEventConfig.ENABLED, now, ignoreBeat ? 0 : BEAT_READY.getOrDefault(anchor.beat(), 0L), RUNNING.size() + STARTING.size(),
			DynamicEventConfig.MAX_RUNNING, onMap, DynamicEventConfig.MAX_PER_MAP, BY_BOT.containsKey(anchor.warden()));
	}

	/** A Warden asks for help. Cheap checks run here; building the monster pool runs on the general pool. */
	public static boolean offer(DynamicEvent.Anchor anchor) {
		if (EventWorld.held(anchor.beat()) || !admitted(anchor, System.currentTimeMillis(), false))
			return false;
		EventChain chain = pick(EventCatalogue.chains(), anchor.level(), ThreadLocalRandom.current().nextInt(1 << 20), EventChain.WARDEN);
		return chain != null && launch(anchor, chain, null, false, prepSeconds(DynamicEventConfig.NEARBY_PREP_SECONDS, true));
	}

	/** A player came near a held road: its retake starts with the guards as the first monsters. */
	static boolean retake(EventWorld.Hold hold) {
		if (!DynamicEventConfig.ENABLED || BY_BOT.containsKey(hold.anchor.warden()) || RUNNING.size() + STARTING.size() >= DynamicEventConfig.MAX_RUNNING)
			return false;
		EventChain chain = pick(EventCatalogue.chains(), hold.anchor.level(), ThreadLocalRandom.current().nextInt(1 << 20), EventChain.OCCUPIED);
		return chain != null && launch(hold.anchor, chain, hold, false, 0);
	}

	/**
	 * GM shortcut (//dynevent start): the targeted Warden starts a chain now, without the chance roll, beat cooldown or
	 * caps. The switch, a Warden already in an event and the chain's level band still apply. Returns what happened.
	 */
	public static String force(DynamicEvent.Anchor anchor, String chainId) {
		if (!DynamicEventConfig.ENABLED)
			return "Dynamic events are switched off (gameserver.dynamicevents.enable).";
		if (BY_BOT.containsKey(anchor.warden()))
			return anchor.wardenName() + " is already running an event.";
		if (EventWorld.held(anchor.beat()))
			return "Raiders hold this road; walk up to them to start the retake.";
		var chains = EventCatalogue.chains();
		EventChain chain = chainId == null || chainId.isBlank() ? pick(chains, anchor.level(), ThreadLocalRandom.current().nextInt(1 << 20), EventChain.WARDEN)
			: chains.stream().filter(c -> c.id.equals(chainId)).findFirst().orElse(null);
		if (chain == null)
			return chainId == null || chainId.isBlank() ? "No chain fits this beat's level " + anchor.level() + "." : "Unknown chain " + chainId + ". Loaded: "
				+ chains.stream().map(c -> c.id).toList() + ".";
		if (!EventChain.WARDEN.equals(chain.trigger))
			return chain.id + " starts on a held road, not from a Warden.";
		if (!chain.levels(anchor.level()))
			return chain.id + " is for levels " + chain.minLevel + "-" + chain.maxLevel + "; this beat is level " + anchor.level() + ".";
		BEAT_READY.remove(anchor.beat());
		return launch(anchor, chain, null, false, 0) ? "Starting " + chain.title + " with " + anchor.wardenName() + " on " + anchor.road() + "."
			: "An event is already starting on this beat.";
	}

	/** GM shortcut (//dynevent stop): the event around the player ends now, as a failure without occupation, and leaves nothing in the world. */
	public static String stop(Player gm) {
		DynamicEvent e = eventAt(gm);
		if (e == null)
			return "You are not in a running event's area.";
		synchronized (e) {
			if (e.finished)
				return "That event has already ended.";
			log.info("Dynamic event {} '{}' stopped by {}", e.key, e.chain.title, gm.getName());
			finish(e, false, System.currentTimeMillis(), audience(e), false);
		}
		return "Stopped " + e.chain.title + ".";
	}

	/** GM shortcut (//dynevent status): counters, loaded chains, held roads and every running event. */
	public static String status() {
		var lines = new ArrayList<String>();
		lines.add(summary() + ", chains=" + EventCatalogue.chains().stream().map(c -> c.id).toList());
		long now = System.currentTimeMillis();
		for (DynamicEvent e : RUNNING.values())
			synchronized (e) {
				if (!e.finished && (e.preparing || e.stage != null))
					lines.add(e.chain.title + " on " + e.anchor.road() + " (map " + e.anchor.map() + "): " + EventTracker.headline(e) + " - " + EventTracker.progress(e, now)
						+ "; " + e.joined.size() + " player(s), " + e.recruits.size() + " bot(s)");
			}
		return String.join("\n", lines);
	}

	static long allocateKey() {
		return System.currentTimeMillis() * 1000 + Math.floorMod(SEQUENCE.incrementAndGet(), 1000);
	}

	static void reserveKey(long key) {
		LAUNCHING_KEYS.add(key);
	}

	static boolean isActive(long key) {
		return RUNNING.containsKey(key) || LAUNCHING_KEYS.contains(key);
	}

	static void abortEvent(long key) {
		LAUNCHING_KEYS.remove(key);
		DynamicEvent e = RUNNING.get(key);
		if (e == null)
			return;
		synchronized (e) {
			if (e.finished)
				return;
			e.metaId = null;
			finish(e, false, System.currentTimeMillis(), audience(e), false);
		}
	}

	static void launchMetaPreEvent(long key, DynamicEvent.Anchor anchor, EventChain chain, String metaId) {
		if (!STARTING.add(anchor.beat())) {
			LAUNCHING_KEYS.remove(key);
			EventMetaService.onPreEventFinished(metaId, key, false, System.currentTimeMillis());
			return;
		}
		LAUNCHING_KEYS.add(key);
		ThreadPoolManager.getInstance().execute(() -> {
			boolean started = false;
			try {
				BEAT_READY.remove(anchor.beat());
				started = startPrepared(key, anchor, chain, null, null, metaId, false);
			} catch (RuntimeException e) {
				log.warn("Dynamic event meta pre-event {} could not start on {}: {}", chain.id, anchor.beat(), e.toString());
			} finally {
				LAUNCHING_KEYS.remove(key);
				STARTING.remove(anchor.beat());
				if (!started)
					EventMetaService.onPreEventFinished(metaId, key, false, System.currentTimeMillis());
			}
		});
	}

	static void launchMetaBoss(long key, EventMeta meta) {
		var anchor = new DynamicEvent.Anchor(meta.map, 1, meta.faction(), meta.bossLevel, 0, meta.landmark,
			"meta-boss:" + meta.id, meta.landmark, meta.spot(), List.of(meta.spot()));
		if (!STARTING.add(anchor.beat())) {
			LAUNCHING_KEYS.remove(key);
			EventMetaService.onBossFinished(meta.id, false, System.currentTimeMillis());
			return;
		}
		LAUNCHING_KEYS.add(key);
		ThreadPoolManager.getInstance().execute(() -> {
			boolean started = false;
			try {
				EventSpawns.Pool pool = EventSpawns.metaBossPool(meta);
				if (pool == null)
					log.warn("Dynamic event meta {} could not build pool for boss NPC {}", meta.id, meta.bossNpcId);
				else
					started = startPrepared(key, anchor, meta.bossChain(), null, pool, meta.id, true);
			} catch (RuntimeException e) {
				log.warn("Dynamic event meta boss {} could not start on {}: {}", meta.id, meta.map, e.toString());
			} finally {
				LAUNCHING_KEYS.remove(key);
				STARTING.remove(anchor.beat());
				if (!started)
					EventMetaService.onBossFinished(meta.id, false, System.currentTimeMillis());
			}
		});
	}

	/** Clamped preparation countdown before Stage 1 begins (0 disables prep). */
	static int prepSeconds(int configured, boolean nearby) {
		return Math.clamp(configured, 0, nearby ? 120 : 300);
	}

	static String roadAnnouncement(String road, int mapId, DynamicEvent.Spot spot, String title, String wardenName, int prepSeconds) {
		String link = posLink(road, mapId, spot);
		if (prepSeconds > 0)
			return "Scouts report trouble on " + link + ": " + title + " begins in " + EventTracker.clock(prepSeconds * 1000L)
				+ " — rally to " + (wardenName == null || wardenName.isBlank() ? "the Road Warden" : wardenName) + "!";
		return "Scouts report trouble on " + link + ": " + title + " has begun.";
	}

	private static boolean launch(DynamicEvent.Anchor anchor, EventChain chain, EventWorld.Hold hold, boolean announceRoad, int prepSeconds) {
		if (!STARTING.add(anchor.beat()))
			return false;
		ThreadPoolManager.getInstance().execute(() -> {
			try {
				startPrepared(allocateKey(), anchor, chain, hold, null, null, false, announceRoad, prepSeconds);
			} catch (RuntimeException e) {
				log.warn("Dynamic event {} could not start on {}: {}", chain.id, anchor.beat(), e.toString());
				if (hold != null)
					hold.retaking = false;
			} finally {
				STARTING.remove(anchor.beat());
			}
		});
		return true;
	}

	private static boolean startPrepared(long key, DynamicEvent.Anchor anchor, EventChain chain, EventWorld.Hold hold,
			EventSpawns.Pool preparedPool, String metaId, boolean metaBoss) {
		return startPrepared(key, anchor, chain, hold, preparedPool, metaId, metaBoss, false, 0);
	}

	private static boolean startPrepared(long key, DynamicEvent.Anchor anchor, EventChain chain, EventWorld.Hold hold,
			EventSpawns.Pool preparedPool, String metaId, boolean metaBoss, boolean announceRoad, int prepSeconds) {
		long now = System.currentTimeMillis();
		EventSpawns.Pool pool = preparedPool != null ? preparedPool : hold != null ? hold.pool : EventSpawns.pool(anchor, chain.preferredRaces());
		if (pool == null) {
			if (anchor.warden() > 0)
				BEAT_READY.put(anchor.beat(), now + DynamicEventConfig.BEAT_COOLDOWN_MINUTES * 60_000L);
			log.info("Dynamic event {} skipped on {}: no native monsters of level {} near the road", chain.id, anchor.beat(), anchor.level());
			return false;
		}
		if (anchor.warden() > 0) {
			Player warden = World.getInstance().getPlayer(anchor.warden());
			if (hold == null && (warden == null || warden.isDead()) || BY_BOT.containsKey(anchor.warden())) {
				if (hold != null)
					hold.retaking = false;
				return false;
			}
		}
		var event = new DynamicEvent(key, chain, anchor, pool, now);
		event.hold = hold;
		event.metaId = metaId;
		event.metaBoss = metaBoss;
		synchronized (event) {
			if (anchor.warden() > 0) {
				BY_BOT.put(anchor.warden(), event);
				BEAT_READY.put(anchor.beat(), Long.MAX_VALUE);
				Player anchorWarden = World.getInstance().getPlayer(anchor.warden());
				if (anchorWarden != null)
					bots.joined(event, anchorWarden);
			}
			RUNNING.put(event.key, event);
			STARTED.incrementAndGet();
			log.info("Dynamic event {} '{}' started {} on {} (map {}, level {}, enemy {}, leader {}, prep {}s)", event.key, chain.title,
				metaBoss ? "as World Boss" : hold != null ? "by players at the held road" : "by Warden " + anchor.wardenName(), anchor.road(), anchor.map(), anchor.level(), pool.enemy(),
				pool.boss() == null ? "none" : pool.boss().getName(), prepSeconds);
			if (prepSeconds > 0)
				enterPrep(event, now, prepSeconds, announceRoad);
			else {
				if (announceRoad)
					announceRoadEvent(event, 0);
				enter(event, chain.stage(chain.first), now, audience(event));
			}
		}
		return true;
	}

	private static List<String> recruitAllies(DynamicEvent e, int recruitCap) {
		int room = Math.max(0, recruitCap - e.recruits.size());
		var newWardens = new ArrayList<String>();
		if (room > 0)
			for (Player bot : bots.recruit(e, room))
				if (BY_BOT.putIfAbsent(bot.getObjectId(), e) == null) {
					e.recruits.add(bot.getObjectId());
					if (com.aionemu.gameserver.services.playerbot.PlayerBotRoadDuty.publicWarden(bot))
						newWardens.add(bot.getName());
					bots.joined(e, bot);
				}
		return newWardens;
	}

	/** Guild Wars 2–style preparation window: the Warden halts patrol, rallies defenders and counts down before Stage 1 spawns. */
	private static void enterPrep(DynamicEvent e, long now, int prepSeconds, boolean announceRoad) {
		e.preparing = true;
		e.prepHalfSaid = false;
		e.prepStarted = now;
		e.prepEnds = now + prepSeconds * 1000L;
		e.prepSeconds = prepSeconds;
		e.stageEnds = e.prepEnds;
		var newWardens = recruitAllies(e, Math.max(6, DynamicEventConfig.BOT_RECRUIT_MAX));
		EventNarration.gesture(e, EmotionId.POINT);
		if (announceRoad)
			announceRoadEvent(e, prepSeconds);
		var audience = audience(e);
		if (!audience.isEmpty()) {
			String clock = EventTracker.clock(prepSeconds * 1000L);
			EventNarration.say(e, "warden|Trouble ahead on " + e.anchor.road() + "! Rally here — " + e.chain.title + " begins in " + clock + "!", audience);
			if (!newWardens.isEmpty())
				for (Player p : audience)
					PacketSendUtility.sendMessage(p, "[Event] Road Wardens legion reinforcement: " + String.join(", ", newWardens)
						+ (newWardens.size() == 1 ? " marches" : " march") + " to assist " + e.anchor.wardenName() + "!");
			for (Player p : audience)
				if (e.joined.add(p.getObjectId())) {
					PacketSendUtility.sendPacket(p, new SM_MESSAGE(0, null, "Event Preparing Nearby: " + e.chain.title + " (" + clock + ")", ChatType.BRIGHT_YELLOW_CENTER));
					PacketSendUtility.sendMessage(p, "[Event] Event preparing nearby: " + EventTracker.headline(e) + " at " + posLink(e.anchor.road(), e.anchor.map(), e.spot) + ". " + EventTracker.progress(e, now));
				}
			EventJournal.sync(e, audience, now);
		}
	}

	// ----- stages -----

	private static void enter(DynamicEvent e, EventChain.Stage s, long now, Collection<Player> audience) {
		despawnLeftovers(e);
		e.preparing = false;
		e.stage = s;
		e.stageStarted = now;
		e.stageEnds = now + s.seconds * 1000L;
		e.defeated = e.quartersSaid = e.phase = e.ambushes = 0;
		e.pending = e.spawnFailures = e.phaseTotal = 0;
		e.boss = 0;
		e.bossLowestHp = 100;
		e.defendTarget = 0;
		e.leaderDown = e.shielded = e.defendDown = e.rescueEscorting = e.captureContested = e.awaitingArrival = false;
		e.bossTimerExtended = e.bossAssaultLive = false;
		e.bossRallySince = 0;
		e.lastBossReinforceAt = now;
		e.goal = null;
		e.nextWaveAt = e.nextAutoWorkAt = 0;
		e.phaseAdds.clear();
		e.bossScaling = null;
		e.adoptedBoss = false;
		e.nextRescale = now + RESCALE_MS;
		e.contributions.values().forEach(c -> c.stage = 0);
		DynamicEvent.Spot oldSpot = e.spot;
		if (s.monsters() != EventChain.Rating.NORMAL)
			e.spot = e.pool.camp();
		int recruitCap = e.metaBoss ? DynamicEventConfig.META_BOT_RECRUIT_MAX
			: s.kind() == EventChain.Type.BOSS ? Math.max(6, DynamicEventConfig.BOT_RECRUIT_MAX + 2) : Math.max(6, DynamicEventConfig.BOT_RECRUIT_MAX);
		var newWardens = recruitAllies(e, recruitCap);
		double participants = participantsNow(e, audience);
		switch (s.kind()) {
			case KILL -> {
				// A retake begins with the guards still standing on the held road.
				if (e.hold != null && s.id.equals(e.chain.first))
					for (int id : EventWorld.standing(e.hold))
						if (World.getInstance().findVisibleObject(id) instanceof Npc guard) {
							track(e, guard);
							Creature target = target(e);
							if (target != null)
								guard.getAggroList().addHate(target, 100);
						}
				e.required = DynamicEvent.liveRequired(DynamicEvent.scaled(s.count, s.perParticipant, participants), 0, e.alive.size());
				e.pending = e.required - e.alive.size();
				wave(e, participants);
			}
			case ESCORT -> e.required = 1;
			case BOSS -> {
				e.required = 1;
				if (!e.metaBoss && !defendersNearSpot(e, e.pool.camp(), audience, 28)) {
					e.awaitingArrival = true;
				} else {
					spawnOrAdoptBoss(e, participants, now);
				}
				announceBossOnMap(e);
			}
			case DESTROY -> {
				e.required = DynamicEvent.scaled(s.count, s.perParticipant, participants);
				e.pending = e.required;
				spawnDestroyWave(e, s);
				reinforce(e, e.spot, 10, Math.min(4, DynamicEvent.scaled(s.wave, 0, participants)));
				e.nextWaveAt = now + 30_000;
			}
			case DEFEND -> {
				e.required = s.seconds;
				int objId = EventSpawns.defendTemplateId(s.object, e.anchor.race());
				if (objId > 0) {
					Npc obj = EventSpawns.spawnObject(e.anchor, objId, e.spot, 3);
					if (obj == null) {
						log.warn("Dynamic event {}: defend objective {} could not appear near {}, {}", e.key, objId, e.spot.x(), e.spot.y());
						e.stageEnds = now;
					} else {
						int desiredHp = Math.round(EventSpawns.referenceHp(e.pool, e.anchor.level()) * 8f
							* EventSpawns.bossHealth(participants, 20, 300));
						float mult = EventSpawns.hpMultiplier(obj.getLifeStats().getMaxHp(), desiredHp);
						if (mult > 1.05f)
							EventSpawns.scale(obj, mult, 1f);
						e.defendTarget = obj.getObjectId();
						BY_DEFEND.put(obj.getObjectId(), e);
					}
				}
				reinforce(e, e.spot, 16, DynamicEvent.scaled(s.wave, s.perParticipant, participants));
				e.nextWaveAt = now + 25_000;
			}
			case RESCUE -> {
				if (s.monsters() == EventChain.Rating.NORMAL && e.spot.distance(e.anchor.start().x(), e.anchor.start().y(), e.anchor.start().z()) <= 25
					&& e.anchor.start().distance(e.pool.camp().x(), e.pool.camp().y(), e.pool.camp().z()) > 25) {
					e.spot = e.pool.camp();
					e.goal = e.anchor.start();
				} else {
					e.goal = e.spot.distance(e.anchor.start().x(), e.anchor.start().y(), e.anchor.start().z()) > 25 ? e.anchor.start() : e.pool.camp();
				}
				e.required = DynamicEvent.scaled(s.count, s.perParticipant, participants);
				spawnCollectibles(e, s, e.required, true);
				reinforce(e, e.spot, 10, DynamicEvent.scaled(s.wave, s.perParticipant, participants));
				e.nextAutoWorkAt = now + 8_000;
			}
			case CAPTURE -> {
				e.required = s.count;
				reinforce(e, e.spot, 12, DynamicEvent.scaled(s.wave, s.perParticipant, participants));
				e.nextWaveAt = now + 30_000;
			}
			case COLLECT -> {
				e.required = DynamicEvent.scaled(s.count, s.perParticipant, participants);
				spawnCollectibles(e, s, Math.max(4, s.wave + 2), false);
				reinforce(e, e.spot, 12, Math.min(4, DynamicEvent.scaled(s.wave, 0, participants)));
				e.nextWaveAt = now + 35_000;
				e.nextAutoWorkAt = now + 8_000;
			}
		}
		var startAudience = new LinkedHashMap<Integer, Player>();
		for (Player p : audience)
			startAudience.put(p.getObjectId(), p);
		for (int id : List.copyOf(e.shown.keySet())) {
			Player p = World.getInstance().getPlayer(id);
			if (p != null && p.isOnline() && p.isSpawned() && p.getWorldId() == e.anchor.map() && p.getInstanceId() == e.anchor.instance()
				&& (oldSpot.distance(p.getX(), p.getY(), p.getZ()) <= 120 || e.spot.distance(p.getX(), p.getY(), p.getZ()) <= 120)) {
				startAudience.putIfAbsent(id, p);
				e.shown.put(id, now);
			}
		}
		if (!e.awaitingArrival)
			EventNarration.say(e, s.say.start, startAudience.values());
		else
			notice(e, EventNarration.render(e, "Advance to the enemy camp {place} with {warden} to confront {boss}!"), startAudience.values());
		if (!newWardens.isEmpty())
			for (Player p : startAudience.values())
				PacketSendUtility.sendMessage(p, "[Event] Road Wardens legion reinforcement: " + String.join(", ", newWardens)
					+ (newWardens.size() == 1 ? " marches" : " march") + " to assist " + e.anchor.wardenName() + "!");
		EventNarration.gesture(e, EmotionId.POINT);
		for (Player p : startAudience.values())
			PacketSendUtility.sendMessage(p, "[Event] " + EventTracker.headline(e) + ": " + EventTracker.progress(e, now));
	}

	private static boolean defendersNearSpot(DynamicEvent e, DynamicEvent.Spot spot, Collection<Player> audience, double range) {
		if (spot == null)
			return true;
		for (Player p : audience)
			if (p != null && p.isOnline() && p.isSpawned() && !p.isDead() && spot.distance(p.getX(), p.getY(), p.getZ()) <= range)
				return true;
		Player warden = e.anchor.warden() > 0 ? World.getInstance().getPlayer(e.anchor.warden()) : null;
		if (warden != null && warden.isSpawned() && !warden.isDead() && spot.distance(warden.getX(), warden.getY(), warden.getZ()) <= range)
			return true;
		for (int id : e.recruits) {
			Player bot = World.getInstance().getPlayer(id);
			if (bot != null && bot.isSpawned() && !bot.isDead() && spot.distance(bot.getX(), bot.getY(), bot.getZ()) <= range)
				return true;
		}
		return false;
	}

	private static void spawnOrAdoptBoss(DynamicEvent e, double participants, long now) {
		Npc boss = null;
		boolean humanClose = audience(e).stream().anyMatch(p -> !p.isDead() && e.pool.camp().distance(p.getX(), p.getY(), p.getZ()) <= 24);
		boolean assaultLive = humanClose;
		if (e.pool.boss() != null) {
			boss = EventSpawns.findExistingBoss(e.anchor, e.pool.boss().getTemplateId(), e.pool.camp(), e.metaBoss ? 120 : 45,
				npc -> BY_MONSTER.containsKey(npc.getObjectId()));
			if (boss != null) {
				e.adoptedBoss = true;
				boolean hasAggro = boss.getAggroList().stream().findAny().isPresent();
				if (!hasAggro)
					boss.getLifeStats().setCurrentHpPercent(100);
				else
					assaultLive = true;
				if (assaultLive) {
					Creature t = target(e);
					if (t != null && !t.isDead())
						boss.getAggroList().addHate(t, 100);
				}
			}
		}
		if (boss == null && e.pool.boss() != null) {
			e.adoptedBoss = false;
			boss = EventSpawns.spawn(e.anchor, e.pool.boss(), e.pool.camp(), 0, assaultLive ? target(e) : null);
		}
		if (boss == null) {
			log.warn("Dynamic event {}: leader {} could not appear at the camp", e.key, e.pool.boss() == null ? "none" : e.pool.boss().getTemplateId());
			e.stageEnds = now; // resolves as a failure on the next tick
		} else {
			var rating = e.pool.boss().getRating();
			EVENT_BOSSES.add(boss.getObjectId());
			WorldMobScaler.suspend(boss);
			float hpMult = bossHealth(e, rating, participants);
			float dmgMult = bossDamage(e, rating);
			e.bossScaling = EventSpawns.scale(boss, hpMult, dmgMult);
			track(e, boss);
			e.boss = boss.getObjectId();
			e.bossLowestHp = boss.getLifeStats().getHpPercentage();
			e.bossAssaultLive = assaultLive;
			e.bossRallySince = now;
		}
	}

	/** Pure check for whether a boss leashed/evaded and regenerated back above its triggered phase thresholds. */
	static boolean bossResetDetected(int currentPhase, boolean shielded, int lowestHp, int currentHp, boolean aggroEmpty, List<Integer> phases) {
		if (currentHp >= 95 && aggroEmpty && (currentPhase > 0 || shielded || lowestHp <= 85))
			return true;
		if (currentPhase > 0 && phases != null && !phases.isEmpty() && currentHp > phases.getFirst() + 10)
			return true;
		return false;
	}

	/** Guarantee a fair battle timer when players arrive at an undefeated boss (never 1:30 left on a full-HP boss). */
	static long bossGraceEnds(long stageEnds, long now, boolean bossStage, boolean alreadyExtended, int bossHpPercent, int humanCount, long minRemainingMs) {
		if (!bossStage || alreadyExtended || humanCount <= 0 || bossHpPercent < 80 || minRemainingMs <= 0)
			return stageEnds;
		long floor = now + minRemainingMs;
		return stageEnds < floor ? floor : stageEnds;
	}

	/** Bots rally together outside boss aggro instead of trickling in one by one; engages at once if a player attacks. */
	static boolean assaultReady(boolean alreadyLive, boolean humanEngaging, int readyBots, int totalAssignedBots, boolean hasFrontline, long rallyElapsedMs) {
		if (alreadyLive || humanEngaging)
			return true;
		int squad = Math.min(3, Math.max(1, totalAssignedBots));
		if (readyBots >= squad && (hasFrontline || rallyElapsedMs >= BOSS_RALLY_SOFT_MS))
			return true;
		return rallyElapsedMs >= BOSS_RALLY_MAX_MS && readyBots > 0;
	}

	/** Only solo, living, non-dueling players who have not opted out auto-join the temporary Boss Event Party. */
	static boolean autoJoinBossPartyAllowed(boolean bossStage, boolean finished, boolean humanInTeam, boolean humanDead, boolean humanDueling, boolean optedOut, int currentSize) {
		return bossStage && !finished && !humanInTeam && !humanDead && !humanDueling && !optedOut && currentSize < 6;
	}

	private static List<DynamicEvent.Spot> liveSpots(Set<Integer> ids) {
		var spots = new ArrayList<DynamicEvent.Spot>();
		for (int id : ids)
			if (World.getInstance().findVisibleObject(id) instanceof Npc npc && npc.isSpawned() && !npc.isDead())
				spots.add(new DynamicEvent.Spot(npc.getX(), npc.getY(), npc.getZ()));
		return spots;
	}

	private static void spawnDestroyWave(DynamicEvent e, EventChain.Stage s) {
		if (e.pending <= 0)
			return;
		int maxStanding = Math.max(3, s.wave);
		int need = Math.min(e.pending, maxStanding - e.targets.size());
		if (need <= 0)
			return;
		int templateId = EventSpawns.destroyTemplateId(s.object);
		int desiredHp = Math.max(400, Math.round(EventSpawns.referenceHp(e.pool, e.anchor.level()) * 2.2f));
		var existing = liveSpots(e.targets);
		int spawned = 0;
		for (int i = 0; i < need; i++) {
			Npc obj = EventSpawns.spawnObject(e.anchor, templateId, e.spot, 7.5f, existing);
			if (obj != null) {
				float mult = EventSpawns.hpMultiplier(obj.getLifeStats().getMaxHp(), desiredHp);
				if (mult > 1.05f)
					EventSpawns.scale(obj, mult, 1f);
				track(e, obj);
				e.targets.add(obj.getObjectId());
				existing.add(new DynamicEvent.Spot(obj.getX(), obj.getY(), obj.getZ()));
				spawned++;
			}
		}
		e.pending -= spawned;
		e.spawnFailures = spawned == 0 ? e.spawnFailures + 1 : 0;
	}

	private static void spawnCollectibles(DynamicEvent e, EventChain.Stage s, int targetPool, boolean captive) {
		int remaining = Math.max(0, e.required - e.defeated);
		int need = Math.min(targetPool, remaining) - e.objects.size();
		if (need <= 0)
			return;
		var existing = liveSpots(e.objects);
		int failures = 0;
		for (int i = 0; i < need; i++) {
			int templateId = captive ? EventSpawns.rescueTemplateId(e.defeated + e.objects.size() + i)
				: EventSpawns.collectTemplateId(s.object);
			Npc obj = EventSpawns.spawnObject(e.anchor, templateId, e.spot, 7.5f, existing);
			if (obj != null) {
				e.objects.add(obj.getObjectId());
				BY_OBJECT.put(obj.getObjectId(), e);
				existing.add(new DynamicEvent.Spot(obj.getX(), obj.getY(), obj.getZ()));
			} else
				failures++;
		}
		e.spawnFailures = failures == need && e.objects.isEmpty() ? e.spawnFailures + 1 : 0;
	}

	private static float bossHealth(DynamicEvent e, com.aionemu.gameserver.model.templates.npc.NpcRating rating, double participants) {
		if (e.metaBoss) {
			if (!DynamicEventConfig.META_BOSS_SCALING_ENABLED)
				return EventSpawns.leaderHealth(rating);
			return DynamicEventConfig.META_BOSS_HP_MULTIPLIER
				* EventSpawns.metaBossHealth(rating, participants, DynamicEventConfig.META_BOSS_HP_PER_PARTICIPANT, DynamicEventConfig.META_BOSS_HP_MAX);
		}
		if (!DynamicEventConfig.BOSS_SCALING_ENABLED)
			return EventSpawns.leaderHealth(rating);
		return EventSpawns.leaderHealth(rating) * DynamicEventConfig.BOSS_HP_MULTIPLIER
			* EventSpawns.bossHealth(participants, DynamicEventConfig.BOSS_HP_PER_PARTICIPANT, DynamicEventConfig.BOSS_HP_MAX);
	}

	private static float bossDamage(DynamicEvent e, com.aionemu.gameserver.model.templates.npc.NpcRating rating) {
		float base = EventSpawns.leaderDamage(rating);
		if (e.metaBoss)
			return DynamicEventConfig.META_BOSS_SCALING_ENABLED ? base * DynamicEventConfig.META_BOSS_DAMAGE_MULTIPLIER : base;
		return DynamicEventConfig.BOSS_SCALING_ENABLED ? base * DynamicEventConfig.BOSS_DAMAGE_MULTIPLIER : base;
	}

	/** Participants now, as Guild Wars 2 counts them: everyone around (players 1, answering bots by weight), capped by event size. */
	private static double participantsNow(DynamicEvent e, Collection<Player> audience) {
		int bots = 0;
		for (int id : e.recruits) {
			Player bot = World.getInstance().getPlayer(id);
			if (bot != null && bot.isSpawned() && !bot.isDead() && e.spot.distance(bot.getX(), bot.getY(), bot.getZ()) <= DynamicEventConfig.RADIUS)
				bots++;
		}
		boolean group = e.stage.group || e.stage.kind() == EventChain.Type.BOSS;
		return DynamicEvent.capped(DynamicEvent.participants(audience.size(), bots, DynamicEventConfig.BOT_WEIGHT_PERCENT), group, DynamicEventConfig.SCALE_CAP,
			DynamicEventConfig.GROUP_SCALE_CAP);
	}

	private static void track(DynamicEvent e, Npc npc) {
		e.alive.add(npc.getObjectId());
		BY_MONSTER.put(npc.getObjectId(), e);
	}

	/** Who the arrivals attack: the defended objective (in DEFEND), else the Warden while standing, else nearest player or bot. */
	private static Creature target(DynamicEvent e) {
		if (e.stage != null && e.stage.kind() == EventChain.Type.DEFEND && e.defendTarget != 0
			&& World.getInstance().findVisibleObject(e.defendTarget) instanceof Npc defendObj && defendObj.isSpawned() && !defendObj.isDead())
			return defendObj;
		Player warden = World.getInstance().getPlayer(e.anchor.warden());
		if (warden != null && warden.isSpawned() && !warden.isDead() && e.spot.distance(warden.getX(), warden.getY(), warden.getZ()) <= 50)
			return warden;
		Player near = audience(e).stream().min(Comparator.comparingDouble(p -> e.spot.distance(p.getX(), p.getY(), p.getZ()))).orElse(null);
		if (near != null)
			return near;
		for (int id : e.recruits) {
			Player bot = World.getInstance().getPlayer(id);
			if (bot != null && bot.isSpawned() && !bot.isDead() && e.spot.distance(bot.getX(), bot.getY(), bot.getZ()) <= 50)
				return bot;
		}
		return null;
	}

	/** The next wave of a KILL stage arrives once the last one is down. With a crowd some arrivals are Elites. */
	private static void wave(DynamicEvent e, double participants) {
		if (!e.alive.isEmpty() || e.pending <= 0)
			return;
		int size = Math.min(e.stage.wave, e.pending);
		boolean camp = e.stage.monsters() != EventChain.Rating.NORMAL;
		boolean distinctElites = e.pool.elite() != e.pool.normal();
		double eliteChance = EventSpawns.eliteChance(participants, DynamicEventConfig.ELITE_FROM);
		Creature target = target(e);
		var random = ThreadLocalRandom.current();
		int spawned = 0;
		for (int i = 0; i < size; i++) {
			boolean upgraded = e.stage.monsters() == EventChain.Rating.NORMAL && random.nextDouble() < eliteChance;
			var templates = e.stage.monsters() == EventChain.Rating.ELITE || upgraded && distinctElites ? e.pool.elite() : e.pool.normal();
			var template = templates.get(random.nextInt(templates.size()));
			DynamicEvent.Spot at;
			float spread;
			if (camp) {
				at = e.pool.campSpots().get(random.nextInt(e.pool.campSpots().size()));
				spread = 5;
			} else {
				var nearRoad = e.anchor.roadSpots().stream().filter(p -> e.spot.distance(p.x(), p.y(), p.z()) <= 35).toList();
				at = nearRoad.isEmpty() ? e.spot : nearRoad.get(random.nextInt(nearRoad.size()));
				spread = 6;
			}
			Npc npc = EventSpawns.spawn(e.anchor, template, at, spread, target);
			if (npc != null) {
				// A lieutenant (or a crowd's Elite) drawn from normal monsters gets veteran strength.
				if (e.stage.monsters() == EventChain.Rating.ELITE || upgraded)
					EventSpawns.scale(npc, EventSpawns.lieutenantHealth(template.getRating()), EventSpawns.lieutenantDamage(template.getRating()));
				track(e, npc);
				spawned++;
			}
		}
		// What could not arrive tries again next second. A stage whose ground refuses every spot fails instead of passing for free.
		e.pending -= spawned;
		e.spawnFailures = spawned == 0 ? e.spawnFailures + 1 : 0;
	}

	private static List<Integer> reinforce(DynamicEvent e, DynamicEvent.Spot near, float spread, int size) {
		var random = ThreadLocalRandom.current();
		Creature target = target(e);
		var arrived = new ArrayList<Integer>();
		for (int i = 0; i < size; i++) {
			Npc npc = EventSpawns.spawn(e.anchor, e.pool.normal().get(random.nextInt(e.pool.normal().size())), near, spread, target);
			if (npc != null) {
				track(e, npc);
				arrived.add(npc.getObjectId());
			}
		}
		return arrived;
	}

	/** Boss phase reinforcements, growing each phase like the Behemoth's portals (5, 9, 13): count x (phase + 1), scaled, at most 15. */
	static int phaseAdds(int count, int phase, int perParticipant, double participants) {
		return Math.min(15, DynamicEvent.scaled(Math.max(1, count) * (phase + 1), perParticipant, participants));
	}

	// ----- tick -----

	private static void tick() {
		long now = System.currentTimeMillis();
		FULL_CREDIT.values().removeIf(until -> until < now);
		EVENT_LOOTERS.values().removeIf(entry -> entry.until() < now);
		try {
			EventWorld.tick(now);
			EventMetaService.tick(now);
			schedules(now);
			ambient(now);
		} catch (RuntimeException error) {
			log.warn("Dynamic event world tick failed: {}", error.toString());
		}
		for (DynamicEvent e : RUNNING.values()) {
			try {
				synchronized (e) {
					if (!e.finished)
						step(e, now);
				}
			} catch (RuntimeException error) {
				log.warn("Dynamic event {} ended after an error", e.key, error);
				synchronized (e) {
					if (!e.finished)
						finish(e, false, now, List.of(), false);
				}
			}
		}
	}

	private static void step(DynamicEvent e, long now) {
		var audience = audience(e);
		for (Player p : audience)
			if (e.joined.add(p.getObjectId())) {
				if (e.preparing) {
					String left = EventTracker.clock(Math.max(0, e.prepEnds - now));
					PacketSendUtility.sendPacket(p, new SM_MESSAGE(0, null, "Event Preparing Nearby: " + e.chain.title + " (" + left + ")", ChatType.BRIGHT_YELLOW_CENTER));
					PacketSendUtility.sendMessage(p, "[Event] Event preparing nearby: " + EventTracker.headline(e) + " at " + posLink(e.anchor.road(), e.anchor.map(), e.spot) + ". " + EventTracker.progress(e, now));
				} else {
					// Guild Wars 2: "New Event Nearby" as a player comes within range of a running event.
					PacketSendUtility.sendPacket(p, new SM_MESSAGE(0, null, "New Event Nearby: " + EventTracker.headline(e), ChatType.BRIGHT_YELLOW_CENTER));
					PacketSendUtility.sendMessage(p, "[Event] New event nearby: " + EventTracker.headline(e) + " at " + posLink(e.anchor.road(), e.anchor.map(), focusSpot(e, p)) + ". " + EventTracker.progress(e, now));
				}
			}
		EventJournal.sync(e, audience, now);
		// Once started an event develops whether or not anyone attends; with nobody there the Warden and bots fight it out.
		Player warden = e.anchor.warden() > 0 ? World.getInstance().getPlayer(e.anchor.warden()) : null;
		boolean wardenStanding = warden != null && warden.isSpawned() && !warden.isDead();
		boolean protect = !e.preparing && e.stage != null && e.stage.protect;
		if (wardenStanding) {
			if (e.wardenDownSince != 0 || e.wardenReviveBeacon != 0)
				clearWardenReviveBeacon(e);
		} else if (warden != null && warden.isSpawned() && warden.isDead()) {
			if (e.wardenDownSince == 0) {
				e.wardenDownSince = now;
				Npc beacon = EventSpawns.spawnWardenReviveBeacon(e.anchor, new DynamicEvent.Spot(warden.getX(), warden.getY(), warden.getZ()));
				if (beacon != null) {
					e.wardenReviveBeacon = beacon.getObjectId();
					BY_REVIVE_BEACON.put(beacon.getObjectId(), e);
				}
				notice(e, warden.getName() + " has fallen! Click them or the aid beacon beside them within 6m to revive them!", audience);
			} else if (protect && now - e.wardenDownSince >= WARDEN_DOWN_GRACE_MS) {
				clearWardenReviveBeacon(e);
				end(e, false, now, audience);
				return;
			} else if (!protect && now - e.wardenDownSince >= 35_000L) {
				reviveFallenWarden(warden, null);
				clearWardenReviveBeacon(e);
				wardenStanding = !warden.isDead();
			}
		} else if (protect && !wardenStanding) {
			end(e, false, now, audience);
			return;
		}
		if (e.preparing) {
			if (!e.prepHalfSaid && e.prepSeconds >= 30 && e.prepEnds - now <= 15_000L && e.prepEnds - now > 0) {
				e.prepHalfSaid = true;
				if (!audience.isEmpty()) {
					EventNarration.say(e, "warden|Get ready! " + e.chain.title + " begins in 15 seconds!", audience);
					EventNarration.gesture(e, EmotionId.SALUTE);
				}
			}
			if (now >= e.prepEnds) {
				e.preparing = false;
				enter(e, e.chain.stage(e.chain.first), now, audience);
			}
			return;
		}
		e.alive.removeIf(id -> {
			boolean gone = !(World.getInstance().findVisibleObject(id) instanceof Npc npc) || !npc.isSpawned();
			if (gone && BY_MONSTER.remove(id, e)) {
				if (id == e.boss)
					EVENT_BOSSES.remove(id);
				e.phaseAdds.remove(id);
				if (e.targets.remove(id) || e.stage.kind() == EventChain.Type.KILL)
					e.pending++; // removed without dying (despawned): it comes back with the next wave
			}
			return gone;
		});
		e.objects.removeIf(id -> {
			boolean gone = !(World.getInstance().findVisibleObject(id) instanceof Npc npc) || !npc.isSpawned();
			if (gone)
				BY_OBJECT.remove(id, e);
			return gone;
		});
		rouse(e);
		double participants = participantsNow(e, audience);
		switch (e.stage.kind()) {
			case KILL -> {
				// Live scaling (Guild Wars 2 rescales at once as people arrive or leave), never below what is already done or standing.
				int target = DynamicEvent.scaled(e.stage.count, e.stage.perParticipant, participants);
				e.required = DynamicEvent.liveRequired(target, e.defeated, e.alive.size());
				e.pending = Math.max(0, e.required - e.defeated - e.alive.size());
				speakQuarters(e, (double) e.defeated / Math.max(1, e.required), audience);
				if (e.defeated >= e.required) {
					end(e, true, now, audience);
					return;
				}
				wave(e, participants);
				if (e.spawnFailures >= 10) {
					log.warn("Dynamic event {}: no ground for stage {} monsters near {}, {}", e.key, e.stage.id, e.spot.x(), e.spot.y());
					end(e, false, now, audience);
					return;
				}
			}
			case ESCORT -> {
				if (wardenStanding) {
					e.spot = new DynamicEvent.Spot(warden.getX(), warden.getY(), warden.getZ());
					// Objective credit: walking with the Warden counts toward the reward, as Guild Wars 2 credits objectives.
					for (Player p : audience) {
						var c = e.contributions.computeIfAbsent(p.getObjectId(), id -> new DynamicEvent.Contribution(id, false, p.getName()));
						if (c.stage < 60) {
							c.stage += 0.5;
							c.chain += 0.5;
						}
					}
					var camp = e.pool.camp();
					double total = Math.max(1, e.anchor.start().distance(camp.x(), camp.y(), camp.z()));
					double left = e.spot.distance(camp.x(), camp.y(), camp.z());
					if (left <= 10 && e.alive.isEmpty()) {
						end(e, true, now, audience);
						return;
					}
					double done = 1 - left / total;
					if (e.ambushes < e.stage.count && e.alive.isEmpty() && done >= (e.ambushes + 1d) / (e.stage.count + 1d)) {
						e.ambushes++;
						reinforce(e, e.spot, 8, DynamicEvent.scaled(e.stage.wave, e.stage.perParticipant, participants));
						String line = EventNarration.quarterLine(e.stage.say.progress, Math.min(3, e.ambushes));
						if (line != null)
							EventNarration.say(e, line, audience);
					}
				}
			}
			case DESTROY -> {
				int target = DynamicEvent.scaled(e.stage.count, e.stage.perParticipant, participants);
				e.required = DynamicEvent.liveRequired(target, e.defeated, e.targets.size());
				e.pending = Math.max(0, e.required - e.defeated - e.targets.size());
				speakQuarters(e, (double) e.defeated / Math.max(1, e.required), audience);
				if (e.defeated >= e.required) {
					end(e, true, now, audience);
					return;
				}
				spawnDestroyWave(e, e.stage);
				int guards = e.alive.size() - e.targets.size();
				if (now >= e.nextWaveAt && guards < e.stage.wave) {
					e.nextWaveAt = now + 30_000;
					reinforce(e, e.spot, 10, Math.min(3, e.stage.wave - guards));
				}
				if (e.spawnFailures >= 10) {
					log.warn("Dynamic event {}: no ground for destroy objects near {}, {}", e.key, e.spot.x(), e.spot.y());
					end(e, false, now, audience);
					return;
				}
			}
			case DEFEND -> {
				Npc defendObj = e.defendTarget == 0 ? null
					: World.getInstance().findVisibleObject(e.defendTarget) instanceof Npc n && n.isSpawned() && !n.isDead() ? n : null;
				if (e.defendDown || e.defendTarget != 0 && defendObj == null) {
					end(e, false, now, audience);
					return;
				}
				e.defeated = (int) Math.clamp((now - e.stageStarted) / 1000L, 0, Math.max(1, e.required));
				for (Player p : audience) {
					var c = e.contributions.computeIfAbsent(p.getObjectId(), id -> new DynamicEvent.Contribution(id, false, p.getName()));
					if (c.stage < 40) {
						c.stage += 0.5;
						c.chain += 0.5;
					}
				}
				speakQuarters(e, (double) e.defeated / Math.max(1, e.required), audience);
				if (now >= e.stageEnds) {
					end(e, true, now, audience);
					return;
				}
				int desired = Math.min(12, Math.max(e.stage.wave, DynamicEvent.scaled(e.stage.wave, e.stage.perParticipant, participants)));
				if (now >= e.nextWaveAt && e.alive.size() < desired) {
					e.nextWaveAt = now + 25_000;
					reinforce(e, e.spot, 16, Math.max(1, desired - e.alive.size()));
				}
			}
			case RESCUE -> {
				if (!e.rescueEscorting) {
					if (e.defeated >= e.required) {
						e.rescueEscorting = true;
						for (int id : List.copyOf(e.objects)) {
							BY_OBJECT.remove(id, e);
							if (World.getInstance().findVisibleObject(id) instanceof Npc npc && npc.isSpawned())
								npc.getController().delete();
						}
						e.objects.clear();
						notice(e, EventNarration.render(e, "All captives are free! Escort {warden} back to safety."), audience);
					} else {
						spawnCollectibles(e, e.stage, e.required, true);
						boolean humanNear = audience.stream().anyMatch(p -> e.spot.distance(p.getX(), p.getY(), p.getZ()) <= 35);
						boolean assistObject = !humanNear || e.objects.size() > 1 && e.defeated + 1 < e.required;
						if (assistObject && e.alive.isEmpty() && wardenStanding && now >= e.nextAutoWorkAt && !e.objects.isEmpty())
							autoWorkObject(e, warden, humanNear, now);
						if (e.spawnFailures >= 10) {
							end(e, false, now, audience);
							return;
						}
					}
				} else {
					var dest = e.goal != null ? e.goal : e.anchor.start();
					if (wardenStanding)
						e.spot = new DynamicEvent.Spot(warden.getX(), warden.getY(), warden.getZ());
					for (Player p : audience) {
						var c = e.contributions.computeIfAbsent(p.getObjectId(), id -> new DynamicEvent.Contribution(id, false, p.getName()));
						if (c.stage < 60) {
							c.stage += 0.5;
							c.chain += 0.5;
						}
					}
					double total = Math.max(1, e.pool.camp().distance(dest.x(), dest.y(), dest.z()));
					double left = wardenStanding ? e.spot.distance(dest.x(), dest.y(), dest.z())
						: audience.stream().mapToDouble(p -> dest.distance(p.getX(), p.getY(), p.getZ())).min().orElse(Double.MAX_VALUE);
					if (left <= 10 && e.alive.isEmpty()) {
						end(e, true, now, audience);
						return;
					}
					double done = Math.clamp(1 - left / total, 0, 1);
					if (e.ambushes == 0 && e.alive.isEmpty() && done >= 0.45) {
						e.ambushes = 1;
						reinforce(e, e.spot, 8, DynamicEvent.scaled(e.stage.wave, e.stage.perParticipant, participants));
						String line = EventNarration.quarterLine(e.stage.say.progress, 2);
						if (line != null)
							EventNarration.say(e, line, audience);
					}
				}
			}
			case CAPTURE -> {
				int defenders = 0;
				for (Player p : audience)
					if (e.spot.distance(p.getX(), p.getY(), p.getZ()) <= 20)
						defenders++;
				if (wardenStanding && e.spot.distance(warden.getX(), warden.getY(), warden.getZ()) <= 20)
					defenders++;
				for (int id : e.recruits) {
					Player bot = World.getInstance().getPlayer(id);
					if (bot != null && bot.isSpawned() && !bot.isDead() && e.spot.distance(bot.getX(), bot.getY(), bot.getZ()) <= 20)
						defenders++;
				}
				int attackers = 0;
				for (int id : e.alive)
					if (World.getInstance().findVisibleObject(id) instanceof Npc npc && npc.isSpawned() && !npc.isDead()
						&& e.spot.distance(npc.getX(), npc.getY(), npc.getZ()) <= 20)
						attackers++;
				e.captureContested = attackers > 0;
				int delta = DynamicEvent.captureDelta(defenders, attackers);
				e.defeated = Math.clamp(e.defeated + delta, 0, Math.max(1, e.required));
				if (delta > 0)
					for (Player p : audience)
						if (e.spot.distance(p.getX(), p.getY(), p.getZ()) <= 20) {
							var c = e.contributions.computeIfAbsent(p.getObjectId(), id -> new DynamicEvent.Contribution(id, false, p.getName()));
							if (c.stage < 80) {
								c.stage += 1.5;
								c.chain += 1.5;
							}
						}
				speakQuarters(e, (double) e.defeated / Math.max(1, e.required), audience);
				if (e.defeated >= e.required) {
					end(e, true, now, audience);
					return;
				}
				if (now >= e.nextWaveAt && e.alive.isEmpty()) {
					e.nextWaveAt = now + 30_000;
					reinforce(e, e.spot, 12, DynamicEvent.scaled(e.stage.wave, e.stage.perParticipant, participants));
				}
			}
			case COLLECT -> {
				int target = DynamicEvent.scaled(e.stage.count, e.stage.perParticipant, participants);
				e.required = DynamicEvent.liveRequired(target, e.defeated, e.objects.size());
				speakQuarters(e, (double) e.defeated / Math.max(1, e.required), audience);
				if (e.defeated >= e.required) {
					end(e, true, now, audience);
					return;
				}
				spawnCollectibles(e, e.stage, Math.max(4, e.stage.wave + 2), false);
				boolean humanNear = audience.stream().anyMatch(p -> e.spot.distance(p.getX(), p.getY(), p.getZ()) <= 35);
				boolean assistObject = !humanNear || e.objects.size() > 1 && e.defeated + 1 < e.required;
				if (assistObject && e.alive.isEmpty() && wardenStanding && now >= e.nextAutoWorkAt && !e.objects.isEmpty())
					autoWorkObject(e, warden, humanNear, now);
				if (now >= e.nextWaveAt && e.alive.isEmpty()) {
					e.nextWaveAt = now + 35_000;
					reinforce(e, e.spot, 12, Math.min(4, DynamicEvent.scaled(e.stage.wave, 0, participants)));
				}
				if (e.spawnFailures >= 10 && e.objects.isEmpty()) {
					log.warn("Dynamic event {}: no ground for collectibles near {}, {}", e.key, e.spot.x(), e.spot.y());
					end(e, false, now, audience);
					return;
				}
			}
			case BOSS -> {
				if (e.awaitingArrival) {
					if (now - e.stageStarted < 180_000L)
						e.stageEnds = Math.max(e.stageEnds, now + e.stage.seconds * 1000L);
					if (defendersNearSpot(e, e.pool.camp(), audience, 28) || now - e.stageStarted >= 90_000L) {
						e.awaitingArrival = false;
						e.stageEnds = now + e.stage.seconds * 1000L;
						spawnOrAdoptBoss(e, participants, now);
						EventNarration.say(e, e.stage.say.start, audience);
					}
					break;
				}
				if (e.leaderDown) {
					end(e, true, now, audience);
					return;
				}
				Npc boss = World.getInstance().findVisibleObject(e.boss) instanceof Npc n ? n : null;
				if (boss == null || !boss.isSpawned()) {
					end(e, false, now, audience); // the leader left the world without being defeated
					return;
				}
				syncBossEventParty(e, audience, now);
				if (now >= e.nextRescale) {
					e.nextRescale = now + RESCALE_MS;
					var rating = e.pool.boss().getRating();
					EventSpawns.rescale(boss, e.bossScaling, bossHealth(e, rating, participants));
				}
				int hp = boss.getLifeStats().getHpPercentage();
				if (bossResetDetected(e.phase, e.shielded, e.bossLowestHp, hp, boss.getAggroList().stream().findAny().isEmpty(), e.stage.phases)) {
					e.phase = 0;
					e.quartersSaid = 0;
					e.bossLowestHp = 100;
					e.phaseTotal = 0;
					e.bossAssaultLive = false;
					e.bossRallySince = now;
					e.bossTimerExtended = false;
					if (e.shielded) {
						e.shielded = false;
						boss.overrideNpcType(null);
					}
					for (int addId : List.copyOf(e.phaseAdds)) {
						BY_MONSTER.remove(addId, e);
						e.alive.remove(addId);
						if (World.getInstance().findVisibleObject(addId) instanceof Npc addNpc && addNpc.isSpawned() && !addNpc.isDead())
							addNpc.getController().delete();
					}
					e.phaseAdds.clear();
					notice(e, EventNarration.render(e, "{boss} has reset and restored its defenses!"), audience);
				}
				long extendedEnds = bossGraceEnds(e.stageEnds, now, true, e.bossTimerExtended, hp, audience.size(), BOSS_FRESH_GRACE_MS);
				if (extendedEnds > e.stageEnds) {
					e.stageEnds = extendedEnds;
					e.bossTimerExtended = true;
					notice(e, EventNarration.render(e, "Reinforcements arrived — battle timer extended to " + EventTracker.clock(e.stageEnds - now) + "!"), audience);
				}
				if (!e.bossAssaultLive) {
					boolean humanEngaging = hp < 99
						|| boss.getAggroList().stream().anyMatch(a -> a.getAttacker() != null && a.getAttacker().getMaster() instanceof Player p && !p.isPlayerBot())
						|| audience.stream().anyMatch(p -> !p.isDead() && PositionUtil.isInRange(p, boss, 24));
					DynamicEvent.Spot rally = e.rallySpot();
					int assignedLiving = 0, readyBots = 0;
					boolean hasFrontline = false;
					for (int botId : e.participantBotIds()) {
						Player ally = World.getInstance().getPlayer(botId);
						if (ally == null || !ally.isSpawned() || ally.isDead() || ally.getWorldId() != e.anchor.map() || ally.getInstanceId() != e.anchor.instance())
							continue;
						assignedLiving++;
						if ((rally != null && rally.distance(ally.getX(), ally.getY(), ally.getZ()) <= 18) || PositionUtil.isInRange(ally, boss, 35)) {
							readyBots++;
							if (PlayerBotDynamicEvents.frontlineRole(ally))
								hasFrontline = true;
						}
					}
					if (assaultReady(false, humanEngaging, readyBots, assignedLiving, hasFrontline, now - e.bossRallySince)) {
						e.bossAssaultLive = true;
						if (readyBots >= 2 && !audience.isEmpty())
							notice(e, "Defenders have rallied (" + readyBots + " allies) — engaging " + e.pool.boss().getName() + " together!", audience);
					}
				}
				reinforceBossSquad(e, now);
				e.bossLowestHp = Math.min(e.bossLowestHp, hp);
				if (e.shielded) {
					if (e.phaseAdds.isEmpty()) {
						e.shielded = false;
						boss.overrideNpcType(null);
						notice(e, EventNarration.render(e, "{boss}'s shield breaks! Strike now!"), audience);
					}
				} else {
					speakQuarters(e, (100 - hp) / 100.0, audience);
					if (e.phase < e.stage.phases.size() && hp <= e.stage.phases.get(e.phase)) {
						EventNarration.say(e, e.stage.say.phase.get(e.phase), audience);
						var adds = reinforce(e, e.pool.camp(), 8, phaseAdds(e.stage.count, e.phase, e.stage.perParticipant, participants));
						e.phase++;
						if (!adds.isEmpty()) {
							// Guild Wars 2's Shadow Behemoth: untargetable until its portals fall. Ours: shielded until its reinforcements fall.
							e.shielded = true;
							e.phaseAdds.addAll(adds);
							e.phaseTotal = adds.size();
							boss.overrideNpcType(CreatureType.INVULNERABLE);
							notice(e, EventNarration.render(e, "{boss} is shielded! Defeat its reinforcements to break the shield."), audience);
						}
					}
				}
			}
		}
		if (now >= e.stageEnds)
			end(e, false, now, audience);
	}

	private static void notice(DynamicEvent e, String text, Collection<Player> audience) {
		for (Player p : audience) {
			PacketSendUtility.sendPacket(p, new SM_MESSAGE(0, null, text, ChatType.BRIGHT_YELLOW_CENTER));
			PacketSendUtility.sendMessage(p, "[Event] " + text);
		}
	}

	/** A monster hears its target only once its known list holds it, a moment after spawning: idle ones are sent again. */
	private static void rouse(DynamicEvent e) {
		Creature target = null;
		boolean holdBoss = e.bossRallyHold();
		for (int id : e.alive)
			if (!e.targets.contains(id) && !(holdBoss && id == e.boss) && World.getInstance().findVisibleObject(id) instanceof Npc npc && npc.isSpawned() && !npc.isDead() && npc.getAggroList().stream().findAny().isEmpty()) {
				if (target == null && (target = target(e)) == null)
					return;
				npc.getAggroList().addHate(target, 100);
			}
	}

	private static String posLink(String label, int mapId, DynamicEvent.Spot spot) {
		return spot == null ? label : ChatUtil.position(label, mapId, spot.x(), spot.y(), spot.z());
	}

	private static void announceBossOnMap(DynamicEvent e) {
		if (e.metaBoss || e.pool == null || e.pool.boss() == null)
			return;
		String bossName = e.pool.boss().getName();
		String link = posLink(bossName, e.anchor.map(), focusSpot(e));
		String msg = "[Event] " + bossName + " has appeared at " + link + " (" + e.anchor.road() + ")! Check the red circle on your map (M).";
		for (Player p : World.getInstance().getAllPlayers())
			if (!p.isPlayerBot() && p.isOnline() && p.isSpawned() && p.getWorldId() == e.anchor.map() && p.getRace() == e.anchor.race())
				PacketSendUtility.sendMessage(p, msg);
	}

	private static void reinforceBossSquad(DynamicEvent e, long now) {
		if (now - e.lastBossReinforceAt < 30_000L)
			return;
		int living = 0;
		for (int id : e.participantBotIds()) {
			Player bot = World.getInstance().getPlayer(id);
			if (bot != null && bot.isSpawned() && !bot.isDead() && bot.getWorldId() == e.anchor.map() && bot.getInstanceId() == e.anchor.instance())
				living++;
		}
		int cap = e.metaBoss ? DynamicEventConfig.META_BOT_RECRUIT_MAX : Math.max(6, DynamicEventConfig.BOT_RECRUIT_MAX + 2);
		int room = Math.max(0, cap - e.recruits.size());
		if (living >= 3 || room <= 0)
			return;
		e.lastBossReinforceAt = now;
		for (Player bot : bots.recruit(e, Math.min(room, 3)))
			if (BY_BOT.putIfAbsent(bot.getObjectId(), e) == null) {
				e.recruits.add(bot.getObjectId());
				bots.joined(e, bot);
			}
	}

	/** Solo humans entering a boss's red circle (65 m) auto-join a temporary native party with event bots; existing teams are untouched. */
	private static void syncBossEventParty(DynamicEvent e, Collection<Player> audience, long now) {
		PlayerGroup group = e.eventGroup;
		if (group != null && (group.isDisbanded() || group.size() <= 1)) {
			e.eventGroup = null;
			e.eventPartyHumans.clear();
			e.eventPartyAway.clear();
			group = null;
		}
		var inAudience = new HashSet<Integer>();
		for (Player p : audience)
			inAudience.add(p.getObjectId());
		for (int id : List.copyOf(e.eventPartyHumans)) {
			Player p = World.getInstance().getPlayer(id);
			if (group == null || !group.hasMember(id)) {
				e.eventPartyHumans.remove(id);
				e.eventPartyAway.remove(id);
				e.eventPartyDeclined.add(id);
			} else if (p != null && inAudience.contains(id)) {
				e.eventPartyAway.put(id, now);
			} else if (now - e.eventPartyAway.getOrDefault(id, now) > EventJournal.AWAY_MS) {
				e.eventPartyHumans.remove(id);
				e.eventPartyAway.remove(id);
				if (p != null && p.getPlayerGroup() == group) {
					PlayerGroupService.removePlayer(p);
					PacketSendUtility.sendMessage(p, "[Event] Left the boss assault party after moving away from the fight.");
				}
			}
		}
		group = e.eventGroup;
		if (group != null && (group.isDisbanded() || group.size() <= 1)) {
			e.eventGroup = null;
			e.eventPartyHumans.clear();
			e.eventPartyAway.clear();
			group = null;
		}
		var soloHumans = new ArrayList<Player>();
		for (Player p : audience) {
			if (e.spot.distance(p.getX(), p.getY(), p.getZ()) > 65.0)
				continue;
			if (autoJoinBossPartyAllowed(true, e.finished, p.isInTeam(), p.isDead(), DuelService.getInstance().isDueling(p),
				e.eventPartyDeclined.contains(p.getObjectId()), group == null ? 0 : group.size()))
				soloHumans.add(p);
		}
		if (group == null && soloHumans.isEmpty())
			return;
		var freeBots = new ArrayList<Player>();
		for (int id : e.participantBotIds()) {
			Player bot = World.getInstance().getPlayer(id);
			if (PlayerBotDynamicEvents.bossPartyEligible(bot) && bot.getWorldId() == e.anchor.map() && bot.getInstanceId() == e.anchor.instance()
				&& e.spot.distance(bot.getX(), bot.getY(), bot.getZ()) <= 120.0)
				freeBots.add(bot);
		}
		freeBots.sort(Comparator.comparingInt(PlayerBotDynamicEvents::bossPartyPriority)
			.thenComparingDouble(b -> e.spot.distance(b.getX(), b.getY(), b.getZ()))
			.thenComparingInt(Player::getObjectId));
		if (group == null) {
			Player firstHuman = soloHumans.getFirst();
			Player partner = !freeBots.isEmpty() ? freeBots.removeFirst() : soloHumans.size() >= 2 ? soloHumans.get(1) : null;
			if (partner == null)
				return;
			group = PlayerGroupService.createGroup(firstHuman, partner, TeamType.GROUP, 0);
			e.eventGroup = group;
			recordEventPartyHuman(e, firstHuman, now);
			if (!partner.isPlayerBot())
				recordEventPartyHuman(e, partner, now);
			soloHumans.remove(firstHuman);
			soloHumans.remove(partner);
		}
		for (Player h : soloHumans) {
			if (group.isDisbanded() || group.size() >= 6)
				break;
			if (!h.isInTeam()) {
				PlayerGroupService.addPlayer(group, h);
				recordEventPartyHuman(e, h, now);
			}
		}
		boolean hasHuman = group.getMembers().stream().anyMatch(m -> !m.isPlayerBot());
		if (!hasHuman) {
			disbandBossEventParty(e, null);
			return;
		}
		for (Player bot : freeBots) {
			if (group.isDisbanded() || group.size() >= 6)
				break;
			if (!bot.isInTeam())
				PlayerGroupService.addPlayer(group, bot);
		}
	}

	private static void recordEventPartyHuman(DynamicEvent e, Player human, long now) {
		e.eventPartyHumans.add(human.getObjectId());
		e.eventPartyAway.put(human.getObjectId(), now);
		PacketSendUtility.sendMessage(human, "[Event] Auto-joined the boss assault party. It disbands automatically when the fight ends (leave anytime to opt out).");
	}

	private static void disbandBossEventParty(DynamicEvent e, String reason) {
		PlayerGroup group = e.eventGroup;
		e.eventGroup = null;
		var trackedIds = List.copyOf(e.eventPartyHumans);
		e.eventPartyHumans.clear();
		e.eventPartyAway.clear();
		if (group == null || group.isDisbanded())
			return;
		for (Player m : List.copyOf(group.getMembers()))
			if (m.isPlayerBot() && m.getPlayerGroup() == group)
				PlayerGroupService.removePlayer(m);
		if (!group.isDisbanded())
			PlayerGroupService.disband(group);
		if (reason != null)
			for (int id : trackedIds) {
				Player p = World.getInstance().getPlayer(id);
				if (p != null && p.isOnline())
					PacketSendUtility.sendMessage(p, "[Event] " + reason);
			}
	}

	private static void autoWorkObject(DynamicEvent e, Player warden, boolean humanNear, long now) {
		Npc nearest = null;
		double best = 10.0;
		for (int id : e.objects) {
			if (World.getInstance().findVisibleObject(id) instanceof Npc npc && npc.isSpawned() && !npc.isDead()) {
				double d = PositionUtil.getDistance(warden, npc);
				if (d <= best) {
					best = d;
					nearest = npc;
				}
			}
		}
		if (nearest == null || !e.objects.remove(nearest.getObjectId()))
			return;
		BY_OBJECT.remove(nearest.getObjectId(), e);
		nearest.getController().delete();
		e.nextAutoWorkAt = now + (humanNear ? 14_000 : 6_000);
		advanceObject(e, warden);
	}

	private static void speakQuarters(DynamicEvent e, double fraction, Collection<Player> audience) {
		int quarter = (int) Math.min(3, Math.floor(fraction * 4));
		while (e.quartersSaid < quarter) {
			e.quartersSaid++;
			String line = EventNarration.quarterLine(e.stage.say.progress, e.quartersSaid);
			if (line != null)
				EventNarration.say(e, line, audience);
			for (Player p : audience)
				PacketSendUtility.sendMessage(p, "[Event] " + EventTracker.progress(e, System.currentTimeMillis()));
		}
	}

	// ----- schedules -----

	/** Minute slot of a schedule at this time of day, or -1 when this minute is not one of its times. */
	static int slot(int minuteOfDay, int everyMinutes, int atMinute) {
		return everyMinutes > 0 && Math.floorMod(minuteOfDay, everyMinutes) == atMinute ? minuteOfDay / everyMinutes : -1;
	}

	/** Chains with a schedule start at their times, like Guild Wars 2's world-boss timers, on each map where players are out on the roads. */
	private static void schedules(long now) {
		if (!DynamicEventConfig.ENABLED)
			return;
		int minute = LocalTime.now().toSecondOfDay() / 60;
		for (EventChain chain : EventCatalogue.chains()) {
			if (chain.schedule == null)
				continue;
			int slot = slot(minute, chain.schedule.everyMinutes, chain.schedule.atMinute);
			String key = LocalDate.now() + ":" + slot;
			if (slot < 0 || key.equals(SCHEDULED.put(chain.id, key)))
				continue;
			for (DynamicEvent.Anchor anchor : bots.scheduled(chain.minLevel, chain.maxLevel)) {
				if (EventWorld.held(anchor.beat()) || !admitted(anchor, now, true))
					continue;
				launch(anchor, chain, null, true, prepSeconds(DynamicEventConfig.PREP_SECONDS, false));
			}
		}
	}

	private static void announceRoadEvent(DynamicEvent e, int prepSeconds) {
		String text = roadAnnouncement(e.anchor.road(), e.anchor.map(), e.spot, e.chain.title, e.anchor.wardenName(), prepSeconds);
		for (Player p : World.getInstance().getAllPlayers())
			if (!p.isPlayerBot() && p.isOnline() && p.getWorldId() == e.anchor.map() && p.getRace() == e.anchor.race())
				PacketSendUtility.sendMessage(p, "[Event] " + text);
	}

	/** Whether an ambient road-event window is due now for an occupied map and race. */
	static boolean ambientDue(boolean enabled, int intervalMinutes, long now, Long nextAt) {
		return enabled && intervalMinutes > 0 && nextAt != null && now >= nextAt;
	}

	/** Starts periodic regular road events on maps with online players so zones feel lively even outside Warden sightings. */
	private static void ambient(long now) {
		if (!DynamicEventConfig.ENABLED || DynamicEventConfig.AMBIENT_INTERVAL_MINUTES <= 0) {
			NEXT_AMBIENT.clear();
			return;
		}
		if (now < nextAmbientScanAt)
			return;
		nextAmbientScanAt = now + AMBIENT_SCAN_MS;
		var byMapRace = new LinkedHashMap<String, List<DynamicEvent.Anchor>>();
		for (DynamicEvent.Anchor anchor : bots.ambientCandidates(1, 65))
			byMapRace.computeIfAbsent(anchor.map() + ":" + anchor.race(), k -> new ArrayList<>()).add(anchor);
		NEXT_AMBIENT.keySet().retainAll(byMapRace.keySet());
		long intervalMs = DynamicEventConfig.AMBIENT_INTERVAL_MINUTES * 60_000L;
		for (var entry : byMapRace.entrySet()) {
			String key = entry.getKey();
			Long nextAt = NEXT_AMBIENT.get(key);
			if (nextAt == null) {
				NEXT_AMBIENT.put(key, now + AMBIENT_WARMUP_MS);
				continue;
			}
			if (!ambientDue(true, DynamicEventConfig.AMBIENT_INTERVAL_MINUTES, now, nextAt) || !AMBIENT_STARTING.add(key))
				continue;
			NEXT_AMBIENT.put(key, now + Math.min(intervalMs, 60_000L));
			var candidates = List.copyOf(entry.getValue());
			int prep = prepSeconds(DynamicEventConfig.PREP_SECONDS, false);
			ThreadPoolManager.getInstance().execute(() -> {
				try {
					for (DynamicEvent.Anchor anchor : candidates) {
						long checkNow = System.currentTimeMillis();
						if (EventWorld.held(anchor.beat()) || !admitted(anchor, checkNow, false))
							continue;
						EventChain chain = pick(EventCatalogue.chains(), anchor.level(), ThreadLocalRandom.current().nextInt(1 << 20), EventChain.WARDEN);
						if (chain == null || !STARTING.add(anchor.beat()))
							continue;
						try {
							if (startPrepared(allocateKey(), anchor, chain, null, null, null, false, true, prep)) {
								NEXT_AMBIENT.put(key, System.currentTimeMillis() + intervalMs);
								return;
							}
						} catch (RuntimeException e) {
							log.warn("Dynamic event {} could not start ambiently on {}: {}", chain.id, anchor.beat(), e.toString());
						} finally {
							STARTING.remove(anchor.beat());
						}
					}
				} finally {
					AMBIENT_STARTING.remove(key);
				}
			});
		}
	}

	// ----- monster deaths -----

	/** Called by NpcController.onDie before rewards; reads the native damage list, which is still complete here. Never throws. */
	public static void npcDied(Npc npc) {
		try {
			DynamicEvent defended = BY_DEFEND.remove(npc.getObjectId());
			if (defended != null) {
				synchronized (defended) {
					if (!defended.finished && defended.defendTarget == npc.getObjectId()) {
						defended.defendDown = true;
						defended.defendTarget = 0;
					}
				}
				return;
			}
			DynamicEvent e = BY_MONSTER.remove(npc.getObjectId());
			if (e == null)
				return;
			synchronized (e) {
				if (e.finished || !e.alive.remove(npc.getObjectId()))
					return;
				FULL_CREDIT.put(npc.getObjectId(), System.currentTimeMillis() + FULL_CREDIT_MS);
				e.phaseAdds.remove(npc.getObjectId());
				boolean leader = npc.getObjectId() == e.boss;
				credit(e, npc, leader);
				if (e.stage.kind() == EventChain.Type.KILL)
					e.defeated++;
				else if (e.stage.kind() == EventChain.Type.DESTROY && e.targets.remove(npc.getObjectId()))
					e.defeated++;
				if (leader) {
					EVENT_BOSSES.remove(npc.getObjectId());
					e.leaderDown = true;
				}
			}
		} catch (RuntimeException error) {
			log.warn("Dynamic event credit for {} skipped: {}", npc.getObjectId(), error.toString());
		}
	}

	/** A participant's share of one monster: damage dealt, plus half of the threat they drew beyond it (healing and tanking). */
	static double share(int damage, int hate, int maxHp) {
		double max = Math.max(1, maxHp);
		return Math.min(100, Math.max(0, damage) * 100d / max) + Math.min(50, Math.max(0, hate - Math.max(0, damage)) * 50d / max);
	}

	/** Extra share inherited from the highest-scoring online party/alliance/companion squad member. */
	static double teamCreditShare(double directShare, double teamBestShare) {
		return Math.max(0, teamBestShare - directShare);
	}

	/** Each attacker's share; the leader's shares weigh triple and count as boss shares. Players with a real share also roll personal loot. */
	private static void credit(DynamicEvent e, Npc npc, boolean leader) {
		int max = Math.max(1, npc.getLifeStats().getMaxHp());
		boolean bossStage = leader || e.stage != null && e.stage.kind() == EventChain.Type.BOSS;
		var looters = new ArrayList<Player>();
		var directShares = new HashMap<Integer, Double>();
		var teamBest = new LinkedHashMap<TemporaryPlayerTeam<?>, Double>();
		int[] topDamage = { 0 };
		Player[] top = { null };
		npc.getAggroList().stream().forEach(info -> {
			if (!(info.getAttacker() != null && info.getAttacker().getMaster() instanceof Player p))
				return;
			double share = share(info.getDamage(), info.getHate(), max);
			if (share <= 0)
				return;
			var c = e.contributions.computeIfAbsent(p.getObjectId(), id -> new DynamicEvent.Contribution(id, p.isPlayerBot(), p.getName()));
			double weighted = share * (leader ? 3 : 1);
			c.chain += weighted;
			c.stage += weighted;
			if (bossStage)
				c.boss += weighted;
			double totalDirect = directShares.merge(p.getObjectId(), share, Double::sum);
			if (p.getCurrentTeam() != null)
				teamBest.merge(p.getCurrentTeam(), totalDirect, Math::max);
			if (!p.isPlayerBot() && share >= LOOT_SHARE)
				looters.add(p);
			if (info.getDamage() > topDamage[0]) {
				topDamage[0] = info.getDamage();
				top[0] = p;
			}
		});
		for (var entry : teamBest.entrySet()) {
			double best = entry.getValue();
			if (best <= 0)
				continue;
			for (Player member : entry.getKey().getOnlineMembers()) {
				if (member == null || member.isPlayerBot() || !inArea(e, member))
					continue;
				if (!looters.contains(member))
					looters.add(member);
				double extra = teamCreditShare(directShares.getOrDefault(member.getObjectId(), 0d), best);
				if (extra <= 0)
					continue;
				var c = e.contributions.computeIfAbsent(member.getObjectId(), id -> new DynamicEvent.Contribution(id, false, member.getName()));
				double weighted = extra * (leader ? 3 : 1);
				c.chain += weighted;
				c.stage += weighted;
				if (bossStage)
					c.boss += weighted;
			}
		}
		// Every participating human gets their own individual loot roll directly on the event monster's corpse
		// (registered in NpcController.doReward via registerEventPersonalDrops, never shared with party/alliance).
		if (!looters.isEmpty())
			EVENT_LOOTERS.put(npc.getObjectId(), new EventKillLooters(System.currentTimeMillis() + FULL_CREDIT_MS, List.copyOf(looters)));
	}

	// ----- endings -----

	/** A part ends. Every part pays its participants by tier, full when won and half when lost, as Guild Wars 2 pays each event. */
	private static void end(DynamicEvent e, boolean success, long now, Collection<Player> audience) {
		var s = e.stage;
		EventNarration.say(e, success ? s.say.success : s.say.failure, audience);
		despawnLeftovers(e);
		e.history.add(EventNarration.render(e, s.title) + (success ? ": done" : ": failed"));
		if (success) {
			e.stagesWon++;
			EventNarration.gesture(e, EmotionId.SALUTE);
		}
		double top = e.contributions.values().stream().mapToDouble(c -> c.stage).max().orElse(0);
		double bossTop = e.contributions.values().stream().mapToDouble(c -> Math.max(c.boss, c.chain)).max().orElse(0);
		String title = EventNarration.render(e, s.title);
		var chestEligible = new LinkedHashMap<Integer, EventRewards.Tier>();
		for (var c : e.contributions.values()) {
			Player p = c.bot ? null : World.getInstance().getPlayer(c.id);
			if (p == null || !p.isOnline())
				continue;
			var tier = EventRewards.tier(c.stage, top, DynamicEventConfig.GOLD_SHARE, DynamicEventConfig.SILVER_SHARE);
			EventRewards.stage(p, title, tier, success, e.anchor.level());
			if (success && s.kind() == EventChain.Type.BOSS) {
				var bossTier = EventRewards.tier(Math.max(c.boss, c.chain), bossTop, DynamicEventConfig.GOLD_SHARE, DynamicEventConfig.SILVER_SHARE);
				if (bossTier != EventRewards.Tier.NONE)
					chestEligible.put(p.getObjectId(), bossTier);
			}
		}
		if (success && s.kind() == EventChain.Type.BOSS) {
			e.hadBoss = true;
			spawnChest(e, leaderBody(e), chestEligible, audience);
		}
		if (s.kind() == EventChain.Type.BOSS)
			disbandBossEventParty(e, success ? "Boss defeated — the temporary assault party has disbanded." : "The boss battle ended — the temporary assault party has disbanded.");
		String next = success ? s.success : s.failure;
		if (next.equals(EventChain.END))
			finish(e, true, now, audience, false);
		else if (next.equals(EventChain.FAIL))
			finish(e, false, now, audience, true);
		else if (!DynamicEventConfig.ENABLED)
			finish(e, false, now, audience, false);
		else
			enter(e, e.chain.stage(next), now, audience);
	}

	/** Per-chest claim state for a spawned World Event Chest NPC (839181). */
	static final class ChestSession {
		final String chainId, chainTitle;
		final int eventLevel, namedDropId;
		final Npc leader;
		final Map<Integer, EventRewards.Tier> eligible;
		final boolean metaBoss;
		final Set<Integer> generated = ConcurrentHashMap.newKeySet();
		final Set<Integer> opened = ConcurrentHashMap.newKeySet();

		ChestSession(String chainId, String chainTitle, int eventLevel, int namedDropId, Npc leader, Map<Integer, EventRewards.Tier> eligible) {
			this(chainId, chainTitle, eventLevel, namedDropId, leader, eligible, false);
		}

		ChestSession(String chainId, String chainTitle, int eventLevel, int namedDropId, Npc leader, Map<Integer, EventRewards.Tier> eligible, boolean metaBoss) {
			this.chainId = chainId;
			this.chainTitle = chainTitle;
			this.eventLevel = eventLevel;
			this.namedDropId = namedDropId;
			this.leader = leader;
			this.eligible = Map.copyOf(eligible);
			this.metaBoss = metaBoss;
		}
	}

	/** Pure refusal check for EventChestAI (also unit-tested without World/SQL). Null means allowed. */
	static String chestRefusal(ChestSession session, int playerId) {
		if (session == null)
			return "This World Event Chest is already empty.";
		if (!session.eligible.containsKey(playerId))
			return "Only defenders who participated and dealt damage in this event can open this chest.";
		if (session.opened.contains(playerId))
			return "You have already looted this chest.";
		return null;
	}

	/** Level-aware chest refusal check (also unit-tested without World/SQL). Null means allowed. */
	static String chestRefusal(ChestSession session, int playerId, int playerLevel, int levelGap) {
		String refusal = chestRefusal(session, playerId);
		if (refusal != null)
			return refusal;
		if (!EventRewards.chestEligible(playerLevel, session.eventLevel, levelGap, session.metaBoss))
			return session.metaBoss
				? "You are too far below this World Boss's level (" + session.eventLevel + ") to open this chest."
				: "You are too far below this event's level (" + session.eventLevel + ") to open this chest.";
		return null;
	}

	/** Claims the one-time drop generation and ticket grant for one participant on this chest instance. */
	static EventRewards.Tier claimChestGeneration(ChestSession session, int playerId) {
		if (session == null || session.opened.contains(playerId))
			return null;
		EventRewards.Tier tier = session.eligible.get(playerId);
		if (tier == null || !session.generated.add(playerId))
			return null;
		return tier;
	}

	/** Claims one participant's slot on this chest instance; returns their tier or null if ineligible/already opened. */
	static EventRewards.Tier claimChestSession(ChestSession session, int playerId) {
		if (session == null)
			return null;
		EventRewards.Tier tier = session.eligible.get(playerId);
		if (tier == null || !session.opened.add(playerId))
			return null;
		return tier;
	}

	/** Called by EventChestAI before starting the opening bar. Null means allowed. */
	public static String chestRefusal(Npc chest, Player player) {
		return chest == null || player == null ? "This World Event Chest is already empty."
			: chestRefusal(CHESTS.get(chest.getObjectId()), player.getObjectId(), player.getLevel(), DynamicEventConfig.REWARD_LEVEL_GAP);
	}

	/**
	 * Called by EventChestAI when the opening bar finishes: populates this player's individual loot window (SM_LOOT_ITEMLIST)
	 * on the World Event Chest and opens it without despawning the chest. Re-opening an unfinished chest reuses its existing
	 * loot window without re-rolling drops or re-awarding Recruitment Tickets.
	 */
	public static void openChest(Npc chest, Player player) {
		if (chest == null || player == null)
			return;
		ChestSession session = CHESTS.get(chest.getObjectId());
		String refusal = chestRefusal(session, player.getObjectId(), player.getLevel(), DynamicEventConfig.REWARD_LEVEL_GAP);
		if (refusal != null) {
			PacketSendUtility.sendMessage(player, "[Event] " + refusal);
			return;
		}
		if (DropRegistrationService.getInstance().hasChestPersonalDrops(chest, player)) {
			com.aionemu.gameserver.services.drop.DropService.getInstance().requestDropList(player, chest.getObjectId());
			return;
		}
		EventRewards.Tier tier = claimChestGeneration(session, player.getObjectId());
		if (tier == null) {
			claimChestSession(session, player.getObjectId());
			PacketSendUtility.sendMessage(player, "[Event] You have already looted this chest.");
			return;
		}
		var items = EventRewards.buildChestDrops(player, session.chainId, session.chainTitle, session.namedDropId, session.leader, tier,
			session.eventLevel, session.metaBoss, chest.getObjectId());
		if (items.isEmpty()) {
			claimChestSession(session, player.getObjectId());
			EventRewards.chest(player, session.chainId, session.chainTitle, session.namedDropId, session.leader, tier, session.eventLevel, session.metaBoss);
			return;
		}
		DropRegistrationService.getInstance().registerChestPersonalDrops(chest, player, items);
		com.aionemu.gameserver.services.drop.DropService.getInstance().requestDropList(player, chest.getObjectId());
	}

	/** Marks a player's chest session fully looted once they take all of their personal items from the World Event Chest. */
	public static void finishChestLooting(Npc chest, Player player) {
		if (chest == null || player == null)
			return;
		ChestSession session = CHESTS.get(chest.getObjectId());
		if (session != null)
			claimChestSession(session, player.getObjectId());
	}

	/** Spawns the ground chest where the defeated leader fell (or beside the defenders); falls back to direct delivery if no ground. */
	private static void spawnChest(DynamicEvent e, Npc leader, Map<Integer, EventRewards.Tier> eligible, Collection<Player> audience) {
		if (eligible.isEmpty()) {
			log.info("Dynamic event {}: no eligible defenders for leader chest", e.key);
			return;
		}
		int minutes = e.metaBoss ? DynamicEventConfig.META_CHEST_MINUTES : DynamicEventConfig.CHEST_MINUTES;
		final DynamicEvent.Spot baseAt = leader != null ? new DynamicEvent.Spot(leader.getX(), leader.getY(), leader.getZ()) : e.spot;
		Player nearDefender = eligible.keySet().stream().map(id -> World.getInstance().getPlayer(id))
			.filter(p -> p != null && p.isOnline() && p.isSpawned() && !p.isDead() && p.getWorldId() == e.anchor.map() && p.getInstanceId() == e.anchor.instance())
			.min(Comparator.comparingDouble(p -> baseAt.distance(p.getX(), p.getY(), p.getZ()))).orElse(null);
		DynamicEvent.Spot at = nearDefender != null && baseAt.distance(nearDefender.getX(), nearDefender.getY(), nearDefender.getZ()) > 20
			? new DynamicEvent.Spot(nearDefender.getX(), nearDefender.getY(), nearDefender.getZ()) : baseAt;
		Npc chest = minutes > 0 ? EventSpawns.chest(e.anchor, at) : null;
		if (chest == null) {
			log.info("Dynamic event {}: ground chest skipped (minutes={}, spot={},{}), delivering directly to {} defender(s)",
				e.key, minutes, at.x(), at.y(), eligible.size());
			for (var entry : eligible.entrySet()) {
				Player p = World.getInstance().getPlayer(entry.getKey());
				if (p != null && p.isOnline())
					EventRewards.chest(p, e.chain.id, e.chain.title, e.chain.namedDrop, leader, entry.getValue(), e.anchor.level(), e.metaBoss);
			}
			return;
		}
		var session = new ChestSession(e.chain.id, e.chain.title, e.anchor.level(), e.chain.namedDrop, leader, eligible, e.metaBoss);
		CHESTS.put(chest.getObjectId(), session);
		log.info("Dynamic event {}: spawned World Event Chest {} at ({}, {}, {}) for {} defender(s)",
			e.key, chest.getObjectId(), chest.getX(), chest.getY(), chest.getZ(), eligible.size());
		notice(e, (e.metaBoss ? "A World Boss Chest" : "A World Event Chest") + " has appeared! Open it within " + minutes + " minute"
			+ (minutes == 1 ? "" : "s") + " to loot your individual rewards.", audience);
		ThreadPoolManager.getInstance().schedule(() -> {
			CHESTS.remove(chest.getObjectId());
			DropRegistrationService.getInstance().unregisterChestDrops(chest.getObjectId());
			if (chest.isSpawned())
				chest.getController().delete();
		}, minutes * 60_000L);
	}

	/** The defeated leader, still lying where it fell (its decay takes minutes; the stage ends within a second). */
	private static Npc leaderBody(DynamicEvent e) {
		return e.boss != 0 && World.getInstance().findVisibleObject(e.boss) instanceof Npc n ? n : null;
	}

	/**
	 * The chain ends. Won: the road is safe (a retake frees it) and a merchant opens a stall for the defenders. Lost with
	 * consequences: the raiders hold the road (a chain with occupyOnFailure, or a failed retake).
	 */
	private static void finish(DynamicEvent e, boolean success, long now, Collection<Player> audience, boolean consequences) {
		e.finished = true;
		if (success) {
			WON.incrementAndGet();
			EventNarration.gesture(e, EmotionId.VICTORY);
			if (e.hold != null)
				EventWorld.retaken(e.anchor.beat(), true);
			for (var c : e.contributions.values())
				if (!c.bot && c.chain > 0)
					EventHistory.recordWin(c.id, e.anchor.map(), e.chain.id, e.chain.title, e.metaBoss, now);
			if (!e.hadBoss) {
				double chainTop = e.contributions.values().stream().mapToDouble(c -> c.chain).max().orElse(0);
				var chestEligible = new LinkedHashMap<Integer, EventRewards.Tier>();
				for (var c : e.contributions.values()) {
					Player p = c.bot ? null : World.getInstance().getPlayer(c.id);
					if (p == null || !p.isOnline())
						continue;
					var tier = EventRewards.tier(c.chain, chainTop, DynamicEventConfig.GOLD_SHARE, DynamicEventConfig.SILVER_SHARE);
					if (tier != EventRewards.Tier.NONE)
						chestEligible.put(p.getObjectId(), tier);
				}
				spawnChest(e, null, chestEligible, audience);
			}
			stall(e, audience);
		} else {
			LOST.incrementAndGet();
			for (Player p : audience)
				PacketSendUtility.sendMessage(p, "[Event] " + e.chain.title + " has ended.");
			if (consequences && (e.chain.occupyOnFailure || e.hold != null)) {
				EventWorld.occupy(e, now);
				notice(e, EventNarration.render(e, "The raiders now hold {road}. Return to drive them out."), audience);
			} else if (e.hold != null)
				EventWorld.retaken(e.anchor.beat(), false);
		}
		clearWardenReviveBeacon(e);
		disbandBossEventParty(e, "The event ended — the temporary assault party has disbanded.");
		despawnLeftovers(e);
		EventJournal.close(e, success, (success ? "Event complete: " : "Event failed: ") + e.chain.title);
		BY_BOT.values().removeIf(v -> v == e);
		RUNNING.remove(e.key);
		try {
			bots.released(e);
		} catch (RuntimeException error) {
			log.warn("Dynamic event {} bot release: {}", e.key, error.toString());
		}
		if (e.anchor.warden() > 0)
			BEAT_READY.put(e.anchor.beat(), now + DynamicEventConfig.BEAT_COOLDOWN_MINUTES * 60_000L);
		if (e.metaBoss && e.metaId != null)
			EventMetaService.onBossFinished(e.metaId, success, now);
		else if (e.metaId != null)
			EventMetaService.onPreEventFinished(e.metaId, e.key, success, now);
		else
			EventMetaService.onChainFinished(e.anchor.map(), success, now);
		log.info("Dynamic event {} '{}' {} after {} won stage(s): {} player(s), {} bot(s) took part", e.key, e.chain.title, success ? "won" : "lost",
			e.stagesWon, e.contributions.values().stream().filter(c -> !c.bot).count(), e.contributions.values().stream().filter(c -> c.bot).count());
	}

	/** After a won chain a native merchant keeps a stall at the event for a while (Guild Wars 2: NPCs open temporary shops). */
	private static void stall(DynamicEvent e, Collection<Player> audience) {
		int minutes = DynamicEventConfig.SHOP_MINUTES;
		if (minutes <= 0)
			return;
		Npc merchant = EventSpawns.merchant(e.anchor, e.spot);
		if (merchant == null)
			return;
		for (Player p : audience)
			PacketSendUtility.sendMessage(p, "[Event] " + merchant.getName() + " has set up a stall here for the defenders, for " + minutes + " minutes.");
		ThreadPoolManager.getInstance().schedule(() -> {
			if (merchant.isSpawned())
				merchant.getController().delete();
		}, minutes * 60_000L);
	}

	private static void clearWardenReviveBeacon(DynamicEvent e) {
		e.wardenDownSince = 0;
		int id = e.wardenReviveBeacon;
		e.wardenReviveBeacon = 0;
		if (id != 0) {
			BY_REVIVE_BEACON.remove(id, e);
			if (World.getInstance().findVisibleObject(id) instanceof Npc beacon && beacon.isSpawned())
				beacon.getController().delete();
		}
	}

	/** Refusal reason if a player cannot channel the fallen Road Warden aid beacon. */
	public static String wardenReviveRefusal(Npc beacon, Player player) {
		if (beacon == null || player == null || player.isDead())
			return "You cannot revive the Road Warden right now.";
		DynamicEvent e = BY_REVIVE_BEACON.get(beacon.getObjectId());
		if (e == null || e.finished)
			return "This aid beacon is no longer active.";
		Player warden = e.anchor.warden() > 0 ? World.getInstance().getPlayer(e.anchor.warden()) : null;
		if (warden == null || !warden.isDead())
			return "The Road Warden is already back on their feet.";
		if (warden.getRace() != player.getRace())
			return "Only an allied defender can revive this Road Warden.";
		return null;
	}

	/** Completes the aid beacon channel and revives the fallen Road Warden. */
	public static boolean completeWardenReviveBeacon(Npc beacon, Player player) {
		if (beacon == null || player == null)
			return false;
		DynamicEvent e = BY_REVIVE_BEACON.get(beacon.getObjectId());
		if (e == null)
			return false;
		Player warden;
		synchronized (e) {
			if (e.finished || e.anchor.warden() <= 0)
				return false;
			warden = World.getInstance().getPlayer(e.anchor.warden());
			if (warden == null || !warden.isDead()) {
				clearWardenReviveBeacon(e);
				return false;
			}
			clearWardenReviveBeacon(e);
			e.wardenDownSince = 0;
			var c = e.contributions.computeIfAbsent(player.getObjectId(), id -> new DynamicEvent.Contribution(id, false, player.getName()));
			c.stage += 15;
			c.chain += 15;
			e.joined.add(player.getObjectId());
		}
		reviveFallenWarden(warden, player);
		return true;
	}

	/**
	 * Direct field revival when a player clicks/targets or group-invites a fallen Road Warden within 6m, without needing a
	 * Resurrection spell or Resurrection Stone.
	 */
	public static boolean tryStartDirectWardenRevive(Player player, Player target) {
		if (player == null || target == null || player == target || player.isPlayerBot() || player.isDead() || !target.isDead())
			return false;
		if (!PlayerBotRoadDuty.publicWarden(target) || player.getRace() != target.getRace())
			return false;
		if (!PositionUtil.isInRange(player, target, 6.5f)) {
			if (PositionUtil.isInRange(player, target, 25f))
				PacketSendUtility.sendMessage(player, "[Event] Move within 6m of " + target.getName() + " (or use the aid beacon beside them) to revive them.");
			return false;
		}
		if (player.getController().hasTask(TaskId.ITEM_USE))
			return true;
		final int delayMs = 3000;
		PacketSendUtility.sendMessage(player, "[Event] Assisting fallen Road Warden " + target.getName() + "...");
		PacketSendUtility.sendPacket(player, new SM_USE_OBJECT(player.getObjectId(), target.getObjectId(), delayMs, 1));
		PacketSendUtility.broadcastPacket(player, new SM_EMOTION(player, EmotionType.START_QUESTLOOT, 0, target.getObjectId()), true);
		final ItemUseObserver observer = new ItemUseObserver(player) {

			@Override
			public void onAbort() {
				player.getController().cancelTask(TaskId.ITEM_USE);
				PacketSendUtility.sendPacket(player, new SM_USE_OBJECT(player.getObjectId(), target.getObjectId(), delayMs, 0));
				PacketSendUtility.broadcastPacket(player, new SM_EMOTION(player, EmotionType.END_QUESTLOOT, 0, target.getObjectId()), true);
			}
		};
		player.getObserveController().attach(observer);
		player.getController().addTask(TaskId.ITEM_USE, ThreadPoolManager.getInstance().schedule(() -> {
			player.getObserveController().removeObserver(observer);
			PacketSendUtility.sendPacket(player, new SM_USE_OBJECT(player.getObjectId(), target.getObjectId(), delayMs, 2));
			PacketSendUtility.broadcastPacket(player, new SM_EMOTION(player, EmotionType.END_QUESTLOOT, 0, target.getObjectId()), true);
			if (player.isDead() || !target.isSpawned() || !target.isDead() || !PositionUtil.isInRange(player, target, 8f))
				return;
			DynamicEvent e = BY_BOT.get(target.getObjectId());
			if (e != null) {
				synchronized (e) {
					clearWardenReviveBeacon(e);
					e.wardenDownSince = 0;
					var c = e.contributions.computeIfAbsent(player.getObjectId(), id -> new DynamicEvent.Contribution(id, false, player.getName()));
					c.stage += 15;
					c.chain += 15;
					e.joined.add(player.getObjectId());
				}
			}
			reviveFallenWarden(target, player);
		}, delayMs));
		return true;
	}

	/** Brings a fallen Road Warden back onto their feet in place and notifies their event audience. */
	public static void reviveFallenWarden(Player warden, Player rescuer) {
		if (warden == null || !warden.isDead())
			return;
		PlayerReviveService.revive(warden, 80, 80, false, 0);
		warden.getGameStats().updateStatsAndSpeedVisually();
		warden.unsetResPosState();
		warden.setIsFlyingBeforeDeath(false);
		try {
			com.aionemu.gameserver.services.playerbot.PlayerBotService.getInstance().onAutonomousRelease(warden);
		} catch (RuntimeException ignored) {
		}
		DynamicEvent e = BY_BOT.get(warden.getObjectId());
		if (e != null && !e.finished) {
			clearWardenReviveBeacon(e);
			List<Player> audience = audience(e);
			if (rescuer != null)
				notice(e, rescuer.getName() + " revived " + warden.getName() + "!", audience);
			else
				notice(e, warden.getName() + " rallies and returns to the fight!", audience);
			EventNarration.say(e, "warden|Thank you — I can hold the line again!", audience);
		} else if (rescuer != null) {
			PacketSendUtility.sendMessage(rescuer, "[Wardens] You revived " + warden.getName() + ".");
		}
	}

	/** Monsters, destructibles, interactive objects and defend targets leave the field cleanly. */
	private static void despawnLeftovers(DynamicEvent e) {
		for (int id : List.copyOf(e.alive)) {
			BY_MONSTER.remove(id, e);
			boolean wasBoss = id == e.boss;
			if (wasBoss)
				EVENT_BOSSES.remove(id);
			if (e.adoptedBoss && wasBoss) {
				if (World.getInstance().findVisibleObject(id) instanceof Npc npc && npc.isSpawned() && !npc.isDead()) {
					npc.overrideNpcType(null);
					EventSpawns.unscale(npc, e.bossScaling);
					WorldMobScaler.resume(npc);
				}
				continue;
			}
			if (World.getInstance().findVisibleObject(id) instanceof Npc npc && npc.isSpawned() && !npc.isDead())
				npc.getController().delete();
		}
		e.alive.clear();
		e.targets.clear();
		e.phaseAdds.clear();
		for (int id : List.copyOf(e.objects)) {
			BY_OBJECT.remove(id, e);
			if (World.getInstance().findVisibleObject(id) instanceof Npc npc && npc.isSpawned())
				npc.getController().delete();
		}
		e.objects.clear();
		if (e.defendTarget != 0) {
			BY_DEFEND.remove(e.defendTarget, e);
			if (World.getInstance().findVisibleObject(e.defendTarget) instanceof Npc npc && npc.isSpawned() && !npc.isDead())
				npc.getController().delete();
			e.defendTarget = 0;
		}
	}

	// ----- area -----

	/** Players (not bots) in the event area, read from the known lists of the event's own actors only. */
	static List<Player> audience(DynamicEvent e) {
		var found = new LinkedHashMap<Integer, Player>();
		var eyes = new ArrayList<Creature>();
		Player warden = e.anchor.warden() > 0 ? World.getInstance().getPlayer(e.anchor.warden()) : null;
		if (warden != null && warden.isSpawned())
			eyes.add(warden);
		if (e.defendTarget != 0 && World.getInstance().findVisibleObject(e.defendTarget) instanceof Npc defendObj && defendObj.isSpawned())
			eyes.add(defendObj);
		int monsters = 0;
		for (int id : e.alive)
			if (monsters < 3 && World.getInstance().findVisibleObject(id) instanceof Npc npc && npc.isSpawned()) {
				eyes.add(npc);
				monsters++;
			}
		int objs = 0;
		for (int id : e.objects)
			if (objs < 2 && World.getInstance().findVisibleObject(id) instanceof Npc npc && npc.isSpawned()) {
				eyes.add(npc);
				objs++;
			}
		for (int id : e.recruits) {
			Player bot = World.getInstance().getPlayer(id);
			if (bot != null && bot.isSpawned() && eyes.size() < 8)
				eyes.add(bot);
		}
		for (int id : e.joined) {
			Player p = World.getInstance().getPlayer(id);
			if (inArea(e, p))
				found.put(id, p);
		}
		for (Creature eye : eyes)
			eye.getKnownList().forEachPlayer(p -> {
				if (inArea(e, p))
					found.putIfAbsent(p.getObjectId(), p);
			});
		return List.copyOf(found.values());
	}

	private static boolean inArea(DynamicEvent e, Player p) {
		double radius = e.metaBoss ? Math.max(DynamicEventConfig.RADIUS, 100) : DynamicEventConfig.RADIUS;
		if (p == null || p.isPlayerBot() || !p.isOnline() || !p.isSpawned() || p.getWorldId() != e.anchor.map() || p.getInstanceId() != e.anchor.instance())
			return false;
		if (e.spot.distance(p.getX(), p.getY(), p.getZ()) <= radius)
			return true;
		if (!e.metaBoss && !e.finished && e.anchor.warden() > 0 && World.getInstance().getPlayer(e.anchor.warden()) instanceof Player warden
			&& warden.isSpawned() && !warden.isDead() && PositionUtil.isInRange(warden, p, 35))
			return true;
		return false;
	}

	/** Whether a player stands in a running event's area (for the bot bridge and the tracker). */
	public static DynamicEvent eventAt(Player p) {
		for (DynamicEvent e : RUNNING.values())
			synchronized (e) {
				if (!e.finished && inArea(e, p))
					return e;
			}
		return null;
	}

	static boolean near(Creature a, DynamicEvent.Spot spot, float range) {
		return PositionUtil.getDistance(a, spot.x(), spot.y(), spot.z()) <= range;
	}

	private DynamicEventService() {
	}
}
