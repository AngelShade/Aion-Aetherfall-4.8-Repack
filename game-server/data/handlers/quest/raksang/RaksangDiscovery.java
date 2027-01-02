package quest.raksang;

import static com.aionemu.gameserver.model.DialogAction.*;

import com.aionemu.gameserver.model.gameobjects.Item;
import com.aionemu.gameserver.questEngine.handlers.AbstractQuestHandler;
import com.aionemu.gameserver.questEngine.handlers.HandlerResult;
import com.aionemu.gameserver.questEngine.model.QuestEnv;
import com.aionemu.gameserver.questEngine.model.QuestState;
import com.aionemu.gameserver.questEngine.model.QuestStatus;
import com.aionemu.gameserver.services.QuestService;

public abstract class RaksangDiscovery extends AbstractQuestHandler {

	private final int starter;
	private final int recipient;
	private final boolean egg;

	protected RaksangDiscovery(int id, int starter, int recipient) {
		super(id);
		this.starter = starter;
		this.recipient = recipient;
		egg = id == 18703 || id == 28703;
	}

	@Override
	public void register() {
		qe.registerQuestItem(starter, questId);
		qe.registerQuestNpc(recipient).addOnTalkEvent(questId);
		if (egg) {
			qe.registerQuestItem(starter + 1, questId);
			qe.registerQuestNpc(799431).addOnTalkEvent(questId);
			qe.registerQuestNpc(701115).addOnTalkEvent(questId);
			qe.registerOnGetItem(starter + 2, questId);
		}
	}

	@Override
	public HandlerResult onItemUseEvent(QuestEnv env, Item item) {
		QuestState qs = env.getPlayer().getQuestStateList().getQuestState(questId);
		if (item.getItemId() == starter && (qs == null || qs.isStartable()))
			return HandlerResult.fromBoolean(sendQuestDialog(env, 4));
		if (egg && item.getItemId() == starter + 1 && qs != null && qs.getStatus() == QuestStatus.START && qs.getQuestVarById(0) == 1)
			return HandlerResult.fromBoolean(useQuestItem(env, item, 1, 2, false));
		return HandlerResult.FAILED;
	}

	@Override
	public boolean onGetItemEvent(QuestEnv env) {
		return egg && defaultOnGetItemEvent(env, 3, 3, true);
	}

	@Override
	public boolean onDialogEvent(QuestEnv env) {
		QuestState qs = env.getPlayer().getQuestStateList().getQuestState(questId);
		int action = env.getDialogActionId();
		int npc = env.getTargetId();
		if (qs == null || qs.isStartable()) {
			if (npc != 0 || (action != QUEST_ACCEPT_1 && action != QUEST_ACCEPT) || env.getPlayer().getInventory().getItemCountByItemId(starter) < 1)
				return false;
			if (!QuestService.startQuest(env))
				return false;
			if (egg && giveQuestItem(env, starter + 1, 1))
				removeQuestItem(env, starter, 1);
			return closeDialogWindow(env);
		}
		boolean talk = action == USE_OBJECT || action == QUEST_SELECT;
		if (qs.getStatus() == QuestStatus.REWARD && npc == recipient) {
			if (talk)
				return sendQuestDialog(env, egg ? 10002 : 2375);
			if (action == SELECT_QUEST_REWARD)
				return sendQuestDialog(env, 5);
			return sendQuestEndDialog(env);
		}
		if (qs.getStatus() != QuestStatus.START)
			return false;
		if (!egg && npc == recipient) {
			if (talk)
				return sendQuestDialog(env, 2375);
			return action == SELECT_QUEST_REWARD && env.getPlayer().getInventory().getItemCountByItemId(starter) > 0
				&& defaultCloseDialog(env, 0, 1, true, true);
		}
		if (!egg)
			return false;
		int step = qs.getQuestVarById(0);
		if (npc == 799431 && step == 0) {
			if (talk)
				return sendQuestDialog(env, 1011);
			if (action != SETPRO1)
				return false;
			if (env.getPlayer().getInventory().getItemCountByItemId(starter + 1) == 0) {
				if (env.getPlayer().getInventory().getItemCountByItemId(starter) == 0 || !giveQuestItem(env, starter + 1, 1))
					return false;
				removeQuestItem(env, starter, 1);
			}
			return defaultCloseDialog(env, 0, 1);
		}
		if (npc == 799431 && step == 2)
			return talk ? sendQuestDialog(env, 1693) : action == SETPRO3 && defaultCloseDialog(env, 2, 3);
		return npc == 701115 && step == 3 && action == USE_OBJECT;
	}
}
