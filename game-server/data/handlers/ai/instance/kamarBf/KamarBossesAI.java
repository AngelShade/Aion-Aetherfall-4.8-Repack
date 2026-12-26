package ai.instance.kamarBf;

import java.util.concurrent.atomic.AtomicBoolean;

import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.utils.PacketSendUtility;

import ai.AggressiveNpcAI;

/**
 * @author Cheatkiller
 */
@AIName("kamarbosses")
public class KamarBossesAI extends AggressiveNpcAI {

	private final AtomicBoolean attackAnnounced = new AtomicBoolean(false);
	private Npc flag;

	public KamarBossesAI(Npc owner) {
		super(owner);
	}

	@Override
	protected void handleAttack(Creature creature) {
		super.handleAttack(creature);
		if (!attackAnnounced.compareAndSet(false, true))
			return;
		switch (getOwner().getNpcId()) {
			case 232853:
				PacketSendUtility.broadcastToMap(getOwner(), 1401845);
				break;
			case 232857:
				PacketSendUtility.broadcastToMap(getOwner(), 1401848);
				break;
			case 232858:
				PacketSendUtility.broadcastToMap(getOwner(), 1401850);
				break;

		}
	}

	@Override
	protected void handleBackHome() {
		super.handleBackHome();
		attackAnnounced.set(false);
	}

	@Override
	protected void handleSpawned() {
		super.handleSpawned();
		attackAnnounced.set(false);
		switch (getOwner().getNpcId()) {
			case 232854:
			case 232853:
			case 232852:
				flag = (Npc) spawn(801956, getOwner().getX(), getOwner().getY(), getOwner().getZ(), (byte) 0);
				break;
			case 232857:
				flag = (Npc) spawn(801957, getOwner().getX(), getOwner().getY(), getOwner().getZ(), (byte) 0);
				break;
			case 232858:
				flag = (Npc) spawn(801958, getOwner().getX(), getOwner().getY(), getOwner().getZ(), (byte) 0);
				break;

		}
	}

	@Override
	protected void handleDespawned() {
		super.handleDespawned();
		deleteFlag();
	}

	@Override
	protected void handleDied() {
		super.handleDied();
		switch (getOwner().getNpcId()) {
			case 232853:
				PacketSendUtility.broadcastToMap(getOwner(), 1401846);
				break;
			case 232857:
				PacketSendUtility.broadcastToMap(getOwner(), 1401849);
				break;
			case 232858:
				PacketSendUtility.broadcastToMap(getOwner(), 1401851);
				break;

		}
		deleteFlag();
	}

	private void deleteFlag() {
		Npc old = flag;
		flag = null;
		if (old != null)
			old.getController().delete();
	}

}
