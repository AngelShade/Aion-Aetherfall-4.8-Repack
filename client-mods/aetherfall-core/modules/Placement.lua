-- Native interface policy; no state is shared with other modules.
local M=AF:NewModule('Placement',{scope='profile',needs={'Lifecycle','WorldMap','Appearance'},defaults={}})
local S={}
local N=AF.Native
local D=AFCore and AFCore.DIALOG or {}
local call,n,scale,screen=N.Call,N.Number,N.Scale,N.Screen
local dialog,nativeMovable,identity=N.Dialog,N.Movable,N.Identity
local featureLayout,featureWidget=N.Layout,N.LayoutWidget
local function get(key) return M.db[key] end
local PLUGIN_FIRST=0x20e
local function key(id) return AF.Movers:Key(id) end
local position=function(id,d) return AF.Movers:Get(id,d) end
local remember=function(...) return AF.Movers:Remember(...) end
S.defaults,S.designed,S.observed,S.restoredWindows,S.pins={},{},{},{},{}
local NOTIFICATION_DESIGN = {
    [0x11f] = {950, 845, 166, 137, 'right', 'bottom', 'gm_indicator_dialog'},
    [0x120] = {360, 800, 505, 47, 'left', 'bottom', 'help_indicator_dialog'},
    -- The classic layout's own spot, which leaves the Pet Auto-attack toggle clear of Action Bar 1.
    [0xd5] = {112, 766, 284, 74, 'center', 'bottom', 'pet_dialog'},
}
local function designRef(id) return (N:Resource('design') and N:Resource('design')[id]) or NOTIFICATION_DESIGN[id] end
local alternate, dependent = {}, {}
for name, anchor in pairs(AF.Skin.Aion2Anchors) do
    if D[name] then alternate[D[name]]=anchor end
end
for child, parent in pairs({chat_input='chat',target_delay='target',target_assist_delay='target_assist'}) do
    if D[child] and D[parent] then dependent[D[child]]=D[parent] end
end
local aion2=false
local DOCKS=AF.Skin.Aion2WindowDocks
S.docked={}
local function clamp(x,y,w,h,sw,sh)
    return math.max(0,math.min(sw-w,x)),math.max(0,math.min(sh-h,y))
end
local function authored(anchor,w,h,sw,sh,factor)
    return sw*anchor[1]+factor*anchor[3]-w*anchor[5],sh*anchor[2]+factor*anchor[4]-h*anchor[6]
end
local function dockPoint(spec,d,sw,sh)
    local x,y=spec[2],spec[3]
    local factor=math.min(sw/1920,sh/1080)
    return clamp(x and sw*x[1]+factor*x[2]-d.w*x[3] or d.x,
                 y and sh*y[1]+factor*y[2]-d.h*y[3] or d.y,d.w,d.h,sw,sh)
end
local function samePoint(d,x,y)
    return math.abs(d.x-x)<=.5 and math.abs(d.y-y)<=.5
end
local function dockViewport(sw,sh)
    return tostring(sw)..':'..tostring(sh)..':'..tostring(scale())
end
local function restoreDocks()
    local sw,sh=screen()
    local viewport=dockViewport(sw,sh)
    for id,entry in pairs(S.docked) do
        local d=dialog(id)
        if d and d.name==DOCKS[id][1] and identity(d)==entry.token and entry.x
            and samePoint(d,entry.x,entry.y) and not position(id,d) then
            local origin=entry.origin
            local x,y=origin.x,origin.y
            if origin.viewport~=viewport or origin.w~=d.w or origin.h~=d.h then
                x,y=clamp(x,y,d.w,d.h,sw,sh)
            end
            if not samePoint(d,x,y) then AFCore.Move(id,x,y) end
        end
    end
    S.docked={}
end
local function applyDocks(sw,sh)
    if not aion2 then return end
    local viewport=dockViewport(sw,sh)
    if not S.dockPending and S.dockViewport==viewport then return end
    if AF:Call('Lifecycle','IsUnlocked') then return end
    local changed=S.dockViewport~=viewport
    S.dockPending,S.dockViewport=nil,viewport
    for id,spec in pairs(DOCKS) do
        local d=dialog(id)
        local entry=S.docked[id]
        if not d or d.name~=spec[1] or not nativeMovable(d) or position(id,d) or S.pins[id] then
            S.docked[id]=nil
        elseif not d.shown then
            if entry then entry.visible=false end
        elseif not (S.nativeDrags and S.nativeDrags[id]) then
            local token=identity(d)
            local fresh=not entry or token~=entry.token or not entry.visible
            if fresh or changed then
                -- If the native opener reset a reopened window, its current
                -- position is the one to restore when the skin is disabled.
                local prior=entry and token==entry.token and entry.x and samePoint(d,entry.x,entry.y) and entry
                local x,y=dockPoint(spec,d,sw,sh)
                local origin=prior and prior.origin or {x=d.x,y=d.y,w=d.w,h=d.h,viewport=viewport}
                if samePoint(d,x,y) or AFCore.Move(id,x,y) then
                    local actual=dialog(id) or d
                    S.docked[id]={token=token,visible=true,x=actual.x,y=actual.y,origin=origin}
                end
            end
        end
    end
end
local function lowerHud(id,x,y,w,h,sw,sh,s,factor)
    local bars,player = designRef(D.shortcut_alt),designRef(D.basic_status)
    if not bars or not player then return x,y end
    local gap=8*s
    local barTop=sh-(960-bars[2])*s
    local playerW,playerH=player[3]*s,player[4]*s
    local _,playerY=authored(alternate[D.basic_status],playerW,playerH,sw,sh,factor)
    playerY=math.min(playerY,barTop-gap-playerH)
    if id==D.basic_status then return x,playerY end
    if id==D.skill_delay then return x,math.min(y,playerY-gap-h) end
    y=math.min(y,barTop-gap-h)
    if id==D.buff_status then return math.max(x,(sw+playerW)/2+gap),y end
    x=math.min(x,(sw-playerW)/2-gap-w)
    local chat,input=designRef(D.chat),designRef(D.chat_input)
    if chat and input then
        local cw,ch=chat[3]*s,chat[4]*s
        local cx,cy=authored(alternate[D.chat],cw,ch,sw,sh,factor)
        cy=math.min(cy,sh-ch-input[4]*s)
        if x<cx+cw and x+w>cx then y=math.min(y,cy-gap-h) end
    end
    return x,y
end
local function donorDesign(id,w,h,sw,sh,s)
    local owner=dependent[id]
    local anchor=alternate[owner or id]
    if not anchor then return end
    -- Preserve each native control's dimensions and use the donor's anchors
    -- and pivot. Its offsets are adapted to the available 16:9 canvas.
    local factor=math.min(sw/1920,sh/1080)
    local parent=owner and designRef(owner)
    local aw,ah=parent and parent[3]*s or w,parent and parent[4]*s or h
    local x,y=authored(anchor,aw,ah,sw,sh,factor)
    -- The native bars keep their 12-slot rows and the native gauges retain
    -- their dimensions. Fit the donor docks around those occupied rectangles.
    if id==D.basic_status or id==D.skill_delay or id==D.buff_status or id==D.debuff_status then
        x,y=lowerHud(id,x,y,w,h,sw,sh,s,factor)
    end
    if (id==D.chat or owner==D.chat) and D.chat_input then
        local input=designRef(D.chat_input)
        if input then y=math.min(y,sh-ah-input[4]*s) end
    end
    if parent then
        local saved=AF.Movers:Get(owner)
        if saved then x,y=saved[1]*sw,saved[2]*sh end
        x,y=clamp(x,y,aw,ah,sw,sh)
        y=y+ah+h<=sh and y+ah or y-h
    end
    return clamp(x,y,w,h,sw,sh)
end
local function design(id,width,height)
    local d = designRef(id); if not d then return end
    local s = n((AFCore.Scale())) or 1
    local sw, sh = screen()
    if aion2 then
        local x,y=donorDesign(id,width or d[3]*s,height or d[4]*s,sw,sh,s)
        if x then return x,y,true end
    end
    local x = d[5] == 'center' and sw / 2 + (d[1] - 640) * s or d[5] == 'right' and sw - (1280 - d[1]) * s or d[1] * s
    local y = d[6] == 'bottom' and sh - (960 - d[2]) * s or d[6] == 'middle' and sh / 2 + (d[2] - 480) * s or d[2] * s
    return math.max(0, math.min(sw - d[3] * s, x)), math.max(0, math.min(sh - d[4] * s, y))
end
local defaultSpot
-- Once per login and per screen size, native HUD windows without a user position
-- go to the Aetherfall design position (the game may restore older saved ones).
-- Frames the game re-anchors each time they appear (target, target of target, cast bars,
-- target auras): held at their design spot while shown. Others are placed once, so a
local REANCHORED = {}
for _, name in ipairs({'target', 'target_assist', 'target_delay', 'target_assist_delay', 'skill_delay', 'target_buff', 'help_indicator', 'gm_indicator', 'pet'}) do
    if D[name] then REANCHORED[D[name]] = true end
end
local HUD_IDS = {}
for _, name in ipairs({'basic_status', 'target', 'target_assist', 'party', 'radar', 'start', 'shortcut', 'shortcut_ctrl',
                      'shortcut_alt', 'shortcut_extra', 'shortcut_sep', 'shortcut_sep2', 'chat', 'chat_input', 'exp_bar',
                      'buff_status', 'debuff_status', 'target_buff', 'skill_delay', 'target_delay', 'timer'}) do
    if D[name] then HUD_IDS[D[name]] = true end
end
-- Ordinary windows (and chat, which owns its move_trigger handle) retain native dragging while locked.
local function owned(id, d) return REANCHORED[id] or (HUD_IDS[id] and id ~= D.chat and not nativeMovable(d)) end
local function applyDesign()
    local sw, sh = screen(); local size = math.floor(sw) .. 'x' .. math.floor(sh) .. ':' .. tostring(scale())
    if S.designSize ~= size then S.designSize = size; S.designed = {}; S.defaults = {} end
    for id in pairs(N:Resource('design') or {}) do
        -- Windows the pins hold (resized bars, the start menu, tooltips) are placed by holdPinned.
        if not AF.Movers:Get(id) and not (S.pins and S.pins[id]) then
            local x, y = design(id)
            local d = dialog(id)
            -- Only the window the design was made for (e.g. the second separated bar's id is inferred).
            if d and N:Resource('design')[id][7] and d.name ~= N:Resource('design')[id][7] then d = nil end
            if x and d and (d.shown or REANCHORED[id]) then
                S.defaults[id] = {x / sw, y / sh}
                if S.designed[id] ~= identity(d) or (REANCHORED[id] and d.shown and (math.abs(d.x - x) > 1 or math.abs(d.y - y) > 1)) then
                    AFCore.Move(id, x, y)
                end
                S.designed[id] = identity(d)
            end
        end
    end
end
-- Show/hide the native windows the options switch (off: kept hidden; back on: shown again).
local ATTACHED = {
    {184, 'quest_dialog', 185, 'quest_summary_dialog'},
    {235, 'mailbox_dialog', 236, 'letter_dialog'},
    {244, 'mailbox_other_dialog', 245, 'letter_other_dialog'},
}
local function rectsOverlap(a, b)
    return a.x < b.x + b.w - 1 and b.x < a.x + a.w - 1 and a.y < b.y + b.h - 1 and b.y < a.y + a.h - 1
end
local function besideOwner(owner, child, sw, sh)
    local gap = math.max(2, math.floor(4 * scale() + 0.5))
    local x = owner.x + owner.w + gap
    if x + child.w > sw then x = owner.x - child.w - gap end
    x = math.max(0, math.min(math.max(0, sw - child.w), x))
    local y = math.max(0, math.min(math.max(0, sh - child.h), owner.y))
    return x, y
end
local function followOwners()
    if AF:Call('Lifecycle','IsUnlocked') then return end
    local sw, sh = screen()
    for _, pair in ipairs(ATTACHED) do
        local owner, child = dialog(pair[1]), dialog(pair[3])
        if owner and child and owner.name == pair[2] and child.name == pair[4] and owner.shown and child.shown
            and not (S.nativeDrags and S.nativeDrags[pair[3]])
            and (not position(pair[3], child) or rectsOverlap(owner, child)) then
            local x, y = besideOwner(owner, child, sw, sh)
            if math.abs(child.x - x) > .5 or math.abs(child.y - y) > .5 then AFCore.Move(pair[3], x, y) end
        end
    end
end
-- Apply saved positions and visibility to native windows (engine may re-anchor them).
function M:Enforce()
    applyDesign()
    local sw, sh = screen()
    local size = tostring(sw) .. ':' .. tostring(sh) .. ':' .. tostring(scale())
    if S.positionSize ~= size then S.positionSize, S.observed, S.restoredWindows, S.defaults = size, {}, {}, {} end
    local held = S.pins or {}
    S.observed = S.observed or {}
    S.restoredWindows = S.restoredWindows or {}
    for id = 1, PLUGIN_FIRST - 1 do
        if not AF.Native.IsPluginSlot(id) and (HUD_IDS[id] or AF.Movers:Get(id)) then
            local d = dialog(id); local p = d and position(id, d)
            local prev = S.observed[id]
            if d and (p or HUD_IDS[id]) then
                if not S.defaults[id] then S.defaults[id] = defaultSpot(id, d) end
                local fresh = not prev or prev.token ~= identity(d) or prev.profile ~= AF.DB:ProfileName() or not prev.shown
                -- Ordinary dialogs already remember their position natively.
                -- Restore the profile once, then let their opener/dragging own
                -- close/reopen. Replaying an older addon coordinate on every
                -- Show races the native inventory/attached-window layout.
                local restoreKey = AF.DB:ProfileName() .. ':' .. d.name
                if not HUD_IDS[id] then fresh = S.restoredWindows[id] ~= restoreKey end
                -- Existing ordinary windows are already constructed while hidden.
                -- Restore their profile now, before the opener can paint them,
                -- rather than replaying that restore on the first visible tick.
                -- Conditional HUD placement still waits for its native visibility.
                if p and (d.shown or not HUD_IDS[id]) and not held[id] and fresh and not (S.nativeDrags and S.nativeDrags[id]) then
                    local x = math.max(0, math.min(sw - d.w, p[1] * sw))
                    local y = math.max(0, math.min(sh - d.h, p[2] * sh))
                    if math.abs(d.x-x) > .5 or math.abs(d.y-y) > .5 then
                        if AFCore.Move(id, x, y) then
                            -- SetRect can run the dialog's alignment code.
                            -- Observe its actual result, not the requested rect.
                            d = dialog(id) or d
                            if not HUD_IDS[id] then S.restoredWindows[id] = restoreKey end
                        end
                    elseif not HUD_IDS[id] then
                        S.restoredWindows[id] = restoreKey
                    end

                end
                S.observed[id] = {token = identity(d), shown = d.shown, x = d.x, y = d.y, profile = AF.DB:ProfileName()}
            else
                S.observed[id] = nil
            end
        end
    end
    applyDocks(sw,sh)
    followOwners()
end

local function nativeDragHit(id, d, x, y)
    if not d or d.name == '' or not d.shown or x < d.x or y < d.y or x >= d.x+d.w or y >= d.y+d.h then return false end
    if id == D.chat and d.name == 'chat_dialog' then
        -- The chat is a held HUD frame, but it has its own native move handle.
        local gx, gy, gw, gh, shown = AFCore.Rect(id, 'move_trigger', 'any')
        return shown and gx and x >= gx and y >= gy and x < gx+gw and y < gy+gh
    end
    return nativeMovable(d) and not owned(id,d)
end

-- Save native title dragging only after a foreground mouse press inside the
-- window. Engine layout/focus changes are never user-position edits.
function M:NativeDragTick()
    local cx, cy, down = AFCore.Cursor()
    if not AF:Call('Lifecycle','IsSettled') or AF:Call('Lifecycle','IsUnlocked') or not cx then S.nativeDrags=nil; S.nativeDown=down; return end
    if down and not S.nativeDown then
        S.nativeDrags={}
        for id=1,PLUGIN_FIRST-1 do
            local d=not AF.Native.IsPluginSlot(id) and dialog(id)
            if nativeDragHit(id,d,cx,cy) then
                S.nativeDrags[id]={token=identity(d),x=d.x,y=d.y,w=d.w,h=d.h,cx=cx,cy=cy,savedX=d.x,savedY=d.y}
            end
        end
    end
    local sw,sh=screen()
    local ownerMoved=false
    for id,prev in pairs(S.nativeDrags or {}) do
        local d=dialog(id)
        if d and d.shown and identity(d)==prev.token then
            local dx,dy=cx-prev.cx,cy-prev.cy
            local moved=math.abs(dx)>2 or math.abs(dy)>2
            -- A native opening animation can move/resize every overlapping
            -- frame under a stationary press. Only a frame following actual
            -- cursor displacement is a native user drag. The game stops a window
            -- at the screen edge, so on each axis it may lag the cursor, never lead it.
            local wx,wy=d.x-prev.x,d.y-prev.y
            local follows=math.abs(wx)<=math.abs(dx)+2 and math.abs(wy)<=math.abs(dy)+2
                and wx*dx>=0 and wy*dy>=0
            local changed=math.abs(d.x-prev.savedX)>1 or math.abs(d.y-prev.savedY)>1
            if moved and follows and changed and math.abs(d.w-prev.w)<.5 and math.abs(d.h-prev.h)<.5 then
                remember(id,d,d.x,d.y,sw,sh)
                if owned(id,d) then AF:Send('MarkPinsDirty') end
                if id==AF:Call('WorldMap','Id') then AF:Call('WorldMap','Remember',d.x/sw,d.y/sh) end
                if id==184 or id==235 or id==244 then ownerMoved=true end
                prev.savedX,prev.savedY=d.x,d.y
            end
        end
    end
    if ownerMoved then followOwners() end
    if not down then
        if aion2 and S.nativeDown then S.dockPending=true end
        S.nativeDrags=nil
    end
    S.nativeDown=down
end
local FRAME_CATALOG = AFCore.FrameCatalog and AFCore.FrameCatalog() or {}
-- Where Reset puts a frame: its Aetherfall design spot, else its native layout
-- spot from the catalogue. Only a window known to neither keeps its current spot
-- (previously every ordinary window "reset" to wherever MoveUI first found it).
defaultSpot = function(id, d)
    local sw, sh = screen()
    local dock=aion2 and DOCKS[id]
    if dock and d and d.name==dock[1] and (d.virtual or nativeMovable(d)) then
        local x,y=dockPoint(dock,d,sw,sh)
        return {x/sw,y/sh}
    end
    local dx, dy = design(id)
    if dx then return {dx / sw, dy / sh} end
    local ref = FRAME_CATALOG[id]
    if ref and d and d.name == ref[7] then
        local s = scale()
        local x = ref[5] == 'center' and sw/2 + (ref[1]-640)*s or ref[5] == 'right' and sw-(1280-ref[1])*s or ref[1]*s
        local y = ref[6] == 'bottom' and sh-(960-ref[2])*s or ref[6] == 'middle' and sh/2+(ref[2]-480)*s or ref[2]*s
        return {math.max(0, math.min(sw-ref[3]*s, x)) / sw, math.max(0, math.min(sh-ref[4]*s, y)) / sh}
    end
    return d and {d.x / sw, d.y / sh}
end
function M:Design(id,width,height) return design(id,width,height) end
function M:DesignRef(id) return AF.Copy(designRef(id)) end
function M:Owned(id,d) return owned(id,d) end
function M:IsHud(id) return HUD_IDS[id] end
function M:IsReanchored(id) return REANCHORED[id] end
function M:Reanchored() return function(_,id) return next(REANCHORED,id) end,nil,nil end
function M:CatalogRef(id) return AF.Copy(FRAME_CATALOG[id]) end
function M:DefaultSpot(id,d) return defaultSpot(id,d) end
function M:Default(id,d)
    if not S.defaults[id] and d then S.defaults[id]=defaultSpot(id,d) end
    return AF.Copy(S.defaults[id])
end
function M:QueueVisible(event)
    if aion2 and (event=='GAME_UI_DIALOG_VISIBLE_CHANGED' or event=='SETTLED') then
        S.dockPending=true
        -- Remember a close even when the same instance reopens before the
        -- next layout pass. The native opener may have moved it by then.
        for id,entry in pairs(S.docked) do
            local d=dialog(id)
            if not d or not d.shown or identity(d)~=entry.token then entry.visible=false end
        end
        -- Dock synchronously before WindowMotion's reveal animation starts so windows never jump mid-fade.
        if event=='GAME_UI_DIALOG_VISIBLE_CHANGED' then applyDocks(screen()) end
    end
    if event=='GAME_UI_DIALOG_VISIBLE_CHANGED' then followOwners() end
    for id,previous in pairs(S.observed or {}) do
        local d=dialog(id)
        if not d or not d.shown or identity(d)~=previous.token then S.observed[id]=nil end
    end
end
function M:RecordLocked()
    for id=1,PLUGIN_FIRST-1 do
        local d=not AF.Native.IsPluginSlot(id) and AF.Movers:Get(id) and dialog(id)
        if d and not owned(id,d) then
            S.observed=S.observed or {}
            S.observed[id]={token=identity(d),shown=d.shown,x=d.x,y=d.y,profile=AF.DB:ProfileName()}
        end
    end
end
function M:ResetAll()
    local sw,sh=screen();local prefix=AF.DB:ProfileName()..'.'
    for k in AF.Movers:Positions() do
        if k:sub(1,#prefix)==prefix then
            local id=tonumber(k:sub(#prefix+1));local def=id and S.defaults[id]
            if def then AFCore.Move(id,def[1]*sw,def[2]*sh) end
            AF.Movers:SetKey(k,nil);AF.Movers:SetBinding(k,nil)
        end
    end
    AF.DB:Dirty();AF:Send('ApplySettings',true)
end
function M:Diagnostics() return AF.Copy(S) end
local function switchAppearance(on)
    if aion2==on then return end
    if not on then restoreDocks() end
    aion2=on
    S.dockPending,S.dockViewport=on,nil
    for id in pairs(DOCKS) do S.defaults[id]=nil end
    for id in pairs(alternate) do S.designed[id],S.defaults[id]=nil,nil end
    for id in pairs(dependent) do S.designed[id],S.defaults[id]=nil,nil end
end
function M:OnDisable() switchAppearance(false) end
M:Listen('AppearanceChanged',function() switchAppearance(AF:Call('Appearance','UseAion2Layout')==true) end,-10)
M:Listen('PinsChanged',function(_,pins) S.pins=AF.Copy(pins) end)
M:Listen('ResetLayoutCaches',function(_,full)
    S.designed,S.observed={},{}
    if full then S.designSize=nil; S.dockPending=aion2 end
end)
M:Listen('CharacterChanged',function()
    S.defaults,S.designed,S.restoredWindows,S.designSize,S.popups={},{},{},nil,nil
    S.docked,S.dockPending,S.dockViewport={},aion2,nil
end)
M:Listen('EditorLocked',function(self) self:RecordLocked(); S.dockPending=aion2 end)
M:Listen('ResetObservations',function() S.observed={} end)
M:Listen('ResetAllPositions',M.ResetAll)
M:Phase('native-drag',M.NativeDragTick)
-- Stock pop-ups the game can open past the screen edge (the instance entry prompt was seen off
-- the right edge at UI scale 1.125). Found once by layout name; centred whenever shown outside.
local POPUPS={indun_enter_dialog=true,indun_wait_dialog=true,party_match_instance_offer_dialog=true,party_match_instance_standby_dialog=true}
S.popupTick,S.popupScan=0,0
local function findPopups()
    local found={}
    for id = 1, PLUGIN_FIRST - 1 do
        local d = not AF.Native.IsPluginSlot(id) and dialog(id)
        if d and POPUPS[d.name] then found[#found+1]=id end
    end
    return found
end
local function keepPopupsOnScreen()
    S.popupTick=S.popupTick+1
    if S.popupTick%10~=0 or not AF:Call('Lifecycle','IsReady') then return end
    -- Rescan every 30 s until all are found: a dialog may only exist once the game first builds it.
    if not S.popups or (#S.popups<4 and S.popupTick>=S.popupScan) then S.popups,S.popupScan=findPopups(),S.popupTick+600 end
    local sw,sh=screen()
    for _,id in ipairs(S.popups) do
        local d=dialog(id)
        if d and d.shown and d.w>0 and (d.x<0 or d.y<0 or d.x+d.w>sw or d.y+d.h>sh) then
            AFCore.Move(id,math.floor((sw-d.w)/2),math.floor(math.max(0,(sh-d.h)/3)))
        end
    end
end
M:Phase('fit-windows',keepPopupsOnScreen)
