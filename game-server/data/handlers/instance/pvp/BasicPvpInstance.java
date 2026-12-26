package instance.pvp;

import static com.aionemu.gameserver.network.aion.serverpackets.SM_SYSTEM_MESSAGE.STR_REBIRTH_MASSAGE_ME;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

import com.aionemu.commons.utils.Rnd;
import com.aionemu.gameserver.instance.handlers.GeneralInstanceHandler;
import com.aionemu.gameserver.model.Race;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.gameobjects.player.Rates;
import com.aionemu.gameserver.model.instance.InstanceProgressionType;
import com.aionemu.gameserver.model.instance.InstanceScoreType;
import com.aionemu.gameserver.model.instance.instancescore.InstanceScore;
import com.aionemu.gameserver.model.instance.instancescore.PvpInstanceScore;
import com.aionemu.gameserver.model.instance.playerreward.PvpInstancePlayerReward;
import com.aionemu.gameserver.network.aion.AionServerPacket;
import com.aionemu.gameserver.network.aion.instanceinfo.PvpInstanceScoreWriter;
import com.aionemu.gameserver.network.aion.serverpackets.SM_INSTANCE_SCORE;
import com.aionemu.gameserver.network.aion.serverpackets.SM_SYSTEM_MESSAGE;
import com.aionemu.gameserver.services.abyss.AbyssPointsService;
import com.aionemu.gameserver.services.abyss.GloryPointsService;
import com.aionemu.gameserver.services.item.ItemService;
import com.aionemu.gameserver.services.player.PlayerReviveService;
import com.aionemu.gameserver.services.teleport.TeleportService;
import com.aionemu.gameserver.utils.PacketSendUtility;
import com.aionemu.gameserver.utils.ThreadPoolManager;
import com.aionemu.gameserver.world.WorldMapInstance;

/**
 * Super class for all newer PvP instances introduced by 4.x updates:<br>
 * - Idgel Dome<br>
 * - Engulfed Ophidan Bridge<br>
 * - Kamar Battlefield<br>
 * - Iron Wall Warfront
 *
 * @author Estrayl
 */
public class BasicPvpInstance extends GeneralInstanceHandler {

	protected final List<Future<?>> tasks = new ArrayList<>();
	protected final AtomicBoolean instanceStopped = new AtomicBoolean(false);
	protected final int raceStartPosition = Rnd.nextInt(2);
	protected PvpInstanceScore<PvpInstancePlayerReward> instanceScore;
	protected long startTime;
	protected volatile boolean isInstanceDestroyed;

	public BasicPvpInstance(WorldMapInstance instance) {
		super(instance);
	}

	@Override
	public void onInstanceCreate() {
		if (instanceScore == null)
			return;

		instanceScore.addPointsByRace(Race.ELYOS, 1000);
		instanceScore.addPointsByRace(Race.ASMODIANS, 1000);
		updateProgress(InstanceProgressionType.REINFORCE_MEMBER);
		spawnFactionRelatedNpcs();
		tasks.add(ThreadPoolManager.getInstance().schedule(this::startPreparation, getReinforceMemberPhaseDelay()));
	}

	protected void spawnFactionRelatedNpcs() {
	}

	private void startPreparation() {
		if (isStopped() || isInstanceDestroyed)
			return;
		updateProgress(InstanceProgressionType.PREPARING);
		tasks.add(ThreadPoolManager.getInstance().schedule(this::onStart, 60000));
	}

	protected void onStart() {
	}

	protected boolean isStopped() {
		return instanceStopped.get();
	}

	protected int getMatchDurationMillis() {
		return 1200000;
	}

	protected void onScoreUpdated(Race race, int points) {
	}

	protected void onStop(boolean isBossKilled) {
		if (!instanceStopped.compareAndSet(false, true))
			return;
		cancelTasks();
		updateProgress(InstanceProgressionType.END_PROGRESS);

		Race winningRace = instanceScore.getRaceWithHighestPoints();
		instance.forEachPlayer(p -> {
			PvpInstancePlayerReward reward = instanceScore.getPlayerReward(p.getObjectId());
			if (reward != null)
				setAndDistributeRewards(p, reward, winningRace, isBossKilled);
		});
		completeRun(p -> {
			PvpInstancePlayerReward reward = instanceScore.getPlayerReward(p.getObjectId());
			return reward != null && reward.getRace() == winningRace;
		});
		instance.forEachNpc(npc -> npc.getController().delete());
		tasks.add(ThreadPoolManager.getInstance().schedule(() -> {
			if (!isInstanceDestroyed)
				instance.getPlayersInside().forEach(this::revivePlayerOnEnd);
		}, 10000));
		tasks.add(ThreadPoolManager.getInstance().schedule(() -> {
			if (!isInstanceDestroyed)
				instance.getPlayersInside().forEach(this::leaveInstance);
		}, 60000));
	}

	protected void setAndDistributeRewards(Player player, PvpInstancePlayerReward reward, Race winningRace, boolean isBossKilled) {

	}

	protected void distributeRewards(Player player, PvpInstancePlayerReward reward) {
		if (reward == null)
			return;
		PacketSendUtility.sendPacket(player, new SM_INSTANCE_SCORE(instance.getMapId(),
			new PvpInstanceScoreWriter(instanceScore, InstanceScoreType.SHOW_REWARD, player.getObjectId(), 0), getTime()));
		AbyssPointsService.addAp(player, Rates.AP_DREDGION.calcResult(player, reward.getBaseAp() + reward.getBonusAp()));
		int gpToAdd = reward.getBaseGp() + reward.getBonusGp();
		if (gpToAdd > 0)
			GloryPointsService.addGp(player.getObjectId(), Rates.GP.calcResult(player, gpToAdd));
		if (reward.getReward1ItemId() > 0)
			ItemService.addItem(player, reward.getReward1ItemId(), reward.getReward1Count() + reward.getReward1BonusCount(), true);
		if (reward.getReward2ItemId() > 0)
			ItemService.addItem(player, reward.getReward2ItemId(), reward.getReward2Count() + reward.getReward2BonusCount(), true);
		if (reward.getReward3ItemId() > 0)
			ItemService.addItem(player, reward.getReward3ItemId(), reward.getReward3Count(), true);
		if (reward.getReward4ItemId() > 0)
			ItemService.addItem(player, reward.getReward4ItemId(), reward.getReward4Count(), true);
		if (reward.getBonusRewardItemId() > 0)
			ItemService.addItem(player, reward.getBonusRewardItemId(), reward.getBonusRewardCount(), true);
	}

	@Override
	public void leaveInstance(Player player) {
		if (instance.equals(player.getWorldMapInstance()))
			TeleportService.moveToInstanceExit(player, mapId, player.getRace());
	}

	@Override
	public void onLeaveInstance(Player player) {
		super.onLeaveInstance(player);
		PvpInstancePlayerReward reward = instanceScore.getPlayerReward(player.getObjectId());
		if (reward != null && instanceScore.getInstanceProgressionType() != InstanceProgressionType.END_PROGRESS)
			instanceScore.removePlayerReward(reward);
		sendPacket(new SM_INSTANCE_SCORE(instance.getMapId(),
			new PvpInstanceScoreWriter(instanceScore, InstanceScoreType.PLAYER_QUIT, player.getObjectId(), 0), getTime()));
	}

	@Override
	public boolean onDie(Player victim, Creature lastAttacker) {
		sendPacket(new SM_INSTANCE_SCORE(instance.getMapId(),
			new PvpInstanceScoreWriter(instanceScore, InstanceScoreType.UPDATE_PLAYER_BUFF_STATUS, victim.getObjectId(), 60), getTime()));
		if (!instanceScore.isStartProgress() || isStopped())
			return true;

		Creature attacker = lastAttacker != null ? lastAttacker.getMaster() : null;
		if (!(attacker instanceof Player killer) || killer.getRace() == victim.getRace())
			return true; // Pure PvE, self, or fall deaths do not deduct faction points.

		int killPoints = 200;
		Race leadingRace = instanceScore.getRaceWithHighestPoints();
		PvpInstancePlayerReward victimReward = instanceScore.getPlayerReward(victim.getObjectId());
		if (leadingRace != Race.NONE && killer.getRace() != leadingRace) {
			if (getTime() <= 600000)
				killPoints += 100; // Final 10 minutes: outplayed faction gets bonus points
		} else if (killer.getRace() == leadingRace && (victimReward == null || victimReward.getPoints() <= 0)) {
			return true; // Prevent farming zero-score players.
		}

		if (victim.getAbyssRank().getRank().getId() - killer.getAbyssRank().getRank().getId() >= 4)
			killPoints = Math.round(killPoints * 1.6f);

		updatePoints(killer, killer.getRace(), null, killPoints, false, true);
		updatePoints(victim, victim.getRace(), null, -100, true, false);
		return true;
	}

	@Override
	public boolean onReviveEvent(Player player) {
		PacketSendUtility.sendPacket(player, STR_REBIRTH_MASSAGE_ME());
		PlayerReviveService.revive(player, 100, 100, false, 0);
		player.getGameStats().updateStatsAndSpeedVisually();
		portToStartPosition(player);
		sendPacket(new SM_INSTANCE_SCORE(instance.getMapId(),
			new PvpInstanceScoreWriter(instanceScore, InstanceScoreType.UPDATE_PLAYER_BUFF_STATUS, player.getObjectId(), 0), getTime()));
		return true;
	}

	@Override
	public void onEnterInstance(Player player) {
		if (!instanceScore.containsPlayer(player.getObjectId()))
			instanceScore.addPlayerReward(new PvpInstancePlayerReward(player.getObjectId(), player.getRace()));

		sendPacket(new SM_INSTANCE_SCORE(instance.getMapId(),
			new PvpInstanceScoreWriter(instanceScore, InstanceScoreType.INIT_PLAYER, player.getObjectId(), 0), getTime()));
		sendPacket(new SM_INSTANCE_SCORE(instance.getMapId(),
			new PvpInstanceScoreWriter(instanceScore, InstanceScoreType.UPDATE_INSTANCE_BUFFS_AND_SCORE, instance.getPlayersInside()), getTime()));
		sendPacket(new SM_INSTANCE_SCORE(instance.getMapId(),
			new PvpInstanceScoreWriter(instanceScore, InstanceScoreType.UPDATE_PLAYER_BUFF_STATUS, player.getObjectId(), 0), getTime()));
	}

	@Override
	public void onInstanceDestroy() {
		isInstanceDestroyed = true;
		cancelTasks();
	}

	protected int getReinforceMemberPhaseDelay() {
		return 60000;
	}

	protected int getTime() {
		int current = (int) Math.max(0L, System.currentTimeMillis() - startTime);
		return switch (instanceScore.getInstanceProgressionType()) {
			case REINFORCE_MEMBER -> Math.max(0, getReinforceMemberPhaseDelay() - current);
			case PREPARING -> Math.max(0, 60000 - current);
			case START_PROGRESS, END_PROGRESS -> Math.max(0, getMatchDurationMillis() - current);
		};
	}

	protected void updateProgress(InstanceProgressionType progressionType) {
		instanceScore.setInstanceProgressionType(progressionType);
		startTime = System.currentTimeMillis(); // Reset start time
		sendPacket(
			new SM_INSTANCE_SCORE(instance.getMapId(), new PvpInstanceScoreWriter(instanceScore, InstanceScoreType.UPDATE_INSTANCE_PROGRESS), getTime()));
		sendPacket(new SM_INSTANCE_SCORE(instance.getMapId(),
			new PvpInstanceScoreWriter(instanceScore, InstanceScoreType.UPDATE_ALL_PLAYER_INFO, instance.getPlayersInside()), getTime()));
		sendPacket(new SM_INSTANCE_SCORE(instance.getMapId(),
			new PvpInstanceScoreWriter(instanceScore, InstanceScoreType.UPDATE_INSTANCE_BUFFS_AND_SCORE, instance.getPlayersInside()), getTime()));
	}

	protected void updatePoints(Player player, Race race, String npcL10n, int points) {
		updatePoints(player, race, npcL10n, points, false, false);
	}

	protected void updatePoints(Player player, Race race, String npcL10n, int points, boolean isVictim, boolean shouldRewardPvpKill) {
		if (!instanceScore.isStartProgress() || isStopped())
			return;

		int factionBefore = instanceScore.getPointsByRace(race);
		instanceScore.addPointsByRace(race, points);
		if (player != null) {
			PvpInstancePlayerReward pReward = instanceScore.getPlayerReward(player.getObjectId());
			if (pReward != null) {
				if (points < 0)
					pReward.setPoints(Math.max(0, pReward.getPoints() + points));
				else
					pReward.addPoints(points);
			}
			if (isVictim) {
				int actualLoss = factionBefore - instanceScore.getPointsByRace(race);
				sendPacket(SM_SYSTEM_MESSAGE.STR_MSG_LOSE_SCORE_ENEMY(player.getName(), race.getL10n(),
					actualLoss > 0 ? actualLoss : Math.abs(points)));
			} else {
				if (shouldRewardPvpKill) {
					instanceScore.incrementKillsByRace(race);
					if (pReward != null)
						pReward.addPvPKill();
					PacketSendUtility.sendPacket(player, SM_SYSTEM_MESSAGE.STR_MSG_GET_SCORE_FOR_ENEMY(points));
				} else if (npcL10n != null) {
					PacketSendUtility.sendPacket(player, SM_SYSTEM_MESSAGE.STR_MSG_GET_SCORE(npcL10n, points));
				}
			}
		}
		sendPacket(
			new SM_INSTANCE_SCORE(instance.getMapId(), new PvpInstanceScoreWriter(instanceScore, InstanceScoreType.UPDATE_FACTION_SCORE, race), getTime()));
		sendPacket(new SM_INSTANCE_SCORE(instance.getMapId(),
			new PvpInstanceScoreWriter(instanceScore, InstanceScoreType.UPDATE_ALL_PLAYER_INFO, instance.getPlayersInside()), getTime()));
		onScoreUpdated(race, points);
	}

	protected void revivePlayerOnEnd(Player player) {
		if (player.isDead())
			PlayerReviveService.duelRevive(player);
	}

	protected void sendPacket(AionServerPacket packet) {
		PacketSendUtility.broadcastToMap(instance, packet);
	}

	protected void cancelTasks() {
		for (Future<?> task : tasks)
			if (task != null && !task.isCancelled())
				task.cancel(true);
	}

	@Override
	public InstanceScore<?> getInstanceScore() {
		return instanceScore;
	}
}
