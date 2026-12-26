package consolecommands;

import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.templates.TitleTemplate;
import com.aionemu.gameserver.network.aion.serverpackets.SM_SYSTEM_MESSAGE;
import com.aionemu.gameserver.utils.PacketSendUtility;
import com.aionemu.gameserver.utils.chathandlers.ConsoleCommand;

/**
 * @author ginho1
 */
public class Givetitle extends ConsoleCommand {

	public Givetitle() {
		super("givetitle", "Give a player title.",
			"<title ID> - Add the specified title.");
	}

	@Override
	public void execute(Player admin, String... params) {
		if (params.length < 1) {
			sendInfo(admin);
			return;
		}

		final Player player = admin.getTarget() instanceof Player target ? target : admin;

		int titleId;
		try {
			titleId = Integer.parseInt(params[0]);
		} catch (NumberFormatException e) {
			PacketSendUtility.sendMessage(admin, "Invalid title ID: " + params[0]);
			return;
		}
		TitleTemplate titleTemplate = DataManager.TITLE_DATA.getTitleTemplate(titleId);
		if (titleTemplate == null) {
			PacketSendUtility.sendMessage(admin, "Invalid title ID: " + titleId);
			return;
		}
		if (player.getTitleList().contains(titleId)) {
			PacketSendUtility.sendPacket(player, SM_SYSTEM_MESSAGE.STR_TOOLTIP_LEARNED_TITLE());
			return;
		}
		if (player.getTitleList().addTitle(titleId, false, 0))
			PacketSendUtility.sendMessage(admin, "Added title \"" + titleTemplate.getL10n() + "\" (" + titleId + ") to " + player.getCommonData().getName());
	}
}
