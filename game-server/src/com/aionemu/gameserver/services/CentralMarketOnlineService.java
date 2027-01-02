package com.aionemu.gameserver.services;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import com.aionemu.commons.database.DatabaseFactory;
import com.aionemu.commons.utils.Json;
import com.aionemu.gameserver.GameServer;
import com.aionemu.gameserver.configs.main.CentralMarketSimulationConfig;
import com.aionemu.gameserver.dao.InventoryDAO;
import com.aionemu.gameserver.dao.ItemStoneListDAO;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.model.gameobjects.Item;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.items.storage.StorageType;
import com.aionemu.gameserver.model.templates.item.ItemTemplate;
import com.aionemu.gameserver.restrictions.PlayerRestrictions;
import com.aionemu.gameserver.utils.idfactory.IDFactory;
import com.aionemu.gameserver.world.World;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static com.aionemu.gameserver.services.CentralMarketService.*;

/**
 * Opt-in Cross-Repack Online Central Market bridge.
 * Never holds CentralMarketService's matching lock during HTTPS calls, keeps all
 * local escrow/settlement atomic in MariaDB, and degrades cleanly when offline.
 */
final class CentralMarketOnlineService {
	private static final Logger log = LoggerFactory.getLogger(CentralMarketOnlineService.class);
	private static final int MARKET = StorageType.MARKET_WAREHOUSE.getId();
	private static final long BOOK_CACHE_TTL_MS = 20_000L;
	private static final long SUMMARY_REFRESH_MS = 30_000L;
	private static final long SYNC_INTERVAL_MS = 25_000L;
	private static final long MIN_DEMAND_SYNC_GAP_MS = 10_000L;

	private static final HttpClient HTTP = HttpClient.newBuilder()
		.connectTimeout(Duration.ofSeconds(4))
		.followRedirects(HttpClient.Redirect.NEVER)
		.build();

	private static ScheduledExecutorService scheduler;
	private static ExecutorService bookFetcher;
	private static volatile String serverId = "";
	private static volatile String serverSecret = "";
	private static volatile String serverLabel = "";
	private static volatile boolean connected = false;
	private static volatile int activeRealms = 0;
	private static volatile long lastSummaryAt = 0L;
	private static volatile long lastSyncAt = 0L;
	private static final AtomicBoolean syncing = new AtomicBoolean(false);

	record OnlineItemSummary(long stock, long buyOrders, long lowestPrice) {}
	record OnlineBook(List<Map<String, Object>> book, List<Map<String, Object>> variants, boolean reachable, boolean pending) {}
	private record CachedBook(OnlineBook data, long fetchedAt) {}

	private static final Map<Integer, OnlineItemSummary> SUMMARY = new ConcurrentHashMap<>();
	private static final Map<String, CachedBook> BOOK_CACHE = new ConcurrentHashMap<>();
	private static final Set<String> BOOK_IN_FLIGHT = ConcurrentHashMap.newKeySet();

	private CentralMarketOnlineService() {}

	static boolean isEnabled() {
		return CentralMarketSimulationConfig.MARKET_ENABLED
			&& CentralMarketSimulationConfig.ONLINE_ENABLED
			&& !baseUrl().isEmpty();
	}

	static boolean isConnected() {
		return isEnabled() && connected;
	}

	static int activeRealms() {
		return isEnabled() ? activeRealms : 0;
	}

	static String serverLabel() {
		return serverLabel;
	}

	static long onlineStock(int itemId) {
		if (!isEnabled()) return 0L;
		OnlineItemSummary s = SUMMARY.get(itemId);
		return s == null ? 0L : s.stock();
	}

	static Set<Integer> onlineStockItemIds() {
		if (!isEnabled() || SUMMARY.isEmpty()) return Set.of();
		List<Integer> ids = new ArrayList<>();
		for (var e : SUMMARY.entrySet()) {
			if (e.getValue().stock() > 0) ids.add(e.getKey());
		}
		return Set.copyOf(ids);
	}

	static String baseUrl() {
		String raw = CentralMarketSimulationConfig.ONLINE_URL;
		if (raw == null) return "";
		String trimmed = raw.trim();
		while (trimmed.endsWith("/")) trimmed = trimmed.substring(0, trimmed.length() - 1);
		if (trimmed.startsWith("https://")) return trimmed;
		if (trimmed.startsWith("http://127.0.0.1") || trimmed.startsWith("http://localhost")) return trimmed;
		return "";
	}

	static void start() {
		if (!isEnabled()) {
			connected = false;
			SUMMARY.clear();
			BOOK_CACHE.clear();
			return;
		}
		loadStoredCredentials();
		scheduler = Executors.newSingleThreadScheduledExecutor(task -> {
			Thread t = new Thread(task, "CentralMarket-online");
			t.setDaemon(true);
			return t;
		});
		bookFetcher = Executors.newFixedThreadPool(2, task -> {
			Thread t = new Thread(task, "CentralMarket-online-book");
			t.setDaemon(true);
			return t;
		});
		scheduler.scheduleWithFixedDelay(CentralMarketOnlineService::backgroundTick, 2_000L, 15_000L, TimeUnit.MILLISECONDS);
		log.info("Central Market Cross-Repack Online bridge enabled (endpoint={})", baseUrl());
	}

	static void stop() {
		if (bookFetcher != null) {
			bookFetcher.shutdownNow();
			bookFetcher = null;
		}
		BOOK_IN_FLIGHT.clear();
		if (scheduler != null) {
			scheduler.shutdown();
			try {
				if (!scheduler.awaitTermination(10, TimeUnit.SECONDS)) scheduler.shutdownNow();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			scheduler = null;
		}
		connected = false;
	}

	private static void backgroundTick() {
		if (!isEnabled() || GameServer.isShuttingDownSoon()) return;
		try {
			ensureRegistered();
			long now = System.currentTimeMillis();
			if (now - lastSummaryAt >= SUMMARY_REFRESH_MS) {
				refreshSummary();
			}
			if (now - lastSyncAt >= SYNC_INTERVAL_MS) {
				syncPending();
			}
		} catch (Exception e) {
			connected = false;
			log.debug("Online Central Market background tick failed: {}", e.getMessage());
		}
	}

	static void triggerSyncIfStale() {
		if (!isEnabled() || scheduler == null) return;
		long now = System.currentTimeMillis();
		if (now - lastSyncAt < MIN_DEMAND_SYNC_GAP_MS) return;
		scheduler.execute(() -> {
			if (!isEnabled() || GameServer.isShuttingDownSoon()) return;
			try {
				ensureRegistered();
				syncPending();
			} catch (Exception e) {
				connected = false;
				log.debug("On-demand Online Central Market sync failed: {}", e.getMessage());
			}
		});
	}

	private static void loadStoredCredentials() {
		try (Connection c = DatabaseFactory.getConnection()) {
			var idRow = row(c, "SELECT setting_value FROM central_market_settings WHERE setting_key='online_server_id'");
			var secRow = row(c, "SELECT setting_value FROM central_market_settings WHERE setting_key='online_server_secret'");
			var lblRow = row(c, "SELECT setting_value FROM central_market_settings WHERE setting_key='online_server_label'");
			if (idRow != null && secRow != null) {
				serverId = str(idRow, "setting_value");
				serverSecret = str(secRow, "setting_value");
				serverLabel = lblRow != null ? str(lblRow, "setting_value") : "";
			}
		} catch (SQLException e) {
			log.warn("Could not read Online Central Market credentials from database", e);
		}
	}

	private static synchronized boolean ensureRegistered() {
		if (!isEnabled()) return false;
		if (!serverId.isBlank() && !serverSecret.isBlank()) return true;
		loadStoredCredentials();
		if (!serverId.isBlank() && !serverSecret.isBlank()) return true;
		try {
			String desiredLabel = CentralMarketSimulationConfig.ONLINE_LABEL == null ? "" : CentralMarketSimulationConfig.ONLINE_LABEL.trim();
			Map<String, Object> body = desiredLabel.isEmpty() ? Map.of() : Map.of("label", desiredLabel);
			JsonObject res = postJson("/api/market/register", body, false, null);
			if (res == null || !Json.bool(res, "ok")) return false;
			String id = Json.string(res, "serverId");
			String secret = Json.string(res, "secret");
			String label = Json.string(res, "serverLabel");
			if (id == null || id.isBlank() || secret == null || secret.isBlank()) return false;
			long now = System.currentTimeMillis();
			try (Connection c = DatabaseFactory.getConnection()) {
				saveSetting(c, "online_server_id", id, now);
				saveSetting(c, "online_server_secret", secret, now);
				saveSetting(c, "online_server_label", label == null ? "" : label, now);
			}
			serverId = id;
			serverSecret = secret;
			serverLabel = label == null ? "" : label;
			connected = true;
			log.info("Registered with Cross-Repack Online Central Market as '{}' ({})", serverLabel, serverId);
			return true;
		} catch (Exception e) {
			connected = false;
			log.warn("Cross-Repack Online Central Market registration failed: {}", e.getMessage());
			return false;
		}
	}

	private static void saveSetting(Connection c, String key, String value, long now) throws SQLException {
		update(c, "INSERT INTO central_market_settings(setting_key,setting_value,updated_at) VALUES(?,?,?) ON DUPLICATE KEY UPDATE setting_value=VALUES(setting_value),updated_at=VALUES(updated_at)",
			key, value, now);
	}

	private static String accountHash(int accountId) {
		try {
			MessageDigest md = MessageDigest.getInstance("SHA-256");
			String raw = serverId + ":" + serverSecret + ":" + accountId;
			return HexFormat.of().formatHex(md.digest(raw.getBytes(StandardCharsets.UTF_8)));
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	private static void refreshSummary() {
		try {
			JsonObject res = getJson("/api/market/summary", false, null);
			if (res == null || !Json.bool(res, "ok")) {
				connected = false;
				return;
			}
			activeRealms = Json.integer(res, "activeRealms");
			JsonObject items = Json.object(res, "items");
			Map<Integer, OnlineItemSummary> fresh = new ConcurrentHashMap<>();
			if (items != null) {
				for (var entry : items.entrySet()) {
					try {
						int itemId = Integer.parseInt(entry.getKey());
						JsonObject o = entry.getValue().getAsJsonObject();
						long stock = Json.longValue(o, "stock");
						long buyOrders = Json.longValue(o, "buyOrders");
						long lowestPrice = Json.longValue(o, "lowestPrice");
						if (stock > 0 || buyOrders > 0) {
							fresh.put(itemId, new OnlineItemSummary(stock, buyOrders, lowestPrice));
						}
					} catch (Exception ignored) {}
				}
			}
			SUMMARY.clear();
			SUMMARY.putAll(fresh);
			connected = true;
			lastSummaryAt = System.currentTimeMillis();
		} catch (Exception e) {
			connected = false;
			log.debug("Failed to refresh Online Central Market summary: {}", e.getMessage());
		}
	}

	static OnlineBook fetchOnlineBook(String variant, int accountId) {
		if (!isEnabled() || variant == null || variant.isBlank()) {
			return new OnlineBook(List.of(), List.of(), false, false);
		}
		// Skip remote HTTPS completely when the background summary already confirms this item has no online orders.
		int itemId = parseVariantItemId(variant);
		if (connected && lastSummaryAt > 0L && itemId > 0 && !SUMMARY.containsKey(itemId)) {
			return new OnlineBook(List.of(), List.of(), true, false);
		}
		String cacheKey = variant + "|" + accountId;
		CachedBook cached = BOOK_CACHE.get(cacheKey);
		long now = System.currentTimeMillis();
		if (cached != null && now - cached.fetchedAt() < BOOK_CACHE_TTL_MS) {
			return cached.data();
		}
		// Never block HTTP/player threads on Vercel HTTPS; fetch asynchronously and return stale/empty immediately.
		ExecutorService pool = bookFetcher;
		if (pool != null && !GameServer.isShuttingDownSoon() && BOOK_IN_FLIGHT.add(cacheKey)) {
			pool.execute(() -> {
				try {
					loadOnlineBookRemote(variant, accountId, cacheKey);
				} finally {
					BOOK_IN_FLIGHT.remove(cacheKey);
				}
			});
		}
		if (cached != null) {
			OnlineBook stale = cached.data();
			return new OnlineBook(stale.book(), stale.variants(), stale.reachable(), pool != null);
		}
		return new OnlineBook(List.of(), List.of(), connected, pool != null);
	}

	private static void loadOnlineBookRemote(String variant, int accountId, String cacheKey) {
		try {
			boolean authed = ensureRegistered();
			String encoded = URLEncoder.encode(variant, StandardCharsets.UTF_8);
			String accHash = authed ? accountHash(accountId) : null;
			JsonObject res = getJson("/api/market/book?variant=" + encoded, authed, accHash);
			if (res == null || !Json.bool(res, "ok")) {
				return;
			}
			List<Map<String, Object>> bookRows = new ArrayList<>();
			JsonArray bookArr = Json.array(res, "book");
			if (bookArr != null) {
				for (int i = 0; i < bookArr.size(); i++) {
					JsonObject r = Json.object(bookArr, i);
					if (r == null) continue;
					Map<String, Object> m = new LinkedHashMap<>();
					m.put("side", Json.string(r, "side"));
					m.put("price", Json.longValue(r, "price"));
					m.put("quantity", Json.longValue(r, "quantity"));
					m.put("available_quantity", Json.longValue(r, "available_quantity"));
					m.put("channel", "online");
					bookRows.add(m);
				}
			}
			List<Map<String, Object>> variants = new ArrayList<>();
			JsonArray varArr = Json.array(res, "variants");
			if (varArr != null) {
				for (int i = 0; i < varArr.size(); i++) {
					JsonObject r = Json.object(varArr, i);
					if (r == null) continue;
					Map<String, Object> m = new LinkedHashMap<>();
					m.put("variant", Json.string(r, "variant"));
					m.put("enchant", Json.integer(r, "enchant"));
					m.put("tempering", Json.integer(r, "tempering"));
					m.put("onlineStock", Json.longValue(r, "onlineStock"));
					m.put("onlineBuyOrders", Json.longValue(r, "onlineBuyOrders"));
					JsonObject attrs = Json.object(r, "attributes");
					if (attrs != null) {
						Map<String, Object> attrMap = new LinkedHashMap<>();
						for (var e : attrs.entrySet()) {
							if (e.getValue() != null && !e.getValue().isJsonNull()) {
								attrMap.put(e.getKey(), e.getValue().getAsString());
							}
						}
						m.put("attributes", attrMap);
					}
					variants.add(m);
				}
			}
			connected = true;
			OnlineBook data = new OnlineBook(List.copyOf(bookRows), List.copyOf(variants), true, false);
			if (BOOK_CACHE.size() > 500) BOOK_CACHE.clear();
			BOOK_CACHE.put(cacheKey, new CachedBook(data, System.currentTimeMillis()));
		} catch (Exception e) {
			connected = false;
			log.debug("Online orderbook lookup failed for {}: {}", variant, e.getMessage());
		}
	}

	private static void invalidateCaches() {
		BOOK_CACHE.clear();
		lastSummaryAt = 0L;
		if (scheduler != null) {
			scheduler.execute(CentralMarketOnlineService::refreshSummary);
		}
	}

	/** Places an Online Buy or Online Sell order safely without holding CentralMarketService.LOCK during HTTPS. */
	static String placeOnlineOrder(Player p, Map<String, String> a, String requestId) throws Exception {
		if (!isEnabled()) throw new IllegalArgumentException("Cross-Repack Online Central Market is disabled on this server.");
		if (p.isPlayerBot()) throw new IllegalArgumentException("Companions trade only on the local Central Market.");
		if (!ensureRegistered()) throw new IllegalArgumentException("Cannot reach the Online Central Market right now. Try Offline mode or retry in a moment.");
		Object guard = p.getClientConnection();
		if (guard == null) throw new IllegalArgumentException("Log in to use Central Market.");

		synchronized (guard) {
			if (World.getInstance().getPlayer(p.getObjectId()) != p || p.isDead() || p.isTrading() || GameServer.isShuttingDownSoon())
				throw new IllegalArgumentException("Warehouse is unavailable during trade, death or shutdown.");
			if (!PlayerRestrictions.canTrade(p)) throw new IllegalArgumentException("Trading is unavailable.");

			int account = subject(p);
			String side = "buy".equals(a.get("action")) ? "B" : "S";
			long qty = number(a, "quantity");
			long price = number(a, "price");
			if (price <= 0 || price > CentralMarketRules.MAX_KINAH) {
				throw new IllegalArgumentException("Enter a valid price.");
			}
			long cost = CentralMarketRules.total(price, qty);

			// Phase 1: Local DB escrow under LOCK, then release LOCK before network I/O
			long localOrderId;
			String key;
			Map<String, Object> serializedItem = null;
			boolean immediateOnly = "1".equals(a.get("immediateOnly")) || "true".equalsIgnoreCase(a.get("immediateOnly"));

			acquireLock();
			try {
				List<Integer> allocated = new ArrayList<>();
				try (Connection c = DatabaseFactory.getConnection()) {
					c.setAutoCommit(false);
					boolean committed = false;
					try {
						update(c, "INSERT IGNORE INTO central_market_wallet(account_id) VALUES(?)", account);
						row(c, "SELECT * FROM central_market_wallet WHERE account_id=? FOR UPDATE", account);
						Map<String, Object> prior = row(c, "SELECT result FROM central_market_requests WHERE request_id=? AND account_id=?", requestId, account);
						if (prior != null) return str(prior, "result");

						Item stock = null;
						key = a.getOrDefault("variant", "");
						if (side.equals("S")) {
							int id = (int) number(a, "object");
							stock = loadMarketItem(c, account, id);
							if (stock == null || row(c, "SELECT item_unique_id FROM central_market_stock WHERE item_unique_id=? AND account_id=? AND order_id IS NULL FOR UPDATE", id, account) == null)
								throw new IllegalArgumentException("Select an available Market Warehouse item.");
							if (stock.getExpireTime() != 0)
								throw new IllegalArgumentException("Timed items cannot be listed on the Online Central Market.");
							key = variant(stock);
							if (qty > stock.getItemCount()) throw new IllegalArgumentException("Not enough items in Market Warehouse.");
							catalog(c, stock.getItemTemplate(), key, stock.getEnchantLevel(), stock.getTempering());
							serializedItem = serializeItem(stock);
						} else {
							if (key.matches("[0-9]{9}:[0-9]{1,2}:[0-9]{1,2}(:[0-9a-f]{24})?")) {
								String[] parts = key.split(":");
								ItemTemplate t = DataManager.ITEM_DATA.getItemTemplate(Integer.parseInt(parts[0]));
								if (t == null || !eligible(t)) throw new IllegalArgumentException("This item cannot be traded.");
								catalog(c, t, key, Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
								if (parts.length > 3) immediateOnly = true;
							}
						}

						Map<String, Object> entry = row(c, "SELECT * FROM central_market_catalog WHERE variant=? FOR UPDATE", key);
						if (entry == null) throw new IllegalArgumentException("Select a market item.");
						ItemTemplate template = DataManager.ITEM_DATA.getItemTemplate((int) lng(entry, "item_id"));
						if (template == null || !eligible(template)) throw new IllegalArgumentException("This item cannot be traded.");
						long maxQty = key.split(":").length > 3 ? 1 : (template.isStackable() ? Math.min(template.getMaxStackCount(), 1000) : 1);
						if (qty <= 0 || qty > maxQty) throw new IllegalArgumentException("Order quantity must be between 1 and " + maxQty + ".");

						if (lng(row(c, "SELECT COUNT(*) n FROM central_market_orders WHERE account_id=? AND state IN ('OPEN','QUEUED')", account), "n") >= CentralMarketRules.MAX_ORDERS)
							throw new IllegalArgumentException("Cancel an order before registering another.");

						if (side.equals("B")) {
							if (update(c, "UPDATE central_market_wallet SET kinah=kinah-?,version=version+1 WHERE account_id=? AND kinah>=?", cost, account, cost) != 1)
								throw new IllegalArgumentException("Not enough Kinah in Market Warehouse.");
						}

						long now = System.currentTimeMillis();
						try (PreparedStatement s = c.prepareStatement(
							"INSERT INTO central_market_orders(account_id,variant,side,price,quantity,remaining,state,created_at,available_at,is_online) VALUES(?,?,?,?,?,?,?,?,?,1)",
							Statement.RETURN_GENERATED_KEYS)) {
							bind(s, account, key, side, price, qty, qty, "OPEN", now, now);
							s.executeUpdate();
							try (ResultSet r = s.getGeneratedKeys()) {
								r.next();
								localOrderId = r.getLong(1);
							}
						}

						if (stock != null) {
							int id = stock.getObjectId();
							if (qty < stock.getItemCount()) {
								id = splitStock(c, id, qty, allocated);
								update(c, "INSERT INTO central_market_stock(item_unique_id,account_id,variant,order_id) VALUES(?,?,?,?)", id, account, key, localOrderId);
							} else {
								update(c, "UPDATE central_market_stock SET order_id=? WHERE item_unique_id=?", localOrderId, id);
							}
						}
						c.commit();
						committed = true;
					} catch (Exception e) {
						if (!committed) {
							c.rollback();
							for (int id : allocated) IDFactory.getInstance().releaseId(id);
						}
						throw e;
					}
				}
			} finally {
				releaseLock();
			}

			// Phase 2: Call Vercel Live Market API (NO lock held)
			JsonObject remote;
			try {
				Map<String, Object> payload = new LinkedHashMap<>();
				payload.put("requestId", requestId);
				payload.put("accountHash", accountHash(account));
				payload.put("localOrderId", localOrderId);
				payload.put("side", side);
				payload.put("variant", key);
				payload.put("quantity", qty);
				payload.put("price", price);
				payload.put("immediateOnly", immediateOnly);
				String configuredLabel = CentralMarketSimulationConfig.ONLINE_LABEL == null ? "" : CentralMarketSimulationConfig.ONLINE_LABEL.trim();
				if (!configuredLabel.isEmpty()) payload.put("serverLabel", configuredLabel);
				if (serializedItem != null) payload.put("itemPayload", serializedItem);
				remote = postJson("/api/market/orders", payload, true, accountHash(account));
				if (remote == null || !Json.bool(remote, "ok")) {
					String err = remote != null && Json.string(remote, "error") != null
						? Json.string(remote, "error")
						: "Online Central Market rejected this order.";
					rollbackLocalEscrow(account, localOrderId, side, cost);
					throw new IllegalArgumentException(err);
				}
			} catch (IllegalArgumentException e) {
				throw e;
			} catch (Exception e) {
				connected = false;
				rollbackLocalEscrow(account, localOrderId, side, cost);
				throw new IllegalArgumentException("Could not reach the Online Central Market. Your item/Kinah was safely returned.");
			}

			// Phase 3: Commit remote_order_id + any immediate fills atomically under LOCK
			long remoteOrderId = Json.longValue(remote, "remoteOrderId");
			String remoteState = Json.string(remote, "state");
			JsonArray fills = Json.array(remote, "fills");
			List<Long> buyerAckIds = new ArrayList<>();
			List<Long> sellerAckIds = new ArrayList<>();
			String notice;

			acquireLock();
			try {
				List<Integer> allocated = new ArrayList<>();
				List<Integer> mergedIds = new ArrayList<>();
				try (Connection c = DatabaseFactory.getConnection()) {
					c.setAutoCommit(false);
					boolean committed = false;
					try {
						update(c, "UPDATE central_market_orders SET remote_order_id=? WHERE id=?", remoteOrderId, localOrderId);
						if (fills != null) {
							for (int i = 0; i < fills.size(); i++) {
								JsonObject fill = Json.object(fills, i);
								if (fill == null) continue;
								long tradeId = Json.longValue(fill, "tradeId");
								if (side.equals("B")) {
									if (applyBuyerFillTx(c, localOrderId, fill, allocated)) buyerAckIds.add(tradeId);
								} else {
									if (applySellerFillTx(c, localOrderId, fill)) sellerAckIds.add(tradeId);
								}
							}
						}
						Map<String, Object> curOrder = row(c, "SELECT remaining,state,price,quantity FROM central_market_orders WHERE id=? FOR UPDATE", localOrderId);
						long remaining = curOrder == null ? 0 : lng(curOrder, "remaining");
						if ("CANCELLED".equals(remoteState) && remaining > 0) {
							if (side.equals("B")) {
								creditWallet(c, account, CentralMarketRules.total(price, remaining));
							} else {
								update(c, "UPDATE central_market_stock SET order_id=NULL WHERE order_id=? AND account_id=?", localOrderId, account);
								consolidateMarketStacks(c, account, parseVariantItemId(key), mergedIds);
							}
							update(c, "UPDATE central_market_orders SET state='CANCELLED' WHERE id=?", localOrderId);
							remaining = 0;
						}
						long filled = qty - remaining;
						notice = (side.equals("B") ? "Online: Bought " : "Online: Sold ") + filled + " / " + qty + " items. "
							+ (filled > 0 ? "Collect " + (side.equals("B") ? "items" : "Kinah") + " beside this order in My Orders. " : "")
							+ (remaining > 0 ? remaining + " items listed Online." : "Order complete.");
						update(c, "INSERT IGNORE INTO central_market_requests VALUES(?,?,?,?)", requestId, account, notice, System.currentTimeMillis());
						c.commit();
						committed = true;
						for (int releasedId : mergedIds) IDFactory.getInstance().releaseId(releasedId);
					} catch (Exception e) {
						if (!committed) {
							c.rollback();
							for (int id : allocated) IDFactory.getInstance().releaseId(id);
						}
						throw e;
					}
				}
			} finally {
				releaseLock();
			}

			if (!buyerAckIds.isEmpty() || !sellerAckIds.isEmpty()) {
				sendAckAsync(buyerAckIds, sellerAckIds, List.of());
			}
			invalidateCaches();
			return notice;
		}
	}

	/** Cancels an Online order safely: cancels on Vercel first, reconciles any last-second fills, then releases remainder locally. */
	static String cancelOnlineOrder(Player p, long localOrderId, String requestId) throws Exception {
		Object guard = p.getClientConnection();
		if (guard == null) throw new IllegalArgumentException("Log in to use Central Market.");
		synchronized (guard) {
			int account = subject(p);
			long remoteOrderId;
			String side;
			String variant;

			acquireLock();
			try (Connection c = DatabaseFactory.getConnection()) {
				Map<String, Object> prior = row(c, "SELECT result FROM central_market_requests WHERE request_id=? AND account_id=?", requestId, account);
				if (prior != null) return str(prior, "result");
				Map<String, Object> order = row(c, "SELECT * FROM central_market_orders WHERE id=? AND account_id=?", localOrderId, account);
				if (order == null || !Set.of("OPEN", "QUEUED").contains(str(order, "state")))
					throw new IllegalArgumentException("This order has already completed or been cancelled.");
				if (lng(order, "is_online") == 0) return null; // caller handles offline cancel
				remoteOrderId = lng(order, "remote_order_id");
				side = str(order, "side");
				variant = str(order, "variant");
			} finally {
				releaseLock();
			}

			JsonObject remote = null;
			if (remoteOrderId > 0) {
				if (!ensureRegistered()) {
					throw new IllegalArgumentException("Cannot reach the Online Central Market to cancel right now. Try again shortly so your trade stays safe.");
				}
				try {
					remote = postJson("/api/market/cancel", Map.of("remoteOrderId", remoteOrderId), true, accountHash(account));
					if (remote == null || !Json.bool(remote, "ok")) {
						String code = remote == null ? "" : String.valueOf(Json.string(remote, "code"));
						if (!"NOT_FOUND".equals(code)) {
							String err = remote != null && Json.string(remote, "error") != null ? Json.string(remote, "error") : "Could not cancel Online order.";
							throw new IllegalArgumentException(err);
						}
					}
				} catch (IllegalArgumentException e) {
					throw e;
				} catch (Exception e) {
					connected = false;
					throw new IllegalArgumentException("Cannot reach the Online Central Market to confirm cancellation. Try again in a moment.");
				}
			}

			List<Long> buyerAckIds = new ArrayList<>();
			List<Long> sellerAckIds = new ArrayList<>();
			String result;

			acquireLock();
			try {
				List<Integer> allocated = new ArrayList<>();
				List<Integer> mergedIds = new ArrayList<>();
				try (Connection c = DatabaseFactory.getConnection()) {
					c.setAutoCommit(false);
					boolean committed = false;
					try {
						if (remote != null) {
							JsonArray pending = Json.array(remote, "pendingTrades");
							if (pending != null) {
								for (int i = 0; i < pending.size(); i++) {
									JsonObject fill = Json.object(pending, i);
									if (fill == null) continue;
									long tradeId = Json.longValue(fill, "tradeId");
									if (side.equals("B")) {
										if (applyBuyerFillTx(c, localOrderId, fill, allocated)) buyerAckIds.add(tradeId);
									} else {
										if (applySellerFillTx(c, localOrderId, fill)) sellerAckIds.add(tradeId);
									}
								}
							}
						}
						Map<String, Object> order = row(c, "SELECT * FROM central_market_orders WHERE id=? AND account_id=? FOR UPDATE", localOrderId, account);
						if (order != null && Set.of("OPEN", "QUEUED").contains(str(order, "state"))) {
							long rem = lng(order, "remaining");
							if (rem > 0) {
								if (side.equals("B")) {
									creditWallet(c, account, CentralMarketRules.total(lng(order, "price"), rem));
								} else {
									update(c, "UPDATE central_market_stock SET order_id=NULL WHERE order_id=? AND account_id=?", localOrderId, account);
									consolidateMarketStacks(c, account, parseVariantItemId(variant), mergedIds);
								}
							}
							update(c, "UPDATE central_market_orders SET state=? WHERE id=?", rem > 0 ? "CANCELLED" : "FILLED", localOrderId);
						}
						result = "Online order cancelled. Remaining items or Kinah returned to Market Warehouse.";
						update(c, "INSERT IGNORE INTO central_market_requests VALUES(?,?,?,?)", requestId, account, result, System.currentTimeMillis());
						c.commit();
						committed = true;
						for (int releasedId : mergedIds) IDFactory.getInstance().releaseId(releasedId);
					} catch (Exception e) {
						if (!committed) {
							c.rollback();
							for (int id : allocated) IDFactory.getInstance().releaseId(id);
						}
						throw e;
					}
				}
			} finally {
				releaseLock();
			}

			if (!buyerAckIds.isEmpty() || !sellerAckIds.isEmpty()) {
				sendAckAsync(buyerAckIds, sellerAckIds, List.of());
			}
			invalidateCaches();
			return result;
		}
	}

	private static void rollbackLocalEscrow(int account, long localOrderId, String side, long cost) {
		acquireLock();
		try {
			List<Integer> mergedIds = new ArrayList<>();
			try (Connection c = DatabaseFactory.getConnection()) {
				c.setAutoCommit(false);
				try {
					Map<String, Object> order = row(c, "SELECT variant,state FROM central_market_orders WHERE id=? AND account_id=? FOR UPDATE", localOrderId, account);
					if (order != null && "OPEN".equals(str(order, "state"))) {
						if ("B".equals(side)) {
							creditWallet(c, account, cost);
						} else {
							update(c, "UPDATE central_market_stock SET order_id=NULL WHERE order_id=? AND account_id=?", localOrderId, account);
							consolidateMarketStacks(c, account, parseVariantItemId(str(order, "variant")), mergedIds);
						}
						update(c, "UPDATE central_market_orders SET state='CANCELLED' WHERE id=?", localOrderId);
					}
					c.commit();
					for (int releasedId : mergedIds) IDFactory.getInstance().releaseId(releasedId);
				} catch (Exception e) {
					c.rollback();
					log.error("Failed to roll back local Online Central Market escrow for order {}", localOrderId, e);
				}
			}
		} catch (Exception e) {
			log.error("Failed to connect during Online Central Market rollback for order {}", localOrderId, e);
		} finally {
			releaseLock();
		}
	}

	/** Pulls unacked fills and expired orders from Vercel and applies them idempotently in MariaDB. */
	static void syncPending() {
		if (!isEnabled() || serverId.isBlank() || serverSecret.isBlank()) return;
		if (!syncing.compareAndSet(false, true)) return;
		try {
			JsonObject res = getJson("/api/market/sync", true, null);
			if (res == null || !Json.bool(res, "ok")) {
				connected = false;
				return;
			}
			connected = true;
			lastSyncAt = System.currentTimeMillis();

			JsonArray buyerFills = Json.array(res, "buyerFills");
			JsonArray sellerFills = Json.array(res, "sellerFills");
			JsonArray expiredOrders = Json.array(res, "expiredOrders");
			if ((buyerFills == null || buyerFills.isEmpty())
				&& (sellerFills == null || sellerFills.isEmpty())
				&& (expiredOrders == null || expiredOrders.isEmpty())) {
				return;
			}

			List<Long> ackBuyer = new ArrayList<>();
			List<Long> ackSeller = new ArrayList<>();
			List<Long> ackExpired = new ArrayList<>();

			acquireLock();
			try {
				List<Integer> allocated = new ArrayList<>();
				List<Integer> mergedIds = new ArrayList<>();
				try (Connection c = DatabaseFactory.getConnection()) {
					c.setAutoCommit(false);
					boolean committed = false;
					try {
						if (buyerFills != null) {
							for (int i = 0; i < buyerFills.size(); i++) {
								JsonObject fill = Json.object(buyerFills, i);
								if (fill == null) continue;
								long localId = resolveLocalOrderId(c, Json.longValue(fill, "localOrderId"), Json.longValue(fill, "remoteOrderId"));
								if (localId <= 0 || applyBuyerFillTx(c, localId, fill, allocated)) {
									ackBuyer.add(Json.longValue(fill, "tradeId"));
								}
							}
						}
						if (sellerFills != null) {
							for (int i = 0; i < sellerFills.size(); i++) {
								JsonObject fill = Json.object(sellerFills, i);
								if (fill == null) continue;
								long localId = resolveLocalOrderId(c, Json.longValue(fill, "localOrderId"), Json.longValue(fill, "remoteOrderId"));
								if (localId <= 0 || applySellerFillTx(c, localId, fill)) {
									ackSeller.add(Json.longValue(fill, "tradeId"));
								}
							}
						}
						if (expiredOrders != null) {
							for (int i = 0; i < expiredOrders.size(); i++) {
								JsonObject exp = Json.object(expiredOrders, i);
								if (exp == null) continue;
								long remoteId = Json.longValue(exp, "remoteOrderId");
								long localId = resolveLocalOrderId(c, Json.longValue(exp, "localOrderId"), remoteId);
								if (localId > 0) {
									Map<String, Object> order = row(c, "SELECT * FROM central_market_orders WHERE id=? FOR UPDATE", localId);
									if (order != null && "OPEN".equals(str(order, "state"))) {
										int account = (int) lng(order, "account_id");
										long rem = lng(order, "remaining");
										if (rem > 0) {
											if ("B".equals(str(order, "side"))) {
												creditWallet(c, account, CentralMarketRules.total(lng(order, "price"), rem));
											} else {
												update(c, "UPDATE central_market_stock SET order_id=NULL WHERE order_id=? AND account_id=?", localId, account);
												consolidateMarketStacks(c, account, parseVariantItemId(str(order, "variant")), mergedIds);
											}
										}
										update(c, "UPDATE central_market_orders SET state=? WHERE id=?", rem > 0 ? "CANCELLED" : "FILLED", localId);
									}
								}
								ackExpired.add(remoteId);
							}
						}
						c.commit();
						committed = true;
						for (int releasedId : mergedIds) IDFactory.getInstance().releaseId(releasedId);
					} catch (Exception e) {
						if (!committed) {
							c.rollback();
							for (int id : allocated) IDFactory.getInstance().releaseId(id);
						}
						log.error("Failed to commit Online Central Market sync", e);
						return;
					}
				}
			} finally {
				releaseLock();
			}

			if (!ackBuyer.isEmpty() || !ackSeller.isEmpty() || !ackExpired.isEmpty()) {
				sendAckSync(ackBuyer, ackSeller, ackExpired);
				invalidateCaches();
			}
		} catch (Exception e) {
			connected = false;
			log.debug("Online Central Market sync error: {}", e.getMessage());
		} finally {
			syncing.set(false);
		}
	}

	private static long resolveLocalOrderId(Connection c, long localOrderId, long remoteOrderId) throws SQLException {
		if (localOrderId > 0) {
			var found = row(c, "SELECT id FROM central_market_orders WHERE id=? AND is_online=1", localOrderId);
			if (found != null) return lng(found, "id");
		}
		if (remoteOrderId > 0) {
			var found = row(c, "SELECT id FROM central_market_orders WHERE is_online=1 AND remote_order_id=?", remoteOrderId);
			if (found != null) return lng(found, "id");
		}
		return 0L;
	}

	/** Idempotently delivers an online purchase fill into Market Warehouse custody (claimable in My Orders). */
	private static boolean applyBuyerFillTx(Connection c, long buyOrderId, JsonObject fill, List<Integer> allocated) throws SQLException {
		long tradeId = Json.longValue(fill, "tradeId");
		if (tradeId <= 0) return false;
		if (row(c, "SELECT id FROM central_market_trades WHERE remote_trade_id=?", tradeId) != null) return true;

		Map<String, Object> order = row(c, "SELECT * FROM central_market_orders WHERE id=? FOR UPDATE", buyOrderId);
		if (order == null) return true;
		int buyer = (int) lng(order, "account_id");
		long remaining = lng(order, "remaining");
		long qty = Math.min(remaining, Json.longValue(fill, "quantity"));
		if (qty <= 0) return true;

		long orderPrice = lng(order, "price");
		long unitPrice = Json.longValue(fill, "unitPrice");
		if (unitPrice <= 0 || unitPrice > orderPrice) unitPrice = orderPrice;
		long gross = CentralMarketRules.total(unitPrice, qty);
		long refund = CentralMarketRules.total(orderPrice, qty) - gross;

		String variantKey = str(order, "variant");
		int itemId = Json.integer(fill, "itemId");
		int enchant = Json.integer(fill, "enchant");
		int tempering = Json.integer(fill, "tempering");
		JsonObject payload = Json.object(fill, "itemPayload");

		mintReceivedItem(c, buyer, buyOrderId, variantKey, itemId, enchant, tempering, qty, payload, allocated);
		update(c, "INSERT IGNORE INTO central_market_settlements(order_id) VALUES(?)", buyOrderId);
		if (refund > 0) creditWallet(c, buyer, refund);

		update(c, "UPDATE central_market_orders SET state=IF(remaining<=?,'FILLED','OPEN'),remaining=GREATEST(0,remaining-?) WHERE id=?", qty, qty, buyOrderId);
		update(c, "INSERT INTO central_market_trades(variant,buyer_account,seller_account,quantity,unit_price,buy_order,sell_order,traded_at,is_online,remote_trade_id) VALUES(?,?,0,?,?,?,0,?,1,?)",
			variantKey, buyer, qty, unitPrice, buyOrderId, System.currentTimeMillis(), tradeId);
		update(c, "UPDATE central_market_catalog SET traded=traded+? WHERE variant=?", qty, variantKey);
		return true;
	}

	/** Idempotently settles an online sale fill: consumes escrowed stock and credits proceeds for Collect Kinah. */
	private static boolean applySellerFillTx(Connection c, long sellOrderId, JsonObject fill) throws SQLException {
		long tradeId = Json.longValue(fill, "tradeId");
		if (tradeId <= 0) return false;
		if (row(c, "SELECT id FROM central_market_trades WHERE remote_trade_id=?", tradeId) != null) return true;

		Map<String, Object> order = row(c, "SELECT * FROM central_market_orders WHERE id=? FOR UPDATE", sellOrderId);
		if (order == null) return true;
		int seller = (int) lng(order, "account_id");
		long remaining = lng(order, "remaining");
		long qty = Math.min(remaining, Json.longValue(fill, "quantity"));
		if (qty <= 0) return true;

		long unitPrice = Json.longValue(fill, "unitPrice");
		if (unitPrice <= 0) unitPrice = lng(order, "price");
		long gross = CentralMarketRules.total(unitPrice, qty);
		String variantKey = str(order, "variant");

		Map<String, Object> held = row(c, "SELECT s.item_unique_id,i.item_count FROM central_market_stock s JOIN inventory i USING(item_unique_id) WHERE s.order_id=? FOR UPDATE", sellOrderId);
		if (held != null) {
			int objId = (int) lng(held, "item_unique_id");
			if (qty < lng(held, "item_count")) {
				update(c, "UPDATE inventory SET item_count=item_count-? WHERE item_unique_id=?", qty, objId);
			} else {
				update(c, "DELETE FROM item_stones WHERE item_unique_id=?", objId);
				update(c, "DELETE FROM central_market_stock WHERE item_unique_id=?", objId);
				update(c, "DELETE FROM inventory WHERE item_unique_id=?", objId);
			}
		}

		update(c, "INSERT IGNORE INTO central_market_wallet(account_id) VALUES(?)", seller);
		Map<String, Object> sellerWallet = row(c, "SELECT proceeds FROM central_market_wallet WHERE account_id=? FOR UPDATE", seller);
		CentralMarketRules.add(lng(sellerWallet, "proceeds"), gross);
		update(c, "UPDATE central_market_wallet SET proceeds=proceeds+?,version=version+1 WHERE account_id=?", gross, seller);
		update(c, "INSERT INTO central_market_settlements(order_id,gross) VALUES(?,?) ON DUPLICATE KEY UPDATE gross=gross+VALUES(gross)", sellOrderId, gross);
		update(c, "UPDATE central_market_orders SET state=IF(remaining<=?,'FILLED','OPEN'),remaining=GREATEST(0,remaining-?) WHERE id=?", qty, qty, sellOrderId);
		update(c, "INSERT INTO central_market_trades(variant,buyer_account,seller_account,quantity,unit_price,buy_order,sell_order,traded_at,is_online,remote_trade_id) VALUES(?,0,?,?,?,0,?,?,1,?)",
			variantKey, seller, qty, unitPrice, sellOrderId, System.currentTimeMillis(), tradeId);
		update(c, "UPDATE central_market_catalog SET traded=traded+? WHERE variant=?", qty, variantKey);
		return true;
	}

	/** Re-validates every attribute locally against 4.8 ItemTemplates before minting a purchased Online item. */
	private static void mintReceivedItem(Connection c, int buyer, long buyOrderId, String variantKey, int itemId, int enchant, int tempering, long qty, JsonObject payload, List<Integer> allocated) throws SQLException {
		ItemTemplate template = DataManager.ITEM_DATA.getItemTemplate(itemId);
		if (template == null || !eligible(template)) {
			throw new SQLException("Rejected ineligible Online item ID " + itemId);
		}
		int safeEnchant = Math.clamp(enchant, 0, template.getMaxEnchantLevel());
		int safeTemper = Math.clamp(tempering, 0, template.getMaxTampering());
		long safeQty = template.isStackable() ? Math.clamp(qty, 1L, template.getMaxStackCount()) : 1L;

		int id = IDFactory.getInstance().nextId();
		allocated.add(id);
		Item item = new Item(id, template, safeQty, false, 0);
		item.setItemLocation(MARKET);
		item.setEquipmentSlot(65535);
		if (safeEnchant > 0) item.setEnchantLevel(safeEnchant);
		if (safeTemper > 0) item.setTempering(safeTemper);

		int chargePoints = 0;
		if (payload != null) {
			int skinId = Json.integer(payload, "skinId");
			if (skinId > 0 && skinId != itemId) {
				ItemTemplate skin = DataManager.ITEM_DATA.getItemTemplate(skinId);
				if (skin != null) item.setItemSkinTemplate(skin);
			}
			int fusionId = Json.integer(payload, "fusionedItemId");
			if (fusionId > 0 && template.isWeapon()) {
				ItemTemplate fusion = DataManager.ITEM_DATA.getItemTemplate(fusionId);
				if (fusion != null && fusion.isWeapon()) {
					int fBonus = Math.max(0, Json.integer(payload, "fusionBonusStatsId"));
					if (fBonus > 0 && (fusion.getStatBonusSetId() <= 0 || DataManager.ITEM_RANDOM_BONUSES.getTemplate(
						com.aionemu.gameserver.model.templates.item.bonuses.StatBonusType.INVENTORY, fusion.getStatBonusSetId(), fBonus) == null)) {
						fBonus = 0;
					}
					int fOpt = Math.clamp(Json.integer(payload, "fusionOptionalSockets"), 0, 6);
					item.setFusionedItem(fusion, fBonus, fOpt);
				}
			}
			int bonusId = Json.integer(payload, "bonusStatsId");
			if (bonusId > 0 && template.getStatBonusSetId() > 0 && DataManager.ITEM_RANDOM_BONUSES.getTemplate(
				com.aionemu.gameserver.model.templates.item.bonuses.StatBonusType.INVENTORY, template.getStatBonusSetId(), bonusId) != null) {
				item.setBonusStats(bonusId, false);
			}
			int optSockets = Math.clamp(Json.integer(payload, "optionalSockets"), 0, 6);
			if (optSockets > 0) item.setOptionalSockets(optSockets);
			int enchantBonus = Math.clamp(Json.integer(payload, "enchantBonus"), 0, 25);
			if (enchantBonus > 0) item.setEnchantBonus(enchantBonus);
			int buffSkill = Math.max(0, Json.integer(payload, "buffSkill"));
			if (buffSkill > 0) item.setBuffSkill(buffSkill);
			int plumeBonus = Math.clamp(Json.integer(payload, "rndPlumeBonus"), 0, 10_000);
			if (plumeBonus > 0) item.setRndPlumeBonusValue(plumeBonus);
			int tuneCount = Math.clamp(Json.integer(payload, "tuneCount"), -1, 100);
			if (tuneCount != 0) item.setTuneCount(tuneCount);
			int packCount = Math.clamp(Json.integer(payload, "packCount"), 0, 100);
			if (packCount > 0) item.setPackCount(packCount);
			if (Json.bool(payload, "amplified")) item.setAmplified(true);
			JsonElement colorEl = payload.get("itemColor");
			if (colorEl != null && !colorEl.isJsonNull()) item.setItemColor(colorEl.getAsInt());
			chargePoints = Math.clamp(Json.integer(payload, "chargePoints"), 0, 10_000_000);
		}

		if (!InventoryDAO.insertTransactionMarketItem(c, item, buyer)) {
			throw new SQLException("Online purchase item could not be persisted");
		}
		if (chargePoints > 0) {
			update(c, "UPDATE inventory SET charge=? WHERE item_unique_id=?", chargePoints, id);
		}

		if (payload != null && (template.isWeapon() || template.isArmor())) {
			insertValidatedStones(c, id, Json.array(payload, "stones"), 0);
			insertValidatedStones(c, id, Json.array(payload, "fusionStones"), 2);
			JsonObject godstone = Json.object(payload, "godstone");
			if (godstone != null && template.isWeapon()) {
				int gId = Json.integer(godstone, "itemId");
				int proc = Math.clamp(Json.integer(godstone, "procCount"), 0, 1_000_000);
				if (DataManager.ITEM_DATA.getItemTemplate(gId) != null) {
					update(c, ItemStoneListDAO.INSERT_QUERY, id, gId, 0, 1, 0, 0, proc);
				}
			}
			JsonObject idian = Json.object(payload, "idian");
			if (idian != null && template.isWeapon()) {
				int iId = Json.integer(idian, "itemId");
				int pNum = Math.clamp(Json.integer(idian, "polishNumber"), 0, 10_000);
				int pCharge = Math.clamp(Json.integer(idian, "polishCharge"), 0, 2_000_000);
				if (DataManager.ITEM_DATA.getItemTemplate(iId) != null) {
					update(c, ItemStoneListDAO.INSERT_QUERY, id, iId, 0, 3, pNum, pCharge, 0);
				}
			}
		}

		catalog(c, template, variantKey, safeEnchant, safeTemper);
		update(c, "INSERT INTO central_market_stock(item_unique_id,account_id,variant,order_id) VALUES(?,?,?,?)", id, buyer, variantKey, buyOrderId);
	}

	private static void insertValidatedStones(Connection c, int itemObjId, JsonArray arr, int category) throws SQLException {
		if (arr == null) return;
		int limit = Math.min(arr.size(), 6);
		for (int i = 0; i < limit; i++) {
			JsonObject s = Json.object(arr, i);
			if (s == null) continue;
			int stoneId = Json.integer(s, "itemId");
			int slot = Math.clamp(Json.integer(s, "slot"), 0, 12);
			if (DataManager.ITEM_DATA.getItemTemplate(stoneId) != null) {
				update(c, ItemStoneListDAO.INSERT_QUERY, itemObjId, stoneId, slot, category, 0, 0, 0);
			}
		}
	}

	private static Map<String, Object> serializeItem(Item i) {
		Map<String, Object> p = new LinkedHashMap<>();
		p.put("itemId", i.getItemId());
		p.put("enchant", i.getEnchantLevel());
		p.put("tempering", i.getTempering());
		p.put("enchantBonus", i.getEnchantBonus());
		p.put("skinId", i.getItemSkinTemplate().getTemplateId());
		p.put("fusionedItemId", i.getFusionedItemId());
		p.put("bonusStatsId", i.getBonusStatsId());
		p.put("fusionBonusStatsId", i.getFusionedItemBonusStatsId());
		p.put("optionalSockets", i.getOptionalSockets());
		p.put("fusionOptionalSockets", i.getFusionedItemOptionalSockets());
		p.put("chargePoints", i.getChargePoints());
		p.put("buffSkill", i.getBuffSkill());
		p.put("rndPlumeBonus", i.getRndPlumeBonusValue());
		p.put("tuneCount", i.getTuneCount());
		p.put("packCount", i.getPackCount());
		p.put("amplified", i.isAmplified());
		p.put("itemColor", i.getItemColor());
		List<Map<String, Object>> stones = new ArrayList<>();
		for (var s : i.getItemStones()) stones.add(Map.of("itemId", s.getItemId(), "slot", s.getSlot()));
		p.put("stones", stones);
		List<Map<String, Object>> fStones = new ArrayList<>();
		for (var s : i.getFusionStones()) fStones.add(Map.of("itemId", s.getItemId(), "slot", s.getSlot()));
		p.put("fusionStones", fStones);
		if (i.getGodStone() != null) {
			p.put("godstone", Map.of("itemId", i.getGodStone().getItemId(), "procCount", i.getGodStone().getActivatedCount()));
		}
		if (i.getIdianStone() != null) {
			p.put("idian", Map.of("itemId", i.getIdianStone().getItemId(), "polishNumber", i.getIdianStone().getPolishNumber(), "polishCharge", i.getIdianStone().getPolishCharge()));
		}
		p.put("attributes", describeItemAttributes(i));
		return p;
	}

	private static void sendAckAsync(List<Long> buyerIds, List<Long> sellerIds, List<Long> expiredIds) {
		if (scheduler == null) return;
		scheduler.execute(() -> sendAckSync(buyerIds, sellerIds, expiredIds));
	}

	private static void sendAckSync(List<Long> buyerIds, List<Long> sellerIds, List<Long> expiredIds) {
		try {
			Map<String, Object> body = new LinkedHashMap<>();
			body.put("buyerTradeIds", buyerIds);
			body.put("sellerTradeIds", sellerIds);
			body.put("expiredOrderIds", expiredIds);
			postJson("/api/market/ack", body, true, null);
		} catch (Exception e) {
			log.debug("Online Central Market ack retry deferred: {}", e.getMessage());
		}
	}

	private static JsonObject getJson(String path, boolean auth, String accHash) throws Exception {
		HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(baseUrl() + path))
			.timeout(Duration.ofSeconds(8))
			.header("Accept", "application/json")
			.header("User-Agent", "Aetherfall-CentralMarket/1.0")
			.GET();
		if (auth && !serverId.isBlank() && !serverSecret.isBlank()) {
			req.header("Authorization", "Bearer " + serverId + "." + serverSecret);
		}
		if (accHash != null && !accHash.isBlank()) {
			req.header("X-Account-Hash", accHash);
		}
		HttpResponse<String> resp = HTTP.send(req.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		if (resp.body() == null || resp.body().isBlank()) return null;
		return Json.read(resp.body());
	}

	private static JsonObject postJson(String path, Object body, boolean auth, String accHash) throws Exception {
		String json = Json.write(body);
		HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(baseUrl() + path))
			.timeout(Duration.ofSeconds(8))
			.header("Content-Type", "application/json; charset=utf-8")
			.header("Accept", "application/json")
			.header("User-Agent", "Aetherfall-CentralMarket/1.0")
			.POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
		if (auth && !serverId.isBlank() && !serverSecret.isBlank()) {
			req.header("Authorization", "Bearer " + serverId + "." + serverSecret);
		}
		if (accHash != null && !accHash.isBlank()) {
			req.header("X-Account-Hash", accHash);
		}
		HttpResponse<String> resp = HTTP.send(req.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		if (resp.body() == null || resp.body().isBlank()) return null;
		return Json.read(resp.body());
	}
}
