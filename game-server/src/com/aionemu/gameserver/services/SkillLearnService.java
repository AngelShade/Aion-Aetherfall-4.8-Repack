package com.aionemu.gameserver.services;

import com.aionemu.gameserver.configs.main.CustomConfig;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.model.PlayerClass;
import com.aionemu.gameserver.model.Race;
import com.aionemu.gameserver.model.animations.ActionAnimation;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.skill.PlayerSkillEntry;
import com.aionemu.gameserver.network.aion.serverpackets.SM_ACTION_ANIMATION;
import com.aionemu.gameserver.network.aion.serverpackets.SM_SKILL_LIST;
import com.aionemu.gameserver.network.aion.serverpackets.SM_SKILL_REMOVE;
import com.aionemu.gameserver.skillengine.SkillEngine;
import com.aionemu.gameserver.skillengine.model.SkillLearnTemplate;
import com.aionemu.gameserver.skillengine.model.SkillTemplate;
import com.aionemu.gameserver.utils.PacketSendUtility;

/**
 * @author ATracer, xTz, Neon
 */
public class SkillLearnService {

	public static final int CUSTOM_SKILL_MIN_ID = 5000;
	// Aion 4.8 client skill_base_client loader accepts Bucket 0 IDs strictly < 0x1a00 (0..6655).
	public static final int CUSTOM_SKILL_MAX_ID = 6655;
	public static final int CUSTOM_SKILL_ITEM_MIN_ID = 169950000;
	public static final int CUSTOM_SKILL_ITEM_MAX_ID = 169959999;
	private static final int LEGACY_CUSTOM_SKILL_MIN_ID = 55000;
	private static final int LEGACY_CUSTOM_SKILL_MAX_ID = 59999;

	public static boolean isCustomSkillId(int skillId) {
		return skillId >= CUSTOM_SKILL_MIN_ID && skillId <= CUSTOM_SKILL_MAX_ID;
	}

	public static boolean isCustomSkillItemId(int itemId) {
		return itemId >= CUSTOM_SKILL_ITEM_MIN_ID && itemId <= CUSTOM_SKILL_ITEM_MAX_ID;
	}

	private static boolean isLegacyCustomSkillId(int skillId) {
		return skillId >= LEGACY_CUSTOM_SKILL_MIN_ID && skillId <= LEGACY_CUSTOM_SKILL_MAX_ID;
	}

	public static boolean isDisabledOrOrphanedCustomSkillId(int skillId) {
		if (isCustomSkillId(skillId) && !CustomConfig.ENABLE_AION2_SKILLS)
			return true;
		return (isCustomSkillId(skillId) || isLegacyCustomSkillId(skillId))
			&& (DataManager.SKILL_DATA == null || DataManager.SKILL_DATA.getSkillTemplate(skillId) == null);
	}

	/**
	 * Removes orphaned or disabled custom/legacy skill entries so stale DB rows
	 * never crash passive activation or enter-world packets.
	 */
	public static void pruneOrphanedCustomSkills(Player player) {
		for (PlayerSkillEntry entry : player.getSkillList().getAllSkills()) {
			int skillId = entry.getSkillId();
			if (isDisabledOrOrphanedCustomSkillId(skillId)) {
				player.getSkillList().removeSkill(skillId);
			}
		}
	}

	public static void onLearnSkill(Player player, int skillId, int skillLevel, boolean isNew) {
		PlayerSkillEntry skill = player.getSkillList().getSkillEntry(skillId);
		if (skill.isProfessionSkill())
			com.aionemu.gameserver.services.playerbot.PlayerBotCollectionRenown.markChanged(player);
		if (skill.isProfessionSkill())
			switch (skillLevel) {
				case 1, 100, 200, 300, 400, 450, 500 -> {
					if (skillLevel != 1 || skill.isCraftingSkill()) // exclude lvl 1 tapping skills
						PacketSendUtility.broadcastPacket(player, new SM_ACTION_ANIMATION(player.getObjectId(), ActionAnimation.CRAFT_LEVEL_UP), true);
				}
			}
		if (player.getEffectController() != null) { // null on character creation
			if (player.isSpawned())
				sendPacket(player, skill, isNew);
			SkillTemplate skillTemplate = DataManager.SKILL_DATA.getSkillTemplate(skillId);
			if (skillTemplate.isPassive())
				SkillEngine.getInstance().applyEffectDirectly(skillTemplate, skillLevel, player, player);
			if (skill.isProfessionSkill() && (skill.getSkillLevel() == 399 || skill.getSkillLevel() == 499))
				player.getController().updateNearbyQuests();
		}
		if (skill.isCraftingSkill() || skill.isMorphSkill())
			RecipeService.autoLearnRecipes(player, skillId, skillLevel);
	}

	private static void sendPacket(Player player, PlayerSkillEntry skill, boolean isNew) {
		if (skill.isProfessionSkill()) {
			if (skill.isTappingSkill())
				PacketSendUtility.sendPacket(player, new SM_SKILL_LIST(skill, isNew ? 1330004 : 1330005));
			else
				PacketSendUtility.sendPacket(player, new SM_SKILL_LIST(skill, isNew ? 1330061 : 1330064));
		} else if (isNew)
			PacketSendUtility.sendPacket(player,
				new SM_SKILL_LIST(skill, skill.isStigmaSkill() ? skill.isLinkedStigmaSkill() ? 1402891 : 1300401 : 1300050));
		else
			PacketSendUtility.sendPacket(player, new SM_SKILL_LIST(skill, 0));
	}

	/**
	 * Adds all missing skills and recipes that can be auto-learned for the given level range.
	 */
	public static void learnNewSkills(Player player, int fromLevel, int toLevel) {
		PlayerClass playerClass = player.getCommonData().getPlayerClass();
		PlayerClass playerStartClass = playerClass.isStartingClass() ? null : playerClass.getStartingClass();
		for (int level = toLevel; level >= fromLevel; level--) { // reversed order to add only the highest of each skill (more efficient)
			if (level < 10 && playerStartClass != null) // add missing start class skills if already switched class
				autoLearnSkills(player, level, playerStartClass, player.getRace());
			autoLearnSkills(player, level, playerClass, player.getRace());
		}

		// upgrade human gathering to daeva essence tapping
		if (toLevel >= 10 && player.getCommonData().isDaeva() && player.getSkillList().isSkillPresent(30001)) {
			if (!player.getSkillList().isSkillPresent(30002))
				player.getSkillList().addSkill(player, 30002, player.getSkillList().getSkillLevel(30001));
			removeSkill(player, 30001);
		}
	}

	public static void learnTemporarySkill(Player player, int skillId, int skillLevel) {
		player.getSkillList().addTemporarySkill(player, skillId, skillLevel);
	}

	/**
	 * Adds auto-learned skills to the player, according to the specified level, class and race.
	 */
	private static void autoLearnSkills(Player player, int level, PlayerClass playerClass, Race playerRace) {
		for (SkillLearnTemplate template : DataManager.SKILL_TREE_DATA.getTemplatesFor(playerClass, level, playerRace)) {
			if (!template.isAutolearn())
				continue;
			if (!CustomConfig.ENABLE_AION2_SKILLS && isCustomSkillId(template.getSkillId()))
				continue;
			if (template.getSkillId() == 30001 && !playerClass.isStartingClass()) // no human gathering for main classes
				continue;

			player.getSkillList().addSkill(player, template.getSkillId(), template.getSkillLevel());
		}
	}

	/**
	 * Prunes orphaned/disabled custom/legacy skills and, when Aion 2 custom skills are enabled,
	 * grants missing custom auto-learn skills ({@link #CUSTOM_SKILL_MIN_ID}..{@link #CUSTOM_SKILL_MAX_ID})
	 * on login so existing characters receive newly added custom skills without altering base skills.
	 */
	public static void learnMissingCustomAutoLearnSkills(Player player) {
		pruneOrphanedCustomSkills(player);
		if (!CustomConfig.ENABLE_AION2_SKILLS)
			return;
		PlayerClass playerClass = player.getCommonData().getPlayerClass();
		PlayerClass playerStartClass = playerClass.isStartingClass() ? null : playerClass.getStartingClass();
		Race playerRace = player.getRace();
		for (int level = player.getLevel(); level >= 1; level--) {
			if (level < 10 && playerStartClass != null)
				autoLearnCustomSkills(player, level, playerStartClass, playerRace);
			autoLearnCustomSkills(player, level, playerClass, playerRace);
		}
	}

	private static void autoLearnCustomSkills(Player player, int level, PlayerClass playerClass, Race playerRace) {
		for (SkillLearnTemplate template : DataManager.SKILL_TREE_DATA.getTemplatesFor(playerClass, level, playerRace)) {
			if (!template.isAutolearn() || !isCustomSkillId(template.getSkillId()))
				continue;
			if (!player.getSkillList().isSkillPresent(template.getSkillId()))
				player.getSkillList().addSkill(player, template.getSkillId(), template.getSkillLevel());
		}
	}

	public static void learnSkillBook(Player player, int skillId) {
		if (!CustomConfig.ENABLE_AION2_SKILLS && isCustomSkillId(skillId))
			return;
		for (SkillLearnTemplate skill : DataManager.SKILL_TREE_DATA.getSkillsForSkill(skillId, player.getPlayerClass(), player.getRace(),
			player.getLevel()))
			player.getSkillList().addSkill(player, skillId, skill.getSkillLevel());
	}

	public static boolean removeSkill(Player player, int skillId) {
		PlayerSkillEntry skill = player.getSkillList().getSkillEntry(skillId);
		if (skill != null) {
			SkillTemplate skillTemplate = DataManager.SKILL_DATA.getSkillTemplate(skillId);
			if (skillTemplate != null && (skillTemplate.isPassive() || skillTemplate.isToggle() || skillTemplate.isDeityAvatar()
				|| (skillTemplate.getStack() != null && skillTemplate.getStack().startsWith("WS_"))))
				player.getEffectController().removeEffect(skillId);
			player.getSkillList().removeSkill(skillId);
			PacketSendUtility.sendPacket(player, new SM_SKILL_REMOVE(skill));
			return true;
		}
		return false;
	}
}
