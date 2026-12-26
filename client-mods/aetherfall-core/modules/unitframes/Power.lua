local K=AF.Skin
local function update(frame)
    local r,v=frame.bars.power,frame.values
    local available=v.mp~=nil and v.mpmax~=nil and v.mpmax>0
    local bg,fill=frame.widgets.PowerBG,frame.widgets.PowerFill
    if not available then K.Hide(bg);K.Hide(fill);return end
    local ratio=math.max(0,math.min(1,v.mp/v.mpmax))
    local customColor=frame.settings.powerMode=='custom'
    local color=customColor and frame.settings.powerColor or frame.appearance.power
    frame:DrawGauge('Power',r,ratio,color,frame.appearance.backdrop,customColor)
end
AF:Call('UnitFrames','RegisterElement','Power',{Update=update})
