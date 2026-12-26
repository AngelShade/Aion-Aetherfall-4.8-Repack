package com.aionemu.gameserver.services.dynamicevents;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import com.aionemu.gameserver.model.Race;

/** One running chain. Every field is guarded by the event's own monitor. */
public final class DynamicEvent {

	public record Spot(float x, float y, float z) {
		public double distance(float ox, float oy, float oz) {
			return Math.sqrt(Math.pow(x - ox, 2) + Math.pow(y - oy, 2) + Math.pow(z - oz, 2));
		}
	}

	/** Where and for whom the chain runs: the calling Warden's beat and the camp it points to. */
	public record Anchor(int map, int instance, Race race, int level, int warden, String wardenName, String beat, String road,
		Spot start, List<Spot> roadSpots) {
	}

	/** Damage share, in percent of each defeated monster's health, summed over the chain (stage resets nothing). */
	static final class Contribution {
		final int id;
		final boolean bot;
		final String name;
		double chain, stage, boss;

		Contribution(int id, boolean bot, String name) {
			this.id = id;
			this.bot = bot;
			this.name = name;
		}
	}

	final long key;
	final EventChain chain;
	final Anchor anchor;
	final EventSpawns.Pool pool;
	EventChain.Stage stage;
	Spot spot;
	long stageStarted, stageEnds;
	boolean preparing, prepHalfSaid;
	long prepStarted, prepEnds;
	int prepSeconds;
	int required, defeated, quartersSaid, phase, ambushes, stagesWon, spawnFailures;
	boolean leaderDown, hadBoss, awaitingArrival, won;
	boolean bossTimerExtended, bossAssaultLive;
	long bossRallySince, lastBossReinforceAt;
	int bossLowestHp = 100;
	long wardenDownSince;
	int wardenReviveBeacon;
	/** Temporary native party formed for solo players joining a BOSS stage; auto-disbands when the fight ends. */
	volatile com.aionemu.gameserver.model.team.group.PlayerGroup eventGroup;
	/** Solo humans auto-added to eventGroup (object ids), their last-in-area timestamp, and opt-outs after leaving. */
	final Set<Integer> eventPartyHumans = new HashSet<>();
	final Map<Integer, Long> eventPartyAway = new HashMap<>();
	final Set<Integer> eventPartyDeclined = new HashSet<>();
	/** Monsters of this stage still standing (object ids). */
	final Set<Integer> alive = ConcurrentHashMap.newKeySet();
	/** Destructible objective targets of a DESTROY stage (object ids; subset of alive). */
	final Set<Integer> targets = ConcurrentHashMap.newKeySet();
	/** Interactive captives or collectible objects of RESCUE / COLLECT stages (object ids). */
	final Set<Integer> objects = ConcurrentHashMap.newKeySet();
	/** Defendable friendly objective NPC id (0 when protecting the Warden directly), and whether it fell. */
	int defendTarget;
	boolean defendDown;
	/** Destination spot for RESCUE escort sub-phase. */
	Spot goal;
	boolean rescueEscorting, captureContested;
	long nextWaveAt, nextAutoWorkAt;
	/** Monsters of this stage still to arrive. */
	int pending;
	int boss;
	final Map<Integer, Contribution> contributions = new HashMap<>();
	/** Players told they joined (object ids). */
	final Set<Integer> joined = new HashSet<>();
	final Set<Integer> recruits = new HashSet<>();
	/** Journal entry holders (EventJournal): player id to when they were last in the area. */
	final Map<Integer, Long> shown = new HashMap<>();
	/** Players who abandoned the journal entry: it is not shown to them again for this event. */
	final Set<Integer> declined = new HashSet<>();
	/** Finished parts of the chain, as the journal lists them. */
	final List<String> history = new ArrayList<>();
	String cardKey = "";
	int cardRevision;
	/** Set once the event ended: the result line the journal shows until it removes the entry. */
	String outcome;
	/** Zone meta ID when this event is a meta pre-event or World Boss; null for ordinary chains. */
	String metaId;
	/** True when this event is the Zone Meta World Boss encounter. */
	boolean metaBoss;
	/** True when an active World Boss adopted an already-present native world spawn instead of creating a duplicate. */
	boolean adoptedBoss;
	/** The held road this event retakes (a chain with trigger "occupied"), else null. */
	EventWorld.Hold hold;
	/** Boss phase shield (Guild Wars 2's Shadow Behemoth): the leader cannot be harmed while its phase reinforcements stand. */
	boolean shielded;
	final Set<Integer> phaseAdds = new HashSet<>();
	int phaseTotal;
	EventSpawns.Scaling bossScaling;
	long nextRescale;
	volatile boolean finished;

	DynamicEvent(long key, EventChain chain, Anchor anchor, EventSpawns.Pool pool, long now) {
		this.key = key;
		this.chain = chain;
		this.anchor = anchor;
		this.pool = pool;
		this.spot = anchor.start();
	}

	public long key() {
		return key;
	}

	public String title() {
		return chain == null ? "" : chain.title;
	}

	public Anchor anchor() {
		return anchor;
	}

	public synchronized List<Integer> participantBotIds() {
		var ids = new ArrayList<Integer>(recruits.size() + 1);
		if (anchor.warden() > 0)
			ids.add(anchor.warden());
		ids.addAll(recruits);
		return List.copyOf(ids);
	}

	public boolean destroyTarget(int objectId) {
		return targets.contains(objectId);
	}

	public synchronized boolean phaseAdd(int objectId) {
		return phaseAdds.contains(objectId);
	}

	public synchronized Spot spot() {
		return spot;
	}

	public boolean finished() {
		return finished;
	}

	public boolean metaBoss() {
		return metaBoss;
	}

	public int bossObjectId() {
		return boss;
	}

	/** True while a spawned boss waits for bots to rally together before charging in. */
	public synchronized boolean bossRallyHold() {
		return stage != null && stage.kind() == EventChain.Type.BOSS && !awaitingArrival && !bossAssaultLive;
	}

	/** Safe staging position ~26 m outside the boss camp back toward the starting road so bots form up instead of dying singly. */
	public synchronized Spot rallySpot() {
		return rallySpot(pool == null ? spot : pool.camp(), anchor == null ? null : anchor.start());
	}

	static Spot rallySpot(Spot camp, Spot start) {
		if (camp == null)
			return start;
		if (start != null) {
			double dx = start.x() - camp.x(), dy = start.y() - camp.y();
			double dist = Math.hypot(dx, dy);
			if (dist >= 12.0) {
				double pull = Math.min(26.0, dist * 0.65);
				float t = (float) (pull / dist);
				return new Spot(camp.x() + (float) (dx * t), camp.y() + (float) (dy * t), camp.z() + (start.z() - camp.z()) * t);
			}
			if (dist > 1.0) {
				float t = (float) (24.0 / dist);
				return new Spot(camp.x() + (float) (dx * t), camp.y() + (float) (dy * t), camp.z());
			}
		}
		return new Spot(camp.x() + 24f, camp.y(), camp.z());
	}

	public synchronized int defendTarget() {
		return defendTarget;
	}

	public synchronized EventChain.Type stageKind() {
		return stage == null ? null : stage.kind();
	}

	public synchronized boolean preparing() {
		return preparing;
	}

	public synchronized double botHoldRange() {
		if (preparing)
			return 6;
		var kind = stageKind();
		return kind == EventChain.Type.ESCORT || kind == EventChain.Type.DEFEND
			|| kind == EventChain.Type.RESCUE || kind == EventChain.Type.CAPTURE ? 6 : 8;
	}

	public synchronized double wardenHoldRange() {
		if (preparing)
			return 4;
		var kind = stageKind();
		return kind == EventChain.Type.ESCORT || kind == EventChain.Type.DEFEND
			|| kind == EventChain.Type.RESCUE || kind == EventChain.Type.CAPTURE ? 5 : 6;
	}

	/** The stage's spot the Warden heads for: camp on ESCORT, destination on RESCUE escort, else the event's current spot. */
	public synchronized Spot wardenGoal() {
		if (stage == null)
			return spot;
		return switch (stage.kind()) {
			case ESCORT -> pool.camp();
			case RESCUE -> rescueEscorting && goal != null ? goal : spot;
			default -> spot;
		};
	}

	/** Per-second CAPTURE progress change: +1 for 1-2 defenders, +2 for 3+ uncontested, -1 if undefended with attackers, 0 contested/empty. */
	static int captureDelta(int defenders, int attackers) {
		if (defenders > 0 && attackers == 0)
			return defenders >= 3 ? 2 : 1;
		return defenders == 0 && attackers > 0 ? -1 : 0;
	}

	public synchronized boolean monster(int objectId) {
		return alive.contains(objectId);
	}

	/** Participants for scaling: each player counts 1, each bot the configured weight; capped like Guild Wars 2 (10 normal, more for group events). */
	static double participants(int humans, int bots, int botWeightPercent) {
		return Math.max(1, humans + bots * Math.clamp(botWeightPercent, 0, 100) / 100d);
	}

	static double capped(double participants, boolean group, int cap, int groupCap) {
		return Math.min(participants, Math.max(1, group ? groupCap : cap));
	}

	/**
	 * Live KILL scaling: the stage's target for the participants now, never below what was already defeated or is standing.
	 * Returns the new required count; what is still to arrive is required - defeated - standing.
	 */
	static int liveRequired(int target, int defeated, int standing) {
		return Math.max(target, defeated + standing);
	}

	/** count + perParticipant% for each participant beyond the first, rounded down; at least 1, at most 60. */
	static int scaled(int count, int perParticipantPercent, double participants) {
		return (int) Math.clamp(count + Math.floor(perParticipantPercent / 100d * Math.max(0, participants - 1)), 1, 60);
	}
}
