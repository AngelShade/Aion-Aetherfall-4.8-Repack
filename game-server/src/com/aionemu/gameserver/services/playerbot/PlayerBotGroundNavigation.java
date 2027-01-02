package com.aionemu.gameserver.services.playerbot;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.geoEngine.bounding.BoundingBox;
import com.aionemu.gameserver.geoEngine.collision.*;
import com.aionemu.gameserver.geoEngine.math.*;
import com.aionemu.gameserver.geoEngine.models.GeoMap;
import com.aionemu.gameserver.geoEngine.scene.*;
import com.aionemu.gameserver.geoEngine.scene.DespawnableNode.DespawnableType;
import com.aionemu.gameserver.model.geometry.Area;
import com.aionemu.gameserver.world.WorldMapType;

/** Bot-only ground probes. Door state is read on every probe, never inferred from combat or a map ID. */
public final class PlayerBotGroundNavigation {
	private record DoorPair(DespawnableNode closed, DespawnableNode opened) {}
	private static final Map<GeoMap, Map<Geometry, DoorPair>> DOORS = new ConcurrentHashMap<>();
	private static final float STEP = 0.35f;

	private static final class WatchersNexus {
		private static final Area AREA = DataManager.ZONE_DATA.getZones(WorldMapType.BESHMUNDIR_TEMPLE.getId()).stream()
			.filter(zone -> zone.getZoneTemplate().getName().equals("WATCHERS_NEXUS_300170000"))
			.map(zone -> zone.getArea())
			.findFirst()
			.orElse(null);
	}
	/** Ground under a walking step. A sample that lands on a surface too steep to stand on (a rock edge, a crease
	 * in the terrain) used to count as "no floor" and stopped the walk, although the walking map and a player both
	 * cross it: measured 16 Nov 2026, 56 of 62 such stops on Poeta, Morheim and Verteron routes were this. The
	 * steep sample now counts when real standable ground follows within 0.7 m straight ahead, so a bump is stepped
	 * over and a cliff or a long steep slope still stops the walk. */
	static float support(GeoMap map,int instance,float x,float y,float top,float bottom,float dx,float dy) {
		float floor=PlayerBotGroundSupport.floor(map,instance,x,y,top,bottom);
		if(Float.isFinite(floor) || dx==0 && dy==0)return floor;
		float steep=map.getPlayerBotSteepGroundZ(x,y,top,bottom,instance);
		if(!Float.isFinite(steep))return Float.NaN;
		for(float ahead:new float[]{STEP,2*STEP}) {
			float next=PlayerBotGroundSupport.floor(map,instance,x+dx*ahead,y+dy*ahead,steep+0.6f+ahead,steep-0.85f-ahead);
			if(Float.isFinite(next) && Math.abs(next-steep)<=ahead+0.3f)return steep;
		}
		return Float.NaN;
	}

	public static Vector3f walk(GeoMap map, int instance, float x, float y, float z, float targetX, float targetY) {
		return walk(map, instance, x, y, z, targetX, targetY, z);
	}

	public static Vector3f walk(GeoMap map, int instance, float x, float y, float z, float targetX, float targetY, float targetZ) {
		return walk(map,instance,x,y,z,targetX,targetY,targetZ,Float.NEGATIVE_INFINITY);
	}

	/** Fast floor + center-body check for an already navmesh-proved corridor step, avoiding 0.35 m x 12-ray walks on clear ground.
	 * Falls back to full {@link PlayerBotWater#walk} if floor support is missing/steep or the center body ray hits an obstacle. */
	public static Vector3f walkCorridor(com.aionemu.gameserver.model.gameobjects.Creature actor, int world, int instance,
		float x, float y, float z, float targetX, float targetY, float targetZ) {
		if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)
			|| !Float.isFinite(targetX) || !Float.isFinite(targetY) || !Float.isFinite(targetZ)) {
			return new Vector3f(x, y, z);
		}
		double distance = Math.hypot(targetX - x, targetY - y);
		if (distance < 0.001) {
			return PlayerBotWater.walk(actor, world, instance, x, y, z, targetX, targetY, targetZ);
		}
		var geo = com.aionemu.gameserver.world.geo.GeoService.getInstance();
		float minimumZ = PlayerBotWater.floorLimit(PlayerBotWater.minimumZ(actor), z, z);
		float dx = (float) ((targetX - x) / distance), dy = (float) ((targetY - y) / distance);
		int steps = Math.max(1, (int) Math.ceil(distance / 1.0));
		float curX = x, curY = y, curZ = z;
		for (int i = 1; i <= steps; i++) {
			float travelled = (float) Math.min(distance, i * 1.0);
			float nextX = x + dx * travelled, nextY = y + dy * travelled;
			float horiz = (float) Math.hypot(nextX - curX, nextY - curY);
			float floor = geo.playerBotStaticFloor(world, instance, nextX, nextY, curZ + 0.6f + horiz, curZ - 0.85f - horiz);
			if (!Float.isFinite(floor) || floor < minimumZ || floor - curZ > horiz + 0.25f || curZ - floor > horiz + 0.35f) {
				return PlayerBotWater.walk(actor, world, instance, x, y, z, targetX, targetY, targetZ);
			}
			if (!geo.playerBotClearBodyRay(world, instance, new Vector3f(curX, curY, curZ + 1.0f), new Vector3f(nextX, nextY, floor + 1.0f))) {
				return PlayerBotWater.walk(actor, world, instance, x, y, z, targetX, targetY, targetZ);
			}
			curX = nextX; curY = nextY; curZ = floor;
		}
		return new Vector3f(curX, curY, curZ);
	}

	/** Cheap endpoint floor + center-body/door check for corner handoffs on mesh-proved corridors (replaces full-edge 0.35 m re-walks).
	 * Probes tightly around {@code targetZ} first so overhead bridges/roofs are never selected as the corner floor, and falls back to
	 * {@link PlayerBotWater#walk} on missing floor or rolling-crest ray clips instead of returning {@code null} and falsely blocking the edge. */
	public static Vector3f checkCorridorEdge(com.aionemu.gameserver.model.gameobjects.Creature actor, int world, int instance,
		float x, float y, float z, float targetX, float targetY, float targetZ) {
		if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)
			|| !Float.isFinite(targetX) || !Float.isFinite(targetY) || !Float.isFinite(targetZ)) {
			return null;
		}
		var geo = com.aionemu.gameserver.world.geo.GeoService.getInstance();
		double edgeLen = Math.hypot(targetX - x, targetY - y);
		float endFloor = geo.playerBotStaticFloor(world, instance, targetX, targetY, targetZ + 2.5f, targetZ - 2.5f);
		float top = Math.max(z, targetZ) + 4.6f;
		float bottom = Math.min(z, targetZ) - 4.6f;
		if (!Float.isFinite(endFloor)) {
			endFloor = geo.playerBotStaticFloor(world, instance, targetX, targetY, top, bottom);
		}
		if (!Float.isFinite(endFloor)) {
			return PlayerBotWater.walk(actor, world, instance, x, y, z, targetX, targetY, targetZ);
		}
		float minZ = PlayerBotWater.floorLimit(PlayerBotWater.minimumZ(actor), z, z);
		if (endFloor < minZ) {
			return null;
		}
		if (edgeLen > 0.05) {
			// If the single-probe floor jumped to a different storey or overhead slab (> 2 m off targetZ),
			// verify by actual ground walk before rejecting the corner as a different floor.
			double zTol = Math.max(2.0, Math.min(4.5, edgeLen * 0.25));
			if (Math.abs(endFloor - targetZ) > zTol) {
				return PlayerBotWater.walk(actor, world, instance, x, y, z, targetX, targetY, targetZ);
			}
			if (edgeLen <= 8.0) {
				if (!geo.playerBotClearBodyRay(world, instance, new Vector3f(x, y, z + 1.0f), new Vector3f(targetX, targetY, endFloor + 1.0f))) {
					return PlayerBotWater.walk(actor, world, instance, x, y, z, targetX, targetY, targetZ);
				}
			} else {
				float midX = (x + targetX) * 0.5f, midY = (y + targetY) * 0.5f;
				float midGuessZ = (z + targetZ) * 0.5f;
				float midFloor = geo.playerBotStaticFloor(world, instance, midX, midY, midGuessZ + 2.5f, midGuessZ - 2.5f);
				if (!Float.isFinite(midFloor)) {
					midFloor = geo.playerBotStaticFloor(world, instance, midX, midY, top, bottom);
				}
				float midZ = Float.isFinite(midFloor) ? midFloor : (z + endFloor) * 0.5f;
				if (!geo.playerBotClearBodyRay(world, instance, new Vector3f(x, y, z + 1.0f), new Vector3f(midX, midY, midZ + 1.0f))
					|| !geo.playerBotClearBodyRay(world, instance, new Vector3f(midX, midY, midZ + 1.0f), new Vector3f(targetX, targetY, endFloor + 1.0f))) {
					return PlayerBotWater.walk(actor, world, instance, x, y, z, targetX, targetY, targetZ);
				}
			}
		}
		return new Vector3f(targetX, targetY, endFloor);
	}

	/** Optional bot water boundary is tested at every supported step, including hidden dips. */
	public static Vector3f walk(GeoMap map, int instance, float x, float y, float z, float targetX, float targetY, float targetZ, float minimumZ) {
		Vector3f start = new Vector3f(x, y, z);
		if (map == null || !finite(start) || !Float.isFinite(targetX) || !Float.isFinite(targetY) || !Float.isFinite(targetZ)) return start;
		double distance = Math.hypot(targetX - x, targetY - y);
		// Native GeoMap movement accepts support down to z-1.5 at the origin.
		// Recruitment/transfer copies a client position before headless gravity runs.
		float aheadX = distance < 0.001 ? 0 : (float)((targetX - x) / distance), aheadY = distance < 0.001 ? 0 : (float)((targetY - y) / distance);
		float floor = support(map, instance, x, y, z + 0.6f, z - 1.5f, aheadX, aheadY);
		if (!Float.isFinite(floor) && targetZ < z - 1.25f) {
			// A headless actor can inherit an elevated spawn/transfer position without
			// receiving client gravity updates. Use the movement intent's altitude to
			// find its nearest support below, instead of discarding Z and retrying XY
			// forever. This applies only at the starting position; walking edges retain
			// their narrow step/drop windows and cannot cross cliffs or missing floors.
			floor = PlayerBotGroundSupport.floor(map, instance, x, y, z + 0.6f, targetZ - 1.25f);
			if (Float.isFinite(floor)) {
				// Do not skip a steep/closed physical surface rejected as a floor, or
				// pull the actor through an intervening ceiling, wall or door.
				if (!clear(map, instance, new Vector3f(x, y, z), new Vector3f(x, y, floor + 0.05f))) return start;
				for (float height : new float[]{0.75f, 1.5f})
					if (!clear(map, instance, new Vector3f(x, y, z + height), new Vector3f(x, y, floor + height))) return start;
				start.z = floor;
			}
		}
		boolean recoveredUnderground = false;
		if (!Float.isFinite(floor) || !enclosedBelowTerrain(map, instance, x, y, floor)) {
			float terrainZ = map.getTerrainZ(x, y);
			if (Float.isFinite(terrainZ) && z < terrainZ - 0.3f && !enclosedBelowTerrain(map, instance, x, y, z)) {
				float surface = support(map, instance, x, y, terrainZ + 2.5f, terrainZ - 0.5f, aheadX, aheadY);
				if (!Float.isFinite(surface)) surface = terrainZ;
				if (clear(map, instance, new Vector3f(x, y, surface + 0.1f), new Vector3f(x, y, surface + 1.6f))) {
					floor = surface;
					start.z = surface;
					recoveredUnderground = true;
				} else {
					floor = Float.NaN;
				}
			} else if (Float.isFinite(floor)) {
				floor = Float.NaN;
			}
		}
		// A center ray alone can report success through a missing floor or beside
		// an object touching the actor's body. Validate the walking strip below.
		if (!Float.isFinite(floor)) return start;
		minimumZ=PlayerBotWater.floorLimit(minimumZ,z,floor);
		if(floor<minimumZ)return new Vector3f(x,y,z);
		Vector3f current = new Vector3f(x, y, floor);
		// Vertical correction is a walking destination, not a relocation. Reject a body obstruction during it.
		if (!recoveredUnderground) {
			for(float height:new float[]{0.75f,1.5f})
				if (!clear(map, instance, new Vector3f(x, y, z + height), new Vector3f(x, y, floor + height))) return start;
		}
		if (distance < 0.001) return current;
		float dx = (float)((targetX - x) / distance), dy = (float)((targetY - y) / distance);
		int steps = Math.min(128, (int)Math.ceil(distance / STEP));
		for (int i = 1; i <= steps; i++) {
			float travelled = (float)Math.min(distance, i * STEP);
			float nextX = x + dx * travelled, nextY = y + dy * travelled;
			float ground = support(map, instance, nextX, nextY, current.z + 0.6f, current.z - 0.85f, dx, dy);
			float horizontal = (float)Math.hypot(nextX - current.x, nextY - current.y);
			if (!Float.isFinite(ground) || ground < minimumZ || ground - current.z > horizontal + 0.15f || current.z - ground > horizontal + 0.3f || !enclosedBelowTerrain(map, instance, nextX, nextY, ground)) break;
			Vector3f next = new Vector3f(nextX, nextY, ground);
			boolean pass = true;
			for (float side : new float[]{-0.3f, 0, 0.3f}) for (float height : new float[]{0.75f, 1.5f})
				if (!clear(map, instance, new Vector3f(current.x-dy*side, current.y+dx*side, current.z + height), new Vector3f(next.x-dy*side, next.y+dx*side, next.z + height))
					|| !clear(map, instance, new Vector3f(next.x,next.y,next.z+height),new Vector3f(next.x-dy*side,next.y+dx*side,next.z+height))) { pass = false; break; }
			if (!pass) break;
			current = next;
		}
		return current;
	}

	/** A surface below the terrain heightmap is only valid inside a roofed cave or building, never on a buried prop foundation. */
	static boolean enclosedBelowTerrain(GeoMap map, int instance, float x, float y, float z) {
		if (map == null || !map.hasTerrain() || !Float.isFinite(z)) return true;
		// In group Raksang the open shaft and authored rooms extend below the
		// outdoor heightmap. A missing roof does not invalidate their physical floor.
		// Walking and landing still require local support and clear body rays.
		if (map.getMapId() == WorldMapType.RAKSANG.getId()) return true;
		float terrainZ = map.getTerrainZ(x, y);
		if (!Float.isFinite(terrainZ) || z >= terrainZ - 0.3f) return true;
		// Ahbana's room and stairs are authored over 200 m below the heightmap.
		// Keep their collision floor eligible even where the roof probe misses it.
		if (map.getMapId() == WorldMapType.BESHMUNDIR_TEMPLE.getId() && DataManager.ZONE_DATA != null
			&& WatchersNexus.AREA != null && WatchersNexus.AREA.isInside3D(x, y, z))
			return true;
		for (float[] offset : new float[][]{{0, 0}, {1.5f, 0}, {-1.5f, 0}, {0, 1.5f}, {0, -1.5f}}) {
			float px = x + offset[0], py = y + offset[1];
			float tZ = offset[0] == 0 && offset[1] == 0 ? terrainZ : map.getTerrainZ(px, py);
			if (!Float.isFinite(tZ) || z >= tZ - 0.3f) continue;
			// Require full 1.8 m headroom directly overhead; accept sloping cave roofs down to 0.5 m on the 1.5 m ring.
			float head = offset[0] == 0 && offset[1] == 0 ? 1.8f : 0.5f;
			if (tZ < z + head || !hasOverheadRoof(map, instance, px, py, z + head, tZ - 0.2f)) return false;
		}
		return true;
	}

	private static boolean hasOverheadRoof(GeoMap map, int instance, float x, float y, float bottom, float top) {
		if (top <= bottom) return false;
		CollisionResults results = new CollisionResults(
			(byte) (CollisionIntention.PHYSICAL.getId() | CollisionIntention.PHYSICAL_SEE_THROUGH.getId()),
			instance, IgnoreProperties.ANY_RACE);
		results.boundSegment(x, y, top, x, y, bottom);
		Ray ray = new Ray(new Vector3f(x, y, top), new Vector3f(0, 0, -1));
		ray.setLimit(top - bottom);
		map.collideWith(ray, results);
		for (CollisionResult hit : results)
			if (hit.getGeometry() == null || !hit.getGeometry().isWalkBlocker())
				return true;
		return false;
	}

	/** Population landing requires supported feet, body clearance and a walkable exit. */
	public static boolean landing(GeoMap map,int instance,float x,float y,float z) {
		if(map==null || !Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z))return false;
		float floor=PlayerBotGroundSupport.floor(map,instance,x,y,z+0.2f,z-0.3f);
		if(!Float.isFinite(floor) || Math.abs(floor-z)>0.3f || !enclosedBelowTerrain(map,instance,x,y,floor))return false;
		for(int direction=0;direction<8;direction++) {
			float dx=(float)Math.cos(direction*Math.PI/4),dy=(float)Math.sin(direction*Math.PI/4);
			for(float height:new float[]{0.75f,1.5f})if(!clear(map,instance,new Vector3f(x,y,z+height),new Vector3f(x+dx*0.4f,y+dy*0.4f,z+height)))return false;
		}
		for(int direction=0;direction<8;direction++) {
			float tx=x+2*(float)Math.cos(direction*Math.PI/4),ty=y+2*(float)Math.sin(direction*Math.PI/4);
			var end=walk(map,instance,x,y,z,tx,ty);
			if(Math.hypot(end.x-tx,end.y-ty)<0.3)return true;
		}
		return false;
	}

	public static boolean clearTraversal(GeoMap map,int instance,Vector3f from,Vector3f to) { return clear(map,instance,from,to); }
	private static boolean clear(GeoMap map, int instance, Vector3f from, Vector3f to) {
		if (from.distance(to) < 0.001f) return true;
		for (CollisionResult hit : map.getPlayerBotCollisions(from, to.x, to.y, to.z, instance, CollisionIntention.DEFAULT_COLLISIONS.getId(), IgnoreProperties.ANY_RACE)) {
			DoorPair pair = DOORS.computeIfAbsent(map, PlayerBotGroundNavigation::doors).get(hit.getGeometry());
			if (pair == null || pair.closed().isActive(instance) || !pair.opened().isActive(instance)) return false;
		}
		return true;
	}

	/** A leap may ignore rock, but a closed door or gate still seals what lies behind it. */
	static boolean closedDoorBetween(GeoMap map, int instance, Vector3f from, Vector3f to) {
		for (CollisionResult hit : map.getPlayerBotCollisions(from, to.x, to.y, to.z, instance, CollisionIntention.DEFAULT_COLLISIONS.getId(), IgnoreProperties.ANY_RACE)) {
			Geometry geometry = hit.getGeometry();
			for (Node parent = geometry == null ? null : geometry.getParent(); parent != null; parent = parent.getParent())
				if (parent instanceof DespawnableNode door && door.type == DespawnableType.DOOR_STATE1 && door.isActive(instance)) return true;
		}
		return false;
	}

	private static Map<Geometry, DoorPair> doors(GeoMap map) {
		Map<Integer, DespawnableNode[]> states = new HashMap<>();
		collect(map, states);
		Map<Geometry, DoorPair> result = new IdentityHashMap<>();
		for (DespawnableNode[] pair : states.values()) {
			if (pair[0] == null || pair[1] == null) continue;
			List<Geometry> closed = geometries(pair[0]), opened = geometries(pair[1]);
			for (Geometry open : opened) for (Geometry shut : closed)
				// Equal mesh triangles AND transform prove the exporter aliased closed/open collision.
				// A correctly moved opened leaf, a door frame or a bridge remains an obstacle.
				if (open.getWorldMatrix().equals(shut.getWorldMatrix()) && leaf(open.getMesh()) && sameMesh(open.getMesh(), shut.getMesh()))
					result.put(open, new DoorPair(pair[0], pair[1]));
		}
		return Collections.unmodifiableMap(result);
	}
	private static boolean sameMesh(Mesh a, Mesh b) {
		if (a == b) return true;
		if (a.getTriangleCount() != b.getTriangleCount() || a.getTriangleCount() > 2048) return false;
		return triangles(a).equals(triangles(b));
	}
	private static List<String> triangles(Mesh mesh) {
		List<String> result = new ArrayList<>();
		Vector3f a = new Vector3f(), b = new Vector3f(), c = new Vector3f();
		for (int i=0; i<mesh.getTriangleCount(); i++) {
			mesh.getTriangle(i,a,b,c);
			List<String> points = new ArrayList<>();
			for (Vector3f point : new Vector3f[]{a,b,c}) points.add(Float.toHexString(point.x == 0 ? 0 : point.x)+","+Float.toHexString(point.y == 0 ? 0 : point.y)+","+Float.toHexString(point.z == 0 ? 0 : point.z));
			Collections.sort(points); result.add(String.join(";",points));
		}
		Collections.sort(result); return result;
	}

	private static void collect(Node node, Map<Integer, DespawnableNode[]> states) {
		if (node instanceof DespawnableNode door && (door.type == DespawnableType.DOOR_STATE1 || door.type == DespawnableType.DOOR_STATE2))
			states.computeIfAbsent(door.id, key -> new DespawnableNode[2])[door.type == DespawnableType.DOOR_STATE1 ? 0 : 1] = door;
		for (Spatial child : node.getChildren()) if (child instanceof Node nested) collect(nested, states);
	}
	private static List<Geometry> geometries(Node node) {
		List<Geometry> result = new ArrayList<>();
		for (Spatial child : node.getChildren()) {
			if (child instanceof Geometry geometry) result.add(geometry);
			else if (child instanceof Node nested) result.addAll(geometries(nested));
		}
		return result;
	}
	private static boolean leaf(Mesh mesh) {
		if (!(mesh.getBound() instanceof BoundingBox box)) return false;
		boolean thinX = box.getXExtent() < box.getYExtent();
		float thin = thinX ? box.getXExtent() : box.getYExtent(), wide = thinX ? box.getYExtent() : box.getXExtent();
		if (thin > 0.25f || wide < 0.4f || box.getZExtent() < 0.6f) return false;
		// A frame can share both states legitimately. Require solid leaf coverage across its middle.
		for (float offset : new float[]{-0.5f, 0, 0.5f}) {
			Vector3f origin = box.getCenter().clone(), direction = new Vector3f(thinX ? 1 : 0, thinX ? 0 : 1, 0);
			if (thinX) { origin.x -= thin + 0.1f; origin.y += offset * wide; }
			else { origin.y -= thin + 0.1f; origin.x += offset * wide; }
			Ray ray = new Ray(origin, direction); ray.setLimit(2 * thin + 0.2f);
			CollisionResults hits = new CollisionResults(CollisionIntention.PHYSICAL.getId(), 0);
			if (mesh.collideWith(ray, new Matrix4f(), box, hits) == 0) return false;
		}
		return true;
	}
	private static boolean finite(Vector3f point) { return point != null && Float.isFinite(point.x) && Float.isFinite(point.y) && Float.isFinite(point.z); }
	private PlayerBotGroundNavigation() {}
}
