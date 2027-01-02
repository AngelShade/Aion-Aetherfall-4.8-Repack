package ai.instance.elementisForest;

import com.aionemu.commons.utils.Rnd;
import com.aionemu.gameserver.ai.AIActions;
import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.utils.ThreadPoolManager;

import ai.AggressiveNpcAI;

/**
 * @author Luzien
 */
@AIName("canyonmark")
public class CanyonMarkAI extends AggressiveNpcAI {

	public CanyonMarkAI(Npc owner) {
		super(owner);
	}

	private Creature target;

	@Override
	public void handleSpawned() {
		super.handleSpawned();
		markTarget();
	}

	private void markTarget() {
		ThreadPoolManager.getInstance().schedule(new Runnable() {

			@Override
			public void run() {
				target = (Creature) getOwner().getTarget();
				if (target != null) {
					AIActions.useSkill(CanyonMarkAI.this, 19504);

					ThreadPoolManager.getInstance().schedule(new Runnable() {

						@Override
						public void run() {
							if (!isDead()) {
								AIActions.targetCreature(CanyonMarkAI.this, target);
								AIActions.useSkill(CanyonMarkAI.this, 19505);
								AIActions.deleteOwner(CanyonMarkAI.this);
							}
						}

					}, Rnd.get(5, 10) * 1000);

				} else
					AIActions.deleteOwner(CanyonMarkAI.this);
			}
		}, 5000);
	}
}
