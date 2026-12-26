package com.aionemu.gameserver.services.playerbot;

import java.util.List;
import java.util.Map;
import java.util.Set;
import com.aionemu.gameserver.configs.main.PlayerBotConfig;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.instance.InstanceProgressionType;

/** PvP-3 Idgel Dome, a hook of its own (its own switch, target line, travel step and report): non-PvP bots play the arena guards and Kunax when his 6,000 points win it.
 * The table mirrors the map handler (data/handlers/instance/pvp); PlayerBotBattlegroundMapsCheck pins it there. */
final class PlayerBotIdgelDome {
 static final int MAP=301310000;
 /** Immortal hazard emitters (855008, 855211, 855010), flame vent levers (802548, 802549), and 0-point 423k-HP turrets (702300, 702301). */
 static final Set<Integer> EXCLUDED_NPCS=Set.of(855008,855211,855010,802548,802549,702300,702301);
 static final PlayerBotBattlegroundPlay.Field FIELD=new PlayerBotBattlegroundPlay.Field(MAP,"Idgel Dome",
  Map.ofEntries(Map.entry(234186,120),Map.entry(234187,120),Map.entry(234189,120),Map.entry(234751,200),Map.entry(234752,200),Map.entry(234753,200),Map.entry(234754,200)),
  Map.of(),
  287249,6000,false);
 static final PlayerBotBattlegroundPlay.Stats STATS=new PlayerBotBattlegroundPlay.Stats();
 static boolean enabled(){return PlayerBotConfig.PVP_ENABLED && PlayerBotConfig.PVP_BATTLEGROUNDS && PlayerBotConfig.PVP_IDGEL;}
 static boolean excludedNpc(int npcId){return EXCLUDED_NPCS.contains(npcId);}
 static boolean inside(Player player){return player!=null && player.getPosition()!=null && player.isInInstance() && player.getWorldId()==MAP;}
 static boolean activeMatch(Player player){
  if(!inside(player))return false;
  var handler=player.getPosition().getWorldMapInstance().getInstanceHandler();
  var score=handler==null?null:handler.getInstanceScore();
  return score==null || score.getInstanceProgressionType()!=InstanceProgressionType.END_PROGRESS;
 }
 static boolean started(Player player){
  if(!inside(player))return false;
  var handler=player.getPosition().getWorldMapInstance().getInstanceHandler();
  var score=handler==null?null:handler.getInstanceScore();
  return score!=null && score.getInstanceProgressionType()!=null && score.getInstanceProgressionType().isStartProgress();
 }
 static boolean mechanicEnemy(Player bot,Npc npc,List<Player> party){return enabled() && npc!=null && !excludedNpc(npc.getNpcId()) && PlayerBotBattlegroundPlay.mechanicEnemy(FIELD,STATS,bot,npc);}
 static boolean travel(PlayerBotSession session,PlayerBotNavigation navigation,long now){return PlayerBotBattlegroundPlay.travel(FIELD,STATS,enabled(),session,navigation,now);}
 static String stats(){return STATS.line(enabled());}
 private PlayerBotIdgelDome(){}
}
