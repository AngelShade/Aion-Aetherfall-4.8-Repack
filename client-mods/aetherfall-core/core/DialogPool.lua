-- On-demand lazy dialog pool with slot-budget LRU eviction (Core 1.3.110+).
-- Keeps rarely-opened plugin panels out of RelicCalc's startup slot count while
-- guaranteeing closed non-Browser lazy panels are evicted when free slots <= 2.
local P = {}
AF.DialogPool = P
local registry, state, lru, cooldowns = {}, {}, {}, {}
local serial, evictions = 0, 0
local EVICT_THRESHOLD = 2
local DESTROY_COOLDOWN = 2
local DEFAULT_TOTAL = 20

local function dialogByName(name)
    if type(name) ~= 'string' then return nil end
    return _G[name]
end

local function isVisible(name)
    local d = dialogByName(name)
    if not d or type(d.IsVisible) ~= 'function' then return false end
    local ok, v = pcall(d.IsVisible, d)
    return ok and (v == 1 or v == true)
end

local function touch(name)
    serial = serial + 1
    local entry = state[name]
    if not entry then
        entry = {mounted = dialogByName(name) ~= nil, loaded = false, initTries = 0, open = false, touched = serial, closedAt = serial}
        state[name] = entry
    else
        entry.touched = serial
    end
    for i = #lru, 1, -1 do
        if lru[i] == name then table.remove(lru, i) end
    end
    lru[#lru + 1] = name
    return entry
end

function P:Reset()
    registry, state, lru, cooldowns, serial, evictions = {}, {}, {}, {}, 0, 0
end
function P:Tick()
    for name, ticks in pairs(cooldowns) do
        if ticks <= 1 then cooldowns[name] = nil else cooldowns[name] = ticks - 1 end
    end
end
function P:CoolingDown(name) return (cooldowns[name] or 0) > 0 end

function P:Register(name, source, opts)
    assert(type(name) == 'string' and name ~= '', 'dialog name required')
    opts = opts or {}
    registry[name] = {
        name = name,
        source = source,
        isBrowser = opts.isBrowser and true or false,
        alwaysMounted = opts.alwaysMounted and true or false,
        onReset = opts.onReset,
        onOpen = opts.onOpen,
    }
    state[name] = state[name] or {
        mounted = dialogByName(name) ~= nil,
        loaded = dialogByName(name) ~= nil,
        initTries = 0,
        open = false,
        touched = 0,
        closedAt = 0,
    }
end

function P:IsRegistered(name) return registry[name] ~= nil end

function P:IsMounted(name)
    local mounted = dialogByName(name) ~= nil
    if state[name] then state[name].mounted = mounted end
    return mounted
end

function P:SlotStats()
    if AFCore and AFCore.PluginSlotStats then
        local ok, used, total, free, destroyed = pcall(AFCore.PluginSlotStats)
        if ok and type(used) == 'number' and type(total) == 'number' and total > 0 then
            if type(free) ~= 'number' then free = math.max(0, total - used) end
            return used, total, free, tonumber(destroyed) or 0
        end
    end
    local used = 0
    local slots = AF.Native.PluginSlots()
    for _, id in ipairs(slots) do
        if AF.Native.Dialog(id) then used = used + 1 end
    end
    local total = math.max(DEFAULT_TOTAL, #slots)
    return used, total, math.max(0, total - used), evictions
end

function P:MarkOpen(name)
    local entry = touch(name)
    entry.mounted = dialogByName(name) ~= nil
    entry.open = true
    entry.closedAt = nil
end

function P:MarkClosed(name)
    local entry = touch(name)
    entry.mounted = dialogByName(name) ~= nil
    entry.open = false
    entry.closedAt = serial
end

local function resetEntry(name, spec, entry)
    entry.mounted = false
    entry.loaded = false
    entry.initTries = 0
    entry.open = false
    entry.closedAt = nil
    for i = #lru, 1, -1 do
        if lru[i] == name then table.remove(lru, i) end
    end
    if type(spec) == 'table' and type(spec.onReset) == 'function' then
        pcall(spec.onReset, name)
    end
end

function P:Destroy(name, force)
    local spec = registry[name]
    if spec and spec.alwaysMounted then return false end
    if spec and spec.isBrowser and not force then return false end
    if not dialogByName(name) then return false end
    if not force and isVisible(name) then return false end
    if not (AFCore and type(AFCore.DestroyDialog) == 'function') then return false end
    g_AddonName = 'RelicCalc'
    local ok, destroyed = pcall(AFCore.DestroyDialog, name)
    if not ok or destroyed ~= true then return false end
    _G[name] = nil
    cooldowns[name] = DESTROY_COOLDOWN
    evictions = evictions + 1
    local entry = state[name] or touch(name)
    resetEntry(name, spec, entry)
    return true
end

function P:EvictOne(exceptName)
    local victim, victimAt
    for name, spec in pairs(registry) do
        if name ~= exceptName and not spec.alwaysMounted and not spec.isBrowser then
            local entry = state[name]
            local mounted = dialogByName(name) ~= nil
            if entry then entry.mounted = mounted end
            if mounted and (not entry or not entry.open) and not isVisible(name) then
                local at = (entry and entry.closedAt) or 0
                if not victim or at < victimAt then
                    victim, victimAt = name, at
                end
            end
        end
    end
    if not victim then return nil end
    if self:Destroy(victim, false) then return victim end
    return nil
end

function P:Ensure(name)
    if (cooldowns[name] or 0) > 0 then return false, false end
    local spec = registry[name]
    if dialogByName(name) ~= nil then
        local entry = touch(name)
        entry.mounted = true
        return true, false
    end
    if not spec then return false, false end
    local xml = type(spec.source) == 'function' and spec.source() or spec.source
    if type(xml) ~= 'string' or xml == '' then return false, false end
    local _, _, free = self:SlotStats()
    while free <= EVICT_THRESHOLD do
        if not self:EvictOne(name) then break end
        -- Count async-queued teardowns locally so one open never drains all closed dialogs.
        free = free + 1
    end
    g_AddonName = 'RelicCalc'
    if not (lxp and lxp.lom and lxp.lom.parse and LoadXMLWidget) then
        return false, false
    end
    local document = lxp.lom.parse(xml)
    assert(type(document) == 'table', 'could not parse ' .. name)
    LoadXMLWidget(document)
    local entry = touch(name)
    entry.mounted = dialogByName(name) ~= nil
    entry.loaded = false
    entry.initTries = 0
    entry.open = true
    entry.closedAt = nil
    return false, true
end

function P:RunOnLoad(name)
    local d = dialogByName(name)
    if not d then return false end
    local entry = state[name] or touch(name)
    entry.mounted = true
    if entry.loaded then return true end
    -- Ensure Game.dll runs AddonDialog::Init (0x6352e0 -> [UIDialog+0x460] m_strAddonName)
    -- on the UI thread before OnLoad or showing, retrying up to ~3s (60 ticks) while queued.
    if AFCore and type(AFCore.InitAddonDialog) == 'function' then
        local ok, ready = pcall(AFCore.InitAddonDialog, name)
        if ok and ready == false then
            entry.initTries = (entry.initTries or 0) + 1
            if entry.initTries < 60 then return false end
        end
    end
    entry.loaded = true
    entry.initTries = 0
    g_AddonName = 'RelicCalc'
    if type(Widget_TriggerScript) == 'function' then
        pcall(Widget_TriggerScript, name, 'OnLoad')
    elseif type(d.TriggerScript) == 'function' then
        pcall(d.TriggerScript, d, 'OnLoad')
    end
    return true
end

function P:Diagnostics()
    local mounted, open = {}, {}
    for name, spec in pairs(registry) do
        if dialogByName(name) ~= nil then mounted[#mounted + 1] = name end
        if state[name] and state[name].open then open[#open + 1] = name end
    end
    table.sort(mounted); table.sort(open)
    local used, total, free, destroyed = self:SlotStats()
    return {
        used = used, total = total, free = free, destroyed = destroyed,
        evictions = evictions, mounted = mounted, open = open, lru = AF.Copy(lru),
    }
end
