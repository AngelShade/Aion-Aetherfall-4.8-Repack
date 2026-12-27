-- Native Aetherfall Christmas (Solorius Starlight) theme for PrivateSeasonPass.
-- 100% native painted RGBA DDS textures under Textures/UI/AetherfallSeasonPass/.
SeasonPassTheme = { images = {} }
local T = SeasonPassTheme
local ROOT = 'Textures/UI/AetherfallSeasonPass/'

T.TEXT      = '0.94,0.96,1,1'
T.GOLD      = '0.98,0.86,0.55,1'
T.ICE       = '0.68,0.90,1,1'
T.MUTED     = '0.62,0.72,0.84,1'
T.GREEN     = '0.46,0.92,0.72,1'
T.CRIMSON   = '1,0.58,0.62,1'
T.OVER      = '1,0.98,0.88,1'
T.SELECTED  = '0.99,0.89,0.62,1'
T.DISABLED  = '0.46,0.54,0.64,1'

-- Authentic Aion 4.8 item quality grade text colors & rarity socket pedestals
T.GRADE_COLORS = {
    COMMON = '0.90,0.93,0.97,1',
    RARE   = '0.52,0.90,0.56,1',
    LEGEND = '0.48,0.78,1,1',
    UNIQUE = '0.98,0.84,0.44,1',
    EPIC   = '0.98,0.66,0.34,1',
    MYTHIC = '0.86,0.58,0.98,1',
}
T.GRADE_WELLS = {
    COMMON = 'well_common',
    RARE   = 'well_rare',
    LEGEND = 'well_legend',
    UNIQUE = 'well_unique',
    EPIC   = 'well_epic',
    MYTHIC = 'well_mythic',
}

function SeasonPassTheme_Image(obj, state, name)
    if not obj or not name then return end
    local key = obj.name .. ':' .. tostring(state)
    if T.images[key] ~= name then
        obj:SetUIImage(state, ROOT .. name)
        T.images[key] = name
    end
end

function SeasonPassTheme_Well(obj, quality)
    if not obj then return end
    local q = type(quality) == 'string' and string.upper(quality) or ''
    local img = T.GRADE_WELLS[q] or 'icon_well'
    SeasonPassTheme_Image(obj, 0, img)
    if obj.name == 'SPModalIconWell' then
        SeasonPassTheme_Image(obj, 1, img)
        SeasonPassTheme_Image(obj, 2, img)
        SeasonPassTheme_Image(obj, 256, img)
        SeasonPassTheme_Image(obj, 1024, img)
    end
end

function SeasonPassTheme_GradeColor(quality)
    local q = type(quality) == 'string' and string.upper(quality) or ''
    return T.GRADE_COLORS[q] or T.TEXT
end

function SeasonPassTheme_Button(obj, style, selected)
    if not obj then return end
    local normal, over, down
    if style == 'close' then
        normal, over, down = 'btn_close', 'btn_close_over', 'btn_close_down'
    elseif style == 'gold' or style == 'crimson' then
        normal, over, down = 'btn_gold', 'btn_gold_over', 'btn_gold_down'
    elseif style == 'emerald' then
        normal, over, down = 'btn_emerald', 'btn_emerald_over', 'btn_emerald_down'
    elseif style == 'tab' then
        normal = selected and 'tab_active' or 'tab'
        over = selected and 'tab_active' or 'tab_over'
        down = 'tab_active'
    else
        normal = selected and 'tab_active' or 'btn'
        over = 'btn_over'
        down = 'btn_down'
    end
    SeasonPassTheme_Image(obj, 0, normal)
    SeasonPassTheme_Image(obj, 1, over)
    SeasonPassTheme_Image(obj, 2, down)
    SeasonPassTheme_Image(obj, 256, normal)
    SeasonPassTheme_Image(obj, 1024, style == 'close' and 'btn_close' or 'btn_disabled')
end

function SeasonPassTheme_Card(obj, kind)
    if not obj then return end
    local map = {
        available = 'card_ready',
        ready     = 'card_ready',
        milestone = 'card_milestone',
        claimed   = 'card_claimed',
        locked    = 'card_locked',
        premium   = 'card_premium',
        advanced  = 'card_advanced',
        free      = 'card_free',
        box       = 'box_slot',
        history   = 'hist_row',
        fin_free  = 'fin_free',
        fin_premium = 'fin_premium',
        fin_advanced = 'fin_advanced',
        fin_ready = 'fin_ready',
        fin_claimed = 'fin_claimed',
    }
    local normal = map[kind] or 'card_free'
    local isFin = type(kind) == 'string' and kind:sub(1, 4) == 'fin_'
    local hover = kind == 'box' and 'box_slot_over' or (kind == 'history' and 'hist_row_over' or (isFin and 'fin_hover' or 'card_hover'))
    local down = kind == 'box' and 'box_slot_over' or (kind == 'history' and 'hist_row_over' or (isFin and 'fin_ready' or 'card_ready'))
    SeasonPassTheme_Image(obj, 0, normal)
    SeasonPassTheme_Image(obj, 1, hover)
    SeasonPassTheme_Image(obj, 2, down)
    SeasonPassTheme_Image(obj, 256, normal)
    SeasonPassTheme_Image(obj, 1024, normal)
end

function SeasonPassTheme_Apply()
    T.images = {}
    if not PrivateSeasonPass then return end
    PrivateSeasonPass:SetAlpha(1, false)
    PrivateSeasonPass:SetAttr('textColor', T.TEXT)
    SeasonPassTheme_Image(PrivateSeasonPass, 0, 'window')
    SeasonPassTheme_Image(SPBackdrop, 0, 'backdrop')
    SeasonPassTheme_Image(SPTopBar, 0, 'topbar')
    SeasonPassTheme_Image(SPHeroBanner, 0, 'hero_banner')
    SeasonPassTheme_Image(SPLevelCard, 0, 'level_card')
    SeasonPassTheme_Image(SPLevelCrest, 0, 'crest_free')
    SeasonPassTheme_Image(SPXpBg, 0, 'xp_bg')
    SeasonPassTheme_Image(SPXpFill, 0, 'xp_fill')
    SeasonPassTheme_Image(SPMainPanel, 0, 'panel')
    SeasonPassTheme_Image(SPNavDiv, 0, 'divider')
    SeasonPassTheme_Image(SPFinPanel, 0, 'finale_bg')
    SeasonPassTheme_Image(SPModalScrim, 0, 'modal_shade')
    SeasonPassTheme_Image(SPModalScrim, 1, 'modal_shade')
    SeasonPassTheme_Image(SPModalScrim, 2, 'modal_shade')
    SeasonPassTheme_Image(SPModalCard, 0, 'modal_bg')
    SeasonPassTheme_Well(SPModalIconWell, nil)

    local crests = {'crest_free', 'crest_premium', 'crest_advanced'}
    local trackBgs = {'track_free', 'track_premium', 'track_advanced'}
    local passBgs = {'pass_free', 'pass_premium', 'pass_advanced'}
    for t = 1, 3 do
        SeasonPassTheme_Image(_G['SPTrackBg' .. t], 0, trackBgs[t])
        SeasonPassTheme_Image(_G['SPTrackCrest' .. t], 0, crests[t])
        SeasonPassTheme_Image(_G['SPPassCrest' .. t], 0, crests[t])
        SeasonPassTheme_Image(_G['SPPassBg' .. t], 0, passBgs[t])
        SeasonPassTheme_Image(_G['SPMSumBg' .. t], 0, 'summary_card')
        SeasonPassTheme_Image(_G['SPMSumBarBg' .. t], 0, 'xp_bg')
        SeasonPassTheme_Image(_G['SPMSumBarFill' .. t], 0, 'xp_fill')
        SeasonPassTheme_Image(_G['SPFinWell' .. t], 0, 'icon_well')
        SeasonPassTheme_Image(_G['SPPassFinWell' .. t], 0, 'icon_well')
        SeasonPassTheme_Card(_G['SPFinBtn' .. t], t == 2 and 'fin_premium' or t == 3 and 'fin_advanced' or 'fin_free')
        SeasonPassTheme_Card(_G['SPPassFinBtn' .. t], t == 2 and 'fin_premium' or t == 3 and 'fin_advanced' or 'fin_free')
    end
    for seg = 1, 4 do
        SeasonPassTheme_Image(_G['SPRailLine' .. seg], 0, 'rail_line_dim')
    end
    for col = 1, 5 do
        SeasonPassTheme_Image(_G['SPLvlHdr' .. col], 0, 'lvl_future')
    end
    for i = 1, 15 do
        SeasonPassTheme_Image(_G['SPCellWell' .. i], 0, 'icon_well')
        SeasonPassTheme_Image(_G['SPCellQtyBg' .. i], 0, 'qty_pill')
        SeasonPassTheme_Image(_G['SPCellSeal' .. i], 0, 'seal_claimed')
        SeasonPassTheme_Card(_G['SPCell' .. i], 'free')
    end
    for i = 1, 6 do
        SeasonPassTheme_Image(_G['SPMRowBg' .. i], 0, 'mission_row')
        SeasonPassTheme_Image(_G['SPMRowBarBg' .. i], 0, 'xp_bg')
        SeasonPassTheme_Image(_G['SPMRowBarFill' .. i], 0, 'xp_fill')
    end
    for i = 1, 8 do
        SeasonPassTheme_Card(_G['SPHistRow' .. i], 'history')
        SeasonPassTheme_Image(_G['SPHistWell' .. i], 0, 'icon_well')
    end
    for i = 1, 12 do
        SeasonPassTheme_Card(_G['SPBoxRow' .. i], 'box')
    end

    local function setBtnText(w, normal, over, sel, dis)
        if not w or not w.SetAttr then return end
        w:SetAttr('textColor', normal or T.TEXT)
        w:SetAttr('textColorOver', over or T.OVER)
        w:SetAttr('textColorSelected', sel or T.SELECTED)
        w:SetAttr('textColorDisabled', dis or T.DISABLED)
    end

    SeasonPassTheme_Button(SPCloseBtn, 'close', false)
    SeasonPassTheme_Button(SPModalClose, 'close', false)
    for _, n in ipairs({'SPRefresh','SPMyLevel','SPPrevPage','SPNextPage','SPMPrev','SPMNext','SPHistPrev','SPHistNext','SPBoxPrev','SPBoxNext','SPModalCancel'}) do
        SeasonPassTheme_Button(_G[n], 'default', false)
        setBtnText(_G[n])
    end
    for i = 1, 4 do
        SeasonPassTheme_Button(_G['SPTab' .. i], 'tab', i == 1)
        setBtnText(_G['SPTab' .. i], T.MUTED, T.OVER, T.GOLD, T.DISABLED)
        SeasonPassTheme_Button(_G['SPMFilter' .. i], 'default', i == 1)
        setBtnText(_G['SPMFilter' .. i])
    end
    for i = 1, 6 do
        SeasonPassTheme_Button(_G['SPChap' .. i], 'default', i == 1)
        setBtnText(_G['SPChap' .. i])
    end
    SeasonPassTheme_Button(SPUpgradeBtn, 'gold', false);   setBtnText(SPUpgradeBtn, T.OVER, T.GOLD, T.GOLD, T.DISABLED)
    SeasonPassTheme_Button(SPClaimAll, 'gold', false);     setBtnText(SPClaimAll, T.OVER, T.OVER, T.OVER, T.DISABLED)
    SeasonPassTheme_Button(SPModalConfirm, 'gold', false); setBtnText(SPModalConfirm, T.OVER, T.OVER, T.OVER, T.DISABLED)
    for t = 1, 3 do
        local st = t == 3 and 'gold' or t == 2 and 'emerald' or 'default'
        SeasonPassTheme_Button(_G['SPPassBuy' .. t], st, false)
        setBtnText(_G['SPPassBuy' .. t], T.OVER, T.GOLD, T.GOLD, T.DISABLED)
    end

    -- Typography hierarchy colors
    SPBrand:SetAttr('textColor', T.GOLD)
    SPCharInfo:SetAttr('textColor', T.TEXT)
    SPHeroKicker:SetAttr('textColor', T.ICE)
    SPHeroTitle:SetAttr('textColor', T.GOLD)
    SPHeroSub:SetAttr('textColor', T.TEXT)
    SPHeroDates:SetAttr('textColor', T.ICE)
    SPHeroPerks:SetAttr('textColor', T.GOLD)
    SPLevelCap:SetAttr('textColor', T.MUTED)
    SPLevelNum:SetAttr('textColor', T.GOLD)
    SPTierBadge:SetAttr('textColor', T.ICE)
    SPXpText:SetAttr('textColor', T.ICE)
    SPPctText:SetAttr('textColor', T.GOLD)
    SPNextRew:SetAttr('textColor', T.TEXT)
    SPPageLbl:SetAttr('textColor', T.GOLD)
    SPFinTitle:SetAttr('textColor', T.GOLD)
    SPFinHint:SetAttr('textColor', T.MUTED)
    SPPassHead:SetAttr('textColor', T.ICE)
    SPMReset:SetAttr('textColor', T.ICE)
    SPMNote:SetAttr('textColor', T.MUTED)
    SPMPage:SetAttr('textColor', T.GOLD)
    SPHistInfo:SetAttr('textColor', T.GOLD)
    SPHistPage:SetAttr('textColor', T.GOLD)
    SPHistEmpty:SetAttr('textColor', T.MUTED)
    SPStatus:SetAttr('textColor', T.ICE)
    SPDeadline:SetAttr('textColor', T.MUTED)
    SPModalKicker:SetAttr('textColor', T.ICE)
    SPModalTitle:SetAttr('textColor', T.GOLD)
    SPModalMeta:SetAttr('textColor', T.ICE)
    SPModalDesc:SetAttr('textColor', T.TEXT)
    SPBoxHeader:SetAttr('textColor', T.GOLD)
    SPBoxPage:SetAttr('textColor', T.MUTED)
    SPModalNote:SetAttr('textColor', T.ICE)
    SPModalError:SetAttr('textColor', T.CRIMSON)
    for t = 1, 3 do
        _G['SPTrackName' .. t]:SetAttr('textColor', t == 1 and T.ICE or (t == 2 and T.GREEN or T.GOLD))
        _G['SPTrackSub' .. t]:SetAttr('textColor', T.MUTED)
        _G['SPFinTag' .. t]:SetAttr('textColor', t == 1 and T.ICE or (t == 2 and T.GREEN or T.GOLD))
        _G['SPFinName' .. t]:SetAttr('textColor', T.TEXT)
        _G['SPMSumTitle' .. t]:SetAttr('textColor', T.ICE)
        _G['SPMSumVal' .. t]:SetAttr('textColor', T.GOLD)
        _G['SPPassTag' .. t]:SetAttr('textColor', t == 1 and T.ICE or (t == 2 and T.GREEN or T.GOLD))
        _G['SPPassName' .. t]:SetAttr('textColor', T.GOLD)
        _G['SPPassPrice' .. t]:SetAttr('textColor', T.OVER)
        _G['SPPassInc' .. t]:SetAttr('textColor', T.ICE)
        _G['SPPassPerks' .. t]:SetAttr('textColor', T.TEXT)
        _G['SPPassFinTag' .. t]:SetAttr('textColor', T.GOLD)
        _G['SPPassFinTxt' .. t]:SetAttr('textColor', T.TEXT)
    end
    for col = 1, 5 do
        _G['SPLvlTxt' .. col]:SetAttr('textColor', T.TEXT)
    end
    for i = 1, 15 do
        _G['SPCellQty' .. i]:SetAttr('textColor', T.GOLD)
        _G['SPCellName' .. i]:SetAttr('textColor', T.TEXT)
        _G['SPCellState' .. i]:SetAttr('textColor', T.MUTED)
    end
    for i = 1, 6 do
        _G['SPMRowTitle' .. i]:SetAttr('textColor', T.TEXT)
        _G['SPMRowDesc' .. i]:SetAttr('textColor', T.MUTED)
        _G['SPMRowXp' .. i]:SetAttr('textColor', T.GOLD)
        _G['SPMRowProg' .. i]:SetAttr('textColor', T.ICE)
        _G['SPMRowState' .. i]:SetAttr('textColor', T.MUTED)
    end
    for i = 1, 8 do
        _G['SPHistName' .. i]:SetAttr('textColor', T.TEXT)
        _G['SPHistSub' .. i]:SetAttr('textColor', T.MUTED)
        _G['SPHistDate' .. i]:SetAttr('textColor', T.ICE)
    end
    for i = 1, 12 do
        _G['SPBoxName' .. i]:SetAttr('textColor', T.TEXT)
    end
end
