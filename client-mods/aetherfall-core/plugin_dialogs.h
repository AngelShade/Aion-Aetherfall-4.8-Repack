// Expands the native plugin dialog pool from 20 slots (0x20e..0x221) to 28 slots by
// reclaiming the 8 verified-unused expansion slots (0x206..0x20d) inside Game.dll's
// fixed 549-entry dialog pointer table (g_Dialogs at 0x13875c0, valid index 0..0x224).
//
// Why this is 100% crash-free:
//   - Game.dll has ~1,357 inlined GetDialog(id) checks (`cmp eax, 0x224; ja skip; mov [g_Dialogs+id*8]`)
//     and packs unrelated globals immediately after g_Dialogs[0x224] at 0x13886e8.
//   - NEVER touch 0x1bc..0x1e8 (stock UIMessageBox/dynamic prompt pool: 0x9542f0 allocates
//     0x1bc..0x1cf [type 0], 0x1d0..0x1d9 [type 1], 0x1da..0x1de [type 2], 0x1df..0x1e3 [type 3];
//     0x958ca0/0x953a80/0x956be0 iterate 0x1bc..0x1e3; 0x52c72e clears 0x1bc..0x1e8) or
//     0x1e9..0x1eb (allocated by 0x536020: cmp edx, 3; lea edi, [rdx+0x1e9]).
//   - Slots 0x206..0x20d sit in the verified-unused reserve immediately before stock plugin
//     slots (0x20e..0x221) and after lobby/character dialogs (0x1f0..0x205), with zero
//     RIP-rel references, zero factory registrations, and zero indexed pool callers in Game.dll.
//   - Because every allocated slot is <= 0x224, every native GetDialog, modal/focus check,
//     Escape/click route, AddonDialog::~AddonDialog slot clear (0x635170), and native item
//     tooltip call (0x12e7e0) works natively with zero extra patches.
//   - Only ONE site is patched: AddonDialog::Create slot-search loop at Game.dll + 0x635085
//     (36 stock bytes verified verbatim before writing a 5-byte jump to a near stub).
namespace plugin_dialogs {

constexpr int BASE_FIRST  = 0x20e;
constexpr int BASE_LAST   = 0x221; // 20 stock plugin slots
constexpr int EXTRA_FIRST = 0x206;
constexpr int EXTRA_LAST  = 0x20d; // 8 verified-unused slots immediately before 0x20e..0x221
constexpr int TOTAL_SLOTS = (BASE_LAST - BASE_FIRST + 1) + (EXTRA_LAST - EXTRA_FIRST + 1); // 28

inline bool is_plugin_slot(int id) {
    return (id >= BASE_FIRST && id <= BASE_LAST) || (id >= EXTRA_FIRST && id <= EXTRA_LAST);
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
constexpr size_t UI_SCREEN_RVA            = 0x1378e58;

// Exact prologue bytes verified on 4.8 NA x64 Game.dll.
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

#ifndef PLUGIN_DIALOGS_LOGIC_ONLY

void on_plugin_dialog_destroyed(int slot, const char* name);

extern "C" __declspec(dllexport) volatile uintptr_t AetherfallPluginDialogsDiagnostics[5] = {0, TOTAL_SLOTS, 0, 0, 0};
// [0] 0 untried, 1 installed, 2 bytes mismatch, 3 alloc/protect failed
// [1] total capacity (28)
// [2] allocations served from stock pool (0x20e..0x221)
// [3] allocations served from expanded pool (0x206..0x20d)
// [4] dialogs cleanly destroyed via destroy_dialog()

constexpr size_t CREATE_LOOP_RVA  = 0x635085;
constexpr size_t CREATE_FAIL_RVA  = 0x6350a9;
constexpr size_t CREATE_FOUND_RVA = 0x6350fa;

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

bool installed = false;

int __cdecl allocate_slot() {
    auto* g = game();
    if (!g) return -1;
    auto* table = reinterpret_cast<Ptr*>(g + DIALOGS);
    if (!readable(table, size_t(DIALOG_LIMIT + 1) * sizeof(Ptr))) return -1;
    for (int id = BASE_FIRST; id <= BASE_LAST; ++id) {
        if (!table[id]) {
            ++AetherfallPluginDialogsDiagnostics[2];
            return id;
        }
    }
    for (int id = EXTRA_FIRST; id <= EXTRA_LAST; ++id) {
        if (!table[id]) {
            ++AetherfallPluginDialogsDiagnostics[3];
            return id;
        }
    }
    return -1;
}

bool install() {
    if (installed) return true;
    auto* g = game();
    if (!g) return false;
    unsigned char* site = g + CREATE_LOOP_RVA;
    if (!readable(site, sizeof EXPECTED_CREATE_LOOP)
        || std::memcmp(site, EXPECTED_CREATE_LOOP, sizeof EXPECTED_CREATE_LOOP) != 0) {
        AetherfallPluginDialogsDiagnostics[0] = 2;
        return false;
    }
    unsigned char* stub = camera_turn_fix::alloc_near();
    if (!stub) {
        AetherfallPluginDialogsDiagnostics[0] = 3;
        return false;
    }
    auto emit_jmp = [](unsigned char*& at, const unsigned char* target) -> bool {
        const intptr_t d = reinterpret_cast<intptr_t>(target) - reinterpret_cast<intptr_t>(at + 5);
        if (d < INT32_MIN || d > INT32_MAX) return false;
        const int32_t disp = int32_t(d);
        *at++ = 0xe9;
        std::memcpy(at, &disp, 4);
        at += 4;
        return true;
    };

    // Stack at 0x635085 is 16-byte aligned; 6 pushes (-48) + sub rsp, 0x20 (-32) keeps
    // 16-byte alignment with 32 bytes shadow space for Win64 ABI call to allocate_slot().
    unsigned char* p = stub;
    static const unsigned char prolog[] = {
        0x51, 0x52, 0x41, 0x50, 0x41, 0x51, 0x41, 0x52, 0x41, 0x53, // push rcx,rdx,r8,r9,r10,r11
        0x48, 0x83, 0xec, 0x20,                                     // sub rsp, 0x20
        0x48, 0xb8,                                                 // mov rax, imm64
    };
    std::memcpy(p, prolog, sizeof prolog); p += sizeof prolog;
    const void* fn = reinterpret_cast<const void*>(&allocate_slot);
    std::memcpy(p, &fn, 8); p += 8;
    static const unsigned char epilog[] = {
        0xff, 0xd0,                                                 // call rax
        0x48, 0x83, 0xc4, 0x20,                                     // add rsp, 0x20
        0x41, 0x5b, 0x41, 0x5a, 0x41, 0x59, 0x41, 0x58, 0x5a, 0x59, // pop r11..rcx
        0x89, 0xc6,                                                 // mov esi, eax
        0x85, 0xf6,                                                 // test esi, esi
        0x79, 0x05,                                                 // jns +5 (skip fail jmp)
    };
    std::memcpy(p, epilog, sizeof epilog); p += sizeof epilog;
    if (!emit_jmp(p, g + CREATE_FAIL_RVA) || !emit_jmp(p, g + CREATE_FOUND_RVA)) {
        VirtualFree(stub, 0, MEM_RELEASE);
        AetherfallPluginDialogsDiagnostics[0] = 3;
        return false;
    }

    DWORD prior = 0, old = 0, unused = 0;
    if (!VirtualProtect(stub, 0x10000, PAGE_EXECUTE_READ, &prior)) {
        VirtualFree(stub, 0, MEM_RELEASE);
        AetherfallPluginDialogsDiagnostics[0] = 3;
        return false;
    }
    FlushInstructionCache(GetCurrentProcess(), stub, size_t(p - stub));

    const intptr_t entry_disp = reinterpret_cast<intptr_t>(stub) - reinterpret_cast<intptr_t>(site + 5);
    if (entry_disp < INT32_MIN || entry_disp > INT32_MAX) {
        VirtualFree(stub, 0, MEM_RELEASE);
        AetherfallPluginDialogsDiagnostics[0] = 3;
        return false;
    }
    if (!VirtualProtect(site, sizeof EXPECTED_CREATE_LOOP, PAGE_EXECUTE_READWRITE, &old)) {
        VirtualFree(stub, 0, MEM_RELEASE);
        AetherfallPluginDialogsDiagnostics[0] = 3;
        return false;
    }
    const int32_t d32 = int32_t(entry_disp);
    site[0] = 0xe9;
    std::memcpy(site + 1, &d32, 4);
    std::memset(site + 5, 0x90, sizeof EXPECTED_CREATE_LOOP - 5);
    VirtualProtect(site, sizeof EXPECTED_CREATE_LOOP, old, &unused);
    FlushInstructionCache(GetCurrentProcess(), site, sizeof EXPECTED_CREATE_LOOP);

    installed = true;
    AetherfallPluginDialogsDiagnostics[0] = 1;
    return true;
}

using DestroyCleanupFn = void(*)(int slot, const char* name);
DestroyCleanupFn cleanup_fn = nullptr;
std::atomic<DWORD> ui_thread_id{0};
std::atomic<bool> in_destroy{false};
int teardown_abi_state = 0; // 0 unchecked, 1 ok, -1 mismatch

struct PendingDestroy {
    std::string name;
    uintptr_t unload_epoch = 0;
};
std::mutex destroy_mutex;
std::vector<PendingDestroy> pending_destroys;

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
    for (int id = EXTRA_FIRST; id <= EXTRA_LAST; ++id) if (table[id]) ++used;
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
    return scan(BASE_FIRST, BASE_LAST) || scan(EXTRA_FIRST, EXTRA_LAST);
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

// Strict 5-step UI-thread teardown for one AddonDialog (0x206..0x221).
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

bool queue_destroy(const char* name) {
    if (!is_valid_dialog_name(name) || is_protected_dialog(name)) return false;
    auto* g = game();
    if (!g || !teardown_abi_ok(g)) return false;
    int slot = -1;
    Ptr ui_dlg = nullptr;
    if (!find_dialog_slot(name, slot, ui_dlg)) return false;
    const DWORD ui_tid = ui_thread_id.load(std::memory_order_acquire);
    if (ui_tid != 0 && GetCurrentThreadId() == ui_tid) {
        if (addon_lifecycle::try_acquire_destroy_lock()) {
            struct ExecGuard { ~ExecGuard() { addon_lifecycle::release_destroy_lock(); } } exec_guard;
            return destroy_dialog_ui_thread(name);
        }
        addon_lifecycle::note_destroy_deferred();
    }
    const uintptr_t epoch = addon_lifecycle::AetherfallAddonLifecycleDiagnostics[2];
    std::lock_guard<std::mutex> lock(destroy_mutex);
    for (const auto& item : pending_destroys) {
        if (item.unload_epoch == epoch && item.name == name) return true;
    }
    if (pending_destroys.size() >= 32) return false;
    pending_destroys.push_back(PendingDestroy{std::string(name), epoch});
    return true;
}

void flush_pending_destroys() {
    note_ui_thread();
    {
        std::lock_guard<std::mutex> lock(destroy_mutex);
        if (pending_destroys.empty()) return;
    }
    // Never block the UI thread if WorkerDispatch holds dialogs_exec_lock shared;
    // keep requests queued and retry cleanly on the next AetherfallCodexTick().
    if (!addon_lifecycle::try_acquire_destroy_lock()) {
        addon_lifecycle::note_destroy_deferred();
        return;
    }
    struct ExecGuard { ~ExecGuard() { addon_lifecycle::release_destroy_lock(); } } exec_guard;
    std::vector<PendingDestroy> batch;
    {
        std::lock_guard<std::mutex> lock(destroy_mutex);
        if (pending_destroys.empty()) return;
        batch.swap(pending_destroys);
    }
    const uintptr_t epoch = addon_lifecycle::AetherfallAddonLifecycleDiagnostics[2];
    for (const auto& item : batch) {
        if (item.unload_epoch != epoch) continue; // Drop stale requests across logout/ReloadUI.
        destroy_dialog_ui_thread(item.name.c_str());
    }
}

#endif // PLUGIN_DIALOGS_LOGIC_ONLY
} // namespace plugin_dialogs
