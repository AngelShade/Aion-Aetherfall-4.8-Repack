package ai.instance.muadasTrencher;

import com.aionemu.gameserver.ai.AIActions;
import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.ai.poll.AIQuestion;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.world.WorldPosition;

import ai.AggressiveNpcAI;

/**
 * @author xTz
 */
@AIName("shirik_regulator")
public class ShirikRegulatorAI extends AggressiveNpcAI {

	public ShirikRegulatorAI(Npc owner) {
		super(owner);
	}

	@Override
	protected void handleDied() {
		WorldPosition p = getPosition();
		if (p != null) {
			spawn(282539, p.getX(), p.getY(), p.getZ(), (byte) 0);
		}
		super.handleDied();
		AIActions.deleteOwner(this);
	}

	@Override
	public boolean ask(AIQuestion question) {
		return switch (question) {
			case ALLOW_DECAY, ALLOW_RESPAWN, REWARD_LOOT, REWARD_AP_XP_DP_LOOT -> false;
			default -> super.ask(question);
		};
	}

}
