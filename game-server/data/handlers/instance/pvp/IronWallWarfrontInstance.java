package instance.pvp;

import java.util.concurrent.atomic.AtomicBoolean;

import com.aionemu.commons.utils.Rnd;
import com.aionemu.gameserver.instance.handlers.InstanceID;
import com.aionemu.gameserver.model.Race;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.instance.InstanceProgressionType;
import com.aionemu.gameserver.model.instance.instancescore.PvpInstanceScore;
import com.aionemu.gameserver.model.instance.playerreward.PvpInstancePlayerReward;
import com.aionemu.gameserver.services.teleport.TeleportService;
import com.aionemu.gameserver.utils.ThreadPoolManager;
import com.aionemu.gameserver.world.WorldMapInstance;

/**
 * @author Tibald
 */
@InstanceID(301220000)
public class IronWallWarfrontInstance extends BasicPvpInstance {

	private static final int MAX_PLAYERS_PER_FACTION = 24;
	private static final int MATCH_DURATION_MS = 2400000;
	private static final int WIN_SCORE_DIFF = 30000;
	private final AtomicBoolean bossKilled = new AtomicBoolean();

	public IronWallWarfrontInstance(WorldMapInstance instance) {
		super(instance);
	}

	@Override
	protected void spawnFactionRelatedNpcs() {
		Race sideARace = raceStartPosition == 0 ? Race.ELYOS : Race.ASMODIANS;
		Race sideBRace = raceStartPosition == 0 ? Race.ASMODIANS : Race.ELYOS;

		int sideAStatue = sideARace == Race.ELYOS ? 233529 : 233509;
		int sideBStatue = sideBRace == Race.ELYOS ? 233529 : 233509;
		spawn(sideAStatue, 282.8941f, 397.1582f, 238.19958f, (byte) 17);
		spawn(sideAStatue, 288.48572f, 391.0157f, 238.44504f, (byte) 17);
		spawn(sideAStatue, 330.5174f, 626.4679f, 247.56335f, (byte) 47);
		spawn(sideAStatue, 336.02963f, 632.04083f, 247.60094f, (byte) 47);
		spawn(sideBStatue, 583.67206f, 706.60284f, 221.16817f, (byte) 70);
		spawn(sideBStatue, 589.2145f, 699.71484f, 220.97418f, (byte) 70);
		spawn(sideBStatue, 704.6312f, 636.25616f, 212.23868f, (byte) 37);
		spawn(sideBStatue, 711.9732f, 639.1954f, 212.27075f, (byte) 37);

		int sideAQuestNpc = sideARace == Race.ELYOS ? 802055 : 802054; // Demades / Lundvarr
		int sideBQuestNpc = sideBRace == Race.ELYOS ? 802055 : 802054;
		spawn(sideAQuestNpc, 275.96332f, 388.9553f, 238.80952f, (byte) 0);
		spawn(sideAQuestNpc, 339.92102f, 616.5719f, 248.19652f, (byte) 30);
		spawn(sideBQuestNpc, 596.2369f, 708.6041f, 221.5747f, (byte) 60);
		spawn(sideBQuestNpc, 708.82666f, 622.88904f, 213.18858f, (byte) 7);
	}

	@Override
	protected void onStart() {
		if (isStopped())
			return;
		instance.getPlayersInside().forEach(this::portToStartPosition); // split alliance groups 1000..1003
		updateProgress(InstanceProgressionType.START_PROGRESS);
		openFirstDoors();
		tasks.add(ThreadPoolManager.getInstance().schedule(() -> {
			if (!isStopped())
				onStop(false);
		}, getMatchDurationMillis()));
	}

	@Override
	protected void setAndDistributeRewards(Player player, PvpInstancePlayerReward reward, Race winningRace, boolean isBossKilled) {
		if (reward == null)
			return;
		int scorePoints = instanceScore.getPointsByRace(reward.getRace());
		if (reward.getRace() == winningRace) {
			reward.setBaseAp(instanceScore.getWinnerApReward() + (isBossKilled ? 3850 : 0)); // increased by 3850 if pashid is killed
			reward.setBonusAp(2 * scorePoints / MAX_PLAYERS_PER_FACTION);
			reward.setBaseGp(100);
			reward.setReward1(186000243, 9, 0); // Fragmented Ceramium
			if (isBossKilled) {
				reward.setReward2(188052729, 1, 0); // Eternal Bastion Warfront Reward Chest
				if (Rnd.chance() < 5)
					reward.setReward3(188950020, 1); // CUSTOM: Special Courier Pass (Abyss Mythic/Lv. 61-65)
			}
		} else {
			reward.setBaseAp(instanceScore.getLoserApReward());
			reward.setBonusAp(scorePoints / MAX_PLAYERS_PER_FACTION);
			reward.setBaseGp(10);
			if (winningRace == Race.NONE)
				reward.setBaseAp(instanceScore.getDrawApReward()); // Base AP are overridden in a draw case
		}
		distributeRewards(player, reward);
	}

	@Override
	protected void onScoreUpdated(Race race, int points) {
		if (bossKilled.get() || isStopped())
			return;
		int diff = Math.abs(instanceScore.getAsmodiansPoints() - instanceScore.getElyosPoints());
		if (diff >= WIN_SCORE_DIFF)
			onStop(false);
	}

	@Override
	public void onDie(Npc npc) {
		if (isStopped() || !instanceScore.isStartProgress())
			return;
		Player player = npc.getAggroList().getMostPlayerDamage();
		if (player == null) {
			if (npc.getNpcId() == 233544 && bossKilled.compareAndSet(false, true))
				onStop(true);
			return;
		}
		if (npc.getNpcId() == 233544) {
			// Award Pashid's 30000 points before stopping so his kill counts toward the winner and keeps boss rewards.
			if (!bossKilled.compareAndSet(false, true))
				return;
			updatePoints(player, player.getRace(), npc.getObjectTemplate().getL10n(), 30000);
			onStop(true);
			return;
		}
		int points = 0;
		switch (npc.getNpcId()) {
			case 233565: // Loose Wall
			case 233566: // Rear Portcullis
			case 233567: // Main Portcullis
			case 233568: // Right Gate
			case 233569: // Left Gate
				points = 1500;
				break;
			case 233550: // Pashid Supply Base Beta Officer
			case 233551: // Pashid Military Supply Base Officer
			case 233552: // Pashid Supply Base Alpha Officer
			case 233553: // Pashid Artillery Base Officer
			case 233554: // Pashid Sentry Post Alpha Officer
			case 233555: // Pashid Sentry Post Beta Officer
			case 233556: // Pashid Holy Grounds Officer
			case 233557: // Pashid Command Center Officer
			case 233558: // Pashid Headquarters Alpha Officer
			case 233559: // Pashid Headquarters Beta Officer
				points = 1000;
				break;
			case 233509: // Asmodian Guardian Statue
			case 233529: // Elyos Guardian Statue
				if (npc.getRace() != player.getRace())
					points = 1000;
				break;
			case 233563: // Pashid Supplies
				points = 500;
				break;
			case 233742: // Pashid Aetheric Cannon
			case 233743: // Pashid Aetheric Cannon
			case 233744: // Pashid Aetheric Cannon
			case 233745: // Pashid Aetheric Cannon
			case 233746: // Pashid Field Gun
			case 233747: // Pashid Field Gun
			case 233748: // Pashid Field Gun
			case 233749: // Pashid Field Gun
				points = 400;
				break;
			case 233537: // Pashid Beastmaster
				points = 250;
				break;
			case 233547: // Pashid Summoner Captain
			case 233548: // Pashid Defender Captain
				points = 200;
				break;
			case 233560: // Pashid Pathfinder
				points = 150;
				break;
			case 233543: // Pashid Scout
				points = 120;
				break;
			case 233541: // Pashid Watcher
			case 233549: // Pashid Sentinel
				points = 80;
				break;
			case 233512: // Supply Box
			case 233513: // Supply Box
			case 233514: // Supply Box
			case 233515: // Supply Box
			case 233516: // Supply Box
				points = 50;
				break;
		}
		if (points > 0) {
			updatePoints(player, player.getRace(), npc.getObjectTemplate().getL10n(), points);
		}
	}

	private void openFirstDoors() {
		instance.setDoorState(2, true);
		instance.setDoorState(17, true);
		instance.setDoorState(26, true);
		instance.setDoorState(35, true);
	}

	@Override
	protected int getReinforceMemberPhaseDelay() {
		return 120000;
	}

	@Override
	protected int getMatchDurationMillis() {
		return MATCH_DURATION_MS;
	}

	@Override
	public void onInstanceCreate() {
		instanceScore = new PvpInstanceScore<>(8400, 1680, 5040); // No info found for draws, so let's guess
		super.onInstanceCreate();
	}

	@Override
	public void portToStartPosition(Player player) {
		int groupId = player.isInAlliance() && player.getPlayerAllianceGroup() != null
			? player.getPlayerAllianceGroup().getObjectId() : 1000;
		boolean useAlternativePos = groupId == 1001 || groupId == 1003;
		if (player.getRace() == Race.ELYOS && raceStartPosition == 0 || player.getRace() == Race.ASMODIANS && raceStartPosition != 0) {
			if (useAlternativePos)
				TeleportService.teleportTo(player, instance, 274.143f, 384.335f, 239.973f, (byte) 14);
			else
				TeleportService.teleportTo(player, instance, 342.138f, 616.856f, 248.197f, (byte) 35);
		} else {
			if (useAlternativePos)
				TeleportService.teleportTo(player, instance, 598.229f, 712.984f, 223.306f, (byte) 73);
			else
				TeleportService.teleportTo(player, instance, 711.403f, 621.797f, 213.276f, (byte) 31);
		}
	}
}
