package ai.instance.muadasTrencher;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;

import com.aionemu.gameserver.ai.AIActions;
import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.ai.poll.AIQuestion;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.skillengine.SkillEngine;
import com.aionemu.gameserver.skillengine.model.Skill;
import com.aionemu.gameserver.utils.ThreadPoolManager;
import com.aionemu.gameserver.world.WorldPosition;

import ai.AggressiveNpcAI;

/**
 * @author xTz
 */
@AIName("sand_squall")
public class SandSquallAI extends AggressiveNpcAI {

	private final Set<Future<?>> tasks = ConcurrentHashMap.newKeySet();

	public SandSquallAI(Npc owner) {
		super(owner);
	}

	@Override
	public boolean canThink() {
		return false;
	}

	@Override
	protected void handleSpawned() {
		super.handleSpawned();
		tasks.add(ThreadPoolManager.getInstance().schedule(() -> {
			if (!isDead())
				AIActions.deleteOwner(this);
		}, 20000));
		castSkillTask(19896, 500);
		castSkillTask(19894, 500);
		castSkillTask(19894, 2500);
		castSkillTask(20444, 4500);
		castSkillTask(19894, 6500);
		castSkillTask(19894, 8500);
		castSkillTask(19894, 10500);
		castSkillTask(20444, 12500);
		castSkillTask(19894, 14500);
		castSkillTask(19894, 16500);
		castSkillTask(19895, 18500);
	}

	@Override
	protected void handleDespawned() {
		cancelTasks();
		super.handleDespawned();
	}

	@Override
	protected void handleDied() {
		cancelTasks();
		super.handleDied();
		AIActions.deleteOwner(this);
	}

	private void castSkillTask(int skillId, int delayMs) {
		tasks.add(ThreadPoolManager.getInstance().schedule(() -> {
			if (isDead())
				return;
			WorldPosition p = getPosition();
			if (p != null && p.getWorldMapInstance() != null) {
				Skill skill = SkillEngine.getInstance().getSkill(getOwner(), skillId, 60, getOwner());
				if (skill != null)
					skill.useNoAnimationSkill();
			}
		}, delayMs));
	}

	private void cancelTasks() {
		for (Future<?> task : tasks) {
			if (task != null && !task.isDone())
				task.cancel(false);
		}
		tasks.clear();
	}

	@Override
	public boolean ask(AIQuestion question) {
		return switch (question) {
			case IS_IMMUNE_TO_ABNORMAL_STATES -> true;
			case ALLOW_DECAY, ALLOW_RESPAWN, REWARD_LOOT, REWARD_AP_XP_DP_LOOT -> false;
			default -> super.ask(question);
		};
	}

}
