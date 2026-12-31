package quest.tiamaranta;

import static com.aionemu.gameserver.model.DialogAction.*;

import com.aionemu.gameserver.spawnengine.SpawnEngine;
import com.aionemu.gameserver.model.DialogAction;
import com.aionemu.gameserver.model.gameobjects.Item;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.questEngine.handlers.HandlerResult;
import com.aionemu.gameserver.questEngine.handlers.AbstractQuestHandler;
import com.aionemu.gameserver.questEngine.model.QuestEnv;
import com.aionemu.gameserver.questEngine.model.QuestState;
import com.aionemu.gameserver.questEngine.model.QuestStatus;
import com.aionemu.gameserver.services.QuestService;

/**
 * @author Cheatkiller
 */
public class _41530OneFroggyEvening extends AbstractQuestHandler {

	private final static int questId = 41530;

	public _41530OneFroggyEvening() {
		super(questId);
	}

	@Override
	public void register() {
		qe.registerQuestItem(182212531, questId);
		qe.registerQuestNpc(205911).addOnQuestStart(questId);
		qe.registerQuestNpc(205911).addOnTalkEvent(questId);
		qe.registerQuestNpc(218421).addOnKillEvent(questId);
	}

	@Override
	public boolean onDialogEvent(QuestEnv env) {
		Player player = env.getPlayer();
		QuestState qs = player.getQuestStateList().getQuestState(questId);
		int dialog = env.getDialogActionId();
		int targetId = env.getTargetId();

		if (qs == null || qs.isStartable()) {
			if (targetId == 205911) {
				if (dialog == DialogAction.QUEST_SELECT) {
					return sendQuestDialog(env, 4762);
				} else if (dialog == DialogAction.QUEST_ACCEPT_SIMPLE) {
					giveQuestItem(env, 182212531, 1);
					return sendQuestStartDialog(env);
				} else {
					return sendQuestStartDialog(env);
				}
			}
		} else if (qs.getStatus() == QuestStatus.REWARD) {
			if (targetId == 205911) {
				switch (dialog) {
					case USE_OBJECT: {
						return sendQuestDialog(env, 10002);
					}
					default: {
						return sendQuestEndDialog(env);
					}
				}
			}
		}
		return false;
	}

	@Override
	public boolean onKillEvent(QuestEnv env) {
		Player player = env.getPlayer();
		QuestState qs = player.getQuestStateList().getQuestState(questId);
		if (qs != null && qs.getStatus() == QuestStatus.START) {
			return defaultOnKillEvent(env, 218421, 1, true);
		}
		return false;
	}

	@Override
	public HandlerResult onItemUseEvent(QuestEnv env, Item item) {
		Player player = env.getPlayer();
		QuestState qs = player.getQuestStateList().getQuestState(questId);
		if (qs != null && qs.getStatus() == QuestStatus.START) {
			if (player.isInsideZone("LDF4B_ITEMUSEAREA_Q41530A")) {
				removeQuestItem(env, 182212531, 1);
				changeQuestStep(env, 0, 1, false);
				SpawnEngine.spawnObject(SpawnEngine.newSingleTimeSpawn(player.getWorldId(), 218421, player.getX() + 2, player.getY() - 2, player.getZ(), (byte) 0), player.getInstanceId());
				return HandlerResult.SUCCESS;
			}
		}
		return HandlerResult.FAILED;
	}
}
