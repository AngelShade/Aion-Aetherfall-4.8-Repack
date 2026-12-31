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
@AIName("golden_tatar_lava")
public class GoldenTatarLavaAI extends AggressiveNpcAI {

	public GoldenTatarLavaAI(Npc owner) {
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
		if (getNpcId() == 282746) {
			startSpawnTask();
		} else {
			ThreadPoolManager.getInstance().schedule(new Runnable() {

				@Override
				public void run() {
					if (!isDead()) {
						SkillEngine.getInstance().getSkill(getOwner(), 20215, 60, getOwner()).useNoAnimationSkill();
						AIActions.deleteOwner(GoldenTatarLavaAI.this);
					}
				}

			}, 500);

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
					spawn(282747, p.getX(), p.getY(), p.getZ(), p.getHeading());
					if (spawnCount >= 20) {
						cancelTask();
						AIActions.deleteOwner(GoldenTatarLavaAI.this);
					}
				}
			}

		}, 3000, 3000);
	}

	private void cancelTask() {
		if (task != null && !task.isDone()) {
			task.cancel(true);
		}
	}

	@Override
	public boolean ask(AIQuestion question) {
		return super.ask(question);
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
