-- Resource labels belong to native target frames; only passive DP uses a plugin.
local M = AF:NewModule('TargetDetails', {scope='profile', needs={'UnitFrames'}, defaults={
    healthFormat={'[current]/[max]','string',128}, manaFormat={'[current]/[max]','string',128},
    dpFormat={'[current]/[max]','string',128}, assistFormat={'[current]/[max]','string',128},
    targetAbbreviate={0,'toggle'},
}})
local S = {text = {}, shown = {}}
local replacing = {}
local D = AFCore and AFCore.DIALOG or {}
local n, scale = AF.Native.Number, AF.Native.Scale
local function w(id) return AF.Native.Widget('H', id) end
local function show(id, on)
    if S.shown[id] == on and (w(id):IsVisible() == 1) == on then return end
    S.shown[id] = on
    if on then w(id):Show() else w(id):Hide() end
end
local function settext(id, s)
    s = tostring(s or '')
    if S.text[id] ~= s then w(id):SetText(s); S.text[id] = s end
end
-- Only tags that are pure functions of current/maximum/abbreviate (this context has
-- no name or level) may be memoized. Any other or unknown tag reads live state and is
-- formatted every update. Classified once per format string.
local PURE = {current = true, max = true, percent = true}
local pure, formatted = {}, {}
local function isPure(format)
    local known = pure[format]
    if known == nil then
        known = type(format) == 'string'
        if known then
            for name in format:sub(1, 512):gmatch('%[([%w:_-]+)%]') do
                if not PURE[name] then known = false break end
            end
        end
        pure[format] = known
    end
    return known
end
local resourceValue
function M:IsPureFormat(format) return isPure(format) end
function M:ResourceText(...) return resourceValue(...) end
function resourceValue(cur, maximum, format)
    cur, maximum = n(cur), n(maximum)
    if not (cur and maximum and maximum > 0) then return '' end
    format = format or M.db.healthFormat
    local abbreviate = M.db.targetAbbreviate
    local memo = isPure(format)
    local hit = memo and formatted[format]
    if hit and hit.cur == cur and hit.max == maximum and hit.abbreviate == abbreviate then return hit.text end
    local text = AF.Tags:Format(format, {current=cur, maximum=maximum, abbreviate=abbreviate}) or ''
    if memo then formatted[format] = {cur=cur, max=maximum, abbreviate=abbreviate, text=text} end
    return text
end
local TARGET_PANELS = {'container1', 'container2', 'container3', 'container4', 'container7'}
local function dpWidget() return w('TargetDPFill') end
local function dpHost() return w('Target') or w('Frames') end
local function sharedHost() return w('Target') == nil and w('Frames') ~= nil end
function M:IsShowingDP() return S.shown.TargetDPFill == true end
function M:Available(unit)
    local group = unit or 'target'
    return dpWidget() ~= nil and dpHost() ~= nil and AFCore.SetText ~= nil and not replacing[group] and not AF:Call('UnitFrames', 'IsEnabled', group)
end
function M:Update()
    local fill = dpWidget()
    local host = dpHost()
    if not fill or not host or not AFCore.SetText then return end
    local assistName, _, _, _, _, assistShown = AFCore.Dialog(D.target_assist)
    local assistId, _, _, assistHP, assistMax = AFCore.Unit('targettarget')
    local assistActive = assistShown and assistName == 'target_assist_dialog' and assistId and assistId > 0
    if not replacing.targettarget then
        AFCore.SetText(D.target_assist, 'container/af_resource_hp', assistActive and resourceValue(assistHP, assistMax, M.db.assistFormat) or '')
    end
    if replacing.target then
        if w('Target') then show('Target', false) end
        show('TargetDPFill', false)
        return
    end
    if w('TargetHP') then settext('TargetHP', '') end
    if w('TargetMP') then settext('TargetMP', '') end
    if w('TargetDP') then settext('TargetDP', '') end
    if S.targetWidget ~= fill then
        fill:SetUIImage(0, 'Textures/UI/AetherfallMovers/target_dp.dds')
        S.targetWidget = fill
    end
    local name, x, y, width, height, shown = AFCore.Dialog(D.target)
    local id, unit, level, hp, hpmax, mp, mpmax = AFCore.Unit('target')
    local active = shown and id and id > 0 and name == 'target_dialog'
    if not active then
        if w('Target') then show('Target', false) end
        show('TargetDPFill', false)
        return
    end
    local s = scale()
    if sharedHost() then
        local sw, sh = AF.Native.Screen()
        host:SetRect(0, 0, sw / s, sh / s)
        host:Show()
    else
        host:SetRect(x / s, y / s, width / s, height / s)
        show('Target', true)
        host:SetPosForced(x / s, y / s)
    end
    local dp, dpmax
    if AFCore.PlayerId and id == AFCore.PlayerId() then dp, dpmax = AFCore.Gauge(D.basic_status, 'dp_gauge_text') end
    dp, dpmax = n(dp), n(dpmax)
    local available = dp and dpmax and dpmax > 0
    local hpText, mpText = resourceValue(hp, hpmax), resourceValue(mp, mpmax, M.db.manaFormat)
    for _, panel in ipairs(TARGET_PANELS) do
        AFCore.SetText(D.target, panel .. '/af_resource_hp', hpText)
    end
    AFCore.SetText(D.target, 'container7/af_resource_mp', mpText)
    AFCore.SetText(D.target, 'container7/af_resource_dp', available and resourceValue(dp, dpmax, M.db.dpFormat) or '')
    if available and dp > 0 then
        local fx = sharedHost() and (x / s + 6) or 6
        local fy = sharedHost() and (y / s + 55) or 55
        fill:SetRect(fx, fy, 239 * math.max(0, math.min(1, dp / dpmax)), 13)
        show('TargetDPFill', true)
    else show('TargetDPFill', false) end
end

function M:Hide()
    if w('Target') then show('Target', false) end
    if dpWidget() then show('TargetDPFill', false) end
end
M:Listen('UnitFramesChanged', function(self, unit, on)
    replacing[unit] = on or nil
    if unit == 'target' and on then self:Hide() end
end)
function M:Invalidate() S.shown = {}; S.text = {} end
function M:OnLoad()
    if w('Target') then w('Target'):Hide(); S.shown.Target = false end
    local fill = dpWidget()
    if fill then
        fill:Hide(); S.shown.TargetDPFill = false
        fill:SetUIImage(0, 'Textures/UI/AetherfallMovers/target_dp.dds')
    end
end
function M:Diagnostics()
    return {text = AF.Copy(S.text), shown = AF.Copy(S.shown)}
end
