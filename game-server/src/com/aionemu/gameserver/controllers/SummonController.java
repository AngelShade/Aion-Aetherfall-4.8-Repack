package com.aionemu.gameserver.controllers;

import com.aionemu.gameserver.controllers.attack.AttackStatus;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.model.TaskId;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Summon;
import com.aionemu.gameserver.model.gameobjects.VisibleObject;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.summons.SkillOrder;
import com.aionemu.gameserver.model.summons.SummonMode;
import com.aionemu.gameserver.model.summons.UnsummonType;
import com.aionemu.gameserver.network.aion.serverpackets.SM_ATTACK_STATUS.LOG;
import com.aionemu.gameserver.network.aion.serverpackets.SM_ATTACK_STATUS.TYPE;
import com.aionemu.gameserver.network.aion.serverpackets.SM_SUMMON_UPDATE;
import com.aionemu.gameserver.network.aion.serverpackets.SM_SYSTEM_MESSAGE;
import com.aionemu.gameserver.services.summons.SummonsService;
import com.aionemu.gameserver.skillengine.SkillEngine;
import com.aionemu.gameserver.skillengine.model.Effect;
import com.aionemu.gameserver.skillengine.model.HopType;
import com.aionemu.gameserver.skillengine.model.Skill;
import com.aionemu.gameserver.taskmanager.tasks.PlayerMoveTaskManager;
import com.aionemu.gameserver.utils.PacketSendUtility;
import com.aionemu.gameserver.utils.PositionUtil;
import com.aionemu.gameserver.utils.ThreadPoolManager;
import com.aionemu.gameserver.utils.audit.AuditLogger;

/**
 * @author ATracer, RotO (Attack-speed hack protection), Sippolo
 */
public class SummonController extends CreatureController<Summon> {

	private long lastAttackMillis = 0;
	private volatile boolean relocatingWithMaster;

	/** Guards same-map companion relocation so despawn/respawn does not dismiss a live bot spirit by distance. */
	public void setRelocatingWithMaster(boolean relocating) {
		this.relocatingWithMaster = relocating;
	}
	/** Native attack deadline, also used by the headless owner's pet driver. */
	public long getNextAttackMillis() {
		return lastAttackMillis + Math.max(0, getOwner().getGameStats().getAttackSpeed().getCurrent());
	}

	@Override
	public void onAfterSpawn() {
		super.onAfterSpawn();
		// Headless bot spirits need a range check even while standing still.
		// Human spirits retain their existing client/native follow behavior.
		if (getOwner().isPet() && getMaster().isPlayerBot())
			addTask(TaskId.SUMMON_FOLLOW, ThreadPoolManager.getInstance().scheduleAtFixedRate(this::checkMasterRange, 1000, 1000));
	}

	/** Apply the core follow task's 50m ceiling to headless bot spirits only. */
	public boolean checkMasterRange() {
		if (relocatingWithMaster) return true;
		Summon summon = getOwner();
		if (!summon.isSpawned() || summon.isDead() || summon.isBeingReleased()) return false;
		if (!summon.isPet() || !getMaster().isPlayerBot() || PositionUtil.isInRange(getMaster(), summon, 50)) return true;
		SummonsService.release(summon, UnsummonType.DISTANCE);
		return false;
	}

	@Override
	public void notKnow(VisibleObject object) {
		super.notKnow(object);
		if (!relocatingWithMaster && getOwner().getMaster().equals(object))
			SummonsService.release(getOwner(), UnsummonType.DISTANCE);
	}

	/**
	 * Release summon
	 */
	public void release(final UnsummonType unsummonType) {
		SummonsService.release(getOwner(), unsummonType);
	}

	/**
	 * Called when a release was registered, before the summon despawns (which may happen delayed).
	 */
	public void onReleaseStart() {
	}

	/**
	 * Change to rest mode
	 */
	public void restMode() {
		SummonsService.restMode(getOwner());
	}

	public void setUnkMode() {
		SummonsService.setUnkMode(getOwner());
	}

	/**
	 * Change to guard mode
	 */
	public void guardMode() {
		SummonsService.guardMode(getOwner());
	}

	/**
	 * Change to attackMode
	 */
	public void attackMode(int targetObjId) {
		if (canAttack(targetObjId))
			SummonsService.attackMode(getOwner());
	}

	public boolean canAttack(int targetObjId) {
		return getOwner().getKnownList().getObject(targetObjId) instanceof Creature creature && getOwner().isEnemy(creature)
			&& (!getMaster().isPlayerBot() || com.aionemu.gameserver.services.playerbot.PlayerBotService.allowsAttackTarget(getMaster(), creature));
	}

	@Override
	public void attackTarget(Creature target, int time, boolean skipChecks) {
		if (getMaster().isPlayerBot() && !com.aionemu.gameserver.services.playerbot.PlayerBotService.allowsAttackTarget(getMaster(), target)) return;
		if (target.isDead() || target.getLifeStats().isAboutToDie()) {
			PacketSendUtility.sendPacket(getMaster(), SM_SYSTEM_MESSAGE.STR_INVALID_TARGET());
			return;
		}
		// the client keeps its summon attacking on its own, so an attack that isn't allowed right now is just dropped
		if (!getOwner().isEnemy(target))
			return;

		int attackSpeed = getOwner().getGameStats().getAttackSpeed().getCurrent();
		long now = System.currentTimeMillis();
		long msSinceLastAttack = now - lastAttackMillis;
		if (msSinceLastAttack < attackSpeed && attackSpeed - msSinceLastAttack > 50) { // 50ms tolerance
			if (!getMaster().isPlayerBot())
				AuditLogger.log(getMaster(), "possibly used hack to speed up summon auto-attack (" + msSinceLastAttack + "ms instead of " + attackSpeed + ")");
			return;
		}
		lastAttackMillis = now;
		super.attackTarget(target, time, false);
	}

	@Override
	public void onAttack(Creature creature, Effect effect, TYPE type, int damage, boolean notifyAttack, LOG log, AttackStatus attackStatus,
		HopType hopType) {
		if (getOwner().isDead())
			return;

		if (getOwner().isReleaseUncancelable())
			return;

		super.onAttack(creature, effect, type, damage, notifyAttack, log, attackStatus, hopType);
		PacketSendUtility.sendPacket(getOwner().getMaster(), new SM_SUMMON_UPDATE(getOwner()));
	}

	@Override
	public void onTargetChanged(VisibleObject oldTarget, VisibleObject newTarget) {
		super.onTargetChanged(oldTarget, newTarget);
		getOwner().clearSkillOrders();
	}

	@Override
	public void onDespawn() {
		cancelTask(TaskId.SUMMON_FOLLOW);
		if (getOwner().getMode() == SummonMode.RELEASE)
			getOwner().getEffectController().removeAllEffects();
		super.onDespawn();
	}

	@Override
	public void onDie(Creature lastAttacker) {
		super.onDie(lastAttacker);
		SummonsService.release(getOwner(), UnsummonType.SUMMON_DEATH);
	}

	public void useSkill(SkillOrder order) {
		Creature creature = getOwner();
		if (!DataManager.PET_SKILL_DATA.petHasSkill(getOwner().getObjectTemplate().getTemplateId(), order.getSkillId())) {
			// hackers!)
			return;
		}
		Skill skill = SkillEngine.getInstance().getSkill(creature, order.getSkillId(), 1, order.getTarget());
		skill.setHate(order.getHate());
		if (skill.useSkill() && order.isRelease()) {
			SummonsService.release(getOwner(), UnsummonType.SKILL_ORDER);
		}
	}

	@Override
	public void onStartMove() {
		super.onStartMove();
		PlayerMoveTaskManager.getInstance().addPlayer(getOwner());
		updateZone();
	}

	@Override
	public void onStopMove() {
		super.onStopMove();
		PlayerMoveTaskManager.getInstance().removePlayer(getOwner());
	}

	protected Player getMaster() {
		return getOwner().getMaster();
	}
}
