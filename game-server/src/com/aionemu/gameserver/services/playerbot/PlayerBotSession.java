/*
 * Strategy / trigger wiring and relevance bands adapted on 2026-10-03 from
 * mod-playerbots 037c01418b5d01506917a3db9b44fd56ac5f965c (HealPriestStrategy,
 * TankAssistStrategy, DpsAssistStrategy). SPDX-License-Identifier: GPL-2.0-or-later
 * Upstream contributors: third-party/playerbots/AUTHORS.md. Aion actions are local adapters.
 */
package com.aionemu.gameserver.services.playerbot;

import static com.aionemu.gameserver.services.playerbot.PlayerBotEngine.*;
import static com.aionemu.gameserver.services.playerbot.PlayerBotRules.*;

import java.util.*;
import java.util.function.BooleanSupplier;

import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.gameobjects.state.CreatureState;
import com.aionemu.gameserver.model.EmotionType;
import com.aionemu.gameserver.network.aion.serverpackets.SM_EMOTION;
import com.aionemu.gameserver.utils.PacketSendUtility;
import com.aionemu.gameserver.restrictions.PlayerRestrictions;
import com.aionemu.gameserver.skillengine.SkillEngine;
import com.aionemu.gameserver.skillengine.effect.AbnormalState;
import com.aionemu.gameserver.skillengine.model.Skill;
import com.aionemu.gameserver.skillengine.properties.FirstTargetAttribute;
import com.aionemu.gameserver.skillengine.properties.TargetRangeAttribute;
import com.aionemu.gameserver.utils.PositionUtil;
import com.aionemu.gameserver.world.geo.GeoService;

public final class PlayerBotSession {
	private final Player owner, bot;
	private final PlayerBotLease lease;
	private final boolean generated;
	private final PlayerBotEngine engine = new PlayerBotEngine();
	private final PlayerBotNavigation navigation;
	private final PlayerBotPets pets = new PlayerBotPets();
	private final PlayerBotPvp pvp = new PlayerBotPvp(this);
	private final PlayerBotLoot loot = new PlayerBotLoot();
	private final PlayerBotQuests quests = new PlayerBotQuests();
	private final PlayerBotThreat threat = new PlayerBotThreat();
	private final PlayerBotWater.Escape waterEscape = new PlayerBotWater.Escape();
	private record ControlKey(int scope, int target) {}
	private record ControlHold(int caster, long until) {}
	private static final Map<ControlKey, ControlHold> CONTROL_RESERVATIONS = new java.util.concurrent.ConcurrentHashMap<>();
	private static int controlScope(Player caster) {
		var team = caster.getCurrentTeam();
		if (team != null) return -team.getTeamId();
		return caster.getPlayerBotOwnerId() == 0 ? caster.getObjectId() : caster.getPlayerBotOwnerId();
	}
	private static boolean controlReserved(Player caster, Creature target) {
		ControlHold h = CONTROL_RESERVATIONS.get(new ControlKey(controlScope(caster), target.getObjectId()));
		return h != null && h.caster() != caster.getObjectId() && h.until() > System.currentTimeMillis();
	}
	private static boolean tryReserveControl(Player caster, Creature target, long now, long until) {
		if (CONTROL_RESERVATIONS.size() > 128)
			CONTROL_RESERVATIONS.entrySet().removeIf(e -> e.getValue().until() <= now);
		boolean[] won = { false };
		CONTROL_RESERVATIONS.compute(new ControlKey(controlScope(caster), target.getObjectId()), (k, old) -> {
			if (old != null && old.caster() != caster.getObjectId() && old.until() > now) return old;
			won[0] = true;
			return new ControlHold(caster.getObjectId(), until);
		});
		return won[0];
	}
	private static void releaseControl(Player caster, Creature target) {
		CONTROL_RESERVATIONS.computeIfPresent(new ControlKey(controlScope(caster), target.getObjectId()),
			(k, old) -> old.caster() == caster.getObjectId() ? null : old);
	}
	private boolean silenceOrBindBlocked(com.aionemu.gameserver.skillengine.model.SkillTemplate template) {
		return template != null && (template.getType() == com.aionemu.gameserver.skillengine.model.SkillType.MAGICAL
				&& bot.getEffectController().isAbnormalSet(AbnormalState.SILENCE) && !template.hasEvadeEffect()
			|| template.getType() == com.aionemu.gameserver.skillengine.model.SkillType.PHYSICAL
				&& bot.getEffectController().isAbnormalSet(AbnormalState.BIND));
	}
	private boolean withholdDamage;
	// Per-decision tank/mark context: active pull, loose enemies for area threat, enemy count.
	private PlayerBotMarks.Pull activePull;
	private boolean rangedPullReady;
	private int looseEnemies, enemyCount;
	private boolean decisionCombat;
	private int decisionTarget;
 private Creature decisionEnemy;
	private PlayerBotMission mission;
	private final int formationSlot;
	private List<PlayerBotSkills.Entry> skills = List.of();
	private int mistakePercent;
	private long mistakeChecked;
	/** PvP flank circling: next step and side (PlayerBotPvpTactics). */
	private long nextStrafe;
	private boolean strafeLeft;
	private long nextSkillRefresh, nextAttack, nextDecision, lastSummonAt;
 private final Map<String,Long> deployments=new HashMap<>();
 private long nextDeployment, nextStealth;
 private static final long CAST_RETRY_MS=1500;
 private final Map<Integer,Long> castRetry=new HashMap<>();
 /** Null-tolerant: offline checks build sessions without running field initialisers. */
 private boolean castHeld(int skill){var held=castRetry;return held!=null && held.getOrDefault(skill,0L)>System.currentTimeMillis();}
 private record UnreachableEnemy(float x,float y,float z,float failedRange,long until) {}
 private static final long UNREACHABLE_ENEMY_MS=20_000L;
 private Map<Integer,UnreachableEnemy> unreachableEnemies;
 private UnreachableEnemy activeUnreachable(Creature target,long now) {
  var map=unreachableEnemies;
  if(target==null || map==null || map.isEmpty())return null;
  var entry=map.get(target.getObjectId());
  if(entry==null)return null;
  if(now>=entry.until() || Math.hypot(bot.getX()-entry.x(),bot.getY()-entry.y())>=8.0 || Math.abs(bot.getZ()-entry.z())>=4.0) {
   map.remove(target.getObjectId());
   return null;
  }
  return entry;
 }
 private boolean unreachableEnemy(Creature target,long now) {
  return activeUnreachable(target,now)!=null;
 }
 private void markUnreachableEnemy(Creature target,long now) {
  markUnreachableEnemy(target,now,0f);
 }
 private void markUnreachableEnemy(Creature target,long now,float failedRange) {
  if(target==null || target.getObjectId()==commandedTarget)return;
  if(unreachableEnemies==null)unreachableEnemies=new HashMap<>();
  if(unreachableEnemies.size()>32)unreachableEnemies.entrySet().removeIf(e->now>=e.getValue().until());
  unreachableEnemies.put(target.getObjectId(),new UnreachableEnemy(bot.getX(),bot.getY(),bot.getZ(),failedRange,now+UNREACHABLE_ENEMY_MS));
  if(autonomous() && PlayerBotSieges.activeParticipant(bot))PlayerBotSieges.markUnreachable(bot,target,now);
 }
 private float effectiveCombatReach() {
  float weaponRange=bot.getGameStats()==null?1.5f:Math.max(1.5f,bot.getGameStats().getAttackRange().getCurrent()/1000f);
  if(!PlayerBotCombatPosition.ranged(bot.getPlayerClass(),role) || skills==null)return weaponRange;
  float best=weaponRange;
  for(var e:skills)if(e.kind()==SkillKind.DAMAGE && e.range()>=8 && e.range()>best)best=e.range();
  return best;
 }
 /** Only allies within heal reach and sight pause healer DPS (avoids 24-man siege alliance deadlocks). */
 private boolean injuredAllyInReach(List<Player> members,double threshold) {
  if(members==null || members.isEmpty())return false;
  for(var p:members) {
   if(p.isDead() || !p.isSpawned() || hp(p)>=threshold)continue;
   if(p==bot || p.getWorldId()==bot.getWorldId() && p.getInstanceId()==bot.getInstanceId()
    && PositionUtil.isInRange(bot,p,45) && GeoService.getInstance().canSee(bot,p))return true;
  }
  return false;
 }
	private volatile Role role;
	private Order order = Order.FOLLOW;
	private volatile int focusHealTargetId;
	private volatile Boolean healerDpsOverride;
	private volatile boolean saveMana;
	private volatile long fleeUntil;
	private long lastPullCallout, lastOomCallout, lastRezCallout;
	private static final long CALLOUT_PULL_MS = 30_000L, CALLOUT_OOM_MS = 60_000L, CALLOUT_REZ_MS = 45_000L;
	private final PlayerBotForcedFollow forcedFollow = new PlayerBotForcedFollow();
	private final PlayerBotRecall.FollowProgress followProgress = new PlayerBotRecall.FollowProgress();
	private final PlayerBotFollowMotion followMotion;
	/** Full navigation owns following while every direct steering candidate is blocked. */
	private boolean followFallback;
	private long nextDirectFollowCheck, engagedAt;
	private boolean engagedValue;
	boolean forcedFollow() { return forcedFollow != null && forcedFollow.active(); }
	private boolean areaSkills = true;
	private boolean consumables = true;
	private boolean autoGear;
	private final boolean recruit;
	private int mistakes;
	private boolean autoLoot;
	private boolean questing;
	private boolean restorePassives;
	private long arenaTransferStarted;
	private long nextGearCheck;
	private long nextRewardCheck = System.currentTimeMillis()+java.util.concurrent.ThreadLocalRandom.current().nextLong(15000,60001);
	private static final PlayerBotPreferences PREFERENCES = new PlayerBotPreferences(java.nio.file.Path.of("config", "playerbots"));
	private int commandedTarget;
	private int questTarget;
	private PlayerBotNavigation.Point guardPosition;
	private volatile String status = "ready";
 private volatile String worldPlanningReason="awaiting first scheduled decision";
 private boolean worldPlanningObserved;
 private volatile boolean supporting;
 private volatile boolean worldDormant;
 private boolean worldSleepRequested;
 private boolean wasInDredgion;
 private long nextDredgionBuffCheck;
 private boolean wasInBg;
 private boolean wasInDynamicEvent;
 private boolean endingWorldControl;
 void endWorldControl() { endingWorldControl=true; }
 /** Dungeon run, owner relogging (PlayerBotFindGroup.holdsForRelog): stay active where it is, no follow, recall or transfer. */
 private boolean relogHold;
 void holdForRelog() { relogHold=true; status="waiting for "+owner.getName()+" to relog"; }
 /** Not following the owner now: ending control or holding for a relog. */
 private boolean detached() { return endingWorldControl || relogHold; }
 boolean dormant(){return worldDormant;}
 boolean activityTransition(){return worldDormant && PlayerBotWorldActivity.allowed(this) || !worldDormant && !PlayerBotWorldActivity.allowed(this);}
 boolean needsDecision(){return needsDecision(System.currentTimeMillis());}
 boolean needsDecision(long now){return !worldDormant || PlayerBotWorldActivity.allowed(this) || settlingCombat() || PlayerBotWater.endangered(bot) || PlayerBotProfessions.dormantDue(this,now) || PlayerBotCare.dormantDue(this,now) || PlayerBotOffscreenTurnIns.due(this,now) || PlayerBotPvpPresence.due(this);}
 /** Phase 1.2: the native reward dialog for a sleeping bot standing beside its reward NPC. */
 boolean turnInOffscreen(Npc npc,int quest){return quests.turnInOffscreen(bot,npc,quest,role);}
 private final int idleReaction=java.util.concurrent.ThreadLocalRandom.current().nextInt(10,31);
 private final PlayerBotMovementCadence movementCadence=new PlayerBotMovementCadence();
 private static final java.lang.reflect.Field AGGRO_MAP;
 static {
  java.lang.reflect.Field field = null;
  try {
   field = com.aionemu.gameserver.controllers.attack.AggroList.class.getDeclaredField("aggroList");
   field.setAccessible(true);
  } catch (ReflectiveOperationException ignored) {}
  AGGRO_MAP = field;
 }
 private static boolean aggroEmpty(com.aionemu.gameserver.controllers.attack.AggroList list) {
  if (list == null) return true;
  if (AGGRO_MAP != null) {
   try { return ((Map<?, ?>) AGGRO_MAP.get(list)).isEmpty(); }
   catch (IllegalAccessException | RuntimeException ignored) {}
  }
  return false;
 }
 long reactionDelay(){
  if(PlayerBotWater.endangered(bot))return 100;
  if(activityTransition())return worldSleepRequested && !worldDormant?500:100;
  if(forcedFollow!=null && forcedFollow())return 100;
  if(order!=Order.STAY && pets!=null && pets.needsFollow(bot))return 200;
  if(navigation!=null && navigation.waitingForSearchTurn() || pets!=null && pets.waitingForSearchTurn())return 100;
  boolean resting=bot.isInState(CreatureState.RESTING);
  boolean threatened=resting && !aggroEmpty(bot.getAggroList()) && bot.getAggroList().stream().anyMatch(a->a.getHate()>0 && !a.getAttacker().isDead()
   && a.getAttacker().isSpawned() && bot.getKnownList().sees(a.getAttacker()));
  boolean active=loot.pending() || supporting || threatened || !resting && (bot.getController().isInCombat() || engine.getState()==State.COMBAT || autonomous() && questTarget!=0);
  long ordinary=PlayerBotDecisionSchedule.reaction(!autonomous(),active,resting,resting?idleReaction*5:idleReaction);
  boolean moving=movementCadence!=null && bot.getMoveController()!=null
   && movementCadence.active(System.currentTimeMillis(),resting,bot.getMoveController().isInMove());
  // Match mod-playerbots GetReactDelay: fast 250 ms combat reaction in a player's view (and FORCED combat),
  // while out-of-sight idle thinking and path checks slow down.
  if(autonomous() && !resting) {
   var tier=detail();
   if(active && tier==PlayerBotDetailTier.Tier.SEEN)ordinary=Math.min(ordinary,250L);
   else if(!active && tier==PlayerBotDetailTier.Tier.NEAR)return PlayerBotDetailTier.nearReaction(ordinary,moving);
   else if(active && tier==PlayerBotDetailTier.Tier.FORCED && PlayerBotDetailTier.enabled())ordinary=Math.min(ordinary,250L);
  }
  long result=PlayerBotMovementCadence.reaction(ordinary,moving);
  long lockWait=nextDecision-System.currentTimeMillis();
  if(!threatened && !resting && lockWait>0 && !bot.isCasting() && !companionFollowWanted()) {
   if(active)result=Math.clamp(lockWait,50L,500L);
   else if(lockWait>result)result=Math.min(lockWait,1000L);
  }
  return result;}
 private volatile PlayerBotDetailTier.Tier detail;
 private volatile long detailUntil;
 /** Cached for {@link PlayerBotDetailTier#RECHECK_MS} plus a per-bot stagger; map dormancy is always read live. */
 PlayerBotDetailTier.Tier detail(){
  long now=System.currentTimeMillis();var cached=detail;
  if(!PlayerBotWorldActivity.allowed(this))return detail=PlayerBotDetailTier.Tier.FAR;
  // Tiers off, a controlled bot, or no settled world position (map transfer): native pacing, no tier checks.
  if(!PlayerBotDetailTier.applies(PlayerBotDetailTier.enabled(),autonomous(),bot.isSpawned(),bot.getPosition()!=null)){
   PlayerBotDetailTier.closed(bot.getObjectId());return detail=PlayerBotDetailTier.Tier.FORCED;
  }
  if(cached!=null && cached!=PlayerBotDetailTier.Tier.FAR && now<detailUntil)return cached;
  cached=PlayerBotDetailTier.of(this,this::forcedDetail,now);detailUntil=now+PlayerBotDetailTier.RECHECK_MS+(bot.getObjectId()&511);
  return detail=cached;
 }
 PlayerBotDetailTier.Tier cachedDetail(){return detail;}
 /** Upstream force-active rules: combat, death, native tasks, a human's party, instance or legion. */
 private boolean forcedDetail(){
  if(bot.isDead() || !PlayerBotRevival.ready(bot) || bot.getController().isInCombat() || bot.isCasting() || bot.isTrading() || bot.isLooting()
   || bot.getFlightPath()!=null || bot.isUsingFlightTransporterOrWindstream() || bot.isInInstance() || loot.pending() || supporting
   || com.aionemu.gameserver.services.dynamicevents.DynamicEventService.eventOf(bot)!=null
   || bot.getInteractionTask()!=null && bot.getInteractionTask().isInProgress())return true;
  if(PlayerBotTeams.members(bot).stream().anyMatch(member->!member.isPlayerBot()))return true;
  return PlayerBotDetailTier.humanLegionHere(bot);
 }
 boolean activeDecision(){return reactionDelay()<=500 || bot.isLooting();}
 /** Grouping key for the periodic population report: decision status and movement state, ids removed. */
 String diagnosticState(){return (status+" | move: "+(navigation==null?"-":navigation.status())+" | did: "+engine.getLastAction().replaceAll("\\(.*?\\)|->.*","").trim()
  +(autonomous()?" | world: "+(worldPlanningReason!=null?worldPlanningReason:PlayerBotProfessions.stationPending(bot)?"waiting for workbench trip":PlayerBotWorldActivities.why(bot)):"")).replaceAll("\\d+","#");}
 public String activitySummary(){return (autonomous()?"independent: ":"party: ")+status+"; last action: "+engine.getLastAction();}
	private volatile boolean closing;
	private int failures;
	private long ownerTransferStarted;
	private java.util.concurrent.Future<?> chargeRelease;

	PlayerBotSession(Player owner, Player bot, PlayerBotLease lease, int formationSlot, boolean generated) {
		this.owner = owner; this.bot = bot; this.lease = lease; this.formationSlot = formationSlot;
		this.generated = generated;
		recruit = generated && PlayerBotGrowth.giveOnly(bot);
		restorePassives = bot.isDead();
		role = roleFor(bot.getPlayerClass());
		navigation = new PlayerBotNavigation(bot,!autonomous());
		followMotion = new PlayerBotFollowMotion(owner, bot);
		if (world()) {
			areaSkills = true; consumables = true; autoLoot = true; autoGear = true; questing = true;
			PlayerBotHelpObjectives.loaded(bot);
			pvp.rifts.observe(this,System.currentTimeMillis());
			return;
		}
		try {
			applyPreferences(PREFERENCES.load(owner.getAccount().getId(), bot.getObjectId(), role));
			var savedPrefs = PlayerBotMetadata.cached(owner.getAccount().getId(), bot.getObjectId(), "preferences");
			if (savedPrefs != null && savedPrefs.isEmpty()) areaSkills = true;
		}
		catch (java.io.IOException e) { throw new IllegalArgumentException("Cannot load companion settings: " + e.getMessage(), e); }
	}

	public boolean world() { return bot.isWorldBot(); }
	boolean autonomous() { return world() && owner == bot; }
	/** A world resident on loan to a party: it does that job, and personal companion routines stay off. */
	boolean borrowed() { return world() && owner != bot; }
	boolean followsPortal() { return order == Order.FOLLOW || order == Order.PASSIVE; }
	synchronized Order currentOrder() { return order; }
	List<Player> party() {
		if (autonomous() && PlayerBotDredgion.enabled() && PlayerBotDredgion.aboard(bot)) {
			var members = PlayerBotTeams.members(bot);
			return members.isEmpty() ? List.of(bot) : members;
		}
		if (autonomous() && PlayerBotBattlegroundPlay.aboardBasicBg(bot) && PlayerBotBattlegroundPlay.enabledForMap(bot.getWorldId())) {
			var members = PlayerBotTeams.members(bot);
			return members.isEmpty() ? List.of(bot) : members;
		}
		if (autonomous() && PlayerBotDynamicEvents.inEventGroup(bot)) {
			var members = PlayerBotTeams.members(bot);
			return members.isEmpty() ? List.of(bot) : members;
		}
		if (autonomous() && PlayerBotSieges.inSiegeTeam(bot)) {
			var members = PlayerBotTeams.members(bot);
			return members.isEmpty() ? List.of(bot) : members;
		}
		return autonomous() && PlayerBotRoadDuty.publicWarden(bot) && com.aionemu.gameserver.configs.main.PlayerBotWardenConfig.ENABLED
			? PlayerBotWardens.party(bot) : autonomous() && !PlayerBotFindGroup.cooperative(bot) ? List.of(bot) : PlayerBotTeams.members(owner);
	}
	public void requirePrivateCompanion() { if(world())throw new IllegalArgumentException("World bots keep their own progress and equipment; party orders do not transfer ownership."); }
	public Player bot() { return bot; }
	public Player owner() { return owner; }
	public Role combatRole() { return role; }
	public synchronized Map<String, Object> snapshot() {
		return snapshot(true);
	}
	public synchronized Map<String, Object> snapshot(boolean includeItems) {
		Map<String, Object> state = new LinkedHashMap<>();
		state.put("appearanceEnabled", PlayerBotAppearance.enabled());
		state.put("name", bot.getName()); state.put("id", bot.getObjectId()); state.put("level", bot.getLevel());
		state.putAll(PlayerBotSpacing.snapshot(bot,role));
		state.put("playerClass", bot.getPlayerClass().name()); state.put("gender", bot.getGender().name()); state.put("role", role.name()); state.put("order", order.name());
		state.put("health", Math.round(hp(bot))); state.put("mana", Math.round(mp(bot))); long need = bot.getCommonData().getExpNeed(); state.put("xp", need <= 0 ? 100 : (int) Math.min(100, bot.getCommonData().getExpShown() * 100 / need)); state.put("dead", bot.isDead());
		state.put("closing", closing); state.put("status", status); state.put("action", engine.getLastAction());
		state.put("dormant",worldDormant);
		state.put("forcedFollow", forcedFollow());
		state.put("mission", mission == null ? 0 : mission.quest); state.put("missionStatus", mission == null ? "" : mission.status());
		state.put("area", areaSkills); state.put("supplies", consumables); state.put("gear", (generated || world()) && autoGear); state.put("loot", autoLoot); state.put("questing", questing);
		state.put("world",world());state.put("generated",generated);state.put("temporary",generated);state.put("characterType",world() ? "World Bot" : recruit ? "Ticket Recruit" : generated ? "Temporary Bot" : "Player-owned alt");state.put("mistakes",mistakes);
		state.put("build",world() ? "Independent world character" : generated ? PlayerBotTemporary.description(bot) : "Your existing build is preserved");
		state.putAll(PlayerBotQuestSync.snapshot(this));
		state.putAll(PlayerBotOwnedProgression.snapshot(this));
		state.put("chronicle", com.aionemu.gameserver.services.AetherfallBoonService.botChronicleView(bot));
		state.put("focus", PlayerBotFocus.snapshot(this));
		state.put("trade", PlayerBotProfessions.reason(bot));
		if (world()) state.put("hire", PlayerBotHiring.state(owner, bot));
		state.putAll(PlayerBotGearPolicy.snapshot(this));
		var bagCtx = PlayerBotBagCleanup.context(this);
		var bagSummary = PlayerBotBagCleanup.summarize(this, bagCtx);
		state.put("inventoryLimit", bot.getInventory().getLimit());
		state.put("wornCount", bagSummary.wornCount());
		state.put("carriedCount", bagSummary.carriedCount());
		state.put("freeSlots", bagSummary.freeSlots());
		state.put("junkCount", bagSummary.junkCount());
		state.put("junkValue", bagSummary.junkValue());
		state.put("boxCount", bagSummary.boxCount());
		state.put("inventoryLoaded", includeItems);
		if (includeItems) {
			boolean privateCompanion = PlayerBotWarehouse.privateOwner(this);
			var cubeItems = bot.getInventory().getItems();
			Map<Integer, Long> marketPrices = privateCompanion ? com.aionemu.gameserver.services.CentralMarketService.liveUnitPrices(cubeItems) : Map.of();
			var items = new ArrayList<Map<String, Object>>(bagSummary.wornCount() + bagSummary.carriedCount());
			for (var item : bot.getEquipment().getEquippedItems()) {
				long mask = item.getItemTemplate().getItemSlot();
				var base = new LinkedHashMap<String, Object>();
				base.put("id", item.getObjectId()); base.put("itemId", item.getItemId());
				base.put("name", item.getItemTemplate().getName()); base.put("count", item.getItemCount());
				base.put("equipped", true); base.put("bankable", false); base.put("mailable", false);
				base.put("legionStorable", false); base.put("usable", false);
				base.put("sellable", false); base.put("sellPrice", 0L); base.put("junk", false);
				base.put("openable", false); base.put("discardable", false);
				base.put("marketBuyable", false); base.put("marketBuyPrice", 0L);
				base.put("slots", mask == 0 ? List.of() : java.util.Arrays.stream(com.aionemu.gameserver.model.items.ItemSlot.getSlotsFor(mask)).map(Enum::name).toList());
				items.add(PlayerBotItemView.decorate(base, item));
			}
			for (var item : cubeItems) {
				long mask = item.getItemTemplate().getItemSlot();
				boolean sellable = privateCompanion && PlayerBotBagCleanup.sellable(bot, item, bagCtx.sellModifier()) && !bagCtx.savedRefIds().contains(item.getObjectId());
				long sellPrice = sellable ? PlayerBotBagCleanup.stackSellPrice(item, bagCtx.sellModifier()) : 0L;
				boolean junk = sellable && PlayerBotBagCleanup.isJunk(this, item, bagCtx);
				boolean openable = privateCompanion && PlayerBotBagCleanup.openable(bot, item);
				boolean discardable = privateCompanion && PlayerBotBagCleanup.discardable(this, item, bagCtx);
				boolean marketBuyable = privateCompanion && PlayerBotItemTransfer.marketBuyable(this, item);
				long marketUnit = marketPrices.getOrDefault(item.getObjectId(), 0L);
				long marketBuyPrice = marketBuyable && marketUnit > 0 ? PlayerBotItemTransfer.marketBuyTotal(item, marketUnit) : 0L;
				var base = new LinkedHashMap<String, Object>();
				base.put("id", item.getObjectId()); base.put("itemId", item.getItemId());
				base.put("name", item.getItemTemplate().getName()); base.put("count", item.getItemCount());
				base.put("equipped", false); base.put("bankable", PlayerBotWarehouse.bankable(item));
				base.put("mailable", PlayerBotMail.sendable(item)); base.put("legionStorable", PlayerBotLegionStorage.eligible(item));
				base.put("usable", PlayerBotItemUse.usable(bot, item));
				base.put("sellable", sellable); base.put("sellPrice", sellPrice); base.put("junk", junk);
				base.put("openable", openable); base.put("discardable", discardable);
				base.put("marketBuyable", marketBuyable && marketBuyPrice > 0); base.put("marketBuyPrice", marketBuyPrice);
				base.put("slots", mask == 0 ? List.of() : java.util.Arrays.stream(com.aionemu.gameserver.model.items.ItemSlot.getSlotsFor(mask)).map(Enum::name).toList());
				items.add(PlayerBotItemView.decorate(base, item));
			}
			state.put("inventory", PlayerBotAppearance.inventory(this, items));
			PlayerBotWarehouse.snapshot(this, state);
			PlayerBotLegionStorage.snapshot(this, state);
		} else {
			state.put("inventory", List.of());
			state.put("warehouse", List.of());
			state.put("legionStorage", List.of());
		}
		PlayerBotMail.snapshot(this,state);
		state.put("quests", bot.getQuestStateList().getUncompletedQuests().stream().filter(q -> q.getStatus() == com.aionemu.gameserver.questEngine.model.QuestStatus.START || q.getStatus() == com.aionemu.gameserver.questEngine.model.QuestStatus.REWARD)
			.map(q -> PlayerBotQuestJournal.describe(owner, bot, q)).toList());
  state.put("questCoverage",bot.getQuestStateList().getUncompletedQuests().stream().map(q->PlayerBotQuestMetadata.diagnostic(bot,q.getQuestId())).toList());
		return state;
	}
	public boolean isGenerated() { return generated; }
	boolean generated() { return generated; }
	PlayerBotLease lease() { return lease; }
	boolean closing() { return closing; }
	void markClosing() { PlayerBotRecoveryIntent.clear(bot); PlayerBotHeadlessFlight.close(bot); PlayerBotWorldAscension.close(bot); PlayerBotWorldActivities.close(bot); PlayerBotEncounters.close(bot); PlayerBotTrade.close(this); PlayerBotAppearance.close(this); PlayerBotRoadDuty.close(bot); PlayerBotChanter.forget(bot.getObjectId()); closing = true; PlayerBotArbitration.clear(engine); PlayerBotQuestRoutes.close(bot); PlayerBotRevival.close(bot); cancelCharge(); navigation.stop(); pets.release(bot); bot.getObserveController().notifyMoveObservers(); bot.getController().cancelCurrentSkill(null); PlayerBotQuestSync.close(this); }
	private void cancelCharge() { if (chargeRelease != null) { chargeRelease.cancel(false); chargeRelease = null; } }
	void releasePet() { pets.release(bot); }
	int failed() { return ++failures; }
	void resetFailures() { failures = 0; }

	public synchronized void setRole(Role role) { configure(new PlayerBotPreferences.Values(role, areaSkills, consumables, autoGear, autoLoot, questing)); }
	public synchronized void setAreaSkills(boolean enabled) { configure(new PlayerBotPreferences.Values(role, enabled, consumables, autoGear, autoLoot, questing)); }
	public synchronized void setConsumables(boolean enabled) { configure(new PlayerBotPreferences.Values(role, areaSkills, enabled, autoGear, autoLoot, questing)); }
	public synchronized void setAutoGear(boolean enabled) { if(recruit)throw new IllegalArgumentException("A ticket recruit always manages its own equipment, up to its permanent gear rarity."); if(!generated && enabled)throw new IllegalArgumentException("Automatic gear is reserved for Temporary Bots; your alt's build is preserved."); configure(new PlayerBotPreferences.Values(role, areaSkills, consumables, enabled, autoLoot, questing)); nextGearCheck = 0; }
	public synchronized void setAutoLoot(boolean enabled) { configure(new PlayerBotPreferences.Values(role, areaSkills, consumables, autoGear, enabled, questing)); }
	public synchronized void setQuesting(boolean enabled) {
		requirePrivateCompanion();
		configure(new PlayerBotPreferences.Values(role, areaSkills, consumables, autoGear, autoLoot, enabled));
		if (!enabled) { mission = null; questTarget = 0; navigation.stop(); }
	}
	private void configure(PlayerBotPreferences.Values values) {
		if (closing) throw new IllegalArgumentException("Companion is waiting for dismissal/save.");
		if(world()) { applyPreferences(values); return; }
		try { PREFERENCES.save(owner.getAccount().getId(), bot.getObjectId(), values); }
		catch (java.io.IOException e) { throw new IllegalArgumentException("Companion settings could not be saved: " + e.getMessage(), e); }
		applyPreferences(values);
	}
	private void applyPreferences(PlayerBotPreferences.Values values) {
		// Reapplying an unchanged menu value is not a new engine context. In
		// particular it must not discard a pending skill-chain continuation.
		if (role != values.role() || areaSkills != values.area() || consumables != values.supplies()
			|| autoGear != (recruit || values.gear()) || autoLoot != values.loot() || questing != values.questing())
			PlayerBotArbitration.clear(engine);
		role = values.role(); areaSkills = values.area(); consumables = values.supplies(); autoGear = recruit || values.gear(); autoLoot = values.loot();
		questing = values.questing();
	}

	public synchronized List<String> inventory() {
		return java.util.stream.Stream.concat(bot.getEquipment().getEquippedItems().stream(), bot.getInventory().getItems().stream())
			.map(item -> "obj=" + item.getObjectId() + " item=" + item.getItemId() + " x" + item.getItemCount()
				+ (item.isEquipped() ? " equipped " + java.util.Arrays.toString(com.aionemu.gameserver.model.items.ItemSlot.getSlotsFor(item.getEquipmentSlot())) : " cube"))
			.toList();
	}

	public synchronized void equip(int itemId, com.aionemu.gameserver.model.items.ItemSlot slot) {
		requirePrivateCompanion();
		if (bot.isTrading()) throw new IllegalArgumentException("Finish the companion trade before changing its equipment.");
		if (closing || bot.isDead() || bot.isCasting() || bot.getAggroList().stream().findAny().isPresent()) throw new IllegalArgumentException("Equip while the companion is alive and out of combat.");
		var item = bot.getInventory().getItemByObjId(itemId);
		if (item == null) throw new IllegalArgumentException("That object is not in the companion's cube. Use .bot inventory <name>.");
		// The owner asked for this item: bind-on-equip binds directly, as the native 5 s cast
		// cannot run on a companion (see PlayerBotGearPolicy.equip).
		boolean binding = item.getItemTemplate().isSoulBound() && !item.isSoulBound();
		navigation.stop();
		if (binding) { item.setSoulBound(true); com.aionemu.gameserver.services.item.ItemPacketService.updateItemAfterInfoChange(bot, item); }
		if (bot.getEquipment().equipItem(itemId, slot.getSlotIdMask()) == null) {
			if (binding) { item.setSoulBound(false); com.aionemu.gameserver.services.item.ItemPacketService.updateItemAfterInfoChange(bot, item); }
			throw new IllegalArgumentException("That item cannot be equipped in that slot under normal character rules.");
		}
		PlayerBotGearPolicy.manualEquip(this, item);
		nextSkillRefresh = 0;
	}
	/** Swaps the companion's main/sub weapons with its off-hand weapon set (works in combat when not casting/stunned/trading). */
	public synchronized void switchWeapons() {
		requirePrivateCompanion();
		if (closing || bot.isDead() || bot.isCasting() || bot.isTrading())
			throw new IllegalArgumentException("Switch weapons while the companion is alive, idle from casts, and not trading.");
		if (!com.aionemu.gameserver.restrictions.PlayerRestrictions.canChangeEquip(bot))
			throw new IllegalArgumentException("The companion cannot swap weapons in its current state.");
		long offMask = com.aionemu.gameserver.model.items.ItemSlot.MAIN_OFF_HAND.getSlotIdMask()
			| com.aionemu.gameserver.model.items.ItemSlot.SUB_OFF_HAND.getSlotIdMask();
		boolean hasOffhand = bot.getEquipment().getEquippedItems().stream()
			.anyMatch(i -> (i.getEquipmentSlot() & offMask) != 0);
		if (!hasOffhand)
			throw new IllegalArgumentException("Equip a secondary weapon set in the companion's off-hand slots first.");
		bot.getEquipment().switchHands();
		com.aionemu.gameserver.utils.PacketSendUtility.broadcastPacket(bot,
			new com.aionemu.gameserver.network.aion.serverpackets.SM_UPDATE_PLAYER_APPEARANCE(
				bot.getObjectId(), bot.getEquipment().getEquippedForAppearance()), true);
		nextSkillRefresh = 0;
	}
	public synchronized void order(Order value) {
		applyOrder(value, false);
	}
	/** A button press is an explicit withdrawal even when FOLLOW was already selected. */
	public synchronized void command(Order value) {
		if (closing) throw new IllegalArgumentException("Companion is waiting for dismissal/save.");
		Objects.requireNonNull(value, "Companion order");
		if (value == Order.FOLLOW && !autonomous()) {
			PlayerBotRecoveryIntent.clear(bot);
			forcedFollow.request(System.currentTimeMillis());
			if (bot.isTrading()) com.aionemu.gameserver.services.ExchangeService.getInstance().cancelExchange(bot);
			bot.getController().cancelUseItem();
			PlayerBotQuestItems.close(bot);
			bot.getObserveController().notifyMoveObservers();
			if (bot.isLooting()) com.aionemu.gameserver.services.drop.DropService.getInstance().closeDropList(bot, bot.getLootingNpcOid());
			applyOrder(value, true);
			status = "withdrawing and following owner";
		} else applyOrder(value, forcedFollow());
	}
	private void applyOrder(Order value, boolean interrupt) {
		if (closing) throw new IllegalArgumentException("Companion is waiting for dismissal/save.");
		Objects.requireNonNull(value, "Companion order");
		if (value != Order.FOLLOW) { forcedFollow.cancel(); fleeUntil = 0; }
		// An unchanged command must not abort the committed native cast. A
		// repeated FOLLOW still clears an explicit mission/attack when present.
		if (!interrupt && order == value && mission == null && commandedTarget == 0 && !PlayerBotRecall.recalling(this)) return;
		if(followProgress!=null)followProgress.clear();
		PlayerBotArbitration.clear(engine);
		stand();
		order = value; mission = null; commandedTarget = 0; questTarget = 0; nextDecision = 0;
		PlayerBotPartyBehavior.update(this, role, value);
		cancelCharge();
		navigation.stop(); pets.stop(bot); bot.setTarget(null); bot.getController().cancelCurrentSkill(null);
		guardPosition = new PlayerBotNavigation.Point(bot.getX(), bot.getY(), bot.getZ());
	}
	public synchronized void mission(int questId) {
		requirePrivateCompanion();
		if (questId == 0) { command(Order.FOLLOW); return; }
		if (closing || bot.isDead() || owner.isInInstance()) throw new IllegalArgumentException("Assign missions while alive in an open-world map.");
		var assigned = new PlayerBotMission(bot, questId);
		forcedFollow.cancel();
		setQuesting(true); order(Order.FOLLOW); mission = assigned;
	}
	public synchronized void attackSelectedTarget() {
		if (closing) throw new IllegalArgumentException("Companion is waiting for dismissal/save.");
		if (!(owner.getTarget() instanceof Creature npc))
			throw new IllegalArgumentException("Select an enemy for your companions to attack.");
		if (npc.isDead()) throw new IllegalArgumentException("The selected enemy is already dead.");
		if (npc instanceof Npc held && PlayerBotMarks.nativeCcMarked(owner,held))
			throw new IllegalArgumentException("Clear the native sleep mark before attacking that monster.");
		if (!PositionUtil.isInRange(owner, npc, 45))
			throw new IllegalArgumentException("The selected enemy must be within 45m of you.");
		// Validate the requested combat order before committing it. Passive and
		// crowd-control preservation are automatic policy, not invalid targets
		// when the owner explicitly orders an attack on this particular monster.
		if (!validEnemy(npc, List.of(owner, bot), true, true))
			throw new IllegalArgumentException(bot.getName() + " cannot attack that enemy: "
				+ (!PlayerBotTargetEligibility.visible(bot, npc) ? "it is not visible to this companion."
					: order == Order.GUARD && guardPosition != null && PositionUtil.getDistance(npc, guardPosition.x(), guardPosition.y(), guardPosition.z()) > 20
						? "it is outside this companion's guard area. Use Follow first."
						: "it is not an eligible hostile target under the current combat settings."));
		PlayerBotArbitration.clear(engine);
		forcedFollow.cancel();
		fleeUntil = 0;
		if (order == Order.PASSIVE) {
			order = Order.FOLLOW;
			PlayerBotPartyBehavior.update(this, role, order);
		}
		stand();
		commandedTarget = npc.getObjectId(); nextDecision = 0;
	}
	/** Applies a companion command across every selected session so one ineligible/closing companion cannot abort the rest. */
	public static BatchResult applyEach(List<PlayerBotSession> sessions, java.util.function.Consumer<PlayerBotSession> action) {
		int applied = 0, skipped = 0;
		String firstError = null;
		for (var session : sessions) {
			try {
				action.accept(session);
				applied++;
			} catch (IllegalArgumentException e) {
				skipped++;
				if (firstError == null) firstError = e.getMessage();
			}
		}
		if (applied == 0 && firstError != null) throw new IllegalArgumentException(firstError);
		return new BatchResult(applied, skipped, firstError);
	}
	public record BatchResult(int applied, int skipped, String firstError) {
		public String format(String successMessage) {
			return skipped == 0 ? successMessage : successMessage + " (" + skipped + " skipped: " + firstError + ")";
		}
	}
	/** Tank half of PlayerBotMarks.pull: an explicit attack that the tag-and-return logic then shapes. */
	synchronized void pullSelectedTarget(Npc npc) {
		if (closing) throw new IllegalArgumentException("Companion is waiting for dismissal/save.");
		if (!validEnemy(npc, List.of(owner, bot), true, true))
			throw new IllegalArgumentException(bot.getName() + " cannot pull that monster.");
		PlayerBotArbitration.clear(engine);
		forcedFollow.cancel();
		fleeUntil = 0;
		if (order != Order.FOLLOW) { order = Order.FOLLOW; PlayerBotPartyBehavior.update(this, role, order); }
		stand();
		commandedTarget = npc.getObjectId(); nextDecision = 0;
		long now = System.currentTimeMillis();
		if (!autonomous() && now - lastPullCallout >= CALLOUT_PULL_MS) {
			lastPullCallout = now;
			companionCallout("Pulling " + npc.getName() + " back to you.");
		}
	}
	synchronized String setFocusHeal(String targetName) {
		if (closing) throw new IllegalArgumentException("Companion is waiting for dismissal/save.");
		if (targetName == null || targetName.isBlank() || targetName.equalsIgnoreCase("clear")
			|| targetName.equalsIgnoreCase("none") || targetName.equalsIgnoreCase("off")) {
			focusHealTargetId = 0;
			PlayerBotArbitration.clear(engine);
			return "Focus heal cleared.";
		}
		Player chosen = targetName.equalsIgnoreCase("me") ? owner
			: party().stream().filter(p -> p.getName().equalsIgnoreCase(targetName)).findFirst().orElse(null);
		if (chosen == null) throw new IllegalArgumentException("No party member named " + targetName + ".");
		focusHealTargetId = chosen.getObjectId();
		PlayerBotArbitration.clear(engine);
		return "Focus healing " + chosen.getName() + ".";
	}
	synchronized void setHealerDps(boolean enabled) {
		if (closing) throw new IllegalArgumentException("Companion is waiting for dismissal/save.");
		healerDpsOverride = enabled;
		PlayerBotArbitration.clear(engine);
	}
	synchronized void setSaveMana(boolean enabled) {
		if (closing) throw new IllegalArgumentException("Companion is waiting for dismissal/save.");
		saveMana = enabled;
		PlayerBotArbitration.clear(engine);
	}
	synchronized void flee() {
		if (closing) throw new IllegalArgumentException("Companion is waiting for dismissal/save.");
		long now = System.currentTimeMillis();
		fleeUntil = now + 8_000L;
		forcedFollow.request(now);
		PlayerBotRecoveryIntent.clear(bot);
		if (order != Order.FOLLOW) { order = Order.FOLLOW; PlayerBotPartyBehavior.update(this, role, order); }
		PlayerBotArbitration.clear(engine);
		stand();
		mission = null; commandedTarget = 0; questTarget = 0; nextDecision = 0;
		cancelCharge(); navigation.stop(); pets.stop(bot); bot.setTarget(null);
		bot.getController().cancelCurrentSkill(null);
		status = "falling back to owner";
	}
	/** Concise, rate-limited party chat callout for companions only (never autonomous world bots or global chat). */
	private void companionCallout(String text) {
		if (autonomous() || closing || text == null || text.isBlank() || !bot.isSpawned()
			|| owner == null || !owner.isOnline() || !PlayerBotTeams.same(bot, owner)) return;
		var channel = owner.isInAlliance() ? com.aionemu.gameserver.model.ChatType.ALLIANCE : com.aionemu.gameserver.model.ChatType.GROUP;
		for (var member : PlayerBotTeams.members(bot)) {
			if (!member.isPlayerBot() && member.isOnline() && member.isSpawned())
				PacketSendUtility.sendPacket(member, new com.aionemu.gameserver.network.aion.serverpackets.SM_MESSAGE(bot, text, channel));
		}
	}

	synchronized boolean allowsEnemy(Creature npc) {
		return !closing && !forcedFollow() && (autonomous() || bot.getCurrentTeam() != null)
			&& (!worldSleepRequested || settlingEnemy(npc)) && validEnemy(npc, party(), explicitTarget(npc));
	}
	private boolean settlingEnemy(Creature npc){var pet=bot.getSummon();return bot.getTarget()==npc
		|| bot.getAggroList().stream().anyMatch(a->a.getAttacker()==npc && a.getHate()>0)
		|| pet!=null && (pet.getTarget()==npc || pet.getAggroList().stream().anyMatch(a->a.getAttacker()==npc && a.getHate()>0));}

	public synchronized String describe() {
		return bot.getName() + " Lv" + bot.getLevel() + " " + bot.getPlayerClass() + " / " + role + " / " + order
			+ " / " + engine.getState() + " / " + status + " / " + engine.getLastAction()
			+ " / " + Math.round(hp(bot)) + "% HP / AoE " + (areaSkills ? "on" : "off")
			+ " / supplies " + (consumables ? "on" : "off") + " / gear " + (autoGear ? "auto" : "manual")
			+ " / loot " + (autoLoot ? "on" : "off") + " / questing " + (questing ? "on" : "off") + " / " + navigation.status();
	}

	void preparePopulationPlacement() { worldPlanningReason="population placement in progress"; navigation.stop(); pets.stop(bot); PlayerBotArbitration.clear(engine); PlayerBotQuestRoutes.close(bot); PlayerBotWorldActivities.close(bot); bot.setTarget(null); }
	boolean worldExcursion() { return pvp.rifts.inProgress() || PlayerBotSieges.activeParticipant(bot) || PlayerBotAhserion.activeParticipant(bot) || (!com.aionemu.gameserver.configs.main.PlayerBotConfig.WORLD_ONLY_OCCUPIED_MAPS || PlayerBotWorldActivity.occupied(bot)) && PlayerBotProfessions.travelling(bot); }
	boolean riftInProgress() { return pvp.rifts.inProgress(); }
	Npc riftRally() { return pvp.rifts.rally(); }
	/** PvP-1: hand a staged invader its rift; the normal rift walk and native entry follow. */
	boolean inviteRift(Npc rift,long now) { return pvp.rifts.invite(bot,rift,now); }
	boolean riftVisiting(long now) { return pvp.rifts.visiting(now); }
	/** Offscreen moves only: a bot that fell asleep sitting stands before the idle placement guard. */
	void standUp() { stand(); }
	long riftRallyUntil() { return pvp.rifts.rallyUntil(); }
	private volatile long settleQuietSince;
	boolean settlingCombat(){
		if(bot.isDead())return false;
		var pet=bot.getSummon();
		if(bot.getController().isInCombat()){settleQuietSince=0;return true;}
		// Zero-allocation fast path when neither bot nor pet has aggro entries.
		boolean botHasAggro=!aggroEmpty(bot.getAggroList());
		boolean petActive=pet!=null && pet.isSpawned() && !pet.isDead();
		boolean petHasAggro=petActive && !aggroEmpty(pet.getAggroList());
		boolean petAttacking=petActive && pet.getTarget() instanceof Npc enemy && enemy.isSpawned() && !enemy.isDead()
			&& pet.getMode()==com.aionemu.gameserver.model.summons.SummonMode.ATTACK;
		if(!botHasAggro && !petHasAggro && !petAttacking){settleQuietSince=0;return false;}
		// The bot's own aggro list keeps entries after a mob resets; only an
		// attacker that still hates the bot keeps it awake on an empty map.
		boolean hated=botHasAggro && bot.getAggroList().stream().anyMatch(a->a.getHate()>0 && !a.getAttacker().isDead() && a.getAttacker().isSpawned()
			 && a.getAttacker().getWorldId()==bot.getWorldId() && a.getAttacker().getInstanceId()==bot.getInstanceId()
			 && a.getAttacker().getAggroList().isHating(bot))
			|| petAttacking
			|| petHasAggro && pet.getAggroList().stream().anyMatch(a->a.getHate()>0 && !a.getAttacker().isDead() && a.getAttacker().isSpawned());
		if(!hated){settleQuietSince=0;return false;}
		long now=System.currentTimeMillis();if(settleQuietSince==0)settleQuietSince=now;
		return PlayerBotWorldActivity.lingering(now,settleQuietSince);
	}

	/** Stop autonomous admission immediately; native combat, transport and paid work retain completion custody. */
	private boolean worldActivity() {
		if(!endingWorldControl && PlayerBotWorldActivity.allowed(this) || PlayerBotWater.endangered(bot)) {
			if(worldDormant || worldSleepRequested){PlayerBotQuestCraftingDriver.resume(bot);worldDormant=worldSleepRequested=false;nextDecision=0;status="resuming activity on occupied map";}
			return true;
		}
		if(!worldSleepRequested) {
			worldSleepRequested=true;navigation.stop();PlayerBotWorldActivities.close(bot);
		}
		var pet=bot.getSummon();
		if(settlingCombat()){if(worldDormant){PlayerBotQuestCraftingDriver.resume(bot);if(autonomous()){PlayerBotCampSafety.attackedWhileParked(bot.getObjectId());PlayerBotCampSafety.sampleParkedAttack(bot);}}worldDormant=false;status="settling native combat before map dormancy";return true;}
		if(worldDormant) {
			boolean attacked=autonomous() && !bot.isDead() && PlayerBotCampSafety.takeParkedAttack(bot.getObjectId());
			boolean hubs=autonomous() && com.aionemu.gameserver.configs.main.PlayerBotPopulationConfig.CAMP_SAFETY_PARK_IN_HUBS && PlayerBotCampSafety.enabled()
				&& !PlayerBotRoadDuty.wardenCareer(bot) && !PlayerBotRoadDuty.assigned(bot)
				&& !PlayerBotOffscreenTurnIns.talking(bot.getObjectId(),System.currentTimeMillis());
			if(autonomous() && !bot.isDead() && !bot.isInInstance() && (attacked || PlayerBotCampSafety.dormantCheckDue(bot,System.currentTimeMillis())
				&& (hubs?!PlayerBotWorldPlacement.atHub(bot):PlayerBotCampSafety.dangerNow(bot)))) {
				var safe=hubs?PlayerBotWorldPlacement.nearestHub(bot):null;boolean hub=safe!=null;
				if(safe==null)safe=PlayerBotWorldPlacement.nearestSafe(bot,bot.getLevel());
				if(safe!=null && !PlayerBotWorldPlacement.nearHuman(bot.getWorldId(),bot.getX(),bot.getY(),bot.getZ()) && !PlayerBotWorldPlacement.nearHuman(safe.map(),safe.x(),safe.y(),safe.z())) {
					com.aionemu.gameserver.services.teleport.TeleportService.teleportTo(bot,safe.map(),1,safe.x(),safe.y(),safe.z(),bot.getHeading());
					PlayerBotCampSafety.DORMANT_MOVES.incrementAndGet();if(hub)PlayerBotCampSafety.HUB_PARKS.incrementAndGet();
				}else PlayerBotCampSafety.DORMANT_NO_SPOT.incrementAndGet();
			}
			return false;
		}
		status="settling native action before map dormancy";
		if(pet!=null && pet.isSpawned() && !pet.isDead() && pet.isCasting())return false;
		if(PlayerBotHeadlessFlight.tick(bot) || bot.isUsingFlightTransporterOrWindstream())return false;
		if(bot.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController move
			&& (move.traversingHeight() || move.ridingPlatform()))return false;
		if(PlayerBotTrade.tick(this) || bot.isTrading() || bot.isCasting()
			|| bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ITEM_USE)
			|| bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ACTION_ITEM_NPC)
			|| bot.getInteractionTask()!=null && bot.getInteractionTask().isInProgress())return false;
		if(PlayerBotQuestMaterials.flightPending(this)){PlayerBotQuestMaterials.settleFlight(this,navigation);return false;}
		if(PlayerBotQuestObjects.pending(bot)){PlayerBotQuestObjects.tick(this,navigation,false,true);return false;}
		if(bot.isLooting())com.aionemu.gameserver.services.drop.DropService.getInstance().closeDropList(bot,bot.getLootingNpcOid());
		navigation.stop();pets.stop(bot);cancelCharge();PlayerBotArbitration.clear(engine);
		PlayerBotRecoveryIntent.clear(bot);loot.clear();PlayerBotWorldActivities.close(bot);PlayerBotQuestRoutes.close(bot);
		PlayerBotQuestObjects.close(bot);PlayerBotQuestCraftingDriver.suspend(bot);PlayerBotQuestMaterials.close(bot);
		PlayerBotEncounters.close(bot);bot.setTarget(null);questTarget=0;supporting=false;
		// Global residents have a persisted manager revival event even while dormant.
		// Manual world pools retain their original native release before sleep.
		if(bot.isDead() && autonomous() && !PlayerBotPopulationManager.global(bot)){try{com.aionemu.gameserver.services.player.PlayerReviveService.bindRevive(bot);}
			catch(RuntimeException error){org.slf4j.LoggerFactory.getLogger(PlayerBotSession.class).warn("World bot {} could not revive before sleeping",bot.getObjectId(),error);}}
		// A sleeping bot cannot react, and on 7 Nov dormant bots died 56-105 times an hour where monsters reach them.
		// Nobody is on this map, so a hidden move to the nearest safe camp costs nothing visible.
		// Being attacked while parked proves the spot unsafe; the death is counted (and the mark cleared) by the manager.
		boolean attacked=autonomous() && !bot.isDead() && PlayerBotCampSafety.takeParkedAttack(bot.getObjectId());
		// Sleep somewhere safe, as players log off in towns: an own-faction service point (guarded towns and outposts), else the
		// nearest safe camp. Respawns on a grind camp killed sleepers 134 times an hour on 8 Nov. Road careers keep their routes;
		// a bot that just moved beside a reward NPC to hand a quest in stays for the talk.
		boolean hubs=autonomous() && com.aionemu.gameserver.configs.main.PlayerBotPopulationConfig.CAMP_SAFETY_PARK_IN_HUBS && PlayerBotCampSafety.enabled()
			&& !PlayerBotRoadDuty.wardenCareer(bot) && !PlayerBotRoadDuty.assigned(bot)
			&& !PlayerBotOffscreenTurnIns.talking(bot.getObjectId(),System.currentTimeMillis());
		if(autonomous() && !bot.isDead() && !bot.isInInstance() && (attacked || PlayerBotCampSafety.dormantCheckDue(bot,System.currentTimeMillis())
			&& (hubs?!PlayerBotWorldPlacement.atHub(bot):PlayerBotCampSafety.dangerNow(bot)))) {
			var safe=hubs?PlayerBotWorldPlacement.nearestHub(bot):null;boolean hub=safe!=null;
			if(safe==null)safe=PlayerBotWorldPlacement.nearestSafe(bot,bot.getLevel());
			if(safe!=null && !PlayerBotWorldPlacement.nearHuman(bot.getWorldId(),bot.getX(),bot.getY(),bot.getZ()) && !PlayerBotWorldPlacement.nearHuman(safe.map(),safe.x(),safe.y(),safe.z())) {
				com.aionemu.gameserver.services.teleport.TeleportService.teleportTo(bot,safe.map(),1,safe.x(),safe.y(),safe.z(),bot.getHeading());
				PlayerBotCampSafety.DORMANT_MOVES.incrementAndGet();if(hub)PlayerBotCampSafety.HUB_PARKS.incrementAndGet();
			}else PlayerBotCampSafety.DORMANT_NO_SPOT.incrementAndGet();
		}
		worldDormant=true;status="dormant: no human player on this map/instance";
		return false;
	}
	enum TickResult { CONTINUE, DISMISS, REGROUP }

	synchronized TickResult tick() {
		worldPlanningObserved=false;
		PlayerBotRoadDuty.beginTick(bot);
		PlayerBotRoadDuty.syncEventDuty(this,navigation);
		boolean nowInDynamicEvent=autonomous() && com.aionemu.gameserver.services.dynamicevents.DynamicEventService.eventOf(bot)!=null;
		if(nowInDynamicEvent && !wasInDynamicEvent) {
			navigation.stop();navigation.clearRouteFailure();
			PlayerBotBystanders.forget(bot);loot.clear();PlayerBotQuestObjects.close(bot);
			if(bot.getInteractionTask()!=null && bot.getInteractionTask().isInProgress())bot.getObserveController().notifyMoveObservers();
		} else if(!nowInDynamicEvent && wasInDynamicEvent) {
			navigation.stop();navigation.clearRouteFailure();
		}
		wasInDynamicEvent=nowInDynamicEvent;
		if(autonomous())PlayerBotDetailTier.decided(detail());
		TickResult result=null;
		try {
			result=tickActivity();
			return result;
		} finally {
			if(result!=TickResult.REGROUP)finishTick();
		}
	}

	synchronized boolean finishRegroupDecision(boolean resume) {
		try {
			return !resume || tickAfterRecovery(PlayerBotDredgion.aboard(bot), PlayerBotFindGroup.waitingAtEntrance(this));
		} finally {
			finishTick();
		}
	}

	private void finishTick() {
		PlayerBotRoadDuty.finishTick(this);
		if(autonomous() && !worldPlanningObserved)worldPlanningReason="planning paused: "+status;
		PlayerBotActivityChat.observe(this,System.currentTimeMillis());
		if(bot.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController traced && traced.tracing())traced.traceState(diagnosticState());
	}

	private TickResult tickActivity() {
		if (closing) {status="session closing";return TickResult.CONTINUE;}
		if(com.aionemu.gameserver.services.AutoGroupService.getInstance().enterCompanionWithOwner(owner,bot)) {
			navigation.stop();pets.stop(bot);status="following accepted battleground entry";return TickResult.CONTINUE;
		}
		boolean dredgion = PlayerBotDredgion.aboard(bot);
		if (dredgion && bot.isFlying()) bot.getFlyController().endFly(true);
		if (!dredgion && wasInDredgion) PlayerBotDredgion.forget(bot.getObjectId());
		wasInDredgion = dredgion;
		if (dredgion && !bot.isDead() && !PlayerBotDredgion.started(bot)) {
			if (autonomous()) PlayerBotDredgion.forget(bot.getObjectId());
			navigation.stop();
			if (!bot.isCasting()) pets.stop(bot);
		}
		boolean bg = PlayerBotBattlegroundPlay.aboard(bot);
		if (!bg && wasInBg) PlayerBotBattlegroundPlay.forget(bot.getObjectId());
		wasInBg = bg;
		// Native arena ports temporarily despawn the player. A decision in that
		// interval must not dismiss a participant or interfere with the port.
		if (bg && PlayerBotArenas.inArena(bot) && !bot.isSpawned()) {
			long now = System.currentTimeMillis();
			if (arenaTransferStarted == 0) arenaTransferStarted = now;
			if (now - arenaTransferStarted < 5000) {
				status = "waiting for arena placement";
				return TickResult.CONTINUE;
			}
		} else arenaTransferStarted = 0;
		if (bg && bot.isSpawned() && PlayerBotArenas.activeMatch(bot)) {
			// A failed fall must not dismiss the corpse before native arena revive.
			if (bot.isDead()) {
				PlayerBotRevival.ready(bot);
				PlayerBotRecoveryIntent.clear(bot);
				loot.clear(); cancelCharge(); restorePassives = true;
				navigation.stop(); pets.stop(bot);
				status = "waiting for arena resurrection";
				return TickResult.CONTINUE;
			}
			if (PlayerBotArenas.preparing(bot)) {
				PlayerBotArbitration.clear(engine);
				navigation.stop(); pets.stop(bot);
				status = "waiting for arena gates";
				return TickResult.CONTINUE;
			}
		}
		if (bg && !bot.isDead() && !PlayerBotBattlegroundPlay.started(bot)) {
			if (autonomous()) PlayerBotBattlegroundPlay.forget(bot.getObjectId());
			navigation.stop();
			if (!bot.isCasting()) pets.stop(bot);
		}
		if(followProgress!=null && !canRecoverFollow())followProgress.clear();
		if(!worldActivity()){if(worldDormant)PlayerBotProfessions.dormantTurn(this,System.currentTimeMillis());if(worldDormant)PlayerBotCare.background(this,System.currentTimeMillis());if(worldDormant)PlayerBotOffscreenTurnIns.turn(this,System.currentTimeMillis());if(worldDormant)PlayerBotPvpPresence.turn(this,System.currentTimeMillis());return TickResult.CONTINUE;}
		if(autonomous() && PlayerBotPvpPresence.due(this) && !bot.isDead() && !bot.getController().isInCombat() && !bot.isCasting() && !bot.isTrading() && !bot.isLooting()){PlayerBotPvpPresence.turn(this,System.currentTimeMillis());return TickResult.CONTINUE;}
		if(bot.isSpawned() && !bot.isDead())pets.follow(bot,order!=Order.STAY);
		PlayerBotArbitration.context(engine, List.of(owner.getWorldId(), owner.getInstanceId(),
			bot.getWorldId(), bot.getInstanceId(), owner.isSpawned(), bot.isSpawned(), owner.isDead(), bot.isDead(),
			owner.isFlying(), bot.isFlying(), role, order, commandedTarget, mission == null ? 0 : mission.quest,
			PlayerBotWardens.responseTarget(bot),
			PlayerBotTeams.members(owner).stream().map(Player::getObjectId).sorted().toList()));
		if (!autonomous() && !detached() && !owner.isOnline()) return TickResult.DISMISS;
		boolean awaitingEntrance=PlayerBotFindGroup.waitingAtEntrance(this);
		if(awaitingEntrance && !bot.isDead() && !settlingCombat() && !bot.isCasting() && !bot.isTrading() && !bot.isLooting()
			&& bot.getFlightPath()==null && (bot.getInteractionTask()==null || !bot.getInteractionTask().isInProgress())) {
			PlayerBotArbitration.clear(engine);navigation.stop();pets.stop(bot);status="waiting for human at the dungeon entrance";return TickResult.CONTINUE;
		}
		if (PlayerBotHeadlessFlight.tick(bot)) { status="following native flight transport"; return TickResult.CONTINUE; }
		if (bot.isUsingFlightTransporterOrWindstream()) { status="waiting for native scripted flight arrival"; return TickResult.CONTINUE; }
		if(bot.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController platformMover && platformMover.ridingPlatform()) {
			if(!autonomous() && mission==null && (order==Order.FOLLOW || order==Order.PASSIVE)
				&& (forcedFollow() || order==Order.PASSIVE || !partyEngaged())
				&& navigation.resumeCompanionFollow(owner,formationSlot)) {
				status="returning directly to owner";return TickResult.CONTINUE;
			}
			status="travelling on moving platform";return TickResult.CONTINUE;
		}
		if (!autonomous() && bot.isSpawned() && owner.isSpawned()
			&& (forcedFollow() || order==Order.PASSIVE || !partyEngaged()))
			PlayerBotFlight.synchronize(owner, bot, order);
		if(bot.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController heightMover && heightMover.traversingHeight()) {
			status="completing verified jump or descent";return TickResult.CONTINUE;
		}
		// Distance recovery outranks trading, casting, quests and stale movement.
		if (!autonomous() && !detached() && !awaitingEntrance && PlayerBotRecall.automatic(this)) { status="recalling to owner and resuming follow"; return TickResult.CONTINUE; }
		if (PlayerBotTrade.tick(this)) { PlayerBotArbitration.clear(engine); navigation.stop(); pets.stop(bot); status="trading with owner"; return TickResult.CONTINUE; }
		if (!autonomous() && !detached() && !awaitingEntrance && PlayerBotTransfers.follow(this)) { PlayerBotArbitration.clear(engine); navigation.stop(); pets.stop(bot); status="following the complete party map transfer"; return TickResult.CONTINUE; }
		if (bot.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController move && move.hasFailed()) {
			status = "movement failed: dismissing"; return TickResult.DISMISS;
		}
		if (!bot.isSpawned() || bot.getPosition().getMapRegion() == null || !autonomous() && !detached() && (!owner.isOnline()
			|| !PlayerBotTeams.same(owner,bot))) {status="waiting for valid world position or controller";return TickResult.DISMISS;}
		if (!owner.isSpawned() && !detached()) {
			if (ownerTransferStarted == 0) ownerTransferStarted = System.currentTimeMillis();
			status = "waiting for owner map transfer"; navigation.stop(); pets.stop(bot);
			return System.currentTimeMillis() - ownerTransferStarted < 30000 ? TickResult.CONTINUE : TickResult.DISMISS;
		}
		ownerTransferStarted = 0;
		if(PlayerBotWater.endangered(bot)) {
			PlayerBotArbitration.clear(engine);PlayerBotRecoveryIntent.clear(bot);cancelCharge();
			if(bot.isCasting())bot.getController().cancelCurrentSkill(null);
			stand();waterEscape.escape(bot,navigation);status="escaping deep water";return TickResult.CONTINUE;
		}
		waterEscape.safe(bot,navigation);
		PlayerBotWeaponStance.idle(bot,nextDecision);
		if (autonomous() && !worldSleepRequested && !awaitingEntrance && !dredgion && !bg && !wasInDynamicEvent) PlayerBotWorldActivities.maintenance(this);
		if (!autonomous() && PlayerBotRecovery.needsRegroup(this)) return TickResult.REGROUP;
		return tickAfterRecovery(dredgion, awaitingEntrance) ? TickResult.CONTINUE : TickResult.DISMISS;
	}

	private boolean tickAfterRecovery(boolean dredgion, boolean awaitingEntrance) {
		boolean dredgionStrategy = dredgion && PlayerBotDredgion.enabled();
		boolean dredgionPrep = dredgion && !PlayerBotDredgion.started(bot);
		boolean portalChanneling = dredgion && bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ACTION_ITEM_NPC);
		boolean bg = PlayerBotBattlegroundPlay.aboard(bot);
		boolean bgStrategy = bg && PlayerBotBattlegroundPlay.enabledForMap(bot.getWorldId());
		boolean bgPrep = bg && !PlayerBotBattlegroundPlay.started(bot);
		boolean bgChanneling = bg && bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ACTION_ITEM_NPC);
		boolean matchPrep = dredgionPrep || bgPrep;
		boolean anyChanneling = portalChanneling || bgChanneling;
		boolean anyMatch = dredgion || bg;
		if (!PlayerBotRevival.ready(bot)) {
			if (bot.isDead()) {PlayerBotRecoveryIntent.clear(bot);loot.clear();}
			cancelCharge(); restorePassives = true;
			navigation.stop(); pets.stop(bot);
			status = bot.isDead() ? "waiting for resurrection" : "finishing resurrection";
			engine.tick(State.DEAD, List.of(), List.of(), 1);
			return true;
		}
		PlayerBotPartyBehavior.update(this, role, order);
		if (!dredgionPrep && dredgion && !autonomous() && !detached() && !awaitingEntrance && (order==Order.FOLLOW || order==Order.PASSIVE)
			&& PlayerBotTravel.followDredgionPortal(this,navigation)) {
			PlayerBotArbitration.clear(engine);status="following owner through the Dredgion portal";return true;
		}
		if (!autonomous() && !detached() && !awaitingEntrance && PlayerBotTravel.followTeleport(this)) { PlayerBotArbitration.clear(engine); navigation.stop(); status = "following owner teleport or catching up"; return true; }
		boolean inDynamicEvent = autonomous() && com.aionemu.gameserver.services.dynamicevents.DynamicEventService.eventOf(bot) != null;
		PlayerBotWardens.observe(bot);
		if (!inDynamicEvent) PlayerBotBystanders.observe(this); else PlayerBotBystanders.forget(bot);
		List<Player> party = party().stream()
			.filter(p -> p.isPlaying() && p.getWorldId() == bot.getWorldId() && p.getInstanceId() == bot.getInstanceId()).toList();
		List<Player> support = PlayerBotSupport.members(bot,party);
		navigation.record(owner);
		if (!detached() && !awaitingEntrance && (bot.getWorldId() != owner.getWorldId() || bot.getInstanceId() != owner.getInstanceId())) {
			mission = null;
			if (!PlayerBotService.getInstance().relocate(this)) { navigation.stop(); pets.stop(bot); status = "waiting to follow map transfer out of combat"; return true; }
			status = "following map transfer"; return true;
		}
		if (bot.isDead()) {
			cancelCharge();
			restorePassives = true;
			status = "waiting for resurrection";
			navigation.stop(); pets.stop(bot);
			engine.tick(State.DEAD, List.of(), List.of(), 1);
			return true;
		}
		if (restorePassives) {
			for (var learned : bot.getSkillList().getAllSkills()) {
				var template = com.aionemu.gameserver.dataholders.DataManager.SKILL_DATA.getSkillTemplate(learned.getSkillId());
				if (template != null && template.isPassive()) SkillEngine.getInstance().applyEffectDirectly(template, learned.getSkillLevel(), bot, bot);
			}
			restorePassives = false; nextSkillRefresh = 0;
		}
		if (!autonomous() && followMotion != null) followMotion.record();
		// One enemy snapshot drives both combat and following. Like WoW's combat
		// state, following yields only to actual attackers of the party (or an
		// explicit attack), never to Aion's ten-second post-hit combat timer, which
		// left companions standing after every fight while the owner walked away.
		List<Npc> enemies = new ArrayList<>();
		long now = System.currentTimeMillis();
		if (dredgionStrategy && autonomous() && !dredgionPrep) PlayerBotDredgion.prepare(bot, now);
		if ((!autonomous() || dredgionStrategy) && bot.getCastingSkill() != null) {
			var cast = bot.getCastingSkill();
			if (cast != null && cast.getFirstTarget() instanceof Npc held && !PlayerBotMarks.nativeSkillAllowed(owner, held, cast.getSkillTemplate())) {
				cancelCharge(); bot.getController().cancelCurrentSkill(null); nextDecision = 0;
			}
		}
		var pull = autonomous() ? null : PlayerBotMarks.pull(owner, System.currentTimeMillis());
		boolean puller = pull != null && pull.tank == bot.getObjectId();
		activePull = puller ? pull : null;
		if (!matchPrep) bot.getKnownList().forEachNpc(npc -> {
			// While the tank brings a pull back, the others wait at the pull position
			// unless the monster turns on them (WoW PullStrategy).
			if (pull != null && !puller && pull.npc == npc && npc.getTarget() != bot && (bot.getSummon() == null || npc.getTarget() != bot.getSummon())) return;
			if ((!worldSleepRequested || settlingEnemy(npc)) && validEnemy(npc, party, explicitTarget(npc))) enemies.add(npc);
		});
		boolean companionFollow = !matchPrep && !anyChanneling && companionFollowWanted();
		boolean partyFight = !autonomous() && partyEngaged();
		interruptPublicSupport(!enemies.isEmpty());
		// canAttack() is false during a cast too. Shed an optional travel buff
		// before deriving crowd control, otherwise it blocks following as if rooted.
		if (companionFollow && enemies.isEmpty() && bot.isCasting() && bot.canPerformMove()) {
			var cast=bot.getCastingSkill();
			if (cast!=null && !PlayerBotSkills.questTransformation(cast.getSkillTemplate())) {
				var kind=PlayerBotSkills.classify(cast.getSkillTemplate());
				if (kind==SkillKind.BUFF || kind==SkillKind.SUMMON) bot.getController().cancelCurrentSkill(null);
			}
		}
		boolean incapacitated = !bot.canAttack() && !bot.isInState(CreatureState.RESTING)
			&& (!bot.hasStore() || bot.getEffectController().isInAnyAbnormalState(AbnormalState.CANT_ATTACK_STATE));
		// Allow potions/cleanse when merely silenced or rooted (not stunned, slept, feared, or paralyzed).
		boolean softCcOnly = incapacitated && !controlled(bot) && !bot.getEffectController().isInAnyAbnormalState(AbnormalState.ANY_STUN);
		boolean dredgionNoLoot = dredgionStrategy && autonomous();
  if(autoLoot && !inDynamicEvent && !dredgionNoLoot && order!=Order.PASSIVE)loot.refresh(owner,bot,now);else loot.clear();
		PlayerBotCompanionLooks.tick(this);
		if (forcedFollow() && withdrawToOwner(now)) return true;
		PlayerBotGearPolicy.state(this);
		if(!worldSleepRequested)PlayerBotTemporary.tick(this,autoGear);
		if(!worldSleepRequested && !inDynamicEvent && autonomous() && !bot.getController().isInCombat())PlayerBotLoadouts.refreshWorld(this);
		if(!worldSleepRequested)PlayerBotOwnedProgression.tick(this);
		if(!worldSleepRequested && PlayerBotRoadDuty.maintenance(this)){status="recovered assigned road duty";return true;}
		// PB-CUSTOM-APPEARANCE-001 is staged only. Add its tick hook with the
		// complete feature installation, never through an unrelated AI update.
		loot.passRoll(bot);
		if(!autonomous() && (order==Order.FOLLOW || order==Order.PASSIVE)
			&& (order==Order.PASSIVE || enemies.isEmpty())
			&& owner.isInGlidingState() && bot.isInGlidingState()) {
			// Actual leader glide owns movement even when it began over a road.
			// Buffs, gathering and a stale combat/quest action cannot replace it.
			cancelCharge();PlayerBotArbitration.clear(engine);stand();
			navigation.hazards(PlayerBotHazards.visible(bot));
			boolean moving=followOwner();
			status=moving?"gliding with owner":"gliding: awaiting clear route to owner";
			return true;
		}
		if (!world()) PlayerBotPartyCompletion.tick(this);
		boolean questEnabled=!worldSleepRequested && !awaitingEntrance && !anyMatch && !inDynamicEvent && !PlayerBotSieges.activeParticipant(bot) && !PlayerBotAhserion.activeParticipant(bot) && !PlayerBotRoadDuty.onDuty(bot) && questing && com.aionemu.gameserver.configs.main.PlayerBotConfig.QUESTS_ENABLED
			&& (!borrowed() || PlayerBotFindGroup.questRequest(bot));
		PlayerBotQuestSync.tick(this, questEnabled);
		if(!borrowed())PlayerBotCare.observe(this);
		if (mission != null && mission.ended(bot, now)) {
			PacketSendUtility.sendMessage(owner, bot.getName() + ": quest mission ended. Check quest progress in Companions.");
			mission = null; questTarget = 0;
		}
		if (now >= nextSkillRefresh) {
			skills = PlayerBotRotation.rankedSkills(PlayerBotSkills.read(bot)); nextSkillRefresh = now + 10000;
		}
		// Compute visible hazards once per tick and reuse for cast checks, loot, travel, and combat.
		var hazards = PlayerBotHazards.visible(bot);
		navigation.hazards(hazards);
		boolean escapeHazardNow = PlayerBotHazards.risk(new PlayerBotNavigation.Point(bot.getX(), bot.getY(), bot.getZ()), hazards) > 0
			&& order == Order.FOLLOW && bot.canPerformMove();
		var spreadNow = order == Order.FOLLOW && !incapacitated ? PlayerBotCoordination.spread(bot, party, enemies) : null;
		// Early casting / animation-lock handling: check Dark Poeta / Steel Rake, hazard/spread, urgentCleanse,
		// and WoW-style stopcasting before skipping heavy planning scans while cast or lock is active.
		if (bot.isCasting()) {
			if (PlayerBotEncounters.cancelsDisallowedCast(bot.getWorldId())) {
				var cast = bot.getCastingSkill();
				if (cast != null && cast.getFirstTarget() instanceof Npc enemy && bot.isEnemy(enemy)
					&& (!PlayerBotEncounters.allowsSkill(bot, enemy, cast.getSkillTemplate(), 0)
						|| !safeAreaTemplate(cast.getSkillTemplate(), enemy, enemies, bot))) {
					cancelCharge(); bot.getController().cancelCurrentSkill(null); nextDecision = 0;
				}
			}
			if ((escapeHazardNow || spreadNow != null) && bot.isCasting()) {
				var casting = bot.getCastingSkill();
				var kind = casting == null ? null : PlayerBotSkills.classify(casting.getSkillTemplate());
				if (casting != null && (kind == SkillKind.DAMAGE || kind == SkillKind.CONTROL || kind == SkillKind.TAUNT || kind == SkillKind.DEPLOY || kind == SkillKind.MOBILITY || casting.getSkillTemplate().isCharge())) {
					cancelCharge(); bot.getController().cancelCurrentSkill(null); nextDecision = 0;
				}
			}
			if (bot.isCasting() && order != Order.PASSIVE && !incapacitated) {
				var cast = bot.getCastingSkill();
				var kind = cast == null ? null : PlayerBotSkills.classify(cast.getSkillTemplate());
				if (kind == SkillKind.DAMAGE || kind == SkillKind.CONTROL || kind == SkillKind.TAUNT || kind == SkillKind.DEPLOY) {
					var rescue = PlayerBotHealing.urgentCleanse(bot, skills, support);
					if (rescue != null && bot.getCastingSkill() == cast) { cancelCharge(); bot.getController().cancelCurrentSkill(null); nextDecision = 0; }
				}
			}
			if (bot.isCasting() && order != Order.PASSIVE && !incapacitated) {
				checkStopCast(now, enemies, support);
			}
			if (bot.isCasting()) return true;
		}
		if (now < nextDecision) {
			if (escapeHazardNow || spreadNow != null) nextDecision = 0;
			else if (!(companionFollow && !incapacitated && enemies.isEmpty() && !bot.isTrading() && !bot.isLooting())) return true;
		}
		if (!inDynamicEvent) pvp.rifts.observe(this,now);
		boolean wasPvp=pvp.active();
		boolean siegePvp=autonomous() && (PlayerBotSieges.inActiveSiegeCombat(bot) || PlayerBotAhserion.inCombat(bot));
		boolean dredgionPvp=dredgionStrategy && !dredgionPrep && !portalChanneling && (autonomous() || order!=Order.PASSIVE && order!=Order.STAY);
		boolean bgPvp=bgStrategy && !bgPrep && !bgChanneling && (autonomous() || order!=Order.PASSIVE && order!=Order.STAY);
		Creature opponent=matchPrep || anyChanneling ? null : pvp.choose(party,order,commandedTarget,!worldSleepRequested && !inDynamicEvent && (enemies.isEmpty() || siegePvp || dredgionPvp || bgPvp)
			&& (!dredgionStrategy || !autonomous() || !PlayerBotDredgion.bypassingContest(bot,now))
			&& (autonomous() || !PlayerBotFocus.pvp(this) || order==Order.FOLLOW && !owner.getMoveController().isInMove()
			 && mission==null && (!bot.isInInstance() || dredgionStrategy || bgStrategy) && !PlayerBotHelpObjectives.committed(bot))
			&& (siegePvp || dredgionPvp || bgPvp || !bot.getController().isInCombat()) && !bot.isTrading() && !bot.isLooting()
			&& (bot.getInteractionTask()==null || !bot.getInteractionTask().isInProgress())
			&& !loot.pending() && (siegePvp ? hp(bot)>=55 : dredgionPvp || bgPvp ? hp(bot)>=40 : party.stream().noneMatch(p->!p.isDead() && hp(p)<55)),now);
		if(opponent!=null) return pvpCombat(opponent,party,support,enemies,now);
		if(wasPvp){pets.stop(bot);navigation.stop();PlayerBotArbitration.clear(engine);if(bot.getTarget() instanceof Creature c && PlayerBotPvp.playerOwned(c) && bot.isEnemy(c))bot.setTarget(null);}
  // Companion support is party-only; independent actors retain bounded public aid.
  PlayerBotRecoveryIntent.update(bot,!enemies.isEmpty(),!autonomous() && owner.getMoveController().isInMove());
  boolean supportNeeded=false,urgentSupport=false,dredgionUrgentSupport=false;
  if(!bot.isCasting() && order!=Order.PASSIVE)for(var entry:skills) {
   if(entry.kind()!=SkillKind.HEAL && entry.kind()!=SkillKind.CLEANSE && entry.kind()!=SkillKind.MANA && entry.kind()!=SkillKind.RESURRECT && entry.kind()!=SkillKind.DEFENSE)continue;
   if(bot.isSkillDisabled(entry.template()) || !PlayerBotSkills.chainAvailable(bot,entry))continue;
   var recipient=recipient(entry,support,null,!enemies.isEmpty());
   if(recipient!=null){
    double urgency=priority(entry,recipient,!enemies.isEmpty(),support);
    if(urgency>0) {
     supportNeeded=true;
     if((entry.kind()==SkillKind.HEAL || entry.kind()==SkillKind.CLEANSE) && urgency>=MOVE
      || entry.kind()==SkillKind.RESURRECT)dredgionUrgentSupport=true;
    }
    if(urgency>=MOVE){urgentSupport=true;if(!dredgionStrategy || dredgionUrgentSupport)break;}
   }
  }
  if(!supportNeeded && consumables && !incapacitated && !bot.isCasting() && order!=Order.PASSIVE
   && PlayerBotSupplies.resurrectionStoneTarget(bot,support,!enemies.isEmpty())!=null) {
   supportNeeded=true;urgentSupport=true;dredgionUrgentSupport=true;
  }
  if(!bot.isCasting())supporting=supportNeeded;
  // Donor DropTarget/LootNonCombat flow runs before optional autonomous travel,
  // food/grind/quest selection. Real attackers and urgent native aid retain custody.
  var lootHazards=hazards;
  // Discover companion loot before either formation early return. A stationary
  // owner's nearby earned corpse owns approach/collection until it is invalid.
  Npc companionCorpse = !autonomous() && companionLootAllowed() && enemies.isEmpty() && !incapacitated
   && !supportNeeded && !bot.isCasting() && !bot.isTrading() && !bot.isLooting()
   && !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ITEM_USE)
   && !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ACTION_ITEM_NPC)
   && (bot.getInteractionTask()==null || !bot.getInteractionTask().isInProgress())
   && !PlayerBotQuestObjects.pending(bot) && !PlayerBotQuestMaterials.flightPending(this)
   && PlayerBotHazards.risk(new PlayerBotNavigation.Point(bot.getX(),bot.getY(),bot.getZ()),lootHazards)==0
   ? loot.choose(owner,bot) : null;
  if(companionCorpse!=null && !PositionUtil.isInRange(bot,companionCorpse,PlayerBotLoot.LOOT_DISTANCE,false))companionCorpse=null;
  boolean lootingNearOwner=companionCorpse!=null;
  if(lootingNearOwner) {
   companionFollow=false;
   if(followMotion!=null && followMotion.attached()) {
    bot.getMoveController().abortMove();navigation.stop();
   }
  }
  // A committed quest errand owns the walk while the owner stands still. It ends when
  // the owner moves or fights, or when the objective finishes or stops progressing.
  boolean questErrand=!lootingNearOwner && !autonomous() && mission==null && order==Order.FOLLOW && !forcedFollow()
   && enemies.isEmpty() && PlayerBotQuestObjectives.errand(this);
  if(questErrand) {
   companionFollow=false;
   if(followMotion!=null && followMotion.attached()) {
    bot.getMoveController().abortMove();navigation.stop();
   }
  }
  boolean onWardenDuty = autonomous() && PlayerBotRoadDuty.publicWarden(bot);
  boolean wardenHelping = onWardenDuty && PlayerBotWardens.responding(bot);
  if(autonomous() && autoLoot && !inDynamicEvent && !wardenHelping && order!=Order.PASSIVE && !worldSleepRequested && enemies.isEmpty() && !incapacitated
   && !supportNeeded && hp(bot)>=25 && !bot.isFlying() && !bot.isCasting() && now>=nextDecision
   && !bot.isTrading() && !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ITEM_USE)
   && !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ACTION_ITEM_NPC)
   && (bot.getInteractionTask()==null || !bot.getInteractionTask().isInProgress())
   && !PlayerBotQuestObjects.pending(bot) && !PlayerBotQuestMaterials.flightPending(this)
   && PlayerBotHazards.risk(new PlayerBotNavigation.Point(bot.getX(),bot.getY(),bot.getZ()),lootHazards)==0
   && loot.pending()){
   var lootPlan=new PlayerBotStrategyComposition.Plan(State.NON_COMBAT);
   addLootTriggers(lootPlan.triggers("loot",State.NON_COMBAT),now);
   if(runDecision(lootPlan,true,false,0)){status="looting earned drops";return true;}
  }
		boolean materialFlight=PlayerBotQuestMaterials.flightPending(this);
		boolean questCommitmentSafe = questing && !partyFight && !lootingNearOwner && !supportNeeded && order == Order.FOLLOW && !incapacitated && !owner.isDead()
			&& !(!autonomous() && owner.getMoveController().isInMove())
			&& !owner.isFlying() && !bot.isFlying() && !PlayerBotQuestSync.returning(this) && !bot.isCasting()
			&& !owner.getController().isInCombat() && !bot.getController().isInCombat() && party.stream().allMatch(p -> p.getAggroList().stream().findAny().isEmpty())
			&& !shouldRest(hp(bot), mp(bot), PlayerBotRecoveryIntent.active(bot), !enemies.isEmpty(), false, PositionUtil.getDistance(bot, owner));
		if ((generated || world()) && !dredgion && !inDynamicEvent && !onWardenDuty && !PlayerBotSieges.activeParticipant(bot) && !PlayerBotAhserion.activeParticipant(bot) && now >= nextRewardCheck && !bg && enemies.isEmpty() && !partyFight && !supportNeeded && !incapacitated && !worldSleepRequested
			&& !owner.isDead() && !owner.getController().isInCombat() && !owner.getMoveController().isInMove()
			&& party.stream().allMatch(p -> !p.getController().isInCombat() && p.getAggroList().stream().findAny().isEmpty())
			&& !bot.getMoveController().isInMove() && !bot.isCasting() && !bot.isLooting() && !loot.pending() && !pvp.rifts.inProgress()) {
			nextRewardCheck = now + 60000;
			if(PlayerBotPass.idle(this)){nextRewardCheck=now+2000;status="collecting own rewards while idle";return true;}
			if(autonomous()){
				PlayerBotService.getInstance().queueBackgroundMarket(this);
			} else if(PlayerBotMarket.idle(this)){nextRewardCheck=now+5100;status="trading on Central Market with its own funds";return true;}
		}
		boolean questActionsAllowed = questEnabled && questCommitmentSafe && !inDynamicEvent && !onWardenDuty && !(autonomous() && loot.pending());
		// Observe admitted native object work before travel or another action can
		// replace its task. Feature switches stop admission, not earned completion.
		if (!inDynamicEvent && PlayerBotQuestObjects.pending(bot) && PlayerBotQuestObjects.tick(this,navigation,questActionsAllowed,questCommitmentSafe)) { PlayerBotWorldActivities.interacting(bot);status="finishing native quest object";return true; }
		var travelHazards = hazards;
		if(autonomous() && !inDynamicEvent && !PlayerBotRoadDuty.assigned(bot) && !loot.pending() && !worldSleepRequested && order==Order.FOLLOW && enemies.isEmpty() && !supportNeeded && !incapacitated
			&& !materialFlight && !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ITEM_USE)
			&& !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ACTION_ITEM_NPC)
			&& PlayerBotFieldCombat.ready(hp(bot),mp(bot),PlayerBotRecoveryIntent.active(bot))
			&& pvp.rifts.tick(this,navigation,now)) {
			PlayerBotArbitration.clear(engine);status="travelling through an open faction rift";return true;
		}
		// PvP-6: a bot that chose to challenge someone walks up to them before asking (no requests through walls).
		if(autonomous() && !inDynamicEvent && !PlayerBotRoadDuty.assigned(bot) && !loot.pending() && !worldSleepRequested && order==Order.FOLLOW && enemies.isEmpty() && !supportNeeded && !incapacitated
			&& !materialFlight && !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ITEM_USE)
			&& !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ACTION_ITEM_NPC)
			&& PlayerBotDuels.approach(this,navigation,now)) {
			PlayerBotArbitration.clear(engine);status=PlayerBotDuels.asking(bot)?"waiting for a duel answer":"walking over to ask for a duel";return true;
		}
		// Live opponents have already had priority. Idle Dredgion bots refresh speed/combat consumables, then advance objectives.
		if(dredgionStrategy && !dredgionPrep && !portalChanneling && autonomous() && consumables && !worldSleepRequested && order==Order.FOLLOW && enemies.isEmpty() && !dredgionUrgentSupport && !incapacitated
			&& !bot.isCasting() && !bot.isTrading() && !bot.isLooting()
			&& !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ITEM_USE)
			&& !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ACTION_ITEM_NPC)
			&& now>=nextDecision && now>=nextDredgionBuffCheck) {
			nextDredgionBuffCheck=now+3000;
			for(var item:PlayerBotSupplies.candidates(bot,false)) {
				if(PlayerBotSupplies.use(bot,item,false)) {
					nextDecision=now+600;nextDredgionBuffCheck=now+1200;
					PlayerBotArbitration.clear(engine);status="applying Dredgion consumable buff";return true;
				}
			}
		}
		if(dredgionStrategy && !dredgionPrep && !portalChanneling && autonomous() && !loot.pending() && !worldSleepRequested && order==Order.FOLLOW && enemies.isEmpty() && !dredgionUrgentSupport && !incapacitated
			&& !materialFlight && !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ITEM_USE)
			&& !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ACTION_ITEM_NPC)
			&& PlayerBotDredgion.ready(bot)) {
			Player guide = PlayerBotDredgion.hasHumanObjective(bot) ? null : PlayerBotDredgionParty.guide(bot);
			if (guide != null && PlayerBotTravel.followDredgionPortal(guide,bot,navigation)) {
				PlayerBotArbitration.clear(engine);status="following the Dredgion party through a portal";return true;
			}
			if (guide != null && PlayerBotDredgionParty.walkingWith(bot,guide)
				&& (navigation.approach(guide, 8) || !navigation.routeFailed() && PositionUtil.isInRange(bot, guide, 8))) {
				PlayerBotArbitration.clear(engine);status="moving with the Dredgion party";return true;
			}
			if (PlayerBotDredgion.travel(this,navigation,now)) {
				PlayerBotArbitration.clear(engine);status="heading for a Dredgion objective";return true;
			}
			if (PlayerBotDredgion.fallbackStep(this,navigation,now)) {
				PlayerBotArbitration.clear(engine);status="advancing in Dredgion";return true;
			}
		}
		// PvP-3: the other battlegrounds, one travel step each (an action-item use in progress keeps its own task).
		if(autonomous() && !matchPrep && !inDynamicEvent && !PlayerBotRoadDuty.onDuty(bot) && !loot.pending() && !worldSleepRequested && order==Order.FOLLOW && enemies.isEmpty() && !supportNeeded && !incapacitated
			&& !materialFlight && !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ITEM_USE)
			&& PlayerBotBattlegroundPlay.ready(bot)
			&& PlayerBotKamar.travel(this,navigation,now)) {
			PlayerBotArbitration.clear(engine);status="heading for a Kamar objective";return true;
		}
		if(autonomous() && !matchPrep && !inDynamicEvent && !PlayerBotRoadDuty.onDuty(bot) && !loot.pending() && !worldSleepRequested && order==Order.FOLLOW && enemies.isEmpty() && !supportNeeded && !incapacitated
			&& !materialFlight && !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ITEM_USE)
			&& PlayerBotBattlegroundPlay.ready(bot)
			&& PlayerBotOphidanBridge.travel(this,navigation,now)) {
			PlayerBotArbitration.clear(engine);status="heading for an Ophidan Bridge objective";return true;
		}
		if(autonomous() && !matchPrep && !inDynamicEvent && !PlayerBotRoadDuty.onDuty(bot) && !loot.pending() && !worldSleepRequested && order==Order.FOLLOW && enemies.isEmpty() && !supportNeeded && !incapacitated
			&& !materialFlight && !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ITEM_USE)
			&& PlayerBotBattlegroundPlay.ready(bot)
			&& PlayerBotIronWall.travel(this,navigation,now)) {
			PlayerBotArbitration.clear(engine);status="heading for an Iron Wall objective";return true;
		}
		if(autonomous() && !matchPrep && !inDynamicEvent && !PlayerBotRoadDuty.onDuty(bot) && !loot.pending() && !worldSleepRequested && order==Order.FOLLOW && enemies.isEmpty() && !supportNeeded && !incapacitated
			&& !materialFlight && !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ITEM_USE)
			&& PlayerBotBattlegroundPlay.ready(bot)
			&& PlayerBotIdgelDome.travel(this,navigation,now)) {
			PlayerBotArbitration.clear(engine);status="heading for an Idgel Dome objective";return true;
		}
		// PvP-4: arenas, their own travel step.
		if(autonomous() && !matchPrep && !inDynamicEvent && !PlayerBotRoadDuty.onDuty(bot) && !loot.pending() && !worldSleepRequested && order==Order.FOLLOW && enemies.isEmpty() && !supportNeeded && !incapacitated
			&& !materialFlight && !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ITEM_USE)
			&& PlayerBotBattlegroundPlay.ready(bot)
			&& PlayerBotArenas.travel(this,navigation,now)) {
			PlayerBotArbitration.clear(engine);status="heading for an arena objective";return true;
		}
		// PvP-5: separate travel steps per mode, ahead of open-world seeking so running sieges keep priority.
		if(autonomous() && !inDynamicEvent && !PlayerBotRoadDuty.assigned(bot) && !loot.pending() && !worldSleepRequested && order==Order.FOLLOW && enemies.isEmpty() && !supportNeeded && !incapacitated
			&& !materialFlight && !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ITEM_USE)
			&& !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ACTION_ITEM_NPC)
			&& !PlayerBotFindGroup.committed(bot)
			&& PlayerBotFieldCombat.ready(hp(bot),mp(bot),PlayerBotRecoveryIntent.active(bot))
			&& PlayerBotSieges.travel(this,navigation,now)) {
			PlayerBotArbitration.clear(engine);status="joining a running siege";return true;
		}
		if(autonomous() && !inDynamicEvent && !PlayerBotRoadDuty.assigned(bot) && !loot.pending() && !worldSleepRequested && order==Order.FOLLOW && enemies.isEmpty() && !supportNeeded && !incapacitated
			&& !materialFlight && !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ITEM_USE)
			&& !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ACTION_ITEM_NPC)
			&& !PlayerBotFindGroup.committed(bot)
			&& PlayerBotFieldCombat.ready(hp(bot),mp(bot),PlayerBotRecoveryIntent.active(bot))
			&& PlayerBotAhserion.travel(this,navigation,now)) {
			PlayerBotArbitration.clear(engine);status="fighting in Ahserion's Flight";return true;
		}
		// PvP-1: PVP-leaning bots on shared maps and rift visitors walk toward enemies; the guards match the rift trip.
		if(!dredgionStrategy && !matchPrep && autonomous() && !inDynamicEvent && (!PlayerBotRoadDuty.assigned(bot) || bgStrategy) && !loot.pending() && !worldSleepRequested && order==Order.FOLLOW && enemies.isEmpty() && !supportNeeded && !incapacitated
			&& !materialFlight && !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ITEM_USE)
			&& !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ACTION_ITEM_NPC)
			&& (!PlayerBotFindGroup.committed(bot) || bot.isInInstance())
			&& (bgStrategy ? PlayerBotBattlegroundPlay.ready(bot) : PlayerBotFieldCombat.ready(hp(bot),mp(bot),PlayerBotRecoveryIntent.active(bot)))
			&& pvp.seek.tick(this,navigation,now)) {
			PlayerBotArbitration.clear(engine);status="seeking enemy players";return true;
		}
		if(bgStrategy && !matchPrep && !anyChanneling && autonomous() && PlayerBotBattlegroundPlay.isArenaMap(bot.getWorldId())
			&& !inDynamicEvent && !PlayerBotRoadDuty.onDuty(bot) && !loot.pending() && !worldSleepRequested && order==Order.FOLLOW && enemies.isEmpty() && !supportNeeded && !incapacitated
			&& !materialFlight && !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ITEM_USE)
			&& PlayerBotBattlegroundPlay.ready(bot)
			&& PlayerBotBattlegroundPlay.arenaFallbackTravel(this,navigation,now)) {
			PlayerBotArbitration.clear(engine);status="heading for an arena objective";return true;
		}
		if(autonomous() && !inDynamicEvent && !PlayerBotRoadDuty.assigned(bot) && !loot.pending() && !worldSleepRequested && order==Order.FOLLOW && enemies.isEmpty() && !supportNeeded && !incapacitated
			&& !materialFlight && !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ITEM_USE)
			&& !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ACTION_ITEM_NPC)
			&& !PlayerBotFindGroup.committed(bot)
			&& PlayerBotFieldCombat.ready(hp(bot),mp(bot),PlayerBotRecoveryIntent.active(bot))
			&& PlayerBotBases.travel(this,navigation,now)) {
			PlayerBotArbitration.clear(engine);status="heading to an enemy-held base";return true;
		}
		// Social grouping owns only safe, optional travel. Native combat, support,
		// hazards and in-progress item/quest work retain their existing custody.
		if(autonomous() && !dredgion && !inDynamicEvent && !loot.pending() && !worldSleepRequested && enemies.isEmpty() && !supportNeeded && !materialFlight && !incapacitated
		 && !bot.isCasting() && !bot.isTrading() && !bot.isLooting() && bot.canPerformMove()
		 && !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ITEM_USE)
		 && !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ACTION_ITEM_NPC)
		 && (bot.getInteractionTask()==null || !bot.getInteractionTask().isInProgress())
		 && PlayerBotHazards.risk(new PlayerBotNavigation.Point(bot.getX(),bot.getY(),bot.getZ()),travelHazards)==0
		 && PlayerBotFieldCombat.ready(hp(bot),mp(bot),PlayerBotRecoveryIntent.active(bot))
		 && PlayerBotFindGroup.travel(this,navigation)) {
		 PlayerBotArbitration.clear(engine);status="gathering with Find Group party";return true;
		}
		// Party control takes precedence over optional independent planning.
		// Native interactions already in progress, combat and urgent aid retain custody.
		if (companionFollow && !incapacitated && enemies.isEmpty()
			&& !urgentSupport && !materialFlight && !bot.isCasting() && !bot.isTrading() && !bot.isLooting()
			&& !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ITEM_USE)
			&& !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ACTION_ITEM_NPC)
			&& (bot.getInteractionTask()==null || !bot.getInteractionTask().isInProgress())
			&& PlayerBotHazards.risk(new PlayerBotNavigation.Point(bot.getX(),bot.getY(),bot.getZ()),travelHazards)==0) {
			cancelCharge();PlayerBotArbitration.clear(engine);stand();
			pets.tick(bot,null,true,order!=Order.PASSIVE,false);
			boolean moved=followOwner();
			status=moved?"travelling in assigned formation":"awaiting clear formation route";
			return true;
		}
		// Intent must not depend on the low-priority travel action winning arbitration.
		// Keep native completion/combat custody, but run the existing paced planner even
		// when local quests, buffs or an available grind target win the next action.
		if(autonomous() && !anyMatch) {
			if(!inDynamicEvent && !PlayerBotSieges.activeParticipant(bot) && !materialFlight && bot.isFlying() && !bot.isCasting())
				PlayerBotSieges.landAfterSiege(bot);
			worldPlanningObserved=true;
			worldPlanningReason=worldSleepRequested?"planning paused: settling before map dormancy"
			 :inDynamicEvent?"planning paused: participating in dynamic event"
			 :PlayerBotSieges.activeParticipant(bot)?"planning paused: siege duty"
			 :PlayerBotAhserion.activeParticipant(bot)?"planning paused: Ahserion raid"
			 :PlayerBotRoadDuty.onDuty(bot)?PlayerBotRoadDuty.planningReason(bot)
			 :order!=Order.FOLLOW?"planning paused: explicit order"
			 :!enemies.isEmpty()?"planning paused: combat"
			 :supportNeeded?"planning paused: native support"
			 :loot.pending() || bot.isLooting()?"planning paused: earned loot"
			 :materialFlight?"planning paused: quest material flight"
			 :bot.isCasting()?"planning paused: casting"
			 :bot.isTrading()?"planning paused: trading"
			 :bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ITEM_USE)?"planning paused: item use"
			 :bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ACTION_ITEM_NPC) || bot.getInteractionTask()!=null && bot.getInteractionTask().isInProgress()?"planning paused: native interaction"
			 :incapacitated || !bot.canPerformMove()?"planning paused: movement restricted"
			 :bot.isFlying()?"planning paused: native flight"
			 :!PlayerBotFieldCombat.ready(hp(bot),mp(bot),PlayerBotRecoveryIntent.active(bot))?"planning paused: recovering health or mana":null;
			if(worldPlanningReason==null){if(!PlayerBotProfessions.holding(this,now))PlayerBotWorldActivities.prepare(bot,navigation);PlayerBotProfessions.plan(this,now);PlayerBotProfessions.offer(this,navigation,now);}
		}
		if (autonomous() && !anyMatch && worldPlanningReason==null && PlayerBotService.getInstance().placePopulation(this)) { status="entering a level-appropriate population destination"; return true; }
		if (autonomous() && !anyMatch && !inDynamicEvent && !onWardenDuty && !loot.pending() && !worldSleepRequested && !materialFlight && enemies.isEmpty() && !supportNeeded && !bot.isCasting() && !incapacitated && PlayerBotFieldCombat.ready(hp(bot),mp(bot),PlayerBotRecoveryIntent.active(bot)) && PlayerBotWorldAscension.tick(this,navigation)) { status="advancing native Ascension quest"; return true; }
		// NPC interaction keeps native combat restrictions. Choosing the next
		// field fight does not wait for that ten-second post-attack timer.
		boolean fieldPullAllowed = !anyMatch && !supportNeeded && fieldPullAllowed();
		PlayerBotQuestObjectives.prepare(this,questActionsAllowed && enemies.isEmpty() && !(!autonomous() && owner.getMoveController().isInMove()),mission!=null);
		if (PlayerBotQuestItems.finish(owner,bot,questEnabled && !inDynamicEvent && !onWardenDuty && !(autonomous() && loot.pending()) && order==Order.FOLLOW && !incapacitated && !bot.isCasting())) { status="advancing an owned item quest"; return true; }
		if (enemies.isEmpty() && PlayerBotQuestActions.tickObjects(this,navigation,questActionsAllowed)) { status="using a native quest trigger"; return true; }
		if (enemies.isEmpty() && PlayerBotQuestConversations.tick(this,navigation,questActionsAllowed)) { status="advancing an intermediate quest conversation"; return true; }
		var questJob = enemies.isEmpty() && questActionsAllowed ? quests.choose(owner, bot) : null;
		if (PlayerBotQuestObjects.tick(this, navigation, questActionsAllowed && questJob == null)) { PlayerBotWorldActivities.interacting(bot);status = "collecting quest object"; return true; }
		if (enemies.isEmpty() && questActionsAllowed && mission != null) questJob = quests.missionReward(owner, bot, mission.quest);
		if(!enemies.isEmpty() || bot.isLooting())PlayerBotWorldActivities.interacting(bot);
		Npc fieldPull = null;
		if (enemies.isEmpty()) {
			questTarget = 0;
			if (!inDynamicEvent && !onWardenDuty && (questActionsAllowed || fieldPullAllowed) && questJob == null && PlayerBotFieldCombat.ready(hp(bot),mp(bot),PlayerBotRecoveryIntent.active(bot))) {
				Npc objective = questActionsAllowed ? borrowed() ? quests.hunt(owner,bot,PlayerBotFindGroup.requestedQuest(bot)) : mission == null ? quests.hunt(owner, bot) : quests.hunt(owner, bot, mission.quest) : null;
				if (objective == null && autonomous() && com.aionemu.gameserver.configs.main.PlayerBotConfig.QUESTS_ENABLED
				 && com.aionemu.gameserver.configs.main.PlayerBotConfig.QUEST_MATERIALS) objective = PlayerBotWorldActivities.materialHunt(this);
				if (objective == null && autonomous() && !PlayerBotRoadDuty.onDuty(bot)) objective = PlayerBotWorldActivities.grind(bot);
				if (objective != null) {
					if (autonomous()) {
						if (fieldPullAllowed && validEnemy(objective, party, true)) fieldPull = objective;
					} else {
						questTarget = objective.getObjectId();
						if (validEnemy(objective, party, true)) enemies.add(objective); else questTarget = 0;
					}
				}
			}
		}
		Npc target = chooseTarget(enemies, party);
  if(autonomous() && PlayerBotSieges.activeParticipant(bot)){
   PlayerBotSieges.tickSiegeWeapon(bot,target,now);
   if(PlayerBotSieges.landForCombat(bot,target)){status="repositioning in flight for siege combat";return true;}
  }
  if(autoLoot && !dredgionNoLoot && target!=null)loot.track(target,now);
		enemyCount = enemies.size();
		// Loose enemies: in the fight, not on this tank, not held by crowd control.
		looseEnemies = role != Role.TANK || !com.aionemu.gameserver.configs.main.PlayerBotConfig.TANK_AREA_THREAT ? 0 : (int) enemies.stream().filter(n -> n.getTarget() != bot && !controlled(n)
			&& !PlayerBotMarks.leaveAlone(owner, n, enemyCount, now) && party.stream().anyMatch(p -> n.getAggroList().isHating(p))).count();
		rangedPullReady = activePull != null && skills.stream().anyMatch(e -> (e.kind() == SkillKind.DAMAGE || e.kind() == SkillKind.TAUNT)
			&& e.range() >= com.aionemu.gameserver.configs.main.PlayerBotConfig.TANK_PULL_RANGE && PlayerBotSorcerer.singleTarget(e.template()) && !bot.isSkillDisabled(e.template()));
		PlayerBotSpacing.observe(bot,target,now);
		withholdDamage = threat.hold(bot, role, target, party, now);
		if(PlayerBotEncounters.cancelsDisallowedCast(bot.getWorldId()) && bot.getSummon()!=null) {
			var pet=bot.getSummon();var cast=pet.getCastingSkill();
			if(cast!=null && cast.getFirstTarget() instanceof Npc enemy && pet.isEnemy(enemy)
				&& (!PlayerBotEncounters.allowsSkill(pet,enemy,cast.getSkillTemplate(),0)
					|| !safeAreaTemplate(cast.getSkillTemplate(),enemy,enemies,pet))) {
				pet.clearSkillOrders();pet.getController().cancelCurrentSkill(null);
			}
		}
		pets.tick(bot, target, order != Order.STAY, order != Order.PASSIVE, withholdDamage);
		boolean escapeHazard = escapeHazardNow;
		var spread = spreadNow;
		if(PlayerBotEncounters.cancelsDisallowedCast(bot.getWorldId()) && bot.isCasting()) {
			var cast=bot.getCastingSkill();
			if(cast!=null && cast.getFirstTarget() instanceof Npc enemy && bot.isEnemy(enemy)
				&& (!PlayerBotEncounters.allowsSkill(bot,enemy,cast.getSkillTemplate(),0)
					|| !safeAreaTemplate(cast.getSkillTemplate(),enemy,enemies,bot))) {
				cancelCharge();bot.getController().cancelCurrentSkill(null);nextDecision=0;
			}
		}
		if ((escapeHazard || spread != null) && bot.isCasting()) {
			// Let recovery/support casts finish; interrupt offensive casts to react to a newly visible hazard.
			// The native cast can end between isCasting() and this read.
			var casting = bot.getCastingSkill();
			var kind = casting == null ? null : PlayerBotSkills.classify(casting.getSkillTemplate());
			if (casting != null && (kind == SkillKind.DAMAGE || kind == SkillKind.CONTROL || kind == SkillKind.TAUNT || kind == SkillKind.DEPLOY || kind == SkillKind.MOBILITY || casting.getSkillTemplate().isCharge())) {
				cancelCharge(); bot.getController().cancelCurrentSkill(null); nextDecision = 0;
			}
		}
  if(bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ACTION_ITEM_NPC)) {
   if(portalChanneling || bgChanneling) {
    boolean urgentPortalCancel=escapeHazard || hp(bot)<30 || PlayerBotHealing.urgentCleanse(bot,skills,support)!=null;
    if(urgentPortalCancel){bot.getObserveController().notifyMoveObservers();portalChanneling=false;bgChanneling=false;anyChanneling=false;}
    else if(!supportNeeded){status=portalChanneling?"using a Dredgion portal":"using a battleground objective";return true;}
   } else if(escapeHazard || !(PlayerBotSteelRake.channeling(bot) || PlayerBotAdmaStronghold.channeling(this) || PlayerBotEncounters.channeling(bot)) && (!enemies.isEmpty() || owner.getController().isInCombat() || (!autonomous() && owner.getMoveController().isInMove())))bot.getObserveController().notifyMoveObservers();
   else {status="operating encounter device";return true;}
  }
		if (PlayerBotItemUse.pause(bot, !enemies.isEmpty() || owner.getController().isInCombat()
			|| (!autonomous() && owner.getMoveController().isInMove()))) return true;
		if((bot.getInteractionTask() instanceof com.aionemu.gameserver.skillengine.task.CraftingTask
		 || bot.getInteractionTask() instanceof com.aionemu.gameserver.skillengine.task.GatheringTask) && bot.getInteractionTask().isInProgress()) {
			if(inDynamicEvent || escapeHazard || supportNeeded || !enemies.isEmpty() || owner.getController().isInCombat()
			 || order!=Order.FOLLOW || (!autonomous() && owner.getMoveController().isInMove()))bot.getObserveController().notifyMoveObservers();
			else {status="working through the native profession task";return true;}
		}
		if(bot.isCasting() && order!=Order.PASSIVE && !incapacitated) {
			var cast=bot.getCastingSkill();
			var kind=cast==null?null:PlayerBotSkills.classify(cast.getSkillTemplate());
			// Preserve useful heals, protection and an ongoing native cleanse. Only
			// interrupt incompatible offense for a ready, in-range rescue.
			if(kind==SkillKind.DAMAGE || kind==SkillKind.CONTROL || kind==SkillKind.TAUNT || kind==SkillKind.DEPLOY) {
				var rescue=PlayerBotHealing.urgentCleanse(bot,skills,support);
				if(rescue!=null && bot.getCastingSkill()==cast){cancelCharge();bot.getController().cancelCurrentSkill(null);nextDecision=0;}
			}
		}
		// Follow is a moving-target controller, not a spell action. Native action
		// cooldowns must not park a healthy companion while its owner walks away.
		if (companionFollow && !incapacitated && enemies.isEmpty()
			&& !urgentSupport && !escapeHazard && !bot.isTrading() && !bot.isLooting()) {
			if (bot.isCasting()) {
				var cast=bot.getCastingSkill();
				var kind=cast==null?null:PlayerBotSkills.classify(cast.getSkillTemplate());
				if (kind==SkillKind.BUFF || kind==SkillKind.SUMMON) bot.getController().cancelCurrentSkill(null);
			}
			if (!bot.isCasting() && bot.canPerformMove()) {
				cancelCharge();PlayerBotArbitration.clear(engine);stand();
				boolean moved=followOwner();
				status=moved?"travelling in assigned formation":"awaiting clear formation route";
				return true;
			}
		}
		if (bot.isCasting() || now < nextDecision) return true;
		boolean combat = !enemies.isEmpty();
		if (!autonomous() && combat && !bot.isDead() && bot.getLifeStats().getMaxMp() > 0 && mp(bot) < 15
			&& now - lastOomCallout >= CALLOUT_OOM_MS) {
			lastOomCallout = now;
			companionCallout("Low on mana (" + Math.round(mp(bot)) + "% MP).");
		}
  decisionEnemy=target;
  PlayerBotRecoveryIntent.update(bot,combat,!autonomous() && owner.getMoveController().isInMove());
		boolean traveling=PlayerBotFollowIntent.traveling(order,combat,(!autonomous() && owner.getMoveController().isInMove()),!owner.isDead(),incapacitated);
		boolean rest = dredgionStrategy && !dredgionPrep ? PlayerBotDredgion.recover(bot, combat)
			: bgStrategy && !bgPrep ? PlayerBotBattlegroundPlay.recover(bot, combat)
			: autonomous() ? PlayerBotFieldCombat.recover(hp(bot),mp(bot),PlayerBotRecoveryIntent.active(bot),combat)
			: shouldRest(hp(bot), mp(bot), PlayerBotRecoveryIntent.active(bot), combat,
				owner.getMoveController().isInMove(), PositionUtil.getDistance(bot, owner));
		rest |= mission != null && !combat && !(!autonomous() && owner.getMoveController().isInMove()) && PositionUtil.isInRange(bot, owner, 8) && PlayerBotFieldCombat.recover(hp(bot),mp(bot),PlayerBotRecoveryIntent.active(bot),false);
		rest &= !partyFight && !inDynamicEvent && !(onWardenDuty && PlayerBotWardens.escortMoving(bot));
		if (!rest) { PlayerBotRecoveryIntent.clear(bot);stand(); } else PlayerBotRecoveryIntent.start(bot);
		if (commandedTarget != 0 && enemies.stream().noneMatch(n -> n.getObjectId() == commandedTarget)) commandedTarget = 0;
		var strategyPlan = new PlayerBotStrategyComposition.Plan(combat ? State.COMBAT : State.NON_COMBAT);
		strategyPlan.multiplier(PlayerBotStrategyComposition.threat(withholdDamage));
		var modes=strategyPlan.triggers("class travel and combat modes",State.NON_COMBAT,State.COMBAT);
		if(PlayerBotAethertech.unwantedToggle(bot,role,combat,classTravelling(combat))!=null)
			modes.add(trigger(new SimpleAction("end obsolete mech mode",()->!bot.isCasting(),()->{
				var effect=PlayerBotAethertech.unwantedToggle(bot,role,combat,classTravelling(combat));
				if(effect==null)return false;effect.endEffect();return true;
			}),DISPEL+1));
		List<Trigger> triggers = strategyPlan.triggers("encounter", State.COMBAT, State.NON_COMBAT);
		if (order == Order.FOLLOW && !incapacitated) {
			if (spread != null) triggers.add(trigger(new SimpleAction("spread targeted area cast", () -> true,
				() -> navigation.evade(spread.x(), spread.y(), spread.z())), ENCOUNTER + 15));
			var pulled = activePull;
			if (pulled != null && pulled.tagged(bot, now)) {
				var spot = pulled.spot;
				// Back at the group, caught by the monster, or out of time: the pull is over.
				if (PositionUtil.getDistance(bot, spot.x(), spot.y(), spot.z()) <= 3 || PositionUtil.isInRange(bot, pulled.npc, 3))
					PlayerBotMarks.endPull(owner, pulled);
				else if (bot.canPerformMove()) triggers.add(trigger(new SimpleAction("bring the pull back to the group", () -> true, () -> {
					stand(); status = "bringing the pull back to the group";
					return navigation.track(spot.x(), spot.y(), spot.z());
				}), ENCOUNTER + 25));
			}
			var facing = role == Role.TANK ? PlayerBotCoordination.tankFacing(bot, target, party) : null;
			if (facing != null) triggers.add(trigger(new SimpleAction("face enemy away from party", () -> PositionUtil.getDistance(bot, facing.x(), facing.y(), facing.z()) > 1.5,
				() -> navigation.track(facing.x(), facing.y(), facing.z())), MOVE + 3));
		}
		if (escapeHazard) triggers.add(trigger(new SimpleAction("avoid encounter hazard", () -> true, () -> {
			stand();
			if (navigation.escapeHazards()) { status = "avoiding encounter hazard"; return true; }
			status = "escape route blocked"; navigation.stop(); return false;
		}), ENCOUNTER + 20));
  if(order==Order.FOLLOW && !incapacitated){var feeding=PlayerBotSteelRake.feeding(this,navigation,enemies);if(feeding!=null)triggers.add(feeding);}
		if(order==Order.FOLLOW && !incapacitated){var lab=PlayerBotTheobomosLab.positioning(this,navigation,enemies);if(lab!=null)triggers.add(lab);}
        if(order==Order.FOLLOW && !incapacitated){var adma=PlayerBotAdmaStronghold.recovery(this,navigation,enemies);if(adma!=null)triggers.add(adma);}
		if(order==Order.FOLLOW && !incapacitated)triggers.addAll(PlayerBotEncounters.triggers(this,navigation,enemies));
		if (order == Order.FOLLOW && !incapacitated && PlayerBotDarkPoeta.approachMirror(bot, target))
			triggers.add(trigger(new SimpleAction("approach Marabata booster inside mirror range",
				() -> PlayerBotDarkPoeta.approachMirror(bot, target), () -> {
					stand(); status = "approaching Marabata booster";
					return navigation.approach(target, 6);
				}), ENCOUNTER + 5));
		Npc protection = PlayerBotEncounters.protection(owner, bot, enemies);
		if (protection != null && order == Order.FOLLOW && !incapacitated)
			triggers.add(trigger(new SimpleAction("acquire Vasharti flame protection", () -> true, () -> {
				stand();
				if (PositionUtil.isInRange(bot, protection, 2)) { navigation.stop(); return true; }
				return navigation.approach(protection, 2);
			}), ENCOUNTER));
		triggers = strategyPlan.triggers("quest interaction", State.NON_COMBAT);
		if (questActionsAllowed && !combat && !rest && mission==null && questJob==null) {
			var itemQuest=PlayerBotQuestItems.choose(owner,bot,now);
			if(itemQuest!=null)triggers.add(trigger(new SimpleAction("use quest item for "+itemQuest.quest(),
				() -> !bot.isCasting() && !bot.isLooting(), () -> {
					navigation.stop();stand();return PlayerBotQuestItems.use(owner,bot,itemQuest);
				}),DEFAULT+3));
		}
		if(questEnabled && order==Order.FOLLOW && !incapacitated && combat && !rest && mission==null) {
			var questItem=PlayerBotQuestItems.choose(owner,bot,now,true,target);
			if(questItem!=null) {
				var questTriggers=strategyPlan.triggers("quest skill items",State.COMBAT);
				questTriggers.add(trigger(new SimpleAction("use native quest skill item for "+questItem.quest(),
				 ()->!bot.isCasting() && !bot.isLooting(),()->{navigation.stop();stand();return PlayerBotQuestItems.use(owner,bot,questItem);}),HIGH+1));
			}
		}
		if (questActionsAllowed && !combat && !rest && (mission == null || !(!autonomous() && owner.getMoveController().isInMove()))) {
			var job = questJob;
			if (job != null) triggers.add(trigger(new Action() {
				@Override public String name() { return (job.turnIn() ? "turn in quest " : "accept quest ") + job.quest(); }
				@Override public boolean isUseful() { return questing && !owner.isFlying() && !PlayerBotQuestSync.returning(PlayerBotSession.this) && PositionUtil.isInRange(owner, job.npc(), mission != null && job.quest() == mission.quest ? PlayerBotMission.range() : 40); }
				@Override public boolean isPossible() { return order == Order.FOLLOW && !bot.isCasting() && !bot.isLooting(); }
				@Override public List<Action> prerequisites() { return !PositionUtil.isInTalkRange(bot, job.npc()) || !GeoService.getInstance().canSee(bot, job.npc())
					? List.of(new ReachAction(job.npc(), 2)) : List.of(); }
				@Override public boolean execute() {
					navigation.pause(); stand();
					boolean changed=quests.interact(owner, bot, job, role, mission != null && job.quest() == mission.quest);
					if(changed)PlayerBotWorldActivities.interacting(bot);
					return changed;
				}
			}, PlayerBotFocus.priority(this,"quest",DEFAULT + 3,job.turnIn() || mission!=null)));
		}
		triggers = strategyPlan.triggers("loot", State.NON_COMBAT);
		if (autoLoot && !combat && !partyFight && !incapacitated && !inDynamicEvent && !dredgionNoLoot && !wardenHelping && order != Order.PASSIVE) {
   if(autonomous())addLootTriggers(triggers,now);
   else {
			Npc corpse = companionCorpse;
			if (corpse != null) triggers.add(trigger(new Action() {
				@Override public String name() { return "loot " + corpse.getName(); }
				@Override public boolean isUseful() { return companionLootAllowed() && corpse.isDead() && corpse.isSpawned(); }
				@Override public boolean isPossible() { return !bot.isCasting() && !bot.isLooting(); }
				@Override public List<Action> prerequisites() { return !PositionUtil.isInRange(bot, corpse, 3) || !GeoService.getInstance().canSee(bot, corpse)
					? List.of(new ReachAction(corpse, 2.5f)) : List.of(); }
				@Override public boolean execute() { if(!companionLootAllowed())return false;navigation.stop(); stand(); return loot.collect(bot, corpse); }
			}, DEFAULT + 2));
   }
		}
		triggers = strategyPlan.triggers("rest", State.NON_COMBAT);
		if (rest && !incapacitated && !bot.isFlying()) {
   triggers.add(trigger(new SimpleAction("wait for native recovery", () -> !bot.isCasting() && PlayerBotRecoveryIntent.regenerating(bot), () -> {
    navigation.pause();stand();return true;
   }), HIGH - 1));
			triggers.add(trigger(new SimpleAction("rest and recover", () -> !bot.isCasting() && !bot.getController().isUnderStance() && !PlayerBotRecoveryIntent.regenerating(bot), () -> {
				navigation.pause();
				// Native buff cancellation owns the robot's dismount and dependent
				// effects. Recovery cannot wait standing until the mode expires.
				if(bot.isInRobotMode())for(var effect:bot.getEffectController().getAbnormalEffects())
					if(effect.getSkillSubType()!=com.aionemu.gameserver.skillengine.model.SkillSubType.DEBUFF
						&& effect.getSkillTemplate().hasAnyEffect(com.aionemu.gameserver.skillengine.effect.EffectType.RIDEROBOT))effect.endEffect();
				if(bot.isInRobotMode())return false;
				if (!bot.isInState(CreatureState.RESTING)) {
					bot.getObserveController().notifySitObservers();
					bot.setState(CreatureState.RESTING);
					PacketSendUtility.broadcastPacketAndReceive(bot, new SM_EMOTION(bot, EmotionType.SIT));
				}
				bot.getLifeStats().triggerRestoreTask();
				return true;
			}), HIGH - 1));
  }
		triggers = strategyPlan.triggers("equipment", State.NON_COMBAT);
		boolean committedTravel=autonomous() && PlayerBotWorldActivities.committedTravel(bot);
		boolean optionalPreparation=PlayerBotTownPolicy.serviceUseful(autonomous(),committedTravel,false,false);
		if ((generated || world()) && !borrowed() && !inDynamicEvent && !wardenHelping && autoGear && optionalPreparation && !combat && !partyFight && !incapacitated && now >= nextGearCheck) {
			nextGearCheck = now + 5000;
			for (var upgrade : PlayerBotEquipment.upgrades(bot, role))
				triggers.add(trigger(new SimpleAction("equip upgrade " + upgrade.item().getItemId(), () -> !bot.isCasting(), () -> {
					navigation.pause();
					if (!PlayerBotGearPolicy.equip(this, upgrade)) return false;
					nextSkillRefresh = 0; nextGearCheck = 0;
					return true;
				}), PlayerBotFocus.priority(this,"gear",DEFAULT - 1,false)));
		}
		triggers = strategyPlan.triggers("care and services", State.NON_COMBAT);
		if(materialFlight && !combat && !supportNeeded && !incapacitated) {
			boolean continueMaterial=questEnabled && order==Order.FOLLOW && autonomous()
			 && com.aionemu.gameserver.configs.main.PlayerBotConfig.QUEST_MATERIALS && com.aionemu.gameserver.configs.main.PlayerBotConfig.QUEST_FLIGHT;
			triggers.add(trigger(new SimpleAction("complete native material flight safely",()->!bot.isCasting() && !bot.isLooting(),
			 ()->PlayerBotQuestMaterials.tick(this,navigation,continueMaterial) || PlayerBotQuestMaterials.flightPending(this)),HIGH));
		}
		// A trade turn may put off taking a new quest, but never a turn-in. Bots almost always have a next quest, so waiting for none would starve the trade.
		boolean professionTurn=autonomous() && PlayerBotProfessions.active(bot) && (questJob==null || !questJob.turnIn());
		boolean stationTrip=PlayerBotProfessions.travelling(bot);
		if(autonomous() && !anyMatch && !anyChanneling && worldPlanningReason==null && !combat && !partyFight && !rest && !incapacitated && order==Order.FOLLOW && mission==null && (questJob==null || stationTrip && professionTurn) && PlayerBotProfessions.pending(bot))
		 triggers.add(trigger(new SimpleAction("world profession station and work",()->!bot.isCasting() && !bot.isLooting(),
		 ()->{stand();return PlayerBotProfessions.awakeTick(this,navigation,System.currentTimeMillis());}),stationTrip?DEFAULT+5:DEFAULT+2));
		if(questActionsAllowed && !matchPrep && !anyChanneling && !combat && !rest && mission==null && (questJob==null || professionTurn)) {
			var craft=com.aionemu.gameserver.configs.main.PlayerBotConfig.QUEST_CRAFTING ? PlayerBotQuestCraftingDriver.request(this) : null;
			if(craft!=null && craft.stage()!=PlayerBotQuestCrafting.Stage.WAIT && craft.stage()!=PlayerBotQuestCrafting.Stage.BLOCKED)
			 triggers.add(trigger(new SimpleAction("native quest crafting: "+craft.reason(),()->!bot.isCasting() && !bot.isLooting(),
			 ()->{stand();return PlayerBotQuestCraftingDriver.tick(this,navigation,true);}),PlayerBotFocus.priority(this,"craft",DEFAULT+1,craft.quest()>0)));
			if(com.aionemu.gameserver.configs.main.PlayerBotConfig.QUEST_MATERIALS && !PlayerBotQuestMaterials.needed(this).isEmpty())triggers.add(trigger(new SimpleAction("earn native quest materials",
			 ()->!bot.isCasting() && !bot.isLooting(),()->{stand();return PlayerBotQuestMaterials.tick(this,navigation,true);}),PlayerBotFocus.priority(this,"gather",professionTurn?DEFAULT+4:DEFAULT+1,PlayerBotHelpObjectives.committed(bot))));
		}
		if ((generated || autonomous()) && !anyMatch && !anyChanneling && !borrowed() && !inDynamicEvent && !wardenHelping && !combat && !partyFight && !incapacitated && !rest && (autonomous() || order != Order.PASSIVE)) triggers.add(PlayerBotCare.trigger(this, navigation, autonomous() || order == Order.FOLLOW));
		if ((generated || world()) && !anyMatch && !anyChanneling && !borrowed() && !inDynamicEvent && !wardenHelping && autoGear && optionalPreparation && !combat && !partyFight && !incapacitated && !rest && order == Order.FOLLOW) triggers.add(PlayerBotGearPolicy.trigger(this, navigation));
		triggers = strategyPlan.triggers("supplies", State.NON_COMBAT, State.COMBAT);
		if (consumables && (!incapacitated || softCcOnly)) {
			for (var item : PlayerBotSupplies.candidates(bot,combat))
				triggers.add(trigger(new SimpleAction("use recovery item " + item.getItemId(), () -> true, () -> {
					if (!PlayerBotSupplies.use(bot, item,combat)) return false;
					nextDecision = System.currentTimeMillis() + 600;
					return true;
				}), PlayerBotSupplies.triggerPriority(bot, item, combat, hp(bot), mp(bot))));
			if (order != Order.PASSIVE && !matchPrep && !anyChanneling) {
				var rezAlly = PlayerBotSupplies.resurrectionStoneTarget(bot, support, combat);
				if (rezAlly != null)
					triggers.add(trigger(new Action() {
						@Override public String name() { return "use resurrection stone on " + rezAlly.getName(); }
						@Override public boolean isUseful() { return rezAlly.isDead() && rezAlly.isSpawned() && !rezAlly.getResStatus(); }
						@Override public boolean isPossible() { return !bot.isCasting() && !bot.isLooting(); }
						@Override public List<Action> prerequisites() {
							return !PositionUtil.isInRange(bot, rezAlly, 8) || !GeoService.getInstance().canSee(bot, rezAlly)
								? List.of(new ReachAction(rezAlly, 8)) : List.of();
						}
						@Override public boolean execute() {
							navigation.stop(); stand();
							if (!PlayerBotSupplies.useResurrectionStone(bot, rezAlly)) return false;
							nextDecision = System.currentTimeMillis() + 1000;
							return true;
						}
					}, HIGH - 0.5));
			}
		}
		triggers = strategyPlan.triggers(PlayerBotAssassin.strategy(bot.getPlayerClass()), State.NON_COMBAT, State.COMBAT);
		strategyPlan.enable(PlayerBotAssassin.strategy(bot.getPlayerClass()), order != Order.PASSIVE);
		var requiredQuestSkills=questing && order==Order.FOLLOW ? PlayerBotQuestActions.skills(owner,bot) : Set.<Integer>of();
		if (order != Order.PASSIVE) {
			boolean oneDmgTarget = target != null && PlayerBotDredgion.oneDmgObject(target);
			for (PlayerBotSkills.Entry entry : skills) {
				if (anyChanneling && entry.kind() != SkillKind.HEAL && entry.kind() != SkillKind.CLEANSE && entry.kind() != SkillKind.DEFENSE && entry.kind() != SkillKind.RECOVERY) continue;
				if (oneDmgTarget && (entry.kind() == SkillKind.TAUNT || entry.kind() == SkillKind.CONTROL
					|| entry.kind() == SkillKind.BUFF && PlayerBotChanter.requiresDp(entry.template()))) continue;
				if (oneDmgTarget && entry.kind() == SkillKind.PET_ORDER) {
					var actualPet = PlayerBotSkills.actualTemplate(bot, entry);
					if (!PlayerBotOffense.oneDmgSkillAllowed(entry.template(), actualPet)) continue;
				}
				if (matchPrep && entry.kind() != SkillKind.BUFF && entry.kind() != SkillKind.SUMMON && entry.kind() != SkillKind.MODE
					&& entry.kind() != SkillKind.HEAL && entry.kind() != SkillKind.CLEANSE && entry.kind() != SkillKind.MANA
					&& entry.kind() != SkillKind.DEFENSE && entry.kind() != SkillKind.RECOVERY) continue;
				if(PlayerBotSkills.questTransformation(entry) && !requiredQuestSkills.contains(entry.template().getSkillId()))continue;
				if (incapacitated && entry.kind() != SkillKind.RECOVERY && !(softCcOnly && entry.kind() == SkillKind.CLEANSE)
					|| bot.isSkillDisabled(entry.template()) || !PlayerBotSkills.chainAvailable(bot, entry)) continue;
				if (!adapterAllowed(entry,target)) continue;
    Creature recipient = recipient(entry, support, target, combat,requiredQuestSkills.contains(entry.template().getSkillId()));
				if (recipient == null) continue;
				if ((matchPrep || anyChanneling) && recipient != bot
					&& (!PositionUtil.isInRange(bot, recipient, entry.range(), false) || !GeoService.getInstance().canSee(bot, recipient))) continue;
				var beneficiaries = entry.kind()==SkillKind.DAMAGE || entry.kind()==SkillKind.CONTROL || entry.kind()==SkillKind.TAUNT
     || PlayerBotChanter.mantra(entry.template()) ? party : support;
				double score = priority(entry, recipient, combat, beneficiaries);
				if(score>0 && requiredQuestSkills.contains(entry.template().getSkillId()))score=Math.max(score,DEFAULT+4);
				if (score > 0) triggers.add(trigger(PlayerBotStrategyComposition.skill(
					new CastAction(entry, recipient, enemies).withSupport(support)
						.keepStride(entry.template().getDuration() == 0 && !entry.template().isCharge()), bot, entry, recipient, skills), score));
			}
			triggers = strategyPlan.triggers("combat positioning and attack", State.COMBAT);
			if (target != null && !incapacitated && !matchPrep && !anyChanneling) {
				float range = Math.max(1.5f, bot.getGameStats().getAttackRange().getCurrent() / 1000f);
				float desired = PlayerBotCombatPosition.desired(bot,role,skills.stream()
					.filter(e -> e.kind()==SkillKind.DAMAGE || e.kind()==SkillKind.HEAL).toList());
				boolean rangedClass = PlayerBotCombatPosition.ranged(bot.getPlayerClass(),role);
				if (rangedClass && PlayerBotCombatPosition.tooClose(bot,target,desired))
					triggers.add(trigger(new SimpleAction("keep spell distance", () -> order == Order.FOLLOW && bot.canPerformMove(), () -> {
						return PlayerBotSpacing.retreat(owner,bot,target,navigation);
					}), MOVE + 2));
				// Ranged bots only run ReachAction at MOVE priority when outside actual castable spell range,
				// so DPS spells inside 10-25 m fire immediately instead of being overridden by approach movement.
				// Use isInAttackRange (same check as auto-attack/idle telemetry) so spell/auto ranges never deadlock with mv=false.
				float reachRange = rangedClass ? rangedCastReach(desired, range, target) : desired;
				triggers.add(trigger(new ReachAction(target, reachRange), MOVE));
				if (reachRange > desired) triggers.add(trigger(new ReachAction(target, desired, false), DEFAULT - 1));
				triggers.add(trigger(new SimpleAction("auto attack", () -> validEnemy(target, party, explicitTarget(target))
					&& (autonomous() || !PlayerBotMarks.nativeCcMarked(owner,target))
					&& !withholdDamage
					&& PlayerBotEncounters.allowsAttack(bot, target)
					&& System.currentTimeMillis() >= nextAttack && PositionUtil.isInAttackRange(bot, target, range)
					&& GeoService.getInstance().canSee(bot, target), () -> {
					if (!target.getMoveController().isInMove()) navigation.stop();
					bot.setTarget(target);
					int speed = Math.max(300, bot.getGameStats().getAttackSpeed().getCurrent());
					PlayerBotWeaponStance.draw(bot);
					bot.getController().attackTarget(target, Math.min(500, speed / 3), false);
					nextAttack = System.currentTimeMillis() + speed;
					return true;
				}), DEFAULT));
				// Fallback when a ranged siege actor sits inside nominal spell reach with !canSee (or unreachable).
				if (rangedClass) triggers.add(trigger(new SimpleAction("siege los fallback", () -> autonomous()
					&& PlayerBotSieges.activeParticipant(bot) && bot.canPerformMove()
					&& (!PositionUtil.isInAttackRange(bot, target, range) || !GeoService.getInstance().canSee(bot, target)),
					() -> {
						boolean moved = navigation.approach(target, Math.max(1f, range - 0.5f));
						if (!moved && !GeoService.getInstance().canSee(bot, target)) markUnreachableEnemy(target, System.currentTimeMillis(), range);
						return moved;
					}), DEFAULT - 2));
			}
		}
		triggers = strategyPlan.triggers("quest travel", State.NON_COMBAT);
		if (fieldPull != null && !combat && !rest) {
			triggers.add(trigger(fieldPullAction(fieldPull,party), DEFAULT));
		}
		if (mission != null && questActionsAllowed && !combat && !rest && questJob == null && PlayerBotFieldCombat.ready(hp(bot),mp(bot),PlayerBotRecoveryIntent.active(bot))) {
			var destination = mission.destination(owner, bot, now);
			if (destination != null) triggers.add(trigger(new SimpleAction("quest mission travel", () -> mission != null, () -> {
				boolean moved = navigation.move(destination.point().x(), destination.point().y(), destination.point().z());
				mission.status(moved ? "traveling to NPC " + destination.npc() : "quest route blocked or destination not visible"); return moved;
			}), DEFAULT + 1));
		}
		if (mission==null && questActionsAllowed && !combat && !rest && questJob==null && PlayerBotFieldCombat.ready(hp(bot),mp(bot),PlayerBotRecoveryIntent.active(bot)) && !(!autonomous() && owner.getMoveController().isInMove())) {
			var route=PlayerBotQuestRoutes.trigger(this,navigation);if(route!=null)triggers.add(route);
		}
		triggers = strategyPlan.triggers("follow across height", State.NON_COMBAT);
		if(!matchPrep && !anyChanneling && !combat && !lootingNearOwner && !questErrand && PlayerBotHeightTraversal.followRequired(autonomous(),order,!owner.isDead(),!incapacitated && bot.canPerformMove(),mission!=null,
			owner.getX()-bot.getX(),owner.getY()-bot.getY(),owner.getZ()-bot.getZ()))
			triggers.add(trigger(new SimpleAction("follow owner across height", () -> !bot.isCasting() && !bot.isLooting() && !bot.isTrading(),
				() -> {stand();return followOwner();}), PlayerBotHeightTraversal.FOLLOW_PRIORITY));
		triggers = strategyPlan.triggers("follow and guard", State.NON_COMBAT);
		if (!matchPrep && !anyChanneling && !autonomous() && !incapacitated && !combat && !lootingNearOwner && !questErrand && !owner.isDead() && (order == Order.FOLLOW || order == Order.PASSIVE) && (mission == null || !PlayerBotFieldCombat.ready(hp(bot),mp(bot),PlayerBotRecoveryIntent.active(bot)) || (!autonomous() && owner.getMoveController().isInMove())))
			strategyPlan.defaults("follow and guard", new SimpleAction("follow owner", this::followNeeded,
				this::followOwner), PlayerBotFollowIntent.priority(traveling), State.NON_COMBAT);
		if (!matchPrep && !anyChanneling && !incapacitated && !combat && order == Order.GUARD && guardPosition != null)
			strategyPlan.defaults("follow and guard", new SimpleAction("return to guard", () -> PositionUtil.getDistance(bot, guardPosition.x(), guardPosition.y(), guardPosition.z()) > 2,
				() -> navigation.move(guardPosition.x(), guardPosition.y(), guardPosition.z())), DEFAULT, State.NON_COMBAT);
		if (autonomous() && !anyMatch && !anyChanneling && PlayerBotRoadDuty.onDuty(bot) && !inDynamicEvent && !combat && !rest && !incapacitated && order == Order.FOLLOW) {
			strategyPlan.defaults("road duty",new SimpleAction("patrol assigned road",()->true,()->PlayerBotRoadDuty.travel(this,navigation)),DEFAULT+2,State.NON_COMBAT);
		}
		if (autonomous() && !anyMatch && !anyChanneling && !combat && !rest && !incapacitated && inDynamicEvent) {
			var roadState=PlayerBotRoadDuty.state(bot);
			if (roadState!=null && roadState.career==PlayerBotRoadDuty.Career.WARDEN) {
				strategyPlan.defaults("dynamic event",new SimpleAction("lead dynamic event",()->true,()->PlayerBotDynamicEvents.wardenTravel(roadState,navigation)),DEFAULT+3,State.NON_COMBAT);
			} else if (PlayerBotDynamicEvents.answering(bot)) {
				strategyPlan.defaults("dynamic event",new SimpleAction("answer a call for help",()->true,()->PlayerBotDynamicEvents.travel(this,navigation)),DEFAULT+3,State.NON_COMBAT);
			}
		}
		if (autonomous() && !anyMatch && !anyChanneling && worldPlanningReason==null && !combat && !rest) {
			strategyPlan.defaults("world economy", new SimpleAction("sell surplus gear", () -> true, () -> PlayerBotWorldActivities.sell(this,navigation)), DEFAULT, State.NON_COMBAT);
			strategyPlan.defaults("world travel", new SimpleAction(PlayerBotWorldActivities.rpgTravel(bot)?"visit nearby service NPC":"travel to quest destination", () -> true, () -> PlayerBotWorldActivities.travel(this,navigation)), DEFAULT - 2, State.NON_COMBAT);
		}
		status = dredgionPrep ? "preparing for Dredgion combat" : bgPrep ? "preparing for battleground combat" : portalChanneling ? "using a Dredgion portal" : bgChanneling ? "using a battleground objective" : incapacitated ? "crowd controlled" : bot.hasStore() && !combat ? "serving shop" : withholdDamage ? "waiting for tank threat" : combat ? "engaged" : rest ? "recovering" : "ready";
		boolean executed=runDecision(strategyPlan,!incapacitated && !rest && !worldSleepRequested && !withholdDamage && order!=Order.STAY,
			combat,target==null?0:target.getObjectId());
		// Remove 1-tick hesitation after FieldPullAction commits a field target: engage immediately in the same tick.
		if(!combat && executed && fieldPull!=null && questTarget==fieldPull.getObjectId() && bot.getTarget()==fieldPull
			&& !bot.isCasting() && !incapacitated && order!=Order.PASSIVE) {
			engageFieldPull(fieldPull,party,support,now);
		}
		boolean siegeUnready = autonomous() && combat && !executed && !incapacitated && !withholdDamage && !bot.getMoveController().isInMove()
			&& PlayerBotSieges.activeParticipant(bot) && !waitingForAttack(target,now)
			&& (bot.canPerformMove() || target==null || PositionUtil.isInAttackRange(bot,target,Math.max(1.5f,bot.getGameStats().getAttackRange().getCurrent()/1000f)));
		if(siegeUnready) {
			if(target!=null && !GeoService.getInstance().canSee(bot,target)) markUnreachableEnemy(target,now);
			PlayerBotSieges.recordIdleCombat(bot,target,true);
		}
		return true;
	}
	/** WoW-style mid-cast stopcasting: dead non-rez target, overheal >= 98%, emergency heal, or instant interrupt. */
	private void checkStopCast(long now,List<Npc> enemies,List<Player> support) {
		var cast=bot.getCastingSkill();
		if(cast==null)return;
		var tmpl=cast.getSkillTemplate();
		if(tmpl==null)return;
		var firstTarget=cast.getFirstTarget();
		if(firstTarget instanceof Creature ct && ct!=bot && (!ct.isSpawned() || ct.isDead()) && !tmpl.hasResurrectEffect()) {
			cancelCharge();bot.getController().cancelCurrentSkill(null);nextDecision=0;return;
		}
		var kind=PlayerBotSkills.classify(tmpl);
		if(kind==SkillKind.HEAL && tmpl.getDuration()>0 && tmpl.getProperties()!=null
			&& tmpl.getProperties().getTargetType()==TargetRangeAttribute.ONLYONE
			&& firstTarget instanceof Creature ct && !ct.isDead() && hp(ct)>=98) {
			cancelCharge();bot.getController().cancelCurrentSkill(null);nextDecision=0;return;
		}
		if(kind==SkillKind.DAMAGE && (role==Role.HEALER || role==Role.SUPPORT) && skills!=null && !PlayerBotChanter.rageSpellActive(bot)) {
			boolean emergencyHeal=injuredAllyInReach(support,35);
			// Only tighten focus-fired stopcast when healerDpsOverride == null (preserving Discord 'healer dps on/off' override!).
			if(!emergencyHeal && healerDpsOverride==null && role==Role.HEALER) {
				emergencyHeal=support.stream().anyMatch(p->!p.isDead() && p.isSpawned() && hp(p)<55
					&& PositionUtil.isInRange(bot,p,45) && GeoService.getInstance().canSee(bot,p)
					&& enemies.stream().filter(e->!e.isDead() && (e.getTarget()==p || e.getAggroList().isHating(p))).count()>=2);
			}
			if(emergencyHeal) {
				boolean healReady=skills.stream().anyMatch(e->e.kind()==SkillKind.HEAL && !bot.isSkillDisabled(e.template())
					&& PlayerBotSkills.chainAvailable(bot,e) && PlayerBotHealing.combatSafe(e.template(),true));
				if(healReady){cancelCharge();bot.getController().cancelCurrentSkill(null);nextDecision=0;return;}
			}
		}
		if(kind==SkillKind.DAMAGE && cast.getCastDuration()>0 && !enemies.isEmpty() && skills!=null
			&& cast.getCastDuration()-(now-cast.getCastStartTime())>=1000) {
			boolean enemyCasting=enemies.stream().anyMatch(e->!e.isDead() && e.isSpawned() && e.isCasting()
				&& !PlayerBotService.getInstance().isReserved(bot,e,SkillKind.CONTROL));
			if(enemyCasting) {
				boolean instantInterrupt=skills.stream().anyMatch(e->(e.kind()==SkillKind.CONTROL || e.kind()==SkillKind.DAMAGE)
					&& e.template().getDuration()==0 && !e.template().isCharge()
					&& PlayerBotSkills.canInterrupt(e.template()) && !PlayerBotMarks.isFear(e.template())
					&& !bot.isSkillDisabled(e.template()) && PlayerBotSkills.chainAvailable(bot,e)
					&& enemies.stream().anyMatch(n->n.isCasting() && !n.isDead()
						&& PositionUtil.isInRange(bot,n,e.range(),false) && GeoService.getInstance().canSee(bot,n)));
				if(instantInterrupt){cancelCharge();bot.getController().cancelCurrentSkill(null);nextDecision=0;}
			}
		}
	}
	private float rangedCastReach(float desired,float weaponRange,Creature target) {
		float maxSpell=0f;
		boolean affordable=false;
		if(skills!=null) {
			for(var e:skills) {
				if(e.kind()!=SkillKind.DAMAGE || e.range()<8)continue;
				boolean canPay=target==null || PlayerBotSkills.canPlan(bot,e,target,false);
				if(canPay)affordable=true;
				if(!bot.isSkillDisabled(e.template()) && PlayerBotSkills.chainAvailable(bot,e) && canPay)
					maxSpell=Math.max(maxSpell,e.range());
			}
			if(maxSpell<=0f && affordable)for(var e:skills)if(e.kind()==SkillKind.DAMAGE && e.range()>=8)maxSpell=Math.max(maxSpell,e.range());
		}
		if(!affordable && weaponRange>=8f)return weaponRange;
		return Math.max(desired,Math.max(weaponRange,maxSpell));
	}
	private void engageFieldPull(Npc pulled,List<Player> party,List<Player> support,long now) {
		if(!validEnemy(pulled,party,true))return;
		var engaged=List.of(pulled);
		decisionEnemy=pulled;enemyCount=1;withholdDamage=false;
		var plan=new PlayerBotStrategyComposition.Plan(State.COMBAT);
		var triggers=plan.triggers(PlayerBotAssassin.strategy(bot.getPlayerClass()),State.COMBAT);
		for(var entry:skills) {
			if(entry.kind()!=SkillKind.DAMAGE && entry.kind()!=SkillKind.CONTROL && entry.kind()!=SkillKind.TAUNT && entry.kind()!=SkillKind.PET_ORDER)continue;
			if(bot.isSkillDisabled(entry.template()) || !PlayerBotSkills.chainAvailable(bot,entry) || !adapterAllowed(entry,pulled))continue;
			Creature recipient=recipient(entry,support,pulled,true,false);
			if(recipient==null)continue;
			double score=priority(entry,recipient,true,party);
			if(score>0)triggers.add(trigger(PlayerBotStrategyComposition.skill(
				new CastAction(entry,recipient,engaged).withSupport(support)
					.keepStride(entry.template().getDuration()==0 && !entry.template().isCharge()),bot,entry,recipient,skills),score));
		}
		var moveTriggers=plan.triggers("combat positioning and attack",State.COMBAT);
		float range=Math.max(1.5f,bot.getGameStats().getAttackRange().getCurrent()/1000f);
		float desired=PlayerBotCombatPosition.desired(bot,role,skills.stream().filter(e->e.kind()==SkillKind.DAMAGE || e.kind()==SkillKind.HEAL).toList());
		float reachRange=PlayerBotCombatPosition.ranged(bot.getPlayerClass(),role)?rangedCastReach(desired,range,pulled):desired;
		moveTriggers.add(trigger(new ReachAction(pulled,reachRange),MOVE));
		if(reachRange>desired)moveTriggers.add(trigger(new ReachAction(pulled,desired,false),DEFAULT-1));
		moveTriggers.add(trigger(new SimpleAction("auto attack",()->validEnemy(pulled,party,true)
			&& PlayerBotEncounters.allowsAttack(bot,pulled)
			&& now>=nextAttack && PositionUtil.isInAttackRange(bot,pulled,range) && GeoService.getInstance().canSee(bot,pulled),()->{
			if(!pulled.getMoveController().isInMove())navigation.stop();
			bot.setTarget(pulled);
			int speed=Math.max(300,bot.getGameStats().getAttackSpeed().getCurrent());
			PlayerBotWeaponStance.draw(bot);
			bot.getController().attackTarget(pulled,Math.min(500,speed/3),false);
			nextAttack=System.currentTimeMillis()+speed;
			return true;
		}),DEFAULT));
		if(runDecision(plan,true,true,pulled.getObjectId()))status="engaged";
	}
	private boolean waitingForAttack(Creature target,long now) {
		if(target==null || now>=nextAttack)return false;
		float range=Math.max(1.5f,bot.getGameStats().getAttackRange().getCurrent()/1000f);
		return PositionUtil.isInAttackRange(bot,target,range);
	}
	/** A current corridor can finish its short lease across an idle arbitration;
	 * no action renews it here. A changed combat target/state revokes the old
	 * journey before new decisions, and abandoned planning still releases quota. */
	private boolean runDecision(PlayerBotStrategyComposition.Plan plan,boolean retain,boolean combat,int target) {
		if(combat!=decisionCombat || target!=decisionTarget && navigation.tracking())navigation.stop();
		decisionCombat=combat;decisionTarget=target;
		boolean executed=plan.tick(engine,64);
		if(!executed && !(retain && navigation.retainCurrent()))navigation.stop();
		return executed;
	}
	/** The single follow rule shared by the session and the mover's steering. */
	private boolean followNeeded() {
		var slot=PlayerBotFormation.destination(owner,bot,formationSlot);
		return followMotion==null ? PlayerBotFormation.needsFollow(owner,bot,slot) : followMotion.needed(slot);
	}
	/** Companion following is wanted while the owner moves or the bot is off its
	 * slot. A quest mission keeps its own travel unless the owner walks away. */
	private boolean companionFollowWanted() {
		if (detached()) return false;
		boolean wanted=!autonomous() && !owner.isDead() && (order==Order.FOLLOW || order==Order.PASSIVE)
			&& (mission==null ? followNeeded() : owner.getMoveController().isInMove());
		if(!wanted)followFallback=false;
		return wanted;
	}
	private boolean resurrectionAllowed(Creature target,boolean combat) {
		if(target instanceof Player player && PlayerBotTeams.same(bot,player))return true;
		return PlayerBotHealing.resurrectionAllowed(bot,target,combat || !autonomous() && partyEngaged());
	}
	private boolean optionalActivitiesAllowed() {
		return autonomous() || !partyEngaged() && !pvp.active();
	}
	private boolean companionLootAllowed() {
		return !autonomous() && autoLoot && order!=Order.PASSIVE && !forcedFollow() && optionalActivitiesAllowed()
			&& !owner.isDead() && !owner.getMoveController().isInMove() && !owner.isFlying() && !bot.isFlying()
			&& !owner.isInGlidingState() && !bot.isInGlidingState()
			&& PositionUtil.isInRange(owner,bot,PlayerBotLoot.LOOT_DISTANCE,false)
			&& !(bot.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController mover
				&& (mover.traversingHeight() || mover.ridingPlatform()));
	}
	/** Party custody also applies to casts admitted before a control/team change. */
	private void interruptPublicSupport(boolean combat) {
		var cast=bot.getCastingSkill();
		if(cast==null)return;
		var target=cast.getFirstTarget();
		boolean outsideParty=target!=null && target.getMaster() instanceof Player && !bot.isEnemy(target)
			&& !PlayerBotSupport.recipientAllowed(bot,target);
		if(!outsideParty && (!cast.getSkillTemplate().hasResurrectEffect() || resurrectionAllowed(target,combat)))return;
		cancelCharge();bot.getController().cancelCurrentSkill(null);navigation.stop();
		PlayerBotArbitration.clear(engine);nextDecision=0;
	}
	/** WoW combat state for the early custody checks: a live NPC actually hating
	 * the party (or an explicit attack order), not the native post-hit timer. */
	private boolean partyEngaged() {
		if(autonomous())return bot.getController().isInCombat();
		long now=System.currentTimeMillis();
		if(now-engagedAt<100)return engagedValue;
		List<Player> members=PlayerBotTeams.members(owner);
		var commanded=commandedTarget==0?null:bot.getKnownList().getObject(commandedTarget);
		boolean[] found={commanded instanceof Creature target && target.isSpawned() && !target.isDead()
			&& target.getWorldId()==bot.getWorldId() && target.getInstanceId()==bot.getInstanceId() && bot.isEnemy(target)};
		if(!found[0])bot.getKnownList().forEachNpc(npc->{
			if(found[0] || npc.isDead() || !npc.isSpawned() || npc.getWorldId()!=bot.getWorldId() || npc.getInstanceId()!=bot.getInstanceId()
				|| !PositionUtil.isInRange(owner,npc,45))return;
			for(Player member:members)
				if(npc.getAggroList().isHating(member) || member.getSummon()!=null && npc.getAggroList().isHating(member.getSummon())){found[0]=true;return;}
		});
		engagedAt=now;engagedValue=found[0];
		return engagedValue;
	}
	/** WoW FollowAction: attach one persistent follow and let the mover chase
	 * the moving slot. Full navigation (routes, jumps, lifts) takes over only
	 * while direct steering is blocked, and native regroup after the stuck delay. */
	private boolean followOwner() {
		if (detached()) return false;
		decisionCombat=false;decisionTarget=0;
		long now=System.currentTimeMillis();
		boolean wanted=followNeeded();
		PlayerBotFormation.following(owner,bot,formationSlot);
		boolean moved;
		boolean direct=followMotion!=null && !autonomous() && !bot.isFlying() && !owner.isFlying()
			&& !owner.isInGlidingState() && !bot.isInGlidingState() && !navigation.waitingForTransport()
			&& !(bot.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController mover
				&& (mover.traversingHeight() || mover.ridingPlatform()));
		if(direct && followFallback && now>=nextDirectFollowCheck) {
			nextDirectFollowCheck=now+1000;
			if(followMotion.directlyReachable(PlayerBotFormation.destination(owner,bot,formationSlot)))followFallback=false;
		}
		if(direct && !followFallback) {
			if(!followMotion.attached()){navigation.stop();followMotion.attach();}
			if(wanted && followMotion.blockedFor(now)>=700) {
				// Every direct candidate is blocked: hand over to full navigation.
				followFallback=true;nextDirectFollowCheck=now+1000;
				moved=navigation.follow(owner,formationSlot);
			} else moved=wanted && followMotion.attached();
		} else moved=navigation.follow(owner,formationSlot);
		// Physical progress, not a new route or owner motion, renews the stuck timer.
		boolean recoverable=wanted && canRecoverFollow() && (direct && !followFallback || !navigation.atFollowPosition());
		if(followProgress.stalled(now,bot.getWorldId(),bot.getInstanceId(),
			new PlayerBotNavigation.Point(bot.getX(),bot.getY(),bot.getZ()),recoverable,
			com.aionemu.gameserver.configs.main.PlayerBotConfig.COMPANION_STUCK_RECALL_MS)) {
			followProgress.clear(); // A refused placement gets another complete walking attempt.
			if(PlayerBotRecall.recoverFollow(this)){PlayerBotArbitration.clear(engine);navigation.stop();return true;}
		}
		return moved;
	}
	private boolean canRecoverFollow() {
		return !autonomous() && mission==null && (order==Order.FOLLOW || order==Order.PASSIVE)
			&& !closing && owner.isOnline() && owner.isSpawned() && bot.isSpawned() && !owner.isDead() && !bot.isDead()
			&& owner.getWorldId()==bot.getWorldId() && owner.getInstanceId()==bot.getInstanceId()
			&& !owner.isFlying() && !bot.isFlying() && !owner.isInGlidingState() && !bot.isInGlidingState()
			&& !partyEngaged()
			&& bot.canPerformMove() && !bot.isCasting() && !bot.isTrading() && !bot.isLooting()
			&& !bot.isUsingFlightTransporterOrWindstream() && !owner.isUsingFlightTransporterOrWindstream()
			&& !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ITEM_USE)
			&& !bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ACTION_ITEM_NPC)
			&& (bot.getInteractionTask()==null || !bot.getInteractionTask().isInProgress())
			&& !(bot.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController mover
				&& (mover.traversingHeight() || mover.ridingPlatform()))
			&& !navigation.waitingForTransport() && PlayerBotPartyBehavior.canRelocate(this);
	}

	private boolean withdrawToOwner(long now) {
		PlayerBotRecoveryIntent.clear(bot);
		var hazards = PlayerBotHazards.visible(bot);
		navigation.hazards(hazards);
		boolean hazard = PlayerBotHazards.risk(new PlayerBotNavigation.Point(bot.getX(), bot.getY(), bot.getZ()), hazards) > 0;
		boolean movable = bot.canPerformMove() && !owner.isDead();
		if (fleeUntil > 0 && now >= fleeUntil) {
			fleeUntil = 0; forcedFollow.cancel();
			PlayerBotArbitration.clear(engine); status = "regrouped with owner"; return false;
		}
		if (forcedFollow.regrouped(now, owner.getMoveController().isInMove(),
			followNeeded(),
			owner.getController().isInCombat() || bot.getController().isInCombat(), movable && !hazard)) {
			fleeUntil = 0;
			PlayerBotArbitration.clear(engine); status = "regrouped with owner"; return false;
		}
		// Preserve native aggro; withdraw through normal supported movement rather
		// than clearing enemies, teleporting or changing combat movement speed.
		stand(); withholdDamage = true; bot.setTarget(null);
		PlayerBotItemUse.pause(bot, true);
		if (bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ACTION_ITEM_NPC))
			bot.getObserveController().notifyMoveObservers();
		if (bot.isCasting()) { cancelCharge(); bot.getController().cancelCurrentSkill(null); }
		pets.tick(bot, null, true, false, true);
		engine.tick(State.NON_COMBAT, List.of(new Strategy("manual withdrawal", List.of(trigger(new SimpleAction("withdraw and follow owner", () -> true, () -> {
			if (!movable) { navigation.stop(); status = "waiting to follow owner: movement restricted"; }
			else if (hazard) { if (!navigation.escapeHazards()) navigation.stop(); status = "withdrawing from encounter hazard"; }
			else { followOwner(); status = "withdrawing and following owner"; }
			return true;
		}), MOVE)))), List.of(), 1);
		return true;
	}

	private boolean classTravelling(boolean combat) {
		return PlayerBotAethertech.applies(bot.getPlayerClass()) && !combat && !worldSleepRequested
			&& (navigation.travelling() || !autonomous() && (order==Order.FOLLOW || order==Order.PASSIVE)
				&& !owner.isDead() && owner.getMoveController().isInMove());
	}
 /** The donor's explicit select6 / move7 / open8 noncombat stages. */
 private void addLootTriggers(List<Trigger> triggers,long now){
  var corpse=loot.target(owner,bot,now);
  if(corpse==null){
   triggers.add(trigger(new SimpleAction("select loot target",()->loot.pending() && !bot.isCasting(),
    ()->loot.select(owner,bot,System.currentTimeMillis())),PlayerBotLoot.SELECT_PRIORITY));
   return;
  }
  triggers.add(trigger(new SimpleAction("move to loot "+corpse.getName(),
   ()->loot.possible(bot,corpse) && !bot.isCasting() && bot.canPerformMove()
    && (!PositionUtil.isInRange(bot,corpse,PlayerBotLoot.INTERACTION_DISTANCE,false) || !GeoService.getInstance().canSee(bot,corpse)),
   ()->{stand();boolean moving=navigation.approach(corpse,2.5f);if(!moving && navigation.routeFailed())loot.discard(corpse);return moving;}),PlayerBotLoot.MOVE_PRIORITY));
  triggers.add(trigger(new SimpleAction("open loot "+corpse.getName(),
   ()->loot.possible(bot,corpse) && !bot.isCasting() && PositionUtil.isInRange(bot,corpse,PlayerBotLoot.INTERACTION_DISTANCE,false)
    && GeoService.getInstance().canSee(bot,corpse),()->{
     navigation.stop();stand();if(!loot.collect(bot,corpse))return false;
     nextDecision=System.currentTimeMillis()+PlayerBotLoot.LOOT_DELAY;return true;
    }),PlayerBotLoot.OPEN_PRIORITY));
 }
	private boolean fieldPullAllowed() {
		return !closing && !loot.pending() && !worldSleepRequested && autonomous() && order==Order.FOLLOW && bot.isSpawned() && !bot.isDead() && !bot.isFlying()
			&& (bot.canAttack() || bot.isInState(CreatureState.RESTING)) && !bot.isCasting() && !bot.isLooting() && !bot.isTrading()
			&& PlayerBotFieldCombat.ready(hp(bot),mp(bot),PlayerBotRecoveryIntent.active(bot));
	}
	Action fieldPullAction(Npc candidate,List<Player> party) {
		return new FieldPullAction(candidate,party);
	}
	private final class FieldPullAction implements Action {
		private final Npc candidate;
		private final List<Player> party;
		FieldPullAction(Npc candidate,List<Player> party){this.candidate=candidate;this.party=List.copyOf(party);}
		public String name(){return "select next field target "+candidate.getObjectId();}
		public boolean isUseful(){return fieldPullAllowed() && validEnemy(candidate,party,true);}
		public boolean isPossible(){return isUseful();}
		public boolean execute(){
			if(!isUseful())return false;
			// Commit after loot/recovery/preparation arbitration, then use the
			// normal combat reaction and native offense on the next callback.
			questTarget=candidate.getObjectId();bot.setTarget(candidate);nextDecision=0;
			status="preparing next field fight";return true;
		}
	}

	private Npc chooseTarget(List<Npc> enemies, List<Player> party) {
		// Native Zzz is protected even as the last enemy, before encounter-specific selection.
		boolean dredgionStrategy=PlayerBotDredgion.enabled() && PlayerBotDredgion.aboard(bot);
		boolean bgStrategy=PlayerBotBattlegroundPlay.aboard(bot) && PlayerBotBattlegroundPlay.enabledForMap(bot.getWorldId());
		if (!autonomous() || dredgionStrategy || bgStrategy) enemies=enemies.stream().filter(n->!PlayerBotMarks.nativeCcMarked(owner,n)).toList();
  if(commandedTarget==0){Npc add=PlayerBotSteelRake.adds(enemies);if(add!=null)return add;}
		Npc lab=PlayerBotTheobomosLab.target(bot,role,commandedTarget,enemies);if(lab!=null)return lab;
        Npc adma=PlayerBotAdmaStronghold.target(bot,role,commandedTarget,enemies);if(adma!=null)return adma;
		// Marks (WoW RTI): a crowd-control mark is skipped while other enemies remain;
		// the kill mark ranks like an explicit command, after the tank's rescues.
		long now=System.currentTimeMillis();int count=enemies.size();
		var unmarked=autonomous() ? enemies : enemies.stream().filter(n->n.getObjectId()==commandedTarget || !PlayerBotMarks.leaveAlone(owner,n,count,now)).toList();
		if(!unmarked.isEmpty())enemies=unmarked;
		if(unreachableEnemies!=null && !unreachableEnemies.isEmpty()) {
			var reachable=enemies.stream().filter(n->n.getObjectId()==commandedTarget || !unreachableEnemy(n,now)).toList();
			if(!reachable.isEmpty())enemies=reachable;
		}
		int focus=commandedTarget!=0 || autonomous() ? commandedTarget : PlayerBotMarks.kill(owner);
		if (!autonomous() && commandedTarget==0) {
			int commandMark=focus;
			if (enemies.stream().noneMatch(n->n.getObjectId()==commandMark)) focus=PlayerBotMarks.nativeFocus(owner,enemies);
		}
		if (dredgionStrategy && commandedTarget==0 && autonomous()) {
			Npc objective=PlayerBotDredgion.objectiveFocus(bot,enemies);
			if (objective!=null) focus=objective.getObjectId();
			final var candidateEnemies=enemies;
			boolean cabinIntruder=candidateEnemies.stream().anyMatch(n->n.getY()<=205f && !PlayerBotDredgion.oneDmgObject(n));
			boolean allyInDanger=party.stream().anyMatch(p->!p.isDead() && (p.getY()<=205f || hp(p)<40)
				&& candidateEnemies.stream().anyMatch(n->!PlayerBotDredgion.oneDmgObject(n) && n.getAggroList().isHating(p) && PositionUtil.isInRange(p,n,12)));
			if (!cabinIntruder && !allyInDanger && hp(bot)>=35 && (objective==null || !PlayerBotDredgion.oneDmgObject(objective))) {
				Npc burstObj=candidateEnemies.stream()
					.filter(n->PlayerBotDredgion.oneDmgObject(n) && !PlayerBotDredgion.isFriendlyShield(bot,n) && PlayerBotDredgion.captainAttackAllowed(bot,n) && GeoService.getInstance().canSee(bot,n))
					.min(java.util.Comparator.comparingDouble(n->PositionUtil.getDistance(bot,n)))
					.orElse(null);
				if (burstObj!=null) focus=burstObj.getObjectId();
			}
		} else if (dredgionStrategy && !autonomous() && focus==0) {
			Npc objective=PlayerBotDredgion.companionObjectiveFocus(owner,bot,enemies);
			if (objective!=null) focus=objective.getObjectId();
		}
		if (autonomous()) {
			var event=com.aionemu.gameserver.services.dynamicevents.DynamicEventService.eventOf(bot);
			if (event!=null) {
				var eventEnemies=enemies.stream().filter(n->com.aionemu.gameserver.services.dynamicevents.DynamicEventService.eventOf(n)==event).toList();
				if (!eventEnemies.isEmpty()) {
					var phaseAdds=eventEnemies.stream().filter(n->event.phaseAdd(n.getObjectId())).toList();
					if (!phaseAdds.isEmpty()) enemies=phaseAdds;
					else {
						var destroyTargets=eventEnemies.stream().filter(n->event.destroyTarget(n.getObjectId())).toList();
						enemies=!destroyTargets.isEmpty()?destroyTargets:eventEnemies;
					}
				}
			}
			if (PlayerBotSieges.activeParticipant(bot)) enemies=PlayerBotSieges.focusEnemies(bot,enemies,party,now);
			if (PlayerBotAhserion.activeParticipant(bot)) enemies=PlayerBotAhserion.focusEnemies(bot,enemies,party);
		}
		Npc darkPoeta = PlayerBotDarkPoeta.target(bot, role, focus, enemies);
		if (darkPoeta != null) return darkPoeta;
		Npc endgame = PlayerBotEncounters.target(bot, role, focus, enemies);
		if (endgame != null) return endgame;
  return PlayerBotTargetValues.choose(bot,owner,role,focus,enemies.stream().filter(PlayerBotEncounters::attackable).toList(),party,skills);
	}

	/** PvP shares native cast admission, class rotations, support, pets and movement with PvE. */
	private boolean pvpCombat(Creature target,List<Player> party,List<Player> support,List<Npc> monsters,long now) {
		interruptPublicSupport(true);
		decisionCombat=true;decisionTarget=target.getObjectId();decisionEnemy=target;withholdDamage=false;activePull=null;looseEnemies=0;
		PlayerBotRecoveryIntent.clear(bot);stand();
		if(bot.getInteractionTask()!=null && bot.getInteractionTask().isInProgress()
			|| bot.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ACTION_ITEM_NPC))bot.getObserveController().notifyMoveObservers();
		List<Creature> enemies=new ArrayList<>(monsters);enemies.add(target);
		var hazards=PlayerBotHazards.visible(bot);navigation.hazards(hazards);
		boolean escape=order==Order.FOLLOW && bot.canPerformMove()
			&& PlayerBotHazards.risk(new PlayerBotNavigation.Point(bot.getX(),bot.getY(),bot.getZ()),hazards)>0;
		pets.tick(bot,target,order==Order.FOLLOW,order!=Order.PASSIVE,sleepHeld(target));
		if(bot.isCasting() || now<nextDecision)return true;
		List<Trigger> actions=new ArrayList<>();
		// Fight craft by combat rank (owner 8 Nov): moving, reading casts, timing defense, control and burst.
		int wits=PlayerBotPvpTactics.wits(mistakePercent());
		boolean rangedRole=PlayerBotCombatPosition.ranged(bot.getPlayerClass(),role);
		float reach=Math.max(1.5f,bot.getGameStats().getAttackRange().getCurrent()/1000f);
		var read=PlayerBotPvpTactics.read(bot,target,wits,reach,rangedRole,now);
		if(escape)actions.add(trigger(new SimpleAction("leave dangerous ground during faction fight",()->true,navigation::escapeHazards),ENCOUNTER+15));
		boolean retreat=!com.aionemu.gameserver.services.DuelService.getInstance().isDueling(bot) && pvp.retreat(target);
		if(retreat && order==Order.FOLLOW && bot.canPerformMove())actions.add(trigger(new SimpleAction("retreat from faction pressure",()->pvp.retreat(target),()->{
			var dest=pvp.retreatPoint(target,6f);
			return navigation.evade(dest[0],dest[1],dest[2]);
		}),MOVE+8));
		// Guardrail 1: detect nearby SLEEP/Zzz-held off-targets ONLY (never FEAR or PARALYZE!) to avoid AoE breaks.
		boolean[] sleepNear = { false, false };
		if (bot.getKnownList() != null) bot.getKnownList().streamPlayers().forEach(p -> {
			if (p == bot || p == target || p.isDead() || !p.isSpawned() || !bot.isEnemy(p) || !sleepHeld(p)) return;
			if (PositionUtil.isInRange(target, p, 12)) sleepNear[0] = true;
			if (PositionUtil.isInRange(bot, p, 12)) sleepNear[1] = true;
		});
		for(var entry:skills) {
			if(entry.kind()==SkillKind.TAUNT || entry.kind()==SkillKind.RESURRECT || entry.kind()==SkillKind.UNSUPPORTED)continue;
			var actual=PlayerBotSkills.actualTemplate(bot,entry);if(actual==null)continue;
			SkillKind kind=entry.kind()==SkillKind.PET_ORDER?PlayerBotSkills.classify(actual):entry.kind();
			boolean offense=kind==SkillKind.DAMAGE || kind==SkillKind.CONTROL || kind==SkillKind.TAUNT;
			if(kind==SkillKind.TAUNT || offense && sleepHeld(target))continue;
			if(!adapterAllowed(entry,target))continue;
			if(silenceOrBindBlocked(entry.template()))continue;
			if(offense && actual.getProperties()!=null
				&& actual.getProperties().getTargetType()!=TargetRangeAttribute.ONLYONE
				&& (actual.getProperties().getFirstTarget()==FirstTargetAttribute.ME?sleepNear[1]:sleepNear[0]))continue;
			// Do not pile duplicate stun/silence/control casts on the same enemy while another ally reserved it.
			if(kind==SkillKind.CONTROL && (PlayerBotService.getInstance().isReserved(bot,target,SkillKind.CONTROL) || controlReserved(bot,target)))continue;
			// Skip silence-only casts on already-silenced targets or non-casters that aren't casting.
			if(kind==SkillKind.CONTROL && actual.hasAnyEffect(com.aionemu.gameserver.skillengine.effect.EffectType.SILENCE)
				&& !actual.hasAnyEffect(com.aionemu.gameserver.skillengine.effect.EffectType.STUN,com.aionemu.gameserver.skillengine.effect.EffectType.SLEEP,com.aionemu.gameserver.skillengine.effect.EffectType.FEAR,com.aionemu.gameserver.skillengine.effect.EffectType.PARALYZE)) {
				boolean targetCaster=!(target instanceof Player ep) || PlayerBotCombatPosition.ranged(ep.getPlayerClass(),roleFor(ep.getPlayerClass())) || ep.getPlayerClass()==com.aionemu.gameserver.model.PlayerClass.CLERIC || ep.getPlayerClass()==com.aionemu.gameserver.model.PlayerClass.CHANTER;
				if(!PlayerBotPvpTactics.silenceUseful(true,read.silenced(),targetCaster,read.casting()))continue;
			}
			Creature recipient=offense?target:recipient(entry,support,target,true);
			if(recipient==null)continue;
			double value=priority(entry,recipient,true,support);
			// Wire additive enemy-buff purge scoring into PvP (strips Reflect/Shield/Invuln/Evasion/Resist!).
			double purgeFloor=0;
			if(offense && PlayerBotEnemyUtility.purge(actual)) {
				double rawPurge=PlayerBotEnemyUtility.purgeScore(bot,entry,target);
				double purge=PlayerBotEnemyUtility.purgePriority(bot.getPlayerClass(),rawPurge);
				if(rawPurge>0) {
					if(read.hardReflectOrInvuln())purgeFloor=purge=Math.max(purge,ENCOUNTER+2);
					else if(read.absorbShield())purgeFloor=purge=Math.max(purge,DISPEL+6);
				}
				if(purge>value)value=purge;
				else if(rawPurge<=0 && !PlayerBotEnemyUtility.damagePayload(actual))continue;
			}
			if(saveMana && kind==SkillKind.DAMAGE && mp(bot)<50 && !PlayerBotSkills.canInterrupt(actual))value=0;
			if(kind==SkillKind.CONTROL && PlayerBotPvp.controlUseful(entry,target))
				value=Math.max(value,PlayerBotSpiritmaster.applies(bot.getPlayerClass()) && PlayerBotMarks.isFear(actual) ? INTERRUPT+2 : INTERRUPT-2);
			double planned=value;
			value=pvpTactic(entry,actual,kind,recipient,read,value);
			if(purgeFloor>value)value=purgeFloor;
			if(retreat && offense)value=Math.min(value,HIGH);
			String tactic=pvpTacticName(kind,actual,read,planned,value);
			if(value>0)actions.add(trigger(PlayerBotStrategyComposition.skill(
				new CastAction(entry,recipient,enemies).withSupport(support)
					.onTheMove(PlayerBotPvpTactics.keepsMoving(entry.template().getDuration(),entry.template().isCharge())).tactic(tactic),
				bot,entry,recipient,skills),value));
		}
		if(consumables)for(var item:PlayerBotSupplies.candidates(bot,true))actions.add(trigger(new SimpleAction("use recovery supplies in faction fight",()->!bot.isCasting(),()->{
			if(!PlayerBotSupplies.use(bot,item,true))return false;
			nextDecision=System.currentTimeMillis()+600;
			return true;
		}),PlayerBotSupplies.triggerPriority(bot,item,true,hp(bot),mp(bot))));
		if(!retreat && !sleepHeld(target) && bot.canAttack()) {
			float desired=PlayerBotCombatPosition.desired(bot,role,skills);
			float range=Math.max(1.5f,bot.getGameStats().getAttackRange().getCurrent()/1000f);
			PlayerBotSpacing.observe(bot,target,now);
			if(rangedRole && read.meleeClose())
				actions.add(trigger(new SimpleAction("kite enemy fighter",()->order==Order.FOLLOW && bot.canPerformMove() && !bot.getMoveController().isInMove(),
					()->kite(target,wits)),PlayerBotPvpTactics.kitePriority(wits)));
			else if(PlayerBotCombatPosition.ranged(bot.getPlayerClass(),role) && PlayerBotCombatPosition.tooClose(bot,target,desired))
				actions.add(trigger(new SimpleAction("keep distance from enemy fighter",()->order==Order.FOLLOW && bot.canPerformMove(),()->PlayerBotSpacing.retreat(owner,bot,target,navigation)),MOVE+2));
			if(!rangedRole && read.facing() && PlayerBotPvpTactics.strafeEvery(wits)>0 && PositionUtil.isInAttackRange(bot,target,reach))
				actions.add(trigger(new SimpleAction("circle to the enemy's flank",()->order==Order.FOLLOW && now>=nextStrafe && bot.canPerformMove()
					&& !bot.getMoveController().isInMove(),()->strafe(target,wits,now)),PlayerBotPvpTactics.STRAFE_PRIORITY));
			float reachRange=rangedRole?rangedCastReach(desired,range,target):desired;
			actions.add(trigger(new ReachAction(target,reachRange),MOVE));
			if(reachRange>desired)actions.add(trigger(new ReachAction(target,desired,false),DEFAULT-1));
			actions.add(trigger(new SimpleAction("attack enemy faction",()->validEnemy(target,party,explicitTarget(target))
				&& now>=nextAttack && PositionUtil.isInAttackRange(bot,target,range) && GeoService.getInstance().canSee(bot,target),()->{
				if(!target.getMoveController().isInMove())navigation.stop();bot.setTarget(target);PlayerBotWeaponStance.draw(bot);
				int speed=Math.max(300,bot.getGameStats().getAttackSpeed().getCurrent());
				bot.getController().attackTarget(target,Math.min(500,speed/3),false);nextAttack=System.currentTimeMillis()+speed;
				return true;
			}),DEFAULT));
		}
		status="faction fight: "+target.getName();
		engine.tick(State.COMBAT,List.of(new Strategy("Aion faction combat",actions)),List.of(),48);
		return true;
	}
	/** PvP adjustment of a skill's planned value by the bot's wits (PlayerBotPvpTactics). */
	private double pvpTactic(PlayerBotSkills.Entry entry,com.aionemu.gameserver.skillengine.model.SkillTemplate actual,SkillKind kind,Creature recipient,
		PlayerBotPvpTactics.Read read,double value) {
		boolean interrupts=PlayerBotSkills.canInterrupt(actual);
		return switch(kind) {
			case DEFENSE -> recipient==bot && value>0 ? PlayerBotPvpTactics.defense(read.wits(),read.health(),read.pressured(),read.burst()) : value;
			case CONTROL -> PlayerBotSpiritmaster.applies(bot.getPlayerClass()) && PlayerBotMarks.isFear(actual)
				? PlayerBotPvpTactics.control(read.wits(),value,interrupts,read.casting(),read.answer(),read.held(),
					false,read.rooted(),true,read.rescue(),read.fleeing())
				: PlayerBotPvpTactics.control(read.wits(),value,interrupts,read.casting(),read.answer(),read.held(),
					PlayerBotPvpTactics.rootOnly(actual),read.rooted(),read.window(),read.rescue(),read.fleeing());
			case DAMAGE -> PlayerBotPvpTactics.damage(read.wits(),value,interrupts,read.casting(),read.answer(),read.window(),
				PlayerBotPvpTactics.bigCooldown(entry.template().getCooldown()),read.health()<35,read.warded(actual),
				read.hardReflectOrInvuln(),entry.template().getDuration()>0 || entry.template().isCharge(),read.meleeClose());
			default -> value;
		};
	}
	/** The report and status name of a cast the tactics shaped, or null. */
	private static String pvpTacticName(SkillKind kind,com.aionemu.gameserver.skillengine.model.SkillTemplate actual,PlayerBotPvpTactics.Read read,double planned,double value) {
		if(value<=0)return null;
		if(read.answer() && PlayerBotSkills.canInterrupt(actual) && (kind==SkillKind.CONTROL || kind==SkillKind.DAMAGE))return "interrupt";
		if(kind==SkillKind.DEFENSE)return "defend";
		if(kind==SkillKind.DAMAGE && read.window() && value>planned)return "burst";
		if(kind==SkillKind.CONTROL && PlayerBotPvpTactics.rootOnly(actual) && read.fleeing())return "snare";
		return null;
	}
	/** Ranged kiting: multi-angle obstacle-safe step biased away from enemy and toward nearby allies; instants fire on the move. */
	private boolean kite(Creature target,int wits) {
		float step=PlayerBotPvpTactics.kiteStep(PositionUtil.getDistance(bot,target),PlayerBotPvpTactics.kiteDistance(wits)+1);
		if(autonomous() && !com.aionemu.gameserver.services.DuelService.getInstance().isDueling(bot)) {
			var point=pvp.retreatPoint(target,step);
			if(navigation.evade(point[0],point[1],point[2])){status="faction fight: "+target.getName()+" (kiting)";PlayerBotPvpStats.tactic("kite");return true;}
		}
		var point=PlayerBotPvpTactics.away(bot.getX(),bot.getY(),target.getX(),target.getY(),bot.getHeading(),step);
		if(!autonomous() && PositionUtil.getDistance(owner,point[0],point[1],bot.getZ())>25)return false;
		if(!navigation.evade(point[0],point[1],bot.getZ()))return false;
		status="faction fight: "+target.getName()+" (kiting)";PlayerBotPvpStats.tactic("kite");
		return true;
	}
	/** Skilled melee circle to the flank of an enemy that faces them, at the same reach. */
	private boolean strafe(Creature target,int wits,long now) {
		nextStrafe=now+PlayerBotPvpTactics.strafeEvery(wits);strafeLeft=!strafeLeft;
		float radius=(float)Math.max(1,PositionUtil.getDistance(bot,target));
		var point=PlayerBotPvpTactics.flank(bot.getX(),bot.getY(),target.getX(),target.getY(),radius,strafeLeft);
		if(!autonomous() && PositionUtil.getDistance(owner,point[0],point[1],bot.getZ())>25)return false;
		if(!navigation.track(point[0],point[1],bot.getZ()))return false;
		status="faction fight: "+target.getName()+" (circling)";PlayerBotPvpStats.tactic("strafe");
		return true;
	}

	private boolean validEnemy(Creature enemy,List<Player> party,boolean explicit) {
		return validEnemy(enemy,party,explicit,enemy.getObjectId()==commandedTarget);
	}
	private boolean validEnemy(Creature enemy,List<Player> party,boolean explicit,boolean commanded) {
		if(enemy instanceof Npc npc && npc.getMaster()==npc)return validEnemy(npc,party,explicit,commanded);
		return !forcedFollow() && pvp.allows(enemy,party,explicit || commanded,commanded?Order.FOLLOW:order)
			&& (order!=Order.GUARD || guardPosition==null || PositionUtil.getDistance(enemy,guardPosition.x(),guardPosition.y(),guardPosition.z())<=20);
	}
	private boolean explicitTarget(Creature enemy) {
		return enemy instanceof Npc npc && npc.getMaster()==npc?explicitTarget(npc)
			: enemy.getObjectId()==commandedTarget
				|| enemy instanceof Player duelist && com.aionemu.gameserver.services.DuelService.getInstance().isDueling(bot,duelist);
	}
	private boolean validEnemy(Npc npc, List<Player> party, boolean explicit) {
		return validEnemy(npc, party, explicit, npc.getObjectId() == commandedTarget);
	}
	private boolean validEnemy(Npc npc, List<Player> party, boolean explicit, boolean commanded) {
		// Territory flags are client control objects and their native AI rejects all damage.
		// Their opposing race/quest metadata must never turn them into a combat target.
		if (!PlayerBotTargetEligibility.visible(bot,npc) || PlayerBotTargetEligibility.nonCombatProp(npc)
			|| PlayerBotSteelRakeCaptainTactics.scenery(npc.getNpcId())
			|| npc.getWorldId()==310110000 && npc.getNpcId()==280973 || PlayerBotAdmaStronghold.scenery(npc)
			|| PlayerBotEncounters.scenery(npc)
			|| PlayerBotBattlegroundPlay.isNonCombatObject(bot.getWorldId(),npc)) return false;
		if(!PlayerBotRoadDuty.enemyAllowed(bot,npc))return false;
		boolean dredgionStrategy=autonomous() && PlayerBotDredgion.enabled() && PlayerBotDredgion.aboard(bot);
		if(dredgionStrategy && (!PlayerBotDredgion.captainAttackAllowed(bot,npc) || PlayerBotMarks.nativeCcMarked(bot,npc)))return false;
		if(!autonomous() && PlayerBotDredgion.enabled() && PlayerBotDredgion.aboard(bot)
			&& (PlayerBotDredgion.isFriendlyShield(bot,npc) || !PlayerBotDredgion.captainAttackAllowed(bot,npc)))return false;
		boolean siegeActor = autonomous() && (PlayerBotSieges.activeParticipant(bot) || PlayerBotAhserion.activeParticipant(bot));
		boolean dredgionTrashDeferred = dredgionStrategy && !PlayerBotDredgion.oneDmgObject(npc) && npc.getY() > 205f
			&& !npc.getAggroList().isHating(bot) && (bot.getSummon() == null || !npc.getAggroList().isHating(bot.getSummon()))
			&& PositionUtil.getDistance(bot, npc) > 22
			&& party.stream().noneMatch(p -> !p.isDead() && npc.getAggroList().isHating(p)
				&& (p.getY() <= 205f || hp(p) < 40 && PositionUtil.isInRange(p, npc, 12)));
		boolean partyEngaged = !dredgionTrashDeferred && party.stream().anyMatch(p -> npc.getAggroList().isHating(p)
			|| p.getSummon() != null && npc.getAggroList().isHating(p.getSummon()))
			&& (!siegeActor || npc.getAggroList().isHating(bot) || GeoService.getInstance().canSee(bot, npc));
		boolean mechanicEngaged = PlayerBotBystanders.helping(bot,npc) || PlayerBotDynamicEvents.engaged(bot,npc) || PlayerBotRoadDuty.assisting(bot,npc) || PlayerBotTheobomosLab.mechanicEnemy(bot,npc,party) || PlayerBotAdmaStronghold.mechanicEnemy(bot,npc,party)
			|| PlayerBotDarkPoeta.mechanicEnemy(bot,npc,party) || PlayerBotEncounters.mechanicEnemy(bot,npc,party);
		// PvP objectives: one hook per mode, each with its own switch, so changing one never moves another.
		// World bots only; companions keep fighting what their owner fights.
		mechanicEngaged |= autonomous() && PlayerBotSieges.mechanicEnemy(bot,npc,party);
		mechanicEngaged |= autonomous() && PlayerBotAhserion.mechanicEnemy(bot,npc,party);
		mechanicEngaged |= autonomous() && PlayerBotBases.mechanicEnemy(bot,npc,party);
		mechanicEngaged |= autonomous() && !dredgionStrategy && PlayerBotBattlegroundObjectives.mechanicEnemy(bot,npc,party);
		mechanicEngaged |= autonomous() && PlayerBotDredgion.mechanicEnemy(bot,npc,party);
		mechanicEngaged |= !autonomous() && PlayerBotDredgion.enabled() && PlayerBotDredgion.aboard(bot) && order!=Order.PASSIVE && order!=Order.STAY && PlayerBotDredgion.companionEnemy(owner,bot,npc,party);
		mechanicEngaged |= !autonomous() && PlayerBotBattlegroundPlay.aboard(bot) && PlayerBotBattlegroundPlay.enabledForMap(bot.getWorldId()) && order!=Order.PASSIVE && order!=Order.STAY && PlayerBotBattlegroundPlay.companionEnemy(owner,bot,npc,party);
		mechanicEngaged |= autonomous() && PlayerBotKamar.mechanicEnemy(bot,npc,party);
		mechanicEngaged |= autonomous() && PlayerBotOphidanBridge.mechanicEnemy(bot,npc,party);
		mechanicEngaged |= autonomous() && PlayerBotIronWall.mechanicEnemy(bot,npc,party);
		mechanicEngaged |= autonomous() && PlayerBotIdgelDome.mechanicEnemy(bot,npc,party);
		mechanicEngaged |= autonomous() && PlayerBotArenas.mechanicEnemy(bot,npc,party);
		if (!commanded && !mechanicEngaged && PlayerBotTargetEligibility.passiveObject(npc)) return false;
		boolean engaged = partyEngaged || mechanicEngaged;
		if (siegeActor && !explicit && !commanded) {
			var blocked = activeUnreachable(npc, System.currentTimeMillis());
			if (blocked != null) {
				float reach = blocked.failedRange() > 0 ? Math.min(blocked.failedRange(), effectiveCombatReach()) : effectiveCombatReach();
				if (!PositionUtil.isInRange(bot, npc, reach, false) || !GeoService.getInstance().canSee(bot, npc))
					return false;
			}
		}
		return bot.getKnownList().sees(npc) && PlayerBotRules.canAttack(true, bot.isEnemy(npc), !npc.isDead(), engaged,
			explicit, !commanded && controlled(npc), !commanded && order == Order.PASSIVE, PositionUtil.getDistance(owner, npc),
			PlayerBotDynamicEvents.engaged(bot, npc) ? PlayerBotDynamicEvents.engagedRange(bot)
				: com.aionemu.gameserver.configs.main.PlayerBotWardenConfig.ENABLED && PlayerBotRoadDuty.publicWarden(bot) && engaged ? com.aionemu.gameserver.configs.main.PlayerBotWardenConfig.DISTRESS_RANGE : mission == null ? 45 : PlayerBotMission.range())
			&& npc.getWorldId() == bot.getWorldId() && npc.getInstanceId() == bot.getInstanceId()
			&& npc.getMaster() == npc && (order != Order.GUARD || guardPosition == null
				|| PositionUtil.getDistance(npc, guardPosition.x(), guardPosition.y(), guardPosition.z()) <= 20);
	}
	private boolean explicitTarget(Npc npc) {
		if (questing && PlayerBotPartyBehavior.explicit(bot, npc)) return true;
		if (mission != null && questing && Boolean.TRUE.equals(PlayerBotPartyBehavior.snapshot(this).get("questCombat")) && npc.getObjectId() == questTarget && order == Order.FOLLOW && !owner.isDead()
			&& !owner.getMoveController().isInMove() && PositionUtil.isInRange(owner, npc, PlayerBotMission.range()))
			return com.aionemu.gameserver.questEngine.QuestEngine.getInstance().getRequiredKillNpcIds(bot, mission.quest).contains(npc.getNpcId());
		// A crowd-control or fear mark joins the fight as soon as the party is engaged, so it can be controlled first.
		if (!autonomous() && (PlayerBotMarks.ccMarked(owner, npc)
			|| PlayerBotMarks.fearMarked(owner, npc) && !npc.getEffectController().isUnderFear())
			&& PositionUtil.isInRange(owner, npc, 25) && partyEngaged()) return true;
		return npc.getObjectId() == commandedTarget || questing && npc.getObjectId() == questTarget && order == Order.FOLLOW
			&& Boolean.TRUE.equals(PlayerBotPartyBehavior.snapshot(this).get("questCombat")) && !owner.isDead() && (autonomous() || !owner.getMoveController().isInMove()) && PositionUtil.isInRange(owner, npc, autonomous() ? 45 : 25);
	}

	private Creature recipient(PlayerBotSkills.Entry e, List<Player> party, Creature enemy, boolean combat) {
		return recipient(e,party,enemy,combat,false);
	}
	private Creature recipient(PlayerBotSkills.Entry e, List<Player> party, Creature enemy, boolean combat,boolean requiredByQuest) {
  if(PlayerBotSkillAdapters.managed(e)) {
   if(!combat || enemy==null || !adapterAllowed(e,enemy))return null;
   return e.template().getProperties().getFirstTarget()==FirstTargetAttribute.ME ? bot : enemy;
  }
		if(e.kind()==SkillKind.BUFF && !PlayerBotAethertech.buffAllowed(bot,role,e.template(),combat,classTravelling(combat)))return null;
		if(e.kind()==SkillKind.BUFF && !PlayerBotTownPolicy.buffUseful(e.template(),combat,requiredByQuest))return null;
		if (e.kind() == SkillKind.PET_ORDER) {
			var pet = bot.getSummon();
			if (pet == null || pet.isDead() || pet.isBeingReleased() || pet.isCasting() || pet.getNextSkillOrder() != null) return null;
			var actual = PlayerBotSkills.actualTemplate(bot, e);
			if (actual == null) return null;
			SkillKind kind = PlayerBotSkills.classify(actual);
			if(kind==SkillKind.BUFF && !PlayerBotTownPolicy.buffUseful(actual,combat,requiredByQuest))return null;
			if (kind == SkillKind.DAMAGE || kind == SkillKind.TAUNT || kind == SkillKind.CONTROL) {
				if (enemy == null) return null;
				var actualProps = actual.getProperties();
				if (actualProps != null && actualProps.getFirstTarget() == FirstTargetAttribute.ME
					&& actualProps.getTargetRelation() == com.aionemu.gameserver.skillengine.properties.TargetRelationAttribute.ENEMY
					&& !PositionUtil.isInRange(pet, enemy, 25, false)) return null;
				return enemy;
			}
			if ((kind == SkillKind.HEAL || kind == SkillKind.CLEANSE)
				&& actual.getProperties().getTargetType() == TargetRangeAttribute.AREA)
				return PlayerBotSpiritmaster.petSupportScore(bot, pet, e, actual, party, combat) > 0 ? pet : null;
			Creature friendly = actual.getProperties().getFirstTarget() == FirstTargetAttribute.MYMASTER ? bot : pet;
			return switch (kind) {
				case HEAL -> hp(friendly) < (friendly==bot ? PlayerBotRecoveryPolicy.healthLimit(PlayerBotRecoveryIntent.active(bot),combat) : 85) ? friendly : null;
				case MANA -> mp(friendly) < (friendly==bot ? PlayerBotRecoveryPolicy.manaLimit(PlayerBotRecoveryIntent.active(bot),combat) : 40) ? friendly : null;
				case DEFENSE -> hp(friendly) < 35 ? friendly : null;
				case BUFF -> !hasActualBuff(friendly, actual) ? friendly : null;
				case CLEANSE -> PlayerBotSkills.canCleanse(new PlayerBotSkills.Entry(actual, actual.getLvl(), kind, e.range()), friendly) ? friendly : null;
				default -> null;
			};
		}
		if (e.template().getProperties().getFirstTarget() == FirstTargetAttribute.MYPET) {
			var pet = bot.getSummon();
			if (pet == null || pet.isDead() || pet.isBeingReleased()) return null;
			return switch (e.kind()) {
				case HEAL -> hp(pet) < 85 ? pet : null;
				case CLEANSE -> PlayerBotSkills.canCleanse(e, pet) || PlayerBotHealing.heals(e) && hp(pet) < 65 ? pet : null;
				case DEFENSE -> hp(pet) < 35 && !hasBuff(pet, e) ? pet : null;
				case BUFF -> !hasBuff(pet, e) && canAddBuff(pet, e) ? pet : null;
				default -> null;
			};
		}
		if (e.kind() == SkillKind.DEFENSE) return PlayerBotDefense.recipient(bot, e, party, combat);
		if (e.kind() == SkillKind.CONTROL && PlayerBotMarks.isFear(e.template())) {
			if (PlayerBotPvp.playerOwned(enemy)) return enemy;
			if (combat && !autonomous()) {
				Npc feared = PlayerBotMarks.fearTarget(owner);
				if (feared != null && PositionUtil.isInRange(owner, feared, 25)) return feared;
			}
			return null;
		}
		if (e.kind() == SkillKind.CONTROL && combat && !autonomous() && PlayerBotMarks.longControl(e.template())) {
			Npc held = PlayerBotMarks.controlTarget(owner);
			if (held != null && PositionUtil.isInRange(owner, held, 25)) return held;
		}
		if (e.kind() == SkillKind.DAMAGE || e.kind() == SkillKind.CONTROL) {
			// These helpers only reason about monsters; a player target keeps its direct path.
			Npc mob = enemy instanceof Npc npc ? npc : null;
			Creature pursuer = PlayerBotDefense.peelRecipient(bot, role, e, mob);
			return pursuer != null ? pursuer : PlayerBotEnemyUtility.recipient(bot, e, mob);
		}
		if (e.kind() == SkillKind.TAUNT) return enemy;
		if (PlayerBotHealing.managed(e)) {
			if (e.kind() == SkillKind.HEAL && focusHealTargetId != 0
				&& party.stream().noneMatch(p -> !p.isDead() && p.isSpawned() && hp(p) < 35)) {
				Player focused = party.stream().filter(p -> p.getObjectId() == focusHealTargetId && !p.isDead() && p.isSpawned()).findFirst().orElse(null);
				if (focused != null && PlayerBotHealing.needs(bot, e, focused, party, combat)
					&& PlayerBotHealing.reachable(bot, e, focused)) return focused;
			}
			return PlayerBotHealing.recipient(bot, e, party, combat);
		}
		if (e.kind() == SkillKind.RESURRECT) return PlayerBotHealing.resurrection(bot, e, party,
			combat || !autonomous() && partyEngaged());
		// WoW action usefulness precedes expensive admission. Re-read benefit here
		// and again in CastAction; never retain health, auras or visibility across decisions.
		List<Player> allowed = switch(e.kind()) {
			case HEAL -> PlayerBotSupport.allowed(bot,e,party,p->!p.isDead() && hp(p)<85 && !PlayerBotService.getInstance().isReserved(bot,p,SkillKind.HEAL));
			case MANA -> !PlayerBotHealing.combatSafe(e.template(),combat) ? List.of()
				: PlayerBotSupport.allowed(bot,e,party,p->!p.isDead() && mp(p)<PlayerBotHealing.manaLimit(bot,p,combat) && !hasBuff(p,e));
			case CLEANSE -> PlayerBotSupport.allowed(bot,e,party,p->!p.isDead() && !PlayerBotService.getInstance().isReserved(bot,p,SkillKind.CLEANSE) && PlayerBotDispel.score(e,p)>0);
			case DEFENSE -> PlayerBotSupport.allowed(bot,e,party,p->!p.isDead() && hp(p)<35 && !hasBuff(p,e));
			case BUFF -> !PlayerBotChanter.dpBuffAllowed(bot, e.template(), enemy, enemyCount, combat)
				|| !PlayerBotChanter.rageSpellGate(bot, role, e.template(), party)
				|| combat && !PlayerBotCombatBuffs.useful(bot.getPlayerClass(),role,e.template(),hp(bot),mp(bot)) ? List.of()
				: PlayerBotSupport.allowed(bot,e,party,p->!p.isDead() && !hasBuff(p,e)
					&& (canAddBuff(p,e) || p==bot && PlayerBotChanter.evictForSwap(bot,e.template(),party,combat)!=null));
			case RESURRECT -> combat ? List.of() : PlayerBotSupport.allowed(bot,e,party,p->p.isDead() && !p.getResStatus());
			default -> List.of();
		};
		return switch (e.kind()) {
			// Spiritmaster summoning respects MP floor, target durability and backoff so bots never spam-resummon OOM.
			case SUMMON -> PlayerBotSpiritmaster.applies(bot.getPlayerClass())
				? (PlayerBotSpiritmaster.canSummon(bot, enemy, combat, !autonomous() && owner.getMoveController().isInMove(), lastSummonAt, System.currentTimeMillis()) ? bot : null)
				: (!combat && bot.getSummon() == null ? bot : null);
			case MODE -> !PlayerBotRecoveryIntent.active(bot) && !bot.isInRobotMode() && bot.getEquipment().getMainHandWeapon() != null
				&& bot.getEquipment().getMainHandWeapon().getItemSkinTemplate().getRobotId() > 0 ? bot : null;
			case RECOVERY -> bot.getEffectController().isInAnyAbnormalState(AbnormalState.CANT_ATTACK_STATE)
				|| bot.getEffectController().isInAnyAbnormalState(AbnormalState.CANT_MOVE_STATE) ? bot : null;
			case HEAL -> allowed.stream().filter(p -> !p.isDead() && hp(p) < 85 && !PlayerBotService.getInstance().isReserved(bot, p, SkillKind.HEAL))
				.min(Comparator.comparingDouble(PlayerBotSession::hp)).orElse(null);
			case MANA -> allowed.stream().filter(p -> !p.isDead() && mp(p) < PlayerBotHealing.manaLimit(bot,p,combat)
    && !hasBuff(p,e)).min(Comparator.comparingDouble(PlayerBotSession::mp)).orElse(null);
			case CLEANSE -> allowed.stream().filter(p -> !p.isDead() && !PlayerBotService.getInstance().isReserved(bot, p, SkillKind.CLEANSE)
				&& PlayerBotDispel.score(e, p) > 0).max(Comparator.comparingDouble(p -> PlayerBotDispel.score(e, p))).orElse(null);
			case RESURRECT -> combat ? null : allowed.stream().filter(p -> p.isDead() && !p.getResStatus()).findFirst().orElse(null);
			case DEFENSE -> allowed.stream().filter(p -> !p.isDead() && hp(p) < 35 && !hasBuff(p, e)).min(Comparator.comparingDouble(PlayerBotSession::hp)).orElse(null);
			case BUFF -> !PlayerBotChanter.dpBuffAllowed(bot, e.template(), enemy, enemyCount, combat)
				|| !PlayerBotChanter.rageSpellGate(bot, role, e.template(), party)
				|| combat && !PlayerBotCombatBuffs.useful(bot.getPlayerClass(), role, e.template(), hp(bot), mp(bot)) ? null
				: allowed.stream().filter(p -> !p.isDead() && !hasBuff(p, e)
					&& (canAddBuff(p, e) || p == bot && PlayerBotChanter.evictForSwap(bot, e.template(), party, combat) != null))
				.findFirst().orElse(null);
			default -> null;
		};
	}

	private double priority(PlayerBotSkills.Entry e, Creature recipient, boolean combat, List<Player> party) {
		boolean hostile = e.kind() == SkillKind.DAMAGE || e.kind() == SkillKind.TAUNT;
		if (recipient instanceof Npc npc && !autonomous()) {
			if (!PlayerBotMarks.nativeSkillAllowed(owner,npc,PlayerBotSkills.actualTemplate(bot,e))) return 0;
			// Crowd-control mark (WoW moon): only control it, never break it with damage.
			if (hostile && npc.getObjectId() != commandedTarget && PlayerBotMarks.leaveAlone(owner, npc, enemyCount, System.currentTimeMillis())) return 0;
			if (e.kind() == SkillKind.CONTROL && (PlayerBotMarks.keepControlled(owner, npc, e.template())
				|| PlayerBotMarks.keepFeared(owner, npc, e.template()))) return INTERRUPT + 5;
		}
		double value = basePriority(e, recipient, combat, party);
		if (e.kind() == SkillKind.HEAL && focusHealTargetId != 0 && recipient.getObjectId() == focusHealTargetId && value > 0)
			value += 4.0;
		var pulled = activePull;
		// Pull: tag from range when a ranged single-target skill is ready, then walk it back.
		if (pulled != null && hostile && recipient == pulled.npc && pulled.taggedAt == 0 && rangedPullReady && e.range() < com.aionemu.gameserver.configs.main.PlayerBotConfig.TANK_PULL_RANGE)
			return Math.min(value, 1);
		if (role == Role.TANK && hostile && looseEnemies >= Math.max(2, com.aionemu.gameserver.configs.main.PlayerBotConfig.TANK_AREA_THREAT_MIN) && !PlayerBotSorcerer.singleTarget(e.template())) {
			// An area taunt is worth casting for the loose enemies even when the main target is held.
			double bonus = PlayerBotTank.areaBonus(PlayerBotSkills.actualTemplate(bot, e), e.level(), looseEnemies);
			if (bonus > 0 && (value > 0 || e.kind() == SkillKind.TAUNT)) value = Math.max(value, e.kind() == SkillKind.TAUNT ? 40 : 0) + bonus;
		}
		return value;
	}
	private double basePriority(PlayerBotSkills.Entry e, Creature recipient, boolean combat, List<Player> party) {
  boolean tacticalSkill=PlayerBotSkillAdapters.managed(e) || e.template().hasAnyEffect(com.aionemu.gameserver.skillengine.effect.EffectType.MAGICCOUNTERATK,com.aionemu.gameserver.skillengine.effect.EffectType.HEALCASTORONATTACKED,com.aionemu.gameserver.skillengine.effect.EffectType.BIND,com.aionemu.gameserver.skillengine.effect.EffectType.BLIND,com.aionemu.gameserver.skillengine.effect.EffectType.CURSE,com.aionemu.gameserver.skillengine.effect.EffectType.SLOW);
  Creature enemy=tacticalSkill && bot.isEnemy(recipient)?recipient:null;
  if(PlayerBotSkillAdapters.managed(e) && enemy==null && decisionEnemy!=null)enemy=decisionEnemy;
  if(enemy!=null) {
   double tactical=PlayerBotSkillAdapters.priority(bot,role,e,enemy);
   if(!Double.isNaN(tactical))return withholdDamage?0:tactical;
  }
		double chanterSupport = PlayerBotChanter.support(bot,role,e,recipient,party,combat);
		if (!Double.isNaN(chanterSupport)) return chanterSupport;
		double clericSupport = PlayerBotCleric.support(bot,e,recipient,party,combat);
		if (!Double.isNaN(clericSupport)) return clericSupport;
		double classSupport = PlayerBotSorcerer.support(bot,role,e,recipient,combat);
		if (!Double.isNaN(classSupport)) return classSupport;
		double rotationSupport = PlayerBotClassRotations.support(bot,role,e,recipient,combat);
		if (!Double.isNaN(rotationSupport)) return rotationSupport;
		if (e.kind() == SkillKind.DEFENSE) return PlayerBotDefense.priority(bot, e, recipient, combat, party);
		if (e.kind() == SkillKind.DAMAGE && PlayerBotEnemyUtility.purge(e.template())) {
			if (role == Role.HEALER && injuredAllyInReach(party, 85)) return 0;
			double rawPurge = PlayerBotEnemyUtility.purgeScore(bot, e, recipient);
			if (withholdDamage && rawPurge < 8) return 0;
			double purge = PlayerBotEnemyUtility.purgePriority(bot.getPlayerClass(), rawPurge);
			if (purge > 0 || !PlayerBotEnemyUtility.damagePayload(e.template())) return purge;
		}
		return switch (e.kind()) {
			case SUMMON -> PlayerBotSpiritmaster.applies(bot.getPlayerClass())
				? PlayerBotSpiritmaster.summonPriority(e.template(), combat)
				: HIGH + 4 + Math.min(3, Math.max(0, e.template().getLvl()) / 5.0);
			case PET_ORDER -> petOrderPriority(e, recipient, party);
			case MODE -> MOVE + 4;
			case RECOVERY -> recoveryPriority(e.template(), recipient, combat);
			case HEAL -> PlayerBotHealing.priority(bot, e, recipient, party,combat);
			case MANA -> HIGH + 1;
			case DEFENSE -> EMERGENCY + 1;
			case CLEANSE -> PlayerBotHealing.priority(bot, e, recipient, party,combat);
			case RESURRECT -> HIGH;
			case BUFF -> (combat && role==Role.TANK && PlayerBotTank.hateBuff(e.template()) ? DISPEL+2 : combat ? HIGH + 5 : NORMAL) + Math.min(2, Math.max(0, e.template().getLvl()) / 10.0);
			case TAUNT -> role == Role.TANK ? PlayerBotTank.priority(bot,e,recipient,party) : 0;
			case CONTROL -> PlayerBotMarks.isFear(e.template()) && !PlayerBotPvp.playerOwned(recipient) ? 0
				: Math.max(PlayerBotSkills.canInterrupt(e.template()) ? PlayerBotEnemyUtility.interruptPriority(bot.getPlayerClass(), recipient) : 0,
					PlayerBotDefense.peelPriority(bot, role, e, recipient));
			case DAMAGE -> withholdDamage && !(recipient.isCasting() && PlayerBotSkills.canInterrupt(e.template())) ? 0
				: saveMana && mp(bot) < 50 && !(recipient.isCasting() && PlayerBotSkills.canInterrupt(e.template())) ? 0
				: role == Role.HEALER && (Boolean.FALSE.equals(healerDpsOverride)
					|| injuredAllyInReach(party, Boolean.TRUE.equals(healerDpsOverride) ? 50 : 70)) ? 0
				: Math.max((recipient.isCasting() && PlayerBotSkills.canInterrupt(e.template()) ? PlayerBotEnemyUtility.interruptPriority(bot.getPlayerClass(), recipient)
					+ damageFitness(e, recipient) : PlayerBotOffense.routine(bot,e,recipient,skills,damageFitness(e,recipient)))
					+ (role==Role.TANK ? PlayerBotTank.priority(bot,e,recipient,party) : 0), PlayerBotDefense.peelPriority(bot, role, e, recipient));
			default -> 0;
		};
	}

	private double recoveryPriority(com.aionemu.gameserver.skillengine.model.SkillTemplate template, Creature recipient, boolean combat) {
		if (!combat) return 0;
		if (PlayerBotSkills.isMajorSurvival(template)) {
			// Reserve 5-min INVULNERABLEWING survival CDs for real danger (<35% HP or multi-attacker pressure), never healthy trash staggers.
			long attackers = bot.getKnownList() == null ? 0 : bot.getKnownList().streamPlayers()
				.filter(p -> !p.isDead() && p.isSpawned() && bot.isEnemy(p) && p.getTarget() == bot && PositionUtil.isInRange(bot, p, 30)).count();
			return hp(bot) < 35 || attackers >= 2 && hp(bot) < 60 ? EMERGENCY + 6 : 0;
		}
		if (PlayerBotSkills.isRemoveShock(template)) {
			// Prioritize Remove Shock cleanly on real shock/stun/aerial CCs; never waste it on a healthy non-PvP scratch.
			boolean pvpThreat = recipient != null && PlayerBotPvp.playerOwned(recipient);
			return pvpThreat || hp(bot) < 65 || bot.getEffectController().isInAnyAbnormalState(AbnormalState.ANY_STUN)
				? EMERGENCY + 12 : EMERGENCY + 4;
		}
		return EMERGENCY + 10;
	}
	private double damageFitness(PlayerBotSkills.Entry e, Creature recipient) {
		var weapon = bot.getEquipment().getMainHandWeapon();
		double baseDamage = weapon == null ? bot.getGameStats().getStatsTemplate().getAttack()
			: weapon.getItemTemplate().getWeaponStats().getMeanDamage();
		var context = new PlayerBotRotation.Context(bot.getPlayerClass(), role, hp(bot), mp(bot), hp(recipient),
			recipient.getLifeStats().getMaxHp(), baseDamage, 1, recipient.isCasting(), recipient.getTarget() instanceof Player p && roleFor(p.getPlayerClass()) == Role.TANK);
		var actual = PlayerBotSkills.actualTemplate(bot, e);
		return PlayerBotRotation.score(actual, e.level(), context);
	}
	private double petOrderPriority(PlayerBotSkills.Entry entry, Creature target, List<Player> party) {
		var actual = PlayerBotSkills.actualTemplate(bot, entry);
		if (actual == null) return 0;
		if (PlayerBotEnemyUtility.purge(actual)) {
			if (withholdDamage) return 0;
			double purge = PlayerBotEnemyUtility.purgePriority(bot.getPlayerClass(), PlayerBotEnemyUtility.purgeScore(bot.getSummon(),
				new PlayerBotSkills.Entry(actual, actual.getLvl(), PlayerBotSkills.classify(actual), entry.range()), target));
			if (purge > 0 || !PlayerBotEnemyUtility.damagePayload(actual)) return purge;
		}
		SkillKind actualKind = PlayerBotSkills.classify(actual);
		if ((actualKind == SkillKind.HEAL || actualKind == SkillKind.CLEANSE)
			&& actual.getProperties().getTargetType() == TargetRangeAttribute.AREA)
			return PlayerBotSpiritmaster.petSupportScore(bot, bot.getSummon(), entry, actual, party, true);
		return switch (actualKind) {
			case HEAL -> healPriority(hp(target), false);
			case MANA -> HIGH + 1;
			case DEFENSE -> EMERGENCY + 1;
			case CLEANSE -> DISPEL + PlayerBotDispel.score(new PlayerBotSkills.Entry(actual, actual.getLvl(), SkillKind.CLEANSE, entry.range()), target);
			case TAUNT -> PlayerBotSpiritmaster.allowPetTaunt(bot, role, target, party) ? DISPEL : 0;
			case CONTROL -> target.isCasting() ? INTERRUPT : 0;
			case DAMAGE -> withholdDamage && !(target.isCasting() && PlayerBotSkills.canInterrupt(actual)) ? 0
				: (target.isCasting() && PlayerBotSkills.canInterrupt(actual) ? INTERRUPT : HIGH) + damageFitness(entry, target);
			case BUFF -> NORMAL;
			default -> 0;
		};
	}

 private boolean adapterAllowed(PlayerBotSkills.Entry e,Creature enemy) {
  if(PlayerBotAethertech.chargingActivation(e.template()) && e.kind()==SkillKind.BUFF)return true;
  if(PlayerBotSkillAdapters.family(e.template())==PlayerBotSkillAdapters.Family.NONE && !e.template().hasAnyEffect(com.aionemu.gameserver.skillengine.effect.EffectType.MAGICCOUNTERATK,com.aionemu.gameserver.skillengine.effect.EffectType.HEALCASTORONATTACKED))return true;
  boolean duty=PlayerBotSkillAdapters.family(e.template())==PlayerBotSkillAdapters.Family.HIDE && (forcedFollow() || mission!=null || questTarget!=0 || PlayerBotFindGroup.committed(bot)
   || com.aionemu.gameserver.services.dynamicevents.DynamicEventService.eventOf(bot)!=null
   || !autonomous() && order==Order.FOLLOW && (owner.getMoveController().isInMove() || followNeeded()));
  if(!PlayerBotSkillAdapters.allowed(bot,e,enemy,duty,skills))return false;
  if(PlayerBotSkillAdapters.managed(e) && withholdDamage)return false;
  long now=System.currentTimeMillis();
  if(PlayerBotSkillAdapters.deploy(e.template()) && (now<nextDeployment || now<deployments.getOrDefault(PlayerBotSkillAdapters.key(e.template()),0L)))return false;
  if(e.kind()==SkillKind.STEALTH && (now<nextStealth || hasBuff(bot,e)))return false;
  if(e.kind()==SkillKind.COMBAT_BUFF && (hasBuff(bot,e) || !canAddBuff(bot,e)))return false;
  if(PlayerBotSkillPosition.movement(e.template()) && order!=Order.FOLLOW)return false;
  return true;
 }
 private boolean safeDeployment(PlayerBotSkills.Entry e,Creature enemy,List<? extends Creature> engaged) {
  if(!PlayerBotSkillAdapters.deploy(e.template()))return true;
  if(enemy==null || !PlayerBotSkillPosition.deploymentAllowed(bot,e.template(),enemy,navigation))return false;
  var payloads=PlayerBotSkillAdapters.payloads(e.template());
  if(payloads.isEmpty())return false;
  var point=PlayerBotSkillPosition.placement(bot,e.template(),enemy);
  if(point==null)return false;
  boolean offensive=PlayerBotSkillAdapters.offensive(e.template());
  if(!offensive)return true;
  boolean area=PlayerBotSkillAdapters.family(e.template())!=PlayerBotSkillAdapters.Family.SERVANT
   || payloads.stream().anyMatch(t->t.getProperties()!=null && t.getProperties().getTargetType()!=TargetRangeAttribute.ONLYONE);
  if(!area)return enemy instanceof Npc npc ? payloads.stream().allMatch(t->PlayerBotEncounters.allowsSkill(bot,npc,t,0)) : true;
  if(!areaSkills)return false;
  float radius=Math.max(5,PlayerBotSkillAdapters.radius(e.template()));
  if(PositionUtil.getDistance(enemy,point.x(),point.y(),point.z())>radius)return false;
  boolean[] safe={true};
  bot.getKnownList().forEachObject(object->{
   if(!(object instanceof Creature other) || other.isDead() || !bot.isEnemy(other)
    || other instanceof Npc prop && (PlayerBotTargetEligibility.nonCombatProp(prop) || PlayerBotTargetEligibility.passiveObject(prop) && !PlayerBotDredgion.oneDmgObject(prop))
    || !(PositionUtil.isInRange(other,point.x(),point.y(),point.z(),radius) || PositionUtil.isInRange(other,enemy,radius)))return;
   if(!engaged.contains(other) || controlled(other) || !validEnemy(other,party(),explicitTarget(other))) {safe[0]=false;return;}
   if(other instanceof Npc npc && (!autonomous() && PlayerBotMarks.ccMarked(owner,npc)
    || payloads.stream().anyMatch(t->!PlayerBotEncounters.allowsSkill(bot,npc,t,0))))safe[0]=false;
  });
  return safe[0];
 }

	private boolean safeArea(PlayerBotSkills.Entry e, Creature target, List<? extends Creature> engaged) {
		if (e.template().isCharge()) {
			var condition = e.template().getSkillChargeCondition();
			var stages = com.aionemu.gameserver.dataholders.DataManager.SKILL_CHARGE_DATA.getChargedSkillEntry(condition.getValue());
			if (stages == null) return false;
			for (var stage : stages.getSkills())
				if (!safeAreaTemplate(com.aionemu.gameserver.dataholders.DataManager.SKILL_DATA.getSkillTemplate(stage.getId()), target, engaged, bot)) return false;
			return true;
		}
		var actual = PlayerBotSkills.actualTemplate(bot, e);
		return safeAreaTemplate(actual, target, engaged, e.kind() == SkillKind.PET_ORDER ? bot.getSummon() : bot);
	}
	private boolean safeAreaTemplate(com.aionemu.gameserver.skillengine.model.SkillTemplate template, Creature target, List<? extends Creature> engaged, Creature effector) {
		if (template == null || template.getProperties() == null || effector == null) return false;
		var p = template.getProperties();
		boolean hostile = p.getTargetRelation() == com.aionemu.gameserver.skillengine.properties.TargetRelationAttribute.ENEMY;
		if (!hostile || p.getTargetType() == TargetRangeAttribute.ONLYONE) return true;
		// Tanks gather several loose enemies with area threat (WoW Thunder Clap /
		// Consecration) even with area attacks off; the safety scan below still applies.
		boolean tankThreat = role == Role.TANK && effector == bot && looseEnemies >= Math.max(2, com.aionemu.gameserver.configs.main.PlayerBotConfig.TANK_AREA_THREAT_MIN)
			&& (template.hasAnyEffect(com.aionemu.gameserver.skillengine.effect.EffectType.HOSTILEUP, com.aionemu.gameserver.skillengine.effect.EffectType.PROVOKER)
				|| PlayerBotTank.enmity(template, template.getLvl()) > 0);
		if (!areaSkills && !tankThreat) return false;
		float radius = Math.max(5, Math.max(p.getEffectiveDist(), Math.max(p.getEffectiveRange(), p.getTargetDistance())));
		boolean[] safe = { true };
		bot.getKnownList().forEachObject(object -> {
			if (object instanceof Creature other && !other.isDead() && bot.isEnemy(other)
				&& !(other instanceof Npc prop && (PlayerBotTargetEligibility.nonCombatProp(prop) || PlayerBotTargetEligibility.passiveObject(prop) && !PlayerBotDredgion.oneDmgObject(prop)))
				&& (PositionUtil.isInRange(target, other, radius) || PositionUtil.isInRange(effector, other, radius)))
				if (!engaged.contains(other) || controlled(other) || !validEnemy(other,party(),explicitTarget(other))
					|| other instanceof Npc npc && (!autonomous() && PlayerBotMarks.ccMarked(owner,npc)
					 || !PlayerBotEncounters.allowsSkill(effector,npc,template,0))) safe[0] = false;
		});
		return safe[0];
	}

	boolean recruit() { return recruit; }

	private int mistakePercent() {
		if (!generated && !world()) return 0;
		long now = System.currentTimeMillis();
		if (now >= mistakeChecked) { mistakePercent = PlayerBotGrowth.mistakePercent(bot); mistakeChecked = now + 30000; }
		return mistakePercent;
	}

	private final class CastAction implements Action {
		private final PlayerBotSkills.Entry entry;
		private final Creature recipient;
		private final List<? extends Creature> enemies;
  private Creature fightTarget() { return bot.isEnemy(recipient)?recipient:decisionEnemy!=null && enemies.contains(decisionEnemy) && decisionEnemy.isSpawned() && !decisionEnemy.isDead()?decisionEnemy:enemies.stream().filter(n->n.isSpawned() && !n.isDead() && bot.isEnemy(n)).findFirst().orElse(null); }
		CastAction(PlayerBotSkills.Entry entry, Creature recipient, List<? extends Creature> enemies) { this.entry = entry; this.recipient = recipient; this.enemies = enemies; }
		private List<Player> supportSnapshot;
		private boolean mistaken;
		/** PvP: an instant skill keeps the bot's stride (owner 8 Nov: no more standing still to cast). */
		private boolean onTheMove;
		private String tactic;
		private CastAction withSupport(List<Player> support) { supportSnapshot=List.copyOf(support);return this; }
		private CastAction onTheMove(boolean instant) { onTheMove=instant;return this; }
		private CastAction keepStride(boolean instant) { onTheMove=instant;return this; }
		private CastAction tactic(String name) { tactic=name;return this; }
		@Override public String name() { return "cast " + entry.template().getName() + " (" + entry.template().getSkillId() + ") -> " + recipient.getName(); }
		private com.aionemu.gameserver.skillengine.model.SkillTemplate chanterSwap() {
			if (entry.kind() != SkillKind.BUFF || recipient != bot || !PlayerBotChanter.applies(bot.getPlayerClass()) || !PlayerBotChanter.mantra(entry.template())) return null;
			boolean inCombat = !enemies.isEmpty() || bot.getController() != null && bot.getController().isInCombat();
			List<Player> members = supportSnapshot != null ? supportSnapshot : PlayerBotTeams.members(bot);
			return PlayerBotChanter.evictForSwap(bot, entry.template(), members, inCombat);
		}
		@Override public boolean isUseful() {
			var actual = PlayerBotSkills.actualTemplate(bot, entry);
			if (actual == null || !adapterAllowed(entry,fightTarget())) return false;
			if (entry.kind() == SkillKind.BUFF && !PlayerBotChanter.dpBuffAllowed(bot, actual, fightTarget(), enemies.size(),
				!enemies.isEmpty() || bot.getController() != null && bot.getController().isInCombat())) return false;
			if (entry.kind() == SkillKind.BUFF && !PlayerBotChanter.rageSpellGate(bot, role, actual,
				supportSnapshot != null ? supportSnapshot : PlayerBotTeams.members(bot))) return false;
			if (!bot.isEnemy(recipient) && recipient.getMaster() instanceof Player && !PlayerBotSupport.recipientAllowed(bot,recipient)) return false;
			if (entry.kind()==SkillKind.RESURRECT && !resurrectionAllowed(recipient,!enemies.isEmpty())) return false;
			if (!autonomous() && recipient instanceof Npc held && !PlayerBotMarks.nativeSkillAllowed(owner,held,actual)) return false;
			if(bot.isEnemy(recipient) && !validEnemy(recipient,party(),explicitTarget(recipient)))return false;
			if(mistaken)return mistakeAllowed(actual);
			if((entry.kind()==SkillKind.BUFF || entry.kind()==SkillKind.PET_ORDER && PlayerBotSkills.classify(actual)==SkillKind.BUFF)
				&& !PlayerBotCombatBuffs.nonCombatUseful(actual) && !PlayerBotTownPolicy.buffUseful(actual,
					enemies.stream().anyMatch(n->n.isSpawned() && !n.isDead() && n.getWorldId()==bot.getWorldId()
					 && n.getInstanceId()==bot.getInstanceId() && bot.isEnemy(n) && bot.getKnownList().sees(n)),
					questing && order==Order.FOLLOW && PlayerBotQuestActions.skills(owner,bot).contains(entry.template().getSkillId())))return false;
			if(PlayerBotSkills.questTransformation(entry) && (!questing || order!=Order.FOLLOW || !PlayerBotQuestActions.skills(owner,bot).contains(entry.template().getSkillId())))return false;
			if (PlayerBotSpiritmaster.applies(bot.getPlayerClass()) && (entry.kind() == SkillKind.BUFF || entry.kind() == SkillKind.PET_ORDER)
				&& !PlayerBotSpiritmaster.idleUseful(bot,entry,recipient,!enemies.isEmpty() || bot.getController().isInCombat())) return false;
			if (!PlayerBotEnemyUtility.useful(bot, entry, recipient)) return false;
			if (!PlayerBotDefense.useful(bot, role, entry, recipient, enemies)
				&& !(recipient instanceof Npc held && !autonomous()
					&& (PlayerBotMarks.keepControlled(owner, held, entry.template())
						|| PlayerBotMarks.keepFeared(owner, held, entry.template())))) return false;
			if (!PlayerBotOffense.useful(bot, entry, recipient, skills)) return false;
			if (recipient instanceof Npc npc && bot.isEnemy(npc) && (!PlayerBotEncounters.allowsSkill(bot, npc, actual, Math.max(0, entry.template().getDuration()) + 750L)
				|| entry.kind() == SkillKind.PET_ORDER && (bot.getSummon() == null || !PlayerBotEncounters.allowsAttack(bot.getSummon(), npc)))) return false;
			if (entry.kind() == SkillKind.PET_ORDER && !actual.isPassive() && hasActualBuff(recipient, actual)) return false;
			return recipient.isSpawned() && (recipient.isDead() == (entry.kind() == SkillKind.RESURRECT)) && !bot.isCasting()
				// Resource-aware offense usefulness above owns rune decisions; the old
				// ClassCombat gate contradicted four-rune, expiry and no-builder choices.
				&& (entry.kind() != SkillKind.BUFF || canAddBuff(recipient, entry) || chanterSwap() != null)
				// Periodic/hybrid effects have expiry/rank checks in Offense.useful;
				// nonperiodic attacks retain the existing duplicate-debuff veto.
				&& (entry.kind() != SkillKind.DAMAGE || PlayerBotOffense.periodic(actual) || !hasActualBuff(recipient, actual))
				&& (!recipient.isCasting() || !PlayerBotSkills.canInterrupt(entry.template())
					|| !PlayerBotService.getInstance().isReserved(bot, recipient, SkillKind.CONTROL) && !controlReserved(bot, recipient))
				&& (!PlayerBotHealing.managed(entry) || (supportSnapshot==null
					? PlayerBotHealing.useful(bot, entry, recipient,!enemies.isEmpty() || pvp.active()) : PlayerBotHealing.useful(bot, entry, recipient, supportSnapshot,!enemies.isEmpty() || pvp.active())))
				&& (entry.kind() != SkillKind.MANA || PlayerBotHealing.combatSafe(entry.template(), !enemies.isEmpty() || pvp.active()))
				&& (entry.kind() != SkillKind.BUFF && entry.kind() != SkillKind.PET_ORDER || !hasBuff(recipient, entry))
				&& (PlayerBotHealing.managed(entry) || !PlayerBotService.getInstance().isReserved(bot, recipient, entry.kind())
					&& (entry.kind() != SkillKind.CONTROL || !controlReserved(bot, recipient)));
		}
		@Override public boolean isPossible() { return !bot.isSkillDisabled(entry.template()) && !castHeld(entry.template().getSkillId()) && !silenceOrBindBlocked(entry.template()) && PlayerBotSkills.chainAvailable(bot, entry)
			&& (entry.kind()!=SkillKind.BUFF || PlayerBotAethertech.buffAllowed(bot,role,entry.template(),!enemies.isEmpty(),classTravelling(!enemies.isEmpty())))
			&& (bot.canAttack() || entry.kind() == SkillKind.RECOVERY || bot.isInState(CreatureState.RESTING))
			&& PlayerBotCombatPosition.allowSpellApproach(bot,role,entry,recipient,skills)
			&& PlayerBotSkills.canPlan(bot, entry, recipient, !canFlank(recipient, entry)) && safeArea(entry, recipient, enemies)
   && PlayerBotSkillPosition.movementAllowed(bot,entry.template(),fightTarget(),navigation)
   && safeDeployment(entry,fightTarget(),enemies); }
		@Override public List<Action> prerequisites() {
			if (canFlank(recipient, entry) && !PositionUtil.isBehind(bot, recipient)) return List.of(new FlankAction(recipient));
			return recipient != bot && (!PositionUtil.isInRange(bot, recipient, entry.range(),false) || !GeoService.getInstance().canSee(bot, recipient))
				? List.of(new ReachAction(recipient, entry.range())) : List.of();
		}
		@Override public boolean execute() {
			var wrong = wrongChoice();
			if (wrong != null && wrong.cast()) { mistakes++; return true; }
			if (!cast()) return false;
			if (tactic != null) PlayerBotPvpStats.tactic(tactic);
			return true;
		}
		/** A mistake skips the judgement checks, so it can waste a cast. Engine, mark and encounter rules still apply. */
		private boolean mistakeAllowed(com.aionemu.gameserver.skillengine.model.SkillTemplate actual) {
			if (PlayerBotMarks.isFear(actual) && !PlayerBotPvp.playerOwned(recipient)
				&& (autonomous() || !(recipient instanceof Npc npc && PlayerBotMarks.fearMarked(owner, npc)))) return false;
			if (recipient instanceof Npc npc && bot.isEnemy(npc) && !PlayerBotEncounters.allowsSkill(bot, npc, actual, Math.max(0, entry.template().getDuration()) + 750L)) return false;
			return recipient.isSpawned() && !recipient.isDead() && !bot.isCasting();
		}
		/** Attacks swap with any attack or control on that enemy; buffs swap within their kind. Heals, chains, revival, recovery and defense stay correct. */
		private boolean mistakeKind(SkillKind kind, boolean hostile) {
			return switch (entry.kind()) {
				case DAMAGE, CONTROL, PET_ORDER -> hostile && (kind == SkillKind.DAMAGE || kind == SkillKind.CONTROL);
				case BUFF -> !hostile && kind == entry.kind();
				default -> false;
			};
		}
		/** A rank mistake, drawn once per actual decision, casts another legal skill that the selector did not choose. With no legal alternative the right skill is cast. */
		private CastAction wrongChoice() {
			int percent = mistakePercent();
			if (percent <= 0 || entry == null || entry.kind() == SkillKind.HEAL || PlayerBotSkills.followUp(entry)
				|| com.aionemu.commons.utils.Rnd.chance() >= percent) return null;
			boolean hostile = bot.isEnemy(recipient);
			boolean inCombat = !enemies.isEmpty() || pvp.active();
			var legal = new ArrayList<>(skills.stream().filter(s -> s != entry && mistakeKind(s.kind(), hostile) && PlayerBotHealing.combatSafe(s.template(), inCombat) && PositionUtil.isInRange(bot, recipient, s.range(), false) && PlayerBotSkills.canPlan(bot, s, recipient)).toList());
			Collections.shuffle(legal);
			for (var skill : legal) {
				var wrong = new CastAction(skill, recipient, enemies);
				wrong.mistaken = true; wrong.supportSnapshot = supportSnapshot;
				if (wrong.isUseful() && wrong.isPossible()) return wrong;
			}
			return null;
		}
		/** A cast that stopped the bot's walk and then did not happen is not tried again for a moment. Without this
		 * a skill the engine keeps refusing stopped the walk on every decision (live log 15 Nov 2026: one bot, 67
		 * stops in 20 s, each followed by a fresh walk), which looked like stuttering on the spot. */
		private boolean cast() {
			boolean walking=bot.getMoveController().isInMove();
			boolean done=castNow();
			if(!done && walking && castRetry!=null && !bot.getMoveController().isInMove())castRetry.put(entry.template().getSkillId(),System.currentTimeMillis()+CAST_RETRY_MS);
			return done;
		}
		private boolean castNow() {
			// Hold the mover's monitor only through stopping movement and preparing the cast.
			// Never hold it across EffectController.removeEffect() or Skill.useSkill(), because
			// incoming CC effects (e.g. RootEffect) acquire Effect -> MoveController.abortMove()
			// and caused a live AB-BA deadlock (jstack 2026-12-21, PID 25892).
			Skill skill;
			boolean peeling;
			Creature restoreTarget = null;
			boolean restoreOnDredgion = PlayerBotDredgion.enabled() && PlayerBotDredgion.aboard(bot);
			boolean restoreCombatTarget = restoreOnDredgion || !enemies.isEmpty() || pvp.active();
			var enemy = fightTarget();
			synchronized (bot.getMoveController()) {
				if(enemy!=null && PlayerBotSkillAdapters.managed(entry))bot.getPosition().setH(PositionUtil.getHeadingTowards(bot,enemy));
				if (!isUseful() || !isPossible() || recipient.getWorldId() != bot.getWorldId() || recipient.getInstanceId() != bot.getInstanceId()) return false;
				if (!PlayerBotSkills.canPlan(bot, entry, recipient)) return false;
				if (recipient != bot && (!PositionUtil.isInRange(bot, recipient, entry.range(),false) || !GeoService.getInstance().canSee(bot, recipient))) return false;
				peeling = PlayerBotDefense.peelPriority(bot, role, entry, recipient) > 0;
				// Natively only cast times and charges stop a moving player; an instant fires on the move.
				if(onTheMove && bot.getMoveController().isInMove()){/* keep the stride */}
				else if(recipient==bot && !bot.getController().isInCombat())navigation.pause();else navigation.stop();
				if (restoreCombatTarget && (recipient == bot || !bot.isEnemy(recipient))
					&& bot.getTarget() instanceof Creature prev && prev != recipient && !prev.isDead() && prev.isSpawned() && bot.isEnemy(prev))
					restoreTarget = prev;
				stand(); bot.setTarget(recipient);
				skill = SkillEngine.getInstance().getSkillFor(bot, entry.template(), recipient);
				if (skill == null || !PlayerRestrictions.canUseSkill(bot, skill)) {
					if (restoreTarget != null && bot.getTarget() == recipient) bot.setTarget(restoreTarget);
					return false;
				}
				boolean pointCast=entry.template().getProperties().getFirstTarget()==FirstTargetAttribute.POINT;
				var point=pointCast?PlayerBotSkillPosition.point(bot,entry.template(),enemy==null?recipient:enemy):null;
				if(pointCast && point==null) {
					if (restoreTarget != null && bot.getTarget() == recipient) bot.setTarget(restoreTarget);
					return false;
				}
				skill.setTargetType(pointCast?1:0,pointCast?point.x():recipient.getX(),pointCast?point.y():recipient.getY(),pointCast?point.z():recipient.getZ());
				// Server motion data determines hit time and cast lock; keep animation checks enabled.
				PlayerBotWeaponStance.draw(bot);
				PlayerBotSkillTiming.prepare(bot, skill);
			}
			boolean claimsControl = entry.kind() == SkillKind.CONTROL || peeling || recipient.isCasting() && PlayerBotSkills.canInterrupt(entry.template());
			long claimAt = System.currentTimeMillis();
			if (claimsControl && !tryReserveControl(bot, recipient, claimAt, claimAt + 2000L)) {
				if (restoreTarget != null && bot.getTarget() == recipient) bot.setTarget(restoreTarget);
				return false;
			}
			boolean used = false;
			try {
				var evict = entry.kind() == SkillKind.BUFF && !canAddBuff(recipient, entry) ? chanterSwap() : null;
				if (evict != null) {
					bot.getEffectController().removeEffect(evict.getSkillId());
					PlayerBotChanter.recordSwap(bot);
				}
				used = skill.useSkill();
			} finally {
				if (claimsControl && !used) releaseControl(bot, recipient);
				if (restoreTarget != null && !restoreTarget.isDead() && restoreTarget.isSpawned() && bot.getTarget() == recipient)
					bot.setTarget(restoreTarget);
			}
			if (!used) return false;
			long admitted=System.currentTimeMillis();
			if (!autonomous() && entry.kind() == SkillKind.RESURRECT && recipient instanceof Player ally
				&& admitted - lastRezCallout >= CALLOUT_REZ_MS) {
				lastRezCallout = admitted;
				companionCallout("Resurrecting " + ally.getName() + ".");
			}
			if(entry.kind()==SkillKind.SUMMON)lastSummonAt=admitted;
			if(PlayerBotSkillAdapters.deploy(entry.template())) {
				nextDeployment=admitted+Math.max(1000,com.aionemu.gameserver.configs.main.PlayerBotConfig.SKILL_DEPLOY_INTERVAL_MS);
				deployments.put(PlayerBotSkillAdapters.key(entry.template()),admitted+Math.max(PlayerBotSkillAdapters.lifetime(entry.template()),Math.max(1000,com.aionemu.gameserver.configs.main.PlayerBotConfig.SKILL_DEPLOY_INTERVAL_MS)));
			}
			if(entry.kind()==SkillKind.STEALTH)nextStealth=admitted+30000;
			if (entry.template().isCharge()) return scheduleCharge(skill, entry, recipient);
			nextDecision = System.currentTimeMillis() + PlayerBotSkillTiming.remainingLock(bot, skill);
			if (PlayerBotHealing.managed(entry)) PlayerBotHealing.reserve(bot, entry, skill, nextDecision);
			else PlayerBotService.getInstance().reserve(bot, recipient, entry.kind(), nextDecision);
			if (claimsControl) {
				long holdUntil = Math.max(nextDecision, admitted + 1200L);
				PlayerBotService.getInstance().reserve(bot, recipient, SkillKind.CONTROL, holdUntil);
				tryReserveControl(bot, recipient, admitted, holdUntil);
			}
			return true;
		}
	}

	private boolean scheduleCharge(Skill skill, PlayerBotSkills.Entry entry, Creature target) {
		long delay = PlayerBotCharge.releaseDelay(skill, hp(target));
		if (delay < 0) { bot.getController().cancelCurrentSkill(null); return false; }
		cancelCharge(); nextDecision = System.currentTimeMillis() + delay + 600;
		chargeRelease = com.aionemu.gameserver.utils.ThreadPoolManager.getInstance().schedule(() -> {
			synchronized (PlayerBotSession.this) {
				chargeRelease = null;
				if (closing || bot.getCastingSkill() != skill) return;
				try {
					var group = bot.getCurrentTeam();
					List<Creature> engaged = new ArrayList<>();
					if (group != null) bot.getKnownList().forEachNpc(n -> { if (validEnemy(n, group.getMembers(), explicitTarget(n))) engaged.add(n); });
					if (PlayerBotPvp.playerOwned(target) && validEnemy(target,party(),explicitTarget(target)))engaged.add(target);
					if (order == Order.PASSIVE || bot.isDead() || !target.isSpawned() || !PlayerBotService.allowsTarget(bot, target)
						|| !autonomous() && target instanceof Npc held && !PlayerBotMarks.nativeSkillAllowed(owner,held,entry.template())
						|| target.isDead() || target instanceof Npc npc && !PlayerBotEncounters.allowsSkill(bot, npc, entry.template(),0) || !safeArea(entry, target, engaged)) {
						bot.getController().cancelCurrentSkill(null); nextDecision = 0; return;
					}
					long elapsed = System.currentTimeMillis() - skill.getCastStartTime();
					if (!bot.getController().useChargeSkill(skill, elapsed, released -> {
						nextDecision = System.currentTimeMillis() + PlayerBotSkillTiming.remainingLock(bot, released);
						PlayerBotService.getInstance().reserve(bot, target, entry.kind(), nextDecision);
						if (target.isCasting() && PlayerBotSkills.canInterrupt(released.getSkillTemplate()))
							PlayerBotService.getInstance().reserve(bot, target, SkillKind.CONTROL, nextDecision);
					})) { bot.getController().cancelCurrentSkill(null); nextDecision = 0; return; }
				} catch (RuntimeException error) {
					org.slf4j.LoggerFactory.getLogger(PlayerBotSession.class).error("Companion charged skill release failed for {}", bot.getObjectId(), error);
					bot.getController().cancelCurrentSkill(null); nextDecision = 0;
				}
			}
		}, delay);
		return true;
	}
	private boolean canFlank(Creature target, PlayerBotSkills.Entry entry) {
		return PlayerBotSkills.requiresBack(entry) && (order == Order.FOLLOW || autonomous() && order != Order.STAY && order != Order.PASSIVE)
			&& role == Role.MELEE && (target.getTarget() != bot || controlled(target) || target.getEffectController().isAbnormalSet(AbnormalState.ROOT) || target.isCasting());
	}
	private final class FlankAction implements Action {
		private final Creature target;
		FlankAction(Creature target) { this.target = target; }
		@Override public String name() { return "move behind " + target.getName(); }
		@Override public boolean isUseful() { return !PositionUtil.isBehind(bot, target); }
		@Override public boolean isPossible() {
			return (order == Order.FOLLOW || autonomous() && order != Order.STAY && order != Order.PASSIVE)
				&& bot.canPerformMove() && target.isSpawned()
				&& (target.getTarget() != bot || controlled(target) || target.getEffectController().isAbnormalSet(AbnormalState.ROOT) || target.isCasting());
		}
		@Override public boolean execute() {
			double angle = Math.toRadians(target.getHeading() * 3);
			float radius = Math.max(1.5f, target.getObjectTemplate().getBoundRadius().getMaxOfFrontAndSide() + 1);
			return navigation.move(target.getX() - (float) Math.cos(angle) * radius, target.getY() - (float) Math.sin(angle) * radius, target.getZ());
		}
	}

	private final class ReachAction implements Action {
		private final boolean hostile;
		private final Creature target;
		private final float range;
		private final boolean trackUnreachable;
		ReachAction(Creature target, float range) {
			this(target, range, true);
		}
		ReachAction(Creature target, float range, boolean trackUnreachable) {
			this.target = target; this.range = range; this.trackUnreachable = trackUnreachable;
			hostile=!target.isDead() && bot.isEnemy(target);
		}
		private boolean admitted() {
			return target.isSpawned() && target.getWorldId()==bot.getWorldId() && target.getInstanceId()==bot.getInstanceId()
				&& (hostile || !(target.getMaster() instanceof Player) || PlayerBotSupport.recipientAllowed(bot,target))
				&& (hostile || !(target instanceof Npc) || !target.isDead()
					|| optionalActivitiesAllowed() && (autonomous() || companionLootAllowed()))
				&& (!(target instanceof Player) || !target.isDead() || resurrectionAllowed(target,false))
				&& (!hostile || validEnemy(target,party(),explicitTarget(target)));
		}
		@Override public String name() { return "reach " + target.getName(); }
		@Override public boolean isUseful() { return admitted() && (!(target instanceof Npc npc) || PlayerBotTheobomosLab.mayApproach(bot,npc))
			&& (!PositionUtil.isInRange(bot, target, range,false) || !GeoService.getInstance().canSee(bot, target)); }
		@Override public boolean isPossible() { return order != Order.STAY && order != Order.PASSIVE && admitted() && bot.canPerformMove(); }
		@Override public boolean execute() {
			if (!isPossible()) return false;
			boolean moved = navigation.approach(target, Math.max(1, range - 0.5f));
			if (!moved && hostile && trackUnreachable && navigation.routeFailed()
				&& (!PositionUtil.isInRange(bot, target, range, false) || !GeoService.getInstance().canSee(bot, target))) {
				markUnreachableEnemy(target, System.currentTimeMillis(), range);
			}
			return moved;
		}
	}

	private record SimpleAction(String name, BooleanSupplier useful, BooleanSupplier execution) implements Action {
		@Override public boolean isUseful() { return useful.getAsBoolean(); }
		@Override public boolean isPossible() { return true; }
		@Override public boolean execute() { return execution.getAsBoolean(); }
	}
	private static Trigger trigger(Action action, double score) { return new Trigger(() -> true, action, () -> score); }
	/** Only Sleep breaks on damage in Aion; Fear and Paralyze remain active PvP attack windows. */
	private static boolean sleepHeld(Creature c) {
		return c.getEffectController().isAbnormalSet(AbnormalState.SLEEP);
	}
	private static boolean controlled(Creature c) {
		return c.getEffectController().isAbnormalSet(AbnormalState.SLEEP) || c.getEffectController().isUnderFear()
			|| c.getEffectController().isAbnormalSet(AbnormalState.PARALYZE);
	}
	static boolean inPvp(Player p) {
		// Retained for binary compatibility with older companion integrations.
		// PvP is not a recruitment, following, support or dismissal restriction.
		return false;
	}
	private static boolean hasBuff(Creature p, PlayerBotSkills.Entry entry) {
		return hasActualBuff(p, entry.template());
	}
	private static boolean hasActualBuff(Creature p, com.aionemu.gameserver.skillengine.model.SkillTemplate template) {
		return p.getEffectController().hasAbnormalEffect(e -> e.getSkillId() == template.getSkillId()
			|| template.getStack() != null && !template.getStack().isEmpty() && !"NONE".equalsIgnoreCase(template.getStack())
				&& Objects.equals(e.getSkillTemplate().getStack(), template.getStack()));
	}
	private boolean canAddBuff(Creature target, PlayerBotSkills.Entry entry) {
		return PlayerBotBuffs.canAdd(bot.getPlayerClass(), entry.template(), PlayerBotBuffs.active(target.getEffectController()));
	}
	private void stand() {
		if (!bot.isDead() && bot.isInState(CreatureState.RESTING)) {
			bot.unsetState(CreatureState.RESTING);
			PacketSendUtility.broadcastPacketAndReceive(bot, new SM_EMOTION(bot, EmotionType.STAND));
		}
	}
	private static double hp(Creature p) { return 100.0 * p.getLifeStats().getCurrentHp() / Math.max(1, p.getLifeStats().getMaxHp()); }
	private static double mp(Creature p) { return 100.0 * p.getLifeStats().getCurrentMp() / Math.max(1, p.getLifeStats().getMaxMp()); }
}
