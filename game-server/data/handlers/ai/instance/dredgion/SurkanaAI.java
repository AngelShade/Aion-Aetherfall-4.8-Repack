package ai.instance.dredgion;

import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.ai.event.AIEventType;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.templates.npc.NpcTemplate;
import com.aionemu.gameserver.model.templates.npc.NpcTemplateType;

import ai.OneDmgNoActionAI;

/**
 * recieve only 1 dmg with each attack(handled by super) Aggro the whole room on attack
 * 
 * @author Luzien
 */
@AIName("surkana")
public class SurkanaAI extends OneDmgNoActionAI {

	public SurkanaAI(Npc owner) {
		super(owner);
	}

	@Override
	protected void handleAttack(Creature creature) {
		super.handleAttack(creature);
		// roomaggro
		checkForSupport(creature);
	}

	private void checkForSupport(Creature creature) {
		Npc owner = getOwner();
		if (creature == null || owner == null)
			return;
		getKnownList().forEachNpc(npc -> {
			if (npc == owner || npc.isDead() || !isInRange(npc, 25))
				return;
			if (isCombatDefender(npc, creature))
				npc.getAi().onCreatureEvent(AIEventType.CREATURE_AGGRO, creature);
		});
	}

	private boolean isCombatDefender(Npc npc, Creature attacker) {
		NpcTemplate template = npc.getObjectTemplate();
		if (template == null)
			return false;
		NpcTemplateType npcType = template.getNpcTemplateType();
		if (npcType != NpcTemplateType.ABYSS_GUARD && npcType != NpcTemplateType.MONSTER)
			return false;
		if (npc.getAi() instanceof OneDmgNoActionAI)
			return false;
		return npc.isEnemy(attacker);
	}
}
