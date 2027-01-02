package com.aionemu.gameserver.services;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.aionemu.commons.utils.Json;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.sun.net.httpserver.HttpExchange;

/** Native BDO Enhancement JSON API: authenticated session + connection-bound form nonce. */
public final class BdoEnhanceHttpService {

	private static final Logger log = LoggerFactory.getLogger(BdoEnhanceHttpService.class);
	private static final SecureRandom RANDOM = new SecureRandom();
	private static final Map<String, Form> FORMS = new ConcurrentHashMap<>();

	private record Form(Player player, Object connection, long expires) {}

	private BdoEnhanceHttpService() {}

	public static void handle(HttpExchange x) throws IOException {
		try {
			x.getResponseHeaders().set("Cache-Control", "no-store");
			x.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
			x.getResponseHeaders().set("Referrer-Policy", "no-referrer");
			String path = x.getRequestURI().getPath();
			String method = x.getRequestMethod();
			boolean action = path.equals("/market/enhance/action");
			if (!action && !path.equals("/market/enhance/state")) {
				send(x, 404, "text/plain", "Not found");
				return;
			}
			if (!method.equals(action ? "POST" : "GET")) {
				send(x, 405, "application/json", "{\"error\":\"Method not allowed.\"}");
				return;
			}
			Map<String, String> args = parse(action
				? new String(x.getRequestBody().readNBytes(4097), StandardCharsets.UTF_8)
				: x.getRequestURI().getRawQuery());
			Player p = MarketplaceService.findPlayer(args.getOrDefault("session_id", ""));
			if (p == null || !p.isOnline() || p.isPlayerBot()) {
				send(x, 403, "application/json", "{\"error\":\"Log in and reopen Enhancement.\"}");
				return;
			}
			if (!action && "1".equals(args.get("sig"))) {
				send(x, 200, "application/json", Json.write(Map.of("sig", BdoEnhanceService.bagSignature(p))));
				return;
			}
			String notice = "";
			if (action) {
				if (!WebUiConnection.sameOrigin(x)) {
					throw new IllegalArgumentException("Reopen Enhancement to continue.");
				}
				Form form = FORMS.get(args.getOrDefault("request", ""));
				if (form == null || form.player() != p || form.connection() != p.getClientConnection() || form.expires() < System.currentTimeMillis()) {
					send(x, 403, "application/json", "{\"error\":\"This session expired. Click Refresh.\"}");
					return;
				}
				notice = BdoEnhanceService.action(p, args);
			}
			int objId = parseInt(args.get("objId"), 0);
			int stoneId = parseInt(args.get("stoneId"), 0);
			int suppId = parseInt(args.get("suppId"), 0);
			String tab = args.getOrDefault("tab", "equipped");
			String mode = args.getOrDefault("mode", "");
			Map<String, Object> state = BdoEnhanceService.snapshot(p, objId, stoneId, suppId, tab, mode);
			long now = System.currentTimeMillis();
			FORMS.entrySet().removeIf(e -> e.getValue().expires() < now);
			if (FORMS.size() >= 5000) {
				throw new IllegalStateException("Enhancement is busy.");
			}
			byte[] bytes = new byte[24];
			RANDOM.nextBytes(bytes);
			String id = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
			FORMS.put(id, new Form(p, p.getClientConnection(), now + 600_000L));
			state.put("request", id);
			state.put("notice", notice);
			send(x, 200, "application/json", Json.write(state));
		} catch (IllegalArgumentException e) {
			send(x, 400, "application/json", Json.write(Map.of("error", e.getMessage())));
		} catch (Exception e) {
			log.error("Enhancement request failed", e);
			send(x, 503, "application/json", "{\"error\":\"Enhancement is unavailable. Refresh and try again.\"}");
		} finally {
			x.close();
		}
	}

	private static Map<String, String> parse(String text) {
		if (text == null) return new HashMap<>();
		if (text.length() > 4096) throw new IllegalArgumentException("Request is too large.");
		Map<String, String> out = new HashMap<>();
		for (String part : text.split("&")) {
			String[] kv = part.split("=", 2);
			if (kv.length == 2) {
				out.put(URLDecoder.decode(kv[0], StandardCharsets.UTF_8), URLDecoder.decode(kv[1], StandardCharsets.UTF_8));
			}
		}
		return out;
	}

	private static int parseInt(String value, int fallback) {
		if (value == null || value.isBlank()) return fallback;
		try { return Integer.parseInt(value.trim()); } catch (NumberFormatException e) { return fallback; }
	}

	private static void send(HttpExchange x, int status, String type, String body) throws IOException {
		byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
		x.getResponseHeaders().set("Content-Type", type + "; charset=utf-8");
		x.sendResponseHeaders(status, bytes.length);
		x.getResponseBody().write(bytes);
	}
}
