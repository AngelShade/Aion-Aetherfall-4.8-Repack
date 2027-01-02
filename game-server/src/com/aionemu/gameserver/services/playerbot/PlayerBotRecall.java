package com.aionemu.gameserver.services.playerbot;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.services.ExchangeService;
import com.aionemu.gameserver.services.drop.DropService;
import com.aionemu.gameserver.utils.PositionUtil;

/** User-requested distance recall. Cancel native activity, retain custody/builds, resume FOLLOW. */
public final class PlayerBotRecall {
 static final double DISTANCE=60;
 private static final ThreadLocal<PlayerBotSession> CURRENT=new ThreadLocal<>();
 private static final Map<Integer,Long> RETRY=new ConcurrentHashMap<>();
 /** Per-session transient follow observation. New routes/owner motion cannot
  * renew it; only physical displacement or leaving ordinary follow can do so. */
 static final class FollowProgress {
  private PlayerBotNavigation.Point anchor;
  private long lastObserved,progressAt;
  private int world,instance;
  void clear(){anchor=null;lastObserved=progressAt=0;}
  boolean stalled(long now,int world,int instance,PlayerBotNavigation.Point physical,boolean following,long delay) {
   if(!following || delay<=0 || physical==null || !Float.isFinite(physical.x()) || !Float.isFinite(physical.y()) || !Float.isFinite(physical.z())){clear();return false;}
   if(anchor==null || this.world!=world || this.instance!=instance || now<lastObserved || now-lastObserved>2000
    || PositionUtil.getDistance(anchor.x(),anchor.y(),anchor.z(),physical.x(),physical.y(),physical.z())>=.75) {
    anchor=physical;this.world=world;this.instance=instance;progressAt=now;
   }
   lastObserved=now;
   return now-progressAt>=delay;
  }
 }
 static boolean recoverFollow(PlayerBotSession s) {
  // Unlike distance/manual recall this fallback must not withdraw from combat
  // or cancel native activity. The caller has already proved stalled following.
  if(!eligible(s) || !PlayerBotPartyBehavior.canRelocate(s))return false;
  try {
   if(!PlayerBotService.getInstance().relocate(s))return false;
   PlayerBotTravel.close(s);PlayerBotQuestSync.returnToOwner(s.bot());return true;
  } catch(RuntimeException error) {
   org.slf4j.LoggerFactory.getLogger(PlayerBotRecall.class).error("Companion {} stuck-follow regroup failed; normal following retained",s.bot().getName(),error);
   return false;
  }
 }
 static boolean eligible(PlayerBotSession s) {
  Player owner=s.owner(),bot=s.bot();
  return !s.closing() && owner.isOnline() && owner.isSpawned() && !owner.isDead() && owner.getWorldMapInstance()!=null
   && bot.isPlayerBot() && bot.getPlayerBotOwnerId()==owner.getObjectId()
   && PlayerBotTeams.same(owner,bot);
 }
 static boolean needed(double distance,boolean differentMap) { return differentMap || Double.isFinite(distance) && distance>DISTANCE; }
 static boolean recalling(PlayerBotSession s) { return CURRENT.get()==s; }
 public static boolean recalling(Player bot) { var s=CURRENT.get();return s!=null && s.bot()==bot; }
 static boolean scoped(PlayerBotSession s,BooleanSupplier transition) {
  if(!eligible(s))return false;
  var previous=CURRENT.get();CURRENT.set(s);
  try{return transition.getAsBoolean();}finally{if(previous==null)CURRENT.remove();else CURRENT.set(previous);}
 }
 static boolean dredgionRecallBlocked(boolean aboard,boolean differentMap,boolean started) {
  return aboard && !differentMap && !started;
 }
 static boolean recall(PlayerBotSession s) {
  if(dredgionRecallBlocked(PlayerBotBattlegroundPlay.aboardAny(s.bot()),PlayerBotTransfers.different(s.owner(),s.bot()),PlayerBotBattlegroundPlay.startedAny(s.bot())))
   throw new IllegalArgumentException("Companions cannot be summoned before the battleground doors open.");
  return scoped(s,()->{
   Player bot=s.bot();
   boolean recover=bot.isDead();
   if(recover && !PlayerBotRecovery.ready(s))return false;
   // Native exchange cancellation returns offers through existing custody guards.
   if(bot.isTrading())ExchangeService.getInstance().cancelExchange(bot);
   if(bot.isTrading())throw new IllegalArgumentException("The companion trade is still committing; retry Summon.");
   if(!eligible(s))return false;
   bot.getController().cancelCurrentSkill(null);bot.getController().cancelUseItem();
   bot.getObserveController().notifyMoveObservers();
   if(bot.isLooting())DropService.getInstance().closeDropList(bot,bot.getLootingNpcOid());
   s.order(PlayerBotRules.Order.FOLLOW);
   if(!PlayerBotService.getInstance().relocate(s))return false;
   // Do not resurrect at the old hazard, or on a refused landing.
   if(recover && bot.isDead())PlayerBotRecovery.revive(s);
   PlayerBotTravel.close(s);PlayerBotQuestSync.returnToOwner(bot);
   return true;
  });
 }
 static boolean automatic(PlayerBotSession s) {
  if(!eligible(s) || s.bot().isDead())return false;
  Player owner=s.owner(),bot=s.bot();
  if(dredgionRecallBlocked(PlayerBotBattlegroundPlay.aboardAny(bot),PlayerBotTransfers.different(owner,bot),PlayerBotBattlegroundPlay.startedAny(bot)))return false;
  if(!needed(PositionUtil.getDistance(owner,bot),PlayerBotTransfers.different(owner,bot)) && !RETRY.containsKey(bot.getObjectId()))return false;
  long now=System.currentTimeMillis();if(now<RETRY.getOrDefault(bot.getObjectId(),0L))return true;
  try {
   boolean moved=recall(s);if(moved)RETRY.remove(bot.getObjectId());else RETRY.put(bot.getObjectId(),now+2000);return true;
  } catch(RuntimeException error) {
   RETRY.put(bot.getObjectId(),now+3000);
   org.slf4j.LoggerFactory.getLogger(PlayerBotRecall.class).error("Companion {} recall retained for retry",bot.getName(),error);
   return true;
  }
 }
 static void schedulePostReleaseTeleport(Player bot) {
  if(bot!=null)RETRY.put(bot.getObjectId(),0L);
 }
 static void close(Player bot){RETRY.remove(bot.getObjectId());}
 private PlayerBotRecall(){}
}
