package com.aionemu.gameserver.services;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

import com.aionemu.commons.database.DatabaseFactory;
import com.aionemu.gameserver.GameServer;
import com.aionemu.gameserver.configs.main.GSConfig;
import com.aionemu.gameserver.configs.main.CentralMarketSimulationConfig;
import com.aionemu.gameserver.dao.InventoryDAO;
import com.aionemu.gameserver.dao.ItemStoneListDAO;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.model.gameobjects.Item;
import com.aionemu.gameserver.model.gameobjects.Persistable.PersistentState;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.items.storage.*;
import com.aionemu.gameserver.model.templates.item.ItemTemplate;
import com.aionemu.gameserver.model.templates.item.enums.ItemGroup;
import com.aionemu.gameserver.restrictions.PlayerRestrictions;
import com.aionemu.gameserver.services.item.*;
import com.aionemu.gameserver.services.trade.EconomyPrices;
import com.aionemu.gameserver.services.item.ItemPacketService.ItemDeleteType;
import com.aionemu.gameserver.services.item.ItemPacketService.ItemUpdateType;
import com.aionemu.gameserver.utils.idfactory.IDFactory;
import com.aionemu.gameserver.world.World;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Account-wide market custody, transactional escrow and persistent order matching. */
public final class CentralMarketService {
	private static final Logger log = LoggerFactory.getLogger(CentralMarketService.class);
	private static final int MARKET = StorageType.MARKET_WAREHOUSE.getId();
	private static final ReentrantLock LOCK = new ReentrantLock(false);
	// JDBC maintenance must never occupy the shared gameplay scheduler. One worker
	// preserves the existing fixed-rate cadence and non-overlapping transactions.
	private static final ScheduledExecutorService MAINTENANCE = Executors.newSingleThreadScheduledExecutor(task -> {
		Thread thread = new Thread(task, "CentralMarket-maintenance");
		thread.setDaemon(true);
		return thread;
	});
	private static List<ItemTemplate> templates = List.of();
	private static Map<Integer,String> catalogCategories = Map.of();
	private static volatile boolean ready;
	private static long nextOpenScan;
	private static long housekeepingAt;
	private static final String COPY_COLUMNS = "item_id,item_count,item_color,color_expires,item_creator,expire_time,activation_count,item_owner,is_equipped,is_soul_bound,slot,item_location,enchant,enchant_bonus,item_skin,fusioned_item,optional_socket,optional_fusion_socket,charge,tune_count,rnd_bonus,fusion_rnd_bonus,tempering,pack_count,is_amplified,buff_skill,rnd_plume_bonus,rank_limit_expire_time";

	private CentralMarketService() {}

	public static void start() throws Exception {
		if (!CentralMarketSimulationConfig.MARKET_ENABLED) {
			ready = false;
			log.info("Central Market is disabled by configuration (gameserver.central.market.enable = false)");
			return;
		}
		try (Connection c = DatabaseFactory.getConnection()) {
			cleanupCancelledSimulation(c);
		}
		CentralMarketHttpService.loadIcons();
		try (Connection c = DatabaseFactory.getConnection(); Statement s = c.createStatement()) {
			String sql = Files.readString(Path.of("config/central-market/schema.sql"));
			for (String statement : sql.split(";")) if (!statement.isBlank()) s.execute(statement);
			for(var engine:rows(c,"SELECT TABLE_NAME,ENGINE FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE() AND (TABLE_NAME IN ('inventory','item_stones') OR TABLE_NAME LIKE 'central_market_%')"))
				if(!"InnoDB".equalsIgnoreCase(str(engine,"ENGINE"))) throw new SQLException("Central Market requires InnoDB: "+str(engine,"TABLE_NAME"));
		}
		templates = DataManager.ITEM_DATA.getItemTemplates().stream().filter(CentralMarketService::eligible)
			.sorted(Comparator.comparing(ItemTemplate::getName)).toList();
		catalogCategories = templates.stream().collect(Collectors.toUnmodifiableMap(ItemTemplate::getTemplateId,CentralMarketService::category));
		try (Connection c = DatabaseFactory.getConnection()) {
			c.setAutoCommit(false);
			long seedNow = System.currentTimeMillis();
			try (PreparedStatement seedStmt = c.prepareStatement(
				"INSERT IGNORE INTO central_market_catalog(variant,item_id,enchant,tempering,base_price,floor_price,ceiling_price,updated_at,previous_price) VALUES(?,?,0,0,?,?,?,?,?)")) {
				int seeded = 0;
				for (ItemTemplate t : templates) {
					long seed = economySeed(t, 0, 0);
					bind(seedStmt, t.getTemplateId() + ":0:0", t.getTemplateId(), seed, Math.max(1, seed / 2), Math.min(CentralMarketRules.MAX_KINAH, seed * 2), seedNow, seed);
					seedStmt.addBatch();
					if (++seeded % 1000 == 0) seedStmt.executeBatch();
				}
				seedStmt.executeBatch();
			}
			// Retire obsolete virtual quotes before any matching; never cancel a human's order or escrow.
			CentralMarketSimulation.disable(c);
			migrateEconomy(c);
			reappraise(c);
			reappraisePriceScale(c);
			// Give untouched rows created with default updated_at=0 their full 8-hour window before demand drift.
			update(c, "UPDATE central_market_catalog SET updated_at=? WHERE updated_at=0", seedNow);
			CentralMarketSettlement.migrate(c);
			List<Integer> startupMergedIds = new ArrayList<>();
			int consolidated = consolidateExistingMarketStacks(c, startupMergedIds);
			c.commit();
			for (int releasedId : startupMergedIds) IDFactory.getInstance().releaseId(releasedId);
			if (consolidated > 0) log.info("Central Market startup consolidated {} duplicate stackable Market Warehouse rows", consolidated);
		}
		ready = true;
		long tick=Math.max(1000,Math.min(5000,Math.max(1,CentralMarketSimulationConfig.TICK_SECONDS)*1000L));
		MAINTENANCE.scheduleWithFixedDelay(CentralMarketService::maintain, 1000, tick, TimeUnit.MILLISECONDS);
		CentralMarketOnlineService.start();
		log.info("Central Market ready: {} tradeable templates, database custody enabled", templates.size());
	}

	/** Runs before schema/index upgrades, using its own autocommit connection so every batch survives a restart. */
	static long cleanupCancelledSimulation(Connection c) throws SQLException {
		if (!c.getAutoCommit()) throw new SQLException("Central Market startup cleanup requires autocommit");
		Set<String> tables = new HashSet<>();
		for (var table : rows(c, "SELECT TABLE_NAME name,ENGINE engine FROM information_schema.TABLES WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME IN ('central_market_orders','central_market_trades','central_market_cleanup')")) {
			if (!"InnoDB".equalsIgnoreCase(str(table,"engine"))) throw new SQLException("Central Market requires InnoDB: " + str(table,"name"));
			tables.add(str(table,"name"));
		}
		if (!tables.contains("central_market_orders") || !tables.contains("central_market_trades")) return 0;
		boolean pending = tables.contains("central_market_cleanup") && row(c,"SELECT id FROM central_market_cleanup WHERE id=1") != null;
		String dead = "account_id=0 AND state='CANCELLED' AND id NOT IN (SELECT buy_order FROM central_market_trades) AND id NOT IN (SELECT sell_order FROM central_market_trades)";
		if (!pending && lng(row(c,"SELECT COUNT(*) n FROM (SELECT id FROM central_market_orders WHERE " + dead + " LIMIT 20001) candidates"),"n") <= 20000) return 0;
		log.info("Central Market startup cleanup beginning, committing up to 20000 obsolete simulation orders per batch");
		// Keep the compaction obligation durable, including a crash after the final DELETE.
		update(c,"CREATE TABLE IF NOT EXISTS central_market_cleanup (id TINYINT NOT NULL PRIMARY KEY) ENGINE=InnoDB");
		update(c,"INSERT IGNORE INTO central_market_cleanup(id) VALUES(1)");
		long started = System.nanoTime(), reported = started, deleted = 0;
		try (Statement s = c.createStatement()) {
			while (true) {
				if (Thread.currentThread().isInterrupted()) throw new SQLException("Central Market startup cleanup interrupted; committed batches will resume next start");
				int batch = s.executeUpdate("DELETE FROM central_market_orders WHERE " + dead + " LIMIT 20000");
				if (batch == 0) break;
				deleted += batch;
				long now = System.nanoTime();
				if (deleted == batch || now - reported >= TimeUnit.SECONDS.toNanos(5)) {
					log.info("Central Market startup cleanup committed {} orders, {} orders/second", deleted, Math.round(deleted / Math.max(0.001,(now-started)/1_000_000_000.0)));
					reported = now;
				}
			}
			if (Thread.currentThread().isInterrupted()) throw new SQLException("Central Market startup compaction interrupted; it will resume next start");
			log.info("Central Market startup cleanup committed {} orders, compacting central_market_orders", deleted);
			boolean optimized = false;
			String problem = "no OK status";
			try (ResultSet result = s.executeQuery("OPTIMIZE TABLE central_market_orders")) {
				while (result.next()) {
					String type = result.getString("Msg_type"), message = result.getString("Msg_text");
					if ("error".equalsIgnoreCase(type)) problem = message;
					if ("status".equalsIgnoreCase(type) && "OK".equalsIgnoreCase(message)) optimized = true;
				}
			} catch (SQLException e) {
				problem = e.getMessage();
			}
			// Compaction only returns disk space; a failure must not keep the market closed. The marker row retries it next start.
			if (!optimized) {
				log.warn("Central Market startup compaction did not finish ({}); the market starts anyway and retries it next start", problem);
				return deleted;
			}
		}
		update(c,"DELETE FROM central_market_cleanup WHERE id=1");
		log.info("Central Market startup cleanup complete, {} orders committed in {} seconds including compaction", deleted, TimeUnit.NANOSECONDS.toSeconds(System.nanoTime()-started));
		return deleted;
	}

	public static boolean isReady() {
		return ready;
	}

	/** Ends maintenance before the database pool closes; a pass already running finishes its transaction. */
	public static void stop() {
		CentralMarketOnlineService.stop();
		MAINTENANCE.shutdown();
		try {
			if(!MAINTENANCE.awaitTermination(30,TimeUnit.SECONDS)) log.warn("Central Market maintenance is still finishing a pass at shutdown");
		} catch(InterruptedException e) { Thread.currentThread().interrupt(); }
	}

	public static boolean eligible(ItemTemplate t) {
		if (!ItemEligibility.isPlayerItem(t) || !visibleInStorage(t) || !CentralMarketHttpService.hasClientItem(t.getTemplateId()) || t.isKinah() || t.getExtraInventoryId() >= 0 || t.getPrice() < 0)
			return false;
		String n = t.getName().toLowerCase(Locale.ROOT);
		return !n.isBlank() && !n.matches(".*(test|debug|dummy|prototype|placeholder|prop weapon|prop sword).*") && !n.matches(".*\\bprop\\s*(sword|dagger|bow|staff|shield|mace).*") && !n.endsWith(" form") && !n.contains("npc")
			&& !n.startsWith("[temp");
	}

	static boolean visibleInStorage(ItemTemplate t) {
		return t.getItemGroup() != ItemGroup.QUEST && t.getExtraInventoryId() < 1;
	}

	static String category(ItemTemplate t) {
		if (t.isWeapon()) return "Weapons";
		String g = t.getItemGroup().name();
		if (g.matches(".*(RING|EARRING|NECKLACE|BELT|PLUME|WING).*")) return "Accessories";
		if (t.isArmor()) return "Armor";
		if (g.matches(".*(MANASTONE|ENCHANTMENT|TAMPERING).*")) return "Enhancement";
		if (g.matches(".*(FLUX|MATERIAL|GATHERABLE|ORE|WOOD).*")) return "Materials";
		if (g.matches(".*(DRINK|FOOD|SCROLL|POTION).*")) return "Consumables";
		if (t.isStigma()) return "Stigmas";
		return "Other";
	}

	static String variant(Item i) {
		String key = i.getItemId() + ":" + i.getEnchantLevel() + ":" + i.getTempering();
		// Exact variants prevent orders for plain gear receiving altered sockets, skins or rolls.
		String attributes = i.getItemSkinTemplate().getTemplateId() + ":" + i.getFusionedItemId() + ":" + i.getBonusStatsId()
			+ ":" + i.getFusionedItemBonusStatsId() + ":" + i.getGodStoneId() + ":" + (i.getGodStone()==null?0:i.getGodStone().getActivatedCount()) + ":" + i.getItemColor() + ":" + i.getPackCount()
			+ ":" + i.getEnchantBonus() + ":" + i.getOptionalSockets() + ":" + i.getFusionedItemOptionalSockets()
			+ ":" + i.getChargePoints() + ":" + i.getBuffSkill() + ":" + i.getRndPlumeBonusValue() + ":" + i.getTuneCount() + ":" + i.isAmplified()
			+ ":" + i.getItemStones().stream().map(s -> s.getSlot() + ":" + s.getItemId()).sorted().collect(Collectors.joining(","))
			+ ":" + i.getFusionStones().stream().map(s -> s.getSlot() + ":" + s.getItemId()).sorted().collect(Collectors.joining(","))
			+ ":" + (i.getIdianStone()==null ? "" : i.getIdianStone().getItemId()+":"+i.getIdianStone().getPolishNumber()+":"+i.getIdianStone().getPolishCharge());
		if (i.getItemSkinTemplate().getTemplateId() != i.getItemId() || i.getFusionedItemId() != 0 || i.getBonusStatsId() != 0
			|| i.getGodStoneId() != 0 || i.getItemColor() != null || i.getPackCount() != 0 || i.getEnchantBonus() != 0
			|| i.getOptionalSockets() != 0 || i.getChargePoints() != 0 || i.getBuffSkill() != 0 || i.getRndPlumeBonusValue() != 0 || i.hasManaStones()
			|| (i.getTuneCount()!=0 && i.getTuneCount()!=-1) || i.isAmplified()!= (i.getItemTemplate().getEnchantType()==1) || i.getIdianStone()!=null || !i.getFusionStones().isEmpty()) {
			try { key += ":" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(attributes.getBytes(StandardCharsets.UTF_8))).substring(0, 24); }
			catch (Exception e) { throw new IllegalStateException(e); }
		}
		return key;
	}

	static void catalog(Connection c, ItemTemplate t, String key, int enchant, int tempering) throws SQLException {
		long seed = economySeed(t,enchant,tempering);
		update(c, "INSERT IGNORE INTO central_market_catalog(variant,item_id,enchant,tempering,base_price,floor_price,ceiling_price,updated_at,previous_price) VALUES(?,?,?,?,?,?,?,?,?)",
			key, t.getTemplateId(), enchant, tempering, seed, Math.max(1, seed / 2), Math.min(CentralMarketRules.MAX_KINAH, seed * 2), System.currentTimeMillis(), seed);
	}

	public static long scalePrice(ItemTemplate t, long rawPrice) {
		int scale = Math.clamp(CentralMarketSimulationConfig.PRICE_SCALE_PERCENT, 10, 10000);
		if (scale == 100)
			return rawPrice;
		long scaled = java.math.BigInteger.valueOf(Math.max(1L, rawPrice))
			.multiply(java.math.BigInteger.valueOf(scale))
			.divide(java.math.BigInteger.valueOf(100))
			.min(java.math.BigInteger.valueOf(CentralMarketRules.MAX_KINAH))
			.longValueExact();
		long floor = t == null ? 1L : EconomyPrices.retailFloor(t);
		return Math.max(floor, Math.max(1L, scaled));
	}

	private static long economySeed(ItemTemplate t,int enchant,int tempering) {
		return scalePrice(t, EconomyPrices.enhanced(t,enchant,tempering));
	}

	/** Existing databases need the same appraisal as new entries, once. No player assets are rewritten. */
	private static void migrateEconomy(Connection c) throws SQLException {
		if(row(c,"SELECT version FROM central_market_economy_versions WHERE version=2")!=null)return;
		try(var statement=c.prepareStatement("UPDATE central_market_catalog SET previous_price=base_price,base_price=?,floor_price=?,ceiling_price=?,updated_at=? WHERE variant=?")) {
			int count=0;
			for(var entry:rows(c,"SELECT variant,item_id,enchant,tempering FROM central_market_catalog")) {
				var template=DataManager.ITEM_DATA.getItemTemplate((int)lng(entry,"item_id"));
				if(template==null || !eligible(template))continue;
				long seed=economySeed(template,(int)lng(entry,"enchant"),(int)lng(entry,"tempering"));
				bind(statement,seed,Math.max(1,seed/2),Math.min(CentralMarketRules.MAX_KINAH,seed*2),System.currentTimeMillis(),str(entry,"variant"));statement.addBatch();
				if(++count%500==0)statement.executeBatch();
			}
			statement.executeBatch();
		}
		update(c,"INSERT INTO central_market_economy_versions VALUES(2,?)",System.currentTimeMillis());
	}

	/**
	 * Economy v3 (owner feedback, 9 Nov): catalogue prices were set once and never re-appraised, so boxes and other
	 * items kept values from older appraisals (furniture and cash-wrap boxes at ~100 Kinah holding items worth millions;
	 * some rows still carried the v1 floor/ceiling). Every eligible row takes today's appraisal, with MarketPolicy factors.
 * v4 (9 Nov): feedback removals moved to the Black Cloud Marketplace; Bootleg gear priced as its original.
	 * v5 (9 Nov economy audit): crafted goods at least their material cost; shops whose NPC never spawns no longer cap prices.
	 * Player orders, escrow and items are untouched; recorded trades remain.
	 */
	static final int ECONOMY_VERSION=5;
	private static void reappraise(Connection c) throws SQLException {
		if(row(c,"SELECT version FROM central_market_economy_versions WHERE version=?",ECONOMY_VERSION)!=null)return;
		int count=0;
		try(var statement=c.prepareStatement("UPDATE central_market_catalog SET previous_price=base_price,base_price=?,floor_price=?,ceiling_price=?,updated_at=? WHERE variant=?")) {
			for(var entry:rows(c,"SELECT variant,item_id,enchant,tempering FROM central_market_catalog")) {
				var template=DataManager.ITEM_DATA.getItemTemplate((int)lng(entry,"item_id"));
				if(template==null || !eligible(template))continue;
				long seed=economySeed(template,(int)lng(entry,"enchant"),(int)lng(entry,"tempering"));
				bind(statement,seed,Math.max(1,seed/2),Math.min(CentralMarketRules.MAX_KINAH,seed*2),System.currentTimeMillis(),str(entry,"variant"));statement.addBatch();
				if(++count%500==0)statement.executeBatch();
			}
			statement.executeBatch();
		}
		update(c,"INSERT INTO central_market_economy_versions VALUES(?,?)",ECONOMY_VERSION,System.currentTimeMillis());
		log.info("Central Market economy v{}: {} catalogue rows re-appraised",ECONOMY_VERSION,count);
	}

	private static void reappraisePriceScale(Connection c) throws SQLException {
		int scale = Math.clamp(CentralMarketSimulationConfig.PRICE_SCALE_PERCENT, 10, 10000);
		update(c, "CREATE TABLE IF NOT EXISTS central_market_settings (setting_key VARCHAR(64) NOT NULL PRIMARY KEY, setting_value VARCHAR(64) NOT NULL, updated_at BIGINT NOT NULL) ENGINE=InnoDB");
		var saved = row(c, "SELECT setting_value FROM central_market_settings WHERE setting_key='price_scale_percent'");
		int previous = saved == null ? 100 : Integer.parseInt(str(saved, "setting_value"));
		if (previous == scale)
			return;
		int count = 0;
		try (var statement = c.prepareStatement("UPDATE central_market_catalog SET previous_price=base_price,base_price=?,floor_price=?,ceiling_price=?,updated_at=? WHERE variant=?")) {
			for (var entry : rows(c, "SELECT variant,item_id,enchant,tempering FROM central_market_catalog")) {
				var template = DataManager.ITEM_DATA.getItemTemplate((int) lng(entry, "item_id"));
				if (template == null || !eligible(template))
					continue;
				long seed = economySeed(template, (int) lng(entry, "enchant"), (int) lng(entry, "tempering"));
				bind(statement, seed, Math.max(1, seed / 2), Math.min(CentralMarketRules.MAX_KINAH, seed * 2), System.currentTimeMillis(), str(entry, "variant"));
				statement.addBatch();
				if (++count % 500 == 0)
					statement.executeBatch();
			}
			statement.executeBatch();
		}
		update(c, "INSERT INTO central_market_settings(setting_key,setting_value,updated_at) VALUES('price_scale_percent',?,?) ON DUPLICATE KEY UPDATE setting_value=VALUES(setting_value),updated_at=VALUES(updated_at)",
			Integer.toString(scale), System.currentTimeMillis());
		log.info("Central Market price scale changed {}% -> {}%: {} catalogue rows re-appraised", previous, scale, count);
	}

	public static String action(Player p, Map<String,String> a, String requestId) throws Exception {
		if (!ready) throw new IllegalStateException("Central Market is unavailable.");
		String preference=CentralMarketPreferences.tryAction(p,a,requestId);if(preference!=null)return preference;
		Object guard = p.getClientConnection();
		if (guard == null) throw new IllegalArgumentException("Log in to use Central Market.");
		String act = a.getOrDefault("action", "");
		if ("online".equalsIgnoreCase(a.get("channel")) && ("buy".equals(act) || "sell".equals(act))) {
			return CentralMarketOnlineService.placeOnlineOrder(p, a, requestId);
		}
		if ("cancel".equals(act)) {
			String onlineCancelled = CentralMarketOnlineService.cancelOnlineOrder(p, number(a, "order"), requestId);
			if (onlineCancelled != null) return onlineCancelled;
		}
		return execute(guard,p,a,requestId);
	}

	static void acquireLock() { LOCK.lock(); }
	static void releaseLock() { LOCK.unlock(); }
	static int splitStock(Connection c, int source, long qty, List<Integer> allocated) throws SQLException { return split(c, source, qty, allocated); }
	static void creditWallet(Connection c, int account, long amount) throws SQLException { credit(c, account, amount); }
	static Item loadMarketItem(Connection c, int account, int objectId) throws SQLException {
		var saved = row(c, "SELECT item_unique_id FROM inventory WHERE item_unique_id=? AND item_owner=? AND item_location=?", objectId, account, MARKET);
		if (saved == null) return null;
		Item item = InventoryDAO.loadTransactionItem(c, objectId);
		if (item != null) loadStones(c, List.of(item));
		return item;
	}
	@SuppressWarnings("unchecked")
	static Map<String, Object> describeItemAttributes(Item item) {
		Object attrs = itemView(item, MARKET).get("attributes");
		return attrs instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
	}

	/** A market subject: the account for people, and the character itself for bots, so proceeds never reach a human's orders or withdrawals. */
	static int subject(Player p) { return p.isPlayerBot() ? -p.getObjectId() : p.getAccount().getId(); }

	/** The caller holds the actor's session and has checkpointed it, so database counts match memory. */
	public static String companionAction(Player bot, Map<String,String> a, String requestId) throws Exception {
		if (!ready) throw new IllegalStateException("Central Market is unavailable.");
		if (!bot.isPlayerBot() || !Set.of("transfer","kinah","buy","sell","cancel","collect").contains(a.getOrDefault("action",""))) throw new IllegalArgumentException("Unknown market action.");
		if (a.containsKey("source") && !Set.of(0L,(long)MARKET).contains(number(a,"source")) || a.containsKey("target") && !Set.of(0L,(long)MARKET).contains(number(a,"target")))
			throw new IllegalArgumentException("Bots trade from their own inventory.");
		return execute(bot,bot,a,requestId);
	}

	public static final class CompanionHeld extends SQLException {
		public CompanionHeld(Throwable cause) { super("Companion market custody needs verification",cause); }
	}

	/** The market lock was busy; nothing was changed and the bot retries shortly. */
	public static final class CompanionBusy extends IllegalArgumentException {
		public CompanionBusy() { super("Central Market is busy."); }
	}

	/** Caller holds the companion actor and bot locks. Closure has one durable outcome,
	 * including returned goods and funds; a crash cannot strand half a withdrawal. */
	public static void closeCompanionPosition(Player bot) throws SQLException {
		if (!bot.isPlayerBot() || !Thread.holdsLock(bot)) throw new IllegalArgumentException("Companion custody is required.");
		LOCK.lock();
		try (Connection c = DatabaseFactory.getConnection()) {
			c.setAutoCommit(false);
			boolean attempted=false,committed=false;
			try {
				var pending=InventoryDAO.storeCompanionInventory(c,bot);
				int account=subject(bot);
				closeCompanionOrders(c,account);
				List<Item> goods=new ArrayList<>();
				for(var stock:rows(c,"SELECT s.item_unique_id,i.item_owner,i.item_location FROM central_market_stock s LEFT JOIN inventory i USING(item_unique_id) WHERE s.account_id=? FOR UPDATE",account)) {
					if(lng(stock,"item_owner")!=account || lng(stock,"item_location")!=MARKET) throw new SQLException("Companion market stock custody mismatch");
					goods.add(InventoryDAO.loadTransactionItem(c,(int)lng(stock,"item_unique_id")));
				}
				if(goods.size()!=lng(row(c,"SELECT COUNT(*) n FROM inventory WHERE item_owner=? AND item_location=?",account,MARKET),"n"))
					throw new SQLException("Untracked companion market inventory");
				loadStones(c,goods);
				var destinations=planCompanionReturn(bot,goods);
				for(var entry:destinations.entrySet()) {
					Storage storage=entry.getKey();var selected=entry.getValue();
					var plan=planBatch(selected,storage.getItems(),freeSlots(storage),false);
					for(Item item:plan.counts().keySet()) if(!plan.additions().contains(item)) {
						var saved=row(c,"SELECT item_count FROM inventory WHERE item_unique_id=? AND item_owner=? AND item_location=? FOR UPDATE",item.getObjectId(),bot.getObjectId(),storage.getStorageType().getId());
						if(saved==null || lng(saved,"item_count")!=item.getItemCount()) throw new SQLException("Companion return destination changed");
					}
					persistBatch(c,selected,plan,MARKET,storage.getStorageType().getId(),account,bot.getObjectId());
				}
				long funds=lng(row(c,"SELECT kinah FROM central_market_wallet WHERE account_id=? FOR UPDATE",account),"kinah");
				Item coin=bot.getInventory().getKinahItem();
				if(funds>0) {
					if(coin==null) throw new SQLException("Companion wallet must be checkpointed before market closure");
					var saved=row(c,"SELECT item_count FROM inventory WHERE item_unique_id=? AND item_owner=? AND item_location=0 FOR UPDATE",coin.getObjectId(),bot.getObjectId());
					if(saved==null || lng(saved,"item_count")!=bot.getInventory().getKinah()) throw new SQLException("Companion return wallet changed");
					update(c,"UPDATE inventory SET item_count=? WHERE item_unique_id=?",CentralMarketRules.add(bot.getInventory().getKinah(),funds),coin.getObjectId());
				}
				update(c,"UPDATE central_market_wallet SET kinah=0,version=version+1 WHERE account_id=?",account);
				requireCompanionClosed(c,bot.getObjectId());
				// Prepare complete private projections before attempting commit. No live objects
				// are changed until every row, capacity check and wallet update has succeeded.
				Map<Storage,List<Item>> restored=new LinkedHashMap<>();
				var storageSet=new LinkedHashSet<>(destinations.keySet());if(funds>0)storageSet.add(bot.getInventory());
				for(Storage storage:storageSet) {
					List<Item> items=new ArrayList<>();
					for(var saved:rows(c,"SELECT item_unique_id FROM inventory WHERE item_owner=? AND item_location=? AND is_equipped=0",bot.getObjectId(),storage.getStorageType().getId()))
						items.add(InventoryDAO.loadTransactionItem(c,(int)lng(saved,"item_unique_id")));
					loadStones(c,items);restored.put(storage,items);
				}
				attempted=true;c.commit();committed=true;
				InventoryDAO.companionInventoryCommitted(pending);
				for(var entry:restored.entrySet())entry.getKey().restoreCommittedItems(entry.getValue());
			} catch(SQLException|RuntimeException error) {
				if(!committed)try{c.rollback();}catch(SQLException rollback){error.addSuppressed(rollback);attempted=true;}
				if(attempted) { InventoryDAO.quarantineMarketInventory(bot.getObjectId());throw new CompanionHeld(error); }
				InventoryDAO.markCompanionInventoryDirty(bot);throw error;
			}
		} finally { LOCK.unlock(); }
	}

	private static int freeSlots(Storage storage) {
		return storage.getLimit()-(int)storage.getItems().stream().filter(i->!i.isEquipped() && i.getItemTemplate().getExtraInventoryId()<1).count();
	}
	static Map<Storage,List<Item>> planCompanionReturn(Player bot,List<Item> goods) {
		Map<Storage,List<Item>> destinations=new LinkedHashMap<>();
		for(Item item:goods) {
			boolean placed=false;
			for(int location:new int[]{0,1}) {
				Storage storage=bot.getStorage(location);
				if(storage==null || ItemRestrictionService.isItemRestrictedTo(bot,item,storage.getStorageType()))continue;
				var selected=new ArrayList<>(destinations.getOrDefault(storage,List.of()));selected.add(item);
				try{planBatch(selected,storage.getItems(),freeSlots(storage),false);}
				catch(IllegalArgumentException full){continue;}
				destinations.put(storage,selected);placed=true;break;
			}
			if(!placed)throw new IllegalArgumentException("This recruit's Inventory and private Warehouse cannot hold its returning market goods. Make space before recycling. Nothing was recycled or withdrawn.");
		}
		return destinations;
	}

	static void closeCompanionOrders(Connection c,int account) throws SQLException {
		if(account>=0 || c.getAutoCommit())throw new SQLException("Private companion closure transaction required");
		update(c,"INSERT IGNORE INTO central_market_wallet(account_id) VALUES(?)",account);
		row(c,"SELECT account_id FROM central_market_wallet WHERE account_id=? FOR UPDATE",account);
		for(var order:rows(c,"SELECT id FROM central_market_orders WHERE account_id=? AND state IN ('OPEN','QUEUED') FOR UPDATE",account))cancel(c,account,lng(order,"id"));
		for(var order:ledger(c,account).orders())if(order.gross()>0 || order.uncollected()>0)CentralMarketSettlement.collect(c,account,order.id(),6500);
		if(lng(row(c,"SELECT proceeds FROM central_market_wallet WHERE account_id=?",account),"proceeds")!=0)throw new SQLException("Unassigned companion sale proceeds");
	}

	/** Also checked in the archive transaction, after confirm has closed the market again. */
	public static void requireCompanionClosed(Connection c,int character) throws SQLException {
		int account=-character;
		if(!ledger(c,account).settled() || lng(row(c,"SELECT COALESCE(SUM(proceeds),0) n FROM central_market_wallet WHERE account_id=?",account),"n")!=0
			|| row(c,"SELECT item_unique_id FROM central_market_stock WHERE account_id=? LIMIT 1",account)!=null
			|| row(c,"SELECT item_unique_id FROM inventory WHERE item_owner=? AND item_location=? LIMIT 1",account,MARKET)!=null)
			throw new SQLException("Companion market position is not closed; archive refused");
	}

	private static String execute(Object guard, Player p, Map<String,String> a, String requestId) throws Exception {
		synchronized (guard) {
			// Bots trade on their decision worker; they retry later instead of queueing behind
			// maintenance or other traders. People still wait for their own request.
			if (!p.isPlayerBot()) LOCK.lock();
			else if (!LOCK.tryLock(50, TimeUnit.MILLISECONDS)) throw new CompanionBusy();
			try {
				if (World.getInstance().getPlayer(p.getObjectId()) != p || p.isDead() || p.isTrading() || GameServer.isShuttingDownSoon())
					throw new IllegalArgumentException("Warehouse is unavailable during trade, death or shutdown.");
				if(!p.isPlayerBot() && Set.of("transfer","transferBatch","kinah").contains(a.getOrDefault("action",""))) {
					if (!InventoryDAO.store(p)) throw new SQLException("Inventory save failed");
					ItemStoneListDAO.save(p);
				}
				int account = subject(p);
				List<Runnable> committed = new ArrayList<>();
				List<Integer> allocated = new ArrayList<>();
				try (Connection c = DatabaseFactory.getConnection()) {
					c.setAutoCommit(false);
					boolean databaseCommitted = false;
					try {
						update(c, "INSERT IGNORE INTO central_market_wallet(account_id) VALUES(?)", account);
						row(c, "SELECT * FROM central_market_wallet WHERE account_id=? FOR UPDATE", account);
						Map<String,Object> prior = row(c, "SELECT result FROM central_market_requests WHERE request_id=? AND account_id=?", requestId, account);
						if (prior != null) return str(prior,"result");
						String result = switch (a.getOrDefault("action", "")) {
							case "transfer" -> transfer(c,p,a,committed,allocated);
							case "transferBatch" -> transferBatch(c,p,a,committed);
							case "kinah" -> kinah(c,p,a,committed,allocated);
							case "buy", "sell" -> order(c,p,a,allocated,committed);
							case "cancel" -> cancel(c, account, number(a,"order"), committed);
							case "collect" -> CentralMarketSettlement.collect(c,account,number(a,"order"),AetherfallBoonService.marketReturn(p),committed);
							case "favorite" -> favorite(c,account,(int)number(a,"item"));
							case "saveSearch" -> saveSearch(c,account,a);
							default -> throw new IllegalArgumentException("Unknown market action.");
						};
						update(c,"INSERT INTO central_market_requests VALUES(?,?,?,?)",requestId,account,result,System.currentTimeMillis());
						c.commit();
						databaseCommitted = true;
						for (Runnable apply : committed) {
							try { apply.run(); }
							catch (Exception e) {
								if(p.isPlayerBot()) { InventoryDAO.quarantineMarketInventory(p.getObjectId());throw new CompanionHeld(e); }
								log.error("Committed market transfer could not refresh {}. Restoring database contents before disconnect.",p,e);
								try { for (int location : new int[]{0,1,2}) {
									int owner=location==2?account:p.getObjectId();
									List<Item> saved=new ArrayList<>();
									for(Map<String,Object> r:rows(c,"SELECT item_unique_id FROM inventory WHERE item_owner=? AND item_location=? AND is_equipped=0",owner,location)) saved.add(InventoryDAO.loadTransactionItem(c,(int)lng(r,"item_unique_id")));
									loadStones(c,saved);p.getStorage(location).restoreCommittedItems(saved);
								} } catch (Exception recoveryFailure) {
									InventoryDAO.quarantineMarketInventory(p.getObjectId());
									log.error("Market recovery failed for {}. Inventory saves blocked until a fresh login.",p,recoveryFailure);
								} finally { p.getClientConnection().close(); }
								return result+" Reconnect to refresh Inventory.";
							}
						}
						return result;
					} catch (Exception e) {
						if (!databaseCommitted) { c.rollback(); for (int id : allocated) IDFactory.getInstance().releaseId(id); }
						throw e;
					}
				}
			} finally { LOCK.unlock(); }
		}
	}

	private static String transfer(Connection c, Player p, Map<String,String> a, List<Runnable> committed, List<Integer> allocated) throws Exception {
		int source = (int)number(a,"source"), target = (int)number(a,"target"), id = (int)number(a,"object");
		long qty = number(a,"quantity");
		if (!Set.of(0,1,2,MARKET).contains(source) || !Set.of(0,1,2,MARKET).contains(target) || source == target || qty <= 0)
			throw new IllegalArgumentException("Select an item, warehouse and quantity.");
		int account = subject(p);
		Storage origin = source == MARKET ? null : p.getStorage(source);
		Storage destination = target == MARKET ? null : p.getStorage(target);
		Item item = source == MARKET ? marketItems(account).stream().filter(i -> i.getObjectId() == id).findFirst().orElse(null) : origin.getItemByObjId(id);
		if (item == null || item.isEquipped() || !visibleInStorage(item.getItemTemplate()) || item.getItemTemplate().isKinah() || qty > item.getItemCount())
			throw new IllegalArgumentException("Item or quantity changed. Refresh the warehouse.");
		if (source == MARKET && row(c,"SELECT item_unique_id FROM central_market_stock WHERE item_unique_id=? AND account_id=? AND order_id IS NULL FOR UPDATE",id,account) == null)
			throw new IllegalArgumentException("This item is reserved for a sale.");
		if (target == MARKET && (!eligible(item.getItemTemplate()) || item.getPendingTuneResult() != null))
			throw new IllegalArgumentException("This item cannot enter Market Warehouse right now.");
		Item merge = destination == null || !item.getItemTemplate().isStackable() ? null : destination.getItemsByItemId(item.getItemId()).stream()
			.filter(i -> variant(i).equals(variant(item)) && i.isSoulBound()==item.isSoulBound() && i.getExpireTime()==item.getExpireTime()
				&& i.getActivationCount()==item.getActivationCount() && i.getItemCount() <= item.getItemTemplate().getMaxStackCount() - qty).findFirst().orElse(null);
		if (destination != null && (ItemRestrictionService.isItemRestrictedTo(p,item,destination.getStorageType()) || merge == null && destination.isFull()))
			throw new IllegalArgumentException("Warehouse is full or this item cannot be stored there.");
		if (origin != null && ItemRestrictionService.isItemRestrictedFrom(p,item,origin.getStorageType()))
			throw new IllegalArgumentException("This item cannot leave its warehouse.");
		if (target == MARKET && !p.isPlayerBot() && volume(c,account) + CentralMarketRules.volume(category(item.getItemTemplate())) * qty > AetherfallBoonService.marketVolume(p))
			throw new IllegalArgumentException("Market Warehouse volume limit reached.");
		if (!item.getItemTemplate().isStackable() && qty != item.getItemCount()) throw new IllegalArgumentException("This item cannot be split.");
		boolean split = qty < item.getItemCount();
		int sourceOwner = source == 2 || source == MARKET ? account : p.getObjectId();
		Map<String,Object> persisted = row(c,"SELECT item_count FROM inventory WHERE item_unique_id=? AND item_owner=? AND item_location=? FOR UPDATE",id,sourceOwner,source);
		if (persisted == null || lng(persisted,"item_count") != item.getItemCount()) throw new IllegalArgumentException("Item changed. Refresh Warehouse.");
		if (origin != null) persistStones(c,item);
		int movedId = split ? split(c,id,qty,allocated) : id;
		int owner = target == 2 || target == MARKET ? account : p.getObjectId();
		if (target == MARKET)
			update(c,"UPDATE inventory SET item_owner=?,item_location=?,is_soul_bound=0,slot=65535 WHERE item_unique_id=?",owner,target,movedId);
		else
			update(c,"UPDATE inventory SET item_owner=?,item_location=?,slot=65535 WHERE item_unique_id=?",owner,target,movedId);
		if (source == MARKET && !split) update(c,"DELETE FROM central_market_stock WHERE item_unique_id=?",id);
		List<Integer> mergedMarketIds = new ArrayList<>();
		if (target == MARKET) {
			String key = variant(item);
			catalog(c,item.getItemTemplate(),key,item.getEnchantLevel(),item.getTempering());
			update(c,"UPDATE central_market_catalog SET attributes_json=? WHERE variant=?",com.aionemu.commons.utils.Json.write(itemView(item,MARKET).get("attributes")),key);
			update(c,"INSERT INTO central_market_stock(item_unique_id,account_id,variant) VALUES(?,?,?)",movedId,account,key);
			consolidateMarketStacks(c,account,item.getItemId(),mergedMarketIds);
		}
		long remaining = item.getItemCount() - qty;
		Item prepared = split && destination != null ? InventoryDAO.loadTransactionItem(c,movedId) : item;
		long mergedCount = merge == null ? 0 : merge.getItemCount()+qty;
		if(merge!=null) {
			update(c,"UPDATE inventory SET item_count=? WHERE item_unique_id=?",mergedCount,merge.getObjectId());
			update(c,"DELETE FROM inventory WHERE item_unique_id=?",movedId);
		}
		committed.add(() -> {
			Item moved = prepared;
			if (origin != null) {
				if (split) {
					item.setItemCount(remaining); item.setPersistentState(PersistentState.UPDATED);
					ItemPacketService.sendItemUpdatePacket(p,origin.getStorageType(),item,ItemUpdateType.DEC_ITEM_USE);
				} else {
					origin.remove(item);
					ItemPacketService.sendItemDeletePacket(p,origin.getStorageType(),item,ItemDeleteType.MOVE);
				}
			}
			if (destination != null) {
				if(merge!=null) {
					merge.setItemCount(mergedCount); merge.setPersistentState(PersistentState.UPDATED);
					ItemPacketService.sendItemUpdatePacket(p,destination.getStorageType(),merge,ItemUpdateType.INC_ITEM_COLLECT);
					IDFactory.getInstance().releaseId(movedId);
				} else {
					moved.setItemCount(qty); moved.setEquipmentSlot(65535); moved.setItemLocation(target);
					if(destination.add(moved)==null) throw new IllegalStateException("Destination rejected committed item");
					moved.setPersistentState(PersistentState.UPDATED);
				}
			} else {
				if (!split && !mergedMarketIds.contains(movedId)) { moved.setItemLocation(MARKET); moved.setSoulBound(false); moved.setPersistentState(PersistentState.UPDATED); }
				for (int releasedId : mergedMarketIds) IDFactory.getInstance().releaseId(releasedId);
			}
		});
		return "Transferred " + qty + " " + item.getItemName() + ".";
	}

	static Map<Integer,Long> batchEntries(String text) {
		if (text == null || text.isBlank()) throw new IllegalArgumentException("Select items to transfer.");
		String[] entries = text.split(",", -1);
		if (entries.length > 300) throw new IllegalArgumentException("Select up to 300 item stacks.");
		Map<Integer,Long> selected = new LinkedHashMap<>();
		for (String entry : entries) {
			if (!entry.matches("[1-9][0-9]{0,9}:[1-9][0-9]{0,14}")) throw new IllegalArgumentException("Invalid item selection.");
			String[] fields = entry.split(":");
			try {
				if (selected.put(Integer.parseInt(fields[0]),Long.parseLong(fields[1])) != null)
					throw new IllegalArgumentException("An item was selected twice.");
			} catch (NumberFormatException e) { throw new IllegalArgumentException("Invalid item selection."); }
		}
		return selected;
	}

	static boolean sameStack(Item a, Item b) {
		return a.getItemId() == b.getItemId() && a.getItemTemplate().isStackable()
			&& variant(a).equals(variant(b)) && a.isSoulBound() == b.isSoulBound()
			&& a.getExpireTime() == b.getExpireTime() && a.getActivationCount() == b.getActivationCount();
	}

	// Plan without changing live Item objects. Later stacks can merge into earlier additions.
	static record BatchPlan(Map<Item,Item> merges, Map<Item,Long> counts, List<Item> additions) {}
	static BatchPlan planBatch(List<Item> selected, List<Item> destination, int freeSlots, boolean market) {
		Map<Item,Item> merges = new LinkedHashMap<>();
		Map<Item,Long> counts = new LinkedHashMap<>();
		List<Item> candidates = new ArrayList<>(destination), additions = new ArrayList<>();
		for (Item item : selected) {
			Item merge = null;
			if (!market) for (Item candidate : candidates) {
				long count = counts.getOrDefault(candidate,candidate.getItemCount());
				if (sameStack(item,candidate) && count <= item.getItemTemplate().getMaxStackCount() - item.getItemCount()) {
					merge = candidate; counts.put(candidate,count + item.getItemCount()); break;
				}
			}
			if (merge != null) merges.put(item,merge);
			else {
				if (!market && additions.size() >= freeSlots) throw new IllegalArgumentException("Destination warehouse is full. No items were transferred.");
				additions.add(item); candidates.add(item); counts.put(item,item.getItemCount());
			}
		}
		return new BatchPlan(merges,counts,additions);
	}

	private static String transferBatch(Connection c, Player p, Map<String,String> a, List<Runnable> committed) throws Exception {
		int source = (int)number(a,"source"), target = (int)number(a,"target"), account = p.getAccount().getId();
		if (!Set.of(0,1,2,MARKET).contains(source) || !Set.of(0,1,2,MARKET).contains(target) || source == target)
			throw new IllegalArgumentException("Select a destination warehouse.");
		Map<Integer,Long> entries = batchEntries(a.get("items"));
		Storage origin = source == MARKET ? null : p.getStorage(source), destination = target == MARKET ? null : p.getStorage(target);
		Map<Integer,Item> available = (origin == null ? marketItems(account) : origin.getItems()).stream().collect(Collectors.toMap(Item::getObjectId,i->i));
		List<Item> selected = new ArrayList<>();
		int sourceOwner = source == 2 || source == MARKET ? account : p.getObjectId();
		long marketVolume = target == MARKET ? volume(c,account) : 0;
		for (var entry : entries.entrySet()) {
			Item item = available.get(entry.getKey());
			if (item == null || item.isEquipped() || item.getItemTemplate().isKinah() || !visibleInStorage(item.getItemTemplate()) || item.getItemCount() != entry.getValue())
				throw new IllegalArgumentException("Item selection changed. Refresh Warehouse. No items were transferred.");
			Map<String,Object> saved = row(c,"SELECT item_count FROM inventory WHERE item_unique_id=? AND item_owner=? AND item_location=? FOR UPDATE",item.getObjectId(),sourceOwner,source);
			if (saved == null || lng(saved,"item_count") != item.getItemCount()) throw new IllegalArgumentException("Item changed. No items were transferred.");
			if (source == MARKET && row(c,"SELECT item_unique_id FROM central_market_stock WHERE item_unique_id=? AND account_id=? AND order_id IS NULL FOR UPDATE",item.getObjectId(),account) == null)
				throw new IllegalArgumentException("A selected item is reserved for a sale. No items were transferred.");
			if (origin != null && ItemRestrictionService.isItemRestrictedFrom(p,item,origin.getStorageType())
				|| destination != null && ItemRestrictionService.isItemRestrictedTo(p,item,destination.getStorageType()))
				throw new IllegalArgumentException(item.getItemName() + " cannot be transferred to this warehouse. No items were transferred.");
			if (target == MARKET) {
				if (!eligible(item.getItemTemplate()) || item.getPendingTuneResult() != null)
					throw new IllegalArgumentException(item.getItemName() + " cannot enter Market Warehouse. No items were transferred.");
				long unitVolume = CentralMarketRules.volume(category(item.getItemTemplate()));
				if (item.getItemCount() > (AetherfallBoonService.marketVolume(p) - marketVolume) / unitVolume)
					throw new IllegalArgumentException("Market Warehouse volume limit reached. No items were transferred.");
				marketVolume += unitVolume * item.getItemCount();
			}
			selected.add(item);
		}
		List<Item> destinationItems = destination == null ? List.of() : destination.getItems();
		int occupied = (int)destinationItems.stream().filter(i->!i.isEquipped() && i.getItemTemplate().getExtraInventoryId()<1).count();
		BatchPlan plan = planBatch(selected,destinationItems,destination==null?0:destination.getLimit()-occupied,target==MARKET);
		// Lock and validate every existing merge target before making any custody changes.
		int owner = target == 2 || target == MARKET ? account : p.getObjectId();
		for (Item item : plan.counts().keySet()) if (!plan.additions().contains(item)) {
			Map<String,Object> saved = row(c,"SELECT item_count FROM inventory WHERE item_unique_id=? AND item_owner=? AND item_location=? FOR UPDATE",item.getObjectId(),owner,target);
			if (saved == null || lng(saved,"item_count") != item.getItemCount()) throw new IllegalArgumentException("Destination items changed. No items were transferred.");
		}
		persistBatch(c,selected,plan,source,target,account,owner);
		List<Integer> mergedMarketIds = new ArrayList<>();
		if (target == MARKET) {
			Set<Integer> mergedItems = new LinkedHashSet<>();
			for (Item item : selected) if (mergedItems.add(item.getItemId())) consolidateMarketStacks(c,account,item.getItemId(),mergedMarketIds);
		}
		committed.add(() -> {
			for (Item item : selected) if (origin != null) {
				origin.remove(item); ItemPacketService.sendItemDeletePacket(p,origin.getStorageType(),item,ItemDeleteType.MOVE);
			}
			for (var entry : plan.counts().entrySet()) {
				Item item = entry.getKey();
				if (mergedMarketIds.contains(item.getObjectId())) continue;
				item.setItemCount(entry.getValue());
				if (plan.additions().contains(item)) {
					item.setEquipmentSlot(65535); item.setItemLocation(target);
					if (target == MARKET) item.setSoulBound(false);
					if (destination != null && destination.add(item) == null) throw new IllegalStateException("Destination rejected committed batch item");
				} else ItemPacketService.sendItemUpdatePacket(p,destination.getStorageType(),item,ItemUpdateType.INC_ITEM_COLLECT);
				item.setPersistentState(PersistentState.UPDATED);
			}
			for (Item item : plan.merges().keySet()) IDFactory.getInstance().releaseId(item.getObjectId());
			for (int releasedId : mergedMarketIds) IDFactory.getInstance().releaseId(releasedId);
		});
		return "Transferred " + selected.size() + (selected.size() == 1 ? " item stack." : " item stacks.");
	}

	static void persistBatch(Connection c, List<Item> selected, BatchPlan plan, int source, int target, int account, int owner) throws SQLException {
		for (Item item : selected) {
			if (source != MARKET) persistStones(c,item);
			if (source == MARKET) update(c,"DELETE FROM central_market_stock WHERE item_unique_id=?",item.getObjectId());
			if (plan.merges().containsKey(item)) update(c,"DELETE FROM inventory WHERE item_unique_id=?",item.getObjectId());
			else {
				if (target == MARKET)
					update(c,"UPDATE inventory SET item_owner=?,item_location=?,is_soul_bound=0,slot=65535 WHERE item_unique_id=?",owner,target,item.getObjectId());
				else
					update(c,"UPDATE inventory SET item_owner=?,item_location=?,slot=65535 WHERE item_unique_id=?",owner,target,item.getObjectId());
				if (target == MARKET) {
					String key = variant(item); catalog(c,item.getItemTemplate(),key,item.getEnchantLevel(),item.getTempering());
					update(c,"UPDATE central_market_catalog SET attributes_json=? WHERE variant=?",com.aionemu.commons.utils.Json.write(itemView(item,MARKET).get("attributes")),key);
					update(c,"INSERT INTO central_market_stock(item_unique_id,account_id,variant) VALUES(?,?,?)",item.getObjectId(),account,key);
				}
			}
		}
		for (var entry : plan.counts().entrySet()) update(c,"UPDATE inventory SET item_count=? WHERE item_unique_id=?",entry.getValue(),entry.getKey().getObjectId());
	}

	private static void persistStones(Connection c,Item item) throws SQLException {
		if(!item.getItemTemplate().isArmor() && !item.getItemTemplate().isWeapon()) return;
		update(c,"DELETE FROM item_stones WHERE item_unique_id=?",item.getObjectId());
		for(var stone:item.getItemStones()) update(c,ItemStoneListDAO.INSERT_QUERY,item.getObjectId(),stone.getItemId(),stone.getSlot(),0,0,0,0);
		for(var stone:item.getFusionStones()) update(c,ItemStoneListDAO.INSERT_QUERY,item.getObjectId(),stone.getItemId(),stone.getSlot(),2,0,0,0);
		if(item.getGodStone()!=null) { var stone=item.getGodStone();update(c,ItemStoneListDAO.INSERT_QUERY,item.getObjectId(),stone.getItemId(),stone.getSlot(),1,0,0,stone.getActivatedCount()); }
		if(item.getIdianStone()!=null) { var stone=item.getIdianStone();update(c,ItemStoneListDAO.INSERT_QUERY,item.getObjectId(),stone.getItemId(),stone.getSlot(),3,stone.getPolishNumber(),stone.getPolishCharge(),0); }
	}

	private static int split(Connection c, int source, long qty, List<Integer> allocated) throws SQLException {
		Map<String,Object> original = row(c,"SELECT item_count FROM inventory WHERE item_unique_id=? FOR UPDATE",source);
		if (original == null || qty <= 0 || qty >= lng(original,"item_count")) throw new IllegalArgumentException("Item quantity changed.");
		int id = IDFactory.getInstance().nextId(); allocated.add(id);
		update(c,"INSERT INTO inventory(item_unique_id,"+COPY_COLUMNS+") SELECT ?,"+COPY_COLUMNS+" FROM inventory WHERE item_unique_id=?",id,source);
		update(c,"INSERT INTO item_stones(item_unique_id,item_id,slot,category,polishNumber,polishCharge,proc_count) SELECT ?,item_id,slot,category,polishNumber,polishCharge,proc_count FROM item_stones WHERE item_unique_id=?",id,source);
		update(c,"UPDATE inventory SET item_count=? WHERE item_unique_id=?",qty,id);
		update(c,"UPDATE inventory SET item_count=item_count-? WHERE item_unique_id=?",qty,source);
		return id;
	}

	private static String kinah(Connection c, Player p, Map<String,String> a, List<Runnable> committed, List<Integer> allocated) throws SQLException {
		long amount = number(a,"quantity"); int storageId = (int)number(a,"source");
		if (amount <= 0 || amount > CentralMarketRules.MAX_KINAH || !Set.of(0,1,2).contains(storageId)) throw new IllegalArgumentException("Enter a valid Kinah amount.");
		Storage storage = p.getStorage(storageId); int account = subject(p);
		boolean deposit = "deposit".equals(a.get("direction"));
		if (!deposit && !"withdraw".equals(a.get("direction"))) throw new IllegalArgumentException("Select deposit or withdraw.");
		long wallet = lng(row(c,"SELECT kinah FROM central_market_wallet WHERE account_id=?",account),"kinah");
		if (deposit && storage.getKinah() < amount || !deposit && wallet < amount) throw new IllegalArgumentException("Not enough Kinah.");
		long newStorage = deposit ? storage.getKinah() - amount : CentralMarketRules.add(storage.getKinah(),amount);
		long newWallet = deposit ? CentralMarketRules.add(wallet,amount) : wallet - amount;
		Item originalCoin = storage.getKinahItem();
		Item coin = originalCoin == null ? ItemFactory.newItem(com.aionemu.gameserver.model.items.ItemId.KINAH,newStorage) : originalCoin;
		if (originalCoin == null) {
			allocated.add(coin.getObjectId()); coin.setItemLocation(storageId);
			if (!InventoryDAO.insertTransactionItem(c,coin,p)) throw new SQLException("Kinah row could not be created");
		} else update(c,"UPDATE inventory SET item_count=? WHERE item_unique_id=?",newStorage,coin.getObjectId());
		update(c,"UPDATE central_market_wallet SET kinah=?,version=version+1 WHERE account_id=?",newWallet,account);
		committed.add(() -> { if(originalCoin==null) storage.add(coin); coin.setItemCount(newStorage); coin.setPersistentState(PersistentState.UPDATED); ItemPacketService.sendItemUpdatePacket(p,storage.getStorageType(),coin,deposit ? ItemUpdateType.DEC_KINAH_BUY : ItemUpdateType.INC_KINAH_COLLECT); });
		return (deposit ? "Deposited " : "Withdrew ") + amount + " Kinah.";
	}

	private static String order(Connection c, Player p, Map<String,String> a, List<Integer> allocated, List<Runnable> committed) throws Exception {
		if (!PlayerRestrictions.canTrade(p)) throw new IllegalArgumentException("Trading is unavailable.");
		int account = subject(p); String side = a.get("action").equals("buy") ? "B" : "S";
		long qty = number(a,"quantity"), price = number(a,"price");
		String key = a.getOrDefault("variant",""); Item stock = null;
		if (side.equals("S")) {
			int id = (int)number(a,"object");
			stock = marketItems(account).stream().filter(i -> i.getObjectId() == id).findFirst().orElse(null);
			if (stock == null || row(c,"SELECT item_unique_id FROM central_market_stock WHERE item_unique_id=? AND account_id=? AND order_id IS NULL FOR UPDATE",id,account) == null)
				throw new IllegalArgumentException("Select an available Market Warehouse item.");
			key = variant(stock);
			if (qty > stock.getItemCount()) throw new IllegalArgumentException("Not enough items in Market Warehouse.");
		}
		Map<String,Object> entry = row(c,"SELECT * FROM central_market_catalog WHERE variant=? FOR UPDATE",key);
		if (entry == null) throw new IllegalArgumentException("Select a market item.");
		ItemTemplate template = DataManager.ITEM_DATA.getItemTemplate((int)lng(entry,"item_id"));
		if(template==null || !eligible(template)) throw new IllegalArgumentException("This item cannot be traded.");
		long maxQty = template.isStackable() ? Math.min(template.getMaxStackCount(), 1000) : 1;
		if (qty <= 0 || qty > maxQty) throw new IllegalArgumentException("Order quantity must be between 1 and " + maxQty + ".");
		List<Long> ladder = CentralMarketRules.ladder(lng(entry,"base_price"),lng(entry,"floor_price"),lng(entry,"ceiling_price"));
		if (!ladder.contains(price)) throw new IllegalArgumentException("Market prices changed. Select a price from the current order book.");
		long cost = CentralMarketRules.total(price,qty);
		if (lng(row(c,"SELECT COUNT(*) n FROM central_market_orders WHERE account_id=? AND state IN ('OPEN','QUEUED')",account),"n") >= CentralMarketRules.MAX_ORDERS)
			throw new IllegalArgumentException("Cancel an order before registering another.");
		long now = System.currentTimeMillis(), available = side.equals("S") && price >= CentralMarketRules.HIGH_VALUE ? now + CentralMarketRules.REGISTRATION_DELAY : now;
		if (side.equals("B") && row(c,"SELECT id FROM central_market_orders WHERE account_id=? AND variant=? AND side='B' AND state='OPEN'",account,key)!=null)
			throw new IllegalArgumentException("A buy order for this item is already active. Cancel it before placing another.");
		if (available>now && row(c,"SELECT o.id FROM central_market_orders o JOIN central_market_catalog t ON t.variant=o.variant WHERE o.account_id=? AND t.item_id=? AND t.enchant=? AND t.tempering=? AND o.side='S' AND o.state='QUEUED'",account,template.getTemplateId(),lng(entry,"enchant"),lng(entry,"tempering"))!=null)
			throw new IllegalArgumentException("A sale for this item is already in the registration queue.");
		if (side.equals("B")) {
			Map<String,Object> queue = row(c,"SELECT MIN(price) price FROM central_market_orders WHERE variant=? AND state='QUEUED'",key);
			if (queue != null && queue.get("price") != null && price > lng(queue,"price")) throw new IllegalArgumentException("A sale is in the registration queue. Select its price or lower.");
			if (update(c,"UPDATE central_market_wallet SET kinah=kinah-?,version=version+1 WHERE account_id=? AND kinah>=?",cost,account,cost) != 1)
				throw new IllegalArgumentException("Not enough Kinah in Market Warehouse.");
		}
		long order;
		try (PreparedStatement s = c.prepareStatement("INSERT INTO central_market_orders(account_id,variant,side,price,quantity,remaining,state,created_at,available_at) VALUES(?,?,?,?,?,?,?,?,?)",Statement.RETURN_GENERATED_KEYS)) {
			bind(s,account,key,side,price,qty,qty,available > now ? "QUEUED" : "OPEN",now,available); s.executeUpdate();
			try (ResultSet r=s.getGeneratedKeys()) { r.next(); order=r.getLong(1); }
		}
		if (stock != null) {
			int id = stock.getObjectId();
			if (qty < stock.getItemCount()) {
				id = split(c,id,qty,allocated);
				update(c,"INSERT INTO central_market_stock(item_unique_id,account_id,variant,order_id) VALUES(?,?,?,?)",id,account,key,order);
			} else update(c,"UPDATE central_market_stock SET order_id=? WHERE item_unique_id=?",order,id);
		}
		if (available == now) {
			CentralMarketSimulation.refresh(c,entry,now);
			match(c,key,allocated);
		}
		else committed.add(()-> { for(Player online:World.getInstance().getAllPlayers()) com.aionemu.gameserver.utils.PacketSendUtility.sendMessage(online,"Central Market: "+template.getName()+" listed for "+price+" Kinah. Available in 15 minutes."); });
		final String dirtyKey=key;
		committed.add(()->CentralMarketBrowse.markVariantDirty(dirtyKey));
		long remaining=lng(row(c,"SELECT remaining FROM central_market_orders WHERE id=?",order),"remaining");
		long filled=qty-remaining;
		return (side.equals("B") ? "Bought " : "Sold ")+filled+" / "+qty+" items. "
			+ (filled>0 ? "Collect "+(side.equals("B")?"items":"Kinah")+" beside this order in My Orders. " : "")
			+ (available>now ? "Sale queued for 15 minutes." : remaining>0 ? remaining+" items remain on order." : "Order complete.");
	}

	private static void match(Connection c, String key, List<Integer> allocated) throws SQLException {
		Map<String,Object> entry = row(c,"SELECT item_id,floor_price,ceiling_price FROM central_market_catalog WHERE variant=?",key);
		if(entry==null || !eligible(DataManager.ITEM_DATA.getItemTemplate((int)lng(entry,"item_id"))))return;
		fill(c,key,entry,allocated);
	}

	private static void fill(Connection c, String key, Map<String,Object> entry, List<Integer> allocated) throws SQLException {
		Map<Integer,Integer> owners = new HashMap<>();
		while (true) {
			List<Map<String,Object>> sells = rows(c,"SELECT * FROM central_market_orders WHERE variant=? AND side='S' AND state='OPEN' AND is_online=0 AND remaining>0 ORDER BY price,created_at,id FOR UPDATE",key);
			List<Map<String,Object>> buys = rows(c,"SELECT * FROM central_market_orders WHERE variant=? AND side='B' AND state='OPEN' AND is_online=0 AND remaining>0 ORDER BY price DESC,created_at,id FOR UPDATE",key);
			if(!sells.isEmpty() && lng(sells.getFirst(),"price")==lng(entry,"floor_price")) {
				int end=0;while(end<sells.size() && lng(sells.get(end),"price")==lng(entry,"floor_price")) end++;
				Collections.shuffle(sells.subList(0,end));
			}
			Map<String,Object> sell = null, buy = null;
			for (Map<String,Object> s : sells) {
				int sellOwner = owner(c,(int)lng(s,"account_id"),owners);
				List<Map<String,Object>> candidates = new ArrayList<>();
				for (Map<String,Object> b : buys) if (lng(b,"price") >= lng(s,"price") && owner(c,(int)lng(b,"account_id"),owners) != sellOwner) candidates.add(b);
				if (candidates.isEmpty()) continue;
				sell = s; buy = candidates.getFirst();
				long highest = lng(buy,"price");
				if (candidates.size()>1) {
					List<Map<String,Object>> tied = candidates.stream().filter(b -> lng(b,"price") == highest).toList();
					buy = tied.get(ThreadLocalRandom.current().nextInt(tied.size()));
				}
				break;
			}
			if (sell == null) return;
			long buyId = lng(buy,"id"), sellId = lng(sell,"id"), qty = Math.min(lng(buy,"remaining"),lng(sell,"remaining"));
			long price = buyId < sellId ? lng(buy,"price") : lng(sell,"price");
			long gross = CentralMarketRules.total(price,qty), refund = CentralMarketRules.total(lng(buy,"price"),qty) - gross;
			int buyer = (int)lng(buy,"account_id"), seller = (int)lng(sell,"account_id");
			if (buyer != 0) {
				int id;
				if (seller == 0) {
					ItemTemplate template=DataManager.ITEM_DATA.getItemTemplate((int)lng(entry,"item_id"));
					// Generated supply covers the plain item and its generated enchant/tempering variants (owner 9 Nov: the
					// enchanted asks could never be bought, the old plain-only guard rolled every such purchase back).
					int[] grade=template==null?null:CentralMarketSimulation.virtualGrade(template,key);
					if(grade==null) throw new SQLException("Invalid virtual supply variant");
					id=IDFactory.getInstance().nextId(); allocated.add(id);
					Item item=new Item(id,template,qty,false,0); item.setItemLocation(MARKET);item.setEquipmentSlot(65535);
					if(grade[0]>0)item.setEnchantLevel(grade[0]);
					if(grade[1]>0)item.setTempering(grade[1]);
					if(!InventoryDAO.insertTransactionMarketItem(c,item,buyer)) throw new SQLException("Virtual purchase could not be persisted");
					update(c,"INSERT INTO central_market_stock(item_unique_id,account_id,variant,order_id) VALUES(?,?,?,?)",id,buyer,key,buyId);
				} else {
					Map<String,Object> held=row(c,"SELECT s.item_unique_id,i.item_count FROM central_market_stock s JOIN inventory i USING(item_unique_id) WHERE s.order_id=? FOR UPDATE",sellId);
					if(held==null || lng(held,"item_count")<qty) throw new SQLException("Market custody mismatch for sale "+sellId);
					id=(int)lng(held,"item_unique_id");
					if(qty<lng(held,"item_count")) { id=split(c,id,qty,allocated);update(c,"INSERT INTO central_market_stock(item_unique_id,account_id,variant,order_id) VALUES(?,?,?,?)",id,buyer,key,buyId); }
					else update(c,"UPDATE central_market_stock SET account_id=?,order_id=? WHERE item_unique_id=?",buyer,buyId,id);
					update(c,"UPDATE inventory SET item_owner=?,is_soul_bound=0,slot=65535 WHERE item_unique_id=?",buyer,id);
				}
				update(c,"INSERT IGNORE INTO central_market_settlements(order_id) VALUES(?)",buyId);
				if(refund>0) credit(c,buyer,refund);
			} else {
				Map<String,Object> held=row(c,"SELECT s.item_unique_id,i.item_count FROM central_market_stock s JOIN inventory i USING(item_unique_id) WHERE s.order_id=? FOR UPDATE",sellId);
				if(held==null || lng(held,"item_count")<qty) throw new SQLException("Market custody mismatch for sale "+sellId);
				int id=(int)lng(held,"item_unique_id");
				if(qty<lng(held,"item_count")) update(c,"UPDATE inventory SET item_count=item_count-? WHERE item_unique_id=?",qty,id);
				else { update(c,"DELETE FROM item_stones WHERE item_unique_id=?",id);update(c,"DELETE FROM central_market_stock WHERE item_unique_id=?",id);update(c,"DELETE FROM inventory WHERE item_unique_id=?",id); }
			}
			if(seller!=0) {
				Map<String,Object> sellerWallet=row(c,"SELECT proceeds FROM central_market_wallet WHERE account_id=? FOR UPDATE",seller);
				CentralMarketRules.add(lng(sellerWallet,"proceeds"),gross);
				update(c,"UPDATE central_market_wallet SET proceeds=proceeds+?,version=version+1 WHERE account_id=?",gross,seller);
				update(c,"INSERT INTO central_market_settlements(order_id,gross) VALUES(?,?) ON DUPLICATE KEY UPDATE gross=gross+VALUES(gross)",sellId,gross);
			}
			for (long order : new long[]{buyId,sellId}) update(c,"UPDATE central_market_orders SET state=IF(remaining=?,'FILLED','OPEN'),remaining=remaining-? WHERE id=?",qty,qty,order);
			update(c,"INSERT INTO central_market_trades(variant,buyer_account,seller_account,quantity,unit_price,buy_order,sell_order,traded_at) VALUES(?,?,?,?,?,?,?,?)",key,buyer,seller,qty,price,buyId,sellId,System.currentTimeMillis());
			update(c,"UPDATE central_market_catalog SET traded=traded+? WHERE variant=?",qty,key);
			CentralMarketBrowse.markVariantDirty(key);
		}
	}

	/** A bot and its human owner are one party, so their orders never cross and bot funds cannot reach the owner. World bots are each their own party. */
	private static int owner(Connection c, int subject, Map<Integer,Integer> owners) throws SQLException {
		if (subject >= 0) return subject;
		Integer known = owners.get(subject);
		if (known != null) return known;
		Map<String,Object> character = row(c,"SELECT account_id FROM players WHERE id=?",-subject);
		int account = character == null ? subject : (int)lng(character,"account_id");
		int owner = com.aionemu.gameserver.services.playerbot.PlayerBotPopulationPolicy.serverAccount(account) ? subject : account;
		owners.put(subject,owner);
		return owner;
	}

	static int parseVariantItemId(String variant) {
		if (variant == null) return 0;
		int colon = variant.indexOf(':');
		if (colon <= 0) return 0;
		try { return Integer.parseInt(variant.substring(0, colon)); }
		catch (NumberFormatException e) { return 0; }
	}

	static record MarketStackRow(int objectId, String groupKey, long count) {}
	static record MarketStackOp(int targetId, long targetCount, int sourceId, long sourceRemaining) {
		boolean absorbed() { return sourceRemaining <= 0; }
	}

	/** Pure greedy bin-packing of compatible unreserved Market Warehouse stacks up to maxStack (item-count conserving). */
	static List<MarketStackOp> planMarketStackMerges(List<MarketStackRow> rows, long maxStack) {
		if (rows == null || rows.size() <= 1 || maxStack <= 1) return List.of();
		Map<String, List<MarketStackRow>> grouped = new LinkedHashMap<>();
		for (var r : rows) grouped.computeIfAbsent(r.groupKey(), k -> new ArrayList<>()).add(r);
		List<MarketStackOp> ops = new ArrayList<>();
		for (var group : grouped.values()) {
			if (group.size() <= 1) continue;
			int targetId = 0;
			long targetCount = 0;
			for (var row : group) {
				if (row.count() <= 0) continue;
				if (targetId == 0) {
					if (row.count() < maxStack) { targetId = row.objectId(); targetCount = row.count(); }
					continue;
				}
				long space = maxStack - targetCount;
				if (row.count() <= space) {
					targetCount += row.count();
					ops.add(new MarketStackOp(targetId, targetCount, row.objectId(), 0));
					if (targetCount >= maxStack) { targetId = 0; targetCount = 0; }
				} else if (space > 0) {
					long leftover = row.count() - space;
					ops.add(new MarketStackOp(targetId, maxStack, row.objectId(), leftover));
					if (leftover < maxStack) { targetId = row.objectId(); targetCount = leftover; }
					else { targetId = 0; targetCount = 0; }
				} else {
					if (row.count() < maxStack) { targetId = row.objectId(); targetCount = row.count(); }
					else { targetId = 0; targetCount = 0; }
				}
			}
		}
		return ops;
	}

	/** Merges compatible unreserved stackable rows in Market Warehouse up to maxStackCount; never touches reserved order stock. */
	static int consolidateMarketStacks(Connection c, int account, int itemId, List<Integer> released) throws SQLException {
		if (itemId <= 0 || DataManager.ITEM_DATA == null) return 0;
		ItemTemplate template = DataManager.ITEM_DATA.getItemTemplate(itemId);
		if (template == null || !template.isStackable() || template.isWeapon() || template.isArmor() || template.getMaxStackCount() <= 1) return 0;
		List<Map<String,Object>> saved = rows(c,
			"SELECT s.item_unique_id,s.variant,i.item_count,i.expire_time,i.activation_count,i.is_soul_bound "
			+ "FROM central_market_stock s JOIN inventory i USING(item_unique_id) "
			+ "WHERE s.account_id=? AND s.order_id IS NULL AND i.item_owner=? AND i.item_location=? AND i.item_id=? "
			+ "ORDER BY i.item_count DESC,s.item_unique_id ASC FOR UPDATE", account, account, MARKET, itemId);
		if (saved.size() <= 1) return 0;
		List<MarketStackRow> items = new ArrayList<>(saved.size());
		for (var r : saved) {
			String key = str(r, "variant") + "|" + lng(r, "expire_time") + "|" + lng(r, "activation_count") + "|" + lng(r, "is_soul_bound");
			items.add(new MarketStackRow((int) lng(r, "item_unique_id"), key, lng(r, "item_count")));
		}
		List<MarketStackOp> ops = planMarketStackMerges(items, template.getMaxStackCount());
		int merged = 0;
		for (var op : ops) {
			update(c, "UPDATE inventory SET item_count=? WHERE item_unique_id=?", op.targetCount(), op.targetId());
			if (op.absorbed()) {
				update(c, "DELETE FROM central_market_stock WHERE item_unique_id=?", op.sourceId());
				update(c, "DELETE FROM inventory WHERE item_unique_id=?", op.sourceId());
				if (released != null) released.add(op.sourceId());
				merged++;
			} else {
				update(c, "UPDATE inventory SET item_count=? WHERE item_unique_id=?", op.sourceRemaining(), op.sourceId());
			}
		}
		return merged;
	}

	private static int consolidateExistingMarketStacks(Connection c, List<Integer> released) throws SQLException {
		int total = 0;
		for (var pair : rows(c,
			"SELECT s.account_id,i.item_id FROM central_market_stock s JOIN inventory i USING(item_unique_id) "
			+ "WHERE s.order_id IS NULL AND i.item_location=? GROUP BY s.account_id,i.item_id HAVING COUNT(*)>1", MARKET)) {
			total += consolidateMarketStacks(c, (int) lng(pair, "account_id"), (int) lng(pair, "item_id"), released);
		}
		return total;
	}

	private static String cancel(Connection c, int account, long id) throws SQLException {
		return cancel(c, account, id, null);
	}

	private static String cancel(Connection c, int account, long id, List<Runnable> committed) throws SQLException {
		Map<String,Object> order = row(c,"SELECT * FROM central_market_orders WHERE id=? AND account_id=? FOR UPDATE",id,account);
		if (order == null || !Set.of("OPEN","QUEUED").contains(str(order,"state"))) throw new IllegalArgumentException("This order has already completed or been cancelled.");
		if (str(order,"side").equals("B")) credit(c,account,CentralMarketRules.total(lng(order,"price"),lng(order,"remaining")));
		else {
			update(c,"UPDATE central_market_stock SET order_id=NULL WHERE order_id=? AND account_id=?",id,account);
			List<Integer> mergedIds = new ArrayList<>();
			consolidateMarketStacks(c,account,parseVariantItemId(str(order,"variant")),mergedIds);
			if (committed != null && !mergedIds.isEmpty()) committed.add(() -> { for (int releasedId : mergedIds) IDFactory.getInstance().releaseId(releasedId); });
		}
		update(c,"UPDATE central_market_orders SET state='CANCELLED' WHERE id=?",id);
		String cancelledVariant=str(order,"variant");
		if (committed != null) committed.add(() -> CentralMarketBrowse.markVariantDirty(cancelledVariant));
		else CentralMarketBrowse.markVariantDirty(cancelledVariant);
		return "Order cancelled. Remaining items or Kinah returned to Market Warehouse.";
	}

	private static void credit(Connection c, int account, long amount) throws SQLException {
		long current = lng(row(c,"SELECT kinah FROM central_market_wallet WHERE account_id=? FOR UPDATE",account),"kinah");
		update(c,"UPDATE central_market_wallet SET kinah=?,version=version+1 WHERE account_id=?",CentralMarketRules.add(current,amount),account);
	}

	private static String favorite(Connection c, int account, int item) throws SQLException {
		ItemTemplate t = DataManager.ITEM_DATA.getItemTemplate(item);
		if (t == null || !eligible(t)) throw new IllegalArgumentException("This item cannot be traded.");
		if (update(c,"DELETE FROM central_market_favorites WHERE account_id=? AND item_id=?",account,item) == 0) {
			update(c,"INSERT INTO central_market_favorites VALUES(?,?)",account,item); return "Added to Favorites.";
		}
		return "Removed from Favorites.";
	}

	private static String saveSearch(Connection c,int account,Map<String,String> a) throws SQLException {
		String term=a.getOrDefault("term","").trim();
		if(term.isBlank() || term.length()>60) throw new IllegalArgumentException("Enter an item name to save.");
		if("remove".equals(a.get("mode"))) { update(c,"DELETE FROM central_market_searches WHERE account_id=? AND term=?",account,term);return "Search removed."; }
		update(c,"INSERT INTO central_market_searches VALUES(?,?,?) ON DUPLICATE KEY UPDATE created_at=VALUES(created_at)",account,term,System.currentTimeMillis());
		List<Map<String,Object>> saved=rows(c,"SELECT term FROM central_market_searches WHERE account_id=? ORDER BY created_at DESC",account);
		for(int i=10;i<saved.size();i++)update(c,"DELETE FROM central_market_searches WHERE account_id=? AND term=?",account,str(saved.get(i),"term"));
		return "Search saved.";
	}

	private static void maintain() {
		if(!ready || GameServer.isShuttingDownSoon()) return;
		long began=System.nanoTime(),lookupNanos=0,lockNanos=0,simulationNanos=0,transactionNanos=0,housekeepingNanos=0;
		int processed=0;
		try {
			long now=System.currentTimeMillis();
			Set<String> keys=new LinkedHashSet<>();
			Set<String> dueQueued=new LinkedHashSet<>();
			// Read the work list, then return the connection. Holding it across the per-variant
			// transactions below kept 2 of the pool's connections busy on almost every pass, and
			// the in-game web windows (Market, Cash Shop, Wardrobe...) queued behind it.
			long phase=System.nanoTime();
			try(Connection lookup=DatabaseFactory.getConnection()) {
				if(CentralMarketBrowse.shouldFullSync(now)) {
					CentralMarketBrowse.loadQuotes(lookup);
				} else {
					CentralMarketBrowse.flushDirty(lookup,64);
				}
				for(var r:rows(lookup,"SELECT DISTINCT variant FROM central_market_orders WHERE state='QUEUED' AND available_at<=?",now)) {
					String variant=str(r,"variant");
					dueQueued.add(variant);
					keys.add(variant);
				}
				// Covering index split skips all 723k+ account_id=0 simulated orders completely.
				if(now>=nextOpenScan) {
					nextOpenScan=now+Math.max(1,CentralMarketSimulationConfig.TICK_SECONDS)*1000L;
					for(var r:rows(lookup,"SELECT DISTINCT variant FROM central_market_orders WHERE state='OPEN' AND is_online=0 AND account_id<0 UNION SELECT DISTINCT variant FROM central_market_orders WHERE state='OPEN' AND is_online=0 AND account_id>0")) keys.add(str(r,"variant"));
				}
				if(CentralMarketSimulationConfig.ENABLED && CentralMarketSimulationConfig.POPULATION>0) {
					CentralMarketSimulation.requested(lookup,keys);
					CentralMarketSimulation.collectViewedDue(keys,now,40);
				}
			}
			lookupNanos=System.nanoTime()-phase;
			for(String key:keys) {
				// Always let real player actions run ahead of background simulation refreshes.
				if(!dueQueued.contains(key) && LOCK.hasQueuedThreads()) continue;
				phase=System.nanoTime();
				LOCK.lock();lockNanos+=System.nanoTime()-phase;phase=System.nanoTime();try {
				processed++;
				List<Integer> allocated=new ArrayList<>();
				try(Connection c=DatabaseFactory.getConnection()) {
					c.setAutoCommit(false);
					try {
						if(dueQueued.contains(key))
							update(c,"UPDATE central_market_orders SET state='OPEN' WHERE variant=? AND state='QUEUED' AND available_at<=?",key,now);
						Map<String,Object> entry=row(c,"SELECT * FROM central_market_catalog WHERE variant=?",key);
						if(entry==null) continue;
						boolean real=row(c,"SELECT id FROM central_market_orders WHERE variant=? AND account_id<>0 AND state='OPEN' AND is_online=0 LIMIT 1",key)!=null;
						long simulationBegan=System.nanoTime();
						try {CentralMarketSimulation.refresh(c,entry,now);}
						finally {simulationNanos+=System.nanoTime()-simulationBegan;}
						if(real) match(c,key,allocated);
						if(lng(entry,"updated_at")<now-8*60*60*1000L) {
							var demand=row(c,"SELECT COALESCE(SUM(IF(side='B',remaining,0)),0) buys,COALESCE(SUM(IF(side='S',remaining,0)),0) sells FROM central_market_orders WHERE variant=? AND account_id<>0 AND state='OPEN' AND is_online=0",key);
							long next=CentralMarketRules.adjust(lng(entry,"base_price"),lng(entry,"floor_price"),lng(entry,"ceiling_price"),lng(demand,"buys"),lng(demand,"sells"));
							update(c,"UPDATE central_market_catalog SET previous_price=base_price,base_price=?,updated_at=? WHERE variant=?",next,now,key);
							CentralMarketBrowse.markVariantDirty(key);
						}
						c.commit();
					} catch(Exception e) { c.rollback();for(int id:allocated) IDFactory.getInstance().releaseId(id);throw e; }
				}
				} finally { transactionNanos+=System.nanoTime()-phase;LOCK.unlock(); }
			}
			if(now>=housekeepingAt && !LOCK.hasQueuedThreads()) {
				phase=System.nanoTime();
				housekeepingAt=now+60_000;
				List<Long> staleOrders=new ArrayList<>();
				try(Connection lookup=DatabaseFactory.getConnection()) {
					update(lookup,"DELETE FROM central_market_requests WHERE created_at<?",now-7*86400000L);
					for(var r:rows(lookup,"SELECT o.id FROM central_market_orders o WHERE o.account_id=0 AND o.state='CANCELLED'"
						+" AND NOT EXISTS (SELECT 1 FROM central_market_trades t WHERE t.buy_order=o.id)"
						+" AND NOT EXISTS (SELECT 1 FROM central_market_trades t WHERE t.sell_order=o.id) LIMIT 1000"))
						staleOrders.add(lng(r,"id"));
				}
				if(!staleOrders.isEmpty() && !LOCK.hasQueuedThreads()) {
					// Serialize virtual-quote cleanup with order/simulation writes on central_market_orders to prevent InnoDB deadlocks.
					String ids=staleOrders.stream().map(Object::toString).collect(Collectors.joining(","));
					LOCK.lock();try(Connection cleanup=DatabaseFactory.getConnection()) {
						update(cleanup,"DELETE FROM central_market_orders WHERE account_id=0 AND state='CANCELLED' AND id IN ("+ids+")");
					} finally { LOCK.unlock(); }
				}
				housekeepingNanos=System.nanoTime()-phase;
			}
		} catch(Exception e) { log.error("Central Market maintenance failed",e); }
		finally {
			long elapsed=System.nanoTime()-began;
			if(elapsed>5_000_000_000L)log.warn("Central Market maintenance took {}ms for {} variants; work-list SQL {}ms; lock wait {}ms; simulation (including SQL) {}ms; other transactions {}ms; housekeeping SQL {}ms",
				elapsed/1_000_000,processed,lookupNanos/1_000_000,lockNanos/1_000_000,simulationNanos/1_000_000,(transactionNanos-simulationNanos)/1_000_000,housekeepingNanos/1_000_000);
		}
	}

	public record CompanionOrder(long id, String side, int itemId, long price, long quantity, long remaining, String state, long created, long gross, long uncollected) {
		public boolean live() { return state.equals("OPEN") || state.equals("QUEUED"); }
	}
	public record CompanionStock(int object, int itemId, long count) {}
	public record CompanionTrade(boolean bought, int itemId, long quantity, long price, long when) {}
	public record CompanionLedger(long kinah, List<CompanionOrder> orders, List<CompanionStock> stock) {
		public boolean settled() { return kinah==0 && orders.isEmpty() && stock.isEmpty(); }
	}

	private static int templateId(String variant) { return Integer.parseInt(variant.substring(0,variant.indexOf(':'))); }

	/** Everything that still belongs to this bot inside the market; sold-out, collected orders are absent. */
	public static CompanionLedger companionLedger(Player bot) throws SQLException {
		try (Connection c = DatabaseFactory.getConnection()) {
			return ledger(c,subject(bot));
		}
	}

	static CompanionLedger ledger(Connection c, int subject) throws SQLException {
			Map<String,Object> wallet = row(c,"SELECT kinah FROM central_market_wallet WHERE account_id=?",subject);
			List<CompanionOrder> orders = new ArrayList<>();
			for (var r : rows(c,"SELECT o.id,o.variant,o.side,o.price,o.quantity,o.remaining,o.state,o.created_at,COALESCE(z.gross,0) gross,COALESCE(z.collected_quantity,0) collected FROM central_market_orders o LEFT JOIN central_market_settlements z ON z.order_id=o.id WHERE o.account_id=? AND (o.state IN ('OPEN','QUEUED') OR z.gross>0 OR (o.side='B' AND z.order_id IS NOT NULL AND o.quantity-o.remaining>z.collected_quantity)) ORDER BY o.id",subject)) {
				boolean buy = str(r,"side").equals("B");
				long uncollected = buy && lng(r,"quantity")>lng(r,"remaining") ? lng(r,"quantity")-lng(r,"remaining")-lng(r,"collected") : 0;
				orders.add(new CompanionOrder(lng(r,"id"),str(r,"side"),templateId(str(r,"variant")),lng(r,"price"),lng(r,"quantity"),lng(r,"remaining"),str(r,"state"),lng(r,"created_at"),lng(r,"gross"),uncollected));
			}
			List<CompanionStock> stock = new ArrayList<>();
			for (var r : rows(c,"SELECT s.item_unique_id,i.item_id,i.item_count FROM central_market_stock s JOIN inventory i USING(item_unique_id) WHERE s.account_id=? AND s.order_id IS NULL",subject))
				stock.add(new CompanionStock((int)lng(r,"item_unique_id"),(int)lng(r,"item_id"),lng(r,"item_count")));
			return new CompanionLedger(wallet==null?0:lng(wallet,"kinah"),orders,stock);
	}

	public static List<CompanionTrade> companionTrades(Player bot, int limit) throws SQLException {
		int subject = subject(bot);
		List<CompanionTrade> trades = new ArrayList<>();
		try (Connection c = DatabaseFactory.getConnection()) {
			for (var r : rows(c,"SELECT * FROM central_market_trades WHERE buyer_account=? OR seller_account=? ORDER BY traded_at DESC,id DESC LIMIT "+Math.max(1,Math.min(50,limit)),subject,subject))
				trades.add(new CompanionTrade(lng(r,"buyer_account")==subject,templateId(str(r,"variant")),lng(r,"quantity"),lng(r,"unit_price"),lng(r,"traded_at")));
		}
		return trades;
	}

	/** Cheapest plain listing from anyone else, or 0 when none rests on the book. */
	public static long companionAsk(Player bot, int itemId) throws SQLException {
		return companionQuote(bot,itemId).asks().stream().mapToLong(CompanionPrice::price).min().orElse(0);
	}

	/** The slow catalogue price, never a single asking price that a seller could set. */
	public static long companionValue(Item item) throws SQLException {
		try (Connection c = DatabaseFactory.getConnection()) {
			Map<String,Object> entry = row(c,"SELECT base_price FROM central_market_catalog WHERE variant=?",variant(item));
			return entry==null ? 0 : lng(entry,"base_price");
		}
	}

	/** Live Central Market unit price for a single item instance (catalog variant -> plain grade -> economy appraisal). */
	public static long liveUnitPrice(Item item) {
		if (item == null || item.getItemTemplate() == null || item.getItemTemplate().isKinah()) return 0;
		ItemTemplate template = item.getItemTemplate();
		String exact = variant(item), grade = item.getItemId() + ":" + item.getEnchantLevel() + ":" + item.getTempering();
		if (ready) {
			try (Connection c = DatabaseFactory.getConnection()) {
				Map<String,Object> entry = row(c, "SELECT base_price FROM central_market_catalog WHERE variant=?", exact);
				if (entry != null && lng(entry, "base_price") > 0) return lng(entry, "base_price");
				if (!exact.equals(grade)) {
					entry = row(c, "SELECT base_price FROM central_market_catalog WHERE variant=?", grade);
					if (entry != null && lng(entry, "base_price") > 0) return lng(entry, "base_price");
				}
			} catch (SQLException ignored) {}
		}
		return Math.max(1L, economySeed(template, item.getEnchantLevel(), item.getTempering()));
	}

	/** Batched live Central Market unit prices keyed by item objectId for companion inventory snapshots (single SQL round-trip per chunk). */
	public static Map<Integer, Long> liveUnitPrices(Collection<Item> items) {
		Map<Integer, Long> result = new HashMap<>();
		if (items == null || items.isEmpty()) return result;
		List<Item> list = new ArrayList<>();
		LinkedHashSet<String> keys = new LinkedHashSet<>();
		for (Item item : items) {
			if (item == null || item.isEquipped() || item.getItemTemplate() == null || item.getItemTemplate().isKinah() || item.getItemCount() <= 0) continue;
			list.add(item);
			keys.add(variant(item));
			keys.add(item.getItemId() + ":" + item.getEnchantLevel() + ":" + item.getTempering());
		}
		if (list.isEmpty()) return result;
		Map<String, Long> catalogPrices = new HashMap<>();
		if (ready && !keys.isEmpty()) {
			List<String> keyList = new ArrayList<>(keys);
			try (Connection c = DatabaseFactory.getConnection()) {
				for (int start = 0; start < keyList.size(); start += 250) {
					List<String> slice = keyList.subList(start, Math.min(start + 250, keyList.size()));
					String placeholders = String.join(",", Collections.nCopies(slice.size(), "?"));
					try (PreparedStatement s = c.prepareStatement("SELECT variant,base_price FROM central_market_catalog WHERE variant IN (" + placeholders + ")")) {
						for (int i = 0; i < slice.size(); i++) s.setString(i + 1, slice.get(i));
						try (ResultSet r = s.executeQuery()) {
							while (r.next()) {
								long price = r.getLong(2);
								if (price > 0) catalogPrices.put(r.getString(1), price);
							}
						}
					}
				}
			} catch (SQLException ignored) {}
		}
		for (Item item : list) {
			String exact = variant(item), grade = item.getItemId() + ":" + item.getEnchantLevel() + ":" + item.getTempering();
			Long live = catalogPrices.get(exact);
			if (live == null) live = catalogPrices.get(grade);
			result.put(item.getObjectId(), live != null ? live : Math.max(1L, economySeed(item.getItemTemplate(), item.getEnchantLevel(), item.getTempering())));
		}
		return result;
	}

	/** Compact live BDO-style Central Market quote for native item tooltips (indexed read-only, lock-free). */
	public static String tooltipQuote(int itemId, int enchant, int tempering) {
		int safeEnchant = Math.max(0, Math.min(255, enchant));
		ItemTemplate template = itemId <= 0 || DataManager.ITEM_DATA == null ? null : DataManager.ITEM_DATA.getItemTemplate(itemId);
		String plusFields = WeaponPlusAura.tooltipFields(template, safeEnchant);
		if (!ready || template == null || !eligible(template)) return "tradable=0\n" + plusFields;
		int safeTemper = Math.max(0, Math.min(255, tempering));
		String key = itemId + ":" + safeEnchant + ":" + safeTemper;
		if (safeEnchant > 0 || safeTemper > 0) CentralMarketSimulation.request(template);
		long basePrice = Math.max(1L, economySeed(template, safeEnchant, safeTemper));
		long trades = 0, sellPrice = 0, sellQty = 0, stock = 0, buyPrice = 0, buyQty = 0, buyTotal = 0;
		try (Connection c = DatabaseFactory.getConnection()) {
			Map<String,Object> entry = row(c, "SELECT base_price,traded FROM central_market_catalog WHERE variant=?", key);
			if (entry != null) {
				long catalogBase = lng(entry, "base_price");
				if (catalogBase > 0) basePrice = catalogBase;
				trades = lng(entry, "traded");
			}
			// Indexed seeks via INDEX matching (variant, side, state, price, created_at)
			Map<String,Object> sellRow = row(c, "SELECT MIN(price) p, COALESCE(SUM(remaining),0) total FROM central_market_orders WHERE variant=? AND side='S' AND state='OPEN' AND remaining>0", key);
			if (sellRow != null && sellRow.get("p") != null) {
				sellPrice = lng(sellRow, "p");
				stock = lng(sellRow, "total");
				Map<String,Object> atLowest = row(c, "SELECT COALESCE(SUM(remaining),0) q FROM central_market_orders WHERE variant=? AND side='S' AND state='OPEN' AND price=? AND remaining>0", key, sellPrice);
				sellQty = atLowest == null ? 0 : lng(atLowest, "q");
			}
			Map<String,Object> buyRow = row(c, "SELECT MAX(price) p, COALESCE(SUM(remaining),0) total FROM central_market_orders WHERE variant=? AND side='B' AND state='OPEN' AND remaining>0", key);
			if (buyRow != null && buyRow.get("p") != null) {
				buyPrice = lng(buyRow, "p");
				buyTotal = lng(buyRow, "total");
				Map<String,Object> atHighest = row(c, "SELECT COALESCE(SUM(remaining),0) q FROM central_market_orders WHERE variant=? AND side='B' AND state='OPEN' AND price=? AND remaining>0", key, buyPrice);
				buyQty = atHighest == null ? 0 : lng(atHighest, "q");
			}
		} catch (SQLException e) {
			log.debug("Tooltip market quote lookup failed for {}", key, e);
		}
		return "tradable=1\nprice=" + basePrice + "\nsell=" + sellPrice + "\nsell_qty=" + sellQty + "\nstock=" + stock
			+ "\nbuy=" + buyPrice + "\nbuy_qty=" + buyQty + "\nbuy_total=" + buyTotal + "\ntrades=" + trades + "\n" + plusFields;
	}

	public record CompanionPrice(int owner, long price, long quantity, boolean simulated) {}
	public record CompanionQuote(long base, long floor, long ceiling, List<CompanionPrice> trades, List<CompanionPrice> asks, List<CompanionPrice> bids) {}

	public static CompanionQuote companionQuote(Player bot, int itemId) throws SQLException {
		return companionQuote(bot,itemId+":0:0");
	}

	public static CompanionQuote companionQuote(Player bot, Item item) throws SQLException {
		var quote=companionQuote(bot,variant(item));
		if(quote.base()>0)return quote;
		long seed=economySeed(item.getItemTemplate(),item.getEnchantLevel(),item.getTempering());
		return new CompanionQuote(seed,Math.max(1,seed/2),Math.min(CentralMarketRules.MAX_KINAH,seed*2),List.of(),List.of(),List.of());
	}

	public static CompanionQuote companionQuote(Player bot, String key) throws SQLException {
		String[] parts=key.split(":");
		if(parts.length>=3){var t=DataManager.ITEM_DATA.getItemTemplate(Integer.parseInt(parts[0]));if(t!=null)CentralMarketSimulation.request(t);}
		try (Connection c = DatabaseFactory.getConnection()) { return companionQuote(c,subject(bot),key,System.currentTimeMillis()); }
	}

	/** Read bounded index windows before filtering. Flooding one's own orders can hide an
	 * opportunity, but cannot make another owner or a virtual quote into price evidence. */
	/** Bounded subject-neutral evidence; callers still filter their own owner and consumer demand. */
	public static CompanionQuote productionQuote(int itemId) throws SQLException {
		try (Connection c = DatabaseFactory.getConnection()) { return companionQuote(c, 0, itemId + ":0:0", System.currentTimeMillis()); }
	}
	static CompanionQuote companionQuote(Connection c, int subject, String key, long now) throws SQLException {
		var entry=row(c,"SELECT base_price,floor_price,ceiling_price FROM central_market_catalog WHERE variant=?",key);
		if(entry==null)return new CompanionQuote(0,0,0,List.of(),List.of(),List.of());
		var recent=rows(c,"SELECT buyer_account,seller_account,unit_price,quantity FROM central_market_trades WHERE variant=? AND traded_at>=? ORDER BY traded_at DESC LIMIT "+Math.max(1,com.aionemu.gameserver.configs.main.PlayerBotEconomyConfig.MARKET_EVIDENCE_TRADES),key,now-Math.max(1,com.aionemu.gameserver.configs.main.PlayerBotEconomyConfig.MARKET_EVIDENCE_DAYS)*86400000L);
		var book=new HashMap<String,List<Map<String,Object>>>();
		for(String side:List.of("S","B"))book.put(side,rows(c,"SELECT account_id,price,remaining FROM central_market_orders WHERE variant=? AND side=? AND state='OPEN' ORDER BY price "+(side.equals("S")?"ASC":"DESC")+" LIMIT "+Math.max(1,com.aionemu.gameserver.configs.main.PlayerBotEconomyConfig.MARKET_EVIDENCE_ORDERS),key,side));
		var owners=new HashMap<Integer,Integer>();if(subject<0)owners.put(subject,subject);
		for(var trade:recent)for(String field:List.of("buyer_account","seller_account")) { int party=(int)lng(trade,field);if(party<0)owners.put(party,party); }
		for(var orders:book.values())for(var order:orders) { int party=(int)lng(order,"account_id");if(party<0)owners.put(party,party); }
		if(!owners.isEmpty()) {
			String ids=owners.keySet().stream().map(id->Long.toString(-(long)id)).collect(Collectors.joining(","));
			for(var character:rows(c,"SELECT id,account_id FROM players WHERE id IN ("+ids+")")) {
				int id=(int)lng(character,"id"),account=(int)lng(character,"account_id");
				owners.put(-id,com.aionemu.gameserver.services.playerbot.PlayerBotPopulationPolicy.serverAccount(account)?-id:account);
			}
		}
		int own=owner(c,subject,owners);
		var trades=new ArrayList<CompanionPrice>();var asks=new ArrayList<CompanionPrice>();var bids=new ArrayList<CompanionPrice>();
		var buyers=new HashSet<Integer>();var sellers=new HashSet<Integer>();
		for(var trade:recent) {
			int buyer=(int)lng(trade,"buyer_account"),seller=(int)lng(trade,"seller_account");
			if(buyer==0 || seller==0)continue;
			int buying=owner(c,buyer,owners),selling=owner(c,seller,owners);
			if(buying==own || selling==own || buying==selling)continue;
			if(buyers.contains(buying) || sellers.contains(selling))continue;
			buyers.add(buying);sellers.add(selling);
			// Two trades by one pair still supply only one observation per seller.
			trades.add(new CompanionPrice(selling,lng(trade,"unit_price"),lng(trade,"quantity"),false));
		}
		for(String side:List.of("S","B")) {
			var target=side.equals("S")?asks:bids;
			for(var order:book.get(side)) {
				int account=(int)lng(order,"account_id");int party=owner(c,account,owners);
				if(party==own || lng(order,"remaining")<=0)continue;
				target.add(new CompanionPrice(party,lng(order,"price"),lng(order,"remaining"),account==0));
			}
		}
		return new CompanionQuote(lng(entry,"base_price"),lng(entry,"floor_price"),lng(entry,"ceiling_price"),List.copyOf(trades),List.copyOf(asks),List.copyOf(bids));
	}

	public static boolean material(ItemTemplate t) { return category(t).equals("Materials"); }

	private static long volume(Connection c, int account) throws SQLException {
		long result = 0;
		for (Map<String,Object> r : rows(c,"SELECT i.item_id,i.item_count FROM central_market_stock s JOIN inventory i USING(item_unique_id) WHERE s.account_id=?",account))
			result += CentralMarketRules.volume(category(DataManager.ITEM_DATA.getItemTemplate((int)lng(r,"item_id")))) * lng(r,"item_count");
		return result;
	}

	private static List<Item> marketItems(int account) throws SQLException {
		try(Connection c=DatabaseFactory.getConnection()) {
			return marketItems(c,account);
		}
	}
	private static List<Item> marketItems(Connection c,int account) throws SQLException {
		List<Item> items=new ArrayList<>();
		for(var row:rows(c,"SELECT item_unique_id FROM inventory WHERE item_owner=? AND item_location=?",account,MARKET))
			items.add(InventoryDAO.loadTransactionItem(c,(int)lng(row,"item_unique_id")));
		loadStones(c,items);return items;
	}

	private static void loadStones(Connection c,List<Item> items) throws SQLException {
		for(Item item:items) {
			for(var row:rows(c,ItemStoneListDAO.SELECT_QUERY,item.getObjectId())) {
				int id=(int)lng(row,"item_id"),slot=(int)lng(row,"slot"),category=(int)lng(row,"category");
				if(DataManager.ITEM_DATA.getItemTemplate(id)==null) throw new SQLException("Unknown market item stone");
				switch(category) {
					case 0 -> item.getItemStones().add(new com.aionemu.gameserver.model.items.ManaStone(item.getObjectId(),id,slot,PersistentState.UPDATED));
					case 2 -> item.getFusionStones().add(new com.aionemu.gameserver.model.items.ManaStone(item.getObjectId(),id,slot,PersistentState.UPDATED));
					case 1 -> { item.addGodStone(id,(int)lng(row,"proc_count"));if(item.getGodStone()==null)throw new SQLException("Invalid market Godstone");item.getGodStone().setPersistentState(PersistentState.UPDATED); }
					case 3 -> item.setIdianStone(new com.aionemu.gameserver.model.items.IdianStone(id,PersistentState.UPDATED,item,(int)lng(row,"polishNumber"),(int)lng(row,"polishCharge")));
					default -> throw new SQLException("Unknown market stone category");
				}
			}
		}
	}

	public static Map<String,Object> snapshot(Player p, Map<String,String> args) throws Exception {
		if (!ready) throw new IllegalStateException("Central Market is unavailable.");
		Object guard = p.getClientConnection();
		if (guard == null) throw new IllegalArgumentException("Log in to use Warehouse.");
		// Browsing has no custody mutations. Do not queue it behind account transfers,
		// full warehouse snapshots or market matching; actions revalidate prices.
		if("catalog".equals(args.get("section"))) {
			Map<String,Object> result=new LinkedHashMap<>();
			result.put("serverTime",System.currentTimeMillis());
			result.put("onlineEnabled",CentralMarketOnlineService.isEnabled());
			result.put("onlineConnected",CentralMarketOnlineService.isConnected());
			result.put("onlineRealms",CentralMarketOnlineService.activeRealms());
			boolean needFav="favorites".equals(args.get("filter"));
			if(CentralMarketBrowse.isQuotesLoaded() && !needFav) {
				catalogView(null,p,args,List.of(),result);
				return result;
			}
			int account=p.getAccount().getId();
			try(Connection c=DatabaseFactory.getConnection()) {
				List<Integer> favorites=needFav?rows(c,"SELECT item_id FROM central_market_favorites WHERE account_id=?",account).stream().map(r->(int)lng(r,"item_id")).toList():List.of();
				catalogView(CentralMarketBrowse.isQuotesLoaded()?null:c,p,args,favorites,result);
				return result;
			}
		}
		if("detail".equals(args.get("section"))) {
			int account=p.getAccount().getId();
			try(Connection c=DatabaseFactory.getConnection()) {
				Map<String,Object> result=new LinkedHashMap<>();
				result.put("serverTime",System.currentTimeMillis());
				result.put("onlineEnabled",CentralMarketOnlineService.isEnabled());
				result.put("onlineConnected",CentralMarketOnlineService.isConnected());
				result.put("onlineRealms",CentralMarketOnlineService.activeRealms());
				result.put("selected",selectedView(c,account,args.getOrDefault("variant",""),null));
				return result;
			}
		}
		if (CentralMarketOnlineService.isEnabled()) CentralMarketOnlineService.triggerSyncIfStale();
		synchronized (guard) {
			int account = p.getAccount().getId();
			try (Connection c = DatabaseFactory.getConnection()) {
				// A consistent database snapshot keeps wallets, claims and custody together
				// without making all other players wait for warehouse item rendering.
				c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
				c.setAutoCommit(false);
				Map<String,Object> result = new LinkedHashMap<>();
				result.put("simulatedTraders",CentralMarketSimulationConfig.ENABLED?CentralMarketSimulationConfig.POPULATION:0); result.put("player",p.getName()); result.put("serverTime",System.currentTimeMillis());
				result.put("onlineEnabled",CentralMarketOnlineService.isEnabled());
				result.put("onlineConnected",CentralMarketOnlineService.isConnected());
				result.put("onlineRealms",CentralMarketOnlineService.activeRealms());
				result.put("onlineLabel",CentralMarketOnlineService.serverLabel());
				if("detail".equals(args.get("section"))) {
					result.put("selected",selectedView(c,account,args.getOrDefault("variant",""),null));
					return result;
				}
				Map<String,Object> wallet = row(c,"SELECT * FROM central_market_wallet WHERE account_id=?",account);
				long balance = wallet == null ? 0 : lng(wallet,"kinah"), proceeds = wallet == null ? 0 : lng(wallet,"proceeds");
				result.put("balance",balance); result.put("proceeds",proceeds);
				int marketReturn = AetherfallBoonService.marketReturn(p);
				result.put("netProceeds",CentralMarketRules.collect(proceeds,marketReturn));
				result.put("returnPercent",marketReturn/100.0);
				result.put("volume",volume(c,account)); result.put("volumeLimit",AetherfallBoonService.marketVolume(p));
				result.put("reservedKinah",lng(row(c,"SELECT COALESCE(SUM(price*remaining),0) n FROM central_market_orders WHERE account_id=? AND side='B' AND state='OPEN'",account),"n"));
				List<Integer> favorites = rows(c,"SELECT item_id FROM central_market_favorites WHERE account_id=?",account).stream().map(r -> (int)lng(r,"item_id")).toList();
				result.put("favorites",favorites);
				result.put("savedSearches",rows(c,"SELECT term FROM central_market_searches WHERE account_id=? ORDER BY created_at DESC",account));
				result.put("notifications",rows(c,"SELECT o.id,o.variant,o.price,o.remaining,o.available_at,o.is_online,c.item_id,c.enchant,c.tempering FROM central_market_orders o JOIN central_market_catalog c ON c.variant=o.variant WHERE o.state='QUEUED' ORDER BY o.available_at LIMIT 100"));
				@SuppressWarnings("unchecked") List<Map<String,Object>> notifications=(List<Map<String,Object>>)result.get("notifications");
				notifications.addAll(rows(c,"SELECT t.variant,t.unit_price price,t.quantity remaining,t.traded_at available_at,t.is_online,IF(t.buyer_account=?,'Bought','Sold') direction,IF(t.buyer_account=?,t.buy_order,t.sell_order) order_id,c.item_id,c.enchant,c.tempering FROM central_market_trades t JOIN central_market_catalog c ON c.variant=t.variant WHERE t.buyer_account=? OR t.seller_account=? ORDER BY t.id DESC LIMIT 50",account,account,account,account));
				List<Item> held=List.of();
				if(!"activity".equals(args.get("section"))) {
				List<Map<String,Object>> storages = new ArrayList<>();
				for (int id : new int[]{0,1,2}) {
					Storage storage = p.getStorage(id);
					storages.add(Map.of("id",id,"name",id==0?"Inventory":id==1?"Character Warehouse":"Account Warehouse","limit",storage.getLimit(),"kinah",storage.getKinah(),"items",storage.getItems().stream().filter(i->!i.isEquipped() && visibleInStorage(i.getItemTemplate())).sorted(Comparator.comparingLong(Item::getEquipmentSlot).thenComparingInt(Item::getObjectId)).map(i->itemView(i,id)).toList()));
				}
				Map<Integer,Map<String,Object>> custody = rows(c,"SELECT * FROM central_market_stock WHERE account_id=?",account).stream().collect(Collectors.toMap(r->(int)lng(r,"item_unique_id"),r->r));
				held = marketItems(c,account);
				List<Map<String,Object>> marketView = new ArrayList<>();
				for (Item i : held) {
						Map<String,Object> row = custody.get(i.getObjectId()); if (row == null || !visibleInStorage(i.getItemTemplate())) continue;
						// Escrow belongs to My Orders, not transferable warehouse stock.
						if(row.get("order_id")!=null) continue;
					Map<String,Object> view = itemView(i,MARKET); view.put("reserved",row.get("order_id")!=null); view.put("order",row.get("order_id")); marketView.add(view);
				}
				storages.add(Map.of("id",MARKET,"name","Market Warehouse","limit",0,"kinah",balance,"items",marketView)); result.put("storages",storages);
				catalogView(c,p,args,favorites,result);
				}
				String of=args.getOrDefault("orderFilter","all"),hf=args.getOrDefault("historyFilter","all");
				// Keep closed orders only while their items or proceeds still need collection.
				String oc=" AND (o.state IN ('OPEN','QUEUED') OR EXISTS (SELECT 1 FROM central_market_settlements z WHERE z.order_id=o.id AND (z.gross>0 OR (o.side='B' AND o.quantity-o.remaining>z.collected_quantity))))"
					+(of.equals("B")?" AND o.side='B'":of.equals("S")?" AND o.side='S'":of.equals("open")?" AND o.state IN ('OPEN','QUEUED')":"");
				String hc=hf.equals("Bought")?"t.buyer_account=?":hf.equals("Sold")?"t.seller_account=?":"(t.buyer_account=? OR t.seller_account=?)";
				Object[] ha=hf.equals("Bought")||hf.equals("Sold")?new Object[]{account}:new Object[]{account,account};
				long ot=lng(row(c,"SELECT COUNT(*) n FROM central_market_orders o WHERE account_id=?"+oc,account),"n"),ht=lng(row(c,"SELECT COUNT(*) n FROM central_market_trades t WHERE "+hc,ha),"n"),ct=lng(row(c,"SELECT COUNT(*) n FROM central_market_collections WHERE account_id=?",account),"n");
				int op=page(args,"orderPage",ot),hp=page(args,"historyPage",hf.equals("collections")?ct:ht);
				result.put("orderTotal",ot); result.put("orderPage",op); result.put("historyTotal",hf.equals("collections")?ct:ht);result.put("historyPage",hp);
				result.put("activeOrders",lng(row(c,"SELECT COUNT(*) n FROM central_market_orders WHERE account_id=? AND state IN ('OPEN','QUEUED')",account),"n"));
				result.put("orders",rows(c,"SELECT o.*,c.item_id,c.enchant,c.tempering,COALESCE(z.gross,0) collectGross,IF(o.side='B',GREATEST(0,o.quantity-o.remaining-COALESCE(z.collected_quantity,o.quantity-o.remaining)),0) collectQuantity FROM central_market_orders o JOIN central_market_catalog c ON c.variant=o.variant LEFT JOIN central_market_settlements z ON z.order_id=o.id WHERE o.account_id=?"+oc+" ORDER BY (COALESCE(z.gross,0)>0 OR (o.side='B' AND o.quantity-o.remaining>COALESCE(z.collected_quantity,o.quantity-o.remaining))) DESC,o.created_at DESC,o.id DESC LIMIT 50 OFFSET "+(op-1)*50,account));
				List<Object> historyArgs=new ArrayList<>();historyArgs.add(account);Collections.addAll(historyArgs,ha);
				result.put("history",rows(c,"SELECT t.*,c.item_id,c.enchant,c.tempering,IF(buyer_account=?,'Bought','Sold') direction FROM central_market_trades t JOIN central_market_catalog c ON c.variant=t.variant WHERE "+hc+" ORDER BY t.id DESC LIMIT 50 OFFSET "+(hp-1)*50,historyArgs.toArray()));
				result.put("collections",rows(c,"SELECT gross,net,collected_at FROM central_market_collections WHERE account_id=? ORDER BY id DESC LIMIT 50 OFFSET "+(hp-1)*50,account));
				for (String section : new String[]{"orders","history","notifications"}) {
					@SuppressWarnings("unchecked") List<Map<String,Object>> records = (List<Map<String,Object>>)result.get(section);
					for (Map<String,Object> record : records) { ItemTemplate t=DataManager.ITEM_DATA.getItemTemplate((int)lng(record,"item_id")); record.put("name",t.getName()); }
				}
				if(!"activity".equals(args.get("section")) && !"1".equals(args.get("skipDetail"))) result.put("selected",selectedView(c,account,args.getOrDefault("variant",""),held));
				result.put("alwaysMax",CentralMarketPreferences.load(c,account));c.commit();return result;
			}
		}
	}

	private static String catalogCategory(ItemTemplate t) {
		String cached=catalogCategories.get(t.getTemplateId());
		return cached==null?category(t):cached;
	}

	static void catalogView(Connection c, Player p, Map<String,String> args, List<Integer> favorites, Map<String,Object> result) throws SQLException {
		CentralMarketBrowse.view(c,p,args,favorites,result,templates);
	}

	static Map<Integer,Map<String,Object>> catalogPrices(Connection c,List<ItemTemplate> items) throws SQLException {
		if(items.isEmpty()) return Map.of();
		// IDs come from loaded templates, never from request text. Restrict all aggregates to this page/filter.
		String ids=items.stream().map(t->Integer.toString(t.getTemplateId())).collect(Collectors.joining(","));
		Map<Integer,Map<String,Object>> map = rows(c,"SELECT c.item_id,c.base_price,c.previous_price,COALESCE(t.traded,0) traded,COALESCE(s.stock,0) stock FROM central_market_catalog c LEFT JOIN (SELECT item_id,SUM(traded) traded FROM central_market_catalog WHERE item_id IN ("+ids+") GROUP BY item_id) t ON t.item_id=c.item_id LEFT JOIN (SELECT v.item_id,SUM(o.remaining) stock FROM central_market_orders o JOIN central_market_catalog v ON v.variant=o.variant WHERE v.item_id IN ("+ids+") AND o.side='S' AND o.state='OPEN' AND o.is_online=0 GROUP BY v.item_id) s ON s.item_id=c.item_id WHERE c.item_id IN ("+ids+") AND c.variant=CONCAT(c.item_id,':0:0')")
			.stream().collect(Collectors.toMap(r->(int)lng(r,"item_id"),r->r));
		if (CentralMarketOnlineService.isEnabled()) {
			for (var entry : map.entrySet()) {
				long online = CentralMarketOnlineService.onlineStock(entry.getKey());
				if (online > 0) entry.getValue().put("onlineStock", online);
			}
		}
		return map;
	}

	private static Map<String,Object> selectedView(Connection c,int account,String key,List<Item> held) throws SQLException {
		if (!key.isBlank()) {
			Map<String,Object> entry=row(c,"SELECT * FROM central_market_catalog WHERE variant=?",key);
			if(key.matches("[0-9]{9}:[0-9]{1,2}:[0-9]{1,2}(:[0-9a-f]{24})?")) {
				String[] parts=key.split(":"); ItemTemplate t=DataManager.ITEM_DATA.getItemTemplate(Integer.parseInt(parts[0]));
				int enchant=Integer.parseInt(parts[1]),temper=Integer.parseInt(parts[2]);
				if(entry==null && t!=null && eligible(t) && enchant<=t.getMaxEnchantLevel() && temper<=t.getMaxTampering()) {
					catalog(c,t,key,enchant,temper);
					entry=row(c,"SELECT * FROM central_market_catalog WHERE variant=?",key);
				}
				if(t!=null && eligible(t) && parts.length==3) {
					CentralMarketSimulation.request(t);
					CentralMarketSimulation.markViewed(key);
				}
			}
			if(entry!=null){
				ItemTemplate selectedTemplate=DataManager.ITEM_DATA.getItemTemplate((int)lng(entry,"item_id"));
				if(entry.get("attributes_json")!=null) entry.put("attributes",com.aionemu.commons.utils.Json.read(str(entry,"attributes_json")));
				entry.remove("attributes_json");
				List<Long> levels=CentralMarketRules.ladder(lng(entry,"base_price"),lng(entry,"floor_price"),lng(entry,"ceiling_price"));
				entry.put("levels",levels);
				List<Map<String,Object>> book=new ArrayList<>(rows(c,"SELECT side,price,SUM(remaining) quantity,SUM(IF(account_id<>?,remaining,0)) available_quantity,'local' channel FROM central_market_orders WHERE variant=? AND state='OPEN' AND is_online=0 GROUP BY side,price ORDER BY price DESC",account,key));
				List<Map<String,Object>> variants=rows(c,"SELECT variant,enchant,tempering FROM central_market_catalog WHERE item_id=? ORDER BY enchant,tempering,variant",lng(entry,"item_id"));
				if (CentralMarketOnlineService.isEnabled()) {
					CentralMarketOnlineService.OnlineBook online = CentralMarketOnlineService.fetchOnlineBook(key, account);
					book.addAll(online.book());
					entry.put("onlineReachable", online.reachable());
					entry.put("onlinePending", online.pending());
					for (Map<String, Object> ov : online.variants()) {
						String ovKey = str(ov, "variant");
						Map<String, Object> existing = variants.stream().filter(v -> str(v, "variant").equals(ovKey)).findFirst().orElse(null);
						if (existing == null) {
							Map<String, Object> added = new LinkedHashMap<>();
							added.put("variant", ovKey);
							added.put("enchant", lng(ov, "enchant"));
							added.put("tempering", lng(ov, "tempering"));
							added.put("onlineStock", lng(ov, "onlineStock"));
							variants.add(added);
						} else if (lng(ov, "onlineStock") > 0) {
							existing.put("onlineStock", lng(ov, "onlineStock"));
						}
						if (ovKey.equals(key) && ov.get("attributes") != null && entry.get("attributes") == null) {
							entry.put("attributes", ov.get("attributes"));
						}
					}
				}
				entry.put("book",book);
				int currentTemper=(int)lng(entry,"tempering");
				for(int enchant=0;enchant<=selectedTemplate.getMaxEnchantLevel();enchant++) {
					String plain=selectedTemplate.getTemplateId()+":"+enchant+":"+currentTemper;
					if(variants.stream().noneMatch(v->str(v,"variant").equals(plain))) variants.add(new LinkedHashMap<>(Map.of("variant",plain,"enchant",enchant,"tempering",currentTemper)));
				}
				for(int temper=0;temper<=selectedTemplate.getMaxTampering();temper++) {
					String plain=selectedTemplate.getTemplateId()+":"+lng(entry,"enchant")+":"+temper;
					if(variants.stream().noneMatch(v->str(v,"variant").equals(plain)))variants.add(new LinkedHashMap<>(Map.of("variant",plain,"enchant",lng(entry,"enchant"),"tempering",temper)));
				}
				variants.sort(Comparator.<Map<String,Object>>comparingLong(v->lng(v,"enchant")).thenComparingLong(v->lng(v,"tempering")).thenComparing(v->str(v,"variant")));entry.put("variants",variants);
				entry.put("chart",rows(c,"SELECT FLOOR(traded_at/86400000) day,ROUND(SUM(unit_price*quantity)/SUM(quantity)) price,SUM(quantity) volume FROM central_market_trades WHERE variant=? AND traded_at>? GROUP BY day ORDER BY day",key,System.currentTimeMillis()-30*86400000L));
				entry.put("queue",rows(c,"SELECT price,SUM(remaining) quantity,MIN(available_at) available_at FROM central_market_orders WHERE variant=? AND state='QUEUED' GROUP BY price",key));
				String simStatus=CentralMarketSimulation.supplyStatus(selectedTemplate,key);
				boolean simActive="active".equals(simStatus) || "slow_black_cloud".equals(simStatus);
				entry.put("simulatedSupply",simActive);
				entry.put("simulationStatus",simStatus);
				long rawSimFloor=simActive ? CentralMarketSimulation.supplyFloor(selectedTemplate,(int)lng(entry,"enchant"),(int)lng(entry,"tempering")) : 0L;
				entry.put("simulationFloor",rawSimFloor<=0 ? 0L : levels.stream().filter(p->p>=rawSimFloor).findFirst().orElse(rawSimFloor));
				entry.putAll(templateView(DataManager.ITEM_DATA.getItemTemplate((int)lng(entry,"item_id"))));
				Item example=held == null ? null : held.stream().filter(i->variant(i).equals(key)).findFirst().orElse(null);
				if(example==null) {
					Map<String,Object> sample=row(c,"SELECT item_unique_id FROM central_market_stock WHERE variant=? ORDER BY (account_id=?) DESC LIMIT 1",key,account);
					if(sample!=null) {
						example=InventoryDAO.loadTransactionItem(c,(int)lng(sample,"item_unique_id"));
						if(example!=null) loadStones(c,List.of(example));
					}
				}
				if(example!=null) entry.put("attributes",itemView(example,MARKET).get("attributes"));
				return entry;
			}
		}
		return null;
	}

	static Map<String,Object> templateView(ItemTemplate t) {
		Map<String,Object> v=new LinkedHashMap<>();
		v.put("item_id",t.getTemplateId()); v.put("name",t.getName()); v.put("category",category(t));
		v.put("group",t.getItemGroup().name()); v.put("level",t.getLevel()); v.put("race",t.getRace().name());
		v.put("quality",t.getItemQuality()==null?"COMMON":t.getItemQuality().name());
		v.put("volume",CentralMarketRules.volume(category(t))); v.put("maxQuantity",CentralMarketRules.maxQuantity(t.isStackable(),t.getMaxStackCount()));		List<Map<String,Object>> stats=new ArrayList<>();
		if(t.getModifiers()!=null) t.getModifiers().stream().filter(s->s.getName()!=null).forEach(s->stats.add(Map.of("name",MarketplaceService.statName(s.getName().name()),"value",s.getValue())));
		if(t.isWeapon() && t.getWeaponStats()!=null) { v.put("damage",t.getWeaponStats().getMinDamage()+"–"+t.getWeaponStats().getMaxDamage()); }
		v.put("stats",stats); v.put("sockets",t.getManastoneSlots()); return v;
	}

	private static Map<String,Object> itemView(Item i,int source) {
		Map<String,Object> v=templateView(i.getItemTemplate());
		v.put("object",i.getObjectId()); v.put("source",source); v.put("quantity",i.getItemCount());
		v.put("name",i.getItemName()); v.put("enchant",i.getEnchantLevel()); v.put("tempering",i.getTempering()); v.put("variant",variant(i));
		String localizedName=LocalizedSearchNames.of(i.getItemTemplate().getL10nId());
		if(!localizedName.isEmpty()) v.put("searchName",localizedName);
		v.put("tradeable",eligible(i.getItemTemplate()));
		Map<String,Object> attributes=new LinkedHashMap<>();
		attributes.put("Enchantment",i.getEnchantLevel()); attributes.put("Tempering",i.getTempering());
		if(i.getItemSkinTemplate().getTemplateId()!=i.getItemId())attributes.put("Appearance",i.getItemSkinTemplate().getName());
		if(i.getFusionedItemId()!=0)attributes.put("Armsfusion",i.getFusionedItemTemplate().getName());
		if(i.getFusionedItemId()!=0 && i.getFusionedItemBonusStatsId()!=0)attributes.put("Armsfusion bonuses",bonusDescription(i.getFusionedItemTemplate(),i.getFusionedItemBonusStatsId()));
		if(i.getGodStone()!=null)attributes.put("Godstone",i.getGodStone().getItemTemplate().getName());
		if(i.hasManaStones())attributes.put("Manastones",i.getItemStones().stream().map(s->s.getItemTemplate().getName()).collect(Collectors.joining(", ")));
		if(source!=MARKET && i.isSoulBound())attributes.put("Soul Bound","Yes");
		if(i.isAmplified())attributes.put("Amplified","Yes");
		if((i.getTuneCount()!=0 && i.getTuneCount()!=-1))attributes.put("Retuning",i.getTuneCount());
		if(i.getBonusStatsId()!=0)attributes.put("Random bonuses",bonusDescription(i.getItemTemplate(),i.getBonusStatsId()));
		if(!i.getFusionStones().isEmpty())attributes.put("Armsfusion Manastones",i.getFusionStones().stream().map(s->s.getItemTemplate().getName()).collect(Collectors.joining(", ")));
		if(i.getIdianStone()!=null)attributes.put("Idian",i.getIdianStone().getItemTemplate().getName()+" ("+i.getIdianStone().getPolishCharge()+" charge)");
		if(i.getItemColor()!=null)attributes.put("Dye",String.format("#%06X",i.getItemColor()&0xffffff));
		v.put("attributes",attributes); CentralMarketPreferences.decorateItem(v,i,source);return v;
	}

	private static String bonusDescription(ItemTemplate template,int bonus) {
		var stats=DataManager.ITEM_RANDOM_BONUSES.getTemplate(com.aionemu.gameserver.model.templates.item.bonuses.StatBonusType.INVENTORY,template.getStatBonusSetId(),bonus).getModifiers();
		return stats.stream().map(s->MarketplaceService.statName(s.getName().name())+" "+s.getValue()).collect(Collectors.joining(", "));
	}

	static int update(Connection c, String sql, Object... args) throws SQLException {
		try (PreparedStatement s=c.prepareStatement(sql)) { bind(s,args); return s.executeUpdate(); }
	}
	static void bind(PreparedStatement s, Object... args) throws SQLException { for (int i=0;i<args.length;i++) s.setObject(i+1,args[i]); }
	static List<Map<String,Object>> rows(Connection c, String sql, Object... args) throws SQLException {
		try (PreparedStatement s=c.prepareStatement(sql)) {
			bind(s,args); try(ResultSet r=s.executeQuery()) {
				List<Map<String,Object>> result=new ArrayList<>(); int count=r.getMetaData().getColumnCount();
				while(r.next()) { Map<String,Object> row=new LinkedHashMap<>(); for(int i=1;i<=count;i++) row.put(r.getMetaData().getColumnLabel(i),r.getObject(i)); result.add(row); }
				return result;
			}
		}
	}
	static Map<String,Object> row(Connection c,String sql,Object... args) throws SQLException { List<Map<String,Object>> rows=rows(c,sql,args); return rows.isEmpty()?null:rows.getFirst(); }
	static long lng(Map<String,Object> r,String key) {
		Object v = r.get(key);
		if (v == null) return 0L;
		if (v instanceof Boolean b) return b ? 1L : 0L;
		return ((Number)v).longValue();
	}
	static String str(Map<String,Object> r,String key) { return String.valueOf(r.get(key)); }
	static long number(Map<String,String> a,String key) { try{return Long.parseLong(a.getOrDefault(key,""));}catch(Exception e){throw new IllegalArgumentException("Enter a valid " + key + ".");} }
	private static int page(Map<String,String> a,String key,long total) {
		try{return (int)Math.max(1,Math.min(Long.parseLong(a.getOrDefault(key,"1")),(total+49)/50));}catch(Exception e){return 1;}
	}
}
