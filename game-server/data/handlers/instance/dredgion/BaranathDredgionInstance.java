package instance.dredgion;

import com.aionemu.commons.utils.Rnd;
import com.aionemu.gameserver.instance.handlers.InstanceID;
import com.aionemu.gameserver.model.Race;
import com.aionemu.gameserver.model.gameobjects.Npc;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.instance.InstanceProgressionType;
import com.aionemu.gameserver.network.aion.serverpackets.SM_SYSTEM_MESSAGE;
import com.aionemu.gameserver.world.WorldMapInstance;

/**
 * @author xTz
 */
@InstanceID(300110000)
public class BaranathDredgionInstance extends DredgionInstance {

	public BaranathDredgionInstance(WorldMapInstance instance) {
		super(instance);
	}

	@Override
	public void onEnterInstance(Player player) {
		if (isInstanceStarted.compareAndSet(false, true)) {
			if (Rnd.chance() < 51) {
				if (Rnd.nextBoolean())
					spawn(215093, 416.3429f, 282.32785f, 409.7311f, (byte) 80);
				else
					spawn(215093, 552.07446f, 289.058f, 409.7311f, (byte) 80);
			}
			startInstanceTask();
		}
		super.onEnterInstance(player);
	}

	private void onDieSurkana(Npc npc, Player mostPlayerDamage, int points) {
		Race race = mostPlayerDamage.getRace();
		captureRoom(race, npc.getNpcId() + 14 - 700498);
		sendMsg(SM_SYSTEM_MESSAGE.STR_MSG_INSTANCE_ROOM_DESTROYED(race.getL10n(), npc.getObjectTemplate().getL10n()));
		if (shouldSpawnCaptain(npc.getNpcId() == 700498)) {
			spawn(214823, 485.423f, 808.826f, 416.868f, (byte) 30);
			sendMsgByRace(1400405, Race.PC_ALL, 0);
		}
		getPlayerReward(mostPlayerDamage).incrementCapturedZones();
		updateScore(mostPlayerDamage, npc, points, false);
		npc.getController().delete();
	}

	@Override
	public void onDie(Npc npc) {
		if (instanceScore.getInstanceProgressionType() != InstanceProgressionType.START_PROGRESS) {
			return;
		}
		Player mostPlayerDamage = npc.getAggroList().getMostPlayerDamage();
		switch (npc.getNpcId()) {
			case 700504:
				sendMsgByRace(npc.getX() < 485f ? 1400230 : 1400231, Race.PC_ALL, 0);
				npc.getController().delete();
				return;
			case 700508: {
				boolean portLane = npc.getX() < 485f;
				Race ownerRace = mostPlayerDamage != null ? mostPlayerDamage.getRace() : (portLane ? getStarboardRace() : getPortRace());
				if (portLane) {
					spawnDefenseShield(700502, 448.39f, 493.64f, 395.04f, (byte) 108, 12, ownerRace);
					sendMsgByRace(1400226, Race.PC_ALL, 0);
				} else {
					spawnDefenseShield(700502, 520.88f, 493.40f, 395.34f, (byte) 28, 16, ownerRace);
					sendMsgByRace(1400227, Race.PC_ALL, 0);
				}
				npc.getController().delete();
				return;
			}
			case 700502:
				clearDefenseShield(npc);
				npc.getController().delete();
				return;
			case 700506:
				// 730214 is already statically spawned at static_id 64/65 in 300110000_Dredgion.xml; avoid duplicate spawn.
				sendMsgByRace(npc.getX() < 485f ? 1400228 : 1400229, Race.PC_ALL, 0);
				npc.getController().delete();
				return;
		}
		if (mostPlayerDamage == null) {
			// A dead captain ends the match even if the damage owner has left.
			if (npc.getNpcId() == 214823 && !instanceScore.isRewarded())
				stopInstance(instanceScore.getRaceWithHighestPoints());
			return;
		}
		Race race = mostPlayerDamage.getRace();
		switch (npc.getNpcId()) {
			case 700485:
			case 700486:
			case 700495:
			case 700496:
				onDieSurkana(npc, mostPlayerDamage, 500);
				return;
			case 700497:
			case 700498:
				onDieSurkana(npc, mostPlayerDamage, 700);
				return;
			case 700493:
			case 700492:
				onDieSurkana(npc, mostPlayerDamage, 800);
				return;
			case 700487:
			case 700494:
				onDieSurkana(npc, mostPlayerDamage, 900);
				return;
			case 700490:
			case 700491:
				onDieSurkana(npc, mostPlayerDamage, 600);
				return;
			case 700488:
			case 700489:
				onDieSurkana(npc, mostPlayerDamage, 1080);
				return;
			case 214823:
				if (!instanceScore.isRewarded()) {
					updateScore(mostPlayerDamage, npc, 1000, false);
					stopInstance(race);
				}
				return;
		}
		super.onDie(npc);
	}

	@Override
	public void onInstanceCreate() {
		initializeInstance(3000, 1500, 2250);
	}

	@Override
	protected void openFirstDoors() {
		instance.setDoorState(17, true);
		instance.setDoorState(18, true);
	}

}
