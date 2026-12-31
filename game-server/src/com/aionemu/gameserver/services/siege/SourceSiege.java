package com.aionemu.gameserver.services.siege;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.aionemu.gameserver.configs.main.LoggingConfig;
import com.aionemu.gameserver.dao.SiegeDAO;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.siege.SiegeModType;
import com.aionemu.gameserver.model.siege.SiegeRace;
import com.aionemu.gameserver.model.siege.SourceLocation;
import com.aionemu.gameserver.services.SiegeService;
import com.aionemu.gameserver.services.mail.SiegeResult;

/**
 * Tiamaranta elemental source siege lifecycle (re-enabled alongside 600030000 / 600040000).
 *
 * @author Source
 */
public class SourceSiege extends Siege<SourceLocation> {

	private static final Logger log = LoggerFactory.getLogger("SIEGE_LOG");

	public SourceSiege(SourceLocation siegeLocation) {
		super(siegeLocation);
	}

	@Override
	protected void onSiegeStart() {
		if (LoggingConfig.LOG_SIEGE)
			log.info("{}: Siege started. Race: {}, legion ID: {}", this, getSiegeLocation().getRace(), getSiegeLocation().getLegionId());
		getSiegeLocation().setVulnerable(true);
		broadcastState(getSiegeLocation());
		despawnNpcs(getSiegeLocationId());
		spawnNpcs(getSiegeLocationId(), getSiegeLocation().getRace(), SiegeModType.SIEGE);
		initSiegeBoss();
	}

	@Override
	protected void onSiegeFinish() {
		if (LoggingConfig.LOG_SIEGE) {
			SiegeRaceCounter winner = getWinnerRaceCounter();
			log.info("{}: Siege finished. Old race: {}, bossKilled: {}, winner: {}", this, getSiegeLocation().getRace(), isBossKilled(),
				winner != null ? winner.getSiegeRace() : "none");
		}
		despawnNpcs(getSiegeLocationId());
		getSiegeLocation().setVulnerable(false);
		getSiegeLocation().setUnderShield(false);
		if (isBossKilled()) {
			onCapture();
			broadcastUpdate(getSiegeLocation());
		} else {
			broadcastState(getSiegeLocation());
		}
		spawnNpcs(getSiegeLocationId(), getSiegeLocation().getRace(), SiegeModType.PEACE);
		if (getSiegeLocation().getRace() != SiegeRace.BALAUR) {
			SiegeRaceCounter winner = getSiegeCounter().getRaceCounter(getSiegeLocation().getRace());
			if (winner != null)
				sendRewardsToParticipants(winner, SiegeResult.OCCUPY);
		}
		SiegeDAO.updateSiegeLocation(getSiegeLocation());
		SiegeService.getInstance().updateTiamarantaRiftsStatus(false, false);
	}

	@Override
	public boolean isEndless() {
		return false;
	}

	@Override
	public void onAbyssPointsAdded(Player player, int abyssPoints) {
		if (getSiegeLocation().isVulnerable() && getSiegeLocation().isInsideLocation(player))
			getSiegeCounter().addAbyssPoints(player, abyssPoints);
	}

	private void onCapture() {
		SiegeRaceCounter winner = getWinnerRaceCounter();
		getSiegeLocation().setRace(winner.getSiegeRace());
		if (winner.getSiegeRace() == SiegeRace.BALAUR) {
			getSiegeLocation().setLegionId(0);
		} else {
			Integer topLegionId = winner.getWinnerLegionId();
			getSiegeLocation().setLegionId(topLegionId != null ? topLegionId : 0);
		}
	}
}
