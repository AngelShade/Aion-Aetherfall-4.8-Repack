package com.aionemu.gameserver.services.playerbot;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import com.aionemu.gameserver.configs.main.PlayerBotConfig;
import com.aionemu.gameserver.controllers.RVController;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.model.Race;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.gameobjects.state.CreatureVisualState;
import com.aionemu.gameserver.services.SiegeService;
import com.aionemu.gameserver.services.rift.RiftManager;
import com.aionemu.gameserver.utils.PositionUtil;
import com.aionemu.gameserver.world.World;
import com.aionemu.gameserver.world.geo.GeoService;

/**
 * PvP-1, owner decision 8 Nov ("Shared maps and rifts"): enemies where a human can meet them.
 * Shared maps: up to pvp.shared_enemies_per_human enemy PVP bots near each human, arriving unseen at their own
 * faction's camps 300 m or more away, then walking in (PlayerBotPvpSeek). Rifts: up to pvp.rifts.invaders_per_rift
 * enemy PVP bots per open rift into a human's homeland, staged beside the rift on their own empty homeland and
 * crossing through the native rift. Only sleeping bots are invited, so no human sees them leave; each bot carries
 * out its invite in its own dormant turn, under its own lock, through the normal placement guards.
 */
final class PlayerBotPvpPresence {
 record Invite(int map,float x,float y,float z,Npc rift,int siegeId,long until) {
  boolean siege(){return siegeId>0;}
 }
 static final long PLAN_MS=5000,INVITE_MS=60000,REST_MS=20*60000L;
 static final float MIN_LANDING=300;
 private static final Map<Integer,Invite> INVITES=new ConcurrentHashMap<>();
 private static final Map<Integer,Long> REST=new ConcurrentHashMap<>();
 /** rift -> invaders staged; dropped once the rift despawns. */
 private static final Map<Npc,Integer> SENT=new ConcurrentHashMap<>();
 /** race:map -> whether that race has native camps there (camps are an immutable startup cache). */
 private static final Map<String,Boolean> SHARED=new ConcurrentHashMap<>();
 /** Candidates tried per human or rift each pass; bounds the planner's work on the maintenance thread. */
 static final int TRIES=32;
 private static volatile long nextPlan;

 static boolean enabled(){return PlayerBotConfig.PVP_ENABLED;}
 static Race enemy(Race race){return race==Race.ELYOS?Race.ASMODIANS:race==Race.ASMODIANS?Race.ELYOS:Race.NONE;}
 /** A shared map is one with no faction homeland where the enemy has native camps. */
 static boolean shared(int map,Race enemy){
  return PlayerBotTerritory.homeland(map)==Race.NONE
   && SHARED.computeIfAbsent(enemy+":"+map,k->PlayerBotWorldPlacement.locations().stream().anyMatch(p->p.map()==map && p.race()==enemy));
 }
 /** Nearest suitable camp of the bot's own faction on the map, at least MIN_LANDING and at most the seek distance from the human. */
 static PlayerBotWorldPlacement.Location landing(List<PlayerBotWorldPlacement.Location> camps,Race race,int level,int map,float hx,float hy,float hz) {
  PlayerBotWorldPlacement.Location best=null;double nearest=Double.MAX_VALUE;
  for(var p:camps) {
   if(p.map()!=map || p.city() || !PlayerBotWorldPlacement.suitable(p,race,level,Set.of()))continue;
   double d=Math.sqrt(Math.pow(p.x()-hx,2)+Math.pow(p.y()-hy,2)+Math.pow(p.z()-hz,2));
   if(d>=MIN_LANDING && d<=PlayerBotConfig.PVP_SEEK_DISTANCE && d<nearest){nearest=d;best=p;}
  }
  return best;
 }
 static boolean levelFits(int bot,int human,int range){return Math.abs(bot-human)<=range;}
 private static boolean invitable(PlayerBotSession s,long now){return invitable(s,now,true);}
 private static boolean invitable(PlayerBotSession s,long now,boolean requirePvp,boolean allowAwake) {
  var bot=s.bot();int id=bot.getObjectId();
  return s.autonomous() && !s.closing() && (allowAwake || s.dormant()) && PlayerBotPlayerPresence.global(bot) && bot.isSpawned() && !bot.isDead()
   && (!requirePvp || PlayerBotLeanings.pvp(bot)) && !INVITES.containsKey(id) && (allowAwake || now>=REST.getOrDefault(id,0L)) && !PlayerBotRoadDuty.assigned(bot)
   && !PlayerBotBases.hasActiveTrip(id) && !s.worldExcursion()
   && !(PlayerBotConfig.PVP_SIEGES && PlayerBotBases.onContestedBaseMap(bot))
   && !PlayerBotFindGroup.committed(bot) && !PlayerBotWorldAscension.pending(bot)
   && com.aionemu.gameserver.services.dynamicevents.DynamicEventService.eventOf(bot)==null && bot.getCurrentTeam()==null
   && PlayerBotSieges.assignedSiege(bot)==0;
 }
 private static boolean invitable(PlayerBotSession s,long now,boolean requirePvp){return invitable(s,now,requirePvp,false);}
 /** Maintenance thread, at most every PLAN_MS: one invite per human area and per rift each pass, so arrivals are spread out. */
 static void plan(Collection<PlayerBotSession> sessions,long now) {
  if(!enabled() || now<nextPlan)return;nextPlan=now+PLAN_MS;
  INVITES.values().removeIf(i->now>=i.until());
  var players=World.getInstance().getAllPlayers();
  SENT.keySet().removeIf(rift->!rift.isSpawned());
  for(var human:players) {
   if(human.isPlayerBot() || !PlayerBotPlayerZones.eligible(false,human.isOnline(),human.isSpawned(),human.isStaff() && human.isInVisualState(CreatureVisualState.HIDE20),
    human.getInstanceId(),DataManager.WORLD_MAPS_DATA.getTemplate(human.getWorldId())))continue;
   Race foe=enemy(human.getRace());if(foe==Race.NONE)continue;
   if(PlayerBotConfig.PVP_SHARED_ENEMIES>0 && shared(human.getWorldId(),foe))sharedMap(sessions,players,human,foe,now);
   if(PlayerBotConfig.PVP_RIFTS && PlayerBotConfig.PVP_RIFT_INVADERS>0 && PlayerBotTerritory.homeland(human.getWorldId())==human.getRace())rifts(sessions,human,foe,now);
  }
  sieges(sessions,players,now);
  PlayerBotSieges.syncTeams(sessions,players,now);
  PlayerBotAhserion.plan(sessions,players,now);
 }
 private static void sharedMap(Collection<PlayerBotSession> sessions,Collection<Player> players,Player human,Race foe,long now) {
  int map=human.getWorldId();float radius=PlayerBotConfig.PVP_SEEK_DISTANCE;
  long near=players.stream().filter(p->p.isWorldBot() && p.getRace()==foe && p.isSpawned() && !p.isDead() && p.getWorldId()==map && p.getInstanceId()==human.getInstanceId()
   && PositionUtil.isInRange(human,p,radius)).count();
  long coming=INVITES.entrySet().stream().filter(e->{
   var i=e.getValue();
   if(i.rift()!=null || i.siege() || i.map()!=map || PositionUtil.getDistance(human,i.x(),i.y(),i.z())>radius)return false;
   var p=World.getInstance().getPlayer(e.getKey());
   return p!=null && p.getRace()==foe;
  }).count();
  if(near+coming>=PlayerBotConfig.PVP_SHARED_ENEMIES)return;
  // The enemy's camps on this map, once; usually none lie near a human standing deep on their own side.
  var camps=PlayerBotWorldPlacement.locations().stream().filter(p->p.map()==map && p.race()==foe && !p.city()
   && PositionUtil.getDistance(human,p.x(),p.y(),p.z())<=radius).toList();
  if(camps.isEmpty())return;
  int tries=0;
  for(var s:sessions) {
   var bot=s.bot();
   if(bot.getRace()!=foe || !levelFits(bot.getLevel(),human.getLevel(),PlayerBotConfig.PVP_SHARED_LEVEL_RANGE) || !invitable(s,now))continue;
   var camp=landing(camps,foe,bot.getLevel(),map,human.getX(),human.getY(),human.getZ());
   if(camp==null){if(++tries>=TRIES)return;continue;}
   INVITES.put(bot.getObjectId(),new Invite(map,camp.x(),camp.y(),camp.z(),null,0,now+INVITE_MS));PlayerBotPvpStats.SHARED_INVITED.incrementAndGet();return;
  }
 }
 private static void rifts(Collection<PlayerBotSession> sessions,Player human,Race foe,long now) {
  int home=human.getWorldId(),source=PlayerBotTerritory.counterpart(home);
  // A human on the source map would see the staging; those bots are awake and take the ordinary rift trips.
  if(source==0 || PlayerBotWorldActivity.occupiedMap(source))return;
  for(var rift:RiftManager.getSpawnedRifts(source)) {
   if(!(rift.getController() instanceof RVController rv) || !rv.isMaster() || rv.isVortex() || rv.getSlave()==null || rv.getSlave().getWorldId()!=home || !rift.isSpawned())continue;
   long staged=INVITES.values().stream().filter(i->i.rift()==rift).count();
   if(SENT.getOrDefault(rift,0)+staged>=PlayerBotConfig.PVP_RIFT_INVADERS)continue;
   int tries=0;
   for(var s:sessions) {
    var bot=s.bot();
    if(bot.getRace()!=foe || bot.getWorldId()!=source || bot.getInstanceId()!=rift.getInstanceId()
     || !levelFits(bot.getLevel(),human.getLevel(),PlayerBotConfig.PVP_LEVEL_DIFFERENCE) || !invitable(s,now))continue;
    if(!rv.canPlayerBotEnter(bot)){if(++tries>=TRIES)break;continue;}
    INVITES.put(bot.getObjectId(),new Invite(source,rift.getX(),rift.getY(),rift.getZ(),rift,0,now+INVITE_MS));PlayerBotPvpStats.RIFT_INVITED.incrementAndGet();break;
   }
  }
 }
 private static void sieges(Collection<PlayerBotSession> sessions,Collection<Player> players,long now) {
  if(!PlayerBotSieges.enabled())return;
  for(var loc:PlayerBotSieges.activeLocations()) {
   int cap=PlayerBotSieges.capFor(loc);
   if(cap<=0)continue;
   int siegeId=loc.getLocationId(),map=loc.getWorldId();
   boolean isAgent=loc instanceof com.aionemu.gameserver.model.siege.AgentLocation;
   boolean isFortress=loc instanceof com.aionemu.gameserver.model.siege.FortressLocation;
   boolean isArtifact=loc instanceof com.aionemu.gameserver.model.siege.ArtifactLocation;
   if(!PlayerBotSieges.detached() && !PlayerBotWorldActivity.occupiedMap(map))continue;
   var center=PlayerBotSieges.anchor(siegeId);if(center==null)continue;
   int bossLvl=PlayerBotSieges.bossLevel(siegeId);
   for(var race:List.of(Race.ELYOS,Race.ASMODIANS)) {
    if(isArtifact && PlayerBotSieges.artifactAssignedTotal(race)>=PlayerBotConfig.PVP_SIEGE_ARTIFACT_SQUAD)continue;
    long present=players.stream().filter(p->PlayerBotSieges.eligibleParticipant(p,siegeId,map,bossLvl) && p.getRace()==race).count();
    long coming=INVITES.entrySet().stream().filter(e->{
     if(e.getValue().siegeId()!=siegeId)return false;
     var p=World.getInstance().getPlayer(e.getKey());return p!=null && p.getRace()==race;
    }).count();
    long artifactComing=isArtifact?INVITES.entrySet().stream().filter(e->{
     if(!e.getValue().siege())return false;
     var l=com.aionemu.gameserver.services.SiegeService.getInstance().getSiegeLocation(e.getValue().siegeId());
     if(!(l instanceof com.aionemu.gameserver.model.siege.ArtifactLocation))return false;
     var p=World.getInstance().getPlayer(e.getKey());return p!=null && p.getRace()==race;
    }).count():0;
    int need=(int)Math.min(6,cap-(present+coming));
    if(isArtifact)need=(int)Math.min(need,PlayerBotConfig.PVP_SIEGE_ARTIFACT_SQUAD-(PlayerBotSieges.artifactAssignedTotal(race)+artifactComing));
    if(need<=0)continue;
    var camps=PlayerBotSieges.rallySpots(siegeId,race,map,center[0],center[1],center[2]);
    if(camps.isEmpty())continue;
    var pool=new ArrayList<PlayerBotSession>();
    boolean allLeanings=isAgent?PlayerBotConfig.PVP_SIEGE_AGENT_ALL:isFortress?PlayerBotConfig.PVP_SIEGE_FORTRESS_ALL:!isArtifact;
    // Prefer dormant free bots on other maps first (unseen), then free bots on any map when detached.
    for(boolean pvpOnly:allLeanings?new boolean[]{true,false}:new boolean[]{true}) {
     for(var s:sessions) {
      var bot=s.bot();
      if(bot.getRace()!=race || !PlayerBotSieges.levelEligible(bot.getLevel(),bossLvl) || !invitable(s,now,pvpOnly,PlayerBotSieges.detached()))continue;
      if(!pvpOnly && PlayerBotLeanings.pvp(bot))continue;
      if(!PlayerBotSieges.detached() && bot.getWorldId()==map)continue;
      pool.add(s);
     }
    }
    var chosen=PlayerBotSieges.balanceCandidates(pool,need);
    for(var s:chosen) {
     var bot=s.bot();
     var camp=pickUnseenCamp(camps,bot.getObjectId());
     if(s.dormant()) {
      INVITES.put(bot.getObjectId(),new Invite(map,camp.x(),camp.y(),camp.z(),null,siegeId,now+INVITE_MS));
     } else if(PlayerBotSieges.detached() && bot.getWorldId()!=map && !PlayerBotWorldPlacement.nearHuman(bot.getWorldId(),bot.getX(),bot.getY(),bot.getZ())
      && !PlayerBotWorldPlacement.nearHuman(camp.map(),camp.x(),camp.y(),camp.z())) {
      INVITES.put(bot.getObjectId(),new Invite(map,camp.x(),camp.y(),camp.z(),null,siegeId,now+INVITE_MS));
     } else if(PlayerBotSieges.detached() && bot.getWorldId()==map && bot.getInstanceId()==1 && !bot.isDead() && !bot.isInTeam() && !PlayerBotRoadDuty.assigned(bot)) {
      PlayerBotSieges.assign(bot,siegeId);
     }
    }
   }
  }
 }
 private static PlayerBotWorldPlacement.Location pickUnseenCamp(List<PlayerBotWorldPlacement.Location> camps,int seed) {
  int start=Math.floorMod(seed,camps.size());
  for(int i=0;i<camps.size();i++) {
   var c=camps.get((start+i)%camps.size());
   if(!PlayerBotWorldPlacement.nearHuman(c.map(),c.x(),c.y(),c.z()))return c;
  }
  return camps.get(start);
 }
 static boolean due(PlayerBotSession session){
  if(!enabled())return false;
  if(PlayerBotAhserion.due(session))return true;
  var inv=INVITES.get(session.bot().getObjectId());
  return inv!=null && (session.dormant() || inv.siege() && PlayerBotSieges.detached());
 }
 /** The invited bot's own turn: one unseen move, then (for a rift) the rift is handed to its normal walk. */
 static void turn(PlayerBotSession session,long now) {
  if(PlayerBotAhserion.due(session)){PlayerBotAhserion.turn(session,now);return;}
  var bot=session.bot();var invite=INVITES.remove(bot.getObjectId());
  if(invite==null || now>=invite.until())return;
  if(!invite.siege() && (!session.dormant() || !PlayerBotLeanings.pvp(bot)))return;
  // Re-check active excursions/base trips at consume time (a bot may have started a base/rift trip since plan() ran).
  if(invite.siege() && (PlayerBotBases.hasActiveTrip(bot.getObjectId()) || PlayerBotBases.onContestedBaseMap(bot) || session.worldExcursion() || PlayerBotRoadDuty.assigned(bot) || bot.isDead() || bot.getCurrentTeam()!=null))return;
  if(!invite.siege())REST.put(bot.getObjectId(),now+REST_MS);
  if(invite.rift()==null) {
   if(invite.siege() && !PlayerBotSieges.isLocationActive(invite.siegeId()))return;
   var landing=new PlayerBotWorldPlacement.Location(bot.getRace(),invite.map(),invite.x(),invite.y(),invite.z(),1,65,false,false);
   session.standUp();
   boolean onSite=false;
   if(bot.getWorldId()==invite.map() && invite.siege() && bot.getInstanceId()==1) {
    PlayerBotSupplies.provision(bot);
    onSite=true;
   } else if(PlayerBotWorldPlacement.placeAt(session,landing)){
    PlayerBotSupplies.provision(bot);
    if(!invite.siege())PlayerBotPvpStats.SHARED_PLACED.incrementAndGet();
    onSite=true;
   }
   // Assign only once the bot is physically on the siege map, so failed placements never park wrong-map bots on siege duty.
   if(invite.siege() && onSite)PlayerBotSieges.assign(bot,invite.siegeId());
   return;
  }
  var rift=invite.rift();
  if(!rift.isSpawned() || !(rift.getController() instanceof RVController rv) || !rv.canPlayerBotEnter(bot))return;
  if(!PositionUtil.isInRange(bot,rift,4) && !PlayerBotOffscreenTurnIns.moveBeside(session,rift))return;
  if(session.inviteRift(rift,now)){SENT.merge(rift,1,Integer::sum);PlayerBotPvpStats.RIFT_STAGED.incrementAndGet();}
 }
 static void closed(int bot){INVITES.remove(bot);REST.remove(bot);}
 private PlayerBotPvpPresence(){}
}
