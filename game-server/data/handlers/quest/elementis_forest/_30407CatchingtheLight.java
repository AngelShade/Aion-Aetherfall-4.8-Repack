package quest.elementis_forest;

import static com.aionemu.gameserver.model.DialogAction.*;
import static com.aionemu.gameserver.model.items.ItemUseAnimation.*;

import com.aionemu.gameserver.model.gameobjects.Item;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.network.aion.serverpackets.SM_ITEM_USAGE_ANIMATION;
import com.aionemu.gameserver.questEngine.handlers.AbstractQuestHandler;
import com.aionemu.gameserver.questEngine.handlers.HandlerResult;
import com.aionemu.gameserver.questEngine.model.QuestEnv;
import com.aionemu.gameserver.questEngine.model.QuestState;
import com.aionemu.gameserver.questEngine.model.QuestStatus;
import com.aionemu.gameserver.services.QuestService;
import com.aionemu.gameserver.utils.PacketSendUtility;
import com.aionemu.gameserver.utils.PositionUtil;
import com.aionemu.gameserver.utils.ThreadPoolManager;

/**
 * @author Ritsu
 */
public class _30407CatchingtheLight extends AbstractQuestHandler {

	private static final int questId = 30407;

	public _30407CatchingtheLight() {
		super(questId);
	}

	@Override
	public void register() {
		qe.registerQuestNpc(799551).addOnQuestStart(questId);
		qe.registerQuestNpc(799551).addOnTalkEvent(questId);
		qe.registerQuestNpc(205575).addOnTalkEvent(questId);
		qe.registerQuestItem(182213014, questId);
	}

	@Override
	public HandlerResult onItemUseEvent(QuestEnv env, Item item) {
		Player player = env.getPlayer();
		if (item.getItemId() != 182213014 || !(player.getTarget() instanceof Npc npc) || npc.getNpcId() != 217262
			|| npc.getWorldId() != 300260000 || player.getWorldMapInstance() != npc.getWorldMapInstance()
			|| !npc.isSpawned() || npc.isDead() || !PositionUtil.isInRange(player, npc, 12.5f))
			return HandlerResult.FAILED;
		QuestState state = player.getQuestStateList().getQuestState(questId);
		if (state == null || state.getStatus() != QuestStatus.START)
			return HandlerResult.FAILED;

		int objectId = item.getObjectId();
		PacketSendUtility.broadcastPacket(player, new SM_ITEM_USAGE_ANIMATION(player.getObjectId(), objectId, 182213014, 3000, USE_START), true);
		ThreadPoolManager.getInstance().schedule(() -> {
			synchronized (npc) {
				if (!player.isOnline() || player.isDead() || !npc.isSpawned() || npc.isDead()
					|| player.getWorldMapInstance() != npc.getWorldMapInstance() || !PositionUtil.isInRange(player, npc, 12.5f)
					|| player.getQuestStateList().getQuestState(questId) != state || state.getStatus() != QuestStatus.START
					|| !player.getInventory().decreaseByObjectId(objectId, 1)) {
					PacketSendUtility.broadcastPacket(player, new SM_ITEM_USAGE_ANIMATION(player.getObjectId(), objectId, 182213014, 0, USE_CANCEL), true);
					return;
				}
				if (!giveQuestItem(env, 182213015, 1)) {
					giveQuestItem(env, 182213014, 1);
					PacketSendUtility.broadcastPacket(player, new SM_ITEM_USAGE_ANIMATION(player.getObjectId(), objectId, 182213014, 0, USE_FAIL), true);
					return;
				}
				npc.getController().deleteAndScheduleRespawn();
				PacketSendUtility.broadcastPacket(player, new SM_ITEM_USAGE_ANIMATION(player.getObjectId(), objectId, 182213014, 0, USE_SUCCESS), true);
			}
		}, 3000);
		return HandlerResult.SUCCESS;
	}

	@Override
	public boolean onDialogEvent(QuestEnv env) {
		Player player = env.getPlayer();
		QuestState qs = player.getQuestStateList().getQuestState(questId);
		int dialog = env.getDialogActionId();
		int targetId = env.getTargetId();

		if (qs == null || (qs.getStatus() == QuestStatus.COMPLETE && qs.canRepeat())) {
			if (targetId == 799551) {
				switch (dialog) {
					case QUEST_SELECT:
						return sendQuestDialog(env, 4762);
					case QUEST_ACCEPT_SIMPLE:
						if (giveQuestItem(env, 182213014, 1))
							return sendQuestStartDialog(env);
						else
							return true;
				}
			}
		} else if (qs.getStatus() == QuestStatus.START) {
			int var = qs.getQuestVarById(0);
			switch (targetId) {
				case 799551: {
					switch (dialog) {
						case QUEST_SELECT: {
							if (var == 0)
								return sendQuestDialog(env, 1011);
						}
						case CHECK_USER_HAS_QUEST_ITEM_SIMPLE: {
							if (QuestService.collectItemCheck(env, true)) {
								changeQuestStep(env, 0, 0, true);
								return sendQuestDialog(env, 10002);
							} else
								return closeDialogWindow(env);
						}
					}
				}
			}
		} else if (qs.getStatus() == QuestStatus.REWARD) {
			if (targetId == 799551)
				return sendQuestEndDialog(env);
		}
		return false;
	}
}
