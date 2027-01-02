package quest.raksang;

import static com.aionemu.gameserver.model.DialogAction.*;

import com.aionemu.gameserver.questEngine.handlers.AbstractQuestHandler;
import com.aionemu.gameserver.questEngine.model.QuestEnv;
import com.aionemu.gameserver.questEngine.model.QuestState;
import com.aionemu.gameserver.questEngine.model.QuestStatus;

public abstract class RaksangMessage extends AbstractQuestHandler {

	private final int contact;
	private final int recipient;

	protected RaksangMessage(int id, int contact, int recipient) {
		super(id);
		this.contact = contact;
		this.recipient = recipient;
	}

	@Override
	public void register() {
		qe.registerQuestNpc(799429).addOnQuestStart(questId);
		for (int npc : new int[] { 799429, contact, recipient })
			qe.registerQuestNpc(npc).addOnTalkEvent(questId);
	}

	@Override
	public boolean onDialogEvent(QuestEnv env) {
		QuestState qs = env.getPlayer().getQuestStateList().getQuestState(questId);
		int action = env.getDialogActionId();
		int npc = env.getTargetId();
		if (qs == null || qs.isStartable())
			return npc == 799429 && (action == QUEST_SELECT ? sendQuestDialog(env, 1011) : sendQuestStartDialog(env));
		if (qs.getStatus() == QuestStatus.REWARD && npc == recipient)
			return action == USE_OBJECT || action == QUEST_SELECT ? sendQuestDialog(env, 5) : sendQuestEndDialog(env);
		if (qs.getStatus() != QuestStatus.START)
			return false;
		int step = qs.getQuestVarById(0);
		if (npc == contact && step == 0)
			return switch (action) {
				case QUEST_SELECT, USE_OBJECT -> sendQuestDialog(env, 1352);
				case SELECT2_1 -> sendQuestDialog(env, 1353);
				case SETPRO1 -> defaultCloseDialog(env, 0, 1);
				default -> false;
			};
		if (npc == recipient && step == 1) {
			if (action == QUEST_SELECT || action == USE_OBJECT)
				return sendQuestDialog(env, 2375);
			if (action == SELECT_QUEST_REWARD && changeQuestStep(env, 1, 1, true))
				return sendQuestDialog(env, 5);
		}
		return false;
	}
}
