/* Quest eligibility, leader notification and inventory-use ordering adapted from
 * mod-playerbots AcceptQuestAction.cpp, QueryQuestAction.cpp and ItemUsageValue.cpp,
 * pinned revision 037c01418b5d01506917a3db9b44fd56ac5f965c. GPL-2.0-or-later.
 * Attribution: third-party/playerbots/AUTHORS.md. Catch-up consent is an Aion policy. */
package com.aionemu.gameserver.services.playerbot;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import com.aionemu.gameserver.dataholders.DataManager;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.model.templates.QuestTemplate;
import com.aionemu.gameserver.questEngine.model.QuestStatus;
import com.aionemu.gameserver.services.QuestService;
import com.aionemu.gameserver.utils.ChatUtil;
import com.aionemu.gameserver.utils.PacketSendUtility;
import com.aionemu.gameserver.utils.PositionUtil;

public final class PlayerBotQuestSync {
 record Prompt(int quest, List<Integer> prerequisites, String reason) {}
 static final class State {
  final PlayerBotSession session;
  final int account, character;
  final Set<Integer> skipped = new HashSet<>(), approved = new HashSet<>(), managed = new HashSet<>(), protectedItems = new HashSet<>();
  final Map<Integer,Prompt> prompts = new LinkedHashMap<>();
  final Map<String,Long> announcements = new HashMap<>();
  final Map<Integer,Integer> ownerCompletions = new HashMap<>();
  // Transient native story intent for approved catch-up, never saved quest state.
  final Map<Integer,Integer> requiredRewards = new HashMap<>();
  final Deque<String> messages = new ArrayDeque<>();
  long nextScan, returnUntil, nextLevelMatch;
  boolean enchant, salvage, partySync = true, levelTogether = true;
  static final long DEFAULT_DAILY_BUDGET = 50_000_000L, LEGACY_DEFAULT_DAILY_BUDGET = 50_000L, PRIOR_DEFAULT_DAILY_BUDGET = 2_000_000L;
  static final int BUDGET_VERSION = 2;
  long reserve = 10000, dailyBudget = DEFAULT_DAILY_BUDGET, spent;
  int budgetVersion = BUDGET_VERSION;
  String spentDay = "";
  String enhanceDay = "";
  long enhanceBudget, enhanceSpent;
  State(PlayerBotSession session) {
   this.session=session;
   account=session.bot().getAccount().getId();character=session.bot().getObjectId();
   if(session.world()) {
    partySync=false;
    try {
     var p=PlayerBotMetadata.load(account,character,"care",null);
     reserve=Math.max(10000,Long.parseLong(p.getProperty("reserve","10000")));boolean migrated=loadBudget(p);
     spent=Math.max(0,Long.parseLong(p.getProperty("spent","0")));spentDay=p.getProperty("spentDay","");
     loadEnhance(p);
     if(migrated)save();
    }catch(IOException error){throw new IllegalStateException("Cannot load world bot spending custody",error);}
    return;
   }
   session.bot().getInventory().getItems().forEach(i->protectedItems.add(i.getObjectId()));
   session.bot().getEquipment().getEquippedItems().forEach(i->protectedItems.add(i.getObjectId()));
   for(var q:session.owner().getQuestStateList().getAllQuestState())ownerCompletions.put(q.getQuestId(),q.getCompleteCount());
   for(var q:session.bot().getQuestStateList().getUncompletedQuests()) {
    var owned=session.owner().getQuestStateList().getQuestState(q.getQuestId());
    if(owned!=null && (owned.getStatus()==QuestStatus.START || owned.getStatus()==QuestStatus.REWARD))managed.add(q.getQuestId());
   }
   try {
    Properties p=PlayerBotMetadata.load(account,character,"care",path());
    if(!p.isEmpty()) {
    if(Integer.parseInt(p.getProperty("account"))!=account || Integer.parseInt(p.getProperty("character"))!=character)throw new IOException("Companion care settings owner mismatch");
    enchant=Boolean.parseBoolean(p.getProperty("enchant","false"));salvage=Boolean.parseBoolean(p.getProperty("salvage","false"));
    partySync=Boolean.parseBoolean(p.getProperty("partySync","true"));
    levelTogether=Boolean.parseBoolean(p.getProperty("levelTogether","true"));
    reserve=Math.max(10000,Long.parseLong(p.getProperty("reserve","10000")));boolean migrated=loadBudget(p);
    spent=Math.max(0,Long.parseLong(p.getProperty("spent","0")));spentDay=p.getProperty("spentDay","");
    loadEnhance(p);
    for(String id:p.getProperty("skipped","").split(","))if(!id.isBlank())skipped.add(Integer.parseInt(id));
    for(String id:p.getProperty("approved","").split(","))if(!id.isBlank())approved.add(Integer.parseInt(id));
    for(String key:p.stringPropertyNames())if(key.startsWith("together.")){int id=Integer.parseInt(key.substring(9));managed.add(id);ownerCompletions.put(id,Integer.parseInt(p.getProperty(key)));}
    if(migrated)save();
    }
   }catch(Exception error){throw new IllegalStateException("Cannot load companion care settings",error);}
  }
  Path path(){return Path.of("config","playerbots","care-character-"+character+".properties");}
  boolean loadBudget(Properties p) {
   if(p.isEmpty()){dailyBudget=DEFAULT_DAILY_BUDGET;budgetVersion=BUDGET_VERSION;return false;}
   int savedVersion=Math.max(0,Integer.parseInt(p.getProperty("budgetVersion","0")));
   long loaded=Math.max(0,Long.parseLong(p.getProperty("dailyBudget",Long.toString(DEFAULT_DAILY_BUDGET))));
   boolean migrated=savedVersion<1 && loaded==LEGACY_DEFAULT_DAILY_BUDGET
    || savedVersion==1 && loaded==PRIOR_DEFAULT_DAILY_BUDGET;
   dailyBudget=migrated?DEFAULT_DAILY_BUDGET:loaded;
   budgetVersion=Math.max(savedVersion,BUDGET_VERSION);
   return migrated;
  }
  void loadEnhance(Properties p){enhanceDay=p.getProperty("enhanceDay","");enhanceBudget=Math.max(0,Long.parseLong(p.getProperty("enhanceBudget","0")));enhanceSpent=Math.max(0,Long.parseLong(p.getProperty("enhanceSpent","0")));}
  void save() {
   Properties p=new Properties();p.setProperty("account",Integer.toString(account));p.setProperty("character",Integer.toString(character));
   p.setProperty("enchant",Boolean.toString(enchant));p.setProperty("salvage",Boolean.toString(salvage));p.setProperty("reserve",Long.toString(reserve));
   p.setProperty("partySync",Boolean.toString(partySync));
   p.setProperty("levelTogether",Boolean.toString(levelTogether));
   p.setProperty("dailyBudget",Long.toString(dailyBudget));p.setProperty("budgetVersion",Integer.toString(budgetVersion));p.setProperty("spent",Long.toString(spent));p.setProperty("spentDay",spentDay);
   p.setProperty("enhanceDay",enhanceDay==null?"":enhanceDay);p.setProperty("enhanceBudget",Long.toString(enhanceBudget));p.setProperty("enhanceSpent",Long.toString(enhanceSpent));
   p.setProperty("skipped",skipped.stream().sorted().map(String::valueOf).collect(java.util.stream.Collectors.joining(",")));
   p.setProperty("approved",approved.stream().sorted().map(String::valueOf).collect(java.util.stream.Collectors.joining(",")));
   for(int id:managed)p.setProperty("together."+id,Integer.toString(ownerCompletions.getOrDefault(id,0)));
   try {PlayerBotMetadata.save(account,character,"care",p);}
   catch(IOException error){throw new IllegalStateException("Cannot queue companion care metadata",error);}
  }
 }
 private static final Map<Integer,State> STATES=new ConcurrentHashMap<>();
 static State state(PlayerBotSession session){return STATES.computeIfAbsent(session.bot().getObjectId(),id->new State(session));}
 static void close(PlayerBotSession session){STATES.remove(session.bot().getObjectId());PlayerBotQuestActions.close(session.bot());PlayerBotQuestItems.close(session.bot());PlayerBotQuestCraftingDriver.close(session.bot());PlayerBotQuestMaterials.close(session.bot());PlayerBotCare.close(session);PlayerBotOffscreenTurnIns.closed(session.bot().getObjectId());PlayerBotTravel.close(session);PlayerBotGearPolicy.close(session);PlayerBotPartyBehavior.close(session);}
 static boolean skipped(Player bot,int quest){var s=STATES.get(bot.getObjectId());return s!=null && s.skipped.contains(quest);}
 static boolean returning(PlayerBotSession session) {
  var s=state(session);
  if(s.returnUntil!=0 && (s.returnUntil<System.currentTimeMillis() || PositionUtil.isInRange(session.owner(),session.bot(),6)))s.returnUntil=0;
  return s.returnUntil!=0;
 }
 static void returnToOwner(Player bot){var s=STATES.get(bot.getObjectId());if(s!=null)s.returnUntil=System.currentTimeMillis()+60000;}
 static void notice(Player bot,String text,String key,long interval) {
  var s=STATES.get(bot.getObjectId());if(s==null)return;
  long now=System.currentTimeMillis();if(s.announcements.getOrDefault(key,0L)>now)return;s.announcements.put(key,now+interval);
  // Only personal companions report to their owner; a world bot's routine is its own business.
  if(!s.session.world() && s.session.owner().isOnline())PacketSendUtility.sendMessage(s.session.owner(),bot.getName()+": "+text);
  String readable=java.util.regex.Pattern.compile("\\[(quest|item):([0-9]+)\\]").matcher(text).replaceAll(match->{
   int id=Integer.parseInt(match.group(2));String name;
   if(match.group(1).equals("quest"))name=PlayerBotQuestJournal.name(id);
   else {var item=DataManager.ITEM_DATA.getItemTemplate(id);name=item==null ? "Item "+id : item.getName();}
   return java.util.regex.Matcher.quoteReplacement(name);
  });
  s.messages.addLast(readable);while(s.messages.size()>8)s.messages.removeFirst();
 }
 static void accepted(Player owner,Player bot,int quest,boolean turnIn) {
  var s=STATES.get(bot.getObjectId());if(s!=null && !turnIn){s.managed.add(quest);s.prompts.remove(quest);var owned=owner.getQuestStateList().getQuestState(quest);s.ownerCompletions.put(quest,owned==null ? 0 : owned.getCompleteCount());s.save();}
  notice(bot,(turnIn ? "I completed " : "I accepted ")+ChatUtil.quest(quest)+". Returning to you.","quest:"+quest+":"+turnIn,1000);
  returnToOwner(bot);
 }
 static boolean wanted(Player owner,Player bot,int quest) {
  var actor=PlayerBotService.getInstance().currentActor(bot);
  if(actor!=null && actor.borrowed())return PlayerBotFindGroup.requestedQuest(bot)==quest;
  var s=STATES.get(bot.getObjectId());if(s!=null && s.skipped.contains(quest))return false;
  if(owner==bot) {
   var actual=bot.getQuestStateList().getQuestState(quest);
   return actual==null || actual.getStatus()!=QuestStatus.COMPLETE || actual.canRepeat();
  }
  var owned=owner.getQuestStateList().getQuestState(quest);
  if(s!=null && s.partySync && PlayerBotQuestCompletionSharing.applies(s.session) && owned!=null && owned.getCompleteCount()>0)return false;
  if(owned==null || owned.getStatus()!=QuestStatus.COMPLETE)return true;
  var completed=bot.getQuestStateList().getQuestState(quest);
  if(completed!=null && completed.getStatus()==QuestStatus.COMPLETE)return false;
  return s!=null && (s.approved.contains(quest) || s.managed.contains(quest) && s.ownerCompletions.getOrDefault(quest,Integer.MAX_VALUE)<owned.getCompleteCount()
   || s.approved.stream().anyMatch(root->chain(bot,root).contains(quest)));
 }
 static List<Integer> missing(Player bot,int quest) {return PlayerBotQuestPrerequisites.missing(bot,quest);}
 static List<Integer> chain(Player bot,int quest) {return PlayerBotQuestPrerequisites.chain(bot,quest);}
 static int requiredReward(Player bot,int quest) {
  var s=STATES.get(bot.getObjectId());
  if(s!=null && !s.session.autonomous())return s.requiredRewards.getOrDefault(quest,-1);
  return PlayerBotWorldActivities.requiredReward(bot,quest);
 }
 static void rewardIntent(State s) {
  s.requiredRewards.clear();
  for(int root:new TreeSet<>(s.approved)) {
   var state=s.session.bot().getQuestStateList().getQuestState(root);
   if(state!=null && state.getStatus()!=QuestStatus.LOCKED)continue;
   var plan=PlayerBotQuestPrerequisites.plan(s.session.bot(),root);if(!plan.reachable())continue;
   plan.requiredRewards().forEach((id,group)->s.requiredRewards.merge(id,group,(a,b)->a.equals(b)?a:-2));
  }
  for(var e:s.requiredRewards.entrySet())if(e.getValue()==-2)notice(s.session.bot(),"Approved catch-up quests require conflicting native story branches for "+ChatUtil.quest(e.getKey())+". Choose one quest chain before that story decision.","reward-conflict:"+e.getKey(),120000);
 }
 static void tick(PlayerBotSession session,boolean enabled) {
  // Copying the owner's quests and asking to catch up belong to personal companions alone.
  if(session.borrowed())return;
  State s=state(session);Player owner=session.owner(),bot=session.bot();long now=System.currentTimeMillis();
  if(!enabled || now<s.nextScan || owner.isDead() || bot.isDead())return;s.nextScan=now+3000;
  boolean automatic=s.partySync && PlayerBotQuestCompletionSharing.applies(session);
  if(!session.autonomous())rewardIntent(s);
  s.prompts.entrySet().removeIf(e->{var q=bot.getQuestStateList().getQuestState(e.getKey());return automatic || q!=null && q.getStatus()==QuestStatus.COMPLETE;});
  for(var owned:owner.getQuestStateList().getUncompletedQuests()) {
   int id=owned.getQuestId();if(s.skipped.contains(id))continue;
   var current=bot.getQuestStateList().getQuestState(id);if(current!=null && current.getStatus()!=QuestStatus.LOCKED && !current.isStartable())continue;
   var template=DataManager.QUEST_DATA.getQuestById(id);if(template==null)continue;
   if(!QuestService.checkStartConditions(bot,id,false)) {
    if(automatic)continue; // Completed prerequisites are already being shared, without consent prompts.
    var plan=PlayerBotQuestPrerequisites.plan(bot,id);
    if(plan.reachable() && !plan.chain().isEmpty())prompt(session,new Prompt(id,plan.chain(),"I have not completed the prerequisite quests. Will you help me catch up?"));
    else notice(bot,"I cannot accept "+ChatUtil.quest(id)+" yet: "+plan.blockers().stream().map(PlayerBotQuestPrerequisites.Blocker::reason).distinct().collect(java.util.stream.Collectors.joining("; ")),"blocked:"+id,120000);
    continue;
   }
   if(!bot.getController().isInCombat() && !owner.getController().isInCombat() && !template.isCannotShare())PlayerBotService.getInstance().acceptSharedQuest(owner,bot,id);
  }
  if(automatic)return;
  for(var current:bot.getQuestStateList().getUncompletedQuests()) {
   var owned=owner.getQuestStateList().getQuestState(current.getQuestId());
   if(owned!=null && PlayerBotQuestMirror.shouldComplete(s.partySync,s.managed.contains(current.getQuestId()),s.skipped.contains(current.getQuestId()),
    s.ownerCompletions.getOrDefault(current.getQuestId(),owned.getCompleteCount()),owned.getCompleteCount(),owned.getStatus(),current.getStatus())) {
    if(!PlayerBotQuestMirror.ready(bot,current))notice(bot,"I cannot synchronize this quest's custom completion yet: "+ChatUtil.quest(current.getQuestId())+". Its native handler needs guidance.","mirror-blocked:"+current.getQuestId(),120000);
   }
   if(owned!=null && owned.getStatus()==QuestStatus.COMPLETE && !s.skipped.contains(current.getQuestId()) && !s.approved.contains(current.getQuestId()))
    if(!s.managed.contains(current.getQuestId()) || s.ownerCompletions.getOrDefault(current.getQuestId(),Integer.MAX_VALUE)>=owned.getCompleteCount())
     prompt(session,new Prompt(current.getQuestId(),List.of(),"You already completed this quest, but I have not. Will you help me finish it?"));
  }
 }
 private static void prompt(PlayerBotSession session,Prompt prompt) {
  State s=state(session);if(s.approved.contains(prompt.quest()) || s.prompts.containsKey(prompt.quest()))return;
  s.prompts.put(prompt.quest(),prompt);
  notice(session.bot(),prompt.reason()+" "+ChatUtil.quest(prompt.quest())+" Reply in Companions with Yes/No, or .bot answer "+session.bot().getName()+" "+prompt.quest()+" yes|no.","prompt:"+prompt.quest(),Long.MAX_VALUE-System.currentTimeMillis());
 }
 static void nearby(Player owner,Player bot,int quest) {
  var s=STATES.get(bot.getObjectId());if(s==null || s.session.world() || s.skipped.contains(quest) || s.approved.contains(quest))return;
  if(s.partySync && PlayerBotQuestCompletionSharing.applies(s.session))return;
  var owned=owner.getQuestStateList().getQuestState(quest);var current=bot.getQuestStateList().getQuestState(quest);
  if(owned==null || owned.getStatus()!=QuestStatus.COMPLETE || current!=null && current.getStatus()!=QuestStatus.LOCKED)return;
  if(!QuestService.checkStartConditions(bot,quest,false) && chain(bot,quest).isEmpty())return;
  prompt(s.session,new Prompt(quest,chain(bot,quest),"This nearby quest is behind your progress. Will you help me catch up?"));
 }
 public static void answer(PlayerBotSession session,int quest,boolean help) {
  session.requirePrivateCompanion();
  synchronized(session) {
   if(session.closing())throw new IllegalArgumentException("Companion is saving/dismissing.");
   State s=state(session);Prompt prompt=s.prompts.get(quest);if(prompt==null)throw new IllegalArgumentException("That catch-up question is no longer pending. Refresh Companions.");
   if(help){s.approved.add(quest);s.skipped.remove(quest);s.prompts.remove(quest);s.save();notice(session.bot(),"Thank you. I will work on "+ChatUtil.quest(quest)+" and its prerequisites near you.","answer:"+quest,0);}
   else {
    // Only the selected quest and prerequisites started by this companion AI
    // are abandoned. Native un-abandonable campaign rules stay authoritative.
    boolean retained=false;Set<Integer> cancel=new HashSet<>(prompt.prerequisites());cancel.add(quest);
    for(int id:cancel)if(id==quest || s.managed.contains(id)) {
     if(id!=quest && s.approved.stream().filter(root->root!=quest).anyMatch(root->chain(session.bot(),root).contains(id)))continue;
     var q=session.bot().getQuestStateList().getQuestState(id);
     if(q!=null && (q.getStatus()==QuestStatus.START || q.getStatus()==QuestStatus.REWARD)) {
      if(!QuestService.abandonQuest(session.bot(),id))retained=true;
      else if(id!=quest)s.skipped.add(id);
     }
    }
    s.skipped.add(quest);s.approved.remove(quest);s.prompts.remove(quest);s.save();
    if(Objects.equals(session.snapshot().get("mission"),quest))session.mission(0);
    notice(session.bot(),retained ? "I stopped pursuing that quest. The game does not allow abandoning part of this quest chain." : "I canceled that catch-up request and any associated quests the game allows me to abandon.","answer:"+quest,0);
   }
  }
 }
 public static void setCare(PlayerBotSession session,String key,boolean enabled) {
  session.requirePrivateCompanion();
  if(!session.generated() && enabled && !key.equals("partySync"))throw new IllegalArgumentException("Automatic item care applies only to Temporary Bots; your alt's items are preserved.");
  synchronized(session){State s=state(session);if(session.closing())throw new IllegalArgumentException("Companion is saving/dismissing.");
   boolean before=switch(key){case "enchant"->s.enchant;case "salvage"->s.salvage;case "partySync"->s.partySync;default->throw new IllegalArgumentException("Unknown companion setting");};
   switch(key){case "enchant"->s.enchant=enabled;case "salvage"->s.salvage=enabled;case "partySync"->s.partySync=enabled;}
   try{s.save();}catch(RuntimeException error){switch(key){case "enchant"->s.enchant=before;case "salvage"->s.salvage=before;case "partySync"->s.partySync=before;}throw error;}
  }
 }
 public static void setBudget(PlayerBotSession session,long reserve,long dailyBudget) {
  session.requirePrivateCompanion();
  if(reserve<10000 || reserve>1000000000000L || dailyBudget<0 || dailyBudget>1000000000000L)throw new IllegalArgumentException("Use a reserve of at least 10,000 Kinah and a nonnegative daily budget.");
  synchronized(session){if(session.closing())throw new IllegalArgumentException("Companion is saving/dismissing.");State s=state(session);long oldReserve=s.reserve,oldBudget=s.dailyBudget;
   s.reserve=reserve;s.dailyBudget=dailyBudget;try{s.save();}catch(RuntimeException error){s.reserve=oldReserve;s.dailyBudget=oldBudget;throw error;}}
 }
 static Map<String,Object> snapshot(PlayerBotSession session) {
  State s=state(session);
  Map<String,Object> result=new LinkedHashMap<>(Map.of("enchant",s.enchant,"salvage",s.salvage,"partySync",s.partySync,"reserve",s.reserve,"dailyBudget",s.dailyBudget,"spent",s.spent,
   "questions",s.prompts.values().stream().map(p->Map.of("quest",p.quest(),"name",PlayerBotQuestJournal.name(p.quest()),"prerequisites",p.prerequisites().stream().map(id->Map.of("id",id,"name",PlayerBotQuestJournal.name(id))).toList(),"reason",p.reason())).toList(),"announcements",List.copyOf(s.messages)));
  result.putAll(PlayerBotPartyBehavior.snapshot(session));return result;
 }
 private PlayerBotQuestSync() {}
}
