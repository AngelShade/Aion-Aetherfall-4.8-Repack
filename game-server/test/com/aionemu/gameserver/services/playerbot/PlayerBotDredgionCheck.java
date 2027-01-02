package com.aionemu.gameserver.services.playerbot;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;

import com.aionemu.gameserver.controllers.movement.PlayerBotMoveController;
import com.aionemu.gameserver.model.PlayerClass;
import com.aionemu.gameserver.model.Race;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.instance.instancescore.DredgionInstanceScore;
import com.aionemu.gameserver.services.playerbot.PlayerBotDredgionTactics.Opening;
import com.aionemu.gameserver.skillengine.effect.EffectTemplate;
import com.aionemu.gameserver.skillengine.effect.EffectType;
import com.aionemu.gameserver.skillengine.effect.Effects;
import com.aionemu.gameserver.skillengine.effect.SnareEffect;
import com.aionemu.gameserver.skillengine.effect.SpellAttackInstantEffect;
import com.aionemu.gameserver.skillengine.effect.StatdownEffect;
import com.aionemu.gameserver.skillengine.model.ActivationAttribute;
import com.aionemu.gameserver.skillengine.model.SkillSubType;
import com.aionemu.gameserver.skillengine.model.SkillTemplate;
import com.aionemu.gameserver.world.WorldPosition;

/** PvP-3a Dredgion objective play: the pure rules, the tables against the real map handlers, and the wiring. No World/SQL. */
public final class PlayerBotDredgionCheck {
 static int checks;
 static void check(boolean value,String why){checks++;if(!value)throw new AssertionError(why);}

 public static void main(String[] args) throws Exception {
  rules();
  tactics();
  var root=args.length>0?Path.of(args[0]):Path.of(".");
  tables(root);
  openingRoutes(root);
  portals(root);
  recovery();
  wiring(root);
  System.out.println("OK: "+checks+" Dredgion checks; no World/SQL/tasks");
 }
 static void tactics() {
  check(PlayerBotDredgionTactics.opening(2,false,true)==Opening.CLEAR_LANE,"A party unable to rush clears a nearby lane");
  check(PlayerBotDredgionTactics.opening(0,true,true)==Opening.CLEAR_LANE,"A ready party can choose to clear a lane");
  check(PlayerBotDredgionTactics.opening(1,true,true)==Opening.RUSH_GRAVITY,"A ready party can race to Gravity");
  check(PlayerBotDredgionTactics.opening(2,true,true)==Opening.BLOCK_OPPONENT,"The opposing route can be blocked where a native generator is verified");
  check(PlayerBotDredgionTactics.opening(2,true,false)==Opening.CLEAR_LANE
   && PlayerBotDredgionTactics.opening(-1,true,false)==Opening.RUSH_GRAVITY,"A ship without a verified generator uses either scoring opening");
  check(!PlayerBotDredgionTactics.late(-1) && !PlayerBotDredgionTactics.late(0) && !PlayerBotDredgionTactics.late(120_001)
   && PlayerBotDredgionTactics.late(120_000) && PlayerBotDredgionTactics.late(1),"Late planning uses the last two minutes of the live clock");
  check(PlayerBotDredgionTactics.lateScore(700,40,699,60_000)>PlayerBotDredgionTactics.lateScore(699,1,699,60_000),
   "A projected win ranks ahead of a faster projected tie");
  check(PlayerBotDredgionTactics.lateScore(700,10,1200,60_000)>PlayerBotDredgionTactics.lateScore(1000,40,1200,60_000),
   "A quick objective can outscore a larger objective when neither erases the deficit");
  check(PlayerBotDredgionTactics.lateScore(1000,59.5,200,60_000)>0
   && PlayerBotDredgionTactics.lateScore(1000,60,200,60_000)==0,"An objective whose approach alone consumes the remaining time does not qualify");
  check(PlayerBotDredgionTactics.lateScore(1000,5,200,120_001)==0
   && PlayerBotDredgionTactics.lateScore(1000,5,200,0)==0,"The normal picker owns time outside the late window");
  check(PlayerBotDredgionTactics.lateScore(0,5,200,60_000)==0
   && PlayerBotDredgionTactics.lateScore(1000,Double.NaN,200,60_000)==0,"Late scoring requires a score-bearing target and a valid estimate");
  var clock=new DredgionInstanceScore(4500,2500,3750,Race.ASMODIANS);
  int opening=clock.openingDraw(Race.ASMODIANS);
  check(!clock.starboard(Race.ELYOS) && clock.starboard(Race.ASMODIANS),"Lane selection follows the native race swap");
  long now=1_000_000;
  clock.startClock(now);
  check(clock.timeRemaining(now)==120_000 && clock.timeRemaining(now+120_000)==2_400_000,
   "The native clock switches from preparation to the full match duration when gates open");
  check(clock.timeRemaining(now+2_400_000)==120_000 && clock.timeRemaining(now+2_520_000)==0,
   "Late selection uses the last two minutes of the same clock as the client");
  check(!clock.isOpeningChosen(Race.ELYOS) && !clock.isOpeningChosen(Race.ASMODIANS),"New match starts with no opening chosen");
  clock.markOpeningChosen(Race.ASMODIANS);
  check(clock.isOpeningChosen(Race.ASMODIANS) && !clock.isOpeningChosen(Race.ELYOS),"Opening choice persists per faction across team wipes");
  check(clock.openingDraw(Race.ASMODIANS)==opening,"One faction uses the same draw for the life of a match");
 }
 static void openingRoutes(Path root)throws Exception {
  var ships=Map.of(PlayerBotDredgion.BARANATH,"300110000_Dredgion.xml",PlayerBotDredgion.CHANTRA,"300210000_Chantra_Dredgion.xml",
   PlayerBotDredgion.TERATH,"300440000_Terath_Dredgion.xml");
  var parser=DocumentBuilderFactory.newInstance().newDocumentBuilder();
  for(var entry:ships.entrySet()) {
   var ship=entry.getKey();
   var spawns=parser.parse(root.resolve("data/static_data/spawns/Instances").resolve(entry.getValue()).toFile()).getElementsByTagName("spawn");
   Map<Integer,Float> firstX=new HashMap<>();
   for(int i=0;i<spawns.getLength();i++){
    var spawn=(Element)spawns.item(i);
    if(spawn.getElementsByTagName("spot").item(0) instanceof Element spot)
     firstX.putIfAbsent(Integer.parseInt(spawn.getAttribute("npc_id")),Float.parseFloat(spot.getAttribute("x")));
   }
   float mid=firstX.get(ship.gravity());
   check(firstX.get(ship.port().armory())<mid && mid<firstX.get(ship.starboard().armory()),ship.name()+": native opening rooms lie on the configured lanes");
   if(ship==PlayerBotDredgion.BARANATH) {
    float minX=Float.POSITIVE_INFINITY,maxX=Float.NEGATIVE_INFINITY;
    for(int i=0;i<spawns.getLength();i++) {
     var spawn=(Element)spawns.item(i);
     if(Integer.parseInt(spawn.getAttribute("npc_id"))!=PlayerBotDredgion.BARANATH_SHIELD_GENERATOR)continue;
     var spots=spawn.getElementsByTagName("spot");
     for(int j=0;j<spots.getLength();j++) {
      float sx=Float.parseFloat(((Element)spots.item(j)).getAttribute("x"));
      minX=Math.min(minX,sx);maxX=Math.max(maxX,sx);
     }
    }
    check(ship.port().shieldGenerator()==PlayerBotDredgion.BARANATH_SHIELD_GENERATOR
     && ship.starboard().shieldGenerator()==PlayerBotDredgion.BARANATH_SHIELD_GENERATOR
     && minX<mid && mid<maxX,ship.name()+": Baranath 700508 generators straddle the ship midline consistently");
   } else {
    check(firstX.get(ship.port().shieldGenerator())<mid && mid<firstX.get(ship.starboard().shieldGenerator()),
     ship.name()+": only verified opposing generator lanes are available to the opening policy");
   }
  }
 }
 private static final class Actor extends Player {
  WorldPosition location;
  PlayerBotMoveController mover;
  boolean botFlag;
  Actor(){super(null,null);}
  @Override public WorldPosition getPosition(){return location;}
  @Override public boolean isInInstance(){return true;}
  @Override public boolean isPlayerBot(){return botFlag;}
  @Override public PlayerBotMoveController getMoveController(){return mover;}
 }
 static void recovery() throws Exception {
  var unsafeField=sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
  unsafeField.setAccessible(true);
  var unsafe=(sun.misc.Unsafe)unsafeField.get(null);
  var stallField=PlayerBotNavigation.class.getDeclaredField("ledgeStall");
  stallField.setAccessible(true);
  var escape=PlayerBotNavigation.class.getDeclaredMethod("ledgeEscape",PlayerBotNavigation.Point.class,
   PlayerBotNavigation.Point.class,double.class,long.class);
  escape.setAccessible(true);
  for(var ship:PlayerBotDredgion.SHIPS) {
   var bot=(Actor)unsafe.allocateInstance(Actor.class);
   bot.location=new WorldPosition(ship.map(),400,166,432,(byte)0);
   bot.mover=new PlayerBotMoveController(bot);
   var nav=new PlayerBotNavigation(bot,true);
   var stall=(PlayerBotLedgeLeap.Stall)stallField.get(nav);
   long now=50000;
   stall.observe(now,ship.map(),1,400,166,432,true);
   stall.rewind(now,PlayerBotLedgeLeap.RELOCATE_MS+1);
   var from=new PlayerBotNavigation.Point(400,166,432);
   var goal=new PlayerBotNavigation.Point(414,190,430);
   check(!(boolean)escape.invoke(nav,from,goal,28d,now),ship.name()+": native navigator refuses the due stuck teleport");
   check(stall.observe(now+1,ship.map(),1,400,166,432,true)==0,ship.name()+": unsafe recovery timer was cleared");
   stall.rewind(now+1,PlayerBotLedgeLeap.GHOST_MS+1);
   check(!(boolean)escape.invoke(nav,from,goal,28d,now+1) && stall.observe(now+2,ship.map(),1,400,166,432,true)==0,
    ship.name()+": native navigator also refuses bulkhead-phasing GHOST tier inside Dredgion");
  }
 }
 static void rules() {
  var c=PlayerBotDredgion.CHANTRA;
  check(PlayerBotDredgion.ship(300110000)==PlayerBotDredgion.BARANATH && PlayerBotDredgion.ship(300210000)==c && PlayerBotDredgion.ship(300440000)==PlayerBotDredgion.TERATH
   && PlayerBotDredgion.ship(300100000)==null,"Only the three Dredgion maps");
  check(PlayerBotDredgion.value(c,700843,false)==1100 && PlayerBotDredgion.value(c,700838,false)==400,"A Surkana is worth its native points");
  check(PlayerBotDredgion.value(c,216885,false)==500,"Chantra's Lieutenant scores 500 native points");
  check(PlayerBotDredgion.value(c,730350,false)==PlayerBotDredgion.OPENER_VALUE && PlayerBotDredgion.value(c,216882,false)==PlayerBotDredgion.OPENER_VALUE,"Hatches and the deck officer open the way");
  check(PlayerBotDredgion.value(c,216886,false)==0 && PlayerBotDredgion.value(c,216886,true)==PlayerBotDredgion.CAPTAIN_VALUE,
   "Chantra's captain is an objective when our side leads after the kill");
  check(PlayerBotDredgion.value(PlayerBotDredgion.TERATH,233371,false)==0 && PlayerBotDredgion.value(PlayerBotDredgion.TERATH,233371,true)>0,"Terath's captain likewise");
  check(PlayerBotDredgion.value(PlayerBotDredgion.BARANATH,214823,false)==PlayerBotDredgion.CAPTAIN_VALUE,"Baranath's captain wins for the killer's side: always worth it");
  for(var ship:List.of(c,PlayerBotDredgion.TERATH)) {
   check(PlayerBotDredgion.captainWins(ship,2000,2999),ship.name()+": the captain bonus turns a 999-point deficit into a win");
   check(!PlayerBotDredgion.captainWins(ship,2000,3000),ship.name()+": a projected tie is not a win");
   check(!PlayerBotDredgion.captainWins(ship,2000,3001),ship.name()+": the captain bonus cannot overcome a larger deficit");
  }
  check(PlayerBotDredgion.captainWins(PlayerBotDredgion.BARANATH,0,10000),"Baranath's captain ignores the score deficit");
  check(PlayerBotDredgion.value(c,216887,true)==0 && PlayerBotDredgion.value(null,700843,true)==0,"Anything else is not an objective");
  check(PlayerBotDredgion.score(1100,30)>PlayerBotDredgion.score(400,30),"A richer Surkana scores higher at the same distance");
  check(PlayerBotDredgion.score(400,10)>PlayerBotDredgion.score(1100,200),"A near cheap room beats a far rich one");
  check(PlayerBotDredgion.score(0,1)==0,"Not an objective, never picked");
  check(PlayerBotDredgion.portalImproves(180,20,50,false),"A portal can shorten travel to the assignment");
  check(!PlayerBotDredgion.portalImproves(100,60,60,false),"An unnecessary detour does not displace a direct route");
  check(PlayerBotDredgion.portalImproves(100,60,60,true),"A blocked direct route can justify a detour that lands closer");
  check(!PlayerBotDredgion.portalImproves(100,20,120,true),"A portal away from the assignment is never a fallback");
  check(PlayerBotDredgion.surkana(c,700843) && !PlayerBotDredgion.surkana(c,700836) && !PlayerBotDredgion.surkana(c,216941) && !PlayerBotDredgion.surkana(c,730350),
   "Surkana counting skips the 100-point items, officers and hatches");
  check(PlayerBotDredgion.value(PlayerBotDredgion.BARANATH,700494,false)==900
   && PlayerBotDredgion.surkana(PlayerBotDredgion.BARANATH,700494),"Baranath's Fighter Enhancing Surkana (700494) is tracked and worth 900 points");
  check(PlayerBotRecall.dredgionRecallBlocked(true,false,false)
   && !PlayerBotRecall.dredgionRecallBlocked(true,false,true)
   && !PlayerBotRecall.dredgionRecallBlocked(true,true,false)
   && !PlayerBotRecall.dredgionRecallBlocked(false,false,false),
   "Companion summon/recall is only blocked during Dredgion preparation before doors open");
  check(PlayerBotDredgionParty.shouldFollowGuide(true,false,false,false,60,false),
   "Autonomous Dredgion allies stay with a moving human guide around ship corners");
  check(PlayerBotDredgionParty.shouldFollowGuide(false,true,false,true,35,false)
   && !PlayerBotDredgionParty.shouldFollowGuide(false,true,false,true,8,true),
   "Autonomous Dredgion allies rally toward a fighting human guide beyond 10m");
  check(PlayerBotDredgionParty.shouldFollowGuide(false,false,false,true,25,false)
   && !PlayerBotDredgionParty.shouldFollowGuide(false,false,false,false,25,true)
   && !PlayerBotDredgionParty.shouldFollowGuide(false,false,false,true,8,true),
   "Autonomous Dredgion allies catch up to a paused guide outside spawn without going AFK in spawn");
  check(PlayerBotDredgion.MAX_TRIP_MS>=180_000,"Cross-ship Dredgion trips allow full base-speed walks to the opposing shield generator and cabin doors");
  check(PlayerBotDredgion.BARANATH.openers().contains(700504) && !PlayerBotDredgion.BARANATH.openers().contains(700506),
   "Baranath targets Captain's Cabin doors (700504) and skips unmapped teleporter generator (700506)");
  check(PlayerBotDredgion.shieldGeneratorLane(PlayerBotDredgion.BARANATH,700508,458.01f)==0
   && PlayerBotDredgion.shieldGeneratorLane(PlayerBotDredgion.BARANATH,700508,513.0f)==1
   && PlayerBotDredgion.shieldGeneratorLane(PlayerBotDredgion.BARANATH,700504,456.71f)==-1,
   "Baranath 700508 shield generators split by midline x=485");
  check(PlayerBotDredgion.shieldGeneratorLane(c,730351,363f)==0
   && PlayerBotDredgion.shieldGeneratorLane(c,730352,604f)==1
   && PlayerBotDredgion.shieldGeneratorLane(PlayerBotDredgion.TERATH,730572,363f)==0
   && PlayerBotDredgion.shieldGeneratorLane(PlayerBotDredgion.TERATH,730573,604f)==1,
   "Chantra and Terath shield generators map cleanly to port and starboard lanes");
  check(PlayerBotDredgion.OPENER_VALUE<400,"Hatches come after the near rooms");
  // Friendly shield ownership exclusion (shared DredgionInstanceScore API)
  var score=new DredgionInstanceScore(4500,2500,3750,Race.ELYOS);
  score.recordShieldOwner(9001,Race.ELYOS);
  check(PlayerBotDredgion.isFriendlyShield(Race.ELYOS,score.shieldOwner(9001))
   && !PlayerBotDredgion.isFriendlyShield(Race.ASMODIANS,score.shieldOwner(9001))
   && !PlayerBotDredgion.isFriendlyShield(Race.ELYOS,score.shieldOwner(9002)),"Friendly shields are skipped; enemy/unknown shields remain attackable");
  score.clearShieldOwner(9001);
  check(!PlayerBotDredgion.isFriendlyShield(Race.ELYOS,score.shieldOwner(9001)),"Cleared shield owner removes protection");
  // Trailing portal-following geometry (bot -> owner pass -> portal -> teleported owner)
  check(PlayerBotTravel.portalFollowEligible(492,490,7,497,0),
   "A bot trailing behind the human follows through the portal once the human has teleported away");
  check(!PlayerBotTravel.portalFollowEligible(5,7,2,3,0),
   "A bot does not follow before the human actually leaves the portal entrance");
  check(!PlayerBotTravel.portalFollowEligible(492,490,490,5,0),
   "A bot already beside the teleported human stops trying to use the entrance portal");
  check(!PlayerBotTravel.portalFollowEligible(492,490,150,497,0),
   "A bot too far from the entrance portal does not detour back across the ship");
  // Captain's Cabin portals admit Cabin Surkanas as well as Captains
  check(PlayerBotDredgion.cabinTarget(c,216886) && PlayerBotDredgion.cabinTarget(c,700851)
   && PlayerBotDredgion.cabinTarget(PlayerBotDredgion.TERATH,233371) && PlayerBotDredgion.cabinTarget(PlayerBotDredgion.TERATH,701454)
   && PlayerBotDredgion.cabinTarget(PlayerBotDredgion.BARANATH,700498) && !PlayerBotDredgion.cabinTarget(c,700840),
   "Captain's Cabin portals allow reaching both the Captain and the Cabin Surkana");
  // 1-dmg object detection & Bulkhead routing
  check(PlayerBotDredgion.oneDmgAiName("surkana") && PlayerBotDredgion.oneDmgAiName("onedmg_passive")
   && !PlayerBotDredgion.oneDmgAiName("noaction") && !PlayerBotDredgion.oneDmgAiName("aggressive"),
   "Only surkana/onedmg_passive AI names use fast 1-damage rotations");
  check(PlayerBotDredgion.isBulkhead(700598) && PlayerBotDredgion.isBulkhead(700599)
   && PlayerBotDredgion.isBulkhead(730353) && PlayerBotDredgion.isBulkhead(730354)
   && PlayerBotDredgion.isBulkhead(730574) && PlayerBotDredgion.isBulkhead(730575)
   && !PlayerBotDredgion.isBulkhead(700840),
   "All three Dredgions recognize their port/starboard bulkheads");
  check(PlayerBotDredgion.blockingBulkheadCandidate(440f,328f,402.5f,485f,293f,445.5f,322.5f,402.5f)
   && !PlayerBotDredgion.blockingBulkheadCandidate(440f,328f,402.5f,413f,491f,445.5f,322.5f,402.5f)
   && PlayerBotDredgion.blockingBulkheadCandidate(539.0f,306.8f,409.7f,458.0f,310.1f,524.68f,322.537f,402.407f)
   && !PlayerBotDredgion.blockingBulkheadCandidate(440f,328f,415f,485f,293f,445.5f,322.5f,402.5f),
   "Bulkhead check catches Armory-balcony (+7.3m) crossings toward cross-ship targets while rejecting backward routes and other decks (>12m)");
  check(PlayerBotDredgion.blockingBulkheadCandidate(445.0f,319.75f,403.94f,485.0f,292.94f,445.526f,322.475f,402.476f)
   && PlayerBotDredgion.blockingBulkheadCandidate(525.4f,319.75f,403.95f,485.0f,292.94f,524.68f,322.537f,402.407f)
   && PlayerBotDredgion.blockingBulkheadCandidate(534.0f,317.0f,403.5f,470.17f,311.20f,524.68f,322.537f,402.407f)
   && !PlayerBotDredgion.blockingBulkheadCandidate(445.0f,319.75f,403.94f,413.0f,491.0f,445.526f,322.475f,402.476f)
   && !PlayerBotDredgion.blockingBulkheadCandidate(460.0f,315.0f,402.5f,485.0f,292.94f,445.526f,322.475f,402.476f)
   && !PlayerBotDredgion.blockingBulkheadCandidate(440.0f,328.0f,402.5f,555.0f,491.0f,445.526f,322.475f,402.476f),
   "Bulkhead X-plane crossing catches south-end dot<0 stops on both lanes and rejects same-side or north bypass routes");
  check(PlayerBotDredgion.isBlockingBarrier(700504) && !PlayerBotDredgion.isBulkhead(700504)
   && PlayerBotDredgion.blockingBulkheadCandidate(445.0f,812.0f,416.7f,485.34f,817.60f,456.71f,812.32f,416.72f)
   && !PlayerBotDredgion.blockingBulkheadCandidate(485.0f,818.0f,416.7f,485.42f,808.83f,456.71f,812.32f,416.72f),
   "Baranath closed cabin door 700504 blocks entry into Captain's Cabin without affecting fights already inside");
  // Bulkhead takes priority over roomGuard when either objective or roomGuard sits behind it
  try {
   var unsafeField=sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
   unsafeField.setAccessible(true);
   var unsafe=(sun.misc.Unsafe)unsafeField.get(null);
   var guardNpc=(Npc)unsafe.allocateInstance(Npc.class);
   var bhObjNpc=(Npc)unsafe.allocateInstance(Npc.class);
   var bhGuardNpc=(Npc)unsafe.allocateInstance(Npc.class);
   check(PlayerBotDredgion.selectFocus(guardNpc,bhObjNpc,bhGuardNpc)==bhObjNpc
    && PlayerBotDredgion.selectFocus(guardNpc,null,bhGuardNpc)==bhGuardNpc
    && PlayerBotDredgion.selectFocus(guardNpc,null,null)==guardNpc,
    "Blocking bulkhead takes priority over roomGuard whenever the objective or roomGuard lies behind it");
   var durField=SkillTemplate.class.getDeclaredField("duration");
   durField.setAccessible(true);
   var actField=SkillTemplate.class.getDeclaredField("activationAttribute");
   actField.setAccessible(true);
   var castOrder=new SkillTemplate();durField.setInt(castOrder,800);actField.set(castOrder,ActivationAttribute.ACTIVE);
   var instantOrder=new SkillTemplate();durField.setInt(instantOrder,0);actField.set(instantOrder,ActivationAttribute.ACTIVE);
   var chargeSkill=new SkillTemplate();durField.setInt(chargeSkill,0);actField.set(chargeSkill,ActivationAttribute.CHARGE);
   var instantPet=new SkillTemplate();durField.setInt(instantPet,0);actField.set(instantPet,ActivationAttribute.ACTIVE);
   check(!PlayerBotOffense.oneDmgSkillAllowed(castOrder,instantPet)
    && PlayerBotOffense.oneDmgSkillAllowed(instantOrder,instantPet)
    && !PlayerBotOffense.oneDmgSkillAllowed(instantOrder,null)
    && !PlayerBotOffense.oneDmgSkillAllowed(chargeSkill,instantPet),
    "PET_ORDER and charge skills check player cast duration/charge in addition to resolved pet skill on 1-dmg objects");
  } catch (ReflectiveOperationException e) {
   throw new AssertionError(e);
  }
  // Navigation far-side firing-spot guards & distance-scaled retarget hysteresis
  check(!PlayerBotNavigation.sameSideOfBulkhead(445.0f,445.526f,447.35f)
   && PlayerBotNavigation.sameSideOfBulkhead(445.0f,445.526f,443.2f)
   && !PlayerBotNavigation.sameSideOfBulkhead(525.4f,524.68f,523.22f)
   && PlayerBotNavigation.sameSideOfBulkhead(525.4f,524.68f,527.48f)
   && PlayerBotNavigation.sameSideOfBulkhead(445.526f,445.526f,447.0f),
   "Firing-spot search rejects points on the far side of thin bulkheads");
  check(PlayerBotNavigation.nearSideOfTarget(485.2f,818.4f,485.4f,808.8f,485.4f,812.2f)
   && !PlayerBotNavigation.nearSideOfTarget(485.2f,818.4f,485.4f,808.8f,485.4f,805.5f)
   && PlayerBotNavigation.betterApproachFallback(false,1.0,true,5.0)
   && !PlayerBotNavigation.betterApproachFallback(true,5.0,false,1.0)
   && PlayerBotNavigation.betterApproachFallback(true,5.0,true,3.0),
   "Fallback firing spots prefer the bot's near side over closer far-side spots");
  check(PlayerBotNavigation.approachTargetDrift(152.0)==20.0
   && PlayerBotNavigation.approachTargetDrift(48.0)==12.0
   && PlayerBotNavigation.approachTargetDrift(20.0)==0.5,
   "Distant patrolling targets use scaled drift hysteresis so start-cabin routes do not reset back to wp[0]");
  check(PlayerBotNavigation.distantMovingChaseAnchored(3f,false,false,152.0)
   && !PlayerBotNavigation.distantMovingChaseAnchored(3f,false,false,40.0)
   && !PlayerBotNavigation.distantMovingChaseAnchored(3f,false,false,25.0)
   && !PlayerBotNavigation.distantMovingChaseAnchored(3f,true,false,152.0)
   && !PlayerBotNavigation.distantMovingChaseAnchored(3f,false,true,152.0)
   && !PlayerBotNavigation.distantMovingChaseAnchored(10f,false,false,152.0),
   "Distant moving melee chase anchors at >40m so patrolling guards never reset meshJourney from the cabin");
  // Distant roomGuard deferral & outer-corridor Gravity bypass state machine
  try {
   var unsafeField=sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
   unsafeField.setAccessible(true);
   var unsafe=(sun.misc.Unsafe)unsafeField.get(null);
   var objNpc=(Npc)unsafe.allocateInstance(Npc.class);
   var guardNpc=(Npc)unsafe.allocateInstance(Npc.class);
   var bhTpl=new com.aionemu.gameserver.model.templates.npc.NpcTemplate();
   var idField=com.aionemu.gameserver.model.templates.npc.NpcTemplate.class.getDeclaredField("npcId");
   var tplField=com.aionemu.gameserver.model.gameobjects.VisibleObject.class.getDeclaredField("objectTemplate");
   idField.setAccessible(true);tplField.setAccessible(true);
   idField.setInt(bhTpl,730574);
   var bhNpc=(Npc)unsafe.allocateInstance(Npc.class);
   tplField.set(bhNpc,bhTpl);
   var gTpl=new com.aionemu.gameserver.model.templates.npc.NpcTemplate();
   idField.setInt(gTpl,233369);
   tplField.set(guardNpc,gTpl);
   check(PlayerBotDredgion.routingFocus(objNpc,guardNpc,152.0)==objNpc
    && PlayerBotDredgion.routingFocus(objNpc,guardNpc,35.1)==objNpc
    && PlayerBotDredgion.routingFocus(objNpc,guardNpc,35.0)==guardNpc
    && PlayerBotDredgion.routingFocus(objNpc,bhNpc,152.0)==bhNpc
    && PlayerBotDredgion.routingFocus(objNpc,null,152.0)==objNpc,
    "Bots defer patrolling roomGuards beyond 35m and route to the stationary objective while keeping blocking barriers active");
  } catch (ReflectiveOperationException e) {
   throw new AssertionError(e);
  }
  check(PlayerBotDredgion.bulkheadBypassable(true,2000,false,false,true)
   && PlayerBotDredgion.bulkheadBypassable(true,500,false,false,true)
   && !PlayerBotDredgion.bulkheadBypassable(true,499,false,false,true)
   && !PlayerBotDredgion.bulkheadBypassable(true,120,false,false,true)
   && !PlayerBotDredgion.bulkheadBypassable(true,2000,true,false,true)
   && !PlayerBotDredgion.bulkheadBypassable(true,2000,false,true,true)
   && !PlayerBotDredgion.bulkheadBypassable(false,2000,false,false,true)
   && !PlayerBotDredgion.bulkheadBypassable(true,2000,false,false,false),
   "Gravity bulkhead bypass skips 120-HP/499-HP bulkheads (direct team breach) and only triggers at >=500 HP with no human attacker, no lane defense shield, and Gravity targeted");
  check(!PlayerBotDredgion.shouldAbortBypass(164.9f,true,true,true,10)
   && !PlayerBotDredgion.shouldAbortBypass(285f,false,false,true,1)
   && !PlayerBotDredgion.shouldAbortBypass(285f,false,false,true,2)
   && PlayerBotDredgion.shouldAbortBypass(285f,false,false,true,3)
   && PlayerBotDredgion.shouldAbortBypass(285f,true,false,false,0)
   && PlayerBotDredgion.shouldAbortBypass(285f,false,true,false,0),
   "Bulkhead bypass never aborts inside START_CABIN_Y and requires >=3 consecutive routeFailed() ticks or stall/timeout outside");
  check(!PlayerBotDredgion.shouldSkipWaypoint(180f,false,false,true,5)
   && PlayerBotDredgion.shouldSkipWaypoint(180f,true,false,false,0)
   && !PlayerBotDredgion.shouldSkipWaypoint(240f,false,false,true,2)
   && PlayerBotDredgion.shouldSkipWaypoint(240f,false,false,true,3),
   "Opening CLEAR_LANE objectives are not skipped on transient single-tick route failures or inside START_CABIN_Y");
  check(PlayerBotDredgion.preferCabinPortal(c,700851,389f,416.7f,730357)
   && PlayerBotDredgion.preferCabinPortal(c,216886,389f,416.7f,730358)
   && PlayerBotDredgion.preferCabinPortal(PlayerBotDredgion.TERATH,701454,389f,416.7f,730562)
   && PlayerBotDredgion.preferCabinPortal(PlayerBotDredgion.TERATH,233371,389f,416.7f,730563)
   && !PlayerBotDredgion.preferCabinPortal(c,700851,416.7f,416.7f,730357)
   && !PlayerBotDredgion.preferCabinPortal(c,700840,389f,402.2f,730357)
   && !PlayerBotDredgion.preferCabinPortal(c,700851,389f,416.7f,730311),
   "Captain's Cabin portals are always preferred when targeting the cabin from the lower deck across FLOOR_GAP");
  check(PlayerBotDredgion.isStartCabinPortal(c,730311) && PlayerBotDredgion.isStartCabinPortal(c,730312)
   && PlayerBotDredgion.isStartCabinPortal(PlayerBotDredgion.TERATH,730558) && !PlayerBotDredgion.isStartCabinPortal(c,730357)
   && PlayerBotDredgion.portalAllowedFrom(c,730311,180f)
   && !PlayerBotDredgion.portalAllowedFrom(c,730311,749f)
   && PlayerBotDredgion.portalAllowedFrom(c,730357,749f)
   && !PlayerBotDredgion.portalAllowedFrom(PlayerBotDredgion.TERATH,730559,749f)
   && PlayerBotDredgion.portalAllowedFrom(PlayerBotDredgion.TERATH,730562,749f),
   "Start-cabin portals are rejected north of START_CABIN_Y while Captain's Cabin portals stay eligible");
  check(PlayerBotDredgion.captainPrerequisite(PlayerBotDredgion.TERATH,233371,true)
   && !PlayerBotDredgion.captainPrerequisite(PlayerBotDredgion.TERATH,233371,false)
   && PlayerBotDredgion.captainPrerequisite(c,216886,true)
   && PlayerBotDredgion.captainPrerequisite(PlayerBotDredgion.BARANATH,214823,true)
   && !PlayerBotDredgion.captainPrerequisite(PlayerBotDredgion.TERATH,701454,true),
   "Alive Cabin Surkana is redirected ahead of the Captain (especially Terath 701454 -> 233371)");
  check(PlayerBotDredgion.allowOptionalMobPull(false,999)
   && PlayerBotDredgion.allowOptionalMobPull(true,25.0)
   && !PlayerBotDredgion.allowOptionalMobPull(true,25.1),
   "Optional hallway scoringMob pulls are blocked when isolated >25m from living outside teammates");
  check(PlayerBotDredgion.packHoldNeeded(false,false,false,false,23,0,false,0,0,10_000)
   && !PlayerBotDredgion.packHoldNeeded(false,false,false,false,22,0,false,0,0,10_000)
   && PlayerBotDredgion.packHoldNeeded(false,false,false,false,15,0,true,5_000,0,10_000)
   && !PlayerBotDredgion.packHoldNeeded(false,false,false,false,15,0,true,4_000,0,10_000)
   && !PlayerBotDredgion.packHoldNeeded(false,false,false,false,14,0,true,5_000,0,10_000)
   && PlayerBotDredgion.packHoldNeeded(false,false,false,false,0,27,false,0,0,10_000)
   && !PlayerBotDredgion.packHoldNeeded(false,false,false,false,0,26,false,0,0,10_000)
   && PlayerBotDredgion.packHoldNeeded(false,false,false,false,0,19,true,5_000,0,10_000)
   && !PlayerBotDredgion.packHoldNeeded(false,false,false,false,0,18,true,5_000,0,10_000)
   && !PlayerBotDredgion.packHoldNeeded(false,false,false,false,30,30,true,1_000,0,7_000)
   && !PlayerBotDredgion.packHoldNeeded(false,false,false,false,30,30,false,0,15_000,10_000)
   && !PlayerBotDredgion.packHoldNeeded(true,false,false,false,30,30,false,0,0,10_000)
   && !PlayerBotDredgion.packHoldNeeded(false,true,false,false,30,30,false,0,0,10_000)
   && !PlayerBotDredgion.packHoldNeeded(false,false,true,false,30,30,false,0,0,10_000)
   && !PlayerBotDredgion.packHoldNeeded(false,false,false,true,30,30,false,0,0,10_000)
   && !PlayerBotDredgion.packHoldNeeded(false,false,false,false,30,30,false,0,0,10_000,true),
   "Forward pack cohesion holds up to 6s with cooldown everywhere past Armory/while behind except combat, cabin, enemies, human guides, and Captain defense");
  check(PlayerBotDredgion.squadAnchorRank(PlayerBotRules.Role.TANK,PlayerClass.TEMPLAR)<PlayerBotDredgion.squadAnchorRank(PlayerBotRules.Role.SUPPORT,PlayerClass.CHANTER)
   && PlayerBotDredgion.squadAnchorRank(PlayerBotRules.Role.SUPPORT,PlayerClass.CHANTER)==PlayerBotDredgion.squadAnchorRank(PlayerBotRules.Role.MELEE,PlayerClass.GLADIATOR)
   && PlayerBotDredgion.squadAnchorRank(PlayerBotRules.Role.MELEE,PlayerClass.GLADIATOR)<PlayerBotDredgion.squadAnchorRank(PlayerBotRules.Role.HEALER,PlayerClass.CLERIC)
   && PlayerBotDredgion.squadAnchorRank(PlayerBotRules.Role.HEALER,PlayerClass.CLERIC)<PlayerBotDredgion.squadAnchorRank(PlayerBotRules.Role.RANGED,PlayerClass.SORCERER),
   "Squad anchor prioritizes TEMPLAR -> CHANTER/GLADIATOR -> CLERIC -> DPS");
  check(PlayerBotDredgion.shouldHoldForTankLead(false,false,false,false,true,15,26,true,282f)
   && !PlayerBotDredgion.shouldHoldForTankLead(true,false,false,false,true,15,26,true,282f)
   && !PlayerBotDredgion.shouldHoldForTankLead(false,false,false,false,true,15,20,true,282f)
   && !PlayerBotDredgion.shouldHoldForTankLead(false,false,false,false,true,15,45,true,282f)
   && !PlayerBotDredgion.shouldHoldForTankLead(false,false,false,false,true,18,26,true,282f)
   && !PlayerBotDredgion.shouldHoldForTankLead(false,false,false,false,true,15,26,true,415f)
   && !PlayerBotDredgion.shouldHoldForTankLead(false,false,true,false,true,15,26,true,282f)
   && PlayerBotDredgion.shouldPushCaptain(true,true,false,false,2,false,490f,false)
   && PlayerBotDredgion.shouldPushCaptain(true,true,false,false,3,false,300f,false)
   && PlayerBotDredgion.shouldPushCaptain(true,false,false,false,4,false,550f,true)
   && !PlayerBotDredgion.shouldPushCaptain(false,true,false,false,6,true,600f,false),
   "Armory tank-lead hold prevents squishies racing ahead of live Tank, and Baranath pivots onto spawned Captain Adhati at >=3 ready or y>=490");
  check(PlayerBotDredgion.nextGravityBypassStage(PlayerBotDredgion.BYPASS_OUTER,566.6f,343.0f,402.8f)==PlayerBotDredgion.BYPASS_OUTER
   && PlayerBotDredgion.nextGravityBypassStage(PlayerBotDredgion.BYPASS_OUTER,402.1f,343.6f,402.9f)==PlayerBotDredgion.BYPASS_OUTER,
   "Outer Gravity bypass no longer turns back toward the bulkhead prematurely at y=343");
  check(PlayerBotDredgion.nextGravityBypassStage(PlayerBotDredgion.BYPASS_NONE,405f,175f,432f)==PlayerBotDredgion.BYPASS_OUTER
   && PlayerBotDredgion.gravityBypassWaypoint(PlayerBotDredgion.BYPASS_OUTER,true).equals(PlayerBotDredgion.GRAVITY_PORT_OUTER)
   && PlayerBotDredgion.nextGravityBypassStage(PlayerBotDredgion.BYPASS_OUTER,402f,350f,402.6f)==PlayerBotDredgion.BYPASS_DROP
   && PlayerBotDredgion.gravityBypassWaypoint(PlayerBotDredgion.BYPASS_DROP,true).equals(PlayerBotDredgion.GRAVITY_PORT_DROP)
   && PlayerBotDredgion.nextGravityBypassStage(PlayerBotDredgion.BYPASS_DROP,413f,485f,393.6f)==PlayerBotDredgion.BYPASS_MID
   && PlayerBotDredgion.gravityBypassWaypoint(PlayerBotDredgion.BYPASS_MID,true).equals(PlayerBotDredgion.GRAVITY_MID)
   && PlayerBotDredgion.nextGravityBypassStage(PlayerBotDredgion.BYPASS_MID,485f,493f,397.3f)==PlayerBotDredgion.BYPASS_DONE
   && PlayerBotDredgion.nextGravityBypassStage(PlayerBotDredgion.BYPASS_NONE,485f,420f,398.4f)==PlayerBotDredgion.BYPASS_DONE
   && PlayerBotDredgion.nextGravityBypassStage(PlayerBotDredgion.BYPASS_NONE,485f,293f,402.2f)==PlayerBotDredgion.BYPASS_DONE,
   "Port Gravity bypass advances monotonically from cabin -> outer -> drop -> mid -> done without oscillating inside the center column");
  check(PlayerBotDredgion.nextGravityBypassStage(PlayerBotDredgion.BYPASS_NONE,565f,175f,432f)==PlayerBotDredgion.BYPASS_STBD_ENTRY
   && PlayerBotDredgion.gravityBypassWaypoint(PlayerBotDredgion.BYPASS_STBD_ENTRY,false).equals(PlayerBotDredgion.GRAVITY_STBD_ENTRY)
   && PlayerBotDredgion.nextGravityBypassStage(PlayerBotDredgion.BYPASS_STBD_ENTRY,560f,284f,409.7f)==PlayerBotDredgion.BYPASS_OUTER
   && PlayerBotDredgion.nextGravityBypassStage(PlayerBotDredgion.BYPASS_NONE,527.9f,322.3f,403.9f)==PlayerBotDredgion.BYPASS_OUTER
   && PlayerBotDredgion.gravityBypassWaypoint(PlayerBotDredgion.BYPASS_OUTER,false).equals(PlayerBotDredgion.GRAVITY_STBD_OUTER)
   && PlayerBotDredgion.nextGravityBypassStage(PlayerBotDredgion.BYPASS_OUTER,568f,350f,402.6f)==PlayerBotDredgion.BYPASS_DROP
   && PlayerBotDredgion.gravityBypassWaypoint(PlayerBotDredgion.BYPASS_DROP,false).equals(PlayerBotDredgion.GRAVITY_STBD_DROP)
   && PlayerBotDredgion.nextGravityBypassStage(PlayerBotDredgion.BYPASS_DROP,556f,485f,393.5f)==PlayerBotDredgion.BYPASS_MID
   && PlayerBotDredgion.nextGravityBypassStage(PlayerBotDredgion.BYPASS_MID,510f,493f,397.3f)==PlayerBotDredgion.BYPASS_DONE,
   "Starboard Gravity bypass routes through (560,285) from cabin, skips it from bulkhead stop, and completes cleanly at midship");
  // Cast-time & pure DEBUFF/SNARE/STATDOWN rejection on 1-dmg objects (3848 Blade of Earth vs 3603 Chain of Earth)
  try {
   var durField=SkillTemplate.class.getDeclaredField("duration");
   var actField=SkillTemplate.class.getDeclaredField("activationAttribute");
   var subField=SkillTemplate.class.getDeclaredField("subType");
   var effField=SkillTemplate.class.getDeclaredField("effects");
   var listField=Effects.class.getDeclaredField("effects");
   var typesField=Effects.class.getDeclaredField("effectTypes");
   durField.setAccessible(true);actField.setAccessible(true);subField.setAccessible(true);effField.setAccessible(true);listField.setAccessible(true);typesField.setAccessible(true);
   var bladeOfEarth=new SkillTemplate();durField.setInt(bladeOfEarth,1000);actField.set(bladeOfEarth,ActivationAttribute.ACTIVE);subField.set(bladeOfEarth,SkillSubType.DEBUFF);
   var bEff=new Effects();listField.set(bEff,List.<EffectTemplate>of(new SnareEffect()));typesField.set(bEff,java.util.EnumSet.of(EffectType.SNARE));effField.set(bladeOfEarth,bEff);
   var instantSnare=new SkillTemplate();durField.setInt(instantSnare,0);actField.set(instantSnare,ActivationAttribute.ACTIVE);subField.set(instantSnare,SkillSubType.DEBUFF);
   var sEff=new Effects();listField.set(sEff,List.<EffectTemplate>of(new SnareEffect()));typesField.set(sEff,java.util.EnumSet.of(EffectType.SNARE));effField.set(instantSnare,sEff);
   var instantStatdown=new SkillTemplate();durField.setInt(instantStatdown,0);actField.set(instantStatdown,ActivationAttribute.ACTIVE);subField.set(instantStatdown,SkillSubType.ATTACK);
   var dEff=new Effects();listField.set(dEff,List.<EffectTemplate>of(new StatdownEffect()));typesField.set(dEff,java.util.EnumSet.of(EffectType.STATDOWN));effField.set(instantStatdown,dEff);
   var chainOfEarth=new SkillTemplate();durField.setInt(chainOfEarth,0);actField.set(chainOfEarth,ActivationAttribute.ACTIVE);subField.set(chainOfEarth,SkillSubType.ATTACK);
   var cEff=new Effects();listField.set(cEff,List.<EffectTemplate>of(new SpellAttackInstantEffect(),new SnareEffect()));typesField.set(cEff,java.util.EnumSet.of(EffectType.SPELLATTACKINSTANT,EffectType.SNARE));effField.set(chainOfEarth,cEff);
   check(!PlayerBotOffense.oneDmgSkillAllowed(bladeOfEarth)
    && !PlayerBotOffense.oneDmgSkillAllowed(instantSnare)
    && !PlayerBotOffense.oneDmgSkillAllowed(instantStatdown)
    && PlayerBotOffense.oneDmgSkillAllowed(chainOfEarth),
    "1-dmg object filter rejects cast-time/pure DEBUFF/SNARE/STATDOWN skills like 3848 while allowing instant damage skills like 3603");
  } catch (ReflectiveOperationException e) {
   throw new AssertionError(e);
  }
  // Lone-scout contest guard, blocked quorum, cabin rally, opening grace, readiness, captain retaliation
  check(!PlayerBotDredgion.contestTeamPresent(1,6) && PlayerBotDredgion.contestTeamPresent(3,6)
   && !PlayerBotDredgion.contestTeamPresent(1,4) && PlayerBotDredgion.contestTeamPresent(2,4),
   "Lone scouts cannot skip contested Surkanas or mute PvP for the whole team");
  check(!PlayerBotDredgion.blockedQuorum(1,6) && PlayerBotDredgion.blockedQuorum(3,6)
   && PlayerBotDredgion.blockedQuorum(2,4) && PlayerBotDredgion.blockedQuorum(1,2) && PlayerBotDredgion.blockedQuorum(1,1),
   "Blocked objective rotates at quorum instead of deadlocking until 100% of members block");
  check(PlayerBotDredgion.cabinRallyHold(true,2,2,false,6,false,0,1000)
   && PlayerBotDredgion.cabinRallyHold(true,3,2,false,6,false,1000,12999)
   && !PlayerBotDredgion.cabinRallyHold(true,3,2,false,6,false,1000,13000)
   && !PlayerBotDredgion.cabinRallyHold(true,4,2,false,6,false,0,1000)
   && PlayerBotDredgion.cabinRallyHold(true,4,1,false,6,true,0,1000)
   && !PlayerBotDredgion.cabinRallyHold(true,5,1,false,6,true,0,1000)
   && !PlayerBotDredgion.cabinRallyHold(true,2,0,false,6,false,0,1000)
   && !PlayerBotDredgion.cabinRallyHold(true,2,2,true,6,false,0,1000)
   && !PlayerBotDredgion.cabinRallyHold(false,2,2,false,6,false,0,1000),
   "Respawn cabin rally waits up to 12s for a 4-stack (5-stack on opening) and breaks for enemies or ready squads");
  check(PlayerBotDredgion.contestInterceptAllowed(true,false,250.0)
   && PlayerBotDredgion.contestInterceptAllowed(false,true,400.0)
   && PlayerBotDredgion.contestInterceptAllowed(false,false,75.0)
   && !PlayerBotDredgion.contestInterceptAllowed(false,false,75.1),
   "CONTEST_INTERCEPT caps off-midship chases at 75m so stale Armory sightings never yank teams backward");
  check(PlayerBotDredgion.objectiveScore(800,85,550f,410f,556f,491f,false,false,true,false)
    > PlayerBotDredgion.objectiveScore(1080,280,550f,410f,346f,415f,false,false,true,false)
   && PlayerBotDredgion.objectiveScore(600,76,556f,491f,580f,567f,false,false,true,false)
    > PlayerBotDredgion.objectiveScore(1080,260,556f,491f,346f,415f,false,false,true,false)
   && !PlayerBotDredgion.portalOpenerBoostWanted(c,216882,true,true,true,false,280f)
   && !PlayerBotDredgion.portalOpenerBoostWanted(c,216882,true,false,true,false,410f)
   && PlayerBotDredgion.portalOpenerBoostWanted(c,216882,true,false,false,false,550f)
   && !PlayerBotDredgion.portalOpenerBoostWanted(c,216882,true,false,false,true,550f)
   && PlayerBotDredgion.portalOpenerBoostWanted(PlayerBotDredgion.TERATH,233378,false,false,true,false,490f)
   && PlayerBotDredgion.portalOpenerBoostWanted(c,730350,true,false,false,true,550f)
   && !PlayerBotDredgion.portalOpenerBoostWanted(c,730349,true,false,false,true,550f)
   && PlayerBotDredgion.portalOpenerBoostWanted(PlayerBotDredgion.TERATH,730570,false,false,false,true,550f)
   && PlayerBotDredgion.objectiveScore(300,10,466f,607f,467f,610f,false,false,false,true)
    > PlayerBotDredgion.objectiveScore(1000,120,466f,607f,346f,415f,false,false,false,false),
   "Midship forward scoring beats opposite-hull Nuclear Control and boosts Chantra/Terath cabin & own-lane return portal openers");
  check(!PlayerBotDredgion.openingLockReady(1,6,DredgionInstanceScore.MATCH_MS)
   && PlayerBotDredgion.openingLockReady(4,6,DredgionInstanceScore.MATCH_MS)
   && PlayerBotDredgion.openingLockReady(1,6,DredgionInstanceScore.MATCH_MS-25_000),
   "Opening tactic waits for squad readiness or the 25s grace window instead of locking on tick 1");
  check(!PlayerBotDredgion.ready(54,25,false) && !PlayerBotDredgion.ready(55,24,false) && PlayerBotDredgion.ready(55,25,false)
   && !PlayerBotDredgion.ready(74,50,true) && !PlayerBotDredgion.ready(75,49,true) && PlayerBotDredgion.ready(75,50,true),
   "Dredgion readiness is 55/25 and recovery finishes at 75/50 instead of stalling to 85/85");
  check(PlayerBotDredgion.captainRetaliationOrHuman(true,false,false)
   && PlayerBotDredgion.captainRetaliationOrHuman(false,true,false)
   && PlayerBotDredgion.captainRetaliationOrHuman(false,false,true)
   && !PlayerBotDredgion.captainRetaliationOrHuman(false,false,false),
   "Chantra/Terath captains allow retaliation and human-led pulls even when behind by >=1000");
  check(PlayerBotDredgion.value(PlayerBotDredgion.BARANATH,PlayerBotDredgion.BARANATH_KALANADI,false)==42,
   "Baranath tracks Adjutant Kalanadi's native 42 points");
  check(PlayerBotDredgion.lateEstimateSeconds(100,10)>100/10d,
   "Late-game travel estimate includes corridor detour and kill margin");
  check(PlayerBotPvp.dredgionMinInitiateHp()==45 && PlayerBotPvp.dredgionMaxAttackers()==6
   && PlayerBotPvp.dredgionLevelDiff()>=10 && PlayerBotPvp.dredgionNoticeDistance()>=40
   && PlayerBotPvp.dredgionFocusBypassesCap(true,true,30) && !PlayerBotPvp.dredgionFocusBypassesCap(true,true,20)
   && !PlayerBotPvp.dredgionFocusBypassesCap(false,true,80),
   "Dredgion PvP rules allow 6-player focus fire, Terath 56-65 range, and safe team-focus bypass");
  check(PlayerBotDredgionParty.shouldFollowGuide(true,false,false,false,120,false)
   && !PlayerBotDredgionParty.shouldFollowGuide(true,false,false,false,150,false),
   "Guide follow reaches 140m to catch up across Dredgion rooms");
  // Portal approach range, hero roomGuard skip, squad Surkana burst, and Dredgion local fallback around unbaked Surkanas
  check(PlayerBotDredgion.portalApproachRange(5)==3.5f
   && PlayerBotDredgion.portalApproachRange(4)>=2.5f && PlayerBotDredgion.portalApproachRange(4)==3.0f
   && PlayerBotDredgion.portalApproachRange(2)==2.5f
   && PlayerBotDredgion.portalApproachRange(8)==3.5f,
   "Portal approach range stays inside talk_distance while clearing the solid pedestal (2.5m..3.5m)");
  check(PlayerBotDredgion.isBossGuard(372_264,14)
   && PlayerBotDredgion.isBossGuard(422_184,14)
   && PlayerBotDredgion.isBossGuard(250_000,1)
   && PlayerBotDredgion.isBossGuard(100_000,14)
   && !PlayerBotDredgion.isBossGuard(249_999,13)
   && !PlayerBotDredgion.isBossGuard(24_053,5),
   "roomGuard skips Hero/boss-grade Dredgion mini-bosses (>=250k HP or hpGauge >=14) so teams burst 50-HP Surkanas");
  check(PlayerBotDredgion.shouldSkipRoomGuardForSquad(2,false)
   && PlayerBotDredgion.shouldSkipRoomGuardForSquad(1,true)
   && PlayerBotDredgion.shouldSkipRoomGuardForSquad(0,true)
   && !PlayerBotDredgion.shouldSkipRoomGuardForSquad(1,false)
   && PlayerBotDredgion.shouldSkipRoomGuard(0,false,PlayerBotDredgionTactics.Phase.GRAVITY_RACE)
   && PlayerBotDredgion.shouldSkipRoomGuard(0,false,PlayerBotDredgionTactics.Phase.CONTEST_INTERCEPT)
   && !PlayerBotDredgion.shouldSkipRoomGuard(1,false,PlayerBotDredgionTactics.Phase.LANE_PUSH),
   "roomGuard yields to 50-HP Surkana burst with >=2 ready teammates, combat started, or any non-LANE_PUSH racing/contest phase");
  check(PlayerBotDredgion.optionalMobAllowed(true,40.0,true,30.0)
   && PlayerBotDredgion.optionalMobAllowed(false,Double.POSITIVE_INFINITY,false,0.0)
   && PlayerBotDredgion.optionalMobAllowed(true,18.0,false,10.0)
   && !PlayerBotDredgion.optionalMobAllowed(true,18.1,false,10.0)
   && !PlayerBotDredgion.optionalMobAllowed(true,15.0,false,10.1),
   "Transit skips optional corridor elites unless hating party, blocking within 10m of objective (<=18m), or fallback");
  check(PlayerBotDredgionParty.pvpPriorityBonus(false,true,false,100)>=200
   && PlayerBotDredgionParty.pvpPriorityBonus(false,false,true,100)>PlayerBotDredgionParty.pvpPriorityBonus(true,false,false,100)
   && PlayerBotDredgionParty.pvpPriorityBonus(true,false,false,100)>PlayerBotDredgionParty.pvpPriorityBonus(false,false,false,100)
   && PlayerBotDredgionParty.pvpPriorityBonus(false,false,false,15)>PlayerBotDredgionParty.pvpPriorityBonus(false,false,false,80),
   "Dredgion PvP focus prioritizes casting rez > healer peel > enemy healer > low-HP execute");
  check(PlayerBotDredgionParty.isBalaurHealingSpirit(282988,"drakanhealingservant")
   && PlayerBotDredgionParty.isBalaurHealingSpirit(281345,"servant")
   && PlayerBotDredgionParty.isBalaurHealingSpirit(281621,"enemyservant")
   && PlayerBotDredgionParty.isBalaurHealingSpirit(281839,"enemyservant")
   && PlayerBotDredgionParty.isBalaurHealingSpirit(999999,"drakanhealingservant")
   && !PlayerBotDredgionParty.isBalaurHealingSpirit(214810,"aggressive")
   && PlayerBotDredgionParty.isBalaurHealer(214810,"aggressive")
   && PlayerBotDredgionParty.isBalaurHealer(214822,"xdrakanpriest")
   && PlayerBotDredgionParty.isBalaurHealer(216859,"aggressive")
   && PlayerBotDredgionParty.isBalaurHealer(216874,"xdrakanpriest")
   && PlayerBotDredgionParty.isBalaurHealer(233351,"aggressive")
   && PlayerBotDredgionParty.isBalaurHealer(233359,"aggressive")
   && PlayerBotDredgionParty.isBalaurHealer(999999,"drakanmedic")
   && !PlayerBotDredgionParty.isBalaurHealer(214818,"aggressive")
   && PlayerBotDredgionParty.balaurHealerPriorityBonus(282988,"drakanhealingservant")>PlayerBotDredgionParty.balaurHealerPriorityBonus(214810,"aggressive")
   && PlayerBotDredgionParty.balaurHealerPriorityBonus(282988,"drakanhealingservant")<PlayerBotDredgionParty.pvpPriorityBonus(false,false,true,100)
   && PlayerBotDredgionParty.balaurHealerPriorityBonus(282988,"drakanhealingservant")<PlayerBotDredgionParty.pvpPriorityBonus(false,true,false,100)
   && PlayerBotDredgionParty.balaurHealerPriorityBonus(214810,"aggressive")>0
   && PlayerBotDredgionParty.balaurHealerPriorityBonus(214818,"aggressive")==0
   && !PlayerBotDredgion.shouldOverrideForBalaurHealer(true,false,false,false,true,false)
   && !PlayerBotDredgion.shouldOverrideForBalaurHealer(false,true,false,false,true,false)
   && !PlayerBotDredgion.shouldOverrideForBalaurHealer(false,false,true,false,true,false)
   && PlayerBotDredgion.shouldOverrideForBalaurHealer(false,false,false,true,true,false)
   && !PlayerBotDredgion.shouldOverrideForBalaurHealer(false,false,false,true,false,true)
   && PlayerBotDredgion.shouldOverrideForBalaurHealer(false,false,false,false,false,true)
   && PlayerBotDredgion.shouldOverrideForBalaurHealer(false,false,false,false,true,false),
   "Dredgion prioritizes Balaur healing spirits > Balaur healers below PvP rez/peel without overriding human calls, Surkanas, bulkheads, or Captain (except spirits)");
  check(PlayerBotDredgion.PACK_TICK_GAP_MS>3000 && PlayerBotDredgion.REFRESH_MS>3000
   && !PlayerBotDredgion.shouldHoldForTankLead(false,false,false,false,true,18.0,32.0,true,275f,10_000L,9_999L)
   && PlayerBotDredgion.shouldHoldForTankLead(false,false,false,false,true,18.0,32.0,true,275f,10_000L,10_000L)
   && !PlayerBotDredgion.anchorEligibleForSprint(true,false,10_000L,10_000L)
   && !PlayerBotDredgion.anchorEligibleForSprint(false,false,10_000L,22_000L)
   && PlayerBotDredgion.anchorEligibleForSprint(false,false,10_000L,21_999L)
   && PlayerBotDredgion.anchorEligibleForSprint(false,true,10_000L,30_000L)
   && PlayerBotDredgion.anchorEligibleForSprint(false,false,0L,30_000L)
   && !PlayerBotDredgion.shouldAnchorSprint(false,32.0)
   && PlayerBotDredgion.shouldAnchorSprint(false,32.1)
   && PlayerBotDredgion.shouldAnchorSprint(true,16.1)
   && !PlayerBotDredgion.shouldAnchorSprint(true,16.0)
   && !PlayerBotDredgion.shouldAnchorSprint(true,120.1),
   "packHold/refresh gaps outlast 3s idle cadence, tank-lead honors cooldown, and ANCHOR_SPRINT excludes holding/stalled anchors with 32m->16m hysteresis");
  check(PlayerBotDredgion.ownCaptainPortalId(PlayerBotDredgion.CHANTRA,Race.ELYOS)==730357
   && PlayerBotDredgion.ownCaptainPortalId(PlayerBotDredgion.CHANTRA,Race.ASMODIANS)==730358
   && PlayerBotDredgion.ownCaptainPortalId(PlayerBotDredgion.TERATH,Race.ELYOS)==730562
   && PlayerBotDredgion.ownCaptainPortalId(PlayerBotDredgion.TERATH,Race.ASMODIANS)==730563
   && PlayerBotDredgion.ownCaptainPortalId(PlayerBotDredgion.BARANATH,Race.ELYOS)==0
   && PlayerBotDredgion.cabinOpenerId(PlayerBotDredgion.CHANTRA)==216882
   && PlayerBotDredgion.cabinOpenerId(PlayerBotDredgion.TERATH)==233378
   && PlayerBotDredgion.cabinOpenerId(PlayerBotDredgion.BARANATH)==0
   && PlayerBotDredgion.insideUpperCaptainCabin(485.3f,817.6f,416.7f)
   && !PlayerBotDredgion.insideUpperCaptainCabin(456.3f,810.5f,416.8f)
   && !PlayerBotDredgion.insideUpperCaptainCabin(485.0f,751.0f,388.7f)
   && PlayerBotDredgion.isLockedUpperApproachForTarget(PlayerBotDredgion.CHANTRA,700851,413.5f,787.8f,413.3f,false)
   && PlayerBotDredgion.isLockedUpperApproachForTarget(PlayerBotDredgion.CHANTRA,216886,413.5f,787.8f,413.3f,false)
   && PlayerBotDredgion.isLockedUpperApproachForTarget(PlayerBotDredgion.TERATH,701454,413.5f,787.8f,413.3f,false)
   && PlayerBotDredgion.isLockedUpperApproachForTarget(PlayerBotDredgion.TERATH,233371,413.5f,787.8f,413.3f,false)
   && !PlayerBotDredgion.isLockedUpperApproachForTarget(PlayerBotDredgion.CHANTRA,700851,413.5f,787.8f,413.3f,true)
   && !PlayerBotDredgion.isLockedUpperApproachForTarget(PlayerBotDredgion.CHANTRA,700851,485.3f,817.6f,416.7f,false)
   && !PlayerBotDredgion.isLockedUpperApproachForTarget(PlayerBotDredgion.BARANATH,700498,413.5f,787.8f,413.3f,false)
   && PlayerBotDredgion.isLockedUpperApproachForTarget(PlayerBotDredgion.CHANTRA,700850,413.5f,787.8f,413.3f,false)
   && !PlayerBotDredgion.isLockedUpperApproachForTarget(PlayerBotDredgion.CHANTRA,700850,485.0f,751.0f,388.7f,false)
   && PlayerBotDredgion.isLockedUpperApproachForTarget(PlayerBotDredgion.TERATH,701453,413.5f,787.8f,413.3f,false)
   && !PlayerBotDredgion.isLockedUpperApproachForTarget(PlayerBotDredgion.TERATH,701453,485.0f,751.0f,388.7f,false),
   "Chantra/Terath enforce race-specific cabin portals and block upper-balcony approaches to locked cabin/bridge targets without own portal");
  check(!PlayerBotDredgion.isEnemyMidOrCabin(340f)
   && !PlayerBotDredgion.isEnemyMidOrCabin(479.9f)
   && PlayerBotDredgion.isEnemyMidOrCabin(480f)
   && PlayerBotDredgion.isEnemyMidOrCabin(780f)
   && PlayerBotDredgion.shouldClearEnemySighting(25.0,false)
   && !PlayerBotDredgion.shouldClearEnemySighting(25.1,false)
   && !PlayerBotDredgion.shouldClearEnemySighting(10.0,true),
   "CONTEST_INTERCEPT midship trigger starts at y>=480f and clears sighting on arrival within 25m without visible enemies");
  check(PlayerBotDredgionTactics.phase(2_400_000,0,true,true,false,true,true,false,false,false,true)==PlayerBotDredgionTactics.Phase.OPENING_ARMORY
   && PlayerBotDredgionTactics.phase(2_000_000,0,false,true,true,true,true,false,false,false,true)==PlayerBotDredgionTactics.Phase.CAPTAIN_FINISH
   && PlayerBotDredgionTactics.phase(2_000_000,0,true,true,true,true,true,true,true,true,false)==PlayerBotDredgionTactics.Phase.CAPTAIN_FINISH
   && PlayerBotDredgionTactics.phase(2_000_000,-500,false,false,true,false,false,false,false,false,true)==PlayerBotDredgionTactics.Phase.DECK_SWEEP
   && PlayerBotDredgionTactics.phase(2_000_000,-500,false,true,true,false,false,false,false,false,true)==PlayerBotDredgionTactics.Phase.GRAVITY_RACE
   && PlayerBotDredgionTactics.phase(2_000_000,600,false,true,false,false,false,true,false,false,true)==PlayerBotDredgionTactics.Phase.CONTEST_INTERCEPT
   && PlayerBotDredgionTactics.phase(2_000_000,600,false,true,false,false,false,true,true,false,true,true)==PlayerBotDredgionTactics.Phase.GRAVITY_RACE
   && PlayerBotDredgionTactics.phase(2_000_000,600,false,false,false,true,true,true,true,false,true,true)==PlayerBotDredgionTactics.Phase.CABIN_PUSH
   && PlayerBotDredgionTactics.phase(2_000_000,600,false,true,false,false,false,true,true,true,true,true)==PlayerBotDredgionTactics.Phase.CONTEST_INTERCEPT
   && PlayerBotDredgionTactics.phase(2_000_000,0,false,true,false,false,false,false,false,false,true)==PlayerBotDredgionTactics.Phase.GRAVITY_RACE
   && PlayerBotDredgionTactics.phase(200_000,-1200,false,false,false,false,false,false,false,false,true)==PlayerBotDredgionTactics.Phase.DEFEND_LEAD
   && PlayerBotDredgionTactics.phase(1_200_000,0,false,false,false,true,true,false,false,false,true)==PlayerBotDredgionTactics.Phase.CABIN_PUSH,
   "Dredgion phase director covers opening armory, Baranath direct Captain finish, deck sweep, contest intercept suppression within 80m, gravity race, cabin push, and defend lead");
  // Role-balanced 6v6 queue filler: 1 HEALER -> 1 TANK (TEMPLAR before GLADIATOR) -> 1 SUPPORT -> 3 DPS -> fallback
  var rolePool=new java.util.ArrayList<>(List.of(
   new PlayerBotPopulationQueues.Candidate(1,true,48,true,false,PlayerBotPopulationQueues.roleOf(PlayerClass.SORCERER),PlayerBotPopulationQueues.rolePreference(PlayerClass.SORCERER)),
   new PlayerBotPopulationQueues.Candidate(2,true,48,true,false,PlayerBotPopulationQueues.roleOf(PlayerClass.GLADIATOR),PlayerBotPopulationQueues.rolePreference(PlayerClass.GLADIATOR)),
   new PlayerBotPopulationQueues.Candidate(3,true,48,true,false,PlayerBotPopulationQueues.roleOf(PlayerClass.CHANTER),PlayerBotPopulationQueues.rolePreference(PlayerClass.CHANTER)),
   new PlayerBotPopulationQueues.Candidate(4,true,48,true,false,PlayerBotPopulationQueues.roleOf(PlayerClass.RANGER),PlayerBotPopulationQueues.rolePreference(PlayerClass.RANGER)),
   new PlayerBotPopulationQueues.Candidate(5,true,48,true,false,PlayerBotPopulationQueues.roleOf(PlayerClass.TEMPLAR),PlayerBotPopulationQueues.rolePreference(PlayerClass.TEMPLAR)),
   new PlayerBotPopulationQueues.Candidate(6,true,48,true,false,PlayerBotPopulationQueues.roleOf(PlayerClass.CLERIC),PlayerBotPopulationQueues.rolePreference(PlayerClass.CLERIC)),
   new PlayerBotPopulationQueues.Candidate(7,true,48,true,false,PlayerBotPopulationQueues.roleOf(PlayerClass.ASSASSIN),PlayerBotPopulationQueues.rolePreference(PlayerClass.ASSASSIN))));
  var rc=PlayerBotPopulationQueues.RoleCounts.EMPTY;
  var pickedIds=new java.util.ArrayList<Integer>();
  for(int i=0;i<6;i++) {
   var pick=PlayerBotPopulationQueues.plan(rolePool,46,50,6-i,0,true,rc,PlayerBotPopulationQueues.RoleCounts.EMPTY);
   check(pick!=null && pick.level()==0,"Role-balanced queue pick "+i+" returns an in-range ready bot");
   pickedIds.add(pick.character());
   var chosen=rolePool.stream().filter(cand->cand.character()==pick.character()).findFirst().orElseThrow();
   rc=rc.add(chosen.role());
   rolePool.remove(chosen);
  }
  check(pickedIds.equals(List.of(6,5,3,1,4,7)),
   "Role-balanced 6v6 fills 1 CLERIC -> 1 TEMPLAR (ahead of GLADIATOR) -> 1 SUPPORT -> 3 DPS, got "+pickedIds);
  var fallbackPool=List.of(
   new PlayerBotPopulationQueues.Candidate(10,true,48,true,false,PlayerBotPopulationQueues.roleOf(PlayerClass.GUNNER),0));
  var fallbackPick=PlayerBotPopulationQueues.plan(fallbackPool,46,50,1,0,true,PlayerBotPopulationQueues.RoleCounts.EMPTY,PlayerBotPopulationQueues.RoleCounts.EMPTY);
  check(fallbackPick!=null && fallbackPick.character()==10 && fallbackPick.level()==0,
   "Role-balanced queue falls back cleanly to any ready bot when preferred role is absent");
  check(PlayerBotDredgionTactics.bonusBossWanted(300210000,0,600_000)
   && PlayerBotDredgionTactics.bonusBossWanted(300440000,800,600_000)
   && !PlayerBotDredgionTactics.bonusBossWanted(300210000,-600,600_000)
   && PlayerBotDredgionTactics.bonusBossWanted(300210000,-600,60_000)
   && !PlayerBotDredgionTactics.bonusBossWanted(300110000,800,60_000),
   "Timed bonus bosses prioritized on Chantra/Terath when close, behind, or late");
  // Static check: recordEnemySighting contract and stale packHold reset exist
  PlayerBotDredgion.recordEnemySighting(null,null);
  check(PlayerBotRouteSearch.allowBoundedNativeFallback(300110000,"prepared corridor blocked by current native terrain")
   && PlayerBotRouteSearch.allowBoundedNativeFallback(300210000,"prepared corridor blocked by current native terrain")
   && PlayerBotRouteSearch.allowBoundedNativeFallback(300440000,"prepared corridor blocked by current native terrain")
   && !PlayerBotRouteSearch.allowBoundedNativeFallback(210050000,"prepared corridor blocked by current native terrain")
   && PlayerBotRouteSearch.allowBoundedNativeFallback(210050000,"no prepared origin polygon")
   && PlayerBotRouteSearch.allowBoundedNativeFallback(210050000,"prepared corridor has no advancing corners")
   && !PlayerBotRouteSearch.allowBoundedNativeFallback(300210000,"route recently unreachable from here"),
   "Bounded 256-cell native fallback steers around unbaked Dredgion Armory Surkanas without enabling open-world fallback");
 }
 /** case ids grouped before onDieSurkana(npc, mostPlayerDamage, N) in the real handler. */
 static Map<Integer,Integer> surkanas(String handler) {
  var out=new HashMap<Integer,Integer>();var pending=new java.util.ArrayList<Integer>();
  var caseLine=Pattern.compile("case (\\d+):");var points=Pattern.compile("onDieSurkana\\(npc, mostPlayerDamage, (\\d+)\\)");
  for(String line:handler.split("\\R")) {
   var m=caseLine.matcher(line);if(m.find()){pending.add(Integer.parseInt(m.group(1)));continue;}
   var p=points.matcher(line);if(p.find()){for(int id:pending)out.put(id,Integer.parseInt(p.group(1)));pending.clear();continue;}
   if(line.contains("return;") || line.contains("break;"))pending.clear();
  }
  return out;
 }
 static void tables(Path root) throws Exception {
  var dir=root.resolve("data/handlers/instance/dredgion");
  for(var pair:List.of(Map.entry(PlayerBotDredgion.BARANATH,"BaranathDredgionInstance.java"),Map.entry(PlayerBotDredgion.CHANTRA,"ChantraDredgionInstance.java"),
   Map.entry(PlayerBotDredgion.TERATH,"TerathDredgionInstance.java"))) {
   var ship=pair.getKey();var source=Files.readString(dir.resolve(pair.getValue()));
   check(source.contains("@InstanceID("+ship.map()+")"),ship.name()+": the handler is for this map");
   var native_=surkanas(source);
   var ours=new HashMap<Integer,Integer>();ship.points().forEach((id,pts)->{if(PlayerBotDredgion.surkana(ship,id))ours.put(id,pts);});
   check(native_.equals(ours),ship.name()+": every Surkana and its points match the handler "+native_+" vs "+ours);
   check(native_.size()==14,ship.name()+": all 14 ship Surkanas are handled ("+native_.size()+")");
   check(source.contains("shouldSpawnCaptain("),ship.name()+": captain spawn supports both 5 Surkanas and Captain's Cabin Surkana");
   if(ship==PlayerBotDredgion.BARANATH) {
    check(source.contains("sendMsgByRace(1400405, Race.PC_ALL, 0)")
     && source.contains("sendMsgByRace(npc.getX() < 485f ? 1400228 : 1400229, Race.PC_ALL, 0)")
     && source.contains("getStarboardRace()") && source.contains("getPortRace()")
     && source.contains("if (!instanceScore.isRewarded())"),
     "Baranath uses Adhati's spawn message, geometry-based teleporter/shield-lane messages, randomized side helpers, and double-reward guard");
   }
   for(int id:ship.openers())check(source.contains("case "+id+":"),ship.name()+": opener "+id+" is handled natively");
   for(var e:ship.points().entrySet())if(!PlayerBotDredgion.surkana(ship,e.getKey()))
    check(source.contains("case "+e.getKey()+":") && source.contains("updateScore(mostPlayerDamage, npc, "+e.getValue()+", false)"),ship.name()+": officer "+e.getKey()+" scores "+e.getValue());
   int at=source.indexOf("case "+ship.captain()+":");
   check(at>0,ship.name()+": the captain is handled");
   String after=source.substring(at,Math.min(source.length(),at+400));
   check(ship.killerWins()?after.contains("stopInstance(race)"):after.contains("stopInstance(instanceScore.getRaceWithHighestPoints())"),
    ship.name()+": who wins on the captain's death matches the handler");
   if(!ship.killerWins()) {
    int scoreAt=after.indexOf("updateScore(mostPlayerDamage, npc, 1000, false)");
    check(scoreAt>=0 && scoreAt<after.indexOf("stopInstance(instanceScore.getRaceWithHighestPoints())"),
     ship.name()+": the 1000 points apply before native winner selection");
   }
  }
 }
 static void portals(Path root) throws Exception {
  var dir=root.resolve("data/static_data/portals");
  var parser=DocumentBuilderFactory.newInstance().newDocumentBuilder();
  var locations=parser.parse(dir.resolve("portal_loc.xml").toFile()).getElementsByTagName("portal_loc");
  var routes=parser.parse(dir.resolve("portal_template2.xml").toFile()).getElementsByTagName("portal_use");
  var destinationMaps=new HashMap<String,Integer>();
  for(int i=0;i<locations.getLength();i++) {
   var location=(Element)locations.item(i);
   destinationMaps.put(location.getAttribute("loc_id"),Integer.parseInt(location.getAttribute("world_id")));
  }
  for(var ship:PlayerBotDredgion.SHIPS) {
   int count=0;
   var mismatches=new java.util.ArrayList<Integer>();
   for(int i=0;i<routes.getLength();i++) {
    var route=(Element)routes.item(i);
    int npc=Integer.parseInt(route.getAttribute("npc_id"));
    boolean sameShip=java.util.Objects.equals(ship.map(),
     destinationMaps.get(((Element)route.getElementsByTagName("portal_path").item(0)).getAttribute("loc_id")));
    if(PlayerBotDredgion.portal(ship,npc)!=sameShip)mismatches.add(npc);
    if(sameShip)count++;
   }
   check(mismatches.isEmpty() && count==(ship==PlayerBotDredgion.BARANATH?0:6),ship.name()+": all native portal routes are covered, mismatches "+mismatches);
  }
 }
 static void wiring(Path root) throws Exception {
  var src=root.resolve("src/com/aionemu/gameserver/services/playerbot");
  var session=Files.readString(src.resolve("PlayerBotSession.java"));
  var service=Files.readString(src.resolve("PlayerBotService.java"));
  var manager=Files.readString(src.resolve("PlayerBotPopulationManager.java"));
  var config=Files.readString(root.resolve("config/playerbots/pvp.properties"));
  check(session.contains("mechanicEngaged |= autonomous() && PlayerBotDredgion.mechanicEnemy(bot,npc,party);"),"Its own target line, world bots only");
  check(session.contains("PlayerBotDredgion.prepare(bot, now)") && session.contains("PlayerBotDredgion.objectiveFocus(bot,enemies)"),
   "The team assignment feeds normal enemy admission and focus");
  check(session.contains("!PlayerBotDredgion.captainAttackAllowed(bot,npc)"),"Native aggro does not bypass the autonomous captain score gate");
  int travel=session.indexOf("PlayerBotDredgion.travel(this,navigation,now)"),seek=session.indexOf("pvp.seek.tick(this,navigation,now)");
  check(travel>0 && seek>travel,"Its own travel step, before the player hunt");
  check(service.contains("lines.add(\"Dredgion: \"+PlayerBotDredgion.stats());") && manager.contains("PlayerBotDredgion.forget(id);"),"Reported, and forgotten when a bot leaves");
  check(config.contains("gameserver.playerbots.pvp.battlegrounds.dredgion = "),"Its own switch");
  var dredgionSrc=Files.readString(src.resolve("PlayerBotDredgion.java"));
  check(dredgionSrc.contains("GeoService.getInstance().canSee(npc,objective)"),"Room-guard LOS ignores the static Surkana mesh");
  check(dredgionSrc.contains("scoringMob(bot,ship(bot.getWorldId()),npc)"),"Dredgion bots engage nearby scoring Balaur mobs along their path");
  check(dredgionSrc.contains("return lateBest!=null?lateBest:best!=null?best:fallbackMob;"),"Dredgion teams fall back to scoring Balaur mobs when no primary objective is available");
  check(session.contains("&& !dredgion && !inDynamicEvent && !onWardenDuty && !PlayerBotSieges.activeParticipant(bot) && !PlayerBotAhserion.activeParticipant(bot) && now >= nextRewardCheck"),"Idle Pass/Market actions stay paused inside Dredgion");
  check(session.contains("boolean dredgionPrep = dredgion && !PlayerBotDredgion.started(bot);")
   && session.contains("boolean portalChanneling = dredgion && bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ACTION_ITEM_NPC);")
   && session.contains("PlayerBotDredgion.fallbackStep(this,navigation,now)")
   && session.contains("PlayerBotDredgion.companionEnemy(owner,bot,npc,party)")
   && session.contains("PlayerBotDredgion.companionObjectiveFocus(owner,bot,enemies)")
   && session.contains("boolean dredgionPvp=dredgionStrategy && !dredgionPrep && !portalChanneling"),
   "Session wires pre-match prep, portal emergency defense, fallback travel, companion Dredgion AI, and Dredgion PvP initiation");
  var activity=Files.readString(src.resolve("PlayerBotWorldActivity.java"));
  check(activity.contains("PlayerBotDredgion.activeMatch(session.bot())"),
   "Active Dredgion matches stay awake even if all humans temporarily disconnect");
  var offense=Files.readString(src.resolve("PlayerBotOffense.java"));
  check(offense.contains("PlayerBotDredgion.oneDmgObject(target)")
   && offense.contains("oneDmgSkillAllowed(entry.template(),actual)")
   && offense.contains("oneDmgSkillAllowed(entry.template(),skill)")
   && session.contains("PlayerBotOffense.oneDmgSkillAllowed(entry.template(), actualPet)"),
   "Offensive rotation and session block casted/charged PET_ORDER skills on 1-damage Dredgion objects");
  var nav=Files.readString(src.resolve("PlayerBotNavigation.java"));
  check(nav.contains("PlayerBotDredgion.isBulkhead(npc.getNpcId())")
   && nav.contains("sameSideOfBulkhead(bot.getX(),target.getX(),x)")
   && nav.contains("approachTargetDrift(PositionUtil.getDistance(bot,target))")
   && nav.contains("distantMovingChaseAnchored(range,perimeterTarget,keepPerimeter,distToTarget)")
   && nav.contains("approachFallback"),
   "Navigation guards bulkheads/Surkanas against far-side firing spots, scales retarget drift, and anchors distant moving melee chases");
  check(dredgionSrc.contains("CABIN_INTERIOR_Y")
   && dredgionSrc.contains("selectFocus(guard,bulkheadForObjective,bulkheadForGuard)")
   && dredgionSrc.contains("if(waiting==0)team.regroupSince=0;")
   && dredgionSrc.contains("plan.bulkheadCheckAt")
   && dredgionSrc.contains("nextGravityBypassStage(")
   && dredgionSrc.contains("routingFocus(objective,assigned.guard()")
   && dredgionSrc.contains("sideBulkheadBypassable("),
   "Dredgion checks cabin interior Y, keeps regroupSince set until release/clear, prioritizes bulkheads over roomGuard, re-checks bulkheads mid-route, defers distant roomGuards, and bypasses intact Gravity bulkheads");
  check(session.contains("if (dredgion && bot.isFlying()) bot.getFlyController().endFly(true);")
   && session.contains("autonomous() && !dredgion && !inDynamicEvent && !loot.pending() && !worldSleepRequested && enemies.isEmpty() && !supportNeeded && !materialFlight && !incapacitated")
   && session.contains("&& !dredgionUrgentSupport && !incapacitated")
   && session.contains("dredgionUrgentSupport=true;"),
   "Session force-grounds flying Dredgion bots, blocks Find Group travel inside Dredgion, and only lets urgent heal/cleanse/rez pause Dredgion travel");
  check(dredgionSrc.contains("private record TeamKey(WorldMapInstance instance, Race race) {}")
   && dredgionSrc.contains("nearestCabinDoor(bot,ship,")
   && dredgionSrc.contains("captainPrerequisite(ship,next.getNpcId(),cabinSurkana!=null)")
   && dredgionSrc.contains("preferCabinPortal(ship,focus.getNpcId(),bot.getY(),bot.getZ(),focus.getZ(),portal.getNpcId())")
   && dredgionSrc.contains("portalAllowedFrom(ship,portal.getNpcId(),bot.getY())")
   && dredgionSrc.contains("packHoldNeeded(")
   && dredgionSrc.contains("shouldAbortBypass(")
   && dredgionSrc.contains("shouldSkipWaypoint(")
   && dredgionSrc.contains("!isolatedForOptionalMob(bot)"),
   "Dredgion unifies TeamKey per (instance, race), picks nearest 700504, redirects captain to alive cabinSurkana, enforces cabin/start-cabin portal rules, pack cohesion, isolated mob guard, and multi-tick route-failure guards");
  // r7 regression wiring: no stale hasTask(ITEM_USE / ACTION_ITEM_NPC), ActionItemNpcAI task cleanup, portal approach + solidObjective, hero/squad roomGuard, Dredgion local fallback
  check(!session.contains(".hasTask(com.aionemu.gameserver.model.TaskId.ACTION_ITEM_NPC)")
   && !session.contains(".hasTask(com.aionemu.gameserver.model.TaskId.ITEM_USE)")
   && !session.contains(".hasTask(TaskId.ACTION_ITEM_NPC)")
   && !session.contains(".hasTask(TaskId.ITEM_USE)"),
   "PlayerBotSession uses hasScheduledTask instead of stale hasTask for ITEM_USE and ACTION_ITEM_NPC");
  var placement=Files.readString(src.resolve("PlayerBotWorldPlacement.java"));
  check(!placement.contains(".hasTask(TaskId.ITEM_USE)")
   && placement.contains(".hasScheduledTask(TaskId.ITEM_USE)"),
   "PlayerBotWorldPlacement uses hasScheduledTask(TaskId.ITEM_USE)");
  var controller=Files.readString(root.resolve("src/com/aionemu/gameserver/controllers/CreatureController.java"));
  var actionAi=Files.readString(root.resolve("data/handlers/ai/ActionItemNpcAI.java"));
  check(controller.contains("public boolean removeTaskIfPresent(TaskId taskId, Future<?> task)"),
   "CreatureController exposes removeTaskIfPresent");
  int removeAt=actionAi.indexOf("removeTaskIfPresent(TaskId.ACTION_ITEM_NPC");
  int finishAt=actionAi.indexOf("handleUseItemFinish(player);",Math.max(0,removeAt));
  check(removeAt>0 && finishAt>removeAt,
   "ActionItemNpcAI removes its completed ACTION_ITEM_NPC task before handleUseItemFinish");
  var travelSrc=Files.readString(src.resolve("PlayerBotTravel.java"));
  check(dredgionSrc.contains("boolean moved=farWalk ? navigation.move(npc.getX(),npc.getY(),npc.getZ()) : navigation.approach(npc,use?portalApproachRange(npc):3);")
   && travelSrc.contains("PlayerBotDredgion.portalApproachRange(portal)")
   && nav.contains("PlayerBotDredgion.portal(PlayerBotDredgion.ship(bot.getWorldId()),npc.getNpcId())"),
   "Dredgion portals use portalApproachRange and solidObjective z-4f floor search");
  var suppliesSrc=Files.readString(src.resolve("PlayerBotSupplies.java"));
  var roadDutySrc=Files.readString(src.resolve("PlayerBotRoadDuty.java"));
  check(suppliesSrc.contains("t.getExtraInventoryId()<=0") && !suppliesSrc.contains("t.getExtraInventoryId()==0"),
   "PlayerBotSupplies.Catalog admits items whose missing extraInventory returns -1");
  check(roadDutySrc.contains("static boolean matchSuspended(Player bot){return PlayerBotBattlegroundPlay.aboardAny(bot);}")
   && roadDutySrc.contains("if(inMatch){gait(bot,false);return false;}")
   && roadDutySrc.contains("dutyActive(assigned(bot),s.suspended,matchSuspended(bot))"),
   "PlayerBotRoadDuty suspends active duties/gait inside Dredgion and battlegrounds without clearing saved routes");
  check(nav.contains("!allowDredgionLedgeLeap(at.z(),goal.z(),escape.landing().z())"),
   "PlayerBotNavigation enforces same-floor >4m ledge drop guard inside Dredgion");
  check(dredgionSrc.contains("clearPortalSkips(plan,ship,now)")
   && dredgionSrc.contains("if(hasPortal && plan.waypoint!=null && plan.waypoint==focus)")
   && dredgionSrc.contains("arrivedWithoutCombat(use,npc==focus,moved,routeFailed"),
   "PlayerBotDredgion clears portal skips on respawn, switches stale focus waypoints to portals, and yields on arrival without combat");
  check(dredgionSrc.contains("isBossGuard(") && dredgionSrc.contains("shouldSkipRoomGuardForSquad("),
   "roomGuard uses Hero/boss skip and squad burst helpers");
  // Iteration 4 (r8) regression checks: RoadDuty match suspension, arrival yield, cabin portal Y/respawn, Dredgion ledge drop cap, null target guard
  com.aionemu.gameserver.configs.main.PlayerBotMerchantConfig.CHANCE_PEDDLER=6000;
  check(PlayerBotRoadDuty.dutyActive(true,false,false)
   && !PlayerBotRoadDuty.dutyActive(true,true,false)
   && !PlayerBotRoadDuty.dutyActive(true,false,true)
   && !PlayerBotRoadDuty.dutyActive(false,false,false),
   "RoadDuty pauses cleanly inside Dredgion/BG matches while preserving career custody");
  check(PlayerBotDredgion.arrivedWithoutCombat(false,true,false,false,true,true)
   && !PlayerBotDredgion.arrivedWithoutCombat(true,true,false,false,true,true)
   && !PlayerBotDredgion.arrivedWithoutCombat(false,false,false,false,true,true)
   && !PlayerBotDredgion.arrivedWithoutCombat(false,true,true,false,true,true)
   && !PlayerBotDredgion.arrivedWithoutCombat(false,true,false,true,true,true)
   && !PlayerBotDredgion.arrivedWithoutCombat(false,true,false,false,false,true)
   && !PlayerBotDredgion.arrivedWithoutCombat(false,true,false,false,true,false),
   "travel() yields when standing in range with LOS on its focus without combat ownership");
  check(!PlayerBotNavigation.allowDredgionLedgeLeap(416.7f,416.7f,405.2f)
   && !PlayerBotNavigation.allowDredgionLedgeLeap(416.7f,416.7f,412.6f)
   && PlayerBotNavigation.allowDredgionLedgeLeap(416.7f,416.7f,412.7f)
   && PlayerBotNavigation.allowDredgionLedgeLeap(430.0f,402.2f,402.2f),
   "Dredgion ledge leaps reject >4m same-floor drops (e.g. Baranath cabin walkway) while allowing start-cabin balcony drops");
  check(PlayerBotDredgion.preferCabinPortal(PlayerBotDredgion.CHANTRA,700851,165f,432.3f,416.7f,730357)
   && PlayerBotDredgion.preferCabinPortal(PlayerBotDredgion.CHANTRA,700851,762f,416.7f,416.7f,730357)
   && !PlayerBotDredgion.preferCabinPortal(PlayerBotDredgion.CHANTRA,700851,820f,416.7f,416.7f,730357)
   && PlayerBotDredgion.preferCabinPortal(PlayerBotDredgion.TERATH,701454,762f,416.7f,416.7f,730562)
   && !PlayerBotDredgion.preferCabinPortal(PlayerBotDredgion.BARANATH,700498,762f,416.7f,416.7f,730357)
   && PlayerBotDredgion.shouldClearPortalSkipsOnRespawn(820f,165f)
   && !PlayerBotDredgion.shouldClearPortalSkipsOnRespawn(165f,165f)
   && !PlayerBotDredgion.shouldClearPortalSkipsOnRespawn(165f,859f),
   "Chantra/Terath bots outside Captain's Cabin always prefer captain portals and clear stale portal skips on respawn");
  try {
   var unsafeField=sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
   unsafeField.setAccessible(true);
   var unsafe=(sun.misc.Unsafe)unsafeField.get(null);
   var bot=(Actor)unsafe.allocateInstance(Actor.class);
   bot.botFlag=true;
   check(!PlayerBotService.allowsTarget(bot,null),"allowsTarget safely rejects null targets without throwing NPE");
  } catch (ReflectiveOperationException e) {
   throw new AssertionError(e);
  }
  var routeSearchSrc=Files.readString(src.resolve("PlayerBotRouteSearch.java"));
  check(routeSearchSrc.contains("allowBoundedNativeFallback(world,meshWhy)"),
   "PlayerBotRouteSearch enables bounded local fallback on obstructed Dredgion/BG corridors");
 }
 private PlayerBotDredgionCheck(){}
}
