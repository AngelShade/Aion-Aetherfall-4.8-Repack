-- Bot identity labels inside the native target and party frames.
local M = AF:NewModule('Identity')
local D = AFCore and AFCore.DIALOG or {}
local RARITIES = {'Poor', 'Ordinary', 'Good', 'Great', 'Excellent'}
local TIER = {Poor = 1, Ordinary = 2, Good = 3, Great = 4, Excellent = 5}
local hiddenNames = {}
local replacing = {}
local function L(text) return AFTranslate and AFTranslate(text) or text end
local function stars(rank)
    local n = TIER[rank]
    if not n then return '' end
    return string.rep('★', n) .. string.rep('☆', 5 - n)
end
local function matches(title, name)
    if title == name then return true end
    if type(title) ~= 'string' or type(name) ~= 'string' then return false end
    local stem = title:match('^(.-)%.%.%.$') or title:match('^(.-)\226\128\166$')
    return stem ~= nil and #stem >= 3 and name:sub(1, #stem) == stem
end
local function lookup(name)
    if name and name ~= '' then
        local rarity, rank = AFCore.Identity(name)
        if TIER[rarity] then return rarity, rank end
    end
end
local function fill(dialog, prefix, rarity, text)
    local ok = true
    for _, r in ipairs(RARITIES) do
        ok = AFCore.SetText(dialog, prefix .. string.lower(r), r == rarity and text or '') and ok
    end
    return ok
end
local function nativeName(path, on)
    if not AFCore.WidgetShown or (on and not hiddenNames[path]) then return end
    if AFCore.WidgetShown(D.party, path, on) then hiddenNames[path] = not on or nil end
end

-- UnitFrames consumes the same native identity data without reaching into this
-- module's state or duplicating the rarity/rank interpretation.
-- Rank as plain text: the star glyphs did not show in game.
local function rankText(rank) local n = TIER[rank]; return n and (n .. '/5') or '' end
function M:Lookup(name)
    local rarity, rank = lookup(name)
    return rarity, rank, TIER[rank] and string.format(L('Rank %s'), rankText(rank)) or ''
end
-- The unit-frame toggles also govern the stock target and party labels.
local function parts(group)
    local ok, gear, rank = pcall(AF.Call, AF, 'UnitFrames', 'IdentityParts', group)
    if not ok or gear == nil then return true, true end
    return gear, rank
end

M:Listen('UnitFramesChanged', function(_, unit, on)
    if unit == 'party' then return end
    replacing[unit] = on or nil
    local index = tostring(unit):match('^party([1-6])$')
    if on and index then
        local row = 'ctn_member' .. index
        fill(D.party, row .. '/af_identity_name_', nil, '')
        AFCore.SetText(D.party, row .. '/af_identity_rank', '')
        -- Release our old bot-name substitution before the replacement owner
        -- snapshots local visibility. Its later restoration must not inherit it.
        nativeName(row .. '/title', true)
    end
end)

function M:Update()
    if not AFCore.Identity or not AFCore.SetText then return end
    local tname, _, _, _, _, tshown = AFCore.Dialog(D.target)
    local id, unit = AFCore.Unit('target')
    local rarity, rank
    if tshown and tname == 'target_dialog' and id and id > 0 and not (AFCore.PlayerId and id == AFCore.PlayerId()) then rarity, rank = lookup(unit) end
    if not replacing.target then
        local tg, tr = parts('target')
        fill(D.target, 'container7/af_identity_gear_', tg and rarity or nil, (tg and rarity) and string.format(L('Equip: %s'), L(rarity)) or '')
        AFCore.SetText(D.target, 'container7/af_identity_rank', (tr and rarity) and string.format(L('Rank %s'), rankText(rank)) or '')
    end
    local pg, pr = parts('party')
    for i = 1, 6 do
        if not replacing['party' .. i] then
        local row = 'ctn_member' .. i
        local title = AFCore.Text(D.party, row .. '/title')
        local full = AF.Native.Call('UnitName', 'party' .. i)
        local name = (type(full) == 'string' and full ~= '' and matches(title, full)) and full or title
        local r, k = lookup(name)
        local placed = fill(D.party, row .. '/af_identity_name_', pg and r or nil, (pg and r) and (title or name) or '')
        AFCore.SetText(D.party, row .. '/af_identity_rank', (pr and r) and rankText(k) or '')
        nativeName(row .. '/title', not (pg and r and placed))
        end
    end
end
function M:Off()
    if not AFCore.SetText then return end
    if not replacing.target then
        fill(D.target, 'container7/af_identity_gear_', nil, '')
        AFCore.SetText(D.target, 'container7/af_identity_rank', '')
    end
    for i = 1, 6 do
        if not replacing['party' .. i] then
        local row = 'ctn_member' .. i
        fill(D.party, row .. '/af_identity_name_', nil, '')
        AFCore.SetText(D.party, row .. '/af_identity_rank', '')
        nativeName(row .. '/title', true)
        end
    end
end
