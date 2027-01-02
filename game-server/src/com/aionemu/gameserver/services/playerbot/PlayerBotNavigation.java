package com.aionemu.gameserver.services.playerbot;

import java.util.ArrayDeque;
import java.util.Deque;

import com.aionemu.gameserver.geoEngine.collision.IgnoreProperties;
import com.aionemu.gameserver.geoEngine.math.Vector3f;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.StaticDoor;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.templates.staticdoor.StaticDoorState;
import com.aionemu.gameserver.services.StaticDoorService;
import com.aionemu.gameserver.utils.PositionUtil;
import com.aionemu.gameserver.world.geo.GeoService;
import com.aionemu.gameserver.configs.main.PlayerBotConfig;

/** Prepared ground corridors and owner breadcrumbs; native geometry proves every movement edge. */
final class PlayerBotNavigation {
	record Point(float x, float y, float z) {}
	enum Intent { TRAVEL, TRACK, FOLLOW, FOLLOW_TRAIL, EVADE }
	static boolean wholeRouteEnabled(boolean configured,boolean independentWorld,Intent intent){return configured && independentWorld && intent==Intent.TRAVEL;}
	private final Creature bot;
	private final boolean worldMovement;
	private final Deque<Point> trail = new ArrayDeque<>();
	private Point lastOwner;
	private final Deque<Point> route = new ArrayDeque<>();
	private Point routeGoal;
	private volatile PlayerBotRouteSearch routeSearch;
	private final PlayerBotMeshJourney meshJourney=new PlayerBotMeshJourney();
	private PlayerBotWholeRoute wholeRoute;
	private boolean wholeRouteHandling;
	private Point progressWaypoint;
	private double closestWaypointDistance;
	private volatile long searchProgress;
	private double closestGoalDistance;
	private long lastProgress, nextSearch;
	private long pausedAt;
	private Point observedPosition;
	private int observedWorld,observedInstance;
	private long physicalProgressAt;
	private long nextRaksangDoorCheck;
	private volatile int routeWorld, routeInstance;
	private static final PlayerBotNavigationBudget TERRAIN = new PlayerBotNavigationBudget(
		PlayerBotConfig.TERRAIN_BUDGET_MS,PlayerBotConfig.TERRAIN_SLICE_MS,PlayerBotConfig.TERRAIN_WORKERS);
	private static final PlayerBotNavigationBudget COMPANION_TERRAIN = new PlayerBotNavigationBudget(
		PlayerBotConfig.COMPANION_TERRAIN_BUDGET_MS,PlayerBotConfig.TERRAIN_SLICE_MS,PlayerBotConfig.COMPANION_TERRAIN_WORKERS);
	private final PlayerBotNavigationBudget terrain;
	private final PlayerBotMeshRoute.Admission meshAdmission;
	private boolean partialRoute,lookahead;
	private int continuationFailures;
	private long nextContinuation;
	private boolean continuationUnavailable;
	private final Object searchToken = new Object();
	private final Object heightSearchToken = new Object();
	private final Object localSearchToken = new Object();
	private final Object approachSearchToken = new Object();
	private final Object waterSearchToken = new Object();
	private final Object roadSearchToken = new Object();
	private final Object leapSearchToken = new Object();
	private final PlayerBotLedgeLeap.Stall ledgeStall=new PlayerBotLedgeLeap.Stall();
	private PlayerBotLedgeLeap.Search leapSearch;
	private PlayerBotLedgeLeap.Tier leapTier=PlayerBotLedgeLeap.Tier.NONE;
	private long nextLeapSearch,lastLeapAt,noClimbUntil;
	private Point lastLeapGoal;
	private boolean abandonGoal,goalLost,lost;
	private final PlayerBotLedgeLeap.Budget leapBudget=new PlayerBotLedgeLeap.Budget();
	private static final long LEAP_RETRY_MS=1000,GOAL_RETRY_MS=60000;
	private static final java.util.concurrent.atomic.AtomicLong LEAP_LOG=new java.util.concurrent.atomic.AtomicLong(),NO_LANDING_LOG=new java.util.concurrent.atomic.AtomicLong(),PACING_LOG=new java.util.concurrent.atomic.AtomicLong();
	static long pacingEvents(){return PACING_LOG.get();}
	private final PlayerBotMotionWatch motionWatch=new PlayerBotMotionWatch();
	private Point localOrigin,localGoal,localBest,approachTargetPoint,approachDestination,approachFallback,approachExhaustedPos;
	private boolean approachFallbackNearSide;
	private double approachFallbackDist;
	private java.util.List<PlayerBotHazards.Area> localHazards;
	private double localScore;
	private int localCursor,localLimit,approachCursor,heightCursor;
	private PlayerBotHeightTraversal.Search heightSearch;
	private PlayerBotHeightTraversal.Search preparedJumpSearch;
	private PlayerBotRoadNetwork.Jump preparedJump;
	private Point preparedJumpOrigin;
	private float preparedJumpSpeed;
	private static final int[] HEIGHT_DIRECTIONS={0,30,-30,60,-60,90,-90,135,-135,180};
	private static final int ASCENDING_HEIGHT_DIRECTIONS=7; // 0, +-30, +-60, +-90 deg for flanking ledges when climbing
	private static final float[] HEIGHT_REACHES={2,3,4,6,8};
	private Creature approachTarget;
	private float approachRange;
	private long approachSelected;
	private long nextMove;
	private long nextHeightSearch;
	private Point publishedGoal,publishedDestination;
	private Point roadProbeGoal,roadProbeNext;
	private int roadProbeWorld,roadProbeInstance;
	private boolean roadProbeDone,roadProbeAccepted;
	private record RoadWaypoint(Point point,long index) {}
	private final Deque<RoadWaypoint> roadWaypoints=new ArrayDeque<>();
	private long walkGeneration=1,routeHeadIndex;
	private boolean walkRouteOwned;
	private Point recordingStart,recordingGoal;
	private java.util.List<com.aionemu.gameserver.controllers.movement.PlayerBotMoveController.WalkPoint> recordingPoints=java.util.List.of();
	private final java.util.List<Point> recordingReached=new java.util.ArrayList<>();
	private int recordingCursor;
	private Point followTrailTail;
	private Intent routeIntent;
	private long intentUntil;
	private int publishedWorld,publishedInstance;
	private int worldId, instanceId;
	private volatile String status = "ready";
	private PlayerBotAnimatedLinks.Ride queuedPlatform;
	private Point platformQueuePoint;
	private int platformQueueRank=-2;
	private long nextPlatformQueueProbe,nextPlatformBoardProbe,platformQueueProgressAt;
	private double platformQueueDistance=Double.POSITIVE_INFINITY;
	private int platformQueueFailures;
	private PlayerBotAnimatedLinks.Ride blockedPlatform;
	private int blockedPlatformWorld,blockedPlatformInstance;
	private long blockedPlatformUntil;
	private boolean transportCongested;
	private boolean routeFailure;
	private boolean groundRouteUnavailable;
	private Point blockedFollowOrigin,blockedFollowGoal;
	private long nextDirectFollowProbe;
	private boolean followArrived;
	boolean atFollowPosition(){return followArrived;}
	/** Result of the immediately preceding move call, not a cached geometry verdict. */
	boolean routeFailed(){return routeFailure;}
	boolean atWholeRouteEnd(Point goal){return PlayerBotConfig.NAVIGATION_WHOLE_ROUTE && wholeRoute!=null && wholeRoute.terminal(goal);}
	void failWholeRouteInteraction(Point goal){
		if(PlayerBotConfig.NAVIGATION_WHOLE_ROUTE && wholeRoute!=null && wholeRoute.interactionFailed(goal)){routeFailure=true;status=wholeRoute.status();}
	}
	boolean takeGoalLost(){boolean value=goalLost;goalLost=false;return value;}
	boolean takeLost(){boolean value=lost;lost=false;return value;}
	void clearRouteFailure(){routeFailure=false;}
	private java.util.List<PlayerBotHazards.Area> hazards = java.util.List.of();
	boolean safeSkillPath(Point from,Point to) { return !waitingForTransport() && PlayerBotHazards.safePath(from,to,hazards); }

	PlayerBotNavigation(Creature bot) { this(bot,bot.getMaster() instanceof Player player && (!player.isWorldBot() || player.getPlayerBotOwnerId()!=0)); }
	PlayerBotNavigation(Creature bot,boolean companion) {
		this.bot=bot;terrain=PlayerBotConfig.NAVIGATION_INDEPENDENT?PlayerBotNavigationBudget.independent(PlayerBotConfig.TERRAIN_SLICE_MS):companion?COMPANION_TERRAIN:TERRAIN;
		worldMovement=!companion && bot instanceof Player player && player.isWorldBot();
		meshAdmission=companion?PlayerBotMeshRoute.companionAdmission():PlayerBotMeshRoute.admission();
	}
	boolean waitingForSearchTurn() {
		if (!bot.isSpawned() || bot.isDead() || bot.isCasting() || !bot.canPerformMove() || bot.isFlying()) {
			cancelTicket(searchToken);cancelTicket(heightSearchToken);cancelTicket(localSearchToken);cancelTicket(approachSearchToken);cancelTicket(roadSearchToken);return false;
		}
		boolean turn=PlayerBotConfig.NAVIGATION_WHOLE_ROUTE && wholeRoute!=null && wholeRoute.nominated()
			|| terrain.nominated(searchToken) || terrain.nominated(heightSearchToken) || terrain.nominated(localSearchToken) || terrain.nominated(approachSearchToken) || terrain.nominated(roadSearchToken);
		if (turn && (routeWorld!=bot.getWorldId() || routeInstance!=bot.getInstanceId())) { cancelTicket(searchToken);cancelTicket(heightSearchToken);cancelTicket(localSearchToken);cancelTicket(approachSearchToken);cancelTicket(roadSearchToken);return false; }
		return turn;
	}
	void hazards(java.util.List<PlayerBotHazards.Area> areas) {
		hazards=java.util.List.copyOf(areas);
		if(bot.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController mover){
			var plan=mover.platformPlan();if(plan!=null)plan.hazards(hazards);
			var safety=hazards;
			mover.walkSafety(walkGeneration,(from,to)->PlayerBotHazards.safePath(new Point(from.x(),from.y(),from.z()),new Point(to.x(),to.y(),to.z()),safety));
		}
	}
	private void clearRoute() {
		cancelTicket(roadSearchToken);roadWaypoints.clear();
		if(bot.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController mover)mover.cancelWalk(walkGeneration);
		walkGeneration++;routeHeadIndex=0;walkRouteOwned=false;followTrailTail=null;route.clear();publishedDestination=null;
		recordingStart=recordingGoal=null;recordingPoints=java.util.List.of();recordingReached.clear();recordingCursor=0;
	}
	/** Only mover acknowledgments consume a published corridor. Repeated spatial
	 * coordinates cannot acknowledge another generation or a later visit. */
	private void syncWalk() {
		if(PlayerBotConfig.NAVIGATION_WHOLE_ROUTE && wholeRoute!=null && wholeRoute.ownsWalk())return;
		if(!(bot.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController mover))return;
		var state=mover.walkStatus();if(state.generation()!=walkGeneration)return;
		// Only acknowledged native movement teaches a reusable directed path.
		while(recordingStart!=null && recordingCursor<recordingPoints.size() && recordingPoints.get(recordingCursor).index()<=state.reachedIndex()) {
			var reached=recordingPoints.get(recordingCursor++);recordingReached.add(new Point(reached.x(),reached.y(),reached.z()));
			PlayerBotRouteMemory.remember(bot.getWorldId(),recordingStart,recordingGoal,recordingReached);
		}
		if(walkRouteOwned)while(!route.isEmpty() && routeHeadIndex<=state.reachedIndex()){
			Point reached=route.removeFirst();routeHeadIndex++;
			if(routeWorld==bot.getWorldId() && routeInstance==bot.getInstanceId())meshJourney.observe(reached);
		}
		publishedDestination=state.active() && state.current()!=null?new Point(state.current().x(),state.current().y(),state.current().z()):null;
		if(state.blocked()) {
			roadProbeDone=false;
			if(PlayerBotConfig.NAVIGATION_MEMORY_FIRST)meshJourney.obstructed(new Point(bot.getX(),bot.getY(),bot.getZ()));
			cancelTicket(searchToken);clearSearch();lookahead=partialRoute=false;localOrigin=null;clearRoute();nextSearch=0;
		}
	}
	private java.util.List<com.aionemu.gameserver.controllers.movement.PlayerBotMoveController.WalkPoint> walkPoints() {
		var points=new java.util.ArrayList<com.aionemu.gameserver.controllers.movement.PlayerBotMoveController.WalkPoint>();
		long index=routeHeadIndex;
		for(Point point:route){points.add(new com.aionemu.gameserver.controllers.movement.PlayerBotMoveController.WalkPoint(index++,point.x(),point.y(),point.z()));if(points.size()==com.aionemu.gameserver.controllers.movement.PlayerBotMoveController.WALK_POINTS)break;}
		return points;
	}
	private boolean summonMoving() {
		return bot.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotSummonMoveController mover
			&& !mover.hasFailed() && mover.isInMove() && publishedDestination != null
			&& publishedWorld == bot.getWorldId() && publishedInstance == bot.getInstanceId();
	}
	private boolean refreshWalk() {
		if(summonMoving())return true;
		if(!(bot.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController mover))return false;
		synchronized(mover) {
			var state=mover.walkStatus();if(state.generation()!=walkGeneration || !state.active() || state.current()==null)return false;
			var points=walkRouteOwned?walkPoints():java.util.List.of(state.current());
			var safety=hazards;
			return mover.publishWalk(walkGeneration,points,(from,to)->PlayerBotHazards.safePath(new Point(from.x(),from.y(),from.z()),new Point(to.x(),to.y(),to.z()),safety));
		}
	}
	/** An idle arbitration may retain already admitted motion, but cannot renew
	 * its three-second lease, revive a failed corridor or keep a search nominated. */
	boolean retainCurrent(){
		if(bot.isCasting() || bot instanceof Player player && (player.isTrading() || player.isLooting()) || bot.isDead() || !bot.canPerformMove())return false;
		if(summonMoving() && !route.isEmpty())return true;
		if(!(bot.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController mover))return false;
		var state=mover.walkStatus();return state.generation()==walkGeneration && state.active() && !state.blocked();
	}
	boolean planningRoute(){return PlayerBotConfig.NAVIGATION_WHOLE_ROUTE && wholeRoute!=null && wholeRoute.planning() || routeSearch!=null && routeSearch.pending();}
	boolean travelling(){
		long now=System.currentTimeMillis();
		return routeGoal!=null && bot.isSpawned() && !bot.isDead() && now<=intentUntil
			&& PositionUtil.getDistance(bot,routeGoal.x(),routeGoal.y(),routeGoal.z())>1.6
			&& (retainCurrent() || routeProgressing(now) || waitingForTransport() || localOrigin!=null || pausedAt!=0 && now-pausedAt<3000);
	}
	boolean waitingForTerrainWork(){return PlayerBotConfig.NAVIGATION_WHOLE_ROUTE && wholeRoute!=null && wholeRoute.waiting() || !terrain.independent() && (terrain.waiting(searchToken) || terrain.waiting(heightSearchToken)
		|| terrain.waiting(localSearchToken) || terrain.waiting(approachSearchToken) || terrain.waiting(roadSearchToken));}
	boolean waitingForTransport(){return queuedPlatform!=null || bot.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController mover && mover.ridingPlatform();}
	boolean transportCongested(){return transportCongested;}
	boolean routeProgressing(long now){return planningRoute() && (terrain.waiting(searchToken) || now-searchProgress<30000);}
	private void cancelTicket(Object token){
		terrain.cancel(token);
		if(token==heightSearchToken){heightSearch=null;preparedJumpSearch=null;preparedJump=null;preparedJumpOrigin=null;}
	}
	private PlayerBotNavigationBudget.Priority terrainPriority(double distance) {
		if(terrain==COMPANION_TERRAIN)return PlayerBotNavigationBudget.Priority.CONTROLLED;
		return distance<=30 ? PlayerBotNavigationBudget.Priority.NEAR : PlayerBotNavigationBudget.Priority.WORLD;
	}
	private void planRoute(Point start,Point goal,boolean ahead,long now) {
		cancelTicket(heightSearchToken);
		clearSearch();
		routeSearch=new PlayerBotRouteSearch(bot.getWorldId(),start,goal,bot.getWorldMapInstance().getParent().getWorldSize(),4096,PlayerBotConfig.TERRAIN_SEGMENT_METRES,meshJourney,meshAdmission,worldMovement,PlayerBotWater.minimumZ(bot));
		routeSearch.hazards(hazards);
		if(PlayerBotRouteSearch.recentlyUnreachable(bot.getWorldId(),start,goal))routeSearch.refuse("route recently unreachable from here; choosing another");
		lookahead=ahead;searchProgress=now;
		if(routeSearch.pending())terrain.request(searchToken,terrainPriority(PositionUtil.getDistance(bot,goal.x(),goal.y(),goal.z())));
	}
	private boolean beginGroundRoute(Point origin,Point goal,double distance,long now) {
		if(now<nextSearch){routeFailure=true;status="ground route unavailable; awaiting retry";stopMovement();return false;}
		cancelTicket(heightSearchToken);
		// A single vertical support probe; it does not wait for the shared quota.
		Vector3f supported=PlayerBotConfig.NAVIGATION_MEMORY_FIRST?null:PlayerBotWater.walk(bot,bot.getWorldId(),bot.getInstanceId(),origin.x(),origin.y(),origin.z(),origin.x(),origin.y(),goal.z());
		Point start=supported==null?origin:new Point(supported.x,supported.y,supported.z);
		cancelTicket(localSearchToken);localOrigin=null;
		planRoute(start,goal,false,now);
		if(routeSearch.pending()){status="planning supported ground route";holdOrCoast(goal);return true;}
		status=routeSearch.reason();clearSearch();groundRouteUnavailable=true;nextSearch=now+3000;routeFailure=true;stopMovement();return false;
	}
	private Point trackingGoal(Point requested,Intent intent,long now) {
		if((intent!=Intent.TRACK && intent!=Intent.FOLLOW) || routeIntent!=intent || routeGoal==null || routeWorld!=bot.getWorldId() || routeInstance!=bot.getInstanceId()
			|| Math.abs(requested.z()-routeGoal.z())>(intent==Intent.FOLLOW?2:.75)
			|| Math.hypot(requested.x()-routeGoal.x(),requested.y()-routeGoal.y())>PlayerBotConfig.TERRAIN_SEGMENT_METRES)return requested;
		// Finish one funded calculation/current proved edge while a moving target
		// shifts within the walking horizon. Rebind at the next edge, never discard
		// the search every quarter metre or claim arrival at the target's new pose.
		if(walkRouteOwned && routeHeadIndex>0)return requested;
		// A moving leader must not cancel the queued short ground proof every
		// 100 ms. Retain that request's age/turn, then track the fresh slot after
		// the native mover starts. Combat TRACK requests retain their old rules.
		if(planningRoute() || terrain.waiting(heightSearchToken) || intent==Intent.FOLLOW && terrain.waiting(localSearchToken) || retainCurrent()
			|| !walkRouteOwned && !route.isEmpty() && publishedDestination==null)return routeGoal;
		return requested;
	}
	boolean progressing(long now){return physicalProgressAt!=0 && now-physicalProgressAt<4000;}
	private void clearSearch(){var previous=routeSearch;routeSearch=null;if(previous!=null)previous.close();}
	private boolean retainingPublishedMove(Point goal,long now) {
		return publishedGoal!=null && publishedDestination!=null && bot.getMoveController().isInMove()
			&& publishedWorld==bot.getWorldId() && publishedInstance==bot.getInstanceId()
			&& PositionUtil.getDistance(publishedGoal.x(),publishedGoal.y(),publishedGoal.z(),goal.x(),goal.y(),goal.z())<.25
			&& (retainCurrent() || PositionUtil.getDistance(bot,publishedDestination.x(),publishedDestination.y(),publishedDestination.z())>.75)
			&& now-lastProgress<4000
			&& (meshJourney.awaitsTransition(publishedDestination)
				|| !meshJourney.awaitsTransition(publishedDestination) && !handoverDue(walkRouteOwned,route.size(),PositionUtil.getDistance(publishedDestination.x(),publishedDestination.y(),publishedDestination.z(),goal.x(),goal.y(),goal.z()),
				Math.hypot(publishedDestination.x()-bot.getX(),publishedDestination.y()-bot.getY()),bot.getGameStats().getMovementSpeedFloat()))
			&& PlayerBotHazards.safePath(new Point(bot.getX(),bot.getY(),bot.getZ()),publishedDestination,hazards);
	}
	/** Owner, 9 Nov: a walk was published 6-12 m at a time and the mover stopped at the end of each piece, so bots
	 * stopped and started every few metres and clients drew them snapping back. Plan the next piece while a few
	 * metres of this one remain; only the real destination, or a corridor with more corners ahead, is walked out. */
	static boolean handoverDue(boolean routeOwned,int routeSize,double destinationToGoal,double left,float speed) {
		if(routeOwned && routeSize>1)return false;
		if(destinationToGoal<.75)return false;
		return left<handoverMetres(speed);
	}
	static double handoverMetres(float speed){return Math.max(1.5,Math.min(4,speed*.6));}
	static final double SAME_JOURNEY_METRES=6,SAME_JOURNEY_FINISH_METRES=3;
	/** A walk or chase to within a few metres of the spot this bot is already heading for keeps that journey; only the
	 * last few metres follow the newest request exactly. Lifts, follows, roads and evasion keep their own handling. */
	static boolean sameJourney(Intent current,Intent requested,Point routeGoal,Point requestedGoal,double botToRouteGoal) {
		// Only a chase and a walk mixing: chases keep trackingGoal, and one walk changing its goal is a real new goal.
		if(current==null || routeGoal==null || requestedGoal==null || current==requested)return false;
		if((current!=Intent.TRACK && current!=Intent.TRAVEL) || (requested!=Intent.TRACK && requested!=Intent.TRAVEL))return false;
		return Math.hypot(requestedGoal.x()-routeGoal.x(),requestedGoal.y()-routeGoal.y())<=SAME_JOURNEY_METRES
			&& Math.abs(requestedGoal.z()-routeGoal.z())<=2 && botToRouteGoal>SAME_JOURNEY_FINISH_METRES;
	}
	/** Owner, 9 Nov: bots halted for every route search, so a walker that handed over its last few metres stopped dead,
	 * waited for the planner and set off again. A walk already heading for this goal now finishes while the route is
	 * worked out; a walk the other way, an unsafe one or one that is all but done still stops as before. */
	static boolean coastWhilePlanning(boolean inMove,double left,double botToGoal,double destinationToGoal,boolean safe) {
		return inMove && safe && left>COAST_MIN_LEFT && destinationToGoal<botToGoal-COAST_MIN_GAIN;
	}
	static final double COAST_MIN_LEFT=.75,COAST_MIN_GAIN=.5,COAST_MOVED_METRES=.5;
	private void holdOrCoast(Point goal) {
		if(publishedDestination!=null && publishedWorld==bot.getWorldId() && publishedInstance==bot.getInstanceId()
			&& coastWhilePlanning(bot.getMoveController().isInMove(),
				PositionUtil.getDistance(bot,publishedDestination.x(),publishedDestination.y(),publishedDestination.z()),
				PositionUtil.getDistance(bot,goal.x(),goal.y(),goal.z()),
				PositionUtil.getDistance(publishedDestination.x(),publishedDestination.y(),publishedDestination.z(),goal.x(),goal.y(),goal.z()),
				PlayerBotHazards.safePath(new Point(bot.getX(),bot.getY(),bot.getZ()),publishedDestination,hazards))) {
			status="walking on while planning the route";return;
		}
		stopMovement();
	}
	/** How many leading corners of a route planned from {@code start} a bot standing at {@code at} has already passed:
	 * a corner is passed once the bot is as near the next corner as that corner is. The last corner is always kept,
	 * and nothing is dropped unless the bot really moved while the route was planned. */
	static int passedCorners(Point start,Point at,java.util.List<Point> corners) {
		if(start==null || corners.size()<2 || PositionUtil.getDistance(start.x(),start.y(),start.z(),at.x(),at.y(),at.z())<COAST_MOVED_METRES)return 0;
		int passed=0;
		while(passed<corners.size()-1) {
			Point corner=corners.get(passed),next=corners.get(passed+1);
			if(PositionUtil.getDistance(at.x(),at.y(),at.z(),next.x(),next.y(),next.z())>PositionUtil.getDistance(corner.x(),corner.y(),corner.z(),next.x(),next.y(),next.z()))break;
			passed++;
		}
		return passed;
	}
	private void dropPassedCorners(Point planned) {
		Point at=new Point(bot.getX(),bot.getY(),bot.getZ());
		int passed=passedCorners(planned,at,new java.util.ArrayList<>(route));
		// Skipping a corner must not cut through a wall or a hazard the corner went around.
		while(passed>0) {
			Point next=new java.util.ArrayList<>(route).get(passed);
			if(PlayerBotHazards.safePath(at,next,hazards) && !Boolean.TRUE.equals(PlayerBotMeshRoute.lineBlocked(bot.getWorldId(),at,next)))break;
			passed--;
		}
		for(int i=0;i<passed;i++){meshJourney.observe(route.removeFirst());routeHeadIndex++;}
	}
	/** A supported jump or drop is for a height change, or a gap straight ahead. Walking already failed here, so a
	 * hop on the same floor off to the side is only a sidestep that the next turn reverses (the "bouncing" of 9 Nov). */
	static boolean usefulHop(int offset,float startZ,float endZ,double before,double after) {
		if(Math.abs(endZ-startZ)>.75f)return true;
		return Math.abs(offset)<=30 && before-after>=1;
	}
	private void prefetchAhead(Point goal,long now) {
		if(!partialRoute || route.isEmpty() || routeSearch!=null)return;
		if(worldMovement && (continuationUnavailable || now<nextContinuation))return;
		if(meshJourney.awaitsTransition(route.peekLast()))return;
		// Begin future work while a complete walking horizon remains, not only
		// at the last two points. Keep at most the configured horizon plus the
		// mover's normal two-second lookahead; do not resolve an entire world trip.
		double distance=0;Point previous=new Point(bot.getX(),bot.getY(),bot.getZ());
		for(Point point:route){distance+=PositionUtil.getDistance(previous.x(),previous.y(),previous.z(),point.x(),point.y(),point.z());previous=point;}
		if(distance<=PlayerBotConfig.TERRAIN_SEGMENT_METRES+Math.max(6,bot.getGameStats().getMovementSpeedFloat()*2))
			planRoute(route.peekLast(),goal,true,now);
	}
	private boolean ownsPendingMove(Point goal) {
		if(!bot.isSpawned() || bot.isFlying() || routeGoal==null
			|| PositionUtil.getDistance(routeGoal.x(),routeGoal.y(),routeGoal.z(),goal.x(),goal.y(),goal.z())>.25)return false;
		if(meshJourney.boarding(new Point(bot.getX(),bot.getY(),bot.getZ()))!=null)return true;
		if(routeSearch!=null && routeSearch.pending() && routeSearch.targets(goal) && terrain.waiting(searchToken))return true;
		if(localOrigin==null || localGoal==null || !localOrigin.equals(new Point(bot.getX(),bot.getY(),bot.getZ()))
			|| !hazards.equals(localHazards))return false;
		return localCursor<localLimit && terrain.waiting(localSearchToken) || heightCursor<(localGoal.z()<bot.getZ()-.3f?HEIGHT_DIRECTIONS.length:ASCENDING_HEIGHT_DIRECTIONS)*HEIGHT_REACHES.length && terrain.waiting(heightSearchToken);
	}
	boolean escapeHazards() {
		var enemies = new java.util.ArrayList<Point>();
		var allies = new java.util.ArrayList<Point>();
		if (bot.getKnownList() != null) {
			bot.getKnownList().forEachObject(o -> {
				if (!(o instanceof com.aionemu.gameserver.model.gameobjects.Creature c) || c == bot || c.isDead() || !c.isSpawned()) return;
				if (!com.aionemu.gameserver.utils.PositionUtil.isInRange(bot, c, 24)) return;
				if (bot.isEnemy(c) && enemies.size() < 12) enemies.add(new Point(c.getX(), c.getY(), c.getZ()));
				else if (c instanceof Player p && p.getRace() == bot.getRace() && allies.size() < 8
					&& (!(bot instanceof Player bp) || !com.aionemu.gameserver.services.DuelService.getInstance().isDueling(bp)))
					allies.add(new Point(p.getX(), p.getY(), p.getZ()));
			});
		}
		Point destination = PlayerBotHazards.escape(new Point(bot.getX(), bot.getY(), bot.getZ()), hazards, bot.getHeading(), enemies, allies);
		return destination != null && move(destination.x(), destination.y(), destination.z(),false,Intent.EVADE);
	}

	void record(Player owner) {
		if (owner.isFlying() || bot.isFlying()) { trail.clear(); lastOwner = null; return; }
		if (worldId != owner.getWorldId() || instanceId != owner.getInstanceId()) {
			trail.clear();
			lastOwner = null;
			worldId = owner.getWorldId();
			instanceId = owner.getInstanceId();
		}
		if (lastOwner == null || PositionUtil.getDistance(owner, lastOwner.x(), lastOwner.y(), lastOwner.z()) > .75) {
			lastOwner = new Point(owner.getX(), owner.getY(), owner.getZ());
			trail.addLast(lastOwner);
			while (trail.size() > 512) trail.removeFirst();
		}
	}

	boolean follow(Player owner, int formationSlot) {
		followArrived=false;
		if(!PlayerBotConfig.NAVIGATION_WHOLE_ROUTE || wholeRoute==null || !wholeRoute.ownsWalk())syncWalk();
		PlayerBotFormation.following(owner, (Player)bot, formationSlot);
		Point formation = PlayerBotFormation.destination(owner, (Player)bot, formationSlot);
		// Companion pursuit is not a world journey. A complete native connection
		// to the owner/slot supersedes old trail, road and boarding proposals.
		Boolean pursuit=directCompanionFollow(owner,formationSlot,formation);
		if(pursuit!=null)return pursuit;
		// Equivalent to keeping WoW's existing MoveFollow generator: renew the
		// admitted direct edge, not a new journey for every moving-leader sample.
		synchronized(bot.getMoveController()) {
			if(PlayerBotFollowIntent.active((Player)bot) && PlayerBotFollowIntent.refresh((Player)bot)
				&& (bot.isFlying() || refreshWalk())) {
				intentUntil=System.currentTimeMillis()+3000;
				PlayerBotFollowIntent.bind(owner,(Player)bot,formationSlot,formation,hazards,!walkRouteOwned);
				return true;
			}
		}
		if (bot.isFlying()) {
			// Airborne follow uses the leader's altitude, never a ground breadcrumb.
			if (!PlayerBotFormation.needsFollow(owner,(Player)bot,formation)) { stop(); followArrived=true; return false; }
			boolean moved=move(formation.x(),formation.y(),formation.z(),false,Intent.FOLLOW);
			if(moved)PlayerBotFollowIntent.bind(owner,(Player)bot,formationSlot,formation,hazards,!walkRouteOwned);
			return moved;
		}
		PlayerBotNavigationTrail.consume(trail, new Point(bot.getX(),bot.getY(),bot.getZ()));
		if (!PlayerBotFormation.needsFollow(owner,(Player)bot,formation)) {
			stop();
			followArrived=true;
			return false;
		}
		Point destination=PlayerBotNavigationTrail.target(trail,new Point(bot.getX(),bot.getY(),bot.getZ()),formation,
			GeoService.getInstance().canSee(bot,formation.x(),formation.y(),formation.z(),com.aionemu.gameserver.geoEngine.collision.IgnoreProperties.ANY_RACE));
		// A ground breadcrumb above a drop is no longer the leader's destination.
		// Sight to the lower floor can be occluded by the very lip we must leave;
		// navigation, rather than LOS to an old upper breadcrumb, earns that route.
		if(owner.getZ()<bot.getZ()-1.75f && PositionUtil.getDistance(bot,owner)>20 && Math.hypot(owner.getX()-bot.getX(),owner.getY()-bot.getY())<=40)
			destination=new Point(owner.getX(),owner.getY(),owner.getZ());
		boolean trailTarget=destination!=formation;
		if (trailTarget && followTrailTail != null && routeIntent == Intent.FOLLOW_TRAIL && walkRouteOwned) {
			followTrailTail = PlayerBotNavigationTrail.append(route, trail, followTrailTail,
				Math.max(6,bot.getGameStats().getMovementSpeedFloat()*2));
			if (refreshWalk()) {
				intentUntil=System.currentTimeMillis()+3000;
				PlayerBotFollowIntent.bind(owner,(Player)bot,formationSlot,destination,hazards,false);
				status="following continuous owner footsteps";
				return true;
			}
		}
		boolean moved=move(destination.x(), destination.y(), destination.z(),false,trailTarget?Intent.FOLLOW_TRAIL:Intent.FOLLOW);
		// A funded turn may have proved the earlier leader sample. Classify the
		// final edge against that actual published goal, then let the persistent
		// follow controller refresh it toward the current formation. Detour corners
		// still fail the final-edge check and remain immutable.
		if(moved)PlayerBotFollowIntent.bind(owner,(Player)bot,formationSlot,publishedGoal==null?formation:publishedGoal,hazards,!trailTarget && !walkRouteOwned);
		return moved;
	}

	private boolean controlledFollow() {
		return bot instanceof Player player && player.isPlayerBot() && player.getPlayerBotOwnerId()!=0;
	}
	/** Session may hand an obsolete trip back to Follow only from real static
	 * support and a proved walking connection. No moving-floor implementation changes. */
	boolean resumeCompanionFollow(Player owner,int slot) {
		synchronized(bot.getMoveController()) {
			Point formation=PlayerBotFormation.destination(owner,(Player)bot,slot);
			Boolean result=directCompanionFollow(owner,slot,formation);
			return result!=null;
		}
	}
	private Boolean directCompanionFollow(Player owner,int slot,Point formation) {
		if(!(bot instanceof Player player) || player==owner || !controlledFollow()
			|| player.getPlayerBotOwnerId()!=owner.getObjectId() || !PlayerBotTeams.same(owner,player)
			|| !owner.isOnline() || !owner.isSpawned() || owner.isDead() || !player.isSpawned() || player.isDead()
			|| owner.getWorldId()!=player.getWorldId() || owner.getInstanceId()!=player.getInstanceId()
			|| owner.isFlying() || player.isFlying() || player.isCasting() || !player.canPerformMove()
			|| player.isTrading() || player.isLooting()
			|| !(player.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController mover)
			|| mover.traversingHeight())return null;
		var geo=GeoService.getInstance();
		var ride=mover.platformPlan();
		if(ride!=null && !Float.isFinite(geo.playerBotStaticFloor(player.getWorldId(),player.getInstanceId(),player.getX(),player.getY(),player.getZ())))return null;
		if(ride==null && PlayerBotFormation.needsFollow(owner,player,formation)
			&& PlayerBotFollowIntent.active(player) && PlayerBotFollowIntent.refresh(player) && refreshWalk()) {
			intentUntil=System.currentTimeMillis()+3000;
			PlayerBotFollowIntent.bind(owner,player,slot,formation,hazards,true);
			status="pursuing owner directly";return true;
		}
		long now=System.currentTimeMillis();Point origin=new Point(player.getX(),player.getY(),player.getZ());
		if(now<nextDirectFollowProbe && origin.equals(blockedFollowOrigin) && formation.equals(blockedFollowGoal))return null;
		Point goal;
		{
			// Ordinary companion steering must not queue behind world path searches.
			// These two bounded native walking probes are not graph/path expansion;
			// the physical mover still proves every actual step. Obstructed fallback
			// retains the existing measured planning budget and its queued turn.
			// A role slot behind furniture is a preference. Clip it from the
			// leader's actual floor rather than climbing toward a guessed slot Z.
			Vector3f slotGround=PlayerBotWater.walk(bot,player.getWorldId(),player.getInstanceId(),owner.getX(),owner.getY(),owner.getZ(),formation.x(),formation.y(),formation.z());
			goal=slotGround!=null && Float.isFinite(slotGround.x) && Float.isFinite(slotGround.y) && Float.isFinite(slotGround.z)
				?new Point(slotGround.x,slotGround.y,slotGround.z):new Point(owner.getX(),owner.getY(),owner.getZ());
			Vector3f reached=PlayerBotWater.walk(bot,player.getWorldId(),player.getInstanceId(),origin.x(),origin.y(),origin.z(),goal.x(),goal.y(),goal.z());
			if(reached==null || !Float.isFinite(reached.z) || Math.hypot(reached.x-goal.x(),reached.y-goal.y())>.15
				|| Math.abs(reached.z-goal.z())>.75 || !PlayerBotHazards.safePath(origin,goal,hazards)) {
				blockedFollowOrigin=origin;blockedFollowGoal=formation;nextDirectFollowProbe=now+1000;return null;
			}
		}
		cancelTicket(localSearchToken);
		localOrigin=null;
		// Re-proving a clipped slot must not stop/start the mover every AI turn.
		// Refresh only a single direct edge, never bend an existing detour corner.
		if(ride==null && queuedPlatform==null && routeIntent==Intent.FOLLOW && !walkRouteOwned
			&& PlayerBotFormation.needsFollow(owner,player,goal)
			&& mover.refreshFollowDestination(goal.x(),goal.y(),goal.z(),player.getHeading()) && refreshWalk()) {
			publishedGoal=publishedDestination=routeGoal=goal;lastProgress=now;intentUntil=now+3000;
			PlayerBotFormation.following(owner,player,slot);PlayerBotFollowIntent.bind(owner,player,slot,goal,hazards,true);
			status="pursuing owner directly";return true;
		}
		// A native ground connection, not visual proximity, admits this handoff.
		// An airborne passenger retains physical carry until a ground exit exists.
		if(ride!=null){ride.close();mover.abortMove();mover.completedPlatform();}
		if(queuedPlatform!=null)leavePlatformQueue(player);
		cancelTicket(searchToken);cancelTicket(heightSearchToken);cancelTicket(approachSearchToken);
		clearSearch();meshJourney.close();partialRoute=lookahead=groundRouteUnavailable=routeFailure=false;
		clearRoute();routeIntent=Intent.FOLLOW;routeGoal=goal;routeWorld=player.getWorldId();routeInstance=player.getInstanceId();
		publishedGoal=goal;lastProgress=now;intentUntil=now+3000;nextSearch=0;nextMove=0;
		if(!PlayerBotFormation.needsFollow(owner,player,goal)){stop();followArrived=true;status="at companion position";return false;}
		var safety=hazards;
		if(!mover.publishWalk(walkGeneration,java.util.List.of(new com.aionemu.gameserver.controllers.movement.PlayerBotMoveController.WalkPoint(0,goal.x(),goal.y(),goal.z())),
			(from,to)->PlayerBotHazards.safePath(new Point(from.x(),from.y(),from.z()),new Point(to.x(),to.y(),to.z()),safety)))return null;
		publishedDestination=goal;publishedWorld=player.getWorldId();publishedInstance=player.getInstanceId();
		PlayerBotFormation.following(owner,player,slot);PlayerBotFollowIntent.bind(owner,player,slot,goal,hazards,true);
		status="pursuing owner directly";return true;
	}

	/** Summon follow using recorded master footsteps and FOLLOW Z-tolerance instead of rigid TRACK. */
	boolean followMaster(Player master, float stopRange) {
		if (bot.isCasting() || !bot.canPerformMove() || bot.isDead()) { cancelTicket(approachSearchToken); return false; }
		if (routeWorld != bot.getWorldId() || routeInstance != bot.getInstanceId()) { stop(); routeWorld = bot.getWorldId(); routeInstance = bot.getInstanceId(); }
		record(master);
		Point here = new Point(bot.getX(), bot.getY(), bot.getZ());
		PlayerBotNavigationTrail.consume(trail, here);
		boolean visible = GeoService.getInstance().canSee(bot, master);
		if (PositionUtil.isInRange(bot, master, stopRange, false) && visible) {
			stop();
			return false;
		}
		Point masterPos = new Point(master.getX(), master.getY(), master.getZ());
		if (bot.isFlying()) return move(masterPos.x(), masterPos.y(), masterPos.z(), false, Intent.FOLLOW);
		Point destination = PlayerBotNavigationTrail.target(trail, here, masterPos, visible);
		boolean trailTarget = destination != masterPos;
		return move(destination.x(), destination.y(), destination.z(), false, trailTarget ? Intent.FOLLOW_TRAIL : Intent.FOLLOW);
	}

	static double approachTargetDrift(double distanceToTarget) {
		return distanceToTarget>40 ? Math.min(20.0,distanceToTarget*.25) : .5;
	}
	static boolean distantMovingChaseAnchored(float range,boolean perimeterTarget,boolean keepPerimeter,double distanceToTarget) {
		return range<8 && !perimeterTarget && !keepPerimeter && distanceToTarget>40;
	}
	static boolean sameSideOfBulkhead(float botX,float targetX,float candX) {
		if(Math.abs(botX-targetX)<.05f)return true;
		return botX<targetX ? candX<=targetX-.1f : candX>=targetX+.1f;
	}
	static boolean nearSideOfTarget(float botX,float botY,float targetX,float targetY,float candX,float candY) {
		return (candX-targetX)*(botX-targetX)+(candY-targetY)*(botY-targetY)>=0f;
	}
	static boolean betterApproachFallback(boolean currentNearSide,double currentDist,boolean candNearSide,double candDist) {
		if(candNearSide!=currentNearSide)return candNearSide;
		return candDist<currentDist;
	}
	static boolean shouldWalkDirectlyBeforePerimeter(boolean bulkheadTarget,float range,double distToTarget) {
		return distToTarget>Math.max(25.0,range+8.0);
	}
	static boolean shouldRetryPerimeterProbe(boolean exhausted,boolean movedFromExhausted,long elapsedSinceSelectedMs) {
		if(!exhausted)return false;
		return movedFromExhausted && elapsedSinceSelectedMs>=4000 || elapsedSinceSelectedMs>=12000;
	}

	boolean approach(Creature target, float range) {
		if(bot.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController mover && (mover.traversingHeight() || mover.ridingPlatform()))return true;
		if(bot.isCasting() || !bot.canPerformMove() || bot.isDead()){cancelTicket(approachSearchToken);return false;}
		if(routeWorld!=bot.getWorldId() || routeInstance!=bot.getInstanceId()){stop();routeWorld=bot.getWorldId();routeInstance=bot.getInstanceId();}
		boolean visible=GeoService.getInstance().canSee(bot,target);
		if (PositionUtil.isInRange(bot,target,range,false) && visible) {
			stop();
			return false;
		}
		// Predict a moving target 0.35-0.45 s ahead (capped at 3 m, LOS-clamped) and damp long closing moves like WoW ReachCombatTo.
		float chaseX=target.getX(),chaseY=target.getY(),chaseZ=target.getZ();
		var targetMove=target.getMoveController();
		if(targetMove!=null && targetMove.isInMove() && target.getGameStats()!=null) {
			float targetSpeed=target.getGameStats().getMovementSpeedFloat();
			if(Float.isFinite(targetSpeed) && targetSpeed>0.1f) {
				double lead=Math.min(3.0, targetSpeed*0.4);
				double vx=targetMove.getTargetX2()-chaseX,vy=targetMove.getTargetY2()-chaseY,vlen=Math.hypot(vx,vy);
				double dirX,dirY;
				if(vlen>0.1){dirX=vx/vlen;dirY=vy/vlen;}
				else{double rad=target.getHeading()*Math.PI/60;dirX=Math.cos(rad);dirY=Math.sin(rad);}
				float px=chaseX+(float)(dirX*lead),py=chaseY+(float)(dirY*lead);
				if(GeoService.getInstance().canSee(target,px,py,chaseZ,IgnoreProperties.ANY_RACE)){chaseX=px;chaseY=py;}
			}
		}
		float effectiveRange=range;
		double distToGo=PositionUtil.getDistance(bot,chaseX,chaseY,chaseZ)-range;
		if(targetMove!=null && targetMove.isInMove() && distToGo>=6.0 && range<8) {
			effectiveRange=(float)(range+Math.min(3.0,distToGo*0.35));
		}
		var point = PlayerBotCombatPosition.point(bot.getX(),bot.getY(),bot.getZ(),chaseX,chaseY,chaseZ,
			Math.max(.5f,effectiveRange-.35f)+bot.getObjectTemplate().getBoundRadius().getMaxOfFrontAndSide()
				+target.getObjectTemplate().getBoundRadius().getMaxOfFrontAndSide(),
			bot.getHeading(),bot.isFlying());
		if (!visible || !bot.isFlying()) {
			boolean bulkheadTarget=target instanceof Npc npc && PlayerBotDredgion.isBlockingBarrier(npc.getNpcId());
			boolean solidObjective=target instanceof Npc npc && npc.getSpawn()!=null && npc.hasStatic()
				&& (PlayerBotDredgion.value(PlayerBotDredgion.ship(bot.getWorldId()),npc.getNpcId(),true)>0
					|| PlayerBotDredgion.isBulkhead(npc.getNpcId())
					|| PlayerBotDredgion.portal(PlayerBotDredgion.ship(bot.getWorldId()),npc.getNpcId())
					|| PlayerBotBattlegroundPlay.isSolidObjective(bot.getWorldId(),npc.getNpcId()));
			boolean perimeterTarget=solidObjective
				|| target instanceof Npc npc && npc.getSpawn()!=null && npc.hasStatic()
				|| range<8 && !bot.isFlying() && !GeoService.getInstance().isPlayerBotLanding(bot.getWorldId(),bot.getInstanceId(),target.getX(),target.getY(),target.getZ());
			boolean keepPerimeter=range<8 && !perimeterTarget && approachTarget==target && approachDestination!=null && approachTargetPoint!=null
				&& PositionUtil.getDistance(approachTargetPoint.x(),approachTargetPoint.y(),approachTargetPoint.z(),target.getX(),target.getY(),target.getZ())<=.5;
			if (range<8 && !perimeterTarget && !keepPerimeter) {
				double distToTarget=PositionUtil.getDistance(bot,target);
				if (distantMovingChaseAnchored(range,perimeterTarget,keepPerimeter,distToTarget)) {
					// Anchor distant patrolling melee targets (e.g. Terath 233369 / Chantra 216875) with
					// approachTargetDrift hysteresis and Intent.TRAVEL so trackingGoal() never resets
					// meshJourney back to wp[0] while bots are still leaving the start cabin.
					Point targetPoint=new Point(target.getX(),target.getY(),target.getZ());
					long now=System.currentTimeMillis();
					double targetDrift=approachTargetDrift(distToTarget);
					if (approachTarget!=target || approachRange!=range || approachTargetPoint==null
						|| PositionUtil.getDistance(approachTargetPoint.x(),approachTargetPoint.y(),approachTargetPoint.z(),targetPoint.x(),targetPoint.y(),targetPoint.z())>targetDrift
						|| now-approachSelected>=4000 && !progressing(now) && !bot.getMoveController().isInMove()
							&& !planningRoute() && !waitingForTerrainWork()) {
						cancelTicket(approachSearchToken);approachTarget=target;approachTargetPoint=targetPoint;approachRange=range;approachCursor=0;approachDestination=null;
						approachFallback=null;approachFallbackNearSide=false;approachFallbackDist=Double.POSITIVE_INFINITY;approachSelected=now;
					}
					return move(approachTargetPoint.x(),approachTargetPoint.y(),approachTargetPoint.z(),true,Intent.TRAVEL);
				}
				if (move(chaseX,chaseY,chaseZ,false,Intent.TRACK)) return true;
			}
			boolean perimeterProbe=solidObjective || perimeterTarget || range<8;
			Point targetPoint=new Point(target.getX(),target.getY(),target.getZ());
			double distToApproachTarget=PositionUtil.getDistance(bot,target);
			if(shouldWalkDirectlyBeforePerimeter(bulkheadTarget,range,distToApproachTarget)) {
				cancelTicket(approachSearchToken);approachTarget=null;approachDestination=null;approachFallback=null;approachExhaustedPos=null;
				return move(chaseX,chaseY,chaseZ,true,Intent.TRAVEL);
			}
			long now=System.currentTimeMillis();
			int candidates=bot.isFlying()?5:20;
			// Scale retarget drift with distance so far-off patrolling targets (e.g. Terath Gravity guard 233369)
			// don't reset meshJourney back to wp[0] every 0.5m while bots are still leaving the start cabin.
			double targetDrift=approachTargetDrift(PositionUtil.getDistance(bot,target));
			boolean movedFromExhausted=approachExhaustedPos==null
				|| PositionUtil.getDistance(bot,approachExhaustedPos.x(),approachExhaustedPos.y(),approachExhaustedPos.z())>=1.5;
			if(approachTarget!=target || approachRange!=range || approachTargetPoint==null
				|| PositionUtil.getDistance(approachTargetPoint.x(),approachTargetPoint.y(),approachTargetPoint.z(),targetPoint.x(),targetPoint.y(),targetPoint.z())>targetDrift
				|| perimeterProbe && shouldRetryPerimeterProbe(approachDestination==null && approachCursor>=candidates,movedFromExhausted,now-approachSelected)
				|| approachDestination!=null && now-approachSelected>=4000 && !progressing(now) && !bot.getMoveController().isInMove()
					&& !planningRoute() && !waitingForTerrainWork()) {
				cancelTicket(approachSearchToken);approachTarget=target;approachTargetPoint=targetPoint;approachRange=range;approachCursor=0;approachDestination=null;
				approachFallback=null;approachFallbackNearSide=false;approachFallbackDist=Double.POSITIVE_INFINITY;approachExhaustedPos=null;
			}
			// MovementActions checks an existing move before building a new path.
			// The normal mover still checks floor/body/doors, hazards and progress;
			// casting continues to require fresh native target sight.
			if(approachDestination!=null)return move(approachDestination.x(),approachDestination.y(),approachDestination.z(),true);
			// Find a walkable firing position, preferring the normal range shell. A stale
			// opened-door sight mesh must not veto walking to the other side of the door.
			// Native sight from the target at the destination remains mandatory; casting is unchanged.
			cancelTicket(localSearchToken);cancelTicket(heightSearchToken);cancelTicket(searchToken);localOrigin=null;
			// WoW MoveChase: try the straight firing spot first, outside the shared
			// quota. Only an obstructed spot falls back to the queued candidate fan.
			if(approachCursor==0 && !bot.isFlying()) {
				Vector3f direct=PlayerBotWater.walk(bot,bot.getWorldId(),bot.getInstanceId(),bot.getX(),bot.getY(),bot.getZ(),point.x(),point.y(),point.z());
				if(direct!=null && Float.isFinite(direct.z) && Math.hypot(direct.x-point.x(),direct.y-point.y())<.3
					&& (!bulkheadTarget || sameSideOfBulkhead(bot.getX(),target.getX(),direct.x))
					&& firingSight(target,direct,range,perimeterProbe)) {
					cancelTicket(approachSearchToken);approachDestination=new Point(direct.x,direct.y,direct.z);approachFallback=null;approachExhaustedPos=null;approachSelected=now;
					return move(approachDestination.x(),approachDestination.y(),approachDestination.z(),true);
				}
			}
			if(perimeterProbe && approachCursor>=candidates){routeFailure=true;return false;}
			try(var lease=terrain.begin(approachSearchToken,terrainPriority(PositionUtil.getDistance(bot,target)))) {
			 if(lease==null){status="waiting to plan firing position";return true;}
			 double[] factors=bot.isFlying()?new double[]{1}:new double[]{1,.85,.7,.55};
			 double[] angles={0,Math.PI/4,-Math.PI/4,Math.PI/2,-Math.PI/2};
			 while(approachCursor<factors.length*angles.length && System.nanoTime()<lease.deadlineNanos()) {
				double factor=factors[approachCursor/angles.length],angle=angles[approachCursor%angles.length];approachCursor++;
				double dx=(point.x()-target.getX())*factor,dy=(point.y()-target.getY())*factor;
				float x=target.getX()+(float)(Math.cos(angle)*dx-Math.sin(angle)*dy);
				float y=target.getY()+(float)(Math.sin(angle)*dx+Math.cos(angle)*dy);
				if(bulkheadTarget && !sameSideOfBulkhead(bot.getX(),target.getX(),x))continue;
				Vector3f ground=bot.isFlying()
					? (GeoService.getInstance().canSee(bot,x,y,point.z(),PlayerBotSieges.flightIgnore(bot)) ? new Vector3f(x,y,point.z()) : null)
					: PlayerBotWater.walk(bot,bot.getWorldId(),bot.getInstanceId(),bot.getX(),bot.getY(),bot.getZ(),x,y,point.z());
				boolean directWalk=ground!=null && Float.isFinite(ground.z) && Math.hypot(ground.x-x,ground.y-y)<.3;
				if(directWalk && (!bulkheadTarget || sameSideOfBulkhead(bot.getX(),target.getX(),ground.x))
					&& firingSight(target,ground,range,perimeterProbe)) {
					approachDestination=new Point(ground.x,ground.y,ground.z);approachFallback=null;break;
				}
				// A range shell is an XY preference, not a floor at the caster's Z.
				// If a direct walk cannot reach it, record a near-side static-floor fallback while
				// continuing to check other angles for a directly walkable spot (avoids landing behind
				// thin bulkheads or Cabin Surkanas when angle=0/+45 is occluded).
				if(!bot.isFlying() && !directWalk) {
					if(perimeterProbe) {
						// The NPC center can sit inside its own collision mesh or pedestal.
						// Query PHYSICAL | PHYSICAL_SEE_THROUGH: sight-transparent Dredgion floors
						// (e.g. bu_ab_dreadgion_hangar_02b.cgf under 700493/700846/701449) still support players.
						var geo=GeoService.getInstance();
						float z=geo.playerBotStaticFloor(bot.getWorldId(),bot.getInstanceId(),x,y,target.getZ()+2f,target.getZ()-2f);
						if(solidObjective && !Float.isFinite(z))z=geo.playerBotStaticFloor(bot.getWorldId(),bot.getInstanceId(),x,y,target.getZ()+2f,target.getZ()-4f);
						ground=PlayerBotWater.safe(bot,z) && geo.isPlayerBotLanding(bot.getWorldId(),bot.getInstanceId(),x,y,z)?new Vector3f(x,y,z):null;
					}else ground=PlayerBotWater.walk(bot,bot.getWorldId(),bot.getInstanceId(),target.getX(),target.getY(),target.getZ(),x,y,target.getZ());
					if(ground!=null && Float.isFinite(ground.z) && Math.hypot(ground.x-x,ground.y-y)<.3
						&& (!bulkheadTarget || sameSideOfBulkhead(bot.getX(),target.getX(),ground.x))
						&& firingSight(target,ground,range,perimeterProbe)) {
						boolean nearSide=nearSideOfTarget(bot.getX(),bot.getY(),target.getX(),target.getY(),ground.x,ground.y);
						double candDist=PositionUtil.getDistance(bot,ground.x,ground.y,ground.z);
						if(approachFallback==null || betterApproachFallback(approachFallbackNearSide,approachFallbackDist,nearSide,candDist)) {
							approachFallback=new Point(ground.x,ground.y,ground.z);
							approachFallbackNearSide=nearSide;
							approachFallbackDist=candDist;
						}
					}
				}
			 }

			}
			if(approachDestination==null && approachCursor<candidates){terrain.request(approachSearchToken,terrainPriority(PositionUtil.getDistance(bot,target)));status="planning firing position";return true;}
			if(approachDestination==null && approachFallback!=null){approachDestination=approachFallback;approachFallback=null;}
			cancelTicket(approachSearchToken);approachSelected=now;
			if(approachDestination==null && solidObjective){approachExhaustedPos=new Point(bot.getX(),bot.getY(),bot.getZ());stopMovement();routeFailure=true;status="no reachable firing position for Dredgion objective";return false;}
			if(approachDestination==null && perimeterProbe){approachExhaustedPos=new Point(bot.getX(),bot.getY(),bot.getZ());stopMovement();routeFailure=true;status="no reachable melee stand-off position";return false;}
			if(approachDestination==null)approachDestination=bot.isFlying()?point:targetPoint;
			approachExhaustedPos=null;
			return move(approachDestination.x(),approachDestination.y(),approachDestination.z(),true);
		}
		cancelTicket(approachSearchToken);approachTarget=null;approachDestination=null;approachFallback=null;approachExhaustedPos=null;
		return move(point.x(),point.y(),point.z(),false,Intent.TRACK);
	}

	private boolean firingSight(Creature target,Vector3f point,float range,boolean solidObjective) {
		var geo=GeoService.getInstance();
		if(!solidObjective)return geo.canSee(target,point.x,point.y,point.z,IgnoreProperties.ANY_RACE);
		float reach=range+bot.getObjectTemplate().getBoundRadius().getMaxOfFrontAndSide()+target.getObjectTemplate().getBoundRadius().getMaxOfFrontAndSide();
		return PositionUtil.isInRange(target,point.x,point.y,point.z,reach) && geo.canSeeFrom(bot,point.x,point.y,point.z,target);
	}

	boolean retreat(Creature target) {
		float dx = bot.getX() - target.getX(), dy = bot.getY() - target.getY();
		double distance = Math.max(0.01, Math.hypot(dx, dy));
		return move(bot.getX() + (float) (dx / distance * 5), bot.getY() + (float) (dy / distance * 5), bot.getZ(),false,Intent.EVADE);
	}

	boolean escape(PlayerBotTactics.Hazard hazard) {
		Point point = PlayerBotTactics.escape(bot.getX(), bot.getY(), bot.getZ(), hazard, bot.getHeading());
		return move(point.x(), point.y(), point.z(),false,Intent.EVADE);
	}
	Point waterShore(PlayerBotWater.Escape escape) {
		try(var lease=terrain.begin(waterSearchToken,terrainPriority(0))) {
			if(lease==null)return null;
			return escape.seek((Player)bot,lease.deadlineNanos());
		}
	}
	boolean waterMove(Point point){return move(point.x(),point.y(),point.z(),false,Intent.EVADE);}

	boolean move(float targetX, float targetY, float targetZ) {
		return move(targetX,targetY,targetZ,false);
	}
	/** Short local tactical evade/retreat/kite step that never enters whole-route travel planning. */
	boolean evade(float targetX, float targetY, float targetZ) {
		return moveTo(targetX,targetY,targetZ,false,Intent.EVADE,false,false);
	}
	/** Short local tactical positioning/strafe/facing step that never enters whole-route travel planning. */
	boolean track(float targetX, float targetY, float targetZ) {
		return moveTo(targetX,targetY,targetZ,false,Intent.TRACK,false,false);
	}
	boolean tracking() {
		return routeIntent==Intent.TRACK || routeIntent==Intent.EVADE;
	}
	/** Moving-target ground follow without whole-route trip ownership (e.g. Find Group followers). */
	boolean followPoint(float targetX, float targetY, float targetZ) {
		return move(targetX,targetY,targetZ,false,Intent.FOLLOW);
	}
	/** Choose a horizon target along a road leg under whole-route travel so passing each 8 m waypoint does not replan. */
	static Point wholeRoadGoal(Point liveGoal,Point goal,java.util.List<Point> ahead) {
		if(goal==null)return null;
		if(liveGoal!=null){
			if(PositionUtil.getDistance(liveGoal.x(),liveGoal.y(),liveGoal.z(),goal.x(),goal.y(),goal.z())<.25)return liveGoal;
			if(ahead!=null)for(Point p:ahead)
				if(p!=null && PositionUtil.getDistance(liveGoal.x(),liveGoal.y(),liveGoal.z(),p.x(),p.y(),p.z())<.25)return liveGoal;
		}
		if(ahead!=null && !ahead.isEmpty()){
			for(int i=ahead.size()-1;i>=0;i--){
				Point p=ahead.get(i);
				if(p!=null && Float.isFinite(p.x()) && Float.isFinite(p.y()) && Float.isFinite(p.z()))return p;
			}
		}
		return goal;
	}
	/** Road waypoints share the mover's proved corridor. Logical arrival remains
	 * the caller's floor-aware decision; appending a tail never awards arrival. */
	boolean road(Point goal,java.util.List<Point> ahead) {
		if(goal==null)return false;
		if(PlayerBotConfig.NAVIGATION_WHOLE_ROUTE) {
			boolean villageBeat=bot instanceof Player warden && PlayerBotRoadDuty.inVillageBeat(warden,goal);
			if(villageBeat) {
				if(wholeRoute!=null)wholeRoute.pause();
				wholeRouteHandling=false;
				boolean moving=moveTo(goal.x(),goal.y(),goal.z(),false,Intent.TRAVEL,true,false);
				cancelTicket(roadSearchToken);
				return moving;
			}
			Point liveGoal=wholeRoute!=null && wholeRoute.live()?wholeRoute.goal():null;
			Point target=wholeRoadGoal(liveGoal,goal,ahead);
			if(target!=goal && bot instanceof Player warden && com.aionemu.gameserver.configs.main.PlayerBotWardenConfig.ENABLED
				&& !PlayerBotRoadDuty.permitsGoal(warden,target.x(),target.y(),target.z()))target=goal;
			boolean moving=move(target.x(),target.y(),target.z(),false,Intent.TRAVEL,true);
			if(!moving && target!=goal && routeFailure)
				moving=move(goal.x(),goal.y(),goal.z(),false,Intent.TRAVEL,true);
			if(wholeRouteHandling){
				cancelTicket(roadSearchToken);
				if(!moving && atWholeRouteEnd(goal) && !roadEndpoint(new Point(bot.getX(),bot.getY(),bot.getZ()),goal))failWholeRouteInteraction(goal);
				return moving;
			}
			if(moving && ahead!=null && !ahead.isEmpty())appendRoad(goal,ahead);else cancelTicket(roadSearchToken);
			return moving;
		}
		syncWalk();
		if(bot.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController mover) {
			synchronized(mover) {
				if(!goal.equals(routeGoal) && roadCorridor() && walkRouteOwned && retainCurrent()
					&& route.stream().anyMatch(point->roadEndpoint(point,goal))
					&& PlayerBotHazards.safePath(new Point(bot.getX(),bot.getY(),bot.getZ()),publishedDestination,hazards)) {
					// The successor was already published behind the current edge. Keep
					// its generation, indices and native target when the road advances.
					routeGoal=publishedGoal=goal;closestGoalDistance=PositionUtil.getDistance(bot,goal.x(),goal.y(),goal.z());
					lastProgress=System.currentTimeMillis();progressWaypoint=null;nextSearch=0;
					meshJourney.close();meshJourney.bind(bot.getWorldId(),goal);
				}
			}
		}
		boolean moving=move(goal.x(),goal.y(),goal.z(),false,Intent.TRAVEL,true);
		if(moving && ahead!=null && !ahead.isEmpty())appendRoad(goal,ahead);else cancelTicket(roadSearchToken);
		return moving;
	}
	/** Consumes only this generation's native reached-index acknowledgment. A
	 * later visit to the same coordinates needs its own later published index. */
	boolean roadArrived(Point point) {
		if(PlayerBotConfig.NAVIGATION_WHOLE_ROUTE && wholeRouteHandling){
			if(!atWholeRouteEnd(point))return false;
			if(roadEndpoint(new Point(bot.getX(),bot.getY(),bot.getZ()),point))return true;
			failWholeRouteInteraction(point);return false;
		}
		syncWalk();
		if(routeWorld!=bot.getWorldId() || routeInstance!=bot.getInstanceId()
			|| !(bot.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController mover))return false;
		var state=mover.walkStatus();if(state.generation()!=walkGeneration)return false;
		for(var waypoint:roadWaypoints)if(waypoint.point().equals(point)) {
			if(waypoint.index()>state.reachedIndex())return false;
			roadPassed(point);return true;
		}
		return false;
	}
	/** Caller has independently accepted this logical waypoint with its
	 * floor-aware arrival check. Retire its mark even before the final metre. */
	void roadPassed(Point point) {
		for(var waypoint:roadWaypoints)if(waypoint.point().equals(point)) {
			while(roadWaypoints.removeFirst()!=waypoint){}return;
		}
	}
	private boolean roadCorridor() {
		return !(PlayerBotConfig.NAVIGATION_WHOLE_ROUTE && wholeRouteHandling)
			&& routeIntent==Intent.TRAVEL && routeWorld==bot.getWorldId() && routeInstance==bot.getInstanceId()
			&& !partialRoute && !lookahead && routeSearch==null && !waitingForTransport();
	}
	private static boolean roadEndpoint(Point point,Point goal) {
		return point!=null && Math.hypot(point.x()-goal.x(),point.y()-goal.y())<=.15 && Math.abs(point.z()-goal.z())<=.75;
	}
	private int roadTail(Point goal,java.util.List<Point> ahead,com.aionemu.gameserver.controllers.movement.PlayerBotMoveController.WalkStatus state) {
		if(roadWaypoints.stream().anyMatch(point->point.point().equals(goal)))while(!roadWaypoints.peekFirst().point().equals(goal))roadWaypoints.removeFirst();
		if(roadWaypoints.isEmpty()) {
			Point tail=walkRouteOwned?route.peekLast():new Point(state.current().x(),state.current().y(),state.current().z());
			if(!roadEndpoint(tail,goal) || !walkRouteOwned && !route.isEmpty())return -1;
			roadWaypoints.addLast(new RoadWaypoint(goal,walkRouteOwned?routeHeadIndex+route.size()-1:state.current().index()));
		}
		var marks=roadWaypoints.iterator();if(!marks.next().point().equals(goal))return -1;
		int offset=0;
		while(marks.hasNext())if(offset>=Math.min(8,ahead.size()) || !marks.next().point().equals(ahead.get(offset++)))return -1;
		return offset;
	}
	private void appendRoad(Point goal,java.util.List<Point> ahead) {
		if(!roadCorridor() || !goal.equals(routeGoal)
			|| !(bot.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController mover)){cancelTicket(roadSearchToken);return;}
		synchronized(mover) {
			syncWalk();
			var state=mover.walkStatus();
			if(!roadCorridor() || state.generation()!=walkGeneration || !state.active() || state.blocked() || state.current()==null){cancelTicket(roadSearchToken);return;}
			int offset=roadTail(goal,ahead,state),limit=Math.min(8,ahead.size());
			if(offset<0 || offset>=limit){cancelTicket(roadSearchToken);return;}
			Point tail=walkRouteOwned?route.peekLast():new Point(state.current().x(),state.current().y(),state.current().z());
			if(roadProbeDone && !roadProbeAccepted && tail.equals(roadProbeGoal) && ahead.get(offset).equals(roadProbeNext)
				&& roadProbeWorld==bot.getWorldId() && roadProbeInstance==bot.getInstanceId()){cancelTicket(roadSearchToken);return;}
			try(var lease=terrain.begin(roadSearchToken,terrainPriority(0))) {
				if(lease==null){terrain.request(roadSearchToken,terrainPriority(0));return;}
				double span=0;Point previous=goal;
				for(int i=0;i<offset;i++){Point point=ahead.get(i);span+=PositionUtil.getDistance(previous.x(),previous.y(),previous.z(),point.x(),point.y(),point.z());previous=point;}
				while(offset<limit && System.nanoTime()<lease.deadlineNanos()) {
					Point next=ahead.get(offset);if(next==null || next.equals(tail) || !Float.isFinite(next.x()) || !Float.isFinite(next.y()) || !Float.isFinite(next.z()))break;
					span+=PositionUtil.getDistance(tail.x(),tail.y(),tail.z(),next.x(),next.y(),next.z());
					if(span>Math.max(12,bot.getGameStats().getMovementSpeedFloat()*2+6) || !PlayerBotHazards.safePath(tail,next,hazards)
						|| route.size()>=com.aionemu.gameserver.controllers.movement.PlayerBotMoveController.WALK_POINTS)break;
					if(!tail.equals(roadProbeGoal) || !next.equals(roadProbeNext) || roadProbeWorld!=bot.getWorldId() || roadProbeInstance!=bot.getInstanceId()) {
						roadProbeGoal=tail;roadProbeNext=next;roadProbeWorld=bot.getWorldId();roadProbeInstance=bot.getInstanceId();roadProbeDone=false;
					}
					if(!roadProbeDone) {
						var end=PlayerBotWater.walk(bot,bot.getWorldId(),bot.getInstanceId(),tail.x(),tail.y(),tail.z(),next.x(),next.y(),next.z());
						roadProbeAccepted=end!=null && roadEndpoint(new Point(end.x,end.y,end.z),next);roadProbeDone=true;
					}
					if(!roadProbeAccepted)break;
					boolean converted=!walkRouteOwned;long previousHead=routeHeadIndex;
					if(converted){route.addLast(tail);routeHeadIndex=state.current().index();walkRouteOwned=true;}
					route.addLast(next);var safety=hazards;
					if(!mover.publishWalk(walkGeneration,walkPoints(),(from,to)->PlayerBotHazards.safePath(new Point(from.x(),from.y(),from.z()),new Point(to.x(),to.y(),to.z()),safety))) {
						route.removeLast();if(converted){route.clear();routeHeadIndex=previousHead;walkRouteOwned=false;}break;
					}
					roadWaypoints.addLast(new RoadWaypoint(next,routeHeadIndex+route.size()-1));tail=next;offset++;
				}
				if(offset<limit && System.nanoTime()>=lease.deadlineNanos())terrain.request(roadSearchToken,terrainPriority(0));else cancelTicket(roadSearchToken);
			}
		}
	}
	/* One trip per bot, after mod-playerbots' single travel target: the task that started a trip owns it. Until the trip
	 * ends, fails or its owner stops asking for it, other tasks cannot replace it; they may only take short side steps.
	 * Before this, every task called the walker directly and the last caller in a tick won, so trips were rarely finished. */
	private enum Trip { TAKE, SAME, KEEP, LOCAL, DENIED }
	/** The owner must ask again within this time or the trip is free for the next task. */
	private static final long TRIP_IDLE_MS=3000;
	/** The owner itself may pick a different far destination only this long after the trip started. */
	private static final long TRIP_RETARGET_MS=10000;
	/** Another task may take over a trip that has run this long; a shorter trip is always allowed to finish. */
	private static final long TRIP_PROTECTED_MS=60000;
	/** A goal this close to the bot is a side step, not a trip. */
	private static final double TRIP_LOCAL=15,TRIP_DETOUR=45;
	private String tripOwner;
	private long tripSince,tripAsked;
	private static final StackWalker TRIP_WALKER=StackWalker.getInstance();
	/** The task class that asked for this move: the first caller outside the walker and its travel helpers. */
	private static String tripCaller(){
		return TRIP_WALKER.walk(frames->frames.map(f->{String c=f.getClassName();c=c.substring(c.lastIndexOf('.')+1);int inner=c.indexOf('$');return inner<0?c:c.substring(0,inner);})
			.filter(n->!n.equals("PlayerBotNavigation") && !n.equals("PlayerBotWholeRoute") && !n.equals("PlayerBotWorldTravel")).findFirst().orElse("unknown"));
	}
	/** Dynamic events (including World Boss rallies) and Level-9 Ascension take over ordinary activity trips immediately and retarget across stages. */
	private static boolean urgentTrip(String who){return "PlayerBotDynamicEvents".equals(who) || "PlayerBotWorldAscension".equals(who);}
	/** True when another task holds a protected whole-route trip that would deny this far destination. */
	boolean tripProtectedFor(String caller,float x,float y,float z){
		if(!PlayerBotConfig.NAVIGATION_WHOLE_ROUTE || wholeRoute==null || !wholeRoute.live() || urgentTrip(caller))return false;
		long now=System.currentTimeMillis();
		if(tripOwner==null || caller.equals(tripOwner) || now-tripAsked>TRIP_IDLE_MS || now-tripSince>=TRIP_PROTECTED_MS)return false;
		Point current=wholeRoute.goal();
		if(current==null || PositionUtil.getDistance(current.x(),current.y(),current.z(),x,y,z)<.25)return false;
		double dist=PositionUtil.getDistance(bot,x,y,z);
		if(dist<=TRIP_LOCAL)return false;
		if(!urgentTrip(tripOwner) && dist<=TRIP_DETOUR && PositionUtil.getDistance(bot,current.x(),current.y(),current.z())>TRIP_DETOUR)return false;
		return true;
	}
	private Trip claimTrip(Point goal,long now){
		if(!wholeRoute.live() || tripOwner==null || now-tripAsked>TRIP_IDLE_MS){tripOwner=tripCaller();tripSince=tripAsked=now;return Trip.TAKE;}
		Point current=wholeRoute.goal();
		double shift=PositionUtil.getDistance(current.x(),current.y(),current.z(),goal.x(),goal.y(),goal.z());
		// Anyone asking for the trip's own destination keeps it alive.
		if(shift<.25){tripAsked=now;return Trip.SAME;}
		String who=tripCaller();boolean owner=who.equals(tripOwner);
		boolean near=PositionUtil.getDistance(bot,goal.x(),goal.y(),goal.z())<=TRIP_LOCAL;
		if(owner){
			tripAsked=now;
			// Small shifts and nearby goals are the owner steering its own trip; the route object decides whether to re-plan.
			if(shift<TRIP_LOCAL || near)return Trip.SAME;
			if(urgentTrip(who)){tripSince=now;return Trip.TAKE;}
			if(now-tripSince<TRIP_RETARGET_MS){PlayerBotWholeRoute.note("kept trip: "+who+" changed its far destination within 10 s");return Trip.KEEP;}
			tripSince=now;return Trip.TAKE;
		}
		if(urgentTrip(who)){
			PlayerBotWholeRoute.note("urgent trip takeover: "+tripOwner+" -> "+who);tripOwner=who;tripSince=tripAsked=now;return Trip.TAKE;
		}
		if(near){PlayerBotWholeRoute.note("side step during "+tripOwner+" trip; asked by "+who);return Trip.LOCAL;}
		// A short errand beside the path (a gather node in sight) may interrupt a long trip; the long trip is planned again afterwards.
		// A trip that is itself close to its end (or an urgent event rally) is never interrupted this way.
		boolean errand=PositionUtil.getDistance(bot,goal.x(),goal.y(),goal.z())<=TRIP_DETOUR;
		if(!urgentTrip(tripOwner) && errand && PositionUtil.getDistance(bot,current.x(),current.y(),current.z())>TRIP_DETOUR){
			PlayerBotWholeRoute.note("detour within 45 m during "+tripOwner+" trip; asked by "+who);tripOwner=who;tripSince=tripAsked=now;return Trip.TAKE;
		}
		if(now-tripSince>=TRIP_PROTECTED_MS){PlayerBotWholeRoute.note("trip taken over after 60 s: "+tripOwner+" -> "+who);tripOwner=who;tripSince=tripAsked=now;return Trip.TAKE;}
		PlayerBotWholeRoute.note("trip protected: "+tripOwner+" keeps it; asked by "+who+(errand?" for a place within 45 m":""));return Trip.DENIED;
	}
	private boolean move(float targetX,float targetY,float targetZ,boolean firingIntent) {
		return move(targetX,targetY,targetZ,firingIntent,firingIntent?Intent.TRACK:Intent.TRAVEL);
	}
	private boolean move(float targetX,float targetY,float targetZ,boolean firingIntent,Intent intent) {
		return move(targetX,targetY,targetZ,firingIntent,intent,false);
	}
	private boolean move(float targetX,float targetY,float targetZ,boolean firingIntent,Intent intent,boolean roadIntent) {
		// Two actions heading for the same spot (a quest step walking to an NPC, world travel to that NPC's place)
		// took turns and each reset the route, pulling the bot back several times a second (owner, 9 Nov).
		if(!roadIntent && routeGoal!=null && routeWorld==bot.getWorldId() && routeInstance==bot.getInstanceId() && Float.isFinite(targetX)
			&& sameJourney(routeIntent,intent,routeGoal,new Point(targetX,targetY,targetZ),PositionUtil.getDistance(bot,routeGoal.x(),routeGoal.y(),routeGoal.z())))
			return moveTo(routeGoal.x(),routeGoal.y(),routeGoal.z(),firingIntent,routeIntent,false);
		return moveTo(targetX,targetY,targetZ,firingIntent,intent,roadIntent);
	}
	private boolean moveTo(float targetX,float targetY,float targetZ,boolean firingIntent,Intent intent,boolean roadIntent) {
		return moveTo(targetX,targetY,targetZ,firingIntent,intent,roadIntent,true);
	}
	private boolean moveTo(float targetX,float targetY,float targetZ,boolean firingIntent,Intent intent,boolean roadIntent,boolean allowWholeRoute) {
		if(!roadIntent)cancelTicket(roadSearchToken);
		routeFailure=false;
		syncWalk();
		if(!Float.isFinite(targetX) || !Float.isFinite(targetY) || !Float.isFinite(targetZ)){stop();return false;}
		// Safety/follow/new orders replace a pending firing branch. Its ticket
		// must not own a queue turn that this successor can never consume.
		if(!firingIntent){cancelTicket(approachSearchToken);approachTarget=null;approachDestination=null;approachFallback=null;}
		if(bot.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController mover && (mover.traversingHeight() || mover.ridingPlatform()))return true;
		if (bot.isCasting() || !bot.canPerformMove() || bot.isDead()) {
			if(PlayerBotConfig.NAVIGATION_WHOLE_ROUTE && wholeRoute!=null){if(bot.isDead() || !bot.isSpawned()){wholeRoute.close();wholeRoute=null;}else wholeRoute.pause();}
			cancelTicket(searchToken);cancelTicket(heightSearchToken);cancelTicket(localSearchToken);cancelTicket(approachSearchToken);cancelTicket(roadSearchToken); return false;
		}
		long now = System.currentTimeMillis();
		intentUntil=now+3000;
		if(pausedAt!=0){lastProgress+=Math.max(0,now-pausedAt);pausedAt=0;}
		Point actualPosition=new Point(bot.getX(),bot.getY(),bot.getZ());
		if(observedPosition==null || observedWorld!=bot.getWorldId() || observedInstance!=bot.getInstanceId()) {
			observedPosition=actualPosition;observedWorld=bot.getWorldId();observedInstance=bot.getInstanceId();physicalProgressAt=0;
		} else if(PositionUtil.getDistance(observedPosition.x(),observedPosition.y(),observedPosition.z(),actualPosition.x(),actualPosition.y(),actualPosition.z())>.25) {
			physicalProgressAt=now;observedPosition=actualPosition;
		}
		if(routeWorld!=bot.getWorldId() || routeInstance!=bot.getInstanceId()) {
			if(PlayerBotConfig.NAVIGATION_WHOLE_ROUTE && wholeRoute!=null){wholeRoute.close();wholeRoute=null;}
			meshJourney.close();
			cancelTicket(searchToken);cancelTicket(heightSearchToken);cancelTicket(localSearchToken);cancelTicket(approachSearchToken);localOrigin=null;approachTarget=null;approachDestination=null;approachFallback=null;clearSearch();clearRoute();partialRoute=lookahead=false;routeGoal=null;publishedGoal=null;publishedDestination=null;
		}
		Point goal = trackingGoal(new Point(targetX,targetY,targetZ),intent,now);
		targetX=goal.x();targetY=goal.y();targetZ=goal.z();
		if(com.aionemu.gameserver.configs.main.PlayerBotWardenConfig.ENABLED && bot instanceof Player warden && !PlayerBotRoadDuty.permitsGoal(warden,targetX,targetY,targetZ)) {
			cancelTicket(searchToken);cancelTicket(heightSearchToken);cancelTicket(localSearchToken);stopMovement();
			routeFailure=true;status="destination is off the warden's beat";return false;
		}
		if(!bot.isFlying()){
			if (bot instanceof Player player && player.getWorldId() == 300310000)
				openRaksangEntranceDoor(player, goal, now);
			double escapeDistance=PositionUtil.getDistance(bot,targetX,targetY,targetZ);
			if(escapeDistance>=0.15){
				// A goal that has already thrown this bot off a ledge twice is not reachable from here.
				if(abandonGoal){abandonGoal=false;stop();routeFailure=true;status="goal unreachable after leaping clear";return false;}
				if(ledgeEscape(actualPosition,goal,escapeDistance,now))return true;
			}
		}
		if(PlayerBotConfig.NAVIGATION_WHOLE_ROUTE){
			if(allowWholeRoute && wholeRouteEnabled(true,worldMovement,intent) && !firingIntent && !bot.isFlying()
				&& bot instanceof Player independent && !independent.getController().isInCombat()
				&& queuedPlatform==null && bot.getWorldId()!=400010000 && PlayerBotConfig.NAVMESH_ENABLED && PlayerBotMeshRoute.usesSharedNavigationMemory(bot.getWorldId())
				&& bot.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController mover){
				if(wholeRoute==null)wholeRoute=newWholeRoute(mover);
				var claim=claimTrip(goal,now);
				if(claim==Trip.DENIED){status="another trip is in progress";return false;}
				Point trip=claim==Trip.KEEP?wholeRoute.goal():goal;
				var result=claim==Trip.LOCAL?PlayerBotWholeRoute.Result.FALLBACK:wholeRoute.move(trip);
				// A short side step by another task: the trip keeps its route and is rejoined afterwards.
				if(claim==Trip.LOCAL)wholeRoute.pause();
				// The asked goal is a known dead end and another trip is in flight: report the failure, leave that trip alone.
				if(result==PlayerBotWholeRoute.Result.REFUSED){routeFailure=true;return false;}
				wholeRouteHandling=result!=PlayerBotWholeRoute.Result.FALLBACK;
				if(result!=PlayerBotWholeRoute.Result.FALLBACK){
					cancelTicket(searchToken);cancelTicket(heightSearchToken);cancelTicket(localSearchToken);cancelTicket(approachSearchToken);
					clearSearch();localOrigin=null;route.clear();roadWaypoints.clear();walkRouteOwned=false;
					recordingStart=recordingGoal=null;recordingPoints=java.util.List.of();recordingReached.clear();recordingCursor=0;
					meshJourney.close();partialRoute=lookahead=false;
					routeGoal=trip;routeIntent=intent;routeWorld=bot.getWorldId();routeInstance=bot.getInstanceId();
					status=wholeRoute.status();routeFailure=result==PlayerBotWholeRoute.Result.FAILED;
					return result==PlayerBotWholeRoute.Result.MOVING || result==PlayerBotWholeRoute.Result.WAITING;
				}
			}else{
				wholeRouteHandling=false;
				if(wholeRoute!=null)wholeRoute.pause();
			}
		}
		// An early advisory callback owns no new movement turn. Preserve only the
		// same fresh, registered planning intent; an orphan search is not an action.
		if (now < nextMove && routeIntent==intent && routeGoal!=null
			&& PositionUtil.getDistance(routeGoal.x(),routeGoal.y(),routeGoal.z(),goal.x(),goal.y(),goal.z())<=.25)
			return bot.getMoveController().isInMove() || ownsPendingMove(goal);
		nextMove = now + 200;
		if(bot instanceof Player player)PlayerBotFollowIntent.clear(player);
		if (bot.isFlying()) {
			cancelTicket(searchToken);cancelTicket(heightSearchToken);cancelTicket(localSearchToken);
			clearRoute();clearSearch();partialRoute=lookahead=false;
			boolean moved = PlayerBotFlight.move(bot, targetX, targetY, targetZ, hazards, PlayerBotSieges.flightIgnore(bot));
			status = moved ? "flying" : "air route blocked";
			return moved;
		}
		double goalDistance = PositionUtil.getDistance(bot, targetX, targetY, targetZ);
		if (goalDistance < 0.15) { stop(); status="at navigation waypoint"; return false; }
		// Pacing on one spot (owner, 9 Nov): give this destination up so the planner picks another, and log what
		// the bot was doing so the cause can be found from the log.
		if(intent!=Intent.TRAVEL)motionWatch.clear();
		else if(motionWatch.observe(now,bot.getWorldId(),bot.getX(),bot.getY(),goalDistance)) {
			String was=status;
			if(PACING_LOG.getAndIncrement()%20==0)org.slf4j.LoggerFactory.getLogger(PlayerBotNavigation.class).info(
				"Playerbot pacing #{}: {} on map {} at {} {} {} paced on one spot {} m from its goal while '{}'; trying another goal",
				PACING_LOG.get(),bot.getName(),bot.getWorldId(),(int)bot.getX(),(int)bot.getY(),(int)bot.getZ(),(int)goalDistance,was);
			if(bot.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController mover && mover.traceAfterPacing(now))
				org.slf4j.LoggerFactory.getLogger(PlayerBotNavigation.class).info("Playerbot pacing: tracing {} moves for 20 s ({} {} {}, goal {} {} {})",
					bot.getName(),(int)bot.getX(),(int)bot.getY(),(int)bot.getZ(),(int)goal.x(),(int)goal.y(),(int)goal.z());
			stop();routeFailure=true;status="stuck pacing; trying another goal";return false;
		}
		meshJourney.bind(bot.getWorldId(),goal);
		meshJourney.observe(new Point(bot.getX(),bot.getY(),bot.getZ()));
		if(bot instanceof Player player && player.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController mover){
			var completed=mover.completedPlatform();
			if(completed!=null){
				if(completed.state()==PlayerBotPlatformRide.State.COMPLETE)meshJourney.completeRide(completed.route(),actualPosition);
				else {meshJourney.close();meshJourney.bind(bot.getWorldId(),goal);nextSearch=now+3000;}
				cancelTicket(searchToken);clearSearch();clearRoute();lookahead=partialRoute=false;publishedGoal=publishedDestination=null;lastProgress=now;
			}
			var jump=meshJourney.pendingJump();
			if(jump!=null && meshJourney.jumpLaunched()) {
				// The mover/Session height guard returns until gravity has actually
				// settled. A launched proposal never awards arrival at takeoff time.
				if(!meshJourney.completeJump(actualPosition))meshJourney.rejectJump(actualPosition);
				cancelTicket(searchToken);cancelTicket(heightSearchToken);cancelTicket(localSearchToken);clearSearch();clearRoute();
				lookahead=partialRoute=false;localOrigin=null;publishedGoal=null;lastProgress=now;nextSearch=0;
				jump=meshJourney.pendingJump();
			}
			if(preparedJump!=null && preparedJump!=jump)cancelTicket(heightSearchToken);
			if(jump!=null && PositionUtil.getDistance(player,jump.start().x(),jump.start().y(),jump.start().z())<=.75
				&& (preparedJump==jump || !mover.isInMove() || Math.hypot(player.getX()-jump.start().x(),player.getY()-jump.start().y())<=.2))
				return prepareJump(player,mover,jump,actualPosition,goalDistance,now);
			var boarding=meshJourney.pendingRide();
			if(queuedPlatform!=null && queuedPlatform!=boarding)leavePlatformQueue(player);
			if(boarding!=null && (queuedPlatform==boarding || PositionUtil.getDistance(player,boarding.from().ground().x(),boarding.from().ground().y(),boarding.from().ground().z())<8)){
				if(blockedPlatform!=null && now<blockedPlatformUntil && blockedPlatformWorld==player.getWorldId() && blockedPlatformInstance==player.getInstanceId()
					&& blockedPlatform.entity().id==boarding.entity().id && blockedPlatform.part()==boarding.part() && blockedPlatform.from().component()==boarding.from().component()){
					transportCongested=true;routeFailure=true;stopMovement();status="lift dock temporarily unavailable";return false;
				}
				if(queuedPlatform==null){
					cancelTicket(searchToken);cancelTicket(heightSearchToken);cancelTicket(localSearchToken);cancelTicket(approachSearchToken);clearSearch();clearRoute();localOrigin=null;lookahead=partialRoute=false;stopMovement();
					queuedPlatform=boarding;platformQueueFailures=0;nextPlatformBoardProbe=0;
				}
				return platformQueue(player,mover,boarding,now,goalDistance);
			}
		}
		// MovementActions::IsDuplicateMove / IsWaitingForLastMove. The native headless
		// controller keeps validating floor/body/door clearance on every movement step.
		if(publishedDestination!=null && !PlayerBotHazards.safePath(new Point(bot.getX(),bot.getY(),bot.getZ()),publishedDestination,hazards))stopMovement();
		if (goalDistance < closestGoalDistance - 0.5) { closestGoalDistance=goalDistance;lastProgress=now; }
		if (routeIntent==intent && refreshWalk() && retainingPublishedMove(goal,now) && !lookahead && !partialRoute) {
			cancelTicket(searchToken);cancelTicket(localSearchToken);cancelTicket(heightSearchToken);localOrigin=null;return true;
		}
		// A retained terrain query belongs to its actual destination, including Z.
		// A nearby successor must not keep searching the predecessor's floor.
		if (routeGoal == null || routeIntent!=intent || routeWorld != bot.getWorldId() || routeInstance != bot.getInstanceId()
			|| PositionUtil.getDistance(routeGoal.x(), routeGoal.y(), routeGoal.z(), targetX, targetY, targetZ) > .25
			|| routeSearch!=null && !routeSearch.targets(goal)) {
			cancelTicket(searchToken);cancelTicket(heightSearchToken);cancelTicket(localSearchToken);localOrigin=null;
			clearRoute();clearSearch();partialRoute=lookahead=groundRouteUnavailable=false;progressWaypoint=null; routeIntent=intent; routeGoal = goal; routeWorld = bot.getWorldId(); routeInstance = bot.getInstanceId();
			closestGoalDistance = goalDistance; lastProgress = now; nextSearch = 0;
			if(worldMovement){continuationFailures=0;nextContinuation=0;continuationUnavailable=false;}
		}
		if (goalDistance < closestGoalDistance - 0.5) { closestGoalDistance = goalDistance; lastProgress = now; }
		while (!walkRouteOwned && !route.isEmpty() && PositionUtil.getDistance(bot,route.peekFirst().x(),route.peekFirst().y(),route.peekFirst().z())<.2){route.removeFirst();routeHeadIndex++;}
		if(!route.isEmpty() && !PlayerBotHazards.safePath(new Point(bot.getX(),bot.getY(),bot.getZ()),route.peekFirst(),hazards)) {
			cancelTicket(localSearchToken);localOrigin=null;discardLookahead();clearRoute();partialRoute=false;
			status="route interrupted by fresh hazard";stopMovement();return false;
		}
		if(!route.isEmpty()) {
			Point waypoint=route.peekFirst();double distanceToWaypoint=PositionUtil.getDistance(bot,waypoint.x(),waypoint.y(),waypoint.z());
			if(!waypoint.equals(progressWaypoint)){progressWaypoint=waypoint;closestWaypointDistance=distanceToWaypoint;lastProgress=now;}
			if(distanceToWaypoint<closestWaypointDistance-.2){closestWaypointDistance=distanceToWaypoint;lastProgress=now;}
			if(now-lastProgress>4000){clearRoute();progressWaypoint=null;partialRoute=false;if(lookahead){cancelTicket(searchToken);clearSearch();lookahead=false;}lastProgress=now-1800;}
		}
		// Plan from a proved endpoint while the mover earns the remaining edges.
		// Retain the final goal; this does not report NPC arrival or quest progress.
		if(worldMovement && route.isEmpty() && continuationUnavailable) {
			// A failed future segment does not revoke the current walk. Once its
			// native acknowledgments drain it, release the unavailable destination.
			routeFailure=true;groundRouteUnavailable=true;stopMovement();status="world route continuation unavailable";return false;
		}
		if(worldMovement && PlayerBotConfig.NAVIGATION_MEMORY_FIRST && PlayerBotConfig.NAVMESH_ENABLED
			&& route.isEmpty() && routeSearch==null && !groundRouteUnavailable && intent!=Intent.EVADE
			&& goalDistance>Math.max(6,bot.getGameStats().getMovementSpeedFloat()*2)
			&& !(targetZ<bot.getZ()-1.25f && Math.hypot(targetX-bot.getX(),targetY-bot.getY())<=8)) {
			// MoveToTravelTargetAction leaves admitted motion to the native mover.
			// An idle world actor can consume a RAM route in this callback too,
			// using its own existing slice, rather than stopping for another tick.
			if(now<nextSearch){routeFailure=true;stopMovement();status="world ground route unavailable";return false;}
			planRoute(actualPosition,goal,false,now);
		}
		prefetchAhead(goal,now);
		if (routeSearch!=null && (routeSearch.pending() || worldMovement)) {
			// Ground planning supersedes the speculative height search. Its old
			// ticket must not sit ahead of a branch that can no longer consume it.
			cancelTicket(heightSearchToken);if(route.isEmpty()){cancelTicket(localSearchToken);localOrigin=null;}
			// Expiry yields the current edge cursor, rather than losing the search.
			// Charge measured work to this control domain, preserving its queued turns.
			try(var lease=routeSearch.pending()?terrain.begin(searchToken,terrainPriority(goalDistance)):null) {
			 if(lease!=null) {
				long deadline = lease.deadlineNanos();
				int previousProbes=routeSearch.probed();
				routeSearch.advance((from, x, y) -> {
					Vector3f result = PlayerBotWater.walk(bot,bot.getWorldId(), bot.getInstanceId(), from.x(), from.y(), from.z(), x, y, goal.z());
					Point point = result == null ? null : new Point(result.getX(), result.getY(), result.getZ());
					return point != null && PlayerBotHazards.safePath(from, point, hazards) ? point : null;
				},128, () -> System.nanoTime() >= deadline);
				if(routeSearch.probed()>previousProbes)searchProgress=now;
			 }
			}
			if(routeSearch.pending()) {
				terrain.request(searchToken,terrainPriority(goalDistance));
				if(route.isEmpty()){status="planning supported ground route";holdOrCoast(goal);return true;}
			} else {
				if(worldMovement && lookahead && routeSearch.route().isEmpty() && !route.isEmpty()) {
					// The future endpoint failed; the mover still owns a safe prefix.
					// Upstream TravelTarget bounds movement retries before cooldown.
					// Retry locally without a shared queue or clearing that prefix.
					clearSearch();lookahead=false;partialRoute=true;
					continuationFailures++;continuationUnavailable=continuationFailures>=6;
					nextContinuation=now+Math.min(2000,200L<<Math.min(continuationFailures-1,3));
				} else if(routeSearch.route().isEmpty() && route.isEmpty()) {
					if(routeSearch.reason().startsWith("already at prepared destination")) {
						status=routeSearch.reason();clearSearch();lookahead=partialRoute=false;
						groundRouteUnavailable=false;cancelTicket(searchToken);
					} else {
						if(!routeSearch.reason().startsWith("route recently unreachable"))PlayerBotRouteSearch.failed(bot.getWorldId(),routeSearch.start(),routeSearch.finalGoal());
						status=routeSearch.reason();clearSearch();lookahead=partialRoute=false;
						// Exhausted walking must yield to the existing bounded native jump
						// adapter instead of returning before that branch on every retry.
						groundRouteUnavailable=true;nextSearch=now+3000;cancelTicket(searchToken);stopMovement();
						cancelTicket(localSearchToken);localOrigin=null;nextHeightSearch=0;
					}
				} else {
					if(worldMovement){continuationFailures=0;nextContinuation=0;continuationUnavailable=false;}
					groundRouteUnavailable=false;
					if(!routeSearch.route().isEmpty())PlayerBotRouteSearch.succeeded(bot.getWorldId(),routeSearch.start(),routeSearch.finalGoal());
					boolean fresh=route.isEmpty();Point planned=routeSearch.start();
					partialRoute=routeSearch.partial();route.addAll(routeSearch.route());status=routeSearch.reason();clearSearch();lookahead=false;
					if(fresh)dropPassedCorners(planned);
					// Skip already-reached leading corners (<0.2 m) before step selection rejects <0.15 m
					// and wipes the entire valid route (reproduced on Terath portal 3004402 -> 701452).
					while(!walkRouteOwned && route.size()>1 && PositionUtil.getDistance(bot,route.peekFirst().x(),route.peekFirst().y(),route.peekFirst().z())<.2){route.removeFirst();routeHeadIndex++;}
					nextSearch=partialRoute?0:now+3000;lastProgress=now;
				}
			}
		} else cancelTicket(searchToken);
		prefetchAhead(goal,now);
		// The native mover still checks floor/body/doors every200ms. A pending
		// future query cannot stop that earned edge or repeatedly re-prove it in
		// the shared planning quota while other actors are waiting for a route.
		if(refreshWalk() && retainingPublishedMove(goal,now)) {
			cancelTicket(localSearchToken);cancelTicket(heightSearchToken);localOrigin=null;
			status="following local route";return true;
		}
		double walkingHorizon=Math.max(6,bot.getGameStats().getMovementSpeedFloat()*2);
		boolean nearbyDescent=targetZ<bot.getZ()-1.25f && Math.hypot(targetX-bot.getX(),targetY-bot.getY())<=8;
		// MovementActions::SearchForBestPath: normal travel obtains a corridor
		// before walking. Only an entire short direct connection may avoid it;
		// clipped goalward steps are not a substitute for going around obstacles.
		if(route.isEmpty() && intent!=Intent.EVADE && goalDistance>walkingHorizon && !nearbyDescent && !groundRouteUnavailable) {
			if(PlayerBotConfig.NAVIGATION_MEMORY_FIRST && PlayerBotConfig.NAVMESH_ENABLED)
				return beginGroundRoute(actualPosition,goal,goalDistance,now);
			// WoW MovePoint/MoveChase: when a straight walk reaches the goal, walk
			// it. One native probe replaces a queued grid/mesh search; the mover
			// still checks every step and hands a blocked walk back for planning.
			// Long trips first try a straight 40 m leg toward the goal: in open
			// terrain bots keep walking without queueing, and only a blocked leg
			// (wall, cliff, building) is sent to the shared route planner.
			boolean whole=goalDistance<=60;
			double leg=whole?1:40/goalDistance;
			float legX=bot.getX()+(float)((targetX-bot.getX())*leg),legY=bot.getY()+(float)((targetY-bot.getY())*leg),legZ=bot.getZ()+(float)((targetZ-bot.getZ())*leg);
			// A wall on the loaded navmesh means the straight leg is blocked: plan a
			// route without spending the long native collision probe on it.
			if(Boolean.TRUE.equals(PlayerBotMeshRoute.lineBlocked(bot.getWorldId(),actualPosition,new Point(legX,legY,legZ))))
				return beginGroundRoute(actualPosition,goal,goalDistance,now);
			Vector3f straight=PlayerBotWater.walk(bot,bot.getWorldId(),bot.getInstanceId(),
				bot.getX(),bot.getY(),bot.getZ(),legX,legY,legZ);
			if(straight!=null && Float.isFinite(straight.x) && Float.isFinite(straight.y) && Float.isFinite(straight.z)
				&& Math.hypot(straight.x-legX,straight.y-legY)<=.3 && (!whole || Math.abs(straight.z-targetZ)<=1.5)
				&& PlayerBotHazards.safePath(actualPosition,new Point(straight.x,straight.y,straight.z),hazards)) {
				route.addLast(new Point(straight.x,straight.y,straight.z));partialRoute=false;lastProgress=now;
			} else return beginGroundRoute(actualPosition,goal,goalDistance,now);
		}
		if (!route.isEmpty()) { Point waypoint = route.peekFirst(); targetX = waypoint.x(); targetY = waypoint.y(); targetZ = waypoint.z(); }
		double angle = Math.toDegrees(Math.atan2(targetY - bot.getY(), targetX - bot.getX()));
		float distance = (float) Math.min(Math.max(6,bot.getGameStats().getMovementSpeedFloat()*2), Math.hypot(targetX - bot.getX(), targetY - bot.getY()));
		Point origin=new Point(bot.getX(),bot.getY(),bot.getZ()),segmentGoal=new Point(targetX,targetY,targetZ);
		boolean summonSteer = route.isEmpty() && bot instanceof com.aionemu.gameserver.model.gameobjects.Summon;
		int[] offsets=route.isEmpty() && intent==Intent.EVADE?new int[]{0,30,-30,60,-60,90,-90}:summonSteer?new int[]{0,30,-30,60,-60}:new int[]{0};
		if(!origin.equals(localOrigin) || !segmentGoal.equals(localGoal) || !hazards.equals(localHazards) || localLimit!=offsets.length) {
			cancelTicket(localSearchToken);localOrigin=origin;localGoal=segmentGoal;localHazards=hazards;localLimit=offsets.length;localCursor=heightCursor=0;heightSearch=null;localBest=null;localScore=Double.NEGATIVE_INFINITY;
		}
		if(localCursor<offsets.length) {
			// Local steering is terrain planning too. Retain the candidate cursor
			// across measured slices instead of bypassing the route work quota.
			cancelTicket(heightSearchToken);
			// One goalward probe costs the same as a single native mover step. Like
			// WoW's MovePoint it never queues behind other bots' planning; only the
			// multi-candidate evasion fan keeps the shared terrain quota.
			boolean single=offsets.length==1 || summonSteer && localCursor==0;
			try(var lease=single?null:terrain.begin(localSearchToken,terrainPriority(goalDistance))) {
			 if(!single && lease==null){status="waiting to plan supported step";return true;}
			 long deadline=single?Long.MAX_VALUE:lease.deadlineNanos();
			 while(localCursor<offsets.length && System.nanoTime()<deadline) {
				int offset=offsets[localCursor++];
				double radians = Math.toRadians(angle + offset);
				float x = bot.getX() + (float) Math.cos(radians) * distance;
				float y = bot.getY() + (float) Math.sin(radians) * distance;
				Vector3f collision = PlayerBotWater.walk(bot,bot.getWorldId(), bot.getInstanceId(), bot.getX(), bot.getY(), bot.getZ(), x, y, targetZ);
				if(collision==null)continue;
				float wantedX=x,wantedY=y;x=collision.x;y=collision.y;float z=collision.z;
				if(!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)
					|| Math.hypot(x-bot.getX(),y-bot.getY())<.15 && z>=bot.getZ()-1.25f)continue;
				if(intent!=Intent.EVADE && !(summonSteer && offset!=0) && (Math.hypot(x-wantedX,y-wantedY)>.15
					|| intent!=Intent.FOLLOW && Math.hypot(wantedX-targetX,wantedY-targetY)<.15 && Math.abs(z-targetZ)>.75))continue;
				if(summonSteer && offset!=0 && Math.hypot(x-bot.getX(),y-bot.getY())<.4)continue;
				Point candidate=new Point(x,y,z);
				if(!PlayerBotHazards.safePath(origin,candidate,hazards))continue;
				double score=-PositionUtil.getDistance(x,y,z,targetX,targetY,targetZ)-Math.abs(offset)*.015;
				if(score>localScore){localScore=score;localBest=candidate;}
				if(offset==0 && Math.hypot(x-wantedX,y-wantedY)<.1){localCursor=offsets.length;break;}
				if(single)break;
			 }
			}
			if(localCursor<offsets.length){terrain.request(localSearchToken,terrainPriority(goalDistance));status="planning supported step";return true;}
			cancelTicket(localSearchToken);
		}
		Point best=localBest;
		// A blocked approach on the same/higher floor needs a route around the
		// structure first. Exhaustive jump candidates cannot climb a whole storey
		// and previously delayed the only useful walking search for minutes.
		if(best==null && (intent==Intent.FOLLOW_TRAIL || intent==Intent.FOLLOW) && !groundRouteUnavailable && targetZ>=bot.getZ()-.75f)
			return beginGroundRoute(origin,goal,goalDistance,now);
		if(best==null && !route.isEmpty()) {
			// Replan a freshly obstructed corridor instead of pressing against its
			// corner until the generic four-second movement timeout expires.
			discardLookahead();clearRoute();partialRoute=false;progressWaypoint=null;nextSearch=0;
		}
		double localGoalDistance=PositionUtil.getDistance(origin.x(),origin.y(),origin.z(),targetX,targetY,targetZ);
		boolean improvingStep=best!=null && PositionUtil.getDistance(best.x(),best.y(),best.z(),targetX,targetY,targetZ)
			<localGoalDistance-.4;
		// Walking retains its strict slope/step rules. A separate supported ballistic arc
		// handles nearby height changes/gaps without making cliffs into walkable edges.
		if(bot instanceof Player player && player.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController mover
			&& route.isEmpty() && now>=nextHeightSearch && !improvingStep) {
			routeWorld=bot.getWorldId();routeInstance=bot.getInstanceId();
			try(var lease=terrain.begin(heightSearchToken,terrainPriority(goalDistance))) {
			 if(lease==null){status="waiting to plan supported height traversal";return true;}
			 {
				long deadline=lease.deadlineNanos();
				float speed=com.aionemu.gameserver.utils.stats.StatFunctions.adjustStatByMovementModifier(bot,
					com.aionemu.gameserver.model.stats.container.StatEnum.SPEED,bot.getGameStats().getMovementSpeedFloat());
				boolean descending=targetZ<bot.getZ()-.3f;
				int candidates=(descending?HEIGHT_DIRECTIONS.length:ASCENDING_HEIGHT_DIRECTIONS)*HEIGHT_REACHES.length;
				while(heightCursor<candidates && System.nanoTime()<deadline) {
					int offset=HEIGHT_DIRECTIONS[heightCursor/HEIGHT_REACHES.length];float reach=HEIGHT_REACHES[heightCursor%HEIGHT_REACHES.length];
					// A destination almost directly below an edge still needs enough
					// horizontal clearance for the body to leave its supporting ledge.
					// The old half-metre clamp repeated the same obstructed endpoint
					// for every reach, and its forward fan could never go around a lip.
					double radians=Math.toRadians(angle+offset);float span=descending?reach:(float)Math.min(reach,Math.max(.5,Math.hypot(targetX-bot.getX(),targetY-bot.getY())));
					float x=bot.getX()+(float)Math.cos(radians)*span,y=bot.getY()+(float)Math.sin(radians)*span;
					if(heightSearch==null)heightSearch=GeoService.getInstance().searchPlayerBotHeightTraversal(bot.getWorldId(),bot.getInstanceId(),bot.getX(),bot.getY(),bot.getZ(),x,y,targetZ,speed);
					var plan=heightSearch.advance(deadline);
					if(!heightSearch.done())break;
					heightSearch=null;heightCursor++;
					if(plan==null || now<noClimbUntil && plan.endZ()>bot.getZ()+.3f
						|| !usefulHop(offset,bot.getZ(),plan.endZ(),localGoalDistance,PositionUtil.getDistance(x,y,plan.endZ(),targetX,targetY,targetZ))
						|| PositionUtil.getDistance(x,y,plan.endZ(),targetX,targetY,targetZ)>=localGoalDistance-.4
						&& !(descending && plan.endZ()<bot.getZ()-1.25f && Math.abs(plan.endZ()-targetZ)<Math.abs(bot.getZ()-targetZ)-1.25f))continue;
					boolean safe=true;Point previous=new Point(plan.x(),plan.y(),plan.z());
					for(int sample=1;sample<=32;sample++){var p=plan.at(plan.seconds()*sample/32);Point next=new Point(p.x,p.y,p.z);
						if(!PlayerBotHazards.safePath(previous,next,hazards)){safe=false;break;}previous=next;}
					if(safe && PlayerBotWater.safe(bot,plan.z()) && mover.startHeightTraversal(plan)){cancelTicket(heightSearchToken);cancelTicket(localSearchToken);cancelTicket(approachSearchToken);localOrigin=null;nextHeightSearch=now+500;nextSearch=0;groundRouteUnavailable=false;routeFailure=false;discardLookahead();clearRoute();partialRoute=false;publishedGoal=null;status="jumping to verified landing";return true;}
				}
			 }
			}
			if(heightCursor<(targetZ<bot.getZ()-.3f?HEIGHT_DIRECTIONS.length:ASCENDING_HEIGHT_DIRECTIONS)*HEIGHT_REACHES.length){terrain.request(heightSearchToken,terrainPriority(goalDistance));status="planning supported height traversal";return true;}
			nextHeightSearch=now+500;
		}else cancelTicket(heightSearchToken);
		// Short direct movement/descent failed: retain a real route search instead
		// of repeatedly steering toward the same blocked world destination.
		if(route.isEmpty() && !improvingStep && goalDistance>.6 && now>=nextSearch) {
			return beginGroundRoute(origin,goal,goalDistance,now);
		}
		if (best == null) { if(terrain.waiting(heightSearchToken))return true;routeFailure=groundRouteUnavailable;localOrigin=null;discardLookahead();clearRoute();partialRoute=false; status = "blocked by geometry"; stopMovement(); return false; }
		status = route.isEmpty() ? "moving" : "following local route";
		byte heading = Math.hypot(best.x() - bot.getX(), best.y() - bot.getY()) < 0.001 ? bot.getHeading()
			: (byte) Math.floorMod((int) Math.round(Math.toDegrees(Math.atan2(best.y() - bot.getY(), best.x() - bot.getX())) / 3), 120);
		synchronized(bot.getMoveController()) {
			if(bot instanceof Player player)PlayerBotFollowIntent.clear(player);
			if(bot.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController mover) {
				// New publication follows current native proof. Same-generation tail
				// refresh above never resets this target or spends another local probe.
				walkGeneration++;routeHeadIndex=0;
				followTrailTail=null;
				if (intent==Intent.FOLLOW_TRAIL && route.isEmpty() && !trail.isEmpty() && trail.peekFirst().equals(goal)
					&& Math.hypot(best.x()-goal.x(),best.y()-goal.y())<.15 && Math.abs(best.z()-goal.z())<=.75) {
					route.addLast(best);
					followTrailTail=PlayerBotNavigationTrail.append(route,trail,goal,Math.max(6,bot.getGameStats().getMovementSpeedFloat()*2));
				}
				walkRouteOwned=!route.isEmpty() && Math.hypot(best.x()-route.peekFirst().x(),best.y()-route.peekFirst().y())<.15
					&& Math.abs(best.z()-route.peekFirst().z())<=.75;
				if(walkRouteOwned){route.removeFirst();route.addFirst(best);}
				var points=walkRouteOwned?walkPoints():java.util.List.of(new com.aionemu.gameserver.controllers.movement.PlayerBotMoveController.WalkPoint(0,best.x(),best.y(),best.z()));
				var safety=hazards;
				if(!mover.publishWalk(walkGeneration,points,(from,to)->PlayerBotHazards.safePath(new Point(from.x(),from.y(),from.z()),new Point(to.x(),to.y(),to.z()),safety)))return false;
				if(PlayerBotConfig.NAVIGATION_MEMORY_FIRST && intent==Intent.TRAVEL) {
					recordingStart=origin;recordingGoal=goal;recordingPoints=java.util.List.copyOf(points);recordingReached.clear();recordingCursor=0;
				}
			}else {
				bot.getMoveController().setNewDirection(best.x(),best.y(),best.z(),heading);
				bot.getMoveController().startMovingToDestination();
			}
		}
		cancelTicket(heightSearchToken);localOrigin=null;publishedGoal=goal;publishedDestination=best;publishedWorld=bot.getWorldId();publishedInstance=bot.getInstanceId();
		return true;
	}

	void stop() {
		if(PlayerBotConfig.NAVIGATION_WHOLE_ROUTE && wholeRoute!=null){
			if(bot.isSpawned() && !bot.isDead() && routeWorld==bot.getWorldId() && routeInstance==bot.getInstanceId()){
				wholeRoute.pause();
			}else{
				wholeRoute.close();wholeRoute=null;
			}
		}
		clearLeapSearch();cancelTicket(waterSearchToken); if(bot instanceof Player player)leavePlatformQueue(player);transportCongested=false;cancelTicket(searchToken);cancelTicket(heightSearchToken);cancelTicket(localSearchToken);cancelTicket(approachSearchToken);localOrigin=null;approachTarget=null;approachDestination=null;approachFallback=null;approachExhaustedPos=null;clearRoute();clearSearch();meshJourney.close();partialRoute=lookahead=routeFailure=groundRouteUnavailable=false;routeGoal=null;progressWaypoint=null;pausedAt=0;continuationFailures=0;nextContinuation=0;continuationUnavailable=false;stopMovement();status="ready";
	}
	/** A short rest/equipment/self-cast pause retains the same journey, not a new destination. */
	void pause() {
		if(PlayerBotConfig.NAVIGATION_WHOLE_ROUTE && wholeRoute!=null)wholeRoute.pause();
		if(pausedAt==0)pausedAt=System.currentTimeMillis();
		cancelTicket(searchToken);cancelTicket(heightSearchToken);cancelTicket(localSearchToken);cancelTicket(approachSearchToken);cancelTicket(roadSearchToken);
		localOrigin=null;approachTarget=null;approachDestination=null;approachFallback=null;approachExhaustedPos=null;
		// Do not reserve shared query capacity during an arbitrarily long recovery.
		if(routeSearch!=null && routeSearch.prepared()){clearSearch();lookahead=false;}
		meshJourney.pause();
		stopMovement();status="movement paused for native action";
	}
	static final float DREDGION_SAME_FLOOR_GAP=5f, DREDGION_MAX_SAME_FLOOR_DROP=4f;
	static final float DREDGION_RAMP_MAX_XY=15f, DREDGION_RAMP_MAX_DZ=10f;
	static boolean allowDredgionLedgeLeap(float botZ,float goalZ,float landZ) {
		return Math.abs(botZ-goalZ)>DREDGION_SAME_FLOOR_GAP || botZ-landZ<=DREDGION_MAX_SAME_FLOOR_DROP;
	}
	static boolean onDredgionArmoryGravityRamp(Point at) {
		boolean port=at.x()>=432f && at.x()<=446f;
		boolean stbd=at.x()>=530f && at.x()<=544f;
		return (port || stbd) && at.y()>=305f && at.y()<=324f && at.z()>=398f && at.z()<=415f;
	}
	static boolean suppressDredgionRampLedgeEscape(Point at,Point goal) {
		if(Math.abs(goal.z()-at.z())>DREDGION_RAMP_MAX_DZ)return false;
		if(onDredgionArmoryGravityRamp(at))return true;
		double xy=Math.hypot(goal.x()-at.x(),goal.y()-at.y());
		return xy<=DREDGION_RAMP_MAX_XY && at.y()>=240f && at.y()<=335f && at.z()>=398f && at.z()<=424f
			&& Math.abs(goal.z()-at.z())>=0.5f;
	}
	private void openRaksangEntranceDoor(Player player, Point goal, long now) {
		// Door 104 is the clickable, keyless jail door before the first seal.
		// The seal barriers and boss doors still require their native objectives.
		if (now < nextRaksangDoorCheck || !PositionUtil.isInRange(player, 825.378f, 867.146851f, 1209.82178f, 5))
			return;
		nextRaksangDoorCheck = now + 1000;
		var object = player.getWorldMapInstance().getObjectByStaticId(104);
		if (object instanceof StaticDoor door && !door.isOpen() && PositionUtil.isInRange(player, door, 5)
			&& door.getObjectTemplate().getKeyId() == 0
			&& door.getStates().contains(StaticDoorState.CLICKABLE)
			&& PositionUtil.getDistance(door, goal.x(), goal.y(), goal.z()) < PositionUtil.getDistance(player, goal.x(), goal.y(), goal.z()))
			StaticDoorService.getInstance().openStaticDoor(player, 104);
	}

	/** Runs ahead of all planning, so it holds no matter which layer has the bot stuck. */
	private boolean ledgeEscape(Point at,Point goal,double goalDistance,long now) {
		if(!(bot instanceof Player player) || !(player.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController mover))return false;
		// Walls and closed gates separate stacked rooms in Raksang. An unplanned
		// descent leaves the party on a different floor from its walking goal.
		if (player.getWorldId() == 300310000 && goal.z() >= at.z() - 2.5f) {
			clearLeapSearch();
			ledgeStall.clear();
			return false;
		}
		boolean dredgion=PlayerBotBattlegroundPlay.aboardAny(player);
		if(PlayerBotDredgion.aboard(player) && suppressDredgionRampLedgeEscape(at,goal)) {
			clearLeapSearch();
			ledgeStall.clear();
			return false;
		}
		boolean wanted=goalDistance>3 && !waitingForTransport() && !player.isInGlidingState() && !player.isTrading() && !player.isLooting()
			&& (dredgion || PlayerBotWater.safe(player,at.z()));
		var tier=PlayerBotLedgeLeap.tier(ledgeStall.observe(now,player.getWorldId(),player.getInstanceId(),at.x(),at.y(),at.z(),wanted));
		if(tier==PlayerBotLedgeLeap.Tier.NONE || leapSearch==null && now<nextLeapSearch) {
			if(tier==PlayerBotLedgeLeap.Tier.NONE)clearLeapSearch();
			return false;
		}
		// Inside Dredgion allow only wall/door-checked ballistic LEAP (capped by leapBudget);
		// never phase through bulkheads (GHOST) or teleport (RELOCATE).
		if(dredgion && (tier!=PlayerBotLedgeLeap.Tier.LEAP || leapBudget.spent(now) || !PlayerBotWater.safe(player,at.z()))) {
			clearLeapSearch();
			ledgeStall.clear();
			return false;
		}
		// People are watching in a town. A stuck bot there waits for the move to open ground instead of sinking through a floor.
		if(tier==PlayerBotLedgeLeap.Tier.GHOST && settled(player.getWorldId(),at)){clearLeapSearch();return false;}
		// Active siege participants must not ghost-phase through fortress walls or cobblestone ramps onto buried meshes.
		if(tier==PlayerBotLedgeLeap.Tier.GHOST && PlayerBotSieges.activeParticipant(player)){clearLeapSearch();return false;}
		if(leapBudget.spent(now) && leapsLimited(player)) {
			// Each leap only takes a lost bot further down. The planner moves it to a fresh camp instead.
			clearLeapSearch();ledgeStall.clear();goalLost=abandonGoal=true;
			// The spent budget stands until its window ends, so a bot that cannot be moved yet does not start leaping again.
			if(movable(player))lost=true;
			return false;
		}
		if(leapSearch==null || leapTier!=tier) {
			// The search earns a takeoff from this exact spot, so stop drifting away from it.
			stopMovement();cancelTicket(searchToken);cancelTicket(heightSearchToken);cancelTicket(localSearchToken);cancelTicket(approachSearchToken);
			float speed=com.aionemu.gameserver.utils.stats.StatFunctions.adjustStatByMovementModifier(player,
				com.aionemu.gameserver.model.stats.container.StatEnum.SPEED,player.getGameStats().getMovementSpeedFloat());
			var template=com.aionemu.gameserver.dataholders.DataManager.WORLD_MAPS_DATA.getTemplate(player.getWorldId());
			clearLeapSearch();leapTier=tier;
			leapSearch=GeoService.getInstance().searchPlayerBotLedgeLeap(player.getWorldId(),player.getInstanceId(),at.x(),at.y(),at.z(),goal.x(),goal.y(),speed,
				PlayerBotWater.minimumZ(player),tier,template!=null && template.isInstance(),player.getObjectId());
		}
		boolean pending=false;
		try(var lease=terrain.begin(leapSearchToken,terrainPriority(goalDistance))) {
			if(lease==null){status="waiting to plan ledge escape";return true;}
			var escape=leapSearch.advance(lease.deadlineNanos());
			if(!leapSearch.done()){pending=true;status="looking for a way off this ledge";return true;}
			clearLeapSearch();
			if(escape==null) {
				nextLeapSearch=now+LEAP_RETRY_MS;
				// A bot in a pit has only ground above it, and the move to open ground never goes up.
				// Like a spent leap budget, the planner moves it to a fresh camp instead of retrying forever.
				if(tier==PlayerBotLedgeLeap.Tier.RELOCATE && leapsLimited(player) && movable(player)) {
					ledgeStall.clear();goalLost=abandonGoal=true;lost=true;
					if(NO_LANDING_LOG.getAndIncrement()%50==0)
						org.slf4j.LoggerFactory.getLogger(PlayerBotNavigation.class).info("Playerbot ledge escape found no ground #{}: {} on map {} at {} {} {} goes to a field camp",
							NO_LANDING_LOG.get(),player.getName(),player.getWorldId(),at.x(),at.y(),at.z());
					return false;
				}
				// Nowhere open within reach: wait out another full cycle, not a search every second.
				if(tier==PlayerBotLedgeLeap.Tier.RELOCATE)ledgeStall.rewind(now,PlayerBotLedgeLeap.GHOST_MS);
				return false;
			}
			if(dredgion && !allowDredgionLedgeLeap(at.z(),goal.z(),escape.landing().z())) {
				nextLeapSearch=now+LEAP_RETRY_MS;
				ledgeStall.clear();
				return false;
			}
			boolean launched;
			if(escape.plan()!=null)launched=mover.startHeightTraversal(escape.plan());
			else {
				var land=escape.landing();
				com.aionemu.gameserver.services.teleport.TeleportService.teleportTo(player,player.getWorldId(),player.getInstanceId(),land.x(),land.y(),land.z(),player.getHeading());
				launched=true;
			}
			if(!launched){nextLeapSearch=now+LEAP_RETRY_MS;return false;}
			if(LEAP_LOG.getAndIncrement()%50==0)
				org.slf4j.LoggerFactory.getLogger(PlayerBotNavigation.class).info("Playerbot ledge escape #{} ({}): {} left map {} at {} {} {} for {} {} {}",
					LEAP_LOG.get(),tier,player.getName(),player.getWorldId(),at.x(),at.y(),at.z(),escape.landing().x(),escape.landing().y(),escape.landing().z());
			// Hopping straight back up the rock would only earn the same leap again.
			noClimbUntil=now+GOAL_RETRY_MS;
			abandonGoal=lastLeapGoal!=null && now-lastLeapAt<GOAL_RETRY_MS
				&& PositionUtil.getDistance(lastLeapGoal.x(),lastLeapGoal.y(),lastLeapGoal.z(),goal.x(),goal.y(),goal.z())<=.25;
			goalLost|=abandonGoal;leapBudget.spend(now);
			lastLeapGoal=goal;lastLeapAt=now;
			ledgeStall.clear();
			cancelTicket(searchToken);cancelTicket(heightSearchToken);cancelTicket(localSearchToken);cancelTicket(approachSearchToken);cancelTicket(roadSearchToken);
			if(wholeRoute!=null){wholeRoute.close();wholeRoute=null;}
			meshJourney.close();clearSearch();clearRoute();lookahead=partialRoute=groundRouteUnavailable=false;localOrigin=null;publishedGoal=null;nextSearch=0;
			lastProgress=now;status="leaping off a ledge";
			return true;
		}finally{if(pending)terrain.request(leapSearchToken,terrainPriority(goalDistance));}
	}
	/** A world bot on its own stops leaping once leaps get it nowhere. Parties and instances keep their own recovery. */
	private static boolean leapsLimited(Player player){return PlayerBotPopulationManager.global(player) && player.getPlayerGroup()==null && !player.isInAlliance() && !player.isInInstance();}
	private static boolean settled(int map,Point at){return map==110010000 || map==120010000 || !PlayerBotWardenBeats.field(map,at.x(),at.y(),at.z());}
	private static boolean movable(Player player){return !PlayerBotRoadDuty.assigned(player) && !PlayerBotFindGroup.committed(player);}
	private void clearLeapSearch(){cancelTicket(leapSearchToken);if(leapSearch!=null)leapSearch.close();leapSearch=null;leapTier=PlayerBotLedgeLeap.Tier.NONE;}
	private void discardLookahead() { if(lookahead){cancelTicket(searchToken);clearSearch();lookahead=false;} }
	private boolean prepareJump(Player player,com.aionemu.gameserver.controllers.movement.PlayerBotMoveController mover,
		PlayerBotRoadNetwork.Jump jump,Point origin,double goalDistance,long now) {
		// A funded ballistic search owns a stable takeoff; do not leave a previous
		// corridor walking while its body/landing proof is sliced across callbacks.
		stopMovement();cancelTicket(searchToken);cancelTicket(localSearchToken);cancelTicket(approachSearchToken);
		clearSearch();clearRoute();lookahead=partialRoute=false;localOrigin=null;
		if(!player.canPerformMove() || player.isCasting() || player.isTrading() || player.isLooting()) {
			cancelTicket(heightSearchToken);status="waiting for native jump admission";return true;
		}
		float speed=com.aionemu.gameserver.utils.stats.StatFunctions.adjustStatByMovementModifier(player,
			com.aionemu.gameserver.model.stats.container.StatEnum.SPEED,player.getGameStats().getMovementSpeedFloat());
		if(preparedJump!=jump || preparedJumpOrigin==null
			|| PositionUtil.getDistance(origin.x(),origin.y(),origin.z(),preparedJumpOrigin.x(),preparedJumpOrigin.y(),preparedJumpOrigin.z())>.05
			|| Math.abs(speed-preparedJumpSpeed)>.01) {
			cancelTicket(heightSearchToken);preparedJump=jump;preparedJumpOrigin=origin;preparedJumpSpeed=speed;
			preparedJumpSearch=GeoService.getInstance().searchPlayerBotHeightTraversal(player.getWorldId(),player.getInstanceId(),
				origin.x(),origin.y(),origin.z(),jump.end().x(),jump.end().y(),jump.end().z(),speed);
		}
		boolean pending=false;
		try(var lease=terrain.begin(heightSearchToken,terrainPriority(goalDistance))) {
			if(lease==null){status="waiting to prove prepared jump or drop";return true;}
			var plan=preparedJumpSearch.advance(lease.deadlineNanos());
			if(!preparedJumpSearch.done()) {
				pending=true;status="proving prepared jump or drop";return true;
			}
			boolean safe=plan!=null && plan.valid() && PlayerBotWater.safe(bot,plan.z())
				&& PositionUtil.getDistance(plan.endX(),plan.endY(),plan.endZ(),jump.end().x(),jump.end().y(),jump.end().z())<=.4;
			if(safe) {
				Point previous=new Point(plan.x(),plan.y(),plan.z());
				for(int sample=1;sample<=32;sample++) {
					var at=plan.at(plan.seconds()*sample/32);Point next=new Point(at.x,at.y,at.z);
					if(!PlayerBotHazards.safePath(previous,next,hazards)){safe=false;break;}previous=next;
				}
			}
			if(safe) {
				// Transient admission loss is not evidence that this geometric arc
				// is obstructed. The native mover repeats landing and speed checks.
				if(!player.canPerformMove() || player.isCasting() || player.isTrading() || player.isLooting())return true;
				if(mover.startHeightTraversal(plan)) {
					meshJourney.markJumpLaunched();cancelTicket(heightSearchToken);nextHeightSearch=now+500;
					status="traversing native-proved prepared jump or drop";return true;
				}
			}
			meshJourney.rejectJump(origin);cancelTicket(heightSearchToken);routeFailure=false;groundRouteUnavailable=false;nextSearch=0;
			status="prepared jump obstructed; replanning directed route";return true;
		}finally{if(pending)terrain.request(heightSearchToken,terrainPriority(goalDistance));}
	}
	private void leavePlatformQueue(Player player){
		PlayerBotPlatformQueue.leave(player);queuedPlatform=null;platformQueuePoint=null;platformQueueRank=-2;
		platformQueueDistance=Double.POSITIVE_INFINITY;platformQueueProgressAt=0;platformQueueFailures=0;cancelTicket(localSearchToken);
	}
	private boolean blockedPlatformQueue(Player player,PlayerBotAnimatedLinks.Ride ride,long now){
		blockedPlatform=ride;blockedPlatformWorld=player.getWorldId();blockedPlatformInstance=player.getInstanceId();blockedPlatformUntil=now+45000;
		leavePlatformQueue(player);transportCongested=true;routeFailure=true;stopMovement();status="lift approach obstructed; released queue position";return false;
	}
	private boolean platformQueue(Player player,com.aionemu.gameserver.controllers.movement.PlayerBotMoveController mover,PlayerBotAnimatedLinks.Ride ride,long now,double goalDistance){
		int rank=PlayerBotPlatformQueue.enter(player,ride,now);transportCongested=rank<0;
		if(rank<0)return blockedPlatformQueue(player,ride,now);
		boolean embark=rank==0 && PlayerBotPlatformRide.docking(ride) && PlayerBotPlatformRide.available(player,ride);
		// The front passenger waits at the static shore, even while the cabin is
		// away. A short docking window must not reverse that approach every cycle.
		int place=rank;var shore=ride.from().ground();
		if(place!=platformQueueRank){PlayerBotPlatformQueue.releaseSlot(player,ride);platformQueueRank=place;platformQueuePoint=null;nextPlatformQueueProbe=0;platformQueueProgressAt=0;platformQueueDistance=Double.POSITIVE_INFINITY;}
		// Waiting for a docking phase must not repeatedly discard an unfunded
		// shore proof. Its queued turn belongs to this unchanged lift approach.
		// A boarding-only request, however, is no longer useful once it departs.
		if(platformQueuePoint!=null && !embark)cancelTicket(localSearchToken);
		if(platformQueuePoint==null){
			if(now<nextPlatformQueueProbe)return true;
			var lease=terrain.begin(localSearchToken,terrainPriority(goalDistance));
			if(lease==null)return true;
			try(lease){
				nextPlatformQueueProbe=now+1000;
				boolean occupied=false;
				var frame=ride.entity().at(ride.from().time(),0);double[] deck=frame.point(ride.part(),ride.local());
				double dx=shore.x()-deck[0],dy=shore.y()-deck[1],length=Math.hypot(dx,dy);
				if(length<.01){dx=1;dy=0;length=1;}dx/=length;dy/=length;
				for(int attempt=0;attempt<(rank==0?1:6);attempt++){
					double back=rank==0?0:1.2+(rank/3)*1.2+attempt*.35,side=rank==0?0:(rank%3-1)*1.2;
					float x=(float)(shore.x()+dx*back-dy*side),y=(float)(shore.y()+dy*back+dx*side);
					var point=PlayerBotWater.walk(bot,player.getWorldId(),player.getInstanceId(),player.getX(),player.getY(),player.getZ(),x,y,shore.z());
					if(point!=null && Math.hypot(point.x-x,point.y-y)<.3 && Math.abs(point.z-shore.z())<.5
						&& PlayerBotHazards.safePath(new Point(player.getX(),player.getY(),player.getZ()),new Point(point.x,point.y,point.z),hazards)){
						var candidate=new Point(point.x,point.y,point.z);
						if(PlayerBotPlatformQueue.reserve(player,ride,candidate)){platformQueuePoint=candidate;break;}
						occupied=true;
					}
				}
				// Only a funded geometry failure counts; waiting for compute or an
				// authored lift cycle cannot evict a healthy passenger from the queue.
				if(platformQueuePoint==null && !occupied && ++platformQueueFailures>=3)return blockedPlatformQueue(player,ride,now);
			}finally{cancelTicket(localSearchToken);}
		}
		if(platformQueuePoint==null){stopMovement();status="waiting for safe lift queue space";return true;}
		double distance=PositionUtil.getDistance(player,platformQueuePoint.x(),platformQueuePoint.y(),platformQueuePoint.z());
		if(distance>.25){
			if(distance<platformQueueDistance-.2 || platformQueueProgressAt==0){platformQueueDistance=distance;platformQueueProgressAt=now;}
			else if(now-platformQueueProgressAt>10000){
				PlayerBotPlatformQueue.releaseSlot(player,ride);platformQueuePoint=null;platformQueueProgressAt=0;stopMovement();
				if(++platformQueueFailures>=3)return blockedPlatformQueue(player,ride,now);
				status="rechecking obstructed lift approach";return true;
			}
			if(!mover.isInMove() || PositionUtil.getDistance(mover.getTargetX2(),mover.getTargetY2(),mover.getTargetZ2(),platformQueuePoint.x(),platformQueuePoint.y(),platformQueuePoint.z())>.1){
				mover.setNewDirection(platformQueuePoint.x(),platformQueuePoint.y(),platformQueuePoint.z(),player.getHeading());mover.startMovingToDestination();
			}
			status="walking to lift queue position";return true;
		}
		stopMovement();status="waiting for moving platform in spaced queue";
		platformQueueProgressAt=0;
		if(embark && now>=nextPlatformBoardProbe){
			var lease=terrain.begin(localSearchToken,terrainPriority(goalDistance));
			if(lease==null)return true;
			try(lease){
				nextPlatformBoardProbe=now+1000;
				if(mover.startPlatform(PlayerBotPlatformRide.plan(player,ride,hazards))){leavePlatformQueue(player);status="riding authored moving platform";}
				else if(++platformQueueFailures>=3)return blockedPlatformQueue(player,ride,now);
			}finally{cancelTicket(localSearchToken);}
		}
		return true;
	}
	private PlayerBotWholeRoute newWholeRoute(com.aionemu.gameserver.controllers.movement.PlayerBotMoveController mover){
		return new PlayerBotWholeRoute(new PlayerBotWholeRoute.Environment(){
			public int world(){return bot.getWorldId();}
			public int instance(){return bot.getInstanceId();}
			public Point position(){return new Point(bot.getX(),bot.getY(),bot.getZ());}
			public float minimumZ(){return PlayerBotWater.minimumZ(bot);}
			public Point ground(Point point){
				float floor=GeoService.getInstance().playerBotStaticFloor(world(),instance(),point.x(),point.y(),point.z()+2.5f,point.z()-2.5f);
				return Float.isFinite(floor) && floor>=minimumZ()?new Point(point.x(),point.y(),floor):null;
			}
			public boolean safe(Point from,Point to){
				return PlayerBotHazards.safePath(from,to,hazards)
					&& (!(com.aionemu.gameserver.configs.main.PlayerBotWardenConfig.ENABLED && bot instanceof Player warden)
						|| PlayerBotRoadDuty.permitsSegment(warden,from.x(),from.y(),from.z(),to.x(),to.y(),to.z()));
			}
			public boolean reachable(Point from,Point to){
				var end=PlayerBotWater.walk(bot,world(),instance(),from.x(),from.y(),from.z(),to.x(),to.y(),to.z());
				return end!=null && Float.isFinite(end.z) && Math.hypot(end.x-to.x(),end.y-to.y())<=.15 && Math.abs(end.z-to.z())<=2;
			}
			public com.aionemu.gameserver.controllers.movement.PlayerBotMoveController.WalkStatus walkStatus(){return mover.walkStatus();}
			public boolean publish(long generation,java.util.List<com.aionemu.gameserver.controllers.movement.PlayerBotMoveController.WalkPoint> points){
				return mover.publishWalk(generation,points,(from,to)->safe(new Point(from.x(),from.y(),from.z()),new Point(to.x(),to.y(),to.z())),false);
			}
			public long nextGeneration(){walkGeneration=Math.max(walkGeneration,mover.walkStatus().generation())+1;return walkGeneration;}
			public void abort(long generation){mover.cancelWalk(generation);}
		},PlayerBotMeshRoute.relocationStore(),meshAdmission,terrain);
	}
	private void stopMovement() {
		publishedGoal=null;publishedDestination=null;
		if (bot.getMoveController() instanceof com.aionemu.gameserver.controllers.movement.PlayerBotMoveController mover) {
			if (mover.hasPendingMotion()) mover.abortMove();
		} else if (bot.getMoveController().isInMove()) {
			bot.getMoveController().abortMove();
		}
	}
	String status() { return waitingForTerrainWork()?"waiting for terrain work budget":status; }
}
