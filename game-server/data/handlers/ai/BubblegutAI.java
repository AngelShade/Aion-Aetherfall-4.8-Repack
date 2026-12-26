package ai;

import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.skillengine.SkillEngine;

/**
 * @author Luzien
 */
@AIName("bubblegut")
public class BubblegutAI extends AggressiveNpcAI {

	private static final int STICKY_PROTECTION_FLUID = 16447;

	public BubblegutAI(Npc owner) {
		super(owner);
	}

	@Override
	protected void handleSpawned() {
		super.handleSpawned();
		applyProtectionFluid();
	}

	@Override
	protected void handleBackHome() {
		super.handleBackHome();
		applyProtectionFluid();
	}

	private void applyProtectionFluid() {
		if (!getOwner().getEffectController().hasAbnormalEffect(STICKY_PROTECTION_FLUID))
			SkillEngine.getInstance().applyEffectDirectly(STICKY_PROTECTION_FLUID, getOwner(), getOwner());
	}

}
