// Native Aion "Options -> Key Mapping" integration & expanded Trigger table (235 -> 384 slots).
// Zero duplicate keybind UI in /afui:
//   1. Relocates Game.dll's 235-entry Trigger table (0xEA9670, stride 0x120) to a near-allocated
//      384-entry table (+149 dedicated custom keybind slots, indices 235..383) by byte-guarded
//      patching of all 34 RIP-relative LEA sites and all 26 count/blob-size immediates (0xEB -> 0x180,
//      0x758 -> 0xC00 = 3,072 bytes, fitting comfortably inside the 0x1C00 UI settings packet while
//      loading old 235-trigger saves losslessly via 0x16eeaa's dynamic N = words / 2 decoder).
//   2. Preserves the 4 existing contextual Interact & NPC Dialogue rows (slots 105, 153, 174, 103)
//      with contextual key-sharing (CanShareKey 0x6fc803 / CanInsertKeyMap 0x16ed11, 0x16eee5).
//   3. Registers all 18 Companion Command rows (slots 235..252) in native Options -> Key Mapping
//      under Controls -> "Companion Commands" (unbound by default, normal exclusive conflict checks
//      so bound companion keys never accidentally fire action-bar skills, native server persistence).
namespace native_keymap {

namespace logic {

constexpr uint8_t KM_ALT = 1;
constexpr uint8_t KM_CTRL = 2;
constexpr uint8_t KM_SHIFT = 4;

constexpr int BOT_CMD_COUNT = 18;

struct KeySpec {
    uint16_t vk = 0;   // Low 12 bits of Game.dll key word (& 0xfff)
    uint8_t mods = 0;  // Bitmask: KM_ALT | KM_CTRL | KM_SHIFT
};

inline bool operator==(const KeySpec& a, const KeySpec& b) {
    return a.vk == b.vk && a.mods == b.mods;
}

struct Bindings {
    KeySpec interact[2]{};                // Slot 105: Interact / Dialogue Confirm (default: F)
    KeySpec dialog_up[2]{};               // Slot 153: Dialogue Option Up (default: Up, W)
    KeySpec dialog_down[2]{};             // Slot 174: Dialogue Option Down (default: Down, S)
    KeySpec dialog_back[2]{};             // Slot 103: Dialogue Back (default: Backspace)
    KeySpec bot_cmd[BOT_CMD_COUNT][2]{};  // Slots 235..252: All 18 Companion Commands (unbound default)
};

// Matches Game.dll 0x171200 (Alt=bit 13), 0x17129b (Ctrl=bit 14), 0x1712f4 (Shift=bit 15).
inline KeySpec decode_word(uint32_t raw) {
    KeySpec k{};
    k.vk = uint16_t(raw & 0xFFFu);
    if (!k.vk) return k;
    if (raw & (1u << 13)) k.mods |= KM_ALT;
    if (raw & (1u << 14)) k.mods |= KM_CTRL;
    if (raw & (1u << 15)) k.mods |= KM_SHIFT;
    return k;
}

inline uint32_t encode_word(uint16_t vk, uint8_t mods = 0) {
    if (!vk) return 0;
    uint32_t w = uint32_t(vk & 0xFFFu);
    if (mods & KM_ALT) w |= (1u << 13);
    if (mods & KM_CTRL) w |= (1u << 14);
    if (mods & KM_SHIFT) w |= (1u << 15);
    return w;
}

inline Bindings defaults() {
    Bindings b{};
    b.interact[0] = {'F', 0};
    b.dialog_up[0] = {VK_UP, 0};
    b.dialog_up[1] = {'W', 0};
    b.dialog_down[0] = {VK_DOWN, 0};
    b.dialog_down[1] = {'S', 0};
    b.dialog_back[0] = {VK_BACK, 0};
    return b;
}

inline bool any_bound(const Bindings& b) {
    return b.interact[0].vk || b.interact[1].vk
        || b.dialog_up[0].vk || b.dialog_up[1].vk
        || b.dialog_down[0].vk || b.dialog_down[1].vk
        || b.dialog_back[0].vk || b.dialog_back[1].vk;
}

inline KeySpec primary(const KeySpec (&pair)[2]) {
    if (pair[0].vk) return pair[0];
    if (pair[1].vk) return pair[1];
    return KeySpec{};
}

inline bool matches(const KeySpec (&pair)[2], uint16_t vk, uint8_t mods) {
    if (!vk) return false;
    return (pair[0].vk == vk && pair[0].mods == mods)
        || (pair[1].vk == vk && pair[1].mods == mods);
}

inline bool matches_vk(const KeySpec (&pair)[2], uint16_t vk) {
    return vk && (pair[0].vk == vk || pair[1].vk == vk);
}

inline int match_bot_cmd(const Bindings& b, uint16_t vk, uint8_t mods) {
    if (!vk) return -1;
    for (int i = 0; i < BOT_CMD_COUNT; ++i) {
        if (matches(b.bot_cmd[i], vk, mods)) return i;
    }
    return -1;
}

inline const char* vk_short_name(uint16_t vk, char (&tmp)[8]) {
    if ((vk >= 'A' && vk <= 'Z') || (vk >= '0' && vk <= '9')) {
        tmp[0] = char(vk); tmp[1] = 0; return tmp;
    }
    if (vk >= VK_F1 && vk <= VK_F12) {
        std::snprintf(tmp, sizeof tmp, "F%u", unsigned(vk - VK_F1 + 1));
        return tmp;
    }
    if (vk >= VK_NUMPAD0 && vk <= VK_NUMPAD9) {
        std::snprintf(tmp, sizeof tmp, "N%u", unsigned(vk - VK_NUMPAD0));
        return tmp;
    }
    switch (vk) {
        case VK_SPACE:      return "Space";
        case VK_TAB:        return "Tab";
        case VK_RETURN:     return "Enter";
        case VK_BACK:       return "Bksp";
        case VK_UP:         return "Up";
        case VK_DOWN:       return "Down";
        case VK_LEFT:       return "Left";
        case VK_RIGHT:      return "Right";
        case VK_INSERT:     return "Ins";
        case VK_DELETE:     return "Del";
        case VK_HOME:       return "Home";
        case VK_END:        return "End";
        case VK_PRIOR:      return "PgUp";
        case VK_NEXT:       return "PgDn";
        case VK_CAPITAL:    return "Caps";
        case VK_OEM_3:      return "`";
        case VK_OEM_MINUS:  return "-";
        case VK_OEM_PLUS:   return "=";
        case VK_OEM_4:      return "[";
        case VK_OEM_6:      return "]";
        case VK_OEM_5:      return "\\";
        case VK_OEM_1:      return ";";
        case VK_OEM_7:      return "'";
        case VK_OEM_COMMA:  return ",";
        case VK_OEM_PERIOD: return ".";
        case VK_OEM_2:      return "/";
        case VK_ADD:        return "N+";
        case VK_SUBTRACT:   return "N-";
        case VK_MULTIPLY:   return "N*";
        case VK_DIVIDE:     return "N/";
        case VK_XBUTTON1:   return "M4";
        case VK_XBUTTON2:   return "M5";
        case VK_MBUTTON:    return "M3";
        default:            return "";
    }
}

inline bool format_short_utf8(KeySpec k, char (&out)[16]) {
    out[0] = 0;
    if (!k.vk) return false;
    char tmp[8]{};
    const char* base = vk_short_name(k.vk, tmp);
    if (!base || !*base) return false;
    char prefix[8]{};
    size_t p = 0;
    if (k.mods & KM_CTRL)  { prefix[p++] = 'C'; prefix[p++] = '+'; }
    if (k.mods & KM_ALT)   { prefix[p++] = 'A'; prefix[p++] = '+'; }
    if (k.mods & KM_SHIFT) { prefix[p++] = 'S'; prefix[p++] = '+'; }
    prefix[p] = 0;
    std::snprintf(out, sizeof out, "%s%s", prefix, base);
    return out[0] != 0;
}

inline bool format_short_wide(KeySpec k, wchar_t (&out)[16]) {
    char utf8[16]{};
    if (!format_short_utf8(k, utf8)) { out[0] = 0; return false; }
    size_t i = 0;
    for (; i < 15 && utf8[i]; ++i) out[i] = wchar_t(static_cast<unsigned char>(utf8[i]));
    out[i] = 0;
    return i > 0;
}

// Pure conflict-sharing predicate shared by live CanShareKey / CanInsertKeyMap hooks and tests.
// Contextual interact/dialogue slots may freely share keys with normal world/movement keys,
// while conflicts among contextual slots remain forbidden. Companion command slots are normal
// exclusive world actions (a_contextual == false), so native Aion conflict rules keep them
// exclusive against action-bar skills, movement, and each other.
inline bool can_share_slots(bool a_contextual, bool b_contextual) {
    return a_contextual != b_contextual;
}

struct BotCommandDef {
    int slot;
    uint32_t str_id;
    const wchar_t* trigger_name;
    const char* bar_key;      // Matches PlayerBotBar widget suffix / command ID
    const wchar_t* chat_cmd;  // Passed to Game.dll + 0x33d790, or nullptr for slash_cmd
    const char* slash_cmd;    // Passed to CHAT_COMMAND (0x628270) when chat_cmd == nullptr
};

constexpr int BOT_SLOT_BASE = 235; // First brand-new slot in expanded 384-entry Trigger table

constexpr BotCommandDef BOT_COMMANDS[BOT_CMD_COUNT] = {
    {BOT_SLOT_BASE +  0, 990100421u, L"TriggerAetherfallBot_Attack",     "Attack",  L".bot attack all",        nullptr},
    {BOT_SLOT_BASE +  1, 990100422u, L"TriggerAetherfallBot_Follow",     "Follow",  L".bot follow all",        nullptr},
    {BOT_SLOT_BASE +  2, 990100423u, L"TriggerAetherfallBot_Stay",       "Stay",    L".bot stay all",          nullptr},
    {BOT_SLOT_BASE +  3, 990100424u, L"TriggerAetherfallBot_Summon",     "Summon",  L".bot summon all",        nullptr},
    {BOT_SLOT_BASE +  4, 990100425u, L"TriggerAetherfallBot_Guard",      "Guard",   L".bot guard all",         nullptr},
    {BOT_SLOT_BASE +  5, 990100426u, L"TriggerAetherfallBot_Passive",    "Passive", L".bot passive all",       nullptr},
    {BOT_SLOT_BASE +  6, 990100427u, L"TriggerAetherfallBot_Pull",       "Pull",    L".bot pull",              nullptr},
    {BOT_SLOT_BASE +  7, 990100428u, L"TriggerAetherfallBot_MarkKill",   "Kill",    L".bot mark kill",         nullptr},
    {BOT_SLOT_BASE +  8, 990100429u, L"TriggerAetherfallBot_MarkCC",     "CC",      L".bot mark cc",           nullptr},
    {BOT_SLOT_BASE +  9, 990100430u, L"TriggerAetherfallBot_MarkClear",  "Clear",   L".bot mark clear",        nullptr},
    {BOT_SLOT_BASE + 10, 990100431u, L"TriggerAetherfallBot_FormCircle", "Circle",  L".bot formation circle",  nullptr},
    {BOT_SLOT_BASE + 11, 990100432u, L"TriggerAetherfallBot_FormBox",    "Box",     L".bot formation box",     nullptr},
    {BOT_SLOT_BASE + 12, 990100433u, L"TriggerAetherfallBot_FormLine",   "Line",    L".bot formation line",    nullptr},
    {BOT_SLOT_BASE + 13, 990100434u, L"TriggerAetherfallBot_FormSpread", "Spread",  L".bot formation spread",  nullptr},
    {BOT_SLOT_BASE + 14, 990100435u, L"TriggerAetherfallBot_DistClose",  "Close",   L".bot distance 2",        nullptr},
    {BOT_SLOT_BASE + 15, 990100436u, L"TriggerAetherfallBot_DistNormal", "Normal",  L".bot distance 4",        nullptr},
    {BOT_SLOT_BASE + 16, 990100437u, L"TriggerAetherfallBot_DistFar",    "Far",     L".bot distance 8",        nullptr},
    {BOT_SLOT_BASE + 17, 990100438u, L"TriggerAetherfallBot_Companions", "Manage",  nullptr,                   "/companions"},
};

inline std::string format_bot_binds(const Bindings& b) {
    std::string out;
    char key[16]{};
    for (int i = 0; i < BOT_CMD_COUNT; ++i) {
        if (format_short_utf8(primary(b.bot_cmd[i]), key)) {
            if (!out.empty()) out += '|';
            out += BOT_COMMANDS[i].bar_key;
            out += '=';
            out += key;
        }
    }
    return out;
}

constexpr size_t TRIGGER_STRIDE = 0x120;
constexpr int STOCK_TRIGGER_COUNT = 0xeb;     // 235 stock triggers
constexpr int EXPANDED_TRIGGER_COUNT = 0x180; // 384 triggers (+149 dedicated custom keybind slots)
// Relocated g_KeyMapTriggers layout inside a single 128 KB VirtualAlloc block:
//   [alloc_base .. +0x1000)         : 4 KB committed zeroed guard prefix (covers negative sentinel indices -1..-14;
//                                     FUN_1016e910 reads table[-1].category at 0x16ed39 & 0x16ed5f before checking
//                                     trigger == -1, and 0x314170/0x314d10/0x42e540/0x42e730 can read table[-1].fn).
//   [alloc_base + 0x1000 .. +0x1C000): 384 * 0x120 = 0x1B000 bytes (108 KB) live trigger table.
//   [alloc_base + 0x1C000 .. +0x20000): 16 KB committed zeroed guard suffix (covers 0x16fb10 '>' off-by-one at idx==384).
constexpr size_t TABLE_ALLOC_BYTES  = 0x20000;
constexpr size_t TABLE_PREFIX_BYTES = 0x1000;
constexpr size_t TABLE_BODY_BYTES   = size_t(EXPANDED_TRIGGER_COUNT) * TRIGGER_STRIDE;
static_assert(TABLE_PREFIX_BYTES >= TRIGGER_STRIDE && (TABLE_PREFIX_BYTES % 0x1000) == 0,
              "TABLE_PREFIX_BYTES must be page-aligned and cover at least trigger index -1");
static_assert(TABLE_PREFIX_BYTES + TABLE_BODY_BYTES + 0x1000 <= TABLE_ALLOC_BYTES,
              "TABLE_ALLOC_BYTES must fit guard prefix + 384 triggers + trailing guard page");

inline unsigned char* table_from_alloc(unsigned char* alloc_base) {
    return alloc_base ? alloc_base + TABLE_PREFIX_BYTES : nullptr;
}

inline unsigned char* alloc_from_table(unsigned char* table_base) {
    return table_base ? table_base - TABLE_PREFIX_BYTES : nullptr;
}

} // namespace logic

#ifndef NATIVE_KEYMAP_LOGIC_ONLY

extern "C" __declspec(dllexport) volatile uintptr_t AetherfallKeymapDiagnostics[4] = {0, 235, 0, 0};
// [0] 0 untried, 1 installed (expanded=384), 2 installed (stock=235 fallback), 3 failed
// [1] active trigger table capacity (384 when expanded, 235 fallback)
// [2] bot commands dispatched
// [3] table expansion error stage (0 ok, 1 lea mismatch, 2 imm mismatch, 3 alloc/range fail)

constexpr size_t TRIGGERS_RVA = 0xea9670;
constexpr size_t TRIGGER_STRIDE = logic::TRIGGER_STRIDE;
constexpr int STOCK_TRIGGER_COUNT = logic::STOCK_TRIGGER_COUNT;
constexpr int EXPANDED_TRIGGER_COUNT = logic::EXPANDED_TRIGGER_COUNT;
constexpr uint32_t EXPANDED_BLOB_BYTES = uint32_t(EXPANDED_TRIGGER_COUNT * 2 * 4); // 3,072 bytes (0xC00)
constexpr size_t MAP_BY_KEY_RVA = 0x1313260;
constexpr size_t MAP_BY_TRIG_RVA = 0x13195b8;
constexpr size_t CAN_SHARE_CALL_SITE = 0x6fc803;
constexpr size_t CAN_SHARE_TARGET = 0x16f7b0;
constexpr size_t CAN_INSERT_XML_SITE = 0x16ed11;
constexpr size_t CAN_INSERT_BLOB_SITE = 0x16eee5;
constexpr size_t CAN_INSERT_TARGET = 0x16f530;
constexpr size_t BIND_TRIGGER_KEY_RVA = 0x1708f0;
constexpr size_t REBUILD_KEYMAP_RVA = 0x170540;

constexpr int SLOT_INTERACT = 105;    // TriggerToggleDialog_prophet (unused cat==17, fn==0)
constexpr int SLOT_DIALOG_UP = 153;   // TriggerTacticsSign_0 (unused cat==17, fn==0)
constexpr int SLOT_DIALOG_DOWN = 174; // TriggerTacticsSignSelect_0 (unused cat==17, fn==0)
constexpr int SLOT_DIALOG_BACK = 103; // TriggerToggleDialog_inventory_large (unused cat==17)

constexpr uint32_t STR_INTERACT = 990100411u;
constexpr uint32_t STR_DIALOG_UP = 990100412u;
constexpr uint32_t STR_DIALOG_DOWN = 990100413u;
constexpr uint32_t STR_DIALOG_BACK = 990100414u;
constexpr uint32_t CUSTOM_CATEGORY_CONTROLS = 1u;
constexpr uint32_t CUSTOM_CATEGORY_UNUSED = 17u;
constexpr uint32_t CUSTOM_KIND_PASSTHROUGH = 7u;

unsigned char* active_table = nullptr;
int active_trigger_count = STOCK_TRIGGER_COUNT;
bool table_expanded = false;
bool hooks_installed = false;
bool bind_api_ready = false;
bool had_any_bound_ingame = false;

inline bool is_contextual_slot(int idx) {
    return idx == SLOT_INTERACT || idx == SLOT_DIALOG_UP
        || idx == SLOT_DIALOG_DOWN || idx == SLOT_DIALOG_BACK;
}

inline unsigned char* trigger_ptr(int idx) {
    unsigned char* base = active_table ? active_table : (game() ? game() + TRIGGERS_RVA : nullptr);
    if (!base || idx < 0 || idx >= active_trigger_count) return nullptr;
    return base + size_t(idx) * TRIGGER_STRIDE;
}

inline int trigger_index(Ptr trig) {
    unsigned char* base_ptr = active_table ? active_table : (game() ? game() + TRIGGERS_RVA : nullptr);
    if (!base_ptr || !trig) return -1;
    const uintptr_t base = reinterpret_cast<uintptr_t>(base_ptr);
    const uintptr_t addr = reinterpret_cast<uintptr_t>(trig);
    if (addr < base) return -1;
    const uintptr_t diff = addr - base;
    if ((diff % TRIGGER_STRIDE) != 0) return -1;
    const int idx = int(diff / TRIGGER_STRIDE);
    return (idx >= 0 && idx < active_trigger_count) ? idx : -1;
}

bool check_raw_bytes(size_t rva, const unsigned char* expected, size_t n) {
    auto* g = game();
    return g && readable(g + rva, n) && std::memcmp(g + rva, expected, n) == 0;
}

// Allocate 128 KB (TABLE_ALLOC_BYTES) within +-1.2 GB of Game.dll so all 34 RIP-relative 32-bit LEAs reach it.
// Returns the raw VirtualAlloc base; active_table starts at alloc_base + TABLE_PREFIX_BYTES (0x1000) so
// negative sentinel lookups like table[-1].category (Game.dll+0x16ed39 / 0x16ed5f) read committed zeroed memory.
unsigned char* alloc_near_table(unsigned char* g) {
    const uintptr_t center = reinterpret_cast<uintptr_t>(g);
    const uintptr_t lower = center > 0x50000000 ? center - 0x50000000 : 0x10000;
    const uintptr_t upper = center + 0x50000000;
    MEMORY_BASIC_INFORMATION region{};
    for (uintptr_t cursor = lower; cursor < upper;) {
        if (!VirtualQuery(reinterpret_cast<void*>(cursor), &region, sizeof region)) break;
        const uintptr_t begin = (reinterpret_cast<uintptr_t>(region.BaseAddress) + 0xffff) & ~uintptr_t(0xffff);
        const uintptr_t end = reinterpret_cast<uintptr_t>(region.BaseAddress) + region.RegionSize;
        if (region.State == MEM_FREE && begin < end && end - begin >= logic::TABLE_ALLOC_BYTES) {
            auto* p = static_cast<unsigned char*>(
                VirtualAlloc(reinterpret_cast<void*>(begin), logic::TABLE_ALLOC_BYTES, MEM_RESERVE | MEM_COMMIT, PAGE_READWRITE));
            if (p) return p;
        }
        if (end <= cursor) break;
        cursor = end;
    }
    return nullptr;
}

struct LeaSite {
    size_t rva;
    size_t delta;
    bool is_end;
    unsigned char expected[7];
};

enum ImmKind : uint8_t { IMM_COUNT = 0, IMM_BLOB_BYTES = 1 };
struct ImmSite {
    size_t rva;
    uint8_t imm_off;
    uint8_t size;
    ImmKind kind;
    unsigned char expected[11];
};

// All 34 RIP-relative LEA references to 0xEA9670 (+0, +0x88, +0x90, +0x11c, and end 0xEB9ED0) in Game.dll.
constexpr LeaSite LEA_SITES[] = {
    {0x16e017, 0x0,     false, {0x4c, 0x8d, 0x35, 0x52, 0xb6, 0xd3, 0x00}},
    {0x16eaba, 0x11c,   false, {0x48, 0x8d, 0x05, 0xcb, 0xac, 0xd3, 0x00}},
    {0x16ebea, 0x0,     false, {0x48, 0x8d, 0x05, 0x7f, 0xaa, 0xd3, 0x00}},
    {0x16ed2a, 0x0,     false, {0x48, 0x8d, 0x35, 0x3f, 0xa9, 0xd3, 0x00}},
    {0x16ed4c, 0x0,     false, {0x48, 0x8d, 0x35, 0x1d, 0xa9, 0xd3, 0x00}},
    {0x16ee91, 0x0,     false, {0x4c, 0x8d, 0x35, 0xd8, 0xa7, 0xd3, 0x00}},
    {0x16f774, 0x0,     false, {0x48, 0x8d, 0x0d, 0xf5, 0x9e, 0xd3, 0x00}},
    {0x16fd92, 0x0,     false, {0x48, 0x8d, 0x1d, 0xd7, 0x98, 0xd3, 0x00}},
    {0x16ff04, 0x0,     false, {0x48, 0x8d, 0x0d, 0x65, 0x97, 0xd3, 0x00}},
    {0x170084, 0x0,     false, {0x4c, 0x8d, 0x35, 0xe5, 0x95, 0xd3, 0x00}},
    {0x17041d, 0x0,     false, {0x48, 0x8d, 0x3d, 0x4c, 0x92, 0xd3, 0x00}},
    {0x1705fb, 0x11c,   false, {0x48, 0x8d, 0x2d, 0x8a, 0x91, 0xd3, 0x00}},
    {0x17060e, 0x0,     false, {0x4c, 0x8d, 0x35, 0x5b, 0x90, 0xd3, 0x00}},
    {0x170bbf, 0x0,     false, {0x48, 0x8d, 0x05, 0xaa, 0x8a, 0xd3, 0x00}},
    {0x170c66, 0x0,     false, {0x48, 0x8d, 0x2d, 0x03, 0x8a, 0xd3, 0x00}},
    {0x1713b3, 0x0,     false, {0x4c, 0x8d, 0x3d, 0xb6, 0x82, 0xd3, 0x00}},
    {0x171686, 0x0,     false, {0x4c, 0x8d, 0x2d, 0xe3, 0x7f, 0xd3, 0x00}},
    {0x171d3b, 0x88,    false, {0x4c, 0x8d, 0x15, 0xb6, 0x79, 0xd3, 0x00}},
    {0x171f1b, 0x0,     false, {0x4c, 0x8d, 0x3d, 0x4e, 0x77, 0xd3, 0x00}},
    {0x1723e7, 0x88,    false, {0x48, 0x8d, 0x35, 0x0a, 0x73, 0xd3, 0x00}},
    {0x172511, 0x88,    false, {0x48, 0x8d, 0x3d, 0xe0, 0x71, 0xd3, 0x00}},
    {0x1725c4, 0x90,    false, {0x4c, 0x8d, 0x3d, 0x35, 0x71, 0xd3, 0x00}},
    {0x17271a, 0x88,    false, {0x48, 0x8d, 0x35, 0xd7, 0x6f, 0xd3, 0x00}},
    {0x17283a, 0x88,    false, {0x48, 0x8d, 0x35, 0xb7, 0x6e, 0xd3, 0x00}},
    {0x314264, 0x0,     false, {0x48, 0x8d, 0x05, 0x05, 0x54, 0xb9, 0x00}},
    {0x315155, 0x0,     false, {0x48, 0x8d, 0x05, 0x14, 0x45, 0xb9, 0x00}},
    {0x42e5c4, 0x0,     false, {0x48, 0x8d, 0x05, 0xa5, 0xb0, 0xa7, 0x00}},
    {0x42e837, 0x0,     false, {0x48, 0x8d, 0x05, 0x32, 0xae, 0xa7, 0x00}},
    {0x708547, 0x0,     false, {0x4c, 0x8d, 0x25, 0x22, 0x11, 0x7a, 0x00}},
    {0x70886f, 0x10860, true,  {0x48, 0x8d, 0x05, 0x5a, 0x16, 0x7b, 0x00}},
    {0x708967, 0x0,     false, {0x48, 0x8d, 0x35, 0x02, 0x0d, 0x7a, 0x00}},
    {0x708971, 0x10860, true,  {0x4c, 0x8d, 0x35, 0x58, 0x15, 0x7b, 0x00}},
    {0x708e34, 0x0,     false, {0x48, 0x8d, 0x0d, 0x35, 0x08, 0x7a, 0x00}},
    {0x7099ab, 0x0,     false, {0x48, 0x8d, 0x0d, 0xbe, 0xfc, 0x79, 0x00}},
};

// All 26 trigger-count (0xeb -> 0x180) and blob-byte-size (0x758 -> 0xc00) immediate sites.
constexpr ImmSite IMM_SITES[] = {
    {0x16e050, 2,  6, IMM_COUNT,      {0x81, 0xfb, 0xeb, 0x00, 0x00, 0x00}},
    {0x16eace, 3,  7, IMM_COUNT,      {0x41, 0x81, 0xfb, 0xeb, 0x00, 0x00, 0x00}},
    {0x16ec05, 2,  6, IMM_COUNT,      {0x81, 0xfb, 0xeb, 0x00, 0x00, 0x00}},
    {0x16eebf, 2,  6, IMM_COUNT,      {0x81, 0xf9, 0xeb, 0x00, 0x00, 0x00}},
    {0x16f157, 7, 11, IMM_BLOB_BYTES, {0x48, 0x81, 0x05, 0x8e, 0xc6, 0x19, 0x01, 0x58, 0x07, 0x00, 0x00}},
    {0x16f169, 1,  5, IMM_BLOB_BYTES, {0xb9, 0x58, 0x07, 0x00, 0x00}},
    {0x16f18a, 2,  6, IMM_BLOB_BYTES, {0x41, 0xb8, 0x58, 0x07, 0x00, 0x00}},
    {0x16f1c8, 1,  5, IMM_COUNT,      {0x3d, 0xeb, 0x00, 0x00, 0x00}},
    {0x16f1dc, 3,  7, IMM_COUNT,      {0x48, 0x69, 0xd2, 0xeb, 0x00, 0x00, 0x00}},
    {0x16f3f9, 7, 11, IMM_BLOB_BYTES, {0xc7, 0x84, 0x24, 0xf0, 0x01, 0x00, 0x00, 0x58, 0x07, 0x00, 0x00}},
    {0x16fb3f, 1,  5, IMM_COUNT,      {0x3d, 0xeb, 0x00, 0x00, 0x00}},
    {0x1700c3, 2,  6, IMM_COUNT,      {0x81, 0xff, 0xeb, 0x00, 0x00, 0x00}},
    {0x170621, 2,  6, IMM_COUNT,      {0x41, 0xbf, 0xeb, 0x00, 0x00, 0x00}},
    {0x170c84, 1,  5, IMM_COUNT,      {0x3d, 0xeb, 0x00, 0x00, 0x00}},
    {0x1713d8, 1,  5, IMM_COUNT,      {0x3d, 0xeb, 0x00, 0x00, 0x00}},
    {0x171438, 1,  5, IMM_COUNT,      {0x3d, 0xeb, 0x00, 0x00, 0x00}},
    {0x1714f8, 1,  5, IMM_COUNT,      {0x3d, 0xeb, 0x00, 0x00, 0x00}},
    {0x17170d, 1,  5, IMM_COUNT,      {0x3d, 0xeb, 0x00, 0x00, 0x00}},
    {0x17181b, 1,  5, IMM_COUNT,      {0x3d, 0xeb, 0x00, 0x00, 0x00}},
    {0x1720aa, 2,  6, IMM_COUNT,      {0x81, 0xfa, 0xeb, 0x00, 0x00, 0x00}},
    {0x1720de, 2,  6, IMM_COUNT,      {0x81, 0xfa, 0xeb, 0x00, 0x00, 0x00}},
    {0x172112, 2,  6, IMM_COUNT,      {0x81, 0xfa, 0xeb, 0x00, 0x00, 0x00}},
    {0x17216a, 2,  6, IMM_COUNT,      {0x81, 0xfa, 0xeb, 0x00, 0x00, 0x00}},
    {0x17219e, 2,  6, IMM_COUNT,      {0x81, 0xfa, 0xeb, 0x00, 0x00, 0x00}},
    {0x1721d1, 2,  6, IMM_COUNT,      {0x81, 0xfa, 0xeb, 0x00, 0x00, 0x00}},
    {0x7099b2, 3,  7, IMM_COUNT,      {0x48, 0x81, 0xfd, 0xeb, 0x00, 0x00, 0x00}},
};

bool expand_trigger_table(unsigned char* g) {
    // 1. Validate every single LEA & IMM site BEFORE writing anything.
    for (const auto& s : LEA_SITES) {
        if (!check_raw_bytes(s.rva, s.expected, sizeof s.expected)) {
            AetherfallKeymapDiagnostics[3] = 1;
            return false;
        }
    }
    for (const auto& s : IMM_SITES) {
        if (!check_raw_bytes(s.rva, s.expected, s.size)) {
            AetherfallKeymapDiagnostics[3] = 2;
            return false;
        }
    }
    unsigned char* alloc_base = alloc_near_table(g);
    if (!alloc_base) {
        AetherfallKeymapDiagnostics[3] = 3;
        return false;
    }
    unsigned char* block = logic::table_from_alloc(alloc_base);
    // Check every LEA displacement fits in signed 32-bit BEFORE touching Game.dll.
    for (const auto& s : LEA_SITES) {
        const size_t offset = s.is_end ? size_t(EXPANDED_TRIGGER_COUNT) * TRIGGER_STRIDE : s.delta;
        const intptr_t disp = reinterpret_cast<intptr_t>(block + offset)
                            - reinterpret_cast<intptr_t>(g + s.rva + 7);
        if (disp < INT32_MIN || disp > INT32_MAX) {
            VirtualFree(alloc_base, 0, MEM_RELEASE);
            AetherfallKeymapDiagnostics[3] = 3;
            return false;
        }
    }

    // 2. Zero the entire allocation (including 4 KB leading guard prefix & 16 KB trailing guard suffix),
    //    then copy all 235 stock trigger entries and initialize new slots 235..383.
    std::memset(alloc_base, 0, logic::TABLE_ALLOC_BYTES);
    std::memcpy(block, g + TRIGGERS_RVA, size_t(STOCK_TRIGGER_COUNT) * TRIGGER_STRIDE);
    for (int i = STOCK_TRIGGER_COUNT; i < EXPANDED_TRIGGER_COUNT; ++i) {
        unsigned char* p = block + size_t(i) * TRIGGER_STRIDE;
        *reinterpret_cast<uint32_t*>(p + 0x84) = CUSTOM_CATEGORY_UNUSED;
        *reinterpret_cast<uint32_t*>(p + 0x88) = CUSTOM_KIND_PASSTHROUGH;
        *reinterpret_cast<int*>(p + 0x11c) = i;
    }

    // Populate our 18 Companion Command triggers in slots 235..252 (Controls, exclusive).
    for (const auto& cmd : logic::BOT_COMMANDS) {
        unsigned char* p = block + size_t(cmd.slot) * TRIGGER_STRIDE;
        const size_t n = std::wcslen(cmd.trigger_name);
        if (n < 63) std::wmemcpy(reinterpret_cast<wchar_t*>(p), cmd.trigger_name, n + 1);
        *reinterpret_cast<uint32_t*>(p + 0x80) = cmd.str_id;
        *reinterpret_cast<uint32_t*>(p + 0x84) = CUSTOM_CATEGORY_CONTROLS;
        *reinterpret_cast<uint32_t*>(p + 0x88) = CUSTOM_KIND_PASSTHROUGH;
        *reinterpret_cast<uint32_t*>(p + 0x8c) = 0u;
        *reinterpret_cast<Ptr*>(p + 0x90) = nullptr;
        *reinterpret_cast<int*>(p + 0x11c) = cmd.slot;
    }

    // 3. Patch all 34 LEA displacements and all 26 count/blob-size immediates.
    for (const auto& s : LEA_SITES) {
        unsigned char* site = g + s.rva;
        const size_t offset = s.is_end ? size_t(EXPANDED_TRIGGER_COUNT) * TRIGGER_STRIDE : s.delta;
        const int32_t disp = int32_t(reinterpret_cast<intptr_t>(block + offset)
                                     - reinterpret_cast<intptr_t>(site + 7));
        DWORD old = 0, unused = 0;
        if (VirtualProtect(site + 3, 4, PAGE_EXECUTE_READWRITE, &old)) {
            std::memcpy(site + 3, &disp, 4);
            VirtualProtect(site + 3, 4, old, &unused);
            FlushInstructionCache(GetCurrentProcess(), site, 7);
        }
    }
    for (const auto& s : IMM_SITES) {
        unsigned char* target = g + s.rva + s.imm_off;
        const uint32_t val = (s.kind == IMM_BLOB_BYTES) ? EXPANDED_BLOB_BYTES : uint32_t(EXPANDED_TRIGGER_COUNT);
        DWORD old = 0, unused = 0;
        if (VirtualProtect(target, 4, PAGE_EXECUTE_READWRITE, &old)) {
            std::memcpy(target, &val, 4);
            VirtualProtect(target, 4, old, &unused);
            FlushInstructionCache(GetCurrentProcess(), g + s.rva, s.size);
        }
    }

    active_table = block;
    active_trigger_count = EXPANDED_TRIGGER_COUNT;
    table_expanded = true;
    AetherfallKeymapDiagnostics[1] = uintptr_t(EXPANDED_TRIGGER_COUNT);
    return true;
}

// Lookup a key node in Game.dll's std::map<uint32_t, KeyMapNode*> (MAP_BY_KEY / MAP_BY_TRIG).
Ptr find_map_value(size_t map_rva, int key) {
    auto* g = game();
    if (!g || !readable(g + map_rva, sizeof(Ptr))) return nullptr;
    Ptr head = global<Ptr>(map_rva);
    if (!readable(head, 0x30)) return nullptr;
    Ptr cur = field<Ptr>(head, 8);
    Ptr best = head;
    for (int guard = 0; cur && guard < 64 && readable(cur, 0x30); ++guard) {
        if (field<uint8_t>(cur, 0x29) != 0) break;
        const int node_key = field<int>(cur, 0x18);
        if (node_key < key) {
            cur = field<Ptr>(cur, 0x10);
        } else {
            best = cur;
            cur = field<Ptr>(cur, 0);
        }
    }
    if (best == head || !readable(best, 0x30) || field<int>(best, 0x18) != key) return nullptr;
    return field<Ptr>(best, 0x20);
}

bool has_any_game_binding() {
    auto* g = game();
    if (!g || !readable(g + MAP_BY_TRIG_RVA, sizeof(Ptr))) return false;
    Ptr head = global<Ptr>(MAP_BY_TRIG_RVA);
    if (!readable(head, 0x30)) return false;
    Ptr root = field<Ptr>(head, 8);
    return root && readable(root, 0x30) && field<uint8_t>(root, 0x29) == 0;
}

void read_slot_keys(int trig_idx, logic::KeySpec (&out)[2]) {
    out[0] = logic::KeySpec{};
    out[1] = logic::KeySpec{};
    if (trig_idx < 0 || trig_idx >= active_trigger_count) return;
    Ptr list_head = find_map_value(MAP_BY_TRIG_RVA, trig_idx);
    if (!readable(list_head, 0x30)) return;
    Ptr node = field<Ptr>(list_head, 0x28);
    for (int guard = 0; node && node != list_head && guard < 8 && readable(node, 0x30); ++guard) {
        const int slot = field<int>(node, 0x0c);
        const uint32_t raw = field<uint32_t>(node, 0x00);
        if (slot >= 0 && slot < 2 && raw != 0) {
            out[slot] = logic::decode_word(raw);
        }
        node = field<Ptr>(node, 0x28);
    }
}

logic::Bindings read_live() {
    if (!hooks_installed) return logic::defaults();
    logic::Bindings b{};
    read_slot_keys(SLOT_INTERACT, b.interact);
    read_slot_keys(SLOT_DIALOG_UP, b.dialog_up);
    read_slot_keys(SLOT_DIALOG_DOWN, b.dialog_down);
    read_slot_keys(SLOT_DIALOG_BACK, b.dialog_back);
    if (table_expanded) {
        for (int i = 0; i < logic::BOT_CMD_COUNT; ++i) {
            read_slot_keys(logic::BOT_COMMANDS[i].slot, b.bot_cmd[i]);
        }
    }
    return b;
}

int can_share_key_hook(Ptr a, Ptr b) {
    const bool ca = is_contextual_slot(trigger_index(a));
    const bool cb = is_contextual_slot(trigger_index(b));
    if (ca || cb) return logic::can_share_slots(ca, cb) ? 1 : 0;
    return native<int(*)(Ptr, Ptr)>(CAN_SHARE_TARGET)(a, b);
}

int can_insert_keymap_hook(int trig_idx, uint32_t key, int min_idx) {
    if (trig_idx < min_idx) return 0;
    const bool is_ctx = is_contextual_slot(trig_idx);
    Ptr list_head = find_map_value(MAP_BY_KEY_RVA, int(key));
    if (is_ctx) {
        if (!readable(list_head, 0x30)) return 1;
        Ptr node = field<Ptr>(list_head, 0x18);
        for (int guard = 0; node && node != list_head && guard < 16 && readable(node, 0x30); ++guard) {
            const int other = field<int>(node, 0x08);
            if (other != trig_idx && is_contextual_slot(other)) return 0;
            node = field<Ptr>(node, 0x18);
        }
        return 1;
    }
    // Non-contextual trigger (stock Aion + Companion Commands): never let contextual dialogue
    // slots block a normal exclusive Aion/Companion binding.
    if (readable(list_head, 0x30)) {
        bool has_non_ctx = false;
        Ptr node = field<Ptr>(list_head, 0x18);
        for (int guard = 0; node && node != list_head && guard < 16 && readable(node, 0x30); ++guard) {
            if (!is_contextual_slot(field<int>(node, 0x08))) { has_non_ctx = true; break; }
            node = field<Ptr>(node, 0x18);
        }
        if (!has_non_ctx) return 1;
    }
    return native<int(*)(int, uint32_t, int)>(CAN_INSERT_TARGET)(trig_idx, key, min_idx);
}

bool patch_call_site(size_t site_rva, size_t expected_target_rva, const void* hook_fn) {
    auto* g = game();
    if (!g) return false;
    auto* site = g + site_rva;
    if (!camera_turn_fix::check_call(site, site_rva, expected_target_rva)) return false;
    unsigned char* slot = camera_turn_fix::alloc_near();
    if (!slot) return false;
    camera_turn_fix::emit_relay(slot, hook_fn);
    DWORD prior = 0, old = 0, unused = 0;
    if (!VirtualProtect(slot, 0x10000, PAGE_EXECUTE_READ, &prior)) {
        VirtualFree(slot, 0, MEM_RELEASE);
        return false;
    }
    FlushInstructionCache(GetCurrentProcess(), slot, 0x20);
    if (!VirtualProtect(site, 5, PAGE_EXECUTE_READWRITE, &old)) {
        VirtualFree(slot, 0, MEM_RELEASE);
        return false;
    }
    const int32_t disp = int32_t(reinterpret_cast<intptr_t>(slot) - reinterpret_cast<intptr_t>(site) - 5);
    site[0] = 0xe8;
    std::memcpy(site + 1, &disp, 4);
    VirtualProtect(site, 5, old, &unused);
    FlushInstructionCache(GetCurrentProcess(), site, 5);
    return true;
}

bool install() {
    auto* g = game();
    if (!g) return false;
    struct SlotDef { int idx; const wchar_t* expected_name; uint32_t str_id; };
    static constexpr SlotDef SLOTS[4] = {
        {SLOT_INTERACT,    L"TriggerToggleDialog_prophet",         STR_INTERACT},
        {SLOT_DIALOG_UP,   L"TriggerTacticsSign_0",                STR_DIALOG_UP},
        {SLOT_DIALOG_DOWN, L"TriggerTacticsSignSelect_0",          STR_DIALOG_DOWN},
        {SLOT_DIALOG_BACK, L"TriggerToggleDialog_inventory_large", STR_DIALOG_BACK},
    };
    for (const auto& s : SLOTS) {
        unsigned char* p = g + TRIGGERS_RVA + size_t(s.idx) * TRIGGER_STRIDE;
        if (!readable(p, TRIGGER_STRIDE)) return false;
        if (std::wcscmp(reinterpret_cast<const wchar_t*>(p), s.expected_name) != 0) return false;
    }
    static const unsigned char p_bind[] = {0x48, 0x83, 0xec, 0x48, 0x48, 0x85, 0xc9};
    bind_api_ready = check_raw_bytes(BIND_TRIGGER_KEY_RVA, p_bind, sizeof p_bind);

    if (!camera_turn_fix::check_call(g + CAN_SHARE_CALL_SITE, CAN_SHARE_CALL_SITE, CAN_SHARE_TARGET)
        || !camera_turn_fix::check_call(g + CAN_INSERT_XML_SITE, CAN_INSERT_XML_SITE, CAN_INSERT_TARGET)
        || !camera_turn_fix::check_call(g + CAN_INSERT_BLOB_SITE, CAN_INSERT_BLOB_SITE, CAN_INSERT_TARGET)) {
        AetherfallKeymapDiagnostics[0] = 3;
        return false;
    }

    // Relocate & expand Trigger table 235 -> 384 (+149 dedicated custom slots) BEFORE activating slots.
    const bool expanded = expand_trigger_table(g);
    if (!expanded) {
        active_table = g + TRIGGERS_RVA;
        active_trigger_count = STOCK_TRIGGER_COUNT;
    }

    // Activate the 4 contextual Interact/Dialogue Trigger records inside Controls (cat=1, kind=7).
    for (const auto& s : SLOTS) {
        unsigned char* p = trigger_ptr(s.idx);
        DWORD old = 0, unused = 0;
        if (!VirtualProtect(p, TRIGGER_STRIDE, PAGE_READWRITE, &old)) return false;
        *reinterpret_cast<uint32_t*>(p + 0x80) = s.str_id;
        *reinterpret_cast<uint32_t*>(p + 0x84) = CUSTOM_CATEGORY_CONTROLS;
        *reinterpret_cast<uint32_t*>(p + 0x88) = CUSTOM_KIND_PASSTHROUGH;
        *reinterpret_cast<Ptr*>(p + 0x90) = nullptr;
        VirtualProtect(p, TRIGGER_STRIDE, old, &unused);
    }

    if (!patch_call_site(CAN_SHARE_CALL_SITE, CAN_SHARE_TARGET, reinterpret_cast<const void*>(&can_share_key_hook))) {
        AetherfallKeymapDiagnostics[0] = 3;
        return false;
    }
    if (!patch_call_site(CAN_INSERT_XML_SITE, CAN_INSERT_TARGET, reinterpret_cast<const void*>(&can_insert_keymap_hook))) {
        AetherfallKeymapDiagnostics[0] = 3;
        return false;
    }
    if (!patch_call_site(CAN_INSERT_BLOB_SITE, CAN_INSERT_TARGET, reinterpret_cast<const void*>(&can_insert_keymap_hook))) {
        AetherfallKeymapDiagnostics[0] = 3;
        return false;
    }

    hooks_installed = true;
    AetherfallKeymapDiagnostics[0] = expanded ? 1 : 2;
    return true;
}

void seed_defaults_now() {
    if (!hooks_installed || !bind_api_ready) return;
    auto fn_bind = native<int(*)(Ptr, uint32_t, int)>(BIND_TRIGGER_KEY_RVA);
    auto fn_rebuild = native<void(*)()>(REBUILD_KEYMAP_RVA);
    auto bind_pair = [&](int idx, const logic::KeySpec (&pair)[2]) {
        unsigned char* trig = trigger_ptr(idx);
        if (!trig) return;
        if (*reinterpret_cast<int*>(trig + 0x11c) != idx) {
            DWORD old = 0, unused = 0;
            if (VirtualProtect(trig + 0x11c, 4, PAGE_READWRITE, &old)) {
                *reinterpret_cast<int*>(trig + 0x11c) = idx;
                VirtualProtect(trig + 0x11c, 4, old, &unused);
            }
        }
        for (int s = 0; s < 2; ++s) {
            if (pair[s].vk) fn_bind(trig, logic::encode_word(pair[s].vk, pair[s].mods), s);
        }
    };
    const logic::Bindings d = logic::defaults();
    bind_pair(SLOT_INTERACT, d.interact);
    bind_pair(SLOT_DIALOG_UP, d.dialog_up);
    bind_pair(SLOT_DIALOG_DOWN, d.dialog_down);
    bind_pair(SLOT_DIALOG_BACK, d.dialog_back);
    fn_rebuild();
}

// Keeps existing characters (whose saved SM_UI_SETTINGS blob predates these 4 rows) seeded once
// on login without fighting players who intentionally unbind all 4 rows in Options -> Key Mapping.
void sync_and_seed(bool in_game, bool& keymap_cleared, void (*save_cfg)()) {
    if (!hooks_installed) return;
    if (!in_game) {
        had_any_bound_ingame = false;
        return;
    }
    if (!has_any_game_binding()) return;
    const logic::Bindings cur = read_live();
    if (logic::any_bound(cur)) {
        had_any_bound_ingame = true;
        if (keymap_cleared) {
            keymap_cleared = false;
            if (save_cfg) save_cfg();
        }
        return;
    }
    if (had_any_bound_ingame) {
        had_any_bound_ingame = false;
        if (!keymap_cleared) {
            keymap_cleared = true;
            if (save_cfg) save_cfg();
        }
        return;
    }
    if (!keymap_cleared) {
        seed_defaults_now();
        if (logic::any_bound(read_live())) had_any_bound_ingame = true;
    }
}

#endif // NATIVE_KEYMAP_LOGIC_ONLY
} // namespace native_keymap
