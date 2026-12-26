-- Feature-local settings and native placement.
AF.DB:RegisterTemplate('ActionBar', {
    enabled = {1, 'toggle'}, rows = {12, 'int', 1, 12, 1},
    size = {40, 'int', 28, 56, 2}, spacing = {2, 'int', 0, 16, 1},
    opacity = {-1, 'int', -1, 100, 1},
})
local instances = {}
local legacyEnabled = {[3] = 'altbar', [4] = 'extrabar', [5] = 'sepbar'}
for i = 1, 6 do
    local legacy = {}
    if i <= 4 then legacy['abrow' .. i] = 'rows'; legacy['absize' .. i] = 'size' end
    if legacyEnabled[i] then legacy[legacyEnabled[i]] = 'enabled' end
    instances['bar' .. i] = {template = 'ActionBar', legacy = legacy,
                            defaults = {rows = i == 4 and 6 or 12},
                            only = i >= 5 and {enabled=true, opacity=true} or nil}
end
local M = AF:NewModule('ActionBars', {
    scope = 'profile', needs = {'Placement', 'Visibility', 'Appearance'}, instances = instances,
    migrate = function(settings)
        -- The legacy separated-bars switch represented both native instances.
        if settings.sepbar ~= nil and settings['bar6.enabled'] == nil then
            settings['bar6.enabled'] = settings.sepbar
            return true
        end
        return false
    end,
})
local S={}
local N=AF.Native
local D=AFCore and AFCore.DIALOG or {}
local call,n,scale,screen=N.Call,N.Number,N.Scale,N.Screen
local dialog,nativeMovable,identity=N.Dialog,N.Movable,N.Identity
local featureLayout,featureWidget=N.Layout,N.LayoutWidget
local function bar(i) return M.db['bar' .. i] end
local function key(id) return AF.Movers:Key(id) end
local function position(id,d) return AF.Movers:Get(id,d) end
local function design(id) return AF:Call('Placement','Design',id) end
local function designRef(id) return AF:Call('Placement','DesignRef',id) end
local BAR_LAYOUT = {{'shortcut','quickbar_dialog'}, {'shortcut_ctrl','quickbar_dialog_ctrl'},
                    {'shortcut_alt','quickbar_dialog_alt'}, {'shortcut_extra','quickbar_dialog_extra'}}
local SEPARATED = {'shortcut_sep','shortcut_sep2'}
local rims, rimGeometry = {}, {}
S.barFit = {}
local function barDialog(i, d)
    return d and BAR_LAYOUT[i] and d.name == BAR_LAYOUT[i][2]
end
function M:Managed(id, d)
    for i, b in ipairs(BAR_LAYOUT) do
        if D[b[1]] == id and barDialog(i, d) then
            return true
        end
    end
    return false
end
-- One geometry calculation for layout and the options' fit indicator. Keep the
-- requested row count in the profile; a smaller viewport can temporarily wrap
-- it into extra columns without shrinking buttons or losing any of the 12 slots.
function M:Metrics(i)
    local b = BAR_LAYOUT[i]; if not b then return end
    local layout=featureLayout(b[2],D[b[1]]);local first=featureWidget(layout,'shortcut1')
    local container=first and layout.paths[first.parent]
    if not container or #container.rect~=4 then return end
    local slots={}
    for k=1,12 do local node=featureWidget(layout,'shortcut'..k);if not node or node.parent~=container.path then return end;slots[k]=node.path end
    local s = n((AFCore.Scale())) or 1
    local sw, sh = screen()
    local requested, size, gapPx = bar(i).rows, bar(i).size, bar(i).spacing or 2
    local pitch, gap = (size + gapPx) * s, gapPx * s
    local padw, padh = i == 1 and 52 * s or 0, i == 1 and 8 * s or 0
    local maxcols = math.max(1, math.min(12, math.floor((sw - padw + gap) / pitch)))
    local maxrows = math.max(1, math.floor((sh - padh + gap) / pitch))
    local per = math.min(maxcols, math.max(math.ceil(12 / maxrows), requested))
    local rows = math.ceil(12 / per)
    local cw, ch = per * pitch - gap, rows * pitch - gap
    return {per = per, requested = requested, size = size * s, pitch = pitch, cw = cw, ch = ch,
            ox = container.rect[1]*s, oy = container.rect[2]*s, container=container.path,slots=slots,
            w = cw + padw, h = math.max(i == 1 and 48 * s or 0, ch + padh)}
end
local function restoreRims(id, state, current)
    if state.active and current and current.instance == state.instance then
        for _, path in ipairs(state.paths) do AFCore.WidgetShown(id, path, false) end
    end
    rims[id] = nil
end

local function holdRims(id, current, pinned, geometry)
    local state = rims[id]
    if not current.instance or not AFCore.WidgetShown then return end
    if not state or state.instance ~= current.instance then
        state = {instance=current.instance, paths={}}
        rims[id] = state
        local layout = featureLayout(current.name, id)
        for index=1,12 do
            local node = featureWidget(layout, 'bg_aion2shortcut' .. index)
            if not node or node.kind ~= 'image' then state.failed = true; return end
            state.paths[index] = node.path
        end
    end
    if state.failed then return end

    -- Bars 1–4 resize their slots in this owner. Separated bars (5 & 6) can be rotated
    -- natively via v5_shortcut_sep_change_type, so sync rim rects from live shortcut1..12.
    if geometry then
        local signature = table.concat({geometry.ox,geometry.oy,geometry.per,geometry.pitch,geometry.size}, ':')
        if state.geometry ~= signature then
            for index, path in ipairs(state.paths) do
                local col, row = (index-1)%geometry.per, math.floor((index-1)/geometry.per)
                if not AFCore.Pin(id,geometry.ox+col*geometry.pitch,geometry.oy+row*geometry.pitch,
                                  0,false,geometry.size,geometry.size,path,'any') then
                    for _, added in ipairs(state.paths) do AFCore.Pin(id,nil,nil,nil,nil,nil,nil,added) end
                    restoreRims(id,state,current)
                    state.failed = true
                    rims[id] = state
                    return
                end
            end
            state.geometry = signature
        end
    else
        local rects, sig = {}, {}
        for index = 1, 12 do
            local sx, sy, sw, sh = AFCore.Rect(id, 'container/shortcut' .. index, 'itemview')
            if not (n(sx) and n(sy) and n(sw) and n(sh) and sw > 0 and sh > 0) then break end
            local rx, ry = sx - current.x, sy - current.y
            rects[index] = {rx, ry, sw, sh}
            sig[index] = string.format('%.1f,%.1f,%.1f,%.1f', rx, ry, sw, sh)
        end
        if #rects == 12 then
            local signature = table.concat(sig, ';')
            if state.geometry ~= signature then
                for index, path in ipairs(state.paths) do
                    local r = rects[index]
                    if not AFCore.Pin(id, r[1], r[2], 0, false, r[3], r[4], path, 'any') then
                        for _, added in ipairs(state.paths) do AFCore.Pin(id,nil,nil,nil,nil,nil,nil,added) end
                        restoreRims(id,state,current)
                        state.failed = true
                        rims[id] = state
                        return
                    end
                end
                state.geometry = signature
            end
            state.pinned = true
        end
    end
    if not state.active then
        for _, path in ipairs(state.paths) do
            if not AFCore.WidgetShown(id,path,true) then
                for _, added in ipairs(state.paths) do AFCore.WidgetShown(id,added,false) end
                if geometry or state.pinned then
                    for _, added in ipairs(state.paths) do AFCore.Pin(id,nil,nil,nil,nil,nil,nil,added) end
                end
                state.failed = true
                return
            end
        end
        state.active = true
    end
    if geometry or state.pinned then
        for _, path in ipairs(state.paths) do pinned[id .. ':' .. path] = {id, path} end
    end
end

local function clearRims()
    for id, state in pairs(rims) do restoreRims(id, state, dialog(id)) end
end

function M:Hold(pinned)
    local s = n((AFCore.Scale())) or 1
    local sw, sh = screen()
    local enabled = AF:Call('Appearance','UseAion2Layout')
    if enabled then rimGeometry = {} end
    for i, b in ipairs(BAR_LAYOUT) do
        local id = D[b[1]]; local d = id and dialog(id)
        local m=barDialog(i,d) and M:Metrics(i)
        if m then
            local pitch, per, cw, ch, ox, oy, w0, h0 = m.pitch, m.per, m.cw, m.ch, m.ox, m.oy, m.w, m.h
            local p = position(id, d)
            local dx,dy=design(id);local ref=designRef(id)
            local x=p and p[1]*sw or (dx or d.x)+(ref and ref[5]=='center' and (ref[3]*s-w0)/2 or 0)
            local y=p and p[2]*sh or (dy or d.y)+(ref and ref[4]*s or d.h)-h0
            x, y = math.max(0, math.min(sw - w0, x)), math.max(0, math.min(sh - h0, y))
            AFCore.Pin(id, x, y, 0, true, w0, h0); pinned[id] = true
            AFCore.Pin(id, ox, oy, 0, false, cw, ch, m.container,'container'); pinned[id .. ':' .. m.container] = {id, m.container}
            for k = 1, 12 do
                local slot = m.slots[k]
                local c, r = (k - 1) % per, math.floor((k - 1) / per)
                AFCore.Pin(id, ox + c * pitch, oy + r * pitch, 0, false, m.size, m.size, slot, 'itemview')
                pinned[id .. ':' .. slot] = {id, slot}
            end
            if enabled then rimGeometry[i] = {id=id, dialog=d, metrics=m} end
            if i == 1 then
                local px = ox + cw + 6 * s
                -- Keep page_up / page / page_down grouped cleanly around vertical center so tall bars
                -- (e.g. rows = 1) don't spread the controls hundreds of pixels apart.
                local pageY = h0 / 2 - 6 * s
                local upY = math.max(3 * s, pageY - 15 * s)
                local downY = math.min(h0 - 18 * s, pageY + 12 * s)
                for _, e in ipairs({{'page_up', px, upY, 'button'}, {'page_down', px, downY, 'button'},
                                    {'page', px, pageY, 'static'}, {'lock', 1 * s, h0 / 2 - 10 * s, 'button'}}) do
                    AFCore.Pin(id, e[2], e[3], 0, false, 0, 0, e[1], e[4]); pinned[id .. ':' .. e[1]] = {id, e[1]}
                end
            end
            -- Refresh the existing box in place, retaining its selection and
            -- queued-widget ordering while dimensions change under an open editor.
            AF:Send('MoverGeometry',id,x,y,w0,h0,0,0,true)
            if S.barFit[i] ~= m.per then
                S.barFit[i] = m.per
                AF:Send('RefreshOptions','Bar' .. i)
            end
        end
    end
end

function M:HoldRims(pinned)
    if not AF:Call('Appearance','UseAion2Layout') then return end
    for index=1,4 do
        local row = rimGeometry[index]
        if row then holdRims(row.id,row.dialog,pinned,row.metrics) end
    end
    for _, name in ipairs(SEPARATED) do
        local id = D[name]
        local current = id and dialog(id)
        if current and current.name == 'quickbar_dialog_sep' then holdRims(id,current,pinned) end
    end
end
M:Listen('AppearanceChanged',function(_,enabled)
    if not enabled then clearRims() end
end,-5)
M:Listen('PinsReleased',clearRims)
function M:OnDisable() clearRims() end
function M:IsEnabled(index) return bar(index).enabled end
function M:BackgroundAlpha(id, fallback)
    local names = {'shortcut', 'shortcut_ctrl', 'shortcut_alt', 'shortcut_extra', 'shortcut_sep', 'shortcut_sep2'}
    for i, name in ipairs(names) do
        if id == D[name] then
            local value = bar(i).opacity
            return value < 0 and fallback or value / 100
        end
    end
    return fallback
end
function M:Arrange(index)
    local names = {'shortcut', 'shortcut_ctrl', 'shortcut_alt', 'shortcut_extra', 'shortcut_sep', 'shortcut_sep2'}
    local id = D[names[index]]
    AF:Send('UnlockEditor', nil, id and {id} or nil)
end
for i, name in ipairs({'shortcut', 'shortcut_ctrl', 'shortcut_alt', 'shortcut_extra', 'shortcut_sep', 'shortcut_sep2'}) do
    local index = i
    AF:Call('Visibility', 'Register', 'bar' .. index, {
        names = {name}, enabled = function() return bar(index).enabled end,
        always = index <= 4, optional = index <= 2, layout = index >= 5 and 'quickbar_dialog_sep' or nil,
    })
end
function M:Diagnostics() return AF.Copy(S) end
