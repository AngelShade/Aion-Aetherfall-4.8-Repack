(function(){'use strict';
var tr=window.AetherfallWeb.text,fmt=window.AetherfallWeb.format;
var CARDS='/market/companions/media/cards/',EVENTS_ART='/market/codex/media/events/';

function archiveDetail(value){
 var m=/^Creature and merchant locations include scripted conditions\. Only fixed coordinates are marked, up to (\d+) points\. These are not live sightings\. Inspect the item for quests, crafting and containers\.$/.exec(value);
 if(m)return fmt('Creature and merchant locations include scripted conditions. Only fixed coordinates are marked, up to {count} points. These are not live sightings. Inspect the item for quests, crafting and containers.',{count:m[1]});
 m=/^Quest (\d+); (Elyos only|Asmodians only|both factions)\. Prerequisites and reward choices apply\.$/.exec(value);
 if(m)return fmt('Quest {id}; {faction}. Prerequisites and reward choices apply.',{id:m[1],faction:tr(m[2])});
 m=/^Quest (\d+): (.+); active collection step required$/.exec(value);
 if(m)return fmt('Quest {id}: {quest}; active collection step required',{id:m[1],quest:m[2]});
 m=/^Skill (\d+); proficiency (\d+); (Elyos only|Asmodians only|both factions)$/.exec(value);
 if(m)return fmt('Skill {id}; proficiency {level}; {faction}',{id:m[1],level:m[2],faction:tr(m[3])});
 m=/^Lv (\d+) \| (boss loot|world drop)$/.exec(value);
 if(m)return fmt('Lv {level} | {type}',{level:m[1],type:tr(m[2])});
 return tr(value);
}

var state={view:'items',page:0},history=[],data=null,request=0,selected=-1,groups=[],metadataReady=false,
    session=(location.search.match(/[?&]session_id=([^&]*)/)||[null,''])[1],panel=/[?&]panel=1(&|$)/.test(location.search),
    drafts={items:{view:'items',page:0},npcs:{view:'npcs',page:0},events:{view:'events',page:0,mode:'all'}},section='items',
    fields=['category','group','grade','faction','source','rating','rank','race','area','minLevel','maxLevel','sort'],
    itemFields=['category','group','grade','faction','source'],creatureFields=['rating','rank','race','area'],
    labels={GUN:'Pistol',CANNON:'Aethercannon',KEYBLADE:'Cipher-blade',TORSO:'Chest',GLOVE:'Gloves',PANTS:'Legs',SHOULDER:'Shoulders',SHOES:'Boots',HEAD:'Headwear',WING:'Wings',
      RB:'Robe',CL:'Cloth',LT:'Leather',CH:'Chain',PL:'Plate',HEADS:'Headwear',PC_ALL:'Both factions',NONE:'Unspecified',DEMIHUMANOID:'Demihumanoid',MAGICALMONSTER:'Magical creature',LIVINGWATER:'Living water',
      COMMON:'Common',RARE:'Superior',LEGEND:'Heroic',UNIQUE:'Fabled',EPIC:'Eternal',MYTHIC:'Mythic',
      BUILDING:'Building Pressure',PRE_EVENTS:'Pre-Events Active',WORLD_BOSS:'World Boss Active',COOLDOWN:'Recovering',
      npc:'Creature',vendor:'Merchant',quest:'Quest',recipe:'Crafting / morphing',item:'Item',rule:'Loot pool',event:'Active event',location:'Spawn area',meta:'Zone Meta',history_map:'Zone Record',active_event:'Live Event'};
var EVENT_ICONS={boss:'icon-boss.png',defend:'icon-defend.png',escort:'icon-escort.png',kill:'icon-kill.png',retake:'icon-retake.png',group:'icon-group.png',chest:'icon-chest.png'};

function $(id){return document.getElementById(id);}
function text(node,value){node.textContent=value==null?'':String(value);return node;}
function element(tag,cls,value){var node=document.createElement(tag);if(cls)node.className=cls;if(value!=null)text(node,value);return node;}
function button(label,fn,cls){var node=element('button',cls,label);node.type='button';node.onclick=fn;return node;}
function copy(obj){var out={},key;for(key in obj)if(obj.hasOwnProperty(key))out[key]=obj[key];return out;}
function human(value){return tr(labels[value]||String(value||'').toLowerCase().replace(/_/g,' ').replace(/\b[a-z]/g,function(c){return c.toUpperCase();}));}
function groupName(value){if(labels[value])return tr(labels[value]);var parts=value.split('_'),i;for(i=0;i<parts.length;i++)parts[i]=human(parts[i]);return parts.join(' ');}
function number(value){return String(value==null?0:value).replace(/\B(?=(\d{3})+(?!\d))/g,',');}
function clock(seconds){var s=Math.max(0,Math.floor(Number(seconds)||0)),m=Math.floor(s/60),r=s%60;return m+':'+(r<10?'0':'')+r;}
function tooltip(id){return 'nc://aion.ItemInfo/ItemTooltip?item='+id+'&count=1&enchant_count=0&authorize_count=0';}
function itemIcon(id,cls){var link=element('a',cls+' item-icon'),img=element('img');link.href=link.title=tooltip(id);link.tabIndex=-1;link.onclick=function(){return false;};img.src='/market/media/icons/'+id+'.png';img.alt='';img.onerror=function(){this.style.visibility='hidden';};link.appendChild(img);return link;}
function eventIcon(name,cls){var box=element('span',(cls||'icon')+' event-badge-art'),img=element('img');img.src=EVENTS_ART+(EVENT_ICONS[name]||name||'map-event.png');img.alt='';box.appendChild(img);return box;}

var mapToken=0,mapPending=0,mapTimer=null;
function canMap(){return !!(window.AionObject&&typeof AionObject.CodexAction==='function');}
window.CodexMapResult=function(token,ready){if(token!==mapPending)return;mapPending=0;if(mapTimer)clearInterval(mapTimer);mapTimer=null;$('notice').className=ready?'':'error';text($('notice'),tr(ready?'Use Market Codex in the map pane to return to this page.':'The map could not open. Reopen the client after the matching Codex update is installed.'));};
function showMap(kind,id){if(!canMap()){$('notice').className='error';text($('notice'),tr('Map navigation is available inside Aion.'));return;}if(mapPending)return;var token=++mapToken,attempts=0;mapPending=token;text($('notice'),tr('Opening the map; this page and its filters will be kept.'));AionObject.CodexAction(kind,id||0,state.world==null?1:Number(state.world),0,token);mapTimer=setInterval(function(){if(mapPending!==token){clearInterval(mapTimer);mapTimer=null;return;}if(++attempts>40){window.CodexMapResult(token,false);return;}AionObject.CodexAction('map-result',0,0,0,token);},200);}
function mapButton(label,kind,id,cls){var node=button(tr(label),function(){showMap(kind,id);},cls||'map-link');node.disabled=!canMap();node.title=tr(node.disabled?'Available inside Aion':'Temporarily hides this window; return here with Market Codex on the map.');return node;}
function locateSpot(row){if(!canMap()){$('notice').className='error';text($('notice'),tr('Map navigation is available inside Aion.'));return;}AionObject.CodexAction('event-location',Number(row.map||row.id||0),Math.round((row.x||0)*100),Math.round((row.y||0)*100),Math.round((row.z||0)*100));}
function spotButton(label,row,cls){var node=button(tr(label),function(){locateSpot(row);},cls||'map-link');node.disabled=!canMap();node.title=tr(node.disabled?'Available inside Aion':'Open the World Map centered on this event.');return node;}
function option(select,value,label){var node=element('option','',label);node.value=value;select.appendChild(node);}
function mapAction(action,row){if(!panel||!window.AionObject||typeof AionObject.CodexAction!=='function')return false;row=row||{};AionObject.CodexAction(action,row.map||0,Math.round((row.x||0)*100),Math.round((row.y||0)*100),Math.round((row.z||0)*100));return true;}
function locate(i){var row=data&&data.rows[i];if(!row||row.kind!=='location')return;selected=i;render();if(!mapAction('locate',row))text($('notice'),tr('Open the Codex from the map (M) to centre the map on a spawn area.'));}
function populateGroups(category,value){var select=$('group'),i;select.innerHTML='';option(select,'',tr('All item types'));for(i=0;i<groups.length;i++)if(groups[i].value!=='NONE'&&!/^(NOWEAPON|EXTRACT)/.test(groups[i].value)&&(!category||groups[i].category===category))option(select,groups[i].value,groupName(groups[i].value));select.value=value||'';if(select.selectedIndex<0)select.selectedIndex=0;}

function controls(){
 var mobs=section==='npcs',ev=section==='events',draft=drafts[section],i,key;
 $('item-filters').style.display=(mobs||ev)?'none':'';
 $('creature-filters').style.display=mobs?'':'none';
 $('event-filters').style.display=ev?'':'none';
 $('level-section').style.display=ev?'none':'';
 text($('filter-title'),tr(ev?'World Events':mobs?'Bestiary':'Item archive'));
 text($('filter-number'),ev?'III':mobs?'II':'I');
 $('items').className=(!mobs&&!ev)?'active':'';
 $('creatures').className=mobs?'active':'';
 $('events').className=ev?'active':'';
 $('items').setAttribute('aria-pressed',(!mobs&&!ev)?'true':'false');
 $('creatures').setAttribute('aria-pressed',mobs?'true':'false');
 $('events').setAttribute('aria-pressed',ev?'true':'false');
 $('query').value=draft.q||'';
 if(ev){$('eventMode').value=draft.mode||'all';$('eventFaction').value=draft.faction||'';}
 else{
  for(i=0;i<fields.length;i++){key=fields[i];$(key).value=key==='faction'?(draft.race||''):(draft[key]||(key==='sort'?'name':''));}
  populateGroups(draft.category,draft.group);
 }
}

function go(next,remember){if(remember!==false)history.push(copy(state));state=copy(next);state.page=state.page||0;if(state.view==='items'||state.view==='npcs'||state.view==='events'){section=state.view;drafts[section]=copy(state);}selected=-1;controls();load();}
function query(){var parts=[],key;for(key in state)if(state.hasOwnProperty(key))parts.push(encodeURIComponent(key)+'='+encodeURIComponent(state[key]));if(!metadataReady)parts.push('native=1');if(!state.hasOwnProperty('world'))parts.push('world=1');if(session)parts.push('session_id='+session);return parts.join('&');}
function navigation(){var hasHistory=history.length>0;$('back').disabled=!hasHistory&&!session;text($('back'),tr(hasHistory?'\u2039 Back':'\u2039 Central Market'));$('target').style.display=session&&!panel?'':'none';}

function updateGlance(d){
 if(d&&d.dropRate!=null)text($('glance-rate'),'\u00d7'+d.dropRate);
 if(d&&d.summary){
  text($('glance-events'),number(d.summary.activeEvents||0));
  text($('glance-metas'),number(d.summary.activeMetas||0));
  text($('events-live-count'),d.summary.activeEvents?String(d.summary.activeEvents):'');
 }
}

function load(){var serial=++request,xhr=new XMLHttpRequest();data=null;$('rows').innerHTML='';$('heading').innerHTML='';$('notice').className='';text($('notice'),tr('Opening the archives...'));text($('count'),tr('Loading...'));text($('page'),'');$('previous').disabled=$('next').disabled=true;$('world-control').style.display='none';navigation();xhr.open('GET','/market/codex/state?'+query(),true);xhr.timeout=20000;
function fail(message){if(serial!==request)return;$('notice').className='error';text($('notice'),tr(message));$('rows').innerHTML='';$('rows').appendChild(button(tr('Try again'),load));text($('count'),tr('Unable to load archive'));}
xhr.ontimeout=xhr.onerror=function(){fail('The archive could not be reached. Try again.');};xhr.onreadystatechange=function(){if(xhr.readyState!==4||serial!==request)return;var result;try{result=JSON.parse(xhr.responseText);}catch(e){result={error:'The database could not be loaded.'};}if(xhr.status!==200||result.error){fail(result.error||'The database could not be loaded.');return;}if(result.filterGroups){groups=result.filterGroups;metadataReady=true;populateGroups(drafts[section].category,drafts[section].group);}data=result;if(state.view==='target')state={view:result.view,id:result.id,page:0,world:1};render();if(panel&&(data.view==='locations'||data.view==='item_locations')&&state.auto){state.auto=0;for(var n=0;n<data.rows.length;n++){if(data.rows[n].kind==='location'){locate(n);break;}}}};xhr.send(null);}

function inspect(row){var kind=row.kind;if(kind==='location'||kind==='event'||kind==='meta'||kind==='history_map'||kind==='active_event')return;if(kind==='npc'||kind==='vendor')go({view:'npc',id:row.id,world:state.world==null?1:state.world});else if(kind==='rule')go({view:'rule',id:row.id,item:data.item?data.item.id:state.item||0});else go({view:kind,id:row.id,world:state.world==null?1:state.world});}
function rate(row){if(row.chance==null||row.chance<0)return null;var value=Number(row.chance).toFixed(row.chance<1?3:2).replace(/\.?0+$/,''),node=element('div','row-side',value+'%');node.appendChild(element('small','',tr(row.rateKind||(row.weight!=null?'Pool roll':'Roll threshold'))));if(row.weight!=null)node.appendChild(element('small','',fmt('Selection weight: {weight}',{weight:row.weight})));return node;}
function tag(parent,value,cls){parent.appendChild(element('span','tag'+(cls?' '+cls:''),value));}
function statSection(parent,title,values){var sectionNode=element('section','dossier'),label=element('div','section-label',tr(title)),grid=element('div','stat-grid'),key,card;label.appendChild(element('small','',tr('BASE TEMPLATE')));sectionNode.appendChild(label);for(key in values)if(values.hasOwnProperty(key)){card=element('div','stat-card'+(key==='HP'||key==='MP'?' vital':''));card.appendChild(element('span','',tr(key)));card.appendChild(element('b','',number(values[key])));grid.appendChild(card);}sectionNode.appendChild(grid);parent.appendChild(sectionNode);}

function setEventMode(mode){
 $('eventMode').value=mode;
 var next=readDraft();next.mode=mode;drafts.events=copy(next);go(next,false);
}

function eventHero(parent,summary){
 var hero=element('section','event-hero'),shade=element('div','event-hero-shade'),body=element('div','event-hero-body');
 body.appendChild(element('h2','',tr(data.title||'World Events & Zone Metas')));
 body.appendChild(element('p','intro',tr('Track regional warband pressure, active World Bosses, live road events, and your completion counts across Atreia.')));
 hero.appendChild(shade);hero.appendChild(body);parent.appendChild(hero);
 var tabs=element('div','event-tabs'),modes=[['all','All'],['live','Live Now'],['metas','Zone Metas'],['history','My History']],cur=data.mode||'all',i,btn;
 for(i=0;i<modes.length;i++){
  btn=button(tr(modes[i][1]),(function(m){return function(){setEventMode(m);};})(modes[i][0]),cur===modes[i][0]?'selected':'');
  tabs.appendChild(btn);
 }
 parent.appendChild(tabs);
 if(!summary)return;
 var sec=element('section','dossier'),lbl=element('div','section-label',tr('Campaign Record')),grid=element('div','stat-grid'),cards=[['Events won',number(summary.totalWins),'vital'],['World bosses slain',number(summary.bossWins),'vital'],['Regions defended',number(summary.zonesCleared),''],['Active events',summary.activeMetas?fmt('{events} ({metas} metas)',{events:number(summary.activeEvents),metas:number(summary.activeMetas)}):number(summary.activeEvents),'']],c,card;
 lbl.appendChild(element('small','',tr('THIS CHARACTER')));sec.appendChild(lbl);
 for(i=0;i<cards.length;i++){c=cards[i];card=element('div','stat-card'+(c[2]?' '+c[2]:''));card.appendChild(element('span','',tr(c[0])));card.appendChild(element('b','',c[1]));grid.appendChild(card);}
 sec.appendChild(grid);parent.appendChild(sec);
}

function identity(info,isNpc){var box=element('div','identity'),mark;if(isNpc){mark=element('div','identity-mark',info.level);mark.appendChild(element('small','',tr('LEVEL')));}else mark=itemIcon(info.id,'identity-mark');box.appendChild(mark);var title=element('h2','',data.title);if(!isNpc)title.title=tooltip(info.id);box.appendChild(title);tag(box,isNpc?human(info.rating):human(info.quality),'emphasis');tag(box,isNpc?human(info.rank):fmt('Level {level}',{level:info.level}));tag(box,human(info.race));tag(box,fmt('ID {id}',{id:info.id}));var actions=element('div','identity-actions');if(isNpc){actions.appendChild(mapButton('View spawns on map','npc-spawns',info.id,'primary'));actions.appendChild(button(fmt('Browse spawn areas ({count})',{count:data.locations||0}),function(){go({view:'locations',id:info.id});}));}else actions.appendChild(mapButton('Source locations on map','item-sources',info.id,'primary'));box.appendChild(actions);return box;}
function filters(){var draft=drafts[section],parts=[],i,key,mobs=section==='npcs',keys=(mobs?creatureFields:itemFields).concat(['minLevel','maxLevel']);if(draft.q)parts.push('"'+draft.q+'"');for(i=0;i<keys.length;i++){key=keys[i];if(draft[key])parts.push(key==='minLevel'?fmt('Level {level}+',{level:draft[key]}):key==='maxLevel'?fmt('Up to level {level}',{level:draft[key]}):key==='group'?groupName(draft[key]):human(draft[key]));}if(!mobs&&draft.race)parts.push(human(draft.race));return parts;}
function categories(parent,mobs){if(filters().length)return;var choices=mobs?[['NORMAL','Normal','Roaming creatures','\u25c7'],['ELITE','Elite','Formidable foes','\u2726'],['HERO','Hero','Powerful encounters','\u2694'],['LEGENDARY','Legendary','Rare adversaries','\u265b']]:[['Weapons','Weapons','Blades, bows & more','\u2694'],['Armour','Armour','Battle-ready gear','\u25c8'],['Accessories','Accessories','Jewels & adornments','\u25c7'],['Materials','Materials','Crafting essentials','\u2692'],['Recipes','Recipes','Craft & morph','\u25a4'],['Enhancement','Enhancement','Refine your equipment','\u2726'],['Quest','Quest items','Your next adventure','!'],['Other','Other finds','Explore the archive','\u2736']],wrap=element('div','archive-gates'),i,row,tile,active=drafts[section][mobs?'rating':'category'];
for(i=0;i<choices.length;i++){row=choices[i];tile=button('',(function(value){return function(){var next=readDraft();next[mobs?'rating':'category']=active===value?'':value;if(!mobs)next.group='';go(next,false);};})(row[0]),'archive-gate'+(active===row[0]?' active':''));tile.setAttribute('aria-pressed',active===row[0]?'true':'false');tile.appendChild(element('span','gate-mark gate-'+row[0].toLowerCase(),row[3]));tile.appendChild(element('b','',tr(row[1])));tile.appendChild(element('small','',tr(row[2])));wrap.appendChild(tile);}parent.appendChild(wrap);}

function formatHistoryDetail(row){
 if(row.entries&&row.entries.length){
  var parts=[],j,ent;
  for(j=0;j<row.entries.length;j++){
   ent=row.entries[j];
   parts.push(ent.chainTitle+(ent.worldBoss?' '+tr('[World Boss]'):'')+' \u00d7'+ent.wins);
  }
  if(row.extraCount>0)parts.push(fmt('+{count} more',{count:row.extraCount}));
  return parts.join(' \u00b7 ');
 }
 return row.detail||'';
}

function render(){var view=data.view,rows=$('rows'),heading=$('heading'),i,row,node,name,info,side,stats,values,key,meter,fill,pct,timerText,evLabel;
heading.innerHTML='';rows.innerHTML='';$('notice').className='';text($('notice'),archiveDetail(data.notice||''));navigation();updateGlance(data);text($('breadcrumb'),tr(view==='events'?'III / WORLD EVENTS & METAS':view==='items'?'I / ITEM ARCHIVE':view==='npcs'?'II / BESTIARY':view==='npc'?'BESTIARY / CREATURE DOSSIER':view==='item'?'ITEM ARCHIVE / ACQUISITION':view==='locations'?'BESTIARY / SPAWN AREAS':'FIELD ARCHIVES / REFERENCE'));
text($('drop-rate'),data.dropRate!=null?fmt('Your drop rate: ×{rate}. Includes server rate, Boons, buffs and blessings. Excludes creature skills and level penalties.',{rate:data.dropRate}):'');
if(data.item){heading.appendChild(identity(data.item,false));if(data.modifiers&&data.modifiers.length){values={};for(i=0;i<data.modifiers.length;i++){row=data.modifiers[i];values[human(row.name)+(row.conditional?' '+tr('(conditional)'):'')]=row.value;}statSection(heading,'Item attributes',values);}}
else if(data.npc){heading.appendChild(identity(data.npc,true));if(data.stats){stats=data.stats;values={};if(stats.HP!=null)values.HP=stats.HP;if(stats.MP!=null)values.MP=stats.MP;statSection(heading,'Vitality',values);values={};for(key in stats)if(stats.hasOwnProperty(key)&&key!=='HP'&&key!=='MP')values[key]=stats[key];statSection(heading,'Combat profile',values);}}
else if(view==='events'){eventHero(heading,data.summary);}
else{heading.appendChild(element('h2','',view==='items'?tr('The item archive'):tr('The bestiary')));if(view==='items'||view==='npcs'){var parts=filters();heading.appendChild(element('p','intro',parts.length?fmt('Showing {filters}',{filters:parts.join(' / ')}):tr(view==='npcs'?'Explore creatures and bosses. Open an entry for combat stats, loot and recorded spawn areas.':'Trace equipment, materials and rare finds back to the creatures, quests and crafts that supply them.')));categories(heading,view==='npcs');}}
if(view==='locations'){heading.appendChild(button(tr('Creature dossier'),function(){go({view:'npc',id:data.id});}));if(!panel)heading.appendChild(mapButton('View spawns on map','npc-spawns',data.id,'primary'));text($('notice'),tr(data.notice||(panel?'Select a spawn area to centre the map. The marker clears after two minutes or when the map closes. Spawn areas are not live sightings.':'Recorded spawn areas, not live sightings. View them on the map and select an area there to centre it. Market Codex returns to this page.')));}
text($('list-title'),tr(view==='events'?(data.mode==='live'?'Live Events':data.mode==='metas'?'Zone Metas & World Bosses':data.mode==='history'?'My Completion History':'Zone Metas & Completion History'):view==='npc'?'Loot & rewards':view==='item'?'Where to find it':view==='locations'?'Recorded spawn areas':view==='npcs'?'Creatures & bosses':view==='items'?'Discoveries':'Related entries'));$('world-control').style.display=view==='npc'||view==='item'?'':'none';$('world').checked=!!data.includeWorld;
for(i=0;i<data.rows.length;i++){row=data.rows[i];info=row.npc||row;node=element('div','row'+(row.kind==='active_event'?' active_event'+(row.metaBoss?' world-boss':''):row.kind==='meta'?' meta'+(row.phase==='WORLD_BOSS'?' world-boss':''):row.kind==='history_map'?' history_map':row.kind==='npc'?' '+(info.rating||''):'')+(row.kind==='location'?' location'+(panel?' pick':''):'')+(row.kind==='location'&&selected===i?' selected':''));if(row.kind==='location'&&panel)node.onclick=(function(n){return function(){locate(n);};})(i);
if(row.kind==='item')node.appendChild(itemIcon(row.id,'icon'));
else if(row.kind==='active_event')node.appendChild(eventIcon(row.metaBoss?'boss':(row.icon||'kill'),'icon'));
else if(row.kind==='meta')node.appendChild(eventIcon(row.phase==='WORLD_BOSS'||row.phase==='PRE_EVENTS'?'boss':'map-event.png','icon'));
else if(row.kind==='history_map')node.appendChild(eventIcon(row.bossWins>0?'medal-gold.png':'medal-silver.png','icon'));
else if(row.kind==='npc'&&info.level!=null)node.appendChild(element('span','badge',info.level));
else node.appendChild(element('span','badge glyph',row.kind==='location'?'\u2316':row.kind==='quest'?'!':row.kind==='recipe'?'\u2692':'\u25c7'));
evLabel=row.kind==='active_event'?(row.metaBoss?tr('[World Boss]'):row.group?tr('[Group Event]'):tr('Live Event'))+' \u00b7 '+human(row.race)+' \u00b7 '+tr(row.mapName)+' \u00b7 '+fmt('Lv {level}',{level:row.level}):null;
node.appendChild(element('div','kind-label',evLabel||(row.kind==='meta'?human(row.race)+' \u00b7 '+tr(row.mapName)+' \u00b7 '+tr(labels[row.phase]||row.phase):row.kind==='history_map'?tr('Zone completion record'):row.kind==='npc'&&info.rating?human(info.rating)+' / '+human(info.rank):row.kind==='item'?tr(row.category):human(row.kind))));
if(row.kind==='active_event'){
 node.appendChild(element('div','name plain',row.name+(row.road?' \u2014 '+row.road:'')));
 node.appendChild(element('div','detail',(row.stage?row.stage+' \u00b7 ':'')+(row.objective||'')));
 meter=element('div','meta-meter');fill=element('div','meta-fill'+(row.metaBoss?' boss':''));fill.style.width=Math.max(0,Math.min(100,Math.round((row.progress||0)/10)))+'%';meter.appendChild(fill);node.appendChild(meter);
 side=element('div','row-side',fmt('{time} left',{time:clock(row.seconds)}));
 side.appendChild(element('small','',fmt('{count} defenders',{count:number(row.participants||0)})));
 side.appendChild(spotButton('Locate on map',row,'primary'));
 node.className+=' has-map';node.appendChild(side);rows.appendChild(node);continue;
}
if(row.kind==='meta'){node.appendChild(element('div','name plain',row.name+' \u2014 '+row.landmark));
timerText=row.phase==='PRE_EVENTS'?fmt('Pre-events {done}/{total}',{done:row.preDone,total:row.preTotal}):row.phase==='WORLD_BOSS'?tr('Boss summoned!'):row.phase==='COOLDOWN'?fmt('Cooldown {minutes}m',{minutes:row.cooldownMinutes}):row.nextTimerMinutes>=0?fmt('Next timer {minutes}m',{minutes:row.nextTimerMinutes}):'';
info=fmt('World Boss: {boss} (Lv {level}) \u00b7 Pressure {pressure}/{threshold}',{boss:row.bossName,level:row.bossLevel,pressure:row.pressure,threshold:row.threshold})+(timerText?' \u00b7 '+timerText:'');
node.appendChild(element('div','detail',info));
pct=row.phase==='WORLD_BOSS'||row.phase==='PRE_EVENTS'?100:Math.min(100,Math.round((row.pressure||0)*100/Math.max(1,row.threshold||100)));
meter=element('div','meta-meter');fill=element('div','meta-fill'+(row.phase==='WORLD_BOSS'?' boss':''));fill.style.width=pct+'%';meter.appendChild(fill);node.appendChild(meter);
side=element('div','row-side',row.playerWins?fmt(row.playerWins===1?'{count} win':'{count} wins',{count:number(row.playerWins)}):'');
if(row.playerBossWins)side.appendChild(element('small','',fmt(row.playerBossWins===1?'{count} boss win':'{count} boss wins',{count:number(row.playerBossWins)})));
side.appendChild(spotButton('Locate on map',row,row.phase==='WORLD_BOSS'?'primary':''));
side.appendChild(button(tr('View boss'),(function(bid){return function(){go({view:'npc',id:bid,world:1});};})(row.bossId)));
side.appendChild(mapButton('Boss spawn','npc-spawns',row.bossId));node.className+=' has-map';node.appendChild(side);rows.appendChild(node);continue;}
if(row.kind==='history_map'){node.appendChild(element('div','name plain',tr(row.name)));node.appendChild(element('div','detail',formatHistoryDetail(row)));side=element('div','row-side',fmt(row.wins===1?'{count} win':'{count} wins',{count:number(row.wins)}));if(row.bossWins)side.appendChild(element('small','',fmt('{count} World Boss',{count:number(row.bossWins)})));node.appendChild(side);rows.appendChild(node);continue;}
if(row.kind==='location'||row.kind==='spawn_hint'||row.kind==='event')name=element('div','name plain',row.name);else name=button(row.name,(function(value){return function(){inspect(value);};})(row),'name '+(row.quality||''));if(row.kind==='item')name.title=tooltip(row.id);node.appendChild(name);
info=row.detail?archiveDetail(row.detail):(row.kind==='item'?fmt('Level {level} \u00b7 {kind} \u00b7 ID {id}',{level:row.level,kind:human(row.quality),id:row.id}):row.kind==='npc'?fmt('Level {level} \u00b7 {kind} \u00b7 ID {id}',{level:info.level,kind:human(info.race),id:row.id}):'');if(row.kind==='location')info=fmt('{place} \u00b7 X {x}, Y {y}, Z {z}',{place:tr(row.detail||'Spawn area'),x:Math.round(row.x),y:Math.round(row.y),z:Math.round(row.z)});if(row.min!=null)info+=(info?' \u00b7 ':'')+fmt('Quantity {count}',{count:row.min+(row.max!==row.min?'\u2013'+row.max:'')});node.appendChild(element('div','detail',info));side=rate(row);
if(!side&&row.sources!=null){side=element('div','row-side');side.appendChild(button(fmt(row.sources===1?'{count} source':'{count} sources',{count:row.sources}),(function(value){return function(){inspect(value);};})(row)));if(row.worldDrop)side.appendChild(element('small','',tr('World drops recorded')));}else if(!side&&row.kind==='npc'){side=element('div','row-side',tr('View dossier'));}if(row.kind==='npc'||row.kind==='vendor'){if(!side)side=element('div','row-side');side.appendChild(mapButton('Spawn map','npc-spawns',row.id));node.className+=' has-map';}if(side)node.appendChild(side);rows.appendChild(node);}
if(!data.rows.length){node=element('div','empty');node.appendChild(element('span','empty-mark','\u2726'));node.appendChild(element('div','',tr(view==='events'?(data.mode==='live'?'No live events are active right now. Approach a field Road Warden or check the scheduled Zone Metas.':'No zone metas or event records match your filters.'):view==='locations'||view==='item_locations'?(data.emptyNotice||'No location is indexed. This does not mean the creature never spawns.'): view==='item'?'No source matches this view. World drops, scripted rewards or active events may supply this item.':view==='npc'?'No configured loot in this view. Try including world drops. Scripted encounters may add rewards.':'No entries match these filters. Try a broader level range or reset your search.')));if(view==='items'||view==='npcs'||view==='events')node.appendChild(button(tr('Reset filters'),reset));rows.appendChild(node);}
text($('count'),fmt(view==='events'?'{count} entries':view==='npcs'?'{count} creatures':view==='items'?'{count} items':'{count} entries',{count:number(data.total)}));text($('page'),(data.page+1)+' / '+data.pages);$('previous').disabled=data.page===0;$('next').disabled=data.page+1>=data.pages;state.page=data.page;if(view==='items'||view==='npcs'||view==='events')drafts[view]=copy(state);
}

function readDraft(){if(section==='events'){var evNext={view:'events',page:0,q:$('query').value.replace(/^\s+|\s+$/g,''),mode:$('eventMode').value||'all'};if($('eventFaction').value)evNext.faction=$('eventFaction').value;return evNext;}var next={view:section,page:0,q:$('query').value.replace(/^\s+|\s+$/g,'')},keys=(section==='npcs'?creatureFields:itemFields).concat(['minLevel','maxLevel','sort']),i,key,value;for(i=0;i<keys.length;i++){key=keys[i];value=$(key).value;if(value)next[key==='faction'?'race':key]=value;}return next;}
function apply(){if(section==='events'){var evDraft=readDraft();drafts[section]=copy(evDraft);go(evDraft,!(state.view===section));return false;}var next=readDraft(),min=next.minLevel||'0',max=next.maxLevel||'255';if(!/^\d{1,3}$/.test(min)||!/^\d{1,3}$/.test(max)||Number(min)>Number(max)||Number(max)>255){$('notice').className='error';text($('notice'),tr('Use whole levels from 0 to 255, with the minimum no higher than the maximum.'));return false;}drafts[section]=copy(next);go(next,!(state.view===section));return false;}
function reset(){drafts[section]=section==='events'?{view:'events',page:0,mode:'all'}:{view:section,page:0};controls();go(drafts[section],state.view!==section);}
function switchSection(next){if(section===next&&(state.view===next))return;drafts[section]=readDraft();section=next;go(drafts[next]);}

$('back').onclick=function(){if(history.length)go(history.pop(),false);else if(session)location.href='/market?session_id='+session;};
$('refresh').onclick=function(){load();};
$('items').onclick=function(){switchSection('items');};
$('creatures').onclick=function(){switchSection('npcs');};
$('events').onclick=function(){switchSection('events');};
$('eventMode').onchange=apply;$('eventFaction').onchange=apply;
$('target').onclick=function(){go({view:'target',world:1});};
$('close').onclick=function(){mapAction('close');};
$('previous').onclick=function(){state.page--;load();};
$('next').onclick=function(){state.page++;load();};
$('search').onsubmit=apply;$('reset').onclick=reset;$('category').onchange=function(){populateGroups(this.value,'');};
$('world').onchange=function(){state.world=this.checked?1:0;state.page=0;load();};

var races='ELYOS ASMODIANS LYCAN CONSTRUCT CARRIER DRAKAN LIZARDMAN TELEPORTER NAGA BROWNIE KRALL SHULACK BARRIER PC_LIGHT_CASTLE_DOOR PC_DARK_CASTLE_DOOR DRAGON_CASTLE_DOOR GCHIEF_LIGHT GCHIEF_DARK DRAGON OUTSIDER RATMAN DEMIHUMANOID UNDEAD BEAST MAGICALMONSTER ELEMENTAL LIVINGWATER NONE PC_ALL DEFORM NEUT GHENCHMAN_LIGHT GHENCHMAN_DARK EVENT_TOWER_DARK EVENT_TOWER_LIGHT GOBLIN TRICODARK NPC LIGHT DARK WORLD_EVENT_DEFTOWER ORC DRAGONET SIEGEDRAKAN GCHIEF_DRAGON WORLD_EVENT_BONFIRE DOOR_KILLER LF5_Q_ITEM'.split(' '),i;
for(i=0;i<races.length;i++)option($('race'),races[i],human(races[i]));

var qparts=location.search.substr(1).split('&'),qkv;
for(i=0;i<qparts.length;i++){
 qkv=qparts[i].split('=');
 if(qkv.length===2&&qkv[0]==='view'){
  var qv=decodeURIComponent(qkv[1]);
  if(qv==='items'||qv==='npcs'||qv==='events'){state={view:qv,page:0};if(qv==='events')state.mode='all';section=qv;drafts[section]=copy(state);}
  else if(panel)state.view=qv;
 }
 else if(qkv.length===2&&qkv[0]==='target'&&panel)state.target=decodeURIComponent(qkv[1]);
}
if(panel){document.body.className='panel';$('close').style.display='';}
$('map-codex').disabled=!canMap();$('map-codex').title=tr(canMap()?'Resume the map Codex with its own page and filters.':'Available inside Aion');$('map-codex').onclick=function(){showMap('resume-map',0);};
if(canMap()&&!panel)AionObject.CodexAction('clear-markers',0,0,0,0);
controls();load();
}());
