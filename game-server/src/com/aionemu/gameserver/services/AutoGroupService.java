package com.aionemu.gameserver.services;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;

import com.aionemu.gameserver.configs.main.AutoGroupConfig;
import com.aionemu.gameserver.model.ChatType;
import com.aionemu.gameserver.model.autogroup.*;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.team.alliance.PlayerAllianceService;
import com.aionemu.gameserver.model.team.group.PlayerGroupService;
import com.aionemu.gameserver.network.aion.serverpackets.SM_AUTO_GROUP;
import com.aionemu.gameserver.network.aion.serverpackets.SM_MESSAGE;
import com.aionemu.gameserver.network.aion.serverpackets.SM_SYSTEM_MESSAGE;
import com.aionemu.gameserver.services.autogroup.AutoGroupUtility;
import com.aionemu.gameserver.services.instance.InstanceService;
import com.aionemu.gameserver.services.instance.PeriodicInstanceManager;
import com.aionemu.gameserver.services.instance.PvPArenaService;
import com.aionemu.gameserver.utils.PacketSendUtility;
import com.aionemu.gameserver.utils.ThreadPoolManager;
import com.aionemu.gameserver.world.World;
import com.aionemu.gameserver.world.WorldMapInstance;

/**
 * @author xTz, Estrayl
 */
public class AutoGroupService {

	private static final long INVITE_TIMEOUT_MS = 120000L;

	private final Map<WorldMapInstance, AutoInstance> autoInstances = new ConcurrentHashMap<>();
	private final Map<Integer, List<LookingForParty>> lookingParties = new ConcurrentHashMap<>();
	private final Set<Integer> penalties = ConcurrentHashMap.newKeySet();
	private final Map<Integer, CompanionEntry> companionEntries = new ConcurrentHashMap<>();
	private final Map<InviteKey, Future<?>> inviteTimeoutTasks = new ConcurrentHashMap<>();

	private record CompanionEntry(Player owner, Player bot, AutoInstance instance, long expiresAt) {
	}

	private record InviteKey(int objectId, WorldMapInstance instance) {
	}

	private AutoGroupService() {
	}

	public void startLooking(Player player, int maskId, EntryRequestType ert) {
		AutoGroupType agt = AutoGroupType.getAGTByMaskId(maskId);
		if (agt == null || !canRegister(player, ert, agt))
			return;
		List<LookingForParty> lfps = lookingParties.computeIfAbsent(maskId, k -> new ArrayList<>());
		LookingForParty lfp;
		synchronized (lfps) {
			lfp = getSearchEntry(player.getObjectId(), lfps);
			if (lfp != null) {
				PacketSendUtility.sendPacket(player, SM_SYSTEM_MESSAGE.STR_MSG_CANT_INSTANCE_ALREADY_REGISTERED(agt.getTemplate().getInstanceMapId()));
				return;
			}
			lfp = new LookingForParty(player, ert, maskId);
			lfps.add(lfp);

			AutoGroupUtility.sendSuccessfulRegistration(lfp, player.getName(), agt, maskId);
			if (AutoGroupConfig.ANNOUNCE_BATTLEGROUND_REGISTRATIONS && agt.isPeriodicInstance() && ert == EntryRequestType.GROUP_ENTRY
				&& lfps.stream().filter(s -> s.getRace() == player.getRace()).count() == 1) {
				PacketSendUtility.broadcastToWorld(
					new SM_MESSAGE(0, null, player.getRace().getL10n() + " have registered for " + agt.getL10n() + ".", ChatType.BRIGHT_YELLOW_CENTER),
					p -> p.getRace() != player.getRace() && agt.isInLvlRange(p.getLevel()));
			}

			if (!checkInstancesForOpenQuickEntries(lfp, maskId))
				checkQueueForNewMatches(maskId);
		}
	}

	private void checkQueueForNewMatches(int maskId) {
		List<LookingForParty> queuedParties = lookingParties.get(maskId);
		if (queuedParties == null || queuedParties.isEmpty())
			return;
		AutoGroupType agt = AutoGroupType.getAGTByMaskId(maskId);
		if (agt == null)
			return;
		synchronized (queuedParties) {
			queuedParties.sort(null);

			for (int i = 0; i < queuedParties.size(); i++) {
				AutoInstance autoInstance = agt.createAutoInstance();
				LookingForParty lfp = queuedParties.get(i);
				AGQuestion question = autoInstance.addLookingForParty(lfp);
				if (question == AGQuestion.FAILED)
					continue;
				List<LookingForParty> filteredParties = new ArrayList<>();
				filteredParties.add(lfp);
				if (question != AGQuestion.READY) {
					for (int j = i + 1; j < queuedParties.size(); j++) {
						lfp = queuedParties.get(j);
						question = autoInstance.addLookingForParty(lfp);
						if (question != AGQuestion.FAILED) {
							filteredParties.add(lfp);
							if (question == AGQuestion.READY)
								break;
						}
					}
				}
				if (question == AGQuestion.READY) {
					createNewInstance(autoInstance, agt, filteredParties, maskId);
					break;
				}
			}
		}
	}

	private void createNewInstance(AutoInstance autoInstance, AutoGroupType agt, List<LookingForParty> filteredParties, int maskId) {
		WorldMapInstance instance = InstanceService.getNextAvailableInstance(agt.getTemplate().getInstanceMapId(), 0, agt.getDifficultId(), null,
			autoInstance.getMaxPlayers(), false);
		autoInstance.onInstanceCreate(instance);
		autoInstances.put(instance, autoInstance);
		for (LookingForParty lfp : filteredParties) {
			removeSearchEntry(lfp);
			lfp.setStartEnterTime();
			lfp.getMembers().keySet().forEach(id -> {
				searchAndRemoveAdditionalRegistrations(id);
				AutoGroupUtility.sendWindowToPlayerIfOnline(id, maskId, 4);
				scheduleInviteTimeout(id, autoInstance);
			});
		}
	}

	private boolean checkInstancesForOpenQuickEntries(LookingForParty lfp, int maskId) {
		if (lfp.getEntryRequestType() != EntryRequestType.QUICK_GROUP_ENTRY || lfp.isOnStartEnterTask())
			return false;
		for (AutoInstance autoInstance : autoInstances.values()) {
			if (autoInstance.getAutoGroupType().getTemplate().getMaskId() == maskId && autoInstance.addLookingForParty(lfp) == AGQuestion.ADDED) {
				removeSearchEntry(lfp);
				lfp.setStartEnterTime();
				AutoGroupUtility.sendWindowToPlayerIfOnline(lfp.getLeaderObjId(), maskId, 4);
				scheduleInviteTimeout(lfp.getLeaderObjId(), autoInstance);
				searchAndRemoveAdditionalRegistrations(lfp.getLeaderObjId());
				return true;
			}
		}
		return false;
	}

	private void checkQueueForQuickEntries(AutoInstance autoInstance) {
		int maskId = autoInstance.getAutoGroupType().getTemplate().getMaskId();
		List<LookingForParty> parties = lookingParties.get(maskId);
		if (parties == null || parties.isEmpty())
			return;
		List<LookingForParty> invited = new ArrayList<>();
		synchronized (parties) {
			Iterator<LookingForParty> it = parties.iterator();
			while (it.hasNext() && autoInstance.getRegisteredAGPlayers().size() < autoInstance.getMaxPlayers()) {
				LookingForParty lfp = it.next();
				if (lfp.getEntryRequestType() == EntryRequestType.QUICK_GROUP_ENTRY && !lfp.isOnStartEnterTask()
					&& autoInstance.addLookingForParty(lfp) == AGQuestion.ADDED) {
					it.remove();
					lfp.setStartEnterTime();
					invited.add(lfp);
				}
			}
		}
		for (LookingForParty lfp : invited) {
			AutoGroupUtility.sendWindowToPlayerIfOnline(lfp.getLeaderObjId(), maskId, 4);
			scheduleInviteTimeout(lfp.getLeaderObjId(), autoInstance);
			searchAndRemoveAdditionalRegistrations(lfp.getLeaderObjId());
		}
	}

	private void searchAndRemoveAdditionalRegistrations(int objectId) {
		List<LookingForParty> partiesToRemove = getSearchEntries(objectId);
		for (LookingForParty lfp : partiesToRemove) {
			int maskId = lfp.getMaskId();
			if (lfp.isLeader(objectId)) {
				removeSearchEntry(lfp);
				penaliseParty(lfp);
				lfp.getMembers().keySet().forEach(id -> AutoGroupUtility.sendWindowToPlayerIfOnline(id, maskId, 2));
			} else {
				lfp.unregisterMember(objectId);
				AutoGroupUtility.sendWindowToPlayerIfOnline(objectId, maskId, 2);
				penalisePlayerAndScheduleRemoval(objectId);
				checkQueueForNewMatches(maskId);
			}
		}
	}

	public void pressEnter(Player player, int instanceMaskId) {
		AutoInstance instance = getAutoInstance(player, instanceMaskId);
		if (instance == null || instance.getInstance() == player.getWorldMapInstance())
			return;

		// Keep only the accepting human's already registered companions. Native
		// entry removes the old team before the human finishes loading the map.
		if (!player.isPlayerBot() && player.isInTeam()) {
			long expiresAt = System.currentTimeMillis() + 120000;
			for (Player member : player.getCurrentTeam().getMembers())
				if (member.isPlayerBot() && member.getPlayerBotOwnerId() == player.getObjectId()
					&& instance.getRegisteredAGPlayers().containsKey(member.getObjectId()))
					companionEntries.put(member.getObjectId(), new CompanionEntry(player, member, instance, expiresAt));
		}

		if (player.isInGroup())
			PlayerGroupService.removePlayer(player);
		if (player.isInAlliance())
			PlayerAllianceService.removePlayer(player);

		cancelInviteTimeout(player.getObjectId(), instance.getInstance());
		instance.onPressEnter(player);
		PacketSendUtility.sendPacket(player, new SM_AUTO_GROUP(instanceMaskId, 5));
	}

	public void failedEnter(Player player, int instanceMaskId) {
		AutoInstance autoInstance = getAutoInstance(player, instanceMaskId);
		if (autoInstance == null || player.getWorldMapInstance() == autoInstance.getInstance())
			return;
		cancelEnter(player, instanceMaskId);
	}

	private void scheduleInviteTimeout(int objectId, AutoInstance autoInstance) {
		WorldMapInstance worldInstance = autoInstance.getInstance();
		if (worldInstance == null)
			return;
		InviteKey key = new InviteKey(objectId, worldInstance);
		Future<?> previous = inviteTimeoutTasks.put(key,
			ThreadPoolManager.getInstance().schedule(() -> expirePendingInvite(objectId, autoInstance), INVITE_TIMEOUT_MS));
		if (previous != null)
			previous.cancel(false);
	}

	private void cancelInviteTimeout(int objectId, WorldMapInstance worldInstance) {
		if (worldInstance == null)
			return;
		Future<?> task = inviteTimeoutTasks.remove(new InviteKey(objectId, worldInstance));
		if (task != null)
			task.cancel(false);
	}

	private void cancelInviteTimeoutsForInstance(WorldMapInstance worldInstance) {
		if (worldInstance == null)
			return;
		inviteTimeoutTasks.entrySet().removeIf(entry -> {
			if (entry.getKey().instance() != worldInstance)
				return false;
			entry.getValue().cancel(false);
			return true;
		});
	}

	private void expirePendingInvite(int objectId, AutoInstance autoInstance) {
		WorldMapInstance worldInstance = autoInstance.getInstance();
		inviteTimeoutTasks.remove(new InviteKey(objectId, worldInstance));
		if (!autoInstance.getRegisteredAGPlayers().containsKey(objectId))
			return;
		Player player = World.getInstance().getPlayer(objectId);
		if (player != null && player.getWorldMapInstance() == worldInstance)
			return;
		int maskId = autoInstance.getAutoGroupType().getTemplate().getMaskId();
		companionEntries.remove(objectId);
		for (CompanionEntry entry : companionEntries.values()) {
			if (entry.instance() == autoInstance && entry.owner().getObjectId() == objectId
				&& companionEntries.remove(entry.bot().getObjectId(), entry)) {
				cancelEnter(entry.bot(), maskId);
			}
		}
		if (player != null) {
			cancelEnter(player, maskId);
		} else {
			autoInstance.getRegisteredAGPlayers().remove(objectId);
			penalisePlayerAndScheduleRemoval(objectId);
			destroyOrAddPlayersFromQuickEntries(autoInstance);
		}
	}

	/** Retain companion custody only across an accepted, matched native entry. */
	public boolean companionEntryPending(Player owner, Player bot) {
		CompanionEntry entry = companionEntries.get(bot.getObjectId());
		if (entry == null || entry.owner() != owner || entry.bot() != bot)
			return false;
		if (bot.getWorldMapInstance() == entry.instance().getInstance()) {
			companionEntries.remove(bot.getObjectId(), entry);
			return false;
		}
		if (System.currentTimeMillis() >= entry.expiresAt() || !owner.isOnline()
			|| bot.getPlayerBotOwnerId() != owner.getObjectId()
			|| !entry.instance().getRegisteredAGPlayers().containsKey(owner.getObjectId())
			|| !entry.instance().getRegisteredAGPlayers().containsKey(bot.getObjectId())) {
			if (companionEntries.remove(bot.getObjectId(), entry))
				cancelEnter(bot, entry.instance().getAutoGroupType().getTemplate().getMaskId());
			return false;
		}
		return true;
	}

	/** Called by the companion's existing actor worker, after its human has loaded. */
	public boolean enterCompanionWithOwner(Player owner, Player bot) {
		if (!companionEntryPending(owner, bot))
			return false;
		CompanionEntry entry = companionEntries.get(bot.getObjectId());
		if (entry != null && owner.isSpawned() && owner.getWorldMapInstance() == entry.instance().getInstance()
			&& owner.isInTeam() && entry.instance().getInstance().isRegistered(owner.getObjectId())
			&& entry.instance().getInstance().isRegistered(owner.getCurrentTeamId())) {
			pressEnter(bot, entry.instance().getAutoGroupType().getTemplate().getMaskId());
			if (bot.getWorldMapInstance() == entry.instance().getInstance()
				|| !entry.instance().getRegisteredAGPlayers().containsKey(bot.getObjectId()))
				companionEntries.remove(bot.getObjectId(), entry);
		}
		return true;
	}

	/** Ending the original controller also ends its outstanding matched handoff. */
	public void cancelCompanionEntry(Player owner, Player bot) {
		CompanionEntry entry = companionEntries.get(bot.getObjectId());
		if (entry != null && entry.owner() == owner && entry.bot() == bot
			&& companionEntries.remove(bot.getObjectId(), entry))
			cancelEnter(bot, entry.instance().getAutoGroupType().getTemplate().getMaskId());
	}

	public void onEnterInstance(Player player) {
		if (player.isInInstance()) {
			int obj = player.getObjectId();
			AutoInstance autoInstance = autoInstances.get(player.getWorldMapInstance());
			if (autoInstance != null && autoInstance.getRegisteredAGPlayers().containsKey(obj)) {
				cancelInviteTimeout(obj, autoInstance.getInstance());
				autoInstance.onEnterInstance(player);
			}
		}
	}

	public void cancelEnter(Player player, int instanceMaskId) {
		companionEntries.remove(player.getObjectId());
		AutoInstance autoInstance = getAutoInstance(player, instanceMaskId);
		if (autoInstance != null) {
			int objectId = player.getObjectId();
			cancelInviteTimeout(objectId, autoInstance.getInstance());
			autoInstance.unregister(player);
			penalisePlayerAndScheduleRemoval(objectId);
			destroyOrAddPlayersFromQuickEntries(autoInstance);
			PacketSendUtility.sendPacket(player, new SM_AUTO_GROUP(instanceMaskId, 2));
		}
	}

	public void onPlayerLogin(Player player) {
		PeriodicInstanceManager.getInstance().checkAndSendOpenRegistrations(player);
	}

	public boolean isSearching(Player player, int maskId) {
		return getSearchEntry(player.getObjectId(), lookingParties.get(maskId)) != null;
	}

	private LookingForParty getSearchEntry(Player player, int maskId) {
		return getSearchEntry(player.getObjectId(), lookingParties.get(maskId));
	}

	private LookingForParty getSearchEntry(int playerObjectId, List<LookingForParty> parties) {
		if (parties != null) {
			synchronized (parties) {
				for (LookingForParty lfp : parties)
					if (lfp.isMember(playerObjectId))
						return lfp;
			}
		}
		return null;
	}

	private List<LookingForParty> getSearchEntries(int playerObjectId) {
		return lookingParties.values().stream().map(parties -> getSearchEntry(playerObjectId, parties)).filter(Objects::nonNull).toList();
	}

	public void onLogout(Player player) {
		int objectId = player.getObjectId();
		companionEntries.remove(objectId);
		for (CompanionEntry entry : companionEntries.values())
			if (entry.owner() == player && companionEntries.remove(entry.bot().getObjectId(), entry))
				cancelEnter(entry.bot(), entry.instance().getAutoGroupType().getTemplate().getMaskId());
		// Unregister any pending (unentered) match invitations for both bots and humans.
		for (var pending : autoInstances.values())
			if (pending.getInstance() != player.getWorldMapInstance() && pending.getRegisteredAGPlayers().containsKey(objectId))
				cancelEnter(player, pending.getAutoGroupType().getTemplate().getMaskId());
		for (LookingForParty lfp : getSearchEntries(objectId)) {
			if (lfp.isOnStartEnterTask()) {
				for (AutoInstance autoInstance : autoInstances.values()) {
					cancelEnter(player, autoInstance.getAutoGroupType().getTemplate().getMaskId());
				}
			} else {
				boolean recheck = false;
				List<LookingForParty> parties = lookingParties.get(lfp.getMaskId());
				if (parties != null) {
					synchronized (parties) {
						if (parties.contains(lfp)) {
							boolean wasLeader = lfp.isLeader(objectId);
							lfp.unregisterMember(objectId);
							if (lfp.getMembers().isEmpty()) {
								parties.remove(lfp);
							} else if (wasLeader) {
								lfp.setLeaderObjId(lfp.getMembers().keySet().iterator().next());
								recheck = true;
							} else {
								recheck = true;
							}
						}
					}
				}
				if (recheck)
					checkQueueForNewMatches(lfp.getMaskId());
			}
		}

		AutoInstance autoInstance = autoInstances.get(player.getWorldMapInstance());
		if (autoInstance != null && autoInstance.getRegisteredAGPlayers().containsKey(objectId)) {
			cancelInviteTimeout(objectId, autoInstance.getInstance());
			autoInstance.onLeaveInstance(player);
			destroyOrAddPlayersFromQuickEntries(autoInstance);
		}
	}

	private void removeSearchEntry(LookingForParty lfp) {
		List<LookingForParty> lfps = lookingParties.get(lfp.getMaskId());
		if (lfps == null)
			return;
		synchronized (lfps) {
			lfps.remove(lfp);
		}
	}

	public void onLeaveInstance(Player player) {
		AutoInstance autoInstance = autoInstances.get(player.getWorldMapInstance());
		if (autoInstance != null && autoInstance.getRegisteredAGPlayers().containsKey(player.getObjectId())) {
			autoInstance.onLeaveInstance(player);
			destroyOrAddPlayersFromQuickEntries(autoInstance);
		}
		PeriodicInstanceManager.getInstance().checkAndSendOpenRegistrations(player);
	}

	private boolean canRegister(Player player, EntryRequestType ert, AutoGroupType agt) {
		int mapId = agt.getTemplate().getInstanceMapId();
		int instanceMaskId = agt.getTemplate().getMaskId();
		if (!agt.isInLvlRange(player.getLevel())) {
			PacketSendUtility.sendPacket(player, SM_SYSTEM_MESSAGE.STR_MSG_CANT_INSTANCE_ENTER_LEVEL());
			return false;
		} else if ((agt.isPvPFFAArena() || agt.isPvPSoloArena() || agt.isHarmonyArena() || agt.isGloryArena())
			&& !PvPArenaService.isPvPArenaAvailable(player, agt)) {
			return false;
		} else if (AutoGroupUtility.hasCoolDown(player, mapId)) {
			PacketSendUtility.sendPacket(player, SM_SYSTEM_MESSAGE.STR_MSG_CANNOT_MAKE_INSTANCE_COOL_TIME());
			return false;
		}
		return switch (ert) {
			case NEW_GROUP_ENTRY -> AutoGroupUtility.canRegisterNewEntry(player, agt);
			case QUICK_GROUP_ENTRY -> AutoGroupUtility.canRegisterQuickEntry(player, agt);
			case GROUP_ENTRY -> AutoGroupUtility.canRegisterGroupEntry(player, agt, mapId, instanceMaskId);
		};
	}

	private void penaliseParty(LookingForParty lfp) {
		lfp.getMembers().keySet().forEach(this::penalisePlayerAndScheduleRemoval);
	}

	private void penalisePlayerAndScheduleRemoval(int objectId) {
		if (penalties.add(objectId)) {
			ThreadPoolManager.getInstance().schedule(() -> {
				penalties.remove(objectId);
				PeriodicInstanceManager.getInstance().checkAndSendOpenRegistrations(objectId);
			}, 10000);
		}
	}

	public void stopRegistrationsByMaskId(int maskId) {
		List<LookingForParty> parties = lookingParties.remove(maskId);
		if (parties != null && !parties.isEmpty())
			parties.forEach(lfp -> lfp.getMembers().keySet().forEach(id -> AutoGroupUtility.sendWindowToPlayerIfOnline(id, maskId, 2)));
	}

	public void cancelRegistration(Player player, int maskId) {
		cancelRegistration(getSearchEntry(player, maskId), player, maskId);
	}

	public void cancelRegistration(LookingForParty lfp, Player player, int maskId) {
		int objectId = player.getObjectId();
		if (lfp == null)
			return;
		List<LookingForParty> parties = lookingParties.get(maskId);
		if (parties == null)
			return;
		boolean removedLeader = false;
		boolean removedMember = false;
		synchronized (parties) {
			if (lfp.isLeader(objectId)) {
				removedLeader = parties.remove(lfp);
			} else if (parties.contains(lfp) && lfp.isMember(objectId)) {
				lfp.unregisterMember(objectId);
				removedMember = true;
			}
		}
		if (removedLeader) {
			penaliseParty(lfp);
			lfp.getMembers().keySet().forEach(id -> AutoGroupUtility.sendWindowToPlayerIfOnline(id, maskId, 2));
		} else if (removedMember) {
			AutoGroupUtility.sendWindowToPlayer(player, maskId, 2);
			penalisePlayerAndScheduleRemoval(objectId);
			checkQueueForNewMatches(maskId);
		}
	}

	private void destroyOrAddPlayersFromQuickEntries(AutoInstance autoInstance) {
		if (!destroyIfPossible(autoInstance) && autoInstance.getAutoGroupType().getTemplate().canRegisterQuickEntry())
			checkQueueForQuickEntries(autoInstance);
	}

	public boolean destroyIfPossible(AutoInstance autoInstance) {
		WorldMapInstance instance = autoInstance.getInstance();
		if (autoInstance.getRegisteredAGPlayers().isEmpty() && instance.getPlayersInside().stream().noneMatch(Player::isOnline)) {
			autoInstances.remove(instance);
			cancelInviteTimeoutsForInstance(instance);
			companionEntries.values().removeIf(entry -> entry.instance() == autoInstance);
			InstanceService.destroyInstance(instance);
			return true;
		}
		return false;
	}

	private AutoInstance getAutoInstance(Player player, int instanceMaskId) {
		for (AutoInstance autoInstance : autoInstances.values())
			if (autoInstance.getAutoGroupType().getTemplate().getMaskId() == instanceMaskId
				&& autoInstance.getRegisteredAGPlayers().containsKey(player.getObjectId()))
				return autoInstance;
		return null;
	}

	public boolean isInAutoInstance(Player player) {
		return autoInstances.containsKey(player.getWorldMapInstance());
	}

	/** Native queue custody, including a party entry, before a background bot rebuild. */
	public boolean isLookingForInstance(Player player) {
		for (var searches : lookingParties.values()) {
			synchronized (searches) {
				if (getSearchEntry(player.getObjectId(), searches) != null)
					return true;
			}
		}
		return autoInstances.values().stream().anyMatch(instance -> instance.getRegisteredAGPlayers().containsKey(player.getObjectId()));
	}

	public int populationInvitationMask(Player player) {
		return autoInstances.values().stream().filter(instance -> instance.getInstance() != player.getWorldMapInstance()
			&& instance.getRegisteredAGPlayers().containsKey(player.getObjectId()))
			.mapToInt(instance -> instance.getAutoGroupType().getTemplate().getMaskId()).findFirst().orElse(0);
	}

	public int populationQueuedMask(Player player) {
		if (!generatedPopulationBot(player))
			return 0;
		return getSearchEntries(player.getObjectId()).stream()
			.filter(search -> search.getMembers().size() == 1 && !search.isOnStartEnterTask())
			.mapToInt(LookingForParty::getMaskId).findFirst().orElse(0);
	}

	/** Explicit feature disable; never cancels a matched invitation or a human party. */
	public boolean leavePopulationQueue(Player player, int maskId) {
		if (!generatedPopulationBot(player))
			return false;
		var searches = lookingParties.get(maskId);
		if (searches == null)
			return false;
		synchronized (searches) {
			var search = getSearchEntry(player, maskId);
			if (search == null || search.getMembers().size() != 1 || search.isOnStartEnterTask())
				return false;
			cancelRegistration(search, player, maskId);
			return true;
		}
	}

	private static boolean generatedPopulationBot(Player player) {
		return player.isWorldBot() && player.getAccount().getId() <= -1000000 && player.getAccount().getId() >= -1023999;
	}

	/** Same entry checks and matching path as a human request; no synthetic client packets. */
	public boolean joinPopulationQueue(Player player, int maskId) {
		if (!AutoGroupConfig.AUTO_GROUP_ENABLE || !generatedPopulationBot(player)
			|| player.isInTeam() || player.isInInstance() || isLookingForInstance(player))
			return false;
		var type = AutoGroupType.getAGTByMaskId(maskId);
		if (type == null || type.isPeriodicInstance() && !PeriodicInstanceManager.getInstance().isRegistrationOpen(maskId))
			return false;
		// A human demand must still exist after queue-census planning.
		var demand = populationQueues().stream().filter(queue -> queue.maskId() == maskId && queue.humanDemand()).findFirst().orElse(null);
		if (demand == null)
			return false;
		boolean open = player.getRace() == com.aionemu.gameserver.model.Race.ELYOS ? demand.elyosOpenSeats() > 0 : demand.asmodianOpenSeats() > 0;
		var request = open && type.getTemplate().canRegisterQuickEntry() || !type.getTemplate().canRegisterNewEntry()
			? EntryRequestType.QUICK_GROUP_ENTRY : EntryRequestType.NEW_GROUP_ENTRY;
		startLooking(player, maskId, request);
		return isLookingForInstance(player);
	}

	/** Native counterpart of population CheckBgQueue/CheckLfgQueue; no invented WoW queue IDs. */
	public record PopulationQueue(int maskId, int mapId, int minimumLevel, int maximumLevel,
		int elyosPlayers, int asmodianPlayers, int elyosBots, int asmodianBots, int instances,
		int instanceHumans, int elyosOpenSeats, int asmodianOpenSeats) {
		public boolean humanDemand() { return elyosPlayers + asmodianPlayers + instanceHumans > 0; }
	}

	public List<PopulationQueue> populationQueues() {
		var rows = new TreeMap<Integer, int[]>();
		for (var pair : lookingParties.entrySet()) {
			var type = AutoGroupType.getAGTByMaskId(pair.getKey());
			if (type == null)
				continue;
			var counts = rows.computeIfAbsent(pair.getKey(), ignored -> new int[8]);
			var seen = new HashSet<Integer>();
			synchronized (pair.getValue()) {
				for (var search : pair.getValue())
					for (var member : search.getMembers().values()) {
						var player = com.aionemu.gameserver.world.World.getInstance().getPlayer(member.objectId());
						if (player == null || !player.isSpawned() || !seen.add(member.objectId()))
							continue;
						int faction = player.getRace() == com.aionemu.gameserver.model.Race.ELYOS ? 0 : 1;
						counts[faction + (player.isPlayerBot() ? 2 : 0)]++;
					}
			}
		}
		for (var instance : autoInstances.values()) {
			var type = instance.getAutoGroupType(); int mask = type.getTemplate().getMaskId();
			var counts = rows.computeIfAbsent(mask, ignored -> new int[8]); counts[4]++;
			var members = List.copyOf(instance.getRegisteredAGPlayers().values());
			int humans = (int) members.stream().filter(member -> {
				var player = com.aionemu.gameserver.world.World.getInstance().getPlayer(member.objectId());
				return player != null && player.isOnline() && !player.isPlayerBot();
			}).count(); counts[5] += humans;
			var score = instance.getInstance().getInstanceHandler().getInstanceScore();
			if (humans == 0 || !type.getTemplate().canRegisterQuickEntry()
				|| System.currentTimeMillis() - instance.getStartInstanceTime() > type.getMaximumJoinTime()
				|| score != null && score.getInstanceProgressionType() == com.aionemu.gameserver.model.instance.InstanceProgressionType.END_PROGRESS)
				continue;
			if (type.isPvpArena()) {
				int mapId = type.getTemplate().getInstanceMapId();
				int totalMax = Math.max(
					com.aionemu.gameserver.dataholders.DataManager.INSTANCE_COOLTIME_DATA.getMaxMemberCount(mapId, com.aionemu.gameserver.model.Race.ELYOS),
					com.aionemu.gameserver.dataholders.DataManager.INSTANCE_COOLTIME_DATA.getMaxMemberCount(mapId, com.aionemu.gameserver.model.Race.ASMODIANS));
				int open = Math.max(0, totalMax - members.size());
				int elyosOccupied = (int) members.stream().filter(member -> member.race() == com.aionemu.gameserver.model.Race.ELYOS).count();
				int asmoOccupied = members.size() - elyosOccupied;
				int elyosOpen = 0, asmoOpen = 0;
				for (int i = 0; i < open; i++) {
					if (elyosOccupied + elyosOpen <= asmoOccupied + asmoOpen)
						elyosOpen++;
					else
						asmoOpen++;
				}
				counts[6] += elyosOpen;
				counts[7] += asmoOpen;
			} else {
				for (var race : List.of(com.aionemu.gameserver.model.Race.ELYOS, com.aionemu.gameserver.model.Race.ASMODIANS)) {
					int maximum = com.aionemu.gameserver.dataholders.DataManager.INSTANCE_COOLTIME_DATA.getMaxMemberCount(type.getTemplate().getInstanceMapId(), race);
					int occupied = (int) members.stream().filter(member -> member.race() == race).count();
					counts[race == com.aionemu.gameserver.model.Race.ELYOS ? 6 : 7] += Math.max(0, maximum - occupied);
				}
			}
		}
		var result = new ArrayList<PopulationQueue>();
		for (var row : rows.entrySet()) {
			var type = AutoGroupType.getAGTByMaskId(row.getKey());
			if (type == null)
				continue;
			var template = type.getTemplate(); var counts = row.getValue();
			result.add(new PopulationQueue(row.getKey(), template.getInstanceMapId(), template.getMinLvl(), template.getMaxLvl(),
				counts[0], counts[1], counts[2], counts[3], counts[4], counts[5], counts[6], counts[7]));
		}
		return List.copyOf(result);
	}

	public static AutoGroupService getInstance() {
		return NewSingletonHolder.INSTANCE;
	}

	private static class NewSingletonHolder {

		private static final AutoGroupService INSTANCE = new AutoGroupService();
	}

}
