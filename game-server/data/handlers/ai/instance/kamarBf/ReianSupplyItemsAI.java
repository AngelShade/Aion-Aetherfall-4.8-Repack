package ai.instance.kamarBf;

import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;

import ai.ChestAI;

/**
 * @author Cheatkiller
 */
@AIName("reiansupplyitems")
public class ReianSupplyItemsAI extends ChestAI {

	private Npc flag;

	public ReianSupplyItemsAI(Npc owner) {
		super(owner);
	}

	@Override
	protected synchronized void handleUseItemFinish(Player player) {
		super.handleUseItemFinish(player);
	}

	@Override
	protected void handleSpawned() {
		super.handleSpawned();
		flag = (Npc) spawn(801959, getOwner().getX(), getOwner().getY(), getOwner().getZ(), (byte) 0);
	}

	@Override
	protected void handleDespawned() {
		super.handleDespawned();
		deleteFlag();
	}

	@Override
	protected void handleDied() {
		super.handleDied();
		deleteFlag();
	}

	private void deleteFlag() {
		Npc old = flag;
		flag = null;
		if (old != null)
			old.getController().delete();
	}
}
