package com.aionemu.gameserver.services.playerbot;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import com.aionemu.gameserver.configs.main.PlayerBotConfig;
import com.aionemu.gameserver.dao.PlayerDAO;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.team.TeamType;
import com.aionemu.gameserver.services.AccountService;
import com.aionemu.gameserver.services.player.PlayerLeaveWorldService;
import com.aionemu.gameserver.services.playerbot.PlayerBotRules.*;
import com.aionemu.gameserver.world.World;

/** Account-owned bookmarks and mixed companion parties; character progress stays
 * in native persistence, never copied into a preset or converted into a new bot.
 */
public final class PlayerBotPresets {
 private static final Store STORE=new Store(Path.of("config/playerbots/saved-parties"));
 static final int MAX_PRESETS=20;
 public record Member(int id,String name,boolean temporary,Role role,Order order) {
  public Member { if(id<=0 || name==null || name.isBlank() || role==null || order==null)throw new IllegalArgumentException("Invalid saved companion."); }
 }
 public record Preset(String id,String name,List<Member> members) {
  public Preset {
   if(id==null || !id.matches("[a-f0-9]{32}") || name==null || name.isBlank() || name.length()>40 || name.chars().anyMatch(Character::isISOControl))throw new IllegalArgumentException("Use a party name of 1–40 characters.");
   members=List.copyOf(members);if(members.isEmpty() || members.size()>PlayerBotRaidPolicy.MAX_COMPANIONS || members.stream().map(Member::id).distinct().count()!=members.size())throw new IllegalArgumentException("Save between one and 23 different companions.");
  }
 }
 record Document(int account,Set<Integer> saved,List<Preset> presets) {
  Document { saved=Set.copyOf(saved);presets=List.copyOf(presets);if(account<=0 || saved.stream().anyMatch(i->i<=0) || presets.size()>MAX_PRESETS || presets.stream().map(Preset::id).distinct().count()!=presets.size())throw new IllegalArgumentException("Invalid saved-party data."); }
 }
 static final class Store {
  private final Path directory;
  Store(Path directory){this.directory=directory.toAbsolutePath().normalize();}
  private Path path(int account){if(account<=0)throw new IllegalArgumentException("Invalid account.");return directory.resolve("account-"+account+".json");}
  synchronized Document load(int account)throws IOException {
   return PlayerBotRepository.load(account);
  }
  synchronized void write(Document document)throws IOException {
   PlayerBotRepository.save(document);
  }
  synchronized void saveBot(int account,int id)throws IOException {var doc=load(account);var saved=new HashSet<>(doc.saved());saved.add(id);write(new Document(account,saved,doc.presets()));}
  synchronized Preset saveParty(int account,String name,List<Member> members)throws IOException {
   var doc=load(account);var current=doc.presets().stream().filter(p->p.name().equalsIgnoreCase(name.strip())).findFirst().orElse(null);
   var preset=new Preset(current==null ? UUID.randomUUID().toString().replace("-","") : current.id(),name.strip(),members);
   if(current==null && doc.presets().size()>=MAX_PRESETS)throw new IllegalArgumentException("You can save up to 20 party presets.");
   var presets=new ArrayList<>(doc.presets());presets.removeIf(p->p.id().equals(preset.id()));presets.add(preset);var saved=new HashSet<>(doc.saved());for(var m:members)if(m.temporary())saved.add(m.id());write(new Document(account,saved,presets));return preset;
  }
  synchronized Preset edit(int account,String id,String name,List<Member> members)throws IOException {
   var doc=load(account);if(doc.presets().stream().noneMatch(p->p.id().equals(id)))throw new IllegalArgumentException("That party preset no longer exists.");
   if(doc.presets().stream().anyMatch(p->!p.id().equals(id) && p.name().equalsIgnoreCase(name.strip())))throw new IllegalArgumentException("Another saved party already uses that name.");
   var preset=new Preset(id,name.strip(),members);var presets=new ArrayList<Preset>();for(var p:doc.presets())presets.add(p.id().equals(id) ? preset : p);
   var saved=new HashSet<>(doc.saved());for(var m:members)if(m.temporary())saved.add(m.id());write(new Document(account,saved,presets));return preset;
  }
  synchronized void remove(int account,String id)throws IOException {var doc=load(account);var presets=new ArrayList<>(doc.presets());if(!presets.removeIf(p->p.id().equals(id)))throw new IllegalArgumentException("That party preset no longer exists.");write(new Document(account,doc.saved(),presets));}
 }
 public static Map<String,Object> snapshot(Player owner) {
  try{
   var doc=STORE.load(owner.getAccount().getId());
   var memberIds=new HashSet<Integer>();
   for(var preset:doc.presets())for(var member:preset.members())memberIds.add(member.id());
   var memberRaces=PlayerBotRoster.races(memberIds);
   var visible=new ArrayList<Preset>();
   for(var preset:doc.presets())if(preset.members().stream().allMatch(m->{var r=memberRaces.get(m.id());return r==null || r==owner.getRace();}))visible.add(preset);
   return Map.of("savedBots",doc.saved().stream().sorted().toList(),"presets",List.copyOf(visible),"presetLimit",MAX_PRESETS,"presetCountTotal",doc.presets().size(),"otherFactionPresets",doc.presets().size()-visible.size());
  }
  catch(IOException e){throw new IllegalArgumentException(e.getMessage(),e);}
 }
 private static void checkpoint(PlayerBotSession session)throws Exception {
  if(session.closing())throw new IllegalArgumentException(session.bot().getName()+" is waiting for a save retry.");
  // Read the persisted home instead of saving a temporary/private-instance position.
  var data=AccountService.loadPlayerAccountData(session.bot().getObjectId());if(data==null)throw new IllegalStateException("The saved companion character is missing.");
  var home=data.getPlayerCommonData();PlayerBotPersistence.save(session.bot(),new PlayerBotPersistence.Home(home.getMapId(),home.getX(),home.getY(),home.getZ(),home.getHeading(),home.getWorldOwnerId()));
 }
 public static String saveBot(Player owner,String name) {
  synchronized(PlayerBotService.getInstance()) {
   var entry=PlayerBotRoster.list(owner.getAccount().getId()).stream().filter(e->e.ready() && name.equalsIgnoreCase(e.name())).findFirst().orElseThrow(()->new IllegalArgumentException("Choose one of your Temporary Bots to save."));
   try {
    var active=PlayerBotService.getInstance().companions(owner).stream().filter(s->s.bot().getObjectId()==entry.id()).findFirst().orElse(null);
    if(active!=null)synchronized(active){checkpoint(active);}
    STORE.saveBot(owner.getAccount().getId(),entry.id());return "Saved Temporary Bot "+entry.name()+". Recruit it again from Saved bots; its equipment, skills and quests are retained.";
   }catch(Exception e){throw failure("Could not save this Temporary Bot",e);}
  }
 }
 public static String saveParty(Player owner,String name) {
  synchronized(PlayerBotService.getInstance()) {
   var sessions=PlayerBotService.getInstance().companions(owner);sessions.forEach(PlayerBotSession::requirePrivateCompanion);if(sessions.isEmpty())throw new IllegalArgumentException("Recruit a party before saving a preset.");
   List<Member> members=new ArrayList<>();
   try {
    for(var session:sessions)synchronized(session){if(session.generated())checkpoint(session);var state=session.snapshot();members.add(new Member(session.bot().getObjectId(),session.bot().getName(),session.generated(),session.combatRole(),Order.valueOf(state.get("order").toString())));}
    var preset=STORE.saveParty(owner.getAccount().getId(),name,members);return "Saved party preset "+preset.name()+" ("+members.size()+" companions).";
   }catch(Exception e){throw failure("Could not save this party preset",e);}
  }
 }
 /** Rename a saved party and set its members, roles and orders; members must be this account's characters or Temporary Bots. */
 public static String editParty(Player owner,String id,String name,String spec) {
  if(!id.matches("[a-f0-9]{32}") || spec.length()>2048)throw new IllegalArgumentException("Choose a saved party.");
  var roster=PlayerBotRoster.list(owner.getAccount().getId());List<Member> members=new ArrayList<>();
  var requestedIds=new HashSet<Integer>();
  for(String part:spec.split(",")){String[] f=part.split(":");if(f.length!=3)throw new IllegalArgumentException("Invalid saved party member.");requestedIds.add(Integer.parseInt(f[0]));}
  var botRaces=PlayerBotRoster.races(requestedIds);
  for(String part:spec.split(",")) {
   String[] f=part.split(":");if(f.length!=3)throw new IllegalArgumentException("Invalid saved party member.");
   int member=Integer.parseInt(f[0]);if(member==owner.getObjectId())throw new IllegalArgumentException("Your current character cannot be a member of its own saved party.");
   var temporary=roster.stream().filter(e->e.id()==member && e.ready()).findFirst().orElse(null);String memberName;com.aionemu.gameserver.model.Race memberRace;
   if(temporary!=null){memberName=temporary.name();memberRace=botRaces.get(member);}
   else {
    if(PlayerDAO.getAccountId(member)!=owner.getAccount().getId())throw new IllegalArgumentException("A saved party member no longer belongs to this account.");
    var data=AccountService.loadPlayerAccountData(member);if(data==null)throw new IllegalArgumentException("A saved party member no longer exists.");
    memberName=data.getPlayerCommonData().getName();memberRace=data.getPlayerCommonData().getRace();
   }
   if(memberRace!=owner.getRace())throw new IllegalArgumentException(memberName+" is "+PlayerBotRules.raceLabel(memberRace)+" and cannot be added to an "+PlayerBotRules.raceLabel(owner.getRace())+" saved party.");
   members.add(new Member(member,memberName,temporary!=null,Role.valueOf(f[1].toUpperCase(Locale.ROOT)),Order.valueOf(f[2].toUpperCase(Locale.ROOT))));
  }
  try{var preset=STORE.edit(owner.getAccount().getId(),id,name,members);return "Saved party "+preset.name()+" updated ("+members.size()+" companions).";}
  catch(IOException e){throw failure("Could not update the saved party",e);}
 }
 private static IllegalArgumentException failure(String context,Exception e){return new IllegalArgumentException(context+": "+e.getMessage(),e);}
 public static String remove(Player owner,String id){if(id.startsWith("bot:"))return PlayerBotRosterRemoval.remove(owner,Integer.parseInt(id.substring(4)),STORE);try{STORE.remove(owner.getAccount().getId(),id);return "Party preset removed. Your characters and saved bots were kept.";}catch(IOException e){throw failure("Could not remove the preset",e);}}
 static void checkRoom(int active,int missing,int partySize,int limit,int global,int globalLimit){checkRoom(active,missing,partySize,limit,global,globalLimit,limit>5?24:6);}
 static void checkRoom(int active,int missing,int teamSize,int limit,int global,int globalLimit,int capacity){if(active+missing>limit || teamSize+missing>capacity || global+missing>globalLimit)throw new IllegalArgumentException("This preset needs more free companion/team slots. Dismiss companions outside the preset first; human members are kept.");}
 public static String activate(Player owner,String id) {
  var service=PlayerBotService.getInstance();synchronized(service) {
   List<PlayerBotSession> created=new ArrayList<>();
   try {
    var preset=STORE.load(owner.getAccount().getId()).presets().stream().filter(p->p.id().equals(id)).findFirst().orElseThrow(()->new IllegalArgumentException("That party preset no longer exists."));
    if(!PlayerBotConfig.ENABLED || !owner.isOnline() || !owner.isSpawned())throw new IllegalArgumentException("Wait until your character is in the world.");
    if(owner.getController().isInCombat())throw new IllegalArgumentException("You cannot recruit a party preset while in combat.");
    PlayerBotRaidPolicy.authority(owner);
    Map<Integer,PlayerBotSession> active=new HashMap<>();for(var s:service.companions(owner))active.put(s.bot().getObjectId(),s);
    Map<Integer,String> names=new LinkedHashMap<>();var roster=PlayerBotRoster.list(owner.getAccount().getId());
    for(var m:preset.members()) {
     if(m.id()==owner.getObjectId())throw new IllegalArgumentException(m.name()+" is your current character. Use another character to summon this preset.");
     boolean temporary=roster.stream().anyMatch(e->e.id()==m.id() && e.ready());
     if(temporary!=m.temporary() || PlayerDAO.getAccountId(m.id())!=owner.getAccount().getId())throw new IllegalArgumentException(m.name()+" no longer belongs to this saved party/account.");
     var current=active.get(m.id());if(current!=null){if(current.closing() || current.bot().getController().isInCombat())throw new IllegalArgumentException(m.name()+" is busy or saving.");names.put(m.id(),current.bot().getName());continue;}
     if(temporary)PlayerBotRecycling.requireRecruitable(owner.getAccount().getId(),m.id());
     if(World.getInstance().isInWorld(m.id()) || PlayerBotLease.isReserved(m.id()) || PlayerLeaveWorldService.isLeavingWorld(m.id()))throw new IllegalArgumentException(m.name()+" is online or saving. No companions were recruited.");
     var data=AccountService.loadPlayerAccountData(m.id());if(data==null)throw new IllegalArgumentException(m.name()+" no longer exists.");var common=data.getPlayerCommonData();
     boolean banned=data.getCharBanInfo()!=null && data.getCharBanInfo().getEnd()>=System.currentTimeMillis()/1000;
     int levelDiff = temporary ? 0 : common.getLevel() - owner.getLevel();
     if(!PlayerBotRules.canRecruit(true,common.getRace()==owner.getRace(),common.isOnline(),banned,data.getDeletionDate()!=null,false,levelDiff,PlayerBotConfig.LEVEL_DIFFERENCE))throw new IllegalArgumentException(PlayerBotRules.recruitDenialReason(common.getName(),true,common.getRace(),owner.getRace(),common.isOnline(),banned,data.getDeletionDate()!=null,false,common.getLevel(),owner.getLevel(),levelDiff,PlayerBotConfig.LEVEL_DIFFERENCE)+" No companions were recruited.");
     names.put(m.id(),common.getName());
    }
    int missing=(int)preset.members().stream().filter(m->!active.containsKey(m.id())).count();
    checkRoom(active.size(),missing,owner.getCurrentTeam()==null ? 1 : owner.getCurrentTeam().size(),PlayerBotRaidPolicy.limit(),service.companionCount(),PlayerBotConfig.MAX_ACTIVE,PlayerBotRaidPolicy.capacity(owner));
    for(var m:preset.members())if(!active.containsKey(m.id())){service.recruit(owner,names.get(m.id()));var session=service.find(owner,names.get(m.id()));created.add(session);active.put(m.id(),session);}
    for(var m:preset.members()){var s=active.get(m.id());if(s.combatRole()!=m.role())s.setRole(m.role());s.order(m.order());if(!s.bot().isDead())PlayerBotTravel.summon(s);}
    return "Party preset "+preset.name()+" summoned. "+preset.members().size()+" companions are online; owned-alt builds were kept.";
   }catch(Exception e){for(var s:created)try{service.dismiss(owner,s.bot().getName());}catch(Exception rollback){e.addSuppressed(rollback);}throw failure("Could not summon this party preset",e);}
  }
 }
 private PlayerBotPresets(){}
}
