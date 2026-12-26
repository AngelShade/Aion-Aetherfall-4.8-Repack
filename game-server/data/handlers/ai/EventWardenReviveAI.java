package ai;

import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.services.DialogService;
import com.aionemu.gameserver.services.dynamicevents.DynamicEventService;
import com.aionemu.gameserver.utils.PacketSendUtility;

/**
 * Clickable field-aid beacon spawned right beside a fallen Road Warden during a Dynamic Event.
 * Allows any same-faction player to revive the fallen Warden with a 3-second channel bar,
 * without requiring a class Resurrection spell or scroll.
 */
@AIName("event_warden_revive")
public class EventWardenReviveAI extends ActionItemNpcAI {

	public EventWardenReviveAI(Npc owner) {
		super(owner);
	}

	@Override
	protected int getTalkDelayInMs() {
		return 3000;
	}

	@Override
	protected void handleDialogStart(Player player) {
		if (!DialogService.isInteractionAllowed(player, getOwner()))
			return;
		String refusal = DynamicEventService.wardenReviveRefusal(getOwner(), player);
		if (refusal != null) {
			PacketSendUtility.sendMessage(player, "[Event] " + refusal);
			return;
		}
		PacketSendUtility.sendMessage(player, "[Event] Channeling field aid to revive the fallen Road Warden...");
		super.handleDialogStart(player);
	}

	@Override
	protected void handleUseItemFinish(Player player) {
		DynamicEventService.completeWardenReviveBeacon(getOwner(), player);
	}
}
