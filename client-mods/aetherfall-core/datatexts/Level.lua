AF.DataTexts:Register('level', {
    label = 'Level',
    text = function(context)
        local level = AF.Native.Number(AF.Native.Call('UnitLevel', 'player'))
        return level and string.format(AFTranslate and AFTranslate('Level %d') or 'Level %d', level)
    end,
    tooltip = function()
        local L = AFTranslate or function(v) return v end
        return L('Click to open Character Profile')
    end,
    onClick = function()
        if AFCore and AFCore.ToggleDialog then return AFCore.ToggleDialog(30) end
        return false
    end,
})
