package com.aionemu.gameserver.network.aion.clientpackets;

import java.util.Set;

import com.aionemu.gameserver.dao.PlayerAppearanceDAO;
import com.aionemu.gameserver.model.Race;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.network.aion.AionClientPacket;
import com.aionemu.gameserver.network.aion.AionConnection.State;
import com.aionemu.gameserver.network.aion.serverpackets.SM_CUSTOM_SETTINGS;
import com.aionemu.gameserver.utils.PacketSendUtility;

/**
 * @author Sweetkr
 */
public class CM_CUSTOM_SETTINGS extends AionClientPacket {

	/** Bit 4 (0x10): desired hide-mane state when {@link #MANE_ONLY_UPDATE} is set. */
	public static final int HIDE_ASMODIAN_MANE = 0x10;
	/** Bit 6 (0x40): update only Asmodian back mane visibility without touching display/deny settings. */
	public static final int MANE_ONLY_UPDATE = 0x40;
	private static final int RESERVED_MANE_MASK = 0x70;

	private int display;
	private int deny;

	public CM_CUSTOM_SETTINGS(int opcode, Set<State> validStates) {
		super(opcode, validStates);
	}

	@Override
	protected void readImpl() {
		display = readUH(); // see SM_CUSTOM_SETTINGS.HIDE_* variables
		/**
		 * 1 : view detail player 2 : trade 4 : party/force 8 : legion 16 : friend 32 : dual(pvp)
		 */
		deny = readUH();
	}

	@Override
	protected void runImpl() {
		Player activePlayer = getConnection().getActivePlayer();
		if ((display & MANE_ONLY_UPDATE) != 0) {
			if (activePlayer.getRace() == Race.ASMODIANS) {
				boolean wantHide = (display & HIDE_ASMODIAN_MANE) != 0;
				if (activePlayer.getPlayerAppearance().isHideMane() != wantHide) {
					activePlayer.getPlayerAppearance().setHideMane(wantHide);
					PlayerAppearanceDAO.store(activePlayer);
					activePlayer.getController().onChangedPlayerAttributes();
				}
			}
			return;
		}
		activePlayer.getPlayerSettings().setDisplay(display & ~RESERVED_MANE_MASK);
		activePlayer.getPlayerSettings().setDeny(deny);

		PacketSendUtility.broadcastPacket(activePlayer, new SM_CUSTOM_SETTINGS(activePlayer), true);
	}
}
