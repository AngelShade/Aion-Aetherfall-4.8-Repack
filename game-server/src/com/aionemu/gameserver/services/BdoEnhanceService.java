package com.aionemu.gameserver.services;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.aionemu.commons.database.DatabaseFactory;
import com.aionemu.commons.utils.Rnd;
import com.aionemu.gameserver.GameServer;
import com.aionemu.gameserver.configs.main.CustomConfig;
import com.aionemu.gameserver.configs.main.RatesConfig;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.model.enchants.EnchantmentStone;
import com.aionemu.gameserver.model.gameobjects.Item;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.gameobjects.player.Rates;
import com.aionemu.gameserver.model.items.PendingTuneResult;
import com.aionemu.gameserver.model.templates.item.ItemQuality;
import com.aionemu.gameserver.model.templates.item.ItemTemplate;
import com.aionemu.gameserver.model.templates.item.actions.EnchantItemAction;
import com.aionemu.gameserver.model.templates.item.actions.TamperingAction;
import com.aionemu.gameserver.model.templates.item.actions.TuningAction;
import com.aionemu.gameserver.model.templates.item.actions.UseTarget;
import com.aionemu.gameserver.model.templates.item.enums.ItemGroup;
import com.aionemu.gameserver.network.aion.serverpackets.SM_SYSTEM_MESSAGE;
import com.aionemu.gameserver.network.aion.serverpackets.SM_TUNE_RESULT;
import com.aionemu.gameserver.model.gameobjects.Persistable;
import com.aionemu.gameserver.utils.PacketSendUtility;
import com.aionemu.gameserver.utils.collections.Predicates;
import com.aionemu.gameserver.world.World;

/**
 * Shared BDO-style enhancement engine backed by MariaDB SQL.
 * Both the instant native Enhancement window (/market/enhance) and native right-click
 * enchanting/tempering share the same account failstacks, Advice of Valks bank,
 * Agris Anvil per-item pity counters, Cron Kinah protection, and tier badges.
 */
public final class BdoEnhanceService {

	private static final Logger log = LoggerFactory.getLogger(BdoEnhanceService.class);
	private static final Path SCHEMA = Path.of("config/enhancement/schema.sql");
	private static final int MAX_VALKS_SLOTS = 8;
	private static final int SAFE_ENCHANT_LEVEL = 10;
	private static final int HARD_MAX_ENCHANT = 25;
	private static final float SOFTCAP_CHANCE = 70.0f;
	private static final float MAX_CHANCE = 95.0f;
	private static volatile boolean ready;

	public record AccountState(int failstack, boolean cronEnabled) {}
	public record ValksEntry(long id, int stacks, String label, long createdAt) {}
	public record EnhanceResult(
		boolean success,
		boolean guaranteed,
		boolean cronSaved,
		boolean destroyed,
		int fromLevel,
		int toLevel,
		int newFailstack,
		int newPity,
		int pityMax,
		float chanceUsed,
		long cronKinahPaid,
		String outcome,
		String message
	) {}

	private BdoEnhanceService() {}

	public static boolean isReady() {
		return ready;
	}

	public static void start() throws Exception {
		try (Connection c = DatabaseFactory.getConnection(); Statement s = c.createStatement()) {
			String sql = Files.readString(SCHEMA);
			for (String stmt : sql.split(";")) {
				if (!stmt.isBlank()) s.execute(stmt);
			}
		}
		ready = true;
		log.info("Enhancement Altar Service ready (MariaDB Blessing Stacks, Stored Blessings, Guarantee pity, Empyrean Ward, Supplements, Amplify, Manastones, Retune)");
	}

	/** Maps Aion enchant/tempering levels to BDO tier badges while keeping native +N numbers. */
	public static String tierBadge(String mode, int level) {
		if ("TEMPER".equals(mode)) {
			return switch (level) {
				case 0 -> "BASE";
				case 1 -> "PRI (I)";
				case 2 -> "DUO (II)";
				case 3 -> "TRI (III)";
				case 4 -> "TET (IV)";
				case 5 -> "PEN (V)";
				default -> "TIER " + level;
			};
		}
		if (level <= 0) return "BASE";
		if (level <= SAFE_ENCHANT_LEVEL) return "SAFE";
		return switch (level) {
			case 11 -> "PRI (I)";
			case 12 -> "DUO (II)";
			case 13 -> "TRI (III)";
			case 14 -> "TET (IV)";
			case 15 -> "PEN (V)";
			case 16 -> "VI";
			case 17 -> "VII";
			case 18 -> "VIII";
			case 19 -> "IX";
			case 20 -> "X";
			case 21 -> "XI";
			case 22 -> "XII";
			case 23 -> "XIII";
			case 24 -> "XIV";
			default -> "XV";
		};
	}

	/** Agris Anvil pity threshold per target level. */
	public static int pityMax(String mode, int currentLevel) {
		int target = currentLevel + 1;
		if ("TEMPER".equals(mode)) {
			return switch (target) {
				case 1 -> 1;
				case 2 -> 3;
				case 3 -> 5;
				case 4 -> 8;
				case 5 -> 12;
				default -> 18;
			};
		}
		if (target <= SAFE_ENCHANT_LEVEL) return 3;
		return switch (target) {
			case 11 -> 5;
			case 12 -> 7;
			case 13 -> 10;
			case 14 -> 15;
			case 15 -> 20;
			case 16, 17, 18, 19, 20 -> 25;
			default -> 30;
		};
	}

	/** Authentic BDO-style Cron protection cost in Kinah (scales by level, quality & target tier). */
	public static long cronCost(Item item, String mode) {
		ItemTemplate t = item.getItemTemplate();
		int current = "TEMPER".equals(mode) ? item.getTempering() : item.getEnchantLevel();
		int target = current + 1;
		if (!"TEMPER".equals(mode) && target <= SAFE_ENCHANT_LEVEL) {
			return 0L; // Safe range never downgrades or breaks.
		}
		long qMult = switch (t.getItemQuality()) {
			case COMMON -> 1L;
			case RARE -> 2L;
			case LEGEND -> 3L;
			case UNIQUE -> 5L;
			case EPIC -> 8L;
			case MYTHIC -> 12L;
			default -> 2L;
		};
		long levelFactor = Math.max(10L, t.getLevel());
		long tierMult = "TEMPER".equals(mode)
			? (long) Math.max(1, target * target) * (t.getItemGroup() == ItemGroup.PLUME ? 4L : 2L)
			: (long) Math.max(1, (target - SAFE_ENCHANT_LEVEL + 1) * (target - SAFE_ENCHANT_LEVEL + 1));
		long base = levelFactor * qMult * 25_000L * tierMult;
		return Math.min(500_000_000L, Math.max(100_000L, base));
	}

	/** BDO-style failure consequence summary using authentic Aion terminology. */
	public static String riskLabel(Item item, String mode, boolean wardEnabled) {
		if ("TEMPER".equals(mode)) {
			if (item.getTempering() == 0) return "Safe (+0 to +1)";
			if (wardEnabled) return "Protected (Empyrean Ward)";
			return item.getItemTemplate().getItemGroup() == ItemGroup.PLUME ? "Destroys plume!" : "Resets to +0!";
		}
		int current = item.getEnchantLevel();
		if (current < SAFE_ENCHANT_LEVEL) return "Safe (No drop)";
		if (current == SAFE_ENCHANT_LEVEL) return "Safe floor (+10)";
		if (wardEnabled) return "Protected (Empyrean Ward)";
		if (item.getItemTemplate().getEnchantType() > 0 && current >= item.getMaxEnchantLevel() && !item.isAmplified()) {
			return "Destroys item!";
		}
		return "Downgrades -1";
	}

	private static boolean isSupplementFor(Item item, String mode, Item target) {
		if (item == null || target == null || item.getItemTemplate() == null || item.getItemCount() <= 0) return false;
		if ("AMPLIFY".equals(mode)) {
			// In Amplification mode, the secondary slot accepts a duplicate item or an Amplification Stone.
			if (item.getObjectId() == target.getObjectId() || item.isEquipped()) return false;
			return item.getItemId() == target.getItemId() || isAmplifyStoneId(item.getItemId());
		}
		if ((!"ENCHANT".equals(mode) && !"MANASTONE".equals(mode)) || ("ENCHANT".equals(mode) && target.isAmplified())) return false;
		ItemTemplate st = item.getItemTemplate();
		if (st.getItemGroup() == ItemGroup.ENCHANTMENT || st.getItemGroup() == ItemGroup.TAMPERING) return false;
		if (st.getActions() == null) return false;
		EnchantItemAction action = st.getActions().getEnchantAction();
		if (action == null || action.getChance() <= 0) return false;
		if ("ENCHANT".equals(mode) && action.isManastoneOnly()) return false;
		int minLv = action.getMinLevel() == 0 ? target.getItemTemplate().getLevel() : action.getMinLevel();
		int maxLv = action.getMaxLevel() == 0 ? target.getItemTemplate().getLevel() : action.getMaxLevel();
		return target.getItemTemplate().getLevel() >= minLv && target.getItemTemplate().getLevel() <= maxLv;
	}

	private static int requiredSupplements(Item stone, Item target, String mode) {
		if ("AMPLIFY".equals(mode)) return 1;
		int count = 1;
		if (stone != null && stone.getItemTemplate() != null && stone.getItemTemplate().getActions() != null) {
			EnchantItemAction action = stone.getItemTemplate().getActions().getEnchantAction();
			if (action != null && action.getCount() > 0) count = action.getCount();
		}
		if ("MANASTONE".equals(mode)) {
			int socketed = target == null ? 0 : target.getItemStones().size();
			if (socketed > 0) count *= (socketed + 1);
			return Math.max(1, count);
		}
		if (target != null && target.getEnchantLevel() >= 10) count *= 2;
		return Math.max(1, count);
	}

	private static float supplementBonus(Item supp) {
		if (supp == null || supp.getItemTemplate() == null || supp.getItemTemplate().getActions() == null) return 0.0f;
		EnchantItemAction action = supp.getItemTemplate().getActions().getEnchantAction();
		return action == null ? 0.0f : Math.max(0.0f, action.getChance());
	}

	/** Base chance for an explicit hypothetical level (used by the live Rates Table). */
	private static float baseChanceAtLevel(Player player, Item target, String mode, Item stoneItem, int level) {
		if ("TEMPER".equals(mode)) {
			float raw = TamperingAction.temperingChance(target.getItemTemplate().getItemGroup(), level,
				Rates.get(player, RatesConfig.TEMPERING_CHANCES));
			return switch (level) {
				case 0 -> 100.0f;
				case 1 -> Math.min(70.0f, Math.max(30.0f, raw * 0.85f));
				case 2 -> Math.min(50.0f, Math.max(18.0f, raw * 0.60f));
				case 3 -> Math.min(35.0f, Math.max(10.0f, raw * 0.38f));
				case 4 -> Math.min(20.0f, Math.max(5.0f, raw * 0.22f));
				default -> Math.min(12.0f, Math.max(3.0f, raw * 0.14f));
			};
		}
		if (stoneItem == null) return 0.0f;
		EnchantmentStone stone;
		try {
			stone = EnchantmentStone.getByItemId(stoneItem.getItemId());
		} catch (IllegalArgumentException e) {
			return 0.0f;
		}
		float nativeChance = EnchantService.enchantChance(target.getItemTemplate(), level, target.isAmplified(),
			stone, Rates.get(player, RatesConfig.ENCHANTMENT_STONE_BASE_CHANCES),
			Rates.get(player, RatesConfig.ENCHANTMENT_STONE_AMPLIFIED_CHANCES));
		if (level < SAFE_ENCHANT_LEVEL) {
			return Math.min(MAX_CHANCE, Math.max(25.0f, nativeChance));
		}
		float tierFactor = switch (level) {
			case 10 -> 0.55f;
			case 11 -> 0.40f;
			case 12 -> 0.28f;
			case 13 -> 0.18f;
			case 14 -> 0.11f;
			case 15, 16, 17, 18, 19 -> 0.08f;
			default -> 0.05f;
		};
		return Math.max(2.0f, Math.min(55.0f, nativeChance * tierFactor));
	}

	/** Base chance before failstacks & Agris Anvil pity. */
	public static float baseChance(Player player, Item target, String mode, Item stoneItem) {
		if ("TEMPER".equals(mode)) {
			float raw = TamperingAction.temperingChance(target.getItemTemplate().getItemGroup(), target.getTempering(),
				Rates.get(player, RatesConfig.TEMPERING_CHANCES));
			return switch (target.getTempering()) {
				case 0 -> 100.0f;
				case 1 -> Math.min(70.0f, Math.max(30.0f, raw * 0.85f));
				case 2 -> Math.min(50.0f, Math.max(18.0f, raw * 0.60f));
				case 3 -> Math.min(35.0f, Math.max(10.0f, raw * 0.38f));
				case 4 -> Math.min(20.0f, Math.max(5.0f, raw * 0.22f));
				default -> Math.min(12.0f, Math.max(3.0f, raw * 0.14f));
			};
		}
		if (stoneItem == null) return 0.0f;
		EnchantmentStone stone;
		try {
			stone = EnchantmentStone.getByItemId(stoneItem.getItemId());
		} catch (IllegalArgumentException e) {
			return 0.0f;
		}
		float nativeChance = EnchantService.enchantChance(target.getItemTemplate(), target.getEnchantLevel(), target.isAmplified(),
			stone, Rates.get(player, RatesConfig.ENCHANTMENT_STONE_BASE_CHANCES),
			Rates.get(player, RatesConfig.ENCHANTMENT_STONE_AMPLIFIED_CHANCES));
		int lvl = target.getEnchantLevel();
		if (lvl < SAFE_ENCHANT_LEVEL) {
			return Math.min(MAX_CHANCE, Math.max(25.0f, nativeChance));
		}
		// BDO high-tier curve anchored on native stone matchup.
		float tierFactor = switch (lvl) {
			case 10 -> 0.55f;
			case 11 -> 0.40f;
			case 12 -> 0.28f;
			case 13 -> 0.18f;
			case 14 -> 0.11f;
			case 15, 16, 17, 18, 19 -> 0.08f;
			default -> 0.05f;
		};
		return Math.max(2.0f, Math.min(55.0f, nativeChance * tierFactor));
	}

	/** BDO diminishing-returns failstack formula. */
	public static float applyFailstack(float base, int failstack, int pity, int pityMax) {
		if (base >= 100.0f) return 100.0f;
		if (pityMax > 0 && pity >= pityMax) return 100.0f;
		if (failstack <= 0) return Math.min(MAX_CHANCE, base);
		float perStack = base * 0.10f;
		float raw = base + perStack * failstack;
		if (raw <= SOFTCAP_CHANCE) {
			return Math.min(MAX_CHANCE, raw);
		}
		float stacksToSoftcap = Math.max(0.0f, (SOFTCAP_CHANCE - base) / Math.max(0.01f, perStack));
		float extra = Math.max(0.0f, failstack - stacksToSoftcap);
		return Math.min(MAX_CHANCE, SOFTCAP_CHANCE + extra * (base * 0.02f));
	}

	public static int failstackGain(String mode, int currentLevel) {
		if ("TEMPER".equals(mode)) {
			return Math.max(1, currentLevel + 1);
		}
		if (currentLevel < SAFE_ENCHANT_LEVEL) return 1;
		return switch (currentLevel) {
			case 10 -> 2;
			case 11 -> 3;
			case 12 -> 4;
			case 13 -> 5;
			case 14 -> 6;
			default -> 6;
		};
	}

	/** Shared query used by EnchantService & TamperingAction so native right-click uses identical failstacks/pity. */
	public static float previewChance(Player player, Item target, String mode, Item stoneItem) {
		if (!ready || player == null || player.isPlayerBot() || player.getAccount() == null) {
			return baseChance(player, target, mode, stoneItem);
		}
		try (Connection c = DatabaseFactory.getConnection()) {
			int accountId = player.getAccount().getId();
			int fs = loadAccountState(c, accountId).failstack();
			int pity = loadPity(c, target.getObjectId());
			int cur = "TEMPER".equals(mode) ? target.getTempering() : target.getEnchantLevel();
			return applyFailstack(baseChance(player, target, mode, stoneItem), fs, pity, pityMax(mode, cur));
		} catch (SQLException e) {
			log.debug("BDO enhance preview failed for {}", target.getObjectId(), e);
			return baseChance(player, target, mode, stoneItem);
		}
	}

	/** Shared outcome recorder called by native right-click EnchantService / TamperingAction. */
	public static void recordNativeOutcome(Player player, Item target, String mode, int fromLevel, int toLevel, boolean success, boolean destroyed, float chanceUsed) {
		if (!ready || player == null || player.isPlayerBot() || player.getAccount() == null) return;
		try (Connection c = DatabaseFactory.getConnection()) {
			c.setAutoCommit(false);
			int accountId = player.getAccount().getId();
			AccountState st = loadAccountStateForUpdate(c, accountId);
			int pity = loadPity(c, target.getObjectId());
			int nextFs = success ? 0 : st.failstack() + failstackGain(mode, fromLevel);
			int nextPity = success ? 0 : pity + 1;
			saveAccountState(c, accountId, nextFs, st.cronEnabled());
			if (destroyed || success) {
				deletePity(c, target.getObjectId());
			} else {
				savePity(c, target.getObjectId(), nextPity);
			}
			insertLog(c, accountId, player.getObjectId(), target.getObjectId(), target.getItemId(), mode,
				fromLevel, toLevel, destroyed ? "DESTROYED" : success ? "SUCCESS" : "FAILED",
				st.failstack(), Math.round(chanceUsed * 100.0f), false, 0L);
			c.commit();
		} catch (SQLException e) {
			log.warn("Could not record native BDO enhance outcome", e);
		}
	}

	/** Used by native right-click TamperingAction / EnchantService to compute guaranteed pity. */
	public static boolean isPityGuaranteed(Player player, Item target, String mode) {
		if (!ready || player == null || player.isPlayerBot()) return false;
		try (Connection c = DatabaseFactory.getConnection()) {
			int cur = "TEMPER".equals(mode) ? target.getTempering() : target.getEnchantLevel();
			return loadPity(c, target.getObjectId()) >= pityMax(mode, cur);
		} catch (SQLException e) {
			return false;
		}
	}

	public static int currentFailstack(Player player) {
		if (!ready || player == null || player.isPlayerBot() || player.getAccount() == null) return 0;
		try (Connection c = DatabaseFactory.getConnection()) {
			return loadAccountState(c, player.getAccount().getId()).failstack();
		} catch (SQLException e) {
			return 0;
		}
	}

	public static boolean canEnchant(Item item) {
		if (item == null || item.getItemTemplate() == null) return false;
		ItemTemplate t = item.getItemTemplate();
		if (!t.isWeapon() && !t.isArmor()) return false;
		if (t.isNoEnchant()) return false;
		int max = item.isAmplified() ? HARD_MAX_ENCHANT : Math.max(t.getMaxEnchantLevel() + item.getEnchantBonus(), t.canExceedEnchant() ? t.getMaxEnchantLevel() : 0);
		return max > 0;
	}

	public static boolean canTemper(Item item) {
		if (item == null || item.getItemTemplate() == null) return false;
		return item.getItemTemplate().getMaxTampering() > 0;
	}

	public static boolean canManastone(Item item) {
		if (item == null || item.getItemTemplate() == null) return false;
		return item.getSockets(false) > 0 && item.getItemTemplate().getTemplateId() / 1_000_000 < 120;
	}

	public static boolean canAmplify(Item item) {
		if (item == null || item.getItemTemplate() == null) return false;
		return item.getItemTemplate().canExceedEnchant() && !item.isAmplified() && item.getEnchantLevel() >= item.getMaxEnchantLevel();
	}

	public static boolean canRetune(Item item) {
		if (item == null || item.getItemTemplate() == null) return false;
		return !item.isEquipped() && item.isIdentified() && item.getItemTemplate().canTune();
	}

	private static boolean isEligibleGear(Item item) {
		return canEnchant(item) || canTemper(item) || canManastone(item) || canAmplify(item) || canRetune(item);
	}

	private static List<String> availableModes(Item item) {
		List<String> modes = new ArrayList<>();
		if (item == null) return modes;
		if (canEnchant(item)) modes.add("ENCHANT");
		if (canTemper(item)) modes.add("TEMPER");
		if (canManastone(item)) modes.add("MANASTONE");
		if (canAmplify(item)) modes.add("AMPLIFY");
		if (canRetune(item)) modes.add("RETUNE");
		return modes;
	}

	private static String defaultMode(Item item) {
		if (canEnchant(item)) return "ENCHANT";
		if (canTemper(item)) return "TEMPER";
		if (canManastone(item)) return "MANASTONE";
		if (canAmplify(item)) return "AMPLIFY";
		return "RETUNE";
	}

	private static String resolveMode(Item item, String reqMode) {
		if (item == null) return "ENCHANT";
		List<String> modes = availableModes(item);
		if (reqMode != null && modes.contains(reqMode)) return reqMode;
		return defaultMode(item);
	}

	private static int maxLevel(Item item, String mode) {
		if ("TEMPER".equals(mode)) return item.getItemTemplate().getMaxTampering();
		if ("MANASTONE".equals(mode)) return Math.max(0, item.getSockets(false));
		if ("RETUNE".equals(mode)) return Math.max(0, item.getItemTemplate().getMaxTuneCount());
		if ("AMPLIFY".equals(mode)) return 1;
		if (item.isAmplified()) return HARD_MAX_ENCHANT;
		return Math.min(HARD_MAX_ENCHANT, item.getMaxEnchantLevel());
	}

	private static boolean isAmplifyStoneId(int itemId) {
		return itemId == 166500002 || itemId == 166500005;
	}

	private static boolean isRetuneScrollFor(Item scroll, Item target) {
		if (scroll == null || target == null || scroll.getItemTemplate() == null || scroll.getItemCount() <= 0) return false;
		if (scroll.getItemTemplate().getActions() == null) return false;
		TuningAction ta = scroll.getItemTemplate().getActions().getTuningAction();
		if (ta == null) return false;
		if (ta.getTarget() == UseTarget.WEAPON && !target.getItemTemplate().isWeapon()) return false;
		if (ta.getTarget() == UseTarget.ARMOR && !target.getItemTemplate().isArmor()) return false;
		if (target.getItemTemplate().getLevel() > scroll.getItemTemplate().getLevel()) return false;
		return ta.isShouldNotReduceTuneCount() || target.getTuneCount() < target.getItemTemplate().getMaxTuneCount();
	}

	private static boolean isStoneFor(Item item, String mode, Item target) {
		if (item == null || item.getItemTemplate() == null || item.getItemCount() <= 0) return false;
		if ("TEMPER".equals(mode)) {
			return item.getItemTemplate().getItemGroup() == ItemGroup.TAMPERING;
		}
		if ("MANASTONE".equals(mode)) {
			if (target == null) return false;
			int msPrefix = item.getItemTemplate().getTemplateId() / 1_000_000;
			if (msPrefix != 167) return false;
			int slotLevel = (int) (10 * Math.ceil((target.getItemTemplate().getLevel() + 10) / 10d));
			return item.getItemTemplate().getLevel() <= slotLevel;
		}
		if ("AMPLIFY".equals(mode)) {
			return isAmplifyStoneId(item.getItemId());
		}
		if ("RETUNE".equals(mode)) {
			return isRetuneScrollFor(item, target);
		}
		if (item.getItemTemplate().getItemGroup() != ItemGroup.ENCHANTMENT) return false;
		if (target != null && target.isAmplified()) {
			try {
				return EnchantmentStone.getByItemId(item.getItemId()) == EnchantmentStone.OMEGA;
			} catch (IllegalArgumentException e) {
				return false;
			}
		}
		return true;
	}

	private static float manastoneChance(Player player, Item target, Item manastone) {
		int stoneCount = target.getItemStones().size();
		int slotLevel = (int) (10 * Math.ceil((target.getItemTemplate().getLevel() + 10) / 10d));
		int stoneLevel = manastone.getItemTemplate().getLevel();
		float chance = Rates.get(player, RatesConfig.MANASTONE_CHANCES);
		if (manastone.getItemTemplate().getItemQuality().getQualityId() >= ItemQuality.RARE.getQualityId()) {
			chance *= 0.8f;
		}
		float socketDiff = stoneCount * 1.25f + 1.75f;
		chance += (slotLevel - stoneLevel) / socketDiff;
		return Math.max(5.0f, Math.min(MAX_CHANCE, chance));
	}

	/** Zero-DB fingerprint of a player's live gear, materials, and Kinah for instant auto-sync. */
	public static String bagSignature(Player p) {
		long h = 1469598103934665603L;
		h = mix(h, p.getInventory().getKinah());
		for (Item i : p.getEquipment().getEquippedItems()) {
			h = mix(h, i.getObjectId());
			h = mix(h, i.getEnchantLevel());
			h = mix(h, i.getTempering());
			h = mix(h, i.isAmplified() ? 1 : 0);
			h = mix(h, i.getItemStones().size());
		}
		for (Item i : p.getInventory().getItems()) {
			int id = i.getItemId();
			int prefix = id / 1_000_000;
			if (isEligibleGear(i) || prefix == 166 || prefix == 167 || (i.getItemTemplate().getActions() != null && i.getItemTemplate().getActions().getTuningAction() != null)) {
				h = mix(h, i.getObjectId());
				h = mix(h, id);
				h = mix(h, i.getItemCount());
				h = mix(h, i.getEnchantLevel());
				h = mix(h, i.getTempering());
				h = mix(h, i.isAmplified() ? 1 : 0);
				h = mix(h, i.getItemStones().size());
				h = mix(h, i.getTuneCount());
			}
		}
		return Long.toHexString(h);
	}

	private static long mix(long h, long v) {
		return (h ^ v) * 1099511628211L;
	}

	/** Full state snapshot for the compact native Enhancement Altar window. */
	public static Map<String, Object> snapshot(Player p, int selectedObjectId, int selectedStoneId, String tab, String reqMode) throws SQLException {
		return snapshot(p, selectedObjectId, selectedStoneId, 0, tab, reqMode);
	}

	public static Map<String, Object> snapshot(Player p, int selectedObjectId, int selectedStoneId, int selectedSuppId, String tab, String reqMode) throws SQLException {
		if (!ready) throw new IllegalStateException("Enhancement system is unavailable.");
		int accountId = p.getAccount().getId();
		boolean bagTab = "bag".equals(tab);
		List<Item> candidates = new ArrayList<>();
		if (bagTab) {
			for (Item i : p.getInventory().getItems()) {
				if (!i.isEquipped() && isEligibleGear(i)) candidates.add(i);
			}
		} else {
			for (Item i : p.getEquipment().getEquippedItems()) {
				if (isEligibleGear(i)) candidates.add(i);
			}
		}
		candidates.sort(Comparator.comparingInt(Item::getItemId).thenComparingInt(Item::getObjectId));

		Item selected = null;
		if (selectedObjectId > 0) {
			for (Item i : candidates) {
				if (i.getObjectId() == selectedObjectId) { selected = i; break; }
			}
			if (selected == null) {
				Item other = p.getEquipment().getEquippedItemByObjId(selectedObjectId);
				if (other == null) other = p.getInventory().getItemByObjId(selectedObjectId);
				if (other != null && isEligibleGear(other)) selected = other;
			}
		}
		if (selected == null && !candidates.isEmpty()) selected = candidates.getFirst();

		String mode = resolveMode(selected, reqMode);
		List<Item> stones = new ArrayList<>();
		for (Item i : p.getInventory().getItems()) {
			if (isStoneFor(i, mode, selected)) stones.add(i);
		}
		// Deduplicate stackables by templateId for clean stone cycling.
		Map<Integer, long[]> stoneCounts = new LinkedHashMap<>();
		Map<Integer, Item> stoneSample = new LinkedHashMap<>();
		for (Item s : stones) {
			stoneCounts.computeIfAbsent(s.getItemId(), k -> new long[1])[0] += s.getItemCount();
			stoneSample.putIfAbsent(s.getItemId(), s);
		}
		List<Map<String, Object>> stoneList = new ArrayList<>();
		for (var e : stoneSample.entrySet()) {
			Item s = e.getValue();
			stoneList.add(Map.of(
				"itemId", s.getItemId(),
				"name", s.getItemName(),
				"count", stoneCounts.get(s.getItemId())[0]
			));
		}
		stoneList.sort(Comparator.comparingInt(m -> (int) m.get("itemId")));
		Item chosenStone = selectedStoneId > 0 ? stoneSample.get(selectedStoneId) : null;
		if (chosenStone == null && !stoneList.isEmpty()) {
			chosenStone = stoneSample.get((int) stoneList.getFirst().get("itemId"));
		}

		// Authentic Aion Supplements (166100000+) or Amplification secondary material.
		Map<Integer, long[]> suppCounts = new LinkedHashMap<>();
		Map<Integer, Item> suppSample = new LinkedHashMap<>();
		for (Item i : p.getInventory().getItems()) {
			if (isSupplementFor(i, mode, selected)) {
				suppCounts.computeIfAbsent(i.getItemId(), k -> new long[1])[0] += i.getItemCount();
				suppSample.putIfAbsent(i.getItemId(), i);
			}
		}
		int reqSupp = requiredSupplements(chosenStone, selected, mode);
		List<Map<String, Object>> suppList = new ArrayList<>();
		for (var e : suppSample.entrySet()) {
			Item s = e.getValue();
			suppList.add(Map.of(
				"itemId", s.getItemId(),
				"name", s.getItemName(),
				"count", suppCounts.get(s.getItemId())[0],
				"bonus", "AMPLIFY".equals(mode) ? 0.0f : Math.round(supplementBonus(s) * 10.0f) / 10.0f
			));
		}
		suppList.sort(Comparator.comparingInt(m -> (int) m.get("itemId")));
		Item chosenSupp = selectedSuppId > 0 ? suppSample.get(selectedSuppId) : null;
		if (chosenSupp == null && "AMPLIFY".equals(mode) && !suppList.isEmpty()) {
			chosenSupp = suppSample.get((int) suppList.getFirst().get("itemId"));
		}
		if (chosenSupp != null && suppCounts.get(chosenSupp.getItemId())[0] < reqSupp) {
			chosenSupp = null;
		}

		try (Connection c = DatabaseFactory.getConnection()) {
			AccountState acct = loadAccountState(c, accountId);
			List<Map<String, Object>> gearViews = new ArrayList<>(candidates.size());
			for (Item i : candidates) {
				String m = defaultMode(i);
				int lv = "TEMPER".equals(m) ? i.getTempering() : i.getEnchantLevel();
				gearViews.add(Map.of(
					"objId", i.getObjectId(),
					"itemId", i.getItemId(),
					"name", i.getItemName(),
					"level", lv,
					"maxLevel", maxLevel(i, m),
					"mode", m,
					"tier", tierBadge(m, lv),
					"quality", i.getItemTemplate().getItemQuality().name()
				));
			}

			Map<String, Object> selView = null;
			if (selected != null) {
				List<String> modes = availableModes(selected);
				int max = maxLevel(selected, mode);
				int cur = switch (mode) {
					case "TEMPER" -> selected.getTempering();
					case "MANASTONE" -> selected.getItemStones().size();
					case "RETUNE" -> selected.getTuneCount();
					case "AMPLIFY" -> selected.isAmplified() ? 1 : 0;
					default -> selected.getEnchantLevel();
				};
				boolean extraMode = "MANASTONE".equals(mode) || "AMPLIFY".equals(mode) || "RETUNE".equals(mode);
				int pity = extraMode ? 0 : loadPity(c, selected.getObjectId());
				int pMax = extraMode ? 1 : pityMax(mode, cur);
				float base, withStacks, suppBonusVal = 0.0f, chance, stackBonusVal = 0.0f;
				long cCost = 0L;
				boolean canCron = false;
				String risk, tierLbl, nextTierLbl;

				if ("MANASTONE".equals(mode)) {
					base = chosenStone == null ? 0.0f : manastoneChance(p, selected, chosenStone);
					suppBonusVal = chosenSupp != null ? supplementBonus(chosenSupp) : 0.0f;
					chance = chosenStone == null ? 0.0f : Math.min(MAX_CHANCE, base + suppBonusVal);
					tierLbl = "SOCKETS";
					nextTierLbl = cur + "/" + max;
					risk = "Consumes manastone only";
				} else if ("AMPLIFY".equals(mode)) {
					boolean hasTwo = chosenStone != null && chosenSupp != null && (chosenStone.getObjectId() != chosenSupp.getObjectId() || stoneCounts.get(chosenStone.getItemId())[0] >= 2);
					base = hasTwo ? 100.0f : 0.0f;
					chance = base;
					tierLbl = selected.isAmplified() ? "AMPLIFIED" : "BREAKTHROUGH";
					nextTierLbl = "AMPLIFIED (+25)";
					risk = "100% Guaranteed unlock";
				} else if ("RETUNE".equals(mode)) {
					base = chosenStone != null ? 100.0f : 0.0f;
					chance = base;
					tierLbl = "RETUNE";
					nextTierLbl = selected.getItemTemplate().getMaxTuneCount() > 0 ? (cur + "/" + max) : "ATTR ONLY";
					risk = "Opens Keep/Change dialog";
				} else {
					base = baseChance(p, selected, mode, chosenStone);
					withStacks = applyFailstack(base, acct.failstack(), pity, pMax);
					suppBonusVal = chosenSupp != null && pity < pMax ? supplementBonus(chosenSupp) : 0.0f;
					chance = Math.min(MAX_CHANCE, withStacks + suppBonusVal);
					if (base >= 100.0f || pity >= pMax) chance = 100.0f;
					stackBonusVal = Math.max(0.0f, (pity >= pMax ? 100.0f : withStacks) - base);
					cCost = cronCost(selected, mode);
					canCron = cCost > 0 && acct.cronEnabled();
					tierLbl = tierBadge(mode, cur);
					nextTierLbl = cur < max ? tierBadge(mode, cur + 1) : "MAX";
					risk = riskLabel(selected, mode, canCron);
				}

				boolean atMax = switch (mode) {
					case "RETUNE" -> selected.getItemTemplate().getMaxTuneCount() > 0 && cur >= max && stoneList.isEmpty();
					default -> cur >= max;
				};
				selView = new LinkedHashMap<>();
				selView.put("objId", selected.getObjectId());
				selView.put("itemId", selected.getItemId());
				selView.put("name", selected.getItemName());
				selView.put("mode", mode);
				selView.put("modes", modes);
				selView.put("level", cur);
				selView.put("maxLevel", max);
				selView.put("atMax", atMax);
				selView.put("tier", tierLbl);
				selView.put("nextTier", nextTierLbl);
				selView.put("quality", selected.getItemTemplate().getItemQuality().name());
				selView.put("pity", pity);
				selView.put("pityMax", pMax);
				selView.put("guaranteed", !extraMode && pity >= pMax && cur < max);
				selView.put("baseChance", Math.round(base * 10.0f) / 10.0f);
				selView.put("stackBonus", Math.round(stackBonusVal * 10.0f) / 10.0f);
				selView.put("suppBonus", Math.round(suppBonusVal * 10.0f) / 10.0f);
				selView.put("chance", Math.round(chance * 10.0f) / 10.0f);
				selView.put("cronCost", cCost);
				selView.put("risk", risk);
				selView.put("canEnchant", canEnchant(selected));
				selView.put("canTemper", canTemper(selected));
				selView.put("amplified", selected.isAmplified());
				selView.put("stoneId", chosenStone == null ? 0 : chosenStone.getItemId());
				selView.put("stoneName", chosenStone == null ? "No stone in bag" : chosenStone.getItemName());
				selView.put("stoneCount", chosenStone == null ? 0L : stoneCounts.get(chosenStone.getItemId())[0]);
				selView.put("suppId", chosenSupp == null ? 0 : chosenSupp.getItemId());
				selView.put("suppName", chosenSupp == null ? ("AMPLIFY".equals(mode) ? "Select dup/stone" : "None (optional)") : chosenSupp.getItemName());
				selView.put("suppCount", chosenSupp == null ? 0L : suppCounts.get(chosenSupp.getItemId())[0]);
				selView.put("suppReq", reqSupp);
				selView.put("plume", selected.getItemTemplate().getItemGroup() == ItemGroup.PLUME);

				// Live Enhancement Rates table across levels for Enchant/Temper modes.
				List<Map<String, Object>> rateTable = new ArrayList<>();
				if (!extraMode) {
					int tblMax = Math.min(max, "TEMPER".equals(mode) ? 10 : 20);
					for (int lv = 0; lv < tblMax; lv++) {
						float b = baseChanceAtLevel(p, selected, mode, chosenStone, lv);
						float ws = applyFailstack(b, acct.failstack(), 0, pityMax(mode, lv));
						rateTable.add(Map.of(
							"from", lv,
							"to", lv + 1,
							"tier", tierBadge(mode, lv + 1),
							"base", Math.round(b * 10.0f) / 10.0f,
							"rate", Math.round(ws * 10.0f) / 10.0f,
							"pity", pityMax(mode, lv),
							"safe", "TEMPER".equals(mode) ? lv == 0 : lv < SAFE_ENCHANT_LEVEL
						));
					}
				}
				selView.put("rateTable", rateTable);
			}

			List<Map<String, Object>> valks = new ArrayList<>();
			for (ValksEntry v : loadValks(c, accountId)) {
				valks.add(Map.of("id", v.id(), "stacks", v.stacks(), "label", v.label()));
			}
			List<Map<String, Object>> history = loadHistory(c, accountId, 6);

			Map<String, Object> out = new LinkedHashMap<>();
			out.put("player", p.getName());
			out.put("kinah", p.getInventory().getKinah());
			out.put("failstack", acct.failstack());
			out.put("cronEnabled", acct.cronEnabled());
			out.put("tab", bagTab ? "bag" : "equipped");
			out.put("gear", gearViews);
			out.put("stones", stoneList);
			out.put("supplements", suppList);
			out.put("selected", selView);
			out.put("valks", valks);
			out.put("history", history);
			out.put("maxValks", MAX_VALKS_SLOTS);
			out.put("cfgBaseEnchant", Math.round(Rates.get(p, RatesConfig.ENCHANTMENT_STONE_BASE_CHANCES) * 10.0f) / 10.0f);
			out.put("cfgAmplified", Math.round(Rates.get(p, RatesConfig.ENCHANTMENT_STONE_AMPLIFIED_CHANCES) * 10.0f) / 10.0f);
			out.put("cfgTemper", Math.round(Rates.get(p, RatesConfig.TEMPERING_CHANCES) * 10.0f) / 10.0f);
			out.put("maxChance", MAX_CHANCE);
			out.put("softcapChance", SOFTCAP_CHANCE);
			out.put("sig", bagSignature(p));
			return out;
		}
	}

	/** Executes an instant Enhancement action from the native window. */
	public static String action(Player p, Map<String, String> a) throws SQLException {
		if (!ready) throw new IllegalStateException("Enhancement system is unavailable.");
		Object guard = p.getClientConnection();
		if (guard == null) throw new IllegalArgumentException("Log in to use Enhancement.");
		synchronized (guard) {
			if (World.getInstance().getPlayer(p.getObjectId()) != p || p.isDead() || p.isTrading() || GameServer.isShuttingDownSoon()) {
				throw new IllegalArgumentException("Enhancement is unavailable during trade, death, or shutdown.");
			}
			String act = a.getOrDefault("action", "");
			int accountId = p.getAccount().getId();
			return switch (act) {
				case "toggleCron", "toggleWard" -> toggleCron(accountId);
				case "storeValks", "storeBlessing" -> storeValks(accountId);
				case "applyValks", "applyBlessing" -> applyValks(accountId, parseLong(a.get("valksId"), 0));
				case "enhance" -> enhanceInstant(p, parseInt(a.get("objId"), 0), parseInt(a.get("stoneId"), 0), parseInt(a.get("suppId"), 0), a.getOrDefault("mode", ""));
				default -> throw new IllegalArgumentException("Unknown enhancement action.");
			};
		}
	}

	private static String toggleCron(int accountId) throws SQLException {
		try (Connection c = DatabaseFactory.getConnection()) {
			c.setAutoCommit(false);
			AccountState st = loadAccountStateForUpdate(c, accountId);
			boolean next = !st.cronEnabled();
			saveAccountState(c, accountId, st.failstack(), next);
			c.commit();
			return next ? "Empyrean Ward enabled (prevents downgrade & break)." : "Empyrean Ward disabled.";
		}
	}

	private static String storeValks(int accountId) throws SQLException {
		try (Connection c = DatabaseFactory.getConnection()) {
			c.setAutoCommit(false);
			AccountState st = loadAccountStateForUpdate(c, accountId);
			if (st.failstack() <= 0) {
				throw new IllegalArgumentException("You need at least +1 Blessing Stack to store.");
			}
			List<ValksEntry> existing = loadValks(c, accountId);
			if (existing.size() >= MAX_VALKS_SLOTS) {
				throw new IllegalArgumentException("Stored Blessings bank is full (" + MAX_VALKS_SLOTS + " slots).");
			}
			try (PreparedStatement s = c.prepareStatement("INSERT INTO bdo_enhance_valks(account_id,stacks,label,created_at) VALUES(?,?,?,?)")) {
				s.setInt(1, accountId);
				s.setInt(2, st.failstack());
				s.setString(3, "Blessing +" + st.failstack());
				s.setLong(4, System.currentTimeMillis());
				s.executeUpdate();
			}
			saveAccountState(c, accountId, 0, st.cronEnabled());
			c.commit();
			return "Stored +" + st.failstack() + " Blessing Stacks.";
		}
	}

	private static String applyValks(int accountId, long valksId) throws SQLException {
		if (valksId <= 0) throw new IllegalArgumentException("Select a Stored Blessing stack.");
		try (Connection c = DatabaseFactory.getConnection()) {
			c.setAutoCommit(false);
			AccountState st = loadAccountStateForUpdate(c, accountId);
			if (st.failstack() > 0) {
				throw new IllegalArgumentException("Store or use your current +" + st.failstack() + " Blessing Stacks first.");
			}
			int stacks;
			try (PreparedStatement s = c.prepareStatement("SELECT stacks FROM bdo_enhance_valks WHERE id=? AND account_id=? FOR UPDATE")) {
				s.setLong(1, valksId);
				s.setInt(2, accountId);
				try (ResultSet r = s.executeQuery()) {
					if (!r.next()) throw new IllegalArgumentException("Stored Blessing not found.");
					stacks = r.getInt(1);
				}
			}
			try (PreparedStatement s = c.prepareStatement("DELETE FROM bdo_enhance_valks WHERE id=? AND account_id=?")) {
				s.setLong(1, valksId);
				s.setInt(2, accountId);
				s.executeUpdate();
			}
			saveAccountState(c, accountId, stacks, st.cronEnabled());
			c.commit();
			return "Applied Stored Blessing (+" + stacks + " stacks).";
		}
	}

	private static String enhanceInstant(Player p, int objId, int stoneItemId, int suppItemId, String reqMode) throws SQLException {
		if (objId <= 0) throw new IllegalArgumentException("Select an item to enhance.");
		Item target = p.getEquipment().getEquippedItemByObjId(objId);
		if (target == null) target = p.getInventory().getItemByObjId(objId);
		if (target == null || !isEligibleGear(target)) {
			throw new IllegalArgumentException("Selected item is no longer available.");
		}
		String mode = resolveMode(target, reqMode);
		if ("MANASTONE".equals(mode)) {
			return socketManastoneInstant(p, target, stoneItemId, suppItemId);
		}
		if ("AMPLIFY".equals(mode)) {
			return amplifyInstant(p, target, stoneItemId, suppItemId);
		}
		if ("RETUNE".equals(mode)) {
			return retuneInstant(p, target, stoneItemId);
		}
		int fromLevel = "TEMPER".equals(mode) ? target.getTempering() : target.getEnchantLevel();
		int max = maxLevel(target, mode);
		if (fromLevel >= max) {
			throw new IllegalArgumentException(target.getItemName() + " is already at maximum level (+" + max + ").");
		}
		Item stone = null;
		for (Item i : p.getInventory().getItems()) {
			if (i.getItemId() == stoneItemId && isStoneFor(i, mode, target)) { stone = i; break; }
		}
		if (stone == null && stoneItemId == 0) {
			for (Item i : p.getInventory().getItems()) {
				if (isStoneFor(i, mode, target)) { stone = i; break; }
			}
		}
		if (stone == null) {
			throw new IllegalArgumentException("TEMPER".equals(mode)
				? "You need a Tempering Solution in your inventory."
				: "You need a matching Enchantment Stone in your inventory.");
		}

		int accountId = p.getAccount().getId();
		boolean guaranteed, useCron, success, cronSaved = false, destroyed = false;
		long cronPaid = 0L;
		int fsBefore, pityBefore, pMax, toLevel, nextFs, nextPity;
		float chance;

		try (Connection c = DatabaseFactory.getConnection()) {
			c.setAutoCommit(false);
			AccountState acct = loadAccountStateForUpdate(c, accountId);
			fsBefore = acct.failstack();
			pityBefore = loadPity(c, target.getObjectId());
			pMax = pityMax(mode, fromLevel);
			long cCost = cronCost(target, mode);
			useCron = acct.cronEnabled() && cCost > 0L;
			if (useCron && p.getInventory().getKinah() < cCost) {
				throw new IllegalArgumentException("Not enough Kinah for Empyrean Ward (" + String.format(Locale.US, "%,d", cCost) + " Kinah).");
			}
			float base = baseChance(p, target, mode, stone);
			guaranteed = pityBefore >= pMax;
			chance = applyFailstack(base, fsBefore, pityBefore, pMax);

			// Consume optional authentic Aion Supplements when selected and not already guaranteed.
			float suppAdd = 0.0f;
			int reqSupp = requiredSupplements(stone, target, mode);
			if (suppItemId > 0 && !guaranteed) {
				Item suppItem = null;
				for (Item i : p.getInventory().getItems()) {
					if (i.getItemId() == suppItemId && isSupplementFor(i, mode, target)) { suppItem = i; break; }
				}
				if (suppItem != null && p.getInventory().getItemCountByItemId(suppItemId) >= reqSupp) {
					if (p.getInventory().decreaseByItemId(suppItemId, reqSupp)) {
						suppAdd = supplementBonus(suppItem);
						chance = Math.min(MAX_CHANCE, chance + suppAdd);
					}
				}
			}

			if (!p.getInventory().decreaseByObjectId(stone.getObjectId(), 1)) {
				throw new IllegalArgumentException("Material could not be consumed.");
			}
			if (useCron) {
				if (!p.getInventory().tryDecreaseKinah(cCost)) {
					throw new IllegalArgumentException("Not enough Kinah for Empyrean Ward.");
				}
				cronPaid = cCost;
			}

			success = guaranteed || Rnd.chance() < chance;
			toLevel = fromLevel;

			if ("TEMPER".equals(mode)) {
				if (success) {
					toLevel = fromLevel + 1;
					TamperingAction.setTemperingLevel(target, p, toLevel);
					nextFs = 0;
					nextPity = 0;
					PacketSendUtility.sendPacket(p, SM_SYSTEM_MESSAGE.STR_MSG_ITEM_AUTHORIZE_SUCCEEDED(target.getL10n(), toLevel));
					if (CustomConfig.ENABLE_ENCHANT_ANNOUNCE && toLevel == 10) {
						PacketSendUtility.broadcastToWorld(
							SM_SYSTEM_MESSAGE.STR_MSG_ITEM_AUTHORIZE_SUCCEEDED_MAX(p.getName(), target.getItemTemplate().getL10n(), toLevel),
							Predicates.Players.sameRace(p));
					}
				} else if (useCron) {
					cronSaved = true;
					toLevel = fromLevel;
					nextFs = fsBefore;
					nextPity = pityBefore + 1;
				} else {
					nextFs = fsBefore + failstackGain(mode, fromLevel);
					nextPity = pityBefore + 1;
					if (target.getItemTemplate().getItemGroup() == ItemGroup.PLUME) {
						destroyed = true;
						toLevel = 0;
						if (target.isEquipped()) p.getEquipment().decreaseEquippedItemCount(target.getObjectId(), 1);
						else p.getInventory().decreaseByObjectId(target.getObjectId(), 1);
						PacketSendUtility.sendPacket(p, SM_SYSTEM_MESSAGE.STR_MSG_ITEM_AUTHORIZE_FAILED_TSHIRT(target.getL10n()));
					} else {
						toLevel = 0;
						TamperingAction.setTemperingLevel(target, p, 0);
						PacketSendUtility.sendPacket(p, SM_SYSTEM_MESSAGE.STR_MSG_ITEM_AUTHORIZE_FAILED(target.getL10n()));
					}
				}
			} else {
				if (success) {
					toLevel = Math.min(max, fromLevel + 1);
					EnchantService.setEnchantLevel(p, target, toLevel);
					nextFs = 0;
					nextPity = 0;
					PacketSendUtility.sendPacket(p, SM_SYSTEM_MESSAGE.STR_MSG_ENCHANT_ITEM_SUCCEED_NEW(target.getL10n(), toLevel));
					if (CustomConfig.ENABLE_ENCHANT_ANNOUNCE && (toLevel == 15 || toLevel == 20)) {
						PacketSendUtility.broadcastToWorld(
							toLevel == 15
								? SM_SYSTEM_MESSAGE.STR_MSG_ENCHANT_ITEM_SUCCEEDED_15(p.getName(), target.getItemTemplate().getL10n())
								: SM_SYSTEM_MESSAGE.STR_MSG_ENCHANT_ITEM_SUCCEEDED_20(p.getName(), target.getItemTemplate().getL10n()),
							Predicates.Players.sameRace(p));
					}
				} else if (useCron) {
					cronSaved = true;
					toLevel = fromLevel;
					nextFs = fsBefore;
					nextPity = pityBefore + 1;
				} else {
					nextFs = fsBefore + failstackGain(mode, fromLevel);
					nextPity = pityBefore + 1;
					if (fromLevel <= SAFE_ENCHANT_LEVEL) {
						toLevel = fromLevel;
					} else if (target.getItemTemplate().getEnchantType() > 0 && fromLevel >= target.getMaxEnchantLevel() && !target.isAmplified()) {
						destroyed = true;
						toLevel = 0;
						if (target.isEquipped()) p.getEquipment().decreaseEquippedItemCount(target.getObjectId(), 1);
						else p.getInventory().decreaseByObjectId(target.getObjectId(), 1);
						PacketSendUtility.sendPacket(p, SM_SYSTEM_MESSAGE.STR_MSG_ENCHANT_TYPE1_ENCHANT_FAIL(target.getL10n()));
					} else {
						toLevel = fromLevel - 1;
						EnchantService.setEnchantLevel(p, target, toLevel);
					}
					PacketSendUtility.sendPacket(p, SM_SYSTEM_MESSAGE.STR_ENCHANT_ITEM_FAILED(target.getL10n()));
				}
			}

			saveAccountState(c, accountId, nextFs, acct.cronEnabled());
			if (destroyed || success) deletePity(c, target.getObjectId());
			else savePity(c, target.getObjectId(), nextPity);
			String outcome = destroyed ? "DESTROYED" : guaranteed && success ? "PITY_SUCCESS" : success ? "SUCCESS" : cronSaved ? "WARD_SAVED" : toLevel < fromLevel ? "DOWNGRADED" : "FAILED";
			insertLog(c, accountId, p.getObjectId(), target.getObjectId(), target.getItemId(), mode,
				fromLevel, toLevel, outcome, fsBefore, Math.round(chance * 100.0f), useCron, cronPaid);
			c.commit();

			if (destroyed) {
				return "FAILED! " + target.getItemName() + " was destroyed. (+" + (nextFs - fsBefore) + " stacks)";
			}
			if (guaranteed && success) {
				return "GUARANTEED! " + target.getItemName() + " reached +" + toLevel + " [" + tierBadge(mode, toLevel) + "]!";
			}
			if (success) {
				return "SUCCESS! " + target.getItemName() + " reached +" + toLevel + " [" + tierBadge(mode, toLevel) + "]!";
			}
			if (cronSaved) {
				return "WARD SAVED! Kept +" + toLevel + " [" + tierBadge(mode, toLevel) + "]. Guarantee " + nextPity + "/" + pMax;
			}
			if (toLevel < fromLevel) {
				return "FAILED! Downgraded +" + fromLevel + " -> +" + toLevel + " [" + tierBadge(mode, toLevel) + "]. (+" + (nextFs - fsBefore) + " stacks)";
			}
			return "FAILED (Safe)! Kept +" + toLevel + ". (+" + (nextFs - fsBefore) + " stacks, Guarantee " + nextPity + "/" + pMax + ")";
		}
	}

	private static String socketManastoneInstant(Player p, Item target, int stoneItemId, int suppItemId) {
		if (!canManastone(target)) throw new IllegalArgumentException("This item has no manastone sockets.");
		int maxSockets = target.getSockets(false);
		if (target.getItemStones().size() >= maxSockets) {
			throw new IllegalArgumentException("All manastone sockets are already filled (" + maxSockets + "/" + maxSockets + ").");
		}
		Item stone = null;
		for (Item i : p.getInventory().getItems()) {
			if (i.getItemId() == stoneItemId && isStoneFor(i, "MANASTONE", target)) { stone = i; break; }
		}
		if (stone == null) throw new IllegalArgumentException("Select a valid Manastone from your inventory.");
		Item supp = null;
		if (suppItemId > 0) {
			int req = requiredSupplements(stone, target, "MANASTONE");
			for (Item i : p.getInventory().getItems()) {
				if (i.getItemId() == suppItemId && isSupplementFor(i, "MANASTONE", target) && p.getInventory().getItemCountByItemId(suppItemId) >= req) {
					supp = i;
					break;
				}
			}
		}
		boolean ok = EnchantService.socketManastone(p, stone, target, supp, 1);
		EnchantService.socketManastoneAct(p, stone, target, supp, 1, ok);
		return ok
			? "SUCCESS! Socketed " + stone.getItemName() + " (" + target.getItemStones().size() + "/" + maxSockets + ")."
			: "FAILED! " + stone.getItemName() + " shattered.";
	}

	private static String amplifyInstant(Player p, Item target, int toolItemId, int materialItemId) {
		if (!canAmplify(target)) {
			throw new IllegalArgumentException("Item must be at max enchant level and able to be amplified.");
		}
		Item tool = null;
		for (Item i : p.getInventory().getItems()) {
			if (i.getItemId() == toolItemId && isAmplifyStoneId(i.getItemId())) { tool = i; break; }
		}
		if (tool == null) throw new IllegalArgumentException("You need an Amplification Stone (166500002 / 166500005).");
		Item material = null;
		for (Item i : p.getInventory().getItems()) {
			if (i.getObjectId() == target.getObjectId() || i.isEquipped()) continue;
			if (i.getItemId() == materialItemId && (i.getItemId() == target.getItemId() || isAmplifyStoneId(i.getItemId()))) {
				if (i.getObjectId() != tool.getObjectId() || i.getItemCount() >= 2) { material = i; break; }
			}
		}
		if (material == null) {
			throw new IllegalArgumentException("Select a second Amplification Stone or duplicate item in the right socket.");
		}
		EnchantService.amplifyItem(p, target.getObjectId(), material.getObjectId(), tool.getObjectId());
		return target.isAmplified()
			? "SUCCESS! " + target.getItemName() + " is now Amplified (up to +25)!"
			: "FAILED! Amplification requirements were not met.";
	}

	private static String retuneInstant(Player p, Item target, int scrollItemId) {
		if (!canRetune(target)) {
			throw new IllegalArgumentException("Unequip the item first — Aion retuning only works on inventory items.");
		}
		Item scroll = null;
		for (Item i : p.getInventory().getItems()) {
			if (i.getItemId() == scrollItemId && isRetuneScrollFor(i, target)) { scroll = i; break; }
		}
		if (scroll == null) throw new IllegalArgumentException("You need a matching Retuning Scroll in your inventory.");
		TuningAction ta = scroll.getItemTemplate().getActions().getTuningAction();
		if (!p.getInventory().decreaseByObjectId(scroll.getObjectId(), 1)) {
			throw new IllegalArgumentException("Retuning Scroll could not be consumed.");
		}
		int newOptSockets, newEnchantBonus;
		if (ta.isShouldNotReduceTuneCount()) {
			newOptSockets = target.getOptionalSockets();
			newEnchantBonus = target.getEnchantBonus();
		} else {
			target.setTuneCount(target.getTuneCount() + 1);
			p.getInventory().setPersistentState(Persistable.PersistentState.UPDATE_REQUIRED);
			newOptSockets = Rnd.get(0, target.getItemTemplate().getOptionSlotBonus());
			newEnchantBonus = Rnd.get(0, target.getItemTemplate().getMaxEnchantBonus());
		}
		int newBonusId = TuningAction.getRandomStatBonusIdFor(target);
		PendingTuneResult pending = new PendingTuneResult(newOptSockets, newEnchantBonus, newBonusId, ta.isShouldNotReduceTuneCount());
		target.setPendingTuneResult(pending);
		PacketSendUtility.sendPacket(p, new SM_TUNE_RESULT(target, scroll.getItemId(), pending));
		PacketSendUtility.sendPacket(p, SM_SYSTEM_MESSAGE.STR_MSG_ITEM_REIDENTIFY_SUCCEED(target.getL10n()));
		return "SUCCESS! Retune rolled — choose Keep or Change in the popup.";
	}

	private static AccountState loadAccountState(Connection c, int accountId) throws SQLException {
		try (PreparedStatement s = c.prepareStatement("SELECT failstack,cron_enabled FROM bdo_enhance_state WHERE account_id=?")) {
			s.setInt(1, accountId);
			try (ResultSet r = s.executeQuery()) {
				if (r.next()) return new AccountState(r.getInt(1), r.getInt(2) != 0);
				return new AccountState(0, false);
			}
		}
	}

	private static AccountState loadAccountStateForUpdate(Connection c, int accountId) throws SQLException {
		try (PreparedStatement s = c.prepareStatement("INSERT IGNORE INTO bdo_enhance_state(account_id,failstack,cron_enabled,updated_at) VALUES(?,0,0,?)")) {
			s.setInt(1, accountId);
			s.setLong(2, System.currentTimeMillis());
			s.executeUpdate();
		}
		try (PreparedStatement s = c.prepareStatement("SELECT failstack,cron_enabled FROM bdo_enhance_state WHERE account_id=? FOR UPDATE")) {
			s.setInt(1, accountId);
			try (ResultSet r = s.executeQuery()) {
				if (r.next()) return new AccountState(r.getInt(1), r.getInt(2) != 0);
				return new AccountState(0, false);
			}
		}
	}

	private static void saveAccountState(Connection c, int accountId, int failstack, boolean cronEnabled) throws SQLException {
		try (PreparedStatement s = c.prepareStatement(
			"INSERT INTO bdo_enhance_state(account_id,failstack,cron_enabled,updated_at) VALUES(?,?,?,?) "
			+ "ON DUPLICATE KEY UPDATE failstack=VALUES(failstack),cron_enabled=VALUES(cron_enabled),updated_at=VALUES(updated_at)")) {
			s.setInt(1, accountId);
			s.setInt(2, Math.max(0, failstack));
			s.setInt(3, cronEnabled ? 1 : 0);
			s.setLong(4, System.currentTimeMillis());
			s.executeUpdate();
		}
	}

	private static int loadPity(Connection c, int objId) throws SQLException {
		try (PreparedStatement s = c.prepareStatement("SELECT pity FROM bdo_enhance_pity WHERE item_unique_id=?")) {
			s.setInt(1, objId);
			try (ResultSet r = s.executeQuery()) {
				return r.next() ? r.getInt(1) : 0;
			}
		}
	}

	private static void savePity(Connection c, int objId, int pity) throws SQLException {
		try (PreparedStatement s = c.prepareStatement(
			"INSERT INTO bdo_enhance_pity(item_unique_id,pity,updated_at) VALUES(?,?,?) "
			+ "ON DUPLICATE KEY UPDATE pity=VALUES(pity),updated_at=VALUES(updated_at)")) {
			s.setInt(1, objId);
			s.setInt(2, Math.max(0, pity));
			s.setLong(3, System.currentTimeMillis());
			s.executeUpdate();
		}
	}

	private static void deletePity(Connection c, int objId) throws SQLException {
		try (PreparedStatement s = c.prepareStatement("DELETE FROM bdo_enhance_pity WHERE item_unique_id=?")) {
			s.setInt(1, objId);
			s.executeUpdate();
		}
	}

	private static List<ValksEntry> loadValks(Connection c, int accountId) throws SQLException {
		List<ValksEntry> out = new ArrayList<>();
		try (PreparedStatement s = c.prepareStatement("SELECT id,stacks,label,created_at FROM bdo_enhance_valks WHERE account_id=? ORDER BY stacks DESC, id DESC LIMIT ?")) {
			s.setInt(1, accountId);
			s.setInt(2, MAX_VALKS_SLOTS);
			try (ResultSet r = s.executeQuery()) {
				while (r.next()) out.add(new ValksEntry(r.getLong(1), r.getInt(2), r.getString(3), r.getLong(4)));
			}
		}
		return out;
	}

	private static void insertLog(Connection c, int accountId, int playerId, int objId, int itemId, String mode,
		int fromLevel, int toLevel, String outcome, int fsUsed, int chanceBp, boolean cronUsed, long cronKinah) throws SQLException {
		try (PreparedStatement s = c.prepareStatement(
			"INSERT INTO bdo_enhance_log(account_id,player_id,item_unique_id,item_id,mode,from_level,to_level,outcome,failstack_used,chance_bp,cron_used,cron_kinah,created_at) "
			+ "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
			s.setInt(1, accountId);
			s.setInt(2, playerId);
			s.setInt(3, objId);
			s.setInt(4, itemId);
			s.setString(5, mode);
			s.setInt(6, fromLevel);
			s.setInt(7, toLevel);
			s.setString(8, outcome);
			s.setInt(9, fsUsed);
			s.setInt(10, chanceBp);
			s.setInt(11, cronUsed ? 1 : 0);
			s.setLong(12, cronKinah);
			s.setLong(13, System.currentTimeMillis());
			s.executeUpdate();
		}
	}

	private static List<Map<String, Object>> loadHistory(Connection c, int accountId, int limit) throws SQLException {
		List<Map<String, Object>> out = new ArrayList<>();
		try (PreparedStatement s = c.prepareStatement(
			"SELECT item_id,mode,from_level,to_level,outcome,failstack_used,cron_used FROM bdo_enhance_log WHERE account_id=? ORDER BY id DESC LIMIT ?")) {
			s.setInt(1, accountId);
			s.setInt(2, limit);
			try (ResultSet r = s.executeQuery()) {
				while (r.next()) {
					int itemId = r.getInt(1);
					ItemTemplate t = DataManager.ITEM_DATA.getItemTemplate(itemId);
					String name = t == null ? "Item " + itemId : t.getName();
					out.add(Map.of(
						"itemId", itemId,
						"name", name,
						"mode", r.getString(2),
						"from", r.getInt(3),
						"to", r.getInt(4),
						"outcome", r.getString(5),
						"fs", r.getInt(6),
						"cron", r.getInt(7) != 0
					));
				}
			}
		}
		return out;
	}

	private static int parseInt(String value, int fallback) {
		if (value == null || value.isBlank()) return fallback;
		try { return Integer.parseInt(value.trim()); } catch (NumberFormatException e) { return fallback; }
	}

	private static long parseLong(String value, long fallback) {
		if (value == null || value.isBlank()) return fallback;
		try { return Long.parseLong(value.trim()); } catch (NumberFormatException e) { return fallback; }
	}
}
