package quest.raksang;

import static com.aionemu.gameserver.model.DialogAction.*;

import com.aionemu.gameserver.questEngine.handlers.AbstractQuestHandler;
import com.aionemu.gameserver.questEngine.model.QuestEnv;
import com.aionemu.gameserver.questEngine.model.QuestState;
import com.aionemu.gameserver.questEngine.model.QuestStatus;
import com.aionemu.gameserver.world.zone.ZoneInstance;

public abstract class RaksangPrison extends AbstractQuestHandler {

	private static final String CHASM = "RAKSANG_DUNGEON_CHASM_300310000";
	private final int giver;

	protected RaksangPrison(int id, int giver) {
		super(id);
		this.giver = giver;
	}

	@Override
	public void register() {
		qe.registerQuestNpc(giver).addOnQuestStart(questId);
		for (int npc : new int[] { giver, 799439, 799438, 799429 })
			qe.registerQuestNpc(npc).addOnTalkEvent(questId);
		for (int npc : new int[] { 730453, 730454, 730455, 730456, 217392, 217425, 217451, 217764, 217475, 217647 })
			qe.registerQuestNpc(npc).addOnKillEvent(questId);
		qe.registerOnEnterZone(CHASM, questId);
	}

	@Override
	public boolean onDialogEvent(QuestEnv env) {
		QuestState qs = env.getPlayer().getQuestStateList().getQuestState(questId);
		int npc = env.getTargetId();
		int action = env.getDialogActionId();
		if (qs == null || qs.isStartable())
			return npc == giver && (action == QUEST_SELECT ? sendQuestDialog(env, 4762) : sendQuestStartDialog(env));
		if (qs.getStatus() == QuestStatus.REWARD && npc == giver)
			return switch (action) {
				case USE_OBJECT, QUEST_SELECT -> sendQuestDialog(env, 10002);
				case SELECT_QUEST_REWARD -> sendQuestDialog(env, 5);
				default -> sendQuestEndDialog(env);
			};
		if (qs.getStatus() != QuestStatus.START)
			return false;
		int step = qs.getQuestVarById(0);
		boolean talk = action == QUEST_SELECT || action == USE_OBJECT;
		if (npc == 799439 && step == 0)
			return talk ? sendQuestDialog(env, 1011) : action == SETPRO1 && defaultCloseDialog(env, 0, 1);
		if (npc == 799438 && step == 1)
			return talk ? sendQuestDialog(env, 1352) : action == SETPRO2 && defaultCloseDialog(env, 1, 2);
		if (npc == 799429 && step == 4) {
			if (talk)
				return sendQuestDialog(env, 2375);
			if (action == SETPRO5) {
				playQuestMovie(env, 455);
				return defaultCloseDialog(env, 4, 5);
			}
		}
		if (npc == 799439 && step == 9)
			return talk ? sendQuestDialog(env, 4080) : action == SET_SUCCEED && defaultCloseDialog(env, 9, 9, true, false);
		return false;
	}

	@Override
	public boolean onKillEvent(QuestEnv env) {
		QuestState qs = env.getPlayer().getQuestStateList().getQuestState(questId);
		if (qs == null || qs.getStatus() != QuestStatus.START || env.getPlayer().getWorldId() != 300310000)
			return false;
		int npc = env.getTargetId();
		int step = qs.getQuestVarById(0);
		if (step == 2 && npc >= 730453 && npc <= 730456)
			return mark(env, qs, step, npc - 730452, 4);
		if (step == 5 && (npc == 217425 || npc == 217451))
			return mark(env, qs, step, npc == 217425 ? 1 : 2, 2);
		if (step == 3 && npc == 217392 || step == 7 && npc == 217764 || step == 8 && (npc == 217475 || npc == 217647))
			return changeQuestStep(env, step, step + 1);
		return false;
	}

	private boolean mark(QuestEnv env, QuestState qs, int step, int index, int total) {
		qs.setQuestVarById(index, 1);
		for (int i = 1; i <= total; i++) {
			if (qs.getQuestVarById(i) == 0) {
				updateQuestStatus(env);
				return true;
			}
		}
		for (int i = 1; i <= total; i++)
			qs.setQuestVarById(i, 0);
		return changeQuestStep(env, step, step + 1);
	}

	@Override
	public boolean onEnterZoneEvent(QuestEnv env, ZoneInstance zone) {
		QuestState qs = env.getPlayer().getQuestStateList().getQuestState(questId);
		return CHASM.equals(zone.getZoneTemplate().getName()) && qs != null && qs.getStatus() == QuestStatus.START
			&& qs.getQuestVarById(0) == 6 && changeQuestStep(env, 6, 7);
	}
}
