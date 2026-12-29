package com.aionemu.gameserver.configs.main;

import java.util.Set;

import org.quartz.CronExpression;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.aionemu.commons.configuration.Property;

public class CustomConfig {

	private static final Logger log = LoggerFactory.getLogger(CustomConfig.class);

	@Property(key = "gameserver.quests.altgard.restoration.enable", defaultValue = "true")
	public static boolean ALTGARD_QUEST_RESTORATION_ENABLE;

	@Property(key = "gameserver.quests.pandaemonium.restoration.enable", defaultValue = "true")
	public static boolean PANDAEMONIUM_QUEST_RESTORATION_ENABLE;

	@Property(key = "gameserver.quests.morheim.restoration.enable", defaultValue = "true")
	public static boolean MORHEIM_QUEST_RESTORATION_ENABLE;

	@Property(key = "gameserver.quests.beluslan.restoration.enable", defaultValue = "true")
	public static boolean BELUSLAN_QUEST_RESTORATION_ENABLE;

	@Property(key = "gameserver.quests.verteron.restoration.enable", defaultValue = "true")
	public static boolean VERTERON_QUEST_RESTORATION_ENABLE;

	/** Statue cast and the native client progress bar share this duration. */
	@Property(key = "gameserver.hotspot.teleport.cast_time_millis", defaultValue = "1000")
	public static int HOTSPOT_TELEPORT_CAST_MILLIS;

	/**
	 * Enables challenge tasks
	 */
	@Property(key = "gameserver.challenge.tasks.enabled", defaultValue = "false")
	public static boolean CHALLENGE_TASKS_ENABLED;

	/**
	 * Announce when a player successfully enchants an item to +15 or +20
	 */
	@Property(key = "gameserver.enchant.announce.enable", defaultValue = "true")
	public static boolean ENABLE_ENCHANT_ANNOUNCE;

	/**
	 * Enable speaking between factions
	 */
	@Property(key = "gameserver.chat.factions.enable", defaultValue = "false")
	public static boolean SPEAKING_BETWEEN_FACTIONS;

	/**
	 * Minimum level to use whisper
	 */
	@Property(key = "gameserver.chat.whisper.level", defaultValue = "10")
	public static int LEVEL_TO_WHISPER;

	/**
	 * Maximum number of macros per character
	 */
	@Property(key = "gameserver.macros.limit", defaultValue = "12")
	public static int MACROS_LIMIT;

	/**
	 * Time in days after which an item in broker will be unregistered (client cannot display more than 255 days)
	 */
	@Property(key = "gameserver.broker.registration_expiration_days", defaultValue = "8")
	public static int BROKER_REGISTRATION_EXPIRATION_DAYS;

	/**
	 * false retires the native NPC Broker in favour of the Central Market: Broker NPCs open the Central Market window
	 * (client side), every native Broker request is refused, generated Broker stock is not seeded and is removed at
	 * startup. Real players' listings and unpaid sales stay untouched in the database.
	 */
	@Property(key = "gameserver.broker.enabled", defaultValue = "true")
	public static boolean BROKER_ENABLED;

	/**
	 * Factions search mode
	 */
	@Property(key = "gameserver.search.factions.mode", defaultValue = "false")
	public static boolean FACTIONS_SEARCH_MODE;

	/**
	 * list gm when search players
	 */
	@Property(key = "gameserver.search.gm.list", defaultValue = "false")
	public static boolean SEARCH_GM_LIST;

	/**
	 * Minimum level to use search
	 */
	@Property(key = "gameserver.search.player.level", defaultValue = "10")
	public static int LEVEL_TO_SEARCH;

	/**
	 * Allow opposite factions to bind in enemy territories
	 */
	@Property(key = "gameserver.cross.faction.binding", defaultValue = "false")
	public static boolean ENABLE_CROSS_FACTION_BINDING;

	/**
	 * Enable second class change without quest
	 */
	@Property(key = "gameserver.simple.secondclass.enable", defaultValue = "false")
	public static boolean ENABLE_SIMPLE_2NDCLASS;

	@Property(key = "gameserver.poeta.journey.enable", defaultValue = "false")
	public static boolean ENABLE_POETA_JOURNEY;

	/**
	 * Disable chain trigger rate (chain skill with 100% success)
	 */
	@Property(key = "gameserver.skill.chain.disable_triggerrate", defaultValue = "false")
	public static boolean SKILL_CHAIN_DISABLE_TRIGGERRATE;

	/**
	 * Base Fly Time
	 */
	@Property(key = "gameserver.base.flytime", defaultValue = "60")
	public static int BASE_FLYTIME;

	@Property(key = "gameserver.friendlist.gm_restrict", defaultValue = "false")
	public static boolean FRIENDLIST_GM_RESTRICT;

	/**
	 * Friendlist size
	 */
	@Property(key = "gameserver.friendlist.size", defaultValue = "90")
	public static int FRIENDLIST_SIZE;

	/**
	 * Basic Quest limit size
	 */
	@Property(key = "gameserver.basic.questsize.limit", defaultValue = "1000")
	public static int BASIC_QUEST_SIZE_LIMIT;

	/**
	 * Total number of allowed cube expansions
	 */
	@Property(key = "gameserver.cube.expansion_limit", defaultValue = "11")
	public static int CUBE_EXPANSION_LIMIT;

	/**
	 * Optional starting inventory cube slots (0 = mode default: 189 unified, 72 legacy).
	 * Non-zero values are rounded to the nearest multiple of 9 inside 27..ceiling.
	 */
	@Property(key = "gameserver.cube.starting_slots", defaultValue = "0")
	public static int CUBE_STARTING_SLOTS;

	/**
	 * Optional maximum inventory cube slots (0 = mode default: 288 unified, 126 legacy).
	 * Non-zero values are rounded to the nearest multiple of 9 inside effectiveStart..ceiling.
	 */
	@Property(key = "gameserver.cube.max_slots", defaultValue = "0")
	public static int CUBE_MAX_SLOTS;

	/** Requires the matching 4.8 NA native inventory client patch. */
	@Property(key = "gameserver.inventory.unified", defaultValue = "false")
	public static boolean UNIFIED_INVENTORY;

	public static final int CUBE_ROW_LENGTH = 9;
	public static final int CUBE_MIN_SLOTS = 27;
	public static final int UNIFIED_INVENTORY_SLOTS = 189;
	/** Native inventory patch reserves 288 cells: 189 base plus eleven nine-slot expansions. */
	public static final int UNIFIED_INVENTORY_MAX_EXPANSIONS = 11;
	public static final int UNIFIED_INVENTORY_MAX_SLOTS = 288;
	public static final int LEGACY_INVENTORY_DEFAULT_NPC_EXPANDS = 5;
	public static final int LEGACY_INVENTORY_DEFAULT_SLOTS = 72;
	public static final int LEGACY_INVENTORY_MAX_SLOTS = 126;

	/** Legacy key retained for old settings files. Shipped native warehouses always use 360/540. */
	@Property(key = "gameserver.warehouse.expanded", defaultValue = "true")
	public static boolean EXPANDED_WAREHOUSES;

	public static final int EXPANDED_CHARACTER_WAREHOUSE_SLOTS = 360;
	public static final int EXPANDED_ACCOUNT_WAREHOUSE_SLOTS = 540;

	/**
	 * Npc Cube Expands limit size
	 */
	@Property(key = "gameserver.npcexpands.limit", defaultValue = "5")
	public static int NPC_CUBE_EXPANDS_SIZE_LIMIT;

	/** True when starting_slots or max_slots overrides the active mode defaults. */
	public static boolean hasCustomCubeSlots() {
		return CUBE_STARTING_SLOTS > 0 || CUBE_MAX_SLOTS > 0;
	}

	/** Unified mode and custom slot caps send effective total slots in itemExpands (npc=0, quest=0). */
	public static boolean usesEffectiveCubeWireEncoding() {
		return UNIFIED_INVENTORY || hasCustomCubeSlots();
	}

	public static int getCubeCeiling() {
		return UNIFIED_INVENTORY ? UNIFIED_INVENTORY_MAX_SLOTS : LEGACY_INVENTORY_MAX_SLOTS;
	}

	private static int normalizeCubeSlotCount(int raw, int min, int max) {
		int rounded = ((raw + (CUBE_ROW_LENGTH / 2)) / CUBE_ROW_LENGTH) * CUBE_ROW_LENGTH;
		return Math.max(min, Math.min(max, rounded));
	}

	public static int getEffectiveCubeStart() {
		if (CUBE_STARTING_SLOTS > 0)
			return normalizeCubeSlotCount(CUBE_STARTING_SLOTS, CUBE_MIN_SLOTS, getCubeCeiling());
		return UNIFIED_INVENTORY ? UNIFIED_INVENTORY_SLOTS : LEGACY_INVENTORY_DEFAULT_SLOTS;
	}

	public static int getEffectiveCubeMax() {
		int start = getEffectiveCubeStart();
		int ceiling = getCubeCeiling();
		if (CUBE_MAX_SLOTS > 0)
			return normalizeCubeSlotCount(CUBE_MAX_SLOTS, start, ceiling);
		return ceiling;
	}

	/** Base slot count to which DB npc_expands + quest_expands + item_expands are added. */
	public static int getCubeFormulaBase() {
		return UNIFIED_INVENTORY || CUBE_STARTING_SLOTS > 0 ? getEffectiveCubeStart() : CUBE_MIN_SLOTS;
	}

	public static int getEffectiveCubeMaxExpansions() {
		if (hasCustomCubeSlots())
			return (getEffectiveCubeMax() - getEffectiveCubeStart()) / CUBE_ROW_LENGTH;
		return UNIFIED_INVENTORY ? Math.max(0, Math.min(CUBE_EXPANSION_LIMIT, UNIFIED_INVENTORY_MAX_EXPANSIONS)) : Math.max(0, CUBE_EXPANSION_LIMIT);
	}

	/** Expansion budget measured from {@link #getCubeFormulaBase()} (includes legacy 5 starting NPC tiers when starting_slots=0). */
	public static int getEffectiveCubeMaxExpansionsFromBase() {
		if (hasCustomCubeSlots())
			return (getEffectiveCubeMax() - getCubeFormulaBase()) / CUBE_ROW_LENGTH;
		return UNIFIED_INVENTORY ? Math.max(0, Math.min(CUBE_EXPANSION_LIMIT, UNIFIED_INVENTORY_MAX_EXPANSIONS)) : Math.max(0, CUBE_EXPANSION_LIMIT);
	}

	/**
	 * Effective NPC expansion cap. When custom slot settings demand more than NPC_LIMIT + 6 expansions
	 * (4 ticket tiers + 2 wired Asmodian cube quests), allow capital/Tigraki continuation tiers so both
	 * factions can always reach effectiveMax.
	 */
	public static int getEffectiveNpcExpandLimit() {
		if (!hasCustomCubeSlots())
			return NPC_CUBE_EXPANDS_SIZE_LIMIT;
		int baseLimit = Math.max(0, NPC_CUBE_EXPANDS_SIZE_LIMIT);
		int neededFromBase = getEffectiveCubeMaxExpansionsFromBase();
		return neededFromBase > baseLimit + 6 ? neededFromBase - 6 : baseLimit;
	}

	public static int computeCubeLimit(int earnedExpansions) {
		int base = getCubeFormulaBase();
		int maxExpansions = getEffectiveCubeMaxExpansionsFromBase();
		int clampedExpansions = Math.max(0, Math.min(Math.max(0, earnedExpansions), maxExpansions));
		int limit = base + clampedExpansions * CUBE_ROW_LENGTH;
		if (hasCustomCubeSlots())
			return Math.max(getEffectiveCubeStart(), Math.min(limit, getEffectiveCubeMax()));
		return limit;
	}

	/** Soft non-destructive floor: keeps occupied items usable when max_slots is lowered. */
	public static int applyCubeOccupiedFloor(int configuredLimit, int cubeItemCount) {
		if (cubeItemCount <= 0)
			return configuredLimit;
		int ceiling = Math.max(getCubeCeiling(), configuredLimit);
		int occupiedFloor = Math.min(ceiling, ((cubeItemCount + CUBE_ROW_LENGTH - 1) / CUBE_ROW_LENGTH) * CUBE_ROW_LENGTH);
		return Math.max(configuredLimit, occupiedFloor);
	}

	public static void validate() {
		if (CUBE_STARTING_SLOTS < 0) {
			log.warn("gameserver.cube.starting_slots={} is negative; using 0 (mode default).", CUBE_STARTING_SLOTS);
			CUBE_STARTING_SLOTS = 0;
		}
		if (CUBE_MAX_SLOTS < 0) {
			log.warn("gameserver.cube.max_slots={} is negative; using 0 (mode default).", CUBE_MAX_SLOTS);
			CUBE_MAX_SLOTS = 0;
		}
		int ceiling = getCubeCeiling();
		if (CUBE_STARTING_SLOTS > 0) {
			int effectiveStart = getEffectiveCubeStart();
			if (effectiveStart != CUBE_STARTING_SLOTS)
				log.warn("gameserver.cube.starting_slots={} adjusted to {} (must be a multiple of 9 in {}..{} for {} mode).",
					CUBE_STARTING_SLOTS, effectiveStart, CUBE_MIN_SLOTS, ceiling, UNIFIED_INVENTORY ? "unified" : "legacy");
		}
		if (CUBE_MAX_SLOTS > 0) {
			int effectiveMax = getEffectiveCubeMax();
			if (effectiveMax != CUBE_MAX_SLOTS)
				log.warn("gameserver.cube.max_slots={} adjusted to {} (must be a multiple of 9 in {}..{} for {} mode).",
					CUBE_MAX_SLOTS, effectiveMax, getEffectiveCubeStart(), ceiling, UNIFIED_INVENTORY ? "unified" : "legacy");
		}
	}

	/**
	 * Enable Kinah cap
	 */
	@Property(key = "gameserver.enable.kinah.cap", defaultValue = "false")
	public static boolean ENABLE_KINAH_CAP;

	/**
	 * Kinah cap value
	 */
	@Property(key = "gameserver.kinah.cap.value", defaultValue = "999999999")
	public static long KINAH_CAP_VALUE;

	/**
	 * Enable AP cap
	 */
	@Property(key = "gameserver.enable.ap.cap", defaultValue = "false")
	public static boolean ENABLE_AP_CAP;

	/**
	 * AP cap value
	 */
	@Property(key = "gameserver.ap.cap.value", defaultValue = "1000000")
	public static long AP_CAP_VALUE;

	/**
	 * Enable no AP in mentored group.
	 */
	@Property(key = "gameserver.noap.mentor.group", defaultValue = "false")
	public static boolean MENTOR_GROUP_AP;

	/**
	 * .faction cfg
	 */
	@Property(key = "gameserver.faction.price", defaultValue = "10000")
	public static int FACTION_USE_PRICE;

	@Property(key = "gameserver.faction.cmdchannel", defaultValue = "true")
	public static boolean FACTION_CMD_CHANNEL;

	@Property(key = "gameserver.faction.chatchannels", defaultValue = "false")
	public static boolean FACTION_CHAT_CHANNEL;

	/**
	 * Time in milliseconds in which players are limited for killing one player
	 */
	@Property(key = "gameserver.pvp.dayduration", defaultValue = "86400000")
	public static long PVP_DAY_DURATION;

	/**
	 * Allowed Kills in configuered time for full AP. Move to separate config when more pvp options.
	 */
	@Property(key = "gameserver.pvp.maxkills", defaultValue = "5")
	public static int MAX_DAILY_PVP_KILLS;

	/**
	 * Add a reward to player for pvp kills
	 */
	@Property(key = "gameserver.kill.reward.enable", defaultValue = "false")
	public static boolean ENABLE_KILL_REWARD;

	/**
	 * Keep buffs when getting killed in Sanctum's Coliseum or Pandaemonium's Triniel Coliseum
	 */
	@Property(key = "gameserver.coliseum.keep_buffs", defaultValue = "false")
	public static boolean KEEP_BUFFS_IN_COLISEUM;

	/**
	 * Enable one kisk restriction
	 */
	@Property(key = "gameserver.kisk.restriction.enable", defaultValue = "true")
	public static boolean ENABLE_KISK_RESTRICTION;

	@Property(key = "gameserver.rift.enable", defaultValue = "true")
	public static boolean RIFT_ENABLED;
	@Property(key = "gameserver.rift.duration", defaultValue = "1")
	public static int RIFT_DURATION;
	@Property(key = "gameserver.rift.always_open", defaultValue = "true")
	public static boolean RIFT_ALWAYS_OPEN;
	@Property(key = "gameserver.rift.max_open_per_map", defaultValue = "0")
	public static int RIFT_MAX_OPEN_PER_MAP;
	@Property(key = "gameserver.rift.reopen_minutes", defaultValue = "5")
	public static int RIFT_REOPEN_MINUTES;
	@Property(key = "gameserver.rift.unlimited_entries", defaultValue = "false")
	public static boolean RIFT_UNLIMITED_ENTRIES;

	@Property(key = "gameserver.vortex.enable", defaultValue = "true")
	public static boolean VORTEX_ENABLED;
	@Property(key = "gameserver.vortex.brusthonin.schedule", defaultValue = "0 0 16 ? * SAT")
	public static CronExpression VORTEX_BRUSTHONIN_SCHEDULE;
	@Property(key = "gameserver.vortex.theobomos.schedule", defaultValue = "0 0 16 ? * SUN")
	public static CronExpression VORTEX_THEOBOMOS_SCHEDULE;
	@Property(key = "gameserver.vortex.duration", defaultValue = "1")
	public static int VORTEX_DURATION;

	@Property(key = "gameserver.cp.enable", defaultValue = "true")
	public static boolean CONQUEROR_AND_PROTECTOR_SYSTEM_ENABLED;
	@Property(key = "gameserver.cp.worlds", defaultValue = "210020000,210040000,210050000,210070000,220020000,220040000,220070000,220080000")
	public static Set<Integer> CONQUEROR_AND_PROTECTOR_WORLDS;
	@Property(key = "gameserver.cp.level.diff", defaultValue = "5")
	public static int CONQUEROR_AND_PROTECTOR_LEVEL_DIFF;
	@Property(key = "gameserver.cp.kills.decrease_interval_minutes", defaultValue = "10")
	public static int CONQUEROR_AND_PROTECTOR_KILLS_DECREASE_INTERVAL;
	@Property(key = "gameserver.cp.kills.decrease_count", defaultValue = "1")
	public static int CONQUEROR_AND_PROTECTOR_KILLS_DECREASE_COUNT;
	@Property(key = "gameserver.cp.kills.rank1", defaultValue = "1")
	public static int CONQUEROR_AND_PROTECTOR_KILLS_RANK1;
	@Property(key = "gameserver.cp.kills.rank2", defaultValue = "10")
	public static int CONQUEROR_AND_PROTECTOR_KILLS_RANK2;
	@Property(key = "gameserver.cp.kills.rank3", defaultValue = "20")
	public static int CONQUEROR_AND_PROTECTOR_KILLS_RANK3;

	/**
	 * Limits Config
	 */
	@Property(key = "gameserver.limits.enable", defaultValue = "true")
	public static boolean LIMITS_ENABLED;

	@Property(key = "gameserver.limits.enable_dynamic_cap", defaultValue = "false")
	public static boolean LIMITS_ENABLE_DYNAMIC_CAP;

	@Property(key = "gameserver.limits.update", defaultValue = "0 0 0 ? * *")
	public static CronExpression LIMITS_UPDATE;

	@Property(key = "gameserver.abyssxform.afterlogout", defaultValue = "false")
	public static boolean ABYSSXFORM_LOGOUT;

	@Property(key = "gameserver.ride.restriction.enable", defaultValue = "true")
	public static boolean ENABLE_RIDE_RESTRICTION;

	/**
	 * Enables sell apitems
	 */
	@Property(key = "gameserver.selling.apitems.enabled", defaultValue = "true")
	public static boolean SELLING_APITEMS_ENABLED;

	@Property(key = "character.deletion.time.minutes", defaultValue = "5")
	public static int CHARACTER_DELETION_TIME_MINUTES;

	/**
	 * Don't consume potions when already at full HP/MP
	 */
	@Property(key = "gameserver.items.ignore_potions_at_full_health", defaultValue = "false")
	public static boolean IGNORE_POTIONS_AT_FULL_HEALTH;

	/**
	 * Cancel a running item use when the player selects another target, as the retail server does
	 */
	@Property(key = "gameserver.items.cancel_use_on_target_change", defaultValue = "true")
	public static boolean CANCEL_ITEM_USE_ON_TARGET_CHANGE;

	/**
	 * Custom Reward Packages
	 */
	@Property(key = "gameserver.custom.starter_kit.enable", defaultValue = "false")
	public static boolean ENABLE_STARTER_KIT;

	@Property(key = "gameserver.pvpmap.enable", defaultValue = "false")
	public static boolean PVP_MAP_ENABLED;

	@Property(key = "gameserver.pvpmap.apmultiplier", defaultValue = "2")
	public static float PVP_MAP_AP_MULTIPLIER;

	@Property(key = "gameserver.pvpmap.pve.apmultiplier", defaultValue = "1")
	public static float PVP_MAP_PVE_AP_MULTIPLIER;

	@Property(key = "gameserver.pvpmap.random_boss.rate", defaultValue = "40")
	public static int PVP_MAP_RANDOM_BOSS_BASE_RATE;

	@Property(key = "gameserver.pvpmap.random_boss.time", defaultValue = "0 30 14,18,21 ? * *")
	public static CronExpression PVP_MAP_RANDOM_BOSS_SCHEDULE;

	@Property(key = "gameserver.rates.godstone.activation.rate", defaultValue = "1.0")
	public static float GODSTONE_ACTIVATION_RATE;

	@Property(key = "gameserver.rates.godstone.evaluation.cooldown_millis", defaultValue = "750")
	public static int GODSTONE_EVALUATION_COOLDOWN_MILLIS;

	/**
	 * Count summon-applied abnormal effects for cumulative resist.
	 */
	@Property(key = "gameserver.pvp.cumulative_resist.count_summon_effects", defaultValue = "false")
	public static boolean COUNT_SUMMON_EFFECTS_FOR_CUMULATIVE_RESIST;

	/**
	 * Enable Aion 2 custom skills (IDs 5000..6655), skill books (169950000..169959999), and custom motions.
	 * When false, custom skill static data is omitted, existing custom skills are pruned on login, stale custom
	 * skill book rows in inventory are skipped safely without deleting DB rows, and the client hides unlearned
	 * custom skills from the Skill List window. Requires a normal server restart.
	 */
	@Property(key = "gameserver.custom.aion2_skills.enable", defaultValue = "false")
	public static boolean ENABLE_AION2_SKILLS;

	/**
	 * Enable additive Silkroad-grade +3..+20 weapon enhancement aura tier encoding in appearance packets
	 * and tooltip quotes. Preserves stock enchantParam bits 0..4, real godstones, and non-weapon tempering.
	 */
	@Property(key = "gameserver.weapon.plus_fx.enable", defaultValue = "true")
	public static boolean ENABLE_WEAPON_PLUS_FX = true;
}
