package ai.instance.elementisForest;

import java.util.concurrent.Future;

import com.aionemu.gameserver.ai.AIActions;
import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.utils.ThreadPoolManager;

import ai.AggressiveNpcAI;

/**
 * @author Luzien
 */
@AIName("canyonfragment")
public class CanyonFragmentAI extends AggressiveNpcAI {

	public CanyonFragmentAI(Npc owner) {
		super(owner);
	}

	private Future<?> task;

	@Override
	public boolean canThink() {
		return false;
	}

	@Override
	public void handleSpawned() {
		super.handleSpawned();
		schedule();
	}

	@Override
	public void handleDied() {
		super.handleDied();
		if (!task.isDone())
			task.cancel(false);
	}

	private void schedule() {
		task = ThreadPoolManager.getInstance().schedule(new Runnable() {

			@Override
			public void run() {
				if (!isDead()) {
					spawn(282430, getPosition().getX(), getPosition().getY(), getPosition().getZ(), (byte) 0);
					AIActions.deleteOwner(CanyonFragmentAI.this);
				}
			}

		}, 25000);
	}

}
