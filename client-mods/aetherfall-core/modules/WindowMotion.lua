-- Stock window opens drive donor backdrop animation on the native draw path.
local M=AF:NewModule('WindowMotion',{scope='profile',needs={'Appearance','Lifecycle'},defaults={}})
local owners=AF.Skin.Aion2WindowMotions
local visible={}
local enabled=false

local function observe(id,name,play)
    local d=AF.Native.Dialog(id)
    local token=d and d.shown and d.name==name and d.instance or nil
    local previous=visible[id]
    visible[id]=token
    if token and previous~=token and play then AFCore.Aion2Reveal(id) end
end
local function setEnabled()
    enabled=AF:Call('Appearance','UseAion2Layout')==true and AFCore.Aion2Reveal~=nil
    visible={}
    if enabled then
        for id,name in pairs(owners) do observe(id,name,false) end
    end
end
function M:OnVisibility()
    if not enabled or not AF:Call('Lifecycle','IsReady') then return end
    -- The native visibility notification also has a form with no dialog ID.
    -- Inspect only the reviewed window owners when that event arrives.
    for id,name in pairs(owners) do observe(id,name,true) end
end
function M:OnDisable() enabled=false;visible={} end
M:Listen('AppearanceChanged',setEnabled)
M:On('GAME_UI_DIALOG_VISIBLE_CHANGED',M.OnVisibility,20)
