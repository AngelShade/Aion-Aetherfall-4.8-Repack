-- Sculpted 780x585 floating native Enhancement Altar controller (NOT full screen).
-- Authentic Aion terminology (Blessing Stacks, Supplements, Empyrean Ward, Guarantee),
-- multi-frame native DDS VFX playback (charge -> success / fail / ward), live Rates table,
-- and zero Awesomium browser overhead via AionIconBridge.dll WinHTTP.
EnhanceNative = {
    tab = 'equipped',
    mode = '',
    objId = 0,
    stoneId = 0,
    suppId = 0,
    gearPage = 1,
    sequence = 0,
    opened = false,
    sessionReady = false,
    state = nil,
    notice = '',
    lastMeta = '',
    lastIconPayload = '',
    lastHoverPayload = '',
    gearRows = {},
    valksRows = {},
    centered = false,
    showRates = false,
    skipAnim = false,
    vfx = nil,
    skinApplied = false,
    imgCache = {},
    lastSig = '',
    sigTick = 0,
}
local EN = EnhanceNative
local TEX = 'Textures/UI/AetherfallEnhance/'
local DIALOG_W, DIALOG_H = 780, 585
local GEAR_PER_PAGE = 7
local RX_CHANNELS = 16
-- ADDON_TIMER is shared with the HUD and rearmed at .05 seconds.
local CHARGE_TICKS, REVEAL_TICKS, REQUEST_TIMEOUT = 48, 26, 400
local CHARGE_FRAMES, REVEAL_FRAMES = 32, 16

local function busy()
    return EN.action ~= nil or (EN.inFlight ~= nil and EN.inFlight.kind ~= 'sig')
end

local function W(name) return _G[name] end
local function show(name, visible)
    local o = W(name)
    if not o then return end
    if visible then o:Show() else o:Hide() end
end
local function enable(name, enabled)
    local o = W(name)
    if o and o.Enable then o:Enable(enabled and not busy() or false) end
end
local function settext(name, value)
    local o = W(name)
    if o and o.SetText then o:SetText(tostring(value or '')) end
end
local function setcolor(name, rgba)
    local o = W(name)
    if o and o.SetAttr and rgba then o:SetAttr('textColor', rgba) end
end
local function setimg(name, state, texName)
    local o = W(name)
    if not o or not o.SetUIImage then return end
    local key = name .. ':' .. state
    if EN.imgCache[key] == texName then return end
    EN.imgCache[key] = texName
    o:SetUIImage(state, TEX .. texName)
end
local function skinBtn(name, normal, over, down, disabled, selected)
    local o = W(name)
    if not o or not o.SetUIImage then return end
    setimg(name, 0, normal)
    setimg(name, 1, over or normal)
    setimg(name, 2, down or over or normal)
    setimg(name, 256, selected or normal)
    setimg(name, 1024, disabled or normal)
end
local function skinTextColors(name, n, o, s, d)
    local w = W(name)
    if not w or not w.SetAttr then return end
    w:SetAttr('textColor', n or '0.94,0.96,1,1')
    w:SetAttr('textColorOver', o or '1,0.97,0.88,1')
    w:SetAttr('textColorSelected', s or '0.99,0.89,0.62,1')
    w:SetAttr('textColorDisabled', d or '0.46,0.54,0.64,1')
end
local function fmtNum(n)
    local s = tostring(math.floor(tonumber(n) or 0))
    while true do
        local k
        s, k = string.gsub(s, '^(-?%d+)(%d%d%d)', '%1,%2')
        if k == 0 then break end
    end
    return s
end
local function urlEncode(v)
    return (tostring(v or ''):gsub('([^%w%-_%.~])', function(c)
        return string.format('%%%02X', string.byte(c))
    end))
end
local function rxName(i)
    return i == 0 and 'EnhanceNativeRx' or ('EnhanceNativeRx' .. i)
end

local GRADE_TEXT = {
    COMMON = '0.90,0.93,0.97,1',
    RARE   = '0.52,0.90,0.56,1',
    LEGEND = '0.48,0.78,1,1',
    UNIQUE = '0.98,0.84,0.44,1',
    EPIC   = '0.98,0.66,0.34,1',
    MYTHIC = '0.86,0.58,0.98,1',
}
local GRADE_WELL = {
    COMMON = 'well_common',
    RARE   = 'well_rare',
    LEGEND = 'well_legend',
    UNIQUE = 'well_unique',
    EPIC   = 'well_epic',
    MYTHIC = 'well_mythic',
}
local function qualityColor(q) return GRADE_TEXT[q] or GRADE_TEXT.COMMON end
local function qualityWell(q) return GRADE_WELL[q] or 'well_common' end

local function applySkin()
    if EN.skinApplied then return end
    EN.skinApplied = true
    setimg('ENAltarBg', 0, 'altar_bg')
    setimg('ENReadoutBg', 0, 'readout_inset')
    setimg('ENBlessBg', 0, 'bless_inset')
    setimg('ENFooterBg', 0, 'footer_inset')
    skinBtn('ENCloseBtn', 'btn_close', 'btn_close_over', 'btn_close_down', 'btn_close')
    skinBtn('ENGearPrev', 'btn_dark', 'btn_dark_over', 'btn_dark_down', 'btn_dark')
    skinBtn('ENGearNext', 'btn_dark', 'btn_dark_over', 'btn_dark_down', 'btn_dark')
    skinBtn('ENStonePrev', 'btn_dark', 'btn_dark_over', 'btn_dark_down', 'btn_dark')
    skinBtn('ENStoneNext', 'btn_dark', 'btn_dark_over', 'btn_dark_down', 'btn_dark')
    skinBtn('ENSuppPrev', 'btn_dark', 'btn_dark_over', 'btn_dark_down', 'btn_dark')
    skinBtn('ENSuppNext', 'btn_dark', 'btn_dark_over', 'btn_dark_down', 'btn_dark')
    skinBtn('ENModeToggle', 'btn_dark', 'btn_dark_over', 'btn_dark_down', 'btn_dark')
    skinBtn('ENRatesBtn', 'btn_dark', 'btn_dark_over', 'btn_dark_down', 'btn_dark')
    skinBtn('ENRefresh', 'btn_dark', 'btn_dark_over', 'btn_dark_down', 'btn_dark')
    skinBtn('ENSkipBtn', 'btn_dark', 'btn_dark_over', 'btn_dark_down', 'btn_dark')
    skinBtn('ENStoreBlessBtn', 'btn_dark', 'btn_dark_over', 'btn_dark_down', 'btn_dark')
    skinBtn('ENRatesClose', 'btn_dark', 'btn_dark_over', 'btn_dark_down', 'btn_dark')
    skinBtn('ENEnhanceBtn', 'btn_gold', 'btn_gold_over', 'btn_gold_down', 'btn_gold_dis', 'btn_gold_over')
    for i = 1, 4 do
        skinBtn('ENBlessSlot' .. i, 'btn_dark', 'btn_dark_over', 'btn_dark_down', 'btn_dark')
        skinTextColors('ENBlessSlot' .. i, '0.98,0.86,0.55,1', '1,0.96,0.82,1', '0.98,0.86,0.55,1', '0.46,0.52,0.58,1')
    end
    for i = 1, GEAR_PER_PAGE do
        skinBtn('ENGearRow' .. i, 'row_normal', 'row_over', 'row_sel', 'row_normal', 'row_sel')
    end
    setimg('ENRatesBg', 0, 'rates_panel')
    skinTextColors('ENEnhanceBtn', '1,0.96,0.86,1', '1,1,0.95,1', '1,0.96,0.86,1', '0.58,0.62,0.68,1')
    setcolor('ENTitle', '0.95,0.86,0.66,1')
    setcolor('ENBrand', '0.56,0.89,0.93,1')
    setcolor('ENBlessTitle', '0.84,0.72,0.47,1')
    setcolor('ENBlessHint', '0.56,0.66,0.74,1')
    setcolor('ENRatesTitle', '0.98,0.86,0.55,1')
    setcolor('ENRatesCfg', '0.56,0.89,0.93,1')
    setcolor('ENRatesHdr', '0.84,0.72,0.47,1')
    setcolor('ENRatesFoot', '0.62,0.72,0.84,1')
    settext('ENTitle', 'ENHANCEMENT ALTAR')
    settext('ENBrand', 'AETHERFALL')
    settext('ENRatesTitle', 'ENHANCEMENT RATES')
    settext('ENRatesHdr', 'STEP      TIER       BASE     WITH STACKS   GUARANTEE')
    settext('ENRatesFoot', 'Safe up to +10 · Downgrades -1 above +10 unless Empyrean Ward is ON.')
    -- Clear transparent overlay hitboxes over sockets
    for _, nm in ipairs({ 'ENAnvilIconBtn', 'ENStoneIconBtn', 'ENSuppIconBtn' }) do
        local b = W(nm)
        if b then
            if b.SetAlpha then pcall(b.SetAlpha, b, 0, false) end
        end
    end
end

local function clearRx()
    for i = 0, RX_CHANNELS - 1 do
        local ch = W(rxName(i))
        if ch and ch.SetText then ch:SetText('') end
    end
end

local rxBuf, rxSeq, rxDone = {}, 0, false
local function pollRx()
    for i = 0, RX_CHANNELS - 1 do
        local ch = W(rxName(i))
        if ch and ch.GetText then
            local raw = ch:GetText()
            if raw and raw ~= '' then
                ch:SetText('')
                local nl = string.find(raw, '\n', 1, true)
                if nl then
                    local header = string.sub(raw, 1, nl - 1)
                    local body = string.sub(raw, nl + 1)
                    local seq, off, fin = string.match(header, '^(%d+)|(%d+)|([01])$')
                    seq, off = tonumber(seq), tonumber(off)
                    if seq and off then
                        if seq ~= rxSeq then rxSeq, rxBuf, rxDone = seq, {}, false end
                        rxBuf[off] = body
                        if fin == '1' then rxDone = true end
                    end
                end
            end
        end
    end
    if not rxDone then return nil end
    local offsets = {}
    for k in pairs(rxBuf) do offsets[#offsets + 1] = k end
    table.sort(offsets)
    local parts = {}
    for _, k in ipairs(offsets) do parts[#parts + 1] = rxBuf[k] end
    rxBuf, rxDone = {}, false
    return table.concat(parts), rxSeq
end

local function sendRequest(kind, params)
    local tx = W('EnhanceNativeTx')
    if not tx or not tx.SetText then return false end
    EN.sigTick = 0
    EN.sequence = EN.sequence + 1
    local parts = {}
    for k, v in pairs(params or {}) do
        parts[#parts + 1] = urlEncode(k) .. '=' .. urlEncode(v)
    end
    EN.inFlight = { kind = kind, sequence = EN.sequence, age = 0 }
    tx:SetText(EN.sequence .. '|' .. (kind == 'action' and 'P' or 'G') .. '|' .. table.concat(parts, '&'))
    return true
end

local function stopVfx()
    EN.vfx = nil
    show('ENVfxRing', false)
    show('ENReveal', false)
end

local function playCue(cue)
    if EN.opened then settext('EnhanceNativeSound', cue) end
end

local function drawCharge(progress)
    local frame = math.floor(progress * (CHARGE_FRAMES - 1))
    setimg('ENVfxRing', 0, string.format('charge_%02d', frame))
    show('ENVfxRing', true)
end

local REVEAL = {
    ok = {'SUCCESS', '1,0.86,0.42,1'},
    fail = {'ENHANCEMENT FAILED', '1,0.52,0.38,1'},
    ward = {'WARD PROTECTED YOUR GEAR', '0.5,0.93,1,1'},
}

local function startReveal(kind, cinematic)
    if not EN.opened then return end
    playCue(kind)
    if EN.skipAnim or not cinematic then return end

    EN.vfx = { kind = kind, tick = 0 }
    setimg('ENVfxRing', 0, 'reveal_' .. kind .. '_00')
    show('ENVfxRing', true)
    local title, color = REVEAL[kind][1], REVEAL[kind][2]
    local selected = EN.state.selected
    if kind == 'ok' and selected and (selected.mode == 'ENCHANT' or selected.mode == 'TEMPER') then
        title = title .. '  +' .. selected.level
    end
    settext('ENReveal', title)
    setcolor('ENReveal', color)
    show('ENReveal', true)
end

local function stepReveal()
    local v = EN.vfx
    if not v then return end
    v.tick = v.tick + 1
    if v.tick >= REVEAL_TICKS then stopVfx(); return end
    local frame = math.floor(v.tick * REVEAL_FRAMES / REVEAL_TICKS)
    setimg('ENVfxRing', 0, string.format('reveal_%s_%02d', v.kind, frame))
end

-- Shared with Wardrobe and Season Pass: resolve the original archive texture
-- first. The bridge only sets the native source rectangle for that sprite.
local function setItemIcon(name, id, requests)
    local path = WardrobeIcons and WardrobeIcons[tonumber(id)]
    show(name, path ~= nil)
    if not path then return end
    local widget = W(name)
    if not widget then return end
    if EN.imgCache[name] ~= path then
        widget:SetUIImage(0, path)
        EN.imgCache[name] = path
    end
    requests[#requests + 1] = name .. ':' .. id
end

local function setIconsAndHover(iconPairs, hoverPairs)
    local ip = table.concat(iconPairs, ',')
    if ip ~= EN.lastIconPayload then
        EN.lastIconPayload = ip
        local w = W('EnhanceNativeIcons')
        if w and w.SetText then w:SetText(ip) end
    end
    local hp = #hoverPairs > 0 and table.concat(hoverPairs, ',') or 'clear'
    if hp ~= EN.lastHoverPayload then
        EN.lastHoverPayload = hp
        local w = W('EnhanceNativeHover')
        if w and w.SetText then w:SetText(hp) end
    end
end

local function renderRatesOverlay()
    local vis = EN.showRates and EN.state ~= nil
    for _, nm in ipairs({ 'ENRatesBg', 'ENRatesTitle', 'ENRatesClose', 'ENRatesCfg', 'ENRatesHdr', 'ENRatesFoot' }) do
        show(nm, vis)
    end
    if not vis then
        for i = 1, 12 do show('ENRateRow' .. i, false) end
        return
    end
    local st = EN.state
    settext('ENRatesCfg', string.format('Server Rates: Enchant %.0f%%  ·  Amplified %.0f%%  ·  Temper %.0f%%  (Cap %.0f%%)',
        tonumber(st.cfgBaseEnchant) or 80, tonumber(st.cfgAmplified) or 80,
        tonumber(st.cfgTemper) or 65, tonumber(st.maxChance) or 95))
    local tbl = st.selected and st.selected.rateTable or {}
    local curLv = st.selected and tonumber(st.selected.level) or 0
    -- Center the 12 visible rows around the item's current target level.
    local startIdx = math.max(1, math.min(math.max(1, #tbl - 11), curLv - 2))
    for i = 1, 12 do
        local row = tbl[startIdx + i - 1]
        if row then
            show('ENRateRow' .. i, true)
            local marker = (row.from == curLv) and '> ' or '  '
            local safeTag = row.safe and ' [SAFE]' or ''
            settext('ENRateRow' .. i, string.format('%s+%d→+%d   %-8s  %5.1f%%     %5.1f%%      %2d fails%s',
                marker, row.from, row.to, tostring(row.tier or ''), row.base or 0, row.rate or 0, row.pity or 0, safeTag))
            setcolor('ENRateRow' .. i, row.from == curLv and '0.98,0.86,0.55,1'
                or row.safe and '0.46,0.92,0.72,1' or '0.86,0.92,0.96,1')
        else
            show('ENRateRow' .. i, false)
        end
    end
end

local function canEnhance(sel)
    return sel and not sel.atMax and (sel.stoneId or 0) > 0
        and (sel.mode ~= 'AMPLIFY' or (sel.suppId or 0) > 0)
end

local function render()
    applySkin()
    local st = EN.state
    local charging = EN.action and EN.action.cinematic
    setimg('ENEnhanceBtn', 1024, charging and 'btn_gold_down' or 'btn_gold_dis')
    if not st then
        settext('ENStatus', EN.notice ~= '' and EN.notice or 'Connecting to Enhancement Altar...')
        settext('ENChanceBig', '-- %')
        settext('ENChanceBreak', '')
        enable('ENEnhanceBtn', false)
        enable('ENStoreBlessBtn', false)
        renderRatesOverlay()
        return
    end

    local icons, hovers = {}, {}
    local gear = st.gear or {}
    local pages = math.max(1, math.ceil(#gear / GEAR_PER_PAGE))
    if EN.gearPage > pages then EN.gearPage = pages end
    if EN.gearPage < 1 then EN.gearPage = 1 end
    local paginate = pages > 1
    show('ENGearPage', paginate)
    show('ENGearPrev', paginate)
    show('ENGearNext', paginate)
    settext('ENGearPage', EN.gearPage .. ' / ' .. pages)
    enable('ENGearPrev', EN.gearPage > 1)
    enable('ENGearNext', EN.gearPage < pages)

    skinBtn('ENTabEquip', st.tab == 'equipped' and 'btn_dark_sel' or 'btn_dark', 'btn_dark_over', 'btn_dark_down', 'btn_dark')
    skinBtn('ENTabBag', st.tab == 'bag' and 'btn_dark_sel' or 'btn_dark', 'btn_dark_over', 'btn_dark_down', 'btn_dark')
    skinBtn('ENSkipBtn', EN.skipAnim and 'btn_dark_sel' or 'btn_dark', 'btn_dark_over', 'btn_dark_down', 'btn_dark')
    settext('ENSkipBtn', EN.skipAnim and 'Anim: OFF' or 'Anim: ON')

    EN.gearRows = {}
    local startIdx = (EN.gearPage - 1) * GEAR_PER_PAGE + 1
    for i = 1, GEAR_PER_PAGE do
        local item = gear[startIdx + i - 1]
        if item then
            EN.gearRows[i] = item
            local isSel = st.selected and st.selected.objId == item.objId
            show('ENGearRow' .. i, true)
            show('ENGearWell' .. i, true)
            show('ENGearName' .. i, true)
            show('ENGearSub' .. i, true)
            skinBtn('ENGearRow' .. i, isSel and 'row_sel' or 'row_normal', 'row_over', 'row_sel', 'row_normal', 'row_sel')
            setimg('ENGearWell' .. i, 0, qualityWell(item.quality))
            settext('ENGearName' .. i, '+' .. (item.level or 0) .. ' ' .. (item.name or ''))
            setcolor('ENGearName' .. i, qualityColor(item.quality))
            settext('ENGearSub' .. i, (item.tier or '') .. ' · Max +' .. (item.maxLevel or 0))
            setcolor('ENGearSub' .. i, isSel and '0.98,0.86,0.55,1' or '0.62,0.72,0.84,1')
            setItemIcon('ENGearIcon' .. i, item.itemId, icons)
            hovers[#hovers + 1] = 'ENGearRow' .. i .. ':' .. item.itemId
        else
            show('ENGearRow' .. i, false)
            show('ENGearWell' .. i, false)
            show('ENGearIcon' .. i, false)
            show('ENGearName' .. i, false)
            show('ENGearSub' .. i, false)
        end
    end

    local fs = tonumber(st.failstack) or 0
    settext('ENKinah', 'Kinah: ' .. fmtNum(st.kinah or 0))
    setcolor('ENKinah', '0.98,0.86,0.55,1')
    enable('ENStoreBlessBtn', fs > 0)

    local sel = st.selected
    if sel then
        EN.objId = sel.objId
        EN.stoneId = sel.stoneId or 0
        EN.suppId = sel.suppId or 0
        EN.mode = sel.mode or 'ENCHANT'
        local modes = sel.modes or {}
        local isExtra = (sel.mode == 'MANASTONE' or sel.mode == 'AMPLIFY' or sel.mode == 'RETUNE')
        local MODE_LABELS = { ENCHANT = 'Enchant', TEMPER = 'Temper', MANASTONE = 'Manastone', AMPLIFY = 'Amplify', RETUNE = 'Retune' }
        local MODE_BTNS = { ENCHANT = 'ENHANCE', TEMPER = 'TEMPER', MANASTONE = 'SOCKET', AMPLIFY = 'AMPLIFY', RETUNE = 'RETUNE' }
        show('ENModeToggle', true)
        enable('ENModeToggle', #modes > 1)
        settext('ENModeToggle', MODE_LABELS[sel.mode] or 'Mode')

        setimg('ENAnvilWell', 0, qualityWell(sel.quality))
        show('ENAnvilWell', true)
        show('ENAnvilIconBtn', true)
        setItemIcon('ENAnvilIcon', sel.itemId, icons)
        hovers[#hovers + 1] = 'ENAnvilIconBtn:' .. sel.itemId
        settext('ENItemName', '+' .. (sel.mode == 'ENCHANT' and sel.level or 0) .. ' ' .. sel.name)
        setcolor('ENItemName', qualityColor(sel.quality))
        if sel.mode == 'MANASTONE' then
            settext('ENItemTier', 'MANASTONE SOCKETS  ·  ' .. sel.level .. ' / ' .. sel.maxLevel)
            settext('ENAnvilPlus', sel.level .. '/' .. sel.maxLevel)
        elseif sel.mode == 'AMPLIFY' then
            settext('ENItemTier', sel.amplified and 'AMPLIFIED (MAX +25)' or 'BREAKTHROUGH  →  AMPLIFIED (+25)')
            settext('ENAnvilPlus', sel.amplified and 'AMP' or 'LOCK')
        elseif sel.mode == 'RETUNE' then
            settext('ENItemTier', 'RETUNE  ·  ' .. (sel.nextTier or ''))
            settext('ENAnvilPlus', sel.level .. '/' .. sel.maxLevel)
        else
            settext('ENItemTier', sel.atMax and ('MAX LEVEL · ' .. sel.tier)
                or (sel.tier .. '  →  ' .. sel.nextTier .. '  (+' .. sel.level .. ' → +' .. (sel.level + 1) .. ')'))
            settext('ENAnvilPlus', '+' .. sel.level)
        end
        setcolor('ENItemTier', '0.98,0.86,0.55,1')
        setcolor('ENAnvilPlus', qualityColor(sel.quality))

        if sel.atMax then
            settext('ENChanceBig', 'MAX LEVEL')
            setcolor('ENChanceBig', '0.98,0.86,0.55,1')
            settext('ENChanceBreak', 'This gear has reached its enhancement cap.')
        elseif sel.mode == 'AMPLIFY' then
            settext('ENChanceBig', sel.chance >= 100 and '100%' or 'NEED MAT')
            setcolor('ENChanceBig', sel.chance >= 100 and '0.98,0.86,0.55,1' or '0.91,0.63,0.56,1')
            settext('ENChanceBreak', 'Left: Amplification Stone · Right: 2nd Stone or Duplicate')
        elseif sel.mode == 'RETUNE' then
            settext('ENChanceBig', sel.chance >= 100 and 'READY' or 'NO SCROLL')
            setcolor('ENChanceBig', sel.chance >= 100 and '0.46,0.92,0.72,1' or '0.91,0.63,0.56,1')
            settext('ENChanceBreak', 'Left: Retuning Scroll · Opens native Keep / Change popup')
        elseif sel.mode == 'MANASTONE' then
            settext('ENChanceBig', string.format('%.1f%%', tonumber(sel.chance) or 0))
            setcolor('ENChanceBig', '0.56,0.89,0.93,1')
            local bk = string.format('Base %.1f%% · Socket %d/%d', tonumber(sel.baseChance) or 0, sel.level, sel.maxLevel)
            if (tonumber(sel.suppBonus) or 0) > 0 then
                bk = bk .. string.format(' · Supp +%.1f%%', sel.suppBonus)
            end
            settext('ENChanceBreak', bk)
        elseif sel.guaranteed then
            settext('ENChanceBig', '100% PITY')
            setcolor('ENChanceBig', '0.98,0.86,0.55,1')
            settext('ENChanceBreak', 'Guarantee filled — next tap succeeds!')
        else
            settext('ENChanceBig', string.format('%.1f%%', tonumber(sel.chance) or 0))
            setcolor('ENChanceBig', '0.56,0.89,0.93,1')
            local bk = string.format('Base %.1f%% · Blessing +%d (+%.1f%%)',
                tonumber(sel.baseChance) or 0, fs, tonumber(sel.stackBonus) or 0)
            if (tonumber(sel.suppBonus) or 0) > 0 then
                bk = bk .. string.format(' · Supp +%.1f%%', sel.suppBonus)
            end
            settext('ENChanceBreak', bk)
        end
        setcolor('ENChanceBreak', '0.88,0.92,0.96,1')

        -- Primary Material Socket (Stone / Tempering / Manastone / Amplify Tool / Retune Scroll)
        local hasStone = (sel.stoneId or 0) > 0
        show('ENStoneWell', hasStone)
        show('ENStoneIconBtn', hasStone)
        if hasStone then
            setimg('ENStoneWell', 0, 'well_legend')
            setItemIcon('ENStoneIcon', sel.stoneId, icons)
            hovers[#hovers + 1] = 'ENStoneIconBtn:' .. sel.stoneId
            local shortName = sel.stoneName:gsub('Enchantment Stone', 'Stone'):gsub('Tempering Solution', 'Temper'):gsub('Amplification Stone', 'Amp Stone'):gsub('Manastone: ', 'MS: ')
            settext('ENStoneLbl', shortName .. ' ×' .. fmtNum(sel.stoneCount or 0))
            setcolor('ENStoneLbl', '0.56,0.89,0.93,1')
        else
            show('ENStoneIcon', false)
            local emptyLbl = ({ TEMPER = 'No Tempering', MANASTONE = 'No Manastone', AMPLIFY = 'No Amp Stone', RETUNE = 'No Scroll' })[sel.mode] or 'No Stone'
            settext('ENStoneLbl', emptyLbl)
            setcolor('ENStoneLbl', '0.91,0.63,0.56,1')
        end
        local stones = st.stones or {}
        local chooseStone = #stones > 1
        for _, name in ipairs({'ENStonePrev', 'ENStoneNext'}) do
            show(name, chooseStone)
            enable(name, chooseStone)
        end

        -- Secondary Socket (Optional Supplements OR Amplify 2nd material)
        local supps = st.supplements or {}
        local hasSupp = (sel.suppId or 0) > 0
        show('ENSuppWell', hasSupp)
        show('ENSuppIconBtn', hasSupp)
        if hasSupp then
            setimg('ENSuppWell', 0, 'well_unique')
            setItemIcon('ENSuppIcon', sel.suppId, icons)
            hovers[#hovers + 1] = 'ENSuppIconBtn:' .. sel.suppId
            if sel.mode == 'AMPLIFY' then
                settext('ENSuppLbl', sel.suppName:gsub('Amplification Stone', 'Amp Stone') .. ' ×' .. fmtNum(sel.suppCount or 0))
            else
                settext('ENSuppLbl', string.format('+%.0f%% (%d/%d)', tonumber(sel.suppBonus) or 0, sel.suppReq or 1, sel.suppCount or 0))
            end
            setcolor('ENSuppLbl', '0.98,0.86,0.55,1')
        else
            show('ENSuppIcon', false)
            if sel.mode == 'AMPLIFY' then
                settext('ENSuppLbl', #supps > 0 and 'Select 2nd Mat' or 'Need 2nd Stone')
            elseif sel.mode == 'RETUNE' or sel.mode == 'TEMPER' then
                settext('ENSuppLbl', 'N/A')
            else
                settext('ENSuppLbl', #supps > 0 and 'Supplement off' or 'No compatible supplements')
            end
            setcolor('ENSuppLbl', '0.62,0.72,0.84,1')
        end
        local chooseSupp = #supps > 0 and sel.mode ~= 'RETUNE' and sel.mode ~= 'TEMPER'
        for _, name in ipairs({'ENSuppPrev', 'ENSuppNext'}) do
            show(name, chooseSupp)
            enable(name, chooseSupp)
        end

        -- Guarantee bar inside sculpted trough (hidden/neutral for extra modes)
        if isExtra then
            settext('ENPityText', sel.mode == 'MANASTONE' and ('Sockets: ' .. sel.level .. ' / ' .. sel.maxLevel)
                or sel.mode == 'AMPLIFY' and 'Guaranteed Unlock' or 'Native Keep/Change')
            setcolor('ENPityText', '0.84,0.90,0.95,1')
            show('ENPityFill', false)
        else
            local pity = tonumber(sel.pity) or 0
            local pmax = math.max(1, tonumber(sel.pityMax) or 1)
            settext('ENPityText', 'Guarantee: ' .. pity .. ' / ' .. pmax)
            setcolor('ENPityText', pity >= pmax and '0.98,0.86,0.55,1' or '0.84,0.90,0.95,1')
            local fill = W('ENPityFill')
            if fill and fill.SetRect then
                local fw = math.max(1, math.min(274, math.floor(274 * (pity / pmax))))
                fill:SetRect(377, 496, fw, 7)
                show('ENPityFill', pity > 0)
            end
            setimg('ENPityFill', 0, pity >= pmax and 'bar_fill_gold' or 'bar_fill_cyan')
        end
        settext('ENItemRisk', 'On Fail: ' .. (sel.risk or ''))
        setcolor('ENItemRisk', string.find(sel.risk or '', 'Destroy', 1, true) and '1,0.44,0.44,1'
            or string.find(sel.risk or '', 'Downgrade', 1, true) and '0.91,0.63,0.56,1'
            or '0.46,0.92,0.72,1')

        -- Empyrean Ward (Enchant / Temper only)
        local wardOn = st.cronEnabled and true or false
        local wardCost = tonumber(sel.cronCost) or 0
        enable('ENWardBtn', not isExtra)
        if isExtra then
            skinBtn('ENWardBtn', 'btn_dark', 'btn_dark', 'btn_dark', 'btn_dark')
            settext('ENWardBtn', 'Ward: N/A')
        else
            skinBtn('ENWardBtn', wardOn and 'btn_ward_on' or 'btn_dark', wardOn and 'btn_ward_on_over' or 'btn_dark_over', 'btn_dark_down', 'btn_dark')
            skinTextColors('ENWardBtn', wardOn and '0.88,0.99,1,1' or '0.88,0.92,0.96,1', '1,1,1,1', '0.88,0.99,1,1', '0.46,0.54,0.64,1')
            if wardCost <= 0 then
                settext('ENWardBtn', 'Ward: Safe (Free)')
            else
                settext('ENWardBtn', wardOn and ('Ward: ON · ' .. fmtNum(math.floor(wardCost / 1000)) .. 'k')
                    or ('Ward: OFF · ' .. fmtNum(math.floor(wardCost / 1000)) .. 'k'))
            end
        end

        enable('ENEnhanceBtn', canEnhance(sel) and EN.sessionReady and st.request ~= nil)
        settext('ENEnhanceBtn', charging and 'ENHANCING...'
            or sel.atMax and 'MAXED'
            or sel.guaranteed and 'GUARANTEED'
            or (MODE_BTNS[sel.mode] or 'ENHANCE'))
    else
        settext('ENItemName', 'Select gear on the left')
        settext('ENItemTier', '')
        settext('ENChanceBig', '-- %')
        settext('ENChanceBreak', '')
        settext('ENAnvilPlus', '')
        settext('ENStoneLbl', '')
        settext('ENSuppLbl', '')
        settext('ENPityText', 'Guarantee: 0 / 0')
        settext('ENItemRisk', '')
        for _, slot in ipairs({'ENAnvil', 'ENStone', 'ENSupp'}) do
            show(slot .. 'Icon', false)
            show(slot .. 'IconBtn', false)
            show(slot .. 'Well', false)
        end
        for _, name in ipairs({'ENStonePrev', 'ENStoneNext', 'ENSuppPrev', 'ENSuppNext'}) do
            show(name, false)
        end
        show('ENModeToggle', false)
        show('ENPityFill', false)
        enable('ENEnhanceBtn', false)
    end

    -- Stored Blessings bank (4 visible crests)
    local valks = st.valks or {}
    EN.valksRows = {}
    settext('ENBlessTitle', 'Stored Blessings  ' .. #valks .. '/' .. (st.maxValks or 8))
    for i = 1, 4 do
        local v = valks[i]
        if v then
            EN.valksRows[i] = v
            show('ENBlessSlot' .. i, true)
            settext('ENBlessSlot' .. i, '+' .. v.stacks)
            enable('ENBlessSlot' .. i, fs == 0)
        else
            show('ENBlessSlot' .. i, false)
        end
    end
    settext('ENBlessHint', fs > 0 and ('Current: +' .. fs .. ' · Store to swap')
        or (#valks > 0 and 'Select a stored stack to apply it.' or 'No stored Blessings'))

    local msg = EN.notice ~= '' and EN.notice or (st.notice or '')
    settext('ENStatus', msg)
    if string.find(msg, 'SUCCESS', 1, true) or string.find(msg, 'GUARANTEED', 1, true) then
        setcolor('ENStatus', '0.46,0.92,0.72,1')
    elseif string.find(msg, 'WARD SAVED', 1, true) then
        setcolor('ENStatus', '0.56,0.89,0.93,1')
    elseif string.find(msg, 'DESTROY', 1, true) then
        setcolor('ENStatus', '1,0.44,0.44,1')
    elseif string.find(msg, 'FAILED', 1, true) then
        setcolor('ENStatus', '0.91,0.63,0.56,1')
    else
        setcolor('ENStatus', '0.84,0.90,0.95,1')
    end

    setIconsAndHover(icons, hovers)
    renderRatesOverlay()
end

local function fetchState()
    if busy() then return end
    if not EN.sessionReady or EN.inFlight then EN.pendingFetch = true; return end
    EN.pendingFetch = false
    sendRequest('state', { tab = EN.tab, objId = EN.objId, stoneId = EN.stoneId, suppId = EN.suppId, mode = EN.mode })
end

local function postAction(params)
    if busy() or not EN.sessionReady or not EN.state or not EN.state.request then return end
    local isEnhance = params.action == 'enhance'
    if isEnhance and not canEnhance(EN.state.selected) then return end
    params.request = EN.state.request
    params.tab = EN.tab
    params.objId = params.objId or EN.objId
    params.stoneId = params.stoneId or EN.stoneId
    params.suppId = params.suppId or EN.suppId
    params.mode = params.mode or EN.mode
    local cinematic = isEnhance and not EN.skipAnim
    EN.action = { params = params, cinematic = cinematic, tick = 0 }
    stopVfx()
    if cinematic then drawCharge(0) end
    if isEnhance then playCue(cinematic and 'charge' or 'press') end
    EN.notice = cinematic and 'Gathering energy...' or 'Updating Enhancement Altar...'
    render()
end

local function stepAction()
    local action = EN.action
    if not action or action.sent then return end
    action.tick = action.tick + 1
    if action.cinematic then
        local progress = math.min(1, action.tick / CHARGE_TICKS)
        if progress < 1 then
            drawCharge(progress)
            if action.tick == 27 then settext('ENStatus', 'Focusing energy into your gear...') end
            return
        end
        if action.tick == CHARGE_TICKS then drawCharge(1) end
    end
    if EN.inFlight or not EN.sessionReady then return end
    action.sent = sendRequest('action', action.params)
    if action.sent and action.cinematic then settext('ENStatus', 'Releasing the enchantment...') end
end

function EnhanceNative_ResetDialog()
    playCue('stop')
    EN.opened = false
    EN.action = nil
    EN.inFlight = nil
    EN.state = nil
    EN.sessionReady = false
    EN.lastMeta = ''
    EN.centered = false
    EN.showRates = false
    EN.skinApplied = false
    EN.imgCache = {}
    EN.lastIconPayload = ''
    EN.lastHoverPayload = ''
    EN.lastSig = ''
    EN.sigTick = 0
    EN.pendingFetch = false
    rxBuf, rxDone = {}, false
    stopVfx()
end

function EnhanceNative_OnLoad()
    local d = W('PrivateEnhance')
    if not d then return end
    for _, ev in ipairs({ 'ADDON_TIMER', 'GAME_UI_CANCEL_KEY_PRESSED', 'PLAYER_ENTERING_WORLD' }) do
        d:RegisterEvent(ev)
    end
    if d.RegisterHandleCancelKey then d:RegisterHandleCancelKey() end
    applySkin()
    d:Hide()
end

function EnhanceNative_Layout()
    local d = W('PrivateEnhance')
    if not d or EN.centered then return end
    local sw, sh = 1280, 960
    local m = W('EnhanceNativeMeta')
    if m and m.GetText then
        local vw, vh = string.match(m:GetText() or '', '^(%d+)|(%d+)|')
        if vw and vh then sw, sh = tonumber(vw), tonumber(vh) end
    end
    local x = math.max(16, math.floor((sw - DIALOG_W) / 2))
    local y = math.max(16, math.floor((sh - DIALOG_H) / 2))
    d:SetRect(x, y, DIALOG_W, DIALOG_H)
    EN.centered = true
end

function EnhanceNative_Open()
    local d = W('PrivateEnhance')
    if not d then
        if AFDialog_Ensure then AFDialog_Ensure('PrivateEnhance', EnhanceNative_Open) end
        return
    end
    if d:IsVisible() == 1 then
        EnhanceNative_Close()
        return
    end
    EN.opened = true
    EN.notice = ''
    EN.showRates = false
    if not EN.inFlight then clearRx() end
    applySkin()
    EnhanceNative_Layout()
    if AFDialog_Opened then AFDialog_Opened('PrivateEnhance') end
    d:Show()
    render()
    fetchState()
end

function EnhanceNative_Close()
    local d = W('PrivateEnhance')
    EN.opened = false
    EN.showRates = false
    -- Closing cancels a charge that has yet to submit. A submitted result
    -- is still received even when the dialog is hidden.
    if EN.action and not EN.action.sent then EN.action = nil end
    stopVfx()
    if d then d:Hide() end
    if AFDialog_Closed then AFDialog_Closed('PrivateEnhance') end
end

function EnhanceNative_ToggleRates()
    EN.showRates = not EN.showRates
    renderRatesOverlay()
end

function EnhanceNative_Click(name)
    g_AddonName = 'RelicCalc'
    if name == 'ENSkipBtn' then
        EN.skipAnim = not EN.skipAnim
        if EN.skipAnim then
            if EN.action then EN.action.cinematic = false end
            playCue('stop')
            stopVfx()
        end
        render()
        return
    end
    if busy() then return end
    if name == 'ENRefresh' then
        EN.notice = 'Syncing...'
        fetchState()
    elseif name == 'ENRatesBtn' then
        EnhanceNative_ToggleRates()
    elseif name == 'ENTabEquip' then
        if EN.tab ~= 'equipped' then EN.tab = 'equipped'; EN.gearPage = 1; EN.objId = 0; EN.suppId = 0; fetchState() end
    elseif name == 'ENTabBag' then
        if EN.tab ~= 'bag' then EN.tab = 'bag'; EN.gearPage = 1; EN.objId = 0; EN.suppId = 0; fetchState() end
    elseif name == 'ENGearPrev' then
        EN.gearPage = math.max(1, EN.gearPage - 1); render()
    elseif name == 'ENGearNext' then
        EN.gearPage = EN.gearPage + 1; render()
    elseif name == 'ENModeToggle' then
        local modes = EN.state and EN.state.selected and EN.state.selected.modes or {}
        if #modes > 1 then
            local idx = 1
            for i, m in ipairs(modes) do if m == EN.mode then idx = i; break end end
            EN.mode = modes[idx % #modes + 1]
            EN.stoneId = 0; EN.suppId = 0
            fetchState()
        end
    elseif name == 'ENStonePrev' or name == 'ENStoneNext' then
        local stones = EN.state and EN.state.stones or {}
        if #stones > 1 then
            local idx = 1
            for i, s in ipairs(stones) do if s.itemId == EN.stoneId then idx = i; break end end
            idx = name == 'ENStoneNext' and (idx % #stones + 1) or ((idx - 2 + #stones) % #stones + 1)
            EN.stoneId = stones[idx].itemId
            fetchState()
        end
    elseif name == 'ENSuppPrev' or name == 'ENSuppNext' then
        local supps = EN.state and EN.state.supplements or {}
        if #supps > 0 then
            -- Cycle: 0 (None) -> supp[1] -> ... -> supp[N] -> 0
            local idx = 0
            for i, s in ipairs(supps) do if s.itemId == EN.suppId then idx = i; break end end
            idx = name == 'ENSuppNext' and ((idx + 1) % (#supps + 1)) or ((idx + #supps) % (#supps + 1))
            EN.suppId = idx == 0 and 0 or supps[idx].itemId
            fetchState()
        end
    elseif name == 'ENWardBtn' then
        postAction({ action = 'toggleWard' })
    elseif name == 'ENStoreBlessBtn' then
        postAction({ action = 'storeBlessing' })
    elseif name == 'ENEnhanceBtn' then
        postAction({ action = 'enhance' })
    else
        local gIdx = string.match(name, '^ENGearRow(%d+)$')
        if gIdx then
            local item = EN.gearRows[tonumber(gIdx)]
            if item then
                EN.objId = item.objId
                EN.mode = item.mode
                EN.stoneId = 0
                EN.suppId = 0
                fetchState()
            end
            return
        end
        local vIdx = string.match(name, '^ENBlessSlot(%d+)$')
        if vIdx then
            local v = EN.valksRows[tonumber(vIdx)]
            if v then postAction({ action = 'applyBlessing', valksId = v.id }) end
        end
    end
end

function EnhanceNative_OnEvent(event, ...)
    if event == 'PLAYER_ENTERING_WORLD' then
        EnhanceNative_ResetDialog()
        return
    end
    if event == 'GAME_UI_CANCEL_KEY_PRESSED' then
        if EN.showRates then EN.showRates = false; renderRatesOverlay(); return end
        if EN.opened then EnhanceNative_Close() end
        return
    end
    if event ~= 'ADDON_TIMER' then return end
    g_AddonName = 'RelicCalc'
    local d = W('PrivateEnhance')
    if not d then return end

    if not EN.opened and not EN.inFlight then return end
    local metaW = W('EnhanceNativeMeta')
    local meta = metaW and metaW:GetText() or ''
    if meta ~= EN.lastMeta then
        EN.lastMeta = meta
        local _, _, ready = meta:match('^(%d+)|(%d+)|([01])|')
        EN.sessionReady = ready == '1'
    end

    local req = EN.inFlight
    if req then
        req.age = req.age + 1
        local body, sequence = pollRx()
        if body and (sequence == req.sequence or sequence == 0) then
            EN.inFlight = nil
            local ok, data = pcall(WardrobeJSON.decode, body)
            if ok and type(data) ~= 'table' then ok = false end
            if req.kind == 'sig' then
                if ok and data.sig and tostring(data.sig) ~= EN.lastSig then
                    EN.pendingFetch = true
                end
            else
                local action = EN.action
                EN.action = nil
                stopVfx()
                if ok and not data.error then
                    EN.state = data
                    EN.lastSig = tostring(data.sig or '')
                    EN.notice = tostring(data.notice or '')
                    if action and action.params.action == 'enhance' then
                        if EN.notice:find('^SUCCESS') or EN.notice:find('^GUARANTEED') then
                            startReveal('ok', action.cinematic)
                        elseif EN.notice:find('^WARD SAVED') then
                            startReveal('ward', action.cinematic)
                        elseif EN.notice:find('^FAILED') then
                            startReveal('fail', action.cinematic)
                        end
                    end
                else
                    EN.notice = ok and tostring(data.error) or 'Could not read the result. Click Sync to check your gear.'
                    if action and EN.state then EN.state.request = nil end
                end
                if EN.opened then render() end
            end
        elseif req.age >= REQUEST_TIMEOUT then
            EN.inFlight = nil
            if req.kind == 'action' then
                EN.action = nil
                EN.notice = 'No result received. Click Sync to check your gear.'
                if EN.state then EN.state.request = nil end
                stopVfx()
                if EN.opened then render() end
            elseif req.kind == 'state' then
                EN.notice = 'Enhancement sync timed out. Click Sync to retry.'
                if EN.opened then render() end
            end
        end
    end

    if not EN.opened then return end
    if EN.action then
        stepAction()
    elseif EN.vfx then
        stepReveal()
    elseif EN.sessionReady and not EN.inFlight then
        if EN.pendingFetch or (not EN.state and EN.notice == '') then
            fetchState()
        elseif EN.state then
            EN.sigTick = EN.sigTick + 1
            if EN.sigTick >= 30 then sendRequest('sig', { sig = '1' }) end
        end
    end
end
