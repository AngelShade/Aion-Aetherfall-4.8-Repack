package com.aionemu.gameserver.services.dynamicevents;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.geoEngine.math.Vector3f;
import com.aionemu.gameserver.model.Race;
import com.aionemu.gameserver.model.TribeClass;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.stats.calc.Stat2;
import com.aionemu.gameserver.model.stats.calc.StatOwner;
import com.aionemu.gameserver.model.stats.calc.functions.StatFunction;
import com.aionemu.gameserver.model.stats.container.StatEnum;
import com.aionemu.gameserver.model.templates.npc.NpcRating;
import com.aionemu.gameserver.model.templates.npc.NpcTemplate;
import com.aionemu.gameserver.services.playerbot.PlayerBotRoadDuty;
import com.aionemu.gameserver.spawnengine.SpawnEngine;
import com.aionemu.gameserver.utils.PositionUtil;
import com.aionemu.gameserver.utils.stats.CalculationType;
import com.aionemu.gameserver.world.geo.GeoService;

/** Native monsters of the event's map: raiders, lieutenants and a leader of one tribe, placed on native ground. */
public final class EventSpawns {

	/** What one event spawns. camp is a native hostile spawn spot near the road; campSpots are native spots around it. */
	public record Pool(List<NpcTemplate> normal, List<NpcTemplate> elite, NpcTemplate boss, DynamicEvent.Spot camp, List<DynamicEvent.Spot> campSpots,
		String enemy) {
	}

	record Candidate(NpcTemplate template, DynamicEvent.Spot spot) {
	}

	/** Level window around the beat: raiders slightly below to slightly above it. */
	static boolean levelFits(int beatLevel, int npcLevel, int below, int above) {
		return npcLevel >= beatLevel - below && npcLevel <= beatLevel + above;
	}

	static int ratingRank(NpcRating rating) {
		return switch (rating) {
			case LEGENDARY -> 4;
			case HERO -> 3;
			case ELITE -> 2;
			default -> 1;
		};
	}

	/** The leader: the strongest rating, then the highest level, then the lowest template id (stable choice). */
	static NpcTemplate leader(List<NpcTemplate> templates) {
		return templates.stream().max(Comparator.<NpcTemplate>comparingInt(t -> ratingRank(t.getRating())).thenComparingInt(NpcTemplate::getLevel)
			.thenComparing(Comparator.comparingInt(NpcTemplate::getTemplateId).reversed())).orElse(null);
	}

	/** Builds the pool from native spawn data; null when the map has no fitting monsters near the road. Runs off the actor tick. */
	static Pool pool(DynamicEvent.Anchor anchor) {
		return pool(anchor, Set.of());
	}

	/** Builds the pool, preferring native monsters of the chain's requested races when present near the road. */
	static Pool pool(DynamicEvent.Anchor anchor, Set<Race> preferredRaces) {
		var tribe = anchor.race() == Race.ELYOS ? TribeClass.PC : TribeClass.PC_DARK;
		var near = new ArrayList<Candidate>();
		var start = anchor.start();
		for (var group : DataManager.SPAWNS_DATA.getSpawnsByWorldId(anchor.map())) {
			NpcTemplate n = DataManager.NPC_DATA.getNpcTemplate(group.getNpcId());
			if (n == null || group.isTemporarySpawn() || group.getHandlerType() != null || n.getRating() == NpcRating.JUNK
				|| !DataManager.TRIBE_RELATIONS_DATA.isHostileRelation(n.getTribe(), tribe) && !DataManager.TRIBE_RELATIONS_DATA.isAggressiveRelation(n.getTribe(), tribe))
				continue;
			for (var spawn : group.getSpawnTemplates()) {
				if (spawn.isAerialSpawn())
					continue;
				double d = start.distance(spawn.getX(), spawn.getY(), spawn.getZ());
				if (d <= 400)
					near.add(new Candidate(n, new DynamicEvent.Spot(spawn.getX(), spawn.getY(), spawn.getZ())));
			}
		}
		if (preferredRaces != null && !preferredRaces.isEmpty()) {
			var preferred = near.stream().filter(c -> preferredRaces.contains(c.template().getRace())).toList();
			Pool themed = buildPool(anchor, tribe, preferred, near);
			if (themed != null)
				return themed;
		}
		return buildPool(anchor, tribe, near, near);
	}

	private static Pool buildPool(DynamicEvent.Anchor anchor, TribeClass tribe, List<Candidate> scoped, List<Candidate> fallbackNear) {
		if (scoped.isEmpty())
			return null;
		var start = anchor.start();
		var byDistance = Comparator.<Candidate>comparingDouble(c -> start.distance(c.spot().x(), c.spot().y(), c.spot().z()));
		var innerRing = scoped.stream().filter(c -> ring(start, c.spot())).toList();
		var inRing = innerRing.isEmpty() ? scoped.stream().filter(c -> outerRing(start, c.spot())).toList() : innerRing;
		// Prefer flat, walkable open-field spots outside settlement polygons first (nearest gentle-elevation elite/hostile),
		// falling back only if none exist so events avoid sheer cliff rims whenever flat road-adjacent ground exists.
		Candidate camp = inRing.stream().filter(c -> fieldSpot(anchor.map(), c.spot()) && groundReady(anchor.map(), anchor.instance(), c.spot())
				&& Math.abs(c.spot().z() - start.z()) <= 15 && ratingRank(c.template().getRating()) >= 2).min(byDistance)
			.or(() -> inRing.stream().filter(c -> fieldSpot(anchor.map(), c.spot()) && groundReady(anchor.map(), anchor.instance(), c.spot())
				&& Math.abs(c.spot().z() - start.z()) <= 15).min(byDistance))
			.or(() -> inRing.stream().filter(c -> fieldSpot(anchor.map(), c.spot()) && groundReady(anchor.map(), anchor.instance(), c.spot())
				&& ratingRank(c.template().getRating()) >= 2).min(byDistance))
			.or(() -> inRing.stream().filter(c -> fieldSpot(anchor.map(), c.spot()) && groundReady(anchor.map(), anchor.instance(), c.spot())).min(byDistance))
			.or(() -> inRing.stream().filter(c -> fieldSpot(anchor.map(), c.spot()) && ratingRank(c.template().getRating()) >= 2).min(byDistance))
			.or(() -> inRing.stream().filter(c -> fieldSpot(anchor.map(), c.spot())).min(byDistance))
			.or(() -> inRing.stream().filter(c -> ratingRank(c.template().getRating()) >= 2).min(byDistance))
			.or(() -> inRing.stream().min(byDistance))
			.orElse(null);
		if (camp == null)
			return null;
		TribeClass enemyTribe = camp.template().getTribe();
		var tribal = scoped.stream().filter(c -> c.template().getTribe() == enemyTribe).toList();
		var source = tribal.stream().anyMatch(c -> c.template().getRating() == NpcRating.NORMAL && levelFits(anchor.level(), c.template().getLevel(), 3, 2)) ? tribal : scoped;
		var normal = distinct(source, NpcRating.NORMAL, anchor.level(), 3, 2);
		if (normal.isEmpty())
			normal = distinct(source, NpcRating.NORMAL, anchor.level(), 5, 4);
		if (normal.isEmpty())
			normal = distinct(scoped, NpcRating.NORMAL, anchor.level(), 5, 4);
		if (normal.isEmpty())
			return null;
		var elite = distinct(source, NpcRating.ELITE, anchor.level(), 3, 3);
		if (elite.isEmpty())
			elite = distinct(scoped, NpcRating.ELITE, anchor.level(), 4, 4);
		if (elite.isEmpty())
			elite = distinct(fallbackNear, NpcRating.ELITE, anchor.level(), 4, 4);
		if (elite.isEmpty())
			elite = normal;
		// The leader: a Hero or Legendary of the camp's tribe on this map near the level band, then one of any hostile tribe
		// there, else the strongest lieutenant (which the engine then raises to boss strength).
		var tribeLeaders = new ArrayList<NpcTemplate>();
		var anyLeaders = new ArrayList<NpcTemplate>();
		for (var group : DataManager.SPAWNS_DATA.getSpawnsByWorldId(anchor.map())) {
			NpcTemplate n = DataManager.NPC_DATA.getNpcTemplate(group.getNpcId());
			if (n == null || ratingRank(n.getRating()) < 3 || !levelFits(anchor.level(), n.getLevel(), 2, 5) || group.getHandlerType() != null || group.isTemporarySpawn()
				|| !DataManager.TRIBE_RELATIONS_DATA.isHostileRelation(n.getTribe(), tribe) && !DataManager.TRIBE_RELATIONS_DATA.isAggressiveRelation(n.getTribe(), tribe))
				continue;
			(n.getTribe() == enemyTribe ? tribeLeaders : anyLeaders).add(n);
		}
		NpcTemplate boss = !tribeLeaders.isEmpty() ? leader(tribeLeaders) : !anyLeaders.isEmpty() ? leader(anyLeaders) : leader(elite);
		var campSpots = scoped.stream().map(Candidate::spot).filter(s -> camp.spot().distance(s.x(), s.y(), s.z()) <= 40).distinct().limit(24).toList();
		return new Pool(normal, elite, boss, camp.spot(), campSpots.isEmpty() ? List.of(camp.spot()) : campSpots, normal.getFirst().getName());
	}

	private static boolean fieldSpot(int map, DynamicEvent.Spot spot) {
		return DataManager.ZONE_DATA == null || PlayerBotRoadDuty.isField(map, spot.x(), spot.y(), spot.z());
	}

	private static boolean groundReady(int map, int instance, DynamicEvent.Spot spot) {
		var geo = GeoService.getInstance();
		float floor = geo.playerBotStaticFloor(map, instance, spot.x(), spot.y(), spot.z() + 4f, spot.z() - 4f);
		if (Float.isNaN(floor))
			return true; // geo map not loaded (or no static floor probe): do not reject candidate
		return geo.isPlayerBotLanding(map, instance, spot.x(), spot.y(), floor);
	}

	/** Pure check: candidate walked smoothly from origin without hitting a cliff/wall or dropping onto another ledge. */
	static boolean walkableCandidate(DynamicEvent.Spot origin, float candX, float candY, float walkX, float walkY, float walkZ,
			float maxDropZ, float maxShortfall) {
		if (origin == null || Float.isNaN(walkX) || Float.isNaN(walkY) || Float.isNaN(walkZ))
			return false;
		if (Math.hypot(walkX - candX, walkY - candY) > maxShortfall)
			return false;
		return Math.abs(walkZ - origin.z()) <= maxDropZ;
	}

	/** Pure check: candidate maintains readable horizontal spacing from already-placed event objects. */
	static boolean separated(float x, float y, List<DynamicEvent.Spot> existing, double minSpacing) {
		if (existing == null || existing.isEmpty() || minSpacing <= 0)
			return true;
		double minSq = minSpacing * minSpacing;
		for (var s : existing) {
			double dx = x - s.x(), dy = y - s.y();
			if (dx * dx + dy * dy < minSq)
				return false;
		}
		return true;
	}

	private static DynamicEvent.Spot groundOrigin(DynamicEvent.Anchor anchor, DynamicEvent.Spot near) {
		var geo = GeoService.getInstance();
		float floor = geo.playerBotStaticFloor(anchor.map(), anchor.instance(), near.x(), near.y(), near.z() + 4f, near.z() - 4f);
		if (!Float.isNaN(floor))
			return new DynamicEvent.Spot(near.x(), near.y(), floor);
		return near;
	}

	private static Vector3f probeWalkable(DynamicEvent.Anchor anchor, DynamicEvent.Spot origin, float cx, float cy,
			float maxDropZ, float maxShortfall, boolean requireClearRay) {
		var geo = GeoService.getInstance();
		int map = anchor.map(), instance = anchor.instance();
		Vector3f walk = geo.findGroundMovementCollision(map, instance, origin.x(), origin.y(), origin.z(), cx, cy);
		if (walk == null || !walkableCandidate(origin, cx, cy, walk.x, walk.y, walk.z, maxDropZ, maxShortfall))
			return null;
		if (!geo.isPlayerBotLanding(map, instance, walk.x, walk.y, walk.z))
			return null;
		if (requireClearRay && !geo.playerBotClearBodyRay(map, instance, new Vector3f(origin.x(), origin.y(), origin.z()), walk))
			return null;
		return walk;
	}

	private static boolean ring(DynamicEvent.Spot start, DynamicEvent.Spot spot) {
		double d = start.distance(spot.x(), spot.y(), spot.z());
		return d >= 30 && d <= 100 && Math.abs(spot.z() - start.z()) <= 25;
	}

	private static boolean outerRing(DynamicEvent.Spot start, DynamicEvent.Spot spot) {
		double d = start.distance(spot.x(), spot.y(), spot.z());
		return d >= 30 && d <= 220 && Math.abs(spot.z() - start.z()) <= 45;
	}

	private static List<NpcTemplate> distinct(List<Candidate> from, NpcRating rating, int level, int below, int above) {
		var seen = new LinkedHashMap<Integer, NpcTemplate>();
		for (var c : from)
			if (c.template().getRating() == rating && levelFits(level, c.template().getLevel(), below, above))
				seen.putIfAbsent(c.template().getTemplateId(), c.template());
		return List.copyOf(seen.values());
	}

	/** Spawns one native monster facing the target, preferring walkable flat ground near the spot; null when there is no ground. */
	static Npc spawn(DynamicEvent.Anchor anchor, NpcTemplate template, DynamicEvent.Spot near, float spread, Creature target) {
		var random = ThreadLocalRandom.current();
		var geo = GeoService.getInstance();
		DynamicEvent.Spot origin = groundOrigin(anchor, near);
		boolean hasGeo = !Float.isNaN(geo.playerBotStaticFloor(anchor.map(), anchor.instance(), origin.x(), origin.y(), origin.z() + 4f, origin.z() - 4f));
		for (int attempt = 0; attempt < 6; attempt++) {
			double angle = random.nextDouble(Math.PI * 2), radius = spread <= 0 ? 0 : random.nextDouble(spread * 0.35, spread);
			float x = (float) (origin.x() + Math.cos(angle) * radius), y = (float) (origin.y() + Math.sin(angle) * radius);
			float z;
			if (spread <= 0) {
				z = origin.z();
			} else if (hasGeo && attempt < 4) {
				Vector3f walk = probeWalkable(anchor, origin, x, y, 3.0f, 1.2f, false);
				if (walk == null)
					continue;
				x = walk.x;
				y = walk.y;
				z = walk.z;
			} else {
				z = geo.getZ(anchor.map(), x, y, origin.z() + 3, origin.z() - 3, anchor.instance());
				if (Float.isNaN(z))
					continue;
			}
			byte heading = target == null ? 0 : PositionUtil.getHeadingTowards(x, y, target.getX(), target.getY());
			var spawned = SpawnEngine.spawnObject(SpawnEngine.newSingleTimeSpawn(anchor.map(), template.getTemplateId(), x, y, z, heading), anchor.instance());
			if (spawned instanceof Npc npc) {
				if (target != null && !target.isDead())
					npc.getAggroList().addHate(target, 100);
				return npc;
			}
		}
		return null;
	}

	/** A leader below Hero is raised to boss strength: health and damage multipliers by native rating. */
	static float leaderHealth(NpcRating rating) {
		return switch (rating) {
			case NORMAL, JUNK -> 6f;
			case ELITE -> 3f;
			default -> 1f;
		};
	}

	static float leaderDamage(NpcRating rating) {
		return switch (rating) {
			case NORMAL, JUNK -> 1.5f;
			case ELITE -> 1.25f;
			default -> 1f;
		};
	}

	/** A lieutenant drawn from normal monsters (maps without fitting Elites) is made tougher than its raiders. */
	static float lieutenantHealth(NpcRating rating) {
		return rating == NpcRating.NORMAL || rating == NpcRating.JUNK ? 2.5f : 1f;
	}

	static float lieutenantDamage(NpcRating rating) {
		return rating == NpcRating.NORMAL || rating == NpcRating.JUNK ? 1.25f : 1f;
	}

	/** Boss health from standalone event scaling (tracked event/meta bosses are exempt from WorldMobScaler). */
	static float bossHealth(double participants, int perParticipantPercent, int maxPercent) {
		float multiplier = (float) (1 + Math.max(0, participants - 1) * perParticipantPercent / 100d);
		return Math.clamp(multiplier, 1f, Math.max(100, maxPercent) / 100f);
	}

	/**
	 * Zone meta World Boss HP multiplier: native LEGENDARY/HERO raid templates stay at 1.0x for small groups and scale
	 * gently above it; lower-rated zone bosses scale up using leader multipliers so they feel like World Bosses.
	 */
	static float metaBossHealth(NpcRating rating, double participants, int perParticipantPercent, int maxPercent) {
		int cap = Math.max(100, maxPercent);
		if (rating == NpcRating.LEGENDARY)
			return Math.clamp((float) (1 + Math.max(0, participants - 6) * (perParticipantPercent / 2d) / 100d), 1f, cap / 100f);
		if (rating == NpcRating.HERO)
			return Math.clamp((float) (1 + Math.max(0, participants - 3) * (perParticipantPercent * 0.75d) / 100d), 1f, cap / 100f);
		return leaderHealth(rating) * bossHealth(participants, perParticipantPercent, cap);
	}

	/** Fixed-landmark pool for a Zone Meta World Boss: native boss template plus nearby native hostile adds for phase shields. */
	static Pool metaBossPool(EventMeta meta) {
		if (meta == null)
			return null;
		NpcTemplate boss = DataManager.NPC_DATA.getNpcTemplate(meta.bossNpcId);
		if (boss == null)
			return null;
		Race faction = meta.faction();
		var tribe = faction == Race.ELYOS ? TribeClass.PC : TribeClass.PC_DARK;
		var spot = meta.spot();
		var nearNormal = new LinkedHashMap<Integer, NpcTemplate>();
		var nearElite = new LinkedHashMap<Integer, NpcTemplate>();
		var mapNormal = new LinkedHashMap<Integer, NpcTemplate>();
		var mapElite = new LinkedHashMap<Integer, NpcTemplate>();
		for (var group : DataManager.SPAWNS_DATA.getSpawnsByWorldId(meta.map)) {
			NpcTemplate n = DataManager.NPC_DATA.getNpcTemplate(group.getNpcId());
			if (n == null || n.getTemplateId() == meta.bossNpcId || group.isTemporarySpawn() || group.getHandlerType() != null
				|| n.getRating() == NpcRating.JUNK || n.getRating() == NpcRating.LEGENDARY || n.getRating() == NpcRating.HERO
				|| !levelFits(meta.bossLevel, n.getLevel(), 12, 4)
				|| !DataManager.TRIBE_RELATIONS_DATA.isHostileRelation(n.getTribe(), tribe) && !DataManager.TRIBE_RELATIONS_DATA.isAggressiveRelation(n.getTribe(), tribe))
				continue;
			boolean close = false;
			for (var spawn : group.getSpawnTemplates())
				if (!spawn.isAerialSpawn() && spot.distance(spawn.getX(), spawn.getY(), spawn.getZ()) <= 600) {
					close = true;
					break;
				}
			if (n.getRating() == NpcRating.ELITE) {
				mapElite.putIfAbsent(n.getTemplateId(), n);
				if (close)
					nearElite.putIfAbsent(n.getTemplateId(), n);
			} else {
				mapNormal.putIfAbsent(n.getTemplateId(), n);
				if (close)
					nearNormal.putIfAbsent(n.getTemplateId(), n);
			}
		}
		var normal = !nearNormal.isEmpty() ? List.copyOf(nearNormal.values())
			: !mapNormal.isEmpty() ? List.copyOf(mapNormal.values())
				: !nearElite.isEmpty() ? List.copyOf(nearElite.values())
					: !mapElite.isEmpty() ? List.copyOf(mapElite.values()) : List.of(boss);
		var elite = !nearElite.isEmpty() ? List.copyOf(nearElite.values())
			: !mapElite.isEmpty() ? List.copyOf(mapElite.values()) : normal;
		return new Pool(normal, elite, boss, spot, List.of(spot), normal.getFirst().getName());
	}

	/** Event strength on one monster. health can change while it fights (live scaling); the stat functions read it on each calculation. */
	static final class Scaling implements StatOwner {
		volatile float health;
		final float damage;

		Scaling(float health, float damage) {
			this.health = health;
			this.damage = damage;
		}
	}

	static Scaling scale(Npc npc, float health, float damage) {
		var scaling = new Scaling(Math.max(0.1f, health), Math.max(0.1f, damage));
		npc.getGameStats().addEffect(scaling, List.of(new BossHealth(scaling), new BossDamage(scaling)));
		npc.getLifeStats().synchronizeWithMaxStats();
		return scaling;
	}

	/** Live scaling, as WorldMobScaler updates a fighting actor: the health fraction is kept and nearby clients see the new bar. */
	static boolean rescale(Npc npc, Scaling scaling, float health) {
		float next = Math.max(0.1f, health);
		if (scaling == null || Math.abs(next - scaling.health) <= scaling.health * 0.05f)
			return false;
		scaling.health = next;
		npc.getLifeStats().onStatsChange(null);
		npc.getKnownList().forEachPlayer(p -> {
			if (!p.isPlayerBot() && p.getKnownList().sees(npc))
				com.aionemu.gameserver.utils.PacketSendUtility.sendPacket(p, new com.aionemu.gameserver.network.aion.serverpackets.SM_NPC_STATUS_UPDATE(npc));
		});
		return true;
	}

	/** Removes temporary event stat scaling from an adopted native World Boss when its meta ends without killing it. */
	static void unscale(Npc npc, Scaling scaling) {
		if (npc == null || scaling == null)
			return;
		npc.getGameStats().endEffect(scaling);
		npc.getLifeStats().onStatsChange(null);
		npc.getKnownList().forEachPlayer(p -> {
			if (!p.isPlayerBot() && p.getKnownList().sees(npc))
				com.aionemu.gameserver.utils.PacketSendUtility.sendPacket(p, new com.aionemu.gameserver.network.aion.serverpackets.SM_NPC_STATUS_UPDATE(npc));
		});
	}

	/** Finds an already-live native World Boss or camp leader at its spot so events adopt it instead of stacking a duplicate. */
	static Npc findExistingBoss(DynamicEvent.Anchor anchor, int templateId, DynamicEvent.Spot camp, java.util.function.Predicate<Npc> alreadyTracked) {
		return findExistingBoss(anchor, templateId, camp, 120, alreadyTracked);
	}

	static Npc findExistingBoss(DynamicEvent.Anchor anchor, int templateId, DynamicEvent.Spot camp, double maxDistance,
		java.util.function.Predicate<Npc> alreadyTracked) {
		if (anchor == null || camp == null || templateId <= 0)
			return null;
		var worldMap = com.aionemu.gameserver.world.World.getInstance().getWorldMap(anchor.map());
		var instance = worldMap == null ? null : worldMap.getWorldMapInstance(anchor.instance());
		if (instance == null)
			return null;
		Npc best = null;
		double bestDist = Math.max(10, maxDistance);
		for (Npc npc : instance.getNpcs(templateId)) {
			if (npc == null || !npc.isSpawned() || npc.isDead() || alreadyTracked != null && alreadyTracked.test(npc))
				continue;
			double d = camp.distance(npc.getX(), npc.getY(), npc.getZ());
			if (d <= bestDist) {
				bestDist = d;
				best = npc;
			}
		}
		return best;
	}

	/** Chance that an arriving raider is an Elite: none below the threshold, then 10% per participant from it, at most half. */
	static double eliteChance(double participants, int from) {
		return participants < Math.max(1, from) ? 0 : Math.min(0.5, (Math.floor(participants) - from + 1) * 0.1);
	}

	/** Phase 2 custom NPC templates (npc_templates.xml & client-mods/dynamic-events-loot/catalog.json).
	 *  IDs stay inside Game.dll's accepted NPC ranges (150000..299999 or 600000..899999) so the client never drops them. */
	public static final int EVENT_CHEST_NPC = 839181;
	public static final int WARDEN_QUARTERMASTER_ELYOS = 839182;
	public static final int WARDEN_QUARTERMASTER_ASMODIAN = 839183;

	/** Exact Game.dll client_npcs XML parser whitelist (Game.dll+0xa13ff6..0xa14029). */
	static boolean clientValidNpcId(int npcId) {
		return (npcId >= 150000 && npcId <= 299999) || (npcId >= 600000 && npcId <= 899999);
	}

	/** Phase 3 verified native templates present in both server npc_templates.xml and client Npcs.pak. */
	public static final int DESTROY_CRATE = 236671, DESTROY_TOTEM = 731463, DESTROY_ALTAR = 701683, DESTROY_PORTAL = 700208, DESTROY_CRYSTAL = 700863;
	public static final int DEFEND_SUPPLY_ELYOS = 233510, DEFEND_SUPPLY_ASMODIAN = 233530, DEFEND_WARD_ELYOS = 252336, DEFEND_WARD_ASMODIAN = 252337;
	public static final int RESCUE_CAPTIVE_MALE = 801766, RESCUE_CAPTIVE_FEMALE = 801767;
	public static final int COLLECT_SUPPLIES = 700944, COLLECT_RATIONS = 701151, COLLECT_CRYSTALS = 701859, COLLECT_RELICS = 700856, COLLECT_CURSED = 701174, COLLECT_SCROLLS = 730547;

	private static final Set<String> DESTROY_OBJECTS = Set.of("", "crate", "totem", "altar", "portal", "crystal");
	private static final Set<String> DEFEND_OBJECTS = Set.of("", "supply", "ward", "warden");
	private static final Set<String> RESCUE_OBJECTS = Set.of("", "captive");
	private static final Set<String> COLLECT_OBJECTS = Set.of("", "supplies", "rations", "crystals", "relics", "cursed", "scrolls");

	static boolean validObject(EventChain.Type type, String object) {
		String key = object == null ? "" : object;
		return switch (type) {
			case DESTROY -> DESTROY_OBJECTS.contains(key);
			case DEFEND -> DEFEND_OBJECTS.contains(key);
			case RESCUE -> RESCUE_OBJECTS.contains(key);
			case COLLECT -> COLLECT_OBJECTS.contains(key);
			case KILL, ESCORT, BOSS, CAPTURE -> key.isEmpty();
		};
	}

	static int destroyTemplateId(String object) {
		return switch (object == null ? "" : object) {
			case "totem" -> DESTROY_TOTEM;
			case "altar" -> DESTROY_ALTAR;
			case "portal" -> DESTROY_PORTAL;
			case "crystal" -> DESTROY_CRYSTAL;
			default -> DESTROY_CRATE;
		};
	}

	static int defendTemplateId(String object, Race race) {
		return switch (object == null ? "" : object) {
			case "warden" -> 0;
			case "ward" -> race == Race.ELYOS ? DEFEND_WARD_ELYOS : DEFEND_WARD_ASMODIAN;
			default -> race == Race.ELYOS ? DEFEND_SUPPLY_ELYOS : DEFEND_SUPPLY_ASMODIAN;
		};
	}

	static int rescueTemplateId(int index) {
		return (index & 1) == 0 ? RESCUE_CAPTIVE_MALE : RESCUE_CAPTIVE_FEMALE;
	}

	static int collectTemplateId(String object) {
		return switch (object == null ? "" : object) {
			case "rations" -> COLLECT_RATIONS;
			case "crystals" -> COLLECT_CRYSTALS;
			case "relics" -> COLLECT_RELICS;
			case "cursed" -> COLLECT_CURSED;
			case "scrolls" -> COLLECT_SCROLLS;
			default -> COLLECT_SUPPLIES;
		};
	}

	static List<Integer> allPhase3TemplateIds() {
		return List.of(DESTROY_CRATE, DESTROY_TOTEM, DESTROY_ALTAR, DESTROY_PORTAL, DESTROY_CRYSTAL,
			DEFEND_SUPPLY_ELYOS, DEFEND_SUPPLY_ASMODIAN, DEFEND_WARD_ELYOS, DEFEND_WARD_ASMODIAN,
			RESCUE_CAPTIVE_MALE, RESCUE_CAPTIVE_FEMALE,
			COLLECT_SUPPLIES, COLLECT_RATIONS, COLLECT_CRYSTALS, COLLECT_RELICS, COLLECT_CURSED, COLLECT_SCROLLS);
	}

	static int referenceHp(Pool pool, int beatLevel) {
		if (pool != null && !pool.normal().isEmpty()) {
			long sum = 0;
			int count = 0;
			for (NpcTemplate t : pool.normal()) {
				int hp = t.getStatsTemplate().getMaxHp();
				if (hp > 0) {
					sum += hp;
					count++;
				}
			}
			if (count > 0)
				return (int) Math.max(200, sum / count);
		}
		return Math.max(500, beatLevel * 300);
	}

	static float hpMultiplier(int baseMaxHp, int desiredHp) {
		return Math.max(1f, (float) desiredHp / Math.max(1, baseMaxHp));
	}

	/** Spawns one native non-monster object or captive template near the spot on verified walkable, visible ground. */
	static Npc spawnObject(DynamicEvent.Anchor anchor, int templateId, DynamicEvent.Spot near, float spread) {
		return spawnObject(anchor, templateId, near, spread, List.of());
	}

	/**
	 * Spawns a DESTROY/COLLECT/RESCUE/DEFEND ground objective strictly on walkable, flat, unobstructed terrain around near,
	 * spacing away from existing objectives and never dropping objects down cliffs or behind boulders.
	 */
	static Npc spawnObject(DynamicEvent.Anchor anchor, int templateId, DynamicEvent.Spot near, float spread, List<DynamicEvent.Spot> existing) {
		NpcTemplate template = DataManager.NPC_DATA.getNpcTemplate(templateId);
		if (template == null || anchor == null || near == null)
			return null;
		var geo = GeoService.getInstance();
		DynamicEvent.Spot origin = groundOrigin(anchor, near);
		boolean hasGeo = !Float.isNaN(geo.playerBotStaticFloor(anchor.map(), anchor.instance(), origin.x(), origin.y(), origin.z() + 4f, origin.z() - 4f));
		if (!hasGeo)
			return spawn(anchor, template, origin, Math.min(spread, 7.5f), null);

		float maxR = Math.clamp(spread, 2.5f, 8.0f);
		var random = ThreadLocalRandom.current();
		double phase = random.nextDouble(Math.PI * 2);

		// Pass 1: structured 16-angle outer ring (3.0..maxR), walkable + flat + clear line of sight + spaced >= 2.4m.
		Npc placed = tryGroundObjectRing(anchor, template, origin, phase, 16, Math.min(3.0f, maxR * 0.5f), maxR, 2.4, existing, true);
		if (placed != null)
			return placed;
		// Pass 2: tighter 12-angle inner ring (1.8..min(4.2, maxR)), spaced >= 1.6m.
		placed = tryGroundObjectRing(anchor, template, origin, phase + Math.PI / 12, 12, 1.8f, Math.min(4.2f, maxR), 1.6, existing, true);
		if (placed != null)
			return placed;
		// Pass 3: walk along flat ground back toward anchor.start() (handles narrow cliff roads cleanly).
		if (anchor.start() != null) {
			double dx = anchor.start().x() - origin.x(), dy = anchor.start().y() - origin.y();
			double dist = Math.hypot(dx, dy);
			if (dist > 1.0) {
				for (float step : new float[] { 2.2f, 4.0f, 5.8f }) {
					float cx = (float) (origin.x() + dx / dist * step), cy = (float) (origin.y() + dy / dist * step);
					Vector3f walk = probeWalkable(anchor, origin, cx, cy, 2.2f, 1.0f, true);
					if (walk != null && separated(walk.x, walk.y, existing, 1.4)) {
						var spawned = SpawnEngine.spawnObject(SpawnEngine.newSingleTimeSpawn(anchor.map(), templateId, walk.x, walk.y, walk.z, (byte) 0),
							anchor.instance());
						if (spawned instanceof Npc npc)
							return npc;
					}
				}
			}
		}
		// Pass 4: guaranteed grounded fallback at origin itself (never drops off a cliff or fails an objective stage).
		var fallback = SpawnEngine.spawnObject(SpawnEngine.newSingleTimeSpawn(anchor.map(), templateId, origin.x(), origin.y(), origin.z(), (byte) 0),
			anchor.instance());
		return fallback instanceof Npc npc ? npc : null;
	}

	private static Npc tryGroundObjectRing(DynamicEvent.Anchor anchor, NpcTemplate template, DynamicEvent.Spot origin, double phase,
			int spokes, float minR, float maxR, double minSpacing, List<DynamicEvent.Spot> existing, boolean clearRay) {
		var random = ThreadLocalRandom.current();
		float hi = Math.max(minR + 0.25f, maxR);
		for (int i = 0; i < spokes; i++) {
			double angle = phase + (Math.PI * 2.0 * i) / spokes + random.nextDouble(-0.12, 0.12);
			double radius = random.nextDouble(minR, hi);
			float cx = (float) (origin.x() + Math.cos(angle) * radius);
			float cy = (float) (origin.y() + Math.sin(angle) * radius);
			Vector3f walk = probeWalkable(anchor, origin, cx, cy, 2.2f, 1.0f, clearRay);
			if (walk == null || !separated(walk.x, walk.y, existing, minSpacing))
				continue;
			byte heading = PositionUtil.getHeadingTowards(walk.x, walk.y, origin.x(), origin.y());
			var spawned = SpawnEngine.spawnObject(SpawnEngine.newSingleTimeSpawn(anchor.map(), template.getTemplateId(), walk.x, walk.y, walk.z, heading),
				anchor.instance());
			if (spawned instanceof Npc npc)
				return npc;
		}
		return null;
	}

	/** Spawns the World Event Chest beside the defeated leader's spot; falls back to the exact spot if needed. */
	static Npc chest(DynamicEvent.Anchor anchor, DynamicEvent.Spot at) {
		NpcTemplate template = DataManager.NPC_DATA.getNpcTemplate(EVENT_CHEST_NPC);
		if (template == null)
			return null;
		Npc chest = spawn(anchor, template, at, 2.0f, null);
		return chest != null ? chest : spawn(anchor, template, at, 0, null);
	}

	/** Verified native interactable beacon (701859, craft_ui_always + action cursor) spawned beside a downed Event Warden. */
	public static final int WARDEN_REVIVE_BEACON = COLLECT_CRYSTALS;

	static Npc spawnWardenReviveBeacon(DynamicEvent.Anchor anchor, DynamicEvent.Spot at) {
		if (anchor == null || at == null || DataManager.NPC_DATA.getNpcTemplate(WARDEN_REVIVE_BEACON) == null)
			return null;
		float z = GeoService.getInstance().getZ(anchor.map(), at.x() + 1.0f, at.y() + 0.5f, at.z() + 4, at.z() - 6, anchor.instance());
		float x = Float.isNaN(z) ? at.x() : at.x() + 1.0f;
		float y = Float.isNaN(z) ? at.y() : at.y() + 0.5f;
		float finalZ = Float.isNaN(z) ? at.z() : z;
		var spawned = SpawnEngine.spawnObject(
			SpawnEngine.newSingleTimeSpawn(anchor.map(), WARDEN_REVIVE_BEACON, x, y, finalZ, (byte) 0, null, "event_warden_revive"),
			anchor.instance());
		return spawned instanceof Npc npc ? npc : null;
	}

	/** The faction's Warden Quartermaster NPC template (item-cost vendor for Warden's Marks), or null when not loaded. */
	static NpcTemplate quartermasterTemplate(Race race) {
		return DataManager.NPC_DATA.getNpcTemplate(race == Race.ELYOS ? WARDEN_QUARTERMASTER_ELYOS : WARDEN_QUARTERMASTER_ASMODIAN);
	}

	/**
	 * After a won chain a Warden Quartermaster comes out to the defenders (as Guild Wars 2 NPCs open temporary karma shops),
	 * selling supplies, Raider's Satchels and cosmetics for Warden's Marks. Falls back to the nearest native merchant if needed.
	 */
	static Npc merchant(DynamicEvent.Anchor anchor, DynamicEvent.Spot at) {
		NpcTemplate best = quartermasterTemplate(anchor.race());
		if (best == null)
			best = merchantTemplate(anchor, at);
		if (best == null)
			return null;
		Npc merchant = spawn(anchor, best, at, 3, null);
		return merchant != null ? merchant : spawn(anchor, best, at, 0, null);
	}

	/** The merchant the stall would bring: native data only, no spawn. */
	static NpcTemplate merchantTemplate(DynamicEvent.Anchor anchor, DynamicEvent.Spot at) {
		NpcTemplate best = null;
		double bestDistance = Double.MAX_VALUE;
		var friendly = anchor.race() == Race.ELYOS ? Race.ELYOS : Race.ASMODIANS;
		for (var group : DataManager.SPAWNS_DATA.getSpawnsByWorldId(anchor.map())) {
			NpcTemplate n = DataManager.NPC_DATA.getNpcTemplate(group.getNpcId());
			if (n == null || group.isTemporarySpawn() || group.getHandlerType() != null || n.getRace() != friendly && n.getRace() != Race.PC_ALL
				|| DataManager.TRADE_LIST_DATA.getTradeListTemplate(n.getTemplateId()) == null)
				continue;
			for (var spawn : group.getSpawnTemplates()) {
				double d = at.distance(spawn.getX(), spawn.getY(), spawn.getZ());
				if (!spawn.isAerialSpawn() && d < bestDistance) {
					bestDistance = d;
					best = n;
				}
			}
		}
		return best;
	}

	private static final class BossHealth extends StatFunction {
		private final Scaling scaling;

		BossHealth(Scaling scaling) {
			this.scaling = scaling;
			stat = StatEnum.MAXHP;
		}

		@Override
		public void apply(Stat2 stat, Set<CalculationType> calculationTypes) {
			float multiplier = scaling.health;
			stat.setBaseRate(stat.getBaseRate() * multiplier);
			stat.setBonusRate(stat.getBonusRate() * multiplier);
			stat.setFixedBonusRate(stat.getFixedBonusRate() * multiplier);
		}

		@Override
		public int getPriority() {
			return 121;
		}
	}

	private static final class BossDamage extends StatFunction {
		private final Scaling scaling;

		BossDamage(Scaling scaling) {
			this.scaling = scaling;
			stat = StatEnum.PVE_ATTACK_RATIO;
		}

		@Override
		public void apply(Stat2 stat, Set<CalculationType> calculationTypes) {
			// Native ratio is per mille, as in WorldMobScaler; defences and other bonuses stay native.
			stat.addToBonus((scaling.damage - 1f) * 1000f);
		}

		@Override
		public int getPriority() {
			return 121;
		}
	}

	private EventSpawns() {
	}
}
