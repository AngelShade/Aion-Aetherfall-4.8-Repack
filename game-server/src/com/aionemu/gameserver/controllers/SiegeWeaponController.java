package com.aionemu.gameserver.controllers;

import com.aionemu.gameserver.ai.event.AIEventType;
import com.aionemu.gameserver.ai.follow.FollowStartService;
import com.aionemu.gameserver.model.Race;
import com.aionemu.gameserver.model.TaskId;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.gameobjects.siege.SiegeNpc;
import com.aionemu.gameserver.model.templates.npc.NpcRating;
import com.aionemu.gameserver.world.geo.GeoService;

/**
 * @author xTz
 */
public class SiegeWeaponController extends SummonController {

	@Override
	public void onReleaseStart() {
		getMaster().getController().cancelTask(TaskId.SUMMON_FOLLOW);
		getOwner().getMoveController().abortMove();
	}

	@Override
	public void onDespawn() {
		getMaster().getController().cancelTask(TaskId.SUMMON_FOLLOW);
		super.onDespawn();
	}

	@Override
	public void restMode() {
		getMaster().getController().cancelTask(TaskId.SUMMON_FOLLOW);
		super.restMode();
		getOwner().getAi().onCreatureEvent(AIEventType.STOP_FOLLOW_ME, getMaster());
	}

	@Override
	public void setUnkMode() {
		super.setUnkMode();
		getMaster().getController().cancelTask(TaskId.SUMMON_FOLLOW);
	}

	@Override
	public final void guardMode() {
		super.guardMode();
		getMaster().getController().cancelTask(TaskId.SUMMON_FOLLOW);
		getOwner().setTarget(getMaster());
		getOwner().getAi().onCreatureEvent(AIEventType.FOLLOW_ME, getMaster());
		getOwner().getMoveController().moveToTargetObject();
		getMaster().getController().addTask(TaskId.SUMMON_FOLLOW, FollowStartService.newFollowingToTargetCheckTask(getOwner(), getMaster()));
	}

	@Override
	public void attackMode(int targetObjId) {
		Creature target = (Creature) getOwner().getKnownList().getObject(targetObjId);
		if (target == null || !GeoService.getInstance().canSee(getOwner(), target)) {
			return;
		}
		if (isValidTarget(target)) {
			super.attackMode(targetObjId);
			getOwner().setTarget(target);
			getOwner().getAi().onCreatureEvent(AIEventType.FOLLOW_ME, target);
			getOwner().getMoveController().moveToTargetObject();
			getMaster().getController().addTask(TaskId.SUMMON_FOLLOW, FollowStartService.newFollowingToTargetCheckTask(getOwner(), target));
		}
	}

	public boolean isValidTarget(Creature target) {
		Player master = getOwner().getMaster();
		if (master == null || target == null) {
			return false;
		}
		return com.aionemu.gameserver.services.playerbot.PlayerBotSiegeTargets.isValidSiegeWeaponTarget(master, target);
	}
}
