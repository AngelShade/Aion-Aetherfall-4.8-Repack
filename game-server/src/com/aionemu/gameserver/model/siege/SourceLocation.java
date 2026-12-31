package com.aionemu.gameserver.model.siege;

import com.aionemu.gameserver.model.templates.siegelocation.SiegeLocationTemplate;
import com.aionemu.gameserver.network.aion.serverpackets.SM_MOVE;
import com.aionemu.gameserver.utils.PacketSendUtility;
import com.aionemu.gameserver.world.World;
import com.aionemu.gameserver.world.WorldPosition;

/**
 * Tiamaranta elemental source siege location (4011, 4021, 4031, 4041).
 *
 * @author Source
 */
public class SourceLocation extends SiegeLocation {

	public SourceLocation(SiegeLocationTemplate template) {
		super(template);
	}

	public WorldPosition getEntryPosition() {
		WorldPosition pos = new WorldPosition(getWorldId());
		switch (getLocationId()) {
			case 4011 -> pos.setXYZH(332.14316f, 854.36053f, 313.98f, (byte) 77);
			case 4021 -> pos.setXYZH(2353.9065f, 378.1945f, 237.8031f, (byte) 113);
			case 4031 -> pos.setXYZH(879.23627f, 2712.4644f, 254.25073f, (byte) 85);
			case 4041 -> pos.setXYZH(2901.2354f, 2365.0383f, 339.1469f, (byte) 39);
		}
		return pos;
	}

	@Override
	public void clearLocation() {
		forEachPlayer(player -> {
			WorldPosition pos = getEntryPosition();
			World.getInstance().updatePosition(player, pos.getX(), pos.getY(), pos.getZ(), player.getHeading());
			PacketSendUtility.broadcastPacketAndReceive(player, new SM_MOVE(player));
		});
	}
}
