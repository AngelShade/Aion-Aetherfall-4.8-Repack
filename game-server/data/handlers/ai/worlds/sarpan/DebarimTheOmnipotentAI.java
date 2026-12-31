package ai.worlds.sarpan;

import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;

import ai.AggressiveNpcAI;

/**
 * @author Luzien note: closing door 860 -> collapse room TODO: sniff fight AI
 */
@AIName("debarim")
public class DebarimTheOmnipotentAI extends AggressiveNpcAI {

	private boolean isStart;

	public DebarimTheOmnipotentAI(Npc owner) {
		super(owner);
	}

	@Override
	public void handleCreatureAggro(Creature creature) {
		super.handleCreatureAggro(creature);
		if (creature instanceof Player && !isStart) {
			isStart = true;
			getPosition().getWorldMapInstance().setDoorState(480, true); // bugged door, displayed state is the opposite
		}
	}

	@Override
	public void handleDied() {
		super.handleDied();
		getPosition().getWorldMapInstance().setDoorState(480, false);
	}

	@Override
	public void handleBackHome() {
		super.handleBackHome();
		isStart = false;
		getPosition().getWorldMapInstance().setDoorState(480, false);
	}
}
