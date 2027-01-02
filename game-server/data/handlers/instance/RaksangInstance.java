package instance;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.instance.handlers.GeneralInstanceHandler;
import com.aionemu.gameserver.instance.handlers.InstanceID;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.templates.portal.PortalLoc;
import com.aionemu.gameserver.network.aion.serverpackets.SM_SYSTEM_MESSAGE;
import com.aionemu.gameserver.services.teleport.TeleportService;
import com.aionemu.gameserver.skillengine.SkillEngine;
import com.aionemu.gameserver.utils.ThreadPoolManager;
import com.aionemu.gameserver.world.WorldMapInstance;

@InstanceID(300310000)
public class RaksangInstance extends GeneralInstanceHandler {

	private static final int[] SEALS = { 87, 167, 114, 165 };
	private final AtomicInteger gargoyles = new AtomicInteger();
	private final AtomicInteger generators = new AtomicInteger();
	private final AtomicInteger informers = new AtomicInteger();
	private final AtomicInteger helpers = new AtomicInteger();
	private final Set<Integer> defeated = ConcurrentHashMap.newKeySet();

	public RaksangInstance(WorldMapInstance instance) {
		super(instance);
	}

	@Override
	public void onInstanceCreate() {
		Npc keeper = instance.getNpc(217392);
		if (keeper != null)
			SkillEngine.getInstance().getSkill(keeper, 19126, 60, keeper).useNoAnimationSkill();
	}

	@Override
	public void onDie(Npc npc) {
		int id = npc.getNpcId();
		if (id != 217455 && !defeated.add(id))
			return;
		switch (id) {
			case 730453, 730454, 730455, 730456 -> {
				int index = generators.getAndIncrement();
				instance.setDoorState(SEALS[index], true);
				sendMsg(new SM_SYSTEM_MESSAGE(index == 3 ? 1401134 : 1401133));
			}
			case 217399, 217400 -> {
				if (defeated.contains(217399) && defeated.contains(217400))
					removeArmor(217392);
			}
			case 217392 -> instance.setDoorState(103, true);
			case 217469 -> instance.setDoorState(107, true);
			case 217471, 217472 -> {
				if (gargoyles.incrementAndGet() == 2) {
					sendMsg(new SM_SYSTEM_MESSAGE(1401159));
					removeArmor(217473);
				}
			}
			case 217473 -> {
				instance.setDoorState(105, true);
				Npc dust = (Npc) spawn(701075, 1068.630f, 967.205f, 138.785f, (byte) 0, 323);
				if (dust != null)
					ThreadPoolManager.getInstance().schedule(() -> {
						if (dust.isSpawned())
							dust.getController().delete();
					}, 4000);
			}
			case 217455 -> {
				int count = informers.incrementAndGet();
				if (count < 4)
					sendMsg(new SM_SYSTEM_MESSAGE(1401160));
				else if (count == 4) {
					spawn(217456, 615.081f, 640.660f, 524.195f, (byte) 0);
					sendMsg(new SM_SYSTEM_MESSAGE(1401135));
				}
			}
			case 217425, 217451, 217456 -> {
				if (id == 217425) {
					instance.setDoorState(294, true);
					instance.setDoorState(295, true);
				} else if (id == 217451) {
					instance.setDoorState(118, true);
				}
				sendMsg(new SM_SYSTEM_MESSAGE(helpers.incrementAndGet() == 3 ? 1401162 : 1401161));
			}
			case 217475, 217647 -> {
				if (id == 217647)
					instance.getNpcs(217425, 217451).forEach(n -> n.getController().deleteIfAliveOrCancelRespawn());
				completeRun(npc);
			}
		}
	}

	private void removeArmor(int npcId) {
		Npc npc = instance.getNpc(npcId);
		if (npc != null)
			npc.getEffectController().removeEffect(19126);
	}

	@Override
	public void handleUseItemFinish(Player player, Npc npc) {
		if (player.getWorldMapInstance() != instance)
			return;
		switch (npc.getNpcId()) {
			case 701084 -> {
				boolean weakened = helpers.get() == 3;
				spawn(weakened ? 217475 : 217647, 1063.08f, 903.13f, 138.744f, (byte) 29);
			}
			case 730438 -> travel(player, 3003107);
			case 730441 -> travel(player, 3003104);
			case 730457 -> {
				Npc entrance = instance.getNpc(730436);
				if (entrance != null)
					TeleportService.teleportTo(player, instance, entrance.getX(), entrance.getY(), entrance.getZ());
			}
			case 730445, 730450 -> TeleportService.moveToInstanceExit(player, 300310000, player.getRace());
		}
	}

	private void travel(Player player, int locId) {
		PortalLoc loc = DataManager.PORTAL_LOC_DATA.getPortalLoc(locId);
		TeleportService.teleportTo(player, instance, loc.getX(), loc.getY(), loc.getZ(), loc.getH());
	}
}
