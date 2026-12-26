package com.aionemu.gameserver.dao;

import java.sql.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.aionemu.commons.database.DatabaseFactory;
import com.aionemu.commons.utils.GenericValidator;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.model.account.PlayerAccountData;
import com.aionemu.gameserver.model.gameobjects.Item;
import com.aionemu.gameserver.model.gameobjects.Persistable;
import com.aionemu.gameserver.model.gameobjects.Persistable.PersistentState;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.items.ItemSlot;
import com.aionemu.gameserver.model.items.ItemStone;
import com.aionemu.gameserver.model.items.storage.Storage;
import com.aionemu.gameserver.model.items.storage.StorageType;
import com.aionemu.gameserver.model.templates.item.ItemTemplate;
import com.aionemu.gameserver.services.WeaponPlusAura;
import com.aionemu.gameserver.utils.idfactory.IDFactory;

/**
 * @author ATracer
 */
public class InventoryDAO {

	private static final Logger log = LoggerFactory.getLogger(InventoryDAO.class);
	private static final java.util.Set<Integer> quarantinedPlayers = java.util.concurrent.ConcurrentHashMap.newKeySet();

	/** Fail closed when committed market custody cannot be restored in memory. Cleared by a fresh login load. */
	public static void quarantineMarketInventory(int playerId) {
		quarantinedPlayers.add(playerId);
	}

	public static final String SELECT_QUERY = "SELECT * FROM `inventory` WHERE `item_owner`=? AND `item_location`=?";
	public static final String SELECT_ALL_QUERY = "SELECT * FROM `inventory` WHERE `item_location`=?";
	public static final String SELECT_EQUIPPED_QUERY = "SELECT i.item_skin, i.slot, i.item_color, s.item_id godstone_item_id, i.item_id, i.enchant, i.enchant_bonus, i.tempering FROM inventory i LEFT JOIN item_stones s ON s.item_unique_id = i.item_unique_id AND s.slot = 0 AND s.category = ? WHERE i.item_owner = ? AND i.item_location = ? AND i.is_equipped = 1";
	public static final String INSERT_QUERY = "INSERT INTO `inventory` (`item_unique_id`, `item_id`, `item_count`, `item_color`, `color_expires`, `item_creator`, `expire_time`, `activation_count`, `item_owner`, `is_equipped`, is_soul_bound, `slot`, `item_location`, `enchant`, `enchant_bonus`, `item_skin`, `fusioned_item`, `optional_socket`, `optional_fusion_socket`, `charge`, `tune_count`, `rnd_bonus`, `fusion_rnd_bonus`, `tempering`, `pack_count`, `is_amplified`, `buff_skill`, `rnd_plume_bonus`, `rank_limit_expire_time`) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
	public static final String UPDATE_QUERY = "UPDATE inventory SET item_count=?, item_color=?, color_expires=?, item_creator=?, expire_time=?, activation_count=?, item_owner=?, is_equipped=?, is_soul_bound=?, slot=?, item_location=?, enchant=?, enchant_bonus=?, item_skin=?, fusioned_item=?, optional_socket=?, optional_fusion_socket=?, charge=?, tune_count=?, rnd_bonus=?, fusion_rnd_bonus=?, tempering=?, pack_count=?, is_amplified=?, buff_skill=?, rnd_plume_bonus=?, rank_limit_expire_time=? WHERE item_unique_id=?";
	public static final String DELETE_QUERY = "DELETE FROM inventory WHERE item_unique_id=?";
	public static final String DELETE_CLEAN_QUERY = "DELETE FROM inventory WHERE item_owner=? AND item_location NOT IN (2,125)"; // account-owned storage survives character deletion
	public static final String SELECT_ACCOUNT_QUERY = "SELECT `account_id` FROM `players` WHERE `id`=?";
	public static final String SELECT_LEGION_QUERY = "SELECT `legion_id` FROM `legion_members` WHERE `player_id`=?";
	public static final String DELETE_ACCOUNT_WH = "DELETE FROM inventory WHERE item_owner=? AND item_location=2";

	public static void loadStorage(int ownerId, Storage storage) {
		loadItems(ownerId, storage.getStorageType(), storage::onLoadHandler);
	}

	public static List<Item> loadItems(int ownerId, StorageType storageType) {
		List<Item> items = new ArrayList<>();
		loadItems(ownerId, storageType, items::add);
		return items;
	}

	private static void loadItems(int ownerId, StorageType storageType, Consumer<Item> itemConsumer) {
		try (Connection con = DatabaseFactory.getConnection(); PreparedStatement stmt = con.prepareStatement(SELECT_QUERY)) {
			stmt.setInt(1, ownerId);
			stmt.setInt(2, storageType.getId());
			ResultSet rs = stmt.executeQuery();
			while (rs.next()) {
				Item item = constructItem(storageType.getId(), rs);
				if (item == null)
					continue;
				item.setPersistentState(PersistentState.UPDATED);
				itemConsumer.accept(item);
			}
			if (storageType == StorageType.CUBE) quarantinedPlayers.remove(ownerId);
		} catch (Exception e) {
			log.error("Could not load {} items of owner {}", storageType, ownerId, e);
		}
	}

	public static List<Item> loadBrokerItems() {
		List<Item> items = new ArrayList<>();
		try (Connection con = DatabaseFactory.getConnection(); PreparedStatement stmt = con.prepareStatement(SELECT_ALL_QUERY)) {
			stmt.setInt(1, StorageType.BROKER.getId());
			ResultSet rs = stmt.executeQuery();
			while (rs.next()) {
				Item item = constructItem(StorageType.BROKER.getId(), rs);
				if (item == null)
					continue;
				item.setPersistentState(PersistentState.UPDATED);
				items.add(item);
			}
		} catch (Exception e) {
			log.error("Could not load broker items", e);
		}
		return items;
	}

	public static List<PlayerAccountData.VisibleItem> loadVisibleEquipment(int ownerId) {
		return loadVisibleEquipment(ownerId, null);
	}

	public static List<PlayerAccountData.VisibleItem> loadVisibleEquipment(int ownerId, Consumer<PlayerAccountData.CharWeaponFx> fxOut) {
		List<PlayerAccountData.VisibleItem> items = new ArrayList<>();
		int mainSkin = 0, mainParam = 0, offSkin = 0, offParam = 0;
		try (Connection con = DatabaseFactory.getConnection(); PreparedStatement stmt = con.prepareStatement(SELECT_EQUIPPED_QUERY)) {
			stmt.setInt(1, ItemStone.ItemStoneType.GODSTONE.ordinal());
			stmt.setInt(2, ownerId);
			stmt.setInt(3, StorageType.CUBE.getId());
			ResultSet rs = stmt.executeQuery();
			while (rs.next()) {
				long slot = rs.getLong("slot");
				byte slotType = ItemSlot.getEquipmentSlotType(slot);
				if (slotType == 0)
					continue; // skip equipment like rings and secondary weapons, as they are not visible and AbstractPlayerInfoPacket supports only 16 items
				int itemSkinId = rs.getInt("item_skin");
				int godStoneItemId = rs.getInt("godstone_item_id");
				Integer itemColor = (Integer) rs.getObject("item_color");
				items.add(new PlayerAccountData.VisibleItem(slotType, itemSkinId, godStoneItemId, itemColor));
				if (fxOut != null && DataManager.ITEM_DATA != null) {
					boolean isMain = (slot & ItemSlot.MAIN_HAND.getSlotIdMask()) != 0;
					boolean isSubOnly = !isMain && slot == ItemSlot.SUB_HAND.getSlotIdMask();
					if (isMain || isSubOnly) {
						ItemTemplate tpl = DataManager.ITEM_DATA.getItemTemplate(rs.getInt("item_id"));
						if (WeaponPlusAura.isSupported(tpl)) {
							int param = WeaponPlusAura.packEnchantParam(tpl, rs.getInt("enchant"), rs.getInt("enchant_bonus"), rs.getInt("tempering"));
							if (isMain) {
								mainSkin = itemSkinId;
								mainParam = param;
							} else {
								offSkin = itemSkinId;
								offParam = param;
							}
						}
					}
				}
			}
		} catch (Exception e) {
			log.error("Could not load equipped items of owner {}", ownerId, e);
		}
		if (fxOut != null)
			fxOut.accept(new PlayerAccountData.CharWeaponFx(mainSkin, mainParam, offSkin, offParam));
		return items;
	}

	private static Item constructItem(int storage, ResultSet rset) throws SQLException {
		int itemUniqueId = rset.getInt("item_unique_id");
		int itemId = rset.getInt("item_id");
		if (com.aionemu.gameserver.dataholders.DataManager.ITEM_DATA.getItemTemplate(itemId) == null
			&& com.aionemu.gameserver.services.SkillLearnService.isCustomSkillItemId(itemId)) {
			log.debug("Skipping disabled Aion 2 skill book item {} (objectId={})", itemId, itemUniqueId);
			return null;
		}
		long itemCount = rset.getLong("item_count");
		Integer itemColor = (Integer) rset.getObject("item_color"); // accepts null (which means not dyed)
		int colorExpireTime = rset.getInt("color_expires");
		String itemCreator = rset.getString("item_creator");
		int expireTime = rset.getInt("expire_time");
		int activationCount = rset.getInt("activation_count");
		int isEquiped = rset.getInt("is_equipped");
		int isSoulBound = rset.getInt("is_soul_bound");
		long slot = rset.getLong("slot");
		int enchant = rset.getInt("enchant");
		int enchantBonus = rset.getInt("enchant_bonus");
		int itemSkin = rset.getInt("item_skin");
		int fusionedItem = rset.getInt("fusioned_item");
		int optionalSocket = rset.getInt("optional_socket");
		int optionalFusionSocket = rset.getInt("optional_fusion_socket");
		int charge = rset.getInt("charge");
		int tuneCount = rset.getInt("tune_count");
		int bonusStatsId = rset.getInt("rnd_bonus");
		int fusionedItemBonusStatsId = rset.getInt("fusion_rnd_bonus");
		int tempering = rset.getInt("tempering");
		int packCount = rset.getInt("pack_count");
		int isAmplified = rset.getInt("is_amplified");
		int buffSkill = rset.getInt("buff_skill");
		int rndPlumeBonusValue = rset.getInt("rnd_plume_bonus");
		int rankLimitExpireTime = rset.getInt("rank_limit_expire_time");

		return new Item(itemUniqueId, itemId, itemCount, itemColor, colorExpireTime, itemCreator, expireTime, activationCount, isEquiped == 1,
			isSoulBound == 1, slot, storage, enchant, enchantBonus, itemSkin, fusionedItem, optionalSocket, optionalFusionSocket, charge, tuneCount,
			bonusStatsId, fusionedItemBonusStatsId, tempering, packCount, isAmplified == 1, buffSkill, rndPlumeBonusValue, rankLimitExpireTime);
	}

	private static int loadPlayerAccountId(int playerId) {
		int accountId = 0;
		try (Connection con = DatabaseFactory.getConnection(); PreparedStatement stmt = con.prepareStatement(SELECT_ACCOUNT_QUERY)) {
			stmt.setInt(1, playerId);
			try (ResultSet rset = stmt.executeQuery()) {
				if (rset.next()) {
					accountId = rset.getInt("account_id");
				}
			}
		} catch (Exception e) {
			log.error("Could not restore accountId data for player: {} from DB: {}", playerId, e.getMessage(), e);
		}
		return accountId;
	}

	public static int loadLegionId(int playerId) {
		int legionId = 0;
		try (Connection con = DatabaseFactory.getConnection(); PreparedStatement stmt = con.prepareStatement(SELECT_LEGION_QUERY)) {
			stmt.setInt(1, playerId);
			try (ResultSet rset = stmt.executeQuery()) {
				if (rset.next()) {
					legionId = rset.getInt("legion_id");
				}
			}
		} catch (Exception e) {
			log.error("Failed to load legion id for player id: {}", playerId, e);
		}
		return legionId;
	}

	public static boolean store(Item item, int playerId) {
		return store(Arrays.asList(item), playerId);
	}

	public static boolean store(Item item, Integer playerId, Integer accountId, Integer legionId) {
		return store(Arrays.asList(item), playerId, accountId, legionId);
	}

	public static boolean store(Player player) {
		synchronized (player.getClientConnection() == null ? player : player.getClientConnection()) {
			return storePlayerInventory(player);
		}
	}

	/** Companion progress and inventory share the caller's transaction; clean state only after commit. */
	public static List<Item> storeCompanionInventory(Connection connection, Player player) throws SQLException {
		if (!player.isPlayerBot() || connection.getAutoCommit() || quarantinedPlayers.contains(player.getObjectId()))
			throw new SQLException("Companion inventory requires a private, non-quarantined transaction");
		// Committed deletions remain in native storage queues as UPDATED objects.
		// Their released IDs may now identify another item; only pending writes
		// participate in this transaction's custody check and commit bookkeeping.
		try {
			List<Item> items = companionPendingItems(player);
			for (Item item : items)
				if (item.getItemLocation() == StorageType.ACCOUNT_WAREHOUSE.getId()
					|| item.getItemLocation() == StorageType.LEGION_WAREHOUSE.getId() || item.getItemLocation() == StorageType.MARKET_WAREHOUSE.getId())
					throw new SQLException("Companion attempted to save shared inventory");
			// Check custody before any delete/update. A stale or reused object ID
			// must never overwrite a different character's persisted item.
			// Lock existing rows in one global order so two concurrent companion saves cannot deadlock each other;
			// NEW items use a non-locking lookup because SELECT ... FOR UPDATE on a missing PK acquires an InnoDB
			// gap lock that deadlocks concurrent INSERT batches (PRIMARY KEY still guards duplicate inserts).
			List<Item> lockOrder = new ArrayList<>(items);
			lockOrder.sort(java.util.Comparator.comparingInt(Item::getObjectId));
			PreparedStatement existingCustody = null, newCustody = null;
			try {
				for (Item item : lockOrder) {
					PreparedStatement custody;
					if (item.getPersistentState() == PersistentState.NEW) {
						if (newCustody == null)
							newCustody = connection.prepareStatement("SELECT item_owner,item_id,item_location FROM inventory WHERE item_unique_id=?");
						custody = newCustody;
					} else {
						if (existingCustody == null)
							existingCustody = connection.prepareStatement("SELECT item_owner,item_id,item_location FROM inventory WHERE item_unique_id=? FOR UPDATE");
						custody = existingCustody;
					}
					custody.setInt(1, item.getObjectId());
					try (ResultSet row = custody.executeQuery()) {
						if (row.next() && (row.getInt(1) != player.getObjectId() || row.getInt(2) != item.getItemId()
							|| row.getInt(3) == StorageType.ACCOUNT_WAREHOUSE.getId() || row.getInt(3) == StorageType.LEGION_WAREHOUSE.getId()
							|| row.getInt(3) == StorageType.MARKET_WAREHOUSE.getId()))
							throw new SQLException("Companion item custody mismatch: " + item.getObjectId());
					}
				}
			} finally {
				try (PreparedStatement c1 = newCustody; PreparedStatement c2 = existingCustody) {}
			}
			if (!deleteItems(connection, items.stream().filter(Persistable.DELETED).toList())
				|| !insertItems(connection, items.stream().filter(Persistable.NEW).toList(), player.getObjectId(), null, null)
				|| !updateItems(connection, items.stream().filter(Persistable.CHANGED).toList(), player.getObjectId(), null, null))
				throw new SQLException("Companion inventory transaction failed");
			return items;
		} catch (SQLException | RuntimeException e) { markCompanionInventoryDirty(player); throw e; }
	}

	/** Native item setters can be dirty while their enclosing storage is already clean.
	 * Include every private pending item without clearing item state before commit. */
	private static List<Item> companionPendingItems(Player player) throws SQLException {
		List<Item> candidates = new ArrayList<>(player.getDirtyItemsToUpdate());
		for (StorageType type : StorageType.values()) {
			if (type == StorageType.ACCOUNT_WAREHOUSE || type == StorageType.LEGION_WAREHOUSE || type == StorageType.MARKET_WAREHOUSE) continue;
			var storage = player.getStorage(type.getId());
			if (storage != null) {
				candidates.addAll(storage.getItemsWithKinah());
				if (storage.getDeletedItems() != null) candidates.addAll(storage.getDeletedItems());
			}
		}
		candidates.addAll(player.getEquipment().getEquippedItems());
		var pending = new java.util.LinkedHashMap<Integer, Item>();
		for (Item item : candidates) {
			if (!Persistable.NEW.or(Persistable.CHANGED).or(Persistable.DELETED).test(item)) continue;
			Item previous = pending.putIfAbsent(item.getObjectId(), item);
			if (previous != null && previous != item) throw new SQLException("Conflicting companion pending item identities: " + item.getObjectId());
		}
		return List.copyOf(pending.values());
	}

	public static void companionInventoryCommitted(List<Item> items) {
		List<Item> deleted = items.stream().filter(Persistable.DELETED).toList();
		for (Item item : items) item.setPersistentState(PersistentState.UPDATED);
		IDFactory.getInstance().releaseObjectIds(deleted);
	}

	public static void markCompanionInventoryDirty(Player player) {
		for (StorageType type : StorageType.values()) {
			if (type == StorageType.ACCOUNT_WAREHOUSE || type == StorageType.LEGION_WAREHOUSE || type == StorageType.MARKET_WAREHOUSE) continue;
			var storage = player.getStorage(type.getId());
			if (storage != null) storage.setPersistentState(Storage.PersistentState.UPDATE_REQUIRED);
		}
		player.getEquipment().setPersistentState(Storage.PersistentState.UPDATE_REQUIRED);
	}

	private static boolean storePlayerInventory(Player player) {
        if (player.getLegion() != null) synchronized (com.aionemu.gameserver.model.team.legion.LegionWarehouse.CUSTODY_LOCK) {
            return storePlayerInventoryNative(player);
        }
        return storePlayerInventoryNative(player);
    }
    private static boolean storePlayerInventoryNative(Player player) {
		int playerId = player.getObjectId();
		Integer accountId = player.getAccount() != null ? player.getAccount().getId() : null;
		Integer legionId = player.getLegion() != null ? player.getLegion().getLegionId() : null;

		List<Item> allPlayerItems = player.getDirtyItemsToUpdate();
		boolean saved = store(allPlayerItems, playerId, accountId, legionId);
		if (!saved) {
			for (StorageType type : StorageType.values()) {
				Storage storage = player.getStorage(type.getId());
				if (storage != null) storage.setPersistentState(Storage.PersistentState.UPDATE_REQUIRED);
			}
			player.getEquipment().setPersistentState(Storage.PersistentState.UPDATE_REQUIRED);
		}
		return saved;
	}

	public static Item loadTransactionItem(Connection connection, int objectId) throws SQLException {
		try (PreparedStatement s = connection.prepareStatement("SELECT * FROM inventory WHERE item_unique_id=?")) {
			s.setInt(1,objectId);
			try (ResultSet r = s.executeQuery()) {
				if (!r.next()) throw new SQLException("Transferred item row is missing");
				Item item = constructItem(r.getInt("item_location"), r);
				if (item == null) throw new SQLException("Transferred item template is disabled: " + objectId);
				return item;
			}
		}
	}

	public static boolean store(Item item, Player player) {
		int playerId = player.getObjectId();
		int accountId = player.getAccount().getId();
		Integer legionId = player.getLegion() != null ? player.getLegion().getLegionId() : null;

		return store(item, playerId, accountId, legionId);
	}

	public static boolean store(List<Item> items, int playerId) {

		Integer accountId = null;
		Integer legionId = null;

		for (Item item : items) {

			if (accountId == null && (item.getItemLocation() == StorageType.ACCOUNT_WAREHOUSE.getId() || item.getItemLocation() == StorageType.MARKET_WAREHOUSE.getId())) {
				accountId = loadPlayerAccountId(playerId);
			}

			if (legionId == null && item.getItemLocation() == StorageType.LEGION_WAREHOUSE.getId()) {
				int localLegionId = loadLegionId(playerId);
				if (localLegionId > 0)
					legionId = localLegionId;
			}
		}

		return store(items, playerId, accountId, legionId);
	}

	public static boolean store(List<Item> items, Integer playerId, Integer accountId, Integer legionId) {
        if (legionId != null) synchronized (com.aionemu.gameserver.model.team.legion.LegionWarehouse.CUSTODY_LOCK) {
            if (com.aionemu.gameserver.model.team.legion.LegionWarehouse.custodyHeld(legionId)) return false;
            return storeNative(items, playerId, accountId, legionId);
        }
        return storeNative(items, playerId, accountId, legionId);
    }
    private static boolean storeNative(List<Item> items, Integer playerId, Integer accountId, Integer legionId) {
		if (playerId != null && quarantinedPlayers.contains(playerId)) return false;
		Collection<Item> itemsToUpdate = items.stream().filter(Persistable.CHANGED).collect(Collectors.toList());
		Collection<Item> itemsToInsert = items.stream().filter(Persistable.NEW).collect(Collectors.toList());
		Collection<Item> itemsToDelete = items.stream().filter(Persistable.DELETED).collect(Collectors.toList());

		boolean deleteResult = false;
		boolean insertResult = false;
		boolean updateResult = false;

		try (Connection con = DatabaseFactory.getConnection()) {
			con.setAutoCommit(false);
			deleteResult = deleteItems(con, itemsToDelete);
			insertResult = insertItems(con, itemsToInsert, playerId, accountId, legionId);
			updateResult = updateItems(con, itemsToUpdate, playerId, accountId, legionId);
			if (deleteResult && insertResult && updateResult) con.commit();
			else { con.rollback(); return false; }
		} catch (SQLException e) {
			log.error("Can't save inventory for player: {}", playerId, e);
			return false;
		}

		for (Item item : items) {
			item.setPersistentState(PersistentState.UPDATED);
		}

		if (deleteResult)
			IDFactory.getInstance().releaseObjectIds(itemsToDelete);

		return deleteResult && insertResult && updateResult;
	}

	/** Insert a newly allocated item as part of the caller's market transaction. Does not commit. */
	public static boolean insertTransactionItem(Connection connection, Item item, Player player) {
		return insertItems(connection, List.of(item), player.getObjectId(), player.getAccount().getId(), null);
	}

	/** Insert a newly allocated transaction item, surfacing SQL errors so callers can retry transient lock races. */
	public static void insertTransactionItemOrThrow(Connection connection, Item item, Player player) throws SQLException {
		insertItemsOrThrow(connection, List.of(item), player.getObjectId(), player.getAccount().getId(), null);
	}

	public static boolean insertTransactionMarketItem(Connection connection, Item item, int account) {
		return insertItems(connection,List.of(item),null,account,null);
	}

	public static List<Item> storeCompanionLegionInventory(Connection connection, com.aionemu.gameserver.model.team.legion.Legion legion) throws SQLException {
        if (connection.getAutoCommit() || !Thread.holdsLock(com.aionemu.gameserver.model.team.legion.LegionWarehouse.CUSTODY_LOCK)
            || com.aionemu.gameserver.model.team.legion.LegionWarehouse.custodyHeld(legion.getLegionId())) throw new SQLException("Shared custody lock required");
        List<Item> items = new ArrayList<>(legion.getLegionWarehouse().getItemsWithKinah());
        items.addAll(legion.getLegionWarehouse().getDeletedItems());
        items = items.stream().filter(Persistable.NEW.or(Persistable.CHANGED).or(Persistable.DELETED)).toList();
        try (var s = connection.prepareStatement("SELECT item_owner,item_id,item_location FROM inventory WHERE item_unique_id=? FOR UPDATE")) {
            for (Item item : items) {
                if (item.getItemLocation()!=3) throw new SQLException("Shared checkpoint contains private item");
                s.setInt(1,item.getObjectId());
                try (var row=s.executeQuery()) {
                    if (row.next()) { if (row.getInt(1)!=legion.getLegionId() || row.getInt(2)!=item.getItemId() || row.getInt(3)!=3) throw new SQLException("Shared item custody mismatch"); }
                    else if (item.getPersistentState()!=PersistentState.NEW) throw new SQLException("Shared checkpoint row missing");
                }
            }
        }
        if (!deleteItems(connection,items.stream().filter(Persistable.DELETED).toList())
            || !insertItems(connection,items.stream().filter(Persistable.NEW).toList(),null,null,legion.getLegionId())
            || !updateItems(connection,items.stream().filter(Persistable.CHANGED).toList(),null,null,legion.getLegionId())) throw new SQLException("Shared checkpoint failed");
        return items;
    }

    private static int getItemOwnerId(Item item, Integer playerId, Integer accountId, Integer legionId) {
		if (item.getItemLocation() == StorageType.ACCOUNT_WAREHOUSE.getId() || item.getItemLocation() == StorageType.MARKET_WAREHOUSE.getId()) {
			return accountId;
		}

		if (item.getItemLocation() == StorageType.LEGION_WAREHOUSE.getId()) {
			return legionId != null ? legionId : playerId;
		}

		return playerId;
	}

	private static boolean insertItems(Connection con, Collection<Item> items, Integer playerId, Integer accountId, Integer legionId) {
		try {
			insertItemsOrThrow(con, items, playerId, accountId, legionId);
			return true;
		} catch (Exception e) {
			log.error("Failed to execute insert batch", e);
			return false;
		}
	}

	private static void insertItemsOrThrow(Connection con, Collection<Item> items, Integer playerId, Integer accountId, Integer legionId) throws SQLException {
		if (GenericValidator.isBlankOrNull(items)) {
			return;
		}

		try (PreparedStatement stmt = con.prepareStatement(INSERT_QUERY)) {
			for (Item item : items) {
				stmt.setInt(1, item.getObjectId());
				stmt.setInt(2, item.getItemTemplate().getTemplateId());
				stmt.setLong(3, item.getItemCount());
				stmt.setObject(4, item.getItemColor(), Types.INTEGER); // supports inserting null value
				stmt.setInt(5, item.getColorExpireTime());
				stmt.setString(6, item.getItemCreator());
				stmt.setInt(7, item.getExpireTime());
				stmt.setInt(8, item.getActivationCount());
				stmt.setInt(9, getItemOwnerId(item, playerId, accountId, legionId));
				stmt.setBoolean(10, item.isEquipped());
				stmt.setInt(11, item.isSoulBound() ? 1 : 0);
				stmt.setLong(12, item.getEquipmentSlot());
				stmt.setInt(13, item.getItemLocation());
				stmt.setInt(14, item.getEnchantLevel());
				stmt.setInt(15, item.getEnchantBonus());
				stmt.setInt(16, item.getItemSkinTemplate().getTemplateId());
				stmt.setInt(17, item.getFusionedItemId());
				stmt.setInt(18, item.getOptionalSockets());
				stmt.setInt(19, item.getFusionedItemOptionalSockets());
				stmt.setInt(20, item.getChargePoints());
				stmt.setInt(21, item.getTuneCount());
				stmt.setInt(22, item.getBonusStatsId());
				stmt.setInt(23, item.getFusionedItemBonusStatsId());
				stmt.setInt(24, item.getTempering());
				stmt.setInt(25, item.getPackCount());
				stmt.setBoolean(26, item.isAmplified());
				stmt.setInt(27, item.getBuffSkill());
				stmt.setInt(28, item.getRndPlumeBonusValue());
				stmt.setInt(29, item.getRankLimitExpireTime());
				stmt.addBatch();
			}

			stmt.executeBatch();
		}
	}

	private static boolean updateItems(Connection con, Collection<Item> items, Integer playerId, Integer accountId, Integer legionId) {

		if (GenericValidator.isBlankOrNull(items)) {
			return true;
		}

		try (PreparedStatement stmt = con.prepareStatement(UPDATE_QUERY)) {
			for (Item item : items) {
				stmt.setLong(1, item.getItemCount());
				stmt.setObject(2, item.getItemColor(), Types.INTEGER); // supports inserting null value
				stmt.setInt(3, item.getColorExpireTime());
				stmt.setString(4, item.getItemCreator());
				stmt.setInt(5, item.getExpireTime());
				stmt.setInt(6, item.getActivationCount());
				stmt.setInt(7, getItemOwnerId(item, playerId, accountId, legionId));
				stmt.setBoolean(8, item.isEquipped());
				stmt.setInt(9, item.isSoulBound() ? 1 : 0);
				stmt.setLong(10, item.getEquipmentSlot());
				stmt.setInt(11, item.getItemLocation());
				stmt.setInt(12, item.getEnchantLevel());
				stmt.setInt(13, item.getEnchantBonus());
				stmt.setInt(14, item.getItemSkinTemplate().getTemplateId());
				stmt.setInt(15, item.getFusionedItemId());
				stmt.setInt(16, item.getOptionalSockets());
				stmt.setInt(17, item.getFusionedItemOptionalSockets());
				stmt.setInt(18, item.getChargePoints());
				stmt.setInt(19, item.getTuneCount());
				stmt.setInt(20, item.getBonusStatsId());
				stmt.setInt(21, item.getFusionedItemBonusStatsId());
				stmt.setInt(22, item.getTempering());
				stmt.setInt(23, item.getPackCount());
				stmt.setBoolean(24, item.isAmplified());
				stmt.setInt(25, item.getBuffSkill());
				stmt.setInt(26, item.getRndPlumeBonusValue());
				stmt.setInt(27, item.getRankLimitExpireTime());
				stmt.setInt(28, item.getObjectId());
				stmt.addBatch();
			}

			stmt.executeBatch();
		} catch (Exception e) {
			log.error("Failed to execute update batch", e);
			return false;
		}
		return true;
	}

	private static boolean deleteItems(Connection con, Collection<Item> items) {

		if (GenericValidator.isBlankOrNull(items)) {
			return true;
		}

		try (PreparedStatement stmt = con.prepareStatement(DELETE_QUERY)) {
			for (Item item : items) {
				stmt.setInt(1, item.getObjectId());
				stmt.addBatch();
			}

			stmt.executeBatch();
		} catch (Exception e) {
			log.error("Failed to execute delete batch", e);
			return false;
		}
		return true;
	}

	/**
	 * Since inventory is not using FK - need to clean items
	 */
	public static boolean deletePlayerOrLegionItems(int playerOrLegionId) {
		try (Connection con = DatabaseFactory.getConnection(); PreparedStatement stmt = con.prepareStatement(DELETE_CLEAN_QUERY)) {
			stmt.setInt(1, playerOrLegionId);
			stmt.execute();
		} catch (Exception e) {
			log.error("Error deleting all player or legion items. playerOrLegionId: {}", playerOrLegionId, e);
			return false;
		}
		return true;
	}

	public static void deleteAccountWH(int accountId) {
		try (Connection con = DatabaseFactory.getConnection(); PreparedStatement stmt = con.prepareStatement(DELETE_ACCOUNT_WH)) {
			stmt.setInt(1, accountId);
			stmt.execute();
		} catch (Exception e) {
			log.error("Error deleting all items from account WH. AccountId: {}", accountId, e);
		}
	}

	public static int[] getUsedIDs() {
		try (Connection con = DatabaseFactory.getConnection();
				 PreparedStatement stmt = con.prepareStatement("SELECT item_unique_id FROM inventory", ResultSet.TYPE_SCROLL_INSENSITIVE,
					 ResultSet.CONCUR_READ_ONLY)) {
			ResultSet rs = stmt.executeQuery();
			rs.last();
			int count = rs.getRow();
			rs.beforeFirst();
			int[] ids = new int[count];
			for (int i = 0; rs.next(); i++)
				ids[i] = rs.getInt("item_unique_id");
			return ids;
		} catch (SQLException e) {
			log.error("Can't get list of IDs from inventory table", e);
			return null;
		}
	}

}
