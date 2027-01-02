package com.aionemu.gameserver.services.playerbot;

import java.util.*;
import com.aionemu.gameserver.GameServer;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.model.EmotionType;
import com.aionemu.gameserver.model.Race;
import com.aionemu.gameserver.model.TaskId;
import com.aionemu.gameserver.model.gameobjects.Item;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.gameobjects.state.CreatureState;
import com.aionemu.gameserver.model.templates.item.ItemTemplate;
import com.aionemu.gameserver.model.templates.item.actions.*;
import com.aionemu.gameserver.network.aion.serverpackets.SM_EMOTION;
import com.aionemu.gameserver.restrictions.PlayerRestrictions;
import com.aionemu.gameserver.skillengine.SkillEngine;
import com.aionemu.gameserver.skillengine.effect.EffectType;
import com.aionemu.gameserver.skillengine.model.Skill;
import com.aionemu.gameserver.skillengine.model.SkillTemplate;
import com.aionemu.gameserver.skillengine.properties.FirstTargetAttribute;
import com.aionemu.gameserver.utils.PacketSendUtility;

/** Native item tasks and owner-requested companion item use through native item actions. */
public final class PlayerBotItemUse {
 private static final EffectType[] BLOCKED_EFFECTS = {
  EffectType.RETURN, EffectType.RETURNPOINT, EffectType.RECALLINSTANT, EffectType.ESCAPE,
  EffectType.RESURRECT, EffectType.RESURRECTBASE, EffectType.RESURRECTPOSITIONAL,
  EffectType.SUMMONBINDINGGROUPGATE, EffectType.TARGETTELEPORT
 };

 static boolean pause(Player bot, boolean interrupt) {
  if (!bot.getController().hasScheduledTask(TaskId.ITEM_USE)) return false;
  if (!interrupt) return true;
  // Abort the actual item observers. A synthetic MOVE also marks an unrelated
  // committed spell's StartMovingListener and makes move_casting fail at cast end.
  bot.getController().cancelUseItem();
  PlayerBotQuestItems.close(bot);
  return false;
 }

 /** Self-contained item actions that execute natively without a client selection window or teleporting the bot away. */
 static boolean safeSkill(SkillTemplate skill) {
  if (skill == null || skill.isPassive() || skill.isToggle() || skill.getProperties() == null
   || skill.getEffects() == null || skill.getEffects().getEffects().isEmpty()) return false;
  var first = skill.getProperties().getFirstTarget();
  if (first != FirstTargetAttribute.ME && first != FirstTargetAttribute.TARGETORME) return false;
  return !skill.hasAnyEffect(BLOCKED_EFFECTS);
 }

 static boolean safeAction(AbstractItemAction action) {
  if (action instanceof SkillUseAction sua) {
   return DataManager.SKILL_DATA != null && safeSkill(DataManager.SKILL_DATA.getSkillTemplate(sua.getSkillId()));
  }
  return action instanceof TitleAddAction
   || action instanceof EmotionLearnAction
   || action instanceof AnimationAddAction
   || action instanceof SkillLearnAction
   || action instanceof CraftLearnAction;
 }

 public static boolean usable(Player bot, Item item) {
  if (bot == null || item == null || item.getObjectId() <= 0 || item.getItemCount() <= 0
   || item.isEquipped() || item.getItemLocation() != 0) return false;
  ItemTemplate t = item.getItemTemplate();
  if (t == null || t.isKinah() || t.getActions() == null) return false;
  var actions = t.getActions().getItemActions();
  if (actions == null || actions.isEmpty()) return false;
  int min = t.getRequiredLevel(bot.getPlayerClass()), max = t.getMaxLevelRestrict(bot.getPlayerClass());
  var limits = t.getUseLimits();
  if (!t.isClassSpecific(bot.getPlayerClass()) || min < 0 || min > bot.getLevel() || (max > 0 && max < bot.getLevel())) return false;
  if (t.getRace() != Race.PC_ALL && t.getRace() != bot.getRace()) return false;
  if (limits != null && limits.getGenderPermitted() != null && limits.getGenderPermitted() != bot.getGender()) return false;
  for (var action : actions) if (!safeAction(action)) return false;
  return true;
 }

 public static String manualUse(Player owner, String name, int objectId) {
  var service = PlayerBotService.getInstance();
  var session = service.find(owner, name);
  synchronized (session) {
   if (!PlayerBotWarehouse.privateOwner(session))
    throw new IllegalArgumentException("You can only use items from your own companion's inventory.");
   if (session.closing())
    throw new IllegalArgumentException("The companion is waiting for dismissal or custody verification.");
   if (GameServer.isShuttingDownSoon())
    throw new IllegalArgumentException("Item use is unavailable during shutdown.");
   Player bot = session.bot();
   if (!owner.isOnline() || !owner.isSpawned() || !bot.isSpawned() || !bot.isPlaying())
    throw new IllegalArgumentException("Recruit this companion before using its items.");
   if (bot.isDead())
    throw new IllegalArgumentException(bot.getName() + " must be alive to use items.");
   if (bot.isCasting() || bot.isTrading() || bot.isLooting() || bot.getController().hasScheduledTask(TaskId.ITEM_USE)
    || bot.getFlightPath() != null || bot.isUsingFlightTransporterOrWindstream())
    throw new IllegalArgumentException("Wait until " + bot.getName() + " finishes its current action before using an item.");
   if (objectId <= 0)
    throw new IllegalArgumentException("Choose an item to use.");
   Item item = bot.getInventory().getItemByObjId(objectId);
   if (item == null)
    throw new IllegalArgumentException("That item is no longer in " + bot.getName() + "'s inventory.");
   if (!usable(bot, item))
    throw new IllegalArgumentException("That item cannot be used directly from the companion's inventory.");
   if (bot.hasCooldown(item))
    throw new IllegalArgumentException(item.getItemTemplate().getName() + " is currently on cooldown.");
   List<AbstractItemAction> actions = item.getItemTemplate().getActions().getItemActions();
   String itemName = item.getItemTemplate().getName();
   synchronized (bot.getMoveController()) {
    if (bot.getInventory().getItemByObjId(objectId) != item)
     throw new IllegalArgumentException("That item is no longer in " + bot.getName() + "'s inventory.");
    if (!PlayerRestrictions.canUseItem(bot, item, bot))
     throw new IllegalArgumentException(bot.getName() + " cannot use " + itemName + " right now.");
    var oldTarget = bot.getTarget();
    bot.setTarget(bot);
    try {
     bot.getMoveController().abortMove();
     if (bot.isInState(CreatureState.RESTING)) {
      bot.unsetState(CreatureState.RESTING);
      PacketSendUtility.broadcastPacketAndReceive(bot, new SM_EMOTION(bot, EmotionType.STAND));
     }
     for (var action : actions) {
      if (action instanceof SkillUseAction sua) {
       if (!sua.canActOn(bot, item, null, bot))
        throw new IllegalArgumentException(bot.getName() + " cannot use " + itemName + " right now.");
      } else if (!action.canAct(bot, item, null)) {
       throw new IllegalArgumentException(bot.getName() + " cannot use " + itemName + " right now.");
      }
     }
     bot.getMoveController().abortMove();
     if (bot.isProtectionActive())
      bot.getController().stopProtectionActiveTask();
     bot.getObserveController().notifyItemuseObservers(item);
     for (var action : actions) {
      if (action instanceof SkillUseAction sua) {
       Skill skill = SkillEngine.getInstance().getSkill(bot, sua.getSkillId(), sua.getLevel(), bot, item.getItemTemplate());
       if (skill == null)
        throw new IllegalArgumentException(bot.getName() + " cannot use " + itemName + " right now.");
       skill.setItemObjectId(item.getObjectId());
       skill.setClientHitTime(Math.max(0, Math.round(DataManager.MOTION_DATA.calculateAnimationTimeUntilFirstHit(bot, skill))));
       if (!skill.useSkill())
        throw new IllegalArgumentException(bot.getName() + " cannot use " + itemName + " right now.");
      } else {
       action.act(bot, item, null);
      }
     }
    } finally {
     bot.setTarget(oldTarget);
    }
   }
   return bot.getName() + " used " + itemName + ".";
  }
 }

 private PlayerBotItemUse() {}
}
