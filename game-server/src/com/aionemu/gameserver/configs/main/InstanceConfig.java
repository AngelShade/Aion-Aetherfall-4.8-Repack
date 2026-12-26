package com.aionemu.gameserver.configs.main;

import java.io.File;
import java.util.Set;

import com.aionemu.commons.configuration.Property;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.templates.npc.NpcRating;
import com.aionemu.gameserver.world.WorldMapType;

public class InstanceConfig {

	@Property(key = "gameserver.instance.entry_limits.enable", defaultValue = "false")
	public static boolean INSTANCE_ENTRY_LIMITS_ENABLED;

	@Property(key = "gameserver.instance.cooldown_rate", defaultValue = "1")
	public static int INSTANCE_COOLDOWN_RATE;

	@Property(key = "gameserver.instance.cooldown_rate.excluded_maps", defaultValue = "")
	public static Set<Integer> INSTANCE_COOLDOWN_RATE_EXCLUDED_MAPS;

	@Property(key = "gameserver.instance.destroy_delay_seconds", defaultValue = "600")
	public static int INSTANCE_DESTROY_DELAY_SECONDS;

	@Property(key = "gameserver.instance.solo.destroy_delay_seconds", defaultValue = "600")
	public static int SOLO_INSTANCE_DESTROY_DELAY_SECONDS;

	@Property(key = "gameserver.instance.duel.enable", defaultValue = "true")
	public static boolean INSTANCE_DUEL_ENABLE;

	@Property(key = "gameserver.instance.scaling.enable", defaultValue = "false")
	public static boolean INSTANCE_SCALING_ENABLE;

	@Property(key = "gameserver.instance.scaling.max_level_diff", defaultValue = "5")
	public static int INSTANCE_SCALING_MAX_LEVEL_DIFF;

	@Property(key = "gameserver.instance.scaling.npc_min_rating", defaultValue = "ELITE")
	public static NpcRating INSTANCE_SCALING_NPC_MIN_RATING;

	@Property(key = "gameserver.instance.scaling.hp_scale_factor", defaultValue = "0.75")
	public static float INSTANCE_SCALING_HP_SCALE_FACTOR;

	@Property(key = "gameserver.instance.scaling.hp_floor", defaultValue = "0.5")
	public static float INSTANCE_SCALING_HP_FLOOR;

	@Property(key = "gameserver.instance.scaling.dmg_scale_factor", defaultValue = "0.5")
	public static float INSTANCE_SCALING_DMG_SCALE_FACTOR;

	@Property(key = "gameserver.instance.scaling.dmg_floor", defaultValue = "0.75")
	public static float INSTANCE_SCALING_DMG_FLOOR;

	@Property(key = "gameserver.instance.scaling.excluded_maps", defaultValue = "")
	public static Set<Integer> INSTANCE_SCALING_EXCLUDED_MAPS;

	/** Always-on difficulty for group dungeons (independent of scaling.enable): elite and stronger enemies get this much HP. */
	@Property(key = "gameserver.instance.difficulty.hp_multiplier", defaultValue = "1")
	public static float INSTANCE_DIFFICULTY_HP = 1;

	/** ...and this much attack. 1 = native. */
	@Property(key = "gameserver.instance.difficulty.damage_multiplier", defaultValue = "1")
	public static float INSTANCE_DIFFICULTY_DMG = 1;

	/**
	 * Multiplier for all character XP gained while inside instanced maps (0 = disable XP, 1 = native, up to 100).
	 * Personal housing studios (Oriel/Pernon) are excluded.
	 */
	@Property(key = "gameserver.instance.xp_multiplier", defaultValue = "1.0")
	public static float INSTANCE_XP_MULTIPLIER = 1.0f;

	/**
	 * Location of instance *.java handlers
	 */
	@Property(key = "gameserver.instance.handler_directory", defaultValue = "./data/handlers/instance")
	public static File HANDLER_DIRECTORY;

	public static void validate() {
		if (!Float.isFinite(INSTANCE_XP_MULTIPLIER) || INSTANCE_XP_MULTIPLIER < 0f || INSTANCE_XP_MULTIPLIER > 100f)
			throw new IllegalArgumentException("gameserver.instance.xp_multiplier must be between 0 and 100");
	}

	/**
	 * Effective XP multiplier for a player: applies {@link #INSTANCE_XP_MULTIPLIER} inside instanced maps
	 * except personal housing studios (Oriel/Pernon).
	 */
	public static float effectiveXpMultiplier(Player player) {
		if (player == null || !player.isInInstance())
			return 1f;
		int worldId = player.getWorldId();
		if (worldId == WorldMapType.HOUSING_IDLF_PERSONAL.getId() || worldId == WorldMapType.HOUSING_IDDF_PERSONAL.getId())
			return 1f;
		return INSTANCE_XP_MULTIPLIER;
	}
}
