package com.aionemu.gameserver.services.playerbot;

import java.util.*;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.skillengine.properties.*;
import com.aionemu.gameserver.utils.PositionUtil;
import com.aionemu.gameserver.world.geo.GeoService;

/** Spell-specific support eligibility before choosing the most urgent recipient.
 * Preserves PartyMemberToHeal's reachable/visible target purpose using native
 * Aion target, resource and effect conditions. Planning never casts or pays costs.
 */
public final class PlayerBotSupport {
 private record Candidate(Player player,double health,double distance,int id) {}
 /** Neither dueling players nor outside bots may receive or deliver cross-actor heals/buffs during a duel. */
 public static boolean duelBlocked(boolean sameActor,boolean botDueling,boolean targetDueling) {
  return !sameActor && (botDueling || targetDueling);
 }
 /** Public support allies for party-scoped heals, buffs and mantras (Road Wardens and Dynamic Event defenders). */
 public static boolean publicSupportMember(Player bot,Creature target) {
  return PlayerBotWardens.supportMember(bot,target) || PlayerBotDynamicEvents.supportMember(bot,target);
 }
 public static List<Player> publicSupportMembers(Player bot) {
  if(bot==null || com.aionemu.gameserver.services.DuelService.getInstance().isDueling(bot))return List.of();
  var wardens=PlayerBotWardens.supportMembers(bot);
  var event=PlayerBotDynamicEvents.supportMembers(bot);
  if(wardens.isEmpty() && event.isEmpty())return List.of();
  var all=new LinkedHashSet<Player>();
  for(Player p:wardens)if(!com.aionemu.gameserver.services.DuelService.getInstance().isDueling(p))all.add(p);
  for(Player p:event)if(!com.aionemu.gameserver.services.DuelService.getInstance().isDueling(p))all.add(p);
  return List.copyOf(all);
 }
 /** Controlled companions serve their native team; independent world actors retain public aid. */
 static boolean partyOnly(Player bot) {
  return bot.isPlayerBot() && (!bot.isWorldBot() || bot.getPlayerBotOwnerId()!=0);
 }
 static boolean recipientAllowed(Player bot,Creature target) {
  return target!=null && (!partyOnly(bot) || target==bot || target.getMaster()==bot
   || target.getMaster() instanceof Player player && PlayerBotTeams.same(bot,player));
 }
 static List<Player> members(Player bot) { return members(bot,PlayerBotTeams.members(bot)); }
 static List<Player> members(Player bot,List<Player> party) {
  var result=new LinkedHashSet<Player>();result.add(bot);
  party.stream().filter(p->p==bot || PlayerBotTeams.same(bot,p) || publicSupportMember(bot,p)).filter(p->eligible(bot,p)).forEach(result::add);
  if(partyOnly(bot))return List.copyOf(result);
  publicSupportMembers(bot).stream().filter(p->eligible(bot,p)).forEach(result::add);
  var nearby=new ArrayList<Candidate>();var known=bot.getKnownList();
  if(known!=null)known.forEachPlayer(p->{if(!result.contains(p) && eligible(bot,p) && PositionUtil.isInRange(bot,p,40))
   if(!PlayerBotRoadDuty.publicWarden(bot) || p.isPlayerBot() || PlayerBotWardens.traveller(bot,p) || PlayerBotDynamicEvents.eventAlly(bot,p))nearby.add(new Candidate(p,PlayerBotHealing.health(p),PositionUtil.getDistance(bot,p),p.getObjectId()));});
  // Native HP and positions can change on other workers during selection.
  // A comparator must compare the same immutable keys throughout the sort.
  nearby.sort(Comparator.comparingDouble(Candidate::health).thenComparingDouble(Candidate::distance).thenComparingInt(Candidate::id));
  nearby.stream().limit(16).map(Candidate::player).forEach(result::add);
  return List.copyOf(result);
 }
 static boolean eligible(Player bot,Player target) {
  return recipientAllowed(bot,target) && PlayerBotRoadDuty.recipient(bot,target) && target.isSpawned() && target.isPlaying() && target.getWorldId()==bot.getWorldId() && target.getInstanceId()==bot.getInstanceId()
   && !duelBlocked(target==bot,com.aionemu.gameserver.services.DuelService.getInstance().isDueling(bot),com.aionemu.gameserver.services.DuelService.getInstance().isDueling(target))
   && !bot.isEnemy(target) && !target.isEnemy(bot) && TargetRelationProperty.isBuffAllowed(bot,target)
   && (target==bot || PlayerBotTeams.same(bot,target) || bot.getRace()==target.getRace());
 }
 /** Used again by native skill admission/effect application, independently of a planning snapshot. */
 static boolean effectAllowed(Player bot,Creature target) {
  if(target==bot || target.getMaster()==bot)return true;
  if(!(target.getMaster() instanceof Player player) || !eligible(bot,player) || !target.isSpawned()
   || target.getWorldId()!=bot.getWorldId() || target.getInstanceId()!=bot.getInstanceId())return false;
  var known=bot.getKnownList();
  return known!=null && known.sees(target) && (PlayerBotTeams.same(bot,player) || PositionUtil.isInRange(bot,target,40));
 }
 /** Match native FirstTargetProperty without its target fallback or packet side effects. */
 static boolean legalAnchor(Player bot,PlayerBotSkills.Entry entry,Creature target) {
  if(PlayerBotRoadDuty.publicWarden(bot) && entry.kind()==PlayerBotRules.SkillKind.RESURRECT && target!=bot && !(target instanceof Player p && p.isPlayerBot()))return false;
  if(!recipientAllowed(bot,target))return false;
  if(target.getMaster() instanceof Player p && duelBlocked(p==bot,com.aionemu.gameserver.services.DuelService.getInstance().isDueling(bot),com.aionemu.gameserver.services.DuelService.getInstance().isDueling(p)))return false;
  var p=entry.template().getProperties();var first=p.getFirstTarget();
  if(first==FirstTargetAttribute.ME || first==FirstTargetAttribute.PASSIVE)return target==bot;
  if(first==FirstTargetAttribute.MYPET)return target==bot.getSummon();
  if(first!=FirstTargetAttribute.TARGET && first!=FirstTargetAttribute.TARGETORME)return false;
  if(bot.isEnemy(target) || !TargetRelationProperty.isBuffAllowed(bot,target))return false;
  if(p.getTargetType()==TargetRangeAttribute.PARTY || p.getTargetType()==TargetRangeAttribute.PARTY_WITHPET) {
   var team=p.getTargetType()==TargetRangeAttribute.PARTY ? bot.getCurrentGroup() : bot.getCurrentTeam();
   if(target!=bot && (team==null || !team.getMembers().contains(target)) && !publicSupportMember(bot,target))return false;
  }
  if(p.getTargetRelation()==TargetRelationAttribute.MYPARTY)
   return target==bot ? first==FirstTargetAttribute.TARGETORME : target instanceof Player player && (PlayerBotTeams.same(bot,player) || publicSupportMember(bot,target));
  return p.getTargetRelation()!=TargetRelationAttribute.ENEMY
   && !(target==bot && first==FirstTargetAttribute.TARGET && p.getTargetType()==TargetRangeAttribute.PARTY);
 }
 static List<Player> allowed(Player bot, PlayerBotSkills.Entry entry, List<Player> party) {
  return allowed(bot,entry,party,p->true);
 }
 /** Reject recipients with no current benefit before native range/sight work. No result survives this decision. */
 static List<Player> allowed(Player bot, PlayerBotSkills.Entry entry, List<Player> party, java.util.function.Predicate<Player> useful) {
  var candidates=entry.template().getProperties().getFirstTarget()==FirstTargetAttribute.ME ? List.of(bot) : party;
  return candidates.stream().filter(p -> p.isSpawned() && p.getWorldId()==bot.getWorldId() && p.getInstanceId()==bot.getInstanceId()
   && useful.test(p) && legalAnchor(bot,entry,p) && PlayerBotSkills.canPlan(bot,entry,p,false)
   && (p==bot || PositionUtil.isInRange(bot,p,Math.max(40,entry.range()*2)) && GeoService.getInstance().canSee(bot,p))).toList();
 }
 private PlayerBotSupport(){}
}
