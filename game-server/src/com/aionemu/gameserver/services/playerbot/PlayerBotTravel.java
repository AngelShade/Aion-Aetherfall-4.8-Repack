package com.aionemu.gameserver.services.playerbot;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.utils.PositionUtil;
import com.aionemu.gameserver.world.WorldMapInstance;
import com.aionemu.gameserver.world.WorldMapType;

/** Follow completed owner teleports, including teleports within one map. */
public final class PlayerBotTravel {
 record Position(int map,int instance,PlayerBotNavigation.Point point,long time) {}
 private static final Map<Integer,Position> POSITIONS=new ConcurrentHashMap<>();
 private static final java.util.Set<Integer> WAITING=ConcurrentHashMap.newKeySet();
 private record PortalPass(int map,int instance,int npc,float x,float y,float z,long expires) {}
 private static final Map<Integer,PortalPass> DREDGION_PASSES=new ConcurrentHashMap<>();
 private record InstancePortalPass(WorldMapInstance instance,long expires) {}
 private static final Map<Integer,InstancePortalPass> INSTANCE_PORTAL_PASSES=new ConcurrentHashMap<>();
 static boolean jumped(Position previous,Position current,float speed) {
  if(previous==null || previous.map()!=current.map() || previous.instance()!=current.instance())return false;
  long elapsed=current.time()-previous.time();if(elapsed<0 || elapsed>10000)return false;
  double distance=PositionUtil.getDistance(previous.point().x(),previous.point().y(),previous.point().z(),current.point().x(),current.point().y(),current.point().z());
  return Double.isFinite(distance) && distance>Math.max(60,Math.max(1,speed)*elapsed/1000.0*2+25);
 }
 static boolean followTeleport(PlayerBotSession session) {
  Player owner=session.owner(),bot=session.bot();
  if(PlayerBotRecall.dredgionRecallBlocked(PlayerBotDredgion.aboard(bot),PlayerBotTransfers.different(owner,bot),PlayerBotDredgion.started(bot))){close(session);return false;}
  Position current=new Position(owner.getWorldId(),owner.getInstanceId(),new PlayerBotNavigation.Point(owner.getX(),owner.getY(),owner.getZ()),System.currentTimeMillis());
  Position previous=POSITIONS.put(bot.getObjectId(),current);
  InstancePortalPass portalPass=INSTANCE_PORTAL_PASSES.get(bot.getObjectId());
  if(portalPass!=null && (current.time()>=portalPass.expires() || owner.getWorldMapInstance()!=portalPass.instance()
   || bot.getWorldMapInstance()!=portalPass.instance() || !session.followsPortal())){
   INSTANCE_PORTAL_PASSES.remove(bot.getObjectId(),portalPass);portalPass=null;
  }
  if(portalPass!=null){
   if(owner.getController().isInCombat() || bot.getController().isInCombat())return false;
   if(PlayerBotService.getInstance().relocate(session)){
    INSTANCE_PORTAL_PASSES.remove(bot.getObjectId(),portalPass);WAITING.remove(bot.getObjectId());return true;
   }
  }
  if(PlayerBotPartyBehavior.catchUp(session))return true;
  if(jumped(previous,current,owner.getGameStats().getMovementSpeedFloat()))WAITING.add(bot.getObjectId());
  if(!WAITING.contains(bot.getObjectId()) || owner.getController().isInCombat() || bot.getController().isInCombat())return false;
  if(PlayerBotService.getInstance().relocate(session)){WAITING.remove(bot.getObjectId());return true;}
  return false;
 }
 /** Follow a completed native portal use between separate floors of the same instance. */
 public static void observeInstancePortal(Player owner, Npc portal) {
  if (portal == null || portal.getWorldMapInstance() != owner.getWorldMapInstance()
    || !isInstanceCompanionPortal(owner.getWorldId(), portal.getNpcId())) return;
  var pass = new InstancePortalPass(owner.getWorldMapInstance(), System.currentTimeMillis() + 15000);
  for (Player bot : PlayerBotTeams.members(owner)) {
   if (bot == owner || !bot.isPlayerBot() || bot.getWorldMapInstance() != pass.instance()
     || !PositionUtil.isInRange(bot, portal, 35)) continue;
   var session = PlayerBotService.getInstance().currentActor(bot);
   if (session != null && session.owner() == owner) INSTANCE_PORTAL_PASSES.put(bot.getObjectId(), pass);
  }
 }

 static boolean isInstanceCompanionPortal(int map, int npc) {
  return map == WorldMapType.RAKSANG.getId() && (npc == 730448 || npc == 730449)
    || map == WorldMapType.ARGENT_MANOR.getId() && (npc == 730393 || npc == 730394);
 }
 public static void observeDredgionPortal(Player owner,Npc portal) {
  if(owner.isPlayerBot() || !PlayerBotDredgion.aboard(owner) || portal==null
   || portal.getWorldMapInstance()!=owner.getWorldMapInstance()
   || !PlayerBotDredgion.portal(PlayerBotDredgion.ship(owner.getWorldId()),portal.getNpcId()))return;
  long now=System.currentTimeMillis();
  DREDGION_PASSES.values().removeIf(pass->now>=pass.expires());
  DREDGION_PASSES.put(owner.getObjectId(),new PortalPass(owner.getWorldId(),owner.getInstanceId(),portal.getObjectId(),
   owner.getX(),owner.getY(),owner.getZ(),now+90000));
 }
 static boolean followDredgionPortal(PlayerBotSession session,PlayerBotNavigation navigation) {
  return followDredgionPortal(session.owner(),session.bot(),navigation);
 }
 static final double PORTAL_FOLLOW_RANGE=120.0;
 private static final double PORTAL_OWNER_MOVED=20.0,PORTAL_OWNER_MARGIN=15.0;
 private static final float PORTAL_MAX_DZ=15f;

 static boolean portalFollowEligible(double ownerFromPass,double ownerFromPortal,double botFromPortal,double botFromOwner,float botPortalDz) {
  return Double.isFinite(ownerFromPass) && Double.isFinite(ownerFromPortal)
   && Double.isFinite(botFromPortal) && Double.isFinite(botFromOwner)
   && ownerFromPass>=PORTAL_OWNER_MOVED && ownerFromPortal>=PORTAL_OWNER_MOVED
   && botFromPortal<=PORTAL_FOLLOW_RANGE && Math.abs(botPortalDz)<=PORTAL_MAX_DZ
   && botFromPortal+PORTAL_OWNER_MARGIN<botFromOwner;
 }

 static boolean followDredgionPortal(Player owner,Player bot,PlayerBotNavigation navigation) {
  var pass=DREDGION_PASSES.get(owner.getObjectId());
  if(pass==null || System.currentTimeMillis()>=pass.expires() || pass.map()!=bot.getWorldId() || pass.instance()!=bot.getInstanceId()
   || PlayerBotTransfers.different(owner,bot) || !owner.isSpawned() || owner.isDead() || bot.isDead() || PlayerBotSummonPolicy.busy(bot)
   || bot.getController().isInCombat() || !bot.canPerformMove())return false;
  if(!(bot.getWorldMapInstance().getObject(pass.npc()) instanceof Npc portal) || !portal.isSpawned() || portal.isDead())return false;
  double ownerFromPass=PositionUtil.getDistance(owner,pass.x(),pass.y(),pass.z());
  double ownerFromPortal=PositionUtil.getDistance(owner,portal);
  double botFromPortal=PositionUtil.getDistance(bot,portal);
  double botFromOwner=PositionUtil.getDistance(bot,owner);
  if(!portalFollowEligible(ownerFromPass,ownerFromPortal,botFromPortal,botFromOwner,bot.getZ()-portal.getZ()))return false;
  if(PlayerBotDredgion.canUsePortal(bot,portal)){
   navigation.stop();
   portal.getController().onDialogRequest(bot);
   return true;
  }
  return navigation.approach(portal,PlayerBotDredgion.portalApproachRange(portal));
 }
 public static void summon(PlayerBotSession session) {
  PlayerBotSummonPolicy.request();PlayerBotSummonPolicy.regroup(java.util.List.of(session));
 }
 public static void summonAll(java.util.List<PlayerBotSession> sessions) {
  PlayerBotSummonPolicy.request();PlayerBotSummonPolicy.regroup(java.util.List.copyOf(sessions));
 }
 static void close(PlayerBotSession session){POSITIONS.remove(session.bot().getObjectId());WAITING.remove(session.bot().getObjectId());INSTANCE_PORTAL_PASSES.remove(session.bot().getObjectId());}
 private PlayerBotTravel() {}
}
