AF.DataTexts:Register('fps', {
    label = 'FPS',
    text = function(context)
        local fps = AF.Native.Number(AFCore.FPS()); return fps and string.format('%d fps', math.floor(fps + .5))
    end,
    tooltip = function()
        local L = AFTranslate or function(v) return v end
        return L('Click to open Aetherfall Interface options (/afui)')
    end,
    onClick = function()
        AF:Send('OpenOptions')
        return true
    end,
})
