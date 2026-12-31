package ai.worlds.tiamaranta.ativasCristalline;

import ai.AggressiveNpcAI;

import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.utils.ThreadPoolManager;
import com.aionemu.gameserver.ai.AIActions;
import com.aionemu.gameserver.ai.AIName;

/**
 * @author Ritsu
 */

@AIName("topazKomad")
public class TopazKomadAI extends AggressiveNpcAI {

	public TopazKomadAI(Npc owner) {
		super(owner);
	}


	@Override
	protected void handleSpawned() {
		super.handleSpawned();
		int lifetime = (getNpcId() == 282709 ? 20000 : 10000);
		toDespawn(lifetime);
	}

	private void toDespawn(int delay) {
		ThreadPoolManager.getInstance().schedule(new Runnable() {

			@Override
			public void run() {
				AIActions.deleteOwner(TopazKomadAI.this);
			}
		}, delay);
	}
}
