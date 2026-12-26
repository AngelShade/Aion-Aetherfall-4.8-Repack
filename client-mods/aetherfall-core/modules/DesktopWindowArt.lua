-- Manage the passive desktop art installed beneath the stock controls.
local M = AF:NewModule('DesktopWindowArt', {
    scope = 'profile',
    needs = {'Appearance', 'Lifecycle'},
    defaults = {},
})
local owners = AF.Skin.Aion2DesktopWindows
local shown = {}
local enabled = false

local function observe(id, owner)
    local dialog = AF.Native.Dialog(id)
    local state = shown[id]
    if not dialog or dialog.name ~= owner.name then
        shown[id] = nil
        return
    end
    if state and state.instance ~= dialog.instance then
        shown[id], state = nil, nil
    end
    if not dialog.shown or not dialog.instance then return end
    if not state then
        state = {instance = dialog.instance, paths = {}}
        shown[id] = state
    end
    for _, path in ipairs(owner.paths) do
        if not state.paths[path] and AFCore.WidgetShown(id, path, true) then
            state.paths[path] = true
        end
    end
end

local function refresh()
    for id, owner in pairs(owners) do observe(id, owner) end
end

local function setEnabled()
    enabled = AFCore.WidgetShown ~= nil and AF:Call('Appearance', 'UseAion2Layout') == true
    if enabled then
        refresh()
    else
        M:Clear()
    end
end

function M:Clear()
    for id, state in pairs(shown) do
        local dialog = AF.Native.Dialog(id)
        if dialog and dialog.name == owners[id].name and dialog.instance == state.instance then
            for path in pairs(state.paths) do AFCore.WidgetShown(id, path, false) end
        end
    end
    shown = {}
end

function M:OnVisibility()
    if enabled and AF:Call('Lifecycle', 'IsReady') then refresh() end
end

function M:OnDisable()
    enabled = false
    self:Clear()
end

M:Listen('AppearanceChanged', setEnabled)
M:Listen('Settled', M.OnVisibility)
M:On('GAME_UI_DIALOG_VISIBLE_CHANGED', M.OnVisibility)

