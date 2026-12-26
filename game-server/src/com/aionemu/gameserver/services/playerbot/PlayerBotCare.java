/* Item-use ordering and budgeted vendor purchases adapted from mod-playerbots
 * ItemUsageValue.cpp and BuyAction.cpp, revision 037c01418b5d01506917a3db9b44fd56ac5f965c.
 * GPL-2.0-or-later. Attribution: third-party/playerbots/AUTHORS.md.
 * Aion extraction/enchantment actions and the protective policy are local adapters. */
package com.aionemu.gameserver.services.playerbot;

import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.configs.main.PlayerBotEconomyConfig;
import com.aionemu.gameserver.configs.main.RatesConfig;
import com.aionemu.gameserver.model.PlayerClass;
import com.aionemu.gameserver.model.TaskId;
import com.aionemu.gameserver.model.enchants.EnchantmentStone;
import com.aionemu.gameserver.model.gameobjects.*;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.items.ManaStone;
import com.aionemu.gameserver.model.stats.container.StatEnum;
import com.aionemu.gameserver.model.templates.item.*;
import com.aionemu.gameserver.model.templates.item.actions.*;
import com.aionemu.gameserver.model.templates.item.enums.ItemGroup;
import com.aionemu.gameserver.model.templates.tradelist.TradeNpcType;
import com.aionemu.gameserver.model.trade.TradeList;
import com.aionemu.gameserver.restrictions.PlayerRestrictions;
import com.aionemu.gameserver.services.DialogService;
import com.aionemu.gameserver.services.EnchantService;
import com.aionemu.gameserver.services.playerbot.PlayerBotRules.Role;
import com.aionemu.gameserver.services.trade.EconomyPrices;
import com.aionemu.gameserver.model.gameobjects.player.Rates;
import com.aionemu.gameserver.services.TradeService;
import com.aionemu.gameserver.utils.ChatUtil;
import com.aionemu.gameserver.utils.PositionUtil;
import com.aionemu.gameserver.world.geo.GeoService;
import static com.aionemu.gameserver.services.playerbot.PlayerBotEngine.*;

final class PlayerBotCare {
 enum PendingKind { ENCHANT, SOCKET, EXTRACT }
 record Purchase(Npc npc,int item,long price) {}
 record Pending(Item target,int level,PendingKind kind,Item stone,long count,boolean fusion) {}
 record SocketTarget(Item item,boolean fusion,boolean special) {}
 private static final Map<Integer,Pending> PENDING=new ConcurrentHashMap<>();
 private static final Map<Integer,Long> NEXT=new ConcurrentHashMap<>();
 private static final Set<Integer> BACKGROUND_ADMITTED=ConcurrentHashMap.newKeySet();
 private static final java.util.concurrent.atomic.AtomicLong ENHANCE_ATTEMPTS=new java.util.concurrent.atomic.AtomicLong(),SUCCESSES=new java.util.concurrent.atomic.AtomicLong(),BOUGHT=new java.util.concurrent.atomic.AtomicLong(),SOCKET_ATTEMPTS=new java.util.concurrent.atomic.AtomicLong(),SOCKET_SUCCESSES=new java.util.concurrent.atomic.AtomicLong();
 private static long backgroundSecond;private static int backgroundTurns;
 static String stats(){return "enhance attempts="+ENHANCE_ATTEMPTS.get()+", successes="+SUCCESSES.get()+", stones bought="+BOUGHT.get()+", sockets="+SOCKET_ATTEMPTS.get()+"/"+SOCKET_SUCCESSES.get();}
 static void bought(long count){BOUGHT.addAndGet(count);}
 static boolean enabled(PlayerBotSession session){return PlayerBotEconomyConfig.ENHANCE_ENABLED && (session.autonomous()?PlayerBotEconomyConfig.ECONOMY_ENABLED && PlayerBotEconomyConfig.ENHANCE_WORLD:PlayerBotQuestSync.state(session).enchant);}
 static boolean manastonesEnabled(PlayerBotSession session){return enabled(session) && PlayerBotEconomyConfig.ENHANCE_MANASTONES;}
 static long computeEnhanceBudget(long currentBudget,long kinah,long spent,long reserved,int percent,boolean newDay) {
  long safeKinah=Math.max(0,kinah),safeSpent=Math.max(0,spent);
  long base=safeSpent>Long.MAX_VALUE-safeKinah?Long.MAX_VALUE:safeKinah+safeSpent;
  long computed=PlayerBotMarket.budget(base,reserved,percent,Long.MAX_VALUE);
  return newDay?computed:Math.max(Math.max(0,currentBudget),computed);
 }
 static long stoneAllowance(PlayerBotSession session) {
  var s=PlayerBotQuestSync.state(session);String day=LocalDate.now().toString();
  boolean newDay=!s.enhanceDay.equals(day);long spent=newDay?0:s.enhanceSpent;
  long reserved=Math.max(s.reserve,PlayerBotMarket.reserve(session.bot().getLevel(),PlayerBotEconomyConfig.MARKET_RESERVE_KINAH));
  long updated=computeEnhanceBudget(s.enhanceBudget,session.bot().getInventory().getKinah(),spent,reserved,PlayerBotEconomyConfig.ENHANCE_BUDGET_PERCENT,newDay);
  if(newDay || updated!=s.enhanceBudget) {s.enhanceDay=day;s.enhanceSpent=spent;s.enhanceBudget=updated;s.save();}
  return Math.max(0,s.enhanceBudget-s.enhanceSpent);
 }
 static boolean needsMarket(PlayerBotSession session) {
  if(session==null || session.autonomous() || !enabled(session) || stoneAllowance(session)<=0)return false;
  var bot=session.bot();Item target=enhancementTarget(session);
  if(target!=null && bestStone(bot,target)==null)return true;
  if(!manastonesEnabled(session))return false;
  var role=session.combatRole();
  return manastoneTargets(session).stream().anyMatch(st->bestManastone(bot,role,st)==null);
 }
 static void stoneSpent(PlayerBotSession session,long cost){var s=PlayerBotQuestSync.state(session);s.enhanceSpent=Math.max(0,s.enhanceSpent+cost);s.save();}
 static boolean dormantDue(PlayerBotSession session,long now){
  if(!session.autonomous() || !PlayerBotEconomyConfig.ECONOMY_ENABLED || !PlayerBotEconomyConfig.ENHANCE_ENABLED || !PlayerBotEconomyConfig.ENHANCE_WORLD)return false;
  int id=session.bot().getObjectId();if(BACKGROUND_ADMITTED.contains(id))return true;
  Long next=NEXT.get(id);if(next==null){NEXT.put(id,now+Math.max(60,PlayerBotEconomyConfig.PROFESSIONS_BACKGROUND_INTERVAL_SECONDS)*1000L+Math.floorMod(id,60000));return false;} // first check waits one spread interval
  if(now<next || !backgroundSlot(now))return false;BACKGROUND_ADMITTED.add(id);return true;
 }
 static synchronized boolean backgroundSlot(long now){if(backgroundSecond!=now/1000){backgroundSecond=now/1000;backgroundTurns=0;}return backgroundTurns++<Math.max(1,PlayerBotEconomyConfig.PROFESSIONS_BACKGROUND_TURNS_PER_SECOND);}
 static boolean background(PlayerBotSession session,long now) {
  if(!dormantDue(session,now) || !BACKGROUND_ADMITTED.remove(session.bot().getObjectId()))return false;
  NEXT.put(session.bot().getObjectId(),now+Math.max(60,PlayerBotEconomyConfig.PROFESSIONS_BACKGROUND_INTERVAL_SECONDS)*1000L);
  var bot=session.bot();if(!enabled(session) || session.closing() || bot.isDead() || bot.isCasting() || bot.isLooting() || bot.getController().isInCombat() || bot.getController().hasScheduledTask(TaskId.ITEM_USE))return false;
  Item target=enhancementTarget(session);
  if(target!=null) {
   Item held=bestStone(bot,target);if(held!=null)return backgroundAttempt(bot,held,target);
  }
  Role role=session.combatRole();
  for(var socketTarget:manastoneTargets(session)) {
   Item heldMs=bestManastone(bot,role,socketTarget);
   if(heldMs!=null)return backgroundSocketAttempt(bot,role,heldMs,socketTarget);
  }
  // Use the same bounded native extraction path offscreen, without scheduling an animation.
  if(target!=null) {
   Item unused=unused(session);
   if(unused!=null)for(var tool:bot.getInventory().getItems()) {var action=extract(tool.getItemTemplate());if(action!=null && PlayerRestrictions.canUseItem(bot,tool) && action.canAct(bot,tool,unused))return EnchantService.breakItem(bot,unused,tool);}
  }
  if(target==null && manastoneTargets(session).isEmpty())return false;
  return PlayerBotMarket.idle(session,true);
 }
 /** Native final gate, roll, consumption and outcome; only the offscreen animation is omitted. */
 static boolean backgroundAttempt(Player bot,Item stone,Item target) {
  var action=stone.getItemTemplate().getActions()==null?null:stone.getItemTemplate().getActions().getEnchantAction();
  if(!stone(stone.getItemTemplate(),target) || action==null || !PlayerRestrictions.canUseItem(bot,stone) || !action.canAct(bot,stone,target)
   || bot.getInventory().getItemByObjId(stone.getObjectId())!=stone || !target.isEquipped() && bot.getInventory().getItemByObjId(target.getObjectId())!=target)return false;
  int level=target.getEnchantLevel();long count=stone.getItemCount();boolean success=EnchantService.enchantItem(bot,stone,target,null);
  bot.startCooldown(stone);EnchantService.enchantItemAct(bot,stone,target,null,level,success);
  if(stone.getItemCount()<count || bot.getInventory().getItemByObjId(stone.getObjectId())==null){ENHANCE_ATTEMPTS.incrementAndGet();if(success)SUCCESSES.incrementAndGet();return true;}return false;
 }
 /** Native final gate, roll, consumption and stat update for offscreen manastone socketing. */
 static boolean backgroundSocketAttempt(Player bot,Role role,Item stone,SocketTarget target) {
  if(stone==null || target==null || manastoneSlotsFree(target.item(),target.fusion(),target.special())<=0)return false;
  var action=stone.getItemTemplate().getActions()==null?null:stone.getItemTemplate().getActions().getEnchantAction();
  if(!manastoneFits(bot,role,stone.getItemTemplate(),target) || action==null || !PlayerRestrictions.canUseItem(bot,stone) || !action.canAct(bot,stone,target.item())
   || bot.getInventory().getItemByObjId(stone.getObjectId())!=stone || !target.item().isEquipped() && bot.getInventory().getItemByObjId(target.item().getObjectId())!=target.item())return false;
  int targetWeapon=target.fusion()?2:1;long count=stone.getItemCount();
  boolean success=EnchantService.socketManastone(bot,stone,target.item(),null,targetWeapon);
  bot.startCooldown(stone);EnchantService.socketManastoneAct(bot,stone,target.item(),null,targetWeapon,success);
  if(stone.getItemCount()<count || bot.getInventory().getItemByObjId(stone.getObjectId())==null){SOCKET_ATTEMPTS.incrementAndGet();if(success)SOCKET_SUCCESSES.incrementAndGet();return true;}return false;
 }
 static void close(PlayerBotSession session){PENDING.remove(session.bot().getObjectId());NEXT.remove(session.bot().getObjectId());BACKGROUND_ADMITTED.remove(session.bot().getObjectId());}
 static long allowance(long money,long reserve,long budget,long spent) {
  if(money<0 || reserve<0 || budget<0 || spent<0)return 0;
  return Math.max(0,Math.min(money-Math.max(reserve,money/4),Math.max(0,budget-spent)));
 }
 static boolean disposable(Item item,boolean protectedItem,boolean upgrade,boolean questItem,boolean futureItem) {
  ItemTemplate t=item.getItemTemplate();
  return !protectedItem && !upgrade && !questItem && !futureItem && !item.isEquipped() && (t.isArmor() || t.isWeapon())
   && t.getItemQuality()!=null && t.getItemQuality().getQualityId()>=ItemQuality.COMMON.getQualityId()
   && t.getItemQuality().getQualityId()<=ItemQuality.LEGEND.getQualityId()
   && item.getFusionedItemId()==0 && item.getItemStonesSize()==0 && item.getGodStoneId()==0 && item.getIdianStone()==null
   && !item.isAmplified() && item.isIdentified() && !item.isSkinnedItem();
 }
 static boolean target(Item item) {
  var t=item.getItemTemplate();return item.isEquipped() && !t.isNoEnchant() && t.getTemplateId()/1000000<120
   && item.getEnchantLevel()<Math.min(Math.clamp(PlayerBotEconomyConfig.ENHANCE_TARGET_LEVEL,0,255),item.isAmplified()?255:item.getMaxEnchantLevel())
   && (t.getMaxEnchantLevel()>0 || t.canExceedEnchant());
 }
 static boolean stone(ItemTemplate template,Item target) {
  if(template==null || template.getItemGroup()!=ItemGroup.ENCHANTMENT)return false;
  try{var grade=EnchantmentStone.getByItemId(template.getTemplateId());return !target.isAmplified() || grade==EnchantmentStone.OMEGA;}
  catch(IllegalArgumentException unknown){return false;}
 }
 static double stoneEfficiency(Player bot,ItemTemplate stone,Item target) {
  return Math.max(0,EnchantService.enchantChance(target.getItemTemplate(),target.getEnchantLevel(),target.isAmplified(),EnchantmentStone.getByItemId(stone.getTemplateId()),Rates.get(bot,RatesConfig.ENCHANTMENT_STONE_BASE_CHANCES),Rates.get(bot,RatesConfig.ENCHANTMENT_STONE_AMPLIFIED_CHANCES)))/Math.max(1,EconomyPrices.anchor(stone));
 }
 static Item bestStone(Player bot,Item target) {
  var held=bot.getInventory().getItems().stream().filter(i->stone(i.getItemTemplate(),target) && i.getItemTemplate().getActions()!=null && i.getItemTemplate().getActions().getEnchantAction()!=null)
   .filter(i->PlayerRestrictions.canUseItem(bot,i) && i.getItemTemplate().getActions().getEnchantAction().canAct(bot,i,target)).toList();
  boolean normal=held.stream().anyMatch(i->EnchantmentStone.getByItemId(i.getItemId())!=EnchantmentStone.OMEGA);
  return held.stream().filter(i->!normal || EnchantmentStone.getByItemId(i.getItemId())!=EnchantmentStone.OMEGA)
   .max(Comparator.<Item>comparingDouble(i->stoneEfficiency(bot,i.getItemTemplate(),target)).thenComparingInt(i->-i.getItemId())).orElse(null);
 }
 private static volatile List<ItemTemplate> MARKET_STONES;
 static ItemTemplate marketStone(Player bot,Item target) {
  var all=MARKET_STONES;
  if(all==null){all=DataManager.ITEM_DATA.getItemTemplates().stream().filter(t->t.getItemGroup()==ItemGroup.ENCHANTMENT && com.aionemu.gameserver.services.CentralMarketService.eligible(t) && t.getActions()!=null && t.getActions().getEnchantAction()!=null).toList();MARKET_STONES=all;}
  var choices=all.stream().filter(t->stone(t,target)).toList();boolean normal=choices.stream().anyMatch(t->EnchantmentStone.getByItemId(t.getTemplateId())!=EnchantmentStone.OMEGA);
  return choices.stream().filter(t->!normal || EnchantmentStone.getByItemId(t.getTemplateId())!=EnchantmentStone.OMEGA)
   .max(Comparator.<ItemTemplate>comparingDouble(t->stoneEfficiency(bot,t,target)).thenComparingInt(t->-t.getTemplateId())).orElse(null);
 }
 static Item enhancementTarget(PlayerBotSession session){return enabled(session)?session.bot().getEquipment().getEquippedItems().stream().filter(PlayerBotCare::target).min(Comparator.comparingInt((Item i)->i.getItemTemplate().isWeapon()?i.getEnchantLevel()-5:i.getEnchantLevel()).thenComparingInt(Item::getEnchantLevel).thenComparingInt(Item::getObjectId)).orElse(null):null;}
 static int manastoneSlotsFree(Item item,boolean fusion,boolean special) {
  if(item==null || !item.isIdentified())return 0;
  var t=fusion?item.getFusionedItemTemplate():item.getItemTemplate();
  if(t==null || t.getTemplateId()/1000000>=120 || (!t.isWeapon() && !t.isArmor()))return 0;
  int max=item.getSockets(fusion);if(max<=0)return 0;
  int specialCap=Math.min(max,Math.max(0,t.getSpecialSlots()));
  int specialUsed=0,normalUsed=0;
  for(ManaStone ms:fusion?item.getFusionStones():item.getItemStones()) {
   var st=DataManager.ITEM_DATA.getItemTemplate(ms.getItemId());
   if(st!=null && st.getItemGroup()==ItemGroup.SPECIAL_MANASTONE)specialUsed++;else normalUsed++;
  }
  return special?Math.max(0,specialCap-specialUsed):Math.max(0,(max-specialCap)-normalUsed);
 }
 static List<SocketTarget> manastoneTargets(PlayerBotSession session) {
  if(!manastonesEnabled(session))return List.of();
  var items=session.bot().getEquipment().getEquippedItems().stream()
   .filter(i->i.isIdentified() && i.getItemTemplate().getTemplateId()/1000000<120 && (i.getItemTemplate().isWeapon() || i.getItemTemplate().isArmor()))
   .sorted(Comparator.comparingInt((Item i)->i.getItemTemplate().isWeapon()?0:1).thenComparingInt(i->i.getItemStonesSize()+i.getFusionStonesSize()).thenComparingInt(Item::getObjectId)).toList();
  var result=new ArrayList<SocketTarget>();
  for(Item item:items) {
   if(manastoneSlotsFree(item,false,false)>0)result.add(new SocketTarget(item,false,false));
   if(manastoneSlotsFree(item,false,true)>0)result.add(new SocketTarget(item,false,true));
   if(item.hasFusionedItem()) {
    if(manastoneSlotsFree(item,true,false)>0)result.add(new SocketTarget(item,true,false));
    if(manastoneSlotsFree(item,true,true)>0)result.add(new SocketTarget(item,true,true));
   }
  }
  return result;
 }
 private static double manastoneWeight(StatEnum stat,Role role,boolean magical,PlayerBotStigmaBuilds.GearStrategy gear) {
  if(stat==null)return 0;
  double base=switch(role) {
   case TANK -> switch(stat.name()) {
    case "PHYSICAL_ATTACK" -> 3.6;
    case "PHYSICAL_CRITICAL" -> 1.15;
    case "BLOCK","PARRY" -> 0.85;
    case "MAGICAL_RESIST" -> 1.2;
    case "PHYSICAL_ACCURACY" -> 0.55;
    case "MAXHP" -> 0.25;
    default -> 0;
   };
   case HEALER -> switch(stat.name()) {
    case "HEAL_BOOST" -> 3.0;
    case "MAGICAL_RESIST" -> 1.1;
    case "MAGICAL_ACCURACY" -> 0.9;
    case "BOOST_MAGICAL_SKILL","MAGICAL_ATTACK" -> 0.85;
    case "MAXHP" -> 0.24;
    case "MAXMP" -> 0.08;
    default -> 0;
   };
   default -> magical ? switch(stat.name()) {
    case "BOOST_MAGICAL_SKILL","MAGICAL_ATTACK" -> 1.1;
    case "MAGICAL_ACCURACY","MAGICAL_CRITICAL" -> 1.5;
    case "MAXHP" -> 0.08;
    default -> 0;
   } : switch(stat.name()) {
    case "PHYSICAL_ATTACK" -> 4.5;
    case "PHYSICAL_CRITICAL" -> 1.4;
    case "PHYSICAL_ACCURACY" -> 0.65;
    case "MAXHP" -> 0.08;
    default -> 0;
   };
  };
  if(base>0 && gear!=null && gear.weight(stat,-1)>0)base*=1.25;
  return base;
 }
 static double manastoneScore(Player bot,Role role,ItemTemplate template) {
  if(template==null || template.getModifiers()==null || template.getModifiers().isEmpty())return 0;
  PlayerClass pc=bot.getPlayerClass();Role effective=role==null?PlayerBotRules.roleFor(pc):role;
  boolean magical=effective==Role.HEALER || Set.of(PlayerClass.PRIEST,PlayerClass.CLERIC,PlayerClass.MAGE,PlayerClass.SORCERER,
   PlayerClass.SPIRIT_MASTER,PlayerClass.ENGINEER,PlayerClass.GUNNER,PlayerClass.RIDER,PlayerClass.ARTIST,PlayerClass.BARD).contains(pc);
  var build=PlayerBotGearPolicy.stigmaBuild(bot);var gear=build==null?null:build.gear();
  double score=0;
  for(var mod:template.getModifiers()) {
   if(mod.hasConditions() || mod.getValue()<=0)continue;
   double w=manastoneWeight(mod.getName(),effective,magical,gear);
   if(w>0)score+=mod.getValue()*w;
  }
  return score;
 }
 private static boolean supplement(EnchantItemAction action){return action.getMinLevel()>0 || action.getMaxLevel()>0 || action.getChance()>0 || action.isManastoneOnly();}
 static boolean manastoneFits(Player bot,Role role,ItemTemplate stone,SocketTarget target) {
  if(stone==null || target==null || stone.getTemplateId()/1000000!=167)return false;
  if(stone.getItemGroup()!=(target.special()?ItemGroup.SPECIAL_MANASTONE:ItemGroup.MANASTONE))return false;
  var action=stone.getActions()==null?null:stone.getActions().getEnchantAction();
  if(action==null || supplement(action))return false;
  var itemT=target.fusion()?target.item().getFusionedItemTemplate():target.item().getItemTemplate();
  if(itemT==null)return false;
  int slotLevel=(int)(10*Math.ceil((itemT.getLevel()+10)/10d));
  return stone.getLevel()<=slotLevel && manastoneScore(bot,role,stone)>0;
 }
 static Item bestManastone(Player bot,Role role,SocketTarget target) {
  if(bot==null || target==null || manastoneSlotsFree(target.item(),target.fusion(),target.special())<=0)return null;
  return bot.getInventory().getItems().stream()
   .filter(i->manastoneFits(bot,role,i.getItemTemplate(),target) && PlayerRestrictions.canUseItem(bot,i) && i.getItemTemplate().getActions().getEnchantAction().canAct(bot,i,target.item()))
   .max(Comparator.<Item>comparingDouble(i->manastoneScore(bot,role,i.getItemTemplate())).thenComparingInt(i->i.getItemTemplate().getLevel()).thenComparingInt(i->-i.getItemId())).orElse(null);
 }
 private static volatile List<ItemTemplate> MARKET_MANASTONES;
 static ItemTemplate marketManastone(Player bot,Role role,SocketTarget target) {
  if(bot==null || target==null || manastoneSlotsFree(target.item(),target.fusion(),target.special())<=0)return null;
  var all=MARKET_MANASTONES;
  if(all==null) {
   all=DataManager.ITEM_DATA.getItemTemplates().stream()
    .filter(t->(t.getItemGroup()==ItemGroup.MANASTONE || t.getItemGroup()==ItemGroup.SPECIAL_MANASTONE)
     && t.getTemplateId()/1000000==167 && com.aionemu.gameserver.services.CentralMarketService.eligible(t)
     && t.getActions()!=null && t.getActions().getEnchantAction()!=null && !supplement(t.getActions().getEnchantAction()))
    .toList();
   MARKET_MANASTONES=all;
  }
  var candidates=all.stream().filter(t->manastoneFits(bot,role,t,target)).toList();
  if(candidates.isEmpty())return null;
  double maxScore=candidates.stream().mapToDouble(t->manastoneScore(bot,role,t)).max().orElse(0);
  double floor=maxScore>=12?maxScore*0.6:0;
  return candidates.stream().filter(t->manastoneScore(bot,role,t)>=floor)
   .max(Comparator.<ItemTemplate>comparingDouble(t->manastoneScore(bot,role,t)/Math.max(1,EconomyPrices.anchor(t))).thenComparingDouble(t->manastoneScore(bot,role,t)).thenComparingInt(t->-t.getTemplateId())).orElse(null);
 }
 private static Item unused(PlayerBotSession session) {var bot=session.bot();var s=PlayerBotQuestSync.state(session);
  Set<Integer> upgrades=new HashSet<>();for(var upgrade:PlayerBotEquipment.upgrades(bot,session.combatRole()))upgrades.add(upgrade.item().getObjectId());
  return bot.getInventory().getItems().stream().filter(i->i.getEnchantLevel()==0 && i.getTempering()==0 && !PlayerBotGearPolicy.goal(bot,i.getItemTemplate()) && !PlayerBotQuestMaterials.protectedItem(session,i.getItemId())
   && disposable(i,s.protectedItems.contains(i.getObjectId()) || PlayerBotGearPolicy.generated(bot,i) || PlayerBotGearPolicy.referenced(bot,i) || PlayerBotRoadMerchants.merchandise(bot,i),upgrades.contains(i.getObjectId()),questItem(bot,i.getItemId()),i.getItemTemplate().getRequiredLevel(bot.getPlayerClass())>bot.getLevel())).findFirst().orElse(null);
 }
 static AbstractItemAction extract(ItemTemplate template) {
  if(template.getActions()==null)return null;
  return template.getActions().getItemActions().stream().filter(a->a instanceof ExtractAction).findFirst().orElse(null);
 }
 static Trigger trigger(PlayerBotSession session,PlayerBotNavigation navigation) {
  return trigger(session,navigation,true);
 }
 static Trigger trigger(PlayerBotSession session,PlayerBotNavigation navigation,boolean canWalk) {
  Action action=new Action(){
   public String name(){return "equipment care";}
   public boolean isUseful(){return available(session);}
   public boolean isPossible(){return available(session);}
   public boolean execute(){return perform(session,navigation,canWalk);}
  };
  return new Trigger(()->available(session),action,()->DEFAULT+2);
 }
 private static boolean available(PlayerBotSession session) {
  var bot=session.bot();var owner=session.owner();var s=PlayerBotQuestSync.state(session);
  return (enabled(session) || s.salvage) && !session.closing() && !bot.isDead() && !bot.isFlying() && !owner.isFlying()
   && !bot.isCasting() && !bot.isLooting() && !bot.getController().hasScheduledTask(TaskId.ITEM_USE)
   && !bot.getController().isInCombat() && !owner.getController().isInCombat() && !owner.getMoveController().isInMove()
   && !PlayerBotQuestSync.returning(session) && System.currentTimeMillis()>=NEXT.getOrDefault(bot.getObjectId(),0L)
   && PlayerBotEquipment.upgrades(bot,session.combatRole()).isEmpty();
 }
 static void observe(PlayerBotSession session) {
  Player bot=session.bot();var pending=PENDING.get(bot.getObjectId());
  if(pending==null || bot.getController().hasScheduledTask(TaskId.ITEM_USE))return;
  PENDING.remove(bot.getObjectId());
  if(pending.kind()==PendingKind.ENCHANT && session.autonomous() && (pending.stone().getItemCount()<pending.count() || bot.getInventory().getItemByObjId(pending.stone().getObjectId())==null)){ENHANCE_ATTEMPTS.incrementAndGet();if(pending.target().getEnchantLevel()>pending.level())SUCCESSES.incrementAndGet();}
  if(pending.kind()==PendingKind.SOCKET && session.autonomous() && (pending.stone().getItemCount()<pending.count() || bot.getInventory().getItemByObjId(pending.stone().getObjectId())==null)){
   SOCKET_ATTEMPTS.incrementAndGet();
   int nowSockets=pending.fusion()?pending.target().getFusionStonesSize():pending.target().getItemStonesSize();
   if(nowSockets>pending.level())SOCKET_SUCCESSES.incrementAndGet();
  }
  if(pending.kind()==PendingKind.EXTRACT) {
   boolean removed=bot.getInventory().getItemByObjId(pending.target().getObjectId())==null;
   PlayerBotQuestSync.notice(bot,removed ? "I extracted unused "+ChatUtil.item(pending.target().getItemId())+" into enchantment stones." : "Extraction was interrupted; I kept the item.","care-result",0);
  }else if(pending.kind()==PendingKind.SOCKET) {
   int nowSockets=pending.fusion()?pending.target().getFusionStonesSize():pending.target().getItemStonesSize();
   PlayerBotQuestSync.notice(bot,"Manastone socketing finished for "+ChatUtil.item(pending.target().getItemId())
    +(nowSockets>pending.level() ? "." : " (the native attempt failed or was interrupted)."),"care-result",0);
  }else PlayerBotQuestSync.notice(bot,"Enchantment finished for "+ChatUtil.item(pending.target().getItemId())+": +"+pending.target().getEnchantLevel()
   +(pending.target().getEnchantLevel()>pending.level() ? "." : " (the native attempt failed or was interrupted)."),"care-result",0);
 }
 private static boolean perform(PlayerBotSession session,PlayerBotNavigation navigation,boolean canWalk) {
  if(!available(session))return false;
  Player bot=session.bot();var s=PlayerBotQuestSync.state(session);
  String day=LocalDate.now().toString();if(!s.spentDay.equals(day)){s.spentDay=day;s.spent=0;s.save();}
  Item armor=enhancementTarget(session);
  if(armor!=null) {
   Item stone=bestStone(bot,armor);
   if(stone!=null) {
    var action=stone.getItemTemplate().getActions()==null ? null : stone.getItemTemplate().getActions().getEnchantAction();
    if(action!=null && PlayerRestrictions.canUseItem(bot,stone) && action.canAct(bot,stone,armor)) {
     navigation.stop();bot.getObserveController().notifyItemuseObservers(stone);
     PENDING.put(bot.getObjectId(),new Pending(armor,armor.getEnchantLevel(),PendingKind.ENCHANT,stone,stone.getItemCount(),false));
     NEXT.put(bot.getObjectId(),System.currentTimeMillis()+5000);action.act(bot,stone,armor);
     PlayerBotQuestSync.notice(bot,"I am enchanting "+ChatUtil.item(armor.getItemId())+" with my own stone. Native success/failure rules apply.","care-start",0);return true;
    }
   }
  }
  Role role=session.combatRole();
  for(var socketTarget:manastoneTargets(session)) {
   Item ms=bestManastone(bot,role,socketTarget);
   if(ms!=null) {
    var action=ms.getItemTemplate().getActions()==null ? null : ms.getItemTemplate().getActions().getEnchantAction();
    if(action!=null && PlayerRestrictions.canUseItem(bot,ms) && action.canAct(bot,ms,socketTarget.item())) {
     navigation.stop();bot.getObserveController().notifyItemuseObservers(ms);
     int before=socketTarget.fusion()?socketTarget.item().getFusionStonesSize():socketTarget.item().getItemStonesSize();
     PENDING.put(bot.getObjectId(),new Pending(socketTarget.item(),before,PendingKind.SOCKET,ms,ms.getItemCount(),socketTarget.fusion()));
     NEXT.put(bot.getObjectId(),System.currentTimeMillis()+3000);action.act(bot,ms,socketTarget.item(),null,socketTarget.fusion()?2:1);
     PlayerBotQuestSync.notice(bot,"I am socketing "+ChatUtil.item(ms.getItemId())+" into "+ChatUtil.item(socketTarget.item().getItemId())+". Native success/failure rules apply.","care-start",0);return true;
    }
   }
  }
  Item unused=s.salvage || session.autonomous() && armor!=null ? unused(session) : null;
  if(unused!=null) {
   Item tool=bot.getInventory().getItems().stream().filter(i->extract(i.getItemTemplate())!=null).findFirst().orElse(null);
   if(tool!=null) {
    var action=extract(tool.getItemTemplate());
    if(PlayerRestrictions.canUseItem(bot,tool) && action.canAct(bot,tool,unused)) {
     navigation.stop();bot.getObserveController().notifyItemuseObservers(tool);PENDING.put(bot.getObjectId(),new Pending(unused,0,PendingKind.EXTRACT,null,0,false));
     NEXT.put(bot.getObjectId(),System.currentTimeMillis()+10000);action.act(bot,tool,unused);return true;
    }
   }
  }
  Item neededArmor=armor;
  Purchase purchase=findPurchase(session,neededArmor,unused!=null);
  if(purchase!=null) {
   if(!PositionUtil.isInTalkRange(bot,purchase.npc()) || !GeoService.getInstance().canSee(bot,purchase.npc())){if(!canWalk){NEXT.put(bot.getObjectId(),System.currentTimeMillis()+10000);return false;}return navigation.approach(purchase.npc(),2);}
   if(!available(session) || !DialogService.isInteractionAllowed(bot,purchase.npc()))return false;
   long balance=bot.getInventory().getKinah(),allowed=allowance(balance,s.reserve,s.dailyBudget,s.spent);
   boolean buyingStone=armor!=null && stone(DataManager.ITEM_DATA.getItemTemplate(purchase.item()),armor);
   if(buyingStone)allowed=Math.min(allowed,stoneAllowance(session));
   if(purchase.price()<=0 || purchase.price()>allowed)return false;
   TradeList list=new TradeList(purchase.npc().getObjectId());list.addItem(purchase.item(),1);
   var template=DataManager.TRADE_LIST_DATA.getTradeListTemplate(purchase.npc().getNpcId());
   if(!list.calculateBuyListPrice(bot,template.getSellPriceRate()) || list.getRequiredKinah()>allowed || list.getRequiredKinah()!=purchase.price())return false;
   if(buyingStone)stoneSpent(session,purchase.price());
   s.spent+=purchase.price();s.save(); // book the bounded spend before changing inventory
   boolean success=false;
   try{success=TradeService.performBuyFromShop(purchase.npc(),bot,list);return success;}
   finally {
    s.spent-=purchase.price();s.spent+=Math.max(0,balance-bot.getInventory().getKinah());s.save();NEXT.put(bot.getObjectId(),System.currentTimeMillis()+5000);
    if(buyingStone){if(success)bought(1);else stoneSpent(session,-purchase.price());}
    if(success){PlayerBotQuestSync.notice(bot,"I bought "+ChatUtil.item(purchase.item())+" for "+purchase.price()+" of my own Kinah.","care-buy",0);PlayerBotQuestSync.returnToOwner(bot);}
   }
  }
  NEXT.put(bot.getObjectId(),System.currentTimeMillis()+10000);return false;
 }
 private static Purchase findPurchase(PlayerBotSession session,Item armor,boolean needTool) {
  Player owner=session.owner(),bot=session.bot();var s=PlayerBotQuestSync.state(session);List<Purchase> choices=new ArrayList<>();
  long allowed=allowance(bot.getInventory().getKinah(),s.reserve,s.dailyBudget,s.spent);
  owner.getKnownList().forEachNpc(npc->{
   if(npc.isDead() || !npc.isSpawned() || bot.isEnemy(npc) || npc.getWorldId()!=bot.getWorldId() || npc.getInstanceId()!=bot.getInstanceId()
    || !PositionUtil.isInRange(owner,npc,40) || !DialogService.isInteractionAllowed(bot,npc))return;
   var catalog=DataManager.TRADE_LIST_DATA.getTradeListTemplate(npc.getNpcId());if(catalog==null || catalog.getTradeNpcType()!=TradeNpcType.NORMAL)return;
   for(var tab:catalog.getTradeTablist()) {
    var goods=DataManager.GOODSLIST_DATA.getGoodsListById(tab.getId());
    if(goods==null || goods.getItemIdList()==null || goods.getLegionLevel()>(bot.getLegion()==null ? 0 : bot.getLegion().getLegionLevel()))continue;
    for(int id:goods.getItemIdList()) {
     var template=DataManager.ITEM_DATA.getItemTemplate(id);
     if(template==null || template.getAcquisition()!=null || !(armor!=null && stone(template,armor) || needTool && extract(template)!=null)
      || bot.getInventory().getItemCountByItemId(id)>0)continue;
     TradeList list=new TradeList(npc.getObjectId());list.addItem(id,1);
     if(list.calculateBuyListPrice(bot,catalog.getSellPriceRate()) && list.getRequiredKinah()>0 && list.getRequiredKinah()<=allowed && (armor==null || !stone(template,armor) || list.getRequiredKinah()<=stoneAllowance(session)))choices.add(new Purchase(npc,id,list.getRequiredKinah()));
    }
   }
  });
  boolean normal=armor!=null && choices.stream().anyMatch(p->stone(DataManager.ITEM_DATA.getItemTemplate(p.item()),armor) && EnchantmentStone.getByItemId(p.item())!=EnchantmentStone.OMEGA);
  return choices.stream().filter(p->!normal || !stone(DataManager.ITEM_DATA.getItemTemplate(p.item()),armor) || EnchantmentStone.getByItemId(p.item())!=EnchantmentStone.OMEGA)
   .min(Comparator.<Purchase>comparingDouble(p->armor!=null && stone(DataManager.ITEM_DATA.getItemTemplate(p.item()),armor)?-stoneEfficiency(bot,DataManager.ITEM_DATA.getItemTemplate(p.item()),armor):0).thenComparingLong(Purchase::price).thenComparingDouble(p->PositionUtil.getDistance(owner,p.npc()))).orElse(null);
 }
 static boolean worldQuestItem(Player bot,int item){return questItem(bot,item);}
 private static boolean questItem(Player bot,int item) {
  var active=PlayerBotService.getInstance().currentActor(bot);
  if(active!=null && PlayerBotQuestMaterials.protectedItem(active,item))return true;
  for(var quest:bot.getQuestStateList().getUncompletedQuests()) {
   if(PlayerBotQuestActions.custody(bot,quest.getQuestId()).stream().anyMatch(a->a.requiredItems().containsKey(item) || a.kind()==com.aionemu.gameserver.questEngine.model.QuestBotAction.Kind.ITEM && a.targetId()==item))return true;
   var template=DataManager.QUEST_DATA.getQuestById(quest.getQuestId());
   if(template!=null && template.getQuestWorkItems()!=null && template.getQuestWorkItems().getQuestWorkItem().stream().anyMatch(i->i.getItemId()==item))return true;
   if(template!=null && template.getCollectItems()!=null && template.getCollectItems().getCollectItem().stream().anyMatch(i->i.getItemId()==item))return true;
   if(template!=null && template.getInventoryItems()!=null && template.getInventoryItems().getInventoryItems().stream().anyMatch(i->i.getItemId()==item))return true;
  }
  return false;
 }
 private PlayerBotCare() {}
}
