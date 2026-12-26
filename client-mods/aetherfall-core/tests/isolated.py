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
        AFCore.PluginSlotStats = function() return 28 - freeSlots, 28, freeSlots, #destroyed end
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
        AFCore.PluginSlotStats, AFCore.DestroyDialog = prevStats, prevDestroy
    ''')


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
