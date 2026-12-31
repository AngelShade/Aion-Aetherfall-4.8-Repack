/* Purpose adapted from mod-playerbots 037c01418b5d01506917a3db9b44fd56ac5f965c:
 * RtiTargetValue.cpp / RtiCcValue.cpp (raid target icons for kill and crowd-control
 * targets), PullStrategy.cpp and the tank "pull" actions (tag from range, return to
 * the pull position, let the group wait for threat). GPL-2.0-or-later; upstream
 * contributors: third-party/playerbots/AUTHORS.md. Aion native party/alliance
 * brands supplement owner command marks; native hate decides who is tagged. */
package com.aionemu.gameserver.services.playerbot;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntPredicate;
import com.aionemu.gameserver.configs.main.PlayerBotConfig;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.skillengine.effect.AbnormalState;
import com.aionemu.gameserver.skillengine.effect.EffectType;
import com.aionemu.gameserver.skillengine.model.SkillTemplate;
import com.aionemu.gameserver.utils.PositionUtil;
import com.aionemu.gameserver.world.World;
import static com.aionemu.gameserver.services.playerbot.PlayerBotRules.*;

/**
 * Kill mark (WoW skull): the party's preferred target among enemies already in the fight.
 * Crowd-control mark (WoW moon): nobody damages it while other enemies remain; a
 * companion with a long native control (sleep, paralysis, fear) keeps it controlled.
 * Pull: the tank tags the selected monster, preferably from range, and brings it back to
 * the position the owner held when the pull was ordered; the rest of the party waits there.
 */
public final class PlayerBotMarks {

 static final class Pull {
  final Npc npc;final int tank;final PlayerBotNavigation.Point spot;final long started;
  volatile long taggedAt;
  Pull(Npc npc,int tank,PlayerBotNavigation.Point spot,long started){this.npc=npc;this.tank=tank;this.spot=spot;this.started=started;}
  /** Native hate on the tank (or its pet) means the monster is tagged. */
  boolean tagged(Player tank,long now) {
   if(taggedAt==0 && (npc.getAggroList().isHating(tank) || tank.getSummon()!=null && npc.getAggroList().isHating(tank.getSummon())))taggedAt=now;
   return taggedAt!=0;
  }
 }
 private static final class Marks { volatile Npc kill, cc, fear; volatile long ccFreeSince; volatile Pull pull; }
 private static final Map<Integer,Marks> MARKS=new ConcurrentHashMap<>();
 // Verified against live 4.8 NA Game.dll (0x1744d0/0x49fa20/0x4a04f0) and ui_preload.xml v5_tactics_sign1..16:
 // 0..5 = icons 1-6, 6 = Zzz (sleep), 13 = Skull (fear).
 static final int[] ATTACK_BRANDS={0,1,2,3,4,5};
 static final int SLEEP_BRAND=6;
 static final int FEAR_BRAND=13;

 static boolean isFear(SkillTemplate skill) {
  return skill!=null && skill.hasAnyEffect(EffectType.FEAR);
 }
 static boolean nativeCcMarked(Player member,Npc npc) {
  return nativeCcMarked(member,(Creature)npc);
 }
 static boolean nativeCcMarked(Player member,Creature target) {
  var team=PlayerBotConfig.NATIVE_MARKS ? member.getCurrentTeam() : null;
  return team!=null && target!=null && target.isSpawned() && !target.isDead()
   && team.getBrandTargetId(SLEEP_BRAND)==target.getObjectId();
 }
 static boolean nativeFearMarked(Player member,Creature target) {
  var team=PlayerBotConfig.NATIVE_MARKS ? member.getCurrentTeam() : null;
  return team!=null && target!=null && target.isSpawned() && !target.isDead()
   && team.getBrandTargetId(FEAR_BRAND)==target.getObjectId();
 }
 static int nativeAttackMark(Player member,IntPredicate eligible) {
  var team=PlayerBotConfig.NATIVE_MARKS ? member.getCurrentTeam() : null;
  if(team==null)return 0;
  for(int brand:ATTACK_BRANDS) {
   int id=team.getBrandTargetId(brand);
   if(id!=0 && eligible.test(id))return id;
  }
  return 0;
 }
 /** Only native long control may target the protected NPC; no damage, taunt or pet order. */
 static boolean nativeSkillAllowed(Player member,Npc npc,SkillTemplate skill) {
  return !nativeCcMarked(member,npc) || longControl(skill) && PlayerBotSkills.classify(skill)==SkillKind.CONTROL;
 }
 /** Native marks never add an enemy to combat: choose only from already admitted targets. */
 static int nativeFocus(Player member,List<Npc> enemies) {
  var team=PlayerBotConfig.NATIVE_MARKS ? member.getCurrentTeam() : null;if(team==null)return 0;
  int marked=nativeAttackMark(member,id->enemies.stream().anyMatch(n->n.getObjectId()==id && !nativeCcMarked(member,n)));
  if(marked!=0)return marked;
  var target=team.getLeaderObject().getTarget();
  return enemies.stream().anyMatch(n->n==target && !nativeCcMarked(member,n)) ? target.getObjectId() : 0;
 }

 private static boolean alive(Npc npc){return npc!=null && npc.isSpawned() && !npc.isDead();}
 static boolean longControl(SkillTemplate skill){return skill!=null && skill.hasAnyEffect(EffectType.SLEEP,EffectType.PARALYZE);}
 static boolean controlled(Npc npc) {
  return npc.getEffectController().isAbnormalSet(AbnormalState.SLEEP) || npc.getEffectController().isUnderFear()
   || npc.getEffectController().isAbnormalSet(AbnormalState.PARALYZE);
 }

 /** Owner command: kill, cc, fear or clear on the owner's selected monster. Returns the message for the owner. */
 public static String mark(Player owner,List<PlayerBotSession> companions,String kind) {
  if(!PlayerBotConfig.MARKS)throw new IllegalArgumentException("Companion target marks are disabled on this server.");
  if(kind.equals("clear")){MARKS.remove(owner.getObjectId());return "Companion target marks cleared.";}
  if(!(owner.getTarget() instanceof Npc npc) || !alive(npc) || !owner.isEnemy(npc) || PlayerBotTargetEligibility.nonCombatProp(npc))throw new IllegalArgumentException("Select a hostile monster to mark.");
  if(!PositionUtil.isInRange(owner,npc,45))throw new IllegalArgumentException("The marked monster must be within 45m of you.");
  var marks=MARKS.computeIfAbsent(owner.getObjectId(),id->new Marks());
  switch(kind) {
   case "kill" -> {if(marks.cc==npc)marks.cc=null;if(marks.fear==npc)marks.fear=null;marks.kill=npc;return "Kill mark: companions focus "+npc.getName()+" once it is in the fight.";}
   case "cc" -> {
    var controller=companions.stream().filter(s->!s.bot().isDead()).filter(s->PlayerBotSkills.read(s.bot()).stream()
     .anyMatch(e->e.kind()==SkillKind.CONTROL && longControl(e.template()))).map(s->s.bot().getName()).findFirst().orElse(null);
    if(controller==null)throw new IllegalArgumentException("None of your companions has a sleep or paralysis skill to hold a crowd-control mark. Use .bot mark fear (or the native Skull brand) for Spiritmaster fear.");
    if(marks.kill==npc)marks.kill=null;if(marks.fear==npc)marks.fear=null;marks.cc=npc;marks.ccFreeSince=0;
    return "Crowd-control mark: companions leave "+npc.getName()+" alone and "+controller+" keeps it controlled.";
   }
   case "fear" -> {
    var controller=companions.stream().filter(s->!s.bot().isDead()).filter(s->PlayerBotSkills.read(s.bot()).stream()
     .anyMatch(e->isFear(e.template()))).map(s->s.bot().getName()).findFirst().orElse(null);
    if(controller==null)throw new IllegalArgumentException("None of your companions has a fear skill to hold a fear mark.");
    if(marks.kill==npc)marks.kill=null;if(marks.cc==npc)marks.cc=null;marks.fear=npc;
    return "Fear mark: "+controller+" will keep "+npc.getName()+" feared during combat.";
   }
   default -> throw new IllegalArgumentException("Use .bot mark kill|cc|fear|clear.");
  }
 }

 /** Current kill mark object ID for this owner's companions, or 0. */
 static int kill(Player owner) {
  var marks=PlayerBotConfig.MARKS ? MARKS.get(owner.getObjectId()) : null;if(marks==null)return 0;
  var npc=marks.kill;if(npc==null)return 0;
  if(!alive(npc)){marks.kill=null;return 0;}
  return npc.getObjectId();
 }
 static boolean ccMarked(Player owner,Npc npc) {
  if(nativeCcMarked(owner,npc))return true;
  var marks=PlayerBotConfig.MARKS ? MARKS.get(owner.getObjectId()) : null;if(marks==null || marks.cc!=npc)return false;
  if(!alive(npc)){marks.cc=null;return false;}
  return true;
 }
 /** Leave a crowd-control mark alone while it is not the last enemy and its control has not failed for too long. */
 static boolean leaveAlone(Player owner,Npc npc,int enemies,long now) {
  if(nativeCcMarked(owner,npc))return true;
  if(enemies<=1 || !ccMarked(owner,npc))return false;
  var marks=MARKS.get(owner.getObjectId());if(marks==null)return false;
  if(controlled(npc) || npc.getAggroList().stream().findAny().isEmpty()){marks.ccFreeSince=0;return true;}
  if(marks.ccFreeSince==0)marks.ccFreeSince=now;
  return now-marks.ccFreeSince<PlayerBotConfig.MARKS_CC_RELEASE_MS;
 }
 static boolean fearMarked(Player owner,Creature target) {
  if(!(target instanceof Npc npc) || !alive(npc))return false;
  if(nativeFearMarked(owner,npc))return true;
  var marks=PlayerBotConfig.MARKS ? MARKS.get(owner.getObjectId()) : null;if(marks==null || marks.fear!=npc)return false;
  return true;
 }
 /** A free fear mark (Skull brand or .bot mark fear) that a fear skill should (re)apply now. */
 static boolean keepFeared(Player owner,Npc npc,SkillTemplate skill) {
  return isFear(skill) && fearMarked(owner,npc) && !npc.getEffectController().isUnderFear();
 }
 /** The free fear mark, if any, for Spiritmaster fear target selection. */
 static Npc fearTarget(Player owner) {
  var marks=PlayerBotConfig.MARKS ? MARKS.get(owner.getObjectId()) : null;
  if(marks!=null && marks.fear!=null) {
   if(alive(marks.fear)) {if(!marks.fear.getEffectController().isUnderFear())return marks.fear;}
   else marks.fear=null;
  }
  var team=PlayerBotConfig.NATIVE_MARKS ? owner.getCurrentTeam() : null;if(team==null)return null;
  var target=World.getInstance().findVisibleObject(team.getBrandTargetId(FEAR_BRAND));
  return target instanceof Npc npc && alive(npc) && !npc.getEffectController().isUnderFear()
   && npc.getWorldId()==owner.getWorldId() && npc.getInstanceId()==owner.getInstanceId() ? npc : null;
 }
 /** A free crowd-control mark that a long control skill should (re)apply now. */
 static boolean keepControlled(Player owner,Npc npc,SkillTemplate skill) {
  return longControl(skill) && ccMarked(owner,npc) && !controlled(npc);
 }
 /** The free crowd-control mark, if any, for control recipient selection. */
 static Npc controlTarget(Player owner) {
  var marks=PlayerBotConfig.MARKS ? MARKS.get(owner.getObjectId()) : null;
  if(marks!=null && marks.cc!=null) {
   if(alive(marks.cc)) {if(!controlled(marks.cc))return marks.cc;}
   else marks.cc=null;
  }
  var team=PlayerBotConfig.NATIVE_MARKS ? owner.getCurrentTeam() : null;if(team==null)return null;
  var target=World.getInstance().findVisibleObject(team.getBrandTargetId(SLEEP_BRAND));
  return target instanceof Npc npc && alive(npc) && !controlled(npc)
   && npc.getWorldId()==owner.getWorldId() && npc.getInstanceId()==owner.getInstanceId() ? npc : null;
 }

 /** Owner command: the tank companion tags the selected monster and brings it back here. */
 public static String pull(Player owner,List<PlayerBotSession> companions) {
  if(!PlayerBotConfig.TANK_PULL)throw new IllegalArgumentException("Companion pulls are disabled on this server.");
  if(!(owner.getTarget() instanceof Npc npc) || !alive(npc) || !owner.isEnemy(npc))throw new IllegalArgumentException("Select a hostile monster to pull.");
  if(nativeCcMarked(owner,npc))throw new IllegalArgumentException("Clear the native sleep mark before pulling that monster.");
  if(!PositionUtil.isInRange(owner,npc,45))throw new IllegalArgumentException("The monster to pull must be within 45m of you.");
  if(npc.getAggroList().stream().findAny().isPresent())throw new IllegalArgumentException(npc.getName()+" is already fighting; use .bot attack instead.");
  var tank=companions.stream().filter(s->!s.bot().isDead() && s.bot().getWorldId()==owner.getWorldId() && s.bot().getInstanceId()==owner.getInstanceId()
   && PlayerBotService.getInstance().combatRole(s.bot())==Role.TANK).min(Comparator.comparingDouble(s->PositionUtil.getDistance(s.bot(),npc))).orElse(null);
  if(tank==null)throw new IllegalArgumentException("No tank companion here. Set one with .bot role <name> tank.");
  tank.pullSelectedTarget(npc);
  MARKS.computeIfAbsent(owner.getObjectId(),id->new Marks()).pull=new Pull(npc,tank.bot().getObjectId(),
   new PlayerBotNavigation.Point(owner.getX(),owner.getY(),owner.getZ()),System.currentTimeMillis());
  return tank.bot().getName()+" is pulling "+npc.getName()+" back to you; the others wait here.";
 }
 /** The live pull for this owner, ended when it expires or the monster is gone. */
 static Pull pull(Player owner,long now) {
  var marks=MARKS.get(owner.getObjectId());if(marks==null)return null;
  var pull=marks.pull;if(pull==null)return null;
  if(!PlayerBotConfig.TANK_PULL){marks.pull=null;return null;}
  if(!alive(pull.npc) || nativeCcMarked(owner,pull.npc) || pull.taggedAt==0 && now-pull.started>PlayerBotConfig.TANK_PULL_REACH_MS || pull.taggedAt!=0 && now-pull.taggedAt>PlayerBotConfig.TANK_PULL_RETURN_MS){marks.pull=null;return null;}
  return pull;
 }
 static void endPull(Player owner,Pull pull){var marks=MARKS.get(owner.getObjectId());if(marks!=null && marks.pull==pull)marks.pull=null;}
 static void close(Player owner){MARKS.remove(owner.getObjectId());}
 private PlayerBotMarks(){}
}
