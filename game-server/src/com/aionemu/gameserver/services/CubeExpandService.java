package com.aionemu.gameserver.services;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.aionemu.gameserver.configs.main.CustomConfig;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.gameobjects.player.RequestResponseHandler;
import com.aionemu.gameserver.model.items.storage.StorageType;
import com.aionemu.gameserver.model.templates.StorageExpansionTemplate;
import com.aionemu.gameserver.network.aion.serverpackets.SM_CUBE_UPDATE;
import com.aionemu.gameserver.network.aion.serverpackets.SM_QUESTION_WINDOW;
import com.aionemu.gameserver.network.aion.serverpackets.SM_SYSTEM_MESSAGE;
import com.aionemu.gameserver.services.item.ItemPacketService.ItemUpdateType;
import com.aionemu.gameserver.utils.PacketSendUtility;

/**
 * @author ATracer, Simple, Luzien
 */
public class CubeExpandService {

	private static final Logger log = LoggerFactory.getLogger(CubeExpandService.class);

	/**
	 * Shows Question window and expands on positive response
	 */
	public static void expandCube(Player player, Npc npc) {
		StorageExpansionTemplate template = DataManager.CUBEEXPANDER_DATA.getCubeExpansionTemplate(npc.getNpcId());
		if (template == null) {
			log.warn("Cube expansion template could not be found for {}", npc);
			return;
		}

		if (!canExpand(player))
			return;
		int newNpcExpansions = player.getNpcExpands() + 1;
		int minExpansionLevel = template.getMinExpansionLevel();
		if (newNpcExpansions < minExpansionLevel) {
			PacketSendUtility.sendPacket(player, SM_SYSTEM_MESSAGE.STR_EXTEND_INVENTORY_CANT_EXTEND_DUE_TO_MINIMUM_EXTEND_LEVEL_BY_THIS_NPC(npc.getObjectTemplate().getL10n(), minExpansionLevel - 1));
			return;
		}
		int templateMax = template.getMaxExpansionLevel();
		int effectiveNpcLimit = CustomConfig.getEffectiveNpcExpandLimit();
		boolean allowContinuation = templateMax >= 4 && effectiveNpcLimit > CustomConfig.NPC_CUBE_EXPANDS_SIZE_LIMIT;
		int maxExpansionLevel = allowContinuation ? effectiveNpcLimit : Math.min(templateMax, effectiveNpcLimit);
		Integer price = template.getPrice(newNpcExpansions);
		if (price == null && allowContinuation && newNpcExpansions <= maxExpansionLevel && newNpcExpansions > templateMax)
			price = getContinuationPrice();
		if (price == null || newNpcExpansions > maxExpansionLevel) {
			PacketSendUtility.sendPacket(player, SM_SYSTEM_MESSAGE.STR_EXTEND_INVENTORY_CANT_EXTEND_MORE_DUE_TO_MAXIMUM_EXTEND_LEVEL_BY_THIS_NPC(npc.getObjectTemplate().getL10n(), maxExpansionLevel));
			return;
		}
		final int finalPrice = price;
		final int finalMaxExpansionLevel = maxExpansionLevel;
		RequestResponseHandler<Npc> responseHandler = new RequestResponseHandler<>(npc) {

			@Override
			public void acceptRequest(Npc requester, Player responder) {
				if (!canExpand(responder))
					return;
				if (responder.getNpcExpands() + 1 > finalMaxExpansionLevel) {
					PacketSendUtility.sendPacket(responder, SM_SYSTEM_MESSAGE.STR_EXTEND_INVENTORY_CANT_EXTEND_MORE_DUE_TO_MAXIMUM_EXTEND_LEVEL_BY_THIS_NPC(requester.getObjectTemplate().getL10n(), finalMaxExpansionLevel));
					return;
				}
				if (responder.getInventory().tryDecreaseKinah(finalPrice, ItemUpdateType.DEC_KINAH_CUBE))
					npcExpand(responder);
				else
					PacketSendUtility.sendPacket(responder, SM_SYSTEM_MESSAGE.STR_WAREHOUSE_EXPAND_NOT_ENOUGH_MONEY()); // warehouse and cube use the same msg..
			}
		};
		boolean result = player.getResponseRequester().putRequest(SM_QUESTION_WINDOW.STR_WAREHOUSE_EXPAND_WARNING, responseHandler);
		if (result) {
			PacketSendUtility.sendPacket(player, new SM_QUESTION_WINDOW(SM_QUESTION_WINDOW.STR_WAREHOUSE_EXPAND_WARNING, 0, 0, String.valueOf(finalPrice)));
		}
	}

	/**
	 * Expands the cubes
	 *
	 * @param player
	 * @param type
	 *          1 - npc // 2 - item // 3 - quest
	 */
	private static void expand(Player player, int type) {
		if (!canExpand(player))
			return;
		PacketSendUtility.sendPacket(player, SM_SYSTEM_MESSAGE.STR_EXTEND_INVENTORY_SIZE_EXTENDED(9));
		switch (type) {
			case 1: // npc
				player.getCommonData().setNpcExpands(player.getNpcExpands() + 1);
				break;
			case 2: // item
				player.getCommonData().setItemExpands(player.getItemExpands() + 1);
				break;
			case 3: // quest
				player.getCommonData().setQuestExpands(player.getQuestExpands() + 1);
				break;
		}
		player.setCubeLimit();
		PacketSendUtility.sendPacket(player, SM_CUBE_UPDATE.cubeSize(StorageType.CUBE, player));
	}

	public static void questExpand(Player player) {
		expand(player, 3);
	}

	public static void itemExpand(Player player) {
		expand(player, 2);
	}

	public static void npcExpand(Player player) {
		expand(player, 1);
	}

	public static boolean canExpandByTicket(Player player, int ticketLevel) {
		if (!canExpand(player))
			return false;
		if (player.getItemExpands() >= ticketLevel) {
			PacketSendUtility.sendPacket(player, SM_SYSTEM_MESSAGE.STR_EXTEND_INVENTORY_CANT_EXTEND_MORE());
			return false;
		}
		return true;
	}

	private static int getContinuationPrice() {
		StorageExpansionTemplate tier5 = DataManager.CUBEEXPANDER_DATA.getCubeExpansionTemplate(279022);
		Integer price = tier5 != null ? tier5.getPrice(5) : null;
		return price != null ? price : 360000;
	}

	public static boolean canExpand(Player player) {
		int newExpansions = player.getNpcExpands() + player.getQuestExpands() + player.getItemExpands() + 1;
		if (newExpansions <= 0)
			return false;
		int expansionLimit = CustomConfig.getEffectiveCubeMaxExpansionsFromBase();
		if (newExpansions > expansionLimit) {
			PacketSendUtility.sendPacket(player, SM_SYSTEM_MESSAGE.STR_EXTEND_INVENTORY_CANT_EXTEND_MORE());
			return false;
		}
		return true;
	}
}
