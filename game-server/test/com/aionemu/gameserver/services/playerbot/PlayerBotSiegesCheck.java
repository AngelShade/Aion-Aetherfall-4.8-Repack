package com.aionemu.gameserver.services.playerbot;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import com.aionemu.gameserver.configs.main.PlayerBotConfig;

/** Full fortress siege rules and wiring check: phases, Leagues, detached activity, flight, respawn, rewards and Panesterra. */
public final class PlayerBotSiegesCheck {
 static int checks;
 static void check(boolean value,String why){checks++;if(!value)throw new AssertionError(why);}

 public static void main(String[] args) throws Exception {
  check(PlayerBotSieges.objective(true,true,true,true,true,true),"An enemy siege NPC of a running siege within reach is a target");
  check(!PlayerBotSieges.objective(true,true,false,true,true,true),"No siege running: the fortress is left alone");
  check(!PlayerBotSieges.objective(false,true,true,true,true,true) && !PlayerBotSieges.objective(true,false,true,true,true,true),"Switched off, or not a siege NPC: nothing");
  check(!PlayerBotSieges.objective(true,true,true,false,true,true) && !PlayerBotSieges.objective(true,true,true,true,false,true) && !PlayerBotSieges.objective(true,true,true,true,true,false),
   "Own side, dead or out of reach: nothing");
  var spots=List.of(new float[]{0,0,0},new float[]{100,0,0},new float[]{5000,0,0});
  check(PlayerBotSieges.nearest(spots,90,0,0,3000)[0]==100,"The nearest part of the fortress is the walk target");
  check(PlayerBotSieges.nearest(List.of(new float[]{5000,0,0}),0,0,0,3000)==null,"A siege far across the map is not walked to");
  check(PlayerBotSieges.traveller(true,false,true) && PlayerBotSieges.traveller(false,true,true) && !PlayerBotSieges.traveller(false,false,true) && !PlayerBotSieges.traveller(false,true,false),
   "A running Agent fight draws every bot (agent_all_bots); other sieges only PvP-leaning bots");
  check(PlayerBotSieges.traveller(false,false,false,true,true) && !PlayerBotSieges.traveller(false,false,false,true,false),
   "A running fortress siege draws non-PvP bots only when fortress_all_bots is enabled");
  check(PlayerBotSieges.minLevel(65)==55 && PlayerBotSieges.levelEligible(55,65) && !PlayerBotSieges.levelEligible(54,65) && PlayerBotSieges.minLevel(0)==50,
   "Fortress siege eligibility gates bots within 10 levels of the Guardian General");
  check(PlayerBotSieges.kind(true,null).equals("Balaur assault") && PlayerBotSieges.kind(false,null).equals("fortress"),"Siege targets are reported by kind");
  check(PlayerBotSieges.RANGE<=45 && PlayerBotSieges.ARRIVED>=PlayerBotSieges.RANGE && PlayerBotSieges.GIVE_UP_MS>=60000,"Reach matches normal combat; arrival hands over to the fight; trips give up");

  // Full-siege League, phase, flight and spread rules.
  check(PlayerBotSieges.allianceCount(0)==0 && PlayerBotSieges.allianceCount(18)==1 && PlayerBotSieges.allianceCount(24)==1
   && PlayerBotSieges.allianceCount(48)==2 && PlayerBotSieges.allianceCount(96)==4 && PlayerBotSieges.allianceCount(300)==PlayerBotSieges.MAX_ALLIANCES,
   "Alliance count scales cleanly into native Leagues (24 per alliance, max 8 alliances)");
  check(PlayerBotSieges.choosePhase(PlayerBotSieges.SideRole.ATTACKER,true,true,true,true,false,true,100,false,1)==PlayerBotSieges.Phase.OUTER_GATE,
   "Attackers breach outer gates before interior field generators");
  check(PlayerBotSieges.choosePhase(PlayerBotSieges.SideRole.ATTACKER,true,true,false,true,false,true,100,false,3)==PlayerBotSieges.Phase.INNER_GATE,
   "Attackers breach inner gates before interior field generators");
  check(PlayerBotSieges.choosePhase(PlayerBotSieges.SideRole.ATTACKER,true,true,false,false,false,true,100,false,1)==PlayerBotSieges.Phase.SHIELD,
   "Attackers burn the Aetheric Field shield generator once gates are down");
  check(PlayerBotSieges.choosePhase(PlayerBotSieges.SideRole.ATTACKER,false,false,true,true,false,true,100,false,1)==PlayerBotSieges.Phase.OUTER_GATE
   && PlayerBotSieges.choosePhase(PlayerBotSieges.SideRole.ATTACKER,false,false,false,true,false,true,100,false,1)==PlayerBotSieges.Phase.INNER_GATE
   && PlayerBotSieges.choosePhase(PlayerBotSieges.SideRole.ATTACKER,false,false,false,false,false,true,100,false,1)==PlayerBotSieges.Phase.BOSS,
   "Attackers progress outer gate -> inner gate -> Guardian General");
  check(PlayerBotSieges.choosePhase(PlayerBotSieges.SideRole.ATTACKER,false,false,false,false,true,true,100,false,4)==PlayerBotSieges.Phase.ASSAULT
   && PlayerBotSieges.choosePhase(PlayerBotSieges.SideRole.ATTACKER,false,false,false,false,true,true,100,false,5)==PlayerBotSieges.Phase.BOSS,
   "Attackers split a quarter onto nearby Balaur assaults while burning the boss");
  check(PlayerBotSieges.choosePhase(PlayerBotSieges.SideRole.DEFENDER,false,false,true,true,true,true,90,false,1)==PlayerBotSieges.Phase.DEFEND_BOSS
   && PlayerBotSieges.choosePhase(PlayerBotSieges.SideRole.DEFENDER,false,false,true,true,false,true,100,true,1)==PlayerBotSieges.Phase.DEFEND_BOSS
   && PlayerBotSieges.choosePhase(PlayerBotSieges.SideRole.DEFENDER,false,false,true,true,true,true,100,false,1)==PlayerBotSieges.Phase.ASSAULT
   && PlayerBotSieges.choosePhase(PlayerBotSieges.SideRole.DEFENDER,false,false,true,true,false,true,100,false,1)==PlayerBotSieges.Phase.DEFEND_GATE,
   "Defenders protect a threatened boss first, then clear assaults, then guard gates");
  check(PlayerBotSieges.cruiseAltitude(1500f,2900f)==2922f && PlayerBotSieges.cruiseAltitude(2950f,2900f)==2972f,
   "Reshanta flight cruise altitude clears the higher of origin and destination");
  var off1=PlayerBotSieges.spreadOffset(101,18f);var off2=PlayerBotSieges.spreadOffset(102,18f);
  check(Math.hypot(off1[0],off1[1])<=18.1 && (off1[0]!=off2[0] || off1[1]!=off2[1]),"Squad offsets fan bots around siege objectives without stacking");
  check(PlayerBotSieges.fortressAllowed(1011) && PlayerBotSieges.fortressAllowed(7011) && PlayerBotSieges.fortressAllowed(10111) && !PlayerBotSieges.fortressAllowed(10211),
   "All 14 active fortresses plus Belus (10111) are allowed; incomplete Panesterra maps stay excluded");
  check(PlayerBotConfig.PVP_SIEGE_PER_FACTION==48 && PlayerBotConfig.PVP_SIEGE_DETACHED && PlayerBotConfig.PVP_SIEGE_HUMANS_FIRST_REWARDS
   && PlayerBotConfig.PVP_SIEGE_BOT_LEGION_CAPTURE && PlayerBotConfig.PVP_SIEGE_PANESTERRA && PlayerBotConfig.PVP_SIEGE_RESPAWN_SECONDS==35,
   "Default siege config matches 48/side League, detached activity, human-first rewards, bot legion capture, Belus and 35s respawn");
  PlayerBotConfig.validatePvp();check(true,"Default siege settings pass PvP config validation");

  var root=args.length>0?Path.of(args[0]):Path.of(".");var src=root.resolve("src/com/aionemu/gameserver/services/playerbot");
  var session=Files.readString(src.resolve("PlayerBotSession.java"));var service=Files.readString(src.resolve("PlayerBotService.java"));
  var manager=Files.readString(src.resolve("PlayerBotPopulationManager.java"));var config=Files.readString(root.resolve("config/playerbots/pvp.properties"));
  var activity=Files.readString(src.resolve("PlayerBotWorldActivity.java"));var revival=Files.readString(src.resolve("PlayerBotRevival.java"));
  var presence=Files.readString(src.resolve("PlayerBotPvpPresence.java"));var pvp=Files.readString(src.resolve("PlayerBotPvp.java"));
  var sieges=Files.readString(src.resolve("PlayerBotSieges.java"));var nativeSiege=Files.readString(root.resolve("src/com/aionemu/gameserver/services/siege/Siege.java"));
  var counter=Files.readString(root.resolve("src/com/aionemu/gameserver/services/siege/SiegeRaceCounter.java"));
  var fortressSiege=Files.readString(root.resolve("src/com/aionemu/gameserver/services/siege/FortressSiege.java"));
  var panesterra=Files.readString(root.resolve("src/com/aionemu/gameserver/services/panesterra/PanesterraService.java"));
  var schedule=Files.readString(root.resolve("config/schedule/siege_schedule.xml"));

  check(session.contains("engaged |= autonomous() && PlayerBotSieges.mechanicEnemy(bot,npc,party);"),"Its own statement in the combat code, for world bots only");
  check(session.contains("&& PlayerBotSieges.travel(this,navigation,now)) {") && session.contains("status=\"joining a running siege\""),"Its own travel step");
  check(session.indexOf("PlayerBotSieges.travel(this,navigation,now)")<session.indexOf("pvp.seek.tick(this,navigation,now)"),"Siege travel runs ahead of open-world PvP seeking");
  check(activity.contains("PlayerBotSieges.activeParticipant(session.bot())") && session.contains("PlayerBotSieges.activeParticipant(bot)"),
   "Detached siege participants stay awake and exempt from population relocation and random questing");
  check(revival.contains("PlayerBotSieges.reviveAtRally(bot)") && service.contains("PlayerBotSieges.activeParticipant(work.session().bot())"),
   "Dead siege bots respawn at forward rally camps instead of leaving via random bind revive");
  check(presence.contains("PlayerBotSieges.eligibleParticipant(p,siegeId,map,bossLvl)") && presence.contains("PlayerBotSieges.balanceCandidates(pool,need)")
   && presence.contains("PlayerBotSieges.detached()"),"Staging counts only eligible siege participants, balances roles, and runs detached");
  check(sieges.contains("LeagueService.createLeague(") && sieges.contains("LeagueService.addAlliance(") && sieges.contains("LeagueService.disband(force.league)")
   && sieges.contains("tryReshantaFlight(") && sieges.contains("tryFriendlyGatePass("),
   "Multi-alliance native Leagues, Reshanta autonomous flight, and friendly gate transit are wired");
  check(pvp.contains("PlayerBotSieges.inActiveSiegeCombat(bot)")
   && (pvp.contains("strengthAllowed(invader,bg||siege,") || pvp.contains("strengthAllowed(invader,bg||siege||dredgionActive,")),
   "Siege mass-PvP profile bypasses cowardice veto and relaxes stall/attacker caps");
  check(nativeSiege.contains("PVP_SIEGE_HUMANS_FIRST_REWARDS") && counter.contains("PVP_SIEGE_BOT_LEGION_CAPTURE") && counter.contains("leadAlliance == null"),
   "Human-first reward ordering, bot legion ownership toggle, and null-safe League counter are wired");
  check(fortressSiege.contains("PanesterraService.getInstance().startFortressSiege(") && fortressSiege.contains("PanesterraService.getInstance().stopFortressSiege(")
   && panesterra.contains("if (team != null)") && panesterra.contains("registerBot(int siegeId, Player bot)") && schedule.contains("<fortress id=\"10111\">"),
   "Panesterra Belus (10111) lifecycle, null-safe team teardown, bot registration and schedule are wired");
  check(service.contains("lines.add(\"Sieges: \"+PlayerBotSieges.stats());") && manager.contains("PlayerBotSieges.forget(id);") && config.contains("gameserver.playerbots.pvp.sieges.enable = ")
   && config.contains("gameserver.playerbots.pvp.sieges.fortress_all_bots = ") && config.contains("gameserver.playerbots.pvp.sieges.per_faction = 48")
   && config.contains("gameserver.playerbots.pvp.sieges.auto_group = true") && config.contains("gameserver.playerbots.pvp.sieges.detached = true")
   && config.contains("gameserver.playerbots.pvp.sieges.humans_first_rewards = true") && config.contains("gameserver.playerbots.pvp.sieges.bot_legion_capture = true")
   && config.contains("gameserver.playerbots.pvp.sieges.respawn_seconds = 35") && config.contains("gameserver.playerbots.pvp.sieges.panesterra = true"),
   "Its own report line, cleanup and complete documented switches");
  check(PlayerBotSieges.objectivePriority(true,true,false,false,false,false,false,false)==0
   && PlayerBotSieges.objectivePriority(true,false,true,false,false,false,false,false)==0
   && PlayerBotSieges.objectivePriority(true,false,false,true,false,false,false,false)<PlayerBotSieges.objectivePriority(true,false,false,false,true,false,false,false)
   && PlayerBotSieges.objectivePriority(true,false,false,false,true,false,false,false)<PlayerBotSieges.objectivePriority(true,false,false,false,false,true,false,false)
   && PlayerBotSieges.objectivePriority(true,false,false,false,false,true,false,false)<PlayerBotSieges.objectivePriority(true,false,false,false,false,false,true,false)
   && PlayerBotSieges.objectivePriority(true,false,false,false,false,false,true,false)<PlayerBotSieges.objectivePriority(true,false,false,false,false,false,false,true)
   && PlayerBotSieges.objectivePriority(false,false,false,false,false,false,false,true)<PlayerBotSieges.objectivePriority(false,false,false,false,true,false,false,false),
   "Attackers rally onto human targets & active threats -> guard towers -> gate -> shield -> boss -> others; defenders prioritize threats & assaults");
  var dieActor=Files.readString(root.resolve("src/com/aionemu/gameserver/controllers/observer/CollisionDieActor.java"));
  var flight=Files.readString(src.resolve("PlayerBotFlight.java"));
  check(sieges.contains("GeoService.getInstance().canSee(bot, npc)") && sieges.contains("static void playerLogout(int playerId)")
   && session.contains("PlayerBotSieges.focusEnemies(bot,enemies,party,now)") && session.contains("PlayerBotSieges.landForCombat(bot,target)")
   && service.contains("PlayerBotSieges.playerLogout(owner.getObjectId());")
   && dieActor.contains("PlayerBotSieges.activeParticipant(player)")
   && flight.contains("IgnoreProperties ignore")
   && sieges.contains("IgnoreProperties.of(bot.getRace(), 0)"),
   "Siege LOS filtering, smart threat/tower/human-assist focus, combat landing, shield-safe flight, no bind-teleport on shield death, and reconnect re-invite are wired");
  var pg=PlayerBotSieges.primaryGate(List.of(new PlayerBotSieges.Pos(2137.9f,2039.9f,2311f),new PlayerBotSieges.Pos(2137.9f,1821.6f,2310.9f)));
  check(pg!=null && Math.abs(pg.y()-1821.6f)<0.1f,"Primary gate selection is deterministic across factions");
  var apron=PlayerBotSieges.gateApproachPoint(new PlayerBotSieges.Pos(2137.9f,1821.6f,2310.9f),new PlayerBotSieges.Pos(2136f,1931.5f,2322.7f),1,16f,0f);
  check(apron[1]<1810f && Math.abs(apron[0]-2138f)<2f,"Gate approach places attackers on the open apron outside the gate");
  check(sieges.contains("playerBotStaticFloor(") && !sieges.contains("geo.getZ(") && sieges.contains("var pool = visible.isEmpty() ? enemies : visible;")
   && sieges.contains("recoverToRally(") && session.contains("boolean siegePvp=autonomous() && (PlayerBotSieges.inActiveSiegeCombat(bot) || PlayerBotAhserion.inCombat(bot));")
   && session.contains(":PlayerBotSieges.activeParticipant(bot)?\"planning paused: siege duty\"")
   && session.contains("(!siegeActor || npc.getAggroList().isHating(bot) || GeoService.getInstance().canSee(bot, npc))"),
   "Shield-safe ground checks, non-empty focus fallback, wall recovery, siege PvP allowance, and siege planning guard are wired");
  var ew=PlayerBotSieges.siegeWeaponSpec(com.aionemu.gameserver.model.Race.ELYOS,60);
  var aw=PlayerBotSieges.siegeWeaponSpec(com.aionemu.gameserver.model.Race.ASMODIANS,60);
  var low=PlayerBotSieges.siegeWeaponSpec(com.aionemu.gameserver.model.Race.ELYOS,45);
  check(ew!=null && ew[0]==188000002 && ew[2]==201056 && aw!=null && aw[0]==188000003 && aw[2]==201057
   && low!=null && low[0]==188000000 && low[2]==201054 && PlayerBotSieges.siegeWeaponSpec(com.aionemu.gameserver.model.Race.ELYOS,39)==null,
   "Siege weapon specs map authentic Aion items/skills/NPCs by faction and level");
  var life=Files.readString(root.resolve("src/com/aionemu/gameserver/model/stats/container/CreatureLifeStats.java"));
  var pets=Files.readString(src.resolve("PlayerBotPets.java"));
  check(life.contains("previousHp == 0 || newHp == 0 || newHp > killingBlow")
   && revival.contains("boolean inSiege = PlayerBotSieges.activeParticipant(bot);")
   && presence.contains("if(invite.siege() && onSite)PlayerBotSieges.assign(bot,invite.siegeId());")
   && sieges.contains("p.getWorldId() == loc.getWorldId() && p.getInstanceId() == 1")
   && pets.contains("SiegeWeaponController") && session.contains("PlayerBotSieges.tickSiegeWeapon(bot,target,now)")
   && session.contains("!onWardenDuty && !PlayerBotSieges.activeParticipant(bot) && !PlayerBotAhserion.activeParticipant(bot) && now >= nextRewardCheck")
   && Files.readString(src.resolve("PlayerBotActivityChat.java")).contains("activity == Activity.IDLE && PlayerBotSieges.activeParticipant(bot)")
   && config.contains("gameserver.playerbots.pvp.sieges.weapons = true")
   && config.contains("gameserver.playerbots.pvp.sieges.weapons_per_faction = 6"),
   "Revive killingBlow reset, no siege self-rez stones, on-site-only siege assignment, and native siege weapon integration are wired");
  check(sieges.contains("findPlayerBotFall(") && sieges.contains("landAfterSiege(Player bot)")
   && sieges.contains("PENDING_LANDINGS.put(e.getKey(), siegeId);")
   && session.contains("PlayerBotSieges.landAfterSiege(bot);")
   && flight.contains("hasRegion(bot.getWorldId(), bot.getInstanceId(), next.x(), next.y(), next.z())"),
   "Post-siege landing descent, mid-air fallback teleport, and map-region flight bounds are wired");

  // Full-subsystem checks: all 21 ai/siege handlers, Agent/Outpost/Artifact Assaults, Ahserion 4-faction, and weapon alignment.
  for (String ai : List.of("base_flag","spring","siege_gaterepair","mercenary","siege_teleporter","siege_cannon","siege_weapon","ahserion_registration_corridor","ahserion_mountable_tank","ereshkigals_voice"))
   check(PlayerBotSiegeTargets.classify(com.aionemu.gameserver.model.templates.npc.AbyssNpcType.NONE, ai, "", false, false) == PlayerBotSiegeTargets.Kind.NON_COMBAT, "Non-combat handler excluded: " + ai);
  check(PlayerBotSiegeTargets.classify(com.aionemu.gameserver.model.templates.npc.AbyssNpcType.NONE, "siege_mine", "", false, false) == PlayerBotSiegeTargets.Kind.MINE
   && PlayerBotSiegeTargets.nonCombatOrHazard(PlayerBotSiegeTargets.Kind.MINE), "Mines classified as hazard and skipped from objective targeting");
  check(PlayerBotSiegeTargets.classify(com.aionemu.gameserver.model.templates.npc.AbyssNpcType.NONE, "dredgion_commander", "", false, false) == PlayerBotSiegeTargets.Kind.DREDGION_COMMANDER
   && PlayerBotSiegeTargets.classify(com.aionemu.gameserver.model.templates.npc.AbyssNpcType.GUARD, "aggressive", "", false, false) == PlayerBotSiegeTargets.Kind.GUARD_TOWER
   && PlayerBotSiegeTargets.classify(com.aionemu.gameserver.model.templates.npc.AbyssNpcType.NONE, "empowered_agent", "", false, false) == PlayerBotSiegeTargets.Kind.AGENT
   && PlayerBotSiegeTargets.classify(com.aionemu.gameserver.model.templates.npc.AbyssNpcType.NONE, "enraged_agent", "", false, false) == PlayerBotSiegeTargets.Kind.BOSS
   && PlayerBotSiegeTargets.classify(com.aionemu.gameserver.model.templates.npc.AbyssNpcType.NONE, "artifact_protector", "", false, false) == PlayerBotSiegeTargets.Kind.BOSS
   && PlayerBotSiegeTargets.classify(com.aionemu.gameserver.model.templates.npc.AbyssNpcType.NONE, "base_protector", "", false, false) == PlayerBotSiegeTargets.Kind.BOSS
   && PlayerBotSiegeTargets.classify(com.aionemu.gameserver.model.templates.npc.AbyssNpcType.NONE, "ahserion_advance_corridor_shield", "", false, false) == PlayerBotSiegeTargets.Kind.AHSERION_CORRIDOR_SHIELD
   && PlayerBotSiegeTargets.classify(com.aionemu.gameserver.model.templates.npc.AbyssNpcType.NONE, "ahserion", "", false, false) == PlayerBotSiegeTargets.Kind.AHSERION_BOSS,
   "Combat siege and Ahserion handlers map to explicit objective kinds");
  check(PlayerBotSiegeTargets.objectivePriority(false, false, false, PlayerBotSiegeTargets.Kind.DREDGION_COMMANDER)
   < PlayerBotSiegeTargets.objectivePriority(false, false, false, PlayerBotSiegeTargets.Kind.ASSAULT),
   "Defenders prioritize Dredgion commanders ahead of ordinary assault waves");
  check(PlayerBotSiegeTargets.weaponObjective(PlayerBotSiegeTargets.Kind.DOOR)
   && PlayerBotSiegeTargets.weaponObjective(PlayerBotSiegeTargets.Kind.SHIELD)
   && PlayerBotSiegeTargets.weaponObjective(PlayerBotSiegeTargets.Kind.GUARD_TOWER)
   && PlayerBotSiegeTargets.weaponObjective(PlayerBotSiegeTargets.Kind.DREDGION_COMMANDER)
   && PlayerBotSiegeTargets.weaponObjective(PlayerBotSiegeTargets.Kind.BOSS)
   && PlayerBotSiegeTargets.weaponObjective(PlayerBotSiegeTargets.Kind.AGENT)
   && !PlayerBotSiegeTargets.weaponObjective(PlayerBotSiegeTargets.Kind.NON_COMBAT),
   "Siege weapons cover doors, shields, guard towers, commanders, bosses, and agents");
  check(PlayerBotSieges.AGENT_GIVE_UP_MS > 600_000L, "Agent Fight trip timeout exceeds the 10-minute pre-spawn delay");
  check(PlayerBotAhserion.ownShieldNpcId(com.aionemu.gameserver.services.panesterra.ahserion.PanesterraFaction.BELUS) == 297306
   && PlayerBotAhserion.ownShieldNpcId(com.aionemu.gameserver.services.panesterra.ahserion.PanesterraFaction.ASPIDA) == 297307
   && PlayerBotAhserion.ownShieldNpcId(com.aionemu.gameserver.services.panesterra.ahserion.PanesterraFaction.ATANATOS) == 297308
   && PlayerBotAhserion.ownShieldNpcId(com.aionemu.gameserver.services.panesterra.ahserion.PanesterraFaction.DISILLON) == 297309
   && !PlayerBotAhserion.objective(true, true, true, true, true, true),
   "Ahserion bots never attack their own team corridor shield");
  var weaponCtrl = Files.readString(root.resolve("src/com/aionemu/gameserver/controllers/SiegeWeaponController.java"));
  var assaultSvc = Files.readString(root.resolve("src/com/aionemu/gameserver/services/siege/BalaurAssaultService.java"));
  var ahserionRaid = Files.readString(root.resolve("src/com/aionemu/gameserver/services/panesterra/ahserion/AhserionRaid.java"));
  var ahserion = Files.readString(src.resolve("PlayerBotAhserion.java"));
  check(weaponCtrl.contains("PlayerBotSiegeTargets.isValidSiegeWeaponTarget(")
   && assaultSvc.contains("getActiveArtifactAssaultIds()")
   && ahserionRaid.contains("areDoorsOpen()")
   && panesterra.contains("registerBotForAhserion(")
   && sieges.contains("activeLocations()") && sieges.contains("isLocationActive(")
   && ahserion.contains("PlayerBotSiegeTargets.attackable(")
   && session.contains("PlayerBotAhserion.mechanicEnemy(bot,npc,party)")
   && session.contains("PlayerBotAhserion.travel(this,navigation,now)")
   && presence.contains("PlayerBotAhserion.plan(sessions,players,now)")
   && manager.contains("PlayerBotAhserion.forget(id);")
   && config.contains("gameserver.playerbots.pvp.sieges.agent_fights = true")
   && config.contains("gameserver.playerbots.pvp.sieges.outposts = true")
   && config.contains("gameserver.playerbots.pvp.sieges.artifact_assaults = true")
   && config.contains("gameserver.playerbots.pvp.sieges.artifact_squad_size = 8")
   && config.contains("gameserver.playerbots.pvp.sieges.ahserion = true")
   && config.contains("gameserver.playerbots.pvp.sieges.ahserion_per_team = 12"),
   "Unified siege modes, Artifact Assault getter, Ahserion doors/registration, SiegeWeaponController alignment, and configs are wired");
  System.out.println("OK: "+checks+" siege checks; no World/SQL/tasks");
 }
 private PlayerBotSiegesCheck(){}
}
