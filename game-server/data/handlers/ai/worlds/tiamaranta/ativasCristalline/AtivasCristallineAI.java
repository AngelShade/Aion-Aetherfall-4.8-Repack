package ai.worlds.tiamaranta.ativasCristalline;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import com.aionemu.commons.utils.Rnd;
import com.aionemu.gameserver.ai.AIName;
import com.aionemu.gameserver.model.gameobjects.Creature;
import com.aionemu.gameserver.model.gameobjects.Npc;

import ai.AggressiveNpcAI;

/**
 * @author Ritsu
 */
@AIName("ativascristalline")
public class AtivasCristallineAI extends AggressiveNpcAI {

	private final List<Integer> percents = new ArrayList<>();

	public AtivasCristallineAI(Npc owner) {
		super(owner);
	}

	@Override
	protected void handleSpawned() {
		super.handleSpawned();
		addPercent();
	}

	@Override
	protected void handleAttack(Creature creature) {
		super.handleAttack(creature);
		checkPercentage(getLifeStats().getHpPercentage());
	}

	@Override
	protected void handleBackHome() {
		addPercent();
		super.handleBackHome();
	}

	private synchronized void checkPercentage(int hpPercentage) {
		for (Integer percent : percents) {
			if (hpPercentage <= percent) {
				switch (percent) {
					case 90, 30 -> spawnKomad(282709); // Topaz Komad
					case 60, 10 -> spawnKomad(282708); // Garnet Komad
				}
				percents.remove(percent);
				break;
			}
		}
	}

	private void addPercent() {
		percents.clear();
		Collections.addAll(percents, 90, 60, 30, 10);
	}

	private void spawnKomad(int npcId) {
		if (getPosition().isSpawned() && !isDead()) {
			rndSpawnInRange(npcId, Rnd.get(3, 5));
		}
	}
}
