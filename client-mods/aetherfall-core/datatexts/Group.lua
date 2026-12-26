AF.DataTexts:Register('group', {
    label = 'Group',
    text = function(context)
        local count = AF.Native.Number(AF.Native.Call('GetNumPartyMembers'))
        return count and count > 0 and string.format(AFTranslate and AFTranslate('Group %d') or 'Group %d', count) or nil
    end,
    tooltip = function()
        local L = AFTranslate or function(v) return v end
        return L('Click to open Find Group (LFG)')
    end,
    onClick = function()
        if AFCore and AFCore.ToggleDialog then return AFCore.ToggleDialog(333) end
        return false
    end,
})
