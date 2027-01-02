package ai.instance.elementisForest;

import com.aionemu.gameserver.ai.AIActions;
import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.model.gameobjects.Npc;

import ai.AggressiveNpcAI;

/**
 * @author Luzien
 */
@AIName("jurdinshadow")
public class JurdinsShadowAI extends AggressiveNpcAI {

	public JurdinsShadowAI(Npc owner) {
		super(owner);
	}

	@Override
	public void handleSpawned() {
		super.handleSpawned();
		AIActions.useSkill(this, 19404);
	}
}
