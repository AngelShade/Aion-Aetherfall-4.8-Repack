package com.aionemu.gameserver.services.playerbot;

import java.util.*;

/** Stagger complete native transactions across bounded checkpoint workers. */
final class PlayerBotCheckpointSchedule {
 private final Map<Integer, Long> deadlines = new HashMap<>();
 static long interval(int seconds) { return Math.max(30L, seconds) * 1000L; }
 synchronized Integer next(Set<Integer> active, long now, long interval) {
  return next(active,now,interval,id->true);
 }
 synchronized Integer next(Set<Integer> active,long now,long interval,java.util.function.IntPredicate available) {
  var batch=nextBatch(active,now,interval,1,available);
  return batch.isEmpty()?null:batch.getFirst();
 }
 synchronized List<Integer> nextBatch(Set<Integer> active,long now,long interval,int limit,java.util.function.IntPredicate available) {
  if(limit<=0)return List.of();
  deadlines.keySet().retainAll(active);
  for (int id : active) deadlines.computeIfAbsent(id, key -> now + Math.max(25L,
   Integer.toUnsignedLong(Integer.rotateLeft(key * 0x9E3779B9, 13)) % interval));
  var due=new ArrayList<Map.Entry<Integer,Long>>();
  for(var entry:deadlines.entrySet())if(entry.getValue()<=now && available.test(entry.getKey()))due.add(entry);
  if(due.isEmpty())return List.of();
  due.sort(Comparator.comparingLong((Map.Entry<Integer,Long> e)->e.getValue()).thenComparingInt(Map.Entry::getKey));
  int count=Math.min(limit,due.size());
  var result=new ArrayList<Integer>(count);
  for(int i=0;i<count;i++)result.add(due.get(i).getKey());
  return result;
 }
 synchronized boolean hasDue(long now) {
  for(long deadline:deadlines.values())if(deadline<=now)return true;
  return false;
 }
 synchronized void complete(int id, long now, long interval) {
  if (deadlines.containsKey(id)) deadlines.put(id, now + interval);
 }
 synchronized long delay(long now) {
  long due = deadlines.values().stream().mapToLong(Long::longValue).min().orElse(now + 1000);
  return Math.max(25L, Math.min(1000L, due - now));
 }
}
