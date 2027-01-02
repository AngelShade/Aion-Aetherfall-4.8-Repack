package com.aionemu.gameserver.controllers.movement;

import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.taskmanager.tasks.PlayerMoveTaskManager;
import com.aionemu.gameserver.utils.PositionUtil;

/** Server-driven movement; keeps the normal player's speed, effects and movement packets. */
public final class PlayerBotMoveController extends PlayerMoveController {
	private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(PlayerBotMoveController.class);
	// Diagnosis only (navigation.trace_moves): every packet and abort of the named bots, plus one server position a second.
	private static volatile String traceSource;
	private static volatile java.util.Set<String> traceNames=java.util.Set.of();
	private long lastTrace;
	public static java.util.Set<String> traceNames(String text){
		var names=new java.util.HashSet<String>();
		if(text!=null)for(String name:text.split(","))if(!name.isBlank())names.add(name.trim().toLowerCase(java.util.Locale.ROOT));
		return java.util.Set.copyOf(names);
	}
	// A bot caught pacing traces itself for a short while, so the log shows the step that turns it round.
	private volatile long autoTraceUntil;
	private static final long AUTO_TRACE_MS=20000,AUTO_TRACE_WINDOW_MS=600000;
	private static final int AUTO_TRACES_PER_WINDOW=6;
	private static long autoWindowStart;
	private static int autoTraces;
	/** At most a few automatic traces every ten minutes server-wide, so a busy map cannot flood the log. */
	public static synchronized boolean autoTraceAllowed(long now){
		if(now-autoWindowStart>=AUTO_TRACE_WINDOW_MS){autoWindowStart=now;autoTraces=0;}
		if(autoTraces>=AUTO_TRACES_PER_WINDOW)return false;
		autoTraces++;return true;
	}
	public boolean traceAfterPacing(long now){
		if(!autoTraceAllowed(now))return false;
		autoTraceUntil=now+AUTO_TRACE_MS;return true;
	}
	// A bot a staff player has targeted is traced while targeted (navigation.trace_targeted), so the owner can point
	// at the bot that misbehaves. The staff targets are gathered at most once a second for the whole server.
	private static volatile java.util.Set<Integer> staffTargets=java.util.Set.of();
	private static volatile long staffTargetsAt;
	static boolean staffTargeted(Player bot){
		if(!com.aionemu.gameserver.configs.main.PlayerBotConfig.NAVIGATION_TRACE_TARGETED)return false;
		long now=System.currentTimeMillis();
		if(now-staffTargetsAt>=1000){
			staffTargetsAt=now;var ids=new java.util.HashSet<Integer>();
			for(Player p:com.aionemu.gameserver.world.World.getInstance().getAllPlayers())
				if(!p.isPlayerBot() && p.isStaff() && p.getTarget() instanceof Player target && target.isPlayerBot())ids.add(target.getObjectId());
			staffTargets=java.util.Set.copyOf(ids);
		}
		return staffTargets.contains(bot.getObjectId());
	}
	/** What the bot's planner says it is doing, refreshed by its session while traced. */
	private volatile String traceState="";
	public boolean tracing(){return traced();}
	/** The bot code that asked for this movement change, for traces only. */
	private static String caller(int frames){
		return java.lang.StackWalker.getInstance().walk(s->s.filter(f->!f.getClassName().endsWith("PlayerBotMoveController")).limit(frames)
			.map(f->f.getClassName().substring(f.getClassName().lastIndexOf('.')+1)+"."+f.getMethodName()+":"+f.getLineNumber())
			.collect(java.util.stream.Collectors.joining(" < ")));
	}
	public void traceState(String state){traceState=state==null?"":state;}
	private boolean traced(){
		if(System.currentTimeMillis()<autoTraceUntil || staffTargeted(owner))return true;
		String text=com.aionemu.gameserver.configs.main.PlayerBotConfig.NAVIGATION_TRACE_MOVES;
		if(text==null || text.isBlank())return false;
		if(!text.equals(traceSource)){traceNames=traceNames(text);traceSource=text;}
		return traceNames.contains(owner.getName().toLowerCase(java.util.Locale.ROOT));
	}
	private void trace(String event){
		if(!traced())return;
		log.info("Move trace {}: {} at {} {} {} -> {} {} {}, speed {}, inMove={}, walk={} blocked={} | {}",owner.getName(),event,owner.getX(),owner.getY(),owner.getZ(),
			targetDestX,targetDestY,targetDestZ,owner.getGameStats().getMovementSpeedFloat(),isInMove(),walkActive,walkBlocked,traceState);
	}
	@Override
	protected void setAndSendStartMove(com.aionemu.gameserver.model.gameobjects.Creature creature){trace("start packet");super.setAndSendStartMove(creature);}
	@Override
	protected void setAndSendStopMove(com.aionemu.gameserver.model.gameobjects.Creature creature){trace("stop packet");super.setAndSendStopMove(creature);}
	private volatile boolean failed;
	private final java.util.ArrayDeque<WalkPoint> walkAhead = new java.util.ArrayDeque<>();
	public record WalkPoint(long index,float x,float y,float z) {}
	public record WalkStatus(long generation,long reachedIndex,WalkPoint current,boolean active,boolean blocked) {}
	private java.util.function.BiPredicate<WalkPoint,WalkPoint> walkSafe;
	private WalkPoint walkCurrent;
	private long walkUntil,walkGeneration,walkReached=-1;
	/** Like a WoW spline path, the mover owns a long published corridor. Its
	 * lease is renewed by physical progress, so travel no longer pauses whenever
	 * a busy AI scheduler is late to refresh a two-second horizon. */
	public static final int WALK_POINTS=64;
	private static final float WALK_METRES=48;
	private static final long WALK_LEASE_MS=3000;
	private boolean walkActive,walkBlocked,internalWalkDirection,internalStopMove;
	private boolean walkLearnsObstructions=true;
	private int walkWorld,walkInstance;
	// Throttled KnownList refresh to avoid scanning 9 MapRegions on every 200 ms micro-step.
	private long lastKnownListAt;
	private float lastKnownX=Float.NaN,lastKnownY=Float.NaN;
	private int lastKnownWorld,lastKnownInstance;
	private void updateKnownList(long now) {
		int w=owner.getWorldId(),inst=owner.getInstanceId();
		float x=owner.getX(),y=owner.getY();
		if(w!=lastKnownWorld || inst!=lastKnownInstance || !Float.isFinite(lastKnownX)
			|| now-lastKnownListAt>=500 || Math.hypot(x-lastKnownX,y-lastKnownY)>=2.5) {
			owner.getKnownList().update();
			lastKnownListAt=now;lastKnownX=x;lastKnownY=y;lastKnownWorld=w;lastKnownInstance=inst;
		}
	}
	/** One steering sample for a persistent follow source; {@code proved} marks a straight-line segment already proved water-safe on this tick. */
	public record FollowStep(float x,float y,float z,boolean proved,float minZ) {
		public FollowStep(float x,float y,float z) { this(x,y,z,false,Float.NEGATIVE_INFINITY); }
		public FollowStep(float x,float y,float z,boolean proved) { this(x,y,z,proved,Float.NEGATIVE_INFINITY); }
	}
	/** Moving-target generator, the counterpart of WoW's MoveFollow. It is
	 * evaluated on every native movement step, so following needs no AI renewal.
	 * A null step holds position while remaining attached. */
	public interface FollowSource {
		FollowStep steer(long now);
		void blocked(long now);
	}
	private FollowSource follow;
	private long followPacket;
	/** Attach persistent following. Any external command, corridor, jump, lift
	 * or abort detaches it; the session re-attaches when following is wanted. */
	public synchronized boolean startFollow(FollowSource source) {
		if(source==null || failed || heightPlan!=null || platformPlan!=null || !owner.isSpawned() || owner.isDead() || owner.isFlying())return false;
		if(follow==source){
			PlayerMoveTaskManager.getInstance().addPlayer(owner);
			return true;
		}
		if(walkActive)revokeWalk(false);
		com.aionemu.gameserver.services.playerbot.PlayerBotFollowIntent.clear(owner);
		follow=source;followPacket=0;updateLastMove();
		PlayerMoveTaskManager.getInstance().addPlayer(owner);
		return true;
	}
	public synchronized boolean following(FollowSource source) { return source!=null && follow==source; }
	public synchronized boolean followMotionActive() { return follow!=null; }
	/** True when any server-driven motion flag or source remains armed, even if an external stop already cleared isInMove. */
	public synchronized boolean hasPendingMotion() { return isInMove() || started.get() || walkActive || follow!=null; }
	/** Syncs mover custody when an external engine effect (e.g. Stumble/Stagger/OpenAerial/Pulled/SimpleRoot) invokes PlayerController.onStopMove() directly without abortMove(). */
	public synchronized void onExternalStopMove() {
		if(internalStopMove)return;
		if(traced())trace("external onStopMove from "+caller(6));
		started.set(false);
		setInMove(false);
		follow=null;
		revokeWalk(false);
		if(platformPlan!=null) {
			platformPlan.close();platformPlan=null;
			vehicleId=vehiclePartId=0;vehicleX=vehicleY=vehicleZ=0;
		}
		if(heightPlan!=null) {
			heightPlan=null;interruptedHeight=false;setIsJumping(false);
		}
		com.aionemu.gameserver.services.playerbot.PlayerBotFollowIntent.clear(owner);
		com.aionemu.gameserver.services.playerbot.PlayerBotFollowSpeed.close(owner);
		onMovementStopped();
		updateLastMove();
	}
	/** A generation owns one immutable prefix. Refreshes append/trim its bounded
	 * tail without replacing the active edge or acknowledging physical progress. */
	public synchronized boolean publishWalk(long generation,java.util.List<WalkPoint> points,
		java.util.function.BiPredicate<WalkPoint,WalkPoint> safe) {
		return publishWalk(generation,points,safe,true);
	}
	/** Whole-trip routes retry native failures without teaching legacy route memory. */
	public synchronized boolean publishWalk(long generation,java.util.List<WalkPoint> points,
		java.util.function.BiPredicate<WalkPoint,WalkPoint> safe,boolean learnObstructions) {
		if(generation<walkGeneration || points.isEmpty() || failed || !owner.isSpawned() || owner.isDead()
			|| owner.isFlying() || owner.isCasting() || owner.isTrading() || owner.isLooting() || !owner.canPerformMove()
			|| heightPlan!=null || platformPlan!=null)return false;
		for(int i=0;i<points.size();i++) {
			var point=points.get(i);
			if(!Float.isFinite(point.x()) || !Float.isFinite(point.y()) || !Float.isFinite(point.z())
				|| i>0 && point.index()!=points.get(i-1).index()+1)return false;
		}
		boolean fresh=generation>walkGeneration;
		if(fresh)follow=null; // a planned corridor replaces persistent following
		int cursor=0;
		if(!fresh) {
			if(!walkActive || walkBlocked || System.currentTimeMillis()>walkUntil
				|| owner.getWorldId()!=walkWorld || owner.getInstanceId()!=walkInstance)return false;
			while(cursor<points.size() && points.get(cursor).index()<walkCurrent.index())cursor++;
			if(cursor==points.size() || !points.get(cursor).equals(walkCurrent))return false;
		}
		var first=points.get(cursor);
		if(fresh) {
			walkGeneration=generation;walkReached=first.index()-1;walkCurrent=first;walkActive=true;walkBlocked=false;walkLearnsObstructions=learnObstructions;
			com.aionemu.gameserver.services.playerbot.PlayerBotFollowIntent.clear(owner);
		}
		walkAhead.clear();
		double distance=0;var previous=first;
		for(int i=cursor+1;i<points.size() && i<cursor+WALK_POINTS;i++) {
			var point=points.get(i);distance+=PositionUtil.getDistance(previous.x(),previous.y(),previous.z(),point.x(),point.y(),point.z());
			if(distance>Math.max(WALK_METRES,owner.getGameStats().getMovementSpeedFloat()*8))break;
			walkAhead.addLast(point);previous=point;
		}
		walkSafe=java.util.Objects.requireNonNull(safe);walkWorld=owner.getWorldId();walkInstance=owner.getInstanceId();walkUntil=System.currentTimeMillis()+3000;
		if(fresh){walkDirection(first);startMovingToDestination();if(traced())trace("new walk of "+(walkAhead.size()+1)+" points, generation "+generation+" from "+caller(6));}
		return isInMove();
	}
	public synchronized WalkStatus walkStatus() {
		return new WalkStatus(walkGeneration,walkReached,walkCurrent,walkActive && isInMove() && System.currentTimeMillis()<=walkUntil,walkBlocked);
	}
	public synchronized void cancelWalk(long generation) {
		if(generation==walkGeneration && walkActive)abortMove();
	}
	/** Hazard publication does not extend ownership or refresh an abandoned path. */
	public synchronized void walkSafety(long generation,java.util.function.BiPredicate<WalkPoint,WalkPoint> safe) {
		if(generation==walkGeneration && walkActive)walkSafe=java.util.Objects.requireNonNull(safe);
	}
	private void revokeWalk(boolean blocked) {
		walkAhead.clear();walkCurrent=null;walkSafe=null;walkUntil=0;walkActive=false;walkBlocked=blocked;
	}
	private static final long BLOCKED_LOG_COOLDOWN_MS=30_000L;
	private long nextBlockedLogAt;
	private String lastBlockedKey="";
	private int suppressedBlockedLogs;
	/** Rate-limits identical blocked-step reasons per mover so a transient obstacle cannot flood logs. */
	public static boolean shouldLogBlocked(String key,String lastKey,long now,long nextLogAt) {
		return !java.util.Objects.equals(key,lastKey) || now>=nextLogAt;
	}
	/** Marks the current walk as blocked and records where and why, so blocked places can be collected from a live log. */
	private void blockedStep(String why,float x,float y,float z,com.aionemu.gameserver.geoEngine.math.Vector3f ground) {
		walkBlocked=true;
		if(!walkActive)return;
		long now=System.currentTimeMillis();
		String key=owner.getWorldId()+":"+why;
		if(!shouldLogBlocked(key,lastBlockedKey,now,nextBlockedLogAt)){suppressedBlockedLogs++;return;}
		int suppressed=suppressedBlockedLogs;
		suppressedBlockedLogs=0;
		lastBlockedKey=key;
		nextBlockedLogAt=now+BLOCKED_LOG_COOLDOWN_MS;
		log.info("Playerbot blocked step: {} map {} at {} {} {} -> {} {} {} ({}; floor found {}; {}{})",owner.getName(),owner.getWorldId(),owner.getX(),owner.getY(),owner.getZ(),x,y,z,why,
			ground==null?"none":ground.x+" "+ground.y+" "+ground.z,walkLearnsObstructions?"local route":"whole route",suppressed>0?"; "+suppressed+" repeats suppressed":"");
	}
	private void walkDirection(WalkPoint point) {
		byte direction=(byte)Math.floorMod((int)Math.round(Math.toDegrees(Math.atan2(point.y()-owner.getY(),point.x()-owner.getX()))/3),120);
		internalWalkDirection=true;
		try{setNewDirection(point.x(),point.y(),point.z(),direction);}finally{internalWalkDirection=false;}
	}
	private boolean nextWalkPoint(long now) {
		if(!walkActive || now>walkUntil || owner.getWorldId()!=walkWorld || owner.getInstanceId()!=walkInstance
			|| owner.isCasting() || owner.isTrading() || owner.isLooting() || !owner.canPerformMove())return false;
		if(walkCurrent!=null)walkReached=walkCurrent.index();
		if(walkAhead.isEmpty()){walkCurrent=null;walkActive=false;return false;}
		var next=walkAhead.peekFirst();
		var from=new WalkPoint(-1,owner.getX(),owner.getY(),owner.getZ());
		if(walkSafe==null || !walkSafe.test(from,next)){blockedStep(walkSafe==null?"no hazard check for the next corner":"hazard check refused the next corner",next.x(),next.y(),next.z(),null);return false;}
		// Fast endpoint floor + center-body/door check for mesh-proved corridor handoffs instead of full 0.35 m edge re-walks.
		var ground=com.aionemu.gameserver.services.playerbot.PlayerBotGroundNavigation.checkCorridorEdge(owner,owner.getWorldId(),owner.getInstanceId(),
			owner.getX(),owner.getY(),owner.getZ(),next.x(),next.y(),next.z());
		boolean horizontalBlocked=ground==null || !Float.isFinite(ground.x) || !Float.isFinite(ground.y) || !Float.isFinite(ground.z)
			|| Math.hypot(ground.x-next.x(),ground.y-next.y())>.15;
		// Long hillside navmesh edges drift in Z by 2-4 m from real ground; when the continuous
		// tick-free walk reaches the corner XY, scale Z slack with edge length while keeping
		// short edges strict (2 m) and capping long ones (4.5 m) to reject separate storeys.
		double edgeLen=Math.hypot(next.x()-owner.getX(),next.y()-owner.getY());
		double zTolerance=cornerZTolerance(edgeLen,horizontalBlocked,ground!=null?ground.z:Float.NaN,owner.getZ());
		if(horizontalBlocked || Math.abs(ground.z-next.z())>zTolerance){
			if(walkLearnsObstructions && ground!=null && Float.isFinite(ground.x) && Float.isFinite(ground.y) && Float.isFinite(ground.z)){
				com.aionemu.gameserver.services.playerbot.PlayerBotRouteMemory.obstructed(owner.getWorldId(),
					ground.x,ground.y,ground.z,next.x(),next.y());
			}
			blockedStep("game floor does not reach the next corner",next.x(),next.y(),next.z(),ground);return false;
		}
		walkAhead.removeFirst();
		// Prepared corner heights are approximate: walk to the native floor at that
		// XY, while the published point keeps its identity for corridor refreshes.
		walkCurrent=next;walkUntil=now+WALK_LEASE_MS;walkDirection(new WalkPoint(next.index(),next.x(),next.y(),ground.z));setAndSendStartMove(owner);
		if(traced())trace("next corner "+next.index());
		return true;
	}
	private static double cornerZTolerance(double edgeLen,boolean horizontalBlocked,float groundZ,float ownerZ){
		double zTolerance=Math.max(2,Math.min(4.5,edgeLen*.25));
		// On long flat-deck edges (e.g. Sanctum bridge 1864,2079,517.9 -> 1866.8,2103,522.7), a baked
		// overhead arch/deck mesh vertex can sit ~4.8 m above the continuous ground floor; allow up to
		// 5.5 m drift only when the walk stayed flat on the actor's own deck and reached exact corner XY.
		if(!horizontalBlocked && edgeLen>=12.0 && Float.isFinite(groundZ) && Math.abs(groundZ-ownerZ)<=1.0)
			zTolerance=Math.max(zTolerance,5.5);
		return zTolerance;
	}
	/** Pre-broadcasts the next intermediate corner slightly before physical arrival so clients blend smoothly instead of stopping/snapping.
	 * Never marks the corridor blocked if cutting slightly early would clip a tight doorway; normal arrival still handles the exact corner. */
	private boolean tryAdvanceCornerEarly(long now) {
		if(!walkActive || walkAhead.isEmpty() || now>walkUntil || owner.getWorldId()!=walkWorld || owner.getInstanceId()!=walkInstance
			|| owner.isCasting() || owner.isTrading() || owner.isLooting() || !owner.canPerformMove()
			|| com.aionemu.gameserver.services.playerbot.PlayerBotFollowIntent.active(owner))return false;
		var next=walkAhead.peekFirst();
		var from=new WalkPoint(-1,owner.getX(),owner.getY(),owner.getZ());
		if(walkSafe==null || !walkSafe.test(from,next))return false;
		var ground=com.aionemu.gameserver.services.playerbot.PlayerBotGroundNavigation.checkCorridorEdge(owner,owner.getWorldId(),owner.getInstanceId(),
			owner.getX(),owner.getY(),owner.getZ(),next.x(),next.y(),next.z());
		if(ground==null || !Float.isFinite(ground.x) || !Float.isFinite(ground.y) || !Float.isFinite(ground.z)
			|| Math.hypot(ground.x-next.x(),ground.y-next.y())>.15)return false;
		double edgeLen=Math.hypot(next.x()-owner.getX(),next.y()-owner.getY());
		double zTolerance=cornerZTolerance(edgeLen,false,ground.z,owner.getZ());
		if(Math.abs(ground.z-next.z())>zTolerance)return false;
		if(walkCurrent!=null)walkReached=walkCurrent.index();
		walkAhead.removeFirst();
		walkCurrent=next;walkUntil=now+WALK_LEASE_MS;walkDirection(new WalkPoint(next.index(),next.x(),next.y(),ground.z));setAndSendStartMove(owner);
		if(traced())trace("early corner "+next.index());
		return true;
	}
	private com.aionemu.gameserver.services.playerbot.PlayerBotHeightTraversal.Plan heightPlan;
	private int heightWorld,heightInstance;
	private double heightTime;
	private boolean interruptedHeight;
	private com.aionemu.gameserver.services.playerbot.PlayerBotPlatformRide.Plan platformPlan;
	private com.aionemu.gameserver.services.playerbot.PlayerBotPlatformRide.Plan completedPlatform;
	private long lastPlatformPacket;
	private com.aionemu.gameserver.services.playerbot.PlayerBotPlatformRide.State lastPlatformState;
	public synchronized boolean ridingPlatform(){return platformPlan!=null;}
	public synchronized com.aionemu.gameserver.services.playerbot.PlayerBotPlatformRide.Plan completedPlatform(){var plan=completedPlatform;completedPlatform=null;return plan;}
	public synchronized com.aionemu.gameserver.services.playerbot.PlayerBotPlatformRide.Plan platformPlan(){return platformPlan;}
	public synchronized boolean startPlatform(com.aionemu.gameserver.services.playerbot.PlayerBotPlatformRide.Plan plan){
		if(platformPlan!=null)return true;
		if(heightPlan!=null || failed || owner.isDead() || owner.isCasting() || !owner.canPerformMove() || plan==null || !plan.begin(owner))return false;
		abortMove();resetFalling();platformPlan=plan;completedPlatform=null;lastPlatformState=null;lastPlatformPacket=0;updateLastMove();started.set(true);setInMove(true);
		owner.getController().onStartMove();PlayerMoveTaskManager.getInstance().addPlayer(owner);sendPlatformMove();return true;
	}
	public synchronized boolean traversingHeight(){return heightPlan!=null;}
	/** Native glide takes over from a jump/drop, revoking the old gravity plan. */
	public synchronized void onGlideStarted(){
		if(!owner.isInGlidingState() || platformPlan!=null)return;
		heightPlan=null;interruptedHeight=false;setIsJumping(false);abortMove();
	}
	public synchronized boolean startHeightTraversal(com.aionemu.gameserver.services.playerbot.PlayerBotHeightTraversal.Plan plan) {
		if(heightPlan!=null)return true;
		if(plan==null || !plan.valid() || failed && !plan.leap() || !owner.isSpawned() || owner.isDead() || owner.isFlying())return false;
		if(!plan.falling() && (owner.isCasting() || !owner.canPerformMove() || owner.isTrading() || owner.isLooting()))return false;
		if(PositionUtil.getDistance(owner,plan.x(),plan.y(),plan.z())>.3)return false;
		if(!com.aionemu.gameserver.world.geo.GeoService.getInstance().validatePlayerBotHeightLanding(owner.getWorldId(),owner.getInstanceId(),plan))return false;
		abortMove();
		if(plan.leap())failed=false; // A leap is how a mover boxed in by geometry gets out.
		heightPlan=plan;heightTime=0;restartFalling(plan.z());interruptedHeight=false;heightWorld=owner.getWorldId();heightInstance=owner.getInstanceId();
		byte jumpHeading=(byte)Math.floorMod((int)Math.round(Math.toDegrees(Math.atan2(plan.endY()-plan.y(),plan.endX()-plan.x()))/3),120);
		setNewDirection(plan.endX(),plan.endY(),plan.endZ(),jumpHeading);
		updateLastMove();started.set(true);setInMove(true);setIsJumping(plan.launch()>0);
		owner.getController().onStartMove();
		if(plan.launch()>0)com.aionemu.gameserver.utils.PacketSendUtility.broadcastToSightedPlayers(owner,
			new com.aionemu.gameserver.network.aion.serverpackets.SM_EMOTION(owner,com.aionemu.gameserver.model.EmotionType.JUMP));
		sendHeightMove();PlayerMoveTaskManager.getInstance().addPlayer(owner);return true;
	}
	public PlayerBotMoveController(Player owner) { super(owner); }
	public boolean hasFailed() { return failed; }

	/** A successful native arena port replaces the failed movement origin. */
	public synchronized void arenaRepositioned() {
		if (owner.isPlayerBot() && owner.isSpawned() && !owner.isDead()) {
			abortMove();
			failed = false;
		}
	}

	/** Only the final direct follow edge is mutable. A detour's indexed corners
	 * remain immutable, and refreshing a target never extends its AI-owned lease. */
	public synchronized boolean refreshFollowDestination(float x,float y,float z,byte direction) {
		if(!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)
			|| !isInMove() || failed || owner.isDead() || owner.isCasting() || !owner.canPerformMove()
			|| heightPlan!=null || platformPlan!=null)return false;
		if(walkActive) {
			if(walkCurrent==null || !walkAhead.isEmpty() || System.currentTimeMillis()>walkUntil)return false;
			var next=new WalkPoint(walkCurrent.index(),x,y,z);
			if(walkSafe==null || !walkSafe.test(new WalkPoint(-1,owner.getX(),owner.getY(),owner.getZ()),next))return false;
			walkCurrent=next;walkDirection(next);
		} else setNewDirection(x,y,z,direction);
		return true;
	}

	@Override
	public synchronized void setNewDirection(float x, float y, float z) {
		// External commands revoke the corridor; internal edge advancement keeps
		// its generation and monotonic acknowledgment cursor.
		if(!internalWalkDirection && walkActive)revokeWalk(false);
		if(!internalWalkDirection)follow=null;
		super.setNewDirection(x, y, z);
		// Headless intent replaces the client's move request, not its position sample.
		// Forced fear/confusion travel must not start voluntary combat modifiers.
		var effects = owner.getEffectController();
		if (effects != null && (effects.isUnderFear() || effects.isConfused())) onMovementStopped();
		else updateMovementModifierDirection();
	}

	private float requestedMovementSpeed() {
		MovementModifierDirection direction = PositionUtil.getDistance(owner.getX(), owner.getY(), targetDestX, targetDestY) < MOVE_CHECK_OFFSET
			? MovementModifierDirection.NONE : calculateDirection(PositionUtil.getHeadingTowards(owner.getX(), owner.getY(), targetDestX, targetDestY), heading);
		return com.aionemu.gameserver.utils.stats.StatFunctions.adjustSpeedByMovementModifier(direction, owner.getGameStats().getMovementSpeedFloat());
	}

	@Override
	public synchronized void startMovingToDestination() {
		if (failed || !owner.canPerformMove() || owner.isCasting()) return;
		if (started.compareAndSet(false, true)) {
			updateLastMove();
			if (owner.getController() != null) owner.getController().onStartMove();
			setInMove(true);
			com.aionemu.gameserver.services.playerbot.PlayerBotFollowSpeed.update(owner,targetDestX,targetDestY,targetDestZ);
			setAndSendStartMove(owner);
			PlayerMoveTaskManager.getInstance().addPlayer(owner);
		} else if (com.aionemu.gameserver.services.playerbot.PlayerBotFormation.sendUpdate(owner)) {
			com.aionemu.gameserver.services.playerbot.PlayerBotFollowSpeed.update(owner,targetDestX,targetDestY,targetDestZ);
			setAndSendStartMove(owner);
		}
	}

	@Override
	public synchronized void moveToDestination() {
		try { moveStep(); }
		catch (RuntimeException e) {
			if(platformPlan!=null)platformPlan.close();platformPlan=null;
			heightPlan=null;setIsJumping(false);
			// A headless player's failure must not abort the shared human movement task.
			failed = true; started.set(false);
			PlayerMoveTaskManager.getInstance().removePlayer(owner);
			log.error("Companion {} movement failed; its session will dismiss and save", owner.getObjectId(), e);
			try { super.abortMove(); } catch (RuntimeException stopError) { e.addSuppressed(stopError); }
		}
	}

	private void moveStep() {
		if(platformPlan!=null){platformStep();return;}
		if(heightPlan!=null){heightStep();return;}
		if(follow!=null){followStep();return;}
		// Removal from the shared scheduler does not revoke its current snapshot.
		// A queued step after stop/cast must not emit native movement callbacks:
		// PlayerController.onStopMove and skill movement observers cancel casts.
		if (failed || !started.get() || !isInMove()) return;
		if(owner.isCasting()) {
			if(walkActive){
				revokeWalk(false);com.aionemu.gameserver.services.playerbot.PlayerBotFollowIntent.clear(owner);
				// Retire movement without PlayerController.onStopMove, whose native
				// observer would cancel the cast that just took ownership.
				super.abortMove();
			}
			return;
		}
		if (!owner.isSpawned() || owner.isDead() || !owner.canPerformMove()) {
			abortMove();
			return;
		}
		long now=System.currentTimeMillis(),elapsed=Math.max(0,Math.min(1000,now-lastMoveUpdate));
		if(now-lastTrace>=1000 && traced()){lastTrace=now;trace("server step");}
		com.aionemu.gameserver.services.playerbot.PlayerBotFollowIntent.refresh(owner);
		com.aionemu.gameserver.services.playerbot.PlayerBotFollowSpeed.update(owner,targetDestX,targetDestY,targetDestZ);
		lastMoveUpdate=now-elapsed;
		if (owner.isFlying()) {
			// A moving leader may refresh the destination after the AI's original
			// proof. Validate this actual airborne body step against fresh geometry.
			double distance=PositionUtil.getDistance(owner,targetDestX,targetDestY,targetDestZ);
			double fraction=distance<.001?0:Math.min(1,requestedMovementSpeed()*elapsed/1000.0/distance);
			var from=new com.aionemu.gameserver.geoEngine.math.Vector3f(owner.getX(),owner.getY(),owner.getZ());
			var to=new com.aionemu.gameserver.geoEngine.math.Vector3f(owner.getX()+(float)((targetDestX-owner.getX())*fraction),
				owner.getY()+(float)((targetDestY-owner.getY())*fraction),owner.getZ()+(float)((targetDestZ-owner.getZ())*fraction));
			if(!com.aionemu.gameserver.world.geo.GeoService.getInstance().validatePlayerBotHeightSegment(owner.getWorldId(),owner.getInstanceId(),from,to)){abortMove();return;}
			if(!com.aionemu.gameserver.services.playerbot.PlayerBotRoadDuty.permitRoadStep(owner,to.x,to.y,to.z)){abortMove();return;}
			super.moveToDestination();
		}
		else {groundStep(now,elapsed);return;}
		updateKnownList(now);owner.getController().onMove();
		if(PositionUtil.getDistance(owner,targetDestX,targetDestY,targetDestZ)<.3
			&& !com.aionemu.gameserver.services.playerbot.PlayerBotFollowIntent.active(owner))abortMove();
	}

	/** Spend one time allowance across a bounded corridor, never bank time for a
	 * later burst. Every corner keeps its own speed, floor and fresh safety proof. */
	private void groundStep(long now,long elapsed) {
		double remaining=elapsed/1000.;
		for(int edges=0;edges<8;edges++) {
			if(!started.get() || !isInMove())return;
			if(owner.isCasting() || owner.isTrading() || owner.isLooting() || !owner.canPerformMove()) {abortMove();return;}
			if(walkActive && (now>walkUntil || owner.getWorldId()!=walkWorld || owner.getInstanceId()!=walkInstance)) {abortMove();return;}
			double distance=Math.hypot(targetDestX-owner.getX(),targetDestY-owner.getY());
			if(walkActive && (walkSafe==null || !walkSafe.test(new WalkPoint(-1,owner.getX(),owner.getY(),owner.getZ()),walkCurrent))) {
				blockedStep(walkSafe==null?"no hazard check for the current corner":"hazard check refused the current corner",targetDestX,targetDestY,targetDestZ,null);abortMove();return;
			}
			if(distance<.01) {
				var ground=com.aionemu.gameserver.services.playerbot.PlayerBotWater.walk(owner,
					owner.getWorldId(),owner.getInstanceId(),owner.getX(),owner.getY(),owner.getZ(),owner.getX(),owner.getY(),targetDestZ);
				if(ground!=null && Float.isFinite(ground.z) && ground.z<owner.getZ()-1.25f){startSupportedFall();return;}
				if(ground==null || !Float.isFinite(ground.z) || Math.abs(ground.z-targetDestZ)>.75) {blockedStep("floor height at the corner differs from the route",targetDestX,targetDestY,targetDestZ,ground);abortMove();return;}
				if(Math.abs(ground.z-owner.getZ())>.01f){com.aionemu.gameserver.world.World.getInstance().updatePosition(owner,ground.x,ground.y,ground.z,heading,false);owner.getKnownList().update();owner.getController().onMove();}
				if(com.aionemu.gameserver.services.playerbot.PlayerBotFollowIntent.active(owner)){updateLastMove();return;}
				if(!nextWalkPoint(now)){abortMove();return;}
				continue;
			}
			if(remaining<=0){updateLastMove();return;}
			float speed=requestedMovementSpeed();
			if(!Float.isFinite(speed) || speed<=0){updateLastMove();return;}
			// Multi-corner corridors can leave less than a millimetre of this tick (e.g. exact 12 m mesh strides at 6 or 12 m/s).
			// Discard that residual time before float rounding creates a false blocked step and blacklists the corridor arc.
			if(speed*remaining<.001){updateLastMove();return;}
			double fraction=Math.min(1,speed*remaining/distance);
			float x=owner.getX()+(float)((targetDestX-owner.getX())*fraction);
			float y=owner.getY()+(float)((targetDestY-owner.getY())*fraction);
			if(Math.hypot(x-owner.getX(),y-owner.getY())<.001){updateLastMove();return;}
			var ground=walkActive
				? com.aionemu.gameserver.services.playerbot.PlayerBotGroundNavigation.walkCorridor(owner,
					owner.getWorldId(),owner.getInstanceId(),owner.getX(),owner.getY(),owner.getZ(),x,y,targetDestZ)
				: com.aionemu.gameserver.services.playerbot.PlayerBotWater.walk(owner,
					owner.getWorldId(),owner.getInstanceId(),owner.getX(),owner.getY(),owner.getZ(),x,y,targetDestZ);
			if(ground==null || !Float.isFinite(ground.x) || !Float.isFinite(ground.y) || !Float.isFinite(ground.z)){
				if(!walkActive || walkLearnsObstructions)com.aionemu.gameserver.services.playerbot.PlayerBotRouteMemory.obstructed(owner.getWorldId(),owner.getX(),owner.getY(),owner.getZ(),x,y);
				blockedStep("game finds no floor for the step",x,y,targetDestZ,ground);abortMove();return;
			}
			if(steepDrop(ground)){startSupportedFall();return;}
			double covered=Math.hypot(ground.x-owner.getX(),ground.y-owner.getY());
			if(covered<.001){
				if(Math.abs(ground.z-owner.getZ())>.3f){com.aionemu.gameserver.world.World.getInstance().updatePosition(owner,ground.x,ground.y,ground.z,heading,false);updateKnownList(now);owner.getController().onMove();}
				// On steep stair crests or small edge lips where a tiny remaining corner step drops sharply,
				// transition cleanly to supported gravity fall instead of aborting as a blocked step.
				if(targetDestZ<owner.getZ()-0.35f) {
					var fall=com.aionemu.gameserver.world.geo.GeoService.getInstance().findPlayerBotFall(
						owner.getWorldId(),owner.getInstanceId(),owner.getX(),owner.getY(),owner.getZ());
					if(fall!=null && startHeightTraversal(fall))return;
				}
				if(!walkActive || walkLearnsObstructions)com.aionemu.gameserver.services.playerbot.PlayerBotRouteMemory.obstructed(owner.getWorldId(),owner.getX(),owner.getY(),owner.getZ(),x,y);
				blockedStep("step made no progress",x,y,targetDestZ,ground);abortMove();return;
			}
			if(!com.aionemu.gameserver.services.playerbot.PlayerBotRoadDuty.permitRoadStep(owner,ground.x,ground.y,ground.z)){blockedStep("road duty refused the step",ground.x,ground.y,ground.z,ground);abortMove();return;}
			long generation=walkGeneration;boolean owned=walkActive;
			com.aionemu.gameserver.world.World.getInstance().updatePosition(owner,ground.x,ground.y,ground.z,heading,false);
			remaining=Math.max(0,remaining-covered/speed);updateLastMove();
			if(walkActive)walkUntil=now+WALK_LEASE_MS; // physical progress renews corridor custody
			updateKnownList(now);owner.getController().onMove();
			// A native observer may change casting, movement or the command itself.
			if(owner.isCasting() || !isInMove() || !started.get() || generation!=walkGeneration || owned && !walkActive)return;
			double remDist=Math.hypot(targetDestX-owner.getX(),targetDestY-owner.getY());
			if(walkActive && !walkAhead.isEmpty() && remDist<=Math.min(1.5,Math.max(0.25,speed*0.15)) && tryAdvanceCornerEarly(now)) {
				if(remaining>0)continue;
				return;
			}
			if(fraction<1 || remDist>=.01)return;
			if(Math.abs(targetDestZ-owner.getZ())>2){blockedStep("reached the corner at a different height",targetDestX,targetDestY,targetDestZ,null);abortMove();return;}
			if(com.aionemu.gameserver.services.playerbot.PlayerBotFollowIntent.active(owner))return;
			if(!nextWalkPoint(now)){abortMove();return;}
		}
		updateLastMove(); // fixed edge cap discards excess time, never a future catch-up burst
	}

	/** Persistent following: steer toward the source's live sample, stop at the
	 * slot without detaching, and resume when the leader moves again. The ground
	 * probe of every step keeps the native floor/slope/wall rules. */
	private void followStep() {
		long now=System.currentTimeMillis(),elapsed=Math.max(0,Math.min(1000,now-lastMoveUpdate));
		if(failed || !owner.isSpawned() || owner.isDead() || owner.isFlying()){follow=null;abortMove();return;}
		// Native actions keep custody; the session decides when to interrupt them.
		if(owner.isCasting() || owner.isTrading() || owner.isLooting() || !owner.canPerformMove()
			|| owner.isInState(com.aionemu.gameserver.model.gameobjects.state.CreatureState.RESTING)
			|| owner.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ITEM_USE)
			|| owner.getController().hasScheduledTask(com.aionemu.gameserver.model.TaskId.ACTION_ITEM_NPC)
			|| owner.getInteractionTask()!=null && owner.getInteractionTask().isInProgress()){holdFollow();return;}
		var step=follow.steer(now);
		if(step==null || !Float.isFinite(step.x()) || !Float.isFinite(step.y()) || !Float.isFinite(step.z())
			|| Math.hypot(step.x()-owner.getX(),step.y()-owner.getY())<.05){holdFollow();return;}
		boolean changed=Math.hypot(step.x()-targetDestX,step.y()-targetDestY)>.5 || Math.abs(step.z()-targetDestZ)>1;
		byte direction=(byte)Math.floorMod((int)Math.round(Math.toDegrees(Math.atan2(step.y()-owner.getY(),step.x()-owner.getX()))/3),120);
		internalWalkDirection=true;
		try{setNewDirection(step.x(),step.y(),step.z(),direction);}finally{internalWalkDirection=false;}
		// Speed is published after the start packet marks the actor moving: before it, the speed packet carried the
		// natural speed while the server moved at catch-up speed, so clients drew companions lagging, then jumping on.
		if(!started.get() || !isInMove()) {
			started.set(true);owner.getController().onStartMove();setAndSendStartMove(owner);followPacket=now;
		} else if((changed || now-followPacket>=1000) && com.aionemu.gameserver.services.playerbot.PlayerBotFormation.sendUpdate(owner)) {
			setAndSendStartMove(owner);followPacket=now;
		}
		com.aionemu.gameserver.services.playerbot.PlayerBotFollowSpeed.update(owner,step.x(),step.y(),step.z());
		float speed=requestedMovementSpeed();
		double distance=Math.hypot(step.x()-owner.getX(),step.y()-owner.getY());
		if(elapsed<=0 || !Float.isFinite(speed) || speed<=0){updateLastMove();return;}
		double fraction=Math.min(1,speed*elapsed/1000.0/distance);
		float x=owner.getX()+(float)((step.x()-owner.getX())*fraction),y=owner.getY()+(float)((step.y()-owner.getY())*fraction);
		var ground=resolveFollowGround(step,x,y,fraction);
		boolean blocked=ground==null || !Float.isFinite(ground.x) || !Float.isFinite(ground.y) || !Float.isFinite(ground.z);
		if(!blocked && steepDrop(ground)){startSupportedFall();return;}
		if(!blocked && Math.hypot(ground.x-owner.getX(),ground.y-owner.getY())<.001){
			if(Math.abs(ground.z-owner.getZ())>.3f){com.aionemu.gameserver.world.World.getInstance().updatePosition(owner,ground.x,ground.y,ground.z,heading,false);updateKnownList(now);owner.getController().onMove();}
			blocked=true;
		}
		if(!blocked && !com.aionemu.gameserver.services.playerbot.PlayerBotRoadDuty.permitRoadStep(owner,ground.x,ground.y,ground.z))blocked=true;
		if(blocked){
			follow.blocked(now);
			// Immediately try local Detour corner steering before emitting a stop packet (avoids 700 ms corner freezes).
			var alt=follow.steer(now);
			if(alt!=null && Float.isFinite(alt.x()) && Float.isFinite(alt.y()) && Float.isFinite(alt.z())
				&& Math.hypot(alt.x()-owner.getX(),alt.y()-owner.getY())>=.05) {
				byte altDir=(byte)Math.floorMod((int)Math.round(Math.toDegrees(Math.atan2(alt.y()-owner.getY(),alt.x()-owner.getX()))/3),120);
				internalWalkDirection=true;
				try{setNewDirection(alt.x(),alt.y(),alt.z(),altDir);}finally{internalWalkDirection=false;}
				setAndSendStartMove(owner);followPacket=now;
				double altDist=Math.hypot(alt.x()-owner.getX(),alt.y()-owner.getY());
				double altFrac=Math.min(1,speed*elapsed/1000.0/altDist);
				float ax=owner.getX()+(float)((alt.x()-owner.getX())*altFrac),ay=owner.getY()+(float)((alt.y()-owner.getY())*altFrac);
				var altGround=resolveFollowGround(alt,ax,ay,altFrac);
				if(altGround!=null && Float.isFinite(altGround.x) && Float.isFinite(altGround.y) && Float.isFinite(altGround.z)
					&& !steepDrop(altGround) && Math.hypot(altGround.x-owner.getX(),altGround.y-owner.getY())>=.001
					&& com.aionemu.gameserver.services.playerbot.PlayerBotRoadDuty.permitRoadStep(owner,altGround.x,altGround.y,altGround.z)) {
					com.aionemu.gameserver.world.World.getInstance().updatePosition(owner,altGround.x,altGround.y,altGround.z,heading,false);
					updateLastMove();updateKnownList(now);owner.getController().onMove();
					return;
				}
			}
			holdFollow();return;
		}
		com.aionemu.gameserver.world.World.getInstance().updatePosition(owner,ground.x,ground.y,ground.z,heading,false);
		updateLastMove();updateKnownList(now);owner.getController().onMove();
	}
	/** Reuses a straight segment already proved water-safe by FollowMotion.steer() on this tick, falling back to full corridor checks otherwise. */
	private com.aionemu.gameserver.geoEngine.math.Vector3f resolveFollowGround(FollowStep step,float x,float y,double fraction) {
		if(step.proved()) {
			if(fraction>=1.0)return new com.aionemu.gameserver.geoEngine.math.Vector3f(step.x(),step.y(),step.z());
			double horiz=Math.hypot(x-owner.getX(),y-owner.getY());
			float top=Math.max(owner.getZ(),step.z())+1.0f,bottom=Math.min(owner.getZ(),step.z())-1.5f;
			float floor=com.aionemu.gameserver.world.geo.GeoService.getInstance()
				.playerBotStaticFloor(owner.getWorldId(),owner.getInstanceId(),x,y,top,bottom);
			if(Float.isFinite(floor) && floor>=step.minZ() && Math.abs(floor-owner.getZ())<=horiz+0.35f) {
				return new com.aionemu.gameserver.geoEngine.math.Vector3f(x,y,floor);
			}
		}
		return com.aionemu.gameserver.services.playerbot.PlayerBotGroundNavigation.walkCorridor(owner,
			owner.getWorldId(),owner.getInstanceId(),owner.getX(),owner.getY(),owner.getZ(),x,y,step.z());
	}
	/** Stop walking but keep the follow source and its movement-task slot. */
	private void holdFollow() {
		if(started.get() || isInMove()) {
			started.set(false);setAndSendStopMove(owner);onMovementStopped();
			com.aionemu.gameserver.services.playerbot.PlayerBotFollowSpeed.close(owner);
			// The native stop hook cancels casts; a cast that took over keeps custody.
			if(!owner.isCasting()) {
				internalStopMove=true;
				try{owner.getController().onStopMove();}finally{internalStopMove=false;}
			}
			if(follow!=null)PlayerMoveTaskManager.getInstance().addPlayer(owner);
		}
		updateLastMove();
	}

	@Override
	public synchronized void abortMove() {
		if(traced())trace((walkBlocked?"abort (step blocked)":"abort")+" from "+caller(6));
		follow=null;
		revokeWalk(walkBlocked);
		if(platformPlan!=null && platformPlan.onboard() && owner.isSpawned() && !owner.isDead()){
			// A command or cast cannot leave the actor suspended off its moving floor.
			platformPlan.interrupt();PlayerMoveTaskManager.getInstance().addPlayer(owner);return;
		}
		if(platformPlan!=null)platformPlan.close();platformPlan=null;
		if(heightPlan!=null && (heightTime>0 || heightPlan.falling()) && owner.isSpawned() && !owner.isDead() && owner.getWorldId()==heightWorld && owner.getInstanceId()==heightInstance) {
			// A command/cast cannot freeze a headless actor above a floor. Stop horizontal intent and finish gravity.
			// Once horizontal intent has been shed, repeated stop requests must not
			// restart a vertical fall from rest on every decision tick.
			if(!heightPlan.falling())interruptedHeight=true;
			PlayerMoveTaskManager.getInstance().addPlayer(owner);
			return;
		}
		heightPlan=null;setIsJumping(false);
		if (com.aionemu.gameserver.services.playerbot.PlayerBotRecall.recalling(owner)) failed = false;
		com.aionemu.gameserver.services.playerbot.PlayerBotFollowIntent.clear(owner);
		boolean wasMoving = isInMove();
		if (wasMoving || started.get()) super.abortMove();
		com.aionemu.gameserver.services.playerbot.PlayerBotFollowSpeed.close(owner);
		if (wasMoving) {
			internalStopMove=true;
			try{owner.getController().onStopMove();}finally{internalStopMove=false;}
		}
	}
	/** A walked step that descends more than its own slope allows is a fall. Stairs walked
	 * in one long step (lag, catch-up speed) drop with their horizontal distance and are not. */
	private boolean steepDrop(com.aionemu.gameserver.geoEngine.math.Vector3f ground) {
		return owner.getZ()-ground.z>1.25f+1.75f*(float)Math.hypot(ground.x-owner.getX(),ground.y-owner.getY());
	}
	private void startSupportedFall() {
		// Ground probes may recover an inherited airborne origin, but that lower
		// floor is not an instantaneous walking position. Keep physical custody
		// in the same gravity mover used after an interrupted jump/platform ride.
		var fall=com.aionemu.gameserver.world.geo.GeoService.getInstance().findPlayerBotFall(
			owner.getWorldId(),owner.getInstanceId(),owner.getX(),owner.getY(),owner.getZ());
		if(fall==null || !startHeightTraversal(fall))abortMove();
	}
	private void sendPlatformMove(){
		if(platformPlan==null)return;
		long now=System.currentTimeMillis();var state=platformPlan.state();
		if(state==com.aionemu.gameserver.services.playerbot.PlayerBotPlatformRide.State.RIDING && lastPlatformState==state && now-lastPlatformPacket<1000)return;
		lastPlatformState=state;lastPlatformPacket=now;
		setNewDirection(owner.getX(),owner.getY(),owner.getZ(),heading);
		movementMask=(byte)(MovementMask.POSITION|MovementMask.MANUAL|MovementMask.ABSOLUTE);
		if(platformPlan.onboard()){
			movementMask|=MovementMask.VEHICLE;vehicleId=platformPlan.entityId();vehiclePartId=platformPlan.wirePart();
			if(state==com.aionemu.gameserver.services.playerbot.PlayerBotPlatformRide.State.RIDING)movementMask=MovementMask.VEHICLE;
			double[] local=platformPlan.local();vehicleX=(float)local[0];vehicleY=(float)local[1];vehicleZ=(float)local[2];
		}
		com.aionemu.gameserver.utils.PacketSendUtility.broadcastToSightedPlayers(owner,new com.aionemu.gameserver.network.aion.serverpackets.SM_MOVE(owner));
	}
	private void platformStep(){
		var plan=platformPlan;
		if(!plan.valid(owner)){plan.close();platformPlan=null;completedPlatform=plan;abortMove();return;}
		var step=plan.advance(owner);
		if(step.state()==com.aionemu.gameserver.services.playerbot.PlayerBotPlatformRide.State.FAILED){
			platformPlan=null;completedPlatform=plan;abortMove();
			// Failed boarding stays on its supported origin; failed carry must run
			// the existing supported gravity path rather than inventing a landing.
			var fall=com.aionemu.gameserver.world.geo.GeoService.getInstance().findPlayerBotFall(owner.getWorldId(),owner.getInstanceId(),owner.getX(),owner.getY(),owner.getZ());
			if(fall!=null){if(!startHeightTraversal(fall))failed=true;}
			else if(!Float.isFinite(com.aionemu.gameserver.world.geo.GeoService.getInstance().playerBotStaticFloor(owner.getWorldId(),owner.getInstanceId(),owner.getX(),owner.getY(),owner.getZ())))failed=true;
			return;
		}
		boolean changed=PositionUtil.getDistance(owner,step.x(),step.y(),step.z())>.001;
		if(changed){com.aionemu.gameserver.world.World.getInstance().updatePosition(owner,step.x(),step.y(),step.z(),heading,false);updateKnownList(System.currentTimeMillis());owner.getController().onMove();}
		restartFalling(owner.getZ());updateLastMove();sendPlatformMove();
		if(step.state()==com.aionemu.gameserver.services.playerbot.PlayerBotPlatformRide.State.COMPLETE){platformPlan=null;completedPlatform=plan;vehicleId=vehiclePartId=0;vehicleX=vehicleY=vehicleZ=0;abortMove();}
	}
	private void sendHeightMove() {
		// S_MOVE_NEW has no duration/ballistic payload: ABSOLUTE installs a
		// client destination, not a timed sample of this server-owned arc.
		// Native IMMEDIATE revokes that old destination and consumes current XYZ.
		// Stream the actual collision-checked pose; do not let client walking
		// prediction pull a descending actor back toward a ledge waypoint.
		movementMask=MovementMask.IMMEDIATE;
		com.aionemu.gameserver.utils.PacketSendUtility.broadcastToSightedPlayers(owner,new com.aionemu.gameserver.network.aion.serverpackets.SM_MOVE(owner));
	}
	private boolean retainHeightStep(com.aionemu.gameserver.services.playerbot.PlayerBotHeightTraversal.Plan plan) {
		if(heightPlan!=plan)return false;
		if(owner.isSpawned() && !owner.isDead() && !owner.isFlying() && owner.getWorldId()==heightWorld && owner.getInstanceId()==heightInstance)return true;
		heightPlan=null;abortMove();return false;
	}
	private void heightStep() {
		if(!owner.isSpawned() || owner.isDead() || owner.isFlying() || owner.getWorldId()!=heightWorld || owner.getInstanceId()!=heightInstance) {
			heightPlan=null;abortMove();return;
		}
		var geo=com.aionemu.gameserver.world.geo.GeoService.getInstance();
		float currentSpeed=requestedMovementSpeed();
		if(heightPlan.horizontalSpeed()>currentSpeed+.05)interruptedHeight=true;
		// A leap's path crosses rock on purpose: gravity from inside it has no safe floor to fall to.
		if(!heightPlan.leap() && (interruptedHeight || (!owner.canPerformMove() || owner.isCasting())
			&& (heightPlan.launch()>0 || heightPlan.endX()!=heightPlan.x() || heightPlan.endY()!=heightPlan.y()))) {
			var fall=geo.findPlayerBotFall(heightWorld,heightInstance,owner.getX(),owner.getY(),owner.getZ());
			if(fall!=null){if(!heightPlan.descending(heightTime))restartFalling(owner.getZ());heightPlan=fall;heightTime=0;}
			else if(heightTime==0){heightPlan=null;abortMove();return;}
			interruptedHeight=false;
		}
		double elapsed=Math.max(0,Math.min(200,System.currentTimeMillis()-lastMoveUpdate))/1000.0;
		double nextTime=Math.min(heightPlan.seconds(),heightTime+elapsed);
		var previous=new com.aionemu.gameserver.geoEngine.math.Vector3f(owner.getX(),owner.getY(),owner.getZ());
		var next=heightPlan.at(nextTime);
		boolean clear=true;
		int samples=heightPlan.leap()?0:Math.max(1,(int)Math.ceil(previous.distance(next)/.2));
		for(int i=1;i<=samples;i++) {
			var sample=heightPlan.at(heightTime+(nextTime-heightTime)*i/samples);
			boolean takeoff=com.aionemu.gameserver.services.playerbot.PlayerBotHeightTraversal.isTakeoffStep(heightPlan,previous,sample);
			if(!geo.validatePlayerBotHeightSegment(heightWorld,heightInstance,previous,sample,takeoff)){clear=false;break;}
			previous=sample;
		}
		if(!clear || nextTime>=heightPlan.seconds() && !geo.validatePlayerBotHeightLanding(heightWorld,heightInstance,heightPlan)) {
			var fall=geo.findPlayerBotFall(heightWorld,heightInstance,owner.getX(),owner.getY(),owner.getZ());
			if(fall!=null){if(!heightPlan.descending(heightTime))restartFalling(owner.getZ());heightPlan=fall;heightTime=0;updateLastMove();return;}
			// Dynamic geometry blocks all descent. Leave the physical actor in place and report a real failed mover.
			heightPlan=null;failed=true;abortMove();return;
		}
		var activePlan=heightPlan;
		if(!activePlan.descending(heightTime) && activePlan.descending(nextTime))
			restartFalling(activePlan.z()+activePlan.launch()*activePlan.launch()/(2*com.aionemu.gameserver.services.playerbot.PlayerBotHeightTraversal.GRAVITY));
		if(activePlan.descending(heightTime))updateFalling(owner.getZ());
		// Native fall damage/observers can synchronously kill, transfer or stop
		// the actor. Such a callback owns the outcome, not this queued sample.
		if(!retainHeightStep(activePlan))return;
		com.aionemu.gameserver.world.World.getInstance().updatePosition(owner,next.x,next.y,next.z,heading,false);
		heightTime=nextTime;updateLastMove();updateKnownList(System.currentTimeMillis());owner.getController().onMove();
		if(!retainHeightStep(activePlan))return;
		if(nextTime>=heightPlan.seconds()) {
			stopFalling(next.z);heightPlan=null;setIsJumping(false);abortMove();
		}else sendHeightMove();
	}
}
