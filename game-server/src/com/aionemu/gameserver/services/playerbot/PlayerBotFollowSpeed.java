package com.aionemu.gameserver.services.playerbot;
import java.util.concurrent.ConcurrentHashMap;
import com.aionemu.gameserver.model.EmotionType;
import com.aionemu.gameserver.model.gameobjects.player.Player;
import com.aionemu.gameserver.network.aion.serverpackets.SM_EMOTION;
import com.aionemu.gameserver.utils.PacketSendUtility;

/** One following speed for native server movement, spawn vectors and client interpolation. */
public final class PlayerBotFollowSpeed {
 private record Value(double ratio,float advertised,long expires){}
 private static final ConcurrentHashMap<Integer,Value> VALUES=new ConcurrentHashMap<>();
 public static float speed(Player player,float nativeSpeed){
  var value=VALUES.get(player.getObjectId());
  if(!player.isPlayerBot() || value==null || value.expires()<System.currentTimeMillis() || !player.getMoveController().isInMove())return nativeSpeed;
  return (float)(nativeSpeed*value.ratio());
 }
 public static void update(Player player,float x,float y,float z){
  if(!player.isPlayerBot())return;
  double ratio=PlayerBotFormation.speedMultiplier(player,x,y,z);float natural=player.getGameStats().getMovementSpeed().getCurrent()/1000f,desired=(float)(natural*ratio);var old=VALUES.get(player.getObjectId());
  if(old==null || Math.abs(desired-old.advertised())>.15f){VALUES.put(player.getObjectId(),new Value(ratio,desired,System.currentTimeMillis()+600));PacketSendUtility.broadcastToSightedPlayers(player,new SM_EMOTION(player,EmotionType.CHANGE_SPEED),true);}
  // Below the resend threshold the server keeps moving at the speed the client was last told, so they never drift
  // apart (moving at the new ratio here made companions run ahead of, or behind, where clients drew them).
  else VALUES.put(player.getObjectId(),new Value(natural>0?old.advertised()/natural:ratio,old.advertised(),System.currentTimeMillis()+600));
 }
 public static float speed(com.aionemu.gameserver.model.gameobjects.Summon pet,float nativeSpeed){
  var value=VALUES.get(pet.getObjectId());
  if(pet.getMaster()==null || !pet.getMaster().isPlayerBot() || value==null || value.expires()<System.currentTimeMillis() || !pet.getMoveController().isInMove())return nativeSpeed;
  return (float)(nativeSpeed*value.ratio());
 }
 public static void update(com.aionemu.gameserver.model.gameobjects.Summon pet){
  Player master=pet.getMaster();
  if(master==null || !master.isPlayerBot())return;
  double ratio=1;
  if(pet.getMode()==com.aionemu.gameserver.model.summons.SummonMode.GUARD && !master.getController().isInCombat()
   && !pet.getEffectController().isUnderFear() && !pet.getEffectController().isConfused()
   && !pet.getEffectController().isAbnormalSet(com.aionemu.gameserver.skillengine.effect.AbnormalState.SLOW)
   && pet.getWorldId()==master.getWorldId() && pet.getInstanceId()==master.getInstanceId()
   && com.aionemu.gameserver.utils.PositionUtil.getDistance(pet,master)>8) {
   float natural=pet.getGameStats().getMovementSpeed().getCurrent()/1000f;
   float masterSpeed=master.getGameStats().getMovementSpeedFloat();
   if(Float.isFinite(natural) && natural>0 && Float.isFinite(masterSpeed) && masterSpeed>0)
    ratio=Math.min(1.6,Math.max(1.0,masterSpeed*1.15/natural));
  }
  float natural=pet.getGameStats().getMovementSpeed().getCurrent()/1000f,desired=(float)(natural*ratio);
  var old=VALUES.get(pet.getObjectId());
  if(ratio<=1.01 && old==null)return;
  if(old==null || Math.abs(desired-old.advertised())>.15f){
   if(ratio<=1.01)VALUES.remove(pet.getObjectId());
   else VALUES.put(pet.getObjectId(),new Value(ratio,desired,System.currentTimeMillis()+800));
   PacketSendUtility.broadcastToSightedPlayers(pet,new SM_EMOTION(pet,EmotionType.CHANGE_SPEED),true);
  } else VALUES.put(pet.getObjectId(),new Value(natural>0?old.advertised()/natural:ratio,old.advertised(),System.currentTimeMillis()+800));
 }
 public static void close(com.aionemu.gameserver.model.gameobjects.Summon pet){if(pet!=null && VALUES.remove(pet.getObjectId())!=null)PacketSendUtility.broadcastToSightedPlayers(pet,new SM_EMOTION(pet,EmotionType.CHANGE_SPEED),true);}
 public static void close(Player player){if(VALUES.remove(player.getObjectId())!=null)PacketSendUtility.broadcastToSightedPlayers(player,new SM_EMOTION(player,EmotionType.CHANGE_SPEED),true);}
 private PlayerBotFollowSpeed(){}
}
