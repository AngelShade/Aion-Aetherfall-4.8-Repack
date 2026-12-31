package quest.tiamaranta;

import static com.aionemu.gameserver.model.DialogAction.*;

import com.aionemu.gameserver.world.zone.ZoneInstance;
import com.aionemu.gameserver.spawnengine.SpawnEngine;
import com.aionemu.gameserver.model.DialogAction;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.questEngine.handlers.AbstractQuestHandler;
import com.aionemu.gameserver.questEngine.model.QuestEnv;
import com.aionemu.gameserver.questEngine.model.QuestState;
import com.aionemu.gameserver.questEngine.model.QuestStatus;
import com.aionemu.gameserver.services.QuestService;

/**
 * @author Cheatkiller
 */
public class _41518RumorsAbound extends AbstractQuestHandler {

	private final static int questId = 41518;

	public _41518RumorsAbound() {
		super(questId);
	}

	@Override
	public void register() {
		qe.registerCanAct(questId, 701260);
		qe.registerQuestNpc(205938).addOnQuestStart(questId);
		qe.registerQuestNpc(205938).addOnTalkEvent(questId);
		qe.registerQuestNpc(701260).addOnTalkEvent(questId);
		qe.registerOnEnterZone("SUSPICIOUS_VILLAGE_ENTRANCE_600030000", questId);
		qe.registerOnEnterZone("ARACHI_FLOATING_ISLAND_600030000", questId);
	}

	@Override
	public boolean onDialogEvent(QuestEnv env) {
		Player player = env.getPlayer();
		QuestState qs = player.getQuestStateList().getQuestState(questId);
		int dialog = env.getDialogActionId();
		int targetId = env.getTargetId();

		if (qs == null || qs.isStartable()) {
			if (targetId == 205938) {
				if (dialog == DialogAction.USE_OBJECT) {
					return sendQuestDialog(env, 4762);
				} else if (dialog == DialogAction.QUEST_ACCEPT_SIMPLE) {
					giveQuestItem(env, 182212588, 1);
					return sendQuestStartDialog(env);
				} else {
					return sendQuestStartDialog(env);
				}
			}
		} else if (qs.getStatus() == QuestStatus.START) {
			if (targetId == 701260) {
				SpawnEngine.spawnObject(SpawnEngine.newSingleTimeSpawn(player.getWorldId(), 218731, player.getX() + 2, player.getY() + 2, player.getZ(), (byte) 0), player.getInstanceId());
				SpawnEngine.spawnObject(SpawnEngine.newSingleTimeSpawn(player.getWorldId(), 218732, player.getX() - 2, player.getY() - 2, player.getZ(), (byte) 0), player.getInstanceId());
				changeQuestStep(env, 0, 1, false);
				return true;
			}
		} else if (qs.getStatus() == QuestStatus.REWARD) {
			if (targetId == 205938) {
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
	public boolean onEnterZoneEvent(QuestEnv env, ZoneInstance zone) {
		String zoneName = zone.getZoneTemplate().getName();
		Player player = env.getPlayer();
		if (player == null)
			return false;
		QuestState qs = player.getQuestStateList().getQuestState(questId);
		if (qs != null && qs.getStatus() == QuestStatus.START) {
			int var = qs.getQuestVarById(0);
			if (zoneName.equals("SUSPICIOUS_VILLAGE_ENTRANCE_600030000")) {
				if (var == 2) {
					changeQuestStep(env, 2, 2, true);
					return true;
				}
			} else if (zoneName.equals("ARACHI_FLOATING_ISLAND_600030000")) {
				if (var == 1) {
					changeQuestStep(env, 1, 2, false);
					return true;
				}
			}
		}
		return false;
	}
}
