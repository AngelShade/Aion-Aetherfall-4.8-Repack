package com.aionemu.gameserver.services.playerbot;

import com.aionemu.gameserver.model.PlayerClass;
import com.aionemu.gameserver.model.gameobjects.player.Player;

/** Request-local creation choice; existing command/API callers retain level-matched generation. */
public final class PlayerBotGenerationOptions {
 private static final ThreadLocal<Integer> LEVEL = new ThreadLocal<>();
 private PlayerBotGenerationOptions() {}

 public static int level(int ownerLevel) { return LEVEL.get() == null ? ownerLevel : LEVEL.get(); }

 public static void initialize(Player player) {
  if(player.getAbyssRank()==null)player.setAbyssRank(new com.aionemu.gameserver.model.gameobjects.player.AbyssRank(0,0,0,1,0,0,0,1,0,0,System.currentTimeMillis(),0,0,0,0));
  if(player.getEffectController()!=null){player.getLifeStats().synchronizeWithMaxStats();return;}
  var common = player.getCommonData();
  player.setPosition(com.aionemu.gameserver.world.World.getInstance().createPosition(common.getMapId(), common.getX(), common.getY(), common.getZ(), common.getHeading(), 0));
  player.setKnownlist(new com.aionemu.gameserver.world.knownlist.KnownList(player));
  player.setEffectController(new com.aionemu.gameserver.controllers.effect.PlayerEffectController(player));
  player.setFlyController(new com.aionemu.gameserver.controllers.FlyController(player));
  com.aionemu.gameserver.model.stats.calc.functions.PlayerStatFunctions.addPredefinedStatFunctions(player);
  player.getEquipment().onLoadApplyEquipmentStats();
  for (var entry : player.getSkillList().getAllSkills()) {
   var template = com.aionemu.gameserver.dataholders.DataManager.SKILL_DATA.getSkillTemplate(entry.getSkillId());
   if (template != null && template.isPassive()) com.aionemu.gameserver.skillengine.SkillEngine.getInstance().applyEffectDirectly(template, entry.getSkillLevel(), player, player);
  }
  player.getLifeStats().synchronizeWithMaxStats();
 }

 public static int choose(String option, int ownerLevel) {
  return switch (option) { case "matched" -> ownerLevel; case "level1" -> 1; default -> throw new IllegalArgumentException("Choose your current level or level 1."); };
 }

 public static void generate(Player owner, String name, PlayerClass playerClass, String option) {
  if (LEVEL.get() != null) throw new IllegalStateException("Nested companion creation");
  LEVEL.set(choose(option, owner.getLevel()));
  try { PlayerBotService.getInstance().generate(owner, name, playerClass); }
  finally { LEVEL.remove(); }
 }

 static com.aionemu.gameserver.utils.stats.AbyssRankEnum maxConfiguredRank() {
  try {
   String raw = com.aionemu.gameserver.configs.main.PlayerBotConfig.PVP_LEVEL_RANKS_MAX;
   var parsed = com.aionemu.gameserver.utils.stats.AbyssRankEnum.valueOf(raw == null ? "SUPREME_COMMANDER" : raw.trim().toUpperCase(java.util.Locale.ROOT));
   return parsed.getId() >= com.aionemu.gameserver.utils.stats.AbyssRankEnum.GRADE1_SOLDIER.getId()
    ? parsed : com.aionemu.gameserver.utils.stats.AbyssRankEnum.GRADE1_SOLDIER;
  } catch (IllegalArgumentException ignored) {
   return com.aionemu.gameserver.utils.stats.AbyssRankEnum.SUPREME_COMMANDER;
  }
 }

 /** Deterministic level-banded Abyss rank pyramid matching the human Soldier/Officer/General ladder. */
 static com.aionemu.gameserver.utils.stats.AbyssRankEnum rolledRank(int objectId, int level, com.aionemu.gameserver.utils.stats.AbyssRankEnum maxRank) {
  long h = objectId * 0x9E3779B97F4A7C15L;
  h ^= h >>> 30;
  h *= 0xBF58476D1CE4E5B9L;
  h ^= h >>> 27;
  int roll = (int) Math.floorMod(h, 1000);
  int rankId;
  if (level < 25) {
   rankId = roll < 750 ? 1 : 2;
  } else if (level < 35) {
   rankId = roll < 380 ? 1 : roll < 650 ? 2 : roll < 850 ? 3 : 4;
  } else if (level < 45) {
   rankId = roll < 320 ? 2 : roll < 570 ? 3 : roll < 770 ? 4 : roll < 910 ? 5 : 6;
  } else if (level < 55) {
   rankId = roll < 260 ? 3 : roll < 490 ? 4 : roll < 690 ? 5 : roll < 840 ? 6 : roll < 940 ? 7 : 8;
  } else if (roll < 200) rankId = 4;
  else if (roll < 400) rankId = 5;
  else if (roll < 580) rankId = 6;
  else if (roll < 720) rankId = 7;
  else if (roll < 820) rankId = 8;
  else if (roll < 880) rankId = 9;
  else if (roll < 920) rankId = 10;
  else if (roll < 948) rankId = 11;
  else if (roll < 968) rankId = 12;
  else if (roll < 980) rankId = 13;
  else if (roll < 988) rankId = 14;
  else if (roll < 993) rankId = 15;
  else if (roll < 996) rankId = 16;
  else if (roll < 998) rankId = 17;
  else rankId = 18;
  int capped = Math.min(rankId, maxRank.getId());
  return com.aionemu.gameserver.utils.stats.AbyssRankEnum.getRankById(capped);
 }

 /** One-time SQL-metadata-gated rank seeding for server-owned world bots only (never owned alts or companions). */
 static void seedWorldBotRank(Player bot) {
  if (bot == null || !com.aionemu.gameserver.configs.main.PlayerBotConfig.PVP_LEVEL_RANKS
   || bot.getAccount() == null || !PlayerBotPopulationPolicy.serverAccount(bot.getAccount().getId())
   || bot.getAbyssRank() == null) return;
  try {
   var meta = PlayerBotMetadata.load(bot.getAccount().getId(), bot.getObjectId(), "pvp", null);
   if ("1".equals(meta.getProperty("rankSeeded"))) return;
   var rank = rolledRank(bot.getObjectId(), bot.getLevel(), maxConfiguredRank());
   int ap = rank.getId() >= com.aionemu.gameserver.utils.stats.AbyssRankEnum.STAR1_OFFICER.getId()
    ? com.aionemu.gameserver.utils.stats.AbyssRankEnum.GRADE1_SOLDIER.getRequiredAP() : rank.getRequiredAP();
   int gp = rank.getRequiredGP();
   var current = bot.getAbyssRank();
   if (rank.getId() > current.getRank().getId()) {
    bot.setAbyssRank(new com.aionemu.gameserver.model.gameobjects.player.AbyssRank(
     0, 0, Math.max(current.getAp(), ap), rank.getId(),
     current.getDailyKill(), current.getWeeklyKill(), current.getAllKill(),
     Math.max(current.getMaxRank(), rank.getId()), current.getLastKill(), current.getLastAP(), System.currentTimeMillis(),
     0, 0, Math.max(current.getCurrentGP(), gp), current.getLastGP()));
    com.aionemu.gameserver.services.abyss.AbyssSkillService.updateSkills(bot);
   }
   meta.setProperty("account", "" + bot.getAccount().getId());
   meta.setProperty("character", "" + bot.getObjectId());
   meta.setProperty("rankSeeded", "1");
   PlayerBotMetadata.save(bot.getAccount().getId(), bot.getObjectId(), "pvp", meta);
  } catch (java.io.IOException e) {
   org.slf4j.LoggerFactory.getLogger(PlayerBotGenerationOptions.class)
    .warn("Cannot seed Abyss rank metadata for world bot {}", bot.getObjectId(), e);
  }
 }
}
