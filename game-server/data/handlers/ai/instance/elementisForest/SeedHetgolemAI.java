package ai.instance.elementisForest;

import com.aionemu.gameserver.ai.AIActions;
import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.world.WorldPosition;

import ai.AggressiveNpcAI;

/**
 * @author xTz
 */
@AIName("seed_hetgolem")
public class SeedHetgolemAI extends AggressiveNpcAI {

	public SeedHetgolemAI(Npc owner) {
		super(owner);
	}

	@Override
	public void handleDied() {
		WorldPosition p = getPosition();
		if (p != null && p.getWorldMapInstance() != null) {
			spawn(282441, p.getX(), p.getY(), p.getZ(), p.getHeading());
			Npc npc = (Npc) spawn(282465, p.getX(), p.getY(), p.getZ(), p.getHeading());
			npc.getController().delete();
		}
		super.handleDied();
		AIActions.deleteOwner(this);

	}

}
