package com.aionemu.gameserver.services.playerbot;

import java.sql.Timestamp;
import java.util.*;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.aionemu.gameserver.configs.main.*;
import com.aionemu.gameserver.controllers.FlyController;
import com.aionemu.gameserver.controllers.effect.PlayerEffectController;
import com.aionemu.gameserver.dao.PlayerDAO;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.model.PlayerClass;
import com.aionemu.gameserver.model.account.Account;
import com.aionemu.gameserver.model.account.PlayerAccountData;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.gameobjects.player.PlayerCommonData;
import com.aionemu.gameserver.model.items.storage.PlayerStorage;
import com.aionemu.gameserver.model.items.storage.StorageType;
import com.aionemu.gameserver.model.stats.calc.functions.PlayerStatFunctions;
import com.aionemu.gameserver.model.team.TeamType;
import com.aionemu.gameserver.model.team.group.PlayerGroupService;
import com.aionemu.gameserver.services.AccountService;
import com.aionemu.gameserver.services.NameRestrictionService;
import com.aionemu.gameserver.services.instance.InstanceService;
import com.aionemu.gameserver.services.player.PlayerLeaveWorldService;
import com.aionemu.gameserver.services.player.PlayerService;
import com.aionemu.gameserver.services.playerbot.PlayerBotRules.SkillKind;
import com.aionemu.gameserver.skillengine.SkillEngine;
import com.aionemu.gameserver.utils.PacketSendUtility;
import com.aionemu.gameserver.utils.ThreadPoolManager;
import com.aionemu.gameserver.utils.idfactory.IDFactory;
import com.aionemu.gameserver.world.World;
import com.aionemu.gameserver.world.WorldMapInstance;

/** Owner-controlled, real Player companions. No fake client connection and no account privileges. */
public final class PlayerBotService {
	private static final Logger log = LoggerFactory.getLogger(PlayerBotService.class);
	private static final java.lang.management.ThreadMXBean DECISION_CPU = java.lang.management.ManagementFactory.getThreadMXBean();
	private static long decisionCpuTime() {
		return DECISION_CPU.isCurrentThreadCpuTimeSupported() && DECISION_CPU.isThreadCpuTimeEnabled() ? DECISION_CPU.getCurrentThreadCpuTime() : -1;
	}
	static int activeWorldWorkers(int cores){return Math.max(4,Math.min(32,Math.max(2,cores)));}
	static int autonomousWorkers(int cores){return Math.max(2,Math.min(16,Math.max(2,cores/2)));}
	static int overflowWorkers(int cores){return Math.max(2,Math.min(8,Math.max(2,cores/4)));}
	static int dormantWorkers(int cores,int dbMax){return Math.max(1,Math.min(8,Math.min(Math.max(1,cores/4),Math.max(1,(dbMax-PlayerBotLoginLane.POOL_RESERVE)/4))));}
	static int checkpointWorkers(int cores,int dbMax){return Math.max(1,Math.min(8,Math.min(Math.max(1,cores/3),Math.max(1,(dbMax-PlayerBotLoginLane.POOL_RESERVE)/4))));}
	static int companionShardCount(int cores){return Math.max(1,Math.min(8,Math.max(1,cores/2)));}
	private static ThreadPoolExecutor boundedExecutor(String prefix,int size){
		var pool=new ThreadPoolExecutor(size,size,30,TimeUnit.SECONDS,new LinkedBlockingQueue<>(),
			new com.aionemu.commons.utils.concurrent.PriorityThreadFactory(prefix,Thread.NORM_PRIORITY));
		pool.allowCoreThreadTimeOut(true);
		return pool;
	}
	private final Map<Integer, PlayerBotSession> sessions = new java.util.concurrent.ConcurrentHashMap<>();
	// Published with sessions; the companion clock never scans the world population.
	private final Map<Integer, PlayerBotSession> controlledSessions = new java.util.concurrent.ConcurrentHashMap<>();
	private final Map<Integer, PlayerBotPersistence.Home> homes = new java.util.concurrent.ConcurrentHashMap<>();
	private record ReservationKey(int ownerId, int targetId, SkillKind kind) {}
	private record Reservation(int caster, long until) {}
	private final Map<ReservationKey, Reservation> reservations = new java.util.concurrent.ConcurrentHashMap<>();
	private Future<?> task, saveTask, companionTask, companionSaveTask;
	private static final int CPU_CORES = Math.max(2, Runtime.getRuntime().availableProcessors());
	private static final int DB_POOL_MAX = Math.max(16, com.aionemu.commons.configs.DatabaseConfig.DATABASE_CONNECTIONS_MAX);
	private static final int ACTIVE_WORLD_WORKERS = activeWorldWorkers(CPU_CORES);
	private static final int AUTONOMOUS_WORKERS = autonomousWorkers(CPU_CORES);
	private static final int DORMANT_WORKERS = dormantWorkers(CPU_CORES, DB_POOL_MAX);
	private static final int OVERFLOW_WORKERS = overflowWorkers(CPU_CORES);
	private static final int CHECKPOINT_WORKERS = checkpointWorkers(CPU_CORES, DB_POOL_MAX);
	private static final int COMPANION_SHARDS = companionShardCount(CPU_CORES);
	private static final PlayerBotService INSTANCE = new PlayerBotService();
	private final java.util.concurrent.ScheduledExecutorService companionClock = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(
		new com.aionemu.commons.utils.concurrent.PriorityThreadFactory("CompanionClock", Thread.NORM_PRIORITY));
	private final java.util.concurrent.ExecutorService companionWorker = java.util.concurrent.Executors.newSingleThreadExecutor(
		new com.aionemu.commons.utils.concurrent.PriorityThreadFactory("CompanionDecision", Thread.NORM_PRIORITY));
	private final List<java.util.concurrent.ExecutorService> companionShards = createCompanionShards(COMPANION_SHARDS);
	private final java.util.concurrent.atomic.AtomicIntegerArray companionShardBusy = new java.util.concurrent.atomic.AtomicIntegerArray(COMPANION_SHARDS);
	private static List<java.util.concurrent.ExecutorService> createCompanionShards(int count){
		var shards=new ArrayList<java.util.concurrent.ExecutorService>(count);
		for(int i=0;i<count;i++)shards.add(java.util.concurrent.Executors.newSingleThreadExecutor(
			new com.aionemu.commons.utils.concurrent.PriorityThreadFactory("CompanionShard-"+(i+1),Thread.NORM_PRIORITY)));
		return List.copyOf(shards);
	}
	private volatile boolean shuttingDown;
 private final PlayerBotBackgroundWork backgroundWork=new PlayerBotBackgroundWork();
 // RandomPlayerbotMgr batch login: a whole batch is in flight at once (botLoading), its
 // character loads run in parallel on the login pool, and the next batch starts once it drains.
 private final PlayerBotBackgroundWork loginWork=new PlayerBotBackgroundWork(PlayerBotLoginLane.MAX_BATCH);
 private final Set<Integer> loginsInFlight=java.util.concurrent.ConcurrentHashMap.newKeySet();
 private final Set<Integer> spawningWorldBots=java.util.concurrent.ConcurrentHashMap.newKeySet();
 private final java.util.concurrent.atomic.AtomicInteger pendingWorldSpawns=new java.util.concurrent.atomic.AtomicInteger();
 private final java.util.concurrent.atomic.AtomicInteger pendingGlobalSpawns=new java.util.concurrent.atomic.AtomicInteger();
 private final Set<Integer> suspendedActors=java.util.concurrent.ConcurrentHashMap.newKeySet();
 private final Map<Integer,PlayerBotSession> awakeSessions=new java.util.concurrent.ConcurrentHashMap<>();
 private final Map<Integer,PlayerBotSession> sleepingSessions=new java.util.concurrent.ConcurrentHashMap<>();
 private static final long SLEEP_SWEEP_MS=500L;
 private long nextSleepSweep;
 private final PlayerBotLoginLane.Rate loginRate=new PlayerBotLoginLane.Rate();
 private final Object loginPrepareLock=new Object();
 private volatile java.util.concurrent.ExecutorService loginExecutor;
 private final PlayerBotBackgroundWork controlledWork=new PlayerBotBackgroundWork(COMPANION_SHARDS),autonomousWork=new PlayerBotBackgroundWork(AUTONOMOUS_WORKERS),dormantWork=new PlayerBotBackgroundWork(DORMANT_WORKERS),maintenanceWork=new PlayerBotBackgroundWork(),checkpointWork=new PlayerBotBackgroundWork(CHECKPOINT_WORKERS);
 private final PlayerBotBackgroundWork activeWorldWork=new PlayerBotBackgroundWork(ACTIVE_WORLD_WORKERS);
 private final PlayerBotBackgroundWork worldOverflowWork=new PlayerBotBackgroundWork(OVERFLOW_WORKERS);
 private final Set<Integer> overflowInFlight=java.util.concurrent.ConcurrentHashMap.newKeySet();
 private final Set<Integer> pendingMarketIds=java.util.concurrent.ConcurrentHashMap.newKeySet();
 private final java.util.concurrent.ConcurrentLinkedQueue<Integer> pendingMarketQueue=new java.util.concurrent.ConcurrentLinkedQueue<>();
 /** Offloads autonomous Central Market SQL/checkpoint visits off WorldBotAwake onto the isolated dormantWork pool. */
 void queueBackgroundMarket(PlayerBotSession session){
  if(session==null || !session.autonomous())return;
  int id=session.bot().getObjectId();
  if(pendingMarketIds.add(id))pendingMarketQueue.add(id);
 }
 private void drainBackgroundMarket(){
  if(pendingMarketQueue.isEmpty())return;
  while(dormantWork.available()>0){
   Integer id=pendingMarketQueue.poll();
   if(id==null)break;
   var session=sessions.get(id);
   if(session==null || !session.autonomous() || session.closing() || id==focusJobId){pendingMarketIds.remove(id);continue;}
   if(!execution.claim(id,"market",System.currentTimeMillis())){pendingMarketQueue.add(id);break;}
   if(!dormantWork.submit(dormantExecutor,()->{
    try{synchronized(session){if(current(session) && session.autonomous() && !session.closing() && !session.bot().getController().isInCombat())PlayerBotMarket.idle(session,true);}}
    catch(Exception e){log.warn("Background market visit failed for {}",session.bot().getName(),e);}
    finally{execution.complete(id);pendingMarketIds.remove(id);}
   })){execution.complete(id);pendingMarketQueue.add(id);break;}
  }
 }
 private final ThreadPoolExecutor activeWorldExecutor=boundedExecutor("WorldBotActive",ACTIVE_WORLD_WORKERS);
 private final ThreadPoolExecutor autonomousExecutor=boundedExecutor("WorldBotAwake",AUTONOMOUS_WORKERS);
 private final ThreadPoolExecutor dormantExecutor=boundedExecutor("WorldBotDormant",DORMANT_WORKERS);
 private final ThreadPoolExecutor worldOverflowWorker=boundedExecutor("WorldBotDecisionOverflow",OVERFLOW_WORKERS);
 private final ThreadPoolExecutor checkpointExecutor=boundedExecutor("PlayerBotSave",CHECKPOINT_WORKERS+1);
 private final PlayerBotBackgroundWork companionCheckpointWork=new PlayerBotBackgroundWork();
 private final PlayerBotCheckpointSchedule companionCheckpoints=new PlayerBotCheckpointSchedule();
 private long nextCompanionLagReport;
 private long nextDecisionLagReport;
 private final PlayerBotExecution execution=new PlayerBotExecution();
 private final PlayerBotBackgroundWork teamWork=new PlayerBotBackgroundWork();
 private final Object schedulerLock=new Object();
 /** One navmesh area report per server run, so a restart cannot overwrite the last session. */
 private static final String NAVMESH_REPORT_RUN=java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
 private final Object populationLock=new Object();
 private final Map<Integer,Long> retireQueue=new java.util.concurrent.ConcurrentHashMap<>();
 private final PlayerBotHeapGuard heapGuard=new PlayerBotHeapGuard();
 private final PlayerBotDecisionSchedule decisions=new PlayerBotDecisionSchedule();
 private final PlayerBotCheckpointSchedule checkpoints=new PlayerBotCheckpointSchedule();
 private long nextAiMaintenance;
 private long nextScheduleCleanup;
 private long nextWorldReport;
 private List<String> lastWorldReport=List.of();
 private final Map<Integer,Long> nextWorldAdmission=new java.util.concurrent.ConcurrentHashMap<>();
 // Residents refused by a road field guard (a Warden without a free beat), with consecutive refusals.
 private final Map<Integer,Integer> fieldHolds=new java.util.concurrent.ConcurrentHashMap<>();
 private volatile int requestedWorldTarget,effectiveWorldTarget;
 private volatile int createdWorldCharacters,loadedWorldCharacters;
 private volatile boolean automaticPopulationReady,automaticAdmissionsInitialized;
 private final long populationStartedAt=System.currentTimeMillis();
 private final java.util.Set<Integer> expiryRetirements=java.util.concurrent.ConcurrentHashMap.newKeySet();
 private final PlayerBotPopulationRepository populationRepository=new PlayerBotPopulationRepository();
	private final PlayerBotWorldRoster worldRoster = new PlayerBotWorldRoster(populationRepository);
	private volatile Map<Integer,PlayerBotWorldRoster.Resident> residents;
	private final java.util.Set<Integer> retiringWorldBots = java.util.concurrent.ConcurrentHashMap.newKeySet();
	private volatile long nextWorldLoad, nextPopulation, nextServerPopulation;
 private final Map<Integer,Long> nextPlacementAttempt = new java.util.concurrent.ConcurrentHashMap<>();
 private final Map<Integer,Long> nextPresenceReuse = new java.util.concurrent.ConcurrentHashMap<>();
 private volatile PlayerBotPopulationFocus.Snapshot playerFocus=new PlayerBotPopulationFocus.Snapshot(List.of(),900);
 private long nextFocusSnapshot,nextFocusWork;
 private long nextPlayerPresenceWork;
 private volatile int focusJobId;
 private volatile Thread focusJobThread;
 private volatile List<Player> focusHumans=List.of();
 private final PlayerBotWorldPopulation serverPopulation = new PlayerBotWorldPopulation(populationRepository,true);
 private final PlayerBotPopulationSchedule populationSchedule = new PlayerBotPopulationSchedule(populationRepository);
 private final java.util.random.RandomGenerator populationRandom = new Random();
 private final PlayerBotPopulationManager populationManager = new PlayerBotPopulationManager();
	private final PlayerBotWorldPopulation population = new PlayerBotWorldPopulation(populationRepository,false);
 private void publishSession(PlayerBotSession session) {
  int id=session.bot().getObjectId();
  // Bind at the final admitted position, before presence can select even a dormant resident.
  PlayerBotRoadDuty.initialize(session);
  PlayerBotProfessions.initialize(session);
  PlayerBotLeanings.initialize(session);
  if(session.autonomous())PlayerBotWorldActivities.begin(session.bot());
  sessions.put(id,session);
  sleepingSessions.remove(id);
  if(session.autonomous()){controlledSessions.remove(id);awakeSessions.put(id,session);}else{controlledSessions.put(id,session);awakeSessions.remove(id);}
 }
	public void worldPopulation(Player owner,int count) {synchronized(populationLock) {
		if(!PlayerBotConfig.ENABLED || !PlayerBotConfig.WORLD_ENABLED || shuttingDown || !owner.isOnline())throw new IllegalArgumentException("World population is unavailable.");
		if(!PlayerBotRoster.available())throw new IllegalArgumentException("The native playerbot roster schema is required.");
		try {
			loadWorldRoster();population.configure(owner,count,Math.min(PlayerBotConfig.WORLD_MAX_ACTIVE,PlayerBotConfig.GENERATED_MAX_PER_ACCOUNT));startTasks();nextPopulation=0;
			PacketSendUtility.sendMessage(owner,"World population target: "+count+". New characters start at level 1 and earn their own progress; creation continues while you are offline. Use .bot worldlist.");
		}catch(java.io.IOException e){throw new IllegalStateException("Cannot save world population",e);}}
	}
	private void maintainPopulation() {
		if(shuttingDown || backgroundWork.busy() || !PlayerBotConfig.ENABLED || !PlayerBotConfig.WORLD_ENABLED || System.currentTimeMillis()<nextPopulation)return;
		nextPopulation=System.currentTimeMillis()+5000;
		try {
			loadWorldRoster();
			for(var pool:population.load().values()) {
				for(int index=0;index<pool.characters().size();index++) {
					int id=pool.characters().get(index);
					if(index>=pool.desired()) {
						if(residents.containsKey(id)){var active=sessions.get(id);if(active==null && loginsInFlight.contains(id))continue;retiringWorldBots.add(id);if(active!=null)queueRetirement(id);else removeResidence(id);}
						continue;
					}
					if(residents.containsKey(id) || residents.size()>=PlayerBotConfig.WORLD_MAX_ACTIVE)continue;
					if(PlayerBotRoster.list(pool.account()).stream().noneMatch(e->e.id()==id && e.ready()))continue; // A partial creation stays quarantined, never overwritten.
					var common=AccountService.loadPlayerAccountData(id).getPlayerCommonData();
					var r=new PlayerBotWorldRoster.Resident(pool.account(),id,common.getMapId(),common.getX(),common.getY(),common.getZ(),common.getHeading());
					validateResidence(r);var updated=new java.util.TreeMap<>(residents);updated.put(id,r);worldRoster.save(updated);residents=updated;nextWorldLoad=0;
				}
				if(pool.characters().size()<pool.desired() && residents.size()<PlayerBotConfig.WORLD_MAX_ACTIVE
					&& PlayerBotRoster.list(pool.account()).size()<PlayerBotConfig.GENERATED_MAX_PER_ACCOUNT) {queueWorldCreation(pool,population,1);return;}
			}
		}catch(Exception e){log.error("World population maintenance failed; native identities and pending creations retained",e);}
	}
	private void createWorldCharacter(PlayerBotWorldPopulation.Pool pool)throws Exception {
  createWorldCharacter(pool,population,1);
 }
 private boolean queueWorldCreation(PlayerBotWorldPopulation.Pool pool,PlayerBotWorldPopulation store,int level) {
  return backgroundWork.submit(ThreadPoolManager.getInstance()::executeLongRunning,()->{
   try {
    if(shuttingDown || !PlayerBotConfig.ENABLED || !PlayerBotConfig.WORLD_ENABLED)return;
    var latest=store.load().get(pool.account());if(latest==null || latest.characters().size()>=latest.desired())return;
    int id=createWorldCharacter(latest,store,level);
    if(id==0)return; // Bounded placement is pending; no native identity or event exists yet.
    synchronized(populationLock) {
     if(store==serverPopulation){var settings=PlayerBotPopulationPolicy.settings();populationSchedule.event(id,new PlayerBotPopulationSchedule.Events(0,0,PlayerBotPopulationPolicy.deadline(System.currentTimeMillis(),populationRandom,settings.teleportMin(),settings.teleportMax()),level));}
     worldWorkCompleted();
    }
   }catch(Exception e){log.error("Background world creation failed; native identity and pending intent retained",e);}
  });
 }
 private int createWorldCharacter(PlayerBotWorldPopulation.Pool pool,PlayerBotWorldPopulation store,int level)throws Exception {
  boolean global=PlayerBotPopulationPolicy.serverAccount(pool.account());
  var placement=global?PlayerBotWorldPlacement.chooseReserveDestination(pool.race(),level,PlayerBotPopulationPolicy.settings().cityChance(),populationRandom):null;
  var destination=placement==null?null:placement.location();
  if(global && destination==null) {
   if(!placement.exhausted())return 0; // Continue the retained faction/level scan on a later attempt.
   throw new IllegalStateException("No validated native population destination for "+pool.race()+" level "+level+": "+placement.reason()+"; no identity allocated");
  }
		int id=IDFactory.getInstance().nextId();Player generated=null;
		// Persist intent before native rows. A crash cannot cause repeated invisible allocations.
		synchronized(store){var latest=store.load().get(pool.account());if(latest==null)throw new IllegalStateException("Population pool removed");store.put(latest.append(id));pool=store.load().get(pool.account());}
		try(var lease=PlayerBotLease.acquire(id)) {
			if(lease==null)throw new IllegalStateException("World character ID already reserved");
			var gender=global?new Random((long)id*0x9E3779B97F4A7C15L).nextBoolean()?com.aionemu.gameserver.model.Gender.MALE:com.aionemu.gameserver.model.Gender.FEMALE:pool.gender();
			String name=PlayerBotNames.available(id,gender);
			PlayerBotRoster.reserve(pool.account(),id);
			var common=new PlayerCommonData(id);common.setName(name);common.setRace(pool.race());common.setGender(pool.gender());
			var chosen=PlayerBotWorldPopulation.planned(pool,id);
   common.setGender(gender);
   common.setPlayerClass(level>=10?chosen:chosen.getStartingClass());common.setDaeva(level>=10);common.setLevel(level);
			var data=new PlayerAccountData(common,PlayerBotWorldLooks.create(pool.appearance(),pool.race(),common.getGender(),id));var account=new Account(pool.account());
			account.setName(pool.name());account.setMembership(pool.membership());account.setCreationDate(pool.created());account.addPlayerAccountData(data);
			account.setAccountWarehouse(new PlayerStorage(null,StorageType.ACCOUNT_WAREHOUSE));
			generated=PlayerService.newPlayer(data,account);generated.setPlayerBotOwner(id);generated.setWorldBotController(0);
			PlayerBotGenerationOptions.initialize(generated);if(global)PlayerBotGenerationOptions.seedWorldBotRank(generated);PlayerBotTemporary.initialize(generated,PlayerBotRules.roleFor(chosen));
   // Headless native character creation starts at its validated camp, before it is ever visible.
   if(destination!=null && !World.getInstance().setPosition(generated,destination.map(),1,destination.x(),destination.y(),destination.z(),(byte)0))throw new IllegalStateException("Initial population position refused");
			if(!PlayerService.storeNewPlayer(generated,account.getName(),account.getId()))throw new java.sql.SQLException("World character creation failed");
			PlayerBotPersistence.save(generated,PlayerBotPersistence.Home.of(generated));PlayerBotRoster.ready(account.getId(),id);
			synchronized(populationLock){if(global)createdWorldCharacters++;}
   if(global) {
    var settings=PlayerBotPopulationPolicy.settings();int capacity=Math.min(100,Math.max(1,PlayerBotConfig.GENERATED_MAX_PER_ACCOUNT));
    int limit=PlayerBotPopulationRotation.poolCapacity(settings.maximum(),PlayerBotConfig.WORLD_MAX_ACTIVE,settings.periodic(),PlayerBotConfig.POPULATION_ROTATION_RATIO,capacity);
    int saved=store.load().values().stream().mapToInt(p->p.characters().size()).sum();
    log.info("Saved world reserve [{}/{}]: created {} ({}) at level {}; active target {} is separate; existing characters are reused",saved,limit,name,id,level,effectiveWorldTarget);
   }else log.info("World population created and saved {} ({}) at level {}; registered for future reuse",name,id,level);
   return id;
		}finally {
			if(generated!=null){PlayerBotTemporary.release(generated);if(generated.getEffectController()!=null)generated.getEffectController().removeAllEffects(true);generated.getLifeStats().cancelAllTasks();}
		}
	}


 // Global target/admission/events translated from pinned RandomPlayerbotMgr; no human request is needed.
 private void maintainServerPopulation() {
  long now=System.currentTimeMillis();if(shuttingDown || !PlayerBotConfig.ENABLED || !PlayerBotConfig.WORLD_ENABLED || !serverPopulationDue(now))return;
  nextServerPopulation=now+populationManagerDelay(now);
  try {
   loadWorldRoster();var settings=PlayerBotPopulationPolicy.settings();var state=reconcilePopulationTarget(now,settings);
   int target=effectiveWorldTarget;
   boolean playerAdmission=populationManager.allowLogin(now);
   var current=new ArrayList<>(residents.values().stream().filter(r->PlayerBotPopulationPolicy.serverAccount(r.account())).toList());
   Collections.shuffle(current,new Random(populationRandom.nextLong()));
   for(var r:current) {
    var event=state.events().get(r.character());var session=sessions.get(r.character());
    boolean expired=populationManager.logoutForNoPlayers(now) || event!=null && (PlayerBotPopulationLifecycle.expiredPresence(settings.periodic(),event.presentUntil(),now) || event.pendingOffline(now));
    if((expired || expiryRetirements.contains(r.character())) && !populationManager.queueReserved(r.character())
     && (session==null?!loginsInFlight.contains(r.character()):populationRetirementAllowed(session))) {
     // Expiry is independent of target reductions, visibility and idle planning.
     // Recheck membership under the actor monitor immediately before native departure.
     retiringWorldBots.add(r.character());expiryRetirements.add(r.character());
     if(session==null){commitPopulationDeparture(r.character(),now);removeResidence(r.character());}else queueRetirement(r.character());
    }
   }
   if(!PlayerBotConfig.POPULATION_ENABLED || !playerAdmission || backgroundWork.busy() || !PlayerBotRoster.available())return;
   var pools=serverPopulation.load();var candidates=new ArrayList<PlayerBotPopulationPolicy.Candidate>();var owners=new HashMap<Integer,Integer>();
   int active=(int)residents.values().stream().filter(r->PlayerBotPopulationPolicy.serverAccount(r.account())).count();
   int capacity=Math.min(100,Math.max(1,PlayerBotConfig.GENERATED_MAX_PER_ACCOUNT));
   int candidateTotal=pools.values().stream().mapToInt(p->p.characters().size()).sum();
   var rotation=PlayerBotPopulationRotation.plan(settings.maximum(),PlayerBotConfig.WORLD_MAX_ACTIVE,settings.periodic(),PlayerBotConfig.POPULATION_ROTATION_RATIO,
    capacity,target,candidateTotal,active,residents.size(),settings.budget());
   automaticPopulationReady=PlayerBotPopulationLifecycle.factoryReady(candidateTotal,rotation.poolCapacity());
   if(!automaticPopulationReady){provisionServerReserve(settings,pools,capacity,now);return;}
   initializeAutomaticAdmissions();
   releaseSurplusPendingAdmissions(target);
   active=(int)residents.values().stream().filter(r->PlayerBotPopulationPolicy.serverAccount(r.account())).count();
   rotation=PlayerBotPopulationRotation.plan(settings.maximum(),PlayerBotConfig.WORLD_MAX_ACTIVE,settings.periodic(),PlayerBotConfig.POPULATION_ROTATION_RATIO,
    capacity,target,candidateTotal,active,residents.size(),settings.budget());
   // Like botLoading, a reserved native-login batch drains before another is admitted.
   if(automaticPendingAdmissions()>0)return;
   var accounts=PlayerBotPopulationRotation.accounts(pools.keySet(),settings.periodic(),PlayerBotConfig.POPULATION_ROTATION_RATIO,populationRandom);
   // Geographic demand selects destinations; it cannot create slots while off-map actors still occupy them.
   int slots=rotation.admissionSlots();
   var admissionFocus=playerFocus.available(focusCounts(),target);
   var rosterSnapshot=slots>0?PlayerBotRoster.lists(accounts):Map.<Integer,List<PlayerBotRoster.Entry>>of();
   var savedLevels=(playerFocus.active() || settings.randomLevels() && !PlayerBotPopulationConfig.UPSTREAM_ADMISSION) && slots>0?PlayerBotRoster.populationLevels(rosterSnapshot.values().stream().flatMap(List::stream)
    .filter(PlayerBotRoster.Entry::ready).map(PlayerBotRoster.Entry::id).toList()):Map.<Integer,Integer>of();
   // Pinned AddRandomBots only queries account candidates when the active set is short.
   // Full occupancy must not block factory provisioning or repeatedly scan native rosters.
   if(slots>0)for(int account:accounts) {
    var pool=pools.get(account);
    for(var row:rosterSnapshot.getOrDefault(pool.account(),List.of())) {
     var event=state.events().get(row.id());
     long unavailableUntil=Math.max(event==null?0:event.offlineUntil(),nextWorldAdmission.getOrDefault(row.id(),0L));
     if(PlayerBotPopulationRotation.eligible(row.ready(),pool.characters().contains(row.id()),residents.containsKey(row.id()),sessions.containsKey(row.id()),unavailableUntil,now)
      && (!playerFocus.active() || admissionFocus.active() && savedLevels.containsKey(row.id())
       && PlayerBotWorldPlacement.focusCompatible(pool.race(),savedLevels.get(row.id()),admissionFocus))) {
      candidates.add(new PlayerBotPopulationPolicy.Candidate(row.id(),pool.race()));owners.put(row.id(),pool.account());
     }
    }
   }
   var admissionPools=pools;
   int elyos=(int)residents.values().stream().filter(r->PlayerBotPopulationPolicy.serverAccount(r.account()) && admissionPools.get(r.account()).race()==com.aionemu.gameserver.model.Race.ELYOS).count();
   int desiredElyos=(int)Math.round(target*settings.elyosPercent()/100.0);
   int percent=PlayerBotPopulationConfig.UPSTREAM_ADMISSION || slots==0?settings.elyosPercent():Math.min(100,Math.max(0,desiredElyos-elyos)*100/slots);
   var onlineLevels=new EnumMap<com.aionemu.gameserver.model.Race,Map<Integer,Integer>>(com.aionemu.gameserver.model.Race.class);
   if(slots>0 && settings.randomLevels() && !PlayerBotPopulationConfig.UPSTREAM_ADMISSION)for(var session:sessions.values())if(session.world() && PlayerBotPopulationPolicy.serverAccount(session.bot().getAccount().getId()))
    onlineLevels.computeIfAbsent(session.bot().getRace(),k->new HashMap<>()).merge((int)session.bot().getLevel(),1,Integer::sum);
   var admitted=settings.randomLevels() && !PlayerBotPopulationConfig.UPSTREAM_ADMISSION?PlayerBotPopulationPolicy.admit(candidates,slots,percent,populationRandom,savedLevels,onlineLevels)
    :PlayerBotPopulationPolicy.admit(candidates,slots,percent,populationRandom);
   var addedResidents=new TreeMap<Integer,PlayerBotWorldRoster.Resident>();
   var addedEvents=new TreeMap<Integer,PlayerBotPopulationSchedule.Events>();
   var existingEvents=populationSchedule.load().events();
   Map<Integer,Integer> runningFocusCounts=playerFocus.active()?focusCounts():null;
   for(int id:admitted) {
    var data=AccountService.loadPlayerAccountData(id);if(data==null || data.getDeletionDate()!=null || data.getPlayerCommonData().isOnline())continue;
    var common=data.getPlayerCommonData();var r=new PlayerBotWorldRoster.Resident(owners.get(id),id,common.getMapId(),common.getX(),common.getY(),common.getZ(),common.getHeading());
    if(playerFocus.active()) {
     var demand=playerFocus.available(runningFocusCounts,target);
     if(!demand.active())continue;
     var choices=demand.prefer(PlayerBotWorldPlacement.focusChoices(common.getRace(),common.getLevel(),demand,populationRandom),runningFocusCounts);
     if(choices.isEmpty())continue;var p=choices.getFirst();
     r=new PlayerBotWorldRoster.Resident(owners.get(id),id,p.map(),p.x(),p.y(),p.z(),common.getHeading());
     runningFocusCounts.merge(r.map(),1,Integer::sum);
    }
    validateResidence(r);
    var previous=existingEvents.get(id);
    addedEvents.put(id,new PlayerBotPopulationSchedule.Events(settings.periodic()?PlayerBotPopulationPolicy.deadline(now,populationRandom,settings.presenceMin(),settings.presenceMax()):0,0,previous==null?0:previous.teleportAt(),previous==null?0:previous.placedLevel()));
    addedResidents.put(id,r);
   }
   if(!addedResidents.isEmpty()) {
    populationRepository.admitBatch(addedResidents,addedEvents);
    var updated=new TreeMap<>(residents);updated.putAll(addedResidents);residents=updated;nextWorldLoad=0;
   }
  }catch(Exception e){log.error("Server population maintenance failed; native identities/progress and saved configuration retained",e);}
 }
 private void provisionServerReserve(PlayerBotPopulationPolicy.Settings settings,Map<Integer,PlayerBotWorldPopulation.Pool> pools,int capacity,long now)throws Exception {
   // Factory-before-login, with one native job outside the manager monitor.
   // Pending identities count toward the finite bound but cannot be admitted.
    pools=serverPopulation.load();int e=0,a=0;for(var pool:pools.values())if(pool.race()==com.aionemu.gameserver.model.Race.ELYOS)e+=pool.characters().size();else a+=pool.characters().size();
    var race=e<(e+a+1)*settings.elyosPercent()/100.0?com.aionemu.gameserver.model.Race.ELYOS:com.aionemu.gameserver.model.Race.ASMODIANS;
    PlayerBotWorldPopulation.Pool selected=null;
    for(int shard=0;shard<PlayerBotPopulationPolicy.ACCOUNT_SHARDS;shard++) {
     int account=PlayerBotPopulationPolicy.account(race,shard);var pool=pools.get(account);
     if(pool==null) {
      pool=new PlayerBotWorldPopulation.Pool(account,"world-population-"+(-account),(byte)0,now,race,shard%2==0?com.aionemu.gameserver.model.Gender.MALE:com.aionemu.gameserver.model.Gender.FEMALE,PlayerBotWorldLooks.neutral(),capacity,List.of());serverPopulation.put(pool);
     }
     if(pool.characters().size()<Math.min(capacity,pool.desired())){selected=pool;break;}
    }
    if(selected==null)throw new IllegalStateException("Server bot account namespace exhausted; no identities reused");
    int maxPlayer=populationManager.playerLevelLimit(now);
    int level=PlayerBotPopulationPolicy.level(settings,maxPlayer,populationRandom);
    // Only new identities may adapt their initial level to occupied native camp bands.
    // Existing levels/XP/builds are never rewritten to follow a player.
    if(playerFocus.active() && !PlayerBotWorldPlacement.focusCompatible(race,level,playerFocus)) {
     var levels=new ArrayList<Integer>();for(int candidate=settings.minLevel();candidate<=settings.maxLevel();candidate++)
      if(PlayerBotWorldPlacement.focusCompatible(race,candidate,playerFocus))levels.add(candidate);
     if(!levels.isEmpty())level=levels.get(populationRandom.nextInt(levels.size()));
    }
    queueWorldCreation(selected,serverPopulation,level);
 }
 void initializeAutomaticAdmissions()throws java.io.IOException {
  if(automaticAdmissionsInitialized || !automaticPopulationReady)return;
  var retained=new TreeMap<>(residents);
  retained.entrySet().removeIf(e->PlayerBotPopulationLifecycle.resetAdmission(PlayerBotPopulationPolicy.serverAccount(e.getValue().account()),
   sessions.containsKey(e.getKey()),retiringWorldBots.contains(e.getKey()),retireQueue.containsKey(e.getKey())));
  if(!retained.equals(residents)){worldRoster.save(retained);residents=retained;}
  automaticAdmissionsInitialized=true;
  log.info("World-bot factory ready; saved characters retained; automatic admission intents rebuilt for target {}",effectiveWorldTarget);
 }
 int automaticPendingAdmissions(){return automaticPendingAdmissions(System.currentTimeMillis());}
 // A resident held for a field retry (a Warden waiting for a free beat) is not a
 // login batch to drain. Counting it, even only while its retry was due, kept
 // later batches closed while timed rotation removed bots, so the population
 // stalled far below its target. It still occupies its slot via the resident count.
 int automaticPendingAdmissions(long now){return residents==null?0:(int)residents.values().stream()
  .filter(r->PlayerBotPopulationPolicy.serverAccount(r.account()) && !sessions.containsKey(r.character()) && !retiringWorldBots.contains(r.character())
   && !fieldHolds.containsKey(r.character()) && nextWorldAdmission.getOrDefault(r.character(),0L)<=now).count();}
 void releaseSurplusPendingAdmissions(int target)throws java.io.IOException {
  int active=(int)sessions.values().stream().filter(s->s.world() && PlayerBotPopulationPolicy.serverAccount(s.bot().getAccount().getId())).count();
  int remaining=Math.max(0,target-active);var retained=new TreeMap<>(residents);
  for(var r:new TreeMap<>(residents).values())if(PlayerBotPopulationPolicy.serverAccount(r.account()) && !sessions.containsKey(r.character()) && !retiringWorldBots.contains(r.character()) && !retireQueue.containsKey(r.character())
   && r.character()!=focusJobId && !execution.busy(r.character()) && !PlayerBotLease.isReserved(r.character()) && !loginsInFlight.contains(r.character())) {
   // A player map change makes this offline login intent undrainable: the
   // loader excludes it, so retaining it would block the entire next reserve
   // batch. Release only geographic intent, in the same durable roster save;
   // native identities, character progress and saved events remain untouched.
   if(playerFocus.active() && !playerFocus.contains(r.map()))retained.remove(r.character());
   else if(remaining>0)remaining--;else retained.remove(r.character());
  }
  if(!retained.equals(residents)){worldRoster.save(retained);residents=retained;}
 }
 long populationManagerDelay(long now) {
  int seconds=PlayerBotConfig.POPULATION_UPDATE_INTERVAL_SECONDS;
  if(seconds<1 || seconds>3600)throw new IllegalArgumentException("Population update interval must be 1..3600 seconds");
  int online=(int)sessions.values().stream().filter(s->s.world() && PlayerBotPopulationPolicy.serverAccount(s.bot().getAccount().getId())).count();
  boolean initializing=Math.max(0,now-populationStartedAt)<510L*PlayerBotConfig.POPULATION_MAX;
  return (initializing?1L:seconds)*(online<PlayerBotConfig.POPULATION_MIN*0.9?500L:1000L);
 }
 private boolean populationRetirementAllowed(PlayerBotSession s) {
  var b=s.bot();
  if(!shuttingDown && !s.closing() && (populationManager.queueReserved(b.getObjectId())
   || com.aionemu.gameserver.services.AutoGroupService.getInstance().isLookingForInstance(b)))return false;
  if(!shuttingDown && !s.closing() && b.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController move && move.ridingPlatform())return false;
  return PlayerBotPopulationLifecycle.retirementAllowed(s.autonomous(),s.closing(),b.getPlayerGroup()!=null,b.isInAlliance(),s.closing());
 }
 private void commitPopulationDeparture(int id,long now)throws java.io.IOException {
  var event=populationSchedule.load().events().get(id);if(event==null)return;
  var settings=PlayerBotPopulationPolicy.settings();
  // A zero presence deadline records an already-committed departure. Recovery
  // must finish removing residence without sampling another offline break.
  long sampled=PlayerBotConfig.POPULATION_OFFLINE_COOLDOWN && event.presentUntil()>0?PlayerBotPopulationPolicy.deadline(now,populationRandom,settings.offlineMin(),settings.offlineMax()):0;
  long offline=PlayerBotPopulationLifecycle.postExpiryOfflineUntil(PlayerBotConfig.POPULATION_OFFLINE_COOLDOWN,event.offlineUntil(),sampled);
  populationSchedule.event(id,new PlayerBotPopulationSchedule.Events(0,offline,event.teleportAt(),event.placedLevel()));
 }
 // A pending native load must not consume a manager interval. The pinned manager
 // drains botLoading during its faster initialization cadence. Aion keeps its
 // single native worker and resumes population work at the next bounded poll.
 boolean serverPopulationDue(long now) {return !backgroundWork.busy() && now>=nextServerPopulation;}
 private PlayerBotPopulationSchedule.State reconcilePopulationTarget(long now,PlayerBotPopulationPolicy.Settings settings)throws java.io.IOException {
  var before=populationSchedule.load();var state=populationSchedule.reconcile(now,settings,PlayerBotConfig.POPULATION_ENABLED,populationRandom);
  requestedWorldTarget=PlayerBotConfig.POPULATION_ENABLED?state.target():0;
  effectiveWorldTarget=PlayerBotPopulationPolicy.target(requestedWorldTarget,PlayerBotConfig.WORLD_MAX_ACTIVE,
   (int)residents.values().stream().filter(r->!PlayerBotPopulationPolicy.serverAccount(r.account())).count());
  effectiveWorldTarget=playerFocus.target(effectiveWorldTarget);
  effectiveWorldTarget=heapGuard.target(effectiveWorldTarget,(int)sessions.values().stream().filter(s->s.world() && PlayerBotPopulationPolicy.serverAccount(s.bot().getAccount().getId())).count());
  if(before.target()!=state.target() || before.targetUntil()!=state.targetUntil())log.info("Server world-bot population target {} ({}..{})",requestedWorldTarget,settings.minimum(),settings.maximum());
  return state;
 }
 void worldWorkCompleted() {nextPopulation=0;nextServerPopulation=0;nextWorldLoad=0;}
 void nativeLoginCompleted(){nextPopulation=0;nextWorldLoad=0;}
 private void maintainPopulationManagement(long now) {
  if(shuttingDown || backgroundWork.busy() || !PlayerBotConfig.ENABLED || !PlayerBotConfig.WORLD_ENABLED || !PlayerBotConfig.POPULATION_ENABLED)return;
  try {
   var work=populationManager.poll(sessions.values(),now);if(work==null)return;
   int id=work.session().bot().getObjectId();
   if(!execution.claim(id,"population factory transition",now))return;
   focusJobId=id;
   boolean submitted=false;
   try {
    submitted=backgroundWork.submit(ThreadPoolManager.getInstance()::executeLongRunning,()->{
     focusJobThread=Thread.currentThread();
     try {synchronized(work.session()) {
      if(shuttingDown || !current(work.session()))return;
      if(work.action()==PlayerBotPopulationManager.Action.LEGION) {
       try {
        if(populationManager.legionAction(work.session()))log.info("World bot {} joined native legion {}",work.session().bot().getName(),work.session().bot().getLegion().getName());
       }catch(Exception e) {
        // A commit may have succeeded before native cache publication failed.
        // Withdraw the actor normally; do not expose stale membership to invites.
        work.session().markClosing();dismiss(work.session());throw e;
       }
       return;
      }
      if(work.action()==PlayerBotPopulationManager.Action.QUEUE_JOIN || work.action()==PlayerBotPopulationManager.Action.QUEUE_ENTER || work.action()==PlayerBotPopulationManager.Action.QUEUE_LEAVE) {
       if(populationManager.queueAction(work))log.info("World bot {}: {} (native mask {})",work.session().bot().getName(),work.reason(),work.mask());
       return;
      }
      if(work.action()==PlayerBotPopulationManager.Action.REVIVE) {
       if(!populationManager.reviveAllowed(work.session()) || !populationManager.reviveDue(work.session().bot(),System.currentTimeMillis()))return;
       if(com.aionemu.gameserver.services.dynamicevents.DynamicEventService.eventOf(work.session().bot())!=null
        || PlayerBotSieges.activeParticipant(work.session().bot()) || PlayerBotAhserion.activeParticipant(work.session().bot()))return;
       com.aionemu.gameserver.services.player.PlayerReviveService.bindRevive(work.session().bot());
       if(!work.session().bot().isDead()) {
        if(PlayerBotPopulationConfig.MOVE_IN_PLACE && !PlayerBotRoadDuty.onDuty(work.session().bot()))reviveInPlace(work.session());
        else populationManager.revived(work.session().bot());
       }
       PlayerBotPersistence.save(work.session().bot(),checkpoint(work.session()));return;
      }
      if(!populationManager.stage(work,System.currentTimeMillis()))return;
      // Persist the precise target before releasing the actor. Failed logout/rebuild
      // retries the same identity/target; it never allocates another character.
      PlayerBotPersistence.save(work.session().bot(),checkpoint(work.session()));
      populationManager.started(work);work.session().markClosing();dismiss(work.session());
      log.info("World population factory queued {} ({}) at level {}: {}",work.session().bot().getName(),id,work.level(),work.reason());
     }}catch(Exception e){log.error("World population factory transition {} deferred; native intent/character retained",id,e);}
     finally{focusJobThread=null;focusJobId=0;execution.complete(id);worldWorkCompleted();}
    });
   }finally{if(!submitted){focusJobId=0;execution.complete(id);}}
  }catch(Exception e){log.error("Population management pass deferred; native identities and protection data retained",e);}
 }
 public void onAutonomousRelease(Player bot) {
  if(bot!=null)try{populationManager.revived(bot);}catch(java.io.IOException e){log.warn("Autonomous release state update deferred for {}",bot.getName(),e);}
 }
 /** Revival without a reload: native bind revive already happened; teleport the live bot to a camp it can survive. */
 private void reviveInPlace(PlayerBotSession session)throws java.io.IOException {
  var bot=session.bot();var kind=populationManager.revivedInPlace(bot);
  PlayerBotWorldPlacement.Location target=null;String reason;
  if(kind==PlayerBotPopulationManager.Revival.FIELD){var s=PlayerBotWorldPlacement.chooseGrindDestination(bot.getRace(),bot.getLevel(),populationRandom);target=s.location();reason=s.reason();}
  else if(kind==PlayerBotPopulationManager.Revival.CITY){var s=PlayerBotWorldPlacement.chooseReserveDestination(bot.getRace(),bot.getLevel(),100,populationRandom);target=s.location();reason=s.reason();}
  else reason="stays at its bind point";
  boolean moved=target!=null && PlayerBotWorldPlacement.placeAt(session,target);
  if(moved && kind==PlayerBotPopulationManager.Revival.FIELD)populationManager.landed(bot);
  PlayerBotSupplies.provision(bot);PlayerBotCampSafety.REVIVED_IN_PLACE.incrementAndGet();
  if(moved)log.info("World bot {} ({}) revived in place and teleported to map {} ({}, {}, {}); no reload",bot.getName(),bot.getObjectId(),bot.getWorldId(),Math.round(bot.getX()),Math.round(bot.getY()),Math.round(bot.getZ()));
  else log.info("World bot {} ({}) revived in place at map {} ({}, {}); {}",bot.getName(),bot.getObjectId(),bot.getWorldId(),Math.round(bot.getX()),Math.round(bot.getY()),target==null?reason:"landing refused");
 }
 PlayerClass plannedPopulationClass(Player bot) {
  if(!PlayerBotPopulationPolicy.serverAccount(bot.getAccount().getId()))return PlayerBotWorldPopulation.playerClass(bot.getObjectId());
  try {return PlayerBotWorldPopulation.planned(serverPopulation.load().get(bot.getAccount().getId()),bot.getObjectId());}
  catch(java.io.IOException e){throw new IllegalStateException("Cannot read population specialization; identity retained",e);}
 }
 boolean placePopulation(PlayerBotSession session) {
  return placePopulation(session,false);
 }
 boolean populationReviveReady(Player bot,long now) {
  try{return populationManager.reviveDue(bot,now);}catch(java.io.IOException e){log.error("World bot revival event {} retained pending native checkpoint",bot.getObjectId(),e);return false;}
 }
  public void populationLevelChanged(Player bot,int oldLevel,int newLevel) {PlayerBotWorldOutcomes.levelChanged(bot,oldLevel,newLevel);populationManager.levelChanged(bot,oldLevel,newLevel);}
 private boolean placePopulation(PlayerBotSession session,boolean focusMove) {
   if(PlayerBotRoadDuty.onDuty(session.bot()))return false;
  if(PlayerBotFindGroup.committed(session.bot()) || session.worldExcursion())return false;
  if(!PlayerBotConfig.POPULATION_ENABLED || !PlayerBotPopulationPolicy.serverAccount(session.bot().getAccount().getId()) || !PlayerBotWorldPlacement.idle(session))return false;
  var bot=session.bot();long now=System.currentTimeMillis();
  try {
   if(now<nextPlacementAttempt.getOrDefault(bot.getObjectId(),0L))return false;
   var committed=populationSchedule.peek();if(committed==null)return false;
   var event=committed.events().get(bot.getObjectId());if(event==null)return false;
   boolean stranded=PlayerBotWorldActivities.stranded(bot,now);
   if(!focusMove && !stranded && event.placedLevel()==0 && now<event.teleportAt())return false;
   boolean initial=event.placedLevel()==0;
   if(!initial && (PlayerBotWorldAscension.pending(bot) || !focusMove && (!PlayerBotWorldActivities.idle(bot) || !stranded && now<event.teleportAt() && event.placedLevel()==bot.getLevel())))return false;
   var settings=PlayerBotPopulationPolicy.settings();
   Set<Integer> focusMaps=Set.of();
   if(focusMove) {
    var counts=focusCounts();counts.computeIfPresent(bot.getWorldId(),(map,count)->Math.max(0,count-1));
    int admitted=(int)residents.values().stream().filter(r->PlayerBotPopulationPolicy.serverAccount(r.account())).count();
    var demand=playerFocus.available(counts,PlayerBotPopulationLifecycle.redistributionCeiling(effectiveWorldTarget,admitted));if(!demand.active())return false;focusMaps=demand.maps();
   }
   // Write the retry time first. Native teleport errors cannot produce a rapid relocation loop.
   nextPlacementAttempt.put(bot.getObjectId(),now+30000);
   populationSchedule.event(bot.getObjectId(),new PlayerBotPopulationSchedule.Events(event.presentUntil(),event.offlineUntil(),now+30000,event.placedLevel()));
   if(!PlayerBotWorldPlacement.place(session,stranded?PlayerBotWorldPlacement.Purpose.FIELD_RESCUE:PlayerBotWorldPlacement.Purpose.POPULATION,settings.cityChance(),populationRandom,focusMaps))return false;
   if(stranded){log.info("World bot {} has no reachable eligible activity; moved to a validated field camp with the same saved character/progress",bot.getName());nextPresenceReuse.put(bot.getObjectId(),now+PlayerBotPlayerPresence.REUSE_COOLDOWN_MS);}
   if(focusMove)PlayerBotActivityMetrics.FOCUS_MOVES.increment();
   boolean atTown=PlayerBotWorldPlacement.atHub(bot);
   populationSchedule.event(bot.getObjectId(),new PlayerBotPopulationSchedule.Events(event.presentUntil(),event.offlineUntil(),
    PlayerBotPopulationPolicy.nextPlacementDeadline(now,populationRandom,atTown,PlayerBotConfig.WORLD_TOWN_ROTATION_ENABLED,
     PlayerBotConfig.WORLD_TOWN_ROTATION_MIN_SECONDS,PlayerBotConfig.WORLD_TOWN_ROTATION_MAX_SECONDS,settings.teleportMin(),settings.teleportMax()),bot.getLevel()));
   populationManager.placed(bot);
   return true;
  }catch(Exception e){log.error("Population placement failed for {}; native character retained",bot.getName(),e);return false;}
 }

	/** Population residency survives controller logout; adapted from pinned RandomPlayerbotMgr. */
	public void startWorldBots() {
		PlayerBotConfig.validatePvp();
		PlayerBotPopulationConfig.validate();
		PlayerBotProfessions.prepare();
		populationManager.initialize();
		// Static recipe/material discovery used to run in the first actor's
		// decision while other actors waited for its catalog monitor. Build once
		// after native data validation and before starting any bot decision tasks.
		if(PlayerBotConfig.ENABLED && PlayerBotConfig.QUESTS_ENABLED) {
			if(PlayerBotConfig.QUEST_CRAFTING || PlayerBotConfig.QUEST_MATERIALS)PlayerBotQuestCrafting.prepare();
			if(PlayerBotConfig.QUEST_MATERIALS)PlayerBotQuestMaterials.prepare();
		}
		synchronized(populationLock) {
		try {
			loadWorldRoster();
			if(PlayerBotConfig.ENABLED && PlayerBotConfig.WORLD_ENABLED)reconcilePopulationTarget(System.currentTimeMillis(),PlayerBotPopulationPolicy.settings());
			if(!residents.isEmpty() || !population.load().isEmpty() || PlayerBotConfig.POPULATION_ENABLED)startTasks();
		}
		catch(Exception e){log.error("World bot roster could not be loaded; no residents were started",e);}}
	}
	private void loadWorldRoster() throws java.io.IOException {synchronized(populationLock){if(residents==null)residents=worldRoster.load();}}
	public synchronized void publishWorldBot(Player owner,String name) {
		if(!PlayerBotConfig.ENABLED || !PlayerBotConfig.WORLD_ENABLED || shuttingDown)throw new IllegalArgumentException("World bots are disabled.");
		var session=find(owner,name);synchronized(session){if(!current(session))throw new IllegalArgumentException("This companion has left; refresh before retrying.");var bot=session.bot();
		if(!session.generated() || session.world() || bot.getAccount().getId()!=owner.getAccount().getId())throw new IllegalArgumentException("Only your own Temporary Bots can become world residents.");
		if(owner.isInInstance() || bot.isInInstance() || owner.isFlying() || bot.isFlying() || owner.isDead() || bot.isDead()
			|| owner.getController().isInCombat() || bot.getController().isInCombat() || bot.isTrading() || bot.isCasting() || session.closing())
			throw new IllegalArgumentException("Register a living, idle Temporary Bot on the ground in an ordinary world map.");
		try {
			loadWorldRoster();if(residents.size()>=PlayerBotConfig.WORLD_MAX_ACTIVE)throw new IllegalArgumentException("World population limit reached.");
			var r=new PlayerBotWorldRoster.Resident(bot.getAccount().getId(),bot.getObjectId(),bot.getWorldId(),bot.getX(),bot.getY(),bot.getZ(),bot.getHeading());
			validateResidence(r);
			PlayerBotPersistence.save(bot,r.home());
			synchronized(populationLock){if(residents.size()>=PlayerBotConfig.WORLD_MAX_ACTIVE && !residents.containsKey(bot.getObjectId()))throw new IllegalArgumentException("World population limit reached; companion remains owned.");var updated=new java.util.TreeMap<>(residents);updated.put(bot.getObjectId(),r);worldRoster.save(updated);residents=updated;}
			homes.put(bot.getObjectId(),r.home());
			bot.setWorldBotController(0);releaseWorldControl(session);
			PacketSendUtility.sendMessage(owner,bot.getName()+" is now an independent world bot. Invite it through the normal party menu.");
		}catch(java.io.IOException | java.sql.SQLException e){throw new IllegalStateException("World residence could not be saved",e);}}
	}
	public synchronized void withdrawWorldBot(Player owner,String name) {
		try {
			loadWorldRoster();
			var entry=PlayerBotRoster.list(owner.getAccount().getId()).stream().filter(r->name.equalsIgnoreCase(r.name())).findFirst().orElseThrow(()->new IllegalArgumentException("Choose your own registered world bot."));
			var r=residents.get(entry.id());if(r==null || r.account()!=owner.getAccount().getId())throw new IllegalArgumentException("That character is not your world resident.");
			if(population.load().values().stream().anyMatch(p->p.characters().contains(entry.id())))throw new IllegalArgumentException("This bot belongs to the automatic population. Use .bot worldpool <count> to change its population target.");
			if(!sessions.containsKey(entry.id()) && loginsInFlight.contains(entry.id()))throw new IllegalStateException("That bot is entering the world right now; try again in a moment.");
			retiringWorldBots.add(entry.id());var session=sessions.get(entry.id());
			if(session!=null)dismiss(session);else removeResidence(entry.id());
			if(residents.containsKey(entry.id()))throw new IllegalStateException("World bot remains reserved pending a successful save; withdrawal will retry.");
			PacketSendUtility.sendMessage(owner,name+" withdrawn from the world. Its saved native character and progress remain in your roster.");
		}catch(java.io.IOException e){throw new IllegalStateException("World residence could not be updated",e);}
	}
	private void removeResidence(int id)throws java.io.IOException {synchronized(populationLock) {
		var updated=new java.util.TreeMap<>(residents);updated.remove(id);worldRoster.save(updated);residents=updated;retiringWorldBots.remove(id);expiryRetirements.remove(id);retireQueue.remove(id);fieldHolds.remove(id);}
	}
	public List<String> worldBots() {
		return sessions.values().stream().filter(PlayerBotSession::world).map(s->s.bot().getName()+" Lv"+s.bot().getLevel()+" map "+s.bot().getWorldId()+" "+(s.closing()?"saving":s.autonomous()?"independent": "party: "+s.owner().getName())).sorted().toList();
	}
 public int companionCount(){return (int)sessions.values().stream().filter(s->!s.world()).count();}
 public List<String> worldBots(Player viewer,int page,boolean here) {
  if(page<1)throw new IllegalArgumentException("Use .bot worldlist [page starting at 1] [here].");
  var bots=sessions.values().stream().filter(s->s.world() && s.bot().isSpawned() && !s.closing())
   .filter(s->!here || s.bot().getWorldId()==viewer.getWorldId() && s.bot().getInstanceId()==viewer.getInstanceId())
   .sorted(here?Comparator.comparingDouble((PlayerBotSession s)->com.aionemu.gameserver.utils.PositionUtil.getDistance(viewer,s.bot()))
    .thenComparing(s->s.bot().getName()):Comparator.comparing(s->s.bot().getName())).toList();
  int pages=Math.max(1,(bots.size()+19)/20);var lines=new ArrayList<String>();
  lines.add("Spawned world bots"+(here?" on your map/instance":"")+": "+bots.size()+". Page "+page+"/"+pages+". Use .bot worldstats for totals.");
  if(page>pages)return lines;
  for(var s:bots.subList((page-1)*20,Math.min(bots.size(),page*20))) {
   var b=s.bot();lines.add(b.getName()+" #"+b.getObjectId()+" "+b.getRace()+" Lv"+b.getLevel()+" map "+b.getWorldId()+" instance "+b.getInstanceId()
    +String.format(Locale.ROOT," (%.0f, %.0f, %.0f) ",b.getX(),b.getY(),b.getZ())
    +(here?String.format(Locale.ROOT,"%.0fm away, %s; ",com.aionemu.gameserver.utils.PositionUtil.getDistance(viewer,b),viewer.getKnownList().sees(b)?"visible to you":"outside your current visibility"):"")+s.activitySummary());
  }
  return lines;
 }
 public List<String> worldStats(Player viewer) {
  var active=sessions.values().stream().filter(s->s.world() && s.bot().isSpawned() && !s.closing()).toList();
  int global=(int)active.stream().filter(s->PlayerBotPopulationPolicy.serverAccount(s.bot().getAccount().getId())).count();
  int admitted=residents==null?0:(int)residents.values().stream().filter(r->PlayerBotPopulationPolicy.serverAccount(r.account())).count();
  var lines=new ArrayList<String>();
  try {var pools=serverPopulation.load();var settings=PlayerBotPopulationPolicy.settings();
   int poolSize=pools.values().stream().mapToInt(p->p.characters().size()).sum();
   int poolCapacity=PlayerBotPopulationRotation.poolCapacity(settings.maximum(),PlayerBotConfig.WORLD_MAX_ACTIVE,settings.periodic(),PlayerBotConfig.POPULATION_ROTATION_RATIO,
    Math.min(100,Math.max(1,PlayerBotConfig.GENERATED_MAX_PER_ACCOUNT)));
   var ids=new HashSet<Integer>();pools.values().forEach(p->ids.addAll(p.characters()));long now=System.currentTimeMillis();
   long cooldown=populationSchedule.load().events().entrySet().stream().filter(e->ids.contains(e.getKey()) && e.getValue().offlineUntil()>now).count();
   lines.add("Persistent world pool identities="+poolSize+"/"+poolCapacity+" (includes pending reservations); registered inactive="+Math.max(0,poolSize-global)+", offline cooldown="+cooldown
   +"; newly created this run="+createdWorldCharacters+", saved-character loads this run="+loadedWorldCharacters
   +". Offline characters are reused; creation only fills a pool shortfall.");
   lines.add("Automatic population phase: "+(!automaticPopulationReady?"provisioning finite saved pool before login":!automaticAdmissionsInitialized?"rebuilding startup admission intents":automaticPendingAdmissions()>0?"draining saved-login batch":"managing online population")
    +"; lower targets stop new admissions, existing residents leave through timed rotation.");}
  catch(java.io.IOException e){throw new IllegalStateException("Cannot read persistent world population; saved file retained",e);}
  lines.add(populationManager.summary());
  lines.add(PlayerBotPlayerPresence.summary(World.getInstance().getAllPlayers()));
  lines.add("World population: requested="+requestedWorldTarget+", target="+effectiveWorldTarget+", spawned="+global+", remaining="+Math.max(0,effectiveWorldTarget-global)
   +", admitted waiting="+Math.max(0,admitted-global)+", native job="+(backgroundWork.busy()?"in progress":"idle")+", world limit="+PlayerBotConfig.WORLD_MAX_ACTIVE+"; companions="+companionCount()+"/"+PlayerBotConfig.MAX_ACTIVE
   +"; workers active/awake/dormant/overflow/companions/saves="+ACTIVE_WORLD_WORKERS+"/"+AUTONOMOUS_WORKERS+"/"+DORMANT_WORKERS+"/"+OVERFLOW_WORKERS+"/"+COMPANION_SHARDS+"/"+CHECKPOINT_WORKERS
   +"; logins/min="+loginRate.perMinute(System.currentTimeMillis())+", logins in flight="+loginWork.running()+", login workers="+PlayerBotLoginLane.size(loginExecutor));
  lines.add(heapGuard.summary());
  if(playerFocus.active())lines.add("Player-area population: maps="+new TreeSet<>(playerFocus.maps())+", redistributing existing population="+PlayerBotPopulationLifecycle.redistributionCeiling(effectiveWorldTarget,admitted)
   +", preferred camp radius="+playerFocus.radius()+"m; safe redistribution is paced; unseen excess is saved offline, existing characters reused.");
  long elyos=active.stream().filter(s->s.bot().getRace()==com.aionemu.gameserver.model.Race.ELYOS).count();
  lines.add("All spawned world bots="+active.size()+", Elyos="+elyos+", Asmodians="+(active.size()-elyos)
   +", combat="+active.stream().filter(s->s.bot().getController().isInCombat()).count()+", dead="+active.stream().filter(s->s.bot().isDead()).count()
   +", looting="+active.stream().filter(s->s.bot().isLooting()).count()+", traveling to quest="+active.stream().filter(s->PlayerBotWorldActivities.questTravel(s.bot())).count()
   +", traveling to grind="+active.stream().filter(s->PlayerBotWorldActivities.grindTravel(s.bot())).count());
  lines.add("World goals: bots with goals="+active.stream().filter(s->PlayerBotGearPolicy.goalCount(s.bot())>0).count()
   +", open goals="+active.stream().mapToInt(s->PlayerBotGearPolicy.goalCount(s.bot())).sum()
   +", with a monster source="+active.stream().filter(s->!PlayerBotGearPolicy.goalDrops(s.bot()).isEmpty()).count()
   +", fights joined to help a player="+PlayerBotBystanders.helps()+", hunts started="+PlayerBotWorldActivities.goalHuntsStarted()+", hunting now="+active.stream().filter(s->PlayerBotWorldActivities.goalHuntTravel(s.bot())).count()+", "+PlayerBotWorldActivities.huntStats()
   +"; "+PlayerBotLoadouts.worldStats()+"; "+PlayerBotMarket.stats()+"; "+PlayerBotCare.stats()+"; "+PlayerBotProfessions.stats());
  var liveLevels=new TreeMap<Integer,Integer>();
  for(var s:active)if(PlayerBotPopulationManager.global(s.bot()))liveLevels.merge((int)s.bot().getLevel(),1,Integer::sum);
  lines.add("Live global level distribution (native visible levels): "+liveLevels);
  // Only the periodic report (no viewer) closes the measurement window; UI queries just read it.
  lines.add(PlayerBotActivityMetrics.report(active,viewer==null));
  lines.add(PlayerBotCampSafety.stats(System.currentTimeMillis()).substring("Playerbots: ".length()));
  lines.add("Local work: enabled="+PlayerBotOffscreenTurnIns.enabled()+", "+PlayerBotOffscreenTurnIns.stats()+", presence picks with local work="+PlayerBotPresencePicks.stats());
  lines.add("Detail tiers: "+PlayerBotDetailTier.stats(active));
  lines.add("PvP: "+PlayerBotPvpStats.stats()+", "+PlayerBotDuels.stats()+", "+PlayerBotLeanings.stats());
  lines.add("Leanings: "+PlayerBotLeanings.activity());
  lines.add("Sieges: "+PlayerBotSieges.stats());
  lines.add("Bases: "+PlayerBotBases.stats());
  lines.add("Battleground objectives: "+PlayerBotBattlegroundObjectives.stats());
  lines.add("Dredgion: "+PlayerBotDredgion.stats());
  lines.add("Kamar: "+PlayerBotKamar.stats());
  lines.add("Ophidan Bridge: "+PlayerBotOphidanBridge.stats());
  lines.add("Iron Wall: "+PlayerBotIronWall.stats());
  lines.add("Idgel Dome: "+PlayerBotIdgelDome.stats());
  lines.add("Arenas: "+PlayerBotArenas.stats());
  lines.add("Find Group runs: "+PlayerBotRunBriefing.stats());
  lines.add("World activity: dormant="+active.stream().filter(PlayerBotSession::dormant).count()
   +"; unoccupied-map dormancy="+PlayerBotConfig.WORLD_ONLY_OCCUPIED_MAPS+"; companions remain active with their owners.");
  if(PlayerBotConfig.NAVIGATION_WHOLE_ROUTE)lines.add(PlayerBotWholeRoute.summary());
  lines.add(com.aionemu.gameserver.services.dynamicevents.DynamicEventService.summary());
  var mesh=PlayerBotMeshRoute.outcomes();
  if(!mesh.isEmpty())lines.add("Navmesh corridor checks since last report: "+mesh);
  PlayerBotMeshRoute.flushAreas(java.nio.file.Path.of("log","navmesh_areas-"+NAVMESH_REPORT_RUN+".csv"));
  // What awake world bots are actually doing, so stalls show up in the log.
  var states=new TreeMap<String,Integer>();var examples=new HashMap<String,String>();
  for(var s:active)if(s.autonomous() && !s.dormant() && !s.bot().isDead()){
   var state=s.diagnosticState();states.merge(state,1,Integer::sum);
   // Idle states name one actor, so a stall can be found without standing next to it.
   if(state.contains("did: idle"))examples.putIfAbsent(state,s.bot().getName()+" map "+s.bot().getWorldId()
    +String.format(Locale.ROOT," (%.0f, %.0f)",s.bot().getX(),s.bot().getY())+(s.bot().isCasting()?" casting":"")+(s.bot().isInTeam()?" in party":""));
  }
  if(!states.isEmpty())lines.add("Awake world bot states: "+states.entrySet().stream().sorted(Map.Entry.<String,Integer>comparingByValue().reversed())
   .limit(10).map(e->e.getValue()+" x "+e.getKey()+(examples.containsKey(e.getKey())?" [e.g. "+examples.get(e.getKey())+"]":"")).collect(java.util.stream.Collectors.joining("; ")));
  var maps=new TreeMap<String,Integer>();for(var s:active){var b=s.bot();maps.merge("map "+b.getWorldId()+" instance "+b.getInstanceId(),1,Integer::sum);}
  maps.forEach((map,count)->lines.add(map+": "+count+" spawned"));
  if(viewer!=null)lines.add("On your map/instance: "+active.stream().filter(s->s.bot().getWorldId()==viewer.getWorldId() && s.bot().getInstanceId()==viewer.getInstanceId()).count()+". Use .bot worldlist 1 here for coordinates.");
  return lines;
 }
 private void reportWorldPopulation(){
  long now=System.currentTimeMillis();if(now<nextWorldReport)return;nextWorldReport=now+30000;
  var current=worldStats(null);
   // Drain completion deltas only at the periodic report, never from UI queries.
   // Always emit this line: equal nonzero deltas in adjacent windows are still new work.
   for(var line:current)if(line.startsWith("World goals:"))log.info("Playerbots: {}; {}",line,PlayerBotWorldOutcomes.report());
   else if(!lastWorldReport.contains(line))log.info("Playerbots: {}",line);
  // A map disappearing from the current snapshot is also a population change.
  for(var previous:lastWorldReport)if(previous.startsWith("map ")) {
   var map=previous.substring(0,previous.indexOf(':')+1);
   if(current.stream().noneMatch(line->line.startsWith(map)))log.info("Playerbots: {} 0 spawned",map);
  }
  lastWorldReport=List.copyOf(current);
 }
 private Map<Integer,Integer> focusCounts() {
  var counts=new HashMap<Integer,Integer>();if(residents!=null)for(var r:residents.values())if(PlayerBotPopulationPolicy.serverAccount(r.account())) {
   var session=sessions.get(r.character());int map=session==null?r.map():session.bot().getWorldId();
   if(session==null || !session.closing())counts.merge(map,1,Integer::sum);
  }
  return counts;
 }
 /** One safe local reuse at a time, independent of the worldwide target/factory. */
 private void maintainPlayerPresence(long now) {
  if(!PlayerBotPlayerPresence.enabled() || shuttingDown || backgroundWork.busy() || now<nextPlayerPresenceWork)return;
  nextPlayerPresenceWork=now+2000;
  var demand=PlayerBotPlayerPresence.demand(World.getInstance().getAllPlayers());if(!demand.active())return;
  var candidates=new ArrayList<>(sessions.values());Collections.shuffle(candidates,new Random(populationRandom.nextLong()));
  // Phase 1.3: score a bounded sample of eligible bots and move the one with the most work in the player's area.
  var eligible=new ArrayList<PlayerBotSession>();var areas=new HashMap<PlayerBotSession,PlayerBotPopulationFocus.Snapshot>();
  for(var session:candidates) {
   if(eligible.size()>=PlayerBotPresencePicks.SAMPLE)break;
   var bot=session.bot();int id=bot.getObjectId();
   if(!session.autonomous() || session.closing() || !PlayerBotPlayerPresence.global(bot) || !bot.isSpawned() || PlayerBotRoadDuty.assigned(bot)
    || PlayerBotPlayerPresence.resident(bot) || PlayerBotFindGroup.committed(bot) || session.worldExcursion()
    || com.aionemu.gameserver.services.dynamicevents.DynamicEventService.eventOf(bot)!=null
    || !PlayerBotWorldPlacement.idle(session) || PlayerBotWorldAscension.pending(bot)
    || PlayerBotWorldActivities.committedTravel(bot) && PlayerBotWorldActivities.questTravel(bot)
    || now<nextPlacementAttempt.getOrDefault(id,0L) || PlayerBotPlayerPresence.reuseCoolingDown(now,nextPresenceReuse.getOrDefault(id,0L)) || focusProtected(session))continue;
   var area=PlayerBotPlayerPresence.demand(World.getInstance().getAllPlayers(),bot.getRace(),bot.getLevel());
   if(!area.active())continue;
   eligible.add(session);areas.put(session,area);
  }
  var scores=new HashMap<PlayerBotSession,Integer>();
  for(var session:PlayerBotPresencePicks.rank(eligible,s->scores.computeIfAbsent(s,k->PlayerBotPresencePicks.fit(k.bot(),areas.get(k))))) {
   var bot=session.bot();int id=bot.getObjectId();
   if(!execution.claim(id,"nearby player presence",now))continue;
   boolean localWork=scores.getOrDefault(session,0)>0;
   focusJobId=id;boolean submitted=false;
   try {
    submitted=backgroundWork.submit(ThreadPoolManager.getInstance()::executeLongRunning,()->{
     focusJobThread=Thread.currentThread();
     try{synchronized(session){
      if(shuttingDown || sessions.get(id)!=session || !PlayerBotPlayerPresence.enabled() || focusProtected(session) || PlayerBotRoadDuty.assigned(bot)
       || PlayerBotPlayerPresence.resident(bot) || PlayerBotPlayerPresence.reuseCoolingDown(System.currentTimeMillis(),nextPresenceReuse.getOrDefault(id,0L))
       || PlayerBotFindGroup.committed(bot) || session.worldExcursion() || PlayerBotWorldAscension.pending(bot)
       || com.aionemu.gameserver.services.dynamicevents.DynamicEventService.eventOf(bot)!=null
       || PlayerBotWorldActivities.committedTravel(bot) && PlayerBotWorldActivities.questTravel(bot))return;
      var state=populationSchedule.peek();var event=state==null?null:state.events().get(id);if(event==null)return;
      // Native SQL continues to own the existing relocation event and retry deadline.
      long attempt=System.currentTimeMillis();nextPlacementAttempt.put(id,attempt+30000);
      populationSchedule.event(id,new PlayerBotPopulationSchedule.Events(event.presentUntil(),event.offlineUntil(),attempt+30000,event.placedLevel()));
      if(!PlayerBotWorldPlacement.placePresence(session,populationRandom))return;
      nextPresenceReuse.put(id,attempt+PlayerBotPlayerPresence.REUSE_COOLDOWN_MS);
      var settings=PlayerBotPopulationPolicy.settings();
      populationSchedule.event(id,new PlayerBotPopulationSchedule.Events(event.presentUntil(),event.offlineUntil(),
       PlayerBotPopulationPolicy.deadline(attempt,populationRandom,settings.teleportMin(),settings.teleportMax()),bot.getLevel()));
      populationManager.placed(bot);
      PlayerBotActivityMetrics.PRESENCE_IN.increment();PlayerBotPresencePicks.picked(localWork);
      log.info("Player-area presence reused {} ({}) on map {}; worldwide target/identity retained",bot.getName(),id,bot.getWorldId());
     }}catch(Exception e){log.error("Nearby player presence {} deferred; native identity and progress retained",id,e);}
     finally{focusJobThread=null;focusJobId=0;execution.complete(id);worldWorkCompleted();}
    });
   }finally{if(!submitted){focusJobId=0;execution.complete(id);}}
   return;
  }
 }
 private boolean focusProtected(PlayerBotSession session) {
  var bot=session.bot();return populationManager.queueReserved(bot.getObjectId())
   || com.aionemu.gameserver.services.AutoGroupService.getInstance().isLookingForInstance(bot)
   || com.aionemu.gameserver.services.dynamicevents.DynamicEventService.eventOf(bot)!=null
   || session.worldExcursion() || PlayerBotPopulationFocus.protectedActor(session.autonomous(),session.closing(),PlayerBotWorldPlacement.idle(session),
   focusHumans.stream().anyMatch(p->p.isSpawned() && p.getInstanceId()==1 && p.getWorldId()==bot.getWorldId()
    && com.aionemu.gameserver.utils.PositionUtil.getDistance(p,bot)<150),
   bot.getKnownList().streamPlayers().anyMatch(p->!p.isPlayerBot() && p.getKnownList().sees(bot)));
 }
 private boolean focusSuitable(PlayerBotSession session) {
  var bot=session.bot();return playerFocus.contains(bot.getWorldId())
   && PlayerBotWorldPlacement.focusCompatibleOnMap(bot.getRace(),bot.getLevel(),bot.getWorldId());
 }
 /** One native move/save at a time, separate from AI ticks and complete-character SQL. */
 private void maintainPlayerFocus(long now)throws java.io.IOException {
  if(now>=nextFocusSnapshot) {
   nextFocusSnapshot=now+2000;var players=World.getInstance().getAllPlayers();
   focusHumans=players.stream().filter(p->!p.isPlayerBot() && p.isSpawned()).toList();
   var next=PlayerBotPopulationFocus.capture(focusHumans);
   if(!next.maps().equals(playerFocus.maps()))nextServerPopulation=0;
   playerFocus=next;
  }
  if(!playerFocus.active() || residents==null || !automaticPopulationReady || !automaticAdmissionsInitialized || backgroundWork.busy() || now<nextFocusWork || shuttingDown
   || !PlayerBotConfig.ENABLED || !PlayerBotConfig.WORLD_ENABLED || !PlayerBotConfig.POPULATION_ENABLED)return;
  nextFocusWork=now+2000;var counts=focusCounts();
  var eligible=sessions.values().stream().filter(s->s.world() && PlayerBotPopulationPolicy.serverAccount(s.bot().getAccount().getId()))
   .filter(s->!focusProtected(s)).toList();
  int admitted=(int)residents.values().stream().filter(r->PlayerBotPopulationPolicy.serverAccount(r.account())).count();
  // A lower random target stops admissions; it does not turn map distribution into forced logout.
  int distribution=PlayerBotPopulationLifecycle.redistributionCeiling(effectiveWorldTarget,admitted);
  for(var s:eligible) {
   var b=s.bot();boolean offMap=!focusSuitable(s);
   boolean distant=!playerFocus.nearby(b.getWorldId(),b.getX(),b.getY(),b.getZ());
   boolean shortage=playerFocus.maps().stream().anyMatch(map->counts.getOrDefault(map,0)<playerFocus.mapTarget(map,distribution));
   var demand=offMap?playerFocus.available(counts,distribution):playerFocus;
   if((offMap && shortage || !offMap && distant && playerFocus.mapTarget(b.getWorldId(),distribution)>0
    && counts.getOrDefault(b.getWorldId(),0)<=playerFocus.mapTarget(b.getWorldId(),distribution)) && now>=nextPlacementAttempt.getOrDefault(b.getObjectId(),0L)
    && !PlayerBotPlayerPresence.reuseCoolingDown(now,nextPresenceReuse.getOrDefault(b.getObjectId(),0L))
    && demand.active() && !PlayerBotWorldAscension.pending(b) && PlayerBotWorldPlacement.focusCompatible(b.getRace(),b.getLevel(),demand)) {
    focusJobId=b.getObjectId();
    // A refused job must not leave the bot marked as being moved: its decisions skip while the mark stands.
    if(!backgroundWork.submit(ThreadPoolManager.getInstance()::executeLongRunning,()->{
     focusJobThread=Thread.currentThread();
     try{synchronized(s){if(!shuttingDown && sessions.get(b.getObjectId())==s && !focusProtected(s) && !PlayerBotPlayerPresence.reuseCoolingDown(System.currentTimeMillis(),nextPresenceReuse.getOrDefault(b.getObjectId(),0L)))placePopulation(s,true);}}
     catch(Exception e){log.error("Player-area relocation failed for {}; native character retained",b.getName(),e);}
     finally{focusJobThread=null;focusJobId=0;worldWorkCompleted();}
    }))focusJobId=0;
    return;
   }
  }
  // Save unobserved excess/off-map actors offline. Never retire player-controlled/manual actors.
  var retire=eligible.stream().filter(s->!focusSuitable(s)
   || counts.getOrDefault(s.bot().getWorldId(),0)>playerFocus.mapTarget(s.bot().getWorldId(),distribution))
   .sorted(Comparator.comparingInt(s->focusSuitable(s)?1:0)).findFirst().orElse(null);
  PlayerBotWorldRoster.Resident pending=retire==null?residents.values().stream()
   .filter(r->PlayerBotPopulationPolicy.serverAccount(r.account()) && !sessions.containsKey(r.character())
    && !populationManager.queueReserved(r.character()) && !playerFocus.contains(r.map()) && !loginsInFlight.contains(r.character()))
   .findFirst().orElse(null):residents.get(retire.bot().getObjectId());
  if(pending==null)return;int id=pending.character();focusJobId=id;
  if(!backgroundWork.submit(ThreadPoolManager.getInstance()::executeLongRunning,()->{
   focusJobThread=Thread.currentThread();
   try {
    synchronized(retire==null?populationLock:retire) {
     if(shuttingDown || !playerFocus.active())return;
     if(retire!=null) {
      var bot=retire.bot();
      if(sessions.get(id)!=retire || focusProtected(retire)
       || PlayerBotWorldPlacement.nearHuman(bot.getWorldId(),bot.getX(),bot.getY(),bot.getZ())
       || focusSuitable(retire) && focusCounts().getOrDefault(bot.getWorldId(),0)<=playerFocus.mapTarget(bot.getWorldId(),
        PlayerBotPopulationLifecycle.redistributionCeiling(effectiveWorldTarget,(int)residents.values().stream().filter(r->PlayerBotPopulationPolicy.serverAccount(r.account())).count())))return;
      retiringWorldBots.add(id);retire.markClosing();
     }else if(!residents.containsKey(id) || sessions.containsKey(id) || populationManager.queueReserved(id) || loginsInFlight.contains(id)
      || playerFocus.contains(residents.get(id).map()))return;
    }
    var event=populationSchedule.load().events().get(id);
    // Geographic retirement never creates a timer or erases an existing saved cooldown.
    populationSchedule.event(id,new PlayerBotPopulationSchedule.Events(0,event==null?0:event.offlineUntil(),
     event==null?0:event.teleportAt(),event==null?0:event.placedLevel()));
    if(retire==null)removeResidence(id);else dismiss(retire);
   }catch(Exception e){log.error("Player-area retirement {} held pending a successful native save",id,e);}
   finally{focusJobThread=null;focusJobId=0;worldWorkCompleted();}
  }))focusJobId=0;
 }
	private void validateResidence(PlayerBotWorldRoster.Resident r) {
		if(r==null)throw new IllegalArgumentException("World residence record is missing during release/unload.");
		var map=World.getInstance().getWorldMap(r.map());
		if(map==null || map.isInstanceType() || map.getMainWorldMapInstance().getRegion(r.x(),r.y(),r.z())==null)
			throw new IllegalArgumentException("World residence must be a valid open-world position.");
	}
 private void loadWorldResidents(){loadWorldResidents(false);}
 private void loadWorldResidents(boolean manualOnly) {
  loadWorldResidents(manualOnly,false);
 }
 private void loadWorldResidents(boolean manualOnly,boolean queuedOnly) {
  if(residents==null || !PlayerBotConfig.WORLD_ENABLED || !PlayerBotConfig.ENABLED || shuttingDown || System.currentTimeMillis()<nextWorldLoad)return;
  // UpdateAIInternal logs in the next batch only when botLoading is empty.
  if(loginWork.running()>0)return;
  // An empty manual-priority probe must not postpone the automatic loader that
  // runs later in this same maintenance poll.
  if(!manualOnly)nextWorldLoad=System.currentTimeMillis()+500;
  synchronized(populationLock) {
  int world=(int)sessions.values().stream().filter(PlayerBotSession::world).count();
  int global=(int)sessions.values().stream().filter(s->s.world() && PlayerBotPopulationPolicy.serverAccount(s.bot().getAccount().getId())).count();
  int target=PlayerBotPopulationPolicy.target(PlayerBotConfig.POPULATION_ENABLED?requestedWorldTarget:0,PlayerBotConfig.WORLD_MAX_ACTIVE,
   (int)residents.values().stream().filter(r->!PlayerBotPopulationPolicy.serverAccount(r.account())).count());
  if(world>=PlayerBotConfig.WORLD_MAX_ACTIVE)return;
  var pending=populationLoadCandidates(manualOnly,target,global,world).stream()
   .filter(id->!queuedOnly || populationManager.queueReserved(id)).toList();
  long now=System.currentTimeMillis();
  var batch=PlayerBotLoginLane.batch(pending,id->{var r=residents.get(id);return r!=null && PlayerBotPopulationPolicy.serverAccount(r.account());},
   sessions.keySet(),retiringWorldBots,loginsInFlight,nextWorldAdmission,now,PlayerBotLoginLane.budget(PlayerBotConfig.POPULATION_PER_INTERVAL),
   PlayerBotConfig.WORLD_MAX_ACTIVE-world,target-global);
  for(int id:batch) {
   var r=residents.get(id);
   // A lease/admission failure must not monopolize a login slot.
   nextWorldAdmission.put(id,now+30000);loginsInFlight.add(id);
   if(!loginWork.submit(loginExecutor(),()->login(r))){loginsInFlight.remove(id);nextWorldAdmission.remove(id);break;}
  }
  }
 }
 private java.util.concurrent.ExecutorService loginExecutor() {
  var executor=loginExecutor;if(executor!=null)return executor;
  synchronized(loginPrepareLock) {
   if(loginExecutor==null) {
    int workers=PlayerBotLoginLane.workers(PlayerBotConfig.POPULATION_LOGIN_WORKERS,Runtime.getRuntime().availableProcessors(),com.aionemu.commons.configs.DatabaseConfig.DATABASE_CONNECTIONS_MAX);
    loginExecutor=PlayerBotLoginLane.executor(workers);
    log.info("World-bot login workers: {} (database pool {}, {} connections kept free for saves and web windows); up to {} logins per batch",
     workers,com.aionemu.commons.configs.DatabaseConfig.DATABASE_CONNECTIONS_MAX,PlayerBotLoginLane.POOL_RESERVE,PlayerBotLoginLane.budget(PlayerBotConfig.POPULATION_PER_INTERVAL));
   }
   return loginExecutor;
  }
 }
 private void login(PlayerBotWorldRoster.Resident r) {
  boolean[] fieldRetry={false};
  try{loadWorldResident(r,fieldRetry);}
  catch(Exception e){log.error("World bot {} could not enter; saved character retained; admission will retry in 30 seconds",r.character(),e);}
  finally {
   try{failedWorldAdmission(r,System.currentTimeMillis(),fieldRetry[0]);}
   catch(java.io.IOException e){log.error("Failed world admission {} remains registered pending a durable retry-state save",r.character(),e);}
   finally{loginsInFlight.remove(r.character());if(loginWork.running()<=1)nextWorldLoad=0;}
  }
 }
 boolean loginInFlight(int id){return loginsInFlight.contains(id);}
 List<Integer> populationLoadCandidates(boolean manualOnly,int target,int global,int world){
  return residents.values().stream().filter(r->!manualOnly || !PlayerBotPopulationPolicy.serverAccount(r.account()))
   .filter(r->!PlayerBotPopulationPolicy.serverAccount(r.account()) || automaticPopulationReady && automaticAdmissionsInitialized
    && (populationManager.queueReserved(r.character()) || !playerFocus.active() || playerFocus.contains(r.map()) || PlayerBotRoadDuty.wardenCareer(r.account(),r.character())))
   .filter(r->PlayerBotPopulationPolicy.mayEnter(PlayerBotPopulationPolicy.serverAccount(r.account()),PlayerBotConfig.POPULATION_ENABLED,target,global,world,PlayerBotConfig.WORLD_MAX_ACTIVE))
   .map(PlayerBotWorldRoster.Resident::character)
   .sorted(Comparator.comparingInt(id->populationManager.queueReserved(id)?0:1)).toList();
 }

 // RandomPlayerbotMgr::OnPlayerLoginError clears its add/currentBots state.
 // Keep native identity and the completion-based Aion retry deadline, but release
 // the failed global admission slot so another eligible reserve can take it.
 void failedWorldAdmission(PlayerBotWorldRoster.Resident r,long now)throws java.io.IOException {failedWorldAdmission(r,now,false);}
 void failedWorldAdmission(PlayerBotWorldRoster.Resident r,long now,boolean fieldRetry)throws java.io.IOException {synchronized(populationLock) {
   if(shuttingDown || !PlayerBotPopulationPolicy.serverAccount(r.account()) || sessions.containsKey(r.character()) || residents==null || !residents.containsKey(r.character()))return;
  nextWorldAdmission.put(r.character(),Math.addExact(now,30000));
  // Road admission guards retain the native resident for the next due cycle.
  // A missing beat is an active field reserve, not a population retirement.
  // Each refused retry loads the whole character, so repeated refusals back
  // off: 30 s, 60 s, 120 s, 240 s, then every 300 s.
  if(fieldRetry){int refusals=fieldHolds.merge(r.character(),1,Integer::sum);
   nextWorldAdmission.put(r.character(),Math.addExact(now,Math.min(300000L,30000L<<Math.min(refusals-1,4))));return;}
  fieldHolds.remove(r.character());
  removeResidence(r.character());nextServerPopulation=0;}
 }

 PlayerBotPersistence.Home checkpoint(PlayerBotSession session) {
  Player bot=session.bot();
  if(session.world() && bot.isSpawned() && !bot.isInInstance())return new PlayerBotPersistence.Home(bot.getWorldId(),bot.getX(),bot.getY(),bot.getZ(),bot.getHeading(),0);
  return homes.get(bot.getObjectId());
 }
 void checkpointBeforeArchive(PlayerBotSession session) throws java.sql.SQLException {
  if (!current(session)) throw new java.sql.SQLException("Companion custody changed before archival checkpoint");
  PlayerBotPersistence.save(session.bot(), checkpoint(session));
 }
 void checkpointForOwnerAction(PlayerBotSession session) throws java.sql.SQLException {
  checkpointBeforeArchive(session);
 }
 private final java.util.Set<Integer> helpCheckpointQueued=java.util.concurrent.ConcurrentHashMap.newKeySet();
 private final java.util.Set<Integer> helpCheckpointDirty=java.util.concurrent.ConcurrentHashMap.newKeySet();
 /** Coalesced near-immediate checkpoint after help-request kill/loot/completion progress so the helper sees updates right away. */
 void checkpointHelpProgress(Player requester) {
  if(shuttingDown || requester==null || !requester.isPlayerBot())return;
  int id=requester.getObjectId();
  helpCheckpointDirty.add(id);
  if(!helpCheckpointQueued.add(id))return;
  scheduleHelpCheckpoint(id,250L,0);
 }
 private void scheduleHelpCheckpoint(int id,long delayMs,int attempt) {
  ThreadPoolManager.getInstance().schedule(()->{
   if(shuttingDown){helpCheckpointQueued.remove(id);helpCheckpointDirty.remove(id);return;}
   var session=sessions.get(id);
   if(session==null || session.closing()){helpCheckpointQueued.remove(id);helpCheckpointDirty.remove(id);return;}
   if(id==focusJobId || !execution.claim(id,"help checkpoint",System.currentTimeMillis())) {
    if(attempt<10)scheduleHelpCheckpoint(id,500L,attempt+1);
    else{helpCheckpointQueued.remove(id);helpCheckpointDirty.remove(id);}
    return;
   }
   try {
    helpCheckpointDirty.remove(id);
    synchronized(session) {
     if(!shuttingDown && sessions.get(id)==session && !session.closing())PlayerBotPersistence.save(session.bot(),checkpoint(session));
    }
   }catch(Exception e){log.warn("Immediate help checkpoint deferred for {}: {}",session.bot().getName(),e.toString());}
   finally {
    execution.complete(id);
    if(helpCheckpointDirty.remove(id) && !shuttingDown && sessions.get(id)==session && !session.closing())scheduleHelpCheckpoint(id,250L,0);
    else helpCheckpointQueued.remove(id);
   }
  },delayMs);
 }
 PlayerBotSession worldSession(Player bot){var s=sessions.get(bot.getObjectId());return s!=null && s.world() && !s.closing() ? s : null;}

	private void loadWorldResident(PlayerBotWorldRoster.Resident r,boolean[] fieldRetry)throws Exception {
		if(PlayerBotPopulationPolicy.serverAccount(r.account()) && (!automaticPopulationReady || !automaticAdmissionsInitialized))return;
		boolean queueReload=populationManager.queueReserved(r.character());
		validateResidence(r);
  // A committed offline event survives queued-retirement interruption/restart.
  // The background completion releases this failed admission, retaining the ID
  // and its SQL cooldown for the normal eligible-reserve selection.
  if(PlayerBotPopulationPolicy.serverAccount(r.account())) {
   if(!populationManager.allowLogin(System.currentTimeMillis()))return;
   var event=populationSchedule.load().events().get(r.character());if(event!=null && !PlayerBotPopulationLifecycle.admissionAllowed(event.offlineUntil(),System.currentTimeMillis()))return;
  }
		if(PlayerDAO.getAccountId(r.character())!=r.account() || PlayerBotRoster.list(r.account()).stream().noneMatch(e->e.id()==r.character() && e.ready()))
			throw new IllegalArgumentException("World roster identity is not a ready dedicated bot");
		var lease=PlayerBotLease.acquire(r.character());if(lease==null)return;
		Player bot=null;PlayerBotSession session=null;boolean registered=false;
		try {
			if(World.getInstance().isInWorld(r.character()) || PlayerLeaveWorldService.isLeavingWorld(r.character()))return;
			if(PlayerBotPopulationPolicy.serverAccount(r.account())) {
    populationManager.closedId(r.character());
    PlayerBotMetadata.reloadUnpublished(r.account(),r.character());
   }
			var data=AccountService.loadPlayerAccountData(r.character());
			if(data==null || data.getDeletionDate()!=null || data.getPlayerCommonData().isOnline()
				|| data.getCharBanInfo()!=null && data.getCharBanInfo().getEnd()>=System.currentTimeMillis()/1000)throw new IllegalArgumentException("World bot is banned, deleting or online");
   boolean wardenResident=PlayerBotRoadDuty.savedWardenCareer(r.account(),r.character());
   boolean focused=!queueReload && !wardenResident && PlayerBotPopulationPolicy.serverAccount(r.account()) && PlayerBotPopulationFocus.capture(World.getInstance().getAllPlayers()).active();
   PlayerBotWorldPlacement.Location entryCamp=null;
   if(focused){
    var common=data.getPlayerCommonData();
    var selection=PlayerBotWorldPlacement.chooseDestination(common.getRace(),common.getLevel(),PlayerBotPopulationPolicy.settings().cityChance(),populationRandom);
    entryCamp=selection.location();
    if(entryCamp==null){
     log.info("World bot {} admission deferred: {}; checked {} native camps/probes; saved character remains offline",r.character(),selection.reason(),selection.checked());
     return; // Normal completion-based retry custody; avoid loading all skills/effects for a rejected camp.
    }
   }
			Account account=new Account(r.account());var pool=PlayerBotPopulationPolicy.serverAccount(r.account())?serverPopulation.load().get(r.account()):population.load().get(r.account());
			account.setName(pool==null?"world-bot-"+r.account():pool.name());if(pool!=null){account.setMembership(pool.membership());account.setCreationDate(pool.created());}account.addPlayerAccountData(data);
			account.setAccountWarehouse(new PlayerStorage(null,StorageType.ACCOUNT_WAREHOUSE));
			long began=System.currentTimeMillis();bot=PlayerService.getPlayer(r.character(),account);PlayerBotPersistence.validateLoaded(bot,began);
			com.aionemu.gameserver.services.SkillLearnService.pruneOrphanedCustomSkills(bot);
			if(bot.isInPrison())throw new IllegalArgumentException("World bot is in prison");
			bot.setPlayerBotOwner(bot.getObjectId());bot.setWorldBotController(0);bot.setCubeLimit();bot.setWarehouseLimit();
   // This factory state is not a completed quest. Restore it only for dedicated global advanced characters.
   if(PlayerBotPopulationPolicy.serverAccount(r.account()) && !bot.getPlayerClass().isStartingClass())bot.getCommonData().setDaeva(true);
   // Factory preparation and legion assignment share manager state: one login at a time.
   synchronized(loginPrepareLock) {
   if(PlayerBotPopulationPolicy.serverAccount(r.account()) && populationManager.prepareLoaded(bot)) {
     log.info("World population factory committed {} ({}) at native level {}; identity retained",bot.getName(),bot.getObjectId(),bot.getLevel());
     entryCamp=null; // The saved pre-factory level may belong to a different native camp.
   }
   queueReload=populationManager.queueReserved(r.character());
			if(PlayerBotPopulationPolicy.serverAccount(r.account())){populationManager.loaded(bot);PlayerBotGenerationOptions.seedWorldBotRank(bot);}
   }
			com.aionemu.gameserver.services.StigmaService.onPlayerLogin(bot);
			for(var learned:bot.getSkillList().getAllSkills()) {
				var template=DataManager.SKILL_DATA.getSkillTemplate(learned.getSkillId());
				if(template!=null && template.isPassive())SkillEngine.getInstance().applyEffectDirectly(template,learned.getSkillLevel(),bot,bot);
			}
			session=new PlayerBotSession(bot,bot,lease,0,false);
   // These used to perform their first SQL/legacy-file reads on the decision
   // worker (including the first self buff). Prepare them on the resident loader.
   PlayerBotGearPolicy.state(session);
   PlayerBotQuestSync.state(session);
   PlayerBotSpacing.values(bot);
   for(String section:List.of("growth","quest-practice"))PlayerBotMetadata.load(r.account(),r.character(),section,null);
   var saved=PlayerBotPersistence.Home.of(bot);
   var roadHome=PlayerBotRoadDuty.savedHome(bot);if(roadHome!=null){saved=roadHome;entryCamp=null;}
   boolean warden=PlayerBotRoadDuty.wardenCareer(bot);
   if(warden && roadHome==null) {
    // A deferred beat leaves ordinary field activity available, never a town admission.
    // Keep the native placement owner's landing, level, faction and visibility guards.
    if(PlayerBotWorldPlacement.nearHuman(saved.map(),saved.x(),saved.y(),saved.z())){fieldRetry[0]=true;return;}
    entryCamp=PlayerBotWorldPlacement.chooseGrindDestination(bot.getRace(),bot.getLevel(),populationRandom).location();
    if(entryCamp==null || !PlayerBotWardenBeats.field(entryCamp.map(),entryCamp.x(),entryCamp.y(),entryCamp.z())){fieldRetry[0]=true;return;}
    saved=new PlayerBotPersistence.Home(entryCamp.map(),entryCamp.x(),entryCamp.y(),entryCamp.z(),saved.heading(),0);
   }
   var map=DataManager.WORLD_MAPS_DATA.getTemplate(saved.map());
   if(map==null || map.isInstance())saved=r.home();
   boolean repairedLanding=false;
   boolean safeLanding=com.aionemu.gameserver.world.geo.GeoService.getInstance().isPlayerBotLanding(saved.map(),1,saved.x(),saved.y(),saved.z());
   if(warden && !safeLanding){fieldRetry[0]=true;return;}
   // Reused global identities use the same zone preference as new characters,
   // before visibility. Manual residents and owned companions retain their homes.
   boolean concentrate=!queueReload && !warden && roadHome==null && PlayerBotPopulationPolicy.serverAccount(r.account()) && (PlayerBotConfig.POPULATION_CONCENTRATE || focused);
   boolean guardedLanding=!warden && roadHome==null && PlayerBotPopulationPolicy.serverAccount(r.account()) && (PlayerBotWorldPlacement.nearHuman(saved.map(),saved.x(),saved.y(),saved.z())
     || !PlayerBotWorldPlacement.mapEligible(DataManager.WORLD_MAPS_DATA.getTemplate(saved.map()),bot.getRace(),PlayerBotConfig.POPULATION_MAPS)
     || !queueReload && !PlayerBotWorldPlacement.focusCompatibleOnMap(bot.getRace(),bot.getLevel(),saved.map()));
   if(!safeLanding || concentrate || guardedLanding) {
    var campSelection=entryCamp!=null?new PlayerBotWorldPlacement.Selection(entryCamp,"",0,false):queueReload
     ?PlayerBotWorldPlacement.chooseReserveDestination(bot.getRace(),bot.getLevel(),100,populationRandom)
     :PlayerBotWorldPlacement.chooseDestination(bot.getRace(),bot.getLevel(),PlayerBotPopulationPolicy.settings().cityChance(),populationRandom);
    var camp=campSelection.location();
    if(camp==null && (focused || guardedLanding || !campSelection.exhausted())){log.info("World bot {} admission deferred: {}; saved character remains offline",r.character(),campSelection.exhausted()?"no currently safe faction camp":campSelection.reason());return;}
    if(camp==null && !safeLanding)throw new IllegalStateException("Saved world position has no safe walking exit and no validated replacement camp exists; character retained");
    if(camp!=null) {
     if(PlayerBotPopulationPolicy.serverAccount(r.account()))entryCamp=camp;
     saved=new PlayerBotPersistence.Home(camp.map(),camp.x(),camp.y(),camp.z(),saved.heading(),0);repairedLanding=true;
     if(!safeLanding)log.info("World bot {} saved position needs repair; entering validated level {} camp on map {}",bot.getName(),bot.getLevel(),camp.map());
    }
   }
   if(entryCamp!=null && !PlayerBotWorldPlacement.current(entryCamp)){fieldRetry[0]=warden;return;}
   if(warden && (!PlayerBotWardenBeats.field(saved.map(),saved.x(),saved.y(),saved.z())
    || PlayerBotWorldPlacement.nearHuman(saved.map(),saved.x(),saved.y(),saved.z()))){fieldRetry[0]=true;return;}
   boolean global=PlayerBotPopulationPolicy.serverAccount(r.account());
   var latestFocus=PlayerBotPopulationFocus.capture(World.getInstance().getAllPlayers());
   int target=global?PlayerBotPopulationPolicy.target(PlayerBotConfig.POPULATION_ENABLED?populationSchedule.load().target():0,
    PlayerBotConfig.WORLD_MAX_ACTIVE,(int)residents.values().stream().filter(resident->!PlayerBotPopulationPolicy.serverAccount(resident.account())).count())
    :pool!=null?pool.desired():(int)residents.values().stream().filter(resident->resident.account()==r.account()).count();
   if(global && !queueReload)target=latestFocus.target(target);
   boolean reservedSpawn=false;
   synchronized(this) {
    if(!queueReload && !warden && global && latestFocus.active() && !latestFocus.contains(saved.map()))return;
    int activeWorld=(int)sessions.values().stream().filter(PlayerBotSession::world).count()+pendingWorldSpawns.get();
    int activeGlobal=(int)sessions.values().stream().filter(s->s.world() && PlayerBotPopulationPolicy.serverAccount(s.bot().getAccount().getId())).count()+pendingGlobalSpawns.get();
    if(shuttingDown || !PlayerBotConfig.ENABLED || !PlayerBotConfig.WORLD_ENABLED || !residents.containsKey(r.character()) || retiringWorldBots.contains(r.character())
     || activeWorld>=PlayerBotConfig.WORLD_MAX_ACTIVE || sessions.containsKey(r.character()) || spawningWorldBots.contains(r.character()))return;
    // Recheck after slow native loading, under the same lock as publication/manual admission.
    // Target/config/manual capacity can have changed while this character was being loaded.
    if(global && (!automaticPopulationReady || !automaticAdmissionsInitialized) || !PlayerBotPopulationPolicy.mayEnter(global,PlayerBotConfig.POPULATION_ENABLED,target,activeGlobal,activeWorld,PlayerBotConfig.WORLD_MAX_ACTIVE))return;
    spawningWorldBots.add(r.character());
    pendingWorldSpawns.incrementAndGet();
    if(global)pendingGlobalSpawns.incrementAndGet();
    reservedSpawn=true;
   }
   try {
    com.aionemu.gameserver.services.AetherfallBoonService.onBotEnterWorld(bot, true);
    PlayerBotHiring.loaded(bot);
    PlayerBotPass.loaded(bot);
    if(!World.getInstance().setPosition(bot,saved.map(),1,saved.x(),saved.y(),saved.z(),saved.heading()))throw new IllegalStateException("Invalid residence position");
    World.getInstance().storeObject(bot);World.getInstance().spawn(bot);bot.getController().updateZone();bot.getLifeStats().updateCurrentStats();
    synchronized(this) {
     synchronized(session) {
      if(shuttingDown || !PlayerBotConfig.ENABLED || !PlayerBotConfig.WORLD_ENABLED || !residents.containsKey(r.character()) || retiringWorldBots.contains(r.character()) || sessions.containsKey(r.character()))return;
      publishSession(session);homes.put(bot.getObjectId(),global?saved:repairedLanding?saved:r.home());registered=true;
      if(global){loadedWorldCharacters++;loginRate.record(System.currentTimeMillis());}
      nextWorldAdmission.remove(bot.getObjectId());
      nativeLoginCompleted();
     }
    }
    synchronized(session) {
     if(sessions.get(bot.getObjectId())==session && !session.closing()) {
      com.aionemu.gameserver.questEngine.QuestEngine.getInstance().onLevelChanged(bot);
      com.aionemu.gameserver.questEngine.QuestEngine.getInstance().onEnterWorld(bot);
      if(bot.isSpawned()) {
       long spawned=sessions.values().stream().filter(s->s.world() && s.bot().isSpawned() && !s.closing())
        .filter(s->global?PlayerBotPopulationPolicy.serverAccount(s.bot().getAccount().getId()):s.bot().getAccount().getId()==r.account()).count();
       log.info("[{}/{}] World bot spawned: {} ({}) {} level {} map {} instance {} at {}, {}, {}",spawned,target,bot.getName(),bot.getObjectId(),bot.getRace(),bot.getLevel(),bot.getWorldId(),bot.getInstanceId(),bot.getX(),bot.getY(),bot.getZ());
      }
     }
    }
   } finally {
    if(reservedSpawn) {
     spawningWorldBots.remove(r.character());
     pendingWorldSpawns.decrementAndGet();
     if(global)pendingGlobalSpawns.decrementAndGet();
    }
   }
			// Native roster/cache notifications may load legion data; keep them outside the shared monitor.
			synchronized(session) {
				if(sessions.get(bot.getObjectId())==session && !session.closing() && bot.isSpawned())PlayerBotLegionPresence.entered(bot);
			}
		}finally {
			if(!registered) {
				if(session!=null)session.markClosing();
				if(bot!=null){com.aionemu.gameserver.services.AetherfallBoonService.onLogout(bot);PlayerBotCollectionRenown.close(bot);com.aionemu.gameserver.services.SeasonPassService.releaseCompanion(bot);if(bot.isSpawned())World.getInstance().despawn(bot);World.getInstance().removeObject(bot);bot.getEffectController().removeAllEffects(true);bot.getLifeStats().cancelAllTasks();
     if(PlayerBotPopulationManager.global(bot))try{PlayerBotPersistence.discardUnpublishedFactory(bot);}catch(Exception e){log.error("Unpublished population item IDs retained until safe recovery for {}",r.character(),e);}
    }
				populationManager.closedId(r.character());
				lease.close();
			}
		}
	}
	private void changeWorldController(PlayerBotSession previous,Player controller) {
		var bot=previous.bot();
		synchronized(previous) {
			previous.markClosing();bot.setTarget(null);
			bot.setWorldBotController(controller==bot?0:controller.getObjectId());
			var next=new PlayerBotSession(controller,bot,previous.lease(),controller==bot?0:companions(controller).size(),false);
			publishSession(next);
		}
		PlayerBotFindGroup.controlled(bot,controller);
	}
	private void releaseWorldControl(PlayerBotSession previous) {
		var bot=previous.bot();
		synchronized(previous) {
			PlayerBotHiring.released(bot, "CONTROL_ENDED");
			// Field help: the human left, the bots stay together and keep at the objective (rejoinable via Find Group).
			boolean keep=PlayerBotFindGroup.keepsParty(bot);
			if(!keep)PlayerBotTeams.remove(bot);
			if(previous.owner()!=bot)PlayerBotHelpObjectives.left(previous.owner(),bot);
			previous.markClosing();bot.setTarget(null);bot.setWorldBotController(0);
			com.aionemu.gameserver.services.AutoGroupService.getInstance().cancelCompanionEntry(previous.owner(),bot);
			var next=new PlayerBotSession(bot,bot,previous.lease(),0,false);
			synchronized(next) {
				// Never leave a controller-less resident stranded in a private instance.
				if(bot.isInInstance() || !bot.isSpawned()) {
					var r=residents.get(bot.getObjectId());
					if(r!=null) {
						validateResidence(r);
						com.aionemu.gameserver.services.teleport.TeleportService.teleportTo(bot,r.map(),1,r.x(),r.y(),r.z(),r.heading());
					}
				}
				// Publish and bind road duty only after the native return has placed the resident.
				publishSession(next);
			}
			PlayerBotFindGroup.controlled(bot,bot);
		}
	}
	/** GuildAcceptAction: answer the native legion request without changing party control. */
 public synchronized boolean socialAvailable(Player bot) {
  var session=sessions.get(bot.getObjectId());
  return !shuttingDown && session!=null && session.bot()==bot && !session.closing() && bot.isSpawned() && !bot.isDead()
   && !retiringWorldBots.contains(bot.getObjectId()) && (!session.world() || PlayerBotConfig.WORLD_ENABLED);
 }
 public boolean respondLegionInvitation(Player inviter,Player bot,com.aionemu.gameserver.model.team.legion.Legion legion) {
  if(!bot.isPlayerBot())return false;
  PlayerBotSession session;boolean enabled,worldEnabled,available;
  synchronized(this) {
   session=sessions.get(bot.getObjectId());enabled=PlayerBotConfig.ENABLED;worldEnabled=PlayerBotConfig.WORLD_ENABLED;
   available=!shuttingDown && !retiringWorldBots.contains(bot.getObjectId());
  }
  // Native membership persistence must not hold the population manager's monitor.
  return PlayerBotLegionInvitation.respond(session,inviter,bot,legion,enabled,worldEnabled,available);
 }
	/** Complete the actual native invitation, then attach control only after membership is confirmed. */
 public synchronized boolean inviteWorldBot(Player inviter,Player bot,com.aionemu.gameserver.model.team.group.events.PlayerGroupInvite invitation) {
  return inviteWorldBot(inviter,bot,invitation,false);
 }
 /** Adopt a listed world bot only after the human accepted its native party invitation. */
 public synchronized boolean controlFindGroupBot(Player player,Player bot) {
  if (!PlayerBotHiring.paidControl(player,bot) && !PlayerBotFindGroup.freeHelpControl(player,bot)) return false;
  var current=sessions.get(bot.getObjectId());
  // The decision worker may observe native membership before the invitation
  // callback reaches this handoff. An already completed handoff is success.
  if(current!=null && this.current(current) && !player.isPlayerBot() && current.owner()==player && PlayerBotTeams.same(player,bot))return true;
  if(!PlayerBotFindGroup.recruiting(bot) || current==null || !current.autonomous() || !PlayerBotTeams.same(player,bot)
   || shuttingDown || retiringWorldBots.contains(bot.getObjectId()) || player.isPlayerBot() || !player.isOnline() || player.isDead()
   || player.getRace()!=bot.getRace() || companions(player).size()>=Math.min(5,PlayerBotRaidPolicy.limit()))return false;
  synchronized(current) {
   if(!this.current(current) || !current.autonomous() || !PlayerBotTeams.same(player,bot))return false;
   changeWorldController(current,player);
  }
  return true;
 }
 /** A bot already in an adopted Find Group party follows the same human. */
 public synchronized boolean adoptFindGroupMember(Player player,Player bot) {
  if (!PlayerBotHiring.paidControl(player,bot) && !PlayerBotFindGroup.freeHelpControl(player,bot)) return false;
  var current=sessions.get(bot.getObjectId());
  if(current!=null && this.current(current) && current.owner()==player && PlayerBotTeams.same(player,bot))return true;
  if(current==null || !this.current(current) || !current.autonomous() || !PlayerBotTeams.same(player,bot)
   || shuttingDown || retiringWorldBots.contains(bot.getObjectId()) || player.isPlayerBot() || !player.isOnline() || player.isDead()
   || player.getRace()!=bot.getRace() || companions(player).size()>=Math.min(5,PlayerBotRaidPolicy.limit()))return false;
  synchronized(current) {
   if(!this.current(current) || !current.autonomous() || !PlayerBotTeams.same(player,bot))return false;
   changeWorldController(current,player);
  }
  return true;
 }
 /** Admit a free actor to an autonomous or adopted Find Group party through native invitation rules. */
 synchronized boolean joinFindGroupBots(Player leader,Player member) {
  var a=currentActor(leader);var b=currentActor(member);
  var controller=PlayerBotFindGroup.recruitmentController(leader);
  if(a==null || b==null || !(a.autonomous() || a.owner()==controller) || !b.autonomous() || retiringWorldBots.contains(leader.getObjectId())
   || retiringWorldBots.contains(member.getObjectId()) || !PlayerBotFindGroup.canJoin(leader,member))return false;
  long now=System.currentTimeMillis();int first=Math.min(leader.getObjectId(),member.getObjectId()),second=Math.max(leader.getObjectId(),member.getObjectId());
  if(first==focusJobId || second==focusJobId || !execution.claim(first,"Find Group invitation",now))return false;
  try {
   if(!execution.claim(second,"Find Group invitation",now))return false;
   try {synchronized(a){synchronized(b){
    if(!current(a) || !current(b) || !PlayerBotFindGroup.canJoin(leader,member))return false;
    if(PlayerBotFindGroup.recruitmentController(leader)!=controller || !(a.autonomous() || a.owner()==controller))return false;
    if(controller!=null && (!controller.isOnline() || controller.isDead() || controller.getRace()!=member.getRace()
     || companions(controller).size()>=Math.min(5,PlayerBotRaidPolicy.limit()) || !PlayerBotFindGroup.canAdoptForPost(controller,leader)))return false;
    var inviter=leader.getPlayerGroup()==null?leader:leader.getPlayerGroup().getLeaderObject();
    new com.aionemu.gameserver.model.team.group.events.PlayerGroupInvite(inviter).acceptRequest(inviter,member);
    if(!PlayerBotTeams.same(leader,member))return false;
    if(controller!=null && !adoptFindGroupMember(controller,member)) {
     PlayerBotFindGroup.joinFailed(member);
     PlayerGroupService.removePlayer(member);
     return false;
    }
    return true;
   }}}finally{execution.complete(second);}
  }finally{execution.complete(first);}
 }
 boolean leaveFindGroup(Player bot) {
  if(bot.getController().isInCombat() || bot.isCasting() || bot.isLooting() || bot.isTrading())return false;
  var actor=currentActor(bot);if(actor==null || !actor.autonomous() || !claimTransfer(actor))return false;
  try{synchronized(actor){if(!current(actor) || !actor.autonomous())return false;PlayerBotTeams.remove(bot);return true;}}
  finally{completeTransfer(actor);}
 }
 public synchronized boolean inviteWorldBot(Player inviter,Player bot,com.aionemu.gameserver.model.team.alliance.events.PlayerAllianceInvite invitation) {
  return inviteWorldBot(inviter,bot,invitation,true);
 }
 private boolean inviteWorldBot(Player inviter,Player bot,com.aionemu.gameserver.model.gameobjects.player.RequestResponseHandler<Player> invitation,boolean alliance) {
   if(PlayerBotRoadDuty.onDuty(bot)){PlayerBotRoadDuty.invited(inviter,bot);return true;}
  if(!bot.isWorldBot())return false;
   if(!PlayerBotHiring.confirmedAdmission(inviter,bot) && PlayerBotFindGroup.requestInvitation(inviter,bot))return true;
  if (!PlayerBotHiring.confirmedAdmission(inviter,bot) && !PlayerBotHiring.paidControl(inviter,bot)
   && !PlayerBotFindGroup.freeHelpControl(inviter,bot)) {
   PlayerBotHiring.offer(inviter,bot);
   return true;
  }
  var current=sessions.get(bot.getObjectId());var team=inviter.getCurrentTeam();
  synchronized(current==null?bot:current) {
  boolean ownTeam=current!=null && current.owner()==inviter && PlayerBotTeams.same(inviter,bot);
  if(current==null || sessions.get(bot.getObjectId())!=current || current.closing() || !current.autonomous() && !ownTeam || retiringWorldBots.contains(bot.getObjectId()) || shuttingDown
   || !PlayerBotConfig.ENABLED || !PlayerBotConfig.WORLD_ENABLED || inviter.isPlayerBot() || !inviter.isOnline() || !inviter.isSpawned()
   || bot.isDead() || !bot.isSpawned() || bot.isTrading() || bot.getFlightPath()!=null || bot.isInTeam() && !ownTeam
   || inviter.getRace()!=bot.getRace()
   || !ownTeam && companions(inviter).size()>=(alliance?PlayerBotRaidPolicy.limit():Math.min(5,PlayerBotRaidPolicy.limit()))
   || team!=null && (!PlayerBotTeams.allowed(team) || !team.isLeader(inviter) && !(alliance && inviter.isInAlliance() && inviter.getPlayerAlliance().isSomeCaptain(inviter)))
   || !alliance && inviter.isInAlliance()) {
   PacketSendUtility.sendMessage(inviter,"Invite an available living bot of your faction; lead the party/alliance and keep a free companion slot.");return true;
  }
  invitation.acceptRequest(inviter,bot);
  if(PlayerBotTeams.same(inviter,bot)) {
   changeWorldController(current,inviter);
   PacketSendUtility.sendMessage(inviter,bot.getName()+" joined your "+(alliance?"alliance":"party")+". Normal .bot orders work; its character remains an independent world bot.");
    PlayerBotFindGroup.arrived(inviter,bot);
   } else PacketSendUtility.sendMessage(inviter,"The helper could not join your current party/alliance. No new payment was charged.");
  return true;}
 }
 /** Payment owner already holds the actor claim and session. Do not take the service monitor here. */
 public boolean admitHiredWorldBot(Player owner, Player bot) {
  var actor = currentActor(bot);
  if (!PlayerBotHiring.confirmedAdmission(owner,bot) || actor == null || !actor.world() || !actor.autonomous()
   || shuttingDown || retiringWorldBots.contains(bot.getObjectId()) || !owner.isOnline() || owner.isDead()
   || !owner.isSpawned() || owner.getRace()!=bot.getRace() || bot.isDead() || bot.isInTeam()
   || companions(owner).size() >= (owner.isInAlliance()?PlayerBotRaidPolicy.limit():Math.min(5,PlayerBotRaidPolicy.limit()))) return false;
  PlayerBotFindGroup.validateHire(owner,bot);
  var team = owner.getCurrentTeam();boolean[] joined={false};
  Runnable admission=()->{
   // Native events and this decision share the team lock, including the final free-slot check.
   if(owner.getCurrentTeam()!=team || !current(actor) || !actor.autonomous() || bot.isInTeam()
    || team!=null && (!PlayerBotTeams.allowed(team) || team.size()>=team.getMaxMemberCount() || !team.isLeader(owner)
      && !(owner.isInAlliance() && owner.getPlayerAlliance().isSomeCaptain(owner))))return;
   if (owner.isInAlliance()) new com.aionemu.gameserver.model.team.alliance.events.PlayerAllianceInvite(owner).acceptRequest(owner,bot);
   else new com.aionemu.gameserver.model.team.group.events.PlayerGroupInvite(owner).acceptRequest(owner,bot);
   joined[0]=PlayerBotTeams.same(owner,bot);
  };
  synchronized(owner){if(team==null)admission.run();else team.executeLocked(admission);}
  if(!joined[0])return false;
  changeWorldController(actor,owner);
  var current = currentActor(bot);
  return current != null && current.owner()==owner && PlayerBotTeams.same(owner,bot);
 }
 public void rollbackHiredWorldBot(Player owner, Player bot) {
  if (!PlayerBotHiring.confirmedAdmission(owner,bot)) throw new IllegalStateException("Hire rollback lost its payment owner");
  var actor = currentActor(bot);
  if (actor != null && actor.world() && actor.owner()==owner) releaseWorldControl(actor);
  else if (PlayerBotTeams.same(owner,bot)) PlayerBotTeams.remove(bot);
 }
	private Player worldController(PlayerBotSession s,Player excluded) {
		var group=s.bot().getCurrentTeam();
		if(group==null || !PlayerBotTeams.allowed(group) && !(com.aionemu.gameserver.services.AutoGroupService.getInstance().isInAutoInstance(s.bot())
			&& PlayerBotTeams.same(s.owner(),s.bot())))return null;
		var leader=group.getLeader().getObject();
		if(leader!=excluded && !leader.isPlayerBot() && leader.isOnline()
   && (PlayerBotHiring.paidControl(leader,s.bot()) || PlayerBotFindGroup.freeHelpControl(leader,s.bot())))return leader;
		return group.getMembers().stream().filter(p->p!=excluded && !p.isPlayerBot() && p.isOnline()
   && (PlayerBotHiring.paidControl(p,s.bot()) || PlayerBotFindGroup.freeHelpControl(p,s.bot()))).findFirst().orElse(null);
	}
	public void controllerLogout(Player owner) {
		PlayerBotSieges.playerLogout(owner.getObjectId());
		for(var s:companions(owner)) {
			if(!s.world()){dismiss(s);continue;}
			synchronized(this){if(sessions.get(s.bot().getObjectId())==s){PlayerBotHiring.released(s.bot(),"DISCONNECTED");if(PlayerBotHiring.shouldRelease(s,System.currentTimeMillis()))releaseWorldControl(s);}}
		}
	}


	public static PlayerBotService getInstance() { return INSTANCE; }
	private PlayerBotService() {}

	public List<PlayerBotSession> companions(Player owner) {
		return sessions.values().stream().filter(s -> s.owner() == owner && !s.autonomous()).toList();
	}

	public PlayerBotSession find(Player owner, String name) {
		return companions(owner).stream().filter(s -> s.bot().getName().equalsIgnoreCase(name)).findFirst()
			.orElseThrow(() -> new IllegalArgumentException("That character is not your active companion."));
	}

	/** Called by the native quest-share packet. Only the bot's recruiting owner can make it accept. */
	public boolean acceptSharedQuest(Player owner, Player bot, int questId) {
		PlayerBotSession session = sessions.get(bot.getObjectId());
		var template = DataManager.QUEST_DATA.getQuestById(questId);
		var ownerState = owner.getQuestStateList().getQuestState(questId);
		if (session == null || session.closing() || session.owner() != owner || bot.isDead()
			|| template == null || template.isCannotShare() || ownerState == null
			|| ownerState.getStatus() == com.aionemu.gameserver.questEngine.model.QuestStatus.COMPLETE
			|| !PlayerBotTeams.same(owner,bot) || bot.getWorldId() != owner.getWorldId() || bot.getInstanceId() != owner.getInstanceId()
			|| !com.aionemu.gameserver.utils.PositionUtil.isInRange(owner, bot, GroupConfig.GROUP_MAX_DISTANCE)) return false;
		synchronized (session) {
			if(sessions.get(bot.getObjectId())!=session || session.closing())return false;
			PlayerBotQuestSync.state(session);
			boolean accepted = com.aionemu.gameserver.services.QuestService.startQuest(new com.aionemu.gameserver.questEngine.model.QuestEnv(null, bot, questId));
			if (accepted) PlayerBotQuestSync.accepted(owner, bot, questId, false);
			return accepted;
		}
	}

	public synchronized void recruit(Player owner, String name) {
		ensureOwner(owner);
		PlayerAccountData ownData = owner.getAccount().getPlayerAccDataList().stream()
			.filter(p -> p.getPlayerCommonData().getName().equalsIgnoreCase(name)).findFirst()
			.orElse(null);
		if (ownData == null) {
			var dedicated = PlayerBotRoster.findReady(owner.getAccount().getId(),name);
			if(dedicated==null)throw new IllegalArgumentException("Recruit an offline character or generated companion belonging to your own account.");
			ownData = AccountService.loadPlayerAccountData(dedicated.id());
		}
		int id = ownData.getPlayerCommonData().getPlayerObjId();
		boolean generated = PlayerBotRoster.contains(id);
		if (generated) PlayerBotRecycling.requireRecruitable(owner.getAccount().getId(), id);
		try { loadWorldRoster(); if(residents.containsKey(id))throw new IllegalArgumentException("This is a world bot. Invite it normally, or withdraw it with .bot worldoff <name> first."); }
		catch(java.io.IOException e){throw new IllegalStateException("Cannot verify world roster",e);}
		if (id == owner.getObjectId()) throw new IllegalArgumentException("You cannot recruit your current character.");
		PlayerBotLease lease = PlayerBotLease.acquire(id);
		if (lease == null) throw new IllegalArgumentException("Character is logging in, saving, or already recruited.");
		Player bot = null;
		PlayerBotSession session = null;
		boolean registered = false;
		try {
			if (World.getInstance().isInWorld(id) || PlayerLeaveWorldService.isLeavingWorld(id))
				throw new IllegalArgumentException("Wait for that character to finish logging out.");
			PlayerAccountData data = AccountService.loadPlayerAccountData(id);
			PlayerCommonData common = data.getPlayerCommonData();
			boolean banned = data.getCharBanInfo() != null && data.getCharBanInfo().getEnd() >= System.currentTimeMillis() / 1000;
			boolean owned = PlayerDAO.getAccountId(id) == owner.getAccount().getId();
			int levelDiff = generated || common.getLevel() < owner.getLevel()
				&& PlayerBotOwnedProgression.recruitmentMatches(owner.getAccount().getId(), id) ? 0 : common.getLevel() - owner.getLevel();
			if (!PlayerBotRules.canRecruit(owned, common.getRace() == owner.getRace(),
				common.isOnline(), banned, data.getDeletionDate() != null, false, levelDiff, PlayerBotConfig.LEVEL_DIFFERENCE))
				throw new IllegalArgumentException(PlayerBotRules.recruitDenialReason(common.getName(), owned, common.getRace(),
					owner.getRace(), common.isOnline(), banned, data.getDeletionDate() != null, false, common.getLevel(),
					owner.getLevel(), levelDiff, PlayerBotConfig.LEVEL_DIFFERENCE));
			// Isolated account view avoids changing the human's live warehouse owner, visible equipment or passports.
			Account account = new Account(owner.getAccount().getId());
			account.setName(owner.getAccount().getName());
			account.setMembership(owner.getAccount().getMembership());
			account.setCreationDate(owner.getAccount().getCreationDate());
			account.addPlayerAccountData(data);
			account.setAccountWarehouse(new PlayerStorage(null, StorageType.ACCOUNT_WAREHOUSE));
			long loadStarted = System.currentTimeMillis();
			bot = PlayerService.getPlayer(id, account);
			try { PlayerBotPersistence.validateLoaded(bot, loadStarted); }
			catch (java.sql.SQLException e) { throw new IllegalArgumentException("Companion data could not be loaded completely. Check server logs before recruiting it.", e); }
			com.aionemu.gameserver.services.SkillLearnService.pruneOrphanedCustomSkills(bot);
			if (generated && !bot.getPlayerClass().isStartingClass()) bot.getCommonData().setDaeva(true);
			if (bot.isInPrison()) throw new IllegalArgumentException("Leave prison before recruiting this character.");
			PlayerBotPersistence.Home home = PlayerBotPersistence.Home.of(bot);
			bot.setPlayerBotOwner(owner.getObjectId());
			bot.setCubeLimit(); bot.setWarehouseLimit();
			if(generated)try{PlayerBotGrowth.profile(bot);}catch(java.io.IOException e){throw new IllegalStateException("Cannot load companion growth",e);}
			session = new PlayerBotSession(owner, bot, lease, companions(owner).size(), generated);
			if (session.generated() && !session.recruit()) PlayerBotCompanionLooks.recruited(owner, bot);
			// Register Temporary Bot management before native Stigma reconstruction.
			// Owned alts return immediately from this path and retain normal login rules.
			PlayerBotTemporary.tick(session,Boolean.TRUE.equals(session.snapshot().get("gear")));
			// Stigma skills are temporary and are reconstructed by normal login, not player_skills.
			com.aionemu.gameserver.services.StigmaService.onPlayerLogin(bot);
			for (var skillEntry : bot.getSkillList().getAllSkills()) {
				var template = DataManager.SKILL_DATA.getSkillTemplate(skillEntry.getSkillId());
				if (template != null && template.isPassive())
					SkillEngine.getInstance().applyEffectDirectly(template, skillEntry.getSkillLevel(), bot, bot);
			}
			var arrival=PlayerBotFormation.arrival(owner,bot);
			com.aionemu.gameserver.services.AetherfallBoonService.onBotEnterWorld(bot, generated);
			if (generated) PlayerBotPass.loaded(bot);
			if(!World.getInstance().setPosition(bot, owner.getWorldId(), owner.getInstanceId(), arrival.x(), arrival.y(), arrival.z(), owner.getHeading()))
				throw new IllegalStateException("Companion could not enter your current map instance.");
			World.getInstance().storeObject(bot);
			World.getInstance().spawn(bot);
			bot.getController().updateZone();
			bot.getLifeStats().updateCurrentStats();
			PlayerBotRaidPolicy.join(owner, bot);
			// A persisted corpse has no human login screen to choose resurrection.
			if (bot.isDead() && !PlayerBotBattlegroundPlay.aboardAny(bot) && PlayerBotRecovery.ready(session))
				PlayerBotRecovery.revive(session);
			if (owner.isInInstance()) InstanceService.onEnterInstance(bot);
			publishSession(session); homes.put(id, home); registered = true;
			PlayerBotLegionPresence.entered(bot);
			startTasks();
			PacketSendUtility.sendMessage(owner, "Companion recruited: " + bot.getName()
				+ (bot.isDead() ? ". This character needs resurrection before it can act." : ". Use .bot help for orders."));
		} finally {
			if (!registered) {
				if(session!=null)PlayerBotQuestSync.close(session);
				if (bot != null) {
					PlayerBotRoadDuty.close(bot);
					com.aionemu.gameserver.services.AetherfallBoonService.onLogout(bot);
					PlayerBotCollectionRenown.close(bot);
					com.aionemu.gameserver.services.SeasonPassService.releaseCompanion(bot);
					PlayerBotTeams.remove(bot);
					World.getInstance().removeObject(bot);
					bot.getEffectController().removeAllEffects(true);
					bot.getLifeStats().cancelAllTasks();
				}
				lease.close();
			}
		}
	}

	private void ensureOwner(Player owner) {
		if (!PlayerBotConfig.ENABLED || shuttingDown) throw new IllegalArgumentException("Player companions are disabled.");
		if (!owner.isOnline() || !owner.isSpawned()) throw new IllegalArgumentException("Wait until your character is in the world.");
		if (owner.getController().isInCombat()) throw new IllegalArgumentException("You cannot recruit companions while in combat. Wait until combat ends.");
		PlayerBotRaidPolicy.room(owner, companions(owner).size(), companionCount());
	}

	/** Creating a saved roster entry does not require a free active party slot. */
	private void ensureCreation(Player owner) {
		if (!PlayerBotConfig.ENABLED || shuttingDown) throw new IllegalArgumentException("Player companions are disabled.");
		if (!owner.isOnline() || !owner.isSpawned()) throw new IllegalArgumentException("Wait until your character is in the world.");
		if (owner.getController().isInCombat()) throw new IllegalArgumentException("You cannot create companions while in combat. Wait until combat ends.");
	}

	/** Generated recruits are normal, persistent starting characters, not temporary NPCs or privileged max-level characters. */
	public synchronized void create(Player owner, String name, PlayerClass playerClass) {
		create(owner,name,playerClass,"level1");
	}

	public synchronized void create(Player owner, String name, PlayerClass playerClass, String journey) {
		ensureOwner(owner);
		boolean skip = journey.equals("skip");
		if (!skip && !journey.equals("level1")) throw new IllegalArgumentException("Choose a starting journey.");
		if (skip && (!Boolean.TRUE.equals(com.aionemu.gameserver.services.PoetaJourneyService.creationOptions(owner.getRace()).get("enabled")) || playerClass.isStartingClass()))
			throw new IllegalArgumentException("Enable Choose Your Journey and choose an advanced class to bypass the starting region.");
		if (!skip && !playerClass.isStartingClass()) throw new IllegalArgumentException("Choose a starting class: warrior, scout, mage, priest, engineer, artist.");
		if (!NameRestrictionService.isValidName(name) || NameRestrictionService.isForbidden(name) || PlayerService.isNameUsedOrReserved(null, name))
			throw new IllegalArgumentException("Choose an available valid character name.");
		int maxCharacters = owner.getAccount().getMembership() >= MembershipConfig.CHARACTER_ADDITIONAL_ENABLE
			? MembershipConfig.CHARACTER_ADDITIONAL_COUNT : GSConfig.CHARACTER_LIMIT_COUNT;
		if (PlayerDAO.getCharacterCountOnAccount(owner.getAccount().getId()) >= maxCharacters)
			throw new IllegalArgumentException("Your account has no free character slot.");
		int id = IDFactory.getInstance().nextId();
		PlayerCommonData common = new PlayerCommonData(id);
		common.setName(name); common.setRace(owner.getRace()); common.setGender(owner.getGender());
		common.setPlayerClass(skip ? playerClass.getStartingClass() : playerClass); common.setLevel(1);
		// The native client already knows this appearance's race/gender combination.
		var data = new PlayerAccountData(common, PlayerBotCompanionLooks.create(owner,common.getGender(),id));
		Player generated = null;
		try (PlayerBotLease lease = PlayerBotLease.acquire(id)) {
			if (lease == null) throw new IllegalStateException("New character ID is already reserved");
			Account isolated = new Account(owner.getAccount().getId());
			isolated.setName(owner.getAccount().getName()); isolated.setMembership(owner.getAccount().getMembership());
			isolated.setCreationDate(owner.getAccount().getCreationDate()); isolated.addPlayerAccountData(data);
			isolated.setAccountWarehouse(new PlayerStorage(null, StorageType.ACCOUNT_WAREHOUSE));
			generated = PlayerService.newPlayer(data, isolated);
			generated.setPlayerBotOwner(owner.getObjectId());
			PlayerBotGenerationOptions.initialize(generated);
			if (!PlayerService.storeNewPlayer(generated, isolated.getName(), isolated.getId()))
				throw new java.sql.SQLException("Generated character save failed");
			PlayerBotPersistence.save(generated, PlayerBotPersistence.Home.of(generated));
			com.aionemu.gameserver.services.PoetaJourneyService.chooseForNewCharacter(generated,journey,playerClass);
			if (skip) {
				generated.getEffectController().removeAllEffects(true);
				generated.getLifeStats().cancelAllTasks();
				data = AccountService.loadPlayerAccountData(id);
				isolated.addPlayerAccountData(data);
				generated = PlayerService.getPlayer(id,isolated);
				generated.setPlayerBotOwner(owner.getObjectId());
				generated.getCommonData().setDaeva(true);
				com.aionemu.gameserver.services.SkillLearnService.learnNewSkills(generated,1,10);
				generated.getLifeStats().synchronizeWithMaxStats();
				PlayerBotPersistence.save(generated,PlayerBotPersistence.Home.of(generated));
			}
			data.setCreationDate(new Timestamp(System.currentTimeMillis()));
			PlayerService.storeCreationTime(id, data.getCreationDate());
			data.setVisibleItems(generated.getEquipment().getEquippedForAppearance());
		} catch (Exception e) {
			log.error("Normal companion character creation failed for {} (id {})", name, id, e);
			throw new IllegalArgumentException("Character creation failed; check server logs for id " + id + " before retrying.", e);
		} finally {
			if (generated != null) { if (generated.getEffectController() != null) generated.getEffectController().removeAllEffects(true); generated.getLifeStats().cancelAllTasks(); }
		}
		owner.getAccount().addPlayerAccountData(data);
		int createdLevel = data.getPlayerCommonData().getLevel();
		PacketSendUtility.sendMessage(owner, "Created " + name + " as a level-" + createdLevel + " " + playerClass + " in your character roster. It uses a character slot and normal progression."
			+ (skip ? " Choose Your Journey rewards are in its mailbox; the capital ceremony still grants its rewards at turn-in." : ""));
		if (Math.abs(owner.getLevel() - createdLevel) <= PlayerBotConfig.LEVEL_DIFFERENCE) recruit(owner, name);
		else PacketSendUtility.sendMessage(owner, "Recruit it with a character within " + PlayerBotConfig.LEVEL_DIFFERENCE + " levels, or play it to level normally.");
	}

	/** Separate bot-only roster: level/class at recruitment, ordinary stats/skills, no human character slot. */
	public synchronized void generate(Player owner, String name, PlayerClass playerClass) {
		if(PlayerBotRecruitment.alreadyCompleted())return; // Another account character may have finished the same paid operation while this request waited.
		ensureCreation(owner);
		int startingLevel = PlayerBotGenerationOptions.level(owner.getLevel());
		boolean earned = PlayerBotRecruitment.active(); // A stored ticket roll is outside the free-generation switch and limit.
		PlayerBotCreationPolicy.requireRecruitment(true,earned);
		if (!PlayerBotRoster.available()) throw new IllegalArgumentException("The separate companion roster needs game-server/sql/playerbots.sql applied and a server restart.");
		if (!earned && !PlayerBotCreationPolicy.room(PlayerBotRoster.freeGeneratedCount(owner.getAccount().getId())))
			throw new IllegalArgumentException("Your Temporary Bot roster has reached its configured limit of " + PlayerBotCreationPolicy.limit() + ".");
		if (startingLevel < 10 && !playerClass.isStartingClass() || startingLevel >= 10 && playerClass.isStartingClass())
			throw new IllegalArgumentException("Choose a starting class below level 10, or an advanced class from level 10 onward.");
		if (!NameRestrictionService.isValidName(name) || NameRestrictionService.isForbidden(name) || PlayerService.isNameUsedOrReserved(null, name))
			throw new IllegalArgumentException("Choose an available valid companion name.");
		int id = earned ? PlayerBotRecruitment.identity() : IDFactory.getInstance().nextId();
		Player generated = null;
		try (PlayerBotLease lease = PlayerBotLease.acquire(id)) {
			if (lease == null) throw new IllegalStateException("New generated companion ID is already reserved");
			// Pending metadata is inserted first so a partial create can never appear at character selection.
			if(!earned)PlayerBotRoster.reserve(owner.getAccount().getId(), id);
			else PlayerBotCreationMetadata.discard(id);
			PlayerCommonData common = new PlayerCommonData(id);
			common.setName(name); common.setRace(owner.getRace());
			common.setGender(earned ? PlayerBotTicketLooks.gender(id) : owner.getGender());
			common.setPlayerClass(playerClass); common.setDaeva(!playerClass.isStartingClass()); common.setLevel(startingLevel);
			var appearance = earned ? PlayerBotTicketLooks.create(common.getRace(), common.getGender(), id)
				: PlayerBotCompanionLooks.create(owner, common.getGender(), id);
			var data = new PlayerAccountData(common, appearance);
			Account isolated = new Account(owner.getAccount().getId());
			isolated.setName(owner.getAccount().getName()); isolated.setMembership(owner.getAccount().getMembership());
			isolated.setCreationDate(owner.getAccount().getCreationDate()); isolated.addPlayerAccountData(data);
			isolated.setAccountWarehouse(new PlayerStorage(null, StorageType.ACCOUNT_WAREHOUSE));
			generated = PlayerService.newPlayer(data, isolated);
			generated.setPlayerBotOwner(owner.getObjectId());
			PlayerBotGenerationOptions.initialize(generated);
			PlayerBotRecruitment.stage(generated);
			PlayerBotTemporary.initialize(generated,PlayerBotRules.roleFor(playerClass));
			generated.getLifeStats().synchronizeWithMaxStats();
			if(earned)PlayerBotPersistence.create(generated,PlayerBotPersistence.Home.of(generated));
			else {
				if (!PlayerService.storeNewPlayer(generated, isolated.getName(), isolated.getId()))
					throw new java.sql.SQLException("Generated character or inventory creation failed");
				PlayerBotPersistence.save(generated, PlayerBotPersistence.Home.of(generated));
				PlayerBotRoster.ready(isolated.getId(), id);
			}
		} catch (Exception e) {
			log.error("Generated companion {} (id {}) remains pending after creation failure", name, id, e);
			throw new IllegalArgumentException("Generated companion creation failed. Pending entries stay hidden from character selection; check server logs for id " + id + ".", e);
		} finally {
			if (generated != null) {
				PlayerBotTemporary.release(generated);
				if (generated.getEffectController() != null) generated.getEffectController().removeAllEffects(true);
				generated.getLifeStats().cancelAllTasks();
			}
		}
		if (earned) {
			// Ticket recruitment acquires a saved collection member. Joining the
			// active party is a separate action through the existing roster UI.
			PacketSendUtility.sendMessage(owner, "Ticket Recruit " + name + " is saved in your companion roster as a level-" + startingLevel + " " + playerClass + ".");
			return;
		}
		PacketSendUtility.sendMessage(owner, "Temporary Bot " + name + " is ready as a level-" + startingLevel + " " + playerClass + ". Automatic builds and equipment apply only to Temporary Bots.");
		try { ensureOwner(owner); }
		catch (IllegalArgumentException e) {
			PacketSendUtility.sendMessage(owner, "Saved in your companion roster. Recruit " + name + " later: " + e.getMessage());
			return;
		}
		recruit(owner, name);
	}

 private void startTasks() {
  synchronized(schedulerLock) {
   if(shuttingDown)return;
   PlayerBotFindGroup.start(sessions.values());
   if(task==null || task.isCancelled())task=ThreadPoolManager.getInstance().schedule(this::runTick,400);
   if(saveTask==null || saveTask.isCancelled())saveTask=ThreadPoolManager.getInstance().schedule(this::runSave,1000);
   if(companionTask==null || companionTask.isCancelled())companionTask=companionClock.schedule(this::runCompanionTick,100,java.util.concurrent.TimeUnit.MILLISECONDS);
   if(companionSaveTask==null || companionSaveTask.isCancelled())companionSaveTask=companionClock.schedule(this::runCompanionSave,1000,java.util.concurrent.TimeUnit.MILLISECONDS);
   log.info("Playerbot workers initialized (cores={}, dbMax={}): active={}, awake={}, dormant={}, overflow={}, companionShards={}, checkpoints={}",
    CPU_CORES,DB_POOL_MAX,ACTIVE_WORLD_WORKERS,AUTONOMOUS_WORKERS,DORMANT_WORKERS,OVERFLOW_WORKERS,COMPANION_SHARDS,CHECKPOINT_WORKERS);
  }
 }
 private void runCompanionTick() {
  PlayerBotDecisionSchedule.Pass<PlayerBotSession,PlayerBotBackgroundWork> pass=null;
  try{pass=companionTickPass(System.currentTimeMillis());}finally{synchronized(schedulerLock){if(!shuttingDown) {
   long earliest=pass==null?Long.MAX_VALUE:pass.earliest(lane->!lane.busy());
   companionTask=companionClock.schedule(this::runCompanionTick,PlayerBotDecisionSchedule.delay(System.currentTimeMillis(),earliest,
    PlayerBotDecisionSchedule.maximum(PlayerBotConfig.TICK_MS,controlledWork.busy())),java.util.concurrent.TimeUnit.MILLISECONDS);
  }}}
 }
 private PlayerBotBackgroundWork decisionWork(PlayerBotSession session){
  return !session.autonomous()?controlledWork:session.activeDecision()?activeWorldWork:autonomousWork;
 }
 private PlayerBotDecisionSchedule.Pass<PlayerBotSession,PlayerBotBackgroundWork> companionTickPass(long now) {
  int slots=controlledWork.available();
  var pass=new PlayerBotDecisionSchedule.Pass<PlayerBotSession,PlayerBotBackgroundWork>(slots==0);
  boolean reportLag=now>=nextCompanionLagReport;
  for(var session:controlledSessions.values()) {
   int id=session.bot().getObjectId();
   if(session.autonomous() || session.closing() || execution.busy(id) || sessions.get(id)!=session)continue;
   pass.observe(session,id,decisions.due(id,session.reactionDelay(),now),true,true,decisionWork(session),slots,now,reportLag);
  }
  pass.finish();
  var controlledReady=pass.ready().values();
  if(companionShards==null || companionShards.isEmpty() || companionShards.size()==1) {
   for(var ready:controlledReady)controlledWork.submit(companionWorker,()->decide(ready));
  } else {
   int shardCount=companionShards.size();
   var byShard=new LinkedHashMap<Integer,List<PlayerBotDecisionSchedule.Ready<PlayerBotSession>>>();
   for(var ready:controlledReady)for(var entry:ready) {
    int shard=Math.floorMod(entry.value().owner().getObjectId(),shardCount);
    byShard.computeIfAbsent(shard,_->new ArrayList<>()).add(entry);
   }
   for(var entry:byShard.entrySet()) {
    int shard=entry.getKey();
    if(!companionShardBusy.compareAndSet(shard,0,1))continue;
    var batch=List.copyOf(entry.getValue());
    if(!controlledWork.submit(companionShards.get(shard),()->{try{decide(batch);}finally{companionShardBusy.set(shard,0);}}))
     companionShardBusy.set(shard,0);
   }
  }
  if(reportLag && pass.lateCount()>0) {
   var oldest=pass.oldest();
   log.warn("Companion decision backlog: {} actors overdue >=5s; oldest {} ({}) overdue {}ms; companion worker busy {}; activity: {}",
    pass.lateCount(),oldest.value().bot().getName(),oldest.id(),now-oldest.due(),controlledWork.busy(),oldest.value().activitySummary());
   nextCompanionLagReport=now+30000;
  }
  return pass;
 }
 private void runTick() {
  PlayerBotDecisionSchedule.Pass<PlayerBotSession,PlayerBotBackgroundWork> pass=null;
  try{pass=tickPass(System.currentTimeMillis());}finally{synchronized(schedulerLock){if(!shuttingDown) {
   // Reuse immutable deadlines; only the world lane states need a fresh check.
   long earliest=pass==null?Long.MAX_VALUE:pass.earliest(lane->!lane.busy());
   boolean running=pass!=null && pass.saturated() || activeWorldWork.busy();
   task=ThreadPoolManager.getInstance().schedule(this::runTick,PlayerBotDecisionSchedule.delay(System.currentTimeMillis(),earliest,PlayerBotDecisionSchedule.maximum(PlayerBotConfig.TICK_MS,running)));
  }}}
 }
 private void runSave() {
  long delay=100;
  try{
   int free=checkpointWork.available();
   if(free>0)saveAll(false,free);
   if(checkpoints.hasDue(System.currentTimeMillis()))delay=25;
  }
  finally{synchronized(schedulerLock){if(!shuttingDown)saveTask=ThreadPoolManager.getInstance().schedule(this::runSave,delay);}}
 }
 private void runCompanionSave() {
  try{companionCheckpointWork.submit(checkpointExecutor,()->saveAll(true));}
  finally{synchronized(schedulerLock){if(!shuttingDown)companionSaveTask=companionClock.schedule(this::runCompanionSave,100,java.util.concurrent.TimeUnit.MILLISECONDS);}}
 }
 private void tick() {tickPass(System.currentTimeMillis());}
 private PlayerBotDecisionSchedule.Pass<PlayerBotSession,PlayerBotBackgroundWork> tickPass(long now) {
  PlayerBotWorldActivity.refresh(now);
  if(now>=nextAiMaintenance) {
   nextAiMaintenance=now+500;
   maintenanceWork.submit(ThreadPoolManager.getInstance()::executeLongRunning,()->{
    synchronized(populationLock) {
     if(populationManager.queueReloadPending(sessions.keySet()))loadWorldResidents(false,true);
    }
    maintainPlayerPresence(System.currentTimeMillis());
    // PvP-1: invite sleeping enemy PVP bots toward humans on shared maps and through rifts (own turn executes).
    PlayerBotPvpPresence.plan(sessions.values(),System.currentTimeMillis());
    PlayerBotDuels.plan(sessions.values(),System.currentTimeMillis());
    // SQL-backed level census/planning never holds the population monitor.
    maintainPopulationManagement(System.currentTimeMillis());
    synchronized(populationLock) {
    if(shuttingDown)return;
    // Manual actor work, like player-driven logins upstream, must not wait for
    // thousands of automatic factory jobs. The native worker remains serial.
    loadWorldResidents(true);maintainPopulation();
    maintainServerPopulation();
    try{maintainPlayerFocus(System.currentTimeMillis());}catch(Exception e){log.error("Player-area population update failed; native identities and progress retained",e);}
    loadWorldResidents();reportWorldPopulation();
   }});
  }
  if(now>=nextScheduleCleanup){nextScheduleCleanup=now+1000;reservations.values().removeIf(r->r.until()<now);decisions.retain(sessions.keySet());suspendedActors.retainAll(sessions.keySet());awakeSessions.keySet().retainAll(sessions.keySet());sleepingSessions.keySet().retainAll(sessions.keySet());}
  // Fast path: skip sleeping bots on 25-200 ms hot ticks; sweep sleepers every 500 ms or when sessions membership changes.
  if(now>=nextSleepSweep || sessions.size()!=awakeSessions.size()+sleepingSessions.size()+controlledSessions.size()) {
   nextSleepSweep=now+SLEEP_SWEEP_MS;
   for(var session:sessions.values()) {
    int id=session.bot().getObjectId();
    if(!session.autonomous()){awakeSessions.remove(id);sleepingSessions.remove(id);continue;}
    var sleeper=sleepingSessions.get(id);
    if(sleeper==session) {
     if(session.closing() || !session.dormant() || session.bot().getController().isInCombat() || session.needsDecision(now)) {
      sleepingSessions.remove(id,session);awakeSessions.put(id,session);suspendedActors.remove(id);
     }
    } else {
     sleepingSessions.remove(id);awakeSessions.put(id,session);
    }
   }
   awakeSessions.keySet().retainAll(sessions.keySet());
   sleepingSessions.keySet().retainAll(sessions.keySet());
  }
  int activeSlots=activeWorldWork.available(),idleSlots=autonomousWork.available(),dormantSlots=dormantWork.available();
  boolean overflow=activeSlots==0 && worldOverflowWork.available()>0;
  var pass=new PlayerBotDecisionSchedule.Pass<PlayerBotSession,PlayerBotBackgroundWork>(activeSlots==0);
  boolean reportLag=now>=nextDecisionLagReport;
  for(var session:awakeSessions.values()) {
   int id=session.bot().getObjectId();
   if(!session.autonomous() || sessions.get(id)!=session){awakeSessions.remove(id,session);continue;}
   if(session.closing() || id==focusJobId || execution.busy(id))continue;
   // Sleeping actors own no decision lane or terrain ticket. Observe only map
   // presence until a human arrives or a player takes control of the actor.
   if(!session.needsDecision(now)){
    if(!suspendedActors.contains(id) && suspendedActors.add(id))decisions.suspend(id);
    if(session.dormant()){awakeSessions.remove(id,session);sleepingSessions.put(id,session);}
    continue;
   }
   if(suspendedActors.contains(id))suspendedActors.remove(id);
   long reaction=session.reactionDelay();
   boolean dormantTurn=session.dormant() && !PlayerBotWorldActivity.allowed(session) && !session.settlingCombat() && !PlayerBotWater.endangered(session.bot());
   boolean active=!dormantTurn && (reaction<=500 || session.bot().isLooting());
   var lane=active?activeWorldWork:dormantTurn?dormantWork:autonomousWork;
   int slots=active?activeSlots:dormantTurn?dormantSlots:idleSlots;
   long due=decisions.due(id,reaction,now);
   pass.observe(session,id,due,false,active,lane,slots,now,reportLag);
   if(active && overflow && !overflowInFlight.contains(id))pass.observeOverflow(session,id,due,now);
  }
  pass.finish();
  drainBackgroundMarket();
  // An idle route/SQL operation must not own the lane of every fighting bot.
  // Sleeping SQL/profession/market turns run on dormantWork so they cannot stall awake bots.
  // World decisions cannot use the companion worker; actor exclusion protects transitions.
  for(var lane:pass.ready().entrySet()) {
   var executor=lane.getKey()==activeWorldWork?activeWorldExecutor:lane.getKey()==dormantWork?dormantExecutor:autonomousExecutor;
   for(var batch:PlayerBotDecisionSchedule.batches(lane.getValue(),lane.getKey().available()))
    lane.getKey().submit(executor,()->decide(batch));
  }
  var overdue=pass.overflow();
  if(overdue!=null && overflowInFlight.add(overdue.id())) {
   try {
    if(!worldOverflowWork.submit(worldOverflowWorker,()->{try{decide(List.of(overdue));}finally{overflowInFlight.remove(overdue.id());}}))
     overflowInFlight.remove(overdue.id());
   } catch (RuntimeException | Error e) {
    overflowInFlight.remove(overdue.id());
    throw e;
   }
  }
  if(reportLag){
   if(pass.lateCount()>0){
    var oldest=pass.oldest();
    log.warn("World playerbot decision backlog: {} active actors overdue >=5s; oldest {} ({}) overdue {}ms; active/awake/dormant full {}/{}/{}; active workers {}/{}; overflow busy {}; activity: {}",
     pass.lateCount(),oldest.value().bot().getName(),oldest.id(),now-oldest.due(),activeSlots==0,idleSlots==0,dormantSlots==0,activeWorldWork.running(),ACTIVE_WORLD_WORKERS,worldOverflowWork.busy(),oldest.value().activitySummary());
    nextDecisionLagReport=now+30000;
   }
  }
  return pass;
 }
 private void decide(List<PlayerBotDecisionSchedule.Ready<PlayerBotSession>> ready) {
  long began=System.nanoTime();
  for(var candidate:ready) {
   var session=candidate.value();int id=session.bot().getObjectId();
   if(!execution.claim(id,"decision",System.currentTimeMillis()))continue;
   long actorBegan=System.nanoTime(),actorCpuBegan=decisionCpuTime(),sessionWait=0,tickMs=0,dismissMs=0;boolean dismiss=false;
   boolean decided=false;
   try {
    if(shuttingDown || sessions.get(id)!=session || session.closing() || id==focusJobId || candidate.controlled()==session.autonomous())continue;
    // Other batches may have completed this actor since their immutable snapshot.
    // A stale snapshot must not shorten native reaction/cast/cooldown intervals.
    long admission=System.currentTimeMillis();
    if(decisions.due(id,session.reactionDelay(),admission)>admission)continue;
    decided=true;
    if(session.autonomous() && candidate.due()>0)PlayerBotDetailTier.late(admission-candidate.due(),admission);
    // Membership transitions acquire service -> actor; decisions never do the reverse.
    if(session.world()) {
     boolean queueEntry=com.aionemu.gameserver.services.AutoGroupService.getInstance().companionEntryPending(session.owner(),session.bot());
     if(queueEntry) {
      if(PlayerBotHiring.shouldRelease(session,admission)) {
       synchronized(this){if(!shuttingDown && sessions.get(id)==session)releaseWorldControl(session);}
       continue;
      }
     } else if (!session.autonomous() && (!session.owner().isOnline() || !PlayerBotTeams.same(session.owner(),session.bot())
      || !PlayerBotHiring.paidControl(session.owner(),session.bot()) && !PlayerBotFindGroup.freeHelpControl(session.owner(),session.bot()))) {
      // A quick relog: the same character's new login is already back in the party (owner 8 Nov).
      var back=PlayerBotFindGroup.relogged(session.owner(),session.bot());
      if(back!=null){synchronized(this){if(!shuttingDown && sessions.get(id)==session)changeWorldController(session,back);}continue;}
      // A dungeon run waits where it is for its relogging human (owner 8 Nov), fighting back, then ends normally.
      if(PlayerBotFindGroup.holdsForRelog(session.owner(),session.bot(),admission))session.holdForRelog();
      else session.endWorldControl();
      if (PlayerBotHiring.shouldRelease(session,admission)) {
       synchronized(this){if(!shuttingDown && sessions.get(id)==session)releaseWorldControl(session);}
       continue;
      }
     } else {
     var controller=worldController(session,null);
     if(controller==null && !session.autonomous() || controller!=null && session.owner()!=controller) {
      synchronized(this){if(!shuttingDown && sessions.get(id)==session){if(controller==null)releaseWorldControl(session);else changeWorldController(session,controller);}}
      continue;
     }
     }
    }
    long sessionLockBegan=System.nanoTime();
    long tickBegan=0;
    try {
     boolean regroup=false;
     synchronized(session) {
      sessionWait=(System.nanoTime()-sessionLockBegan)/1_000_000L;
      if(!current(session) || id==focusJobId)continue;
      tickBegan=System.nanoTime();
      if(!PlayerBotConfig.ENABLED || session.world() && !PlayerBotConfig.WORLD_ENABLED) {
       if(session.world())session.markClosing();dismiss=true;
      }else{
       var result=session.tick();
       dismiss=result==PlayerBotSession.TickResult.DISMISS;
       regroup=result==PlayerBotSession.TickResult.REGROUP;
      }
      if(!regroup)session.resetFailures();
     }
     if(regroup){
      // Wipe recovery acquires service -> sessions, just like presets and explicit Summon.
      boolean completed=false;
      try {
       PlayerBotRecovery.regroup(this,session);
       completed=true;
      }finally{
       synchronized(session) {
        if(current(session) && id!=focusJobId){
         dismiss=!session.finishRegroupDecision(completed);
         if(completed)session.resetFailures();
        }
       }
      }
     }
    }catch(Exception e) {
     log.error("Playerbot tick failed for {}",session.bot().getName(),e);
     synchronized(session) {
      if(current(session) && session.failed()>=3) {
       if(session.world())session.markClosing();dismiss=true;
       PacketSendUtility.sendMessage(session.owner(),"Companion "+session.bot().getName()+" stopped after repeated AI errors. Check server logs.");
      }
     }
    }finally{
     if(tickBegan!=0)tickMs=(System.nanoTime()-tickBegan)/1_000_000L;
    }
    if(dismiss){long dismissBegan=System.nanoTime();try{dismiss(session);}finally{dismissMs=(System.nanoTime()-dismissBegan)/1_000_000L;}}
   }finally {
    if(decided){decisions.complete(id,System.currentTimeMillis());suspendedActors.remove(id);}execution.complete(id);
    long elapsedNanos=System.nanoTime()-actorBegan,elapsed=elapsedNanos/1_000_000L;
    if(decided){long cpuNow=decisionCpuTime();PlayerBotActivityMetrics.decision(session.bot(),actorCpuBegan<0 || cpuNow<0?-1:cpuNow-actorCpuBegan,elapsedNanos);}
    if(elapsed>1000){
     long cpuEnd=decisionCpuTime(),cpu=actorCpuBegan<0 || cpuEnd<0?-1:(cpuEnd-actorCpuBegan)/1_000_000L;
     log.warn("Playerbot {} ({}) decision took {}ms; CPU {}ms; session-lock wait {}ms; tick {}ms; dismiss {}ms; activity: {}",
      session.bot().getName(),id,elapsed,cpu,sessionWait,tickMs,dismissMs,session.activitySummary());
    }
   }
   if(System.nanoTime()-began>=250_000_000L)break;
  }
 }
 private void saveAll() {saveAll(false);}
 private void saveAll(boolean controlled) {saveAll(controlled,1);}
 private void saveAll(boolean controlled,int maxSlots) {
  if(shuttingDown || maxSlots<=0)return;
  long now=System.currentTimeMillis();
  long interval=PlayerBotCheckpointSchedule.interval(PlayerBotConfig.SAVE_SECONDS);
  var schedule=controlled?companionCheckpoints:checkpoints;
  var actors=controlled?controlledSessions:sessions;
  var due=schedule.nextBatch(actors.keySet(),now,interval,maxSlots,key->{var s=actors.get(key);return s!=null && controlled!=s.autonomous() && !execution.busy(key) && key!=focusJobId;});
  if(due.isEmpty()) {
   if(!controlled)for(var entry:retireQueue.entrySet())if(entry.getValue()<=now) {
    int retiring=entry.getKey();var s=sessions.get(retiring);
    if(s==null){retireQueue.remove(retiring);continue;}
    if(retiring==focusJobId || !execution.claim(retiring,"retirement",now))continue;
    if(!checkpointWork.submit(checkpointExecutor,()->{
     try{synchronized(s){if(s.closing() || (expiryRetirements.contains(retiring)?populationRetirementAllowed(s):PlayerBotWorldPlacement.idle(s)))dismiss(s);}}
     finally{execution.complete(retiring);if(sessions.containsKey(retiring))retireQueue.put(retiring,System.currentTimeMillis()+5000);else retireQueue.remove(retiring);}
    }))execution.complete(retiring);
    return;
   }
   return;
  }
  for(int id:due) {
   var session=sessions.get(id);if(session==null || !execution.claim(id,"checkpoint",now))continue;
   if(controlled) {
    saveOne(controlled,schedule,interval,id,session);
   } else if(!checkpointWork.submit(checkpointExecutor,()->saveOne(false,schedule,interval,id,session))) {
    execution.complete(id);
    break;
   }
  }
 }
 private void saveOne(boolean controlled,PlayerBotCheckpointSchedule schedule,long interval,int id,PlayerBotSession session) {
  long nextInterval=interval;
  try {
   if(controlled==session.autonomous())return;
   if(session.closing()) {if(sessions.get(id)==session)dismiss(session);return;}
   // Capture an immutable save DTO under the session monitor, then execute JDBC off-monitor under per-bot saveLock.
   // Controlled companions with dirty inventory keep the session monitor so concurrent owner equip() cannot race.
   PlayerBotPersistence.PeriodicSnapshot offMonitor=null;
   synchronized(session) {
    if(shuttingDown || sessions.get(id)!=session || session.closing())return;
    if(session.dormant())nextInterval=Math.max(interval,600_000L);
    var snapshot=PlayerBotPersistence.capturePeriodic(session.bot(),checkpoint(session));
    if(snapshot==null)return;
    if(controlled && snapshot.hasInventoryOrStones) {
     PlayerBotPersistence.commitPeriodic(snapshot,()->!shuttingDown && sessions.get(id)==session && !session.closing());
     return;
    }
    offMonitor=snapshot;
   }
   PlayerBotPersistence.commitPeriodic(offMonitor,()->!shuttingDown && sessions.get(id)==session && !session.closing());
  }catch(Exception e){log.error("Companion periodic save failed for {}",session.bot().getName(),e);}
  finally{schedule.complete(id,System.currentTimeMillis(),nextInterval);execution.complete(id);}
 }

	public void dismissAll(Player owner) { companions(owner).forEach(this::dismiss); }
	public void dismiss(Player owner, String name) { dismiss(find(owner, name)); }
 private void queueRetirement(int id){retireQueue.putIfAbsent(id,0L);}

	/** Resolve current state at effect application too, so an area attack cannot hit a newly arrived player. */
	public static boolean allowsTarget(Player bot, com.aionemu.gameserver.model.gameobjects.Creature target) {
		if (!bot.isPlayerBot()) return true;
		if (target == null) return false;
		if (target instanceof com.aionemu.gameserver.model.gameobjects.Npc npc
			&& (npc.isFlag() || !PlayerBotTargetEligibility.visible(bot,npc))) return false;
		PlayerBotSession active=getInstance().session(bot.getObjectId());
		if(bot.isWorldBot() && active!=null && active.autonomous()) {
			if(!bot.isSpawned() || active.closing())return false;
			if(bot.isEnemy(target))return active.allowsEnemy(target);
			return PlayerBotSupport.effectAllowed(bot,target);
		}
		Player owner = World.getInstance().getPlayer(bot.getPlayerBotOwnerId());
		if (owner == null || !owner.isOnline() || !owner.isSpawned()
			|| owner.getWorldId() != bot.getWorldId() || owner.getInstanceId() != bot.getInstanceId()
			|| !PlayerBotTeams.same(owner,bot)) return false;
		if (bot.isEnemy(target)) {
			PlayerBotSession session = getInstance().session(bot.getObjectId());
			return session != null && session.allowsEnemy(target);
		}
		return target.getMaster() instanceof Player ? PlayerBotSupport.effectAllowed(bot,target) : true;
	}

	/** Re-check native sleep protection when a queued physical hit lands, including owned spirits. */
	public static boolean allowsAttackTarget(Player bot, com.aionemu.gameserver.model.gameobjects.Creature target) {
		return !(bot.isPlayerBot() && target instanceof com.aionemu.gameserver.model.gameobjects.Npc npc
			&& (PlayerBotMarks.nativeCcMarked(bot,npc) || PlayerBotEncounters.sharikReflects(npc))) && allowsTarget(bot,target);
	}

	/** Preserve non-damaging long control while excluding damage at cast and projectile application time. */
	public static boolean allowsSkillTarget(Player bot, com.aionemu.gameserver.model.gameobjects.Creature target,
		com.aionemu.gameserver.skillengine.model.SkillTemplate skill) {
		return !(bot.isPlayerBot() && target instanceof com.aionemu.gameserver.model.gameobjects.Npc npc
			&& (!PlayerBotMarks.nativeSkillAllowed(bot,npc,skill) || !PlayerBotEncounters.allowsSharikSkill(npc,skill))) && allowsTarget(bot,target);
	}

	private PlayerBotSession session(int id) { return sessions.get(id); }
 /** Native timed work needs a current actor, not a client socket. This read does
  * not acquire service/session locks or treat slow-work diagnostics as logout. */
 public boolean allowsHeadlessInteraction(Player player) {
  if(player==null || !player.isPlayerBot() || !player.isPlaying() || !player.isSpawned() || player.isDead())return false;
  var active=sessions.get(player.getObjectId());
  return active!=null && active.bot()==player && current(active) && PlayerBotLease.isReserved(player.getObjectId());
 }
 /** Social presence follows native actor custody, including living and dead bots;
  * it never fabricates a client login or changes human privacy status. */
 public boolean isSociallyPresent(Player player) {
  if(player==null || !player.isPlayerBot() || !player.isSpawned())return false;
  var active=sessions.get(player.getObjectId());
  return active!=null && active.bot()==player && current(active) && PlayerBotLease.isReserved(player.getObjectId());
 }
 PlayerBotSession currentActor(Player player) {
  var active=sessions.get(player.getObjectId());
  return active!=null && active.bot()==player && current(active) ? active : null;
 }
 public boolean current(PlayerBotSession session){return !shuttingDown && sessions.get(session.bot().getObjectId())==session && !session.closing();}
 boolean claimTransfer(PlayerBotSession session){return current(session) && session.bot().getObjectId()!=focusJobId && execution.claim(session.bot().getObjectId(),"party transfer",System.currentTimeMillis());}
 void completeTransfer(PlayerBotSession session){execution.complete(session.bot().getObjectId());}
 /** A native conversion temporarily removes group identity. Reserve registered actors
  * before that handoff so decisions/checkpoints cannot mistake it for dismissal.
  * No session/service monitor is acquired while the native team lock is held. */
 public void convertTeam(List<Player> members,Runnable conversion) {
  boolean[] finished={false};
  boolean admitted=teamWork.submit(Runnable::run,()->{
   var claimed=new ArrayList<Integer>();
   try {
    if(shuttingDown)throw new IllegalArgumentException("Playerbots are shutting down; conversion is unavailable.");
    for(var member:members.stream().distinct().toList()) {
     var session=sessions.get(member.getObjectId());if(session==null)continue;
     int id=member.getObjectId();
     if(session.bot()!=member || !current(session) || id==focusJobId || !execution.claim(id,"native alliance conversion",System.currentTimeMillis()))
      throw new IllegalArgumentException("A companion is busy with native work. Retry conversion after it finishes.");
     claimed.add(id);
    }
    conversion.run();finished[0]=true;
   }finally{claimed.forEach(execution::complete);}
  });
  if(!admitted || !finished[0])throw new IllegalArgumentException("Native team conversion is already running or closing. Retry after it finishes.");
 }
 /** Null means an intentionally headless, registered healthy actor, not a disconnected client. */
 public String headlessHealth(Player player) {
  var s=sessions.get(player.getObjectId());
  if(s==null || s.bot()!=player)return "unregistered headless character";
  if(!PlayerBotLease.isReserved(player.getObjectId()))return "registered actor has no native character lease";
  if(s.closing())return "leaving or held pending custody/save verification";
  // Player.isOnline() means a real client connection; it is intentionally false
  // for every native headless bot. Registration, lease and spawn are its lifecycle.
  if(!player.isSpawned())return "registered actor is outside the world";
  String work=execution.health(player.getObjectId(),System.currentTimeMillis());
  return work!=null && execution.slow(player.getObjectId(),System.currentTimeMillis(),30000)?work:null;
 }
	public PlayerBotRules.Role combatRole(Player player) {
		var session = sessions.get(player.getObjectId());
		return session == null ? PlayerBotRules.roleFor(player.getPlayerClass()) : session.combatRole();
	}

	private void dismiss(PlayerBotSession session) {
  if(session.bot().getObjectId()==focusJobId && Thread.currentThread()!=focusJobThread)return;
		if(session.world() && !session.closing() && !shuttingDown && PlayerBotConfig.ENABLED && PlayerBotConfig.WORLD_ENABLED && !retiringWorldBots.contains(session.bot().getObjectId())) {
			synchronized(this){if(sessions.get(session.bot().getObjectId())==session)releaseWorldControl(session);}return;
		}
		Player bot = session.bot();
		synchronized (session) {
			if(sessions.get(bot.getObjectId())!=session)return;
			try {
				if(expiryRetirements.contains(bot.getObjectId()) && !session.closing()) {
					if(!populationRetirementAllowed(session))return;
					commitPopulationDeparture(bot.getObjectId(),System.currentTimeMillis());
				}
				if(session.world() && bot.isSpawned() && !bot.isInInstance())homes.put(bot.getObjectId(),checkpoint(session));
				session.markClosing();
				PlayerBotTeams.remove(bot);
				if(session.world())com.aionemu.gameserver.services.AutoGroupService.getInstance().onLogout(bot);
				if (bot.isSpawned()) {
					InstanceService.onLeaveInstance(bot);
					World.getInstance().despawn(bot);
					PlayerBotLegionPresence.left(bot);
				}
				bot.getLifeStats().cancelAllTasks();
				bot.getEffectController().removeNonStorableEffectsForLogout();
				populationManager.flushBeforeSave(bot);
				PlayerBotPersistence.save(bot, checkpoint(session));
				PlayerBotPersistence.forgetSaved(bot.getObjectId());
				com.aionemu.gameserver.services.AetherfallBoonService.onLogout(bot);
				PlayerBotCollectionRenown.close(bot);
				com.aionemu.gameserver.services.SeasonPassService.releaseCompanion(bot);
				PlayerBotMetadata.release(bot.getAccount().getId(),bot.getObjectId());
				PlayerBotFocus.close(session);
				populationManager.closed(bot);
				if(retiringWorldBots.contains(bot.getObjectId()))removeResidence(bot.getObjectId());
				bot.getEffectController().removeAllEffects(true);
				World.getInstance().removeObject(bot);
				bot.getCommonData().setOnline(false);
				sessions.remove(bot.getObjectId()); controlledSessions.remove(bot.getObjectId(),session); awakeSessions.remove(bot.getObjectId()); sleepingSessions.remove(bot.getObjectId()); homes.remove(bot.getObjectId()); nextPlacementAttempt.remove(bot.getObjectId()); nextPresenceReuse.remove(bot.getObjectId());
				decisions.forget(bot.getObjectId()); suspendedActors.remove(bot.getObjectId());
				session.lease().close();
				if (session.owner().isOnline()) {
					if (!session.generated() && !session.world()) {
						try { session.owner().getAccount().addPlayerAccountData(AccountService.loadPlayerAccountData(bot.getObjectId())); }
						catch (Exception e) { log.warn("Saved companion roster refresh failed for {}", bot.getName(), e); }
					}
					PacketSendUtility.sendMessage(session.owner(), "Companion dismissed and saved: " + bot.getName() + ".");
				}
			} catch (Exception e) {
				// Hold the reservation until a retry succeeds. Never allow a second copy to overwrite unsaved progress.
				log.error("Companion {} is held pending a successful save", bot.getName(), e);
				PacketSendUtility.sendMessage(session.owner(), "Companion " + bot.getName() + " is waiting for a save retry. Its character remains reserved.");
			}
		}
	}

	public boolean relocate(PlayerBotSession session) {
		synchronized(session){return !shuttingDown && sessions.get(session.bot().getObjectId())==session
    && !PlayerBotFindGroup.waitingAtEntrance(session) && PlayerBotTransfers.relocate(session);}
	}

	private boolean canEnter(Player owner, WorldMapInstance destination) {
		// The owner has already entered through the native admission path. Bot
		// recruitment/following is not restricted by PvP flags or map allowlists.
		return destination != null;
	}

	public boolean isReserved(Player caster, com.aionemu.gameserver.model.gameobjects.Creature target, SkillKind kind) {
		Reservation r = reservations.get(new ReservationKey(caster.getPlayerBotOwnerId()==0?caster.getObjectId():caster.getPlayerBotOwnerId(), target.getObjectId(), kind));
		return r != null && r.caster() != caster.getObjectId() && r.until() > System.currentTimeMillis();
	}

	public void reserve(Player caster, com.aionemu.gameserver.model.gameobjects.Creature target, SkillKind kind, long until) {
		if (kind == SkillKind.HEAL || kind == SkillKind.RESURRECT || kind == SkillKind.CLEANSE || kind == SkillKind.CONTROL || kind == SkillKind.TAUNT)
			reservations.put(new ReservationKey(caster.getPlayerBotOwnerId()==0?caster.getObjectId():caster.getPlayerBotOwnerId(), target.getObjectId(), kind), new Reservation(caster.getObjectId(), until));
	}

	public void shutdown() {
		synchronized(this) {
			shuttingDown = true; backgroundWork.close();loginWork.close();controlledWork.close();activeWorldWork.close();worldOverflowWork.close();autonomousWork.close();if(dormantWork!=null)dormantWork.close();maintenanceWork.close();checkpointWork.close();companionCheckpointWork.close();teamWork.close();
			if (task != null) task.cancel(false);
			if (saveTask != null) saveTask.cancel(false);
			if (companionTask != null) companionTask.cancel(false);
			if (companionSaveTask != null) companionSaveTask.cancel(false);
			companionClock.shutdown();companionWorker.shutdown();
			if (companionShards != null) for(var shard:companionShards)if(shard!=null)shard.shutdown();
		}
		log.info("Playerbot shutdown started: closing Find Group and draining bot work");
		PlayerBotFindGroup.shutdown();
		// Pinned Playerbots OnShutdown clears pending logins outside their callbacks.
		// Native Aion creation/load must finish its own persistence/lease cleanup first.
		boolean interrupted = false;
		if (backgroundWork.busy() || loginWork.running() > 0) log.info("Waiting for pending playerbot creation/load cleanup before shutdown");
		for (;;) {
			try { controlledWork.awaitCompletion();activeWorldWork.awaitCompletion();worldOverflowWork.awaitCompletion();autonomousWork.awaitCompletion();if(dormantWork!=null)dormantWork.awaitCompletion();maintenanceWork.awaitCompletion();checkpointWork.awaitCompletion();companionCheckpointWork.awaitCompletion();backgroundWork.awaitCompletion();loginWork.awaitCompletion();teamWork.awaitCompletion(); break; }
			catch (InterruptedException e) { interrupted = true; }
		}
		if (activeWorldExecutor != null) activeWorldExecutor.shutdown();
		if (autonomousExecutor != null) autonomousExecutor.shutdown();
		if (dormantExecutor != null) dormantExecutor.shutdown();
		if (worldOverflowWorker != null) worldOverflowWorker.shutdown();
		if (checkpointExecutor != null) checkpointExecutor.shutdown();
		if (loginExecutor != null) loginExecutor.shutdown(); // Drained above; queued logins were discarded by close().
		int count = sessions.size();
  focusJobId=0;focusJobThread=null; // A queued focus callback may have been cancelled by close(); draining is complete.
		log.info("Logging out and saving {} playerbots before GameServer closes", count);
		for (;;) {
			for (var session : List.copyOf(sessions.values())) {
				synchronized(this) {
					if (sessions.get(session.bot().getObjectId()) == session) dismiss(session);
				}
			}
			if (sessions.isEmpty()) break;
			// Dismissal retains failed saves and their native leases. Keep the DB and
			// executors alive until the retry commits rather than silently losing progress.
			log.error("Shutdown waiting for {} playerbot saves/cleanup; retrying in 5 seconds", sessions.size());
			try { Thread.sleep(5000); } catch (InterruptedException e) { interrupted = true; }
		}
		log.info("Playerbot shutdown complete: {} saved and logged out", count);
		PlayerBotMeshRoute.shutdown();
		if (interrupted) Thread.currentThread().interrupt();
	}
}
