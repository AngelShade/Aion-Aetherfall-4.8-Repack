-- Declarative options, evaluated on demand. No feature settings or widgets live here.
local C = {}
AF.Config = C
local L = AFCore and AFCore.Translate or function(text) return text end
local providers, pages, legacyTrees = {}, nil, nil
local function ownerName(owner) return type(owner) == 'table' and owner.name or owner end
local function sort(items)
    table.sort(items, function(a, b)
        if (a.order or 100) == (b.order or 100) then return tostring(a.label or a.name or a.id) < tostring(b.label or b.name or b.id) end
        return (a.order or 100) < (b.order or 100)
    end)
end
local function invoke(owner, fn, ...)
    if type(fn) ~= 'function' then return fn end
    if owner and not AF:Error(owner) then
        local ok, result = pcall(AF.Call, AF, owner, function(_, ...) return fn(...) end, ...)
        if ok then return result end
    end
    local ok, result = pcall(fn, ...)
    if ok then return result end
end
local function copyOption(owner, row, index, page, groupIndex)
    local option = AF.Copy(row)
    option.owner, option.sourceKind = owner, row.kind
    option.order = option.order or index
    local baseId = page .. (groupIndex and ('.g' .. tostring(groupIndex)) or '') .. '.' .. owner .. '.' .. tostring(row.k or row.key or row.action or index)
    option.id = option.id or baseId
    option.label = option.label or option.name or option.id
    option.key = option.key or option.k
    option.kind = ({number='range', barnumber='range', choice='select', data='select', profile='select', action='execute'})[row.kind] or row.kind
    return option
end
local function normalize(owner, tree, index)
    local page = AF.Copy(tree)
    page.id, page.name = tree.id or tree.name or (owner .. index), tree.name or tree.id
    page.category, page.owner = tree.category or tree.name or owner, owner
    page.desc = tree.desc or tree.hint or ''
    if tree.rows then
        local options = {}
        for i, row in ipairs(tree.rows) do options[i] = copyOption(owner, row, i, page.id, 1) end
        page.tabs = {{id='General', name='General', order=1, groups={{name=tree.name, options=options}}}}
        page.legacy = true
    else
        page.tabs = page.tabs or {{id='General', name='General', order=1, groups=page.groups or {}}}
        for t, tab in ipairs(page.tabs) do
            tab.id, tab.name = tab.id or tab.name or tostring(t), tab.name or tab.id or tostring(t)
            tab.order = tab.order or t
            for g, group in ipairs(tab.groups or {}) do
                group.order = group.order or g
                local options = {}
                for i, option in ipairs(group.options or {}) do options[i] = copyOption(owner, option, i, page.id .. '.' .. tab.id, g) end
                sort(options); group.options = options
            end
            sort(tab.groups or {})
        end
    end
    for _, tab in ipairs(page.tabs) do
        for _, group in ipairs(tab.groups or {}) do sort(group.options) end
    end
    sort(page.tabs)
    return page
end
function C:Register(owner, trees)
    providers[#providers + 1] = {owner=ownerName(owner), source=trees}
    pages, legacyTrees = nil, nil
end
local function addStatus(page, owner, status)
    if not owner or not status then return end
    page.statuses = page.statuses or {}
    for _, entry in ipairs(page.statuses) do
        if entry.owner == owner and entry.status == status then return end
    end
    page.statuses[#page.statuses + 1] = {owner=owner, status=status}
    if not page.status then page.owner, page.status = owner, status end
end
local function evaluate()
    if pages then return end
    local builtPages, builtLegacy = {}, {}
    local byId, byLegacy = {}, {}
    for _, provider in ipairs(providers) do
        if not provider.evaluated then
            if type(provider.source) == 'function' then
                local result = invoke(provider.owner, provider.source)
                provider.trees = type(result) == 'table' and result or {}
            else
                provider.trees = type(provider.source) == 'table' and provider.source or {}
            end
            provider.evaluated = true
        end
        local source = provider.trees
        for i, tree in ipairs(source or {}) do
            local page = normalize(provider.owner, tree, i)
            addStatus(page, provider.owner, page.status)
            local existing = byId[page.id]
            if existing then
                for _, tab in ipairs(page.tabs) do
                    local target
                    for _, old in ipairs(existing.tabs) do if old.id == tab.id then target = old; break end end
                    if target then
                        if tab.order and (not target.order or tab.order < target.order) then target.order = tab.order end
                        for _, group in ipairs(tab.groups or {}) do target.groups[#target.groups+1] = group end
                        sort(target.groups)
                        addStatus(target, provider.owner, tab.status)
                    else
                        addStatus(tab, provider.owner, tab.status)
                        existing.tabs[#existing.tabs+1] = tab
                    end
                end
                sort(existing.tabs)
                if page.desc ~= '' then existing.desc = page.desc end
                addStatus(existing, provider.owner, page.status)
            else
                for _, tab in ipairs(page.tabs) do addStatus(tab, provider.owner, tab.status) end
                byId[page.id], builtPages[#builtPages + 1] = page, page
            end
            if tree.rows then
                local old = byLegacy[tree.name]
                if not old then
                    old = {tree.name, {}, tree.hint, order=tree.order}
                    byLegacy[tree.name], builtLegacy[#builtLegacy + 1] = old, old
                end
                if tree.hint then old[3] = tree.hint end
                if tree.code then old.code = true end
                if tree.status then old.owner, old.status = provider.owner, tree.status end
                for r, row in ipairs(tree.rows) do
                    local option = copyOption(provider.owner, row, r, page.id, 1)
                    old[2][#old[2] + 1] = {option.label, option}
                end
                table.sort(old[2], function(a,b) return (a[2].order or 100) < (b[2].order or 100) end)
            end
        end
    end
    sort(builtPages); sort(builtLegacy)
    pages, legacyTrees = builtPages, builtLegacy
end
function C:Pages() evaluate(); return AF.Copy(pages) end
function C:Trees() evaluate(); return AF.Copy(legacyTrees) end
function C:Key(option)
    if option.base then return option.base .. tostring(AF.DB:GetLegacy(option.selector)) end
    return option.key or option.k
end
function C:Rule(option)
    local key = self:Key(option)
    return key and AF.DB:Rule(option.owner, key) or nil
end
function C:Get(option)
    if option.get then return invoke(option.owner, option.get) end
    local key = self:Key(option)
    if not key then return end
    if option.k or option.base then return AF.DB:GetLegacy(key) end
    if AF.DB.Get then return AF.DB:Get(option.owner, key) end
    return AF.DB:GetLegacy(key)
end
function C:Set(option, value)
    if self:Disabled(option) or self:Hidden(option) then return false end
    if option.set then
        local result = invoke(option.owner, option.set, value)
        if result == nil then return true end
        return result
    end
    local ok, result = pcall(AF.DB.Set, AF.DB, option.owner, self:Key(option), value)
    if not ok then return {note=string.format(L('This value is not valid for %s.'),L(option.label))} end
    return result
end
function C:Hidden(option) return not not invoke(option.owner, option.hidden or false) end
function C:Disabled(option) return not not invoke(option.owner, option.disabled or false) end
function C:Bounds(option)
    local rule = self:Rule(option) or {}
    return option.min or rule[3] or 0, option.max or rule[4] or 100, option.step or rule[5] or 1
end
function C:Choices(option)
    if option.choices then return invoke(option.owner, option.choices) or {} end
    local rule = self:Rule(option) or {}
    if option.labels then
        local labels = {}
        for i, value in ipairs(rule[3] or {}) do labels[i] = option.labels[value] or option.labels[i] or tostring(value) end
        return labels
    end
    return rule[3] or {}
end
function C:Values(option)
    if option.map then return AF.Copy(option.map) end
    local choices, values = self:Choices(option), {}
    local source = option.sourceKind or option.kind
    if source == 'data' or source == 'profile' then
        local rule = self:Rule(option) or {}
        return AF.Copy(rule[3] or choices)
    end
    local stringValues = type(self:Get(option)) == 'string'
    for i, label in ipairs(choices) do values[i] = stringValues and label or i end
    return values
end
function C:Index(option)
    local value = self:Get(option)
    for i, item in ipairs(self:Values(option)) do if item == value then return i end end
    return 1
end
function C:RoundStep(value, low, high, step)
    value = tonumber(value) or low
    step = tonumber(step) or 1
    if step <= 0 then return math.max(low, math.min(high, value)) end
    local snapped = low + math.floor((value - low) / step + 0.5) * step
    if step < 1 then
        local decimals = math.min(6, math.max(0, math.ceil(-math.log(step) / math.log(10) - 1e-9)))
        local scale = 10 ^ decimals
        local scaled = snapped * scale
        snapped = (scaled >= 0 and math.floor(scaled + 0.5) or math.ceil(scaled - 0.5)) / scale
        if snapped == 0 then snapped = 0 end -- avoid -0
    end
    return math.max(low, math.min(high, snapped))
end
function C:Display(option)
    if option.format then return AF:Call(option.owner, option.format, option) end
    local value = self:Get(option)
    if option.kind == 'toggle' then return (value == true or value == 1) and 'On' or 'Off' end
    if option.kind == 'range' then
        local num = tonumber(value)
        local text = num and string.format('%g', num) or tostring(value or '')
        return text .. (option.unit or '')
    end
    if option.kind == 'select' then return tostring(self:Choices(option)[self:Index(option)] or value or '') end
    if option.kind == 'execute' then return option.text or 'Run' end
    if option.kind == 'color' then
        if type(value) == 'string' then return value end
        local color = type(value) == 'table' and value or {1,1,1}
        return string.format('#%02X%02X%02X', math.floor((color[1] or color.r or 1)*255+.5), math.floor((color[2] or color.g or 1)*255+.5), math.floor((color[3] or color.b or 1)*255+.5))
    end
    return tostring(value or '')
end
function C:Change(option, part)
    local direction = part == 'Less' and -1 or 1
    if self:Disabled(option) or self:Hidden(option) then return false end
    if option.change then return AF:Call(option.owner, option.change, direction) end
    local value = self:Get(option)
    if option.kind == 'toggle' then
        if type(value) == 'boolean' then value = not value else value = value == 1 and 0 or 1 end
    elseif option.kind == 'range' then
        local low, high, step = self:Bounds(option)
        value = self:RoundStep((tonumber(value) or low) + direction * step, low, high, step)
    elseif option.kind == 'select' then
        local values = self:Values(option)
        if #values == 0 then return false end
        value = values[(self:Index(option) - 1 + direction) % #values + 1]
    else return false end
    return self:Set(option, value)
end
function C:ResetOption(option)
    if self:Disabled(option) or self:Hidden(option) then return false end
    local key = self:Key(option)
    if not key then return false end
    local canonical = option.k and AF.DB:Canonical(key) or nil
    local default
    if canonical then
        default = AF.DB:Default(canonical)
    else
        local rule = self:Rule(option)
        default = rule and rule[1]
    end
    if default == nil then return false end
    if self:Get(option) == default then return false end
    return self:Set(option, default)
end
function C:Action(option, confirming)
    if self:Disabled(option) or self:Hidden(option) then return end
    if option.confirm and not confirming then return {confirm=true, note='Click Confirm to continue.'} end
    if option.execute then return invoke(option.owner, option.execute) end
    if option.action then return AF:Call(option.owner, 'OnAction', option.action, option.arg, confirming) end
end
function C:Status(page, tab)
    for _, list in ipairs({tab and tab.statuses, page and page.statuses}) do
        for _, entry in ipairs(list or {}) do
            local msg = AF:Call(entry.owner, entry.status)
            if msg and msg ~= '' then return msg end
        end
    end
    if page and page.owner and page.status then return AF:Call(page.owner, page.status) end
end
local function contains(value, query) return tostring(value or ''):lower():find(query, 1, true) ~= nil end
local function containsLabel(value, query) return contains(value, query) or contains(L(value or ''), query) end
function C:Search(text)
    evaluate()
    local query, results = tostring(text or ''):lower(), {}
    if query == '' then return results end
    for _, page in ipairs(pages) do
        for _, tab in ipairs(page.tabs) do
            local path = L(page.category) .. ' / ' .. L(page.name) .. ' / ' .. L(tab.name)
            local matched = contains(page.id, query) or containsLabel(page.name, query) or containsLabel(page.category, query) or containsLabel(page.desc, query) or contains(tab.id, query) or containsLabel(tab.name, query)
            local count = #results
            for _, group in ipairs(tab.groups or {}) do
                local groupMatch = containsLabel(group.name, query) or containsLabel(group.desc, query)
                for _, option in ipairs(group.options or {}) do
                    if not self:Hidden(option) and (groupMatch or contains(option.id, query) or containsLabel(option.label, query) or containsLabel(option.desc, query)) then
                        results[#results + 1] = {page=page.id, tab=tab.id, option=option.id, path=path .. ' / ' .. L(option.label), desc=option.desc or page.desc}
                    end
                end
            end
            if matched and count == #results then results[#results + 1] = {page=page.id, tab=tab.id, path=path, desc=page.desc} end
        end
    end
    return results
end
function C:Find(text)
    evaluate()
    local query = tostring(text or ''):lower()
    for _, page in ipairs(pages) do
        if page.id:lower() == query or page.name:lower() == query then return page.id, page.tabs[1] and page.tabs[1].id end
        for _, tab in ipairs(page.tabs) do
            if (page.id .. ' ' .. tab.id):lower() == query or (page.name .. ' ' .. tab.name):lower() == query then return page.id, tab.id end
        end
    end
    local first = self:Search(text)[1]
    if first then return first.page, first.tab, first.option end
end
