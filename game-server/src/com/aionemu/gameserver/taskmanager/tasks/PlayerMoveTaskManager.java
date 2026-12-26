package com.aionemu.gameserver.taskmanager.tasks;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.taskmanager.AbstractPeriodicTaskManager;

/**
 * Updates moving players and bots on a 200 ms cadence.
 * Disjoint map instances have isolated regions and known lists, so multi-instance
 * traffic scales across CPU cores without cross-instance visibility contention.
 *
 * @author ATracer
 */
public class PlayerMoveTaskManager extends AbstractPeriodicTaskManager {

	private static final int PARALLEL_ACTOR_THRESHOLD = 16;
	private static final int SINGLE_MAP_SHARD_THRESHOLD = 32;
	private final Map<Integer, Creature> movingPlayers = new ConcurrentHashMap<>();
	private final int workerCount;
	private final ExecutorService instanceWorkers;

	private PlayerMoveTaskManager() {
		super(200);
		int cores = Math.max(1, Runtime.getRuntime().availableProcessors());
		workerCount = Math.max(1, Math.min(8, cores / 2));
		if (workerCount > 1) {
			AtomicInteger index = new AtomicInteger();
			instanceWorkers = Executors.newFixedThreadPool(workerCount, runnable -> {
				Thread thread = new Thread(runnable, "PlayerMove-" + index.incrementAndGet());
				thread.setDaemon(true);
				return thread;
			});
		} else {
			instanceWorkers = null;
		}
	}

	public void addPlayer(Creature player) {
		movingPlayers.put(player.getObjectId(), player);
	}

	public void removePlayer(Creature player) {
		movingPlayers.remove(player.getObjectId());
	}

	private void step(Creature player) {
		if (player.isSpawned())
			player.getMoveController().moveToDestination();
		else
			removePlayer(player);
	}

	@Override
	public void run() {
		if (movingPlayers.isEmpty())
			return;
		if (instanceWorkers == null || movingPlayers.size() < PARALLEL_ACTOR_THRESHOLD) {
			for (Creature player : movingPlayers.values())
				step(player);
			return;
		}
		Map<Long, List<Creature>> byInstance = new HashMap<>();
		for (Creature player : movingPlayers.values()) {
			if (!player.isSpawned()) {
				removePlayer(player);
				continue;
			}
			long key = ((long) player.getWorldId() << 32) | Integer.toUnsignedLong(player.getInstanceId());
			byInstance.computeIfAbsent(key, _ -> new ArrayList<>()).add(player);
		}
		List<List<Creature>> shards = new ArrayList<>(byInstance.size());
		for (List<Creature> group : byInstance.values()) {
			if (group.size() <= SINGLE_MAP_SHARD_THRESHOLD) {
				shards.add(group);
			} else {
				int parts = Math.min(workerCount, (group.size() + SINGLE_MAP_SHARD_THRESHOLD - 1) / SINGLE_MAP_SHARD_THRESHOLD);
				int chunkSize = (group.size() + parts - 1) / parts;
				for (int start = 0; start < group.size(); start += chunkSize)
					shards.add(group.subList(start, Math.min(group.size(), start + chunkSize)));
			}
		}
		if (shards.size() < 2) {
			for (List<Creature> shard : shards)
				for (Creature player : shard)
					step(player);
			return;
		}
		List<CompletableFuture<Void>> pending = new ArrayList<>(shards.size());
		for (List<Creature> shard : shards) {
			pending.add(CompletableFuture.runAsync(() -> {
				for (Creature player : shard)
					step(player);
			}, instanceWorkers));
		}
		for (CompletableFuture<Void> future : pending)
			future.join();
	}

	public static final PlayerMoveTaskManager getInstance() {
		return SingletonHolder.INSTANCE;
	}

	private static final class SingletonHolder {

		private static final PlayerMoveTaskManager INSTANCE = new PlayerMoveTaskManager();
	}
}
