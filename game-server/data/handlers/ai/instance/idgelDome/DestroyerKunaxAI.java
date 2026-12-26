package ai.instance.idgelDome;

import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.ai.AttackIntention;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.skillengine.SkillEngine;
import com.aionemu.gameserver.utils.PositionUtil;

import ai.AggressiveNpcAI;

/**
 * @author Estrayl
 */
@AIName("destroyer_kunax")
public class DestroyerKunaxAI extends AggressiveNpcAI {

	public DestroyerKunaxAI(Npc owner) {
		super(owner);
	}

	@Override
	public AttackIntention chooseAttackIntention() {
		// Let npc_skills XML (21551..21558, 21744) run first; only use ranged filler 21550 when no XML skill is ready.
		AttackIntention intention = super.chooseAttackIntention();
		if (intention != AttackIntention.SIMPLE_ATTACK)
			return intention;
		if (!getOwner().isCasting() && getTarget() instanceof Creature target && !target.isDead()) {
			double dist = PositionUtil.getDistance(getOwner(), target) - getObjectTemplate().getBoundRadius().getMaxOfFrontAndSide()
				- target.getObjectTemplate().getBoundRadius().getMaxOfFrontAndSide();
			if (dist > 3 && dist <= 26) {
				var skill = SkillEngine.getInstance().getSkill(getOwner(), 21550, 56, target);
				if (skill != null)
					skill.useSkill();
			}
		}
		return AttackIntention.SIMPLE_ATTACK;
	}
}
