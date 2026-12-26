package com.aionemu.gameserver.services;

import com.aionemu.gameserver.configs.main.CustomConfig;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.model.gameobjects.Item;
import com.aionemu.gameserver.model.templates.item.ItemTemplate;
import com.aionemu.gameserver.model.templates.item.enums.ItemGroup;

/**
 * Additive Silkroad-grade weapon & shield +X enhancement aura tier encoder and metadata lookup.
 * Packs tier IDs 1..7 into bits 5..7 (mask 0xFFE0) of the appearance enchantParam word,
 * leaving stock bits 0..4, real socketed godstones, and non-weapon/non-shield tempering untouched.
 */
public final class WeaponPlusAura {

	public static final int STOCK_MASK = 0x1F;
	public static final int TIER_SHIFT = 5;

	public record Tier(int id, String name, String color, String desc) {}

	private static final Tier[] TIERS = {
		new Tier(0, "", "", ""),
		new Tier(1, "Mist Glint", "a9e6ff", "Cold silver shimmer & faint mist"),
		new Tier(2, "Aether Gale", "6ef0c8", "Emerald-cyan ribbon & spark wisps"),
		new Tier(3, "Emberforge", "ff9e4a", "Living gold flames & ember trail"),
		new Tier(4, "Glacial Sovereign", "5cd8ff", "Frost waves, shards & ice halo"),
		new Tier(5, "Abyssal Eclipse", "c47aff", "Dark void motes & violet plasma"),
		new Tier(6, "Stormcaller", "9eb8ff", "Dark lightning cuts & warp trail"),
		new Tier(7, "Celestial Rupture", "ffe07a", "Void flare, lightning & warp aura")
	};

	private WeaponPlusAura() {}

	public static boolean isEnabled() {
		return CustomConfig.ENABLE_WEAPON_PLUS_FX;
	}

	/** Weapons and real shields (item group {@link ItemGroup#SHIELD}, IDs 115xxxxxx). */
	public static boolean isSupported(ItemTemplate template) {
		return template != null && (template.isWeapon() || template.getItemGroup() == ItemGroup.SHIELD);
	}

	/** Maps weapon enchant level to additive tier ID 0..7. */
	public static int tier(int enchantLevel) {
		if (enchantLevel < 3) return 0;
		if (enchantLevel < 5) return 1;
		if (enchantLevel < 7) return 2;
		if (enchantLevel < 9) return 3;
		if (enchantLevel < 12) return 4;
		if (enchantLevel < 15) return 5;
		if (enchantLevel < 20) return 6;
		return 7;
	}

	public static Tier describe(int tierId) {
		if (tierId < 0 || tierId >= TIERS.length) return TIERS[0];
		return TIERS[tierId];
	}

	/** Mirrors {@link Item#getItemEnchantParam()} without mutating or requiring an {@link Item} instance. */
	public static int stockEnchantParam(ItemTemplate template, int enchantLevel, int enchantBonus, int tempering) {
		if (template != null && template.isWeapon()) {
			int maxEnchant = template.getMaxEnchantLevel() + enchantBonus;
			if (enchantLevel >= 5 && enchantLevel < 10)
				return 1;
			else if (enchantLevel >= maxEnchant && enchantLevel < 20)
				return 2;
			else if (enchantLevel >= 20)
				return 20;
		} else {
			if (tempering >= 5 && tempering < 10)
				return 10;
			else if (tempering >= 10)
				return 20;
		}
		return tempering;
	}

	/**
	 * Packs the additive weapon/shield aura tier into bits 5..15 of enchantParam while preserving
	 * stock low bits 0..4. Returns stock value unchanged when disabled, unsupported, or tier 0.
	 */
	public static int packEnchantParam(Item item) {
		int stock = item.getItemEnchantParam();
		if (!isEnabled() || !isSupported(item.getItemTemplate()))
			return stock;
		int tierId = tier(item.getEnchantLevel());
		if (tierId <= 0)
			return stock;
		return (stock & STOCK_MASK) | (tierId << TIER_SHIFT);
	}

	/** Template/DB-column overload matching {@link #packEnchantParam(Item)} for Character Select. */
	public static int packEnchantParam(ItemTemplate template, int enchantLevel, int enchantBonus, int tempering) {
		int stock = stockEnchantParam(template, enchantLevel, enchantBonus, tempering);
		if (!isEnabled() || !isSupported(template))
			return stock;
		int tierId = tier(enchantLevel);
		if (tierId <= 0)
			return stock;
		return (stock & STOCK_MASK) | (tierId << TIER_SHIFT);
	}

	/** Returns additive KV lines for {@code /market/tooltip}, or empty string for unsupported items. */
	public static String tooltipFields(int itemId, int enchant) {
		if (itemId <= 0 || DataManager.ITEM_DATA == null) return "";
		return tooltipFields(DataManager.ITEM_DATA.getItemTemplate(itemId), enchant);
	}

	/** Returns additive KV lines for {@code /market/tooltip}, or empty string for unsupported items. */
	public static String tooltipFields(ItemTemplate template, int enchant) {
		if (!isSupported(template)) return "";
		if (!isEnabled()) return "plus_tier=0\n";
		int tierId = tier(Math.max(0, Math.min(255, enchant)));
		if (tierId <= 0) return "plus_tier=0\n";
		Tier t = describe(tierId);
		return "plus_tier=" + t.id() + "\nplus_name=" + t.name() + "\nplus_color=" + t.color() + "\nplus_desc=" + t.desc() + "\n";
	}
}
