package quest.elementis_forest;

import static com.aionemu.gameserver.model.DialogAction.*;

import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.questEngine.handlers.AbstractQuestHandler;
import com.aionemu.gameserver.questEngine.model.QuestEnv;
import com.aionemu.gameserver.questEngine.model.QuestState;
import com.aionemu.gameserver.questEngine.model.QuestStatus;

/**
 * @author Ritsu
 */
public class _30455JurdinsRelease extends AbstractQuestHandler {

	private static final int questId = 30455;

	public _30455JurdinsRelease() {
		super(questId);
	}

	@Override
	public void register() {
		qe.registerQuestNpc(205492).addOnQuestStart(questId);
		qe.registerQuestNpc(205492).addOnTalkEvent(questId);
		qe.registerQuestNpc(282203).addOnTalkEvent(questId);
		qe.registerQuestNpc(282204).addOnTalkEvent(questId);
		qe.registerQuestNpc(217238).addOnKillEvent(questId);
		qe.registerQuestNpc(217249).addOnKillEvent(questId);
	}

	@Override
	public boolean onDialogEvent(QuestEnv env) {
		Player player = env.getPlayer();
		QuestState qs = player.getQuestStateList().getQuestState(questId);
		int dialog = env.getDialogActionId();
		int targetId = env.getTargetId();

		if (qs == null) {
			if (targetId == 205492) {
				if (dialog == QUEST_SELECT)
					return sendQuestDialog(env, 4762);
				else
					return sendQuestStartDialog(env);
			}
		} else if (qs.getStatus() == QuestStatus.START) {
			int var = qs.getQuestVarById(0);
			if (targetId == 282203 && var == 0) {
				if (dialog == QUEST_SELECT)
					return sendQuestDialog(env, 1011);
				if (dialog == SETPRO1)
					return defaultCloseDialog(env, 0, 1);
			}
			if (targetId == 282204 && var == 2) {
				if (dialog == QUEST_SELECT)
					return sendQuestDialog(env, 1693);
				if (dialog == SET_SUCCEED)
					return defaultCloseDialog(env, 2, 2, true, false);
			}
		} else if (qs.getStatus() == QuestStatus.REWARD) {
			if (targetId == 205492)
				switch (dialog) {
					case USE_OBJECT: {
						return sendQuestDialog(env, 10002);
					}
					default: {
						return sendQuestEndDialog(env);
					}
				}
		}
		return false;
	}

	@Override
	public boolean onKillEvent(QuestEnv env) {
		int targetId = env.getTargetId();
		QuestState qs = env.getPlayer().getQuestStateList().getQuestState(questId);
		if (env.getPlayer().getWorldId() != 300260000 || (targetId != 217238 && targetId != 217249)
			|| qs == null || qs.getStatus() != QuestStatus.START || qs.getQuestVarById(0) > 1)
			return false;
		qs.setQuestVarById(0, 2);
		updateQuestStatus(env);
		return true;
	}
}
