package com.aionemu.gameserver.services;

import java.nio.file.Files;
import java.nio.file.Path;

import com.aionemu.gameserver.model.templates.item.ItemQuality;
import com.aionemu.gameserver.services.trade.MarketPolicy;

/** Central Market player feedback (owner, 9 Nov): removals, price factors, cash-shop goods outside generated quotes,
 * buyable generated enchanted stock, Bootleg gear valuation, one-time re-appraisal, the second box pass and the Black Cloud
 * catalogue changes. Static data, no World/SQL. */
public final class CentralMarketFeedbackCheck {
	static int checks;
	static void check(boolean value, String why) { checks++; if (!value) throw new AssertionError(why); }

	public static void main(String[] args) throws Exception {
		var root = args.length > 0 ? Path.of(args[0]) : Path.of(".");
		rules();
		wiring(root);
		bootleg();
		System.out.println("OK: " + checks + " Central Market feedback checks; no World/SQL/tasks");
	}

	static void rules() {
		check(MarketPolicy.excluded(162000028), "The all-ailment potion leaves the market (Black Cloud does not sell it)");
		check(!MarketPolicy.excluded(166000050) && !MarketPolicy.excluded(141000001) && !MarketPolicy.excluded(188052083),
			"L-stones, Stigma Shards and GM items stay on the Central Market; the feedback removed them from Black Cloud");
		check(MarketPolicy.factor(true, ItemQuality.MYTHIC, 65) == 10, "Level 65 mythic gear costs ten times");
		check(MarketPolicy.factor(true, ItemQuality.MYTHIC, 64) == 1 && MarketPolicy.factor(true, ItemQuality.EPIC, 65) == 1
			&& MarketPolicy.factor(false, ItemQuality.MYTHIC, 65) == 1, "Only level 65 mythic gear");
		check(MarketPolicy.generated(0) && !MarketPolicy.generated(80), "Generated quotes skip Black Cloud Marketplace goods");
		check(CentralMarketRules.maxQuantity(false, 1) == 1, "Items that do not stack trade one at a time");
	}

	static void wiring(Path root) throws Exception {
		var src = root.resolve("src/com/aionemu/gameserver/services");
		var market = Files.readString(src.resolve("CentralMarketService.java")).replace("\r\n", "\n");
		check(!market.contains("!t.isTradeable()") && !market.contains("!item.isTradeable()") && !market.contains("!stock.isTradeable()"),
			"All player items are tradable in Central Market regardless of tradeable/soulbound/modification state");
		check(market.contains("is_soul_bound=0"), "Market transfers and fills clear soulbound state cleanly");
		check(market.contains("int[] grade=template==null?null:CentralMarketSimulation.virtualGrade(template,key);")
			&& market.contains("if(grade[0]>0)item.setEnchantLevel(grade[0]);") && market.contains("if(grade[1]>0)item.setTempering(grade[1]);"),
			"Generated enchanted and tempered stock is created with its grade");
		check(!market.contains("!key.equals(template.getTemplateId()+\":0:0\")) throw new SQLException(\"Invalid virtual supply variant\")"), "The plain-only guard is gone");
		check(market.indexOf("migrateEconomy(c);\n\t\t\treappraise(c);") > 0 && market.contains("static final int ECONOMY_VERSION=5;"), "Economy v5 re-appraises the catalogue once, after v2");
		var simulation = Files.readString(src.resolve("CentralMarketSimulation.java"));
		check(simulation.contains("com.aionemu.gameserver.services.trade.MarketPolicy.excluded(t)")
			&& simulation.contains("isSlowSimulated(t)"), "Excluded goods stay blocked while Black Cloud goods use slow scarce simulation");
		check(simulation.contains("SLOW_REFRESH_MULTIPLIER") && simulation.contains("refreshDelayMillis(slow,delay)"), "Slow Black Cloud cadence is wired into simulation refresh");
		check(!simulation.contains("t.isTradeable()"), "Simulation covers untradeable player items unrestricted in 0.98.18");
		check(market.contains("consolidateMarketStacks(c,") && market.contains("consolidateExistingMarketStacks(c,"), "Market Warehouse merges compatible stacks across deposits, cancels, collects and startup");
		check(market.contains("INSERT IGNORE INTO central_market_catalog(variant,item_id,enchant,tempering,base_price,floor_price,ceiling_price,updated_at,previous_price) VALUES(?,?,?,?,?,?,?,?,?)")
			&& market.contains("UPDATE central_market_catalog SET updated_at=? WHERE updated_at=0"),
			"Fresh and legacy untouched catalog rows initialize updated_at so default-price enhanced preorders get the full 8-hour window before base_price drift");
		check(market.contains("levels.stream().filter(p->p>=rawSimFloor).findFirst().orElse(rawSimFloor)"),
			"UI simulationFloor snaps to the lowest selectable ladder rung simulated sellers can actually post");
		var botMarket = Files.readString(src.resolve("playerbot/PlayerBotMarket.java"));
		check(!botMarket.contains("!item.isTradeable()") && botMarket.contains("PlayerBotGearPolicy.generated(bot,item)"),
			"Companions and world bots can list real looted untradeable surplus gear while still blocking generated catch-up gear");
		var marketJs = Files.readString(root.resolve("config/central-market/media/market.js"));
		check(marketJs.contains("Black Cloud item · Below simulated floor ({floor})")
			&& marketJs.contains("dialog-sim-notice")
			&& marketJs.contains("simulationNotice(state.selected, price)"),
			"Central Market UI warns on below-floor Black Cloud preorders and updates the Buy modal notice when Unit price changes");
		var loadouts = Files.readString(src.resolve("playerbot/PlayerBotLoadouts.java"));
		check(loadouts.contains("CentralMarketService.eligible(t)"), "Companion loadout market badge matches Central Market eligibility");
		check(Files.readString(src.resolve("trade/BoxAppraisal.java")).contains("value(t,revalued,new HashSet<>(),0,known);"), "Boxes are valued again with known content values");
		var prices = Files.readString(src.resolve("trade/EconomyPrices.java"));
		check(prices.contains("double factor = MarketPolicy.factor(item);"), "The mythic factor shapes replacement and every price after it");
		check(prices.contains("ItemTemplate original = MarketPolicy.original(item);"), "Bootleg gear is appraised as its original");
		blackCloud(root);
	}

	/** Every Bootleg weapon and armour piece is appraised as the gear it copies (real static data). */
	static void bootleg() throws Exception {
		EconomyStaticData.load();
		int linked = 0;
		for (var t : com.aionemu.gameserver.dataholders.DataManager.ITEM_DATA.getItemTemplates()) {
			if (!t.getName().startsWith("Bootleg ") || !(t.isWeapon() || t.isArmor())) continue;
			var original = MarketPolicy.original(t);
			check(original != null && !original.getName().startsWith("Bootleg "), "Bootleg gear finds its original: " + t.getTemplateId());
			check(com.aionemu.gameserver.services.trade.EconomyPrices.nativeReference(t) == com.aionemu.gameserver.services.trade.EconomyPrices.nativeReference(original),
				"Bootleg gear takes its original's value: " + t.getTemplateId());
			linked++;
		}
		check(linked == 172, "All 172 Bootleg gear pieces are linked, found " + linked);
		var sword = com.aionemu.gameserver.dataholders.DataManager.ITEM_DATA.getItemTemplate(100001817);
		check(com.aionemu.gameserver.services.trade.EconomyPrices.replacement(sword) >= 30_000_000L, "Bootleg Lunatic Modor's Sword is no longer 339,000 Kinah");
		simulationEligibility();
	}

	/** Untradeable non-timed/non-AP/non-Black-Cloud items receive simulated supply; excluded categories report clear UI statuses. */
	static void simulationEligibility() {
		boolean prevEnabled = com.aionemu.gameserver.configs.main.CentralMarketSimulationConfig.ENABLED;
		int prevPop = com.aionemu.gameserver.configs.main.CentralMarketSimulationConfig.POPULATION;
		try {
			com.aionemu.gameserver.configs.main.CentralMarketSimulationConfig.ENABLED = true;
			com.aionemu.gameserver.configs.main.CentralMarketSimulationConfig.POPULATION = 3000;
			var items = com.aionemu.gameserver.dataholders.DataManager.ITEM_DATA;
			var abbeyBox = items.getItemTemplate(188053581);
			check(abbeyBox != null && !abbeyBox.isTradeable(), "Abbey Resurgence Box is untradeable in retail data");
			check(CentralMarketSimulation.supplyEligible(abbeyBox) && "active".equals(CentralMarketSimulation.supplyStatus(abbeyBox, "188053581:0:0")),
				"Abbey Resurgence Box now receives simulated supply");
			check("custom_variant".equals(CentralMarketSimulation.supplyStatus(abbeyBox, "188053581:0:0:custom")),
				"Modified variants report custom_variant status");
			var daevanion = items.getItemTemplate(100001773);
			check(daevanion != null && !daevanion.isTradeable() && CentralMarketSimulation.supplyEligible(daevanion)
				&& "active".equals(CentralMarketSimulation.supplyStatus(daevanion, "100001773:0:0")),
				"Resurgent Daevanion untradeable gear receives simulated supply");
			var cashShop = items.getItemTemplate(166000193);
			check(cashShop != null && CentralMarketSimulation.supplyEligible(cashShop) && CentralMarketSimulation.isSlowSimulated(cashShop)
				&& "slow_black_cloud".equals(CentralMarketSimulation.supplyStatus(cashShop, "166000193:0:0")),
				"Black Cloud Marketplace goods now use slow_black_cloud simulation");
			var powerShard = items.getItemTemplate(169000005);
			var recoverySerum = items.getItemTemplate(162000048);
			check(powerShard != null && CentralMarketSimulation.supplyEligible(powerShard) && "slow_black_cloud".equals(CentralMarketSimulation.supplyStatus(powerShard, "169000005:0:0")),
				"Power Shard uses slow_black_cloud simulation");
			check(recoverySerum != null && CentralMarketSimulation.supplyEligible(recoverySerum) && "slow_black_cloud".equals(CentralMarketSimulation.supplyStatus(recoverySerum, "162000048:0:0")),
				"Recovery Serum uses slow_black_cloud simulation");
			check(CentralMarketSimulation.refreshDelayMillis(true, 120_000L) == 120_000L * CentralMarketSimulation.SLOW_REFRESH_MULTIPLIER
				&& CentralMarketSimulation.refreshDelayMillis(false, 120_000L) == 120_000L,
				"Slow Black Cloud refresh runs at 12x normal cadence");
			// Slow Black Cloud asks stay >= /shop price (anchor) and start at base_price so default-price preorders can match.
			long serumAnchor = com.aionemu.gameserver.services.trade.EconomyPrices.anchor(recoverySerum);
			long serumFloor = CentralMarketSimulation.supplyFloor(recoverySerum, 0, 0);
			var serumLadder = CentralMarketRules.ladder(serumAnchor, Math.max(1, serumAnchor / 2), Math.min(CentralMarketRules.MAX_KINAH, serumAnchor * 2));
			var serumAsks = CentralMarketSimulation.refreshAsks(recoverySerum, "162000048:0:0", 0, 0, serumLadder, () -> 0);
			check(serumFloor >= serumAnchor && !serumAsks.isEmpty() && serumAsks.size() <= 2 && serumAsks.getFirst() == serumAnchor,
				"Slow Black Cloud asks never undercut /shop and start at default base_price so standard preorders can fill");
			// Zero buy-from-shop / sell-to-simulation exploit: bidCeiling after max return stays strictly below Black Cloud shop price.
			long serumShop = com.aionemu.gameserver.services.trade.EconomyPrices.cashPrice(recoverySerum);
			long serumBidCap = CentralMarketSimulation.bidCeiling(recoverySerum, 0, 0);
			check(serumShop > 0 && serumBidCap * AetherfallBoonService.maximumMarketReturn() / 10_000 < serumShop,
				"Black Cloud slow simulated bid cap prevents profitable shop-to-market flipping");
			com.aionemu.gameserver.model.templates.item.ItemTemplate apSample = null, timedSample = null;
			for (var t : items.getItemTemplates()) {
				if (apSample == null && CentralMarketService.eligible(t) && t.getExpireTime() == 0 && !MarketPolicy.excluded(t)
					&& MarketPolicy.generated(t) && t.getAcquisition() != null && t.getAcquisition().getRequiredAp() > 0) apSample = t;
				if (timedSample == null && CentralMarketService.eligible(t) && t.getExpireTime() != 0 && !MarketPolicy.excluded(t)
					&& MarketPolicy.generated(t)) timedSample = t;
				if (apSample != null && timedSample != null) break;
			}
			check(apSample != null && !CentralMarketSimulation.supplyEligible(apSample)
				&& "ap_gear".equals(CentralMarketSimulation.supplyStatus(apSample, apSample.getTemplateId() + ":0:0")),
				"AP-priced gear stays excluded from simulated supply and reports ap_gear");
			check(timedSample != null && !CentralMarketSimulation.supplyEligible(timedSample)
				&& "timed".equals(CentralMarketSimulation.supplyStatus(timedSample, timedSample.getTemplateId() + ":0:0")),
				"Timed items stay excluded from simulated supply and report timed");
			com.aionemu.gameserver.configs.main.CentralMarketSimulationConfig.ENABLED = false;
			check("disabled".equals(CentralMarketSimulation.supplyStatus(abbeyBox, "188053581:0:0")),
				"Disabled simulation reports disabled status");
			marketWarehouseStacking();
		} finally {
			com.aionemu.gameserver.configs.main.CentralMarketSimulationConfig.ENABLED = prevEnabled;
			com.aionemu.gameserver.configs.main.CentralMarketSimulationConfig.POPULATION = prevPop;
		}
	}

	/** Market Warehouse merges compatible stackable rows greedily up to maxStack without merging distinct groups. */
	static void marketWarehouseStacking() {
		var rows = java.util.List.of(
			new CentralMarketService.MarketStackRow(101, "162000048:0:0|0|0|0", 1),
			new CentralMarketService.MarketStackRow(102, "162000048:0:0|0|0|0", 1),
			new CentralMarketService.MarketStackRow(103, "162000048:0:0|0|0|0", 1),
			new CentralMarketService.MarketStackRow(104, "162000048:0:0|9999|0|0", 2)
		);
		var ops = CentralMarketService.planMarketStackMerges(rows, 1000);
		check(ops.size() == 2 && ops.get(0).targetId() == 101 && ops.get(0).targetCount() == 2 && ops.get(0).absorbed()
			&& ops.get(1).targetId() == 101 && ops.get(1).targetCount() == 3 && ops.get(1).sourceId() == 103 && ops.get(1).absorbed(),
			"Three separate identical potions merge into one stack of 3 while distinct expire_time stays separate");
		var overflow = java.util.List.of(
			new CentralMarketService.MarketStackRow(201, "162000048:0:0|0|0|0", 995),
			new CentralMarketService.MarketStackRow(202, "162000048:0:0|0|0|0", 20),
			new CentralMarketService.MarketStackRow(203, "162000048:0:0|0|0|0", 5)
		);
		var ovOps = CentralMarketService.planMarketStackMerges(overflow, 1000);
		check(ovOps.size() == 2 && ovOps.get(0).targetId() == 201 && ovOps.get(0).targetCount() == 1000 && ovOps.get(0).sourceId() == 202 && ovOps.get(0).sourceRemaining() == 15
			&& ovOps.get(1).targetId() == 202 && ovOps.get(1).targetCount() == 20 && ovOps.get(1).sourceId() == 203 && ovOps.get(1).absorbed(),
			"Partial overflow fills 995+20 -> 1000+15 and then folds +5 into 20 with exact item conservation");
		var jdbcRow = new java.util.HashMap<String, Object>();
		jdbcRow.put("is_soul_bound", Boolean.FALSE);
		jdbcRow.put("is_soul_bound_true", Boolean.TRUE);
		jdbcRow.put("null_col", null);
		jdbcRow.put("item_count", 15L);
		check(CentralMarketService.lng(jdbcRow, "is_soul_bound") == 0L
			&& CentralMarketService.lng(jdbcRow, "is_soul_bound_true") == 1L
			&& CentralMarketService.lng(jdbcRow, "null_col") == 0L
			&& CentralMarketService.lng(jdbcRow, "item_count") == 15L,
			"JDBC TINYINT(1)/Boolean columns like inventory.is_soul_bound convert cleanly without ClassCastException");
	}

	/** The feedback removals and prices live in the Black Cloud Marketplace catalogue. */
	static void blackCloud(Path root) throws Exception {
		var catalog = Files.readString(root.resolve("config/ingameshop/marketplace_cash.tsv"));
		for (String id : new String[] { "166000050", "166000001", "141000001", "188052083", "188052086", "110900338", "101300992" })
			check(!catalog.contains("\n" + id + "\t"), "Black Cloud no longer sells " + id);
		check(catalog.contains("\n166000193\t"), "Black Cloud keeps the Gamma Enchantment Stone");
		check(catalog.contains("\n167020024\t10\t105000\t"), "Ancient manastones: low offers");
		check(catalog.contains("\n169000005\t500\t16500\t"), "Power Shards below the merchant");
		check(catalog.contains("\n187060103\t1\t6000000\t"), "Level 65 mythic wings cost ten times");
		var tool = Files.readString(root.resolve("config/ingameshop/rebalance_catalog.py"));
		check(tool.contains("return \"player_feedback_removed\"") && tool.contains("POWER_SHARD_MERCHANT_PERCENT = 75"), "The catalogue tool keeps the removals and shard price");
		var zhNames = LocalizedSearchNames.load(root.resolve("config/localized-search/zh-cn.tsv.gz"));
		check(zhNames.size() > 100_000, "Authentic 4.8 Simplified Chinese item/NPC search names loaded: " + zhNames.size());
		check(LocalizedSearchNames.matchingPlayerClasses("剑星").contains("GLADIATOR"), "Companions search resolves Simplified Chinese class names");
		var questHandler = Files.readString(root.resolve("src/com/aionemu/gameserver/questEngine/handlers/AbstractQuestHandler.java")).replace("\r\n", "\n");
		check(questHandler.contains("case QUEST_REFUSE_SIMPLE:\n\t\t\t\treturn closeDialogWindow(env);"), "QUEST_REFUSE_SIMPLE closes the dialog window instead of requesting missing page 1004");
		var giveTitle = Files.readString(root.resolve("data/handlers/consolecommands/Givetitle.java"));
		check(!giveTitle.contains("isCommandAllowed(admin, \"set\")") && giveTitle.contains("DataManager.TITLE_DATA.getTitleTemplate(titleId)"),
			"F1 givetitle command validates against TITLE_DATA without broken prefixless set check");
	}

	private CentralMarketFeedbackCheck() {}
}
