package ai.instance.argentManor;

import com.aionemu.gameserver.ai.AIActions;
import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.ai.NpcAI;
import com.aionemu.gameserver.ai.poll.AIQuestion;
import com.aionemu.gameserver.model.gameobjects.Npc;

/**
 * @author xTz
 */
@AIName("eldritch_surkana")
public class EldritchSurkanaAI extends NpcAI {

	public EldritchSurkanaAI(Npc owner) {
		super(owner);
	}

	@Override
	public boolean ask(AIQuestion question) {
		switch (question) {
			case IS_IMMUNE_TO_ABNORMAL_STATES:
				return true;
			default:
				return false;
		}
	}

	@Override
	protected void handleDied() {
		super.handleDied();
		AIActions.deleteOwner(this);
	}

}
