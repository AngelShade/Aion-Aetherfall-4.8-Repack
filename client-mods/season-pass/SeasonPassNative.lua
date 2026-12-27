-- Native Aetherfall Christmas (Solorius Starlight) Season Pass controller.
-- 100% native Aion UI + painted DDS textures, zero HTML/CSS/Awesomium, zero orphaned
-- scrollbars, borderless full-viewport layout with single painted close button,
-- connected level progression rail, Aion item-grade rarity sockets, and native tooltips.
SeasonPassNative = {
    view = 'rewards',
    chapter = 1,
    missionFilter = 'DAILY',
    missionPage = 1,
    historyPage = 1,
    sequence = 0,
    clock = 0,
    width = 1280,
    height = 960,
    scale = 1,
    busy = false,
    opened = false,
    prefetched = false,
    sessionReady = false,
    modal = nil,
    hoverMap = {},
    iconPaths = {},
    iconRequests = {},
    cellRewards = {},
    finaleRewards = {},
    historyRows = {},
    boxItems = {},
}
local SP = SeasonPassNative
local TRACK_NAMES = { [0] = 'Free Pass', [1] = 'Premium Pass', [2] = 'Advanced Pass' }
local TRACK_SHORT = { [0] = 'Free', [1] = 'Premium', [2] = 'Advanced' }
local TRACK_CRESTS = { [0] = 'crest_free', [1] = 'crest_premium', [2] = 'crest_advanced' }
local CADENCE_FILTERS = { 'DAILY', 'WEEKLY', 'SEASON', 'ALL' }

local function W(name) return _G[name] end
local function show(name, visible)
    local o = W(name)
    if not o then return end
    if visible then o:Show() else o:Hide() end
end
local function enable(name, enabled)
    local o = W(name)
    if o and o.Enable then o:Enable(enabled and true or false) end
end
local function settext(name, value)
    local o = W(name)
    if o and o.SetText then o:SetText(tostring(value or '')) end
end
local function setcolor(name, color)
    local o = W(name)
    if o and o.SetAttr and color then o:SetAttr('textColor', color) end
end
local function setrect(obj, x, y, w, h)
    if not obj then return end
    local s = SP.scale or 1
    if s <= 0 then s = 1 end
    obj:SetRect(math.floor(x) / s, math.floor(y) / s, math.max(1, math.floor(w)) / s, math.max(1, math.floor(h)) / s)
end
local function rect(name, x, y, w, h) setrect(W(name), x, y, w, h) end
local function urlEncode(s)
    return tostring(s or ''):gsub('[^%w%-_%.~]', function(c) return string.format('%%%02X', c:byte()) end)
end
local function formBody(t)
    local out = {}
    for k, v in pairs(t) do out[#out + 1] = urlEncode(k) .. '=' .. urlEncode(v) end
    return table.concat(out, '&')
end
local function formatNum(n)
    local num = math.floor(tonumber(n) or 0)
    local neg = num < 0
    local s = tostring(math.abs(num))
    local parts = {}
    while #s > 3 do
        table.insert(parts, 1, s:sub(-3))
        s = s:sub(1, -4)
    end
    table.insert(parts, 1, s)
    return (neg and '-' or '') .. table.concat(parts, ',')
end
local function formatCompactKinah(n)
    local num = math.floor(tonumber(n) or 0)
    if num >= 1000000 and num % 1000000 == 0 then
        return string.format('%dM Kinah', math.floor(num / 1000000))
    elseif num >= 1000000 then
        return string.format('%.1fM Kinah', num / 1000000)
    end
    return formatNum(num) .. ' Kinah'
end
local function formatDate(ms)
    local sec = math.floor((tonumber(ms) or 0) / 1000)
    if sec <= 0 then return '--' end
    if os and os.date then
        local ok, txt = pcall(os.date, '%b %d, %Y', sec)
        if ok and txt then return txt end
    end
    return tostring(sec)
end
local function formatDateTime(ms)
    local sec = math.floor((tonumber(ms) or 0) / 1000)
    if sec <= 0 then return '--' end
    if os and os.date then
        local ok, txt = pcall(os.date, '%b %d %H:%M', sec)
        if ok and txt then return txt end
    end
    return tostring(sec)
end
local function formatCountdown(targetMs, nowMs)
    local diff = math.floor(((tonumber(targetMs) or 0) - (tonumber(nowMs) or 0)) / 1000)
    if diff <= 0 then return 'Ended' end
    local days = math.floor(diff / 86400)
    local hrs = math.floor((diff % 86400) / 3600)
    local mins = math.floor((diff % 3600) / 60)
    if days > 0 then return string.format('%dd %dh', days, hrs) end
    if hrs > 0 then return string.format('%dh %dm', hrs, mins) end
    return string.format('%dm', math.max(1, mins))
end
local function clipText(s, maxLen)
    s = tostring(s or '')
    if #s <= maxLen then return s end
    return s:sub(1, maxLen - 3) .. '...'
end
-- Clean display label for grid cards (full exact template name stays in tooltip & inspect modal).
local function displayItemName(name)
    local s = tostring(name or '')
    s = s:gsub('^%[Event%]%s+', '')
    s = s:gsub('^%[Emotion Card%]%s+', 'Emote: ')
    return s
end

local EXTRA_ICONS = {
    [168100002] = 'Data/Items/icon_cash_item_dye_pack_01_64', -- Aether Palette (account wardrobe item)
}

local function setIcon(widgetName, itemId)
    local id = tonumber(itemId) or 0
    local path = id > 0 and ((WardrobeIcons and WardrobeIcons[id]) or EXTRA_ICONS[id]) or nil
    show(widgetName, path ~= nil)
    if path then
        if SP.iconPaths[widgetName] ~= path then
            local o = W(widgetName)
            if o then
                o:SetUIImage(0, path)
                if o.SetFlag then o:SetFlag('not_active') end
            end
            SP.iconPaths[widgetName] = path
        end
        SP.iconRequests[#SP.iconRequests + 1] = widgetName .. ':' .. tostring(id)
    end
end
local function flushIcons()
    local payload = table.concat(SP.iconRequests, ',')
    if payload ~= SP.lastIconPayload then
        SP.lastIconPayload = payload
        if #payload > 0 then settext('SeasonPassNativeIcons', payload) end
    end
end
local function flushTooltips()
    local keys = {}
    for k, v in pairs(SP.hoverMap) do
        local id = tonumber(v) or 0
        if id >= 100000000 and id <= 199999999 then
            keys[#keys + 1] = k
        end
    end
    table.sort(keys)
    local entries = {}
    for i = 1, #keys do
        local k = keys[i]
        entries[i] = k .. ':' .. tostring(math.floor(tonumber(SP.hoverMap[k]) or 0))
    end
    local payload = #entries > 0 and table.concat(entries, ',') or 'clear'
    if payload ~= SP.lastTooltipPayload then
        SP.lastTooltipPayload = payload
        settext('SeasonPassNativeHover', payload)
    end
end

local function getBox(reward)
    if not reward or reward.needsClass then return nil end
    if SP.state and SP.state.boxes then
        local cached = SP.state.boxes[tostring(reward.item)]
        if cached then return cached end
    end
    if reward.box and reward.box.items then return reward.box end
    return nil
end

local function findReward(level, track)
    if not SP.state or not SP.state.rewards then return nil end
    for _, r in ipairs(SP.state.rewards) do
        if r.level == level and r.track == track then return r end
    end
    return nil
end

local function countClaimable(minLvl, maxLvl)
    if not SP.state or not SP.state.rewards then return 0 end
    local n = 0
    for _, r in ipairs(SP.state.rewards) do
        if r.available and (not minLvl or (r.level >= minLvl and r.level <= maxLvl)) then
            n = n + 1
        end
    end
    return n
end

local function missionTotals(cadence)
    local done, total, xp = 0, 0, 0
    if not SP.state or not SP.state.missions then return 0, 0, 0 end
    for _, m in ipairs(SP.state.missions) do
        if cadence == 'ALL' or m.cadence == cadence then
            total = total + 1
            if m.complete then done = done + 1 end
            xp = xp + (tonumber(m.xp) or 0)
        end
    end
    return done, total, xp
end

local function filteredMissions()
    local list = {}
    if not SP.state or not SP.state.missions then return list end
    for _, m in ipairs(SP.state.missions) do
        if SP.missionFilter == 'ALL' or m.cadence == SP.missionFilter then
            list[#list + 1] = m
        end
    end
    return list
end

local function setStatus(msg, isError)
    settext('SPStatus', msg or '')
    setcolor('SPStatus', isError and SeasonPassTheme.CRIMSON or SeasonPassTheme.ICE)
end

local function sendRequest(isPost, params, silent)
    if SP.pending then
        -- Allow an explicit user action (POST or manual Refresh) to supersede an
        -- in-flight silent background refresh once the native bridge is free,
        -- or drop silently if a non-silent request is already active.
        if isPost and SP.pending.silent then
            SP.pending = nil
        elseif not silent then
            local msg = 'Syncing Season Pass, please try again in a moment.'
            if SP.modal then SP.modal.error = msg; SeasonPassNative_Render() else setStatus(msg, false) end
            return false
        else
            return false
        end
    end
    if not SP.sessionReady then
        if not silent then
            local msg = 'Waiting for game session...'
            if SP.modal then SP.modal.error = msg; SeasonPassNative_Render() else setStatus(msg, false) end
        end
        return false
    end
    SP.sequence = SP.sequence + 1
    SP.pending = { seq = SP.sequence, post = isPost, silent = silent, since = SP.clock or 0, chunks = {}, expected = 0 }
    if not silent then
        SP.busy = true
        setStatus(isPost and 'Processing Season Pass request...' or 'Syncing Season Pass...', false)
    end
    local body = formBody(params or {})
    settext('SeasonPassNativeTx', tostring(SP.sequence) .. '|' .. (isPost and 'P' or 'G') .. '|' .. body)
    return true
end

local function clearRx()
    settext('SeasonPassNativeRx', '')
    for i = 1, 15 do settext('SeasonPassNativeRx' .. i, '') end
end

local function seedDefaults()
    settext('SPBrand', 'AETHERFALL  |  SOLORIUS STARLIGHT')
    settext('SPCharInfo', 'Connecting...')
    settext('SPHeroKicker', 'AETHERFALL  |  SOLORIUS WINTER FESTIVAL')
    settext('SPHeroTitle', 'Solorius Starlight')
    settext('SPHeroSub', 'Complete daily, weekly and season missions to earn festive winter rewards.')
    settext('SPLevelCap', 'SEASON LEVEL')
    settext('SPLevelNum', '0 / 30')
    settext('SPTierBadge', 'Free Pass')
    settext('SPXpText', '0 / 1,000 XP')
    settext('SPPctText', '0%')
    settext('SPPageLbl', 'Levels 1-5')
    settext('SPFinTitle', 'GRAND SOLORIUS FINALE  |  LEVEL 30')
    settext('SPFinHint', 'Hover any icon for full stats  |  Click any card to inspect or claim')
    settext('SPMPage', '1 / 1')
    settext('SPMNote', 'Daily reset at midnight; weekly reset on Monday. Every level is earned through play.')
    settext('SPPassHead', 'Character-owned seasonal access purchased with Inventory Kinah. Keep all earned XP; upgrade any time.')
    settext('SPHistInfo', 'Claimed rewards delivered to Black Cloud Express mail')
    settext('SPHistPage', '1 / 1')
    settext('SPHistEmpty', 'No rewards claimed yet. Claim an earned reward and its delivery will appear here.')
    settext('SPStatus', 'Loading Solorius Starlight Season Pass...')
end

-- Responsive borderless full-viewport layout verified across 1024x768 .. 3440x1440 and UI scales 0.8 .. 1.5.
function SeasonPassNative_Layout(width, height)
    if not width or not height or width < 640 or height < 480 then return end
    SP.scale = (GetUIScale and GetUIScale()) or 1
    if type(SP.scale) ~= 'number' or SP.scale <= 0 then SP.scale = 1 end
    SP.width, SP.height = width, height
    setrect(PrivateSeasonPass, 0, 0, width, height)
    if PrivateSeasonPass.SetCloseOffset then
        pcall(PrivateSeasonPass.SetCloseOffset, PrivateSeasonPass, 4000, 4000)
    end

    -- Borderless full-viewport canvas (title_height=0 -> zero top chrome / zero bottom clipping!)
    local h = height
    SP.clientH = h
    local pad = width >= 1600 and 22 or 14
    local innerW = width - pad * 2
    local compact = h < 820

    rect('SPBackdrop', 0, 0, width, h)

    -- 1. Top Header Bar (with single painted Solorius Close button at top-right)
    local topY = compact and 10 or 14
    local topH = compact and 34 or 38
    rect('SPTopBar', pad, topY, innerW, topH)
    local closeSz = topH - 8
    local closeX = pad + innerW - closeSz - 8
    local refW = 88
    local refX = closeX - refW - 8
    rect('SPCloseBtn', closeX, topY + 4, closeSz, closeSz)
    rect('SPRefresh', refX, topY + 4, refW, closeSz)
    local brandW = math.min(460, math.max(220, math.floor(innerW * 0.40)))
    rect('SPBrand', pad + 18, topY + 5, brandW, topH - 10)
    local charX = pad + 24 + brandW
    rect('SPCharInfo', charX, topY + 5, math.max(180, refX - charX - 12), topH - 10)

    -- 2. Solorius Hero Banner + Frosted-Gold Level & XP Medallion Card
    local heroY = topY + topH + (compact and 6 or 10)
    local heroH = compact and 138 or (h >= 1000 and 176 or 158)
    rect('SPHeroBanner', pad, heroY, innerW, heroH)

    local lvlCardW = math.min(436, math.max(344, math.floor(innerW * 0.28)))
    local leftHeroW = math.min(math.floor(innerW * 0.44), math.max(300, innerW - lvlCardW - 56))
    local hx = pad + 24
    rect('SPHeroKicker', hx, heroY + (compact and 10 or 14), leftHeroW, 20)
    rect('SPHeroTitle',  hx, heroY + (compact and 28 or 34), leftHeroW, compact and 42 or 48)
    rect('SPHeroSub',    hx, heroY + (compact and 72 or 86), leftHeroW, 22)
    rect('SPHeroDates',  hx, heroY + (compact and 94 or 112), leftHeroW, 20)
    rect('SPHeroPerks',  hx, heroY + (compact and 114 or 136), leftHeroW, 22)

    local lcX = pad + innerW - lvlCardW - 14
    local lcY = heroY + 10
    local lcH = heroH - 20
    rect('SPLevelCard', lcX, lcY, lvlCardW, lcH)

    -- Strictly separated Level Card rows: Row 1 (Crest + Level + Tier), Row 2 (XP text + bar), Row 3 (Next + CTA)
    local crestSz = compact and 42 or 52
    rect('SPLevelCrest', lcX + 16, lcY + 11, crestSz, crestSz)
    local infoX = lcX + 24 + crestSz
    local badgeW = 122
    local infoW = math.max(90, lvlCardW - crestSz - badgeW - 44)
    rect('SPLevelCap',  infoX, lcY + 11, infoW, 16)
    rect('SPLevelNum',  infoX, lcY + 26, infoW, compact and 30 or 36)
    rect('SPTierBadge', lcX + lvlCardW - badgeW - 16, lcY + 15, badgeW, 22)

    -- XP Row sits strictly BELOW crest bottom (zero overlap!)
    local xpTextY = lcY + crestSz + (compact and 13 or 17)
    local barY = xpTextY + 18
    local barH = compact and 11 or 13
    rect('SPXpText',  lcX + 16, xpTextY, lvlCardW - 96, 16)
    rect('SPPctText', lcX + lvlCardW - 74, xpTextY, 58, 16)
    rect('SPXpBg',    lcX + 16, barY, lvlCardW - 32, barH)
    SP.xpBarRect = { x = lcX + 16, y = barY, w = lvlCardW - 32, h = barH }
    rect('SPXpFill',  lcX + 16, barY, 1, barH)

    local btnH = compact and 26 or 30
    local botY = lcY + lcH - btnH - 11
    local upgW = 148
    rect('SPNextRew',    lcX + 16, botY + math.floor((btnH - 18) / 2), lvlCardW - upgW - 38, 18)
    rect('SPUpgradeBtn', lcX + lvlCardW - upgW - 16, botY, upgW, btnH)

    -- 3. Main Content Panel + Tab Navigation + Footer (explicit dark separation above footer!)
    local footH = 22
    local botMargin = compact and 10 or 12
    local footGap = 8
    local mainY = heroY + heroH + (compact and 8 or 10)
    local mainH = h - mainY - footH - botMargin - footGap
    rect('SPMainPanel', pad, mainY, innerW, mainH)

    local tabH = compact and 32 or 36
    local tabY = mainY + 14
    local tabW = math.min(168, math.max(114, math.floor((innerW - 284) / 4)))
    for i = 1, 4 do
        rect('SPTab' .. i, pad + 20 + (i - 1) * (tabW + 8), tabY, tabW, tabH)
    end
    local claimW = math.min(224, math.max(158, innerW - 4 * (tabW + 8) - 56))
    rect('SPClaimAll', pad + innerW - claimW - 20, tabY, claimW, tabH)
    rect('SPNavDiv', pad + 20, tabY + tabH + 6, innerW - 40, 8)

    -- Shared view container area (strictly inset inside SPMainPanel's 6 px bevel rim)
    local cX = pad + 22
    local cY = tabY + tabH + 18
    local cW = innerW - 44
    local cH = mainH - (cY - mainY) - 18
    SP.contentW, SP.contentH = cW, cH
    for _, cname in ipairs({'SPRewardsView', 'SPMissionsView', 'SPPassesView', 'SPHistoryView'}) do
        rect(cname, cX, cY, cW, cH)
    end

    -- 4. View 1: Rewards Track (Chapter bar + Connected Progression Rail + 15 Painted Cards + Finale)
    local ctrlH = 28
    local chapW = math.min(76, math.max(54, math.floor((cW - 330) / 6)))
    for i = 1, 6 do
        rect('SPChap' .. i, (i - 1) * (chapW + 6), 0, chapW, ctrlH)
    end
    rect('SPMyLevel', 6 * (chapW + 6) + 8, 0, 92, ctrlH)
    rect('SPNextPage', cW - 34, 0, 34, ctrlH)
    rect('SPPageLbl',  cW - 166, 3, 128, 22)
    rect('SPPrevPage', cW - 204, 0, 34, ctrlH)

    local hdrY = ctrlH + 8
    local hdrH = compact and 26 or 30
    local labelColW = math.min(212, math.max(158, math.floor(cW * 0.145)))
    local gapX = compact and 8 or 12
    local colW = math.floor((cW - labelColW - gapX * 5) / 5)
    local railH = 6
    local railY = hdrY + math.floor((hdrH - railH) / 2)
    for col = 1, 5 do
        local x = labelColW + gapX + (col - 1) * (colW + gapX)
        rect('SPLvlHdr' .. col, x, hdrY, colW, hdrH)
        rect('SPLvlTxt' .. col, x + 6, hdrY + 2, colW - 12, hdrH - 4)
        if col < 5 then
            rect('SPRailLine' .. col, x + colW, railY, gapX, railH)
        end
    end

    local finH = compact and 72 or 84
    local gridY = hdrY + hdrH + 8
    local gridH = math.max(190, cH - gridY - finH - 10)
    local gapY = compact and 6 or 9
    local rowH = math.floor((gridH - gapY * 2) / 3)

    for row = 1, 3 do
        local ry = gridY + (row - 1) * (rowH + gapY)
        rect('SPTrackBg' .. row, 0, ry, labelColW, rowH)
        local padL = 14
        local csz = math.min(46, math.max(30, math.min(rowH - 30, math.floor(labelColW * 0.22))))
        rect('SPTrackCrest' .. row, padL, ry + math.floor((rowH - csz) / 2), csz, csz)
        local trkX = padL + csz + 8
        local trkW = math.max(60, labelColW - trkX - 8)
        local midY = ry + math.floor(rowH / 2)
        rect('SPTrackName' .. row, trkX, midY - 19, trkW, 20)
        rect('SPTrackSub' .. row,  trkX, midY + 2,  trkW, 18)

        for col = 1, 5 do
            local idx = (row - 1) * 5 + col
            local cx = labelColW + gapX + (col - 1) * (colW + gapX)
            rect('SPCell' .. idx, cx, ry, colW, rowH)

            local sealSz = compact and 22 or 26
            rect('SPCellSeal' .. idx, cx + colW - sealSz - 18, ry + 15, sealSz, sealSz)

            local wellSz = rowH >= 126 and 56 or (rowH >= 96 and 48 or 38)
            local icoPad = wellSz >= 52 and 5 or 4
            local icoSz = wellSz - icoPad * 2
            local pillW, pillH = 38, 17
            if rowH >= 106 then
                -- Vertical showcase card: glowing rarity icon pedestal centered on top, clean 2-line name + status clear of filigree border
                local wx = cx + math.floor((colW - wellSz) / 2)
                local wy = ry + (rowH >= 132 and 17 or 13)
                rect('SPCellWell' .. idx, wx, wy, wellSz, wellSz)
                rect('SPCellIcon' .. idx, wx + icoPad, wy + icoPad, icoSz, icoSz)
                rect('SPCellQtyBg' .. idx, wx + wellSz - pillW + 6, wy + wellSz - pillH + 3, pillW, pillH)
                rect('SPCellQty' .. idx,   wx + wellSz - pillW + 6, wy + wellSz - pillH + 3, pillW, pillH)
                local nameY = wy + wellSz + 6
                local stateY = ry + rowH - 34
                rect('SPCellName' .. idx,  cx + 18, nameY, colW - 36, math.max(18, stateY - nameY - 2))
                rect('SPCellState' .. idx, cx + 18, stateY, colW - 36, 16)
            else
                -- Compact horizontal card layout for 768px displays (zero overlap, clear of filigree border!)
                local wy = ry + math.floor((rowH - wellSz) / 2)
                local wx = cx + 16
                rect('SPCellWell' .. idx, wx, wy, wellSz, wellSz)
                rect('SPCellIcon' .. idx, wx + icoPad, wy + icoPad, icoSz, icoSz)
                rect('SPCellQtyBg' .. idx, wx + wellSz - pillW + 4, wy + wellSz - pillH + 2, pillW, pillH)
                rect('SPCellQty' .. idx,   wx + wellSz - pillW + 4, wy + wellSz - pillH + 2, pillW, pillH)
                local tx = wx + wellSz + 10
                local tw = colW - wellSz - 42
                rect('SPCellName' .. idx,  tx, ry + 13, tw, math.max(18, rowH - 42))
                rect('SPCellState' .. idx, tx, ry + rowH - 28, tw, 16)
            end
        end
    end

    -- Elevated Level 30 Grand Solorius Finale Strip (always strictly inside bounds!)
    local finY = cH - finH
    rect('SPFinPanel', 0, finY, cW, finH)
    rect('SPFinTitle', 16, finY + 7, 300, 18)
    rect('SPFinHint',  324, finY + 7, math.max(160, cW - 340), 18)
    local fBtnY = finY + 28
    local fBtnH = finH - 36
    local fGap = 12
    local fBtnW = math.floor((cW - 32 - fGap * 2) / 3)
    for t = 1, 3 do
        local fx = 16 + (t - 1) * (fBtnW + fGap)
        rect('SPFinBtn' .. t, fx, fBtnY, fBtnW, fBtnH)
        local wsz = math.min(40, fBtnH - 8)
        local isz = wsz - 6
        local wx = fx + 15
        local wy = fBtnY + math.floor((fBtnH - wsz) / 2)
        rect('SPFinWell' .. t, wx, wy, wsz, wsz)
        rect('SPFinIcon' .. t, wx + 3, wy + 3, isz, isz)
        local tx = wx + wsz + 10
        local tw = fBtnW - wsz - 34
        rect('SPFinTag' .. t,  tx, fBtnY + math.max(3, math.floor(fBtnH * 0.14)), tw, 16)
        rect('SPFinName' .. t, tx, fBtnY + math.max(20, math.floor(fBtnH * 0.50)), tw, 18)
    end

    -- 5. View 2: Missions (dedicated thin-bevel summary cards & zero-overlap mission rows)
    local sumH = compact and 56 or 66
    local sumGap = 12
    local sumW = math.floor((cW - sumGap * 2) / 3)
    SP.mSumBars = {}
    for i = 1, 3 do
        local sx = (i - 1) * (sumW + sumGap)
        rect('SPMSumBg' .. i, sx, 0, sumW, sumH)
        rect('SPMSumTitle' .. i, sx + 18, 10, sumW - 156, 18)
        rect('SPMSumVal' .. i,   sx + sumW - 138, 10, 122, 18)
        local by = sumH - 22
        rect('SPMSumBarBg' .. i, sx + 18, by, sumW - 36, 10)
        SP.mSumBars[i] = { x = sx + 18, y = by, w = sumW - 36, h = 10 }
        rect('SPMSumBarFill' .. i, sx + 18, by, 1, 10)
    end
    local fY = sumH + 12
    for i = 1, 4 do
        rect('SPMFilter' .. i, (i - 1) * 96, fY, 88, 28)
    end
    rect('SPMReset', 396, fY + 4, math.max(120, cW - 556), 20)
    rect('SPMNext', cW - 34, fY, 34, 28)
    rect('SPMPage', cW - 114, fY + 4, 76, 20)
    rect('SPMPrev', cW - 152, fY, 34, 28)

    local mListY = fY + 38
    local mNoteH = 20
    local mNoteGap = 10
    local mAvailH = math.max(180, cH - mListY - mNoteH - mNoteGap)
    local mGap = compact and 6 or 8
    local mRowH = math.floor((mAvailH - mGap * 5) / 6)
    SP.mRowBars = {}
    for i = 1, 6 do
        local my = mListY + (i - 1) * (mRowH + mGap)
        rect('SPMRowBg' .. i, 0, my, cW, mRowH)
        local rightW = 196
        local leftX = 22
        local leftW = cW - rightW - 58
        local rightX = cW - rightW - 18
        local roomy = mRowH >= 72
        local tH = roomy and 18 or 15
        local dH = roomy and 16 or 14
        local tY = my + (roomy and 10 or 4)
        local dY = my + (roomy and 31 or 19)
        local bH = roomy and 8 or 6
        local bY = math.max(dY + dH + 2, my + mRowH - (roomy and 19 or 10))
        local sH = roomy and 16 or 14
        local sY = math.max(dY + dH + 1, my + mRowH - (roomy and 24 or 16))
        rect('SPMRowTitle' .. i, leftX, tY, leftW, tH)
        rect('SPMRowDesc' .. i,  leftX, dY, leftW, dH)
        rect('SPMRowBarBg' .. i, leftX, bY, leftW, bH)
        SP.mRowBars[i] = { x = leftX, y = bY, w = leftW, h = bH }
        rect('SPMRowBarFill' .. i, leftX, bY, 1, bH)
        rect('SPMRowXp' .. i,    rightX, tY, rightW, tH)
        rect('SPMRowProg' .. i,  rightX, dY, rightW, dH)
        rect('SPMRowState' .. i, rightX, sY, rightW, sH)
    end
    rect('SPMNote', 4, cH - mNoteH, cW - 8, mNoteH)

    -- 6. View 3: Unlock Pass (3 tall museum-grade painted portrait cards — cleanly inset inside ornate filigree border!)
    local pHeadH = 22
    rect('SPPassHead', 0, 0, cW, pHeadH)
    local pTop = pHeadH + 8
    local pH = math.max(250, cH - pTop)
    local pGap = 18
    local pW = math.floor((cW - pGap * 2) / 3)
    local pCrest = pH >= 440 and 82 or (pH >= 340 and 60 or 42)
    local pBuyH = pH >= 360 and 38 or 30
    local pFinH = pH >= 380 and 54 or 44
    local pPad = math.min(54, math.max(30, math.floor(pW * 0.09)))
    local pTopPad = pH >= 420 and 36 or 18
    local pBotPad = pH >= 420 and 34 or 18
    for t = 1, 3 do
        local px = (t - 1) * (pW + pGap)
        local ix = px + pPad
        local iw = pW - pPad * 2
        rect('SPPassBg' .. t, px, pTop, pW, pH)
        local y = pTop + pTopPad
        rect('SPPassCrest' .. t, px + math.floor((pW - pCrest) / 2), y, pCrest, pCrest)
        y = y + pCrest + 8
        rect('SPPassTag' .. t,   ix, y, iw, 16); y = y + 18
        rect('SPPassName' .. t,  ix, y, iw, 34); y = y + 36
        rect('SPPassPrice' .. t, ix, y, iw, 22); y = y + 24
        rect('SPPassInc' .. t,   ix, y, iw, 32); y = y + 34

        local buyY = pTop + pH - pBuyH - pBotPad
        local finBtnY = buyY - pFinH - 10
        local perksH = math.max(40, finBtnY - y - 8)
        rect('SPPassPerks' .. t,  ix + 4, y, iw - 8, perksH)
        rect('SPPassFinBtn' .. t, ix, finBtnY, iw, pFinH)
        local wsz = math.min(38, pFinH - 10)
        local isz = wsz - 6
        local wx = ix + 12
        local wy = finBtnY + math.floor((pFinH - wsz) / 2)
        rect('SPPassFinWell' .. t, wx, wy, wsz, wsz)
        rect('SPPassFinIcon' .. t, wx + 3, wy + 3, isz, isz)
        rect('SPPassFinTag' .. t,  wx + wsz + 10, finBtnY + 6, iw - 28 - wsz, 16)
        rect('SPPassFinTxt' .. t,  wx + wsz + 10, finBtnY + 24, iw - 28 - wsz, 18)
        rect('SPPassBuy' .. t,     ix, buyY, iw, pBuyH)
    end

    -- 7. View 4: Collection History (8 rows per page)
    rect('SPHistInfo', 4, 4, cW - 176, 22)
    rect('SPHistNext', cW - 34, 0, 34, 28)
    rect('SPHistPage', cW - 114, 4, 76, 20)
    rect('SPHistPrev', cW - 152, 0, 34, 28)
    rect('SPHistEmpty', 20, math.floor(cH * 0.42), cW - 40, 32)
    local hListY = 38
    local hAvail = math.max(160, cH - hListY)
    local hGap = 6
    local hRowH = math.floor((hAvail - hGap * 7) / 8)
    for i = 1, 8 do
        local hy = hListY + (i - 1) * (hRowH + hGap)
        rect('SPHistRow' .. i, 0, hy, cW, hRowH)
        local wsz = math.min(38, math.max(26, hRowH - 12))
        local isz = wsz - 6
        local wx = 20
        local wy = hy + math.floor((hRowH - wsz) / 2)
        rect('SPHistWell' .. i, wx, wy, wsz, wsz)
        rect('SPHistIcon' .. i, wx + 3, wy + 3, isz, isz)
        rect('SPHistName' .. i, wx + wsz + 12, hy + 6, cW - wsz - 216, 18)
        rect('SPHistSub' .. i,  wx + wsz + 12, hy + math.max(24, math.floor(hRowH * 0.52)), cW - wsz - 216, 16)
        rect('SPHistDate' .. i, cW - 178, hy + math.floor((hRowH - 18) / 2), 158, 18)
    end

    -- 8. Footer Status Bar (strictly below SPMainPanel on clean dark aurora backdrop!)
    local footY = mainY + mainH + footGap
    rect('SPStatus',   pad + 8, footY, math.floor(innerW * 0.62), 20)
    rect('SPDeadline', pad + math.floor(innerW * 0.62) + 8, footY, innerW - math.floor(innerW * 0.62) - 16, 20)

    -- 9. Inline Inspect / Box Contents & Confirmation Modal Overlay
    rect('SPModalShade', 0, 0, width, h)
    rect('SPModalScrim', 0, 0, width, h)
    local mW = math.min(width - 64, 700)
    local mH = math.min(h - 64, 560)
    local mX = math.floor((width - mW) / 2)
    local mY = math.floor((h - mH) / 2)
    rect('SPModalCard',   mX, mY, mW, mH)
    rect('SPModalKicker', mX + 26, mY + 18, mW - 88, 18)
    rect('SPModalTitle',  mX + 26, mY + 36, mW - 88, 38)
    rect('SPModalClose',  mX + mW - 48, mY + 18, 30, 30)

    rect('SPModalIconWell', mX + 26, mY + 82, 66, 66)
    rect('SPModalIcon',     mX + 31, mY + 87, 56, 56)
    rect('SPModalMeta',     mX + 104, mY + 84, mW - 130, 18)
    rect('SPModalDesc',     mX + 104, mY + 106, mW - 130, 56)

    local boxY = mY + 170
    rect('SPBoxHeader', mX + 26, boxY + 4, mW - 180, 20)
    rect('SPBoxNext',   mX + mW - 56, boxY, 30, 26)
    rect('SPBoxPage',   mX + mW - 122, boxY + 3, 62, 20)
    rect('SPBoxPrev',   mX + mW - 156, boxY, 30, 26)

    local boxGridY = boxY + 32
    local boxGridH = math.max(120, mH - 294)
    local bColW = math.floor((mW - 64) / 2)
    local bRowH = math.floor((boxGridH - 25) / 6)
    for i = 1, 12 do
        local col = (i - 1) % 2
        local row = math.floor((i - 1) / 2)
        local bx = mX + 26 + col * (bColW + 12)
        local by = boxGridY + row * (bRowH + 5)
        rect('SPBoxRow' .. i, bx, by, bColW, bRowH)
        local isz = math.min(28, math.max(20, bRowH - 8))
        rect('SPBoxIcon' .. i, bx + 8, by + math.floor((bRowH - isz) / 2), isz, isz)
        rect('SPBoxName' .. i, bx + isz + 14, by + math.floor((bRowH - 18) / 2), bColW - isz - 22, 18)
    end

    rect('SPModalNote',    mX + 26, mY + mH - 102, mW - 52, 24)
    rect('SPModalError',   mX + 26, mY + mH - 76, mW - 52, 20)
    rect('SPModalCancel',  mX + mW - 280, mY + mH - 52, 114, 34)
    rect('SPModalConfirm', mX + mW - 156, mY + mH - 52, 130, 34)

    if SP.state then SeasonPassNative_Render() end
end

local function setBarFill(barRect, fillName, ratio)
    if not barRect then return end
    local r = math.max(0, math.min(1, tonumber(ratio) or 0))
    if r <= 0 then
        show(fillName, false)
    else
        show(fillName, true)
        rect(fillName, barRect.x, barRect.y, math.max(4, math.floor(barRect.w * r)), barRect.h)
    end
end

local function renderModal()
    local m = SP.modal
    if not m then
        show('SPModalShade', false)
        SP.hoverMap['SPModalIconWell'] = nil
        for i = 1, 12 do SP.hoverMap['SPBoxRow' .. i] = nil end
        return
    end
    show('SPModalShade', true)
    settext('SPModalKicker', m.kicker or '')
    settext('SPModalTitle', m.title or '')
    setcolor('SPModalTitle', m.quality and SeasonPassTheme_GradeColor(m.quality) or SeasonPassTheme.GOLD)
    settext('SPModalMeta', m.meta or '')
    settext('SPModalDesc', m.desc or '')
    settext('SPModalNote', m.note or '')
    settext('SPModalError', m.error or '')
    show('SPModalError', m.error and #m.error > 0)

    local hasIcon = m.item and m.item > 0
    show('SPModalIconWell', hasIcon)
    if hasIcon then
        SeasonPassTheme_Well(W('SPModalIconWell'), m.quality)
        setIcon('SPModalIcon', m.item)
        SP.hoverMap['SPModalIconWell'] = m.item
    else
        show('SPModalIcon', false)
        SP.hoverMap['SPModalIconWell'] = nil
    end

    local items = m.boxItems or {}
    local total = #items
    local showBox = total > 0
    show('SPBoxHeader', showBox)
    local pages = math.max(1, math.ceil(total / 12))
    local page = math.max(1, math.min(pages, m.boxPage or 1))
    m.boxPage = page
    show('SPBoxPrev', showBox and pages > 1)
    show('SPBoxPage', showBox and pages > 1)
    show('SPBoxNext', showBox and pages > 1)
    if showBox then
        local modeLbl = m.boxMode == 'choice' and 'Selectable Box' or (m.boxMode == 'random' and 'Random Roll Pool' or 'Guaranteed Contents')
        settext('SPBoxHeader', string.format('%s  (%d %s)', modeLbl, total, total == 1 and 'item' or 'items'))
        settext('SPBoxPage', string.format('%d / %d', page, pages))
        enable('SPBoxPrev', page > 1)
        enable('SPBoxNext', page < pages)
    end
    local startIdx = (page - 1) * 12
    for i = 1, 12 do
        local entry = showBox and items[startIdx + i] or nil
        local rowName = 'SPBoxRow' .. i
        show(rowName, entry ~= nil)
        show('SPBoxIcon' .. i, entry ~= nil)
        show('SPBoxName' .. i, entry ~= nil)
        if entry then
            setIcon('SPBoxIcon' .. i, entry.item)
            local qty = (entry.min and entry.max and entry.min ~= entry.max)
                and string.format(' x%d-%d', entry.min, entry.max)
                or ((entry.max or 1) > 1 and (' x' .. tostring(entry.max)) or '')
            settext('SPBoxName' .. i, clipText((entry.name or 'Item') .. qty, 34))
            setcolor('SPBoxName' .. i, SeasonPassTheme_GradeColor(entry.quality))
            SP.hoverMap[rowName] = entry.item
        else
            SP.hoverMap[rowName] = nil
        end
    end

    settext('SPModalCancel', m.cancelText or 'Back')
    settext('SPModalConfirm', (SP.busy and m.confirmEnabled) and 'Working...' or (m.confirmText or 'Confirm'))
    show('SPModalConfirm', m.confirmText ~= nil)
    SeasonPassTheme_Button(W('SPModalConfirm'), m.confirmStyle or 'gold', false)
    enable('SPModalConfirm', m.confirmEnabled and not SP.busy)
end

function SeasonPassNative_Render()
    local st = SP.state
    SP.iconRequests = {}
    SP.hoverMap = {}
    SP.cellRewards = {}
    SP.finaleRewards = {}
    SP.historyRows = {}

    if not st or not st.season then
        settext('SPCharInfo', 'Connecting...')
        enable('SPRefresh', not SP.busy)
        enable('SPClaimAll', false)
        enable('SPUpgradeBtn', false)
        renderModal()
        flushIcons()
        flushTooltips()
        return
    end

    local s = st.season
    local tier = tonumber(st.tier) or 0
    local level = tonumber(st.level) or 0
    local xp = tonumber(st.xp) or 0
    local maxLvls = math.max(1, tonumber(s.levels) or 30)
    local xpPer = math.max(1, tonumber(s.xpPerLevel) or 1000)
    local premCost = tonumber(s.premiumKinah) or 15000000
    local advCost = tonumber(s.advancedKinah) or 35000000
    local advLvls = tonumber(s.advancedLevels) or 0
    local active = st.active == true
    local claimableNow = st.claimable == true
    local readyTotal = countClaimable()

    -- Header & Hero
    settext('SPBrand', string.upper(tostring(s.serverName or 'AETHERFALL')) .. '  |  ' .. string.upper(tostring(s.name or 'SOLORIUS STARLIGHT')))
    settext('SPCharInfo', string.format('%s  |  %s Kinah', tostring(st.character or ''), formatNum(st.kinah)))
    enable('SPRefresh', not SP.busy)

    settext('SPHeroKicker', string.format('%s  |  %s', string.upper(tostring(s.serverName or 'AETHERFALL')),
        active and 'SOLORIUS WINTER FESTIVAL' or (claimableNow and 'CLAIM GRACE PERIOD' or 'SEASON CLOSED')))
    settext('SPHeroTitle', tostring(s.name or 'Solorius Starlight'))
    settext('SPHeroSub', tostring(s.subtitle or ''))
    local dateLine = active
        and string.format('%s - %s  |  %s left  |  Claims until %s', formatDate(st.starts), formatDate(st.ends), formatCountdown(st.ends, st.now), formatDate(st.claimsEnd))
        or (claimableNow
            and string.format('Season ended %s  |  Claim earned rewards for %s (until %s)', formatDate(st.ends), formatCountdown(st.claimsEnd, st.now), formatDate(st.claimsEnd))
            or string.format('Season closed (%s - %s)', formatDate(st.starts), formatDate(st.ends)))
    settext('SPHeroDates', dateLine)

    local perkLine
    if tier == 0 then
        perkLine = 'Earn every level through Daily, Weekly & Season missions. Optional Kinah passes add Tracks 2-3 & Seasonal Boons.'
    elseif tier == 1 then
        perkLine = 'Active Boon: Shugo Trade Charter (+30% All XP, +5% Market Return). Upgrade to Advanced for Track 3 & +20% Drop Rate.'
    else
        perkLine = 'Active Boons: Shugo Trade Charter (+30% XP, +5% Market) & Grace of the Tower (+20% Drop, +20,000 Warehouse).'
    end
    settext('SPHeroPerks', perkLine)

    -- Level & XP Medallion Card
    SeasonPassTheme_Image(W('SPLevelCrest'), 0, TRACK_CRESTS[tier] or 'crest_free')
    settext('SPLevelCap', 'SEASON LEVEL')
    settext('SPLevelNum', string.format('%d / %d', level, maxLvls))
    settext('SPTierBadge', TRACK_NAMES[tier] or 'Free Pass')
    setcolor('SPTierBadge', tier == 2 and SeasonPassTheme.GOLD or (tier == 1 and SeasonPassTheme.GREEN or SeasonPassTheme.ICE))

    if level >= maxLvls then
        settext('SPXpText', string.format('MAX LEVEL (%s XP)', formatNum(xp)))
        settext('SPPctText', '100%')
        setBarFill(SP.xpBarRect, 'SPXpFill', 1)
        settext('SPNextRew', 'All 30 Solorius levels completed!')
    else
        local inLevel = xp % xpPer
        local pct = math.floor((inLevel * 100) / xpPer)
        settext('SPXpText', string.format('%s / %s XP', formatNum(inLevel), formatNum(xpPer)))
        settext('SPPctText', pct .. '%')
        setBarFill(SP.xpBarRect, 'SPXpFill', inLevel / xpPer)
        local nextR = findReward(level + 1, tier) or findReward(level + 1, 0)
        settext('SPNextRew', nextR and string.format('Next Lv.%d: %s', level + 1, clipText(displayItemName(nextR.name), 26)) or '')
    end

    if not active then
        settext('SPUpgradeBtn', 'Season Ended')
        SeasonPassTheme_Button(W('SPUpgradeBtn'), 'default', false)
        enable('SPUpgradeBtn', false)
    elseif tier == 0 then
        settext('SPUpgradeBtn', 'Unlock Pass')
        SeasonPassTheme_Button(W('SPUpgradeBtn'), 'emerald', false)
        enable('SPUpgradeBtn', not SP.busy)
    elseif tier == 1 then
        settext('SPUpgradeBtn', 'Upgrade Pass')
        SeasonPassTheme_Button(W('SPUpgradeBtn'), 'gold', false)
        enable('SPUpgradeBtn', not SP.busy)
    else
        settext('SPUpgradeBtn', 'All Tracks Owned')
        SeasonPassTheme_Button(W('SPUpgradeBtn'), 'default', false)
        enable('SPUpgradeBtn', false)
    end

    -- Navigation Tabs + Claim All
    local mDone, mTotal = missionTotals('ALL')
    local histCount = st.history and #st.history or 0
    local tabMeta = {
        { id = 'rewards',  label = readyTotal > 0 and string.format('Rewards (%d)', readyTotal) or 'Rewards' },
        { id = 'missions', label = string.format('Missions (%d/%d)', mDone, mTotal) },
        { id = 'passes',   label = 'Unlock Pass' },
        { id = 'history',  label = histCount > 0 and string.format('Collection (%d)', histCount) or 'Collection' },
    }
    for i, t in ipairs(tabMeta) do
        local sel = SP.view == t.id
        settext('SPTab' .. i, t.label)
        SeasonPassTheme_Button(W('SPTab' .. i), 'tab', sel)
        setcolor('SPTab' .. i, sel and SeasonPassTheme.GOLD or SeasonPassTheme.TEXT)
    end
    if readyTotal > 0 then
        settext('SPClaimAll', string.format('Claim Available (%d)', readyTotal))
        SeasonPassTheme_Button(W('SPClaimAll'), 'gold', false)
        enable('SPClaimAll', not SP.busy)
    else
        settext('SPClaimAll', 'No Rewards Ready')
        SeasonPassTheme_Button(W('SPClaimAll'), 'default', false)
        enable('SPClaimAll', false)
    end

    -- View container visibility
    show('SPRewardsView',  SP.view == 'rewards')
    show('SPMissionsView', SP.view == 'missions')
    show('SPPassesView',   SP.view == 'passes')
    show('SPHistoryView',  SP.view == 'history')

    -- View 1: Rewards
    if SP.view == 'rewards' then
        local totalChaps = math.max(1, math.ceil(maxLvls / 5))
        SP.chapter = math.max(1, math.min(totalChaps, SP.chapter))
        local startLvl = (SP.chapter - 1) * 5 + 1
        local endLvl = math.min(maxLvls, startLvl + 4)

        for i = 1, 6 do
            local cStart = (i - 1) * 5 + 1
            local cEnd = math.min(maxLvls, cStart + 4)
            local vis = cStart <= maxLvls
            show('SPChap' .. i, vis)
            if vis then
                local rdy = countClaimable(cStart, cEnd)
                settext('SPChap' .. i, string.format('%d-%d%s', cStart, cEnd, rdy > 0 and ' *' or ''))
                SeasonPassTheme_Button(W('SPChap' .. i), 'default', SP.chapter == i)
                setcolor('SPChap' .. i, SP.chapter == i and SeasonPassTheme.GOLD or (rdy > 0 and SeasonPassTheme.ICE or SeasonPassTheme.TEXT))
            end
        end
        settext('SPPageLbl', string.format('Levels %d - %d', startLvl, endLvl))
        enable('SPPrevPage', SP.chapter > 1)
        enable('SPNextPage', SP.chapter < totalChaps)

        local trackSubs = {
            [0] = 'Included for all',
            [1] = tier >= 1 and 'Unlocked (+30% XP)' or formatCompactKinah(premCost),
            [2] = tier >= 2 and 'Unlocked (+20% Drop)' or formatCompactKinah(tier == 1 and math.max(1, advCost - premCost) or advCost),
        }
        for row = 1, 3 do
            settext('SPTrackName' .. row, TRACK_NAMES[row - 1])
            settext('SPTrackSub' .. row, trackSubs[row - 1])
            setcolor('SPTrackSub' .. row, (row - 1) <= tier and SeasonPassTheme.GREEN or SeasonPassTheme.GOLD)
        end

        -- Connected Level Progression Rail
        for col = 1, 5 do
            local lvl = startLvl + col - 1
            local exists = lvl <= maxLvls
            local isMile = (lvl % 5 == 0)
            show('SPLvlHdr' .. col, exists)
            show('SPLvlTxt' .. col, exists)
            if col < 5 then
                local nextExists = (lvl + 1) <= maxLvls
                show('SPRailLine' .. col, exists and nextExists)
                if exists and nextExists then
                    SeasonPassTheme_Image(W('SPRailLine' .. col), 0, level >= (lvl + 1) and 'rail_line_lit' or 'rail_line_dim')
                end
            end
            if exists then
                local hdrImg
                if lvl == level then hdrImg = 'lvl_current'
                elseif isMile then hdrImg = 'lvl_milestone'
                elseif lvl < level then hdrImg = 'lvl_reached'
                else hdrImg = 'lvl_future' end
                SeasonPassTheme_Image(W('SPLvlHdr' .. col), 0, hdrImg)
                local txt = lvl == level and ('LEVEL ' .. lvl .. '  [NOW]')
                    or (isMile and ('MILESTONE LV.' .. lvl) or ('LEVEL ' .. lvl))
                settext('SPLvlTxt' .. col, txt)
                setcolor('SPLvlTxt' .. col, (lvl == level or isMile) and SeasonPassTheme.GOLD or (lvl < level and SeasonPassTheme.GREEN or SeasonPassTheme.TEXT))
            end
        end

        -- 15 Painted Reward Cards
        for row = 1, 3 do
            local trk = row - 1
            for col = 1, 5 do
                local idx = (row - 1) * 5 + col
                local lvl = startLvl + col - 1
                local isMile = (lvl % 5 == 0)
                local r = lvl <= maxLvls and findReward(lvl, trk) or nil
                local hasQty = r ~= nil and (tonumber(r.quantity) or 1) > 1
                show('SPCell' .. idx, r ~= nil)
                show('SPCellWell' .. idx, r ~= nil)
                show('SPCellQtyBg' .. idx, hasQty)
                show('SPCellQty' .. idx, hasQty)
                show('SPCellName' .. idx, r ~= nil)
                show('SPCellState' .. idx, r ~= nil)
                if r then
                    SP.cellRewards[idx] = r
                    SP.hoverMap['SPCell' .. idx] = r.item
                    SeasonPassTheme_Well(W('SPCellWell' .. idx), r.quality)
                    setIcon('SPCellIcon' .. idx, r.item)
                    if hasQty then settext('SPCellQty' .. idx, 'x' .. tostring(r.quantity)) end
                    settext('SPCellName' .. idx, clipText(displayItemName(r.name), 38))
                    setcolor('SPCellName' .. idx, r.claimed and SeasonPassTheme.MUTED or SeasonPassTheme_GradeColor(r.quality))

                    local kind = trk == 0 and 'free' or (trk == 1 and 'premium' or 'advanced')
                    local stateTxt, stateCol
                    if r.claimed then
                        kind = 'claimed'
                        stateTxt, stateCol = 'Claimed', SeasonPassTheme.GREEN
                        SeasonPassTheme_Image(W('SPCellSeal' .. idx), 0, 'seal_claimed')
                        show('SPCellSeal' .. idx, true)
                    elseif r.available then
                        kind = 'ready'
                        stateTxt, stateCol = 'CLICK TO CLAIM', SeasonPassTheme.GOLD
                        show('SPCellSeal' .. idx, false)
                    elseif r.needsClass and level >= lvl and tier >= trk then
                        stateTxt, stateCol = 'Ascend First', SeasonPassTheme.CRIMSON
                        show('SPCellSeal' .. idx, false)
                    elseif trk > tier then
                        if isMile then kind = 'milestone' end
                        stateTxt, stateCol = TRACK_SHORT[trk] .. ' Track', SeasonPassTheme.MUTED
                        SeasonPassTheme_Image(W('SPCellSeal' .. idx), 0, 'seal_locked')
                        show('SPCellSeal' .. idx, true)
                    else
                        if isMile then kind = 'milestone' end
                        stateTxt, stateCol = 'Reach Level ' .. lvl, SeasonPassTheme.MUTED
                        show('SPCellSeal' .. idx, false)
                    end
                    SeasonPassTheme_Card(W('SPCell' .. idx), kind)
                    settext('SPCellState' .. idx, stateTxt)
                    setcolor('SPCellState' .. idx, stateCol)
                else
                    show('SPCellIcon' .. idx, false)
                    show('SPCellSeal' .. idx, false)
                end
            end
        end

        -- Grand Solorius Finale Showcase Strip
        settext('SPFinTitle', string.format('GRAND SOLORIUS FINALE  |  LEVEL %d', maxLvls))
        settext('SPFinHint', 'Hover any icon for full stats  |  Click any card to inspect or claim')
        for t = 1, 3 do
            local r = findReward(maxLvls, t - 1)
            SP.finaleRewards[t] = r
            if r then
                SP.hoverMap['SPFinBtn' .. t] = r.item
                SeasonPassTheme_Well(W('SPFinWell' .. t), r.quality)
                setIcon('SPFinIcon' .. t, r.item)
                settext('SPFinTag' .. t, string.format('%s LV.%d%s', string.upper(TRACK_SHORT[t - 1]), maxLvls,
                    r.claimed and '  |  CLAIMED' or (r.available and '  |  READY!' or '')))
                settext('SPFinName' .. t, clipText(displayItemName(r.name) .. ((r.quantity or 1) > 1 and (' x' .. r.quantity) or ''), 34))
                setcolor('SPFinName' .. t, SeasonPassTheme_GradeColor(r.quality))
                SeasonPassTheme_Card(W('SPFinBtn' .. t), r.claimed and 'fin_claimed' or (r.available and 'fin_ready' or (t == 2 and 'fin_premium' or t == 3 and 'fin_advanced' or 'fin_free')))
            end
        end
    end

    -- View 2: Missions
    if SP.view == 'missions' then
        local cads = { { 'DAILY', 'Daily Missions' }, { 'WEEKLY', 'Weekly Missions' }, { 'SEASON', 'Season Milestones' } }
        for i, c in ipairs(cads) do
            local done, tot, cxp = missionTotals(c[1])
            settext('SPMSumTitle' .. i, c[2])
            settext('SPMSumVal' .. i, string.format('%d/%d (%s XP)', done, tot, formatNum(cxp)))
            setBarFill(SP.mSumBars and SP.mSumBars[i], 'SPMSumBarFill' .. i, tot > 0 and (done / tot) or 0)
        end
        for i, f in ipairs(CADENCE_FILTERS) do
            local sel = SP.missionFilter == f
            SeasonPassTheme_Button(W('SPMFilter' .. i), 'default', sel)
            setcolor('SPMFilter' .. i, sel and SeasonPassTheme.GOLD or SeasonPassTheme.TEXT)
        end
        local list = filteredMissions()
        local pages = math.max(1, math.ceil(#list / 6))
        SP.missionPage = math.max(1, math.min(pages, SP.missionPage))
        settext('SPMPage', string.format('%d / %d', SP.missionPage, pages))
        enable('SPMPrev', SP.missionPage > 1)
        enable('SPMNext', SP.missionPage < pages)
        local resetSample = list[1] and list[1].reset
        settext('SPMReset', resetSample and ('Next reset: ' .. formatCountdown(resetSample, st.now)) or '')
        settext('SPMNote', 'Daily reset at midnight; weekly reset on Monday. Every level is earned through play.')

        local startIdx = (SP.missionPage - 1) * 6
        for i = 1, 6 do
            local m = list[startIdx + i]
            local vis = m ~= nil
            for _, p in ipairs({'SPMRowBg','SPMRowTitle','SPMRowDesc','SPMRowBarBg','SPMRowBarFill','SPMRowXp','SPMRowProg','SPMRowState'}) do
                show(p .. i, vis)
            end
            if vis then
                local prog = tonumber(m.progress) or 0
                local tgt = math.max(1, tonumber(m.target) or 1)
                SeasonPassTheme_Image(W('SPMRowBg' .. i), 0, m.complete and 'mission_done' or 'mission_row')
                settext('SPMRowTitle' .. i, string.format('[%s] %s', tostring(m.cadence or ''), tostring(m.name or '')))
                settext('SPMRowDesc' .. i, tostring(m.description or ''))
                settext('SPMRowXp' .. i, '+' .. formatNum(m.xp) .. ' XP')
                settext('SPMRowProg' .. i, string.format('%s / %s', formatNum(prog), formatNum(tgt)))
                settext('SPMRowState' .. i, m.complete and 'COMPLETED' or 'In Progress')
                setcolor('SPMRowState' .. i, m.complete and SeasonPassTheme.GREEN or SeasonPassTheme.MUTED)
                setBarFill(SP.mRowBars and SP.mRowBars[i], 'SPMRowBarFill' .. i, prog / tgt)
            end
        end
    end

    -- View 3: Unlock Pass (dynamic advLvls copy — zero instant-level promises when advLvls == 0!)
    if SP.view == 'passes' then
        local advDiff = tier == 1 and math.max(1, advCost - premCost) or advCost
        settext('SPPassHead', 'Character-owned seasonal access purchased with Inventory Kinah. Keep all earned XP and claim retroactively.')

        local advTag = tier >= 2 and 'FULL ACCESS OWNED'
            or (advLvls > 0 and ('ROYAL WINTER TIER  |  +' .. advLvls .. ' LVLS') or 'ROYAL WINTER TIER')
        local advInc = advLvls > 0
            and string.format('All %d Rewards + %d Bonus Levels', maxLvls * 3, advLvls)
            or string.format('All %d Seasonal Rewards (Tracks 1-3)', maxLvls * 3)
        local advPerks = advLvls > 0
            and string.format('- Unlocks both Premium & Advanced tracks\n- Grants +%d Season Levels (+%s XP)\n- Shugo Trade Charter: +30%% XP & +5%% Market\n- Grace of the Tower: +20%% Drop & +20k Warehouse\n- Earlier earned rewards unlock immediately', advLvls, formatNum(advLvls * xpPer))
            or '- Unlocks both Premium & Advanced tracks\n- Shugo Trade Charter: +30% All XP & +5% Market\n- Grace of the Tower: +20% Drop & +20k Warehouse\n- Every level earned strictly through gameplay\n- Earlier earned rewards unlock immediately'

        local cards = {
            {
                tag = 'INCLUDED WITH SEASON',
                name = 'Free Pass',
                price = 'Included',
                inc = string.format('%d Free Solorius Rewards', maxLvls),
                perks = '- Active automatically for every character\n- Festive hats, emote, candies & home set\n- Alpha to Delta stones, coins & Blood Marks\n- Earn XP from Daily, Weekly & Season play\n- Upgrade any time and keep all earned XP',
                buyText = tier == 0 and 'Active Pass' or 'Included',
                buyStyle = 'default',
                buyEnabled = false,
            },
            {
                tag = tier == 1 and 'CURRENT PASS' or 'EVERGREEN CHARTER',
                name = 'Premium Pass',
                price = tier >= 1 and 'Owned' or (formatNum(premCost) .. ' Kinah'),
                inc = string.format('%d Premium + %d Free Rewards', maxLvls, maxLvls),
                perks = '- Unlocks all 30 Premium Track rewards\n- Shugo Trade Charter: +30% All XP (all season)\n- +5% Central Market net return all season\n- Boarding outfit, Snowy Radama, Aether Palette\n- Earlier earned Premium rewards unlock at once',
                buyText = tier >= 1 and 'Owned' or (active and ('Unlock  |  ' .. formatCompactKinah(premCost)) or 'Season Ended'),
                buyStyle = tier >= 1 and 'default' or 'emerald',
                buyEnabled = active and tier == 0 and not SP.busy,
            },
            {
                tag = advTag,
                name = 'Advanced Pass',
                price = tier >= 2 and 'Owned' or (formatNum(advDiff) .. ' Kinah' .. (tier == 1 and ' (Upgrade)' or '')),
                inc = advInc,
                perks = advPerks,
                buyText = tier >= 2 and 'Owned' or (active and ((tier == 1 and 'Upgrade  |  ' or 'Unlock  |  ') .. formatCompactKinah(advDiff)) or 'Season Ended'),
                buyStyle = tier >= 2 and 'default' or 'gold',
                buyEnabled = active and tier < 2 and not SP.busy,
            },
        }
        for t = 1, 3 do
            local c = cards[t]
            settext('SPPassTag' .. t, c.tag)
            settext('SPPassName' .. t, c.name)
            settext('SPPassPrice' .. t, c.price)
            settext('SPPassInc' .. t, c.inc)
            settext('SPPassPerks' .. t, c.perks)
            settext('SPPassBuy' .. t, c.buyText)
            SeasonPassTheme_Button(W('SPPassBuy' .. t), c.buyStyle, false)
            enable('SPPassBuy' .. t, c.buyEnabled)

            local fin = findReward(maxLvls, t - 1)
            SP.finaleRewards[t] = fin
            if fin then
                SP.hoverMap['SPPassFinBtn' .. t] = fin.item
                SeasonPassTheme_Well(W('SPPassFinWell' .. t), fin.quality)
                setIcon('SPPassFinIcon' .. t, fin.item)
                settext('SPPassFinTag' .. t, string.format('LEVEL %d GRAND FINALE', maxLvls))
                settext('SPPassFinTxt' .. t, clipText(displayItemName(fin.name) .. ((fin.quantity or 1) > 1 and (' x' .. fin.quantity) or ''), 28))
                setcolor('SPPassFinTxt' .. t, SeasonPassTheme_GradeColor(fin.quality))
            end
        end
    end

    -- View 4: Collection History
    if SP.view == 'history' then
        local hist = st.history or {}
        local total = #hist
        show('SPHistEmpty', total == 0)
        settext('SPHistEmpty', 'No rewards claimed yet. Claim an earned reward and its delivery will appear here.')
        local pages = math.max(1, math.ceil(total / 8))
        SP.historyPage = math.max(1, math.min(pages, SP.historyPage))
        settext('SPHistInfo', string.format('Claimed rewards delivered to Black Cloud mail (%d total)', total))
        settext('SPHistPage', string.format('%d / %d', SP.historyPage, pages))
        enable('SPHistPrev', SP.historyPage > 1)
        enable('SPHistNext', SP.historyPage < pages)
        local startIdx = (SP.historyPage - 1) * 8
        for i = 1, 8 do
            local row = hist[startIdx + i]
            local vis = row ~= nil
            show('SPHistRow' .. i, vis)
            show('SPHistWell' .. i, vis)
            show('SPHistName' .. i, vis)
            show('SPHistSub' .. i, vis)
            show('SPHistDate' .. i, vis)
            if vis then
                local itemId = tonumber(row.item_id) or 0
                local rLv = tonumber(row.reward_level) or 0
                local rTrk = tonumber(row.track) or 0
                local ref = findReward(rLv, rTrk)
                SP.historyRows[i] = ref
                SP.hoverMap['SPHistRow' .. i] = itemId
                SeasonPassTheme_Well(W('SPHistWell' .. i), ref and ref.quality or nil)
                setIcon('SPHistIcon' .. i, itemId)
                local nm = ref and ref.name or ('Item #' .. itemId)
                local qty = tonumber(row.quantity) or 1
                settext('SPHistName' .. i, nm .. (qty > 1 and (' x' .. qty) or ''))
                setcolor('SPHistName' .. i, SeasonPassTheme_GradeColor(ref and ref.quality or nil))
                settext('SPHistSub' .. i, string.format('Level %d  |  %s Track  |  Black Cloud Mail', rLv, TRACK_SHORT[rTrk] or 'Pass'))
                settext('SPHistDate' .. i, formatDateTime(row.claimed_at))
            else
                show('SPHistIcon' .. i, false)
            end
        end
    end

    -- Footer
    local footerRight = active
        and string.format('%s is active  |  Season ends %s', TRACK_NAMES[tier] or 'Free Pass', formatDate(st.ends))
        or (claimableNow
            and string.format('%s  |  Claims close %s', TRACK_NAMES[tier] or 'Free Pass', formatDate(st.claimsEnd))
            or string.format('%s  |  Season closed', TRACK_NAMES[tier] or 'Free Pass'))
    settext('SPDeadline', footerRight)
    if not SP.busy then
        if st.notice and #st.notice > 0 then
            setStatus(st.notice, false)
        else
            setStatus(readyTotal > 0
                and string.format('%d reward%s ready to claim to Black Cloud mail.', readyTotal, readyTotal == 1 and '' or 's')
                or 'Hover any reward for full native item stats. Click any card to inspect contents or claim.', false)
        end
    end

    renderModal()
    flushIcons()
    flushTooltips()
end

local function openRewardModal(r)
    if not r or not SP.state then return end
    local st = SP.state
    local tier = tonumber(st.tier) or 0
    local box = getBox(r)
    local qty = tonumber(r.quantity) or 1
    local metaParts = {}
    if r.quality and #tostring(r.quality) > 0 then
        local q = string.upper(tostring(r.quality))
        metaParts[#metaParts + 1] = q:sub(1, 1) .. q:sub(2):lower() .. ' Grade'
    end
    if (tonumber(r.requiredLevel) or 0) > 1 then metaParts[#metaParts + 1] = 'Usable at Lv.' .. tostring(r.requiredLevel) end
    if r.claimed then metaParts[#metaParts + 1] = 'Delivered to Black Cloud mail'
    elseif r.available then metaParts[#metaParts + 1] = 'Ready to claim'
    elseif r.needsClass then metaParts[#metaParts + 1] = 'Ascend to choose your class stigma'
    elseif r.track > tier then metaParts[#metaParts + 1] = 'Requires ' .. (TRACK_NAMES[r.track] or 'Pass')
    else metaParts[#metaParts + 1] = 'Reach Season Level ' .. tostring(r.level) end

    local confirmText, confirmStyle, confirmEnabled, onConfirm
    if r.available then
        confirmText, confirmStyle, confirmEnabled = 'Claim to Mail', 'gold', true
        onConfirm = function()
            if not SP.state or not SP.state.request then return end
            sendRequest(true, { action = 'claim', level = r.level, track = r.track, request = SP.state.request }, false)
        end
    elseif not r.claimed and r.track > tier and st.active then
        confirmText, confirmStyle, confirmEnabled = 'Unlock Pass', r.track == 1 and 'emerald' or 'gold', true
        onConfirm = function()
            SP.modal = nil
            SP.view = 'passes'
            SeasonPassNative_Render()
        end
    elseif r.claimed then
        confirmText, confirmStyle, confirmEnabled = 'Claimed', 'default', false
    else
        confirmText, confirmStyle, confirmEnabled = 'Locked', 'default', false
    end

    SP.modal = {
        kind = 'inspect',
        kicker = string.format('LEVEL %d  |  %s TRACK', r.level, string.upper(TRACK_SHORT[r.track] or 'PASS')),
        title = r.name .. (qty > 1 and (' x' .. qty) or ''),
        item = r.item,
        quality = r.quality,
        meta = table.concat(metaParts, '  |  '),
        desc = r.description or '',
        boxMode = box and box.mode or 'contents',
        boxItems = box and box.items or {},
        boxPage = 1,
        note = r.available and 'Delivered immediately to Black Cloud Express Mail.' or 'Hover the item or any box content for full native Aion tooltips.',
        cancelText = 'Close',
        confirmText = confirmText,
        confirmStyle = confirmStyle,
        confirmEnabled = confirmEnabled,
        onConfirm = onConfirm,
    }
    SeasonPassNative_Render()
end

local function openClaimAllModal()
    local ready = countClaimable()
    if ready <= 0 or not SP.state then return end
    SP.modal = {
        kind = 'claimAll',
        kicker = 'BLACK CLOUD EXPRESS DELIVERY',
        title = string.format('Claim All %d Ready Reward%s', ready, ready == 1 and '' or 's'),
        meta = string.format('Character: %s', tostring(SP.state.character or '')),
        desc = string.format('Send all %d unlocked and unclaimed Solorius Season Pass reward%s to your Black Cloud mailbox now.', ready, ready == 1 and '' or 's'),
        note = 'Requires at least ' .. tostring(ready) .. ' free mailbox letter slots.',
        cancelText = 'Back',
        confirmText = 'Claim All',
        confirmStyle = 'gold',
        confirmEnabled = true,
        onConfirm = function()
            if not SP.state or not SP.state.request then return end
            sendRequest(true, { action = 'claimAll', request = SP.state.request }, false)
        end,
    }
    SeasonPassNative_Render()
end

local function openPurchaseModal(targetTier)
    if not SP.state or not SP.state.season then return end
    local st = SP.state
    local s = st.season
    local tier = tonumber(st.tier) or 0
    if not st.active or targetTier <= tier then return end
    local premCost = tonumber(s.premiumKinah) or 15000000
    local advCost = tonumber(s.advancedKinah) or 35000000
    local cost = (targetTier == 2 and advCost or premCost) - (tier == 1 and premCost or 0)
    local kinah = tonumber(st.kinah) or 0
    local canAfford = kinah >= cost
    local advLvls = tonumber(s.advancedLevels) or 0

    local desc
    if targetTier == 2 then
        if advLvls > 0 then
            desc = string.format('Unlocks all Premium & Advanced rewards plus Shugo Trade Charter & Grace of the Tower for %s and grants +%d Season Levels.', tostring(st.character or 'this character'), advLvls)
        else
            desc = string.format('Unlocks all Premium & Advanced rewards plus Shugo Trade Charter (+30%% XP, +5%% Market) & Grace of the Tower (+20%% Drop, +20,000 Warehouse) for %s. Every level is earned through play; earlier earned rewards unlock at once.', tostring(st.character or 'this character'))
        end
    else
        desc = string.format('Unlocks all 30 Premium Track rewards plus Shugo Trade Charter (+30%% All XP & +5%% Central Market return) for %s. Earlier earned Premium rewards become immediately claimable.', tostring(st.character or 'this character'))
    end

    SP.modal = {
        kind = 'purchase',
        kicker = 'CONFIRM KINAH UNLOCK',
        title = targetTier == 2 and (tier == 1 and 'Upgrade to Advanced Pass' or 'Unlock Advanced Pass') or 'Unlock Premium Pass',
        meta = string.format('Cost: %s Kinah  |  Your Inventory: %s Kinah', formatNum(cost), formatNum(kinah)),
        desc = desc,
        note = canAfford
            and string.format('Remaining Inventory Kinah after unlock: %s Kinah', formatNum(kinah - cost))
            or 'Earn more Kinah in your character Inventory to complete this unlock.',
        error = (not canAfford) and string.format('Need %s more Kinah in your character Inventory.', formatNum(cost - kinah)) or nil,
        cancelText = 'Back',
        confirmText = 'Pay ' .. formatCompactKinah(cost),
        confirmStyle = targetTier == 2 and 'gold' or 'emerald',
        confirmEnabled = canAfford,
        onConfirm = function()
            if not SP.state or not SP.state.request then return end
            sendRequest(true, { action = 'purchase', tier = targetTier, request = SP.state.request }, false)
        end,
    }
    SeasonPassNative_Render()
end

function SeasonPassNative_CloseModal()
    SP.modal = nil
    SeasonPassNative_Render()
end

function SeasonPassNative_Close()
    g_AddonName = 'RelicCalc'
    SP.opened = false
    SP.modal = nil
    SP.lastTooltipPayload = nil
    if _G.PrivateSeasonPass then PrivateSeasonPass:Hide() end
    if AFDialog_Closed then AFDialog_Closed('PrivateSeasonPass') end
end
function SeasonPassNative_ResetDialog()
    SP.opened = false; SP.modal = nil; SP.busy = false; SP.pending = nil
    SP.iconPaths = {}; SP.lastIconPayload = nil; SP.lastTooltipPayload = nil; SP.pendingOpen = nil
    SP.width = nil; SP.height = nil; SP.scale = nil
end

local function handleResponse(seq, body)
    if not SP.pending or SP.pending.seq ~= seq then return end
    local wasPost = SP.pending.post
    local wasSilent = SP.pending.silent
    SP.pending = nil
    SP.busy = false

    local ok, data = pcall(WardrobeJSON.decode, body)
    if not ok or type(data) ~= 'table' then
        SP.retryAt = (SP.clock or 0) + 5.0
        if not wasSilent then
            if SP.modal then SP.modal.error = 'Received an unreadable Season Pass response. Click Refresh.' end
            setStatus('Season Pass response could not be parsed. Click Refresh.', true)
            SeasonPassNative_Render()
        end
        return
    end
    if data.error then
        SP.retryAt = (SP.clock or 0) + 5.0
        if SP.modal and wasPost then
            SP.modal.error = tostring(data.error)
            SeasonPassNative_Render()
        elseif not wasSilent then
            setStatus(tostring(data.error), true)
            SeasonPassNative_Render()
        end
        return
    end
    SP.retryAt = 0
    SP.state = data
    SP.lastSyncClock = SP.clock
    if wasPost then SP.modal = nil end
    if not SP.initialChapterSet and data.level then
        SP.initialChapterSet = true
        local lvl = math.max(1, tonumber(data.level) or 1)
        SP.chapter = math.max(1, math.min(math.ceil((data.season and data.season.levels or 30) / 5), math.ceil(lvl / 5)))
    end
    if PrivateSeasonPass:IsVisible() == 1 then
        SeasonPassNative_Render()
    end
end

local function receiveChunk(packet)
    local nl = packet:find('\n', 1, true)
    if not nl then return end
    local header = packet:sub(1, nl - 1)
    local seq, offset, done = header:match('^(%d+)|(%d+)|([01])$')
    seq, offset = tonumber(seq), tonumber(offset)
    if not seq or not offset or not SP.pending then return end
    local payload = packet:sub(nl + 1)
    if seq == 0 and done == '1' then
        local wasSilent = SP.pending.silent
        SP.pending = nil
        SP.busy = false
        SP.retryAt = (SP.clock or 0) + 5.0
        local ok, data = pcall(WardrobeJSON.decode, payload)
        local msg = (ok and type(data) == 'table' and data.error) and tostring(data.error) or 'Invalid Season Pass request.'
        if not wasSilent then
            if SP.modal then SP.modal.error = msg end
            setStatus(msg, true)
            SeasonPassNative_Render()
        end
        return
    end
    if SP.pending.seq ~= seq then return end
    if offset == SP.pending.expected then
        SP.pending.chunks[#SP.pending.chunks + 1] = payload
        SP.pending.expected = offset + #payload
        if done == '1' then
            handleResponse(seq, table.concat(SP.pending.chunks))
        end
    end
end

function SeasonPassNative_Click(name)
    g_AddonName = 'RelicCalc'
    if name == 'SPCloseBtn' then SeasonPassNative_Close(); return end
    if name == 'SPModalClose' or name == 'SPModalCancel' then SeasonPassNative_CloseModal(); return end
    if name == 'SPBoxPrev' and SP.modal then SP.modal.boxPage = math.max(1, (SP.modal.boxPage or 1) - 1); renderModal(); flushIcons(); flushTooltips(); return end
    if name == 'SPBoxNext' and SP.modal then SP.modal.boxPage = (SP.modal.boxPage or 1) + 1; renderModal(); flushIcons(); flushTooltips(); return end
    if SP.busy then return end
    if name == 'SPRefresh' then
        if SP.pending then
            setStatus('Syncing Season Pass, please try again in a moment.', false)
            return
        end
        SP.retryAt = 0
        sendRequest(false, {}, false)
        return
    end
    if name == 'SPUpgradeBtn' then
        SP.view = 'passes'; SeasonPassNative_Render(); return
    end
    if name == 'SPClaimAll' then openClaimAllModal(); return end

    local tab = tonumber(name:match('^SPTab(%d+)$'))
    if tab then
        local views = { 'rewards', 'missions', 'passes', 'history' }
        SP.view = views[tab] or 'rewards'
        SeasonPassNative_Render()
        return
    end

    local chap = tonumber(name:match('^SPChap(%d+)$'))
    if chap then SP.chapter = chap; SeasonPassNative_Render(); return end
    if name == 'SPMyLevel' then
        local lvl = math.max(1, tonumber(SP.state and SP.state.level) or 1)
        SP.chapter = math.max(1, math.ceil(lvl / 5))
        SeasonPassNative_Render()
        return
    end
    if name == 'SPPrevPage' then SP.chapter = math.max(1, SP.chapter - 1); SeasonPassNative_Render(); return end
    if name == 'SPNextPage' then SP.chapter = SP.chapter + 1; SeasonPassNative_Render(); return end

    local cell = tonumber(name:match('^SPCell(%d+)$'))
    if cell and SP.cellRewards[cell] then openRewardModal(SP.cellRewards[cell]); return end

    local fin = tonumber(name:match('^SPFinBtn(%d+)$')) or tonumber(name:match('^SPPassFinBtn(%d+)$'))
    if fin and SP.finaleRewards[fin] then openRewardModal(SP.finaleRewards[fin]); return end

    local buy = tonumber(name:match('^SPPassBuy(%d+)$'))
    if buy and buy >= 2 then openPurchaseModal(buy - 1); return end

    local mf = tonumber(name:match('^SPMFilter(%d+)$'))
    if mf and CADENCE_FILTERS[mf] then
        SP.missionFilter = CADENCE_FILTERS[mf]; SP.missionPage = 1; SeasonPassNative_Render(); return
    end
    if name == 'SPMPrev' then SP.missionPage = math.max(1, SP.missionPage - 1); SeasonPassNative_Render(); return end
    if name == 'SPMNext' then SP.missionPage = SP.missionPage + 1; SeasonPassNative_Render(); return end

    if name == 'SPHistPrev' then SP.historyPage = math.max(1, SP.historyPage - 1); SeasonPassNative_Render(); return end
    if name == 'SPHistNext' then SP.historyPage = SP.historyPage + 1; SeasonPassNative_Render(); return end
    local hr = tonumber(name:match('^SPHistRow(%d+)$'))
    if hr and SP.historyRows[hr] then openRewardModal(SP.historyRows[hr]); return end

    if name == 'SPModalConfirm' and SP.modal and SP.modal.onConfirm then
        SP.modal.onConfirm()
        if SP.busy then SeasonPassNative_Render() end
        return
    end
end

function SeasonPassNative_OnEvent(event, ...)
    g_AddonName = 'RelicCalc'
    if not _G.PrivateSeasonPass then return end
    if event == 'PLAYER_ENTERING_WORLD' then
        SP.prefetched = false
        SP.prefetchAt = (SP.clock or 0) + 2.0
        SP.initialChapterSet = false
        SP.state = nil
        SP.modal = nil
        SP.busy = false
        SP.pending = nil
        SP.retryAt = 0
        PrivateSeasonPass:Hide()
        return
    end
    if event == 'GAME_UI_CANCEL_KEY_PRESSED' then
        if PrivateSeasonPass:IsVisible() == 1 then
            if SP.modal then SeasonPassNative_CloseModal() else SeasonPassNative_Close() end
        end
        return
    end
    if event ~= 'ADDON_TIMER' then return end

    SP.clock = (SP.clock or 0) + 0.05
    local meta = W('SeasonPassNativeMeta'):GetText()
    local mw, mh, sess, hover = meta:match('^(%d+)|(%d+)|([01])|(.*)$')
    if sess then SP.sessionReady = (sess == '1') end

    -- Drain all 16 acknowledged Rx channels even while hidden (powers instant frame-1 prefetch)
    for idx = 0, 15 do
        local ch = W(idx == 0 and 'SeasonPassNativeRx' or ('SeasonPassNativeRx' .. idx))
        if ch then
            local pkt = ch:GetText()
            if #pkt > 0 then
                ch:SetText('')
                receiveChunk(pkt)
            end
        end
    end

    -- Bounded client watchdog so a dropped response or lost session never wedges SP.busy.
    if SP.pending and SP.pending.since and SP.clock - SP.pending.since >= 15 then
        local wasSilent = SP.pending.silent
        SP.pending = nil
        SP.busy = false
        SP.retryAt = SP.clock + 5.0
        if not wasSilent and PrivateSeasonPass:IsVisible() == 1 then
            local msg = 'Season Pass request timed out. Click Refresh to retry.'
            if SP.modal then SP.modal.error = msg end
            setStatus(msg, true)
            SeasonPassNative_Render()
        end
    end

    -- Background silent prefetch 2s after entering world so first click opens with zero wait
    if not SP.prefetched and SP.prefetchAt and SP.clock >= SP.prefetchAt and SP.sessionReady and not SP.pending
        and (not SP.retryAt or SP.clock >= SP.retryAt) then
        SP.prefetched = true
        sendRequest(false, {}, true)
    end

    if PrivateSeasonPass:IsVisible() == 1 then
        if mw and mh then
            local nw, nh = tonumber(mw), tonumber(mh)
            local ns = (GetUIScale and GetUIScale()) or 1
            if nw ~= SP.width or nh ~= SP.height or ns ~= SP.scale then
                SeasonPassNative_Layout(nw, nh)
            end
        end
        if AFCore and AFCore.Wheel then
            local delta = AFCore.Wheel('PrivateSeasonPass')
            if delta and delta ~= 0 then
                local step = delta > 0 and -1 or 1
                if SP.modal then
                    local items = SP.modal.boxItems or {}
                    if #items > 12 then
                        local pages = math.max(1, math.ceil(#items / 12))
                        local nextPage = math.max(1, math.min(pages, (SP.modal.boxPage or 1) + step))
                        if nextPage ~= (SP.modal.boxPage or 1) then
                            SP.modal.boxPage = nextPage
                            renderModal(); flushIcons(); flushTooltips()
                        end
                    end
                elseif SP.view == 'rewards' then
                    local maxLvls = math.max(1, tonumber(SP.state and SP.state.season and SP.state.season.levels) or 30)
                    local totalChaps = math.max(1, math.ceil(maxLvls / 5))
                    local nextChap = math.max(1, math.min(totalChaps, SP.chapter + step))
                    if nextChap ~= SP.chapter then SP.chapter = nextChap; SeasonPassNative_Render() end
                elseif SP.view == 'missions' then
                    local pages = math.max(1, math.ceil(#filteredMissions() / 6))
                    local nextPage = math.max(1, math.min(pages, SP.missionPage + step))
                    if nextPage ~= SP.missionPage then SP.missionPage = nextPage; SeasonPassNative_Render() end
                elseif SP.view == 'history' then
                    local total = SP.state and SP.state.history and #SP.state.history or 0
                    local pages = math.max(1, math.ceil(total / 8))
                    local nextPage = math.max(1, math.min(pages, SP.historyPage + step))
                    if nextPage ~= SP.historyPage then SP.historyPage = nextPage; SeasonPassNative_Render() end
                end
            end
        end
        if not SP.pending and SP.sessionReady and (not SP.retryAt or SP.clock >= SP.retryAt)
            and (not SP.state or (SP.lastSyncClock and SP.clock - SP.lastSyncClock >= 60)) then
            sendRequest(false, {}, SP.state ~= nil)
        end
    else
        if SP.opened then
            SP.opened = false
            SP.modal = nil
            SP.lastTooltipPayload = nil
            if AFDialog_Closed then AFDialog_Closed('PrivateSeasonPass') end
        end
    end
end

function SeasonPassNative_OnLoad()
    g_AddonName = 'RelicCalc'
    for _, ev in ipairs({'PLAYER_ENTERING_WORLD', 'ADDON_TIMER', 'GAME_UI_CANCEL_KEY_PRESSED'}) do
        PrivateSeasonPass:RegisterEvent(ev)
    end
    for _, n in ipairs({'SeasonPassNativeTx', 'SeasonPassNativeMeta', 'SeasonPassNativeHover', 'SeasonPassNativeIcons'}) do
        W(n):SetMaxLength(1048576)
    end
    W('SeasonPassNativeRx'):SetMaxLength(1023)
    for i = 1, 15 do W('SeasonPassNativeRx' .. i):SetMaxLength(1023) end

    PrivateSeasonPass:RegisterHandleCancelKey()
    PrivateSeasonPass:Hide()
    show('SPModalShade', false)
    SeasonPassTheme_Apply()
    SeasonPassNative_Layout(1280, 960)
    seedDefaults()
end

function SeasonPassNative_Open()
    g_AddonName = 'RelicCalc'
    if not _G.PrivateSeasonPass then
        SP.pendingOpen = true
        if AFDialog_Ensure then AFDialog_Ensure('PrivateSeasonPass', SeasonPassNative_Open) end
        return
    end
    SP.pendingOpen = nil
    if AFDialog_Opened then AFDialog_Opened('PrivateSeasonPass') end
    SP.opened = true
    SP.modal = nil
    SP.lastIconPayload = nil
    SP.lastTooltipPayload = nil
    PrivateSeasonPass:Show()

    local meta = W('SeasonPassNativeMeta'):GetText()
    local mw, mh, sess = meta:match('^(%d+)|(%d+)|([01])|')
    if sess then SP.sessionReady = (sess == '1') end
    if mw and mh then
        SeasonPassNative_Layout(tonumber(mw), tonumber(mh))
    end

    SeasonPassNative_Render()
    if not SP.pending then
        if SP.state then
            if not SP.lastSyncClock or SP.clock - SP.lastSyncClock >= 60 then
                sendRequest(false, {}, true)
            end
        else
            SP.retryAt = 0
            clearRx()
            settext('SeasonPassNativeTx', '')
            sendRequest(false, {}, false)
        end
    end
end
