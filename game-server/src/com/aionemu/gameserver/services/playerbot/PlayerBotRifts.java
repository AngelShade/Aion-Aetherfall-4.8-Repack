package com.aionemu.gameserver.services.playerbot;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import com.aionemu.gameserver.configs.main.PlayerBotConfig;
import com.aionemu.gameserver.controllers.RVController;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.services.rift.RiftManager;
import com.aionemu.gameserver.utils.PositionUtil;

/** Optional native rift excursions. Character/checkpoint SQL owns the durable timers. */
final class PlayerBotRifts {
 private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(PlayerBotRifts.class);
 private Properties saved;
 private volatile Npc portal;
 private volatile Npc rallyPortal;
 private volatile long rallyUntil;
 private long walkStarted;
 private float lastX,lastY,lastZ;
 private long lastMovedAt;
 private long retryAt;
 private long lastLogAt;
 private volatile long visitUntil;
 private boolean enabled(){return PlayerBotConfig.PVP_ENABLED && PlayerBotConfig.PVP_RIFTS;}
 boolean inProgress(){return enabled() && (portal!=null || System.currentTimeMillis()<visitUntil);}
 private void load(Player bot,long now) {
  if(saved!=null)return;
  try {
   saved=PlayerBotMetadata.load(bot.getAccount().getId(),bot.getObjectId(),"pvp",null);
   visitUntil=Long.parseLong(saved.getProperty("visitUntil","0"));
   if(saved.isEmpty()){saved.setProperty("account",""+bot.getAccount().getId());saved.setProperty("character",""+bot.getObjectId());rest(bot,now);}
  }catch(java.io.IOException e){throw new IllegalStateException("Cannot load world-bot rift timers from SQL",e);}
 }
 private void save(Player bot) {
  try{PlayerBotMetadata.save(bot.getAccount().getId(),bot.getObjectId(),"pvp",saved);}
  catch(java.io.IOException e){throw new IllegalStateException("Cannot queue world-bot rift timers for native checkpoint",e);}
 }
 private void rest(Player bot,long now) {
  long minimum=PlayerBotConfig.PVP_RIFT_REST_MINUTES*60000L;
  saved.setProperty("nextRift",""+(now+minimum+ThreadLocalRandom.current().nextLong(Math.max(1,minimum))));save(bot);
 }
 /** Called even during ordinary work so saved visit custody is restored before population checks. */
 void observe(PlayerBotSession session,long now) {
  if(!session.autonomous() || !enabled())return;
  load(session.bot(),now);
  if(visitUntil>0 && (now>=visitUntil || session.bot().isDead())) {
   visitUntil=0;saved.setProperty("visitUntil","0");save(session.bot());
  }
 }
 boolean tick(PlayerBotSession session,PlayerBotNavigation navigation,long now) {
  Player bot=session.bot();
  if(!enabled() || !session.autonomous()){portal=null;lastMovedAt=0;lastLogAt=0;return false;}
  observe(session,now);
  var team=bot.getCurrentTeam();
  if(visitUntil>now || bot.isInInstance() || team!=null && team.getMembers().stream().anyMatch(p->!p.isWorldBot() || p.getPlayerBotOwnerId()!=0)
   || bot.isDead() || bot.isFlying()
   || bot.getFlightPath()!=null || bot.isTrading() || bot.isLooting() || bot.isCasting()
   || bot.getController().isInCombat() || !bot.canPerformMove()
   || bot.getInteractionTask()!=null && bot.getInteractionTask().isInProgress())return false;
  if(portal==null) {
   // An independent all-bot party follows its leader to the same physical rift.
   // Every member still walks, waits for combat to end and consumes its own entry.
   var leader=team==null || team.getLeaderObject()==bot?null:PlayerBotService.getInstance().currentActor(team.getLeaderObject());
   if(leader!=null && leader.autonomous() && leader.riftRallyUntil()>now && eligible(bot,leader.riftRally())) {
    portal=leader.riftRally();walkStarted=now;lastMovedAt=now;lastX=bot.getX();lastY=bot.getY();lastZ=bot.getZ();
   } else {
   if(leader!=null)return false;
   if(now<retryAt || now<Long.parseLong(saved.getProperty("nextRift","0")))return false;
   if(PlayerBotPvp.hp(bot)<85 || PlayerBotTerritory.homeland(bot.getWorldId())!=bot.getRace()){retryAt=now+60_000L;return false;}
   portal=RiftManager.getSpawnedRifts(bot.getWorldId()).stream().filter(n->eligible(bot,n))
    .filter(n->PositionUtil.isInRange(bot,n,PlayerBotConfig.PVP_RIFT_SEARCH_DISTANCE))
    .min(Comparator.comparingDouble(n->PositionUtil.getDistance(bot,n))).orElse(null);
   if(portal==null){retryAt=now+60_000L;return false;}
   rest(bot,now);
   if(ThreadLocalRandom.current().nextInt(100)>=PlayerBotConfig.PVP_RIFT_PARTICIPANTS){portal=null;lastLogAt=0;return false;}
   walkStarted=now;lastMovedAt=now;lastLogAt=0;lastX=bot.getX();lastY=bot.getY();lastZ=bot.getZ();rallyUntil=now+PlayerBotConfig.PVP_RIFT_TRAVEL_SECONDS*1000L;rallyPortal=portal;
   }
   PlayerBotWorldActivities.close(bot);PlayerBotQuestRoutes.close(bot);
  }
  if(!eligible(bot,portal) || now-walkStarted>PlayerBotConfig.PVP_RIFT_TRAVEL_SECONDS*1000L){portal=null;lastMovedAt=0;lastLogAt=0;navigation.stop();return false;}
  if(lastMovedAt==0 || PositionUtil.getDistance(bot,lastX,lastY,lastZ)>=1.0){lastX=bot.getX();lastY=bot.getY();lastZ=bot.getZ();lastMovedAt=now;}
  if(now-lastMovedAt>=30_000L){portal=null;lastMovedAt=0;lastLogAt=0;retryAt=now+60_000L;navigation.stop();return false;}
  if(!PositionUtil.isInRange(bot,portal,4.8f)){
   boolean moving=navigation.approach(portal,3.0f);
   // Portal centers can sit inside non-walkable mesh/arch geometry; step to a point 2.5 m in front of the portal.
   if(!moving && navigation.routeFailed()) {
    float[] edge=PlayerBotPvpTactics.away(portal.getX(),portal.getY(),bot.getX(),bot.getY(),bot.getHeading(),-2.5f);
    moving=navigation.move(edge[0],edge[1],portal.getZ());
   }
   if(!moving && navigation.routeFailed()){
    if(now-lastLogAt>=10_000L){lastLogAt=now;LOG.warn("Rift route failed: bot={}({}) portal={} dist={} sees={} canSee={} routeFailed=true",
     bot.getName(),bot.getObjectId(),portal.getObjectId(),String.format(java.util.Locale.ROOT,"%.2f",PositionUtil.getDistance(bot,portal)),
     bot.getKnownList().sees(portal),bot.canSee(portal));}
    portal=null;lastMovedAt=0;lastLogAt=0;retryAt=now+60_000L;navigation.stop();return false;
   }
   return true;
  }
  var rift=(RVController)portal.getController();
  navigation.stop();
  // Ensure the rift is visible in the bot's known list before enterPlayerBot() checks knownList.sees().
  if(!bot.getKnownList().sees(portal))bot.getKnownList().update();
  // Native controller rechecks the portal, level, race, range and capacity at entry.
  // A failed entry retries until the bounded 30s stall timeout above.
  int exit=rift.getSlave()==null?0:rift.getSlave().getObjectId();
  boolean crossed=rift.enterPlayerBot(bot);
  if(crossed){portal=null;lastMovedAt=0;lastLogAt=0;PlayerBotPvpStats.arrived(bot,exit,now);visitUntil=now+PlayerBotConfig.PVP_RIFT_VISIT_MINUTES*60000L;saved.setProperty("visitUntil",""+visitUntil);rest(bot,now);PlayerBotPvpStats.RIFT_CROSSED.incrementAndGet();}
  else {
   if(!PositionUtil.isInRange(bot,portal,2.0f))navigation.approach(portal,1.5f);
   if(now-lastLogAt>=10_000L) {
    lastLogAt=now;
    LOG.warn("Rift enter failed: bot={}({}) portal={} dist={} canEnter={} dead={} combat={} canMove={} casting={} trading={} sees={} canSee={} inRange5={} geoCanSee={}",
     bot.getName(),bot.getObjectId(),portal.getObjectId(),
     String.format(java.util.Locale.ROOT,"%.2f",PositionUtil.getDistance(bot,portal)),
     rift.canPlayerBotEnter(bot),bot.isDead(),bot.getController().isInCombat(),bot.canPerformMove(),
     bot.isCasting(),bot.isTrading(),bot.getKnownList().sees(portal),bot.canSee(portal),
     PositionUtil.isInRange(bot,portal,5),com.aionemu.gameserver.world.geo.GeoService.getInstance().canSee(bot,portal));
   }
  }
  // Still holding the rift: wait beside it rather than starting other work this tick.
  return crossed || portal!=null;
 }
 /** PvP-1: a bot staged beside an open rift on its own empty homeland is handed that rift.
  * The normal walk above and the native enterPlayerBot (level, race, entries, range, sight) still decide. */
 boolean invite(Player bot,Npc rift,long now) {
  if(!enabled() || portal!=null || !eligible(bot,rift))return false;
  load(bot,now);if(visitUntil>now)return false;
  portal=rift;walkStarted=now;lastMovedAt=now;lastLogAt=0;lastX=bot.getX();lastY=bot.getY();lastZ=bot.getZ();rallyUntil=now+PlayerBotConfig.PVP_RIFT_TRAVEL_SECONDS*1000L;rallyPortal=rift;return true;
 }
 /** On a rift visit in the enemy's lands. */
 boolean visiting(long now){return enabled() && visitUntil>now;}
 Npc rally(){return rallyPortal;}
 long rallyUntil(){return rallyUntil;}
 private static boolean eligible(Player bot,Npc portal){return portal!=null && portal.isSpawned() && !portal.isDead()
  && portal.getWorldId()==bot.getWorldId() && portal.getInstanceId()==bot.getInstanceId()
  && portal.getController() instanceof RVController rift && rift.canPlayerBotEnter(bot);}
}
