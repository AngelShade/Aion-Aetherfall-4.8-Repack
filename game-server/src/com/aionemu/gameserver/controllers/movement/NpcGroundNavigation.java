package com.aionemu.gameserver.controllers.movement;

import com.aionemu.gameserver.configs.main.GeoDataConfig;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.geoEngine.collision.*;
import com.aionemu.gameserver.geoEngine.math.Vector3f;
import com.aionemu.gameserver.geoEngine.models.GeoMap;
import com.aionemu.gameserver.model.TribeClass;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.siege.SiegeNpc;
import com.aionemu.gameserver.model.gameobjects.state.CreatureState;
import com.aionemu.gameserver.model.templates.BoundRadius;
import com.aionemu.gameserver.model.templates.npc.GroupDropType;
import com.aionemu.gameserver.model.templates.npc.NpcTemplate;
import com.aionemu.gameserver.model.templates.npc.NpcTemplateType;
import com.aionemu.gameserver.model.templates.spawns.SpawnTemplate;
import com.aionemu.gameserver.model.templates.spawns.riftspawns.RiftSpawnTemplate;
import com.aionemu.gameserver.model.templates.spawns.siegespawns.SiegeSpawnTemplate;
import com.aionemu.gameserver.model.templates.spawns.vortexspawns.VortexSpawnTemplate;
import com.aionemu.gameserver.model.templates.stats.StatsTemplate;
import com.aionemu.gameserver.model.templates.world.WorldMapTemplate;
import com.aionemu.gameserver.world.WorldType;
import com.aionemu.gameserver.world.zone.ZoneAttributes;

/** Ground patrol steps follow physical support; authored waypoint Z is not a flight path. */
public final class NpcGroundNavigation {
 private static final float GROUND_SNAP_MIN_GAP = 1.5f;
 private static final float GROUND_SNAP_MAX_DROP = 30.0f;

 /** Native current state owns live locomotion; initial metadata applies before admission only. */
 public static boolean isAerialPatrol(Npc npc) {
  if(npc.isFlying() || npc.getSpawn()!=null && npc.getSpawn().isAerialSpawn())return true;
  if(npc.isSpawned())return false;
  int state=npc.getSpawn()!=null && npc.getSpawn().getState()>0?npc.getSpawn().getState():npc.getObjectTemplate().getState();
  return (state&CreatureState.GLIDING.getId())!=0
   || (state&CreatureState.FLYING.getId())!=0 && (state&CreatureState.RESTING.getId())==0;
 }

 /** True only for mobile open-world ground monsters that are not hovering, winged, aerial, static or scripted drama actors. */
 public static boolean isGroundMonster(Npc npc) {
  if(npc==null || npc instanceof SiegeNpc || isAerialPatrol(npc))return false;
  SpawnTemplate spawn=npc.getSpawn();
  if(spawn!=null && (spawn.getStaticId()>0 || spawn.getHandlerType()!=null
   || spawn instanceof SiegeSpawnTemplate || spawn instanceof RiftSpawnTemplate || spawn instanceof VortexSpawnTemplate))return false;
  NpcTemplate template=npc.getObjectTemplate();
  if(template==null || template.isFloatCorpse())return false;
  int npcId=template.getTemplateId();
  if(npcId<210000 || npcId>=290000)return false;
  if(template.getNpcTemplateType()==NpcTemplateType.GENERAL)return false;
  String ai=template.getAiName();
  if(ai!=null && (ai.equals("general") || ai.equals("noaction") || ai.equals("portal")
   || ai.equals("quest_use_item") || ai.equals("chest") || ai.equals("useitem")))return false;
  StatsTemplate stats=template.getStatsTemplate();
  if(stats==null || (stats.getWalkSpeed()<=0 && stats.getRunSpeed()<=0))return false;
  BoundRadius br=template.getBoundRadius();
  if(br!=null && template.getHeight()>0 && br.getUpper()>template.getHeight()+0.35f)return false;
  TribeClass tribe=template.getTribe();
  if(tribe==TribeClass.USEALL || (tribe!=null && tribe.name().startsWith("DRAMA_EVE_")))return false;
  GroupDropType gd=template.getGroupDrop();
  if(gd!=null && isAerialGroupDrop(gd.name()))return false;
  return true;
 }

 private static boolean isAerialGroupDrop(String name) {
  return name.contains("DRAKE") || name.contains("DRAKY") || name.contains("FLY") || name.contains("HARPY")
   || name.contains("GRIFFON") || name.contains("GHOST") || name.contains("SPIRIT") || name.contains("FAIRY")
   || name.contains("BIRD") || name.contains("WYVERN") || name.contains("CALTROPS") || name.contains("WISP")
   || name.contains("WASP") || name.contains("MOTH");
 }

 /**
  * Grounds open-world ground monsters whose authored spawn or patrol Z sits in open air above solid terrain.
  * Returns {@code z} unchanged when any surface exists near {@code z}, on instances/flying maps, over water,
  * or when an obstacle lies between {@code z} and the ground below.
  */
 public static float resolveGroundZ(GeoMap map, Npc npc, int worldId, int instanceId, float x, float y, float z) {
  if(map==null || npc==null || GeoDataConfig.MODE!=GeoDataConfig.Mode.ON
   || !Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z) || !isGroundMonster(npc))return z;
  WorldMapTemplate worldTemplate=DataManager.WORLD_MAPS_DATA==null?null:DataManager.WORLD_MAPS_DATA.getTemplate(worldId);
  int waterLevel=0;
  if(worldTemplate!=null) {
   if(worldTemplate.isInstance() || worldTemplate.getWorldType()==WorldType.ABYSS
    || worldTemplate.getWorldType()==WorldType.PANESTERRA || worldTemplate.hasAttribute(ZoneAttributes.FLY))return z;
   waterLevel=worldTemplate.getWaterLevel();
   if(waterLevel>0 && z<=waterLevel+1.0f)return z;
  }
  CollisionResults near=map.getCollisions(x,y,z+GROUND_SNAP_MIN_GAP,x,y,z-GROUND_SNAP_MIN_GAP,
   instanceId,CollisionIntention.ALL.getId(),IgnoreProperties.ANY_RACE);
  if(near!=null && near.size()>0)return z;
  float groundZ=map.getZ(x,y,z-GROUND_SNAP_MIN_GAP,z-GROUND_SNAP_MAX_DROP,instanceId);
  if(!Float.isFinite(groundZ) || z-groundZ<=GROUND_SNAP_MIN_GAP || z-groundZ>GROUND_SNAP_MAX_DROP)return z;
  if(waterLevel>0 && groundZ<waterLevel)return z;
  CollisionResults between=map.getCollisions(x,y,z,x,y,groundZ+0.5f,
   instanceId,CollisionIntention.ALL.getId(),IgnoreProperties.ANY_RACE);
  if(between!=null && between.size()>0)return z;
  return groundZ;
 }
 public static Vector3f step(GeoMap map,int instance,Vector3f from,float x,float y,float height) {
  if(map==null || !finite(from) || !Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(height))return null;
  float floor=map.getPlayerBotGroundZ(from.x,from.y,from.z+.6f,from.z-1.5f,instance);
  if(!Float.isFinite(floor))return null;
  Vector3f current=new Vector3f(from.x,from.y,floor);
  for(float h:new float[]{.25f,Math.max(.25f,height-.15f)})
   if(!clear(map,instance,new Vector3f(from.x,from.y,from.z+h),new Vector3f(current.x,current.y,current.z+h)))return null;
  double distance=Math.hypot(x-from.x,y-from.y);
  int samples=Math.max(1,(int)Math.ceil(distance/.35));
  if(samples>128)return null; // Caller bounds a native movement tick; no unbounded recursive movement.
  for(int i=1;i<=samples;i++) {
   float nx=i==samples?x:from.x+(x-from.x)*i/samples,ny=i==samples?y:from.y+(y-from.y)*i/samples;
   float z=map.getPlayerBotGroundZ(nx,ny,current.z+.6f,current.z-.85f,instance);
   double span=Math.hypot(nx-current.x,ny-current.y);
   if(!Float.isFinite(z) || z-current.z>span+.15 || current.z-z>span+.3)return current;
   Vector3f next=new Vector3f(nx,ny,z);
   for(float h:new float[]{.25f,Math.max(.25f,height-.15f)})
    if(!clear(map,instance,new Vector3f(current.x,current.y,current.z+h),new Vector3f(next.x,next.y,next.z+h)))return current;
   current=next;
  }
  return current;
 }
 /** Pre-spawn formation admission: every edge begins at the authored route layer.
  * A partial/blocked projection is never accepted as the formation's height. */
 public static Vector3f spawnPoint(GeoMap map,int instance,Vector3f authored,float x,float y,float height) {
  Vector3f supported=step(map,instance,authored,x,y,height);
  return supported!=null && supported.x==x && supported.y==y?supported:null;
 }
 private static boolean clear(GeoMap map,int instance,Vector3f from,Vector3f to) {
  return from.distance(to)<.001 || map.getPlayerBotCollisions(from,to.x,to.y,to.z,instance,
   CollisionIntention.DEFAULT_COLLISIONS.getId(),IgnoreProperties.ANY_RACE).size()==0;
 }
 private static boolean finite(Vector3f p){return p!=null && Float.isFinite(p.x) && Float.isFinite(p.y) && Float.isFinite(p.z);}
 private NpcGroundNavigation(){}
}
