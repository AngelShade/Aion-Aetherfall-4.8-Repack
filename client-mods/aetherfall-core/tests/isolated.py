"""Load each feature with Core and only its declared transitive dependencies."""
import argparse
import os
from pathlib import Path
import sys

HERE = Path(__file__).resolve().parent
SOURCE = HERE.parent
if os.environ.get('AION_LUA_TEST_DEPS'):
    sys.path.insert(0, os.environ['AION_LUA_TEST_DEPS'])
sys.path.insert(0, str(SOURCE))
sys.path.insert(0, str(HERE / 'trace'))
from lua_package import load_order
from lint import module_spec, tokens
from runtime import Runtime


class Recorder:
    scenario = 'isolated'

    def __init__(self):
        self.calls = []

    def write(self, kind, name, args=(), result=()):
        self.calls.append((kind, name, args, result))


def fresh(client, core):
    recorder = Recorder()
    runtime = Runtime(client, recorder, framework_only=True)
    runtime.lua.execute('debug.sethook()')
    for source in core:
        runtime.load(source, (SOURCE / source).read_bytes())
    for source, _ in load_order(SOURCE):
        if source.startswith(('datatexts/', 'tags/')):
            runtime.load(source, (SOURCE / source).read_bytes())
    runtime.lua.execute('AF.Native:SetResources(AFUI_DESIGN,AFUI_MENU,AFUI_LAZY)')
    assert runtime.g.AFUI is None and runtime.g.AFHUD is None, 'isolation must exclude Compat'
    return runtime, recorder


def closure(owner, specs):
    visiting, included = set(), set()

    def visit(name):
        if name in visiting:
            raise AssertionError('dependency cycle: ' + name)
        if name in included:
            return
        if name not in specs:
            raise AssertionError('missing dependency: ' + name)
        visiting.add(name)
        for dependency in specs[name][1]:
            visit(dependency)
        visiting.remove(name)
        included.add(name)

    visit(owner)
    return included


def core_contract(client, core):
    runtime, _ = fresh(client, core)
    runtime.lua.execute('''
        local bad=AF:NewModule('IsolatedFailure')
        AF.DB:RegisterTemplate('IsolationTemplate',{count={2,'int',1,4,1}})
        local good=AF:NewModule('IsolatedSurvivor',{defaults={amount={2,'int',1,4,1},
            personal={1,'int',1,4,1,scope='character'}, shared={1,'int',1,4,1,scope='account'}},
            instances={first={template='IsolationTemplate'},second={template='IsolationTemplate',defaults={count=3}}}})
        local badTicks,goodTicks=0,0
        bad:Every(1,function() badTicks=badTicks+1 end)
        good:Every(1,function() goodTicks=goodTicks+1 end)
        function bad:Explode() error('isolated failure probe') end
        function good:Count() return goodTicks end
        AF:Start()
        assert(not pcall(function() good.db.amount=3 end),'settings must be read-only')
        assert(not pcall(function() AF.DB:Set('IsolatedSurvivor','amount',99) end),'schema must reject invalid settings')
        AF.DB:Set('IsolatedSurvivor','amount',3)
        assert(good.db.amount==3)
        assert(good.db.first.count==2 and good.db.second.count==3,'template instance defaults leaked')
        assert(not pcall(function() good.db.first.count=4 end),'instance view is mutable')
        AF.DB:Set('IsolatedSurvivor','first.count',4)
        assert(good.db.first.count==4 and good.db.second.count==3,'instance write changed its sibling')
        assert(AF.DB:Scope('IsolatedSurvivor','amount')=='profile')
        assert(AF.DB:Scope('IsolatedSurvivor','personal')=='character')
        assert(AF.DB:Scope('IsolatedSurvivor','shared')=='account')
        assert(AF.DB:SetModuleScope('IsolatedSurvivor','character'))
        assert(AF.DB:Scope('IsolatedSurvivor','amount')=='character' and good.db.amount==3)
        assert(AF.DB:Scope('IsolatedSurvivor','shared')=='account','module scope overrode explicit account scope')
        local public=AF:GetModule('IsolatedSurvivor')
        assert(not pcall(function() return public.db end),'module state leaked through GetModule')
        assert(not pcall(function() public.extra=1 end),'module interface must be read-only')
        AF:Call('IsolatedFailure','Explode')
        assert(not AF:IsFailed('IsolatedFailure'),'one transient error must not disable a module')
        AF:Call('IsolatedFailure','Explode'); AF:Call('IsolatedFailure','Explode')
        assert(AF:IsFailed('IsolatedFailure'))
        AF.Events:Advance(1)
        assert(badTicks==0,'failed module retained a timer')
        assert(public:Count()==1,'another module stopped after its neighbour failed')
    ''')
    runtime, _ = fresh(client, core)
    runtime.lua.execute('''
        local E=AF.Events
        local A,B,C=AF:NewModule('EvA'),AF:NewModule('EvB'),AF:NewModule('EvC')
        local log={}
        local function mark(s) return function(_,...) log[#log+1]=s; return ... end end
        local function take() local r=table.concat(log,','); log={}; return r end
        -- equal priority keeps registration order; lower priority runs first; duplicates run twice
        A:Listen('ord',mark('a1')); B:Listen('ord',mark('b')); A:Listen('ord',mark('a2'))
        C:Listen('ord',mark('c-early'),-1); B:Listen('ord',mark('b'))
        E:Send('ord'); assert(take()=='c-early,a1,b,a2,b','ordering: '..table.concat(log,','))
        -- additions during dispatch wait for the next dispatch; removals still run in this one
        local added=false
        A:Listen('mut',function() log[#log+1]='a'
            if not added then added=true; B:Listen('mut',mark('late')) end end)
        C:Listen('mut',mark('c'))
        E:Send('mut'); assert(take()=='a,c','added subscriber ran in the same dispatch')
        E:Send('mut'); assert(take()=='a,c,late','added subscriber missed the next dispatch')
        C:Listen('rm',function() log[#log+1]='first'; E:Remove('EvB') end,-1)
        B:Listen('rm',mark('removed'))
        E:Send('rm'); assert(take()=='first,removed','removed subscriber skipped in the running dispatch')
        E:Send('rm'); assert(take()=='first','removed subscriber ran in the next dispatch')
        -- nested dispatch sees registrations already made; outer snapshot is kept
        local depth=0
        A:Listen('outer',function()
            log[#log+1]='o1'
            B:Listen('inner',mark('i-new'))
            if depth==0 then depth=1; E:Send('inner') end
        end)
        C:Listen('outer',mark('o2'))
        A:Listen('inner',mark('i-old'),-1)
        E:Send('outer'); assert(take()=='o1,i-old,i-new,o2','nested dispatch: '..table.concat(log,','))
        -- arguments are forwarded; client events get the event name first
        local got
        A:On('ARGS',function(_,...) got=table.concat({...},'|') end)
        E:Client('ARGS',1,2); assert(got=='ARGS|1|2','client args: '..tostring(got))
        local ph
        A:Phase('save',function(_,x) ph=x end); E:RunPhase('save',7); assert(ph==7)
        -- one failing subscriber does not stop its neighbours
        local fail=AF:NewModule('EvFail'); local ran=0
        fail:Listen('boom',function() error('boom probe') end,-1)
        A:Listen('boom',function() ran=ran+1 end)
        E:Send('boom'); assert(ran==1,'failure stopped later subscribers')
    ''')
    runtime, _ = fresh(client, core)
    runtime.lua.execute('''
        local P = AF.DialogPool
        P:Reset()
        local resets = {}
        local destroyed = {}
        local freeSlots = 5
        local prevStats, prevDestroy = AFCore.PluginSlotStats, AFCore.DestroyDialog
        AFCore.PluginSlotStats = function() return 20 - freeSlots, 20, freeSlots, #destroyed end
        AFCore.DestroyDialog = function(name)
            destroyed[#destroyed + 1] = name
            return true -- simulates async UI-thread queue: freeSlots stays unchanged until flush
        end
        P:Register('LazyA', '<Dialog name="LazyA"/>', {isBrowser = false, onReset = function() resets.A = (resets.A or 0) + 1 end})
        P:Register('LazyB', '<Dialog name="LazyB"/>', {isBrowser = false, onReset = function() resets.B = (resets.B or 0) + 1 end})
        P:Register('LazyC', '<Dialog name="LazyC"/>', {isBrowser = false, onReset = function() resets.C = (resets.C or 0) + 1 end})
        P:Register('LazyD', '<Dialog name="LazyD"/>', {isBrowser = false, onReset = function() resets.D = (resets.D or 0) + 1 end})
        P:Register('WebHost', '<Dialog name="WebHost"/>', {isBrowser = true})
        P:Register('HudKeep', '<Dialog name="HudKeep"/>', {alwaysMounted = true})
        -- Ensure A, D, and B; hide & close A then D so A is oldest LRU, keep B open.
        local ready, built = P:Ensure('LazyA'); assert(not ready and built and _G.LazyA ~= nil)
        _G.LazyA:Hide(); P:MarkClosed('LazyA')
        ready, built = P:Ensure('LazyD'); assert(not ready and built and _G.LazyD ~= nil)
        _G.LazyD:Hide(); P:MarkClosed('LazyD')
        ready, built = P:Ensure('LazyB'); assert(not ready and built and _G.LazyB ~= nil)
        _G.WebHost = {IsVisible = function() return 0 end}
        _G.HudKeep = {IsVisible = function() return 0 end}
        -- Verify visible dialog is NOT evicted even if marked closed.
        P:Register('LazyVis', '<Dialog name="LazyVis"/>', {isBrowser = false})
        freeSlots = 2
        ready, built = P:Ensure('LazyC')
        assert(not ready and built and _G.LazyC ~= nil)
        assert(#destroyed == 1 and destroyed[1] == 'LazyA' and _G.LazyA == nil and resets.A == 1, 'async LRU must evict exactly 1 oldest closed non-Browser dialog')
        assert(_G.LazyD ~= nil, 'must not drain second closed dialog while async destroy is queued')
        assert(P:CoolingDown('LazyA') and not select(2, P:Ensure('LazyA')), 'must honor 2-tick destroy cooldown')
        P:Tick(); P:Tick(); assert(not P:CoolingDown('LazyA'))
        assert(_G.LazyB ~= nil and _G.WebHost ~= nil and _G.HudKeep ~= nil, 'must never evict open/browser/alwaysMounted dialog')
        assert(not P:Destroy('WebHost', false), 'must refuse destroying browser host without force')
        assert(not P:Destroy('HudKeep', true), 'must refuse destroying alwaysMounted HUD dialog')
        assert(not AF.Native.IsPluginSlot(0x206) and not AF.Native.IsPluginSlot(0x20d), '0x206..0x20d are stock Character Creation dialogs')
        assert(AF.Native.IsPluginSlot(0x20e) and AF.Native.IsPluginSlot(0x221), '0x20e..0x221 are stock plugin slots')
        assert(#AF.Native.PluginSlots() == 20, 'plugin slot pool must be pure stock 20 slots')
        local used, total = P:SlotStats()
        assert(total == 20 and used == 20 - freeSlots)
        AFCore.PluginSlotStats, AFCore.DestroyDialog = prevStats, prevDestroy
    ''')


def lazy_dialog_regression(client, core):
    runtime, _ = fresh(client, core)
    runtime.load('modules/Appearance.lua', (SOURCE / 'modules/Appearance.lua').read_bytes())
    runtime.load('WardrobeTheme.lua', (SOURCE.parent / 'transmog-menu/WardrobeTheme.lua').read_bytes())
    runtime.load('SeasonPassTheme.lua', (SOURCE.parent / 'season-pass/SeasonPassTheme.lua').read_bytes())
    runtime.load('WardrobeNative.lua', (SOURCE.parent / 'transmog-menu/WardrobeNative.lua').read_bytes())
    runtime.load('SeasonPassNative.lua', (SOURCE.parent / 'season-pass/SeasonPassNative.lua').read_bytes())
    runtime.lua.execute('''
        local events = 0
        local probe = AF:NewModule('AppearanceProbe', {needs = {'Appearance'}})
        probe:Listen('AppearanceChanged', function() events = events + 1 end)
        PrivateWardrobe, WardrobeConfirm, PrivateSeasonPass = nil, nil, nil
        assert(WardrobeTheme_Sync(true) == true)
        assert(WardrobeTheme.aion2 == true and next(WardrobeTheme.images) == nil)
        assert(WardrobeTheme_Sync(false) == true)
        assert(WardrobeTheme.aion2 == false)
        WardrobeTheme_Apply()
        SeasonPassTheme_Apply()
        assert(WardrobeTheme_Image(nil, 0, 'window') == nil)
        assert(WardrobeTheme_Button(nil, false, false) == nil)
        AF:Start()
        AF.DB:Set('Appearance', 'aion2Options', 1)
        AF:Enable()
        assert(not AF:IsFailed('Appearance') and not AF:Error('Appearance'), 'Appearance failed with nil PrivateWardrobe: ' .. tostring(AF:Error('Appearance')))
        assert(events >= 1, 'AppearanceChanged must fire even when PrivateWardrobe is unmounted')
        WardrobeNative.iconPaths = {SlotIcon1 = 'stale'}
        WardrobeNative_ResetDialog()
        assert(next(WardrobeNative.iconPaths) == nil, 'WardrobeNative_ResetDialog must clear iconPaths')
        SeasonPassNative.iconPaths = {SPCellIcon1 = 'stale'}
        SeasonPassNative.lastIconPayload = 'stale'
        SeasonPassNative_ResetDialog()
        assert(next(SeasonPassNative.iconPaths) == nil and SeasonPassNative.lastIconPayload == nil, 'SeasonPassNative_ResetDialog must clear icon caches')
    ''')
    import prepare
    consolidated = prepare.consolidate_private_menus((SOURCE.parent / 'transmog-menu/PrivateMenus.lua').read_bytes())
    runtime.load('PrivateMenus.lua', consolidated)
    runtime.lua.execute('''
        local loaded, helpCalls = {}, 0
        local prevCore = AetherfallCore
        AetherfallCore = function(cmd, ...)
            if cmd == 'helpview' then helpCalls = helpCalls + 1; return true end
            return prevCore(cmd, ...)
        end
        PRIVATE_PLAYERBOTS_URL = 'http://127.0.0.1:8091/market/companions'
        PRIVATE_ACCOUNT_URL = 'http://127.0.0.1:8091/market/account'
        PrivateCompanions = {Show = function() end, SetText = function() end}
        PrivateCompanionsBrowser = {LoadUrlWithWebAuth = function(_, u) loaded[#loaded + 1] = u end}
        PrivateCompanions_Open('')
        PrivateCompanions_Open()
        PrivateAccount_Open()
        PrivateHelpRequests_Open()
        AetherfallCore = prevCore
        assert(loaded[1] == PRIVATE_PLAYERBOTS_URL, 'empty slash arg loaded blank URL: ' .. tostring(loaded[1]))
        assert(loaded[2] == PRIVATE_PLAYERBOTS_URL, 'nil URL failed: ' .. tostring(loaded[2]))
        assert(loaded[3] == PRIVATE_ACCOUNT_URL, 'account URL failed: ' .. tostring(loaded[3]))
        assert(loaded[4] == PRIVATE_PLAYERBOTS_URL and helpCalls == 1, 'help requests URL failed: ' .. tostring(loaded[4]))
    ''')


def lazy_init_addon_dialog_regression(client, core):
    """Prove all 6 lazy dialogs drop OnClick before UI-thread initaddon and succeed after."""
    import re
    import xml.etree.ElementTree as ET
    runtime, _ = fresh(client, core)
    # fresh() loads frozen AetherfallCore.lua; load current AetherfallCore.lua to test InitAddonDialog.
    runtime.load('AetherfallCore.lua', (SOURCE / 'AetherfallCore.lua').read_bytes())
    # runtime.py omits SimpleHTML.lua (used by WardrobeDetails htmlview) from its minimal widget list.
    runtime.lua.execute('if not CreateSimpleHTML then function CreateSimpleHTML() return Widget:new() end end')
    import prepare
    lazy_sources = {}
    for d in prepare.screens()[1]:
        lazy_sources[d.get('name')] = ET.tostring(d, encoding='unicode')
    import importlib.util
    for mod_name, path, builder in (
        ('sp_layout', SOURCE.parent / 'season-pass/generate_xml.py', 'build_xml'),
        ('w_layout', SOURCE.parent / 'transmog-menu/native_wardrobe_layout.py', 'build'),
    ):
        spec = importlib.util.spec_from_file_location(mod_name, path)
        mod = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(mod)
        raw = getattr(mod, builder)()
        if isinstance(raw, bytes):
            raw = raw.decode('utf-8-sig')
        for node in ET.fromstring(raw):
            if node.tag == 'Dialog':
                lazy_sources[node.get('name')] = ET.tostring(node, encoding='unicode')
    rc_xml = (SOURCE.parent / 'transmog-menu/RelicCalc.xml')
    if not rc_xml.is_file():
        from codec import read_pak
        with read_pak(client / 'Plugin/RelicCalc/RelicCalc.pak') as z:
            lazy_src = z.read('AetherfallLazy.lua').decode('utf-8', 'replace')
        m = re.search(r"\{'RelicCalc',\s*\[==\[(.*?)\]==\]\}", lazy_src, re.S)
        assert m, 'missing RelicCalc XML in RelicCalc.pak'
        lazy_sources['RelicCalc'] = m.group(1)
    else:
        for node in ET.fromstring(rc_xml.read_text(encoding='utf-8-sig')):
            if node.tag == 'Dialog':
                lazy_sources['RelicCalc'] = ET.tostring(node, encoding='unicode')
    pb_src = (SOURCE.parent / 'playerbots/PlayerBotBar.lua').read_text(encoding='utf-8-sig')
    m_pull = re.search(r'local PULL_XML=\[==\[(.*?)\]==\]', pb_src, re.S)
    assert m_pull, 'missing PULL_XML in PlayerBotBar.lua'
    lazy_sources['PlayerBotPull'] = m_pull.group(1)
    cases = [
        ('AFUIOptions', 'AFUIOptionsAnchors', 'AFUI', 'Click'),
        ('AFUIMovers', 'AFUIEditorSave', 'AFUI', 'Editor'),
        ('PrivateWardrobe', 'WardrobeRefresh', None, 'WardrobeNative_Click'),
        ('PrivateSeasonPass', 'SPCloseBtn', None, 'SeasonPassNative_Close'),
        ('RelicCalc', 'Close_Button', None, 'Close_Button_OnClick'),
        ('PlayerBotPull', 'PlayerBotPullSkip', None, 'PlayerBotPull_Finish'),
    ]
    # Verify all 6 lazy XML sources are present and clear any pre-seeded dialog stub.
    runtime.g.AF.DialogPool.Reset(runtime.g.AF.DialogPool)
    for dlg, btn, obj, fn in cases:
        assert dlg in lazy_sources, 'missing lazy XML source for ' + dlg
        for ident in [k for k, v in runtime.dialogs.items() if v['name'] == dlg]:
            runtime.dialogs.pop(ident)
        runtime.widgets.pop(dlg, None)
        runtime.g[dlg] = None
        runtime.init_pending.discard(dlg)
        runtime.g.LAZY_TEST_XML = lazy_sources[dlg]
        runtime.lua.execute(f'''
            TRACE_LAZY_CLICKS = TRACE_LAZY_CLICKS or {{}}
            TRACE_LAZY_LOADS = TRACE_LAZY_LOADS or {{}}
            local key = '{dlg}'
            if '{obj or ""}' ~= '' then
                _G['{obj}'] = _G['{obj}'] or {{}}
                _G['{obj}']['{fn}'] = function() TRACE_LAZY_CLICKS[key] = (TRACE_LAZY_CLICKS[key] or 0) + 1 end
            else
                _G['{fn}'] = function() TRACE_LAZY_CLICKS[key] = (TRACE_LAZY_CLICKS[key] or 0) + 1 end
            end
            AF.DialogPool:Register(key, LAZY_TEST_XML, {{isBrowser = false}})
            local ready, built = AF.DialogPool:Ensure(key)
            assert(not ready and built, key .. ' did not mount lazily')
            assert(_G[key] ~= nil and _G['{btn}'] ~= nil, key .. ' missing root or button')
            _G[key]:SetScript('OnLoad', function() TRACE_LAZY_LOADS[key] = (TRACE_LAZY_LOADS[key] or 0) + 1 end)
            -- Real OnClick before initaddon must be dropped silently (empty m_strAddonName).
            Widget_TriggerScript('{btn}', 'OnClick')
            assert((TRACE_LAZY_CLICKS[key] or 0) == 0, key .. ' OnClick fired before initaddon!')
            -- First RunOnLoad queues initaddon and returns false without firing OnLoad.
            assert(AF.DialogPool:RunOnLoad(key) == false, key .. ' RunOnLoad must wait for initaddon')
            assert((TRACE_LAZY_LOADS[key] or 0) == 0, key .. ' OnLoad fired before initaddon!')
            -- Still blocked before UI thread flushes initaddon.
            Widget_TriggerScript('{btn}', 'OnClick')
            assert((TRACE_LAZY_CLICKS[key] or 0) == 0, key .. ' OnClick fired while initaddon still pending!')
        ''')
        runtime.flush_init_queue()
        runtime.lua.execute(f'''
            local key = '{dlg}'
            assert(AF.DialogPool:RunOnLoad(key) == true, key .. ' RunOnLoad must succeed after UI-thread initaddon')
            assert((TRACE_LAZY_LOADS[key] or 0) == 1, key .. ' OnLoad must run exactly once')
            assert(AF.DialogPool:RunOnLoad(key) == true and TRACE_LAZY_LOADS[key] == 1, key .. ' RunOnLoad must be idempotent')
            Widget_TriggerScript('{btn}', 'OnClick')
            assert(TRACE_LAZY_CLICKS[key] == 1, key .. ' OnClick failed after initaddon completed!')
        ''')
    # Verify bounded 60-tick cap when initaddon never flushes and nil fallback on older core DLLs.
    runtime.lua.execute('''
        local stuckLoads = 0
        AF.DialogPool:Register('StuckDlg', '<Dialog name="StuckDlg"/>', {isBrowser = false})
        AF.DialogPool:Ensure('StuckDlg')
        StuckDlg:SetScript('OnLoad', function() stuckLoads = stuckLoads + 1 end)
        for i = 1, 59 do
            assert(AF.DialogPool:RunOnLoad('StuckDlg') == false and stuckLoads == 0)
        end
        assert(AF.DialogPool:RunOnLoad('StuckDlg') == true and stuckLoads == 1, '60-tick safety cap did not release')
    ''')
    prev_core = runtime.g.AetherfallCore
    runtime.g.AetherfallCore = lambda cmd, *a: None
    runtime.load('AetherfallCore.lua', (SOURCE / 'AetherfallCore.lua').read_bytes())
    runtime.lua.execute("assert(AFCore.InitAddonDialog('AnyDlg') == true, 'nil initaddon return must degrade gracefully')")
    runtime.g.AetherfallCore = prev_core
    runtime.load('AetherfallCore.lua', (SOURCE / 'AetherfallCore.lua').read_bytes())


def exercise(client, owner, specs, module_order, core, elements):
    included = closure(owner, specs)
    runtime, recorder = fresh(client, core)
    for name in module_order:
        if name in included:
            source = specs[name][0]
            runtime.load(source, (SOURCE / source).read_bytes())
            for source in elements.get(name, ()):
                runtime.load(source, (SOURCE / source).read_bytes())
    runtime.character = 'IsolatedCharacter'
    runtime.lua.execute('''
        AF:Start()
        for _,name in ipairs(AF:Names()) do AF:Call(name,'OnLoad') end
        AF:Enable()
        AF.Events:Client('PLAYER_ENTERING_WORLD')
        for tick=1,45 do AF.Events:Client('ADDON_TIMER'); AF.Events:Advance(tick) end
    ''')
    runtime.g.ISOLATED_OWNER = owner
    # Public setting writes must work without another feature's implementation
    # object or a mutable compatibility table supplied by the test.
    runtime.lua.execute('''
        local changed={}
        for _,old in AF.DB:Settings() do
            local owner,key=AF.DB:Owner(old)
            if owner==ISOLATED_OWNER and not changed[key] then
                local rule=AF.DB:Rule(owner,key)
                AF.DB:Set(owner,key,rule[1]);changed[key]=true
            end
        end
        AF:Call(ISOLATED_OWNER,'OnProfile')
        for _,name in ipairs(AF:Names()) do assert(not AF:IsFailed(name) and not AF:Error(name),'failed module: '..name..': '..tostring(AF:Error(name))) end
        AF:Disable()
        for _,name in ipairs(AF:Names()) do assert(not AF:IsFailed(name),'disable failed module: '..name) end
        assert(AFUI==nil and AFHUD==nil,'a feature created a legacy compatibility table')
    ''')
    return len(included), len(recorder.calls)


def action_interact_placement_regression(client, core):
    """Prove standalone AFHInteract avoids AddonDialog:SetRect (1280x960 remap) across scales."""
    runtime, _ = fresh(client, core)
    # fresh() loads frozen AetherfallCore.lua; load current AetherfallCore.lua for ActionInteract/InteractPrompt.
    runtime.load('AetherfallCore.lua', (SOURCE / 'AetherfallCore.lua').read_bytes())
    runtime.load('modules/Lifecycle.lua', (SOURCE / 'modules/Lifecycle.lua').read_bytes())
    runtime.load('modules/ActionInteract.lua', (SOURCE / 'modules/ActionInteract.lua').read_bytes())
    import importlib.util
    spec = importlib.util.spec_from_file_location('ai_layout', SOURCE / 'layout/action_interact.py')
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    runtime.g.LoadXMLWidget(runtime.table(mod.dialog()))
    runtime.drain_widgets()
    calls = []
    orig_write = runtime.r.write
    def spy(kind, name, args=(), result=()):
        if kind == 'widget' and name in ('SetWidgetRect', 'SetWidgetPos', 'SetWidgetPosForced', 'SetWidgetSize'):
            if len(args) > 1 and str(args[1]) == 'AFHInteract':
                calls.append((name, tuple(args[2:])))
        return orig_write(kind, name, args, result)
    runtime.r.write = spy
    runtime.dialogs[0x218] = {'name': 'AFHInteract', 'x': 0.0, 'y': 0.0, 'w': 228.0, 'h': 38.0,
                              'shown': False, 'class': 0, 'instance': 0x218, 'flags': 0x204006}
    runtime.character = 'InteractCharacter'
    runtime.action_interact['nearbyInteract'] = True
    runtime.interact_prompt = (True, 'Talk', 'Leah', 1, 1, 2.0, 'F')
    runtime.lua.execute('''
        AF:Start()
        AF:Enable()
        AF.Events:Client('PLAYER_ENTERING_WORLD')
        for i=1,5 do AF.Events:Client('ADDON_TIMER'); AF.Events:Advance(i) end
        AF.DB:SetPosition(AF.DB:ProfileName()..'.2091', {0.43652, 0.65729})
        AF:Call('ActionInteract', 'Refresh')
    ''')
    assert runtime.g.AF.Call(runtime.g.AF, 'ActionInteract', 'IsShown'), (
        'AFHInteract did not show during setup; error=' + str(runtime.g.AF.Error(runtime.g.AF, 'ActionInteract')))
    for scale, sw, sh in ((1.125, 1920, 1080), (1.0, 1920, 1080), (0.8, 1920, 1080), (1.5, 2560, 1440)):
        calls.clear()
        runtime.sw, runtime.sh, runtime.scale = sw, sh, scale
        runtime.lua.execute("AF:Send('RefreshMovers')")
        assert not any(c[0] in ('SetWidgetRect', 'SetWidgetPos') for c in calls), (
            f'AFHInteract must not call SetRect/SetPos (1280x960 remap) at scale={scale}: {calls}')
        ops = [c[0] for c in calls]
        assert ops == ['SetWidgetSize', 'SetWidgetPosForced'], f'Expected SetSize then SetPosForced at scale={scale}, got {calls}'
        rx, ry, rw, rh = runtime.widgets['AFHInteract']['rect']
        # Mover box left = saved_x * sw, width = 228 * scale, pill centered on mover box.
        want_cx = (0.43652 * sw) + (228.0 * scale) * 0.5
        got_cx = rx + rw * 0.5
        want_y = 0.65729 * sh
        assert abs(got_cx - want_cx) <= scale + 0.01, (
            f'AFHInteract center mismatch at scale={scale} ({sw}x{sh}): got_cx={got_cx:.2f}, want_cx={want_cx:.2f}, rect={(rx,ry,rw,rh)}')
        assert abs(ry - want_y) <= scale + 0.01, (
            f'AFHInteract y mismatch at scale={scale} ({sw}x{sh}): ry={ry:.2f}, want_y={want_y:.2f}')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--client', type=Path, required=True)
    args = parser.parse_args()
    order = load_order(SOURCE)
    core = [source for source, _ in order if source.startswith('core/')]
    specs, module_order, elements = {}, [], {}
    for source, _ in order:
        if Path(source).parent.as_posix() == 'modules':
            owner, needs = module_spec(tokens((SOURCE / source).read_text(encoding='utf-8-sig')))
            if owner in specs:
                raise SystemExit('Duplicate module: ' + owner)
            specs[owner] = source, needs
            module_order.append(owner)
        elif Path(source).parent.as_posix() == 'modules/unitframes':
            elements.setdefault('UnitFrames', []).append(source)
        elif source.startswith('modules/'):
            raise SystemExit('Undeclared module provider: ' + source)
    if elements and 'UnitFrames' not in specs:
        raise SystemExit('UnitFrames elements have no owning module')
    if not specs or not core:
        raise SystemExit('The manifest must contain Core and feature modules')
    failures = []
    try:
        core_contract(args.client, core)
        print('PASS: Core state isolation, schema validation and failure containment')
    except Exception as error:
        failures.append('Core')
        print('FAIL: Core:', error)
    try:
        lazy_dialog_regression(args.client, core)
        print('PASS: Nil lazy dialogs (WardrobeTheme, SeasonPassTheme, Appearance, PrivateCompanions empty slash URL)')
    except Exception as error:
        failures.append('LazyDialogs')
        print('FAIL: LazyDialogs:', error)
    try:
        lazy_init_addon_dialog_regression(args.client, core)
        print('PASS: All 6 lazy dialogs drop OnClick before initaddon and succeed after UI-thread init')
    except Exception as error:
        failures.append('LazyInitAddon')
        print('FAIL: LazyInitAddon:', error)
    try:
        action_interact_placement_regression(args.client, core)
        print('PASS: AFHInteract uses SetSize+SetPosForced (no 1280x960 SetRect remap) across scales 0.8..1.5')
    except Exception as error:
        failures.append('ActionInteractPlacement')
        print('FAIL: ActionInteractPlacement:', error)
    for owner in module_order:
        try:
            count, calls = exercise(args.client, owner, specs, module_order, core, elements)
            print(f'PASS: {owner} with {count - 1} declared dependencies ({calls} recorded boundary calls)')
        except Exception as error:
            failures.append(owner)
            print(f'FAIL: {owner}: {error}')
    if failures:
        raise SystemExit('FAILED isolation: ' + ', '.join(failures))
    print(f'PASS: {len(specs)} modules without Compat or undeclared feature implementations')


if __name__ == '__main__':
    main()
