package com.aionemu.gameserver.services;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;


import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.aionemu.gameserver.configs.main.GSConfig;
import com.aionemu.gameserver.configs.main.HTMLConfig;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.model.Gender;
import com.aionemu.gameserver.model.Race;
import com.aionemu.gameserver.model.PlayerClass;
import com.aionemu.gameserver.model.gameobjects.LetterType;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.templates.item.ItemTemplate;
import com.aionemu.gameserver.model.templates.item.ItemQuality;
import com.aionemu.gameserver.model.templates.item.WeaponStats;
import com.aionemu.gameserver.model.templates.item.enums.ItemGroup;
import com.aionemu.gameserver.model.templates.item.enums.EquipType;
import com.aionemu.gameserver.model.items.ItemMask;
import com.aionemu.gameserver.model.items.ItemSlot;
import com.aionemu.gameserver.model.stats.calc.functions.StatFunction;
import com.aionemu.gameserver.model.stats.calc.functions.StatRateFunction;
import com.aionemu.gameserver.services.mail.SystemMailService;
import com.aionemu.gameserver.utils.ThreadPoolManager;
import com.aionemu.gameserver.world.World;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/** A small private storefront for the NA client's in-game browser. */
public final class MarketplaceService {

	private static final Logger log = LoggerFactory.getLogger(MarketplaceService.class);
	private static final Path CASH_CATALOG = Path.of("config/ingameshop/marketplace_cash.tsv");
	private static final Path MEDIA = Path.of("config/ingameshop/media");
	private static final int PAGE_SIZE = 24;
	private static final long CATALOG_CHECK_MS = 2_000L;
	private static final long CLEANUP_INTERVAL_MS = 30_000L;
	private static final AtomicLong nextCatalogCheck = new AtomicLong();
	private static final AtomicLong nextCleanup = new AtomicLong();
	private static final SecureRandom random = new SecureRandom();
	private static final Map<String, PurchaseForm> purchaseForms = new ConcurrentHashMap<>();
	private static final Map<String, StoredReceipt> purchaseReceipts = new ConcurrentHashMap<>();
	private static final Map<String, WebActionForm> webActionForms = new ConcurrentHashMap<>();
	private static final Map<String, CachedMedia> mediaCache = new ConcurrentHashMap<>();
	private static volatile CatalogState catalogState;
	private static volatile List<FileStamp> failedStamps = List.of();
	private static HttpServer server;

	private MarketplaceService() {
	}

	public static void start() {
		if (!GSConfig.ENABLE_MARKETPLACE)
			return;
		try {
			List<FileStamp> initialStamps = List.of();
			if (GSConfig.ENABLE_MARKETPLACE_SHOP) {
				try {
					initialStamps = sourceStamps();
					catalogState = new CatalogState(loadOffers(), initialStamps, 1);
				} catch (Exception e) {
					catalogState = new CatalogState(List.of(), List.of(), 1);
					failedStamps = initialStamps;
					log.error("Could not load private marketplace catalog; starting other web services with an empty storefront", e);
				}
			} else {
				catalogState = new CatalogState(List.of(), List.of(), 1);
				log.info("Black Cloud Marketplace storefront is disabled by configuration (gameserver.marketplace.shop.enable = false); other web windows remain active");
			}
			try {
				MarketplaceProfileService.importLoggedPurchases(Path.of("log/server_console.log"), itemId -> {
					ItemTemplate item = DataManager.ITEM_DATA.getItemTemplate(itemId);
					return item == null ? "Item " + itemId : item.getName();
				});
			} catch (IOException e) { log.warn("Could not import earlier marketplace purchases", e); }
			server = HttpServer.create(new InetSocketAddress(GSConfig.MARKETPLACE_BIND, GSConfig.MARKETPLACE_PORT), 16);
			try { CentralMarketService.start(); }
			catch (Exception e) { log.error("Could not start Central Market", e); }
			LootCodexService.start();
			try { WardrobeService.start(); }
			catch (Exception e) { log.error("Could not start Wardrobe", e); }
			try { SeasonPassService.start(); }
			catch (Exception e) { log.error("Could not start Season Pass", e); }
			try { BdoEnhanceService.start(); }
			catch (Exception e) { log.error("Could not start BDO Enhancement", e); }
			// Every request is authenticated by the player's session, wherever the client connects from.
			try { PoetaJourneyService.start(); }
			catch (Exception e) { log.error("Could not start Poeta journey", e); }
			registerWindows(server);
			server.start();
			if (!GSConfig.WEB_SHARE.isBlank()) {
				try {
					SharedWindows.start();
					log.info("Share Server HTTPS windows listening on TCP 8443");
				} catch (Exception e) {
					log.error("Could not start secure windows. Check Share Server in the Hub.", e);
				}
			}
			log.info("Private marketplace listening at http://{}:{}/shop ({} offers)", GSConfig.MARKETPLACE_BIND,
				GSConfig.MARKETPLACE_PORT, catalogState.offers().size());
		} catch (Exception e) {
			log.error("Could not start private marketplace", e);
		}
	}

	static void registerWindows(HttpServer server) {
		server.createContext("/shop", MarketplaceService::handle);
		server.createContext("/shop/media/", MarketplaceService::serveMedia);
		server.createContext("/market", CentralMarketHttpService::handle);
		server.createContext("/market/codex", LootCodexService::handle);
		server.createContext("/market/wardrobe", WardrobeHttpService::handle);
		server.createContext("/market/pass", SeasonPassHttpService::handle);
		server.createContext("/market/enhance", BdoEnhanceHttpService::handle);
		server.createContext("/market/companions", PlayerBotHttpService::handle);
		server.createContext("/market/account", AccountHttpService::handle);
		server.createContext("/journey", PoetaJourneyHttpService::handle);
		// Browser windows wait on the database. Serve them on their own threads so a slow page
		// cannot occupy the game's shared instant pool (packet and gameplay tasks).
		server.setExecutor(Executors.newFixedThreadPool(8, task -> {
			Thread thread = new Thread(task, "WebUI-HTTP");
			thread.setDaemon(true);
			return thread;
		}));
	}

	public static void stop() {
		SharedWindows.stop();
		SeasonPassService.stop();
		if (server != null)
			server.stop(0);
	}

	private static List<Offer> loadOffers() throws IOException {
		List<Offer> result = new ArrayList<>();
		Map<Integer, Long> retail = new java.util.HashMap<>();
		int maxValidUnlockLevel = Math.max(GSConfig.PLAYER_MAX_LEVEL,
			DataManager.PLAYER_EXPERIENCE_TABLE == null ? 65 : Math.max(1, DataManager.PLAYER_EXPERIENCE_TABLE.getMaxLevel() - 1));
		for (String line : Files.readAllLines(CASH_CATALOG, StandardCharsets.UTF_8)) {
			if (line.isBlank() || line.startsWith("#"))
				continue;
			String[] parts = line.split("\t", 6);
			if (parts.length != 6)
				throw new IOException("Invalid marketplace catalog row: " + line);
			int itemId = Integer.parseInt(parts[0]);
			long count = Long.parseLong(parts[1]);
			long price = Long.parseLong(parts[2]);
			Section section = Section.find(parts[3]);
			int unlockLevel = Integer.parseInt(parts[4]);
			ItemTemplate item = DataManager.ITEM_DATA.getItemTemplate(itemId);
			if (item == null || item.getName().isBlank() || count <= 0 || count > item.getMaxStackCount() || price <= 0
				|| section == null || section == Section.ALL || unlockLevel < 1 || unlockLevel > maxValidUnlockLevel
				|| parts[5].isBlank())
				throw new IOException("Invalid marketplace item, quantity, or price: " + line);
			if (!ItemEligibility.isPlayerItem(item) || item.isWeapon() && !ItemEligibility.isAppearanceOnly(item)
				|| (item.isWeapon() || item.isArmor()) && item.getAcquisition()!=null && item.getAcquisition().getRequiredAp()>0
				|| section == Section.EQUIPMENT || section == Section.EQUIPMENT_WEAPONS || section == Section.EQUIPMENT_ARMOR
				|| unlockLevel > GSConfig.PLAYER_MAX_LEVEL)
				continue;
			price = scaleOfferPrice(price, GSConfig.MARKETPLACE_PRICE_SCALE_PERCENT);
			price = Math.max(price, Math.multiplyExact(com.aionemu.gameserver.services.trade.EconomyPrices.retailFloor(item), count));
			retail.merge(itemId, (price + count - 1) / count, Math::min);
			Gender gender = item.getUseLimits() == null ? null : item.getUseLimits().getGenderPermitted();
			result.add(new Offer(itemId, count, price, section, unlockLevel, item.getName(), parts[5], item.getRace(), gender, item.getItemQuality()));
		}
		com.aionemu.gameserver.services.trade.EconomyPrices.cashPrices(retail);
		return List.copyOf(result);
	}

	public static long scaleOfferPrice(long basePrice, int scalePercent) {
		int scale = Math.clamp(scalePercent, 10, 10000);
		if (scale == 100)
			return basePrice;
		return Math.max(1L, java.math.BigInteger.valueOf(Math.max(1L, basePrice))
			.multiply(java.math.BigInteger.valueOf(scale))
			.divide(java.math.BigInteger.valueOf(100))
			.min(java.math.BigInteger.valueOf(CentralMarketRules.MAX_KINAH))
			.longValueExact());
	}

	private static List<FileStamp> sourceStamps() throws IOException {
		return List.of(new FileStamp(Files.getLastModifiedTime(CASH_CATALOG), Files.size(CASH_CATALOG)));
	}

	private static CatalogState currentCatalog(boolean forceCheck) {
		CatalogState current = catalogState;
		long now = System.currentTimeMillis();
		if (!forceCheck && current != null && now < nextCatalogCheck.get())
			return current;
		nextCatalogCheck.set(now + CATALOG_CHECK_MS);
		List<FileStamp> stamps;
		try {
			stamps = sourceStamps();
		} catch (IOException e) {
			log.warn("Could not check marketplace catalog; keeping the current offers", e);
			return current;
		}
		if (current.stamps().equals(stamps) || failedStamps.equals(stamps))
			return current;
		synchronized (MarketplaceService.class) {
			current = catalogState;
			if (current.stamps().equals(stamps) || failedStamps.equals(stamps))
				return current;
			try {
				List<Offer> updated = loadOffers();
				if (!stamps.equals(sourceStamps()))
					return current; // An editor was still writing; retry on the next request.
				CatalogState next = new CatalogState(updated, stamps, current.version() + 1);
				catalogState = next;
				failedStamps = List.of();
				purchaseForms.clear();
				log.info("Marketplace catalog reloaded ({} offers)", updated.size());
				return next;
			} catch (Exception e) {
				failedStamps = stamps;
				log.warn("Marketplace catalog update is invalid; keeping the current offers", e);
				return current;
			}
		}
	}

	private static void serveMedia(HttpExchange exchange) throws IOException {
		try {
			if (!exchange.getRequestMethod().equals("GET")) {
				exchange.sendResponseHeaders(405, -1);
				return;
			}
			String name = exchange.getRequestURI().getPath().substring("/shop/media/".length());
			// Item images are supplied by the native client bridge, with no disk PNGs.
			if (!name.matches("ui/(favorite|history|preview)\\.svg|marketplace\\.(css|js)|quantity\\.js|hero\\.webp|fashion\\.webp|companions\\.webp|adventure\\.webp|banb\\.ttf")) {
				exchange.sendResponseHeaders(404, -1);
				return;
			}
			Path file = name.equals("quantity.js") ? Path.of("config/central-market/media/quantity.js") : MEDIA.resolve(name);
			if (!Files.isRegularFile(file)) {
				exchange.sendResponseHeaders(404, -1);
				return;
			}
			String type = name.endsWith(".webp") ? "image/webp"
				: name.endsWith(".ttf") ? "font/ttf" : name.endsWith(".svg") ? "image/svg+xml"
				: name.endsWith(".js") ? "text/javascript; charset=utf-8" : "text/css; charset=utf-8";
			FileStamp stamp = new FileStamp(Files.getLastModifiedTime(file), Files.size(file));
			String etag = "\"" + Long.toHexString(stamp.modified().toMillis()) + "-" + Long.toHexString(stamp.size()) + "-" + HTMLConfig.WINDOW_TEXT_SCALE + "\"";
			exchange.getResponseHeaders().set("Content-Type", type);
			exchange.getResponseHeaders().set("Cache-Control", "private, max-age=3600");
			exchange.getResponseHeaders().set("ETag", etag);
			exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
			if (etag.equals(exchange.getRequestHeaders().getFirst("If-None-Match"))) {
				exchange.sendResponseHeaders(304, -1);
				return;
			}
			CachedMedia cached = mediaCache.get(name);
			if (cached == null || !cached.stamp().equals(stamp)) {
				byte[] bytes = Files.readAllBytes(file);
				cached = new CachedMedia(stamp, name.endsWith(".css") ? WindowTextScale.css(bytes) : bytes);
				if (mediaCache.size() >= 2048) mediaCache.clear();
				mediaCache.put(name, cached);
			}
			byte[] data = cached.bytes();
			exchange.sendResponseHeaders(200, data.length);
			exchange.getResponseBody().write(data);
		} finally {
			exchange.close();
		}
	}

	private static void handle(HttpExchange exchange) throws IOException {
		try {
			exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
			exchange.getResponseHeaders().set("Cache-Control", "no-store");
			exchange.getResponseHeaders().set("Referrer-Policy", "no-referrer");
			exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
			if (!GSConfig.ENABLE_MARKETPLACE_SHOP) {
				reply(exchange, 403, page("The Black Cloud Marketplace is disabled on this server."));
				return;
			}
			String method = exchange.getRequestMethod();
			if (method.equals("POST") && !WebUiConnection.sameOrigin(exchange)) {
				reply(exchange, 403, page("Reopen the Marketplace to continue."));
				return;
			}
			if (!method.equals("GET") && !method.equals("POST")) {
				reply(exchange, 405, page("Method not allowed"));
				return;
			}
			Map<String, String> args = parseForm(method.equals("POST")
				? new String(exchange.getRequestBody().readNBytes(4097), StandardCharsets.UTF_8)
				: exchange.getRequestURI().getRawQuery());
			if (args == null) {
				reply(exchange, 400, page("Invalid request"));
				return;
			}
			CatalogState catalog = currentCatalog(method.equals("POST"));
			String sessionId = args.getOrDefault("session_id", args.getOrDefault("token", ""));
			Player player = findPlayer(sessionId);
			// Preserve the existing same-PC Shop recovery for the native browser's
			// missing/stale query. Network clients still require their own token.
			if (player == null && exchange.getRemoteAddress().getAddress().isLoopbackAddress()
				&& GSConfig.MARKETPLACE_BIND.equals("127.0.0.1") && World.getInstance().getAllPlayers().size() == 1) {
				player = World.getInstance().getAllPlayers().iterator().next();
				sessionId = "";
			}
			if (player == null) {
				reply(exchange, 403, page("Open the Marketplace while logged in to your character."));
				return;
			}
			Section section = Section.selected(args.get("category"));
			String query = args.getOrDefault("q", "").trim();
			if (query.length() > 60)
				query = query.substring(0, 60);
			int pageNumber;
			try {
				pageNumber = Math.max(1, Integer.parseInt(args.getOrDefault("page", "1")));
			} catch (NumberFormatException e) {
				pageNumber = 1;
			}
			PurchaseResult receipt = null;
			String notice = "";
			int responseStatus = 200;
			String action = args.getOrDefault("action", "purchase");
			if (method.equals("POST") && !action.equals("purchase")) {
				WebActionForm form = webActionForms.remove(args.getOrDefault("form", ""));
				if (form == null || form.playerId() != player.getObjectId() || form.expires() < System.currentTimeMillis()
					|| !form.action().equals(action)) {
					notice = "This form expired. Open the item again.";
					responseStatus = 403;
				} else if (action.equals("favorite") || action.equals("unfavorite")) {
					try {
						MarketplaceProfileService.setFavorite(player.getObjectId(), form.itemId(), action.equals("favorite"));
						notice = action.equals("favorite") ? "Item saved to Favorites." : "Item removed from Favorites.";
					} catch (IOException e) {
						log.warn("Could not save marketplace favorites for {}", player, e);
						notice = "Favorites could not be saved. Try again.";
					}
				}
			} else if (method.equals("POST")) {
				String form = args.getOrDefault("form", "");
				PurchaseForm purchaseForm = purchaseForms.remove(form);
				StoredReceipt prior = purchaseReceipts.get(form);
				if (purchaseForm == null && prior != null && prior.playerId() == player.getObjectId()
					&& prior.expires() >= System.currentTimeMillis()) {
					receipt = prior.result();
				} else if (purchaseForm == null || purchaseForm.expires() < System.currentTimeMillis()
					|| purchaseForm.catalogVersion() != catalog.version() || purchaseForm.playerId() != player.getObjectId()) {
					receipt = new PurchaseResult(PurchaseStatus.FAILED, null,
						"This purchase form expired or the shop changed. Open the item again to review a new purchase.");
					responseStatus = 403;
				} else {
					Offer offer = purchaseForm.offer();
					Player buyer = player;
					CompletableFuture<PurchaseResult> result = new CompletableFuture<>();
					ThreadPoolManager.getInstance().execute(() -> {
						try {
							String raw=args.getOrDefault("quantity","1");
							if(!raw.matches("[0-9]{1,12}"))throw new IllegalArgumentException("Enter a whole purchase quantity.");
							result.complete(purchase(buyer, offer,Long.parseLong(raw),purchaseForm.maximum()));
						} catch (IllegalArgumentException | ArithmeticException e) {
							result.complete(new PurchaseResult(PurchaseStatus.FAILED,offer,e.getMessage()));
						} catch (Exception e) {
							result.completeExceptionally(e);
						}
					});
					result.thenAccept(completed -> purchaseReceipts.put(form,
						new StoredReceipt(buyer.getObjectId(), completed, System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(10))));
					try {
						receipt = result.get(10, TimeUnit.SECONDS);
					} catch (Exception e) {
						log.error("Marketplace purchase confirmation failed for " + player, e);
						receipt = new PurchaseResult(PurchaseStatus.UNKNOWN, offer,
							"The server could not confirm this purchase. Check your Kinah and Black Cloud mail before trying again.");
					}
					purchaseReceipts.putIfAbsent(form, new StoredReceipt(buyer.getObjectId(), receipt,
						System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(10)));
				}
			}
			reply(exchange, responseStatus, storefront(player, sessionId, section, query, pageNumber, receipt, catalog,
				args.getOrDefault("item", ""), "1".equals(args.get("review")),
				args.getOrDefault("sort", "curated"), args.getOrDefault("filter", "all"), args.getOrDefault("view", "catalog"), notice,
				"1".equals(args.get("af_fetch"))));
		} finally {
			exchange.close();
		}
	}

	private static long purchaseMaximum(Offer offer,long balance) {
		ItemTemplate template=DataManager.ITEM_DATA.getItemTemplate(offer.itemId());
		if(template==null || offer.count()<=0 || offer.price()<=0)return 0;
		long packs=template.getMaxStackCount()/offer.count();
		if(packs<1)return 0;
		long packLimit=CentralMarketRules.maxQuantity(template.isStackable(),packs);
		return Math.max(0,Math.min(packLimit,Math.min(balance/offer.price(),CentralMarketRules.MAX_KINAH/offer.price())));
	}
	private static PurchaseResult purchase(Player player, Offer base,long quantity,long quotedMaximum) {
		synchronized (player.getInventory()) {
			long maximum=Math.min(quotedMaximum,purchaseMaximum(base,player.getInventory().getKinah()));
			if(quantity<1 || quantity>maximum)
				return new PurchaseResult(PurchaseStatus.FAILED,base,"Quantity is no longer available. Reopen this item to check your balance and maximum.");
			long count=Math.multiplyExact(base.count(),quantity),price=CentralMarketRules.total(base.price(),quantity);
			Offer offer=new Offer(base.itemId(),count,price,base.section(),base.unlockLevel(),base.name(),base.description(),base.race(),base.gender(),base.quality());
			if (World.getInstance().getPlayer(player.getObjectId()) != player)
				return new PurchaseResult(PurchaseStatus.FAILED, offer, "You are no longer logged in.");
			if (player.getLevel() < offer.unlockLevel())
				return new PurchaseResult(PurchaseStatus.FAILED, offer, "This item unlocks at level " + offer.unlockLevel() + ".");
			if (offer.race() != Race.PC_ALL && offer.race() != player.getRace())
				return new PurchaseResult(PurchaseStatus.FAILED, offer, "This item is for the other faction.");
			if (offer.gender() != null && offer.gender() != player.getGender())
				return new PurchaseResult(PurchaseStatus.FAILED, offer, "This item requires a different character gender.");
			if (!player.getInventory().tryDecreaseKinah(offer.price()))
				return new PurchaseResult(PurchaseStatus.FAILED, offer, "You do not have enough Kinah.");
			boolean delivered = SystemMailService.sendMail("$$CASH_ITEM_MAIL", player.getName(),
				offer.itemId() + ", " + offer.count(), "0, " + (System.currentTimeMillis() / 1000) + ",",
				offer.itemId(), offer.count(), 0, LetterType.BLACKCLOUD);
			if (!delivered) {
				player.getInventory().increaseKinah(offer.price());
				return new PurchaseResult(PurchaseStatus.FAILED, offer, "Delivery failed. Your Kinah was returned.");
			}
			log.info("Marketplace: {} bought item {} x{} for {} Kinah", player, offer.itemId(), offer.count(), offer.price());
			try {
				MarketplaceProfileService.recordPurchase(player.getObjectId(), new MarketplaceProfileService.Purchase(
					java.util.UUID.randomUUID().toString(), System.currentTimeMillis(), offer.itemId(), offer.name(), offer.count(), offer.price()));
			} catch (IOException e) { log.error("Could not save marketplace purchase history for {}", player, e); }
			return new PurchaseResult(PurchaseStatus.SUCCESS, offer, "Your item was sent through Black Cloud mail.");
		}
	}

	static Player findPlayer(String sessionId) {
		if (sessionId.isBlank())
			return null;
		for (Player player : World.getInstance().getAllPlayers()) {
			if (!player.isOnline() || player.isPlayerBot())
				continue;
			String token = player.getAccount().getSecurityToken();
			if (token.isEmpty())
				continue;
			if (same(sessionId, token) || same(sessionId, hex(token.substring(0, Math.min(16, token.length())))))
				return player;
		}
		return null;
	}

	private static boolean same(String a, String b) {
		return MessageDigest.isEqual(a.getBytes(StandardCharsets.US_ASCII), b.getBytes(StandardCharsets.US_ASCII));
	}

	private static String hex(String value) {
		return java.util.HexFormat.of().formatHex(value.getBytes(StandardCharsets.US_ASCII));
	}

	private static Map<String, String> parseForm(String text) {
		if (text == null)
			return Map.of();
		if (text.length() > 4096)
			return null;
		Map<String, String> result = new HashMap<>();
		for (String pair : text.split("&")) {
			String[] parts = pair.split("=", 2);
			if (parts.length == 2)
				result.put(URLDecoder.decode(parts[0], StandardCharsets.UTF_8), URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
		}
		return result;
	}

	private static String storefront(Player player, String sessionId, Section section, String query, int pageNumber,
		PurchaseResult receipt, CatalogState catalog, String itemRequest, boolean review, String sort, String filter, String view, String notice, boolean fragmentOnly) throws IOException {
		long now = System.currentTimeMillis();
		long sweepAt = nextCleanup.get();
		if (now >= sweepAt && nextCleanup.compareAndSet(sweepAt, now + CLEANUP_INTERVAL_MS)) {
			purchaseForms.entrySet().removeIf(e -> e.getValue().expires() < now);
			purchaseReceipts.entrySet().removeIf(e -> e.getValue().expires() < now);
			webActionForms.entrySet().removeIf(e -> e.getValue().expires() < now);
		}
		MarketplaceProfileService.Snapshot profile = MarketplaceProfileService.snapshot(player.getObjectId());
		if (!view.equals("catalog") && !view.equals("favorites") && !view.equals("history")) view = "catalog";
		long balance = player.getInventory().getKinah();
		if (!sort.equals("curated") && !sort.equals("price-low") && !sort.equals("price-high") && !sort.equals("name")) sort = "curated";
		if (!filter.equals("all") && !filter.equals("usable") && !filter.equals("affordable") && !filter.equals("equip") && !filter.equals("appearance")) filter = "all";
		ActionNonce actionNonce = new ActionNonce();
		StringBuilder tabsInner = new StringBuilder();
		appendShopTab(tabsInner, sessionId, "catalog", "Items", view, "");
		appendShopTab(tabsInner, sessionId, "favorites", "Favorites", view, "favorite");
		appendShopTab(tabsInner, sessionId, "history", "Purchase history", view, "history");
		String shopTabs = hashedRegion("<nav class='shop-tabs' aria-label='Shop pages'", tabsInner.toString(), "</nav>");

		StringBuilder sidebarTopInner = new StringBuilder();
		sidebarTopInner.append("<div class='sidebar-kicker'>YOUR CHARACTER</div><div class='character-name'>")
			.append("<span data-af-raw>").append(escape(player.getName())).append("</span> <small>LV ").append(player.getLevel()).append("</small></div>")
			.append("<div class='character-class'>").append(className(player.getPlayerClass())).append("</div>")
			.append("<div class='wallet-label'>AVAILABLE BALANCE</div><div class='wallet-number'>")
			.append(formatNumber(balance)).append("</div><div class='wallet-unit'>KINAH</div>");
		String sidebarTop = hashedRegion("<div class='sidebar-top'", sidebarTopInner.toString(), "</div>");

		StringBuilder sideNavInner = new StringBuilder();
		Map<Section, Integer> categoryCounts = catalog.categoryCounts();
		for (Section tab : Section.values()) {
			if (tab == Section.EQUIPMENT || tab == Section.EQUIPMENT_WEAPONS || tab == Section.EQUIPMENT_ARMOR) continue;
			if (tab.isChild() && tab.parent() != section && tab.parent() != section.parent()
				&& (section.parent() == null || tab.parent() != section.parent().parent())) continue;
			sideNavInner.append("<a class='side-link").append(tab == section && view.equals("catalog") ? " active" : "")
				.append(tab.isChild() ? " child" : "")
				.append(tab.isGrandchild() ? " grandchild" : "")
				.append(tab != Section.ALL && tab != section && tab.includes(section) ? " branch" : "").append("' href='")
				.append(escape(shopUrl(sessionId, tab, "", 1) + "#shop-content")).append("'><span class='side-symbol'>")
				.append(tab == Section.FEATURED ? "✦" : tab.isChild() ? "·" : "◇")
				.append("</span><span>").append(escape(tab.title)).append("</span><span class='side-count'>")
				.append(formatNumber(categoryCounts.getOrDefault(tab, 0)))
				.append("</span><span class='side-arrow'>›</span></a>");
		}
		String sideNav = hashedRegion("<nav class='side-nav' aria-label='Marketplace categories'", sideNavInner.toString(), "</nav>");

		StringBuilder body = new StringBuilder();
		if (!notice.isEmpty()) body.append("<div class='shop-status' role='status'>").append(escape(notice)).append("</div>");

		SectionLists sectionLists = catalog.bySection().getOrDefault(section, SectionLists.EMPTY);
		Offer chosen = null;
		if (!itemRequest.isBlank()) {
			try {
				int requestedId = Integer.parseInt(itemRequest);
				chosen = catalog.byId().get(requestedId);
				if (chosen != null && !section.includes(chosen.section())) {
					chosen = null;
					for (Offer candidate : sectionLists.curated()) {
						if (candidate.itemId() == requestedId) { chosen = candidate; break; }
					}
				}
			} catch (NumberFormatException ignored) {
				// An invalid detail link falls back to its collection.
			}
		}
		if (receipt != null) {
			appendReceipt(body, player, sessionId, section, query, pageNumber, receipt, balance, sort, filter);
		} else if (view.equals("history") && chosen == null) {
			appendHistory(body, sessionId, profile.purchases(), catalog);
		} else if (chosen != null) {
			appendDetail(body, player, sessionId, section, query, pageNumber, chosen, balance, catalog, review, sort, filter, view, profile.favorites().contains(chosen.itemId()), actionNonce);
		} else {
			body.append("<div class='collection-heading'><div><h2>")
				.append(view.equals("favorites") ? "Favorites" : escape(section.title)).append("</h2><p>")
				.append(view.equals("favorites") ? "Items saved for this character." : escape(section.description)).append("</p></div>")
				.append("<div class='heading-seal' aria-hidden='true'>✦</div></div>");
			if (section.hasChildren() && view.equals("catalog")) {
				body.append("<div class='subcat-strip' aria-label='Browse subcategories'>");
				for (Section child : Section.values()) if (child.parent() == section && categoryCounts.getOrDefault(child, 0) > 0) {
					body.append("<a class='subcat-tile' href='")
						.append(escape(shopUrl(sessionId, child, "", 1) + "#shop-content"))
						.append("'><span class='subcat-kicker'>EXPLORE COLLECTION</span><strong>")
						.append(escape(child.title)).append("</strong><span class='subcat-count'>")
						.append(formatNumber(categoryCounts.getOrDefault(child, 0)))
						.append(" offers →</span></a>");
				}
				body.append("</div>");
			}
			body.append("<form class='finder' method='get' action='/shop#shop-content'><input type='hidden' name='session_id' value='")
				.append(escape(sessionId)).append("'><input type='hidden' name='category' value='").append(section.id)
				.append("'><input type='hidden' name='view' value='").append(view)
				.append("'><div class='search-field'><span>⌕</span><input name='q' maxlength='60' value='")
				.append(escape(query)).append("' placeholder='Search items' aria-label='Search items'></div>")
				.append("<label>ORDER BY<select name='sort'>");
			for (String[] option : new String[][] {{"curated", "Default order"}, {"price-low", "Price: low to high"},
				{"price-high", "Price: high to low"}, {"name", "Name A–Z"}}) {
				body.append("<option value='").append(option[0]).append("'")
					.append(option[0].equals(sort) ? " selected" : "").append(">").append(option[1]).append("</option>");
			}
			body.append("</select></label><label>SHOW<select name='filter'>");
			for (String[] option : new String[][] {{"all", "All items"}, {"usable", "Meets requirements"}, {"equip", "Equippable now"},
				{"appearance", "Appearance items"}, {"affordable", "Within my balance"}}) {
				body.append("<option value='").append(option[0]).append("'")
					.append(option[0].equals(filter) ? " selected" : "").append(">").append(option[1]).append("</option>");
			}
			body.append("</select></label><button class='filter-button' type='submit'>Apply <span>→</span></button></form>");
			List<Offer> base = sectionLists.of(sort);
			String search = query.toLowerCase(Locale.ROOT);
			List<Offer> matches;
			if (!view.equals("favorites") && search.isEmpty() && filter.equals("all")) {
				matches = base;
			} else {
				matches = new ArrayList<>();
				boolean favoritesOnly = view.equals("favorites");
				for (Offer offer : base) {
					if (favoritesOnly && !profile.favorites().contains(offer.itemId())) continue;
					if (!search.isEmpty() && !catalog.search().get(offer).contains(search)) continue;
					if (filter.equals("affordable") && offer.price() > balance) continue;
					if (!filter.equals("all") && !filter.equals("affordable")) {
						OfferMeta meta = catalog.metaOf(offer);
						if (filter.equals("usable") && (!availabilityMessage(player, offer, Long.MAX_VALUE).isEmpty()
							|| !equipmentRequirements(player, meta.template(), meta.equipment()).isEmpty())) continue;
						if (filter.equals("equip") && (!meta.equipment()
							|| !equipmentRequirements(player, meta.template(), true).isEmpty())) continue;
						if (filter.equals("appearance") && !meta.appearance()) continue;
					}
					matches.add(offer);
				}
			}
			int pages = Math.max(1, (matches.size() + PAGE_SIZE - 1) / PAGE_SIZE);
			pageNumber = Math.min(pageNumber, pages);
			int from = (pageNumber - 1) * PAGE_SIZE;
			int to = Math.min(matches.size(), from + PAGE_SIZE);
			body.append("<div class='results-line'><div><span class='result-count'>").append(matches.size())
				.append("</span> ITEMS</div><span>PAGE ").append(pageNumber).append(" / ").append(pages).append("</span></div>")
				.append("<div class='products'>");
			for (int i = from; i < to; i++) {
				Offer offer = matches.get(i);
				appendProductCard(body, player, sessionId, section, query, pageNumber, offer, catalog.metaOf(offer), balance,
					i - from, sort, filter, view, profile.favorites().contains(offer.itemId()), actionNonce);
			}
			body.append("</div>");
			if (matches.isEmpty()) body.append("<div class='empty'><span>◇</span><h3>")
				.append(view.equals("favorites") ? "No saved items" : "No items found").append("</h3><p>")
				.append(view.equals("favorites") ? "Select the star on an item to save it." : "Clear the search or change the filters.").append("</p></div>");
			if (pages > 1) {
				body.append("<div class='pagination'>");
				if (pageNumber > 1) body.append("<a href='").append(escape(shopUrl(sessionId, section, query, pageNumber - 1)
					+ "&sort=" + sort + "&filter=" + filter + "&view=" + view + "#shop-content")).append("'>← Previous</a>");
				int firstPage = Math.max(1, pageNumber - 2);
				int lastPage = Math.min(pages, pageNumber + 2);
				if (firstPage > 1) body.append("<a href='").append(escape(shopUrl(sessionId, section, query, 1)
					+ "&sort=" + sort + "&filter=" + filter + "&view=" + view + "#shop-content")).append("'>1</a>");
				if (firstPage > 2) body.append("<span>…</span>");
				for (int page = firstPage; page <= lastPage; page++) {
					if (page == pageNumber) body.append("<span class='current-page'>").append(page).append("</span>");
					else body.append("<a href='").append(escape(shopUrl(sessionId, section, query, page)
						+ "&sort=" + sort + "&filter=" + filter + "&view=" + view + "#shop-content")).append("'>").append(page).append("</a>");
				}
				if (lastPage < pages - 1) body.append("<span>…</span>");
				if (lastPage < pages) body.append("<a href='").append(escape(shopUrl(sessionId, section, query, pages)
					+ "&sort=" + sort + "&filter=" + filter + "&view=" + view + "#shop-content")).append("'>").append(pages).append("</a>");
				if (pageNumber < pages) body.append("<a href='").append(escape(shopUrl(sessionId, section, query, pageNumber + 1)
					+ "&sort=" + sort + "&filter=" + filter + "&view=" + view + "#shop-content")).append("'>Next →</a>");
				body.append("</div>");
			}
		}
		String mainContent = hashedRegion("<main class='main-content' id='shop-content'", body.toString(), "</main>");
		if (fragmentOnly)
			return "<div id='af-frag'>" + shopTabs + sidebarTop + sideNav + mainContent + "</div>";
		StringBuilder shell = new StringBuilder("<div class='shell'><header class='hero'>")
			.append("<img class='top-art' src='/market/account/media/ascendant-dawn.png' alt=''><div class='top-shade'></div>")
			.append("<div class='hero-inner'><div class='brand'><span class='realm-mark'>✦</span>AETHERFALL</div>")
			.append("<h1>BLACK CLOUD MARKETPLACE</h1>").append(shopTabs).append("</div></header>")
			.append("<div class='shop-layout'><aside class='sidebar'>").append(sidebarTop)
			.append("<div class='sidebar-heading'>CATEGORIES</div>").append(sideNav).append("</aside>")
			.append(mainContent).append("</div><footer class='shop-footer'><div><span class='status-dot'></span>")
			.append("<p>Purchases arrive in Black Cloud mail · Pay with Inventory Kinah</p></div>")
			.append("<div>Review item requirements before purchase</div></footer></div>");
		return page(shell.toString());
	}

	private static void appendReceipt(StringBuilder body, Player player, String sessionId, Section section, String query,
		int pageNumber, PurchaseResult receipt, long balance, String sort, String filter) {
		PurchaseStatus status = receipt.status();
		Offer offer = receipt.offer();
		String collectionUrl = shopUrl(sessionId, section, query, pageNumber) + "&sort=" + sort + "&filter=" + filter + "#shop-content";
		String itemUrl = offer == null ? collectionUrl : shopUrl(sessionId, section, query, pageNumber)
			+ "&sort=" + sort + "&filter=" + filter + "&item=" + offer.itemId() + "#shop-content";
		body.append("<section id='shop-receipt' class='receipt receipt-")
			.append(status.name().toLowerCase(Locale.ROOT)).append("' role='status' aria-live='assertive'>")
			.append("<div class='receipt-head'><div class='receipt-signet' aria-hidden='true'>")
			.append(status == PurchaseStatus.SUCCESS ? "✓" : status == PurchaseStatus.FAILED ? "×" : "?")
			.append("</div><div class='receipt-eyebrow'>BLACK CLOUD MARKETPLACE · KINAH TRANSACTION</div><h2>")
			.append(status == PurchaseStatus.SUCCESS ? "Purchase complete" : status == PurchaseStatus.FAILED
				? "Purchase not completed" : "Purchase status uncertain")
			.append("</h2><p>")
			.append(status == PurchaseStatus.SUCCESS ? "Kinah deducted. Item sent to Black Cloud mail."
				: escape(receipt.message())).append("</p></div><div class='receipt-body'>");
		if (offer != null) {
			body.append("<div class='receipt-item'><div class='receipt-icon'>")
				.append(nativeIcon(offer.itemId(), offer.count(), 64)).append("</div>")
				.append("<div class='receipt-item-copy'><span>ITEM</span><strong>")
				.append("<span data-af-raw>").append(escape(offer.name())).append("</span></strong><small>Quantity ").append(offer.count())
				.append(" · ").append(escape(offer.section().title)).append("</small></div></div>");
		}
		if (status == PurchaseStatus.SUCCESS) {
			body.append("<div class='receipt-ledger'><div><span>Kinah paid</span><strong>")
				.append(formatNumber(offer.price())).append(" Kinah</strong></div>")
				.append("<div><span>Current balance</span><strong>").append(formatNumber(balance))
				.append(" Kinah</strong></div></div>")
				.append("<div class='receipt-delivery'><span aria-hidden='true'>✉</span><div><strong>BLACK CLOUD MAIL DELIVERY</strong><p>")
				.append("<span data-af-raw>").append(escape(offer.name())).append("</span> was sent to <span data-af-raw>").append(escape(player.getName())).append("</span>")
				.append(". Open your in-game mail to collect it.</p></div></div>");
		} else if (status == PurchaseStatus.FAILED) {
			body.append("<div class='receipt-guidance'><strong>No purchase was completed.</strong><p>")
				.append(offer == null ? "Return to the shop and review a fresh offer before trying again."
					: "Review the item requirements and your Kinah balance before trying again.")
				.append("</p></div>");
		} else {
			body.append("<div class='receipt-guidance'><strong>Check before retrying.</strong><p>")
				.append("Look for the item in Black Cloud mail and check your Kinah balance to avoid a second purchase.")
				.append("</p></div>");
		}
		body.append("<div class='receipt-actions'><a class='receipt-action-primary' href='")
			.append(escape(status == PurchaseStatus.FAILED && offer != null ? itemUrl : collectionUrl)).append("'>")
			.append(status == PurchaseStatus.FAILED && offer != null ? "Review item" : "Continue shopping")
			.append(" <span>→</span></a>");
		if (offer != null) body.append("<a class='receipt-action-secondary' href='")
			.append(escape(status == PurchaseStatus.FAILED ? collectionUrl : itemUrl)).append("'>")
			.append(status == PurchaseStatus.FAILED ? "Back to items" : "View item details")
			.append("</a>");
		body.append("</div></div></section>");
	}

	private static void appendProductCard(StringBuilder body, Player player, String sessionId, Section section,
		String query, int pageNumber, Offer offer, OfferMeta meta, long balance, int position, String sort, String filter, String view, boolean favorite, ActionNonce actionNonce) {
		String detailUrl = shopUrl(sessionId, section, query, pageNumber) + "&sort=" + sort + "&filter=" + filter + "&view=" + view + "&item=" + offer.itemId() + "#shop-content";
		String availability = availabilityMessage(player, offer, balance);
		ItemTemplate template = meta.template();
		String equipment = equipmentRequirements(player, template, meta.equipment());
		body.append("<article id='offer-").append(offer.itemId()).append("' class='product quality-")
			.append(offer.quality().name().toLowerCase(Locale.ROOT))
			.append(meta.preview() ? " has-preview" : "")
			.append("'><div class='product-art'>");
		appendActionForm(body, player, sessionId, section, query, pageNumber, sort, filter, view, offer,
			favorite ? "unfavorite" : "favorite", favorite ? "Remove from Favorites" : "Save to Favorites", "favorite-action" + (favorite ? " is-favorite" : ""), false, "favorite", actionNonce);
		body
			.append(nativeIcon(offer.itemId(), offer.count(), 64))
			.append("<span class='product-quantity'>×").append(offer.count()).append("</span></div>")
			.append("<div class='product-content'><div class='product-overline'>")
			.append(escape(offer.section().title)).append(" <span>·</span> ")
			.append(escape(offer.quality().name().replace('_', ' '))).append("</div><h3>")
			.append("<span data-af-raw>").append(escape(offer.name())).append("</span></h3><p data-af-raw>").append(escape(offer.description())).append("</p>")
			.append("<div class='item-chips'><span>LV ").append(offer.unlockLevel()).append("+</span>");
		if (offer.race() != Race.PC_ALL) body.append("<span>").append(offer.race() == Race.ELYOS ? "ELYOS" : "ASMODIAN").append("</span>");
		if (offer.gender() != null) body.append("<span>").append(offer.gender()).append("</span>");
		if (meta.appearance()) body.append("<span class='appearance-chip'>Remodelable</span>");
		if (meta.equipment()) body.append("<span class='").append(equipment.isEmpty() ? "compatible-chip" : "restricted-chip")
			.append("' title='").append(escape(equipment.isEmpty() ? "Equipment requirements met" : equipment)).append("'>")
			.append(equipment.isEmpty() ? "Equippable" : !template.isClassSpecific(player.getPlayerClass()) ? "Other class"
				: template.getRequiredLevel(player.getPlayerClass()) > player.getLevel() ? "Requires Lv " + template.getRequiredLevel(player.getPlayerClass()) : "Restricted")
			.append("</span>");
		if (meta.preview()) body.append("<button class='card-preview' type='button' onclick='return shopPreview(this,")
			.append(offer.itemId()).append(")' aria-label='Item Preview'>Preview</button>");
		body.append("</div></div><div class='product-bottom'><div class='price-label'>PRICE IN KINAH</div><div class='price'>")
			.append(formatNumber(offer.price())).append(" <small>Kinah</small></div>")
			.append("<a class='product-button' href='").append(escape(detailUrl)).append("'>View item <span>→</span></a></div>")
			.append("<button class='info-trigger' type='button' aria-label='Quick details for ")
			.append(escape(offer.name())).append("'>i</button><div class='mini-tooltip' role='tooltip'><span>QUICK LOOK</span><strong>")
			.append("<span data-af-raw>").append(escape(offer.name())).append("</span></strong><p data-af-raw>").append(escape(offer.description())).append("</p><small>")
			.append(availability.isEmpty() ? (equipment.isEmpty() ? "Meets requirements" : escape(equipment)) : escape(availability)).append("</small></div></article>");
	}

	private static void appendDetail(StringBuilder body, Player player, String sessionId, Section section, String query,
		int pageNumber, Offer offer, long balance, CatalogState catalog, boolean review, String sort, String filter, String view, boolean favorite, ActionNonce actionNonce) {
		String back = shopUrl(sessionId, section, query, pageNumber) + "&sort=" + sort + "&filter=" + filter + "&view=" + view;
		String detailUrl = back + "&item=" + offer.itemId();
		String availability = availabilityMessage(player, offer, balance);
		body.append("<div class='breadcrumb'><a href='").append(escape(back + "#offer-" + offer.itemId())).append("'>← ")
			.append(view.equals("favorites") ? "Favorites" : view.equals("history") ? "Purchase history" : escape(section.title))
			.append("</a><span> / </span>").append(review ? "Review purchase" : escape(offer.name())).append("</div>");
		if (review) {
			body.append("<div class='review-page'><h2>Review purchase</h2>")
				.append("<p>Confirm the item, your Kinah total, and where the delivery will go.</p><div class='review-item'>")
				.append(nativeIcon(offer.itemId(), offer.count(), 64))
				.append("<div><strong data-af-raw>").append(escape(offer.name())).append("</strong><span>Quantity ")
				.append(offer.count()).append(" · ").append(escape(offer.section().title)).append("</span></div></div>")
				.append("<div class='review-line'><span>Total price</span><strong id='review-price'>").append(formatNumber(offer.price()))
				.append(" Kinah</strong></div><div class='review-line'><span>Your balance</span><strong>")
				.append(formatNumber(balance)).append(" Kinah</strong></div>")
				.append("<div class='review-line total'><span>Balance after purchase</span><strong id='review-balance-after'>")
				.append(formatNumber(Math.max(0, balance - offer.price()))).append(" Kinah</strong></div>")
				.append("<div class='delivery-note'>✉ &nbsp; Delivered to <strong data-af-raw>").append(escape(player.getName()))
				.append("</strong> through Black Cloud mail after payment.</div>");
			if (availability.isEmpty()) {
				byte[] bytes = new byte[18];
				random.nextBytes(bytes);
				String form = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
				long maximum=purchaseMaximum(offer,balance);
				purchaseForms.put(form, new PurchaseForm(offer, player.getObjectId(), catalog.version(),
					System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(10),maximum));
				body.append("<form method='post' action='/shop#shop-receipt' onsubmit='return shopConfirm(this)'><input type='hidden' name='session_id' value='")
					.append(escape(sessionId)).append("'><input type='hidden' name='category' value='").append(section.id)
					.append("'><input type='hidden' name='q' value='").append(escape(query))
					.append("'><input type='hidden' name='page' value='").append(pageNumber)
					.append("'><input type='hidden' name='sort' value='").append(sort)
					.append("'><input type='hidden' name='filter' value='").append(filter)
					.append("'><input type='hidden' name='view' value='").append(view)
					.append("'><input type='hidden' name='item' value='").append(offer.itemId())
					.append("'><input type='hidden' name='form' value='").append(form)
					.append("'><div class='shop-quantity' data-max='").append(maximum).append("' data-price='").append(offer.price())
					.append("' data-count='").append(offer.count()).append("' data-balance='").append(balance)
					.append("'><label for='quantity'>Quantity · maximum ").append(maximum)
					.append("</label><input id='quantity' name='quantity' type='text' value='1' maxlength='12'><div class='quantity-tools'><button id='max-quantity' type='button'>Max</button></div>")
					.append("<p class='quantity-summary' role='status'></p></div><button class='purchase-button' type='submit'>Confirm & pay ")
					.append(formatNumber(offer.price())).append(" Kinah <span>→</span></button></form>");
			} else body.append("<div class='detail-unavailable'>").append(escape(availability)).append("</div>");
			body.append("<a class='quiet-link' href='").append(escape(detailUrl + "#shop-content")).append("'>← Back to item details</a></div>");
			return;
		}
		OfferMeta meta = catalog.metaOf(offer);
		ItemTemplate template = meta.template();
		String equipment = equipmentRequirements(player, template, meta.equipment());
		body.append("<div class='detail-page'><div class='detail-art quality-")
			.append(offer.quality().name().toLowerCase(Locale.ROOT)).append("'><div class='detail-halo'></div>")
			.append(nativeIcon(offer.itemId(), offer.count(), 64))
			.append("</div><div class='detail-copy'>")
			.append("<div class='eyebrow'>").append(escape(offer.section().title)).append(" · ")
			.append(escape(offer.quality().name().replace('_', ' '))).append("</div><h2>")
			.append("<span data-af-raw>").append(escape(offer.name())).append("</span></h2><p class='detail-description' data-af-raw>")
			.append(escape(offer.description())).append("</p><div class='detail-promise'><span>◆</span><div><strong>Delivery</strong>")
			.append("<p>").append(offer.count()).append(offer.count() == 1 ? " item" : " items")
			.append(" in Black Cloud mail for your character.</p></div></div><div class='detail-price'>")
			.append("<span>PRICE IN KINAH</span><strong>").append(formatNumber(offer.price())).append("</strong></div>");
		if (availability.isEmpty()) body.append("<a class='purchase-button' href='")
			.append(escape(detailUrl + "&review=1#shop-content")).append("'>Review purchase <span>→</span></a>");
		else body.append("<div class='detail-unavailable'>").append(escape(availability)).append("</div>");
		body.append("<p class='purchase-help'>Payment is taken only after you confirm on the next screen.</p></div></div>")
			.append("<div class='item-actions'>");
		appendActionForm(body, player, sessionId, section, query, pageNumber, sort, filter, view, offer,
			favorite ? "unfavorite" : "favorite", favorite ? "Remove from Favorites" : "Save to Favorites", "detail-favorite" + (favorite ? " is-favorite" : ""), true, "favorite", actionNonce);
		if (meta.preview()) {
			body.append("<div class='preview-action'><button type='button' onclick='return shopPreview(this,")
				.append(offer.itemId()).append(")' title='Item Preview' aria-label='Preview appearance'>")
				.append("<img src='/shop/media/ui/preview.svg' alt='' width='16' height='16'><span>Preview appearance</span></button></div>");
		}
		body.append("</div><section class='compatibility-panel'><h3>Character requirements</h3><p class='")
			.append(equipment.isEmpty() ? "requirements-met" : "requirements-unmet").append("'>")
			.append(meta.equipment() ? (equipment.isEmpty() ? "Equipment requirements met." : escape(equipment)) : "Not equippable.").append("</p>");
		if (meta.equipment()) {
			body.append("<div class='class-requirements'>");
			int commonLevel = template.getRequiredLevel(PlayerClass.values()[0]);
			boolean allClasses = commonLevel > 0;
			for (PlayerClass characterClass : PlayerClass.values())
				allClasses &= template.getRequiredLevel(characterClass) == commonLevel;
			if (allClasses) body.append("<span class='current-class'>All classes <b>Lv ").append(commonLevel).append("</b></span>");
			else for (PlayerClass characterClass : PlayerClass.values()) {
				int level = template.getRequiredLevel(characterClass);
				if (level > 0) body.append("<span class='").append(characterClass == player.getPlayerClass() ? "current-class" : "")
					.append("'>").append(className(characterClass)).append(" <b>Lv ").append(level).append("</b></span>");
			}
			body.append("</div>");
		}
		if (meta.appearance()) body.append("<p class='appearance-note'>Can be used for appearance remodeling on compatible equipment.</p>");
		body.append("</section><section class='detail-information'><h3>Item details</h3><div class='detail-tooltip'>")
			.append(itemTooltip(offer, template)).append("</div></section>");
	}

	private static void appendShopTab(StringBuilder body, String sessionId, String target, String label, String current, String icon) {
		body.append("<a class='shop-tab").append(target.equals(current) ? " active" : "").append("' href='")
			.append(escape(shopUrl(sessionId, target.equals("catalog") ? Section.FEATURED : Section.ALL, "", 1) + "&view=" + target))
			.append("'").append(target.equals(current) ? " aria-current='page'" : "").append(">");
		if (!icon.isEmpty()) body.append("<img src='/shop/media/ui/").append(icon).append(".svg' alt='' width='14' height='14'>");
		body.append(label).append("</a>");
	}

	private static void appendActionForm(StringBuilder body, Player player, String sessionId, Section section, String query,
		int pageNumber, String sort, String filter, String view, Offer offer, String action, String label, String css, boolean detail, String icon, ActionNonce actionNonce) {
		String token = actionNonce.next();
		webActionForms.put(token, new WebActionForm(player.getObjectId(), offer.itemId(), action, System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(10)));
		body.append("<form class='").append(css).append("' method='post' action='/shop#")
			.append(detail ? "shop-content" : "offer-" + offer.itemId()).append("' onsubmit='return shopAction(this)'>");
		for (String[] field : new String[][] {{"session_id", sessionId}, {"category", section.id}, {"q", query},
			{"page", String.valueOf(pageNumber)}, {"sort", sort}, {"filter", filter}, {"view", view},
			{"item", detail ? String.valueOf(offer.itemId()) : ""}, {"action", action}, {"form", token}}) {
			body.append("<input type='hidden' name='").append(field[0]).append("' value='").append(escape(field[1])).append("'>");
		}
		body.append("<button type='submit' title='").append(escape(label)).append("' aria-label='").append(escape(label))
			.append("' aria-pressed='").append(action.equals("unfavorite")).append("'>")
			.append("<img src='/shop/media/ui/").append(icon).append(".svg' alt='' width='16' height='16'><span>")
			.append(escape(label)).append("</span></button></form>");
	}

	private static void appendHistory(StringBuilder body, String sessionId, List<MarketplaceProfileService.Purchase> purchases, CatalogState catalog) {
		body.append("<div class='collection-heading'><h2>Purchase history</h2><p>Last 200 purchases for this character. Items are sent through Black Cloud mail.</p></div>");
		if (purchases.isEmpty()) {
			body.append("<div class='empty'><img src='/shop/media/ui/history.svg' width='32' height='32' alt=''><h3>No purchases recorded</h3><p>Completed Cash Shop purchases will appear here.</p></div>");
			return;
		}
		java.time.format.DateTimeFormatter date = java.time.format.DateTimeFormatter.ofPattern("dd MMM yyyy · HH:mm", Locale.ENGLISH)
			.withZone(java.time.ZoneId.of("Europe/Bucharest"));
		body.append("<table class='purchase-history'><thead><tr><th>Item</th><th>Quantity</th><th>Kinah</th><th>Date</th></tr></thead><tbody>");
		for (MarketplaceProfileService.Purchase purchase : purchases) {
			boolean listed = catalog.byId().containsKey(purchase.itemId());
			body.append("<tr><td>").append(nativeIcon(purchase.itemId(), purchase.quantity(), 36)).append("<div>");
			if (listed) body.append("<a href='").append(escape(shopUrl(sessionId, Section.ALL, "", 1) + "&view=history&item=" + purchase.itemId())).append("'>");
			body.append("<span data-af-raw>").append(escape(purchase.name())).append("</span>");
			if (listed) body.append("</a>");
			body.append("<small>Sent to Black Cloud mail</small></div></td><td>×").append(purchase.quantity()).append("</td><td class='history-price'>")
				.append(formatNumber(purchase.price())).append("</td><td class='history-date'>")
				.append(date.format(java.time.Instant.ofEpochMilli(purchase.time()))).append("</td></tr>");
		}
		body.append("</tbody></table>");
	}

	private static boolean isEquipment(ItemTemplate item) {
		return item.getEquipmentType() != EquipType.NONE;
	}

	private static boolean isAppearance(ItemTemplate item) {
		return supportsNativeItemPreview(item) && (item.getMask() & ItemMask.REMODELABLE) != 0;
	}

	private static boolean supportsNativeItemPreview(ItemTemplate item) {
		long visible = ItemSlot.MAIN_OR_SUB.getSlotIdMask() | ItemSlot.HELMET.getSlotIdMask()
			| ItemSlot.TORSO.getSlotIdMask() | ItemSlot.GLOVES.getSlotIdMask() | ItemSlot.BOOTS.getSlotIdMask()
			| ItemSlot.SHOULDER.getSlotIdMask() | ItemSlot.PANTS.getSlotIdMask() | ItemSlot.WINGS.getSlotIdMask();
		return item != null && item.getEquipmentType() != EquipType.NONE && (item.getItemSlot() & visible) != 0
			&& item.getItemGroup() != ItemGroup.KEYBLADE;
	}

	private static String equipmentRequirements(Player player, ItemTemplate item, boolean equippable) {
		if (!equippable || item == null) return "";
		if (item.getRace() != Race.PC_ALL && item.getRace() != player.getRace()) return "Requires " + (item.getRace() == Race.ELYOS ? "Elyos" : "Asmodian");
		if (item.getUseLimits() != null && item.getUseLimits().getGenderPermitted() != null && item.getUseLimits().getGenderPermitted() != player.getGender())
			return "Requires " + item.getUseLimits().getGenderPermitted().name().toLowerCase(Locale.ROOT);
		if (!item.isClassSpecific(player.getPlayerClass()) || item.getRequiredLevel(player.getPlayerClass()) < 1) return "Not equippable by " + className(player.getPlayerClass());
		if (item.getRequiredLevel(player.getPlayerClass()) > player.getLevel()) return "Requires level " + item.getRequiredLevel(player.getPlayerClass());
		if (item.getMaxLevelRestrict(player.getPlayerClass()) > 0 && player.getLevel() > item.getMaxLevelRestrict(player.getPlayerClass()))
			return "Maximum level " + item.getMaxLevelRestrict(player.getPlayerClass());
		if (item.getUseLimits() != null && !item.getUseLimits().verifyRank(player.getAbyssRank().getRank().getId())) return "Abyss Rank requirement not met";
		java.util.Set<Integer> mastery = DataManager.SKILL_DATA.getMasterySkills(item.getItemGroup());
		if (!mastery.isEmpty()) {
			boolean learned = false;
			for (int skillId : mastery) {
				if (player.getSkillList().isSkillPresent(skillId)) { learned = true; break; }
			}
			if (!learned) return "Requires equipment mastery";
		}
		return "";
	}

	private static String className(PlayerClass characterClass) {
		return switch (characterClass) {
			case GUNNER -> "Gunslinger";
			case RIDER -> "Aethertech";
			case BARD -> "Songweaver";
			case ENGINEER -> "Technist";
			case ARTIST -> "Muse";
			case SPIRIT_MASTER -> "Spiritmaster";
			default -> characterClass.name().substring(0, 1) + characterClass.name().substring(1).toLowerCase(Locale.ROOT);
		};
	}

	private static String availabilityMessage(Player player, Offer offer, long balance) {
		if (player.getLevel() < offer.unlockLevel()) return "Unlocks at level " + offer.unlockLevel();
		if (offer.race() != Race.PC_ALL && offer.race() != player.getRace()) return "For the other faction";
		if (offer.gender() != null && offer.gender() != player.getGender()) return "For another character gender";
		if (balance < offer.price()) return "You need more Kinah";
		return "";
	}

	private static String shopUrl(String sessionId, Section section, String query, int pageNumber) {
		return "/shop?session_id=" + URLEncoder.encode(sessionId, StandardCharsets.UTF_8)
			+ "&category=" + section.id + "&q=" + URLEncoder.encode(query, StandardCharsets.UTF_8) + "&page=" + pageNumber;
	}

	private static String itemTooltip(Offer offer, ItemTemplate item) {
		StringBuilder tip = new StringBuilder("<div class='tip-overline'>ITEM DETAILS <span>")
			.append(escape(offer.quality().name().replace('_', ' '))).append("</span></div><div class='tip-name'>")
			.append("<span data-af-raw>").append(escape(offer.name())).append("</span></div><div class='tip-facts'>");
		if (item.getItemGroup() == ItemGroup.NONE)
			appendTipFact(tip, "Category", offer.section().title);
		else
			appendTipFact(tip, "Type", itemGroupName(item.getItemGroup()));
		if (item.getLevel() > 0)
			appendTipFact(tip, "Item level", String.valueOf(item.getLevel()));
		appendTipFact(tip, "Shop unlock", "Level " + offer.unlockLevel());
		if (offer.race() != Race.PC_ALL)
			appendTipFact(tip, "Faction", offer.race() == Race.ELYOS ? "Elyos" : "Asmodian");
		if (offer.gender() != null)
			appendTipFact(tip, "Gender", titleWords(offer.gender().name()));
		if (item.getWeaponBoost() > 0)
			appendTipFact(tip, "Weapon boost", "+" + item.getWeaponBoost());
		if (item.getActions() != null) {
			for (var action : item.getActions().getItemActions()) {
				String effect = switch (action.getClass().getSimpleName()) {
					case "SkillUseAction" -> "Applies an item skill";
					case "PackAction" -> "Opens a bundle";
					case "AdoptPetAction" -> "Adopts a pet";
					case "RideAction" -> "Adds a mount";
					case "TitleAddAction" -> "Unlocks a title";
					case "EmotionLearnAction" -> "Learns an emote";
					case "ExpandInventoryAction" -> "Expands storage";
					case "DyeAction" -> "Changes an item's color";
					case "CosmeticItemAction", "RemodelAction" -> "Changes appearance";
					default -> null;
				};
				if (effect != null)
					appendTipFact(tip, "Use", effect);
			}
		}
		if (item.isWeapon()) {
			WeaponStats weapon = item.getWeaponStats();
			if (weapon.getMaxDamage() > 0)
				appendTipFact(tip, "Weapon damage", weapon.getMinDamage() + "–" + weapon.getMaxDamage());
			if (weapon.getPhysicalAccuracy() > 0)
				appendTipFact(tip, "Accuracy", String.valueOf(weapon.getPhysicalAccuracy()));
			if (weapon.getCritical() > 0)
				appendTipFact(tip, "Critical", String.valueOf(weapon.getCritical()));
		}
		if (item.getManastoneSlots() > 0)
			appendTipFact(tip, "Manastone slots", String.valueOf(item.getManastoneSlots()));
		if (item.getModifiers() != null) {
			for (StatFunction modifier : item.getModifiers()) {
				if (modifier.getName() == null)
					continue;
				String value = (modifier.getValue() > 0 ? "+" : "") + modifier.getValue()
					+ (modifier instanceof StatRateFunction ? "%" : "");
				appendTipFact(tip, statName(modifier.getName().name()), value);
			}
		}
		appendTipFact(tip, "Quantity", formatNumber(offer.count()));
		appendTipFact(tip, "Price", formatNumber(offer.price()) + " Kinah");
		tip.append("</div><div class='tip-description' data-af-raw>").append(escape(offer.description())).append("</div>");
		return tip.toString();
	}

	private static void appendTipFact(StringBuilder tip, String label, String value) {
		tip.append("<div class='tip-row'><span>").append(escape(label)).append("</span><strong>")
			.append(escape(value)).append("</strong></div>");
	}

	private static String titleWords(String name) {
		String[] words = name.toLowerCase(Locale.ROOT).replace('_', ' ').split(" ");
		for (int i = 0; i < words.length; i++) if (!words[i].isEmpty()) words[i] = Character.toUpperCase(words[i].charAt(0)) + words[i].substring(1);
		return String.join(" ", words);
	}

	private static String itemGroupName(ItemGroup group) {
		String name = group.name();
		String armor = switch (name.length() > 3 ? name.substring(0, 3) : "") {
			case "RB_" -> "Cloth "; case "LT_" -> "Leather "; case "CH_" -> "Chain "; case "PL_" -> "Plate "; case "CL_" -> "Costume "; default -> "";
		};
		if (!armor.isEmpty()) name = name.substring(3);
		String part = switch (name) {
			case "GUN" -> "Pistol"; case "CANNON" -> "Aethercannon"; case "KEYBLADE" -> "Aether Key";
			case "WING" -> "Wings"; case "HEAD", "HEADS" -> "Headwear"; case "TORSO" -> "Chest Armor";
			case "GLOVE" -> "Gloves"; case "SHOULDER" -> "Shoulders"; case "PANTS" -> "Leg Armor"; case "SHOES" -> "Foot Armor";
			case "MULTISLOT" -> "Costume"; case "ENCHANTMENT" -> "Enchantment Stone"; case "TAMPERING" -> "Tempering Solution";
			default -> titleWords(name);
		};
		return name.equals("MULTISLOT") ? part : armor + part;
	}

	static String statName(String name) {
		return switch (name) {
			case "MAXHP" -> "HP"; case "MAXMP" -> "MP"; case "MAXDP" -> "DP";
			case "PHYSICAL_ATTACK" -> "Attack"; case "PHYSICAL_ACCURACY" -> "Accuracy";
			case "PHYSICAL_CRITICAL" -> "Crit Strike"; case "MAGICAL_CRITICAL" -> "Crit Spell";
			case "MAGICAL_ACCURACY" -> "Magic Accuracy"; case "MAGICAL_RESIST" -> "Magic Resist";
			case "BOOST_MAGICAL_SKILL", "BOOST_SPELL_ATTACK" -> "Magic Boost";
			case "MAGIC_SKILL_BOOST_RESIST" -> "Magic Suppression"; case "MAGICAL_DEFEND" -> "Magic Defense";
			case "FLY_TIME" -> "Flight Time"; case "FLY_SPEED" -> "Flight Speed"; case "SPEED", "ALLSPEED" -> "Movement Speed";
			case "BOOST_CASTING_TIME" -> "Casting Speed"; case "BOOST_HATE" -> "Enmity Boost"; case "HEAL_BOOST" -> "Healing Boost";
			case "PHYSICAL_CRITICAL_RESIST" -> "Strike Resist"; case "MAGICAL_CRITICAL_RESIST" -> "Spell Resist";
			case "PHYSICAL_CRITICAL_DAMAGE_REDUCE" -> "Strike Fortitude"; case "MAGICAL_CRITICAL_DAMAGE_REDUCE" -> "Spell Fortitude";
			default -> titleWords(name);
		};
	}

	private static String escape(String text) {
		return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
			.replace("'", "&#39;");
	}

	private static String nativeIcon(int itemId, long count, int size) {
		String link = "nc://aion.ItemInfo/ItemTooltip?item=" + itemId + "&count=" + count + "&enchant_count=0&authorize_count=0";
		return "<a class='native-item-icon' href='" + escape(link) + "' title='" + escape(link)
			+ "' onclick='return false' tabindex='-1'><img src='/shop/media/icons/" + itemId + ".png?v=native-3' alt='' width='" + size + "' height='" + size + "'></a>";
	}

	static String formatNumber(long value) {
		String raw = Long.toString(value);
		int len = raw.length();
		int start = raw.startsWith("-") ? 1 : 0;
		if (len - start <= 3) return raw;
		StringBuilder out = new StringBuilder(len + (len - start - 1) / 3);
		if (start == 1) out.append('-');
		int digits = len - start;
		int first = digits % 3;
		if (first == 0) first = 3;
		out.append(raw, start, start + first);
		for (int i = start + first; i < len; i += 3) {
			out.append(',').append(raw, i, i + 3);
		}
		return out.toString();
	}

	private static String hashedRegion(String openTag, String inner, String closeTag) {
		long h = 0xcbf29ce484222325L;
		for (int i = 0; i < inner.length(); i++) {
			h ^= inner.charAt(i);
			h *= 0x100000001b3L;
		}
		return openTag + " data-af-hash='" + Long.toHexString(h) + "'>" + inner + closeTag;
	}

	private static final class ActionNonce {
		private String prefix;
		private int counter;
		String next() {
			if (prefix == null) {
				byte[] bytes = new byte[18];
				random.nextBytes(bytes);
				prefix = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
			}
			return prefix + "-" + (++counter);
		}
	}

	private static String page(String body) {
		return "<!doctype html><html><head><meta charset='utf-8'><meta name='viewport' content='width=device-width, initial-scale=1'>"
			+ "<title>Black Cloud Marketplace</title><link rel='stylesheet' href='/shop/media/marketplace.css?v=companions-2'>"
			+ "<script src='/market/media/af-i18n.js?v=1' defer></script><script src='/shop/media/quantity.js?v=1' defer></script>"
			+ "<script src='/shop/media/marketplace.js?v=5' defer></script>"
			+ "</head><body>" + body + "</body></html>";
	}

	private static void reply(HttpExchange exchange, int status, String html) throws IOException {
		byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
		exchange.sendResponseHeaders(status, bytes.length);
		exchange.getResponseBody().write(bytes);
	}

	private enum Section {
		ALL("all", "All items", "All Cash Shop items. Prices are in Kinah.", "Marketplace"),
		FEATURED("featured", "Featured", "Featured Cash Shop items.", "Marketplace"),
		FASHION("fashion", "Fashion & dyes", "Costumes, headpieces, colors, and hairstyles.", "Appearance"),
		FASHION_OUTFITS("fashion_outfits", "Outfits & pieces", "Costumes and armor appearances.", "Appearance"),
		FASHION_HEADWEAR("fashion_headwear", "Headwear & accessories", "Hats, hoods, and character accessories.", "Appearance"),
		FASHION_DYES("fashion_dyes", "Dyes", "Colors for compatible gear and costumes.", "Appearance"),
		FASHION_HAIR("fashion_hair", "Hairstyles", "Hairstyle change tickets.", "Appearance"),
		WEAPON_LOOKS("weapon_looks", "Weapon appearances", "Appearance items for weapon remodeling.", "Appearance"),
		WEAPON_MELEE("weapon_melee", "Melee & shields", "Blades, heavy weapons, staves, and shields.", "Appearance"),
		WEAPON_RANGED("weapon_ranged", "Ranged looks", "Bows, pistols, and aethercannons.", "Appearance"),
		WEAPON_ARCANE("weapon_arcane", "Magic weapons", "Orbs, Aether Keys, harps, and spellbooks.", "Appearance"),
		EQUIPMENT("equipment", "Equipment", "Sauro weapons and armor for level 65 characters.", "Adventure"),
		EQUIPMENT_WEAPONS("equipment_weapons", "Weapons & shields", "Sauro weapons and shields for combat.", "Adventure"),
		EQUIPMENT_ARMOR("equipment_armor", "Armor sets", "Sauro armor pieces for different classes.", "Adventure"),
		WINGS("wings", "Wings", "Wings and wing appearances.", "Appearance"),
		WING_PERMANENT("wing_permanent", "Permanent wings", "Wings without a duration limit.", "Appearance"),
		WING_SKINS("wing_skins", "Wing skins & timed", "Wing appearances and limited duration styles. Check each item's duration before buying.", "Appearance"),
		COMPANIONS("companions", "Pets & mounts", "Pet eggs and mounts.", "Collection"),
		PETS("pets", "Pets", "Eggs that unlock a pet companion.", "Collection"),
		MOUNTS("mounts", "Mounts", "Rideable companions for travel across Atreia.", "Collection"),
		COLLECTIBLES("collectibles", "Emotes & titles", "Emotion cards and title cards.", "Collection"),
		EMOTES("emotes", "Emotes & dances", "Emotion cards for expressions and dances.", "Collection"),
		TITLES("titles", "Titles", "Cards that add a title to your character.", "Collection"),
		CONVENIENCE("convenience", "Services & storage", "Storage expansion, entry scrolls, and character services.", "Adventure"),
		STORAGE("storage", "Storage expansion", "Cube and warehouse tickets for the next storage tier.", "Adventure"),
		ENTRY_SCROLLS("entry_scrolls", "Bonus entry scrolls", "Reset the entry cooldown for the listed instance.", "Adventure"),
		CHARACTER_SERVICES("character_services", "Character services", "Appearance, name, house, and account convenience items.", "Adventure"),
		SUMMONED_NPCS("summoned_npcs", "Summon NPC services", "Bring a trade broker, merchant, or warehouse manager to your location for five minutes.", "Adventure"),
		TRAVEL("travel", "Travel & return", "Instant return scrolls for quick travel across Atreia.", "Adventure"),
		ESSENTIALS("essentials", "Consumables", "Food, drinks, potions, scrolls, and revival items.", "Adventure"),
		FOOD_DRINK("food_drink", "Food & drinks", "Food and drinks with their listed effects.", "Adventure"),
		TRANSFORMATION_CANDY("transformation_candy", "Transformation candy", "Candies that change your form and grant their listed effects.", "Adventure"),
		RECOVERY("recovery", "Potions & revival", "HP, MP, and revival items.", "Adventure"),
		SUPPLY_SCROLLS("supply_scrolls", "Scrolls & supplies", "Travel and combat scrolls, stones, and shards.", "Adventure"),
		UPGRADES("upgrades", "Gear upgrades", "Stones, shards, and supplements for your equipment.", "Adventure"),
		UPGRADE_STONES("upgrade_stones", "Enchantment stones", "Browse stones by level to enchant compatible equipment.", "Adventure"),
		MANASTONES("manastones", "Manastones", "Socket compatible equipment with the attributes you need.", "Adventure"),
		MANASTONE_PHYSICAL("manastone_physical", "Physical offense", "Attack, accuracy, and critical strike manastones.", "Adventure"),
		MANASTONE_MAGIC("manastone_magic", "Magic & healing", "Magic Boost, Magical Accuracy, and healing manastones.", "Adventure"),
		MANASTONE_VITALITY("manastone_vitality", "HP, MP & flight", "Vitality manastones, including dual-stat varieties.", "Adventure"),
		MANASTONE_DEFENSE("manastone_defense", "Defense & resistance", "Block, evasion, parry, and resistance manastones.", "Adventure"),
		MANASTONE_ANCIENT("manastone_ancient", "Ancient manastones", "Stones for compatible ancient manastone slots.", "Adventure"),
		ENCHANT_SUPPLEMENTS("enchant_supplements", "Enchanting supplements", "Choose a supplement for the target gear quality.", "Adventure"),
		SOCKETING_AIDS("socketing_aids", "Socketing aids", "Supplements for compatible manastone socketing attempts.", "Adventure"),
		UPGRADE_SHARDS("upgrade_shards", "Power & stigma shards", "Shard supplies for combat and stigma use.", "Adventure"),
		UPGRADE_TOOLS("upgrade_tools", "Extraction tools", "Tools used when extracting from equipment.", "Adventure"),
		BUNDLES("bundles", "Bundles & gifts", "Ready-to-open boxes and travel bundles.", "Discover"),
		GIFT_BOXES("gift_boxes", "Gift boxes", "Open boxes for their server-defined contents.", "Discover"),
		TRAVEL_BUNDLES("travel_bundles", "Travel bundles", "Bundles that contain travel supplies.", "Discover");

		private final String id;
		private final String title;
		private final String description;
		private final String group;

		Section(String id, String title, String description, String group) {
			this.id = id;
			this.title = title;
			this.description = description;
			this.group = group;
		}

		private static Section find(String id) {
			for (Section section : values()) {
				if (section.id.equals(id))
					return section;
			}
			return null;
		}

		private static Section selected(String id) {
			Section section = find(id);
			return section != null ? section : FEATURED;
		}

		private Section parent() {
			return switch (this) {
				case FASHION_OUTFITS, FASHION_HEADWEAR, FASHION_DYES, FASHION_HAIR -> FASHION;
				case WEAPON_MELEE, WEAPON_RANGED, WEAPON_ARCANE -> WEAPON_LOOKS;
				case EQUIPMENT_WEAPONS, EQUIPMENT_ARMOR -> EQUIPMENT;
				case WING_PERMANENT, WING_SKINS -> WINGS;
				case PETS, MOUNTS -> COMPANIONS;
				case EMOTES, TITLES -> COLLECTIBLES;
				case STORAGE, ENTRY_SCROLLS, CHARACTER_SERVICES, SUMMONED_NPCS, TRAVEL -> CONVENIENCE;
				case FOOD_DRINK, TRANSFORMATION_CANDY, RECOVERY, SUPPLY_SCROLLS -> ESSENTIALS;
				case UPGRADE_STONES, MANASTONES, ENCHANT_SUPPLEMENTS, SOCKETING_AIDS, UPGRADE_SHARDS, UPGRADE_TOOLS -> UPGRADES;
				case MANASTONE_PHYSICAL, MANASTONE_MAGIC, MANASTONE_VITALITY, MANASTONE_DEFENSE, MANASTONE_ANCIENT -> MANASTONES;
				case GIFT_BOXES, TRAVEL_BUNDLES -> BUNDLES;
				default -> null;
			};
		}

		private boolean isChild() {
			return parent() != null;
		}

		private boolean isGrandchild() {
			return parent() != null && parent().parent() != null;
		}

		private boolean hasChildren() {
			for (Section section : values()) if (section.parent() == this) return true;
			return false;
		}

		private boolean includes(Section offerSection) {
			if (this == ALL)
				return true;
			for (Section current = offerSection; current != null; current = current.parent()) {
				if (current == this)
					return true;
			}
			return false;
		}
	}

	private record Offer(int itemId, long count, long price, Section section, int unlockLevel, String name, String description, Race race, Gender gender, ItemQuality quality) {
	}

	private record FileStamp(FileTime modified, long size) {
	}

	private record OfferMeta(ItemTemplate template, boolean equipment, boolean appearance, boolean preview) {
		private static OfferMeta of(ItemTemplate template) {
			if (template == null) return new OfferMeta(null, false, false, false);
			boolean equip = isEquipment(template);
			boolean preview = supportsNativeItemPreview(template);
			boolean appearance = preview && (template.getMask() & ItemMask.REMODELABLE) != 0;
			return new OfferMeta(template, equip, appearance, preview);
		}
	}

	private record SectionLists(List<Offer> curated, List<Offer> priceLow, List<Offer> priceHigh, List<Offer> name) {
		private static final SectionLists EMPTY = new SectionLists(List.of(), List.of(), List.of(), List.of());
		private static SectionLists from(List<Offer> offers) {
			if (offers.isEmpty()) return EMPTY;
			List<Offer> curated = List.copyOf(offers);
			List<Offer> low = new ArrayList<>(curated);
			low.sort(java.util.Comparator.comparingLong(Offer::price));
			List<Offer> high = new ArrayList<>(curated);
			high.sort(java.util.Comparator.comparingLong(Offer::price).reversed());
			List<Offer> named = new ArrayList<>(curated);
			named.sort(java.util.Comparator.comparing(Offer::name, String.CASE_INSENSITIVE_ORDER));
			return new SectionLists(curated, List.copyOf(low), List.copyOf(high), List.copyOf(named));
		}
		private List<Offer> of(String sort) {
			return switch (sort) {
				case "price-low" -> priceLow;
				case "price-high" -> priceHigh;
				case "name" -> name;
				default -> curated;
			};
		}
	}

	private record CatalogState(List<Offer> offers, List<FileStamp> stamps, long version,
		Map<Section, Integer> categoryCounts, Map<Integer, Offer> byId, Map<Offer, String> search,
		Map<Offer, OfferMeta> meta, Map<Section, SectionLists> bySection) {
		CatalogState(List<Offer> offers, List<FileStamp> stamps, long version) {
			this(offers, stamps, version, index(offers));
		}
		private CatalogState(List<Offer> offers, List<FileStamp> stamps, long version, Map<Integer, Offer> byId) {
			this(offers, stamps, version, counts(offers, byId), byId, searchIndex(offers), metaIndex(offers), sectionIndex(offers, byId));
		}
		private OfferMeta metaOf(Offer offer) {
			OfferMeta cached = meta.get(offer);
			if (cached != null) return cached;
			return OfferMeta.of(DataManager.ITEM_DATA.getItemTemplate(offer.itemId()));
		}
		private static Map<Section, Integer> counts(List<Offer> offers, Map<Integer, Offer> byId) {
			Map<Section, Integer> counts = new HashMap<>();
			for (Offer offer : offers) for (Section section : Section.values())
				if (section != Section.ALL && section.includes(offer.section())) counts.merge(section, 1, Integer::sum);
			counts.put(Section.ALL, byId.size());
			return Map.copyOf(counts);
		}
		private static Map<Integer, Offer> index(List<Offer> offers) {
			Map<Integer, Offer> index = new HashMap<>();
			for (Offer offer : offers) {
				Offer previous = index.get(offer.itemId());
				if (previous == null || previous.section() == Section.FEATURED) index.put(offer.itemId(), offer);
			}
			return Map.copyOf(index);
		}
		private static Map<Offer, String> searchIndex(List<Offer> offers) {
			Map<Offer, String> search = new HashMap<>();
			for (Offer offer : offers) {
				ItemTemplate template = DataManager.ITEM_DATA.getItemTemplate(offer.itemId());
				String localized = template == null ? "" : LocalizedSearchNames.of(template.getL10nId());
				search.put(offer, (offer.name() + " " + offer.description() + (localized.isEmpty() ? "" : " " + localized)).toLowerCase(Locale.ROOT));
			}
			return Map.copyOf(search);
		}
		private static Map<Offer, OfferMeta> metaIndex(List<Offer> offers) {
			Map<Offer, OfferMeta> meta = new HashMap<>(offers.size() * 2 + 1);
			for (Offer offer : offers) {
				meta.put(offer, OfferMeta.of(DataManager.ITEM_DATA.getItemTemplate(offer.itemId())));
			}
			return Map.copyOf(meta);
		}
		private static Map<Section, SectionLists> sectionIndex(List<Offer> offers, Map<Integer, Offer> byId) {
			Map<Section, List<Offer>> grouped = new java.util.EnumMap<>(Section.class);
			for (Section s : Section.values()) grouped.put(s, new ArrayList<>());
			for (Offer offer : offers) {
				if (byId.get(offer.itemId()) == offer) grouped.get(Section.ALL).add(offer);
				for (Section current = offer.section(); current != null; current = current.parent()) {
					grouped.get(current).add(offer);
				}
			}
			Map<Section, SectionLists> frozen = new java.util.EnumMap<>(Section.class);
			grouped.forEach((s, list) -> frozen.put(s, SectionLists.from(list)));
			return Map.copyOf(frozen);
		}
	}
	private record CachedMedia(FileStamp stamp, byte[] bytes) {
	}

	private record PurchaseForm(Offer offer, int playerId, long catalogVersion, long expires,long maximum) {
	}

	private enum PurchaseStatus {
		SUCCESS, FAILED, UNKNOWN
	}

	private record PurchaseResult(PurchaseStatus status, Offer offer, String message) {
	}

	private record StoredReceipt(int playerId, PurchaseResult result, long expires) {
	}

	private record WebActionForm(int playerId, int itemId, String action, long expires) {
	}
}
