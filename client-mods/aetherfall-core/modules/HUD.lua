-- Data texts and passive HUD overlays. Feature state belongs to this module.
local DATA = {'zone', 'coords', 'time', 'xp', 'kinah', 'fps', 'group', 'legion', 'level', 'hp', 'off'}
local knownSources = {}
for _, name in ipairs(DATA) do knownSources[name] = true end
for _, entry in ipairs(AF.DataTexts:Entries()) do
    if not knownSources[entry.name] then DATA[#DATA + 1] = entry.name end
end
local M = AF:NewModule('HUD',{scope='profile',
    needs = {'Lifecycle', 'Opacity', 'TargetDetails', 'Identity', 'Appearance'},
    defaults = {
        dlsep1={'','string',16}, dlsep2={'','string',16}, dlsep3={'','string',16},
        dcsep1={'','string',16}, dcsep2={'','string',16}, dcsep3={'','string',16},
        drsep1={'','string',16}, drsep2={'','string',16}, drsep3={'','string',16},
        dataPosition = {1, 'choice', {'Top', 'Bottom'}}, dataHeight = {18, 'int', 14, 32, 1},
        dataWidth = {0, 'int', 0, 3840, 10}, separator = {'    ', 'string', 16},
        coordDecimals = {0, 'int', 0, 3, 1}, abbreviate = {0, 'toggle'},
        clockMode = {1, 'choice', {'Native', '12 hour', '24 hour'}}, clockSeconds = {0, 'toggle'},
        statusFormat = {'[level]    [hp]    [xp]', 'string', 256},
        mapFormat = {'[coords]', 'string', 256}, mapPosition = {1, 'choice', {'Below', 'Above'}},
        statusWidth = {361, 'int', 160, 1000, 10}, statusHeight = {18, 'int', 14, 32, 1},
        statusX = {8, 'int', 0, 1280, 1}, statusBottom = {25, 'int', 0, 720, 1},
        customAccent = {'#8fe3ec', 'color'},
        databar = {1, 'toggle'}, chatline = {1, 'toggle'}, minimapinfo = {1, 'toggle'},
        timers = {1, 'toggle'}, targettimers = {1, 'toggle'}, warn = {10, 'int', 0, 60, 1},
        font = {1, 'choice', {'Default', 'Option', 'Value', 'Title', 'Large title', 'Window', 'Name', 'Button'}},
        theme = {1, 'choice', {'Aether', 'Gold', 'Ice', 'Ember', 'Jade', 'Custom'}},
        dl1 = {'zone', 'enum', DATA}, dl2 = {'coords', 'enum', DATA}, dl3 = {'time', 'enum', DATA},
        dc1 = {'xp', 'enum', DATA}, dc2 = {'kinah', 'enum', DATA}, dc3 = {'off', 'enum', DATA},
        dr1 = {'fps', 'enum', DATA}, dr2 = {'group', 'enum', DATA}, dr3 = {'legion', 'enum', DATA},
    },
})


local H = {ticks = 0, on = false, labels = {}, text = {}, shown = {}, tips = {}}
local D = AFCore and AFCore.DIALOG or {}
local POOL = 0 -- Native buff times avoid consuming additional plugin windows.
local STATUS_MOVER, DATA_MOVER, MAPINFO_MOVER = 0x828, 0x829, 0x82a
local THEME = {
    {'0.875,0.914,0.941,1', '0.561,0.890,0.925,1', '0.561,0.890,0.925,1'},
    {'0.945,0.863,0.659,1', '0.839,0.722,0.471,1', '0.839,0.722,0.471,1'},
    {'0.800,0.890,1.000,1', '1.000,1.000,1.000,1', '0.600,0.780,1.000,1'},
    {'1.000,0.820,0.640,1', '1.000,0.560,0.300,1', '1.000,0.560,0.300,1'},
    {'0.760,0.950,0.800,1', '0.420,0.880,0.560,1', '0.420,0.880,0.560,1'},
}
local FONTS = {'ui_default', 'v3_option', 'v3_value', 'ui_static_title', 'v3_option_title', 'window', 'name', 'button'}
local call, n, scale, screen = AF.Native.Call, AF.Native.Number, AF.Native.Scale, AF.Native.Screen
local function opt(k) return M.db[k] end
local function w(id) return AF.Native.Widget('H', id) end
local function colours()
    if opt('theme') == 6 then
        local hex = opt('customAccent')
        local r, g, b = hex:match('^#(%x%x)(%x%x)(%x%x)$')
        local accent = string.format('%.3f,%.3f,%.3f,1', tonumber(r,16)/255, tonumber(g,16)/255, tonumber(b,16)/255)
        return {THEME[1][1], accent, accent}
    end
    return THEME[opt('theme')] or THEME[1]
end
-- One formatting context is reused while its four settings are unchanged.
local ctx
local function context()
    local a, b, c, d = opt('coordDecimals'), opt('abbreviate'), opt('clockMode'), opt('clockSeconds')
    if not ctx or ctx.coordDecimals ~= a or ctx.abbreviate ~= b or ctx.clockMode ~= c or ctx.clockSeconds ~= d then
        ctx = {coordDecimals=a, abbreviate=b, clockMode=c, clockSeconds=d}
    end
    return ctx
end
local function source(name) return AF.DataTexts:Text(name, context()) end

function M:Accent() return colours()[3] end
function M:IsOn() return H.on end
function M:HasMinimapInfo() return opt('minimapinfo') == 1 end
function M:Setting(key) return M.db[key] end
-- Picking a custom accent is choosing the Custom theme; changing explicit offsets clears that bar's MoveUI pin.
function M:OnSetting(key)
    if key == 'customAccent' and opt('theme') ~= 6 then AF.DB:Set(M, 'theme', 6) end
    if key == 'statusX' or key == 'statusBottom' then AF.Movers:Forget(STATUS_MOVER) end
    if key == 'dataPosition' then AF.Movers:Forget(DATA_MOVER) end
    if key == 'mapPosition' then AF.Movers:Forget(MAPINFO_MOVER) end
    if H.on then self:Update() end
end
function M:Appearance() return opt('font'), opt('theme') end
function M:Diagnostics() return AF.Copy(H) end

local function show(id, on)
    if H.shown[id] == on and (w(id):IsVisible() == 1) == on then return end
    H.shown[id] = on
    if on then w(id):Show() else w(id):Hide() end
end
local function settext(id, s, colour)
    s = tostring(s or '')
    if H.text[id] ~= s then w(id):SetText(s); H.text[id] = s end
    if colour and H.text[id .. '#'] ~= colour then w(id):SetAttr('textColor', colour); H.text[id .. '#'] = colour end
end
-- Native rectangles are screen pixels; plugin rectangles use pixels / UI scale.
local function place(id, x, y, width, height)
    local wd = w(id); if not wd then return end
    local s = scale(); local key = string.format('%d,%d,%d,%d', x, y, width, height)
    if H.text[id .. '@'] ~= key then wd:SetRect(x / s, y / s, width / s, height / s); H.text[id .. '@'] = key end
end
local function settip(id, tip)
    local wd = w(id)
    if not wd or type(wd.SetTooltip) ~= 'function' then return end
    tip = tostring(tip or '')
    if H.tips[id] ~= tip then pcall(wd.SetTooltip, wd, tip); H.tips[id] = tip end
end
local SLOT_PREFIX = {'dl', 'dc', 'dr'}
local function slotSources(prefix)
    local out = {}
    for i = 1, 3 do
        local name = opt(prefix .. i)
        if name and name ~= 'off' then out[#out + 1] = name end
    end
    return out
end
local function slotTooltip(prefix)
    local tips, seen = {}, {}
    local c = context()
    for _, name in ipairs(slotSources(prefix)) do
        local tip = AF.DataTexts:Tooltip(name, c)
        if tip and tip ~= '' and not seen[tip] then
            seen[tip] = true
            tips[#tips + 1] = tip
        end
    end
    return table.concat(tips, '\n')
end
function M:Click(slot)
    g_AddonName = 'RelicCalc'
    if not H.on then return end
    if slot == 'map' then
        if AFCore and AFCore.ToggleDialog then AFCore.ToggleDialog(229) end
        return
    end
    local prefix = SLOT_PREFIX[tonumber(slot)]
    if not prefix then return end
    local c = context()
    local names = slotSources(prefix)
    -- If Shift is held and there are multiple sources in this column, try the second source first
    -- (e.g., Shift-click Centre column for Kinah -> Market or secondary source).
    local shift
    if AFCore and AFCore.Cursor then _, _, _, shift = AFCore.Cursor() end
    if shift and #names > 1 then
        for i = 2, #names do if AF.DataTexts:Click(names[i], c) then return end end
    end
    for i = 1, #names do
        if AF.DataTexts:Click(names[i], c) then return end
    end
end

function M:Active()
    if not (AFCore and AFCore.Loaded()) then return false end
    local s = AF.DB:ReadLayoutState()
    return type(s) == 'string' and s:find('"Applied"%s*:%s*"layout"') ~= nil
end

local function compose(prefix)
    local out, separator, trailing = {}, nil, nil
    for i = 1, 3 do
        local ok, s = pcall(source, opt(prefix .. i))
        -- Stock time strings include line breaks; data texts occupy one row.
        if ok and s then
            s = tostring(s):gsub('[\r\n\t]+', ' '):gsub('^%s+', ''):gsub('%s+$', '')
            if s ~= '' then
                if separator then out[#out + 1] = separator end
                out[#out + 1] = s
                local custom = opt(prefix .. 'sep' .. i)
                separator = custom ~= '' and custom or opt('separator')
                trailing = custom ~= '' and custom or nil
            end
        end
    end
    if trailing then out[#out + 1] = trailing end
    return table.concat(out)
end

local function dataRect()
    local sw, sh = screen(); local s = scale()
    local height = opt('dataHeight')
    local width = opt('dataWidth') == 0 and sw / s or math.min(sw / s, math.max(120, opt('dataWidth')))
    local bw, bh = width * s, height * s
    local saved = AF.Movers:Get(DATA_MOVER)
    local x = saved and saved[1] * sw or (sw - bw) / 2
    local y = saved and saved[2] * sh or (opt('dataPosition') == 2 and sh - bh or 0)
    return math.max(0, math.min(sw - bw, x)), math.max(0, math.min(sh - bh, y)), bw, bh, width, height, s
end

local function statusRect(text)
    local sw, sh = screen(); local s = scale()
    text = tostring(text or H.text.ChatText or AF.Tags:Format(opt('statusFormat'), context()))
    local minWidth = math.min(1000, math.max(160, #text * 7 + 28))
    local width = math.min(sw / s, math.max(opt('statusWidth'), minWidth))
    local height = opt('statusHeight')
    local bw, bh = width * s, height * s
    local saved = AF.Movers:Get(STATUS_MOVER)
    local x = saved and saved[1] * sw or opt('statusX') * s
    local y = saved and saved[2] * sh or sh - opt('statusBottom') * s
    return math.max(0, math.min(sw - bw, x)), math.max(0, math.min(sh - bh, y)), bw, bh, width, height, s
end

local function mapInfoRect()
    local radar = D.radar or 0x0e
    local rx, ry, wd, ht, visible = AFCore.Rect(radar, 'af_minimap_border', 'any')
    if not (n(rx) and visible and wd > 0 and ht >= 0) and AF:Call('Appearance', 'UseAion2Layout') then
        rx, ry, wd, ht, visible = AFCore.Rect(radar, 'af_minimap_aion2_border', 'any')
    end
    if not (n(rx) and visible and wd > 0 and ht >= 0) then return end
    local sw, sh = screen(); local s = scale(); local bh = 16 * s
    local saved = AF.Movers:Get(MAPINFO_MOVER)
    local x = saved and saved[1] * sw or rx
    local y = saved and saved[2] * sh or (opt('mapPosition') == 2 and ry - 17 * s or ry + ht + s)
    return math.max(0, math.min(sw - wd, x)), math.max(0, math.min(sh - bh, y)), wd, bh, s
end

local function databar()
    if opt('databar') ~= 1 then show('Top', false) return end
    local x, y, bw, bh, width, height, s = dataRect()
    place('Top', x, y, bw, bh)
    local column = width / 3
    place('TopLeft', 8 * s, 0, (column - 16) * s, height * s)
    place('TopCenter', (column + 8) * s, 0, (column - 16) * s, height * s)
    place('TopRight', (2 * column + 8) * s, 0, (column - 16) * s, height * s)
    place('TopSlot1', 0, 0, column * s, height * s)
    place('TopSlot2', column * s, 0, column * s, height * s)
    place('TopSlot3', 2 * column * s, 0, column * s, height * s)
    local c = colours()
    settext('TopLeft', compose('dl'), c[1]); settext('TopCenter', compose('dc'), c[2]); settext('TopRight', compose('dr'), c[1])
    settip('TopSlot1', slotTooltip('dl')); settip('TopSlot2', slotTooltip('dc')); settip('TopSlot3', slotTooltip('dr'))
    show('Top', true)
end

local function chatpanel()
    if opt('chatline') ~= 1 then show('Chat', false) return end
    local text = AF.Tags:Format(opt('statusFormat'), context())
    local x, y, bw, bh, width, height, s = statusRect(text)
    place('Chat', x, y, bw, bh)
    place('ChatText', 6 * s, 0, math.max(40, width - 12) * s, height * s)
    settext('ChatText', text, colours()[1])
    show('Chat', true)
end

local function minimapinfo()
    local x, y, wd, bh, s = mapInfoRect()
    if opt('minimapinfo') ~= 1 or not x then show('Map', false) return end
    place('Map', x, y, wd, bh)
    place('MapText', 0, 0, wd, bh)
    place('MapBtn', 0, 0, wd, bh)
    settext('MapText', AF.Tags:Format(opt('mapFormat'), context()), colours()[3])
    settip('MapBtn', (AFTranslate and AFTranslate('Click to toggle World Map')) or 'Click to toggle World Map')
    show('Map', true)
    w('Map'):SetPosForced(x / s, y / s)
end

local function hideall()
    if AFCore.ClearBackdrops then AFCore.ClearBackdrops() end
    show('Top', false); show('Chat', false); show('Map', false)
    AF:Call('TargetDetails', 'Hide')
    AF:Call('Identity', 'Off')
    for i = 1, POOL do show('T' .. i, false) end
end

function M:Apply()
    local font = FONTS[opt('font')] or 'ui_default'
    AF.Skin.SetAccent(colours()[3])
    for _, id in ipairs({'TopLeft', 'TopCenter', 'TopRight', 'ChatText', 'MapText'}) do
        pcall(function() w(id):SetFont(font) end)
        H.text[id .. '#'] = nil
    end
    AF:Call('Opacity', 'Apply')
    if H.on then self:Update() end
end

function M:Update()
    if not H.on then return end
    if not AF:Call('Lifecycle', 'IsReady') or not AF:Call('Lifecycle', 'IsSettled') then return end
    AF.DataTexts:BeginCycle(context())
    local ok, why = pcall(function()
        databar(); chatpanel(); minimapinfo()
        -- The original aura pool is zero: native icons already show their timers.
        AF:Call('TargetDetails', 'Update')
    end)
    AF.DataTexts:EndCycle()
    if not ok then H.error = why end
    AF:Call('Identity', 'Update')
end
function M:Invalidate()
    H.shown = {}; H.text = {}; H.tips = {}
    AF:Call('TargetDetails', 'Invalidate')
end

local function syncActive(self,force)
    local name = call('UnitName', 'player')
    local connected = type(name) == 'string' and name ~= ''
    if force or H.ticks % 100 == 1 or H.character ~= name or (H.on and not connected) then
        H.character = name
        local on = connected and self:Active()
        if on ~= H.on then
            H.on = on
            AF:Send('HudChanged', on)
            if on then self:Apply() else hideall() end
        end
    end
end

function M:OnEvent(event, ...)
    g_AddonName = 'RelicCalc'
    if event == 'ADDON_TIMER' then
        H.ticks = H.ticks + 1
        syncActive(self, false)
        if H.on and H.ticks % 5 == 0 then self:Update() end
    elseif event == 'PLAYER_ENTERING_WORLD' then
        H.ticks = 0; self:Invalidate()
        AF:Call('TargetDetails', 'Hide')
        syncActive(self, true)
    elseif event == 'USER_CHANGED_TARGET' and H.on then
        AF:Call('TargetDetails', 'Update')
    end
end

function M:OnLoad()
    g_AddonName = 'RelicCalc'
    for _, id in ipairs({'Top', 'Chat', 'Map'}) do w(id):Hide(); H.shown[id] = false end
    AF:Call('TargetDetails', 'OnLoad')
    for i = 1, POOL do w('T' .. i):Hide(); H.shown['T' .. i] = false end
    for _, event in ipairs({'ADDON_TIMER', 'PLAYER_ENTERING_WORLD', 'USER_CHANGED_TARGET'}) do w('Top'):RegisterEvent(event) end
    -- Wardrobe owns the shared .05 second timer. Never reset it.
end
for _, event in ipairs({'ADDON_TIMER', 'PLAYER_ENTERING_WORLD', 'USER_CHANGED_TARGET'}) do M:On(event, M.OnEvent, 10) end
M:Listen('InvalidateHUD',M.Invalidate)
M:Listen('Settled',function() if H.on then M:Update() end end)
M:Listen('RefreshMovers',function() if H.on then M:Update() end end)

function M:Candidates(emit)
    if not H.on then return end
    if opt('chatline') == 1 then
        local x, y, wd, ht = statusRect()
        emit({id=STATUS_MOVER, x=x, y=y, w=wd, h=ht, exact=true, label='Status line'}, true)
    end
    if opt('databar') == 1 then
        local x, y, wd, ht = dataRect()
        emit({id=DATA_MOVER, x=x, y=y, w=wd, h=ht, exact=true, label='Data bar'}, true)
    end
    if opt('minimapinfo') == 1 then
        local x, y, wd, ht = mapInfoRect()
        if x then emit({id=MAPINFO_MOVER, x=x, y=y, w=wd, h=ht, exact=true, label='Minimap info'}, true) end
    end
end
function M:Move(mv, x, y, sw, sh)
    AF.Movers:Remember(mv.id, nil, x, y, sw, sh)
    self:Update()
end
function M:Reset(mv)
    local x, y, wd, ht
    if mv.id == STATUS_MOVER then x, y, wd, ht = statusRect()
    elseif mv.id == DATA_MOVER then x, y, wd, ht = dataRect()
    elseif mv.id == MAPINFO_MOVER then x, y, wd, ht = mapInfoRect()
    end
    if x then AF:Send('MoverGeometry', mv.id, x, y, wd, ht, nil, nil, false, true) end
    self:Update()
end
function M:Settings(mv)
    if mv.id == STATUS_MOVER then return 'Chat Status' end
    if mv.id == DATA_MOVER then return 'Data Texts Panel' end
    if mv.id == MAPINFO_MOVER then return 'Minimap Information' end
    return 'Data Texts'
end
AF.Movers:Register('hud-bars',{owner='HUD',order=58,first=STATUS_MOVER,last=MAPINFO_MOVER,candidates='Candidates',move='Move',reset='Reset',category='HUD',settings='Settings'})
