package com.aionemu.gameserver.services.playerbot;

import java.io.StringReader;
import java.nio.file.Path;
import java.util.*;
import jakarta.xml.bind.JAXBContext;
import sun.misc.Unsafe;
import com.aionemu.gameserver.dataholders.SkillData;
import com.aionemu.gameserver.model.PlayerClass;
import com.aionemu.gameserver.model.skill.*;
import com.aionemu.gameserver.model.gameobjects.Persistable.PersistentState;
import com.aionemu.gameserver.skillengine.model.*;
import static com.aionemu.gameserver.services.playerbot.PlayerBotEngine.*;

/** Real offense/chain/resource/engine planning; no casts, world, DB, item IDs or build writes. */
public final class PlayerBotSpiritmasterCheck {
 static int checks;
 static void check(boolean b,String message){checks++;if(!b)throw new AssertionError(message);}
 static PlayerBotSorcererCheck.Actor bot,target;static SkillData data;
 static PlayerBotSkills.Entry entry(int id){var s=data.getSkillTemplate(id);return new PlayerBotSkills.Entry(s,1,PlayerBotSkills.classify(s),25);}
 static double score(int id){return PlayerBotOffense.routine(bot,entry(id),target,List.of(),3);}
 static String choose(int...ids) {
  var plan=new PlayerBotStrategyComposition.Plan(State.COMBAT);var engine=new PlayerBotEngine();
  for(int id:ids){var e=entry(id);double score=score(id);plan.triggers(PlayerBotSpiritmaster.strategy(bot.pc),State.COMBAT)
   .add(new Trigger(()->score>0,new Action(){
    public String name(){return "spell:"+id;}public boolean isUseful(){return PlayerBotOffense.useful(bot,e,target);}
    public boolean isPossible(){return !bot.isSkillDisabled(e.template())&&PlayerBotSkills.chainAvailable(bot,e)&&PlayerBotSkills.canPlan(bot,e,target,false);}
    public boolean execute(){return true;}
   },()->score));}
  plan.defaults("native weapon",new Action(){public String name(){return "weapon";}public boolean isUseful(){return true;}public boolean isPossible(){return true;}public boolean execute(){return true;}},5,State.COMBAT);
  check(plan.tick(engine,64),"Native spell or weapon fallback resolves");return engine.getLastAction();
 }
 static Effect observed(int id,int level,long time){return new Effect(bot,target,entry(id).template(),level){@Override public long getRemainingTimeMillis(){return time;}};}
 public static void main(String[] args)throws Exception {
  var f=Unsafe.class.getDeclaredField("theUnsafe");f.setAccessible(true);PlayerBotSorcererCheck.unsafe=(Unsafe)f.get(null);
  bot=PlayerBotSorcererCheck.actor();target=PlayerBotSorcererCheck.actor();bot.pc=PlayerClass.SPIRIT_MASTER;
  var context=JAXBContext.newInstance(SkillData.class);
  data=(SkillData)context.createUnmarshaller().unmarshal(new StringReader("""
   <skill_data>
    <skill_template skill_id="991101" activation="ACTIVE" skilltype="MAGICAL" duration="1000"><properties first_target="TARGET" target_relation="ENEMY" target_type="ONLYONE"/><endconditions><mp value="100"/></endconditions><effects><spellatkinstant value="300" e="1"/></effects></skill_template>
    <skill_template skill_id="991102" activation="ACTIVE" skilltype="MAGICAL" duration="0"><properties first_target="TARGET" target_relation="ENEMY" target_type="ONLYONE"/><endconditions><mp value="20"/></endconditions><effects><spellatkdraininstant value="200" hp_percent="100" mp_percent="100" e="1"/></effects></skill_template>
    <skill_template skill_id="991103" activation="ACTIVE" skilltype="MAGICAL" duration="1000" stack="SP_DOT" lvl="1"><properties first_target="TARGET" target_relation="ENEMY" target_type="ONLYONE"/><effects><spellatk value="80" checktime="2000" duration2="12000" e="1"/></effects></skill_template>
    <skill_template skill_id="991104" activation="ACTIVE" skilltype="MAGICAL" duration="0"><properties first_target="TARGET" target_relation="ENEMY" target_type="ONLYONE"/><startconditions><chain category="SP_2TH" precategory="SP_1TH" time="4000"/></startconditions><effects><spellatkdraininstant value="300" hp_percent="100" mp_percent="50" e="1"/></effects></skill_template>
    <skill_template skill_id="991105" activation="ACTIVE" skilltype="MAGICAL" duration="0"><properties first_target="TARGET" target_relation="ENEMY" target_type="ONLYONE"/><effects><spellatkdraininstant value="300" hp_percent="0" mp_percent="0" e="1"/></effects></skill_template>
    <skill_template skill_id="991106" activation="ACTIVE" skilltype="MAGICAL" duration="0" stack="SP_WEAK"><properties first_target="TARGET" target_relation="ENEMY" target_type="ONLYONE"/><effects><spellatkinstant value="100" e="1"/><statdown duration2="12000" e="2"><change stat="MAGICAL_RESIST" value="-100" func="ADD"/></statdown></effects></skill_template>
   </skill_data>
   """));
  bot.learned=new PlayerSkillList(data.getSkillTemplates().stream().map(s->new PlayerSkillEntry(s.getSkillId(),1,0,PersistentState.NEW)).toList());
  check(choose(991101,991103).equals("spell:991103"),"Missing periodic upkeep beats filler");
  bot.life.mp=300;check(choose(991101,991102,991103).equals("spell:991102"),"Low MP uses learned restorative damage before DoT/filler");
  check(score(991105)<score(991102),"Drain tag without positive native HP/MP recovery is not restoration");
  check(bot.life.mp==300&&bot.life.hp==1000,"Planning spends no MP or grants HP");
  bot.life.mp=1000;bot.life.hp=600;check(choose(991101,991102,991103).equals("spell:991102"),"Injured caster prefers native HP-recovering damage");
  bot.life.hp=1000;check(choose(991101,991102,991103).equals("spell:991103"),"Healthy/full-MP caster returns to DoT upkeep");
  check(choose(991101,991103,991106).equals("spell:991106"),"Missing native vulnerability precedes periodic upkeep");
  target.effects.observed.add(observed(991106,1,9000));check(score(991106)<19,"Existing vulnerability does not repeatedly preempt damage");target.effects.observed.clear();
  target.effects.observed.add(observed(991103,1,9000));check(choose(991101,991103).equals("spell:991101"),"Active periodic effect is not clipped");target.effects.observed.clear();
  target.effects.observed.add(observed(991103,1,1000));check(choose(991101,991103).equals("spell:991103"),"Final native tick window refreshes periodic damage");target.effects.observed.clear();
  target.effects.observed.add(observed(991103,2,1000));check(choose(991101,991103).equals("spell:991101"),"Final native usefulness preserves stronger effects");target.effects.observed.clear();
  bot.life.mp=300;check(choose(991102,991104).equals("spell:991102"),"Unavailable native chain does not steal restorative priority");
  bot.chains.updateChain("SP_1TH",0);int uses=bot.chains.getCurrentChainCount("SP_1TH");
  check(choose(991102,991103,991104).equals("spell:991104"),"Admitted native follow-up precedes restorative and periodic damage");
  check(bot.chains.getCurrentChainCount("SP_1TH")==uses,"Planning never consumes native chain");bot.chains.resetChain();
  bot.life.mp=1000;target.life.hp=200;check(choose(991101,991102,991103).equals("spell:991102"),"Low-health enemy gets direct native drain, not pure DoT setup");target.life.hp=1000;
  bot.life.mp=10;check(choose(991101,991102).equals("weapon"),"Unaffordable restorative attack cannot grant free MP or strand fallback");
  bot.life.mp=1000;bot.disabled=true;check(choose(991101,991102,991103).equals("weapon"),"Disabled/cooldown spells keep native weapon fallback");bot.disabled=false;
  bot.pc=PlayerClass.GLADIATOR;check(score(991101)==13,"Unrelated classes keep existing priority");bot.pc=PlayerClass.SPIRIT_MASTER;
  check(PlayerBotSpiritmaster.strategy(PlayerClass.SORCERER).equals("sorcerer single target"),"Sorcerer strategy preserved");
  check(PlayerBotSpiritmaster.strategy(PlayerClass.CLERIC).equals("class skills"),"Cleric support strategy preserved");
  var nativeData=(SkillData)context.createUnmarshaller().unmarshal(Path.of("game-server/data/static_data/skills/skill_templates.xml").toFile());
  for(int id:new int[]{3640,3625}) {
   var skill=nativeData.getSkillTemplate(id);
   check(PlayerBotSorcerer.singleTarget(skill)&&PlayerBotSkills.classify(skill)==PlayerBotRules.SkillKind.DAMAGE,"Native Backdraft family is single-target damage: "+id);
   check(PlayerBotSpiritmaster.restores(skill,true)&&PlayerBotSpiritmaster.restores(skill,false),"Native HP/MP percentages drive restoration: "+id);
   check(PlayerBotSpiritmaster.band(skill,false,false,false,100,30,100,0)>18,"Native Backdraft benefits from confirmed missing MP-recovery priority: "+id);
  }
  // Native Command: Kamikaze (3838) sacrifices the spirit and must be excluded; normal pet orders stay PET_ORDER.
  var kamikaze=nativeData.getSkillTemplate(3838);
  check(PlayerBotSkills.classify(kamikaze)==PlayerBotRules.SkillKind.UNSUPPORTED,"Native Command: Kamikaze is excluded so SM bots do not blow up their spirit");
  for(int id:new int[]{3835,3837,3643,3548,3836,3853})
   check(PlayerBotSkills.classify(nativeData.getSkillTemplate(id))==PlayerBotRules.SkillKind.PET_ORDER,"Normal native pet order remains PET_ORDER: "+id);
  // Anti-spam summon gating: MP floor, owner movement, target durability and backoff.
  check(!PlayerBotSpiritmaster.canSummon(true,100,false,false,false,false,100,60_000),"Existing spirit never triggers resummon");
  check(!PlayerBotSpiritmaster.canSummon(false,100,false,false,true,false,100,60_000),"Moving owner pauses idle 4.5s summon cast");
  check(!PlayerBotSpiritmaster.canSummon(false,20,false,false,false,false,100,60_000),"Low MP blocks idle resummon so recovery runs first");
  check(!PlayerBotSpiritmaster.canSummon(false,100,false,false,false,false,100,5_000),"Idle backoff prevents rapid resummon loops");
  check(PlayerBotSpiritmaster.canSummon(false,60,false,false,false,false,100,15_000),"Stationary healthy SM summons out of combat");
  check(!PlayerBotSpiritmaster.canSummon(false,35,false,true,false,true,80,60_000),"Mid-fight resummon requires >= 40% MP");
  check(!PlayerBotSpiritmaster.canSummon(false,80,false,true,false,false,30,60_000),"Mid-fight resummon skips nearly-dead non-durable mobs");
  check(!PlayerBotSpiritmaster.canSummon(false,80,false,true,false,true,80,10_000),"Mid-fight backoff blocks repeated combat resummons");
  check(PlayerBotSpiritmaster.canSummon(false,80,false,true,false,false,75,30_000),"Healthy SM resummons on fresh durable fight after backoff");
  check(PlayerBotSpiritmaster.summonPriority(12,false)<41 && PlayerBotSpiritmaster.summonPriority(12,true)<30,"Summon priority stays below MP recovery and emergency actions");
  // Rotation tiering on native SM skills: DoT > instant nuke > fast CD nuke > CD nuke > 0-CD cast filler (Flame Bolt).
  double bolt=PlayerBotSpiritmaster.band(nativeData.getSkillTemplate(1282),false,false,false,100,100,100,3);
  double choke=PlayerBotSpiritmaster.band(nativeData.getSkillTemplate(3593),false,false,false,100,100,100,3);
  double scour=PlayerBotSpiritmaster.band(nativeData.getSkillTemplate(3751),false,false,false,100,100,100,3);
  double push=PlayerBotSpiritmaster.band(nativeData.getSkillTemplate(3834),false,false,false,100,100,100,3);
  double weaken=PlayerBotSpiritmaster.band(nativeData.getSkillTemplate(3588),false,false,false,100,100,100,3);
  double pushChain=PlayerBotSpiritmaster.band(nativeData.getSkillTemplate(3834),true,false,false,100,100,100,3);
  double erosion=PlayerBotSpiritmaster.band(nativeData.getSkillTemplate(1447),false,true,false,100,100,100,3);
  check(pushChain>erosion && erosion>weaken && weaken>push && push>scour && scour>choke && choke>bolt,"SM rotation prefers Ritual Push chain, DoTs, Weaken Spirit, instant nukes and CD nukes over Flame Bolt filler");
  // Native brand wire IDs (verified from live Game.dll v5_tactics_sign1..16) and Fear classification/rules.
  check(java.util.Arrays.equals(PlayerBotMarks.ATTACK_BRANDS,new int[]{0,1,2,3,4,5})
   && PlayerBotMarks.SLEEP_BRAND==6 && PlayerBotMarks.FEAR_BRAND==13,"Native brand wire IDs match Game.dll v5_tactics_sign1..16 (1-6, Zzz=6, Skull=13)");
  for(int fearId:new int[]{3775,19,20,3589,3591,3592,3629}) {
   var fearSkill=nativeData.getSkillTemplate(fearId);
   check(PlayerBotMarks.isFear(fearSkill) && !PlayerBotMarks.longControl(fearSkill),"SM fear skill uses dedicated fear mark rather than Zzz sleep mark: "+fearId);
   check(PlayerBotSkills.classify(fearSkill)==PlayerBotRules.SkillKind.CONTROL,"SM fear skill classifies as CONTROL (not DAMAGE via statdown): "+fearId);
   check(!PlayerBotDefense.useful(bot,PlayerBotRules.Role.RANGED,new PlayerBotSkills.Entry(fearSkill,1,PlayerBotRules.SkillKind.CONTROL,25),
    (com.aionemu.gameserver.model.gameobjects.Npc)PlayerBotSorcererCheck.unsafe.allocateInstance(com.aionemu.gameserver.model.gameobjects.Npc.class),List.of()),
    "PvE NPC never triggers SM fear autonomously: "+fearId);
  }
  // PvP Fear stays usable against unheld enemy players and feared targets remain attackable (only Sleep breaks on damage).
  var fearEntry=new PlayerBotSkills.Entry(nativeData.getSkillTemplate(3775),1,PlayerBotRules.SkillKind.CONTROL,25);
  check(PlayerBotPvp.controlUseful(fearEntry,target),"World PvP SM fear is useful against an unheld player target");
  target.effects.observed.add(new Effect(bot,target,nativeData.getSkillTemplate(3775),1){@Override public long getRemainingTimeMillis(){return 8000;}});
  check(!PlayerBotPvp.sleepHeld(target),"Feared PvP target is not treated as sleep-held so SM keeps damaging it");
  target.effects.observed.clear();
  // Earth Spirit preference once learned (Lv16+) while staying below MP recovery and combat interrupts.
  var earthElyos=nativeData.getSkillTemplate(3662);var earthAsmo=nativeData.getSkillTemplate(3663);
  for(int otherId:new int[]{3728,3729,3704,3705,3682,3683,3788,3789}) {
   var other=nativeData.getSkillTemplate(otherId);
   check(PlayerBotSpiritmaster.summonPriority(earthElyos,false)>PlayerBotSpiritmaster.summonPriority(other,false)
    && PlayerBotSpiritmaster.summonPriority(earthAsmo,true)>PlayerBotSpiritmaster.summonPriority(other,true),
    "Earth Spirit outranks other spirits in idle and combat: "+otherId);
  }
  check(PlayerBotSpiritmaster.summonPriority(earthElyos,false)<41 && PlayerBotSpiritmaster.summonPriority(earthElyos,true)<30,
   "Earth Spirit summon stays below MP recovery and emergency heals");
  // Hybrid SM DoTs (spellatkinstant + spellatk) must not be clipped early while active on a healthy target.
  var erosionMax=nativeData.getSkillTemplate(1459);
  var erosionEntry=new PlayerBotSkills.Entry(erosionMax,1,PlayerBotRules.SkillKind.DAMAGE,25);
  check(PlayerBotSpiritmaster.damage(bot,erosionEntry,target,List.of(),3)>18,"Missing Erosion is applied at DoT priority");
  check(PlayerBotSpiritmaster.damage(bot,erosionEntry,target,List.of(new PlayerBotOffense.Active(erosionMax,1,9000)),3)==0,
   "Active Erosion with 9s left is never clipped early on a healthy target");
  check(PlayerBotSpiritmaster.damage(bot,erosionEntry,target,List.of(new PlayerBotOffense.Active(erosionMax,1,2000)),3)>18,
   "Expiring Erosion refreshes in its final tick window");
  target.life.hp=200;
  check(PlayerBotSpiritmaster.damage(bot,erosionEntry,target,List.of(new PlayerBotOffense.Active(erosionMax,1,9000)),3)>0,
   "Low-HP execute still permits instant Erosion burst");
  target.life.hp=1000;
  // Multi-buff counter-dispel scoring: 3-buff Ignite Aether beats 1-buff Dispel Magic on 3 buffs; Dispel Magic wins on 1 buff.
  var dispelMagic=new PlayerBotSkills.Entry(nativeData.getSkillTemplate(3570),1,PlayerBotRules.SkillKind.DAMAGE,25);
  var igniteAether=new PlayerBotSkills.Entry(nativeData.getSkillTemplate(3540),1,PlayerBotRules.SkillKind.DAMAGE,25);
  var magicImplosion=new PlayerBotSkills.Entry(nativeData.getSkillTemplate(3555),1,PlayerBotRules.SkillKind.DAMAGE,25);
  var buffSkill1=nativeData.getSkillTemplate(1155); // Stone Skin (SHIELD, BUFF, req_dispel_level=1, power=10)
  check(PlayerBotEnemyUtility.purgeScore(bot,magicImplosion,target)==0,"0-buff target gives 0 purge score for Magic Implosion");
  var e1=new Effect(target,target,buffSkill1,1){@Override public long getRemainingTimeMillis(){return 30000;}};
  target.effects.observed.add(e1);
  double s1Dispel=PlayerBotEnemyUtility.purgeScore(bot,dispelMagic,target);
  double s1Ignite=PlayerBotEnemyUtility.purgeScore(bot,igniteAether,target);
  check(s1Dispel>0 && s1Dispel>s1Ignite,"Single-buff target prefers short-CD Dispel Magic over 3-buff Ignite Aether");
  target.effects.observed.add(new Effect(target,target,buffSkill1,1){@Override public long getRemainingTimeMillis(){return 30000;}});
  target.effects.observed.add(new Effect(target,target,buffSkill1,1){@Override public long getRemainingTimeMillis(){return 30000;}});
  double s3Dispel=PlayerBotEnemyUtility.purgeScore(bot,dispelMagic,target);
  double s3Ignite=PlayerBotEnemyUtility.purgeScore(bot,igniteAether,target);
  double s3Implosion=PlayerBotEnemyUtility.purgeScore(bot,magicImplosion,target);
  check(s3Ignite>s3Dispel && s3Implosion>s3Dispel,"Multi-buff target rewards 3-buff Ignite Aether / Magic Implosion for counter-attack bonus");
  target.effects.observed.clear();
  // Skill deduplication + obsolete starter Mage suppression on Lv22+ SM.
  var oldSkillData=com.aionemu.gameserver.dataholders.DataManager.SKILL_DATA;
  com.aionemu.gameserver.dataholders.DataManager.SKILL_DATA=nativeData;
  try {
   var pcd=new com.aionemu.gameserver.model.gameobjects.player.PlayerCommonData(1001);
   var lvlField=com.aionemu.gameserver.model.gameobjects.player.PlayerCommonData.class.getDeclaredField("level");
   lvlField.setAccessible(true);lvlField.setInt(pcd,65);
   var padField=com.aionemu.gameserver.model.gameobjects.player.Player.class.getDeclaredField("playerAccountData");
   padField.setAccessible(true);padField.set(bot,new com.aionemu.gameserver.model.account.PlayerAccountData(pcd,null));
   bot.learned=new PlayerSkillList(List.of(
    new PlayerSkillEntry(1447,1,0,PersistentState.NEW), // Erosion I
    new PlayerSkillEntry(1459,1,0,PersistentState.NEW), // Erosion XIII
    new PlayerSkillEntry(1282,1,0,PersistentState.NEW), // Flame Bolt I
    new PlayerSkillEntry(1363,1,0,PersistentState.NEW), // Ice Chain I
    new PlayerSkillEntry(1403,1,0,PersistentState.NEW), // Blaze I
    new PlayerSkillEntry(1226,1,0,PersistentState.NEW), // Frozen Shock I
    new PlayerSkillEntry(3601,1,0,PersistentState.NEW)  // Vacuum Choke IX
   ));
   var readIds=PlayerBotSkills.read(bot).stream().map(e->e.template().getSkillId()).toList();
   check(readIds.contains(1459) && !readIds.contains(1447),"Skill reader deduplicates lower ranks per stack (keeps Erosion XIII, drops Erosion I)");
   check(!readIds.contains(1282) && !readIds.contains(1363) && !readIds.contains(1403) && !readIds.contains(1226) && readIds.contains(3601),
    "Lv65 SM suppresses obsolete Lv1-7 Mage starter skills while retaining SM toolkit");
   padField.set(bot,null);
  } finally { com.aionemu.gameserver.dataholders.DataManager.SKILL_DATA=oldSkillData; }
  // Healing Spirit (3590) heals injured pet even without debuffs; Earth Wall of Protection (22063) supports nearby injured/debuffed party players.
  check(PlayerBotHealing.heals(new PlayerBotSkills.Entry(nativeData.getSkillTemplate(3590),1,PlayerBotRules.SkillKind.CLEANSE,15)),
   "Healing Spirit is recognized as a pet heal as well as pet cleanse");
  var posField=com.aionemu.gameserver.model.gameobjects.VisibleObject.class.getDeclaredField("position");
  posField.setAccessible(true);
  var tmplField=com.aionemu.gameserver.model.gameobjects.VisibleObject.class.getDeclaredField("objectTemplate");
  tmplField.setAccessible(true);
  var defaultTmpl=new com.aionemu.gameserver.model.gameobjects.player.PlayerCommonData(1002);
  var spawnedField=com.aionemu.gameserver.world.WorldPosition.class.getDeclaredField("isSpawned");
  spawnedField.setAccessible(true);
  var wallOrder=new PlayerBotSkills.Entry(nativeData.getSkillTemplate(3569),1,PlayerBotRules.SkillKind.PET_ORDER,25);
  var wallActual=nativeData.getSkillTemplate(22063); // Earth Spirit Wall of Protection (PC-area heal+cleanse)
  var supportPet=(com.aionemu.gameserver.model.gameobjects.Summon)PlayerBotSorcererCheck.unsafe.allocateInstance(com.aionemu.gameserver.model.gameobjects.Summon.class);
  var petPos=new com.aionemu.gameserver.world.WorldPosition(210010000,100f,100f,100f,(byte)0);spawnedField.setBoolean(petPos,true);
  posField.set(supportPet,petPos);tmplField.set(supportPet,new com.aionemu.gameserver.model.templates.npc.NpcTemplate());
  var nearAlly=PlayerBotSorcererCheck.actor();nearAlly.pc=PlayerClass.CLERIC;
  var nearPos=new com.aionemu.gameserver.world.WorldPosition(210010000,103f,100f,100f,(byte)0);spawnedField.setBoolean(nearPos,true);
  posField.set(nearAlly,nearPos);tmplField.set(nearAlly,defaultTmpl);
  var farAlly=PlayerBotSorcererCheck.actor();farAlly.pc=PlayerClass.CLERIC;farAlly.life.hp=400;
  var farPos=new com.aionemu.gameserver.world.WorldPosition(210010000,140f,100f,100f,(byte)0);spawnedField.setBoolean(farPos,true);
  posField.set(farAlly,farPos);tmplField.set(farAlly,defaultTmpl);
  check(PlayerBotSpiritmaster.petSupportScore(bot,supportPet,wallOrder,wallActual,List.of(nearAlly),true)==0,
   "Earth Wall of Protection holds when nearby party members are healthy and clean");
  check(PlayerBotSpiritmaster.petSupportScore(bot,supportPet,wallOrder,wallActual,List.of(farAlly),true)==0,
   "Earth Wall of Protection ignores injured allies outside spirit AoE radius");
  nearAlly.life.hp=500;
  check(PlayerBotSpiritmaster.petSupportScore(bot,supportPet,wallOrder,wallActual,List.of(nearAlly),true)>0,
   "Earth Wall of Protection triggers for an injured nearby party player");
  // Ranger bow-only weapon guard & short-range kick guard.
  check(PlayerBotBuildRules.weaponAllowed(com.aionemu.gameserver.model.templates.item.enums.ItemGroup.BOW,PlayerClass.RANGER,PlayerBotRules.Role.RANGED)
   && !PlayerBotBuildRules.weaponAllowed(com.aionemu.gameserver.model.templates.item.enums.ItemGroup.DAGGER,PlayerClass.RANGER,PlayerBotRules.Role.RANGED)
   && !PlayerBotBuildRules.weaponAllowed(com.aionemu.gameserver.model.templates.item.enums.ItemGroup.SWORD,PlayerClass.RANGER,PlayerBotRules.Role.RANGED),
   "Ranger auto-gear stays bow-only");
  bot.pc=PlayerClass.RANGER;
  var kickEntry=new PlayerBotSkills.Entry(nativeData.getSkillTemplate(1098),1,PlayerBotRules.SkillKind.DAMAGE,4); // 4m range
  posField.set(bot,petPos);tmplField.set(bot,defaultTmpl);posField.set(target,nearPos);tmplField.set(target,defaultTmpl);
  check(PlayerBotClassRotations.damage(bot,kickEntry,target,List.of(),5)==0,"Ranger does not use short-range melee/kick skills when target is not attacking it");
  var targetFieldEarly=com.aionemu.gameserver.model.gameobjects.VisibleObject.class.getDeclaredField("target");
  targetFieldEarly.setAccessible(true);targetFieldEarly.set(target,bot);
  check(PlayerBotClassRotations.damage(bot,kickEntry,target,List.of(),5)>0,"Ranger allows defensive close-range kick when rushed and targeted in range");
  targetFieldEarly.set(target,null);posField.set(bot,null);tmplField.set(bot,null);posField.set(target,null);tmplField.set(target,null);
  bot.pc=PlayerClass.SPIRIT_MASTER;
  // Pet taunt safety: never rip aggro off a party tank or healthy human; allow solo or injured-ally peel.
  var pet=(com.aionemu.gameserver.model.gameobjects.Summon)PlayerBotSorcererCheck.unsafe.allocateInstance(com.aionemu.gameserver.model.gameobjects.Summon.class);
  bot.setSummon(pet);
  var tank=PlayerBotSorcererCheck.actor();tank.pc=PlayerClass.TEMPLAR;
  var squishy=PlayerBotSorcererCheck.actor();squishy.pc=PlayerClass.CLERIC;squishy.life.hp=400;
  var healthyHuman=PlayerBotSorcererCheck.actor();healthyHuman.pc=PlayerClass.GLADIATOR;healthyHuman.life.hp=800;
  var targetField=com.aionemu.gameserver.model.gameobjects.VisibleObject.class.getDeclaredField("target");
  targetField.setAccessible(true);
  targetField.set(target,tank);
  check(!PlayerBotSpiritmaster.allowPetTaunt(bot,PlayerBotRules.Role.RANGED,target,List.of(bot,tank)),"DPS SM spirit never taunts off a party Tank");
  check(PlayerBotSpiritmaster.allowPetTaunt(bot,PlayerBotRules.Role.RANGED,target,List.of(bot)),"Solo SM spirit retains taunt");
  targetField.set(target,healthyHuman);
  check(!PlayerBotSpiritmaster.allowPetTaunt(bot,PlayerBotRules.Role.RANGED,target,List.of(bot,healthyHuman)),"DPS SM spirit never taunts off a healthy human owner");
  targetField.set(target,squishy);
  check(PlayerBotSpiritmaster.allowPetTaunt(bot,PlayerBotRules.Role.RANGED,target,List.of(bot,squishy)),"SM spirit peels off an injured non-tank ally");
  targetField.set(target,pet);
  check(!PlayerBotSpiritmaster.allowPetTaunt(bot,PlayerBotRules.Role.RANGED,target,List.of(bot,squishy)),"SM spirit skips taunt when it already holds aggro");
  bot.setSummon(null);targetField.set(target,null);
  // Stuck watchdog must not dismiss a spirit that is actively moving or planning a route.
  check(!PlayerBotPets.stuckExpired(28,true,true,false,false,20_000),"Actively running spirit is never dismissed as stuck");
  check(!PlayerBotPets.stuckExpired(20,true,false,false,false,20_000),"Spirit within 25m is not prematurely dismissed");
  check(!PlayerBotPets.stuckExpired(28,true,false,true,false,20_000),"Spirit planning a route is not dismissed");
  check(PlayerBotPets.stuckExpired(28,true,false,false,false,12_500),"Truly stalled distant guard spirit still falls back to release");
  // Same-map relocation guard protects live bot spirit from range dismissal during master respawn.
  var sc=new com.aionemu.gameserver.controllers.SummonController();
  sc.setRelocatingWithMaster(true);
  check(sc.checkMasterRange(),"Relocating spirit stays protected during same-map master relocation");
  sc.setRelocatingWithMaster(false);
  for(var pc:PlayerClass.values())check(PlayerBotSpiritmaster.applies(pc)==(pc==PlayerClass.SPIRIT_MASTER),"Bounded Spiritmaster-only policy: "+pc);
  check(!com.aionemu.gameserver.configs.main.PlayerBotConfig.APPEARANCE_ENABLED,"Unfinished outfit feature stays disabled in full build");
  check(PlayerBotAppearance.inventory(null,List.of()).isEmpty(),"Disabled outfit inventory requires no owner/DB access");
  try{PlayerBotAppearance.configure(null,0,0,false);throw new AssertionError("Unfinished outfit route enabled");}catch(IllegalArgumentException expected){check(true,"Unfinished route fails before touching actors");}
  System.out.println("OK: "+checks+" Spiritmaster native metadata, offense/resource/chain/engine and release-gate checks; no casts/world/DB");
 }
}
