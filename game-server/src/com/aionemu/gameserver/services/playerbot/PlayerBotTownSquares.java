package com.aionemu.gameserver.services.playerbot;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.random.RandomGenerator;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.aionemu.gameserver.configs.main.PlayerBotMerchantConfig;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.model.Race;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.templates.world.WorldMapTemplate;
import com.aionemu.gameserver.model.templates.zone.ZoneClassName;
import com.aionemu.gameserver.model.templates.zone.ZoneInfo;
import com.aionemu.gameserver.world.World;
import com.aionemu.gameserver.world.WorldMapType;
import com.aionemu.gameserver.world.geo.GeoService;

/**
 * Derived central town squares for merchant private shops and natural town roaming.
 * Built lazily from native service-hub clusters and SUB zone polygons, validated against
 * real geodata (landing safety, flat slope across cardinal probes, and NPC clearance).
 * No hardcoded coordinates, no per-tick world scans.
 */
final class PlayerBotTownSquares {
	private static final Logger LOG = LoggerFactory.getLogger(PlayerBotTownSquares.class);
	static final float CLUSTER_RADIUS = 50f;
	static final float CLUSTER_Z_BAND = 15f;
	static final float SLOPE_PROBE_DIST = 2.5f;
	static final float MAX_SLOPE_RISE = 1.2f;
	static final float NPC_CLEARANCE = 3.0f;
	private static final float[] STALL_RINGS = { 6f, 10f, 14f, 18f, 22f };

	record HubPoint(float x, float y, float z, boolean city) {}
	record ZoneMatch(String name, int score) {}
	record Square(String id, int map, Race race, String zoneName, float x, float y, float z, int score,
		List<PlayerBotNavigation.Point> stalls) {
		Square {
			stalls = List.copyOf(stalls);
		}
	}

	private record CacheKey(int map, Race race, float maxRadius) {}
	private static volatile Object SPAWN_SOURCE;
	private static volatile Object ZONE_SOURCE;
	private static final Map<CacheKey, List<Square>> CACHE = new ConcurrentHashMap<>();

	static int zoneScore(String name, ZoneClassName type) {
		if (type != ZoneClassName.SUB || name == null || name.isEmpty())
			return 0;
		if (name.matches(".*(SQUARE|PLAZA|MARKET).*"))
			return 20;
		if (name.matches(".*(HALL_OF_PROSPERITY|FORTRESS|CITADEL|TOWN|VILLAGE).*"))
			return 8;
		return 0;
	}

	static boolean isHousingMap(int map) {
		return map == WorldMapType.ORIEL.getId() || map == WorldMapType.PERNON.getId();
	}

	static boolean isFlatSlope(float centerZ, float[] cardinalZ, float maxRise) {
		if (!Float.isFinite(centerZ) || cardinalZ == null || cardinalZ.length < 4)
			return false;
		for (int i = 0; i < 4; i++) {
			float nz = cardinalZ[i];
			if (!Float.isFinite(nz) || Math.abs(nz - centerZ) > maxRise)
				return false;
		}
		return true;
	}

	static boolean spotClearOfNpcs(float x, float y, float z, List<float[]> npcs, float minClearance) {
		double minSq = (double) minClearance * minClearance;
		for (float[] npc : npcs) {
			if (Math.abs(npc[2] - z) >= 4f)
				continue;
			double dx = npc[0] - x, dy = npc[1] - y;
			if (dx * dx + dy * dy < minSq)
				return false;
		}
		return true;
	}

	static boolean spotSpaced(float x, float y, float z, List<float[]> occupied, float minSpacing) {
		double minSq = (double) minSpacing * minSpacing;
		for (float[] o : occupied) {
			if (Math.abs(o[2] - z) >= 5f)
				continue;
			double dx = o[0] - x, dy = o[1] - y;
			if (dx * dx + dy * dy < minSq)
				return false;
		}
		return true;
	}

	static List<PlayerBotNavigation.Point> candidateOffsets(float cx, float cy, float cz, float maxRadius) {
		float cap = Math.max(6f, maxRadius);
		var out = new ArrayList<PlayerBotNavigation.Point>();
		for (float ring : STALL_RINGS) {
			if (ring > cap)
				break;
			for (int step = 0; step < 8; step++) {
				double angle = step * (Math.PI / 4.0);
				out.add(new PlayerBotNavigation.Point(
					cx + (float) (Math.cos(angle) * ring),
					cy + (float) (Math.sin(angle) * ring),
					cz));
			}
		}
		// Include the centroid itself last as a fallback if all ring probes were obstructed.
		out.add(new PlayerBotNavigation.Point(cx, cy, cz));
		return List.copyOf(out);
	}

	/** Clusters own-faction service hubs into town squares; keeps stacked halls separated by Z. */
	static List<Square> clusterHubs(int map, Race race, List<HubPoint> hubs,
		java.util.function.Function<HubPoint, ZoneMatch> zoneLookup) {
		if (hubs == null || hubs.isEmpty())
			return List.of();
		var visited = new boolean[hubs.size()];
		var clusters = new ArrayList<Square>();
		boolean housing = isHousingMap(map);
		double radiusSq = (double) CLUSTER_RADIUS * CLUSTER_RADIUS;
		for (int i = 0; i < hubs.size(); i++) {
			if (visited[i])
				continue;
			var seed = hubs.get(i);
			var group = new ArrayList<HubPoint>();
			var queue = new ArrayDeque<Integer>();
			visited[i] = true;
			queue.add(i);
			while (!queue.isEmpty()) {
				int idx = queue.poll();
				var cur = hubs.get(idx);
				group.add(cur);
				for (int j = 0; j < hubs.size(); j++) {
					if (visited[j])
						continue;
					var other = hubs.get(j);
					if (Math.abs(other.z() - cur.z()) > CLUSTER_Z_BAND)
						continue;
					double dx = other.x() - seed.x(), dy = other.y() - seed.y();
					if (dx * dx + dy * dy <= radiusSq) {
						visited[j] = true;
						queue.add(j);
					}
				}
			}
			float sx = 0, sy = 0, sz = 0;
			int banks = 0;
			for (var h : group) {
				sx += h.x();
				sy += h.y();
				sz += h.z();
				if (h.city())
					banks++;
			}
			float cx = sx / group.size(), cy = sy / group.size(), cz = sz / group.size();
			var bestZone = new ZoneMatch("", 0);
			for (var h : group) {
				var z = zoneLookup.apply(h);
				if (z != null && z.score() > bestZone.score())
					bestZone = z;
			}
			var centerZone = zoneLookup.apply(new HubPoint(cx, cy, cz, banks > 0));
			if (centerZone != null && centerZone.score() > bestZone.score())
				bestZone = centerZone;
			// Exclude lone roadside vendors with no bank and no settlement zone.
			if (housing) {
				if (group.size() < 2 && banks == 0)
					continue;
			} else if (bestZone.score() == 0 && group.size() < 2 && banks == 0) {
				continue;
			}
			int score = bestZone.score() + Math.min(banks, 2) * 3 + Math.min(group.size() - banks, 8);
			String id = map + ":" + race + ":" + Math.round(cx) + ":" + Math.round(cy) + ":" + Math.round(cz);
			clusters.add(new Square(id, map, race, bestZone.name(), cx, cy, cz, score, List.of()));
		}
		// Keep single-hub housing clusters only if no multi-hub cluster exists.
		clusters.sort(Comparator.comparingInt(Square::score).reversed()
			.thenComparing(Square::id));
		return List.copyOf(clusters);
	}

	/** Validates ground, landing, and 4-cardinal slope at (x, y) near refZ. Returns NaN when unsafe. */
	static float flatSafeGround(int map, int instance, float refZ, float x, float y) {
		WorldMapTemplate template = DataManager.WORLD_MAPS_DATA.getTemplate(map);
		if (template == null)
			return Float.NaN;
		var geo = GeoService.getInstance();
		float z = geo.getZ(map, x, y, refZ + 3f, refZ - 4f, instance);
		if (!PlayerBotWorldPlacement.ground(template, x, y, refZ, z))
			return Float.NaN;
		if (!geo.isPlayerBotLanding(map, instance, x, y, z))
			return Float.NaN;
		float[] cardinals = {
			geo.getZ(map, x + SLOPE_PROBE_DIST, y, z + 3f, z - 6f, instance),
			geo.getZ(map, x - SLOPE_PROBE_DIST, y, z + 3f, z - 6f, instance),
			geo.getZ(map, x, y + SLOPE_PROBE_DIST, z + 3f, z - 6f, instance),
			geo.getZ(map, x, y - SLOPE_PROBE_DIST, z + 3f, z - 6f, instance),
		};
		return isFlatSlope(z, cardinals, MAX_SLOPE_RISE) ? z : Float.NaN;
	}

	private static List<float[]> staticNpcPositions(int map, float cx, float cy, float cz, float radius) {
		var result = new ArrayList<float[]>();
		double maxSq = (double) (radius + NPC_CLEARANCE + 2f) * (radius + NPC_CLEARANCE + 2f);
		for (var group : DataManager.SPAWNS_DATA.getSpawnsByWorldId(map)) {
			if (group.isTemporarySpawn())
				continue;
			for (var spawn : group.getSpawnTemplates()) {
				if (spawn.isAerialSpawn() || Math.abs(spawn.getZ() - cz) >= 8f)
					continue;
				double dx = spawn.getX() - cx, dy = spawn.getY() - cy;
				if (dx * dx + dy * dy <= maxSq)
					result.add(new float[] { spawn.getX(), spawn.getY(), spawn.getZ() });
			}
		}
		return result;
	}

	static List<Square> squares(int map, Race race) {
		float maxRadius = Math.clamp(PlayerBotMerchantConfig.SHOP_SQUARE_RADIUS, 10, 45);
		var spawns = DataManager.SPAWNS_DATA;
		var zoneData = DataManager.ZONE_DATA;
		if (spawns != SPAWN_SOURCE || zoneData != ZONE_SOURCE) {
			synchronized (PlayerBotTownSquares.class) {
				if (spawns != SPAWN_SOURCE || zoneData != ZONE_SOURCE) {
					CACHE.clear();
					SPAWN_SOURCE = spawns;
					ZONE_SOURCE = zoneData;
				}
			}
		}
		return CACHE.computeIfAbsent(new CacheKey(map, race, maxRadius), key -> build(key.map(), key.race(), key.maxRadius()));
	}

	private static com.aionemu.gameserver.world.WorldMap worldMapOrNull(int map) {
		try {
			var world = World.getInstance();
			return world == null ? null : world.getWorldMap(map);
		} catch (RuntimeException ignored) {
			return null;
		}
	}

	private static List<Square> build(int map, Race race, float maxRadius) {
		var template = DataManager.WORLD_MAPS_DATA.getTemplate(map);
		if (!PlayerBotWorldPlacement.mapEligible(template, race, Set.of()))
			return List.of();
		var hubs = PlayerBotWorldPlacement.hubs(race, map).stream()
			.map(h -> new HubPoint(h.x(), h.y(), h.z(), h.city())).toList();
		if (hubs.isEmpty())
			return List.of();
		var zones = List.copyOf(DataManager.ZONE_DATA.getZones(map));
		var clusters = clusterHubs(map, race, hubs, p -> bestZone(zones, p.x(), p.y(), p.z()));
		if (clusters.isEmpty())
			return List.of();
		var worldMap = worldMapOrNull(map);
		var built = new ArrayList<Square>();
		for (var c : clusters) {
			var npcs = staticNpcPositions(map, c.x(), c.y(), c.z(), maxRadius);
			var stalls = new ArrayList<PlayerBotNavigation.Point>();
			for (var candidate : candidateOffsets(c.x(), c.y(), c.z(), maxRadius)) {
				float z = flatSafeGround(map, 1, c.z(), candidate.x(), candidate.y());
				if (!Float.isFinite(z))
					continue;
				if (!spotClearOfNpcs(candidate.x(), candidate.y(), z, npcs, NPC_CLEARANCE))
					continue;
				if (worldMap != null && worldMap.getMainWorldMapInstance() != null
					&& worldMap.getMainWorldMapInstance().getRegion(candidate.x(), candidate.y(), z) == null)
					continue;
				stalls.add(new PlayerBotNavigation.Point(candidate.x(), candidate.y(), z));
			}
			if (!stalls.isEmpty())
				built.add(new Square(c.id(), map, race, c.zoneName(), c.x(), c.y(), c.z(), c.score(), stalls));
		}
		if (!built.isEmpty()) {
			var top = built.getFirst();
			LOG.info("Town squares cached for map {} ({}): {} verified squares, top={} score={} stalls={}",
				map, race, built.size(), top.zoneName().isEmpty() ? top.id() : top.zoneName(), top.score(), top.stalls().size());
		}
		return List.copyOf(built);
	}

	private static ZoneMatch bestZone(List<ZoneInfo> zones, float x, float y, float z) {
		var best = new ZoneMatch("", 0);
		for (var zi : zones) {
			var t = zi.getZoneTemplate();
			int s = zoneScore(t.getName(), t.getZoneType());
			if (s > best.score() && zi.getArea().isInside3D(x, y, z))
				best = new ZoneMatch(t.getName(), s);
		}
		return best;
	}

	static boolean hasSquares(int map, Race race) {
		return !squares(map, race).isEmpty();
	}

	record StallChoice(Square square, PlayerBotNavigation.Point spot) {}

	/**
	 * Picks a flat, unoccupied stall concentrated in the highest-scoring central square on this map.
	 * Prefers squares on the merchant's current floor (|dz| <= 40 m) so stacked capital halls stay reachable.
	 */
	static StallChoice pickStall(Player bot, List<float[]> occupied, Set<String> excludedSquares, float minSpacing) {
		var all = squares(bot.getWorldId(), bot.getRace());
		if (all.isEmpty())
			return null;
		// Prefer highest square score first (central square/plaza), then same floor, then distance.
		var ordered = new ArrayList<Square>();
		for (var sq : all)
			if (!excludedSquares.contains(sq.id()))
				ordered.add(sq);
		if (ordered.isEmpty())
			return null;
		ordered.sort(Comparator
			.comparingInt((Square sq) -> Math.abs(sq.z() - bot.getZ()) <= 40f ? 0 : 1)
			.thenComparing(Comparator.comparingInt(Square::score).reversed())
			.thenComparingDouble(sq -> Math.hypot(sq.x() - bot.getX(), sq.y() - bot.getY())));
		for (var sq : ordered) {
			var stalls = new ArrayList<>(sq.stalls());
			// Spread starting slot by bot ID so merchants form a neat ring instead of piling onto stall #0.
			int offset = Math.floorMod(bot.getObjectId(), stalls.size());
			for (int i = 0; i < stalls.size(); i++) {
				var spot = stalls.get((offset + i) % stalls.size());
				if (spotSpaced(spot.x(), spot.y(), spot.z(), occupied, minSpacing))
					return new StallChoice(sq, spot);
			}
		}
		return null;
	}

	/** Picks a random verified flat spot inside a nearby town square for organic town free-roaming. */
	static PlayerBotNavigation.Point pickStrollSpot(Player bot, float maxDistance, RandomGenerator rng) {
		var all = squares(bot.getWorldId(), bot.getRace());
		if (all.isEmpty())
			return null;
		var nearby = new ArrayList<Square>();
		for (var sq : all) {
			if (Math.abs(sq.z() - bot.getZ()) <= 30f && Math.hypot(sq.x() - bot.getX(), sq.y() - bot.getY()) <= maxDistance)
				nearby.add(sq);
		}
		if (nearby.isEmpty())
			return null;
		var sq = nearby.get(rng.nextInt(nearby.size()));
		if (sq.stalls().isEmpty())
			return null;
		return sq.stalls().get(rng.nextInt(sq.stalls().size()));
	}

	private PlayerBotTownSquares() {}
}
