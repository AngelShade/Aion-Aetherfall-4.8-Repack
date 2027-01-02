package com.aionemu.gameserver.services.playerbot;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.team.TeamType;
import com.aionemu.gameserver.model.team.group.PlayerGroupService;
import com.aionemu.gameserver.services.instance.InstanceService;
import com.aionemu.gameserver.world.World;

/** Transfer the complete existing native party; never reload partial character data. */
public final class PlayerBotTransfers {
 private static final Map<Integer,Long> RETRY=new ConcurrentHashMap<>();
 static boolean different(Player owner,Player bot){return owner.getWorldId()!=bot.getWorldId() || owner.getInstanceId()!=bot.getInstanceId();}
 static boolean follow(PlayerBotSession session) {
  Player owner=session.owner(),bot=session.bot();
  if(!owner.isOnline() || !owner.isSpawned() || !different(owner,bot))return false;
  // Snapshot before moving any member: destination combat must not strand later members.
  var party=List.copyOf(PlayerBotService.getInstance().companions(owner));boolean waiting=false;
  for(var member:party) {
   var service=PlayerBotService.getInstance();boolean claimed=member!=session;
   if(claimed && !service.claimTransfer(member)){if(different(owner,member.bot()))waiting=true;continue;}
   try{synchronized(member) {
   if(member.closing() || !different(owner,member.bot()))continue;waiting=true;
   long now=System.currentTimeMillis();if(now<RETRY.getOrDefault(member.bot().getObjectId(),0L))continue;
   try {
    if(!PlayerBotService.getInstance().relocate(member))RETRY.put(member.bot().getObjectId(),now+1000);
    else RETRY.remove(member.bot().getObjectId());
   }catch(RuntimeException error){RETRY.put(member.bot().getObjectId(),now+3000);org.slf4j.LoggerFactory.getLogger(PlayerBotTransfers.class).error("Companion {} transfer is retained for retry",member.bot().getName(),error);PlayerBotQuestSync.notice(member.bot(),"I am retrying the party's map transfer; my character has been retained.","transfer-retry",30000);}
   }}finally{if(claimed)service.completeTransfer(member);}
  }
  return waiting;
 }
 public static boolean relocate(PlayerBotSession session) {
  Player owner=session.owner(),bot=session.bot();boolean transfer=different(owner,bot);
  if(PlayerBotRecall.dredgionRecallBlocked(PlayerBotDredgion.aboard(bot),transfer,PlayerBotDredgion.started(bot)))return false;
  if(session.closing() || !owner.isOnline() || !owner.isSpawned() || owner.getWorldMapInstance()==null || (!transfer && !PlayerBotRecall.recalling(session) && !PlayerBotPartyBehavior.canRelocate(session)))return false;
  if (transfer && owner.isInInstance()) {
   var destination = owner.getWorldMapInstance();
   if ((owner.getWorldId() == com.aionemu.gameserver.world.WorldMapType.ELEMENTIS_FOREST.getId()
     || owner.getWorldId() == com.aionemu.gameserver.world.WorldMapType.ARGENT_MANOR.getId())
     && destination.isFull()) return false;
  }
  var point=PlayerBotFormation.arrival(owner,bot);
  if(point==null || owner.getWorldMapInstance().getRegion(point.x(),point.y(),point.z())==null)return false;
  com.aionemu.gameserver.model.gameobjects.Summon retainedPet=null;
  try {
  if(!transfer) {
   var pet=bot.getSummon();
   if(pet!=null && pet.isPet() && pet.isSpawned() && !pet.isDead() && !pet.isBeingReleased()) {
    retainedPet=pet;
    pet.getMoveController().abortMove();pet.clearSkillOrders();pet.getController().cancelCurrentSkill(null);
    com.aionemu.gameserver.services.summons.SummonsService.guardMode(pet);pet.setTarget(null);
    pet.getController().setRelocatingWithMaster(true);
    World.getInstance().despawn(pet);
   }
  }
  if(retainedPet==null)session.releasePet();
  bot.getController().cancelCurrentSkill(null);bot.getMoveController().abortMove();bot.getObserveController().notifyMoveObservers();
  if(!bot.isDead() && bot.isFlying() && !owner.isFlying())bot.getFlyController().endFly(false);
  if(bot.isSpawned()) {
   if(transfer && bot.getPosition().getMapRegion()!=null)InstanceService.onLeaveInstance(bot);
   World.getInstance().despawn(bot);
  }
  // No health/level/items/skills/role/order changes. Native despawn clears old-map hate.
  PlayerBotTeams.restore(owner,bot);
  float x=point.x(),y=point.y(),z=point.z();
  if(!World.getInstance().setPosition(bot,owner.getWorldId(),owner.getInstanceId(),x,y,z,owner.getHeading())) {
   if(retainedPet!=null){retainedPet.getController().setRelocatingWithMaster(false);retainedPet=null;session.releasePet();}
   return false;
  }
  if(owner.isInInstance())owner.getWorldMapInstance().register(bot.getObjectId());
  World.getInstance().spawn(bot);bot.getController().updateZone();
  if(retainedPet!=null) {
   boolean ownerFlying=owner.isFlying();
   double radian=Math.toRadians(com.aionemu.gameserver.utils.PositionUtil.convertHeadingToAngle(owner.getHeading()));
   var petPos=com.aionemu.gameserver.world.geo.GeoService.getInstance().getClosestCollision(bot,
    x+(float)(Math.cos(radian)*2),y+(float)(Math.sin(radian)*2),z,!ownerFlying,
    com.aionemu.gameserver.geoEngine.collision.CollisionIntention.DEFAULT_COLLISIONS.getId(),
    com.aionemu.gameserver.geoEngine.collision.IgnoreProperties.of(bot.getRace()));
   float px=petPos!=null && Float.isFinite(petPos.x)?petPos.x:x,py=petPos!=null && Float.isFinite(petPos.y)?petPos.y:y,pz=petPos!=null && Float.isFinite(petPos.z)?petPos.z:z;
   if(ownerFlying)retainedPet.setState(com.aionemu.gameserver.model.gameobjects.state.CreatureState.FLYING);
   else retainedPet.unsetState(com.aionemu.gameserver.model.gameobjects.state.CreatureState.FLYING);
   if(World.getInstance().setPosition(retainedPet,owner.getWorldId(),owner.getInstanceId(),px,py,pz,owner.getHeading())) {
    World.getInstance().spawn(retainedPet);retainedPet.getKnownList().update();
   } else {
    retainedPet.getController().setRelocatingWithMaster(false);retainedPet=null;session.releasePet();
   }
  }
  if(transfer && owner.isInInstance())InstanceService.onEnterInstance(bot);
  if(session.currentOrder()==PlayerBotRules.Order.GUARD)session.order(PlayerBotRules.Order.GUARD);
  return true;
  } finally {
   if(retainedPet!=null){retainedPet.getController().setRelocatingWithMaster(false);if(!retainedPet.isSpawned())session.releasePet();}
   PlayerBotLegionPresence.changed(bot);
  }
 }
 static void close(Player bot){RETRY.remove(bot.getObjectId());}
 private PlayerBotTransfers(){}
}
