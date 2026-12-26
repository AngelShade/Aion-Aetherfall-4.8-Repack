-- Reusable option cells. The caller supplies widget lookup and owns navigation.
local W = {}
AF.Widgets = W
local C, Skin = AF.Config, AF.Skin
local L = AFCore and AFCore.Translate or function(text) return text end
local PARTS = {'Label','Desc','MinMax','Check','Value','Less','More','Track','Fill','Thumb','Edit','Apply','Arrow','Color','Hex','HexApply','Red','RedLess','RedMore','Green','GreenLess','GreenMore','Blue','BlueLess','BlueMore','RedTrack','RedFill','RedThumb','GreenTrack','GreenFill','GreenThumb','BlueTrack','BlueFill','BlueThumb'}
local DROP_ROWS, ROW_HEIGHT = 8, 26
local function native(object, method, ...)
    if object and type(object[method]) == 'function' then return pcall(object[method], object, ...) end
end
local function clamp(value, low, high) return math.max(low,math.min(high,value)) end
function W.New(lookup)
    return setmetatable({lookup=lookup,cells={},expanded={},confirmation=nil}, {__index=W})
end
function W:Part(index, part) return self.lookup('Cell' .. index .. part) end
function W:MaxLength(widget, length)
    self.lengths = self.lengths or setmetatable({}, {__mode='k'})
    if widget and self.lengths[widget] ~= length then native(widget,'SetMaxLength',length); self.lengths[widget] = length end
end
function W:Hide(index)
    for _, part in ipairs(PARTS) do Skin.Hide(self:Part(index,part)) end
    self.cells[index] = nil
end
-- Descriptions live in the hint line and the tooltip, as in ElvUI; a cell is its label and control.
function W:Height(option, width)
    if option.kind == 'header' then return 24 end
    if option.kind == 'description' then
        local text = L(option.desc or option.label or '')
        local charsPerLine = math.max(24, math.floor((width or 600) / 6.5))
        local lines = math.max(1, math.min(5, math.ceil(#text / charsPerLine)))
        return math.max(22, lines * 16 + 6)
    end
    if option.kind == 'execute' then
        if option.inline then return 50 end  -- on the control row of its neighbours
        if option.text and option.text ~= 'Run' and option.label and option.label ~= option.text then return 50 end
        return 26
    end
    if option.kind == 'toggle' then return 26 end
    if option.kind == 'color' and self.expanded[option.id] then return self.compact and 132 or 212 end
    if option.kind == 'range' then return 76 end
    return 50
end
function W:LiveText(optionId)
    for index, cell in pairs(self.cells) do
        if cell.option and cell.option.id == optionId then
            local edit = self:Part(index, 'Edit')
            if edit and edit.GetText then return edit:GetText() end
        end
    end
end
function W:SyncField(index, part, text)
    if self.fieldText == nil then self.fieldText = {} end
    local cell = self.cells[index]
    if cell and cell.option then
        self.fieldText[index..part] = part..'#'..tostring(cell.option.id)..'='..tostring(text)
    end
end
function W:OptionAt(px, py)
    for index, cell in pairs(self.cells) do
        local h = self:Height(cell.option, cell.width)
        if px >= cell.x and px < cell.x + cell.width and py >= cell.y and py < cell.y + h then
            return index, cell.option
        end
    end
end
function W:ToggleLabelAt(px, py)
    for index, cell in pairs(self.cells) do
        if not cell.disabled and cell.option and cell.option.kind == 'toggle' then
            if px >= cell.x + 18 and px < cell.x + cell.width and py >= cell.y and py < cell.y + 26 then
                return index
            end
        end
    end
end
function W:ClearFields() self.fieldText = {} end
local function formatNum(value)
    local num = tonumber(value)
    if not num then return tostring(value or '') end
    if math.abs(num) < 1e-12 then num = 0 end
    return string.format('%g', num)
end
local function rgb(value)
    if type(value) == 'string' then
        local r,g,b = value:match('^#?(%x%x)(%x%x)(%x%x)$')
        if r then return {tonumber(r,16)/255,tonumber(g,16)/255,tonumber(b,16)/255} end
    end
    if type(value) ~= 'table' then return {1,1,1} end
    return {clamp(tonumber(value[1] or value.r) or 1,0,1),clamp(tonumber(value[2] or value.g) or 1,0,1),clamp(tonumber(value[3] or value.b) or 1,0,1)}
end
-- Renders a cell in place. Parts the cell uses are placed and shown; the rest are hidden
-- afterwards, so refreshing an unchanged cell sends nothing to the client and cannot flicker.
function W:Render(index, option, x, y, width)
    local disabled = C:Disabled(option)
    local cell = {option=option,x=x,y=y,width=width,disabled=disabled}
    self.cells[index] = cell
    local used = {}
    local function part(name, px, py, pw, ph, text, style, literal, role)
        local widget=self:Part(index,name); if not widget then return end
        used[name]=true
        Skin.Place(widget,px,py,pw,ph)
        if text ~= nil then
            if style == 'field' then
                -- An edit box is rewritten only when its option's value changed, never while typing.
                local key=name..'#'..tostring(option.id)..'='..tostring(text)
                if cell.fields == nil then cell.fields = {} end
                if self.fieldText == nil then self.fieldText = {} end
                if self.fieldText[index..name] ~= key then widget:SetText(tostring(text)); self.fieldText[index..name] = key end
            else Skin.SetText(widget,literal and text or L(text)) end
        end
        Skin.Show(widget)
        if style == 'button' then Skin.Button(widget,pw,ph,false,disabled,role)
        elseif style == 'field' then Skin.Field(widget,pw,ph,disabled)
        elseif style ~= 'plain' then Skin.Text(widget,disabled and 'Disabled' or style or 'Ice') end
        if style == 'button' or style == 'field' then Skin.Enable(widget,not disabled) end
        if self.tips == nil then self.tips = {} end
        local tip = L(option.desc or '')
        if self.tips[index..name] ~= tip then native(widget,'SetTooltip',tip); self.tips[index..name] = tip end
        return widget
    end
    local value = C:Get(option)
    if option.kind == 'header' then
        part('Label',x,y,width,20,option.label,'Gold')
    elseif option.kind == 'description' then
        part('Desc',x,y,width,self:Height(option,width)-2,option.desc or option.label,'Mist')
    elseif option.kind == 'toggle' then
        local on = value == true or value == 1
        local check=part('Check',x,y+3,18,18,'','plain')
        Skin.Check(check,on,disabled); Skin.Enable(check,not disabled)
        part('Desc',x+26,y+2,width-26,20,option.label,disabled and 'Disabled' or 'Ice')
    elseif option.kind == 'execute' then
        local hasSeparateLabel = not option.inline and option.text and option.text ~= 'Run' and option.label and option.label ~= option.text
        local text = option.text and option.text ~= 'Run' and option.text or option.label
        local caption = self.confirmation == option.id and string.format(L('Confirm: %s'),L(text)) or text
        if hasSeparateLabel then
            part('Label',x,y,width,20,option.label)
            part('Value',x,y+22,width,24,caption,'button',option.literalText)
        else
            part('Value',x,option.inline and y+22 or y,width,24,caption,'button',option.literalText)
        end
    else
        local labelText = option.label
        if option.kind == 'range' and option.format then
            local formatted = C:Display(option)
            if formatted and formatted ~= '' then labelText = L(option.label) .. ': ' .. formatted end
        end
        part('Label',x,y,width,20,labelText,nil,option.kind=='range' and option.format~=nil)
        local top = y+22
        if option.kind == 'input' then
            local edit=part('Edit',x,top,math.max(40,width-58),24,C:Display(option),'field')
            local rule=C:Rule(option) or {}
            self:MaxLength(edit,option.maxLength or rule.maxLength or tonumber(rule[3]) or 128)
            part('Apply',x+width-54,top,54,24,'Apply','button')
        elseif option.kind == 'select' then
            local choices = C:Choices(option)
            local label = option.format and C:Display(option) or choices[C:Index(option)]
            part('Value',x,top,width,24,label or 'Choose…','button',label~=nil and (option.literalChoices or option.format~=nil),'combo')
            local open=not disabled and self.drop and self.drop.index==index and self.drop.id==option.id
            Skin.DropdownArrow(part('Arrow',x+width-17,top+6,12,12,nil,'plain'),open)
        elseif option.kind == 'range' then
            local low, high, step=C:Bounds(option)
            local trackWidth=math.max(30,width-10)
            local track=part('Track',x+5,top,trackWidth,24,'','plain'); Skin.Track(track,trackWidth,24); Skin.Enable(track,not disabled)
            local fraction=high>low and clamp(((tonumber(value) or low)-low)/(high-low),0,1) or 0
            local fill=part('Fill',x+6,top+8,math.max(1,(trackWidth-2)*fraction),8,nil,'plain'); Skin.Fill(fill)
            local thumb=part('Thumb',x+5+(trackWidth-10)*fraction,top+2,10,20,nil,'plain'); Skin.Thumb(thumb)
            cell.track={x+5,trackWidth,low,high,step,nil,top,24}
            -- Compact zero-overlap row: [-] [Edit] [OK] [+] inside 1-col (183px) and wider cells.
            local hasBounds = width >= 220
            local rowX = hasBounds and (x + 40) or x
            local rowW = hasBounds and (width - 96) or width
            if hasBounds then
                part('MinMax',x,top+26,38,20,formatNum(low),'Mist',true)
                part('Desc',x+width-54,top+26,54,20,formatNum(high)..(option.unit or ''),'Mist',true)
            end
            local btnW = rowW >= 140 and 22 or 20
            local okW = rowW >= 140 and 26 or 24
            local gap = 2
            local editW = math.max(36, rowW - btnW * 2 - okW - gap * 3)
            part('Less',rowX,top+25,btnW,24,'-','button',true)
            part('Edit',rowX+btnW+gap,top+25,editW,24,formatNum(value or low)..(option.unit or ''),'field')
            part('Apply',rowX+btnW+gap+editW+gap,top+25,okW,24,'OK','button',true)
            part('More',rowX+btnW+gap+editW+gap+okW+gap,top+25,btnW,24,'+','button',true)
        elseif option.kind == 'color' then
            local valW = math.max(40,width-30)
            part('Value',x,top,valW,24,C:Display(option),'button',true)
            local swatch=part('Color',x+width-24,top,24,24,nil,'plain')
            Skin.Border(swatch,24,24,'Line'); Skin.Color(swatch,rgb(value)); Skin.Enable(swatch,not disabled)
            if self.expanded[option.id] then
                local channels=rgb(value)
                cell.channels={}
                if self.compact then
                    part('Label',x,y,math.max(40,width-118),20,option.label)
                    part('Value',x+width-114,y,86,20,'Collapse','button')
                    swatch=part('Color',x+width-24,y,24,20,nil,'plain')
                    Skin.Border(swatch,24,20,'Line'); Skin.Color(swatch,channels); Skin.Enable(swatch,not disabled)
                end
                for channel,name in ipairs({'Red','Green','Blue'}) do
                    local cy=top+(self.compact and (channel-1)*26 or 28+(channel-1)*42)
                    local labelWidth=self.compact and 64 or width
                    part(name,x,cy,labelWidth,18,string.format(L('%s: %d'),L(name),math.floor(channels[channel]*255+.5)),nil,true)
                    local inset=self.compact and 96 or 28
                    local trackWidth=math.max(20,width-inset-28)
                    local buttonY=cy+(self.compact and 0 or 18)
                    local track=part(name..'Track',x+inset,buttonY,trackWidth,24,'','plain'); Skin.Track(track,trackWidth,24); Skin.Enable(track,not disabled)
                    local fill=part(name..'Fill',x+inset+1,buttonY+8,math.max(1,(trackWidth-2)*channels[channel]),8,nil,'plain'); Skin.Fill(fill)
                    local thumb=part(name..'Thumb',x+inset+(trackWidth-10)*channels[channel],buttonY+2,10,20,nil,'plain'); Skin.Thumb(thumb)
                    part(name..'Less',x+(self.compact and 68 or 0),buttonY,24,24,'-','button',true)
                    part(name..'More',x+width-24,buttonY,24,24,'+','button',true)
                    cell.channels[name]={x+inset,trackWidth,0,255,1,channel,buttonY,24}
                end
                local hexY=top+(self.compact and 80 or 160)
                local hex=part('Hex',x,hexY,math.max(42,width-56),24,C:Display(option),'field')
                self:MaxLength(hex,7)
                part('HexApply',x+width-52,hexY,52,24,'Apply','button')
            end
        end
    end
    for _, name in ipairs(PARTS) do if not used[name] then Skin.Hide(self:Part(index,name)) end end
end
function W:CloseDrop() self.drop=nil end
function W:DropOpen() return self.drop~=nil end
function W:DropScroll(delta)
    local drop=self.drop
    if not drop or not delta or delta==0 then return false end
    drop.page=drop.page+(delta<0 and 1 or -1)
    return true
end
function W:RenderDrop(windowHeight)
    local drop=self.drop
    local cell=drop and self.cells[drop.index]
    if not cell or cell.option.id~=drop.id or cell.disabled then
        self:CloseDrop()
        for i=1,DROP_ROWS do Skin.Hide(self.lookup('DropChoice'..i)) end
        for _, name in ipairs({'DropBackdrop','DropPrev','DropNext','DropPage'}) do Skin.Hide(self.lookup(name)) end
        return
    end
    local labels=C:Choices(cell.option)
    local pages=math.max(1,math.ceil(#labels/DROP_ROWS))
    drop.page=clamp(drop.page,1,pages)
    local first=(drop.page-1)*DROP_ROWS
    local rows=math.min(#labels-first,DROP_ROWS)
    local x,y,width=cell.x,cell.y+47,cell.width
    local height=rows*ROW_HEIGHT+4+(pages>1 and 26 or 0)
    if y+height>windowHeight-4 then y=math.max(4,cell.y+21-height) end
    drop.rect={x,y,width,height}
    drop.triggerRect={cell.x,cell.y+22,cell.width,24}
    local function show(name,px,py,pw,ph,label,selected,role)
        local control=self.lookup(name)
        Skin.Place(control,px,py,pw,ph)
        if label then Skin.SetText(control,cell.option.literalChoices and label or L(label)) end
        Skin.Show(control)
        if name=='DropPage' then Skin.Text(control,'Mist')
        else Skin.Button(control,pw,ph,selected,nil,role) end
    end
    show('DropBackdrop',x,y,width,height,nil,nil,'dropBackdrop')
    local current=C:Index(cell.option)
    for i=1,DROP_ROWS do
        local name='DropChoice'..i
        if i<=rows then show(name,x+2,y+2+(i-1)*ROW_HEIGHT,width-4,ROW_HEIGHT,labels[first+i],first+i==current,'dropChoice')
        else Skin.Hide(self.lookup(name)) end
    end
    if pages>1 then
        local footer=y+2+rows*ROW_HEIGHT
        show('DropPrev',x+2,footer,24,24,'<')
        show('DropNext',x+width-26,footer,24,24,'>')
        show('DropPage',x+27,footer,width-54,24,drop.page..' / '..pages)
    else
        for _, name in ipairs({'DropPrev','DropNext','DropPage'}) do Skin.Hide(self.lookup(name)) end
    end
end
function W:OverDrop(x,y)
    local r=self.drop and self.drop.rect
    return r and x>=r[1] and x<r[1]+r[3] and y>=r[2] and y<r[2]+r[4]
end
function W:OverDropTrigger(x,y)
    local r=self.drop and self.drop.triggerRect
    return r and x>=r[1] and x<r[1]+r[3] and y>=r[2] and y<r[2]+r[4]
end
function W:DropClick(id)
    local drop=self.drop
    local cell=drop and self.cells[drop.index]
    if not cell or cell.option.id~=drop.id or cell.disabled then return end
    if id=='DropPrev' or id=='DropNext' then
        drop.page=drop.page+(id=='DropNext' and 1 or -1)
    else
        local row=tonumber(id:match('^DropChoice(%d+)$'))
        if not row then return end
        local option=cell.option
        local value=C:Values(option)[(drop.page-1)*DROP_ROWS+row]
        self:CloseDrop()
        if value~=nil and value~=C:Get(option) then return C:Set(option,value) end
    end
end
function W:Click(index, part)
    local cell=self.cells[index]
    if not cell or cell.disabled or C:Hidden(cell.option) then return end
    local option=cell.option
    if option.kind == 'execute' then
        local confirming=self.confirmation==option.id
        self.confirmation=nil
        local result=C:Action(option,confirming)
        if type(result)=='table' and result.confirm then self.confirmation=option.id end
        return result
    end
    self.confirmation=nil
    if option.kind == 'toggle' then return C:Change(option,'More') end
    if option.kind == 'select' and part=='Value' then
        if self.drop and self.drop.index==index then self:CloseDrop()
        else self.drop={index=index,id=option.id,page=math.ceil(C:Index(option)/DROP_ROWS)} end
        return
    end
    if option.kind == 'color' then
        if part=='Value' or part=='Color' then self.expanded[option.id]=not self.expanded[option.id]; return end
        if part=='HexApply' then
            local text=self:Part(index,'Hex'):GetText() or ''
            local r,g,b=text:match('^#?(%x%x)(%x%x)(%x%x)$')
            if not r then return {note='Enter a colour as #RRGGBB.'} end
            return C:Set(option,'#' .. r:lower() .. g:lower() .. b:lower())
        end
        local channel,direction=part:match('^(%a+)(Less)$')
        if not channel then channel,direction=part:match('^(%a+)(More)$') end
        local names={Red=1,Green=2,Blue=3}
        if names[channel] then
            local value=rgb(C:Get(option)); local i=names[channel]
            value[i]=clamp(value[i]+(direction=='Less' and -1 or 1)/255,0,1)
            return C:Set(option,string.format('#%02x%02x%02x',math.floor(value[1]*255+.5),math.floor(value[2]*255+.5),math.floor(value[3]*255+.5)))
        end
    elseif part=='Apply' then
        local text=self:Part(index,'Edit'):GetText()
        if option.kind=='input' then return C:Set(option,text or '') end
        local value=tonumber((tostring(text or ''):match('%-?%d+%.?%d*')))  -- the box shows the unit after the number
        local low,high,step=C:Bounds(option)
        if not value or value~=value or value<low or value>high then
            return {note=string.format(L('Enter a number from %s to %s.'),low,high)}
        end
        value=C:RoundStep(value,low,high,step)
        return C:Set(option,value)
    elseif part=='Track' and option.kind=='range' then
        return false
    elseif part=='Less' or part=='More' then return C:Change(option,part) end
end
function W:ValueEvent(index, part)
    local cell=self.cells[index]; if not cell or cell.disabled then return end
    if part=='Edit' then return self:Click(index,'Apply')
    elseif part=='Hex' then return self:Click(index,'HexApply') end
end
function W:TrackClick(index, part, cursorX)
    local cell=self.cells[index]
    if not cell or cell.disabled then return end
    local channel=part:match('^(%a+)Track$')
    local track=channel and cell.channels and cell.channels[channel] or cell.track
    if not track then return end
    return self:SetTrack(cell.option,track,cursorX)
end
function W:SetTrack(option,track,cursorX)
    if not cursorX then return false end
    -- The pointer uses the same endpoint centres as the drawn thumb.
    local raw=track[3]+clamp((cursorX-track[1]-5)/(track[2]-10),0,1)*(track[4]-track[3])
    local value=C:RoundStep(raw,track[3],track[4],track[5])
    if track[6] then
        local channels=rgb(C:Get(option))
        channels[track[6]]=value/255
        value=string.format('#%02x%02x%02x',math.floor(channels[1]*255+.5),math.floor(channels[2]*255+.5),math.floor(channels[3]*255+.5))
    end
    if value~=C:Get(option) then C:Set(option,value); return true end
    return false
end
function W:BeginDrag(index, cursorX, part)
    local cell=self.cells[index]
    if not cell or cell.disabled then return false end
    local channel=(part or ''):match('^(%a+)Track$')
    local track=channel and cell.channels and cell.channels[channel] or cell.track
    if not track then return false end
    self.drag={index=index,track=AF.Copy(track),option=cell.option}
    return self:Drag(cursorX,true)
end
function W:Drag(cursorX, down)
    local drag=self.drag; if not drag then return false end
    if not down or not cursorX then self.drag=nil; return false end
    return self:SetTrack(drag.option,drag.track,cursorX)
end
function W:StopDrag() self.drag=nil end
-- Which slider track, if any, lies under a point given in window coordinates.
function W:TrackAt(px, py)
    for index, cell in pairs(self.cells) do
        if not cell.disabled then
            local track=cell.track
            if track and px>=track[1] and px<track[1]+track[2] and py>=track[7] and py<track[7]+track[8] then return index,'Track' end
            for name, channel in pairs(cell.channels or {}) do
                if px>=channel[1] and px<channel[1]+channel[2] and py>=channel[7] and py<channel[7]+channel[8] then return index,name..'Track' end
            end
        end
    end
end
function W:Dragging() return self.drag~=nil end
function W:ResetConfirmation() self.confirmation=nil end
