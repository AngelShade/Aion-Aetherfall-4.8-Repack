// Offline verification for action_interact.h logic and Game.dll hook/prologue ABI guards.
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <cassert>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <cwchar>
#include <fstream>
#include <mutex>
#include <string>
#include <string_view>
#include <thread>
#include <vector>

#define ACTION_INTERACT_LOGIC_ONLY
#define AION2_SHORTCUTS_LOGIC_ONLY
#define NAMEPLATE_SELF_GUARD_LOGIC_ONLY
#define NATIVE_KEYMAP_LOGIC_ONLY
#define PLUGIN_DIALOGS_LOGIC_ONLY
#define ADDON_LIFECYCLE_LOGIC_ONLY
#define ASMODIAN_CUSTOM_LOGIC_ONLY
#define BUST_PHYSICS_LOGIC_ONLY
#define BUST_SLIDER_LOGIC_ONLY
#define LOGIN_BGM_LOGIC_ONLY
#define QUEST_DIALOG_TEST_HARNESS
#define CAMERA_TURN_LOGIC_ONLY
#include "plugin_dialogs.h"
#include "aion2_shortcuts.h"
#include "nameplate_self_guard.h"
#include "native_keymap.h"
#include "action_interact.h"
#include "quest_dialog.h"
#include "camera_turn.h"
#include "addon_lifecycle.h"
#include "asmodian_custom.h"
#include "bust_physics.h"
#include "bust_slider.h"
#include "login_bgm.h"

namespace {

bool read_file_bytes(const char* path, std::vector<unsigned char>& out) {
    std::ifstream in(path, std::ios::binary | std::ios::ate);
    if (!in) return false;
    const auto sz = in.tellg();
    if (sz <= 0) return false;
    out.resize(size_t(sz));
    in.seekg(0, std::ios::beg);
    return bool(in.read(reinterpret_cast<char*>(out.data()), sz));
}

bool rva_to_file_offset(const std::vector<unsigned char>& pe, size_t rva, size_t& off) {
    if (pe.size() < 0x100) return false;
    uint32_t pe_off = 0;
    std::memcpy(&pe_off, pe.data() + 0x3c, 4);
    if (pe_off + 0x18 > pe.size()) return false;
    uint16_t num_sec = 0, opt_sz = 0;
    std::memcpy(&num_sec, pe.data() + pe_off + 6, 2);
    std::memcpy(&opt_sz, pe.data() + pe_off + 20, 2);
    size_t sec_off = size_t(pe_off) + 24 + opt_sz;
    for (uint16_t i = 0; i < num_sec; ++i) {
        size_t s = sec_off + size_t(i) * 40;
        if (s + 40 > pe.size()) break;
        uint32_t vsz = 0, va = 0, rsz = 0, rp = 0;
        std::memcpy(&vsz, pe.data() + s + 8, 4);
        std::memcpy(&va, pe.data() + s + 12, 4);
        std::memcpy(&rsz, pe.data() + s + 16, 4);
        std::memcpy(&rp, pe.data() + s + 20, 4);
        const size_t span = vsz > rsz ? vsz : rsz;
        if (rva >= va && rva < va + span) {
            off = rp + (rva - va);
            return off < pe.size();
        }
    }
    return false;
}

bool check_pe_bytes(const std::vector<unsigned char>& pe, size_t rva, const unsigned char* expected, size_t n) {
    size_t off = 0;
    if (!rva_to_file_offset(pe, rva, off) || off + n > pe.size()) return false;
    return std::memcmp(pe.data() + off, expected, n) == 0;
}

} // namespace

int main(int argc, char** argv) {
    using namespace action_interact::logic;

    // 1. Config round-trip & defaults.
    {
        Settings def{};
        assert(!def.auto_target && !def.nearby_interact && def.dialog_keys);
        std::string txt = format_config(Settings{true, true, false});
        Settings parsed = parse_config(txt.data(), txt.size());
        assert(parsed.auto_target && parsed.nearby_interact && !parsed.dialog_keys);
    }

    // 2. Close-action detection (including HACTION_FINISH_DIALOG and semicolon/colon forms).
    {
        assert(is_close_action_str("close"));
        assert(is_close_action_str("CANCEL"));
        assert(is_close_action_str("HACTION_FINISH_DIALOG"));
        assert(is_close_action_str("href:HACTION_FINISH_DIALOG"));
        assert(is_close_action_str("set_href:foo;HACTION_CLOSE"));
        assert(is_close_action_str("close_dialog"));
        assert(!is_close_action_str("HACTION_SELECT_QUEST"));
        assert(!is_close_action_str("HACTION_QUEST_ACCEPT_1"));
        assert(!is_close_action_str("trade_buy"));
        assert(!is_close_action_str(""));
        assert(!is_close_action_str(nullptr));
    }

    // 3. Dialog badge apply/strip idempotence.
    {
        std::wstring b1 = apply_dialog_badge(L"Accept", L'F');
        assert(b1 == L"[F] Accept");
        std::wstring b2 = apply_dialog_badge(b1.c_str(), L'F');
        assert(b2 == L"[F] Accept");
        assert(std::wcscmp(strip_dialog_badge(b1.c_str()), L"Accept") == 0);
        std::wstring c3 = apply_dialog_badge(L"Browse Goods", L'3');
        assert(c3 == L"[3] Browse Goods");
        assert(std::wcscmp(strip_dialog_badge(c3.c_str()), L"Browse Goods") == 0);
    }

    // 4. Auto-target & nearby interact scoring.
    {
        float s_loot = score_nearby_interact(0x15, 3.0f, 10.0f, false);
        float s_talk = score_nearby_interact(3, 3.0f, 10.0f, false);
        assert(s_loot < s_talk);
        assert(score_nearby_interact(3, 6.0f, 0.0f, false) >= INELIGIBLE_SCORE * 0.5f);
        assert(score_auto_target(true, 1, 10.0f, 10.0f, false, false) < INELIGIBLE_SCORE * 0.5f);
        assert(score_auto_target(true, 1, 10.0f, 60.0f, false, false) >= INELIGIBLE_SCORE * 0.5f);
        // Talkable NPCs must never be auto-acquired as target while moving (F talks directly without changing target).
        assert(score_auto_target(false, 3, 2.0f, 0.0f, false, false) >= INELIGIBLE_SCORE * 0.5f);
        // Talk range cap & talkability mirror Game.dll UpdateCursor (0x2887f0) & CheckTalkDistance (0x284e0..0x28697).
        assert(std::fabs(effective_nearby_talk_max_dist(2.0f, 0.35f, 0.35f) - 2.55f) < 0.001f);
        assert(std::fabs(effective_nearby_talk_max_dist(3.0f, 0.35f, 0.35f) - 3.55f) < 0.001f);
        assert(std::fabs(effective_nearby_talk_max_dist(5.0f, 0.35f, 0.35f) - NEARBY_INTERACT_MAX_DIST) < 0.001f);
        assert(std::fabs(effective_nearby_talk_max_dist(8.0f, 0.35f, 0.35f) - NEARBY_INTERACT_MAX_DIST) < 0.001f);
        // Traps (e.g. Glue Trap), summons, and ambient NPCs have talking_distance == 0 -> never offered [F] Talk.
        assert(effective_nearby_talk_max_dist(0.0f, 0.35f, 0.35f) < 0.0f);
        assert(effective_nearby_talk_max_dist(0.00005f, 0.35f, 0.35f) < 0.0f);
        assert(effective_nearby_talk_max_dist(5.0f, 0.35f, 0.35f, false, 0) < 0.0f);
        assert(effective_nearby_talk_max_dist(5.0f, 0.35f, 0.35f, true, NPC_CURSOR_ATTACK) < 0.0f);

        // Combat target lock: camera movement must never swap off an engaged hostile target.
        assert(is_combat_action_state(1) && is_combat_action_state(2) && is_combat_action_state(9) && is_combat_action_state(10));
        assert(!is_combat_action_state(0) && !is_combat_action_state(3) && !is_combat_action_state(0x15));
        assert(is_interact_busy_state(0x15) && is_interact_busy_state(4) && is_interact_busy_state(3) && is_interact_busy_state(6));
        assert(!is_interact_busy_state(0) && !is_interact_busy_state(1));
        assert(!should_acquire_combat_lock(false, 1, 1, 100, 100, 50, 100)); // dead / non-hostile never locks
        assert(!should_acquire_combat_lock(true, 0, 0, 100, 0, 100, 100));    // undamaged idle mob does not lock
        assert(should_acquire_combat_lock(true, 1, 1, 100, 0, 100, 100));     // attacking locks
        assert(should_acquire_combat_lock(true, 2, 1, 100, 0, 100, 100));     // casting skill locks
        assert(should_acquire_combat_lock(true, 0, 0, 100, 100, 100, 100));   // mob aggroed on player locks
        assert(should_acquire_combat_lock(true, 0, 1, 100, 0, 80, 100));      // damaged mob while in combat stance locks
        assert(should_keep_combat_lock(true, true, 100.0f));                  // 10m alive stays locked
        assert(!should_keep_combat_lock(true, false, 10.0f));                 // releases on death
        assert(!should_keep_combat_lock(true, true, 40.0f * 40.0f));          // releases beyond 35m
        assert(!should_keep_combat_lock(false, true, 10.0f));                 // releases on despawn
        assert(should_suppress_auto_target(true, false, false, false, true, 0, 42, true, false, false, false, false));
        assert(should_suppress_auto_target(true, false, false, false, false, 0x15, 42, true, false, false, false, false));
        assert(should_suppress_auto_target(true, false, false, false, false, 2, 42, true, false, false, false, false));
        assert(!should_suppress_auto_target(true, false, false, false, false, 0, 42, true, false, false, false, false));

        // [F] Loot: quick-loot args (0x15, 1) + stale state-0x15 reset when DlgLooting is closed.
        assert(should_reset_stale_loot_state(0x15, false));
        assert(!should_reset_stale_loot_state(0x15, true));
        assert(!should_reset_stale_loot_state(0, false));
        int ea = 0, eg = 0;
        execute_args_for_interact(0x15, ea, eg);
        assert(ea == 0x15 && eg == 1);
        execute_args_for_interact(4, ea, eg);
        assert(ea == 4 && eg == 0);

        // One-shot talk-grace refresh on delayed SM_DIALOG_WINDOW arrival (within 2000ms only).
        assert(should_refresh_talk_grace(true, 1000, 1000));
        assert(should_refresh_talk_grace(true, 1400, 1000));
        assert(should_refresh_talk_grace(true, 3000, 1000));
        assert(!should_refresh_talk_grace(true, 3001, 1000));
        assert(!should_refresh_talk_grace(false, 1200, 1000));
        assert(!should_refresh_talk_grace(true, 1200, 0));
        assert(!should_refresh_talk_grace(true, 900, 1000));
    }

    // 4a. Targetless [F] mouse-forward suppression, modifier-aware nav block & CloseTrace mov_mask formatting.
    {
        using namespace quest_dialog::safety;
        using namespace native_keymap::logic;
        // Arrival grace suppresses LMB+RMB briefly after [F]/AFHInteract, then releases cleanly.
        assert(should_suppress_mouse_forward(true, true, false, false, 1100, 1000, false, false, false, false));
        assert(!should_suppress_mouse_forward(true, true, false, false, 1350, 1000, false, false, false, false));
        // Clicking dlg_dialog or AFHInteract while panning with RMB never fires TriggerMouseForward.
        assert(should_suppress_mouse_forward(true, true, false, false, 5000, 1000, true, true, false, false));
        assert(should_suppress_mouse_forward(true, true, false, false, 5000, 1000, false, false, true, false));
        assert(should_suppress_mouse_forward(true, true, false, false, 5000, 1000, true, false, false, true));
        // cursor_over_dialog only applies when dialog_open is true; 3D-world LMB+RMB walks away normally.
        assert(!should_suppress_mouse_forward(true, true, false, false, 5000, 1000, false, true, false, false));
        assert(!should_suppress_mouse_forward(true, true, false, false, 5000, 1000, true, false, false, false));
        // Focus, foreground, in-game, and modal gates override suppression.
        assert(!should_suppress_mouse_forward(false, true, false, false, 1100, 1000, true, true, true, true));
        assert(!should_suppress_mouse_forward(true, false, false, false, 1100, 1000, true, true, true, true));
        assert(!should_suppress_mouse_forward(true, true, true, false, 1100, 1000, true, true, true, true));
        assert(!should_suppress_mouse_forward(true, true, false, true, 1100, 1000, true, true, true, true));

        // Modifier-aware nav movement blocking matches Game.dll 0x171fa8..0x171fe5.
        assert(key_spec_blocks_movement(KeySpec{'W', 0}, 0, true));
        assert(key_spec_blocks_movement(KeySpec{'W', 0}, KM_SHIFT, true));
        assert(!key_spec_blocks_movement(KeySpec{'W', 0}, 0, false));
        assert(!key_spec_blocks_movement(KeySpec{0, 0}, 0, true));
        assert(!key_spec_blocks_movement(KeySpec{'W', KM_ALT}, 0, true));
        assert(key_spec_blocks_movement(KeySpec{'W', KM_ALT}, KM_ALT, true));
        assert(key_spec_blocks_movement(KeySpec{'W', KM_ALT}, KM_ALT | KM_CTRL, true));

        // CloseTrace formats k=0x... only when mov_mask != 0.
        CloseTrace tr{};
        CloseRecord r1{};
        r1.caller_rva = 0x59d7a; r1.exit_rva = 0xba4f; r1.chg_rva = 0x84b8;
        r1.dt_ms = 9828; r1.flags = 0x10; r1.state = 3; r1.substate = 2; r1.posture = 0;
        r1.dialog_npc = 80717; r1.selected = 0; r1.mov_mask = MOV_LMB | MOV_RMB;
        tr.push(r1);
        CloseRecord r2 = r1;
        r2.mov_mask = 0;
        tr.push(r2);
        char buf[640]{};
        tr.format(buf, sizeof buf);
        assert(std::strcmp(buf,
            "0x59d7a<-0xba4f<-0x84b8@9828ms[st=3,sub=2,p=0,f=0x10,npc=80717,sel=0,k=0x6000];"
            "0x59d7a<-0xba4f<-0x84b8@9828ms[st=3,sub=2,p=0,f=0x10,npc=80717,sel=0]") == 0);
    }

    // 4b. Addon lifecycle logic: worker wakeup & AddonLog sanitization.
    {
        using namespace addon_lifecycle::logic;
        WakeTracker tr{};
        // Unloaded Lua, empty queue, or null thread handle never wakes and resets stall count.
        assert(!should_wake_worker(tr, false, 5, 0x100));
        assert(!should_wake_worker(tr, true, 0, 0x100));
        assert(!should_wake_worker(tr, true, 5, 0));
        // Fresh worker handle with queued events wakes immediately (fixes AddonTick restart without SetEvent).
        assert(should_wake_worker(tr, true, 3, 0x200));
        assert(tr.last_thread == 0x200 && tr.stalled_ticks == 0);
        // Same worker handle wakes every 2 consecutive ticks if queue remains non-empty.
        assert(!should_wake_worker(tr, true, 3, 0x200));
        assert(should_wake_worker(tr, true, 3, 0x200));
        assert(!should_wake_worker(tr, true, 3, 0x200));
        // Queue draining resets stall count cleanly.
        assert(!should_wake_worker(tr, true, 0, 0x200));
        assert(tr.stalled_ticks == 0);
        // New worker handle after restart wakes immediately again.
        assert(should_wake_worker(tr, true, 1, 0x300));

        char buf[16]{};
        sanitize_log_message("Lua\r\n\terr\x01!\n  ", 14, buf, sizeof buf);
        assert(std::strcmp(buf, "Lua err!") == 0);
        sanitize_log_message("0123456789abcdefXYZ", 19, buf, sizeof buf);
        assert(std::strcmp(buf, "0123456789abcde") == 0);
        sanitize_log_message(nullptr, 10, buf, sizeof buf);
        assert(buf[0] == 0);

        // 1.3.113 AddonDialog::Init lazy-dialog pending queue state transitions (dedup, destroy cancel, epoch drop).
        {
            using namespace plugin_dialogs;
            logic::PendingQueues q{};
            assert(q.enqueue_init("AFUIOptions", 1));
            assert(q.enqueue_init("AFUIOptions", 1)); // dedup
            assert(q.inits.size() == 1 && q.has_init("AFUIOptions", 1));
            assert(!q.has_init("AFUIOptions", 2));
            assert(q.enqueue_destroy("AFUIOptions", 1)); // cancels pending init
            assert(!q.has_init("AFUIOptions", 1) && q.has_destroy("AFUIOptions", 1));
            assert(!q.enqueue_init("AFUIOptions", 1)); // blocked while destroy pending
            auto db = q.take_destroys();
            assert(db.size() == 1 && db[0].name == "AFUIOptions" && q.destroys.empty());
            assert(q.enqueue_init("AFUIOptions", 1, 3)); // allowed again after destroy drained
            auto ib = q.take_inits();
            assert(ib.size() == 1 && ib[0].tries == 3 && q.inits.empty());
            // Bounded capacity guard (32 entries).
            for (int i = 0; i < int(MAX_PENDING_INITS); ++i) {
                char nm[32]{};
                std::snprintf(nm, sizeof nm, "Lazy%d", i);
                assert(q.enqueue_init(nm, 1));
            }
            assert(!q.enqueue_init("LazyOverflow", 1));
            assert(q.inits.size() == MAX_PENDING_INITS);
        }

        // 1.3.114 aion2_shortcuts UI-thread marshaling & pending-toggle queue checks.
        {
            using namespace aion2_shortcuts;
            // Unknown UI thread ID (0) must NEVER take the inline fast path.
            assert(!logic::should_run_inline(100, 0));
            assert(!logic::should_run_inline(0, 0));
            assert(!logic::should_run_inline(100, 200));
            assert(logic::should_run_inline(200, 200));
            assert(allowed_toggle_dialog(229) && allowed_toggle_dialog(27) && allowed_toggle_dialog(333));
            assert(!allowed_toggle_dialog(0) && !allowed_toggle_dialog(999));

            logic::PendingToggleQueue tq{};
            assert(tq.empty() && tq.size() == 0);
            assert(tq.enqueue(229));
            assert(tq.enqueue(174));
            assert(tq.enqueue(229)); // dedup preserves FIFO order
            assert(tq.size() == 2);
            auto batch = tq.take();
            assert(tq.empty() && batch.size() == 2 && batch[0] == 229 && batch[1] == 174);
            assert(tq.enqueue(229)); // allowed again after drain
            // Bounded capacity check (16 distinct entries).
            for (int i = 1; i < int(logic::MAX_PENDING_TOGGLES); ++i) {
                assert(tq.enqueue(1000 + i));
            }
            assert(!tq.enqueue(2000));
            assert(tq.size() == logic::MAX_PENDING_TOGGLES);

            // Off-UI-thread enqueue vs UI-thread fast-path routing test (multi-threaded).
            std::mutex mtx;
            logic::PendingToggleQueue mtq{};
            std::vector<int> fired;
            const DWORD ui_tid = GetCurrentThreadId();
            auto dispatch_sim = [&](int id, DWORD known_ui_tid) {
                if (logic::should_run_inline(GetCurrentThreadId(), known_ui_tid)) {
                    fired.push_back(id);
                    return true;
                }
                std::lock_guard<std::mutex> lock(mtx);
                return mtq.enqueue(id);
            };
            assert(dispatch_sim(229, 0)); // unknown ui_tid -> queued, NOT run inline
            assert(fired.empty() && mtq.size() == 1);
            std::thread worker([&]() {
                assert(dispatch_sim(174, ui_tid)); // off-UI thread -> queued
                assert(dispatch_sim(27, ui_tid));
            });
            worker.join();
            assert(fired.empty() && mtq.size() == 3);
            std::vector<int> drained;
            {
                std::lock_guard<std::mutex> lock(mtx);
                drained = mtq.take();
            }
            for (int id : drained) fired.push_back(id);
            assert(fired.size() == 3 && fired[0] == 229 && fired[1] == 174 && fired[2] == 27);
            assert(dispatch_sim(30, ui_tid)); // on-UI thread -> runs inline immediately
            assert(fired.size() == 4 && fired[3] == 30 && mtq.empty());
        }

        // 1.3.114 nameplate_self_guard rel32 bounds, patch bytes & live in-process stub execution.
        {
            using namespace nameplate_self_guard::logic;
            assert(fits_rel32(0x100000000ULL, 0x100000000ULL));
            assert(fits_rel32(0x100000000ULL, 0x100000000ULL + uint64_t(INT32_MAX)));
            assert(fits_rel32(0x100000000ULL, 0x100000000ULL - uint64_t(int64_t(INT32_MAX) + 1)));
            assert(!fits_rel32(0x100000000ULL, 0x100000000ULL + uint64_t(INT32_MAX) + 1));
            assert(!fits_rel32(0x100000000ULL, 0x100000000ULL - uint64_t(int64_t(INT32_MAX) + 2)));

            unsigned char patch[PATCH_LEN]{};
            assert(!write_jmp_nop3(patch, 0x100000000ULL, 0x200000000ULL));
            assert(write_jmp_nop3(patch, 0x100000000ULL, 0x100000040ULL));
            assert(patch[0] == 0xe9 && patch[5] == 0x90 && patch[6] == 0x90 && patch[7] == 0x90);
            int32_t disp = 0;
            std::memcpy(&disp, patch + 1, 4);
            assert(disp == 0x3b);

            struct StubProbe {
                uintptr_t hit_counter = 0;
                uintptr_t branch = 0;
                uintptr_t observed_rax = 0;
                uintptr_t observed_rcx = 0;
                uintptr_t observed_rsp = 0;
                uintptr_t expected_rsp = 0;
                uintptr_t observed_zf = 0;
            } probe{};

            auto* page = static_cast<unsigned char*>(
                VirtualAlloc(nullptr, 0x1000, MEM_RESERVE | MEM_COMMIT, PAGE_READWRITE));
            assert(page != nullptr);
            unsigned char* stub = page;
            unsigned char* pad_resume = page + 0x100;
            unsigned char* pad_epilogue = page + 0x180;
            unsigned char* caller = page + 0x200;

            const size_t stub_len = emit_stub(
                stub,
                reinterpret_cast<uintptr_t>(pad_resume),
                reinterpret_cast<uintptr_t>(pad_epilogue),
                reinterpret_cast<uintptr_t>(&probe.hit_counter));
            assert(stub_len > 0 && stub_len <= 64);

            auto write_u64 = [](unsigned char*& p, uintptr_t v) { std::memcpy(p, &v, 8); p += 8; };
            auto write_bs = [](unsigned char*& p, std::initializer_list<unsigned char> bs) { for (auto b : bs) *p++ = b; };

            // pad_resume: r11 holds &probe; record branch=1, rax, rcx, rsp, then pop rbx/r12 and ret.
            {
                unsigned char* p = pad_resume;
                write_bs(p, {0x49, 0xc7, 0x43, 0x08, 0x01, 0x00, 0x00, 0x00}); // mov qword [r11+0x08], 1
                write_bs(p, {0x49, 0x89, 0x43, 0x10});                         // mov [r11+0x10], rax
                write_bs(p, {0x49, 0x89, 0x4b, 0x18});                         // mov [r11+0x18], rcx
                write_bs(p, {0x49, 0x89, 0x63, 0x20});                         // mov [r11+0x20], rsp
                write_bs(p, {0xc3});                                           // ret
            }
            // pad_epilogue: r11 holds &probe; record branch=2, ZF, rax, rsp, then ret.
            {
                unsigned char* p = pad_epilogue;
                write_bs(p, {0x0f, 0x94, 0xc2, 0x0f, 0xb6, 0xd2});             // setz dl; movzx edx, dl
                write_bs(p, {0x49, 0x89, 0x53, 0x30});                         // mov [r11+0x30], rdx
                write_bs(p, {0x49, 0xc7, 0x43, 0x08, 0x02, 0x00, 0x00, 0x00}); // mov qword [r11+0x08], 2
                write_bs(p, {0x49, 0x89, 0x43, 0x10});                         // mov [r11+0x10], rax
                write_bs(p, {0x49, 0x89, 0x63, 0x20});                         // mov [r11+0x20], rsp
                write_bs(p, {0xc3});                                           // ret
            }
            // caller(rcx=fake_rax, rdx=&probe): stores rsp in probe.expected_rsp, sets r11=rdx, rax=rcx,
            // jumps to stub (so stub->pad returns directly back to caller's caller!).
            {
                unsigned char* p = caller;
                write_bs(p, {0x49, 0x89, 0xd3});                               // mov r11, rdx
                write_bs(p, {0x49, 0x89, 0x63, 0x28});                         // mov [r11+0x28], rsp
                write_bs(p, {0x48, 0x89, 0xc8});                               // mov rax, rcx
                write_bs(p, {0x48, 0xb9});                                     // mov rcx, stub
                write_u64(p, reinterpret_cast<uintptr_t>(stub));
                write_bs(p, {0xff, 0xe1});                                     // jmp rcx
            }
            DWORD prior = 0;
            assert(VirtualProtect(page, 0x1000, PAGE_EXECUTE_READ, &prior) != 0);
            FlushInstructionCache(GetCurrentProcess(), page, 0x1000);
            using CallerFn = void(*)(uintptr_t, StubProbe*);
            auto fn = reinterpret_cast<CallerFn>(caller);

            fn(0, &probe);
            assert(probe.branch == 2 && probe.hit_counter == 1 && probe.observed_rax == 0
                   && probe.observed_zf == 1 && probe.observed_rsp == probe.expected_rsp);

            uintptr_t sentinel = 0x123456789abcdef0ULL;
            probe.branch = 0; probe.observed_rax = 0; probe.observed_rcx = 0;
            probe.observed_rsp = 0; probe.expected_rsp = 0; probe.observed_zf = 0;
            fn(sentinel, &probe);
            assert(probe.branch == 1 && probe.hit_counter == 1 && probe.observed_rax == sentinel
                   && probe.observed_rsp == probe.expected_rsp
                   && probe.observed_rcx == probe.expected_rsp + 0x210);
            assert(VirtualFree(page, 0, MEM_RELEASE) != 0);
        }

        // 1.3.111 addon->dialogs span validation, exact name match, and reload swap disp math.
        size_t cnt = 99;
        assert(!valid_dialog_span(0, 0x100, cnt) && cnt == 0);
        assert(!valid_dialog_span(0x200, 0x200, cnt) && cnt == 0);
        assert(!valid_dialog_span(0x200, 0x1f8, cnt) && cnt == 0);
        assert(!valid_dialog_span(0x200, 0x204, cnt) && cnt == 0);
        assert(!valid_dialog_span(0x200, 0x10208, cnt) && cnt == 0);
        assert(valid_dialog_span(0x200, 0x218, cnt) && cnt == 3);
        assert(exact_name_match("RelicCalc", 9, "RelicCalc", 9));
        assert(!exact_name_match("RelicCalc", 9, "reliccalc", 9));
        assert(!exact_name_match("RelicCalc", 9, "Relic", 5));
        assert(!exact_name_match(nullptr, 0, "", 0));
        assert(rel32_disp(RVA_RELOAD_DESTROY_CALL + 5, RVA_STOP_WORKER_FN) == -0x5e29);
        assert(rel32_disp(RVA_RELOAD_STOP_CALL + 5, RVA_DESTROY_ALL_DLGS_ENTRY) == -0x4881);
    }

    // 4c. 1.3.70 Mouse-move / idle WM_INPUT zero-overhead subclass filtering (Proton/Linux & high-Hz mouse fix).
    {
        using namespace quest_dialog::input;
        struct Probe {
            int in_game_calls = 0;
            int fg_calls = 0;
            int dlg_calls = 0;
            int mods_calls = 0;
            int binds_calls = 0;
            int focus_calls = 0;
            int modal_calls = 0;
            int manual_calls = 0;
            int interact_calls = 0;
            int dlg_act_calls = 0;
            int bot_calls = 0;
            int key_up_calls = 0;
            bool in_game_val = true;
            bool fg_val = true;
            bool dlg_val = false;
            bool dlg_keys_val = true;
            bool interact_ret = true;
            bool dlg_act_ret = true;
            uint8_t mods_val = 0;
            native_keymap::logic::Bindings binds = native_keymap::logic::defaults();
        };
        static Probe* gp = nullptr;
        Probe p{};
        p.binds.bot_cmd[0][0] = {VK_F5, 0};
        gp = &p;

        Hooks hooks{};
        hooks.in_game = []() { ++gp->in_game_calls; return gp->in_game_val; };
        hooks.foreground = []() { ++gp->fg_calls; return gp->fg_val; };
        hooks.dialog_open = []() { ++gp->dlg_calls; return gp->dlg_val; };
        hooks.dialog_keys_enabled = []() { return gp->dlg_keys_val; };
        hooks.text_input_focused = []() { ++gp->focus_calls; return false; };
        hooks.modal_blocking = []() { ++gp->modal_calls; return false; };
        hooks.current_mods = []() { ++gp->mods_calls; return gp->mods_val; };
        hooks.get_bindings = []() { ++gp->binds_calls; return gp->binds; };
        hooks.on_manual_input = []() { ++gp->manual_calls; };
        hooks.on_dialog_action = [](Action, WPARAM) { ++gp->dlg_act_calls; return gp->dlg_act_ret; };
        hooks.on_interact_key = []() { ++gp->interact_calls; return gp->interact_ret; };
        hooks.on_key_up = [](WPARAM) { ++gp->key_up_calls; };
        hooks.on_bot_cmd = [](int idx) { ++gp->bot_calls; return idx == 0; };

        State st{};
        // High-frequency mouse/cursor/paint messages must short-circuit with ZERO hook / VirtualQuery / IPC calls.
        const UINT ignored[] = {
            WM_MOUSEMOVE, WM_INPUT, WM_SETCURSOR, WM_NCHITTEST,
            WM_MOUSEWHEEL, WM_LBUTTONUP, WM_RBUTTONUP, WM_PAINT, WM_TIMER, WM_NCMOUSEMOVE
        };
        for (UINT ev : ignored) {
            assert(!is_relevant_message(ev));
            assert(!filter_message(st, hooks, ev, 0, 0));
        }
        assert(p.in_game_calls == 0 && p.fg_calls == 0 && p.dlg_calls == 0
               && p.mods_calls == 0 && p.binds_calls == 0 && p.focus_calls == 0
               && p.modal_calls == 0 && p.manual_calls == 0);

        // WM_ACTIVATEAPP(1) (reactivation) must not invoke in_game or bindings.
        assert(!filter_message(st, hooks, WM_ACTIVATEAPP, 1, 0));
        assert(p.in_game_calls == 0 && p.binds_calls == 0 && p.key_up_calls == 0);

        // Mouse button clicks track manual target input without calling current_mods or read_live().
        assert(!filter_message(st, hooks, WM_LBUTTONDOWN, MK_LBUTTON, 0));
        assert(!filter_message(st, hooks, WM_RBUTTONDOWN, MK_RBUTTON, 0));
        assert(p.manual_calls == 2 && p.mods_calls == 0 && p.binds_calls == 0);

        // WM_CHAR with dialog closed must never call current_mods or read_live().
        assert(!filter_message(st, hooks, WM_CHAR, L'a', 0));
        assert(p.mods_calls == 0 && p.binds_calls == 0);

        // WM_KEYDOWN 'F' invokes interact and adds held state; WM_CHAR swallows 'f' via held state;
        // WM_KEYUP clears held state without calling foreground/dialog_open/mods/bindings.
        assert(filter_message(st, hooks, WM_KEYDOWN, 'F', 0));
        assert(p.interact_calls == 1 && st.has_vk('F'));
        const int binds_before_char = p.binds_calls;
        assert(filter_message(st, hooks, WM_CHAR, L'f', 0));
        assert(p.binds_calls == binds_before_char);
        const int fg_before_up = p.fg_calls, dlg_before_up = p.dlg_calls,
                  mods_before_up = p.mods_calls, binds_before_up = p.binds_calls;
        assert(filter_message(st, hooks, WM_KEYUP, 'F', 0));
        assert(!st.has_vk('F') && p.key_up_calls == 1);
        assert(p.fg_calls == fg_before_up && p.dlg_calls == dlg_before_up
               && p.mods_calls == mods_before_up && p.binds_calls == binds_before_up);

        // Companion command keybind still dispatches cleanly.
        assert(filter_message(st, hooks, WM_KEYDOWN, VK_F5, 0));
        assert(p.bot_calls == 1 && st.has_vk(VK_F5));
        assert(filter_message(st, hooks, WM_KEYUP, VK_F5, 0));

        // Open NPC dialogue: stray WM_CHAR '1' swallowed without read_live(); bound 'f' swallowed via read_live().
        p.dlg_val = true;
        const int binds_before_digit = p.binds_calls;
        assert(filter_message(st, hooks, WM_CHAR, L'1', 0));
        assert(p.binds_calls == binds_before_digit);
        assert(filter_message(st, hooks, WM_CHAR, L'f', 0));
        assert(p.binds_calls == binds_before_digit + 1);
        assert(!filter_message(st, hooks, WM_CHAR, L'x', 0));
        assert(filter_message(st, hooks, WM_KEYDOWN, '1', 0));
        assert(p.dlg_act_calls == 1 && st.has_vk('1'));
        assert(!filter_message(st, hooks, WM_KILLFOCUS, 0, 0));
        assert(!st.has_vk('1'));
        gp = nullptr;

        // camera_turn_fix held-button bitmask helper checks (incl. synthetic wParam=0 presses & chords).
        using namespace camera_turn_fix::logic;
        assert(button_down_bits(WM_LBUTTONDOWN, 0) == MK_LBUTTON);
        assert(button_down_bits(WM_RBUTTONDOWN, MK_LBUTTON | MK_RBUTTON) == (MK_LBUTTON | MK_RBUTTON));
        assert(button_down_bits(WM_MBUTTONDOWN, 0) == MK_MBUTTON);
        assert(button_down_bits(WM_XBUTTONDOWN, MAKEWPARAM(0, XBUTTON1)) == MK_XBUTTON1);
        assert(button_down_bits(WM_XBUTTONDOWN, MAKEWPARAM(0, XBUTTON2)) == MK_XBUTTON2);
        assert(button_up_bits(MK_LBUTTON) == MK_LBUTTON);
        assert(button_up_bits(0) == 0);
    }

    // 5. Verify exact Game.dll prologue & call-site byte guards when Game.dll path is provided.
    if (argc >= 2) {
        std::vector<unsigned char> pe;
        assert(read_file_bytes(argv[1], pe));
        // CGame::ProcessWindowMessage (0x29400) & all 3 call sites (0x1b53e, 0x565d1, 0x56606).
        const unsigned char p_wndproc[] = {0x48, 0x8b, 0xc4, 0x48, 0x81, 0xec, 0x48, 0x05, 0x00, 0x00, 0x48, 0x89, 0x58, 0xf8};
        const unsigned char c_1b53e[]   = {0xe8, 0xbd, 0xde, 0x00, 0x00};
        const unsigned char c_565d1[]   = {0xe8, 0x2a, 0x2e, 0xfd, 0xff};
        const unsigned char c_56606[]   = {0xe8, 0xf5, 0x2d, 0xfd, 0xff};
        assert(check_pe_bytes(pe, 0x29400, p_wndproc, sizeof p_wndproc));
        assert(check_pe_bytes(pe, 0x1b53e, c_1b53e, sizeof c_1b53e));
        assert(check_pe_bytes(pe, 0x565d1, c_565d1, sizeof c_565d1));
        assert(check_pe_bytes(pe, 0x56606, c_56606, sizeof c_56606));

        // action_interact native guards.
        const unsigned char p_select[]  = {0x44, 0x89, 0x4c, 0x24, 0x20, 0x48, 0x89, 0x4c, 0x24, 0x08};
        const unsigned char p_exec[]    = {0x4c, 0x8b, 0xdc, 0x48, 0x81, 0xec, 0x88, 0x02, 0x00, 0x00};
        const unsigned char p_action[]  = {0x48, 0x83, 0xec, 0x28, 0x48, 0x89, 0x5c, 0x24, 0x30, 0x48};
        const unsigned char p_angles[]  = {0x40, 0x53, 0x48, 0x81, 0xec, 0x80, 0x00, 0x00, 0x00, 0x8b};
        const unsigned char p_attack[]  = {0x48, 0x83, 0xec, 0x38, 0x48, 0x89, 0x6c, 0x24, 0x48, 0x48};
        const unsigned char p_dead[]    = {0x40, 0x53, 0x48, 0x83, 0xec, 0x20, 0x48, 0x85, 0xc9, 0x48};
        const unsigned char p_npctpl[]  = {0x48, 0x83, 0xec, 0x48, 0x85, 0xd2, 0x48, 0x89, 0x5c, 0x24};
        const unsigned char p_lootall[] = {0x40, 0x53, 0x48, 0x83, 0xec, 0x20, 0x48, 0x8b, 0x1d, 0xcb};
        assert(check_pe_bytes(pe, 0x148d20, p_select, sizeof p_select));
        assert(check_pe_bytes(pe, 0x52e70,  p_exec,   sizeof p_exec));
        assert(check_pe_bytes(pe, 0x4d4c0,  p_action, sizeof p_action));
        assert(check_pe_bytes(pe, 0x1c2740, p_angles, sizeof p_angles));
        assert(check_pe_bytes(pe, 0x1e7a50, p_attack, sizeof p_attack));
        assert(check_pe_bytes(pe, 0x148b40, p_dead,   sizeof p_dead));
        assert(check_pe_bytes(pe, 0xa17ad0, p_npctpl, sizeof p_npctpl));
        assert(check_pe_bytes(pe, 0x175260, p_lootall, sizeof p_lootall));

        // 1.3.53 native Key Mapping guards (CanShareKey 0x6fc803, CanInsertKeyMap 0x16ed11/0x16eee5, BindTriggerKey 0x1708f0).
        const unsigned char c_share[]  = {0xe8, 0xa8, 0x2f, 0xa7, 0xff};
        const unsigned char c_ins1[]   = {0xe8, 0x1a, 0x08, 0x00, 0x00};
        const unsigned char c_ins2[]   = {0xe8, 0x46, 0x06, 0x00, 0x00};
        const unsigned char p_bind[]   = {0x48, 0x83, 0xec, 0x48, 0x48, 0x85, 0xc9};
        assert(check_pe_bytes(pe, 0x6fc803, c_share, sizeof c_share));
        assert(check_pe_bytes(pe, 0x16ed11, c_ins1,  sizeof c_ins1));
        assert(check_pe_bytes(pe, 0x16eee5, c_ins2,  sizeof c_ins2));
        assert(check_pe_bytes(pe, 0x1708f0, p_bind,  sizeof p_bind));

        // 1.3.55 SM_DIALOG_WINDOW talk-state guards (0x5d2ee -> call 0xb000, ChangeState prologue 0xb000).
        const unsigned char c_talk[]  = {0xe8, 0x0d, 0xdd, 0xfa, 0xff};
        const unsigned char p_state[] = {0x66, 0x44, 0x89, 0x4c, 0x24, 0x20, 0x44, 0x89, 0x44, 0x24};
        assert(check_pe_bytes(pe, 0x5d2ee, c_talk,  sizeof c_talk));
        assert(check_pe_bytes(pe, 0xb000,  p_state, sizeof p_state));

        // 1.3.56 UpdateStateTalk (0x54690) keepalive guards (0x546db -> call 0x43b60, HasValidTargetForCurrentState prologue 0x43b60).
        const unsigned char c_talk_chk[] = {0xe8, 0x80, 0xf4, 0xfe, 0xff};
        const unsigned char p_valid_tg[] = {0x48, 0x83, 0xec, 0x28, 0x8b, 0x81, 0xe8, 0x17, 0x00, 0x00};
        assert(check_pe_bytes(pe, 0x546db, c_talk_chk, sizeof c_talk_chk));
        assert(check_pe_bytes(pe, 0x43b60, p_valid_tg, sizeof p_valid_tg));

        // 1.3.57..1.3.58 CloseAllNpcDialogs (0x53970) + OnExitState (0x59a40) + ExitState (0x600d0) + ChangeState (0xb000) unwind guards.
        const unsigned char c_close_tr[] = {0xe8, 0x49, 0x42, 0xfd, 0xff};
        const unsigned char p_close_fn[] = {0x48, 0x83, 0xec, 0x48, 0x83, 0xb9, 0xa8, 0x14, 0x00, 0x00, 0x00, 0x48};
        const unsigned char p_close_al[] = {0x48, 0x83, 0xec, 0x48};
        const unsigned char p_on_exit[]  = {0x4c, 0x8b, 0xdc, 0x48, 0x81, 0xec, 0x78, 0x04, 0x00, 0x00};
        const unsigned char c_on_exit[]  = {0xe8, 0xf6, 0x9b, 0xff, 0xff};
        const unsigned char p_exit_st[]  = {0x48, 0x8b, 0xc4, 0x48, 0x83, 0xec, 0x68};
        const unsigned char c_exit_st[]  = {0xe8, 0x43, 0x99, 0xff, 0xff};
        const unsigned char p_chg_full[] = {
            0x66, 0x44, 0x89, 0x4c, 0x24, 0x20, 0x44, 0x89, 0x44, 0x24, 0x18,
            0x48, 0x8b, 0xc4, 0x48, 0x81, 0xec, 0xf8, 0x04, 0x00, 0x00
        };
        const unsigned char c_chg_exit[] = {0xe8, 0x81, 0x46, 0x05, 0x00};
        assert(check_pe_bytes(pe, 0x53992, c_close_tr, sizeof c_close_tr));
        assert(check_pe_bytes(pe, 0x27be0, p_close_fn, sizeof p_close_fn));
        assert(check_pe_bytes(pe, 0x53970, p_close_al, sizeof p_close_al));
        assert(check_pe_bytes(pe, 0x59a40, p_on_exit,  sizeof p_on_exit));
        assert(check_pe_bytes(pe, 0x59d75, c_on_exit,  sizeof c_on_exit));
        assert(check_pe_bytes(pe, 0x600d0, p_exit_st,  sizeof p_exit_st));
        assert(check_pe_bytes(pe, 0x600f8, c_exit_st,  sizeof c_exit_st));
        assert(check_pe_bytes(pe, 0xb000,  p_chg_full, sizeof p_chg_full));
        assert(check_pe_bytes(pe, 0xba4a,  c_chg_exit, sizeof c_chg_exit));

        // 1.3.106+ PollMovementKeys (0x171ee0) -> TriggerMouseForward (0x172009 -> 0x171dd0),
        // edge cancel (0x172154 -> 0x172ac0 -> 0x172b50 -> 0x83d0 -> 0x84a2 -> 0x84b3/0x84bf),
        // and held cancel (0x17227b -> 0x71ee0 -> 0x71f76/0x71f82) byte guards.
        const unsigned char c_mf_poll[]  = {0xe8, 0xc2, 0xfd, 0xff, 0xff};
        const unsigned char p_mf_fn[]    = {0x48, 0x83, 0xec, 0x28, 0x48, 0x89, 0x5c, 0x24, 0x40, 0x8b};
        const unsigned char c_mv_edge[]  = {0xe8, 0x67, 0x09, 0x00, 0x00};
        const unsigned char p_mv_ac0[]   = {0x48, 0x83, 0xec, 0x38, 0x48, 0x8b, 0x05, 0x05, 0x9b, 0x19, 0x01};
        const unsigned char c_mv_83d0[]  = {0xe8, 0x7b, 0x58, 0xe9, 0xff};
        const unsigned char p_83d0[]     = {0x48, 0x8b, 0xc4, 0x48, 0x81, 0xec, 0x08, 0x01, 0x00, 0x00};
        const unsigned char b_84a2[]     = {
            0x33, 0xc9, 0x45, 0x33, 0xc9, 0x45, 0x33, 0xc0,
            0x89, 0x4c, 0x24, 0x20, 0x48, 0x8b, 0xcb, 0x33, 0xd2,
            0xe8, 0x48, 0x2b, 0x00, 0x00,                         // call 0xb000 (ret 0x84b8)
            0x48, 0x8d, 0x0d, 0x11, 0x41, 0x30, 0x01,
            0xe8, 0xac, 0xb4, 0x04, 0x00                          // call 0x53970
        };
        const unsigned char c_mv_held[]  = {0xe8, 0x60, 0xfc, 0xef, 0xff};
        const unsigned char p_71ee0[]    = {0x48, 0x8b, 0xc4, 0x48, 0x81, 0xec, 0x08, 0x01, 0x00, 0x00};
        const unsigned char c_71f76[]    = {0xe8, 0x85, 0x90, 0xf9, 0xff};
        const unsigned char c_71f82[]    = {0xe8, 0xe9, 0x19, 0xfe, 0xff};
        assert(check_pe_bytes(pe, 0x172009, c_mf_poll, sizeof c_mf_poll));
        assert(check_pe_bytes(pe, 0x171dd0, p_mf_fn,   sizeof p_mf_fn));
        assert(check_pe_bytes(pe, 0x172154, c_mv_edge, sizeof c_mv_edge));
        assert(check_pe_bytes(pe, 0x172ac0, p_mv_ac0,  sizeof p_mv_ac0));
        assert(check_pe_bytes(pe, 0x172b50, c_mv_83d0, sizeof c_mv_83d0));
        assert(check_pe_bytes(pe, 0x83d0,   p_83d0,    sizeof p_83d0));
        assert(check_pe_bytes(pe, 0x84a2,   b_84a2,    sizeof b_84a2));
        assert(check_pe_bytes(pe, 0x17227b, c_mv_held, sizeof c_mv_held));
        assert(check_pe_bytes(pe, 0x71ee0,  p_71ee0,   sizeof p_71ee0));
        assert(check_pe_bytes(pe, 0x71f76,  c_71f76,   sizeof c_71f76));
        assert(check_pe_bytes(pe, 0x71f82,  c_71f82,   sizeof c_71f82));
        size_t jt_86a0_off = 0;
        assert(rva_to_file_offset(pe, 0x86a0 + 2 * 4, jt_86a0_off));
        uint32_t st3_tgt = 0;
        std::memcpy(&st3_tgt, pe.data() + jt_86a0_off, 4);
        assert(st3_tgt == 0x84a2u);

        // 1.3.60 Shift+F1 DlgBuilderDev::CanShowTooltip (Game.dll+0x65c590) null-deref guard.
        const unsigned char p_bdev_tip[] = {0x48, 0x83, 0xec, 0x28, 0x48, 0x8b, 0x4a, 0x20, 0x44, 0x8b, 0x41, 0x08};
        assert(check_pe_bytes(pe, 0x65c590, p_bdev_tip, sizeof p_bdev_tip));

        // Stock 20-slot plugin dialog pool (0x20e..0x221) byte guard at AddonDialog::Create (0x635085, 36 bytes).
        assert(check_pe_bytes(pe, plugin_dialogs::CREATE_LOOP_RVA,
                              plugin_dialogs::EXPECTED_CREATE_LOOP,
                              sizeof plugin_dialogs::EXPECTED_CREATE_LOOP));

        // 1.3.114 Nameplate self-guard (Game.dll + 0x96165e) live byte-guards & non-overlap check.
        {
            using namespace nameplate_self_guard::logic;
            assert(check_pe_bytes(pe, CALL_SITE,     EXPECTED_CALL_SITE, sizeof EXPECTED_CALL_SITE));
            assert(check_pe_bytes(pe, SITE,          EXPECTED_SITE,      sizeof EXPECTED_SITE));
            assert(check_pe_bytes(pe, SKIP_EPILOGUE, EXPECTED_EPILOGUE,  sizeof EXPECTED_EPILOGUE));
            // Confirm [0x96165e, 0x961666) does not overlap quest_targets 0x9633e5 or any other 0x96xxxx hook.
            const size_t patch_end = SITE + PATCH_LEN;
            assert(patch_end == RESUME_COPY);
            assert(0x9633e5 >= patch_end || 0x9633e5 + 5 <= SITE);
        }

        // 1.3.114 DlgQuest quest_status denominator (Game.dll + 0x8526a5..0x8526c7, 40 -> 1000) & OnVisible slot guard.
        {
            const unsigned char quest_status_fmt[35] = {
                0x4c, 0x8d, 0x05, 0xf4, 0x53, 0x44, 0x00,
                0x48, 0x8d, 0x4c, 0x24, 0x50,
                0x44, 0x8b, 0xcf,
                0xba, 0x40, 0x00, 0x00, 0x00,
                0xc7, 0x44, 0x24, 0x20, 0x28, 0x00, 0x00, 0x00,
                0xe8, 0xda, 0x05, 0x97, 0xff,
                0xeb, 0x19,
            };
            assert(check_pe_bytes(pe, 0x8526a5, quest_status_fmt, sizeof quest_status_fmt));
            // Confirm 0x8526bd immediate is 0x28 (40) and range does not overlap quest_journal 0x855xxx/0x859xxx/0x85bxxx hooks.
            size_t imm_off = 0;
            assert(rva_to_file_offset(pe, 0x8526bd, imm_off));
            uint32_t old_cap = 0;
            std::memcpy(&old_cap, pe.data() + imm_off, 4);
            assert(old_cap == 40u);
            assert(0x8526a5 + sizeof quest_status_fmt <= 0x85526b);
            // Verify DlgQuest vtable+0x468 points to 0x849b30 (OnVisible) and prologue matches.
            size_t vt_off = 0;
            assert(rva_to_file_offset(pe, 0xcd07b8 + 0x468, vt_off));
            uint64_t vt_fn = 0;
            std::memcpy(&vt_fn, pe.data() + vt_off, 8);
            assert(vt_fn == 0x10000000ull + 0x849b30u);
        }

        // 1.3.113 Lazy LoadXMLWidget AddonDialog::Init / m_strAddonName / OnWidgetCommand byte guards.
        {
            using namespace plugin_dialogs;
            assert(check_pe_bytes(pe, ADDON_DLG_INIT_RVA,        EXPECTED_ADDON_DLG_INIT,        sizeof EXPECTED_ADDON_DLG_INIT));
            assert(check_pe_bytes(pe, ADDON_DLG_INIT_NAME_RVA,   EXPECTED_ADDON_DLG_INIT_NAME,   sizeof EXPECTED_ADDON_DLG_INIT_NAME));
            assert(check_pe_bytes(pe, ADDON_DLG_INIT_ASSIGN_RVA, EXPECTED_ADDON_DLG_INIT_ASSIGN, sizeof EXPECTED_ADDON_DLG_INIT_ASSIGN));
            assert(check_pe_bytes(pe, ADDON_BTN_INIT_RVA,        EXPECTED_ADDON_BTN_INIT,        sizeof EXPECTED_ADDON_BTN_INIT));
            assert(check_pe_bytes(pe, WIDGET_SEND_CMD_NAME_RVA,  EXPECTED_WIDGET_SEND_CMD_NAME,  sizeof EXPECTED_WIDGET_SEND_CMD_NAME));
            assert(check_pe_bytes(pe, ON_WIDGET_CMD_RVA,         EXPECTED_ON_WIDGET_CMD,         sizeof EXPECTED_ON_WIDGET_CMD));
            assert(check_pe_bytes(pe, UI_CALL_INIT_DLGS_RVA,     EXPECTED_UI_CALL_INIT_DLGS,     sizeof EXPECTED_UI_CALL_INIT_DLGS));
        }

        // 1.3.62 Keymap Trigger table expansion (235->384) guards: all 34 LEA sites + all 26 count/blob sites.
        struct LeaCheck { size_t rva; unsigned char b[7]; };
        const LeaCheck leas[] = {
            {0x16e017, {0x4c, 0x8d, 0x35, 0x52, 0xb6, 0xd3, 0x00}},
            {0x16eaba, {0x48, 0x8d, 0x05, 0xcb, 0xac, 0xd3, 0x00}},
            {0x16ebea, {0x48, 0x8d, 0x05, 0x7f, 0xaa, 0xd3, 0x00}},
            {0x16ed2a, {0x48, 0x8d, 0x35, 0x3f, 0xa9, 0xd3, 0x00}},
            {0x16ed4c, {0x48, 0x8d, 0x35, 0x1d, 0xa9, 0xd3, 0x00}},
            {0x16ee91, {0x4c, 0x8d, 0x35, 0xd8, 0xa7, 0xd3, 0x00}},
            {0x16f774, {0x48, 0x8d, 0x0d, 0xf5, 0x9e, 0xd3, 0x00}},
            {0x16fd92, {0x48, 0x8d, 0x1d, 0xd7, 0x98, 0xd3, 0x00}},
            {0x16ff04, {0x48, 0x8d, 0x0d, 0x65, 0x97, 0xd3, 0x00}},
            {0x170084, {0x4c, 0x8d, 0x35, 0xe5, 0x95, 0xd3, 0x00}},
            {0x17041d, {0x48, 0x8d, 0x3d, 0x4c, 0x92, 0xd3, 0x00}},
            {0x1705fb, {0x48, 0x8d, 0x2d, 0x8a, 0x91, 0xd3, 0x00}},
            {0x17060e, {0x4c, 0x8d, 0x35, 0x5b, 0x90, 0xd3, 0x00}},
            {0x170bbf, {0x48, 0x8d, 0x05, 0xaa, 0x8a, 0xd3, 0x00}},
            {0x170c66, {0x48, 0x8d, 0x2d, 0x03, 0x8a, 0xd3, 0x00}},
            {0x1713b3, {0x4c, 0x8d, 0x3d, 0xb6, 0x82, 0xd3, 0x00}},
            {0x171686, {0x4c, 0x8d, 0x2d, 0xe3, 0x7f, 0xd3, 0x00}},
            {0x171d3b, {0x4c, 0x8d, 0x15, 0xb6, 0x79, 0xd3, 0x00}},
            {0x171f1b, {0x4c, 0x8d, 0x3d, 0x4e, 0x77, 0xd3, 0x00}},
            {0x1723e7, {0x48, 0x8d, 0x35, 0x0a, 0x73, 0xd3, 0x00}},
            {0x172511, {0x48, 0x8d, 0x3d, 0xe0, 0x71, 0xd3, 0x00}},
            {0x1725c4, {0x4c, 0x8d, 0x3d, 0x35, 0x71, 0xd3, 0x00}},
            {0x17271a, {0x48, 0x8d, 0x35, 0xd7, 0x6f, 0xd3, 0x00}},
            {0x17283a, {0x48, 0x8d, 0x35, 0xb7, 0x6e, 0xd3, 0x00}},
            {0x314264, {0x48, 0x8d, 0x05, 0x05, 0x54, 0xb9, 0x00}},
            {0x315155, {0x48, 0x8d, 0x05, 0x14, 0x45, 0xb9, 0x00}},
            {0x42e5c4, {0x48, 0x8d, 0x05, 0xa5, 0xb0, 0xa7, 0x00}},
            {0x42e837, {0x48, 0x8d, 0x05, 0x32, 0xae, 0xa7, 0x00}},
            {0x708547, {0x4c, 0x8d, 0x25, 0x22, 0x11, 0x7a, 0x00}},
            {0x70886f, {0x48, 0x8d, 0x05, 0x5a, 0x16, 0x7b, 0x00}},
            {0x708967, {0x48, 0x8d, 0x35, 0x02, 0x0d, 0x7a, 0x00}},
            {0x708971, {0x4c, 0x8d, 0x35, 0x58, 0x15, 0x7b, 0x00}},
            {0x708e34, {0x48, 0x8d, 0x0d, 0x35, 0x08, 0x7a, 0x00}},
            {0x7099ab, {0x48, 0x8d, 0x0d, 0xbe, 0xfc, 0x79, 0x00}},
        };
        for (const auto& s : leas) assert(check_pe_bytes(pe, s.rva, s.b, 7));

        struct ImmCheck { size_t rva; uint8_t sz; unsigned char b[11]; };
        const ImmCheck imms[] = {
            {0x16e050,  6, {0x81, 0xfb, 0xeb, 0x00, 0x00, 0x00}},
            {0x16eace,  7, {0x41, 0x81, 0xfb, 0xeb, 0x00, 0x00, 0x00}},
            {0x16ec05,  6, {0x81, 0xfb, 0xeb, 0x00, 0x00, 0x00}},
            {0x16eebf,  6, {0x81, 0xf9, 0xeb, 0x00, 0x00, 0x00}},
            {0x16f157, 11, {0x48, 0x81, 0x05, 0x8e, 0xc6, 0x19, 0x01, 0x58, 0x07, 0x00, 0x00}},
            {0x16f169,  5, {0xb9, 0x58, 0x07, 0x00, 0x00}},
            {0x16f18a,  6, {0x41, 0xb8, 0x58, 0x07, 0x00, 0x00}},
            {0x16f1c8,  5, {0x3d, 0xeb, 0x00, 0x00, 0x00}},
            {0x16f1dc,  7, {0x48, 0x69, 0xd2, 0xeb, 0x00, 0x00, 0x00}},
            {0x16f3f9, 11, {0xc7, 0x84, 0x24, 0xf0, 0x01, 0x00, 0x00, 0x58, 0x07, 0x00, 0x00}},
            {0x16fb3f,  5, {0x3d, 0xeb, 0x00, 0x00, 0x00}},
            {0x1700c3,  6, {0x81, 0xff, 0xeb, 0x00, 0x00, 0x00}},
            {0x170621,  6, {0x41, 0xbf, 0xeb, 0x00, 0x00, 0x00}},
            {0x170c84,  5, {0x3d, 0xeb, 0x00, 0x00, 0x00}},
            {0x1713d8,  5, {0x3d, 0xeb, 0x00, 0x00, 0x00}},
            {0x171438,  5, {0x3d, 0xeb, 0x00, 0x00, 0x00}},
            {0x1714f8,  5, {0x3d, 0xeb, 0x00, 0x00, 0x00}},
            {0x17170d,  5, {0x3d, 0xeb, 0x00, 0x00, 0x00}},
            {0x17181b,  5, {0x3d, 0xeb, 0x00, 0x00, 0x00}},
            {0x1720aa,  6, {0x81, 0xfa, 0xeb, 0x00, 0x00, 0x00}},
            {0x1720de,  6, {0x81, 0xfa, 0xeb, 0x00, 0x00, 0x00}},
            {0x172112,  6, {0x81, 0xfa, 0xeb, 0x00, 0x00, 0x00}},
            {0x17216a,  6, {0x81, 0xfa, 0xeb, 0x00, 0x00, 0x00}},
            {0x17219e,  6, {0x81, 0xfa, 0xeb, 0x00, 0x00, 0x00}},
            {0x1721d1,  6, {0x81, 0xfa, 0xeb, 0x00, 0x00, 0x00}},
            {0x7099b2,  7, {0x48, 0x81, 0xfd, 0xeb, 0x00, 0x00, 0x00}},
        };
        for (const auto& s : imms) assert(check_pe_bytes(pe, s.rva, s.b, s.sz));

        // 1.3.64 Negative-index trigger table guard checks at FUN_1016e910 (0x16ed39 & 0x16ed5f).
        // Both instructions execute with rax=-1 (rcx=-0x120) before 0x16ed74 checks trigger == -1.
        const unsigned char cmp_cat_0[]  = {0x83, 0xbc, 0x31, 0x84, 0x00, 0x00, 0x00, 0x00, 0x74, 0x10, 0xc7, 0x43, 0x08, 0xff, 0xff, 0xff, 0xff};
        const unsigned char cmp_cat_11[] = {0x83, 0xbc, 0x31, 0x84, 0x00, 0x00, 0x00, 0x11, 0x75, 0x07, 0xc7, 0x43, 0x08, 0xff, 0xff, 0xff, 0xff};
        assert(check_pe_bytes(pe, 0x16ed39, cmp_cat_0,  sizeof cmp_cat_0));
        assert(check_pe_bytes(pe, 0x16ed5f, cmp_cat_11, sizeof cmp_cat_11));

        // Verify live VirtualAlloc guard-prefix layout: table[-1].category (-0x9c) and table[-1].fn (-0x90)
        // plus trailing slot table[384] must all reside inside committed zeroed memory.
        {
            using namespace native_keymap::logic;
            auto* alloc_base = static_cast<unsigned char*>(
                VirtualAlloc(nullptr, TABLE_ALLOC_BYTES, MEM_RESERVE | MEM_COMMIT, PAGE_READWRITE));
            assert(alloc_base != nullptr);
            unsigned char* table = table_from_alloc(alloc_base);
            assert(alloc_from_table(table) == alloc_base);
            assert(reinterpret_cast<uintptr_t>(table) - reinterpret_cast<uintptr_t>(alloc_base) == TABLE_PREFIX_BYTES);
            const intptr_t neg_idx = -1;
            const intptr_t neg_off = neg_idx * intptr_t(TRIGGER_STRIDE); // -0x120
            const uint32_t neg_cat = *reinterpret_cast<const uint32_t*>(table + neg_off + 0x84); // table - 0x9c
            const uintptr_t neg_fn = *reinterpret_cast<const uintptr_t*>(table + neg_off + 0x90); // table - 0x90
            const uint32_t tail_cat = *reinterpret_cast<const uint32_t*>(table + size_t(EXPANDED_TRIGGER_COUNT) * TRIGGER_STRIDE + 0x84);
            assert(neg_cat == 0u && neg_cat != 0x11u);
            assert(neg_fn == 0u);
            assert(tail_cat == 0u);
            assert(VirtualFree(alloc_base, 0, MEM_RELEASE) != 0);
        }

        // Verify plugin_dialogs pure logic (pure stock 20-slot 0x20e..0x221 pool) + live Game.dll guards.
        assert(plugin_dialogs::TOTAL_SLOTS == 20);
        assert(plugin_dialogs::is_plugin_slot(0x20e) && plugin_dialogs::is_plugin_slot(0x221));
        for (int cc = 0x206; cc <= 0x20d; ++cc) {
            assert(!plugin_dialogs::is_plugin_slot(cc)); // stock create_char_*_dialog slots
        }
        assert(!plugin_dialogs::is_plugin_slot(0x205) && !plugin_dialogs::is_plugin_slot(0x222));
        // 1.3.110 DestroyDialog pure-logic name/protection & live Game.dll teardown byte guards.
        assert(plugin_dialogs::is_valid_dialog_name("AFUIOptions"));
        assert(plugin_dialogs::is_valid_dialog_name("PlayerBotPull"));
        assert(!plugin_dialogs::is_valid_dialog_name(nullptr));
        assert(!plugin_dialogs::is_valid_dialog_name(""));
        assert(!plugin_dialogs::is_valid_dialog_name("bad-name"));
        assert(!plugin_dialogs::is_valid_dialog_name("bad/name"));
        assert(plugin_dialogs::is_protected_dialog("AFHTop"));
        assert(plugin_dialogs::is_protected_dialog("AFHFrames"));
        assert(plugin_dialogs::is_protected_dialog("PlayerBotBar"));
        assert(plugin_dialogs::is_protected_dialog("PrivateWarehouse"));
        assert(plugin_dialogs::is_protected_dialog("PrivateCashShop"));
        assert(plugin_dialogs::is_protected_dialog("PrivateJourney"));
        assert(plugin_dialogs::is_protected_dialog("PrivateCompanions"));
        assert(!plugin_dialogs::is_protected_dialog("AFUIOptions"));
        assert(!plugin_dialogs::is_protected_dialog("AFUIMovers"));
        assert(!plugin_dialogs::is_protected_dialog("PrivateWardrobe"));
        assert(!plugin_dialogs::is_protected_dialog("PrivateSeasonPass"));
        assert(!plugin_dialogs::is_protected_dialog("RelicCalc"));
        assert(!plugin_dialogs::is_protected_dialog("PlayerBotPull"));
        assert(check_pe_bytes(pe, plugin_dialogs::REMOVE_WIDGET_RVA,
                              plugin_dialogs::EXPECTED_REMOVE_WIDGET,
                              sizeof plugin_dialogs::EXPECTED_REMOVE_WIDGET));
        assert(check_pe_bytes(pe, plugin_dialogs::ADDON_DLG_DEL_DTOR_RVA,
                              plugin_dialogs::EXPECTED_ADDON_DLG_DEL_DTOR,
                              sizeof plugin_dialogs::EXPECTED_ADDON_DLG_DEL_DTOR));
        assert(check_pe_bytes(pe, plugin_dialogs::ADDON_DLG_DTOR_RVA,
                              plugin_dialogs::EXPECTED_ADDON_DLG_DTOR,
                              sizeof plugin_dialogs::EXPECTED_ADDON_DLG_DTOR));
        // 0x1bc..0x1e8 is stock UIMessageBox/dynamic prompt pool (0x9542f0 / 0x52c72e) and 0x1e9..0x1eb is 0x536020:
        // plugin_dialogs must NEVER allocate inside 0x1bc..0x1eb!
        for (int reserved = 0x1bc; reserved <= 0x1eb; ++reserved) {
            assert(!plugin_dialogs::is_plugin_slot(reserved));
        }
        {
            const unsigned char tp_msgbox[] = {0xba, 0xbc, 0x01, 0x00, 0x00}; // 0x95ef4a: mov edx, 0x1bc
            assert(check_pe_bytes(pe, plugin_dialogs::MSGBOX_LO_RVA,
                                  plugin_dialogs::EXPECTED_MSGBOX_LO,
                                  sizeof plugin_dialogs::EXPECTED_MSGBOX_LO));
            assert(check_pe_bytes(pe, plugin_dialogs::MSGBOX_HI_RVA,
                                  plugin_dialogs::EXPECTED_MSGBOX_HI,
                                  sizeof plugin_dialogs::EXPECTED_MSGBOX_HI));
            assert(check_pe_bytes(pe, plugin_dialogs::DYN3_LIM_RVA,
                                  plugin_dialogs::EXPECTED_DYN3_LIM,
                                  sizeof plugin_dialogs::EXPECTED_DYN3_LIM));
            assert(check_pe_bytes(pe, plugin_dialogs::DYN3_BASE_RVA,
                                  plugin_dialogs::EXPECTED_DYN3_BASE,
                                  sizeof plugin_dialogs::EXPECTED_DYN3_BASE));
            assert(check_pe_bytes(pe, 0x95ef4a, tp_msgbox, sizeof tp_msgbox));
        }
        {
            native_keymap::logic::Bindings b = native_keymap::logic::defaults();
            assert(native_keymap::logic::match_bot_cmd(b, VK_F5, 0) == -1);
            b.bot_cmd[0][0] = {VK_F5, 0};
            b.bot_cmd[17][0] = {'P', native_keymap::logic::KM_ALT};
            assert(native_keymap::logic::match_bot_cmd(b, VK_F5, 0) == 0);
            assert(native_keymap::logic::match_bot_cmd(b, 'P', native_keymap::logic::KM_ALT) == 17);
            assert(native_keymap::logic::format_bot_binds(b) == "Attack=F5|Manage=A+P");
            assert(!native_keymap::logic::can_share_slots(false, false)); // Bot commands & world keys are exclusive
            assert(native_keymap::logic::can_share_slots(true, false));   // Contextual interact shares with world
            assert(!native_keymap::logic::can_share_slots(true, true));   // Contextual rows conflict with each other
        }

        // 1.3.65 Addon lifecycle guards (all 9 live Game.dll sites).
        {
            using namespace addon_lifecycle::logic;
            assert(check_pe_bytes(pe, RVA_PUSH_EVENT_CAP,      EXPECTED_PUSH_CAP,      sizeof EXPECTED_PUSH_CAP));
            assert(check_pe_bytes(pe, RVA_STOP_WORKER_WAIT,    EXPECTED_STOP_WAIT,     sizeof EXPECTED_STOP_WAIT));
            assert(check_pe_bytes(pe, RVA_ADDON_INIT_CHECK,    EXPECTED_INIT_CHECK,    sizeof EXPECTED_INIT_CHECK));
            assert(check_pe_bytes(pe, RVA_UNLOAD_STOP_CALL,    EXPECTED_UNLOAD_STOP,   sizeof EXPECTED_UNLOAD_STOP));
            assert(check_pe_bytes(pe, RVA_UNLOAD_DESTROY_CALL, EXPECTED_UNLOAD_DESTROY, sizeof EXPECTED_UNLOAD_DESTROY));
            assert(check_pe_bytes(pe, RVA_TICK_SPAWN_CHECK,    EXPECTED_TICK_SPAWN,    sizeof EXPECTED_TICK_SPAWN));
            assert(check_pe_bytes(pe, RVA_TICK_TIMER_CALL,     EXPECTED_TICK_TIMER,    sizeof EXPECTED_TICK_TIMER));
            assert(check_pe_bytes(pe, RVA_CHAT_PUSH_CALL,      EXPECTED_CHAT_PUSH,     sizeof EXPECTED_CHAT_PUSH));
            assert(check_pe_bytes(pe, RVA_ADDON_LOG_ENTRY,     EXPECTED_ADDON_LOG,     sizeof EXPECTED_ADDON_LOG));

            // 1.3.111 addon->dialogs cross-thread sync & reload-order swap live Game.dll guards.
            assert(check_pe_bytes(pe, RVA_WORKER_DISPATCH_CALL,   EXPECTED_WORKER_DISPATCH_CALL, sizeof EXPECTED_WORKER_DISPATCH_CALL));
            assert(check_pe_bytes(pe, RVA_DISPATCH_EVT21_LOOP,    EXPECTED_DISPATCH_EVT21,       sizeof EXPECTED_DISPATCH_EVT21));
            assert(check_pe_bytes(pe, RVA_DISPATCH_DEFAULT_LOOP,  EXPECTED_DISPATCH_DEFAULT,     sizeof EXPECTED_DISPATCH_DEFAULT));
            assert(check_pe_bytes(pe, RVA_CREATE_DLG_APPEND,      EXPECTED_CREATE_DLG_APPEND,    sizeof EXPECTED_CREATE_DLG_APPEND));
            assert(check_pe_bytes(pe, RVA_LOADXML_DUP_SCAN,       EXPECTED_LOADXML_DUP,          sizeof EXPECTED_LOADXML_DUP));
            assert(check_pe_bytes(pe, RVA_FIND_DIALOG_ENTRY,      EXPECTED_FIND_DIALOG_ENTRY,    sizeof EXPECTED_FIND_DIALOG_ENTRY));
            assert(check_pe_bytes(pe, RVA_FIND_ACTIVE_DLG_ENTRY,  EXPECTED_FIND_ACTIVE_DLG,      sizeof EXPECTED_FIND_ACTIVE_DLG));
            assert(check_pe_bytes(pe, RVA_RELOAD_DESTROY_CALL - 3, EXPECTED_RELOAD_ORDER,        sizeof EXPECTED_RELOAD_ORDER));
            assert(check_pe_bytes(pe, RVA_DESTROY_ALL_DLGS_ENTRY, EXPECTED_DESTROY_ALL_DLGS,     sizeof EXPECTED_DESTROY_ALL_DLGS));
            assert(check_pe_bytes(pe, RVA_DESTROY_WIDGETS_TAIL,   EXPECTED_DESTROY_WIDGETS_TAIL, sizeof EXPECTED_DESTROY_WIDGETS_TAIL));
        }

        // 1.3.112 login_bgm.h live Game.dll table & code-anchor guards.
        {
            using namespace login_bgm::logic;
            assert(check_pe_bytes(pe, RVA_BGM_LOAD_LEA_TABLE,  SIG_LEA_TABLE.data(),  SIG_LEA_TABLE.size()));
            assert(check_pe_bytes(pe, RVA_BGM_LOAD_LEA_PREFIX, SIG_LEA_PREFIX.data(), SIG_LEA_PREFIX.size()));
            assert(RVA_BGM_LOAD_LEA_TABLE  + 7 + 0xe83f97u == RVA_LOGIN_BGM_TABLE);
            assert(RVA_BGM_LOAD_LEA_PREFIX + 7 + 0xbef510u == RVA_SOUNDS_MUSIC_PREFIX);
            assert(check_pe_bytes(pe, RVA_LOGIN_BGM_MAIN_STR,  reinterpret_cast<const unsigned char*>(STOCK_LOGIN_BGM), sizeof STOCK_LOGIN_BGM));
            assert(check_pe_bytes(pe, RVA_SOUNDS_MUSIC_PREFIX, reinterpret_cast<const unsigned char*>(SOUNDS_MUSIC_PREFIX), sizeof SOUNDS_MUSIC_PREFIX));

            auto check_ptr64 = [&](size_t rva, uint64_t expected_va) -> bool {
                unsigned char b[8]{};
                std::memcpy(b, &expected_va, 8);
                return check_pe_bytes(pe, rva, b, 8);
            };
            const uint64_t main_va  = 0x10000000ull + RVA_LOGIN_BGM_MAIN_STR;
            const uint64_t light_va = 0x10000000ull + RVA_LOGIN_BGM_LIGHT_STR;
            const uint64_t dark_va  = 0x10000000ull + RVA_LOGIN_BGM_DARK_STR;
            for (size_t i = 0; i < SPAN_A_COUNT; ++i) assert(check_ptr64(RVA_SPAN_A_START + i * 8, main_va));
            for (size_t i = 0; i < SPAN_B_COUNT; ++i) assert(check_ptr64(RVA_SPAN_B_START + i * 8, main_va));
            // Verify race-specific character-creation entries remain outside patched spans.
            assert(check_ptr64(0xea9580, light_va));
            assert(check_ptr64(0xea9588, dark_va));
            assert(check_ptr64(0xea95a0, light_va));
            assert(check_ptr64(0xea95a8, dark_va));
        }

        // 1.3.66 Asmodian 5.x skin hue + back mane/tail gate guards & live x64 stub execution tests.
        {
            using namespace asmodian_custom::logic;
            assert(check_pe_bytes(pe, RVA_SKIN_HUE_INSTR,  EXPECTED_SKIN_HUE,  sizeof EXPECTED_SKIN_HUE));
            assert(check_pe_bytes(pe, RVA_WORLD_TAIL_GATE, EXPECTED_WORLD_TAIL, sizeof EXPECTED_WORLD_TAIL));
            assert(check_pe_bytes(pe, RVA_WORLD_MANE_GATE, EXPECTED_WORLD_MANE, sizeof EXPECTED_WORLD_MANE));
            assert(check_pe_bytes(pe, RVA_VIEW_TAIL_GATE,  EXPECTED_VIEW_TAIL,  sizeof EXPECTED_VIEW_TAIL));
            assert(check_pe_bytes(pe, RVA_VIEW_MANE_GATE,  EXPECTED_VIEW_MANE,  sizeof EXPECTED_VIEW_MANE));

            // Verify 84.0f (0xD2D3F4) & 10.0f (0xD1F9AC) constants and disp32 arithmetic.
            const unsigned char f84[4] = {0x00, 0x00, 0xa8, 0x42};
            const unsigned char f10[4] = {0x00, 0x00, 0x20, 0x41};
            assert(check_pe_bytes(pe, RVA_CONST_84F, f84, 4));
            assert(check_pe_bytes(pe, RVA_CONST_10F, f10, 4));
            assert(RVA_SKIN_HUE_INSTR + 8 + STOCK_SKIN_HUE_DISP == RVA_CONST_84F);
            assert(RVA_SKIN_HUE_INSTR + 8 + NEW_SKIN_HUE_DISP == RVA_CONST_10F);

            // Verify DlgCreateCharBodyDetail (0xC921B8) & DlgGlobalOption (0xCA4C48) vtable slots.
            auto check_vslot = [&](size_t vtable_rva, size_t slot_off, uint64_t expected_va) -> bool {
                unsigned char b[8]{};
                std::memcpy(b, &expected_va, 8);
                return check_pe_bytes(pe, vtable_rva + slot_off, b, 8);
            };
            assert(check_vslot(RVA_BODY_DETAIL_VTABLE, 0x490, 0x10000000ull + RVA_BODY_DETAIL_CMD));
            assert(check_vslot(RVA_GLOBAL_OPT_VTABLE,  0x490, 0x10000000ull + RVA_GLOBAL_OPT_CMD));
            assert(check_vslot(RVA_GLOBAL_OPT_VTABLE,  0x468, 0x10000000ull + RVA_GLOBAL_OPT_LOAD));
            // 1.3.67-1.3.68: Verify UIDialog/UIContainer/UIGrid vtbl+0x2d0, Register/Remove [rcx+0x70], and BodyDetail random [rbx+0x5d8].
            assert(check_vslot(RVA_BODY_DETAIL_VTABLE, 0x2d0, 0x10000000ull + RVA_DIALOG_GET_OWNER));
            assert(check_vslot(RVA_GLOBAL_OPT_VTABLE,  0x2d0, 0x10000000ull + RVA_DIALOG_GET_OWNER));
            assert(check_vslot(RVA_CONTAINER_VTABLE,   0x2d0, 0x10000000ull + RVA_WIDGET_GET_OWNER));
            assert(check_vslot(RVA_GRID_VTABLE,        0x2d0, 0x10000000ull + RVA_WIDGET_GET_OWNER));
            assert(check_pe_bytes(pe, RVA_DIALOG_GET_OWNER,         EXPECTED_DIALOG_GET_OWNER,         sizeof EXPECTED_DIALOG_GET_OWNER));
            assert(check_pe_bytes(pe, RVA_WIDGET_GET_OWNER,         EXPECTED_WIDGET_GET_OWNER,         sizeof EXPECTED_WIDGET_GET_OWNER));
            assert(check_pe_bytes(pe, RVA_BODY_DETAIL_STORE_RANDOM, EXPECTED_BODY_DETAIL_STORE_RANDOM, sizeof EXPECTED_BODY_DETAIL_STORE_RANDOM));
            assert(check_pe_bytes(pe, RVA_REGISTER_HEAD_READ,       EXPECTED_REGISTER_HEAD_READ,       sizeof EXPECTED_REGISTER_HEAD_READ));
            assert(check_pe_bytes(pe, RVA_REMOVE_HEAD_READ,         EXPECTED_REMOVE_HEAD_READ,         sizeof EXPECTED_REMOVE_HEAD_READ));
            // 1.3.69: Verify SaveAllSettings -> ISystem::SaveConfiguration ([0x1311088] + 0x3d8) call bytes.
            assert(check_pe_bytes(pe, RVA_SAVE_ALL_CONFIG_CALL, EXPECTED_SAVE_ALL_CONFIG_CALL, sizeof EXPECTED_SAVE_ALL_CONFIG_CALL));
            assert(RVA_SAVE_ALL_CONFIG_CALL + 7 + 0x12a68a9u == RVA_ISYSTEM);
            assert(VTBL_ISYSTEM_SAVE_CONFIG == 0x3d8u);

            // 1.3.68: Verify creator checkbox uses live v5_check preset and stays unclipped inside 306x70 buttons container.
            assert(std::wcsstr(CREATOR_BOX_XML, L"preset=\"v5_check\"") != nullptr);
            assert(std::wcsstr(CREATOR_BOX_XML, L"v4_check") == nullptr);
            assert(std::wcsstr(OPTION_BOX_XML,  L"preset=\"v5_check\"") != nullptr);
            for (double scale : {0.75, 1.0, 1.25}) {
                const BoxRect rnd{46.0 * scale, 14.0 * scale, 100.0 * scale, 25.0 * scale};
                const BoxRect box = compute_creator_box_rect(rnd);
                assert(box.x >= 0.0 && box.x + box.w <= 306.0 * scale);
                assert(box.y >= rnd.y + rnd.h + 7.9 * scale);
                assert(box.y + box.h <= 70.0 * scale);
            }

            // Pure logic checks.
            assert(!is_asmodian_model(100000) && !is_asmodian_model(100001));
            assert(is_asmodian_model(100002) && is_asmodian_model(100003));
            assert(build_mane_settings_packet(false) == 0x40u);
            assert(build_mane_settings_packet(true) == 0x50u);

            // Execute all 4 emitted 23-byte x64 gate stubs in-process against synthetic structs.
            auto* exec = static_cast<unsigned char*>(
                VirtualAlloc(nullptr, 0x1000, MEM_RESERVE | MEM_COMMIT, PAGE_EXECUTE_READWRITE));
            assert(exec != nullptr);
            emit_gate_stub(exec + 0x00, EXPECTED_WORLD_TAIL, false);
            emit_gate_stub(exec + 0x20, EXPECTED_WORLD_MANE, false);
            emit_gate_stub(exec + 0x40, EXPECTED_VIEW_TAIL,  true);
            emit_gate_stub(exec + 0x60, EXPECTED_VIEW_MANE,  true);

            // Also verify write_call_patch() generates exact call rel32 + 8xNOP for a separate staging buffer
            // targeting a live site address, then execute through the patched call site itself!
            unsigned char staged[GATE_PATCH_LEN]{};
            unsigned char* call_sites[4] = {exec + 0x100, exec + 0x120, exec + 0x140, exec + 0x160};
            for(int i = 0; i < 4; ++i){
                assert(write_call_patch(staged, call_sites[i], exec + size_t(i) * 0x20));
                assert(staged[0] == 0xe8);
                for(size_t k = 5; k < GATE_PATCH_LEN; ++k)assert(staged[k] == 0x90);
                std::memcpy(call_sites[i], staged, GATE_PATCH_LEN);
                call_sites[i][GATE_PATCH_LEN] = 0xc3;  // ret after the 13-byte patched site
            }

            // Harness (rcx=owner, rdx=stub, r8=is_view, r9=out_model_reg_ptr) -> returns (ZF==0 ? 1 : 0).
            // Saves rbx, rsi, rdi, rbp; loads rbx=rcx (if !is_view) or rdi=rcx (if is_view), zeroing esi/ebp,
            // calls stub, captures ZF via setnz al, writes loaded model ptr (rcx/rdi/rsi) into *r9, restores & returns.
            auto run_stub = [&](void* owner, const unsigned char* stub, bool is_view, int reg_kind, void*& out_model) -> int {
                // Build a dedicated 40-byte caller at exec+0x200 for this stub.
                unsigned char* fn = exec + 0x200;
                size_t p = 0;
                auto emit = [&](std::initializer_list<unsigned char> bs){ for(auto b : bs) fn[p++] = b; };
                // push rbx; push rsi; push rdi; push rbp
                emit({0x53, 0x56, 0x57, 0x55});
                // mov r10, rdx (stub); mov r11, r9 (out_model_ptr)
                emit({0x49, 0x89, 0xd2, 0x4d, 0x89, 0xcb});
                if(!is_view){
                    // mov rbx, rcx; xor esi, esi
                    emit({0x48, 0x89, 0xcb, 0x31, 0xf6});
                }else{
                    // mov rdi, rcx; xor ebp, ebp
                    emit({0x48, 0x89, 0xcf, 0x31, 0xed});
                }
                // call r10
                emit({0x41, 0xff, 0xd2});
                // setnz al; movzx eax, al
                emit({0x0f, 0x95, 0xc0, 0x0f, 0xb6, 0xc0});
                // Store model reg into *r11: reg_kind 0=rcx, 1=rdi, 2=rsi
                if(reg_kind == 0) emit({0x49, 0x89, 0x0b});      // mov [r11], rcx
                else if(reg_kind == 1) emit({0x49, 0x89, 0x3b}); // mov [r11], rdi
                else emit({0x49, 0x89, 0x33});                   // mov [r11], rsi
                // pop rbp; pop rdi; pop rsi; pop rbx; ret
                emit({0x5d, 0x5f, 0x5e, 0x5b, 0xc3});
                FlushInstructionCache(GetCurrentProcess(), exec, 0x300);
                using Fn = int(*)(void*, const unsigned char*, int, void**);
                return reinterpret_cast<Fn>(fn)(owner, stub, is_view ? 1 : 0, &out_model);
            };

            std::vector<unsigned char> fake_model(0x500, 0);
            std::vector<unsigned char> fake_char(0x1300, 0);
            std::vector<unsigned char> fake_view(0x620, 0);
            void* mptr = fake_model.data();
            std::memcpy(fake_char.data() + 0x1238, &mptr, sizeof(mptr));
            std::memcpy(fake_view.data() + 0x480,  &mptr, sizeof(mptr));

            for(int outfit = 0; outfit <= 1; ++outfit){
                for(int look_hide = 0; look_hide <= 1; ++look_hide){
                    uint32_t of = uint32_t(outfit);
                    std::memcpy(fake_model.data() + 0x4a0, &of, sizeof(of));
                    fake_char[CHAR_HIDE_MANE] = uint8_t(look_hide);
                    fake_view[VIEW_HIDE_MANE] = uint8_t(look_hide);
                    const int expected_hidden = (outfit || look_hide) ? 1 : 0;
                    void* out0 = nullptr, *out1 = nullptr, *out2 = nullptr, *out3 = nullptr;
                    assert(run_stub(fake_char.data(), call_sites[0], false, 0, out0) == expected_hidden && out0 == mptr);
                    assert(run_stub(fake_char.data(), call_sites[1], false, 1, out1) == expected_hidden && out1 == mptr);
                    assert(run_stub(fake_view.data(), call_sites[2], true,  0, out2) == expected_hidden && out2 == mptr);
                    assert(run_stub(fake_view.data(), call_sites[3], true,  2, out3) == expected_hidden && out3 == mptr);
                }
            }
            assert(VirtualFree(exec, 0, MEM_RELEASE) != 0);
        }

        // 1.3.71 Bust physics logic tests (all-movement spring-damper).
        {
            using namespace bust_physics::logic;
            const float flat_s[3] = {1.0f, 1.0f, 1.0f};
            const float full_s[3] = {4.80f, 4.80f, 3.48f};
            const float full_t[3] = {1.10f, 1.48f, 1.32f};
            const float nan_s[3]  = {std::nanf(""), 1.0f, 1.0f};
            assert(compute_amplitude(flat_s, flat_s) == 0.0f);
            assert(compute_amplitude(nan_s, nan_s) == 0.0f);
            const float amp_full = compute_amplitude(full_s, full_s);
            assert(std::fabs(amp_full - 1.0f) < 0.001f);

            // Flat/neutral bust stays strictly inert even on violent motion.
            SpringState st_flat{};
            StepInput in_flat{};
            in_flat.amplitude = compute_amplitude(flat_s, flat_s);
            for (int f = 0; f < 30; ++f) {
                in_flat.world_pos[2] = float(f) * 0.2f;
                StepOutput out = step(st_flat, in_flat);
                for (int i = 0; i < 3; ++i) {
                    assert(out.scale_l[i] == 1.0f && out.trans_l[i] == 1.0f);
                    assert(out.scale_r[i] == 1.0f && out.trans_r[i] == 1.0f);
                }
            }

            const float small_s[3] = {1.35f, 1.35f, 1.25f};
            const float med_s[3]   = {1.80f, 1.80f, 1.55f};
            assert(compute_amplitude(small_s, small_s) < 0.08f);
            assert(compute_amplitude(med_s, med_s) < 0.36f);
            assert(compute_amplitude(small_s, small_s) * 4.0f < compute_amplitude(med_s, med_s));
            assert(compute_amplitude(med_s, med_s) * 2.5f < amp_full);

            // Idle breathing oscillates smoothly within tight bounds without moving in world space.
            SpringState st_idle{};
            StepInput in_idle{};
            in_idle.amplitude = amp_full;
            std::memcpy(in_idle.base_scale_l, full_s, sizeof full_s);
            std::memcpy(in_idle.base_scale_r, full_s, sizeof full_s);
            std::memcpy(in_idle.base_trans_l, full_t, sizeof full_t);
            std::memcpy(in_idle.base_trans_r, full_t, sizeof full_t);
            float max_idle_up = 0.0f, min_idle_up = 0.0f, max_idle_fwd = 0.0f;
            for (int f = 0; f < 240; ++f) {
                StepOutput out = step(st_idle, in_idle);
                const float du = out.trans_l[0] - full_t[0];
                const float df = out.trans_l[1] - full_t[1];
                max_idle_up = std::max(max_idle_up, du);
                min_idle_up = std::min(min_idle_up, du);
                max_idle_fwd = std::max(max_idle_fwd, df);
                assert(finite3(out.scale_l) && finite3(out.trans_l));
                assert(out.scale_l[0] >= 0.08f && out.trans_l[0] >= 0.15f);
                // Anti-triangle guard: forward scale ratio never balloons sharply over vertical ratio.
                const float rx = out.scale_l[0] / full_s[0];
                const float ry = out.scale_l[1] / full_s[1];
                assert(rx <= ry * 1.15f);
            }
            assert(max_idle_up > 0.16f && min_idle_up < -0.16f);
            assert(max_idle_up <= 0.63f && min_idle_up >= -0.73f);
            assert(max_idle_fwd <= 0.165f);

            // Stationary Spine1 torso swing (attack/cast/emote) drives measurable impulse.
            SpringState st_sp{};
            StepInput in_sp = in_idle;
            in_sp.has_spine = true;
            in_sp.spine_pos[2] = 1.25f;
            in_sp.spine_fwd[1] = 1.0f;
            (void)step(st_sp, in_sp);
            float peak_spine_disp = 0.0f;
            for (int f = 0; f < 20; ++f) {
                in_sp.spine_pos[0] = std::sin(float(f) * 0.45f) * 0.08f;
                in_sp.spine_pos[2] = 1.25f + std::sin(float(f) * 0.6f) * 0.06f;
                in_sp.spine_fwd[0] = std::sin(float(f) * 0.5f) * 0.35f;
                in_sp.spine_fwd[1] = std::cos(float(f) * 0.5f);
                StepOutput out = step(st_sp, in_sp);
                peak_spine_disp = std::max(peak_spine_disp, std::fabs(out.trans_l[2] - full_t[2]));
                peak_spine_disp = std::max(peak_spine_disp, std::fabs(out.trans_l[0] - full_t[0]));
            }
            assert(peak_spine_disp > 0.015f);

            // Turning in place drives lateral sway with opposite L/R outward trans signs.
            SpringState st_turn{};
            StepInput in_turn = in_idle;
            in_turn.has_world_yaw = true;
            in_turn.world_yaw = 0.0f;
            (void)step(st_turn, in_turn);
            float max_lr_diff = 0.0f;
            for (int f = 1; f <= 12; ++f) {
                in_turn.world_yaw = float(f) * 0.14f;
                StepOutput out = step(st_turn, in_turn);
                const float dl = out.trans_l[2] - full_t[2];
                const float dr = out.trans_r[2] - full_t[2];
                assert(std::fabs(dl + dr) < 1e-4f);
                max_lr_diff = std::max(max_lr_diff, std::fabs(dl));
            }
            assert(max_lr_diff > 0.005f);

            // Jump/land bounces and settles cleanly; teleport (>1.5 m) resets without exploding.
            SpringState st_jmp{};
            StepInput in_jmp = in_idle;
            (void)step(st_jmp, in_jmp);
            in_jmp.world_pos[2] = 0.12f;
            (void)step(st_jmp, in_jmp);
            in_jmp.world_pos[2] = 0.30f;
            StepOutput jmp_out = step(st_jmp, in_jmp);
            assert(jmp_out.trans_l[0] < full_t[0]);  // upward takeoff pushes bust downward (inertia)
            assert(jmp_out.scale_l[1] > full_s[1]);  // volume-preserving stretch while dropping

            in_jmp.world_pos[0] = 50.0f;  // teleport
            StepOutput tp_out = step(st_jmp, in_jmp);
            for (int i = 0; i < 3; ++i) {
                assert(std::fabs(tp_out.trans_l[i] - full_t[i]) < 1e-5f);
                assert(std::fabs(tp_out.scale_l[i] - full_s[i]) < 1e-5f);
            }
        }

        // 1.3.72 Guard Game.dll 0x287b10 dual slot[0x568] calls (0x287b66 BodyTypes + 0x287bd8 secondary 42-bone list).
        const unsigned char p_call_568[7] = {0x41, 0xff, 0x93, 0x68, 0x05, 0x00, 0x00};
        assert(check_pe_bytes(pe, 0x287b66, p_call_568, sizeof p_call_568));
        assert(check_pe_bytes(pe, 0x287bd8, p_call_568, sizeof p_call_568));

        // 1.3.80 Female bust slider range logic + live Game.dll byte guards (0xec97c0 + 0x74eb0).
        {
            using namespace bust_slider::logic;
            assert(!is_female_bust(0, 0, BUST_ENTRY_IDX));   // Elyos male
            assert(is_female_bust(0, 1, BUST_ENTRY_IDX));    // Elyos female
            assert(!is_female_bust(1, 0, BUST_ENTRY_IDX));   // Asmodian male
            assert(is_female_bust(1, 1, BUST_ENTRY_IDX));    // Asmodian female
            assert(!is_female_bust(2, 1, BUST_ENTRY_IDX));   // invalid race
            assert(!is_female_bust(0, 1, 29));               // torso
            assert(!is_female_bust(0, 1, 31));               // waist
            unsigned char look[43]{};
            look[BUST_ENTRY_IDX] = 156; assert(std::fabs(decode_female_bust(look) - 0.00f) < 1e-5f);
            look[BUST_ENTRY_IDX] = 128; assert(std::fabs(decode_female_bust(look) - 0.00f) < 1e-5f);
            look[BUST_ENTRY_IDX] = 0;   assert(std::fabs(decode_female_bust(look) - 1.00f) < 1e-5f);
            look[BUST_ENTRY_IDX] = 40;  assert(std::fabs(decode_female_bust(look) - 1.40f) < 1e-5f);
            look[BUST_ENTRY_IDX] = 100; assert(std::fabs(decode_female_bust(look) - 2.00f) < 1e-5f);
            look[BUST_ENTRY_IDX] = 127; assert(std::fabs(decode_female_bust(look) - 2.00f) < 1e-5f);
            assert(check_pe_bytes(pe, RVA_CLAMP_BODY_SCALE, SIG_CLAMP_PROLOGUE.data(), SIG_CLAMP_PROLOGUE.size()));
            assert(check_pe_bytes(pe, RVA_CLAMP_FLOOR_LOAD, SIG_CLAMP_FLOOR_LOAD.data(), SIG_CLAMP_FLOOR_LOAD.size()));
            assert(check_pe_bytes(pe, RVA_CLAMP_CEIL_LOAD,  SIG_CLAMP_CEIL_LOAD.data(),  SIG_CLAMP_CEIL_LOAD.size()));
            size_t off_fl = 0, off_ce = 0;
            assert(rva_to_file_offset(pe, RVA_CONST_FLOOR_005, off_fl));
            assert(rva_to_file_offset(pe, RVA_CONST_CEIL_195,  off_ce));
            float fv = 0.0f, cv = 0.0f;
            std::memcpy(&fv, pe.data() + off_fl, 4);
            std::memcpy(&cv, pe.data() + off_ce, 4);
            assert(fv == STOCK_CLAMP_FLOOR && cv == STOCK_CLAMP_CEIL);
            size_t k = 0;
            for (int rg : {1, 3}) {
                for (int cg = 0; cg < int(CLASS_GROUPS); ++cg) {
                    assert(FEMALE_BUST_ENTRY_RVAS[k] == female_bust_rva(rg, cg));
                    assert(check_pe_bytes(pe, FEMALE_BUST_ENTRY_RVAS[k], FEMALE_BUST_STOCK_BYTES.data(), FEMALE_BUST_STOCK_BYTES.size()));
                    ++k;
                }
            }
            const unsigned char male_bytes[12] = {0x00,0x00,0x80,0x3f, 0x00,0x00,0x80,0x3f, 0x00,0x00,0x80,0x3f};
            for (int rg : {0, 2}) {
                for (int cg = 0; cg < int(CLASS_GROUPS); ++cg) {
                    assert(check_pe_bytes(pe, female_bust_rva(rg, cg), male_bytes, sizeof male_bytes));
                }
            }
            // Verify rel32 detour encoding & abs jmp layout.
            unsigned char base_buf[64]{};
            unsigned char jmp9[9]{};
            assert(write_rel_jmp9(jmp9, base_buf, base_buf + 32));
            assert(jmp9[0] == 0xe9 && jmp9[5] == 0x90 && jmp9[8] == 0x90);
            int32_t rel = 0;
            std::memcpy(&rel, jmp9 + 1, 4);
            assert(rel == 27);
            unsigned char abs14[14]{};
            write_abs_jmp(abs14, 0x1122334455667788ULL);
            uint64_t tgt = 0;
            std::memcpy(&tgt, abs14 + 6, 8);
            assert(abs14[0] == 0xff && abs14[1] == 0x25 && tgt == 0x1122334455667788ULL);
        }

        if (argc > 2) {
            using namespace bust_physics::logic;
            std::vector<unsigned char> ca;
            assert(read_file_bytes(argv[2], ca));
            assert(check_pe_bytes(ca, RVA_SET_BONE_SCALES,         SIG_SET_BONE_SCALES.data(),         SIG_SET_BONE_SCALES.size()));
            assert(check_pe_bytes(ca, RVA_DRAW,                    SIG_DRAW.data(),                    SIG_DRAW.size()));
            assert(check_pe_bytes(ca, RVA_SET_BONE_SCALE_BY_ID,    SIG_SET_BONE_SCALE_BY_ID.data(),    SIG_SET_BONE_SCALE_BY_ID.size()));
            assert(check_pe_bytes(ca, RVA_SET_BONE_TRANS_BY_NAME,  SIG_SET_BONE_TRANS_BY_NAME.data(),  SIG_SET_BONE_TRANS_BY_NAME.size()));
            assert(check_pe_bytes(ca, RVA_SET_BONE_TRANS_ON_JOINT, SIG_SET_BONE_TRANS_ON_JOINT.data(), SIG_SET_BONE_TRANS_ON_JOINT.size()));
            assert(check_pe_bytes(ca, RVA_MARK_DIRTY,              SIG_MARK_DIRTY.data(),              SIG_MARK_DIRTY.size()));
            assert(check_pe_bytes(ca, RVA_GET_BONE_ID,             SIG_GET_BONE_ID.data(),             SIG_GET_BONE_ID.size()));
            uint32_t pe_off = 0;
            std::memcpy(&pe_off, ca.data() + 0x3c, 4);
            uint64_t img_base = 0;
            std::memcpy(&img_base, ca.data() + pe_off + 24 + 24, 8);
            size_t off_s = 0, off_d = 0;
            assert(rva_to_file_offset(ca, RVA_CHAR_INST_VTBL + VTBL_SLOT_SET_BONE_SCALES, off_s));
            assert(rva_to_file_offset(ca, RVA_CHAR_INST_VTBL + VTBL_SLOT_DRAW, off_d));
            uint64_t ptr_s = 0, ptr_d = 0;
            std::memcpy(&ptr_s, ca.data() + off_s, 8);
            std::memcpy(&ptr_d, ca.data() + off_d, 8);
            assert(ptr_s == img_base + RVA_SET_BONE_SCALES);
            assert(ptr_d == img_base + RVA_DRAW);
            std::puts("verify_action_interact: ALL logic + Game.dll + CryAnimation.dll byte guards PASSED.");
        } else {
            std::puts("verify_action_interact: ALL logic + Game.dll byte guards PASSED.");
        }
    } else {
        std::puts("verify_action_interact: logic tests PASSED.");
    }
    return 0;
}
