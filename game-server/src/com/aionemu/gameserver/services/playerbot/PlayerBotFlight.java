/* Leader flight-state mirroring adapted from mod-playerbots MovementActions.cpp,
 * revision 037c01418b5d01506917a3db9b44fd56ac5f965c. GPL-2.0-or-later.
 * Upstream attribution: third-party/playerbots/AUTHORS.md. Aion flight APIs are local. */
package com.aionemu.gameserver.services.playerbot;

import com.aionemu.gameserver.geoEngine.collision.IgnoreProperties;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.services.playerbot.PlayerBotRules.Order;
import com.aionemu.gameserver.utils.PositionUtil;
import com.aionemu.gameserver.world.geo.GeoService;

public final class PlayerBotFlight {
 public static boolean followsGlidingOwner(Player bot,Player owner) {
  return com.aionemu.gameserver.configs.main.PlayerBotConfig.COMPANION_GLIDE_FOLLOW
   && bot.isPlayerBot() && owner!=null && bot.getPlayerBotOwnerId()==owner.getObjectId()
   && owner.isOnline() && owner.isSpawned() && !owner.isDead() && owner.isInGlidingState()
   && PlayerBotTeams.same(owner,bot) && owner.getWorldId()==bot.getWorldId() && owner.getInstanceId()==bot.getInstanceId()
   && PositionUtil.isInRange(owner,bot,60);
 }
 public static boolean followsFlyingOwner(Player bot) {
  if(!bot.isPlayerBot())return false;
  var owner=com.aionemu.gameserver.world.World.getInstance().getPlayer(bot.getPlayerBotOwnerId());
  return owner!=null && owner.isOnline() && owner.isSpawned() && owner.isInFlyingState() && PlayerBotTeams.same(owner,bot) && owner.getWorldId()==bot.getWorldId() && owner.getInstanceId()==bot.getInstanceId()
   && PositionUtil.isInRange(owner,bot,60);
 }
 enum Transition { NONE, TAKE_OFF, GLIDE, LAND }
 static Transition transition(boolean follow, boolean ownerFlying, boolean ownerGliding, boolean botFlying, boolean botGliding, boolean grounded) {
  if (!follow) return Transition.NONE;
  if (ownerGliding && !botGliding) return Transition.GLIDE;
  if (ownerFlying && !ownerGliding && (!botFlying || botGliding)) return Transition.TAKE_OFF;
  if (!ownerFlying && (botFlying || botGliding) && grounded) return Transition.LAND;
  return Transition.NONE;
 }
 static void synchronize(Player owner, Player bot, Order order) {
  // Ship movement follows deck paths and native portals. A glide launched at
  // the owner's lip can start on the wrong side of it for a formation slot.
  if (PlayerBotDredgion.aboard(bot)) return;
  if (bot.isDead() || !bot.canPerformMove() || bot.isTrading() || bot.isLooting() || owner.isUsingFlightTransporterOrWindstream()
   || owner.getWorldId()!=bot.getWorldId() || owner.getInstanceId()!=bot.getInstanceId()
   || bot.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController mover && mover.ridingPlatform()) return;
  boolean follow=order==Order.FOLLOW || order==Order.PASSIVE;
  if(bot.isCasting()) {
   if(!follow || !followsGlidingOwner(bot,owner))return;
   bot.getController().cancelCurrentSkill(null);
  }
  float ground = GeoService.getInstance().getZ(bot.getWorldId(), bot.getX(), bot.getY(), bot.getZ(), bot.getInstanceId());
  boolean grounded = Float.isFinite(ground) && Math.abs(bot.getZ() - ground) <= 1.5;
  switch (transition(follow, owner.isFlying(), owner.isInGlidingState(), bot.isInFlyingState(), bot.isInGlidingState(), grounded)) {
   case TAKE_OFF -> {
    if(bot.isInFlyingState() && bot.isInGlidingState()) { bot.getFlyController().onStopGliding(); break; }
    if (bot.getLifeStats().getCurrentFp() > 0 && bot.getFlyReuseTime() <= System.currentTimeMillis()) {
     bot.getMoveController().abortMove();
     if (bot.isInGlidingState()) bot.getFlyController().onStopGliding();
     if (!bot.getFlyController().startFly(true, false)) PlayerBotQuestSync.notice(bot, "I cannot take off here under my character's flight rules.", "flight", 30000);
    }
   }
   case GLIDE -> {
    if (bot.getLifeStats().getCurrentFp() > 0) {
     bot.getMoveController().abortMove();
     if (bot.getFlyController().switchToGlidingFollowing(owner)) {
      if(bot.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController mover)mover.onGlideStarted();
      com.aionemu.gameserver.utils.PacketSendUtility.broadcastToSightedPlayers(bot,
       new com.aionemu.gameserver.network.aion.serverpackets.SM_EMOTION(bot, com.aionemu.gameserver.model.EmotionType.START_GLIDE), true);
     }
    }
   }
   case LAND -> { bot.getMoveController().abortMove(); bot.getFlyController().endFly(true); }
   default -> { }
  }
 }
 static PlayerBotNavigation.Point step(PlayerBotNavigation.Point from, PlayerBotNavigation.Point to, float distance) {
  double length = PositionUtil.getDistance(from.x(), from.y(), from.z(), to.x(), to.y(), to.z());
  if (!Double.isFinite(length) || !Float.isFinite(distance) || distance <= 0 || length < 0.01) return null;
  float ratio = (float) Math.min(1, distance / length);
  return new PlayerBotNavigation.Point(from.x() + (to.x() - from.x()) * ratio, from.y() + (to.y() - from.y()) * ratio, from.z() + (to.z() - from.z()) * ratio);
 }
 static boolean move(Creature bot, float x, float y, float z, java.util.List<PlayerBotHazards.Area> hazards) {
  return move(bot, x, y, z, hazards, IgnoreProperties.ANY_RACE);
 }
 static boolean move(Creature bot, float x, float y, float z, java.util.List<PlayerBotHazards.Area> hazards, IgnoreProperties ignore) {
  var from = new PlayerBotNavigation.Point(bot.getX(), bot.getY(), bot.getZ());
  IgnoreProperties effIgnore = ignore == null ? IgnoreProperties.ANY_RACE : ignore;
  float horizon = Math.max(6, bot.getGameStats().getMovementSpeedFloat() * 2f);
  var next = step(from, new PlayerBotNavigation.Point(x, y, z), horizon);
  if (next == null) { bot.getMoveController().abortMove(); return false; }
  if (!clearAir(bot, from, next, hazards, effIgnore)) {
   next = steerAirFallback(bot, from, x, y, z, horizon, hazards, effIgnore);
   if (next == null) { bot.getMoveController().abortMove(); return false; }
  }
  byte heading = Math.hypot(next.x() - bot.getX(), next.y() - bot.getY()) < 0.05 ? bot.getHeading()
   : (byte) Math.floorMod((int) Math.round(Math.toDegrees(Math.atan2(next.y() - bot.getY(), next.x() - bot.getX())) / 3), 120);
  bot.getMoveController().setNewDirection(next.x(), next.y(), next.z(), heading);
  bot.getMoveController().startMovingToDestination();
  return true;
 }
 private static boolean clearAir(Creature bot, PlayerBotNavigation.Point from, PlayerBotNavigation.Point next,
  java.util.List<PlayerBotHazards.Area> hazards, IgnoreProperties ignore) {
  return next != null && Float.isFinite(next.x()) && Float.isFinite(next.y()) && Float.isFinite(next.z())
   && GeoService.getInstance().canSee(bot, next.x(), next.y(), next.z(), ignore)
   && GeoService.getInstance().validatePlayerBotHeightSegment(bot.getWorldId(), bot.getInstanceId(),
    new com.aionemu.gameserver.geoEngine.math.Vector3f(from.x(), from.y(), from.z()),
    new com.aionemu.gameserver.geoEngine.math.Vector3f(next.x(), next.y(), next.z()))
   && hasRegion(bot.getWorldId(), bot.getInstanceId(), next.x(), next.y(), next.z())
   && PlayerBotHazards.safePath(from, next, hazards);
 }
 /** 3D climb and lateral steering fallback when the straight air ray hits a fortress tower, wall or cliff. */
 private static PlayerBotNavigation.Point steerAirFallback(Creature bot, PlayerBotNavigation.Point from,
  float gx, float gy, float gz, float horizon, java.util.List<PlayerBotHazards.Area> hazards, IgnoreProperties ignore) {
  double dx = gx - from.x(), dy = gy - from.y();
  double baseAngle = Math.hypot(dx, dy) > 0.1 ? Math.atan2(dy, dx) : Math.toRadians(bot.getHeading() * 3);
  float stepLen = Math.min(horizon, 8f);
  // 1) Climb over obstacles ahead (+4 m / +8 m forward-up, then straight up +6 m).
  float[][] climbs = {
   { from.x() + (float) (Math.cos(baseAngle) * stepLen), from.y() + (float) (Math.sin(baseAngle) * stepLen), from.z() + 4f },
   { from.x() + (float) (Math.cos(baseAngle) * (stepLen * 0.5f)), from.y() + (float) (Math.sin(baseAngle) * (stepLen * 0.5f)), from.z() + 8f },
   { from.x(), from.y(), from.z() + 6f }
  };
  for (float[] c : climbs) {
   var cand = new PlayerBotNavigation.Point(c[0], c[1], c[2]);
   if (clearAir(bot, from, cand, hazards, ignore)) return cand;
  }
  // 2) Lateral detours (+/-45 deg, +/-90 deg), level first then +4 m climb.
  double[] yawOffsets = { Math.PI / 4, -Math.PI / 4, Math.PI / 2, -Math.PI / 2 };
  for (float dz : new float[] { 0f, 4f }) {
   for (double yaw : yawOffsets) {
    double a = baseAngle + yaw;
    var cand = new PlayerBotNavigation.Point(
     from.x() + (float) (Math.cos(a) * stepLen),
     from.y() + (float) (Math.sin(a) * stepLen),
     from.z() + dz);
    if (clearAir(bot, from, cand, hazards, ignore)) return cand;
   }
  }
  return null;
 }
 private static boolean hasRegion(int worldId, int instanceId, float x, float y, float z) {
  var map = com.aionemu.gameserver.world.World.getInstance().getWorldMap(worldId);
  if (map == null) return false;
  var instance = map.getWorldMapInstance(instanceId);
  return instance != null && instance.getRegion(x, y, z) != null;
 }
 private PlayerBotFlight() {}
}
