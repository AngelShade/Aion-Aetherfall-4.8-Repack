AF.DataTexts:Register('xp', {
    label = 'Experience',
    text = function(context)
        local L = AFTranslate or function(value) return value end
        local cur, maximum, recoverable, repose, reposeMax = AFCore.Exp()
        cur, maximum = AF.Native.Number(cur), AF.Native.Number(maximum)
        if not cur or not maximum or maximum <= 0 then return end
        local text = string.format(L('XP %.1f%%'), 100 * cur / maximum)
        if AF.Native.Number(recoverable) and recoverable > 0 then text = text .. string.format(L('  (recoverable %.1f%%)'), 100 * recoverable / maximum) end
        if AF.Native.Number(repose) and AF.Native.Number(reposeMax) and reposeMax > 0 and repose > 0 then
            text = text .. string.format(L('  repose %d%%'), math.floor(100 * repose / reposeMax + .5))
        end
        return text
    end,
    tooltip = function()
        local L = AFTranslate or function(v) return v end
        local cur, maximum = AFCore.Exp()
        cur, maximum = AF.Native.Number(cur), AF.Native.Number(maximum)
        if cur and maximum and maximum > 0 then
            return string.format(L('Experience: %s / %s — Click to open Skills'), AF.Tags:Number(cur, false), AF.Tags:Number(maximum, false))
        end
        return L('Click to open Skills')
    end,
    onClick = function()
        if AFCore and AFCore.ToggleDialog then return AFCore.ToggleDialog(174) end
        return false
    end,
})
