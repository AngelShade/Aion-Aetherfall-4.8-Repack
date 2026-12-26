package quest.verteron;

import static com.aionemu.gameserver.model.DialogAction.*;

import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.questEngine.handlers.AbstractQuestHandler;
import com.aionemu.gameserver.questEngine.model.QuestEnv;
import com.aionemu.gameserver.questEngine.model.QuestState;
import com.aionemu.gameserver.questEngine.model.QuestStatus;
import com.aionemu.gameserver.services.QuestService;
import com.aionemu.gameserver.utils.PositionUtil;

/** Native Q1016 transformation endpoint, matching the installed 4.8 Q14112 ScriptDLL64 state machine and dialogs. */
public class _14112PollutionResolution extends AbstractQuestHandler {

	private static final int GEOLUS = 203149, LEPIOS = 203148, KATO = 203195, BUBBLEGUT = 210318, MEDICINE = 182215455;
	private static final int VERTERON = 210030000;
	/** Retail 4.8 ScriptDLL64 (0x15a390 / 0x12b110 / 0x8f6980): SECTION_5 == 1 activates Step 1 (Talk with Lepios). */
	private static final int LEPIOS_STEP_VARS = 0x40000000;

	public _14112PollutionResolution() {
		super(14112);
	}

	@Override
	public void register() {
		qe.registerOnEnterWorld(questId);
		qe.registerQuestNpc(GEOLUS).addOnQuestStart(questId);
		for (int npc : new int[] { GEOLUS, LEPIOS, KATO })
			qe.registerQuestNpc(npc).addOnTalkEvent(questId);
		qe.registerQuestNpc(BUBBLEGUT).addOnKillEvent(questId);
	}

	@Override
	public boolean onEnterWorldEvent(QuestEnv env) {
		Player player = env.getPlayer();
		QuestState state = player.getQuestStateList().getQuestState(questId);
		if (state == null)
			return false;
		if (state.getStatus() == QuestStatus.START && state.getQuestVarById(0) == 0) {
			// Heal legacy saves written with var1=1 (0x40), which ScriptDLL64 OnSummary (0x550fe) misreads as 1/1 kill done.
			if (state.getQuestVarById(1) != 0) {
				state.setQuestVar(0);
				updateQuestStatus(env);
			}
			// Only recover the potion on login for saves already past Step 1 (SECTION_5 == 0); Step 1 obtains it from Lepios.
			if (state.getQuestVarById(5) == 0 && player.getInventory().getItemCountByItemId(MEDICINE) == 0)
				giveQuestItem(env, MEDICINE, 1);
		} else if (state.getStatus() == QuestStatus.REWARD && state.getQuestVars().getQuestVars() != 1) {
			state.setQuestVar(1);
			updateQuestStatus(env);
		}
		return false;
	}

	@Override
	public boolean onDialogEvent(QuestEnv env) {
		Player player = env.getPlayer();
		QuestState state = player.getQuestStateList().getQuestState(questId);
		int npc = env.getTargetId(), action = env.getDialogActionId();
		if (state == null || state.isStartable()) {
			if (npc != GEOLUS)
				return false;
			switch (action) {
				case QUEST_SELECT:
					return sendQuestDialog(env, SELECT1);
				case ASK_QUEST_ACCEPT:
					return sendQuestDialog(env, 4);
				case QUEST_ACCEPT:
				case QUEST_ACCEPT_1:
				case QUEST_ACCEPT_SIMPLE:
					if (QuestService.startQuest(env, QuestStatus.START, true, LEPIOS_STEP_VARS)) {
						return action != QUEST_ACCEPT_SIMPLE && env.getVisibleObject() instanceof Npc
							? sendQuestDialog(env, 1003)
							: closeDialogWindow(env);
					}
					return closeDialogWindow(env);
				case QUEST_REFUSE_1:
				case QUEST_REFUSE_2:
					return sendQuestDialog(env, 1004);
				case QUEST_REFUSE_SIMPLE:
					return closeDialogWindow(env);
				case FINISH_DIALOG:
					return sendQuestSelectionDialog(env);
				default:
					return false;
			}
		}
		if (state.getStatus() == QuestStatus.REWARD
			|| state.getStatus() == QuestStatus.START && state.getQuestVarById(0) >= 1) {
			if (npc != KATO)
				return false;
			if (action == QUEST_SELECT || action == USE_OBJECT)
				return sendQuestDialog(env, SELECT5);
			if (action == SELECT_QUEST_REWARD && state.getStatus() != QuestStatus.REWARD) {
				state.setQuestVar(1);
				state.setStatus(QuestStatus.REWARD);
				updateQuestStatus(env);
			}
			return sendQuestEndDialog(env);
		}
		if (state.getStatus() != QuestStatus.START || state.getQuestVarById(0) != 0)
			return false;
		boolean missingMedicine = player.getInventory().getItemCountByItemId(MEDICINE) == 0;
		boolean onLepiosStep = state.getQuestVarById(5) == 1;
		if (npc == GEOLUS) {
			if (!onLepiosStep && (action == QUEST_SELECT || action == USE_OBJECT) && missingMedicine)
				giveQuestItem(env, MEDICINE, 1);
			return false;
		}
		if (npc != LEPIOS)
			return false;
		// Offer Lepios's briefing when chosen explicitly, on Step 1 (SECTION_5 == 1), or when replacing a spent/lost potion.
		if (action == QUEST_SELECT || (action == USE_OBJECT && (onLepiosStep || missingMedicine)))
			return sendQuestDialog(env, SELECT2);
		if (action == SELECT2_1)
			return sendQuestDialog(env, action);
		if (action == SETPRO1) {
			if (missingMedicine && !giveQuestItem(env, MEDICINE, 1))
				return false;
			// Retail 4.8 ScriptDLL64 (0x15a3c0 -> 0x56790): clear SECTION_5 to 0 so Bubblegut (0/1) activates cleanly.
			state.setQuestVar(0);
			updateQuestStatus(env);
			return closeDialogWindow(env);
		}
		return false;
	}

	@Override
	public boolean onKillEvent(QuestEnv env) {
		Player player = env.getPlayer();
		QuestState state = player.getQuestStateList().getQuestState(questId);
		if (state == null || env.getTargetId() != BUBBLEGUT || player.getWorldId() != VERTERON
			|| state.getStatus() != QuestStatus.START && state.getStatus() != QuestStatus.REWARD)
			return false;
		Npc corpse = (Npc) env.getVisibleObject();
		// Q1016/Q14112 spawns Kato where Poisonous Bubblegut falls; repeating the kill recovers Kato if his 5m timer expires.
		if (player.getKnownList().findObject(known -> known.get() instanceof Npc npc && npc.getNpcId() == KATO
			&& npc.isSpawned() && !npc.isDead() && PositionUtil.isInRange(corpse, npc, 15)) == null)
			spawnForFiveMinutes(KATO, corpse.getPosition(), (byte) 0);
		if (state.getStatus() == QuestStatus.START || state.getQuestVars().getQuestVars() != 1) {
			state.setQuestVar(1);
			state.setStatus(QuestStatus.REWARD);
			updateQuestStatus(env);
		}
		return true;
	}
}
