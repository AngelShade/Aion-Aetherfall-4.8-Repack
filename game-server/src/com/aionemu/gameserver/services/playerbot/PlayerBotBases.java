package com.aionemu.gameserver.services.playerbot;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import com.aionemu.gameserver.configs.main.PlayerBotConfig;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.model.base.BaseOccupier;
import com.aionemu.gameserver.model.base.BaseType;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.templates.spawns.basespawns.BaseSpawnTemplate;
import com.aionemu.gameserver.services.BaseService;
import com.aionemu.gameserver.services.SiegeService;
import com.aionemu.gameserver.utils.PositionUtil;

/**
 * PvP-5 bases, a hook of its own (pvp.bases.enable): PVP-leaning world bots fight the NPCs of an enemy-held base
 * within reach (killing its boss captures it natively) and rally in small squads to the nearest base their faction
 * does not hold. Ordinary bots never pick a fight with base guards. Non-combat base flags/springs are never targeted.
 */
final class PlayerBotBases {
 static final float RANGE=45,ARRIVED=45,TRAVEL_LIMIT=1500;
 static final long RETRY_MS=60000,GIVE_UP_MS=240000;
 static final AtomicLong TARGETED=new AtomicLong(),TRIPS_STARTED=new AtomicLong(),ARRIVALS=new AtomicLong(),SQUAD_JOINS=new AtomicLong();
 private record Trip(int base,float x,float y,float z,long started) {}
 private record SquadPush(int base,int worldId,float x,float y,float z,long expiresAt,Set<Integer> members) {}
 private static final Set<Integer> SEEN=ConcurrentHashMap.newKeySet();
 private static final Map<Integer,List<float[]>> SPOTS=new ConcurrentHashMap<>();
 private static final Map<Integer,Trip> TRIPS=new ConcurrentHashMap<>();
 private static final Map<Integer,Long> REST=new ConcurrentHashMap<>();
 private static final Map<Integer,SquadPush> SQUADS=new ConcurrentHashMap<>();

 static boolean enabled(){return PlayerBotConfig.PVP_ENABLED && PlayerBotConfig.PVP_BASES;}
 static boolean objective(boolean enabled,boolean pvpLeaning,boolean baseNpc,boolean active,boolean enemy,boolean alive,boolean inReach) {
  return enabled && pvpLeaning && baseNpc && active && enemy && alive && inReach;
 }
 /** Held by anyone but the bot's own faction (the other faction, Balaur or a neutral occupier). */
 static boolean contested(BaseOccupier holder,BaseOccupier own){return holder!=own;}
 static boolean squadHasRoom(int current,int maxSquad){return maxSquad>0 && current<maxSquad;}
 /** Protect Panesterra camps/bases from accidental out-of-siege elimination while keeping regular/stained/siege bases active. */
 static boolean baseTypeAllowed(BaseType type,BaseOccupier occupier,boolean belusSiegeActive) {
  if(type==null)return false;
  return switch(type) {
   case CASUAL,STAINED,SIEGE -> true;
   case PANESTERRA,PANESTERRA_ARTIFACT,PANESTERRA_FACTION_CAMP -> belusSiegeActive && occupier!=BaseOccupier.PEACE;
  };
 }
 static boolean mechanicEnemy(Player bot,Npc npc,List<Player> party) {
  if(!enabled() || !(npc.getSpawn() instanceof BaseSpawnTemplate base) || !PlayerBotSiegeTargets.attackable(npc))return false;
  var loc=BaseService.getInstance().getBaseLocation(base.getId());
  if(loc!=null && !baseTypeAllowed(loc.getType(),loc.getOccupier(),SiegeService.getInstance().isSiegeInProgress(10111)))return false;
  boolean yes=objective(true,PlayerBotLeanings.pvp(bot),true,BaseService.getInstance().isActive(base.getId()),bot.isEnemy(npc),!npc.isDead(),
   npc.getWorldId()==bot.getWorldId() && npc.getInstanceId()==bot.getInstanceId() && PositionUtil.isInRange(bot,npc,RANGE) && PlayerBotTargetEligibility.visible(bot,npc));
  if(yes && SEEN.add(npc.getObjectId())){TARGETED.incrementAndGet();if(SEEN.size()>20000)SEEN.clear();}
  return yes;
 }
 static List<float[]> spots(int base) {
  return SPOTS.computeIfAbsent(base,id->{
   var points=new ArrayList<float[]>();
   for(var group:DataManager.SPAWNS_DATA.getBaseSpawnsByLocId(id))for(var s:group.getSpawnTemplates())if(!s.isAerialSpawn())points.add(new float[]{s.getX(),s.getY(),s.getZ()});
   return List.copyOf(points);
  });
 }
 static float[] nearest(List<float[]> spots,float x,float y,float z,float limit) {
  float[] best=null;double closest=limit;
  for(var p:spots){double d=Math.sqrt(Math.pow(p[0]-x,2)+Math.pow(p[1]-y,2)+Math.pow(p[2]-z,2));if(d<=closest){closest=d;best=p;}}
  return best;
 }
 static long restMs(){return Math.max(1,PlayerBotConfig.PVP_BASE_TRIP_MINUTES)*60000L;}
 static boolean onContestedBaseMap(Player bot) {
  if(!enabled() || bot==null || !PlayerBotLeanings.pvp(bot) || bot.isInInstance())return false;
  var own=BaseOccupier.findBy(bot.getRace());
  boolean belusSiege=SiegeService.getInstance().isSiegeInProgress(10111);
  for(var loc:BaseService.getInstance().getBaseLocations()) {
   if(loc.getWorldId()==bot.getWorldId() && BaseService.getInstance().isActive(loc.getId()) && contested(loc.getOccupier(),own)
    && baseTypeAllowed(loc.getType(),loc.getOccupier(),belusSiege))return true;
  }
  return false;
 }
 /** Now and then (pvp.bases.trip_minutes per bot) a PVP-leaning bot walks to the nearest base its faction does not hold. */
 static boolean travel(PlayerBotSession session,PlayerBotNavigation navigation,long now) {
  Player bot=session.bot();int id=bot.getObjectId();
  if(!enabled() || !session.autonomous() || !PlayerBotLeanings.pvp(bot) || session.riftInProgress() || PlayerBotSieges.activeParticipant(bot)){TRIPS.remove(id);return false;}
  if(bot.isInInstance() || bot.getCurrentTeam()!=null || !PlayerBotWorldActivity.occupied(bot)){TRIPS.remove(id);return false;}
  var trip=TRIPS.get(id);
  if(trip!=null && now-trip.started()>GIVE_UP_MS){leaveSquad(id,trip.base());TRIPS.remove(id);navigation.stop();return false;}
  if(trip==null) {
   SQUADS.entrySet().removeIf(e->now>=e.getValue().expiresAt() || !BaseService.getInstance().isActive(e.getKey()));
   if(now<REST.getOrDefault(id,0L))return false;
   var own=BaseOccupier.findBy(bot.getRace());
   boolean belusSiege=SiegeService.getInstance().isSiegeInProgress(10111);
   // Join an active friendly squad push on the same map first so PvP bots converge instead of trickling solo.
   int squadCap=Math.max(1,PlayerBotConfig.PVP_BASE_SQUAD_SIZE);
   SquadPush join=null;double joinDist=TRAVEL_LIMIT;
   for(var sq:SQUADS.values()) {
    if(sq.worldId()!=bot.getWorldId() || !squadHasRoom(sq.members().size(),squadCap))continue;
    var loc=BaseService.getInstance().getBaseLocation(sq.base());
    if(loc==null || !BaseService.getInstance().isActive(loc.getId()) || !contested(loc.getOccupier(),own)
     || !baseTypeAllowed(loc.getType(),loc.getOccupier(),belusSiege))continue;
    double d=PositionUtil.getDistance(bot,sq.x(),sq.y(),sq.z());
    if(d<joinDist){joinDist=d;join=sq;}
   }
   if(join!=null) {
    join.members().add(id);
    trip=new Trip(join.base(),join.x(),join.y(),join.z(),now);
    SQUAD_JOINS.incrementAndGet();
   } else {
    float[] best=null;int bestBase=0;double closest=Double.MAX_VALUE;boolean bestHold=false;
    for(var loc:BaseService.getInstance().getBaseLocations()) {
     if(loc.getWorldId()!=bot.getWorldId() || !BaseService.getInstance().isActive(loc.getId()) || !contested(loc.getOccupier(),own)
      || !baseTypeAllowed(loc.getType(),loc.getOccupier(),belusSiege))continue;
     var existing=SQUADS.get(loc.getId());
     if(existing!=null && now<existing.expiresAt() && !squadHasRoom(existing.members().size(),squadCap))continue;
     var spot=nearest(spots(loc.getId()),bot.getX(),bot.getY(),bot.getZ(),TRAVEL_LIMIT);
     if(spot==null)continue;
     boolean hold=com.aionemu.gameserver.services.siege.DynamicFortressSiegeService.getInstance().isActiveHoldBase(loc.getId());
     double d=PositionUtil.getDistance(bot,spot[0],spot[1],spot[2]);
     if(best==null || (hold && !bestHold) || (hold==bestHold && d<closest)){closest=d;best=spot;bestBase=loc.getId();bestHold=hold;}
    }
    if(best==null){REST.put(id,now+RETRY_MS);return false;}
    trip=new Trip(bestBase,best[0],best[1],best[2],now);
    var members=ConcurrentHashMap.<Integer>newKeySet();members.add(id);
    var created=new SquadPush(bestBase,bot.getWorldId(),best[0],best[1],best[2],now+GIVE_UP_MS,members);
    var prior=SQUADS.putIfAbsent(bestBase,created);
    if(prior!=null) {
     if(now>=prior.expiresAt())SQUADS.replace(bestBase,prior,created);
     else if(squadHasRoom(prior.members().size(),squadCap)){prior.members().add(id);trip=new Trip(prior.base(),prior.x(),prior.y(),prior.z(),now);SQUAD_JOINS.incrementAndGet();}
    }
   }
   REST.put(id,now+restMs());
   TRIPS.put(id,trip);TRIPS_STARTED.incrementAndGet();
   PlayerBotWorldActivities.close(bot);PlayerBotQuestRoutes.close(bot);
  }
  if(PositionUtil.getDistance(bot,trip.x(),trip.y(),trip.z())<=ARRIVED){leaveSquad(id,trip.base());TRIPS.remove(id);ARRIVALS.incrementAndGet();return false;}
  if(!navigation.move(trip.x(),trip.y(),trip.z()) && navigation.routeFailed()){leaveSquad(id,trip.base());TRIPS.remove(id);return false;}
  return true;
 }
 private static void leaveSquad(int botId,int baseId) {
  var sq=SQUADS.get(baseId);
  if(sq!=null){sq.members().remove(botId);if(sq.members().isEmpty())SQUADS.remove(baseId,sq);}
 }
 static boolean hasActiveTrip(int botId){return TRIPS.containsKey(botId);}
 static void forget(int bot){var t=TRIPS.remove(bot);if(t!=null)leaveSquad(bot,t.base());REST.remove(bot);}
 static String stats(){return "enabled="+enabled()+", base targets="+TARGETED.get()+", trips to enemy bases="+TRIPS_STARTED.get()+" arrived="+ARRIVALS.get()+" squadJoins="+SQUAD_JOINS.get()+" activeSquads="+SQUADS.size();}
 private PlayerBotBases(){}
}
