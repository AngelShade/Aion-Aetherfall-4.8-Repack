package com.aionemu.gameserver.services.playerbot;

import java.util.ArrayList;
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

/** Native Danuar Reliquary (normal, lucky, infernal) encounter adapter. */
final class PlayerBotDanuarReliquary {

	static final int NORMAL_MAP = 301110000;
	static final int LUCKY_MAP = 301330000;
	static final int INFERNAL_MAP = 301360000;

	static final int CURSED_MODOR = 231304;
	static final int ENRAGED_MODOR = 231305;
	static final int VENGEFUL_MODOR = 234690;
	static final int CRAZED_MODOR = 234691;

	static final int REAL_CLONE = 284383;
	static final int FAKE_CLONE = 284384;
	static final int INFERNAL_REAL_CLONE = 855244;
	static final int INFERNAL_FAKE_CLONE = 855245;

	static final int POSITION_INDICATOR = 284385;
	static final int FINISH_THEM = 284386;
	static final int VENGEFUL_ORB = 284387;
	static final int MALICIOUS_ICE_STORM = 284528;

	static final int MALEVOLENCE_BUFF = 21181;

	static final float CENTER_X = 256.62f;
	static final float CENTER_Y = 257.79f;
	static final float CENTER_Z = 241.79f;
	static final float PLATFORM_Z_THRESHOLD = 246.0f;

	private record MechanicAction(String name, BooleanSupplier useful, BooleanSupplier execution) implements Action {
		@Override public boolean isUseful() { return useful.getAsBoolean(); }
		@Override public boolean isPossible() { return true; }
		@Override public boolean execute() { return execution.getAsBoolean(); }
	}

	static boolean isMap(int worldId) {
		return worldId == NORMAL_MAP || worldId == LUCKY_MAP || worldId == INFERNAL_MAP;
	}

	static boolean isBoss(int npcId) {
		return npcId == CURSED_MODOR || npcId == ENRAGED_MODOR || npcId == VENGEFUL_MODOR || npcId == CRAZED_MODOR;
	}

	static boolean isSealGuardian(int npcId) {
		return npcId == 284377 || npcId == 284378 || npcId == 284379;
	}

	static boolean isClone(int npcId) {
		return npcId == REAL_CLONE || npcId == FAKE_CLONE || npcId == INFERNAL_REAL_CLONE || npcId == INFERNAL_FAKE_CLONE;
	}

	static boolean isRealClone(int npcId, boolean hasMalevolence) {
		return (npcId == REAL_CLONE || npcId == INFERNAL_REAL_CLONE) && !hasMalevolence;
	}

	static boolean isFakeClone(int npcId, boolean hasMalevolence) {
		return isClone(npcId) && (hasMalevolence || npcId == FAKE_CLONE || npcId == INFERNAL_FAKE_CLONE);
	}

	static boolean isAdd(int npcId) {
		return npcId >= 284380 && npcId <= 284382
			|| npcId >= 284659 && npcId <= 284664
			|| npcId >= 856493 && npcId <= 856498;
	}

	static boolean scenery(Npc npc) {
		return isMap(npc.getWorldId()) && sceneryId(npc.getNpcId());
	}

	static boolean sceneryId(int npcId) {
		return npcId == POSITION_INDICATOR || npcId == FINISH_THEM || npcId == VENGEFUL_ORB || npcId == MALICIOUS_ICE_STORM;
	}

	static boolean attackable(Npc npc) {
		return !scenery(npc);
	}

	private static boolean hasAliveRealClone(Npc npc) {
		var inst = npc.getWorldMapInstance();
		if (inst == null) return false;
		for (Npc other : inst.getNpcs(REAL_CLONE, INFERNAL_REAL_CLONE)) {
			if (other != null && other.isSpawned() && !other.isDead() && !hasMalevolence(other)) return true;
		}
		return false;
	}

	static boolean allowsAttack(Creature actor, Npc npc) {
		return !isMap(npc.getWorldId()) || !sceneryId(npc.getNpcId())
			&& !(isFakeClone(npc.getNpcId(), hasMalevolence(npc)) && hasAliveRealClone(npc));
	}

	static boolean allowsSkill(Creature actor, Npc npc, SkillTemplate skill) {
		return allowsAttack(actor, npc);
	}

	private static boolean hasMalevolence(Npc npc) {
		return npc.getEffectController() != null && npc.getEffectController().hasAbnormalEffect(MALEVOLENCE_BUFF);
	}

	private static boolean engaged(Npc npc, List<Player> party) {
		return party.stream().anyMatch(p -> npc.getAggroList().isHating(p)
			|| p.getSummon() != null && npc.getAggroList().isHating(p.getSummon()));
	}

	static boolean mechanicEnemy(Player bot, Npc npc, List<Player> party) {
		if (!isMap(bot.getWorldId()) || npc.getWorldMapInstance() != bot.getWorldMapInstance()
			|| npc.isDead() || sceneryId(npc.getNpcId()) || !PlayerBotTargetEligibility.visible(bot, npc)) return false;
		int id = npc.getNpcId();
		boolean realClone = isRealClone(id, hasMalevolence(npc));
		if (!realClone && !isAdd(id) && !isBoss(id)) return false;
		// Only pull in adds/real clone once a boss, clone or existing add is already hating the party.
		boolean[] active = { false };
		bot.getKnownList().forEachNpc(other -> {
			if (active[0] || other.isDead() || !other.isSpawned() || other.getWorldMapInstance() != bot.getWorldMapInstance()) return;
			int oid = other.getNpcId();
			if ((isBoss(oid) || isClone(oid) || isAdd(oid)) && engaged(other, party)) active[0] = true;
		});
		return active[0];
	}

	static int priority(int npcId, boolean hasMalevolence, boolean isTank, boolean bossElevated, boolean hasRealClone) {
		if (sceneryId(npcId)) return Integer.MAX_VALUE;
		if (isRealClone(npcId, hasMalevolence)) return 0;
		if (isFakeClone(npcId, hasMalevolence)) return hasRealClone ? Integer.MAX_VALUE : 4;
		if (isAdd(npcId)) return isTank && !bossElevated ? 2 : 1;
		if (isBoss(npcId)) {
			if (bossElevated) return isTank ? 2 : 3;
			return isTank ? 1 : 2;
		}
		if (isSealGuardian(npcId)) return 2;
		return Integer.MAX_VALUE;
	}

	static Npc target(Player bot, Role role, int focus, List<Npc> enemies) {
		if (!isMap(bot.getWorldId()) || focus != 0) return null;
		boolean isTank = role == Role.TANK;
		boolean hasRealClone = enemies.stream().anyMatch(n -> isRealClone(n.getNpcId(), hasMalevolence(n)));
		boolean bossElevated = enemies.stream().anyMatch(n -> isBoss(n.getNpcId()) && n.getZ() >= PLATFORM_Z_THRESHOLD);
		return enemies.stream()
			.filter(n -> priority(n.getNpcId(), hasMalevolence(n), isTank, bossElevated, hasRealClone) != Integer.MAX_VALUE)
			.min(Comparator.comparingInt((Npc n) -> priority(n.getNpcId(), hasMalevolence(n), isTank, bossElevated, hasRealClone))
				.thenComparingInt(n -> n.getLifeStats().getCurrentHp())
				.thenComparingDouble(n -> PositionUtil.getDistance(bot, n))
				.thenComparingInt(Npc::getObjectId))
			.orElse(null);
	}

	static Trigger positioning(PlayerBotSession session, PlayerBotNavigation navigation, List<Npc> enemies) {
		Player bot = session.bot();
		if (!isMap(bot.getWorldId()) || session.closing() || bot.isDead()) return null;
		// Step back from Modor's drop indicator (284385) before she lands there, steering clear of any active orb (284387).
		Npc[] indicator = { null };
		List<Npc> orbs = new ArrayList<>();
		bot.getKnownList().forEachNpc(npc -> {
			if (npc.isDead() || !npc.isSpawned() || npc.getWorldMapInstance() != bot.getWorldMapInstance()) return;
			if (npc.getNpcId() == POSITION_INDICATOR && PositionUtil.isInRange(bot, npc, 6)) indicator[0] = npc;
			if (npc.getNpcId() == VENGEFUL_ORB) orbs.add(npc);
		});
		if (indicator[0] != null) {
			Npc drop = indicator[0];
			return new Trigger(() -> true, new MechanicAction("step back from Modor drop indicator",
				() -> !session.closing() && !bot.isDead() && drop.isSpawned() && !drop.isDead() && PositionUtil.isInRange(bot, drop, 6),
				() -> {
					double dx = bot.getX() - drop.getX(), dy = bot.getY() - drop.getY(), len = Math.hypot(dx, dy);
					if (len < 0.01) { dx = CENTER_X - drop.getX(); dy = CENTER_Y - drop.getY(); len = Math.hypot(dx, dy); }
					if (len < 0.01) { dx = 1; dy = 0; len = 1; }
					double baseAngle = Math.atan2(dy, dx);
					float bestX = Float.NaN, bestY = Float.NaN;
					double bestOrbClearance = -Double.MAX_VALUE;
					for (int offsetDeg : new int[] { 0, 45, -45, 90, -90, 135, -135, 180 }) {
						double angle = baseAngle + Math.toRadians(offsetDeg);
						float cx = drop.getX() + (float) (Math.cos(angle) * 8);
						float cy = drop.getY() + (float) (Math.sin(angle) * 8);
						if (!session.autonomous() && !PositionUtil.isInRange(session.owner(), cx, cy, bot.getZ(), 40)) continue;
						double minOrbDist = orbs.isEmpty() ? Double.MAX_VALUE
							: orbs.stream().mapToDouble(o -> PositionUtil.getDistance(o, cx, cy, bot.getZ())).min().orElse(Double.MAX_VALUE);
						if (minOrbDist > bestOrbClearance) {
							bestOrbClearance = minOrbDist;
							bestX = cx;
							bestY = cy;
							if (minOrbDist >= 21) break;
						}
					}
					if (!Float.isFinite(bestX)) return false;
					return navigation.evade(bestX, bestY, bot.getZ());
				}), () -> ENCOUNTER + 5);
		}
		// While Modor is perched on an upper platform with no floor adds and center is clear of orbs, regroup near the center floor.
		boolean hasFloorAdd = enemies.stream().anyMatch(n -> isAdd(n.getNpcId()) && n.getZ() < PLATFORM_Z_THRESHOLD);
		boolean hasRealClone = enemies.stream().anyMatch(n -> isRealClone(n.getNpcId(), hasMalevolence(n)));
		boolean bossOnPlatform = enemies.stream().anyMatch(n -> isBoss(n.getNpcId()) && n.getZ() >= PLATFORM_Z_THRESHOLD);
		boolean orbOnCenter = orbs.stream().anyMatch(o -> PositionUtil.isInRange(o, CENTER_X, CENTER_Y, CENTER_Z, 20));
		if (!orbOnCenter && bossOnPlatform && !hasFloorAdd && !hasRealClone
			&& PositionUtil.getDistance(bot, CENTER_X, CENTER_Y, CENTER_Z) > 16
			&& (session.autonomous() || PositionUtil.isInRange(session.owner(), CENTER_X, CENTER_Y, CENTER_Z, 40))) {
			return new Trigger(() -> true, new MechanicAction("regroup near center floor while Modor is on a platform",
				() -> !session.closing() && !bot.isDead() && PositionUtil.getDistance(bot, CENTER_X, CENTER_Y, CENTER_Z) > 12,
				() -> navigation.track(CENTER_X, CENTER_Y, CENTER_Z)), () -> ENCOUNTER + 5);
		}
		return null;
	}

	private PlayerBotDanuarReliquary() {}
}
