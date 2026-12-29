package com.aionemu.gameserver.services.playerbot;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.skillengine.effect.EffectType;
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

 /** Verified Dredgion Balaur healing spirits/servants (Servant objects whose master is their NPC creator). */
 static final Set<Integer> BALAUR_HEALING_SPIRITS=Set.of(282988,281345,281621,281839);
 /** Verified Dredgion Balaur healer NPCs (medics, priests, curatus, fleshmender, bloodbinder; excludes ship captains). */
 static final Set<Integer> BALAUR_HEALERS=Set.of(
  214810,214812,214814,214822,215427,
  216859,216869,216874,216876,216877,
  233351,233359);
 static final double BALAUR_HEALING_SPIRIT_BONUS=60.0;
 static final double BALAUR_HEALER_BONUS=35.0;

 static boolean isBalaurHealingSpirit(int npcId,String aiName) {
  return BALAUR_HEALING_SPIRITS.contains(npcId) || "drakanhealingservant".equals(aiName);
 }
 static boolean isBalaurHealingSpirit(Npc npc) {
  if(npc==null || npc.getMaster() instanceof Player)return false;
  String ai=npc.getObjectTemplate()==null?null:npc.getObjectTemplate().getAiName();
  return isBalaurHealingSpirit(npc.getNpcId(),ai);
 }
 static boolean isBalaurHealer(int npcId,String aiName) {
  return BALAUR_HEALERS.contains(npcId) || "xdrakanpriest".equals(aiName) || "drakanmedic".equals(aiName);
 }
 static boolean isBalaurHealer(Npc npc) {
  if(npc==null || npc.getMaster() instanceof Player)return false;
  String ai=npc.getObjectTemplate()==null?null:npc.getObjectTemplate().getAiName();
  return isBalaurHealer(npc.getNpcId(),ai);
 }
 static double balaurHealerPriorityBonus(int npcId,String aiName) {
  if(isBalaurHealingSpirit(npcId,aiName))return BALAUR_HEALING_SPIRIT_BONUS;
  if(isBalaurHealer(npcId,aiName))return BALAUR_HEALER_BONUS;
  return 0;
 }
 static double pvpPriorityBonus(boolean isHealer,boolean castingResurrect,boolean attackingOwnHealer,double targetHpPercent) {
  double bonus=0;
  if(castingResurrect)bonus+=200;
  if(attackingOwnHealer)bonus+=90;
  if(isHealer)bonus+=45;
  if(Double.isFinite(targetHpPercent) && targetHpPercent>=0 && targetHpPercent<=35)bonus+=(35-targetHpPercent)*1.2;
  return bonus;
 }
 private static double creaturePriorityBonus(Creature target,List<Player> members,long now) {
  if(target==null)return 0;
  boolean isHealer=target instanceof Player p && PlayerBotRules.roleFor(p.getPlayerClass())==PlayerBotRules.Role.HEALER;
  var cast=target.getCastingSkill();
  boolean castingRez=cast!=null && cast.getSkillTemplate()!=null && cast.getSkillTemplate().hasAnyEffect(EffectType.RESURRECT);
  boolean hittingOwnHealer=false;
  for(Player member:members) {
   if(member==null || member.isDead() || PlayerBotRules.roleFor(member.getPlayerClass())!=PlayerBotRules.Role.HEALER)continue;
   if(target.getTarget()==member || member.getAggroList().stream().anyMatch(info->info.getHate()>0
    && now-info.getLastInteractionTime()<ATTACK_SIGNAL_MS
    && info.getAttacker()!=null && info.getAttacker().getMaster()==target.getMaster())) {
    hittingOwnHealer=true;break;
   }
  }
  double hp=PlayerBotDefense.health(target);
  double bonus=pvpPriorityBonus(isHealer,castingRez,hittingOwnHealer,hp);
  if(target instanceof Npc npc && !(npc.getMaster() instanceof Player)) {
   var ship=PlayerBotDredgion.ship(npc.getWorldId());
   if(ship==null || npc.getNpcId()!=ship.captain()) {
    String ai=npc.getObjectTemplate()==null?null:npc.getObjectTemplate().getAiName();
    bonus+=balaurHealerPriorityBonus(npc.getNpcId(),ai);
   }
  }
  return bonus;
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
  if(shared!=null)return new PvpFocus(shared,false);
  if(!shareBotTargets)return new PvpFocus(null,false);
  // Converge on tick 1 when a live enemy healer, rezzer, or healer-attacker is visible before bot votes accumulate.
  Creature best=null;double bestScore=0;
  for(Creature target:visible) {
   if(!eligible.test(target))continue;
   double score=creaturePriorityBonus(target,members,now);
   if(score>=45 && (score>bestScore || score==bestScore && best!=null && target.getObjectId()<best.getObjectId())) {
    bestScore=score;best=target;
   }
  }
  return new PvpFocus(best,false);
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
  double bestRank=Double.NEGATIVE_INFINITY;
  for(var vote:votes.entrySet()) {
   Creature target=vote.getKey();
   double rank=vote.getValue()*30.0+(bots?creaturePriorityBonus(target,members,now):0);
   if(best==null || rank>bestRank || rank==bestRank && target.getObjectId()<best.getObjectId()) {
    best=target;
    bestRank=rank;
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
