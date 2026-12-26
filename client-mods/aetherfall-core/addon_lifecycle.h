// Guards Game.dll's addon runtime lifecycle against five proven defects that broke
// modded game windows (/journey, /privatewarehouse, /companions, /wardrobe,
// /seasonpass, /afui, /codex, /privatecashshop) across relogs, map teleports, and
// event bursts (included by aetherfall_core.cpp):
//
//   1. Permanent event-queue deadlock (0x621f5d / 0x6237bb / 0x626c4c):
//      PushEvent (0x621f30) capped addon->event_queue at 200 (0xc8) and dropped
//      further events WITHOUT calling SetEvent(hEvent). AddonTick (0x626ba0)
//      restarted an exited WorkerLoop without calling SetEvent(hEvent), and
//      WorkerLoop (0x623790) blocked on WaitForSingleObject(hEvent, INFINITE)
//      before checking event_queue.size(). Once queue_size reached 201 after any
//      restart/error, WorkerLoop slept forever while every slash command was
//      dropped silently. Fix: raise cap 200 -> 4096 (0x1000), wake hEvent on
//      worker restart or sustained non-empty queue in AddonTick, and wake hEvent
//      if CHAT_COMMAND -> PushEvent ever drops.
//   2. Relog state leak in AddonUnload (0x627030):
//      AddonUnload cleared active_addons (0x137e218), destroyed dialogs, and
//      closed lua_State*, but omitted UnregisterAllEvents (0x628a50, only called
//      in Addon::~Addon 0x6219dc), ClearTimers (0x622310), and draining stale
//      ui_call_queue (0x137e240..0x137e288, only drained in Cleanup 0x626805).
//      Because BroadcastEvent has no GameState check and AddonTick iterates
//      permanent all_addons (0x137e1e8), Lobby events spawned a zombie WorkerLoop
//      while addon->L == NULL and Login 2 GameState 0xb fired stale timers/UI
//      calls before AddonInit. Fix: hook 0x6270d9 (UnregisterAllEvents ->
//      StopWorker -> ClearTimers) and 0x62713e (DestroyAddonWidgets -> drain
//      ui_call_queue), and gate AddonTick spawn (0x626c18) + TimerPusher
//      (0x626c6f) on addon->L != NULL.
//   3. Unlocked live lua_State* corruption on Teleport / Instance (0x626e1d):
//      Map teleport (0x182184 -> 0x12ed0(0) -> 0x57a930) keeps addons loaded,
//      yet EnterWorldComplete (0x1761c0 -> 0x17629e) calls AddonInit (0x626dc0)
//      on GameState 0xf/0x17. At 0x626e24, when addon->L != NULL, AddonInit
//      jumped to 0x626f1d and ran RegisterLuaLib (0x5f8ac0) 7x on the live
//      lua_State* from the UI thread with zero lock while WorkerLoop ran Lua,
//      then re-pushed all 128 TOC reload events (0x621d70). Fix: redirect
//      0x626e24 jne -> skip cleanly to 0x626f9d (next addon).
//   4. Premature StopWorker TerminateThread (0x622221):
//      StopWorker waited only 200 ms (0xc8) before TerminateThread(hThread, 0),
//      risking abandoned critical sections during logout saves. Fix: raise
//      timeout 200 ms -> 3000 ms (0xbb8).
//   5. Silent AddonLog (0x629300) & dropped CHAT_COMMAND return codes (0x62837a):
//      Capture AddonLog errors and real CHAT_COMMAND -> PushEvent return status
//      for Mods/AetherfallUI/afui-start-diag.cfg with zero per-frame disk I/O.
#pragma once

namespace addon_lifecycle {

namespace logic {

constexpr uint32_t EVENT_QUEUE_STOCK_CAP = 0xc8;      // 200
constexpr uint32_t EVENT_QUEUE_NEW_CAP   = 0x1000;    // 4096
constexpr uint32_t STOP_WORKER_STOCK_MS  = 0xc8;      // 200 ms
constexpr uint32_t STOP_WORKER_NEW_MS    = 0xbb8;     // 3000 ms

constexpr size_t RVA_PUSH_EVENT_CAP      = 0x621f5d;
constexpr size_t RVA_STOP_WORKER_WAIT    = 0x622219;
constexpr size_t RVA_ADDON_INIT_CHECK    = 0x626e1d;
constexpr size_t RVA_ADDON_INIT_NEXT     = 0x626f9d;
constexpr size_t RVA_UNLOAD_STOP_CALL    = 0x6270d9;
constexpr size_t RVA_UNLOAD_DESTROY_CALL = 0x62713e;
constexpr size_t RVA_TICK_SPAWN_CHECK    = 0x626c18;
constexpr size_t RVA_TICK_SPAWN_CONT     = 0x626c1e;
constexpr size_t RVA_TICK_SPAWN_SKIP     = 0x626c6c;
constexpr size_t RVA_TICK_TIMER_CALL     = 0x626c6f;
constexpr size_t RVA_CHAT_PUSH_CALL      = 0x62837a;
constexpr size_t RVA_ADDON_LOG_ENTRY     = 0x629300;
constexpr size_t RVA_ADDON_LOG_RESUME    = 0x62930a;
constexpr size_t RVA_CANCEL_KEY_ENTRY    = 0x4add89;
constexpr size_t RVA_CANCEL_KEY_JE       = 0x4add94;
constexpr size_t RVA_CANCEL_KEY_CLOSE    = 0x4ade03;
constexpr size_t RVA_CANCEL_KEY_CONT     = 0x4ade0a;
constexpr size_t RVA_CANCEL_KEY_RET0     = 0x4ade96;

constexpr size_t RVA_PUSH_EVENT_FN       = 0x621f30;
constexpr size_t RVA_STOP_WORKER_FN      = 0x6220c0;
constexpr size_t RVA_CLEAR_TIMERS_FN     = 0x622310;
constexpr size_t RVA_TIMER_PUSHER_FN     = 0x623c40;
constexpr size_t RVA_DESTROY_WIDGETS_FN  = 0x627390;
constexpr size_t RVA_UNREG_ALL_EVENTS_FN = 0x628a50;

constexpr size_t RVA_GAME_STATE          = 0x1312fd0;
constexpr size_t RVA_ADDON_MGR           = 0x137e1b0;
constexpr size_t RVA_ALL_ADDONS_HEAD     = 0x137e1e8;
constexpr size_t RVA_ACTIVE_ADDONS_HEAD  = 0x137e218;
constexpr size_t RVA_EVENT_SUBS_SIZE     = 0x137e238;
constexpr size_t RVA_UI_CALL_CS          = 0x137e240;
constexpr size_t RVA_UI_CALL_MAP         = 0x137e270;
constexpr size_t RVA_UI_CALL_MAPSIZE     = 0x137e278;
constexpr size_t RVA_UI_CALL_MYOFF       = 0x137e280;
constexpr size_t RVA_UI_CALL_MYSIZE      = 0x137e288;
constexpr size_t RVA_IAT_STR_DTOR        = 0xb7f9a0;
constexpr size_t RVA_GLOBAL_CRY_FREE     = 0x130b830;

constexpr unsigned char EXPECTED_PUSH_CAP[10] = {
    0x48, 0x81, 0x7d, 0x28, 0xc8, 0x00, 0x00, 0x00, 0x76, 0x5e
};
constexpr unsigned char EXPECTED_STOP_WAIT[13] = {
    0x48, 0x8b, 0x0f, 0x48, 0x85, 0xc9, 0x74, 0x26, 0xba, 0xc8, 0x00, 0x00, 0x00
};
constexpr unsigned char EXPECTED_INIT_CHECK[13] = {
    0x4c, 0x39, 0xae, 0xb0, 0x00, 0x00, 0x00, 0x0f, 0x85, 0xf3, 0x00, 0x00, 0x00
};
constexpr unsigned char EXPECTED_UNLOAD_STOP[5]    = {0xe8, 0xe2, 0xaf, 0xff, 0xff};
constexpr unsigned char EXPECTED_UNLOAD_DESTROY[5] = {0xe8, 0x4d, 0x02, 0x00, 0x00};
constexpr unsigned char EXPECTED_TICK_SPAWN[6]     = {0x48, 0x39, 0x6e, 0x28, 0x74, 0x4e};
constexpr unsigned char EXPECTED_TICK_TIMER[5]     = {0xe8, 0xcc, 0xcf, 0xff, 0xff};
constexpr unsigned char EXPECTED_CHAT_PUSH[5]      = {0xe8, 0xb1, 0x9b, 0xff, 0xff};
constexpr unsigned char EXPECTED_ADDON_LOG[10]     = {
    0x48, 0x81, 0xec, 0x48, 0x08, 0x00, 0x00, 0x48, 0x8b, 0xca
};
// UIDialog::OnCancelKey (0x4add80): checks [rcx+0x358] close_button before RegisterHandleCancelKey list.
constexpr unsigned char EXPECTED_CANCEL_ENTRY[17]  = {
    0x48, 0x83, 0xb9, 0x58, 0x03, 0x00, 0x00, 0x00,
    0x48, 0x8b, 0xd9,
    0x0f, 0x84, 0xfc, 0x00, 0x00, 0x00
};
constexpr unsigned char EXPECTED_CANCEL_CLOSE[10]  = {
    0x48, 0x8b, 0x8b, 0x58, 0x03, 0x00, 0x00,
    0x48, 0x8b, 0x11
};

struct WakeTracker {
    uintptr_t last_thread = 0;
    uint32_t stalled_ticks = 0;
};

// Decides whether AddonTick should call SetEvent(addon->hEvent).
// Wakes immediately when a fresh worker thread handle appears with queued work
// (fixing Game.dll's AddonTick restart without SetEvent) or whenever queued work
// persists across >= 2 consecutive frames (breaking any missed-signal sleep).
inline bool should_wake_worker(WakeTracker& tr, bool lua_live, size_t queue_size, uintptr_t thread_handle) {
    if (!lua_live || queue_size == 0 || !thread_handle) {
        tr.last_thread = thread_handle;
        tr.stalled_ticks = 0;
        return false;
    }
    if (tr.last_thread != thread_handle) {
        tr.last_thread = thread_handle;
        tr.stalled_ticks = 0;
        return true;
    }
    ++tr.stalled_ticks;
    if (tr.stalled_ticks >= 2) {
        tr.stalled_ticks = 0;
        return true;
    }
    return false;
}

inline void sanitize_log_message(const char* src, size_t max_in, char* dst, size_t dst_cap) {
    if (!dst || dst_cap == 0) return;
    if (!src || max_in == 0) {
        dst[0] = 0;
        return;
    }
    size_t out = 0;
    bool prev_space = false;
    for (size_t i = 0; i < max_in && src[i] && out + 1 < dst_cap; ++i) {
        unsigned char c = static_cast<unsigned char>(src[i]);
        if (c == '\r' || c == '\n' || c == '\t') {
            if (out > 0 && !prev_space) {
                dst[out++] = ' ';
                prev_space = true;
            }
            continue;
        }
        if (c < 0x20 || c == 0x7f) continue;
        dst[out++] = static_cast<char>(c);
        prev_space = (c == ' ');
    }
    while (out > 0 && dst[out - 1] == ' ') --out;
    dst[out] = 0;
}

} // namespace logic

#ifndef ADDON_LIFECYCLE_LOGIC_ONLY

// [0] 0 untried, 1 installed, 2 byte-signature mismatch, 3 alloc/protect failed
// [1] AddonInit live-Lua re-init skips (teleport/instance race avoided)
// [2] AddonUnload StopWorker hooks executed
// [3] UnregisterAllEvents calls on unload
// [4] ClearTimers calls on unload
// [5] Stale ui_call_queue items drained on unload
// [6] WorkerLoop wakeups issued (SetEvent on restart / stalled queue)
// [7] AddonLog (0x629300) error count observed
extern "C" __declspec(dllexport) volatile uintptr_t AetherfallAddonLifecycleDiagnostics[8] = {
    0, 0, 0, 0, 0, 0, 0, 0
};

std::atomic<int> last_chat_push_rc{-1};
std::atomic<uint64_t> chat_push_drops{0};
std::atomic_flag err_lock = ATOMIC_FLAG_INIT;
char last_err_buf[160]{};

struct TrackedAddon {
    Ptr addon = nullptr;
    logic::WakeTracker wake{};
};
TrackedAddon wake_slots[8]{};

logic::WakeTracker& tracker_for(Ptr addon) {
    for (auto& s : wake_slots) {
        if (s.addon == addon) return s.wake;
    }
    for (auto& s : wake_slots) {
        if (!s.addon) {
            s.addon = addon;
            s.wake = logic::WakeTracker{};
            return s.wake;
        }
    }
    wake_slots[0].addon = addon;
    wake_slots[0].wake = logic::WakeTracker{};
    return wake_slots[0].wake;
}

void copy_last_error(char* out, size_t cap) {
    if (!out || cap == 0) return;
    while (err_lock.test_and_set(std::memory_order_acquire)) {}
    const size_t n = std::strlen(last_err_buf);
    const size_t copy = n < cap - 1 ? n : cap - 1;
    if (copy) std::memcpy(out, last_err_buf, copy);
    out[copy] = 0;
    err_lock.clear(std::memory_order_release);
}

void __cdecl on_addon_log(Ptr, const char* msg) {
    InterlockedIncrement64(reinterpret_cast<volatile LONG64*>(&AetherfallAddonLifecycleDiagnostics[7]));
    if (!msg || !readable(msg, 1)) return;
    char tmp[sizeof last_err_buf]{};
    size_t max_in = 0;
    while (max_in < sizeof tmp - 1 && readable(msg + max_in, 1) && msg[max_in]) ++max_in;
    logic::sanitize_log_message(msg, max_in, tmp, sizeof tmp);
    if (!tmp[0]) return;
    while (err_lock.test_and_set(std::memory_order_acquire)) {}
    std::memcpy(last_err_buf, tmp, sizeof last_err_buf);
    err_lock.clear(std::memory_order_release);
}

const char* addon_name_cstr(Ptr addon) {
    if (!addon || !readable(addon, 0xe8)) return nullptr;
    const size_t cap = field<size_t>(addon, 0xe0);
    const char* name = cap >= 0x10 ? field<const char*>(addon, 0xc8)
                                   : reinterpret_cast<const char*>(addon) + 0xc8;
    if (!name || !readable(name, 1) || !name[0]) return nullptr;
    return name;
}

// Replaces 0x6270d9 (call StopWorker) inside AddonUnload (UI main thread):
// 1. StopWorker (now with 3000 ms timeout) stops WorkerLoop and drains event_queue.
// 2. UnregisterAllEvents after StopWorker is race-free against both WorkerLoop and
//    main-thread BroadcastEvent, preventing Lobby events from filling event_queue.
// 3. ClearTimers removes any timers armed before worker exit.
void __cdecl on_unload_stop_addon(Ptr addon) {
    auto* g = game();
    if (g && addon) {
        native<void(*)(Ptr)>(logic::RVA_STOP_WORKER_FN)(addon);
        ++AetherfallAddonLifecycleDiagnostics[2];
    }
    const char* name = addon_name_cstr(addon);
    if (g && name) {
        native<int(*)(Ptr, const char*)>(logic::RVA_UNREG_ALL_EVENTS_FN)(g + logic::RVA_ADDON_MGR, name);
        ++AetherfallAddonLifecycleDiagnostics[3];
    }
    if (g && addon) {
        native<void(*)(Ptr)>(logic::RVA_CLEAR_TIMERS_FN)(addon);
        ++AetherfallAddonLifecycleDiagnostics[4];
        auto& tr = tracker_for(addon);
        tr.last_thread = 0;
        tr.stalled_ticks = 0;
    }
}

// Mirrors AddonManager::Cleanup (Game.dll + 0x6267f2..0x6268d3) to drain stale
// Login-1 UI calls after DestroyAddonWidgets during AddonUnload.
size_t drain_stale_ui_calls() {
    auto* g = game();
    if (!g) return 0;
    if (!readable(g + logic::RVA_UI_CALL_CS, 0x50)) return 0;
    using FreeFn = void(__cdecl*)(Ptr);
    using StrDtorFn = void(__fastcall*)(Ptr);
    FreeFn cry_free = readable(g + logic::RVA_GLOBAL_CRY_FREE, sizeof(Ptr))
        ? global<FreeFn>(logic::RVA_GLOBAL_CRY_FREE) : nullptr;
    StrDtorFn str_dtor = readable(g + logic::RVA_IAT_STR_DTOR, sizeof(Ptr))
        ? global<StrDtorFn>(logic::RVA_IAT_STR_DTOR) : nullptr;
    if (!cry_free || !str_dtor) return 0;

    auto* cs = reinterpret_cast<CRITICAL_SECTION*>(g + logic::RVA_UI_CALL_CS);
    EnterCriticalSection(cs);
    size_t drained = 0;
    size_t& mysize = global<size_t>(logic::RVA_UI_CALL_MYSIZE);
    size_t& myoff = global<size_t>(logic::RVA_UI_CALL_MYOFF);
    const size_t mapsize = global<size_t>(logic::RVA_UI_CALL_MAPSIZE);
    Ptr* map = global<Ptr*>(logic::RVA_UI_CALL_MAP);
    while (mysize > 0) {
        if (!map || !mapsize) {
            mysize = 0;
            myoff = 0;
            break;
        }
        if (myoff >= mapsize) myoff %= mapsize;
        if (!readable(map + myoff, sizeof(Ptr))) {
            mysize = 0;
            myoff = 0;
            break;
        }
        Ptr item = map[myoff];
        if (item && readable(item, 0x48)) {
            Ptr nums = field<Ptr>(item, 0x30);
            if (nums) cry_free(nums);
            field<Ptr>(item, 0x30) = nullptr;
            field<Ptr>(item, 0x38) = nullptr;
            field<Ptr>(item, 0x40) = nullptr;

            auto* s_beg = field<unsigned char*>(item, 0x10);
            if (s_beg) {
                auto* s_end = field<unsigned char*>(item, 0x18);
                for (auto* p = s_beg; p < s_end; p += 0x28) {
                    str_dtor(p);
                }
                cry_free(s_beg);
            }
            field<Ptr>(item, 0x10) = nullptr;
            field<Ptr>(item, 0x18) = nullptr;
            field<Ptr>(item, 0x20) = nullptr;
        }
        ++myoff;
        if (myoff >= mapsize) myoff = 0;
        --mysize;
        ++drained;
    }
    if (mysize == 0) myoff = 0;
    LeaveCriticalSection(cs);
    return drained;
}

// Replaces 0x62713e (call DestroyAddonWidgets) inside AddonUnload.
void __cdecl on_unload_destroy_widgets(Ptr mgr) {
    native<void(*)(Ptr)>(logic::RVA_DESTROY_WIDGETS_FN)(mgr);
    const size_t drained = drain_stale_ui_calls();
    if (drained) {
        AetherfallAddonLifecycleDiagnostics[5] += drained;
    }
}

// Replaces 0x626c6f (call TimerPusher) inside AddonTick:
// 1. Skip TimerPusher when addon->L == NULL (unloaded / Lobby / pre-AddonInit 0xb).
// 2. Wake addon->hEvent immediately when a restarted WorkerLoop or stalled queue
//    has pending events, breaking Game.dll's 0x6237bb infinite-sleep deadlock.
int __cdecl on_addon_timer_tick(Ptr addon) {
    if (!addon || !readable(addon, 0xb8)) return 0;
    const bool lua_live = field<Ptr>(addon, 0xb0) != nullptr;
    if (!lua_live) {
        auto& tr = tracker_for(addon);
        tr.last_thread = 0;
        tr.stalled_ticks = 0;
        return 0;
    }
    const int rc = native<int(*)(Ptr)>(logic::RVA_TIMER_PUSHER_FN)(addon);
    const size_t q_sz = field<size_t>(addon, 0x28);
    const uintptr_t h_thr = reinterpret_cast<uintptr_t>(field<Ptr>(addon, 0));
    HANDLE h_ev = field<HANDLE>(addon, 0x58);
    if (h_ev && logic::should_wake_worker(tracker_for(addon), true, q_sz, h_thr)) {
        SetEvent(h_ev);
        ++AetherfallAddonLifecycleDiagnostics[6];
    }
    return rc;
}

// Replaces 0x62837a (call PushEvent) inside CHAT_COMMAND (0x628270).
int __cdecl on_chat_push_event(Ptr addon, Ptr evt) {
    const int rc = native<int(*)(Ptr, Ptr)>(logic::RVA_PUSH_EVENT_FN)(addon, evt);
    last_chat_push_rc.store(rc, std::memory_order_release);
    if (!rc) {
        chat_push_drops.fetch_add(1, std::memory_order_relaxed);
        if (addon && readable(addon, 0x60)) {
            if (HANDLE h_ev = field<HANDLE>(addon, 0x58)) {
                SetEvent(h_ev);
                ++AetherfallAddonLifecycleDiagnostics[6];
            }
        }
    }
    return rc;
}

struct Snapshot {
    int gstate = -1;
    int active_addons = 0;
    int lua_ok = -1;
    uint64_t q_sz = 0;
    uint64_t tmr_sz = 0;
    uint64_t dlgs = 0;
    uint32_t thr_exit = 0;
    uint64_t ui_q = 0;
    uint64_t ev_subs = 0;
    int chat_push = -1;
    uint64_t push_drops = 0;
    char addon_name[32]{};
    char last_err[160]{};
};

inline bool is_relic_calc_name(const char* name) {
    static constexpr char target[] = "reliccalc";
    if (!name || !name[0]) return false;
    for (size_t i = 0; i < sizeof(target) - 1; ++i) {
        if (!name[i] || slash_names::lower(name[i]) != target[i]) return false;
    }
    return name[sizeof(target) - 1] == 0;
}

Snapshot capture_snapshot() {
    Snapshot s{};
    s.chat_push = last_chat_push_rc.load(std::memory_order_acquire);
    s.push_drops = chat_push_drops.load(std::memory_order_relaxed);
    copy_last_error(s.last_err, sizeof s.last_err);
    auto* g = game();
    if (!g) return s;
    if (readable(g + logic::RVA_GAME_STATE, sizeof(int))) {
        s.gstate = global<int>(logic::RVA_GAME_STATE);
    }
    if (readable(g + logic::RVA_UI_CALL_MYSIZE, sizeof(uint64_t))) {
        s.ui_q = global<uint64_t>(logic::RVA_UI_CALL_MYSIZE);
    }
    if (readable(g + logic::RVA_EVENT_SUBS_SIZE, sizeof(uint64_t))) {
        s.ev_subs = global<uint64_t>(logic::RVA_EVENT_SUBS_SIZE);
    }
    const slash_names::List* list = slash_names::current.load(std::memory_order_acquire);
    Ptr chosen = nullptr;
    int best_score = 0;
    auto consider = [&](Ptr addon) {
        if (!addon) return;
        const char* name = addon_name_of(addon);
        const Ptr lua = addon_lua_of(addon);
        bool has_dlgs = false;
        if (readable(addon, 0x118)) {
            const uintptr_t d_beg = reinterpret_cast<uintptr_t>(field<Ptr>(addon, 0x108));
            const uintptr_t d_end = reinterpret_cast<uintptr_t>(field<Ptr>(addon, 0x110));
            has_dlgs = d_end > d_beg && (d_end - d_beg) <= 0x10000;
        }
        int score = 1;
        if (list && (list->owner_L || !list->owner_name.empty()) && slash_names::matches_owner(*list, lua, name)) {
            score = 4;
        } else if (is_relic_calc_name(name)) {
            score = 3;
        } else if (addon_has_toc(addon) || has_dlgs) {
            score = 2;
        }
        if (score > best_score) {
            best_score = score;
            chosen = addon;
        }
    };
    walk_addon_map(logic::RVA_ACTIVE_ADDONS_HEAD, [&](Ptr addon) -> bool {
        ++s.active_addons;
        consider(addon);
        return true;
    }, 64);
    if (!chosen) {
        walk_addon_map(logic::RVA_ALL_ADDONS_HEAD, [&](Ptr addon) -> bool {
            consider(addon);
            return true;
        }, 64);
    }
    if (chosen) {
        if (const char* name = addon_name_of(chosen)) {
            const size_t n = std::strlen(name);
            const size_t copy = n < sizeof(s.addon_name) - 1 ? n : sizeof(s.addon_name) - 1;
            if (copy) std::memcpy(s.addon_name, name, copy);
            s.addon_name[copy] = 0;
        }
    }
    if (chosen && readable(chosen, 0x118)) {
        s.lua_ok = field<Ptr>(chosen, 0xb0) ? 1 : 0;
        s.q_sz = field<uint64_t>(chosen, 0x28);
        s.tmr_sz = field<uint64_t>(chosen, 0x80);
        const uintptr_t d_beg = reinterpret_cast<uintptr_t>(field<Ptr>(chosen, 0x108));
        const uintptr_t d_end = reinterpret_cast<uintptr_t>(field<Ptr>(chosen, 0x110));
        if (d_end >= d_beg && (d_end - d_beg) <= 0x10000) {
            s.dlgs = (d_end - d_beg) / 8;
        }
        HANDLE h_thr = field<HANDLE>(chosen, 0);
        if (h_thr) {
            DWORD code = 0;
            s.thr_exit = GetExitCodeThread(h_thr, &code) ? uint32_t(code) : 0xffffffffu;
        }
    }
    return s;
}

unsigned char* alloc_near_block(unsigned char* base) {
    const uintptr_t center = reinterpret_cast<uintptr_t>(base);
    const uintptr_t lo = center > 0x60000000 ? center - 0x60000000 : 0x10000;
    const uintptr_t hi = center + 0x60000000;
    for (uintptr_t cursor = lo; cursor < hi;) {
        MEMORY_BASIC_INFORMATION mbi{};
        if (!VirtualQuery(reinterpret_cast<void*>(cursor), &mbi, sizeof mbi)) break;
        const uintptr_t begin = (reinterpret_cast<uintptr_t>(mbi.BaseAddress) + 0xffff) & ~uintptr_t(0xffff);
        const uintptr_t end = reinterpret_cast<uintptr_t>(mbi.BaseAddress) + mbi.RegionSize;
        if (mbi.State == MEM_FREE && begin < end && end - begin >= 0x10000) {
            if (auto* p = static_cast<unsigned char*>(
                    VirtualAlloc(reinterpret_cast<void*>(begin), 0x10000, MEM_RESERVE | MEM_COMMIT, PAGE_READWRITE))) {
                return p;
            }
        }
        if (end <= cursor) break;
        cursor = end;
    }
    return nullptr;
}

bool emit_rel32(unsigned char*& p, unsigned char opcode, const unsigned char* target) {
    const intptr_t d = reinterpret_cast<intptr_t>(target) - reinterpret_cast<intptr_t>(p + 5);
    if (d < INT32_MIN || d > INT32_MAX) return false;
    const int32_t d32 = int32_t(d);
    *p++ = opcode;
    std::memcpy(p, &d32, 4);
    p += 4;
    return true;
}

bool emit_jcc32(unsigned char*& p, unsigned char op2, const unsigned char* target) {
    const intptr_t d = reinterpret_cast<intptr_t>(target) - reinterpret_cast<intptr_t>(p + 6);
    if (d < INT32_MIN || d > INT32_MAX) return false;
    const int32_t d32 = int32_t(d);
    *p++ = 0x0f;
    *p++ = op2;
    std::memcpy(p, &d32, 4);
    p += 4;
    return true;
}

void emit_abs_jmp(unsigned char*& p, const void* fn) {
    p[0] = 0xff; p[1] = 0x25;
    std::memset(p + 2, 0, 4);
    std::memcpy(p + 6, &fn, 8);
    p += 14;
}

bool installed = false;

bool install() {
    if (installed) return true;
    auto* g = game();
    if (!g) return false;

    auto verify = [&](size_t rva, const unsigned char* expected, size_t n) {
        return readable(g + rva, n) && std::memcmp(g + rva, expected, n) == 0;
    };
    if (!verify(logic::RVA_PUSH_EVENT_CAP,      logic::EXPECTED_PUSH_CAP,      sizeof logic::EXPECTED_PUSH_CAP)
        || !verify(logic::RVA_STOP_WORKER_WAIT, logic::EXPECTED_STOP_WAIT,     sizeof logic::EXPECTED_STOP_WAIT)
        || !verify(logic::RVA_ADDON_INIT_CHECK, logic::EXPECTED_INIT_CHECK,    sizeof logic::EXPECTED_INIT_CHECK)
        || !verify(logic::RVA_UNLOAD_STOP_CALL, logic::EXPECTED_UNLOAD_STOP,   sizeof logic::EXPECTED_UNLOAD_STOP)
        || !verify(logic::RVA_UNLOAD_DESTROY_CALL, logic::EXPECTED_UNLOAD_DESTROY, sizeof logic::EXPECTED_UNLOAD_DESTROY)
        || !verify(logic::RVA_TICK_SPAWN_CHECK, logic::EXPECTED_TICK_SPAWN,    sizeof logic::EXPECTED_TICK_SPAWN)
        || !verify(logic::RVA_TICK_TIMER_CALL,  logic::EXPECTED_TICK_TIMER,    sizeof logic::EXPECTED_TICK_TIMER)
        || !verify(logic::RVA_CHAT_PUSH_CALL,   logic::EXPECTED_CHAT_PUSH,     sizeof logic::EXPECTED_CHAT_PUSH)
        || !verify(logic::RVA_ADDON_LOG_ENTRY,  logic::EXPECTED_ADDON_LOG,     sizeof logic::EXPECTED_ADDON_LOG)
        || !verify(logic::RVA_CANCEL_KEY_ENTRY, logic::EXPECTED_CANCEL_ENTRY,  sizeof logic::EXPECTED_CANCEL_ENTRY)
        || !verify(logic::RVA_CANCEL_KEY_CLOSE, logic::EXPECTED_CANCEL_CLOSE,  sizeof logic::EXPECTED_CANCEL_CLOSE)) {
        AetherfallAddonLifecycleDiagnostics[0] = 2;
        return false;
    }

    unsigned char* block = alloc_near_block(g);
    if (!block) {
        AetherfallAddonLifecycleDiagnostics[0] = 3;
        return false;
    }

    unsigned char* p = block;
    // 1. AddonInit live-Lua skip stub (preserves all GPRs & RSP; 0x626f9d overwrites flags).
    unsigned char* stub_reinit = p;
    {
        *p++ = 0x50;                                         // push rax
        *p++ = 0x48; *p++ = 0xb8;                            // mov rax, &diag[1]
        const void* counter = const_cast<const uintptr_t*>(
            reinterpret_cast<const volatile uintptr_t*>(&AetherfallAddonLifecycleDiagnostics[1]));
        std::memcpy(p, &counter, 8); p += 8;
        *p++ = 0xf0; *p++ = 0x48; *p++ = 0xff; *p++ = 0x00;  // lock inc qword ptr [rax]
        *p++ = 0x58;                                         // pop rax
        if (!emit_rel32(p, 0xe9, g + logic::RVA_ADDON_INIT_NEXT)) {
            VirtualFree(block, 0, MEM_RELEASE);
            AetherfallAddonLifecycleDiagnostics[0] = 3;
            return false;
        }
    }

    // 2. AddonTick unloaded-addon worker-spawn guard (rbp == 0 at 0x626bf0).
    p = reinterpret_cast<unsigned char*>((reinterpret_cast<uintptr_t>(p) + 15) & ~uintptr_t(15));
    unsigned char* stub_spawn = p;
    {
        static const unsigned char cmp_lua[] = {0x48, 0x39, 0xae, 0xb0, 0x00, 0x00, 0x00}; // cmp [rsi+0xb0], rbp
        static const unsigned char cmp_q[]   = {0x48, 0x39, 0x6e, 0x28};                   // cmp [rsi+0x28], rbp
        std::memcpy(p, cmp_lua, sizeof cmp_lua); p += sizeof cmp_lua;
        if (!emit_jcc32(p, 0x84, g + logic::RVA_TICK_SPAWN_SKIP)) {
            VirtualFree(block, 0, MEM_RELEASE);
            AetherfallAddonLifecycleDiagnostics[0] = 3;
            return false;
        }
        std::memcpy(p, cmp_q, sizeof cmp_q); p += sizeof cmp_q;
        if (!emit_jcc32(p, 0x84, g + logic::RVA_TICK_SPAWN_SKIP)
            || !emit_rel32(p, 0xe9, g + logic::RVA_TICK_SPAWN_CONT)) {
            VirtualFree(block, 0, MEM_RELEASE);
            AetherfallAddonLifecycleDiagnostics[0] = 3;
            return false;
        }
    }

    // 3. AddonLog (0x629300) non-intrusive error capture trampoline.
    p = reinterpret_cast<unsigned char*>((reinterpret_cast<uintptr_t>(p) + 15) & ~uintptr_t(15));
    unsigned char* stub_log = p;
    {
        static const unsigned char save_regs[] = {
            0x51, 0x52, 0x41, 0x50, 0x41, 0x51, 0x41, 0x52, 0x41, 0x53, // push rcx,rdx,r8..r11
            0x48, 0x83, 0xec, 0x28,                                     // sub rsp, 0x28 (16B aligned)
            0x48, 0xb8,                                                 // mov rax, imm64
        };
        std::memcpy(p, save_regs, sizeof save_regs); p += sizeof save_regs;
        const void* fn = reinterpret_cast<const void*>(&on_addon_log);
        std::memcpy(p, &fn, 8); p += 8;
        static const unsigned char restore_and_orig[] = {
            0xff, 0xd0,                                                 // call rax
            0x48, 0x83, 0xc4, 0x28,                                     // add rsp, 0x28
            0x41, 0x5b, 0x41, 0x5a, 0x41, 0x59, 0x41, 0x58, 0x5a, 0x59, // pop r11..rcx
            0x48, 0x81, 0xec, 0x48, 0x08, 0x00, 0x00,                   // sub rsp, 0x848
            0x48, 0x8b, 0xca,                                           // mov rcx, rdx
        };
        std::memcpy(p, restore_and_orig, sizeof restore_and_orig); p += sizeof restore_and_orig;
        if (!emit_rel32(p, 0xe9, g + logic::RVA_ADDON_LOG_RESUME)) {
            VirtualFree(block, 0, MEM_RELEASE);
            AetherfallAddonLifecycleDiagnostics[0] = 3;
            return false;
        }
    }

    // 3b. UIDialog::OnCancelKey borderless RegisterHandleCancelKey fix:
    //     Only gate on close_button != NULL after the cancel-key list misses (0x4ade03).
    p = reinterpret_cast<unsigned char*>((reinterpret_cast<uintptr_t>(p) + 15) & ~uintptr_t(15));
    unsigned char* stub_cancel_close = p;
    {
        static const unsigned char load_and_test[] = {
            0x48, 0x8b, 0x8b, 0x58, 0x03, 0x00, 0x00, // mov rcx, [rbx+0x358]
            0x48, 0x85, 0xc9,                         // test rcx, rcx
        };
        std::memcpy(p, load_and_test, sizeof load_and_test); p += sizeof load_and_test;
        if (!emit_jcc32(p, 0x84, g + logic::RVA_CANCEL_KEY_RET0)
            || !emit_rel32(p, 0xe9, g + logic::RVA_CANCEL_KEY_CONT)) {
            VirtualFree(block, 0, MEM_RELEASE);
            AetherfallAddonLifecycleDiagnostics[0] = 3;
            return false;
        }
    }

    // 4. Four 14-byte call relays.
    auto make_relay = [&](const void* fn) -> unsigned char* {
        p = reinterpret_cast<unsigned char*>((reinterpret_cast<uintptr_t>(p) + 15) & ~uintptr_t(15));
        unsigned char* r = p;
        emit_abs_jmp(p, fn);
        return r;
    };
    unsigned char* relay_unload_stop    = make_relay(reinterpret_cast<const void*>(&on_unload_stop_addon));
    unsigned char* relay_unload_destroy = make_relay(reinterpret_cast<const void*>(&on_unload_destroy_widgets));
    unsigned char* relay_tick_timer     = make_relay(reinterpret_cast<const void*>(&on_addon_timer_tick));
    unsigned char* relay_chat_push      = make_relay(reinterpret_cast<const void*>(&on_chat_push_event));

    // Precompute all relative displacements and verify 32-bit range before touching Game.dll.
    auto calc_disp = [](const unsigned char* next_ip, const unsigned char* target, int32_t& out) -> bool {
        const intptr_t d = reinterpret_cast<intptr_t>(target) - reinterpret_cast<intptr_t>(next_ip);
        if (d < INT32_MIN || d > INT32_MAX) return false;
        out = int32_t(d);
        return true;
    };
    int32_t d_reinit = 0, d_spawn = 0, d_log = 0, d_cancel = 0, d_ustop = 0, d_udestroy = 0, d_timer = 0, d_chat = 0;
    if (!calc_disp(g + logic::RVA_ADDON_INIT_CHECK + 13,  stub_reinit,          d_reinit)
        || !calc_disp(g + logic::RVA_TICK_SPAWN_CHECK + 5, stub_spawn,          d_spawn)
        || !calc_disp(g + logic::RVA_ADDON_LOG_ENTRY + 5,  stub_log,            d_log)
        || !calc_disp(g + logic::RVA_CANCEL_KEY_CLOSE + 5, stub_cancel_close,   d_cancel)
        || !calc_disp(g + logic::RVA_UNLOAD_STOP_CALL + 5, relay_unload_stop,   d_ustop)
        || !calc_disp(g + logic::RVA_UNLOAD_DESTROY_CALL + 5, relay_unload_destroy, d_udestroy)
        || !calc_disp(g + logic::RVA_TICK_TIMER_CALL + 5,  relay_tick_timer,    d_timer)
        || !calc_disp(g + logic::RVA_CHAT_PUSH_CALL + 5,   relay_chat_push,     d_chat)) {
        VirtualFree(block, 0, MEM_RELEASE);
        AetherfallAddonLifecycleDiagnostics[0] = 3;
        return false;
    }

    DWORD prior = 0;
    if (!VirtualProtect(block, 0x10000, PAGE_EXECUTE_READ, &prior)) {
        VirtualFree(block, 0, MEM_RELEASE);
        AetherfallAddonLifecycleDiagnostics[0] = 3;
        return false;
    }
    FlushInstructionCache(GetCurrentProcess(), block, size_t(p - block));

    // Preflight VirtualProtect on every page touched by our 9 sites.
    struct PatchSpan { size_t rva, len; };
    static constexpr PatchSpan spans[] = {
        {logic::RVA_PUSH_EVENT_CAP + 4,      4},
        {logic::RVA_STOP_WORKER_WAIT + 9,    4},
        {logic::RVA_ADDON_INIT_CHECK + 9,    4},
        {logic::RVA_UNLOAD_STOP_CALL,        5},
        {logic::RVA_UNLOAD_DESTROY_CALL,     5},
        {logic::RVA_TICK_SPAWN_CHECK,        6},
        {logic::RVA_TICK_TIMER_CALL,         5},
        {logic::RVA_CHAT_PUSH_CALL,          5},
        {logic::RVA_ADDON_LOG_ENTRY,        10},
        {logic::RVA_CANCEL_KEY_JE,           6},
        {logic::RVA_CANCEL_KEY_CLOSE,        7},
    };
    constexpr size_t PAGE = 4096;
    uintptr_t pages[24]{};
    DWORD old_prot[24]{};
    size_t page_count = 0;
    DWORD unused = 0;
    for (const auto& sp : spans) {
        const uintptr_t first = reinterpret_cast<uintptr_t>(g + sp.rva) & ~(PAGE - 1);
        const uintptr_t last  = reinterpret_cast<uintptr_t>(g + sp.rva + sp.len - 1) & ~(PAGE - 1);
        for (uintptr_t pg = first; pg <= last; pg += PAGE) {
            if (std::find(pages, pages + page_count, pg) != pages + page_count) continue;
            if (page_count >= std::size(pages)
                || !VirtualProtect(reinterpret_cast<void*>(pg), PAGE, PAGE_EXECUTE_READWRITE, &old_prot[page_count])) {
                for (size_t i = 0; i < page_count; ++i) {
                    VirtualProtect(reinterpret_cast<void*>(pages[i]), PAGE, old_prot[i], &unused);
                }
                VirtualFree(block, 0, MEM_RELEASE);
                AetherfallAddonLifecycleDiagnostics[0] = 3;
                return false;
            }
            pages[page_count++] = pg;
        }
    }

    // Apply all 9 sites atomically while Game.dll is still in startup waiter (pre-world).
    std::memcpy(g + logic::RVA_PUSH_EVENT_CAP + 4, &logic::EVENT_QUEUE_NEW_CAP, 4);
    std::memcpy(g + logic::RVA_STOP_WORKER_WAIT + 9, &logic::STOP_WORKER_NEW_MS, 4);
    std::memcpy(g + logic::RVA_ADDON_INIT_CHECK + 9, &d_reinit, 4);

    auto write_call = [&](size_t rva, int32_t disp) {
        g[rva] = 0xe8;
        std::memcpy(g + rva + 1, &disp, 4);
    };
    write_call(logic::RVA_UNLOAD_STOP_CALL,    d_ustop);
    write_call(logic::RVA_UNLOAD_DESTROY_CALL, d_udestroy);
    write_call(logic::RVA_TICK_TIMER_CALL,     d_timer);
    write_call(logic::RVA_CHAT_PUSH_CALL,      d_chat);

    g[logic::RVA_TICK_SPAWN_CHECK] = 0xe9;
    std::memcpy(g + logic::RVA_TICK_SPAWN_CHECK + 1, &d_spawn, 4);
    g[logic::RVA_TICK_SPAWN_CHECK + 5] = 0x90;

    g[logic::RVA_ADDON_LOG_ENTRY] = 0xe9;
    std::memcpy(g + logic::RVA_ADDON_LOG_ENTRY + 1, &d_log, 4);
    std::memset(g + logic::RVA_ADDON_LOG_ENTRY + 5, 0x90, 5);

    std::memset(g + logic::RVA_CANCEL_KEY_JE, 0x90, 6);
    g[logic::RVA_CANCEL_KEY_CLOSE] = 0xe9;
    std::memcpy(g + logic::RVA_CANCEL_KEY_CLOSE + 1, &d_cancel, 4);
    g[logic::RVA_CANCEL_KEY_CLOSE + 5] = 0x90;
    g[logic::RVA_CANCEL_KEY_CLOSE + 6] = 0x90;

    for (size_t i = 0; i < page_count; ++i) {
        VirtualProtect(reinterpret_cast<void*>(pages[i]), PAGE, old_prot[i], &unused);
        FlushInstructionCache(GetCurrentProcess(), reinterpret_cast<void*>(pages[i]), PAGE);
    }

    installed = true;
    AetherfallAddonLifecycleDiagnostics[0] = 1;
    return true;
}

#endif // ADDON_LIFECYCLE_LOGIC_ONLY
} // namespace addon_lifecycle
