package ai.worlds.tiamaranta;

import com.aionemu.commons.utils.Rnd;
import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.ai.NpcAI;
import com.aionemu.gameserver.ai.manager.WalkManager;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.utils.PacketSendUtility;

/**
 * @author xTz
 */
@AIName("protectorate_cavalry_scout")
public class ProtectorateCavalryScoutAI extends NpcAI {

	public ProtectorateCavalryScoutAI(Npc owner) {
		super(owner);
	}


	private int size;

	@Override
	protected void handleSpawned() {
		super.handleSpawned();
		spawnEventNpc();
	}

	private void spawnEventNpc() {
		size++;
		int npcId = 0;
		switch (Rnd.get(1, 3)) {
			case 1:
				npcId = 799991;
				break;
			case 2:
				npcId = 799992;
				break;
			case 3:
				npcId = 799993;
				break;
		}
		int msg = 0;
		switch (Rnd.get(1, 3)) {
			case 1:
				msg = 340937;
				break;
			case 2:
				msg = 340955;
				break;
			case 3:
				msg = 0;
				break;
		}
		Npc npc = (Npc) spawn(npcId, 131.34761f, 2770.1194f, 293.92636f, (byte) 100);
		npc.getSpawn().setWalkerId("6000300001");
		WalkManager.startWalking((NpcAI) npc.getAi());
		npc.setState(1);
		if (msg != 0) {
			PacketSendUtility.broadcastMessage(npc, msg, 2000);
		}

	}

	@Override
	protected void handleCreatureMoved(Creature creature) {
		if (creature instanceof Npc) {
			Npc npc = (Npc) creature;
			int npcId = npc.getNpcId();
			if (npcId == 799991 || npcId == 799992 || npcId == 799993) {
				int point = npc.getMoveController().getCurrentStep() != null ? npc.getMoveController().getCurrentStep().getStepIndex() : -1;
				if (point == 4 && size < 2) {
					spawnEventNpc();
				} else if (point == 0) {
					npc.getMoveController().abortMove();
					npc.getSpawn().setWalkerId(null);
					WalkManager.stopWalking((NpcAI) npc.getAi());
					npc.getController().delete();
					size--;
				}
			}
		}
		super.handleCreatureMoved(creature);
	}

}
