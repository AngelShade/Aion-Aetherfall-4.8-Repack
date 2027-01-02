package com.aionemu.gameserver.services.playerbot;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.model.TaskId;
import com.aionemu.gameserver.model.gameobjects.*;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.templates.item.*;
import com.aionemu.gameserver.model.stats.container.StatEnum;
import com.aionemu.gameserver.restrictions.PlayerRestrictions;
import com.aionemu.gameserver.services.item.ItemFactory;
import com.aionemu.gameserver.services.trade.EconomyPrices;
import com.aionemu.gameserver.model.gameobjects.Persistable.PersistentState;
import com.aionemu.gameserver.skillengine.SkillEngine;
import com.aionemu.gameserver.skillengine.effect.*;
import com.aionemu.gameserver.skillengine.model.*;
import com.aionemu.gameserver.skillengine.properties.FirstTargetAttribute;

/** Native consumable effects and finite supplies for dedicated generated actors only. */
public final class PlayerBotSupplies {
 static final int RESURRECT_OTHER_STONE = 164000010, SELF_REZ_STONE = 161000003;
 private static final Map<Integer,Long> NEXT=new ConcurrentHashMap<>();
 private static final Set<Integer> DREDGION_PROVISIONED=ConcurrentHashMap.newKeySet();
 static boolean hasStat(SkillTemplate skill,StatEnum stat) {
  return skill!=null && skill.getEffects()!=null && skill.getEffects().getEffects().stream()
   .filter(StatupEffect.class::isInstance)
   .anyMatch(e->e.getChange()!=null && e.getChange().stream().anyMatch(c->c.getStat()==stat));
 }
 static int dredgionBuffRank(Player bot,SkillTemplate skill) {
  if(hasStat(skill,StatEnum.SPEED))return 0;
  var role=PlayerBotService.getInstance().combatRole(bot);
  boolean preferAttack=physical(bot) && (PlayerBotChanter.dpsMode(bot,role,PlayerBotTeams.members(bot))
   || role!=PlayerBotRules.Role.HEALER && role!=PlayerBotRules.Role.SUPPORT);
  if(hasStat(skill,preferAttack?StatEnum.ATTACK_SPEED:StatEnum.BOOST_CASTING_TIME))return 1;
  return 2;
 }
 static SkillTemplate skill(ItemTemplate item) {
  var actions=item.getActions();if(actions==null || actions.getItemActions().size()!=1 || actions.getSkillUseAction()==null)return null;
  return DataManager.SKILL_DATA.getSkillTemplate(actions.getSkillUseAction().getSkillId());
 }
 static boolean safe(SkillTemplate skill) {
  if(skill==null || skill.isPassive() || skill.isToggle() || skill.getProperties()==null || skill.getProperties().getFirstTarget()!=FirstTargetAttribute.ME
   || skill.getEffects()==null || skill.getEffects().getEffects().isEmpty())return false;
  return skill.getEffects().getEffects().stream().allMatch(e->e.getValue()>=0 && (e instanceof HealEffect || e instanceof HealInstantEffect || e instanceof ProcHealInstantEffect || e instanceof MPHealEffect || e instanceof MPHealInstantEffect || e instanceof ProcMPHealInstantEffect
   || e instanceof DispelDebuffEffect || e instanceof DispelDebuffMentalEffect || e instanceof DispelDebuffPhysicalEffect
   || e instanceof StatupEffect && e.getChange()!=null && e.getChange().stream().allMatch(c->c.getStat()!=null && beneficial(c.getStat(),c.getValue()+c.getDelta()*skill.getLvl()))));
 }
 static boolean beneficial(StatEnum stat,int value){return value!=0 && (stat.getSign()<0 ? value<0 : value>0);}
 static boolean physical(Player bot) {
  var equipment=bot.getEquipment();
  var weapon=equipment!=null ? equipment.getMainHandWeapon() : null;
  return weapon!=null ? !Set.of("ORB","SPELLBOOK","HARP","GUN","CANNON","KEYBLADE").contains(weapon.getItemTemplate().getItemGroup().name())
   : Set.of("WARRIOR","GLADIATOR","TEMPLAR","SCOUT","ASSASSIN","RANGER","CHANTER").contains(bot.getPlayerClass().name());
 }
 static double buffScore(Player bot,SkillTemplate skill) {
  return buffScore(bot,PlayerBotService.getInstance().combatRole(bot),skill);
 }
 static double buffScore(Player bot,PlayerBotRules.Role role,SkillTemplate skill) {
  if(!safe(skill))return 0;boolean physical=physical(bot),inDredgion=PlayerBotDredgion.aboard(bot);
  boolean chanterDps=PlayerBotChanter.dpsMode(bot,role,PlayerBotTeams.members(bot));double score=0;
  for(var e:skill.getEffects().getEffects())if(e instanceof StatupEffect)for(var c:e.getChange()) {
   String stat=c.getStat().name();int value=c.getValue()+c.getDelta()*skill.getLvl();if(!beneficial(c.getStat(),value))continue;
   double weight=Set.of("MAXHP","MAXMP","REGEN_HP","REGEN_MP","SPEED","PHYSICAL_DEFENSE","MAGICAL_DEFEND","MAGICAL_RESIST","PHYSICAL_CRITICAL_RESIST","MAGICAL_CRITICAL_RESIST","FIRE_RESISTANCE","WATER_RESISTANCE","WIND_RESISTANCE","EARTH_RESISTANCE").contains(stat) ? 1 : 0;
   if(inDredgion && "SPEED".equals(stat))weight=4;
   if(physical && Set.of("PHYSICAL_ATTACK","PHYSICAL_CRITICAL","PHYSICAL_ACCURACY","ATTACK_SPEED").contains(stat))weight=3;
   if(chanterDps && "ATTACK_SPEED".equals(stat))weight=4;
   if(!physical && Set.of("BOOST_MAGICAL_SKILL","MAGICAL_CRITICAL","MAGICAL_ACCURACY","BOOST_CASTING_TIME").contains(stat))weight=3;
   if(!chanterDps && (role==PlayerBotRules.Role.HEALER || role==PlayerBotRules.Role.SUPPORT) && Set.of("HEAL_BOOST","MAXMP","REGEN_MP","BOOST_CASTING_TIME").contains(stat))weight=4;
   if(role==PlayerBotRules.Role.TANK && Set.of("PHYSICAL_DEFENSE","MAGICAL_DEFEND","BLOCK","PARRY","MAXHP","BOOST_HATE").contains(stat))weight=4;
   score+=weight*Math.log1p(Math.abs(value));
  }
  return score;
 }
 static boolean available(Player bot,ItemTemplate t) {
  int min=t.getRequiredLevel(bot.getPlayerClass()),max=t.getMaxLevelRestrict(bot.getPlayerClass());var limits=t.getUseLimits();
  return t.isClassSpecific(bot.getPlayerClass()) && min>=0 && min<=bot.getLevel() && (max==0 || max>=bot.getLevel())
   && (t.getRace()==com.aionemu.gameserver.model.Race.PC_ALL || t.getRace()==bot.getRace())
   && (limits.getGenderPermitted()==null || limits.getGenderPermitted()==bot.getGender()) && safe(skill(t));
 }
 static boolean buffFree(Player bot,SkillTemplate skill) {
  return PlayerBotBuffs.canAdd(bot.getPlayerClass(),skill,PlayerBotBuffs.active(bot.getEffectController()));
 }
 static boolean needed(Player bot,SkillTemplate skill) {
  var owner=com.aionemu.gameserver.world.World.getInstance().getPlayer(bot.getPlayerBotOwnerId());
  return needed(bot,skill,bot.getController().isInCombat() || owner!=null && owner.getController().isInCombat());
 }
 static boolean needed(Player bot,SkillTemplate skill,boolean combat) {
  if(!safe(skill) || bot.isDead())return false;
  double hp=100.0*bot.getLifeStats().getCurrentHp()/Math.max(1,bot.getLifeStats().getMaxHp()),mp=100.0*bot.getLifeStats().getCurrentMp()/Math.max(1,bot.getLifeStats().getMaxMp());
  boolean recovery=skill.hasAnyEffect(EffectType.HEAL,EffectType.HEALINSTANT,EffectType.PROCHEALINSTANT) && hp<(combat ? 25 : PlayerBotRecoveryPolicy.healthLimit(PlayerBotRecoveryIntent.active(bot),false))
   || skill.hasAnyEffect(EffectType.MPHEAL,EffectType.MPHEALINSTANT,EffectType.PROCMPHEALINSTANT) && mp<PlayerBotRecoveryPolicy.manaLimit(PlayerBotRecoveryIntent.active(bot),combat)
   || skill.hasAnyEffect(EffectType.DISPELDEBUFF,EffectType.DISPELDEBUFFMENTAL,EffectType.DISPELDEBUFFPHYSICAL)
    && bot.getEffectController().getAbnormalEffects().stream().anyMatch(e->e.getSkillTemplate().getTargetSlot()==SkillTargetSlot.DEBUFF);
  if(recovery)return buffFree(bot,skill);
  return !combat && hp>=55 && mp>=35 && buffScore(bot,skill)>0 && buffFree(bot,skill);
 }
 static boolean restoresHp(Item item) {
  var s=item==null?null:skill(item.getItemTemplate());
  return s!=null && s.hasAnyEffect(EffectType.HEAL,EffectType.HEALINSTANT,EffectType.PROCHEALINSTANT);
 }
 static boolean restoresMp(Item item) {
  var s=item==null?null:skill(item.getItemTemplate());
  return s!=null && s.hasAnyEffect(EffectType.MPHEAL,EffectType.MPHEALINSTANT,EffectType.PROCMPHEALINSTANT);
 }
 static double triggerPriority(boolean combat,double hp,double mp,boolean restoresHp,boolean restoresMp) {
  if(restoresHp && hp<30)return PlayerBotEngine.EMERGENCY+4;
  if(restoresMp && mp<15)return PlayerBotEngine.EMERGENCY+2;
  if(restoresMp && combat && mp<40)return PlayerBotEngine.MOVE+9;
  return PlayerBotEngine.HIGH+4;
 }
 /** Returns the highest urgency boost for a recovery/cure potion that can actually remove an active urgent debuff. */
 static double urgentSelfCleanse(Player bot,Item item) {
  if(bot==null || item==null || bot.getEffectController()==null)return 0;
  var s=skill(item.getItemTemplate());
  if(s==null || s.getEffects()==null || !s.hasAnyEffect(EffectType.DISPELDEBUFF,EffectType.DISPELDEBUFFMENTAL,EffectType.DISPELDEBUFFPHYSICAL))return 0;
  var action=item.getItemTemplate().getActions()!=null ? item.getItemTemplate().getActions().getSkillUseAction() : null;
  int level=action!=null ? action.getLevel() : s.getLvl();
  double best=0;
  for(var effect:bot.getEffectController().getAbnormalEffects()) {
   if(effect.getRemainingTimeMillis()<=500)continue;
   var debuff=effect.getSkillTemplate();if(debuff==null || debuff.getTargetSlot()!=SkillTargetSlot.DEBUFF)continue;
   boolean removable=s.getEffects().getEffects().stream().filter(AbstractDispelEffect.class::isInstance)
    .map(AbstractDispelEffect.class::cast).anyMatch(d->d.canDispelDebuff(effect,level));
   if(!removable)continue;
   if(debuff.hasAnyEffect(EffectType.SILENCE,EffectType.DISEASE,EffectType.FEAR,EffectType.SLEEP,EffectType.PARALYZE))
    best=Math.max(best,PlayerBotEngine.EMERGENCY+3);
   else if(debuff.hasAnyEffect(EffectType.BLIND,EffectType.BIND,EffectType.ROOT,EffectType.SNARE))
    best=Math.max(best,PlayerBotEngine.MOVE+9);
  }
  return best;
 }
 static double triggerPriority(Player bot,Item item,boolean combat,double hp,double mp) {
  double base=triggerPriority(combat,hp,mp,restoresHp(item),restoresMp(item));
  return combat ? Math.max(base,urgentSelfCleanse(bot,item)) : base;
 }
 static int categoryTier(String category) {
  return switch(category) {
   case "mp","hp" -> 0;
   case "mp-regen","hp-regen" -> 1;
   case "cleanse" -> 2;
   default -> 3;
  };
 }
 static boolean adequatePotency(double heldPotency,double bestPotency) {
  return bestPotency<=0 || heldPotency>=bestPotency*0.75;
 }
 static double priority(Player bot,Item item) {
  var s=skill(item.getItemTemplate());return (s.hasAnyEffect(EffectType.HEAL,EffectType.HEALINSTANT,EffectType.PROCHEALINSTANT,EffectType.MPHEAL,EffectType.MPHEALINSTANT,EffectType.PROCMPHEALINSTANT,EffectType.DISPELDEBUFF,EffectType.DISPELDEBUFFMENTAL,EffectType.DISPELDEBUFFPHYSICAL) ? 1000 : 0)
   +buffScore(bot,s)+item.getItemTemplate().getLevel();
 }
 static List<Item> candidates(Player bot) { return candidates(bot,true); }
 static List<Item> candidates(Player bot,boolean combat) {
  provision(bot);
  return bot.getInventory().getItems().stream().filter(i->!i.isEquipped() && i.getItemCount()>0 && !bot.hasCooldown(i) && available(bot,i.getItemTemplate()) && needed(bot,skill(i.getItemTemplate()),combat))
   .sorted(Comparator.<Item>comparingDouble(i->priority(bot,i)).reversed().thenComparingInt(Item::getItemId)).toList();
 }
 static boolean use(Player bot,Item item) { return use(bot,item,true); }
 static boolean use(Player bot,Item item,boolean combat) {
  synchronized(bot.getMoveController()) {
  if(bot.isDead() || bot.isCasting() || bot.getController().hasScheduledTask(TaskId.ITEM_USE) || item!=bot.getInventory().getItemByObjId(item.getObjectId())
   || bot.hasCooldown(item) || !available(bot,item.getItemTemplate()) || !needed(bot,skill(item.getItemTemplate()),combat) || !PlayerRestrictions.canUseItem(bot,item,bot))return false;
  var old=bot.getTarget();bot.setTarget(bot);
  try {
   // Cast-time item admission reads movement. Stop and stand before native validation.
   bot.getMoveController().abortMove();
   if(bot.isInState(com.aionemu.gameserver.model.gameobjects.state.CreatureState.RESTING)) {
    bot.unsetState(com.aionemu.gameserver.model.gameobjects.state.CreatureState.RESTING);
    com.aionemu.gameserver.utils.PacketSendUtility.broadcastPacketAndReceive(bot,new com.aionemu.gameserver.network.aion.serverpackets.SM_EMOTION(bot,com.aionemu.gameserver.model.EmotionType.STAND));
   }
   var action=item.getItemTemplate().getActions().getSkillUseAction();if(!action.canAct(bot,item,null))return false;
   var nativeSkill=SkillEngine.getInstance().getSkill(bot,action.getSkillId(),action.getLevel(),bot,item.getItemTemplate());if(nativeSkill==null)return false;
   bot.getMoveController().abortMove();bot.getObserveController().notifyItemuseObservers(item);nativeSkill.setItemObjectId(item.getObjectId());
   nativeSkill.setClientHitTime(Math.max(0,Math.round(DataManager.MOTION_DATA.calculateAnimationTimeUntilFirstHit(bot,nativeSkill))));return nativeSkill.useSkill();
  }finally{bot.setTarget(old);}
  }
 }
 static String category(Player bot,ItemTemplate t) {
  var s=skill(t);if(!available(bot,t))return "";
  if(s.hasAnyEffect(EffectType.HEAL))return "hp-regen";
  if(s.hasAnyEffect(EffectType.MPHEAL))return "mp-regen";
  if(s.hasAnyEffect(EffectType.HEALINSTANT,EffectType.PROCHEALINSTANT))return "hp";
  if(s.hasAnyEffect(EffectType.MPHEALINSTANT,EffectType.PROCMPHEALINSTANT))return "mp";
  if(s.hasAnyEffect(EffectType.DISPELDEBUFF,EffectType.DISPELDEBUFFMENTAL,EffectType.DISPELDEBUFFPHYSICAL))return "cleanse";
  if(buffScore(bot,s)<=0)return "";
  return "buff:"+(s.getConflictId()!=0 ? "conflict:"+s.getConflictId() : s.getStack()!=null && !s.getStack().isEmpty() ? "stack:"+s.getStack() : "cooldown:"+s.getCooldownId());
 }
 /** Loaded once after static data; never rescan the full item database for every world actor. */
 private static final class Catalog {
  static final List<ItemTemplate> ITEMS=DataManager.ITEM_DATA.getItemTemplates().stream().filter(t->
   PlayerBotSupplyCatalog.ordinary(t) && t.getItemType()==ItemType.NORMAL && t.getItemSlot()==0 && t.getAcquisition()==null
   && !t.hasAreaRestriction() && !t.hasWorldRestrictions() && t.getExpireTime()==0 && t.getExtraInventoryId()<=0
   && t.getUseLimits().getMinRank()<=1 && t.getUseLimits().getGuildLevelPermitted()==0 && t.getActions()!=null
   && t.getActions().getSkillUseAction()!=null && t.getActions().getSkillUseAction().getMapId()==0 && safe(skill(t))).toList();
 }
 static void provision(Player bot) {
  boolean inDredgion=PlayerBotDredgion.aboard(bot);
  if(!inDredgion)DREDGION_PROVISIONED.remove(bot.getObjectId());
  if(!(PlayerBotTemporary.managed(bot) || PlayerBotPopulationManager.global(bot)) || bot.isDead() || bot.isCasting() || bot.getController().isInCombat())return;
  boolean firstDredgionProvision=inDredgion && DREDGION_PROVISIONED.add(bot.getObjectId());
  long now=System.currentTimeMillis();if(!firstDredgionProvision && now<NEXT.getOrDefault(bot.getObjectId(),0L))return;NEXT.put(bot.getObjectId(),now+60000);
  provisionReagents(bot);
  provisionResurrectionStones(bot);
  var best=new TreeMap<String,ItemTemplate>();
  for(var t:Catalog.ITEMS) {
   if(t.getLevel()>bot.getLevel())continue;
   String category=category(bot,t);if(category.isEmpty())continue;
   var old=best.get(category);double value=potency(bot,t),before=old==null ? -1 : potency(bot,old);
   if(old==null || value>before || value==before && t.getTemplateId()<old.getTemplateId())best.put(category,t);
  }
  int buffs=0;
  var plan=new ArrayList<>(best.entrySet());
  // Provision core HP/MP recovery before buffs so buffs or raw HP values cannot starve MP potions.
  // Inside Dredgion, prioritize run-speed and role-matched attack/cast-speed scrolls ahead of other buffs.
  plan.sort(Comparator.<Map.Entry<String,ItemTemplate>>comparingInt(e->categoryTier(e.getKey()))
   .thenComparing(e->e.getKey().equals("mp")||e.getKey().equals("mp-regen")?0:1)
   .thenComparingInt(e->inDredgion && e.getKey().startsWith("buff:")?dredgionBuffRank(bot,skill(e.getValue())):0)
   .thenComparing(Comparator.<Map.Entry<String,ItemTemplate>>comparingDouble(e->potency(bot,e.getValue())).reversed())
   .thenComparing(Map.Entry::getKey));
  // Pass 1: secure a small essential recovery floor across MP/HP before filling full stacks or buffs.
  var refilled=new HashSet<String>();
  for(var entry:plan) {
   if(categoryTier(entry.getKey())>1)break;
   var t=entry.getValue();
   long adequate=adequateCount(bot,entry.getKey(),t);
   if(adequate>=5)continue;
   refilled.add(entry.getKey());
   long existing=bot.getInventory().getItemCountByItemId(t.getTemplateId());
   long count=Math.min(t.getMaxStackCount(),5-existing);
   if(count>0 && !bot.getInventory().isFull())replenish(bot,t,count);
   if((entry.getKey().equals("mp") || entry.getKey().equals("hp")) && adequateCount(bot,entry.getKey(),t)==0
    && !hasOtherRecovery(bot,entry.getKey(),t) && !bot.getInventory().isFull()) {
    provisionEmergencyRation(bot,t,5);
   }
  }
  // Pass 2: top up full Kinah-paid stacks (for categories that needed refilling) and up to 5 buff categories.
  for(var entry:plan) {
   if(entry.getKey().startsWith("buff:") && ++buffs>5)continue;
   var t=entry.getValue();long desired=entry.getKey().startsWith("buff:") ? 10 : 20;
   if(!refilled.contains(entry.getKey()) && adequateCount(bot,entry.getKey(),t)>=5)continue;
   long existing=bot.getInventory().getItemCountByItemId(t.getTemplateId());long count=Math.min(t.getMaxStackCount(),desired-existing);if(count<=0 || bot.getInventory().isFull())continue;
   replenish(bot,t,count);
  }
 }
 private static long adequateCount(Player bot,String category,ItemTemplate best) {
  double bestPotency=potency(bot,best);
  return bot.getInventory().getItems().stream()
   .filter(i->category(bot,i.getItemTemplate()).equals(category) && adequatePotency(potency(bot,i.getItemTemplate()),bestPotency))
   .mapToLong(Item::getItemCount).sum();
 }
 private static boolean hasOtherRecovery(Player bot,String category,ItemTemplate best) {
  if(!category.equals("mp"))return false;
  double bestPotency=potency(bot,best);
  return bot.getInventory().getItems().stream()
   .anyMatch(i->i.getItemCount()>0 && restoresMp(i) && adequatePotency(potency(bot,i.getItemTemplate()),bestPotency));
 }
 private static void provisionEmergencyRation(Player bot,ItemTemplate template,int amount) {
  var service=PlayerBotService.getInstance();var session=service.currentActor(bot);
  if(session==null || !service.current(session) || session.closing() || !(session.generated() || session.world()))return;
  var care=PlayerBotQuestSync.state(session);
  if(care.dailyBudget<=0)return;
  String today=java.time.LocalDate.now().toString();
  long spent=today.equals(care.spentDay)?care.spent:0;
  long unit=Math.max(1,EconomyPrices.replacement(template));
  if(affordableCount(unit,1,PlayerBotCare.allowance(bot.getInventory().getKinah(),care.reserve,care.dailyBudget,spent))>0)return;
  var item=ItemFactory.newItem(template.getTemplateId(),Math.min(template.getMaxStackCount(),amount));
  if(item==null)return;
  item.setSoulBound(true);PlayerBotSupplyCatalog.record(bot,item);
  bot.getInventory().onLoadHandler(item);bot.getInventory().setPersistentState(PersistentState.UPDATE_REQUIRED);
 }
 private static void provisionReagents(Player bot) {
  var costs=new TreeMap<Integer,Integer>();
  for(var entry:PlayerBotSkills.read(bot)) {
   var skill=entry.template();
   if((entry.kind()!=PlayerBotRules.SkillKind.HEAL && entry.kind()!=PlayerBotRules.SkillKind.MANA) || !safe(skill) || skill.getActions()==null)continue;
   for(var action:skill.getActions().getActions())if(action instanceof com.aionemu.gameserver.skillengine.action.ItemUseAction cost && cost.getCount()>0)
    costs.merge(cost.getItemId(),cost.getCount(),Math::max);
  }
  for(var cost:costs.entrySet()) {
   var t=DataManager.ITEM_DATA.getItemTemplate(cost.getKey());
   if(t==null || !PlayerBotSupplyCatalog.ordinary(t) || t.getItemType()!=ItemType.NORMAL || t.getItemSlot()!=0 || t.getActions()!=null
    || t.getAcquisition()!=null || t.hasAreaRestriction() || t.hasWorldRestrictions() || t.getExpireTime()!=0 || t.getExtraInventoryId()>0
    || t.getLevel()>bot.getLevel() || !t.isClassSpecific(bot.getPlayerClass())
    || t.getUseLimits().getMinRank()>1 || t.getUseLimits().getGuildLevelPermitted()>0
    || t.getUseLimits().getGenderPermitted()!=null && t.getUseLimits().getGenderPermitted()!=bot.getGender()
    || t.getRace()!=com.aionemu.gameserver.model.Race.PC_ALL && t.getRace()!=bot.getRace())continue;
   long existing=bot.getInventory().getItemCountByItemId(t.getTemplateId());if(existing>=5L*cost.getValue())continue;
   long count=Math.min(t.getMaxStackCount(),20L*cost.getValue())-existing;if(count<=0 || bot.getInventory().isFull())continue;
   replenish(bot,t,count);
  }
 }
 private static void provisionResurrectionStones(Player bot) {
  if(DataManager.ITEM_DATA==null || bot.getInventory()==null || bot.getLevel()<10)return;
  boolean autonomousWorld=PlayerBotPopulationManager.global(bot) && bot.getPlayerBotOwnerId()==0;
  for(int[] spec:new int[][]{{RESURRECT_OTHER_STONE,10,3},{SELF_REZ_STONE,3,1}}) {
   int itemId=spec[0],desired=spec[1],minField=spec[2];
   var t=DataManager.ITEM_DATA.getItemTemplate(itemId);if(t==null)continue;
   long existing=bot.getInventory().getItemCountByItemId(itemId);
   if(existing<minField && !bot.getInventory().isFull())replenish(bot,t,desired-existing);
   if(autonomousWorld && bot.getInventory().getItemCountByItemId(itemId)==0 && !bot.getInventory().isFull()) {
    var session=PlayerBotService.getInstance().currentActor(bot);
    if(session!=null && PlayerBotService.getInstance().current(session) && !session.closing() && session.world()) {
     var item=ItemFactory.newItem(itemId,minField);
     if(item!=null) {
      item.setSoulBound(true);PlayerBotSupplyCatalog.record(bot,item);
      bot.getInventory().onLoadHandler(item);bot.getInventory().setPersistentState(PersistentState.UPDATE_REQUIRED);
     }
    }
   }
  }
 }
 static Player resurrectionStoneTarget(Player bot,List<Player> support,boolean combat) {
  if(bot==null || DataManager.ITEM_DATA==null || bot.getInventory()==null || bot.isDead() || bot.isCasting() || bot.getController().hasScheduledTask(TaskId.ITEM_USE) || support==null || support.isEmpty())return null;
  if(combat && com.aionemu.gameserver.services.dynamicevents.DynamicEventService.eventOf(bot)==null)return null;
  provision(bot);
  var stone=bot.getInventory().getFirstItemByItemId(RESURRECT_OTHER_STONE);
  if(stone==null || stone.getItemCount()<=0 || bot.hasCooldown(stone))return null;
  boolean publicWarden=PlayerBotRoadDuty.publicWarden(bot);
  Player best=null;double bestScore=Double.NEGATIVE_INFINITY;
  for(Player p:support) {
   if(p==null || p==bot || !p.isDead() || p.getResStatus() || !PlayerBotSupport.eligible(bot,p))continue;
   if(publicWarden && !p.isPlayerBot())continue;
   if(PlayerBotService.getInstance().isReserved(bot,p,PlayerBotRules.SkillKind.RESURRECT))continue;
   if(!com.aionemu.gameserver.utils.PositionUtil.isInRange(bot,p,35) || !com.aionemu.gameserver.world.geo.GeoService.getInstance().canSee(bot,p))continue;
   double score=(PlayerBotRoadDuty.publicWarden(p) ? 200 : 100)-com.aionemu.gameserver.utils.PositionUtil.getDistance(bot,p);
   if(score>bestScore){bestScore=score;best=p;}
  }
  return best;
 }
 static boolean useResurrectionStone(Player bot,Player target) {
  if(bot==null || target==null || bot==target || bot.isDead() || !target.isDead() || target.getResStatus())return false;
  synchronized(bot.getMoveController()) {
   var stone=bot.getInventory().getFirstItemByItemId(RESURRECT_OTHER_STONE);
   if(stone==null || stone.getItemCount()<=0 || bot.isCasting() || bot.getController().hasScheduledTask(TaskId.ITEM_USE)
    || bot.hasCooldown(stone) || !PlayerBotSupport.eligible(bot,target)
    || PlayerBotService.getInstance().isReserved(bot,target,PlayerBotRules.SkillKind.RESURRECT)
    || !PlayerRestrictions.canUseItem(bot,stone,target))return false;
   var old=bot.getTarget();bot.setTarget(target);
   try {
    bot.getMoveController().abortMove();
    if(bot.isInState(com.aionemu.gameserver.model.gameobjects.state.CreatureState.RESTING)) {
     bot.unsetState(com.aionemu.gameserver.model.gameobjects.state.CreatureState.RESTING);
     com.aionemu.gameserver.utils.PacketSendUtility.broadcastPacketAndReceive(bot,new com.aionemu.gameserver.network.aion.serverpackets.SM_EMOTION(bot,com.aionemu.gameserver.model.EmotionType.STAND));
    }
    var action=stone.getItemTemplate().getActions()!=null ? stone.getItemTemplate().getActions().getSkillUseAction() : null;
    if(action==null || !action.canActOn(bot,stone,null,target))return false;
    var nativeSkill=SkillEngine.getInstance().getSkill(bot,action.getSkillId(),action.getLevel(),target,stone.getItemTemplate());
    if(nativeSkill==null)return false;
    PlayerBotService.getInstance().reserve(bot,target,PlayerBotRules.SkillKind.RESURRECT,System.currentTimeMillis()+7000);
    bot.getMoveController().abortMove();bot.getObserveController().notifyItemuseObservers(stone);nativeSkill.setItemObjectId(stone.getObjectId());
    nativeSkill.setClientHitTime(Math.max(0,Math.round(DataManager.MOTION_DATA.calculateAnimationTimeUntilFirstHit(bot,nativeSkill))));
    return nativeSkill.useSkill();
   }finally{bot.setTarget(old);}
  }
 }
 static long affordableCount(long unit,long requested,long allowance) {
  return unit<=0 || requested<=0 || allowance<=0?0:Math.min(requested,allowance/unit);
 }
 static void supplyBalance(Item money,long total) {
  if(money==null || total<0)throw new IllegalArgumentException("Supply payment requires a native funded wallet");
  money.setItemCount(total); // Keep UPDATE_REQUIRED (or NEW) until the native inventory checkpoint commits.
 }
 /** Existing remote supply service, now paid at native replacement retail. Its wallet,
  * protected stock and spending record join the same normal native checkpoint. */
 private static void replenish(Player bot,ItemTemplate template,long requested) {
  var service=PlayerBotService.getInstance();var session=service.currentActor(bot);
  if(session==null || !service.current(session) || session.closing() || !(session.generated() || session.world()) || bot.getInventory().isFull())return;
  var care=PlayerBotQuestSync.state(session);String today=java.time.LocalDate.now().toString();
  long spent=today.equals(care.spentDay)?care.spent:0;
  long unit=Math.max(1,EconomyPrices.replacement(template));
  long count=affordableCount(unit,requested,PlayerBotCare.allowance(bot.getInventory().getKinah(),care.reserve,care.dailyBudget,spent));
  if(count<=0)return;
  long cost=Math.multiplyExact(unit,count),before=bot.getInventory().getKinah(),oldSpent=care.spent;String oldDay=care.spentDay;
  var policy=PlayerBotGearPolicy.state(session);var item=ItemFactory.newItem(template.getTemplateId(),count);if(item==null)return;
  try {
   item.setSoulBound(true);PlayerBotSupplyCatalog.record(bot,item);
   care.spent=Math.addExact(spent,cost);care.spentDay=today;care.save();
   supplyBalance(bot.getInventory().getKinahItem(),before-cost);
   bot.getInventory().onLoadHandler(item);bot.getInventory().setPersistentState(PersistentState.UPDATE_REQUIRED);
  }catch(RuntimeException error) {
   try {
    if(bot.getInventory().getItemByObjId(item.getObjectId())==item)bot.getInventory().remove(item);
    var money=bot.getInventory().getKinahItem();if(money!=null)supplyBalance(money,before);
    care.spent=oldSpent;care.spentDay=oldDay;care.save();policy.generated.remove(item.getObjectId());policy.save();
    com.aionemu.gameserver.utils.idfactory.IDFactory.getInstance().releaseId(item.getObjectId());
   }catch(RuntimeException restore) {
    error.addSuppressed(restore);com.aionemu.gameserver.dao.InventoryDAO.quarantineMarketInventory(bot.getObjectId());session.markClosing();
   }
   throw error;
  }
 }
 static double potency(Player bot,ItemTemplate t) {
  var s=skill(t);double value=buffScore(bot,s);for(var e:s.getEffects().getEffects())value+=Math.max(0,e.getValue()+e.getDelta()*s.getLvl());return value+t.getLevel()*.01;
 }
 static void close(Player bot){NEXT.remove(bot.getObjectId());DREDGION_PROVISIONED.remove(bot.getObjectId());}
 private PlayerBotSupplies() {}
}
