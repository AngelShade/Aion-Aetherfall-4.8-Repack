package ai.instance.kamarBf;

import java.util.concurrent.atomic.AtomicBoolean;

import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.model.Race;
import com.aionemu.gameserver.model.gameobjects.Item;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.instance.InstanceProgressionType;
import com.aionemu.gameserver.model.instance.instancescore.InstanceScore;
import com.aionemu.gameserver.network.aion.serverpackets.SM_SYSTEM_MESSAGE;
import com.aionemu.gameserver.skillengine.SkillEngine;
import com.aionemu.gameserver.utils.PacketSendUtility;

import ai.ActionItemNpcAI;

/**
 * @author Cheatkiller
 */
@AIName("kamarcannons")
public class KamarCannonsAI extends ActionItemNpcAI {

	private static final int SIEGE_POWER_ITEM_ID = 164000262;
	private final AtomicBoolean boarded = new AtomicBoolean(false);
	private Npc flag;

	public KamarCannonsAI(Npc owner) {
		super(owner);
	}

	@Override
	protected void handleDialogStart(Player player) {
		if (player == null || getOwner().isDead() || isInstanceStopped())
			return;
		int npcId = getOwner().getNpcId();
		if (npcId == 701808 || npcId == 701912) {
			Race requiredRace = npcId == 701808 ? Race.ASMODIANS : Race.ELYOS;
			if (player.getRace() != requiredRace) {
				PacketSendUtility.sendMessage(player, "Only your faction can operate this siege tank.");
				return;
			}
			Item siegePower = player.getInventory().getFirstItemByItemId(SIEGE_POWER_ITEM_ID);
			if (siegePower == null || siegePower.getItemCount() < 1) {
				PacketSendUtility.sendPacket(player, SM_SYSTEM_MESSAGE.STR_MSG_IDKAMAR_CANT_USE_SEIGEWEAPON());
				return;
			}
		}
		super.handleDialogStart(player);
	}

	@Override
	protected void handleUseItemFinish(Player player) {
		if (player == null || getOwner().isDead() || isInstanceStopped())
			return;
		switch (getOwner().getNpcId()) {
			case 701806:
			case 701902:
				if (!boarded.compareAndSet(false, true))
					return;
				SkillEngine.getInstance().applyEffectDirectly(21409, player, player);
				deleteFlag();
				getOwner().getController().deleteAndScheduleRespawn();
				break;
			case 701808:
			case 701912:
				Race requiredRace = getOwner().getNpcId() == 701808 ? Race.ASMODIANS : Race.ELYOS;
				if (player.getRace() != requiredRace) {
					PacketSendUtility.sendMessage(player, "Only your faction can operate this siege tank.");
					return;
				}
				if (!boarded.compareAndSet(false, true))
					return;
				if (player.getInventory().decreaseByItemId(SIEGE_POWER_ITEM_ID, 1)) {
					SkillEngine.getInstance().applyEffectDirectly(requiredRace == Race.ELYOS ? 21403 : 21404, player, player);
					deleteFlag();
					getOwner().getController().deleteAndScheduleRespawn();
				} else {
					boarded.set(false);
					PacketSendUtility.sendPacket(player, SM_SYSTEM_MESSAGE.STR_MSG_IDKAMAR_CANT_USE_SEIGEWEAPON());
				}
				break;
		}
	}

	@Override
	protected void handleSpawned() {
		super.handleSpawned();
		boarded.set(false);
		int npcId = getOwner().getNpcId();
		if (npcId != 701806 && npcId != 701902)
			flag = (Npc) spawn(npcId == 701808 ? 801961 : 801960, getOwner().getX(), getOwner().getY(), getOwner().getZ(), (byte) 0);
	}

	@Override
	protected void handleDespawned() {
		super.handleDespawned();
		deleteFlag();
	}

	@Override
	protected void handleDied() {
		super.handleDied();
		deleteFlag();
	}

	private void deleteFlag() {
		Npc old = flag;
		flag = null;
		if (old != null)
			old.getController().delete();
	}

	private boolean isInstanceStopped() {
		InstanceScore<?> score = getPosition().getWorldMapInstance().getInstanceHandler().getInstanceScore();
		return score != null && score.getInstanceProgressionType() == InstanceProgressionType.END_PROGRESS;
	}

}
