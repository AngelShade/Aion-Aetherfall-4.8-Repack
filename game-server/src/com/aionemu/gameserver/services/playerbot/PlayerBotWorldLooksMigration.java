package com.aionemu.gameserver.services.playerbot;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.aionemu.commons.database.DatabaseFactory;
import com.aionemu.commons.utils.Json;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * One-time versioned migration repairing generated world playerbot body bone-scale columns
 * (Game.dll {@code 0xec9450} {@code kind == 2}) that were previously written with {@code 128}
 * ({@code int8(-128) -> -0.28f}, clamped to minimum scale) instead of neutral {@code 0}.
 *
 * <p>Strictly scoped to dedicated headless server-bot pools ({@code scope = 'server'} in the
 * negative {@link PlayerBotPopulationPolicy#ACCOUNT_SHARDS} namespace). Real players, owned
 * companions, manual pools, removed bots, non-{@code 128} values, and {@code kind == 1} face morphs
 * (including {@code face_shape}) are never modified.
 */
public final class PlayerBotWorldLooksMigration {

	private static final Logger log = LoggerFactory.getLogger(PlayerBotWorldLooksMigration.class);

	public static final String MIGRATION_ID = "20261222_playerbot_world_body_scale_neutral_v1";

	private static final int SERVER_ACCOUNT_MIN = -1000000 - 2 * PlayerBotPopulationPolicy.ACCOUNT_SHARDS + 1;
	private static final int SERVER_ACCOUNT_MAX = -1000000;

	private static final List<String> REQUIRED_TABLES = List.of(
		"player_appearance",
		"players",
		"playerbot_roster",
		"playerbot_removed",
		"playerbot_population_members",
		"playerbot_population_accounts"
	);

	// Game.dll 0xec9450 entries 25..41 (excluding unused constant slot 38): all 16 kind == 2 body columns.
	private static final List<String> BODY_COLUMNS_SQL = List.of(
		"head_size", "neck", "neck_length", "shoulders", "shoulder_size", "torso",
		"chest", "waist", "hips", "arm_thickness", "arm_length", "hand_size",
		"leg_thickness", "leg_length", "foot_size", "facial_rate"
	);

	private static final List<String> BODY_FIELDS_JSON = List.of(
		"headSize", "neck", "neckLength", "shoulders", "shoulderSize", "torso",
		"chest", "waist", "hips", "armThickness", "armLength", "handSize",
		"legThickness", "legLength", "footSize", "facialRate"
	);

	private static final String CREATE_MIGRATIONS_TABLE =
		"CREATE TABLE IF NOT EXISTS aetherfall_schema_migrations ("
		+ "migration_id VARCHAR(96) NOT NULL PRIMARY KEY, "
		+ "applied_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, "
		+ "details VARCHAR(255) NOT NULL DEFAULT ''"
		+ ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4";

	private static final String BOT_PREDICATE =
		"FROM player_appearance pa "
		+ "JOIN players p ON p.id = pa.player_id "
		+ "JOIN playerbot_roster r ON r.player_id = p.id AND r.account_id = p.account_id AND r.ready = TRUE "
		+ "JOIN playerbot_population_members m ON m.player_id = p.id AND m.account_id = p.account_id "
		+ "JOIN playerbot_population_accounts a ON a.account_id = m.account_id AND a.scope = 'server' "
		+ "WHERE p.account_id BETWEEN ? AND ? "
		+ "AND p.account_id < 0 "
		+ "AND p.creation_date IS NULL "
		+ "AND NOT EXISTS (SELECT 1 FROM playerbot_removed rm WHERE rm.player_id = p.id) "
		+ "AND (" + anyColumnEquals128() + ")";

	private static final String COUNT_APPEARANCE_SQL =
		"SELECT COUNT(*), " + sumColumnEquals128() + " " + BOT_PREDICATE;

	private static final String UPDATE_APPEARANCE_SQL =
		"UPDATE player_appearance pa "
		+ "JOIN players p ON p.id = pa.player_id "
		+ "JOIN playerbot_roster r ON r.player_id = p.id AND r.account_id = p.account_id AND r.ready = TRUE "
		+ "JOIN playerbot_population_members m ON m.player_id = p.id AND m.account_id = p.account_id "
		+ "JOIN playerbot_population_accounts a ON a.account_id = m.account_id AND a.scope = 'server' "
		+ "SET " + setColumnIf128To0() + " "
		+ "WHERE p.account_id BETWEEN ? AND ? "
		+ "AND p.account_id < 0 "
		+ "AND p.creation_date IS NULL "
		+ "AND NOT EXISTS (SELECT 1 FROM playerbot_removed rm WHERE rm.player_id = p.id) "
		+ "AND (" + anyColumnEquals128() + ")";

	private static final String SELECT_SERVER_POOLS_SQL =
		"SELECT account_id, appearance FROM playerbot_population_accounts "
		+ "WHERE scope = 'server' AND account_id BETWEEN ? AND ? AND account_id < 0 FOR UPDATE";

	private static final String UPDATE_SERVER_POOL_SQL =
		"UPDATE playerbot_population_accounts SET appearance = ? "
		+ "WHERE account_id = ? AND scope = 'server' AND account_id BETWEEN ? AND ? AND account_id < 0";

	/** Run once before {@link PlayerBotPopulationRepository} loads pool snapshots. */
	public static void applyOnce() {
		try {
			ensureMigrationTable();
			try (Connection con = DatabaseFactory.getConnection()) {
				con.setAutoCommit(false);
				try {
					if (isApplied(con)) {
						con.rollback();
						return;
					}
					if (!requiredTablesPresent(con)) {
						con.rollback();
						log.info("Skipping migration {} because playerbot population tables are not initialized yet.", MIGRATION_ID);
						return;
					}
					long appearanceCells = countMatchingAppearanceCells(con);
					int appearanceRows = updateBotAppearances(con);
					int[] poolStats = updateServerPoolAppearances(con);
					String details = "appearance_rows=" + appearanceRows
						+ ",appearance_cells=" + appearanceCells
						+ ",pool_rows=" + poolStats[0]
						+ ",pool_cells=" + poolStats[1];
					recordApplied(con, details);
					con.commit();
					log.info("Applied migration {}: migrated {} generated world bot player_appearance rows ({} body cells) and {} server pool templates ({} JSON fields) from 128 to 0.",
						MIGRATION_ID, appearanceRows, appearanceCells, poolStats[0], poolStats[1]);
				} catch (SQLException | RuntimeException e) {
					try {
						con.rollback();
					} catch (SQLException rollback) {
						e.addSuppressed(rollback);
					}
					throw e;
				}
			}
		} catch (SQLException | RuntimeException e) {
			log.error("Migration {} failed and was rolled back: {}", MIGRATION_ID, e.getMessage(), e);
		}
	}

	private static void ensureMigrationTable() throws SQLException {
		try (Connection con = DatabaseFactory.getConnection(); Statement stmt = con.createStatement()) {
			stmt.executeUpdate(CREATE_MIGRATIONS_TABLE);
		}
	}

	private static boolean isApplied(Connection con) throws SQLException {
		try (PreparedStatement ps = con.prepareStatement(
			"SELECT 1 FROM aetherfall_schema_migrations WHERE migration_id = ? FOR UPDATE")) {
			ps.setString(1, MIGRATION_ID);
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next();
			}
		}
	}

	private static boolean requiredTablesPresent(Connection con) throws SQLException {
		String placeholders = String.join(",", REQUIRED_TABLES.stream().map(ignored -> "?").toList());
		try (PreparedStatement ps = con.prepareStatement(
			"SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME IN (" + placeholders + ")")) {
			for (int i = 0; i < REQUIRED_TABLES.size(); i++) {
				ps.setString(i + 1, REQUIRED_TABLES.get(i));
			}
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next() && rs.getInt(1) == REQUIRED_TABLES.size();
			}
		}
	}

	private static long countMatchingAppearanceCells(Connection con) throws SQLException {
		try (PreparedStatement ps = con.prepareStatement(COUNT_APPEARANCE_SQL)) {
			ps.setInt(1, SERVER_ACCOUNT_MIN);
			ps.setInt(2, SERVER_ACCOUNT_MAX);
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next() ? rs.getLong(2) : 0L;
			}
		}
	}

	private static int updateBotAppearances(Connection con) throws SQLException {
		try (PreparedStatement ps = con.prepareStatement(UPDATE_APPEARANCE_SQL)) {
			ps.setInt(1, SERVER_ACCOUNT_MIN);
			ps.setInt(2, SERVER_ACCOUNT_MAX);
			return ps.executeUpdate();
		}
	}

	private static int[] updateServerPoolAppearances(Connection con) throws SQLException {
		int updatedRows = 0;
		int updatedFields = 0;
		try (PreparedStatement select = con.prepareStatement(SELECT_SERVER_POOLS_SQL);
				PreparedStatement update = con.prepareStatement(UPDATE_SERVER_POOL_SQL)) {
			select.setInt(1, SERVER_ACCOUNT_MIN);
			select.setInt(2, SERVER_ACCOUNT_MAX);
			try (ResultSet rs = select.executeQuery()) {
				while (rs.next()) {
					int accountId = rs.getInt(1);
					String raw = rs.getString(2);
					JsonObject obj = Json.read(raw);
					if (obj == null)
						continue;
					int changed = 0;
					for (String field : BODY_FIELDS_JSON) {
						JsonElement el = obj.get(field);
						if (el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber() && el.getAsInt() == 128) {
							obj.addProperty(field, 0);
							changed++;
						}
					}
					if (changed > 0) {
						update.setString(1, Json.write(obj));
						update.setInt(2, accountId);
						update.setInt(3, SERVER_ACCOUNT_MIN);
						update.setInt(4, SERVER_ACCOUNT_MAX);
						if (update.executeUpdate() != 1)
							throw new SQLException("Expected exactly 1 updated server pool row for account " + accountId);
						updatedRows++;
						updatedFields += changed;
					}
				}
			}
		}
		return new int[] { updatedRows, updatedFields };
	}

	private static void recordApplied(Connection con, String details) throws SQLException {
		try (PreparedStatement ps = con.prepareStatement(
			"INSERT INTO aetherfall_schema_migrations (migration_id, details) VALUES (?, ?)")) {
			ps.setString(1, MIGRATION_ID);
			ps.setString(2, details);
			ps.executeUpdate();
		}
	}

	private static String anyColumnEquals128() {
		return String.join(" OR ", BODY_COLUMNS_SQL.stream().map(c -> "pa." + c + " = 128").toList());
	}

	private static String sumColumnEquals128() {
		return String.join(" + ", BODY_COLUMNS_SQL.stream().map(c -> "COALESCE(SUM(pa." + c + " = 128), 0)").toList());
	}

	private static String setColumnIf128To0() {
		return String.join(", ", BODY_COLUMNS_SQL.stream().map(c -> "pa." + c + " = IF(pa." + c + " = 128, 0, pa." + c + ")").toList());
	}

	private PlayerBotWorldLooksMigration() {}
}
