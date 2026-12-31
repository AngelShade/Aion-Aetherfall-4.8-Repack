/* Native Aion adapter for AttackAction::Attack and AttackersValue::{Calculate,
 * AddAttackersOf,IsPossibleTarget}, mod-playerbots 037c01418b5d01506917a3db9b44fd56ac5f965c.
 * GPL-2.0-or-later; third-party/playerbots/AUTHORS.md. Tactical weights are local policy. */
package com.aionemu.gameserver.services.playerbot;

import java.util.*;
import com.aionemu.gameserver.configs.main.PlayerBotConfig;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.skillengine.effect.AbnormalState;
import com.aionemu.gameserver.skillengine.effect.EffectType;
import com.aionemu.gameserver.utils.PositionUtil;
import com.aionemu.gameserver.world.geo.GeoService;
import static com.aionemu.gameserver.services.playerbot.PlayerBotRules.*;

/** Bounded, visible combat information only. Humans receive no special target bonus. */
final class PlayerBotPvp {
 private final PlayerBotSession session;
 private volatile Creature current;
 private volatile boolean outnumberedRetreat;
 private volatile float[] retreatAllyCentroid;
 private float originX,originY,originZ;
 private long started,quietUntil;
 final PlayerBotRifts rifts=new PlayerBotRifts();
 final PlayerBotPvpSeek seek=new PlayerBotPvpSeek();
 PlayerBotPvp(PlayerBotSession session){this.session=session;}
 static boolean playerOwned(Creature target){return target!=null && target.getMaster() instanceof Player;}
 static boolean held(Creature target){return target.getEffectController().isAbnormalSet(AbnormalState.SLEEP)
  || target.getEffectController().isAbnormalSet(AbnormalState.PARALYZE)
  || target.getEffectController().isUnderFear();}
 /** Only Sleep breaks on damage in Aion; Fear and Paralyze remain active PvP kill windows. */
 static boolean sleepHeld(Creature target){return target.getEffectController().isAbnormalSet(AbnormalState.SLEEP);}
 /** Hard reflect or invulnerability where direct damage either reflects back or completely whiffs. */
 static boolean hardReflectOrInvuln(Creature target){return target!=null && (target.isInvulnerable()
  || target.getEffectController().hasAbnormalEffect(e->e.getSkillTemplate()!=null
   && e.getSkillTemplate().hasAnyEffect(EffectType.REFLECTOR,EffectType.INVULNERABLEWING)));}
 private boolean legal(Creature target) {
  Player bot=session.bot();
  if(PlayerBotRoadDuty.onDuty(bot) && !PlayerBotRoadDuty.withinRoad(bot,100))return false;
  return PlayerBotConfig.PVP_ENABLED && playerOwned(target) && target!=bot && target.isSpawned() && !target.isDead()
   && !target.getLifeStats().isAboutToDie() && !target.isInvulnerable() && !target.isSpawnProtectedFrom(bot)
   && target.getWorldId()==bot.getWorldId() && target.getInstanceId()==bot.getInstanceId()
   && (!PlayerBotRoadDuty.onDuty(bot) || PlayerBotRoadDuty.state(bot).route.distance(target.getX(),target.getY(),target.getZ())<=100)
   && bot.isEnemy(target) && bot.canSee(target) && bot.getKnownList().sees(target)
   && !(target.getMaster() instanceof Player p && p.isUsingFlightTransporterOrWindstream());
 }
 private boolean dredgion(Player bot) {
  return PlayerBotDredgion.enabled() && PlayerBotDredgion.aboard(bot);
 }
 private boolean battlegroundOrArena(Player bot) {
  return dredgion(bot) || PlayerBotBattlegroundPlay.aboard(bot) && PlayerBotBattlegroundPlay.enabledForMap(bot.getWorldId());
 }
 private static boolean recent(Creature ally,Creature enemy,long now) {
  return ally.getAggroList().stream().anyMatch(a->a.getHate()>0 && now-a.getLastInteractionTime()<12000
   && (a.getAttacker()==enemy || a.getAttacker().getMaster()==enemy.getMaster()));
 }
 private static boolean threatensOne(Creature enemy,Player p,long now) {
  var cast=enemy.getCastingSkill();
  return !p.isDead() && (recent(p,enemy,now)
   || p.getSummon()!=null && recent(p.getSummon(),enemy,now)
   || cast!=null && cast.getFirstTarget()!=null && cast.getFirstTarget().getMaster()==p
    && cast.getSkillTemplate()!=null && cast.getSkillTemplate().getProperties()!=null
    && cast.getSkillTemplate().getProperties().getTargetRelation()==com.aionemu.gameserver.skillengine.properties.TargetRelationAttribute.ENEMY);
 }
 static boolean threatens(Creature enemy,List<Player> allies,long now) {
  for(var p:allies)if(threatensOne(enemy,p,now))return true;
  return false;
 }
 private static double threatenedHealerMinHp(Creature enemy,List<Player> party,Player bot,long now) {
  double lowest=-1;
  for(var ally:party) {
   if(ally==null || ally==bot || ally.isDead() || roleFor(ally.getPlayerClass())!=Role.HEALER)continue;
   if(threatensOne(enemy,ally,now)){double h=hp(ally);if(lowest<0 || h<lowest)lowest=h;}
  }
  return lowest;
 }
 boolean allows(Creature target,List<Player> party,boolean explicit,Order order) {
  if(order==Order.PASSIVE || !legal(target))return false;
  if(sleepHeld(target) && !explicit)return false;
  Player bot=session.bot();
  if(dredgion(bot) && PlayerBotMarks.nativeCcMarked(bot,target))return false;
  if(!PositionUtil.isInRange(session.autonomous()?bot:session.owner(),target,session.autonomous()?PlayerBotConfig.PVP_CHASE_DISTANCE:45))return false;
  if(!session.autonomous() && order==Order.GUARD && !PositionUtil.isInRange(bot,target,20))return false;
  if(target==current && PositionUtil.getDistance(target,originX,originY,originZ)>PlayerBotConfig.PVP_CHASE_DISTANCE)return false;
  return explicit || target==current || threatens(target,party,System.currentTimeMillis());
 }
 static int dredgionMinInitiateHp(){return 45;}
 static int dredgionMinInitiateMp(){return 15;}
 static int dredgionMaxAttackers(){return 6;}
 static int dredgionLevelDiff(){return Math.max(10,PlayerBotConfig.PVP_LEVEL_DIFFERENCE);}
 static float dredgionNoticeDistance(){return Math.max(40f,PlayerBotConfig.PVP_NOTICE_DISTANCE);}
 static boolean dredgionFocusBypassesCap(boolean dredgion,boolean partyFocus,double botHp){return dredgion && partyFocus && botHp>=25;}
 static boolean dredgionOutnumbered(boolean dredgion,int allyPlayers,int enemyPlayers){return dredgion && allyPlayers>=1 && allyPlayers<=2 && enemyPlayers>=4;}
 static boolean generalOutnumbered(boolean duel,int allyPlayers,int enemyPlayers){return !duel && allyPlayers>=1 && allyPlayers<=2 && enemyPlayers>=4;}
 /** Shared PvP teamfight bonus: rez/heal interrupts, enemy healers, peeling own healer, and executes. */
 static double teamfightTargetBonus(boolean partyFocus,boolean castingResurrect,boolean castingHeal,
   boolean enemyHealer,boolean enemyHealerInCombat,boolean attackingOwnHealer,double ownHealerHp,double targetHp) {
  double bonus=partyFocus?30:0;
  if(castingResurrect)bonus+=210;
  else if(castingHeal)bonus+=135;
  else if(enemyHealer)bonus+=enemyHealerInCombat?110:75;
  if(attackingOwnHealer)bonus+=ownHealerHp<50?85:ownHealerHp<80?55:35;
  if(targetHp>0 && targetHp<=20)bonus+=45;
  else if(targetHp>0 && targetHp<=35)bonus+=28;
  else if(targetHp>0 && targetHp<=50)bonus+=12;
  return bonus;
 }
 /** Dredgion-only teamfight focus, interrupt, peel, and execute bonuses layered onto base choose() score. */
 static double dredgionTargetBonus(boolean partyFocus,boolean castingResurrect,boolean castingHeal,
   boolean enemyHealer,boolean enemyHealerInCombat,boolean attackingOwnHealer,double ownHealerHp,double targetHp) {
  double bonus=partyFocus?30:0;
  if(castingResurrect)bonus+=210;
  else if(castingHeal)bonus+=135;
  else if(enemyHealer)bonus+=enemyHealerInCombat?110:75;
  if(attackingOwnHealer)bonus+=ownHealerHp<50?85:ownHealerHp<80?55:35;
  if(targetHp>0 && targetHp<=20)bonus+=45;
  else if(targetHp>0 && targetHp<=35)bonus+=28;
  else if(targetHp>0 && targetHp<=50)bonus+=12;
  return bonus;
 }
 /** Largest alive-ally cluster centroid (breaking ties by closest to bot). Returns null if no other alive ally exists. */
 static float[] allyClusterCentroid(float botX,float botY,float botZ,List<float[]> allies,float clusterRadius) {
  if(allies==null || allies.isEmpty())return null;
  float[] best=null;int bestSize=0;double bestDist=Double.POSITIVE_INFINITY;
  for(int i=0;i<allies.size();i++) {
   float[] seed=allies.get(i);double sx=0,sy=0,sz=0;int count=0;
   for(int j=0;j<allies.size();j++) {
    float[] other=allies.get(j);
    if(Math.hypot(other[0]-seed[0],other[1]-seed[1])<=clusterRadius){sx+=other[0];sy+=other[1];sz+=other[2];count++;}
   }
   float cx=(float)(sx/count),cy=(float)(sy/count),cz=(float)(sz/count);
   double dist=Math.hypot(cx-botX,cy-botY);
   if(count>bestSize || count==bestSize && dist<bestDist){bestSize=count;bestDist=dist;best=new float[]{cx,cy,cz};}
  }
  return best;
 }
 /** Retreat step away from the immediate threat, biased toward the nearest ally cluster when it doesn't cross the threat. */
 static float[] retreatStep(float botX,float botY,float botZ,byte heading,float enemyX,float enemyY,float[] allyCentroid,float step) {
  double awayX=botX-enemyX,awayY=botY-enemyY,awayLen=Math.hypot(awayX,awayY);
  if(awayLen<0.01){awayX=Math.cos(heading*Math.PI/60);awayY=Math.sin(heading*Math.PI/60);awayLen=1;}
  awayX/=awayLen;awayY/=awayLen;
  double dirX=awayX,dirY=awayY;
  if(allyCentroid!=null) {
   double toX=allyCentroid[0]-botX,toY=allyCentroid[1]-botY,toLen=Math.hypot(toX,toY);
   if(toLen>3.0) {
    toX/=toLen;toY/=toLen;
    if(toX*awayX+toY*awayY>=-0.25) {
     double bx=awayX*0.35+toX*0.65,by=awayY*0.35+toY*0.65,bl=Math.hypot(bx,by);
     if(bl>0.01){dirX=bx/bl;dirY=by/bl;}
    }
   }
  }
  return new float[]{botX+(float)(dirX*step),botY+(float)(dirY*step),botZ};
 }
 private static float[] computeAllyCentroid(Player bot,List<Player> party) {
  List<float[]> allies=new ArrayList<>(party.size());
  for(var p:party)if(p!=null && p!=bot && p.isSpawned() && !p.isDead() && !bot.isEnemy(p)
   && p.getWorldId()==bot.getWorldId() && p.getInstanceId()==bot.getInstanceId() && p.getRace()==bot.getRace())
   allies.add(new float[]{p.getX(),p.getY(),p.getZ()});
  return allyClusterCentroid(bot.getX(),bot.getY(),bot.getZ(),allies,25f);
 }
 private static Player closestEnemyPlayer(Player bot,List<Creature> visible,List<Player> nearby) {
  Player closest=null;double minDist=Double.POSITIVE_INFINITY;
  for(var c:visible)if(c instanceof Player p && !p.isDead() && p.isSpawned()) {
   double d=PositionUtil.getDistance(bot,p);
   if(d<minDist || d==minDist && closest!=null && p.getObjectId()<closest.getObjectId()){minDist=d;closest=p;}
  }
  if(closest!=null)return closest;
  for(var p:nearby)if(bot.isEnemy(p) && !p.isDead() && p.isSpawned()) {
   double d=PositionUtil.getDistance(bot,p);
   if(d<minDist || d==minDist && closest!=null && p.getObjectId()<closest.getObjectId()){minDist=d;closest=p;}
  }
  return closest;
 }

 Creature choose(List<Player> party,Order order,int commanded,boolean mayStart,long now) {
  Player bot=session.bot();
  if(PlayerBotRoadDuty.onDuty(bot))mayStart=false;
  if(order==Order.PASSIVE || !PlayerBotConfig.PVP_ENABLED){clear();return null;}
  boolean siege=session.autonomous() && (PlayerBotSieges.inActiveSiegeCombat(bot) || PlayerBotAhserion.inCombat(bot));
  // Ended engagements, including a kill/despawn, must rest before scanning for
  // another unprovoked fight. Explicit orders and real defence can still act.
  if(current!=null && !legal(current)){quietUntil=now+(siege?1500:15000);clear();}
  var objects=new ArrayList<Creature>();bot.getKnownList().forEachObject(o->{if(o instanceof Creature c && playerOwned(c))objects.add(c);});
  var visibleCandidates=objects.stream().filter(this::legal).filter(c->PositionUtil.isInRange(bot,c,PlayerBotConfig.PVP_CHASE_DISTANCE));
  var visible=session.autonomous()?nearest(bot,visibleCandidates,32):visibleCandidates
   .sorted(Comparator.comparingDouble(c->PositionUtil.getDistance(bot,c))).limit(32).toList();
  boolean dredgion=dredgion(bot);
  boolean bgMode=battlegroundOrArena(bot);
  boolean dredgionActive=bgMode && (session.autonomous() || order!=Order.STAY);
  var focus=dredgion && order==Order.FOLLOW
   ?PlayerBotDredgionParty.pvpFocus(bot,visible,now,session.autonomous()):null;
  var nearbyCandidates=bot.getKnownList().streamPlayers().filter(p->p.isSpawned() && !p.isDead() && bot.canSee(p)
   && p.getWorldId()==bot.getWorldId() && p.getInstanceId()==bot.getInstanceId() && PositionUtil.isInRange(bot,p,40));
  var nearby=session.autonomous()?nearest(bot,nearbyCandidates,48):nearbyCandidates
   .sorted(Comparator.comparingDouble(p->PositionUtil.getDistance(bot,p))).limit(48).toList();
  var allies=session.autonomous()?java.util.stream.Stream.concat(party.stream().filter(p->p==bot || !bot.isEnemy(p)),nearby.stream()
   .filter(p->p.getRace()==bot.getRace() && !bot.isEnemy(p))).distinct().toList():party;
  double friendly=power(bot),hostile=0;
  int enemyPlayers=0;
  Set<Integer> allyIds=new HashSet<>();
  if(!bot.isDead())allyIds.add(bot.getObjectId());
  for(var p:nearby)if(bot.isEnemy(p)){hostile+=power(p);enemyPlayers++;}
   else if(p.getRace()==bot.getRace()){friendly+=power(p);allyIds.add(p.getObjectId());}
  for(var p:party)if(p!=null && p.isSpawned() && !p.isDead()
   && p.getWorldId()==bot.getWorldId() && p.getInstanceId()==bot.getInstanceId()
   && p.getRace()==bot.getRace() && !bot.isEnemy(p) && PositionUtil.isInRange(bot,p,40))allyIds.add(p.getObjectId());
  boolean inDuel=com.aionemu.gameserver.services.DuelService.getInstance().isDueling(bot);
  boolean outnumbered=session.autonomous() && !inDuel && (dredgionOutnumbered(dredgion,allyIds.size(),enemyPlayers)
   || !dredgion && generalOutnumbered(false,allyIds.size(),enemyPlayers));
  boolean invader=session.autonomous() && (session.riftVisiting(now) || inEnemyHomeland(bot));
  boolean bg=session.autonomous() && PlayerBotConfig.PVP_BATTLEGROUNDS && PlayerBotPvpSeek.battleground(bot);
  int minInitiateHp=siege?55:dredgionActive?dredgionMinInitiateHp():70;
  int minInitiateMp=siege || dredgionActive?dredgionMinInitiateMp():30;
  int maxAttackers=siege?8:dredgionActive?dredgionMaxAttackers():PlayerBotConfig.PVP_ATTACKERS_PER_TARGET;
  int levelDiff=siege?15:dredgionActive?dredgionLevelDiff():PlayerBotConfig.PVP_LEVEL_DIFFERENCE;
  float noticeDistance=siege?Math.max(45f,PlayerBotConfig.PVP_NOTICE_DISTANCE):dredgionActive?dredgionNoticeDistance():PlayerBotConfig.PVP_NOTICE_DISTANCE;
  Creature best=null,bestRef=null,closestThreat=null;double score=Double.NEGATIVE_INFINITY,scoreRef=Double.NEGATIVE_INFINITY,closestDist=Double.POSITIVE_INFINITY;
  boolean bestAnswer=false,bestExplicit=false,bestHumanAssist=false;
  boolean refAnswer=false,refExplicit=false,refHumanAssist=false;
  for(var target:visible) {
   if(session.autonomous() && !legal(target))continue;
   if(dredgion && PlayerBotMarks.nativeCcMarked(bot,target))continue;
   if(outnumbered) {
    double d=PositionUtil.getDistance(bot,target);
    if(d<closestDist || d==closestDist && closestThreat!=null && target.getObjectId()<closestThreat.getObjectId()){closestDist=d;closestThreat=target;}
   }
   // A duel opponent is the one fight a bot has agreed to: always explicit (PvP-6).
   boolean explicit=target.getObjectId()==commanded || target instanceof Player duelist && com.aionemu.gameserver.services.DuelService.getInstance().isDueling(bot,duelist)
    || !session.autonomous() && party.stream().anyMatch(p->
    p.getTarget()==target && recent(target,p,now));
   boolean direct=threatens(target,party,now);
   boolean defence=direct || threatens(target,allies,now);
   boolean partyFocus=focus!=null && focus.target()==target;
   boolean humanAssist=partyFocus && focus.human() && (session.autonomous() || session.owner().getTarget()==target || defence || dredgionActive);
   boolean teamFocus=!outnumbered && dredgionFocusBypassesCap(dredgionActive,partyFocus,hp(bot));
   var cast=target.getCastingSkill();
   var castTemplate=cast!=null?cast.getSkillTemplate():null;
   boolean castingResurrect=castTemplate!=null && castTemplate.hasAnyEffect(EffectType.RESURRECT);
   boolean castingHeal=castTemplate!=null && castTemplate.hasAnyEffect(EffectType.HEAL,EffectType.HEALINSTANT,EffectType.CASEHEAL);
   boolean rezInterrupt=dredgion && !outnumbered && castingResurrect && hp(bot)>=25;
   if(!session.autonomous() && !PositionUtil.isInRange(session.owner(),target,order==Order.GUARD?20:45))continue;
   if(sleepHeld(target) && !explicit)continue;
   boolean continuing=target==current;
   if(outnumbered && !explicit && !humanAssist && !direct && !continuing)continue;
   // Answer attacks on self/party immediately, but nearby bystanders must still
   // judge numbers and avoid piling onto an already crowded target.
   if(!explicit && !humanAssist && !teamFocus && !rezInterrupt && !direct && !continuing && (hp(bot)<minInitiateHp || !strengthAllowed(invader,bg||siege||dredgionActive,hostile,friendly,PlayerBotConfig.PVP_STRENGTH_LIMIT)
    || nearby.stream().filter(p->!bot.isEnemy(p) && p.getTarget()==target).count()>=maxAttackers))continue;
   if(continuing && (PositionUtil.getDistance(target,originX,originY,originZ)>PlayerBotConfig.PVP_CHASE_DISTANCE
    || now-started>PlayerBotConfig.PVP_CHASE_SECONDS*1000L && !PositionUtil.isInRange(bot,target,noticeDistance))) {
    quietUntil=now+15000;clear();continuing=false;
    if(!defence || !PositionUtil.isInRange(bot,target,noticeDistance))continue;
   }
   if(!explicit && !humanAssist && !teamFocus && !rezInterrupt && !defence && !continuing) {
    if(!session.autonomous() && !dredgionActive && !PlayerBotFocus.pvp(session) || !mayStart || now<quietUntil || hp(bot)<minInitiateHp || mp(bot)<minInitiateMp
     || Math.abs(target.getLevel()-bot.getLevel())>levelDiff
     || !PositionUtil.isInRange(bot,target,noticeDistance)
     || !strengthAllowed(invader,bg||siege||dredgionActive,hostile,friendly,PlayerBotConfig.PVP_STRENGTH_LIMIT)
     // A PVP-leaning bot, rift invader, battleground or siege actor came to fight; everyone else keeps the configured share of stable bot/enemy pairs.
     || !invader && Math.floorMod(bot.getObjectId()*31L+target.getObjectId()*17L,100)>=(siege||dredgionActive?100:(PlayerBotLeanings.pvp(bot) || session.autonomous() && PlayerBotConfig.PVP_BATTLEGROUNDS && PlayerBotPvpSeek.battleground(bot)?100:PlayerBotConfig.PVP_AGGRESSION))
     || nearby.stream().filter(p->!bot.isEnemy(p) && p.getTarget()==target).count()>=maxAttackers)continue;
   }
   // New engagement needs actual sight; retained combat can approach a briefly broken sight line. An agreed duel
   // opponent is fought even from behind a wall: the reach action walks round to them (owner play test, 8 Nov).
   boolean duel=target instanceof Player duelist2 && com.aionemu.gameserver.services.DuelService.getInstance().isDueling(bot,duelist2);
   if(!continuing && !duel && !GeoService.getInstance().canSee(bot,target))continue;
   double targetHp=hp(target);
   double value=(explicit?200:0)+(defence?100:0)+(continuing?18:0)+(humanAssist?180:partyFocus?60:0)-PositionUtil.getDistance(bot,target)
    +(100-targetHp)*.2;
   Player enemyPlayer=target instanceof Player ep?ep:null;
   boolean enemyHealer=enemyPlayer!=null && roleFor(enemyPlayer.getPlayerClass())==Role.HEALER;
   boolean enemyHealerInCombat=enemyHealer && enemyPlayer.getController().isInCombat();
   double ownHealerHp=direct?threatenedHealerMinHp(target,party,bot,now):-1;
   if(dredgion) {
    value+=dredgionTargetBonus(partyFocus,castingResurrect,castingHeal,enemyHealer,
     enemyHealerInCombat,ownHealerHp>=0,ownHealerHp,targetHp);
   } else {
    boolean alliedFocus=party.stream().anyMatch(p->p!=bot && !p.isDead() && !bot.isEnemy(p) && p.getTarget()==target && PositionUtil.isInRange(bot,p,40));
    value+=teamfightTargetBonus(partyFocus || alliedFocus,castingResurrect,castingHeal,enemyHealer,
     enemyHealerInCombat,ownHealerHp>=0,ownHealerHp,targetHp);
   }
   boolean answerFlag=explicit || humanAssist || defence || dredgion && castingResurrect;
   if(hardReflectOrInvuln(target)) {
    if(value>scoreRef || value==scoreRef && bestRef!=null && target.getObjectId()<bestRef.getObjectId()) {
     scoreRef=value;bestRef=target;refExplicit=explicit;refHumanAssist=humanAssist;refAnswer=answerFlag;
    }
   } else if(value>score || value==score && best!=null && target.getObjectId()<best.getObjectId()) {
    score=value;best=target;bestExplicit=explicit;bestHumanAssist=humanAssist;bestAnswer=answerFlag;
   }
  }
  // Prefer switching off Reflect/Invulnerable (-110 penalty) only when another live non-reflecting candidate exists.
  if(bestRef!=null && (best==null || scoreRef-110>score || scoreRef-110==score && bestRef.getObjectId()<best.getObjectId())) {
   best=bestRef;score=scoreRef-110;bestExplicit=refExplicit;bestHumanAssist=refHumanAssist;bestAnswer=refAnswer;
  }
  boolean retreatingOutnumbered=false;
  if(outnumbered && !bestExplicit && !bestHumanAssist && (mayStart || best!=null)) {
   Creature threat=best!=null?best:closestThreat;
   if(threat!=null){best=threat;bestAnswer=false;retreatingOutnumbered=true;}
  }
  outnumberedRetreat=retreatingOutnumbered;
  boolean lowRetreat=session.autonomous() && !inDuel && best!=null && hp(bot)<PlayerBotConfig.PVP_RETREAT_HEALTH;
  retreatAllyCentroid=(retreatingOutnumbered || lowRetreat)?computeAllyCentroid(bot,party):null;
  if(dredgion) {
   Player sighted=best instanceof Player bp?bp:closestEnemyPlayer(bot,visible,nearby);
   if(sighted!=null)PlayerBotDredgion.recordEnemySighting(bot,sighted);
  }
  if(best!=current) {
   if(best!=null){originX=bot.getX();originY=bot.getY();originZ=bot.getZ();started=now;if(!retreatingOutnumbered)PlayerBotPvpStats.engaged(bestAnswer);}
   current=best;
  }
  return best;
 }
 private record Distance<T extends Creature>(T actor,double distance,int id){}
 private static <T extends Creature> List<T> nearest(Player bot,java.util.stream.Stream<T> candidates,int limit){
  // Moving actors must not change comparison keys part way through TimSort.
  // Companion selection retains its existing path; world decisions snapshot once.
  return candidates.map(c->new Distance<>(c,PositionUtil.getDistance(bot,c),c.getObjectId()))
   .sorted(Comparator.<Distance<T>>comparingDouble(Distance::distance).thenComparingInt(Distance::id))
   .limit(limit).map(Distance::actor).toList();
 }
 static boolean inEnemyHomeland(Player bot) {
  var land=PlayerBotTerritory.homeland(bot.getWorldId());
  return land!=com.aionemu.gameserver.model.Race.NONE && land!=bot.getRace();
 }
 static boolean strengthAllowed(boolean invader,boolean battleground,double hostile,double friendly,double limit) {
  return invader || battleground || hostile<=friendly*limit;
 }
 static double power(Player p) {
  int level=Math.max(1,p.getLevel());
  double gear=1,health=1;
  if(p.getEquipment()!=null && com.aionemu.gameserver.dataholders.DataManager.ITEM_DATA!=null) {
   double expected=PlayerBotGearBaseline.expected(p.getPlayerClass(),level);
   if(expected>0)gear=PlayerBotGearBaseline.actual(p)/expected;
  }
  if(p.getLifeStats()!=null) {
   double baseline=180.0+level*95.0;
   if(p.getLifeStats().getMaxHp()>0)health=p.getLifeStats().getMaxHp()/baseline;
  }
  return power(level,hp(p),gear,health);
 }
 static double power(int level,double hpPercent,double gearRatio,double hpRatio) {
  double gear=Math.clamp(Double.isFinite(gearRatio)?gearRatio:1,0.6,3.0);
  double health=Math.clamp(Double.isFinite(hpRatio)?hpRatio:1,0.6,3.0);
  return Math.pow(Math.max(1,level),2)*(0.65*gear+0.35*health)*(0.35+0.65*Math.clamp(hpPercent,0,100)/100);
 }
 static double hp(Creature p){return PlayerBotDefense.health(p);}
 private static double mp(Creature p){return PlayerBotDefense.mana(p);}
 boolean retreat(Creature target){return session.autonomous() && !com.aionemu.gameserver.services.DuelService.getInstance().isDueling(session.bot())
  && (hp(session.bot())<PlayerBotConfig.PVP_RETREAT_HEALTH && target.getTarget()==session.bot() || outnumberedRetreat);}
 boolean outnumberedRetreat(){return outnumberedRetreat;}
 float[] retreatPoint(Creature target,float step){
  Player bot=session.bot();
  return retreatStep(bot.getX(),bot.getY(),bot.getZ(),bot.getHeading(),target.getX(),target.getY(),retreatAllyCentroid,step);
 }
 static boolean controlUseful(PlayerBotSkills.Entry entry,Creature target) {
  return playerOwned(target) && !held(target) && entry.kind()==SkillKind.CONTROL
   && entry.template().hasAnyEffect(EffectType.STUN,EffectType.ROOT,EffectType.SNARE,EffectType.SLEEP,EffectType.FEAR,EffectType.SILENCE,EffectType.PARALYZE);
 }
 boolean active(){return current!=null;}
 void clear(){current=null;outnumberedRetreat=false;retreatAllyCentroid=null;}
}
