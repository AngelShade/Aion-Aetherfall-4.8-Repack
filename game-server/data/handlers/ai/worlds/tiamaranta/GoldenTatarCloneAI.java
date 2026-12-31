package ai.worlds.tiamaranta;

import ai.AggressiveNpcAI;

import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.ai.poll.AIQuestion;

/**
 * @author xTz
 */
@AIName("golden_tatar_clone")
public class GoldenTatarCloneAI extends AggressiveNpcAI {

	public GoldenTatarCloneAI(Npc owner) {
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

}
