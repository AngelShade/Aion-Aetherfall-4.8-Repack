/* AttackersValue::IsPossibleTarget / PossibleTargetsValue::AcceptUnit,
 * mod-playerbots 037c01418b5d01506917a3db9b44fd56ac5f965c.
 * GPL-2.0-or-later; AUTHORS.md. Aion rendering/detection and known-list adapters. */
package com.aionemu.gameserver.services.playerbot;

import java.util.Set;
import com.aionemu.gameserver.model.TribeClass;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.templates.npc.NpcTemplate;
import com.aionemu.gameserver.model.templates.npc.NpcTemplateType;

/** Shared fresh visibility admission and generic non-combat prop/object guards. */
final class PlayerBotTargetEligibility {
 private static final int RENTUS_BASE = 300280000;
 private static final int OCCUPIED_RENTUS_BASE = 300620000;

 /** Hard non-combat scenery, fixtures, zero-damage handlers, and interactive props (never attacked). */
 private static final Set<String> NON_COMBAT_AI = Set.of(
  "no_dmg_no_action",
  "dancing_flame",
  "collapsed_reian_building",
  "drakanbarricade",
  "spilled_oil",
  "kuhara_bomb",
  "explosive_drana_crystal",
  "useSkillAndDie",
  "flag",
  "artifact",
  "kisk",
  "invisible_kisk",
  "postbox",
  "resurrect",
  "book",
  "housesign",
  "housegate",
  "fountain",
  "firecracker",
  "teleportation_device",
  "recordkeeper",
  "empyreanrecordkeeper",
  "arbiter",
  "empyreanarbiter",
  "world_blesser",
  "code_red_nurse",
  "following",
  "eternal_bastion_mountable",
  "pvparenarelics",
  "hidden_teleporter",
  "kamar_teleport",
  "occupy_rentus_portal",
  "conquest_offering_portal",
  "sealed_danuar_mysticarium_portal",
  "t_a_g_portal",
  "legion_dominion_portal",
  "studioportal",
  "portal_dialog",
  "portal_request",
  "quest_use_item",
  "quest_start_use_item",
  "quest_use_npc",
  "chest",
  "hariken_supply_chest",
  "dracusbox",
  "circusboxes"
 );

 /** Soft passive objects: never auto-targeted or pulled; still attackable if explicitly commanded or mechanic-required. */
 private static final Set<String> PASSIVE_AI = Set.of(
  "noaction",
  "onedmg_passive",
  "useitem",
  "portal",
  "groupgate",
  "surkana",
  "calindi_surkana"
 );

 private static boolean isRentusMap(int worldId) {
  return worldId == RENTUS_BASE || worldId == OCCUPIED_RENTUS_BASE;
 }

 private static boolean isRentusPropId(int npcId) {
  return switch (npcId) {
   case 282465, 282470, 282529, 282530, 282626, 282950,
    283007, 283008, 283009, 283010, 283011, 283012,
    855952, 856056, 856066 -> true;
   default -> false;
  };
 }

 private static boolean isRentusCritter(int worldId, int npcId) {
  return isRentusMap(worldId) && (npcId == 217322 || npcId == 217323);
 }

 private static int worldId(Npc npc) {
  return npc.getPosition() == null ? 0 : npc.getWorldId();
 }

 static boolean visible(Player observer,Creature target) {
  return observer!=null && target!=null && target.getObjectTemplate()!=null
   && (!(target instanceof Npc npc) || npc.getObjectTemplate().isClientVisible()) && target.isSpawned()
   && observer.canSee(target) && observer.getKnownList().sees(target);
 }

 /** Hard filter: scenery, zero-damage, fixture, and script-only NPCs that bots must never attack or avoid with AoE. */
 static boolean nonCombatProp(NpcTemplate template) {
  if (template == null) return false;
  if (template.getNpcTemplateType() == NpcTemplateType.FLAG) return true;
  TribeClass tribe = template.getTribe();
  if (tribe == TribeClass.IDYUN_OBJECTS || tribe == TribeClass.DECOY) return true;
  String ai = template.getAiName();
  return ai != null && (PlayerBotSiegeTargets.NON_COMBAT_AI.contains(ai) || NON_COMBAT_AI.contains(ai));
 }

 static boolean nonCombatProp(Npc npc) {
  if (npc == null) return false;
  NpcTemplate template = npc.getObjectTemplate();
  if (template == null) return false;
  return npc.isFlag() || npc.isInvulnerable() || nonCombatProp(template)
   || isRentusMap(worldId(npc)) && isRentusPropId(npc.getNpcId());
 }

 /** Soft filter: chests, interactables, dummies, and USEALL triggers never auto-pulled or targeted on stray AoE/aggro. */
 static boolean passiveObject(NpcTemplate template) {
  if (template == null) return false;
  if (nonCombatProp(template)) return true;
  TribeClass tribe = template.getTribe();
  if (PlayerBotHunting.training(tribe)) return true;
  String ai = template.getAiName();
  if (ai != null && PASSIVE_AI.contains(ai)) return true;
  if (tribe == TribeClass.USEALL) {
   String name = template.getName();
   return "general".equals(ai) || "noaction".equals(ai) || "aggressive".equals(ai) && (name == null || name.isBlank());
  }
  return false;
 }

 static boolean passiveObject(Npc npc) {
  if (npc == null) return false;
  return nonCombatProp(npc) || passiveObject(npc.getObjectTemplate())
   || isRentusCritter(worldId(npc), npc.getNpcId());
 }

 private PlayerBotTargetEligibility(){}
}
