package ai.instance.elementisForest;

import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

import com.aionemu.commons.utils.Rnd;
import com.aionemu.gameserver.ai.AIActions;
import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.ai.AIState;
import com.aionemu.gameserver.ai.AISubState;
import com.aionemu.gameserver.ai.poll.AIQuestion;
import com.aionemu.gameserver.model.EmotionType;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.network.aion.serverpackets.SM_EMOTION;
import com.aionemu.gameserver.utils.PacketSendUtility;
import com.aionemu.gameserver.utils.ThreadPoolManager;
import com.aionemu.gameserver.world.WorldPosition;

import ai.AggressiveNpcAI;

/**
 * @author xTz
 */
@AIName("restored_hetgolem")
public class RestoredHetgolemAI extends AggressiveNpcAI {

	public RestoredHetgolemAI(Npc owner) {
		super(owner);
	}

	private Future<?> lifeTask;
	private AtomicBoolean isStartEvent = new AtomicBoolean(false);

	@Override
	public boolean canThink() {
		return false;
	}

	@Override
	protected void handleSpawned() {
		super.handleSpawned();
		ThreadPoolManager.getInstance().schedule(new Runnable() {

			@Override
			public void run() {
				if (!isDead()) {
					getMoveController().abortMove();
					setSubStateIfNot(AISubState.WALK_RANDOM);
					setStateIfNot(AIState.WALKING);
					float direction = Rnd.get(0, 199) / 100f;
					float x1 = (float) (Math.cos(Math.PI * direction) * 8);
					float y1 = (float) (Math.sin(Math.PI * direction) * 8);
					WorldPosition p = getPosition();
					if (p != null && p.getWorldMapInstance() != null) {
						getMoveController().moveToPoint(p.getX() + x1, p.getY() + y1, p.getZ());
						getOwner().setState(1);
						PacketSendUtility.broadcastPacket(getOwner(), new SM_EMOTION(getOwner(), EmotionType.CHANGE_SPEED, 0, getObjectId()));
					}
				}
			}

		}, 3000);
		startLifeTask();
	}

	private void startLifeTask() {
		lifeTask = ThreadPoolManager.getInstance().schedule(new Runnable() {

			@Override
			public void run() {
				if (!isDead()) {
					spawnEvent();
				}
			}

		}, 5000);
	}

	private void cancelTask() {
		if (lifeTask != null && !lifeTask.isDone()) {
			lifeTask.cancel(true);
		}
	}

	private void spawnEvent() {
		if (isStartEvent.compareAndSet(false, true)) {
			WorldPosition p = getPosition();
			if (p != null && p.getWorldMapInstance() != null) {
				spawn(282308, p.getX(), p.getY(), p.getZ(), p.getHeading());
				Npc npc = (Npc) spawn(282465, p.getX(), p.getY(), p.getZ(), p.getHeading());
				npc.getController().delete();
			}
			AIActions.deleteOwner(this);
		}
	}

	@Override
	protected void handleDespawned() {
		cancelTask();
		super.handleDespawned();
	}

	@Override
	public void handleDied() {
		cancelTask();
		spawnEvent();
		super.handleDied();
	}

	@Override
	public boolean ask(AIQuestion question) {
		return switch (question) {
			case ALLOW_DECAY, ALLOW_RESPAWN, REWARD_AP_XP_DP_LOOT, REWARD_LOOT, REWARD_AP -> false;
			case IS_IMMUNE_TO_ABNORMAL_STATES -> true;
			default -> super.ask(question);
		};
	}


}
