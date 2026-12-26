package instance.dredgion;

import static com.aionemu.gameserver.network.aion.serverpackets.SM_SYSTEM_MESSAGE.STR_REBIRTH_MASSAGE_ME;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import com.aionemu.commons.utils.Rnd;
import com.aionemu.gameserver.ai.NpcAI;
import com.aionemu.gameserver.ai.manager.WalkManager;
import com.aionemu.gameserver.configs.main.GroupConfig;
import com.aionemu.gameserver.instance.handlers.GeneralInstanceHandler;
import com.aionemu.gameserver.model.Race;
import com.aionemu.gameserver.model.TribeClass;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.VisibleObject;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.gameobjects.player.Rates;
import com.aionemu.gameserver.model.instance.DredgionRoom;
import com.aionemu.gameserver.model.instance.InstanceProgressionType;
import com.aionemu.gameserver.model.instance.instancescore.InstanceScore;
import com.aionemu.gameserver.model.instance.instancescore.DredgionInstanceScore;
import com.aionemu.gameserver.model.instance.instancescore.PvpInstanceScore;
import com.aionemu.gameserver.model.instance.playerreward.PvpInstancePlayerReward;
import com.aionemu.gameserver.network.aion.instanceinfo.DredgionScoreWriter;
import com.aionemu.gameserver.network.aion.serverpackets.SM_INSTANCE_SCORE;
import com.aionemu.gameserver.network.aion.serverpackets.SM_SYSTEM_MESSAGE;
import com.aionemu.gameserver.questEngine.QuestEngine;
import com.aionemu.gameserver.questEngine.model.QuestEnv;
import com.aionemu.gameserver.services.abyss.AbyssPointsService;
import com.aionemu.gameserver.services.item.ItemService;
import com.aionemu.gameserver.services.player.PlayerReviveService;
import com.aionemu.gameserver.services.teleport.TeleportService;
import com.aionemu.gameserver.utils.PacketSendUtility;
import com.aionemu.gameserver.utils.PositionUtil;
import com.aionemu.gameserver.utils.ThreadPoolManager;
import com.aionemu.gameserver.world.WorldMapInstance;
import com.aionemu.gameserver.world.geo.GeoService;
import com.aionemu.gameserver.geoEngine.math.Vector3f;

/**
 * @author xTz
 */
public class DredgionInstance extends GeneralInstanceHandler {

	protected final List<DredgionRoom> dredgionRooms = new ArrayList<>();
	protected final AtomicInteger killedSurkanas = new AtomicInteger();
	protected final AtomicBoolean captainSpawned = new AtomicBoolean();
	protected AtomicBoolean isInstanceStarted = new AtomicBoolean();
	protected final AtomicBoolean instanceStopped = new AtomicBoolean();
	protected PvpInstanceScore<PvpInstancePlayerReward> instanceScore;
	private final static int MAX_PLAYERS_PER_FACTION = 6;
	private static final int BASE_PVP_KILL_POINTS = 60;
	private static final float COMEBACK_TIER1_MULTIPLIER = 1.5f;
	private static final float COMEBACK_TIER2_MULTIPLIER = 2.5f;
	private static final float[] BOT_START_COLUMNS = {0, -3, 3};
	private static final float[] BOT_START_ROWS = {-2, 2};
	private final Map<Integer, Vector3f> botStartReservations = new HashMap<>();
	private final List<Future<?>> matchTasks = Collections.synchronizedList(new ArrayList<>());
	private final List<Future<?>> lifecycleTasks = Collections.synchronizedList(new ArrayList<>());
	private final Race starboardRace = Rnd.nextInt(2) == 0 ? Race.ELYOS : Race.ASMODIANS;
	private Future<?> instanceTask;
	private volatile float losingGroupMultiplier = 1;
	private volatile boolean isInstanceDestroyed;

	public DredgionInstance(WorldMapInstance instance) {
		super(instance);
	}

	protected PvpInstancePlayerReward getPlayerReward(Player player) {
		if (instanceScore.getPlayerReward(player.getObjectId()) == null) {
			addPlayerToReward(player);
		}
		return instanceScore.getPlayerReward(player.getObjectId());
	}

	protected void captureRoom(Race race, int roomId) {
		for (DredgionRoom dredgionRoom : dredgionRooms) {
			if (dredgionRoom.getRoomId() == roomId) {
				dredgionRoom.captureRoom(race);
			}
		}
	}

	private void addPlayerToReward(Player player) {
		instanceScore.addPlayerReward(new PvpInstancePlayerReward(player.getObjectId(), player.getRace()));
	}

	protected void startInstanceTask() {
		dredgionScore().startClock(System.currentTimeMillis());
		matchTasks.add(ThreadPoolManager.getInstance().schedule(() -> {
			if (isInstanceDestroyed || instanceStopped.get())
				return;
			openFirstDoors();
			instanceScore.setInstanceProgressionType(InstanceProgressionType.START_PROGRESS);
			sendPacket();
		}, DredgionInstanceScore.PREPARATION_MS));
		instanceTask = ThreadPoolManager.getInstance().schedule(() -> stopInstance(instanceScore.getRaceWithHighestPoints()),
			DredgionInstanceScore.PREPARATION_MS + DredgionInstanceScore.MATCH_MS);
	}

	@Override
	public void onEnterInstance(final Player player) {
		if (!instanceScore.containsPlayer(player.getObjectId()))
			instanceScore.addPlayerReward(new PvpInstancePlayerReward(player.getObjectId(), player.getRace()));
		sendPacket();
	}

	@Override
	public void onInstanceCreate() {
		initializeInstance(4500, 2500, 3750);
	}

	protected void initializeInstance(int winnerAp, int loserAp, int drawAp) {
		instanceScore = new DredgionInstanceScore(winnerAp, loserAp, drawAp, starboardRace);
		instanceScore.setInstanceProgressionType(InstanceProgressionType.PREPARING);
		for (int i = 1; i < 15; i++) {
			dredgionRooms.add(new DredgionRoom(i));
		}
	}

	protected boolean isStarboard(Race race) {
		return race == starboardRace;
	}

	protected Race getStarboardRace() {
		return starboardRace;
	}

	protected Race getPortRace() {
		return starboardRace == Race.ELYOS ? Race.ASMODIANS : Race.ELYOS;
	}

	protected VisibleObject spawnDefenseShield(int npcId, float x, float y, float z, byte h, int staticId, Race ownerRace) {
		VisibleObject shield = spawn(npcId, x, y, z, h, staticId);
		if (shield != null && ownerRace != null && ownerRace != Race.NONE)
			dredgionScore().recordShieldOwner(shield.getObjectId(), ownerRace);
		return shield;
	}

	protected void clearDefenseShield(Npc shield) {
		if (shield != null)
			dredgionScore().clearShieldOwner(shield.getObjectId());
	}

	protected boolean shouldSpawnCaptain(boolean cabinSurkana) {
		int count = killedSurkanas.incrementAndGet();
		return (count >= 5 || cabinSurkana) && captainSpawned.compareAndSet(false, true);
	}

	protected void stopInstance(Race winnerRace) {
		if (!instanceStopped.compareAndSet(false, true))
			return;
		stopMatchTasks();
		dredgionScore().setWinnerRace(winnerRace);
		instanceScore.setInstanceProgressionType(InstanceProgressionType.END_PROGRESS);
		instance.forEachPlayer(p -> doReward(p, getPlayerReward(p), winnerRace));
		completeRun(p -> getPlayerReward(p) != null && getPlayerReward(p).getRace() == winnerRace);
		instance.forEachNpc(npc -> npc.getController().delete());
		lifecycleTasks.add(ThreadPoolManager.getInstance().schedule(() -> {
			if (!isInstanceDestroyed)
				instance.getPlayersInside().forEach(this::revivePlayerOnEnd);
		}, 10000));
		lifecycleTasks.add(ThreadPoolManager.getInstance().schedule(() -> {
			if (!isInstanceDestroyed)
				instance.getPlayersInside().forEach(this::leaveInstance);
		}, 60000));
		sendPacket();
	}

	public void doReward(Player player, PvpInstancePlayerReward reward, Race winningRace) {
		int scorePoints = instanceScore.getPointsByRace(reward.getRace());
		if (reward.getRace() == winningRace) {
			reward.setBaseAp(instanceScore.getWinnerApReward());
			reward.setBonusAp(2 * scorePoints / MAX_PLAYERS_PER_FACTION);
		} else {
			reward.setBaseAp(instanceScore.getLoserApReward());
			reward.setBonusAp(scorePoints / MAX_PLAYERS_PER_FACTION);
			if (winningRace == Race.NONE)
				reward.setBaseAp(instanceScore.getDrawApReward()); // Base AP are overridden in a draw case
		}
		distributeRewards(player, reward);
	}

	private void distributeRewards(Player player, PvpInstancePlayerReward reward) {
		QuestEnv env = new QuestEnv(null, player, 0);
		QuestEngine.getInstance().onDredgionReward(env);
		AbyssPointsService.addAp(player, Rates.AP_DREDGION.calcResult(player, reward.getBaseAp() + reward.getBonusAp()));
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
	public boolean onReviveEvent(Player player) {
		PacketSendUtility.sendPacket(player, STR_REBIRTH_MASSAGE_ME());
		PlayerReviveService.revive(player, 100, 100, false, 0);
		player.getGameStats().updateStatsAndSpeedVisually();
		portToStartPosition(player);
		return true;
	}

	protected void revivePlayerOnEnd(Player player) {
		if (player.isDead())
			PlayerReviveService.duelRevive(player);
	}

	@Override
	public boolean onDie(Player player, Creature lastAttacker) {
		if (instanceScore.getInstanceProgressionType() != InstanceProgressionType.START_PROGRESS)
			return true;
		Creature attacker = lastAttacker != null ? lastAttacker.getMaster() : null;
		if (!(attacker instanceof Player killer) || killer.getRace() == player.getRace())
			return true; // Pure PvE, self, or fall deaths do not deduct faction points.

		int killPoints = BASE_PVP_KILL_POINTS;
		int lossPoints = BASE_PVP_KILL_POINTS;
		Race leadingRace = instanceScore.getRaceWithHighestPoints();
		if (leadingRace != Race.NONE && killer.getRace() != leadingRace) {
			// Killer-bonus-only comeback scaling (max 2.5x at 3000+ deficit) so one kill cannot swing 1,920 pts.
			killPoints = Math.round(killPoints * losingGroupMultiplier);
		} else if (killer.getRace() == leadingRace && getPlayerReward(player).getPoints() <= 0) {
			return true; // Prevent farming zero-score players.
		}

		if (player.getAbyssRank().getRank().getId() - killer.getAbyssRank().getRank().getId() >= 4)
			killPoints = Math.round(killPoints * 1.6f);

		updateScore(killer, player, killPoints, true);
		updateScore(player, player, -lossPoints, false);
		return true;
	}

	private void addPointToPlayer(Player player, int points) {
		PvpInstancePlayerReward reward = getPlayerReward(player);
		if (points < 0)
			reward.setPoints(Math.max(0, reward.getPoints() + points));
		else
			reward.addPoints(points);
	}

	private void addPvPKillToPlayer(Player player) {
		getPlayerReward(player).addPvPKill();
	}

	private void addBalaurKillToPlayer(Player player) {
		getPlayerReward(player).addMonsterKillToPlayer();
	}

	protected void updateScore(Player player, Creature target, int points, boolean pvpKill) {
		if (points == 0)
			return;

		// group score
		int factionPointsBefore = instanceScore.getPointsByRace(player.getRace());
		instanceScore.addPointsByRace(player.getRace(), points);

		if (points < 0) {
			// Deduct death penalties directly from the defeated victim rather than living nearby teammates.
			addPointToPlayer(player, points);
			int actualFactionLoss = factionPointsBefore - instanceScore.getPointsByRace(player.getRace());
			if (actualFactionLoss > 0)
				PacketSendUtility.sendPacket(player,
					SM_SYSTEM_MESSAGE.STR_MSG_LOSE_SCORE_ENEMY(player.getName(), player.getRace().getL10n(), actualFactionLoss));
		} else {
			List<Player> playersToGainScore = new ArrayList<>();
			if (target != null && player.isInGroup()) {
				for (Player member : player.getPlayerGroup().getOnlineMembers()) {
					if (member.isDead())
						continue;
					if (PositionUtil.isInRange(member, target, GroupConfig.GROUP_MAX_DISTANCE))
						playersToGainScore.add(member);
				}
			}
			if (playersToGainScore.isEmpty())
				playersToGainScore.add(player);

			int share = points / playersToGainScore.size();
			int remainder = points % playersToGainScore.size();
			for (Player playerToGainScore : playersToGainScore) {
				int award = share + (remainder > 0 ? 1 : 0);
				if (remainder > 0)
					remainder--;
				if (award <= 0)
					continue;
				addPointToPlayer(playerToGainScore, award);
				if (target instanceof Npc npc) {
					PacketSendUtility.sendPacket(playerToGainScore, SM_SYSTEM_MESSAGE.STR_MSG_GET_SCORE(npc.getObjectTemplate().getL10n(), award));
				} else if (target instanceof Player) {
					PacketSendUtility.sendPacket(playerToGainScore, SM_SYSTEM_MESSAGE.STR_MSG_GET_SCORE(target.getName(), award));
				}
			}
		}

		// recalculate comeback multiplier (capped at 2.5x instead of 10x)
		int pointDifference = Math.abs(instanceScore.getAsmodiansPoints() - instanceScore.getElyosPoints());
		if (pointDifference >= 3000) {
			losingGroupMultiplier = COMEBACK_TIER2_MULTIPLIER;
		} else if (pointDifference >= 1000) {
			losingGroupMultiplier = COMEBACK_TIER1_MULTIPLIER;
		} else {
			losingGroupMultiplier = 1f;
		}

		// pvpKills for pvp and balaurKills for pve
		if (pvpKill && points > 0) {
			addPvPKillToPlayer(player);
		} else if (target instanceof Npc npc && isBalaurDefender(npc)) {
			addBalaurKillToPlayer(player);
		}
		sendPacket();
	}

	private static boolean isBalaurDefender(Npc npc) {
		TribeClass tribe = npc.getTribe();
		return npc.getRace() == Race.DRAKAN || tribe == TribeClass.XDRAKAN || tribe == TribeClass.XDRAKAN_PRIEST
			|| tribe == TribeClass.TDOWN_DRAKAN;
	}

	@Override
	public void onDie(Npc npc) {
		if (instanceScore.getInstanceProgressionType() != InstanceProgressionType.START_PROGRESS)
			return;
		Player mostPlayerDamage = npc.getAggroList().getMostPlayerDamage();
		if (mostPlayerDamage == null)
			return;
		int hpGauge = npc.getObjectTemplate().getHpGauge();
		if (hpGauge <= 5) {
			updateScore(mostPlayerDamage, npc, 12, false);
		} else if (hpGauge <= 9) {
			updateScore(mostPlayerDamage, npc, 32, false);
		} else {
			updateScore(mostPlayerDamage, npc, 42, false);
		}
	}

	@Override
	public void onInstanceDestroy() {
		isInstanceDestroyed = true;
		stopMatchTasks();
		cancelTasks(lifecycleTasks);
		instanceScore.clear();
	}

	protected void openFirstDoors() {
	}

	private void sendPacket() {
		PacketSendUtility.broadcastToMap(instance,
			new SM_INSTANCE_SCORE(instance.getMapId(), new DredgionScoreWriter(instanceScore, instance.getPlayersInside(), dredgionRooms),
				dredgionScore().timeRemaining(System.currentTimeMillis())));
	}

	private DredgionInstanceScore dredgionScore() {
		return (DredgionInstanceScore) instanceScore;
	}

	protected void sp(final int npcId, final float x, final float y, final float z, final byte h, final int time) {
		sp(npcId, x, y, z, h, 0, time);
	}

	protected void sp(final int npcId, final float x, final float y, final float z, final byte h, final int staticId, final int time) {
		matchTasks.add(ThreadPoolManager.getInstance().schedule(() -> {
			if (!isInstanceDestroyed && !instanceStopped.get()) {
				spawn(npcId, x, y, z, h, staticId);
			}
		}, time));
	}

	protected void sp(final int npcId, final float x, final float y, final float z, final byte h, final int time, final String walkerId) {
		matchTasks.add(ThreadPoolManager.getInstance().schedule(() -> {
			if (!isInstanceDestroyed && !instanceStopped.get() && spawn(npcId, x, y, z, h) instanceof Npc npc) {
				npc.getSpawn().setWalkerId(walkerId);
				WalkManager.startWalking((NpcAI) npc.getAi());
			}
		}, time));
	}

	protected void sendMsgByRace(final int msg, final Race race, int time) {
		matchTasks.add(ThreadPoolManager.getInstance().schedule(() -> {
			if (isInstanceDestroyed || instanceStopped.get())
				return;
			instance.forEachPlayer(player -> {
				if (player.getRace() == race || race == Race.PC_ALL) {
					PacketSendUtility.sendPacket(player, new SM_SYSTEM_MESSAGE(msg));
				}
			});
		}, time));
	}

	private void stopMatchTasks() {
		if (instanceTask != null) {
			instanceTask.cancel(true);
			instanceTask = null;
		}
		cancelTasks(matchTasks);
	}

	private static void cancelTasks(List<Future<?>> tasks) {
		synchronized (tasks) {
			for (Future<?> task : tasks) {
				if (task != null)
					task.cancel(false);
			}
			tasks.clear();
		}
	}

	@Override
	public InstanceScore<?> getInstanceScore() {
		return instanceScore;
	}

	@Override
	public void leaveInstance(Player player) {
		TeleportService.moveToInstanceExit(player, mapId, player.getRace());
	}

	@Override
	public void portToStartPosition(Player player) {
		boolean starboard = player.getRace() == starboardRace;
		float x = starboard ? 570.468f : 400.741f;
		float y = starboard ? 166.897f : 166.713f;
		float z = starboard ? 432.28986f : 432.290f;
		if (!player.isPlayerBot()) {
			TeleportService.teleportTo(player, instance, x, y, z);
			return;
		}
		var point = reserveBotStart(player, x, y, z);
		try {
			player.getMoveController().abortMove();
			TeleportService.teleportTo(player, instance, point.x, point.y, point.z);
		} finally {
			synchronized (botStartReservations) {
				botStartReservations.remove(player.getObjectId(), point);
			}
		}
	}

	private Vector3f reserveBotStart(Player bot, float x, float y, float z) {
		var geo = GeoService.getInstance();
		synchronized (botStartReservations) {
			var players = instance.getPlayersInside();
			for (float row : BOT_START_ROWS) {
				for (float column : BOT_START_COLUMNS) {
					float slotX = x + column, slotY = y + row;
					if (botStartReservations.values().stream().anyMatch(p -> Math.hypot(p.x - slotX, p.y - slotY) < 1.4)
						|| players.stream().anyMatch(p -> p != bot && p.isSpawned() && Math.abs(p.getZ() - z) < 1.5f
							&& Math.hypot(p.getX() - slotX, p.getY() - slotY) < 1.4))
						continue;
					var point = geo.findGroundMovementCollision(mapId, instance.getInstanceId(), x, y, z, slotX, slotY, z);
					if (Math.hypot(point.x - slotX, point.y - slotY) < .1 && Math.abs(point.z - z) < .3f
						&& geo.isPlayerBotLanding(mapId, instance.getInstanceId(), point.x, point.y, point.z)) {
						botStartReservations.put(bot.getObjectId(), point);
						return point;
					}
				}
			}
			return new Vector3f(x, y, z);
		}
	}
}
