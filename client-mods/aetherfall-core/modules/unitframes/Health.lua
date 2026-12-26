local K=AF.Skin
-- Aion's stock UnitClass names, used when no native class ID is available. Unknown values retain the
-- fixed colour; NPCs have no class.
local CLASS={Warrior='#c69b6d',Gladiator='#c69b6d',Templar='#c69b6d',Scout='#abd473',Assassin='#fff569',Ranger='#abd473',
    Mage='#69ccf0',Sorcerer='#69ccf0',Spiritmaster='#9482c9',Priest='#ffffff',Cleric='#ffffff',Chanter='#f58cba',
    Engineer='#40c7b4',Gunner='#40c7b4',Aethertech='#0070de',Artist='#00ff96',Songweaver='#00ff96'}
local classColors={};for name,color in pairs(CLASS) do classColors[name:lower()]=color end
-- Fallback when running on an older core DLL without AFCore.UnitAuraState (player/target/targettarget only).
local function scanAuras(unit)
    local count=AFCore.NumAuras and AF.Native.Number(AFCore.NumAuras(unit))
    if not count or count<=0 then return 0 end
    local mask=0
    for i=1,math.min(count,112) do
        local skill,_,_,slot=AFCore.Aura(unit,i)
        skill,slot=AF.Native.Number(skill) or 0,AF.Native.Number(slot)
        if skill>0 then
            local boost=skill>=0xc738 and skill<=0xcb1f
            if slot==1 then mask=mask+(mask%2==0 and 1 or 0)
            elseif slot==4 then mask=mask+(math.floor(mask/2)%2==0 and 2 or 0)
            elseif slot==0 and not boost then mask=mask+(math.floor(mask/4)%2==0 and 4 or 0)
            elseif slot==3 and not boost then mask=mask+(math.floor(mask/8)%2==0 and 8 or 0) end
        end
    end
    return mask
end
local function auraMask(frame)
    local v,s=frame.values,frame.settings
    if not v or not s or v.dead or v.unavailable or (s.showDebuffColor~=1 and s.showBuffColor~=1) then return 0 end
    local seq=AF:Call('UnitFrames','RefreshSeq') or 0
    if frame.auraSeq==seq then return frame.auraMask or 0 end
    local mask=0
    if frame.group=='party' then
        mask=AF:Call('UnitFrames','PartyAuraMask',v.name) or 0
    elseif AFCore.UnitAuraState then
        mask=AF.Native.Number(AFCore.UnitAuraState(frame.unit)) or 0
    else
        mask=scanAuras(frame.unit)
    end
    frame.auraSeq,frame.auraMask=seq,mask
    return mask
end
local function auraKey(frame) return tostring(auraMask(frame)) end
local function update(frame)
    local r,v,s=frame.bars.health,frame.values,frame.settings
    local color=s.healthMode=='custom' and s.healthColor or frame.appearance.fixed
    if s.healthMode=='class' then
        -- The native class ID (core 1.3.22) works in every client language; the stock name is the fallback.
        local info=v.classId and AF:Call('UnitFrames','ClassInfo',v.classId)
        color=info and info[3] or classColors[type(v.class)=='string' and v.class:lower() or ''] or color
    end
    local mask=auraMask(frame)
    local hasDebuff=(mask%4)>=1
    local hasBuff=(math.floor(mask/4)%4)>=1
    local auraColor
    -- Debuff color always takes priority over buff color when both are active.
    if s.showDebuffColor==1 and hasDebuff then
        auraColor=s.stateColors=='custom' and s.debuffColor or frame.appearance.debuff
    elseif s.showBuffColor==1 and hasBuff then
        auraColor=s.stateColors=='custom' and s.buffColor or frame.appearance.buff
    end
    if v.unavailable then color=s.stateColors=='custom' and s.offlineColor or frame.appearance.offline
    elseif v.dead then color=s.stateColors=='custom' and s.deadColor or frame.appearance.dead
    elseif auraColor then color=auraColor end
    local state=v.dead or v.unavailable
    local ratio=v.hp and v.hpmax and v.hpmax>0 and math.max(0,math.min(1,v.hp/v.hpmax)) or 0
    local customColor=state or auraColor~=nil or s.healthMode=='custom' or (s.healthMode=='class' and color~=frame.appearance.fixed)
    frame:DrawGauge('Health',r,ratio,color,state and color or frame.appearance.backdrop,customColor)
end
AF:Call('UnitFrames','RegisterElement','Health',{Update=update,Key=auraKey})
