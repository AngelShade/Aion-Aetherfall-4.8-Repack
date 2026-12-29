package com.aionemu.gameserver.services.playerbot;

/** Match director phases, opening selection, and end-of-match objective scoring for a Dredgion party. */
final class PlayerBotDredgionTactics {
 enum Opening {
  CLEAR_LANE,
  RUSH_GRAVITY,
  BLOCK_OPPONENT
 }

 enum Phase {
  OPENING_ARMORY,
  LANE_PUSH,
  GRAVITY_RACE,
  DECK_SWEEP,
  CONTEST_INTERCEPT,
  CABIN_PUSH,
  CAPTAIN_FINISH,
  DEFEND_LEAD
 }

 static final long ENEMY_SIGHTING_TTL_MS=30_000L;
 static final int CONTEST_DEFICIT=500;
 private static final long LATE_WINDOW_MS=120_000;
 private static final long DEFEND_WINDOW_MS=300_000;

 static Opening opening(int draw,boolean canRush,boolean canBlock) {
  if(!canRush)return Opening.CLEAR_LANE;
  return switch(Math.floorMod(draw,canBlock ? 3 : 2)) {
   case 0 -> Opening.CLEAR_LANE;
   case 1 -> Opening.RUSH_GRAVITY;
   default -> Opening.BLOCK_OPPONENT;
  };
 }

 static Phase phase(int remainingMillis,int deficit,boolean ownArmoryAlive,boolean gravityAlive,
                    boolean captainAlive,boolean killerWins,boolean captainWins,
                    boolean enemySpotted,boolean enemyMidOrCabin,boolean enemyNearCaptain,
                    boolean teamReadyForCaptain) {
  return phase(remainingMillis,deficit,ownArmoryAlive,gravityAlive,captainAlive,killerWins,captainWins,
   enemySpotted,enemyMidOrCabin,enemyNearCaptain,teamReadyForCaptain,false);
 }

 static Phase phase(int remainingMillis,int deficit,boolean ownArmoryAlive,boolean gravityAlive,
                    boolean captainAlive,boolean killerWins,boolean captainWins,
                    boolean enemySpotted,boolean enemyMidOrCabin,boolean enemyNearCaptain,
                    boolean teamReadyForCaptain,boolean liveObjectiveWithin80m) {
  if(captainAlive && (killerWins && (teamReadyForCaptain || enemyNearCaptain) || !killerWins && captainWins))
   return Phase.CAPTAIN_FINISH;
  if(ownArmoryAlive && !enemyNearCaptain)
   return Phase.OPENING_ARMORY;
  boolean suppressIntercept=!enemyNearCaptain && liveObjectiveWithin80m;
  if(enemySpotted && !suppressIntercept && (deficit>=CONTEST_DEFICIT || enemyMidOrCabin || enemyNearCaptain))
   return Phase.CONTEST_INTERCEPT;
  if(gravityAlive)
   return Phase.GRAVITY_RACE;
  if(!killerWins && deficit<=-1000 && !captainAlive && remainingMillis>0 && remainingMillis<=DEFEND_WINDOW_MS)
   return Phase.DEFEND_LEAD;
  if(captainAlive && !killerWins && !captainWins)
   return Phase.DECK_SWEEP;
  if(!gravityAlive && (captainWins || killerWins || deficit>=0))
   return Phase.CABIN_PUSH;
  return deficit>0 ? Phase.DECK_SWEEP : Phase.LANE_PUSH;
 }

 static boolean bonusBossWanted(int shipMap,int deficit,int remainingMillis) {
  if(shipMap!=300210000 && shipMap!=300440000)return false;
  return deficit>-500 || late(remainingMillis);
 }

 static boolean late(long remainingMillis) {
  return remainingMillis>0 && remainingMillis<=LATE_WINDOW_MS;
 }

 /**
  * Rank objectives whose estimated approach fits the remaining time. A strict projected lead wins the
  * first comparison, with points per estimated second deciding between candidates in the same score position.
  */
 static double lateScore(int value,double seconds,int deficit,long remainingMillis) {
  if(!late(remainingMillis) || value<=0 || !Double.isFinite(seconds) || seconds<0 || seconds>=remainingMillis/1000d)return 0;
  double rate=value/(seconds+5);
  double efficiency=rate/(rate+100);
  return (value>deficit ? 1 : 0)+efficiency;
 }

 private PlayerBotDredgionTactics() {}
}
