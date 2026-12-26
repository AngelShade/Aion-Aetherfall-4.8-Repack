package com.aionemu.gameserver.services;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import com.aionemu.commons.utils.Json;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.sun.net.httpserver.HttpExchange;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Native Season Pass JSON API: online session + connection-bound form for every mutation. */
public final class SeasonPassHttpService {
	private static final Logger log = LoggerFactory.getLogger(SeasonPassHttpService.class);
	private static final SecureRandom RANDOM = new SecureRandom();
	private static final Map<String, Form> FORMS = new ConcurrentHashMap<>();
	private record Form(Player player, Object connection, long expires) {}
	private SeasonPassHttpService() {}

	public static void handle(HttpExchange x) throws IOException {
		try {
			x.getResponseHeaders().set("Cache-Control", "no-store");
			x.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
			x.getResponseHeaders().set("Referrer-Policy", "no-referrer");
			String path = x.getRequestURI().getPath(), method = x.getRequestMethod();
			boolean action = path.equals("/market/pass/action");
			if (!action && !path.equals("/market/pass/state")) {
				send(x, 404, "text/plain", "Not found");
				return;
			}
			if (!com.aionemu.gameserver.configs.main.GSConfig.ENABLE_SEASON_PASS) {
				send(x, 403, "application/json", "{\"error\":\"Season Pass is disabled on this server.\"}");
				return;
			}
			if (!method.equals(action ? "POST" : "GET")) {
				send(x, 405, "application/json", "{\"error\":\"Method not allowed.\"}");
				return;
			}
			Map<String, String> args = parse(action
				? new String(x.getRequestBody().readNBytes(8193), StandardCharsets.UTF_8)
				: x.getRequestURI().getRawQuery());
			Player p = MarketplaceService.findPlayer(args.getOrDefault("session_id", ""));
			if (p == null || !p.isOnline()) {
				send(x, 403, "application/json", "{\"error\":\"Log in and reopen Season Pass from Additional Functions.\"}");
				return;
			}
			String notice = "";
			if (action) {
				if (!WebUiConnection.sameOrigin(x))
					throw new IllegalArgumentException("Reopen the pass to continue.");
				Form form = FORMS.get(args.getOrDefault("request", ""));
				if (form == null || form.player() != p || form.connection() != p.getClientConnection() || form.expires() < System.currentTimeMillis()) {
					send(x, 403, "application/json", "{\"error\":\"This selection expired. Refresh the pass.\"}");
					return;
				}
				notice = SeasonPassService.action(p, args, args.get("request"));
			}
			var state = SeasonPassService.snapshot(p);
			long now = System.currentTimeMillis();
			FORMS.entrySet().removeIf(e -> e.getValue().expires() < now);
			if (FORMS.size() >= 5000)
				throw new IllegalStateException("Season Pass is busy.");
			byte[] bytes = new byte[24];
			RANDOM.nextBytes(bytes);
			String id = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
			FORMS.put(id, new Form(p, p.getClientConnection(), now + 600000));
			state.put("request", id);
			state.put("notice", notice);
			send(x, 200, "application/json", Json.write(state));
		} catch (IllegalArgumentException e) {
			send(x, 400, "application/json", Json.write(Map.of("error", e.getMessage())));
		} catch (Exception e) {
			log.error("Season Pass request failed", e);
			send(x, 503, "application/json", "{\"error\":\"Season Pass is unavailable. Refresh before trying again.\"}");
		} finally {
			x.close();
		}
	}

	static Map<String, String> parse(String text) {
		if (text == null)
			return new HashMap<>();
		if (text.length() > 8192)
			throw new IllegalArgumentException("Request is too large.");
		Map<String, String> out = new HashMap<>();
		for (String part : text.split("&")) {
			String[] kv = part.split("=", 2);
			if (kv.length == 2)
				out.put(URLDecoder.decode(kv[0], StandardCharsets.UTF_8), URLDecoder.decode(kv[1], StandardCharsets.UTF_8));
		}
		return out;
	}

	private static void send(HttpExchange x, int status, String type, String body) throws IOException {
		byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
		x.getResponseHeaders().set("Content-Type", type + "; charset=utf-8");
		x.sendResponseHeaders(status, bytes.length);
		x.getResponseBody().write(bytes);
	}
}
