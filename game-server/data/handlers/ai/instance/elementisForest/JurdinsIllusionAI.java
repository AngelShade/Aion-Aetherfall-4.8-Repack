package ai.instance.elementisForest;

import java.util.concurrent.atomic.AtomicBoolean;

import com.aionemu.gameserver.ai.AIActions;
import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.spawnengine.SpawnEngine;
import com.aionemu.gameserver.utils.ThreadPoolManager;
import com.aionemu.gameserver.world.World;

import ai.GeneralNpcAI;

/**
 * @author xTz
 */
@AIName("jurdins_illusion")
public class JurdinsIllusionAI extends GeneralNpcAI {

	public JurdinsIllusionAI(Npc owner) {
		super(owner);
	}

	private final AtomicBoolean triggered = new AtomicBoolean();

	@Override
	protected void handleDialogStart(Player player) {
		if (triggered.compareAndSet(false, true)) {
			var instance = getOwner().getWorldMapInstance();
			int instanceId = instance.getInstanceId();
			int worldId = instance.getMapId();
			ThreadPoolManager.getInstance().schedule(() -> {
				if (getOwner().isSpawned())
					AIActions.deleteOwner(this);
			}, 3000);
			ThreadPoolManager.getInstance().schedule(() -> {
				var map = World.getInstance().getWorldMap(worldId);
				if (map == null || map.getWorldMapInstance(instanceId) != instance || instance.getNpc(217238) != null)
					return;
				SpawnEngine.spawnObject(SpawnEngine.newSingleTimeSpawn(worldId, 217238, 472.989f, 798.109f, 130.072f, (byte) 90), instanceId);
				var smoke = SpawnEngine.spawnObject(
					SpawnEngine.newSingleTimeSpawn(worldId, 282465, 472.989f, 798.109f, 130.072f, (byte) 0), instanceId);
				if (smoke != null)
					smoke.getController().delete();
			}, 7000);
		}
		super.handleDialogStart(player);
	}
}
