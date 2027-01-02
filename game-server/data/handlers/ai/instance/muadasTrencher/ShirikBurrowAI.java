package ai.instance.muadasTrencher;

import java.util.concurrent.Future;

import com.aionemu.commons.utils.Rnd;
import com.aionemu.gameserver.ai.AIActions;
import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.ai.poll.AIQuestion;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.utils.PacketSendUtility;
import com.aionemu.gameserver.utils.ThreadPoolManager;
import com.aionemu.gameserver.world.WorldPosition;

import ai.AggressiveNpcAI;

/**
 * @author xTz
 */
@AIName("shirik_burrow")
public class ShirikBurrowAI extends AggressiveNpcAI {

	private Future<?> lifeTask;

	public ShirikBurrowAI(Npc owner) {
		super(owner);
	}

	@Override
	public boolean canThink() {
		return false;
	}

	@Override
	protected void handleSpawned() {
		startLifeTask();
		super.handleSpawned();
	}

	@Override
	protected void handleDespawned() {
		cancelLifeTask();
		super.handleDespawned();
	}

	@Override
	protected void handleDied() {
		cancelLifeTask();
		super.handleDied();
		AIActions.deleteOwner(this);
	}

	private void startLifeTask() {
		lifeTask = ThreadPoolManager.getInstance().schedule(() -> {
			if (!isDead()) {
				rndSpawn(282535);
				rndSpawn(282535);
				AIActions.deleteOwner(this);
			}
		}, 25000);
	}

	private void rndSpawn(int npcId) {
		float direction = Rnd.get(0, 199) / 100f;
		int distance = Rnd.get(1, 2);
		float x1 = (float) (Math.cos(Math.PI * direction) * distance);
		float y1 = (float) (Math.sin(Math.PI * direction) * distance);
		WorldPosition p = getPosition();
		if (p != null && spawn(npcId, p.getX() + x1, p.getY() + y1, p.getZ(), (byte) 0) instanceof Npc npc)
			PacketSendUtility.broadcastMessage(npc, 1500307, 1000);
	}

	private void cancelLifeTask() {
		if (lifeTask != null && !lifeTask.isDone())
			lifeTask.cancel(false);
	}

	@Override
	public boolean ask(AIQuestion question) {
		return switch (question) {
			case IS_IMMUNE_TO_ABNORMAL_STATES -> true;
			case ALLOW_DECAY, ALLOW_RESPAWN, REWARD_LOOT, REWARD_AP_XP_DP_LOOT -> false;
			default -> super.ask(question);
		};
	}

}
