package quest.raksang;

import static com.aionemu.gameserver.model.DialogAction.*;

import com.aionemu.gameserver.questEngine.handlers.AbstractQuestHandler;
import com.aionemu.gameserver.questEngine.model.QuestEnv;
import com.aionemu.gameserver.questEngine.model.QuestState;
import com.aionemu.gameserver.questEngine.model.QuestStatus;
import com.aionemu.gameserver.services.QuestService;

public abstract class RaksangScales extends AbstractQuestHandler {

	protected RaksangScales(int id) {
		super(id);
	}

	@Override
	public void register() {
		qe.registerQuestNpc(799436).addOnQuestStart(questId);
		qe.registerQuestNpc(799436).addOnTalkEvent(questId);
	}

	@Override
	public boolean onDialogEvent(QuestEnv env) {
		if (env.getTargetId() != 799436)
			return false;
		QuestState qs = env.getPlayer().getQuestStateList().getQuestState(questId);
		int action = env.getDialogActionId();
		if (qs == null || qs.isStartable())
			return action == QUEST_SELECT && QuestService.startQuest(env) && sendQuestDialog(env, 1011);
		if (qs.getStatus() == QuestStatus.REWARD) {
			int tier = qs.getQuestVarById(0) - 1;
			if (tier < 0 || tier > 2)
				return false;
			qs.setRewardGroup(tier);
			return action == USE_OBJECT || action == QUEST_SELECT ? sendQuestDialog(env, 5 + tier) : sendQuestEndDialog(env);
		}
		if (qs.getStatus() != QuestStatus.START)
			return false;
		if (action == USE_OBJECT || action == QUEST_SELECT)
			return sendQuestDialog(env, 1011);
		int tier = switch (action) {
			case SELECT1 -> 0;
			case SELECT2 -> 1;
			case SELECT3 -> 2;
			default -> -1;
		};
		if (tier < 0)
			return false;
		int cost = 4 + 3 * tier;
		if (env.getPlayer().getInventory().getItemCountByItemId(182006427) < cost || !removeQuestItem(env, 182006427, cost))
			return sendQuestDialog(env, 1009);
		qs.setRewardGroup(tier);
		changeQuestStep(env, 0, tier + 1, true);
		return sendQuestDialog(env, 5 + tier);
	}
}
