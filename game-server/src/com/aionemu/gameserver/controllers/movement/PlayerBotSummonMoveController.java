package com.aionemu.gameserver.controllers.movement;

import com.aionemu.gameserver.model.gameobjects.Summon;
import com.aionemu.gameserver.taskmanager.tasks.PlayerMoveTaskManager;
import com.aionemu.gameserver.utils.PositionUtil;

/** Native summon movement, interpolated at its actual movement speed. */
public final class PlayerBotSummonMoveController extends SummonMoveController {
	private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(PlayerBotSummonMoveController.class);
	private volatile boolean failed;
	private float sentDestX = Float.NaN, sentDestY, sentDestZ;
	public PlayerBotSummonMoveController(Summon owner) { super(owner); }
	public boolean hasFailed() { return failed; }
	@Override public synchronized void setNewDirection(float x, float y, float z, byte heading) {
		// Advance physical position along the previous leg before steering to a new point so elapsed move time is never discarded.
		if (!failed && isInMove() && started.get()) moveStep();
		super.setNewDirection(x, y, z, heading);
	}
	@Override public synchronized void startMovingToDestination() {
		if (failed || !owner.canPerformMove() || owner.isCasting() || owner.isBeingReleased()) return;
		boolean wasMoving = isInMove() && started.get();
		if (!wasMoving) {
			updateLastMove();
			if (started.compareAndSet(false, true)) owner.getController().onStartMove();
		}
		com.aionemu.gameserver.services.playerbot.PlayerBotFollowSpeed.update(owner);
		if (!wasMoving || Float.isNaN(sentDestX) || PositionUtil.getDistance(sentDestX, sentDestY, sentDestZ, targetDestX, targetDestY, targetDestZ) >= 0.35) {
			owner.getPosition().setH(heading);
			sentDestX = targetDestX; sentDestY = targetDestY; sentDestZ = targetDestZ;
			setAndSendStartMove(owner);
		}
		PlayerMoveTaskManager.getInstance().addPlayer(owner);
	}
	@Override public synchronized void moveToDestination() {
		try { moveStep(); }
		catch (RuntimeException e) {
			failed = true; started.set(false);
			com.aionemu.gameserver.services.playerbot.PlayerBotFollowSpeed.close(owner);
			PlayerMoveTaskManager.getInstance().removePlayer(owner);
			log.error("Companion summon {} movement failed; it will be released", owner.getObjectId(), e);
			try { super.abortMove(); } catch (RuntimeException stopError) { e.addSuppressed(stopError); }
		}
	}
	private void moveStep() {
		if (failed) return;
		if (!owner.isSpawned() || owner.isDead() || !owner.canPerformMove() || owner.isBeingReleased()) { abortMove(); return; }
		com.aionemu.gameserver.services.playerbot.PlayerBotFollowSpeed.update(owner);
		float prevZ = owner.getZ();
		super.moveToDestination();
		if (!owner.isFlying()) {
			var ground = com.aionemu.gameserver.services.playerbot.PlayerBotWater.walk(
				owner, owner.getWorldId(), owner.getInstanceId(), owner.getX(), owner.getY(), prevZ, owner.getX(), owner.getY(), targetDestZ);
			if (ground != null && Float.isFinite(ground.z) && Math.abs(ground.z - owner.getZ()) > 0.02f && Math.abs(ground.z - prevZ) <= 1.5f) {
				com.aionemu.gameserver.world.World.getInstance().updatePosition(owner, owner.getX(), owner.getY(), ground.z, heading, false);
			}
		}
		owner.getKnownList().update();
		owner.getController().onMove();
		// The navigator consumes a summon waypoint only after physical arrival
		// within 1cm. Stopping at 30cm left the same route point forever unearned.
		if (PositionUtil.getDistance(owner, targetDestX, targetDestY, targetDestZ) < 0.05) abortMove();
	}
	@Override public synchronized void abortMove() {
		boolean moving = isInMove();
		sentDestX = Float.NaN;
		com.aionemu.gameserver.services.playerbot.PlayerBotFollowSpeed.close(owner);
		super.abortMove();
		if (moving) owner.getController().onStopMove();
	}
}
