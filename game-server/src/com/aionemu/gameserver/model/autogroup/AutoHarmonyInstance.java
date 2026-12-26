package com.aionemu.gameserver.model.autogroup;

import java.util.*;

import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.instance.instancescore.HarmonyArenaScore;
import com.aionemu.gameserver.model.instance.playerreward.HarmonyGroupReward;
import com.aionemu.gameserver.model.team.TeamType;
import com.aionemu.gameserver.model.team.group.PlayerGroup;
import com.aionemu.gameserver.model.team.group.PlayerGroupService;
import com.aionemu.gameserver.network.aion.serverpackets.SM_SYSTEM_MESSAGE;
import com.aionemu.gameserver.services.AutoGroupService;
import com.aionemu.gameserver.services.autogroup.AutoGroupUtility;
import com.aionemu.gameserver.utils.PacketSendUtility;
import com.aionemu.gameserver.world.WorldMapInstance;

/**
 * @author xTz, Estrayl
 */
public class AutoHarmonyInstance extends AutoInstance {

	private final HashMap<Integer, List<AGPlayer>> groups = new HashMap<>();

	public AutoHarmonyInstance(AutoGroupType agt) {
		super(agt);
		groups.put(0, new ArrayList<>());
		groups.put(1, new ArrayList<>());
	}

	@Override
	public void onInstanceCreate(WorldMapInstance instance) {
		super.onInstanceCreate(instance);
		HarmonyArenaScore score = (HarmonyArenaScore) instance.getInstanceHandler().getInstanceScore();
		score.setDifficultyId(agt.getDifficultId());
	}

	@Override
	public synchronized AGQuestion addLookingForParty(LookingForParty lookingForParty) {
		if (isRegistrationDisabled(lookingForParty) || registeredAGPlayers.size() >= getMaxPlayers())
			return AGQuestion.FAILED;

		AGQuestion question = canAddParty(groups.get(0), lookingForParty);
		if (question == AGQuestion.FAILED)
			question = canAddParty(groups.get(1), lookingForParty);
		return question;
	}

	@Override
	public void onPressEnter(Player player) {
		if (agt.isHarmonyArena() && !AutoGroupUtility.serverOwnedBot(player)) {
			if (!removeItem(player, 186000184, 1)) {
				PacketSendUtility.sendPacket(player, SM_SYSTEM_MESSAGE.STR_MSG_INSTANCE_CANT_ENTER_WITHOUT_ITEM());
				AutoGroupService.getInstance().cancelEnter(player, agt.getTemplate().getMaskId());
				return;
			}
		}
		((HarmonyArenaScore) instance.getInstanceHandler().getInstanceScore()).portToPosition(player);
		instance.register(player.getObjectId());
	}

	@Override
	public synchronized void onEnterInstance(Player player) {
		super.onEnterInstance(player);
		if (player.isInGroup()) {
			return;
		}
		int playerId = player.getObjectId();
		AGPlayer agPlayer = registeredAGPlayers.get(playerId);
		Map.Entry<Integer, List<AGPlayer>> groupEntry = getGroupEntry(playerId);
		if (agPlayer == null || groupEntry == null)
			return;

		HarmonyArenaScore score = (HarmonyArenaScore) instance.getInstanceHandler().getInstanceScore();
		List<Player> players = findPlayersInInstance(groupEntry.getValue());
		players.remove(player);

		PlayerGroup pg = players.isEmpty() ? null : players.getFirst().getPlayerGroup();
		if (pg == null) { // Create Group
			PlayerGroup newGroup = PlayerGroupService.createGroup(player, player, TeamType.AUTO_GROUP, 0);
			int groupId = newGroup.getObjectId();
			if (!instance.isRegistered(groupId)) {
				instance.register(groupId);
				HarmonyGroupReward reward = new HarmonyGroupReward(groupEntry.getKey(), 12000, (byte) 7, groupId);
				reward.addPlayer(agPlayer);
				score.addHarmonyGroup(reward);
			}
		} else { // Add To Group
			PlayerGroupService.addPlayer(pg, player);
			HarmonyGroupReward reward = score.getGroupReward(pg.getLeader().getObjectId());
			if (reward == null) {
				reward = new HarmonyGroupReward(groupEntry.getKey(), 12000, (byte) 7, pg.getObjectId());
				for (Player existing : pg.getMembers()) {
					AGPlayer existingAg = registeredAGPlayers.get(existing.getObjectId());
					if (existingAg != null && !reward.containsPlayer(existing.getObjectId()))
						reward.addPlayer(existingAg);
				}
				score.addHarmonyGroup(reward);
			}
			if (!reward.containsPlayer(playerId))
				reward.addPlayer(agPlayer);
		}

		if (!instance.isRegistered(playerId)) {
			instance.register(playerId);
		}
	}

	@Override
	public void onLeaveInstance(Player player) {
		unregister(player);
		PlayerGroupService.removePlayer(player);
	}

	@Override
	public synchronized void unregister(Player player) {
		AGPlayer agp = registeredAGPlayers.get(player.getObjectId());
		if (agp != null) {
			groups.get(0).remove(agp);
			groups.get(1).remove(agp);
		}
		super.unregister(player);
	}

	private List<Player> findPlayersInInstance(List<AGPlayer> group) {
		List<Player> _players = new ArrayList<>();
		for (AGPlayer agp : group) {
			for (Player p : instance.getPlayersInside()) {
				if (p.getObjectId() == agp.objectId()) {
					_players.add(p);
					break;
				}
			}
		}
		return _players;
	}

	private Map.Entry<Integer, List<AGPlayer>> getGroupEntry(int playerObjId) {
		AGPlayer agp = registeredAGPlayers.get(playerObjId);
		if (agp != null) {
			Set<Map.Entry<Integer, List<AGPlayer>>> entrySet = groups.entrySet();
			for (Map.Entry<Integer, List<AGPlayer>> entry : entrySet) {
				if (entry.getValue().contains(agp))
					return entry;
			}
		}
		return null;
	}

	private AGQuestion canAddParty(List<AGPlayer> group, LookingForParty lfp) {
		if (group.size() + lfp.getMembers().size() > 3)
			return AGQuestion.FAILED;
		if (!group.isEmpty() && group.getFirst().race() != lfp.getRace())
			return AGQuestion.FAILED;

		for (Map.Entry<Integer, AGPlayer> entry : lfp.getMembers().entrySet()) {
			group.add(entry.getValue());
			registeredAGPlayers.put(entry.getKey(), entry.getValue());
		}
		return instance != null ? AGQuestion.ADDED : registeredAGPlayers.size() == getMaxPlayers() ? AGQuestion.READY : AGQuestion.ADDED;
	}
}
