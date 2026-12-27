// Pure stock 20-slot native plugin dialog pool (0x20e..0x221) inside Game.dll's
// fixed 549-entry dialog pointer table (g_Dialogs at 0x13875c0, valid index 0..0x224).
//
// Live in-game g_Dialogs inspection (27 Dec 2026) proved 0x206..0x20d are NOT unused —
// they are occupied by the 8 stock Character Creation dialogs:
//   0x206 create_char_preset_dialog       0x20a create_char_face_dialog
//   0x207 create_char_hall_of_fame_dialog 0x20b create_char_face_detail_dialog
//   0x208 create_char_preset_user_dialog  0x20c create_char_body_detail_dialog
//   0x209 create_char_preview_dialog      0x20d create_char_edit_dialog
//
// Hard invariants:
//   - Game.dll has ~1,357 inlined GetDialog(id) checks (`cmp eax, 0x224; ja skip; mov [g_Dialogs+id*8]`)
//     and packs unrelated globals immediately after g_Dialogs[0x224] at 0x13886e8.
//   - NEVER touch 0x1bc..0x1e8 (stock UIMessageBox/dynamic prompt pool: 0x9542f0 allocates
//     0x1bc..0x1cf [type 0], 0x1d0..0x1d9 [type 1], 0x1da..0x1de [type 2], 0x1df..0x1e3 [type 3];
//     0x958ca0/0x953a80/0x956be0 iterate 0x1bc..0x1e3; 0x52c72e clears 0x1bc..0x1e8) or
//     0x1e9..0x1eb (allocated by 0x536020: cmp edx, 3; lea edi, [rdx+0x1e9]).
//   - NEVER touch 0x206..0x20d (stock create_char_*_dialog slots).
//   - Stock AddonDialog::Create (Game.dll + 0x635085) already searches 0x20e..0x221 (20 slots),
//     so NO .text patch is applied there; install() verifies live Game.dll byte-guards only
//     (0x635085, 0x52c72e, 0x536024, 0x53d700, 0x635130, 0x635170).
//   - Our 11 always-mounted plugin dialogs occupy 0x20e..0x218, leaving 9 free stock slots
//     (0x219..0x221) managed by lazy loading and UI-thread-safe LRU eviction via destroy_dialog().
namespace plugin_dialogs {

constexpr int BASE_FIRST  = 0x20e;
constexpr int BASE_LAST   = 0x221; // 20 stock plugin slots
constexpr int TOTAL_SLOTS = BASE_LAST - BASE_FIRST + 1; // 20

inline bool is_plugin_slot(int id) {
    return id >= BASE_FIRST && id <= BASE_LAST;
}

inline bool is_valid_dialog_name(const char* name) {
    if (!name || !name[0]) return false;
    size_t n = 0;
    for (; name[n]; ++n) {
        if (n >= 63) return false;
        const char c = name[n];
        const bool ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
            || (c >= '0' && c <= '9') || c == '_';
        if (!ok) return false;
    }
    return n > 0;
}

// Always-mounted HUD & shared WebView host dialogs that must never be torn down dynamically.
inline bool is_protected_dialog(const char* name) {
    if (!name || !name[0]) return true;
    static constexpr const char* PROTECTED[] = {
        "AFHTop", "AFHChat", "AFHMap", "AFHFrames", "AFHEvent", "AFHInteract",
        "PlayerBotBar",
        "PrivateWarehouse", "PrivateCashShop", "PrivateJourney", "PrivateCompanions",
    };
    for (const char* p : PROTECTED) {
        if (std::strcmp(name, p) == 0) return true;
    }
    return false;
}

struct SlotStats {
    int used = 0;
    int total = TOTAL_SLOTS;
    int free = TOTAL_SLOTS;
    uint64_t destroyed = 0;
};

constexpr size_t REMOVE_WIDGET_RVA        = 0x53d700;
constexpr size_t ADDON_DLG_DEL_DTOR_RVA   = 0x635130;
constexpr size_t ADDON_DLG_DTOR_RVA       = 0x635170;
constexpr size_t ADDON_DLG_VTBL_RVA       = 0xc7b768;
constexpr size_t ADDON_DLG_INIT_RVA       = 0x6352e0;
constexpr size_t ADDON_DLG_INIT_NAME_RVA  = 0x635347;
constexpr size_t ADDON_DLG_INIT_ASSIGN_RVA = 0x635382;
constexpr size_t ADDON_BTN_INIT_RVA       = 0x61a030;
constexpr size_t WIDGET_SEND_CMD_NAME_RVA = 0x5af7f7;
constexpr size_t ON_WIDGET_CMD_RVA        = 0x628030;
constexpr size_t UI_CALL_INIT_DLGS_RVA    = 0x60df27;
constexpr size_t UI_DLG_ADDON_NAME_OFF    = 0x460;
constexpr size_t UI_DLG_ADDON_SIZE_OFF    = 0x478;
constexpr size_t ADDON_DLG_LOADED_OFF     = 0x68;
constexpr size_t UI_SCREEN_RVA            = 0x1378e58;
constexpr size_t CREATE_LOOP_RVA          = 0x635085;
constexpr size_t MSGBOX_LO_RVA            = 0x52c72e;
constexpr size_t MSGBOX_HI_RVA            = 0x52c742;
constexpr size_t DYN3_LIM_RVA             = 0x536024;
constexpr size_t DYN3_BASE_RVA            = 0x53605c;

constexpr size_t MAX_PENDING_INITS        = 32;
constexpr uint32_t MAX_INIT_TRIES         = 60;

// Exact bytes verified on 4.8 NA x64 Game.dll (read-only guards, zero .text patches).
constexpr unsigned char EXPECTED_ADDON_DLG_INIT[24] = {
    0x48, 0x83, 0xec, 0x28, 0x48, 0x83, 0x79, 0x10, 0x00, 0x48, 0x89, 0x5c,
    0x24, 0x40, 0x48, 0x8b, 0xd9, 0x0f, 0x84, 0x98, 0x00, 0x00, 0x00, 0x48,
};
constexpr unsigned char EXPECTED_ADDON_DLG_INIT_NAME[24] = {
    0x48, 0x8b, 0x43, 0x60, 0x48, 0x8b, 0x4b, 0x10, 0x48, 0x85, 0xc0, 0x74,
    0x3b, 0x48, 0x83, 0xb8, 0xd8, 0x00, 0x00, 0x00, 0x00, 0x74, 0x31, 0x48,
};
constexpr unsigned char EXPECTED_ADDON_DLG_INIT_ASSIGN[13] = {
    0x48, 0x81, 0xc1, 0x60, 0x04, 0x00, 0x00, 0xff, 0x15, 0xc1, 0xa6, 0x54, 0x00,
};
constexpr unsigned char EXPECTED_ADDON_BTN_INIT[24] = {
    0x48, 0x83, 0xec, 0x28, 0x48, 0x83, 0x79, 0x10, 0x00, 0x48, 0x89, 0x5c,
    0x24, 0x40, 0x48, 0x8b, 0xd9, 0x74, 0x24, 0x48, 0x8b, 0x49, 0x10, 0x33,
};
constexpr unsigned char EXPECTED_WIDGET_SEND_CMD_NAME[26] = {
    0x48, 0x83, 0xb8, 0x80, 0x04, 0x00, 0x00, 0x10, 0x72, 0x10, 0x48, 0x8b, 0x98,
    0x68, 0x04, 0x00, 0x00, 0xeb, 0x0e, 0xb8, 0x01, 0x00, 0x00, 0x00, 0xeb, 0x2a,
};
constexpr unsigned char EXPECTED_ON_WIDGET_CMD[24] = {
    0x48, 0x81, 0xec, 0x88, 0x00, 0x00, 0x00, 0x48, 0x89, 0x9c, 0x24, 0x80,
    0x00, 0x00, 0x00, 0x48, 0x89, 0x74, 0x24, 0x78, 0x48, 0x8d, 0x0d, 0x65,
};
constexpr unsigned char EXPECTED_UI_CALL_INIT_DLGS[24] = {
    0x48, 0x8b, 0x98, 0x08, 0x01, 0x00, 0x00, 0x48, 0x3b, 0x98, 0x10, 0x01,
    0x00, 0x00, 0x74, 0x16, 0x48, 0x8b, 0x0b, 0x48, 0x8b, 0x11, 0xff, 0x52,
};

namespace logic {

struct PendingEntry {
    std::string name;
    uintptr_t unload_epoch = 0;
    uint32_t tries = 0;
};

struct PendingQueues {
    std::vector<PendingEntry> destroys;
    std::vector<PendingEntry> inits;

    static bool contains(const std::vector<PendingEntry>& vec, const char* name, uintptr_t epoch) {
        for (const auto& item : vec) {
            if (item.unload_epoch == epoch && item.name == name) return true;
        }
        return false;
    }

    static void erase_matching(std::vector<PendingEntry>& vec, const char* name, uintptr_t epoch) {
        size_t kept = 0;
        for (size_t i = 0; i < vec.size(); ++i) {
            if (vec[i].unload_epoch == epoch && vec[i].name == name) continue;
            if (kept != i) vec[kept] = std::move(vec[i]);
            ++kept;
        }
        vec.resize(kept);
    }

    bool has_destroy(const char* name, uintptr_t epoch) const {
        return name && contains(destroys, name, epoch);
    }

    bool has_init(const char* name, uintptr_t epoch) const {
        return name && contains(inits, name, epoch);
    }

    void cancel_init(const char* name, uintptr_t epoch) {
        if (name) erase_matching(inits, name, epoch);
    }

    bool enqueue_destroy(const char* name, uintptr_t epoch) {
        if (!name || !name[0]) return false;
        cancel_init(name, epoch);
        if (contains(destroys, name, epoch)) return true;
        if (destroys.size() >= MAX_PENDING_INITS) return false;
        destroys.push_back(PendingEntry{std::string(name), epoch, 0});
        return true;
    }

    bool enqueue_init(const char* name, uintptr_t epoch, uint32_t tries = 0) {
        if (!name || !name[0]) return false;
        if (has_destroy(name, epoch)) return false;
        if (contains(inits, name, epoch)) return true;
        if (inits.size() >= MAX_PENDING_INITS) return false;
        inits.push_back(PendingEntry{std::string(name), epoch, tries});
        return true;
    }

    std::vector<PendingEntry> take_destroys() {
        std::vector<PendingEntry> batch;
        batch.swap(destroys);
        return batch;
    }

    std::vector<PendingEntry> take_inits() {
        std::vector<PendingEntry> batch;
        batch.swap(inits);
        return batch;
    }
};

} // namespace logic
constexpr unsigned char EXPECTED_REMOVE_WIDGET[20] = {
    0x48, 0x83, 0xec, 0x38, 0x48, 0x85, 0xd2, 0x48, 0x89, 0x5c,
    0x24, 0x50, 0x48, 0x89, 0x7c, 0x24, 0x58, 0x48, 0x8b, 0xf9,
};
constexpr unsigned char EXPECTED_ADDON_DLG_DEL_DTOR[24] = {
    0x48, 0x83, 0xec, 0x28, 0x48, 0x89, 0x5c, 0x24, 0x40, 0x48, 0x89, 0x7c,
    0x24, 0x48, 0x48, 0x8b, 0xf9, 0x8b, 0xda, 0xe8, 0x28, 0x00, 0x00, 0x00,
};
constexpr unsigned char EXPECTED_ADDON_DLG_DTOR[28] = {
    0x48, 0x83, 0xec, 0x28, 0x48, 0x89, 0x5c, 0x24, 0x38, 0x48, 0x89, 0x74, 0x24, 0x40,
    0x48, 0x8d, 0x05, 0xe3, 0x65, 0x64, 0x00, 0x48, 0x89, 0x7c, 0x24, 0x48, 0x48, 0x89,
};
// Exact 36 bytes at Game.dll + 0x635085..0x6350a9:
//   lea rax,[g_Dialogs+0x20e*8]; lea rcx,[g_Dialogs+0x221*8]; mov esi,0x20e;
//   loop: cmp [rax],rbp; je 0x6350fa; add rax,8; add esi,1; cmp rax,rcx; jle loop
constexpr unsigned char EXPECTED_CREATE_LOOP[36] = {
    0x48, 0x8d, 0x05, 0xa4, 0x35, 0xd5, 0x00,
    0x48, 0x8d, 0x0d, 0x35, 0x36, 0xd5, 0x00,
    0xbe, 0x0e, 0x02, 0x00, 0x00,
    0x48, 0x39, 0x28,
    0x74, 0x5d,
    0x48, 0x83, 0xc0, 0x08,
    0x83, 0xc6, 0x01,
    0x48, 0x3b, 0xc1,
    0x7e, 0xef,
};
constexpr unsigned char EXPECTED_MSGBOX_LO[5] = {0x3d, 0xbc, 0x01, 0x00, 0x00};
constexpr unsigned char EXPECTED_MSGBOX_HI[5] = {0x3d, 0xe8, 0x01, 0x00, 0x00};
constexpr unsigned char EXPECTED_DYN3_LIM[3]  = {0x83, 0xfa, 0x03};
constexpr unsigned char EXPECTED_DYN3_BASE[6] = {0x8d, 0xba, 0xe9, 0x01, 0x00, 0x00};

#ifndef PLUGIN_DIALOGS_LOGIC_ONLY

void on_plugin_dialog_destroyed(int slot, const char* name);

extern "C" __declspec(dllexport) volatile uintptr_t AetherfallPluginDialogsDiagnostics[5] = {0, TOTAL_SLOTS, 0, 0, 0};
// [0] 0 untried, 1 verified (stock 0x20e..0x221 pool, no 0x635085 patch), 2 bytes mismatch
// [1] total capacity (20)
// [2] reserved (0; stock pool served natively by 0x635085)
// [3] reserved (0; 0x206..0x20d are stock create_char_*_dialog slots)
// [4] dialogs cleanly destroyed via destroy_dialog()

extern "C" __declspec(dllexport) volatile uintptr_t AetherfallAddonInitDiagnostics[4] = {0, 0, 0, 0};
// [0] 0 unchecked, 1 ABI verified, 2 byte-guard mismatch
// [1] lazy dialogs initialized via AddonDialog::Init (0x6352e0)
// [2] dialogs skipped because m_strAddonName ([ui_dlg+0x478]) was already populated
// [3] pending UI-thread init queue depth

bool installed = false;

bool install() {
    if (installed) return true;
    auto* g = game();
    if (!g) return false;
    auto check = [&](size_t rva, const unsigned char* exp, size_t n) {
        return readable(g + rva, n) && std::memcmp(g + rva, exp, n) == 0;
    };
    const bool ok = check(CREATE_LOOP_RVA, EXPECTED_CREATE_LOOP, sizeof EXPECTED_CREATE_LOOP)
        && check(MSGBOX_LO_RVA, EXPECTED_MSGBOX_LO, sizeof EXPECTED_MSGBOX_LO)
        && check(MSGBOX_HI_RVA, EXPECTED_MSGBOX_HI, sizeof EXPECTED_MSGBOX_HI)
        && check(DYN3_LIM_RVA, EXPECTED_DYN3_LIM, sizeof EXPECTED_DYN3_LIM)
        && check(DYN3_BASE_RVA, EXPECTED_DYN3_BASE, sizeof EXPECTED_DYN3_BASE)
        && check(REMOVE_WIDGET_RVA, EXPECTED_REMOVE_WIDGET, sizeof EXPECTED_REMOVE_WIDGET)
        && check(ADDON_DLG_DEL_DTOR_RVA, EXPECTED_ADDON_DLG_DEL_DTOR, sizeof EXPECTED_ADDON_DLG_DEL_DTOR)
        && check(ADDON_DLG_DTOR_RVA, EXPECTED_ADDON_DLG_DTOR, sizeof EXPECTED_ADDON_DLG_DTOR);
    if (!ok) {
        AetherfallPluginDialogsDiagnostics[0] = 2;
        return false;
    }
    installed = true;
    AetherfallPluginDialogsDiagnostics[0] = 1;
    AetherfallPluginDialogsDiagnostics[1] = TOTAL_SLOTS;
    return true;
}

using DestroyCleanupFn = void(*)(int slot, const char* name);
DestroyCleanupFn cleanup_fn = nullptr;
std::atomic<DWORD> ui_thread_id{0};
std::atomic<bool> in_destroy{false};
int teardown_abi_state = 0; // 0 unchecked, 1 ok, -1 mismatch
std::atomic<int> init_abi_state{0}; // 0 unchecked, 1 ok, -1 mismatch

std::mutex queue_mutex;
logic::PendingQueues pending_queues;

void set_destroy_cleanup(DestroyCleanupFn fn) { cleanup_fn = fn; }

void note_ui_thread() {
    if (!ui_thread_id.load(std::memory_order_relaxed)) {
        ui_thread_id.store(GetCurrentThreadId(), std::memory_order_release);
    }
}

bool teardown_abi_ok(unsigned char* g) {
    if (teardown_abi_state != 0) return teardown_abi_state > 0;
    if (!g) return false;
    auto check = [&](size_t rva, const unsigned char* exp, size_t n) {
        return readable(g + rva, n) && std::memcmp(g + rva, exp, n) == 0;
    };
    const bool ok = check(REMOVE_WIDGET_RVA, EXPECTED_REMOVE_WIDGET, sizeof EXPECTED_REMOVE_WIDGET)
        && check(ADDON_DLG_DEL_DTOR_RVA, EXPECTED_ADDON_DLG_DEL_DTOR, sizeof EXPECTED_ADDON_DLG_DEL_DTOR)
        && check(ADDON_DLG_DTOR_RVA, EXPECTED_ADDON_DLG_DTOR, sizeof EXPECTED_ADDON_DLG_DTOR);
    teardown_abi_state = ok ? 1 : -1;
    return ok;
}

bool init_abi_ok(unsigned char* g) {
    const int cached = init_abi_state.load(std::memory_order_acquire);
    if (cached != 0) return cached > 0;
    if (!g) return false;
    auto check = [&](size_t rva, const unsigned char* exp, size_t n) {
        return readable(g + rva, n) && std::memcmp(g + rva, exp, n) == 0;
    };
    const bool ok = check(ADDON_DLG_INIT_RVA, EXPECTED_ADDON_DLG_INIT, sizeof EXPECTED_ADDON_DLG_INIT)
        && check(ADDON_DLG_INIT_NAME_RVA, EXPECTED_ADDON_DLG_INIT_NAME, sizeof EXPECTED_ADDON_DLG_INIT_NAME)
        && check(ADDON_DLG_INIT_ASSIGN_RVA, EXPECTED_ADDON_DLG_INIT_ASSIGN, sizeof EXPECTED_ADDON_DLG_INIT_ASSIGN)
        && check(ADDON_BTN_INIT_RVA, EXPECTED_ADDON_BTN_INIT, sizeof EXPECTED_ADDON_BTN_INIT)
        && check(WIDGET_SEND_CMD_NAME_RVA, EXPECTED_WIDGET_SEND_CMD_NAME, sizeof EXPECTED_WIDGET_SEND_CMD_NAME)
        && check(ON_WIDGET_CMD_RVA, EXPECTED_ON_WIDGET_CMD, sizeof EXPECTED_ON_WIDGET_CMD)
        && check(UI_CALL_INIT_DLGS_RVA, EXPECTED_UI_CALL_INIT_DLGS, sizeof EXPECTED_UI_CALL_INIT_DLGS);
    init_abi_state.store(ok ? 1 : -1, std::memory_order_release);
    AetherfallAddonInitDiagnostics[0] = ok ? 1 : 2;
    return ok;
}

inline bool is_ui_call_queue_empty(unsigned char* g) {
    if (!g || !readable(g + addon_lifecycle::logic::RVA_UI_CALL_CS, 0x50)) return false;
    auto* cs = reinterpret_cast<CRITICAL_SECTION*>(g + addon_lifecycle::logic::RVA_UI_CALL_CS);
    if (!TryEnterCriticalSection(cs)) return false;
    const size_t sz = global<size_t>(addon_lifecycle::logic::RVA_UI_CALL_MYSIZE);
    LeaveCriticalSection(cs);
    return sz == 0;
}

SlotStats slot_stats() {
    SlotStats s{};
    s.total = TOTAL_SLOTS;
    s.destroyed = uint64_t(AetherfallPluginDialogsDiagnostics[4]);
    auto* g = game();
    if (!g) {
        s.free = s.total;
        return s;
    }
    auto* table = reinterpret_cast<Ptr*>(g + DIALOGS);
    if (!readable(table, size_t(DIALOG_LIMIT + 1) * sizeof(Ptr))) {
        s.free = s.total;
        return s;
    }
    int used = 0;
    for (int id = BASE_FIRST; id <= BASE_LAST; ++id) if (table[id]) ++used;
    s.used = used;
    s.free = s.total - used;
    return s;
}

bool find_dialog_slot(const char* wanted, int& out_slot, Ptr& out_dlg) {
    out_slot = -1;
    out_dlg = nullptr;
    if (!wanted || !wanted[0]) return false;
    auto* g = game();
    if (!g) return false;
    auto* table = reinterpret_cast<Ptr*>(g + DIALOGS);
    if (!readable(table, size_t(DIALOG_LIMIT + 1) * sizeof(Ptr))) return false;
    auto scan = [&](int first, int last) -> bool {
        for (int id = first; id <= last; ++id) {
            Ptr d = table[id];
            if (!d || !readable(d, 0x298)) continue;
            Ptr vt = field<Ptr>(d, 0);
            if (!vt || !readable(static_cast<unsigned char*>(vt) + 0xa8, sizeof(Ptr))) continue;
            const char* n = method<const char*(*)(Ptr)>(d, 0xa8)(d);
            if (n && readable(n, 1) && std::strcmp(n, wanted) == 0) {
                out_slot = id;
                out_dlg = d;
                return true;
            }
        }
        return false;
    };
    return scan(BASE_FIRST, BASE_LAST);
}

bool unlink_addon_dialog_wrapper(unsigned char* g, Ptr ui_dlg, Ptr& out_wrapper) {
    out_wrapper = nullptr;
    if (!g || !ui_dlg) return false;
    addon_lifecycle::lock_addon_dialogs();
    struct LeafGuard { ~LeafGuard() { addon_lifecycle::unlock_addon_dialogs(); } } leaf_guard;
    auto search_addon = [&](Ptr addon) -> bool {
        if (!addon || !readable(addon, 0x118)) return true;
        auto* beg = reinterpret_cast<Ptr*>(field<uintptr_t>(addon, 0x108));
        auto* end = reinterpret_cast<Ptr*>(field<uintptr_t>(addon, 0x110));
        if (!beg || !end || end < beg) return true;
        const size_t bytes = size_t(reinterpret_cast<uintptr_t>(end) - reinterpret_cast<uintptr_t>(beg));
        if (bytes > 0x10000 || (bytes % sizeof(Ptr)) != 0 || !readable(beg, bytes)) return true;
        const size_t count = bytes / sizeof(Ptr);
        for (size_t i = 0; i < count; ++i) {
            Ptr w = beg[i];
            if (!w || !readable(w, 0x68)) continue;
            if (field<Ptr>(w, 0x10) == ui_dlg) {
                if (field<Ptr>(w, 0) != g + ADDON_DLG_VTBL_RVA) return false;
                if (i + 1 < count) {
                    std::memmove(beg + i, beg + i + 1, (count - i - 1) * sizeof(Ptr));
                }
                field<uintptr_t>(addon, 0x110) = reinterpret_cast<uintptr_t>(end - 1);
                out_wrapper = w;
                return false;
            }
        }
        return true;
    };
    walk_addon_map(ADDON_ACTIVE_HEAD_RVA, search_addon, 64);
    if (!out_wrapper) walk_addon_map(ADDON_ALL_HEAD_RVA, search_addon, 64);
    return out_wrapper != nullptr;
}

void notify_bridge_before_remove(Ptr ui_dlg) {
    using VisFn = void(__cdecl*)(Ptr, int);
    static VisFn vis_fn = nullptr;
    static bool looked_up = false;
    if (!looked_up) {
        HMODULE bridge = GetModuleHandleW(L"AionIconBridge.dll");
        if (bridge) {
            vis_fn = reinterpret_cast<VisFn>(GetProcAddress(bridge, "AionWardrobeVisibility"));
            looked_up = true;
        }
    }
    if (vis_fn && ui_dlg) vis_fn(ui_dlg, 0);
}

// Strict 5-step UI-thread teardown for one AddonDialog (0x20e..0x221).
// Caller MUST hold addon_lifecycle::dialogs_exec_lock exclusively (acquired via
// non-blocking try_acquire_destroy_lock() in queue_destroy()/flush_pending_destroys())
// so WorkerDispatch (0x623980) cannot touch wrapper or ui_dlg mid-teardown:
//   1. Detach borrowed dialog(0x110) UI3DViews via AionWardrobeVisibility(ui_dlg, 0)
//      BEFORE 0x53d700 runs 0x5adda0 (otherwise 0x5adda0 destroys permanent paperdoll views).
//   2. Clear g_Dialogs[slot] if it still holds ui_dlg.
//   3. Purge pins/stocks/gaps/backdrops/active_openings/latches for slot (prevents ABA reuse).
//   4. Unlink AddonDialog wrapper (0x98 B, vtbl 0xc7b768) from addon+0x108..0x110 so
//      recreation passes 0x6224f1 and Addon::~Addon won't double-free; null wrapper+0x10;
//      call wrapper->vtbl[0](1) (0x635130) to free wrapper + child AddonWidget wrappers.
//   5. Call UIScreen::RemoveWidget (0x53d700 -> 0x53d7a0) to clear focus/hover/press/drag/
//      modal/tooltip globals, destroy child UIWidgets, unlink layer list, fire UIDialog::dtor
//      (0x4ad360 -> .aicons -1 -> bridge on_destroy), and free the 0x528-byte UIDialog.
bool destroy_dialog_ui_thread(const char* name) {
    if (!is_valid_dialog_name(name) || is_protected_dialog(name)) return false;
    auto* g = game();
    if (!g || !teardown_abi_ok(g)) return false;
    if (in_destroy.exchange(true, std::memory_order_acq_rel)) return false;
    struct Guard { ~Guard() { in_destroy.store(false, std::memory_order_release); } } guard;

    int slot = -1;
    Ptr ui_dlg = nullptr;
    if (!find_dialog_slot(name, slot, ui_dlg)) return false;
    if (!readable(g + UI_SCREEN_RVA, sizeof(Ptr))) return false;
    Ptr screen = global<Ptr>(UI_SCREEN_RVA);
    if (!screen || !readable(screen, 0x80)) return false;
    auto* table = reinterpret_cast<Ptr*>(g + DIALOGS);

    // Pre-unlink wrapper BEFORE notifying bridge or clearing g_Dialogs so a lookup
    // failure leaves both engine state and AionIconBridge completely untouched.
    Ptr wrapper = nullptr;
    if (!unlink_addon_dialog_wrapper(g, ui_dlg, wrapper)) return false;

    // Step 1: Detach external 3D preview/tooltip owners BEFORE child widgets are destroyed.
    notify_bridge_before_remove(ui_dlg);

    // Step 2: Clear g_Dialogs[slot].
    if (table[slot] == ui_dlg) table[slot] = nullptr;

    // Step 3: Purge C++ slot-keyed caches (pins/stocks/gaps/backdrops/openings/latches).
    if (cleanup_fn) cleanup_fn(slot, name);

    // Step 4: Null wrapper->ui_dlg so ~AddonDialog (0x635170) won't touch ui_dlg, then free wrapper.
    field<Ptr>(wrapper, 0x10) = nullptr;
    method<Ptr(*)(Ptr, int)>(wrapper, 0)(wrapper, 1);

    // Step 5: Remove and destroy UIDialog via UIScreen::RemoveWidget (0x53d700).
    native<void(*)(Ptr, Ptr)>(REMOVE_WIDGET_RVA)(screen, ui_dlg);

    InterlockedIncrement64(reinterpret_cast<volatile LONG64*>(&AetherfallPluginDialogsDiagnostics[4]));
    return true;
}

bool find_addon_dialog_wrapper_locked(unsigned char* g, Ptr ui_dlg, Ptr& out_wrapper,
                                      size_t* out_addon_name_len = nullptr, uint32_t* out_loaded = nullptr) {
    out_wrapper = nullptr;
    if (out_addon_name_len) *out_addon_name_len = 0;
    if (out_loaded) *out_loaded = 0;
    if (!g || !ui_dlg) return false;
    addon_lifecycle::lock_addon_dialogs();
    struct LeafGuard { ~LeafGuard() { addon_lifecycle::unlock_addon_dialogs(); } } leaf_guard;
    auto search_addon = [&](Ptr addon) -> bool {
        if (!addon || !readable(addon, 0x118)) return true;
        auto* beg = reinterpret_cast<Ptr*>(field<uintptr_t>(addon, 0x108));
        auto* end = reinterpret_cast<Ptr*>(field<uintptr_t>(addon, 0x110));
        if (!beg || !end || end < beg) return true;
        const size_t bytes = size_t(reinterpret_cast<uintptr_t>(end) - reinterpret_cast<uintptr_t>(beg));
        if (bytes > 0x10000 || (bytes % sizeof(Ptr)) != 0 || !readable(beg, bytes)) return true;
        const size_t count = bytes / sizeof(Ptr);
        for (size_t i = 0; i < count; ++i) {
            Ptr w = beg[i];
            if (!w || !readable(w, 0x70)) continue;
            if (field<Ptr>(w, 0x10) == ui_dlg) {
                if (field<Ptr>(w, 0) != g + ADDON_DLG_VTBL_RVA) return false;
                if (out_addon_name_len && readable(ui_dlg, UI_DLG_ADDON_SIZE_OFF + sizeof(size_t))) {
                    *out_addon_name_len = field<size_t>(ui_dlg, UI_DLG_ADDON_SIZE_OFF);
                }
                if (out_loaded) *out_loaded = field<uint32_t>(w, ADDON_DLG_LOADED_OFF);
                out_wrapper = w;
                return false;
            }
        }
        return true;
    };
    walk_addon_map(ADDON_ACTIVE_HEAD_RVA, search_addon, 64);
    if (!out_wrapper) walk_addon_map(ADDON_ALL_HEAD_RVA, search_addon, 64);
    return out_wrapper != nullptr;
}

bool queue_destroy(const char* name) {
    if (!is_valid_dialog_name(name) || is_protected_dialog(name)) return false;
    auto* g = game();
    if (!g || !teardown_abi_ok(g)) return false;
    int slot = -1;
    Ptr ui_dlg = nullptr;
    if (!find_dialog_slot(name, slot, ui_dlg)) return false;
    const uintptr_t epoch = addon_lifecycle::AetherfallAddonLifecycleDiagnostics[2];
    {
        std::lock_guard<std::mutex> lock(queue_mutex);
        pending_queues.cancel_init(name, epoch);
        AetherfallAddonInitDiagnostics[3] = pending_queues.inits.size();
    }
    const DWORD ui_tid = ui_thread_id.load(std::memory_order_acquire);
    if (ui_tid != 0 && GetCurrentThreadId() == ui_tid) {
        if (addon_lifecycle::try_acquire_destroy_lock()) {
            struct ExecGuard { ~ExecGuard() { addon_lifecycle::release_destroy_lock(); } } exec_guard;
            return destroy_dialog_ui_thread(name);
        }
        addon_lifecycle::note_destroy_deferred();
    }
    std::lock_guard<std::mutex> lock(queue_mutex);
    const bool ok = pending_queues.enqueue_destroy(name, epoch);
    AetherfallAddonInitDiagnostics[3] = pending_queues.inits.size();
    return ok;
}

void flush_pending_destroys() {
    note_ui_thread();
    {
        std::lock_guard<std::mutex> lock(queue_mutex);
        if (pending_queues.destroys.empty()) return;
    }
    // Never block the UI thread if WorkerDispatch holds dialogs_exec_lock shared;
    // keep requests queued and retry cleanly on the next AetherfallCodexTick().
    if (!addon_lifecycle::try_acquire_destroy_lock()) {
        addon_lifecycle::note_destroy_deferred();
        return;
    }
    struct ExecGuard { ~ExecGuard() { addon_lifecycle::release_destroy_lock(); } } exec_guard;
    std::vector<logic::PendingEntry> batch;
    {
        std::lock_guard<std::mutex> lock(queue_mutex);
        if (pending_queues.destroys.empty()) return;
        batch = pending_queues.take_destroys();
    }
    const uintptr_t epoch = addon_lifecycle::AetherfallAddonLifecycleDiagnostics[2];
    for (const auto& item : batch) {
        if (item.unload_epoch != epoch) continue; // Drop stale requests across logout/ReloadUI.
        {
            std::lock_guard<std::mutex> lock(queue_mutex);
            pending_queues.cancel_init(item.name.c_str(), epoch);
            AetherfallAddonInitDiagnostics[3] = pending_queues.inits.size();
        }
        destroy_dialog_ui_thread(item.name.c_str());
    }
}

enum class InitResult { NotReady, Done, AlreadyReady };

// UI-thread-only native AddonDialog::Init (0x6352e0) for lazy LoadXMLWidget dialogs.
// Caller MUST hold addon_lifecycle::dialogs_exec_lock exclusively and verify ui_call_queue == 0.
// addon_dialogs_cs is held only as a leaf lock to locate wrapper and is released before 0x6352e0.
// Never invokes vtbl+0x20 (0x6353e0 / OnLoad) because 0x61eb10 touches lua_State*.
InitResult init_dialog_ui_thread(unsigned char* g, const char* name) {
    if (!g || !is_valid_dialog_name(name) || !init_abi_ok(g)) return InitResult::NotReady;
    int slot = -1;
    Ptr ui_dlg = nullptr;
    if (!find_dialog_slot(name, slot, ui_dlg) || !ui_dlg) return InitResult::NotReady;
    Ptr wrapper = nullptr;
    size_t addon_name_len = 0;
    uint32_t loaded = 0;
    if (!find_addon_dialog_wrapper_locked(g, ui_dlg, wrapper, &addon_name_len, &loaded) || !wrapper) {
        return InitResult::NotReady;
    }
    if (addon_name_len == 0) {
        Ptr owner = field<Ptr>(wrapper, 0x60);
        if (!owner || !readable(owner, 0xe8) || field<Ptr>(wrapper, 0x10) != ui_dlg) {
            return InitResult::NotReady;
        }
        const size_t owner_name_len = field<size_t>(owner, 0xd8);
        const size_t owner_name_cap = field<size_t>(owner, 0xe0);
        const char* owner_name = owner_name_cap >= 0x10 ? field<const char*>(owner, 0xc8)
                                                        : reinterpret_cast<const char*>(owner) + 0xc8;
        if (owner_name_len == 0 || !owner_name || !readable(owner_name, 1) || owner_name[0] == 0) {
            return InitResult::NotReady;
        }
        method<void(*)(Ptr)>(wrapper, 0x18)(wrapper);
        field<uint32_t>(wrapper, ADDON_DLG_LOADED_OFF) = 1;
        InterlockedIncrement64(reinterpret_cast<volatile LONG64*>(&AetherfallAddonInitDiagnostics[1]));
        return InitResult::Done;
    }
    if (!loaded) field<uint32_t>(wrapper, ADDON_DLG_LOADED_OFF) = 1;
    InterlockedIncrement64(reinterpret_cast<volatile LONG64*>(&AetherfallAddonInitDiagnostics[2]));
    return InitResult::AlreadyReady;
}

// Worker-thread entry point for AFCore('initaddon', name).
// Returns true ONLY once [ui_dlg + 0x478] > 0 and wrapper+0x68 != 0 (and no destroy pending).
// Otherwise queues UI-thread initialization (deduplicated) and returns false so Lua retries.
bool request_init(const char* name) {
    if (!is_valid_dialog_name(name)) return false;
    auto* g = game();
    if (!g || !init_abi_ok(g)) return false;
    const uintptr_t epoch = addon_lifecycle::AetherfallAddonLifecycleDiagnostics[2];
    {
        std::lock_guard<std::mutex> lock(queue_mutex);
        if (pending_queues.has_destroy(name, epoch) || pending_queues.has_init(name, epoch)) {
            return false;
        }
    }
    if (!in_destroy.load(std::memory_order_acquire)) {
        int slot = -1;
        Ptr ui_dlg = nullptr;
        if (find_dialog_slot(name, slot, ui_dlg) && ui_dlg) {
            Ptr wrapper = nullptr;
            size_t addon_name_len = 0;
            uint32_t loaded = 0;
            // Read ui_dlg+0x478 and wrapper+0x68 inside addon_dialogs_cs so destroy teardown cannot free them mid-read.
            if (find_addon_dialog_wrapper_locked(g, ui_dlg, wrapper, &addon_name_len, &loaded)
                && wrapper && addon_name_len > 0 && loaded != 0) {
                return true;
            }
        }
    }
    std::lock_guard<std::mutex> lock(queue_mutex);
    pending_queues.enqueue_init(name, epoch, 0);
    AetherfallAddonInitDiagnostics[3] = pending_queues.inits.size();
    return false;
}

void flush_pending_inits() {
    note_ui_thread();
    {
        std::lock_guard<std::mutex> lock(queue_mutex);
        if (pending_queues.inits.empty()) {
            AetherfallAddonInitDiagnostics[3] = 0;
            return;
        }
    }
    auto* g = game();
    if (!g || !init_abi_ok(g)) return;
    if (!addon_lifecycle::try_acquire_destroy_lock()) return;
    struct ExecGuard { ~ExecGuard() { addon_lifecycle::release_destroy_lock(); } } exec_guard;
    if (!is_ui_call_queue_empty(g)) return;
    std::vector<logic::PendingEntry> batch;
    {
        std::lock_guard<std::mutex> lock(queue_mutex);
        if (pending_queues.inits.empty()) {
            AetherfallAddonInitDiagnostics[3] = 0;
            return;
        }
        batch = pending_queues.take_inits();
    }
    const uintptr_t epoch = addon_lifecycle::AetherfallAddonLifecycleDiagnostics[2];
    for (const auto& item : batch) {
        if (item.unload_epoch != epoch) continue; // Drop stale requests across logout/ReloadUI.
        {
            std::lock_guard<std::mutex> lock(queue_mutex);
            if (pending_queues.has_destroy(item.name.c_str(), epoch)) continue;
        }
        const InitResult res = init_dialog_ui_thread(g, item.name.c_str());
        if (res == InitResult::NotReady && item.tries + 1 < MAX_INIT_TRIES) {
            std::lock_guard<std::mutex> lock(queue_mutex);
            pending_queues.enqueue_init(item.name.c_str(), epoch, item.tries + 1);
        }
    }
    std::lock_guard<std::mutex> lock(queue_mutex);
    AetherfallAddonInitDiagnostics[3] = pending_queues.inits.size();
}

#endif // PLUGIN_DIALOGS_LOGIC_ONLY
} // namespace plugin_dialogs
