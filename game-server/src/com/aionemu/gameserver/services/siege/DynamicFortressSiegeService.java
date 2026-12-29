package com.aionemu.gameserver.services.siege;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.aionemu.gameserver.configs.main.SiegeConfig;
import com.aionemu.gameserver.model.Race;
import com.aionemu.gameserver.model.base.BaseLocation;
import com.aionemu.gameserver.model.base.BaseOccupier;
import com.aionemu.gameserver.model.siege.ArtifactLocation;
import com.aionemu.gameserver.model.siege.FortressLocation;
import com.aionemu.gameserver.model.siege.SiegeRace;
import com.aionemu.gameserver.network.aion.serverpackets.SM_ABYSS_ARTIFACT_INFO3;
import com.aionemu.gameserver.network.aion.serverpackets.SM_FORTRESS_INFO;
import com.aionemu.gameserver.network.aion.serverpackets.SM_FORTRESS_STATUS;
import com.aionemu.gameserver.network.aion.serverpackets.SM_SIEGE_LOCATION_INFO;
import com.aionemu.gameserver.services.BaseService;
import com.aionemu.gameserver.services.SiegeService;
import com.aionemu.gameserver.utils.PacketSendUtility;
import com.aionemu.gameserver.utils.ThreadPoolManager;
import com.aionemu.gameserver.world.World;

/**
 * Optional GW2-style dynamic fortress unlocking (off by default via gameserver.siege.dynamic.enable).
 * Tracks linked artifacts and Kaldor siege bases per fortress (1011..7011; Panesterra stays on PanesterraService).
 */
public final class DynamicFortressSiegeService {

	private static final Logger log = LoggerFactory.getLogger(DynamicFortressSiegeService.class);
	private static final DynamicFortressSiegeService INSTANCE = new DynamicFortressSiegeService();
	private static final long TICK_MS = 60_000L;

	private record LinkedCamps(int[] artifacts, int[] bases) {}

	private static final class HoldState {
		volatile Race challenger;
		volatile long startedAt;
		volatile boolean halfwayAnnounced;
		volatile long cooldownUntil;
	}

	private static final Map<Integer, LinkedCamps> LINKS = Map.ofEntries(
		Map.entry(1011, new LinkedCamps(new int[] { 1012, 1013, 1014, 1015, 1016, 1017, 1018, 1019, 1020 }, new int[0])),
		Map.entry(1132, new LinkedCamps(new int[] { 1133, 1134, 1135 }, new int[0])),
		Map.entry(1141, new LinkedCamps(new int[] { 1142, 1143, 1144, 1145, 1146 }, new int[0])),
		Map.entry(1211, new LinkedCamps(new int[] { 1212, 1213, 1214, 1215 }, new int[0])),
		Map.entry(1221, new LinkedCamps(new int[] { 1222, 1223, 1224 }, new int[0])),
		Map.entry(1231, new LinkedCamps(new int[] { 1232, 1233 }, new int[0])),
		Map.entry(1241, new LinkedCamps(new int[] { 1242, 1243 }, new int[0])),
		Map.entry(1251, new LinkedCamps(new int[] { 1252, 1253, 1254 }, new int[0])),
		Map.entry(2011, new LinkedCamps(new int[] { 2012, 2013, 2014 }, new int[0])),
		Map.entry(2021, new LinkedCamps(new int[] { 2022, 2023, 2024 }, new int[0])),
		Map.entry(3011, new LinkedCamps(new int[] { 3012, 3013, 3014 }, new int[0])),
		Map.entry(3021, new LinkedCamps(new int[] { 3022, 3023, 3024 }, new int[0])),
		Map.entry(7011, new LinkedCamps(new int[] { 7012, 7013, 7014 }, new int[] { 6092, 6093, 6094 }))
	);

	private final Map<Integer, HoldState> states = new ConcurrentHashMap<>();
	private final AtomicBoolean started = new AtomicBoolean();

	public static DynamicFortressSiegeService getInstance() {
		return INSTANCE;
	}

	public void start() {
		if (!started.compareAndSet(false, true))
			return;
		ThreadPoolManager.getInstance().scheduleAtFixedRate(this::tick, TICK_MS, TICK_MS);
	}

	public void onArtifactCaptured(int artifactId) {
		if (!enabled())
			return;
		for (var entry : LINKS.entrySet()) {
			if (contains(entry.getValue().artifacts(), artifactId)) {
				evaluate(entry.getKey(), entry.getValue(), System.currentTimeMillis());
				return;
			}
		}
	}

	public void onBaseCaptured(int baseId) {
		if (!enabled())
			return;
		for (var entry : LINKS.entrySet()) {
			if (contains(entry.getValue().bases(), baseId)) {
				evaluate(entry.getKey(), entry.getValue(), System.currentTimeMillis());
				return;
			}
		}
	}

	public boolean isActiveHoldArtifact(int artifactId) {
		if (!enabled())
			return false;
		for (var entry : LINKS.entrySet()) {
			if (contains(entry.getValue().artifacts(), artifactId)) {
				HoldState st = states.get(entry.getKey());
				return st != null && st.challenger != null;
			}
		}
		return false;
	}

	public boolean isActiveHoldBase(int baseId) {
		if (!enabled())
			return false;
		for (var entry : LINKS.entrySet()) {
			if (contains(entry.getValue().bases(), baseId)) {
				HoldState st = states.get(entry.getKey());
				return st != null && st.challenger != null;
			}
		}
		return false;
	}

	public List<Integer> activeHoldArtifactIds() {
		if (!enabled())
			return List.of();
		List<Integer> ids = new ArrayList<>();
		for (var entry : LINKS.entrySet()) {
			HoldState st = states.get(entry.getKey());
			if (st == null || st.challenger == null)
				continue;
			for (int artId : entry.getValue().artifacts())
				ids.add(artId);
		}
		return ids;
	}

	private void tick() {
		if (!enabled())
			return;
		long now = System.currentTimeMillis();
		for (var entry : LINKS.entrySet())
			evaluate(entry.getKey(), entry.getValue(), now);
	}

	private void evaluate(int fortressId, LinkedCamps links, long now) {
		SiegeService siegeService = SiegeService.getInstance();
		FortressLocation fortress = siegeService.getFortress(fortressId);
		if (fortress == null)
			return;
		HoldState state = states.computeIfAbsent(fortressId, k -> new HoldState());
		if (siegeService.isSiegeInProgress(fortressId) || now < state.cooldownUntil) {
			clearHold(state);
			return;
		}
		int total = links.artifacts().length + links.bases().length;
		if (total <= 0)
			return;
		int ratio = Math.clamp(SiegeConfig.SIEGE_DYNAMIC_MIN_CAMP_RATIO_PERCENT, 1, 100);
		int needed = Math.max(1, (int) Math.ceil(total * ratio / 100.0));
		int elyos = 0, asmo = 0;
		for (int artId : links.artifacts()) {
			ArtifactLocation art = siegeService.getArtifacts().get(artId);
			if (art == null)
				continue;
			if (art.getRace() == SiegeRace.ELYOS)
				elyos++;
			else if (art.getRace() == SiegeRace.ASMODIANS)
				asmo++;
		}
		for (int baseId : links.bases()) {
			BaseLocation base = BaseService.getInstance().getBaseLocation(baseId);
			if (base == null || !BaseService.getInstance().isActive(baseId))
				continue;
			if (base.getOccupier() == BaseOccupier.ELYOS)
				elyos++;
			else if (base.getOccupier() == BaseOccupier.ASMODIANS)
				asmo++;
		}
		Race challenger = null;
		if (fortress.getRace() != SiegeRace.ELYOS && elyos >= needed && elyos > asmo)
			challenger = Race.ELYOS;
		else if (fortress.getRace() != SiegeRace.ASMODIANS && asmo >= needed && asmo > elyos)
			challenger = Race.ASMODIANS;

		if (challenger == null) {
			clearHold(state);
			return;
		}
		int holdMinutes = Math.max(1, SiegeConfig.SIEGE_DYNAMIC_HOLD_MINUTES);
		long holdMs = holdMinutes * 60_000L;
		if (state.challenger != challenger) {
			state.challenger = challenger;
			state.startedAt = now;
			state.halfwayAnnounced = false;
			announce(fortress, "[Dynamic Siege] " + challenger + " control the linked camps for fortress #" + fortressId
				+ "! Hold for " + holdMinutes + " min to unlock the siege.", false);
			return;
		}
		long elapsed = now - state.startedAt;
		if (!state.halfwayAnnounced && elapsed >= holdMs / 2) {
			state.halfwayAnnounced = true;
			announce(fortress, "[Dynamic Siege] " + challenger + " have held fortress #" + fortressId
				+ " camps halfway (" + Math.max(1, holdMinutes / 2) + " min remaining)!", false);
		}
		if (elapsed >= holdMs) {
			long cooldownMs = Math.max(1, SiegeConfig.SIEGE_DYNAMIC_COOLDOWN_MINUTES) * 60_000L;
			state.cooldownUntil = now + cooldownMs;
			clearHold(state);
			announce(fortress, "[Dynamic Siege] Fortress #" + fortressId + " is now vulnerable! Siege preparations starting.", true);
			log.info("Dynamic fortress siege unlocked for {} by {} (hold={}m, cooldown={}m).", fortressId, challenger, holdMinutes, SiegeConfig.SIEGE_DYNAMIC_COOLDOWN_MINUTES);
			siegeService.checkSiegeStart(fortressId);
		}
	}

	private static void clearHold(HoldState state) {
		state.challenger = null;
		state.startedAt = 0;
		state.halfwayAnnounced = false;
	}

	private static void announce(FortressLocation fortress, String message, boolean unlocked) {
		var artPacket = new SM_ABYSS_ARTIFACT_INFO3(SiegeService.getInstance().getStandaloneArtifacts());
		int fortId = fortress.getLocationId();
		var statusPacket = unlocked ? new SM_FORTRESS_STATUS() : null;
		var infoOff = unlocked ? new SM_FORTRESS_INFO(fortId, false) : null;
		var infoOn = unlocked ? new SM_FORTRESS_INFO(fortId, true) : null;
		var locPacket = unlocked ? new SM_SIEGE_LOCATION_INFO(fortress) : null;
		World.getInstance().forEachPlayer(player -> {
			if (unlocked) {
				PacketSendUtility.sendPacket(player, infoOff);
				PacketSendUtility.sendPacket(player, statusPacket);
				PacketSendUtility.sendPacket(player, infoOn);
				PacketSendUtility.sendPacket(player, locPacket);
			}
			PacketSendUtility.sendPacket(player, artPacket);
			PacketSendUtility.sendMessage(player, message);
		});
	}

	private static boolean enabled() {
		return SiegeConfig.SIEGE_ENABLED && SiegeConfig.SIEGE_DYNAMIC_ENABLE;
	}

	private static boolean contains(int[] ids, int target) {
		for (int id : ids) {
			if (id == target)
				return true;
		}
		return false;
	}

	private DynamicFortressSiegeService() {}
}
