package com.aionemu.gameserver.services.playerbot;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.aionemu.gameserver.configs.main.PlayerBotConfig;
import com.aionemu.gameserver.controllers.SiegeWeaponController;
import com.aionemu.gameserver.controllers.movement.PlayerBotMoveController;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.geoEngine.collision.IgnoreProperties;
import com.aionemu.gameserver.model.PlayerClass;
import com.aionemu.gameserver.model.Race;
import com.aionemu.gameserver.model.TaskId;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.Summon;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.gameobjects.siege.SiegeNpc;
import com.aionemu.gameserver.model.summons.SummonMode;
import com.aionemu.gameserver.model.summons.UnsummonType;
import com.aionemu.gameserver.model.siege.AgentLocation;
import com.aionemu.gameserver.model.siege.ArtifactLocation;
import com.aionemu.gameserver.model.siege.FortressLocation;
import com.aionemu.gameserver.model.siege.OutpostLocation;
import com.aionemu.gameserver.model.siege.SiegeLocation;
import com.aionemu.gameserver.model.siege.SiegeModType;
import com.aionemu.gameserver.model.siege.SiegeRace;
import com.aionemu.gameserver.model.team.TeamType;
import com.aionemu.gameserver.model.team.alliance.PlayerAlliance;
import com.aionemu.gameserver.model.team.alliance.PlayerAllianceService;
import com.aionemu.gameserver.model.team.league.League;
import com.aionemu.gameserver.model.team.league.LeagueService;
import com.aionemu.gameserver.model.templates.npc.AbyssNpcType;
import com.aionemu.gameserver.services.DuelService;
import com.aionemu.gameserver.services.SiegeService;
import com.aionemu.gameserver.services.dynamicevents.DynamicEventService;
import com.aionemu.gameserver.services.panesterra.PanesterraService;
import com.aionemu.gameserver.services.player.PlayerReviveService;
import com.aionemu.gameserver.services.siege.BalaurAssaultService;
import com.aionemu.gameserver.services.summons.SummonsService;
import com.aionemu.gameserver.services.teleport.TeleportService;
import com.aionemu.gameserver.utils.PositionUtil;
import com.aionemu.gameserver.utils.ThreadPoolManager;
import com.aionemu.gameserver.world.World;
import com.aionemu.gameserver.world.WorldMapType;
import com.aionemu.gameserver.world.geo.GeoService;

/**
 * Full fortress siege coordinator for autonomous world bots:
 * - Detached staging & activity (runs even when no human is on the map or online).
 * - Multi-alliance native Leagues (24 per alliance, up to 8 alliances per faction).
 * - Role-balanced drafting across Tanks, Healers, Support and DPS.
 * - Tactical fortress phase machine (Attackers: Shield -> Outer/Inner Gates -> Assault -> Guardian General;
 *   Defenders: Protect Boss -> Clear Assault -> Defend Gates -> Friendly Gate Transit).
 * - Autonomous Reshanta (400010000) flight transit between floating islands with FP-safe landings.
 * - Forward siege respawn so dead bots rejoin their League and battle instead of leaving for 20 min.
 * - Panesterra Belus (10111) faction registration & temple rally points.
 */
public final class PlayerBotSieges {
 private static final Logger log = LoggerFactory.getLogger(PlayerBotSieges.class);
 static final int RESHANTA_MAP = 400010000, BELUS_MAP = 400020000, BELUS_SIEGE = 10111;
 static final float RANGE = 45, ARRIVED = 45, TRAVEL_LIMIT = 3000, GROUP_RADIUS = 1800, INVITE_RADIUS = 400, COMBAT_RADIUS = 240;
 static final long RETRY_MS = 15_000, GIVE_UP_MS = 480_000, AGENT_GIVE_UP_MS = 840_000, SNAPSHOT_MS = 1500, GATE_PASS_COOLDOWN_MS = 5000;
 static final int ALLIANCE_CAP = 24, MAX_ALLIANCES = 8;
 static final AtomicLong TARGETED = new AtomicLong(), TRIPS_STARTED = new AtomicLong(), ARRIVALS = new AtomicLong(),
  AGENT_TRIPS = new AtomicLong(), RESPAWNS = new AtomicLong(), FLIGHTS = new AtomicLong(), GATE_PASSES = new AtomicLong(),
  IDLE_NO_TARGET = new AtomicLong(), IDLE_WITH_TARGET = new AtomicLong(), IDLE_FLYING = new AtomicLong(), UNSTUCK = new AtomicLong(),
  WEAPONS_DEPLOYED = new AtomicLong();
 static final long SIEGE_WEAPON_COST_KINAH = 500_000L, SIEGE_WEAPON_CD_MS = 180_000L;
 static final int SIEGE_WEAPON_DURATION_S = 300;
 private static volatile long lastIdleSampleAt;
 private static volatile String idleSample = "";

 enum Phase { SHIELD, OUTER_GATE, INNER_GATE, ASSAULT, BOSS, DEFEND_GATE, DEFEND_BOSS, HOLD }
 enum SideRole { ATTACKER, DEFENDER }
 record Pos(float x, float y, float z) {}
 record ObjSnapshot(int siegeId, int worldId, SiegeRace owner, boolean underShield, int bossId, int bossLevel,
  int bossHpPercent, Pos boss, List<Pos> shields, List<Pos> outerGates, List<Pos> innerGates,
  List<Pos> assaults, List<Pos> guards, boolean enemyNearBoss, long updatedAt) {}
 private record Trip(int siege, float x, float y, float z, long started) {}
 private record StuckPos(float x, float y, float z, long since) {}
 private record UnreachableTarget(float bx, float by, float bz, long until) {}
 private static final long UNREACHABLE_TARGET_MS = 20_000L;
 private static final class FactionForce {
  final List<PlayerAlliance> alliances = new ArrayList<>();
  League league;
 }

 private static final Map<String, AtomicLong> KINDS = new ConcurrentHashMap<>();
 private static final Set<Integer> SEEN = ConcurrentHashMap.newKeySet();
 private static final Map<Integer, List<float[]>> SPOTS = new ConcurrentHashMap<>();
 private static final Map<String, List<PlayerBotWorldPlacement.Location>> RALLY_CACHE = new ConcurrentHashMap<>();
 private static final Map<Integer, ObjSnapshot> SNAPSHOTS = new ConcurrentHashMap<>();
 private static final Map<Integer, Trip> TRIPS = new ConcurrentHashMap<>();
 private static final Map<Integer, Long> REST = new ConcurrentHashMap<>();
 private static final Map<Integer, StuckPos> STUCK_FLIGHT = new ConcurrentHashMap<>();
 private static final Map<Integer, StuckPos> STUCK_GROUND = new ConcurrentHashMap<>();
 private static final Map<Integer, Integer> PENDING_LANDINGS = new ConcurrentHashMap<>();
 private static final Map<Integer, Long> WEAPON_CD = new ConcurrentHashMap<>();
 private static final Map<Integer, Integer> WEAPON_OWNERS = new ConcurrentHashMap<>();
 private static final Map<Integer, Long> GATE_CD = new ConcurrentHashMap<>();
 private static final Map<Integer, Map<Integer, UnreachableTarget>> UNREACHABLE_TARGETS = new ConcurrentHashMap<>();
 private static final Map<Integer, Integer> ASSIGNED = new ConcurrentHashMap<>();
 private static final Map<Integer, Integer> SIEGE_MEMBERS = new ConcurrentHashMap<>();
 private static final Map<String, FactionForce> FORCES = new ConcurrentHashMap<>();
 private static final Map<String, Long> HUMAN_INVITED = new ConcurrentHashMap<>();

 static boolean enabled() { return PlayerBotConfig.PVP_ENABLED && PlayerBotConfig.PVP_SIEGES; }
 static boolean detached() { return enabled() && PlayerBotConfig.PVP_SIEGE_DETACHED; }
 static boolean fortressAllowed(int siegeId) { return siegeId <= 10000 || PlayerBotConfig.PVP_SIEGE_PANESTERRA && siegeId == BELUS_SIEGE; }
 static boolean locationAllowed(SiegeLocation loc) {
  if (loc == null) return false;
  if (loc instanceof FortressLocation) return fortressAllowed(loc.getLocationId());
  if (loc instanceof AgentLocation) return PlayerBotConfig.PVP_SIEGE_AGENTS;
  if (loc instanceof OutpostLocation) return PlayerBotConfig.PVP_SIEGE_OUTPOSTS;
  if (loc instanceof ArtifactLocation) {
   return (PlayerBotConfig.PVP_SIEGE_ARTIFACT_ASSAULTS && PlayerBotConfig.PVP_SIEGE_ARTIFACT_SQUAD > 0
     && BalaurAssaultService.getInstance().isArtifactAssaultActive(loc.getLocationId()))
    || com.aionemu.gameserver.services.siege.DynamicFortressSiegeService.getInstance().isActiveHoldArtifact(loc.getLocationId());
  }
  return false;
 }
 static boolean isLocationActive(int siegeId) {
  var service = SiegeService.getInstance();
  var loc = service.getSiegeLocation(siegeId);
  return loc != null && service.isSiegeInProgress(siegeId) && locationAllowed(loc);
 }
 static int capFor(SiegeLocation loc) {
  if (loc instanceof ArtifactLocation) return PlayerBotConfig.PVP_SIEGE_ARTIFACT_SQUAD;
  if (loc instanceof FortressLocation || loc instanceof AgentLocation || loc instanceof OutpostLocation)
   return PlayerBotConfig.PVP_SIEGE_PER_FACTION;
  return 0;
 }
 static long giveUpMs(SiegeLocation loc) {
  return loc instanceof AgentLocation ? AGENT_GIVE_UP_MS : GIVE_UP_MS;
 }
 static SideRole sideFor(Race race, SiegeLocation loc) {
  if (loc instanceof AgentLocation) return SideRole.ATTACKER;
  if (loc instanceof OutpostLocation) {
   boolean attacker = loc.getLocationId() == 2111 ? race == Race.ASMODIANS : race == Race.ELYOS;
   return attacker ? SideRole.ATTACKER : SideRole.DEFENDER;
  }
  return SiegeRace.getByRace(race) == loc.getRace() ? SideRole.DEFENDER : SideRole.ATTACKER;
 }
 /** Active fortresses, Agent Fight (8011), Outposts (2111/3111), and ONLY Artifacts with an active Balaur assault. */
 static List<SiegeLocation> activeLocations() {
  if (!enabled()) return List.of();
  var service = SiegeService.getInstance();
  var out = new ArrayList<SiegeLocation>();
  for (var f : service.getFortresses().values())
   if (fortressAllowed(f.getLocationId()) && service.isSiegeInProgress(f.getLocationId())) out.add(f);
  var agent = service.getAgentLocation();
  if (agent != null && PlayerBotConfig.PVP_SIEGE_AGENTS && service.isSiegeInProgress(agent.getLocationId())) out.add(agent);
  if (PlayerBotConfig.PVP_SIEGE_OUTPOSTS) {
   for (var o : service.getOutposts().values())
    if (service.isSiegeInProgress(o.getLocationId())) out.add(o);
  }
  if (PlayerBotConfig.PVP_SIEGE_ARTIFACT_ASSAULTS && PlayerBotConfig.PVP_SIEGE_ARTIFACT_SQUAD > 0) {
   for (int id : BalaurAssaultService.getInstance().getActiveArtifactAssaultIds()) {
    var art = service.getArtifacts().get(id);
    if (art != null && service.isSiegeInProgress(id)) out.add(art);
   }
  }
  for (int id : com.aionemu.gameserver.services.siege.DynamicFortressSiegeService.getInstance().activeHoldArtifactIds()) {
   var art = service.getArtifacts().get(id);
   if (art != null && service.isSiegeInProgress(id) && !out.contains(art)) out.add(art);
  }
  return out;
 }
 static boolean inSiegeTeam(Player bot) { return bot != null && SIEGE_MEMBERS.containsKey(bot.getObjectId()); }
 public static boolean isBotParticipant(int playerId) {
  if (ASSIGNED.containsKey(playerId) || SIEGE_MEMBERS.containsKey(playerId)) return true;
  Player p = World.getInstance().getPlayer(playerId);
  return p != null && p.isPlayerBot();
 }
 static int assignedSiege(Player bot) {
  if (bot == null || !enabled()) return 0;
  Integer id = ASSIGNED.get(bot.getObjectId());
  if (id == null) return 0;
  if (!isLocationActive(id)) {
   ASSIGNED.remove(bot.getObjectId(), id);
   return 0;
  }
  return id;
 }
 public static boolean activeParticipant(Player bot) {
  return bot != null && bot.isWorldBot() && bot.getPlayerBotOwnerId() == 0 && assignedSiege(bot) != 0;
 }
 static boolean activeForFortress(Player bot, int siegeId) {
  return bot != null && bot.isWorldBot() && assignedSiege(bot) == siegeId;
 }
 static int artifactAssignedTotal(Race race) {
  int count = 0;
  var service = SiegeService.getInstance();
  for (var e : ASSIGNED.entrySet()) {
   if (!(service.getSiegeLocation(e.getValue()) instanceof ArtifactLocation)) continue;
   Player p = World.getInstance().getPlayer(e.getKey());
   if (p != null && p.getRace() == race) count++;
  }
  return count;
 }
 private static int assignedCount(int siegeId, Race race) {
  int count = 0;
  for (var e : ASSIGNED.entrySet()) {
   if (e.getValue() != siegeId) continue;
   Player p = World.getInstance().getPlayer(e.getKey());
   if (p != null && p.getRace() == race) count++;
  }
  return count;
 }
 static void assign(Player bot, int siegeId) {
  if (bot == null || siegeId <= 0) return;
  ASSIGNED.put(bot.getObjectId(), siegeId);
  if (siegeId > 10000) {
   try { PanesterraService.getInstance().registerBot(siegeId, bot); }
   catch (RuntimeException e) { log.warn("Panesterra bot registration skipped for {} in {}: {}", bot.getName(), siegeId, e.getMessage()); }
  }
 }
 static boolean inActiveSiegeCombat(Player bot) {
  int siegeId = assignedSiege(bot);
  if (siegeId == 0) return false;
  var center = anchor(siegeId);
  if (center == null) return false;
  var loc = SiegeService.getInstance().getSiegeLocation(siegeId);
  if (loc == null || bot.getWorldId() != loc.getWorldId() || bot.getInstanceId() != 1) return false;
  return PositionUtil.getDistance(bot, center[0], center[1], center[2]) <= COMBAT_RADIUS;
 }
 static boolean activeSiegeMap(int worldId) {
  if (!enabled()) return false;
  for (var loc : activeLocations())
   if (loc.getWorldId() == worldId) return true;
  return false;
 }
 static int allianceCount(int perFaction) {
  if (perFaction <= 0) return 0;
  return Math.max(1, Math.min(MAX_ALLIANCES, (perFaction + ALLIANCE_CAP - 1) / ALLIANCE_CAP));
 }
 static String kind(boolean balaur, Object location) {
  if (balaur) return "Balaur assault";
  return location instanceof com.aionemu.gameserver.model.siege.AgentLocation ? "agent fight"
   : location instanceof com.aionemu.gameserver.model.siege.ArtifactLocation ? "artifact"
   : location instanceof com.aionemu.gameserver.model.siege.OutpostLocation ? "outpost" : "fortress";
 }
 /** Every bot joins an Agent fight on its map (agent_all_bots); other sieges draw PvP-leaning bots only. */
 static boolean traveller(boolean pvpLeaning, boolean agentFight, boolean agentAll) { return pvpLeaning || agentFight && agentAll; }
 static boolean traveller(boolean pvpLeaning, boolean agentFight, boolean agentAll, boolean fortressFight, boolean fortressAll) {
  return traveller(pvpLeaning, agentFight, agentAll) || fortressFight && fortressAll;
 }
 static int minLevel(int bossLevel) { return bossLevel <= 0 ? 50 : Math.max(1, bossLevel - 10); }
 static boolean levelEligible(int botLevel, int bossLevel) { return botLevel >= minLevel(bossLevel); }
 static boolean objective(boolean enabled, boolean siegeNpc, boolean inProgress, boolean enemy, boolean alive, boolean inReach) {
  return enabled && siegeNpc && inProgress && enemy && alive && inReach;
 }
 static Phase choosePhase(SideRole role, boolean underShield, boolean hasShield, boolean hasOuterGate,
  boolean hasInnerGate, boolean hasAssault, boolean hasBoss, int bossHpPercent, boolean enemyNearBoss, int squadSlot) {
  if (role == SideRole.ATTACKER) {
   // Breach outer/inner gates first (field generators sit inside the gates on most fortresses, e.g. Divine 1011).
   if (hasOuterGate) return Phase.OUTER_GATE;
   if (hasInnerGate) return Phase.INNER_GATE;
   if (underShield && hasShield) return Phase.SHIELD;
   if (hasAssault && Math.floorMod(squadSlot, 4) == 0) return Phase.ASSAULT;
   return hasBoss ? Phase.BOSS : Phase.HOLD;
  }
  if (hasBoss && (bossHpPercent < 95 || enemyNearBoss)) return Phase.DEFEND_BOSS;
  if (hasAssault) return Phase.ASSAULT;
  if (hasOuterGate || hasInnerGate) return Phase.DEFEND_GATE;
  return hasBoss ? Phase.DEFEND_BOSS : Phase.HOLD;
 }
 static float cruiseAltitude(float fromZ, float goalZ) { return Math.max(fromZ, goalZ) + 22f; }
 static float[] spreadOffset(int seed, float radius) {
  if (radius <= 0f) return new float[]{0f, 0f};
  double angle = Math.floorMod(seed * 2654435761L, 360) * Math.PI / 180.0;
  float r = radius * (0.45f + 0.55f * (Math.floorMod(seed * 7919, 100) / 100f));
  return new float[]{(float) Math.cos(angle) * r, (float) Math.sin(angle) * r};
 }
 static int rolePriority(PlayerBotRules.Role role) {
  return switch (role) {
   case TANK -> 0;
   case HEALER -> 1;
   case SUPPORT -> 2;
   default -> 3;
  };
 }
 static List<PlayerBotSession> balanceCandidates(List<PlayerBotSession> candidates, int limit) {
  if (limit <= 0 || candidates.isEmpty()) return List.of();
  var tanks = new ArrayList<PlayerBotSession>();
  var healers = new ArrayList<PlayerBotSession>();
  var supports = new ArrayList<PlayerBotSession>();
  var dps = new ArrayList<PlayerBotSession>();
  for (var s : candidates) {
   switch (PlayerBotRules.roleFor(s.bot().getPlayerClass())) {
    case TANK -> tanks.add(s);
    case HEALER -> healers.add(s);
    case SUPPORT -> supports.add(s);
    default -> dps.add(s);
   }
  }
  // Balanced raid ratio per wave: ~1 tank, ~1 healer, ~1 support, ~3 dps repeated.
  var out = new ArrayList<PlayerBotSession>(Math.min(limit, candidates.size()));
  int ti = 0, hi = 0, si = 0, di = 0;
  while (out.size() < limit && (ti < tanks.size() || hi < healers.size() || si < supports.size() || di < dps.size())) {
   if (ti < tanks.size() && out.size() < limit) out.add(tanks.get(ti++));
   if (hi < healers.size() && out.size() < limit) out.add(healers.get(hi++));
   if (si < supports.size() && out.size() < limit) out.add(supports.get(si++));
   for (int k = 0; k < 3 && di < dps.size() && out.size() < limit; k++) out.add(dps.get(di++));
  }
  return out;
 }
 static int bossLevel(int siegeId) {
  var snap = SNAPSHOTS.get(siegeId);
  if (snap != null && snap.bossLevel() > 0) return snap.bossLevel();
  var siege = SiegeService.getInstance().getSiege(siegeId);
  var boss = siege == null ? null : siege.getBoss();
  return boss == null ? 0 : boss.getLevel();
 }
 static float[] anchor(int siegeId) {
  var snap = SNAPSHOTS.get(siegeId);
  if (snap != null && snap.boss() != null) return new float[]{snap.boss().x(), snap.boss().y(), snap.boss().z()};
  var siege = SiegeService.getInstance().getSiege(siegeId);
  var boss = siege == null ? null : siege.getBoss();
  if (boss != null && boss.isSpawned()) return new float[]{boss.getX(), boss.getY(), boss.getZ()};
  var all = spots(siegeId);
  return all.isEmpty() ? null : all.getFirst();
 }
 /** An enemy combat siege NPC of a running siege (never non-combat dialogs/flags/springs/mines/immune agents), within reach and LOS. */
 static boolean mechanicEnemy(Player bot, Npc npc, List<Player> party) {
  if (!enabled() || !(npc instanceof SiegeNpc siege) || !PlayerBotSiegeTargets.attackable(npc)) return false;
  var loc = SiegeService.getInstance().getSiegeLocation(siege.getSiegeId());
  boolean inProgress = SiegeService.getInstance().isSiegeInProgress(siege.getSiegeId())
   && (!(loc instanceof ArtifactLocation) || BalaurAssaultService.getInstance().isArtifactAssaultActive(siege.getSiegeId()));
  boolean yes = objective(true, true, inProgress, bot.isEnemy(npc), !npc.isDead(),
   npc.getWorldId() == bot.getWorldId() && npc.getInstanceId() == bot.getInstanceId() && PositionUtil.isInRange(bot, npc, RANGE)
    && PlayerBotTargetEligibility.visible(bot, npc) && GeoService.getInstance().canSee(bot, npc));
  if (yes && SEEN.add(npc.getObjectId())) {
   TARGETED.incrementAndGet();
   if (SEEN.size() > 20000) SEEN.clear();
   KINDS.computeIfAbsent(kind(npc.getRace() == Race.DRAKAN, loc), k -> new AtomicLong()).incrementAndGet();
  }
  return yes;
 }
 static int objectivePriority(boolean attacker, boolean isThreatening, boolean isHumanTarget, boolean isGuardTower, boolean isDoor, boolean isShield, boolean isBoss, boolean isAssault) {
  if (isHumanTarget || isThreatening) return 0;
  if (attacker) {
   if (isGuardTower) return 1;
   if (isDoor) return 2;
   if (isShield) return 3;
   if (isBoss) return 4;
   return 5;
  }
  return isAssault ? 1 : 2;
 }
 static void markUnreachable(Player bot, Creature target, long now) {
  if (bot == null || target == null) return;
  var map = UNREACHABLE_TARGETS.computeIfAbsent(bot.getObjectId(), k -> new ConcurrentHashMap<>());
  if (map.size() > 16) map.entrySet().removeIf(e -> now >= e.getValue().until());
  map.put(target.getObjectId(), new UnreachableTarget(bot.getX(), bot.getY(), bot.getZ(), now + UNREACHABLE_TARGET_MS));
 }
 static boolean isUnreachable(Player bot, Creature target, long now) {
  if (bot == null || target == null) return false;
  var map = UNREACHABLE_TARGETS.get(bot.getObjectId());
  if (map == null) return false;
  var entry = map.get(target.getObjectId());
  if (entry == null) return false;
  if (now >= entry.until()
   || Math.hypot(bot.getX() - entry.bx(), bot.getY() - entry.by()) >= 8.0
   || Math.abs(bot.getZ() - entry.bz()) >= 4.0) {
   map.remove(target.getObjectId(), entry);
   return false;
  }
  return true;
 }
 /** Prefer visible combat enemies: human targets & active threats first, then towers, gates, shields, assault commanders, bosses. */
 static List<Npc> focusEnemies(Player bot, List<Npc> enemies, List<Player> party, long now) {
  if (!enabled() || !activeParticipant(bot) || enemies.isEmpty()) return enemies;
  int siegeId = assignedSiege(bot);
  var loc = SiegeService.getInstance().getSiegeLocation(siegeId);
  if (loc == null) return enemies;
  boolean attacker = sideFor(bot.getRace(), loc) == SideRole.ATTACKER;
  var visible = new ArrayList<Npc>(enemies.size());
  for (var n : enemies) {
   if (PlayerBotSiegeTargets.nonCombatOrHazard(PlayerBotSiegeTargets.classify(n, loc.getRace()))) continue;
   if (GeoService.getInstance().canSee(bot, n)) visible.add(n);
  }
  // Never drop to an empty target list while enemies remain non-empty (causes engaged/idle deadlock).
  var pool = visible.isEmpty() ? enemies : visible;
  var reachable = new ArrayList<Npc>(pool.size());
  for (var n : pool) {
   if (!isUnreachable(bot, n, now)) reachable.add(n);
  }
  if (!reachable.isEmpty()) pool = reachable;
  var sameElev = new ArrayList<Npc>(pool.size());
  for (var n : pool) {
   if (Math.abs(n.getZ() - bot.getZ()) <= 12f) sameElev.add(n);
  }
  if (!sameElev.isEmpty()) pool = sameElev;
  int bestPrio = Integer.MAX_VALUE;
  var focused = new ArrayList<Npc>();
  for (var n : pool) {
   boolean isThreatening = n.getAggroList().isHating(bot)
    || party.stream().anyMatch(p -> !p.isDead() && p.isSpawned() && PositionUtil.isInRange(bot, p, RANGE)
     && (n.getAggroList().isHating(p) || n.getTarget() == p));
   boolean isHumanTarget = party.stream().anyMatch(p -> !p.isPlayerBot() && !p.isDead() && p.getTarget() == n);
   var kind = PlayerBotSiegeTargets.classify(n, loc.getRace());
   if (kind == PlayerBotSiegeTargets.Kind.AGENT && n.getEffectController() != null
    && n.getEffectController().hasAbnormalEffect(PlayerBotSiegeTargets.EMPOWERED_AGENT_IMMUNE_BUFF)) continue;
   int prio = PlayerBotSiegeTargets.objectivePriority(attacker, isThreatening, isHumanTarget, kind);
   if (prio < bestPrio) {
    bestPrio = prio;
    focused.clear();
    focused.add(n);
   } else if (prio == bestPrio) {
    focused.add(n);
   }
  }
  return focused.isEmpty() ? pool : focused;
 }
 /** Deterministic primary gate so opposing attackers converge on the same gate for real PvP and faster breaches. */
 static Pos primaryGate(List<Pos> gates) {
  if (gates == null || gates.isEmpty()) return null;
  Pos best = gates.getFirst();
  for (int i = 1; i < gates.size(); i++) {
   Pos g = gates.get(i);
   if (g.x() < best.x() - 1f || Math.abs(g.x() - best.x()) <= 1f && g.y() < best.y()) best = g;
  }
  return best;
 }
 /** Stand on the open apron outside a gate (away from side walls and shields) with lateral fan spread. */
 static float[] gateApproachPoint(Pos gate, Pos boss, int seed, float outDist, float lateralOffset) {
  double dx = boss == null ? 0 : gate.x() - boss.x();
  double dy = boss == null ? 1 : gate.y() - boss.y();
  double len = Math.hypot(dx, dy);
  double ux = len < 1.0 ? 0.0 : dx / len;
  double uy = len < 1.0 ? 1.0 : dy / len;
  double px = -uy, py = ux;
  float tx = gate.x() + (float) (ux * outDist + px * lateralOffset);
  float ty = gate.y() + (float) (uy * outDist + py * lateralOffset);
  return new float[]{tx, ty, gate.z()};
 }
 /** Real walkable floor ignoring shields, walk blockers and >45-degree slopes. */
 private static float realGroundBelow(GeoService geo, int worldId, float x, float y, float z, float down) {
  return geo.playerBotStaticFloor(worldId, 1, x, y, z + 4f, z - down);
 }
 /** Shield-safe ray/flight ignore properties for siege attackers facing an active enemy shield dome. */
 static IgnoreProperties flightIgnore(Creature actor) {
  if (!(actor instanceof Player bot) || !enabled() || !activeParticipant(bot)) return IgnoreProperties.ANY_RACE;
  var loc = SiegeService.getInstance().getSiegeLocation(assignedSiege(bot));
  return loc != null && loc.isUnderShield() && loc.getRace() != SiegeRace.getByRace(bot.getRace())
   ? IgnoreProperties.of(bot.getRace(), 0) : IgnoreProperties.ANY_RACE;
 }
 private static boolean checkStuckFlight(Player bot, int siegeId, long now, long limitMs) {
  int id = bot.getObjectId();
  float bx = bot.getX(), by = bot.getY(), bz = bot.getZ();
  var s = STUCK_FLIGHT.get(id);
  if (s == null || Math.hypot(bx - s.x(), by - s.y()) >= 8.0 || Math.abs(bz - s.z()) >= 8.0) {
   STUCK_FLIGHT.put(id, new StuckPos(bx, by, bz, now));
   return false;
  }
  if (now - s.since() >= limitMs && recoverToRally(bot, siegeId)) {
   STUCK_FLIGHT.remove(id);
   TRIPS.remove(id);
   UNSTUCK.incrementAndGet();
   return true;
  }
  return false;
 }
 private static boolean checkBuriedGround(Player bot, int siegeId, long now) {
  if (bot == null || bot.isFlying() || bot.isDead()) return false;
  int id = bot.getObjectId();
  float bx = bot.getX(), by = bot.getY(), bz = bot.getZ();
  float roof = GeoService.getInstance().playerBotStaticFloor(bot.getWorldId(), 1, bx, by, bz + 3.2f, bz + 0.8f);
  if (!Float.isFinite(roof)) {
   STUCK_GROUND.remove(id);
   return false;
  }
  var s = STUCK_GROUND.get(id);
  if (s == null || Math.hypot(bx - s.x(), by - s.y()) >= 8.0 || Math.abs(bz - s.z()) >= 8.0) {
   STUCK_GROUND.put(id, new StuckPos(bx, by, bz, now));
   return false;
  }
  if (now - s.since() >= 15_000L && recoverToRally(bot, siegeId)) {
   STUCK_GROUND.remove(id);
   TRIPS.remove(id);
   UNSTUCK.incrementAndGet();
   return true;
  }
  return false;
 }
 /** Land flying siege bots when engaged near real ground objectives, or take off in Reshanta for vertical LOS-blocked targets. */
 static boolean landForCombat(Player bot, Creature target) {
  if (!enabled() || bot == null || bot.isDead() || bot.isCasting() || !activeParticipant(bot)) return false;
  var geo = GeoService.getInstance();
  if (!bot.isFlying()) {
   // Mode A fix: grounded bot below an elevated pillar/ledge defender (e.g. +21..24m overhead, LOS blocked):
   // fly up in Reshanta if allowed, otherwise mark unreachable so combat switches to a reachable enemy.
   if (target != null && PositionUtil.isInRange(bot, target, RANGE)
    && Math.abs(target.getZ() - bot.getZ()) > 18f && !geo.canSee(bot, target)) {
    long now = System.currentTimeMillis();
    if (bot.getWorldId() == RESHANTA_MAP && bot.getFlyReuseTime() <= now
     && bot.getLifeStats().getCurrentFp() * 100 / Math.max(1, bot.getLifeStats().getMaxFp()) >= 30
     && bot.getFlyController().startFly(true, false)) {
     IgnoreProperties ignore = flightIgnore(bot);
     if (steerFlight(bot, target.getX(), target.getY(), target.getZ() + 2f, target.getZ(), ignore)) {
      STUCK_FLIGHT.remove(bot.getObjectId());
      FLIGHTS.incrementAndGet();
      return true;
     }
     bot.getFlyController().endFly(true);
    }
    markUnreachable(bot, target, now);
   }
   return false;
  }
  float groundHere = realGroundBelow(geo, bot.getWorldId(), bot.getX(), bot.getY(), bot.getZ(), 30f);
  boolean safeGround = Float.isFinite(groundHere) && Math.abs(bot.getZ() - groundHere) <= 25f
   && geo.isPlayerBotLanding(bot.getWorldId(), 1, bot.getX(), bot.getY(), groundHere);
  boolean canLandHere = safeGround;
  if (canLandHere && target != null) {
   if (!PositionUtil.isInRange(bot, target, RANGE)) canLandHere = false;
   else if (Math.abs(target.getZ() - groundHere) > 18f || !geo.canSee(bot, target)) canLandHere = false;
  } else if (canLandHere) {
   int siegeId = assignedSiege(bot);
   var center = anchor(siegeId);
   if (center == null || PositionUtil.getDistance(bot, center[0], center[1], center[2]) > COMBAT_RADIUS) canLandHere = false;
  }
  if (canLandHere) {
   landSafely(bot, assignedSiege(bot));
   return true;
  }
  int siegeId = assignedSiege(bot);
  long now = System.currentTimeMillis();
  // Never freeze mid-air when hovering off an island edge (g=NaN) or over a slope too far below target:
  // track net displacement so bouncing against a shield dome still triggers rally recovery after 10 s.
  if (checkStuckFlight(bot, siegeId, now, 10_000L)) return true;
  if (target != null && bot.getWorldId() == RESHANTA_MAP && (!safeGround || PositionUtil.getDistance(bot, target) > 10f)) {
   IgnoreProperties ignore = flightIgnore(bot);
   if (steerFlight(bot, target.getX(), target.getY(), target.getZ() + 2f, target.getZ(), ignore)) {
    FLIGHTS.incrementAndGet();
    return true;
   }
  }
  return false;
 }
 static void recordIdleCombat(Player bot, Creature target, boolean canAttack) {
  if (bot == null) return;
  if (bot.isFlying()) IDLE_FLYING.incrementAndGet();
  if (target == null) IDLE_NO_TARGET.incrementAndGet();
  else IDLE_WITH_TARGET.incrementAndGet();
  long now = System.currentTimeMillis();
  if (now - lastIdleSampleAt < 10_000L) return;
  lastIdleSampleAt = now;
  var geo = GeoService.getInstance();
  float g = realGroundBelow(geo, bot.getWorldId(), bot.getX(), bot.getY(), bot.getZ(), 30f);
  float atkRange = Math.max(1.5f, bot.getGameStats().getAttackRange().getCurrent() / 1000f);
  String tInfo = target == null ? "null" : target.getName() + String.format(Locale.ROOT, "@(%.0f,%.0f,%.0f) d=%.1f inAtk=%s see=%s",
   target.getX(), target.getY(), target.getZ(), PositionUtil.getDistance(bot, target),
   PositionUtil.isInAttackRange(bot, target, atkRange), geo.canSee(bot, target));
  idleSample = bot.getName() + String.format(Locale.ROOT, "(%.0f,%.0f,%.0f) %s fly=%s mv=%s atk=%s hp=%d mp=%d rng=%.1f g=%s fp=%d t=%s",
   bot.getX(), bot.getY(), bot.getZ(), bot.getPlayerClass().name(), bot.isFlying(),
   bot.getMoveController().isInMove(), canAttack,
   bot.getLifeStats().getHpPercentage(), bot.getLifeStats().getMpPercentage(), atkRange,
   Float.isFinite(g) ? String.format(Locale.ROOT, "%.1f", g) : "NaN",
   bot.getLifeStats().getCurrentFp(), tInfo);
 }
 static void playerLogout(int playerId) {
  String suffix = ":" + playerId;
  HUMAN_INVITED.keySet().removeIf(k -> k.endsWith(suffix));
 }
 /** Returns {itemId, skillId, npcId} for authentic faction/level siege weapons (188000000..188000003 -> 201054..201057). */
 static int[] siegeWeaponSpec(Race race, int level) {
  if (race == null || level < 40) return null;
  if (race == Race.ELYOS) return level >= 50 ? new int[]{188000002, 12121, 201056} : new int[]{188000000, 12040, 201054};
  if (race == Race.ASMODIANS) return level >= 50 ? new int[]{188000003, 12122, 201057} : new int[]{188000001, 12041, 201055};
  return null;
 }
 private static boolean validWeaponObjective(Player bot, int siegeId, Creature target) {
  if (!(target instanceof SiegeNpc sn) || sn.getSiegeId() != siegeId || target.isDead() || !target.isSpawned()
   || target.getWorldId() != bot.getWorldId() || target.getInstanceId() != bot.getInstanceId()
   || !bot.isEnemy(target) || !PositionUtil.isInRange(bot, target, RANGE) || !GeoService.getInstance().canSee(bot, target)) return false;
  return PlayerBotSiegeTargets.isValidSiegeWeaponTarget(bot, target);
 }
 private static Creature findWeaponTarget(Player bot, int siegeId, Creature preferred) {
  if (validWeaponObjective(bot, siegeId, preferred)) return preferred;
  final Creature[] best = {null};
  final double[] bestD = {RANGE + 1};
  bot.getKnownList().forEachNpc(npc -> {
   if (!validWeaponObjective(bot, siegeId, npc)) return;
   double d = PositionUtil.getDistance(bot, npc);
   if (d < bestD[0]) { bestD[0] = d; best[0] = npc; }
  });
  return best[0];
 }
 private static int activeFactionWeapons(int siegeId, Race race) {
  int count = 0;
  var it = WEAPON_OWNERS.entrySet().iterator();
  while (it.hasNext()) {
   var e = it.next();
   Player p = World.getInstance().getPlayer(e.getKey());
   if (p == null || !p.isSpawned() || p.getSummon() == null || p.getSummon().isDead() || !p.getSummon().isSpawned()
    || !(p.getSummon().getController() instanceof SiegeWeaponController)) {
    it.remove();
    continue;
   }
   if (e.getValue() == siegeId && p.getRace() == race) count++;
  }
  return count;
 }
 private static void releaseSiegeWeapon(Player bot) {
  if (bot == null) return;
  WEAPON_OWNERS.remove(bot.getObjectId());
  Summon s = bot.getSummon();
  if (s != null && s.getController() instanceof SiegeWeaponController) {
   try { SummonsService.release(s, UnsummonType.UNSPECIFIED); } catch (RuntimeException ignored) {}
  }
 }
 /** Deploy and command real native Aion siege weapons (201054..201057) against gates and Guardian Generals. */
 static void tickSiegeWeapon(Player bot, Creature target, long now) {
  if (!enabled() || bot == null || !activeParticipant(bot)) return;
  int siegeId = assignedSiege(bot);
  if (siegeId == 0) return;
  Summon summon = bot.getSummon();
  if (summon != null && summon.getController() instanceof SiegeWeaponController controller) {
   if (summon.isDead() || !summon.isSpawned()) { WEAPON_OWNERS.remove(bot.getObjectId()); return; }
   WEAPON_OWNERS.put(bot.getObjectId(), siegeId);
   Creature obj = findWeaponTarget(bot, siegeId, target);
   if (obj != null && controller.isValidTarget(obj) && (summon.getMode() != SummonMode.ATTACK || summon.getTarget() != obj)) {
    if (summon.getKnownList().getObject(obj.getObjectId()) == null) summon.getKnownList().update();
    SummonsService.doMode(SummonMode.ATTACK, summon, obj.getObjectId(), null);
   }
   return;
  }
  if (!PlayerBotConfig.PVP_SIEGE_WEAPONS || PlayerBotConfig.PVP_SIEGE_WEAPONS_PER_FACTION <= 0
   || bot.getPlayerClass() == PlayerClass.SPIRIT_MASTER || summon != null
   || bot.isDead() || bot.isFlying() || bot.isCasting() || bot.getInventory() == null) return;
  var loc = SiegeService.getInstance().getSiegeLocation(siegeId);
  if (loc == null || sideFor(bot.getRace(), loc) == SideRole.DEFENDER) return;
  if (now < WEAPON_CD.getOrDefault(bot.getObjectId(), 0L)) return;
  int[] spec = siegeWeaponSpec(bot.getRace(), bot.getLevel());
  if (spec == null) return;
  Creature obj = findWeaponTarget(bot, siegeId, target);
  if (obj == null) return;
  if (activeFactionWeapons(siegeId, bot.getRace()) >= PlayerBotConfig.PVP_SIEGE_WEAPONS_PER_FACTION) return;
  boolean spentItem = bot.getInventory().getItemCountByItemId(spec[0]) > 0 && bot.getInventory().decreaseByItemId(spec[0], 1);
  boolean spentKinah = false;
  if (!spentItem) {
   if (bot.getInventory().getKinah() < SIEGE_WEAPON_COST_KINAH || !bot.getInventory().tryDecreaseKinah(SIEGE_WEAPON_COST_KINAH)) return;
   spentKinah = true;
  }
  Summon weapon = SummonsService.createSummon(bot, spec[2], spec[1], 1, SIEGE_WEAPON_DURATION_S);
  if (weapon == null) {
   if (spentKinah) bot.getInventory().increaseKinah(SIEGE_WEAPON_COST_KINAH);
   WEAPON_CD.put(bot.getObjectId(), now + 30_000L);
   return;
  }
  var task = ThreadPoolManager.getInstance().schedule(() -> weapon.getController().release(UnsummonType.UNSPECIFIED), SIEGE_WEAPON_DURATION_S * 1000L);
  weapon.getController().addTask(TaskId.DESPAWN, task);
  bot.getEffectController().removePetOrderUnSummonEffects();
  WEAPON_OWNERS.put(bot.getObjectId(), siegeId);
  WEAPON_CD.put(bot.getObjectId(), now + SIEGE_WEAPON_CD_MS);
  WEAPONS_DEPLOYED.incrementAndGet();
  if (weapon.getController() instanceof SiegeWeaponController controller && controller.isValidTarget(obj)) {
   if (weapon.getKnownList().getObject(obj.getObjectId()) == null) weapon.getKnownList().update();
   SummonsService.doMode(SummonMode.ATTACK, weapon, obj.getObjectId(), null);
  }
 }
 /** Ground spawn points of a siege location from static data: where its gates, guards and lord stand. */
 static List<float[]> spots(int siege) {
  return SPOTS.computeIfAbsent(siege, id -> {
   var points = new ArrayList<float[]>();
   for (var group : DataManager.SPAWNS_DATA.getSiegeSpawnsByLocId(id))
    for (var s : group.getSpawnTemplates())
     if (!s.isAerialSpawn()) points.add(new float[]{s.getX(), s.getY(), s.getZ()});
   return List.copyOf(points);
  });
 }
 static float[] nearest(List<float[]> spots, float x, float y, float z, float limit) {
  float[] best = null; double closest = limit;
  for (var p : spots) {
   double d = Math.sqrt(Math.pow(p[0] - x, 2) + Math.pow(p[1] - y, 2) + Math.pow(p[2] - z, 2));
   if (d <= closest) { closest = d; best = p; }
  }
  return best;
 }
 static boolean eligibleParticipant(Player bot, int siegeId, int worldId, int bossLvl) {
  if (bot == null || !bot.isWorldBot() || bot.getPlayerBotOwnerId() != 0 || !bot.isSpawned()) return false;
  if (bot.getWorldId() != worldId || bot.getInstanceId() != 1 || bot.isInInstance()) return false;
  if (!levelEligible(bot.getLevel(), bossLvl)) return false;
  if (PlayerBotRoadDuty.assigned(bot) || PlayerBotFindGroup.committed(bot) || DynamicEventService.eventOf(bot) != null) return false;
  if (bot.isInTeam() && !inSiegeTeam(bot)) return false;
  return assignedSiege(bot) == siegeId;
 }
 static List<PlayerBotWorldPlacement.Location> rallySpots(int siegeId, Race race, int map, float fx, float fy, float fz) {
  String key = siegeId + ":" + race.name();
  var cached = RALLY_CACHE.get(key);
  if (cached != null) return cached;
  var geo = GeoService.getInstance();
  var found = new ArrayList<PlayerBotWorldPlacement.Location>();
  if (siegeId == BELUS_SIEGE && map == BELUS_MAP) {
   // Native Panesterra temple start spots (PanesterraTeam.java).
   float[][] temples = race == Race.ELYOS
    ? new float[][]{{550.663f, 552.074f, 1484.714f}, {551.551f, 1496.771f, 1484.714f}}
    : new float[][]{{1494.988f, 1495.968f, 1484.714f}, {1495.438f, 551.718f, 1484.714f}};
   for (var t : temples) addRingLandings(found, geo, race, map, t[0], t[1], t[2], new float[]{0, 8, 16}, 8);
  } else if (map == RESHANTA_MAP) {
   // Flank the primary gate from opposing sides so Elyos & Asmodians clash outside the same gate instead of opposite walls.
   var snap = SNAPSHOTS.get(siegeId);
   var gate = snap != null ? primaryGate(snap.outerGates()) : null;
   double gateAngle = gate != null ? Math.atan2(gate.y() - fy, gate.x() - fx) : Math.PI * 0.5;
   double baseAngle = gateAngle + (race == Race.ELYOS ? Math.PI * 0.28 : -Math.PI * 0.28);
   for (float radius : new float[]{170, 220, 280, 360, 440}) {
    for (int i = -4; i <= 4; i++) {
     double ang = baseAngle + i * (Math.PI / 14.0);
     float lx = fx + (float) (Math.cos(ang) * radius), ly = fy + (float) (Math.sin(ang) * radius);
     float lz = realGroundBelow(geo, map, lx, ly, fz + 80f, 190f);
     if (Float.isFinite(lz) && lz >= fz - 110f && lz <= fz + 75f && geo.isPlayerBotLanding(map, 1, lx, ly, lz))
      found.add(new PlayerBotWorldPlacement.Location(race, map, lx, ly, lz, 1, 65, false, false));
     if (found.size() >= 20) break;
    }
    if (found.size() >= 12) break;
   }
  }
  if (found.size() < 6) {
   var all = PlayerBotWorldPlacement.locations();
   var own = all.stream().filter(p -> p.map() == map && p.race() == race && !p.city() && dist(p, fx, fy, fz) >= 200 && dist(p, fx, fy, fz) <= (map == RESHANTA_MAP ? 1200 : 1500))
    .sorted(Comparator.comparingDouble(p -> dist(p, fx, fy, fz)))
    .filter(p -> geo.isPlayerBotLanding(map, 1, p.x(), p.y(), p.z())).limit(16).toList();
   found.addAll(own);
   if (found.isEmpty()) {
    // Opposing homeland fallback (e.g., Asmodians in Inggison, Elyos in Gelkmaros): neutral field camps.
    var neutral = all.stream().filter(p -> p.map() == map && !p.city() && !p.hub() && dist(p, fx, fy, fz) >= 250 && dist(p, fx, fy, fz) <= 1500)
     .sorted(Comparator.comparingDouble(p -> dist(p, fx, fy, fz)))
     .filter(p -> geo.isPlayerBotLanding(map, 1, p.x(), p.y(), p.z())).limit(16).toList();
    found.addAll(neutral);
   }
  }
  if (!found.isEmpty()) {
   var frozen = List.copyOf(found);
   RALLY_CACHE.put(key, frozen);
   return frozen;
  }
  return List.of();
 }
 private static void addRingLandings(List<PlayerBotWorldPlacement.Location> out, GeoService geo, Race race, int map,
  float cx, float cy, float cz, float[] radii, int steps) {
  for (float r : radii) {
   int count = r <= 0 ? 1 : steps;
   for (int i = 0; i < count; i++) {
    double a = i * (2.0 * Math.PI / count);
    float lx = cx + (float) (Math.cos(a) * r), ly = cy + (float) (Math.sin(a) * r);
    float lz = realGroundBelow(geo, map, lx, ly, cz + 8f, 20f);
    if (Float.isFinite(lz) && Math.abs(lz - cz) <= 12f && geo.isPlayerBotLanding(map, 1, lx, ly, lz))
     out.add(new PlayerBotWorldPlacement.Location(race, map, lx, ly, lz, 1, 65, false, false));
   }
  }
 }
 private static double dist(PlayerBotWorldPlacement.Location p, float x, float y, float z) {
  return Math.sqrt(Math.pow(p.x() - x, 2) + Math.pow(p.y() - y, 2) + Math.pow(p.z() - z, 2));
 }
 static boolean reviveAtRally(Player bot) {
  int siegeId = assignedSiege(bot);
  if (siegeId == 0 || !bot.isDead()) return false;
  if (bot.getKisk() != null && bot.getKisk().isActive()) {
   PlayerReviveService.kiskRevive(bot);
   if (!bot.isDead()) { RESPAWNS.incrementAndGet(); return true; }
  }
  var loc = SiegeService.getInstance().getSiegeLocation(siegeId);
  var center = anchor(siegeId);
  if (loc == null || center == null) return false;
  var rallies = rallySpots(siegeId, bot.getRace(), loc.getWorldId(), center[0], center[1], center[2]);
  if (rallies.isEmpty()) return false;
  // Pick a rally point out of sight of humans first, falling back to the farthest rally spot from fortress center.
  PlayerBotWorldPlacement.Location chosen = null;
  int start = Math.floorMod(bot.getObjectId() + (int) RESPAWNS.get(), rallies.size());
  for (int i = 0; i < rallies.size(); i++) {
   var cand = rallies.get((start + i) % rallies.size());
   if (!PlayerBotWorldPlacement.nearHuman(cand.map(), cand.x(), cand.y(), cand.z())) { chosen = cand; break; }
  }
  if (chosen == null) chosen = rallies.get(rallies.size() - 1);
  PlayerReviveService.revive(bot, 100, 100, false, 0);
  if (!bot.isDead()) {
   bot.unsetResPosState();
   bot.getLifeStats().triggerFpRestore();
   TeleportService.teleportTo(bot, chosen.map(), 1, chosen.x(), chosen.y(), chosen.z(), bot.getHeading());
   TRIPS.remove(bot.getObjectId());
   REST.remove(bot.getObjectId());
   UNREACHABLE_TARGETS.remove(bot.getObjectId());
   RESPAWNS.incrementAndGet();
   return true;
  }
  return false;
 }
 private static ObjSnapshot refreshSnapshot(int siegeId, long now) {
  var existing = SNAPSHOTS.get(siegeId);
  if (existing != null && now - existing.updatedAt() < SNAPSHOT_MS) return existing;
  var service = SiegeService.getInstance();
  var loc = service.getSiegeLocation(siegeId);
  var siege = service.getSiege(siegeId);
  if (loc == null || siege == null || !isLocationActive(siegeId)) {
   SNAPSHOTS.remove(siegeId);
   return null;
  }
  var bossNpc = siege.getBoss();
  int bossId = bossNpc == null ? 0 : bossNpc.getObjectId();
  int bossLevel = bossNpc == null ? 0 : bossNpc.getLevel();
  int bossHp = bossNpc != null && bossNpc.isSpawned() && !bossNpc.isDead() ? bossNpc.getLifeStats().getHpPercentage() : 0;
  Pos bossPos = bossNpc != null && bossNpc.isSpawned() && !bossNpc.isDead() ? new Pos(bossNpc.getX(), bossNpc.getY(), bossNpc.getZ()) : null;
  var shields = new ArrayList<Pos>();
  var gates = new ArrayList<Pos>();
  var assaults = new ArrayList<Pos>();
  var guards = new ArrayList<Pos>();
  for (SiegeNpc npc : World.getInstance().getLocalSiegeNpcs(siegeId)) {
   if (npc == null || !npc.isSpawned() || npc.isDead()) continue;
   var kind = PlayerBotSiegeTargets.classify(npc, loc.getRace());
   if (PlayerBotSiegeTargets.nonCombatOrHazard(kind)) continue;
   Pos p = new Pos(npc.getX(), npc.getY(), npc.getZ());
   if (npc.getObjectId() == bossId || kind == PlayerBotSiegeTargets.Kind.BOSS) {
    bossPos = p; bossId = npc.getObjectId(); bossLevel = npc.getLevel(); bossHp = npc.getLifeStats().getHpPercentage();
   } else if (kind == PlayerBotSiegeTargets.Kind.AGENT) {
    if (bossPos == null) { bossPos = p; bossId = npc.getObjectId(); bossLevel = npc.getLevel(); bossHp = npc.getLifeStats().getHpPercentage(); }
    assaults.add(p);
   } else if (kind == PlayerBotSiegeTargets.Kind.SHIELD) {
    shields.add(p);
   } else if (kind == PlayerBotSiegeTargets.Kind.DOOR) {
    gates.add(p);
   } else if (kind == PlayerBotSiegeTargets.Kind.DREDGION_COMMANDER) {
    assaults.add(0, p);
   } else if (kind == PlayerBotSiegeTargets.Kind.ASSAULT) {
    assaults.add(p);
   } else if (kind == PlayerBotSiegeTargets.Kind.DEFENDER || kind == PlayerBotSiegeTargets.Kind.GUARD_TOWER || kind == PlayerBotSiegeTargets.Kind.PROTECTOR) {
    guards.add(p);
   }
  }
  if (loc instanceof AgentLocation && bossPos == null) {
   // During the 10-minute AgentSiege pre-spawn delay, rally forces at the clash midpoint (between Veille and Mastarius).
   var all = spots(siegeId);
   if (!all.isEmpty()) {
    float mx = 0, my = 0, mz = 0;
    for (var s : all) { mx += s[0]; my += s[1]; mz += s[2]; }
    bossPos = new Pos(mx / all.size(), my / all.size(), mz / all.size());
   }
  }
  var outerGates = new ArrayList<Pos>();
  var innerGates = new ArrayList<Pos>();
  if (bossPos != null && !gates.isEmpty()) {
   Pos b = bossPos;
   gates.sort((a, c) -> Double.compare(d3(c, b), d3(a, b)));
   double median = gates.size() > 1 ? d3(gates.get(gates.size() / 2), b) : 0;
   for (var g : gates) {
    if (gates.size() > 1 && d3(g, b) >= median) outerGates.add(g);
    else innerGates.add(g);
   }
  } else {
   outerGates.addAll(gates);
  }
  boolean enemyNearBoss = false;
  if (bossPos != null) {
   SiegeRace owner = loc.getRace();
   for (Player p : World.getInstance().getAllPlayers()) {
    if (!p.isSpawned() || p.isDead() || p.getWorldId() != loc.getWorldId() || p.getInstanceId() != 1) continue;
    if (SiegeRace.getByRace(p.getRace()) != owner && PositionUtil.getDistance(p, bossPos.x(), bossPos.y(), bossPos.z()) <= 75) {
     enemyNearBoss = true;
     break;
    }
   }
  }
  var snap = new ObjSnapshot(siegeId, loc.getWorldId(), loc.getRace(), loc.isUnderShield(), bossId, bossLevel, bossHp,
   bossPos, List.copyOf(shields), List.copyOf(outerGates), List.copyOf(innerGates), List.copyOf(assaults), List.copyOf(guards),
   enemyNearBoss, now);
  SNAPSHOTS.put(siegeId, snap);
  return snap;
 }
 private static double d3(Pos a, Pos b) {
  return Math.sqrt(Math.pow(a.x() - b.x(), 2) + Math.pow(a.y() - b.y(), 2) + Math.pow(a.z() - b.z(), 2));
 }
 private static Pos closestPos(List<Pos> list, Player bot) {
  Pos best = null; double bestDist = Double.MAX_VALUE;
  for (var p : list) {
   double d = PositionUtil.getDistance(bot, p.x(), p.y(), p.z());
   if (d < bestDist) { bestDist = d; best = p; }
  }
  return best;
 }
 /** Choose the active tactical objective position for this bot based on fortress phase and faction role. */
 private static float[] tacticalObjective(Player bot, int siegeId, long now) {
  var snap = refreshSnapshot(siegeId, now);
  var loc = SiegeService.getInstance().getSiegeLocation(siegeId);
  if (snap == null || loc == null) return nearest(spots(siegeId), bot.getX(), bot.getY(), bot.getZ(), TRAVEL_LIMIT);
  if (loc instanceof AgentLocation) {
   final Npc[] enemyAgent = {null}; final double[] bestD = {TRAVEL_LIMIT};
   for (SiegeNpc npc : World.getInstance().getLocalSiegeNpcs(siegeId)) {
    if (npc == null || npc.isDead() || !npc.isSpawned() || !bot.isEnemy(npc)) continue;
    var kind = PlayerBotSiegeTargets.classify(npc, loc.getRace());
    if (kind == PlayerBotSiegeTargets.Kind.AGENT || kind == PlayerBotSiegeTargets.Kind.BOSS) {
     double d = PositionUtil.getDistance(bot, npc);
     if (d < bestD[0]) { bestD[0] = d; enemyAgent[0] = npc; }
    }
   }
   if (enemyAgent[0] != null) return new float[]{enemyAgent[0].getX(), enemyAgent[0].getY(), enemyAgent[0].getZ()};
   if (snap.boss() != null) {
    var off = spreadOffset(bot.getObjectId(), 18f);
    return new float[]{snap.boss().x() + off[0], snap.boss().y() + off[1], snap.boss().z()};
   }
   return nearest(spots(siegeId), bot.getX(), bot.getY(), bot.getZ(), TRAVEL_LIMIT);
  }
  SideRole side = sideFor(bot.getRace(), loc);
  Phase phase = choosePhase(side, snap.underShield(), !snap.shields().isEmpty(), !snap.outerGates().isEmpty(),
   !snap.innerGates().isEmpty(), !snap.assaults().isEmpty(), snap.boss() != null, snap.bossHpPercent(),
   snap.enemyNearBoss(), bot.getObjectId());
  Pos target = switch (phase) {
   case SHIELD -> closestPos(snap.shields(), bot);
   case OUTER_GATE, DEFEND_GATE -> {
    var list = !snap.outerGates().isEmpty() ? snap.outerGates() : snap.innerGates();
    yield phase == Phase.OUTER_GATE ? primaryGate(list) : closestPos(list, bot);
   }
   case INNER_GATE -> primaryGate(snap.innerGates());
   case ASSAULT -> closestPos(snap.assaults(), bot);
   case BOSS, DEFEND_BOSS -> snap.boss();
   case HOLD -> !snap.outerGates().isEmpty() ? primaryGate(snap.outerGates()) : snap.boss();
  };
  if (target == null) {
   // Fallback to any visible living enemy SiegeNpc before static spots.
   final Npc[] vis = {null}; final double[] bestD = {TRAVEL_LIMIT};
   bot.getKnownList().forEachNpc(npc -> {
    if (!(npc instanceof SiegeNpc sn) || sn.getSiegeId() != siegeId || npc.isDead() || !npc.isSpawned()
     || npc.getWorldId() != bot.getWorldId() || npc.getInstanceId() != bot.getInstanceId() || !bot.isEnemy(npc)) return;
    double d = PositionUtil.getDistance(bot, npc);
    if (d < bestD[0]) { bestD[0] = d; vis[0] = npc; }
   });
   if (vis[0] != null) return new float[]{vis[0].getX(), vis[0].getY(), vis[0].getZ()};
   return nearest(spots(siegeId), bot.getX(), bot.getY(), bot.getZ(), TRAVEL_LIMIT);
  }
  var geo = GeoService.getInstance();
  if (phase == Phase.OUTER_GATE && side == SideRole.ATTACKER) {
   int seed = bot.getObjectId();
   float out = 12f + (Math.floorMod(seed * 2654435761L, 9));
   float lat = (Math.floorMod(seed * 7919, 15) - 7);
   for (float[] cand : new float[][]{
    gateApproachPoint(target, snap.boss(), seed, out, lat),
    gateApproachPoint(target, snap.boss(), seed, 16f, 0f),
    gateApproachPoint(target, snap.boss(), seed, 22f, 0f),
    gateApproachPoint(target, snap.boss(), seed, 10f, 0f)
   }) {
    float gz = realGroundBelow(geo, snap.worldId(), cand[0], cand[1], target.z() + 8f, 20f);
    if (Float.isFinite(gz) && geo.isPlayerBotLanding(snap.worldId(), 1, cand[0], cand[1], gz))
     return new float[]{cand[0], cand[1], gz};
   }
  }
  float spread = (phase == Phase.BOSS || phase == Phase.DEFEND_BOSS || phase == Phase.HOLD) ? 18f : 10f;
  var off = spreadOffset(bot.getObjectId(), spread);
  float tx = target.x() + off[0], ty = target.y() + off[1], tz = target.z();
  float gz = realGroundBelow(geo, snap.worldId(), tx, ty, tz + 8f, 18f);
  if (Float.isFinite(gz) && Math.abs(gz - tz) <= 10f && geo.isPlayerBotLanding(snap.worldId(), 1, tx, ty, gz)) tz = gz;
  else { tx = target.x(); ty = target.y(); }
  return new float[]{tx, ty, tz};
 }
 /** Friendly defenders passing through their own intact gate use the native FortressGateAI move helper. */
 private static boolean tryFriendlyGatePass(Player bot, int siegeId, float gx, float gy, float gz, long now) {
  if (now < GATE_CD.getOrDefault(bot.getObjectId(), 0L)) return false;
  var loc = SiegeService.getInstance().getSiegeLocation(siegeId);
  if (loc == null || loc.getRace() != SiegeRace.getByRace(bot.getRace())) return false;
  final Npc[] gateHolder = {null};
  bot.getKnownList().forEachNpc(npc -> {
   if (gateHolder[0] != null || !(npc instanceof SiegeNpc sn) || sn.getSiegeId() != siegeId || npc.isDead() || !npc.isSpawned()) return;
   if (npc.getObjectTemplate().getAbyssNpcType() != AbyssNpcType.DOOR && !"fortressgate".equals(npc.getObjectTemplate().getAiName())) return;
   if (!PositionUtil.isInTalkRange(bot, npc)) return;
   // Only pass through when destination is on the far side of the gate relative to the bot.
   double botToGate = Math.hypot(npc.getX() - bot.getX(), npc.getY() - bot.getY());
   double botToGoal = Math.hypot(gx - bot.getX(), gy - bot.getY());
   double gateToGoal = Math.hypot(gx - npc.getX(), gy - npc.getY());
   if (botToGoal > 12 && gateToGoal < botToGoal && botToGate <= 7) gateHolder[0] = npc;
  });
  Npc gate = gateHolder[0];
  if (gate == null) return false;
  GATE_CD.put(bot.getObjectId(), now + GATE_PASS_COOLDOWN_MS);
  TeleportService.moveToTargetWithDistance(gate, bot, PositionUtil.isBehind(bot, gate) ? 0 : 1, 3);
  GATE_PASSES.incrementAndGet();
  return true;
 }
 /** Autonomous Reshanta (400010000) flight transit across floating islands with vertical-first climbs, obstacle steering and safe FP landings. */
 private static boolean tryReshantaFlight(Player bot, int siegeId, float tx, float ty, float tz, double dist3d, boolean groundFailed, long now) {
  if (bot.getWorldId() != RESHANTA_MAP || bot.isDead()) return false;
  float dz = Math.abs(tz - bot.getZ());
  int maxFp = Math.max(1, bot.getLifeStats().getMaxFp());
  int fpPct = bot.getLifeStats().getCurrentFp() * 100 / maxFp;
  var geo = GeoService.getInstance();
  var loc = SiegeService.getInstance().getSiegeLocation(siegeId);
  boolean shieldedAttacker = loc != null && loc.isUnderShield() && loc.getRace() != SiegeRace.getByRace(bot.getRace());
  IgnoreProperties flightIgnore = shieldedAttacker ? IgnoreProperties.of(bot.getRace(), 0) : IgnoreProperties.ANY_RACE;
  float groundHere = realGroundBelow(geo, bot.getWorldId(), bot.getX(), bot.getY(), bot.getZ(), 30f);
  boolean canLandHere = Float.isFinite(groundHere) && Math.abs(bot.getZ() - groundHere) <= 25f
   && geo.isPlayerBotLanding(bot.getWorldId(), 1, bot.getX(), bot.getY(), groundHere);
  if (bot.isFlying()) {
   float horiz = (float) Math.hypot(tx - bot.getX(), ty - bot.getY());
   if ((dist3d <= 26 || horiz <= 26f && Math.abs(bot.getZ() - tz) <= 20f || fpPct < 20) && canLandHere) {
    landSafely(bot, siegeId);
    return false;
   }
   // Stay below the fortress dome rim when approaching a shielded fortress from close range; climb vertically first from below islands.
   float cruiseZ = shieldedAttacker && horiz <= 140f ? tz + 4f : cruiseAltitude(bot.getZ(), tz);
   boolean moved;
   if (tz - bot.getZ() > 14f) {
    moved = PlayerBotFlight.move(bot, bot.getX(), bot.getY(), Math.min(cruiseZ, bot.getZ() + 20f), List.of(), flightIgnore)
     || steerFlight(bot, tx, ty, cruiseZ, tz, flightIgnore);
   } else {
    float targetZ = horiz <= 40f ? tz + 2f : cruiseZ;
    moved = steerFlight(bot, tx, ty, targetZ, tz, flightIgnore);
   }
   if (moved) {
    FLIGHTS.incrementAndGet();
    if (checkStuckFlight(bot, siegeId, now, 12_000L)) return true;
    return true;
   }
   if (canLandHere) {
    landSafely(bot, siegeId);
    return false;
   }
   // Trapped hovering inside invalid wall/overhang geometry where real ground is NaN: recover cleanly to rally after 12s.
   checkStuckFlight(bot, siegeId, now, 12_000L);
   return true;
  }
  boolean shouldFly = dist3d > 55 || dz > 12 || groundFailed;
  if (!shouldFly || bot.getFlyReuseTime() > now) return false;
  if (fpPct < 30) {
   // Hold briefly to regenerate FP rather than abandoning the trip and looping TRIPS.
   bot.getLifeStats().triggerFpRestore();
   return true;
  }
  if (bot.getFlyController().startFly(true, false)) {
   float horiz = (float) Math.hypot(tx - bot.getX(), ty - bot.getY());
   float cruiseZ = shieldedAttacker && horiz <= 140f ? tz + 4f : cruiseAltitude(bot.getZ(), tz);
   boolean started = tz - bot.getZ() > 14f
    ? PlayerBotFlight.move(bot, bot.getX(), bot.getY(), Math.min(cruiseZ, bot.getZ() + 20f), List.of(), flightIgnore)
     || steerFlight(bot, tx, ty, cruiseZ, tz, flightIgnore)
    : steerFlight(bot, tx, ty, cruiseZ, tz, flightIgnore);
   if (started) {
    STUCK_FLIGHT.remove(bot.getObjectId());
    FLIGHTS.incrementAndGet();
    return true;
   }
   bot.getFlyController().endFly(true);
  }
  return false;
 }
 private static boolean recoverToRally(Player bot, int siegeId) {
  var loc = SiegeService.getInstance().getSiegeLocation(siegeId);
  var center = anchor(siegeId);
  if (loc == null || center == null) return false;
  var rallies = rallySpots(siegeId, bot.getRace(), loc.getWorldId(), center[0], center[1], center[2]);
  if (rallies.isEmpty()) return false;
  var chosen = rallies.get(Math.floorMod(bot.getObjectId(), rallies.size()));
  for (int i = 0; i < rallies.size(); i++) {
   var cand = rallies.get(Math.floorMod(bot.getObjectId() + i, rallies.size()));
   if (!PlayerBotWorldPlacement.nearHuman(cand.map(), cand.x(), cand.y(), cand.z())) { chosen = cand; break; }
  }
  bot.getMoveController().abortMove();
  bot.getFlyController().endFly(true);
  bot.getLifeStats().triggerFpRestore();
  TeleportService.teleportTo(bot, chosen.map(), 1, chosen.x(), chosen.y(), chosen.z(), bot.getHeading());
  UNREACHABLE_TARGETS.remove(bot.getObjectId());
  return true;
 }
 private static boolean steerFlight(Player bot, float tx, float ty, float cruiseZ, float goalZ, IgnoreProperties ignore) {
  if (PlayerBotFlight.move(bot, tx, ty, cruiseZ, List.of(), ignore)) return true;
  if (PlayerBotFlight.move(bot, tx, ty, goalZ + 2f, List.of(), ignore)) return true;
  double dx = tx - bot.getX(), dy = ty - bot.getY(), len = Math.hypot(dx, dy);
  if (len >= 1.0) {
   double baseAng = Math.atan2(dy, dx);
   double side = (bot.getObjectId() & 1) == 0 ? 1.0 : -1.0;
   float stepDist = (float) Math.min(40.0, Math.max(16.0, len));
   for (double deg : new double[]{35, -35, 70, -70, 105, -105, 145, -145}) {
    double a = baseAng + Math.toRadians(deg * side);
    float sx = bot.getX() + (float) (Math.cos(a) * stepDist);
    float sy = bot.getY() + (float) (Math.sin(a) * stepDist);
    if (PlayerBotFlight.move(bot, sx, sy, Math.max(bot.getZ() + 4f, cruiseZ), List.of(), ignore)) return true;
   }
   // Step back away from wall/shield/overhang instead of forcing upward into a shield dome.
   if (PlayerBotFlight.move(bot, bot.getX() - (float) (Math.cos(baseAng) * 14f), bot.getY() - (float) (Math.sin(baseAng) * 14f), goalZ + 4f, List.of(), ignore)) return true;
   if (PlayerBotFlight.move(bot, bot.getX() + (float) (Math.cos(baseAng) * 4f), bot.getY() + (float) (Math.sin(baseAng) * 4f), bot.getZ() + 18f, List.of(), ignore)) return true;
  }
  if (PlayerBotFlight.move(bot, bot.getX(), bot.getY(), bot.getZ() + 18f, List.of(), ignore)) return true;
  return PlayerBotFlight.move(bot, bot.getX(), bot.getY(), Math.max(goalZ + 2f, bot.getZ() - 12f), List.of(), ignore);
 }
 /** Eligible bots travel to a running siege on their map and push dynamically through fortress phases. */
 static boolean travel(PlayerBotSession session, PlayerBotNavigation navigation, long now) {
  Player bot = session.bot(); int id = bot.getObjectId();
  var agent = SiegeService.getInstance().getAgentLocation();
  boolean agentFight = agent != null && agent.getWorldId() == bot.getWorldId() && SiegeService.getInstance().isSiegeInProgress(agent.getLocationId());
  boolean fortressFight = activeSiegeMap(bot.getWorldId());
  boolean pvpLeaning = PlayerBotLeanings.pvp(bot);
  boolean assigned = activeParticipant(bot);
  if (!enabled() || !session.autonomous() || (!assigned && !traveller(pvpLeaning, agentFight, PlayerBotConfig.PVP_SIEGE_AGENT_ALL, fortressFight, PlayerBotConfig.PVP_SIEGE_FORTRESS_ALL))) {
   TRIPS.remove(id); return false;
  }
  boolean mapActive = detached() && fortressFight || PlayerBotWorldActivity.occupied(bot);
  if (bot.isInInstance() || (bot.getCurrentTeam() != null && !inSiegeTeam(bot)) || !mapActive
   || PlayerBotBases.hasActiveTrip(id) && !assigned) {
   TRIPS.remove(id); return false;
  }
  var trip = TRIPS.get(id);
  var tripLoc = trip == null ? null : SiegeService.getInstance().getSiegeLocation(trip.siege());
  if (trip != null && (!isLocationActive(trip.siege()) || now - trip.started() > giveUpMs(tripLoc))) {
   TRIPS.remove(id); REST.put(id, now + RETRY_MS); navigation.stop(); return false;
  }
  if (trip == null) {
   if (now < REST.getOrDefault(id, 0L)) return false;
   int forced = assignedSiege(bot);
   if (forced != 0) {
    var spot = tacticalObjective(bot, forced, now);
    if (spot != null) {
     if (PositionUtil.getDistance(bot, spot[0], spot[1], spot[2]) <= ARRIVED) {
      if (bot.isFlying()) tryLandOrRecover(bot, forced, now);
      REST.put(id, now + 4000); return false;
     }
     trip = new Trip(forced, spot[0], spot[1], spot[2], now);
    }
   } else {
    var locs = new ArrayList<>(activeLocations());
    locs.sort(Comparator.comparingInt(l -> l instanceof ArtifactLocation ? 1 : 0));
    for (var loc : locs) {
     if (loc.getWorldId() != bot.getWorldId()) continue;
     int locId = loc.getLocationId();
     int cap = capFor(loc);
     if (cap <= 0 || assignedCount(locId, bot.getRace()) >= cap) continue;
     if (loc instanceof ArtifactLocation && artifactAssignedTotal(bot.getRace()) >= cap) continue;
     boolean isFortress = loc instanceof FortressLocation;
     boolean isAgent = loc instanceof AgentLocation;
     if (!pvpLeaning && !isAgent && !(isFortress && PlayerBotConfig.PVP_SIEGE_FORTRESS_ALL)) continue;
     if (isFortress && !levelEligible(bot.getLevel(), bossLevel(locId))) continue;
     var spot = tacticalObjective(bot, locId, now);
     if (spot != null) {
      if (PositionUtil.getDistance(bot, spot[0], spot[1], spot[2]) <= ARRIVED) {
       if (bot.isFlying()) tryLandOrRecover(bot, locId, now);
       REST.put(id, now + 4000); return false;
      }
      trip = new Trip(locId, spot[0], spot[1], spot[2], now);
      assign(bot, locId);
      break;
     }
    }
   }
   if (trip == null) { REST.put(id, now + RETRY_MS); return false; }
   TRIPS.put(id, trip); TRIPS_STARTED.incrementAndGet();
   if (agent != null && trip.siege() == agent.getLocationId()) AGENT_TRIPS.incrementAndGet();
   PlayerBotWorldActivities.close(bot); PlayerBotQuestRoutes.close(bot);
  }
  double dist3d = PositionUtil.getDistance(bot, trip.x(), trip.y(), trip.z());
  if (dist3d <= ARRIVED) {
   var next = isLocationActive(trip.siege()) ? tacticalObjective(bot, trip.siege(), now) : null;
   if (next != null && PositionUtil.getDistance(bot, next[0], next[1], next[2]) > ARRIVED) {
    trip = new Trip(trip.siege(), next[0], next[1], next[2], trip.started());
    TRIPS.put(id, trip);
    dist3d = PositionUtil.getDistance(bot, trip.x(), trip.y(), trip.z());
   } else {
    if (bot.isFlying()) tryLandOrRecover(bot, trip.siege(), now);
    TRIPS.remove(id); ARRIVALS.incrementAndGet(); return false;
   }
  }
  if (tryFriendlyGatePass(bot, trip.siege(), trip.x(), trip.y(), trip.z(), now)) return true;
  if (bot.getWorldId() == RESHANTA_MAP && tryReshantaFlight(bot, trip.siege(), trip.x(), trip.y(), trip.z(), dist3d, false, now)) return true;
  if (bot.isFlying()) {
   tryLandOrRecover(bot, trip.siege(), now);
   TRIPS.remove(id); REST.put(id, now + 3000); return false;
  }
  if (!navigation.move(trip.x(), trip.y(), trip.z()) && navigation.routeFailed()) {
   if (checkBuriedGround(bot, trip.siege(), now)) return true;
   if (bot.getWorldId() == RESHANTA_MAP && tryReshantaFlight(bot, trip.siege(), trip.x(), trip.y(), trip.z(), dist3d, true, now)) return true;
   TRIPS.remove(id); REST.put(id, now + RETRY_MS); return false;
  }
  return true;
 }
 private static boolean landSafely(Player bot, int siegeId) {
  if (bot == null || !bot.isSpawned()) return false;
  int id = bot.getObjectId();
  STUCK_FLIGHT.remove(id);
  PENDING_LANDINGS.remove(id);
  if (bot.isDead()) {
   bot.getMoveController().abortMove();
   if (bot.isFlying()) bot.getFlyController().endFly(true);
   return true;
  }
  var geo = GeoService.getInstance();
  float gz = realGroundBelow(geo, bot.getWorldId(), bot.getX(), bot.getY(), bot.getZ(), 30f);
  boolean safeHere = Float.isFinite(gz) && Math.abs(bot.getZ() - gz) <= 25f
   && geo.isPlayerBotLanding(bot.getWorldId(), bot.getInstanceId(), bot.getX(), bot.getY(), gz);
  bot.getMoveController().abortMove();
  if (bot.isFlying()) bot.getFlyController().endFly(true);
  if (!safeHere) return false;
  if (bot.getZ() - gz > 0.3f) {
   var fall = geo.findPlayerBotFall(bot.getWorldId(), bot.getInstanceId(), bot.getX(), bot.getY(), bot.getZ());
   boolean started = fall != null && bot.getMoveController() instanceof PlayerBotMoveController mover
    && mover.startHeightTraversal(fall);
   if (!started && !(bot.getMoveController() instanceof PlayerBotMoveController mover && mover.ridingPlatform()))
    TeleportService.teleportTo(bot, bot.getWorldId(), bot.getInstanceId(), bot.getX(), bot.getY(), gz, bot.getHeading());
  }
  return true;
 }
 /** Lands autonomous bots left flying after a siege ends (or over void) on the session thread. */
 static boolean landAfterSiege(Player bot) {
  if (bot == null || !bot.isSpawned()) return false;
  Integer siegeId = PENDING_LANDINGS.remove(bot.getObjectId());
  if (!bot.isFlying()) return false;
  if (landSafely(bot, siegeId == null ? 0 : siegeId)) return true;
  if (siegeId != null && siegeId > 0 && recoverToRally(bot, siegeId)) return true;
  var safe = PlayerBotWorldPlacement.nearestSafe(bot, bot.getLevel());
  if (safe != null) {
   TeleportService.teleportTo(bot, safe.map(), 1, safe.x(), safe.y(), safe.z(), bot.getHeading());
   return true;
  }
  return false;
 }
 private static void tryLandOrRecover(Player bot, int siegeId, long now) {
  var geo = GeoService.getInstance();
  float gz = realGroundBelow(geo, bot.getWorldId(), bot.getX(), bot.getY(), bot.getZ(), 25f);
  if (Float.isFinite(gz) && Math.abs(bot.getZ() - gz) <= 20f && geo.isPlayerBotLanding(bot.getWorldId(), 1, bot.getX(), bot.getY(), gz)) {
   landSafely(bot, siegeId);
   return;
  }
  checkStuckFlight(bot, siegeId, now, 12_000L);
 }
 /** Maintenance thread (outside session locks): refresh objective snapshots, build/maintain multi-alliance Leagues, and clean up ended sieges. */
 static void syncTeams(Collection<PlayerBotSession> sessions, Collection<Player> players, long now) {
  cleanupTeams(now);
  if (!enabled()) return;
  for (var loc : activeLocations()) {
   int siegeId = loc.getLocationId(), worldId = loc.getWorldId();
   if (!detached() && !PlayerBotWorldActivity.occupiedMap(worldId)) continue;
   var snap = refreshSnapshot(siegeId, now);
   var center = snap != null && snap.boss() != null ? new float[]{snap.boss().x(), snap.boss().y(), snap.boss().z()} : anchor(siegeId);
   if (center == null) continue;
   if (PlayerBotConfig.PVP_SIEGE_AUTO_GROUP) {
    int bossLvl = bossLevel(siegeId);
    int cap = capFor(loc);
    for (var race : List.of(Race.ELYOS, Race.ASMODIANS))
     syncFactionForce(sessions, players, siegeId, worldId, race, center, bossLvl, cap, now);
   }
  }
 }
 private static void cleanupTeams(long now) {
  var service = SiegeService.getInstance();
  HUMAN_INVITED.entrySet().removeIf(e -> {
   if (now - e.getValue() > 2 * 3600_000L) return true;
   int sep = e.getKey().indexOf(':');
   return sep <= 0 || !isLocationActive(Integer.parseInt(e.getKey().substring(0, sep)));
  });
  ASSIGNED.entrySet().removeIf(e -> {
   int siegeId = e.getValue();
   var loc = service.getSiegeLocation(siegeId);
   Player p = World.getInstance().getPlayer(e.getKey());
   boolean valid = enabled() && isLocationActive(siegeId) && loc != null
    && p != null && p.isSpawned() && p.getWorldId() == loc.getWorldId() && p.getInstanceId() == 1
    && levelEligible(p.getLevel(), bossLevel(siegeId));
   if (valid) return false;
   if (p != null) {
    releaseSiegeWeapon(p);
    if (siegeId > 10000) try { PanesterraService.getInstance().unregisterBot(siegeId, p); } catch (RuntimeException ignored) {}
    if (p.isFlying()) {
     if (p.isDead()) { p.getMoveController().abortMove(); p.getFlyController().endFly(true); }
     else PENDING_LANDINGS.put(e.getKey(), siegeId);
    }
   } else {
    WEAPON_OWNERS.remove(e.getKey());
   }
   TRIPS.remove(e.getKey());
   REST.remove(e.getKey());
   STUCK_FLIGHT.remove(e.getKey());
   STUCK_GROUND.remove(e.getKey());
   return true;
  });
  SNAPSHOTS.keySet().removeIf(id -> !isLocationActive(id));
  var it = FORCES.entrySet().iterator();
  while (it.hasNext()) {
   var entry = it.next(); String key = entry.getKey(); var force = entry.getValue();
   int sep = key.indexOf(':'), siegeId = Integer.parseInt(key.substring(0, sep));
   Race race = Race.valueOf(key.substring(sep + 1));
   var loc = service.getSiegeLocation(siegeId); int worldId = loc == null ? 0 : loc.getWorldId();
   boolean active = enabled() && PlayerBotConfig.PVP_SIEGE_AUTO_GROUP && isLocationActive(siegeId);
   if (!active) {
    disbandForce(force, siegeId, race);
    it.remove();
    continue;
   }
   // Drop alliances that were disbanded or players who despawned/left the siege map (keep DEAD bots so clerics can rez and respawn keeps their slot!).
   var ait = force.alliances.iterator();
   while (ait.hasNext()) {
    var alliance = ait.next();
    if (alliance.isDisbanded()) { ait.remove(); continue; }
    for (var m : List.copyOf(alliance.getMembers())) {
     if (!m.isPlayerBot() || !SIEGE_MEMBERS.containsKey(m.getObjectId())) continue;
     if (!m.isSpawned() || m.getWorldId() != worldId || m.getInstanceId() != 1) {
      SIEGE_MEMBERS.remove(m.getObjectId());
      ASSIGNED.remove(m.getObjectId(), siegeId);
      try { if (m.getPlayerAlliance() == alliance) PlayerBotTeams.remove(m); } catch (RuntimeException ignored) {}
     }
    }
    if (alliance.isDisbanded()) { ait.remove(); continue; }
    boolean anyHuman = alliance.getMembers().stream().anyMatch(m -> !m.isPlayerBot());
    if (!anyHuman && alliance.size() <= 1) {
     removeFromLeague(force, alliance);
     try { PlayerAllianceService.disband(alliance, false); } catch (RuntimeException ignored) {}
     ait.remove();
    }
   }
   if (force.league != null && (force.league.isDisbanded() || force.alliances.size() <= 1)) {
    try { if (!force.league.isDisbanded()) LeagueService.disband(force.league); } catch (RuntimeException ignored) {}
    force.league = null;
   }
   if (force.alliances.isEmpty()) {
    SIEGE_MEMBERS.entrySet().removeIf(e -> e.getValue() == siegeId && sameOrMissingRace(e.getKey(), race));
    it.remove();
   }
  }
  SIEGE_MEMBERS.entrySet().removeIf(e -> {
   if (!isLocationActive(e.getValue())) return true;
   var p = World.getInstance().getPlayer(e.getKey());
   return p == null || !p.isInAlliance();
  });
 }
 private static void removeFromLeague(FactionForce force, PlayerAlliance alliance) {
  if (force.league == null || force.league.isDisbanded()) return;
  try {
   if (alliance.isInLeague() && alliance.getLeague() == force.league) LeagueService.removeAlliance(alliance);
  } catch (RuntimeException ignored) {}
 }
 private static void disbandForce(FactionForce force, int siegeId, Race race) {
  // Disband League FIRST so LeagueLeftEvent never sees a null alliance leader.
  if (force.league != null && !force.league.isDisbanded()) {
   try { LeagueService.disband(force.league); } catch (RuntimeException ignored) {}
  }
  force.league = null;
  for (var alliance : force.alliances) {
   if (alliance.isDisbanded()) continue;
   for (var m : List.copyOf(alliance.getMembers())) {
    if (m.isPlayerBot() && SIEGE_MEMBERS.remove(m.getObjectId(), siegeId)) {
     try { if (m.getPlayerAlliance() == alliance) PlayerBotTeams.remove(m); } catch (RuntimeException ignored) {}
    }
   }
   boolean anyHuman = !alliance.isDisbanded() && alliance.getMembers().stream().anyMatch(m -> !m.isPlayerBot());
   if (!alliance.isDisbanded() && (!anyHuman || alliance.size() <= 1)) {
    try { PlayerAllianceService.disband(alliance, false); } catch (RuntimeException ignored) {}
   }
  }
  force.alliances.clear();
  SIEGE_MEMBERS.entrySet().removeIf(e -> e.getValue() == siegeId && sameOrMissingRace(e.getKey(), race));
 }
 private static boolean sameOrMissingRace(int playerId, Race race) {
  var p = World.getInstance().getPlayer(playerId);
  return p == null || p.getRace() == race;
 }
 private static void syncFactionForce(Collection<PlayerBotSession> sessions, Collection<Player> players,
  int siegeId, int worldId, Race race, float[] center, int bossLvl, int cap, long now) {
  String key = siegeId + ":" + race.name();
  var force = FORCES.computeIfAbsent(key, k -> new FactionForce());
  force.alliances.removeIf(PlayerAlliance::isDisbanded);
  var free = new ArrayList<Player>();
  for (var s : sessions) {
   var bot = s.bot();
   if (!s.autonomous() || s.closing() || !bot.isSpawned() || bot.isDead() || bot.getRace() != race
    || bot.getWorldId() != worldId || bot.getInstanceId() != 1 || bot.isInInstance() || bot.isInTeam()
    || !levelEligible(bot.getLevel(), bossLvl) || PlayerBotFindGroup.committed(bot) || PlayerBotRoadDuty.assigned(bot)
    || PlayerBotBases.hasActiveTrip(bot.getObjectId()) || s.worldExcursion() && assignedSiege(bot) != siegeId
    || DynamicEventService.eventOf(bot) != null || DuelService.getInstance().isDueling(bot)) continue;
   if (assignedSiege(bot) == siegeId || PositionUtil.getDistance(bot, center[0], center[1], center[2]) <= GROUP_RADIUS) {
    if (assignedSiege(bot) == 0 && PositionUtil.getDistance(bot, center[0], center[1], center[2]) <= GROUP_RADIUS) {
     var loc = SiegeService.getInstance().getSiegeLocation(siegeId);
     if (loc instanceof ArtifactLocation && (!PlayerBotLeanings.pvp(bot) || artifactAssignedTotal(race) >= cap)) continue;
     if (currentForceSize(force) + free.size() < cap) assign(bot, siegeId);
     else continue;
    }
    free.add(bot);
   }
  }
  free.sort(Comparator.comparingDouble((Player b) -> PositionUtil.getDistance(b, center[0], center[1], center[2])).thenComparingInt(Player::getObjectId));
  int maxAlliances = allianceCount(Math.max(ALLIANCE_CAP, cap));
  try {
   // Fill existing alliances with room first.
   for (var alliance : force.alliances) {
    if (alliance.isDisbanded()) continue;
    var it = free.iterator();
    while (it.hasNext() && alliance.size() < ALLIANCE_CAP) {
     var b = it.next();
     if (!b.isInTeam()) { PlayerAllianceService.addPlayer(alliance, b); SIEGE_MEMBERS.put(b.getObjectId(), siegeId); }
     it.remove();
    }
   }
   // Create additional alliances up to the League cap when > 24 bots participate.
   while (free.size() >= 2 && force.alliances.size() < maxAlliances) {
    Player first = free.removeFirst(), second = free.removeFirst();
    if (first.isInTeam() || second.isInTeam()) continue;
    var alliance = PlayerAllianceService.createAlliance(first, second, TeamType.ALLIANCE);
    force.alliances.add(alliance);
    SIEGE_MEMBERS.put(first.getObjectId(), siegeId);
    SIEGE_MEMBERS.put(second.getObjectId(), siegeId);
    while (!free.isEmpty() && alliance.size() < ALLIANCE_CAP) {
     var b = free.removeFirst();
     if (!b.isInTeam()) { PlayerAllianceService.addPlayer(alliance, b); SIEGE_MEMBERS.put(b.getObjectId(), siegeId); }
    }
   }
   // Combine multiple alliances into a single native Aion League.
   if (force.alliances.size() >= 2) {
    if (force.league == null || force.league.isDisbanded()) {
     var lead = force.alliances.getFirst().getLeaderObject();
     if (lead != null) force.league = LeagueService.createLeague(lead);
    }
    if (force.league != null && !force.league.isDisbanded()) {
     for (var alliance : force.alliances) {
      if (!alliance.isDisbanded() && !alliance.isInLeague()) LeagueService.addAlliance(force.league, alliance);
     }
    }
   }
   // Invite nearby same-faction humans once per siege into any alliance that has space for their group.
   for (var human : players) {
    if (human.isPlayerBot() || !human.isOnline() || !human.isSpawned() || human.isDead() || human.getRace() != race
     || human.getWorldId() != worldId || human.getInstanceId() != 1 || human.isInAlliance() || DuelService.getInstance().isDueling(human)) continue;
    if (human.isInGroup() && !human.getPlayerGroup().isLeader(human)) continue;
    if (PositionUtil.getDistance(human, center[0], center[1], center[2]) > INVITE_RADIUS) continue;
    int needed = human.isInGroup() ? human.getPlayerGroup().size() : 1;
    PlayerAlliance open = null;
    for (var a : force.alliances) {
     if (!a.isDisbanded() && a.size() + needed <= ALLIANCE_CAP && a.getLeaderObject() != null && a.getLeaderObject().isPlayerBot()) {
      open = a; break;
     }
    }
    if (open != null && HUMAN_INVITED.putIfAbsent(siegeId + ":" + human.getObjectId(), now) == null)
     PlayerAllianceService.inviteToAlliance(open.getLeaderObject(), human);
   }
  } catch (RuntimeException error) {
   log.warn("Siege League update deferred for {}: {}", key, error.getMessage());
  }
  if (force.alliances.isEmpty()) FORCES.remove(key, force);
 }
 private static int currentForceSize(FactionForce force) {
  int total = 0;
  for (var a : force.alliances) if (!a.isDisbanded()) total += a.size();
  return total;
 }
 static void forget(int bot) {
  TRIPS.remove(bot); REST.remove(bot); STUCK_FLIGHT.remove(bot); STUCK_GROUND.remove(bot); PENDING_LANDINGS.remove(bot); GATE_CD.remove(bot); WEAPON_CD.remove(bot); WEAPON_OWNERS.remove(bot); UNREACHABLE_TARGETS.remove(bot);
  Integer siegeId = ASSIGNED.remove(bot);
  Player p = World.getInstance().getPlayer(bot);
  if (p != null) {
   releaseSiegeWeapon(p);
   if (siegeId != null && siegeId > 10000) try { PanesterraService.getInstance().unregisterBot(siegeId, p); } catch (RuntimeException ignored) {}
  }
  SIEGE_MEMBERS.remove(bot);
 }
 static String stats() {
  int leagueCount = (int) FORCES.values().stream().filter(f -> f.league != null && !f.league.isDisbanded()).count();
  int allianceCount = FORCES.values().stream().mapToInt(f -> f.alliances.size()).sum();
  int activeWeapons = (int) WEAPON_OWNERS.keySet().stream().filter(id -> {
   Player p = World.getInstance().getPlayer(id);
   return p != null && p.getSummon() != null && !p.getSummon().isDead() && p.getSummon().isSpawned()
    && p.getSummon().getController() instanceof SiegeWeaponController;
  }).count();
  var byMode = new TreeMap<String, Integer>();
  var service = SiegeService.getInstance();
  for (int sid : ASSIGNED.values()) {
   var loc = service.getSiegeLocation(sid);
   String mode = loc instanceof AgentLocation ? "agent" : loc instanceof OutpostLocation ? "outpost"
    : loc instanceof ArtifactLocation ? "artifact" : "fortress";
   byMode.merge(mode, 1, Integer::sum);
  }
  return "enabled=" + enabled() + ", detached=" + detached() + ", assigned=" + ASSIGNED.size() + " " + byMode
   + ", siege targets=" + TARGETED.get() + " " + KINDS.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue().get()).sorted().toList()
   + ", trips to running sieges=" + TRIPS_STARTED.get() + " (agent fights " + AGENT_TRIPS.get() + ") arrived=" + ARRIVALS.get()
   + ", respawns=" + RESPAWNS.get() + ", flights=" + FLIGHTS.get() + ", unstuck=" + UNSTUCK.get() + ", gate passes=" + GATE_PASSES.get()
   + ", weapons=" + activeWeapons + "/" + WEAPONS_DEPLOYED.get()
   + ", siege alliances=" + allianceCount + ", leagues=" + leagueCount
   + ", idle combat(noT=" + IDLE_NO_TARGET.get() + ",withT=" + IDLE_WITH_TARGET.get() + ",fly=" + IDLE_FLYING.get() + ")"
   + (idleSample.isEmpty() ? "" : " sample=[" + idleSample + "]")
   + "; ahserion=[" + PlayerBotAhserion.stats() + "]";
 }
 private PlayerBotSieges() {}
}
