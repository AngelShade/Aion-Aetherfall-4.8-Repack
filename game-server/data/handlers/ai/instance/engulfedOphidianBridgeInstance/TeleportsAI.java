package ai.instance.engulfedOphidianBridgeInstance;

import static com.aionemu.gameserver.model.DialogAction.*;

import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.model.gameobjects.Item;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.network.aion.serverpackets.SM_DIALOG_WINDOW;
import com.aionemu.gameserver.network.aion.serverpackets.SM_SYSTEM_MESSAGE;
import com.aionemu.gameserver.services.teleport.TeleportService;
import com.aionemu.gameserver.utils.PacketSendUtility;
import com.aionemu.gameserver.world.WorldMapInstance;

import ai.ActionItemNpcAI;

/**
 * @author cheatkiller
 */
@AIName("engulfedophidianteleport")
public class TeleportsAI extends ActionItemNpcAI {

	private static final int ITEM_TELEPORT_SCROLL = 164000279;

	public TeleportsAI(Npc owner) {
		super(owner);
	}

	@Override
	protected void handleUseItemFinish(Player player) {
		if (player == null || player.isDead() || player.getWorldMapInstance() != getPosition().getWorldMapInstance())
			return;
		PacketSendUtility.sendPacket(player, new SM_DIALOG_WINDOW(getObjectId(), 1011));
	}

	@Override
	public boolean onDialogSelect(Player player, int dialogActionId, int questId, int extendedRewardIndex) {
		if (player == null)
			return true;
		WorldMapInstance instance = getPosition().getWorldMapInstance();
		if (player.isDead() || getOwner().isDead() || !getOwner().isSpawned() || player.getWorldMapInstance() != instance) {
			PacketSendUtility.sendPacket(player, new SM_DIALOG_WINDOW(getObjectId(), 0));
			return true;
		}
		if (dialogActionId != SETPRO1 && dialogActionId != SETPRO2) {
			PacketSendUtility.sendPacket(player, new SM_DIALOG_WINDOW(getObjectId(), 0));
			return true;
		}
		if (checkScroll(player) && player.getInventory().decreaseByItemId(ITEM_TELEPORT_SCROLL, 1)) {
			if (dialogActionId == SETPRO1) {
				// TP North
				TeleportService.teleportTo(player, instance, 576.3873f, 462.34897f, 618.9187f, (byte) 26);
			} else {
				// TP South
				TeleportService.teleportTo(player, instance, 608.5137f, 518.11066f, 591.4151f, (byte) 0);
			}
		} else {
			PacketSendUtility.sendPacket(player, new SM_SYSTEM_MESSAGE(1402004));
		}
		PacketSendUtility.sendPacket(player, new SM_DIALOG_WINDOW(getObjectId(), 0));
		return true;
	}

	private boolean checkScroll(Player player) {
		Item key = player.getInventory().getFirstItemByItemId(ITEM_TELEPORT_SCROLL);
		return key != null && key.getItemCount() >= 1;
	}
}
