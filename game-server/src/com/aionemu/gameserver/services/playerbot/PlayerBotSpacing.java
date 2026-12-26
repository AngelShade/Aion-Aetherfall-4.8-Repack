package com.aionemu.gameserver.services.playerbot;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.utils.PositionUtil;

/** Owner-controlled ranged spacing; cooldown-gated multi-angle kiting scored against nearby hostiles. */
public final class PlayerBotSpacing {
 record Values(int account,float follow,float attack) {}
 static final class Engagement { long quiet; long lastRetreat; long now; }
 private static final long RETREAT_COOLDOWN_MS=3000L;
 private static final double[] KITE_ANGLES={0,Math.PI/6,-Math.PI/6,Math.PI/3,-Math.PI/3,Math.PI/2,-Math.PI/2};
 private static final float[] KITE_DISTANCES={7f,5f};
 private static final Map<Integer,Values> SETTINGS=new ConcurrentHashMap<>();
 private record ControlledFollow(int owner,float distance) {}
 // Invitation changes control, not ownership. Guest spacing is session-only.
 private static final Map<Integer,ControlledFollow> CONTROLLED=new ConcurrentHashMap<>();
 private static final Map<Integer,Engagement> ENGAGEMENTS=new ConcurrentHashMap<>();
 static Path path(int character){return Path.of("config","playerbots","spacing-character-"+character+".properties");}
 static void validate(float follow,float attack){
  if(!Float.isFinite(follow)||follow<2||follow>12||!Float.isFinite(attack)||attack<4||attack>25)
   throw new IllegalArgumentException("Owner spacing must be 2–12 m; attack spacing must be 4–25 m.");
 }
 static Values values(Player bot){
  int account=bot.getAccount().getId();
  var value=SETTINGS.computeIfAbsent(bot.getObjectId(),id->{
   try {
    var p=PlayerBotMetadata.load(account,id,"spacing",path(id));
    if(p.isEmpty())return new Values(account,4,20);
    if(Integer.parseInt(p.getProperty("account"))!=account||Integer.parseInt(p.getProperty("character"))!=id)throw new IllegalArgumentException("Spacing owner mismatch");
    float follow=Float.parseFloat(p.getProperty("follow")),attack=Float.parseFloat(p.getProperty("attack"));validate(follow,attack);
    return new Values(account,follow,attack);
   }catch(Exception e){throw new IllegalStateException("Cannot load companion spacing",e);}
  });
  if(value.account()!=account)throw new IllegalStateException("Spacing owner mismatch");return value;
 }
 public static void configure(PlayerBotSession session,float follow,float attack){
  session.requirePrivateCompanion();
  validate(follow,attack);
  synchronized(session){
   if(session.closing())throw new IllegalArgumentException("Companion is saving.");
   var bot=session.bot();if(bot.getAccount().getId()!=session.owner().getAccount().getId())throw new IllegalArgumentException("Spacing owner mismatch");
   values(bot);var p=new Properties();p.setProperty("account",""+bot.getAccount().getId());p.setProperty("character",""+bot.getObjectId());
   p.setProperty("follow",""+follow);p.setProperty("attack",""+attack);Path file=path(bot.getObjectId());
   try{PlayerBotMetadata.save(bot.getAccount().getId(),bot.getObjectId(),"spacing",p);
   }catch(java.io.IOException e){throw new IllegalArgumentException("Companion spacing could not be saved",e);}
   SETTINGS.put(bot.getObjectId(),new Values(bot.getAccount().getId(),follow,attack));
  }
 }
 public static Map<String,Object> snapshot(Player bot,PlayerBotRules.Role role){
  var v=values(bot);var controlled=CONTROLLED.get(bot.getObjectId());
  float follow=controlled!=null && controlled.owner()==bot.getPlayerBotOwnerId()?controlled.distance():v.follow();
  return Map.of("rangedSpacing",PlayerBotCombatPosition.ranged(bot.getPlayerClass(),role),"ownerSpacing",follow,"attackSpacing",v.attack());
 }
 public static int configureParty(Player owner,float follow){
  validate(follow,20);
  var companions=PlayerBotService.getInstance().companions(owner).stream()
   .filter(s->!s.closing()).toList();
  if(companions.isEmpty())throw new IllegalArgumentException("Recruit or invite a companion first.");
  int changed=0;
  for(var session:companions)synchronized(session){
   if(session.closing())continue;
   if(session.world())CONTROLLED.put(session.bot().getObjectId(),new ControlledFollow(owner.getObjectId(),follow));
   else configure(session,follow,values(session.bot()).attack());
   changed++;
  }
  return changed;
 }
 static float attack(Player bot,float nativeDistance){return Math.min(values(bot).attack(),nativeDistance);}
 static float nativeDistance(com.aionemu.gameserver.model.PlayerClass pc,PlayerBotRules.Role role,float weapon,List<PlayerBotSkills.Entry> skills){
  weapon=Math.max(1.5f,weapon);if(!PlayerBotCombatPosition.ranged(pc,role))return weapon;
  var bands=new HashMap<Float,Integer>();
  for(var e:skills)if(e.kind()==PlayerBotRules.SkillKind.DAMAGE&&e.range()>=8)bands.merge(e.range(),1,Integer::sum);
  float common=0;int most=0;
  for(var band:bands.entrySet())if(band.getValue()>most||band.getValue()==most&&band.getKey()>common){common=band.getKey();most=band.getValue();}
  float reach=Math.max(weapon,common);
  if(reach<8)for(var e:skills)if(e.kind()==PlayerBotRules.SkillKind.HEAL&&e.range()>=8)reach=Math.max(reach,e.range());
  return reach>=8?Math.max(6,reach-1.5f):weapon;
 }
 static PlayerBotNavigation.Point formation(Player owner,Player bot,PlayerBotNavigation.Point p){
  double dx=p.x()-owner.getX(),dy=p.y()-owner.getY(),length=Math.hypot(dx,dy);
  if(length<.01)return p;var controlled=CONTROLLED.get(bot.getObjectId());
  float radius=controlled!=null && controlled.owner()==owner.getObjectId()?controlled.distance():values(bot).follow();
  String formation=PlayerBotFormationLayout.selected(owner.getAccount().getId(),owner.getObjectId());
  if(formation.equals("box")) {
   // Keep the square shape instead of normalizing every slot onto a circle.
   radius*=(float)(length/(3.8*Math.sqrt(2)));
  } else if(formation.equals("line")) {
   int count=PlayerBotCombatPosition.formationOrder(owner).size();
   // Scale the wings together: normalizing both inner and outer line slots to
   // the same radius would stack two ranged companions on each side.
   double outer=PlayerBotFormationLayout.lineExtent(count);radius*=Math.min(1,length/outer);
  }
  return new PlayerBotNavigation.Point(owner.getX()+(float)(dx/length*radius),owner.getY()+(float)(dy/length*radius),p.z());
 }
 static void observe(Player bot,Creature target,long now){
  var state=ENGAGEMENTS.computeIfAbsent(bot.getObjectId(),id->new Engagement());
  synchronized(state){
   state.now=now;
   if(target==null){if(state.quiet==0)state.quiet=now;if(now-state.quiet>=5000)state.lastRetreat=0;}
   else state.quiet=0;
  }
 }
 static boolean canRetreat(Player bot,Creature target,float desired){
  var state=ENGAGEMENTS.computeIfAbsent(bot.getObjectId(),id->new Engagement());
  synchronized(state){
   long now=state.now>0?state.now:System.currentTimeMillis();
   boolean ready=state.lastRetreat==0 || now-state.lastRetreat>=RETREAT_COOLDOWN_MS;
   float trigger=Math.min(4.5f,Math.max(2.5f,desired*0.35f));
   return ready&&desired>=4&&PositionUtil.isInRange(bot,target,trigger,false);
  }
 }
 static boolean retreat(Player owner,Player bot,Creature target,PlayerBotNavigation navigation){
  var state=ENGAGEMENTS.computeIfAbsent(bot.getObjectId(),id->new Engagement());
  synchronized(state){
   long now=state.now>0?state.now:System.currentTimeMillis();
   if(state.lastRetreat!=0 && now-state.lastRetreat<RETREAT_COOLDOWN_MS)return false;
   state.lastRetreat=now;
   double dx=bot.getX()-target.getX(),dy=bot.getY()-target.getY(),length=Math.hypot(dx,dy);
   double baseAngle=length<.01?Math.toRadians(bot.getHeading()*3)+Math.PI:Math.atan2(dy,dx);
   var hostiles=new ArrayList<Creature>();
   if(bot.getKnownList()!=null){
    bot.getKnownList().forEachObject(obj->{
     if(hostiles.size()<24 && obj instanceof Creature c && c!=target && !c.isDead() && c.isSpawned()
      && bot.isEnemy(c) && PositionUtil.isInRange(bot,c,25,false))hostiles.add(c);
    });
   }
   float leash=values(bot).follow()+values(bot).attack();
   boolean hasGeo=bot.getPosition()!=null && bot.getWorldMapInstance()!=null;
   float bestX=Float.NaN,bestY=Float.NaN,bestZ=bot.getZ();
   double bestScore=Double.NEGATIVE_INFINITY;
   for(float dist:KITE_DISTANCES){
    for(double offset:KITE_ANGLES){
     double angle=baseAngle+offset;
     float cx=bot.getX()+(float)(Math.cos(angle)*dist),cy=bot.getY()+(float)(Math.sin(angle)*dist),cz=bot.getZ();
     if(owner!=null && owner!=bot && PositionUtil.getDistance(owner,cx,cy,cz)>leash)continue;
     if(hasGeo){
      var walked=PlayerBotWater.walk(bot,bot.getWorldId(),bot.getInstanceId(),bot.getX(),bot.getY(),bot.getZ(),cx,cy,cz);
      if(walked==null || !Float.isFinite(walked.x) || !Float.isFinite(walked.y) || !Float.isFinite(walked.z))continue;
      if(Math.hypot(walked.x-bot.getX(),walked.y-bot.getY())<2.5)continue;
      cx=walked.x;cy=walked.y;cz=walked.z;
      if(!com.aionemu.gameserver.world.geo.GeoService.getInstance().canSee(target,cx,cy,cz,com.aionemu.gameserver.geoEngine.collision.IgnoreProperties.ANY_RACE))continue;
     }
     double targetDist=Math.hypot(cx-target.getX(),cy-target.getY());
     double minOther=25.0;
     for(var other:hostiles)minOther=Math.min(minOther,Math.hypot(cx-other.getX(),cy-other.getY()));
     double score=targetDist + Math.min(14.0,minOther)*1.5 - Math.abs(offset)*1.2;
     if(minOther<7.0)score-=(7.0-minOther)*4.0;
     if(score>bestScore){bestScore=score;bestX=cx;bestY=cy;bestZ=cz;}
    }
   }
   if(!Float.isFinite(bestX) || navigation==null)return false;
   return navigation.evade(bestX,bestY,bestZ);
  }
 }
 static void close(Player bot){SETTINGS.remove(bot.getObjectId());CONTROLLED.remove(bot.getObjectId());ENGAGEMENTS.remove(bot.getObjectId());}
 private PlayerBotSpacing(){}
}
