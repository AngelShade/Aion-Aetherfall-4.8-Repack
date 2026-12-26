package admincommands;

import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.services.dynamicevents.DynamicEventService;
import com.aionemu.gameserver.services.dynamicevents.EventMetaService;
import com.aionemu.gameserver.services.playerbot.PlayerBotDynamicEvents;
import com.aionemu.gameserver.utils.chathandlers.AdminCommand;

/** Test shortcut for world events (config/dynamic-events/README.md). Normal play never needs it: Road Wardens start events on their own. */
public class DynEvent extends AdminCommand {

	public DynEvent() {
		super("dynevent", "Starts, stops or lists world events.", """
			start - Your targeted Road Warden starts a fitting event now.
			start <chain> - Starts that chain, for example road-ambush or supply-raid.
			stop - Ends the event around you now, without rewards.
			status - Lists loaded chains and running events.
			meta status|start|boss|stop [mapId] | meta pressure <amount> - Inspects or drives zone meta events.
			""");
	}

	@Override
	public void execute(Player player, String... params) {
		if (params.length == 0) {
			sendInfo(player);
			return;
		}
		switch (params[0].toLowerCase()) {
			case "start" -> sendInfo(player, PlayerBotDynamicEvents.force(player, params.length > 1 ? params[1] : null));
			case "stop" -> sendInfo(player, DynamicEventService.stop(player));
			case "status" -> {
				for (String line : DynamicEventService.status().split("\n"))
					sendInfo(player, line);
			}
			case "meta" -> handleMeta(player, params);
			default -> sendInfo(player);
		}
	}

	private void handleMeta(Player player, String... params) {
		if (params.length < 2 || params[1].equalsIgnoreCase("status")) {
			for (String line : EventMetaService.statusLines())
				sendInfo(player, line);
			return;
		}
		String sub = params[1].toLowerCase();
		if (sub.equals("pressure")) {
			if (params.length < 3) {
				sendInfo(player, "Usage: //dynevent meta pressure <amount>");
				return;
			}
			try {
				int delta = Integer.parseInt(params[2]);
				int mapId = params.length > 3 ? Integer.parseInt(params[3]) : player.getWorldId();
				sendInfo(player, EventMetaService.addPressure(mapId, delta));
			} catch (NumberFormatException e) {
				sendInfo(player, "Usage: //dynevent meta pressure <amount> [mapId]");
			}
			return;
		}
		int mapId = player.getWorldId();
		if (params.length > 2) {
			try {
				mapId = Integer.parseInt(params[2]);
			} catch (NumberFormatException e) {
				sendInfo(player, "Invalid map ID: " + params[2]);
				return;
			}
		}
		switch (sub) {
			case "start" -> sendInfo(player, EventMetaService.forceStart(mapId));
			case "boss" -> sendInfo(player, EventMetaService.forceBoss(mapId));
			case "stop" -> sendInfo(player, EventMetaService.forceStop(mapId));
			default -> sendInfo(player);
		}
	}
}
