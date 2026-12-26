package com.aionemu.gameserver.services.playerbot;

import java.util.*;
import com.aionemu.gameserver.model.Race;

/** Reproduces lobby placement, local hunting suppression and finite reserve boundaries without World/DB/IDs. */
public final class PlayerBotFieldActivityCheck {
 private static int checks;
 private static void check(boolean value,String why){checks++;if(!value)throw new AssertionError(why);}
 public static void main(String[] args) {
  var lobby=new PlayerBotWorldPlacement.Location(Race.ASMODIANS,120080000,547,341,93,10,65,true,true);
  var service=new PlayerBotWorldPlacement.Location(Race.ASMODIANS,220080000,100,100,20,55,65,false,true);
  var field=new PlayerBotWorldPlacement.Location(Race.ASMODIANS,220080000,500,500,20,55,65,false,false);
  var catalog=List.of(lobby,service,field);
  var selected=PlayerBotWorldPlacement.select(catalog,Race.ASMODIANS,65,Set.of(),Set.of(),false,0,new Random(1));
  check(selected.equals(List.of(field)),"Field request must select actual monster camps instead of service hubs");
  check(PlayerBotWorldPlacement.select(List.of(lobby),Race.ASMODIANS,65,Set.of(),Set.of(),false,0,new Random(1)).isEmpty(),"Arena lobby alone cannot be advertised as field recovery");
  check(PlayerBotWorldPlacement.select(catalog,Race.ASMODIANS,65,Set.of(),Set.of(),false,100,new Random(1)).equals(List.of(lobby)),"Explicit city placement remains available");
  for(var race:List.of(Race.ELYOS,Race.ASMODIANS))for(int level=1;level<=65;level++) {
   int low=Math.max(1,level-10),high=level+4;
   check(PlayerBotWorldActivities.levelSuitable(level,low),"Native XP-bearing lower target retained "+level);
   check(PlayerBotWorldActivities.levelSuitable(level,high),"Pinned normal target upper bound retained "+level);
   check(!PlayerBotWorldActivities.levelSuitable(level,level+5),"Solo +5 target refused "+level);
   check(!PlayerBotWorldActivities.levelSuitable(level,Math.max(0,level-11)),"No-XP/nonpositive target refused "+level);
  }
  var grind=new PlayerBotWorldActivities.Goal(0,PlayerBotQuestRoutes.Kind.HUNT,new PlayerBotWorldTravel.Place(220080000,201001,500,500,20),10);
  var quest=new PlayerBotWorldActivities.Goal(31,PlayerBotQuestRoutes.Kind.HUNT,grind.place(),10);
  check(PlayerBotHunting.opportunistic(grind,201002),"Traveling grinder can attack another eligible nearby monster");
  check(!PlayerBotHunting.opportunistic(quest,201002),"Unrelated target does not displace an active quest objective");
  check(PlayerBotHunting.opportunistic(quest,201001),"Required quest monster remains eligible");
  check(!PlayerBotWorldActivities.stranded(61001,1,false,true,false),"Legitimate service-area waiting is not a failed field route");
  check(PlayerBotWorldActivities.stranded(61001,1,false,true,true),"A genuinely failed route in town remains recoverable");
  check(PlayerBotWorldActivities.stranded(61001,1,false,false,false),"No eligible field activity retains guarded relocation");
  check(!PlayerBotWorldActivities.stranded(61001,1,true,true,true),"Live destination keeps route custody during town recovery");
  check(!PlayerBotWorldActivities.stranded(60000,1,false,true,true),"Native failure does not bypass one-minute recovery threshold");
  check(!PlayerBotWorldActivities.stranded(61001,0,false,true,true),"An absent failure episode cannot manufacture stranding");
  check(PlayerBotWorldActivities.rpgPause(1000,11000),"An admitted NPC arrival owns a finite ten-second visit");
  check(!PlayerBotWorldActivities.rpgPause(11000,11000),"Visit expires exactly at its deadline");
  check(!PlayerBotWorldActivities.rpgPause(1000,0),"No arrival deadline awards a stay before native arrival");
  // Service visitors stand on their own spots around the NPC (15 Nov: crowds on the Sanctum teleport statue).
  check(PlayerBotWorldActivities.rpgAngle(0)==0 && PlayerBotWorldActivities.rpgAngle(7)==Math.PI,"Visitors fill the NPC's front first and its back last");
  check(PlayerBotWorldActivities.rpgAngle(1)>0 && PlayerBotWorldActivities.rpgAngle(1)==-PlayerBotWorldActivities.rpgAngle(2),"Spots alternate left and right of the front");
  var angles=new HashSet<Long>();for(int slot=0;slot<PlayerBotWorldActivities.RPG_SLOTS;slot++)angles.add(Math.round(Math.toDegrees(PlayerBotWorldActivities.rpgAngle(slot))+360)%360);
  check(angles.size()==PlayerBotWorldActivities.RPG_SLOTS,"Every ring spot has its own direction");
  boolean inReach=true;for(float reach=2.2f;reach<=10;reach+=.1f){float ring=PlayerBotWorldActivities.rpgRing(reach);inReach&=ring>=1.5f && ring<=4 && Math.sqrt(ring*ring+1)<reach-.1;}
  check(inReach,"A spot up to 1 m above or below the NPC stays inside native talk range");
  var taken=List.of(new float[]{100,100,20});
  check(!PlayerBotWorldActivities.rpgClear(101,100,20,taken),"A spot 1 m from a standing visitor is taken");
  check(PlayerBotWorldActivities.rpgClear(102,100,20,taken) && PlayerBotWorldActivities.rpgClear(101,100,24,taken),"Spots 2 m away, or on another floor, stay free");
  var statue=new PlayerBotWorldTravel.Place(110010000,804574,1390,1512,573);
  var twin=new PlayerBotWorldTravel.Place(110010000,804574,1400,1512,573);
  var claims=List.of(new PlayerBotWorldActivities.RpgClaim(statue,new PlayerBotWorldTravel.Place(110010000,804574,1393,1512,573)),
   new PlayerBotWorldActivities.RpgClaim(statue,new PlayerBotWorldTravel.Place(110010000,804574,1387,1512,573)),
   new PlayerBotWorldActivities.RpgClaim(twin,new PlayerBotWorldTravel.Place(110010000,804574,1403,1512,573)));
  check(PlayerBotWorldActivities.rpgVisitors(claims,statue)==2 && PlayerBotWorldActivities.rpgVisitors(claims,twin)==1,"Visitors are counted per NPC spawn");
  check(PlayerBotWorldActivities.rpgKey(statue).equals(PlayerBotWorldActivities.rpgKey(new PlayerBotWorldTravel.Place(110010000,804574,1390.3f,1511.8f,573)))
   && !PlayerBotWorldActivities.rpgKey(statue).equals(PlayerBotWorldActivities.rpgKey(twin)),"The revisit rest covers the NPC, not one spot beside it");
  int capacity=PlayerBotPopulationRotation.poolCapacity(2500,2500,true,2,23);
  check(capacity==5014,"5000 reserve rounds once to 23-character account capacity");
  for(int registered:List.of(0,2358,2500,capacity-1,capacity,capacity+1,capacity+23)) {
   var plan=PlayerBotPopulationRotation.plan(2500,2500,true,2,23,2358,registered,2358,2358,120);
   check(plan.admissionSlots()==0 && plan.provisionSlots()==(registered<capacity?1:0),"Finite saved reserve never grows the full active target: "+registered);
  }
  // Natural town roaming dwell variation and faster unseen town rotation.
  var delays=new HashSet<Integer>();
  for(long seed=1;seed<=40;seed++){int d=PlayerBotWorldActivities.rpgPauseDelay(10000,seed*7919L);check(d>=5000 && d<=16000,"Varied RPG pause stays within 50%..160% of base");delays.add(d);}
  check(delays.size()>5,"RPG dwell times vary across visits instead of locking every bot to 10 s");
  long townDue=PlayerBotPopulationPolicy.nextPlacementDeadline(1000L,new Random(1),true,true,900,1800,3600,18000);
  check(townDue>=901000L && townDue<=1801000L,"Idle town bot uses shorter town rotation window");
  long fieldDue=PlayerBotPopulationPolicy.nextPlacementDeadline(1000L,new Random(1),false,true,900,1800,3600,18000);
  check(fieldDue>=3601000L && fieldDue<=18001000L,"Field bot retains normal world relocation window");
  long disabledDue=PlayerBotPopulationPolicy.nextPlacementDeadline(1000L,new Random(1),true,false,900,1800,3600,18000);
  check(disabledDue>=3601000L && disabledDue<=18001000L,"Disabling town rotation restores normal window in towns");
  var here=new PlayerBotWorldPlacement.Location(Race.ELYOS,110010000,1536,1511,573,10,65,true,true);
  var otherDistrict=new PlayerBotWorldPlacement.Location(Race.ELYOS,110010000,1857,1557,590,10,65,true,true);
  check(PlayerBotWorldPlacement.orderAwayFrom(List.of(here,otherDistrict),110010000,1536,1511,573,120f).getFirst().equals(otherDistrict),"Town rotation prefers another district/settlement over the same spot");
  check(PlayerBotWorldPlacement.orderAwayFrom(List.of(here),110010000,1536,1511,573,120f).equals(List.of(here)),"Single-destination fallback stays intact");
  System.out.println("OK: "+checks+" field activity/native XP/local hunt/finite reserve checks; no World/DB/IDs");
 }
}
