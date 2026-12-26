package com.aionemu.gameserver.services.playerbot;

import java.lang.reflect.Field;
import java.util.*;
import com.aionemu.gameserver.configs.main.PricesConfig;
import com.aionemu.gameserver.model.Gender;
import com.aionemu.gameserver.model.PlayerClass;
import com.aionemu.gameserver.model.Race;
import com.aionemu.gameserver.model.gameobjects.Item;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.gameobjects.player.PlayerCommonData;
import com.aionemu.gameserver.model.items.ItemMask;
import com.aionemu.gameserver.model.items.ItemSlot;
import com.aionemu.gameserver.model.skill.PlayerSkillList;
import com.aionemu.gameserver.model.stats.calc.functions.StatAddFunction;
import com.aionemu.gameserver.model.stats.calc.functions.StatFunction;
import com.aionemu.gameserver.model.stats.container.StatEnum;
import com.aionemu.gameserver.model.templates.item.ItemQuality;
import com.aionemu.gameserver.model.templates.item.ItemTemplate;
import com.aionemu.gameserver.model.templates.item.ItemUseLimits;
import com.aionemu.gameserver.model.templates.item.actions.DecomposeAction;
import com.aionemu.gameserver.model.templates.item.actions.ItemActions;
import com.aionemu.gameserver.model.templates.item.actions.QuestStartAction;
import com.aionemu.gameserver.model.templates.item.enums.ItemGroup;
import sun.misc.Unsafe;

/** Offline unit regressions for companion bag cleanup, direct sell pricing, and low-free-slot loot hygiene. */
public final class PlayerBotBagCleanupCheck {
	private static int checks;
	private static void check(boolean value, String why) { checks++; if (!value) throw new AssertionError("FAIL: " + why); }

	private static void field(Object obj, String name, Object val) throws Exception {
		for (Class<?> c = obj.getClass(); c != null; c = c.getSuperclass()) {
			try { Field f = c.getDeclaredField(name); f.setAccessible(true); f.set(obj, val); return; }
			catch (NoSuchFieldException ignored) {}
		}
		throw new NoSuchFieldException(name);
	}

	private static ItemTemplate template(int id, String name, ItemGroup group, ItemQuality quality, int price, int mask, int reqLevel, boolean hasStats, ItemActions actions) throws Exception {
		ItemTemplate t = new ItemTemplate() {
			@Override public int getRequiredLevel(PlayerClass pc) { return reqLevel; }
			@Override public boolean isClassSpecific(PlayerClass pc) { return true; }
			@Override public List<StatFunction> getModifiers() { return hasStats ? List.of(new StatAddFunction(StatEnum.PHYSICAL_DEFENSE, 50, false)) : List.of(); }
		};
		field(t, "itemId", id);
		field(t, "name", name);
		field(t, "itemGroup", group);
		field(t, "itemQuality", quality);
		field(t, "price", price);
		field(t, "mask", mask);
		field(t, "level", Math.max(1, reqLevel));
		field(t, "race", Race.PC_ALL);
		field(t, "maxStackCount", group == ItemGroup.NONE ? 1000 : 1);
		field(t, "maxTuneCount", 0);
		field(t, "useLimits", new ItemUseLimits());
		if (actions != null) field(t, "actions", actions);
		return t;
	}

	static final class StubPlayer extends Player {
		PlayerCommonData common;
		PlayerSkillList skills;
		StubPlayer() { super(null, null); }
		@Override public PlayerCommonData getCommonData() { return common; }
		@Override public PlayerClass getPlayerClass() { return common.getPlayerClass(); }
		@Override public Race getRace() { return common.getRace(); }
		@Override public Gender getGender() { return common.getGender(); }
		@Override public byte getLevel() { return (byte) common.getLevel(); }
		@Override public PlayerSkillList getSkillList() { return skills; }
	}

	public static void main(String[] args) throws Exception {
		var unsafeField = Unsafe.class.getDeclaredField("theUnsafe");
		unsafeField.setAccessible(true);
		var unsafe = (Unsafe) unsafeField.get(null);

		int sellMod = PricesConfig.VENDOR_SELL_MODIFIER > 0 ? PricesConfig.VENDOR_SELL_MODIFIER : 20;
		int sellBreak = ItemMask.SELLABLE | ItemMask.BREAKABLE;
		int unsellableBreak = ItemMask.BREAKABLE;

		var grayJunk = template(182003473, "Desiccated Root", ItemGroup.NONE, ItemQuality.JUNK, 2100, sellBreak, 1, false, null);
		var commonMat = template(152012053, "Construction Odium Powder", ItemGroup.NONE, ItemQuality.COMMON, 500, sellBreak, 1, false, null);
		var manastone = template(167000226, "Manastone: HP +35", ItemGroup.MANASTONE, ItemQuality.COMMON, 1000, sellBreak, 1, false, null);
		var rareRing = template(122000100, "Old Ring", ItemGroup.RING, ItemQuality.RARE, 5000, sellBreak, 20, true, null);
		var uniqueAbyss = template(120000861, "Guardian Squad Leader's Aquamarine Earrings", ItemGroup.EARRING, ItemQuality.UNIQUE, 46100, unsellableBreak, 30, true, null);
		var uniqueSellable = template(120000862, "Fabled Ring", ItemGroup.RING, ItemQuality.UNIQUE, 40000, sellBreak, 30, true, null);
		var plateFuture = template(110600100, "Level 40 Plate Chest", ItemGroup.PL_TORSO, ItemQuality.LEGEND, 20000, sellBreak, 40, true, null);
		var robeFuture = template(110100100, "Level 40 Robe Chest", ItemGroup.RB_TORSO, ItemQuality.LEGEND, 20000, sellBreak, 40, true, null);
		var costume = template(110100150, "Dress Costume", ItemGroup.CL_TORSO, ItemQuality.COMMON, 1000, sellBreak, 1, false, null);
		var boxActions = new ItemActions();
		field(boxActions, "itemActions", List.of(new DecomposeAction()));
		var rewardBox = template(188050001, "Reward Pouch", ItemGroup.NONE, ItemQuality.JUNK, 100, sellBreak, 1, false, boxActions);
		var questActions = new ItemActions();
		field(questActions, "itemActions", List.of(new QuestStartAction()));
		var questStarter = template(182200001, "Quest Letter", ItemGroup.NONE, ItemQuality.JUNK, 100, sellBreak, 1, false, questActions);

		// 1. Direct sell pricing without any merchant NPC
		check(PlayerBotBagCleanup.unitSellPrice(grayJunk, sellMod) == (long) (2100 * sellMod / 100D), "direct sell unit price matches native vendor sell modifier");
		var junkStack = new Item(1001, grayJunk, 10, false, 0);
		check(PlayerBotBagCleanup.stackSellPrice(junkStack, sellMod) == PlayerBotBagCleanup.unitSellPrice(grayJunk, sellMod) * 10L, "stack sell price multiplies unit price by stack count");
		var abyssItem = new Item(1002, uniqueAbyss, 1, false, 0);
		check(PlayerBotBagCleanup.stackSellPrice(abyssItem, sellMod) == 0L && !PlayerBotBagCleanup.sellable(null, abyssItem, sellMod), "unsellable Abyss earring reports 0 sell price and is not sellable");
		check(abyssItem.getItemTemplate().isBreakable(), "unsellable Abyss earring remains natively breakable/discardable");

		// 2. Pure vendor trash classification
		check(PlayerBotBagCleanup.pureVendorTrash(grayJunk), "gray ItemQuality.JUNK + NONE is pure vendor trash");
		check(!PlayerBotBagCleanup.pureVendorTrash(commonMat), "common non-junk crafting/misc material is never misclassified as pure vendor trash");
		check(!PlayerBotBagCleanup.pureVendorTrash(manastone), "manastone is never pure vendor trash");
		check(!PlayerBotBagCleanup.pureVendorTrash(rewardBox), "decompose box is never pure vendor trash");
		check(!PlayerBotBagCleanup.pureVendorTrash(questStarter), "quest-start item is never pure vendor trash");

		// 3. Disposable gear category & full isJunk checks with a stub Lv.34 Bard session
		var bot = (StubPlayer) unsafe.allocateInstance(StubPlayer.class);
		bot.common = new PlayerCommonData(5001);
		bot.common.setPlayerClass(PlayerClass.BARD);
		bot.common.setRace(Race.ELYOS);
		bot.common.setGender(Gender.FEMALE);
		field(bot.common, "level", 34);
		bot.skills = new PlayerSkillList();

		var session = (PlayerBotSession) unsafe.allocateInstance(PlayerBotSession.class);
		field(session, "bot", bot);
		field(session, "owner", bot);

		var upgradeRing = new Item(2001, rareRing, 1, false, 0);
		var oldRing = new Item(2002, rareRing, 1, false, 0);
		var enchantedRing = new Item(2003, rareRing, 1, false, 0);
		enchantedRing.setEnchantLevel(3);
		var savedRing = new Item(2004, rareRing, 1, false, 0);
		var uniqueRingItem = new Item(2005, uniqueSellable, 1, false, 0);
		var offClassPlate = new Item(2006, plateFuture, 1, false, 0);
		var futureRobe = new Item(2007, robeFuture, 1, false, 0);
		var costumeItem = new Item(2008, costume, 1, false, 0);
		var matItem = new Item(2009, commonMat, 5, false, 0);
		var boxItem = new Item(2010, rewardBox, 1, false, 0);
		var questItem = new Item(2011, grayJunk, 1, false, 0);

		var ctx = new PlayerBotBagCleanup.Context(
			Set.of(upgradeRing.getObjectId()),
			Set.of(999999),
			Set.of(savedRing.getObjectId()),
			"RB_",
			sellMod
		);
		check(PlayerBotBagCleanup.isJunk(session, junkStack, ctx), "gray vendor trash stack is safe junk");
		check(PlayerBotBagCleanup.isJunk(session, oldRing, ctx), "unenhanced non-upgrade rare accessory is safe junk");
		check(!PlayerBotBagCleanup.isJunk(session, upgradeRing, ctx), "active upgrade is never junk");
		check(!PlayerBotBagCleanup.isJunk(session, enchantedRing, ctx), "enchanted gear is never junk");
		check(!PlayerBotBagCleanup.isJunk(session, savedRing, ctx), "saved-loadout reference is never junk");
		check(!PlayerBotBagCleanup.isJunk(session, uniqueRingItem, ctx), "Unique/Fabled+ gear is never auto-sold as junk");
		check(PlayerBotBagCleanup.isJunk(session, offClassPlate, ctx), "higher-level Plate armor on a Bard (cannot wear Plate) is safe junk");
		check(!PlayerBotBagCleanup.isJunk(session, futureRobe, ctx), "future wearable Robe armor on a Bard is kept for level-up");
		check(!PlayerBotBagCleanup.isJunk(session, costumeItem, ctx), "statless appearance costume is never junk");
		check(!PlayerBotBagCleanup.isJunk(session, matItem, ctx), "common non-junk material is never junk");
		check(!PlayerBotBagCleanup.isJunk(session, boxItem, ctx), "reward box is never junk");
		var questCtx = new PlayerBotBagCleanup.Context(Set.of(), Set.of(grayJunk.getTemplateId()), Set.of(), "RB_", sellMod);
		check(!PlayerBotBagCleanup.isJunk(session, questItem, questCtx), "active quest-required item is never junk");
		check(!PlayerBotBagCleanup.discardable(session, questItem, questCtx), "active quest-required item cannot be discarded");
		check(!PlayerBotBagCleanup.discardable(session, savedRing, ctx), "saved-loadout item cannot be discarded");
		check(PlayerBotBagCleanup.discardable(session, abyssItem, ctx), "unequipped breakable unsellable item can be discarded with confirmation");

		// 4. Loot hygiene below 15 free slots
		check(!PlayerBotLootPolicy.skipLowValueLoot(false, false, 15, true, 1000, List.of(), 1, true), "at 15 free slots, normal junk looting continues");
		check(PlayerBotLootPolicy.skipLowValueLoot(false, false, 14, true, 1000, List.of(), 1, true), "below 15 free slots, low-value junk needing a new slot is skipped");
		check(!PlayerBotLootPolicy.skipLowValueLoot(false, false, 14, true, 1000, List.of(50L), 10, true), "below 15 free slots, stacking into an existing partial stack (0 new slots) is still allowed");
		check(!PlayerBotLootPolicy.skipLowValueLoot(true, false, 0, true, Long.MAX_VALUE, List.of(), 5000, true), "Kinah is never skipped even when bag is full");
		check(!PlayerBotLootPolicy.skipLowValueLoot(false, false, 3, false, 1, List.of(), 1, false), "non-junk valuables, quest items and upgrades are still looted below 15 free slots");
		check(PlayerBotBagCleanup.isLowValueLootJunk(null, grayJunk), "gray vendor trash is low-value loot junk");
		check(!PlayerBotBagCleanup.isLowValueLootJunk(null, manastone), "manastones are never low-value loot junk");
		check(!PlayerBotBagCleanup.isLowValueLootJunk(null, uniqueSellable), "Unique+ gear is never low-value loot junk");
		check(!PlayerBotBagCleanup.isLowValueLootJunk(null, rewardBox), "reward boxes are never low-value loot junk");
		check(!PlayerBotBagCleanup.isLowValueLootJunk(null, questStarter), "quest-start items are never low-value loot junk");

		System.out.println("OK: " + checks + " companion bag cleanup, direct sell, discard and loot hygiene checks");
	}
}
