package com.aionemu.gameserver.services.playerbot;

import java.text.NumberFormat;
import java.util.*;
import com.aionemu.gameserver.GameServer;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.model.Race;
import com.aionemu.gameserver.model.TaskId;
import com.aionemu.gameserver.model.gameobjects.Item;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.items.ItemMask;
import com.aionemu.gameserver.model.items.storage.Storage;
import com.aionemu.gameserver.model.templates.item.*;
import com.aionemu.gameserver.model.templates.item.actions.DecomposeAction;
import com.aionemu.gameserver.model.templates.item.actions.QuestStartAction;
import com.aionemu.gameserver.model.templates.item.enums.ItemGroup;
import com.aionemu.gameserver.services.ItemEligibility;
import com.aionemu.gameserver.services.item.BundleUseService;
import com.aionemu.gameserver.services.item.ItemPacketService.ItemDeleteType;
import com.aionemu.gameserver.services.item.ItemPacketService.ItemUpdateType;
import com.aionemu.gameserver.services.player.PlayerLimitService;
import com.aionemu.gameserver.services.trade.PricesService;
import com.aionemu.gameserver.services.playerbot.PlayerBotRules.Role;
import org.slf4j.LoggerFactory;

/** Companion bag cleanup: direct selling without nearby merchants, safe junk filtering, batch box opening and discarding. */
public final class PlayerBotBagCleanup {
	static final int BOX_FREE_SLOT_RESERVE = 2;
	static final int MAX_BOXES_PER_CLICK = 30;
	private static final Set<ItemGroup> EXCLUDED_GEAR_GROUPS = EnumSet.of(
		ItemGroup.WING, ItemGroup.PLUME, ItemGroup.STIGMA, ItemGroup.POWER_SHARDS,
		ItemGroup.ARROW, ItemGroup.TOOLRODS, ItemGroup.TOOLHOES, ItemGroup.TOOLPICKS,
		ItemGroup.NPC_MACE, ItemGroup.EXTRACT_SWORD, ItemGroup.NOWEAPON
	);
	private static final Set<ItemGroup> VALUABLE_NON_GEAR_GROUPS = EnumSet.of(
		ItemGroup.MANASTONE, ItemGroup.SPECIAL_MANASTONE, ItemGroup.RECIPE, ItemGroup.ENCHANTMENT,
		ItemGroup.PACK_SCROLL, ItemGroup.FLUX, ItemGroup.BALIC_EMOTION, ItemGroup.BALIC_MATERIAL,
		ItemGroup.RAWHIDE, ItemGroup.SOULSTONE, ItemGroup.GATHERABLE, ItemGroup.GATHERABLE_BONUS,
		ItemGroup.DROP_MATERIAL, ItemGroup.COINS, ItemGroup.MEDALS, ItemGroup.QUEST, ItemGroup.KEY,
		ItemGroup.CRAFT_BOOST, ItemGroup.TAMPERING, ItemGroup.COMBINATION, ItemGroup.SKILLBOOK,
		ItemGroup.GODSTONE, ItemGroup.STIGMA_SHARD
	);

	record Context(Set<Integer> upgrades, Set<Integer> questItemIds, Set<Integer> savedRefIds,
		String preferredArmor, int sellModifier) {}

	record Summary(int wornCount, int carriedCount, int freeSlots, int junkCount, long junkValue, int boxCount) {}

	static Context context(PlayerBotSession session) {
		Player bot = session.bot();
		Set<Integer> upgrades = new HashSet<>();
		for (var upgrade : PlayerBotEquipment.upgrades(bot, session.combatRole()))
			upgrades.add(upgrade.item().getObjectId());
		Set<Integer> questItems = questItemIds(session);
		Set<Integer> savedRefs = PlayerBotGearPolicy.referencedObjectIds(bot);
		String armor = PlayerBotBuildRules.armor(bot.getPlayerClass(), bot.getSkillList()::isSkillPresent);
		return new Context(upgrades, questItems, savedRefs, armor, PricesService.getVendorSellModifier());
	}

	private static Set<Integer> questItemIds(PlayerBotSession session) {
		Player bot = session.bot();
		Set<Integer> ids = new HashSet<>();
		ids.addAll(PlayerBotQuestMaterials.required(session).keySet());
		ids.addAll(PlayerBotQuestCraftingDriver.protectedItems(session));
		for (var quest : bot.getQuestStateList().getUncompletedQuests()) {
			int questId = quest.getQuestId();
			for (var action : PlayerBotQuestActions.custody(bot, questId)) {
				ids.addAll(action.requiredItems().keySet());
				if (action.kind() == com.aionemu.gameserver.questEngine.model.QuestBotAction.Kind.ITEM && action.targetId() > 0)
					ids.add(action.targetId());
			}
			var template = DataManager.QUEST_DATA == null ? null : DataManager.QUEST_DATA.getQuestById(questId);
			if (template != null) {
				if (template.getQuestWorkItems() != null)
					for (var wi : template.getQuestWorkItems().getQuestWorkItem()) ids.add(wi.getItemId());
				if (template.getCollectItems() != null)
					for (var ci : template.getCollectItems().getCollectItem()) ids.add(ci.getItemId());
				if (template.getInventoryItems() != null)
					for (var ii : template.getInventoryItems().getInventoryItems()) ids.add(ii.getItemId());
			}
		}
		return ids;
	}

	static Summary summarize(PlayerBotSession session, Context ctx) {
		Player bot = session.bot();
		int worn = bot.getEquipment().getEquippedItems().size();
		List<Item> carried = bot.getInventory().getItems();
		int carriedCount = 0, junkCount = 0, boxCount = 0;
		long junkValue = 0;
		for (Item item : carried) {
			if (item == null || item.isEquipped() || item.getItemCount() <= 0) continue;
			carriedCount++;
			if (isJunk(session, item, ctx)) {
				junkCount++;
				junkValue = safeAdd(junkValue, stackSellPrice(item, ctx.sellModifier()));
			}
			if (openable(bot, item)) boxCount++;
		}
		return new Summary(worn, carriedCount, bot.getInventory().getFreeSlots(), junkCount, junkValue, boxCount);
	}

	public static long unitSellPrice(ItemTemplate template, int sellModifier) {
		if (template == null || template.isKinah() || template.getPrice() <= 0) return 0;
		if ((template.getMask() & ItemMask.SELLABLE) != ItemMask.SELLABLE) return 0;
		return Math.max(0L, PricesService.getSellReward(template.getPrice(), sellModifier));
	}

	public static long stackSellPrice(Item item, int sellModifier) {
		if (item == null || item.isEquipped() || item.getItemLocation() != 0 || item.getItemCount() <= 0) return 0;
		if (!item.isSellable()) return 0;
		long unit = unitSellPrice(item.getItemTemplate(), sellModifier);
		if (unit <= 0) return 0;
		try {
			return Math.multiplyExact(unit, item.getItemCount());
		} catch (ArithmeticException overflow) {
			return Long.MAX_VALUE;
		}
	}

	static boolean sellable(Player bot, Item item, int sellModifier) {
		return item != null && !item.isEquipped() && item.getItemLocation() == 0 && item.getItemCount() > 0
			&& !item.getItemTemplate().isKinah() && item.isSellable()
			&& unitSellPrice(item.getItemTemplate(), sellModifier) > 0
			&& (bot == null || !bot.isWorldBot() || !PlayerBotRoadMerchants.merchandise(bot, item));
	}

	public static boolean pureVendorTrash(ItemTemplate template) {
		if (template == null || template.isKinah()) return false;
		if (template.getItemQuality() != ItemQuality.JUNK) return false;
		if (template.getItemGroup() != ItemGroup.NONE || template.getItemSlot() != 0) return false;
		return template.getActions() == null || template.getActions().getItemActions().isEmpty();
	}

	public static boolean isDisposableGearCategory(ItemTemplate template) {
		if (template == null || !(template.isArmor() || template.isWeapon())) return false;
		ItemGroup group = template.getItemGroup();
		if (group == null || EXCLUDED_GEAR_GROUPS.contains(group)) return false;
		if (PlayerBotAppearance.costume(template) || ItemEligibility.isAppearanceOnly(template)) return false;
		return true;
	}

	private static boolean hasQuestStartAction(ItemTemplate template) {
		return template.getActions() != null && template.getActions().getItemActions().stream().anyMatch(QuestStartAction.class::isInstance);
	}

	private static boolean isFutureWearable(Player bot, ItemTemplate t, String preferredArmor) {
		if (!t.isClassSpecific(bot.getPlayerClass())) return false;
		int required = t.getRequiredLevel(bot.getPlayerClass());
		if (required <= bot.getLevel()) return false;
		int max = t.getMaxLevelRestrict(bot.getPlayerClass());
		if (max > 0 && required > max) return false;
		if (t.getRace() != Race.PC_ALL && t.getRace() != bot.getRace()) return false;
		var limits = t.getUseLimits();
		if (limits != null && limits.getGenderPermitted() != null && limits.getGenderPermitted() != bot.getGender()) return false;
		ItemGroup group = t.getItemGroup();
		if (t.isWeapon()) {
			return PlayerBotBuildRules.weaponAllowed(group, bot.getPlayerClass(), Role.MELEE)
				|| PlayerBotBuildRules.weaponAllowed(group, bot.getPlayerClass(), Role.TANK);
		}
		String groupName = group.name();
		if (groupName.matches("(PL|CH|LT|RB)_(TORSO|GLOVE|SHOULDER|PANTS|SHOES)"))
			return groupName.startsWith(preferredArmor);
		return true;
	}

	static boolean isJunk(PlayerBotSession session, Item item, Context ctx) {
		Player bot = session.bot();
		if (!sellable(bot, item, ctx.sellModifier())) return false;
		ItemTemplate t = item.getItemTemplate();
		if (ctx.savedRefIds().contains(item.getObjectId()) || PlayerBotGearPolicy.goal(bot, t)) return false;
		if (ctx.questItemIds().contains(item.getItemId()) || t.getItemGroup() == ItemGroup.QUEST || t.getItemGroup() == ItemGroup.KEY
			|| hasQuestStartAction(t)) return false;
		if (BundleUseService.isBundle(item) || PlayerBotSupplies.available(bot, t) || PlayerBotItemUse.usable(bot, item)) return false;
		if (pureVendorTrash(t)) return true;
		if (!isDisposableGearCategory(t)) return false;
		ItemQuality quality = t.getItemQuality();
		if (quality == null || quality.getQualityId() > ItemQuality.LEGEND.getQualityId()) return false;
		if (item.getEnchantLevel() != 0 || item.getTempering() != 0 || item.getFusionedItemId() != 0
			|| item.getItemStonesSize() != 0 || item.getGodStoneId() != 0 || item.getIdianStone() != null
			|| item.isAmplified() || !item.isIdentified() || item.isSkinnedItem()) return false;
		if (ctx.upgrades().contains(item.getObjectId())) return false;
		if (isFutureWearable(bot, t, ctx.preferredArmor())) return false;
		return !PlayerBotProfessions.forSale(bot, item.getItemId());
	}

	/** Loot hygiene classifier for low-free-slot filtering: gray vendor trash and low-quality non-upgrade gear only. */
	public static boolean isLowValueLootJunk(Player bot, ItemTemplate template) {
		if (template == null || template.isKinah() || template.getExtraInventoryId() > 0) return false;
		ItemGroup group = template.getItemGroup();
		if (group != null && VALUABLE_NON_GEAR_GROUPS.contains(group)) return false;
		if (hasQuestStartAction(template)) return false;
		if (template.getActions() != null && template.getActions().getItemActions().stream().anyMatch(DecomposeAction.class::isInstance))
			return false;
		if (bot != null && (PlayerBotLoot.needsObjective(bot, template.getTemplateId())
			|| PlayerBotCare.worldQuestItem(bot, template.getTemplateId())
			|| PlayerBotSupplies.available(bot, template))) return false;
		if (pureVendorTrash(template)) return true;
		if (!isDisposableGearCategory(template)) return false;
		ItemQuality quality = template.getItemQuality();
		if (quality == null || quality.getQualityId() > ItemQuality.RARE.getQualityId()) return false;
		if (bot == null) return true;
		if (PlayerBotGearPolicy.roll(bot, template) || PlayerBotGearPolicy.goal(bot, template)) return false;
		String preferredArmor = PlayerBotBuildRules.armor(bot.getPlayerClass(), bot.getSkillList()::isSkillPresent);
		return !isFutureWearable(bot, template, preferredArmor);
	}

	public static boolean openable(Player bot, Item item) {
		if (bot == null || item == null || item.getObjectId() <= 0 || item.getItemCount() <= 0
			|| item.isEquipped() || item.getItemLocation() != 0 || !BundleUseService.isBundle(item)) return false;
		ItemTemplate t = item.getItemTemplate();
		if (t == null || t.isKinah()) return false;
		int min = t.getRequiredLevel(bot.getPlayerClass()), max = t.getMaxLevelRestrict(bot.getPlayerClass());
		var limits = t.getUseLimits();
		if (!t.isClassSpecific(bot.getPlayerClass()) || min < 0 || min > bot.getLevel() || (max > 0 && max < bot.getLevel())) return false;
		if (t.getRace() != Race.PC_ALL && t.getRace() != bot.getRace()) return false;
		if (limits != null && limits.getGenderPermitted() != null && limits.getGenderPermitted() != bot.getGender()) return false;
		if (DataManager.DECOMPOSABLE_ITEMS_DATA == null) return false;
		DecomposableItemInfo info = DataManager.DECOMPOSABLE_ITEMS_DATA.getInfoByItemId(item.getItemId());
		if (info == null) return false;
		if (info.isSelectable()) {
			var set = info.getSelectableSet(bot);
			if (set == null) return false;
			for (var choice : set.getItems()) {
				var ct = DataManager.ITEM_DATA == null ? null : DataManager.ITEM_DATA.getItemTemplate(choice.getItemId());
				if (ct != null && ct.isClassSpecific(bot.getPlayerClass())
					&& ct.getRequiredLevel(bot.getPlayerClass()) >= 0
					&& ct.getRequiredLevel(bot.getPlayerClass()) <= bot.getLevel()) return true;
			}
			return false;
		}
		return true;
	}

	static boolean discardable(PlayerBotSession session, Item item, Context ctx) {
		if (item == null || item.getObjectId() <= 0 || item.getItemCount() <= 0
			|| item.isEquipped() || item.getItemLocation() != 0) return false;
		ItemTemplate t = item.getItemTemplate();
		if (t == null || t.isKinah() || !t.isBreakable()) return false;
		if (ctx.savedRefIds().contains(item.getObjectId())) return false;
		if (session.bot().isWorldBot() && PlayerBotRoadMerchants.merchandise(session.bot(), item)) return false;
		return !ctx.questItemIds().contains(item.getItemId());
	}

	private static String readyBlocker(PlayerBotSession session, String verb) {
		if (!PlayerBotWarehouse.privateOwner(session))
			return "You can only " + verb + " from your own companion's inventory.";
		if (session.closing())
			return "The companion is waiting for dismissal or custody verification.";
		if (GameServer.isShuttingDownSoon())
			return "Companion inventory actions are unavailable during shutdown.";
		Player owner = session.owner(), bot = session.bot();
		if (!owner.isOnline() || !owner.isSpawned() || !bot.isSpawned() || !bot.isPlaying())
			return "Recruit this companion before managing its inventory.";
		if (bot.isDead())
			return bot.getName() + " must be alive to manage its inventory.";
		if (bot.getController().isInCombat() || bot.isCasting() || bot.isTrading() || bot.isLooting()
			|| bot.getController().hasScheduledTask(TaskId.ITEM_USE)
			|| bot.getFlightPath() != null || bot.isUsingFlightTransporterOrWindstream())
			return "Wait until " + bot.getName() + " is out of combat and finishes its current action.";
		return "";
	}

	private static void checkpointQuietly(PlayerBotSession session) {
		try {
			PlayerBotService.getInstance().checkpointForOwnerAction(session);
		} catch (Exception error) {
			LoggerFactory.getLogger(PlayerBotBagCleanup.class).warn("Companion inventory checkpoint deferred for {}: {}", session.bot().getName(), error.toString());
		}
	}

	private static long safeAdd(long a, long b) {
		try { return Math.addExact(a, b); } catch (ArithmeticException overflow) { return Long.MAX_VALUE; }
	}

	private static String formatKinah(long amount) {
		return NumberFormat.getIntegerInstance(Locale.US).format(amount);
	}

	private record Sold(long count, long kinah) {}

	private static Sold sellStackDirect(Player bot, Item item, int sellModifier) {
		long unit = unitSellPrice(item.getItemTemplate(), sellModifier);
		if (unit <= 0) return new Sold(0, 0);
		long allowed = PlayerLimitService.updateSellLimit(bot, unit, item.getItemCount());
		if (allowed <= 0) return new Sold(0, 0);
		long reward = safeMultiply(unit, allowed);
		Storage inventory = bot.getInventory();
		if (allowed >= item.getItemCount()) {
			if (inventory.delete(item, ItemDeleteType.SELL) == null) return new Sold(0, 0);
		} else {
			long remaining = inventory.decreaseItemCount(item, allowed);
			if (remaining == item.getItemCount()) return new Sold(0, 0);
		}
		inventory.increaseKinah(reward, ItemUpdateType.INC_KINAH_SELL);
		return new Sold(allowed, reward);
	}

	private static long safeMultiply(long a, long b) {
		try { return Math.multiplyExact(a, b); } catch (ArithmeticException overflow) { return Long.MAX_VALUE; }
	}

	/** Sells one unequipped sellable stack directly from the companion's menu without needing a nearby merchant. */
	public static String sellItem(Player owner, String name, int objectId) {
		var service = PlayerBotService.getInstance();
		var session = service.find(owner, name);
		synchronized (session) {
			String blocker = readyBlocker(session, "sell items");
			if (!blocker.isEmpty()) throw new IllegalArgumentException(blocker);
			if (objectId <= 0) throw new IllegalArgumentException("Choose an item to sell.");
			Player bot = session.bot();
			Item item = bot.getInventory().getItemByObjId(objectId);
			if (item == null || item.isEquipped() || item.getItemLocation() != 0)
				throw new IllegalArgumentException("That item is no longer in " + bot.getName() + "'s inventory.");
			if (PlayerBotGearPolicy.referenced(bot, item))
				throw new IllegalArgumentException("Clear this item from " + bot.getName() + "'s saved gear before selling it.");
			int sellModifier = PricesService.getVendorSellModifier();
			if (!sellable(bot, item, sellModifier))
				throw new IllegalArgumentException("That item cannot be sold for Kinah.");
			String itemName = item.getItemTemplate().getName();
			Sold sold = sellStackDirect(bot, item, sellModifier);
			if (sold.count() <= 0)
				throw new IllegalArgumentException("Daily vendor sell limit reached for this account.");
			checkpointQuietly(session);
			return bot.getName() + " sold " + itemName + (sold.count() > 1 ? " x" + sold.count() : "") + " for " + formatKinah(sold.kinah()) + " Kinah.";
		}
	}

	/** Sells all safe junk stacks on one private companion directly from the menu without needing a nearby merchant. */
	public static String sellJunk(Player owner, String name) {
		var service = PlayerBotService.getInstance();
		var session = service.find(owner, name);
		synchronized (session) {
			String blocker = readyBlocker(session, "sell junk");
			if (!blocker.isEmpty()) throw new IllegalArgumentException(blocker);
			Player bot = session.bot();
			Context ctx = context(session);
			int soldStacks = 0;
			long totalKinah = 0;
			boolean hitLimit = false;
			for (Item item : List.copyOf(bot.getInventory().getItems())) {
				if (!isJunk(session, item, ctx)) continue;
				Sold sold = sellStackDirect(bot, item, ctx.sellModifier());
				if (sold.count() <= 0) { hitLimit = true; break; }
				soldStacks++;
				totalKinah = safeAdd(totalKinah, sold.kinah());
			}
			if (soldStacks == 0) {
				if (hitLimit) throw new IllegalArgumentException("Daily vendor sell limit reached for this account.");
				return bot.getName() + " has no safe junk items to sell.";
			}
			checkpointQuietly(session);
			return bot.getName() + " sold " + soldStacks + " junk " + (soldStacks == 1 ? "item" : "items")
				+ " for " + formatKinah(totalKinah) + " Kinah (" + bot.getInventory().getFreeSlots() + " free slots)."
				+ (hitLimit ? " Stopped at the daily sell limit." : "");
		}
	}

	/** Sells safe junk across active generated/ticket party companions without needing a nearby merchant. Account Alts keep their own items unless cleaned explicitly on their Inventory tab. */
	public static String sellPartyJunk(Player owner) {
		var companions = PlayerBotService.getInstance().companions(owner);
		if (companions.isEmpty()) throw new IllegalArgumentException("Recruit a companion first.");
		int soldStacks = 0, cleanedBots = 0, skippedAlts = 0, skippedBusy = 0;
		long totalKinah = 0;
		boolean hitLimit = false;
		for (var session : companions) {
			synchronized (session) {
				if (!PlayerBotWarehouse.privateOwner(session)) continue;
				if (!session.generated()) { skippedAlts++; continue; }
				if (!readyBlocker(session, "sell junk").isEmpty()) { skippedBusy++; continue; }
				Player bot = session.bot();
				Context ctx = context(session);
				int botStacks = 0;
				for (Item item : List.copyOf(bot.getInventory().getItems())) {
					if (!isJunk(session, item, ctx)) continue;
					Sold sold = sellStackDirect(bot, item, ctx.sellModifier());
					if (sold.count() <= 0) { hitLimit = true; break; }
					botStacks++;
					soldStacks++;
					totalKinah = safeAdd(totalKinah, sold.kinah());
				}
				if (botStacks > 0) {
					cleanedBots++;
					checkpointQuietly(session);
				}
				if (hitLimit) break;
			}
		}
		if (soldStacks == 0) {
			if (hitLimit) throw new IllegalArgumentException("Daily vendor sell limit reached for this account.");
			if (skippedBusy > 0) return "No ready companions had safe junk to sell (" + skippedBusy + " busy or in combat).";
			if (skippedAlts > 0) return "No generated companions had safe junk to sell. Use Sell junk on an Account Alt's Inventory tab to clean its bag.";
			return "No safe junk items found across your companions.";
		}
		StringBuilder note = new StringBuilder();
		note.append("Sold ").append(soldStacks).append(" junk ").append(soldStacks == 1 ? "item" : "items")
			.append(" across ").append(cleanedBots).append(cleanedBots == 1 ? " companion" : " companions")
			.append(" for ").append(formatKinah(totalKinah)).append(" Kinah.");
		if (skippedAlts > 0) note.append(" Account Alts were kept untouched (use their Inventory tab to sell junk).");
		if (skippedBusy > 0) note.append(" ").append(skippedBusy).append(" busy or in-combat companion(s) skipped.");
		if (hitLimit) note.append(" Stopped at the daily sell limit.");
		return note.toString();
	}

	/** Opens one selected reward box (objectId > 0) or a safe batch of reward boxes while bag space remains. */
	public static String openBoxes(Player owner, String name, int objectId) {
		var service = PlayerBotService.getInstance();
		var session = service.find(owner, name);
		synchronized (session) {
			String blocker = readyBlocker(session, "open reward boxes");
			if (!blocker.isEmpty()) throw new IllegalArgumentException(blocker);
			Player bot = session.bot();
			if (objectId > 0) {
				Item item = bot.getInventory().getItemByObjId(objectId);
				if (item == null || item.isEquipped() || item.getItemLocation() != 0)
					throw new IllegalArgumentException("That box is no longer in " + bot.getName() + "'s inventory.");
				if (!openable(bot, item))
					throw new IllegalArgumentException("That item cannot be opened from the companion's inventory.");
				if (bot.hasCooldown(item))
					throw new IllegalArgumentException(item.getItemTemplate().getName() + " is currently on cooldown.");
				if (bot.getInventory().isFull())
					throw new IllegalArgumentException(bot.getName() + "'s inventory is full. Sell junk or make space first.");
				String boxName = item.getItemTemplate().getName();
				if (!DecomposeAction.openDirectForCompanion(bot, item))
					throw new IllegalArgumentException(bot.getName() + " could not open " + boxName + " right now (check bag space or unique-item limits).");
				checkpointQuietly(session);
				return bot.getName() + " opened " + boxName + " (" + bot.getInventory().getFreeSlots() + " free slots).";
			}
			int opened = 0;
			boolean stoppedForSpace = false, remainingBoxes = false;
			for (Item item : List.copyOf(bot.getInventory().getItems())) {
				if (!openable(bot, item)) continue;
				while (opened < MAX_BOXES_PER_CLICK && bot.getInventory().getItemByObjId(item.getObjectId()) == item && item.getItemCount() > 0) {
					if (bot.getInventory().getFreeSlots() <= BOX_FREE_SLOT_RESERVE) {
						stoppedForSpace = true;
						break;
					}
					if (bot.hasCooldown(item)) break;
					if (!DecomposeAction.openDirectForCompanion(bot, item)) break;
					opened++;
				}
				if (stoppedForSpace) break;
				if (opened >= MAX_BOXES_PER_CLICK) {
					remainingBoxes = bot.getInventory().getItems().stream().anyMatch(i -> openable(bot, i) && !bot.hasCooldown(i));
					break;
				}
			}
			if (opened == 0) {
				if (stoppedForSpace)
					throw new IllegalArgumentException(bot.getName() + " needs at least " + (BOX_FREE_SLOT_RESERVE + 1) + " free bag slots before batch-opening reward boxes. Sell junk first.");
				return bot.getName() + " has no ready reward boxes to open.";
			}
			checkpointQuietly(session);
			StringBuilder note = new StringBuilder();
			note.append(bot.getName()).append(" opened ").append(opened).append(" reward ")
				.append(opened == 1 ? "box" : "boxes").append(" (").append(bot.getInventory().getFreeSlots()).append(" free slots).");
			if (stoppedForSpace) note.append(" Paused to keep free bag space; sell junk to open more.");
			else if (remainingBoxes) note.append(" Click again to open the remaining boxes.");
			return note.toString();
		}
	}

	/** Permanently discards one unequipped breakable item stack after explicit owner confirmation. */
	public static String discardItem(Player owner, String name, int objectId, boolean confirmed) {
		if (!confirmed) throw new IllegalArgumentException("Confirm discarding this item first.");
		var service = PlayerBotService.getInstance();
		var session = service.find(owner, name);
		synchronized (session) {
			String blocker = readyBlocker(session, "discard items");
			if (!blocker.isEmpty()) throw new IllegalArgumentException(blocker);
			if (objectId <= 0) throw new IllegalArgumentException("Choose an item to discard.");
			Player bot = session.bot();
			Item item = bot.getInventory().getItemByObjId(objectId);
			if (item == null || item.isEquipped() || item.getItemLocation() != 0)
				throw new IllegalArgumentException("That item is no longer in " + bot.getName() + "'s inventory.");
			Context ctx = context(session);
			if (!discardable(session, item, ctx))
				throw new IllegalArgumentException("Protected, quest, saved-gear or unbreakable items cannot be discarded.");
			String itemName = item.getItemTemplate().getName();
			long count = item.getItemCount();
			if (bot.getInventory().delete(item, ItemDeleteType.DISCARD) == null)
				throw new IllegalArgumentException("That item could not be discarded.");
			checkpointQuietly(session);
			return bot.getName() + " discarded " + itemName + (count > 1 ? " x" + count : "") + ".";
		}
	}

	private PlayerBotBagCleanup() {}
}
