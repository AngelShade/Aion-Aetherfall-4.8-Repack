package ai.instance.rentusBase;

import java.util.concurrent.Future;

import com.aionemu.gameserver.ai.AIActions;
import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.skillengine.SkillEngine;
import com.aionemu.gameserver.utils.ThreadPoolManager;

import ai.GeneralNpcAI;

/**
 * @author xTz
 */
@AIName("spilled_oil")
public class SpilledOilAI extends GeneralNpcAI {

	private int count;
	private Future<?> oilTask;

	public SpilledOilAI(Npc owner) {
		super(owner);
	}

	@Override
	protected void handleSpawned() {
		super.handleSpawned();
		startEventTask();
	}

	private void startEventTask() {
		oilTask = ThreadPoolManager.getInstance().schedule(() -> {
			if (!isDead() && getOwner().isSpawned()) {
				count++;
				if (count < 4) {
					SkillEngine.getInstance().getSkill(getOwner(), 19658, 60, getOwner()).useNoAnimationSkill();
					startEventTask();
				} else {
					delete();
				}
			}
		}, 4000);
	}

	private void cancelOilTask() {
		if (oilTask != null && !oilTask.isDone())
			oilTask.cancel(true);
	}

	@Override
	protected void handleDied() {
		cancelOilTask();
		super.handleDied();
	}

	@Override
	protected void handleDespawned() {
		cancelOilTask();
		super.handleDespawned();
	}

	private void delete() {
		AIActions.deleteOwner(this);
	}
}
