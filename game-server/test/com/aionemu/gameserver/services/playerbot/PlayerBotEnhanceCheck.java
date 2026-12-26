package com.aionemu.gameserver.services.playerbot;

import java.util.*;
import sun.misc.Unsafe;
import com.aionemu.gameserver.configs.main.*;
import com.aionemu.gameserver.controllers.effect.PlayerEffectController;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.model.*;
import com.aionemu.gameserver.model.account.Account;
import com.aionemu.gameserver.model.enchants.EnchantmentStone;
import com.aionemu.gameserver.model.gameobjects.*;
import com.aionemu.gameserver.model.gameobjects.player.*;
import com.aionemu.gameserver.model.items.storage.*;
import com.aionemu.gameserver.model.stats.container.PlayerLifeStats;
import com.aionemu.gameserver.model.stats.container.PlayerGameStats;
import com.aionemu.gameserver.controllers.PlayerController;
import com.aionemu.gameserver.services.*;

/** Actual offscreen bot entry and native roll/outcome/storage on inert actors. No scheduler, SQL or game server. */
public final class PlayerBotEnhanceCheck {
 private static int checks;
 private static void check(boolean ok,String why){checks++;if(!ok)throw new AssertionError(why);}
 private static final class Life extends PlayerLifeStats {Life(){super(null);}@Override public boolean isAboutToDie(){return false;}}
 private static final class Stats extends PlayerGameStats {
  Stats(Player owner){super(owner);}
  @Override public void updateStatsVisually(){}
  @Override public void updateStatsAndSpeedVisually(){}
  @Override public void updateSpeedInfo(){}
 }
 private static final class Outfit extends Equipment {List<Item> contents=List.of();Outfit(Player bot){super(bot);}@Override public List<Item> getEquippedItems(){return contents;}@Override public List<Item> getEquippedItemsWithoutStigma(){return contents;}}
 private static final class Bot extends Player {
  PlayerStorage cube;PlayerCommonData common;PlayerEffectController effects;TransformModel transform;Life life;Stats stats;Outfit outfit;PlayerController controller;
  boolean playerBot=true,worldBot=true,pvpMode=false;PlayerClass pc=PlayerClass.GLADIATOR;
  Bot(){super(null,null);}
  @Override public Account getAccount(){return new Account(7);}
  @Override public int getObjectId(){return 7101;}
  @Override public boolean isPlayerBot(){return playerBot;}
  @Override public boolean isWorldBot(){return worldBot;}
  @Override public boolean isSpawned(){return true;}
  @Override public boolean isOnline(){return false;}
  @Override public boolean isDead(){return false;}
  @Override public boolean isInPrison(){return false;}
  @Override public boolean isStaff(){return false;}
  @Override public PlayerStorage getInventory(){return cube;}
  @Override public Storage getStorage(int storageType){return storageType==StorageType.CUBE.getId()?cube:null;}
  @Override public PlayerCommonData getCommonData(){return common;}
  @Override public PlayerEffectController getEffectController(){return effects;}
  @Override public TransformModel getTransformModel(){return transform;}
  @Override public PlayerLifeStats getLifeStats(){return life;}
  @Override public PlayerGameStats getGameStats(){return stats;}
  @Override public Equipment getEquipment(){return outfit;}
  @Override public PlayerController getController(){return controller;}
  @Override public PlayerClass getPlayerClass(){return pc;}
  @Override public byte getLevel(){return 65;}
  @Override public Race getRace(){return Race.ELYOS;}
  @Override public Gender getGender(){return Gender.MALE;}
  @Override public boolean hasCooldown(Item item){return false;}
  @Override public boolean isPvpTarget(Creature target){return pvpMode;}
  @Override public boolean isInInstance(){return true;}
 }
 public static void main(String[] args)throws Exception {
  EconomyStaticData.load();var f=Unsafe.class.getDeclaredField("theUnsafe");f.setAccessible(true);var unsafe=(Unsafe)f.get(null);
  var bot=(Bot)unsafe.allocateInstance(Bot.class);bot.playerBot=true;bot.worldBot=true;bot.pc=PlayerClass.GLADIATOR;bot.cube=new PlayerStorage(bot,StorageType.CUBE);bot.cube.setLimit(30);
  bot.common=new PlayerCommonData(7101);bot.common.setPlayerClass(PlayerClass.GLADIATOR);bot.effects=new PlayerEffectController(bot);bot.transform=new TransformModel(bot);bot.life=(Life)unsafe.allocateInstance(Life.class);
  bot.stats=new Stats(bot);bot.outfit=new Outfit(bot);bot.controller=new PlayerController();bot.controller.setOwner(bot);
  check(PlayerBotEconomyConfig.ENHANCE_TARGET_LEVEL==15 && PlayerBotEconomyConfig.ENHANCE_MANASTONES,"Default enhance cap raised to +15 with manastone socketing enabled");
  var sword65=new Item(8110,DataManager.ITEM_DATA.getItemTemplate(100001383),1,true,1);
  var armor65=new Item(8111,DataManager.ITEM_DATA.getItemTemplate(110601500),1,true,8);
  sword65.setEnchantLevel(14);check(PlayerBotCare.target(sword65),"Native +15 weapon remains eligible at +14 under default +15 target");
  sword65.setEnchantLevel(15);check(!PlayerBotCare.target(sword65),"Default +15 target stops at +15");
  var weapon=new Item(8101,DataManager.ITEM_DATA.getItemTemplate(100000096),1,true,1);
  check(weapon.getItemTemplate().isWeapon() && PlayerBotCare.target(weapon),"An equipped native weapon is an enhancement target");
  weapon.setEnchantLevel(9);check(PlayerBotCare.target(weapon),"The configured target respects native item cap below +10");
  weapon.setEnchantLevel(10);check(!PlayerBotCare.target(weapon),"Native +10 item cap is respected");weapon.setEnchantLevel(0);
  for(int id=166000001;id<=166000201;id++)check(PlayerBotCare.stone(DataManager.ITEM_DATA.getItemTemplate(id),weapon),"Every recognized old/new native stone is admitted, including 196-201: "+id);
  for(int id=166020000;id<=166020003;id++)check(PlayerBotCare.stone(DataManager.ITEM_DATA.getItemTemplate(id),weapon),"Native Omega aliases are recognized: "+id);
  weapon.setAmplified(true);
  check(!PlayerBotCare.stone(DataManager.ITEM_DATA.getItemTemplate(166000201),weapon),"Amplified target requires native Omega");
  check(PlayerBotCare.stone(DataManager.ITEM_DATA.getItemTemplate(166020000),weapon),"Amplified target accepts Omega");weapon.setAmplified(false);
  var normal=new Item(8102,DataManager.ITEM_DATA.getItemTemplate(166000194),4,false,0);var omega=new Item(8103,DataManager.ITEM_DATA.getItemTemplate(166020000),4,false,0);
  bot.cube.onLoadHandler(normal);bot.cube.onLoadHandler(omega);
  check(PlayerBotCare.bestStone(bot,weapon)==normal,"Held ordinary stone is preferred over Omega on an ordinary item");
  var cheap=new Item(8104,DataManager.ITEM_DATA.getItemTemplate(166000001),4,false,0);bot.cube.onLoadHandler(cheap);
  Item selected=PlayerBotCare.bestStone(bot,weapon);
  check(PlayerBotCare.stoneEfficiency(bot,selected.getItemTemplate(),weapon)>=PlayerBotCare.stoneEfficiency(bot,normal.getItemTemplate(),weapon) && PlayerBotCare.stoneEfficiency(bot,selected.getItemTemplate(),weapon)>=PlayerBotCare.stoneEfficiency(bot,cheap.getItemTemplate(),weapon),"Held stone choice maximizes native success chance per appraised Kinah");bot.cube.remove(cheap);
  bot.cube.remove(normal);check(PlayerBotCare.bestStone(bot,weapon)==omega,"Omega is used when it is the only held stone");
  var session=(PlayerBotSession)unsafe.allocateInstance(PlayerBotSession.class);
  for(var entry:Map.of("bot",bot,"owner",bot,"worldDormant",true).entrySet()){var field=PlayerBotSession.class.getDeclaredField(entry.getKey());field.setAccessible(true);field.set(session,entry.getValue());}
  bot.outfit.contents=List.of(weapon);weapon.setEnchantLevel(weapon.getMaxEnchantLevel());weapon.setAmplified(true);
  // Only visual stat presentation is inert; the real background scheduler entry, item action,
  // success roll, native equipped-item outcome and native storage debit all execute.
  DataManager.ENCHANT_DATA=new com.aionemu.gameserver.dataholders.EnchantData();PlayerBotEconomyConfig.ENHANCE_TARGET_LEVEL=20;
  long now=System.currentTimeMillis();long cadence=Math.max(60,PlayerBotEconomyConfig.PROFESSIONS_BACKGROUND_INTERVAL_SECONDS)*1000L+1000;
  RatesConfig.ENCHANTMENT_STONE_AMPLIFIED_CHANCES=new float[]{100,100};int level=weapon.getEnchantLevel();
  // Falling asleep schedules the first check one spread interval out, so it never wakes the scheduler at once.
  check(!PlayerBotCare.dormantDue(session,now),"A newly dormant bot waits one spread interval before its first enhancement check");now+=cadence+60000;
  check(PlayerBotCare.dormantDue(session,now),"A dormant autonomous session is admitted through bounded background scheduling");
  check(PlayerBotCare.background(session,now),"Offscreen bot executes the real background enhancement entry point");
  check(omega.getItemCount()==3 && weapon.getEnchantLevel()==level+1,"Native certain amplified success consumes exactly one real stored stone and raises one level");
  RatesConfig.ENCHANTMENT_STONE_AMPLIFIED_CHANCES=new float[]{0,0};
  check(!PlayerBotCare.dormantDue(session,now+1000),"The same dormant bot cannot consume another stone before its background cadence");
  check(PlayerBotCare.background(session,now+cadence),"Offscreen failure still completes a native attempt");
  check(omega.getItemCount()==2 && weapon.getEnchantLevel()==weapon.getMaxEnchantLevel() && !weapon.isAmplified(),"Native failed amplification consumes a stone and removes amplification at the native maximum");
  RatesConfig.ENCHANTMENT_STONE_BASE_CHANCES=new float[]{-200,-200};
  check(!PlayerBotCare.background(session,now+cadence*2),"A native-capped ordinary item is no longer targeted or charged another stone");
  weapon.setEnchantLevel(9);check(PlayerBotCare.background(session,now+cadence*3),"Native zero-chance ordinary background attempt completes");
  check(omega.getItemCount()==1 && weapon.getEnchantLevel()==8,"Ordinary failure consumes one stone and loses a level");
  check(PlayerBotCare.stats().contains("enhance attempts=3, successes=1"),"Actual world attempts and successful native rolls reach worldstats");
  check(EnchantService.enchantFailureLevel(14,15,false)==10 && EnchantService.enchantFailureLevel(10,15,false)==9,"Native high-level and ordinary failure transitions are shared with appraisal");
  check(EnchantService.enchantSuccessLevel(14,15,false,3)==15,"Native critical increase respects the native cap");
  check(PlayerBotMarket.betterEnhanced(50,1100,10,1000,500),"A fairly priced enhanced upgrade can beat plain gear plus own enhancement cost");
  check(!PlayerBotMarket.betterEnhanced(50,1600,10,1000,500),"Enhanced gear above its own production alternative is refused");
  check(!PlayerBotMarket.betterEnhanced(5,1100,10,1000,500),"Poor gear-score gain per Kinah is refused");
  var state=(PlayerBotQuestSync.State)unsafe.allocateInstance(PlayerBotQuestSync.State.class);state.loadEnhance(new Properties());
  check(!state.enchant && state.enhanceSpent==0 && state.enhanceBudget==0,"Existing companion toggle stays off and older saved spending metadata remains readable");
  var saved=new Properties();saved.setProperty("enhanceDay","2026-11-07");saved.setProperty("enhanceBudget","10000");saved.setProperty("enhanceSpent","2500");state.loadEnhance(saved);
  check(state.enhanceDay.equals("2026-11-07") && state.enhanceBudget-state.enhanceSpent==7500,"Durable native Care metadata reloads the remaining daily stone allowance");
  check(PlayerBotCare.computeEnhanceBudget(0,1_050_000,0,50_000,15,false)==150_000,"Depositing Kinah later in the same day lifts a previously zero enhancement allowance");
  check(PlayerBotCare.computeEnhanceBudget(150_000,950_000,100_000,50_000,15,false)==150_000,"Spending already-budgeted Kinah does not inflate or shrink the same-day enhancement allowance");
  check(PlayerBotCare.computeEnhanceBudget(150_000,1_950_000,100_000,50_000,15,false)==300_000,"Additional Kinah added after partial spend raises the allowance by 15% of the new deposit");
  check(PlayerBotCare.computeEnhanceBudget(300_000,250_000,0,50_000,15,true)==30_000,"A new calendar day recomputes the enhancement allowance from current spare Kinah");
  weapon.setEquipped(false);weapon.setEnchantLevel(8);weapon.setAmplified(false);weapon.setTuneCount(0);
  check(PlayerBotCare.disposable(weapon,false,false,false,false),"Unused enhanced gear passes the shared surplus shape guard");
  check(!PlayerBotCare.disposable(weapon,true,false,false,false) && !PlayerBotCare.disposable(weapon,false,true,false,false) && !PlayerBotCare.disposable(weapon,false,false,true,false) && !PlayerBotCare.disposable(weapon,false,false,false,true),"Protected, upgrade, quest and future gear stay excluded even when enhanced");

  // Part A: weapon-first enchanting, class-appropriate manastone scoring/fitting/socketing & transactional SQL stone save
  PlayerBotEconomyConfig.ENHANCE_TARGET_LEVEL=15;
  sword65.setEnchantLevel(4);armor65.setEnchantLevel(0);bot.outfit.contents=List.of(armor65,sword65);
  check(PlayerBotCare.enhancementTarget(session)==sword65,"Equipped weapons lead armor by up to 5 enchant levels");
  var msAtk=DataManager.ITEM_DATA.getItemTemplate(167000518);
  var msCrit=DataManager.ITEM_DATA.getItemTemplate(167000558);
  var msMb=DataManager.ITEM_DATA.getItemTemplate(167000555);
  var msHp=DataManager.ITEM_DATA.getItemTemplate(167000551);
  var msMp=DataManager.ITEM_DATA.getItemTemplate(167000552);
  var msAncientHp=DataManager.ITEM_DATA.getItemTemplate(167020024);
  check(PlayerBotCare.manastoneScore(bot,PlayerBotRules.Role.MELEE,msCrit)>PlayerBotCare.manastoneScore(bot,PlayerBotRules.Role.MELEE,msHp)
   && PlayerBotCare.manastoneScore(bot,PlayerBotRules.Role.MELEE,msAtk)>PlayerBotCare.manastoneScore(bot,PlayerBotRules.Role.MELEE,msHp)
   && PlayerBotCare.manastoneScore(bot,PlayerBotRules.Role.MELEE,msMb)==0 && PlayerBotCare.manastoneScore(bot,PlayerBotRules.Role.MELEE,msMp)==0,
   "Gladiator manastone scoring prefers Crit/Attack over HP and rejects Magic Boost/MP");
  bot.pc=PlayerClass.SORCERER;
  check(PlayerBotCare.manastoneScore(bot,PlayerBotRules.Role.RANGED,msMb)>PlayerBotCare.manastoneScore(bot,PlayerBotRules.Role.RANGED,msHp)
   && PlayerBotCare.manastoneScore(bot,PlayerBotRules.Role.RANGED,msAtk)==0,"Sorcerer manastone scoring prefers Magic Boost and rejects Physical Attack");
  bot.pc=PlayerClass.GLADIATOR;
  var lowTarget=new PlayerBotCare.SocketTarget(weapon,false,false);
  var swordTarget=new PlayerBotCare.SocketTarget(sword65,false,false);
  var armorSpecialTarget=new PlayerBotCare.SocketTarget(armor65,false,true);
  check(!PlayerBotCare.manastoneFits(bot,PlayerBotRules.Role.MELEE,msCrit,lowTarget)
   && PlayerBotCare.manastoneFits(bot,PlayerBotRules.Role.MELEE,msCrit,swordTarget)
   && !PlayerBotCare.manastoneFits(bot,PlayerBotRules.Role.MELEE,msCrit,armorSpecialTarget)
   && PlayerBotCare.manastoneFits(bot,PlayerBotRules.Role.MELEE,msAncientHp,armorSpecialTarget)
   && !PlayerBotCare.manastoneFits(bot,PlayerBotRules.Role.MELEE,msAncientHp,swordTarget),
   "Native slotLevel cap and normal vs special/ancient manastone slot compatibility are enforced");
  var heldHp=new Item(8120,msHp,2,false,0);var heldMb=new Item(8121,msMb,2,false,0);var heldCrit=new Item(8122,msCrit,2,false,0);
  bot.cube.onLoadHandler(heldHp);bot.cube.onLoadHandler(heldMb);bot.cube.onLoadHandler(heldCrit);
  check(PlayerBotCare.bestManastone(bot,PlayerBotRules.Role.MELEE,swordTarget)==heldCrit,"Held best class-appropriate manastone is chosen over HP or wrong-archetype stones");
  RatesConfig.MANASTONE_CHANCES=new float[]{100,100};
  check(PlayerBotCare.backgroundSocketAttempt(bot,PlayerBotRules.Role.MELEE,heldCrit,swordTarget)
   && heldCrit.getItemCount()==1 && sword65.getItemStonesSize()==1 && PlayerBotCare.stats().contains("sockets=1/1"),
   "Native manastone socketing consumes one stone, sockets the equipped weapon, and records worldstats");
  List<String> stoneSql=new ArrayList<>();boolean[] stoneCommitted={false};
  var stoneStmt=(java.sql.PreparedStatement)java.lang.reflect.Proxy.newProxyInstance(PlayerBotEnhanceCheck.class.getClassLoader(),new Class<?>[]{java.sql.PreparedStatement.class},(p,m,a)->switch(m.getName()){
   case "executeBatch"->new int[]{1};
   case "close","setInt","addBatch"->null;
   default->null;
  });
  var stoneConn=(java.sql.Connection)java.lang.reflect.Proxy.newProxyInstance(PlayerBotEnhanceCheck.class.getClassLoader(),new Class<?>[]{java.sql.Connection.class},(p,m,a)->switch(m.getName()){
   case "getAutoCommit"->false;
   case "commit"->{stoneCommitted[0]=true;yield null;}
   case "prepareStatement"->{stoneSql.add((String)a[0]);yield stoneStmt;}
   default->null;
  });
  var writtenStones=com.aionemu.gameserver.dao.ItemStoneListDAO.storeCompanionStones(stoneConn,bot);
  boolean stayedNewBeforeCommit=writtenStones.size()==1 && writtenStones.get(0).getPersistentState()==Persistable.PersistentState.NEW;
  com.aionemu.gameserver.dao.ItemStoneListDAO.companionStonesCommitted(writtenStones);
  check(stayedNewBeforeCommit && !stoneCommitted[0] && stoneSql.size()==1 && stoneSql.get(0).startsWith("INSERT INTO `item_stones`")
   && writtenStones.get(0).getPersistentState()==Persistable.PersistentState.UPDATED,
   "Companion item_stones persist transactionally without internal commit and mark UPDATED only after commit");

  // Part B: configurable PvE damage multiplier (PvE only, never affects PvP or human players)
  check(PlayerBotConfig.COMBAT_PVE_DAMAGE_MULTIPLIER==1.25f && !PlayerBotConfig.COMBAT_PVE_DAMAGE_COMPANIONS_ONLY,"Default bot PvE damage multiplier is 1.25 for all playerbots");
  float savedMul=PlayerBotConfig.COMBAT_PVE_DAMAGE_MULTIPLIER;boolean savedCompOnly=PlayerBotConfig.COMBAT_PVE_DAMAGE_COMPANIONS_ONLY;
  try {
   check(com.aionemu.gameserver.utils.stats.StatFunctions.botPveDamageMultiplier(bot)==1.25f,"Default 1.25x PvE multiplier applies to playerbot");
   PlayerBotConfig.COMBAT_PVE_DAMAGE_MULTIPLIER=1.5f;
   float m15=com.aionemu.gameserver.utils.stats.StatFunctions.botPveDamageMultiplier(bot);
   PlayerBotConfig.COMBAT_PVE_DAMAGE_MULTIPLIER=10f;
   float mCap=com.aionemu.gameserver.utils.stats.StatFunctions.botPveDamageMultiplier(bot);
   PlayerBotConfig.COMBAT_PVE_DAMAGE_MULTIPLIER=0.01f;
   float mLow=com.aionemu.gameserver.utils.stats.StatFunctions.botPveDamageMultiplier(bot);
   PlayerBotConfig.COMBAT_PVE_DAMAGE_MULTIPLIER=Float.NaN;
   float mNan=com.aionemu.gameserver.utils.stats.StatFunctions.botPveDamageMultiplier(bot);
   check(m15==1.5f && mCap==5.0f && mLow==0.1f && mNan==1.0f,"Bot PvE multiplier honors custom values and clamps safely to 0.1..5.0");
   PlayerBotConfig.COMBAT_PVE_DAMAGE_MULTIPLIER=1.25f;PlayerBotConfig.COMBAT_PVE_DAMAGE_COMPANIONS_ONLY=true;
   float soloWorld=com.aionemu.gameserver.utils.stats.StatFunctions.botPveDamageMultiplier(bot);
   bot.worldBot=false;
   float ownedComp=com.aionemu.gameserver.utils.stats.StatFunctions.botPveDamageMultiplier(bot);
   bot.playerBot=false;
   float humanMul=com.aionemu.gameserver.utils.stats.StatFunctions.botPveDamageMultiplier(bot);
   bot.playerBot=true;bot.worldBot=true;PlayerBotConfig.COMBAT_PVE_DAMAGE_COMPANIONS_ONLY=false;
   check(soloWorld==1.0f && ownedComp==1.25f && humanMul==1.0f,"companions_only excludes solo world bots while keeping owned companions boosted and humans untouched");
   var other=(Bot)unsafe.allocateInstance(Bot.class);other.pc=PlayerClass.GLADIATOR;other.common=new PlayerCommonData(7102);other.stats=new Stats(other);
   bot.pvpMode=false;PlayerBotConfig.COMBAT_PVE_DAMAGE_MULTIPLIER=1.0f;
   float pve1=com.aionemu.gameserver.utils.stats.StatFunctions.adjustDamageByPvpOrPveModifiers(bot,other,100f,0,false,com.aionemu.gameserver.model.SkillElement.NONE);
   PlayerBotConfig.COMBAT_PVE_DAMAGE_MULTIPLIER=2.0f;
   float pve2=com.aionemu.gameserver.utils.stats.StatFunctions.adjustDamageByPvpOrPveModifiers(bot,other,100f,0,false,com.aionemu.gameserver.model.SkillElement.NONE);
   bot.pvpMode=true;PlayerBotConfig.COMBAT_PVE_DAMAGE_MULTIPLIER=1.0f;
   float pvp1=com.aionemu.gameserver.utils.stats.StatFunctions.adjustDamageByPvpOrPveModifiers(bot,other,100f,0,false,com.aionemu.gameserver.model.SkillElement.NONE);
   PlayerBotConfig.COMBAT_PVE_DAMAGE_MULTIPLIER=2.0f;
   float pvp2=com.aionemu.gameserver.utils.stats.StatFunctions.adjustDamageByPvpOrPveModifiers(bot,other,100f,0,false,com.aionemu.gameserver.model.SkillElement.NONE);
   check(Math.abs(pve2-pve1*2f)<0.01f && Math.abs(pvp2-pvp1)<0.001f,"PvE multiplier scales PvE damage cleanly and never affects PvP damage");
  } finally {PlayerBotConfig.COMBAT_PVE_DAMAGE_MULTIPLIER=savedMul;PlayerBotConfig.COMBAT_PVE_DAMAGE_COMPANIONS_ONLY=savedCompOnly;}
  System.out.println("OK: "+checks+" bot stone, weapon, manastone, PvE multiplier and variant purchase checks");
 }
}
