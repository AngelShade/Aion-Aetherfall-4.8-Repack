package ai.instance.argentManor;

import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.model.gameobjects.Npc;

import ai.AggressiveNpcAI;

/**
 * @author xTz
 */
@AIName("summoned_pletus")
public class SummonedPletusAI extends AggressiveNpcAI {

	public SummonedPletusAI(Npc owner) {
		super(owner);
	}

	@Override
	public boolean canThink() {
		return false;
	}

}
