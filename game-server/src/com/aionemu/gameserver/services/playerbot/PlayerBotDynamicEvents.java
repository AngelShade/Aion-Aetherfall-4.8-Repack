package com.aionemu.gameserver.services.playerbot;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

import com.aionemu.gameserver.configs.main.DynamicEventConfig;
import com.aionemu.gameserver.configs.main.PlayerBotWardenConfig;
import com.aionemu.gameserver.model.Race;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.services.dynamicevents.DynamicEvent;
import com.aionemu.gameserver.services.dynamicevents.DynamicEventService;
import com.aionemu.gameserver.services.dynamicevents.EventBots;
import com.aionemu.gameserver.services.dynamicevents.EventWorld;
import com.aionemu.gameserver.utils.PositionUtil;

/**
 * The Playerbots side of dynamic events (config/dynamic-events/README.md): a Road Warden calls for help, free world bots answer,
 * and both walk to and fight the event's monsters through their normal movement and combat. This class takes no session
 * monitor: the event engine calls recruit/released while holding an event's monitor, and sessions call in while holding theirs.
 */
public final class PlayerBotDynamicEvents implements EventBots {

	private static final PlayerBotDynamicEvents INSTANCE = new PlayerBotDynamicEvents();
	private static final Map<Integer, Long> NEXT_CHECK = new ConcurrentHashMap<>();
	/** How far from the beat's level a player may be for a Warden to ask them for help. */
	static final int LEVEL_GAP = 8;

	public static void register() {
		DynamicEventService.bots(INSTANCE);
	}

	/** Whether a Warden asks a nearby player for help now: the player isn't far below the beat's level and the Warden is free. */
	static boolean asks(boolean enabled, boolean wardenFree, boolean humanFree, int beatLevel, int humanLevel, int roll, int chance) {
		return enabled && wardenFree && humanFree && humanLevel >= beatLevel - LEVEL_GAP && roll < chance;
	}

	/** From PlayerBotWardens.observe, once a second per Warden, for each player of its faction near it on the field. */
	static void wardenSees(PlayerBotRoadDuty.State s, Player human, long now) {
		if (!DynamicEventConfig.ENABLED || s.route == null || !s.route.id().startsWith("beat:") || EventWorld.held(s.route.id()))
			return;
		Player bot = s.session.bot();
		if (now < NEXT_CHECK.getOrDefault(bot.getObjectId(), 0L))
			return;
		NEXT_CHECK.put(bot.getObjectId(), now + Math.max(10, DynamicEventConfig.TRIGGER_CHECK_SECONDS) * 1000L);
		boolean wardenFree = !bot.isDead() && !bot.getController().isInCombat() && s.visitor == 0 && !PlayerBotWardens.responding(bot)
			&& DynamicEventService.eventOf(bot) == null;
		boolean humanFree = !human.isDead() && !human.isInInstance() && DynamicEventService.eventAt(human) == null;
		if (!asks(true, wardenFree, humanFree, s.route.level(), human.getLevel(), ThreadLocalRandom.current().nextInt(100), Math.clamp(DynamicEventConfig.TRIGGER_CHANCE, 0, 100)))
			return;
		DynamicEventService.offer(anchor(s));
	}

	/** Where the Warden stands on its beat, and the beat's road points within 40 m (native ground for arrivals). */
	static DynamicEvent.Anchor anchor(PlayerBotRoadDuty.State s) {
		Player bot = s.session.bot();
		var roadSpots = new ArrayList<DynamicEvent.Spot>();
		for (var p : s.route.points())
			if (PositionUtil.getDistance(bot, p.x(), p.y(), p.z()) <= 40)
				roadSpots.add(new DynamicEvent.Spot(p.x(), p.y(), p.z()));
		return new DynamicEvent.Anchor(bot.getWorldId(), bot.getInstanceId(), bot.getRace(), s.route.level(), bot.getObjectId(), bot.getName(), s.route.id(),
			s.route.name(), new DynamicEvent.Spot(bot.getX(), bot.getY(), bot.getZ()), List.copyOf(roadSpots));
	}

	/** GM shortcut (//dynevent start [chain]): the targeted Road Warden, on duty on a field beat, starts an event now. */
	public static String force(Player gm, String chainId) {
		if (!(gm.getTarget() instanceof Player bot) || !bot.isPlayerBot())
			return "Target a Road Warden first.";
		var s = PlayerBotRoadDuty.state(bot);
		if (s == null || !PlayerBotRoadDuty.publicWarden(bot) || s.route == null || !s.route.id().startsWith("beat:"))
			return bot.getName() + " is not a Road Warden on duty on a beat.";
		if (bot.isDead() || bot.getController().isInCombat())
			return bot.getName() + " is " + (bot.isDead() ? "dead" : "fighting") + "; try again shortly.";
		if (s.visitor != 0)
			return bot.getName() + " is currently escorting a traveller; try again when the escort ends.";
		if (!PlayerBotWardenBeats.field(bot.getWorldId(), bot.getX(), bot.getY(), bot.getZ()))
			return bot.getName() + " is inside a settlement; events start on the road.";
		return DynamicEventService.force(anchor(s), chainId);
	}

	/** Keep recruited bots within a survivable level band (bosses never pull severely under-leveled bots to get two-shot). */
	public static boolean recruitLevelFits(int botLevel, int eventLevel, boolean bossStage, boolean warden) {
		int minBelow = bossStage ? 3 : 5;
		int maxAbove = bossStage ? (warden ? 16 : 12) : (warden ? 14 : 10);
		return botLevel >= eventLevel - minBelow && botLevel <= eventLevel + maxAbove;
	}

	public record Candidate(int id, PlayerBotRules.Role role, boolean warden, double distance) {
	}

	/** Pick a role-balanced squad: bosses prioritize Tank + Healer(s) before nearest remaining Wardens and DPS. */
	public static List<Integer> selectBalanced(List<Candidate> candidates, int max, boolean bossStage, boolean metaBoss) {
		if (max <= 0 || candidates == null || candidates.isEmpty())
			return List.of();
		var sorted = new ArrayList<>(candidates);
		sorted.sort(Comparator.comparingDouble(Candidate::distance).thenComparingInt(Candidate::id));
		var picked = new ArrayList<Integer>(Math.min(max, sorted.size()));
		var used = new HashSet<Integer>();
		int wardenCap = Math.min(max, metaBoss ? 6 : 3);
		int wardensPicked = 0;
		if (bossStage) {
			for (var c : sorted)
				if (c.role() == PlayerBotRules.Role.TANK && used.add(c.id())) {
					picked.add(c.id());
					if (c.warden())
						wardensPicked++;
					break;
				}
			int wantHealers = metaBoss ? 2 : 1;
			int healersPicked = 0;
			for (var c : sorted)
				if (healersPicked < wantHealers && picked.size() < max && c.role() == PlayerBotRules.Role.HEALER && used.add(c.id())) {
					picked.add(c.id());
					healersPicked++;
					if (c.warden())
						wardensPicked++;
				}
			if (healersPicked == 0 && picked.size() < max)
				for (var c : sorted)
					if (c.role() == PlayerBotRules.Role.SUPPORT && used.add(c.id())) {
						picked.add(c.id());
						if (c.warden())
							wardensPicked++;
						break;
					}
		}
		for (var c : sorted)
			if (picked.size() < max && c.warden() && wardensPicked < wardenCap && used.add(c.id())) {
				picked.add(c.id());
				wardensPicked++;
			}
		if (!bossStage && picked.size() < max) {
			boolean hasHealer = picked.stream().anyMatch(id -> sorted.stream().anyMatch(c -> c.id() == id && c.role() == PlayerBotRules.Role.HEALER));
			if (!hasHealer)
				for (var c : sorted)
					if (c.role() == PlayerBotRules.Role.HEALER && (!c.warden() || wardensPicked < wardenCap) && used.add(c.id())) {
						picked.add(c.id());
						if (c.warden())
							wardensPicked++;
						break;
					}
		}
		for (var c : sorted)
			if (picked.size() < max && (!c.warden() || wardensPicked < wardenCap) && used.add(c.id())) {
				picked.add(c.id());
				if (c.warden())
					wardensPicked++;
			}
		return List.copyOf(picked);
	}

	/** A free world bot: the same rules as a bystander joining a fight (PlayerBotBystanders), plus faction and level fit. */
	static boolean free(Player bot, DynamicEvent.Anchor anchor) {
		return free(bot, anchor, LEVEL_GAP);
	}

	static boolean free(Player bot, DynamicEvent.Anchor anchor, int levelGap) {
		return freeBase(bot, anchor) && Math.abs(bot.getLevel() - anchor.level()) <= levelGap;
	}

	private static boolean freeBase(Player bot, DynamicEvent.Anchor anchor) {
		return bot.isPlayerBot() && !bot.isDead() && bot.isSpawned() && PlayerBotPopulationManager.global(bot) && !bot.isInTeam() && !PlayerBotRoadDuty.onDuty(bot)
			&& !PlayerBotFindGroup.committed(bot) && !bot.getController().isInCombat() && !bot.isTrading() && !bot.isFlying() && bot.getFlightPath() == null
			&& bot.getLifeStats().getHpPercentage() >= 50 && bot.getRace() == anchor.race() && bot.getWorldId() == anchor.map() && bot.getInstanceId() == anchor.instance()
			&& DynamicEventService.eventOf(bot) == null;
	}

	/** A fellow Road Warden (<... Road Wardens> legion) on the same map who is free to rally to an active event. */
	static boolean freeWarden(Player bot, DynamicEvent.Anchor anchor, int levelGap) {
		return freeWardenBase(bot, anchor) && Math.abs(bot.getLevel() - anchor.level()) <= levelGap;
	}

	private static boolean freeWardenBase(Player bot, DynamicEvent.Anchor anchor) {
		var s = PlayerBotRoadDuty.state(bot);
		return s != null && s.career == PlayerBotRoadDuty.Career.WARDEN && PlayerBotRoadDuty.publicWarden(bot) && bot.getObjectId() != anchor.warden()
			&& !bot.isDead() && bot.isSpawned() && !bot.getController().isInCombat() && s.visitor == 0 && !PlayerBotWardens.responding(bot)
			&& !bot.isTrading() && !bot.isFlying() && bot.getFlightPath() == null && bot.getLifeStats().getHpPercentage() >= 50
			&& bot.getRace() == anchor.race() && bot.getWorldId() == anchor.map() && bot.getInstanceId() == anchor.instance()
			&& DynamicEventService.eventOf(bot) == null;
	}

	@Override
	public List<Player> recruit(DynamicEvent event, int max) {
		var anchor = event.anchor();
		var spot = event.spot();
		if (max <= 0)
			return List.of();
		boolean bossStage = event.metaBoss() || event.stageKind() == com.aionemu.gameserver.services.dynamicevents.EventChain.Type.BOSS;
		double wardenRange = event.metaBoss() ? 1500 : bossStage ? 700 : 550;
		double botRange = Math.max(240, DynamicEventConfig.BOT_RECRUIT_RANGE * (event.metaBoss() ? 3 : bossStage ? 2.5 : 2));
		var byId = new LinkedHashMap<Integer, Player>();
		var candidates = new ArrayList<Candidate>();
		for (var s : PlayerBotRoadDuty.all()) {
			Player w = s.session.bot();
			if (freeWardenBase(w, anchor) && recruitLevelFits(w.getLevel(), anchor.level(), bossStage, true)) {
				double dist = PositionUtil.getDistance(w, spot.x(), spot.y(), spot.z());
				if (dist <= wardenRange && byId.putIfAbsent(w.getObjectId(), w) == null)
					candidates.add(new Candidate(w.getObjectId(), PlayerBotRules.roleFor(w.getPlayerClass()), true, dist));
			}
		}
		for (Player p : com.aionemu.gameserver.world.World.getInstance().getAllPlayers()) {
			if (freeBase(p, anchor) && recruitLevelFits(p.getLevel(), anchor.level(), bossStage, false)) {
				double dist = PositionUtil.getDistance(p, spot.x(), spot.y(), spot.z());
				if (dist <= botRange && byId.putIfAbsent(p.getObjectId(), p) == null)
					candidates.add(new Candidate(p.getObjectId(), PlayerBotRules.roleFor(p.getPlayerClass()), false, dist));
			}
		}
		var chosen = selectBalanced(candidates, max, bossStage, event.metaBoss());
		var result = new ArrayList<Player>(chosen.size());
		for (int id : chosen) {
			Player p = byId.get(id);
			if (p != null)
				result.add(p);
		}
		return List.copyOf(result);
	}

	@Override
	public void joined(DynamicEvent event, Player bot) {
		if (event == null || bot == null)
			return;
		PlayerBotBystanders.forget(bot);
		PlayerBotRoadDuty.markEventDutyEntered(bot, event.key());
	}

	@Override
	public void released(DynamicEvent event) {
		if (event == null)
			return;
		for (int id : event.participantBotIds()) {
			PlayerBotRoadDuty.markEventDutyExited(id, event.key());
		}
	}

	@Override
	public List<DynamicEvent.Anchor> metaAnchors(int mapId, Race race, int max) {
		if (max <= 0)
			return List.of();
		var found = new ArrayList<DynamicEvent.Anchor>();
		var seenBeats = new HashSet<String>();
		for (var s : PlayerBotRoadDuty.all()) {
			if (s.career != PlayerBotRoadDuty.Career.WARDEN || s.route == null || !s.route.id().startsWith("beat:"))
				continue;
			Player bot = s.session.bot();
			if (bot.getWorldId() != mapId || bot.getInstanceId() != 1 || bot.getRace() != race || !seenBeats.add(s.route.id()))
				continue;
			boolean free = !bot.isDead() && !bot.getController().isInCombat() && s.visitor == 0 && !PlayerBotWardens.responding(bot)
				&& DynamicEventService.eventOf(bot) == null;
			if (!free || !PlayerBotRoadDuty.publicWarden(bot) || EventWorld.held(s.route.id())
				|| !PlayerBotWardenBeats.field(bot.getWorldId(), bot.getX(), bot.getY(), bot.getZ()))
				continue;
			found.add(anchor(s));
			if (found.size() >= max)
				break;
		}
		return List.copyOf(found);
	}

	/** Whether a Warden can start a scheduled chain: public, on a field beat of a fitting level, free, and its road not held. */
	public static boolean schedulable(boolean publicWarden, boolean field, boolean free, boolean held, int beatLevel, int minLevel, int maxLevel) {
		return publicWarden && field && free && !held && beatLevel >= minLevel && beatLevel <= maxLevel;
	}

	@Override
	public List<DynamicEvent.Anchor> scheduled(int minLevel, int maxLevel) {
		// Players out on the roads, one per map: the scheduled event appears with the Warden nearest to them.
		var byMap = new LinkedHashMap<String, Player>();
		for (Player p : com.aionemu.gameserver.world.World.getInstance().getAllPlayers())
			if (!p.isPlayerBot() && p.isOnline() && p.isSpawned() && !p.isDead() && !p.isInInstance() && p.getLevel() >= minLevel - LEVEL_GAP && p.getLevel() <= maxLevel + LEVEL_GAP
				&& PlayerBotWardenBeats.field(p.getWorldId(), p.getX(), p.getY(), p.getZ()))
				byMap.putIfAbsent(p.getWorldId() + ":" + p.getRace(), p);
		var anchors = new ArrayList<DynamicEvent.Anchor>();
		for (Player human : byMap.values()) {
			PlayerBotRoadDuty.State best = null;
			double bestDistance = Double.MAX_VALUE;
			for (var s : PlayerBotRoadDuty.all()) {
				Player bot = s.session.bot();
				if (s.career != PlayerBotRoadDuty.Career.WARDEN || s.route == null || !s.route.id().startsWith("beat:") || bot.getWorldId() != human.getWorldId()
					|| bot.getInstanceId() != human.getInstanceId() || bot.getRace() != human.getRace())
					continue;
				boolean free = !bot.isDead() && !bot.getController().isInCombat() && s.visitor == 0 && !PlayerBotWardens.responding(bot) && DynamicEventService.eventOf(bot) == null;
				if (!schedulable(PlayerBotRoadDuty.publicWarden(bot), PlayerBotWardenBeats.field(bot.getWorldId(), bot.getX(), bot.getY(), bot.getZ()), free,
					EventWorld.held(s.route.id()), s.route.level(), minLevel, maxLevel))
					continue;
				double d = PositionUtil.getDistance(bot, human);
				if (d < bestDistance) {
					bestDistance = d;
					best = s;
				}
			}
			if (best != null)
				anchors.add(anchor(best));
		}
		return anchors;
	}

	@Override
	public List<DynamicEvent.Anchor> ambientCandidates(int minLevel, int maxLevel) {
		var byMapRace = new LinkedHashMap<String, List<Player>>();
		for (Player p : com.aionemu.gameserver.world.World.getInstance().getAllPlayers())
			if (!p.isPlayerBot() && p.isOnline() && p.isSpawned() && !p.isDead() && !p.isInInstance())
				byMapRace.computeIfAbsent(p.getWorldId() + ":" + p.getRace(), k -> new ArrayList<>()).add(p);
		if (byMapRace.isEmpty())
			return List.of();
		record Ranked(PlayerBotRoadDuty.State state, double distance) {
		}
		var perGroup = new LinkedHashMap<String, List<Ranked>>();
		for (var s : PlayerBotRoadDuty.all()) {
			Player bot = s.session.bot();
			if (s.career != PlayerBotRoadDuty.Career.WARDEN || s.route == null || !s.route.id().startsWith("beat:"))
				continue;
			String key = bot.getWorldId() + ":" + bot.getRace();
			var humans = byMapRace.get(key);
			if (humans == null)
				continue;
			boolean free = !bot.isDead() && !bot.getController().isInCombat() && s.visitor == 0 && !PlayerBotWardens.responding(bot) && DynamicEventService.eventOf(bot) == null;
			if (!schedulable(PlayerBotRoadDuty.publicWarden(bot), PlayerBotWardenBeats.field(bot.getWorldId(), bot.getX(), bot.getY(), bot.getZ()), free,
				EventWorld.held(s.route.id()), s.route.level(), minLevel, maxLevel))
				continue;
			double best = Double.MAX_VALUE;
			for (Player h : humans)
				if (h.getInstanceId() == bot.getInstanceId() && h.getLevel() >= s.route.level() - LEVEL_GAP)
					best = Math.min(best, PositionUtil.getDistance(bot, h));
			if (best < Double.MAX_VALUE)
				perGroup.computeIfAbsent(key, k -> new ArrayList<>()).add(new Ranked(s, best));
		}
		var anchors = new ArrayList<DynamicEvent.Anchor>();
		for (var group : perGroup.values()) {
			group.sort(Comparator.comparingDouble(Ranked::distance));
			int limit = Math.min(6, group.size());
			for (int i = 0; i < limit; i++)
				anchors.add(anchor(group.get(i).state()));
		}
		return List.copyOf(anchors);
	}

	/** A merchant heading into a held stretch of road turns around before it, as a Guild Wars 2 trader avoids an overrun area. */
	static boolean avoid(PlayerBotRoadDuty.State s, PlayerBotNavigation navigation, long now) {
		if (s.route == null || s.route.points().isEmpty())
			return false;
		var points = s.route.points();
		var ahead = points.get(Math.clamp(s.point, 0, points.size() - 1));
		Player bot = s.session.bot();
		if (!EventWorld.blocked(s.route.map(), bot.getInstanceId(), ahead.x(), ahead.y(), ahead.z()))
			return false;
		s.direction = -s.direction;
		s.point = Math.clamp(s.point + 2 * s.direction, 0, points.size() - 1);
		s.lane = null;
		s.ahead.clear();
		s.next = now + 3000;
		navigation.stop();
		s.progress.reset();
		s.save();
		return true;
	}

	/** How far from the bot an event monster may be engaged: 75 m on a World Boss stage, 50 m otherwise. */
	static float engagedRange(Player bot) {
		DynamicEvent e = DynamicEventService.eventOf(bot);
		return e != null && e.metaBoss() ? 75 : 50;
	}

	/** Event monsters count as engaged for the Warden and the bots answering that same event; a shielded or rallying boss holds fire. */
	static boolean engaged(Player bot, Npc npc) {
		DynamicEvent monsterEvent = DynamicEventService.eventOf(npc);
		if (monsterEvent == null || npc.isInvulnerable() || DynamicEventService.eventOf(bot) != monsterEvent)
			return false;
		if (monsterEvent.bossRallyHold() && npc.getObjectId() == monsterEvent.bossObjectId() && !npc.getAggroList().isHating(bot))
			return false;
		float range = monsterEvent.metaBoss() ? 75 : 50;
		return PositionUtil.isInRange(bot, npc, range);
	}

	/** Whether this bot is currently fighting inside a temporary Boss Event Party. */
	static boolean inEventGroup(Player bot) {
		return DynamicEventService.inEventGroup(bot);
	}

	/** Whether an autonomous event bot is free to join a temporary Boss Event Party alongside a solo player. */
	public static boolean bossPartyEligible(Player bot) {
		return bot != null && bot.isPlayerBot() && bot.isSpawned() && !bot.isDead() && !bot.isInTeam()
			&& !PlayerBotFindGroup.committed(bot) && !com.aionemu.gameserver.services.DuelService.getInstance().isDueling(bot);
	}

	/** Priority order for filling a Boss Event Party: Tank, Healer, Warden, Support, then DPS. */
	public static int bossPartyPriority(Player bot) {
		if (bot == null)
			return 9;
		var role = PlayerBotRules.roleFor(bot.getPlayerClass());
		if (role == PlayerBotRules.Role.TANK)
			return 0;
		if (role == PlayerBotRules.Role.HEALER)
			return 1;
		if (PlayerBotRoadDuty.publicWarden(bot))
			return 2;
		if (role == PlayerBotRules.Role.SUPPORT)
			return 3;
		return 4;
	}

	/** True when this bot is a Tank or Road Warden who can anchor a boss pull during tactical rally. */
	public static boolean frontlineRole(Player bot) {
		return bot != null && (PlayerBotRules.roleFor(bot.getPlayerClass()) == PlayerBotRules.Role.TANK || PlayerBotRoadDuty.publicWarden(bot));
	}

	/** Whether target is a living allied defender inside this bot's Dynamic Event for party-scoped heals, buffs and mantras. */
	static boolean supportMember(Player bot, com.aionemu.gameserver.model.gameobjects.Creature target) {
		if (bot == null || !(target instanceof Player p) || p == bot || p.isDead() || !bot.isPlayerBot() || !bot.isWorldBot() || bot.getPlayerBotOwnerId() != 0)
			return false;
		if (com.aionemu.gameserver.services.DuelService.getInstance().isDueling(bot) || com.aionemu.gameserver.services.DuelService.getInstance().isDueling(p))
			return false;
		return eventAlly(bot, p) && PositionUtil.isInRange(bot, p, 40);
	}

	/** Living allied defenders (bots and nearby human defenders) eligible for this event bot's party heals, buffs and mantras. */
	static List<Player> supportMembers(Player bot) {
		DynamicEvent e = DynamicEventService.eventOf(bot);
		if (e == null || !bot.isPlayerBot() || !bot.isWorldBot() || bot.getPlayerBotOwnerId() != 0)
			return List.of();
		if (com.aionemu.gameserver.services.DuelService.getInstance().isDueling(bot))
			return List.of();
		var result = new LinkedHashSet<Player>();
		if (bot.isInTeam())
			for (Player member : PlayerBotTeams.members(bot))
				if (member != bot && member.isSpawned() && !member.isDead() && !com.aionemu.gameserver.services.DuelService.getInstance().isDueling(member)
					&& PositionUtil.isInRange(bot, member, 40))
					result.add(member);
		for (int id : e.participantBotIds()) {
			if (id == bot.getObjectId())
				continue;
			Player ally = com.aionemu.gameserver.world.World.getInstance().getPlayer(id);
			if (ally != null && supportMember(bot, ally))
				result.add(ally);
		}
		var known = bot.getKnownList();
		if (known != null)
			known.forEachPlayer(p -> {
				if (!p.isPlayerBot() && supportMember(bot, p))
					result.add(p);
			});
		return List.copyOf(result);
	}

	/** Whether bot and target are on the same map/instance and inside the bot's active event area (including dead bot allies for revival). */
	static boolean eventAlly(Player bot, Player target) {
		DynamicEvent e = DynamicEventService.eventOf(bot);
		if (e == null || target == null || target == bot || !target.isSpawned() || (target.isDead() && !target.isPlayerBot())
			|| target.getRace() != bot.getRace() || target.getWorldId() != bot.getWorldId()
			|| target.getInstanceId() != bot.getInstanceId())
			return false;
		double radius = e.metaBoss() ? Math.max(DynamicEventConfig.RADIUS, 100) : DynamicEventConfig.RADIUS;
		return e.spot().distance(target.getX(), target.getY(), target.getZ()) <= radius;
	}

	/** Live defend objective position during DEFEND stages, else the provided fallback spot. */
	private static DynamicEvent.Spot defendSpotOr(DynamicEvent e, DynamicEvent.Spot fallback) {
		if (e.stageKind() == com.aionemu.gameserver.services.dynamicevents.EventChain.Type.DEFEND && e.defendTarget() != 0
			&& com.aionemu.gameserver.world.World.getInstance().findVisibleObject(e.defendTarget()) instanceof Npc obj
			&& obj.isSpawned() && !obj.isDead())
			return new DynamicEvent.Spot(obj.getX(), obj.getY(), obj.getZ());
		return fallback;
	}

	/** A world bot answering an event (not its Warden). */
	static boolean answering(Player bot) {
		return DynamicEventService.eventOf(bot) != null && !DynamicEventService.warden(bot);
	}

	/** Out of combat, an answering bot walks to the live event objective (or boss rally point) and holds tightly on objective stages. */
	static boolean travel(PlayerBotSession session, PlayerBotNavigation navigation) {
		Player bot = session.bot();
		DynamicEvent e = DynamicEventService.eventOf(bot);
		if (e == null)
			return false;
		var objectiveGoal = e.bossRallyHold() ? e.rallySpot() : DynamicEventService.wardenObjectiveSpot(e);
		var goal = defendSpotOr(e, objectiveGoal != null ? objectiveGoal : e.wardenGoal());
		if (PositionUtil.getDistance(bot, goal.x(), goal.y(), goal.z()) <= e.botHoldRange()) {
			navigation.stop();
			return true;
		}
		if (moveWithEventFallback(bot, e, goal, navigation))
			return true;
		// Auxiliary recruit stranded far away across unreachable terrain: release cleanly instead of freezing forever.
		if (e.anchor().warden() != bot.getObjectId() && PositionUtil.getDistance(bot, goal.x(), goal.y(), goal.z()) > 45
			&& DynamicEventService.releaseRecruit(e, bot)) {
			navigation.stop();
			PlayerBotRoadDuty.markEventDutyExited(bot.getObjectId(), e.key());
			return false;
		}
		return true;
	}

	/** Try the primary objective spot, then the event spot / start / nearest road spot so a single cliff or bad camp point never freezes the bot. */
	private static boolean moveWithEventFallback(Player bot, DynamicEvent e, DynamicEvent.Spot goal, PlayerBotNavigation navigation) {
		if (navigation.move(goal.x(), goal.y(), goal.z()) || !navigation.routeFailed())
			return true;
		var spot = e.spot();
		if (spot != null && spot.distance(goal.x(), goal.y(), goal.z()) > 3
			&& (navigation.move(spot.x(), spot.y(), spot.z()) || !navigation.routeFailed()))
			return true;
		DynamicEvent.Spot bestRoad = null;
		double bestDist = Double.MAX_VALUE;
		for (var p : e.anchor().roadSpots()) {
			double d = p.distance(goal.x(), goal.y(), goal.z());
			if (d < bestDist && d > 3) {
				bestDist = d;
				bestRoad = p;
			}
		}
		if (bestRoad != null && (navigation.move(bestRoad.x(), bestRoad.y(), bestRoad.z()) || !navigation.routeFailed()))
			return true;
		var start = e.anchor().start();
		if (start != null && start.distance(goal.x(), goal.y(), goal.z()) > 3
			&& (navigation.move(start.x(), start.y(), start.z()) || !navigation.routeFailed()))
			return true;
		// World Boss rallies share one coordinate for goal/spot/start; probe a grounded rally ring around it before releasing recruits.
		var geo = com.aionemu.gameserver.world.geo.GeoService.getInstance();
		int map = bot.getWorldId(), instance = bot.getInstanceId();
		for (int i = 0; i < 8; i++) {
			double angle = i * (Math.PI / 4.0);
			float rx = goal.x() + (float) (Math.cos(angle) * 14.0), ry = goal.y() + (float) (Math.sin(angle) * 14.0);
			float rz = geo.getZ(map, rx, ry, goal.z() + 4f, goal.z() - 6f, instance);
			if (!Float.isFinite(rz) || Math.abs(rz - goal.z()) > 6f || !PlayerBotWater.safe(bot, rz)
				|| !geo.isPlayerBotLanding(map, instance, rx, ry, rz))
				continue;
			if (navigation.move(rx, ry, rz) || !navigation.routeFailed())
				return true;
		}
		return false;
	}

	/** The calling Warden and any recruited auxiliary Road Wardens leave their patrols while an event runs to rally at the fight/objective. */
	static boolean wardenTravel(PlayerBotRoadDuty.State s, PlayerBotNavigation navigation) {
		if (!PlayerBotWardenConfig.ENABLED)
			return false;
		Player bot = s.session.bot();
		DynamicEvent e = DynamicEventService.eventOf(bot);
		if (e == null) {
			var held = s.route == null ? null : EventWorld.heldSpot(s.route.id());
			if (held == null)
				return false;
			// Raiders hold this road: the Warden falls back to the end of its beat farthest from them and waits for help.
			var points = s.route.points();
			var first = points.getFirst();
			var last = points.getLast();
			var fallback = held.distance(first.x(), first.y(), first.z()) >= held.distance(last.x(), last.y(), last.z()) ? first : last;
			s.progress.reset();
			if (PositionUtil.getDistance(bot, fallback.x(), fallback.y(), fallback.z()) > 6)
				return navigation.move(fallback.x(), fallback.y(), fallback.z());
			navigation.stop();
			return true;
		}
		PlayerBotRoadDuty.releaseGait(bot);
		s.attended = false;
		if (s.visitor != 0)
			PlayerBotWardens.releaseEscort(s, "The road escort paused because a world event broke out nearby.");
		var objectiveGoal = e.bossRallyHold() ? e.rallySpot() : DynamicEventService.wardenObjectiveSpot(e);
		var goal = defendSpotOr(e, objectiveGoal != null ? objectiveGoal : e.wardenGoal());
		double holdRange = e.anchor().warden() == bot.getObjectId() ? e.wardenHoldRange() : e.botHoldRange();
		s.progress.reset();
		if (PositionUtil.getDistance(bot, goal.x(), goal.y(), goal.z()) <= holdRange) {
			navigation.stop();
			return true;
		}
		if (!moveWithEventFallback(bot, e, goal, navigation)
			&& e.anchor().warden() != bot.getObjectId()
			&& PositionUtil.getDistance(bot, goal.x(), goal.y(), goal.z()) > 45
			&& DynamicEventService.releaseRecruit(e, bot)) {
			navigation.stop();
			PlayerBotRoadDuty.markEventDutyExited(bot.getObjectId(), e.key());
			return false;
		}
		return true;
	}

	private PlayerBotDynamicEvents() {
	}
}
