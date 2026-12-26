package com.aionemu.gameserver.dao;

import java.sql.*;
import java.time.LocalDate;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.aionemu.commons.database.DatabaseFactory;
import com.aionemu.gameserver.model.gameobjects.player.Player;

/**
 * @author Neon
 */
public class AdventDAO {

	private static final Logger log = LoggerFactory.getLogger(AdventDAO.class);
	private static volatile boolean tableReady;

	private static void ensureTable(Connection con) throws SQLException {
		if (tableReady)
			return;
		synchronized (AdventDAO.class) {
			if (tableReady)
				return;
			try (Statement stmt = con.createStatement()) {
				stmt.execute("CREATE TABLE IF NOT EXISTS `advent` (`account_id` int(11) NOT NULL, `last_day_received` date NOT NULL, PRIMARY KEY (`account_id`)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
			}
			tableReady = true;
		}
	}

	public static boolean canReceiveReward(Player player, LocalDate date) {
		if (player == null || player.getAccount() == null)
			return false;
		try (Connection con = DatabaseFactory.getConnection()) {
			ensureTable(con);
			try (PreparedStatement stmt = con.prepareStatement("SELECT `last_day_received` FROM `advent` WHERE `account_id` = ?")) {
				stmt.setInt(1, player.getAccount().getId());
				ResultSet rs = stmt.executeQuery();
				if (!rs.next())
					return true;
				return rs.getDate("last_day_received").toLocalDate().isBefore(date);
			}
		} catch (SQLException e) {
			log.error("Failed to check advent calendar status for account {}", player.getAccount().getId(), e);
			return false;
		}
	}

	public static boolean storeLastReceivedDay(Player player, LocalDate date) {
		if (player == null || player.getAccount() == null)
			return false;
		try (Connection con = DatabaseFactory.getConnection()) {
			ensureTable(con);
			try (PreparedStatement stmt = con.prepareStatement("REPLACE INTO `advent` (`account_id`, `last_day_received`) VALUES (?, ?)")) {
				stmt.setInt(1, player.getAccount().getId());
				stmt.setDate(2, Date.valueOf(date));
				stmt.execute();
				return true;
			}
		} catch (SQLException e) {
			log.error("Failed to store advent calendar claim for account {}", player.getAccount().getId(), e);
			return false;
		}
	}
}
