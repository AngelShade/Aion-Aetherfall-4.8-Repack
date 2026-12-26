package ai;

import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.services.DialogService;
import com.aionemu.gameserver.services.dynamicevents.DynamicEventService;
import com.aionemu.gameserver.utils.PacketSendUtility;

/**
 * World Event ground chest (NPC 839181): spawned where a defeated event leader fell.
 * Every eligible participant opens it once for their personal daily chest; the chest stays
 * in the world for other defenders until its despawn timer expires.
 */
@AIName("event_chest")
public class EventChestAI extends ActionItemNpcAI {

	public EventChestAI(Npc owner) {
		super(owner);
	}

	@Override
	protected void handleDialogStart(Player player) {
		if (!DialogService.isInteractionAllowed(player, getOwner()))
			return;
		String refusal = DynamicEventService.chestRefusal(getOwner(), player);
		if (refusal != null) {
			PacketSendUtility.sendMessage(player, "[Event] " + refusal);
			return;
		}
		super.handleDialogStart(player);
	}

	@Override
	protected void handleUseItemFinish(Player player) {
		DynamicEventService.openChest(getOwner(), player);
	}
}
