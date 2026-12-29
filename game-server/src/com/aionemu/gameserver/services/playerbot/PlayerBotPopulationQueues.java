package com.aionemu.gameserver.services.playerbot;

import java.util.List;
import com.aionemu.gameserver.model.PlayerClass;

/** Bounded native queue recruitment; admission and rebuild protection stay with the actor's owners. */
final class PlayerBotPopulationQueues {
 enum QueueRole { HEALER, TANK, SUPPORT, DPS }
 record RoleCounts(int healers,int tanks,int supports,int dps) {
  static final RoleCounts EMPTY=new RoleCounts(0,0,0,0);
  RoleCounts add(QueueRole role) {
   if(role==null)return this;
   return switch(role) {
    case HEALER -> new RoleCounts(healers+1,tanks,supports,dps);
    case TANK -> new RoleCounts(healers,tanks+1,supports,dps);
    case SUPPORT -> new RoleCounts(healers,tanks,supports+1,dps);
    case DPS -> new RoleCounts(healers,tanks,supports,dps+1);
   };
  }
 }
 record Candidate(int character,boolean elyos,int level,boolean ready,boolean rebuildable,QueueRole role,int preference,int qualityRank) {
  Candidate(int character,boolean elyos,int level,boolean ready,boolean rebuildable) {
   this(character,elyos,level,ready,rebuildable,null,0,0);
  }
  Candidate(int character,boolean elyos,int level,boolean ready,boolean rebuildable,QueueRole role,int preference) {
   this(character,elyos,level,ready,rebuildable,role,preference,0);
  }
 }
 /** A zero level means join unchanged; otherwise use the normal durable factory transition. */
 record Admission(int character,int level) {}

 /** Rank higher permanent growth rarity first (EXCELLENT=5 .. POOR=1, unknown/null=0) without mutating any actor. */
 static int qualityRank(PlayerBotGrowth.GearRarity rarity) {
  if(rarity==null)return 0;
  return switch(rarity) {
   case POOR -> 1;
   case ORDINARY -> 2;
   case GOOD -> 3;
   case GREAT -> 4;
   case EXCELLENT -> 5;
  };
 }

 static QueueRole roleOf(PlayerClass playerClass) {
  if(playerClass==null)return QueueRole.DPS;
  return switch(playerClass) {
   case CLERIC,PRIEST -> QueueRole.HEALER;
   case TEMPLAR,GLADIATOR -> QueueRole.TANK;
   case CHANTER,BARD,ARTIST -> QueueRole.SUPPORT;
   default -> QueueRole.DPS;
  };
 }
 static int rolePreference(PlayerClass playerClass) {
  if(playerClass==null)return 0;
  return switch(playerClass) {
   case CLERIC,TEMPLAR,CHANTER,BARD -> 0;
   case PRIEST,GLADIATOR,ARTIST -> 1;
   default -> 0;
  };
 }
 static int roleTier(QueueRole role,RoleCounts counts) {
  if(role==null || counts==null)return 0;
  int tier=0;
  if(counts.healers()==0){if(role==QueueRole.HEALER)return tier;tier++;}
  if(counts.tanks()==0){if(role==QueueRole.TANK)return tier;tier++;}
  if(counts.supports()==0){if(role==QueueRole.SUPPORT)return tier;tier++;}
  if(counts.dps()<3){if(role==QueueRole.DPS)return tier;}
  return 4;
 }

 static Admission plan(List<Candidate> candidates,int minimum,int maximum,int elyosNeeded,int asmodiansNeeded) {
  return plan(candidates,minimum,maximum,elyosNeeded,asmodiansNeeded,false,RoleCounts.EMPTY,RoleCounts.EMPTY);
 }
 static Admission plan(List<Candidate> candidates,int minimum,int maximum,int elyosNeeded,int asmodiansNeeded,
                       boolean roleBalanced,RoleCounts elyosRoles,RoleCounts asmodianRoles) {
  if(minimum<1 || maximum>65 || minimum>maximum)return null;
  Candidate readyPick=null;int readyTier=Integer.MAX_VALUE,readyPref=Integer.MAX_VALUE,readyQuality=Integer.MIN_VALUE;
  for(var candidate:candidates)if(candidate.ready() && needed(candidate,elyosNeeded,asmodiansNeeded)
   && candidate.level()>=minimum && candidate.level()<=maximum) {
   if(!roleBalanced)return new Admission(candidate.character(),0);
   int tier=roleTier(candidate.role(),candidate.elyos()?elyosRoles:asmodianRoles);
   int pref=candidate.preference();
   int quality=candidate.qualityRank();
   if(tier<readyTier || tier==readyTier && (pref<readyPref || pref==readyPref && quality>readyQuality)) {
    readyPick=candidate;readyTier=tier;readyPref=pref;readyQuality=quality;
   }
  }
  if(readyPick!=null)return new Admission(readyPick.character(),0);
  Candidate selected=null;int target=0,distance=Integer.MAX_VALUE,bestTier=Integer.MAX_VALUE,bestPref=Integer.MAX_VALUE,bestQuality=Integer.MIN_VALUE;
  for(var candidate:candidates)if(candidate.rebuildable() && needed(candidate,elyosNeeded,asmodiansNeeded)) {
   int level=Math.clamp(candidate.level(),minimum,maximum),delta=Math.abs(candidate.level()-level);
   if(delta<=0)continue;
   int tier=roleBalanced ? roleTier(candidate.role(),candidate.elyos()?elyosRoles:asmodianRoles) : 0;
   int pref=roleBalanced ? candidate.preference() : 0;
   int quality=roleBalanced ? candidate.qualityRank() : 0;
   if(tier<bestTier || tier==bestTier && (pref<bestPref || pref==bestPref && (quality>bestQuality || quality==bestQuality && delta<distance))) {
    selected=candidate;target=level;distance=delta;bestTier=tier;bestPref=pref;bestQuality=quality;
   }
  }
  return selected==null?null:new Admission(selected.character(),target);
 }
 private static boolean needed(Candidate candidate,int elyos,int asmodians){return (candidate.elyos()?elyos:asmodians)>0;}
 private PlayerBotPopulationQueues() {}
}
