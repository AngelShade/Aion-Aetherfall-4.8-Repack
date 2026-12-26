package com.aionemu.gameserver.services.playerbot;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import com.aionemu.gameserver.configs.main.PlayerBotConfig;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.model.ChatType;
import com.aionemu.gameserver.model.CreatureType;
import com.aionemu.gameserver.model.Race;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.instance.InstanceProgressionType;
import com.aionemu.gameserver.model.instance.instancescore.DredgionInstanceScore;
import com.aionemu.gameserver.model.instance.instancescore.PvpInstanceScore;
import com.aionemu.gameserver.model.team.TemporaryPlayerTeam;
import com.aionemu.gameserver.model.templates.portal.PortalLoc;
import com.aionemu.gameserver.network.aion.serverpackets.SM_MESSAGE;
import com.aionemu.gameserver.services.DialogService;
import com.aionemu.gameserver.utils.PacketSendUtility;
import com.aionemu.gameserver.utils.PositionUtil;
import com.aionemu.gameserver.world.WorldMapInstance;
import com.aionemu.gameserver.world.geo.GeoService;

/**
 * Native Dredgion teams share an objective while each bot navigates from its own position.
 * The instance handlers own all scoring, spawn changes, and match completion.
 */
final class PlayerBotDredgion {
 /** One Dredgion: scored targets (npc id -> points), path openers, the captain and who wins on its death. */
 record Lane(int armory,int shieldGenerator) {}
 record Ship(int map,String name,Map<Integer,Integer> points,Set<Integer> openers,int captain,boolean killerWins,
             int gravity,int cabinSurkana,Lane port,Lane starboard) {
  Lane lane(boolean east){return east?starboard:port;}
 }
 static final int BARANATH_SHIELD_GENERATOR=700508;
 static final int BARANATH_KALANADI=215093;
 static final float MIDLINE_X=485f;
 static final Ship BARANATH=new Ship(300110000,"Baranath Dredgion",Map.ofEntries(
  Map.entry(700485,500),Map.entry(700486,500),Map.entry(700495,500),Map.entry(700496,500),Map.entry(700490,600),Map.entry(700491,600),
  Map.entry(700497,700),Map.entry(700498,700),Map.entry(700492,800),Map.entry(700493,800),Map.entry(700487,900),Map.entry(700494,900),
  Map.entry(700488,1080),Map.entry(700489,1080)),
  Set.of(700504,700508),214823,true,700487,700498,new Lane(700486,700508),new Lane(700485,700508));
 static final Ship CHANTRA=new Ship(300210000,"Chantra Dredgion",Map.ofEntries(
  Map.entry(700838,400),Map.entry(700839,400),Map.entry(700840,700),Map.entry(700848,700),Map.entry(700849,700),Map.entry(700850,700),Map.entry(700851,700),
  Map.entry(700845,800),Map.entry(700846,800),Map.entry(700847,900),Map.entry(700841,1000),Map.entry(700842,1000),Map.entry(700843,1100),Map.entry(700844,1100),
  Map.entry(216941,1000),Map.entry(216885,500),Map.entry(700836,100)),
  Set.of(730349,730350,730351,730352,216882),216886,false,700840,700851,new Lane(700838,730351),new Lane(700839,730352));
 static final Ship TERATH=new Ship(300440000,"Terath Dredgion",Map.ofEntries(
  Map.entry(701441,400),Map.entry(701442,400),Map.entry(701443,700),Map.entry(701451,700),Map.entry(701452,700),Map.entry(701453,700),Map.entry(701454,700),
  Map.entry(701448,800),Map.entry(701449,800),Map.entry(701450,900),Map.entry(701444,1000),Map.entry(701445,1000),Map.entry(701446,1100),Map.entry(701447,1100),
  Map.entry(233377,1000),Map.entry(233370,500),Map.entry(701439,100)),
  Set.of(730570,730571,730572,730573,233378),233371,false,701443,701454,new Lane(701441,730572),new Lane(701442,730573));
 static final List<Ship> SHIPS=List.of(BARANATH,CHANTRA,TERATH);
 /** A hatch or deck officer is worth this much to a bot: below most Surkanas, so the near rooms go first. */
 static final int OPENER_VALUE=300,CAPTAIN_VALUE=2000;
 static final float RANGE=45,MOB_RANGE=24;
 private static final int CAPTAIN_POINTS=1000;
 private static final int OPENING_WINDOW_MS=240_000,OPENING_GRACE_MS=25_000;
 private static final long CONTEST_OBSERVATION_MS=8000,REGROUP_MAX_WAIT_MS=10_000,PORTAL_CONFIRM_MS=2500,PORTAL_RETRY_SKIP_MS=5000;
 private static final long PACK_HOLD_MAX_MS=8_000,PACK_HOLD_COOLDOWN_MS=6_000;
 private static final float GUARD_RADIUS=25, FLOOR_GAP=5, PORTAL_MARGIN=8, START_CABIN_Y=205f, CABIN_INTERIOR_Y=183.5f, CAPTAIN_CABIN_Y=795f;
 static final int ROOM_GUARD_MAX_HP=250_000, ROOM_GUARD_MAX_HP_GAUGE=14, ROOM_GUARD_SQUAD_READY=3;
 static final float ROOM_GUARD_SQUAD_RANGE=28f;
 private static final float PACK_HEALER_GAP=22f,PACK_CENTROID_GAP=26f,PACK_RELEASE_HEALER=14f,PACK_RELEASE_CENTROID=18f,PACK_NEAR_RADIUS=100f;
 static final float ISOLATED_MOB_RADIUS=25f;
 static final float READY_HP=55,READY_MP=25,RECOVERED_HP=75,RECOVERED_MP=50;
 static final long MAX_TRIP_MS=180000;
 static final int ROUTE_FAIL_ABORT_THRESHOLD=3;
 private static final long UNREACHABLE_MS=20000,CALL_MS=60000,STALL_MS=12000,REFRESH_MS=1500;
 static final AtomicLong TARGETED=new AtomicLong(),PICKS=new AtomicLong(),ARRIVALS=new AtomicLong(),UNREACHABLE=new AtomicLong(),CALLS=new AtomicLong(),
  SURKANAS=new AtomicLong(),CAPTAINS=new AtomicLong();
 private static final AtomicLong ARMORY_OPENINGS=new AtomicLong(),GRAVITY_OPENINGS=new AtomicLong(),SHIELD_OPENINGS=new AtomicLong(),
  CONTEST_ROTATIONS=new AtomicLong();
 private static final Set<Integer> CHANTRA_PORTALS=Set.of(730311,730312,730314,730315,730357,730358);
 private static final Set<Integer> TERATH_PORTALS=Set.of(730558,730559,730560,730561,730562,730563);
 private static final Set<Integer> CAPTAIN_PORTALS=Set.of(730357,730358,730562,730563);
 private static final Set<Integer> SHIELDS=Set.of(700502,730345,730346,730566,730567);
 private static final int BARANATH_CABIN_DOOR=700504;
 private static final Set<Integer> BULKHEADS=Set.of(700598,700599,730353,730354,730574,730575);
 private static final int BULKHEAD_BYPASS_MIN_HP=500;
 static final float ROOM_GUARD_DEFER_RANGE=35f;
 static final int BYPASS_NONE=0,BYPASS_STBD_ENTRY=1,BYPASS_OUTER=2,BYPASS_DROP=3,BYPASS_MID=4,BYPASS_DONE=5;
 private static final float GRAVITY_PORT_BH_X=445.5f,GRAVITY_STBD_BH_X=524.7f;
 static final PlayerBotNavigation.Point GRAVITY_STBD_ENTRY=new PlayerBotNavigation.Point(560f,285f,409.73f);
 static final PlayerBotNavigation.Point GRAVITY_PORT_OUTER=new PlayerBotNavigation.Point(402f,352f,402.60f);
 static final PlayerBotNavigation.Point GRAVITY_STBD_OUTER=new PlayerBotNavigation.Point(568f,352f,402.61f);
 static final PlayerBotNavigation.Point GRAVITY_PORT_DROP=new PlayerBotNavigation.Point(413f,488f,393.56f);
 static final PlayerBotNavigation.Point GRAVITY_STBD_DROP=new PlayerBotNavigation.Point(556f,488f,393.54f);
 static final PlayerBotNavigation.Point GRAVITY_MID=new PlayerBotNavigation.Point(485f,493f,397.27f);
 private record TeamKey(WorldMapInstance instance, Race race) {}
 private record Assignment(Npc objective, Npc guard, boolean human) {
  Npc focus(){return guard==null ? objective : guard;}
 }
 private static final class TeamPlan {
  final Map<Integer,Long> skipped=new HashMap<>(), called=new HashMap<>();
  final Set<Integer> members=ConcurrentHashMap.newKeySet();
  final Map<Integer,Npc> blocked=new HashMap<>();
  List<Npc> portals=List.of();
  volatile Assignment assignment;
  volatile long refreshAt;
  volatile long bypassUntil;
  volatile long regroupSince;
  long portalsAt;
  boolean openingChosen, closing;
  int deficit;
  Npc openingGenerator;
 }
 private static final class Plan {
  final TeamKey key;
  final TeamPlan team;
  final Map<Integer,Long> skipped=new HashMap<>();
  Npc focus, waypoint, portalPending, bypassObjective;
  long pickedAt,progressAt,lastTravel,tryRouteAt,bulkheadCheckAt,portalPendingAt,scoutHoldUntil,packHoldSince,packHoldCooldownUntil;
  float x,y,z,px,py,pz,lastObservedY;
  int bypassStage,bypassRouteFails,waypointRouteFails;
  boolean bypassAborted;

  Plan(TeamKey key,TeamPlan team){this.key=key;this.team=team;}

  void progress(Player bot,long now) {
   x=bot.getX();y=bot.getY();z=bot.getZ();progressAt=now;
  }
 }
 private static final Map<Integer,Plan> PLANS=new ConcurrentHashMap<>();
 private static final Map<TeamKey,TeamPlan> TEAMS=new ConcurrentHashMap<>();
 private static final Set<Integer> SEEN=ConcurrentHashMap.newKeySet();

 static boolean enabled(){return PlayerBotConfig.PVP_ENABLED && PlayerBotConfig.PVP_BATTLEGROUNDS && PlayerBotConfig.PVP_DREDGION;}
 static Ship ship(int map){for(var s:SHIPS)if(s.map()==map)return s;return null;}
 static boolean aboard(Player player){return player.getPosition()!=null && ship(player.getWorldId())!=null && player.isInInstance();}
 static boolean activeMatch(Player player) {
  if(!aboard(player))return false;
  var handler=player.getPosition().getWorldMapInstance().getInstanceHandler();
  var score=handler==null?null:handler.getInstanceScore();
  return score==null || score.getInstanceProgressionType()!=InstanceProgressionType.END_PROGRESS;
 }
 static boolean isBulkhead(int npcId){return BULKHEADS.contains(npcId);}
 static boolean isBlockingBarrier(int npcId){return isBulkhead(npcId) || npcId==BARANATH_CABIN_DOOR;}
 static boolean bulkheadBypassable(boolean isBulkhead,int hp,boolean humanAttacking,boolean shieldBlockingLane,boolean targetingGravity) {
  return targetingGravity && isBulkhead && hp>=BULKHEAD_BYPASS_MIN_HP && !humanAttacking && !shieldBlockingLane;
 }
 static boolean shouldAbortBypass(float botY,boolean stalled,boolean timedOut,boolean routeFailed,int consecutiveRouteFails) {
  if(botY<=START_CABIN_Y)return false;
  return stalled || timedOut || routeFailed && consecutiveRouteFails>=ROUTE_FAIL_ABORT_THRESHOLD;
 }
 static boolean shouldSkipWaypoint(float botY,boolean stalled,boolean timedOut,boolean routeFailed,int consecutiveRouteFails) {
  if(stalled || timedOut)return true;
  return botY>START_CABIN_Y && routeFailed && consecutiveRouteFails>=ROUTE_FAIL_ABORT_THRESHOLD;
 }
 static boolean captainPrerequisite(Ship ship,int targetNpcId,boolean cabinSurkanaAlive) {
  return ship!=null && targetNpcId==ship.captain() && cabinSurkanaAlive;
 }
 static boolean allowOptionalMobPull(boolean hasLivingOutsideTeammate,double nearestOutsideTeammateDist) {
  return !hasLivingOutsideTeammate || nearestOutsideTeammateDist<=ISOLATED_MOB_RADIUS;
 }
 static boolean packHoldNeeded(boolean inCabin,boolean inCombat,boolean enemyNear,boolean hasHumanGuide,
                               double healerBehindDist,double centroidBehindDist,boolean alreadyHolding,
                               long holdSince,long cooldownUntil,long now) {
  if(inCabin || inCombat || enemyNear || hasHumanGuide)return false;
  boolean tooFar=healerBehindDist>(alreadyHolding?PACK_RELEASE_HEALER:PACK_HEALER_GAP)
   || centroidBehindDist>(alreadyHolding?PACK_RELEASE_CENTROID:PACK_CENTROID_GAP);
  if(!tooFar)return false;
  if(alreadyHolding)return now-holdSince<PACK_HOLD_MAX_MS;
  return now>=cooldownUntil;
 }
 static Npc routingFocus(Npc objective,Npc guard,double distToObjective) {
  if(guard!=null && !isBlockingBarrier(guard.getNpcId()) && distToObjective>ROOM_GUARD_DEFER_RANGE)
   return objective;
  return guard!=null ? guard : objective;
 }
 /** Advance the monotonic outer-corridor bypass stage around an intact Gravity bulkhead (all 3 ships share hull geometry). */
 static int nextGravityBypassStage(int currentStage,float botX,float botY,float botZ) {
  if(currentStage>=BYPASS_DONE)return BYPASS_DONE;
  if(botX>=455f && botX<=515f && botY>=340f)return BYPASS_DONE;
  if(botX>=447f && botX<=523f && botY<340f)return BYPASS_DONE;
  if(botX>=GRAVITY_PORT_BH_X && botX<=GRAVITY_STBD_BH_X)return BYPASS_DONE;
  boolean port=botX<GRAVITY_PORT_BH_X;
  int stage=currentStage;
  if(stage==BYPASS_NONE)stage=!port && botY<285f ? BYPASS_STBD_ENTRY : BYPASS_OUTER;
  if(stage==BYPASS_STBD_ENTRY && (port || PositionUtil.getDistance(botX,botY,botZ,GRAVITY_STBD_ENTRY.x(),GRAVITY_STBD_ENTRY.y(),GRAVITY_STBD_ENTRY.z())<=6f || botY>=285f && botX>=556f))
   stage=BYPASS_OUTER;
  var outer=port ? GRAVITY_PORT_OUTER : GRAVITY_STBD_OUTER;
  if(stage==BYPASS_OUTER && (PositionUtil.getDistance(botX,botY,botZ,outer.x(),outer.y(),outer.z())<=4f || botY>=348f))
   stage=BYPASS_DROP;
  var drop=port ? GRAVITY_PORT_DROP : GRAVITY_STBD_DROP;
  if(stage==BYPASS_DROP && (PositionUtil.getDistance(botX,botY,botZ,drop.x(),drop.y(),drop.z())<=12f || botY>=475f && botZ<=397f))
   stage=BYPASS_MID;
  if(stage==BYPASS_MID && PositionUtil.getDistance(botX,botY,botZ,GRAVITY_MID.x(),GRAVITY_MID.y(),GRAVITY_MID.z())<=12f)
   stage=BYPASS_DONE;
  return stage;
 }
 static PlayerBotNavigation.Point gravityBypassWaypoint(int stage,boolean portSide) {
  return switch(stage) {
   case BYPASS_STBD_ENTRY -> GRAVITY_STBD_ENTRY;
   case BYPASS_OUTER -> portSide ? GRAVITY_PORT_OUTER : GRAVITY_STBD_OUTER;
   case BYPASS_DROP -> portSide ? GRAVITY_PORT_DROP : GRAVITY_STBD_DROP;
   case BYPASS_MID -> GRAVITY_MID;
   default -> null;
  };
 }
 private static boolean laneDefenseShieldIntact(Player bot,boolean portSide) {
  if(bot==null || bot.getWorldMapInstance()==null)return false;
  for(Npc npc:bot.getWorldMapInstance().getNpcs()) {
   if(!SHIELDS.contains(npc.getNpcId()) || !alive(npc))continue;
   if((npc.getX()<MIDLINE_X)==portSide && npc.getLifeStats().getCurrentHp()>0)return true;
  }
  return false;
 }
 private static boolean sideBulkheadBypassable(Player bot,Ship ship,Npc objective,Npc bulkhead) {
  if(ship==null || objective==null || bulkhead==null || objective.getNpcId()!=ship.gravity())return false;
  if(!isBulkhead(bulkhead.getNpcId()))return false;
  boolean portSide=bulkhead.getX()<MIDLINE_X;
  return bulkheadBypassable(true,bulkhead.getLifeStats().getCurrentHp(),
   PlayerBotDredgionParty.humanAttacking(bot,bulkhead),laneDefenseShieldIntact(bot,portSide),true);
 }
 private static Npc outerSideBulkheadForGravity(Player bot,Ship ship,Npc objective) {
  if(ship==null || objective==null || objective.getNpcId()!=ship.gravity())return null;
  float bx=bot.getX();
  if(bx>=GRAVITY_PORT_BH_X && bx<=GRAVITY_STBD_BH_X)return null;
  boolean portSide=bx<GRAVITY_PORT_BH_X;
  for(Npc npc:bot.getWorldMapInstance().getNpcs()) {
   if(!isBulkhead(npc.getNpcId()) || !alive(npc))continue;
   if((npc.getX()<MIDLINE_X)==portSide)return npc;
  }
  return null;
 }
 private static boolean bypassingBulkhead(Player bot,Npc bulkhead) {
  if(!isBulkhead(bulkhead.getNpcId()))return false;
  Plan plan=PLANS.get(bot.getObjectId());
  if(plan==null || plan.key.instance()!=bot.getWorldMapInstance() || plan.bypassAborted)return false;
  var assigned=plan.team.assignment;
  return assigned!=null && sideBulkheadBypassable(bot,ship(bot.getWorldId()),assigned.objective(),bulkhead);
 }
 static boolean cabinTarget(Ship ship,int npcId){return ship!=null && (npcId==ship.captain() || npcId==ship.cabinSurkana());}
 static boolean oneDmgAiName(String ai){return "surkana".equals(ai) || "onedmg_passive".equals(ai);}
 static boolean oneDmgObject(Creature target) {
  return target instanceof Npc npc && npc.getObjectTemplate()!=null && oneDmgAiName(npc.getObjectTemplate().getAiName());
 }
 static boolean ready(double health,double mana,boolean recovering) {
  return Double.isFinite(health) && Double.isFinite(mana) && health>0
   && health>=(recovering?RECOVERED_HP:READY_HP) && mana>=(recovering?RECOVERED_MP:READY_MP);
 }
 static boolean ready(Player bot) {
  return bot!=null && !bot.isDead() && ready(PlayerBotDefense.health(bot),PlayerBotDefense.mana(bot),PlayerBotRecoveryIntent.active(bot));
 }
 static boolean recover(Player bot,boolean combat) {
  return !combat && bot!=null && !bot.isDead() && !ready(bot);
 }
 static double lateEstimateSeconds(double distance,float speed) {
  return (Math.max(0,distance)*1.35+15.0)/Math.max(.1f,speed);
 }
 static boolean isFriendlyShield(Player bot,Npc npc) {
  if(bot==null || npc==null || !SHIELDS.contains(npc.getNpcId()))return false;
  var pos=bot.getPosition();
  var inst=pos==null?null:pos.getWorldMapInstance();
  var handler=inst==null?null:inst.getInstanceHandler();
  if(handler==null || !(handler.getInstanceScore() instanceof DredgionInstanceScore score))return false;
  return isFriendlyShield(bot.getRace(),score.shieldOwner(npc.getObjectId()));
 }
 static boolean isFriendlyShield(Race botRace,Race shieldOwner) {
  return botRace!=null && shieldOwner!=null && botRace==shieldOwner;
 }
 /** What an objective is worth to a bot right now; 0 = not an objective (or a captain that would hand the enemy the win). */
 static int value(Ship ship,int npcId,boolean captainWins) {
  if(ship==null)return 0;
  if(npcId==ship.captain())return ship.killerWins() || captainWins?CAPTAIN_VALUE:0;
  if(ship.openers().contains(npcId) || SHIELDS.contains(npcId))return OPENER_VALUE;
  if(ship==BARANATH && npcId==BARANATH_KALANADI)return 42;
  return ship.points().getOrDefault(npcId,0);
 }
 private static int value(Player bot,Ship ship,Npc npc,boolean captainWins) {
  if(npc==null || isFriendlyShield(bot,npc))return 0;
  return value(ship,npc.getNpcId(),captainWins);
 }
 static double score(int value,double distance){return value<=0?0:value/(Math.max(0,distance)+20);}
 /** A room's Surkana: a 700xxx/701xxx device worth 400+ (the 100-point items and named officers are not). */
 /** Lane of a defense shield generator: 0 = port, 1 = starboard, -1 = not a shield generator. */
 static int shieldGeneratorLane(Ship ship,int npcId,float x) {
  if(ship==null)return -1;
  if(ship==BARANATH)return npcId==BARANATH_SHIELD_GENERATOR?(x<MIDLINE_X?0:1):-1;
  if(npcId==ship.port().shieldGenerator())return 0;
  if(npcId==ship.starboard().shieldGenerator())return 1;
  return -1;
 }
 private static boolean isShieldGenerator(Ship ship,Npc npc){return npc!=null && shieldGeneratorLane(ship,npc.getNpcId(),npc.getX())>=0;}
 static boolean surkana(Ship ship,int npcId){return npcId>=700000 && npcId<702000 && ship.points().getOrDefault(npcId,0)>=400;}
 static boolean captainWins(Ship ship,int ownPoints,int opposingPoints) {
  return ship.killerWins() || (long)ownPoints+CAPTAIN_POINTS>opposingPoints;
 }
 private static boolean captainWins(Player bot,Ship ship) {
  if(ship.killerWins())return true;
  var handler=bot.getPosition().getWorldMapInstance().getInstanceHandler();
  Race race=bot.getRace();
  if(handler==null || !(handler.getInstanceScore() instanceof PvpInstanceScore<?> score))return false;
  synchronized(score) {
   return captainWins(ship,score.getPointsByRace(race),score.getPointsByRace(race==Race.ELYOS?Race.ASMODIANS:Race.ELYOS));
  }
 }
 static boolean captainAttackAllowed(Player bot,Npc npc) {
  if(!enabled() || !aboard(bot))return true;
  Ship ship=ship(bot.getWorldId());
  if(npc.getNpcId()!=ship.captain() || captainWins(bot,ship))return true;
  return captainRetaliationOrHuman(npc.getAggroList()!=null && npc.getAggroList().isHating(bot),
   npc.getTarget()==bot,PlayerBotDredgionParty.humanAttacking(bot,npc));
 }
 static boolean captainRetaliationOrHuman(boolean hatingBot,boolean targetingBot,boolean humanAttacking) {
  return hatingBot || targetingBot || humanAttacking;
 }
 static boolean started(Player bot) {
  var handler=bot.getPosition().getWorldMapInstance().getInstanceHandler();
  return handler!=null && handler.getInstanceScore()!=null && handler.getInstanceScore().getInstanceProgressionType()!=null
   && handler.getInstanceScore().getInstanceProgressionType().isStartProgress();
 }
 private static boolean alive(Npc npc) {
  return npc!=null && npc.isSpawned() && !npc.isDead() && !npc.getLifeStats().isAboutToDie();
 }
 private static Assignment assignment(Player bot) {
  Plan plan=PLANS.get(bot.getObjectId());
  return plan==null || plan.key.instance()!=bot.getWorldMapInstance() ? null : plan.team.assignment;
 }
 static boolean hasHumanObjective(Player bot) {
  var assigned=assignment(bot);
  return assigned!=null && assigned.human();
 }
 static boolean bypassingContest(Player bot,long now) {
  Plan plan=PLANS.get(bot.getObjectId());
  return plan!=null && plan.key.instance()==bot.getWorldMapInstance() && now<plan.team.bypassUntil;
 }
 /** Admit the assigned objective/room guard, or a nearby scoring Balaur monster along the way. */
 static boolean scoringMob(Player bot,Ship ship,Npc npc) {
  if(ship==null || npc==null || npc.getMaster()!=npc || !alive(npc))return false;
  int id=npc.getNpcId();
  if(id==ship.captain() || surkana(ship,id) || portal(ship,id) || SHIELDS.contains(id) || BULKHEADS.contains(id) || ship.openers().contains(id))return false;
  return canSelect(bot,ship,npc,false) && (npc.getRace()==Race.DRAKAN || npc.getType(bot)==CreatureType.AGGRESSIVE);
 }
 static boolean blockingBulkheadCandidate(float botX,float botY,float botZ,float objX,float objY,float bhX,float bhY,float bhZ) {
  if(Math.abs(botZ-bhZ)>FLOOR_GAP)return false;
  double distBh=Math.hypot(botX-bhX,botY-bhY);
  if(distBh>30)return false;
  double dx=objX-botX,dy=objY-botY,lenSq=dx*dx+dy*dy;
  if(lenSq<1)return false;
  // Bulkheads (and Baranath cabin doors) are thin north-south barriers (~13-16m along Y) separating X-side lanes
  // from the room beyond. Detect any crossing of the barrier X-plane inside its corridor Y window, even when
  // approaching near the south end where center-based dot products turn negative.
  boolean crossesX=botX<=bhX && objX>bhX || botX>=bhX && objX<bhX;
  if(!crossesX)return false;
  double t=(bhX-botX)/dx;
  if(t<0 || t>1)return false;
  double crossY=botY+dy*t;
  return Math.abs(crossY-bhY)<=12;
 }
 private static Npc blockingBulkhead(Player bot,Ship ship,TeamPlan team,Npc focus,boolean forceNear) {
  if(ship==null || focus==null)return null;
  Npc best=null;double nearest=Double.POSITIVE_INFINITY;
  for(Npc npc:bot.getWorldMapInstance().getNpcs()) {
   if(npc==focus || !isBlockingBarrier(npc.getNpcId()) || !alive(npc) || team!=null && team.skipped.containsKey(npc.getObjectId()))continue;
   if(!canSelect(bot,ship,npc,false))continue;
   double d=PositionUtil.getDistance(bot,npc);
   boolean match=forceNear
    ? d<=22 && Math.abs(bot.getZ()-npc.getZ())<=FLOOR_GAP
    : blockingBulkheadCandidate(bot.getX(),bot.getY(),bot.getZ(),focus.getX(),focus.getY(),npc.getX(),npc.getY(),npc.getZ());
   if(match && (d<nearest || d==nearest && best!=null && npc.getObjectId()<best.getObjectId())){nearest=d;best=npc;}
  }
  return best;
 }
 private static boolean isolatedForOptionalMob(Player bot) {
  var party=bot.getCurrentTeam();
  if(party==null)return false;
  var inst=bot.getWorldMapInstance();
  boolean hasOutside=false;
  double nearest=Double.POSITIVE_INFINITY;
  for(Player member:party.getOnlineMembers()) {
   if(member==bot || member.getRace()!=bot.getRace() || member.getWorldMapInstance()!=inst
    || !member.isSpawned() || member.isDead() || member.getY()<=CABIN_INTERIOR_Y)continue;
   hasOutside=true;
   nearest=Math.min(nearest,PositionUtil.getDistance(bot,member));
  }
  return !allowOptionalMobPull(hasOutside,nearest);
 }
 static boolean mechanicEnemy(Player bot,Npc npc,List<Player> party) {
  if(!enabled() || !aboard(bot) || !alive(npc) || !captainAttackAllowed(bot,npc)
   || PlayerBotMarks.nativeCcMarked(bot,npc) || isFriendlyShield(bot,npc)
   || !ready(bot))return false;
  var assigned=assignment(bot);
  boolean primary=assigned!=null && npc==assigned.focus() && PositionUtil.isInRange(bot,npc,RANGE);
  boolean bulkhead=isBlockingBarrier(npc.getNpcId()) && PositionUtil.isInRange(bot,npc,22) && canSelect(bot,ship(bot.getWorldId()),npc,false) && !bypassingBulkhead(bot,npc);
  boolean mob=!primary && !bulkhead && !hasHumanObjective(bot) && PositionUtil.isInRange(bot,npc,MOB_RANGE)
   && scoringMob(bot,ship(bot.getWorldId()),npc) && !isolatedForOptionalMob(bot);
  if(!primary && !bulkhead && !mob)return false;
  boolean yes=visibleHere(bot,npc);
  if(yes && SEEN.add(npc.getObjectId())){TARGETED.incrementAndGet();if(SEEN.size()>20000)SEEN.clear();}
  return yes;
 }
 static boolean companionEnemy(Player owner,Player bot,Npc npc,List<Player> party) {
  if(!enabled() || !aboard(bot) || owner==null || !alive(npc) || !captainAttackAllowed(bot,npc)
   || PlayerBotMarks.nativeCcMarked(bot,npc) || isFriendlyShield(bot,npc))return false;
  Ship ship=ship(bot.getWorldId());
  if(!canSelect(bot,ship,npc,captainWins(bot,ship) || PlayerBotDredgionParty.humanAttacking(bot,npc)))return false;
  boolean ownerNearObjective=PositionUtil.isInRange(owner,npc,20) && (surkana(ship,npc.getNpcId())
   || ship.openers().contains(npc.getNpcId()) || isBulkhead(npc.getNpcId()) || value(bot,ship,npc,true)>0);
  boolean ownerAttacking=PlayerBotDredgionParty.humanAttacking(bot,npc);
  if(!ownerNearObjective && !ownerAttacking)return false;
  return PositionUtil.isInRange(bot,npc,RANGE) && visibleHere(bot,npc);
 }
 static Npc objectiveFocus(Player bot,List<Npc> enemies) {
  if(!enabled() || !aboard(bot))return null;
  var assigned=assignment(bot);
  return assigned!=null && enemies.contains(assigned.focus()) && captainAttackAllowed(bot,assigned.focus()) ? assigned.focus() : null;
 }
 static Npc companionObjectiveFocus(Player owner,Player bot,List<Npc> enemies) {
  if(!enabled() || !aboard(bot) || owner==null || enemies.isEmpty())return null;
  Ship ship=ship(bot.getWorldId());
  Npc best=null;double top=0;
  for(Npc npc:enemies) {
   if(isFriendlyShield(bot,npc) || !captainAttackAllowed(bot,npc))continue;
   if(isBulkhead(npc.getNpcId()) && PositionUtil.isInRange(bot,npc,22))return npc;
   int v=value(bot,ship,npc,captainWins(bot,ship) || PlayerBotDredgionParty.humanAttacking(bot,npc));
   if(v<=0)continue;
   double s=score(v,PositionUtil.getDistance(owner,npc));
   if(s>top || s==top && best!=null && npc.getObjectId()<best.getObjectId()){top=s;best=npc;}
  }
  return best;
 }
 private static boolean visibleHere(Player bot,Npc npc) {
  return npc.getWorldMapInstance()==bot.getWorldMapInstance() && Math.abs(bot.getZ()-npc.getZ())<=FLOOR_GAP
   && PlayerBotTargetEligibility.visible(bot,npc) && GeoService.getInstance().canSee(bot,npc);
 }
 static boolean portal(Ship ship,int npcId) {
  return ship==CHANTRA && CHANTRA_PORTALS.contains(npcId) || ship==TERATH && TERATH_PORTALS.contains(npcId);
 }
 static boolean isStartCabinPortal(Ship ship,int npcId) {
  return portal(ship,npcId) && !CAPTAIN_PORTALS.contains(npcId);
 }
 static boolean portalAllowedFrom(Ship ship,int portalNpcId,float botY) {
  return portal(ship,portalNpcId) && !(isStartCabinPortal(ship,portalNpcId) && botY>START_CABIN_Y);
 }
 static boolean preferCabinPortal(Ship ship,int focusNpcId,float botZ,float focusZ,int portalNpcId) {
  return preferCabinPortal(ship,focusNpcId,CAPTAIN_CABIN_Y,botZ,focusZ,portalNpcId);
 }
 static boolean preferCabinPortal(Ship ship,int focusNpcId,float botY,float botZ,float focusZ,int portalNpcId) {
  return ship!=BARANATH && CAPTAIN_PORTALS.contains(portalNpcId) && cabinTarget(ship,focusNpcId)
   && (botY<CAPTAIN_CABIN_Y || Math.abs(botZ-focusZ)>FLOOR_GAP);
 }
 static boolean shouldClearPortalSkipsOnRespawn(float prevY,float botY) {
  return prevY>CABIN_INTERIOR_Y && botY<=CABIN_INTERIOR_Y;
 }
 static boolean arrivedWithoutCombat(boolean isPortalUse,boolean isFocus,boolean moved,boolean routeFailed,boolean inRange,boolean visible) {
  return !isPortalUse && isFocus && !moved && !routeFailed && inRange && visible;
 }
 private static void clearPortalSkips(Plan plan,Ship ship,long now) {
  if(plan.portalPending!=null)plan.skipped.remove(plan.portalPending.getObjectId());
  for(Npc p:portals(ship,plan,now))plan.skipped.remove(p.getObjectId());
 }
 static float portalApproachRange(Npc npc) {
  return portalApproachRange(npc==null || npc.getObjectTemplate()==null ? 5 : npc.getObjectTemplate().getTalkDistance());
 }
 static float portalApproachRange(int talkDistance) {
  return Math.max(2.5f,Math.min(3.5f,talkDistance-1.0f));
 }
 static boolean canUsePortal(Player bot,Npc npc) {
  return PositionUtil.isInTalkRange(bot,npc) && PlayerBotTargetEligibility.visible(bot,npc)
   && GeoService.getInstance().canSee(bot,npc) && DialogService.isInteractionAllowed(bot,npc);
 }
 private static PortalLoc destination(Player bot,Ship ship,Npc portal) {
  var path=DataManager.PORTAL2_DATA.getPortalUsePath(portal.getNpcId(),bot);
  if(path==null || path.getRace()!=Race.PC_ALL && path.getRace()!=bot.getRace())return null;
  var destination=DataManager.PORTAL_LOC_DATA.getPortalLoc(path.getLocId());
  return destination!=null && destination.getWorldId()==ship.map() ? destination : null;
 }
 static boolean portalImproves(double direct,double toPortal,double fromLanding,boolean directBlocked) {
  return fromLanding+PORTAL_MARGIN<direct && (directBlocked || toPortal+fromLanding+PORTAL_MARGIN<direct);
 }
 private static Npc waypoint(Player bot,Ship ship,Plan plan,Npc focus,long now) {
  if(PositionUtil.isInRange(bot,focus,RANGE) && visibleHere(bot,focus) && !plan.skipped.containsKey(focus.getObjectId()))return focus;
  boolean blocked=plan.skipped.containsKey(focus.getObjectId());
  double direct=PositionUtil.getDistance(bot,focus);
  double best=Double.POSITIVE_INFINITY;
  boolean bestForced=false;
  Npc waypoint=blocked ? null : focus;
  for(var portal:portals(ship,plan,now)) {
   if(!alive(portal) || plan.skipped.containsKey(portal.getObjectId()))continue;
   if(!portalAllowedFrom(ship,portal.getNpcId(),bot.getY()))continue;
   if(CAPTAIN_PORTALS.contains(portal.getNpcId()) && !cabinTarget(ship,focus.getNpcId()))continue;
   var landing=destination(bot,ship,portal);
   if(landing==null)continue;
   double toPortal=PositionUtil.getDistance(bot,portal);
   double fromLanding=PositionUtil.getDistance(focus,landing.getX(),landing.getY(),landing.getZ());
   double travel=toPortal+fromLanding;
   boolean forced=preferCabinPortal(ship,focus.getNpcId(),bot.getY(),bot.getZ(),focus.getZ(),portal.getNpcId());
   if(forced) {
    if(!bestForced || travel<best || travel==best && waypoint!=null && portal.getObjectId()<waypoint.getObjectId()){waypoint=portal;best=travel;bestForced=true;}
   } else if(!bestForced && travel<best && portalImproves(direct,toPortal,fromLanding,blocked)){waypoint=portal;best=travel;}
  }
  return waypoint;
 }
 private static List<Npc> portals(Ship ship,Plan plan,long now) {
  if(ship==BARANATH)return List.of();
  TeamPlan team=plan.team;
  synchronized(team) {
   if(now>=team.portalsAt) {
    var ids=ship==CHANTRA ? CHANTRA_PORTALS : TERATH_PORTALS;
    team.portals=plan.key.instance().getNpcs(ids.stream().mapToInt(Integer::intValue).toArray());
    team.portalsAt=now+REFRESH_MS;
   }
   return team.portals;
  }
 }
 private static boolean canSelect(Player bot,Ship ship,Npc npc,boolean canFinish) {
  return alive(npc) && npc.getWorldMapInstance()==bot.getWorldMapInstance() && !portal(ship,npc.getNpcId())
   && !isFriendlyShield(bot,npc)
   && (npc.getNpcId()!=ship.captain() || canFinish) && !PlayerBotMarks.nativeCcMarked(bot,npc)
   && npc.getObjectTemplate().isClientVisible() && bot.isEnemy(npc);
 }
 private static Npc pick(Player bot,Ship ship,TeamPlan team,boolean canFinish,int deficit,int remaining) {
  Npc best=null,lateBest=null,fallbackMob=null;double top=0,lateTop=0,nearestMob=Double.POSITIVE_INFINITY;
  boolean late=PlayerBotDredgionTactics.late(remaining);
  float speed=late?Math.max(.1f,bot.getGameStats().getMovementSpeedFloat()):1;
  for(var npc:bot.getWorldMapInstance().getNpcs()) {
   int npcId=npc.getNpcId();
   if(isShieldGenerator(ship,npc))continue;
   if(team.skipped.containsKey(npc.getObjectId()))continue;
   int value=value(bot,ship,npc,canFinish);
   if(value<=0) {
    if(scoringMob(bot,ship,npc)) {
     double distance=PositionUtil.getDistance(bot,npc);
     if(distance<nearestMob || distance==nearestMob && fallbackMob!=null && npc.getObjectId()<fallbackMob.getObjectId()){nearestMob=distance;fallbackMob=npc;}
    }
    continue;
   }
   if(!canSelect(bot,ship,npc,canFinish))continue;
   double distance=PositionUtil.getDistance(bot,npc);
   double s=score(value,distance);
   if(distance<=RANGE && visibleHere(bot,npc))s*=3;
   if(s>top || s==top && best!=null && npc.getObjectId()<best.getObjectId()){top=s;best=npc;}
   if(late) {
    int points=npcId==ship.captain()?CAPTAIN_POINTS:ship==BARANATH && npcId==BARANATH_KALANADI?42:ship.points().getOrDefault(npcId,0);
    double lateValue=PlayerBotDredgionTactics.lateScore(points,lateEstimateSeconds(distance,speed),deficit,remaining);
    if(lateValue>lateTop || lateValue==lateTop && lateBest!=null && npc.getObjectId()<lateBest.getObjectId()){
     lateTop=lateValue;lateBest=npc;
    }
   }
  }
  return lateBest!=null?lateBest:best!=null?best:fallbackMob;
 }
 private record ReadyParty(int count,boolean tank,boolean healer) {}
 private static ReadyParty readyParty(Player bot,TemporaryPlayerTeam<?> party) {
  if(party==null)return new ReadyParty(0,false,false);
  int ready=0;
  boolean tank=false,healer=false;
  for(Player member:party.getOnlineMembers()) {
   if(!member.isSpawned() || member.isDead() || member.getWorldMapInstance()!=bot.getWorldMapInstance()
    || !ready(PlayerBotDefense.health(member),PlayerBotDefense.mana(member),false))continue;
   ready++;
   var role=PlayerBotService.getInstance().combatRole(member);
   tank|=role==PlayerBotRules.Role.TANK;
   healer|=role==PlayerBotRules.Role.HEALER;
  }
  return new ReadyParty(ready,tank,healer);
 }
 static boolean openingLockReady(int readyCount,int expectedTeamSize,int remainingMs) {
  return readyCount>=Math.min(4,Math.max(1,expectedTeamSize))
   || remainingMs<=DredgionInstanceScore.MATCH_MS-OPENING_GRACE_MS;
 }
 private static Npc available(Player bot,Ship ship,TeamPlan team,int npcId,boolean canFinish) {
  if(npcId==0)return null;
  Npc npc=bot.getWorldMapInstance().getNpc(npcId);
  return canSelect(bot,ship,npc,canFinish) && !team.skipped.containsKey(npc.getObjectId())?npc:null;
 }
 private static Npc availableShieldGenerator(Player bot,Ship ship,TeamPlan team,boolean east,boolean canFinish) {
  int npcId=ship.lane(east).shieldGenerator();
  if(npcId==0)return null;
  int wantedLane=east?1:0;
  for(Npc npc:bot.getWorldMapInstance().getNpcs(npcId)) {
   if(shieldGeneratorLane(ship,npc.getNpcId(),npc.getX())==wantedLane
    && canSelect(bot,ship,npc,canFinish) && !team.skipped.containsKey(npc.getObjectId()))return npc;
  }
  return null;
 }
 private static Npc openingTarget(Player bot,Ship ship,TeamPlan team,TemporaryPlayerTeam<?> party,
                                  DredgionInstanceScore match,int remaining,boolean canFinish) {
  if(match==null || remaining<DredgionInstanceScore.MATCH_MS-OPENING_WINDOW_MS)return null;
  if(team.openingGenerator!=null && !alive(team.openingGenerator)) {
   team.openingGenerator=null;
   return available(bot,ship,team,ship.gravity(),canFinish);
  }
  if(team.openingChosen || match.isOpeningChosen(bot.getRace()))return null;
  boolean east=match.starboard(bot.getRace());
  Npc armory=available(bot,ship,team,ship.lane(east).armory(),canFinish);
  Npc gravity=available(bot,ship,team,ship.gravity(),canFinish);
  Npc generator=availableShieldGenerator(bot,ship,team,!east,canFinish);
  var ready=readyParty(bot,party);
  int expected=party==null?Math.max(1,team.members.size()):(int)party.getOnlineMembers().stream()
   .filter(m->m.isSpawned() && m.getWorldMapInstance()==bot.getWorldMapInstance()).count();
  // Don't permanently lock CLEAR_LANE on tick 1 before teammates finish loading/buffing.
  if(!openingLockReady(ready.count(),expected,remaining))return armory;
  team.openingChosen=true;
  match.markOpeningChosen(bot.getRace());
  var opening=PlayerBotDredgionTactics.opening(match.openingDraw(bot.getRace()),gravity!=null && ready.count()>=3,
   generator!=null && ready.count()>=4 && ready.tank() && ready.healer());
  return switch(opening) {
   case CLEAR_LANE -> {
    if(armory!=null)ARMORY_OPENINGS.incrementAndGet();
    yield armory;
   }
   case RUSH_GRAVITY -> {
    if(gravity!=null)GRAVITY_OPENINGS.incrementAndGet();
    yield gravity;
   }
   case BLOCK_OPPONENT -> {
    team.openingGenerator=generator;
    SHIELD_OPENINGS.incrementAndGet();
    yield generator;
   }
  };
 }
 private static int deficit(Player bot,DredgionInstanceScore match) {
  if(match==null)return 0;
  Race own=bot.getRace();
  synchronized(match) {
   return match.getPointsByRace(own==Race.ELYOS?Race.ASMODIANS:Race.ELYOS)-match.getPointsByRace(own);
  }
 }
 private static boolean attacking(Player bot,Npc npc,long now) {
  return npc!=null && npc.getAggroList().stream().anyMatch(hit->hit.getDamage()>0
   && now-hit.getLastInteractionTime()<=CONTEST_OBSERVATION_MS && hit.getAttacker().getMaster() instanceof Player ally
   && ally.getRace()==bot.getRace());
 }
 static boolean contestTeamPresent(int presentAllies,int totalReadyTeam) {
  return presentAllies>=Math.min(3,Math.max(2,(totalReadyTeam+1)/2));
 }
 private record ContestStatus(boolean teamOutnumbered,boolean scoutOutnumbered) {}
 private static ContestStatus contestStatus(Player bot,Ship ship,TemporaryPlayerTeam<?> party,Npc npc,long now) {
  if(bot.getController().isInCombat() || !alive(npc) || !surkana(ship,npc.getNpcId()) || !visibleHere(bot,npc))
   return new ContestStatus(false,false);
  long opponents=npc.getAggroList().stream()
   .filter(hit->hit.getDamage()>0 && now-hit.getLastInteractionTime()<=CONTEST_OBSERVATION_MS)
   .map(hit->hit.getAttacker().getMaster())
   .filter(actor->actor instanceof Player opponent && opponent.getRace()!=bot.getRace() && opponent.isSpawned() && !opponent.isDead()
    && opponent.getWorldMapInstance()==bot.getWorldMapInstance() && PlayerBotTargetEligibility.visible(bot,opponent)
    && GeoService.getInstance().canSee(bot,opponent))
   .distinct().count();
  if(opponents==0)return new ContestStatus(false,false);
  var allies=party==null?List.of(bot):party.getOnlineMembers();
  int totalReady=0,present=0;
  for(Player ally:allies) {
   if(!ally.isSpawned() || ally.isDead() || ally.getWorldMapInstance()!=bot.getWorldMapInstance()
    || !ready(PlayerBotDefense.health(ally),PlayerBotDefense.mana(ally),false))continue;
   totalReady++;
   if(PositionUtil.isInRange(ally,npc,35))present++;
  }
  if(opponents<=present)return new ContestStatus(false,false);
  boolean teamPresent=contestTeamPresent(present,totalReady);
  return new ContestStatus(teamPresent,!teamPresent);
 }
 static Npc selectFocus(Npc guard,Npc bulkheadForObjective,Npc bulkheadForGuard) {
  if(bulkheadForObjective!=null)return bulkheadForObjective;
  if(bulkheadForGuard!=null)return bulkheadForGuard;
  return guard;
 }
 static boolean isBossGuard(int maxHp,int hpGauge) {
  return maxHp>=ROOM_GUARD_MAX_HP || hpGauge>=ROOM_GUARD_MAX_HP_GAUGE;
 }
 static boolean shouldSkipRoomGuardForSquad(int readyTeammatesNear,boolean teammateInCombatNear) {
  return readyTeammatesNear>=ROOM_GUARD_SQUAD_READY || teammateInCombatNear;
 }
 private static Npc roomGuard(Player bot,Ship ship,TeamPlan team,Npc objective,Npc previousGuard) {
  // SurkanaAI calls all nearby NPCs on attack. Clear ordinary guards when alone/small group,
  // but burst the 50-HP Surkana first once a squad arrives, combat starts nearby, or the guard is Hero/boss-grade.
  if(!surkana(ship,objective.getNpcId()) || objective.getAggroList().stream().findAny().isPresent())return null;
  var party=bot.getCurrentTeam();
  var allies=party==null?List.of(bot):party.getOnlineMembers();
  int readyNear=0;
  boolean inCombatNear=false;
  for(Player member:allies) {
   if(!member.isSpawned() || member.isDead() || member.getWorldMapInstance()!=objective.getWorldMapInstance()
    || !PositionUtil.isInRange(member,objective,ROOM_GUARD_SQUAD_RANGE) || Math.abs(member.getZ()-objective.getZ())>FLOOR_GAP)continue;
   if(ready(member))readyNear++;
   if(member.getController().isInCombat())inCombatNear=true;
  }
  if(shouldSkipRoomGuardForSquad(readyNear,inCombatNear))return null;
  if(guardEligible(bot,ship,team,objective,previousGuard))return previousGuard;
  var nearby=new ArrayList<Npc>();
  objective.getKnownList().forEachNpc(nearby::add);
  return nearby.stream().filter(npc->guardEligible(bot,ship,team,objective,npc))
   .min(Comparator.comparingDouble((Npc npc)->PositionUtil.getDistance(objective,npc)).thenComparingInt(Npc::getObjectId)).orElse(null);
 }
 private static boolean guardEligible(Player bot,Ship ship,TeamPlan team,Npc objective,Npc npc) {
  if(npc==null || npc==objective || npc.getNpcId()==ship.captain() || team.skipped.containsKey(npc.getObjectId()))return false;
  int maxHp=npc.getLifeStats()==null?0:npc.getLifeStats().getMaxHp();
  int hpGauge=npc.getObjectTemplate()==null?0:npc.getObjectTemplate().getHpGauge();
  if(isBossGuard(maxHp,hpGauge))return false;
  return alive(npc) && PositionUtil.isInRange(objective,npc,GUARD_RADIUS) && Math.abs(objective.getZ()-npc.getZ())<=FLOOR_GAP
   && (npc.getType(bot)==CreatureType.AGGRESSIVE || npc.getRace()==Race.DRAKAN) && !PlayerBotMarks.controlled(npc) && canSelect(bot,ship,npc,false)
   && GeoService.getInstance().canSee(npc,objective);
 }
 private static Npc nearestCabinDoor(Player bot,Ship ship,TeamPlan team,Npc current) {
  if(ship!=BARANATH || current==null || current.getNpcId()!=BARANATH_CABIN_DOOR)return current;
  Npc best=null;double nearest=Double.POSITIVE_INFINITY;
  for(Npc npc:bot.getWorldMapInstance().getNpcs(BARANATH_CABIN_DOOR)) {
   if(team!=null && team.skipped.containsKey(npc.getObjectId()))continue;
   if(!canSelect(bot,ship,npc,false))continue;
   double d=PositionUtil.getDistance(bot,npc);
   if(d<nearest || d==nearest && best!=null && npc.getObjectId()<best.getObjectId()){nearest=d;best=npc;}
  }
  return best!=null ? best : current;
 }
 /** Establish or refresh one shared assignment. Unchanged objectives never rescan the ship. */
 static void prepare(Player bot,long now) {
  if(!enabled() || !aboard(bot) || !started(bot) || bot.isDead()){forget(bot.getObjectId());return;}
  var party=bot.getCurrentTeam();
  var key=new TeamKey(bot.getWorldMapInstance(),bot.getRace());
  var plan=PLANS.get(bot.getObjectId());
  if(plan==null || !plan.key.equals(key))plan=attach(bot.getObjectId(),key);
  TeamPlan team=plan.team;
  if(bot.isSpawned())team.members.add(bot.getObjectId());
  Ship ship=ship(bot.getWorldId());
  if(!refreshDue(bot,ship,team,now))return;
  Npc announce=null;
  synchronized(team) {
   if(!refreshDue(bot,ship,team,now))return;
   team.refreshAt=now+REFRESH_MS;
   team.skipped.values().removeIf(until->now>=until);
   var previous=team.assignment;
   Npc objective=previous==null ? null : previous.objective();
   boolean canFinish=captainWins(bot,ship);
   var match=bot.getWorldMapInstance().getInstanceHandler().getInstanceScore() instanceof DredgionInstanceScore nativeScore?nativeScore:null;
   int remaining=match==null?0:match.timeRemaining(now);
   boolean closing=PlayerBotDredgionTactics.late(remaining);
   int deficit=deficit(bot,match);
   boolean engaged=attacking(bot,objective,now);
   boolean reconsider=closing && (!team.closing || team.deficit!=deficit) && !engaged;
   team.closing=closing;
   team.deficit=deficit;
   Npc human=PlayerBotDredgionParty.humanObjective(bot,npc->!team.skipped.containsKey(npc.getObjectId())
    && canSelect(bot,ship,npc,canFinish || PlayerBotDredgionParty.humanAttacking(bot,npc)));
   Npc next=human;
   if(human!=null) {
    team.openingChosen=true;
    if(match!=null)match.markOpeningChosen(bot.getRace());
    team.openingGenerator=null;
    team.bypassUntil=0;
   } else if(!engaged) {
    var contest=contestStatus(bot,ship,party,objective,now);
    if(contest.teamOutnumbered()) {
     team.skipped.put(objective.getObjectId(),now+UNREACHABLE_MS);
     team.bypassUntil=now+CONTEST_OBSERVATION_MS;
     CONTEST_ROTATIONS.incrementAndGet();
    } else if(contest.scoutOutnumbered()) {
     plan.scoutHoldUntil=now+4000;
    }
   }
   if(next==null && !reconsider && objective!=null && !team.skipped.containsKey(objective.getObjectId())
    && canSelect(bot,ship,objective,canFinish) && value(bot,ship,objective,canFinish)>0)next=objective;
   if(next==null)next=openingTarget(bot,ship,team,party,match,remaining,canFinish);
   if(next==null)next=pick(bot,ship,team,canFinish,deficit,remaining);
   if(next!=null && next.getNpcId()==ship.captain() && !(human!=null && PlayerBotDredgionParty.humanAttacking(bot,next))) {
    Npc cabinSurkana=available(bot,ship,team,ship.cabinSurkana(),canFinish);
    if(captainPrerequisite(ship,next.getNpcId(),cabinSurkana!=null))next=cabinSurkana;
   }
   if(next!=null && next.getNpcId()==BARANATH_CABIN_DOOR)next=nearestCabinDoor(bot,ship,team,next);
   if(objective!=next) {
    if(objective!=null && objective.isDead()) {
     if(surkana(ship,objective.getNpcId()))SURKANAS.incrementAndGet();
     if(objective.getNpcId()==ship.captain())CAPTAINS.incrementAndGet();
    }
    team.blocked.clear();
    if(next!=null) {
     PICKS.incrementAndGet();
     if(human==null && party!=null) {
      team.called.values().removeIf(at->now-at>=CALL_MS);
      if(team.called.putIfAbsent(next.getObjectId(),now)==null)announce=next;
     }
    }
   }
   if(next==null){team.assignment=null;return;}
   Npc guard=roomGuard(bot,ship,team,next,objective==next && previous!=null ? previous.guard() : null);
   // Bypass intact 2,000-HP Gravity bulkheads via the open outer corridor unless a human is breaking them, HP < 100, or a shield seals that lane.
   Npc bulkheadForObjective=blockingBulkhead(bot,ship,team,next,false);
   if(sideBulkheadBypassable(bot,ship,next,bulkheadForObjective))bulkheadForObjective=null;
   Npc bulkheadForGuard=bulkheadForObjective==null && guard!=null ? blockingBulkhead(bot,ship,team,guard,false) : null;
   if(sideBulkheadBypassable(bot,ship,next,bulkheadForGuard))bulkheadForGuard=null;
   guard=selectFocus(guard,bulkheadForObjective,bulkheadForGuard);
   if(previous!=null && previous.guard()!=guard)team.blocked.clear();
   team.assignment=new Assignment(next,guard,human!=null);
  }
  if(announce!=null && party==bot.getCurrentTeam())callOut(bot,party,announce,ship);
 }
 private static boolean refreshDue(Player bot,Ship ship,TeamPlan team,long now) {
  if(now>=team.refreshAt)return true;
  var assigned=team.assignment;
  return assigned!=null && (!alive(assigned.objective()) || !alive(assigned.focus())
   || assigned.objective().getNpcId()==ship.captain() && !captainWins(bot,ship));
 }
 private static Plan attach(int bot,TeamKey key) {
  return PLANS.compute(bot,(id,current)->{
   if(current!=null && current.key.equals(key))return current;
   if(current!=null)detach(id,current);
   var team=TEAMS.compute(key,(k,value)->{
    TeamPlan active=value==null ? new TeamPlan() : value;
    active.members.add(id);
    return active;
   });
   return new Plan(key,team);
  });
 }
 private static void detach(int bot,Plan plan) {
  TEAMS.computeIfPresent(plan.key,(key,team)->{
   team.members.remove(bot);
   synchronized(team){team.blocked.remove(bot);}
   return team.members.isEmpty() ? null : team;
  });
 }
 private static void callOut(Player bot,TemporaryPlayerTeam<?> party,Npc npc,Ship ship) {
  var members=party.getOnlineMembers().stream().filter(member->!member.isPlayerBot()).toList();
  if(members.isEmpty())return;
  CALLS.incrementAndGet();
  int points=ship.points().getOrDefault(npc.getNpcId(),0);
  String what=npc.getNpcId()==ship.captain()?"the captain - let's finish this!":ship.openers().contains(npc.getNpcId())?npc.getName()+" to open the way!"
   :npc.getName()+(points>0?" ("+points+" points)!":"!");
  for(var member:members)PacketSendUtility.sendPacket(member,new SM_MESSAGE(bot,"Heading for "+what,ChatType.GROUP));
 }
 static boolean blockedQuorum(int blockedCount,int activeMembers) {
  return blockedCount>0 && blockedCount>=Math.max(1,Math.min(3,(activeMembers+1)/2));
 }
 static boolean cabinRallyHold(boolean inCabin,int readyNear,int waitingTeammates,boolean enemyNear,long regroupSince,long now) {
  if(!inCabin || enemyNear || readyNear>=3 || waitingTeammates<=0)return false;
  return regroupSince==0 || now-regroupSince<REGROUP_MAX_WAIT_MS;
 }
 private static boolean regroupStep(Player bot,Plan plan,PlayerBotNavigation navigation,long now) {
  var party=bot.getCurrentTeam();
  if(party==null || bot.getController().isInCombat()){plan.packHoldSince=0;return false;}
  // Never rally-stall when a human is actively guiding the team.
  if(PlayerBotDredgionParty.guide(bot)!=null){plan.packHoldSince=0;return false;}
  boolean inCabin=bot.getY()<=CABIN_INTERIOR_Y;
  var inst=bot.getWorldMapInstance();
  Npc obj=plan.team.assignment==null ? null : plan.team.assignment.objective();
  double botToObj=obj==null ? Double.NaN : PositionUtil.getDistance(bot,obj);
  int readyNear=0,waiting=0,outsideCount=0,behindCount=0;
  double cx=0,cy=0,cz=0;
  Player closestAhead=null,nearestHealer=null;double closestDist=Double.POSITIVE_INFINITY,nearestHealerDist=Double.POSITIVE_INFINITY;
  boolean nearestHealerBehind=false;
  for(Player member:party.getOnlineMembers()) {
   if(member==bot || member.getRace()!=bot.getRace() || member.getWorldMapInstance()!=inst)continue;
   if(member.isDead()){waiting++;continue;}
   if(!member.isSpawned())continue;
   double d=PositionUtil.getDistance(bot,member);
   if(member.getY()<=CABIN_INTERIOR_Y){waiting++;continue;}
   if(d<=20 && ready(member))readyNear++;
   if(member.getY()>START_CABIN_Y && ready(member) && d<closestDist){closestDist=d;closestAhead=member;}
   if(d<=PACK_NEAR_RADIUS) {
    outsideCount++;
    cx+=member.getX();cy+=member.getY();cz+=member.getZ();
    boolean behind=obj!=null ? PositionUtil.getDistance(member,obj)>botToObj+3.0 : member.getY()+3.0<bot.getY();
    if(behind)behindCount++;
    if(PlayerBotService.getInstance().combatRole(member)==PlayerBotRules.Role.HEALER && d<nearestHealerDist) {
     nearestHealerDist=d;nearestHealer=member;nearestHealerBehind=behind;
    }
   }
  }
  boolean enemyNear=false,packEnemyNear=false;
  for(Player p:inst.getPlayersInside()) {
   if(p==bot || !p.isSpawned() || p.isDead() || !bot.isEnemy(p))continue;
   if(PositionUtil.isInRange(bot,p,35)) {
    enemyNear=true;
    if(PositionUtil.isInRange(bot,p,20)){packEnemyNear=true;break;}
   }
  }
  TeamPlan team=plan.team;
  if(inCabin) {
   plan.packHoldSince=0;
   if(waiting==0 || readyNear>=3 || enemyNear) {
    team.regroupSince=0;
    return false;
   }
   long since=team.regroupSince;
   if(cabinRallyHold(true,readyNear,waiting,false,since,now)) {
    if(since==0)team.regroupSince=now;
    navigation.stop();
    return true;
   }
   // Keep regroupSince set while waiting > 0 so the 10s cap actually releases the squad
   // instead of resetting to 0 and restarting a fresh 10s hold on the next tick.
   return false;
  }
  if(waiting==0)team.regroupSince=0;
  if(now<plan.scoutHoldUntil && closestAhead!=null && closestDist>10 && closestDist<=120) {
   plan.packHoldSince=0;
   return navigation.approach(closestAhead,8);
  }
  double healerBehindDist=nearestHealer!=null && nearestHealerBehind ? nearestHealerDist : 0;
  double centroidBehindDist=0;
  if(outsideCount>0 && behindCount>0) {
   float mx=(float)(cx/outsideCount),my=(float)(cy/outsideCount),mz=(float)(cz/outsideCount);
   boolean aheadOfCentroid=obj!=null
    ? PositionUtil.getDistance(mx,my,mz,obj.getX(),obj.getY(),obj.getZ())>botToObj+3.0
    : my+3.0<bot.getY();
   if(aheadOfCentroid)centroidBehindDist=PositionUtil.getDistance(bot,mx,my,mz);
  }
  boolean alreadyHolding=plan.packHoldSince!=0;
  if(packHoldNeeded(false,false,packEnemyNear,false,healerBehindDist,centroidBehindDist,
   alreadyHolding,plan.packHoldSince,plan.packHoldCooldownUntil,now)) {
   if(!alreadyHolding)plan.packHoldSince=now;
   navigation.stop();
   return true;
  }
  if(alreadyHolding) {
   if(!packEnemyNear && now-plan.packHoldSince>=PACK_HOLD_MAX_MS)plan.packHoldCooldownUntil=now+PACK_HOLD_COOLDOWN_MS;
   plan.packHoldSince=0;
  }
  if(closestAhead!=null && closestDist>30 && closestDist<=120 && readyNear==0 && !enemyNear)
   return navigation.approach(closestAhead,10);
  return false;
 }
 /** Hold a progressing route. Native combat and portal interactions own the final action. */
 static boolean travel(PlayerBotSession session,PlayerBotNavigation navigation,long now) {
  Player bot=session.bot();int id=bot.getObjectId();
  if(!enabled() || !session.autonomous() || !aboard(bot) || !started(bot)){forget(id);return false;}
  prepare(bot,now);
  Plan plan=PLANS.get(id);
  if(plan==null)return false;
  Ship ship=ship(bot.getWorldId());
  // Confirm whether a clicked portal actually teleported the bot before skipping it.
  if(plan.portalPending!=null) {
   if(PositionUtil.getDistance(bot,plan.px,plan.py,plan.pz)>=20) {
    if(bot.getY()<=CABIN_INTERIOR_Y) {
     // Revived back inside the start cabin: clear portal skips instead of locking out captain portals.
     clearPortalSkips(plan,ship,now);
     plan.waypoint=null;
     plan.waypointRouteFails=0;
    } else {
     plan.skipped.put(plan.portalPending.getObjectId(),now+UNREACHABLE_MS);
     ARRIVALS.incrementAndGet();
    }
    plan.portalPending=null;
   } else if(now-plan.portalPendingAt>=PORTAL_CONFIRM_MS) {
    plan.skipped.put(plan.portalPending.getObjectId(),now+PORTAL_RETRY_SKIP_MS);
    plan.portalPending=null;
   }
  }
  if(shouldClearPortalSkipsOnRespawn(plan.lastObservedY,bot.getY())) {
   clearPortalSkips(plan,ship,now);
   plan.waypoint=null;
   plan.waypointRouteFails=0;
  }
  plan.lastObservedY=bot.getY();
  if(regroupStep(bot,plan,navigation,now))return true;
  var assigned=plan.team.assignment;
  Npc objective=assigned==null ? null : assigned.objective();
  if(objective!=plan.bypassObjective) {
   plan.bypassObjective=objective;
   plan.bypassStage=BYPASS_NONE;
   plan.bypassAborted=false;
   plan.bypassRouteFails=0;
  } else if(plan.bypassStage==BYPASS_DONE && bot.getY()<=CABIN_INTERIOR_Y) {
   // Reset after respawning back in the start cabin so the next run routes cleanly around intact bulkheads.
   plan.bypassStage=BYPASS_NONE;
   plan.bypassAborted=false;
   plan.bypassRouteFails=0;
  }
  Npc focus=assigned==null ? null : (objective!=null && cabinTarget(ship,objective.getNpcId())
   && (ship!=BARANATH && bot.getY()<CAPTAIN_CABIN_Y || Math.abs(bot.getZ()-objective.getZ())>FLOOR_GAP)
   ? objective : routingFocus(objective,assigned.guard(),PositionUtil.getDistance(bot,objective)));
  if(focus!=null && focus.getNpcId()==BARANATH_CABIN_DOOR)focus=nearestCabinDoor(bot,ship,plan.team,focus);
  if(focus!=plan.focus) {
   if(plan.waypoint!=null)navigation.stop();
   plan.focus=focus;
   plan.waypoint=null;
   plan.waypointRouteFails=0;
   plan.tryRouteAt=now;
  }
  if(focus==null)return false;
  if(plan.waypoint!=null && !alive(plan.waypoint)) {
   navigation.stop();
   plan.waypoint=null;
   plan.waypointRouteFails=0;
  }
  // Prefer an active midship teleporter over the 600 m outer-corridor walk when one has spawned.
  Npc portalWp=waypoint(bot,ship,plan,focus,now);
  boolean hasPortal=portalWp!=null && portalWp!=focus && portal(ship,portalWp.getNpcId());
  if(hasPortal && plan.waypoint!=null && plan.waypoint==focus) {
   navigation.stop();
   plan.waypoint=portalWp;
   plan.waypointRouteFails=0;
   plan.pickedAt=now;
   plan.progress(bot,now);
  }
  if(!hasPortal && !plan.bypassAborted && objective!=null && objective.getNpcId()==ship.gravity()) {
   Npc sideBh=outerSideBulkheadForGravity(bot,ship,objective);
   if(sideBh!=null && sideBulkheadBypassable(bot,ship,objective,sideBh)) {
    int nextStage=nextGravityBypassStage(plan.bypassStage,bot.getX(),bot.getY(),bot.getZ());
    if(nextStage!=BYPASS_DONE) {
     if(nextStage!=plan.bypassStage) {
      plan.bypassStage=nextStage;
      plan.bypassRouteFails=0;
      plan.waypoint=null;
      plan.waypointRouteFails=0;
      plan.pickedAt=now;
      plan.progress(bot,now);
     }
     if(now-plan.lastTravel>REFRESH_MS){plan.pickedAt=now;plan.progress(bot,now);}
     plan.lastTravel=now;
     if(PositionUtil.getDistance(bot,plan.x,plan.y,plan.z)>=1.25)plan.progress(bot,now);
     var bp=gravityBypassWaypoint(nextStage,bot.getX()<MIDLINE_X);
     if(bp!=null) {
      boolean moved=navigation.move(bp.x(),bp.y(),bp.z());
      boolean routeFailed=!moved && navigation.routeFailed();
      if(routeFailed)plan.bypassRouteFails++;
      else if(moved)plan.bypassRouteFails=0;
      if(shouldAbortBypass(bot.getY(),now-plan.progressAt>=STALL_MS,now-plan.pickedAt>=MAX_TRIP_MS,routeFailed,plan.bypassRouteFails)) {
       navigation.stop();
       plan.bypassAborted=true;
       plan.bypassStage=BYPASS_NONE;
       plan.bypassRouteFails=0;
      } else {
       return true;
      }
     }
    } else {
     plan.bypassStage=BYPASS_DONE;
     plan.bypassRouteFails=0;
    }
   }
  }
  if(plan.waypoint==null) {
   if(now<plan.tryRouteAt)return false;
   plan.tryRouteAt=now+REFRESH_MS;
   plan.skipped.values().removeIf(until->now>=until);
   Npc bulkhead=blockingBulkhead(bot,ship,plan.team,focus,false);
   if(!plan.bypassAborted && sideBulkheadBypassable(bot,ship,objective,bulkhead))bulkhead=null;
   plan.waypoint=bulkhead!=null && !plan.skipped.containsKey(bulkhead.getObjectId())
    ? bulkhead : portalWp;
   plan.waypointRouteFails=0;
   if(plan.waypoint==null){blocked(bot,plan,assigned,now);return false;}
   synchronized(plan.team){plan.team.blocked.remove(id);}
   plan.pickedAt=now;
   plan.bulkheadCheckAt=now+REFRESH_MS;
   plan.progress(bot,now);
  }
  if(now>=plan.bulkheadCheckAt && !isBlockingBarrier(plan.waypoint.getNpcId())) {
   plan.bulkheadCheckAt=now+REFRESH_MS;
   Npc bulkhead=blockingBulkhead(bot,ship,plan.team,focus,false);
   if(!plan.bypassAborted && sideBulkheadBypassable(bot,ship,objective,bulkhead))bulkhead=null;
   if(bulkhead!=null && !plan.skipped.containsKey(bulkhead.getObjectId())) {
    navigation.stop();
    plan.waypoint=bulkhead;
    plan.waypointRouteFails=0;
    plan.pickedAt=now;
    plan.progress(bot,now);
   }
  }
  if(now-plan.lastTravel>REFRESH_MS){plan.pickedAt=now;plan.progress(bot,now);}
  plan.lastTravel=now;
  if(PositionUtil.getDistance(bot,plan.x,plan.y,plan.z)>=1.25)plan.progress(bot,now);
  Npc npc=plan.waypoint;
  boolean use=npc!=focus && portal(ship,npc.getNpcId());
  if(use && canUsePortal(bot,npc)) {
   navigation.stop();
   plan.portalPending=npc;plan.portalPendingAt=now;
   plan.px=bot.getX();plan.py=bot.getY();plan.pz=bot.getZ();
   plan.waypoint=null;
   plan.waypointRouteFails=0;
   npc.getController().onDialogRequest(bot);
   return true;
  }
  boolean farWalk=!use && PositionUtil.getDistance(bot,npc)>RANGE;
  boolean moved=farWalk ? navigation.move(npc.getX(),npc.getY(),npc.getZ()) : navigation.approach(npc,use?portalApproachRange(npc):3);
  boolean routeFailed=!moved && navigation.routeFailed();
  if(routeFailed)plan.waypointRouteFails++;
  else if(moved)plan.waypointRouteFails=0;
  if(!farWalk && arrivedWithoutCombat(use,npc==focus,moved,routeFailed,PositionUtil.isInRange(bot,npc,3,false),GeoService.getInstance().canSee(bot,npc)))
   return false;
  if(shouldSkipWaypoint(bot.getY(),now-plan.progressAt>=STALL_MS,now-plan.pickedAt>=MAX_TRIP_MS,routeFailed,plan.waypointRouteFails)) {
   navigation.stop();
   Npc nearBulkhead=blockingBulkhead(bot,ship,plan.team,focus,true);
   if(nearBulkhead!=null && nearBulkhead!=npc && !plan.skipped.containsKey(nearBulkhead.getObjectId())) {
    plan.waypoint=nearBulkhead;plan.waypointRouteFails=0;plan.pickedAt=now;plan.progress(bot,now);
    return navigation.approach(nearBulkhead,3);
   }
   plan.skipped.put(npc.getObjectId(),now+UNREACHABLE_MS);
   plan.waypoint=null;
   plan.waypointRouteFails=0;
   blocked(bot,plan,assigned,now);
   UNREACHABLE.incrementAndGet();
   return false;
  }
  return true;
 }
 /** Never stand idle when travel() returns false: clear a nearby bulkhead/mob, pick another objective, or seek enemy players. */
 static boolean fallbackStep(PlayerBotSession session,PlayerBotNavigation navigation,long now) {
  Player bot=session.bot();
  if(!enabled() || !session.autonomous() || !aboard(bot) || !started(bot) || !ready(bot))return false;
  Ship ship=ship(bot.getWorldId());
  Plan plan=PLANS.get(bot.getObjectId());
  var team=plan==null?null:plan.team;
  Npc best=null;double nearest=Double.POSITIVE_INFINITY;
  for(Npc npc:bot.getWorldMapInstance().getNpcs()) {
   if(plan!=null && plan.skipped.containsKey(npc.getObjectId()) || team!=null && team.skipped.containsKey(npc.getObjectId()))continue;
   if(!alive(npc) || !canSelect(bot,ship,npc,captainWins(bot,ship)))continue;
   boolean valid=isBulkhead(npc.getNpcId()) && PositionUtil.isInRange(bot,npc,24)
    || scoringMob(bot,ship,npc) && !isolatedForOptionalMob(bot) && PositionUtil.isInRange(bot,npc,60)
    || value(bot,ship,npc,captainWins(bot,ship))>0;
   if(!valid)continue;
   double d=PositionUtil.getDistance(bot,npc);
   if(d<nearest || d==nearest && best!=null && npc.getObjectId()<best.getObjectId()){nearest=d;best=npc;}
  }
  if(best!=null)return navigation.approach(best,3);
  Player enemy=null;double enemyDist=Double.POSITIVE_INFINITY;
  for(Player p:bot.getWorldMapInstance().getPlayersInside()) {
   if(p==bot || !p.isSpawned() || p.isDead() || !bot.isEnemy(p))continue;
   double d=PositionUtil.getDistance(bot,p);
   if(d<enemyDist){enemyDist=d;enemy=p;}
  }
  return enemy!=null && navigation.approach(enemy,15);
 }
 private static void blocked(Player bot,Plan plan,Assignment assigned,long now) {
  TeamPlan team=plan.team;
  var inst=bot.getWorldMapInstance();
  synchronized(team) {
   if(team.assignment!=assigned)return;
   team.blocked.put(bot.getObjectId(),assigned.focus());
   int active=0,blockedCount=0;
   for(Integer memberId:List.copyOf(team.members)) {
    Player member=inst.getPlayersInside().stream()
     .filter(m->m.getObjectId()==memberId && m.getRace()==bot.getRace()).findFirst().orElse(null);
    if(member==null || !member.isSpawned() || member.isDead() || member.getWorldMapInstance()!=inst) {
     team.members.remove(memberId);team.blocked.remove(memberId);continue;
    }
    active++;
    if(team.blocked.get(memberId)==assigned.focus())blockedCount++;
   }
   if(blockedQuorum(blockedCount,active)) {
    team.skipped.put(assigned.focus().getObjectId(),now+UNREACHABLE_MS);
    team.blocked.clear();
    team.refreshAt=now;
   }
  }
 }
 static void forget(int bot){PLANS.computeIfPresent(bot,(id,plan)->{detach(id,plan);return null;});}
 static String stats(){return "enabled="+enabled()+", objective targets="+TARGETED.get()+", picks="+PICKS.get()+" arrived="+ARRIVALS.get()+" unreachable="+UNREACHABLE.get()
  +", call-outs="+CALLS.get()+", Surkanas down="+SURKANAS.get()+", captains down="+CAPTAINS.get()
  +", armory openings="+ARMORY_OPENINGS.get()+", gravity openings="+GRAVITY_OPENINGS.get()+", shield openings="+SHIELD_OPENINGS.get()
  +", contested rooms bypassed="+CONTEST_ROTATIONS.get();}
 private PlayerBotDredgion(){}
}
