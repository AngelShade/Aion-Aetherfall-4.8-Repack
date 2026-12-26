package com.aionemu.gameserver.dao;

import java.sql.Connection;
import java.sql.Date;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Daily world-boss chests and per-map win history of dynamic events (config/dynamic-events/README.md): once per
 * character per chain per day, a bonus once per account per day, and persistent win counts per character per map/chain.
 */
public final class DynamicEventDAO {

	public record HistoryEntry(int mapId, String chainId, String chainTitle, int wins, boolean worldBoss, long lastWon) {
	}

	public static void prepare(Connection c) throws SQLException {
		try (var s = c.createStatement()) {
			s.executeUpdate("CREATE TABLE IF NOT EXISTS dynamic_event_chests (player_id INT NOT NULL,chain_id VARCHAR(40) NOT NULL,claim_day DATE NOT NULL,"
				+ "PRIMARY KEY(player_id,chain_id,claim_day)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
			s.executeUpdate("CREATE TABLE IF NOT EXISTS dynamic_event_bonus (account_id INT NOT NULL,claim_day DATE NOT NULL,PRIMARY KEY(account_id,claim_day)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
			s.executeUpdate("CREATE TABLE IF NOT EXISTS dynamic_event_history (player_id INT NOT NULL,map_id INT NOT NULL,chain_id VARCHAR(48) NOT NULL,"
				+ "chain_title VARCHAR(80) NOT NULL,wins INT NOT NULL DEFAULT 0,world_boss TINYINT(1) NOT NULL DEFAULT 0,last_won BIGINT NOT NULL,"
				+ "PRIMARY KEY(player_id,map_id,chain_id)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
		}
	}

	/** True when this character had not opened this chain's chest today; the row is the claim. */
	public static boolean claimChest(Connection c, int player, String chain, LocalDate day) throws SQLException {
		try (var s = c.prepareStatement("INSERT IGNORE INTO dynamic_event_chests (player_id,chain_id,claim_day) VALUES (?,?,?)")) {
			s.setInt(1, player);
			s.setString(2, chain);
			s.setDate(3, Date.valueOf(day));
			return s.executeUpdate() == 1;
		}
	}

	/** True when this account had not opened a bonus chest today. */
	public static boolean claimBonus(Connection c, int account, LocalDate day) throws SQLException {
		try (var s = c.prepareStatement("INSERT IGNORE INTO dynamic_event_bonus (account_id,claim_day) VALUES (?,?)")) {
			s.setInt(1, account);
			s.setDate(2, Date.valueOf(day));
			return s.executeUpdate() == 1;
		}
	}

	/** Records one completed dynamic event or zone meta World Boss win for this character. */
	public static void recordWin(Connection c, int playerId, int mapId, String chainId, String chainTitle, boolean worldBoss, long whenMs) throws SQLException {
		try (var s = c.prepareStatement("INSERT INTO dynamic_event_history (player_id,map_id,chain_id,chain_title,wins,world_boss,last_won) VALUES (?,?,?,?,1,?,?) "
			+ "ON DUPLICATE KEY UPDATE wins = wins + 1, chain_title = VALUES(chain_title), world_boss = VALUES(world_boss), last_won = VALUES(last_won)")) {
			s.setInt(1, playerId);
			s.setInt(2, mapId);
			s.setString(3, chainId);
			s.setString(4, chainTitle);
			s.setInt(5, worldBoss ? 1 : 0);
			s.setLong(6, whenMs);
			s.executeUpdate();
		}
	}

	/** Loads all dynamic event wins recorded for this character, ordered by map then most recent win. */
	public static List<HistoryEntry> loadHistory(Connection c, int playerId) throws SQLException {
		var rows = new ArrayList<HistoryEntry>();
		try (var s = c.prepareStatement("SELECT map_id,chain_id,chain_title,wins,world_boss,last_won FROM dynamic_event_history WHERE player_id=? ORDER BY map_id ASC, last_won DESC")) {
			s.setInt(1, playerId);
			try (var rs = s.executeQuery()) {
				while (rs.next())
					rows.add(new HistoryEntry(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getInt(5) != 0, rs.getLong(6)));
			}
		}
		return List.copyOf(rows);
	}

	private DynamicEventDAO() {
	}
}
