package ai.worlds.tiamaranta;

import java.util.concurrent.Future;

import ai.AggressiveNpcAI;

import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.utils.ThreadPoolManager;
import com.aionemu.gameserver.ai.AIActions;
import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.ai.poll.AIQuestion;
import com.aionemu.gameserver.skillengine.SkillEngine;
import com.aionemu.gameserver.world.WorldPosition;

/**
 * @author xTz
 */
@AIName("golden_tatar_paralysis_eye")
public class GoldenTatarParalysisEyeAI extends AggressiveNpcAI {

	public GoldenTatarParalysisEyeAI(Npc owner) {
		super(owner);
	}


	private Future<?> task;
	private int spawnCount;

	@Override
	public boolean canThink() {
		return false;
	}

	@Override
	protected void handleSpawned() {
		super.handleSpawned();
		if (getNpcId() == 282744) {
			startSpawnTask();
		} else {
			SkillEngine.getInstance().getSkill(getOwner(), 20213, 60, getOwner()).useNoAnimationSkill();
			task = ThreadPoolManager.getInstance().schedule(new Runnable() {

				@Override
				public void run() {
					if (!isDead()) {
						AIActions.deleteOwner(GoldenTatarParalysisEyeAI.this);
					}
				}

			}, 2000);

		}
	}

	private void startSpawnTask() {
		task = ThreadPoolManager.getInstance().scheduleAtFixedRate(new Runnable() {

			@Override
			public void run() {
				if (isDead()) {
					cancelTask();
				} else {
					spawnCount++;
					WorldPosition p = getPosition();
					spawn(282745, p.getX(), p.getY(), p.getZ(), p.getHeading());
					if (spawnCount >= 10) {
						cancelTask();
						AIActions.deleteOwner(GoldenTatarParalysisEyeAI.this);
					}
				}
			}

		}, 14000, 2000);
	}

	private void cancelTask() {
		if (task != null && !task.isDone()) {
			task.cancel(true);
		}
	}

	@Override
	public boolean ask(AIQuestion question) {
		return question == AIQuestion.IS_IMMUNE_TO_ABNORMAL_STATES;
	}

	@Override
	protected void handleDespawned() {
		cancelTask();
		super.handleDespawned();
	}

	@Override
	protected void handleDied() {
		cancelTask();
		super.handleDied();
		AIActions.deleteOwner(this);
	}

}
