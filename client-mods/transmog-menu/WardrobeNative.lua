-- Native Aion Wardrobe. Only bounded data crosses the native mailbox bridge.
WardrobeNative = {query={category='All',filter='unlocked',q='',page=1,target=0,skin=0},drafts={},skins={},cache={},view='collection',localPage=1,sequence=0,previewSequence=0}
local W=WardrobeNative
local categories={'All','Weapons','Armor','Costumes','Headwear','Shields','Wings'}
local filters={'unlocked','owned','all','locked'}
local slots={{1,0,0},{2,1,0},{4,0,1},{2048,1,1},{8,0,2},{16,1,2},{4096,0,3},{32768,1,3},{32,0,4}}
local weapons={SWORD=true,GREATSWORD=true,DAGGER=true,MACE=true,ORB=true,SPELLBOOK=true,POLEARM=true,STAFF=true,BOW=true,HARP=true,GUN=true,CANNON=true,KEYBLADE=true}
local function widget(name) return _G['Wardrobe'..name] end
local function L(value) return AFTranslate and AFTranslate(value) or value end
local function write(name,value) widget(name):SetText(tostring(value or '')) end
local function text(name,value) write(name,L(value or '')) end
local function show(name,value) if value then widget(name):Show() else widget(name):Hide() end end
local function enable(name,value) widget(name):Enable(value and not W.busy or false) end
-- SetWidgetRect applies the client's UI scale. Layout uses physical pixels,
-- matching the native preview and fullscreen host, so convert exactly once.
local function setrect(object,x,y,w,h)
    local scale=W.scale or 1
    object:SetRect(math.floor(x)/scale,math.floor(y)/scale,math.floor(w)/scale,math.floor(h)/scale)
end
local function rect(name,x,y,w,h) setrect(widget(name),x,y,w,h) end
local function esc(s) return tostring(s or ''):gsub('&','&amp;'):gsub('<','&lt;'):gsub('>','&gt;'):gsub('"','&quot;') end
local function url(s) return tostring(s):gsub('[^%w%-_%.~]',function(c) return string.format('%%%02X',c:byte()) end) end
-- The client's GetTime returns formatted calendar text, not elapsed seconds.
-- Use this addon's timer for debounce and short-lived browsing caches.
local function now() return W.clock or 0 end
local DOUBLE_CLICK=.5
-- Shugo Trade Charter makes every unlock free, so tickets are not required.
local function canUnlock(state) return state.freeUnlock or (state.tickets or 0)>0 end
local function status(message)
    text('Status',message)
    if not W.state then text('Empty',message);show('Empty',true) end
end
-- Match only known Wardrobe responses. Captures are displayed verbatim so
-- equipment, dye and outfit names cannot be mistaken for translation keys.
local noticeFormats={
    unlock={
        {'^Unlocked (.+) with your Shugo Trade Charter%. Equipment kept%.$','Unlocked %s with your Shugo Trade Charter. Equipment kept.'},
        {'^Unlocked (.+)%. Equipment kept%.$','Unlocked %s. Equipment kept.'},
    },
    registerDye={
        {'^Registered (.+) to your account palette%.$','Registered %s to your account palette.'},
        {'^(.+) is already in your palette%. The dye was kept%.$','%s is already in your palette. The dye was kept.'},
    },
    unlockAll={
        {'^Unlocked (%d+) of (%d+) ready appearances%. Get more Appearance Unlock items for the rest%.$','Unlocked %s of %s ready appearances. Get more Appearance Unlock items for the rest.'},
        {'^Unlocked (%d+) appearances with your Shugo Trade Charter%. Equipment kept%.$','Unlocked %s appearances with your Shugo Trade Charter. Equipment kept.'},
        {'^Unlocked (%d+) appearances%. Equipment kept%.$','Unlocked %s appearances. Equipment kept.'},
        {'^Unlocked (.+) with your Shugo Trade Charter%. Equipment kept%.$','Unlocked %s with your Shugo Trade Charter. Equipment kept.'},
        {'^Unlocked (.+)%. Equipment kept%.$','Unlocked %s. Equipment kept.'},
    },
    apply={{'^Applied (.+)%.$','Applied %s.'}},
    applyChanges={{'^Applied (%d+) appearance changes%.$','Applied %s appearance changes.'}},
    saveOutfit={
        {'^Saved outfit (.+)%. Dyes not registered to your palette were not saved%.$','Saved outfit %s. Dyes not registered to your palette were not saved.'},
        {'^Saved outfit (.+)%.$','Saved outfit %s.'},
    },
    applyOutfit={{'^Applied outfit (.+)%.$','Applied outfit %s.'}},
}
local errorFormats={
    {'^(.+): no longer available%. Refresh Wardrobe%.$','%s: no longer available. Refresh Wardrobe.'},
    {'^(.+): saved equipment differs%. Log in again%.$','%s: saved equipment differs. Log in again.'},
}
local actionErrorFormats={
    applyChanges={
        {'^(.+): dye changed%. Refresh Wardrobe%.$','%s: dye changed. Refresh Wardrobe.'},
        {'^(.+): appearance changed%. Refresh Wardrobe%.$','%s: appearance changed. Refresh Wardrobe.'},
        {'^(.+) cannot be dyed with this appearance%.$','%s cannot be dyed with this appearance.'},
    },
    saveOutfit={{'^Unlock (.+) before saving this outfit%.$','Unlock %s before saving this outfit.'}},
}
local function formatResponse(message,formats)
    for _,entry in ipairs(formats or {}) do
        local captures={message:match(entry[1])}
        if captures[1] then return string.format(L(entry[2]),unpack(captures)) end
    end
end
local function serverResponse(message,action,failed)
    local translated=L(message)
    if translated~=message then return translated end
    if failed then
        return formatResponse(message,actionErrorFormats[action]) or formatResponse(message,errorFormats) or message
    end
    return formatResponse(message,noticeFormats[action]) or message
end
local function form(t) local fields={};for k,v in pairs(t) do fields[#fields+1]=url(k)..'='..url(v) end;return table.concat(fields,'&') end
local function target() if W.state then for _,i in ipairs(W.state.equipment) do if i.object==W.query.target then return i end end end end
local function compatible(item,skin)
    if not item or not skin then return false end
    if weapons[item.group] or weapons[skin.group] then return weapons[item.group] and weapons[skin.group] and item.group==skin.group end
    local a,b=item.slots,skin.slots
    while a>0 and b>0 do if a%2==1 and b%2==1 then return true end;a=math.floor(a/2);b=math.floor(b/2) end
    return false
end
local function icon(name,item)
    local path=WardrobeIcons and WardrobeIcons[item]
    show(name,path~=nil)
    if path then
        W.iconPaths=W.iconPaths or {}
        if W.iconPaths[name]~=path then
            widget(name):SetUIImage(0,path);widget(name):SetFlag('not_active');W.iconPaths[name]=path
        end
        W.iconRequests[#W.iconRequests+1]=name..':'..tostring(item)
    end
end
-- Palette colors are RGB numbers; -1 means no dye.
local function hex(color) return color and color>=0 and string.format('%06x',color) or nil end
local function dyeName(color)
    if color==-1 then return L('No dye') end
    local dye=W.dyes and W.dyes[color];return dye and dye.name or '#'..(hex(color) or '')
end
local function locked(d) return d.unlocked==false or d.dyeLocked end
local function preview()
    if not W.state then return end
    local items,count,lockedCount={},0,0;local wings=false
    for _,i in ipairs(W.state.equipment) do
        local d=W.drafts[i.object]
        if i.equipped and i.slot<131072 or d then
            local skin=d and d.skin and (d.skin~=0 and d.skin or i.item) or i.skin
            local color=hex(d and d.color or i.color)
            items[#items+1]=tostring(skin)..(color and ':'..color or '')
        end
        if d then count=count+1;if locked(d) then lockedCount=lockedCount+1 end;if i.group=='WING' then wings=true end end
    end
    if W.previewWing then items[#items+1]=tostring(W.previewWing);wings=true end
    W.previewSequence=W.previewSequence+1
    widget('NativePreview'):SetText(W.previewSequence..'|'..table.concat(items,',')..'|'..(wings and '1' or '0'))
    text('Draft',count==0 and 'Current equipment' or string.format(L('%d appearance changes'),count)..(lockedCount>0 and ' | '..string.format(L('%d locked'),lockedCount) or ''))
    enable('Apply',count>0 and lockedCount==0);show('RemoveLocked',lockedCount>0)
end
local function control(name,value) widget('NativeControl'):SetText(name..'|'..tostring(value or 0)) end
local function layoutPreviewActions()
    if not W.left or not W.bottom then return end
    local left,h=W.left,W.bottom
    if W.state and W.state.asmodian then
        local span,gap=left-44,6
        local w=math.floor((span-gap*2)/3)
        rect('Reset',24,h-94,w,26)
        rect('Mane',24+w+gap,h-94,w,26)
        rect('Apply',24+(w+gap)*2,h-94,span-(w+gap)*2,26)
    else
        rect('Reset',24,h-94,110,26)
        rect('Mane',24,h-94,1,26)
        rect('Apply',left-150,h-94,130,26)
    end
end
function WardrobeNative_Layout(width,height)
    if width<640 or height<480 then return end
    W.scale=GetUIScale and GetUIScale() or 1
    if type(W.scale)~='number' or W.scale<=0 then W.scale=1 end
    setrect(PrivateWardrobe,0,0,width,height)
    if PrivateWardrobe.SetCloseOffset then pcall(PrivateWardrobe.SetCloseOffset,PrivateWardrobe,4,1) end
    W.width,W.height=width,height;W.left=math.max(300,math.min(620,math.floor(width*.38)))
    -- Children are placed below the dialog's title band, so lay out in the
    -- client area (h) and keep the header row directly under the title.
    local h=height-math.floor(28*W.scale+.5);W.bottom=h
    local left,right,rx=W.left,width-W.left-30,W.left+18
    rect('LeftPanel',12,47,left-12,h-81);rect('RightPanel',rx,47,right,h-81)
    rect('Character',24,6,left-36,28);rect('Counts',rx,6,right-92,28);rect('Refresh',width-104,6,88,28)
    rect('Target',24,50,left-40,25);rect('Draft',24,h-155,left-40,23)
    local top,bottom=81,h-175
    rect('PreviewBounds',84,top,left-160,math.max(100,bottom-top))
    local step=math.min(88,math.max(50,(h-284)/5))
    for _,s in ipairs(slots) do
        local mask,side,row=s[1],s[2],s[3];local x,y
        x=side==0 and 22 or left-66;y=81+row*step
        rect('Slot'..mask,x,y,44,44);rect('SlotIcon'..mask,x+2,y+2,40,40)
        rect('SlotSelected'..mask,x,y,44,44)
    end
    local controls={'Left','Right','Zoom','Helmet','Combat','Wings'}
    for i,n in ipairs(controls) do rect(n,22+(i-1)*(left-38)/6,h-127,(left-50)/6,25) end
    layoutPreviewActions()
    rect('RemoveLocked',24,h-62,left-44,25);rect('MouseHint',24,h-34,left-44,20)
    local tabWidth=math.min(145,(right-18)/4)
    for i,n in ipairs({'Collection','Outfits','Inventory','Dyes'}) do rect(n,rx+10+(i-1)*tabWidth,56,tabWidth-3,28) end
    rect('Search',rx+10,92,right-250,28);rect('Clear',rx+right-233,92,68,28);rect('Filter',rx+right-158,92,148,28)
    for i in ipairs(categories) do rect('Category'..i,rx+10+(i-1)*(right-20)/7,128,(right-30)/7,27) end
    rect('Results',rx+10,162,right-150,22);rect('ClearTarget',rx+right-152,160,142,25)
    rect('Scroll',rx+10,191,right-20,math.max(65,h-420))
    W.columns=math.max(1,math.min(4,math.floor((right-38)/260)));W.cardWidth=math.floor((right-38)/W.columns)
    rect('Rows',0,0,right-40,math.ceil(36/W.columns)*66)
    for i=1,36 do
        local x,y=((i-1)%W.columns)*W.cardWidth,math.floor((i-1)/W.columns)*66
        rect('Row'..i,x,y,W.cardWidth-5,62);rect('Icon'..i,x+8,y+10,40,40)
        rect('Selected'..i,x+6,y+8,44,44)
        rect('Name'..i,x+58,y+8,W.cardWidth-70,27);rect('State'..i,x+58,y+36,W.cardWidth-70,20)
    end
    rect('Empty',rx+24,214,right-48,40)
    rect('Previous',rx+10,h-222,90,26);rect('Next',rx+right-100,h-222,90,26);rect('Page',rx+110,h-222,right-220,25)
    rect('Details',rx+10,h-186,right-20,95)
    for i,n in ipairs({'TryOn','Unlock','Restore'}) do rect(n,rx+10+(i-1)*(right-20)/3,h-81,(right-26)/3,29) end
    rect('SaveOutfit',rx+10,h-81,170,29);rect('DeleteOutfit',rx+190,h-81,130,29)
    rect('DyeAll',rx+10,h-81,1,29);rect('Palette',rx+right-200,128,190,27)
    rect('Status',rx+10,h-41,right-20,27)
    if _G.WardrobeConfirmShade then rect('ConfirmShade',0,0,width,h) end
    setrect(WardrobeConfirm,(width-460)/2,(h-300)/2,460,300)
    rect('ConfirmText',14,30,432,142);rect('ConfirmError',14,178,432,32)
    rect('OutfitName',18,139,422,28);rect('UnlockSource',18,140,422,28)
    rect('ConfirmCancel',234,237,95,30);rect('ConfirmAccept',337,237,105,30)
    -- Render re-places the view-specific action row (four buttons in Collection and Dyes).
    if W.state then WardrobeNative_Render();preview() end
end
local function receive(result,action)
    if result.error then
        local message=serverResponse(result.error,action,true)
        status(message);write('ConfirmError',message);return
    end
    W.state=result;W.query.page=result.page;W.query.target=result.target
    W.dyes={};for _,dye in ipairs(result.dyes or {}) do W.dyes[dye.color]=dye end
    if action then W.cache={} end
    for _,s in ipairs(result.skins) do W.skins[s.item]=s end
    for _,s in ipairs(result.outfitAppearances or {}) do W.skins[s.item]=s end
    if result.selected then W.skins[result.selected.item]=result.selected end
    if action then
        if action=='applyChanges' or action=='applyOutfit' or action=='restore' then W.drafts={};W.previewWing=nil end
        if action=='deleteOutfit' then W.selectedOutfit=nil end
        for _,d in pairs(W.drafts) do
            if d.skin and W.skins[d.skin] then d.unlocked=W.skins[d.skin].unlocked end
            if d.color and W.dyes[d.color] then d.dyeLocked=not W.dyes[d.color].unlocked end
        end
        WardrobeNative_CloseConfirm()
    end
    WardrobeNative_Render()
    status(result.notice and result.notice~='' and serverResponse(result.notice,action,false) or 'Wardrobe ready.')
    if action=='unlockAll' and result.notice and result.notice~='' and DisplayChatMessage then
        DisplayChatMessage(0,string.format(L('Wardrobe: %s'),serverResponse(result.notice,action,false)),.65,.85,1)
    end
    if action or not W.started then W.started=true;preview() end
end
function WardrobeNative_Fetch(extra)
    if W.busy then return end
    if extra and not W.state then return end
    W.sequence=W.sequence+1;local params={};for k,v in pairs(W.query) do params[k]=v end
    for k,v in pairs(extra or {}) do params[k]=v end
    -- Selection does not change the page. Mutations still send the selected skin.
    local q=W.query
    local key=table.concat({q.category,q.filter,q.page,q.target,q.q},'|')
    if not extra and W.pending and W.pending.key==key then return end
    local hit=W.cache[key]
    if not extra and hit and hit.expires>now() then W.pending=nil;widget('NativeTx'):SetText('');receive(hit.state);return end
    W.pending={sequence=W.sequence,key=key,action=extra and extra.action,since=now(),chunks={},bytes=0}
    if extra then params.request=W.state.request;W.busy=true;enable('ConfirmAccept',false) end
    widget('NativeTx'):SetText(W.sequence..'|'..(extra and 'P' or 'G')..'|'..form(params))
    status(extra and 'Updating Wardrobe...' or 'Loading appearances...')
end
local function unescapeByte(hex) return string.char(tonumber(hex,16)) end
local function receiveChunk(response)
    local n,offset,final,chunk=response:match('^(%d+)|(%d+)|([01])\n(.*)$')
    local pending=W.pending
    local finish
    if not n then
        n,offset,finish,final,chunk=response:match('^(%d+)|(%d+)|(%d+)|([01])|([^|]*)|$')
        if chunk then chunk=chunk:gsub('%%(%x%x)',unescapeByte) end
    end
    if not n or not pending then return end
    if tonumber(n)==0 and final=='1' then
        W.pending=nil;W.busy=false;enable('ConfirmAccept',true)
        local ok,result=pcall(WardrobeJSON.decode,chunk)
        local message=(ok and type(result)=='table' and result.error) and serverResponse(result.error,pending.action,true) or 'Invalid Wardrobe request.'
        status(message);write('ConfirmError',message);return
    end
    if tonumber(n)~=pending.sequence then return end
    if tonumber(offset)<pending.bytes then return end
    if tonumber(offset)~=pending.bytes or (finish and tonumber(finish)~=pending.bytes+#chunk) then
        pending.gap=true;return
    end
    if #chunk==0 or pending.bytes+#chunk>1048576 then
        W.pending=nil;W.busy=false;enable('ConfirmAccept',true);status('Wardrobe item data was incomplete. Refresh to retry.');return
    end
    pending.progress=now();pending.gap=nil
    pending.chunks[#pending.chunks+1]=chunk;pending.bytes=pending.bytes+#chunk
    if final~='1' then return end
    W.pending=nil;W.busy=false;enable('ConfirmAccept',true)
    local ok,result=pcall(WardrobeJSON.decode,table.concat(pending.chunks))
    if ok then
        if not result.error and not pending.action then
            local count=0
            for key,entry in pairs(W.cache) do
                if entry.expires<=now() then W.cache[key]=nil else count=count+1 end
            end
            if count>=12 then W.cache={} end
            W.cache[pending.key]={state=result,expires=now()+5}
        end
        receive(result,pending.action)
    else status('Wardrobe could not read its item data. Refresh to retry.') end
end
function WardrobeNative_Render(selectionOnly)
    if WardrobeTheme_Sync and WardrobeTheme_Sync() then selectionOnly=false end
    if not W.state then return end
    local state=W.state;local t=target()
    if selectionOnly and W.view=='collection' and W.rowData then
        for i,row in ipairs(W.rowData) do
            if row.item==W.renderedSkin or row.item==W.query.skin then
                WardrobeTheme_Button(widget('Row'..i),row.item==W.query.skin,false,true)
            end
        end
    else
        W.rowData={};W.slotData={};W.hoverData={};W.iconRequests={}
        write('Character',string.format(L('%s | Equipped appearances'),state.character))
        write('Counts',string.format(L('%d / %d appearances | %d Appearance Unlock | %s'),state.unlocked,state.total,state.tickets,
            state.palette and L('Full palette') or string.format(L('%d / %d dyes'),state.dyesUnlocked or 0,state.dyesTotal or 0)))
        write('Target',t and t.name or L('Select equipment'))
        local nativeWorn={}
        if GetPlayerEquip then local ok,data=pcall(GetPlayerEquip);if ok and type(data)=='string' then for slot,item in data:gmatch('(%d+):(%d+)') do nativeWorn[2^tonumber(slot)]=tonumber(item) end end end
        for _,s in ipairs(slots) do
            local mask=s[1];local found
            for _,item in ipairs(state.equipment) do if item.equipped and (item.slot==mask or mask==1 and item.slot==3 or mask==131072 and item.slot==393216) then found=item;break end end
            W.slotData[mask]=found
            W.hoverData[mask]=found or nativeWorn[mask] and {item=nativeWorn[mask]}
            local d=found and W.drafts[found.object];icon('SlotIcon'..mask,d and (d.skin~=0 and d.skin or found.item) or found and found.skin or nativeWorn[mask])
            widget('Slot'..mask):SetTooltip(found and '' or L('No appearance equipment in this slot'))
            show('SlotSelected'..mask,found and found.object==W.query.target)
            enable('Slot'..mask,W.hoverData[mask]~=nil)
        end
        local rows,pages,page
        if W.view=='collection' then rows=state.skins;pages=state.pages;page=state.page
        elseif W.view=='dyes' then
            rows={};for _,dye in ipairs(state.dyes or {}) do if dye.name:lower():find(W.query.q:lower(),1,true) then rows[#rows+1]=dye end end
            pages=math.max(1,math.ceil(#rows/36));page=math.min(W.localPage,pages)
        elseif W.view=='inventory' then
            rows={};for _,item in ipairs(state.equipment) do if not item.equipped and item.name:lower():find(W.query.q:lower(),1,true) then rows[#rows+1]=item end end
            pages=math.max(1,math.ceil(#rows/36));page=math.min(W.localPage,pages)
        else rows={};for _,outfit in ipairs(state.outfits) do if outfit.name:lower():find(W.query.q:lower(),1,true) then rows[#rows+1]=outfit end end;pages=math.max(1,math.ceil(#rows/36));page=math.min(W.localPage,pages) end
        W.localPage=page;show('Empty',#rows==0);text('Empty',W.view=='outfits' and 'No saved outfits' or W.view=='inventory' and 'No matching equipment' or W.view=='dyes' and 'No matching dyes' or 'No matching appearances')
        for i=1,36 do
            local row=rows[(W.view=='collection' and 0 or (page-1)*36)+i];W.rowData[i]=row
            show('Row'..i,row~=nil);show('Name'..i,row~=nil);show('State'..i,row~=nil)
            local selected=row and (W.view=='collection' and row.item==W.query.skin or W.view=='inventory' and row.object==W.query.target
                or W.view=='outfits' and W.selectedOutfit and row.name==W.selectedOutfit.name or W.view=='dyes' and row.color==W.selectedDye)
            show('Selected'..i,false)
            if row then WardrobeTheme_Button(widget('Row'..i),selected,false,true) end
            if row then
                icon('Icon'..i,row.skin or row.item);write('Name'..i,row.name)
                text('State'..i,W.view=='collection' and (row.unlocked and 'Unlocked' or #row.sources>0 and (canUnlock(state) and 'Ready to unlock' or 'Needs Appearance Unlock') or 'Locked') or W.view=='inventory' and row.type
                    or W.view=='dyes' and (row.unlocked and 'In palette' or #row.sources>0 and 'Ready to register' or 'Not registered') or 'Saved Outfit')
                widget('Row'..i):SetTooltip('')
            else show('Icon'..i,false) end
        end
        rect('Rows',0,0,W.width-W.left-70,math.ceil(math.min(36,#rows)/W.columns)*66)
        text('Page',page..' / '..pages);enable('Previous',page>1);enable('Next',page<pages);W.pages=pages
        write('Results',string.format(L(W.view=='collection' and '%d appearances' or W.view=='inventory' and '%d equipment items' or W.view=='dyes' and '%d palette dyes' or '%d saved outfits'),W.view=='collection' and state.results or #rows))
        for i in ipairs(categories) do show('Category'..i,W.view=='collection') end
        for i,name in ipairs(categories) do WardrobeTheme_Button(widget('Category'..i),name==W.query.category,false) end
        for name,view in pairs({Collection='collection',Outfits='outfits',Inventory='inventory',Dyes='dyes'}) do WardrobeTheme_Button(widget(name),view==W.view,false) end
        show('Filter',W.view=='collection');show('ClearTarget',W.view=='collection' and t~=nil)
        local icons=table.concat(W.iconRequests,',')
        if icons~=W.lastIcons then widget('NativeIcons'):SetText(icons);W.lastIcons=icons end
    end
    W.renderedSkin=W.query.skin
    local accent=(WardrobeTheme and WardrobeTheme.accent) or '#a6d9ff'
    local skin=W.skins[W.query.skin];local outfit=W.selectedOutfit
    local description=(skin and '<font color="'..accent..'">'..esc(skin.name)..'</font><br>'..esc(L(skin.category))..' | '..esc(L(skin.type))..'<br>'..L(skin.unlocked and 'Unlocked' or 'Locked appearance')
        or L('Select equipment, then choose an appearance.'))..'<br>'..L('Double-click an appearance to try it on.')
    if W.view=='collection' and skin and not skin.unlocked and #skin.sources>0 and not canUnlock(state) then
        description=esc(skin.name)..'<br>'..esc(L(skin.category))..' | '..esc(L(skin.type))..'<br>'..L('You need one Appearance Unlock item.')..'<br>'..L('Free with your Shugo Trade Charter.')
    end
    if W.view=='inventory' and t then description=esc(t.name)..'<br>'..esc(L(t.type))..'<br>'..L('Select Collection to choose a skin.') end
    if W.view=='outfits' then description=outfit and esc(outfit.name)..'<br>'..L('Try on this outfit, then Apply Changes.') or L('Save your equipped appearances as an outfit.') end
    local dye=W.view=='dyes' and W.dyes[W.selectedDye]
    if W.view=='dyes' then
        local worn=t and (t.color>=0 and dyeName(t.color) or L('No dye')) or nil
        description=(dye and '<font color="#'..dye.hex..'">&#9608;&#9608;&#9608;&#9608;&#9608;&#9608;</font> <font color="'..accent..'">'..esc(dye.name)..'</font><br>'
            ..L(dye.unlocked and 'In your account palette. Dyeing is free.' or #dye.sources>0 and 'Register a dye from your Inventory to keep this color.' or 'Not registered. You can still try it on.')
            or L('Select a color, then Try On.'))..'<br>'..(t and esc(t.name)..' | '..esc(worn)..(t.dyeable and '' or ' | '..L('Cannot be dyed')) or L('Select equipment, or use Try On All.'))
    end
    text('Details',description)
    text('Unlock',W.view=='dyes' and 'Register Dye' or 'Unlock Appearance');text('Restore',W.view=='dyes' and 'Remove Dye' or 'Restore Appearance')
    local ready=state.ready or 0
    -- Narrow windows keep the count but drop the second word.
    local readyLabel=(W.width-W.left-62)/4/(W.scale or 1)<170 and 'Unlock All (%d)' or 'Unlock All Ready (%d)'
    if ready>0 then write('UnlockAll',string.format(L(readyLabel),ready)) else text('UnlockAll','Unlock All Ready') end
    show('TryOn',W.view~='inventory');show('Unlock',W.view=='collection' or W.view=='dyes');show('Restore',W.view~='outfits')
    show('UnlockAll',W.view=='collection')
    show('SaveOutfit',W.view=='outfits');show('DeleteOutfit',W.view=='outfits');show('DyeAll',W.view=='dyes')
    show('Palette',W.view=='dyes' and not state.palette and (state.paletteItems or 0)>0)
    if W.view=='dyes' then
        local rx,right=W.left+18,W.width-W.left-30
        for i,n in ipairs({'TryOn','DyeAll','Unlock','Restore'}) do rect(n,rx+10+(i-1)*(right-20)/4,W.bottom-81,(right-32)/4,29) end
    elseif W.view=='outfits' then
        local rx,right=W.left+18,W.width-W.left-30
        rect('SaveOutfit',rx+10,W.bottom-81,(right-26)/3,29)
        rect('DeleteOutfit',rx+10+(right-20)/3,W.bottom-81,(right-26)/3,29)
        rect('TryOn',rx+10+2*(right-20)/3,W.bottom-81,(right-26)/3,29)
    elseif W.view=='collection' then
        local rx,right=W.left+18,W.width-W.left-30
        for i,n in ipairs({'TryOn','Unlock','UnlockAll','Restore'}) do rect(n,rx+10+(i-1)*(right-20)/4,W.bottom-81,(right-32)/4,29) end
    else
        local rx,right=W.left+18,W.width-W.left-30
        for i,n in ipairs({'TryOn','Unlock','Restore'}) do rect(n,rx+10+(i-1)*(right-20)/3,W.bottom-81,(right-26)/3,29) end
    end
    enable('TryOn',W.view=='outfits' and outfit~=nil or W.view=='collection' and skin~=nil or dye and t~=nil and t.dyeable)
    enable('DyeAll',dye);enable('Palette',true)
    if W.view=='dyes' then enable('Unlock',dye and not dye.unlocked and #dye.sources>0);enable('Restore',t and (t.color>=0 or W.drafts[t.object] and W.drafts[t.object].color))
    else enable('Unlock',skin~=nil and not skin.unlocked and #skin.sources>0 and canUnlock(state));enable('Restore',t and t.skin~=t.item) end
    layoutPreviewActions()
    local isAsmo=state.asmodian==true
    show('Mane',isAsmo)
    if isAsmo then
        local maneW=math.floor((W.left-56)/3)/(W.scale or 1)
        local hide=state.hideMane==true
        text('Mane',maneW<145 and (hide and 'Mane: Hidden' or 'Mane: Shown') or (hide and 'Back Mane: Hidden' or 'Back Mane: Shown'))
        widget('Mane'):SetTooltip(L('Toggle your Asmodian back mane and tail (saved immediately)'))
        WardrobeTheme_Button(widget('Mane'),hide,false)
        enable('Mane',true)
    end
    enable('UnlockAll',ready>0 and canUnlock(state))
    enable('DeleteOutfit',outfit~=nil);enable('SaveOutfit',true)
end
function WardrobeNative_CloseConfirm(fromCancelKey)
    if fromCancelKey then W.confirmClosedTick=W.timerTicks or 0 end
    if _G.WardrobeConfirmShade then show('ConfirmShade',false) end
    if _G.WardrobeConfirm then WardrobeConfirm:Hide() end
    W.confirm=nil;W.overwrite=false;W.lastOutfitName=nil;control('input',1)
end
local function confirm(title,body,action)
    if W.busy or not _G.WardrobeConfirm then return end
    local accent=(WardrobeTheme and WardrobeTheme.accent) or '#a6d9ff'
    W.confirm=action;write('ConfirmText','<font color="'..accent..'">'..esc(L(title))..'</font><br><br>'..L(body));text('ConfirmError','')
    show('OutfitName',false);show('UnlockSource',false);enable('ConfirmAccept',true)
    if _G.WardrobeConfirmShade then show('ConfirmShade',true) end
    WardrobeConfirm:Show();control('input',0)
end
-- A draft holds a skin change, a dye change, or both. Dropping both removes it.
local function draft(item,skin,color)
    local d=W.drafts[item.object] or {object=item.object,expected=item.skin,expectedColor=item.color}
    if skin~=nil then
        if skin==false or skin.item==item.skin then d.skin=nil;d.name=nil;d.unlocked=nil
        else d.skin=skin.item;d.name=skin.name;d.unlocked=skin.unlocked end
    end
    if color~=nil then
        if color==false or color==item.color then d.color=nil;d.dyeLocked=nil
        else d.color=color;d.dyeLocked=color~=-1 and not (W.dyes[color] and W.dyes[color].unlocked) end
    end
    W.drafts[item.object]=(d.skin or d.color) and d or nil
end
local function stage(item,skin)
    if not compatible(item,skin) then status('Select compatible equipment for this appearance.');return false end
    draft(item,skin);return true
end
local function draftName(item,d)
    local parts={}
    if d.skin then parts[#parts+1]=d.name or item.name end
    if d.color then parts[#parts+1]=dyeName(d.color) end
    return item.name..' | '..table.concat(parts,' | ')
end
-- Double-clicking a card tries it on. The native GAME_UI_LBUTTON_DBLCLICK event
-- and a second OnClick on the same card can both report one gesture; act once.
local function clickedTwice(row)
    local last=W.lastRowClick
    return last~=nil and last.item==W.rowData[row] and last.row==row and last.view==W.view and now()-last.at<=DOUBLE_CLICK
end
function WardrobeNative_TryOnRow(row)
    local item=W.rowData and W.rowData[row]
    if not item or W.view=='inventory' or W.busy or W.confirm then return end
    local done=W.lastTryOn
    if done and done.item==item and done.row==row and done.view==W.view and now()-done.at<=DOUBLE_CLICK then return end
    W.lastTryOn={item=item,row=row,view=W.view,at=now()};W.lastRowClick=nil
    if W.view=='collection' then W.query.skin=item.item elseif W.view=='dyes' then W.selectedDye=item.color else W.selectedOutfit=item end
    WardrobeNative_Click('WardrobeTryOn')
end
function WardrobeNative_Click(name)
    g_AddonName='RelicCalc'
    if name=='WardrobeConfirmCancel' then WardrobeNative_CloseConfirm();return end
    if W.busy then return end
    if name=='WardrobeConfirmAccept' then if W.confirm then W.confirm() end;return end
    if W.confirm then return end
    if name=='WardrobeRefresh' then W.pending=nil;W.cache={};W.started=false;WardrobeNative_Fetch();return end
    local mask=tonumber(name:match('^WardrobeSlot(%d+)$'))
    if mask and W.slotData and W.slotData[mask] then
        W.query.target=W.slotData[mask].object;W.query.page=1
        if W.view=='dyes' then WardrobeNative_Render() else W.view='collection';WardrobeNative_Fetch() end;return
    end
    local category=tonumber(name:match('^WardrobeCategory(%d+)$'))
    if category then W.query.category=categories[category];W.query.target=0;W.query.page=1;WardrobeNative_Fetch();return end
    local row=tonumber(name:match('^WardrobeRow(%d+)$'))
    if row and W.rowData[row] then
        local item=W.rowData[row]
        if clickedTwice(row) then return WardrobeNative_TryOnRow(row) end
        W.lastRowClick={item=item,row=row,view=W.view,at=now()}
        if W.view=='collection' then W.query.skin=item.item
        elseif W.view=='inventory' then W.query.target=item.object;W.query.page=1;W.view='collection';WardrobeNative_Fetch();return
        elseif W.view=='dyes' then W.selectedDye=item.color
        else W.selectedOutfit=item end
        WardrobeNative_Render(true);return
    end
    local views={WardrobeCollection='collection',WardrobeInventory='inventory',WardrobeOutfits='outfits',WardrobeDyes='dyes'}
    if views[name] then W.view=views[name];W.localPage=1;widget('Scroll'):SetVScrollValue(0);WardrobeNative_Render();return end
    if name=='WardrobeClear' then
        widget('Search'):SetText('');W.lastSearch='';W.searchAt=nil;W.query.q='';W.query.page=1;W.localPage=1
        widget('Scroll'):SetVScrollValue(0)
        if W.view=='collection' then WardrobeNative_Fetch() else WardrobeNative_Render() end
        return
    end
    if name=='WardrobeClearTarget' then W.query.target=0;W.query.page=1;WardrobeNative_Fetch();return end
    if name=='WardrobePrevious' or name=='WardrobeNext' then
        local delta=name=='WardrobeNext' and 1 or -1
        if W.view=='collection' then W.query.page=math.max(1,math.min(W.pages,W.query.page+delta));WardrobeNative_Fetch()
        else W.localPage=math.max(1,math.min(W.pages,W.localPage+delta));WardrobeNative_Render() end
        widget('Scroll'):SetVScrollValue(0);return
    end
    local controls={WardrobeLeft='left',WardrobeRight='right',WardrobeZoom='zoom',WardrobeHelmet='helmet',WardrobeCombat='combat',WardrobeWings='wings'}
    if controls[name] then
        local c=controls[name];if c=='wings' then W.wings=not W.wings;control(c,W.wings and 1 or 0)
        elseif c=='left' or c=='right' then control(c,1);W.releaseControl=c;W.releaseAt=now()+.15 else control(c,1) end;return
    end
    if name=='WardrobeReset' then W.drafts={};W.previewWing=nil;control('camera-reset',1);preview();WardrobeNative_Render();return end
    if name=='WardrobeMane' and W.state and W.state.asmodian then WardrobeNative_Fetch({action='toggleMane'});return end
    if name=='WardrobeRemoveLocked' then
        for id,d in pairs(W.drafts) do
            if d.unlocked==false then d.skin=nil;d.name=nil;d.unlocked=nil end
            if d.dyeLocked then d.color=nil;d.dyeLocked=nil end
            if not d.skin and not d.color then W.drafts[id]=nil end
        end;preview();WardrobeNative_Render();return
    end
    local skin=W.skins[W.query.skin];local t=target()
    local dye=W.view=='dyes' and W.dyes[W.selectedDye]
    if W.view=='dyes' then
        if name=='WardrobeTryOn' and dye then
            if not t or not t.dyeable then status('Select equipment that can be dyed.');return end
            draft(t,nil,dye.color);preview();WardrobeNative_Render();return
        end
        if name=='WardrobeDyeAll' and dye then
            local dyed=0;for _,i in ipairs(W.state.equipment) do if i.equipped and i.dyeable and i.slot<131072 then draft(i,nil,dye.color);dyed=dyed+1 end end
            if dyed==0 then status('Equip items that can be dyed.') end;preview();WardrobeNative_Render();return
        end
        if name=='WardrobeRestore' and t then draft(t,nil,-1);preview();WardrobeNative_Render();return end
        if name=='WardrobeUnlock' and dye and not dye.unlocked and #dye.sources>0 then
            confirm('Register Dye',string.format(L('Register %s to your account palette?<br>Consumes 1 dye. Every character on your account can then use this color freely.'),esc(dye.name)),function()
                local i=math.floor(widget('UnlockSource'):GetValue())+1;local source=dye.sources[i]
                if source then WardrobeNative_Fetch({action='registerDye',source=source.object}) end
            end)
            widget('UnlockSource'):ClearItem();for _,source in ipairs(dye.sources) do widget('UnlockSource'):AddItem(string.format(L('%s | %d in Inventory'),source.name,source.count)) end
            widget('UnlockSource'):SetValue(0);show('UnlockSource',true);return
        end
        if name=='WardrobePalette' then
            confirm('Unlock Palette','Use your Aether Palette?<br>Every dye color opens for your whole account.',function() WardrobeNative_Fetch({action='unlockPalette'}) end);return
        end
    end
    if name=='WardrobeTryOn' and W.view=='collection' and skin then
        if not t then for _,i in ipairs(W.state.equipment) do if i.equipped and compatible(i,skin) then t=i;break end end end
        if t then if stage(t,skin) then preview();WardrobeNative_Render() end
        elseif skin.group=='WING' then W.previewWing=skin.item;preview();status('Wings previewed. Select equipped wings to apply an appearance.')
        else status('Select compatible equipment first.') end;return
    end
    if name=='WardrobeTryOn' and W.view=='outfits' and W.selectedOutfit then
        local ok,saved=pcall(WardrobeJSON.decode,W.selectedOutfit.skins_json);if not ok then status('This saved outfit could not load.');return end
        local okDyes,dyes=pcall(WardrobeJSON.decode,W.selectedOutfit.dyes_json or '{}');if not okDyes then dyes={} end
        local function worn(slot) for _,i in ipairs(W.state.equipment) do if i.equipped and i.slot==tonumber(slot) then return i end end end
        W.drafts={}
        for slot,appearance in pairs(saved) do
            local item=worn(slot);local s=W.skins[appearance]
            if not item or appearance~=0 and not compatible(item,s) then W.drafts={};preview();WardrobeNative_Render();status('Equip compatible items for every saved outfit slot.');return end
            if appearance==0 then draft(item,{item=item.item,name=item.name,unlocked=true}) else draft(item,s) end
        end
        -- Outfits saved before dyes have no dye entries and keep the current dyes.
        for slot,color in pairs(dyes) do
            local item=worn(slot)
            if not item then W.drafts={};preview();WardrobeNative_Render();status('Equip compatible items for every saved outfit slot.');return end
            draft(item,nil,color)
        end
        preview();WardrobeNative_Render();return
    end
    if name=='WardrobeRestore' and t then draft(t,{item=t.item,name=L('Original appearance'),unlocked=true});preview();WardrobeNative_Render();return end
    if name=='WardrobeUnlock' and skin and not skin.unlocked and #skin.sources>0 then
        if not canUnlock(W.state) then status('You need one Appearance Unlock item.');return end
        confirm('Unlock Appearance',string.format(L(W.state.freeUnlock and 'Unlock %s for your account?<br>Free with your Shugo Trade Charter. Your equipment is kept.'
            or 'Unlock %s for your account?<br>Consumes 1 Appearance Unlock. Your equipment is kept.'),esc(skin.name)),function()
            local i=math.floor(widget('UnlockSource'):GetValue())+1;local source=skin.sources[i]
            if source then WardrobeNative_Fetch({action='unlock',source=source.object,skin=skin.item}) end
        end)
        widget('UnlockSource'):ClearItem();for _,source in ipairs(skin.sources) do widget('UnlockSource'):AddItem(source.name..' | '..L(source.equipped and 'Equipped' or 'Inventory')) end
        widget('UnlockSource'):SetValue(0);show('UnlockSource',true);return
    end
    if name=='WardrobeUnlockAll' and W.view=='collection' then
        local ready,tickets=W.state.ready or 0,W.state.tickets or 0
        if ready==0 then status('No appearances are ready to unlock.');return end
        if not canUnlock(W.state) then status('You need one Appearance Unlock item.');return end
        local body
        if W.state.freeUnlock then
            body=ready==1 and L('Unlock 1 ready appearance for your account?<br>Free with your Shugo Trade Charter. Your equipment is kept.')
                or string.format(L('Unlock all %d ready appearances for your account?<br>Free with your Shugo Trade Charter. Your equipment is kept.'),ready)
        elseif tickets>=ready then
            body=ready==1 and L('Unlock 1 ready appearance for your account?<br>Consumes 1 Appearance Unlock. Your equipment is kept.')
                or string.format(L('Unlock all %d ready appearances for your account?<br>Consumes %d Appearance Unlocks. Your equipment is kept.'),ready,ready)
        else
            body=string.format(L('Unlock %d of %d ready appearances for your account?<br>Your Appearance Unlocks cover %d of them, first by name. Your equipment is kept.'),tickets,ready,tickets)
        end
        confirm('Unlock All Ready',body,function() WardrobeNative_Fetch({action='unlockAll'}) end);return
    end
    if name=='WardrobeApply' then
        local changes,names={},{}
        for _,d in pairs(W.drafts) do if locked(d) then status('Unlock skins and register dyes, or remove them, before applying changes.');return end
            local fields={string.format('"object":%d',d.object)}
            -- Skin 0 restores the item's own appearance on the server.
            if d.skin then local item;for _,i in ipairs(W.state.equipment) do if i.object==d.object then item=i end end
                fields[#fields+1]=string.format('"skin":%d,"expected":%d',item and d.skin==item.item and 0 or d.skin,d.expected) end
            if d.color then fields[#fields+1]=string.format('"color":%d,"expectedColor":%d',d.color,d.expectedColor) end
            local item;for _,i in ipairs(W.state.equipment) do if i.object==d.object then item=i end end
            changes[#changes+1]='{'..table.concat(fields,',')..'}';names[#names+1]=esc(item and draftName(item,d) or d.name or '')
        end
        if #changes==0 then return end
        confirm('Apply Changes',table.concat(names,'<br>')..'<br><br>'..L('Apply these appearances? Equipment stats are kept. Palette dyes are free.'),function() WardrobeNative_Fetch({action='applyChanges',changes='['..table.concat(changes,',')..']'}) end);return
    end
    if name=='WardrobeSaveOutfit' then
        confirm('Save Current Outfit','Save your equipped appearances and dyes. Remodeled skins must be unlocked; dyes outside your palette are not saved.',function()
            local outfit=widget('OutfitName'):GetText():gsub('^%s+',''):gsub('%s+$','')
            if #outfit==0 then text('ConfirmError','Enter an outfit name.');return end
            if not W.overwrite then for _,o in ipairs(W.state.outfits) do if o.name:lower()==outfit:lower() then W.overwrite=true;text('ConfirmError','An outfit with this name exists. Confirm again to replace it.');return end end end
            WardrobeNative_Fetch({action='saveOutfit',name=outfit})
        end);W.lastOutfitName='';W.overwrite=false;widget('OutfitName'):SetText('');show('OutfitName',true);widget('OutfitName'):SetFocus();return
    end
    if name=='WardrobeDeleteOutfit' and W.selectedOutfit then local o=W.selectedOutfit;confirm('Delete Outfit',string.format(L('Delete %s? Unlocked appearances are kept.'),esc(o.name)),function() WardrobeNative_Fetch({action='deleteOutfit',name=o.name}) end) end
end
local function hoverItem(name)
    local mask=tonumber(tostring(name):match('^WardrobeSlot(%d+)$'))
    local row=tonumber(tostring(name):match('^WardrobeRow(%d+)$'))
    local item=mask and W.hoverData and W.hoverData[mask] or row and W.rowData and W.rowData[row]
    local query=not W.confirm and item and (item.item or item.skin) and
        (item.tooltip or 'item='..tostring(item.item or item.skin)..'&count=1&enchant_count=0&authorize_count=0') or 'clear'
    if query~=W.hoverQuery then widget('NativeHover'):SetText(query);W.hoverQuery=query end
end
local function wardrobeEvent(event,...)
    g_AddonName='RelicCalc';local name=select(1,...)
    if event=='GAME_UI_COMBOBOX_SEL' and name=='WardrobeFilter' then W.lastFilter=widget('Filter'):GetValue();W.query.filter=filters[math.floor(W.lastFilter)+1] or 'unlocked';W.query.page=1;WardrobeNative_Fetch()
    elseif event=='GAME_UI_EDITBOX_CHANGED' and name=='WardrobeSearch' then W.searchAt=now()+.25
    elseif event=='GAME_UI_LBUTTON_DBLCLICK' then
        local source=tostring(name or '')
        local row=tonumber(source:match('^WardrobeRow(%d+)$') or source:match('^WardrobeIcon(%d+)$') or source:match('^WardrobeName(%d+)$') or source:match('^WardrobeState(%d+)$'))
        -- Only the card the first click selected, so a click that switched views cannot try on another card.
        if row and clickedTwice(row) and PrivateWardrobe:IsVisible()==1 then WardrobeNative_TryOnRow(row) end
    elseif event=='GAME_UI_CANCEL_KEY_PRESSED' then
        if WardrobeConfirm:IsVisible()==1 then WardrobeNative_CloseConfirm(true)
        elseif W.confirmClosedTick~=nil and W.confirmClosedTick==(W.timerTicks or 0) then W.confirmClosedTick=nil
        else PrivateWardrobe:Hide() end
    elseif event=='ADDON_TIMER' then
        W.clock=now()+.05;W.confirmClosedTick=nil
        if PrivateWardrobe:IsVisible()==1 then
            local meta=widget('NativeMeta'):GetText();local width,height,seq,ready=meta:match('^(%d+)|(%d+)|(%d+)|(%d+)')
            hoverItem(meta:match('^[^|]+|[^|]+|[^|]+|[^|]+|[^|]+|(.*)$') or '')
            local search=widget('Search'):GetText()
            if search~=W.lastSearch then W.lastSearch=search;W.searchAt=now()+.25 end
            local filter=widget('Filter'):GetValue()
            if filter~=W.lastFilter then W.lastFilter=filter;W.query.filter=filters[math.floor(filter)+1] or 'unlocked';W.query.page=1;WardrobeNative_Fetch() end
            if meta=='unsupported' then status('This client version does not support native Wardrobe.');end
            if width and (tonumber(width)~=W.width or tonumber(height)~=W.height or GetUIScale and GetUIScale()~=W.scale) then WardrobeNative_Layout(tonumber(width),tonumber(height)) end
            if seq=='0' and W.started and W.previewAck then
                W.previewAck=nil;W.lastIcons=nil;preview();WardrobeNative_Render()
            elseif seq and tonumber(seq)==W.previewSequence and ready=='1' then W.previewAck=true end
            if seq and tonumber(seq)>0 and tonumber(seq)==W.previewSequence and ready=='0' then status('Character preview could not load. Refresh Wardrobe to retry.') end
            for index=0,15 do
                local channel=widget('NativeRx'..(index==0 and '' or index))
                local response=channel:GetText()
                if #response>0 then channel:SetText('');receiveChunk(response) end
            end
            local p=W.pending
            if p and p.since and (p.gap or now()-(p.progress or p.since)>.45) and (p.replays or 0)<4
                and widget('NativeTx'):GetText()=='' then
                -- Request missing bytes from the native result, including after a POST.
                widget('NativeTx'):SetText(p.sequence..'|R|'..p.bytes)
                p.gap=nil;p.progress=now();p.replays=(p.replays or 0)+1
            end
            if W.pending and W.pending.since and now()-W.pending.since>=15 then
                W.pending=nil;W.busy=false;enable('ConfirmAccept',true)
                local msg='Wardrobe request timed out. Refresh to retry.'
                status(msg);write('ConfirmError',msg)
            end
            if W.confirm and WardrobeConfirm:IsVisible()~=1 then WardrobeNative_CloseConfirm() end
            if W.confirm and widget('OutfitName'):IsVisible()==1 then
                local currentName=widget('OutfitName'):GetText()
                if currentName~=W.lastOutfitName then W.lastOutfitName=currentName;W.overwrite=false end
            end
            if AFCore and AFCore.KeyPoll then
                local mask=AFCore.KeyPoll('PrivateWardrobe')
                if mask and mask%2==1 then
                    if WardrobeConfirm:IsVisible()==1 and W.confirm then
                        WardrobeNative_Click('WardrobeConfirmAccept')
                    else
                        W.searchAt=nil;W.query.q=widget('Search'):GetText();W.lastSearch=W.query.q;W.query.page=1;W.localPage=1
                        if W.view=='collection' then WardrobeNative_Fetch() else WardrobeNative_Render() end
                    end
                end
            end
            if AFCore and AFCore.Wheel and WardrobeConfirm:IsVisible()~=1 then
                local delta=AFCore.Wheel('PrivateWardrobe')
                if delta and delta~=0 then
                    local sc=widget('Scroll')
                    if sc and sc.SetVScrollValue then
                        local cur=sc.GetVScrollValue and tonumber(sc:GetVScrollValue()) or 0
                        sc:SetVScrollValue(math.max(0,cur-delta*66))
                    end
                end
            end
            if W.searchAt and now()>=W.searchAt then W.searchAt=nil;W.query.q=widget('Search'):GetText();W.query.page=1;W.localPage=1;if W.view=='collection' then WardrobeNative_Fetch() else WardrobeNative_Render() end end
            if W.releaseAt and now()>=W.releaseAt then control(W.releaseControl,0);W.releaseAt=nil end
        else
            if W.opened then
                W.opened=false;W.started=false;W.pending=nil;W.busy=false;WardrobeNative_CloseConfirm()
                if AFDialog_Closed then AFDialog_Closed('PrivateWardrobe') end
            end
        end
    end
end
-- Timer ownership lives on AFHTop (Lifecycle.lua); keep these global wrappers for Compat/diagnostics.
function WardrobeNative_ResumeTimer()
    g_AddonName='RelicCalc'
    if AF_ResumeTimer then AF_ResumeTimer()
    elseif _G.PrivateWardrobe and PrivateWardrobe.ResetTimer then PrivateWardrobe:ResetTimer();PrivateWardrobe:SetTimer(.05) end
    W.timerResumes=(W.timerResumes or 0)+1
end
function WardrobeNative_TimerStatus()
    if AF_TimerStatus then
        local ticks,resumes,why=AF_TimerStatus()
        return ticks or W.timerTicks or 0,resumes or W.timerResumes or 0,why or W.timerError
    end
    return W.timerTicks or 0,W.timerResumes or 0,W.timerError
end
function WardrobeNative_ResetDialog()
    W.opened=false;W.started=false;W.pending=nil;W.busy=false;W.confirm=nil;W.overwrite=false
    W.lastOutfitName=nil;W.lastFilter=0;W.lastSearch='';W.lastRowClick=nil;W.lastTryOn=nil
    W.searchAt=nil;W.releaseAt=nil;W.releaseControl=nil;W.pendingOpen=nil
    W.iconPaths={};W.hoverQuery=nil;W.width=nil;W.height=nil;W.scale=nil
    if WardrobeTheme then WardrobeTheme.images={} end
end
function WardrobeNative_OnEvent(event,...)
    g_AddonName='RelicCalc'
    if not _G.PrivateWardrobe then return end
    if event=='PLAYER_ENTERING_WORLD' then WardrobeNative_ResumeTimer();return end
    if event~='ADDON_TIMER' then return wardrobeEvent(event,...) end
    -- AFHTop re-arms the single shared 0.05s timer; never create a second chain here.
    W.timerTicks=(W.timerTicks or 0)+1
    local ok,why=pcall(wardrobeEvent,event,...)
    if not ok then
        local message=tostring(why)
        if message~=W.timerError then DisplayChatMessage(0,string.format(L('Wardrobe update: %s'),message),.91,.63,.56) end
        W.timerError=message
    else W.timerError=nil end
end
local STATIC_LABELS={
    Target='Select equipment',Draft='Current equipment',Status='Loading Wardrobe...',
    MouseHint='Drag: rotate | Right-drag: move | Wheel: zoom',Empty='No matching appearances',
    Refresh='Refresh',Collection='Collection',Outfits='Saved Outfits',Inventory='Inventory',Dyes='Dyes',
    Clear='Clear',Previous='Previous',Next='Next',TryOn='Try On',DyeAll='Try On All',
    Palette='Unlock Palette',Unlock='Unlock Appearance',UnlockAll='Unlock All Ready',Restore='Restore Appearance',
    Reset='Reset Preview',Mane='Back Mane',RemoveLocked='Remove Locked Skins',Apply='Apply Changes',
    SaveOutfit='Save Current Outfit',DeleteOutfit='Delete Outfit',ClearTarget='All Equipment Types',
    Left='Left',Right='Right',Zoom='Zoom',Helmet='Helmet',Combat='Combat',Wings='Wings',
    ConfirmCancel='Cancel',ConfirmAccept='Confirm',
}
local SLOT_TOOLTIPS={
    [1]='Main Hand',[2]='Off Hand',[4]='Headwear',[2048]='Shoulder Armor',[8]='Chest Armor',
    [16]='Gloves',[4096]='Leg Armor',[32768]='Wings',[32]='Boots',
}
local function localizeWardrobeLabels()
    local title=L('Wardrobe')
    if title~='Wardrobe' then PrivateWardrobe:SetText(title) end
    for name,source in pairs(STATIC_LABELS) do
        local caption=L(source)
        if caption~=source then write(name,caption) end
    end
    for i,source in ipairs(categories) do
        local caption=L(source)
        if caption~=source then write('Category'..i,caption) end
    end
    for mask,source in pairs(SLOT_TOOLTIPS) do
        local tip=L(source)
        if tip~=source then widget('Slot'..mask):SetTooltip(tip) end
    end
end
function WardrobeNative_OnLoad()
    g_AddonName='RelicCalc'
    for _,e in ipairs({'GAME_UI_COMBOBOX_SEL','GAME_UI_EDITBOX_CHANGED','GAME_UI_LBUTTON_DBLCLICK','GAME_UI_CANCEL_KEY_PRESSED','ADDON_TIMER','PLAYER_ENTERING_WORLD'}) do PrivateWardrobe:RegisterEvent(e) end
    for _,name in ipairs({'NativeTx','NativeRx','NativeMeta','NativePreview','NativeControl','NativeHover','NativeIcons'}) do widget(name):SetMaxLength(1048576) end
    for index=1,15 do widget('NativeRx'..index):SetMaxLength(1023) end
    widget('Search'):SetMaxLength(60);widget('OutfitName'):SetMaxLength(32)
    widget('Filter'):ClearItem();for _,label in ipairs({'Unlocked','Ready to Unlock','All Appearances','Locked'}) do widget('Filter'):AddItem(L(label)) end
    widget('Filter'):SetValue(0);W.lastFilter=0;W.lastSearch='';PrivateWardrobe:RegisterHandleCancelKey();PrivateWardrobe:Hide()
    if _G.WardrobeConfirmShade then show('ConfirmShade',false) end
    if _G.WardrobeConfirm then WardrobeConfirm:Hide() end
    WardrobeNative_ResumeTimer()
    WardrobeNative_Layout(1280,960)
    WardrobeTheme_Apply()
    for i=1,36 do for _,name in ipairs({'Row','Icon','Selected','Name','State'}) do show(name..i,false) end end
    for _,s in ipairs(slots) do show('SlotIcon'..s[1],false);show('SlotSelected'..s[1],false);enable('Slot'..s[1],false) end
    for _,name in ipairs({'TryOn','Unlock','UnlockAll','Restore','SaveOutfit','DeleteOutfit','RemoveLocked','DyeAll','Palette','Mane'}) do show(name,false) end
    enable('Apply',false)
    localizeWardrobeLabels()
    status('Loading appearances...')
end
function WardrobeNative_ConfirmOnLoad()
    g_AddonName='RelicCalc'
    if _G.WardrobeConfirm and WardrobeConfirm.RegisterHandleCancelKey then
        WardrobeConfirm:RegisterEvent('GAME_UI_CANCEL_KEY_PRESSED')
        WardrobeConfirm:RegisterHandleCancelKey()
    end
end
function WardrobeNative_ConfirmOnEvent(event,...)
    g_AddonName='RelicCalc'
    if event=='GAME_UI_CANCEL_KEY_PRESSED' and _G.WardrobeConfirm and WardrobeConfirm:IsVisible()==1 then
        WardrobeNative_CloseConfirm(true)
    end
end
function WardrobeNative_Open()
    g_AddonName='RelicCalc'
    if not _G.PrivateWardrobe then
        W.pendingOpen=true
        if AFDialog_Ensure then AFDialog_Ensure('PrivateWardrobe',WardrobeNative_Open) end
        return
    end
    W.pendingOpen=nil
    if AFDialog_Opened then AFDialog_Opened('PrivateWardrobe') end
    W.searchAt=nil;W.releaseAt=nil;W.releaseControl=nil
    local title=L('Wardrobe')
    if title~='Wardrobe' then PrivateWardrobe:SetText(title) end
    if PrivateWardrobe:IsVisible()==1 then
        W.opened=true
        if WardrobeTheme_Sync then WardrobeTheme_Sync() end
        if not W.busy and not W.pending then WardrobeNative_Fetch() end
        return
    end
    W.previewAck=nil;W.lastIcons=nil;W.opened=true;W.started=false;W.busy=false;W.pending=nil;W.cache={};W.drafts={};W.previewWing=nil;W.hoverQuery=nil;W.lastRowClick=nil;W.lastTryOn=nil
    widget('NativeTx'):SetText('');widget('NativeRx'):SetText('');widget('NativePreview'):SetText('');widget('NativeControl'):SetText('');widget('NativeHover'):SetText('clear')
    for index=1,15 do widget('NativeRx'..index):SetText('') end
    if WardrobeTheme_Sync then WardrobeTheme_Sync() end
    PrivateWardrobe:Show();WardrobeNative_Fetch()
end
