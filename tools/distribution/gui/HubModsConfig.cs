using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Text;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Input;
using System.Windows.Media;

namespace AetherfallSetup {
 public sealed partial class SetupApp {
  enum ModFieldKind { Bool, GateZeroTen, GateZeroOne, Int, Decimal, Rate, Choice, Dropdown, Text }

  sealed class ModFieldDef {
   public readonly string Category, Key, Label, Hint, DefaultValue, Unit, Group;
   public readonly ModFieldKind Kind;
   public readonly double Min, Max, SliderMin, SliderMax, SliderStep;
   public readonly bool FullWidth;
   public readonly string[] Choices;
   public ModFieldDef(string category, string key, string label, string hint, ModFieldKind kind, string defVal, string unit = "", double min = 0, double max = 0, string group = "", double sliderMin = double.NaN, double sliderMax = double.NaN, double sliderStep = double.NaN, bool fullWidth = false, string[] choices = null) {
    Category = category; Key = key; Label = label; Hint = hint; Kind = kind; DefaultValue = defVal; Unit = unit; Min = min; Max = max; Group = group;
    SliderMin = double.IsNaN(sliderMin) ? min : sliderMin;
    SliderMax = double.IsNaN(sliderMax) ? max : sliderMax;
    SliderStep = double.IsNaN(sliderStep) ? (kind == ModFieldKind.Int ? 1 : 0.1) : sliderStep;
    FullWidth = fullWidth;
    Choices = choices;
   }
  }

  const string CubeUnifiedKey = "gameserver.inventory.unified";
  const string CubeStartKey = "gameserver.cube.starting_slots";
  const string CubeMaxKey = "gameserver.cube.max_slots";
  const int CubeMinSlots = 27;
  const int CubeStep = 9;
  const int CubeUnifiedDefaultStart = 189;
  const int CubeUnifiedMax = 288;
  const int CubeLegacyDefaultStart = 72;
  const int CubeLegacyMax = 126;
  const int CubeStandardMaxExpansions = 11; // 5 NPC + 4 ticket + 2 Asmo wired quests = +99

  sealed class CubeSliderUi {
   public Slider Slider;
   public TextBox Box;
   public TextBlock MinLabel;
   public TextBlock MaxLabel;
   public bool Syncing;
  }

  static bool IsCubeKey(string key) {
   return String.Equals(key, CubeUnifiedKey, StringComparison.OrdinalIgnoreCase)
    || String.Equals(key, CubeStartKey, StringComparison.OrdinalIgnoreCase)
    || String.Equals(key, CubeMaxKey, StringComparison.OrdinalIgnoreCase);
  }
  static bool IsCubeSlotKey(string key) {
   return String.Equals(key, CubeStartKey, StringComparison.OrdinalIgnoreCase)
    || String.Equals(key, CubeMaxKey, StringComparison.OrdinalIgnoreCase);
  }
  static int CubeCeiling(bool unified) { return unified ? CubeUnifiedMax : CubeLegacyMax; }
  static int CubeDefaultStart(bool unified) { return unified ? CubeUnifiedDefaultStart : CubeLegacyDefaultStart; }
  static int CubeDefaultForKey(string key, bool unified) {
   return String.Equals(key, CubeStartKey, StringComparison.OrdinalIgnoreCase) ? CubeDefaultStart(unified) : CubeCeiling(unified);
  }
  static int RoundToCubeStep(double value, int ceiling) {
   int snapped = (int)Math.Round(value / CubeStep) * CubeStep;
   return Math.Max(CubeMinSlots, Math.Min(ceiling, snapped));
  }

  static readonly string[] ModConfigCategories = { "Stores", "Rates", "Mods", "World", "QoL", "Ports" };

  static readonly ModFieldDef[] ModFields = {
   // STORES & ECONOMY
   new ModFieldDef("Stores", "gameserver.marketplace.shop.enable", "Black Cloud Shop", "Enable in-game Black Cloud shop (/shop).", ModFieldKind.Bool, "true", group: "Black Cloud Shop"),
   new ModFieldDef("Stores", "gameserver.marketplace.price_scale_percent", "Black Cloud Price %", "Price multiplier (100 = default; max 10000).", ModFieldKind.Int, "100", "%", 10, 10000, "Black Cloud Shop", 10, 1000, 10),

   new ModFieldDef("Stores", "gameserver.central.market.enable", "Central Market", "Enable account-wide Central Market window.", ModFieldKind.Bool, "true", group: "Central Market"),
   new ModFieldDef("Stores", "gameserver.central.market.price_scale_percent", "Central Market Price %", "Price multiplier on restart (max 10000).", ModFieldKind.Int, "100", "%", 10, 10000, "Central Market", 10, 1000, 10),
   new ModFieldDef("Stores", "gameserver.central.market.simulation.enabled", "Market Virtual Stock", "Simulate market supply and bids.", ModFieldKind.Bool, "true", group: "Central Market"),
   new ModFieldDef("Stores", "gameserver.central.market.simulation.enhanced_max_enchant", "Market Max +Enchant", "Max pre-enchanted stock (0 = none).", ModFieldKind.Int, "10", "+", 0, 20, "Central Market", 0, 20, 1),
   new ModFieldDef("Stores", "gameserver.central.market.online.enabled", "Cross-Repack Online Market", "Opt-in live Online listings alongside your local Offline market (restart required).", ModFieldKind.Bool, "false", group: "Central Market", fullWidth: true),

   new ModFieldDef("Stores", "gameserver.playerbots.merchants.enable", "Road Merchant Bots", "Travelling bot merchants open shops.", ModFieldKind.Bool, "true", group: "Road Merchant Bots"),
   new ModFieldDef("Stores", "gameserver.playerbots.merchants.price.scale_percent", "Road Merchant Price %", "Shop price multiplier (max 10000).", ModFieldKind.Int, "100", "%", 10, 10000, "Road Merchant Bots", 10, 1000, 10),
   new ModFieldDef("Stores", "gameserver.playerbots.merchants.allow_crafted_gear", "Merchant Crafted Gear", "Allow craftable weapons & armor in stalls.", ModFieldKind.Bool, "true", group: "Road Merchant Bots"),
   new ModFieldDef("Stores", "gameserver.playerbots.merchants.max_item_level", "Merchant Max Item Level", "Highest item level stocked (1-65).", ModFieldKind.Int, "65", "lvl", 1, 65, "Road Merchant Bots", 1, 65, 1),

   new ModFieldDef("Stores", "gameserver.prices.vendor.buymod", "NPC Vendor Buy %", "NPC shop prices (100 = retail; max 1000).", ModFieldKind.Int, "100", "%", 10, 1000, "NPC Vendors & Broker", 10, 500, 5),
   new ModFieldDef("Stores", "gameserver.prices.vendor.sellmod", "NPC Vendor Sell %", "Loot sell payout % (20 = retail).", ModFieldKind.Int, "20", "%", 1, 200, "NPC Vendors & Broker", 1, 200, 1),
   new ModFieldDef("Stores", "gameserver.broker.enabled", "Classic NPC Broker", "Use native Broker instead of Central Market.", ModFieldKind.Bool, "false", group: "NPC Vendors & Broker"),
   new ModFieldDef("Stores", "gameserver.limits.enable", "Daily Vendor Sell Cap", "Enforce retail daily Kinah sell limit.", ModFieldKind.Bool, "false", group: "NPC Vendors & Broker"),

   // RATES & DROPS
   new ModFieldDef("Rates", "gameserver.rates.xp.solo", "Solo PvE XP", "Reg, Prem (drag sets both; max 100).", ModFieldKind.Rate, "1.0, 2.0", "x", 0.1, 100, "Experience & Quest Rewards", 0.1, 20, 0.1),
   new ModFieldDef("Rates", "gameserver.rates.xp.group", "Group PvE XP", "Party/alliance XP (drag sets both).", ModFieldKind.Rate, "1.0, 2.0", "x", 0.1, 100, "Experience & Quest Rewards", 0.1, 20, 0.1),
   new ModFieldDef("Rates", "gameserver.rates.xp.quest", "Quest XP", "Quest completion XP (drag sets both).", ModFieldKind.Rate, "1.0, 2.0", "x", 0.1, 100, "Experience & Quest Rewards", 0.1, 20, 0.1),
   new ModFieldDef("Rates", "gameserver.rates.kinah.quest", "Quest Kinah Rate", "Quest Kinah (1.0 = retail; drag both).", ModFieldKind.Rate, "5.0, 5.0", "x", 0.1, 100, "Experience & Quest Rewards", 0.1, 20, 0.1),

   new ModFieldDef("Rates", "gameserver.rates.drop", "Monster Drop Rate", "Global loot drop multiplier.", ModFieldKind.Rate, "1.0, 2.0", "x", 0.1, 100, "Loot & Drops", 0.1, 20, 0.1),
   new ModFieldDef("Rates", "gameserver.drop.quest_item_count", "Quest Drop Count", "Quest items per drop (1 = retail).", ModFieldKind.Int, "2", "qty", 1, 20, "Loot & Drops", 1, 20, 1),
   new ModFieldDef("Rates", "gameserver.drop.level_diff_reduction.enable", "Level-Gap Drop Penalty", "Reduce drops on low-level mobs (off = full drops at 65).", ModFieldKind.Bool, "true", group: "Loot & Drops", fullWidth: true),

   new ModFieldDef("Rates", "gameserver.rates.gathering.count", "Gathering Yield", "Items per node (1.0 = retail).", ModFieldKind.Rate, "3.0, 3.0", "x", 0.1, 50, "Gathering & Crafting", 0.5, 20, 0.5),
   new ModFieldDef("Rates", "gameserver.rates.skill_xp.gathering", "Gathering Skill XP", "Essence/Aethertapping skill-up speed.", ModFieldKind.Rate, "3.0, 3.0", "x", 0.1, 100, "Gathering & Crafting", 0.1, 20, 0.1),
   new ModFieldDef("Rates", "gameserver.rates.skill_xp.crafting", "Crafting Skill XP", "Crafting profession skill-up speed (drag sets both; type 'reg, prem' to split).", ModFieldKind.Rate, "1.0, 2.0", "x", 0.1, 100, "Gathering & Crafting", 0.1, 20, 0.1, fullWidth: true),

   new ModFieldDef("Rates", "gameserver.rates.ap.pvp.gain", "PvP AP Gain", "Abyss Points from PvP (drag both).", ModFieldKind.Rate, "1.0, 2.0", "x", 0.1, 100, "AP & Divine Power (DP)", 0.1, 20, 0.1),
   new ModFieldDef("Rates", "gameserver.rates.dp.pve", "PvE DP Gain", "DP from monsters (1.0 = retail).", ModFieldKind.Rate, "30.0, 30.0", "x", 0.1, 100, "AP & Divine Power (DP)", 0.5, 100, 0.5),
   new ModFieldDef("Rates", "gameserver.dp.pve.in_combat", "In-Combat PvE DP", "Grant DP on each damaging hit during combat (off = retail kill-only DP).", ModFieldKind.Bool, "false", group: "AP & Divine Power (DP)", fullWidth: true),
   new ModFieldDef("Rates", "gameserver.dp.pve.in_combat.multiplier", "In-Combat DP Mult", "All mobs (1.0 = kill DP per HP bar).", ModFieldKind.Decimal, "1.0", "x", 0.1, 20.0, "AP & Divine Power (DP)", 0.1, 20.0, 0.1),
   new ModFieldDef("Rates", "gameserver.dp.pve.in_combat.boss_multiplier", "In-Combat Boss DP Mult", "Extra for Elite/Hero/Legendary mobs.", ModFieldKind.Decimal, "1.0", "x", 0.1, 20.0, "AP & Divine Power (DP)", 0.1, 20.0, 0.1),

   new ModFieldDef("Rates", "gameserver.rates.enchantment_stone.base_chances", "Enchant Base Chance %", "Base success % (65 = retail).", ModFieldKind.Rate, "80.0, 80.0", "%", 1, 100, "Enhancement Chances", 1, 100, 1),
   new ModFieldDef("Rates", "gameserver.rates.manastone_chances", "Manastone Chance %", "Base socketing % (75 = retail).", ModFieldKind.Rate, "75.0, 75.0", "%", 1, 100, "Enhancement Chances", 1, 100, 1),

   // MODS & BOTS
   new ModFieldDef("Mods", "gameserver.playerbots.enable", "Playerbots Master", "Enable companions and world bots.", ModFieldKind.Bool, "true", group: "World Bot Population"),
   new ModFieldDef("Mods", "gameserver.playerbots.world.enable", "Independent World Bots", "Autonomous questing and fighting bots.", ModFieldKind.Bool, "true", group: "World Bot Population"),
   new ModFieldDef("Mods", "gameserver.playerbots.population.min", "World Bot Target Min", "Minimum active bots (max 3000).", ModFieldKind.Int, "500", "bots", 0, 3000, "World Bot Population", 0, 1000, 10),
   new ModFieldDef("Mods", "gameserver.playerbots.population.max", "World Bot Target Max", "Maximum active bots (max 3000).", ModFieldKind.Int, "500", "bots", 0, 3000, "World Bot Population", 0, 1000, 10),

   new ModFieldDef("Mods", "gameserver.playerbots.wardens.enable", "Road Wardens", "Road aid, escorts, and bounties.", ModFieldKind.Bool, "true", group: "Bot Careers & PvP"),
   new ModFieldDef("Mods", "gameserver.playerbots.economy.enable", "Bot Autonomous Economy", "Market trading, crafting, and goals.", ModFieldKind.Bool, "true", group: "Bot Careers & PvP"),
   new ModFieldDef("Mods", "gameserver.playerbots.enhance.enabled", "Bot Auto-Enhance", "Bots enchant & socket own gear.", ModFieldKind.Bool, "true", group: "Bot Careers & PvP"),
   new ModFieldDef("Mods", "gameserver.playerbots.pvp.enable", "Bot PvP & Faction Fights", "Bots fight hostile players & bots.", ModFieldKind.Bool, "true", group: "Bot Careers & PvP"),
   new ModFieldDef("Mods", "gameserver.playerbots.pvp.count_like_players", "Bots Count as Players in PvP", "Bots grant AP, DP, XP, Abyss kills & bounties.", ModFieldKind.Bool, "true", group: "Bot Careers & PvP"),
   new ModFieldDef("Mods", "gameserver.playerbots.pvp.kill_quests", "Bot Kills Count for Kill Quests", "Count bot PvP kills toward kill quests.", ModFieldKind.Bool, "true", group: "Bot Careers & PvP"),
   new ModFieldDef("Mods", "gameserver.playerbots.pvp.rifts.enable", "Bot Rift Invasions", "Bots cross rifts into enemy zones.", ModFieldKind.Bool, "true", group: "Bot Careers & PvP"),
   new ModFieldDef("Mods", "gameserver.playerbots.pvp.duels.enable", "Bot Duels", "Bots answer and offer duels.", ModFieldKind.Bool, "true", group: "Bot Careers & PvP"),
   new ModFieldDef("Mods", "gameserver.playerbots.pvp.level_ranks.enable", "Varied Bot Abyss Ranks", "Seed world bots across the human Abyss ladder.", ModFieldKind.Bool, "true", group: "Bot Careers & PvP"),
   new ModFieldDef("Mods", "gameserver.playerbots.pvp.level_ranks.max_rank", "Max Seeded Bot Rank", "Highest Abyss rank seeded onto new world bots.", ModFieldKind.Dropdown, "SUPREME_COMMANDER", group: "Bot Careers & PvP", fullWidth: true, choices: new[] { "GRADE1_SOLDIER", "STAR1_OFFICER", "STAR2_OFFICER", "STAR3_OFFICER", "STAR4_OFFICER", "STAR5_OFFICER", "GENERAL", "GREAT_GENERAL", "COMMANDER", "SUPREME_COMMANDER" }),

   new ModFieldDef("Mods", "gameserver.dynamicevents.enable", "Dynamic World Events", "Road Warden event chains across Atreia.", ModFieldKind.Bool, "true", group: "World Events & Season Pass"),
   new ModFieldDef("Mods", "gameserver.dynamicevents.meta.enable", "Zone World Boss Metas", "Zone assaults ending in World Bosses.", ModFieldKind.Bool, "true", group: "World Events & Season Pass"),
   new ModFieldDef("Mods", "gameserver.seasonpass.enable", "Season Pass (Daeva Pass)", "Enable Season Pass missions, tracks and rewards.", ModFieldKind.Bool, "true", group: "World Events & Season Pass", fullWidth: true),
   new ModFieldDef("Mods", "gameserver.seasonpass.price_scale_percent", "Season Pass Price %", "Upgrade Kinah cost % (max 10000).", ModFieldKind.Int, "100", "%", 10, 10000, "World Events & Season Pass", 10, 1000, 10),
   new ModFieldDef("Mods", "gameserver.seasonpass.xp_rate", "Season Pass XP Rate", "Mission XP multiplier (1.0 = default).", ModFieldKind.Decimal, "1.0", "x", 0.1, 10.0, "World Events & Season Pass", 0.1, 10.0, 0.1),

   new ModFieldDef("Mods", "gameserver.wardrobe.enable", "Account Wardrobe", "Account-wide skin & dye collection.", ModFieldKind.Bool, "true", group: "Account & Content Features"),
   new ModFieldDef("Mods", "gameserver.boons.enable", "Aetherfall Boons & Fame", "Account Fame passives & stipends.", ModFieldKind.Bool, "true", group: "Account & Content Features"),
   new ModFieldDef("Mods", "gameserver.html.codex.enabled", "Loot & Drop Codex", "In-game drop encyclopedia (/codex).", ModFieldKind.Bool, "true", group: "Account & Content Features"),
   new ModFieldDef("Mods", "gameserver.poeta.journey.enable", "Poeta Journey Intro", "Optional level-10 Sanctum intro.", ModFieldKind.Bool, "true", group: "Account & Content Features"),
   new ModFieldDef("Mods", "gameserver.custom.aion2_skills.enable", "Aion 2 Custom Skills", "Enable custom Aion 2 skills (5000..6655). Requires restart.", ModFieldKind.Bool, "false", group: "Account & Content Features", fullWidth: true),

   // WORLD & INSTANCES
   new ModFieldDef("World", "gameserver.mob.scaling.enable", "Open-World Mob Scaling", "Master switch for open-world mob scaling (event/meta bosses use their own scalers).", ModFieldKind.Bool, "true", group: "Open-World Mob Scaling (Master)"),
   new ModFieldDef("World", "gameserver.mob.scaling.group.enable", "World Group Scaling (All)", "Master switch for party/alliance scaling across enabled open-world tiers.", ModFieldKind.Bool, "true", group: "Open-World Mob Scaling (Master)"),

   new ModFieldDef("World", "gameserver.mob.scaling.normal.enable", "Normal & Junk Scaling", "Enable scaling for JUNK and NORMAL mobs.", ModFieldKind.Bool, "true", group: "Open-World: Normal & Junk Mobs"),
   new ModFieldDef("World", "gameserver.mob.scaling.normal.group.enable", "Normal Group Scaling", "Scale JUNK/NORMAL mobs for nearby parties.", ModFieldKind.Bool, "true", group: "Open-World: Normal & Junk Mobs"),
   new ModFieldDef("World", "gameserver.mob.scaling.normal.hp_multiplier", "Normal HP Mult", "Baseline HP multiplier (max 30).", ModFieldKind.Decimal, "2.0", "x", 0.1, 30.0, "Open-World: Normal & Junk Mobs", 0.1, 10.0, 0.1),
   new ModFieldDef("World", "gameserver.mob.scaling.normal.damage_multiplier", "Normal DMG Mult", "Baseline damage multiplier (max 4).", ModFieldKind.Decimal, "1.25", "x", 0.1, 4.0, "Open-World: Normal & Junk Mobs", 0.1, 4.0, 0.1),

   new ModFieldDef("World", "gameserver.mob.scaling.elite.enable", "Elite Scaling", "Enable scaling for ELITE mobs.", ModFieldKind.Bool, "true", group: "Open-World: Elite Mobs"),
   new ModFieldDef("World", "gameserver.mob.scaling.elite.group.enable", "Elite Group Scaling", "Scale ELITE mobs for nearby parties.", ModFieldKind.Bool, "true", group: "Open-World: Elite Mobs"),
   new ModFieldDef("World", "gameserver.mob.scaling.elite.hp_multiplier", "Elite HP Mult", "Baseline HP multiplier (max 30).", ModFieldKind.Decimal, "2.0", "x", 0.1, 30.0, "Open-World: Elite Mobs", 0.1, 10.0, 0.1),
   new ModFieldDef("World", "gameserver.mob.scaling.elite.damage_multiplier", "Elite DMG Mult", "Baseline damage multiplier (max 4).", ModFieldKind.Decimal, "1.25", "x", 0.1, 4.0, "Open-World: Elite Mobs", 0.1, 4.0, 0.1),

   new ModFieldDef("World", "gameserver.mob.scaling.hero.enable", "Hero Scaling", "Enable scaling for open-world HERO bosses.", ModFieldKind.Bool, "false", group: "Open-World: Hero Bosses"),
   new ModFieldDef("World", "gameserver.mob.scaling.hero.group.enable", "Hero Group Scaling", "Scale open-world HERO bosses for parties.", ModFieldKind.Bool, "false", group: "Open-World: Hero Bosses"),
   new ModFieldDef("World", "gameserver.mob.scaling.hero.hp_multiplier", "Hero HP Mult", "Baseline HP multiplier (max 30).", ModFieldKind.Decimal, "1.0", "x", 0.1, 30.0, "Open-World: Hero Bosses", 0.1, 10.0, 0.1),
   new ModFieldDef("World", "gameserver.mob.scaling.hero.damage_multiplier", "Hero DMG Mult", "Baseline damage multiplier (max 4).", ModFieldKind.Decimal, "1.0", "x", 0.1, 4.0, "Open-World: Hero Bosses", 0.1, 4.0, 0.1),

   new ModFieldDef("World", "gameserver.mob.scaling.legendary.enable", "Legendary Scaling", "Enable scaling for open-world LEGENDARY bosses.", ModFieldKind.Bool, "false", group: "Open-World: Legendary Bosses"),
   new ModFieldDef("World", "gameserver.mob.scaling.legendary.group.enable", "Legendary Group Scaling", "Scale open-world LEGENDARY bosses for parties.", ModFieldKind.Bool, "false", group: "Open-World: Legendary Bosses"),
   new ModFieldDef("World", "gameserver.mob.scaling.legendary.hp_multiplier", "Legendary HP Mult", "Baseline HP multiplier (max 30).", ModFieldKind.Decimal, "1.0", "x", 0.1, 30.0, "Open-World: Legendary Bosses", 0.1, 10.0, 0.1),
   new ModFieldDef("World", "gameserver.mob.scaling.legendary.damage_multiplier", "Legendary DMG Mult", "Baseline damage multiplier (max 4).", ModFieldKind.Decimal, "1.0", "x", 0.1, 4.0, "Open-World: Legendary Bosses", 0.1, 4.0, 0.1),

   new ModFieldDef("World", "gameserver.dynamicevents.boss.scaling.enable", "Event Boss Scaling", "Standalone scaling for Road Warden chain bosses (exempt from World Mob Scaling).", ModFieldKind.Bool, "true", group: "Event & World Boss Scaling", fullWidth: true),
   new ModFieldDef("World", "gameserver.dynamicevents.boss.hp_multiplier", "Event Boss HP Mult", "Base HP multiplier for chain bosses (max 30).", ModFieldKind.Decimal, "1.0", "x", 0.1, 30.0, "Event & World Boss Scaling", 0.1, 10.0, 0.1),
   new ModFieldDef("World", "gameserver.dynamicevents.boss.damage_multiplier", "Event Boss DMG Mult", "Base damage multiplier for chain bosses (max 6).", ModFieldKind.Decimal, "1.0", "x", 0.1, 6.0, "Event & World Boss Scaling", 0.1, 4.0, 0.1),
   new ModFieldDef("World", "gameserver.dynamicevents.boss_hp_per_participant_percent", "Event Boss HP % / Player", "Extra HP % per participant beyond 1.", ModFieldKind.Int, "35", "%", 0, 500, "Event & World Boss Scaling", 0, 200, 5),
   new ModFieldDef("World", "gameserver.dynamicevents.boss_hp_max_percent", "Event Boss Max HP %", "Cap on participant HP scaling (100 = 1x).", ModFieldKind.Int, "500", "%", 100, 3000, "Event & World Boss Scaling", 100, 1000, 25),
   new ModFieldDef("World", "gameserver.dynamicevents.meta.boss.scaling.enable", "World Boss Scaling", "Standalone scaling for Zone Meta World Bosses (exempt from World Mob Scaling).", ModFieldKind.Bool, "true", group: "Event & World Boss Scaling", fullWidth: true),
   new ModFieldDef("World", "gameserver.dynamicevents.meta.boss.hp_multiplier", "World Boss HP Mult", "Base HP multiplier for Zone Meta bosses (max 30).", ModFieldKind.Decimal, "1.0", "x", 0.1, 30.0, "Event & World Boss Scaling", 0.1, 10.0, 0.1),
   new ModFieldDef("World", "gameserver.dynamicevents.meta.boss.damage_multiplier", "World Boss DMG Mult", "Base damage multiplier for Zone Meta bosses (max 6).", ModFieldKind.Decimal, "1.0", "x", 0.1, 6.0, "Event & World Boss Scaling", 0.1, 4.0, 0.1),
   new ModFieldDef("World", "gameserver.dynamicevents.meta.boss.hp_per_participant_percent", "World Boss HP % / Player", "Rate for Zone Meta participant scaling.", ModFieldKind.Int, "35", "%", 0, 500, "Event & World Boss Scaling", 0, 200, 5),
   new ModFieldDef("World", "gameserver.dynamicevents.meta.boss.hp_max_percent", "World Boss Max HP %", "Cap on Zone Meta participant scaling (100 = 1x).", ModFieldKind.Int, "500", "%", 100, 3000, "Event & World Boss Scaling", 100, 1000, 25),

   new ModFieldDef("World", "gameserver.instance.difficulty.hp_multiplier", "Dungeon HP Multiplier", "Elite/boss HP (1.0 = native).", ModFieldKind.Decimal, "3.0", "x", 0.1, 10.0, "Dungeons & Instances", 0.1, 10.0, 0.1),
   new ModFieldDef("World", "gameserver.instance.difficulty.damage_multiplier", "Dungeon DMG Multiplier", "Elite/boss attack (1.0 = native).", ModFieldKind.Decimal, "1.5", "x", 0.1, 10.0, "Dungeons & Instances", 0.1, 10.0, 0.1),
   new ModFieldDef("World", "gameserver.instance.scaling.enable", "Dungeon Party Downscaling", "Lower stats for smaller groups.", ModFieldKind.Bool, "false", group: "Dungeons & Instances"),
   new ModFieldDef("World", "gameserver.instance.entry_limits.enable", "Dungeon Entry Lockouts", "Enforce retail entry counts.", ModFieldKind.Bool, "false", group: "Dungeons & Instances"),
   new ModFieldDef("World", "gameserver.instance.cooldown_rate", "Dungeon Cooldown Divisor", "0 = no cooldown, 1 = retail, 2 = half (type up to 100).", ModFieldKind.Int, "0", "", 0, 100, "Dungeons & Instances", 0, 10, 1, fullWidth: true),
   new ModFieldDef("World", "gameserver.instance.xp_multiplier", "Dungeon XP Multiplier", "XP inside instances (0 = disable, 1.0 = normal; type up to 100).", ModFieldKind.Decimal, "1.0", "x", 0.0, 100.0, "Dungeons & Instances", 0.0, 10.0, 0.1, fullWidth: true),

   new ModFieldDef("World", "gameserver.dynamicevents.trigger_chance_percent", "Event Trigger Chance %", "Road Warden start chance (0-100).", ModFieldKind.Int, "60", "%", 0, 100, "Dynamic Events & Rifts", 0, 100, 1),
   new ModFieldDef("World", "gameserver.dynamicevents.ambient_interval_minutes", "Ambient Event Minutes", "Minutes per map (0 = off; max 1440).", ModFieldKind.Int, "6", "min", 0, 1440, "Dynamic Events & Rifts", 0, 120, 1),
   new ModFieldDef("World", "gameserver.pvp.arenas.open_24_7", "PvP Arenas 24/7", "Keep Solo/Chaos/Harmony/Glory arenas open 24/7 (Dredgion/BGs unchanged).", ModFieldKind.Bool, "true", group: "Dynamic Events & Rifts", fullWidth: true),
   new ModFieldDef("World", "gameserver.rift.enable", "Faction Rifts", "Enable cross-faction invasion rifts.", ModFieldKind.Bool, "true", group: "Dynamic Events & Rifts"),
   new ModFieldDef("World", "gameserver.rift.always_open", "Rifts Always Open (24/7)", "Open rifts on boot & keep non-guard rifts open.", ModFieldKind.Bool, "true", group: "Dynamic Events & Rifts"),
   new ModFieldDef("World", "gameserver.rift.unlimited_entries", "Unlimited Rift Entries", "Remove per-rift player capacity cap.", ModFieldKind.Bool, "false", group: "Dynamic Events & Rifts", fullWidth: true),
   new ModFieldDef("World", "gameserver.rift.duration", "Rift Duration (h)", "Scheduled rift duration multiplier (hours).", ModFieldKind.Int, "1", "h", 1, 24, "Dynamic Events & Rifts", 1, 12, 1),
   new ModFieldDef("World", "gameserver.rift.max_open_per_map", "Max Open Rifts / Map", "0 = open all rifts; 1-10 caps per map.", ModFieldKind.Int, "0", "", 0, 10, "Dynamic Events & Rifts", 0, 10, 1),
   new ModFieldDef("World", "gameserver.rift.reopen_minutes", "Rift Reopen Check (min)", "Interval to replace depleted 24/7 rifts.", ModFieldKind.Int, "5", "min", 1, 120, "Dynamic Events & Rifts", 1, 60, 1, fullWidth: true),

   new ModFieldDef("World", "gameserver.siege.enable", "Fortress & Artifact Sieges", "Master toggle for fortress and artifact sieges.", ModFieldKind.Bool, "true", group: "Sieges & Fortresses", fullWidth: true),
   new ModFieldDef("World", "gameserver.siege.daily.enable", "Daily Fortress Schedule", "Override non-Panesterra fortress crons daily.", ModFieldKind.Bool, "false", group: "Sieges & Fortresses"),
   new ModFieldDef("World", "gameserver.siege.daily.hours", "Daily Fortress Hours", "Comma-separated hours 0-23 (e.g. 19 or 12,19).", ModFieldKind.Text, "19", group: "Sieges & Fortresses"),
   new ModFieldDef("World", "gameserver.siege.dynamic.enable", "Dynamic GW2-Style Fortresses", "Unlock fortresses by holding linked camps/artifacts.", ModFieldKind.Bool, "false", group: "Sieges & Fortresses", fullWidth: true),
   new ModFieldDef("World", "gameserver.siege.dynamic.hold_minutes", "Dynamic Hold Time (min)", "Minutes linked camps must be held to unlock.", ModFieldKind.Int, "30", "min", 1, 240, "Sieges & Fortresses", 1, 120, 1),
   new ModFieldDef("World", "gameserver.siege.dynamic.cooldown_minutes", "Dynamic Unlock Cooldown (min)", "Cooldown between dynamic fortress unlocks.", ModFieldKind.Int, "120", "min", 1, 720, "Sieges & Fortresses", 10, 360, 5),
   new ModFieldDef("World", "gameserver.siege.dynamic.min_camp_ratio_percent", "Dynamic Required Camps %", "Linked artifacts/bases needed to start hold timer.", ModFieldKind.Int, "100", "%", 1, 100, "Sieges & Fortresses", 1, 100, 1, fullWidth: true),

   new ModFieldDef("World", "gameserver.cp.bounty.enable", "Rift-Slayer Bounty Marks", "Mark active Conquerors on maps with AP bounties.", ModFieldKind.Bool, "true", group: "Rift-Slayer Bounty", fullWidth: true),
   new ModFieldDef("World", "gameserver.cp.bounty.min_rank", "Min Bounty Conqueror Rank", "Minimum Conqueror rank (1-3) for marks & bonus.", ModFieldKind.Int, "1", "rk", 1, 3, "Rift-Slayer Bounty", 1, 3, 1),
   new ModFieldDef("World", "gameserver.cp.bounty.map_refresh_seconds", "Bounty Map Refresh (s)", "Map mark period; <=8s keeps 10s icons lit (restart to apply).", ModFieldKind.Int, "8", "s", 5, 300, "Rift-Slayer Bounty", 5, 60, 1),
   new ModFieldDef("World", "gameserver.cp.bounty.bot_alert_radius", "Bounty Bot Alert Radius (m)", "Distance homeland bots seek marked Conquerors.", ModFieldKind.Int, "1500", "m", 100, 5000, "Rift-Slayer Bounty", 100, 3000, 100),
   new ModFieldDef("World", "gameserver.cp.bounty.bot_max_hunters", "Max Bounty Bot Hunters", "Max bots hunting a marked Conqueror at once.", ModFieldKind.Int, "4", "", 0, 24, "Rift-Slayer Bounty", 0, 12, 1),
   new ModFieldDef("World", "gameserver.cp.bounty.ap_bonus_percent", "Bounty AP Bonus %", "Extra AP % for killing a marked Conqueror.", ModFieldKind.Int, "100", "%", 0, 500, "Rift-Slayer Bounty", 0, 300, 10, fullWidth: true),

   // SOLO & QOL
   new ModFieldDef("QoL", CubeUnifiedKey, "Unified Inventory", "Single scrolling cube (on: 288 max · off: Legacy 126 max).", ModFieldKind.Bool, "true", group: "Cube & Inventory", fullWidth: true),
   new ModFieldDef("QoL", CubeStartKey, "Starting Cube Slots", "Unlocked at creation/login (step 9; 0 = mode default).", ModFieldKind.Int, "0", "slots", CubeMinSlots, CubeUnifiedMax, "Cube & Inventory", CubeMinSlots, CubeUnifiedMax, CubeStep),
   new ModFieldDef("QoL", CubeMaxKey, "Maximum Allowed Slots", "Cap for expansions (step 9; 0 = mode max).", ModFieldKind.Int, "0", "slots", CubeMinSlots, CubeUnifiedMax, "Cube & Inventory", CubeMinSlots, CubeUnifiedMax, CubeStep),

   new ModFieldDef("QoL", "gameserver.administration.flight.free_fly", "Free Flight Everywhere", "Fly anywhere (off = retail zones).", ModFieldKind.GateZeroOne, "0", group: "Flight"),
   new ModFieldDef("QoL", "gameserver.administration.flight.unlimited_time", "Unlimited Flight Time", "Timer never drains (off = retail).", ModFieldKind.GateZeroOne, "0", group: "Flight"),
   new ModFieldDef("QoL", "gameserver.base.flytime", "Base Flight Time", "Default flight duration in seconds (60 = retail; type up to 3600).", ModFieldKind.Int, "300", "s", 10, 3600, "Flight", 10, 600, 10, fullWidth: true),

   new ModFieldDef("QoL", "gameserver.instances.group.requirement", "Solo-Enter Group Dungeons", "Enter group dungeons without party.", ModFieldKind.GateZeroTen, "0", group: "Dungeon Entry Shortcuts"),
   new ModFieldDef("QoL", "gameserver.instances.quest.requirement", "Skip Dungeon Entry Quests", "No attunement quest required.", ModFieldKind.GateZeroTen, "0", group: "Dungeon Entry Shortcuts"),
   new ModFieldDef("QoL", "gameserver.instances.cooldown", "Reduced Dungeon Cooldowns", "Membership cooldown cut for all.", ModFieldKind.GateZeroTen, "0", group: "Dungeon Entry Shortcuts"),
   new ModFieldDef("QoL", "gameserver.quest.stigma.slot", "Free Stigma Slot Unlocks", "No stigma slot quests required.", ModFieldKind.GateZeroTen, "0", group: "Dungeon Entry Shortcuts"),

   new ModFieldDef("QoL", "gameserver.soulsickness.disable", "Disable Soul Sickness", "No death debuff (off = retail).", ModFieldKind.GateZeroTen, "0", group: "Gameplay, Crafting & Interface"),
   new ModFieldDef("QoL", "gameserver.skill.chain.disable_triggerrate", "100% Chain Skill Trigger", "Guarantee chain triggers (off = retail).", ModFieldKind.Bool, "true", group: "Gameplay, Crafting & Interface"),
   new ModFieldDef("QoL", "gameserver.items.ignore_potions_at_full_health", "Protect Potions at Full HP", "Skip HP/MP potions when already full.", ModFieldKind.Bool, "false", group: "Gameplay, Crafting & Interface"),
   new ModFieldDef("QoL", "gameserver.items.cancel_use_on_target_change", "Cancel Item Use on Retarget", "Retargeting cancels item/mount cast.", ModFieldKind.Bool, "true", group: "Gameplay, Crafting & Interface"),
   new ModFieldDef("QoL", "gameserver.craft.max.expert.skills", "Max Expert Crafts", "Per character (2 = retail).", ModFieldKind.Int, "2", "", 1, 7, "Gameplay, Crafting & Interface", 1, 7, 1),
   new ModFieldDef("QoL", "gameserver.craft.max.master.skills", "Max Master Crafts", "Per character (1 = retail).", ModFieldKind.Int, "1", "", 1, 7, "Gameplay, Crafting & Interface", 1, 7, 1),
   new ModFieldDef("QoL", "gameserver.hotspot.teleport.cast_time_millis", "Statue Teleport Cast", "Cast duration (type 1-10000).", ModFieldKind.Int, "1000", "ms", 1, 10000, "Gameplay, Crafting & Interface", 100, 5000, 100),
   new ModFieldDef("QoL", "gameserver.html.window.text.scale", "Web Window Font Scale %", "In-game web UI text (100 = default).", ModFieldKind.Int, "100", "%", 0, 200, "Gameplay, Crafting & Interface", 50, 200, 5),

   new ModFieldDef("QoL", "gameserver.weapon.plus_fx.enable", "Weapon +X Enhancement Auras", "Additive +3..+20 weapon auras & tooltip tier text (client toggles: Mods/AetherfallUI/weapon-plus-fx.cfg).", ModFieldKind.Bool, "true", group: "Weapon Enhancement Visual FX", fullWidth: true),

   new ModFieldDef("QoL", "gameserver.housing.pay.enable", "House Rent Enabled", "Charge recurring house maintenance rent (off = free).", ModFieldKind.Bool, "true", group: "Housing & Rent"),
   new ModFieldDef("QoL", "gameserver.housing.pay.period", "House Rent Schedule", "Weekly (Mon 00:00) or Monthly (1st 00:00).", ModFieldKind.Choice, "WEEKLY", group: "Housing & Rent", choices: new[] { "WEEKLY", "MONTHLY" }),
   new ModFieldDef("QoL", "gameserver.housing.pay.grace_days", "Overdue Grace Period", "Days past due before an unpaid house is auctioned (14 = retail).", ModFieldKind.Int, "14", "days", 1, 180, "Housing & Rent", 1, 60, 1, fullWidth: true),
  };

  static readonly Dictionary<string, Dictionary<string, string>> ModPresets = new Dictionary<string, Dictionary<string, string>>(StringComparer.OrdinalIgnoreCase) {
   { "Vanilla+", new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase) {
    { "gameserver.marketplace.shop.enable", "true" },
    { "gameserver.marketplace.price_scale_percent", "300" },
    { "gameserver.central.market.enable", "true" },
    { "gameserver.central.market.price_scale_percent", "200" },
    { "gameserver.central.market.simulation.enabled", "false" },
    { "gameserver.central.market.simulation.enhanced_max_enchant", "0" },
    { "gameserver.playerbots.merchants.enable", "true" },
    { "gameserver.playerbots.merchants.price.scale_percent", "300" },
    { "gameserver.playerbots.merchants.max_item_level", "55" },
    { "gameserver.playerbots.merchants.allow_crafted_gear", "false" },
    { "gameserver.prices.vendor.buymod", "100" },
    { "gameserver.prices.vendor.sellmod", "20" },
    { "gameserver.limits.enable", "true" },
    { "gameserver.rates.xp.solo", "1.0, 1.0" },
    { "gameserver.rates.xp.group", "1.0, 1.0" },
    { "gameserver.rates.xp.quest", "1.0, 1.0" },
    { "gameserver.rates.drop", "1.0, 1.0" },
    { "gameserver.drop.quest_item_count", "1" },
    { "gameserver.drop.level_diff_reduction.enable", "true" },
    { "gameserver.rates.kinah.quest", "1.0, 1.0" },
    { "gameserver.rates.gathering.count", "1.0, 1.0" },
    { "gameserver.rates.skill_xp.gathering", "1.0, 1.0" },
    { "gameserver.rates.skill_xp.crafting", "1.0, 1.0" },
    { "gameserver.rates.ap.pvp.gain", "1.0, 1.0" },
    { "gameserver.rates.dp.pve", "1.0, 1.0" },
    { "gameserver.dp.pve.in_combat", "false" },
    { "gameserver.rates.enchantment_stone.base_chances", "65.0, 65.0" },
    { "gameserver.rates.manastone_chances", "75.0, 75.0" },
    { "gameserver.seasonpass.price_scale_percent", "300" },
    { "gameserver.seasonpass.xp_rate", "0.75" },
    { "gameserver.mob.scaling.enable", "false" },
    { "gameserver.instance.difficulty.hp_multiplier", "1.0" },
    { "gameserver.instance.difficulty.damage_multiplier", "1.0" },
    { "gameserver.instance.entry_limits.enable", "true" },
    { "gameserver.instance.cooldown_rate", "1" },
    { "gameserver.administration.flight.free_fly", "1" },
    { "gameserver.administration.flight.unlimited_time", "1" },
    { "gameserver.base.flytime", "60" },
    { "gameserver.soulsickness.disable", "10" },
    { "gameserver.skill.chain.disable_triggerrate", "false" },
    { "gameserver.instances.group.requirement", "10" },
    { "gameserver.instances.quest.requirement", "10" },
    { "gameserver.instances.cooldown", "10" },
    { "gameserver.quest.stigma.slot", "10" },
   } },
   { "Hardcore", new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase) {
    { "gameserver.marketplace.shop.enable", "false" },
    { "gameserver.central.market.enable", "true" },
    { "gameserver.central.market.price_scale_percent", "300" },
    { "gameserver.central.market.simulation.enabled", "false" },
    { "gameserver.central.market.simulation.enhanced_max_enchant", "0" },
    { "gameserver.playerbots.merchants.enable", "false" },
    { "gameserver.playerbots.merchants.price.scale_percent", "500" },
    { "gameserver.playerbots.merchants.max_item_level", "50" },
    { "gameserver.playerbots.merchants.allow_crafted_gear", "false" },
    { "gameserver.prices.vendor.buymod", "125" },
    { "gameserver.prices.vendor.sellmod", "15" },
    { "gameserver.limits.enable", "true" },
    { "gameserver.rates.xp.solo", "1.0, 1.0" },
    { "gameserver.rates.xp.group", "1.0, 1.0" },
    { "gameserver.rates.xp.quest", "1.0, 1.0" },
    { "gameserver.rates.drop", "1.0, 1.0" },
    { "gameserver.drop.quest_item_count", "1" },
    { "gameserver.drop.level_diff_reduction.enable", "true" },
    { "gameserver.rates.kinah.quest", "1.0, 1.0" },
    { "gameserver.rates.gathering.count", "1.0, 1.0" },
    { "gameserver.rates.skill_xp.gathering", "1.0, 1.0" },
    { "gameserver.rates.skill_xp.crafting", "1.0, 1.0" },
    { "gameserver.rates.ap.pvp.gain", "1.0, 1.0" },
    { "gameserver.rates.dp.pve", "1.0, 1.0" },
    { "gameserver.dp.pve.in_combat", "false" },
    { "gameserver.rates.enchantment_stone.base_chances", "65.0, 65.0" },
    { "gameserver.rates.manastone_chances", "75.0, 75.0" },
    { "gameserver.seasonpass.enable", "false" },
    { "gameserver.boons.enable", "false" },
    { "gameserver.mob.scaling.enable", "true" },
    { "gameserver.mob.scaling.group.enable", "true" },
    { "gameserver.mob.scaling.normal.enable", "true" },
    { "gameserver.mob.scaling.normal.group.enable", "true" },
    { "gameserver.mob.scaling.normal.hp_multiplier", "2.0" },
    { "gameserver.mob.scaling.normal.damage_multiplier", "1.25" },
    { "gameserver.mob.scaling.elite.enable", "true" },
    { "gameserver.mob.scaling.elite.group.enable", "true" },
    { "gameserver.mob.scaling.elite.hp_multiplier", "2.0" },
    { "gameserver.mob.scaling.elite.damage_multiplier", "1.25" },
    { "gameserver.mob.scaling.hero.enable", "false" },
    { "gameserver.mob.scaling.hero.group.enable", "false" },
    { "gameserver.mob.scaling.hero.hp_multiplier", "1.0" },
    { "gameserver.mob.scaling.hero.damage_multiplier", "1.0" },
    { "gameserver.mob.scaling.legendary.enable", "false" },
    { "gameserver.mob.scaling.legendary.group.enable", "false" },
    { "gameserver.mob.scaling.legendary.hp_multiplier", "1.0" },
    { "gameserver.mob.scaling.legendary.damage_multiplier", "1.0" },
    { "gameserver.instance.difficulty.hp_multiplier", "2.0" },
    { "gameserver.instance.difficulty.damage_multiplier", "1.25" },
    { "gameserver.instance.scaling.enable", "false" },
    { "gameserver.instance.entry_limits.enable", "true" },
    { "gameserver.instance.cooldown_rate", "1" },
    { "gameserver.administration.flight.free_fly", "1" },
    { "gameserver.administration.flight.unlimited_time", "1" },
    { "gameserver.base.flytime", "60" },
    { "gameserver.soulsickness.disable", "10" },
    { "gameserver.skill.chain.disable_triggerrate", "false" },
    { "gameserver.instances.group.requirement", "10" },
    { "gameserver.instances.quest.requirement", "10" },
    { "gameserver.instances.cooldown", "10" },
    { "gameserver.quest.stigma.slot", "10" },
   } }
  };

  readonly Dictionary<string, string> modBaseValues = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
  readonly Dictionary<string, string> modWorkingValues = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
  readonly Dictionary<string, string> modExtraOverrides = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
  readonly Dictionary<string, FrameworkElement> modFieldControls = new Dictionary<string, FrameworkElement>(StringComparer.OrdinalIgnoreCase);
  readonly Dictionary<string, Border> modFieldCards = new Dictionary<string, Border>(StringComparer.OrdinalIgnoreCase);
  readonly Dictionary<string, CubeSliderUi> cubeSliders = new Dictionary<string, CubeSliderUi>(StringComparer.OrdinalIgnoreCase);
  CheckBox cubeUnifiedCheck;
  ColumnDefinition cubeSegStartCol, cubeSegExpandCol, cubeSegLockedCol;
  TextBlock cubeModePill, cubeSummaryText, cubeNoteText;
  Border cubeBreakdownCard;
  bool cubeSyncing = false;
  string activeModCategory = "Stores";
  string modSearchQuery = "";
  bool modFieldsDirty = false;
  int lastSearchMatchCount = 0;
  Window modsConfigWindow;
  Button modsAnchorBtn;
  bool modsAnchored = true;
  bool allowModsWindowClose = false;

  [StructLayout(LayoutKind.Sequential)] struct MOD_RECT { public int Left, Top, Right, Bottom; }
  [StructLayout(LayoutKind.Sequential)] struct MOD_MONITORINFO { public int cbSize; public MOD_RECT rcMonitor; public MOD_RECT rcWork; public uint dwFlags; }
  [DllImport("user32.dll")] static extern IntPtr MonitorFromWindow(IntPtr hwnd, uint flags);
  [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern bool GetMonitorInfoW(IntPtr monitor, ref MOD_MONITORINFO info);

  Rect CurrentMonitorWorkArea() {
   try {
    var interop = new System.Windows.Interop.WindowInteropHelper(window);
    if (interop.Handle != IntPtr.Zero) {
     IntPtr mon = MonitorFromWindow(interop.Handle, 2); // MONITOR_DEFAULTTONEAREST
     var info = new MOD_MONITORINFO { cbSize = Marshal.SizeOf(typeof(MOD_MONITORINFO)) };
     if (GetMonitorInfoW(mon, ref info)) {
      var source = PresentationSource.FromVisual(window);
      double sx = 1.0, sy = 1.0;
      if (source != null && source.CompositionTarget != null) {
       var m = source.CompositionTarget.TransformFromDevice;
       sx = m.M11; sy = m.M22;
      }
      return new Rect(info.rcWork.Left * sx, info.rcWork.Top * sy,
       (info.rcWork.Right - info.rcWork.Left) * sx, (info.rcWork.Bottom - info.rcWork.Top) * sy);
     }
    }
   } catch {}
   return SystemParameters.WorkArea;
  }

  void EnsureModsConfigWindow() {
   if (modsConfigWindow != null) return;
   var panel = Find<Border>("ConfigPanel");
   if (panel == null) return;
   var inner = panel.Child;
   panel.Child = null;
   panel.Visibility = Visibility.Collapsed;

   if (Btn("ConfigBackBtn") != null) Btn("ConfigBackBtn").Visibility = Visibility.Collapsed;

   var work = CurrentMonitorWorkArea();
   double targetW = Math.Max(740, Math.Min(920, work.Width - 36));
   double targetH = Math.Max(540, Math.Min(980, work.Height - 28));

   var win = new Window {
    Title = "Aetherfall — Server & Mods Config",
    Width = targetW,
    Height = targetH,
    MinWidth = 780,
    MinHeight = 500,
    WindowStyle = WindowStyle.None,
    ResizeMode = ResizeMode.CanResizeWithGrip,
    AllowsTransparency = false,
    Background = Brush("#0B1020"),
    ShowInTaskbar = false
   };
   if (window != null && window.Resources != null) win.Resources = window.Resources;

   // Apply themed dark/gold scrollbar strictly inside ConfigPanel's ScrollViewer
   var sv = Find<Grid>("ConfigFieldsGrid") != null ? Find<Grid>("ConfigFieldsGrid").Parent as ScrollViewer : null;
   if (sv != null && window != null) {
    var sbStyle = window.TryFindResource("ModScrollBar") as Style;
    if (sbStyle != null) sv.Resources[typeof(ScrollBar)] = sbStyle;
   }

   var frame = new Border {
    Background = Brush("#0B1020"),
    BorderBrush = Brush("#8C7A58"),
    BorderThickness = new Thickness(1)
   };
   var layout = new Grid();
   layout.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
   layout.RowDefinitions.Add(new RowDefinition { Height = new GridLength(1, GridUnitType.Star) });

   // Slim drag titlebar with Dock/Anchor toggle, Minimize, Close
   var titleBar = new Border {
    Background = Brush("#0E1629"),
    BorderBrush = Brush("#33E8CB91"),
    BorderThickness = new Thickness(0, 0, 0, 1),
    Padding = new Thickness(16, 7, 10, 7),
    Cursor = Cursors.SizeAll
   };
   var titleGrid = new Grid();
   titleGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
   titleGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

   var titleStack = new StackPanel { Orientation = Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center };
   titleStack.Children.Add(new TextBlock { Text = "◆", FontSize = 11, Foreground = Brush("#E8CB91"), VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(0, 0, 8, 0) });
   titleStack.Children.Add(new TextBlock { Text = "AETHERFALL  ·  SERVER & MODS CONFIG", FontSize = 10.5, FontWeight = FontWeights.SemiBold, Foreground = Brush("#E8CB91"), VerticalAlignment = VerticalAlignment.Center });
   titleGrid.Children.Add(titleStack);

   var winBtns = new StackPanel { Orientation = Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center };
   modsAnchorBtn = new Button {
    Content = "Docked",
    Padding = new Thickness(9, 2, 9, 2),
    FontSize = 10.5,
    Margin = new Thickness(0, 0, 6, 0),
    Background = Brush("#1E334D"),
    BorderBrush = Brush("#7CC6AB"),
    Foreground = Brush("#A9E8CE"),
    ToolTip = "Keep anchored beside the Hub window (dragging this window detaches it; click to snap back)."
   };
   modsAnchorBtn.Click += delegate {
    modsAnchored = !modsAnchored;
    UpdateModsAnchorVisual();
    if (modsAnchored) PositionModsConfigWindow();
   };
   var minBtn = new Button { Content = "−", Width = 28, Height = 23, Padding = new Thickness(0), Margin = new Thickness(0, 0, 5, 0), FontSize = 12, Background = Brush("#141E30"), ToolTip = "Minimize" };
   minBtn.Click += delegate { win.WindowState = WindowState.Minimized; };
   var closeBtn = new Button { Content = "×", Width = 28, Height = 23, Padding = new Thickness(0), FontSize = 12, Background = Brush("#141E30"), ToolTip = "Close (edits remain in memory until Hub exits)" };
   closeBtn.Click += delegate { win.Hide(); };
   winBtns.Children.Add(modsAnchorBtn);
   winBtns.Children.Add(minBtn);
   winBtns.Children.Add(closeBtn);
   Grid.SetColumn(winBtns, 1);
   titleGrid.Children.Add(winBtns);
   titleBar.Child = titleGrid;
   titleBar.MouseLeftButtonDown += delegate(object s, MouseButtonEventArgs e) {
    if (e.ClickCount == 2) {
     modsAnchored = true;
     UpdateModsAnchorVisual();
     PositionModsConfigWindow();
     return;
    }
    if (e.ButtonState == MouseButtonState.Pressed) {
     if (modsAnchored) {
      modsAnchored = false;
      UpdateModsAnchorVisual();
     }
     try { win.DragMove(); } catch {}
    }
   };
   Grid.SetRow(titleBar, 0);
   layout.Children.Add(titleBar);

   var body = new Border { Padding = new Thickness(18, 12, 18, 14), Child = inner };
   Grid.SetRow(body, 1);
   layout.Children.Add(body);
   frame.Child = layout;
   win.Content = frame;

   win.Closing += delegate(object s, System.ComponentModel.CancelEventArgs e) {
    if (!allowModsWindowClose) {
     e.Cancel = true;
     win.Hide();
    }
   };

   win.PreviewKeyDown += delegate(object s, KeyEventArgs e) {
    var box = Find<TextBox>("ConfigSearchBox");
    if (box == null) return;
    if (e.Key == Key.F && (Keyboard.Modifiers & ModifierKeys.Control) == ModifierKeys.Control) {
     box.Focus();
     box.SelectAll();
     e.Handled = true;
    } else if (e.Key == Key.Escape && !String.IsNullOrEmpty(box.Text)) {
     box.Text = "";
     e.Handled = true;
    }
   };

   if (window != null) {
    window.LocationChanged += delegate { if (modsAnchored && modsConfigWindow != null && modsConfigWindow.IsVisible) PositionModsConfigWindow(); };
    window.SizeChanged += delegate { if (modsAnchored && modsConfigWindow != null && modsConfigWindow.IsVisible) PositionModsConfigWindow(); };
    window.Closed += delegate { allowModsWindowClose = true; if (modsConfigWindow != null) modsConfigWindow.Close(); };
   }

   modsConfigWindow = win;
   UpdateModsAnchorVisual();
  }

  void UpdateModsAnchorVisual() {
   if (modsAnchorBtn == null) return;
   modsAnchorBtn.Content = modsAnchored ? "Docked" : "Dock";
   modsAnchorBtn.Background = Brush(modsAnchored ? "#1E334D" : "#141E30");
   modsAnchorBtn.BorderBrush = Brush(modsAnchored ? "#7CC6AB" : "#558E836B");
   modsAnchorBtn.Foreground = Brush(modsAnchored ? "#A9E8CE" : "#C4D0E0");
  }

  void PositionModsConfigWindow() {
   if (modsConfigWindow == null || window == null) return;
   var work = CurrentMonitorWorkArea();
   double w = modsConfigWindow.Width;
   double h = modsConfigWindow.Height;
   if (h > work.Height - 16) { h = Math.Max(modsConfigWindow.MinHeight, work.Height - 16); modsConfigWindow.Height = h; }
   if (w > work.Width - 16) { w = Math.Max(modsConfigWindow.MinWidth, work.Width - 16); modsConfigWindow.Width = w; }

   double gap = 8;
   double hubLeft = window.Left;
   double hubTop = window.Top;
   double hubRight = hubLeft + (window.ActualWidth > 0 ? window.ActualWidth : window.Width);

   double left;
   if (hubRight + gap + w <= work.Right) left = hubRight + gap;
   else if (hubLeft - gap - w >= work.Left) left = hubLeft - gap - w;
   else left = work.Right - w - 8;

   double top = hubTop;
   if (top + h > work.Bottom) top = work.Bottom - h;
   if (top < work.Top) top = work.Top;

   modsConfigWindow.Left = left;
   modsConfigWindow.Top = top;
  }

  void OpenModsConfigWindow() {
   EnsureModsConfigWindow();
   RefreshModsConfig();
   if (modsConfigWindow == null) return;
   if (window == null || !window.IsVisible) return;
   if (modsConfigWindow.Owner == null && window.IsVisible) modsConfigWindow.Owner = window;
   if (modsAnchored) PositionModsConfigWindow();
   if (!modsConfigWindow.IsVisible) modsConfigWindow.Show();
   if (modsConfigWindow.WindowState == WindowState.Minimized) modsConfigWindow.WindowState = WindowState.Normal;
   modsConfigWindow.Activate();
  }

  string ResolveGameServerConfigDir() {
   if (original != null) return Path.Combine(original.ServerRoot, "game-server", "config");
   return Path.Combine(ResolveInstallPath(), "Server", "game-server", "config");
  }

  string ResolveModsConfigFile() {
   return Path.Combine(ResolveGameServerConfigDir(), "aetherfall-mods.properties");
  }

  void InitializeModsConfig() {
   if (Btn("ConfigTab") == null) return;
   Btn("ConfigTab").Click += delegate { OpenModsConfigWindow(); };
   if (Btn("OpenModsConfigBtn") != null) Btn("OpenModsConfigBtn").Click += delegate { OpenModsConfigWindow(); };
   if (Btn("ConfigBackBtn") != null) Btn("ConfigBackBtn").Click += delegate { if (modsConfigWindow != null) modsConfigWindow.Hide(); else SwitchTab("Servers"); };
   foreach (string cat in ModConfigCategories) {
    string c = cat;
    var btn = Btn("Cat" + c + "Btn");
    if (btn != null) btn.Click += delegate {
     var sb = Find<TextBox>("ConfigSearchBox");
     if (sb != null && !String.IsNullOrEmpty(sb.Text)) {
      modSearchQuery = "";
      sb.Text = "";
     }
     SelectModCategory(c);
    };
   }
   var searchBox = Find<TextBox>("ConfigSearchBox");
   var searchBorder = Find<Border>("ConfigSearchBorder");
   var searchPlaceholder = Find<TextBlock>("ConfigSearchPlaceholder");
   var searchClear = Btn("ConfigSearchClearBtn");
   if (searchBox != null) {
    searchBox.GotKeyboardFocus += delegate { if (searchBorder != null) searchBorder.BorderBrush = Brush("#E8CB91"); };
    searchBox.LostKeyboardFocus += delegate { if (searchBorder != null) searchBorder.BorderBrush = Brush("#36546D"); };
    searchBox.TextChanged += delegate {
     modSearchQuery = (searchBox.Text ?? "").Trim();
     bool hasText = !String.IsNullOrEmpty(searchBox.Text);
     if (searchPlaceholder != null) searchPlaceholder.Visibility = hasText ? Visibility.Collapsed : Visibility.Visible;
     if (searchClear != null) searchClear.Visibility = hasText ? Visibility.Visible : Visibility.Collapsed;
     ApplyModSearchView();
    };
   }
   if (searchClear != null && searchBox != null) {
    searchClear.Click += delegate {
     searchBox.Text = "";
     searchBox.Focus();
    };
   }
   Btn("PresetDefaultBtn").Click += delegate { ApplyModPreset("Default"); };
   Btn("PresetVanillaBtn").Click += delegate { ApplyModPreset("Vanilla+"); };
   Btn("PresetHardcoreBtn").Click += delegate { ApplyModPreset("Hardcore"); };
   Btn("ConfigOpenFileBtn").Click += delegate { OpenModsConfigFile(); };
   Btn("ConfigResetBtn").Click += delegate { ReloadModsConfig(); };
   Btn("ConfigSaveBtn").Click += delegate { SaveModsConfig(); };
  }

  void RefreshModsConfig() {
   if (Btn("ConfigTab") == null) return;
   Btn("ConfigTab").Visibility = original == null ? Visibility.Visible : Visibility.Collapsed;
   if (Btn("ConfigBackBtn") != null) Btn("ConfigBackBtn").Visibility = Visibility.Collapsed;
   ReloadModsConfig();
  }

  static void LoadPropertiesInto(string filePath, Dictionary<string, string> target) {
   if (!File.Exists(filePath)) return;
   foreach (string raw in File.ReadAllLines(filePath, Encoding.UTF8)) {
    string line = raw.Trim();
    if (line.Length == 0 || line.StartsWith("#") || line.StartsWith("!")) continue;
    int sep = line.IndexOf('=');
    if (sep < 0) sep = line.IndexOf(':');
    if (sep <= 0) continue;
    string key = line.Substring(0, sep).Trim();
    string val = line.Substring(sep + 1).Trim();
    if (key.Length > 0) target[key] = val;
   }
  }

  static void LoadPropertiesDirInto(string dirPath, Dictionary<string, string> target) {
   if (!Directory.Exists(dirPath)) return;
   foreach (string file in Directory.GetFiles(dirPath, "*.properties").OrderBy(p => p, StringComparer.OrdinalIgnoreCase))
    LoadPropertiesInto(file, target);
  }

  void ReloadModsConfig() {
   modBaseValues.Clear();
   modWorkingValues.Clear();
   modExtraOverrides.Clear();
   modFieldsDirty = false;
   ReloadServerPorts();

   string cfgDir = ResolveGameServerConfigDir();
   bool available = Directory.Exists(cfgDir);
   if (available) {
    LoadPropertiesDirInto(Path.Combine(cfgDir, "administration"), modBaseValues);
    LoadPropertiesDirInto(Path.Combine(cfgDir, "main"), modBaseValues);
    LoadPropertiesDirInto(Path.Combine(cfgDir, "network"), modBaseValues);
    foreach (string rel in new[] {
     "playerbots/playerbots.properties", "playerbots/features.properties", "playerbots/navigation.properties",
     "playerbots/pvp.properties", "dynamic-events/dynamic-events.properties", "playerbots/population-management.properties",
     "playerbots/road-merchants.properties", "playerbots/road-wardens.properties", "playerbots/economy.properties",
     "mygs.properties"
    }) {
     LoadPropertiesInto(Path.Combine(cfgDir, rel.Replace('/', Path.DirectorySeparatorChar)), modBaseValues);
    }
    var activeOverrides = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
    LoadPropertiesInto(Path.Combine(cfgDir, "aetherfall-mods.properties"), activeOverrides);

    var knownKeys = new HashSet<string>(ModFields.Select(f => f.Key), StringComparer.OrdinalIgnoreCase);
    foreach (var def in ModFields) {
     string baseVal;
     if (!modBaseValues.TryGetValue(def.Key, out baseVal)) baseVal = def.DefaultValue;
     modBaseValues[def.Key] = baseVal;
     string ov;
     modWorkingValues[def.Key] = activeOverrides.TryGetValue(def.Key, out ov) ? ov : baseVal;
    }
    foreach (var kv in activeOverrides) {
     if (!knownKeys.Contains(kv.Key)) modExtraOverrides[kv.Key] = kv.Value;
    }
   } else {
    foreach (var def in ModFields) {
     modBaseValues[def.Key] = def.DefaultValue;
     modWorkingValues[def.Key] = def.DefaultValue;
    }
   }

   bool canEdit = available && !busy;
   foreach (string name in new[] { "PresetDefaultBtn", "PresetVanillaBtn", "PresetHardcoreBtn", "ConfigOpenFileBtn", "ConfigResetBtn", "ConfigSaveBtn" }) {
    var b = Btn(name);
    if (b != null) b.IsEnabled = canEdit;
   }

   if (!String.IsNullOrEmpty(modSearchQuery)) ApplyModSearchView();
   else SelectModCategory(activeModCategory);
   if (String.IsNullOrEmpty(modSearchQuery) && String.Equals(activeModCategory, "Ports", StringComparison.OrdinalIgnoreCase))
    UpdateServerPortsStatus(available ? null : "Install or select your Aetherfall server folder first.");
   else
    UpdateModsConfigStatus(available ? null : "Install or select your Aetherfall server folder first.");
  }

  static string CategoryDisplayName(string category) {
   switch ((category ?? "").ToLowerInvariant()) {
    case "stores": return "Stores & Economy";
    case "rates": return "Rates & Drops";
    case "mods": return "Mods & Bots";
    case "world": return "World & Instances";
    case "qol": return "Solo & QoL";
    default: return category;
   }
  }

  void ApplyModSearchView() {
   if (String.IsNullOrEmpty(modSearchQuery)) {
    SelectModCategory(activeModCategory);
    return;
   }
   foreach (string cat in ModConfigCategories) {
    var btn = Btn("Cat" + cat + "Btn");
    if (btn == null) continue;
    btn.Background = Brush("#141A30");
    btn.BorderBrush = Brush("#308E836B");
    btn.Foreground = Brush("#8FA2B5");
   }
   if (Btn("ConfigSaveBtn") != null) {
    Btn("ConfigSaveBtn").Content = "Save Config";
    Btn("ConfigSaveBtn").ToolTip = "Write overrides to aetherfall-mods.properties (restart GameServer to apply).";
   }
   if (Btn("ConfigOpenFileBtn") != null) {
    Btn("ConfigOpenFileBtn").ToolTip = "Open game-server/config/aetherfall-mods.properties in your text editor.";
   }
   BuildModSearchGrid(modSearchQuery);
   UpdateModsConfigStatus(null);
  }

  bool ConfigFieldsAvailable() {
   return preview || Directory.Exists(ResolveGameServerConfigDir());
  }

  bool GetWorkingCubeUnified() {
   string raw;
   if (!modWorkingValues.TryGetValue(CubeUnifiedKey, out raw)) {
    if (!modBaseValues.TryGetValue(CubeUnifiedKey, out raw)) raw = "true";
   }
   return String.Equals((raw ?? "").Trim(), "true", StringComparison.OrdinalIgnoreCase);
  }

  int ParseCubeSlotOrDefault(string key, bool unified, string raw) {
   int n;
   if (Int32.TryParse((raw ?? "").Trim(), NumberStyles.Integer, CultureInfo.InvariantCulture, out n)) {
    if (n == 0) return CubeDefaultForKey(key, unified);
    return n;
   }
   return CubeDefaultForKey(key, unified);
  }

  string CanonicalCubeSlotValue(string key, bool unified, int value) {
   if (value == 0) return "0";
   int baseNum = 0;
   string baseRaw;
   if (modBaseValues.TryGetValue(key, out baseRaw)) Int32.TryParse((baseRaw ?? "").Trim(), NumberStyles.Integer, CultureInfo.InvariantCulture, out baseNum);
   if (baseNum == 0 && value == CubeDefaultForKey(key, unified)) return "0";
   return value.ToString(CultureInfo.InvariantCulture);
  }

  bool TryParseStrictCubeSlot(string key, bool unified, out int effective, out string error) {
   effective = CubeDefaultForKey(key, unified);
   error = null;
   string raw;
   if (!modWorkingValues.TryGetValue(key, out raw)) raw = "0";
   raw = (raw ?? "").Trim();
   string label = String.Equals(key, CubeStartKey, StringComparison.OrdinalIgnoreCase) ? "Starting Cube Slots" : "Maximum Allowed Slots";
   if (raw.Length == 0) {
    error = label + " cannot be empty (enter 0 for mode default or a multiple of " + CubeStep + ").";
    return false;
   }
   int n;
   if (!Int32.TryParse(raw, NumberStyles.Integer, CultureInfo.InvariantCulture, out n)) {
    error = label + " must be a whole number.";
    return false;
   }
   int ceiling = CubeCeiling(unified);
   if (n == 0) { effective = CubeDefaultForKey(key, unified); return true; }
   if (n < CubeMinSlots || n > ceiling) {
    error = label
     + " must be 0 (mode default) or between " + CubeMinSlots + " and " + ceiling + " in " + (unified ? "Unified" : "Legacy") + " mode.";
    return false;
   }
   if (n % CubeStep != 0) {
    error = label
     + " must be a multiple of " + CubeStep + " (e.g. " + RoundToCubeStep(n, ceiling) + ").";
    return false;
   }
   effective = n;
   return true;
  }

  void ClearCubeUiRefs() {
   cubeSliders.Clear();
   cubeUnifiedCheck = null;
   cubeSegStartCol = null;
   cubeSegExpandCol = null;
   cubeSegLockedCol = null;
   cubeModePill = null;
   cubeSummaryText = null;
   cubeNoteText = null;
   cubeBreakdownCard = null;
  }

  void SetCubeSliderControlValue(string key, bool unified, int value) {
   CubeSliderUi ui;
   if (!cubeSliders.TryGetValue(key, out ui) || ui == null) return;
   int ceiling = CubeCeiling(unified);
   ui.Syncing = true;
   try {
    ui.Slider.Minimum = CubeMinSlots;
    ui.Slider.Maximum = ceiling;
    ui.Slider.TickFrequency = CubeStep;
    ui.Slider.SmallChange = CubeStep;
    ui.Slider.LargeChange = CubeStep * 2;
    ui.MinLabel.Text = FormatSliderBound(CubeMinSlots, "slots", false);
    ui.MaxLabel.Text = FormatSliderBound(ceiling, "slots", false);
    int clamped = Math.Max(CubeMinSlots, Math.Min(ceiling, RoundToCubeStep(value, ceiling)));
    ui.Slider.Value = clamped;
    ui.Box.Text = value.ToString(CultureInfo.InvariantCulture);
   } finally { ui.Syncing = false; }
  }

  void ApplyCubeCoupling(string changedKey) {
   if (cubeSyncing) return;
   cubeSyncing = true;
   try {
    bool unified = GetWorkingCubeUnified();
    int newCeiling = CubeCeiling(unified);
    int newDefStart = CubeDefaultStart(unified);

    string rawStart, rawMax;
    modWorkingValues.TryGetValue(CubeStartKey, out rawStart);
    modWorkingValues.TryGetValue(CubeMaxKey, out rawMax);

    if (String.Equals(changedKey, CubeUnifiedKey, StringComparison.OrdinalIgnoreCase)) {
     bool oldUnified = !unified;
     int oldDefStart = CubeDefaultStart(oldUnified);
     int oldCeiling = CubeCeiling(oldUnified);
     int oldStart = ParseCubeSlotOrDefault(CubeStartKey, oldUnified, rawStart);
     int oldMax = ParseCubeSlotOrDefault(CubeMaxKey, oldUnified, rawMax);

     int nextStart, nextMax;
     if (oldStart == oldDefStart && oldMax == oldCeiling) {
      nextStart = newDefStart;
      nextMax = newCeiling;
      modWorkingValues[CubeStartKey] = CanonicalCubeSlotValue(CubeStartKey, unified, nextStart);
      modWorkingValues[CubeMaxKey] = CanonicalCubeSlotValue(CubeMaxKey, unified, nextMax);
     } else {
      nextStart = RoundToCubeStep(Math.Min(oldStart, newCeiling), newCeiling);
      nextMax = RoundToCubeStep(Math.Min(oldMax, newCeiling), newCeiling);
      if (nextStart > nextMax) nextMax = nextStart;
      modWorkingValues[CubeStartKey] = CanonicalCubeSlotValue(CubeStartKey, unified, nextStart);
      modWorkingValues[CubeMaxKey] = CanonicalCubeSlotValue(CubeMaxKey, unified, nextMax);
     }
     SetCubeSliderControlValue(CubeStartKey, unified, nextStart);
     SetCubeSliderControlValue(CubeMaxKey, unified, nextMax);
     UpdateCardOverrideStyle(CubeStartKey);
     UpdateCardOverrideStyle(CubeMaxKey);
    } else if (String.Equals(changedKey, CubeStartKey, StringComparison.OrdinalIgnoreCase)) {
     int startVal, maxVal;
     string err;
     if (TryParseStrictCubeSlot(CubeStartKey, unified, out startVal, out err)
      && TryParseStrictCubeSlot(CubeMaxKey, unified, out maxVal, out err)
      && startVal > maxVal) {
      modWorkingValues[CubeMaxKey] = CanonicalCubeSlotValue(CubeMaxKey, unified, startVal);
      SetCubeSliderControlValue(CubeMaxKey, unified, startVal);
      UpdateCardOverrideStyle(CubeMaxKey);
     }
    } else if (String.Equals(changedKey, CubeMaxKey, StringComparison.OrdinalIgnoreCase)) {
     int startVal, maxVal;
     string err;
     if (TryParseStrictCubeSlot(CubeStartKey, unified, out startVal, out err)
      && TryParseStrictCubeSlot(CubeMaxKey, unified, out maxVal, out err)
      && maxVal < startVal) {
      modWorkingValues[CubeStartKey] = CanonicalCubeSlotValue(CubeStartKey, unified, maxVal);
      SetCubeSliderControlValue(CubeStartKey, unified, maxVal);
      UpdateCardOverrideStyle(CubeStartKey);
     }
    }
    UpdateCubeBreakdownUi();
   } finally { cubeSyncing = false; }
  }

  Border CreateCubeBreakdownCard() {
   var card = new Border {
    Background = Brush("#B00D1628"),
    BorderBrush = Brush("#558E836B"),
    BorderThickness = new Thickness(1),
    CornerRadius = new CornerRadius(3),
    Padding = new Thickness(10, 7, 10, 7),
    Margin = new Thickness(0, 0, 0, 5)
   };

   var stack = new StackPanel();

   var headerRow = new Grid { Margin = new Thickness(0, 0, 0, 5) };
   headerRow.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
   headerRow.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

   var leftHead = new StackPanel { Orientation = Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center };
   leftHead.Children.Add(new TextBlock { Text = "SLOT BREAKDOWN", FontSize = 9.5, FontWeight = FontWeights.SemiBold, Foreground = Brush("#C4B38B"), VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(0, 0, 8, 0) });
   cubeModePill = new TextBlock { Text = "", FontSize = 9.5, FontWeight = FontWeights.SemiBold, Foreground = Brush("#E8CB91"), VerticalAlignment = VerticalAlignment.Center };
   var pillBorder = new Border { Background = Brush("#1D2A42"), BorderBrush = Brush("#55E8CB91"), BorderThickness = new Thickness(1), CornerRadius = new CornerRadius(2), Padding = new Thickness(5, 1, 5, 1), Child = cubeModePill };
   leftHead.Children.Add(pillBorder);
   Grid.SetColumn(leftHead, 0);
   headerRow.Children.Add(leftHead);

   var legend = new StackPanel { Orientation = Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center };
   Action<string, string, double> addLegend = (hex, text, mr) => {
    legend.Children.Add(new Border { Width = 8, Height = 8, CornerRadius = new CornerRadius(2), Background = Brush(hex), VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(0, 0, 4, 0) });
    legend.Children.Add(new TextBlock { Text = text, FontSize = 9.5, Foreground = Brush("#9AB0C2"), VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(0, 0, mr, 0) });
   };
   addLegend("#C9A86A", "Start", 10);
   addLegend("#7CC6AB", "Expandable", 10);
   addLegend("#263750", "Locked", 0);
   Grid.SetColumn(legend, 1);
   headerRow.Children.Add(legend);
   stack.Children.Add(headerRow);

   var barFrame = new Border {
    Height = 10,
    CornerRadius = new CornerRadius(3),
    Background = Brush("#162032"),
    BorderBrush = Brush("#36546D"),
    BorderThickness = new Thickness(1),
    ClipToBounds = true,
    Margin = new Thickness(0, 0, 0, 5)
   };
   var barGrid = new Grid();
   cubeSegStartCol = new ColumnDefinition { Width = new GridLength(189, GridUnitType.Star) };
   cubeSegExpandCol = new ColumnDefinition { Width = new GridLength(99, GridUnitType.Star) };
   cubeSegLockedCol = new ColumnDefinition { Width = new GridLength(0, GridUnitType.Star) };
   barGrid.ColumnDefinitions.Add(cubeSegStartCol);
   barGrid.ColumnDefinitions.Add(cubeSegExpandCol);
   barGrid.ColumnDefinitions.Add(cubeSegLockedCol);

   var segStart = new Border { Background = Brush("#C9A86A") };
   var segExpand = new Border { Background = Brush("#7CC6AB") };
   var segLocked = new Border { Background = Brush("#1F2C40") };
   Grid.SetColumn(segStart, 0);
   Grid.SetColumn(segExpand, 1);
   Grid.SetColumn(segLocked, 2);
   barGrid.Children.Add(segStart);
   barGrid.Children.Add(segExpand);
   barGrid.Children.Add(segLocked);
   barFrame.Child = barGrid;
   stack.Children.Add(barFrame);

   cubeSummaryText = new TextBlock { FontSize = 11, FontWeight = FontWeights.SemiBold, Foreground = Brush("#EEF4F5"), TextWrapping = TextWrapping.Wrap };
   cubeNoteText = new TextBlock { FontSize = 9.5, Foreground = Brush("#8FA8BD"), Margin = new Thickness(0, 2, 0, 0), TextWrapping = TextWrapping.Wrap };
   stack.Children.Add(cubeSummaryText);
   stack.Children.Add(cubeNoteText);

   card.Child = stack;
   cubeBreakdownCard = card;
   UpdateCubeBreakdownUi();
   return card;
  }

  void UpdateCubeBreakdownUi() {
   if (cubeBreakdownCard == null || cubeSummaryText == null) return;
   bool unified = GetWorkingCubeUnified();
   int ceiling = CubeCeiling(unified);
   if (cubeModePill != null) cubeModePill.Text = (unified ? "UNIFIED" : "LEGACY") + " · " + ceiling + " CAP";

   int startVal, maxVal;
   string errStart, errMax;
   bool okStart = TryParseStrictCubeSlot(CubeStartKey, unified, out startVal, out errStart);
   bool okMax = TryParseStrictCubeSlot(CubeMaxKey, unified, out maxVal, out errMax);
   string err = !okStart ? errStart : (!okMax ? errMax : (startVal > maxVal ? "Starting Cube Slots cannot be greater than Maximum Allowed Slots." : null));

   if (err != null) {
    cubeBreakdownCard.BorderBrush = Brush("#D97575");
    cubeSummaryText.Foreground = Brush("#FFD9D9");
    cubeSummaryText.Text = "⚠ " + err;
    if (cubeNoteText != null) cubeNoteText.Text = "Enter 0 (mode default) or a multiple of " + CubeStep + " between " + CubeMinSlots + " and " + ceiling + ".";
    return;
   }

   int expandable = Math.Max(0, maxVal - startVal);
   int locked = Math.Max(0, ceiling - maxVal);
   int expansions = expandable / CubeStep;
   int extraNpcTiers = Math.Max(0, expansions - CubeStandardMaxExpansions);

   cubeSegStartCol.Width = new GridLength(Math.Max(0, startVal), GridUnitType.Star);
   cubeSegExpandCol.Width = new GridLength(Math.Max(0, expandable), GridUnitType.Star);
   cubeSegLockedCol.Width = new GridLength(Math.Max(0, locked), GridUnitType.Star);

   cubeBreakdownCard.BorderBrush = Brush(extraNpcTiers > 0 ? "#7CC6AB" : "#558E836B");
   cubeSummaryText.Foreground = Brush("#EEF4F5");
   string expandLabel = expandable == 0
    ? "+0 expandable (locked)"
    : ("+" + expandable + " expandable (" + expansions + "×9" + (extraNpcTiers > 0 ? ", incl. " + extraNpcTiers + " extra NPC Kinah tier" + (extraNpcTiers == 1 ? "" : "s") : "") + ")");
   cubeSummaryText.Text = startVal + " start (" + (startVal / CubeStep) + "r)  ·  "
    + expandLabel + "  =  " + maxVal + " max (" + (maxVal / CubeStep) + "r)  ·  " + locked + " locked";

   if (cubeNoteText != null) {
    string safety = "Existing characters keep unlocked slots/items (lowering Max shrinks empty tail only; never deletes items).";
    string clientNote = maxVal < CubeUnifiedMax ? " Slots above Max stay visible as locked padlocks in the 288-slot client grid." : "";
    string npcNote = extraNpcTiers > 0 ? " Capital & Tigraki expanders add 360k Kinah tiers so both factions reach Max." : "";
    cubeNoteText.Text = safety + npcNote + clientNote;
   }
  }

  void BuildModSearchGrid(string query) {
   var host = Find<Grid>("ConfigFieldsGrid");
   if (host == null) return;
   host.Children.Clear();
   host.RowDefinitions.Clear();
   modFieldControls.Clear();
   modFieldCards.Clear();
   ClearCubeUiRefs();

   var tokens = query.Split(new[] { ' ', '\t' }, StringSplitOptions.RemoveEmptyEntries);
   var matches = ModFields.Where(def => {
    string hay = (def.Label + " " + def.Hint + " " + def.Key + " " + def.Group + " " + CategoryDisplayName(def.Category)).ToLowerInvariant();
    return tokens.All(t => hay.Contains(t.ToLowerInvariant()));
   }).ToList();
   lastSearchMatchCount = matches.Count;

   bool available = ConfigFieldsAvailable();
   Style sliderStyle = window != null ? window.TryFindResource("ModSlider") as Style : null;
   Style toggleStyle = window != null ? window.TryFindResource("ModToggle") as Style : null;

   if (matches.Count == 0) {
    host.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
    var empty = new Border {
     Background = Brush("#660F182B"),
     BorderBrush = Brush("#2E445D"),
     BorderThickness = new Thickness(1),
     CornerRadius = new CornerRadius(4),
     Padding = new Thickness(20, 28, 20, 28),
     Margin = new Thickness(0, 12, 0, 0)
    };
    var stack = new StackPanel { HorizontalAlignment = HorizontalAlignment.Center };
    stack.Children.Add(new TextBlock { Text = "No settings match \"" + query + "\".", FontSize = 13, FontWeight = FontWeights.SemiBold, Foreground = Brush("#F2ECE0"), HorizontalAlignment = HorizontalAlignment.Center });
    stack.Children.Add(new TextBlock { Text = "Try a keyword like dp, xp, market, bot, flight, or press Esc to clear.", FontSize = 11, Foreground = Brush("#8AA0B5"), Margin = new Thickness(0, 6, 0, 0), HorizontalAlignment = HorizontalAlignment.Center });
    empty.Child = stack;
    Grid.SetRow(empty, 0);
    Grid.SetColumn(empty, 0);
    Grid.SetColumnSpan(empty, 3);
    host.Children.Add(empty);
    return;
   }

   RenderGroupedModDefs(host, matches, available, sliderStyle, toggleStyle, true);
  }

  void SelectModCategory(string category) {
   activeModCategory = category;
   foreach (string cat in ModConfigCategories) {
    var btn = Btn("Cat" + cat + "Btn");
    if (btn == null) continue;
    bool active = String.Equals(cat, category, StringComparison.OrdinalIgnoreCase);
    btn.Background = Brush(active ? "#2A395F" : "#141A30");
    btn.BorderBrush = Brush(active ? "#E8CB91" : "#448E836B");
    btn.Foreground = Brush(active ? "#FFF4DC" : "#C4D0E0");
   }
   bool isPorts = String.Equals(category, "Ports", StringComparison.OrdinalIgnoreCase);
   if (Btn("ConfigSaveBtn") != null) {
    Btn("ConfigSaveBtn").Content = isPorts ? "Save Ports" : "Save Config";
    Btn("ConfigSaveBtn").ToolTip = isPorts
     ? "Write port settings to myls.properties, mygs.properties & mycs.properties (and optionally sync Client Launcher)."
     : "Write overrides to aetherfall-mods.properties (restart GameServer to apply).";
   }
   if (Btn("ConfigOpenFileBtn") != null) {
    Btn("ConfigOpenFileBtn").ToolTip = isPorts
     ? "Open game-server/config/mygs.properties in your text editor."
     : "Open game-server/config/aetherfall-mods.properties in your text editor.";
   }
   if (isPorts) {
    BuildServerPortsGrid();
    UpdateServerPortsStatus(null);
   } else {
    BuildModFieldsGrid(category);
    UpdateModsConfigStatus(null);
   }
  }

  static double ParseFirstNumeric(string raw, double fallback) {
   string v = (raw ?? "").Trim();
   int comma = v.IndexOf(',');
   if (comma >= 0) v = v.Substring(0, comma).Trim();
   double d;
   if (Double.TryParse(v, NumberStyles.Float, CultureInfo.InvariantCulture, out d) && !Double.IsNaN(d) && !Double.IsInfinity(d))
    return d;
   return fallback;
  }

  static string FormatSliderValue(ModFieldDef def, double value) {
   if (def.Kind == ModFieldKind.Int) return Math.Round(value).ToString("0", CultureInfo.InvariantCulture);
   if (def.Kind == ModFieldKind.Rate) {
    string s = value.ToString("0.0#", CultureInfo.InvariantCulture);
    return s + ", " + s;
   }
   return value.ToString("0.##", CultureInfo.InvariantCulture);
  }

  static string FormatSliderBound(double value, string unit, bool plus) {
   string num = value.ToString("0.##", CultureInfo.InvariantCulture);
   if (String.IsNullOrEmpty(unit)) return num + (plus ? "+" : "");
   bool wordUnit = unit.Length > 1 || unit == "s";
   return num + (wordUnit ? " " : "") + unit + (plus ? "+" : "");
  }

  void BuildModFieldsGrid(string category) {
   var host = Find<Grid>("ConfigFieldsGrid");
   if (host == null) return;
   host.Children.Clear();
   host.RowDefinitions.Clear();
   modFieldControls.Clear();
   modFieldCards.Clear();
   ClearCubeUiRefs();

   var defs = ModFields.Where(f => String.Equals(f.Category, category, StringComparison.OrdinalIgnoreCase)).ToList();
   bool available = ConfigFieldsAvailable();
   Style sliderStyle = window != null ? window.TryFindResource("ModSlider") as Style : null;
   Style toggleStyle = window != null ? window.TryFindResource("ModToggle") as Style : null;
   RenderGroupedModDefs(host, defs, available, sliderStyle, toggleStyle, false);
  }

  void RenderGroupedModDefs(Grid host, List<ModFieldDef> defs, bool available, Style sliderStyle, Style toggleStyle, bool includeCategoryInHeader) {
   int row = 0;
   int idx = 0;
   while (idx < defs.Count) {
    string groupName = defs[idx].Group ?? "";
    string groupCat = defs[idx].Category ?? "";
    var groupDefs = new List<ModFieldDef>();
    while (idx < defs.Count
     && String.Equals(defs[idx].Group ?? "", groupName, StringComparison.Ordinal)
     && (!includeCategoryInHeader || String.Equals(defs[idx].Category ?? "", groupCat, StringComparison.Ordinal))) {
     groupDefs.Add(defs[idx]);
     idx++;
    }

    string headerText = includeCategoryInHeader
     ? (CategoryDisplayName(groupCat) + (String.IsNullOrEmpty(groupName) ? "" : "  ·  " + groupName))
     : groupName;
    if (!String.IsNullOrEmpty(headerText)) {
     host.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
     var headerBorder = new Border {
      BorderBrush = Brush("#33E8CB91"),
      BorderThickness = new Thickness(0, 0, 0, 1),
      Padding = new Thickness(2, row == 0 ? 0 : 7, 2, 3),
      Margin = new Thickness(0, 0, 0, 5)
     };
     headerBorder.Child = new TextBlock {
      Text = headerText.ToUpperInvariant(),
      FontSize = 10.5,
      FontWeight = FontWeights.SemiBold,
      Foreground = Brush("#E8CB91")
     };
     Grid.SetRow(headerBorder, row);
     Grid.SetColumn(headerBorder, 0);
     Grid.SetColumnSpan(headerBorder, 3);
     host.Children.Add(headerBorder);
     row++;
    }

    if (String.Equals(groupName, "Cube & Inventory", StringComparison.Ordinal)) {
     host.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
     var breakdown = CreateCubeBreakdownCard();
     Grid.SetRow(breakdown, row);
     Grid.SetColumn(breakdown, 0);
     Grid.SetColumnSpan(breakdown, 3);
     host.Children.Add(breakdown);
     row++;
    }

    int g = 0;
    while (g < groupDefs.Count) {
     var leftDef = groupDefs[g];
     bool spanFull = leftDef.FullWidth || (g + 1 >= groupDefs.Count) || groupDefs[g + 1].FullWidth;
     host.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
     if (spanFull) {
      var card = CreateModFieldCard(leftDef, available, sliderStyle, toggleStyle);
      Grid.SetRow(card, row);
      Grid.SetColumn(card, 0);
      Grid.SetColumnSpan(card, 3);
      host.Children.Add(card);
      g += 1;
     } else {
      var rightDef = groupDefs[g + 1];
      var leftCard = CreateModFieldCard(leftDef, available, sliderStyle, toggleStyle);
      var rightCard = CreateModFieldCard(rightDef, available, sliderStyle, toggleStyle);
      Grid.SetRow(leftCard, row);
      Grid.SetColumn(leftCard, 0);
      Grid.SetRow(rightCard, row);
      Grid.SetColumn(rightCard, 2);
      host.Children.Add(leftCard);
      host.Children.Add(rightCard);
      g += 2;
     }
     row++;
    }
   }
  }

  Border CreateModFieldCard(ModFieldDef def, bool available, Style sliderStyle, Style toggleStyle) {
   string current;
   if (!modWorkingValues.TryGetValue(def.Key, out current)) current = def.DefaultValue;
   bool isCubeSlot = IsCubeSlotKey(def.Key);
   bool cubeUnified = GetWorkingCubeUnified();
   int cubeCeiling = CubeCeiling(cubeUnified);
   string displayCurrent = current;
   double effectiveMin = def.SliderMin;
   double effectiveMax = def.SliderMax;
   if (isCubeSlot) {
    effectiveMin = CubeMinSlots;
    effectiveMax = cubeCeiling;
    int parsedRaw;
    if (String.IsNullOrWhiteSpace(current) || (Int32.TryParse(current.Trim(), NumberStyles.Integer, CultureInfo.InvariantCulture, out parsedRaw) && parsedRaw == 0)) {
     displayCurrent = CubeDefaultForKey(def.Key, cubeUnified).ToString(CultureInfo.InvariantCulture);
    }
   }

   bool isToggle = def.Kind == ModFieldKind.Bool || def.Kind == ModFieldKind.GateZeroTen || def.Kind == ModFieldKind.GateZeroOne;
   var card = new Border {
    Background = Brush("#990F182B"),
    BorderBrush = Brush("#36546D"),
    BorderThickness = new Thickness(1),
    CornerRadius = new CornerRadius(3),
    Padding = new Thickness(10, 5, 10, 5),
    Margin = new Thickness(0, 0, 0, 5),
    ToolTip = def.Hint + "\nKey: " + def.Key
   };

   var outer = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
   var rowGrid = new Grid();
   rowGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
   rowGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

   var textCol = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(0, 0, 8, 0) };
   textCol.Children.Add(new TextBlock { Text = def.Label, FontSize = 11.5, FontWeight = FontWeights.SemiBold, Foreground = Brush("#F2ECE0"), TextTrimming = TextTrimming.CharacterEllipsis });
   textCol.Children.Add(new TextBlock { Text = def.Hint, FontSize = 10, Foreground = Brush("#9AB0C2"), TextTrimming = TextTrimming.CharacterEllipsis, Margin = new Thickness(0, 1, 0, 0) });
   Grid.SetColumn(textCol, 0);
   rowGrid.Children.Add(textCol);

   FrameworkElement input;
   if (isToggle) {
    bool isOn = def.Kind == ModFieldKind.Bool
     ? String.Equals(current, "true", StringComparison.OrdinalIgnoreCase)
     : ParseGateEnabled(current);
    var cb = new CheckBox {
     IsChecked = isOn,
     Content = isOn ? "On" : "Off",
     Foreground = Brush(isOn ? "#A9E8CE" : "#8AA0B5"),
     FontSize = 11,
     VerticalAlignment = VerticalAlignment.Center,
     IsEnabled = available
    };
    if (toggleStyle != null) cb.Style = toggleStyle;
    if (String.Equals(def.Key, CubeUnifiedKey, StringComparison.OrdinalIgnoreCase)) cubeUnifiedCheck = cb;
    var capturedDef = def;
    cb.Click += delegate {
     bool on = cb.IsChecked == true;
     cb.Content = on ? "On" : "Off";
     cb.Foreground = Brush(on ? "#A9E8CE" : "#8AA0B5");
     string nextVal = capturedDef.Kind == ModFieldKind.Bool
      ? (on ? "true" : "false")
      : (on ? "0" : (capturedDef.Kind == ModFieldKind.GateZeroOne ? "1" : "10"));
     modWorkingValues[capturedDef.Key] = nextVal;
     modFieldsDirty = true;
     if (String.Equals(capturedDef.Key, CubeUnifiedKey, StringComparison.OrdinalIgnoreCase)) ApplyCubeCoupling(CubeUnifiedKey);
     UpdateCardOverrideStyle(capturedDef.Key);
     UpdateModsConfigStatus(null);
    };
    input = cb;
    Grid.SetColumn(input, 1);
    rowGrid.Children.Add(input);
    outer.Children.Add(rowGrid);
   } else if (def.Kind == ModFieldKind.Choice && def.Choices != null && def.Choices.Length > 0) {
    var segPanel = new StackPanel { Orientation = Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center };
    var choiceButtons = new List<KeyValuePair<string, Button>>();
    string selectedChoice = (current ?? def.DefaultValue).Trim();
    var capturedDef = def;
    Action<string> paintChoices = sel => {
     foreach (var pair in choiceButtons) {
      bool active = String.Equals(pair.Key, sel, StringComparison.OrdinalIgnoreCase);
      pair.Value.Background = Brush(active ? "#2A395F" : "#0B1324");
      pair.Value.BorderBrush = Brush(active ? "#E8CB91" : "#36546D");
      pair.Value.Foreground = Brush(active ? "#FFF4DC" : "#8AA0B5");
      pair.Value.FontWeight = active ? FontWeights.SemiBold : FontWeights.Normal;
     }
    };
    foreach (string opt in def.Choices) {
     string choiceVal = opt;
     var btn = new Button {
      Content = FormatChoiceLabel(choiceVal),
      Padding = new Thickness(9, 2, 9, 2),
      FontSize = 10.5,
      Height = 22,
      Margin = new Thickness(choiceButtons.Count == 0 ? 0 : 4, 0, 0, 0),
      BorderThickness = new Thickness(1),
      Cursor = Cursors.Hand,
      IsEnabled = available
     };
     btn.Click += delegate {
      modWorkingValues[capturedDef.Key] = choiceVal;
      modFieldsDirty = true;
      paintChoices(choiceVal);
      UpdateCardOverrideStyle(capturedDef.Key);
      UpdateModsConfigStatus(null);
     };
     choiceButtons.Add(new KeyValuePair<string, Button>(choiceVal, btn));
     segPanel.Children.Add(btn);
    }
    paintChoices(selectedChoice);
    input = segPanel;
    Grid.SetColumn(input, 1);
    rowGrid.Children.Add(input);
    outer.Children.Add(rowGrid);
   } else if (def.Kind == ModFieldKind.Dropdown && def.Choices != null && def.Choices.Length > 0) {
    string selectedChoice = (current ?? def.DefaultValue).Trim();
    var capturedDef = def;
    var pickBtn = new Button {
     Content = FormatChoiceLabel(selectedChoice) + "  ▾",
     MinWidth = 165,
     Height = 23,
     Padding = new Thickness(9, 1, 9, 1),
     FontSize = 10.5,
     Background = Brush("#070D16"),
     BorderBrush = Brush("#36546D"),
     Foreground = Brush("#EEF4F5"),
     Cursor = Cursors.Hand,
     HorizontalContentAlignment = HorizontalAlignment.Center,
     IsEnabled = available
    };
    var menu = new ContextMenu {
     Background = Brush("#0E1629"),
     BorderBrush = Brush("#8C7A58"),
     BorderThickness = new Thickness(1)
    };
    foreach (string opt in def.Choices) {
     string choiceVal = opt;
     var mi = new MenuItem {
      Header = FormatChoiceLabel(choiceVal),
      Foreground = Brush(String.Equals(choiceVal, selectedChoice, StringComparison.OrdinalIgnoreCase) ? "#E8CB91" : "#EEF4F5"),
      Background = Brush("#0E1629"),
      FontWeight = String.Equals(choiceVal, selectedChoice, StringComparison.OrdinalIgnoreCase) ? FontWeights.SemiBold : FontWeights.Normal
     };
     mi.Click += delegate {
      modWorkingValues[capturedDef.Key] = choiceVal;
      modFieldsDirty = true;
      pickBtn.Content = FormatChoiceLabel(choiceVal) + "  ▾";
      foreach (MenuItem item in menu.Items) {
       bool active = String.Equals(Convert.ToString(item.Tag), choiceVal, StringComparison.OrdinalIgnoreCase);
       item.Foreground = Brush(active ? "#E8CB91" : "#EEF4F5");
       item.FontWeight = active ? FontWeights.SemiBold : FontWeights.Normal;
      }
      UpdateCardOverrideStyle(capturedDef.Key);
      UpdateModsConfigStatus(null);
     };
     mi.Tag = choiceVal;
     menu.Items.Add(mi);
    }
    pickBtn.Click += delegate {
     menu.PlacementTarget = pickBtn;
     menu.Placement = PlacementMode.Bottom;
     menu.IsOpen = true;
    };
    input = pickBtn;
    Grid.SetColumn(input, 1);
    rowGrid.Children.Add(input);
    outer.Children.Add(rowGrid);
   } else if (def.Kind == ModFieldKind.Text) {
    var capturedDef = def;
    var tb = new TextBox {
     Text = current ?? def.DefaultValue,
     Width = 110,
     Height = 22,
     Background = Brush("#070D16"),
     Foreground = Brush("#EEF4F5"),
     BorderBrush = Brush("#36546D"),
     Padding = new Thickness(6, 1, 6, 1),
     FontSize = 11.5,
     HorizontalContentAlignment = HorizontalAlignment.Right,
     VerticalContentAlignment = VerticalAlignment.Center,
     IsEnabled = available
    };
    tb.TextChanged += delegate {
     modWorkingValues[capturedDef.Key] = (tb.Text ?? "").Trim();
     modFieldsDirty = true;
     UpdateCardOverrideStyle(capturedDef.Key);
     UpdateModsConfigStatus(null);
    };
    input = tb;
    Grid.SetColumn(input, 1);
    rowGrid.Children.Add(input);
    outer.Children.Add(rowGrid);
   } else {
    var boxWrap = new StackPanel { Orientation = Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center };
    var tb = new TextBox {
     Text = displayCurrent,
     Width = def.Kind == ModFieldKind.Rate ? 78 : 66,
     Height = 22,
     Background = Brush("#070D16"),
     Foreground = Brush("#EEF4F5"),
     BorderBrush = Brush("#36546D"),
     Padding = new Thickness(5, 1, 5, 1),
     FontSize = 11.5,
     HorizontalContentAlignment = HorizontalAlignment.Right,
     VerticalContentAlignment = VerticalAlignment.Center,
     IsEnabled = available
    };
    boxWrap.Children.Add(tb);
    if (!String.IsNullOrEmpty(def.Unit)) {
     boxWrap.Children.Add(new TextBlock { Text = def.Unit, FontSize = 10.5, Foreground = Brush("#C4B38B"), VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(4, 0, 0, 0), MinWidth = 22 });
    }
    input = boxWrap;
    Grid.SetColumn(input, 1);
    rowGrid.Children.Add(input);
    outer.Children.Add(rowGrid);

    double initial = ParseFirstNumeric(displayCurrent, isCubeSlot ? CubeDefaultForKey(def.Key, cubeUnified) : ParseFirstNumeric(def.DefaultValue, effectiveMin));
    double clamped = Math.Max(effectiveMin, Math.Min(effectiveMax, initial));
    var sliderRow = new Grid { Margin = new Thickness(0, 3, 0, 0) };
    sliderRow.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
    sliderRow.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
    sliderRow.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

    var minLabel = new TextBlock {
     Text = FormatSliderBound(effectiveMin, def.Unit, false),
     FontSize = 9.5, Foreground = Brush("#6F879B"), VerticalAlignment = VerticalAlignment.Center,
     Margin = new Thickness(0, 0, 6, 0), MinWidth = 28
    };
    var maxLabel = new TextBlock {
     Text = FormatSliderBound(effectiveMax, def.Unit, !isCubeSlot && def.Max > def.SliderMax),
     FontSize = 9.5, Foreground = Brush("#6F879B"), VerticalAlignment = VerticalAlignment.Center,
     HorizontalAlignment = HorizontalAlignment.Right, Margin = new Thickness(6, 0, 0, 0), MinWidth = 34
    };
    var slider = new Slider {
     Minimum = effectiveMin,
     Maximum = effectiveMax,
     TickFrequency = def.SliderStep,
     SmallChange = def.SliderStep,
     LargeChange = isCubeSlot ? def.SliderStep * 2 : def.SliderStep * 5,
     Value = clamped,
     IsEnabled = available,
     VerticalAlignment = VerticalAlignment.Center
    };
    if (sliderStyle != null) slider.Style = sliderStyle;

    CubeSliderUi cubeUi = null;
    if (isCubeSlot) {
     cubeUi = new CubeSliderUi { Slider = slider, Box = tb, MinLabel = minLabel, MaxLabel = maxLabel };
     cubeSliders[def.Key] = cubeUi;
    }

    bool syncing = false;
    var capturedDef = def;
    slider.ValueChanged += delegate {
     if (syncing || cubeSyncing || (cubeUi != null && cubeUi.Syncing)) return;
     syncing = true;
     try {
      if (isCubeSlot) {
       bool curUnified = GetWorkingCubeUnified();
       int snapped = RoundToCubeStep(slider.Value, CubeCeiling(curUnified));
       tb.Text = snapped.ToString(CultureInfo.InvariantCulture);
       modWorkingValues[capturedDef.Key] = CanonicalCubeSlotValue(capturedDef.Key, curUnified, snapped);
       modFieldsDirty = true;
       ApplyCubeCoupling(capturedDef.Key);
      } else {
       string nextVal = FormatSliderValue(capturedDef, slider.Value);
       tb.Text = nextVal;
       modWorkingValues[capturedDef.Key] = nextVal;
       modFieldsDirty = true;
      }
      UpdateCardOverrideStyle(capturedDef.Key);
      UpdateModsConfigStatus(null);
     } finally { syncing = false; }
    };
    tb.TextChanged += delegate {
     if (syncing || cubeSyncing || (cubeUi != null && cubeUi.Syncing)) return;
     syncing = true;
     try {
      string raw = tb.Text.Trim();
      if (isCubeSlot) {
       bool curUnified = GetWorkingCubeUnified();
       int curCeiling = CubeCeiling(curUnified);
       int typedInt;
       if (String.Equals(raw, "0", StringComparison.Ordinal)) {
        modWorkingValues[capturedDef.Key] = "0";
        double defPos = CubeDefaultForKey(capturedDef.Key, curUnified);
        if (Math.Abs(slider.Value - defPos) > 1e-6) slider.Value = defPos;
        ApplyCubeCoupling(capturedDef.Key);
       } else if (Int32.TryParse(raw, NumberStyles.Integer, CultureInfo.InvariantCulture, out typedInt)) {
        double pos = Math.Max(slider.Minimum, Math.Min(slider.Maximum, typedInt));
        if (Math.Abs(slider.Value - pos) > 1e-6) slider.Value = pos;
        if (typedInt >= CubeMinSlots && typedInt <= curCeiling && (typedInt % CubeStep == 0)) {
         modWorkingValues[capturedDef.Key] = CanonicalCubeSlotValue(capturedDef.Key, curUnified, typedInt);
         ApplyCubeCoupling(capturedDef.Key);
        } else {
         modWorkingValues[capturedDef.Key] = raw;
         UpdateCubeBreakdownUi();
        }
       } else {
        modWorkingValues[capturedDef.Key] = raw;
        UpdateCubeBreakdownUi();
       }
      } else {
       modWorkingValues[capturedDef.Key] = raw;
       double parsed;
       string first = raw;
       int comma = first.IndexOf(',');
       if (comma >= 0) first = first.Substring(0, comma).Trim();
       if (Double.TryParse(first, NumberStyles.Float, CultureInfo.InvariantCulture, out parsed) && !Double.IsNaN(parsed) && !Double.IsInfinity(parsed)) {
        double pos = Math.Max(slider.Minimum, Math.Min(slider.Maximum, parsed));
        if (Math.Abs(slider.Value - pos) > 1e-6) slider.Value = pos;
       }
      }
      modFieldsDirty = true;
      UpdateCardOverrideStyle(capturedDef.Key);
      UpdateModsConfigStatus(null);
     } finally { syncing = false; }
    };

    Grid.SetColumn(minLabel, 0);
    Grid.SetColumn(slider, 1);
    Grid.SetColumn(maxLabel, 2);
    sliderRow.Children.Add(minLabel);
    sliderRow.Children.Add(slider);
    sliderRow.Children.Add(maxLabel);
    outer.Children.Add(sliderRow);
   }

   card.Child = outer;
   modFieldControls[def.Key] = input;
   modFieldCards[def.Key] = card;
   UpdateCardOverrideStyle(def.Key);
   return card;
  }

  static bool ParseGateEnabled(string value) {
   int n;
   return Int32.TryParse((value ?? "").Trim(), NumberStyles.Integer, CultureInfo.InvariantCulture, out n) && n <= 0;
  }

  static string FormatChoiceLabel(string raw) {
   string v = (raw ?? "").Trim();
   if (v.Length == 0) return v;
   if (v.IndexOf('_') >= 0) {
    var words = v.Split(new[] { '_' }, StringSplitOptions.RemoveEmptyEntries)
     .Select(w => Char.ToUpperInvariant(w[0]) + (w.Length > 1 ? w.Substring(1).ToLowerInvariant() : ""));
    return String.Join(" ", words).Replace("Grade1", "Grade 1").Replace("Star", "Star ");
   }
   return Char.ToUpperInvariant(v[0]) + (v.Length > 1 ? v.Substring(1).ToLowerInvariant() : "");
  }

  static string NormalizeValue(ModFieldDef def, string raw) {
   string v = (raw ?? "").Trim();
   if (def.Kind == ModFieldKind.Bool) return String.Equals(v, "true", StringComparison.OrdinalIgnoreCase) ? "true" : "false";
   if (def.Kind == ModFieldKind.Choice || def.Kind == ModFieldKind.Dropdown) return v.ToUpperInvariant();
   if (def.Kind == ModFieldKind.Text) {
    var items = v.Split(new[] { ',' }, StringSplitOptions.RemoveEmptyEntries).Select(p => p.Trim()).Where(p => p.Length > 0);
    return String.Join(",", items);
   }
   if (def.Kind == ModFieldKind.GateZeroOne || def.Kind == ModFieldKind.GateZeroTen) {
    int n;
    if (Int32.TryParse(v, NumberStyles.Integer, CultureInfo.InvariantCulture, out n)) return n.ToString(CultureInfo.InvariantCulture);
    return def.DefaultValue;
   }
   if (def.Kind == ModFieldKind.Int) {
    int n;
    if (Int32.TryParse(v, NumberStyles.Integer, CultureInfo.InvariantCulture, out n)) return n.ToString(CultureInfo.InvariantCulture);
   }
   if (def.Kind == ModFieldKind.Decimal) {
    double d;
    if (Double.TryParse(v, NumberStyles.Float, CultureInfo.InvariantCulture, out d)) return d.ToString("0.##", CultureInfo.InvariantCulture);
   }
   if (def.Kind == ModFieldKind.Rate) {
    var parts = v.Split(new[] { ',' }, StringSplitOptions.RemoveEmptyEntries).Select(p => p.Trim()).ToList();
    if (parts.Count == 1) {
     double d;
     if (Double.TryParse(parts[0], NumberStyles.Float, CultureInfo.InvariantCulture, out d)) {
      string s = d.ToString("0.0#", CultureInfo.InvariantCulture);
      return s + ", " + s;
     }
    } else if (parts.Count >= 2) {
     var formatted = new List<string>();
     bool ok = true;
     foreach (string p in parts) {
      double d;
      if (!Double.TryParse(p, NumberStyles.Float, CultureInfo.InvariantCulture, out d)) { ok = false; break; }
      formatted.Add(d.ToString("0.0#", CultureInfo.InvariantCulture));
     }
     if (ok) return String.Join(", ", formatted);
    }
   }
   return v;
  }

  bool IsFieldOverridden(ModFieldDef def) {
   string baseVal, curVal;
   if (!modBaseValues.TryGetValue(def.Key, out baseVal)) baseVal = def.DefaultValue;
   if (!modWorkingValues.TryGetValue(def.Key, out curVal)) curVal = baseVal;
   return !String.Equals(NormalizeValue(def, baseVal), NormalizeValue(def, curVal), StringComparison.OrdinalIgnoreCase);
  }

  void UpdateCardOverrideStyle(string key) {
   Border card;
   if (!modFieldCards.TryGetValue(key, out card)) return;
   var def = ModFields.FirstOrDefault(f => String.Equals(f.Key, key, StringComparison.OrdinalIgnoreCase));
   if (def == null) return;
   bool changed = IsFieldOverridden(def);
   card.BorderBrush = Brush(changed ? "#D6B878" : "#36546D");
   card.Background = Brush(changed ? "#B01A243A" : "#990F182B");
  }

  void ApplyModPreset(string presetName) {
   bool isDefault = String.Equals(presetName, "Default", StringComparison.OrdinalIgnoreCase);
   var preservedCube = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
   if (!isDefault) {
    foreach (string k in new[] { CubeUnifiedKey, CubeStartKey, CubeMaxKey }) {
     string cur;
     if (modWorkingValues.TryGetValue(k, out cur)) preservedCube[k] = cur;
    }
   }
   // Reset all working values to the current server base defaults first.
   foreach (var def in ModFields) {
    string baseVal;
    modWorkingValues[def.Key] = modBaseValues.TryGetValue(def.Key, out baseVal) ? baseVal : def.DefaultValue;
   }
   Dictionary<string, string> preset;
   if (ModPresets.TryGetValue(presetName, out preset)) {
    foreach (var kv in preset) modWorkingValues[kv.Key] = kv.Value;
   } else {
    // "Default" also clears custom extra overrides so the file returns to clean defaults.
    modExtraOverrides.Clear();
   }
   if (!isDefault) {
    foreach (var kv in preservedCube) modWorkingValues[kv.Key] = kv.Value;
   }
   modFieldsDirty = true;
   if (!String.IsNullOrEmpty(modSearchQuery)) BuildModSearchGrid(modSearchQuery);
   else if (String.Equals(activeModCategory, "Ports", StringComparison.OrdinalIgnoreCase)) SelectModCategory("Stores");
   else BuildModFieldsGrid(activeModCategory);
   UpdateModsConfigStatus("Applied \"" + presetName + "\" preset in editor" + (isDefault ? "" : " (Cube & Inventory kept)") + " — click Save Config to write aetherfall-mods.properties.");
  }

  string ValidateAllModFields() {
   foreach (var def in ModFields) {
    if (IsCubeSlotKey(def.Key)) continue;
    string raw;
    if (!modWorkingValues.TryGetValue(def.Key, out raw)) continue;
    raw = (raw ?? "").Trim();
    if (def.Kind == ModFieldKind.Int) {
     int n;
     if (!Int32.TryParse(raw, NumberStyles.Integer, CultureInfo.InvariantCulture, out n) || n < def.Min || n > def.Max)
      return def.Label + " must be a whole number between " + def.Min.ToString(CultureInfo.InvariantCulture) + " and " + def.Max.ToString(CultureInfo.InvariantCulture) + ".";
    } else if (def.Kind == ModFieldKind.Decimal) {
     double d;
     if (!Double.TryParse(raw, NumberStyles.Float, CultureInfo.InvariantCulture, out d) || Double.IsNaN(d) || Double.IsInfinity(d) || d < def.Min || d > def.Max)
      return def.Label + " must be a number between " + def.Min.ToString(CultureInfo.InvariantCulture) + " and " + def.Max.ToString(CultureInfo.InvariantCulture) + ".";
    } else if ((def.Kind == ModFieldKind.Choice || def.Kind == ModFieldKind.Dropdown) && def.Choices != null && def.Choices.Length > 0) {
     if (!def.Choices.Any(c => String.Equals(c, raw, StringComparison.OrdinalIgnoreCase)))
      return def.Label + " must be one of: " + String.Join(", ", def.Choices) + ".";
    } else if (def.Kind == ModFieldKind.Text) {
     if (String.Equals(def.Key, "gameserver.siege.daily.hours", StringComparison.OrdinalIgnoreCase)) {
      var parts = raw.Split(new[] { ',' }, StringSplitOptions.RemoveEmptyEntries).Select(p => p.Trim()).ToList();
      if (parts.Count == 0) return def.Label + " requires at least one hour (0-23, e.g. 19 or 12,19).";
      foreach (string p in parts) {
       int hr;
       if (!Int32.TryParse(p, NumberStyles.Integer, CultureInfo.InvariantCulture, out hr) || hr < 0 || hr > 23)
        return def.Label + " values must be whole hours between 0 and 23 (comma-separated).";
      }
     }
    } else if (def.Kind == ModFieldKind.Rate) {
     var parts = raw.Split(new[] { ',' }, StringSplitOptions.RemoveEmptyEntries).Select(p => p.Trim()).ToList();
     if (parts.Count == 0) return def.Label + " requires at least one number (e.g. 1.0 or 1.0, 2.0).";
     foreach (string p in parts) {
      double d;
      if (!Double.TryParse(p, NumberStyles.Float, CultureInfo.InvariantCulture, out d) || Double.IsNaN(d) || Double.IsInfinity(d) || d < def.Min || d > def.Max)
       return def.Label + " values must be between " + def.Min.ToString(CultureInfo.InvariantCulture) + " and " + def.Max.ToString(CultureInfo.InvariantCulture) + ".";
     }
    }
   }
   bool cubeUnified = GetWorkingCubeUnified();
   int cubeStart, cubeMax;
   string cubeErr;
   if (!TryParseStrictCubeSlot(CubeStartKey, cubeUnified, out cubeStart, out cubeErr)) return cubeErr;
   if (!TryParseStrictCubeSlot(CubeMaxKey, cubeUnified, out cubeMax, out cubeErr)) return cubeErr;
   if (cubeStart > cubeMax) {
    return "Starting Cube Slots (" + cubeStart + ") cannot be greater than Maximum Allowed Slots (" + cubeMax + ").";
   }
   int popMin, popMax;
   if (Int32.TryParse(modWorkingValues["gameserver.playerbots.population.min"], NumberStyles.Integer, CultureInfo.InvariantCulture, out popMin)
       && Int32.TryParse(modWorkingValues["gameserver.playerbots.population.max"], NumberStyles.Integer, CultureInfo.InvariantCulture, out popMax)
       && popMin > popMax) {
    return "World Bot Target Min cannot be greater than World Bot Target Max.";
   }
   return null;
  }

  void SaveModsConfig() {
   bool isPortsTab = String.Equals(activeModCategory, "Ports", StringComparison.OrdinalIgnoreCase);
   if (isPortsTab) {
    string portSummary;
    if (!SaveServerPortsFromUi(out portSummary)) return;
    if (!modFieldsDirty) return;
   }
   string cfgDir = ResolveGameServerConfigDir();
   if (!Directory.Exists(cfgDir)) {
    UpdateModsConfigStatus("Server config folder was not found.");
    return;
   }
   string err = ValidateAllModFields();
   if (err != null) {
    UpdateModsConfigStatus("Validation error: " + err);
    return;
   }

   // Keep world.max_active >= population.max when the user raises bot population.
   int popMax;
   if (Int32.TryParse(modWorkingValues["gameserver.playerbots.population.max"], NumberStyles.Integer, CultureInfo.InvariantCulture, out popMax)) {
    int baseWorldMax = 500;
    string bw;
    if (modBaseValues.TryGetValue("gameserver.playerbots.world.max_active", out bw)) Int32.TryParse(bw, NumberStyles.Integer, CultureInfo.InvariantCulture, out baseWorldMax);
    if (popMax > baseWorldMax) modExtraOverrides["gameserver.playerbots.world.max_active"] = popMax.ToString(CultureInfo.InvariantCulture);
    else if (modExtraOverrides.ContainsKey("gameserver.playerbots.world.max_active")) modExtraOverrides.Remove("gameserver.playerbots.world.max_active");
   }

   try {
    string filePath = ResolveModsConfigFile();
    var sb = new StringBuilder();
    sb.AppendLine("# ==============================================================================");
    sb.AppendLine("# AION AETHERFALL — MASTER MODS & QUALITY-OF-LIFE CONFIGURATION");
    sb.AppendLine("# ==============================================================================");
    sb.AppendLine("# Managed by Aetherfall Hub (you may also edit this file manually).");
    sb.AppendLine("# Loaded LAST at GameServer startup (overrides module configs and mygs.properties).");
    sb.AppendLine("# Lines starting with '#' are inactive defaults; uncommented lines are active.");
    sb.AppendLine("# Restart GameServer after saving for changes to take effect.");
    sb.AppendLine("# ==============================================================================");
    sb.AppendLine();

    int activeCount = 0;
    foreach (string cat in ModConfigCategories) {
     var catFields = ModFields.Where(f => String.Equals(f.Category, cat, StringComparison.OrdinalIgnoreCase)).ToList();
     if (catFields.Count == 0) continue;
     sb.AppendLine("# ------------------------------------------------------------------------------");
     sb.AppendLine("# " + cat.ToUpperInvariant());
     sb.AppendLine("# ------------------------------------------------------------------------------");
     foreach (var def in catFields) {
      string cur = NormalizeValue(def, modWorkingValues[def.Key]);
      bool overridden = IsFieldOverridden(def);
      if (overridden) {
       sb.AppendLine(def.Key + " = " + cur);
       activeCount++;
      } else {
       sb.AppendLine("#" + def.Key + " = " + cur);
      }
     }
     sb.AppendLine();
    }

    if (modExtraOverrides.Count > 0) {
     sb.AppendLine("# ------------------------------------------------------------------------------");
     sb.AppendLine("# ADDITIONAL MANUAL OVERRIDES");
     sb.AppendLine("# ------------------------------------------------------------------------------");
     foreach (var kv in modExtraOverrides.OrderBy(p => p.Key, StringComparer.OrdinalIgnoreCase)) {
      sb.AppendLine(kv.Key + " = " + kv.Value);
      activeCount++;
     }
     sb.AppendLine();
    }

    string tempPath = filePath + ".tmp";
    try {
     File.WriteAllText(tempPath, sb.ToString(), new UTF8Encoding(false));
     if (File.Exists(filePath)) File.Replace(tempPath, filePath, null);
     else File.Move(tempPath, filePath);
    } finally {
     try { if (File.Exists(tempPath)) File.Delete(tempPath); } catch {}
    }
    modFieldsDirty = false;

    string extraPortSummary = "";
    if (!isPortsTab && portsDirty) {
     if (!SaveServerPortsFromUi(out extraPortSummary)) return;
    }

    bool gsRunning = OriginalInstallation.Listening(ResolveEffectiveServerPorts().GameClient);
    string modMsg = "Saved " + activeCount + " override" + (activeCount == 1 ? "" : "s") + " to aetherfall-mods.properties."
     + (gsRunning ? " Restart GameServer to apply." : " Ready for next GameServer start.");
    if (!String.IsNullOrEmpty(extraPortSummary)) modMsg = extraPortSummary + " Also saved " + activeCount + " mod override" + (activeCount == 1 ? "" : "s") + ".";
    UpdateModsConfigStatus(modMsg);
   } catch (Exception ex) {
    UpdateModsConfigStatus("Save failed: " + ex.Message);
   }
  }

  void OpenModsConfigFile() {
   try {
    if (String.Equals(activeModCategory, "Ports", StringComparison.OrdinalIgnoreCase)) {
     string mygs = Path.Combine(ResolveGameServerConfigDir(), "mygs.properties");
     if (File.Exists(mygs)) { Process.Start(new ProcessStartInfo(mygs) { UseShellExecute = true }); return; }
     OpenFolder(ResolveServerRoot());
     return;
    }
    string filePath = ResolveModsConfigFile();
    if (!File.Exists(filePath)) SaveModsConfig();
    if (File.Exists(filePath)) Process.Start(new ProcessStartInfo(filePath) { UseShellExecute = true });
   } catch (Exception ex) {
    UpdateModsConfigStatus("Could not open file: " + ex.Message);
   }
  }

  void UpdateModsConfigStatus(string explicitMessage) {
   var feedback = Text("ConfigFeedback");
   if (feedback == null) return;
   if (!String.IsNullOrEmpty(explicitMessage)) {
    feedback.Text = explicitMessage;
    return;
   }
   int overrides = ModFields.Count(IsFieldOverridden) + modExtraOverrides.Count;
   bool gsRunning = OriginalInstallation.Listening(ResolveEffectiveServerPorts().GameClient);
   if (!String.IsNullOrEmpty(modSearchQuery)) {
    feedback.Text = lastSearchMatchCount + " match" + (lastSearchMatchCount == 1 ? "" : "es") + " · "
     + overrides + " active override" + (overrides == 1 ? "" : "s") + " · aetherfall-mods.properties";
    return;
   }
   feedback.Text = overrides + " active override" + (overrides == 1 ? "" : "s") + " · aetherfall-mods.properties"
    + (gsRunning ? " (restart GameServer to apply)" : " (applies on next start)");
  }
 }
}
