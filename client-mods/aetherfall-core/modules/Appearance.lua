-- The profile toggle selects artwork for owners that support the Aion 2 skin.
local M = AF:NewModule('Appearance', {
    scope = 'profile',
    defaults = {aion2Options = {0, 'toggle', omitDefault=true}},
    tags = {aion2Options = 'share-skip'},
})
local enabled
local nativeLayout = false
local launcherThemes = {aether=0, ember=1, gold=2, ice=3, jade=4}

local function nativeStyle(on)
    if not on then
        if AFCore.Aion2Atlas then AFCore.Aion2Atlas(-1) end
        nativeLayout = false
        return
    end
    if not AFCore.Aion2Atlas then
        nativeLayout = false
        return
    end
    local layout = AF.DB:ReadLayoutState()
    if type(layout) == 'string' and layout:find('"Applied"%s*:%s*"layout"') then
        local theme = layout:match('"AppliedTheme"%s*:%s*"(%a+)"')
        local applied = AFCore.Aion2Atlas(launcherThemes[theme] or 0)
        nativeLayout = (applied == true)
    else
        AFCore.Aion2Atlas(-1)
        nativeLayout = false
    end
end

function M:UseAion2()
    return self.db.aion2Options == 1
end
function M:UseAion2Layout()
    return nativeLayout
end

function M:Publish()
    local current = self:UseAion2()
    local prevLayout = nativeLayout
    if current ~= enabled then
        local changed = enabled ~= nil or current
        enabled = current
        nativeStyle(current)
        if not changed and prevLayout == nativeLayout then return end
        local active = nativeLayout
        AF.Skin.UseOptionsStyle(active and 'Aion2' or nil)
        if WardrobeTheme_Sync then WardrobeTheme_Sync(active) end
        AF:Send('AppearanceChanged', active)
    end
end

function M:SetAion2(value)
    if value == self.db.aion2Options then return true end
    -- Refresh only appearance owners when changing the artwork.
    if not AF.DB:Set(self, 'aion2Options', value, true) then return false end
    self:Publish()
    return true
end

M.OnEnable = M.Publish
M.OnSetting = M.Publish
function M:OnDisable()
    if nativeLayout then AFCore.Aion2Atlas(-2) end
    enabled, nativeLayout = nil, false
    AF.Skin.UseOptionsStyle(nil)
    if WardrobeTheme_Sync then WardrobeTheme_Sync(false) end
end
M:Listen('ApplySettings', M.Publish)
