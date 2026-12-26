package com.aionemu.gameserver.services.playerbot;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.aionemu.gameserver.configs.main.PlayerBotConfig;
import com.aionemu.gameserver.configs.main.SiegeConfig;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.team.TeamType;
import com.aionemu.gameserver.model.team.alliance.PlayerAlliance;
import com.aionemu.gameserver.model.team.alliance.PlayerAllianceService;
import com.aionemu.gameserver.services.DuelService;
import com.aionemu.gameserver.services.SiegeService;
import com.aionemu.gameserver.services.dynamicevents.DynamicEventService;
import com.aionemu.gameserver.services.panesterra.PanesterraService;
import com.aionemu.gameserver.services.panesterra.ahserion.PanesterraFaction;
import com.aionemu.gameserver.services.panesterra.ahserion.PanesterraTeam;
import com.aionemu.gameserver.services.player.PlayerReviveService;
import com.aionemu.gameserver.services.teleport.TeleportService;
import com.aionemu.gameserver.utils.PositionUtil;
import com.aionemu.gameserver.world.World;
import com.aionemu.gameserver.world.geo.GeoService;

/**
 * 4-faction Transidium Annex / Ahserion's Flight (400030000) coordinator for autonomous world bots.
 * Respects the 10-minute prep room boundary (doors open at raid progress == 20), skips own-team
 * corridor shields, targets enemy shields/barricades/boss, and cleans up alliances on elimination or stop.
 */
public final class PlayerBotAhserion {
 private static final Logger log = LoggerFactory.getLogger(PlayerBotAhserion.class);
 static final int MAP_ID = 400030000, MIN_LEVEL = 65;
 static final float RANGE = 45, ARRIVED = 45, ROOM_HOLD_RADIUS = 55;
 static final float BOSS_X = 509.644f, BOSS_Y = 513.247f, BOSS_Z = 675.088f;
 static final long INVITE_MS = 60_000L, RETRY_MS = 8_000L, GIVE_UP_MS = 240_000L;
 static final int ALLIANCE_CAP = 24;
 static final AtomicLong TARGETED = new AtomicLong(), TRIPS = new AtomicLong(), RESPAWNS = new AtomicLong();

 private record Invite(PanesterraFaction faction, float x, float y, float z, long until) {}
 private record Trip(float x, float y, float z, long started) {}

 private static final Map<Integer, PanesterraFaction> ASSIGNED = new ConcurrentHashMap<>();
 private static final Map<Integer, Invite> INVITES = new ConcurrentHashMap<>();
 private static final Map<Integer, Trip> TRIPS_MAP = new ConcurrentHashMap<>();
 private static final Map<Integer, Long> REST = new ConcurrentHashMap<>();
 private static final Map<Integer, PanesterraFaction> MEMBERS = new ConcurrentHashMap<>();
 private static final Map<PanesterraFaction, List<PlayerAlliance>> ALLIANCES = new ConcurrentHashMap<>();
 private static final Set<Integer> SEEN = ConcurrentHashMap.newKeySet();

 static boolean enabled() {
  return PlayerBotConfig.PVP_ENABLED && PlayerBotConfig.PVP_SIEGES && PlayerBotConfig.PVP_SIEGE_AHSERION
   && PlayerBotConfig.PVP_SIEGE_AHSERION_PER_TEAM > 0;
 }

 static boolean active() {
  return enabled() && PanesterraService.getInstance().isAhserionRaidStarted();
 }

 public static boolean activeParticipant(Player bot) {
  if (bot == null || !bot.isWorldBot() || bot.getPlayerBotOwnerId() != 0 || !active()) return false;
  return ASSIGNED.containsKey(bot.getObjectId());
 }

 static boolean inCombat(Player bot) {
  return activeParticipant(bot) && bot.getWorldId() == MAP_ID && PanesterraService.getInstance().areAhserionDoorsOpen();
 }

 static int ownShieldNpcId(PanesterraFaction faction) {
  if (faction == null) return 0;
  return switch (faction) {
   case BELUS -> 297306;
   case ASPIDA -> 297307;
   case ATANATOS -> 297308;
   case DISILLON -> 297309;
   default -> 0;
  };
 }

 static boolean objective(boolean enabled, boolean raidActive, boolean enemy, boolean alive, boolean inReach, boolean ownShield) {
  return enabled && raidActive && enemy && alive && inReach && !ownShield;
 }

 static boolean mechanicEnemy(Player bot, Npc npc, List<Player> party) {
  if (!activeParticipant(bot) || bot.getWorldId() != MAP_ID || npc == null || npc.getWorldId() != MAP_ID) return false;
  if (!PlayerBotSiegeTargets.attackable(npc)) return false;
  PanesterraFaction own = ASSIGNED.get(bot.getObjectId());
  boolean ownShield = own != null && npc.getNpcId() == ownShieldNpcId(own);
  boolean yes = objective(true, true, bot.isEnemy(npc), !npc.isDead(),
   npc.getInstanceId() == bot.getInstanceId() && PositionUtil.isInRange(bot, npc, RANGE)
    && PlayerBotTargetEligibility.visible(bot, npc) && GeoService.getInstance().canSee(bot, npc),
   ownShield);
  if (yes && SEEN.add(npc.getObjectId())) {
   TARGETED.incrementAndGet();
   if (SEEN.size() > 20_000) SEEN.clear();
  }
  return yes;
 }

 static List<Npc> focusEnemies(Player bot, List<Npc> enemies, List<Player> party) {
  if (!activeParticipant(bot) || enemies.isEmpty()) return enemies;
  PanesterraFaction own = ASSIGNED.get(bot.getObjectId());
  int ownShield = ownShieldNpcId(own);
  var visible = new ArrayList<Npc>(enemies.size());
  for (var n : enemies) {
   if (n.getNpcId() == ownShield || !PlayerBotSiegeTargets.attackable(n)) continue;
   if (GeoService.getInstance().canSee(bot, n)) visible.add(n);
  }
  var pool = visible.isEmpty() ? enemies.stream().filter(n -> n.getNpcId() != ownShield).toList() : visible;
  if (pool.isEmpty()) return enemies;
  int bestPrio = Integer.MAX_VALUE;
  var focused = new ArrayList<Npc>();
  for (var n : pool) {
   boolean threatening = n.getAggroList().isHating(bot)
    || party.stream().anyMatch(p -> !p.isDead() && (n.getAggroList().isHating(p) || n.getTarget() == p));
   boolean humanTarget = party.stream().anyMatch(p -> !p.isPlayerBot() && !p.isDead() && p.getTarget() == n);
   var kind = PlayerBotSiegeTargets.classify(n);
   int prio = PlayerBotSiegeTargets.objectivePriority(true, threatening, humanTarget, kind);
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

 static boolean due(PlayerBotSession session) {
  if (!active()) return false;
  return INVITES.containsKey(session.bot().getObjectId());
 }

 static void turn(PlayerBotSession session, long now) {
  Player bot = session.bot();
  Invite inv = INVITES.remove(bot.getObjectId());
  if (inv == null || now >= inv.until() || !active()) return;
  if (!session.autonomous() || session.closing() || !bot.isSpawned() || bot.isDead() || bot.getLevel() < MIN_LEVEL
   || bot.getCurrentTeam() != null || PlayerBotSieges.assignedSiege(bot) != 0) return;
  PanesterraTeam team = PanesterraService.getInstance().getTeam(inv.faction());
  if (team == null || team.isEliminated() || team.getMemberCount() >= SiegeConfig.AHSERION_MAX_PLAYERS_PER_TEAM) return;
  session.standUp();
  var landing = new PlayerBotWorldPlacement.Location(bot.getRace(), MAP_ID, inv.x(), inv.y(), inv.z(), 1, 65, false, false);
  if (!PlayerBotWorldPlacement.placeAt(session, landing)) {
   // If a human already sits in the start room, move directly onto the team's start ring (raid instance).
   if (bot.getWorldId() == MAP_ID || !PlayerBotWorldPlacement.nearHuman(bot.getWorldId(), bot.getX(), bot.getY(), bot.getZ())) {
    session.preparePopulationPlacement();
    TeleportService.teleportTo(bot, MAP_ID, 1, inv.x(), inv.y(), inv.z(), bot.getHeading());
   }
  }
  if (bot.isSpawned() && bot.getWorldId() == MAP_ID && PanesterraService.getInstance().registerBotForAhserion(bot, inv.faction())) {
   PanesterraTeam joined = PanesterraService.getInstance().getTeam(bot);
   if (joined != null && !joined.isEliminated()) {
    ASSIGNED.put(bot.getObjectId(), joined.getFaction());
    PlayerBotSupplies.provision(bot);
   }
  }
 }

 static boolean travel(PlayerBotSession session, PlayerBotNavigation navigation, long now) {
  Player bot = session.bot();
  int id = bot.getObjectId();
  if (!activeParticipant(bot) || bot.getWorldId() != MAP_ID) {
   TRIPS_MAP.remove(id);
   return false;
  }
  PanesterraFaction faction = ASSIGNED.get(id);
  PanesterraTeam team = PanesterraService.getInstance().getTeam(faction);
  if (team == null || team.isEliminated()) {
   forget(id);
   return false;
  }
  if (!PanesterraService.getInstance().areAhserionDoorsOpen()) {
   var start = team.getStartPosition();
   if (start != null && PositionUtil.getDistance(bot, start.getX(), start.getY(), start.getZ()) > ROOM_HOLD_RADIUS) {
    navigation.move(start.getX(), start.getY(), start.getZ());
    return true;
   }
   TRIPS_MAP.remove(id);
   return false;
  }
  Trip trip = TRIPS_MAP.get(id);
  if (trip != null && now - trip.started() > GIVE_UP_MS) {
   TRIPS_MAP.remove(id);
   REST.put(id, now + RETRY_MS);
   navigation.stop();
   return false;
  }
  if (trip == null) {
   if (now < REST.getOrDefault(id, 0L)) return false;
   float[] target = chooseObjectiveSpot(bot, faction);
   if (PositionUtil.getDistance(bot, target[0], target[1], target[2]) <= ARRIVED) {
    REST.put(id, now + 4000);
    return false;
   }
   trip = new Trip(target[0], target[1], target[2], now);
   TRIPS_MAP.put(id, trip);
   TRIPS.incrementAndGet();
   PlayerBotWorldActivities.close(bot);
   PlayerBotQuestRoutes.close(bot);
  }
  if (PositionUtil.getDistance(bot, trip.x(), trip.y(), trip.z()) <= ARRIVED) {
   TRIPS_MAP.remove(id);
   return false;
  }
  if (!navigation.move(trip.x(), trip.y(), trip.z()) && navigation.routeFailed()) {
   TRIPS_MAP.remove(id);
   REST.put(id, now + RETRY_MS);
   return false;
  }
  return true;
 }

 private static float[] chooseObjectiveSpot(Player bot, PanesterraFaction own) {
  int ownShield = ownShieldNpcId(own);
  final Npc[] best = {null};
  final int[] bestPrio = {Integer.MAX_VALUE};
  final double[] bestDist = {Double.MAX_VALUE};
  var world = World.getInstance().getWorldMap(MAP_ID).getMainWorldMapInstance();
  world.forEachNpc(npc -> {
   if (npc == null || npc.isDead() || !npc.isSpawned() || npc.getNpcId() == ownShield) return;
   var kind = PlayerBotSiegeTargets.classify(npc);
   if (kind != PlayerBotSiegeTargets.Kind.AHSERION_CORRIDOR_SHIELD
    && kind != PlayerBotSiegeTargets.Kind.AHSERION_BOSS
    && kind != PlayerBotSiegeTargets.Kind.AHSERION_BARRICADE
    && kind != PlayerBotSiegeTargets.Kind.AHSERION_TANK_CONTROLLER) return;
   if (!bot.isEnemy(npc)) return;
   int prio = PlayerBotSiegeTargets.objectivePriority(true, false, false, kind);
   double d = PositionUtil.getDistance(bot, npc);
   if (prio < bestPrio[0] || prio == bestPrio[0] && d < bestDist[0]) {
    bestPrio[0] = prio;
    bestDist[0] = d;
    best[0] = npc;
   }
  });
  if (best[0] != null) return new float[]{best[0].getX(), best[0].getY(), best[0].getZ()};
  var off = PlayerBotSieges.spreadOffset(bot.getObjectId(), 16f);
  return new float[]{BOSS_X + off[0], BOSS_Y + off[1], BOSS_Z};
 }

 static boolean reviveAtStart(Player bot) {
  if (!activeParticipant(bot) || !bot.isDead()) return false;
  PanesterraFaction faction = ASSIGNED.get(bot.getObjectId());
  PanesterraTeam team = PanesterraService.getInstance().getTeam(faction);
  if (team == null || team.isEliminated() || team.getStartPosition() == null) return false;
  var pos = team.getStartPosition();
  PlayerReviveService.revive(bot, 100, 100, false, 0);
  if (!bot.isDead()) {
   bot.unsetResPosState();
   bot.getLifeStats().triggerFpRestore();
   var off = PlayerBotSieges.spreadOffset(bot.getObjectId(), 6f);
   TeleportService.teleportTo(bot, MAP_ID, 1, pos.getX() + off[0], pos.getY() + off[1], pos.getZ(), pos.getHeading());
   TRIPS_MAP.remove(bot.getObjectId());
   REST.remove(bot.getObjectId());
   RESPAWNS.incrementAndGet();
   return true;
  }
  return false;
 }

 /** Maintenance thread hook called from PlayerBotPvpPresence.plan(). */
 static void plan(Collection<PlayerBotSession> sessions, Collection<Player> players, long now) {
  cleanup(now);
  if (!active()) return;
  var panesterra = PanesterraService.getInstance();
  var factions = panesterra.getActiveAhserionFactions();
  if (factions.isEmpty()) return;
  int capPerTeam = Math.min(PlayerBotConfig.PVP_SIEGE_AHSERION_PER_TEAM, SiegeConfig.AHSERION_MAX_PLAYERS_PER_TEAM);
  if (capPerTeam <= 0) return;

  for (PanesterraFaction faction : factions) {
   PanesterraTeam team = panesterra.getTeam(faction);
   if (team == null || team.isEliminated() || team.getStartPosition() == null) continue;
   long present = ASSIGNED.values().stream().filter(f -> f == faction).count();
   long coming = INVITES.values().stream().filter(i -> i.faction() == faction).count();
   int need = (int) Math.min(4, capPerTeam - (present + coming));
   if (need <= 0) continue;

   var pool = new ArrayList<PlayerBotSession>();
   for (var s : sessions) {
    var bot = s.bot();
    if (!s.autonomous() || s.closing() || !bot.isSpawned() || bot.isDead() || bot.getLevel() < MIN_LEVEL
     || bot.getWorldId() == MAP_ID || bot.isInInstance() || bot.getCurrentTeam() != null
     || INVITES.containsKey(bot.getObjectId()) || ASSIGNED.containsKey(bot.getObjectId())
     || PlayerBotSieges.assignedSiege(bot) != 0 || PlayerBotRoadDuty.assigned(bot)
     || PlayerBotFindGroup.committed(bot) || PlayerBotWorldAscension.pending(bot)
     || DynamicEventService.eventOf(bot) != null || DuelService.getInstance().isDueling(bot)) continue;
    pool.add(s);
   }
   var chosen = PlayerBotSieges.balanceCandidates(pool, need);
   var start = team.getStartPosition();
   for (var s : chosen) {
    var off = PlayerBotSieges.spreadOffset(s.bot().getObjectId(), 10f);
    INVITES.put(s.bot().getObjectId(), new Invite(faction, start.getX() + off[0], start.getY() + off[1], start.getZ(), now + INVITE_MS));
   }
  }
  syncAlliances(sessions);
 }

 private static void cleanup(long now) {
  INVITES.values().removeIf(i -> now >= i.until() || !active());
  var panesterra = PanesterraService.getInstance();
  boolean running = active();
  ASSIGNED.entrySet().removeIf(e -> {
   Player p = World.getInstance().getPlayer(e.getKey());
   PanesterraTeam team = running ? panesterra.getTeam(e.getValue()) : null;
   boolean valid = running && team != null && !team.isEliminated() && p != null && p.isSpawned() && p.getWorldId() == MAP_ID;
   if (valid) return false;
   if (p != null) panesterra.unregisterBot(-1, p);
   TRIPS_MAP.remove(e.getKey());
   REST.remove(e.getKey());
   MEMBERS.remove(e.getKey());
   return true;
  });
  var it = ALLIANCES.entrySet().iterator();
  while (it.hasNext()) {
   var entry = it.next();
   PanesterraFaction f = entry.getKey();
   var list = entry.getValue();
   PanesterraTeam team = running ? panesterra.getTeam(f) : null;
   if (!running || team == null || team.isEliminated()) {
    for (var a : list) disbandAlliance(a);
    it.remove();
    continue;
   }
   list.removeIf(a -> {
    if (a.isDisbanded()) return true;
    for (var m : List.copyOf(a.getMembers())) {
     if (m.isPlayerBot() && MEMBERS.containsKey(m.getObjectId()) && (!m.isSpawned() || m.getWorldId() != MAP_ID)) {
      MEMBERS.remove(m.getObjectId());
      try { if (m.getPlayerAlliance() == a) PlayerBotTeams.remove(m); } catch (RuntimeException ignored) {}
     }
    }
    if (!a.isDisbanded() && a.size() <= 1 && a.getMembers().stream().noneMatch(m -> !m.isPlayerBot())) {
     try { PlayerAllianceService.disband(a, false); } catch (RuntimeException ignored) {}
     return true;
    }
    return false;
   });
   if (list.isEmpty()) it.remove();
  }
  MEMBERS.entrySet().removeIf(e -> {
   var p = World.getInstance().getPlayer(e.getKey());
   return !running || p == null || !p.isInAlliance();
  });
 }

 private static void disbandAlliance(PlayerAlliance a) {
  if (a.isDisbanded()) return;
  for (var m : List.copyOf(a.getMembers())) {
   if (m.isPlayerBot() && MEMBERS.remove(m.getObjectId()) != null) {
    try { if (m.getPlayerAlliance() == a) PlayerBotTeams.remove(m); } catch (RuntimeException ignored) {}
   }
  }
  if (!a.isDisbanded() && (a.size() <= 1 || a.getMembers().stream().noneMatch(m -> !m.isPlayerBot()))) {
   try { PlayerAllianceService.disband(a, false); } catch (RuntimeException ignored) {}
  }
 }

 private static void syncAlliances(Collection<PlayerBotSession> sessions) {
  var byFaction = new EnumMap<PanesterraFaction, List<Player>>(PanesterraFaction.class);
  for (var s : sessions) {
   var bot = s.bot();
   PanesterraFaction f = ASSIGNED.get(bot.getObjectId());
   if (f == null || !bot.isSpawned() || bot.isDead() || bot.getWorldId() != MAP_ID || bot.isInTeam()) continue;
   byFaction.computeIfAbsent(f, k -> new ArrayList<>()).add(bot);
  }
  for (var entry : byFaction.entrySet()) {
   PanesterraFaction f = entry.getKey();
   var free = entry.getValue();
   var list = ALLIANCES.computeIfAbsent(f, k -> new ArrayList<>());
   list.removeIf(PlayerAlliance::isDisbanded);
   try {
    for (var a : list) {
     var it = free.iterator();
     while (it.hasNext() && a.size() < ALLIANCE_CAP) {
      var b = it.next();
      if (!b.isInTeam()) { PlayerAllianceService.addPlayer(a, b); MEMBERS.put(b.getObjectId(), f); }
      it.remove();
     }
    }
    while (free.size() >= 2 && list.size() < 2) {
     Player first = free.removeFirst(), second = free.removeFirst();
     if (first.isInTeam() || second.isInTeam()) continue;
     var a = PlayerAllianceService.createAlliance(first, second, TeamType.ALLIANCE);
     list.add(a);
     MEMBERS.put(first.getObjectId(), f);
     MEMBERS.put(second.getObjectId(), f);
     while (!free.isEmpty() && a.size() < ALLIANCE_CAP) {
      var b = free.removeFirst();
      if (!b.isInTeam()) { PlayerAllianceService.addPlayer(a, b); MEMBERS.put(b.getObjectId(), f); }
     }
    }
   } catch (RuntimeException e) {
    log.warn("Ahserion alliance update deferred for {}: {}", f, e.getMessage());
   }
  }
 }

 static void forget(int botId) {
  INVITES.remove(botId);
  TRIPS_MAP.remove(botId);
  REST.remove(botId);
  MEMBERS.remove(botId);
  if (ASSIGNED.remove(botId) != null) {
   Player p = World.getInstance().getPlayer(botId);
   if (p != null) PanesterraService.getInstance().unregisterBot(-1, p);
  }
 }

 static String stats() {
  var counts = new EnumMap<PanesterraFaction, Integer>(PanesterraFaction.class);
  for (var f : ASSIGNED.values()) counts.merge(f, 1, Integer::sum);
  return "active=" + active() + ", doorsOpen=" + PanesterraService.getInstance().areAhserionDoorsOpen()
   + ", assigned=" + ASSIGNED.size() + " " + counts + ", targets=" + TARGETED.get()
   + ", trips=" + TRIPS.get() + ", respawns=" + RESPAWNS.get();
 }

 private PlayerBotAhserion() {}
}
