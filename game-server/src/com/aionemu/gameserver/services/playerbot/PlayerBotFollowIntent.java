/* FollowActions.cpp / MovementActions.cpp::Follow purpose, mod-playerbots
 * 037c01418b5d01506917a3db9b44fd56ac5f965c. GPL-2.0-or-later.
 * Aion has no MotionMaster moving-target generator: refresh only a verified
 * direct formation destination, never a pathfinder waypoint or combat action. */
package com.aionemu.gameserver.services.playerbot;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.utils.PositionUtil;
import com.aionemu.gameserver.world.geo.GeoService;
import static com.aionemu.gameserver.services.playerbot.PlayerBotRules.*;

public final class PlayerBotFollowIntent {
 private record Intent(Player owner,int slot,PlayerBotNavigation.Point target,List<PlayerBotHazards.Area> hazards,long expires,boolean direct,long corridor) {}
 private record Geometry(Player owner,double front,double side,double up,double angle,long time) {}
 private static final ConcurrentHashMap<Integer,Intent> INTENTS=new ConcurrentHashMap<>();
 private static final ConcurrentHashMap<Integer,Geometry> GEOMETRY=new ConcurrentHashMap<>();
 // Resolve native party/role/settings geometry on the AI thread. The mover
 // must never acquire the service/session locks while holding its own monitor.
 static void remember(Player owner,Player bot,double angle,PlayerBotNavigation.Point point){
  double dx=point.x()-owner.getX(),dy=point.y()-owner.getY();
  GEOMETRY.put(bot.getObjectId(),new Geometry(owner,dx*Math.cos(angle)+dy*Math.sin(angle),-dx*Math.sin(angle)+dy*Math.cos(angle),point.z()-owner.getZ(),angle,System.currentTimeMillis()));
 }
 static PlayerBotNavigation.Point goal(Player bot){
  var geometry=GEOMETRY.get(bot.getObjectId());if(geometry==null)return null;
  long now=System.currentTimeMillis();var owner=geometry.owner();
  double angle=PlayerBotFormation.turn(geometry.angle(),owner.getHeading()*Math.PI/60,Math.min(1,Math.max(0,now-geometry.time())/1000.0));
  GEOMETRY.replace(bot.getObjectId(),geometry,new Geometry(owner,geometry.front(),geometry.side(),geometry.up(),angle,now));
  float ox=owner.getX(),oy=owner.getY(),oz=owner.getZ();
  var ownerMove=owner.getMoveController();
  if(ownerMove!=null && ownerMove.isInMove() && owner.getGameStats()!=null) {
   float speed=owner.getGameStats().getMovementSpeedFloat();
   if(Float.isFinite(speed) && speed>0.1f) {
    double lead=Math.min(6.0, speed*0.45);
    double vx=ownerMove.getTargetX2()-ox,vy=ownerMove.getTargetY2()-oy,vlen=Math.hypot(vx,vy);
    double dirX,dirY;
    if(vlen>0.1) { dirX=vx/vlen; dirY=vy/vlen; }
    else { double rad=owner.getHeading()*Math.PI/60; dirX=Math.cos(rad); dirY=Math.sin(rad); }
    float px=ox+(float)(dirX*lead),py=oy+(float)(dirY*lead);
    if(owner.getWorldMapInstance()==null
     || GeoService.getInstance().canSee(owner,px,py,oz,com.aionemu.gameserver.geoEngine.collision.IgnoreProperties.ANY_RACE)) {
     ox=px;oy=py;
    }
   }
  }
  return new PlayerBotNavigation.Point(ox+(float)(Math.cos(angle)*geometry.front()-Math.sin(angle)*geometry.side()),oy+(float)(Math.sin(angle)*geometry.front()+Math.cos(angle)*geometry.side()),oz+(float)geometry.up());
 }
 static long lifetime(){return Math.max(1600,Math.min(10000,Math.max(0,com.aionemu.gameserver.configs.main.PlayerBotConfig.TICK_MS)*3L));}
 static boolean traveling(Order order,boolean combat,boolean moving,boolean alive,boolean incapacitated){
  return (order==Order.FOLLOW || order==Order.PASSIVE) && !combat && moving && alive && !incapacitated;
 }
 static double priority(boolean traveling){return traveling ? PlayerBotEngine.MOVE : PlayerBotEngine.DEFAULT;}
 static void bind(Player owner,Player bot,int slot,PlayerBotNavigation.Point goal,List<PlayerBotHazards.Area> hazards,boolean trackDirect){
  var mover=bot.getMoveController();
  synchronized(mover){
   // Navigation may have selected a detour or a shorter collision-tested step.
   if(!mover.isInMove()){clear(bot);return;}
   // The ground solver may project the same final XY onto a slope. That is
   // still the final follow edge, unlike a detour waypoint or another floor.
   boolean direct=trackDirect && Math.hypot(goal.x()-mover.getTargetX2(),goal.y()-mover.getTargetY2())<=.4
    && Math.abs(goal.z()-mover.getTargetZ2())<=2;
   long corridor=mover instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController follow
    && follow.walkStatus().active()?follow.walkStatus().generation():-1;
   INTENTS.put(bot.getObjectId(),new Intent(owner,slot,new PlayerBotNavigation.Point(mover.getTargetX2(),mover.getTargetY2(),mover.getTargetZ2()),List.copyOf(hazards),System.currentTimeMillis()+lifetime(),direct,corridor));
  }
 }
 static boolean matches(Player bot,PlayerBotNavigation.Point target){
  var mover=bot.getMoveController();
  return mover.getTargetX2()==target.x() && mover.getTargetY2()==target.y() && mover.getTargetZ2()==target.z();
 }
 public static boolean active(Player bot){
  var intent=INTENTS.get(bot.getObjectId());
  return intent!=null && intent.direct() && intent.expires()>=System.currentTimeMillis() && matches(bot,intent.target());
 }
 private static boolean ownsCorridor(Player bot,Intent intent){
  if(intent.corridor()<0 || !(bot.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController mover))return false;
  var status=mover.walkStatus();return status.active() && status.generation()==intent.corridor();
 }
 static boolean permitsSpeed(Player bot){var intent=INTENTS.get(bot.getObjectId());return intent!=null && intent.expires()>=System.currentTimeMillis() && (matches(bot,intent.target()) || ownsCorridor(bot,intent));}
 /** Called under the native mover monitor after the stale-task/cast guards. */
 public static boolean refresh(Player bot){
  Intent intent=INTENTS.get(bot.getObjectId());if(intent==null)return false;
  Player owner=intent.owner();
  if(intent.expires()<System.currentTimeMillis() || !owner.isOnline() || !owner.isSpawned() || owner.isDead()
   || owner.getWorldId()!=bot.getWorldId() || owner.getInstanceId()!=bot.getInstanceId()
   || bot.isCasting() || bot.isTrading() || bot.isLooting() || !bot.canPerformMove()) {clear(bot);return false;}
  // Physical corner handoff changes the target, not the admitted follow intent.
  // Keep its speed lease only while that exact corridor generation still owns
  // movement; never redirect its corners or extend its AI-owned lifetime here.
  if(!matches(bot,intent.target())){if(!ownsCorridor(bot,intent))clear(bot);return false;}
  // The session revokes follow ownership when actual combat takes over. Native
  // post-combat timers alone must not disable a still-admitted follow movement.
  if(!intent.direct())return false;
  var goal=goal(bot);if(goal==null){clear(bot);return false;}
  var start=new PlayerBotNavigation.Point(bot.getX(),bot.getY(),bot.getZ());
  if(!PlayerBotHazards.safePath(start,goal,intent.hazards())){clear(bot);return false;}
  if(bot.isFlying()) {
   if(!GeoService.getInstance().canSee(bot,goal.x(),goal.y(),goal.z(),com.aionemu.gameserver.geoEngine.collision.IgnoreProperties.ANY_RACE)){clear(bot);return false;}
  }else{
   var ground=PlayerBotWater.walk(bot,bot.getWorldId(),bot.getInstanceId(),bot.getX(),bot.getY(),bot.getZ(),goal.x(),goal.y(),goal.z());
   if(ground==null || !Float.isFinite(ground.z) || Math.hypot(ground.x-goal.x(),ground.y-goal.y())>.3 || Math.abs(ground.z-goal.z())>2){clear(bot);return false;}
   goal=new PlayerBotNavigation.Point(ground.x,ground.y,ground.z);
  }
  var mover=bot.getMoveController();
  byte heading=(byte)Math.floorMod((int)Math.round(Math.toDegrees(Math.atan2(goal.y()-bot.getY(),goal.x()-bot.getX()))/3),120);
  if(!(mover instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController follow)
   || !follow.refreshFollowDestination(goal.x(),goal.y(),goal.z(),heading)){clear(bot);return false;}
  INTENTS.replace(bot.getObjectId(),intent,new Intent(owner,intent.slot(),goal,intent.hazards(),intent.expires(),true,intent.corridor()));
  mover.startMovingToDestination();
  return true;
 }
 public static void clear(Player bot){INTENTS.remove(bot.getObjectId());}
 static void forget(Player bot){clear(bot);GEOMETRY.remove(bot.getObjectId());}
 private PlayerBotFollowIntent(){}
}
