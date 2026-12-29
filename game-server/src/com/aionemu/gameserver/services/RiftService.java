package com.aionemu.gameserver.services;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.aionemu.commons.utils.Rnd;
import com.aionemu.gameserver.configs.main.CustomConfig;
import com.aionemu.gameserver.configs.schedule.RiftSchedule;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.model.gameobjects.VisibleObject;
import com.aionemu.gameserver.model.rift.RiftLocation;
import com.aionemu.gameserver.model.templates.rift.OpenRift;
import com.aionemu.gameserver.model.templates.spawns.SpawnGroup;
import com.aionemu.gameserver.model.templates.spawns.SpawnTemplate;
import com.aionemu.gameserver.model.templates.spawns.riftspawns.RiftSpawnTemplate;
import com.aionemu.gameserver.services.cron.CronService;
import com.aionemu.gameserver.services.rift.RiftInformer;
import com.aionemu.gameserver.services.rift.RiftManager;
import com.aionemu.gameserver.services.rift.RiftOpenRunnable;
import com.aionemu.gameserver.spawnengine.SpawnEngine;
import com.aionemu.gameserver.utils.ThreadPoolManager;
import com.aionemu.gameserver.world.World;

/**
 * @author Source
 */
public class RiftService {

	private RiftSchedule schedule;
	private Map<Integer, RiftLocation> locations;
	private final Map<Integer, RiftLocation> activeRifts = new ConcurrentHashMap<>();

	public void initRiftLocations() {
		if (CustomConfig.RIFT_ENABLED) {
			locations = DataManager.RIFT_DATA.getRiftLocations();
		} else {
			locations = Collections.emptyMap();
		}
	}

	public void initRifts() {
		if (CustomConfig.RIFT_ENABLED) {
			schedule = RiftSchedule.load();
			for (RiftSchedule.Rift rift : schedule.getRiftsList())
				for (OpenRift open : rift.getRift())
					if (!CustomConfig.RIFT_ALWAYS_OPEN || open.spawnGuards())
						CronService.getInstance().schedule(new RiftOpenRunnable(rift.getWorldId(), open.spawnGuards()), open.getSchedule());
			if (CustomConfig.RIFT_ALWAYS_OPEN) {
				reopenAlwaysOpenRifts();
				long intervalMs = Math.max(1, CustomConfig.RIFT_REOPEN_MINUTES) * 60_000L;
				ThreadPoolManager.getInstance().scheduleAtFixedRate(this::reopenAlwaysOpenRifts, intervalMs, intervalMs);
			}
		}
	}

	/** Keeps non-guard auto-closeable rifts permanently open (and replaces depleted ones) when always_open=true. */
	public void reopenAlwaysOpenRifts() {
		if (!CustomConfig.RIFT_ENABLED || !CustomConfig.RIFT_ALWAYS_OPEN || locations == null)
			return;
		List<Integer> worlds = new ArrayList<>();
		for (RiftLocation loc : locations.values()) {
			if (!loc.hasSpawns() && loc.isAutoCloseable() && !worlds.contains(loc.getWorldId()))
				worlds.add(loc.getWorldId());
		}
		for (int worldId : worlds) {
			boolean changed = false;
			if (!CustomConfig.RIFT_UNLIMITED_ENTRIES) {
				for (RiftLocation rift : activeRifts.values()) {
					if (rift.getWorldId() == worldId && !rift.hasSpawns() && rift.isAutoCloseable() && isDepleted(rift)) {
						closeRift(rift);
						changed = true;
					}
				}
			}
			int opened = openMissingAlwaysOpen(worldId);
			if (changed || opened > 0)
				RiftInformer.sendRiftsInfo(worldId);
		}
	}

	private boolean isDepleted(RiftLocation rift) {
		for (int objId : rift.getSpawned().keySet()) {
			VisibleObject vo = World.getInstance().findVisibleObject(objId);
			if (vo != null && vo.getController() instanceof com.aionemu.gameserver.controllers.RVController rv
				&& rv.isMaster() && rv.getUsedEntries() >= rv.getMaxEntries())
				return true;
		}
		return false;
	}

	private int openMissingAlwaysOpen(int worldId) {
		int openNow = 0;
		List<RiftLocation> closed = new ArrayList<>();
		for (RiftLocation loc : locations.values()) {
			if (loc.getWorldId() != worldId || loc.hasSpawns() || !loc.isAutoCloseable())
				continue;
			if (activeRifts.containsKey(loc.getId()))
				openNow++;
			else
				closed.add(loc);
		}
		int maxAllowed = CustomConfig.RIFT_MAX_OPEN_PER_MAP > 0 ? Math.min(10, CustomConfig.RIFT_MAX_OPEN_PER_MAP) : openNow + closed.size();
		int need = Math.max(0, maxAllowed - openNow);
		int opened = 0;
		while (opened < need && !closed.isEmpty()) {
			RiftLocation loc = closed.remove(Rnd.get(0, closed.size() - 1));
			openRifts(loc, false);
			opened++;
		}
		return opened;
	}

	public boolean isValidId(int id) {
		if (isRift(id)) {
			return RiftService.getInstance().getRiftLocations().containsKey(id);
		} else {
			for (RiftLocation loc : RiftService.getInstance().getRiftLocations().values()) {
				if (loc.getWorldId() == id)
					return true;
			}
		}
		return false;
	}

	private boolean isRift(int id) {
		return id < 10000;
	}

	public boolean openRifts(int id, boolean guards) {
		if (isValidId(id)) {
			if (isRift(id)) {
				RiftLocation rift = getRiftLocation(id);
				if (rift.getSpawned().isEmpty()) {
					openRifts(rift, guards);

					// Broadcast rift spawn on map
					RiftInformer.sendRiftsInfo(rift.getWorldId());
					return true;
				}
			} else {
				boolean opened = false;
				for (RiftLocation rift : getRiftLocations().values()) {
					if (rift.getWorldId() == id && rift.getSpawned().isEmpty()) {
						openRifts(rift, guards);
						opened = true;
					}
				}

				// Broadcast rift spawn on map
				RiftInformer.sendRiftsInfo(id);
				return opened;
			}
		}
		return false;
	}

	public boolean closeRifts(int id) {
		if (isValidId(id)) {
			if (isRift(id)) {
				RiftLocation rift = getRiftLocation(id);
				if (!rift.getSpawned().isEmpty()) {
					closeRift(rift);
					return true;
				}
			} else {
				boolean opened = false;
				for (RiftLocation rift : getRiftLocations().values()) {
					if (rift.getWorldId() == id && !rift.getSpawned().isEmpty()) {
						closeRift(rift);
						opened = true;
					}
				}
				return opened;
			}
		}
		return false;
	}

	/**
	 * Just a work-around, this stuff needs refactoring
	 *
	 * @param id
	 *          better use map IDs
	 */
	public void prepareRiftOpening(int id, boolean guards) {
		if (!CustomConfig.RIFT_ALWAYS_OPEN && id != 210070000 && id != 220080000) {
			if (!guards && Rnd.nextBoolean())
				return;
		}
		List<RiftLocation> possibleLocs = new ArrayList<>();
		int alreadyOpen = 0;
		for (RiftLocation loc : locations.values()) {
			if (loc.getWorldId() == id) {
				if (guards) {
					if (loc.hasSpawns() && loc.isAutoCloseable())
						possibleLocs.add(loc);
					continue;
				}
				if (!loc.hasSpawns() && loc.isAutoCloseable()) {
					if (activeRifts.containsKey(loc.getId()))
						alreadyOpen++;
					else
						possibleLocs.add(loc);
				}
			}
		}

		int maxCount = 1;
		if (!guards) {
			if (CustomConfig.RIFT_ALWAYS_OPEN) {
				maxCount = CustomConfig.RIFT_MAX_OPEN_PER_MAP > 0
					? Math.max(0, Math.min(10, CustomConfig.RIFT_MAX_OPEN_PER_MAP) - alreadyOpen)
					: possibleLocs.size();
			} else {
				switch (id) {
					case 210050000:
					case 220070000:
						maxCount = 3;
						break;
					default:
						maxCount = 4;
				}
			}
		}
		if (maxCount <= 0 || possibleLocs.isEmpty())
			return;

		int count = CustomConfig.RIFT_ALWAYS_OPEN && !guards ? Math.min(maxCount, possibleLocs.size()) : Rnd.get(1, maxCount);
		while (possibleLocs.size() > count)
			possibleLocs.remove(Rnd.get(0, possibleLocs.size() - 1));

		for (RiftLocation loc : possibleLocs)
			openRifts(loc, guards);
	}

	public void openRifts(RiftLocation location, boolean isWithGuards) {
		if (activeRifts.putIfAbsent(location.getId(), location) != null)
			return;
		location.setOpened(true);

		// Spawn NPC guards
		if (isWithGuards) {
			List<SpawnGroup> locSpawns = DataManager.SPAWNS_DATA.getRiftSpawnsByLocId(location.getId());
			for (SpawnGroup group : locSpawns) {
				for (SpawnTemplate st : group.getSpawnTemplates()) {
					RiftSpawnTemplate template = (RiftSpawnTemplate) st;
					location.addSpawned(SpawnEngine.spawnObject(template, 1));
				}
			}
		}

		// Spawn rifts
		RiftManager.getInstance().spawnRift(location, isWithGuards);
	}

	public void closeRift(RiftLocation location) {
		if (!activeRifts.remove(location.getId(), location))
			return;
		location.setOpened(false);

		// Despawn rift NPCs and cancel their respawns
		for (Map.Entry<Integer, SpawnTemplate> entry : location.getSpawned().entrySet()) {
			int npcObjectId = entry.getKey();
			SpawnTemplate npcSpawnTemplate = entry.getValue();
			VisibleObject npc = World.getInstance().findVisibleObject(npcObjectId);
			// npcObjectId may have been released and reassigned to a completely unrelated mob, if the original (now despawned) rift npc was a non
			// respawning mob. spawned list doesn't clean up removed spawns but only updates respawning npcObjectIds, therefore the npcSpawnTemplate check
			if (npc != null && npc.getSpawn() == npcSpawnTemplate)
				npc.getController().deleteIfAliveOrCancelRespawn();
			else
				RespawnService.cancelRespawn(npcObjectId, npcSpawnTemplate);
		}

		// Clear spawned list
		location.getSpawned().clear();
	}

	public boolean isRiftOpened(int riftId) {
		return activeRifts.containsKey(riftId);
	}

	public void closeAutoCloseableRifts(int worldId) {
		for (RiftLocation rift : activeRifts.values()) {
			if (CustomConfig.RIFT_ALWAYS_OPEN && !rift.hasSpawns())
				continue;
			if (rift.isAutoCloseable() && rift.getWorldId() == worldId) {
				closeRift(rift);
			}
		}
	}

	public void updateSpawned(int oldObjectId, VisibleObject respawn) {
		for (RiftLocation loc : locations.values()) {
			if (loc.replaceSpawned(oldObjectId, respawn))
				break;
		}
	}

	public int getDuration() {
		return CustomConfig.RIFT_DURATION;
	}

	public RiftLocation getRiftLocation(int id) {
		return locations.get(id);
	}

	public Map<Integer, RiftLocation> getRiftLocations() {
		return locations;
	}

	public static RiftService getInstance() {
		return RiftServiceHolder.INSTANCE;
	}

	private static class RiftServiceHolder {

		private static final RiftService INSTANCE = new RiftService();
	}

}
