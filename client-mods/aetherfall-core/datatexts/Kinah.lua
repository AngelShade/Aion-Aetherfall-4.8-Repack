AF.DataTexts:Register('kinah', {
    label = 'Kinah',
    text = function(context)
        local money = AF.Native.Number(AFCore.Money())
        return money and string.format(AFTranslate and AFTranslate('%s Kinah') or '%s Kinah', AF.Tags:Number(money, context.abbreviate == 1))
    end,
    tooltip = function()
        local L = AFTranslate or function(v) return v end
        local money = AF.Native.Number(AFCore.Money())
        local exact = money and (AF.Tags:Number(money, false) .. ' Kinah — ') or ''
        return exact .. L('Click for Inventory (Shift-click for Central Market)')
    end,
    onClick = function()
        local shift
        if AFCore and AFCore.Cursor then _, _, _, shift = AFCore.Cursor() end
        if shift and type(PrivateWarehouse_Open) == 'function' then
            PrivateWarehouse_Open()
            return true
        end
        if AFCore and AFCore.ToggleDialog then return AFCore.ToggleDialog(27) end
        return false
    end,
})
