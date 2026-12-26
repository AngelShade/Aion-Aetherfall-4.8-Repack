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

/** Native Sauro Supply Base key-room bosses, Ahuradim generators, Moriata anti-kite and Sheba adds adapter. */
final class PlayerBotSauroSupplyBase {

	static final int MAP = 301130000;

	static final int DRONE = 230843;
	static final int DRONE_ALERT_SKILL = 19498;
	static final int MYSTERY_BOX_KEY = 230847;

	static final int ROHUKA = 230849;
	static final int TESELIK = 230850;
	static final int KURMATA = 230851;
	static final int RANODIM = 230852;
	static final int MORIATA = 230853;
	static final int UTERUNERK = 230854;
	static final int SURKIHAN = 230855;
	static final int JARDARAKA = 230856;
	static final int AHURADIM = 230857;
	static final int SHEBA = 230858;

	static final int SHEBA_ADD = 284435; // Corrupted Danuar
	static final int SHEBA_CHANNELER = 284436; // Enslaved Danuar (useSkillAndDie)

	static final int AHURADIM_SHIELD_BUFF = 21191;
	static final int GENERATOR_CAST_SKILL = 21200;

	private record MechanicAction(String name, BooleanSupplier useful, BooleanSupplier execution) implements Action {
		@Override public boolean isUseful() { return useful.getAsBoolean(); }
		@Override public boolean isPossible() { return true; }
		@Override public boolean execute() { return execution.getAsBoolean(); }
	}

	static boolean isAhuradimGenerator(int npcId) {
		return npcId == 284437 || npcId == 284445 || npcId == 284446;
	}

	static boolean isBoss(int npcId) {
		return npcId >= ROHUKA && npcId <= SHEBA
			|| npcId >= 233255 && npcId <= 233258
			|| npcId == 233316 || npcId == 233317;
	}

	static boolean sceneryId(int npcId) {
		return npcId == SHEBA_CHANNELER || npcId == MYSTERY_BOX_KEY;
	}

	static boolean scenery(Npc npc) {
		return npc.getWorldId() == MAP && sceneryId(npc.getNpcId());
	}

	static boolean ahuradimShielded(Npc npc) {
		return npc.getNpcId() == AHURADIM && npc.getEffectController() != null
			&& npc.getEffectController().hasAbnormalEffect(AHURADIM_SHIELD_BUFF);
	}

	static boolean attackable(Npc npc) {
		return npc.getWorldId() != MAP || !sceneryId(npc.getNpcId()) && !ahuradimShielded(npc);
	}

	static boolean allowsAttack(Creature actor, Npc npc) {
		return npc.getWorldId() != MAP || attackable(npc);
	}

	static boolean allowsSkill(Creature actor, Npc npc, SkillTemplate skill) {
		if (npc.getWorldId() != MAP || allowsAttack(actor, npc)) return true;
		if (sceneryId(npc.getNpcId())) return false;
		// Keep pure taunt available so tanks hold Ahuradim while DPS drop his active shield generator.
		return npc.getNpcId() == AHURADIM && PlayerBotEncounters.pureTauntOrDispel(skill, true, false);
	}

	static boolean generatorActive(boolean ahuradimHasShield, int generatorCastSkillId, boolean targetingAhuradim) {
		return ahuradimHasShield || generatorCastSkillId == GENERATOR_CAST_SKILL || targetingAhuradim;
	}

	private static boolean generatorActive(Npc generator, Npc ahuradim) {
		if (ahuradim == null) return false;
		var cast = generator.getCastingSkill();
		int castSkill = cast == null || cast.getSkillTemplate() == null ? 0 : cast.getSkillTemplate().getSkillId();
		return generatorActive(ahuradimShielded(ahuradim), castSkill, generator.getTarget() == ahuradim);
	}

	private static Npc findBoss(Player bot, int bossId) {
		Npc[] found = { null };
		bot.getKnownList().forEachNpc(n -> {
			if (found[0] == null && n.isSpawned() && !n.isDead()
				&& n.getWorldMapInstance() == bot.getWorldMapInstance() && n.getNpcId() == bossId) found[0] = n;
		});
		return found[0];
	}

	private static boolean engaged(Npc npc, List<Player> party) {
		return party.stream().anyMatch(p -> npc.getAggroList().isHating(p)
			|| p.getSummon() != null && npc.getAggroList().isHating(p.getSummon()));
	}

	static boolean mechanicEnemy(Player bot, Npc npc, List<Player> party) {
		if (bot.getWorldId() != MAP || npc.getWorldMapInstance() != bot.getWorldMapInstance()
			|| npc.isDead() || sceneryId(npc.getNpcId()) || !PlayerBotTargetEligibility.visible(bot, npc)) return false;
		int id = npc.getNpcId();
		if (id == SHEBA_ADD) {
			Npc sheba = findBoss(bot, SHEBA);
			return sheba != null && engaged(sheba, party);
		}
		if (isAhuradimGenerator(id)) {
			Npc ahuradim = findBoss(bot, AHURADIM);
			return ahuradim != null && engaged(ahuradim, party) && generatorActive(npc, ahuradim);
		}
		return false;
	}

	static int priority(int npcId, boolean isTank, boolean ahuradimHasShield, boolean activeGen) {
		if (sceneryId(npcId)) return Integer.MAX_VALUE;
		if (npcId == DRONE) return 0;
		if (isAhuradimGenerator(npcId)) return activeGen ? (isTank && !ahuradimHasShield ? 2 : 1) : Integer.MAX_VALUE;
		if (npcId == AHURADIM && ahuradimHasShield) return Integer.MAX_VALUE;
		if (npcId == SHEBA_ADD) return isTank ? 4 : 2;
		if (isBoss(npcId)) return 3;
		return Integer.MAX_VALUE;
	}

	private static int castTieBreaker(Npc npc) {
		var cast = npc.getCastingSkill();
		if (cast == null || cast.getSkillTemplate() == null) return 1;
		int sid = cast.getSkillTemplate().getSkillId();
		if (npc.getNpcId() == DRONE && sid == DRONE_ALERT_SKILL) return 0;
		if (isAhuradimGenerator(npc.getNpcId()) && sid == GENERATOR_CAST_SKILL) return 0;
		return 1;
	}

	static Npc target(Player bot, Role role, int focus, List<Npc> enemies) {
		if (bot.getWorldId() != MAP || focus != 0) return null;
		boolean isTank = role == Role.TANK;
		Npc ahuradim = enemies.stream().filter(n -> n.getNpcId() == AHURADIM).findFirst().orElse(null);
		if (ahuradim == null) ahuradim = findBoss(bot, AHURADIM);
		final Npc bossRef = ahuradim;
		boolean shielded = bossRef != null && ahuradimShielded(bossRef);
		return enemies.stream()
			.filter(n -> priority(n.getNpcId(), isTank, shielded, isAhuradimGenerator(n.getNpcId()) && generatorActive(n, bossRef)) != Integer.MAX_VALUE)
			.min(Comparator.comparingInt((Npc n) -> priority(n.getNpcId(), isTank, shielded, isAhuradimGenerator(n.getNpcId()) && generatorActive(n, bossRef)))
				.thenComparingInt(PlayerBotSauroSupplyBase::castTieBreaker)
				.thenComparingInt(n -> n.getLifeStats().getCurrentHp())
				.thenComparingDouble(n -> PositionUtil.getDistance(bot, n))
				.thenComparingInt(Npc::getObjectId))
			.orElse(null);
	}

	static Trigger positioning(PlayerBotSession session, PlayerBotNavigation navigation, List<Npc> enemies) {
		Player bot = session.bot();
		// MoriataAI applies speed + shield enrage stacks (20181, 21417, 22661) if kited without attacking/casting for 10s.
		if (bot.getWorldId() != MAP || session.closing() || bot.isDead() || session.combatRole() != Role.TANK) return null;
		Npc moriata = enemies.stream().filter(n -> n.getNpcId() == MORIATA).findFirst().orElse(null);
		if (moriata == null || PositionUtil.isInRange(bot, moriata, 3.5f, false)) return null;
		return new Trigger(() -> true, new MechanicAction("stay in melee range of Moriata to prevent anti-kite enrage",
			() -> !session.closing() && !bot.isDead() && moriata.isSpawned() && !moriata.isDead() && !PositionUtil.isInRange(bot, moriata, 3.5f, false),
			() -> navigation.approach(moriata, 2.5f)), () -> ENCOUNTER + 5);
	}

	private PlayerBotSauroSupplyBase() {}
}
