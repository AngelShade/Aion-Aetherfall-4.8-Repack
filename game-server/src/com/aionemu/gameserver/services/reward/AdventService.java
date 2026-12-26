package com.aionemu.gameserver.services.reward;

import java.awt.Color;
import java.time.LocalDate;
import java.time.Month;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import com.aionemu.gameserver.configs.main.EventsConfig;
import com.aionemu.gameserver.dao.AdventDAO;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.templates.item.ItemTemplate;
import com.aionemu.gameserver.model.templates.rewards.RewardItem;
import com.aionemu.gameserver.network.aion.serverpackets.SM_SYSTEM_MESSAGE;
import com.aionemu.gameserver.services.HTMLService;
import com.aionemu.gameserver.services.item.ItemService;
import com.aionemu.gameserver.utils.ChatUtil;
import com.aionemu.gameserver.utils.PacketSendUtility;
import com.aionemu.gameserver.utils.idfactory.IDFactory;
import com.aionemu.gameserver.utils.time.ServerTime;

/**
 * @author Nathan, Estrayl, Neon, Sykra
 */
public class AdventService {

	private record AdventOffer(int playerObjId, LocalDate date) {
	}

	private enum RedeemResult {
		CLAIMED,
		ALREADY_CLAIMED,
		INVENTORY_FULL,
		UNAVAILABLE,
		DB_ERROR
	}

	private static final AdventService instance = new AdventService();
	private final Map<Integer, List<RewardItem>> rewards = new HashMap<>();
	private final Map<Integer, AdventOffer> activeOffersByMessageId = new ConcurrentHashMap<>();
	private final Map<Integer, Integer> activeMessageIdByPlayerId = new ConcurrentHashMap<>();
	private final Object claimLock = new Object();

	private AdventService() {
		addReward(1, 170190034, 1); // [Event] Solorius Cake
		addReward(2, 125040166, 1); // Solorius Hairpin/Top Hat
		addReward(3, 186000237, 1000); // Ancient Coin
		addReward(4, 188051879, 1); // Solorius Furniture Set Box
		addReward(5, 166100011, 600); // Greater Supplements (Mythic)
		addReward(6, 190020236, 1); // Mini Hyperion Egg (30 days)
		addReward(7, 188051297, 1); // 12 Solorius Inquin Form Candy (Elyos)
		addReward(7, 188051298, 1); // 12 Solorius Inquin Form Candy (Asmodians)
		addReward(8, 166020003, 10); // [Event] Omega Enchantment Stone
		addReward(9, 170390016, 1); // Solorius Garden Tree (Elyos)
		addReward(9, 170395016, 1); // Solorius Garden Tree (Asmodians)
		addReward(10, 160010201, 25); // [Event] Solorius Cookie
		addReward(11, 162001057, 5); // Tea of Repose - 100% Recovery
		addReward(12, 188050004, 5); // Red Solorius Stocking (Elyos)
		addReward(12, 188050007, 5); // Red Solorius Stocking (Asmodians)
		addReward(13, 110900665, 1); // Resplendent Jolly Coat
		addReward(14, 166030007, 5); // [Event] Tempering Solution
		addReward(15, 188054014, 5); // [Event] Lunahare Kisk Box
		addReward(16, 164002167, 25); // [Event] Drana Coffee
		addReward(17, 188051879, 1); // Solorius Furniture Set Box
		addReward(18, 188051299, 1); // 12 Solorius Tiger Form Candy (Elyos)
		addReward(18, 188051300, 1); // 12 Solorius Tiger Form Candy (Asmodians)
		addReward(19, 186000143, 250); // Kahrun's Symbol
		addReward(20, 162002018, 20); // [Event] Wormwood Dish
		addReward(21, 188050006, 5); // Green Solorius Stocking (Elyos)
		addReward(21, 188050009, 5); // Green Solorius Stocking (Asmodians)
		addReward(22, 166500005, 5); // [Event] Amplification Stone
		addReward(23, 160010201, 25); // [Event] Solorius Cookie
		addReward(24, 190020109, 1); // Solorinerk Egg
		addReward(24, 188053610, 5); // [Event] Level 70 Composite Manastone Bundle
		addReward(24, 166150019, 5); // Assured Greater Felicitous Socketing (Mythic)
	}

	private void addReward(int day, int itemId, long itemCount) {
		rewards.computeIfAbsent(day, _ -> new ArrayList<>()).add(new RewardItem(itemId, itemCount));
	}

	public void onLogin(Player player) {
		if (player == null || player.isPlayerBot() || player.getClientConnection() == null)
			return;
		if (!EventsConfig.ENABLE_ADVENT_CALENDAR)
			return;
		LocalDate today = ServerTime.now().toLocalDate();
		if (!isAdventSeason(today))
			return;
		List<RewardItem> todaysRewards = getRewardsForPlayer(player, today);
		if (todaysRewards.isEmpty() || !AdventDAO.canReceiveReward(player, today))
			return;
		sendAdventSurvey(player, today, todaysRewards);
		PacketSendUtility.sendMessage(player,
			"Your Solorius Advent Calendar gift for December " + today.getDayOfMonth()
				+ " is ready! Open the Survey icon to claim it on this character (or type .advent get).\n"
				+ ChatUtil.color("ATTENTION:", Color.PINK) + " Only one character per account can receive today's reward!");
	}

	public void onLogout(Player player) {
		if (player != null)
			clearActiveOffer(player.getObjectId());
	}

	public boolean isAdventSeason() {
		return isAdventSeason(ServerTime.now().toLocalDate());
	}

	public boolean isAdventSeason(LocalDate date) {
		return date.getMonth() == Month.DECEMBER && date.getDayOfMonth() <= 24;
	}

	public List<RewardItem> getRawRewardsForDay(int day) {
		return Collections.unmodifiableList(rewards.getOrDefault(day, List.of()));
	}

	private List<RewardItem> getRewardsForPlayer(Player player, LocalDate date) {
		if (!isAdventSeason(date))
			return List.of();
		List<RewardItem> todaysRewards = rewards.get(date.getDayOfMonth());
		if (todaysRewards == null || todaysRewards.isEmpty())
			return List.of();
		List<RewardItem> filtered = new ArrayList<>(todaysRewards.size());
		for (RewardItem item : todaysRewards) {
			ItemTemplate template = DataManager.ITEM_DATA.getItemTemplate(item.getId());
			if (template == null || template.getRace() == player.getOppositeRace())
				continue;
			filtered.add(item);
		}
		return filtered;
	}

	private void sendAdventSurvey(Player player, LocalDate date, List<RewardItem> items) {
		clearActiveOffer(player.getObjectId());
		int messageId = IDFactory.getInstance().nextId();
		activeOffersByMessageId.put(messageId, new AdventOffer(player.getObjectId(), date));
		Integer previousId = activeMessageIdByPlayerId.put(player.getObjectId(), messageId);
		if (previousId != null && previousId != messageId && activeOffersByMessageId.remove(previousId) != null)
			IDFactory.getInstance().releaseId(previousId);
		HTMLService.sendData(player, messageId, buildSurveyHtml(date, items));
	}

	private void clearActiveOffer(int playerObjId) {
		Integer messageId = activeMessageIdByPlayerId.remove(playerObjId);
		if (messageId != null && activeOffersByMessageId.remove(messageId) != null)
			IDFactory.getInstance().releaseId(messageId);
	}

	public static String buildSurveyHtml(LocalDate date, List<RewardItem> items) {
		int day = date.getDayOfMonth();
		StringBuilder rewardItems = new StringBuilder();
		rewardItems.append("<reward_items multi_count='").append(items.size()).append("'>\n");
		for (RewardItem item : items) {
			rewardItems.append("<item_id count='").append(item.getCount()).append("'>").append(item.getId()).append("</item_id>\n");
		}
		rewardItems.append("</reward_items>");
		return """
			<poll>
				<poll_introduction><![CDATA[<font color="4CB1E5"> Solorius Advent Calendar </font>]]></poll_introduction>
				<poll_title><![CDATA[<font color="000000"> </font>]]></poll_title>
				<start_date></start_date>
				<end_date></end_date>
				<servers></servers>
				<order_num></order_num>
				<race></race>
				<main_class></main_class>
				<world_id></world_id>
				<reward_info><![CDATA[]]></reward_info>
				%s
				<level></level>
				<ap></ap>
				<have_item></have_item>
				<quest></quest>
				<legion></legion>
				<questions><question>
				<title><![CDATA[<BR>Solorius Advent Calendar - December %d<br><br>Select the option below and click Confirm to claim today's gift on this character.<br><br><font color="FF88BB">Attention: Only one character per account can receive today's reward.</font><br><br>]]></title>
				<select>
				<input type="radio">Claim today's Solorius Advent gift on this character</input>
				</select>
				</question></questions>
				<concluding_remarks><![CDATA[<br><br>]]></concluding_remarks>
			</poll>""".formatted(rewardItems, day);
	}

	public boolean redeemSurveyReward(Player player, int messageId) {
		AdventOffer offer = activeOffersByMessageId.get(messageId);
		if (offer == null)
			return false;
		if (player == null || offer.playerObjId() != player.getObjectId())
			return true;
		if (!activeOffersByMessageId.remove(messageId, offer))
			return true;
		activeMessageIdByPlayerId.remove(player.getObjectId(), messageId);
		IDFactory.getInstance().releaseId(messageId);

		if (!EventsConfig.ENABLE_ADVENT_CALENDAR)
			return true;

		LocalDate today = ServerTime.now().toLocalDate();
		if (!offer.date().equals(today)) {
			if (isAdventSeason(today) && AdventDAO.canReceiveReward(player, today)) {
				List<RewardItem> todaysRewards = getRewardsForPlayer(player, today);
				if (!todaysRewards.isEmpty()) {
					PacketSendUtility.sendMessage(player,
						"The Solorius Advent Calendar rolled over to December " + today.getDayOfMonth() + ". Your updated gift is ready in the Survey window.");
					sendAdventSurvey(player, today, todaysRewards);
					return true;
				}
			}
			PacketSendUtility.sendMessage(player, "That Solorius Advent Calendar gift has expired.");
			return true;
		}

		RedeemResult result = redeemInternal(player, today);
		if (result == RedeemResult.INVENTORY_FULL) {
			List<RewardItem> todaysRewards = getRewardsForPlayer(player, today);
			if (!todaysRewards.isEmpty())
				sendAdventSurvey(player, today, todaysRewards);
		}
		return true;
	}

	public void redeemReward(Player player) {
		if (!EventsConfig.ENABLE_ADVENT_CALENDAR) {
			PacketSendUtility.sendMessage(player, "The advent calendar is currently disabled.");
			return;
		}
		RedeemResult result = redeemInternal(player, ServerTime.now().toLocalDate());
		if (result == RedeemResult.CLAIMED || result == RedeemResult.ALREADY_CLAIMED || result == RedeemResult.UNAVAILABLE)
			clearActiveOffer(player.getObjectId());
	}

	private RedeemResult redeemInternal(Player player, LocalDate today) {
		List<RewardItem> todaysRewards = getRewardsForPlayer(player, today);

		if (!isAdventSeason(today) || todaysRewards.isEmpty()) {
			PacketSendUtility.sendMessage(player, "There is no advent calendar door for today.");
			return RedeemResult.UNAVAILABLE;
		}

		if (!AdventDAO.canReceiveReward(player, today)) {
			PacketSendUtility.sendMessage(player, "You have already opened today's advent calendar door on this account.");
			return RedeemResult.ALREADY_CLAIMED;
		}

		long regularCubeItems = todaysRewards.stream()
			.map(r -> DataManager.ITEM_DATA.getItemTemplate(r.getId()))
			.filter(Objects::nonNull)
			.filter(r -> r.getExtraInventoryId() <= 0)
			.count();
		if (player.getInventory().getFreeSlots() < regularCubeItems) {
			PacketSendUtility.sendPacket(player, SM_SYSTEM_MESSAGE.STR_MSG_FULL_INVENTORY());
			PacketSendUtility.sendMessage(player, "You don't have enough free slots in your inventory.");
			return RedeemResult.INVENTORY_FULL;
		}

		synchronized (claimLock) {
			if (!AdventDAO.canReceiveReward(player, today)) {
				PacketSendUtility.sendMessage(player, "You have already opened today's advent calendar door on this account.");
				return RedeemResult.ALREADY_CLAIMED;
			}
			if (!AdventDAO.storeLastReceivedDay(player, today)) {
				PacketSendUtility.sendMessage(player, "Sorry. Some shugo broke our database, please report this in our bugtracker :(");
				return RedeemResult.DB_ERROR;
			}
		}

		for (RewardItem item : todaysRewards) {
			ItemService.addItem(player, item.getId(), item.getCount(), true);
		}
		return RedeemResult.CLAIMED;
	}

	public void showTodaysReward(Player player) {
		LocalDate today = ServerTime.now().toLocalDate();
		List<RewardItem> todaysRewards = getRewardsForPlayer(player, today);
		if (todaysRewards.isEmpty()) {
			PacketSendUtility.sendMessage(player, "There is no advent calendar door for today.");
			return;
		}

		StringBuilder sb = new StringBuilder("Today's advent calendar reward(s):\n");
		for (int i = 0; i < todaysRewards.size(); i++) {
			if (i > 0)
				sb.append(", ");
			sb.append(ChatUtil.item(todaysRewards.get(i).getId()));
		}
		PacketSendUtility.sendMessage(player, sb.toString());
		if (EventsConfig.ENABLE_ADVENT_CALENDAR && !player.isPlayerBot() && player.getClientConnection() != null
			&& AdventDAO.canReceiveReward(player, today)) {
			sendAdventSurvey(player, today, todaysRewards);
		}
	}

	public static AdventService getInstance() {
		return instance;
	}
}
