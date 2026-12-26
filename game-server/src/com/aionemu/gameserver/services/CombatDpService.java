package com.aionemu.gameserver.services;

import java.util.EnumSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.aionemu.gameserver.ai.poll.AIQuestion;
import com.aionemu.gameserver.configs.main.RatesConfig;
import com.aionemu.gameserver.model.TribeClass;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.templates.npc.NpcRating;
import com.aionemu.gameserver.utils.stats.StatFunctions;

/**
 * Grants PvE Divine Power progressively on each damaging hit instead of only on monster death.
 *
 * <p>Uses exact integer rational accumulation scaled by the target's live max HP so a single
 * full HP bar yields exactly {@link StatFunctions#calculateDPReward(Player, Creature)} with no
 * rounding drift or overshoot across any hit pattern. Healing restores HP that can be damaged
 * again for additional DP; training dummies and non-reward NPCs are excluded.
 */
public final class CombatDpService {

	private static final Set<TribeClass> TRAINING_DUMMY_TRIBES = EnumSet.of(
		TribeClass.TARGETBASFELT_DF1,
		TribeClass.TARGETBASFELT2_DF1,
		TribeClass.DUMMY,
		TribeClass.DUMMY2,
		TribeClass.YDUMMY,
		TribeClass.YDUMMY2,
		TribeClass.LDF5_DUMMY1,
		TribeClass.LDF5_DUMMY2,
		TribeClass.LF5_DUMMY1,
		TribeClass.LF5_DUMMY2,
		TribeClass.DF5_DUMMY1,
		TribeClass.DF5_DUMMY2
	);

	private static final ConcurrentHashMap<Integer, FightDpState> STATES = new ConcurrentHashMap<>();

	private CombatDpService() {
	}

	/**
	 * Credits combat DP to the attacking player (or master of a player summon/summoned object)
	 * for actual HP removed from {@code npc}. Must be called outside {@code CreatureLifeStats}' lock.
	 */
	public static void onDamage(Npc npc, Creature attacker, int actualDamage) {
		if (!RatesConfig.DP_PVE_IN_COMBAT || actualDamage <= 0 || npc == null || attacker == null)
			return;

		Creature master = attacker.getMaster();
		if (!(master instanceof Player player))
			return;
		if (player.isDead() || player.isMentor() || player.getPlayerClass().isStartingClass())
			return;
		if (isTrainingDummy(npc) || !npc.getAi().ask(AIQuestion.REWARD_AP_XP_DP_LOOT))
			return;

		int maxHp = npc.getGameStats().getMaxHp().getCurrent();
		if (maxHp <= 0)
			return;

		double mult = effectiveMultiplier(npc);
		if (mult <= 0.0)
			return;

		int fullRewardDp = scaleDp(StatFunctions.calculateDPReward(player, npc), mult);
		if (fullRewardDp <= 0)
			return;

		FightDpState state = STATES.computeIfAbsent(npc.getObjectId(), _ -> new FightDpState());
		int grant = state.recordHit(player.getObjectId(), actualDamage, maxHp, fullRewardDp);
		if (grant > 0)
			player.getCommonData().addCombatDp(grant);
	}

	/**
	 * Returns only the DP portion not already granted during combat for {@code player} on {@code npc},
	 * preventing double payout on death while preserving party/event full-credit kill rewards.
	 */
	public static int takeUnpaidDp(Npc npc, Player player, int expectedDeathDp) {
		if (!RatesConfig.DP_PVE_IN_COMBAT || expectedDeathDp <= 0 || npc == null || player == null)
			return Math.max(0, expectedDeathDp);

		double mult = effectiveMultiplier(npc);
		int adjustedDeathDp = scaleDp(expectedDeathDp, Math.min(1.0, mult));
		if (adjustedDeathDp <= 0)
			return 0;

		FightDpState state = STATES.get(npc.getObjectId());
		if (state == null)
			return adjustedDeathDp;

		return state.consumeUnpaid(player.getObjectId(), adjustedDeathDp);
	}

	public static double effectiveMultiplier(Npc npc) {
		return effectiveMultiplier(isBoss(npc));
	}

	static double effectiveMultiplier(boolean boss) {
		double mult = Math.max(0.0, RatesConfig.DP_PVE_IN_COMBAT_MULTIPLIER);
		if (boss)
			mult *= Math.max(0.0, RatesConfig.DP_PVE_IN_COMBAT_BOSS_MULTIPLIER);
		return mult;
	}

	public static boolean isBoss(Npc npc) {
		if (npc == null)
			return false;
		NpcRating rating = npc.getRating();
		return rating == NpcRating.ELITE || rating == NpcRating.HERO || rating == NpcRating.LEGENDARY;
	}

	static int scaleDp(int baseDp, double multiplier) {
		if (baseDp <= 0 || multiplier <= 0.0 || !Double.isFinite(multiplier))
			return 0;
		return (int) Math.min(Integer.MAX_VALUE, Math.floor(baseDp * multiplier));
	}

	/** Drops tracked combat DP state for {@code npc} on death, despawn, or full reset. */
	public static void clear(Npc npc) {
		if (npc != null)
			STATES.remove(npc.getObjectId());
	}

	public static boolean isTrainingDummy(Npc npc) {
		return npc != null && TRAINING_DUMMY_TRIBES.contains(npc.getObjectTemplate().getTribe());
	}

	static final class FightDpState {

		private final ConcurrentHashMap<Integer, PlayerProgress> players = new ConcurrentHashMap<>();

		int recordHit(int playerId, int actualDamage, int maxHp, int fullRewardDp) {
			if (actualDamage <= 0 || maxHp <= 0 || fullRewardDp <= 0)
				return 0;
			PlayerProgress progress = players.computeIfAbsent(playerId, _ -> new PlayerProgress(maxHp));
			return progress.addHit(actualDamage, maxHp, fullRewardDp);
		}

		int consumeUnpaid(int playerId, int expectedDeathDp) {
			if (expectedDeathDp <= 0)
				return 0;
			PlayerProgress progress = players.get(playerId);
			if (progress == null)
				return expectedDeathDp;
			return progress.consumeUnpaid(expectedDeathDp);
		}
	}

	static final class PlayerProgress {

		private int lastMaxHp;
		private long remainder;
		private int paid;

		PlayerProgress(int maxHp) {
			this.lastMaxHp = maxHp;
		}

		synchronized int addHit(int actualDamage, int maxHp, int fullRewardDp) {
			if (actualDamage <= 0 || maxHp <= 0 || fullRewardDp <= 0)
				return 0;
			if (lastMaxHp != maxHp) {
				if (lastMaxHp > 0 && remainder > 0) {
					remainder = (long) ((double) remainder * maxHp / lastMaxHp);
					if (remainder >= maxHp)
						remainder = maxHp - 1L;
				} else {
					remainder = 0;
				}
				lastMaxHp = maxHp;
			}
			long total = remainder + (long) fullRewardDp * actualDamage;
			int grant = (int) (total / maxHp);
			remainder = total % maxHp;
			if (grant > 0)
				paid = (int) Math.min(Integer.MAX_VALUE, (long) paid + grant);
			return grant;
		}

		synchronized int consumeUnpaid(int expectedDeathDp) {
			if (expectedDeathDp <= paid)
				return 0;
			int unpaid = expectedDeathDp - paid;
			paid = expectedDeathDp;
			return unpaid;
		}
	}
}
