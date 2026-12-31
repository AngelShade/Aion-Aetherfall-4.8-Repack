package quest.sarpan;

import com.aionemu.gameserver.world.zone.ZoneInstance;
import com.aionemu.gameserver.utils.ThreadPoolManager;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.model.DialogAction;
import com.aionemu.gameserver.model.animations.TeleportAnimation;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.network.aion.serverpackets.SM_PLAY_MOVIE;
import com.aionemu.gameserver.network.aion.serverpackets.SM_SYSTEM_MESSAGE;
import com.aionemu.gameserver.questEngine.QuestEngine;
import com.aionemu.gameserver.questEngine.handlers.AbstractQuestHandler;
import com.aionemu.gameserver.questEngine.model.QuestEnv;
import com.aionemu.gameserver.questEngine.model.QuestState;
import com.aionemu.gameserver.questEngine.model.QuestStatus;
import com.aionemu.gameserver.services.instance.InstanceService;
import com.aionemu.gameserver.services.teleport.TeleportService;
import com.aionemu.gameserver.skillengine.SkillEngine;
import com.aionemu.gameserver.utils.PacketSendUtility;
import com.aionemu.gameserver.world.World;
import com.aionemu.gameserver.world.WorldMapInstance;

/**
 * @author zhkchi
 */
public class _10040AssaultOnTiamaranta extends AbstractQuestHandler {

	private final static int questId = 10040;

	public _10040AssaultOnTiamaranta() {
		super(questId);
	}

	@Override
	public void register() {
		qe.registerOnEnterWorld(questId);
		qe.registerOnLevelChanged(questId);
		qe.registerOnDie(questId);
		qe.registerQuestNpc(798926).addOnQuestStart(questId);
		qe.registerQuestNpc(800084).addOnTalkEvent(questId);
		qe.registerQuestNpc(799721).addOnTalkEvent(questId);
		qe.registerQuestNpc(800280).addOnTalkEvent(questId);
		qe.registerQuestNpc(205535).addOnTalkEvent(questId);
		qe.registerQuestNpc(730527).addOnTalkEvent(questId);
		qe.registerQuestNpc(205818).addOnAttackEvent(questId);
		qe.registerOnLeaveZone("EULOS_CAPTAINS_CABIN_300410000", questId);
		qe.registerOnLeaveZone("EULOS_DECK_300410000", questId);
	}

	@Override
	public void onLevelChangedEvent(Player player) {
		defaultOnLevelChangedEvent(player);
	}

	@Override
	public boolean onEnterWorldEvent(QuestEnv env) {
		Player player = env.getPlayer();
		QuestState qs = player.getQuestStateList().getQuestState(questId);

		if (qs != null && qs.getStatus() == QuestStatus.START) {
			if (player.getWorldId() != 300410000) {
				int var = qs.getQuestVarById(0);
				if (var > 1) {
					qs.setQuestVar(1);
					updateQuestStatus(env);
					PacketSendUtility.sendPacket(player, SM_SYSTEM_MESSAGE.STR_QUEST_SYSTEMMSG_GIVEUP(DataManager.QUEST_DATA.getQuestById(questId)
						.getName()));
					return true;
				}
			}
		} else if (qs != null && qs.getStatus() == QuestStatus.REWARD) {
			if (player.getWorldId() != 600020000) {
				qs.setStatus(QuestStatus.START);
				qs.setQuestVar(1);
				updateQuestStatus(env);
				PacketSendUtility.sendPacket(player, SM_SYSTEM_MESSAGE.STR_QUEST_SYSTEMMSG_GIVEUP(DataManager.QUEST_DATA.getQuestById(questId)
					.getName()));
				return true;
			}
		}
		return false;
	}

	@Override
	public boolean onDialogEvent(QuestEnv env) {
		Player player = env.getPlayer();
		QuestState qs = player.getQuestStateList().getQuestState(questId);
		int dialog = env.getDialogActionId();
		int targetId = env.getTargetId();

		if (qs == null) {
			if (targetId == 798926) {
				if (dialog == DialogAction.QUEST_SELECT) {
					return sendQuestDialog(env, 1011);
				} else {
					return sendQuestStartDialog(env);
				}
			}
		}

		if (qs == null)
			return false;

		int var = qs.getQuestVarById(0);

		if (qs.getStatus() == QuestStatus.START) {
			if (targetId == 798926 && var == 0) {
				if (env.getDialogActionId() == DialogAction.QUEST_SELECT)
					return sendQuestDialog(env, 1011);
				else if (env.getDialogActionId() == DialogAction.SETPRO1) {
					changeQuestStep(env, 0, 1, false);
					return closeDialogWindow(env);
				} else
					return sendQuestStartDialog(env);
			} else if (targetId == 800084 && var == 1) {
				if (env.getDialogActionId() == DialogAction.QUEST_SELECT)
					return sendQuestDialog(env, 1352);
				else if (env.getDialogActionId() == DialogAction.SETPRO2) {
					WorldMapInstance newInstance = InstanceService.getNextAvailableInstance(300410000, player);
					TeleportService.teleportTo(player, 300410000, newInstance.getInstanceId(), 772, 211, 1029);
					changeQuestStep(env, 1, 2, false);
					PacketSendUtility.sendPacket(player, new SM_PLAY_MOVIE(true, 0, questId, 18, true));
					return closeDialogWindow(env);
				} else
					return sendQuestStartDialog(env);
			} else if (targetId == 799721 && var == 2) {
				if (env.getDialogActionId() == DialogAction.QUEST_SELECT)
					return sendQuestDialog(env, 1693);
				else if (env.getDialogActionId() == DialogAction.SELECT3_1)
					return sendQuestDialog(env, 1694);
				else if (env.getDialogActionId() == DialogAction.SETPRO3) {
					changeQuestStep(env, 2, 3, false);
					return closeDialogWindow(env);
				} else
					return sendQuestStartDialog(env);
			} else if (targetId == 730527 && var == 3) {
				if (env.getDialogActionId() == DialogAction.USE_OBJECT) {
					TeleportService.teleportTo(player, 300410000, player.getInstanceId(), 756, 214, 1029, (byte) 116, TeleportAnimation.FADE_OUT_BEAM);
					return true;
				} else
					return sendQuestStartDialog(env);
			} else if (targetId == 800280) {
				if (env.getDialogActionId() == DialogAction.USE_OBJECT)
					return sendQuestDialog(env, 2716);
				else if (env.getDialogActionId() == DialogAction.SELECT6_1)
					return sendQuestDialog(env, 2717);
				/*
				 * else if (env.getDialogActionId() == DialogAction.SET_SUCCEED) { TeleportService.teleportTo(player, 600020000, 1216f, 1360f, 1358f, (byte) 0,
				 * TeleportAnimation.FADE_OUT_BEAM);
				 */
				else if (env.getDialogActionId() == DialogAction.SET_SUCCEED) {
					qs.setStatus(QuestStatus.REWARD);
					updateQuestStatus(env);
					TeleportService.teleportTo(player, 600020000, 1, 1219, 1361, 1359, (byte) 70, TeleportAnimation.FADE_OUT_BEAM);
					return closeDialogWindow(env);
				} else
					return sendQuestStartDialog(env);
			}
			return false;
		} else if (qs.getStatus() == QuestStatus.REWARD) {
			if (targetId == 205535) {
				if (dialog == DialogAction.USE_OBJECT) {
					return sendQuestDialog(env, 10002);
				} else {
					return sendQuestEndDialog(env);
				}
			}
		}
		return false;
	}

	@Override
	public boolean onAttackEvent(final QuestEnv env) {
		final Player player = env.getPlayer();
		final QuestState qs = player.getQuestStateList().getQuestState(questId);
		if (qs != null && qs.getStatus() == QuestStatus.START) {
			int var = qs.getQuestVars().getQuestVars();
			if (var == 3) {
				int targetId = env.getTargetId();

				if (targetId == 205818) {
					qs.setQuestVar(4);

					SkillEngine.getInstance().applyEffectDirectly(20412, 1, player, player, 18000, null);

					final WorldMapInstance instance = InstanceService.getRegisteredInstance(300410000, player.getObjectId());
					for (Npc npc : instance.getNpcs()) {
						switch (npc.getNpcId()) {
							case 800280:
							case 800295:
							case 800296:
							case 800294:
							case 800297:
							case 800298:
								break;
							default:
								SkillEngine.getInstance().applyEffectDirectly(20412, 1, npc, npc, 18000, null);
						}
					}

					messadges(env);
					ThreadPoolManager.getInstance().schedule(new Runnable() {

						@Override
						public void run() {

							for (Npc npc : instance.getNpcs()) {
								switch (npc.getNpcId()) {
									case 800280:
									case 800295:
									case 800296:
									case 800294:
									case 800297:
									case 800298:
										npc.getEffectController().removeAllEffects();

										break;
									default:
										npc.getController().delete();
								}
							}
							qs.setQuestVar(11);
							updateQuestStatus(env);
						}
					}, 18000);
				}
			}
		}
		return false;
	}

	@Override
	public boolean onDieEvent(QuestEnv env) {
		Player player = env.getPlayer();
		QuestState qs = player.getQuestStateList().getQuestState(questId);
		if (qs != null && qs.getStatus() == QuestStatus.START) {
			int var = qs.getQuestVarById(0);
			if (var > 1) {
				qs.setQuestVar(1);
				updateQuestStatus(env);
				PacketSendUtility.sendPacket(player, SM_SYSTEM_MESSAGE.STR_QUEST_SYSTEMMSG_GIVEUP(DataManager.QUEST_DATA.getQuestById(questId)
					.getName()));
				return true;
			}
		}
		return false;
	}

	private void messadges(QuestEnv env) {
		env.getPlayer().getPosition().getWorldMapInstance().forEachNpc(npc -> {
			final int npcId = npc.getNpcId();
			final int objectId = npc.getObjectId();
			switch (npcId) {
				case 800280:
					sendMsg(1111387, objectId, true, 1000);
					sendMsg(1111390, objectId, true, 12000);
					sendMsg(1111391, objectId, true, 18000);
					break;
				case 800294:
					sendMsg(1111388, objectId, true, 4000);
					break;
				case 800298:
					sendMsg(1111389, objectId, true, 8000);
					break;
				case 800297:
					sendMsg(1111392, objectId, true, 15000);
					break;
			}
		});
	}

	private void sendMsg(final int msg, final int Obj, final boolean isShout, int time) {
		ThreadPoolManager.getInstance().schedule(new Runnable() {

			@Override
			public void run() {
				World.getInstance().forEachPlayer(player -> {
				if (player.isOnline()) {
					PacketSendUtility.sendPacket(player, new SM_SYSTEM_MESSAGE(msg));
				}
			});
			}

		}, time);
	}

	@Override
	public boolean onLeaveZoneEvent(QuestEnv env, ZoneInstance zone) {
		String zoneName = zone.getZoneTemplate().getName();
		Player player = env.getPlayer();
		QuestState qs = player.getQuestStateList().getQuestState(questId);
		if (qs == null || qs.getStatus() != QuestStatus.START)
			return false;
		if (zoneName.equals("EULOS_CAPTAINS_CABIN_300410000")) {
			if (qs.getQuestVarById(0) < 3) {
				qs.setQuestVarById(0, 1);
				return true;
			}
		} else if (zoneName.equals("EULOS_DECK_300410000")) {
			qs.setQuestVarById(0, 1);
			return true;
		}
		return false;
	}
}
