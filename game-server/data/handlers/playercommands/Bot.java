package playercommands;

import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.aionemu.gameserver.model.PlayerClass;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.services.playerbot.*;
import com.aionemu.gameserver.services.playerbot.PlayerBotRules.Order;
import com.aionemu.gameserver.services.playerbot.PlayerBotRules.Role;
import com.aionemu.gameserver.utils.chathandlers.PlayerCommand;

/** Ordinary players control only their own companions. */
public final class Bot extends PlayerCommand {
	public Bot() {
		super("bot", "Recruit and control your PvE player companions.", """
			worldpool <count> - Maintain an independent population; 0 pauses it without deleting progress.
            world <name> - Release your active Temporary Bot into independent world life.
            worldoff <name> - Withdraw a manually released world bot to your dedicated roster.
            worldstats - Show actual spawned bots, target, remaining count, factions and maps.
            worldlist [page] [here] - Show 20 spawned bots with coordinates; here limits to your map/instance.
            shop <name> - List a nearby world bot's surplus equipment and prices.
            buy <name> <object-id> [count] - Open a quoted native trade; add the stated Kinah and confirm.
            list - List your offline characters and active companion status.
			add <name> - Recruit an offline character from your account into your party.
			create <name> <starting-class> - Create a normal level-1 character and recruit if eligible.
			generate <name> <class> - Create a companion at your level in a separate roster, without a character slot.
			dismiss <name|all> - Save and dismiss companions.
			summon [name|all] - Revive and summon the companion you have targeted, otherwise the whole party. Use while alive and out of combat.
			follow|stay|guard|passive [name|all] - Change companion orders (default all).
			Follow interrupts activity and pulls companions to you; regroup out of combat or use Attack to resume.
			formation circle|box|line|spread - Arrange following companions around you; regroup after combat.
			attack [name|all] - Attack your selected hostile PvE NPC.
			pull - Your tank companion tags your selected monster and brings it back to you; the others wait.
			mark kill|cc|fear|clear - Mark your selected monster: kill = focus it, cc = keep it asleep and leave it alone, fear = Spiritmaster keeps it feared (or use native Skull brand).
			role <name> <tank|healer|support|melee|ranged> - Set combat role.
			aoe <on|off> [name|all] - Enable or disable area attacks (default off).
			supplies <on|off> [name|all] - Use the companion's recovery consumables (default on).
			gear <on|off> [name|all] - Automatically equip compatible upgrades from the bot's cube (new companions: on).
			loot <on|off> [name|all] - Collect eligible nearby corpse loot after combat (default off; rolls/bids pass).
			inventory <name> - List the companion's items and object IDs.
			mail <name> [list [page]|read|take|delete <mail-id>|senditem <object-id>|sendkinah <amount>] - Own companion mail at a regular mailbox; native postage applies.
			legionbank <name> [list [page]|deposit <object-id>] - Own companion whole-stack deposits into your shared legion warehouse.
            bank <name> [list [page]|deposit <object-id>|withdraw <object-id>] - Own companion's private warehouse; both characters must be near its keeper and idle.
			gearpolicy <name> <EARNED|STARTER|GENERATED> <AUTO|TANK|HEALER|DAMAGE|SUPPORT> <quality> <level|0> <ratio> <weapon|AUTO> <vendors:true|false> <PASS|UPGRADES|ALL> - Equipment acquisition and choices.
			equip <name> <item-object-id> <slot> - Equip a cube item using normal character rules.
			weapon_switch <name> (or .bot <name> Weapon_Switch) - Swap main and off-hand weapon sets.
			quests <name> - Show the companion's active quest progress.
			mission <name> <quest-id|0> - Walk to supported same-map objectives and turn-in NPCs; 0 cancels.
			share <quest-id> [name|all] - Share one of your eligible quests with companions.
			questing <on|off> [name|all] - Accept quests at NPCs near you and turn in ready quests (new companions: on).
			answer <name> <quest-id> yes|no - Help with or decline a specific catch-up quest.
			enchant|salvage <on|off> [name|all] - Use the bot's own stones/Kinah or extract expendable new loot (default off).
			partysync <on|off> [name|all] - Synchronize eligible quests completed together with you (default on).
			questcombat <on|off> [name|all] - Nearby coordinated quest combat; tanks lead isolated pulls (default on).
			""");
	}

	@Override public void execute(Player owner, String... params) {
		PlayerBotService service = PlayerBotService.getInstance();
		try {
			if (PlayerBotFormationLayout.command(owner, params)) return;
			if (params.length == 0 || params[0].equalsIgnoreCase("help")) { sendInfo(owner); return; }
			switch (params[0].toLowerCase(Locale.ROOT)) {
				case "list", "status" -> {
					for (var session : service.companions(owner)) sendInfo(owner, session.describe());
					for (var data : owner.getAccount().getPlayerAccDataList()) {
						var c = data.getPlayerCommonData();
						if (c.getPlayerObjId() != owner.getObjectId()) sendInfo(owner, c.getName() + " Lv" + c.getLevel() + " " + c.getPlayerClass()
							+ (PlayerBotLease.isReserved(c.getPlayerObjId()) ? " (reserved)" : " (available if eligible)"));
					}
					for (var generated : PlayerBotRoster.list(owner.getAccount().getId()))
						sendInfo(owner, "Generated: " + (generated.name() == null ? "id " + generated.id() : generated.name())
							+ (generated.ready() ? " (available if eligible)" : " (pending creation; check server logs)"));
				}
				case "add", "recruit" -> { require(params, 2); service.recruit(owner, params[1]); }
				case "create" -> { require(params, 3); service.create(owner, params[1], PlayerClass.valueOf(params[2].toUpperCase(Locale.ROOT))); }
				case "generate" -> { require(params, 3); service.generate(owner, params[1], PlayerClass.valueOf(params[2].toUpperCase(Locale.ROOT))); }
				case "shop" -> { require(params,2);com.aionemu.gameserver.services.playerbot.PlayerBotWorldTrade.shop(owner,params[1]); }
				case "buy" -> { if(params.length<3 || params.length>4)throw new IllegalArgumentException("Use .bot buy <world bot> <object ID> [count].");com.aionemu.gameserver.services.playerbot.PlayerBotWorldTrade.buy(owner,params[1],Integer.parseInt(params[2]),params.length>3?Long.parseLong(params[3]):1); }
				case "worldpool" -> { require(params,2);service.worldPopulation(owner,Integer.parseInt(params[1])); }
				case "world" -> { require(params,2);service.publishWorldBot(owner,params[1]); }
				case "worldoff" -> { require(params,2);service.withdrawWorldBot(owner,params[1]); }
				case "worldstats" -> service.worldStats(owner).forEach(line->sendInfo(owner,line));
				case "worldlist" -> service.worldBots(owner,params.length>1 && !params[1].equalsIgnoreCase("here")?Integer.parseInt(params[1]):1,java.util.Arrays.stream(params).anyMatch(p->p.equalsIgnoreCase("here"))).forEach(line->sendInfo(owner,line));
				case "dismiss", "remove" -> {
					require(params, 2);
					if (params[1].equalsIgnoreCase("all")) service.dismissAll(owner); else service.dismiss(owner, params[1]);
				}
				case "summon" -> { PlayerBotTravel.summonAll(PlayerBotRecovery.selected(owner, params.length > 1 ? params[1] : "all")); sendInfo(owner, "Companions revived and summoned near you."); }
				case "answer" -> {
					require(params, 4); if (!params[3].equalsIgnoreCase("yes") && !params[3].equalsIgnoreCase("no")) throw new IllegalArgumentException("Answer yes or no.");
					PlayerBotQuestSync.answer(service.find(owner, params[1]), Integer.parseInt(params[2]), params[3].equalsIgnoreCase("yes"));
				}
				case "follow", "stay", "guard", "passive" -> {
					Order order = Order.valueOf(params[0].toUpperCase(Locale.ROOT));
					var result = PlayerBotSession.applyEach(selected(service, owner, params.length > 1 ? params[1] : "all"), s -> s.command(order));
					sendInfo(owner, result.format(order == Order.FOLLOW
						? "Companions will withdraw and follow you. Regroup out of combat or use Attack to resume combat."
						: "Companion order: " + order + "."));
				}
				case "attack" -> {
					var result = PlayerBotSession.applyEach(selected(service, owner, params.length > 1 ? params[1] : "all"), PlayerBotSession::attackSelectedTarget);
					sendInfo(owner, result.format("Companions will attack your selected PvE target."));
				}
				case "pull" -> sendInfo(owner, PlayerBotMarks.pull(owner, service.companions(owner)));
				case "mark" -> { require(params, 2); sendInfo(owner, PlayerBotMarks.mark(owner, service.companions(owner), params[1].toLowerCase(Locale.ROOT))); }
				case "role" -> { require(params, 3); service.find(owner, params[1]).setRole(Role.valueOf(params[2].toUpperCase(Locale.ROOT))); sendInfo(owner, "Companion role updated."); }
				case "inventory" -> { require(params, 2); service.find(owner, params[1]).inventory().forEach(line -> sendInfo(owner, line)); }
				case "mail" -> {
                    if(params.length<2 || params.length>4)throw new IllegalArgumentException("Use .bot mail <name> [list [page]|read <mail-id>|take <mail-id>|delete <mail-id>|senditem <item-object-id>|sendkinah <amount>].");
                    String operation=params.length>2?params[2].toLowerCase(Locale.ROOT):"list";
                    if(!Set.of("list","read","take","delete","senditem","sendkinah").contains(operation) || !operation.equals("list") && params.length!=4)throw new IllegalArgumentException("Choose list, read, take, delete, senditem or sendkinah with its ID/amount.");
                    sendInfo(owner,PlayerBotMail.request(owner,params[1],operation,operation.equals("sendkinah")?0:params.length>3?Integer.parseInt(params[3]):1,operation.equals("sendkinah")?Long.parseLong(params[3]):0));
                }
				case "legionbank", "gb" -> {
                    if(params.length<2 || params.length>4)throw new IllegalArgumentException("Use .bot legionbank <name> [list [page]|deposit <object-id>].");
                    String operation=params.length>2?params[2].toLowerCase(Locale.ROOT):"list";
                    if(operation.equals("list"))PlayerBotLegionStorage.list(owner,params[1],params.length==4?Integer.parseInt(params[3]):1).forEach(line->sendInfo(owner,line));
                    else if(operation.equals("deposit") && params.length==4)sendInfo(owner,PlayerBotLegionStorage.deposit(owner,params[1],Integer.parseInt(params[3])));
                    else throw new IllegalArgumentException("Choose list or deposit <object-id>. Legion withdrawal is not part of this command.");
                }
                case "bank" -> {
					if(params.length<2 || params.length>4)throw new IllegalArgumentException("Use .bot bank <name> [list [page]|deposit <object-id>|withdraw <object-id>].");
					String operation=params.length>2?params[2].toLowerCase(Locale.ROOT):"list";
					if(operation.equals("list"))PlayerBotWarehouse.list(owner,params[1],params.length==4?Integer.parseInt(params[3]):1).forEach(line->sendInfo(owner,line));
					else if((operation.equals("deposit") || operation.equals("withdraw")) && params.length==4)
						sendInfo(owner,PlayerBotWarehouse.move(owner,params[1],operation.equals("deposit"),Integer.parseInt(params[3])));
					else throw new IllegalArgumentException("Use list, deposit <object-id> or withdraw <object-id>.");
				}
				case "gearpolicy" -> { require(params, 10); PlayerBotGearPolicy.configure(service.find(owner, params[1]), params[2].toUpperCase(Locale.ROOT), params[3].toUpperCase(Locale.ROOT),
					params[4].toUpperCase(Locale.ROOT), params[5], params[6], params[7].toUpperCase(Locale.ROOT), params[8].toLowerCase(Locale.ROOT), params[9].toUpperCase(Locale.ROOT)); sendInfo(owner, "Companion equipment policy saved."); }
				case "quests" -> {
					require(params, 2);
					var companion = service.find(owner, params[1]).bot();
					for (var quest : companion.getQuestStateList().getUncompletedQuests()) {
						var row = PlayerBotQuestJournal.describe(owner, companion, quest);
						sendInfo(owner, companion.getName() + ": " + row.get("name") + " (#" + quest.getQuestId() + ") Â· " + (Boolean.TRUE.equals(row.get("ready")) ? "Ready to turn in" : quest.getStatus()) + ". " + row.get("guidance"));
						for (Object destination : (List<?>) row.get("destinations")) {
							var location = (java.util.Map<?, ?>) destination;
							sendInfo(owner, "NPC " + location.get("name") + " Â· X " + location.get("x") + ", Y " + location.get("y") + ", Z " + location.get("z") + " Â· " + location.get("distance") + " m away.");
						}
					}
				}
				case "share" -> {
					if (params.length < 2 || params.length > 3) throw new IllegalArgumentException("Use .bot share <quest-id> [name|all].");
					int id = Integer.parseInt(params[1]);
					for (var session : selected(service, owner, params.length > 2 ? params[2] : "all"))
						sendInfo(owner, session.bot().getName() + (service.acceptSharedQuest(owner, session.bot(), id) ? " accepted quest " : " cannot accept quest ") + id + ".");
				}
				case "mission" -> { require(params, 3); service.find(owner, params[1]).mission(Integer.parseInt(params[2])); sendInfo(owner, "Companion mission updated."); }
				case "equip" -> {
					require(params, 4);
					service.find(owner, params[1]).equip(Integer.parseInt(params[2]), com.aionemu.gameserver.model.items.ItemSlot.valueOf(params[3].toUpperCase(Locale.ROOT)));
					sendInfo(owner, "Companion equipment updated.");
				}
				case "weapon_switch", "weaponswitch", "swapweapon" -> {
					require(params, 2);
					service.find(owner, params[1]).switchWeapons();
					sendInfo(owner, "Companion weapon set switched.");
				}
				case "aoe", "supplies", "gear", "loot", "questing", "enchant", "salvage", "partysync", "questcombat" -> {
					if (params.length < 2 || params.length > 3) throw new IllegalArgumentException("Use .bot " + params[0] + " on|off [name|all].");
					if (!params[1].equalsIgnoreCase("on") && !params[1].equalsIgnoreCase("off")) throw new IllegalArgumentException("Use .bot " + params[0] + " on|off [name|all].");
					for (var session : selected(service, owner, params.length > 2 ? params[2] : "all")) {
						if (params[0].equalsIgnoreCase("aoe")) session.setAreaSkills(params[1].equalsIgnoreCase("on"));
						else if (params[0].equalsIgnoreCase("supplies")) session.setConsumables(params[1].equalsIgnoreCase("on"));
						else if (params[0].equalsIgnoreCase("gear")) session.setAutoGear(params[1].equalsIgnoreCase("on"));
						else if (params[0].equalsIgnoreCase("questing")) session.setQuesting(params[1].equalsIgnoreCase("on"));
						else if (params[0].equalsIgnoreCase("questcombat")) PlayerBotPartyBehavior.configure(session, params[1].equalsIgnoreCase("on"));
						else if (params[0].equalsIgnoreCase("enchant") || params[0].equalsIgnoreCase("salvage") || params[0].equalsIgnoreCase("partysync"))
							PlayerBotQuestSync.setCare(session, params[0].equalsIgnoreCase("partysync") ? "partySync" : params[0].toLowerCase(Locale.ROOT), params[1].equalsIgnoreCase("on"));
						else session.setAutoLoot(params[1].equalsIgnoreCase("on"));
					}
					sendInfo(owner, "Companion " + params[0] + ": " + params[1] + ".");
				}
				default -> {
					if (params.length == 2 && (params[1].equalsIgnoreCase("weapon_switch")
						|| params[1].equalsIgnoreCase("weaponswitch") || params[1].equalsIgnoreCase("swapweapon"))) {
						service.find(owner, params[0]).switchWeapons();
						sendInfo(owner, "Companion weapon set switched.");
						return;
					}
					sendInfo(owner);
				}
			}
		} catch (IllegalArgumentException e) { sendInfo(owner, e.getMessage() + " Use .bot help."); }
		catch (IllegalStateException e) {
			org.slf4j.LoggerFactory.getLogger(Bot.class).error("Companion command failed for {}", owner.getObjectId(), e);
			sendInfo(owner, "The companion request could not be completed. Check the server logs before retrying.");
		}
	}

	private static List<PlayerBotSession> selected(PlayerBotService service, Player owner, String name) {
		List<PlayerBotSession> result = name.equalsIgnoreCase("all") ? service.companions(owner) : List.of(service.find(owner, name));
		if (result.isEmpty()) throw new IllegalArgumentException("Recruit a companion with .bot add <name> first.");
		return result;
	}
	private static void require(String[] params, int count) { if (params.length != count) throw new IllegalArgumentException("Invalid command arguments."); }
}
