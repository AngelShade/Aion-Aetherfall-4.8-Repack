AF.DataTexts:Register('zone', {
    label = 'Zone',
    text = function(context)
        local zone = AF.Native.Call('GetZoneText'); return zone and tostring(zone)
    end,
    tooltip = function()
        local L = AFTranslate or function(v) return v end
        return L('Click to toggle World Map')
    end,
    onClick = function()
        if AFCore and AFCore.ToggleDialog then return AFCore.ToggleDialog(229) end
        return false
    end,
})
