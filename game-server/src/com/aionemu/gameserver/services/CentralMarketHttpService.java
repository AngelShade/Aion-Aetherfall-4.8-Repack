package com.aionemu.gameserver.services;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import com.aionemu.commons.utils.Json;
import com.aionemu.gameserver.configs.main.HTMLConfig;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.sun.net.httpserver.HttpExchange;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Small ES5 browser API. Every mutation requires a character-bound request receipt. */
public final class CentralMarketHttpService {
	private static final Logger log=LoggerFactory.getLogger(CentralMarketHttpService.class);
	private static final Path MEDIA=Path.of("config/central-market/media");
	private static final Map<String,Form> FORMS=new ConcurrentHashMap<>();
	private static final SecureRandom RANDOM=new SecureRandom();
	private static final Set<Integer> CLIENT_ITEMS=ConcurrentHashMap.newKeySet();
	static void loadIcons() throws IOException {
		CLIENT_ITEMS.clear();
		for(String line:Files.readAllLines(MEDIA.resolve("icon_sources.tsv"))) {
			String[] fields=line.split("\t");
			if(fields.length>=2 && fields[0].matches("[0-9]{9}")) CLIENT_ITEMS.add(Integer.parseInt(fields[0]));
		}
	}
	static boolean hasClientItem(int item) { return CLIENT_ITEMS.contains(item); }
	private record Form(Player player,Object connection,long expires) {}
	private CentralMarketHttpService() {}

	static String marketPage(String page, String query) {
		return Aion2WebAppearance.enabled(query)
			? Aion2WebAppearance.decorate(page, "/market/media/market-aion2.css?v=1", "<body>", "<body class=\"aion2-market\">")
			: page;
	}

	public static void handle(HttpExchange x) throws IOException {
		try {
			x.getResponseHeaders().set("Cache-Control","no-store");
			x.getResponseHeaders().set("X-Content-Type-Options","nosniff");
			x.getResponseHeaders().set("Referrer-Policy","same-origin");
			String path=x.getRequestURI().getPath(), method=x.getRequestMethod();
			if (!method.equals("GET")&&!method.equals("POST")){send(x,405,"application/json","{\"error\":\"Method not allowed.\"}");return;}
			if (method.equals("GET") && path.equals("/market")) {
				String page = Files.readString(MEDIA.resolve("market.html"));
				send(x, 200, "text/html", marketPage(page, x.getRequestURI().getRawQuery()));
				return;
			}
			if (method.equals("GET") && path.startsWith("/market/media/")) {
				String file=path.substring("/market/media/".length());
				// Item image URLs are fulfilled inside the patched client from Items.pak.
				if(!file.matches("market\\.(css|js)|market-aion2\\.css|(?:quantity|af-i18n)\\.js")){send(x,404,"text/plain","Native client icon bridge required");return;}
				Path asset=MEDIA.resolve(file); if(!Files.isRegularFile(asset)){send(x,404,"text/plain","Not found");return;}
				byte[] data=Files.readAllBytes(asset);if(file.endsWith(".css"))data=WindowTextScale.css(data);x.getResponseHeaders().set("Content-Type",file.endsWith(".js")?"application/javascript; charset=utf-8":"text/css; charset=utf-8");
				x.sendResponseHeaders(200,data.length);x.getResponseBody().write(data);return;
			}
			if (method.equals("GET") && path.equals("/market/tooltip")) {
				Map<String,String> q=parse(x.getRequestURI().getRawQuery());
				Player p=MarketplaceService.findPlayer(q.getOrDefault("session_id",q.getOrDefault("token","")));
				if(p==null||!p.isOnline()||p.isPlayerBot()){send(x,403,"text/plain","");return;}
				int itemId=parseInt(q.get("item"),0), enchant=parseInt(q.get("enchant"),0), temper=parseInt(q.get("temper"),0);
				if (!com.aionemu.gameserver.configs.main.CentralMarketSimulationConfig.MARKET_ENABLED) {
					send(x, 200, "text/plain", "tradable=0\n" + WeaponPlusAura.tooltipFields(itemId, enchant));
					return;
				}
				send(x,200,"text/plain",CentralMarketService.tooltipQuote(itemId,enchant,temper));
				return;
			}
			if (!path.equals("/market/state") && !path.equals("/market/action")){send(x,404,"application/json","{\"error\":\"Not found.\"}");return;}
			if (!com.aionemu.gameserver.configs.main.CentralMarketSimulationConfig.MARKET_ENABLED) {
				send(x, 403, "application/json", "{\"error\":\"Central Market is disabled on this server.\"}");
				return;
			}
			Map<String,String> args=parse(method.equals("POST")?new String(x.getRequestBody().readNBytes(16385),StandardCharsets.UTF_8):x.getRequestURI().getRawQuery());
			Player p=MarketplaceService.findPlayer(args.getOrDefault("session_id",args.getOrDefault("token","")));
			if(p==null||!p.isOnline()){send(x,403,"application/json","{\"error\":\"Log in, then reopen Warehouse.\"}");return;}
			String notice="";
			if(path.equals("/market/action")) {
				if(!method.equals("POST")){send(x,405,"application/json","{\"error\":\"Use POST for warehouse actions.\"}");return;}
				if(!WebUiConnection.sameOrigin(x))throw new IllegalArgumentException("Reopen Warehouse to continue.");
				String id=args.getOrDefault("request",""); Form form=FORMS.get(id);
				if(form==null||form.player()!=p||form.connection()!=p.getClientConnection()||form.expires()<System.currentTimeMillis()) {
					send(x,403,"application/json","{\"error\":\"This form expired. Refresh Warehouse.\"}");return;
				}
				notice=CentralMarketService.action(p,args,id);
				if(Set.of("transfer","transferBatch","kinah","favorite","saveSearch").contains(args.getOrDefault("action","")))
					args.put("skipDetail","1");
			} else if(!method.equals("GET")){send(x,405,"application/json","{\"error\":\"Use GET for market data.\"}");return;}
			long readStarted=System.nanoTime();
			Map<String,Object> state=CentralMarketService.snapshot(p,args);
			x.getResponseHeaders().set("Server-Timing","market;dur="+(System.nanoTime()-readStarted)/1_000_000);
			long now=System.currentTimeMillis();FORMS.entrySet().removeIf(e->e.getValue().expires()<now);
			if(FORMS.size()>5000)throw new IllegalStateException("Market is busy. Try again.");
			byte[] random=new byte[24];RANDOM.nextBytes(random);String id=Base64.getUrlEncoder().withoutPadding().encodeToString(random);
			FORMS.put(id,new Form(p,p.getClientConnection(),now+600000));state.put("request",id);state.put("notice",notice);state.put("codex",HTMLConfig.CODEX_ENABLED);
			send(x,200,"application/json",Json.write(state));
		} catch(IllegalArgumentException e){send(x,400,"application/json",Json.write(Map.of("error",e.getMessage())));}
		catch(Exception e){log.error("Central Market request failed",e);send(x,503,"application/json","{\"error\":\"Central Market is unavailable. Refresh before trying again.\"}");}
		finally{x.close();}
	}
	private static int parseInt(String value,int fallback) {
		if(value==null||value.isBlank())return fallback;
		try{return Integer.parseInt(value.trim());}catch(NumberFormatException e){return fallback;}
	}
	private static Map<String,String> parse(String text) {
		if(text==null)return new HashMap<>();if(text.length()>16384)throw new IllegalArgumentException("Request is too large.");
		Map<String,String> args=new HashMap<>();for(String part:text.split("&")){String[] kv=part.split("=",2);if(kv.length==2)args.put(URLDecoder.decode(kv[0],StandardCharsets.UTF_8),URLDecoder.decode(kv[1],StandardCharsets.UTF_8));}return args;
	}
	private static void send(HttpExchange x,int status,String type,String body) throws IOException {
		byte[] bytes=body.getBytes(StandardCharsets.UTF_8);x.getResponseHeaders().set("Content-Type",type+"; charset=utf-8");x.sendResponseHeaders(status,bytes.length);x.getResponseBody().write(bytes);
	}
}
