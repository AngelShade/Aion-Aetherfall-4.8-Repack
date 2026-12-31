package ai.worlds.sarpan;

import com.aionemu.gameserver.ai.AIActions;
import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.ai.NpcAI;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.model.flypath.FlyPathType;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.templates.spawns.SpawnTemplate;
import com.aionemu.gameserver.model.templates.windstreams.Location2D;
import com.aionemu.gameserver.model.templates.windstreams.WindstreamTemplate;
import com.aionemu.gameserver.network.aion.serverpackets.SM_SYSTEM_MESSAGE;
import com.aionemu.gameserver.network.aion.serverpackets.SM_WINDSTREAM_ANNOUNCE;
import com.aionemu.gameserver.skillengine.model.Effect;
import com.aionemu.gameserver.spawnengine.SpawnEngine;
import com.aionemu.gameserver.utils.PacketSendUtility;
import com.aionemu.gameserver.utils.ThreadPoolManager;
import com.aionemu.gameserver.world.World;

/**
 * @author xTz
 */
@AIName("ancient_windstream_activator")
public class AncientWindStreamActivatorAI extends NpcAI {

	public AncientWindStreamActivatorAI(Npc owner) {
		super(owner);
	}

	@Override
	protected void handleSpawned() {
		super.handleSpawned();
		getPosition().getWorldMapInstance().setDoorState(146, false);
		windStreamAnnounce(getOwner(), 0);
		PacketSendUtility.broadcastPacket(getOwner(), new SM_SYSTEM_MESSAGE(1401332));
		despawnNpc(207089);
		despawnNpc(207081);
		spawn(207081, 162.31667f, 2210.9192f, 555.0005f, (byte) 0, 2964);
	}

	private void startTask(final Npc npc, final int instanceId) {
		ThreadPoolManager.getInstance().schedule(() -> {
			Npc npc2 = (Npc) SpawnEngine.spawnObject(SpawnEngine.newSingleTimeSpawn(600020000, 207088, 158.58449f, 2204.0615f, 556.51917f, (byte) 0),
				instanceId);
			if (npc2 != null) {
				windStreamAnnounce(npc2, 1);
				PacketSendUtility.broadcastPacket(npc2, new SM_SYSTEM_MESSAGE(1401331));
				SpawnEngine.spawnObject(SpawnEngine.newSingleTimeSpawn(600020000, 207089, 158.58449f, 2204.0615f, 556.51917f, (byte) 0),
					instanceId);
				SpawnTemplate entrance = SpawnEngine.newSingleTimeSpawn(600020000, 207089, 143.412f, 2212.525f, 566.630f, (byte) 0);
				entrance.setStaticId(517);
				SpawnEngine.spawnObject(entrance, instanceId);
				npc2.getController().delete();
			}
			if (npc != null)
				npc.getController().delete();
		}, 15000);
	}

	private void windStreamAnnounce(final Npc npc, final int state) {
		WindstreamTemplate template = DataManager.WINDSTREAM_DATA.getStreamTemplate(npc.getPosition().getMapId());
		for (Location2D wind : template.getLocations().getLocation()) {
			if (wind.getId() == 163) {
				wind.setState(state);
				break;
			}
		}
		World.getInstance().forEachPlayer(player -> {
			if (player.getWorldId() == 600020000)
				PacketSendUtility.sendPacket(player, new SM_WINDSTREAM_ANNOUNCE(FlyPathType.WIND_PATH, 600020000, 163, state));
		});
	}

	private void despawnNpc(final int npcId) {
		getKnownList().forEachNpc(npc -> {
			if (npc.getNpcId() == npcId) {
				npc.getController().delete();
			}
		});
	}

	@Override
	protected void handleDied() {
		final int instanceId = getPosition().getInstanceId();
		Npc npc = (Npc) spawn(207087, 158.58449f, 2204.0615f, 556.51917f, (byte) 0);
		PacketSendUtility.broadcastPacket(getOwner(), new SM_SYSTEM_MESSAGE(1401330));
		getPosition().getWorldMapInstance().setDoorState(146, true);
		despawnNpc(207081);
		super.handleDied();
		AIActions.deleteOwner(this);
		startTask(npc, instanceId);
	}

	@Override
	public float modifyDamage(Creature attacker, float damage, Effect effect) {
		return 1;
	}
}
