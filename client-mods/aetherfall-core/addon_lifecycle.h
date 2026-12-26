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
//   6. Unlocked cross-thread race on addon->dialogs (+0x108..+0x118) & reload
//      order inversion (Game.dll+0x623BA8, RDI=0xCDCDCDCDCDCDCDCD, 1.3.111+):
//      WorkerLoop unlocks addon+0x30 at 0x62388b before calling WorkerDispatch
//      (0x623980). Default (0x623b75) & evt-0x21 (0x623ad2) loops iterate
//      addon+0x108..+0x110 unlocked while UI-thread LoadXMLWidget (0x622450 ->
//      0x623de0 -> 0x6314e0) reallocates and calls g_CryFree(old_buf) at 0x6316fb
//      BEFORE updating _Myend/_Mylast/_Myfirst (0x63170d..0x631719), and 0x627d00
//      (single-addon reload/unload) calls DestroyAllDialogs (0x623670) at 0x627ee4
//      BEFORE StopWorker (0x6220c0) at 0x627eec. In 1.3.110+, DestroyDialog also
//      unlinks & frees AddonDialog* wrappers on the UI thread.
//      Lock hierarchy (zero AB-BA cycles; ui_call_cs 0x137e240 is held across
//      0x60daf0 -> 0x622450 -> 0x623de0 and acquired by Lua -> 0x629050):
//        - Worker thread (0x623899): dialogs_exec_lock (SRWLOCK shared) ->
//          addon_dialogs_cs (leaf CS, snapshot only) -> release leaf ->
//          Lua / ui_call_cs -> release dialogs_exec_lock.
//        - UI thread (0x623e93, 0x6224f1, 0x622ee0, 0x622fd0, 0x623670, 0x62758d):
//          ui_call_cs -> addon_dialogs_cs (leaf) -> release leaf.
//        - UI thread (plugin_dialogs::flush_pending_destroys, outside ui_call_cs):
//          TryAcquireSRWLockExclusive(dialogs_exec_lock) (non-blocking; defers to
//          next tick if busy) -> addon_dialogs_cs (leaf, unlink only) -> release
//          leaf -> 0x635130 + 0x53d700 -> ReleaseSRWLockExclusive.
//        - Reload swap (0x627ee4 <-> 0x627eec): StopWorker BEFORE DestroyAllDialogs.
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

// 1.3.111 addon->dialogs (+0x108..+0x118) synchronization & reload-order sites.
constexpr size_t RVA_WORKER_DISPATCH_CALL   = 0x623899;
constexpr size_t RVA_WORKER_DISPATCH_FN     = 0x623980;
constexpr size_t RVA_DISPATCH_EVT21_LOOP    = 0x623ad2;
constexpr size_t RVA_DISPATCH_EVT21_CONT    = 0x623b01;
constexpr size_t RVA_DISPATCH_DEFAULT_LOOP  = 0x623b75;
constexpr size_t RVA_DISPATCH_DEFAULT_EPIL  = 0x623c04;
constexpr size_t RVA_COPY_EVENT_ARGS_FN     = 0x188a90;
constexpr size_t RVA_CREATE_DLG_APPEND      = 0x623e93;
constexpr size_t RVA_CREATE_DLG_RET         = 0x623f04;
constexpr size_t RVA_DLG_VEC_INSERT_FN      = 0x6314e0;
constexpr size_t RVA_LOADXML_DUP_SCAN       = 0x6224f1;
constexpr size_t RVA_LOADXML_DUP_FOUND      = 0x622da2;
constexpr size_t RVA_LOADXML_DUP_MISS       = 0x62256f;
constexpr size_t RVA_FIND_DIALOG_ENTRY      = 0x622ee0;
constexpr size_t RVA_FIND_CHILD_DIALOG_FN   = 0x61f2a0;
constexpr size_t RVA_FIND_ACTIVE_DLG_ENTRY  = 0x622fd0;
constexpr size_t RVA_RELOAD_DESTROY_CALL    = 0x627ee4;
constexpr size_t RVA_RELOAD_STOP_CALL       = 0x627eec;
constexpr size_t RVA_DESTROY_ALL_DLGS_ENTRY = 0x623670;
constexpr size_t RVA_DESTROY_ALL_DLGS_CONT  = 0x6236ee;
constexpr size_t RVA_DESTROY_WIDGETS_TAIL   = 0x62758d;
constexpr size_t RVA_DESTROY_WIDGETS_CONT   = 0x6275fd;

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

// 1.3.111 addon->dialogs synchronization & reload-order byte guards.
constexpr unsigned char EXPECTED_WORKER_DISPATCH_CALL[5] = {0xe8, 0xe2, 0x00, 0x00, 0x00};
constexpr unsigned char EXPECTED_DISPATCH_EVT21[47] = {
    0x48, 0x8b, 0x9e, 0x08, 0x01, 0x00, 0x00, 0x48, 0x3b, 0x9e, 0x10, 0x01, 0x00, 0x00,
    0x74, 0x1a, 0x48, 0x8b, 0x0b, 0x48, 0x8b, 0x01, 0xff, 0x50, 0x20, 0x85, 0xc0, 0x74,
    0x12, 0x48, 0x83, 0xc3, 0x08, 0x48, 0x3b, 0x9e, 0x10, 0x01, 0x00, 0x00, 0x75, 0xe6,
    0xbf, 0x01, 0x00, 0x00, 0x00
};
// Stops strictly before 0x623bca (targeted externally by 0x623b59 je 0x623bca).
constexpr unsigned char EXPECTED_DISPATCH_DEFAULT[85] = {
    0x48, 0x8b, 0x9e, 0x08, 0x01, 0x00, 0x00, 0x48, 0x3b, 0x9e, 0x10, 0x01, 0x00, 0x00,
    0x0f, 0x84, 0x76, 0x00, 0x00, 0x00, 0x66, 0x66, 0x90, 0x66, 0x66, 0x66, 0x90, 0x8b,
    0x45, 0x00, 0x48, 0x8b, 0x3b, 0x48, 0x8d, 0x55, 0x08, 0x48, 0x8d, 0x4c, 0x24, 0x38,
    0x89, 0x44, 0x24, 0x30, 0xe8, 0xe8, 0x4e, 0xb6, 0xff, 0x4c, 0x8b, 0x1f, 0x48, 0x8d,
    0x54, 0x24, 0x30, 0x48, 0x8b, 0xcf, 0x41, 0xff, 0x53, 0x30, 0x85, 0xc0, 0x74, 0x0f,
    0x48, 0x83, 0xc3, 0x08, 0x48, 0x3b, 0x9e, 0x10, 0x01, 0x00, 0x00, 0x75, 0xc8, 0xeb,
    0x35
};
constexpr unsigned char EXPECTED_CREATE_DLG_APPEND[109] = {
    0x48, 0x8d, 0x8f, 0x00, 0x01, 0x00, 0x00, 0x48, 0x89, 0x7b, 0x60, 0x48, 0x89, 0x5c,
    0x24, 0x20, 0x4c, 0x8b, 0x41, 0x08, 0x4d, 0x85, 0xc0, 0x75, 0x04, 0x33, 0xd2, 0xeb,
    0x0b, 0x48, 0x8b, 0x51, 0x10, 0x49, 0x2b, 0xd0, 0x48, 0xc1, 0xfa, 0x03, 0x4d, 0x85,
    0xc0, 0x74, 0x27, 0x48, 0x8b, 0x41, 0x18, 0x49, 0x2b, 0xc0, 0x48, 0xc1, 0xf8, 0x03,
    0x48, 0x3b, 0xd0, 0x73, 0x17, 0x48, 0x8b, 0x41, 0x10, 0x48, 0x83, 0xc0, 0x08, 0x48,
    0x89, 0x58, 0xf8, 0x48, 0x89, 0x41, 0x10, 0xb8, 0x01, 0x00, 0x00, 0x00, 0xeb, 0x1d,
    0x48, 0x8b, 0x51, 0x10, 0x4c, 0x8d, 0x4c, 0x24, 0x20, 0x41, 0xb8, 0x01, 0x00, 0x00,
    0x00, 0xe8, 0xe5, 0xd5, 0x00, 0x00, 0xb8, 0x01, 0x00, 0x00, 0x00
};
// Stops strictly before 0x62254f (targeted externally by 0x6224bf je 0x62254f).
constexpr unsigned char EXPECTED_LOADXML_DUP[94] = {
    0x49, 0x8b, 0xbc, 0x24, 0x08, 0x01, 0x00, 0x00, 0x49, 0x3b, 0xbc, 0x24, 0x10, 0x01,
    0x00, 0x00, 0x0f, 0x84, 0x8c, 0x00, 0x00, 0x00, 0x41, 0x80, 0x3e, 0x00, 0x48, 0x8b,
    0x37, 0x74, 0x4f, 0x48, 0x8d, 0x4e, 0x18, 0x49, 0x8b, 0xd6, 0xff, 0x15, 0xc3, 0xd5,
    0x55, 0x00, 0x85, 0xc0, 0x74, 0x35, 0x48, 0x8b, 0x5e, 0x48, 0x48, 0x8d, 0x6e, 0x50,
    0x48, 0x3b, 0x5d, 0x00, 0x74, 0x30, 0x90, 0x48, 0x8b, 0x0b, 0x49, 0x8b, 0xd6, 0xe8,
    0x65, 0xcd, 0xff, 0xff, 0x48, 0x85, 0xc0, 0x48, 0x8b, 0xf0, 0x75, 0x13, 0x48, 0x83,
    0xc3, 0x08, 0x48, 0x3b, 0x5d, 0x00, 0x75, 0xe3, 0xeb, 0x10
};
constexpr unsigned char EXPECTED_FIND_DIALOG_ENTRY[23] = {
    0x48, 0x83, 0xec, 0x38, 0x48, 0x85, 0xd2, 0x4c, 0x89, 0x64, 0x24, 0x30,
    0x4c, 0x89, 0x6c, 0x24, 0x28, 0x4c, 0x8b, 0xe9, 0x4c, 0x8b, 0xe2
};
constexpr unsigned char EXPECTED_FIND_ACTIVE_DLG[15] = {
    0x48, 0x83, 0xec, 0x28, 0x48, 0x89, 0x5c, 0x24, 0x38, 0x48, 0x8b, 0x99, 0x08, 0x01, 0x00
};
// 0x627ee1..0x627ef1: mov rcx, rbp; call 0x623670; mov rcx, rbp; call 0x6220c0
constexpr unsigned char EXPECTED_RELOAD_ORDER[16] = {
    0x48, 0x8b, 0xcd, 0xe8, 0x87, 0xb7, 0xff, 0xff,
    0x48, 0x8b, 0xcd, 0xe8, 0xcf, 0xa1, 0xff, 0xff
};
constexpr unsigned char EXPECTED_DESTROY_ALL_DLGS[28] = {
    0x48, 0x83, 0xec, 0x28, 0x48, 0x89, 0x5c, 0x24, 0x40, 0x48, 0x8b, 0x99, 0x08, 0x01,
    0x00, 0x00, 0x48, 0x89, 0x7c, 0x24, 0x48, 0x48, 0x3b, 0x99, 0x10, 0x01, 0x00, 0x00
};
constexpr unsigned char EXPECTED_DESTROY_WIDGETS_TAIL[112] = {
    0x48, 0x8b, 0xbe, 0x08, 0x01, 0x00, 0x00, 0x48, 0x3b, 0xbe, 0x10, 0x01, 0x00, 0x00,
    0x74, 0x22, 0x66, 0x66, 0x90, 0x48, 0x8b, 0x0f, 0x48, 0x85, 0xc9, 0x74, 0x0a, 0x48,
    0x8b, 0x01, 0xba, 0x01, 0x00, 0x00, 0x00, 0xff, 0x10, 0x48, 0x83, 0xc7, 0x08, 0x48,
    0x3b, 0xbe, 0x10, 0x01, 0x00, 0x00, 0x75, 0xe1, 0x4c, 0x8b, 0x86, 0x10, 0x01, 0x00,
    0x00, 0x48, 0x8b, 0x8e, 0x08, 0x01, 0x00, 0x00, 0x49, 0x3b, 0xc8, 0x74, 0x2b, 0x49,
    0x8b, 0xc0, 0x49, 0x2b, 0xc0, 0x48, 0xc1, 0xf8, 0x03, 0x48, 0x85, 0xc0, 0x48, 0x8d,
    0x14, 0xc5, 0x00, 0x00, 0x00, 0x00, 0x48, 0x8d, 0x3c, 0x0a, 0x7e, 0x09, 0x4c, 0x8b,
    0xca, 0xff, 0x15, 0x9a, 0x87, 0x55, 0x00, 0x48, 0x89, 0xbe, 0x10, 0x01, 0x00, 0x00
};

inline int32_t rel32_disp(size_t next_rva, size_t target_rva) {
    return static_cast<int32_t>(static_cast<intptr_t>(target_rva) - static_cast<intptr_t>(next_rva));
}

inline bool valid_dialog_span(uintptr_t beg, uintptr_t end, size_t& out_count) {
    out_count = 0;
    if (!beg || end <= beg) return false;
    const uintptr_t bytes = end - beg;
    if (bytes > 0x10000 || (bytes & 7u) != 0) return false;
    out_count = static_cast<size_t>(bytes >> 3);
    return true;
}

inline bool exact_name_match(const char* a, size_t a_len, const char* b, size_t b_len) {
    return a && b && a_len == b_len && a_len > 0 && std::memcmp(a, b, a_len) == 0;
}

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

// [0] 0 untried, 1 installed, 2 byte-signature mismatch, 3 alloc/protect failed
// [1] WorkerDispatch calls guarded by dialogs_exec_lock (shared)
// [2] Addon::CreateDialog locked appends (0x623e93)
// [3] WorkerDispatch evt-0x21 snapshots (0x623ad2)
// [4] WorkerDispatch default snapshots (0x623b75)
// [5] FindAddonDialog / LoadXML dup / FindActive locked calls (0x622ee0/0x6224f1/0x622fd0)
// [6] DestroyAllDialogs / DestroyAddonWidgets locked clears (0x623670/0x62758d)
// [7] DestroyDialog deferrals when WorkerDispatch held dialogs_exec_lock
extern "C" __declspec(dllexport) volatile uintptr_t AetherfallAddonDialogsDiagnostics[8] = {
    0, 0, 0, 0, 0, 0, 0, 0
};

SRWLOCK dialogs_exec_lock = SRWLOCK_INIT;
CRITICAL_SECTION addon_dialogs_cs{};
std::atomic<bool> dialogs_cs_ready{false};

inline void ensure_dialogs_cs() {
    if (!dialogs_cs_ready.load(std::memory_order_acquire)) {
        InitializeCriticalSectionAndSpinCount(&addon_dialogs_cs, 2000);
        dialogs_cs_ready.store(true, std::memory_order_release);
    }
}
inline void lock_addon_dialogs() {
    if (dialogs_cs_ready.load(std::memory_order_acquire)) EnterCriticalSection(&addon_dialogs_cs);
}
inline void unlock_addon_dialogs() {
    if (dialogs_cs_ready.load(std::memory_order_acquire)) LeaveCriticalSection(&addon_dialogs_cs);
}
inline bool try_acquire_destroy_lock() {
    return TryAcquireSRWLockExclusive(&dialogs_exec_lock) != 0;
}
inline void release_destroy_lock() {
    ReleaseSRWLockExclusive(&dialogs_exec_lock);
}
inline void note_destroy_deferred() {
    InterlockedIncrement64(reinterpret_cast<volatile LONG64*>(&AetherfallAddonDialogsDiagnostics[7]));
}

struct AddonDialogsLeafGuard {
    AddonDialogsLeafGuard() { lock_addon_dialogs(); }
    ~AddonDialogsLeafGuard() { unlock_addon_dialogs(); }
};

inline size_t snapshot_addon_dialogs(Ptr addon, Ptr* stack_buf, size_t stack_cap, std::vector<Ptr>& heap_buf, Ptr*& out_ptrs) {
    out_ptrs = nullptr;
    if (!addon) return 0;
    AddonDialogsLeafGuard guard;
    if (!readable(addon, 0x118)) return 0;
    const uintptr_t beg = field<uintptr_t>(addon, 0x108);
    const uintptr_t end = field<uintptr_t>(addon, 0x110);
    size_t count = 0;
    if (!logic::valid_dialog_span(beg, end, count)) return 0;
    auto* src = reinterpret_cast<Ptr*>(beg);
    if (!readable(src, count * sizeof(Ptr))) return 0;
    if (count <= stack_cap) {
        std::memcpy(stack_buf, src, count * sizeof(Ptr));
        out_ptrs = stack_buf;
    } else {
        heap_buf.assign(src, src + count);
        out_ptrs = heap_buf.data();
    }
    return count;
}

int __cdecl on_worker_dispatch(Ptr addon, Ptr evt) {
    AcquireSRWLockShared(&dialogs_exec_lock);
    InterlockedIncrement64(reinterpret_cast<volatile LONG64*>(&AetherfallAddonDialogsDiagnostics[1]));
    const int rc = native<int(*)(Ptr, Ptr)>(logic::RVA_WORKER_DISPATCH_FN)(addon, evt);
    ReleaseSRWLockShared(&dialogs_exec_lock);
    return rc;
}

int __cdecl dispatch_dialog_event_21(Ptr addon) {
    InterlockedIncrement64(reinterpret_cast<volatile LONG64*>(&AetherfallAddonDialogsDiagnostics[3]));
    Ptr stack_buf[64]{};
    std::vector<Ptr> heap_buf;
    Ptr* list = nullptr;
    const size_t count = snapshot_addon_dialogs(addon, stack_buf, std::size(stack_buf), heap_buf, list);
    for (size_t i = 0; i < count; ++i) {
        Ptr w = list[i];
        if (!w || !readable(w, sizeof(Ptr))) continue;
        if (!method<int(*)(Ptr)>(w, 0x20)(w)) return 0;
    }
    return 1;
}

struct AddonEventCopy {
    int32_t type = 0;
    int32_t pad = 0;
    unsigned char args[0x18]{};
};
static_assert(offsetof(AddonEventCopy, args) == 8 && sizeof(AddonEventCopy) == 0x20, "AddonEventCopy ABI");

int __cdecl dispatch_dialog_event_default(Ptr addon, Ptr evt) {
    InterlockedIncrement64(reinterpret_cast<volatile LONG64*>(&AetherfallAddonDialogsDiagnostics[4]));
    if (!evt) return 1;
    Ptr stack_buf[64]{};
    std::vector<Ptr> heap_buf;
    Ptr* list = nullptr;
    const size_t count = snapshot_addon_dialogs(addon, stack_buf, std::size(stack_buf), heap_buf, list);
    for (size_t i = 0; i < count; ++i) {
        Ptr w = list[i];
        if (!w || !readable(w, sizeof(Ptr))) continue;
        AddonEventCopy copy{};
        copy.type = field<int32_t>(evt, 0);
        native<void(*)(Ptr, Ptr)>(logic::RVA_COPY_EVENT_ARGS_FN)(copy.args, static_cast<unsigned char*>(evt) + 8);
        if (!method<int(*)(Ptr, Ptr)>(w, 0x30)(w, &copy)) return 0;
    }
    return 1;
}

void __cdecl append_addon_dialog_locked(Ptr addon, Ptr wrapper) {
    if (!addon || !wrapper) return;
    field<Ptr>(wrapper, 0x60) = addon;
    {
        AddonDialogsLeafGuard guard;
        unsigned char* vec = static_cast<unsigned char*>(addon) + 0x100;
        auto* beg = field<Ptr*>(vec, 0x08);
        auto* end = field<Ptr*>(vec, 0x10);
        auto* cap = field<Ptr*>(vec, 0x18);
        if (beg && end < cap) {
            *end = wrapper;
            field<Ptr*>(vec, 0x10) = end + 1;
        } else {
            Ptr elem = wrapper;
            native<void(*)(Ptr, Ptr*, size_t, Ptr*)>(logic::RVA_DLG_VEC_INSERT_FN)(vec, end, 1, &elem);
        }
    }
    InterlockedIncrement64(reinterpret_cast<volatile LONG64*>(&AetherfallAddonDialogsDiagnostics[2]));
}

Ptr __cdecl find_addon_dialog_locked(Ptr addon, const char* name) {
    InterlockedIncrement64(reinterpret_cast<volatile LONG64*>(&AetherfallAddonDialogsDiagnostics[5]));
    if (!addon || !name || !name[0]) return nullptr;
    const size_t name_len = std::strlen(name);
    Ptr stack_buf[64]{};
    std::vector<Ptr> heap_buf;
    Ptr* list = nullptr;
    const size_t count = snapshot_addon_dialogs(addon, stack_buf, std::size(stack_buf), heap_buf, list);
    for (size_t i = 0; i < count; ++i) {
        Ptr w = list[i];
        if (!w || !readable(w, 0x58)) continue;
        const size_t res = field<size_t>(w, 0x38);
        const size_t sz = field<size_t>(w, 0x30);
        const char* str = res >= 0x10 ? field<const char*>(w, 0x20)
                                      : reinterpret_cast<const char*>(w) + 0x20;
        if (sz == name_len && str && readable(str, sz) && logic::exact_name_match(str, sz, name, name_len)) {
            return w;
        }
        const uintptr_t cbeg = field<uintptr_t>(w, 0x48);
        const uintptr_t cend = field<uintptr_t>(w, 0x50);
        size_t ccount = 0;
        if (!logic::valid_dialog_span(cbeg, cend, ccount)) continue;
        auto* children = reinterpret_cast<Ptr*>(cbeg);
        if (!readable(children, ccount * sizeof(Ptr))) continue;
        for (size_t j = 0; j < ccount; ++j) {
            if (!children[j]) continue;
            if (Ptr hit = native<Ptr(*)(Ptr, const char*)>(logic::RVA_FIND_CHILD_DIALOG_FN)(children[j], name)) {
                return hit;
            }
        }
    }
    return nullptr;
}

Ptr __cdecl find_active_addon_dialog_locked(Ptr addon) {
    InterlockedIncrement64(reinterpret_cast<volatile LONG64*>(&AetherfallAddonDialogsDiagnostics[5]));
    Ptr stack_buf[64]{};
    std::vector<Ptr> heap_buf;
    Ptr* list = nullptr;
    const size_t count = snapshot_addon_dialogs(addon, stack_buf, std::size(stack_buf), heap_buf, list);
    for (size_t i = 0; i < count; ++i) {
        Ptr w = list[i];
        if (!w || !readable(w, sizeof(Ptr))) continue;
        if (method<int(*)(Ptr)>(w, 0x10)(w) == 1) return w;
    }
    return nullptr;
}

void __cdecl clear_addon_dialogs_locked(Ptr addon) {
    if (!addon) return;
    Ptr stack_buf[64]{};
    std::vector<Ptr> heap_buf;
    Ptr* list = nullptr;
    size_t count = 0;
    {
        AddonDialogsLeafGuard guard;
        if (!readable(addon, 0x118)) return;
        const uintptr_t beg = field<uintptr_t>(addon, 0x108);
        const uintptr_t end = field<uintptr_t>(addon, 0x110);
        if (logic::valid_dialog_span(beg, end, count)) {
            auto* src = reinterpret_cast<Ptr*>(beg);
            if (readable(src, count * sizeof(Ptr))) {
                if (count <= std::size(stack_buf)) {
                    std::memcpy(stack_buf, src, count * sizeof(Ptr));
                    list = stack_buf;
                } else {
                    heap_buf.assign(src, src + count);
                    list = heap_buf.data();
                }
            } else {
                count = 0;
            }
            field<uintptr_t>(addon, 0x110) = beg;
        }
    }
    for (size_t i = 0; i < count; ++i) {
        Ptr w = list[i];
        if (!w || !readable(w, sizeof(Ptr))) continue;
        method<Ptr(*)(Ptr, int)>(w, 0)(w, 1);
    }
    InterlockedIncrement64(reinterpret_cast<volatile LONG64*>(&AetherfallAddonDialogsDiagnostics[6]));
}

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
        {
            AddonDialogsLeafGuard guard;
            if (readable(addon, 0x118)) {
                const uintptr_t d_beg = reinterpret_cast<uintptr_t>(field<Ptr>(addon, 0x108));
                const uintptr_t d_end = reinterpret_cast<uintptr_t>(field<Ptr>(addon, 0x110));
                has_dlgs = d_end > d_beg && (d_end - d_beg) <= 0x10000;
            }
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
        {
            AddonDialogsLeafGuard guard;
            const uintptr_t d_beg = reinterpret_cast<uintptr_t>(field<Ptr>(chosen, 0x108));
            const uintptr_t d_end = reinterpret_cast<uintptr_t>(field<Ptr>(chosen, 0x110));
            if (d_end >= d_beg && (d_end - d_beg) <= 0x10000) {
                s.dlgs = (d_end - d_beg) / 8;
            }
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

bool install_dialogs_sync(unsigned char* g) {
    ensure_dialogs_cs();
    auto verify = [&](size_t rva, const unsigned char* expected, size_t n) {
        return readable(g + rva, n) && std::memcmp(g + rva, expected, n) == 0;
    };
    if (!verify(logic::RVA_WORKER_DISPATCH_CALL,   logic::EXPECTED_WORKER_DISPATCH_CALL, sizeof logic::EXPECTED_WORKER_DISPATCH_CALL)
        || !verify(logic::RVA_DISPATCH_EVT21_LOOP, logic::EXPECTED_DISPATCH_EVT21,       sizeof logic::EXPECTED_DISPATCH_EVT21)
        || !verify(logic::RVA_DISPATCH_DEFAULT_LOOP, logic::EXPECTED_DISPATCH_DEFAULT,   sizeof logic::EXPECTED_DISPATCH_DEFAULT)
        || !verify(logic::RVA_CREATE_DLG_APPEND,   logic::EXPECTED_CREATE_DLG_APPEND,    sizeof logic::EXPECTED_CREATE_DLG_APPEND)
        || !verify(logic::RVA_LOADXML_DUP_SCAN,    logic::EXPECTED_LOADXML_DUP,          sizeof logic::EXPECTED_LOADXML_DUP)
        || !verify(logic::RVA_FIND_DIALOG_ENTRY,   logic::EXPECTED_FIND_DIALOG_ENTRY,    sizeof logic::EXPECTED_FIND_DIALOG_ENTRY)
        || !verify(logic::RVA_FIND_ACTIVE_DLG_ENTRY, logic::EXPECTED_FIND_ACTIVE_DLG,    sizeof logic::EXPECTED_FIND_ACTIVE_DLG)
        || !verify(logic::RVA_RELOAD_DESTROY_CALL - 3, logic::EXPECTED_RELOAD_ORDER,     sizeof logic::EXPECTED_RELOAD_ORDER)
        || !verify(logic::RVA_DESTROY_ALL_DLGS_ENTRY, logic::EXPECTED_DESTROY_ALL_DLGS,  sizeof logic::EXPECTED_DESTROY_ALL_DLGS)
        || !verify(logic::RVA_DESTROY_WIDGETS_TAIL, logic::EXPECTED_DESTROY_WIDGETS_TAIL, sizeof logic::EXPECTED_DESTROY_WIDGETS_TAIL)) {
        AetherfallAddonDialogsDiagnostics[0] = 2;
        return false;
    }

    unsigned char* block = alloc_near_block(g);
    if (!block) {
        AetherfallAddonDialogsDiagnostics[0] = 3;
        return false;
    }
    auto fail = [&]() {
        VirtualFree(block, 0, MEM_RELEASE);
        AetherfallAddonDialogsDiagnostics[0] = 3;
        return false;
    };
    unsigned char* p = block;
    auto align16 = [&]() {
        p = reinterpret_cast<unsigned char*>((reinterpret_cast<uintptr_t>(p) + 15) & ~uintptr_t(15));
    };
    auto make_relay = [&](const void* fn) -> unsigned char* {
        align16();
        unsigned char* r = p;
        emit_abs_jmp(p, fn);
        return r;
    };
    static const unsigned char save_gprs[] = {
        0x51, 0x52, 0x41, 0x50, 0x41, 0x51, 0x41, 0x52, 0x41, 0x53 // push rcx,rdx,r8..r11 (48B, keeps 16B align)
    };
    static const unsigned char rest_gprs[] = {
        0x41, 0x5b, 0x41, 0x5a, 0x41, 0x59, 0x41, 0x58, 0x5a, 0x59 // pop r11..rcx (preserves RFLAGS)
    };
    auto emit_call_abs = [&](const void* fn) {
        static const unsigned char sub20_movrax[] = {0x48, 0x83, 0xec, 0x20, 0x48, 0xb8};
        std::memcpy(p, sub20_movrax, sizeof sub20_movrax); p += sizeof sub20_movrax;
        std::memcpy(p, &fn, 8); p += 8;
        static const unsigned char call_add20[] = {0xff, 0xd0, 0x48, 0x83, 0xc4, 0x20};
        std::memcpy(p, call_add20, sizeof call_add20); p += sizeof call_add20;
    };

    // Relays for direct-ABI call/entry hooks.
    unsigned char* relay_dispatch    = make_relay(reinterpret_cast<const void*>(&on_worker_dispatch));
    unsigned char* relay_find_dlg    = make_relay(reinterpret_cast<const void*>(&find_addon_dialog_locked));
    unsigned char* relay_find_active = make_relay(reinterpret_cast<const void*>(&find_active_addon_dialog_locked));

    // Stub: evt-0x21 dialog loop (0x623ad2 -> 0x623b01, edi = result).
    align16();
    unsigned char* stub_evt21 = p;
    std::memcpy(p, save_gprs, sizeof save_gprs); p += sizeof save_gprs;
    p[0] = 0x48; p[1] = 0x8b; p[2] = 0xce; p += 3; // mov rcx, rsi
    emit_call_abs(reinterpret_cast<const void*>(&dispatch_dialog_event_21));
    std::memcpy(p, rest_gprs, sizeof rest_gprs); p += sizeof rest_gprs;
    p[0] = 0x89; p[1] = 0xc7; p += 2; // mov edi, eax
    if (!emit_rel32(p, 0xe9, g + logic::RVA_DISPATCH_EVT21_CONT)) return fail();

    // Stub: default dialog loop (0x623b75 -> 0x623c04, eax = result).
    align16();
    unsigned char* stub_default = p;
    std::memcpy(p, save_gprs, sizeof save_gprs); p += sizeof save_gprs;
    p[0] = 0x48; p[1] = 0x8b; p[2] = 0xce; p += 3; // mov rcx, rsi
    p[0] = 0x48; p[1] = 0x8b; p[2] = 0xd5; p += 3; // mov rdx, rbp
    emit_call_abs(reinterpret_cast<const void*>(&dispatch_dialog_event_default));
    std::memcpy(p, rest_gprs, sizeof rest_gprs); p += sizeof rest_gprs;
    if (!emit_rel32(p, 0xe9, g + logic::RVA_DISPATCH_DEFAULT_EPIL)) return fail();

    // Stub: CreateDialog append/realloc (0x623e93 -> 0x623f04, eax = 1).
    align16();
    unsigned char* stub_append = p;
    std::memcpy(p, save_gprs, sizeof save_gprs); p += sizeof save_gprs;
    p[0] = 0x48; p[1] = 0x8b; p[2] = 0xcf; p += 3; // mov rcx, rdi
    p[0] = 0x48; p[1] = 0x8b; p[2] = 0xd3; p += 3; // mov rdx, rbx
    emit_call_abs(reinterpret_cast<const void*>(&append_addon_dialog_locked));
    std::memcpy(p, rest_gprs, sizeof rest_gprs); p += sizeof rest_gprs;
    static const unsigned char mov_eax_1[] = {0xb8, 0x01, 0x00, 0x00, 0x00};
    std::memcpy(p, mov_eax_1, sizeof mov_eax_1); p += sizeof mov_eax_1;
    if (!emit_rel32(p, 0xe9, g + logic::RVA_CREATE_DLG_RET)) return fail();

    // Stub: LoadXMLWidget duplicate check (0x6224f1 -> 0x622da2 if found, edi=0 & 0x62256f if miss).
    align16();
    unsigned char* stub_dup = p;
    std::memcpy(p, save_gprs, sizeof save_gprs); p += sizeof save_gprs;
    p[0] = 0x49; p[1] = 0x8b; p[2] = 0xcc; p += 3; // mov rcx, r12
    p[0] = 0x49; p[1] = 0x8b; p[2] = 0xd6; p += 3; // mov rdx, r14
    emit_call_abs(reinterpret_cast<const void*>(&find_addon_dialog_locked));
    p[0] = 0x48; p[1] = 0x85; p[2] = 0xc0; p += 3; // test rax, rax
    std::memcpy(p, rest_gprs, sizeof rest_gprs); p += sizeof rest_gprs;
    if (!emit_jcc32(p, 0x85, g + logic::RVA_LOADXML_DUP_FOUND)) return fail();
    p[0] = 0x33; p[1] = 0xff; p += 2; // xor edi, edi
    if (!emit_rel32(p, 0xe9, g + logic::RVA_LOADXML_DUP_MISS)) return fail();

    // Stub: DestroyAllDialogs entry (0x623670 -> 0x6236ee, preserving prologue stack slots).
    align16();
    unsigned char* stub_destroy_all = p;
    static const unsigned char dtor_prolog[] = {
        0x48, 0x83, 0xec, 0x28,             // sub rsp, 0x28
        0x48, 0x89, 0x5c, 0x24, 0x40,       // mov [rsp+0x40], rbx
        0x48, 0x89, 0x7c, 0x24, 0x48,       // mov [rsp+0x48], rdi
        0x48, 0x8b, 0xf9,                   // mov rdi, rcx
        0x48, 0xb8,                         // mov rax, &clear_addon_dialogs_locked
    };
    std::memcpy(p, dtor_prolog, sizeof dtor_prolog); p += sizeof dtor_prolog;
    const void* clear_fn = reinterpret_cast<const void*>(&clear_addon_dialogs_locked);
    std::memcpy(p, &clear_fn, 8); p += 8;
    p[0] = 0xff; p[1] = 0xd0; p += 2; // call rax
    if (!emit_rel32(p, 0xe9, g + logic::RVA_DESTROY_ALL_DLGS_CONT)) return fail();

    // Stub: DestroyAddonWidgets tail (0x62758d -> 0x6275fd, rsi = Addon*).
    align16();
    unsigned char* stub_widgets_tail = p;
    std::memcpy(p, save_gprs, sizeof save_gprs); p += sizeof save_gprs;
    p[0] = 0x48; p[1] = 0x8b; p[2] = 0xce; p += 3; // mov rcx, rsi
    emit_call_abs(reinterpret_cast<const void*>(&clear_addon_dialogs_locked));
    std::memcpy(p, rest_gprs, sizeof rest_gprs); p += sizeof rest_gprs;
    if (!emit_rel32(p, 0xe9, g + logic::RVA_DESTROY_WIDGETS_CONT)) return fail();

    auto calc_disp = [](const unsigned char* next_ip, const unsigned char* target, int32_t& out) -> bool {
        const intptr_t d = reinterpret_cast<intptr_t>(target) - reinterpret_cast<intptr_t>(next_ip);
        if (d < INT32_MIN || d > INT32_MAX) return false;
        out = int32_t(d);
        return true;
    };
    int32_t d_disp = 0, d_e21 = 0, d_def = 0, d_app = 0, d_dup = 0, d_fnd = 0, d_act = 0, d_dall = 0, d_wtail = 0;
    if (!calc_disp(g + logic::RVA_WORKER_DISPATCH_CALL + 5,  relay_dispatch,    d_disp)
        || !calc_disp(g + logic::RVA_DISPATCH_EVT21_LOOP + 5, stub_evt21,        d_e21)
        || !calc_disp(g + logic::RVA_DISPATCH_DEFAULT_LOOP + 5, stub_default,    d_def)
        || !calc_disp(g + logic::RVA_CREATE_DLG_APPEND + 5,   stub_append,       d_app)
        || !calc_disp(g + logic::RVA_LOADXML_DUP_SCAN + 5,    stub_dup,          d_dup)
        || !calc_disp(g + logic::RVA_FIND_DIALOG_ENTRY + 5,   relay_find_dlg,    d_fnd)
        || !calc_disp(g + logic::RVA_FIND_ACTIVE_DLG_ENTRY + 5, relay_find_active, d_act)
        || !calc_disp(g + logic::RVA_DESTROY_ALL_DLGS_ENTRY + 5, stub_destroy_all, d_dall)
        || !calc_disp(g + logic::RVA_DESTROY_WIDGETS_TAIL + 5, stub_widgets_tail, d_wtail)) {
        return fail();
    }

    DWORD prior = 0;
    if (!VirtualProtect(block, 0x10000, PAGE_EXECUTE_READ, &prior)) return fail();
    FlushInstructionCache(GetCurrentProcess(), block, size_t(p - block));

    struct PatchSpan { size_t rva, len; };
    static constexpr PatchSpan spans[] = {
        {logic::RVA_WORKER_DISPATCH_CALL,   5},
        {logic::RVA_DISPATCH_EVT21_LOOP,    5},
        {logic::RVA_DISPATCH_DEFAULT_LOOP,  5},
        {logic::RVA_CREATE_DLG_APPEND,      5},
        {logic::RVA_LOADXML_DUP_SCAN,       5},
        {logic::RVA_FIND_DIALOG_ENTRY,      5},
        {logic::RVA_FIND_ACTIVE_DLG_ENTRY,  5},
        {logic::RVA_RELOAD_DESTROY_CALL,   13}, // covers both 0x627ee4..0x627ef1 call targets
        {logic::RVA_DESTROY_ALL_DLGS_ENTRY, 5},
        {logic::RVA_DESTROY_WIDGETS_TAIL,   5},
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
                return fail();
            }
            pages[page_count++] = pg;
        }
    }

    auto write_rel = [&](size_t rva, unsigned char op, int32_t disp) {
        g[rva] = op;
        std::memcpy(g + rva + 1, &disp, 4);
    };
    write_rel(logic::RVA_WORKER_DISPATCH_CALL,   0xe8, d_disp);
    write_rel(logic::RVA_DISPATCH_EVT21_LOOP,    0xe9, d_e21);
    write_rel(logic::RVA_DISPATCH_DEFAULT_LOOP,  0xe9, d_def);
    write_rel(logic::RVA_CREATE_DLG_APPEND,      0xe9, d_app);
    write_rel(logic::RVA_LOADXML_DUP_SCAN,       0xe9, d_dup);
    write_rel(logic::RVA_FIND_DIALOG_ENTRY,      0xe9, d_fnd);
    write_rel(logic::RVA_FIND_ACTIVE_DLG_ENTRY,  0xe9, d_act);
    write_rel(logic::RVA_DESTROY_ALL_DLGS_ENTRY, 0xe9, d_dall);
    write_rel(logic::RVA_DESTROY_WIDGETS_TAIL,   0xe9, d_wtail);

    // Swap 0x627ee4 (DestroyAllDialogs) <-> 0x627eec (StopWorker) so worker exits before wrappers free.
    const int32_t d_stop_first = logic::rel32_disp(logic::RVA_RELOAD_DESTROY_CALL + 5, logic::RVA_STOP_WORKER_FN);
    const int32_t d_destroy_second = logic::rel32_disp(logic::RVA_RELOAD_STOP_CALL + 5, logic::RVA_DESTROY_ALL_DLGS_ENTRY);
    write_rel(logic::RVA_RELOAD_DESTROY_CALL, 0xe8, d_stop_first);
    write_rel(logic::RVA_RELOAD_STOP_CALL,    0xe8, d_destroy_second);

    for (size_t i = 0; i < page_count; ++i) {
        VirtualProtect(reinterpret_cast<void*>(pages[i]), PAGE, old_prot[i], &unused);
        FlushInstructionCache(GetCurrentProcess(), reinterpret_cast<void*>(pages[i]), PAGE);
    }

    AetherfallAddonDialogsDiagnostics[0] = 1;
    return true;
}

bool installed = false;

bool install() {
    if (installed) return true;
    auto* g = game();
    if (!g) return false;
    install_dialogs_sync(g);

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
