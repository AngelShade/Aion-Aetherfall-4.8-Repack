/* PartyMemberToHeal.cpp, HealthTriggers.cpp and HealPriestStrategy.cpp adapted
 * from mod-playerbots revision 037c01418b5d01506917a3db9b44fd56ac5f965c.
 * SPDX-License-Identifier: GPL-2.0-or-later. Native Aion targets and heal formulas
 * replace WoW spells; no effects, costs or random rolls occur during planning.
 */
package com.aionemu.gameserver.services.playerbot;

import java.util.*;
import com.aionemu.gameserver.model.gameobjects.*;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.skillengine.effect.*;
import com.aionemu.gameserver.skillengine.model.*;
import com.aionemu.gameserver.skillengine.properties.*;
import com.aionemu.gameserver.utils.PositionUtil;
import com.aionemu.gameserver.world.geo.GeoService;
import static com.aionemu.gameserver.services.playerbot.PlayerBotRules.*;

final class PlayerBotHealing {
 static boolean managed(PlayerBotSkills.Entry e){return e.kind()==SkillKind.HEAL || e.kind()==SkillKind.CLEANSE;}
 static boolean heals(PlayerBotSkills.Entry e){return e.template().hasAnyEffect(EffectType.HEALINSTANT,EffectType.HEAL,EffectType.CASEHEAL);}
 static List<Player> party(Player bot) {return PlayerBotSupport.members(bot);}
 static List<Creature> members(List<Player> party) {
  List<Creature> result=new ArrayList<>();for(var p:party){result.add(p);var pet=p.getSummon();if(pet!=null && !pet.isBeingReleased())result.add(pet);}return result;
 }
 static boolean reachable(Player bot,PlayerBotSkills.Entry e,Creature target) {
  return target.isSpawned() && target.getWorldId()==bot.getWorldId() && target.getInstanceId()==bot.getInstanceId()
   && (target==bot || PositionUtil.isInRange(bot,target,Math.max(40,e.range()*2)) && GeoService.getInstance().canSee(bot,target))
   && PlayerBotSupport.legalAnchor(bot,e,target) && PlayerBotSkills.canPlan(bot,e,target,false);
 }
 static double health(Creature target){return 100.0*target.getLifeStats().getCurrentHp()/Math.max(1,target.getLifeStats().getMaxHp());}
 static double probe(double hp,double distance,double range,boolean pet) {
  return hp+(pet || distance>range ? 30 : Math.max(0,distance)/10);
 }
 static boolean sameBuff(Creature target,SkillTemplate skill) {
  return target.getEffectController().hasAbnormalEffect(e->e.getSkillId()==skill.getSkillId()
   || skill.getStack()!=null && !skill.getStack().isEmpty() && !"NONE".equalsIgnoreCase(skill.getStack()) && Objects.equals(e.getSkillTemplate().getStack(),skill.getStack()));
 }
 static boolean inFlight(Player bot,Creature target,List<Player> party) {
  if(PlayerBotService.getInstance().isReserved(bot,target,SkillKind.HEAL))return true;
  for(var member:party) {
   if(member==bot)continue;var cast=member.getCastingSkill();
   if(cast!=null && cast.getSkillTemplate().hasAnyEffect(EffectType.HEALINSTANT,EffectType.HEAL,EffectType.CASEHEAL)
    && (cast.getFirstTarget()==target || cast.getEffectedList().contains(target)))return true;
  }return false;
 }
 /** Out-of-combat rest skills (Bandage Heal, Herb Treatment, MP Recovery) carry cancel_rate 100000 and are broken by any hit. */
 static boolean combatSafe(SkillTemplate skill,boolean combat){return !combat || skill.getCancelRate()<1000;}
 static boolean needs(Player bot,PlayerBotSkills.Entry e,Creature target,List<Player> party,boolean combat) {
  if(!combatSafe(e.template(),combat))return false;
  if(target.isDead() || !target.isSpawned() || target.getWorldId()!=bot.getWorldId() || target.getInstanceId()!=bot.getInstanceId())return false;
  double hp=health(target);if(hp>=recoveryLimit(bot,target,combat) || hp<=0)return false;
  if(target instanceof Summon && e.template().getProperties().getFirstTarget()!=FirstTargetAttribute.MYPET && hp>=65)return false;
  // Upstream permits another heal below medium health even while a heal is in
  // progress. Keep this exception so reservations cannot starve a falling tank.
  if(hp>=65 && inFlight(bot,target,party))return false;
  var skill=e.template();return skill.hasAnyEffect(EffectType.HEALINSTANT)
   || !skill.hasAnyEffect(EffectType.HEAL,EffectType.CASEHEAL) || !sameBuff(target,skill);
 }
 static double recoveryLimit(Player bot,Creature target,boolean combat){
  if(!(target instanceof Player player && player.isPlayerBot()))return 85;
  double limit=PlayerBotRecoveryPolicy.healthLimit(PlayerBotRecoveryIntent.active(player),combat || player!=bot && engaged(player));
  return combat && player==bot?PlayerBotRecoveryPolicy.selfCombatLimit(roleFor(bot.getPlayerClass()),limit):limit;
 }
 static double manaLimit(Player bot,Player target,boolean combat){
  return target.isPlayerBot() ? PlayerBotRecoveryPolicy.manaLimit(PlayerBotRecoveryIntent.active(target),combat || target!=bot && engaged(target)) : 40;
 }
 private static boolean engaged(Player target) {
  // Existing bounded native owner/pet threat checks; never acquire a peer session lock.
  return PlayerBotWorldActivities.travelThreatened(target);
 }
 static List<Creature> targets(Player bot,PlayerBotSkills.Entry e,Creature anchor,List<Player> party) {
  List<Creature> targets=new ArrayList<>();targets.add(anchor);var p=e.template().getProperties();
  var result=p.validateEffectedList(targets,anchor,bot,e.template(),anchor.getX(),anchor.getY(),anchor.getZ());
  if(!result.isValid())return List.of();
  if((p.getTargetType()==null || p.getTargetType()==TargetRangeAttribute.ONLYONE) && !targets.contains(anchor))return List.of();
  var members=members(party);
  return targets.stream().filter(members::contains).filter(c->!c.isDead() && c.isSpawned()
   && c.getWorldId()==bot.getWorldId() && c.getInstanceId()==bot.getInstanceId()).distinct().toList();
 }
 static double snapshot(Player bot,PlayerBotSkills.Entry e,Creature target) {
  var effect=new Effect(bot,target,e.template(),e.level());double amount=0;
  for(var template:e.template().getEffects().getEffects()) {
   // HoT fit uses the first native tick, never pretends the full duration is
   // immediate healing. Conditional CaseHeal stays a protective action.
   if(template instanceof HealInstantEffect heal)amount+=health(target)>0 && target.getEffectController().isAbnormalSet(AbnormalState.DISEASE) ? 0 : heal.applyHealDeboost(effect,heal.calculateSnapshotHealValue(effect,HealType.HP));
   else if(template instanceof HealEffect heal)amount+=heal.applyHealDeboost(effect,heal.calculateSnapshotHealValue(effect,HealType.HP));
  }return Math.max(0,amount);
 }
 static double groupBonus(int injuredPlayers,int injuredPets){return Math.min(8,Math.max(0,injuredPlayers-1)*2+Math.max(0,injuredPets-1)*.5);}
	/** A partial native cleanse does not reserve all remaining power of an urgent debuff. */
	private static boolean cleanseAvailable(Player bot,PlayerBotSkills.Entry entry,Creature target,List<Player> party) {
		if(!PlayerBotService.getInstance().isReserved(bot,target,SkillKind.CLEANSE))return true;
		var urgent=PlayerBotDispel.urgent(entry,target);if(urgent==null)return false;
		long pending=0,now=System.currentTimeMillis();
		for(var member:party) {
			var cast=member.getCastingSkill();if(cast==null || cast.getFirstTarget()==null || PlayerBotSkills.classify(cast.getSkillTemplate())!=SkillKind.CLEANSE)continue;
			long remaining=Math.max(0,cast.getCastDuration()+cast.getHitTime()-(now-cast.getCastStartTime()));
			if(remaining+500>=urgent.deadline())continue;
			var current=new PlayerBotSkills.Entry(cast.getSkillTemplate(),cast.getSkillLevel(),SkillKind.CLEANSE,
				cast.getSkillTemplate().getProperties().getFirstTargetRange());
			if(targets(member,current,cast.getFirstTarget(),party).contains(target))pending+=PlayerBotDispel.contribution(current,urgent.effect());
		}
		return pending<urgent.effect().getPower();
	}
	record UrgentCleanse(PlayerBotSkills.Entry entry,Creature anchor,long deadline) {}
	static UrgentCleanse urgentCleanse(Player bot,List<PlayerBotSkills.Entry> learned,List<Player> party) {
		if(members(party).stream().noneMatch(c->!c.isDead() && PlayerBotDispel.fatal(c)))return null;
		UrgentCleanse best=null;double bestScore=0;
		for(var entry:learned)if(entry.kind()==SkillKind.CLEANSE && !bot.isSkillDisabled(entry.template()) && PlayerBotSkills.chainAvailable(bot,entry)) {
			var properties=entry.template().getProperties();
			List<Creature> anchors=properties.getFirstTarget()==FirstTargetAttribute.ME?List.of(bot):members(party);
			for(var anchor:anchors)if(!anchor.isDead() && PositionUtil.isInRange(bot,anchor,entry.range(),false) && reachable(bot,entry,anchor)) {
				for(var target:targets(bot,entry,anchor,party)) {
					var need=PlayerBotDispel.urgent(entry,target);
					if(need==null || !cleanseAvailable(bot,entry,target,party))continue;
					double score=PlayerBotDispel.urgency(need);
					if(score>bestScore){bestScore=score;best=new UrgentCleanse(entry,anchor,need.deadline());}
				}
			}
		}
		return best;
	}
 static double priority(Player bot,PlayerBotSkills.Entry e,Creature anchor,List<Player> party,boolean combat) {
  double urgency=0,fit=0;int players=0,pets=0;
  boolean rageChanter=combat && PlayerBotChanter.rageSpellActive(bot);
  boolean chanterBackup=combat && !rageChanter && bot.getPlayerClass()==com.aionemu.gameserver.model.PlayerClass.CHANTER && primaryHealerStruggling(bot,party);
  for(var target:targets(bot,e,anchor,party))if(heals(e) && needs(bot,e,target,party,combat)
   && (!rageChanter || PlayerBotChanter.allowCombatHeal(bot,e.template(),target,party))) {
   boolean pet=target instanceof Summon;double hp=health(target);
   int focusAttackers=combat && !pet?countDirectAttackers(target,party):0;
   double candidate=healPriority(pet && e.template().getProperties().getFirstTarget()!=FirstTargetAttribute.MYPET ? Math.min(84,hp+30) : hp,target.getAggroList().stream().findAny().isPresent() || focusAttackers>0);
   if(candidate<=0)continue;
   if(focusAttackers>=2 && !pet)candidate+=Math.min(12,focusAttackers*3.0);
   if(chanterBackup && !pet && hp<70)candidate=Math.max(candidate,Math.min(PlayerBotEngine.EMERGENCY+4,candidate+10));
   var recovery=PlayerBotCleric.recovery(bot,e,target,candidate);
   if(recovery!=null) {
    candidate=recovery.urgency();if(candidate<=0)continue;fit+=recovery.fit();
   } else fit+=PlayerBotTactics.healFit(target.getLifeStats().getMaxHp()-target.getLifeStats().getCurrentHp(),snapshot(bot,e,target),e.template().getDuration(),hp<30);
   urgency=Math.max(urgency,candidate);
   if(pet)pets++;else players++;
  }
  double healing=urgency==0 ? 0 : urgency+fit/Math.max(1,players+pets)+groupBonus(players,pets);
  double dispel=0;int cleanses=0;
  if(e.kind()==SkillKind.CLEANSE)for(var target:targets(bot,e,anchor,party))if(cleanseAvailable(bot,e,target,party)) {
   double value=PlayerBotDispel.score(e,target);
   if(value>0) {
    // Anti-heal DISEASE blocks HealInstant completely; cleanse ahead of futile raw heals on hurt allies.
    if(target.getEffectController().isAbnormalSet(AbnormalState.DISEASE) && health(target)<55)value+=15;
    dispel=Math.max(dispel,value);cleanses++;
   }
  }
  double existing=Math.max(healing,cleanses==0 ? 0 : PlayerBotEngine.DISPEL+dispel+Math.min(4,cleanses-1));
  // Iron Skin and similar native Templar skills remain CLEANSE actions, but
  // their protective payload can also be useful with no removable debuff.
  if(PlayerBotTemplar.managed(bot,e) && e.kind()==SkillKind.CLEANSE)
   return Math.max(existing,PlayerBotDefense.priority(bot,e,anchor,true,party));
  return Math.max(existing,PlayerBotAethertech.recoveryPriority(bot,e,anchor));
 }
 private static boolean primaryHealerStruggling(Player bot,List<Player> party) {
  for(var ally:party) {
   if(ally==null || ally==bot || roleFor(ally.getPlayerClass())!=Role.HEALER)continue;
   if(ally.isDead() || health(ally)<50)return true;
   var ec=ally.getEffectController();
   if(ec!=null && (ec.isInAnyAbnormalState(AbnormalState.CANT_ATTACK_STATE)
    || ec.isAbnormalSet(AbnormalState.SILENCE) || ec.isAbnormalSet(AbnormalState.FEAR)
    || ec.isAbnormalSet(AbnormalState.SLEEP) || ec.isAbnormalSet(AbnormalState.PARALYZE)))return true;
  }
  return false;
 }
 private static int countDirectAttackers(Creature target,List<Player> party) {
  int[] count={0};
  if(target.getKnownList()!=null)target.getKnownList().forEachObject(o->{
   if(count[0]<6 && o instanceof Creature c && !c.isDead() && c.isSpawned() && c.getTarget()==target && target.isEnemy(c)
    && PositionUtil.isInRange(target,c,30,false))count[0]++;
  });
  return count[0];
 }
 static Creature recipient(Player bot,PlayerBotSkills.Entry e,List<Player> party,boolean combat) {
  var props=e.template().getProperties();List<Creature> candidates=props.getFirstTarget()==FirstTargetAttribute.ME ? List.of(bot) : members(party);
  boolean group=props.getTargetType()!=null && props.getTargetType()!=TargetRangeAttribute.ONLYONE && props.getTargetMaxCount()!=1;
  Creature best=null;double bestPriority=Double.NEGATIVE_INFINITY,bestProbe=Double.POSITIVE_INFINITY;
  for(var target:candidates)if(!target.isDead()) {
   double priority=priority(bot,e,target,party,combat);
   if(priority<=0 || !reachable(bot,e,target))continue;
   double probe=probe(health(target),PositionUtil.getDistance(bot,target),e.range(),target instanceof Summon);
   double ranking=group || e.kind()==SkillKind.CLEANSE ? priority : -probe;
   if(priority>0 && (ranking>bestPriority || ranking==bestPriority && (probe<bestProbe || probe==bestProbe && target.getObjectId()<(best==null ? Integer.MAX_VALUE : best.getObjectId())))) {
    best=target;bestPriority=ranking;bestProbe=probe;
   }
  }return best;
 }
 static boolean useful(Player bot,PlayerBotSkills.Entry e,Creature anchor,boolean combat){return priority(bot,e,anchor,party(bot),combat)>0;}
 /** Reuse this decision's bounded membership, never its mutable health/rights.
  * Native admission and effect-time checks still revalidate the actual cast. */
 static boolean useful(Player bot,PlayerBotSkills.Entry e,Creature anchor,List<Player> party,boolean combat){
  if(!PlayerBotSupport.effectAllowed(bot,anchor))return false;
  var current=party.stream().filter(p->PlayerBotSupport.eligible(bot,p)).toList();
  return priority(bot,e,anchor,current,combat)>0;
 }
 static void reserve(Player bot,PlayerBotSkills.Entry e,Skill skill,long until) {
  var members=members(party(bot));for(var target:List.copyOf(skill.getEffectedList()))
   if(members.contains(target) && !target.isDead()) {
    if(heals(e))PlayerBotService.getInstance().reserve(bot,target,SkillKind.HEAL,until);
    if(e.kind()==SkillKind.CLEANSE)PlayerBotService.getInstance().reserve(bot,target,SkillKind.CLEANSE,until);
   }
 }
 static boolean resurrectionAllowed(Player bot,Creature target,boolean combat) {
  return PlayerBotSupport.recipientAllowed(bot,target)
   && (!combat || target instanceof Player player && PlayerBotTeams.same(bot,player));
 }
 static Creature resurrection(Player bot,PlayerBotSkills.Entry e,List<Player> party,boolean combat) {
  // Don't begin a slow cast-time rez while low HP or actively targeted in combat (prevents futile interrupted rez loops).
  if(combat && e.template().getDuration()>0 && (health(bot)<55 || countDirectAttackers(bot,party)>0))return null;
  // Public aid must yield to the current fight. Prioritize TANK -> HEALER -> DPS, then same-team, then distance.
  return PlayerBotSupport.allowed(bot,e,party,p->p.isDead() && !p.getResStatus()
   && resurrectionAllowed(bot,p,combat)
   && !PlayerBotService.getInstance().isReserved(bot,p,SkillKind.RESURRECT)).stream()
   .min(Comparator.<Player>comparingInt(p->PlayerBotTeams.same(bot,p)?0:1)
    .thenComparingInt(p->rezRoleRank(roleFor(p.getPlayerClass())))
    .thenComparingDouble(p->PositionUtil.getDistance(bot,p))).orElse(null);
 }
 private static int rezRoleRank(Role role) {
  return switch(role) {
   case TANK -> 0;
   case HEALER -> 1;
   case SUPPORT -> 2;
   default -> 3;
  };
 }
 private PlayerBotHealing(){}
}
