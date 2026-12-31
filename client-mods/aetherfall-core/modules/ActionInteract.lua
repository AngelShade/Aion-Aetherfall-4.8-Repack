-- Aion 2 forward auto-target, nearby [F] interact prompt, and BDO-style NPC dialogue hotkeys.
-- Native C++ (action_interact.h / quest_dialog.h) owns targeting, F-interact dispatch, and
-- dlg_dialog key interception + [1]..[9]/[F] button badges. This module owns the /afui Controls
-- settings bridge and the standalone interactive [F] interact HUD prompt (AFHInteract,
-- layout/action_interact.py), with graceful fallback on older retained XML.
local M = AF:NewModule('ActionInteract', {scope='profile', needs={'Lifecycle'}, defaults={}})
local N, K = AF.Native, AF.Skin
local L = AFCore and AFCore.Translate or function(text) return text end
local PREFIX = 'Textures/UI/AetherfallInteract/'
local INTERACT_MOVER = 0x82b
local DEFAULT_WIDTH, HEIGHT, CAP_W, KEY_SIZE = 228, 38, 24, 24
local PARTS = {'PanelL', 'PanelM', 'PanelR', 'KeyBG', 'Sep', 'Key', 'Verb', 'Name'}
local S = {widgets={}, bound=false, shown=false, unlocked=false, forceMover=false, err=nil, lastKey=nil, width=DEFAULT_WIDTH}

local function bind()
    if S.bound then return true end
    local host = _G.AFHInteract
    local standalone = host ~= nil
    if not standalone and not N.Widget('H', 'Frames') then return false end
    for _, part in ipairs(PARTS) do
        local widget = _G['AFHFInteract' .. part]
        if not widget then return false end
        S.widgets[part] = widget
    end
    S.dialog = host
    S.standalone = standalone
    S.widgets.Btn = _G.AFHFInteractBtn
    local w = S.widgets
    K.Image(w.PanelL, 0, PREFIX .. 'panel-l.dds')
    K.Image(w.PanelM, 0, PREFIX .. 'panel-m.dds')
    K.Image(w.PanelR, 0, PREFIX .. 'panel-r.dds')
    K.Image(w.KeyBG, 0, PREFIX .. 'keycap.dds')
    K.Image(w.Sep, 0, PREFIX .. 'sep.dds')
    if w.Btn then for _, st in ipairs({0, 1, 2, 256, 1024}) do K.Image(w.Btn, st, PREFIX .. 'hit.dds') end end
    K.Text(w.Key, '#f4e8c8')
    K.Text(w.Verb, 'Gold')
    K.Text(w.Name, 'Ice')
    for _, widget in pairs(w) do K.Hide(widget) end
    if S.dialog then K.Hide(S.dialog) end
    S.shown = false
    S.bound = true
    return true
end

local function readNative()
    if AFCore and AFCore.ActionInteract then
        local autoTarget, nearbyInteract, dialogKeys = AFCore.ActionInteract()
        return autoTarget and true or false, nearbyInteract and true or false, dialogKeys and true or false
    end
    return false, false, false
end

function M:Option(key)
    local autoTarget, nearbyInteract, dialogKeys = readNative()
    if key == 'autotarget' then return autoTarget and 1 or 0 end
    if key == 'interact' then return nearbyInteract and 1 or 0 end
    if key == 'dialogkeys' then return dialogKeys and 1 or 0 end
    return 0
end

function M:SetOption(key, value)
    if not AFCore or not AFCore.SetActionInteract or not AFCore.SetActionInteract(key, value == 1 or value == true) then
        S.err = 'Action targeting and dialogue hotkey controls require Aetherfall Core 1.3.46 or newer.'
        return {note = S.err}
    end
    S.err = nil
    S.lastKey = nil
    M:Refresh()
    return true
end

function M:Status() return S.err end
function M:IsShown() return S.shown end

function M:Click()
    g_AddonName = 'RelicCalc'
    if S.unlocked then return end
    if AFCore and AFCore.TriggerInteract then AFCore.TriggerInteract() end
end

local function origin(width)
    local sw, sh = N.Screen(); local s = N.Scale(); local W, H = sw / s, sh / s
    local saved = AF.Movers:Get(INTERACT_MOVER)
    if saved then
        local cx = saved[1] * W + (DEFAULT_WIDTH - width) * 0.5
        return math.max(0, math.min(W - width, cx)), math.max(0, math.min(H - HEIGHT, saved[2] * H))
    end
    local x = math.floor((W - width) * 0.5 + 0.5)
    local y = math.floor(H * 0.68 + 0.5)
    return math.max(0, math.min(W - width, x)), math.max(0, math.min(H - HEIGHT, y))
end

local function moverRect()
    local s = N.Scale()
    local sw, sh = N.Screen(); local W, H = sw / s, sh / s
    local saved = AF.Movers:Get(INTERACT_MOVER)
    local x = saved and math.max(0, math.min(W - DEFAULT_WIDTH, saved[1] * W)) or math.floor((W - DEFAULT_WIDTH) * 0.5 + 0.5)
    local y = saved and math.max(0, math.min(H - HEIGHT, saved[2] * H)) or math.floor(H * 0.68 + 0.5)
    return x * s, y * s, DEFAULT_WIDTH * s, HEIGHT * s
end

local function hide()
    if not S.shown then return end
    for _, widget in pairs(S.widgets) do K.Hide(widget) end
    if S.dialog then K.Hide(S.dialog) end
    S.shown = false
    S.lastKey = nil
end

local function estimateWidth(txt)
    local px = 0
    for i = 1, #txt do
        local c = txt:sub(i, i)
        if c == ' ' or c == 'i' or c == 'l' or c == 'I' or c == '.' or c == "'" then
            px = px + 3.8
        elseif c == 't' or c == 'f' or c == 'r' or c == 'j' then
            px = px + 4.8
        elseif c == 'm' or c == 'w' or c == 'M' or c == 'W' then
            px = px + 9.2
        elseif c >= 'A' and c <= 'Z' then
            px = px + 7.4
        else
            px = px + 6.4
        end
    end
    return px
end

local function measure(widget, txt, minW, maxW, pad)
    local tw = K.TextWidth(widget, txt)
    local px = (tw and tw > 0) and (tw + (pad or 2)) or (estimateWidth(txt) + (pad or 4))
    return math.max(minW, math.min(maxW, math.ceil(px)))
end

function M:Refresh()
    if not S.bound then bind() end
    if not AFCore or not AFCore.InteractPrompt then hide(); return end
    local _, nearbyOn = readNative()
    local active, verb, name, keyLabel = false, '', '', 'F'
    if nearbyOn then
        local a, v, n, _, _, _, kl = AFCore.InteractPrompt()
        if a then
            active, verb, name = true, v, n
            if kl and kl ~= '' then keyLabel = tostring(kl) end
        elseif type(v) == 'string' and v ~= '' then
            keyLabel = v
        end
    else
        local a, v, _, _, _, _, kl = AFCore.InteractPrompt()
        if a and kl and kl ~= '' then keyLabel = tostring(kl)
        elseif not a and type(v) == 'string' and v ~= '' then keyLabel = v end
    end
    local preview = not active and (nearbyOn or S.forceMover) and S.unlocked
    if not active and not preview then hide(); return end
    if not S.bound then return end
    if not AF:Call('Lifecycle', 'IsReady') or N.PlayerIdentity() ~= AF:Call('Lifecycle', 'Identity') then hide(); return end

    if preview then
        verb, name = L('Talk'), L('Interact prompt preview')
    else
        verb = L(tostring(verb or 'Interact'))
        name = tostring(name or '')
    end

    local w = S.widgets
    local hasName = name ~= ''
    local keyW = (#keyLabel <= 1) and KEY_SIZE or measure(w.Key, keyLabel, KEY_SIZE, 54, 10)
    local textX = 10 + keyW + 7
    local verbW = measure(w.Verb, verb, 22, 96, 2)
    local nameW = hasName and measure(w.Name, name, 36, 240, 4) or 0
    local sepSpan = hasName and 14 or 0
    local width = math.max(114, math.min(410, textX + 1 + verbW + sepSpan + nameW + 16))
    local ox, oy = origin(width)
    local s = N.Scale()
    local key = string.format('%.0f,%.0f,%.0f,%.3f|%s|%s|%s|%s', ox, oy, width, s, keyLabel, verb, name, S.unlocked and '1' or '0')
    if S.shown and S.lastKey == key then return end
    S.lastKey = key
    S.width = width

    local x, y = S.standalone and 0 or ox, S.standalone and 0 or oy
    if S.standalone then
        -- AddonDialog:SetRect (Game.dll 0x6355d0 -> 0x4b01d0 -> 0x4b00c0 -> 0x4aee50) remaps
        -- coordinates from a 1280x960 reference screen, shifting dialogs right on widescreen
        -- displays (e.g. +331 px at 1920x1080, UI scale 1.125). SetSize (0x635450) and
        -- SetPosForced (0x635540) write UIDialog::vtbl+0x1a8 directly in scaled UI units.
        local ix, iy = math.floor(ox + 0.5), math.floor(oy + 0.5)
        local iw, ih = math.floor(width + 0.5), math.floor(HEIGHT + 0.5)
        if type(S.dialog.SetSize) == 'function' and type(S.dialog.SetPosForced) == 'function' then
            S.dialog:SetSize(iw, ih)
            S.dialog:SetPosForced(ix, iy)
            K.Remember(S.dialog, ix, iy, iw, ih)
        else
            K.Place(S.dialog, ox, oy, width, HEIGHT)
            if type(S.dialog.SetPosForced) == 'function' then S.dialog:SetPosForced(ix, iy) end
        end
        K.Show(S.dialog)
    else
        local canvas = N.Widget('H', 'Frames')
        if canvas then
            local sw, sh = N.Screen()
            K.Place(canvas, 0, 0, sw / s, sh / s); K.Show(canvas)
        end
    end

    local midW = math.max(1, width - CAP_W * 2)
    K.Place(w.PanelL, x, y, CAP_W, HEIGHT)
    K.Place(w.PanelM, x + CAP_W, y, midW, HEIGHT)
    K.Place(w.PanelR, x + width - CAP_W, y, CAP_W, HEIGHT)
    K.Place(w.KeyBG, x + 10, y + 7, keyW, KEY_SIZE)
    K.Place(w.Key, x + 10, y + 10, keyW, 18)
    K.SetText(w.Key, keyLabel)
    K.Place(w.Verb, x + textX, y + 10, verbW, 18)
    K.SetText(w.Verb, verb)
    K.Show(w.PanelL); K.Show(w.PanelM); K.Show(w.PanelR)
    K.Show(w.KeyBG); K.Show(w.Key); K.Show(w.Verb)
    if hasName then
        K.Place(w.Sep, x + textX + verbW + 5, y + 10, 4, 18)
        K.Place(w.Name, x + textX + verbW + 14, y + 10, math.max(24, width - (textX + 14) - verbW - 14), 18)
        K.SetText(w.Name, name)
        K.Show(w.Sep); K.Show(w.Name)
    else
        K.Hide(w.Sep); K.Hide(w.Name)
    end
    if w.Btn then
        if active and not S.unlocked then
            K.Place(w.Btn, x, y, width, HEIGHT)
            if type(w.Btn.SetTooltip) == 'function' then
                local tip = hasName and (verb .. ' ' .. name .. ' [' .. keyLabel .. ']') or (verb .. ' [' .. keyLabel .. ']')
                if S.btnTip ~= tip then S.btnTip = tip; pcall(w.Btn.SetTooltip, w.Btn, tip) end
            end
            K.Show(w.Btn)
        else
            K.Hide(w.Btn)
        end
    end
    S.shown = true
end

function M:Candidates(emit)
    local _, nearbyOn = readNative()
    if nearbyOn or S.forceMover then
        local x, y, w, h = moverRect()
        emit({id=INTERACT_MOVER, x=x, y=y, w=w, h=h, exact=true, label='Interact prompt'}, true)
    end
end
function M:Move(mv, x, y, sw, sh) AF.Movers:Remember(mv.id, nil, x, y, sw, sh); S.lastKey = nil; M:Refresh() end
function M:Reset(mv) local x, y, w, h = moverRect(); AF:Send('MoverGeometry', mv.id, x, y, w, h, nil, nil, false, true); S.lastKey = nil; M:Refresh() end
function M:OnAction(action)
    if action == 'unlock' then S.forceMover = true; AF:Send('UnlockEditor', nil, {INTERACT_MOVER}); return {stop=true} end
end
M:Listen('EditorStateChanged', function(_, unlocked)
    S.unlocked = unlocked and true or false
    if not S.unlocked then S.forceMover = false end
    S.lastKey = nil
    M:Refresh()
end)
M:Listen('RefreshMovers', function()
    if S.shown or S.unlocked or S.forceMover then S.lastKey = nil; M:Refresh() end
end)
M:Listen('BindCommands', function() bind() end)
M:Listen('AppearanceChanged', function()
    if S.shown then S.lastKey = nil; M:Refresh() end
end)

function M:OnEnable()
    if S.timer then AF.Events:Cancel(S.timer) end
    S.timer = M:Every(2, function() M:Refresh() end)
end
function M:OnDisable()
    if S.timer then AF.Events:Cancel(S.timer); S.timer = nil end
    hide()
end
AF.Movers:Register('action-interact', {owner='ActionInteract', order=61, first=INTERACT_MOVER, last=INTERACT_MOVER, candidates='Candidates', move='Move', reset='Reset', category='HUD', tab='General Controls'})
