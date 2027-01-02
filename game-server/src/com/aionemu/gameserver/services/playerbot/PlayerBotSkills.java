package com.aionemu.gameserver.services.playerbot;

import static com.aionemu.gameserver.services.playerbot.PlayerBotRules.SkillKind.*;
import static com.aionemu.gameserver.skillengine.effect.EffectType.*;

import java.util.List;

import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.services.playerbot.PlayerBotRules.SkillKind;
import com.aionemu.gameserver.skillengine.model.SkillTemplate;
import com.aionemu.gameserver.skillengine.properties.FirstTargetAttribute;
import com.aionemu.gameserver.skillengine.properties.Properties;
import com.aionemu.gameserver.skillengine.properties.TargetRelationAttribute;

/** Reads learned Aion skills and their authoritative effect/target metadata. No WoW spell IDs. */
public final class PlayerBotSkills {
	public record Entry(SkillTemplate template, int level, SkillKind kind, float range) {}

	public static List<Entry> read(Player bot) {
		var unstacked = new java.util.ArrayList<Entry>();
		var bestByStack = new java.util.LinkedHashMap<String, Entry>();
		for (var entry : bot.getSkillList().getAllSkills()) {
			SkillTemplate t = DataManager.SKILL_DATA.getSkillTemplate(entry.getSkillId());
			if (t == null || t.isPassive() || t.isProvoked() || t.getProperties() == null
				|| PlayerBotSpiritmaster.obsoleteStarter(bot, t))
				continue;
			SkillKind kind = classify(bot, t);
			if (kind == UNSUPPORTED) continue;
			Properties p = t.getProperties();
			float range = p.getFirstTargetRange();
			if (p.getFirstTarget() == FirstTargetAttribute.ME && p.getTargetRelation() == TargetRelationAttribute.ENEMY)
				range = Math.max(range, Math.max(p.getEffectiveRange(), p.getEffectiveDist()));
			if (p.isAddWeaponRange())
				range += bot.getGameStats().getAttackRange().getCurrent() / 1000f;
			Entry next = new Entry(t, entry.getSkillLevel(), kind, Math.max(1, range));
			String stack = t.getStack();
			if (stack == null || stack.isBlank() || "NONE".equalsIgnoreCase(stack)) {
				unstacked.add(next);
			} else {
				// Keep only the highest learned rank per (stack, cooldownId) family so bots never pick obsolete lower ranks.
				bestByStack.merge(stack + ":" + t.getCooldownId(), next, PlayerBotSkills::higherRank);
			}
		}
		unstacked.addAll(bestByStack.values());
		// Different stacks, but effect 916601 makes these mutually exclusive.
		if (unstacked.stream().anyMatch(e -> e.template().getSkillId() == 1756))
			unstacked.removeIf(e -> "CL_BLESSOFROCK".equals(e.template().getStack()));
		unstacked.sort(java.util.Comparator.comparingInt(e -> e.template().getSkillId()));
		return List.copyOf(unstacked);
	}

	private static Entry higherRank(Entry a, Entry b) {
		if (b.template().getLvl() != a.template().getLvl())
			return b.template().getLvl() > a.template().getLvl() ? b : a;
		if (b.level() != a.level())
			return b.level() > a.level() ? b : a;
		return b.template().getSkillId() > a.template().getSkillId() ? b : a;
	}

	public static SkillKind classify(SkillTemplate t) {
		if (t.isCharge()) {
			SkillTemplate released = chargedTemplate(t);
			// Native ChargeSkill does not copy ground coordinates from its starting cast.
			return released == null || released == t || released.isCharge() || released.getProperties() == null
				|| released.getProperties().getFirstTarget() == FirstTargetAttribute.POINT ? UNSUPPORTED : classify(released);
		}
		Properties p = t.getProperties();
		if (p == null || t.getEffects() == null || p.getFirstTarget() == null)
			return UNSUPPORTED;
		if (p.getFirstTarget() == FirstTargetAttribute.TARGET_MYPARTY_NONVISIBLE)
			return UNSUPPORTED;
		// Travel, summons and shape changes require dedicated player/session adapters.
		if (t.hasAnyEffect(RETURN, RETURNPOINT, RECALLINSTANT, TARGETTELEPORT,
			SUMMONGROUPGATE, SUMMONBINDINGGROUPGATE, SUMMONHOUSEGATE, SHAPECHANGE, PETORDERUNSUMMON))
			return UNSUPPORTED;
		if (PlayerBotSkillAdapters.family(t) != PlayerBotSkillAdapters.Family.NONE) return PlayerBotSkillAdapters.classify(t);
		if (t.hasAnyEffect(DELAYEDSKILL)) return PlayerBotSkillAdapters.delayed(t);
		if (t.hasAnyEffect(com.aionemu.gameserver.skillengine.effect.EffectType.SUMMON))
			return p.getFirstTarget() == FirstTargetAttribute.ME ? SkillKind.SUMMON : UNSUPPORTED;
		if (t.hasAnyEffect(PETORDERUSEULTRASKILL)) {
			// Exclude self-sacrificing ultra orders (e.g. Command: Kamikaze) that dismiss the spirit mid-fight.
			boolean releasesPet = t.getEffects().getEffects().stream()
				.anyMatch(e -> e instanceof com.aionemu.gameserver.skillengine.effect.PetOrderUseUltraSkillEffect u && u.isRelease());
			return releasesPet ? UNSUPPORTED : PET_ORDER;
		}
		if (t.hasAnyEffect(RIDEROBOT)) return MODE;
		if (t.hasEvadeEffect() || t.hasAnyEffect(DISPEL, INVULNERABLEWING)) return RECOVERY;
		boolean hostile = p.getTargetRelation() == TargetRelationAttribute.ENEMY;
		if (hostile) {
			// Spiritmaster Fear skills carry a movement/resist statdown alongside Fear; keep pure Fear skills in CONTROL.
			if (t.hasAnyEffect(FEAR) && !PlayerBotEnemyUtility.damagePayload(t)) return CONTROL;
			if (t.hasAnyEffect(SPELLATTACK, SPELLATTACKINSTANT, SKILLATTACKINSTANT, SKILLATKDRAININSTANT,
				SPELLATKDRAIN, SPELLATKDRAININSTANT, DELAYEDSPELLATTACKINSTANT, HEALCASTORONATTACKED, BLEED, POISON, SIGNET, SIGNETBURST, CARVESIGNET,
				STATDOWN, DISPELBUFF, DISPELNPCBUFF, DISPELBUFFCOUNTERATK)) return DAMAGE;
			// A damage/rune skill may also alter hate (e.g. Assassin Ripclaw Strike).
			// Only pure threat actions belong to the tank-only taunt category.
			if (t.hasAnyEffect(HOSTILEUP, PROVOKER)) return TAUNT;
			return canInterrupt(t) || t.hasAnyEffect(ROOT, SNARE, BIND, BLIND, CURSE, SLOW, MAGICCOUNTERATK) ? CONTROL : UNSUPPORTED;
		}
		if (t.hasResurrectEffect()) return SkillKind.RESURRECT;
		if (t.hasAnyEffect(DISPELDEBUFF, DISPELDEBUFFMENTAL, DISPELDEBUFFPHYSICAL)) return CLEANSE;
		if (t.hasAnyEffect(HEALINSTANT, com.aionemu.gameserver.skillengine.effect.EffectType.HEAL, CASEHEAL)) return SkillKind.HEAL;
		if (t.hasAnyEffect(MPHEALINSTANT, MPHEAL)) return MANA;
		if (t.hasAnyEffect(SHIELD, MPSHIELD, LIMITEDREDUCEDAMAGE, PROTECT, ALWAYSDODGE, ALWAYSPARRY, ALWAYSBLOCK, ALWAYSRESIST)) return DEFENSE;
		return t.hasAnyEffect(STATUP, STATBOOST, WEAPONSTATUP, WEAPONSTATBOOST, AURA, BOOSTHEAL,
			BOOSTSPELLATTACK, BOOSTHATE, BOOSTSKILLCASTINGTIME, REFLECTOR, REBIRTH) ? BUFF : UNSUPPORTED;
	}

	/** Native class preparations and quest-authorized Mau extend ordinary effect classification. */
	public static SkillKind classify(Player bot, SkillTemplate template) {
		if (PlayerBotAethertech.applies(bot.getPlayerClass()) && PlayerBotAethertech.chargingActivation(template)) return BUFF;
		return questTransformationEligible(bot, template) ? BUFF : classify(template);
	}

	public static boolean questTransformation(Entry entry) {
		return questTransformation(entry.template());
	}

	static boolean questTransformation(SkillTemplate template) {
		return (template.getSkillId() == 872 || template.getSkillId() == 4610)
			&& !template.isPassive() && !template.isProvoked() && !template.isCharge()
			&& template.getProperties() != null && template.getEffects() != null
			&& template.getProperties().getFirstTarget() == FirstTargetAttribute.ME
			&& template.getProperties().getTargetRelation() == TargetRelationAttribute.FRIEND
			&& template.hasAnyEffect(SHAPECHANGE);
	}

	/** Re-query the registered handler; cached learned entries cannot authorize completed or disabled counters. */
	public static boolean questTransformationEligible(Player bot, SkillTemplate template) {
		if (!questTransformation(template) || !bot.isPlayerBot() || !bot.isSpawned() || bot.isDead()
			|| bot.isTransformed() || bot.getPlayerClass() != com.aionemu.gameserver.model.PlayerClass.RANGER
			|| !bot.getSkillList().isSkillPresent(template.getSkillId())) return false;
		int quest = template.getSkillId() == 872 ? 4924 : 3924;
		var state = bot.getQuestStateList().getQuestState(quest);
		if (state == null || state.getStatus() != com.aionemu.gameserver.questEngine.model.QuestStatus.START
			|| !PlayerBotQuestFeatures.enabled(quest)) return false;
		return PlayerBotQuestActions.custody(bot, quest).stream().anyMatch(action ->
			action.kind() == com.aionemu.gameserver.questEngine.model.QuestBotAction.Kind.SKILL
			&& action.targetId() == template.getSkillId() && PlayerBotQuestActions.items(bot, action));
	}

	public static SkillTemplate chargedTemplate(SkillTemplate start) {
		var condition = start.getSkillChargeCondition();
		if (condition == null || DataManager.SKILL_CHARGE_DATA == null) return null;
		var stages = DataManager.SKILL_CHARGE_DATA.getChargedSkillEntry(condition.getValue());
		if (stages == null || stages.getSkills() == null || stages.getSkills().isEmpty()) return null;
		return DataManager.SKILL_DATA.getSkillTemplate(stages.getSkills().getLast().getId());
	}

	public static SkillTemplate actualTemplate(Player bot, Entry entry) {
		if (questTransformation(entry) && !questTransformationEligible(bot, entry.template())) return null;
		if (entry.template().isCharge()) return chargedTemplate(entry.template());
		if (entry.kind() != PET_ORDER) return entry.template();
		if (bot.getSummon() == null || DataManager.PET_SKILL_DATA == null) return null;
		Integer id = DataManager.PET_SKILL_DATA.findPetOrderSkill(entry.template().getSkillId(), bot.getSummon().getNpcId());
		return id == null ? null : DataManager.SKILL_DATA.getSkillTemplate(id);
	}

	/** True for shock-break skills (Remove Shock) as opposed to long-CD invulnerability survival CDs. */
	static boolean isRemoveShock(SkillTemplate template) {
		return template != null && !template.hasAnyEffect(INVULNERABLEWING)
			&& (template.hasEvadeEffect() || template.hasAnyEffect(DISPEL) && template.getCooldown() <= 900);
	}
	/** Long survival immunity CDs (e.g. Invulnerable Wing) are saved for real HP danger, not routine staggers. */
	static boolean isMajorSurvival(SkillTemplate template) {
		return template != null && template.hasAnyEffect(INVULNERABLEWING);
	}
	public static boolean canInterrupt(SkillTemplate template) {
		return template.hasAnyEffect(SILENCE, STUN, SLEEP, FEAR, PARALYZE, STUMBLE, STAGGER);
	}

	public static boolean chainAvailable(Player bot, Entry entry) {
		var chain = entry.template().getChainCondition();
		return chain == null || chain.isAvailable(bot.getChainSkills());
	}

	public static boolean followUp(Entry entry) {
		var chain = entry.template().getChainCondition();
		return chain != null && chain.isFollowUp();
	}

	public static boolean canCleanse(Entry entry, com.aionemu.gameserver.model.gameobjects.Creature target) {
		return entry.template().getEffects().getEffects().stream()
			.filter(e -> e instanceof com.aionemu.gameserver.skillengine.effect.AbstractDispelEffect)
			.map(e -> (com.aionemu.gameserver.skillengine.effect.AbstractDispelEffect) e)
			.anyMatch(e -> target.getEffectController().canDispelDebuff(e, entry.level()));
	}

	/** Planning checks resources without paying them or advancing a chain. Native casting validates again. */
	public static boolean canPlan(Player bot, Entry entry, com.aionemu.gameserver.model.gameobjects.Creature target) {
		return canPlan(bot, entry, target, true);
	}
	static boolean canPlan(Player bot, Entry entry, com.aionemu.gameserver.model.gameobjects.Creature target, boolean checkPosition) {
		// A native private shop takes no actions; a merchant serving a traveller would otherwise mount its mech or draw its weapon again.
		if (PlayerBotRoadMerchants.serving(bot)) return false;
		if (questTransformation(entry) && (target != bot || !questTransformationEligible(bot, entry.template())
			|| bot.isSkillDisabled(entry.template()))) return false;
		var skill = com.aionemu.gameserver.skillengine.SkillEngine.getInstance().getSkillFor(bot, entry.template(), target);
		if (skill == null) return false;
		if (entry.kind() == PET_ORDER && actualTemplate(bot, entry) == null) return false;
		var counter = entry.template().getCounterSkill();
		if (counter != null && bot.getLastCounterSkill(counter) + 5000 < System.currentTimeMillis()) return false;
		var end = entry.template().getEndConditions();
		if (end != null && !end.canValidate(skill)) return false;
		var actions = entry.template().getActions();
		if (actions != null && actions.getActions().stream().anyMatch(a -> !a.canAct(skill))) return false;
		if (entry.template().getRideRobotCondition() != null && !bot.isInRobotMode()) return false;
		var start = entry.template().getStartconditions();
		if (start != null) for (var condition : start.getConditions()) {
			if (!checkPosition && (condition instanceof com.aionemu.gameserver.skillengine.condition.FrontCondition
				|| condition instanceof com.aionemu.gameserver.skillengine.condition.BackCondition)) continue;
			if (condition instanceof com.aionemu.gameserver.skillengine.condition.WeaponCondition
				|| condition instanceof com.aionemu.gameserver.skillengine.condition.LeftHandCondition
				|| condition instanceof com.aionemu.gameserver.skillengine.condition.FormCondition
				|| condition instanceof com.aionemu.gameserver.skillengine.condition.RaceCondition
				|| condition instanceof com.aionemu.gameserver.skillengine.condition.DpCondition
				|| condition instanceof com.aionemu.gameserver.skillengine.condition.AbnormalStateCondition
				|| condition instanceof com.aionemu.gameserver.skillengine.condition.TargetCondition
				|| condition instanceof com.aionemu.gameserver.skillengine.condition.OnFlyCondition
				|| condition instanceof com.aionemu.gameserver.skillengine.condition.NoFlyingCondition
				|| condition instanceof com.aionemu.gameserver.skillengine.condition.TargetFlyingCondition
				|| condition instanceof com.aionemu.gameserver.skillengine.condition.SelfFlyingCondition
				|| condition instanceof com.aionemu.gameserver.skillengine.condition.CombatCheckCondition
				|| condition instanceof com.aionemu.gameserver.skillengine.condition.FrontCondition
				|| condition instanceof com.aionemu.gameserver.skillengine.condition.BackCondition)
				if (!condition.validate(skill)) return false;
		}
		return true;
	}
	static boolean requiresBack(Entry entry) {
		return entry.template().getStartconditions() != null && entry.template().getStartconditions().getConditions().stream()
			.anyMatch(c -> c instanceof com.aionemu.gameserver.skillengine.condition.BackCondition);
	}

	private PlayerBotSkills() {}
}
