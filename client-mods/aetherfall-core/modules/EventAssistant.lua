-- The World Event assistant: Guild Wars 2's event tracker for Aetherfall's world events (server module
-- services/dynamicevents). Shows the event around the player: icon, title, [Group Event], current part,
-- objective with its count, progress bar, time left and the player's medal so far. Reads only
-- AFCore.Event() (Core 1.3.31+ event_assistant.h, which asks the server only while the World Event quest is
-- in the journal). Owns its standalone interactive dialog AFHEvent (layout/event_assistant.py), with
-- graceful fallback when running on an older retained XML where pieces lived on AFHFrames.
local M=AF:NewModule('EventAssistant',{scope='profile',needs={'Lifecycle'},defaults={
    enabled={true,'bool'},
    offsetX={0,'int',-1600,1600},
    offsetY={0,'int',-1000,1000},
}})
local N,K=AF.Native,AF.Skin
local L=AFCore and AFCore.Translate or function(text) return text end
local PREFIX='Textures/UI/AetherfallEvents/'
local MIN_WIDTH,MAX_WIDTH,EVENT_MOVER=360,440,0x827
local PAD_X,PAD_TOP,PAD_BOTTOM,LINE_H,BAR_H=16,12,14,16,10
local BASE_HEIGHT=50+LINE_H+4+BAR_H+4+LINE_H+PAD_BOTTOM
local COLLAPSED_HEIGHT=48
local PARTS={'Panel','BarBack','BarFill','Icon','Medal','Title','Group','Stage','Objective','Count','Timer'}
local S={widgets={},bound=false,shown=false,unlocked=false,forceMover=false,collapsed=false,width=MIN_WIDTH,height=BASE_HEIGHT}
local MEDALS={G='medal-gold.dds',S='medal-silver.dds',B='medal-bronze.dds'}
local MEDAL_TIPS={G='Gold contribution tier',S='Silver contribution tier',B='Bronze contribution tier'}
local ICONS={kill=true,defend=true,escort=true,boss=true,retake=true,group=true,chest=true}

local function setTooltip(widget,tip)
    if not widget or type(widget.SetTooltip)~='function' then return end
    if S.tips[widget]==tip then return end
    S.tips[widget]=tip
    pcall(widget.SetTooltip,widget,tip or '')
end

local function bind()
    if S.bound then return true end
    local host=_G.AFHEvent
    local standalone=host~=nil
    if not standalone and not N.Widget('H','Frames') then return false end
    for _,part in ipairs(PARTS) do
        local widget=_G['AFHFEvent'..part]
        if not widget then return false end
        S.widgets[part]=widget
    end
    S.dialog=host
    S.standalone=standalone
    S.widgets.Locate=_G.AFHFEventLocate
    S.widgets.Collapse=_G.AFHFEventCollapse
    S.tips={}
    local w=S.widgets
    K.Image(w.Panel,0,PREFIX..'panel.dds')
    K.Image(w.BarBack,0,PREFIX..'bar-back.dds')
    K.Image(w.BarFill,0,PREFIX..'bar-fill.dds')
    K.Text(w.Title,'Gold');K.Text(w.Stage,'Ice');K.Text(w.Objective,'Mist');K.Text(w.Count,'Ice');K.Text(w.Timer,'Mist')
    K.Text(w.Group,'#e8a08e')
    for _,widget in pairs(w) do K.Hide(widget) end
    if S.dialog then K.Hide(S.dialog) end
    S.shown=false;S.lastKey=nil
    S.bound=true
    return true
end

-- Where the panel sits in interface units: MoveUI box if saved, else top right below the minimap, always fully on screen.
local function origin(pw,ph)
    pw,ph=pw or S.width or MIN_WIDTH,ph or S.height or BASE_HEIGHT
    local sw,sh=N.Screen();local s=N.Scale();local W,H=sw/s,sh/s
    local saved=AF.Movers:Get(EVENT_MOVER)
    if saved then
        return math.max(0,math.min(W-pw,saved[1]*W)),math.max(0,math.min(H-ph,saved[2]*H))
    end
    local x=W-pw-16+(tonumber(M.db.offsetX) or 0)
    local y=260+(tonumber(M.db.offsetY) or 0)
    return math.max(0,math.min(W-pw,x)),math.max(0,math.min(H-ph,y))
end

local function moverRect()
    local s=N.Scale();local pw,ph=S.width or MIN_WIDTH,S.height or BASE_HEIGHT
    local x,y=origin(pw,ph)
    return x*s,y*s,pw*s,ph*s
end

local function measure(widget,text)
    if not text or text=='' then return 0 end
    local px=K.TextWidth(widget,text)
    if px and px>0 then return px end
    return math.ceil(#text*7.2)
end

local function cleanCount(text)
    if not text or text=='' then return '' end
    return (tostring(text):gsub('^%s*%-%s*',''))
end

local function hide()
    if not S.shown then return end
    for _,widget in pairs(S.widgets) do K.Hide(widget) end
    if S.dialog then K.Hide(S.dialog) end
    S.shown=false;S.lastKey=nil;S.spot=nil
end

local function clock(seconds)
    seconds=math.max(0,math.floor(seconds or 0))
    return string.format('%d:%02d',math.floor(seconds/60),seconds%60)
end

function M:Click(action)
    g_AddonName='RelicCalc'
    if action=='collapse' then
        S.collapsed=not S.collapsed
        S.lastKey=nil
        M:Refresh()
    elseif action=='locate' then
        local spot=S.spot
        if spot and spot[1] and spot[1]>0 and AFCore and AFCore.ShowLocation then
            AFCore.ShowLocation(spot[1],spot[2],spot[3],spot[4])
        end
    end
end

function M:Refresh()
    if (not M.db.enabled and not (S.forceMover and S.unlocked)) or not AFCore.Event then hide();return end
    if not S.bound then bind() end
    local active,chain,stage,objective,count,progress,seconds,medal,icon,group,shield,outcome,map,ex,ey,ez=AFCore.Event()
    local preview=not active and S.unlocked and (M.db.enabled or S.forceMover)
    if not active and not preview then hide();return end
    if not S.bound then return end
    if not AF:Call('Lifecycle','IsReady') or N.PlayerIdentity()~=AF:Call('Lifecycle','Identity') then hide();return end
    if preview then
        chain,stage,objective,count,progress,seconds,medal,icon,group,shield,outcome=L('World Event'),L('MoveUI preview'),L('Drag the World Event box to position this tracker'),'3/6',0.5,240,'G','defend',false,false,''
        map,ex,ey,ez=nil,nil,nil,nil
    end
    S.spot=(map and N.Number(map) and map>0) and {map,N.Number(ex) or 0,N.Number(ey) or 0,N.Number(ez) or 0} or nil
    local sw,sh=N.Screen();local scale=N.Scale()
    local hasLoc=S.spot~=nil and AFCore.ShowLocation~=nil
    local titleText=chain or ''
    local stageText=stage or ''
    local outcomeText=(type(outcome)=='string' and outcome~='') and L(outcome) or ''
    local hasGroup=(group or shield) and true or false
    local groupText=shield and L('Shielded - defeat the reinforcements') or group and L('[Group Event]') or ''
    local objText=objective or ''
    local countText=cleanCount(count)
    local timerText=outcomeText~='' and outcomeText or string.format(L('%s left'),clock(seconds))
    local fill=math.max(0,math.min(1,tonumber(progress) or 0))
    local fillPct=math.floor(fill*200+.5)
    local saved=AF.Movers:Get(EVENT_MOVER)
    local key=table.concat({
        tostring(sw),tostring(sh),tostring(scale),saved and (saved[1]..','..saved[2]) or (tostring(M.db.offsetX)..','..tostring(M.db.offsetY)),
        S.collapsed and '1' or '0',hasLoc and '1' or '0',titleText,stageText,groupText,objText,countText,timerText,
        tostring(fillPct),tostring(medal),tostring(icon),tostring(group),tostring(shield),
    },'\31')
    if S.shown and S.lastKey==key then return end
    S.lastKey=key

    local w=S.widgets
    local btnReserve=(w.Collapse and 24 or 0)+(hasLoc and w.Locate and 42 or 0)
    local medalReserve=MEDALS[medal] and 34 or 0
    local rightReserve=math.max(44,btnReserve+medalReserve+16)
    local timerW=timerText~='' and math.max(76,math.min(140,math.ceil(measure(w.Timer,timerText))+10)) or 0
    local need=MIN_WIDTH
    need=math.max(need,measure(w.Title,titleText)+52+rightReserve)
    need=math.max(need,measure(w.Stage,stageText)+52+rightReserve)
    if not S.collapsed then
        if hasGroup then need=math.max(need,measure(w.Group,groupText)+74) end
        need=math.max(need,measure(w.Objective,objText)+PAD_X*2+8)
        need=math.max(need,measure(w.Count,countText)+timerW+PAD_X*2+(timerW>0 and 16 or 8))
    end
    local pw=math.max(MIN_WIDTH,math.min(MAX_WIDTH,math.ceil(need)))
    local objOff=hasGroup and 68 or 50
    local barOff=objOff+LINE_H+4
    local footOff=barOff+BAR_H+4
    local ph=S.collapsed and COLLAPSED_HEIGHT or (footOff+LINE_H+PAD_BOTTOM)
    S.width,S.height=pw,ph
    local ox,oy=origin(pw,ph)
    local x,y=S.standalone and 0 or ox,S.standalone and 0 or oy
    if S.standalone then
        K.Place(S.dialog,ox,oy,pw,ph);K.Show(S.dialog)
    else
        local canvas=N.Widget('H','Frames')
        if canvas then K.Place(canvas,0,0,sw/scale,sh/scale);K.Show(canvas) end
    end

    local innerW=pw-PAD_X*2
    local headX,headW=x+52,math.max(40,pw-52-rightReserve)
    local objY,barY,footY=y+objOff,y+barOff,y+footOff
    local countW=timerW>0 and math.max(60,innerW-timerW-10) or innerW
    K.Place(w.Panel,x,y,pw,ph)
    K.Place(w.Icon,x+14,y+(S.collapsed and 9 or PAD_TOP),30,30)
    local rightX=x+pw-12
    if w.Collapse then
        rightX=rightX-20
        K.Place(w.Collapse,rightX,y+10,20,20)
        K.Button(w.Collapse,20,20,false,false,'action')
        K.SetText(w.Collapse,S.collapsed and '+' or '-')
        setTooltip(w.Collapse,L(S.collapsed and 'Expand World Event details' or 'Collapse World Event details'))
        K.Show(w.Collapse)
        rightX=rightX-4
    end
    if w.Locate then
        if hasLoc then
            rightX=rightX-38
            K.Place(w.Locate,rightX,y+10,38,20)
            K.Button(w.Locate,38,20,false,false,'action')
            K.SetText(w.Locate,L('Map'))
            setTooltip(w.Locate,L('Show this World Event on the World Map'))
            K.Show(w.Locate)
            rightX=rightX-4
        else K.Hide(w.Locate) end
    end
    if MEDALS[medal] then
        local mx=math.min(x+pw-40,rightX-26)
        K.Place(w.Medal,mx,y+10,26,26)
        K.Image(w.Medal,0,PREFIX..MEDALS[medal])
        setTooltip(w.Medal,L(MEDAL_TIPS[medal]))
        K.Show(w.Medal)
    else K.Hide(w.Medal) end
    K.Place(w.Title,headX,y+(S.collapsed and 8 or PAD_TOP),headW,LINE_H)
    K.Place(w.Stage,headX,y+(S.collapsed and 25 or (PAD_TOP+18)),headW,LINE_H)
    K.Image(w.Icon,0,PREFIX..'icon-'..(ICONS[icon] and icon or 'kill')..'.dds')
    K.SetText(w.Title,titleText)
    K.SetText(w.Stage,S.collapsed and (timerText~='' and (stageText..'  ('..timerText..')') or stageText) or stageText)
    K.Show(w.Panel);K.Show(w.Icon);K.Show(w.Title);K.Show(w.Stage)
    if S.collapsed then
        for _,part in ipairs({'Group','Objective','BarBack','BarFill','Count','Timer'}) do K.Hide(w[part]) end
    else
        K.Place(w.Group,headX,y+PAD_TOP+36,pw-68,LINE_H)
        K.Place(w.Objective,x+PAD_X,objY,innerW,LINE_H)
        K.Place(w.BarBack,x+PAD_X,barY,innerW,BAR_H)
        K.Place(w.BarFill,x+PAD_X,barY,math.max(1,math.floor(innerW*fill+.5)),BAR_H)
        K.Place(w.Count,x+PAD_X,footY,countW,LINE_H)
        K.Place(w.Timer,x+pw-PAD_X-timerW,footY,math.max(1,timerW),LINE_H)
        K.SetText(w.Group,groupText)
        K.SetText(w.Objective,objText)
        K.SetText(w.Count,countText)
        K.SetText(w.Timer,timerText)
        setTooltip(w.Group,shield and L('Boss is shielded until reinforcements are defeated') or (group and L('Group World Event - stronger foes and shared rewards') or ''))
        for _,part in ipairs({'BarBack','Objective','Count','Timer'}) do K.Show(w[part]) end
        if fill>0 then K.Show(w.BarFill) else K.Hide(w.BarFill) end
        if hasGroup then K.Show(w.Group) else K.Hide(w.Group) end
    end
    S.shown=true
end

function M:Candidates(emit)
    if M.db.enabled or S.forceMover then
        local x,y,w,h=moverRect()
        emit({id=EVENT_MOVER,x=x,y=y,w=w,h=h,exact=true,label='World Event'},true)
    end
end
function M:Move(mv,x,y,sw,sh) AF.Movers:Remember(mv.id,nil,x,y,sw,sh);S.lastKey=nil;M:Refresh() end
function M:Reset(mv) local x,y,w,h=moverRect();AF:Send('MoverGeometry',mv.id,x,y,w,h,nil,nil,false,true);S.lastKey=nil;M:Refresh() end
function M:OnAction(action)
    if action=='unlock' then S.forceMover=true;AF:Send('UnlockEditor',nil,{EVENT_MOVER});return {stop=true} end
end
M:Listen('EditorStateChanged',function(_,unlocked)
    S.unlocked=unlocked and true or false
    if not S.unlocked then S.forceMover=false end
    S.lastKey=nil
    if M.db.enabled or S.shown or S.forceMover then M:Refresh() end
end)
M:Listen('RefreshMovers',function()
    if S.shown or S.unlocked or S.forceMover then S.lastKey=nil;M:Refresh() end
end)
M:Listen('BindCommands',function() bind() end)

-- Five times a second; the data itself changes at most once a second (event_assistant.h).
function M:OnEnable()
    if S.timer then AF.Events:Cancel(S.timer) end
    S.timer=M:Every(4,function() M:Refresh() end)
end
function M:OnDisable()
    if S.timer then AF.Events:Cancel(S.timer);S.timer=nil end
    hide()
end
function M:OnSetting(key)
    if key=='offsetX' or key=='offsetY' then AF.Movers:Forget(EVENT_MOVER) end
    S.lastKey=nil
    M:Refresh()
end
AF.Movers:Register('event-assistant',{owner='EventAssistant',order=60,first=EVENT_MOVER,last=EVENT_MOVER,candidates='Candidates',move='Move',reset='Reset',category='HUD',tab='General World Events'})
