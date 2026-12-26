package com.aionemu.gameserver.services.playerbot;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.skillengine.properties.TargetRelationAttribute;
import com.aionemu.gameserver.utils.PositionUtil;

/** Calls visible in the native party: marks, current attacks, and the people leading the way. */
final class PlayerBotDredgionParty {
 private static final long ATTACK_SIGNAL_MS=12000;
 private static final float START_CABIN_Y=205f;
 private static final double MAX_GUIDE_DISTANCE=140.0;
 private static final double NEAR_OBJECTIVE_RANGE=12.0;

 record PvpFocus(Creature target,boolean human) {}

 static Npc humanObjective(Player bot,Predicate<Npc> eligible) {
  var team=bot.getCurrentTeam();
  if(team==null)return null;
  int marked=PlayerBotMarks.nativeAttackMark(bot,id->bot.getWorldMapInstance().getObject(id) instanceof Npc npc
   && !PlayerBotMarks.nativeCcMarked(bot,npc) && eligible.test(npc));
  if(marked!=0 && bot.getWorldMapInstance().getObject(marked) instanceof Npc npc)return npc;
  Creature called=attackedTarget(bot,team.getLeaderObject(),team.getMembers(),
   target->target instanceof Npc npc && !PlayerBotMarks.nativeCcMarked(bot,npc) && eligible.test(npc),false,System.currentTimeMillis());
  if(called instanceof Npc npc)return npc;
  // A human standing beside an active objective guides the bots even before landing the first hit.
  return nearbyHumanObjective(bot,team.getLeaderObject(),team.getMembers(),eligible);
 }

 static boolean humanAttacking(Player bot,Npc npc) {
  if(bot==null || npc==null)return false;
  var team=bot.getCurrentTeam();
  if(team==null)return false;
  if(PlayerBotMarks.nativeAttackMark(bot,id->id==npc.getObjectId())!=0)return true;
  long now=System.currentTimeMillis();
  for(Player member:team.getMembers()) {
   if(member==bot || member.isPlayerBot() || !present(bot,member))continue;
   if(attack(member,now)==npc)return true;
   if(npc.getAggroList().stream().anyMatch(info->info.getAttacker().getMaster()==member
    && info.getDamage()>0 && now-info.getLastInteractionTime()<ATTACK_SIGNAL_MS))return true;
  }
  return false;
 }

 private static Npc nearbyHumanObjective(Player bot,Player leader,List<Player> members,Predicate<Npc> eligible) {
  if(bot.getPosition()==null || bot.getWorldMapInstance()==null)return null;
  var ship=PlayerBotDredgion.ship(bot.getWorldId());
  if(ship==null)return null;
  Player chosen=null;
  if(leader!=null && !leader.isPlayerBot() && present(bot,leader))chosen=leader;
  else {
   double bestDist=Double.POSITIVE_INFINITY;
   for(Player member:members) {
    if(member==bot || member.isPlayerBot() || !present(bot,member))continue;
    double d=PositionUtil.getDistance(bot,member);
    if(d<bestDist || d==bestDist && chosen!=null && member.getObjectId()<chosen.getObjectId()){bestDist=d;chosen=member;}
   }
  }
  if(chosen==null || chosen.getY()<=START_CABIN_Y)return null;
  Npc nearest=null;
  double top=NEAR_OBJECTIVE_RANGE;
  for(Npc npc:bot.getWorldMapInstance().getNpcs()) {
   if(npc==null || !npc.isSpawned() || npc.isDead() || PlayerBotMarks.nativeCcMarked(bot,npc))continue;
   if(!PlayerBotDredgion.surkana(ship,npc.getNpcId()) && npc.getNpcId()!=ship.captain()
    && !ship.openers().contains(npc.getNpcId()) && !PlayerBotDredgion.isBulkhead(npc.getNpcId()))continue;
   if(!eligible.test(npc))continue;
   double d=PositionUtil.getDistance(chosen,npc);
   if(d<=top && Math.abs(chosen.getZ()-npc.getZ())<=5f && chosen.getKnownList().sees(npc)) {
    if(nearest==null || d<top || d==top && npc.getObjectId()<nearest.getObjectId()){top=d;nearest=npc;}
   }
  }
  return nearest;
 }

 static PvpFocus pvpFocus(Player bot,List<Creature> visible,long now,boolean shareBotTargets) {
  var team=bot.getCurrentTeam();
  if(team==null || visible.isEmpty())return new PvpFocus(null,false);
  Predicate<Creature> eligible=target->visible.contains(target) && !PlayerBotPvp.sleepHeld(target) && !PlayerBotMarks.nativeCcMarked(bot,target);
  int marked=PlayerBotMarks.nativeAttackMark(bot,id->visible.stream().anyMatch(target->target.getObjectId()==id && eligible.test(target)));
  if(marked!=0)for(Creature target:visible)if(target.getObjectId()==marked)return new PvpFocus(target,true);
  var members=team.getMembers();
  Creature human=attackedTarget(bot,team.getLeaderObject(),members,eligible,false,now);
  if(human!=null)return new PvpFocus(human,true);
  Creature shared=shareBotTargets?attackedTarget(bot,team.getLeaderObject(),members,eligible,true,now):null;
  return new PvpFocus(shared,false);
 }

 private static Creature attackedTarget(Player bot,Player leader,List<Player> members,Predicate<Creature> eligible,boolean bots,long now) {
  Map<Creature,Integer> votes=new HashMap<>();
  for(Player member:members) {
   if(member==bot || member.isPlayerBot()!=bots || !present(bot,member))continue;
   Creature target=attack(member,now);
   if(target==null || !eligible.test(target))continue;
   if(!bots && member==leader)return target;
   votes.merge(target,1,Integer::sum);
  }
  Creature best=null;
  int count=0;
  for(var vote:votes.entrySet()) {
   Creature target=vote.getKey();
   if(best==null || vote.getValue()>count || vote.getValue()==count && target.getObjectId()<best.getObjectId()) {
    best=target;
    count=vote.getValue();
   }
  }
  return best;
 }

 private static Creature attack(Player member,long now) {
  var cast=member.getCastingSkill();
  Creature castTarget=cast==null?null:cast.getFirstTarget();
  if(castTarget!=null && cast.getSkillTemplate().getProperties().getTargetRelation()==TargetRelationAttribute.ENEMY
   && member.isEnemy(castTarget))return castTarget;
  if(!(member.getTarget() instanceof Creature target) || !member.isEnemy(target))return null;
  return target.getAggroList().stream().anyMatch(info->info.getAttacker().getMaster()==member
   && info.getDamage()>0 && now-info.getLastInteractionTime()<ATTACK_SIGNAL_MS)?target:null;
 }

 private static boolean present(Player bot,Player member) {
  return member.isPlaying() && member.isSpawned() && !member.isDead()
   && member.getWorldMapInstance()==bot.getWorldMapInstance() && member.getRace()==bot.getRace();
 }

 /** Follow a moving human lead. When a bot holds the leader badge, pick the nearest active human. */
 static Player guide(Player bot) {
  var team=bot.getCurrentTeam();
  if(team==null)return null;
  Player leader=team.getLeaderObject();
  if(leader!=null && !leader.isPlayerBot() && present(bot,leader))return leader;
  Player best=null;
  boolean bestOutside=false;
  double bestDist=Double.POSITIVE_INFINITY;
  for(Player member:team.getMembers()) {
   if(member.isPlayerBot() || !present(bot,member))continue;
   boolean outside=member.getY()>START_CABIN_Y;
   double dist=PositionUtil.getDistance(bot,member);
   if(best==null || outside && !bestOutside || outside==bestOutside && (dist<bestDist || dist==bestDist && member.getObjectId()<best.getObjectId())) {
    best=member;bestOutside=outside;bestDist=dist;
   }
  }
  return best;
 }

 static boolean shouldFollowGuide(boolean guideMoving,boolean guideInCombat,boolean guideFlying,boolean guideLeftStart,double distance,boolean visible) {
  if(guideFlying || !Double.isFinite(distance) || distance>MAX_GUIDE_DISTANCE)return false;
  if(guideInCombat)return distance>10;
  if(guideMoving)return true;
  return guideLeftStart && distance>12 && (distance<=45 || visible);
 }

 static boolean walkingWith(Player bot,Player guide) {
  if(bot==null || guide==null || guide.getWorldMapInstance()!=bot.getWorldMapInstance())return false;
  return shouldFollowGuide(guide.getMoveController().isInMove(),guide.getController().isInCombat(),
   guide.isFlying(),guide.getY()>START_CABIN_Y,PositionUtil.getDistance(bot,guide),bot.getKnownList().sees(guide));
 }

 private PlayerBotDredgionParty() {}
}
