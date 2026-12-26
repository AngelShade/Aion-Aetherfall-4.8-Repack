package com.aionemu.gameserver.configs.main;

import com.aionemu.commons.configuration.Property;

/** Dynamic event chains started by Road Wardens; see config/dynamic-events/dynamic-events.properties and config/dynamic-events/README.md. */
public final class DynamicEventConfig {
	@Property(key = "gameserver.dynamicevents.enable", defaultValue = "true")
	public static boolean ENABLED;
	@Property(key = "gameserver.dynamicevents.trigger_chance_percent", defaultValue = "60")
	public static int TRIGGER_CHANCE;
	@Property(key = "gameserver.dynamicevents.trigger_check_seconds", defaultValue = "15")
	public static int TRIGGER_CHECK_SECONDS;
	@Property(key = "gameserver.dynamicevents.max_running", defaultValue = "8")
	public static int MAX_RUNNING;
	@Property(key = "gameserver.dynamicevents.max_per_map", defaultValue = "2")
	public static int MAX_PER_MAP;
	@Property(key = "gameserver.dynamicevents.beat_cooldown_minutes", defaultValue = "10")
	public static int BEAT_COOLDOWN_MINUTES;
	@Property(key = "gameserver.dynamicevents.ambient_interval_minutes", defaultValue = "6")
	public static int AMBIENT_INTERVAL_MINUTES;
	@Property(key = "gameserver.dynamicevents.prep_seconds", defaultValue = "60")
	public static int PREP_SECONDS;
	@Property(key = "gameserver.dynamicevents.nearby_prep_seconds", defaultValue = "15")
	public static int NEARBY_PREP_SECONDS;
	@Property(key = "gameserver.dynamicevents.radius", defaultValue = "60")
	public static int RADIUS;
	@Property(key = "gameserver.dynamicevents.bot_weight_percent", defaultValue = "50")
	public static int BOT_WEIGHT_PERCENT;
	@Property(key = "gameserver.dynamicevents.bot_recruit_range", defaultValue = "120")
	public static int BOT_RECRUIT_RANGE;
	@Property(key = "gameserver.dynamicevents.bot_recruit_max", defaultValue = "4")
	public static int BOT_RECRUIT_MAX;
	@Property(key = "gameserver.dynamicevents.scale_cap_players", defaultValue = "10")
	public static int SCALE_CAP;
	@Property(key = "gameserver.dynamicevents.group_scale_cap_players", defaultValue = "40")
	public static int GROUP_SCALE_CAP;
	@Property(key = "gameserver.dynamicevents.elite_from_players", defaultValue = "5")
	public static int ELITE_FROM;
	@Property(key = "gameserver.dynamicevents.boss.scaling.enable", defaultValue = "true")
	public static boolean BOSS_SCALING_ENABLED;
	@Property(key = "gameserver.dynamicevents.boss.hp_multiplier", defaultValue = "1")
	public static float BOSS_HP_MULTIPLIER;
	@Property(key = "gameserver.dynamicevents.boss.damage_multiplier", defaultValue = "1")
	public static float BOSS_DAMAGE_MULTIPLIER;
	@Property(key = "gameserver.dynamicevents.boss_hp_per_participant_percent", defaultValue = "35")
	public static int BOSS_HP_PER_PARTICIPANT;
	@Property(key = "gameserver.dynamicevents.boss_hp_max_percent", defaultValue = "500")
	public static int BOSS_HP_MAX;
	@Property(key = "gameserver.dynamicevents.gold_share_percent", defaultValue = "50")
	public static int GOLD_SHARE;
	@Property(key = "gameserver.dynamicevents.silver_share_percent", defaultValue = "20")
	public static int SILVER_SHARE;
	@Property(key = "gameserver.dynamicevents.stage_xp_permille", defaultValue = "70")
	public static int STAGE_XP_PERMILLE;
	@Property(key = "gameserver.dynamicevents.kinah_per_level", defaultValue = "120")
	public static int KINAH_PER_LEVEL;
	@Property(key = "gameserver.dynamicevents.stage_marks", defaultValue = "4")
	public static int STAGE_MARKS;
	@Property(key = "gameserver.dynamicevents.silver_reward_percent", defaultValue = "85")
	public static int SILVER_REWARD;
	@Property(key = "gameserver.dynamicevents.bronze_reward_percent", defaultValue = "75")
	public static int BRONZE_REWARD;
	@Property(key = "gameserver.dynamicevents.failed_reward_percent", defaultValue = "50")
	public static int FAILED_REWARD;
	@Property(key = "gameserver.dynamicevents.reward_level_gap", defaultValue = "10")
	public static int REWARD_LEVEL_GAP;
	@Property(key = "gameserver.dynamicevents.chest_kinah_per_level", defaultValue = "1000")
	public static int CHEST_KINAH_PER_LEVEL;
	@Property(key = "gameserver.dynamicevents.chest_marks", defaultValue = "10")
	public static int CHEST_MARKS;
	@Property(key = "gameserver.dynamicevents.chest_satchels", defaultValue = "1")
	public static int CHEST_SATCHELS;
	@Property(key = "gameserver.dynamicevents.chest_minutes", defaultValue = "5")
	public static int CHEST_MINUTES;
	@Property(key = "gameserver.dynamicevents.named_drop_chance_percent", defaultValue = "25")
	public static int NAMED_DROP_CHANCE;
	@Property(key = "gameserver.dynamicevents.chest_tickets", defaultValue = "1")
	public static int CHEST_TICKETS;
	@Property(key = "gameserver.dynamicevents.bonus_chest_tickets", defaultValue = "2")
	public static int BONUS_CHEST_TICKETS;
	@Property(key = "gameserver.dynamicevents.occupation_minutes", defaultValue = "240")
	public static int OCCUPATION_MINUTES;
	@Property(key = "gameserver.dynamicevents.occupation_holders", defaultValue = "5")
	public static int OCCUPATION_HOLDERS;
	@Property(key = "gameserver.dynamicevents.shop_minutes", defaultValue = "10")
	public static int SHOP_MINUTES;
	@Property(key = "gameserver.dynamicevents.meta.enable", defaultValue = "true")
	public static boolean META_ENABLED;
	@Property(key = "gameserver.dynamicevents.meta.pressure_threshold", defaultValue = "100")
	public static int META_PRESSURE_THRESHOLD;
	@Property(key = "gameserver.dynamicevents.meta.pressure_win", defaultValue = "10")
	public static int META_PRESSURE_WIN;
	@Property(key = "gameserver.dynamicevents.meta.pressure_loss", defaultValue = "15")
	public static int META_PRESSURE_LOSS;
	@Property(key = "gameserver.dynamicevents.meta.cooldown_minutes", defaultValue = "60")
	public static int META_COOLDOWN_MINUTES;
	@Property(key = "gameserver.dynamicevents.meta.pre_event_timeout_seconds", defaultValue = "900")
	public static int META_PRE_EVENT_TIMEOUT_SECONDS;
	@Property(key = "gameserver.dynamicevents.meta.boss_time_seconds", defaultValue = "1200")
	public static int META_BOSS_TIME_SECONDS;
	@Property(key = "gameserver.dynamicevents.meta.bot_recruit_max", defaultValue = "8")
	public static int META_BOT_RECRUIT_MAX;
	@Property(key = "gameserver.dynamicevents.meta.chest_multiplier", defaultValue = "2")
	public static int META_CHEST_MULTIPLIER;
	@Property(key = "gameserver.dynamicevents.meta.boss.scaling.enable", defaultValue = "true")
	public static boolean META_BOSS_SCALING_ENABLED;
	@Property(key = "gameserver.dynamicevents.meta.boss.hp_multiplier", defaultValue = "1")
	public static float META_BOSS_HP_MULTIPLIER;
	@Property(key = "gameserver.dynamicevents.meta.boss.damage_multiplier", defaultValue = "1")
	public static float META_BOSS_DAMAGE_MULTIPLIER;
	@Property(key = "gameserver.dynamicevents.meta.boss.hp_per_participant_percent", defaultValue = "35")
	public static int META_BOSS_HP_PER_PARTICIPANT;
	@Property(key = "gameserver.dynamicevents.meta.boss.hp_max_percent", defaultValue = "500")
	public static int META_BOSS_HP_MAX;
	@Property(key = "gameserver.dynamicevents.meta.chest_minutes", defaultValue = "10")
	public static int META_CHEST_MINUTES;

	public static void validate() {
		validateMultiplier("boss.hp_multiplier", BOSS_HP_MULTIPLIER, 30f);
		validateMultiplier("boss.damage_multiplier", BOSS_DAMAGE_MULTIPLIER, 6f);
		validateMultiplier("meta.boss.hp_multiplier", META_BOSS_HP_MULTIPLIER, 30f);
		validateMultiplier("meta.boss.damage_multiplier", META_BOSS_DAMAGE_MULTIPLIER, 6f);
		if (BOSS_HP_PER_PARTICIPANT < 0 || META_BOSS_HP_PER_PARTICIPANT < 0)
			throw new IllegalArgumentException("Dynamic event boss hp_per_participant_percent must be non-negative");
		if (BOSS_HP_MAX < 100 || META_BOSS_HP_MAX < 100)
			throw new IllegalArgumentException("Dynamic event boss hp_max_percent must be at least 100");
	}

	private static void validateMultiplier(String key, float value, float max) {
		if (!Float.isFinite(value) || value <= 0 || value > max)
			throw new IllegalArgumentException("gameserver.dynamicevents." + key + " must be finite, positive, and at most " + max);
	}

	private DynamicEventConfig() {
	}
}
