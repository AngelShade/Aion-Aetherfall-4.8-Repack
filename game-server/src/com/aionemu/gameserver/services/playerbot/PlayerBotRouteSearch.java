/* MovementActions::SearchForBestPath purpose, mod-playerbots
 * 037c01418b5d01506917a3db9b44fd56ac5f965c. GPL-2.0-or-later; AUTHORS.md.
 * Aion prepared polygons and live geometry cooperate: every published movement
 * edge still earns native supported-ground proof. */
package com.aionemu.gameserver.services.playerbot;

import java.util.*;
import java.util.function.BooleanSupplier;
import com.aionemu.gameserver.services.playerbot.PlayerBotNavigation.Point;

/** Resumable ground search: deadline expiry retains even a partly expanded node. */
final class PlayerBotRouteSearch {
 private PlayerBotMeshRoute mesh;
 private PlayerBotMeshJourney journey;
 private record Cell(int x,int y,int height) {}
 private record Node(Cell cell,Point point,Node parent,double cost,double remaining,long sequence) {}
 private static final int[][] DIRECTIONS={{1,0},{0,1},{-1,0},{0,-1},{1,1},{-1,1},{-1,-1},{1,-1}};
 private final Point start,finalGoal;
 private Point goal;
 private final float mapSize;
 private final int capacity;
 private int activeCapacity;
 private final float segmentDistance;
 private final PriorityQueue<Node> open=new PriorityQueue<>(Comparator
  .comparingDouble((Node n)->n.cost()+n.remaining()).thenComparingDouble(Node::remaining).thenComparingLong(Node::sequence));
 private final Map<Cell,Double> best=new HashMap<>();
 private Node current,progress;
 private int edge,expanded,probed;
 private int stride=4,phaseExpanded;
 private long sequence;
 private boolean complete;
 private boolean worldMovement;
 private boolean partial;
 private boolean portalApproach;
 private int portalCursor;
 private List<Point> route=List.of();
 private List<Point> recorded=List.of();
 private String reason="searching supported ground";

 PlayerBotRouteSearch(Point start,Point goal,float mapSize,int capacity) {
  this(start,goal,mapSize,capacity,Float.POSITIVE_INFINITY,true);
 }
 /** Native PATHFIND_INCOMPLETE purpose: publish proved progress, retain the final world goal. */
 PlayerBotRouteSearch(Point start,Point goal,float mapSize,int capacity,float segmentDistance) {
  this(start,goal,mapSize,capacity,segmentDistance,false);
 }
 PlayerBotRouteSearch(int world,Point start,Point goal,float mapSize,int capacity,float segmentDistance) {
  this(world,start,goal,mapSize,capacity,segmentDistance,null);
 }
 PlayerBotRouteSearch(int world,Point start,Point goal,float mapSize,int capacity,float segmentDistance,PlayerBotMeshJourney journey) {
  this(world,start,goal,mapSize,capacity,segmentDistance,journey,PlayerBotMeshRoute.admission());
 }
 PlayerBotRouteSearch(int world,Point start,Point goal,float mapSize,int capacity,float segmentDistance,PlayerBotMeshJourney journey,PlayerBotMeshRoute.Admission admission) {
  this(world,start,goal,mapSize,capacity,segmentDistance,journey,admission,false);
 }
 PlayerBotRouteSearch(int world,Point start,Point goal,float mapSize,int capacity,float segmentDistance,PlayerBotMeshJourney journey,PlayerBotMeshRoute.Admission admission,boolean worldMovement) {
  this(world,start,goal,mapSize,capacity,segmentDistance,journey,admission,worldMovement,Float.NEGATIVE_INFINITY);
 }
 PlayerBotRouteSearch(int world,Point start,Point goal,float mapSize,int capacity,float segmentDistance,PlayerBotMeshJourney journey,PlayerBotMeshRoute.Admission admission,boolean worldMovement,float minimumZ) {
  this(start,goal,mapSize,capacity,segmentDistance,false);
  this.worldMovement=worldMovement;
  this.journey=journey;this.world=world;
  if(world>0 && finite(start) && finite(goal) && com.aionemu.gameserver.configs.main.PlayerBotConfig.NAVIGATION_MEMORY_FIRST){
   recorded=PlayerBotRouteMemory.lookup(world,start,goal);
   if(!recorded.isEmpty() && recorded.stream().allMatch(p->p.z()>=minimumZ)){
    reason="recorded walked route ready";
    return;
   }
   recorded=List.of();
  }
  // A prepared corridor that failed its ground proof twice from this spot toward
  // this goal goes straight to the native search for five minutes.
  if(finite(start) && finite(goal) && com.aionemu.gameserver.configs.main.PlayerBotConfig.NAVMESH_ENABLED && !meshBlockedHere(world,start,goal))
   {mesh=new PlayerBotMeshRoute(world,start,goal,segmentDistance,journey,admission,worldMovement);mesh.minimumZ(minimumZ);}
 }
 private PlayerBotRouteSearch(Point start,Point goal,float mapSize,int capacity,float segmentDistance,boolean fullRoute) {
  this.start=start;this.goal=goal;this.finalGoal=goal;this.mapSize=mapSize;this.capacity=Math.max(1,capacity);this.activeCapacity=this.capacity;
  if(!fullRoute && (!Float.isFinite(segmentDistance) || segmentDistance<4 || segmentDistance>128))
   throw new IllegalArgumentException("Terrain segment requires4..128 metres");
  this.segmentDistance=segmentDistance;
  if(!finite(start) || !finite(goal) || !inside(start.x(),start.y()) || !inside(goal.x(),goal.y())) {
   complete=true;reason="destination outside native map bounds";return;
  }
  seed();
 }
 /* WoW bots remember unreachable targets. A route that fully failed twice from
  * the same 6 m spot toward the same 12 m goal area is refused for five minutes,
  * so the travel layer picks another destination instead of re-running the same
  * failing mesh proof and native search hundreds of times (live logs showed a
  * few such spots producing most "blocked" corridor checks). */
 private record Key(int world,int sx,int sy,int gx,int gy) {}
 private record Failure(int count,long until) {}
 private static final java.util.concurrent.ConcurrentHashMap<Key,Failure> UNREACHABLE=new java.util.concurrent.ConcurrentHashMap<>();
 private static final java.util.concurrent.ConcurrentHashMap<Key,Failure> MESH_BLOCKED=new java.util.concurrent.ConcurrentHashMap<>();
 private int world;
 private static boolean meshBlockedHere(int world,Point s,Point g){
  if(!PlayerBotMeshRoute.usesSharedNavigationMemory(world))return false;
  var f=MESH_BLOCKED.get(key(world,s,g));return f!=null && f.count()>=2 && f.until()>System.currentTimeMillis();
 }
 private static void meshBlocked(int world,Point s,Point g){
  if(!PlayerBotMeshRoute.usesSharedNavigationMemory(world))return;
  if(MESH_BLOCKED.size()>50_000)MESH_BLOCKED.clear();
  long now=System.currentTimeMillis();
  MESH_BLOCKED.merge(key(world,s,g),new Failure(1,now+300_000),(a,b)->new Failure(a.until()>now?a.count()+1:1,b.until()));
 }
 private static Key key(int world,Point s,Point g){return new Key(world,(int)Math.floor(s.x()/6),(int)Math.floor(s.y()/6),(int)Math.floor(g.x()/12),(int)Math.floor(g.y()/12));}
 static boolean recentlyUnreachable(int world,Point s,Point g){
  if(!PlayerBotMeshRoute.usesSharedNavigationMemory(world))return false;
  var f=UNREACHABLE.get(key(world,s,g));return f!=null && f.count()>=2 && f.until()>System.currentTimeMillis();
 }
 static void failed(int world,Point s,Point g){
  if(!PlayerBotMeshRoute.usesSharedNavigationMemory(world))return;
  if(UNREACHABLE.size()>50_000)UNREACHABLE.clear();
  long now=System.currentTimeMillis();
  UNREACHABLE.merge(key(world,s,g),new Failure(1,now+300_000),(a,b)->new Failure(a.until()>now?a.count()+1:1,b.until()));
 }
 static void succeeded(int world,Point s,Point g){UNREACHABLE.remove(key(world,s,g));}
 Point start(){return start;}
 Point finalGoal(){return finalGoal;}
 /** Refuse this search without any work: the route recently failed repeatedly. */
 void refuse(String why){if(mesh!=null){mesh.close();mesh=null;}complete=true;route=List.of();reason=why;open.clear();best.clear();current=null;}
 boolean pending(){return mesh!=null?mesh.pending():!complete;}
 boolean partial(){return mesh!=null?mesh.partial():partial || !goal.equals(finalGoal);}
 List<Point> route(){return mesh!=null?mesh.route():route;}
 String reason(){return mesh!=null?mesh.reason():reason;}
 int retained(){return mesh!=null?mesh.retained():best.size();}
 int expanded(){return mesh!=null?mesh.expanded():expanded;}
 int probed(){return mesh!=null?mesh.work():probed;}
 boolean prepared(){return mesh!=null;}
 void close(){if(mesh!=null)mesh.close();}
 void hazards(List<PlayerBotHazards.Area> areas){if(mesh!=null)mesh.hazards(areas);}
 boolean targets(Point point){return finite(point) && distance(finalGoal,point)<=.25;}

 static boolean allowBoundedNativeFallback(int world,String meshWhy) {
  if(meshWhy==null)return false;
  if(meshWhy.startsWith("no prepared origin") || meshWhy.contains("no advancing corners"))return true;
  return !PlayerBotMeshRoute.usesSharedNavigationMemory(world)
   && meshWhy.startsWith("prepared corridor blocked");
 }
 void advance(PlayerBotPathfinder.Ground ground,int probes,BooleanSupplier expired) {
  if(!recorded.isEmpty()){
   if(expired.getAsBoolean())return;
   route=recorded;recorded=List.of();partial=distance(route.getLast(),finalGoal)>.6;complete=true;
   reason="reusing recorded walked route";open.clear();best.clear();
   if(journey!=null)journey.provedSegment(start,route.getLast(),goal);
   PlayerBotMeshRoute.reusedRecording();return;
  }
  if(mesh!=null){
   try {mesh.advance(ground,probes,expired);}
   catch(RuntimeException | Error failure){
    mesh.close();mesh=null;if(journey!=null)journey.pause();
    if(worldMovement && com.aionemu.gameserver.configs.main.PlayerBotConfig.NAVIGATION_MEMORY_FIRST){
     // Preserve the exception for the normal diagnostic owner, but make the
     // failed RAM query terminal. Its next callback must not silently enter
     // the expensive live terrain search after mesh ownership was released.
     complete=true;partial=false;route=recorded=List.of();reason="prepared world route calculation failed";
     open.clear();best.clear();current=null;
    }
    throw failure;
   }
   if(!mesh.fallback())return;
   if(com.aionemu.gameserver.configs.main.PlayerBotConfig.NAVIGATION_MEMORY_FIRST){
    String meshWhy=mesh.reason();
    if(!allowBoundedNativeFallback(world,meshWhy)){
     // A missing/obstructed prepared route is unavailable, not a request to
     // rebuild thousands of terrain cells with live collision probes.
     reason=meshWhy;mesh.close();mesh=null;complete=true;route=List.of();
     open.clear();best.clear();current=null;
     if(journey!=null)journey.obstructed(start);
     return;
    }
    // Bounded local native fallback so bots on a missing navmesh lip/origin or
    // steered into an unbaked Dredgion/BG object (e.g. Armory Surkana) do not strand.
    activeCapacity=Math.min(capacity,256);
    Point next=mesh.nativeTarget();mesh.close();mesh=null;
    if(!next.equals(goal)){goal=next;open.clear();best.clear();current=progress=null;stride=4;phaseExpanded=0;seed();}
    return;
   }
   meshBlocked(world,start,finalGoal);
   Point next=mesh.nativeTarget();mesh.close();mesh=null;
   if(!next.equals(goal)){goal=next;open.clear();best.clear();current=progress=null;stride=4;phaseExpanded=0;seed();}
   portalApproach=journey!=null && !goal.equals(finalGoal) && journey.walkingTarget(start,goal) && distance(start,goal)<=6;
   portalCursor=0;
   // A blocked prepared corridor may already have consumed this turn's work.
   // Start the live-geometry alternative on the next funded callback.
   return;
  }
  int used=0;
  // Coarse portal coordinates guide the journey; they need not themselves be a
  // native standing floor. Before expanding thousands of grid cells around an
  // unstandable portal, earn a complete connection inside the same .75m physical
  // arrival tolerance already used by MeshJourney. Final goals and authored ride
  // boarding points keep their exact paths and normal admission.
  while(portalApproach && portalCursor<16 && used<probes && !expired.getAsBoolean()) {
   int candidate=portalCursor++;float radius=candidate<8?.5f:.7f;double angle=(candidate%8)*Math.PI/4;
   float x=goal.x()+radius*(float)Math.cos(angle),y=goal.y()+radius*(float)Math.sin(angle);
   used++;probed++;Point end=ground.step(start,x,y);
   if(valid(start,end,x,y) && distance(end,goal)<.75 && distance(start,end)>.05) {
    finish(new Node(new Cell(0,0,Math.round(start.z()*4)),start,null,0,distance(start,goal),sequence++),end);
    partial=true;reason="native-supported approach to journey portal";return;
   }
  }
  if(portalApproach && portalCursor<16)return;
  portalApproach=false;
  while(!complete && used<probes && !expired.getAsBoolean()) {
   if(current==null) {
    if(open.isEmpty()){exhausted("no supported ground route");continue;}
    current=open.remove();
    if(current.cost()>best.getOrDefault(current.cell(),Double.POSITIVE_INFINITY)){current=null;continue;}
    expanded++;
    if(++phaseExpanded>activeCapacity){exhausted("supported route search capacity reached");continue;}
    if(current.parent()!=null && distance(start,goal)>segmentDistance+6
     && distance(start,current.point())>=segmentDistance && current.remaining()<distance(start,goal)-1) {
     partial=true;finish(current,current.point());reason="supported partial route";break;
    }
    edge=-1;
   }
   // Try a final native connection, including the destination's height layer.
   if(edge==-1) {
    edge=0;
    if(current.remaining()<=6) {
     used++;probed++;Point end=ground.step(current.point(),goal.x(),goal.y());
     if(valid(current.point(),end,goal.x(),goal.y()) && distance(end,goal)<.5) {finish(current,end);break;}
     if(used>=probes || expired.getAsBoolean())break;
    }
   }
   if(edge==8){current=null;continue;}
   int index=edge++;
   int cx=current.cell().x()+DIRECTIONS[index][0]*stride;
   int cy=current.cell().y()+DIRECTIONS[index][1]*stride;
   float x=start.x()+cx,y=start.y()+cy;
   if(!inside(x,y))continue;
   used++;probed++;Point point=ground.step(current.point(),x,y);
   if(!valid(current.point(),point,x,y))continue;
   Cell cell=new Cell(cx,cy,Math.round(point.z()*4));
   double cost=current.cost()+distance(current.point(),point);
   if(cost+1e-7>=best.getOrDefault(cell,Double.POSITIVE_INFINITY))continue;
   // Both stored cells and superseded queue entries are bounded per intent.
   if(!best.containsKey(cell) && best.size()>=activeCapacity || open.size()>=activeCapacity*2) {
    exhausted("supported route search capacity reached");continue;
   }
   Node next=new Node(cell,point,current,cost,distance(point,goal),sequence++);
   best.put(cell,cost);open.add(next);
   // An incomplete native path may be shorter than the desired streaming
   // horizon. Keep the best earned prefix, never an unprobed heuristic edge.
   if(Float.isFinite(segmentDistance) && distance(start,point)>=4 && next.remaining()<distance(start,goal)-1
    && (progress==null || next.remaining()<progress.remaining()
     || next.remaining()==progress.remaining() && next.cost()<progress.cost()))progress=next;
  }
  // Keep the normal horizon for cheap paths. A single slow native probe must
  // not fragment ordinary walking; shorter prefixes require actual search work.
  if(!complete && probed>=128 && progress!=null){partial=true;finish(progress,progress.point());reason="supported partial route";}
 }
 private void seed() {
  Cell cell=new Cell(0,0,Math.round(start.z()*4));
  open.add(new Node(cell,start,null,0,distance(start,goal),sequence++));best.put(cell,0d);
 }
 private void exhausted(String why) {
  if(progress!=null){partial=true;finish(progress,progress.point());reason="supported partial route";}
  else if(stride==4){stride=1;phaseExpanded=0;current=null;open.clear();best.clear();seed();}
  else {complete=true;reason=why;open.clear();best.clear();current=null;if(journey!=null)journey.obstructed(start);}
 }
 private void finish(Node node,Point end) {
  var points=new ArrayList<Point>();if(!end.equals(node.point()) || node.parent()==null)points.add(end);
  for(Node n=node;n.parent()!=null;n=n.parent())points.add(n.point());
  Collections.reverse(points);route=List.copyOf(points);complete=true;reason="supported route found";
  if(journey!=null)journey.provedSegment(start,end,goal);
  open.clear();best.clear();current=null;progress=null;
 }
 private boolean inside(float x,float y){return Float.isFinite(mapSize) && mapSize>0 && x>=0 && y>=0 && x<mapSize && y<mapSize;}
 private static boolean valid(Point from,Point p,float x,float y) {
  return finite(p) && Math.hypot(p.x()-x,p.y()-y)<=.15
   && Math.abs(p.z()-from.z())<=Math.hypot(x-from.x(),y-from.y())+.5;
 }
 private static boolean finite(Point p){return p!=null && Float.isFinite(p.x()) && Float.isFinite(p.y()) && Float.isFinite(p.z());}
 private static double distance(Point a,Point b){return Math.sqrt(Math.pow(a.x()-b.x(),2)+Math.pow(a.y()-b.y(),2)+Math.pow(a.z()-b.z(),2));}
}
