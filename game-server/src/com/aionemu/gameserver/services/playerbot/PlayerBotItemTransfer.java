package com.aionemu.gameserver.services.playerbot;

import java.sql.SQLException;
import java.text.NumberFormat;
import java.util.*;
import com.aionemu.commons.database.DatabaseFactory;
import com.aionemu.gameserver.GameServer;
import com.aionemu.gameserver.dao.InventoryDAO;
import com.aionemu.gameserver.model.gameobjects.Item;
import com.aionemu.gameserver.model.gameobjects.LetterType;
import com.aionemu.gameserver.model.gameobjects.Persistable.PersistentState;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.templates.item.enums.ItemGroup;
import com.aionemu.gameserver.network.aion.serverpackets.*;
import com.aionemu.gameserver.questEngine.QuestEngine;
import com.aionemu.gameserver.services.CentralMarketRules;
import com.aionemu.gameserver.services.CentralMarketService;
import com.aionemu.gameserver.services.item.ItemPacketService;
import com.aionemu.gameserver.services.mail.MailService;
import com.aionemu.gameserver.utils.PacketSendUtility;
import org.slf4j.LoggerFactory;

/**
 * Companions window item transfer: one whole tradeable stack or a Kinah amount between the owner and an active private
 * companion, anywhere outside combat. Same custody as owner gifts (PlayerBotTradeStore): both inventories are checkpointed,
 * then one transaction moves the row; an unacknowledged commit holds both inventories. Alts outside the party receive items
 * through the native express mail with its normal rules and postage.
 */
public final class PlayerBotItemTransfer {
 public static boolean transferable(Item item) {
  return item != null && item.getObjectId() > 0 && item.getItemCount() > 0 && !item.isEquipped() && item.getItemLocation() == 0
   && !item.getItemTemplate().isKinah() && (item.getPackCount() > 0 || item.isTradeable());
 }
 static String blocker(PlayerBotSession session) {
  if (!PlayerBotWarehouse.privateOwner(session)) return "Item transfer belongs to your own companion; invited world bots keep their own items.";
  if (session.closing()) return "The companion is waiting for dismissal or custody verification.";
  Player owner = session.owner(), bot = session.bot();
  if (GameServer.isShuttingDownSoon()) return "Item transfer is unavailable during shutdown.";
  if (!owner.isOnline() || !owner.isSpawned() || !bot.isSpawned() || !bot.isPlaying()) return "Recruit this companion before moving items.";
  if (!PlayerBotWarehouse.idle(owner) || !PlayerBotWarehouse.idle(bot)) return "Move items while both characters are alive, on the ground and outside combat, casting, trade, looting and item use.";
  return "";
 }
 /** The owner's tradeable bag, for the window's transfer panel. */
 public static List<Map<String, Object>> ownerBag(Player owner) {
  return owner.getInventory().getItems().stream().filter(PlayerBotItemTransfer::transferable).sorted(Comparator.comparingInt(Item::getObjectId))
   .map(PlayerBotItemView::stored).toList();
 }
 /** Only ticket recruits in the same owner's active collection can exchange items. */
 public static boolean collectionCompanion(Player owner, PlayerBotSession session) {
  return owner!=null && !owner.isPlayerBot() && session!=null && session.owner()==owner && session.recruit()
   && PlayerBotWarehouse.privateOwner(session) && PlayerBotService.getInstance().current(session);
 }
 /** A manual collection transfer cannot remove gear promised to a saved build or a current quest/craft. */
 public static boolean companionTransferable(PlayerBotSession session, Item item) {
  return session!=null && collectionCompanion(session.owner(),session) && transferable(item)
   && session.bot().getInventory().getItemByObjId(item.getObjectId())==item
   && !PlayerBotGearPolicy.state(session).generated.contains(item.getObjectId())
   && !PlayerBotGearPolicy.referenced(session.bot(),item) && !PlayerBotCare.worldQuestItem(session.bot(),item.getItemId());
 }
 /** One whole native item stack, directly between two active ticket recruits. The human never takes custody. */
 public static String moveBetween(Player owner, String sourceName, String targetName, int object) {
  var service=PlayerBotService.getInstance();
  var from=service.find(owner,sourceName);var to=service.find(owner,targetName);
  if(from==to || from.bot().getObjectId()==to.bot().getObjectId())throw new IllegalArgumentException("Choose a different ticket recruit to receive the item.");
  var first=from.bot().getObjectId()<to.bot().getObjectId()?from:to;var second=first==from?to:from;
  if(!service.claimTransfer(first))throw new IllegalArgumentException("A companion is busy; wait for its current action and retry.");
  try {
   if(!service.claimTransfer(second))throw new IllegalArgumentException("A companion is busy; wait for its current action and retry.");
   try {synchronized(first) {synchronized(second) {
    if(!collectionCompanion(owner,from) || !collectionCompanion(owner,to))
     throw new IllegalArgumentException("Choose two active ticket recruits from your own collection. Account characters and world bots cannot receive collection items.");
    for(var session:List.of(first,second)) {
     String reason=blocker(session);if(!reason.isEmpty())throw new IllegalArgumentException(reason);
     var interaction=session.bot().getInteractionTask();
     if(interaction!=null && interaction.isInProgress())throw new IllegalArgumentException("Finish the companion's current interaction before moving items.");
    }
    if(object<=0)throw new IllegalArgumentException("Choose an item stack; collection transfers do not move Kinah.");
    Item item=from.bot().getInventory().getItemByObjId(object);
    if(!companionTransferable(from,item))throw new IllegalArgumentException("Choose an earned or gifted, unequipped, tradeable stack that is not saved to a build or needed for a current quest or craft. Generated catch-up gear and managed Stigmas stay with their original recruit.");
    short slot=PlayerBotWarehouse.freeSlot(to.bot().getInventory(),item);
    if(to.bot().getInventory().getItemByObjId(object)!=null)throw new IllegalArgumentException("The destination already contains that native item identity.");
    var fromGear=PlayerBotGearPolicy.state(from);var toGear=PlayerBotGearPolicy.state(to);
    try {
     from.bot().getMoveController().abortMove();to.bot().getMoveController().abortMove();
     commitBetween(first,second,from,to,item,slot);
    }catch(PlayerBotWarehouseStore.Held error) {
     holdBetween(first,second,error);
     throw new IllegalStateException("Collection item persistence needs custody verification; both companions are held. See the server log.",error);
    }catch(SQLException|RuntimeException error) {
     throw new IllegalStateException("Collection item transfer was rolled back; the stack remains with its original companion.",error);
    }
    fromGear.nextGoals=0;toGear.nextGoals=0;
    try{QuestEngine.getInstance().onItemGet(to.bot(),item.getItemId());}
    catch(RuntimeException error){LoggerFactory.getLogger(PlayerBotItemTransfer.class).error("Committed collection transfer quest notification failed",error);}
    return "Moved "+item.getItemTemplate().getName()+" x"+item.getItemCount()+" from "+from.bot().getName()+" to "+to.bot().getName()+".";
   }}}finally{service.completeTransfer(second);}
  }finally{service.completeTransfer(first);}
 }
 private static void commitBetween(PlayerBotSession first, PlayerBotSession second, PlayerBotSession from, PlayerBotSession to, Item item, short slot)throws SQLException {
  long count=item.getItemCount(),oldSlot=item.getEquipmentSlot();int pack=item.getPackCount();
  var pending=new ArrayList<Item>();var metadata=new ArrayList<PlayerBotMetadata.Pending>();
  var connection=DatabaseFactory.getConnection();
  try {
   // Reuse the native custody transaction's acknowledgement state machine: a failed
   // commit, rollback acknowledgement or committed projection holds both actors.
   PlayerBotWarehouseStore.transaction(connection,()->{
    PlayerBotTradeStore.source(connection,from.bot(),item,true);
    for(var session:List.of(first,second)) {
     pending.addAll(InventoryDAO.storeCompanionInventory(connection,session.bot()));
     var rows=PlayerBotMetadata.pending(session.bot().getAccount().getId(),session.bot().getObjectId());
     PlayerBotMetadata.store(connection,rows);metadata.addAll(rows);
    }
    PlayerBotTradeStore.source(connection,from.bot(),item,false);
    try(var s=connection.prepareStatement("SELECT item_unique_id,item_id FROM inventory WHERE item_owner=? AND item_location=0 AND slot=? AND is_equipped=0 AND item_id<>182400001 FOR UPDATE")) {
     s.setInt(1,to.bot().getObjectId());s.setInt(2,slot);
     try(var row=s.executeQuery()){while(row.next()) {
      Item existing=to.bot().getInventory().getItemByObjId(row.getInt(1));
      if(existing==null || existing.getItemId()!=row.getInt(2) || PlayerBotWarehouse.sameSlots(to.bot().getInventory(),existing,item))
       throw new SQLException("Collection destination slot changed");
     }}
    }
    try(var s=connection.prepareStatement("UPDATE inventory SET item_owner=?,slot=?,pack_count=CASE WHEN pack_count>0 THEN -pack_count ELSE pack_count END WHERE item_unique_id=? AND item_owner=? AND item_id=? AND item_location=0 AND item_count=? AND is_equipped=0 AND slot=? AND pack_count=? AND is_soul_bound=?")) {
     s.setInt(1,to.bot().getObjectId());s.setInt(2,slot);s.setInt(3,item.getObjectId());s.setInt(4,from.bot().getObjectId());
     s.setInt(5,item.getItemId());s.setLong(6,count);s.setLong(7,oldSlot);s.setInt(8,pack);s.setBoolean(9,item.isSoulBound());
     if(s.executeUpdate()!=1)throw new SQLException("Collection source custody, count or binding changed");
    }
   },()->{
    InventoryDAO.companionInventoryCommitted(pending);PlayerBotMetadata.committed(metadata);
    if(from.bot().getInventory().remove(item)!=item)throw new IllegalStateException("Committed collection source projection changed");
    item.setEquipmentSlot(slot);if(pack>0)item.setPackCount(-pack);
    if(to.bot().getInventory().add_CharacterTransfer(item)!=item || item.getItemCount()!=count || item.isEquipped()
     || item.getItemLocation()!=0 || item.getEquipmentSlot()!=slot || item.getPackCount()!=(pack>0?-pack:pack))
     throw new IllegalStateException("Committed collection destination could not be projected exactly");
    item.setPersistentState(PersistentState.UPDATED);
   });
  }catch(SQLException|RuntimeException error){InventoryDAO.markCompanionInventoryDirty(first.bot());InventoryDAO.markCompanionInventoryDirty(second.bot());throw error;}
  finally{try{connection.close();}catch(SQLException close){LoggerFactory.getLogger(PlayerBotItemTransfer.class).warn("Collection transfer connection cleanup failed after outcome was determined",close);}}
 }
 private static void holdBetween(PlayerBotSession first, PlayerBotSession second, Exception error) {
  InventoryDAO.quarantineMarketInventory(first.bot().getObjectId());InventoryDAO.quarantineMarketInventory(second.bot().getObjectId());
  first.markClosing();second.markClosing();
  LoggerFactory.getLogger(PlayerBotItemTransfer.class).error("Collection item transfer held for companions {} and {}; native identities retained",first.bot().getObjectId(),second.bot().getObjectId(),error);
 }
 public static String move(Player owner, String name, boolean give, int object, long kinah) {
  var service = PlayerBotService.getInstance();
  var session = service.find(owner, name);
  synchronized (session) {
   if (!service.current(session)) throw new IllegalArgumentException("This companion has left; refresh before retrying.");
   String reason = blocker(session);
   if (!reason.isEmpty()) throw new IllegalArgumentException(reason);
   Player bot = session.bot(), from = give ? owner : bot, to = give ? bot : owner;
   if(!give && PlayerBotGrowth.giveOnly(bot))throw new IllegalArgumentException("Ticket companions keep their items and Kinah. You can give to them, but cannot withdraw.");
   Item item = null;
   if (object > 0) {
    item = from.getInventory().getItemByObjId(object);
    if (!transferable(item)) throw new IllegalArgumentException("Choose an unequipped, tradeable item stack.");
    PlayerBotWarehouse.freeSlot(to.getInventory(), item);
   } else if (kinah <= 0 || kinah > from.getInventory().getKinah()) throw new IllegalArgumentException("Enter a Kinah amount you have.");
   long money = object > 0 ? 0 : kinah;
   bot.getMoveController().abortMove();
   try {
    commit(owner, bot, from, to, item, money);
   } catch (PlayerBotTradeStore.Indeterminate error) {
    PlayerBotTrade.hold(session, error);
    throw new IllegalStateException("Item transfer persistence needs custody verification; see the server log.", error);
   } catch (SQLException | RuntimeException error) {
    LoggerFactory.getLogger(PlayerBotItemTransfer.class).error("Companion item transfer rolled back", error);
    throw new IllegalStateException("Item transfer was rolled back; nothing moved.", error);
   }
   try {
    project(owner, from, to, item, money);
   } catch (RuntimeException error) {
    PlayerBotTrade.hold(session, error);
    throw new IllegalStateException("Item transfer persistence needs custody verification; see the server log.", error);
   }
   String what = item != null ? item.getItemTemplate().getName() + " x" + item.getItemCount() : money + " Kinah";
   return give ? "Gave " + what + " to " + bot.getName() + "." : "Took " + what + " from " + bot.getName() + ".";
  }
 }
 private static void commit(Player owner, Player bot, Player from, Player to, Item item, long money) throws SQLException {
  // Checkpoint both inventories first, exactly as owner gifts do; never mark them committed on failure.
  if (!InventoryDAO.store(owner.getDirtyItemsToUpdate(), owner.getObjectId(), owner.getAccount().getId(),
   owner.getLegion() == null ? null : owner.getLegion().getLegionId())) throw new SQLException("Owner checkpoint failed");
  if (money > 0 && to.getInventory().getKinahItem() == null) to.getInventory().increaseKinah(0);
  try (var c = DatabaseFactory.getConnection()) {
   c.setAutoCommit(false);
   try {
    var pending = InventoryDAO.storeCompanionInventory(c, bot);
    var metadata = PlayerBotMetadata.pending(bot.getAccount().getId(), bot.getObjectId());
    PlayerBotMetadata.store(c, metadata); c.commit(); PlayerBotMetadata.committed(metadata); InventoryDAO.companionInventoryCommitted(pending);
   } catch (SQLException | RuntimeException e) { c.rollback(); InventoryDAO.markCompanionInventoryDirty(bot); throw e; }
  }
  if (to == owner && money > 0 && !InventoryDAO.store(owner.getDirtyItemsToUpdate(), owner.getObjectId(), owner.getAccount().getId(),
   owner.getLegion() == null ? null : owner.getLegion().getLegionId())) throw new SQLException("Owner wallet checkpoint failed");
  try (var c = DatabaseFactory.getConnection()) {
   c.setAutoCommit(false);
   try {
    if (item != null) {
     PlayerBotTradeStore.source(c, from, item, false);
     try (var s = c.prepareStatement("UPDATE inventory SET item_owner=?,slot=0,pack_count=CASE WHEN pack_count>0 THEN -pack_count ELSE pack_count END WHERE item_unique_id=? AND item_owner=? AND item_id=? AND item_location=0 AND item_count=? AND is_equipped=0")) {
      s.setInt(1, to.getObjectId()); s.setInt(2, item.getObjectId()); s.setInt(3, from.getObjectId()); s.setInt(4, item.getItemId()); s.setLong(5, item.getItemCount());
      if (s.executeUpdate() != 1) throw new SQLException("Transfer item custody changed");
     }
    } else {
     long before = from.getInventory().getKinah(), total = PlayerBotTradeStore.balance(to.getInventory().getKinah(), money);
     PlayerBotTradeStore.currency(c, from, from.getInventory().getKinahItem(), before, before - money);
     PlayerBotTradeStore.currency(c, to, to.getInventory().getKinahItem(), to.getInventory().getKinah(), total);
    }
    try { c.commit(); } catch (SQLException e) { throw new PlayerBotTradeStore.Indeterminate(e); }
   } catch (SQLException | RuntimeException e) {
    if (!(e instanceof PlayerBotTradeStore.Indeterminate)) try { c.rollback(); } catch (SQLException cleanup) { e.addSuppressed(cleanup); }
    throw e;
   }
  }
 }
 private static void project(Player owner, Player from, Player to, Item item, long money) {
  if (item != null) {
   from.getInventory().remove(item);
   item.setEquipmentSlot(0); if (item.getPackCount() > 0) item.setPackCount(-item.getPackCount());
   if (to.getInventory().add_CharacterTransfer(item) == null) throw new IllegalStateException("Committed transfer could not be projected");
   item.setPersistentState(PersistentState.UPDATED);
   if (from == owner) PacketSendUtility.sendPacket(owner, new SM_DELETE_ITEM(item.getObjectId()));
   else PacketSendUtility.sendPacket(owner, new SM_INVENTORY_ADD_ITEM(List.of(item), owner, ItemPacketService.ItemAddType.PLAYER_EXCHANGE_GET));
   try { QuestEngine.getInstance().onItemGet(to, item.getItemId()); }
   catch (RuntimeException error) { LoggerFactory.getLogger(PlayerBotItemTransfer.class).error("Committed transfer quest notification failed", error); }
  } else {
   Item a = from.getInventory().getKinahItem(), b = to.getInventory().getKinahItem();
   a.setItemCount(a.getItemCount() - money); b.setItemCount(b.getItemCount() + money);
   a.setPersistentState(PersistentState.UPDATED); b.setPersistentState(PersistentState.UPDATED);
   PacketSendUtility.sendPacket(owner, new SM_INVENTORY_UPDATE_ITEM(owner, owner.getInventory().getKinahItem(), ItemPacketService.ItemUpdateType.INC_PLAYER_EXCHANGE_GET_BACK));
  }
 }
 /** Send one of the owner's stacks (or Kinah) to an alt on this account through the native express mail. */
 public static String sendToAlt(Player owner, String alt, int object, long kinah) {
  var data = owner.getAccount().getPlayerAccDataList().stream().map(d -> d.getPlayerCommonData())
   .filter(c -> c.getPlayerObjId() != owner.getObjectId() && c.getName().equalsIgnoreCase(alt)).findFirst()
   .orElseThrow(() -> new IllegalArgumentException("Choose one of this account's other characters."));
  Item item = object > 0 ? owner.getInventory().getItemByObjId(object) : null;
  if (object > 0 && !transferable(item)) throw new IllegalArgumentException("Choose an unequipped, tradeable item stack.");
  if (object <= 0 && (kinah <= 0 || kinah > owner.getInventory().getKinah())) throw new IllegalArgumentException("Enter a Kinah amount you have.");
  long beforeKinah = owner.getInventory().getKinah();
  MailService.sendMail(owner, data.getName(), "From " + owner.getName(), "Sent from the Companions window.", object > 0 ? object : 0,
   item == null ? 0 : item.getItemCount(), object > 0 ? 0 : kinah, LetterType.EXPRESS);
  boolean sent = item != null ? owner.getInventory().getItemByObjId(object) == null : owner.getInventory().getKinah() < beforeKinah;
  if (!sent) throw new IllegalArgumentException("The mail was not sent; check postage Kinah and the mail rules shown in chat.");
  return "Sent by express mail to " + data.getName() + "'s mailbox.";
 }

 /** Unequipped cube items owned by a private companion (including Ticket Recruits) can be bought by the owner at live Central Market price. */
 public static boolean marketBuyable(PlayerBotSession session, Item item) {
  if (session == null || !PlayerBotWarehouse.privateOwner(session)) return false;
  if (item == null || item.getObjectId() <= 0 || item.getItemCount() <= 0 || item.isEquipped() || item.getItemLocation() != 0) return false;
  var t = item.getItemTemplate();
  if (t == null || t.isKinah() || t.getItemGroup() == ItemGroup.QUEST) return false;
  if (item.getPendingTuneResult() != null) return false;
  return !PlayerBotGearPolicy.referenced(session.bot(), item)
   && (session.bot().getQuestStateList() == null || !PlayerBotCare.worldQuestItem(session.bot(), item.getItemId()));
 }

 public static long marketBuyTotal(Item item, long unitPrice) {
  if (item == null || item.getItemCount() <= 0 || unitPrice <= 0) return 0;
  return CentralMarketRules.total(unitPrice, item.getItemCount());
 }

 /** Atomically buys one whole stack from an active private companion at its live Central Market price. */
 public static String buyFromCompanion(Player owner, String name, int object) {
  var service = PlayerBotService.getInstance();
  var session = service.find(owner, name);
  synchronized (session) {
   if (!service.current(session)) throw new IllegalArgumentException("This companion has left; refresh before retrying.");
   String reason = blocker(session);
   if (!reason.isEmpty()) throw new IllegalArgumentException(reason);
   if (object <= 0) throw new IllegalArgumentException("Choose an item to buy.");
   Player bot = session.bot();
   Item item = bot.getInventory().getItemByObjId(object);
   if (!marketBuyable(session, item))
    throw new IllegalArgumentException("Choose an unequipped item from this companion's bag that is not saved to a build or required for a quest.");
   long unitPrice = CentralMarketService.liveUnitPrice(item);
   if (unitPrice <= 0) throw new IllegalArgumentException("Unable to appraise this item's Central Market price.");
   long totalPrice = marketBuyTotal(item, unitPrice);
   if (owner.getInventory().getKinah() < totalPrice)
    throw new IllegalArgumentException("You need " + NumberFormat.getIntegerInstance(Locale.US).format(totalPrice) + " Kinah to buy " + item.getItemTemplate().getName() + " at Central Market price.");
   PlayerBotWarehouse.freeSlot(owner.getInventory(), item);
   bot.getMoveController().abortMove();
   try {
    commitPurchase(owner, bot, item, totalPrice);
   } catch (PlayerBotTradeStore.Indeterminate error) {
    PlayerBotTrade.hold(session, error);
    throw new IllegalStateException("Companion purchase persistence needs custody verification; see the server log.", error);
   } catch (SQLException | RuntimeException error) {
    LoggerFactory.getLogger(PlayerBotItemTransfer.class).error("Companion market purchase rolled back", error);
    throw new IllegalStateException("Companion purchase was rolled back; nothing moved.", error);
   }
   try {
    projectPurchase(owner, bot, item, totalPrice);
   } catch (RuntimeException error) {
    PlayerBotTrade.hold(session, error);
    throw new IllegalStateException("Companion purchase persistence needs custody verification; see the server log.", error);
   }
   PlayerBotGearPolicy.state(session).nextGoals = 0;
   String what = item.getItemTemplate().getName() + (item.getItemCount() > 1 ? " x" + item.getItemCount() : "");
   return "Bought " + what + " from " + bot.getName() + " for " + NumberFormat.getIntegerInstance(Locale.US).format(totalPrice) + " Kinah (Central Market price).";
  }
 }

 private static void commitPurchase(Player owner, Player bot, Item item, long price) throws SQLException {
  if (!InventoryDAO.store(owner.getDirtyItemsToUpdate(), owner.getObjectId(), owner.getAccount().getId(),
   owner.getLegion() == null ? null : owner.getLegion().getLegionId())) throw new SQLException("Owner checkpoint failed");
  if (bot.getInventory().getKinahItem() == null) bot.getInventory().increaseKinah(0);
  try (var c = DatabaseFactory.getConnection()) {
   c.setAutoCommit(false);
   try {
    var pending = InventoryDAO.storeCompanionInventory(c, bot);
    var metadata = PlayerBotMetadata.pending(bot.getAccount().getId(), bot.getObjectId());
    PlayerBotMetadata.store(c, metadata); c.commit(); PlayerBotMetadata.committed(metadata); InventoryDAO.companionInventoryCommitted(pending);
   } catch (SQLException | RuntimeException e) { c.rollback(); InventoryDAO.markCompanionInventoryDirty(bot); throw e; }
  }
  try (var c = DatabaseFactory.getConnection()) {
   c.setAutoCommit(false);
   try {
    PlayerBotTradeStore.source(c, bot, item, false);
    long ownerBefore = owner.getInventory().getKinah(), botBefore = bot.getInventory().getKinah();
    long botAfter = PlayerBotTradeStore.balance(botBefore, price);
    if (ownerBefore < price) throw new SQLException("Owner Kinah changed");
    PlayerBotTradeStore.currency(c, owner, owner.getInventory().getKinahItem(), ownerBefore, ownerBefore - price);
    PlayerBotTradeStore.currency(c, bot, bot.getInventory().getKinahItem(), botBefore, botAfter);
    try (var s = c.prepareStatement("UPDATE inventory SET item_owner=?,slot=0,is_soul_bound=0,pack_count=CASE WHEN pack_count>0 THEN -pack_count ELSE pack_count END WHERE item_unique_id=? AND item_owner=? AND item_id=? AND item_location=0 AND item_count=? AND is_equipped=0")) {
     s.setInt(1, owner.getObjectId()); s.setInt(2, item.getObjectId()); s.setInt(3, bot.getObjectId());
     s.setInt(4, item.getItemId()); s.setLong(5, item.getItemCount());
     if (s.executeUpdate() != 1) throw new SQLException("Purchase item custody changed");
    }
    try { c.commit(); } catch (SQLException e) { throw new PlayerBotTradeStore.Indeterminate(e); }
   } catch (SQLException | RuntimeException e) {
    if (!(e instanceof PlayerBotTradeStore.Indeterminate)) try { c.rollback(); } catch (SQLException cleanup) { e.addSuppressed(cleanup); }
    throw e;
   }
  }
 }

 private static void projectPurchase(Player owner, Player bot, Item item, long price) {
  bot.getInventory().remove(item);
  item.setSoulBound(false);
  item.setEquipmentSlot(0);
  if (item.getPackCount() > 0) item.setPackCount(-item.getPackCount());
  if (owner.getInventory().add_CharacterTransfer(item) == null) throw new IllegalStateException("Committed purchase could not be projected");
  item.setPersistentState(PersistentState.UPDATED);
  Item ownerKinah = owner.getInventory().getKinahItem(), botKinah = bot.getInventory().getKinahItem();
  ownerKinah.setItemCount(ownerKinah.getItemCount() - price);
  botKinah.setItemCount(botKinah.getItemCount() + price);
  ownerKinah.setPersistentState(PersistentState.UPDATED);
  botKinah.setPersistentState(PersistentState.UPDATED);
  PacketSendUtility.sendPacket(owner, new SM_INVENTORY_ADD_ITEM(List.of(item), owner, ItemPacketService.ItemAddType.PLAYER_EXCHANGE_GET));
  PacketSendUtility.sendPacket(owner, new SM_INVENTORY_UPDATE_ITEM(owner, ownerKinah, ItemPacketService.ItemUpdateType.DEC_KINAH_BUY));
  try { QuestEngine.getInstance().onItemGet(owner, item.getItemId()); }
  catch (RuntimeException error) { LoggerFactory.getLogger(PlayerBotItemTransfer.class).error("Committed purchase quest notification failed", error); }
 }
 private PlayerBotItemTransfer() {}
}
