package com.aionemu.gameserver.network.aion.serverpackets;

import java.util.ArrayList;
import java.util.List;

import com.aionemu.gameserver.model.account.Account;
import com.aionemu.gameserver.model.account.PlayerAccountData;
import com.aionemu.gameserver.network.aion.AionConnection;
import com.aionemu.gameserver.network.aion.AionServerPacket;

/**
 * Character Select weapon/shield +X aura table carried on the existing web-session opcode
 * (AFW1 version 3), keeping {@link SM_CHARACTER_LIST} byte-identical to retail 4.8.
 * Layout: {@code 0xAF, 'A', 'F', 'W', '1', 3, count:u8, count * [playerObjId:u32,
 * mainSkinId:u32, mainEnchantParam:u16, offSkinId:u32, offEnchantParam:u16]}, zero-padded to
 * at least 29 bytes to satisfy the native icon bridge minimum header span.
 */
public final class SM_WEB_CHAR_WEAPON_FX extends AionServerPacket {

	public static final int MAX_ENTRIES = 64;
	private static final int MIN_BODY_SIZE = 29;
	private static final int HEADER_SIZE = 7;
	private static final int ENTRY_SIZE = 16;

	private record Entry(int playerObjId, int mainSkinId, int mainEnchantParam, int offSkinId, int offEnchantParam) {}

	private final List<Entry> entries = new ArrayList<>();

	public SM_WEB_CHAR_WEAPON_FX(Account account) {
		super(SM_SECURITY_TOKEN.class);
		if (account == null)
			return;
		for (PlayerAccountData data : account.getPlayerAccDataList()) {
			if (entries.size() >= MAX_ENTRIES)
				break;
			PlayerAccountData.CharWeaponFx fx = data.getCharWeaponFx();
			if (fx == null || (fx.mainSkinId() == 0 && fx.offSkinId() == 0))
				continue;
			entries.add(new Entry(data.getPlayerCommonData().getPlayerObjId(), fx.mainSkinId(), fx.mainEnchantParam(), fx.offSkinId(), fx.offEnchantParam()));
		}
	}

	@Override
	protected void writeImpl(AionConnection con) {
		writeC(0xAF);
		writeB(new byte[] { 'A', 'F', 'W', '1' });
		writeC(3);
		writeC(entries.size());
		for (Entry e : entries) {
			writeD(e.playerObjId());
			writeD(e.mainSkinId());
			writeH(e.mainEnchantParam());
			writeD(e.offSkinId());
			writeH(e.offEnchantParam());
		}
		int written = HEADER_SIZE + entries.size() * ENTRY_SIZE;
		if (written < MIN_BODY_SIZE)
			writeB(new byte[MIN_BODY_SIZE - written]);
	}
}
