package ai.worlds.idiandepth;

import ai.GeneralNpcAI;

import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.ai.AIActions;
import com.aionemu.gameserver.ai.AIName;

/**
 * @author Tibald
 */
@AIName("blackenedgrave")
public class BlackenedGraveAI extends GeneralNpcAI {

	public BlackenedGraveAI(Npc owner) {
		super(owner);
	}


	@Override
	public boolean canThink() {
		return false;
	}

	@Override
	protected void handleDied() {
		super.handleDied();
		spawn(284262, getOwner().getX(), getOwner().getY(), getOwner().getZ(), (byte) 0);
		AIActions.deleteOwner(this);
	}
}
