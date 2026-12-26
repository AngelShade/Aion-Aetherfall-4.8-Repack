package com.aionemu.gameserver.services.playerbot;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.util.List;

import com.aionemu.commons.database.DatabaseFactory;
import com.aionemu.gameserver.dao.*;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.gameobjects.Persistable.PersistentState;

/** Private character progress only. Shared account/legion storage and passports are never saved by bots. */
final class PlayerBotPersistence {
	/** Failed unpublished factory attempts must not leak newly allocated item IDs.
	 * Query after the save connection closed: an uncertain commit may have persisted
	 * an item even when the caller saw an exception. Never release those IDs. */
	static void discardUnpublishedFactory(Player bot) throws SQLException {
		if (!PlayerBotPopulationManager.global(bot) && !PlayerBotRecruitment.active() || bot.isSpawned()
			|| com.aionemu.gameserver.world.World.getInstance().isInWorld(bot.getObjectId())
			|| !PlayerBotLease.isReserved(bot.getObjectId()))
			throw new SQLException("Factory discard requires exclusive unpublished global custody");
		var candidates = new java.util.LinkedHashMap<Integer, com.aionemu.gameserver.model.gameobjects.Item>();
		for (var item : bot.getAllItems()) candidates.put(item.getObjectId(), item);
		for (var type : com.aionemu.gameserver.model.items.storage.StorageType.values()) {
			if (type == com.aionemu.gameserver.model.items.storage.StorageType.ACCOUNT_WAREHOUSE
				|| type == com.aionemu.gameserver.model.items.storage.StorageType.LEGION_WAREHOUSE
				|| type == com.aionemu.gameserver.model.items.storage.StorageType.MARKET_WAREHOUSE) continue;
			var storage = bot.getStorage(type.getId());
			if (storage != null && storage.getDeletedItems() != null)
				for (var item : storage.getDeletedItems()) candidates.put(item.getObjectId(), item);
		}
		var unused = new java.util.ArrayList<com.aionemu.gameserver.model.gameobjects.Item>();
		try (var connection = DatabaseFactory.getConnection()) {
			connection.setReadOnly(true);
			try (var statement = connection.prepareStatement("SELECT item_unique_id FROM inventory WHERE item_unique_id=?")) {
				for (var item : candidates.values()) {
					if (item.getPersistentState() != PersistentState.NEW && item.getPersistentState() != PersistentState.DELETED) continue;
					statement.setInt(1, item.getObjectId());
					try (var row = statement.executeQuery()) { if (!row.next()) unused.add(item); }
				}
			}
		}
		com.aionemu.gameserver.utils.idfactory.IDFactory.getInstance().releaseObjectIds(unused);
	}

	record Home(int map, float x, float y, float z, byte heading, int worldOwner) {
		static Home of(Player player) {
			var p = player.getCommonData();
			return new Home(p.getMapId(), p.getX(), p.getY(), p.getZ(), p.getHeading(), p.getWorldOwnerId());
		}
	}

	private record SavedFingerprint(
		com.aionemu.gameserver.model.PlayerClass playerClass,
		long progressHash,
		long lifeHash,
		long skillsHash,
		long questsHash,
		long skillCooldownsHash, boolean hadSkillCooldowns,
		long itemCooldownsHash, boolean hadItemCooldowns,
		long effectsHash, boolean hadEffects,
		long factionsHash) {}

	private static final java.util.concurrent.ConcurrentHashMap<Integer, SavedFingerprint> LAST_SAVED = new java.util.concurrent.ConcurrentHashMap<>();
	private static final java.util.concurrent.ConcurrentHashMap<Integer, Object> SAVE_LOCKS = new java.util.concurrent.ConcurrentHashMap<>();
	private static final ThreadLocal<Boolean> PERIODIC_SAVE = ThreadLocal.withInitial(() -> Boolean.FALSE);
	private static final ThreadLocal<SavedFingerprint> PENDING_FINGERPRINT = new ThreadLocal<>();

	private static Object saveLock(int playerId) {
		return SAVE_LOCKS.computeIfAbsent(playerId, _ -> new Object());
	}

	static void forgetSaved(int playerId) {
		LAST_SAVED.remove(playerId);
		SAVE_LOCKS.remove(playerId);
	}

	private record SkillRow(int skillId, int skillLevel) {}
	private record QuestRow(int questId, String status, int questVars, int flags, int completeCount,
		java.sql.Timestamp nextRepeatTime, Integer rewardGroup, java.sql.Timestamp lastCompleteTime) {}
	private record SkillCooldownRow(int cooldownId, long reuseDelay) {}
	private record ItemCooldownRow(int delayId, int useDelay, long reuseTime) {}
	private record EffectRow(int skillId, int skillLevel, int remainingTime, long endTime, String forceType, int criticals) {}
	private record FactionRow(int id, boolean active, int time, String state, int questId) {}
	private record RankRow(int dailyAp, int weeklyAp, int ap, int rankId, int dailyKill, int weeklyKill, int allKill,
		int maxRank, int lastKill, int lastAp, long lastUpdate, int dailyGp, int weeklyGp, int currentGp, int lastGp) {}

	/** Immutable periodic save DTO captured under session lock and committed off-monitor under saveLock. */
	static final class PeriodicSnapshot {
		final Player bot;
		final int playerId, accountId;
		final Home home;
		final SavedFingerprint baseFingerprint;
		final SavedFingerprint fingerprint;
		final com.aionemu.gameserver.model.PlayerClass playerClass;
		final long exp, expRecoverable, reposeEnergy, pvpExp;
		final int dp, deathCount, questExpands, whBonusExpands;
		final java.sql.Timestamp lastOnline;
		final int hp, mp, fp;
		final List<SkillRow> skills;
		final List<Integer> deletedQuestIds;
		final List<QuestRow> quests;
		final List<SkillCooldownRow> skillCooldowns;
		final List<ItemCooldownRow> itemCooldowns;
		final List<EffectRow> effects;
		final boolean hasFactions;
		final List<FactionRow> factions;
		final RankRow rank;
		final com.aionemu.gameserver.services.AetherfallBoonService.BotChronicleCheckpoint chronicle;
		final PlayerBotCollectionRenown.Checkpoint collection;
		final com.aionemu.gameserver.services.SeasonPassService.CompanionProgress passProgress;
		final List<PlayerBotMetadata.Pending> metadata;
		final PlayerBotHelpObjectives.Pending help;
		final PlayerBotFactoryRecipes recipeFactory;
		final java.util.Map<Integer, Integer> recipes;
		final boolean hasInventoryOrStones;

		PeriodicSnapshot(Player bot, Home home, SavedFingerprint baseFingerprint, SavedFingerprint fingerprint,
			com.aionemu.gameserver.model.PlayerClass playerClass,
			long exp, long expRecoverable, int dp, int deathCount, long reposeEnergy,
			java.sql.Timestamp lastOnline, int questExpands, int whBonusExpands, long pvpExp,
			int hp, int mp, int fp,
			List<SkillRow> skills, List<Integer> deletedQuestIds, List<QuestRow> quests,
			List<SkillCooldownRow> skillCooldowns, List<ItemCooldownRow> itemCooldowns,
			List<EffectRow> effects, boolean hasFactions, List<FactionRow> factions, RankRow rank,
			com.aionemu.gameserver.services.AetherfallBoonService.BotChronicleCheckpoint chronicle,
			PlayerBotCollectionRenown.Checkpoint collection,
			com.aionemu.gameserver.services.SeasonPassService.CompanionProgress passProgress,
			List<PlayerBotMetadata.Pending> metadata,
			PlayerBotHelpObjectives.Pending help,
			PlayerBotFactoryRecipes recipeFactory, java.util.Map<Integer, Integer> recipes,
			boolean hasInventoryOrStones) {
			this.bot = bot;
			this.playerId = bot.getObjectId();
			this.accountId = bot.getAccount().getId();
			this.home = home;
			this.baseFingerprint = baseFingerprint;
			this.fingerprint = fingerprint;
			this.playerClass = playerClass;
			this.exp = exp;
			this.expRecoverable = expRecoverable;
			this.dp = dp;
			this.deathCount = deathCount;
			this.reposeEnergy = reposeEnergy;
			this.lastOnline = lastOnline;
			this.questExpands = questExpands;
			this.whBonusExpands = whBonusExpands;
			this.pvpExp = pvpExp;
			this.hp = hp;
			this.mp = mp;
			this.fp = fp;
			this.skills = skills;
			this.deletedQuestIds = deletedQuestIds;
			this.quests = quests;
			this.skillCooldowns = skillCooldowns;
			this.itemCooldowns = itemCooldowns;
			this.effects = effects;
			this.hasFactions = hasFactions;
			this.factions = factions;
			this.rank = rank;
			this.chronicle = chronicle;
			this.collection = collection;
			this.passProgress = passProgress;
			this.metadata = metadata;
			this.help = help;
			this.recipeFactory = recipeFactory;
			this.recipes = recipes;
			this.hasInventoryOrStones = hasInventoryOrStones;
		}
	}

	private static long mix(long h, long v) {
		h ^= v + 0x9E3779B97F4A7C15L + (h << 6) + (h >>> 2);
		return h;
	}

	private static long mixStr(long h, String s) {
		return mix(h, s == null ? 0x517CC1B727220A95L : s.hashCode());
	}

	private static SavedFingerprint fingerprint(Player bot, Home home, long now) {
		var data = bot.getCommonData();
		long pHash = 17L;
		pHash = mix(pHash, data.getExp());
		pHash = mix(pHash, data.getExpRecoverable());
		pHash = mix(pHash, data.getDp());
		pHash = mix(pHash, data.getDeathCount());
		pHash = mix(pHash, data.getCurrentReposeEnergy());
		pHash = mix(pHash, Float.floatToIntBits(home.x()));
		pHash = mix(pHash, Float.floatToIntBits(home.y()));
		pHash = mix(pHash, Float.floatToIntBits(home.z()));
		pHash = mix(pHash, home.heading());
		pHash = mix(pHash, home.map());
		pHash = mix(pHash, home.worldOwner());
		pHash = mix(pHash, data.getLastOnline() == null ? -1L : data.getLastOnline().getTime());
		pHash = mix(pHash, data.getQuestExpands());
		pHash = mix(pHash, data.getWhBonusExpands());
		pHash = mix(pHash, data.getPvpExp());

		var lifeStats = bot.getLifeStats();
		long lifeHash = lifeStats == null ? 0L
			: mix(mix(mix(31L, lifeStats.getCurrentHp()), lifeStats.getCurrentMp()), lifeStats.getCurrentFp());

		long skillsHash = 1L;
		int skillCount = 0;
		var skillList = bot.getSkillList();
		if (skillList != null) {
			for (var entry : skillList.getAllSkills()) {
				if (entry.getPersistentState() == PersistentState.DELETED || entry.getPersistentState() == PersistentState.NOACTION) continue;
				skillCount++;
				skillsHash += mix(mix(entry.getSkillId(), entry.getSkillLevel()), entry.getPersistentState().ordinal());
			}
		}
		skillsHash = mix(skillsHash, skillCount);

		long questsHash = 1L;
		int questCount = 0;
		var questList = bot.getQuestStateList();
		if (questList != null) {
			var deletedQuests = questList.getDeletedQuestIds();
			if (!deletedQuests.isEmpty()) {
				questsHash = mix(questsHash, -1L);
				for (int qid : deletedQuests) questsHash += mix(qid, 0x9E3779B9L);
			}
			for (var state : questList.getAllQuestState()) {
				questCount++;
				long qh = state.getQuestId();
				qh = mix(qh, state.getPersistentState().ordinal());
				if (state.getPersistentState() != PersistentState.DELETED) {
					qh = mix(qh, state.getStatus().ordinal());
					qh = mix(qh, state.getQuestVars().getQuestVars());
					qh = mix(qh, state.getFlags());
					qh = mix(qh, state.getCompleteCount());
					qh = mix(qh, state.getNextRepeatTime() == null ? -1L : state.getNextRepeatTime().getTime());
					qh = mix(qh, state.getRewardGroup() == null ? -1L : state.getRewardGroup());
					qh = mix(qh, state.getLastCompleteTime() == null ? -1L : state.getLastCompleteTime().getTime());
				}
				questsHash += qh;
			}
		}
		questsHash = mix(questsHash, questCount);

		long scHash = 1L;
		int scCount = 0;
		var skillCooldowns = bot.getSkillCoolDowns();
		if (skillCooldowns != null) {
			for (var entry : skillCooldowns.entrySet()) {
				Long until = entry.getValue();
				if (until == null || until <= now) continue;
				scCount++;
				scHash += mix(entry.getKey(), until);
			}
		}
		scHash = mix(scHash, scCount);

		long icHash = 1L;
		int icCount = 0;
		var itemCooldowns = bot.getItemCoolDowns();
		if (itemCooldowns != null) {
			for (var entry : itemCooldowns.entrySet()) {
				var cd = entry.getValue();
				if (cd == null || cd.getReuseTime() <= now) continue;
				icCount++;
				icHash += mix(mix(entry.getKey(), cd.getUseDelay()), cd.getReuseTime());
			}
		}
		icHash = mix(icHash, icCount);

		long effHash = 1L;
		int effCount = 0;
		var effects = bot.getEffectController();
		if (effects != null) {
			for (var effect : effects.getAbnormalEffects()) {
				if (!effect.canSaveOnLogout() || effect.getRemainingTimeMillis() <= 0) continue;
				effCount++;
				int criticals = 0;
				for (var template : effect.getEffectTemplates())
					if (effect.isMagicalCritical(template.getPosition())) criticals |= 1 << (template.getPosition() - 1);
				long eh = mix(mix(effect.getSkillId(), effect.getSkillLevel()), effect.getEndTime());
				eh = mixStr(eh, effect.getForceType() == null ? null : effect.getForceType().getName());
				effHash += mix(eh, criticals);
			}
		}
		effHash = mix(effHash, effCount);

		long facHash = 1L;
		int facCount = 0;
		if (bot.getNpcFactions() != null) {
			for (var faction : bot.getNpcFactions().getNpcFactions()) {
				facCount++;
				long fh = mix(faction.getId(), faction.isActive() ? 1L : 0L);
				fh = mix(mix(mix(fh, faction.getTime()), faction.getState().ordinal()), faction.getQuestId());
				facHash += fh;
			}
		}
		facHash = mix(facHash, facCount);

		return new SavedFingerprint(bot.getPlayerClass(), pHash, lifeHash, skillsHash, questsHash,
			scHash, scCount > 0, icHash, icCount > 0, effHash, effCount > 0, facHash);
	}

	private static boolean hasPendingInventoryOrStones(Player bot) {
		for (var item : bot.getAllItems()) {
			var state = item.getPersistentState();
			if (state != PersistentState.UPDATED && state != PersistentState.NOACTION) return true;
			if (item.hasManaStones())
				for (var stone : item.getItemStones())
					if (stone.getPersistentState() != PersistentState.UPDATED && stone.getPersistentState() != PersistentState.NOACTION) return true;
			if (item.hasFusionStones())
				for (var stone : item.getFusionStones())
					if (stone.getPersistentState() != PersistentState.UPDATED && stone.getPersistentState() != PersistentState.NOACTION) return true;
			var godStone = item.getGodStone();
			if (godStone != null && godStone.getPersistentState() != PersistentState.UPDATED && godStone.getPersistentState() != PersistentState.NOACTION) return true;
			var idian = item.getIdianStone();
			if (idian != null && idian.getPersistentState() != PersistentState.UPDATED && idian.getPersistentState() != PersistentState.NOACTION) return true;
		}
		for (var type : com.aionemu.gameserver.model.items.storage.StorageType.values()) {
			if (type == com.aionemu.gameserver.model.items.storage.StorageType.ACCOUNT_WAREHOUSE
				|| type == com.aionemu.gameserver.model.items.storage.StorageType.LEGION_WAREHOUSE
				|| type == com.aionemu.gameserver.model.items.storage.StorageType.MARKET_WAREHOUSE) continue;
			var storage = bot.getStorage(type.getId());
			if (storage != null && storage.getDeletedItems() != null)
				for (var item : storage.getDeletedItems())
					if (item.getPersistentState() == PersistentState.DELETED) return true;
		}
		return false;
	}

	/** Capture immutable periodic save DTO under session lock; returns null when nothing changed since last commit. */
	static PeriodicSnapshot capturePeriodic(Player bot, Home home) throws SQLException {
		if (home == null) throw new SQLException("Missing companion home checkpoint");
		try { PlayerBotCreationMetadata.prepare(bot); } catch (java.io.IOException e) { throw new SQLException("Cannot queue native creation provenance", e); }
		long now = System.currentTimeMillis();
		var prev = LAST_SAVED.get(bot.getObjectId());
		var rankObj = bot.getAbyssRank();
		boolean rankDirty = rankObj != null && (rankObj.getPersistentState() == PersistentState.NEW || rankObj.getPersistentState() == PersistentState.UPDATE_REQUIRED);
		var recipeFactory = bot.getRecipeList() instanceof PlayerBotFactoryRecipes factory ? factory : null;
		var recipes = recipeFactory == null ? null : recipeFactory.pending();
		var metadata = PlayerBotMetadata.pending(bot.getAccount().getId(), bot.getObjectId());
		var chronicle = com.aionemu.gameserver.services.AetherfallBoonService.prepareBotChronicleCheckpoint(bot);
		var collection = PlayerBotCollectionRenown.prepare(bot);
		var passProgress = com.aionemu.gameserver.services.SeasonPassService.pendingCompanionProgress(bot);
		var help = PlayerBotHelpObjectives.pending(bot);
		boolean hasInvOrStones = hasPendingInventoryOrStones(bot);
		var current = fingerprint(bot, home, now);
		if (prev != null && !PlayerBotRecruitment.active() && !rankDirty && recipes == null
			&& metadata.isEmpty() && chronicle == null && collection == null && passProgress == null
			&& help == null && !hasInvOrStones && prev.equals(current)) {
			return null;
		}
		var data = bot.getCommonData();
		var life = bot.getLifeStats();
		List<SkillRow> skills = List.of();
		if (prev == null || prev.skillsHash() != current.skillsHash()) {
			var list = new java.util.ArrayList<SkillRow>();
			for (var entry : List.copyOf(bot.getSkillList().getAllSkills())) {
				if (entry.getPersistentState() == PersistentState.DELETED || entry.getPersistentState() == PersistentState.NOACTION) continue;
				list.add(new SkillRow(entry.getSkillId(), entry.getSkillLevel()));
			}
			skills = List.copyOf(list);
		}
		List<Integer> deletedQuestIds = List.of();
		List<QuestRow> quests = List.of();
		if (prev == null || prev.questsHash() != current.questsHash()) {
			var deleted = new java.util.ArrayList<Integer>(List.copyOf(bot.getQuestStateList().getDeletedQuestIds()));
			var active = new java.util.ArrayList<QuestRow>();
			for (var state : List.copyOf(bot.getQuestStateList().getAllQuestState())) {
				if (state.getPersistentState() == PersistentState.DELETED) {
					deleted.add(state.getQuestId());
					continue;
				}
				active.add(new QuestRow(state.getQuestId(), state.getStatus().name(), state.getQuestVars().getQuestVars(),
					state.getFlags(), state.getCompleteCount(), state.getNextRepeatTime(), state.getRewardGroup(), state.getLastCompleteTime()));
			}
			deletedQuestIds = List.copyOf(deleted);
			quests = List.copyOf(active);
		}
		List<SkillCooldownRow> skillCooldowns = List.of();
		if (current.hadSkillCooldowns() && (prev == null || prev.skillCooldownsHash() != current.skillCooldownsHash() || !prev.hadSkillCooldowns())) {
			var list = new java.util.ArrayList<SkillCooldownRow>();
			var cds = bot.getSkillCoolDowns();
			if (cds != null) {
				for (var entry : new java.util.HashMap<>(cds).entrySet()) {
					if (entry.getValue() == null || entry.getValue() <= now) continue;
					list.add(new SkillCooldownRow(entry.getKey(), entry.getValue()));
				}
			}
			skillCooldowns = List.copyOf(list);
		}
		List<ItemCooldownRow> itemCooldowns = List.of();
		if (current.hadItemCooldowns() && (prev == null || prev.itemCooldownsHash() != current.itemCooldownsHash() || !prev.hadItemCooldowns())) {
			var list = new java.util.ArrayList<ItemCooldownRow>();
			for (var entry : new java.util.HashMap<>(bot.getItemCoolDowns()).entrySet()) {
				var cd = entry.getValue();
				if (cd == null || cd.getReuseTime() <= now) continue;
				list.add(new ItemCooldownRow(entry.getKey(), cd.getUseDelay(), cd.getReuseTime()));
			}
			itemCooldowns = List.copyOf(list);
		}
		List<EffectRow> effects = List.of();
		if (current.hadEffects() && (prev == null || !prev.hadEffects() || prev.effectsHash() != current.effectsHash())) {
			var list = new java.util.ArrayList<EffectRow>();
			for (var effect : List.copyOf(bot.getEffectController().getAbnormalEffects())) {
				if (!effect.canSaveOnLogout() || effect.getRemainingTimeMillis() <= 0) continue;
				int criticals = 0;
				for (var template : effect.getEffectTemplates())
					if (effect.isMagicalCritical(template.getPosition())) criticals |= 1 << (template.getPosition() - 1);
				list.add(new EffectRow(effect.getSkillId(), effect.getSkillLevel(),
					(int) Math.min(Integer.MAX_VALUE, effect.getRemainingTimeMillis()), effect.getEndTime(),
					effect.getForceType() == null ? null : effect.getForceType().getName(), criticals));
			}
			effects = List.copyOf(list);
		}
		boolean hasFactions = bot.getNpcFactions() != null;
		List<FactionRow> factions = List.of();
		if (hasFactions && (prev == null || prev.factionsHash() != current.factionsHash())) {
			var list = new java.util.ArrayList<FactionRow>();
			for (var faction : List.copyOf(bot.getNpcFactions().getNpcFactions())) {
				list.add(new FactionRow(faction.getId(), faction.isActive(), faction.getTime(), faction.getState().name(), faction.getQuestId()));
			}
			factions = List.copyOf(list);
		}
		RankRow rankRow = !rankDirty ? null : new RankRow(
			rankObj.getDailyAP(), rankObj.getWeeklyAP(), rankObj.getAp(), rankObj.getRank().getId(),
			rankObj.getDailyKill(), rankObj.getWeeklyKill(), rankObj.getAllKill(), rankObj.getMaxRank(),
			rankObj.getLastKill(), rankObj.getLastAP(), rankObj.getLastUpdate(),
			rankObj.getDailyGP(), rankObj.getWeeklyGP(), rankObj.getCurrentGP(), rankObj.getLastGP());
		return new PeriodicSnapshot(bot, home, prev, current, bot.getPlayerClass(),
			data.getExp(), data.getExpRecoverable(), data.getDp(), data.getDeathCount(), data.getCurrentReposeEnergy(),
			data.getLastOnline(), data.getQuestExpands(), data.getWhBonusExpands(), data.getPvpExp(),
			life.getCurrentHp(), life.getCurrentMp(), life.getCurrentFp(),
			skills, deletedQuestIds, quests, skillCooldowns, itemCooldowns, effects, hasFactions, factions, rankRow,
			chronicle, collection, passProgress, metadata, help, recipeFactory, recipes, hasInvOrStones);
	}

	/** Commit a captured periodic save DTO off the session monitor under per-bot saveLock. */
	static boolean commitPeriodic(PeriodicSnapshot snapshot, java.util.function.BooleanSupplier stillCurrent) throws SQLException {
		if (snapshot == null) return false;
		synchronized (saveLock(snapshot.playerId)) {
			if (!stillCurrent.getAsBoolean() || LAST_SAVED.get(snapshot.playerId) != snapshot.baseFingerprint) return false;
			for (int attempt = 1;; attempt++) {
				try {
					if (!stillCurrent.getAsBoolean()) return false;
					commitPeriodicTx(snapshot);
					if (attempt > 1) SAVE_RETRIES_RECOVERED.incrementAndGet();
					return true;
				} catch (SQLException e) {
					if (attempt >= 2 || !lockRace(e)) {
						LAST_SAVED.remove(snapshot.playerId);
						throw e;
					}
					SAVE_RETRIES.incrementAndGet();
					try { Thread.sleep(50 + java.util.concurrent.ThreadLocalRandom.current().nextInt(150)); }
					catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); LAST_SAVED.remove(snapshot.playerId); throw e; }
				}
			}
		}
	}

	private static void commitPeriodicTx(PeriodicSnapshot snapshot) throws SQLException {
		Player bot = snapshot.bot;
		try (Connection connection = DatabaseFactory.getConnection()) {
			connection.setAutoCommit(false);
			try {
				List<com.aionemu.gameserver.model.gameobjects.Item> inventory = snapshot.hasInventoryOrStones
					? InventoryDAO.storeCompanionInventory(connection, bot) : List.of();
				List<com.aionemu.gameserver.model.items.ItemStone> stones = snapshot.hasInventoryOrStones
					? com.aionemu.gameserver.dao.ItemStoneListDAO.storeCompanionStones(connection, bot) : List.of();
				saveProgressSnapshot(connection, snapshot);
				if (snapshot.recipes != null) {
					if (!PlayerBotPopulationManager.global(bot) || bot.isSpawned()) throw new SQLException("Factory recipe checkpoint lost unpublished generated custody");
					PlayerBotFactoryRecipes.store(connection, snapshot.playerId, snapshot.recipes);
				}
				PlayerBotMetadata.store(connection, snapshot.metadata);
				PlayerBotCollectionRenown.store(connection, snapshot.collection);
				PlayerBotRecruitment.complete(connection, bot);
				com.aionemu.gameserver.services.SeasonPassService.storeCompanionProgress(connection, snapshot.passProgress);
				var helpRow = PlayerBotHelpObjectives.store(connection, snapshot.help);
				connection.commit();
				LAST_SAVED.put(snapshot.playerId, snapshot.fingerprint);
				PlayerBotHelpObjectives.committed(snapshot.help, helpRow);
				com.aionemu.gameserver.services.SeasonPassService.committedCompanionProgress(snapshot.passProgress);
				PlayerBotCollectionRenown.committed(snapshot.collection);
				com.aionemu.gameserver.services.AetherfallBoonService.commitBotChronicleCheckpoint(snapshot.chronicle);
				if (bot.getAbyssRank() != null) bot.getAbyssRank().markInsertCommitted();
				PlayerBotMetadata.committed(snapshot.metadata);
				if (snapshot.hasInventoryOrStones) {
					InventoryDAO.companionInventoryCommitted(inventory);
					com.aionemu.gameserver.dao.ItemStoneListDAO.companionStonesCommitted(stones);
				}
				if (snapshot.recipes != null) snapshot.recipeFactory.committed(snapshot.recipes);
			} catch (SQLException | RuntimeException e) {
				try { connection.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); }
				if (snapshot.hasInventoryOrStones) InventoryDAO.markCompanionInventoryDirty(bot);
				if (e instanceof RuntimeException) LAST_SAVED.remove(snapshot.playerId);
				throw e;
			}
		}
	}

	private static void saveProgressSnapshot(Connection connection, PeriodicSnapshot s) throws SQLException {
		var prev = s.baseFingerprint;
		var current = s.fingerprint;
		if (s.playerClass != null && (prev == null || prev.playerClass() != current.playerClass()))
			try (PreparedStatement statement = connection.prepareStatement("UPDATE players SET player_class=? WHERE id=?")) { statement.setString(1, s.playerClass.name()); statement.setInt(2, s.playerId); statement.executeUpdate(); }
		if (prev == null || prev.progressHash() != current.progressHash()) {
			try (PreparedStatement statement = connection.prepareStatement(
				"UPDATE players SET exp=?,recoverexp=?,dp=?,soul_sickness=?,reposte_energy=?,x=?,y=?,z=?,heading=?,world_id=?,world_owner=?,last_online=COALESCE(?,last_online),quest_expands=?,wh_bonus_expands=?,pvp_exp=? WHERE id=?")) {
				statement.setLong(1, s.exp); statement.setLong(2, s.expRecoverable);
				statement.setInt(3, s.dp); statement.setInt(4, s.deathCount);
				statement.setLong(5, s.reposeEnergy);
				statement.setFloat(6, s.home.x()); statement.setFloat(7, s.home.y()); statement.setFloat(8, s.home.z());
				statement.setByte(9, s.home.heading()); statement.setInt(10, s.home.map()); statement.setInt(11, s.home.worldOwner());
				statement.setTimestamp(12, s.lastOnline);
				statement.setInt(13, s.questExpands); statement.setInt(14, s.whBonusExpands);
				statement.setLong(15, s.pvpExp); statement.setInt(16, s.playerId);
				if (statement.executeUpdate() == 0) {
					try (PreparedStatement exists = connection.prepareStatement("SELECT id FROM players WHERE id=?")) {
						exists.setInt(1, s.playerId);
						try (var row = exists.executeQuery()) {
							if (!row.next()) throw new SQLException("Companion character disappeared during save");
						}
					}
				}
			}
		}
		if (prev == null || prev.lifeHash() != current.lifeHash()) {
			try (PreparedStatement statement = connection.prepareStatement(
				"INSERT INTO player_life_stats (player_id,hp,mp,fp) VALUES (?,?,?,?) ON DUPLICATE KEY UPDATE hp=?,mp=?,fp=?")) {
				statement.setInt(1, s.playerId);
				for (int offset : new int[] { 2, 5 }) {
					statement.setInt(offset, s.hp);
					statement.setInt(offset + 1, s.mp);
					statement.setInt(offset + 2, s.fp);
				}
				statement.executeUpdate();
			}
		}
		if (prev == null || prev.skillsHash() != current.skillsHash()) {
			deleteForPlayer(connection, "DELETE FROM player_skills WHERE player_id=?", s.bot);
			if (!s.skills.isEmpty()) {
				try (PreparedStatement statement = connection.prepareStatement(PlayerSkillListDAO.INSERT_QUERY)) {
					for (var entry : s.skills) {
						statement.setInt(1, s.playerId); statement.setInt(2, entry.skillId()); statement.setInt(3, entry.skillLevel());
						statement.addBatch();
					}
					statement.executeBatch();
				}
			}
		}
		if (prev == null || prev.questsHash() != current.questsHash()) {
			if (!s.deletedQuestIds.isEmpty()) {
				try (PreparedStatement statement = connection.prepareStatement(PlayerQuestListDAO.DELETE_QUERY)) {
					for (int id : s.deletedQuestIds) {
						statement.setInt(1, s.playerId); statement.setInt(2, id); statement.addBatch();
					}
					statement.executeBatch();
				}
			}
			if (!s.quests.isEmpty()) {
				try (PreparedStatement statement = connection.prepareStatement(PlayerQuestListDAO.INSERT_QUERY
					+ " ON DUPLICATE KEY UPDATE status=?,quest_vars=?,flags=?,complete_count=?,next_repeat_time=?,reward=?,complete_time=?")) {
					for (var q : s.quests) {
						statement.setInt(1, s.playerId); statement.setInt(2, q.questId());
						for (int offset : new int[] { 3, 10 }) {
							statement.setString(offset, q.status()); statement.setInt(offset + 1, q.questVars());
							statement.setInt(offset + 2, q.flags()); statement.setInt(offset + 3, q.completeCount());
							statement.setObject(offset + 4, q.nextRepeatTime(), Types.TIMESTAMP);
							statement.setObject(offset + 5, q.rewardGroup(), Types.SMALLINT);
							statement.setObject(offset + 6, q.lastCompleteTime(), Types.TIMESTAMP);
						}
						statement.addBatch();
					}
					statement.executeBatch();
				}
			}
		}
		if (prev == null || prev.skillCooldownsHash() != current.skillCooldownsHash() || prev.hadSkillCooldowns() != current.hadSkillCooldowns()) {
			deleteForPlayer(connection, PlayerCooldownsDAO.DELETE_QUERY, s.bot);
			if (!s.skillCooldowns.isEmpty()) {
				try (PreparedStatement statement = connection.prepareStatement(PlayerCooldownsDAO.INSERT_QUERY)) {
					for (var entry : s.skillCooldowns) {
						statement.setInt(1, s.playerId); statement.setInt(2, entry.cooldownId()); statement.setLong(3, entry.reuseDelay()); statement.addBatch();
					}
					statement.executeBatch();
				}
			}
		}
		if (prev == null || prev.itemCooldownsHash() != current.itemCooldownsHash() || prev.hadItemCooldowns() != current.hadItemCooldowns()) {
			deleteForPlayer(connection, ItemCooldownsDAO.DELETE_QUERY, s.bot);
			if (!s.itemCooldowns.isEmpty()) {
				try (PreparedStatement statement = connection.prepareStatement(ItemCooldownsDAO.INSERT_QUERY)) {
					for (var entry : s.itemCooldowns) {
						statement.setInt(1, s.playerId); statement.setInt(2, entry.delayId()); statement.setInt(3, entry.useDelay());
						statement.setLong(4, entry.reuseTime()); statement.addBatch();
					}
					statement.executeBatch();
				}
			}
		}
		boolean writeEffects = prev == null
			|| prev.hadEffects() != current.hadEffects()
			|| current.hadEffects() && prev.effectsHash() != current.effectsHash();
		if (writeEffects) {
			deleteForPlayer(connection, PlayerEffectsDAO.DELETE_QUERY, s.bot);
			if (!s.effects.isEmpty()) {
				try (PreparedStatement statement = connection.prepareStatement(PlayerEffectsDAO.INSERT_QUERY)) {
					for (var effect : s.effects) {
						statement.setInt(1, s.playerId); statement.setInt(2, effect.skillId()); statement.setInt(3, effect.skillLevel());
						statement.setInt(4, effect.remainingTime()); statement.setLong(5, effect.endTime());
						statement.setString(6, effect.forceType());
						statement.setInt(7, effect.criticals()); statement.addBatch();
					}
					statement.executeBatch();
				}
			}
		}
		if (s.hasFactions && (prev == null || prev.factionsHash() != current.factionsHash()) && !s.factions.isEmpty()) {
			try (PreparedStatement statement = connection.prepareStatement(PlayerNpcFactionsDAO.INSERT_QUERY
				+ " ON DUPLICATE KEY UPDATE active=?,time=?,state=?,quest_id=?")) {
				for (var faction : s.factions) {
					statement.setInt(1, s.playerId); statement.setInt(2, faction.id());
					for (int offset : new int[] { 3, 7 }) {
						statement.setBoolean(offset, faction.active()); statement.setInt(offset + 1, faction.time());
						statement.setString(offset + 2, faction.state()); statement.setInt(offset + 3, faction.questId());
					}
					statement.addBatch();
				}
				statement.executeBatch();
			}
		}
		if (s.rank != null) {
			try (PreparedStatement statement = connection.prepareStatement("INSERT INTO abyss_rank (player_id,daily_ap,weekly_ap,ap,`rank`,daily_kill,weekly_kill,all_kill,max_rank,last_kill,last_ap,last_update,daily_gp,weekly_gp,gp,last_gp)"
				+ " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE daily_ap=?,weekly_ap=?,ap=?,`rank`=?,daily_kill=?,weekly_kill=?,all_kill=?,max_rank=?,last_kill=?,last_ap=?,last_update=?,daily_gp=?,weekly_gp=?,gp=?,last_gp=?")) {
				statement.setInt(1, s.playerId);
				for (int offset : new int[] { 2, 17 }) {
					statement.setInt(offset, s.rank.dailyAp()); statement.setInt(offset + 1, s.rank.weeklyAp()); statement.setInt(offset + 2, s.rank.ap());
					statement.setInt(offset + 3, s.rank.rankId()); statement.setInt(offset + 4, s.rank.dailyKill());
					statement.setInt(offset + 5, s.rank.weeklyKill()); statement.setInt(offset + 6, s.rank.allKill());
					statement.setInt(offset + 7, s.rank.maxRank()); statement.setInt(offset + 8, s.rank.lastKill());
					statement.setInt(offset + 9, s.rank.lastAp()); statement.setLong(offset + 10, s.rank.lastUpdate());
					statement.setInt(offset + 11, s.rank.dailyGp()); statement.setInt(offset + 12, s.rank.weeklyGp());
					statement.setInt(offset + 13, s.rank.currentGp()); statement.setInt(offset + 14, s.rank.lastGp());
				}
				statement.executeUpdate();
			}
		}
	}

	/** Periodic checkpoint: skip JDBC completely when nothing changed since last committed save. */
	static boolean savePeriodic(Player bot, Home home) throws SQLException {
		var snapshot = capturePeriodic(bot, home);
		return snapshot != null && commitPeriodic(snapshot, () -> true);
	}

	/** All paid-creation rows, native progress and readiness commit with the stored roll. */
	static void create(Player bot,Home home)throws SQLException {
		var passProgress = com.aionemu.gameserver.services.SeasonPassService.pendingCompanionProgress(bot);
		try(var connection=DatabaseFactory.getConnection()) {
			connection.setAutoCommit(false);
			try {
				com.aionemu.gameserver.dao.PlayerDAO.saveNewPlayer(connection,bot,bot.getAccount().getId(),bot.getAccount().getName());
				com.aionemu.gameserver.dao.PlayerAppearanceDAO.store(connection,bot.getObjectId(),bot.getPlayerAppearance());
				var inventory=InventoryDAO.storeCompanionInventory(connection,bot);
				var stones=com.aionemu.gameserver.dao.ItemStoneListDAO.storeCompanionStones(connection,bot);
				saveProgress(connection,bot,home);
				try(var s=connection.prepareStatement("INSERT INTO player_recipes (player_id,recipe_id,production_limit) VALUES (?,?,?)")) {
					for(var recipe:bot.getRecipeList().getRecipes().entrySet()){s.setInt(1,bot.getObjectId());s.setInt(2,recipe.getKey());s.setInt(3,recipe.getValue());s.addBatch();}s.executeBatch();
				}
				PlayerBotCreationMetadata.storeCreation(connection,bot);
				PlayerBotRecruitment.complete(connection,bot);
				com.aionemu.gameserver.services.SeasonPassService.storeCompanionProgress(connection, passProgress);
				connection.commit();
				com.aionemu.gameserver.services.SeasonPassService.committedCompanionProgress(passProgress);
				PlayerBotCreationMetadata.discard(bot.getObjectId());
				InventoryDAO.companionInventoryCommitted(inventory);
				com.aionemu.gameserver.dao.ItemStoneListDAO.companionStonesCommitted(stones);
				if(bot.getAbyssRank()!=null)bot.getAbyssRank().markInsertCommitted();
			} catch(SQLException|RuntimeException e) {try{connection.rollback();}catch(SQLException rollback){e.addSuppressed(rollback);}InventoryDAO.markCompanionInventoryDirty(bot);throw e;}
		} catch(SQLException|RuntimeException failure) {
			try{discardUnpublishedFactory(bot);}catch(Exception cleanup){failure.addSuppressed(cleanup);}
			throw failure;
		}
	}

	static void save(Player bot, Home home) throws SQLException {
		if (home == null) throw new SQLException("Missing companion home checkpoint");
		try { PlayerBotCreationMetadata.prepare(bot); } catch (java.io.IOException e) { throw new SQLException("Cannot queue native creation provenance",e); }
		var chronicle = com.aionemu.gameserver.services.AetherfallBoonService.prepareBotChronicleCheckpoint(bot);
		var collection = PlayerBotCollectionRenown.prepare(bot);
		var passProgress = com.aionemu.gameserver.services.SeasonPassService.pendingCompanionProgress(bot);
		// A batch that lost a lock race (deadlock or lock wait) was rolled back whole and its items are
		// dirty again, so one prompt retry of the same checkpoint is safe and saves a periodic interval.
		synchronized (saveLock(bot.getObjectId())) {
			for (int attempt = 1;; attempt++) {
				try {
					saveCheckpoint(bot, home, chronicle, collection, passProgress);
					if (attempt > 1) SAVE_RETRIES_RECOVERED.incrementAndGet();
					return;
				} catch (SQLException e) {
					if (attempt >= 2 || !lockRace(e)) throw e;
					SAVE_RETRIES.incrementAndGet();
					try { Thread.sleep(50 + java.util.concurrent.ThreadLocalRandom.current().nextInt(150)); }
					catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw e; }
				}
			}
		}
	}

	static final java.util.concurrent.atomic.AtomicLong SAVE_RETRIES = new java.util.concurrent.atomic.AtomicLong(), SAVE_RETRIES_RECOVERED = new java.util.concurrent.atomic.AtomicLong();

	/** Legacy batch helpers log the driver error and return false, so the companion failure message is the signal. */
	static boolean lockRace(Throwable e) {
		for (Throwable t = e; t != null; t = t.getCause()) {
			if (t instanceof java.sql.SQLTransactionRollbackException || t instanceof SQLException sql && ("40001".equals(sql.getSQLState()) || sql.getErrorCode() == 1213 || sql.getErrorCode() == 1205))
				return true;
			if ("Companion inventory transaction failed".equals(t.getMessage())) return true;
		}
		return false;
	}

	private static void saveCheckpoint(Player bot, Home home, com.aionemu.gameserver.services.AetherfallBoonService.BotChronicleCheckpoint chronicleCheckpoint, PlayerBotCollectionRenown.Checkpoint collectionCheckpoint, com.aionemu.gameserver.services.SeasonPassService.CompanionProgress passCheckpoint) throws SQLException {
		var chronicle = chronicleCheckpoint;
		var collection = collectionCheckpoint;
		var passProgress = passCheckpoint;
		// Several legacy DAOs catch their SQL errors and return success. For companions, every
		// progress-table write must throw on failure so dismissal cannot release an unsaved character.
		try (Connection connection = DatabaseFactory.getConnection()) {
			connection.setAutoCommit(false);
			try {
				var inventory = InventoryDAO.storeCompanionInventory(connection, bot);
				var stones = com.aionemu.gameserver.dao.ItemStoneListDAO.storeCompanionStones(connection, bot);
				saveProgress(connection, bot, home);
				var recipeFactory = bot.getRecipeList() instanceof PlayerBotFactoryRecipes factory ? factory : null;
				var recipes = recipeFactory == null ? null : recipeFactory.pending();
				if (recipes != null) {
					if (!PlayerBotPopulationManager.global(bot) || bot.isSpawned()) throw new SQLException("Factory recipe checkpoint lost unpublished generated custody");
					PlayerBotFactoryRecipes.store(connection, bot.getObjectId(), recipes);
				}
				var metadata = PlayerBotMetadata.pending(bot.getAccount().getId(),bot.getObjectId());
				PlayerBotMetadata.store(connection,metadata);
				PlayerBotCollectionRenown.store(connection, collection);
				PlayerBotRecruitment.complete(connection,bot);
				com.aionemu.gameserver.services.SeasonPassService.storeCompanionProgress(connection, passProgress);
				var help = PlayerBotHelpObjectives.pending(bot);
				var helpRow = PlayerBotHelpObjectives.store(connection, help);
				connection.commit();
				var committedFingerprint = PENDING_FINGERPRINT.get();
				if (committedFingerprint != null) LAST_SAVED.put(bot.getObjectId(), committedFingerprint);
				PlayerBotHelpObjectives.committed(help, helpRow);
				com.aionemu.gameserver.services.SeasonPassService.committedCompanionProgress(passProgress);
				PlayerBotCollectionRenown.committed(collection);
				com.aionemu.gameserver.services.AetherfallBoonService.commitBotChronicleCheckpoint(chronicle);
								if (bot.getAbyssRank() != null) bot.getAbyssRank().markInsertCommitted();
				PlayerBotMetadata.committed(metadata);
				InventoryDAO.companionInventoryCommitted(inventory);
				com.aionemu.gameserver.dao.ItemStoneListDAO.companionStonesCommitted(stones);
				if (recipes != null) recipeFactory.committed(recipes);
			} catch (SQLException | RuntimeException e) {
				LAST_SAVED.remove(bot.getObjectId());
				try { connection.rollback(); } catch (SQLException rollback) { e.addSuppressed(rollback); }
				InventoryDAO.markCompanionInventoryDirty(bot);
				throw e;
			} finally {
				PENDING_FINGERPRINT.remove();
			}
		}
	}

	/** Legacy load DAOs sometimes log and return empty data. Refuse destructive saves of such a partial character. */
	static void validateLoaded(Player bot, long loadStarted) throws SQLException {
		LAST_SAVED.remove(bot.getObjectId());
		if (bot.getAbyssRank() == null || bot.getNpcFactions() == null || bot.getSkillList() == null || bot.getQuestStateList() == null)
			throw new SQLException("Companion character progress was not completely loaded");
		try (Connection connection = DatabaseFactory.getConnection()) {
			verifySkillIds(connection, bot,
				bot.getSkillList().getAllSkills().stream().map(e -> e.getSkillId()).collect(java.util.stream.Collectors.toSet()));
			verifyIds(connection, bot, "SELECT quest_id FROM player_quests WHERE player_id=?",
				bot.getQuestStateList().getAllQuestState().stream().map(e -> e.getQuestId()).collect(java.util.stream.Collectors.toSet()));
			if (PlayerBotPopulationPolicy.serverAccount(bot.getAccount().getId())) {
				if (bot.getRecipeList() == null) throw new SQLException("Native generated recipe load incomplete");
				verifyIds(connection, bot, "SELECT recipe_id FROM player_recipes WHERE player_id=?", bot.getRecipeList().getRecipes().keySet());
			}
			verifyInventoryIds(connection, bot,
				bot.getAllItems().stream().map(e -> e.getObjectId()).collect(java.util.stream.Collectors.toSet()));
			var cooldowns = bot.getSkillCoolDowns();
			verifyIds(connection, bot, "SELECT cooldown_id FROM player_cooldowns WHERE player_id=? AND reuse_delay>" + System.currentTimeMillis(),
				cooldowns == null ? java.util.Set.of() : java.util.Set.copyOf(cooldowns.keySet()));
			verifyIds(connection, bot, "SELECT delay_id FROM item_cooldowns WHERE player_id=? AND reuse_time>" + System.currentTimeMillis(),
				java.util.Set.copyOf(bot.getItemCoolDowns().keySet()));
			// Legacy life loading catches errors and can otherwise turn a saved corpse into a healthy bot.
			try (PreparedStatement statement = connection.prepareStatement(PlayerLifeStatsDAO.SELECT_QUERY)) {
				statement.setInt(1, bot.getObjectId());
				try (var rows = statement.executeQuery()) {
					if (!rows.next()) throw new SQLException("Companion life stats were not loaded completely");
					bot.getLifeStats().setCurrentHp(rows.getInt("hp"));
					bot.getLifeStats().setCurrentMp(rows.getInt("mp"));
					bot.getLifeStats().setCurrentFp(rows.getInt("fp"));
				}
			}
			verifyEffects(connection, bot, loadStarted);
		}
	}

	private static void verifyEffects(Connection connection, Player bot, long loadStarted) throws SQLException {
		var loaded = bot.getEffectController().getAbnormalEffects().stream().map(e -> e.getSkillId()).collect(java.util.stream.Collectors.toSet());
		try (PreparedStatement statement = connection.prepareStatement(PlayerEffectsDAO.SELECT_QUERY)) {
			statement.setInt(1, bot.getObjectId());
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					// A short effect may legitimately finish while the full character is being loaded.
					if (rows.getInt("remaining_time") <= Math.max(0, System.currentTimeMillis() - loadStarted)) continue;
					int id = rows.getInt("skill_id");
					var template = com.aionemu.gameserver.dataholders.DataManager.SKILL_DATA.getSkillTemplate(id);
					if (template == null) {
						if (com.aionemu.gameserver.services.SkillLearnService.isDisabledOrOrphanedCustomSkillId(id)) continue;
						throw new SQLException("Companion has an unknown saved effect: " + id);
					}
					String type = rows.getString("force_type");
					var force = type == null ? null : com.aionemu.gameserver.skillengine.model.Effect.ForceType.getInstance(type);
					if (com.aionemu.gameserver.services.event.EventService.getInstance().isInactiveEventForceType(force)) continue;
					if (com.aionemu.gameserver.configs.main.CustomConfig.ABYSSXFORM_LOGOUT && template.isDeityAvatar()
						&& rows.getLong("end_time") <= System.currentTimeMillis()) continue;
					if (!loaded.contains(id)) throw new SQLException("Companion has an incompletely loaded saved effect: " + id);
				}
			}
		}
	}

	private static void verifySkillIds(Connection connection, Player bot, java.util.Set<Integer> loaded) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("SELECT skill_id FROM player_skills WHERE player_id=?")) {
			statement.setInt(1, bot.getObjectId());
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					int skillId = rows.getInt(1);
					if (com.aionemu.gameserver.services.SkillLearnService.isDisabledOrOrphanedCustomSkillId(skillId)) continue;
					if (!loaded.contains(skillId)) throw new SQLException("Companion has incomplete saved skills, quests or inventory");
				}
			}
		}
	}

	private static void verifyInventoryIds(Connection connection, Player bot, java.util.Set<Integer> loaded) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement(
			"SELECT item_unique_id, item_id FROM inventory WHERE item_owner=? AND (item_location IN (0,1) OR item_location BETWEEN 32 AND 43 OR item_location BETWEEN 60 AND 79)")) {
			statement.setInt(1, bot.getObjectId());
			try (var rows = statement.executeQuery()) {
				while (rows.next()) {
					int itemId = rows.getInt(2);
					if (com.aionemu.gameserver.services.SkillLearnService.isCustomSkillItemId(itemId)
						&& com.aionemu.gameserver.dataholders.DataManager.ITEM_DATA.getItemTemplate(itemId) == null) continue;
					if (!loaded.contains(rows.getInt(1))) throw new SQLException("Companion has incomplete saved skills, quests or inventory");
				}
			}
		}
	}

	private static void verifyIds(Connection connection, Player bot, String query, java.util.Set<Integer> loaded) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement(query)) {
			statement.setInt(1, bot.getObjectId());
			try (var rows = statement.executeQuery()) {
				while (rows.next()) if (!loaded.contains(rows.getInt(1))) throw new SQLException("Companion has incomplete saved skills, quests or inventory");
			}
		}
	}

	private static void saveProgress(Connection connection, Player bot, Home home) throws SQLException {
		long now = System.currentTimeMillis();
		var prev = LAST_SAVED.get(bot.getObjectId());
		var current = fingerprint(bot, home, now);
		PENDING_FINGERPRINT.set(current);
		// Leave the companion at its pre-recruitment home on the next human login.
		// Never persist an unregistered private instance or a temporary companion position.
		if (bot.getPlayerClass() != null && (prev == null || prev.playerClass() != current.playerClass()))
			try (PreparedStatement statement = connection.prepareStatement("UPDATE players SET player_class=? WHERE id=?")) { statement.setString(1, bot.getPlayerClass().name()); statement.setInt(2, bot.getObjectId()); statement.executeUpdate(); }
		if (prev == null || prev.progressHash() != current.progressHash()) {
			try (PreparedStatement statement = connection.prepareStatement(
				"UPDATE players SET exp=?,recoverexp=?,dp=?,soul_sickness=?,reposte_energy=?,x=?,y=?,z=?,heading=?,world_id=?,world_owner=?,last_online=COALESCE(?,last_online),quest_expands=?,wh_bonus_expands=?,pvp_exp=? WHERE id=?")) {
				var data = bot.getCommonData();
				statement.setLong(1, data.getExp()); statement.setLong(2, data.getExpRecoverable());
				statement.setInt(3, data.getDp()); statement.setInt(4, data.getDeathCount());
				statement.setLong(5, data.getCurrentReposeEnergy());
				statement.setFloat(6, home.x()); statement.setFloat(7, home.y()); statement.setFloat(8, home.z());
				statement.setByte(9, home.heading()); statement.setInt(10, home.map()); statement.setInt(11, home.worldOwner());
				statement.setTimestamp(12, data.getLastOnline());
				statement.setInt(13, data.getQuestExpands()); statement.setInt(14, data.getWhBonusExpands());
				statement.setLong(15, data.getPvpExp()); statement.setInt(16, bot.getObjectId());
				if (statement.executeUpdate() == 0) {
					// Drivers configured to count changed rows return zero for an unchanged checkpoint.
					try (PreparedStatement exists = connection.prepareStatement("SELECT id FROM players WHERE id=?")) {
						exists.setInt(1, bot.getObjectId());
						try (var row = exists.executeQuery()) {
							if (!row.next()) throw new SQLException("Companion character disappeared during save");
						}
					}
				}
			}
		}
		if (prev == null || prev.lifeHash() != current.lifeHash()) {
			try (PreparedStatement statement = connection.prepareStatement(
				"INSERT INTO player_life_stats (player_id,hp,mp,fp) VALUES (?,?,?,?) ON DUPLICATE KEY UPDATE hp=?,mp=?,fp=?")) {
				statement.setInt(1, bot.getObjectId());
				for (int offset : new int[] { 2, 5 }) {
					statement.setInt(offset, bot.getLifeStats().getCurrentHp());
					statement.setInt(offset + 1, bot.getLifeStats().getCurrentMp());
					statement.setInt(offset + 2, bot.getLifeStats().getCurrentFp());
				}
				statement.executeUpdate();
			}
		}
		if (prev == null || prev.skillsHash() != current.skillsHash()) {
			deleteForPlayer(connection, "DELETE FROM player_skills WHERE player_id=?", bot);
			try (PreparedStatement statement = connection.prepareStatement(PlayerSkillListDAO.INSERT_QUERY)) {
				for (var entry : List.copyOf(bot.getSkillList().getAllSkills())) {
					if (entry.getPersistentState() == PersistentState.DELETED || entry.getPersistentState() == PersistentState.NOACTION) continue;
					statement.setInt(1, bot.getObjectId()); statement.setInt(2, entry.getSkillId()); statement.setInt(3, entry.getSkillLevel());
					statement.addBatch();
				}
				statement.executeBatch();
			}
		}
		if (prev == null || prev.questsHash() != current.questsHash()) {
			try (PreparedStatement statement = connection.prepareStatement(PlayerQuestListDAO.DELETE_QUERY)) {
				for (int id : List.copyOf(bot.getQuestStateList().getDeletedQuestIds())) {
					statement.setInt(1, bot.getObjectId()); statement.setInt(2, id); statement.addBatch();
				}
				for (var state : List.copyOf(bot.getQuestStateList().getAllQuestState())) {
					if (state.getPersistentState() != PersistentState.DELETED) continue;
					statement.setInt(1, bot.getObjectId()); statement.setInt(2, state.getQuestId()); statement.addBatch();
				}
				statement.executeBatch();
			}
			try (PreparedStatement statement = connection.prepareStatement(PlayerQuestListDAO.INSERT_QUERY
				+ " ON DUPLICATE KEY UPDATE status=?,quest_vars=?,flags=?,complete_count=?,next_repeat_time=?,reward=?,complete_time=?")) {
				for (var state : List.copyOf(bot.getQuestStateList().getAllQuestState())) {
					if (state.getPersistentState() == PersistentState.DELETED) continue;
					statement.setInt(1, bot.getObjectId()); statement.setInt(2, state.getQuestId());
					for (int offset : new int[] { 3, 10 }) {
						statement.setString(offset, state.getStatus().name()); statement.setInt(offset + 1, state.getQuestVars().getQuestVars());
						statement.setInt(offset + 2, state.getFlags()); statement.setInt(offset + 3, state.getCompleteCount());
						statement.setObject(offset + 4, state.getNextRepeatTime(), Types.TIMESTAMP);
						statement.setObject(offset + 5, state.getRewardGroup(), Types.SMALLINT);
						statement.setObject(offset + 6, state.getLastCompleteTime(), Types.TIMESTAMP);
					}
					statement.addBatch();
				}
				statement.executeBatch();
			}
		}
		if (prev == null || prev.skillCooldownsHash() != current.skillCooldownsHash() || prev.hadSkillCooldowns() != current.hadSkillCooldowns()) {
			deleteForPlayer(connection, PlayerCooldownsDAO.DELETE_QUERY, bot);
			if (current.hadSkillCooldowns()) {
				try (PreparedStatement statement = connection.prepareStatement(PlayerCooldownsDAO.INSERT_QUERY)) {
					var cooldowns = bot.getSkillCoolDowns();
					for (var entry : new java.util.HashMap<>(cooldowns == null ? java.util.Map.<Integer, Long>of() : cooldowns).entrySet()) {
						if (entry.getValue() == null || entry.getValue() <= now) continue;
						statement.setInt(1, bot.getObjectId()); statement.setInt(2, entry.getKey()); statement.setLong(3, entry.getValue()); statement.addBatch();
					}
					statement.executeBatch();
				}
			}
		}
		if (prev == null || prev.itemCooldownsHash() != current.itemCooldownsHash() || prev.hadItemCooldowns() != current.hadItemCooldowns()) {
			deleteForPlayer(connection, ItemCooldownsDAO.DELETE_QUERY, bot);
			if (current.hadItemCooldowns()) {
				try (PreparedStatement statement = connection.prepareStatement(ItemCooldownsDAO.INSERT_QUERY)) {
					for (var entry : new java.util.HashMap<>(bot.getItemCoolDowns()).entrySet()) {
						var cooldown = entry.getValue();
						if (cooldown == null || cooldown.getReuseTime() <= now) continue;
						statement.setInt(1, bot.getObjectId()); statement.setInt(2, entry.getKey()); statement.setInt(3, cooldown.getUseDelay());
						statement.setLong(4, cooldown.getReuseTime()); statement.addBatch();
					}
					statement.executeBatch();
				}
			}
		}
		boolean writeEffects = prev == null
			|| prev.hadEffects() != current.hadEffects()
			|| current.hadEffects() && (!PERIODIC_SAVE.get() || prev.effectsHash() != current.effectsHash());
		if (writeEffects) {
			deleteForPlayer(connection, PlayerEffectsDAO.DELETE_QUERY, bot);
			if (current.hadEffects()) {
				try (PreparedStatement statement = connection.prepareStatement(PlayerEffectsDAO.INSERT_QUERY)) {
					for (var effect : List.copyOf(bot.getEffectController().getAbnormalEffects())) {
						if (!effect.canSaveOnLogout() || effect.getRemainingTimeMillis() <= 0) continue;
						int criticals = 0;
						for (var template : effect.getEffectTemplates())
							if (effect.isMagicalCritical(template.getPosition())) criticals |= 1 << (template.getPosition() - 1);
						statement.setInt(1, bot.getObjectId()); statement.setInt(2, effect.getSkillId()); statement.setInt(3, effect.getSkillLevel());
						statement.setInt(4, (int) Math.min(Integer.MAX_VALUE, effect.getRemainingTimeMillis())); statement.setLong(5, effect.getEndTime());
						statement.setString(6, effect.getForceType() == null ? null : effect.getForceType().getName());
						statement.setInt(7, criticals); statement.addBatch();
					}
					statement.executeBatch();
				}
			}
		}
		if (prev == null || prev.factionsHash() != current.factionsHash())
			saveFactions(connection, bot);
		saveRank(connection, bot);
	}

	private static void saveFactions(Connection connection, Player bot) throws SQLException {
		if (bot.getNpcFactions() == null) return; // new generated character, before its first full load
		try (PreparedStatement statement = connection.prepareStatement(PlayerNpcFactionsDAO.INSERT_QUERY
			+ " ON DUPLICATE KEY UPDATE active=?,time=?,state=?,quest_id=?")) {
			for (var faction : List.copyOf(bot.getNpcFactions().getNpcFactions())) {
				statement.setInt(1, bot.getObjectId()); statement.setInt(2, faction.getId());
				for (int offset : new int[] { 3, 7 }) {
					statement.setBoolean(offset, faction.isActive()); statement.setInt(offset + 1, faction.getTime());
					statement.setString(offset + 2, faction.getState().name()); statement.setInt(offset + 3, faction.getQuestId());
				}
				statement.addBatch();
			}
			statement.executeBatch();
		}
	}
	private static void saveRank(Connection connection, Player bot) throws SQLException {
		var rank = bot.getAbyssRank();
		if (rank == null) return; // generated character has no rank until its first full load
		if (rank.getPersistentState() != PersistentState.NEW && rank.getPersistentState() != PersistentState.UPDATE_REQUIRED) return;
		try (PreparedStatement statement = connection.prepareStatement("INSERT INTO abyss_rank (player_id,daily_ap,weekly_ap,ap,`rank`,daily_kill,weekly_kill,all_kill,max_rank,last_kill,last_ap,last_update,daily_gp,weekly_gp,gp,last_gp)"
			+ " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE daily_ap=?,weekly_ap=?,ap=?,`rank`=?,daily_kill=?,weekly_kill=?,all_kill=?,max_rank=?,last_kill=?,last_ap=?,last_update=?,daily_gp=?,weekly_gp=?,gp=?,last_gp=?")) {
			statement.setInt(1, bot.getObjectId());
			for (int offset : new int[] { 2, 17 }) {
				statement.setInt(offset, rank.getDailyAP()); statement.setInt(offset + 1, rank.getWeeklyAP()); statement.setInt(offset + 2, rank.getAp());
				statement.setInt(offset + 3, rank.getRank().getId()); statement.setInt(offset + 4, rank.getDailyKill());
				statement.setInt(offset + 5, rank.getWeeklyKill()); statement.setInt(offset + 6, rank.getAllKill());
				statement.setInt(offset + 7, rank.getMaxRank()); statement.setInt(offset + 8, rank.getLastKill());
				statement.setInt(offset + 9, rank.getLastAP()); statement.setLong(offset + 10, rank.getLastUpdate());
				statement.setInt(offset + 11, rank.getDailyGP()); statement.setInt(offset + 12, rank.getWeeklyGP());
				statement.setInt(offset + 13, rank.getCurrentGP()); statement.setInt(offset + 14, rank.getLastGP());
			}
			statement.executeUpdate();
		}
	}

	private static void deleteForPlayer(Connection connection, String sql, Player bot) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			statement.setInt(1, bot.getObjectId()); statement.executeUpdate();
		}
	}
}
