package playercommands;

import com.aionemu.gameserver.dao.PlayerAppearanceDAO;
import com.aionemu.gameserver.model.Race;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.utils.chathandlers.PlayerCommand;

/** Optional chat shortcut to toggle Asmodian back mane & tail visibility (synced with Game Options, Wardrobe, and Creator). */
public class Mane extends PlayerCommand {

	public Mane() {
		super("mane", "Show or hide your Asmodian back mane and tail.", "[on | off | show | hide]");
	}

	@Override
	public void execute(Player player, String... params) {
		if (player.getRace() != Race.ASMODIANS) {
			sendInfo(player, "Back mane customization is only available for Asmodians.");
			return;
		}
		boolean currentHidden = player.getPlayerAppearance().isHideMane();
		boolean nextHidden;
		if (params.length == 0) {
			nextHidden = !currentHidden;
		} else if (params.length == 1) {
			String arg = params[0].toLowerCase();
			switch (arg) {
				case "off", "hide", "0" -> nextHidden = true;
				case "on", "show", "1" -> nextHidden = false;
				default -> {
					sendInfo(player);
					return;
				}
			}
		} else {
			sendInfo(player);
			return;
		}
		if (nextHidden == currentHidden) {
			sendInfo(player, nextHidden ? "Back mane is already hidden." : "Back mane is already shown.");
			return;
		}
		player.getPlayerAppearance().setHideMane(nextHidden);
		PlayerAppearanceDAO.store(player);
		player.getController().onChangedPlayerAttributes();
		sendInfo(player, nextHidden ? "Back mane hidden." : "Back mane shown.");
	}
}
