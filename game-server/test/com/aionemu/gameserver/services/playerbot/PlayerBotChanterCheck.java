package com.aionemu.gameserver.services.playerbot;

import java.io.StringReader;
import java.lang.reflect.*;
import java.nio.file.Path;
import java.util.*;
import jakarta.xml.bind.JAXBContext;
import sun.misc.Unsafe;
import com.aionemu.gameserver.controllers.attack.AggroList;
import com.aionemu.gameserver.dataholders.*;
import com.aionemu.gameserver.model.PlayerClass;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.skill.*;
import com.aionemu.gameserver.model.gameobjects.Persistable.PersistentState;
import com.aionemu.gameserver.model.stats.calc.*;
import com.aionemu.gameserver.model.stats.container.*;
import com.aionemu.gameserver.model.templates.npc.NpcRating;
import com.aionemu.gameserver.model.templates.npc.NpcTemplate;
import com.aionemu.gameserver.skillengine.effect.AuraEffect;
import com.aionemu.gameserver.skillengine.model.*;
import static com.aionemu.gameserver.services.playerbot.PlayerBotRules.*;
import static com.aionemu.gameserver.services.playerbot.PlayerBotEngine.*;

/** Real Session recipient/priority/final gates and arbitration; no native auras, casts, world, DB or IDs. */
public final class PlayerBotChanterCheck {
 static int checks;static Unsafe unsafe;static Actor bot,ally;static SkillData data;
 static PlayerBotSession session;static Method recipient,priority;static Constructor<?> cast;
 static class Stats extends PlayerBotClericCheck.Stats {
  int rangeBoost=100;
  @Override protected Stat2 getStat(StatEnum stat,float base,Set<com.aionemu.gameserver.utils.stats.CalculationType> types){return stat==StatEnum.BOOST_MANTRA_RANGE?new AdditionStat(stat,rangeBoost,null):super.getStat(stat,base,types);}
 }
  static class Actor extends PlayerBotClericCheck.Actor {
  boolean flying;float x,z;int world=1,instance=1;
  Actor(){super();}
  @Override public boolean isFlying(){return flying;}
  @Override public float getX(){return x;}@Override public float getZ(){return z;}
  @Override public int getWorldId(){return world;}@Override public int getInstanceId(){return instance;}
 }
 static class FakeNpcLife extends NpcLifeStats {
  int maxHp;
  FakeNpcLife(){super(null);}
  @Override public int getMaxHp(){return maxHp;}
 }
 static class FakeNpc extends Npc {
  NpcTemplate tmpl;FakeNpcLife life;
  FakeNpc(){super(null,null,null);}
  @Override public NpcTemplate getObjectTemplate(){return tmpl;}
  @Override public NpcLifeStats getLifeStats(){return life;}
  @Override public boolean isDead(){return false;}
  @Override public boolean isSpawned(){return true;}
 }
 static Npc fakeNpc(NpcRating rating,int maxHp)throws Exception {
  var n=(FakeNpc)unsafe.allocateInstance(FakeNpc.class);
  n.tmpl=(NpcTemplate)unsafe.allocateInstance(NpcTemplate.class);
  PlayerBotClericCheck.field(n.tmpl,NpcTemplate.class,"rating",rating);
  n.life=(FakeNpcLife)unsafe.allocateInstance(FakeNpcLife.class);n.life.maxHp=maxHp;
  return n;
 }
 static Actor actor(int id)throws Exception {
  var a=(Actor)unsafe.allocateInstance(Actor.class);a.id=id;a.spawned=true;a.pc=PlayerClass.CHANTER;a.world=a.instance=1;
  a.life=(PlayerBotSorcererCheck.Life)unsafe.allocateInstance(PlayerBotSorcererCheck.Life.class);a.life.hp=a.life.mp=1000;
  var stats=(Stats)unsafe.allocateInstance(Stats.class);stats.rangeBoost=100;a.stats=stats;
  a.effects=new PlayerBotSorcererCheck.Effects(a);a.move=new PlayerBotSorcererCheck.Move(a);a.chains=new ChainSkills();a.learned=new PlayerSkillList();
  PlayerBotClericCheck.field(a,Creature.class,"aggroList",new AggroList(a));return a;
 }
 static void check(boolean value,String why){checks++;if(!value)throw new AssertionError(why);}
 static PlayerBotSkills.Entry entry(int id){var s=data.getSkillTemplate(id);return new PlayerBotSkills.Entry(s,1,PlayerBotSkills.classify(s),25);}
 static Creature recipient(int id,boolean combat)throws Exception{return (Creature)recipient.invoke(session,entry(id),List.of(bot,ally),null,combat);}
 static double score(int id,boolean combat)throws Exception{return (double)priority.invoke(session,entry(id),id==991320?ally:bot,combat,List.of(bot,ally));}
 static Action action(int id)throws Exception{return action(id,List.of());}
 static Action action(int id,List<? extends Creature> enemies)throws Exception{return (Action)cast.newInstance(session,entry(id),id==991320?ally:bot,enemies);}
 static void observe(int...ids){bot.effects.observed.clear();for(int id:ids)bot.effects.observed.add(new Effect(bot,bot,entry(id).template(),1));}
 static String choose(int...ids)throws Exception {
  var engine=new PlayerBotEngine();var plan=new PlayerBotStrategyComposition.Plan(State.COMBAT);
  for(int id:ids){var actual=action(id);boolean admitted=id==991320 || recipient(id,true)!=null;double score=score(id,true);
   plan.triggers(PlayerBotChanter.strategy(bot.pc),State.COMBAT).add(new Trigger(()->admitted && score>0,new Action(){
    public String name(){return "skill:"+id;}public boolean isUseful(){return actual.isUseful();}public boolean isPossible(){return actual.isPossible();}public boolean execute(){return true;}
   },()->score));}
  plan.defaults("native melee fallback",new Action(){public String name(){return "melee";}public boolean isUseful(){return true;}public boolean isPossible(){return true;}public boolean execute(){return true;}},5,State.COMBAT);
  check(plan.tick(engine,64),"Fresh engine resolves actual final gates or existing fallback");return engine.getLastAction();
 }
 static String mantra(int id,int payload,String subtype,String first) {
  return "<skill_template skill_id=\""+id+"\" lvl=\"1\" activation=\"TOGGLE\" duration=\"0\" skillsubtype=\""+subtype+"\" tslot=\"NOSHOW\" stack=\"M_"+id+"\"><properties first_target=\""+first+"\" target_relation=\"FRIEND\" target_type=\"ONLYONE\"/><endconditions><mp value=\"500\"/></endconditions><effects><aura skill_id=\""+payload+"\" distance=\"25\" distance_z=\"10\" effectid=\""+id+"\" e=\"1\"/></effects></skill_template>";
 }
 public static void main(String[] args)throws Exception {PlayerBotMetadataCheck.defaults();
  var f=Unsafe.class.getDeclaredField("theUnsafe");f.setAccessible(true);unsafe=(Unsafe)f.get(null);bot=actor(810002);ally=actor(810003);ally.pc=PlayerClass.SORCERER;
  var group=(PlayerBotClericCheck.Group)unsafe.allocateInstance(PlayerBotClericCheck.Group.class);group.members=List.of(bot,ally);bot.group=ally.group=group;
  var xml=new StringBuilder("<skill_data>");for(int i=1;i<=6;i++)xml.append(mantra(991300+i,991310+i,"CHANT","ME"));
  xml.append(mantra(991307,991311,"BUFF","ME")).append(mantra(991308,991399,"CHANT","ME")).append(mantra(991309,991311,"CHANT","TARGET"));
  xml.append("""
   <skill_template skill_id="991311" activation="ACTIVE"><effects><statup e="1"><change stat="PHYSICAL_ATTACK" value="10" func="ADD"/></statup></effects></skill_template>
   <skill_template skill_id="991312" activation="ACTIVE"><effects><statup e="1"><change stat="PHYSICAL_DEFENSE" value="10" func="ADD"/></statup></effects></skill_template>
   <skill_template skill_id="991313" activation="ACTIVE"><effects><mpheal value="50" checktime="2000" duration2="10000" e="1"/></effects></skill_template>
   <skill_template skill_id="991314" activation="ACTIVE"><effects><heal value="50" checktime="2000" duration2="10000" e="1"/></effects></skill_template>
   <skill_template skill_id="991315" activation="ACTIVE"><effects><statup e="1"><change stat="FLY_SPEED" value="100" func="ADD"/></statup></effects></skill_template>
   <skill_template skill_id="991316" activation="ACTIVE"><effects><statup e="1"><change stat="SPEED" value="100" func="ADD"/></statup></effects></skill_template>
   <skill_template skill_id="991320" activation="ACTIVE" duration="0"><properties first_target="TARGETORME" target_relation="FRIEND" target_type="ONLYONE"/><effects><healinstant value="300" e="1"/></effects></skill_template>
   <skill_template skill_id="991321" activation="ACTIVE" duration="2000"><properties first_target="TARGETORME" target_relation="FRIEND" target_type="ONLYONE"/><effects><healinstant value="400" e="1"/></effects></skill_template>
   </skill_data>
   """);
  var context=JAXBContext.newInstance(SkillData.class);data=(SkillData)context.createUnmarshaller().unmarshal(new StringReader(xml.toString()));DataManager.SKILL_DATA=data;DataManager.MATERIAL_DATA=new MaterialData();
  bot.learned=new PlayerSkillList(data.getSkillTemplates().stream().filter(s->s.getSkillId()<=991309 || s.getSkillId()==991320).map(s->new PlayerSkillEntry(s.getSkillId(),1,0,PersistentState.NEW)).toList());
  session=PlayerBotMetadataCheck.sessionDefaults((PlayerBotSession)unsafe.allocateInstance(PlayerBotSession.class));PlayerBotClericCheck.field(session,PlayerBotSession.class,"bot",bot);PlayerBotClericCheck.field(session,PlayerBotSession.class,"owner",bot);PlayerBotClericCheck.field(session,PlayerBotSession.class,"role",Role.SUPPORT);
  PlayerBotClericCheck.field(session,PlayerBotSession.class,"skills",bot.learned.getAllSkills().stream().map(s->entry(s.getSkillId())).toList());
  recipient=PlayerBotSession.class.getDeclaredMethod("recipient",PlayerBotSkills.Entry.class,List.class,com.aionemu.gameserver.model.gameobjects.Creature.class,boolean.class);recipient.setAccessible(true);
  priority=PlayerBotSession.class.getDeclaredMethod("priority",PlayerBotSkills.Entry.class,Creature.class,boolean.class,List.class);priority.setAccessible(true);
  cast=Class.forName(PlayerBotSession.class.getName()+"$CastAction").getDeclaredConstructors()[0];cast.setAccessible(true);
  check(entry(991301).kind()==SkillKind.BUFF && entry(991301).template().isToggle(),"Existing classifier already understands native mantra toggles");
  check(recipient(991301,true)==bot,"Final combat recipient now admits missing learned native mantra");
  check(recipient(991301,false)==bot,"Existing noncombat setup remains admitted");
  check(choose(991301).equals("skill:991301"),"Combat setup reaches final cast gates and engine");
  check(recipient(991307,true)==null && recipient(991309,true)==null,"Other/non-self toggles keep existing combat veto");
  check(score(991308,true)==0,"Unresolved native aura payload cannot gain invented support priority");
  ally.life.mp=300;check(choose(991301,991303).equals("skill:991303"),"Low party MP ranks native mana support before generic offense support");
  check(bot.life.mp==1000 && ally.life.mp==300 && bot.effects.observed.isEmpty(),"Mantra planning grants no MP or auras");ally.life.mp=1000;
  ally.life.hp=200;check(choose(991301,991304,991320).equals("skill:991320"),"Critical direct recovery outranks mantra setup");ally.life.hp=1000;
  check(score(991305,true)==0 && score(991305,false)==0,"Grounded party does not spend a new slot on flight-only support");
  ally.flying=true;check(score(991305,true)>0,"Actual nearby flying party member gains flight-support setup");ally.flying=false;
  double stationary=score(991306,false);ally.move.moving=true;check(score(991306,false)>stationary,"Native walking support responds to noncombat travel");ally.move.moving=false;
  observe(991301);check(recipient(991301,true)==null && !action(991301).isUseful(),"Active mantra never toggled off by planning/final gate");
  check(choose(991301,991303).equals("skill:991303"),"Fill a missing slot while retaining an active mantra");
  observe(991301,991302,991303);var held=List.copyOf(bot.effects.observed);
  check(bot.effects.getAbnormalEffects().isEmpty(),"Native icon snapshot excludes active NOSHOW mantras");
  check(PlayerBotBuffs.active(bot.effects).size()==3,"Slot snapshot retains all three hidden active mantra toggles");
  check(recipient(991304,true)==null && !action(991304).isUseful(),"Three native mantra slots cannot be evicted or exceeded");
  check(choose(991304).equals("melee") && held.equals(bot.effects.observed),"Full stable set retains melee fallback and exact observed effects");observe();
  bot.life.hp=540;check(recipient(991301,true)==null,"Existing low caster HP preparation guard retained");bot.life.hp=1000;
  bot.life.mp=340;check(recipient(991301,true)==null,"Existing low caster MP preparation guard retained");
  bot.life.mp=400;check(choose(991301).equals("melee"),"Actual native cost gate blocks unaffordable setup");bot.life.mp=1000;
  bot.disabled=true;check(choose(991301).equals("melee"),"Native cooldown/disabled gate keeps fallback");bot.disabled=false;
  var aura=(AuraEffect)entry(991303).template().getEffects().getEffects().getFirst();
  ally.life.mp=300;check(PlayerBotChanter.recipients(bot,aura,List.of(bot,ally)).size()==2,"Native aura distance includes nearby ally");
  ally.x=30;check(PlayerBotChanter.recipients(bot,aura,List.of(bot,ally)).size()==1,"Out-of-range ally excluded from need scoring");
  ((Stats)bot.stats).rangeBoost=200;check(PlayerBotChanter.recipients(bot,aura,List.of(bot,ally)).size()==2,"Native mantra-range stat boost respected");((Stats)bot.stats).rangeBoost=100;ally.x=0;
  ally.z=11;check(PlayerBotChanter.recipients(bot,aura,List.of(bot,ally)).size()==1,"Native vertical range respected");ally.z=0;
  ally.instance=2;check(PlayerBotChanter.recipients(bot,aura,List.of(bot,ally)).size()==1,"Other instance cannot affect support scoring");ally.instance=1;
  ally.world=2;check(PlayerBotChanter.recipients(bot,aura,List.of(bot,ally)).size()==1,"Other world cannot affect support scoring");ally.world=1;
  ally.life.hp=0;check(PlayerBotChanter.recipients(bot,aura,List.of(bot,ally)).size()==1,"Dead party member excluded");ally.life.hp=1000;ally.life.mp=1000;
  for(var pc:PlayerClass.values()){
   bot.pc=pc;check(PlayerBotCombatBuffs.useful(pc,Role.SUPPORT,entry(991301).template(),100,100)==(pc==PlayerClass.CHANTER),"Only Chanter gains combat mantra admission: "+pc);
   if(pc!=PlayerClass.CHANTER)check(Double.isNaN(PlayerBotChanter.support(bot,entry(991301),bot,List.of(bot,ally),true)),"Other class priority unchanged: "+pc);
  }bot.pc=PlayerClass.CHANTER;
  check(PlayerBotChanter.strategy(PlayerClass.CLERIC).equals("cleric recovery"),"Cleric recovery strategy retained");
  check(PlayerBotChanter.strategy(PlayerClass.SPIRIT_MASTER).equals("spiritmaster single target"),"Spiritmaster strategy retained");
  var nativeData=(SkillData)context.createUnmarshaller().unmarshal(Path.of("game-server/data/static_data/skills/skill_templates.xml").toFile());DataManager.SKILL_DATA=nativeData;
  var singer=actor(810006);
  var prayer=new PlayerSkillEntry(1689,1,0,PersistentState.NEW);
  singer.learned=new PlayerSkillList(List.of(prayer));
  check(PlayerBotSkills.read(singer).stream().anyMatch(e->e.template().getSkillId()==1689),"Prayer without Rock");
  singer.learned=new PlayerSkillList(List.of(prayer,new PlayerSkillEntry(1756,1,0,PersistentState.NEW)));
  var choices=PlayerBotSkills.read(singer);
  check(choices.size()==1 && choices.getFirst().template().getSkillId()==1756 && choices.getFirst().kind()==SkillKind.BUFF,"Rock over Prayer");
  check(PlayerBotBuffs.canAdd(PlayerClass.CHANTER,nativeData.getSkillTemplate(1756),List.of(nativeData.getSkillTemplate(1689))),"Upgrade Prayer");
  check(!PlayerBotBuffs.canAdd(PlayerClass.CHANTER,nativeData.getSkillTemplate(1689),List.of(nativeData.getSkillTemplate(1756))),"No downgrade");
  System.out.println("OK: 4 Rock checks");
  for(int id:new int[]{1648,1657,1714,1746,1809,1899}){
   var s=nativeData.getSkillTemplate(id);check(PlayerBotChanter.mantra(s),"Real Chanter mantra metadata: "+id);
   var a=(AuraEffect)s.getEffects().getEffects().getFirst();check(nativeData.getSkillTemplate(a.getSkillId())!=null && a.getDistance()==25 && a.getDistanceZ()==10,"Native linked payload and range: "+id);
   check(PlayerBotCombatBuffs.useful(PlayerClass.CHANTER,Role.SUPPORT,s,100,100),"Real missing mantra admitted in combat: "+id);
  }
  check(!PlayerBotBuffs.canAdd(PlayerClass.CHANTER,nativeData.getSkillTemplate(1809),List.of(nativeData.getSkillTemplate(1648))),"Existing native flight/walking mantra conflict remains protected");
  // Exercise the real native controller snapshot, not a fixture that exposes
  // hidden toggles through the icon-facing API. No effect is applied or started.
  var nativeController=new com.aionemu.gameserver.controllers.effect.PlayerEffectController(bot);
  var mapField=com.aionemu.gameserver.controllers.effect.EffectController.class.getDeclaredField("abnormalEffectMap");mapField.setAccessible(true);
  @SuppressWarnings("unchecked") var nativeMap=(Map<String,Effect>)mapField.get(nativeController);
  for(int id:new int[]{1648,1746,1714}){var s=nativeData.getSkillTemplate(id);nativeMap.put(s.getStack(),new Effect(bot,bot,s,s.getLvl()));}
  check(nativeController.getAbnormalEffects().isEmpty(),"Actual native controller excludes the three active mantra toggles from visible abnormals");
  check(nativeController.getAllEffects().size()==3,"Actual native controller keeps the hidden active set");
  check(PlayerBotBuffs.active(nativeController).size()==3,"Production snapshot sees native hidden toggles");
  var passive=nativeData.getSkillTemplates().stream().filter(SkillTemplate::isPassive).findFirst().orElseThrow();
  var passiveField=com.aionemu.gameserver.controllers.effect.EffectController.class.getDeclaredField("passiveEffectMap");passiveField.setAccessible(true);
  passiveField.set(nativeController,Map.of(passive.getStack(),new Effect(bot,bot,passive,passive.getLvl())));
  check(nativeController.getAllEffects().size()==4,"Native full snapshot includes passive effects separately");
  check(PlayerBotBuffs.active(nativeController).size()==3,"Production buff capacity excludes native passives");
  check(!PlayerBotBuffs.canAdd(PlayerClass.CHANTER,nativeData.getSkillTemplate(1663),PlayerBotBuffs.active(nativeController)),"Healerul's native Shield Mantra 1663 cannot evict an occupied three-mantra set");
  check(nativeMap.size()==3,"Planning preserves every actual native effect without applying or ending an aura");
  nativeMap.remove(nativeData.getSkillTemplate(1714).getStack());
  check(PlayerBotBuffs.canAdd(PlayerClass.CHANTER,nativeData.getSkillTemplate(1663),PlayerBotBuffs.active(nativeController)),"Healerul's native Shield Mantra remains available when a real slot is free");
  // Combat vs. out-of-combat travel mantra swapping & cooldown hysteresis.
  DataManager.SKILL_DATA=data;
  PlayerBotChanter.forget(bot.getObjectId());
  check(score(991306,true)==0,"Walking-only speed mantra does not claim a combat slot");
  observe(991301,991302,991306);
  check(PlayerBotChanter.evictForSwap(bot,entry(991303).template(),List.of(bot,ally),true,100_000L)==entry(991306).template(),
   "Combat swap evicts active walking speed mantra for a combat mantra");
  var normalMob=fakeNpc(NpcRating.NORMAL,4_000);
  check(recipient(991303,true)==bot && action(991303,List.of(normalMob)).isUseful(),"Session recipient and CastAction admit combat mantra swap when travel mantra occupies a slot");
  check(PlayerBotChanter.evictForSwap(bot,entry(991306).template(),List.of(bot,ally),true,100_000L)==null,"Combat never swaps into a travel-only mantra");
  observe(991301,991302,991304);
  check(PlayerBotChanter.evictForSwap(bot,entry(991303).template(),List.of(bot,ally),true,100_000L)==null,"Pure combat mantras are not evicted in combat");
  check(PlayerBotChanter.evictForSwap(bot,entry(991306).template(),List.of(bot,ally),false,100_000L)==null,"Stationary out-of-combat party does not swap to travel mantra");
  ally.move.moving=true;ally.pc=PlayerClass.GLADIATOR;
  var travelEvict=PlayerBotChanter.evictForSwap(bot,entry(991306).template(),List.of(bot,ally),false,100_000L);
  check(travelEvict!=null && travelEvict.getSkillId()==991302,"Healthy moving party swaps weakest non-recovery combat mantra (991302) for walking speed mantra");
  check(recipient(991306,false)==bot && action(991306).isUseful(),"Session recipient and CastAction admit out-of-combat travel mantra swap when moving");
  ally.pc=PlayerClass.SORCERER;
  PlayerBotChanter.recordSwap(bot,100_000L);
  check(PlayerBotChanter.evictForSwap(bot,entry(991306).template(),List.of(bot,ally),false,105_000L)==null,"Travel swap hysteresis blocks thrashing inside 12s cooldown");
  check(PlayerBotChanter.evictForSwap(bot,entry(991306).template(),List.of(bot,ally),false,112_000L)!=null,"Travel swap resumes after 12s cooldown");
  PlayerBotChanter.forget(bot.getObjectId());
  ally.life.hp=700;
  check(PlayerBotChanter.evictForSwap(bot,entry(991306).template(),List.of(bot,ally),false,120_000L)==null,"Injured party below 85% HP keeps combat mantras");
  ally.life.hp=1000;ally.life.mp=400;
  check(PlayerBotChanter.evictForSwap(bot,entry(991306).template(),List.of(bot,ally),false,120_000L)==null,"Low-MP party below 50% MP keeps combat mantras");
  ally.life.mp=1000;ally.move.moving=false;observe();
  // Real native Word of Wind (1810) DP conservation: save for bosses, tough elites, 3+ mobs, or PvP.
  DataManager.SKILL_DATA=nativeData;
  var wordOfWind=nativeData.getSkillTemplate(1810);
  check(wordOfWind!=null && PlayerBotChanter.requiresDp(wordOfWind),"Native Word of Wind (1810) is detected as a DP skill");
  check(!PlayerBotCombatBuffs.nonCombatUseful(wordOfWind),"DP buff Word of Wind is never cast out of combat while idle");
  var weakElite=fakeNpc(NpcRating.ELITE,8_000);
  var toughElite=fakeNpc(NpcRating.ELITE,35_000);
  var heroBoss=fakeNpc(NpcRating.HERO,150_000);
  check(!PlayerBotChanter.dpBuffAllowed(bot,wordOfWind,null,0,false),"Word of Wind blocked out of combat");
  check(!PlayerBotChanter.dpBuffAllowed(bot,wordOfWind,normalMob,1,true),"Word of Wind saved on single normal trash mob");
  check(!PlayerBotChanter.dpBuffAllowed(bot,wordOfWind,weakElite,1,true),"Word of Wind saved on single weak elite");
  check(PlayerBotChanter.dpBuffAllowed(bot,wordOfWind,normalMob,3,true),"Word of Wind allowed on 3+ mob pull");
  check(PlayerBotChanter.dpBuffAllowed(bot,wordOfWind,toughElite,1,true),"Word of Wind allowed on tough elite");
  check(PlayerBotChanter.dpBuffAllowed(bot,wordOfWind,heroBoss,1,true),"Word of Wind allowed on Hero boss");
  check(PlayerBotChanter.dpBuffAllowed(bot,wordOfWind,ally,1,true),"Word of Wind allowed in PvP / duels");
  // Rage Spell (1561): focus DPS and buffs over combat healing; DPS Chanters prefer Attack Speed scrolls (9959) over Casting Speed (9965).
  var rageSpell=nativeData.getSkillTemplate(1561);
  check(rageSpell!=null && PlayerBotChanter.rageSpell(rageSpell),"Native Rage Spell (1561) is recognized");
  check(PlayerBotCombatBuffs.nonCombatUseful(rageSpell),"Rage Spell remains admitted as a lasting self-buff");
  ally.pc=PlayerClass.SORCERER;ally.life.hp=1000;
  check(!PlayerBotChanter.rageSpellAllowed(bot,Role.HEALER,List.of(bot,ally)),"HEALER Chanter blocks Rage Spell");
  check(!PlayerBotChanter.rageSpellAllowed(bot,Role.SUPPORT,List.of(bot,ally)),"Sole-healer SUPPORT Chanter blocks Rage Spell");
  check(PlayerBotChanter.rageSpellAllowed(bot,Role.MELEE,List.of(bot,ally)),"MELEE Chanter allows Rage Spell");
  ally.pc=PlayerClass.CLERIC;
  check(PlayerBotChanter.rageSpellAllowed(bot,Role.SUPPORT,List.of(bot,ally)),"SUPPORT Chanter with living Cleric allows Rage Spell");
  ally.life.hp=0;
  check(!PlayerBotChanter.rageSpellAllowed(bot,Role.SUPPORT,List.of(bot,ally)),"SUPPORT Chanter blocks Rage Spell when Cleric is dead");
  ally.life.hp=1000;
  check(!PlayerBotCombatBuffs.useful(PlayerClass.CHANTER,Role.HEALER,rageSpell,100,100),"CombatBuffs rejects Rage Spell for HEALER Chanter");
  check(PlayerBotCombatBuffs.useful(PlayerClass.CHANTER,Role.MELEE,rageSpell,100,100),"CombatBuffs admits Rage Spell for MELEE Chanter");
  DataManager.SKILL_DATA=data;
  bot.effects.observed.clear();bot.effects.observed.add(new Effect(bot,bot,rageSpell,1));
  check(PlayerBotChanter.rageSpellActive(bot),"Rage Spell active state detected on Chanter");
  ally.pc=PlayerClass.SORCERER;ally.life.hp=200;
  check(PlayerBotHealing.priority(bot,entry(991320),ally,List.of(bot,ally),true)==0,"Rage Spell skips instant combat heal on injured ally");
  check(PlayerBotHealing.priority(bot,entry(991321),ally,List.of(bot,ally),true)==0,"Rage Spell skips cast-time combat heal on injured ally");
  check(choose(991301,991320).equals("skill:991301"),"Rage Spell Chanter selects buff/mantra over healing injured ally");
  check(PlayerBotHealing.priority(bot,entry(991320),ally,List.of(bot,ally),false)>0,"Out-of-combat ally healing stays available with Rage Spell");
  bot.life.hp=500;
  check(PlayerBotHealing.priority(bot,entry(991320),bot,List.of(bot,ally),true)==0,"Rage Spell blocks self-heal at 50% HP");
  bot.life.hp=250;
  check(PlayerBotHealing.priority(bot,entry(991320),bot,List.of(bot,ally),true)>0,"Rage Spell allows instant self-heal below 35% HP");
  ally.pc=PlayerClass.CLERIC;ally.life.hp=1000;
  check(PlayerBotHealing.priority(bot,entry(991321),bot,List.of(bot,ally),true)==0,"Rage Spell blocks cast-time self-heal while Cleric lives");
  ally.pc=PlayerClass.SORCERER;
  check(PlayerBotHealing.priority(bot,entry(991321),bot,List.of(bot,ally),true)>0,"Rage Spell allows emergency cast-time self-heal below 30% HP without Cleric");
  DataManager.SKILL_DATA=nativeData;
  var courage=nativeData.getSkillTemplate(9959);var awakening=nativeData.getSkillTemplate(9965);
  check(courage!=null && awakening!=null,"Native Greater Courage (9959) and Awakening (9965) scroll skills loaded");
  observe();bot.life.hp=1000;ally.life.hp=1000;ally.pc=PlayerClass.SORCERER;
  check(PlayerBotSupplies.buffScore(bot,Role.MELEE,courage)>0 && PlayerBotSupplies.buffScore(bot,Role.MELEE,awakening)==0,"MELEE Chanter picks Attack Speed scroll and ignores Casting Speed scroll");
  bot.effects.observed.add(new Effect(bot,bot,rageSpell,1));
  check(PlayerBotSupplies.buffScore(bot,Role.SUPPORT,courage)>0 && PlayerBotSupplies.buffScore(bot,Role.SUPPORT,awakening)==0,"SUPPORT Chanter with Rage Spell picks Attack Speed scroll and ignores Casting Speed scroll");
  observe();ally.pc=PlayerClass.CLERIC;
  check(PlayerBotSupplies.buffScore(bot,Role.SUPPORT,courage)>0 && PlayerBotSupplies.buffScore(bot,Role.SUPPORT,awakening)==0,"SUPPORT Chanter with living Cleric picks Attack Speed scroll and ignores Casting Speed scroll");
  ally.pc=PlayerClass.SORCERER;
  check(PlayerBotSupplies.buffScore(bot,Role.HEALER,awakening)>PlayerBotSupplies.buffScore(bot,Role.HEALER,courage),"HEALER Chanter retains Casting Speed scroll preference");
  check(PlayerBotSupplies.buffScore(bot,Role.SUPPORT,awakening)>PlayerBotSupplies.buffScore(bot,Role.SUPPORT,courage),"Sole-healer SUPPORT Chanter retains Casting Speed scroll preference");
  check(bot.life.hp==1000 && bot.life.mp==1000 && ally.life.hp==1000 && ally.life.mp==1000 && bot.effects.observed.isEmpty(),"Planning left HP/MP/auras unchanged");
  System.out.println("OK: "+checks+" Chanter native mantra admission, combat/travel swapping, DP buff conservation, party needs, slots/range, Session/final gates and fallback checks; no casts/auras/world/DB/IDs");
 }
}
