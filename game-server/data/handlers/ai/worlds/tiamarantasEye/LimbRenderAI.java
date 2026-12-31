package ai.worlds.tiamarantasEye;

import com.aionemu.gameserver.ai.AIActions;
import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.skillengine.model.Effect;
import com.aionemu.gameserver.utils.PacketSendUtility;

import ai.GeneralNpcAI;

/**
 * @author cheatkiller
 */
@AIName("limbrender")
public class LimbRenderAI extends GeneralNpcAI {

	private int attackCount;

	public LimbRenderAI(Npc owner) {
		super(owner);
	}

	@Override
	public void handleAttack(Creature creature) {
		super.handleAttack(creature);
		attackCount++;
		PacketSendUtility.broadcastMessage(getOwner(), 1401462);
		if (attackCount == 100) {
			attackCount = 0;
			AIActions.useSkill(this, 20655);
			PacketSendUtility.broadcastMessage(getOwner(), 1401463);
		}
	}

	@Override
	public float modifyDamage(Creature attacker, float damage, Effect effect) {
		return 1;
	}

	@Override
	protected void handleSpawned() {
		super.handleSpawned();
		PacketSendUtility.broadcastMessage(getOwner(), 1401461);
	}
}
