local K=AF.Skin
local function update(frame)
    local r,v,s=frame.bars.dp,frame.values,frame.settings
    local bg,fill=frame.widgets.DPBG,frame.widgets.DPFill
    local available=frame.unit=='player' and s.showDP==1 and AF.Native.Number(v.dp) and AF.Native.Number(v.dpmax) and v.dpmax>0
    local label=frame.widgets.DPTextCentre
    if not available then K.Hide(bg);K.Hide(fill);K.Hide(label);return end
    local ratio=math.max(0,math.min(1,v.dp/v.dpmax))
    frame:DrawGauge('DP',r,ratio,'#d6b878',frame.appearance.backdrop)
    -- The stock DP number is hidden with the native bar, so the frame writes its own.
    local text=AF.Tags:Format(s.dpText or '',v)
    if text~='' and r[4]>=11 then
        local px=frame.appearance.fontPx or 0;local h=math.max(r[4],px>13 and px+3 or 0)
        K.Place(label,r[1]+3,r[2]+(r[4]-h)/2,math.max(1,r[3]-6),h);K.Font(label,frame.appearance.font)
        K.Text(label,frame.appearance.text);K.SetText(label,text);K.Show(label)
    else K.Hide(label) end
end
AF:Call('UnitFrames','RegisterElement','DP',{Update=update})
