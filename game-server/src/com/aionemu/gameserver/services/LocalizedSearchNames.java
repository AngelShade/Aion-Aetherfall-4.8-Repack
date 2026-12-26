package com.aionemu.gameserver.services;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPInputStream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Optional localized item/NPC/class names (extracted from authentic 4.8 language packs)
 * used so search boxes match both English and Simplified Chinese queries.
 */
public final class LocalizedSearchNames {

	private static final Logger log = LoggerFactory.getLogger(LocalizedSearchNames.class);
	private static final Path DEFAULT_ZH_CN = Path.of("config/localized-search/zh-cn.tsv.gz");
	private static final Map<String, String> ZH_CLASSES = buildClassAliases();
	private static volatile Map<Integer, String> names;

	private LocalizedSearchNames() {
	}

	private static Map<String, String> buildClassAliases() {
		Map<String, String> map = new LinkedHashMap<>();
		map.put("战士", "WARRIOR");
		map.put("剑星", "GLADIATOR");
		map.put("守护星", "TEMPLAR");
		map.put("侦察者", "SCOUT");
		map.put("杀星", "ASSASSIN");
		map.put("弓星", "RANGER");
		map.put("法师", "MAGE");
		map.put("魔道星", "SORCERER");
		map.put("精灵星", "SPIRIT_MASTER");
		map.put("祭司", "PRIEST");
		map.put("治愈星", "CLERIC");
		map.put("护法星", "CHANTER");
		map.put("工程师", "ENGINEER");
		map.put("枪炮星", "GUNNER");
		map.put("机甲星", "RIDER");
		map.put("艺术家", "ARTIST");
		map.put("吟游星", "BARD");
		return Collections.unmodifiableMap(map);
	}

	private static Map<Integer, String> table() {
		Map<Integer, String> loaded = names;
		if (loaded != null)
			return loaded;
		synchronized (LocalizedSearchNames.class) {
			if (names != null)
				return names;
			names = load(DEFAULT_ZH_CN);
			return names;
		}
	}

	static Map<Integer, String> load(Path path) {
		if (path == null || !Files.isRegularFile(path))
			return Map.of();
		Map<Integer, String> loaded = new HashMap<>(163840);
		try (BufferedReader reader = new BufferedReader(new InputStreamReader(new GZIPInputStream(Files.newInputStream(path)), StandardCharsets.UTF_8))) {
			String line;
			while ((line = reader.readLine()) != null) {
				int tab = line.indexOf('\t');
				if (tab <= 0 || tab + 1 >= line.length())
					continue;
				try {
					int id = Integer.parseInt(line.substring(0, tab));
					String value = line.substring(tab + 1).trim();
					if (!value.isEmpty())
						loaded.put(id, value);
				} catch (NumberFormatException ignored) {
				}
			}
			log.info("Loaded {} localized search names from {}", loaded.size(), path);
			return Collections.unmodifiableMap(loaded);
		} catch (IOException e) {
			log.warn("Could not load localized search names from {}: {}", path, e.getMessage());
			return Map.of();
		}
	}

	public static String of(int l10nId) {
		if (l10nId <= 0)
			return "";
		return table().getOrDefault(l10nId, "");
	}

	public static String searchText(String english, int l10nId) {
		String base = english == null ? "" : english.toLowerCase(Locale.ROOT);
		String extra = of(l10nId);
		if (extra.isEmpty())
			return base;
		return base + " " + extra.toLowerCase(Locale.ROOT);
	}

	public static boolean matches(String english, int l10nId, String lowerQuery) {
		if (lowerQuery == null || lowerQuery.isEmpty())
			return true;
		if (english != null && english.toLowerCase(Locale.ROOT).contains(lowerQuery))
			return true;
		String extra = of(l10nId);
		return !extra.isEmpty() && extra.toLowerCase(Locale.ROOT).contains(lowerQuery);
	}

	public static List<String> matchingPlayerClasses(String query) {
		if (query == null)
			return List.of();
		String trimmed = query.trim();
		if (trimmed.isEmpty())
			return List.of();
		List<String> matched = new ArrayList<>();
		for (var entry : ZH_CLASSES.entrySet()) {
			if (entry.getKey().contains(trimmed) || trimmed.contains(entry.getKey()))
				matched.add(entry.getValue());
		}
		return matched;
	}
}
