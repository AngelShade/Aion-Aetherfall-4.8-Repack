package ai.instance.argentManor;

import com.aionemu.gameserver.ai.AIActions;
import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.ai.manager.WalkManager;
import com.aionemu.gameserver.model.gameobjects.Npc;

import ai.GeneralNpcAI;

/**
 * @author xTz
 */
@AIName("davlins_apprentice")
public class DavlinsApprenticeAI extends GeneralNpcAI {

	public DavlinsApprenticeAI(Npc owner) {
		super(owner);
	}

	@Override
	public boolean canThink() {
		return false;
	}

	@Override
	protected void handleMoveArrived() {
		var step = getOwner().getMoveController().getCurrentStep();
		if (step != null && step.getStepIndex() == 5) {
			WalkManager.stopWalking(this);
			AIActions.deleteOwner(this);
			return;
		}
		super.handleMoveArrived();
	}

}
