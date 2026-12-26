package com.aionemu.gameserver.services.playerbot;

import java.util.Locale;
import java.util.Set;
import com.aionemu.gameserver.model.Race;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.gameobjects.siege.SiegeNpc;
import com.aionemu.gameserver.model.siege.SiegeModType;
import com.aionemu.gameserver.model.siege.SiegeRace;
import com.aionemu.gameserver.model.templates.npc.AbyssNpcType;
import com.aionemu.gameserver.model.templates.npc.NpcRating;
import com.aionemu.gameserver.model.templates.spawns.siegespawns.SiegeSpawnTemplate;

/**
 * Shared classifier for all native siege (data/handlers/ai/siege/*.java), base, and Ahserion's Flight
 * (data/handlers/ai/worlds/panesterra/ahserionsflight/*.java) NPC handlers.
 * Keeps combat targeting, siege-weapon validation, and snapshot phase logic aligned on one source of truth.
 */
public final class PlayerBotSiegeTargets {
 public enum Kind {
  NONE,
  NON_COMBAT,
  MINE,
  GUARD_TOWER,
  DOOR,
  SHIELD,
  DREDGION_COMMANDER,
  ASSAULT,
  BOSS,
  AGENT,
  PROTECTOR,
  DEFENDER,
  AHSERION_CORRIDOR_SHIELD,
  AHSERION_BARRICADE,
  AHSERION_TANK_CONTROLLER,
  AHSERION_BOSS
 }

 /** Interactive, zero-damage, friendly, or script-only AI handlers that must never be attacked. */
 static final Set<String> NON_COMBAT_AI = Set.of(
  "base_flag",
  "spring",
  "siege_gaterepair",
  "mercenary",
  "siege_teleporter",
  "siege_cannon",
  "siege_weapon",
  "ahserion_registration_corridor",
  "ahserion_mountable_tank",
  "ereshkigals_voice"
 );

 static final Set<String> BOSS_AI = Set.of(
  "guardian_general",
  "fortress_protector",
  "artifact_protector",
  "base_protector",
  "enraged_agent"
 );

 static final Set<String> WEAPON_OBJECTIVE_AI = Set.of(
  "fortressgate",
  "siege_shieldnpc",
  "guardian_general",
  "fortress_protector",
  "artifact_protector",
  "dredgion_commander",
  "empowered_agent",
  "enraged_agent"
 );

 /** EmpoweredAgent immune buff applied while marching to the duel point (removed within 5 m of opposing agent). */
 static final int EMPOWERED_AGENT_IMMUNE_BUFF = 21779;

 public static Kind classify(AbyssNpcType type, String aiName, String name, boolean isAssault, boolean isBalaurAssaultOnHeldLoc) {
  String ai = aiName == null ? "" : aiName;
  if (NON_COMBAT_AI.contains(ai)
   || type == AbyssNpcType.DOORREPAIR
   || type == AbyssNpcType.TELEPORTER
   || type == AbyssNpcType.ARTIFACT
   || type == AbyssNpcType.SHIELDNPC_OFF) {
   return Kind.NON_COMBAT;
  }
  if ("siege_mine".equals(ai)) return Kind.MINE;
  if ("dredgion_commander".equals(ai)) return Kind.DREDGION_COMMANDER;
  if ("empowered_agent".equals(ai)) return Kind.AGENT;
  if ("ahserion_advance_corridor_shield".equals(ai)) return Kind.AHSERION_CORRIDOR_SHIELD;
  if ("ahserion_gate".equals(ai)) return Kind.AHSERION_BARRICADE;
  if ("ahserion_tank_controller".equals(ai)) return Kind.AHSERION_TANK_CONTROLLER;
  if ("ahserion".equals(ai)) return Kind.AHSERION_BOSS;
  if (type == AbyssNpcType.DOOR || "fortressgate".equals(ai)) return Kind.DOOR;
  if (type == AbyssNpcType.SHIELDNPC_ON || "siege_shieldnpc".equals(ai)) return Kind.SHIELD;
  if (type == AbyssNpcType.BOSS || type == AbyssNpcType.RAID || BOSS_AI.contains(ai)) return Kind.BOSS;
  if (type == AbyssNpcType.GUARD || (name != null && name.toLowerCase(Locale.ROOT).contains("guard tower"))) return Kind.GUARD_TOWER;
  if (isAssault || isBalaurAssaultOnHeldLoc) return Kind.ASSAULT;
  if ("siege_raceprotector".equals(ai) || "incarnate".equals(ai) || type == AbyssNpcType.ARTIFACT_EFFECT_CORE
   || "camp_defense_cannon".equals(ai) || "ahserion_assault_commander".equals(ai)
   || "ahserion_construct_destroyer".equals(ai) || "ahserion_sorcerer".equals(ai)
   || "ahserion_sky_assaulter".equals(ai) || "ahserion_assault_pod".equals(ai)
   || "ahserion_aggressive_npc".equals(ai)) {
   return Kind.PROTECTOR;
  }
  if (type == AbyssNpcType.DEFENDER) return Kind.DEFENDER;
  return Kind.NONE;
 }

 public static Kind classify(Npc npc) {
  return classify(npc, null);
 }

 public static Kind classify(Npc npc, SiegeRace locOwner) {
  if (npc == null || npc.getObjectTemplate() == null) return Kind.NONE;
  boolean isAssault = false;
  boolean isBalaurAssaultOnHeldLoc = false;
  if (npc.getSpawn() instanceof SiegeSpawnTemplate st) {
   isAssault = st.getSiegeModType() == SiegeModType.ASSAULT;
  }
  if (locOwner != null && locOwner != SiegeRace.BALAUR && npc.getRace() == Race.DRAKAN) {
   isBalaurAssaultOnHeldLoc = true;
  }
  return classify(npc.getObjectTemplate().getAbyssNpcType(), npc.getObjectTemplate().getAiName(),
   npc.getName(), isAssault, isBalaurAssaultOnHeldLoc);
 }

 public static boolean nonCombatOrHazard(Kind kind) {
  return kind == Kind.NON_COMBAT || kind == Kind.MINE;
 }

 /** True when an NPC is a valid combat target (never flags, springs, dialogs, mines, or immune marching agents). */
 public static boolean attackable(Npc npc) {
  if (npc == null || npc.isDead() || !npc.isSpawned() || npc.isFlag() || npc.isInvulnerable()) return false;
  Kind kind = classify(npc);
  if (nonCombatOrHazard(kind)) return false;
  if (kind == Kind.AGENT && npc.getEffectController() != null
   && npc.getEffectController().hasAbnormalEffect(EMPOWERED_AGENT_IMMUNE_BUFF)) {
   return false;
  }
  return true;
 }

 public static boolean weaponObjective(Kind kind) {
  return kind == Kind.DOOR || kind == Kind.SHIELD || kind == Kind.GUARD_TOWER
   || kind == Kind.DREDGION_COMMANDER || kind == Kind.BOSS || kind == Kind.AGENT;
 }

 /** Shared native SiegeWeaponController target rule covering gates, shields, towers, assault commanders, and bosses. */
 public static boolean isValidSiegeWeaponTarget(Player master, Creature target) {
  if (master == null || target == null || target.isDead() || !target.isSpawned() || target.isFlag() || target.isInvulnerable()) {
   return false;
  }
  Race masterRace = master.getRace();
  if (target instanceof SiegeNpc sn && sn.getObjectTemplate() != null) {
   Kind kind = classify(sn);
   if (nonCombatOrHazard(kind)) return false;
   if (kind == Kind.AGENT && sn.getEffectController() != null
    && sn.getEffectController().hasAbnormalEffect(EMPOWERED_AGENT_IMMUNE_BUFF)) {
    return false;
   }
   boolean balaurBoss = sn.getRace() == Race.DRAKAN && sn.getObjectTemplate().getRating() == NpcRating.LEGENDARY;
   if (balaurBoss) return master.isEnemy(sn);
   String ai = sn.getObjectTemplate().getAiName() == null ? "" : sn.getObjectTemplate().getAiName();
   AbyssNpcType type = sn.getObjectTemplate().getAbyssNpcType();
   if (master.isEnemy(sn) && (weaponObjective(kind) || WEAPON_OBJECTIVE_AI.contains(ai)
    || type == AbyssNpcType.DOOR || type == AbyssNpcType.SHIELDNPC_ON
    || type == AbyssNpcType.GUARD || type == AbyssNpcType.BOSS || type == AbyssNpcType.RAID)) {
    return true;
   }
  }
  if (masterRace == Race.ASMODIANS) {
   return target.getRace() == Race.PC_LIGHT_CASTLE_DOOR || target.getRace() == Race.DRAGON_CASTLE_DOOR
    || target.getRace() == Race.GCHIEF_LIGHT || target.getRace() == Race.GCHIEF_DRAGON;
  }
  if (masterRace == Race.ELYOS) {
   return target.getRace() == Race.PC_DARK_CASTLE_DOOR || target.getRace() == Race.DRAGON_CASTLE_DOOR
    || target.getRace() == Race.GCHIEF_DARK || target.getRace() == Race.GCHIEF_DRAGON;
  }
  return false;
 }

 /** Unified target priority for siege combatants (lower wins). */
 public static int objectivePriority(boolean attacker, boolean isThreatening, boolean isHumanTarget, Kind kind) {
  if (isHumanTarget || isThreatening) return 0;
  if (attacker) {
   return switch (kind) {
    case GUARD_TOWER -> 1;
    case DOOR -> 2;
    case SHIELD, AHSERION_CORRIDOR_SHIELD -> 3;
    case DREDGION_COMMANDER -> 4;
    case BOSS, AGENT, AHSERION_BOSS -> 5;
    case ASSAULT, AHSERION_BARRICADE, AHSERION_TANK_CONTROLLER -> 6;
    default -> 7;
   };
  }
  return switch (kind) {
   case DREDGION_COMMANDER -> 1;
   case ASSAULT -> 2;
   case BOSS, AGENT -> 3;
   default -> 4;
  };
 }

 private PlayerBotSiegeTargets() {}
}
