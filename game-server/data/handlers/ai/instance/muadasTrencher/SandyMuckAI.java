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

import ai.AggressiveNpcAI;

/**
 * @author xTz
 */
@AIName("sandy_muck")
public class SandyMuckAI extends AggressiveNpcAI {

	private final Set<Future<?>> tasks = ConcurrentHashMap.newKeySet();

	public SandyMuckAI(Npc owner) {
		super(owner);
	}

	@Override
	public boolean canThink() {
		return false;
	}

	@Override
	protected void handleSpawned() {
		super.handleSpawned();
		useSkill(500);
		useSkill(5000);
		useSkill(10000);
		useSkill(15000);
		useSkill(20000);
		useSkill(25000);
		useSkill(30000);
	}

	private void useSkill(int delayMs) {
		tasks.add(ThreadPoolManager.getInstance().schedule(() -> {
			if (isDead())
				return;
			if (delayMs != 30000) {
				Skill skill = SkillEngine.getInstance().getSkill(getOwner(), 19900, 50, getOwner());
				if (skill != null)
					skill.useNoAnimationSkill();
			} else {
				AIActions.deleteOwner(this);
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

	@Override
	public boolean ask(AIQuestion question) {
		return switch (question) {
			case ALLOW_DECAY, ALLOW_RESPAWN, REWARD_LOOT, REWARD_AP_XP_DP_LOOT -> false;
			default -> super.ask(question);
		};
	}

}
