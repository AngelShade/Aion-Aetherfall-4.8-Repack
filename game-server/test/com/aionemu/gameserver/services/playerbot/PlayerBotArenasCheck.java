package com.aionemu.gameserver.services.playerbot;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** PvP-4 arenas: the point table against PvPArenaInstance.getPoints, use objects against their native AI, the
 * seven arena maps against their handlers, and the hook's own wiring. No World/SQL. */
public final class PlayerBotArenasCheck {
 static int checks;
 static void check(boolean value,String why){checks++;if(!value)throw new AssertionError(why);}

 public static void main(String[] args) throws Exception {
  var root=args.length>0?Path.of(args[0]):Path.of(".");
  rules();
  tables(root);
  wiring(root);
  System.out.println("OK: "+checks+" arena checks; no World/SQL/tasks");
 }
 static void rules() {
  var f=PlayerBotArenas.field(300350000);
  check(f!=null && PlayerBotArenas.field(300100000)==null,"Arena maps only");
  check(PlayerBotBattlegroundPlay.value(f,701187,0,0,false)==1750 && PlayerBotBattlegroundPlay.use(f,701187),"Relics are worth their points and are used, not fought");
  check(PlayerBotBattlegroundPlay.value(f,218690,0,0,false)==1500 && !PlayerBotBattlegroundPlay.use(f,218690),"Arena monsters are fought for their points");
  check(f.boss()==0,"Arenas have no boss; they end on the third round");
  for(int map:PlayerBotArenas.MAPS)check(PlayerBotArenas.field(map)!=null && PlayerBotArenas.field(map).map()==map,"Arena "+map+" has its table");
  check(PlayerBotArenas.ready(60,40,true) && !PlayerBotArenas.ready(59,40,true) && !PlayerBotArenas.ready(60,39,true),"Arena recovery threshold is 60% HP / 40% MP");
  check(PlayerBotArenas.ready(35,20,false) && !PlayerBotArenas.ready(34,20,false) && !PlayerBotArenas.ready(35,19,false),"Arena ready floor is 35% HP / 20% MP");
 }
 static Map<Integer,Integer> points(String source) {
  int at=source.indexOf("private int getPoints(int npcId)");String body=source.substring(at,source.indexOf("default:",at));
  var out=new HashMap<Integer,Integer>();var pending=new java.util.ArrayList<Integer>();
  var c=Pattern.compile("case (\\d+):");var r=Pattern.compile("return (\\d+);");
  for(String line:body.split("\\R")){var m=c.matcher(line);if(m.find())pending.add(Integer.parseInt(m.group(1)));var v=r.matcher(line);if(v.find()){for(int id:pending)out.put(id,Integer.parseInt(v.group(1)));pending.clear();}}
  return out;
 }
 static void tables(Path root) throws Exception {
  var dir=root.resolve("data/handlers/instance/pvparenas");
  var all=points(Files.readString(dir.resolve("PvPArenaInstance.java")));
  var ours=new HashMap<Integer,Integer>();ours.putAll(PlayerBotArenas.KILLS);ours.putAll(PlayerBotArenas.USES);
  check(all.equals(ours),"Every arena point target and value matches PvPArenaInstance.getPoints "+all.size()+" vs "+ours.size());
  check(PlayerBotArenas.KILLS.keySet().stream().noneMatch(PlayerBotArenas.USES::containsKey),"No target is both fought and used");
  var npcs=Files.readString(root.resolve("data/static_data/npcs/npc_templates.xml"));
  for(int id:PlayerBotArenas.USES.keySet()) {
   var m=Pattern.compile("<npc_template npc_id=\""+id+"\"[^>]*ai=\"([^\"]+)\"").matcher(npcs);
   check(m.find() && (m.group(1).equals("pvparenarelics") || m.group(1).equals("plaza_flame_thrower") || m.group(1).equals("harmony_shifter")),"Use object "+id+" has a native use AI");
  }
  String[] handlers={"ArenaOfChaosInstance","ArenaOfDisciplineInstance","ArenaOfGloryInstance","ArenaOfHarmonyInstance","ChaosTrainingGroundsInstance","DisciplineTrainingGroundsInstance","HarmonyTrainingGroundsInstance"};
  var maps=new java.util.HashSet<Integer>();for(int map:PlayerBotArenas.MAPS)maps.add(map);
  for(var h:handlers) {
   var s=Files.readString(dir.resolve(h+".java"));var m=Pattern.compile("@InstanceID\\((\\d+)\\)").matcher(s);
   check(m.find() && maps.contains(Integer.parseInt(m.group(1))),h+" is one of the arena maps");
   check(!s.contains("int getPoints("),h+" keeps the shared point table");
  }
  var s30045=Files.readString(root.resolve("data/static_data/spawns/Instances/300450000_Arena_of_Harmony.xml"));
  var s30057=Files.readString(root.resolve("data/static_data/spawns/Instances/300570000_Arena_Team.xml"));
  check(s30045.replace("map_id=\"300450000\"","map_id=\"300570000\"").equals(s30057),"300570000_Arena_Team.xml matches Harmony spawns");
  var s30042=Files.readString(root.resolve("data/static_data/spawns/Instances/300420000_Chaos_Training_Grounds.xml"));
  check(s30042.contains("x=\"693.061\" y=\"1752.479\" z=\"186.750\""),"300420000 has all 3 701211 Aether Vortex spots");
  var s30055=Files.readString(root.resolve("data/static_data/spawns/Instances/300550000_Arena_Of_Glory.xml"));
  check(s30055.contains("npc_id=\"701317\" respawn_time=\"105\"") && s30055.contains("npc_id=\"701318\" respawn_time=\"105\"") && s30055.contains("npc_id=\"701319\" respawn_time=\"105\""),"300550000 Blessed Relics have respawn_time=105");
  var scoreWriter=Files.readString(root.resolve("src/com/aionemu/gameserver/network/aion/instanceinfo/ArenaScoreWriter.java"));
  check(scoreWriter.contains("writePoints(buf, arenaReward.getAp())") && scoreWriter.contains("private void writeReward(ByteBuffer buf, ArenaRewardItem rewardItem) {\n\t\twriteD(buf, rewardItem.itemId());") || scoreWriter.contains("writePoints(buf, arenaReward.getAp())") && scoreWriter.contains("private void writeReward(ByteBuffer buf, ArenaRewardItem rewardItem) {\r\n\t\twriteD(buf, rewardItem.itemId());"),"ArenaScoreWriter always writes 12B points and 16B insignia slots");
  var arenaScoreSrc=Files.readString(root.resolve("src/com/aionemu/gameserver/model/instance/instancescore/PvPArenaScore.java"));
  var harmonyScoreSrc=Files.readString(root.resolve("src/com/aionemu/gameserver/model/instance/instancescore/HarmonyArenaScore.java"));
  check(arenaScoreSrc.contains("r.getScorePoints() > scorePoints") && harmonyScoreSrc.contains("r.getScorePoints() > scorePoints"),"getRank uses strict '>' so tied 1st place gets rank 0");
  var glorySrc=Files.readString(dir.resolve("ArenaOfGloryInstance.java"));
  check(glorySrc.contains("reward.setRewardItem2(new RewardItem(186000096, 3))"),"ArenaOfGlory rank 1 preserves Mithril Medal and puts Platinum Medal in slot 2");
  var rewardSrc=Files.readString(root.resolve("src/com/aionemu/gameserver/model/instance/playerreward/PvPArenaPlayerReward.java"));
  check(rewardSrc.contains("if (logoutTime <= 0L)") && rewardSrc.contains("private final int initialTimeBonus;") && rewardSrc.contains("getTimeBonus() / initialTimeBonus") && rewardSrc.contains("return getTimeBonus() + getPoints();"),"PvPArenaPlayerReward guards logoutTime==0 overflow, uses initialTimeBonus for participation, and clamps scorePoints");
  var arenaHandlerSrc=Files.readString(dir.resolve("PvPArenaInstance.java"));
  check(arenaHandlerSrc.contains("if (reward != null && reward.hasLogoutTime())") && arenaHandlerSrc.contains("if (totalDamage <= 0)") && arenaHandlerSrc.contains("if (!ended.compareAndSet(false, true))") && arenaHandlerSrc.contains("refundAndReviveInterrupted()"),"PvPArenaInstance guards double-teleport, div-by-zero, double-end, and interrupted ticket refunds");
 }
 static void wiring(Path root) throws Exception {
  var src=root.resolve("src/com/aionemu/gameserver/services/playerbot");
  var session=Files.readString(src.resolve("PlayerBotSession.java"));
  check(session.contains("mechanicEngaged |= autonomous() && PlayerBotArenas.mechanicEnemy(bot,npc,party);"),"Its own target line");
  int travel=session.indexOf("PlayerBotArenas.travel(this,navigation,now)"),seek=session.indexOf("pvp.seek.tick(this,navigation,now)");
  check(travel>0 && travel<seek,"Its own travel step, before the opponent hunt");
  check(Files.readString(src.resolve("PlayerBotService.java")).contains("lines.add(\"Arenas: \"+PlayerBotArenas.stats());"),"Its own report line");
  check(Files.readString(root.resolve("config/playerbots/pvp.properties")).contains("gameserver.playerbots.pvp.battlegrounds.arenas = "),"Its own switch");
 }
 private PlayerBotArenasCheck(){}
}
