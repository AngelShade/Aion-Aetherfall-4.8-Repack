package ai.instance.illuminaryObelisk;

import static com.aionemu.gameserver.model.DialogAction.SETPRO1;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import com.aionemu.gameserver.controllers.observer.ItemUseObserver;
import com.aionemu.gameserver.model.EmotionType;
import com.aionemu.gameserver.model.TaskId;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.network.aion.serverpackets.SM_DIALOG_WINDOW;
import com.aionemu.gameserver.network.aion.serverpackets.SM_EMOTION;
import com.aionemu.gameserver.network.aion.serverpackets.SM_SYSTEM_MESSAGE;
import com.aionemu.gameserver.network.aion.serverpackets.SM_USE_OBJECT;
import com.aionemu.gameserver.utils.PacketSendUtility;
import com.aionemu.gameserver.utils.ThreadPoolManager;

import ai.GeneralNpcAI;

/**
 * On retail you can fake charge waves - means waves will spawn when players begin to charge.
 * But there is still no logical need to implement double-checks for this special case, so we
 * spawn them event-based via {@link instance.IlluminaryObeliskInstance#onSpawn()}.
 * 
 * @author Estrayl
 */
public abstract class ShieldGeneratorAI extends GeneralNpcAI {

	private record ChargeAttempt(Player player, ItemUseObserver observer, Future<?> task) {}

	private final AtomicBoolean isUnderCharge = new AtomicBoolean();
	private final AtomicBoolean isVortexSpawned = new AtomicBoolean();
	private final AtomicReference<ChargeAttempt> activeCharge = new AtomicReference<>();
	protected final List<Npc> charges = new ArrayList<>();
	protected int chargeCount = 0;
	private long lastAttackedTime;

	protected abstract SM_SYSTEM_MESSAGE getAttackMsg();

	protected abstract SM_SYSTEM_MESSAGE getChargeMsg();

	protected abstract SM_SYSTEM_MESSAGE getGateMsg();

	protected abstract SM_SYSTEM_MESSAGE getDestructionMsg();

	protected abstract void handleChargeComplete();

	protected abstract void handleVortexSpawn();

	protected abstract void handleVortexDespawn();

	public ShieldGeneratorAI(Npc owner) {
		super(owner);
	}

	@Override
	public boolean canThink() {
		return false;
	}

	@Override
	protected void handleAttack(Creature creature) {
		super.handleAttack(creature);
		if (System.currentTimeMillis() - lastAttackedTime > 10000) {
			lastAttackedTime = System.currentTimeMillis();
			shout(getAttackMsg());
		}
	}

	protected void shout(SM_SYSTEM_MESSAGE msg) {
		PacketSendUtility.broadcastToMap(getOwner(), msg);
	}

	@Override
	protected void handleDialogStart(Player player) {
		PacketSendUtility.sendPacket(player, new SM_DIALOG_WINDOW(getObjectId(), 1011));
	}

	private static boolean isActorActive(Player player) {
		return player != null && (player.isOnline() || player.isPlayerBot()) && player.isSpawned();
	}

	@Override
	public boolean onDialogSelect(Player player, int dialogActionId, int questId, int extendedRewardIndex) {
		if (dialogActionId == SETPRO1) {
			if (!isActorActive(player) || player.isDead() || isDead() || !getOwner().isSpawned()) {
				return false;
			}
			if (chargeCount > 2) {
				PacketSendUtility.sendPacket(player, SM_SYSTEM_MESSAGE.STR_MSG_IDF5_U3_OBJ_CHARGE_END());
				return false;
			}
			if (player.getInventory().getItemCountByItemId(164000289) == 0) {
				PacketSendUtility.sendPacket(player, SM_SYSTEM_MESSAGE.STR_MSG_IDF5_U3_OBJ_NOITEM());
				return false;
			}
			releaseIfStaleCharge();
			if (isVortexSpawned.compareAndSet(false, true))
				handleVortexSpawn();
			if (isUnderCharge.compareAndSet(false, true)) {
				try {
					handleCharging(player);
				} catch (RuntimeException e) {
					isUnderCharge.set(false);
					throw e;
				}
			}
		}
		PacketSendUtility.sendPacket(player, new SM_DIALOG_WINDOW(getObjectId(), 0));
		return true;
	}

	private void releaseIfStaleCharge() {
		ChargeAttempt current = activeCharge.get();
		if (current == null)
			return;
		boolean stale = !isActorActive(current.player) || current.player.isDead()
			|| current.player.getWorldMapInstance() != getPosition().getWorldMapInstance()
			|| isDead() || !getOwner().isSpawned()
			|| (current.task != null && (current.task.isCancelled() || current.task.isDone()));
		if (stale) {
			current.observer.abort();
		}
	}

	private void abortActiveCharge() {
		ChargeAttempt current = activeCharge.getAndSet(null);
		if (current != null) {
			current.observer.abort();
		} else {
			isUnderCharge.set(false);
		}
	}

	private void handleCharging(final Player player) {
		if (player.isDead() || !isActorActive(player)) {
			isUnderCharge.set(false);
			return;
		}
		final AtomicReference<Future<?>> taskRef = new AtomicReference<>();
		final AtomicBoolean released = new AtomicBoolean();
		final ItemUseObserver observer = new ItemUseObserver(player) {

			@Override
			protected void onAbort() {
				if (!released.compareAndSet(false, true))
					return;
				try {
					Future<?> scheduled = taskRef.get();
					if (scheduled != null)
						player.getController().cancelTaskIfPresent(TaskId.ACTION_ITEM_NPC, scheduled);
					PacketSendUtility.broadcastPacket(player, new SM_EMOTION(player, EmotionType.END_QUESTLOOT, 0, getObjectId()), true);
					PacketSendUtility.sendPacket(player, new SM_USE_OBJECT(player.getObjectId(), getObjectId(), 0, 2));
				} finally {
					activeCharge.getAndUpdate(cur -> cur != null && cur.observer == this ? null : cur);
					isUnderCharge.set(false);
				}
			}
		};
		player.getObserveController().addObserver(observer);
		PacketSendUtility.sendPacket(player, new SM_USE_OBJECT(player.getObjectId(), getObjectId(), 20000, 1));
		PacketSendUtility.broadcastPacket(player, new SM_EMOTION(player, EmotionType.START_QUESTLOOT, 0, getObjectId()), true);
		shout(getChargeMsg());
		Future<?> scheduled = ThreadPoolManager.getInstance().schedule(() -> {
			if (!released.compareAndSet(false, true))
				return;
			try {
				PacketSendUtility.broadcastPacket(player, new SM_EMOTION(player, EmotionType.END_QUESTLOOT, 0, getObjectId()), true);
				PacketSendUtility.sendPacket(player, new SM_USE_OBJECT(player.getObjectId(), getObjectId(), 20000, 2));
				player.getObserveController().removeObserver(observer);
				player.getController().removeTaskIfPresent(TaskId.ACTION_ITEM_NPC, taskRef.get());
				if (isActorActive(player) && !player.isDead() && !isDead() && getOwner().isSpawned()
					&& player.getWorldMapInstance() == getPosition().getWorldMapInstance()
					&& player.getInventory().decreaseByItemId(164000289, 1)) {
					handleChargeComplete();
					chargeCount++;
				}
			} finally {
				activeCharge.getAndUpdate(cur -> cur != null && cur.observer == observer ? null : cur);
				isUnderCharge.set(false);
			}
		}, 20000);
		taskRef.set(scheduled);
		player.getController().addTask(TaskId.ACTION_ITEM_NPC, scheduled);
		ChargeAttempt attempt = new ChargeAttempt(player, observer, scheduled);
		if (!released.get()) {
			activeCharge.set(attempt);
		}
		// Handle an abort that raced while registering the task.
		if (released.get()) {
			activeCharge.compareAndSet(attempt, null);
			player.getController().cancelTaskIfPresent(TaskId.ACTION_ITEM_NPC, scheduled);
			player.getObserveController().removeObserver(observer);
		}
	}

	private void deleteNpcs() {
		charges.forEach(s -> s.getController().delete());
	}

	@Override
	protected void handleDespawned() {
		abortActiveCharge();
		deleteNpcs();
		super.handleDespawned();
	}

	@Override
	protected void handleDied() {
		abortActiveCharge();
		deleteNpcs();
		shout(getDestructionMsg());
		handleVortexDespawn();
		super.handleDied();
	}
}
