package com.aionemu.gameserver.services.playerbot;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import com.aionemu.gameserver.configs.main.PlayerBotMerchantConfig;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.model.Race;
import com.aionemu.gameserver.model.gameobjects.Item;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.gameobjects.player.PrivateStore;
import com.aionemu.gameserver.model.gameobjects.state.CreatureState;
import com.aionemu.gameserver.model.actions.PlayerMode;
import com.aionemu.gameserver.model.templates.item.ItemTemplate;
import com.aionemu.gameserver.model.templates.item.enums.ItemGroup;
import com.aionemu.gameserver.model.trade.Exchange;
import com.aionemu.gameserver.model.trade.ExchangeItem;
import com.aionemu.gameserver.model.trade.TradePSItem;
import com.aionemu.gameserver.services.CentralMarketService;
import com.aionemu.gameserver.services.LootCodexService;
import com.aionemu.gameserver.services.ItemEligibility;
import com.aionemu.gameserver.services.trade.EconomyPrices;
import com.aionemu.gameserver.services.PrivateStoreService;
import com.aionemu.gameserver.services.item.ItemFactory;
import com.aionemu.gameserver.skillengine.effect.AbnormalState;
import com.aionemu.gameserver.skillengine.effect.EffectType;
import com.aionemu.gameserver.skillengine.model.SkillSubType;
import com.aionemu.gameserver.utils.PacketSendUtility;
import com.aionemu.gameserver.utils.PositionUtil;
import com.aionemu.gameserver.world.WorldMapType;

/** Finite, provenance-backed regional merchandise, checkpointed with native inventory and road career. */
public final class PlayerBotRoadMerchants {
 public static void refuse(Player seller,Player buyer,Object item,String reason) {
  org.slf4j.LoggerFactory.getLogger(PlayerBotRoadMerchants.class).warn("Merchant sale refused: merchant={} ({}) buyer={} ({}) item={} reason={}",seller.getName(),seller.getObjectId(),buyer.getName(),buyer.getObjectId(),item,reason);
  PacketSendUtility.sendMessage(buyer,reason);
 }
 private record Pool(int map,Race race,int level,int rank,int maxItemLevel,boolean allowCrafted) {}
 /** Everything a merchant can stock, and which of it comes from this map's instances. */
 private record Supply(List<LootCodexService.RegionalGoods> goods,Set<Integer> instance) {}
 private static final Map<Pool,Supply> POOLS=new ConcurrentHashMap<>();
 private static final Map<Supply,Set<Integer>> POOL_ITEMS=new ConcurrentHashMap<>();
 private static volatile Object CRAFTED_SOURCE;
 private static volatile Set<Integer> CRAFTED_ITEMS=Set.of();
 static boolean isCraftedItem(int itemId) {
  var data=DataManager.RECIPE_DATA;
  if(data==null)return false;
  if(CRAFTED_SOURCE!=data) {
   synchronized(PlayerBotRoadMerchants.class) {
    if(CRAFTED_SOURCE!=data) {
     var ids=new HashSet<Integer>();
     for(var recipe:data.getRecipeTemplates()) {
      if(recipe.getProductId()!=null)ids.add(recipe.getProductId());
      for(int i=1;i<=recipe.getComboProductSize();i++) {
       Integer combo=recipe.getComboProduct(i);
       if(combo!=null)ids.add(combo);
      }
     }
     CRAFTED_ITEMS=Set.copyOf(ids);
     CRAFTED_SOURCE=data;
    }
   }
  }
  return CRAFTED_ITEMS.contains(itemId);
 }
 private static Set<Integer> poolItems(Supply supply) {
  return POOL_ITEMS.computeIfAbsent(supply,sp->{
   var ids=new HashSet<Integer>(sp.goods().size()*2);
   for(var g:sp.goods())ids.add(g.item());
   return Set.copyOf(ids);
  });
 }
 private static int capacity(PlayerBotRoadDuty.Rank rank){return PlayerBotMerchantConfig.STOCK_BASE+rank.ordinal()*PlayerBotMerchantConfig.STOCK_PER_RANK;}
 private static int ceiling(PlayerBotRoadDuty.Rank rank){return switch(rank){case PEDDLER->PlayerBotMerchantConfig.MAX_QUALITY_PEDDLER;case TRADER->PlayerBotMerchantConfig.MAX_QUALITY_TRADER;case SPECIALIST->PlayerBotMerchantConfig.MAX_QUALITY_SPECIALIST;case MASTER->PlayerBotMerchantConfig.MAX_QUALITY_MASTER;case LEGENDARY->PlayerBotMerchantConfig.MAX_QUALITY_LEGENDARY;};}
 private static int rankPercent(PlayerBotRoadDuty.Rank rank){return switch(rank){case PEDDLER->PlayerBotMerchantConfig.PRICE_PEDDLER;case TRADER->PlayerBotMerchantConfig.PRICE_TRADER;case SPECIALIST->PlayerBotMerchantConfig.PRICE_SPECIALIST;case MASTER->PlayerBotMerchantConfig.PRICE_MASTER;case LEGENDARY->PlayerBotMerchantConfig.PRICE_LEGENDARY;};}
 private static int qualityMultiplier(ItemTemplate item){return switch(item.getItemQuality().getQualityId()){case 2->PlayerBotMerchantConfig.QUALITY_GREEN;case 3->PlayerBotMerchantConfig.QUALITY_BLUE;case 4->PlayerBotMerchantConfig.QUALITY_GOLD;case 5->PlayerBotMerchantConfig.QUALITY_ORANGE;case 6->PlayerBotMerchantConfig.QUALITY_PURPLE;default->PlayerBotMerchantConfig.QUALITY_COMMON;};}
 /** Housing zones have no monsters or instances, so their merchants carry house goods instead. */
 private static boolean housing(int map){return map==WorldMapType.ORIEL.getId() || map==WorldMapType.PERNON.getId();}
 private static boolean houseGoods(ItemTemplate item) {
  // Underscored names are unfinished placeholder templates.
  return item.getActions()!=null && (item.getActions().getHouseObjectAction()!=null || item.getActions().getDecorateAction()!=null)
   && item.isTradeable() && item.getName()!=null && !item.getName().contains("_");
 }
 private static boolean eligible(ItemTemplate item,PlayerBotRoadDuty.State s) {
  if(!ItemEligibility.isPlayerItem(item) || ItemEligibility.isAppearanceOnly(item) || item.getItemQuality()==null || item.isKinah() || item.getItemGroup()==ItemGroup.QUEST)return false;
  boolean isHousing=housing(s.route.map());
  if(!(isHousing?houseGoods(item):item.isWeapon() || item.isArmor() || item.isStigma()))return false;
  if(!isHousing) {
   int maxLevel=Math.clamp(PlayerBotMerchantConfig.MAX_ITEM_LEVEL,1,65);
   if(item.getLevel()>maxLevel)return false;
   if(!PlayerBotMerchantConfig.ALLOW_CRAFTED_GEAR && (item.isWeapon() || item.isArmor()) && isCraftedItem(item.getTemplateId()))return false;
  }
  return item.getItemQuality().getQualityId()<=ceiling(s.rank)
   && (item.getRace()==Race.PC_ALL || item.getRace()==s.route.race()) && item.getUseLimits().getMinRank()==1
   && item.getUseLimits().getGuildLevelPermitted()==0 && !item.hasAreaRestriction();
 }
 private static Map<Integer,LootCodexService.RegionalGoods> usable(List<LootCodexService.RegionalGoods> goods,PlayerBotRoadDuty.State s) {
  var out=new TreeMap<Integer,LootCodexService.RegionalGoods>();
  for(var g:goods)if(eligible(DataManager.ITEM_DATA.getItemTemplate(g.item()),s))out.putIfAbsent(g.item(),g);
  return out;
 }
 /** Rank sets the quality of this map's instance drops; only a map short of those adds its own monsters' drops. */
 private static Supply pool(PlayerBotRoadDuty.State s) {
  return POOLS.computeIfAbsent(new Pool(s.route.map(),s.route.race(),s.route.level(),s.rank.ordinal(),Math.clamp(PlayerBotMerchantConfig.MAX_ITEM_LEVEL,1,65),PlayerBotMerchantConfig.ALLOW_CRAFTED_GEAR),key->{
   if(housing(key.map)) {
    var goods=new TreeMap<Integer,LootCodexService.RegionalGoods>();
    for(var item:DataManager.ITEM_DATA.getItemTemplates())if(eligible(item,s))goods.put(item.getTemplateId(),new LootCodexService.RegionalGoods(item.getTemplateId(),s.route.npc(),key.map,""));
    return new Supply(List.copyOf(goods.values()),Set.copyOf(goods.keySet()));
   }
   var instance=usable(LootCodexService.instanceGoods(key.map,key.race),s);
   var all=new TreeMap<>(instance);
   if(instance.size()<capacity(s.rank))usable(LootCodexService.regionalGoods(key.map,key.race),s).forEach(all::putIfAbsent);
   return new Supply(List.copyOf(all.values()),Set.copyOf(instance.keySet()));
  });
 }
 static boolean merchandise(Player bot,Item item) {
  var s=PlayerBotRoadDuty.state(bot);
  if(!PlayerBotRoadDuty.merchant(bot) || item==null || item.isEquipped() || item.getItemLocation()!=0
   || !s.values.containsKey("stock."+item.getObjectId()) || !eligible(item.getItemTemplate(),s))return false;
  var allowed=poolItems(pool(s));
  return allowed.isEmpty() || allowed.contains(item.getItemId());
 }
 /** Stackable goods (power shards and the like) are carried as one stack of this size; everything else as one item. */
 static long stackSize(ItemTemplate item,Random random) {
  long limit=item.getMaxStackCount();if(limit<=1)return 1;
  int low=Math.max(1,Math.min(PlayerBotMerchantConfig.STACK_MIN,PlayerBotMerchantConfig.STACK_MAX)),high=Math.max(low,PlayerBotMerchantConfig.STACK_MAX);
  return Math.min(limit,low+random.nextInt(high-low+1));
 }
 private record CachedMarketPrice(long price,long expiresAt) {}
 private record StockEntry(int map,Race race,Set<Integer> items) {}
 private static final long MARKET_PRICE_TTL_MS=300_000L;
 private static final Map<Integer,CachedMarketPrice> MARKET_PRICE_CACHE=new ConcurrentHashMap<>();
 private static final Map<Integer,StockEntry> STOCK_SNAPSHOT=new ConcurrentHashMap<>();
 private static final java.util.concurrent.atomic.AtomicBoolean PRICE_REFRESH_BUSY=new java.util.concurrent.atomic.AtomicBoolean();
 private static final String[] REGIONAL_SIGNS={
  "Fresh dungeon drops, fair prices",
  "Selling leftover loot after farming",
  "Clearing my packs before heading out",
  "Quality finds, come take a look",
  "Bargains from the latest expedition",
  "Travel gear & rare drops for sale",
  "Open shop! Prices checked daily",
  "Making bag space, priced to move",
  "Honest prices, no haggling needed",
  "Straight from the front lines",
  "Picked up extras, take your pick",
  "Browse while I take a quick rest",
  "Dungeon spares & useful supplies",
  "Fresh stock at the square today",
  "Lightening my load for the next run",
  "Check my wares before you depart",
  "Rare finds at sensible Kinah",
  "Stop by and inspect the goods",
  "Adventurer surplus, cheap today",
  "Unloading good gear for Kinah",
  "Well-travelled goods, ready to use",
  "Limited stock, first come first",
  "Deals straight from the road",
  "Take a peek, you might need this"
 };
 private static final String[] HOUSING_SIGNS={
  "Housewares & decor for your estate",
  "Cozy furniture, priced to sell",
  "Fresh pieces for your new home",
  "Decor bargains at the plaza today",
  "Sprucing up? Browse my furniture",
  "Fine furnishings & home accents",
  "Spare estate decor, come look",
  "Handpicked comforts for your house",
  "Classic pieces for any cottage",
  "Make your home shine for less",
  "Plaza furniture stall open now",
  "Warm lighting & sturdy tables",
  "Home essentials, fair Kinah",
  "Decorating deals while stock lasts",
  "Unique fixtures for your studio",
  "Estate goods, stop and browse"
 };
 /** Deterministic per-merchant/per-item variance (+/- percent) around anchor price; stays steady for one restock cycle. */
 static long applyMarketVariance(long base,int botId,int itemId,long cycle,int variancePercent) {
  int v=Math.clamp(variancePercent,0,40);
  if(v==0 || base<=0)return base;
  long h=((long)botId*0x9e3779b97f4a7c15L)^((long)itemId*0xbf58476d1ce4e5b9L)^(cycle*0x94d049bb133111ebL);
  h=(h^(h>>>30))*0xbf58476d1ce4e5b9L;
  int delta=Math.floorMod((int)(h^(h>>>27)),v*2+1)-v;
  return Math.max(1L,Math.round(base*(100.0+delta)/100.0));
 }
 /** Sort tier favoring unique stock across peers on the same map/race while preserving instance highest-quality priority. */
 static int stockSortTier(boolean fromInstance,boolean highestQuality,boolean heldByPeer) {
  if(fromInstance && highestQuality)return heldByPeer?1:0;
  if(fromInstance)return heldByPeer?3:2;
  return heldByPeer?5:4;
 }
 /** Natural varied shop sign (<= 40 chars) replacing the static rank-and-type label. */
 static String shopSign(PlayerBotRoadDuty.Rank rank,boolean housing,int botId,int cycle) {
  String[] pool=housing?HOUSING_SIGNS:REGIONAL_SIGNS;
  int idx=Math.floorMod((botId*0x9e3779b9)^Math.abs(cycle*17),pool.length);
  String prefix=rank==PlayerBotRoadDuty.Rank.LEGENDARY?"[Rare] ":rank==PlayerBotRoadDuty.Rank.MASTER?"[Fine] ":"";
  String line=prefix+pool[idx];
  return line.length()<=40?line:pool[idx];
 }
 private static Set<Integer> peerStockItems(PlayerBotRoadDuty.State self) {
  if(!PlayerBotMerchantConfig.PREFER_UNIQUE_STOCK || self.route==null)return Set.of();
  int selfId=self.session.bot().getObjectId(),map=self.route.map();Race race=self.route.race();
  var out=new HashSet<Integer>();
  for(var entry:STOCK_SNAPSHOT.entrySet()) {
   if(entry.getKey()==selfId)continue;
   var snap=entry.getValue();
   if(snap.map()==map && snap.race()==race)out.addAll(snap.items());
  }
  return out;
 }
 private static void recordStockSnapshot(PlayerBotRoadDuty.State s) {
  if(s.route==null){STOCK_SNAPSHOT.remove(s.session.bot().getObjectId());return;}
  var bot=s.session.bot();var ids=new HashSet<Integer>();
  for(String key:s.values.stringPropertyNames())if(key.startsWith("stock.")) {
   var item=bot.getInventory().getItemByObjId(Integer.parseInt(key.substring(6)));
   if(item!=null)ids.add(item.getItemId());
  }
  STOCK_SNAPSHOT.put(bot.getObjectId(),new StockEntry(s.route.map(),s.route.race(),Set.copyOf(ids)));
 }
 private static void refreshMarketPrices(List<Item> goods) {
  long now=System.currentTimeMillis();
  var stale=new ArrayList<Item>();
  for(var item:goods) {
   var cached=MARKET_PRICE_CACHE.get(item.getItemId());
   if(cached==null || cached.expiresAt()<=now)stale.add(item);
  }
  if(stale.isEmpty() || !PRICE_REFRESH_BUSY.compareAndSet(false,true))return;
  if(MARKET_PRICE_CACHE.size()>4096)MARKET_PRICE_CACHE.entrySet().removeIf(e->e.getValue().expiresAt()<=now);
  var batch=List.copyOf(stale);
  try {
   com.aionemu.gameserver.utils.ThreadPoolManager.getInstance().execute(()->{
    try {
     var quoted=CentralMarketService.liveUnitPrices(batch);
     long exp=System.currentTimeMillis()+MARKET_PRICE_TTL_MS;
     for(var item:batch) {
      long live=quoted.getOrDefault(item.getObjectId(),0L);
      MARKET_PRICE_CACHE.put(item.getItemId(),new CachedMarketPrice(live>0?live:0L,exp));
     }
    } catch(RuntimeException ignored) {
     // Central Market unavailable (e.g. offline checks or disabled): fall back cleanly to appraisal prices.
    } finally {
     PRICE_REFRESH_BUSY.set(false);
    }
   });
  } catch(RuntimeException error) {
   PRICE_REFRESH_BUSY.set(false);
  }
 }
 /** Price of one unit; a stack sells at this price for each unit taken. */
 static long price(Player bot,Item item) {
  var s=PlayerBotRoadDuty.state(bot);if(!merchandise(bot,item))throw new IllegalArgumentException("Choose an available merchant item.");
  var template=item.getItemTemplate();
  long now=System.currentTimeMillis();
  var cachedMarket=MARKET_PRICE_CACHE.get(item.getItemId());
  long marketPrice=(cachedMarket!=null && cachedMarket.expiresAt()>now)?cachedMarket.price():0L;
  long quoted=marketPrice>0?marketPrice:EconomyPrices.cashPrice(template);
  double base=quoted>0?quoted:EconomyPrices.reference(template);
  // House goods are all level 1: quality sets a floor, and crafted furniture keeps its material cost.
  if(houseGoods(template))base=Math.max(Math.max(template.getPrice(),EconomyPrices.reference(template)),PlayerBotMerchantConfig.PRICE_HOUSE_BASE*qualityMultiplier(template));
  long cycle=Long.parseLong(s.values.getProperty("restockAt","0"))/3600000L;
  long priced=applyMarketVariance((long)base,bot.getObjectId(),item.getItemId(),cycle,PlayerBotMerchantConfig.MARKET_PRICE_VARIANCE_PERCENT);
  double value=priced*rankPercent(s.rank)/100.0*PlayerBotMerchantConfig.PRICE_SCALE/100.0;
  // The minimum is per item; a stack's units keep their own (much smaller) value, or a stack would cost thousands of items.
  long minimum=template.getMaxStackCount()>1?1:PlayerBotMerchantConfig.PRICE_MINIMUM;
  return Math.max(EconomyPrices.generatedFloor(template),Math.max(minimum,Math.min((long)value,PlayerBotMerchantConfig.PRICE_MAXIMUM)));
 }
 static void maintenance(PlayerBotRoadDuty.State s) {
  long now=System.currentTimeMillis();if(now<s.next || !s.session.autonomous())return;
  var bot=s.session.bot();if(bot.hasStore() || bot.isDead() || bot.isTrading() || bot.isCasting() || bot.isLooting() || bot.getController().isInCombat())return;
  long restock=Long.parseLong(s.values.getProperty("restockAt","0"));
  // A raised stock size fills once at the next stop, rather than after up to a full restock wait.
  int capacity=capacity(s.rank);boolean grown=capacity>Integer.parseInt(s.values.getProperty("stockCapacity","0"));
  var supply=pool(s);var choices=supply.goods();
  var allowed=poolItems(supply);
  boolean pruned=false;
  for(String key:List.copyOf(s.values.stringPropertyNames()))if(key.startsWith("stock.")) {
   var item=bot.getInventory().getItemByObjId(Integer.parseInt(key.substring(6)));
   if(item==null){s.values.remove(key);pruned=true;continue;}
   if(!eligible(item.getItemTemplate(),s) || (!allowed.isEmpty() && !allowed.contains(item.getItemId()))) {
    bot.getInventory().delete(item);
    s.values.remove(key);
    pruned=true;
   }
  }
  if(now<restock && !grown && !pruned){recordStockSnapshot(s);return;}
  if(choices.isEmpty()){recordStockSnapshot(s);s.values.setProperty("restockAt",Long.toString(now+3600000));s.save();return;}
  // An offline/restarted actor replays the same cycle instead of fishing for a different rare roll.
  long cycle=restock==0?0:restock/3600000;
  var random=new Random(((long)bot.getObjectId()<<32)^cycle^0x52b9ad4cL);
  var used=new HashSet<Integer>();int count=0;
  boolean restocking=now>=restock;
  for(String key:List.copyOf(s.values.stringPropertyNames()))if(key.startsWith("stock.")) {
   var item=bot.getInventory().getItemByObjId(Integer.parseInt(key.substring(6)));
   if(item==null){s.values.remove(key);continue;}
   used.add(item.getItemId());count++;
   // A restock tops a part-sold (or older single-unit) stack back up to a fresh roll.
   if(restocking && merchandise(bot,item)) {
    long full=stackSize(item.getItemTemplate(),new Random(((long)bot.getObjectId()<<32)^cycle^((long)item.getObjectId()<<8)^0x5ac4L));
    if(item.getItemCount()<full)item.setItemCount(full); // a fresh (unsaved) item stays NEW
   }
  }
  var remaining=new ArrayList<>(choices);Collections.shuffle(remaining,random);
  // Each rank guarantees a slot from its highest locally obtainable quality, while preferring items not stocked by peer merchants on this map.
  int highest=remaining.stream().filter(g->supply.instance().contains(g.item())).mapToInt(g->DataManager.ITEM_DATA.getItemTemplate(g.item()).getItemQuality().getQualityId()).max().orElse(0);
  var peerItems=peerStockItems(s);
  remaining.sort(Comparator.comparingInt(g->stockSortTier(
   supply.instance().contains(g.item()),
   DataManager.ITEM_DATA.getItemTemplate(g.item()).getItemQuality().getQualityId()==highest,
   peerItems.contains(g.item()))));
  int created=0;
  for(var goods:remaining) {
   if(count>=capacity || bot.getInventory().isFull() || created>=PlayerBotMerchantConfig.RESTOCK_ITEMS)break;
   if(!used.add(goods.item()))continue;
   Item item=ItemFactory.newItem(goods.item(),stackSize(DataManager.ITEM_DATA.getItemTemplate(goods.item()),random));if(item==null)throw new IllegalStateException("Regional merchant item template disappeared");
   bot.getInventory().onLoadHandler(item);
   s.values.setProperty("stock."+item.getObjectId(),goods.sourceNpc()+":"+goods.sourceMap());count++;created++;
  }
  // Bounded work per decision; the restock timer starts only when the cycle is filled.
  if(count>=capacity || used.size()>=choices.size() || bot.getInventory().isFull()) {
   s.values.setProperty("restockAt",Long.toString(now+PlayerBotMerchantConfig.RESTOCK_HOURS*3600000L));
   s.values.setProperty("stockCapacity",Integer.toString(capacity));
  }
  recordStockSnapshot(s);
  s.save();
 }
 private static List<Item> stock(PlayerBotRoadDuty.State s) {
  var bot=s.session.bot();var goods=new ArrayList<Item>();
  for(var item:bot.getInventory().getItems())if(merchandise(bot,item))goods.add(item);
  return goods;
 }
 static boolean stocked(PlayerBotRoadDuty.State s){return !stock(s).isEmpty();}
 private static String sign(PlayerBotRoadDuty.State s){
  int cycle=s.shopOffset/Math.max(1,PlayerBotMerchantConfig.SHOP_MAX_LISTED);
  return shopSign(s.rank,housing(s.route.map()),s.session.bot().getObjectId(),cycle);
 }
 /** Native personal shop for the merchant's current road stop (PlayerBotRoadDuty.selling). The client refuses to show a shop
  * over its native item limit, so each opening lists the next stretch of stock, rarest first. */
 static void open(PlayerBotRoadDuty.State s) {
  var bot=s.session.bot();
  SERVING.put(bot.getObjectId(),System.currentTimeMillis());
  if(bot.hasStore()) {
   boolean stale=bot.getStore().getSoldItems().keySet().stream().anyMatch(id->!merchandise(bot,bot.getInventory().getItemByObjId(id)));
   if(!shopStance(bot) || stale)close(bot);
   return;
  }
  if(bot.getMoveController().isInMove() || bot.isFlying() || bot.isDead() || bot.isTrading() || bot.isCasting()
   || bot.isInPlayerMode(PlayerMode.RIDE) || bot.isInState(CreatureState.CHAIR) || !settle(bot))return;
  var goods=stock(s);if(goods.isEmpty())return;
  refreshMarketPrices(goods);
  goods.sort(Comparator.comparingLong((Item item)->price(bot,item)).reversed());
  var store=new PrivateStore(bot);
  int listed=Math.clamp(PlayerBotMerchantConfig.SHOP_MAX_LISTED,1,goods.size()),start=s.shopOffset%goods.size();
  for(int i=0;i<listed;i++) {
   var item=goods.get((start+i)%goods.size());
   store.addItemToSell(item.getObjectId(),new TradePSItem(item.getObjectId(),item.getItemId(),item.getItemCount(),price(bot,item)));
  }
  s.shopOffset=start+listed;
  PrivateStoreService.openPlayerBotStore(bot,store,sign(s));
 }
 static void close(Player bot){if(bot.hasStore())PrivateStoreService.closePrivateStore(bot);}
 static void forget(int botId){STOCK_SNAPSHOT.remove(botId);SERVING.remove(botId);}
 /** Out of combat, a merchant with its shop open or a traveller in front of it keeps still: no skills, no mech, no drawn weapon. */
 static boolean serving(Player bot) {
  if(!bot.hasStore()) {
   // Road duty calls open() on every tick a traveller attends this merchant; an older mark belongs to a merchant that left duty.
   Long since=SERVING.get(bot.getObjectId());
   if(since==null)return false;
   if(System.currentTimeMillis()-since>SERVING_MS){SERVING.remove(bot.getObjectId(),since);return false;}
  }
  var controller=bot.getController();return controller==null || !controller.isInCombat();
 }
 private static final long SERVING_MS=3000;
 /** Merchant object id -> last road-duty tick that found a traveller in front of it. */
 private static final Map<Integer,Long> SERVING=new ConcurrentHashMap<>();
 /** The native shop rules a player meets in PrivateStoreService.canOpenPrivateStore: not in a mech, weapon put away, not hidden.
  * A shop opened in a mech or with the weapon drawn is one the client will not open for the buyer. */
 private static boolean shopStance(Player bot) {
  return !bot.isInRobotMode() && !bot.isInAttackMode() && !bot.getEffectController().isAbnormalSet(AbnormalState.HIDE);
 }
 private static boolean settle(Player bot) {
  // Native buff cancellation owns the mech's dismount and its dependent effects, as in rest and recover.
  if(bot.isInRobotMode())for(var effect:bot.getEffectController().getAbnormalEffects())
   if(effect.getSkillSubType()!=SkillSubType.DEBUFF && effect.getSkillTemplate().hasAnyEffect(EffectType.RIDEROBOT))effect.endEffect();
  if(bot.isInAttackMode())PlayerBotWeaponStance.putAway(bot);
  return shopStance(bot);
 }
 /** Native shop purchase through the world-trade custody commit; merchandise is never a plain inventory hand-off. */
 public static void sell(Player seller,Player buyer,PrivateStore store,List<TradePSItem> bought,long price) {
  var items=bought.stream().map(TradePSItem::getItemObjId).toList();
  var session=PlayerBotService.getInstance().worldSession(seller);if(session==null){refuse(seller,buyer,items,"This merchant is unavailable. Try again when they are ready.");return;}
  synchronized(session) {
   if(!PlayerBotService.getInstance().current(session) || !session.autonomous() || seller.getStore()!=store){refuse(seller,buyer,items,"This shop has changed or closed. Browse it again.");return;}
   if(buyer.isDead() || seller.isDead()){refuse(seller,buyer,items,"Both of you must be alive to buy.");return;}
   if(buyer.getWorldId()!=seller.getWorldId() || buyer.getInstanceId()!=seller.getInstanceId() || !PositionUtil.isInRange(buyer,seller,PlayerBotMerchantConfig.SHOP_CLOSE_RANGE)) {
    refuse(seller,buyer,items,"Stay beside "+seller.getName()+" to buy from their shop.");return;
   }
   if(buyer.getInventory().getKinah()<price){refuse(seller,buyer,items,"Not enough Kinah for this purchase.");return;}
   var goods=new Exchange(seller,buyer);
   for(var entry:bought) {
    var item=seller.getInventory().getItemByObjId(entry.getItemObjId());
    long count=entry.getCount();
    if(!merchandise(seller,item) || count<1 || count>item.getItemCount()){refuse(seller,buyer,entry.getItemObjId(),"That merchant item is no longer available. Browse the shop again.");return;}
    // Part of a stack leaves as a new item; the custody commit shortens the merchant's stack.
    Item given=item;
    if(count<item.getItemCount()){given=ItemFactory.newItem(item.getItemId(),count);if(given==null){refuse(seller,buyer,entry.getItemObjId(),"That merchant item is no longer available. Browse the shop again.");return;}given.setExpireTime(item.getExpireTime());}
    goods.addItem(item.getObjectId(),new ExchangeItem(item.getObjectId(),count,given));
   }
   if(!PlayerBotWorldTrade.shopSale(seller,buyer,goods,price))return;
   for(var entry:bought) {
    var listed=store.getTradeItemByObjId(entry.getItemObjId());
    if(listed!=null)listed.decreaseCount(entry.getCount());
    if(listed==null || listed.getCount()<=0 || seller.getInventory().getItemByObjId(entry.getItemObjId())==null)store.removeItem(entry.getItemObjId());
   }
   if(store.getSoldItems().isEmpty())close(seller);
  }
 }
 private PlayerBotRoadMerchants(){}
}
