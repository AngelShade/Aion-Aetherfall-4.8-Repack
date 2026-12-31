package quest.tiamaranta;

import static com.aionemu.gameserver.model.DialogAction.*;

import java.util.List;

import java.util.ArrayList;

import com.aionemu.gameserver.spawnengine.SpawnEngine;
import com.aionemu.gameserver.model.DialogAction;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.questEngine.handlers.AbstractQuestHandler;
import com.aionemu.gameserver.questEngine.model.QuestEnv;
import com.aionemu.gameserver.questEngine.model.QuestState;
import com.aionemu.gameserver.questEngine.model.QuestStatus;
import com.aionemu.gameserver.services.QuestService;

/**
 * @author Cheatkiller
 */
public class _41519KillTheShepherd extends AbstractQuestHandler {

	private final static int questId = 41519;
	private final List<Npc> junes = new ArrayList<Npc>();

	public _41519KillTheShepherd() {
		super(questId);
	}

	@Override
	public void register() {
		qe.registerQuestNpc(205938).addOnQuestStart(questId);
		qe.registerQuestNpc(701316).addOnTalkEvent(questId);
		qe.registerQuestNpc(218333).addOnKillEvent(questId);
		qe.registerQuestNpc(205914).addOnTalkEvent(questId);
	}

	@Override
	public boolean onDialogEvent(QuestEnv env) {
		Player player = env.getPlayer();
		QuestState qs = player.getQuestStateList().getQuestState(questId);
		int dialog = env.getDialogActionId();
		int targetId = env.getTargetId();

		if (qs == null || qs.isStartable()) {
			if (targetId == 205938) {
				if (dialog == DialogAction.QUEST_SELECT) {
					return sendQuestDialog(env, 4762);
				} else {
					return sendQuestStartDialog(env);
				}
			}
		} else if (qs.getStatus() == QuestStatus.START) {
			if (targetId == 701316) {
				Npc npc = (Npc) env.getVisibleObject();
				junes.add((Npc) SpawnEngine.spawnObject(SpawnEngine.newSingleTimeSpawn(npc.getWorldId(), 701261, npc.getX() + 2, npc.getY() + 2, npc.getZ(), npc.getHeading()), npc.getInstanceId()));
				junes.add((Npc) SpawnEngine.spawnObject(SpawnEngine.newSingleTimeSpawn(npc.getWorldId(), 701261, npc.getX() - 2, npc.getY() + 2, npc.getZ(), npc.getHeading()), npc.getInstanceId()));
				junes.add((Npc) SpawnEngine.spawnObject(SpawnEngine.newSingleTimeSpawn(npc.getWorldId(), 701261, npc.getX() - 2, npc.getY() - 2, npc.getZ(), npc.getHeading()), npc.getInstanceId()));
				return useQuestObject(env, 0, 1, false, false);
			}
		} else if (qs.getStatus() == QuestStatus.REWARD) {
			if (targetId == 205914) {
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
			int var = qs.getQuestVarById(0);
			if (var == 1) {
				for (Npc june : junes) {
					june.getController().delete();
				}
				return defaultOnKillEvent(env, 218333, 1, true);
			}
		}
		return false;
	}
}
