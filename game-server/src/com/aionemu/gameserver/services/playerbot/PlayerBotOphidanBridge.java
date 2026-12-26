package com.aionemu.gameserver.services.playerbot;

import java.util.List;
import java.util.Map;
import java.util.Set;
import com.aionemu.gameserver.configs.main.PlayerBotConfig;
import com.aionemu.gameserver.model.TaskId;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.instance.InstanceProgressionType;
import com.aionemu.gameserver.utils.PositionUtil;
import com.aionemu.gameserver.world.geo.GeoService;

/** PvP-3 Engulfed Ophidan Bridge, a hook of its own (its own switch, target line, travel step and report): non-PvP bots play Balaur kills and the power generators: capturing an enemy or Balaur generator is worth 5,000.
 * The table mirrors the map handler (data/handlers/instance/pvp); PlayerBotBattlegroundMapsCheck pins it there. */
final class PlayerBotOphidanBridge {
 static final int MAP=301210000;
 static final int BARRICADE=233856;
 static final Set<Integer> USE_OBJECTS=Set.of(701943,701944,701945);
 static final Set<Integer> NON_COMBAT_MARKERS=Set.of(701938,701973);
 private static final float BARRICADE_RANGE=18f,FLOOR_GAP=5f;
 static final PlayerBotBattlegroundPlay.Field FIELD=new PlayerBotBattlegroundPlay.Field(MAP,"Engulfed Ophidan Bridge",
  Map.ofEntries(Map.entry(233473,100),Map.entry(BARRICADE,100),Map.entry(233484,200),Map.entry(233485,200),Map.entry(233486,200),Map.entry(233481,200),Map.entry(233482,200),Map.entry(233476,200),Map.entry(233475,200),Map.entry(233479,200),Map.entry(233478,200),Map.entry(233477,300),Map.entry(233483,300),Map.entry(233487,300),Map.entry(233480,300),Map.entry(233490,500),Map.entry(702042,500),Map.entry(233491,2000),Map.entry(233492,2000),Map.entry(233493,2000),Map.entry(701945,5000),Map.entry(233494,30000),Map.entry(233495,30000)),
  Map.ofEntries(Map.entry(701943,5000),Map.entry(701944,5000),Map.entry(701945,5000)),
  0,0,true);
 static final PlayerBotBattlegroundPlay.Stats STATS=new PlayerBotBattlegroundPlay.Stats();
 static boolean enabled(){return PlayerBotConfig.PVP_ENABLED && PlayerBotConfig.PVP_BATTLEGROUNDS && PlayerBotConfig.PVP_OPHIDAN;}
 static boolean aboard(Player player){return player!=null && player.getPosition()!=null && player.isInInstance() && player.getWorldId()==MAP;}
 static boolean activeMatch(Player player) {
  if(!aboard(player))return false;
  var handler=player.getPosition().getWorldMapInstance().getInstanceHandler();
  var score=handler==null?null:handler.getInstanceScore();
  return score==null || score.getInstanceProgressionType()!=InstanceProgressionType.END_PROGRESS;
 }
 static boolean isBarricade(int npcId){return npcId==BARRICADE;}
 static boolean isUseObject(int npcId){return USE_OBJECTS.contains(npcId);}
 static boolean isNonCombatMarker(int npcId){return NON_COMBAT_MARKERS.contains(npcId);}
 static boolean mechanicEnemy(Player bot,Npc npc,List<Player> party){return enabled() && !isNonCombatMarker(npc.getNpcId()) && PlayerBotBattlegroundPlay.mechanicEnemy(FIELD,STATS,bot,npc);}
 private static Npc nearbyBarricade(Player bot) {
  Npc best=null;double nearest=BARRICADE_RANGE;
  for(var npc:bot.getPosition().getWorldMapInstance().getNpcs(BARRICADE)) {
   if(npc==null || !npc.isSpawned() || npc.isDead() || npc.getLifeStats().isAboutToDie() || !bot.isEnemy(npc))continue;
   if(Math.abs(bot.getZ()-npc.getZ())>FLOOR_GAP)continue;
   double d=PositionUtil.getDistance(bot,npc);
   if(d<=nearest && GeoService.getInstance().canSee(bot,npc)){nearest=d;best=npc;}
  }
  return best;
 }
 static boolean travel(PlayerBotSession session,PlayerBotNavigation navigation,long now) {
  Player bot=session.bot();
  if(enabled() && session.autonomous() && aboard(bot) && !bot.getController().hasScheduledTask(TaskId.ACTION_ITEM_NPC)
   && PlayerBotBattlegroundPlay.runner(PlayerBotLeanings.pvp(bot)) && PlayerBotBattlegroundPlay.started(bot)) {
   Npc barricade=nearbyBarricade(bot);
   if(barricade!=null) {
    navigation.stop();
    bot.setTarget(barricade);
    return false;
   }
  }
  return PlayerBotBattlegroundPlay.travel(FIELD,STATS,enabled(),session,navigation,now);
 }
 static String stats(){return STATS.line(enabled());}
 private PlayerBotOphidanBridge(){}
}
