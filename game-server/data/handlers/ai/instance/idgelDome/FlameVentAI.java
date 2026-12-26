package ai.instance.idgelDome;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.model.Race;
import com.aionemu.gameserver.model.TaskId;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.VisibleObject;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.utils.ThreadPoolManager;

import ai.ActionItemNpcAI;

/**
 * @author Ritsu, Estrayl
 */
@AIName("flame_vent")
public class FlameVentAI extends ActionItemNpcAI {

	private static final float MIDLINE_Y = 259f;
	private static final int EVENT_SET_TRAPPED_RACE = 1;
	private final AtomicBoolean triggered = new AtomicBoolean(false);

	public FlameVentAI(Npc owner) {
		super(owner);
	}

	private boolean isAllowedPlayer(Player player) {
		if (player == null || getOwner().isDead() || triggered.get())
			return false;
		return switch (getNpcId()) {
			case 802548 -> player.getRace() == Race.ELYOS;
			case 802549 -> player.getRace() == Race.ASMODIANS;
			default -> false;
		};
	}

	@Override
	protected void handleSpawned() {
		triggered.set(false);
		super.handleSpawned();
	}

	@Override
	protected void handleDialogStart(Player player) {
		if (!isAllowedPlayer(player))
			return;
		super.handleDialogStart(player);
	}

	@Override
	protected void handleUseItemStart(Player player) {
		if (!isAllowedPlayer(player))
			return;
		super.handleUseItemStart(player);
	}

	@Override
	protected void handleUseItemFinish(Player player) {
		if (!isAllowedPlayer(player) || !triggered.compareAndSet(false, true))
			return;

		Race trappedRace = player.getRace() == Race.ELYOS ? Race.ASMODIANS : Race.ELYOS;
		// Respect raceStartPosition swaps by placing the flame wall beside this lever's actual base exit.
		boolean south = getOwner().getY() < MIDLINE_Y;
		Npc repelling;
		Npc fx1;
		Npc fx2;
		if (south) {
			repelling = (Npc) spawn(855010, 234.4599f, 194.21619f, 79.589996f, (byte) 119);
			fx1 = (Npc) spawn(702405, 232.19067f, 185.85762f, 80.199997f, (byte) 75);
			fx2 = (Npc) spawn(702405, 238.54938f, 200.84813f, 80f, (byte) 15);
		} else {
			repelling = (Npc) spawn(855010, 294.62436f, 324.11783f, 79.790443f, (byte) 119);
			fx1 = (Npc) spawn(702405, 290.67102f, 317.26324f, 80.099998f, (byte) 75);
			fx2 = (Npc) spawn(702405, 297.08356f, 332.35382f, 80.099998f, (byte) 15);
		}
		if (repelling != null) {
			repelling.getAi().onCustomEvent(EVENT_SET_TRAPPED_RACE, trappedRace);
			scheduleDespawn(repelling);
		}
		if (fx1 != null)
			scheduleDespawn(fx1);
		if (fx2 != null)
			scheduleDespawn(fx2);
		super.handleUseItemFinish(player);
		getOwner().getController().die();
	}

	private static void scheduleDespawn(VisibleObject object) {
		if (object instanceof Npc npc) {
			npc.getController().addTask(TaskId.DESPAWN, ThreadPoolManager.getInstance().schedule(() -> {
				if (npc.isSpawned())
					npc.getController().delete();
			}, 60, TimeUnit.SECONDS));
		}
	}
}
