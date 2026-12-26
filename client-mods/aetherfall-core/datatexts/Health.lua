AF.DataTexts:Register('hp', {
    label = 'Health',
    text = function(context)
        local hp = AF.Native.Number(AF.Native.Call('UnitHP', 'player'))
        local maximum = AF.Native.Number(AF.Native.Call('UnitHPMax', 'player'))
        local format = AFTranslate and AFTranslate('HP %s / %s') or 'HP %s / %s'
        return hp and maximum and maximum > 0 and string.format(format, AF.Tags:Number(hp, context.abbreviate == 1), AF.Tags:Number(maximum, context.abbreviate == 1)) or nil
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
