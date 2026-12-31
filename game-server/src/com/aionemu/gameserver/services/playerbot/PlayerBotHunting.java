/* GrindTargetValue::FindTargetForGrinding (XP targets) and AttackersValue,
 * mod-playerbots 037c01418b5d01506917a3db9b44fd56ac5f965c.
 * GPL-2.0-or-later; AUTHORS.md. Training classification is native NoActionAI. */
package com.aionemu.gameserver.services.playerbot;

import com.aionemu.gameserver.model.TribeClass;
import com.aionemu.gameserver.model.templates.npc.NpcRating;
import com.aionemu.gameserver.model.templates.npc.NpcTemplate;

/** Opportunistic hunting eligibility, also used for population field level bands. */
final class PlayerBotHunting {
 static boolean training(TribeClass tribe) {
  if(tribe==null)return false;
  return switch(tribe) {
   case TARGETBASFELT_DF1,TARGETBASFELT2_DF1,DUMMY,DUMMY2,YDUMMY,YDUMMY2,LF5_DUMMY1,LF5_DUMMY2,DF5_DUMMY1,DF5_DUMMY2,LDF5_DUMMY1,LDF5_DUMMY2 -> true;
   default -> false;
  };
 }
 static boolean template(NpcTemplate npc){return npc!=null && !training(npc.getTribe()) && npc.getNpcTemplateType()!=com.aionemu.gameserver.model.templates.npc.NpcTemplateType.FLAG
  && npc.getLevel()>0 && npc.getLevel()<=69 && (npc.getRating()==NpcRating.NORMAL || npc.getRating()==NpcRating.JUNK);}
 /** Town and roadside critters (small methu, porgus, qooqoo) are junk-rated. Bots never pick them to grind on;
  * a quest that names one, or one that attacks first, is still fought through the quest and defence rules. */
 static boolean critter(NpcTemplate npc){return npc!=null && npc.getRating()==NpcRating.JUNK;}
 /** Gear usually drops from elites, so a goal or a help request may name one. Ordinary grinding still may not. */
 static boolean goalTemplate(NpcTemplate npc){return template(npc) || npc!=null && !training(npc.getTribe()) && npc.getNpcTemplateType()!=com.aionemu.gameserver.model.templates.npc.NpcTemplateType.FLAG
  && npc.getLevel()>0 && npc.getLevel()<=69 && npc.getRating()==NpcRating.ELITE;}
 /** A bot only goes alone after an elite that is not above its own level. A harder one becomes a help request. */
 static boolean goalLevelFits(int bot,int npc,NpcRating rating){return PlayerBotWorldActivities.levelSuitable(bot,npc) && (rating!=NpcRating.ELITE || npc<=bot);}
 /** Like WoW grind/travel bots, kill suitable mobs met on the way. Only a bot
  * carrying finished quests to their reward NPC or hunting one quest's specific
  * monster keeps walking past other mobs. Previously any quest or conversation
  * trip forbade all fighting, so world bots travelled for hours without combat. */
 static boolean opportunistic(PlayerBotWorldActivities.Goal goal,int npc) {
  if(goal==null)return true;
  if(goal.kind()==PlayerBotQuestRoutes.Kind.REWARD)return false;
  return goal.kind()!=PlayerBotQuestRoutes.Kind.HUNT || goal.quest()==0 || goal.place().npc()==npc;
 }
 private PlayerBotHunting(){}
}
