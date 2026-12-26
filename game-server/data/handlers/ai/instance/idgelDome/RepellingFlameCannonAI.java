package ai.instance.idgelDome;

import java.util.concurrent.Future;

import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.ai.NpcAI;
import com.aionemu.gameserver.model.Race;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.Summon;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.skillengine.SkillEngine;
import com.aionemu.gameserver.skillengine.model.Effect;
import com.aionemu.gameserver.utils.ThreadPoolManager;

/**
 * @author Ritsu, Estrayl
 */
@AIName("repelling_flame_cannon")
public class RepellingFlameCannonAI extends NpcAI {

	private static final int EVENT_SET_TRAPPED_RACE = 1;
	private static final int FLAME_DEATH_SKILL_ID = 21648;
	private static final double EFFECTIVE_RANGE = 10.0;
	private static final double EFFECTIVE_ALTITUDE = 30.0;

	private volatile Race trappedRace;
	private Future<?> skillTask;

	public RepellingFlameCannonAI(Npc owner) {
		super(owner);
	}

	@Override
	public float modifyDamage(Creature attacker, float damage, Effect effect) {
		return 0;
	}

	@Override
	protected void handleCustomEvent(int eventId, Object... args) {
		if (eventId == EVENT_SET_TRAPPED_RACE && args.length > 0 && args[0] instanceof Race race
			&& (race == Race.ELYOS || race == Race.ASMODIANS)) {
			trappedRace = race;
		}
	}

	@Override
	protected void handleSpawned() {
		super.handleSpawned();
		cancelSkillTask();
		skillTask = ThreadPoolManager.getInstance().scheduleAtFixedRate(this::pulseFlameWall, 1000, 1000);
	}

	private void pulseFlameWall() {
		Race targetRace = trappedRace;
		Npc owner = getOwner();
		if (targetRace == null || !owner.isSpawned() || owner.isDead() || owner.getPosition() == null
			|| owner.getPosition().getWorldMapInstance() == null) {
			return;
		}
		for (Player player : owner.getPosition().getWorldMapInstance().getPlayersInside()) {
			if (player == null || player.getRace() != targetRace)
				continue;
			applyIfInWall(owner, player);
			Summon summon = player.getSummon();
			if (summon != null)
				applyIfInWall(owner, summon);
		}
	}

	private static void applyIfInWall(Npc owner, Creature target) {
		if (!target.isSpawned() || target.isDead() || target.isInvulnerable())
			return;
		if (Math.hypot(target.getX() - owner.getX(), target.getY() - owner.getY()) <= EFFECTIVE_RANGE
			&& Math.abs(target.getZ() - owner.getZ()) <= EFFECTIVE_ALTITUDE) {
			SkillEngine.getInstance().applyEffectDirectly(FLAME_DEATH_SKILL_ID, owner, target);
		}
	}

	private void cancelSkillTask() {
		Future<?> task = skillTask;
		skillTask = null;
		if (task != null)
			task.cancel(true);
	}

	@Override
	protected void handleDespawned() {
		cancelSkillTask();
		super.handleDespawned();
	}
}
