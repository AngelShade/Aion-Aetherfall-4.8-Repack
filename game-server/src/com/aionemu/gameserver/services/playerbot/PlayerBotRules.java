/*
 * Health priority bands adapted on 2026-10-03 from mod-playerbots, commit
 * 037c01418b5d01506917a3db9b44fd56ac5f965c, HealPriestStrategy.cpp and HealthTriggers.cpp.
 * Upstream contributors: third-party/playerbots/AUTHORS.md. SPDX-License-Identifier: GPL-2.0-or-later
 * Aion role mapping, lease eligibility and combat policy are local adaptations.
 */
package com.aionemu.gameserver.services.playerbot;

import com.aionemu.gameserver.model.PlayerClass;

public final class PlayerBotRules {
	public enum Role { TANK, HEALER, SUPPORT, MELEE, RANGED }
	public enum Order { FOLLOW, STAY, GUARD, PASSIVE }
	public enum SkillKind { HEAL, MANA, CLEANSE, RESURRECT, RECOVERY, MODE, SUMMON, PET_ORDER, DEFENSE, BUFF, TAUNT, CONTROL, DAMAGE, DEPLOY, MOBILITY, STEALTH, COMBAT_BUFF, UNSUPPORTED }

	public static boolean shouldRest(double health, double mana, boolean resting, boolean combat, boolean ownerMoving, double ownerDistance) {
		return Double.isFinite(health) && Double.isFinite(mana) && Double.isFinite(ownerDistance)
			&& !ownerMoving && ownerDistance <= 8
			&& PlayerBotRecoveryPolicy.recover(health, mana, resting, combat);
	}

	public static Role roleFor(PlayerClass pc) {
		return switch (pc) {
			case TEMPLAR -> Role.TANK;
			case PRIEST, CLERIC -> Role.HEALER;
			case CHANTER, BARD, ARTIST -> Role.SUPPORT;
			case WARRIOR, GLADIATOR, SCOUT, ASSASSIN, RIDER -> Role.MELEE;
			default -> Role.RANGED;
		};
	}

	public static double healPriority(double health, boolean underAttack) {
		if (!Double.isFinite(health) || health <= 0 || health >= 85)
			return 0;
		if (health < 30)
			return PlayerBotEngine.EMERGENCY + 5 + (30 - health) / 10;
		if (health < 55)
			return PlayerBotEngine.MOVE + 5 + (55 - health) / 20;
		return PlayerBotEngine.HIGH + (85 - health) / 20 + (underAttack ? 2 : 0);
	}

	public static boolean canRecruit(boolean owned, boolean sameRace, boolean online, boolean banned,
		boolean deleting, boolean imprisoned, int levelDifference, int maximumDifference) {
		return owned && sameRace && !online && !banned && !deleting && !imprisoned
			&& Math.abs(levelDifference) <= Math.max(0, maximumDifference);
	}

	public static String raceLabel(com.aionemu.gameserver.model.Race race) {
		if (race == null) return "Unknown";
		return switch (race) {
			case ELYOS -> "Elyos";
			case ASMODIANS -> "Asmodian";
			default -> race.name();
		};
	}

	public static String recruitDenialReason(String name, boolean owned, com.aionemu.gameserver.model.Race companionRace,
		com.aionemu.gameserver.model.Race ownerRace, boolean online, boolean banned, boolean deleting,
		boolean imprisoned, int companionLevel, int ownerLevel, int levelDifference, int maximumDifference) {
		if (canRecruit(owned, companionRace == ownerRace, online, banned, deleting, imprisoned, levelDifference, maximumDifference))
			return null;
		String label = name != null && !name.isBlank() ? name : "That companion";
		if (!owned) return "Recruit an offline character or generated companion belonging to your own account.";
		if (companionRace != ownerRace)
			return label + " is " + raceLabel(companionRace) + " and cannot be summoned by an " + raceLabel(ownerRace) + " character.";
		if (online) return label + " is currently online and cannot be summoned.";
		if (banned) return label + " is currently banned and cannot be summoned.";
		if (deleting) return label + " is scheduled for deletion and cannot be summoned.";
		if (imprisoned) return label + " is currently in prison and cannot be summoned.";
		int maxDiff = Math.max(0, maximumDifference);
		return label + " (level " + companionLevel + ") must be within " + maxDiff + " levels of your character (level " + ownerLevel + ").";
	}

	public static boolean canAttack(boolean npc, boolean hostile, boolean alive, boolean engaged,
		boolean explicitAttack, boolean controlled, boolean passive, double ownerDistance) {
		return canAttack(npc, hostile, alive, engaged, explicitAttack, controlled, passive, ownerDistance, 45);
	}
	public static boolean canAttack(boolean npc, boolean hostile, boolean alive, boolean engaged,
		boolean explicitAttack, boolean controlled, boolean passive, double ownerDistance, double maximumDistance) {
		return npc && hostile && alive && !controlled && !passive && (engaged || explicitAttack)
			&& Double.isFinite(ownerDistance) && Double.isFinite(maximumDistance) && maximumDistance >= 0 && ownerDistance >= 0 && ownerDistance <= maximumDistance;
	}

	private PlayerBotRules() {}
}
