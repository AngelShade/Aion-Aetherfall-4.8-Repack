/* Adapted from mod-playerbots 037c01418b5d01506917a3db9b44fd56ac5f965c:
 * Shaman/Strategy/EnhancementShamanStrategy.cpp, GenericShamanStrategy.cpp,
 * Shaman/ShamanTriggers.cpp. GPL-2.0-or-later; contributors: third-party/playerbots/AUTHORS.md.
 * Missing learned party support maps to native mantras, not WoW totem actors/slots. */
package com.aionemu.gameserver.services.playerbot;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.model.PlayerClass;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.stats.container.StatEnum;
import com.aionemu.gameserver.model.templates.npc.NpcRating;
import com.aionemu.gameserver.skillengine.action.DpUseAction;
import com.aionemu.gameserver.skillengine.condition.DpCondition;
import com.aionemu.gameserver.skillengine.effect.*;
import com.aionemu.gameserver.skillengine.model.*;
import com.aionemu.gameserver.skillengine.properties.*;
import com.aionemu.gameserver.utils.PositionUtil;
import static com.aionemu.gameserver.services.playerbot.PlayerBotRules.*;

/** Native Chanter mantra selection, combat/travel mantra swapping, and DP buff conservation. */
final class PlayerBotChanter {
 /** Hysteresis between out-of-combat travel swaps so chain pulls and micro-stops never thrash mantras. */
 static final long SWAP_COOLDOWN_MS = 12_000L;
 private static final Map<Integer, Long> LAST_SWAP = new ConcurrentHashMap<>();

 static boolean applies(PlayerClass pc) { return pc == PlayerClass.CHANTER; }
 static boolean rageSpell(SkillTemplate skill) {
  if(skill==null || skill.getEffects()==null)return false;
  if(skill.getSkillId()==1561 || "CH_NIGHTWISH".equals(skill.getStack()))return true;
  return skill.getEffects().getEffects().stream().filter(e->e.getChange()!=null).flatMap(e->e.getChange().stream())
   .anyMatch(c->c.getStat()==StatEnum.BOOST_CASTING_TIME_HEAL && c.getValue()<0);
 }
 static boolean rageSpellActive(Player bot) {
  return bot!=null && applies(bot.getPlayerClass()) && bot.getEffectController()!=null
   && PlayerBotBuffs.active(bot.getEffectController()).stream().anyMatch(PlayerBotChanter::rageSpell);
 }
 static boolean hasDedicatedHealer(Player bot,List<Player> party) {
  return party!=null && party.stream().anyMatch(ally->ally!=null && ally!=bot && !ally.isDead()
   && PlayerBotService.getInstance().combatRole(ally)==Role.HEALER);
 }
 static boolean rageSpellAllowed(Player bot,Role role,List<Player> party) {
  if(bot==null || !applies(bot.getPlayerClass()))return false;
  if(role==Role.HEALER)return false;
  if(role==Role.MELEE || role==Role.RANGED)return true;
  var build=PlayerBotGearPolicy.stigmaBuild(bot);
  if(build!=null)return "battle".equals(build.key()) || "pvp".equals(build.key());
  return hasDedicatedHealer(bot,party);
 }
 static boolean rageSpellGate(Player bot,Role role,SkillTemplate skill,List<Player> party) {
  return !rageSpell(skill) || rageSpellAllowed(bot,role,party);
 }
 static boolean dpsMode(Player bot,Role role,List<Player> party) {
  return bot!=null && applies(bot.getPlayerClass()) && (rageSpellActive(bot) || rageSpellAllowed(bot,role,party));
 }
 static boolean allowCombatHeal(Player bot,SkillTemplate skill,Creature target,List<Player> party) {
  if(!rageSpellActive(bot))return true;
  if(target!=bot || skill==null)return false;
  double hp=PlayerBotHealing.health(bot);
  if(skill.getDuration()==0)return hp<35;
  return hp<30 && !hasDedicatedHealer(bot,party);
 }
 static double adapter(Player bot,Role role,PlayerBotSkills.Entry entry,Creature enemy,double fallback) {
  if(!applies(bot.getPlayerClass()) || PlayerBotSkillAdapters.family(entry.template())!=PlayerBotSkillAdapters.Family.PROC)return Double.NaN;
  // Blessing of Wind triggers on normal attacks, so a dedicated healer saves the MP.
  return role==Role.HEALER ? 0 : fallback+1;
 }
 static String strategy(PlayerClass pc) { return applies(pc) ? "chanter mantras" : PlayerBotCleric.strategy(pc); }
 static boolean mantra(SkillTemplate skill) {
  if(skill==null)return false;
  var p=skill.getProperties();
  return skill.isToggle() && skill.getSubType()==SkillSubType.CHANT && skill.getTargetSlot()==SkillTargetSlot.NOSHOW
   && p!=null && p.getFirstTarget()==FirstTargetAttribute.ME && p.getTargetType()==TargetRangeAttribute.ONLYONE
   && p.getTargetRelation()==TargetRelationAttribute.FRIEND && skill.hasAnyEffect(EffectType.AURA);
 }
 static boolean improves(SkillTemplate skill, Set<StatEnum> stats) {
  return skill!=null && skill.getEffects()!=null && skill.getEffects().getEffects().stream().filter(e->e.getChange()!=null).flatMap(e->e.getChange().stream())
   .anyMatch(c->stats.contains(c.getStat()) && (c.getStat().getSign()<0 ? c.getValue()<0 : c.getValue()>0));
 }
 static SkillTemplate linkedPayload(SkillTemplate mantra) {
  if(!mantra(mantra) || DataManager.SKILL_DATA==null || mantra.getEffects()==null)return null;
  for(var effect:mantra.getEffects().getEffects())if(effect instanceof AuraEffect aura) {
   var nativeBuff=DataManager.SKILL_DATA.getSkillTemplate(aura.getSkillId());
   if(nativeBuff!=null && nativeBuff.getEffects()!=null)return nativeBuff;
  }
  return null;
 }
 private static boolean hasCombatEffect(SkillTemplate buff) {
  if(buff==null || buff.getEffects()==null)return false;
  boolean hp=buff.hasAnyEffect(EffectType.HEAL,EffectType.HEALINSTANT),mp=buff.hasAnyEffect(EffectType.MPHEAL,EffectType.MPHEALINSTANT);
  boolean physical=improves(buff,Set.of(StatEnum.PHYSICAL_ATTACK,StatEnum.PHYSICAL_ACCURACY,StatEnum.PHYSICAL_CRITICAL,StatEnum.ATTACK_SPEED));
  boolean magical=improves(buff,Set.of(StatEnum.BOOST_MAGICAL_SKILL,StatEnum.MAGICAL_ACCURACY,StatEnum.MAGICAL_CRITICAL));
  boolean defense=improves(buff,Set.of(StatEnum.PHYSICAL_DEFENSE,StatEnum.BLOCK,StatEnum.PARRY,StatEnum.EVASION,
   StatEnum.PHYSICAL_CRITICAL_RESIST,StatEnum.MAGICAL_CRITICAL_RESIST,StatEnum.PHYSICAL_CRITICAL_DAMAGE_REDUCE));
  return hp || mp || physical || magical || defense;
 }
 static boolean walkingMantra(SkillTemplate skill) {
  var buff=linkedPayload(skill);
  return buff!=null && improves(buff,Set.of(StatEnum.SPEED));
 }
 static boolean flightOnly(SkillTemplate skill) {
  var buff=linkedPayload(skill);
  return buff!=null && !hasCombatEffect(buff) && !improves(buff,Set.of(StatEnum.SPEED))
   && (improves(buff,Set.of(StatEnum.FLY_SPEED)) || buff.hasAnyEffect(EffectType.FPHEAL));
 }
 static boolean travelOnly(SkillTemplate skill) {
  var buff=linkedPayload(skill);
  return buff!=null && !hasCombatEffect(buff)
   && (improves(buff,Set.of(StatEnum.SPEED)) || improves(buff,Set.of(StatEnum.FLY_SPEED)) || buff.hasAnyEffect(EffectType.FPHEAL));
 }
 static void recordSwap(Player bot) { recordSwap(bot,System.currentTimeMillis()); }
 static void recordSwap(Player bot,long now) { if(bot!=null)LAST_SWAP.put(bot.getObjectId(),now); }
 static void forget(int id) { LAST_SWAP.remove(id); }
 static boolean swapReady(Player bot,long now) {
  if(bot==null)return false;
  Long last=LAST_SWAP.get(bot.getObjectId());
  return last==null || now-last>=SWAP_COOLDOWN_MS;
 }
 /** Native DP requirement from start conditions or DP-use actions (e.g., Word of Wind 2000 DP). */
 static boolean requiresDp(SkillTemplate skill) {
  if(skill==null)return false;
  if(skill.getStartconditions()!=null && skill.getStartconditions().getConditions().stream().anyMatch(c->c instanceof DpCondition))return true;
  return skill.getActions()!=null && skill.getActions().getActions().stream().anyMatch(a->a instanceof DpUseAction);
 }
 /** Save DP buffs (like Word of Wind) for bosses, tough elites, multi-mob pulls, or PvP — never idle or ordinary trash. */
 static boolean dpBuffAllowed(Player bot,SkillTemplate skill,Creature enemy,int enemyCount,boolean combat) {
  if(skill==null || !requiresDp(skill))return true;
  if(!combat || enemy==null || enemy.isDead())return false;
  if(enemy instanceof Player)return true;
  if(enemyCount>=3)return true;
  if(enemy instanceof Npc npc) {
   var tmpl=npc.getObjectTemplate();
   NpcRating rating=tmpl==null?null:tmpl.getRating();
   if(rating==NpcRating.HERO || rating==NpcRating.LEGENDARY)return true;
   if(rating==NpcRating.ELITE && npc.getLifeStats()!=null && bot!=null && bot.getLifeStats()!=null)
    return npc.getLifeStats().getMaxHp()>=Math.max(20_000L,bot.getLifeStats().getMaxHp()*3L);
  }
  return false;
 }
 static List<Player> recipients(Player bot,AuraEffect aura,List<Player> party) {
  float boost=Math.max(0,bot.getGameStats().getStat(StatEnum.BOOST_MANTRA_RANGE,100).getCurrent())/100f;
  return party.stream().filter(p->p.isSpawned() && !p.isDead() && p.getWorldId()==bot.getWorldId() && p.getInstanceId()==bot.getInstanceId())
   .filter(p->p==bot || Math.abs(p.getZ()-bot.getZ())<=aura.getDistanceZ()*boost
    && PositionUtil.isInRange(bot,p,aura.getDistance()*boost,false)).toList();
 }
 static double payload(SkillTemplate skill,List<Player> party,boolean combat) {
  if(skill==null || skill.getEffects()==null)return 0;
  boolean hp=skill.hasAnyEffect(EffectType.HEAL,EffectType.HEALINSTANT),mp=skill.hasAnyEffect(EffectType.MPHEAL,EffectType.MPHEALINSTANT);
  boolean physical=improves(skill,Set.of(StatEnum.PHYSICAL_ATTACK,StatEnum.PHYSICAL_ACCURACY,StatEnum.PHYSICAL_CRITICAL,StatEnum.ATTACK_SPEED));
  boolean magical=improves(skill,Set.of(StatEnum.BOOST_MAGICAL_SKILL,StatEnum.MAGICAL_ACCURACY,StatEnum.MAGICAL_CRITICAL));
  boolean defense=improves(skill,Set.of(StatEnum.PHYSICAL_DEFENSE,StatEnum.BLOCK,StatEnum.PARRY,StatEnum.EVASION,
   StatEnum.PHYSICAL_CRITICAL_RESIST,StatEnum.MAGICAL_CRITICAL_RESIST,StatEnum.PHYSICAL_CRITICAL_DAMAGE_REDUCE));
  boolean walking=improves(skill,Set.of(StatEnum.SPEED));
  boolean flight=improves(skill,Set.of(StatEnum.FLY_SPEED)) || skill.hasAnyEffect(EffectType.FPHEAL);
  // Flight-only support does not occupy a new slot for an entirely grounded party.
  if(flight && !hp && !mp && !physical && !magical && !defense && !walking && party.stream().noneMatch(Player::isFlying))return 0;
  // Walking-only speed mantras stay reserved for out-of-combat travel, not combat slots.
  if(combat && walking && !hp && !mp && !physical && !magical && !defense && !flight)return 0;
  double value=0;
  if(hp)value+=party.stream().anyMatch(p->PlayerBotHealing.health(p)<65)?5:1;
  if(mp)value+=party.stream().anyMatch(p->PlayerBotDefense.mana(p)<40)?5:1;
  if(physical)value+=Math.min(3,party.stream().filter(p->{var role=roleFor(p.getPlayerClass());return role==Role.TANK || role==Role.MELEE || p.getPlayerClass()==PlayerClass.CHANTER || p.getPlayerClass()==PlayerClass.RANGER;}).count());
  if(magical)value+=Math.min(3,party.stream().filter(p->roleFor(p.getPlayerClass())==Role.HEALER || roleFor(p.getPlayerClass())==Role.RANGED && p.getPlayerClass()!=PlayerClass.RANGER || p.getPlayerClass()==PlayerClass.BARD).count());
  if(defense)value+=party.stream().anyMatch(p->PlayerBotHealing.health(p)<65)?3:1;
  if(walking)value+=!combat && party.stream().anyMatch(p->p.getMoveController().isInMove())?4:1;
  if(flight && party.stream().anyMatch(Player::isFlying))value+=4;
  if(value<=0)return 0;
  // Normalize upstream combat support setup below Aion interrupts, urgent heals and encounters.
  return (combat?PlayerBotEngine.HIGH+6:PlayerBotEngine.NORMAL)+Math.min(6,value);
 }
 /** When mantra slots are full (or conflict), swap a travel mantra for a combat mantra in battle, or vice versa during healthy travel. */
 static SkillTemplate evictForSwap(Player bot,SkillTemplate next,List<Player> party,boolean combat) {
  return evictForSwap(bot,next,party,combat,System.currentTimeMillis());
 }
 static SkillTemplate evictForSwap(Player bot,SkillTemplate next,List<Player> party,boolean combat,long now) {
  if(bot==null || !applies(bot.getPlayerClass()) || !mantra(next) || DataManager.SKILL_DATA==null || party==null || party.isEmpty())return null;
  var active=PlayerBotBuffs.active(bot.getEffectController());
  for(var cur:active)
   if(cur.getSkillId()==next.getSkillId() || next.getStack()!=null && !next.getStack().isEmpty() && next.getStack().equals(cur.getStack()))return null;
  var activeMantras=active.stream().filter(PlayerBotChanter::mantra).toList();
  if(activeMantras.isEmpty())return null;
  boolean flying=party.stream().anyMatch(Player::isFlying);
  if(combat) {
   if(travelOnly(next))return null;
   var nextBuff=linkedPayload(next);
   if(nextBuff==null || payload(nextBuff,party,true)<=0)return null;
   for(var cur:activeMantras) {
    if(next.getConflictId()!=0 && cur.getConflictId()==next.getConflictId())
     return travelOnly(cur) && !(flightOnly(cur) && flying) ? cur : null;
   }
   SkillTemplate fallback=null;
   for(var cur:activeMantras) {
    if(!travelOnly(cur))continue;
    if(flightOnly(cur) && flying)continue;
    if(walkingMantra(cur))return cur;
    if(fallback==null)fallback=cur;
   }
   return fallback;
  }
  if(!walkingMantra(next) || !swapReady(bot,now))return null;
  if(party.stream().noneMatch(p->p.getMoveController()!=null && p.getMoveController().isInMove()))return null;
  if(!party.stream().allMatch(p->!p.isDead() && PlayerBotHealing.health(p)>=85 && PlayerBotDefense.mana(p)>=50))return null;
  if(activeMantras.stream().anyMatch(PlayerBotChanter::walkingMantra))return null;
  for(var cur:activeMantras) {
   if(next.getConflictId()!=0 && cur.getConflictId()==next.getConflictId())
    return !(flightOnly(cur) && flying) ? cur : null;
  }
  if(activeMantras.size()<3)return null;
  // Drop the weakest non-recovery combat mantra first; preserve recovery mantras if alternatives exist.
  SkillTemplate bestDrop=null;double bestScore=Double.POSITIVE_INFINITY;boolean bestRecovery=true;
  for(var cur:activeMantras) {
   if(flightOnly(cur) && flying)continue;
   var buff=linkedPayload(cur);
   boolean rec=buff!=null && buff.hasAnyEffect(EffectType.HEAL,EffectType.HEALINSTANT,EffectType.MPHEAL,EffectType.MPHEALINSTANT);
   double score=buff==null?0:payload(buff,party,false);
   if(bestDrop==null || (bestRecovery && !rec) || (bestRecovery==rec && (score<bestScore || score==bestScore && cur.getSkillId()<bestDrop.getSkillId()))) {
    bestDrop=cur;bestScore=score;bestRecovery=rec;
   }
  }
  return bestDrop;
 }
 static double support(Player bot,PlayerBotSkills.Entry entry,Creature recipient,List<Player> party,boolean combat) {
  return support(bot,PlayerBotService.getInstance().combatRole(bot),entry,recipient,party,combat);
 }
 static double support(Player bot,Role role,PlayerBotSkills.Entry entry,Creature recipient,List<Player> party,boolean combat) {
  if(!applies(bot.getPlayerClass()) || entry.kind()!=SkillKind.BUFF)return Double.NaN;
  var t=entry.template();
  if(!mantra(t)) {
   if(!combat || t==null || t.getEffects()==null)return Double.NaN;
   if(!rageSpellGate(bot,role,t,party))return 0;
   // Non-mantra Chanter combat buffs (DP gating stays enforced by PlayerBotChanter.dpBuffAllowed in PlayerBotSession).
   if(requiresDp(t))return PlayerBotEngine.HIGH+12;
   var tgt=bot.getTarget();
   boolean pvp=tgt instanceof Player tp && bot.isEnemy(tp);
   boolean defensive=t.hasAnyEffect(EffectType.PROTECT,EffectType.SHIELD,EffectType.LIMITEDREDUCEDAMAGE)
    || improves(t,Set.of(StatEnum.PHYSICAL_DEFENSE,StatEnum.MAGICAL_RESIST,StatEnum.BLOCK,StatEnum.PARRY,
     StatEnum.PHYSICAL_CRITICAL_RESIST,StatEnum.MAGICAL_CRITICAL_RESIST));
   if(defensive) {
    boolean pressured=pvp || party.stream().anyMatch(p->!p.isDead() && (PlayerBotHealing.health(p)<75 || p.getAggroList()!=null && p.getAggroList().stream().findAny().isPresent()));
    return pressured ? PlayerBotEngine.HIGH+11 : 0;
   }
   boolean offensive=improves(t,Set.of(StatEnum.PHYSICAL_ATTACK,StatEnum.BOOST_MAGICAL_SKILL,StatEnum.ATTACK_SPEED,
    StatEnum.PHYSICAL_CRITICAL,StatEnum.MAGICAL_CRITICAL));
   if(offensive) {
    if(tgt instanceof Creature enemy && !enemy.isDead() && bot.isEnemy(enemy) && !(enemy instanceof Player) && PlayerBotDefense.health(enemy)<35)return 0;
    return PlayerBotEngine.HIGH+9;
   }
   return Double.NaN;
  }
  if(recipient!=bot)return Double.NaN;
  if(DataManager.SKILL_DATA==null)return 0;
  double best=0;
  for(var effect:t.getEffects().getEffects())if(effect instanceof AuraEffect aura) {
   var nativeBuff=DataManager.SKILL_DATA.getSkillTemplate(aura.getSkillId());
   if(nativeBuff==null || nativeBuff.getEffects()==null)continue;
   var recipients=recipients(bot,aura,party);
   if(!recipients.isEmpty())best=Math.max(best,payload(nativeBuff,recipients,combat));
  }
  return best;
 }
 private PlayerBotChanter() {}
}
