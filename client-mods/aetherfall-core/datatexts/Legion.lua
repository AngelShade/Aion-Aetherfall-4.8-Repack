AF.DataTexts:Register('legion', {
    label = 'Legion',
    text = function(context)
        local count = AF.Native.Number(AF.Native.Call('GetNumLegionMembers'))
        return count and count > 0 and string.format(AFTranslate and AFTranslate('Legion %d') or 'Legion %d', count) or nil
    end,
    tooltip = function()
        local L = AFTranslate or function(v) return v end
        return L('Click to open Legion window')
    end,
    onClick = function()
        if AFCore and AFCore.ToggleDialog then return AFCore.ToggleDialog(193) end
        return false
    end,
})
