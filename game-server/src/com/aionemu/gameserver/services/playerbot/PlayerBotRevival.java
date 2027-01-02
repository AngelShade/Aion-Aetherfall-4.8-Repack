package com.aionemu.gameserver.services.playerbot;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import com.aionemu.gameserver.model.EmotionType;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.gameobjects.state.CreatureState;
import com.aionemu.gameserver.network.aion.serverpackets.SM_EMOTION;
import com.aionemu.gameserver.network.aion.serverpackets.SM_PLAYER_INFO;
import com.aionemu.gameserver.services.player.PlayerReviveService;
import com.aionemu.gameserver.utils.PacketSendUtility;

/** A headless companion must wait for death/rebirth animations like a real client. */
public final class PlayerBotRevival {
 static final long DEATH_DELAY = 2500, REVIVE_DELAY = 2000, INSTANCE_REZ_GRACE = 12_000;
 static final long WORLD_SELF_REZ_DELAY = 12_000, WORLD_RELEASE_DELAY = 35_000, COMPANION_RELEASE_DELAY = 180_000;
 static final class State { volatile long death, recovery;
  volatile boolean rapidDeath; }
 private static final Map<Integer, State> STATES = new ConcurrentHashMap<>();

 /** True while an alive same-team actor is actively casting a resurrect skill/stone on this corpse. */
 private static boolean resurrectionInProgress(Player bot) {
  var team = bot.getCurrentTeam();
  if (team == null) return false;
  for (Player member : team.getMembers()) {
   if (member == bot || member.isDead() || !member.isSpawned() || member.getWorldMapInstance() != bot.getWorldMapInstance()) continue;
   var cast = member.getCastingSkill();
   if (cast != null && cast.getFirstTarget() == bot && cast.getSkillTemplate() != null && cast.getSkillTemplate().hasResurrectEffect())
    return true;
  }
  return false;
 }

 static boolean shouldWaitForResurrect(long elapsedMs, boolean resurrectionInProgress) {
  return resurrectionInProgress && elapsedMs < INSTANCE_REZ_GRACE;
 }

 public static void beginRecovery(Player bot) {
  if (bot.isPlayerBot()) STATES.computeIfAbsent(bot.getObjectId(), id -> new State()).recovery = System.currentTimeMillis();
 }

 static boolean automaticRegroupReady(Player bot, long now) {
  if (!bot.isDead()) return true;
  State state = STATES.get(bot.getObjectId());
  return state != null && state.death != 0 && state.recovery == 0 && !state.rapidDeath
   && now - state.death >= DEATH_DELAY && !shouldWaitForResurrect(now - state.death, resurrectionInProgress(bot));
 }

 static boolean ready(Player bot) {
  long now = System.currentTimeMillis();
  State state = STATES.get(bot.getObjectId());
  if (bot.isDead()) {
   if (state == null) { state = new State(); STATES.put(bot.getObjectId(), state); }
   // A second death during recovery starts a fresh death animation window.
   if (state.death == 0 || state.recovery != 0) {
    // Repeated lethal landing during the resurrection animation: leave this
    // corpse for explicit Summon, normal release or a real resurrection.
    state.rapidDeath = state.recovery != 0 && now - state.recovery < REVIVE_DELAY;
    state.death = now; state.recovery = 0;
   }
   if (bot.getMoveController().isInMove()) bot.getMoveController().abortMove();
   if (now - state.death < DEATH_DELAY) return false;
   if (bot.getResStatus()) PlayerReviveService.skillRevive(bot);
   else if (bot.canUseRebirthRevive()) PlayerReviveService.rebirthRevive(bot);
   else if (bot.isSpawned() && (PlayerBotDredgion.aboard(bot) && PlayerBotDredgion.started(bot)
     || PlayerBotBattlegroundPlay.aboard(bot) && (PlayerBotBattlegroundPlay.started(bot)
      || bot.getWorldMapInstance().getInstanceHandler().getInstanceScore() != null
       && bot.getWorldMapInstance().getInstanceHandler().getInstanceScore().getInstanceProgressionType().isPreparing()))
     && bot.getWorldMapInstance().getInstanceHandler().allowInstanceRevive()) {
    if (shouldWaitForResurrect(now - state.death, resurrectionInProgress(bot))) return false;
    PlayerReviveService.instanceRevive(bot);
   }
   else if (bot.isSpawned() && !PlayerBotBattlegroundPlay.aboardAny(bot) && bot.getPosition() != null && bot.getWorldMapInstance() != null) {
    boolean autonomousWorld = bot.isWorldBot() && bot.getPlayerBotOwnerId() == 0;
    if (autonomousWorld) {
     boolean inSiege = PlayerBotSieges.activeParticipant(bot);
     boolean inAhserion = !inSiege && PlayerBotAhserion.activeParticipant(bot);
     var selfStone = !inSiege && !inAhserion && now - state.death >= WORLD_SELF_REZ_DELAY && bot.getInventory() != null ? bot.getSelfRezStone() : null;
     if (selfStone != null && !bot.hasCooldown(selfStone)) {
      PlayerReviveService.itemSelfRevive(bot);
      if (!bot.isDead()) PlayerBotService.getInstance().onAutonomousRelease(bot);
     } else if (inSiege) {
      if (now - state.death >= com.aionemu.gameserver.configs.main.PlayerBotConfig.PVP_SIEGE_RESPAWN_SECONDS * 1000L
       && !PlayerBotSieges.reviveAtRally(bot)) {
       if (bot.getKisk() != null && bot.getKisk().isActive()) PlayerReviveService.kiskRevive(bot);
       else PlayerReviveService.bindRevive(bot);
       if (!bot.isDead()) PlayerBotService.getInstance().onAutonomousRelease(bot);
      }
     } else if (inAhserion) {
      if (now - state.death >= com.aionemu.gameserver.configs.main.PlayerBotConfig.PVP_SIEGE_RESPAWN_SECONDS * 1000L
       && !PlayerBotAhserion.reviveAtStart(bot)) {
       PlayerReviveService.bindRevive(bot);
       if (!bot.isDead()) PlayerBotService.getInstance().onAutonomousRelease(bot);
      }
     } else if (now - state.death >= WORLD_RELEASE_DELAY
      && !com.aionemu.gameserver.services.dynamicevents.DynamicEventService.warden(bot)) {
      if (bot.getKisk() != null && bot.getKisk().isActive()) PlayerReviveService.kiskRevive(bot);
      else PlayerReviveService.bindRevive(bot);
      if (!bot.isDead()) PlayerBotService.getInstance().onAutonomousRelease(bot);
     }
    } else if (now - state.death >= COMPANION_RELEASE_DELAY) {
     if (bot.getKisk() != null && bot.getKisk().isActive()) PlayerReviveService.kiskRevive(bot);
     else if (bot.isInInstance()) PlayerReviveService.instanceRevive(bot);
     else PlayerReviveService.bindRevive(bot);
     if (!bot.isDead()) PlayerBotRecall.schedulePostReleaseTeleport(bot);
    }
   }
   if (!bot.isDead()) state.recovery = now;
   return false;
  }
  boolean corpse = bot.isInState(CreatureState.DEAD)
   || (bot.getState() & CreatureState.ANY_STANCE.getId()) == CreatureState.FLOATING_CORPSE.getId();
  if (state == null && !corpse) return true;
  if (state == null) { state = new State(); STATES.put(bot.getObjectId(), state); }
  if (state.recovery == 0) state.recovery = now;
  if (bot.getMoveController().isInMove()) bot.getMoveController().abortMove();
  if (now - state.recovery < REVIVE_DELAY) return false;
  refresh(bot);
  STATES.remove(bot.getObjectId());
  return true;
 }

 /** Refresh only an already living actor; never grant HP, revive rights or a build. */
 public static void refresh(Player bot) {
  if (!bot.isPlayerBot() || bot.isDead() || !bot.isSpawned()) return;
  if (bot.isInState(CreatureState.DEAD)) {
   bot.unsetState(CreatureState.DEAD); bot.setState(CreatureState.ACTIVE);
  }
  if ((bot.getState() & CreatureState.ANY_STANCE.getId()) == CreatureState.FLOATING_CORPSE.getId()) {
   bot.unsetState(CreatureState.FLOATING_CORPSE); bot.setState(CreatureState.ACTIVE);
  }
  bot.getKnownList().forEachPlayer(observer -> {
   if (observer.isOnline() && observer.getKnownList().sees(bot)) {
    PacketSendUtility.sendPacket(observer, new SM_PLAYER_INFO(bot, observer.isAggroIconTo(bot)));
    PacketSendUtility.sendPacket(observer, new SM_EMOTION(bot, EmotionType.RESURRECT));
   }
  });
 }
 static void close(Player bot) { STATES.remove(bot.getObjectId()); }
 private PlayerBotRevival() {}
}
