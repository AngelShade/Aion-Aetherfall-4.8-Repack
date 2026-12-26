package com.aionemu.gameserver.services.playerbot;

import java.util.*;
import sun.misc.Unsafe;
import com.aionemu.gameserver.services.playerbot.PlayerBotNavigation.Point;

/** Production pending-route custody with an already walking inert actor. No World/IDs/SQL/tasks. */
public final class PlayerBotEarlyRoutePrefetchCheck {
 private static final class SlowStats extends PlayerBotRouteContinuationCheck.RouteStats { @Override public float getMovementSpeedFloat(){return .5f;} }
 private static final class UnitStats extends PlayerBotRouteContinuationCheck.RouteStats { @Override public float getMovementSpeedFloat(){return 1.001f;} }
 private static int checks;
 private static void check(boolean value,String why){checks++;if(!value)throw new AssertionError(why);}
 private static Object get(Object o,String name)throws Exception{return PlayerBotRouteContinuationCheck.value(o,name);}
 private static void set(Object o,String name,Object value)throws Exception{PlayerBotQuestObjectivesCheck.field(o,name,value);}
 public static void main(String[] args)throws Exception{com.aionemu.gameserver.configs.main.PlayerBotConfig.NAVIGATION_INDEPENDENT=false;com.aionemu.gameserver.configs.main.PlayerBotConfig.NAVIGATION_MEMORY_FIRST=false;PlayerBotMetadataCheck.dryWorld();
  var uf=Unsafe.class.getDeclaredField("theUnsafe");uf.setAccessible(true);var u=(Unsafe)uf.get(null);
  var actor=(PlayerBotPartialRouteCheck.Actor)u.allocateInstance(PlayerBotPartialRouteCheck.Actor.class);
  actor.spawned=true;actor.movable=true;actor.world=197;actor.instance=1;actor.x=10;actor.y=10;
  actor.move=new PlayerBotRouteContinuationCheck.RouteMove(actor);
  actor.stats=(PlayerBotRouteContinuationCheck.RouteStats)u.allocateInstance(PlayerBotRouteContinuationCheck.RouteStats.class);
  var instance=(PlayerBotPartialRouteCheck.Instance)u.allocateInstance(PlayerBotPartialRouteCheck.Instance.class);
  instance.parent=(PlayerBotPartialRouteCheck.Map)u.allocateInstance(PlayerBotPartialRouteCheck.Map.class);actor.map=instance;
  PlayerBotRouteContinuationCheck.nativeMover(actor);var nav=new PlayerBotNavigation(actor);PlayerBotMetadataCheck.travelIntent(nav);Point goal=new Point(510,10,0),first=new Point(14,10,0),end=new Point(34,10,0);
  @SuppressWarnings("unchecked") var route=(Deque<Point>)get(nav,"route");
  for(int x=14;x<=34;x+=4)route.add(new Point(x,10,0));
  set(nav,"routeWorld",197);set(nav,"routeInstance",1);set(nav,"routeGoal",goal);set(nav,"partialRoute",true);
  set(nav,"publishedGoal",goal);set(nav,"publishedDestination",first);set(nav,"publishedWorld",197);set(nav,"publishedInstance",1);
  set(nav,"closestGoalDistance",500d);set(nav,"lastProgress",System.currentTimeMillis());
  set(nav,"walkGeneration",1L);set(nav,"walkRouteOwned",true);
  var points=new java.util.ArrayList<com.aionemu.gameserver.controllers.movement.PlayerBotMoveController.WalkPoint>();long index=0;
  for(Point point:route)points.add(new com.aionemu.gameserver.controllers.movement.PlayerBotMoveController.WalkPoint(index++,point.x(),point.y(),point.z()));
  check(actor.corridor.publishWalk(1,points,(from,to)->true),"Earned prefix is published to the real native corridor generation");
  var bf=PlayerBotNavigation.class.getDeclaredField("TERRAIN");bf.setAccessible(true);var budget=(PlayerBotNavigationBudget)bf.get(null);
  var cf=PlayerBotNavigationBudget.class.getDeclaredField("credit");cf.setAccessible(true);double saved=cf.getDouble(budget);
  try{
   cf.setDouble(budget,-1e12);set(nav,"nextMove",0L);
   check(nav.move(goal.x(),goal.y(),goal.z()),"Current native movement remains accepted while future work waits");
   var search=(PlayerBotRouteSearch)get(nav,"routeSearch");
   check(search!=null && (boolean)get(nav,"lookahead"),"Prefetch begins with the entire six-edge earned prefix still available");
   check(get(search,"start").equals(end) && search.targets(goal),"Future search begins at proved endpoint and retains actual final goal");
   check(search.probed()==0 && budget.waiting(get(nav,"searchToken")),"Unfunded prefetch owns a queue request without uncharged native probes");
   check(actor.getMoveController().isInMove() && actor.getMoveController().getTargetX2()==first.x(),"Awaiting prefetch does not stop or redirect the current native mover");
   check(!budget.waiting(get(nav,"localSearchToken")),"An unchanged already walking edge does not create competing local proof work");
   set(nav,"nextMove",0L);actor.x=11;
   check(nav.move(goal.x(),goal.y(),goal.z()) && get(nav,"routeSearch")==search,"Earned actor progress retains one future query instead of replacing it");
   check(search.probed()==0 && route.size()==6,"No quota and no arrival produce neither new proof nor consumed waypoints");
   nav.hazards(List.of(new PlayerBotHazards.Area(12,10,0,1,0,0,0,0,3,PlayerBotHazards.Shape.CIRCLE)));set(nav,"nextMove",0L);
   check(!nav.move(goal.x(),goal.y(),goal.z()),"A fresh on-path hazard revokes the current unsafe commitment before queue admission");
   check(!actor.getMoveController().isInMove() && !nav.planningRoute() && !budget.waiting(get(nav,"searchToken")),"Hazard cancellation also releases unearned future work");
   check(route.isEmpty(),"Unsafe prefix is not retained as a route around an unproved obstruction");
   // Directed journey transition: prefetch stops at a jump takeoff, ground obstruction does not blacklist it,
   // and mover-acknowledged corners advance cursor onto the jump even when the AI skipped intermediate ticks.
   Point wp0=new Point(10,10,0),wp1=new Point(22,10,0),wp2=new Point(34,10,0),takeoff=new Point(36,10,.2f),landing=new Point(38,10,-6),far=new Point(120,10,-6);
   var journey=(PlayerBotMeshJourney)get(nav,"meshJourney");
   journey.bind(197,far);
   set(journey,"waypoints",List.of(wp0,wp1,wp2,takeoff,landing,far));
   @SuppressWarnings("unchecked") var jumps=(Map<Integer,PlayerBotRoadNetwork.Jump>)get(journey,"jumps");
   @SuppressWarnings("unchecked") var roadArcs=(Map<Integer,Integer>)get(journey,"roadArcs");
   var jump=new PlayerBotRoadNetwork.Jump(1,2,takeoff,landing);
   jumps.put(3,jump);roadArcs.put(3,77);
   Point reachedTakeoff=new Point(36,10,0);
   set(journey,"cursor",1);set(journey,"frontier",reachedTakeoff);set(journey,"frontierCursor",3);
   check(journey.awaitsTransition(reachedTakeoff) && !journey.awaitsTransition(wp1),"Transition detection fires only at the jump takeoff");
   journey.obstructed(reachedTakeoff);
   check(journey.guided() && journey.pendingJump()==null,"Ground obstruction at a jump takeoff keeps the journey and awaits cursor arrival");
   @SuppressWarnings("unchecked") var blockedArcs=(Map<Integer,Long>)get(journey,"blockedArcs");
   check(blockedArcs.isEmpty(),"Ground obstruction at a jump takeoff never blacklists the jump arc");
   route.clear();route.add(wp1);route.add(wp2);route.add(reachedTakeoff);
   set(nav,"routeWorld",197);set(nav,"routeInstance",1);set(nav,"routeGoal",far);set(nav,"partialRoute",true);
   set(nav,"publishedGoal",far);set(nav,"publishedDestination",wp1);set(nav,"publishedWorld",197);set(nav,"publishedInstance",1);
   set(nav,"walkGeneration",2L);set(nav,"walkRouteOwned",true);set(nav,"routeHeadIndex",0L);set(nav,"lastProgress",System.currentTimeMillis());
   var jpts=List.of(new com.aionemu.gameserver.controllers.movement.PlayerBotMoveController.WalkPoint(0,wp1.x(),wp1.y(),wp1.z()),
    new com.aionemu.gameserver.controllers.movement.PlayerBotMoveController.WalkPoint(1,wp2.x(),wp2.y(),wp2.z()),
    new com.aionemu.gameserver.controllers.movement.PlayerBotMoveController.WalkPoint(2,reachedTakeoff.x(),reachedTakeoff.y(),reachedTakeoff.z()));
   actor.x=10;actor.y=10;actor.z=0;nav.hazards(List.of());
   check(actor.corridor.publishWalk(2,jpts,(from,to)->true),"Corridor ending at jump takeoff publishes");
   var prefetch=PlayerBotNavigation.class.getDeclaredMethod("prefetchAhead",Point.class,long.class);prefetch.setAccessible(true);
   prefetch.invoke(nav,far,System.currentTimeMillis());
   check(get(nav,"routeSearch")==null,"Prefetch skips ground lookahead once the route ends at a jump takeoff");
   // Simulate mover crossing wp1 and wp2 between AI ticks, acknowledging up to index 1 while arriving at takeoff.
   set(actor.corridor,"walkReached",2L);actor.x=reachedTakeoff.x();actor.y=reachedTakeoff.y();actor.z=reachedTakeoff.z();
   var sync=PlayerBotNavigation.class.getDeclaredMethod("syncWalk");sync.setAccessible(true);
   sync.invoke(nav);
   check(journey.pendingJump()==jump && ((Number)get(journey,"cursor")).intValue()==3,"Mover-acknowledged corners advance cursor straight onto the pending jump");
   // Residual sub-millimetre movement on a local corridor (walkLearnsObstructions=true) must not flag walkBlocked.
   var groundStep=com.aionemu.gameserver.controllers.movement.PlayerBotMoveController.class.getDeclaredMethod("groundStep",long.class,long.class);
   groundStep.setAccessible(true);
   var slow=(SlowStats)u.allocateInstance(SlowStats.class);
   var savedStats=actor.stats;actor.stats=slow;actor.x=10;actor.y=10;actor.z=0;
   try{
    actor.corridor.publishWalk(3,List.of(new com.aionemu.gameserver.controllers.movement.PlayerBotMoveController.WalkPoint(0,20,10,0)),(from,to)->true,true);
    groundStep.invoke(actor.corridor,System.currentTimeMillis(),1L);
    check(!actor.corridor.walkStatus().blocked(),"Sub-millimetre residual step on local corridor does not mark walkBlocked");
    // Large-coordinate float rounding (speed*remaining=0.001001 >= 0.001, yet ulp(32768)/2=0.00195 rounds XY step to 0) must not block.
    actor.stats=(UnitStats)u.allocateInstance(UnitStats.class);actor.x=32768f;actor.y=10f;actor.z=0f;
    actor.corridor.publishWalk(4,List.of(new com.aionemu.gameserver.controllers.movement.PlayerBotMoveController.WalkPoint(0,32768.02f,10f,0f)),(from,to)->true,true);
    groundStep.invoke(actor.corridor,System.currentTimeMillis(),1L);
    check(!actor.corridor.walkStatus().blocked(),"Float-rounded sub-millimetre step at large coordinates does not mark walkBlocked");
    // Scaled Z tolerance on nextWalkPoint(): 24 m sloped edge admits 3.5 m Z drift, rejects 6 m storey mismatch,
    // and short 5 m edge still rejects 3.5 m Z drift.
    var nwp=com.aionemu.gameserver.controllers.movement.PlayerBotMoveController.class.getDeclaredMethod("nextWalkPoint",long.class);
    nwp.setAccessible(true);
    var geo=com.aionemu.gameserver.world.geo.GeoService.getInstance();
    var mf=geo.getClass().getDeclaredField("geoMaps");mf.setAccessible(true);
    @SuppressWarnings("unchecked") var maps=(Map<Integer,com.aionemu.gameserver.geoEngine.models.GeoMap>)mf.get(geo);
    var ramp=new com.aionemu.gameserver.geoEngine.models.GeoMap(197);
    var rm=new com.aionemu.gameserver.geoEngine.scene.Mesh();
    rm.setVertices(java.nio.FloatBuffer.wrap(new float[]{0,-5,0,40,-5,5.833f,40,25,5.833f,0,25,0}));
    rm.setIndices(java.nio.ShortBuffer.wrap(new short[]{0,1,2,0,2,3}));
    rm.setCollisionIntentions(com.aionemu.gameserver.geoEngine.collision.CollisionIntention.PHYSICAL.getId());rm.updateBound();
    var rg=new com.aionemu.gameserver.geoEngine.scene.Geometry("ramp",rm);
    rg.setTransform(new com.aionemu.gameserver.geoEngine.math.Matrix3f(),new com.aionemu.gameserver.geoEngine.math.Vector3f(),new com.aionemu.gameserver.geoEngine.math.Vector3f(1,1,1));
    rg.updateModelBound();ramp.attachChild(rg);ramp.updateModelBound();
    var prevMap=maps.put(197,ramp);
    var pcd=(com.aionemu.gameserver.model.gameobjects.player.PlayerCommonData)u.allocateInstance(com.aionemu.gameserver.model.gameobjects.player.PlayerCommonData.class);
    set(pcd,"name","RampBot");
    var pad=(com.aionemu.gameserver.model.account.PlayerAccountData)u.allocateInstance(com.aionemu.gameserver.model.account.PlayerAccountData.class);
    set(pad,"playerCommonData",pcd);
    var padF=com.aionemu.gameserver.model.gameobjects.player.Player.class.getDeclaredField("playerAccountData");padF.setAccessible(true);
    var prevPad=padF.get(actor);
    padF.set(actor,pad);
    try{
     actor.x=10;actor.y=10;actor.z=1.458f;
     var w0=new com.aionemu.gameserver.controllers.movement.PlayerBotMoveController.WalkPoint(0,10,10,1.458f);
     actor.corridor.publishWalk(5,List.of(w0,new com.aionemu.gameserver.controllers.movement.PlayerBotMoveController.WalkPoint(1,34,10,1.458f)),(from,to)->true,true);
     boolean okLong=(boolean)nwp.invoke(actor.corridor,System.currentTimeMillis());
     actor.x=10;actor.y=10;actor.z=1.458f;
     actor.corridor.publishWalk(6,List.of(w0,new com.aionemu.gameserver.controllers.movement.PlayerBotMoveController.WalkPoint(1,34,10,-1.0f)),(from,to)->true,true);
     boolean okStorey=(boolean)nwp.invoke(actor.corridor,System.currentTimeMillis());
     actor.x=10;actor.y=10;actor.z=1.458f;
     actor.corridor.publishWalk(7,List.of(w0,new com.aionemu.gameserver.controllers.movement.PlayerBotMoveController.WalkPoint(1,15,10,-1.3f)),(from,to)->true,true);
     boolean okShort=(boolean)nwp.invoke(actor.corridor,System.currentTimeMillis());
     check(okLong && !okStorey && !okShort,"nextWalkPoint scales Z tolerance for long hillside edges while rejecting short/multi-storey drift: "+okLong+"/"+okStorey+"/"+okShort);
    }finally{padF.set(actor,prevPad);if(prevMap!=null)maps.put(197,prevMap);else maps.remove(197);}
   }finally{actor.stats=savedStats;}
   }finally{nav.stop();cf.setDouble(budget,saved);}
  System.out.println("OK: "+checks+" actual early-prefetch, native movement, quota and hazard custody checks");
 }
 private PlayerBotEarlyRoutePrefetchCheck(){}
}
