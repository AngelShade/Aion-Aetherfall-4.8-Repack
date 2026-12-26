package com.aionemu.gameserver.services.playerbot;

import java.util.List;
import java.util.Map;
import com.aionemu.gameserver.configs.main.PlayerBotConfig;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;

/** PvP-3 Iron Wall Warfront, a hook of its own (its own switch, target line, travel step and report): non-PvP bots play
 * breakable gates, Balaur base officers, supplies, artillery, and garrison defenders, and Pashid when his 30,000 points win it.
 * The table mirrors the map handler (data/handlers/instance/pvp/IronWallWarfrontInstance.java); PlayerBotBattlegroundMapsCheck pins it there. */
final class PlayerBotIronWall {
 static final PlayerBotBattlegroundPlay.Field FIELD=new PlayerBotBattlegroundPlay.Field(301220000,"Iron Wall Warfront",
  Map.ofEntries(
   Map.entry(233565,1500),Map.entry(233566,1500),Map.entry(233567,1500),Map.entry(233568,1500),Map.entry(233569,1500),
   Map.entry(233550,1000),Map.entry(233551,1000),Map.entry(233552,1000),Map.entry(233553,1000),Map.entry(233554,1000),
   Map.entry(233555,1000),Map.entry(233556,1000),Map.entry(233557,1000),Map.entry(233558,1000),Map.entry(233559,1000),
   Map.entry(233563,500),
   Map.entry(233742,400),Map.entry(233743,400),Map.entry(233744,400),Map.entry(233745,400),
   Map.entry(233746,400),Map.entry(233747,400),Map.entry(233748,400),Map.entry(233749,400),
   Map.entry(233537,250),
   Map.entry(233547,200),Map.entry(233548,200),
   Map.entry(233560,150),
   Map.entry(233543,120),
   Map.entry(233541,80),Map.entry(233549,80)),
  Map.of(),
  233544,30000,false);
 static final PlayerBotBattlegroundPlay.Stats STATS=new PlayerBotBattlegroundPlay.Stats();
 static boolean enabled(){return PlayerBotConfig.PVP_ENABLED && PlayerBotConfig.PVP_BATTLEGROUNDS && PlayerBotConfig.PVP_IRON_WALL;}
 static boolean mechanicEnemy(Player bot,Npc npc,List<Player> party){return enabled() && PlayerBotBattlegroundPlay.mechanicEnemy(FIELD,STATS,bot,npc);}
 static boolean travel(PlayerBotSession session,PlayerBotNavigation navigation,long now){return PlayerBotBattlegroundPlay.travel(FIELD,STATS,enabled(),session,navigation,now);}
 static String stats(){return STATS.line(enabled());}
 private PlayerBotIronWall(){}
}
