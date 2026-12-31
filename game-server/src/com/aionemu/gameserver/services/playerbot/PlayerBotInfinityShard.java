package com.aionemu.gameserver.services.playerbot;

import java.util.Comparator;
import java.util.List;
import java.util.function.BooleanSupplier;

import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.skillengine.model.SkillTemplate;
import com.aionemu.gameserver.utils.PositionUtil;

import static com.aionemu.gameserver.services.playerbot.PlayerBotEngine.*;
import static com.aionemu.gameserver.services.playerbot.PlayerBotRules.*;

/** Native Infinity Shard (Hyperion 12-man raid) encounter adapter. */
final class PlayerBotInfinityShard {

	static final int MAP = 300800000;
	static final int HYPERION = 231073;

	static final int SHIELD_OPENING = 21254;
	static final int SHIELD_PHASE = 21253;
	static final int SHIELD_GENERATOR = 21371;

	static final int RESONATOR_MIN = 231092;
	static final int RESONATOR_MAX = 231095;
	static final int TURRET = 231102;
	static final int ANCIENT_TYRHUND = 231103;
	static final int IDE_POOL = 231104;
	static final int CENTER_BARRIER = 730741;

	private record MechanicAction(String name, BooleanSupplier useful, BooleanSupplier execution) implements Action {
		@Override public boolean isUseful() { return useful.getAsBoolean(); }
		@Override public boolean isPossible() { return true; }
		@Override public boolean execute() { return execution.getAsBoolean(); }
	}

	static boolean isGenerator(int npcId) {
		return npcId == 231074 || npcId == 231078 || npcId == 231082 || npcId == 231086;
	}

	static boolean isGeneratorGuard(int npcId) {
		return npcId == 231083 || npcId == 231087 || npcId == 231079 || npcId == 231075;
	}

	static boolean isResonator(int npcId) {
		return npcId >= RESONATOR_MIN && npcId <= RESONATOR_MAX;
	}

	static boolean isMedicAdd(int npcId) {
		return npcId == 231098 || npcId == 231101;
	}

	static boolean isCombatAdd(int npcId) {
		return npcId == 231096 || npcId == 231097 || npcId == 231099 || npcId == 231100;
	}

	static boolean isPermanentChargeSkill(int skillId) {
		return skillId == 21258 || skillId == 21382 || skillId == 21384 || skillId == 21416;
	}

	static boolean isTempBuffSkill(int skillId) {
		return skillId == 21257 || skillId == 21381 || skillId == 21383;
	}

	static boolean scenery(Npc npc) {
		return npc.getWorldId() == MAP && sceneryId(npc.getNpcId());
	}

	static boolean sceneryId(int npcId) {
		return npcId == IDE_POOL || npcId == CENTER_BARRIER;
	}

	static boolean shielded(int npcId, boolean hasGeneratorField, boolean hasOpeningField, boolean hasPhaseField) {
		if (npcId == HYPERION) return hasOpeningField || hasPhaseField;
		if (isGenerator(npcId) || isResonator(npcId)) return hasGeneratorField;
		return false;
	}

	static boolean shielded(Npc npc) {
		if (npc.getEffectController() == null) return false;
		var ec = npc.getEffectController();
		return shielded(npc.getNpcId(), ec.hasAbnormalEffect(SHIELD_GENERATOR), ec.hasAbnormalEffect(SHIELD_OPENING), ec.hasAbnormalEffect(SHIELD_PHASE));
	}

	static boolean attackable(Npc npc) {
		return npc.getWorldId() != MAP || !sceneryId(npc.getNpcId()) && !shielded(npc);
	}

	static boolean allowsAttack(Creature actor, Npc npc) {
		return npc.getWorldId() != MAP || attackable(npc);
	}

	static boolean allowsSkill(Creature actor, Npc npc, SkillTemplate skill) {
		if (npc.getWorldId() != MAP || allowsAttack(actor, npc)) return true;
		if (sceneryId(npc.getNpcId())) return false;
		// Keep pure taunt available so tanks hold Hyperion during 21253 Ide Aetheric Field; block damage/DoTs on shielded targets.
		return npc.getNpcId() == HYPERION && PlayerBotEncounters.pureTauntOrDispel(skill, true, false);
	}

	private static boolean engaged(Npc npc, List<Player> party) {
		return party.stream().anyMatch(p -> npc.getAggroList().isHating(p)
			|| p.getSummon() != null && npc.getAggroList().isHating(p.getSummon()));
	}

	static boolean mechanicEnemy(Player bot, Npc npc, List<Player> party) {
		if (bot.getWorldId() != MAP || npc.getWorldMapInstance() != bot.getWorldMapInstance()
			|| npc.isDead() || sceneryId(npc.getNpcId()) || shielded(npc)
			|| !PlayerBotTargetEligibility.visible(bot, npc)) return false;
		int id = npc.getNpcId();
		boolean encounterNpc = isResonator(id) || isGenerator(id) || isGeneratorGuard(id)
			|| isMedicAdd(id) || isCombatAdd(id) || id == ANCIENT_TYRHUND || id == TURRET;
		if (!encounterNpc) return false;
		// Do not auto-pull unengaged generators or guards sitting on another platform across the abyss.
		if ((isGenerator(id) || isGeneratorGuard(id)) && !engaged(npc, party)
			&& party.stream().noneMatch(p -> Math.abs(p.getZ() - npc.getZ()) <= 8 && PositionUtil.isInRange(p, npc, 25)))
			return false;
		boolean[] active = { false };
		bot.getKnownList().forEachNpc(other -> {
			if (active[0] || other.isDead() || !other.isSpawned() || other.getWorldMapInstance() != bot.getWorldMapInstance()) return;
			int oid = other.getNpcId();
			if ((oid == HYPERION || isGenerator(oid) || isGeneratorGuard(oid) || isMedicAdd(oid) || isCombatAdd(oid) || oid == ANCIENT_TYRHUND)
				&& engaged(other, party)) active[0] = true;
		});
		return active[0];
	}

	static int priority(int npcId, boolean isShielded, boolean isTank) {
		if (sceneryId(npcId) || isShielded) return Integer.MAX_VALUE;
		if (isTank && npcId == HYPERION) return -1;
		if (isResonator(npcId)) return 0;
		if (isGenerator(npcId)) return 1;
		if (isGeneratorGuard(npcId)) return 2;
		if (isMedicAdd(npcId)) return 3;
		if (isCombatAdd(npcId)) return 4;
		if (npcId == ANCIENT_TYRHUND) return 5;
		if (npcId == TURRET) return 6;
		if (npcId == HYPERION) return 7;
		return Integer.MAX_VALUE;
	}

	private static int resonatorCastRank(Npc npc) {
		if (!isResonator(npc.getNpcId())) return 2;
		var cast = npc.getCastingSkill();
		if (cast == null || cast.getSkillTemplate() == null) return 2;
		int sid = cast.getSkillTemplate().getSkillId();
		return isPermanentChargeSkill(sid) ? 0 : isTempBuffSkill(sid) ? 1 : 2;
	}

	static Npc target(Player bot, Role role, int focus, List<Npc> enemies) {
		if (bot.getWorldId() != MAP || focus != 0) return null;
		boolean isTank = role == Role.TANK;
		return enemies.stream()
			.filter(n -> priority(n.getNpcId(), shielded(n), isTank) != Integer.MAX_VALUE)
			.min(Comparator.comparingInt((Npc n) -> priority(n.getNpcId(), shielded(n), isTank))
				.thenComparingInt(PlayerBotInfinityShard::resonatorCastRank)
				.thenComparingInt(n -> n.getLifeStats().getCurrentHp())
				.thenComparingDouble(n -> PositionUtil.getDistance(bot, n))
				.thenComparingInt(Npc::getObjectId))
			.orElse(null);
	}

	private static boolean holdsHyperion(Player bot, Npc npc) {
		return npc.getNpcId() == HYPERION && !npc.isDead() && !sceneryId(npc.getNpcId())
			&& (attackable(npc) || npc.getEffectController() != null && npc.getEffectController().hasAbnormalEffect(SHIELD_PHASE)
				|| npc.getTarget() == bot);
	}

	static Trigger positioning(PlayerBotSession session, PlayerBotNavigation navigation, List<Npc> enemies) {
		Player bot = session.bot();
		// Hyperion deals 4.5x damage beyond 10m and 1.5x beyond 4m (HyperionAI.modifyOwnerDamage); keep tanks in melee contact even during 21253 shield.
		if (bot.getWorldId() != MAP || session.closing() || bot.isDead() || session.combatRole() != Role.TANK) return null;
		Npc hyperion = enemies.stream().filter(n -> holdsHyperion(bot, n)).findFirst().orElse(null);
		if (hyperion == null || PositionUtil.isInRange(bot, hyperion, 4, false)) return null;
		return new Trigger(() -> true, new MechanicAction("close to melee contact with Hyperion",
			() -> !session.closing() && !bot.isDead() && hyperion.isSpawned() && holdsHyperion(bot, hyperion)
				&& !PositionUtil.isInRange(bot, hyperion, 4, false),
			() -> navigation.approach(hyperion, 2.5f)), () -> ENCOUNTER + 5);
	}

	private PlayerBotInfinityShard() {}
}
