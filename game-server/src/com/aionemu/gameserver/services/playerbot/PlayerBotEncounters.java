package com.aionemu.gameserver.services.playerbot;

import java.util.*;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.skillengine.effect.DispelBuffEffect;
import com.aionemu.gameserver.skillengine.effect.DispelNpcBuffEffect;
import com.aionemu.gameserver.skillengine.effect.HostileUpEffect;
import com.aionemu.gameserver.skillengine.model.SkillTemplate;
import com.aionemu.gameserver.skillengine.properties.TargetRangeAttribute;
import com.aionemu.gameserver.utils.PositionUtil;

/** Mechanics grounded in the installed source handlers and skill data; does not enable instance admission. */
final class PlayerBotEncounters {
	static int requiredProtection(Npc enemy) {
		if (!"brigade_general_vasharti".equals(enemy.getObjectTemplate().getAiName())) return 0;
		return requiredProtection(enemy.getEffectController().hasAbnormalEffect(20530), enemy.getEffectController().hasAbnormalEffect(20531));
	}
	static int requiredProtection(boolean blue, boolean red) { return blue && red ? -1 : blue ? 20535 : red ? 20536 : 0; }
	static boolean cancelsDisallowedCast(int worldId) {
		return worldId == 310110000 || worldId == 320130000 || worldId == PlayerBotDarkPoeta.MAP
			|| PlayerBotDanuarReliquary.isMap(worldId) || worldId == PlayerBotInfinityShard.MAP
			|| worldId == PlayerBotSauroSupplyBase.MAP || worldId == com.aionemu.gameserver.world.WorldMapType.RAKSANG.getId();
	}
	static boolean pureTauntOrDispel(SkillTemplate skill, boolean allowTaunt, boolean allowDispel) {
		if (skill == null || skill.getProperties() == null || skill.getProperties().getTargetType() != TargetRangeAttribute.ONLYONE
			|| PlayerBotEnemyUtility.damagePayload(skill) || skill.getEffects() == null || skill.getEffects().getEffects().isEmpty()) return false;
		var effects = skill.getEffects().getEffects();
		return allowTaunt && effects.stream().allMatch(e -> e.getClass() == HostileUpEffect.class)
			|| allowDispel && effects.stream().allMatch(e -> e.getClass() == DispelBuffEffect.class || e.getClass() == DispelNpcBuffEffect.class);
	}
	static boolean attackable(Npc enemy) {
		return PlayerBotSteelRake.attackable(enemy) && PlayerBotTheobomosLab.attackable(enemy)
			&& PlayerBotAdmaStronghold.attackable(enemy) && PlayerBotDanuarReliquary.attackable(enemy)
			&& PlayerBotInfinityShard.attackable(enemy) && PlayerBotIlluminaryObelisk.attackable(enemy)
			&& PlayerBotSauroSupplyBase.attackable(enemy);
	}
	static boolean scenery(Npc npc) {
		return PlayerBotDanuarReliquary.scenery(npc) || PlayerBotInfinityShard.scenery(npc)
			|| PlayerBotIlluminaryObelisk.scenery(npc) || PlayerBotSauroSupplyBase.scenery(npc);
	}
	static boolean mechanicEnemy(Player bot, Npc npc, List<Player> party) {
		return PlayerBotDanuarReliquary.mechanicEnemy(bot, npc, party)
			|| PlayerBotInfinityShard.mechanicEnemy(bot, npc, party)
			|| PlayerBotIlluminaryObelisk.mechanicEnemy(bot, npc, party)
			|| PlayerBotSauroSupplyBase.mechanicEnemy(bot, npc, party);
	}
	static boolean channeling(Player bot) {
		return PlayerBotIlluminaryObelisk.channeling(bot);
	}
	static void close(Player bot) {
		PlayerBotSteelRake.close(bot);
		PlayerBotIlluminaryObelisk.close(bot);
	}
	static Npc target(Player bot, PlayerBotRules.Role role, int focus, List<Npc> enemies) {
		Npc target = PlayerBotDanuarReliquary.target(bot, role, focus, enemies);
		if (target != null) return target;
		target = PlayerBotInfinityShard.target(bot, role, focus, enemies);
		if (target != null) return target;
		target = PlayerBotIlluminaryObelisk.target(bot, role, focus, enemies);
		if (target != null) return target;
		return PlayerBotSauroSupplyBase.target(bot, role, focus, enemies);
	}
	static List<PlayerBotEngine.Trigger> triggers(PlayerBotSession session, PlayerBotNavigation navigation, List<Npc> enemies) {
		List<PlayerBotEngine.Trigger> result = new ArrayList<>(2);
		var danuar = PlayerBotDanuarReliquary.positioning(session, navigation, enemies);
		if (danuar != null) result.add(danuar);
		var infinity = PlayerBotInfinityShard.positioning(session, navigation, enemies);
		if (infinity != null) result.add(infinity);
		var obelisk = PlayerBotIlluminaryObelisk.charging(session, navigation, enemies);
		if (obelisk != null) result.add(obelisk);
		var sauro = PlayerBotSauroSupplyBase.positioning(session, navigation, enemies);
		if (sauro != null) result.add(sauro);
		return result;
	}
	static boolean allowsAttack(Creature actor, Npc enemy) {
		return allowsAttack(actor, enemy, 750);
	}
	static boolean allowsAttack(Creature actor, Npc enemy, long commitmentMillis) {
		if (!PlayerBotSteelRake.attackable(enemy) || !PlayerBotAdmaStronghold.attackable(enemy)
			|| !PlayerBotDanuarReliquary.attackable(enemy) || !PlayerBotIlluminaryObelisk.attackable(enemy)) return false;
		return !sharikReflects(enemy) && protectedAttack(actor,enemy,commitmentMillis) && PlayerBotTheobomosLab.allowsAttack(actor,enemy)
			&& PlayerBotDarkPoeta.allowsAttack(actor,enemy) && PlayerBotDanuarReliquary.allowsAttack(actor,enemy)
			&& PlayerBotInfinityShard.allowsAttack(actor,enemy) && PlayerBotSauroSupplyBase.allowsAttack(actor,enemy);
	}
	static boolean allowsSkill(Creature actor,Npc enemy,SkillTemplate skill,long commitmentMillis) {
		return PlayerBotSteelRake.attackable(enemy) && PlayerBotAdmaStronghold.attackable(enemy)
			&& PlayerBotDanuarReliquary.attackable(enemy) && PlayerBotIlluminaryObelisk.attackable(enemy)
			&& allowsSharikSkill(enemy,skill)
			&& protectedAttack(actor,enemy,commitmentMillis)
			&& PlayerBotTheobomosLab.allowsSkill(actor,enemy,skill) && PlayerBotDarkPoeta.allowsSkill(actor,enemy,skill)
			&& PlayerBotDanuarReliquary.allowsSkill(actor,enemy,skill)
			&& PlayerBotInfinityShard.allowsSkill(actor,enemy,skill) && PlayerBotSauroSupplyBase.allowsSkill(actor,enemy,skill);
	}
	static boolean sharikReflects(Npc enemy) {
		return enemy.getNpcId() == 217425 && enemy.getWorldId() == com.aionemu.gameserver.world.WorldMapType.RAKSANG.getId()
			&& enemy.getEffectController().hasAbnormalEffect(19981);
	}
	static boolean allowsSharikSkill(Npc enemy, SkillTemplate skill) {
		return !sharikReflects(enemy) || pureTauntOrDispel(skill,true,true);
	}
	private static boolean protectedAttack(Creature actor,Npc enemy,long commitmentMillis) {
		int required = requiredProtection(enemy);
		var protection = required > 0 ? actor.getEffectController().getAbnormalEffects().stream().filter(e -> e.getSkillId() == required).findFirst().orElse(null) : null;
		return protectedFor(required, protection == null ? 0 : protection.getRemainingTimeMillis(), commitmentMillis);
	}
	static boolean protectedFor(int required, long remaining, long commitment) {
		return required == 0 || required > 0 && remaining > Math.max(0, commitment);
	}
	static int visibleProtection(Creature actor) {
		int[] required = { 0 };
		actor.getKnownList().forEachNpc(npc -> {
			if (npc.isSpawned() && !npc.isDead() && npc.getWorldId() == actor.getWorldId() && npc.getInstanceId() == actor.getInstanceId()) {
				int value = requiredProtection(npc);
				if (value != 0) required[0] = required[0] == 0 || required[0] == value ? value : -1;
			}
		});
		return required[0];
	}
	static boolean matchingFlame(int npc, int protection) { return protection == 20536 ? npc == 282998 : protection == 20535 && (npc == 282997 || npc == 282999); }
	static Npc protection(Player owner, Player bot, List<Npc> engaged) {
		int required = engaged.stream().mapToInt(PlayerBotEncounters::requiredProtection).filter(id -> id != 0).findFirst().orElse(0);
		var current = required > 0 ? bot.getEffectController().getAbnormalEffects().stream().filter(e -> e.getSkillId() == required).findFirst().orElse(null) : null;
		if (required <= 0 || current != null && current.getRemainingTimeMillis() > 4000) return null;
		List<Npc> flames = new ArrayList<>();
		bot.getKnownList().forEachNpc(npc -> {
			if (npc.isSpawned() && !npc.isDead() && npc.getWorldId() == bot.getWorldId() && npc.getInstanceId() == bot.getInstanceId()
				&& "dancing_flame".equals(npc.getObjectTemplate().getAiName()) && matchingFlame(npc.getNpcId(), required)
				&& PositionUtil.isInRange(owner, npc, 35)) flames.add(npc);
		});
		return flames.stream().min(Comparator.comparingDouble(n -> PositionUtil.getDistance(bot, n))).orElse(null);
	}
	private PlayerBotEncounters() {}
}
