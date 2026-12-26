AF.DataTexts:Register('coords', {
    label = 'Coordinates',
    text = function(context)
        local x, y = AF.Native.Call('GetPlayerMapPosition', 'player')
        if AF.Native.Number(x) and AF.Native.Number(y) then
            local decimals = context.coordDecimals or 0
            if decimals == 0 then return string.format('%d, %d', math.floor(x + .5), math.floor(y + .5)) end
            return string.format('%.' .. decimals .. 'f, %.' .. decimals .. 'f', x, y)
        end
    end,
    tooltip = function()
        local L = AFTranslate or function(v) return v end
        local zone = AF.Native.Call('GetZoneText')
        local prefix = (type(zone) == 'string' and zone ~= '') and (zone .. ' — ') or ''
        return prefix .. L('Click to toggle World Map')
    end,
    onClick = function()
        if AFCore and AFCore.ToggleDialog then return AFCore.ToggleDialog(229) end
        return false
    end,
})
