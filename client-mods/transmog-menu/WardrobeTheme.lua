-- Opaque native Wardrobe surfaces. The client still draws its own controls.
local CLASSIC={
    root='Textures/UI/WardrobeNative/',
    text='0.87,0.94,1,1',
    muted='0.64,0.77,0.86,1',
    over='0.96,0.99,1,1',
    selected='0.96,0.99,1,1',
    disabled='0.51,0.62,0.70,1',
    accent='#a6d9ff',
}
local AION2={
    root='Textures/UI/AetherfallAion2/wardrobe/',
    text='0.90,0.92,0.96,1',
    muted='0.67,0.72,0.80,1',
    over='1,0.96,0.86,1',
    selected='0.93,0.83,0.65,1',
    disabled='0.51,0.56,0.64,1',
    accent='#edd4a5',
}
WardrobeTheme = {images={},text=CLASSIC.text,muted=CLASSIC.muted,accent=CLASSIC.accent}
local T=WardrobeTheme
local root=CLASSIC.root
local function useAion2()
    return AF and AF.Call and AF:Call('Appearance','UseAion2Layout')==true or false
end
function WardrobeTheme_Image(object,state,name)
    if not object then return end
    local key=object.name..':'..tostring(state)
    if T.images[key]~=name then object:SetUIImage(state,root..name);T.images[key]=name end
end
function WardrobeTheme_Button(object,selected,primary,card)
    if not object then return end
    local normal=card and (selected and 'card_selected' or 'card') or selected and 'button_selected' or primary and 'primary' or 'button'
    local over=card and 'card_over' or primary and 'primary_over' or 'button_over'
    local down=card and 'card_selected' or primary and 'primary_down' or 'button_down'
    for state,name in pairs({[0]=normal,[1]=over,[2]=down,[256]=normal,[1024]='button_disabled'}) do WardrobeTheme_Image(object,state,name) end
end
function WardrobeTheme_Apply()
    local aion2=(T.aion2==nil) and useAion2() or T.aion2
    T.aion2=aion2
    local style=aion2 and AION2 or CLASSIC
    root=style.root;T.text=style.text;T.muted=style.muted;T.accent=style.accent
    T.images={}
    if not PrivateWardrobe then return end
    for name,object in pairs(_G) do
        if type(name)=='string' and name:match('^Wardrobe') and not name:match('Icon') and not name:match('Selected') and not name:match('Native') and not name:match('^WardrobeRow%d+$') and type(object)=='table' and object.SetAttr and object.name==name then
            object:SetAttr('textColor',T.text)
            object:SetAttr('textColorOver',style.over)
            object:SetAttr('textColorSelected',style.selected)
            object:SetAttr('textColorDisabled',style.disabled)
        end
    end
    PrivateWardrobe:SetAlpha(1,false);PrivateWardrobe:SetAttr('textColor',T.text)
    WardrobeTheme_Image(PrivateWardrobe,0,'window')
    if _G.WardrobeConfirm then WardrobeConfirm:SetAlpha(1,false);WardrobeTheme_Image(WardrobeConfirm,0,'window') end
    for _,name in ipairs({'LeftPanel','RightPanel','Details','Scroll','ConfirmText'}) do WardrobeTheme_Image(_G['Wardrobe'..name],0,name=='LeftPanel' and 'preview' or 'panel') end
    for _,name in ipairs({'Search','Filter','OutfitName','UnlockSource'}) do WardrobeTheme_Image(_G['Wardrobe'..name],0,'field') end
    for _,name in ipairs({'Counts','MouseHint','Results','Page','Empty'}) do
        local object=_G['Wardrobe'..name];if object then object:SetAttr('textColor',T.muted) end
    end
    if _G.WardrobeConfirmError then WardrobeConfirmError:SetAttr('textColor','1,0.64,0.58,1') end
    for _,name in ipairs({'Refresh','Collection','Outfits','Inventory','Dyes','Clear','Previous','Next','TryOn','DyeAll','Unlock','UnlockAll','Restore','Reset','Mane','RemoveLocked','Apply','SaveOutfit','DeleteOutfit','ClearTarget','Palette','Left','Right','Zoom','Helmet','Combat','Wings','ConfirmCancel','ConfirmAccept'}) do
        WardrobeTheme_Button(_G['Wardrobe'..name],false,name=='Apply' or name=='ConfirmAccept' or name=='Unlock' or name=='UnlockAll' or name=='Palette')
    end
    for i=1,7 do WardrobeTheme_Button(_G['WardrobeCategory'..i],false,false) end
    for i=1,36 do
        WardrobeTheme_Button(_G['WardrobeRow'..i],false,false,true)
        WardrobeTheme_Image(_G['WardrobeSelected'..i],0,'selection')
        local st=_G['WardrobeState'..i];if st then st:SetAttr('textColor',T.muted) end
    end
    for _,mask in ipairs({1,2,4,2048,8,16,4096,32768,32}) do
        WardrobeTheme_Button(_G['WardrobeSlot'..mask],false,false)
        WardrobeTheme_Image(_G['WardrobeSlotSelected'..mask],0,'selection')
    end
end
function WardrobeTheme_Sync(explicit)
    local want
    if explicit~=nil then want=(explicit==true) else want=useAion2() end
    if T.aion2==want and next(T.images)~=nil then return false end
    T.aion2=want
    WardrobeTheme_Apply()
    local W=WardrobeNative
    if PrivateWardrobe and PrivateWardrobe:IsVisible()==1 and WardrobeNative_Render and W and W.state then
        WardrobeNative_Render()
    elseif W then
        local cats={'All','Weapons','Armor','Costumes','Headwear','Shields','Wings'}
        for i,name in ipairs(cats) do
            local b=_G['WardrobeCategory'..i]
            if b then WardrobeTheme_Button(b,W.query and name==W.query.category,false) end
        end
        for name,view in pairs({Collection='collection',Outfits='outfits',Inventory='inventory',Dyes='dyes'}) do
            local b=_G['Wardrobe'..name]
            if b then WardrobeTheme_Button(b,view==W.view,false) end
        end
        if W.state and W.state.asmodian and _G['WardrobeMane'] then
            WardrobeTheme_Button(_G['WardrobeMane'],W.state.hideMane==true,false)
        end
    end
    return true
end
