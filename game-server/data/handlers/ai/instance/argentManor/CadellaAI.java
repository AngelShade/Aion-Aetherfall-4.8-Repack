package ai.instance.argentManor;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

import com.aionemu.commons.utils.Rnd;
import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.ai.AIState;
import com.aionemu.gameserver.ai.manager.EmoteManager;
import com.aionemu.gameserver.controllers.attack.AggroTarget;
import com.aionemu.gameserver.model.EmotionType;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.network.aion.serverpackets.SM_EMOTION;
import com.aionemu.gameserver.skillengine.SkillEngine;
import com.aionemu.gameserver.utils.PacketSendUtility;
import com.aionemu.gameserver.utils.ThreadPoolManager;
import com.aionemu.gameserver.world.WorldMapInstance;

import ai.AggressiveNpcAI;

/**
 * @author xTz
 */
@AIName("cadella")
public class CadellaAI extends AggressiveNpcAI {

	public CadellaAI(Npc owner) {
		super(owner);
	}

	private boolean canThink = true;
	private Future<?> phaseTask;
	private AtomicBoolean isHome = new AtomicBoolean(true);
	int eventSkillId = 19533;

	@Override
	public boolean canThink() {
		return canThink;
	}

	@Override
	public void handleAttack(Creature creature) {
		super.handleAttack(creature);
		if (isHome.compareAndSet(true, false)) {
			spawn(282345, 958.779f, 1104.99f, 70f, (byte) 106);
			spawn(282346, 988.687f, 1113.22f, 70f, (byte) 82);
			spawn(282347, 1005.22f, 1088.83f, 70f, (byte) 60);
			spawn(282348, 988.57f, 1064.3f, 70f, (byte) 38);
			spawn(282349, 959.04f, 1072.83f, 70f, (byte) 13);
			startPhaseTask();
			sendMsg(1500460);
		}
	}

	private void cancelPhaseTask() {
		if (phaseTask != null && !phaseTask.isDone()) {
			phaseTask.cancel(true);
		}
	}

	private void startPhaseTask() {
		phaseTask = ThreadPoolManager.getInstance().scheduleAtFixedRate(new Runnable() {

			@Override
			public void run() {
				if (isDead()) {
					cancelPhaseTask();
				} else {
					startHealPhase();
				}
			}
		}, 20000, 60000);
	}

	private void startHealPhase() {
		final List<Npc> helpers = getHelpers();
		if (helpers.isEmpty()) {
			cancelPhaseTask();
			return;
		}
		SkillEngine.getInstance().getSkill(getOwner(), 19541, 60, getOwner()).useNoAnimationSkill();
		canThink = false;
		EmoteManager.emoteStopAttacking(getOwner());
		setStateIfNot(AIState.WALKING);
		sendMsg(1500461);
		ThreadPoolManager.getInstance().schedule(new Runnable() {

			@Override
			public void run() {
				if (!isDead()) {
					Npc npc = Rnd.get(helpers);
					npc.getEffectController().removeEffect(19571);
					npc.setTarget(getOwner());
					npc.setState(64);
					PacketSendUtility.broadcastPacket(npc, new SM_EMOTION(npc, EmotionType.CHANGE_SPEED, 0, npc.getObjectId()));
					npc.getMoveController().moveToTargetObject();
				}
			}

		}, 2000);
		ThreadPoolManager.getInstance().schedule(new Runnable() {

			@Override
			public void run() {
				if (!isDead()) {
					canThink = true;
					eventSkillId++;
					Creature creature = getAggroList().getTarget(AggroTarget.MOST_HATED);
					if (creature == null || creature.isDead() || !getOwner().canSee(creature)) {
						setStateIfNot(AIState.FIGHT);
						think();
					} else {
						getOwner().setTarget(creature);
						getOwner().getGameStats().renewLastAttackTime();
						getOwner().getGameStats().renewLastAttackedTime();
						getOwner().getGameStats().renewLastChangeTargetTime();
						getOwner().getGameStats().renewLastSkillTime();
						// setStateIfNot(AIState.FIGHT);
						handleCreatureAggro(creature);
						SkillEngine.getInstance().getSkill(getOwner(), eventSkillId, 60, getOwner()).useNoAnimationSkill();
					}
				}
			}

		}, 17000);
	}

	private List<Npc> getHelpers() {
		List<Npc> helpers = new ArrayList<>();
		WorldMapInstance instance = getPosition().getWorldMapInstance();
		Npc npc1 = instance.getNpc(282345);
		if (npc1 != null && !npc1.isDead()) {
			helpers.add(npc1);
		}
		Npc npc2 = instance.getNpc(282346);
		if (npc2 != null && !npc2.isDead()) {
			helpers.add(npc2);
		}
		Npc npc3 = instance.getNpc(282347);
		if (npc3 != null && !npc3.isDead()) {
			helpers.add(npc3);
		}
		Npc npc4 = instance.getNpc(282348);
		if (npc4 != null && !npc4.isDead()) {
			helpers.add(npc4);
		}
		Npc npc5 = instance.getNpc(282349);
		if (npc5 != null && !npc5.isDead()) {
			helpers.add(npc5);
		}
		return helpers;
	}

	private void deleteHelpers() {
		WorldMapInstance instance = getPosition().getWorldMapInstance();
		if (instance != null) {
			deleteNpcs(instance.getNpcs(282345));
			deleteNpcs(instance.getNpcs(282346));
			deleteNpcs(instance.getNpcs(282347));
			deleteNpcs(instance.getNpcs(282348));
			deleteNpcs(instance.getNpcs(282349));
		}
	}

	private void deleteNpcs(List<Npc> npcs) {
		for (Npc npc : npcs) {
			if (npc != null) {
				npc.getController().delete();
			}
		}
	}

	private void sendMsg(int msg) {
		PacketSendUtility.broadcastMessage(getOwner(), msg, 0);
	}

	@Override
	protected void handleDied() {
		cancelPhaseTask();
		deleteHelpers();
		WorldMapInstance instance = getPosition().getWorldMapInstance();
		if (instance != null) {
			instance.setDoorState(15, true);
			instance.setDoorState(64, true);
			instance.setDoorState(76, true);
		}
		super.handleDied();
	}

	@Override
	protected void handleDespawned() {
		cancelPhaseTask();
		deleteHelpers();
		super.handleDespawned();
	}

	@Override
	protected void handleBackHome() {
		getEffectController().removeEffect(19533);
		getEffectController().removeEffect(19534);
		getEffectController().removeEffect(19535);
		getEffectController().removeEffect(19536);
		getEffectController().removeEffect(19537);
		getEffectController().removeEffect(19538);
		getEffectController().removeEffect(19539);
		getEffectController().removeEffect(19540);
		getEffectController().removeEffect(19525);
		getEffectController().removeEffect(19526);
		getEffectController().removeEffect(19527);
		getEffectController().removeEffect(19528);
		getEffectController().removeEffect(19529);
		canThink = true;
		eventSkillId = 19533;
		cancelPhaseTask();
		deleteHelpers();
		isHome.set(true);
		super.handleBackHome();
	}
}
