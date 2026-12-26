/* Adapted from pinned mod-playerbots 037c01418b5d01506917a3db9b44fd56ac5f965c:
 * Warlock/Strategy/AfflictionWarlockStrategy.cpp, GenericWarlockStrategy.cpp and
 * WarlockTriggers.cpp, GenericWarlockNonCombatStrategy.cpp and GenericTriggers.cpp.
 * GPL-2.0-or-later; third-party/playerbots/AUTHORS.md.
 * Native learned spell priorities, no-pet preparation and actual buff recipients. */
package com.aionemu.gameserver.services.playerbot;

import java.util.List;
import java.util.ArrayList;
import java.util.Set;
import com.aionemu.gameserver.model.PlayerClass;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Summon;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.stats.container.StatEnum;
import com.aionemu.gameserver.skillengine.effect.EffectType;
import com.aionemu.gameserver.skillengine.effect.SpellAtkDrainInstantEffect;
import com.aionemu.gameserver.skillengine.model.SkillTemplate;
import com.aionemu.gameserver.skillengine.properties.TargetRangeAttribute;
import com.aionemu.gameserver.skillengine.properties.TargetRelationAttribute;
import com.aionemu.gameserver.utils.PositionUtil;

/** Learned spell priorities; never adds skills, spends resources or changes a build. */
final class PlayerBotSpiritmaster {
 static double adapter(Player bot,PlayerBotRules.Role role,PlayerBotSkills.Entry entry,Creature enemy,double fallback) {
  if(!applies(bot.getPlayerClass()))return Double.NaN;
  return switch(PlayerBotSkillAdapters.family(entry.template())) {
   case SERVANT,AREA -> fallback+2;
   case PROC -> "EL_SOULKING".equals(entry.template().getGroup()) && bot.getSummon()==null ? 0 : fallback+1;
   // Cloaking Word also snares the party; autonomous combat never makes that choice for allies.
   case HIDE -> 0;
   default -> Double.NaN;
  };
 }
 // GenericWarlockNonCombatStrategy's no-pet preparation and BuffTrigger's
 // actual aura recipient, adapted to Aion's two-stage spirit orders.
 static boolean idleUseful(Player bot,PlayerBotSkills.Entry entry,Creature recipient,boolean combat) {
  if(!applies(bot.getPlayerClass()))return true;
  var skill=entry.template();
  if(entry.kind()==PlayerBotRules.SkillKind.BUFF && summonPreparation(skill))
   return combat || bot.getSummon()==null;
  if(entry.kind()!=PlayerBotRules.SkillKind.PET_ORDER)return true;
  var pet=bot.getSummon();var actual=PlayerBotSkills.actualTemplate(bot,entry);
  if(pet==null || pet.isDead() || pet.isBeingReleased() || pet.isCasting() || actual==null)return false;
  if(PlayerBotSkills.classify(actual)!=PlayerBotRules.SkillKind.BUFF)return true;
  Creature first=switch(actual.getProperties().getFirstTarget()) {
   case ME -> pet;
   case MYMASTER -> bot;
   default -> recipient;
  };
  // A PC-only area order is cast by the spirit but puts its aura on nearby
  // players. Checking the spirit's aura list would always report it missing,
  // including during combat. A filled native beneficiary must stop recasting
  // in both engines rather than displacing the next useful attack.
  var targets=new ArrayList<Creature>();targets.add(first);
  var result=actual.getProperties().validateEffectedList(targets,first,pet,actual,first.getX(),first.getY(),first.getZ());
  return result.isValid() && targets.stream().anyMatch(target -> !target.isDead() && missingBuff(bot,actual,target));
 }
 static boolean missingBuff(Player bot,SkillTemplate skill,Creature target) {
  return PlayerBotBuffs.canAdd(bot.getPlayerClass(),skill,PlayerBotBuffs.active(target.getEffectController()));
 }
 static boolean summonPreparation(SkillTemplate skill) {
  return skill.getEffects()!=null && skill.getEffects().getEffects().stream().filter(e->e.getChange()!=null)
   .flatMap(e->e.getChange().stream()).anyMatch(c->c.getValue()>0
    && (c.getStat()==StatEnum.BOOST_CASTING_TIME_SUMMON || c.getStat()==StatEnum.BOOST_CASTING_TIME_SUMMONHOMING));
 }
 static boolean applies(PlayerClass pc) { return pc==PlayerClass.SPIRIT_MASTER; }
 static String strategy(PlayerClass pc) {
  return applies(pc) ? "spiritmaster single target" : PlayerBotSorcerer.strategy(pc);
 }
 static boolean restores(SkillTemplate skill, boolean health) {
  return skill.getEffects()!=null && skill.getEffects().getEffects().stream()
   .anyMatch(e -> e instanceof SpellAtkDrainInstantEffect drain
    && (health ? drain.getHpPercent() : drain.getMpPercent())>0);
 }
 static final long SUMMON_COMBAT_BACKOFF_MS = 25_000L;
 static final long SUMMON_IDLE_BACKOFF_MS = 10_000L;
 static boolean canSummon(boolean hasSummon, double mana, boolean recovering, boolean combat, boolean ownerMoving,
                          boolean durableTarget, double targetHealth, long elapsedSinceSummon) {
  if (hasSummon) return false;
  if (!combat) return !ownerMoving && !recovering && mana >= 25 && elapsedSinceSummon >= SUMMON_IDLE_BACKOFF_MS;
  return mana >= 40 && elapsedSinceSummon >= SUMMON_COMBAT_BACKOFF_MS && (durableTarget || targetHealth >= 45);
 }
 static boolean canSummon(Player bot, Creature enemy, boolean combat, boolean ownerMoving, long lastSummonAt, long now) {
  boolean hasSummon = bot.getSummon() != null;
  double mana = PlayerBotDefense.mana(bot);
  boolean recovering = PlayerBotRecoveryIntent.active(bot);
  boolean durable = enemy != null && (enemy instanceof Player || enemy.getLifeStats().getMaxHp() >= bot.getLifeStats().getMaxHp() * 1.5);
  double targetHealth = enemy == null ? 0 : PlayerBotDefense.health(enemy);
  long elapsed = lastSummonAt <= 0 ? Long.MAX_VALUE : Math.max(0, now - lastSummonAt);
  return canSummon(hasSummon, mana, recovering, combat, ownerMoving, durable, targetHealth, elapsed);
 }
 static final Set<String> OBSOLETE_MAGE_CHAIN_STACKS=Set.of("MA_ICEGRAB","MA_FROZENSHOCK","MA_IGNICBURN");
 static boolean isEarthSpirit(SkillTemplate skill) {
  if(skill==null)return false;
  return "EL_SUMMON_EARTHELEMENTAL".equals(skill.getGroup())
   || skill.getStack()!=null && skill.getStack().contains("SUMMON_EARTHELEMENTAL");
 }
 static boolean weakenSpirit(SkillTemplate skill) {
  return skill!=null && ("EL_DIMISSPOLYMORPH".equals(skill.getGroup()) || "EL_DIMISSPOLYMORPH".equals(skill.getStack()));
 }
 /** Suppress obsolete Lv1-7 Mage starter attacks once a Spiritmaster has ascended into its own toolkit. */
 static boolean obsoleteStarter(Player bot,SkillTemplate skill) {
  if(bot==null || skill==null || !applies(bot.getPlayerClass()))return false;
  var account=bot.getAccountData();
  if(account==null || account.getPlayerCommonData()==null)return false;
  String stack=skill.getStack();
  if(stack==null || stack.isBlank())return false;
  int level=account.getPlayerCommonData().getLevel();
  if(OBSOLETE_MAGE_CHAIN_STACKS.contains(stack))return level>=16;
  return "MA_FLAMEBOLT".equals(stack) && level>=22;
 }
 /** Nearby living party players inside a PC-only friendly spirit area order (e.g., Earth Spirit Wall of Protection). */
 static List<Player> petAreaAllies(Summon pet,SkillTemplate actual,List<Player> party) {
  if(pet==null || actual==null || actual.getProperties()==null || party==null || party.isEmpty())return List.of();
  var p=actual.getProperties();
  if(p.getTargetType()!=TargetRangeAttribute.AREA || p.getTargetRelation()!=TargetRelationAttribute.FRIEND)return List.of();
  float radius=Math.max(5,Math.max(p.getEffectiveRange(),p.getEffectiveDist()));
  var result=new ArrayList<Player>();
  for(var ally:party)if(ally!=null && ally.isSpawned() && !ally.isDead()
   && ally.getWorldId()==pet.getWorldId() && ally.getInstanceId()==pet.getInstanceId()
   && PositionUtil.isInRange(pet,ally,radius,false))result.add(ally);
  return result;
 }
 /** Evaluates friendly PC-area spirit orders (Earth Wall of Protection AoE heal+cleanse, Lava Barrier AoE heal). */
 static double petSupportScore(Player bot,Summon pet,PlayerBotSkills.Entry orderEntry,SkillTemplate actual,List<Player> party,boolean combat) {
  var allies=petAreaAllies(pet,actual,party);
  if(allies.isEmpty())return 0;
  var actualEntry=new PlayerBotSkills.Entry(actual,actual.getLvl(),PlayerBotSkills.classify(actual),orderEntry.range());
  double cleanseBest=0;int cleanses=0;
  boolean cleansesDebuffs=actual.hasAnyEffect(EffectType.DISPELDEBUFF,EffectType.DISPELDEBUFFMENTAL,EffectType.DISPELDEBUFFPHYSICAL);
  if(cleansesDebuffs)for(var ally:allies) {
   double s=PlayerBotDispel.score(actualEntry,ally);
   if(s>0){cleanseBest=Math.max(cleanseBest,s);cleanses++;}
  }
  double cleansePriority=cleanses==0 ? 0 : PlayerBotEngine.DISPEL+cleanseBest+Math.min(4,cleanses-1);
  double healBest=0;int injured=0;
  boolean heals=actual.hasAnyEffect(EffectType.HEALINSTANT,EffectType.HEAL,EffectType.CASEHEAL);
  if(heals)for(var ally:allies) {
   double hp=PlayerBotDefense.health(ally);
   if(hp>0 && hp<(combat ? 80 : 85)) {
    boolean underAttack=ally.getAggroList()!=null && ally.getAggroList().stream().findAny().isPresent();
    double h=PlayerBotRules.healPriority(hp,underAttack);
    if(h>0){healBest=Math.max(healBest,h);injured++;}
   }
  }
  double healPriority=injured==0 ? 0 : healBest+Math.min(6,Math.max(0,injured-1)*2.0);
  return Math.max(cleansePriority,healPriority);
 }
 static double summonPriority(int skillLevel, boolean combat) {
  double tier = Math.min(2.5, Math.max(0, skillLevel) / 5.0);
  // Keep summoning below MP recovery and emergency heals so a low-mana Spiritmaster never drains itself dry.
  return (combat ? 24 : 36) + tier;
 }
 /** Prefer Earth Spirit once learned (Lv16+) for tankiness and Wall of Protection AoE heal+cleanse. */
 static double summonPriority(SkillTemplate skill, boolean combat) {
  double base = summonPriority(skill == null ? 0 : skill.getLvl(), combat);
  return isEarthSpirit(skill) ? base + 2.0 : base;
 }
 static boolean allowPetTaunt(Player bot, PlayerBotRules.Role role, Creature target, List<Player> party) {
  if (target == null || bot.getSummon() == null || target.getTarget() == bot.getSummon()) return false;
  if (role == PlayerBotRules.Role.TANK) return target.getTarget() != bot;
  if (party == null || party.size() <= 1) return true;
  var holder = target.getTarget();
  if (holder == bot) return PlayerBotDefense.health(bot) < 75;
  if (holder instanceof Player ally && party.contains(ally)) {
   if (PlayerBotRules.roleFor(ally.getPlayerClass()) == PlayerBotRules.Role.TANK) return false;
   if (!ally.isPlayerBot() && PlayerBotDefense.health(ally) >= 45) return false;
   return PlayerBotDefense.health(ally) < 60;
  }
  return false;
 }
 static double band(SkillTemplate skill, boolean chain, boolean refresh, boolean vulnerability,
                    double health, double mana, double targetHealth, double fitness) {
  double tie=Math.clamp(Double.isFinite(fitness)?fitness:0,0,7)/100;
  if(chain)return 25+tie;
  // Life Tap's resource-recovery purpose maps to learned Aion damage+recovery,
  // not invented HP spending, a WoW spell ID or a free MP grant.
  if(health<65 && restores(skill,true) || mana<40 && restores(skill,false))return 22+tie;
  if(vulnerability)return 19+tie;
  if(refresh)return 18+tie;
  if(!PlayerBotOffense.instant(skill))return 0;
  // Weaken Spirit unlocks Ritual Push (25+ chain) and hits hard on a 12s CD; fire off cooldown once DoTs are rolling.
  if(weakenSpirit(skill))return 17.5+tie;
  // No fabricated Drain Soul execute multiplier: direct native recovery damage
  // is merely preferred when finishing, after native usefulness/affordability.
  if(targetHealth<25 && (restores(skill,true)||restores(skill,false)))return 16.5+tie;
  // Prefer instant and cooldown Spiritmaster nukes over slow zero-cooldown Bolt filler.
  if(skill.getDuration()<=0)return 12+tie;
  if(skill.getCooldown()>0)return (skill.getDuration()<1500 ? 10 : 9)+tie;
  return 5.2+tie;
 }
 static double damage(Player bot,PlayerBotSkills.Entry entry,Creature target,
                      List<PlayerBotOffense.Active> effects,double fitness) {
  var actual=PlayerBotSkills.actualTemplate(bot,entry);if(actual==null)return 0;
  if(obsoleteStarter(bot,actual))return 0;
  double targetHealth=PlayerBotDefense.health(target);
  boolean chain=PlayerBotSkills.followUp(entry)&&PlayerBotSkills.chainAvailable(bot,entry);
  boolean periodic=PlayerBotOffense.periodic(actual);
  boolean refresh=periodic && PlayerBotOffense.refresh(actual,entry.level(),effects,targetHealth);
  // SM DoTs (Erosion, Chain of Earth, Cyclone of Wrath, Infernal Pain, Sandblaster) carry an instant initial hit;
  // do not recast them early to clip ticks unless executing a low-HP target or finishing an active chain.
  if(periodic && !refresh && !chain && (targetHealth>=25 || !PlayerBotOffense.instant(actual)))return 0;
  boolean vulnerability=PlayerBotSorcerer.vulnerability(actual)
   && effects.stream().noneMatch(e->PlayerBotSorcerer.sameFamily(actual,e.skill()));
  return band(actual,chain,refresh,
   vulnerability,PlayerBotDefense.health(bot),PlayerBotDefense.mana(bot),targetHealth,fitness);
 }
 private PlayerBotSpiritmaster() {}
}
