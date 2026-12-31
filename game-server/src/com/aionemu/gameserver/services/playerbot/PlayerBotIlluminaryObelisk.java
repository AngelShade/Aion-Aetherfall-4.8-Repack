package com.aionemu.gameserver.services.playerbot;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

import com.aionemu.gameserver.model.DialogAction;
import com.aionemu.gameserver.model.TaskId;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.services.DialogService;
import com.aionemu.gameserver.utils.PositionUtil;
import com.aionemu.gameserver.world.geo.GeoService;

import static com.aionemu.gameserver.services.playerbot.PlayerBotEngine.*;
import static com.aionemu.gameserver.services.playerbot.PlayerBotRules.*;

/** Native Illuminary Obelisk (normal and infernal) defense, generator charging and Dynatoum adapter. */
final class PlayerBotIlluminaryObelisk {

	static final int NORMAL_MAP = 301230000;
	static final int INFERNAL_MAP = 301370000;

	static final int DYNATOUM = 233740;
	static final int INFERNAL_DYNATOUM = 234686;
	static final int MAINTENANCE_DEVICE = 284861;
	static final int MINE_TRAP = 284859;
	static final int INFERNAL_MINE_TRAP = 284860;
	static final int CHARGE_ITEM_ID = 164000289; // Crystalline Idium Piece

	static final int EAST_GENERATOR = 702010;
	static final int WEST_GENERATOR = 702011;
	static final int SOUTH_GENERATOR = 702012;
	static final int NORTH_GENERATOR = 702013;

	private record Claim(int bot, long until) {}
	private static final Map<Integer, Claim> CLAIMS = new ConcurrentHashMap<>();
	private static final long CHARGE_CLAIM_MS = 25_000L;

	private record MechanicAction(String name, BooleanSupplier useful, BooleanSupplier execution) implements Action {
		@Override public boolean isUseful() { return useful.getAsBoolean(); }
		@Override public boolean isPossible() { return true; }
		@Override public boolean execute() { return execution.getAsBoolean(); }
	}

	static boolean isMap(int worldId) {
		return worldId == NORMAL_MAP || worldId == INFERNAL_MAP;
	}

	static boolean isBoss(int npcId) {
		return npcId == DYNATOUM || npcId == INFERNAL_DYNATOUM;
	}

	static boolean isShieldGenerator(int npcId) {
		return npcId >= EAST_GENERATOR && npcId <= NORTH_GENERATOR;
	}

	static int finalChargeNpcId(int generatorId) {
		return switch (generatorId) {
			case EAST_GENERATOR -> 702220;
			case WEST_GENERATOR -> 702223;
			case SOUTH_GENERATOR -> 702226;
			case NORTH_GENERATOR -> 702229;
			default -> 0;
		};
	}

	static boolean isRepairAdd(int npcId, String aiName) {
		return npcId == MAINTENANCE_DEVICE || "dynatoum_healer".equals(aiName);
	}

	static boolean isWaveHealer(int npcId) {
		return npcId == 233724 || npcId == 233732 || npcId == 233739 || npcId == 234685 || npcId == 234732;
	}

	static boolean isWaveSpecial(int npcId) {
		return npcId >= 233728 && npcId <= 233739
			|| npcId == 233880 || npcId == 233881
			|| npcId >= 234682 && npcId <= 234685
			|| npcId >= 234687 && npcId <= 234689
			|| npcId >= 234728 && npcId <= 234735
			|| npcId == 234737;
	}

	static boolean isWaveUnit(int npcId) {
		return npcId >= 233720 && npcId <= 233739
			|| npcId == 233857 || npcId >= 233880 && npcId <= 233883
			|| npcId >= 234682 && npcId <= 234685
			|| npcId >= 234687 && npcId <= 234689
			|| npcId >= 234720 && npcId <= 234739;
	}

	static boolean sceneryId(int npcId) {
		return isShieldGenerator(npcId)
			|| npcId >= 702014 && npcId <= 702017 // infiltration gates / vortexes
			|| npcId >= 702218 && npcId <= 702229 // charge progress pillars
			|| npcId == 702216 || npcId == 730886 || npcId == 702009 || npcId == 730905 // teleporters, cannon, exit
			|| npcId == MINE_TRAP || npcId == INFERNAL_MINE_TRAP; // bomb traps: dodge via PlayerBotHazards, never chase
	}

	static boolean scenery(Npc npc) {
		return isMap(npc.getWorldId()) && sceneryId(npc.getNpcId());
	}

	static boolean attackable(Npc npc) {
		return !scenery(npc);
	}

	private static boolean engaged(Npc npc, List<Player> party) {
		return party.stream().anyMatch(p -> npc.getAggroList().isHating(p)
			|| p.getSummon() != null && npc.getAggroList().isHating(p.getSummon()));
	}

	private static boolean attackingGenerator(Npc npc) {
		return npc.getTarget() instanceof Npc target && isShieldGenerator(target.getNpcId());
	}

	static boolean mechanicEnemy(Player bot, Npc npc, List<Player> party) {
		if (!isMap(bot.getWorldId()) || npc.getWorldMapInstance() != bot.getWorldMapInstance()
			|| npc.isDead() || sceneryId(npc.getNpcId()) || !PlayerBotTargetEligibility.visible(bot, npc)) return false;
		int id = npc.getNpcId();
		String ai = npc.getObjectTemplate() == null ? null : npc.getObjectTemplate().getAiName();
		if (isRepairAdd(id, ai)) {
			boolean[] bossActive = { false };
			bot.getKnownList().forEachNpc(other -> {
				if (!bossActive[0] && !other.isDead() && other.isSpawned()
					&& other.getWorldMapInstance() == bot.getWorldMapInstance()
					&& isBoss(other.getNpcId()) && engaged(other, party)) bossActive[0] = true;
			});
			return bossActive[0];
		}
		if (isWaveUnit(id) && attackingGenerator(npc)) {
			return party.stream().anyMatch(p -> PositionUtil.isInRange(p, npc, 40));
		}
		return false;
	}

	static int priority(int npcId, String aiName, boolean attackingGen, boolean isTank) {
		if (sceneryId(npcId)) return Integer.MAX_VALUE;
		if (isTank && isBoss(npcId)) return -1;
		if (isRepairAdd(npcId, aiName)) return 0;
		if (isWaveHealer(npcId)) return 1;
		if (attackingGen && isWaveUnit(npcId)) return 2;
		if (isWaveSpecial(npcId)) return 3;
		if (isWaveUnit(npcId)) return 4;
		if (isBoss(npcId)) return 5;
		return Integer.MAX_VALUE;
	}

	static Npc target(Player bot, Role role, int focus, List<Npc> enemies) {
		if (!isMap(bot.getWorldId()) || focus != 0) return null;
		boolean isTank = role == Role.TANK;
		return enemies.stream()
			.filter(n -> priority(n.getNpcId(), n.getObjectTemplate() == null ? null : n.getObjectTemplate().getAiName(), attackingGenerator(n), isTank) != Integer.MAX_VALUE)
			.min(Comparator.comparingInt((Npc n) -> priority(n.getNpcId(), n.getObjectTemplate() == null ? null : n.getObjectTemplate().getAiName(), attackingGenerator(n), isTank))
				.thenComparingInt(n -> n.getLifeStats().getCurrentHp())
				.thenComparingDouble(n -> PositionUtil.getDistance(bot, n))
				.thenComparingInt(Npc::getObjectId))
			.orElse(null);
	}

	static boolean channeling(Player bot) {
		if (!isMap(bot.getWorldId())) return false;
		final boolean[] valid = { false };
		long now = System.currentTimeMillis();
		bot.getKnownList().forEachNpc(n -> {
			Claim c = CLAIMS.get(n.getObjectId());
			if (c != null && c.bot() == bot.getObjectId() && c.until() > now && n.isSpawned() && !n.isDead()
				&& isShieldGenerator(n.getNpcId()) && n.getWorldMapInstance() == bot.getWorldMapInstance()) valid[0] = true;
		});
		return valid[0];
	}

	static void close(Player bot) {
		CLAIMS.entrySet().removeIf(e -> e.getValue().bot() == bot.getObjectId());
	}

	private static boolean threatened(Player bot, List<Npc> enemies) {
		return enemies.stream().anyMatch(n -> !n.isDead() && (n.getTarget() == bot
			|| bot.getSummon() != null && n.getTarget() == bot.getSummon()
			|| n.getAggroList().isHating(bot) && PositionUtil.isInRange(bot, n, 6, false)));
	}

	static Trigger charging(PlayerBotSession session, PlayerBotNavigation navigation, List<Npc> enemies) {
		Player bot = session.bot();
		Player owner = session.owner();
		if (!isMap(bot.getWorldId()) || session.closing() || bot.isDead()
			|| session.combatRole() == Role.TANK || threatened(bot, enemies)
			|| bot.getInventory().getItemCountByItemId(CHARGE_ITEM_ID) <= 0) return null;
		List<Npc> generators = new ArrayList<>();
		bot.getKnownList().forEachNpc(n -> {
			if (!n.isSpawned() || n.isDead() || !isShieldGenerator(n.getNpcId())
				|| n.getWorldMapInstance() != bot.getWorldMapInstance()
				|| !PositionUtil.isInRange(owner, n, 35)) return;
			int doneId = finalChargeNpcId(n.getNpcId());
			if (doneId != 0 && !bot.getWorldMapInstance().getNpcs(doneId).isEmpty()) return;
			generators.add(n);
		});
		Npc npc = generators.stream().min(Comparator.comparingDouble(n -> PositionUtil.getDistance(bot, n))).orElse(null);
		if (npc == null) return null;
		var operators = PlayerBotService.getInstance().companions(owner).stream()
			.filter(s -> !s.closing() && !s.bot().isDead() && s.combatRole() != Role.TANK
				&& PlayerBotPartyBehavior.state(s).order == Order.FOLLOW
				&& s.bot().getInventory().getItemCountByItemId(CHARGE_ITEM_ID) > 0
				&& !threatened(s.bot(), enemies)
				&& s.bot().getKnownList().sees(npc))
			.sorted(Comparator.comparingInt((PlayerBotSession s) -> s.combatRole() == Role.HEALER ? 1 : 0)
				.thenComparingDouble(s -> PositionUtil.getDistance(s.bot(), npc))
				.thenComparingInt(s -> s.bot().getObjectId()))
			.toList();
		if (operators.isEmpty() || operators.getFirst() != session) return null;
		return new Trigger(() -> true, new MechanicAction("charge Illuminary Obelisk shield generator",
			() -> !session.closing() && !bot.isDead() && npc.isSpawned() && !npc.isDead()
				&& bot.getInventory().getItemCountByItemId(CHARGE_ITEM_ID) > 0
				&& bot.getWorldMapInstance().getNpcs(finalChargeNpcId(npc.getNpcId())).isEmpty(),
			() -> {
				long now = System.currentTimeMillis();
				CLAIMS.values().removeIf(c -> c.until() < now);
				Claim claim = CLAIMS.compute(npc.getObjectId(), (id, old) -> old == null || old.bot() == bot.getObjectId() ? new Claim(bot.getObjectId(), now + CHARGE_CLAIM_MS) : old);
				if (claim.bot() != bot.getObjectId()) return false;
				if (!PositionUtil.isInTalkRange(bot, npc) || !GeoService.getInstance().canSee(bot, npc)) return navigation.approach(npc, 2);
				if (!DialogService.isInteractionAllowed(bot, npc)) { CLAIMS.remove(npc.getObjectId(), claim); return false; }
				navigation.stop();
				bot.setTarget(npc);
				npc.getAi().onDialogSelect(bot, DialogAction.SETPRO1, 0, 0);
				if (!bot.getController().hasScheduledTask(TaskId.ACTION_ITEM_NPC)) CLAIMS.remove(npc.getObjectId(), claim);
				return true;
			}), () -> ENCOUNTER + 5);
	}

	private PlayerBotIlluminaryObelisk() {}
}
