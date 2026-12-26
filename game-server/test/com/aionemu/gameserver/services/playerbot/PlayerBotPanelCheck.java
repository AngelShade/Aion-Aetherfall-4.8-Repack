package com.aionemu.gameserver.services.playerbot;

import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import com.aionemu.gameserver.dataholders.*;
import com.aionemu.gameserver.model.templates.item.actions.*;
import com.aionemu.gameserver.services.PlayerBotHttpService;
import com.sun.net.httpserver.HttpServer;
import jakarta.xml.bind.JAXBContext;

/** Real local HTTP routes and production media. No database, game account or installed server. */
public final class PlayerBotPanelCheck {
	private static int checks;
	private static void check(boolean value, String message) { checks++; if (!value) throw new AssertionError("FAIL: " + message); }
	public static void main(String[] args) throws Exception {
		var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/market/companions", PlayerBotHttpService::handle); server.start();
		try (var client = HttpClient.newHttpClient()) {
			String base = "http://127.0.0.1:" + server.getAddress().getPort();
			for (String path : new String[] {"", "/media/bots.js", "/media/bots.css"}) {
				var result = client.send(HttpRequest.newBuilder(URI.create(base + "/market/companions" + path)).GET().build(), HttpResponse.BodyHandlers.ofString());
				check(result.statusCode() == 200 && !result.body().isBlank(), "production companion media is served: " + path);
				check(result.headers().firstValue("Cache-Control").orElse("").equals("no-store"), "companion responses do not retain character state");
				check(result.headers().firstValue("X-Content-Type-Options").orElse("").equals("nosniff"), "companion media retains explicit content types");
			}
			for (String path : new String[] {"/state", "/action"}) {
				var request = HttpRequest.newBuilder(URI.create(base + "/market/companions" + path));
				if (path.equals("/action")) request.POST(HttpRequest.BodyPublishers.ofString("action=create&name=Unavailable")); else request.GET();
				var result = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
				check(result.statusCode() == 403 && result.body().contains("Log in"), "unauthenticated " + path + " is rejected before game state access");
			}
			var wrongMethod = client.send(HttpRequest.newBuilder(URI.create(base + "/market/companions/action")).GET().build(), HttpResponse.BodyHandlers.ofString());
			check(wrongMethod.statusCode() == 405, "GET cannot mutate companions");
			var duplicate = client.send(HttpRequest.newBuilder(URI.create(base + "/market/companions/action")).POST(HttpRequest.BodyPublishers.ofString("action=create&action=dismiss")).build(), HttpResponse.BodyHandlers.ofString());
			check(duplicate.statusCode() == 400, "ambiguous mutation request fails closed");
			var oversized = client.send(HttpRequest.newBuilder(URI.create(base + "/market/companions/action")).POST(HttpRequest.BodyPublishers.ofString("name=" + "x".repeat(9000))).build(), HttpResponse.BodyHandlers.ofString());
			check(oversized.statusCode() == 400, "oversized body cannot reach recruitment");
			var traversal = client.send(HttpRequest.newBuilder(URI.create(base + "/market/companions/media/../main/playerbots.properties")).GET().build(), HttpResponse.BodyHandlers.ofString());
			check(traversal.statusCode() == 404, "media handler cannot serve arbitrary configuration files");
			var botsJs = client.send(HttpRequest.newBuilder(URI.create(base + "/market/companions/media/bots.js")).GET().build(), HttpResponse.BodyHandlers.ofString()).body();
			check(botsJs.contains("action: 'useitem'") && botsJs.contains("item.usable"), "bots.js exposes Use action for usable carried companion items");
			check(botsJs.contains("action: 'sellitem'") && botsJs.contains("action: 'selljunk'") && botsJs.contains("action: 'sellpartyjunk'"), "bots.js exposes direct sell item, sell junk and sell party junk actions");
			check(botsJs.contains("action: 'buyfrombot'") && botsJs.contains("item.marketBuyable") && botsJs.contains("item.marketBuyPrice"), "bots.js exposes Buy at Market Price action for companion items");
			check(botsJs.contains("action: 'openboxes'") && botsJs.contains("action: 'discarditem'") && botsJs.contains("confirm: 'yes'"), "bots.js exposes open reward boxes and confirmed discard actions");
			check(botsJs.contains("body._builders = {}") && botsJs.contains("rosterArgs.detailBot"), "bots.js lazily builds equipment sub-tabs and scopes detail requests to the inspected companion");
			// Verify /market/tooltip rejects unauthenticated callers cleanly
			server.createContext("/market/tooltip", com.aionemu.gameserver.services.CentralMarketHttpService::handle);
			var tooltipNoAuth = client.send(HttpRequest.newBuilder(URI.create(base + "/market/tooltip?item=100000096&enchant=0&temper=0")).GET().build(), HttpResponse.BodyHandlers.ofString());
			check(tooltipNoAuth.statusCode() == 403, "unauthenticated /market/tooltip is rejected before touching market database");
			check(com.aionemu.gameserver.services.CentralMarketService.tooltipQuote(0, 0, 0).equals("tradable=0\n"), "tooltipQuote fails closed when market is not ready or item invalid");
			var xml = """
				<skill_data>
					<skill_template skill_id="991901" activation="ACTIVE"><properties first_target="ME"/><effects><xpboost percent="50" e="1"/></effects></skill_template>
					<skill_template skill_id="991902" activation="ACTIVE"><properties first_target="ME"/><effects><return e="1"/></effects></skill_template>
					<skill_template skill_id="991903" activation="ACTIVE"><properties first_target="TARGET"/><effects><xpboost percent="50" e="1"/></effects></skill_template>
					<skill_template skill_id="991904" activation="TOGGLE"><properties first_target="ME"/><effects><xpboost percent="50" e="1"/></effects></skill_template>
				</skill_data>
				""";
			var skillData = (SkillData) JAXBContext.newInstance(SkillData.class).createUnmarshaller().unmarshal(new java.io.StringReader(xml));
			DataManager.SKILL_DATA = skillData;
			check(PlayerBotItemUse.safeSkill(skillData.getSkillTemplate(991901)), "self-targeted XP boost consumable skill is safe for companion item use");
			check(!PlayerBotItemUse.safeSkill(skillData.getSkillTemplate(991902)), "return/teleport skill is blocked for companion item use");
			check(!PlayerBotItemUse.safeSkill(skillData.getSkillTemplate(991903)), "enemy/external-target skill is blocked for companion item use");
			check(!PlayerBotItemUse.safeSkill(skillData.getSkillTemplate(991904)), "toggle skill is blocked for companion item use");
			check(PlayerBotItemUse.safeAction(new TitleAddAction()) && PlayerBotItemUse.safeAction(new SkillLearnAction()) && PlayerBotItemUse.safeAction(new CraftLearnAction()), "self-contained title/book/recipe item actions are admitted");
			check(!PlayerBotItemUse.safeAction(new DyeAction()) && !PlayerBotItemUse.safeAction(new QuestStartAction()) && !PlayerBotItemUse.safeAction(new DecomposeAction()), "target-item, client-dialog and box actions are excluded from direct companion item use");
			System.out.println("OK: " + checks + " production companion HTTP route, media, item-use safety and unauthenticated request checks");
		} finally { server.stop(0); }
	}
}
