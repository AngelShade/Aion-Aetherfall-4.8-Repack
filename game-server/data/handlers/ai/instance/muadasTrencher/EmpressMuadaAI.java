package ai.instance.muadasTrencher;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

import com.aionemu.commons.utils.Rnd;
import com.aionemu.gameserver.ai.AIActions;
import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.ai.AIState;
import com.aionemu.gameserver.ai.manager.EmoteManager;
import com.aionemu.gameserver.controllers.attack.AggroTarget;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.geometry.Point3D;
import com.aionemu.gameserver.skillengine.SkillEngine;
import com.aionemu.gameserver.skillengine.model.Skill;
import com.aionemu.gameserver.utils.PacketSendUtility;
import com.aionemu.gameserver.utils.PositionUtil;
import com.aionemu.gameserver.utils.ThreadPoolManager;
import com.aionemu.gameserver.world.WorldMapInstance;
import com.aionemu.gameserver.world.WorldPosition;

import ai.AggressiveNpcAI;

/**
 * @author xTz
 * @reworked Whoop
 */
@AIName("empress_muada")
public class EmpressMuadaAI extends AggressiveNpcAI {

	private volatile boolean think = true;
	private final AtomicBoolean isHome = new AtomicBoolean(true);
	private final AtomicBoolean neuroToxin = new AtomicBoolean(false);
	private final Set<Future<?>> scheduledTasks = ConcurrentHashMap.newKeySet();
	private Future<?> rayThornTask;
	private Future<?> addSpawnTask;
	private Future<?> swipingBlowTask;
	private Future<?> neuroToxinTask;
	private Future<?> enrageTask;
	private Future<?> deleteAddsTask;
	private final List<Integer> percents = new ArrayList<>();

	public EmpressMuadaAI(Npc owner) {
		super(owner);
	}

	@Override
	public boolean canThink() {
		return think;
	}

	@Override
	protected void handleAttack(Creature creature) {
		super.handleAttack(creature);
		if (isHome.compareAndSet(true, false)) {
			startEnrageTask();
		}
		checkPercentage(getLifeStats().getHpPercentage());
	}

	private synchronized void checkPercentage(int hpPercentage) {
		for (Integer percent : percents) {
			if (hpPercentage <= percent) {
				switch (percent) {
					case 100 -> startRayThornEvent();
					case 75 -> {
						castSkill(19898, 2, getOwner(), false);
						cancelTask(rayThornTask);
						startAddSpawnEvent();
					}
					case 50 -> {
						castSkill(19898, 2, getOwner(), false);
						cancelTask(addSpawnTask);
						deleteAddsDelayed();
						startSwipingBlowEvent();
					}
					case 25 -> {
						castSkill(19898, 2, getOwner(), false);
						cancelTask(swipingBlowTask);
						sandSquallNeuroToxinEvent();
					}
				}
				percents.remove(percent);
				break;
			}
		}
	}

	private void sandSquallNeuroToxinEvent() {
		think = false;
		EmoteManager.emoteStopAttacking(getOwner());
		castSkill(20499, 2, getOwner(), true);
		trackSchedule(() -> {
			if (isDead())
				return;
			castSkill(19893, 2, getOwner(), true);
			spawn(282533, 523.1f, 541.1f, 106.7f, (byte) 0);
			PacketSendUtility.broadcastMessage(getOwner(), 1401300);
			trackSchedule(() -> {
				if (isDead())
					return;
				think = true;
				Creature creature = getAggroList().getTarget(AggroTarget.MOST_HATED);
				if (creature == null || creature.isDead() || !getOwner().canSee(creature)) {
					setStateIfNot(AIState.FIGHT);
					think();
				} else {
					getMoveController().abortMove();
					getOwner().setTarget(creature);
					getOwner().getGameStats().renewLastAttackTime();
					getOwner().getGameStats().renewLastAttackedTime();
					getOwner().getGameStats().renewLastChangeTargetTime();
					getOwner().getGameStats().renewLastSkillTime();
					setStateIfNot(AIState.FIGHT);
					handleMoveValidate();
					castSkill(19897, 2, getOwner(), true);
				}
				if (getState() == AIState.FIGHT && neuroToxin.compareAndSet(false, true)) {
					startNeuroToxinEvent();
				}
			}, 20000);
		}, 3500);
	}

	private void startEnrageTask() {
		enrageTask = trackSchedule(() -> {
			if (!isDead()) {
				castSkill(19859, 2, getOwner(), true);
				enrageTask = trackSchedule(() -> {
					if (!isDead()) {
						castSkill(20089, 2, getOwner(), true);
					}
				}, 15000);
			}
		}, 1200000); // 20 minutes
	}

	private void startRayThornEvent() {
		rayThornTask = trackFixedRate(() -> {
			if (isDead()) {
				cancelTask(rayThornTask);
				return;
			}
			projectileVomit();
			trackSchedule(() -> {
				if (!isDead())
					castSkill(19891, 2, getOwner(), false);
			}, 8000);
		}, 1000, 25000);
	}

	private void startAddSpawnEvent() {
		addSpawnTask = trackFixedRate(() -> {
			if (isDead()) {
				cancelTask(addSpawnTask);
				return;
			}
			WorldPosition origin = getPosition();
			if (origin == null)
				return;
			for (int i = 0; i < 3; i++) {
				PacketSendUtility.broadcastMessage(getOwner(), 1401299);
				Point3D p = getRndPos(origin);
				spawn(282556, p.getX(), p.getY(), p.getZ(), (byte) 0);
				if (spawn(282535, p.getX(), p.getY(), p.getZ(), (byte) 0) instanceof Npc npc1)
					PacketSendUtility.broadcastMessage(npc1, 1500307, 1000);
				if (spawn(282535, p.getX(), p.getY(), p.getZ(), (byte) 0) instanceof Npc npc2)
					PacketSendUtility.broadcastMessage(npc2, 1500307, 1000);
			}
		}, 6000, 45000);
	}

	private void startSwipingBlowEvent() {
		swipingBlowTask = trackFixedRate(() -> {
			if (isDead()) {
				cancelTask(swipingBlowTask);
				return;
			}
			swipingBlow();
			trackSchedule(() -> {
				if (!isDead())
					castSkill(19891, 2, getOwner(), false);
			}, 6000);
		}, 8000, 30000);
	}

	private void startNeuroToxinEvent() {
		neuroToxinTask = trackFixedRate(() -> {
			if (isDead()) {
				cancelTask(neuroToxinTask);
				return;
			}
			neurotoxin();
			trackSchedule(() -> {
				if (isDead()) {
					cancelTask(neuroToxinTask);
					return;
				}
				neurotoxin();
				trackSchedule(() -> {
					if (isDead()) {
						cancelTask(neuroToxinTask);
						return;
					}
					projectileVomit();
					trackSchedule(() -> {
						if (isDead()) {
							cancelTask(neuroToxinTask);
							return;
						}
						swipingBlow();
					}, 5000);
				}, 12000);
			}, 3000);
		}, 8000, 30000);
	}

	private void projectileVomit() {
		if (!isDead())
			castSkill(19890, 2, getOwner(), false);
	}

	private void swipingBlow() {
		if (!isDead()) {
			AIActions.targetSelf(this);
			castSkill(19889, 2, getOwner(), false);
		}
	}

	private void neurotoxin() {
		Player target = getRandomTarget();
		if (!isDead() && target != null) {
			AIActions.targetCreature(this, target);
			castSkill(19892, 2, target, false);
		}
	}

	private void castSkill(int skillId, int level, Creature firstTarget, boolean noAnimation) {
		Skill skill = SkillEngine.getInstance().getSkill(getOwner(), skillId, level, firstTarget);
		if (skill == null)
			return;
		if (noAnimation)
			skill.useNoAnimationSkill();
		else
			skill.useSkill();
	}

	private Player getRandomTarget() {
		List<Player> players = getKnownList().streamPlayers()
			.filter(player -> !player.isDead() && PositionUtil.isInRange(player, getOwner(), 30))
			.toList();
		return players.isEmpty() ? null : Rnd.get(players);
	}

	private void deleteNpcs(List<Npc> npcs) {
		for (Npc npc : npcs) {
			if (npc != null) {
				npc.getController().delete();
			}
		}
	}

	private void deleteAddsDelayed() {
		cancelTask(deleteAddsTask);
		deleteAddsTask = trackSchedule(this::deleteAddsNow, 30000);
	}

	private void deleteAddsNow() {
		WorldPosition p = getPosition();
		if (p != null) {
			WorldMapInstance instance = p.getWorldMapInstance();
			if (instance != null) {
				deleteNpcs(instance.getNpcs(282556));
				deleteNpcs(instance.getNpcs(282535));
				deleteNpcs(instance.getNpcs(282539));
				deleteNpcs(instance.getNpcs(282533));
			}
		}
	}

	private Point3D getRndPos(WorldPosition p) {
		float direction = Rnd.get(0, 199) / 100f;
		int distance = Rnd.get(2, 5);
		float x1 = (float) (Math.cos(Math.PI * direction) * distance);
		float y1 = (float) (Math.sin(Math.PI * direction) * distance);
		return new Point3D(p.getX() + x1, p.getY() + y1, p.getZ());
	}

	private Future<?> trackSchedule(Runnable task, long delayMs) {
		scheduledTasks.removeIf(Future::isDone);
		Future<?> f = ThreadPoolManager.getInstance().schedule(task, delayMs);
		scheduledTasks.add(f);
		return f;
	}

	private Future<?> trackFixedRate(Runnable task, long initialDelayMs, long periodMs) {
		scheduledTasks.removeIf(Future::isDone);
		Future<?> f = ThreadPoolManager.getInstance().scheduleAtFixedRate(task, initialDelayMs, periodMs);
		scheduledTasks.add(f);
		return f;
	}

	private void cancelTask(Future<?> task) {
		if (task != null && !task.isDone())
			task.cancel(false);
		if (task != null)
			scheduledTasks.remove(task);
	}

	private void cancelAllTasks() {
		for (Future<?> f : scheduledTasks) {
			if (f != null && !f.isDone())
				f.cancel(false);
		}
		scheduledTasks.clear();
		enrageTask = null;
		rayThornTask = null;
		addSpawnTask = null;
		swipingBlowTask = null;
		neuroToxinTask = null;
		deleteAddsTask = null;
	}

	private synchronized void resetPercents() {
		percents.clear();
		Collections.addAll(percents, 100, 75, 50, 25);
	}

	@Override
	protected void handleSpawned() {
		super.handleSpawned();
		resetPercents();
	}

	@Override
	protected void handleBackHome() {
		cancelAllTasks();
		resetPercents();
		isHome.set(true);
		neuroToxin.set(false);
		think = true;
		getEffectController().removeEffect(19859);
		deleteAddsNow();
		super.handleBackHome();
	}

	@Override
	protected void handleDespawned() {
		cancelAllTasks();
		deleteAddsNow();
		super.handleDespawned();
	}

	@Override
	protected void handleDied() {
		cancelAllTasks();
		synchronized (this) {
			percents.clear();
		}
		deleteAddsNow();
		super.handleDied();
	}

}
