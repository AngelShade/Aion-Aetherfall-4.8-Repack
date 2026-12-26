package com.aionemu.gameserver.network.aion.clientpackets;

import java.util.Set;

import com.aionemu.gameserver.dao.PlayerPunishmentsDAO;
import com.aionemu.gameserver.model.DialogAction;
import com.aionemu.gameserver.model.account.PlayerAccountData;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.VisibleObject;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.gameobjects.player.PlayerCommonData;
import com.aionemu.gameserver.network.aion.AionClientPacket;
import com.aionemu.gameserver.network.aion.AionConnection;
import com.aionemu.gameserver.network.aion.AionConnection.State;
import com.aionemu.gameserver.network.aion.serverpackets.SM_QUIT_RESPONSE;
import com.aionemu.gameserver.services.DialogService;
import com.aionemu.gameserver.services.player.PlayerLeaveWorldService;
import com.aionemu.gameserver.utils.PositionUtil;
import com.aionemu.gameserver.utils.audit.AuditLogger;

/**
 * @author -Nemesiss-, Neon
 */
public class CM_QUIT extends AionClientPacket {

	/**
	 * if true, player wants to go to the character selection or plastic surgery screen.
	 */
	private boolean stayConnected;

	public CM_QUIT(int opcode, Set<State> validStates) {
		super(opcode, validStates);
	}

	@Override
	protected void readImpl() {
		stayConnected = readC() == 1;
	}

	@Override
	protected void runImpl() {
		AionConnection con = getConnection();
		Player player = con.getActivePlayer();
		boolean charEditScreen = false;

		if (player != null) {
			PlayerCommonData pcd = player.getCommonData();
			charEditScreen = pcd.isInEditMode();
			if (charEditScreen) {
				int editNpcObjId = pcd.getEditModeNpcObjectId();
				int editAction = pcd.getEditModeDialogAction();
				boolean validAction = editAction == DialogAction.EDIT_CHARACTER_ALL || editAction == DialogAction.EDIT_CHARACTER_GENDER;
				VisibleObject obj = validAction && editNpcObjId != 0 ? player.getKnownList().getObject(editNpcObjId) : null;
				if (!(obj instanceof Npc npc) || !npc.isSpawned() || npc.isDead() || !player.getKnownList().sees(npc)
					|| npc.getWorldId() != player.getWorldId() || npc.getInstanceId() != player.getInstanceId()
					|| !npc.getObjectTemplate().supportsAction(editAction) || !DialogService.isInteractionAllowed(player, npc)
					|| !PositionUtil.isInTalkRange(player, npc)) {
					pcd.setInEditMode(false);
					AuditLogger.log(player, "tried to enter the plastic surgery screen without an eligible dialog npc within talk distance");
					return;
				}
			} else {
				// the delay between receiving CM_MAY_QUIT and CM_QUIT when there is zero latency involved is 11 seconds
				long countdownMillis = System.currentTimeMillis() - player.getQuitCountdownStartMillis();
				if (countdownMillis < 8_000 || countdownMillis > 20_000) {
					if (countdownMillis < 8_000)
						AuditLogger.log(player, "tried to quit the game without waiting the full 10 seconds after sending CM_MAY_QUIT");
					else
						AuditLogger.log(player, "tried to quit the game without sending CM_MAY_QUIT");
					sendPacket(SM_QUIT_RESPONSE.refused((int) Math.min(countdownMillis, Integer.MAX_VALUE)));
					return;
				}
			}
			long blockedMillis = player.getMillisUntilQuittingAllowed();
			if (blockedMillis > 0) {
				sendPacket(SM_QUIT_RESPONSE.refused((int) ((blockedMillis + 999) / 1000)));
				return;
			}
			if (stayConnected) { // update char selection info
				player.getAccountData().setVisibleItems(player.getEquipment().getEquippedForAppearance());
				for (PlayerAccountData plAccData : con.getAccount().getPlayerAccDataList())
					plAccData.setCharBanInfo(PlayerPunishmentsDAO.getCharBanInfo(plAccData.getPlayerCommonData().getPlayerObjId()));
			}
			PlayerLeaveWorldService.leaveWorldNow(player);
		}

		SM_QUIT_RESPONSE response = charEditScreen ? SM_QUIT_RESPONSE.quitToEditScreen() : SM_QUIT_RESPONSE.quit();
		if (stayConnected)
			sendPacket(response);
		else
			con.close(response);
	}
}
