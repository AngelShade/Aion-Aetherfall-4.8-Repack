-- Unit-frame native geometry baselines, resizing pins, and MoveUI bounds.
-- Registered with UnitFrames via RegisterGeometry; keeps native targeting/menu owners intact.
local N=AF.Native
local D=AFCore and AFCore.DIALOG or {}
local geometry={}
local partyAttachToken,partyAttached
local restoring=false

local function isEnabled(group) return AF:Call('UnitFrames','IsEnabled',group) end
local function isActive() return AF:Call('UnitFrames','IsActive') end
local function unitDb(group) return AF:Call('UnitFrames','UnitSettings',group) end

local function dimensions(g)
    local settings,on=unitDb(g.group),not restoring and isActive() and isEnabled(g.group)
    return on and settings and (settings.frameWidth or 100)/100 or 1,
        on and settings and (settings.frameHeight or 100)/100 or 1
end

local function partyGapTrimmed(g)
    local settings=g.group=='party' and unitDb('party')
    return settings and not restoring and isActive() and isEnabled('party') and (settings.showVoice or 0)==0 or false
end

local function nodeRect(g,path,r,sx,sy,trimmed)
    if g.group=='party' and (sx~=1 or sy~=1 or trimmed) then
        local flight=path:match('^(ctn_member%d+)/fly_gauge$')
        if flight then local row=g.nodes[flight];return row[1]*sx+math.max(0,200*sx-56),row[2]*sy+1,r[3],r[4] end
        local rowPath=path:match('^(ctn_member%d+)/#1$')
        if rowPath then
            if trimmed then return nil end -- Parked off screen by park() so it never blocks buff tooltips.
            local row=g.nodes[rowPath] -- Move only: preserve readable native voice input and 29x22 art.
            return row[1]*sx+200*sx+2,row[2]*sy+math.max(0,(row[4]*sy-22)/2),r[3],r[4]
        end
        return r[1]*sx,r[2]*sy,200*sx+(trimmed and 0 or 2+29),r[4]*sy
    end
    return r[1]*sx,r[2]*sy,r[3]*sx,r[4]*sy
end

-- Immutable UI-unit baselines per native instance prevent compounded sizing across re-logins.
local function captureGeometry(id,d,group,nativeTable)
    if not d or not d.instance then return end
    local token,g=N.Identity(d),geometry[id]
    if g and g.token==token then return g end
    local restored=AFCore.PinRestore and N.Number(AFCore.PinRestore(id))
    if restored and restored>0 then d=N.Dialog(id);if not d or N.Identity(d)~=token then return end end
    local s=N.Scale();g={token=token,group=group,w=d.w/s,h=d.h/s,nodes={},paths={}}
    local function capture(path)
        local x,y,w,h=AFCore.Rect(id,path,'any')
        if N.Number(x) and N.Number(w) and w>0 and h>0 then
            g.nodes[path]={(x-d.x)/s,(y-d.y)/s,w/s,h/s};g.paths[#g.paths+1]=path
        end
    end
    if group=='party' then
        for i=1,6 do
            capture('ctn_member'..i);capture('ctn_member'..i..'/#1');capture('ctn_member'..i..'/fly_gauge')
        end
        local _,_,w,h=AFCore.Rect(id,'select','any')
        if N.Number(w) and N.Number(h) and w>0 and h>0 then g.selection={w/s,h/s} end
    else
        local native=nativeTable[group]
        if native and native.rect then capture(native.rect) end
        for _,path in ipairs(native and native.rects or {}) do capture(path) end
    end
    geometry[id]=g;return g
end

local function dialogSize(id,d)
    local g=geometry[id];if not g or not d or g.token~=N.Identity(d) then return end
    local sx,sy=dimensions(g);local trimmed=partyGapTrimmed(g)
    if sx==1 and sy==1 and not trimmed and not (g.held or g.partial) then return end
    if sx==1 and sy==1 and not trimmed then return g.w*N.Scale(),g.h*N.Scale() end
    local w,h=trimmed and 0 or g.w*sx,g.h*sy
    for path,r in pairs(g.nodes) do
        if not path:find('/',1,true) then
            local x,y,rw,rh=nodeRect(g,path,r,sx,sy,trimmed)
            w=math.max(w,x+rw+(trimmed and 2 or 0));h=math.max(h,y+rh)
        end
    end
    local s=N.Scale();return w*s,h*s
end

local function moverBounds(id,d,frames)
    local g=geometry[id];if not d or not g or g.token~=N.Identity(d) or not isEnabled(g.group) then return end
    if g.group=='party' then local w,h=dialogSize(id,d);if w then return 0,0,w,h end;return end
    local f,s=frames[g.group],N.Scale();local sx,sy=dimensions(g)
    local p=f and (f.native.rect or f.native.rects and f.native.rects[f.rectIndex or 1]);local r=p and g.nodes[p]
    if r then return r[1]*s*sx,r[2]*s*sy,r[3]*s*sx,r[4]*s*sy end
    return 0,0,g.w*s*sx,g.h*s*sy
end

local function hold(pinned,onlyGroup)
    for id,g in pairs(geometry) do
        local d=N.Dialog(id)
        if d and N.Identity(d)==g.token and (not onlyGroup or g.group==onlyGroup) then
            local sx,sy=dimensions(g);local trimmed=partyGapTrimmed(g);local resized=sx~=1 or sy~=1 or trimmed
            if resized or g.held or g.partial then
                local s=N.Scale();local stamp=tostring(s)..':'..tostring(sx)..':'..tostring(sy)..':'..(trimmed and 't' or 'f')
                local changed,complete=g.pinSignature~=stamp,true
                for _,path in ipairs(g.paths) do
                    local r,key=g.nodes[path],'uf:'..id..':'..path;local x,y,w,h=nodeRect(g,path,r,sx,sy,trimmed)
                    if x then
                        if not changed or AFCore.Pin(id,x*s,y*s,0,false,w*s,h*s,path,'any') then
                            if resized then pinned[key]={id,path} else AFCore.Pin(id,nil,nil,nil,nil,nil,nil,path) end
                        else complete=false end
                    end
                end
                if g.selection then
                    local w,h=g.selection[1]*sx*s,g.selection[2]*sy*s
                    if not changed or AFCore.Pin(id,0,0,7,false,w,h,'select','any') then
                        if resized then pinned['uf:'..id..':select']={id,'select'} else AFCore.Pin(id,nil,nil,nil,nil,nil,nil,'select') end
                    else complete=false end
                end
                if not pinned[id] then
                    local w,h=dialogSize(id,d)
                    local ok=not changed and g.sizeOnly or AFCore.Pin(id,0,0,7,false,w,h)
                    if ok and resized then pinned[id]=true elseif not ok then complete=false end
                    if not resized then AFCore.Pin(id) end
                    g.sizeOnly=resized and ok or nil
                else g.sizeOnly=nil end
                g.partial=resized and not complete;g.held,g.pinSignature=resized and complete,resized and complete and stamp or nil
                if g.group=='party' and changed and complete then g.auraPending=true end
            end
            -- One native aura layout after the batch; no unchanged-tick replay.
            if g.auraPending and partyAttached and AFCore.PartyFrames and AFCore.PartyFrames(true,true) then
                g.auraPending=nil
            end
        end
    end
end

local function restore(group) restoring=true;hold({},group);restoring=nil end
local function resetPins() for _,g in pairs(geometry) do g.pinSignature,g.sizeOnly=nil,nil end end
local function clear() geometry={} end
local function get(id) return geometry[id] end
local function attachParty(party,settled)
    local token=N.Identity(party)
    if partyAttachToken~=token and settled then
        partyAttachToken=token
        partyAttached=AFCore.PartyFrames and AFCore.PartyFrames(true)
    end
    return partyAttached
end
local function detachParty()
    if partyAttached and AFCore.PartyFrames then AFCore.PartyFrames(false) end
    partyAttachToken,partyAttached=nil,nil
end

AF:Call('UnitFrames','RegisterElement','Geometry',{
    Capture=captureGeometry,
    Dimensions=dimensions,
    DialogSize=dialogSize,
    MoverBounds=moverBounds,
    Hold=hold,
    Restore=restore,
    ResetPins=resetPins,
    Clear=clear,
    Get=get,
    AttachParty=attachParty,
    DetachParty=detachParty,
    IsPartyAttached=function() return partyAttached end,
})
