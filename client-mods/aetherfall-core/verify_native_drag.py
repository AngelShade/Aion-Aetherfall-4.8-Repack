"""Run the real NativeDragTick and besideOwner from modules/Placement.lua on scripted cursor and window paths."""
from pathlib import Path
import os
import re
import sys

HERE = Path(__file__).resolve().parent
if os.environ.get('AION_LUA_TEST_DEPS'):
    sys.path.insert(0, os.environ['AION_LUA_TEST_DEPS'])
from lupa.lua51 import LuaRuntime  # noqa: E402

PLUGIN_FIRST = 0x20e
TRACKER = 186
SCREEN = (1920, 1080)
WIDTH, HEIGHT = 258.75, 756.0
PLACEMENT = HERE / 'modules/Placement.lua'


def placement_text():
    return PLACEMENT.read_text(encoding='utf-8').replace('\r\n', '\n')


def tick_source():
    text = placement_text()
    hit = re.search(r'local function nativeDragHit\(.*?\nend\n', text, re.S)
    tick = re.search(r'function M:NativeDragTick\(\).*?\n    S\.nativeDown=down\nend\n', text, re.S)
    assert hit and tick, 'nativeDragHit / M:NativeDragTick not found in modules/Placement.lua'
    return hit.group(0) + '\n' + tick.group(0)


def beside_source():
    text = placement_text()
    match = re.search(r'local function besideOwner\(.*?\nend\n', text, re.S)
    assert match, 'besideOwner not found in modules/Placement.lua'
    return match.group(0)


def drag(path):
    """path: (cursor x, cursor y, down, window x, window y, height) per tick. Returns the saved spot, or None."""
    lua = LuaRuntime(unpack_returned_tuples=True)
    g = lua.globals()
    state = dict(row=path[0], saved=None)

    def cursor(*_):
        return state['row'][0], state['row'][1], state['row'][2]

    def window(id):
        if id != TRACKER:
            return None
        row = state['row']
        return lua.table(name='quest_indicator_dialog', x=row[3], y=row[4], w=WIDTH, h=row[5], shown=True, flags=8, instance=1)

    def remember(id, d, x, y, sw, sh):
        state['saved'] = (x / sw, y / sh)

    g.AFCore = lua.table(Cursor=cursor, Rect=lambda *_: None)
    g.dialog, g.remember = window, remember
    g.screen = lambda: SCREEN
    g.PLUGIN_FIRST = PLUGIN_FIRST
    g.D = lua.table(chat=0x0d)
    g.M = lua.table()
    g.S = lua.table(nativeDown=False)
    g.aion2 = False
    lua.execute('''
        AF = {
            Native = { IsPluginSlot = function(id) return id >= 0x20e or (id >= 0x1bc and id <= 0x1e8) end },
            Call = function(_, mod, method)
                if mod == 'Lifecycle' and method == 'IsSettled' then return true end
                if mod == 'Lifecycle' and method == 'IsUnlocked' then return false end
                return nil
            end,
            Send = function() end,
        }
        function nativeMovable() return true end
        function owned() return false end
        function identity(d) return d.name .. ':' .. tostring(d.instance) end
        function followOwners() end
    ''')
    lua.execute(tick_source())
    tick = g.M.NativeDragTick
    for row in path:
        state['row'] = row
        tick(g.M)
    return state['saved']


def line(start, end, steps):
    return [tuple(a + (b - a) * i / steps for a, b in zip(start, end)) for i in range(steps + 1)]


def main():
    h = HEIGHT
    # Dragged from 0.722 back to the right edge: the window stops, the cursor keeps going.
    edge = 1920 - WIDTH
    path = [(1400 + 275 * i / 10 + 40 * (i > 9), 340 + i * 3, True, min(edge, 1386.24 + 275 * i / 10 + 40 * (i > 9)), 324, h) for i in range(11)]
    saved = drag(path + [(1715, 370, False, edge, 324, h)])
    assert saved and abs(saved[0] * 1920 - edge) < 1 and abs(saved[1] - .3) < .001, saved
    # Bottom limit: a horizontal drag that drifts down, with the window held at that limit.
    saved = drag([(1500 + i * 10, 400 + i * 4, True, 1386 + i * 10, 324, h) for i in range(8)] + [(1570, 428, False, 1456, 324, h)])
    assert saved and abs(saved[0] * 1920 - 1456) < 1, saved
    # Free drags land anywhere, including near a screen corner.
    saved = drag([(800 + i * 20, 400 - i * 10, True, 700 + i * 20, 300 - i * 10, h) for i in range(10)] + [(980, 310, False, 880, 210, h)])
    assert saved and abs(saved[0] * 1920 - 880) < 1 and abs(saved[1] * 1080 - 210) < 1, saved
    # A window that moves under a still press is an animation, not a drag.
    assert drag([(1700, 400, True, 1400 + i * 30, 324, h) for i in range(6)]) is None
    # So is a window moving against the cursor.
    assert drag([(1700 - i * 5, 400, True, 1400 + i * 30, 324, h) for i in range(6)]) is None
    # A window resizing under the press is not a move.
    assert drag([(1700 + i * 5, 400, True, 1400 + i * 5, 324, h + i * 20) for i in range(6)]) is None
    # Attached windows sit beside their owner (scaled gap, clamped to screen), and flip left at the right edge.
    lua = LuaRuntime(unpack_returned_tuples=True)
    ui_scale = [1]
    lua.globals().scale = lambda: ui_scale[0]
    beside = lua.execute(beside_source() + '\nreturn besideOwner')
    place = lambda ox, oy, sh=1080: beside(lua.table(x=ox, y=oy, w=456, h=300), lua.table(w=456, h=300), 1920, sh)
    assert place(0, 100) == (460, 100)
    assert place(81, 120) == (541, 120)
    assert place(1400, 90) == (940, 90)
    assert place(1400, 950) == (940, 780)
    ui_scale[0] = 2
    assert place(0, 100) == (464, 100)
    assert place(1400, 90) == (936, 90)
    print('OK: real NativeDragTick saves free and edge-stopped drags; animation and resize stay unsaved; attached windows sit beside their owner')


if __name__ == '__main__':
    main()
