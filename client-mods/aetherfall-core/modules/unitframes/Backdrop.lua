local K=AF.Skin
-- The cap insets keep the native progress width inside the adapted donor trim.
local DEFAULT_FIXED,DEFAULT_POWER,DEFAULT_BACKDROP,DEFAULT_BORDER='#4ca673','#3d85c6','#101820','#203448'
local HUD_ART='Textures/UI/AetherfallAion2/hud/'
local PLAYER_TRACK={image='player-track',insetX=.10,insetY=.23}
local PARTY_TRACK={image='party-track',insetX=.09,insetY=.16}
local GAUGE_ART={
    player={
        Health={track=PLAYER_TRACK,fill='player-health',default=DEFAULT_FIXED},
        Power={track=PLAYER_TRACK,fill='player-power',default=DEFAULT_POWER},
        DP={fill='player-dp',default='#d6b878'},
    },
    target={Health={track={image='target-track',insetX=.13,insetY=.30},fill='target-health',default=DEFAULT_FIXED}},
    targettarget={Health={track={image='assist-track',insetX=.15,insetY=.30},fill='target-health',default=DEFAULT_FIXED}},
    party={
        Health={track=PARTY_TRACK,fill='target-health',default=DEFAULT_FIXED},
        Power={track=PARTY_TRACK,fill='party-power',default=DEFAULT_POWER},
    },
}
local function drawGauge(frame,part,r,ratio,color,background,customColor)
    local bg,fill=frame.widgets[part..'BG'],frame.widgets[part..'Fill']
    local art=frame.useAion2 and GAUGE_ART[frame.group] and GAUGE_ART[frame.group][part]
    local track=art and art.track
    local border=frame.settings.border==1
    local insetX,insetY=1,1
    K.Place(bg,unpack(r))
    local donorTrack=track and border and background==DEFAULT_BACKDROP and frame.appearance.border==DEFAULT_BORDER
        and r[3]>=24 and r[4]>=8 and K.Image(bg,0,HUD_ART..track.image..'.dds')
    if donorTrack then
        insetX=math.ceil(r[3]*track.insetX)
        insetY=math.floor(r[4]*track.insetY+.5)
    else K.ImageColor(bg,background,1) end
    K.Show(bg)
    if border and not donorTrack then K.Border(bg,r[3],r[4],frame.appearance.border) else K.HideEdges(bg) end
    if ratio<=0 then K.Hide(fill);return end
    K.Place(fill,r[1]+insetX,r[2]+insetY,math.max(0,(r[3]-insetX*2)*ratio),math.max(1,r[4]-insetY*2))
    if not (art and not customColor and color==art.default and K.Image(fill,0,HUD_ART..art.fill..'.dds')) then
        K.ImageColor(fill,color,1)
    end
    K.Show(fill)
end
local function construct(frame) frame.DrawGauge=drawGauge end
-- frame.body (UnitFrames rectangles): the player's frame beside its portrait; otherwise the whole frame.
local function update(frame)
    local r=frame.body or frame.rect
    K.Place(frame.widgets.Backdrop,unpack(r))
    K.ImageColor(frame.widgets.Backdrop,frame.appearance.backdrop,frame.settings.backdropOpacity/100)
    K.Show(frame.widgets.Backdrop)
    local selected=frame.group=='party' and frame.values and frame.values.selected
    if selected then
        K.Border(frame.widgets.Backdrop,r[3],r[4],'Aether')
    elseif frame.settings.border==1 then
        K.Border(frame.widgets.Backdrop,r[3],r[4],frame.appearance.border)
    else K.HideEdges(frame.widgets.Backdrop) end
end
AF:Call('UnitFrames','RegisterElement','Backdrop',{Construct=construct,Update=update})
