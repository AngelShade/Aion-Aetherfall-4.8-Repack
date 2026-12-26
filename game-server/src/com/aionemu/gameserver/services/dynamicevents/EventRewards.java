package com.aionemu.gameserver.services.dynamicevents;

import java.sql.SQLException;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.aionemu.commons.database.DatabaseFactory;
import com.aionemu.gameserver.configs.main.DynamicEventConfig;
import com.aionemu.gameserver.dao.DynamicEventDAO;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.model.ChatType;
import com.aionemu.gameserver.model.Race;
import com.aionemu.gameserver.model.gameobjects.LetterType;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.gameobjects.player.Rates;
import com.aionemu.gameserver.model.templates.item.ItemQuality;
import com.aionemu.gameserver.model.templates.item.ItemTemplate;
import com.aionemu.gameserver.network.aion.serverpackets.SM_MESSAGE;
import com.aionemu.gameserver.services.item.ItemService;
import com.aionemu.gameserver.services.mail.SystemMailService;
import com.aionemu.gameserver.utils.PacketSendUtility;
import com.aionemu.gameserver.utils.ThreadPoolManager;

/**
 * Event rewards as Guild Wars 2 pays them: every finished part pays XP, Kinah and Warden's Marks by contribution tier
 * (Gold 100%, Silver 85%, Bronze 75%); a failed part pays half; players ten or more levels from the event earn nothing.
 * A defeated leader leaves a World Event Chest (daily chest per character + Raider's Satchel + named drop chance, plus
 * a daily bonus chest per account). Bots only count toward the shares.
 */
final class EventRewards {

	private static final Logger log = LoggerFactory.getLogger(EventRewards.class);

	/** Phase 2 custom reward items (item_templates.xml & client-mods/dynamic-events-loot/catalog.json). */
	public static final int WARDENS_MARK = 186099001;
	public static final int RAIDERS_SATCHEL = 188099001;

	enum Tier {
		GOLD, SILVER, BRONZE, NONE;

		String label() {
			return name().charAt(0) + name().substring(1).toLowerCase();
		}
	}

	/** Share of the top contributor: Gold from goldPercent, Silver from silverPercent, Bronze above zero. */
	static Tier tier(double points, double top, int goldPercent, int silverPercent) {
		if (points <= 0 || top <= 0)
			return Tier.NONE;
		double share = points * 100 / top;
		return share >= goldPercent ? Tier.GOLD : share >= silverPercent ? Tier.SILVER : Tier.BRONZE;
	}

	/** Percent of the Gold reward a tier pays. */
	static int tierPercent(Tier tier, int silverPercent, int bronzePercent) {
		return switch (tier) {
			case GOLD -> 100;
			case SILVER -> Math.clamp(silverPercent, 0, 100);
			case BRONZE -> Math.clamp(bronzePercent, 0, 100);
			case NONE -> 0;
		};
	}

	/** Exact level band check (+/- gap). */
	static boolean eligible(int playerLevel, int eventLevel, int gap) {
		return Math.abs(playerLevel - eventLevel) < Math.max(1, gap);
	}

	/**
	 * Active event defenders at or above the event's level band always qualify for stage rewards and World Event Chests;
	 * only characters severely below the event's level (eventLevel - playerLevel >= gap) are refused.
	 */
	static boolean chestEligible(int playerLevel, int eventLevel, int gap, boolean metaBoss) {
		return eventLevel - playerLevel < Math.max(1, gap);
	}

	/** At or below the event's level the reward follows the event's level; above it, the player's own. */
	static int rewardLevel(int playerLevel, int eventLevel) {
		return Math.max(playerLevel, eventLevel);
	}

	/** permille of a level's XP, by tier, halved (failedPercent) for a failed part. */
	static long xp(long levelNeed, int permille, int tierPercent, boolean success, int failedPercent) {
		return Math.max(0, levelNeed) * Math.max(0, permille) / 1000 * tierPercent / 100 * (success ? 100 : Math.clamp(failedPercent, 0, 100)) / 100;
	}

	static long kinah(int level, int perLevel, int tierPercent, boolean success, int failedPercent) {
		return (long) Math.max(1, level) * Math.max(0, perLevel) * tierPercent / 100 * (success ? 100 : Math.clamp(failedPercent, 0, 100)) / 100;
	}

	/** Warden's Marks by tier, halved (failedPercent) for a failed part; at least 1 when base and tier are positive. */
	static int marks(int base, int tierPercent, boolean success, int failedPercent) {
		if (base <= 0 || tierPercent <= 0)
			return 0;
		long value = (long) base * Math.clamp(tierPercent, 0, 100) / 100 * (success ? 100 : Math.clamp(failedPercent, 0, 100)) / 100;
		return (int) Math.max(1, value);
	}

	static boolean namedDropHit(int chancePercent, int rollZeroTo99) {
		int chance = Math.clamp(chancePercent, 0, 100);
		return chance > 0 && Math.floorMod(rollZeroTo99, 100) < chance;
	}

	/** The XP between this level and the next; 0 at the last level. */
	static long levelXp(int level) {
		var table = DataManager.PLAYER_EXPERIENCE_TABLE;
		if (level >= table.getMaxLevel())
			return 0;
		return table.getStartExpForLevel(level + 1) - table.getStartExpForLevel(level);
	}

	/** One finished part (won or lost), at the event's level. */
	static void stage(Player player, String title, Tier tier, boolean success, int eventLevel) {
		if (tier == Tier.NONE)
			return;
		if (!chestEligible(player.getLevel(), eventLevel, DynamicEventConfig.REWARD_LEVEL_GAP, false)) {
			PacketSendUtility.sendMessage(player, "[Event] " + title + ": you are too far below the event's level " + eventLevel + " for a reward.");
			return;
		}
		int percent = tierPercent(tier, DynamicEventConfig.SILVER_REWARD, DynamicEventConfig.BRONZE_REWARD);
		int level = rewardLevel(player.getLevel(), eventLevel);
		long xp = player.getLevel() >= DataManager.PLAYER_EXPERIENCE_TABLE.getMaxLevel() ? 0
			: xp(levelXp(level), DynamicEventConfig.STAGE_XP_PERMILLE, percent, success, DynamicEventConfig.FAILED_REWARD);
		long kinah = kinah(level, DynamicEventConfig.KINAH_PER_LEVEL, percent, success, DynamicEventConfig.FAILED_REWARD);
		int marks = marks(DynamicEventConfig.STAGE_MARKS, percent, success, DynamicEventConfig.FAILED_REWARD);
		if (xp > 0)
			player.getCommonData().addExp(xp, Rates.XP_QUEST, title);
		if (kinah > 0)
			player.getInventory().increaseKinah(kinah);
		if (marks > 0)
			give(player, WARDENS_MARK, marks, title);
		String summary = title + (success ? " complete" : " failed") + " (" + tier.label() + "): "
			+ (xp > 0 ? xp + " XP, " : "") + kinah + " Kinah" + (marks > 0 ? ", " + marks + " Warden's Mark" + (marks == 1 ? "" : "s") : "") + ".";
		PacketSendUtility.sendPacket(player, new SM_MESSAGE(0, null, summary, ChatType.BRIGHT_YELLOW_CENTER));
		PacketSendUtility.sendMessage(player, "[Event] " + summary);
	}

	/** Rolls of the leader's native drop for the bonus chest's guaranteed gear (Guild Wars 2: a rare piece once a day). */
	static final int GEAR_ROLLS = 40;

	/** Bonus-chest gear: equipment of Superior grade or better that this player's race may wear. */
	static boolean rareGear(ItemTemplate t, Race race) {
		return t != null && (t.isArmor() || t.isWeapon()) && t.getItemQuality().getQualityId() >= ItemQuality.RARE.getQualityId()
			&& (t.getRace() == null || t.getRace() == Race.PC_ALL || t.getRace() == race);
	}

	/** True when the player already owns a limit-one (unique/lore) item in bag or warehouse and could not loot another copy. */
	static boolean alreadyOwnsUnique(Player player, ItemTemplate template) {
		if (player == null || template == null || !template.hasLimitOne())
			return false;
		int itemId = template.getTemplateId();
		if (player.getInventory() != null && player.getInventory().getFirstItemByItemId(itemId) != null)
			return true;
		var warehouse = player.getStorage(com.aionemu.gameserver.model.items.storage.StorageType.REGULAR_WAREHOUSE.getId());
		return warehouse != null && warehouse.getFirstItemByItemId(itemId) != null;
	}

	/** Deterministic idempotency key for chest ticket grants so re-opening the same ground chest never awards tickets twice. */
	static String chestTicketKey(int chestObjId, int playerId, String chainId, long fallbackStamp) {
		return chestObjId > 0
			? "dynamic-event-chest:" + chestObjId + ":" + playerId + ":" + chainId
			: "dynamic-event-chest:" + playerId + ":" + chainId + ":" + fallbackStamp;
	}

	/** The first such piece in up to GEAR_ROLLS personal rolls of the leader's native drop, or null. */
	static ItemTemplate rollGear(com.aionemu.gameserver.model.gameobjects.Npc leader, Player player) {
		try {
			for (int roll = 0; roll < GEAR_ROLLS; roll++)
				for (var item : com.aionemu.gameserver.services.drop.DropRegistrationService.getInstance().personalDrop(leader, player)) {
					ItemTemplate t = DataManager.ITEM_DATA.getItemTemplate(item.getDropTemplate().getItemId());
					if (rareGear(t, player.getRace()) && !alreadyOwnsUnique(player, t))
						return t;
				}
		} catch (RuntimeException e) {
			log.warn("Dynamic event bonus gear roll for {} fell back to tickets: {}", player.getObjectId(), e.toString());
		}
		return null;
	}

	/**
	 * Builds the individual loot items for one eligible defender opening a World Event Chest (839181) in its native loot
	 * window (SM_LOOT_ITEMLIST). Every item is bound strictly to this player's objectId (individual loot, never party/alliance
	 * shared), and Recruitment Tickets are credited asynchronously.
	 */
	static List<com.aionemu.gameserver.model.drop.DropItem> buildChestDrops(Player player, String chainId, String chainTitle, int namedDropId,
		com.aionemu.gameserver.model.gameobjects.Npc leader, Tier tier, int eventLevel, boolean metaBoss) {
		return buildChestDrops(player, chainId, chainTitle, namedDropId, leader, tier, eventLevel, metaBoss, 0);
	}

	static List<com.aionemu.gameserver.model.drop.DropItem> buildChestDrops(Player player, String chainId, String chainTitle, int namedDropId,
		com.aionemu.gameserver.model.gameobjects.Npc leader, Tier tier, int eventLevel, boolean metaBoss, int chestObjId) {
		if (player == null || tier == Tier.NONE)
			return List.of();
		int mult = metaBoss ? Math.max(1, DynamicEventConfig.META_CHEST_MULTIPLIER) : 1;
		int percent = tierPercent(tier, DynamicEventConfig.SILVER_REWARD, DynamicEventConfig.BRONZE_REWARD);
		int level = rewardLevel(player.getLevel(), eventLevel);
		var counts = new LinkedHashMap<Integer, Long>();

		long kinah = (long) Math.max(1, level) * Math.max(0, DynamicEventConfig.CHEST_KINAH_PER_LEVEL) * mult;
		if (kinah > 0)
			counts.put(com.aionemu.gameserver.model.items.ItemId.KINAH, kinah);
		int marks = marks(DynamicEventConfig.CHEST_MARKS, percent, true, 100) * mult;
		if (marks > 0 && DataManager.ITEM_DATA.getItemTemplate(WARDENS_MARK) != null)
			counts.merge(WARDENS_MARK, (long) marks, Long::sum);
		int satchels = Math.max(1, DynamicEventConfig.CHEST_SATCHELS) * mult;
		if (satchels > 0 && DataManager.ITEM_DATA.getItemTemplate(RAIDERS_SATCHEL) != null)
			counts.merge(RAIDERS_SATCHEL, (long) satchels, Long::sum);

		ItemTemplate named = namedDropId > 0 ? DataManager.ITEM_DATA.getItemTemplate(namedDropId) : null;
		if (alreadyOwnsUnique(player, named))
			named = null;
		int namedChance = metaBoss ? Math.min(100, Math.max(50, DynamicEventConfig.NAMED_DROP_CHANCE * 2)) : Math.max(35, DynamicEventConfig.NAMED_DROP_CHANCE);
		boolean gotNamed = false;
		if (named != null && namedDropHit(namedChance, ThreadLocalRandom.current().nextInt(100))) {
			counts.merge(named.getTemplateId(), 1L, Long::sum);
			gotNamed = true;
		}
		if (leader != null) {
			try {
				for (var drop : com.aionemu.gameserver.services.drop.DropRegistrationService.getInstance().personalDrop(leader, player)) {
					int itemId = drop.getDropTemplate().getItemId();
					ItemTemplate itemTpl = DataManager.ITEM_DATA.getItemTemplate(itemId);
					if (drop.getCount() > 0 && itemId != com.aionemu.gameserver.model.items.ItemId.KINAH
						&& itemTpl != null && !alreadyOwnsUnique(player, itemTpl))
						counts.merge(itemId, drop.getCount(), Long::sum);
				}
			} catch (RuntimeException e) {
				log.warn("Dynamic event chest personal drop roll for {} skipped: {}", player.getObjectId(), e.toString());
			}
			ItemTemplate gear = rollGear(leader, player);
			if (gear != null)
				counts.merge(gear.getTemplateId(), 1L, Long::sum);
			else if (named != null && !gotNamed)
				counts.merge(named.getTemplateId(), 1L, Long::sum);
		} else if (named != null && !gotNamed) {
			counts.merge(named.getTemplateId(), 1L, Long::sum);
		}

		var items = new ArrayList<com.aionemu.gameserver.model.drop.DropItem>();
		for (var entry : counts.entrySet()) {
			var di = new com.aionemu.gameserver.model.drop.DropItem(new com.aionemu.gameserver.model.drop.Drop(entry.getKey(), 1, 1, 100));
			di.setCount(entry.getValue());
			di.setPlayerObjId(player.getObjectId());
			di.setWinningPlayer(player);
			items.add(di);
		}

		if (player.getAccount() != null && player.getAccount().getId() > 0) {
			int account = player.getAccount().getId();
			int playerId = player.getObjectId();
			int baseTickets = Math.max(0, DynamicEventConfig.CHEST_TICKETS) * mult;
			String ticketKey = chestTicketKey(chestObjId, playerId, chainId, System.currentTimeMillis());
			String prefix = metaBoss ? "[World Boss] " : "[Event] ";
			ThreadPoolManager.getInstance().execute(() -> {
				LocalDate day = LocalDate.now();
				boolean bonus = false;
				try (var c = DatabaseFactory.getConnection()) {
					DynamicEventDAO.claimChest(c, playerId, chainId, day);
					bonus = DynamicEventDAO.claimBonus(c, account, day);
				} catch (SQLException e) {
					log.warn("Dynamic event chest bonus check for player {}: {}", playerId, e.toString());
				}
				if (baseTickets > 0)
					com.aionemu.gameserver.services.playerbot.PlayerBotTickets.award(account, ticketKey, baseTickets);
				int extra = bonus ? Math.max(0, DynamicEventConfig.BONUS_CHEST_TICKETS) : 0;
				if (extra > 0)
					com.aionemu.gameserver.services.playerbot.PlayerBotTickets.award(account, "dynamic-event-bonus:" + account + ":" + day, extra);
				int totalTickets = baseTickets + extra;
				if (totalTickets > 0 && player.isOnline())
					PacketSendUtility.sendMessage(player, prefix + chainTitle + " chest opened (" + tier.label() + " tier): +"
						+ totalTickets + " Recruitment Ticket" + (totalTickets == 1 ? "" : "s") + ". Loot your items from the chest window!");
			});
		}
		return items;
	}

	/** The defeated leader's chests: direct delivery fallback when ground chest is disabled or cannot spawn. Off the tick. */
	static void chest(Player player, String chainId, String chainTitle, int namedDropId, com.aionemu.gameserver.model.gameobjects.Npc leader, Tier tier, int eventLevel) {
		chest(player, chainId, chainTitle, namedDropId, leader, tier, eventLevel, false);
	}

	/** The defeated leader's (or Zone Meta World Boss's) chests: multiplied rewards and higher named drop odds for World Bosses. */
	static void chest(Player player, String chainId, String chainTitle, int namedDropId, com.aionemu.gameserver.model.gameobjects.Npc leader, Tier tier, int eventLevel, boolean metaBoss) {
		if (tier == Tier.NONE || player.getAccount() == null || player.getAccount().getId() <= 0)
			return;
		if (!chestEligible(player.getLevel(), eventLevel, DynamicEventConfig.REWARD_LEVEL_GAP, metaBoss)) {
			PacketSendUtility.sendMessage(player, metaBoss
				? "[World Boss] You are too far below " + chainTitle + "'s level (" + eventLevel + ") for this chest."
				: "[Event] You are too far below " + chainTitle + "'s level (" + eventLevel + ") for this chest.");
			return;
		}
		ThreadPoolManager.getInstance().execute(() -> {
			LocalDate day = LocalDate.now();
			int account = player.getAccount().getId();
			boolean bonus = false;
			try (var c = DatabaseFactory.getConnection()) {
				DynamicEventDAO.claimChest(c, player.getObjectId(), chainId, day);
				bonus = DynamicEventDAO.claimBonus(c, account, day);
			} catch (SQLException e) {
				log.warn("Dynamic event chest for player {} awaits storage: {}", player.getObjectId(), e.toString());
			}
			int mult = metaBoss ? Math.max(1, DynamicEventConfig.META_CHEST_MULTIPLIER) : 1;
			String prefix = metaBoss ? "[World Boss] " : "[Event] ";
			int percent = tierPercent(tier, DynamicEventConfig.SILVER_REWARD, DynamicEventConfig.BRONZE_REWARD);
			int level = rewardLevel(player.getLevel(), eventLevel);
			long kinah = (long) Math.max(1, level) * Math.max(0, DynamicEventConfig.CHEST_KINAH_PER_LEVEL) * mult;
			if (kinah > 0)
				player.getInventory().increaseKinah(kinah);
			int marks = marks(DynamicEventConfig.CHEST_MARKS, percent, true, 100) * mult;
			if (marks > 0)
				give(player, WARDENS_MARK, marks, chainTitle + " chest");
			int satchels = Math.max(0, DynamicEventConfig.CHEST_SATCHELS) * mult;
			if (satchels > 0)
				give(player, RAIDERS_SATCHEL, satchels, chainTitle + " chest");
			int tickets = Math.max(0, DynamicEventConfig.CHEST_TICKETS) * mult;
			if (tickets > 0)
				com.aionemu.gameserver.services.playerbot.PlayerBotTickets.award(account, "dynamic-event-chest:" + player.getObjectId() + ":" + chainId + ":" + System.currentTimeMillis(), tickets);
			var parts = new ArrayList<String>();
			if (kinah > 0)
				parts.add(kinah + " Kinah");
			if (marks > 0)
				parts.add(marks + " Warden's Mark" + (marks == 1 ? "" : "s"));
			if (satchels > 0)
				parts.add(satchels + " Raider's Satchel" + (satchels == 1 ? "" : "s"));
			if (tickets > 0)
				parts.add(tickets + " Recruitment Ticket" + (tickets == 1 ? "" : "s"));
			PacketSendUtility.sendMessage(player, prefix + chainTitle + " chest: " + String.join(", ", parts) + ".");

			ItemTemplate named = namedDropId > 0 ? DataManager.ITEM_DATA.getItemTemplate(namedDropId) : null;
			boolean gotNamed = false;
			int namedChance = metaBoss ? Math.min(100, DynamicEventConfig.NAMED_DROP_CHANCE * 2) : DynamicEventConfig.NAMED_DROP_CHANCE;
			if (named != null && namedDropHit(namedChance, ThreadLocalRandom.current().nextInt(100))) {
				give(player, named, chainTitle + " named drop");
				gotNamed = true;
				PacketSendUtility.sendMessage(player, prefix + "Named leader drop: " + named.getName() + "!");
			}
			if (!bonus)
				return;
			ItemTemplate item = leader != null ? rollGear(leader, player) : null;
			if (item == null && named != null && !gotNamed)
				item = named;
			if (item != null) {
				give(player, item, "Bonus chest");
				PacketSendUtility.sendMessage(player, prefix + "Bonus chest (once a day per account): " + item.getName() + ".");
			} else {
				int extra = Math.max(0, DynamicEventConfig.BONUS_CHEST_TICKETS);
				if (extra > 0)
					com.aionemu.gameserver.services.playerbot.PlayerBotTickets.award(account, "dynamic-event-bonus:" + account + ":" + day, extra);
				PacketSendUtility.sendMessage(player, prefix + "Bonus chest (once a day per account): " + extra + " Recruitment Ticket" + (extra == 1 ? "" : "s") + ".");
			}
		});
	}

	/** Completion bonus for won chains without a BOSS stage (e.g. Retake the Road): a Raider's Satchel and a named-drop chance. */
	static void chainBonus(Player player, EventChain chain, Tier tier, int eventLevel) {
		if (tier == Tier.NONE || !chestEligible(player.getLevel(), eventLevel, DynamicEventConfig.REWARD_LEVEL_GAP, false))
			return;
		int satchels = Math.max(0, DynamicEventConfig.CHEST_SATCHELS);
		if (satchels > 0) {
			give(player, RAIDERS_SATCHEL, satchels, chain.title);
			String spoils = chain.title + " victory spoils: " + satchels + " Raider's Satchel" + (satchels == 1 ? "" : "s") + ".";
			PacketSendUtility.sendPacket(player, new SM_MESSAGE(0, null, spoils, ChatType.BRIGHT_YELLOW_CENTER));
			PacketSendUtility.sendMessage(player, "[Event] " + spoils);
		}
		ItemTemplate named = chain.namedDrop > 0 ? DataManager.ITEM_DATA.getItemTemplate(chain.namedDrop) : null;
		if (named != null && namedDropHit(DynamicEventConfig.NAMED_DROP_CHANCE, ThreadLocalRandom.current().nextInt(100))) {
			give(player, named, chain.title + " named drop");
			String dropMsg = "Named event drop: " + named.getName() + "!";
			PacketSendUtility.sendPacket(player, new SM_MESSAGE(0, null, dropMsg, ChatType.BRIGHT_YELLOW_CENTER));
			PacketSendUtility.sendMessage(player, "[Event] " + dropMsg);
		}
	}

	/** Into the bag; what does not fit arrives by system mail. */
	static void give(Player player, ItemTemplate item, String title) {
		if (item != null)
			give(player, item.getTemplateId(), 1, title);
	}

	static void give(Player player, int itemId, long count, String title) {
		if (count <= 0 || DataManager.ITEM_DATA.getItemTemplate(itemId) == null)
			return;
		long left = ItemService.addItem(player, itemId, count);
		if (left > 0)
			SystemMailService.sendMail("World Event", player.getName(), title, "Your bag was full, so your reward came by mail.", itemId, left, 0,
				LetterType.NORMAL);
	}

	private EventRewards() {
	}
}
