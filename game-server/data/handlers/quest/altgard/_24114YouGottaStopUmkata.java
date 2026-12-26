package quest.altgard;

import static com.aionemu.gameserver.model.DialogAction.*;

import com.aionemu.gameserver.model.ChatType;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.VisibleObject;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.network.aion.serverpackets.SM_SYSTEM_MESSAGE;
import com.aionemu.gameserver.questEngine.handlers.AbstractQuestHandler;
import com.aionemu.gameserver.questEngine.model.QuestActionType;
import com.aionemu.gameserver.questEngine.model.QuestEnv;
import com.aionemu.gameserver.questEngine.model.QuestState;
import com.aionemu.gameserver.questEngine.model.QuestStatus;
import com.aionemu.gameserver.services.QuestService;
import com.aionemu.gameserver.utils.PacketSendUtility;

/**
 * 4.8 Q24114 ("You Gotta Stop Umkata"), verified against client ScriptDLL64.dll and quest_q24114.html.
 */
public class _24114YouGottaStopUmkata extends AbstractQuestHandler {

	private static final int GULKALLA = 203649;
	private static final int JEWEL_BOX = 700097;
	private static final int GRAVE = 700098;
	private static final int UMKATA = 210752;
	private static final int[] HERO_SPIRITS = { 210588, 210722 };
	private static final int ALTGARD_WORLD_ID = 220030000;
	private static final int UMKATA_BONES = 182215474;
	private static final int UMKATA_EARRINGS = 182215475;
	private static final int UMKATA_WEAPON = 182215476;
	private static final int[] OFFER_ITEMS = { UMKATA_BONES, UMKATA_EARRINGS, UMKATA_WEAPON };
	private static final int MOVIE_UMKATA_PLAN = 64; // CS_DF1_014
	private static final int MSG_UMKATA_SPAWN = 1100623; // STR_QUEST_SAY_024
	private static final int MSG_EMPTY_HANDS = 1100646; // STR_QUEST_SAY_047

	public _24114YouGottaStopUmkata() {
		super(24114);
	}

	@Override
	public void register() {
		qe.registerOnEnterWorld(questId);
		qe.registerQuestNpc(GULKALLA).addOnQuestStart(questId);
		for (int npcId : new int[] { GULKALLA, JEWEL_BOX, GRAVE })
			qe.registerQuestNpc(npcId).addOnTalkEvent(questId);
		for (int npcId : new int[] { 210588, 210722, UMKATA })
			qe.registerQuestNpc(npcId).addOnKillEvent(questId);
	}

	@Override
	public boolean onEnterWorldEvent(QuestEnv env) {
		QuestState qs = env.getPlayer().getQuestStateList().getQuestState(questId);
		return qs != null && repairLegacyFinalStep(env, qs);
	}

	@Override
	public boolean onCanAct(QuestEnv env, QuestActionType questEventType, Object... objects) {
		if (questEventType != QuestActionType.ACTION_ITEM_USE)
			return super.onCanAct(env, questEventType, objects);
		Player player = env.getPlayer();
		QuestState qs = player.getQuestStateList().getQuestState(questId);
		if (qs == null || qs.getStatus() != QuestStatus.START || qs.getQuestVarById(0) != 4)
			return false;
		int targetId = env.getTargetId();
		if (targetId == JEWEL_BOX)
			return player.getInventory().getItemCountByItemId(UMKATA_EARRINGS) < 1;
		if (targetId == GRAVE)
			return player.getWorldId() == ALTGARD_WORLD_ID;
		return false;
	}

	@Override
	public boolean onDialogEvent(QuestEnv env) {
		Player player = env.getPlayer();
		QuestState qs = player.getQuestStateList().getQuestState(questId);
		int targetId = env.getTargetId();
		if (targetId != GULKALLA && targetId != JEWEL_BOX && targetId != GRAVE)
			return false;
		int action = env.getDialogActionId();
		if (qs == null || qs.isStartable()) {
			if (targetId == GULKALLA && sendQuestNoneDialog(env, GULKALLA, SELECT_NONE))
				return true;
		} else {
			repairLegacyFinalStep(env, qs);
			if (qs.getStatus() == QuestStatus.REWARD) {
				if (targetId == GULKALLA) {
					if (action == USE_OBJECT || action == QUEST_SELECT)
						return sendQuestDialog(env, SELECT2);
					if (action == SELECT_QUEST_REWARD)
						return sendQuestEndDialog(env);
					if (action >= SELECTED_QUEST_REWARD1 && action <= SELECTED_QUEST_NOREWARD)
						return sendQuestEndDialog(env, OFFER_ITEMS);
				}
			} else if (qs.getStatus() == QuestStatus.START) {
				return onProgressDialog(env, targetId, action, qs.getQuestVarById(0));
			}
		}
		return handleRemainingDialog(env, targetId, action);
	}

	private boolean onProgressDialog(QuestEnv env, int targetId, int action, int var) {
		Player player = env.getPlayer();
		if (targetId == GULKALLA) {
			if (var == 3 || var == 4) {
				if (action == QUEST_SELECT)
					return sendQuestDialog(env, var == 3 ? SELECT1 : SELECT1_1_1_1);
				if (action == SELECT1_1 || action == SELECT1_1_1_1)
					return sendQuestDialog(env, action);
				if (action == SELECT1_1_1) {
					if (var == 3)
						playQuestMovie(env, MOVIE_UMKATA_PLAN);
					return sendQuestDialog(env, SELECT1_1_1);
				}
				if (action == SETPRO1)
					return var == 3 ? defaultCloseDialog(env, 3, 4) : closeDialogWindow(env);
			}
		} else if (targetId == JEWEL_BOX && var == 4 && action == USE_OBJECT) {
			return true; // Native object loot supplies Umkata's Earrings (182215475).
		} else if (targetId == GRAVE && var == 4 && player.getWorldId() == ALTGARD_WORLD_ID) {
			if (action == USE_OBJECT || action == QUEST_SELECT)
				return sendQuestDialog(env, SELECT3);
			if (action == CHECK_USER_HAS_QUEST_ITEM) {
				if (!QuestService.collectItemCheck(env, false)) {
					PacketSendUtility.sendPacket(player, new SM_SYSTEM_MESSAGE(MSG_EMPTY_HANDS));
					return closeDialogWindow(env);
				}
				if (!(env.getVisibleObject() instanceof Npc grave))
					return false;
				// One shared encounter at this native grave; repeated clicks cannot pile up summons.
				synchronized (grave) {
					if (grave.getWorldMapInstance().getNpcs(UMKATA).stream().noneMatch(npc -> npc.isSpawned() && !npc.isDead())) {
						VisibleObject spawned = spawnForFiveMinutes(UMKATA, grave.getWorldMapInstance(), 2889.9834f, 1741.3108f, 254.75f, (byte) 0);
						if (spawned instanceof Npc umkata)
							PacketSendUtility.broadcastPacket(grave, new SM_SYSTEM_MESSAGE(ChatType.NPC, umkata, MSG_UMKATA_SPAWN));
					}
				}
				return closeDialogWindow(env);
			}
			if (action == FINISH_DIALOG)
				return closeDialogWindow(env);
		}
		return handleRemainingDialog(env, targetId, action);
	}

	private boolean handleRemainingDialog(QuestEnv env, int targetId, int action) {
		if (action == USE_OBJECT)
			return false; // Let ordinary NPC menus/object use continue when this quest has no interaction.
		if (action == QUEST_SELECT && targetId == GULKALLA)
			return sendQuestSelectionDialog(env);
		// Never let an early report, repeated button or stale reward become an HTML page ID.
		return closeDialogWindow(env);
	}

	private boolean repairLegacyFinalStep(QuestEnv env, QuestState qs) {
		int var = qs.getQuestVarById(0);
		if (qs.getStatus() == QuestStatus.START && var == 5 || qs.getStatus() == QuestStatus.REWARD && var != 4) {
			qs.setQuestVarById(0, 4);
			qs.setStatus(QuestStatus.REWARD);
			removeOfferItems(env, QuestStatus.REWARD);
			updateQuestStatus(env);
			return true;
		}
		return false;
	}

	private void removeOfferItems(QuestEnv env, QuestStatus status) {
		Player player = env.getPlayer();
		if (player.getInventory() == null)
			return;
		for (int itemId : OFFER_ITEMS) {
			long count = player.getInventory().getItemCountByItemId(itemId);
			if (count > 0)
				removeQuestItem(env, itemId, count, status);
		}
	}

	@Override
	public boolean onKillEvent(QuestEnv env) {
		QuestState qs = env.getPlayer().getQuestStateList().getQuestState(questId);
		if (qs == null || qs.getStatus() != QuestStatus.START)
			return false;
		int var = qs.getQuestVarById(0);
		if (var < 3)
			return defaultOnKillEvent(env, HERO_SPIRITS, 0, 3);
		if (var == 4 && env.getTargetId() == UMKATA) {
			// Client ScriptDLL64 OnSummary requires status=REWARD with var=4 (not var=5) to show "Report back to Gulkalla."
			if (changeQuestStep(env, 4, 4, true)) {
				removeOfferItems(env, QuestStatus.REWARD);
				return true;
			}
		}
		return false;
	}
}
