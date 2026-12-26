AF.DataTexts:Register('time', {
    label = 'Time',
    text = function(context)
        local time = AF.Native.Call('GetTime')
        if not time then return end
        if (context.clockMode or 1) == 1 then return tostring(time) end
        local hours, minutes, seconds = tostring(time):match('(%d+):(%d+):?(%d*)')
        if not hours then return tostring(time) end
        hours, minutes, seconds = tonumber(hours), tonumber(minutes), tonumber(seconds)
        local suffix = ''
        if context.clockMode == 2 then
            suffix = hours >= 12 and ' PM' or ' AM'
            hours = hours % 12; if hours == 0 then hours = 12 end
        end
        return string.format('%02d:%02d', hours, minutes) ..
               (context.clockSeconds == 1 and seconds and string.format(':%02d', seconds) or '') .. suffix
    end,
    tooltip = function()
        local L = AFTranslate or function(v) return v end
        local raw = AF.Native.Call('GetTime')
        local base = raw and tostring(raw):gsub('[\r\n\t]+', ' ') or L('Game clock')
        if AFCore and AFCore.Event then
            local active, chain, stage, _, _, _, secs = AFCore.Event()
            if active and chain and chain ~= '' then
                secs = math.max(0, math.floor(tonumber(secs) or 0))
                local clock = string.format('%d:%02d', math.floor(secs / 60), secs % 60)
                return base .. ' — ' .. L('Active Event') .. ': ' .. tostring(chain) ..
                    (stage and stage ~= '' and (' (' .. tostring(stage) .. ', ' .. clock .. ')') or (' (' .. clock .. ')'))
            end
        end
        return base
    end,
    onClick = function()
        if AFCore and AFCore.Event and AFCore.ShowLocation then
            local active, _, _, _, _, _, _, _, _, _, _, _, map, x, y, z = AFCore.Event()
            if active and AF.Native.Number(map) and map > 0 then
                return AFCore.ShowLocation(map, AF.Native.Number(x) or 0, AF.Native.Number(y) or 0, AF.Native.Number(z) or 0)
            end
        end
        if AFCore and AFCore.ToggleDialog then return AFCore.ToggleDialog(322) end
        return false
    end,
})
