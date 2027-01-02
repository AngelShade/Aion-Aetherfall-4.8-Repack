"""Exercise Wardrobe through the client's actual Lua 5.1 Widget wrappers."""
import sys,json,re,xml.etree.ElementTree as ET
from pathlib import Path
BASE=Path(__file__).resolve().parents[1]
ROOT=BASE.parents[1]
sys.path.insert(0,str(ROOT/'game-server/target/native-wardrobe-test-deps'))
from lupa.lua51 import LuaRuntime
runtime=LuaRuntime(unpack_returned_tuples=True)
g=runtime.globals()
stock=ROOT/'game-server/target/native-wardrobe-inspect'
g.package.path=str(stock).replace('\\','/')+'/?.lua;'+g.package.path
widgets={}
ui_scale=1.125
def native(api,*args):
    if api=='GetTime':return 100.0
    if api=='GetPlayerEquip':return '0:100000096,2:125000001,15:187000001'
    if api in ('RegisterEvent','SetTimer','ResetTimer','RegisterHandleCancelKeyFrame'):return
    if len(args)<2:return
    name=args[1];data=widgets.setdefault(name,dict(text='',visible=1,enabled=True,value=0,items=[]))
    values=args[2:]
    if api=='SetWidgetText':data['text']=values[0]
    elif api=='GetWidgetText':return data['text'].encode('utf-8')[:1023].decode('utf-8',errors='ignore')
    elif api=='SetWidgetRect':data['rect']=tuple(float(v)*ui_scale for v in values)
    elif api=='GetWidgetRect':return data.get('rect',(0,0,1,1))
    elif api=='SetWidgetVisible':data['visible']=values[0]
    elif api=='GetWidgetVisible':return data['visible']
    elif api=='SetWidgetEnable':data['enabled']=bool(values[0])
    elif api=='AddWidgetItem':data['items'].append(values[0])
    elif api=='ClearWidgetItem':data['items']=[]
    elif api=='SetWidgetValue':data['value']=values[0]
    elif api=='GetWidgetValue':return data['value']
    elif api=='SetWidgetUIImage':
        assert values[0] in (0,1,2,256,1024)
        data.setdefault('imageStates',{})[values[0]]=values[1]
        if values[0]==0:data['image']=values[1]
        data['imageLoads']=data.get('imageLoads',0)+1
    elif api=='SetWidgetFlag' and 'not_visible' in values[0]:data['visible']=0
    elif api=='SetWidgetPreset':data['preset']=values[0]
    elif api=='SetWidgetAttr':data.setdefault('attributes',{})[values[0]]=values[1]
    elif api=='SetWidgetAlpha':data['alpha']=values[0]
    elif api=='SetWidgetTooltip':data['tooltip']=values[0]
for source in stock.glob('*.lua'):
    for api in re.findall(r'\b(\w+)\(g_AddonName\b',source.read_text(encoding='utf-8',errors='replace')):
        g[api]=lambda *args,api=api:native(api,*args)
g.GetTime=lambda:100.0
g.GetUIScale=lambda:ui_scale
g.GetPlayerEquip=lambda:native('GetPlayerEquip')
g.GetAionStr=lambda text:text
g.AddNewWidget=lambda *args:None
for module in ('Widget','Container','Button','StaticImage','Static','SimpleHTML','EditBox','ComboBox','Scrollable'):
    runtime.execute(f'require "{module}"')
def table(element):
    value=runtime.table(tag=element.tag,attr=runtime.table_from(element.attrib))
    if element.text and element.text.strip():value[1]=element.text
    for i,child in enumerate(element,1):value[i]=table(child)
    return value
tree=ET.parse(BASE/'Wardrobe.xml');names=[n.get('name') for n in tree.iter() if n.get('name')]
assert len(names)==len(set(names)),'Duplicate native widget names'
g.g_AddonName='RelicCalc'
for dialog in tree.getroot():
    node=g.CreateWidget('Dialog',dialog.get('name'))
    node.LoadXML(node,table(dialog))
for name in ('WardrobeJSON.lua','WardrobeTheme.lua','WardrobeNative.lua'):
    runtime.execute((BASE/name).read_text(encoding='utf-8'))
g.WardrobeIcons=runtime.table_from({100000096:'Data/Items/test_weapon',125000001:'Data/Items/test_helmet',125000002:'Data/Items/test_hat',187000001:'Data/Items/test_wing'})
def click(name):
    g.g_AddonName='OtherAddon'
    g.Widget_TriggerScript(name,'OnClick','')
    assert g.g_AddonName=='RelicCalc'
for node in tree.iter('Widget'):
    if node.get('type')=='button':
        assert node.get('style')=='pushbutton'
        assert node.findtext('Scripts/OnClick')=='WardrobeNative_Click(this.name);'
        assert g[node.get('name')].triggerScript.OnClick

g.Widget_TriggerScript('PrivateWardrobe','OnLoad','')
g.WardrobeNative_Open()
state=dict(character='Babe',unlocked=2,total=3,tickets=2,ready=1,page=1,pages=1,target=0,results=3,notice='',request='fixture',
    equipment=[dict(object=10,item=100000096,skin=100000096,name='Sword',equipped=True,slot=1,type='Sword',group='SWORD',slots=1,tooltip='item=100000096&count=1'),
        dict(object=11,item=125000001,skin=125000001,name='Helmet',equipped=True,slot=4,type='Headwear',group='HEAD',slots=4,color=-1,dyeable=True),
        dict(object=12,item=187000001,skin=187000001,name='Wings',equipped=True,slot=32768,type='Wings',group='WING',slots=32768)],
    skins=[dict(item=125000002,name='Appearance Headwear',category='Headwear',type='Headwear',unlocked=True,group='HEAD',slots=4,sources=[]),
        dict(item=100000097,name='Locked Sword',category='Weapons',type='Sword',unlocked=False,group='SWORD',slots=1,sources=[dict(object=20,name='Sword Skin',equipped=False)]),
        dict(item=187000002,name='Wing Appearance',category='Wings',type='Wings',unlocked=True,group='WING',slots=32768,sources=[])],
    outfits=[dict(name='Outfit',skins_json='{"4":125000002,"32768":187000002}',dyes_json='{}',updated_at=1)],outfitAppearances=[],
    palette=False,paletteItems=1,dyesUnlocked=1,dyesTotal=2,
    dyes=[dict(color=0x1f87f5,hex='1f87f5',name='Blue',item=169200002,unlocked=True,sources=[]),
        dict(color=0xff0000,hex='ff0000',name='Bright Red',item=169231089,unlocked=False,sources=[dict(object=30,name='Dye: Bright Red',count=2)])])
def respond(s,action=None):
    sequence=g.WardrobeNative.pending.sequence
    from urllib.parse import quote_from_bytes
    body=json.dumps(s,ensure_ascii=False).encode()
    def deliver(offset,interrupt=False):
        widgets['WardrobeNativeTx']['text']=''
        for channel in range(16):
            end=min(len(body),offset+299)
            payload=quote_from_bytes(body[offset:end])
            packet=f'{sequence}|{offset}|{end}|{int(end==len(body))}|{payload}|'
            if interrupt and channel==1:packet=packet[:-5]
            widgets['WardrobeNativeRx'+(str(channel) if channel else '')]['text']=packet
            offset=end
            if end==len(body):break
        g.Widget_TriggerScript('PrivateWardrobe','OnEvent','ADDON_TIMER')
        return offset
    offset=0
    if action=='interrupt':
        deliver(0,True)
        assert widgets['WardrobeNativeTx']['text']==f'{sequence}|R|299'
        assert g.WardrobeNative.busy and g.WardrobeNative.pending.action=='applyChanges'
        offset=299
    while offset<len(body):offset=deliver(offset)
if len(sys.argv)>1:
    live=json.loads(Path(sys.argv[1]).read_text(encoding='utf-8'))
    respond(live)
    assert len(g.WardrobeNative.state.equipment)==len(live['equipment'])
    assert len(g.WardrobeNative.state.skins)==len(live['skins'])
    assert len(widgets['WardrobeNativePreview']['text'])>10
    print('PASS: complete live server response through bounded native channels')
    g.WardrobeNative.started=False;g.WardrobeNative.cache=runtime.table();g.WardrobeNative.skins=runtime.table();g.WardrobeNative_Fetch()
respond(state)
assert g.WardrobeNative.state.character=='Babe'
assert widgets['WardrobeApply']['visible']
assert '187000001' in widgets['WardrobeNativePreview']['text']
for width,height,scale in [(1024,768,1),(1920,1080,1.125),(2560,1440,1.5),(3440,1440,1.5),(3840,2160,2.25)]:
    ui_scale=scale;g.WardrobeNative_Layout(width,height);g.WardrobeNative_Render()
    preview=widgets['WardrobePreviewBounds']['rect'];scroll=widgets['WardrobeScroll']['rect']
    assert preview[0]+preview[2]<scroll[0],(width,height,preview,scroll)
    for name,data in widgets.items():
        if 'rect' not in data or not data['visible'] or name.startswith(('WardrobeRow','WardrobeIcon','WardrobeName','WardrobeState','WardrobeConfirm','WardrobeOutfitName','WardrobeUnlockSource')):continue
        # Dialog children start below the 28-unit title band (in-game screenshot, 20 October).
        band=0 if name=='PrivateWardrobe' else round(28*scale)
        x,y,w,h=data['rect'];assert min(x,y,w,h)>=0,(name,data['rect']);assert x+w<=width+1 and band+y+h<=height+1,(name,data['rect'])
    slots=[data['rect'] for name,data in widgets.items() if re.fullmatch('WardrobeSlot[0-9]+',name)]
    assert len(slots)==9
    for i,(x,y,w,h) in enumerate(slots):
        for xx,yy,ww,hh in slots[i+1:]:
            assert x+w<=xx or xx+ww<=x or y+h<=yy or yy+hh<=y,'Overlapping equipment slots'
click('WardrobeCategory2');assert g.WardrobeNative.query.category=='Weapons';respond(state)
click('WardrobeInventory');assert g.WardrobeNative.view=='inventory'
click('WardrobeCollection');assert g.WardrobeNative.view=='collection'
click('WardrobeCategory1');assert g.WardrobeNative.query.category=='All'
if g.WardrobeNative.pending:respond(state)
image_loads=sum(data.get('imageLoads',0) for name,data in widgets.items() if re.fullmatch(r'Wardrobe(?:SlotIcon\d+|Icon\d+)',name))
click('WardrobeRow1');assert sum(data.get('imageLoads',0) for name,data in widgets.items() if re.fullmatch(r'Wardrobe(?:SlotIcon\d+|Icon\d+)',name))==image_loads
assert g.WardrobeTheme.images['WardrobeRow1:0']=='card_selected'
assert g.WardrobeTheme.images['WardrobeCollection:0']=='button_selected'
assert widgets['WardrobeSearch']['image']=='Textures/UI/WardrobeNative/field'
assert widgets['PrivateWardrobe']['alpha']==1 and widgets['WardrobeConfirm']['alpha']==1
assert widgets['WardrobeConfirmError']['attributes']['textColor']=='1,0.64,0.58,1'
click('WardrobeTryOn')
assert g.WardrobeNative.drafts[11].skin==125000002
assert widgets['WardrobeApply']['enabled']
assert g.WardrobeNative.query.target==0, 'Try On must not filter the collection'
click('WardrobeRow3');click('WardrobeTryOn')
assert g.WardrobeNative.query.target==0
assert g.WardrobeNative.drafts[12].skin==187000002
assert '125000002' in widgets['WardrobeNativePreview']['text'] and '187000002' in widgets['WardrobeNativePreview']['text']
click('WardrobeApply')
assert widgets['WardrobeNativeControl']['text']=='input|0'
click('WardrobeConfirmCancel')
assert widgets['WardrobeNativeControl']['text']=='input|1'
click('WardrobeApply');click('WardrobeConfirmAccept')
assert '|P|' in widgets['WardrobeNativeTx']['text'] and 'applyChanges' in widgets['WardrobeNativeTx']['text']
g.WardrobeNative_CloseConfirm()
widgets['WardrobeNativeMeta']['text']='3840|2160|0|1|1|WardrobeRow1'
g.Widget_TriggerScript('PrivateWardrobe','OnEvent','ADDON_TIMER')
assert widgets['WardrobeNativeHover']['text'].startswith('item=125000002')
widgets['WardrobeNativeMeta']['text']='3840|2160|0|1|1|';g.Widget_TriggerScript('PrivateWardrobe','OnEvent','ADDON_TIMER');assert widgets['WardrobeNativeHover']['text']=='clear'
respond(dict(error='Fixture rejection',padding='A %|&<>\n\u8863'*1500),'interrupt')
assert widgets['WardrobeStatus']['text']=='Fixture rejection'
g.WardrobeNative_CloseConfirm();g.WardrobeNative.query.target=0
click('WardrobeRow2');click('WardrobeTryOn')
assert not widgets['WardrobeApply']['enabled']
click('WardrobeRemoveLocked');assert widgets['WardrobeApply']['enabled']
click('WardrobeUnlock')
assert widgets['WardrobeNativeControl']['text']=='input|0'
click('WardrobeConfirmAccept')
assert 'action=unlock' in widgets['WardrobeNativeTx']['text'] and 'source=20' in widgets['WardrobeNativeTx']['text']
respond(state,'unlock')
click('WardrobeOutfits');click('WardrobeRow1');click('WardrobeTryOn')
assert g.WardrobeNative.drafts[11].skin==125000002 and g.WardrobeNative.drafts[12].skin==187000002
click('WardrobeDyes');assert g.WardrobeNative.view=='dyes' and widgets['WardrobePalette']['visible']
click('WardrobeSlot4');click('WardrobeRow2');click('WardrobeTryOn')
assert g.WardrobeNative.drafts[11].color==0xff0000 and g.WardrobeNative.drafts[11].dyeLocked and g.WardrobeNative.drafts[11].skin==125000002
assert '125000002:ff0000' in widgets['WardrobeNativePreview']['text'] and not widgets['WardrobeApply']['enabled']
click('WardrobeUnlock');click('WardrobeConfirmAccept');assert 'action=registerDye' in widgets['WardrobeNativeTx']['text'] and 'source=30' in widgets['WardrobeNativeTx']['text']
respond(state,'registerDye')
click('WardrobeRemoveLocked');assert g.WardrobeNative.drafts[11].color is None and g.WardrobeNative.drafts[11].skin==125000002
click('WardrobeSlot4');click('WardrobeRow1');click('WardrobeTryOn');click('WardrobeApply');click('WardrobeConfirmAccept')
assert '%22color%22%3A2066421%2C%22expectedColor%22%3A-1' in widgets['WardrobeNativeTx']['text'],widgets['WardrobeNativeTx']['text']
respond(state,'applyChanges');click('WardrobeCollection')
for bad in ('{','[1,]','"\\uD800"','{} trailing'):
    try:g.WardrobeJSON.decode(bad)
    except Exception:pass
    else:raise AssertionError('Malformed JSON accepted: '+bad)
assert g.WardrobeJSON.decode('{"value":"\\uD83D\\uDE00"}').value==chr(0x1f600)
g.PrivateWardrobe.Hide(g.PrivateWardrobe);g.WardrobeNative_OnEvent('ADDON_TIMER')
assert not g.WardrobeNative.opened and not g.WardrobeNative.pending
assert 'SlotIcon1:100000096' in widgets['WardrobeNativeIcons']['text']
# Double-click tries a card on: a second OnClick on the same card, or the native double-click event.
chat=[]
def drafts():return len(list(g.WardrobeNative.drafts.keys()))
g.DisplayChatMessage=lambda kind,message,*rgb:chat.append(message)
g.WardrobeNative_Open();respond(state)
assert widgets['WardrobeUnlockAll']['visible'] and widgets['WardrobeUnlockAll']['enabled']
assert widgets['WardrobeUnlockAll']['text']=='Unlock All Ready (1)',widgets['WardrobeUnlockAll']['text']
assert 'Double-click an appearance to try it on.' in widgets['WardrobeDetails']['text']
row=widgets['WardrobeUnlockAll']['rect'];tryon=widgets['WardrobeTryOn']['rect'];restore=widgets['WardrobeRestore']['rect']
assert tryon[0]+tryon[2]<=widgets['WardrobeUnlock']['rect'][0]<row[0] and row[0]+row[2]<=restore[0],'Collection action row overlaps'
click('WardrobeRow1');assert drafts()==0
click('WardrobeRow1');assert g.WardrobeNative.drafts[11].skin==125000002
assert '125000002' in widgets['WardrobeNativePreview']['text']
click('WardrobeRow1');click('WardrobeRow1')
assert drafts()==1,'one gesture stages once'
click('WardrobeReset');g.WardrobeNative.clock+=1
click('WardrobeRow3');g.WardrobeNative.query.target=0
g.WardrobeNative_OnEvent('GAME_UI_LBUTTON_DBLCLICK','WardrobeIcon3')
assert g.WardrobeNative.drafts[12].skin==187000002
click('WardrobeRow3');assert drafts()==1,'click after the native event does not stage again'
click('WardrobeReset');g.WardrobeNative.clock+=1
g.WardrobeNative_OnEvent('GAME_UI_LBUTTON_DBLCLICK','WardrobeRow1');assert drafts()==0,'event without its first click ignored'
click('WardrobeRow1');g.WardrobeNative.clock+=1;click('WardrobeRow1');assert drafts()==0,'slow clicks only select'
click('WardrobeOutfits');click('WardrobeRow1');click('WardrobeRow1')
assert g.WardrobeNative.drafts[11].skin==125000002 and g.WardrobeNative.drafts[12].skin==187000002
assert not widgets['WardrobeUnlockAll']['visible']
click('WardrobeReset');click('WardrobeCollection');g.WardrobeNative.clock+=1
# Unlock All Ready: confirmation states the cost, then one unlockAll request.
click('WardrobeUnlockAll')
assert 'Consumes 1 Appearance Unlock.' in widgets['WardrobeConfirmText']['text'] and widgets['WardrobeNativeControl']['text']=='input|0'
click('WardrobeConfirmAccept');assert 'action=unlockAll' in widgets['WardrobeNativeTx']['text']
respond(dict(state,ready=0,unlocked=3,notice='Unlocked 3 appearances. Equipment kept.'))
assert widgets['WardrobeStatus']['text']=='Unlocked 3 appearances. Equipment kept.' and chat==['Wardrobe: Unlocked 3 appearances. Equipment kept.']
assert not widgets['WardrobeUnlockAll']['enabled'] and widgets['WardrobeUnlockAll']['text']=='Unlock All Ready'
g.WardrobeNative.cache=runtime.table();click('WardrobeRefresh');respond(dict(state,ready=5,tickets=2))
click('WardrobeUnlockAll');assert 'Unlock 2 of 5 ready appearances' in widgets['WardrobeConfirmText']['text'];click('WardrobeConfirmCancel')
g.WardrobeNative.cache=runtime.table();click('WardrobeRefresh');respond(dict(state,ready=4,tickets=0,freeUnlock=False))
assert not widgets['WardrobeUnlockAll']['enabled']
click('WardrobeRow2')
assert not widgets['WardrobeUnlock']['enabled']
assert 'You need one Appearance Unlock item.' in widgets['WardrobeDetails']['text']
g.WardrobeNative.cache=runtime.table();click('WardrobeRefresh');respond(dict(state,ready=4,tickets=0,freeUnlock=True))
assert widgets['WardrobeUnlockAll']['enabled']
click('WardrobeUnlockAll');assert 'Free with your Shugo Trade Charter.' in widgets['WardrobeConfirmText']['text'];click('WardrobeConfirmCancel')
g.WardrobeNative.query.target=0;click('WardrobeRow2');assert widgets['WardrobeUnlock']['enabled'],'charter unlocks without tickets'
ui_scale=1;g.WardrobeNative_Layout(1024,768)
assert widgets['WardrobeUnlockAll']['text']=='Unlock All (4)'
# Asmodian Back Mane toggle: hidden for Elyos, visible/non-overlapping for Asmodians across all 5 resolutions,
# preserves staged drafts, and sends toggleMane action.
assert not widgets['WardrobeMane']['visible']
asmo_state=dict(state,asmodian=True,hideMane=False)
g.WardrobeNative.cache=runtime.table();click('WardrobeRefresh');respond(asmo_state)
assert widgets['WardrobeMane']['visible'] and widgets['WardrobeMane']['enabled']
for width,height,scale in [(1024,768,1),(1920,1080,1.125),(2560,1440,1.5),(3440,1440,1.5),(3840,2160,2.25)]:
    ui_scale=scale;g.WardrobeNative_Layout(width,height);g.WardrobeNative_Render()
    rr=widgets['WardrobeReset']['rect'];mr=widgets['WardrobeMane']['rect'];ar=widgets['WardrobeApply']['rect']
    assert rr[0]+rr[2]<mr[0] and mr[0]+mr[2]<ar[0],(width,height,rr,mr,ar)
    assert widgets['WardrobeMane']['text'] in ('Back Mane: Shown','Mane: Shown'),widgets['WardrobeMane']['text']
click('WardrobeRow1');click('WardrobeTryOn');assert g.WardrobeNative.drafts[11].skin==125000002
click('WardrobeMane')
assert '|P|' in widgets['WardrobeNativeTx']['text'] and 'action=toggleMane' in widgets['WardrobeNativeTx']['text']
respond(dict(asmo_state,hideMane=True,notice='Back mane hidden.'),'toggleMane')
assert widgets['WardrobeMane']['text'] in ('Back Mane: Hidden','Mane: Hidden'),widgets['WardrobeMane']['text']
assert g.WardrobeTheme.images['WardrobeMane:0']=='button_selected'
assert widgets['WardrobeStatus']['text']=='Back mane hidden.'
assert g.WardrobeNative.drafts[11].skin==125000002,'toggleMane must preserve staged appearance drafts'
g.PrivateWardrobe.Hide(g.PrivateWardrobe);g.WardrobeNative_OnEvent('ADDON_TIMER')
chs=json.loads((ROOT/'client-mods/launcher/chs/mod-text.json').read_text(encoding='utf-8'))
g.AFTranslate=lambda value:chs.get(str(value),value)
g.Widget_TriggerScript('PrivateWardrobe','OnLoad','')
assert widgets['PrivateWardrobe']['text']=='外观衣柜' and tree.find(".//Widget[@name='WardrobeConfirm']").get('type')=='container'
assert widgets['WardrobeRefresh']['text']=='刷新' and widgets['WardrobeCollection']['text']=='外观收藏'
assert widgets['WardrobeOutfits']['text']=='已保存套装' and widgets['WardrobeDyes']['text']=='染色剂'
assert widgets['WardrobeCategory1']['text']=='全部' and widgets['WardrobeCategory2']['text']=='武器'
assert widgets['WardrobeSlot1']['tooltip']=='主手' and widgets['WardrobeSlot2048']['tooltip']=='肩甲'
assert widgets['WardrobeFilter']['items']==['已解锁','可解锁','所有外观','未解锁']
g.WardrobeNative_Open()
g.WardrobeNative.pending.action='applyChanges'
respond(dict(state,notice='Applied 2 appearance changes.'))
assert widgets['WardrobeStatus']['text']=='已应用 2 项外观更改。'
assert widgets['WardrobeCharacter']['text']=='Babe | 已装备外观'
g.WardrobeNative.pending=None;g.WardrobeNative.busy=False;g.WardrobeNative_Fetch(runtime.table(action='unlockAll'))
respond(dict(state,notice='Unlocked 3 of 5 ready appearances. Get more Appearance Unlock items for the rest.'))
assert widgets['WardrobeStatus']['text']=='已解锁 3 个外观（共 5 个可解锁）。获取更多外观解锁券以解锁其余外观。'
assert widgets['WardrobeUnlockAll']['text'].startswith('一键解锁')
print('PASS: registered native OnClick scripts, bounded icon assignments, cursor hover metadata; actual client Widget.lua with Lua 5.1, unique native widgets, five resolutions, headwear/wings/multiple drafts, locked-skin gating, apply/unlock requests, modal errors, saved outfits, native tooltip requests, JSON bounds, close lifecycle, Simplified Chinese localization, double-click try-on (OnClick pair and native event, deduplicated), Unlock All Ready costs/charter/partial and its chat record')
