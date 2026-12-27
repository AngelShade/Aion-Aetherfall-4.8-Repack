// Single-owner Win32 HWND window-message interceptor (SetWindowSubclass, zero Game.dll .text patching).
//
// Why Win32 SetWindowSubclass on the live game HWND instead of patching Game.dll 0x29400:
//   1. Runs on the UI thread BEFORE Game.dll's WndProc (0x562b0) and its Themida VM handlers
//      (0x56309 / 0x56591) ever see or queue WM_KEYDOWN / WM_CHAR / WM_KEYUP.
//   2. Returning 0 without calling DefSubclassProc physically guarantees Game.dll never receives
//      1..9 or F while dlg_dialog (0xb3) is open — quickbar skills cannot fire and stock F
//      cannot close the dialogue window.
//   3. Zero .text bytes of Themida-packed Game.dll are modified; ensure_attached() binds lazily
//      on the UI thread once the game window exists and cleans up automatically on WM_NCDESTROY.
//
// Responsibilities:
//  1. BDO-style NPC dialogue hotkeys on dlg_dialog (0xb3):
//       - F: triggers ready Accept / OK, else first non-close HTML dialogue option; ALWAYS
//         consumes F while dlg_dialog is open so F never leaks to stock Assist/Execute and
//         never closes the dialogue window.
//       - 1..9 (and Numpad 1..9): selects numbered HTML dialogue options 1..9 (or Accept/OK on 1
//         when no HTML choices exist) and ALWAYS consumes 1..9 while dlg_dialog is open so
//         quickbar skills never cast while talking to an NPC.
//       - Enter: triggers ready Accept / OK, else first non-close HTML option.
//       - Backspace: triggers Back (prev_html) when ready.
//       - Esc & mouse clicks remain 100% native.
//       - tick() decorates visible option buttons with [1]..[9] and ready confirm buttons with [F].
//  2. Nearby [F] interact handoff to action_interact::try_interact_key() when dlg_dialog is closed,
//     plus manual target-input notifications so auto-target respects player target choices.
// Included by aetherfall_core.cpp right after action_interact.h.
namespace quest_dialog {

namespace input {

enum Action : uint8_t {
    ACT_NONE = 0,
    ACT_INTERACT = 1,
    ACT_UP = 2,
    ACT_DOWN = 3,
    ACT_BACK = 4,
    ACT_RETURN = 5,
    ACT_DIGIT = 6,
    ACT_BOT_CMD = 7,
};

inline WPARAM normalize_key(WPARAM key, LPARAM flags) {
    if (key == VK_PROCESSKEY) {
        UINT mapped = MapVirtualKeyW((UINT(flags) >> 16) & 0xFFu, MAPVK_VSC_TO_VK);
        if (mapped) key = WPARAM(mapped);
    }
    if (key >= VK_NUMPAD1 && key <= VK_NUMPAD9) {
        return WPARAM('1' + (key - VK_NUMPAD1));
    }
    return key;
}

inline wchar_t fold_char(wchar_t c) {
    return (c >= L'A' && c <= L'Z') ? wchar_t(c + 32) : c;
}

inline wchar_t vk_to_folded_char(uint16_t vk) {
    if (!vk) return 0;
    if (vk == VK_RETURN) return L'\r';
    if (vk == VK_BACK) return L'\b';
    if (vk == VK_TAB) return L'\t';
    if (vk == VK_SPACE) return L' ';
    UINT mapped = MapVirtualKeyW(vk, MAPVK_VK_TO_CHAR) & 0xFFFFu;
    return mapped ? fold_char(wchar_t(mapped)) : 0;
}

inline Action resolve_action(const native_keymap::logic::Bindings& b, uint16_t vk, uint8_t mods) {
    // Never steal OS shortcuts like Alt+F4 or Alt+Tab.
    if ((mods & native_keymap::logic::KM_ALT) && (vk == VK_F4 || vk == VK_TAB)) return ACT_NONE;
    if (native_keymap::logic::matches(b.interact, vk, mods)) return ACT_INTERACT;
    if (native_keymap::logic::matches(b.dialog_up, vk, mods)) return ACT_UP;
    if (native_keymap::logic::matches(b.dialog_down, vk, mods)) return ACT_DOWN;
    if (native_keymap::logic::matches(b.dialog_back, vk, mods)) return ACT_BACK;
    if (mods == 0) {
        if (vk >= '1' && vk <= '9') return ACT_DIGIT;
        if (vk == VK_RETURN) return ACT_RETURN;
    }
    return ACT_NONE;
}

inline bool is_nav_action(Action act) {
    return act == ACT_UP || act == ACT_DOWN;
}

inline int nav_delta_action(Action act) {
    if (act == ACT_UP) return -1;
    if (act == ACT_DOWN) return +1;
    return 0;
}

struct Hooks {
    bool (*in_game)() = nullptr;
    bool (*foreground)() = nullptr;
    bool (*dialog_open)() = nullptr;
    bool (*dialog_keys_enabled)() = nullptr;
    bool (*text_input_focused)() = nullptr;
    bool (*modal_blocking)() = nullptr;
    uint8_t (*current_mods)() = nullptr;
    native_keymap::logic::Bindings (*get_bindings)() = nullptr;
    void (*on_manual_input)() = nullptr;
    bool (*on_dialog_action)(Action act, WPARAM key) = nullptr;
    bool (*on_interact_key)() = nullptr;
    void (*on_consumed)(WPARAM key, bool dlg_open, bool repeat) = nullptr;
    void (*on_passthrough)(WPARAM key, bool dlg_open, const char* reason) = nullptr;
    void (*on_key_up)(WPARAM key) = nullptr;
    bool (*on_bot_cmd)(int idx) = nullptr;
};

struct HeldKey {
    uint16_t vk = 0;
    Action act = ACT_NONE;
    wchar_t ch = 0;
};

struct State {
    static constexpr size_t MAX_HELD = 16;
    HeldKey held[MAX_HELD]{};

    void clear() {
        for (auto& h : held) h = HeldKey{};
    }
    bool has_vk(uint16_t vk) const {
        if (!vk) return false;
        for (const auto& h : held) if (h.vk == vk) return true;
        return false;
    }
    bool has_nav() const {
        for (const auto& h : held) if (h.vk && is_nav_action(h.act)) return true;
        return false;
    }
    bool has_char(wchar_t c) const {
        const wchar_t fc = fold_char(c);
        if (!fc) return false;
        for (const auto& h : held) if (h.vk && h.ch == fc) return true;
        return false;
    }
    void add(uint16_t vk, Action act) {
        if (!vk) return;
        const wchar_t fc = vk_to_folded_char(vk);
        for (auto& h : held) {
            if (h.vk == vk) { h.act = act; h.ch = fc; return; }
        }
        for (auto& h : held) {
            if (!h.vk) { h = HeldKey{vk, act, fc}; return; }
        }
        held[0] = HeldKey{vk, act, fc};
    }
    bool remove_vk(uint16_t vk) {
        if (!vk) return false;
        bool found = false;
        for (auto& h : held) {
            if (h.vk == vk) { h = HeldKey{}; found = true; }
        }
        return found;
    }
};

inline uint16_t mouse_button_vk(UINT event, WPARAM key) {
    if (event == WM_MBUTTONDOWN || event == WM_MBUTTONUP) return VK_MBUTTON;
    if (event == WM_XBUTTONDOWN || event == WM_XBUTTONUP) {
        const WORD xb = HIWORD(key);
        if (xb == XBUTTON1) return VK_XBUTTON1;
        if (xb == XBUTTON2) return VK_XBUTTON2;
    }
    return 0;
}

inline bool is_relevant_message(UINT event) {
    switch (event) {
        case WM_KEYDOWN:
        case WM_SYSKEYDOWN:
        case WM_KEYUP:
        case WM_SYSKEYUP:
        case WM_CHAR:
        case WM_SYSCHAR:
        case WM_LBUTTONDOWN:
        case WM_RBUTTONDOWN:
        case WM_MBUTTONDOWN:
        case WM_MBUTTONUP:
        case WM_XBUTTONDOWN:
        case WM_XBUTTONUP:
        case WM_KILLFOCUS:
        case WM_CANCELMODE:
        case WM_ACTIVATEAPP:
            return true;
        default:
            return false;
    }
}

// Returns true if the message is consumed (subclass proc must return 0 without DefSubclassProc,
// or TRUE for consumed WM_XBUTTONDOWN/WM_XBUTTONUP).
inline bool filter_message(State& st, const Hooks& h, UINT event, WPARAM key, LPARAM flags) {
    // Fast-path skip high-frequency mouse/cursor/paint messages (WM_MOUSEMOVE, WM_INPUT,
    // WM_SETCURSOR, WM_NCHITTEST, etc.) BEFORE touching VirtualQuery or wineserver IPC.
    if (!is_relevant_message(event)) return false;

    if (event == WM_KILLFOCUS || event == WM_CANCELMODE || event == WM_ACTIVATEAPP) {
        if (event != WM_ACTIVATEAPP || !key) {
            st.clear();
            if (h.on_key_up) h.on_key_up(0);
        }
        return false;
    }
    if (!h.in_game || !h.in_game()) {
        if (event == WM_KEYUP || event == WM_SYSKEYUP || event == WM_MBUTTONUP || event == WM_XBUTTONUP) {
            st.clear();
            if (h.on_key_up) h.on_key_up(0);
        }
        return false;
    }

    if (event == WM_LBUTTONDOWN || event == WM_RBUTTONDOWN) {
        if (h.on_manual_input && (!h.foreground || h.foreground()) && !(h.dialog_open && h.dialog_open())) {
            h.on_manual_input();
        }
        return false;
    }

    if (event == WM_KEYUP || event == WM_SYSKEYUP) {
        const WPARAM resolved = normalize_key(key, flags);
        const uint16_t resolved_vk = uint16_t(resolved & 0xFFFFu);
        if (h.on_key_up) h.on_key_up(resolved);
        return st.remove_vk(resolved_vk);
    }

    if (event == WM_MBUTTONUP || event == WM_XBUTTONUP) {
        const uint16_t mvk = mouse_button_vk(event, key);
        if (!mvk) return false;
        if (h.on_key_up) h.on_key_up(WPARAM(mvk));
        return st.remove_vk(mvk);
    }

    if (event == WM_CHAR || event == WM_SYSCHAR) {
        const wchar_t wc = wchar_t(key & 0xFFFFu);
        if (st.has_char(wc)) return true;
        // Also swallow stray WM_CHAR for 1..9 or currently bound dialogue keys while NPC dialogue owns them.
        if (event == WM_CHAR && h.dialog_keys_enabled && h.dialog_keys_enabled()
            && (h.dialog_open && h.dialog_open())
            && (!h.text_input_focused || !h.text_input_focused())
            && (!h.modal_blocking || !h.modal_blocking())) {
            const uint8_t mods = h.current_mods ? h.current_mods() : 0;
            if (mods == 0 && wc >= L'1' && wc <= L'9') return true;
            const wchar_t fc = fold_char(wc);
            if (fc) {
                const native_keymap::logic::Bindings binds = h.get_bindings ? h.get_bindings() : native_keymap::logic::defaults();
                auto char_matches_pair = [&](const native_keymap::logic::KeySpec (&pair)[2]) {
                    for (int i = 0; i < 2; ++i) {
                        if (pair[i].vk && pair[i].mods == mods && vk_to_folded_char(pair[i].vk) == fc) return true;
                    }
                    return false;
                };
                if (char_matches_pair(binds.interact) || char_matches_pair(binds.dialog_up)
                    || char_matches_pair(binds.dialog_down)) {
                    return true;
                }
            }
        }
        return false;
    }

    if (event == WM_KEYDOWN || event == WM_SYSKEYDOWN || event == WM_MBUTTONDOWN || event == WM_XBUTTONDOWN) {
        const bool is_mouse = (event == WM_MBUTTONDOWN || event == WM_XBUTTONDOWN);
        const WPARAM resolved = is_mouse ? WPARAM(mouse_button_vk(event, key)) : normalize_key(key, flags);
        const uint16_t resolved_vk = uint16_t(resolved & 0xFFFFu);
        if (!resolved_vk) return false;
        const bool fg = !h.foreground || h.foreground();
        const bool dlg = h.dialog_open && h.dialog_open();

        // Track explicit player target actions so auto-target respects manual selections.
        if (fg && h.on_manual_input && event == WM_KEYDOWN
            && (resolved == VK_TAB
                || (resolved >= VK_F1 && resolved <= VK_F8) || resolved == VK_ESCAPE
                || (!dlg && ((resolved >= '0' && resolved <= '9')
                             || resolved == VK_OEM_MINUS || resolved == VK_OEM_PLUS)))) {
            h.on_manual_input();
        }

        const bool repeat = !is_mouse && ((uintptr_t(flags) & (uintptr_t(1) << 30)) != 0);
        // A fresh physical press (previous key state bit 30 == 0) always clears any stale held entry.
        if (!repeat) st.remove_vk(resolved_vk);
        if (st.has_vk(resolved_vk)) return true;

        const uint8_t mods = h.current_mods ? h.current_mods() : 0;
        const native_keymap::logic::Bindings binds = h.get_bindings ? h.get_bindings() : native_keymap::logic::defaults();
        const int bot_idx = native_keymap::logic::match_bot_cmd(binds, resolved_vk, mods);
        Action act = resolve_action(binds, resolved_vk, mods);
        if (act == ACT_NONE && bot_idx >= 0) act = ACT_BOT_CMD;
        if (act == ACT_NONE) return false;
        if (event == WM_SYSKEYDOWN && (mods & native_keymap::logic::KM_ALT) == 0) return false;
        if (!fg) {
            if (h.on_passthrough && !repeat) h.on_passthrough(resolved, dlg, "not_fg");
            return false;
        }
        if (h.text_input_focused && h.text_input_focused()) {
            if (h.on_passthrough && !repeat && (dlg || act == ACT_INTERACT)) h.on_passthrough(resolved, dlg, "text_focus");
            return false;
        }
        if (h.modal_blocking && h.modal_blocking()) {
            if (h.on_passthrough && !repeat && (dlg || act == ACT_INTERACT)) h.on_passthrough(resolved, dlg, "modal");
            return false;
        }

        bool handled = false;
        const char* pass_reason = "unhandled";
        if (dlg) {
            if (act == ACT_BOT_CMD) {
                pass_reason = "dlg_open";
            } else if (!h.dialog_keys_enabled || !h.dialog_keys_enabled()) {
                pass_reason = "dialogkeys_off";
            } else if (!repeat) {
                handled = h.on_dialog_action && h.on_dialog_action(act, resolved);
                if (!handled) pass_reason = "dialog_declined";
            } else if (act == ACT_INTERACT || act == ACT_DIGIT || is_nav_action(act)) {
                // Consume OS repeats cleanly: held nav keys repeat via unified UI-thread timer,
                // and stale keys held before dialogue opened never jump selection accidentally.
                handled = true;
            }
        } else if (!repeat) {
            if (act == ACT_INTERACT) {
                handled = h.on_interact_key && h.on_interact_key();
                if (!handled && bot_idx >= 0 && h.on_bot_cmd) handled = h.on_bot_cmd(bot_idx);
                if (!handled) pass_reason = "interact_none";
            } else if (bot_idx >= 0 && h.on_bot_cmd) {
                handled = h.on_bot_cmd(bot_idx);
                if (!handled) pass_reason = "bot_cmd_declined";
            } else {
                pass_reason = "dlg_closed";
            }
        } else {
            pass_reason = "dlg_closed";
        }
        if (handled) {
            st.add(resolved_vk, act);
            if (h.on_consumed) h.on_consumed(resolved, dlg, repeat);
            return true;
        }
        if (h.on_passthrough && !repeat && (dlg || act == ACT_INTERACT)) {
            h.on_passthrough(resolved, dlg, pass_reason);
        }
    }
    return false;
}

} // namespace input

namespace safety {

inline bool ptr_in_range(uintptr_t addr, size_t bytes, uintptr_t base, size_t size) {
    if (!base || size <= 0x1000 || addr < base + 0x1000) return false;
    const uintptr_t off = addr - base;
    return off <= size && bytes <= size - off;
}

// Pure highlight-transition resolver: NEVER casts or dereferences a cached pointer.
// Returns the live index in live_addrs[0..count-1] to un-hover, or -1 if the previously
// highlighted button was freed/replaced by UIHTMLView::SetHTML or matches target_addr.
inline int find_stale_highlight_index(uintptr_t last_addr, uintptr_t target_addr,
                                      const uintptr_t* live_addrs, size_t count) {
    if (!last_addr || last_addr == target_addr) return -1;
    for (size_t i = 0; i < count; ++i) {
        if (live_addrs[i] == last_addr) return int(i);
    }
    return -1;
}

// Copy badge-stripped button text into an independent std::wstring before calling UIButton::SetText
// (vtable +0x290 -> Game.dll 0x4a52a0). SetText writes the full string (+0x380) in-place before
// reading the same source pointer again to populate the displayed string (+0x358), so passing an
// interior pointer (cur + N) aliases and truncates the displayed text (e.g. "[F] Accept" -> "pt").
inline bool stripped_badge_copy(const wchar_t* cur, std::wstring& out) {
    if (!cur || !*cur) return false;
    const wchar_t* clean = action_interact::logic::strip_dialog_badge(cur);
    if (!clean || clean == cur) return false;
    out.assign(clean);
    return true;
}

// When SM_DIALOG_WINDOW opens a dialogue without a prior right-click/select, Game.dll 0x5d2ee
// calls ChangeState(3, 0, 0, 1), leaving state=3 (TALK) with substate=1 before 0x33fd9 sets
// substate=4. Promoting substate 1 -> 2 avoids substate 1's SELECTED approach branch in 0x54690.
inline bool promote_server_talk_substate(int state, int& substate) {
    if (state == 3 && substate == 1) {
        substate = 2;
        return true;
    }
    return false;
}

// UpdateStateTalk (Game.dll 0x54690, state == 3) calls HasValidTargetForCurrentState (0x43b60)
// at 0x546db on every frame BEFORE inspecting substate. When an NPC dialogue was opened via
// targetless [F] (no target, self, or another entity selected), 0x43b60 returns 0 and 0x54709
// calls ExitState (0x600d0) -> 0x59d6e -> CloseAllNpcDialogs (0x53970), closing the window one
// frame later. While CGame+0x1498 holds the active server NPC objectId and substate is neither
// 1 (native approach-to-talk) nor 0xf (closing), keep state 3 alive and demote substate 4/5 -> 2
// so 0x54c48 never calls FaceTarget(player_char, SELECTED) on NULL or an unrelated target.
inline bool keep_server_talk_alive(int state, int& substate, int dialog_npc_id, bool selected_matches_npc) {
    if (state != 3 || dialog_npc_id <= 0 || selected_matches_npc) return false;
    if (substate == 1 || substate == 0xf) return false;
    if (substate == 4 || substate == 5) {
        substate = 2;
    }
    return true;
}

// Brief arrival grace after pressing [F] on a talkable NPC so residual held/settling W/A/S/D
// movement keys do not trigger PollMovementKeys (0x171ee0 -> 0x172154 -> 0x172ac0 -> 0x83d0 ->
// 0x84a2 -> 0x84b3 -> 0xba4f -> 0x59d7a CloseAllNpcDialogs, or 0x17227b -> 0x71f82) on the frame
// SM_DIALOG_WINDOW arrives. Intentional movement after 350ms closes normally.
constexpr uint64_t INTERACT_MOVE_GRACE_MS = 350;
inline bool within_interact_move_grace(uint64_t now_ms, uint64_t last_talk_ms) {
    return last_talk_ms != 0 && now_ms >= last_talk_ms && (now_ms - last_talk_ms) < INTERACT_MOVE_GRACE_MS;
}

// Matches Game.dll PollMovementKeys (0x171fa8..0x171fe5) modifier semantics:
// a binding with mods == 0 matches regardless of held Alt/Ctrl/Shift, while a modified binding
// matches only when all required modifier bits are currently held.
inline bool key_spec_blocks_movement(const native_keymap::logic::KeySpec& spec, uint8_t cur_mods, bool key_down) {
    return spec.vk != 0 && key_down && ((spec.mods & cur_mods) == spec.mods);
}

// Suppress Game.dll's kind==4 TriggerMouseForward (0x172009 -> 0x171dd0, LMB+RMB or LMB+Panning)
// when clicking AFHInteract / dlg_dialog while rotating the camera with RMB, or during the brief
// post-[F] arrival settle grace. Leaves 3D-world LMB+RMB run-away and W/A/S/D walk-away intact.
inline bool should_suppress_mouse_forward(bool in_game, bool foreground, bool text_focus, bool modal_blocking,
                                          uint64_t now_ms, uint64_t last_talk_ms,
                                          bool dialog_open, bool cursor_over_dialog,
                                          bool cursor_over_interact, bool lmb_started_on_ui) {
    if (!in_game || !foreground || text_focus || modal_blocking) return false;
    if (within_interact_move_grace(now_ms, last_talk_ms)) return true;
    if (lmb_started_on_ui) return true;
    if (dialog_open && cursor_over_dialog) return true;
    if (cursor_over_interact) return true;
    return false;
}

// Bit layout for CloseRecord::mov_mask (logged as k=0x%x when chg_rva == 0x84b8).
constexpr uint16_t MOV_W     = 1u << 0;
constexpr uint16_t MOV_A     = 1u << 1;
constexpr uint16_t MOV_S     = 1u << 2;
constexpr uint16_t MOV_D     = 1u << 3;
constexpr uint16_t MOV_Q     = 1u << 4;
constexpr uint16_t MOV_E     = 1u << 5;
constexpr uint16_t MOV_UP    = 1u << 6;
constexpr uint16_t MOV_DOWN  = 1u << 7;
constexpr uint16_t MOV_LEFT  = 1u << 8;
constexpr uint16_t MOV_RIGHT = 1u << 9;
constexpr uint16_t MOV_SPACE = 1u << 10;
constexpr uint16_t MOV_PGUP  = 1u << 11;
constexpr uint16_t MOV_PGDN  = 1u << 12;
constexpr uint16_t MOV_LMB   = 1u << 13;
constexpr uint16_t MOV_RMB   = 1u << 14;

struct CloseRecord {
    uint32_t caller_rva = 0; // Return RVA inside caller of CloseAllNpcDialogs (0x53970)
    uint32_t exit_rva = 0;   // When caller_rva == 0x59d7a -> 0x600fd: return RVA of ExitState (0x600d0) caller
    uint32_t chg_rva = 0;    // When exit_rva == 0xba4f: return RVA of ChangeState (0xb000) caller
    uint32_t dt_ms = 0;
    uint32_t flags = 0;      // player_char + 0xb50 movement/auto-move bitmask
    uint16_t mov_mask = 0;   // Live movement/mouse bitmask when chg_rva == 0x84b8
    int state = -1;
    int substate = -1;
    int posture = -1;
    int dialog_npc = 0;
    uint16_t selected = 0;
};

struct CloseTrace {
    static constexpr size_t CAP = 6;
    CloseRecord items[CAP]{};
    uint32_t seq = 0;

    void push(const CloseRecord& rec) {
        items[seq % CAP] = rec;
        ++seq;
    }

    void format(char* out, size_t out_cap) const {
        if (!out || out_cap == 0) return;
        if (seq == 0) {
            std::snprintf(out, out_cap, "none");
            return;
        }
        const uint32_t count = seq < CAP ? seq : uint32_t(CAP);
        const uint32_t start = seq - count;
        size_t pos = 0;
        out[0] = 0;
        for (uint32_t i = 0; i < count && pos + 1 < out_cap; ++i) {
            const CloseRecord& r = items[(start + i) % CAP];
            char chain[48]{};
            if (r.exit_rva && r.chg_rva) {
                std::snprintf(chain, sizeof chain, "0x%x<-0x%x<-0x%x",
                              unsigned(r.caller_rva), unsigned(r.exit_rva), unsigned(r.chg_rva));
            } else if (r.exit_rva) {
                std::snprintf(chain, sizeof chain, "0x%x<-0x%x",
                              unsigned(r.caller_rva), unsigned(r.exit_rva));
            } else {
                std::snprintf(chain, sizeof chain, "0x%x", unsigned(r.caller_rva));
            }
            char keys[20]{};
            if (r.mov_mask != 0) {
                std::snprintf(keys, sizeof keys, ",k=0x%x", unsigned(r.mov_mask));
            }
            int n = std::snprintf(
                out + pos, out_cap - pos, "%s%s@%ums[st=%d,sub=%d,p=%d,f=0x%x,npc=%d,sel=%u%s]",
                i ? ";" : "", chain, unsigned(r.dt_ms),
                r.state, r.substate, r.posture, unsigned(r.flags), r.dialog_npc, unsigned(r.selected), keys);
            if (n <= 0) break;
            pos += size_t(n) < (out_cap - pos) ? size_t(n) : (out_cap - pos - 1);
        }
    }
};

} // namespace safety

#ifndef QUEST_DIALOG_TEST_HARNESS

constexpr int DIALOG_ID = 0xb3;
constexpr size_t MAX_CHOICES = 24;
constexpr size_t HTML_EXECUTE_LINK_RVA = 0x4c80b0;
constexpr size_t SCROLLBAR_SCROLL_RVA = 0x543510;
constexpr size_t POLL_MOVEMENT_SITE = 0x625d5;
constexpr size_t POLL_MOVEMENT_TARGET = 0x171ee0;
constexpr size_t MOUSE_FORWARD_POLL_SITE = 0x172009;
constexpr size_t MOUSE_FORWARD_TARGET = 0x171dd0;
constexpr size_t SM_DIALOG_ENTER_TALK_SITE = 0x5d2ee;
constexpr size_t CHANGE_STATE_TARGET = 0xb000;
constexpr size_t UPDATE_TALK_CHECK_SITE = 0x546db;
constexpr size_t HAS_VALID_TARGET_TARGET = 0x43b60;
constexpr size_t CLOSE_ALL_DIALOGS_ENTRY_RVA = 0x53970; // CloseAllNpcDialogs (sub rsp, 0x48)
constexpr size_t CLOSE_ALL_DIALOGS_CALL_SITE = 0x53992; // call 0x27be0
constexpr size_t CLOSE_ALL_DIALOGS_RET_RVA = 0x53997;
constexpr size_t ON_EXIT_STATE_ENTRY_RVA = 0x59a40;     // OnExitState (sub rsp, 0x478)
constexpr size_t ON_EXIT_STATE_RET_RVA = 0x59d7a;       // after call 0x53970
constexpr size_t EXIT_STATE_ENTRY_RVA = 0x600d0;        // ExitState (sub rsp, 0x68)
constexpr size_t EXIT_STATE_RET_RVA = 0x600fd;          // after call 0x59a40 (sole caller)
constexpr size_t CHANGE_STATE_EXIT_RET_RVA = 0xba4f;    // inside ChangeState (0xb000, sub rsp, 0x4f8)
constexpr size_t CLOSE_ALL_FRAME_STRIDE = 0x50;         // 0x48 + 8
constexpr size_t ON_EXIT_STATE_FRAME_STRIDE = 0x480;    // 0x478 + 8
constexpr size_t EXIT_STATE_FRAME_STRIDE = 0x70;        // 0x68 + 8
constexpr size_t CHANGE_STATE_FRAME_STRIDE = 0x500;     // 0x4f8 + 8
constexpr size_t CLOSE_NPC_DIALOG_TARGET = 0x27be0;
constexpr size_t CGAME_DIALOG_NPC_RVA = 0x130da68; // CGame (0x130c5d0) + 0x1498 (active server NPC objectId)
constexpr size_t DLG_SELECT_ACTIONS_OFF = 0xfd0; // std::wstring[10] (stride 0x28), verified Game.dll 0x6b60b3
constexpr UINT_PTR SUBCLASS_ID = 0x4146444Cu; // "AFDL"
constexpr const char* DIAG_FILE = "afui-interact-diag.cfg";

input::State input_state{};
HWND attached_hwnd = nullptr;
bool installed = false;
bool movement_hook_installed = false;
bool mouse_forward_hook_installed = false;
bool talk_state_hook_installed = false;
bool talk_keepalive_hook_installed = false;
bool close_trace_hook_installed = false;
std::atomic<bool> lmb_started_on_ui{false};
safety::CloseTrace close_trace{};
uint32_t last_logged_close_seq = 0;
bool last_dlg_open = false;
int execute_link_guard = 0; // 0 unchecked, 1 ok, -1 mismatch
int scrollbar_scroll_guard = 0; // 0 unchecked, 1 ok, -1 mismatch
int selected_idx = -1;
bool user_navigated = false;
uint64_t last_page_sig = 0;
uintptr_t last_highlighted_addr = 0; // Opaque address only; never cast back to Ptr or dereferenced.
WPARAM nav_hold_key = 0;
input::Action nav_hold_act = input::ACT_NONE;
ULONGLONG nav_hold_next_ms = 0;
std::atomic<ULONGLONG> nav_suppress_until_ms{0};
ULONGLONG last_diag_write_ms = 0;
extern "C" __declspec(dllexport) volatile uintptr_t AetherfallDialogDiagnostics[6] = {0, 0, 0, 0, 0, 0};
// [0] 0 waiting HWND, 1 subclass attached, 3 SetWindowSubclass failed;
// [1] F dialogue activations; [2] 1..9/Enter/Back/Nav dialogue activations; [3] consumed keydowns;
// [4] F consumed without closing; [5] decorated option batches.

bool execute_link_ready() {
    if (execute_link_guard != 0) return execute_link_guard > 0;
    static const unsigned char p_exec_link[] = {0x48, 0x8b, 0xc4, 0x48, 0x81, 0xec, 0xd8, 0x0a, 0x00, 0x00};
    bool ok = action_interact::check_bytes(HTML_EXECUTE_LINK_RVA, p_exec_link, sizeof p_exec_link);
    execute_link_guard = ok ? 1 : -1;
    return ok;
}

bool scrollbar_scroll_ready() {
    if (scrollbar_scroll_guard != 0) return scrollbar_scroll_guard > 0;
    static const unsigned char p_scroll[] = {0x40, 0x53, 0x48, 0x83, 0xec, 0x40, 0xf3, 0x0f, 0x10, 0x91};
    bool ok = action_interact::check_bytes(SCROLLBAR_SCROLL_RVA, p_scroll, sizeof p_scroll);
    scrollbar_scroll_guard = ok ? 1 : -1;
    return ok;
}

size_t game_image_size() {
    static size_t cached = 0;
    if (cached) return cached;
    auto* g = game();
    if (!g || !readable(g, 0x100)) return 0;
    const uint32_t e_lfanew = *reinterpret_cast<const uint32_t*>(g + 0x3c);
    if (e_lfanew < 0x40 || e_lfanew > 0x1000 || !readable(g + e_lfanew, 0x60)) return 0;
    if (*reinterpret_cast<const uint32_t*>(g + e_lfanew) != 0x00004550u) return 0;
    cached = *reinterpret_cast<const uint32_t*>(g + e_lfanew + 0x50);
    return cached;
}

bool in_game_image(uintptr_t addr, size_t bytes) {
    auto* g = game();
    return g && safety::ptr_in_range(addr, bytes, reinterpret_cast<uintptr_t>(g), game_image_size());
}

bool executable_ptr(uintptr_t addr) {
    if (in_game_image(addr, 1)) return true;
    if (addr < 0x10000 || addr > 0x00007FFFFFFFFFFFull) return false;
    MEMORY_BASIC_INFORMATION m{};
    if (!VirtualQuery(reinterpret_cast<const void*>(addr), &m, sizeof m) || m.State != MEM_COMMIT) return false;
    if (m.Protect & (PAGE_GUARD | PAGE_NOACCESS)) return false;
    constexpr DWORD EXEC_MASK = PAGE_EXECUTE | PAGE_EXECUTE_READ | PAGE_EXECUTE_READWRITE | PAGE_EXECUTE_WRITECOPY;
    return (m.Protect & EXEC_MASK) != 0;
}

bool vtable_slot_ok(Ptr obj, size_t slot) {
    if (!obj || (slot & 7) != 0 || !readable(obj, sizeof(Ptr))) return false;
    const uintptr_t vt = reinterpret_cast<uintptr_t>(field<Ptr>(obj, 0));
    if ((vt & 7) != 0 || !in_game_image(vt, slot + sizeof(Ptr))) return false;
    const uintptr_t fn = *reinterpret_cast<const uintptr_t*>(vt + slot);
    return executable_ptr(fn);
}

bool safe_effectively_shown(Ptr w) {
    for (int depth = 0; w && depth < 128; ++depth) {
        if (!readable(w, 0x298) || !vtable_slot_ok(w, 0xb8)) return false;
        if ((method<int(*)(Ptr)>(w, 0xb8)(w) & 1) == 0) return false;
        w = field<Ptr>(w, 0x290);
        if (!w) return true;
    }
    return false;
}

bool button_ready(Ptr button) {
    return readable(button, 0x298)
        && vtable_slot_ok(button, 0x10)
        && vtable_slot_ok(button, 0xb8)
        && method<int(*)(Ptr)>(button, 0x10)(button) == 0x2001
        && (method<uintptr_t(*)(Ptr)>(button, 0xb8)(button) & 7) == 7
        && safe_effectively_shown(button);
}

bool excluded_choice_name(Ptr button) {
    if (!vtable_slot_ok(button, 0xa8)) return true;
    const char* name = method<const char*(*)(Ptr)>(button, 0xa8)(button);
    if (!name || !readable(name, 1) || !*name) return false;
    return !std::strcmp(name, "help")
        || !std::strcmp(name, "prev_html")
        || !std::strcmp(name, "reward_item_select")
        || !std::strcmp(name, "extra_reward_item_select")
        || !std::strcmp(name, "close")
        || !std::strcmp(name, "cancel")
        || !std::strcmp(name, "refuse")
        || !std::strcmp(name, "refuse_simple");
}

bool resolve_action_is_close(Ptr self, const char* action) {
    if (action_interact::logic::is_close_action_str(action)) return true;
    const int sel_idx = action_interact::logic::parse_select_index(action);
    if (sel_idx < 0 || !self || !readable(self, DLG_SELECT_ACTIONS_OFF + 10 * 0x28)) return false;
    const unsigned char* ws = static_cast<const unsigned char*>(self) + DLG_SELECT_ACTIONS_OFF + size_t(sel_idx) * 0x28;
    const size_t len = *reinterpret_cast<const size_t*>(ws + 0x18);
    const size_t cap = *reinterpret_cast<const size_t*>(ws + 0x20);
    if (!len || len > 512) return false;
    const wchar_t* ptr = (cap >= 8) ? *reinterpret_cast<const wchar_t* const*>(ws + 0x08)
                                    : reinterpret_cast<const wchar_t*>(ws + 0x08);
    if (!ptr || !readable(ptr, sizeof(wchar_t))) return false;
    return action_interact::logic::is_close_action_wstr(ptr);
}

struct Choice {
    enum class Kind : uint8_t { None = 0, Button = 1, HtmlLink = 2 };
    Kind kind = Kind::None;
    Ptr button = nullptr;
    Rect rect{};
    bool is_close = false;
    uint8_t flag0 = 0;
    uint8_t flag1 = 0;
    int link_id = 0;
    char href[260]{};
};

Ptr dialog_html_view(Ptr self) {
    if (!readable(self, 0x538)) return nullptr;
    Ptr html = field<Ptr>(self, 0x530);
    if (readable(html, 0x298) && vtable_slot_ok(html, 0x10)
        && method<int(*)(Ptr)>(html, 0x10)(html) == 0x2010) {
        return html;
    }
    return widget(DIALOG_ID, "html_view", 0x2010);
}

// Fallback scanner for inline <a href="..."> hyperlinks inside UIHTMLView's parsed DOM ([html + 0x6f0]),
// matching Game.dll RenderDocument (0x4c4d10), RenderTable (0x4c4e40), RenderParagraph (0x4c5140),
// and the TAG_STRIDE table (0xc3e9b0). Used when a dialog page renders inline links instead of <button>.
void collect_dom_links(Ptr self, const unsigned char* doc, Choice (&out)[MAX_CHOICES], size_t& count,
                       const void* (&seen_paras)[64], size_t& seen_para_count,
                       int (&seen_links)[64], size_t& seen_link_count, int depth) {
    if (depth > 6 || count >= MAX_CHOICES || !doc || !readable(doc, 0x58)) return;
    static constexpr uint16_t TAG_STRIDE[32] = {
        1, 36, 4, 274, 260, 1, 244, 1, 1, 1, 1, 1, 1, 1, 376, 176,
        1, 6, 122, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1
    };
    const unsigned char* blocks = *reinterpret_cast<const unsigned char* const*>(doc + 0x38);
    const int block_count = *reinterpret_cast<const int*>(doc + 0x40);
    if (!blocks || block_count <= 0 || block_count > 512) return;
    for (int bi = 0; bi < block_count && count < MAX_CHOICES; ++bi) {
        const unsigned char* blk = blocks + size_t(bi) * 0x58;
        if (!readable(blk, 0x58)) break;
        const int btype = *reinterpret_cast<const int*>(blk + 0x00);
        if (btype == 0) {
            const unsigned char* para = *reinterpret_cast<const unsigned char* const*>(blk + 0x30);
            for (int pguard = 0; para && pguard < 64 && count < MAX_CHOICES; ++pguard) {
                if (!readable(para, 0x28)) break;
                const int slen = *reinterpret_cast<const int*>(para + 0x20);
                if (slen <= 0 || slen > 65536) break;
                bool dup_para = false;
                for (size_t sp = 0; sp < seen_para_count; ++sp) {
                    if (seen_paras[sp] == para) { dup_para = true; break; }
                }
                if (dup_para) break;
                if (seen_para_count < 64) seen_paras[seen_para_count++] = para;
                const wchar_t* stream = *reinterpret_cast<const wchar_t* const*>(para + 0x18);
                if (stream && readable(stream, size_t(slen) * sizeof(wchar_t))) {
                    int pos = 0;
                    while (pos < slen && count < MAX_CHOICES) {
                        const uint16_t tok = uint16_t(stream[pos]);
                        if (tok >= 0x20) { ++pos; continue; }
                        const uint16_t step = TAG_STRIDE[tok];
                        if (tok == 6 && pos + 244 <= slen) {
                            const unsigned char* style = reinterpret_cast<const unsigned char*>(stream + pos + 1);
                            const char* href = reinterpret_cast<const char*>(style + 0x88);
                            const uint8_t is_dic = style[0x1dc];
                            const uint8_t is_web = style[0x1dd];
                            const int link_id = *reinterpret_cast<const int*>(style + 0x1e0);
                            if (href[0] && !is_dic && !is_web && !action_interact::logic::is_ignorable_html_href(href)) {
                                char safe_href[260]{};
                                size_t hlen = 0;
                                while (hlen < 259 && href[hlen]) { safe_href[hlen] = href[hlen]; ++hlen; }
                                safe_href[hlen] = 0;
                                bool dup_link = false;
                                if (link_id != 0) {
                                    for (size_t sl = 0; sl < seen_link_count; ++sl) {
                                        if (seen_links[sl] == link_id) { dup_link = true; break; }
                                    }
                                }
                                if (!dup_link && count > 0 && std::strcmp(out[count - 1].href, safe_href) == 0) {
                                    dup_link = true;
                                }
                                if (!dup_link && hlen > 0) {
                                    if (link_id != 0 && seen_link_count < 64) seen_links[seen_link_count++] = link_id;
                                    Choice ch{};
                                    ch.kind = Choice::Kind::HtmlLink;
                                    ch.is_close = resolve_action_is_close(self, safe_href);
                                    ch.flag0 = is_dic;
                                    ch.flag1 = is_web;
                                    ch.link_id = link_id;
                                    std::memcpy(ch.href, safe_href, hlen + 1);
                                    out[count++] = ch;
                                }
                            }
                        }
                        pos += step ? int(step) : 1;
                    }
                }
                const unsigned char* next = *reinterpret_cast<const unsigned char* const*>(para + 0x08);
                if (!next || next == para) break;
                para = next;
            }
        } else if (btype == 1) {
            const unsigned char* wrap = *reinterpret_cast<const unsigned char* const*>(blk + 0x30);
            if (!wrap || !readable(wrap, 0x20)) continue;
            const unsigned char* tbl = *reinterpret_cast<const unsigned char* const*>(wrap + 0x18);
            if (!tbl || !readable(tbl, 0x1e0)) continue;
            const unsigned char* cells = *reinterpret_cast<const unsigned char* const*>(tbl + 0x1d2);
            const int cell_count = *reinterpret_cast<const int*>(tbl + 0x1da);
            if (!cells || cell_count <= 0 || cell_count > 256) continue;
            for (int ci = 0; ci < cell_count && count < MAX_CHOICES; ++ci) {
                const unsigned char* cell = cells + size_t(ci) * 0x260;
                if (!readable(cell, 0x240)) break;
                collect_dom_links(self, cell + 0x1e8, out, count, seen_paras, seen_para_count,
                                  seen_links, seen_link_count, depth + 1);
            }
        }
    }
}

size_t collect_choices(Ptr self, Ptr html, Choice (&out)[MAX_CHOICES]) {
    if (!readable(html, 0x298) || !vtable_slot_ok(html, 0x10)
        || method<int(*)(Ptr)>(html, 0x10)(html) != 0x2010) {
        return 0;
    }
    Ptr pending[256]{};
    Choice found[64]{};
    size_t found_count = 0;
    int begin = 0, end = 1;
    pending[0] = html;
    while (begin < end) {
        Ptr current = pending[begin++];
        if (!readable(current, 0x298) || !safe_effectively_shown(current)) continue;
        if (button_ready(current) && !excluded_choice_name(current) && vtable_slot_ok(current, 0x5f8)) {
            const char* action = method<const char*(*)(Ptr)>(current, 0x5f8)(current);
            if (action && readable(action, 1) && *action) {
                Rect rect = screen_rect(current);
                if (rect.w > 0.0 && rect.h > 0.0 && found_count < 64) {
                    Choice ch{};
                    ch.kind = Choice::Kind::Button;
                    ch.button = current;
                    ch.rect = rect;
                    ch.is_close = resolve_action_is_close(self, action);
                    found[found_count++] = ch;
                }
            }
        }
        if (!vtable_slot_ok(current, 0x2f0) || !vtable_slot_ok(current, 0x2e8)) continue;
        int count = method<int(*)(Ptr)>(current, 0x2f0)(current);
        if (count < 0 || count > 256) continue;
        for (int i = 0; i < count && end < 256; ++i) {
            Ptr child_w = method<Ptr(*)(Ptr, int)>(current, 0x2e8)(current, i);
            if (child_w && child_w != current) pending[end++] = child_w;
        }
    }
    if (found_count > 0) {
        std::stable_sort(found, found + found_count, [](const Choice& a, const Choice& b) {
            if (std::fabs(a.rect.y - b.rect.y) > 4.0) return a.rect.y < b.rect.y;
            return a.rect.x < b.rect.x;
        });
        const size_t limit = found_count < MAX_CHOICES ? found_count : MAX_CHOICES;
        for (size_t i = 0; i < limit; ++i) out[i] = found[i];
        return limit;
    }
    if (!readable(html, 0x748)) return 0;
    size_t link_count = 0;
    const void* seen_paras[64]{};
    size_t seen_para_count = 0;
    int seen_links[64]{};
    size_t seen_link_count = 0;
    collect_dom_links(self, static_cast<const unsigned char*>(html) + 0x6f0, out, link_count,
                      seen_paras, seen_para_count, seen_links, seen_link_count, 0);
    return link_count;
}

Ptr ready_confirm_button() {
    for (const char* name : {"accept", "accept_simple", "ok"}) {
        Ptr candidate = widget(DIALOG_ID, name, 0x2001);
        if (button_ready(candidate)) return candidate;
    }
    return nullptr;
}

bool click_button(Ptr button) {
    if (!button_ready(button) || !vtable_slot_ok(button, 0x360) || !vtable_slot_ok(button, 0x600)) return false;
    Ptr root = method<Ptr(*)(Ptr)>(button, 0x360)(button);
    if (!root || !vtable_slot_ok(root, 0x538) || action_interact::dlg_has_modal_child(root)) return false;
    // UIButton::Click (+0x600, 0x4a5630) rechecks modal ownership and native visible/active/enabled flags.
    method<void(*)(Ptr)>(button, 0x600)(button);
    return true;
}

bool execute_html_link(Ptr self, Ptr html, const Choice& choice) {
    if (choice.kind != Choice::Kind::HtmlLink || !choice.href[0]) return false;
    if (!execute_link_ready() || !readable(html, 0x9a8) || !vtable_slot_ok(html, 0x10)
        || method<int(*)(Ptr)>(html, 0x10)(html) != 0x2010
        || action_interact::dlg_has_modal_child(self)) {
        return false;
    }
    // Verified byte-for-byte against Game.dll UIHTMLView::ExecuteLink (0x4c80b0) and HitTestLink (0x4c87f2..0x4c8833).
    field<int>(html, 0x778) = 1;
    auto* dest = static_cast<char*>(html) + 0x790;
    size_t hlen = 0;
    while (hlen < 0x103 && choice.href[hlen]) { dest[hlen] = choice.href[hlen]; ++hlen; }
    dest[hlen] = 0;
    field<uint8_t>(html, 0x894) = choice.flag0;
    field<uint8_t>(html, 0x895) = choice.flag1;
    field<int>(html, 0x898) = choice.link_id;
    native<void(*)(Ptr)>(HTML_EXECUTE_LINK_RVA)(html);
    return true;
}

bool activate_choice(Ptr self, Ptr html, const Choice& choice) {
    if (choice.kind == Choice::Kind::Button) return click_button(choice.button);
    if (choice.kind == Choice::Kind::HtmlLink) return execute_html_link(self, html, choice);
    return false;
}

uint64_t compute_page_signature(const Choice* choices, size_t count, Ptr confirm) {
    uint64_t h = 14695981039346656037ull;
    auto mix = [&](uint64_t v) { h ^= v; h *= 1099511628211ull; };
    mix(uint64_t(count));
    mix(reinterpret_cast<uintptr_t>(confirm));
    for (size_t i = 0; i < count; ++i) {
        mix(uint64_t(choices[i].kind));
        if (choices[i].kind == Choice::Kind::Button) {
            mix(reinterpret_cast<uintptr_t>(choices[i].button));
        } else {
            mix(uint64_t(choices[i].link_id));
            for (size_t k = 0; choices[i].href[k] && k < 64; ++k) mix(uint8_t(choices[i].href[k]));
        }
    }
    return h;
}

void sync_page_selection(const Choice* choices, size_t count, Ptr confirm) {
    const uint64_t sig = compute_page_signature(choices, count, confirm);
    if (sig != last_page_sig) {
        last_page_sig = sig;
        user_navigated = false;
        nav_hold_key = 0;
        selected_idx = -1;
        if (count > 0) {
            selected_idx = 0;
            for (size_t i = 0; i < count; ++i) {
                if (!choices[i].is_close) {
                    selected_idx = int(i);
                    break;
                }
            }
        }
    } else if (count == 0) {
        selected_idx = -1;
        user_navigated = false;
    } else if (selected_idx < 0 || size_t(selected_idx) >= count) {
        selected_idx = 0;
    }
}

void apply_visual_highlight(Ptr html, const Choice* choices, size_t count, bool on) {
    Ptr target_btn = nullptr;
    if (on && selected_idx >= 0 && size_t(selected_idx) < count
        && choices[selected_idx].kind == Choice::Kind::Button) {
        target_btn = choices[selected_idx].button;
    }
    const uintptr_t target_addr = reinterpret_cast<uintptr_t>(target_btn);
    if (last_highlighted_addr && last_highlighted_addr != target_addr) {
        uintptr_t live_addrs[MAX_CHOICES]{};
        const size_t n = count < MAX_CHOICES ? count : MAX_CHOICES;
        for (size_t i = 0; i < n; ++i) {
            live_addrs[i] = (choices[i].kind == Choice::Kind::Button)
                ? reinterpret_cast<uintptr_t>(choices[i].button) : 0;
        }
        const int prev_idx = safety::find_stale_highlight_index(last_highlighted_addr, target_addr, live_addrs, n);
        if (prev_idx >= 0) {
            Ptr prev = choices[prev_idx].button;
            if (button_ready(prev) && vtable_slot_ok(prev, 0x5b8) && vtable_slot_ok(prev, 0x5b0)
                && method<int(*)(Ptr)>(prev, 0x5b8)(prev) == 1) {
                method<void(*)(Ptr, int)>(prev, 0x5b0)(prev, 0);
            }
        }
        last_highlighted_addr = 0;
    }
    if (target_btn && button_ready(target_btn)
        && vtable_slot_ok(target_btn, 0x5b8) && vtable_slot_ok(target_btn, 0x5b0)) {
        if (method<int(*)(Ptr)>(target_btn, 0x5b8)(target_btn) == 0) {
            method<void(*)(Ptr, int)>(target_btn, 0x5b0)(target_btn, 1);
        }
        last_highlighted_addr = target_addr;
    } else {
        last_highlighted_addr = 0;
    }
    if (on && html && readable(html, 0x9a8) && vtable_slot_ok(html, 0x10)
        && method<int(*)(Ptr)>(html, 0x10)(html) == 0x2010
        && selected_idx >= 0 && size_t(selected_idx) < count
        && choices[selected_idx].kind == Choice::Kind::HtmlLink) {
        field<int>(html, 0x898) = choices[selected_idx].link_id;
    }
}

void scroll_button_into_view(Ptr html, Ptr btn) {
    if (!html || !btn || !scrollbar_scroll_ready() || !readable(html, 0x760)
        || !vtable_slot_ok(html, 0x10) || method<int(*)(Ptr)>(html, 0x10)(html) != 0x2010
        || !safe_effectively_shown(html) || !button_ready(btn)) {
        return;
    }
    Ptr sb = field<Ptr>(html, 0x2f0);
    if (!sb || !readable(sb, 0x444) || !vtable_slot_ok(sb, 0xb8)) return;
    if ((method<uintptr_t(*)(Ptr)>(sb, 0xb8)(sb) & 1) == 0) return;
    const Rect vr = screen_rect(html);
    const Rect br = screen_rect(btn);
    if (vr.h <= 0.0 || br.h <= 0.0) return;
    double delta_y = 0.0;
    if (br.y < vr.y + 4.0) {
        delta_y = br.y - (vr.y + 8.0);
    } else if (br.y + br.h > vr.y + vr.h - 4.0) {
        delta_y = (br.y + br.h) - (vr.y + vr.h - 8.0);
    } else {
        return;
    }
    const double max_scroll = field<double>(html, 0x750) + field<double>(html, 0x6d0) - field<double>(html, 0x88);
    if (!std::isfinite(max_scroll) || max_scroll <= 1.0) return;
    const double cur_scroll = field<double>(html, 0x348);
    if (!std::isfinite(cur_scroll)) return;
    double target_scroll = cur_scroll + delta_y;
    if (target_scroll < 0.0) target_scroll = 0.0;
    if (target_scroll > max_scroll) target_scroll = max_scroll;
    const float cur_ratio = field<float>(sb, 0x434);
    const float target_ratio = float(target_scroll / max_scroll);
    const float scale = field<float>(sb, 0x438) * field<float>(sb, 0x43c);
    if (std::isfinite(cur_ratio) && std::isfinite(target_ratio) && std::isfinite(scale) && std::fabs(scale) > 1e-6f) {
        native<void(*)(Ptr, float)>(SCROLLBAR_SCROLL_RVA)(sb, (cur_ratio - target_ratio) / scale);
    }
}

const wchar_t* read_button_text(Ptr button) {
    if (!readable(button, 0x3a8)) return nullptr;
    if (vtable_slot_ok(button, 0x5e0)) {
        const wchar_t* full = method<const wchar_t*(*)(Ptr)>(button, 0x5e0)(button);
        if (full && readable(full, 2) && *full) return full;
    }
    if (vtable_slot_ok(button, 0x298)) {
        const wchar_t* shown_t = method<const wchar_t*(*)(Ptr)>(button, 0x298)(button);
        if (shown_t && readable(shown_t, 2) && *shown_t) return shown_t;
    }
    return nullptr;
}

bool decorate_choices(Ptr html, const Choice* choices, size_t count, bool on) {
    const double html_inner_w = (html && readable(html, 0x70)) ? std::max(80.0, field<Rect>(html, 0x50).w - 28.0) : 356.0;
    bool any_changed = false;
    for (size_t i = 0; i < count; ++i) {
        if (choices[i].kind != Choice::Kind::Button) continue;
        Ptr btn = choices[i].button;
        if (!vtable_slot_ok(btn, 0x290)) continue;
        const wchar_t* cur = read_button_text(btn);
        if (!cur || !*cur) continue;
        if (on) {
            const wchar_t* clean = action_interact::logic::strip_dialog_badge(cur);
            const wchar_t key_ch = (i < 9) ? wchar_t(L'1' + i) : 0;
            const bool is_sel = (selected_idx == int(i));
            std::wstring want = action_interact::logic::apply_dialog_badge(cur, key_ch, is_sel);
            if (!want.empty() && std::wcscmp(cur, want.c_str()) != 0) {
                if (clean == cur && readable(btn, 0x70) && vtable_slot_ok(btn, 0x1a8)) {
                    Rect local = field<Rect>(btn, 0x50);
                    double limit_x = html_inner_w;
                    for (size_t j = 0; j < count; ++j) {
                        if (j == i || choices[j].kind != Choice::Kind::Button) continue;
                        if (std::fabs(choices[j].rect.y - choices[i].rect.y) < 12.0 && choices[j].rect.x > choices[i].rect.x) {
                            const double gap = (choices[j].rect.x - choices[i].rect.x) - 4.0;
                            if (gap > local.w && local.x + gap < limit_x) limit_x = local.x + gap;
                        }
                    }
                    const double target_w = std::min(local.w + 40.0, std::max(local.w, limit_x - local.x));
                    if (target_w > local.w + 0.5) {
                        local.w = target_w;
                        method<void(*)(Ptr, const Rect*)>(btn, 0x1a8)(btn, &local);
                    }
                }
                method<void(*)(Ptr, const wchar_t*)>(btn, 0x290)(btn, want.c_str());
                any_changed = true;
            }
        } else if (std::wstring restored; safety::stripped_badge_copy(cur, restored)) {
            method<void(*)(Ptr, const wchar_t*)>(btn, 0x290)(btn, restored.c_str());
            any_changed = true;
        }
    }
    return any_changed;
}

void write_diag(const char* event_name, WPARAM key, bool dlg_open, bool handled, const char* detail, bool force = false) {
    const ULONGLONG now = GetTickCount64();
    if (!force && last_diag_write_ms && now - last_diag_write_ms < 150) return;
    last_diag_write_ms = now;
    Ptr self = dialog(DIALOG_ID);
    const bool open_now = dlg_open && safe_effectively_shown(self);
    Choice tmp[MAX_CHOICES]{};
    const size_t choices = open_now ? collect_choices(self, dialog_html_view(self), tmp) : 0;
    const bool confirm = open_now && ready_confirm_button() != nullptr;
    char closes_buf[640]{};
    close_trace.format(closes_buf, sizeof closes_buf);
    char buf[1152]{};
    int n = std::snprintf(
        buf, sizeof buf,
        "ver=%s\nevent=%s\nhwnd=0x%llx\nattached=%d\nstate=%d\ndlg=%d\nchoices=%zu\nconfirm=%d\n"
        "sel=%d,nav=%d,mh=%d,th=%d,tk=%d,ct=%d,mf=%d\ntextfocus=%d\nmodal=%d\ndlg_modal=%d\nkey=0x%x\nhandled=%d\ndetail=%s\n"
        "opts=auto:%d,interact:%d,dlgkeys:%d\n"
        "diag_dlg=%llu,%llu,%llu,%llu,%llu,%llu\n"
        "diag_act=%llu,%llu,%llu,%llu,%llu,%llu,srv=%u\n"
        "closes=%s\n",
        CORE_VERSION, event_name ? event_name : "",
        static_cast<unsigned long long>(reinterpret_cast<uintptr_t>(attached_hwnd)),
        attached_hwnd ? 1 : 0,
        game() && readable(game() + action_interact::GAME_STATE_RVA, 4) ? global<int>(action_interact::GAME_STATE_RVA) : -1,
        dlg_open ? 1 : 0, choices, confirm ? 1 : 0,
        selected_idx, user_navigated ? 1 : 0, movement_hook_installed ? 1 : 0,
        talk_state_hook_installed ? 1 : 0, talk_keepalive_hook_installed ? 1 : 0,
        close_trace_hook_installed ? 1 : 0, mouse_forward_hook_installed ? 1 : 0,
        action_interact::is_text_input_focused() ? 1 : 0,
        action_interact::has_modal_dialog() ? 1 : 0,
        (self && action_interact::dlg_has_modal_child(self)) ? 1 : 0,
        unsigned(key), handled ? 1 : 0, detail ? detail : "",
        action_interact::auto_target_enabled() ? 1 : 0,
        action_interact::nearby_interact_enabled() ? 1 : 0,
        action_interact::dialog_keys_enabled() ? 1 : 0,
        static_cast<unsigned long long>(AetherfallDialogDiagnostics[0]),
        static_cast<unsigned long long>(AetherfallDialogDiagnostics[1]),
        static_cast<unsigned long long>(AetherfallDialogDiagnostics[2]),
        static_cast<unsigned long long>(AetherfallDialogDiagnostics[3]),
        static_cast<unsigned long long>(AetherfallDialogDiagnostics[4]),
        static_cast<unsigned long long>(AetherfallDialogDiagnostics[5]),
        static_cast<unsigned long long>(action_interact::AetherfallActionDiagnostics[0]),
        static_cast<unsigned long long>(action_interact::AetherfallActionDiagnostics[1]),
        static_cast<unsigned long long>(action_interact::AetherfallActionDiagnostics[2]),
        static_cast<unsigned long long>(action_interact::AetherfallActionDiagnostics[3]),
        static_cast<unsigned long long>(action_interact::AetherfallActionDiagnostics[4]),
        static_cast<unsigned long long>(action_interact::AetherfallActionDiagnostics[5]),
        unsigned(action_interact::server_interact_sent.load(std::memory_order_relaxed)),
        closes_buf);
    if (n > 0) save_file(DIAG_FILE, buf, size_t(n < int(sizeof buf) ? n : int(sizeof buf) - 1));
}

bool step_dialog_nav(int delta) {
    Ptr self = dialog(DIALOG_ID);
    if (!safe_effectively_shown(self) || action_interact::is_text_input_focused()
        || action_interact::has_modal_dialog() || action_interact::dlg_has_modal_child(self)) {
        return false;
    }
    if (!action_interact::dialog_keys_enabled()) return false;
    nav_suppress_until_ms.store(GetTickCount64() + 300, std::memory_order_release);

    Ptr html = dialog_html_view(self);
    Choice choices[MAX_CHOICES]{};
    const size_t choice_count = collect_choices(self, html, choices);
    Ptr confirm = ready_confirm_button();
    sync_page_selection(choices, choice_count, confirm);
    if (choice_count == 0) {
        return true; // Consume nav key while dialogue is open so W/S/Up/Down never walk away from the NPC.
    }
    selected_idx = (choice_count == 1) ? 0 : action_interact::logic::step_selection(selected_idx, choice_count, delta);
    user_navigated = true;
    apply_visual_highlight(html, choices, choice_count, true);
    if (decorate_choices(html, choices, choice_count, true)) ++AetherfallDialogDiagnostics[5];
    if (selected_idx >= 0 && size_t(selected_idx) < choice_count
        && choices[selected_idx].kind == Choice::Kind::Button) {
        scroll_button_into_view(html, choices[selected_idx].button);
    }
    ++AetherfallDialogDiagnostics[2];
    return true;
}

bool activate_dialog(input::Action act, WPARAM key) {
    Ptr self = dialog(DIALOG_ID);
    if (!safe_effectively_shown(self) || action_interact::is_text_input_focused()
        || action_interact::has_modal_dialog() || action_interact::dlg_has_modal_child(self)) {
        return false;
    }
    if (!action_interact::dialog_keys_enabled()) return false;

    if (const int delta = input::nav_delta_action(act); delta != 0) {
        if (step_dialog_nav(delta)) {
            nav_hold_key = key;
            nav_hold_act = act;
            nav_hold_next_ms = GetTickCount64() + 320;
            return true;
        }
        return false;
    }

    Ptr html = dialog_html_view(self);
    Choice choices[MAX_CHOICES]{};
    const size_t choice_count = collect_choices(self, html, choices);
    Ptr confirm = ready_confirm_button();
    sync_page_selection(choices, choice_count, confirm);

    auto first_non_close = [&]() -> const Choice* {
        for (size_t i = 0; i < choice_count; ++i) {
            if (!choices[i].is_close) return &choices[i];
        }
        return nullptr;
    };

    if (act == input::ACT_INTERACT) {
        if (user_navigated && selected_idx >= 0 && size_t(selected_idx) < choice_count
            && activate_choice(self, html, choices[selected_idx])) {
            ++AetherfallDialogDiagnostics[1];
            return true;
        }
        if (confirm && click_button(confirm)) {
            ++AetherfallDialogDiagnostics[1];
            return true;
        }
        if (const Choice* first = first_non_close(); first && activate_choice(self, html, *first)) {
            ++AetherfallDialogDiagnostics[1];
            return true;
        }
        // Always consume bound Interact/Confirm key while dlg_dialog is open so stock actions never leak.
        ++AetherfallDialogDiagnostics[4];
        return true;
    }

    if (act == input::ACT_DIGIT && key >= '1' && key <= '9') {
        const size_t idx = size_t(key - '1');
        if (idx < choice_count && activate_choice(self, html, choices[idx])) {
            ++AetherfallDialogDiagnostics[2];
            return true;
        }
        if (key == '1' && choice_count == 0 && confirm && click_button(confirm)) {
            ++AetherfallDialogDiagnostics[2];
            return true;
        }
        // Always consume 1..9 while dlg_dialog is open so quickbar skills never cast during NPC dialogue.
        return true;
    }

    if (act == input::ACT_RETURN) {
        if (user_navigated && selected_idx >= 0 && size_t(selected_idx) < choice_count
            && activate_choice(self, html, choices[selected_idx])) {
            ++AetherfallDialogDiagnostics[2];
            return true;
        }
        if (confirm && click_button(confirm)) {
            ++AetherfallDialogDiagnostics[2];
            return true;
        }
        if (const Choice* first = first_non_close(); first && activate_choice(self, html, *first)) {
            ++AetherfallDialogDiagnostics[2];
            return true;
        }
        // Always consume Enter while dlg_dialog is open so it never leaks into chat.
        return true;
    }

    if (act == input::ACT_BACK) {
        Ptr back = widget(DIALOG_ID, "prev_html", 0x2001);
        if (back && click_button(back)) {
            ++AetherfallDialogDiagnostics[2];
            return true;
        }
        return false;
    }

    return false;
}

bool live_in_game() {
    auto* g = game();
    return g && readable(g + action_interact::GAME_STATE_RVA, sizeof(int))
        && global<int>(action_interact::GAME_STATE_RVA) == action_interact::GAME_STATE_INGAME;
}

bool live_dialog_open() { return safe_effectively_shown(dialog(DIALOG_ID)); }

bool live_modal_blocking() {
    if (action_interact::has_modal_dialog()) return true;
    Ptr self = dialog(DIALOG_ID);
    return safe_effectively_shown(self) && action_interact::dlg_has_modal_child(self);
}

uint8_t live_current_mods() {
    uint8_t m = 0;
    if ((GetKeyState(VK_MENU) & 0x8000) != 0) m |= native_keymap::logic::KM_ALT;
    if ((GetKeyState(VK_CONTROL) & 0x8000) != 0) m |= native_keymap::logic::KM_CTRL;
    if ((GetKeyState(VK_SHIFT) & 0x8000) != 0) m |= native_keymap::logic::KM_SHIFT;
    return m;
}

void live_on_consumed(WPARAM key, bool dlg_open, bool repeat) {
    ++AetherfallDialogDiagnostics[3];
    if (!repeat) write_diag("key", key, live_dialog_open(), true, dlg_open ? "dialog" : "interact");
}

void live_on_passthrough(WPARAM key, bool dlg_open, const char* reason) {
    write_diag("key", key, dlg_open, false, reason);
}

void live_on_key_up(WPARAM key) {
    if (key == 0 || key == nav_hold_key) {
        nav_hold_key = 0;
        nav_hold_act = input::ACT_NONE;
        nav_hold_next_ms = 0;
    }
}

bool dialog_nav_blocks_movement() {
    if (!image || !live_in_game() || !live_dialog_open() || !action_interact::dialog_keys_enabled()) return false;
    if (action_interact::is_text_input_focused() || live_modal_blocking()) return false;
    if (GetTickCount64() < nav_suppress_until_ms.load(std::memory_order_acquire)) return true;
    if (input_state.has_nav()) return true;
    const native_keymap::logic::Bindings b = native_keymap::read_live();
    const uint8_t cur_mods = live_current_mods();
    auto pair_down = [cur_mods](const native_keymap::logic::KeySpec (&pair)[2]) {
        for (int i = 0; i < 2; ++i) {
            const bool down = pair[i].vk && (GetAsyncKeyState(int(pair[i].vk)) & 0x8000) != 0;
            if (safety::key_spec_blocks_movement(pair[i], cur_mods, down)) return true;
        }
        return false;
    };
    return pair_down(b.dialog_up) || pair_down(b.dialog_down);
}

bool movers_open_unfocused();
bool in_ui_rect(double ux, double uy, const Rect& r);
Ptr find_visible_plugin_dialog(const char* wanted);

bool physical_lmb_down() {
    const int vk = GetSystemMetrics(SM_SWAPBUTTON) ? VK_RBUTTON : VK_LBUTTON;
    return (GetAsyncKeyState(vk) & 0x8000) != 0;
}

uint16_t snapshot_movement_mask() {
    const bool swapped = GetSystemMetrics(SM_SWAPBUTTON) != 0;
    auto down = [](int vk) { return (GetAsyncKeyState(vk) & 0x8000) != 0; };
    uint16_t m = 0;
    if (down('W')) m |= safety::MOV_W;
    if (down('A')) m |= safety::MOV_A;
    if (down('S')) m |= safety::MOV_S;
    if (down('D')) m |= safety::MOV_D;
    if (down('Q')) m |= safety::MOV_Q;
    if (down('E')) m |= safety::MOV_E;
    if (down(VK_UP)) m |= safety::MOV_UP;
    if (down(VK_DOWN)) m |= safety::MOV_DOWN;
    if (down(VK_LEFT)) m |= safety::MOV_LEFT;
    if (down(VK_RIGHT)) m |= safety::MOV_RIGHT;
    if (down(VK_SPACE)) m |= safety::MOV_SPACE;
    if (down(VK_PRIOR)) m |= safety::MOV_PGUP;
    if (down(VK_NEXT)) m |= safety::MOV_PGDN;
    if (down(swapped ? VK_RBUTTON : VK_LBUTTON)) m |= safety::MOV_LMB;
    if (down(swapped ? VK_LBUTTON : VK_RBUTTON)) m |= safety::MOV_RMB;
    return m;
}

bool client_point_to_ui(HWND hwnd, POINT pt, double& out_ux, double& out_uy) {
    RECT client{};
    if (!hwnd || !GetClientRect(hwnd, &client) || client.right <= 0 || client.bottom <= 0) return false;
    const double sw = global<double>(UI_WIDTH), sh = global<double>(UI_HEIGHT);
    if (sw <= 0.0 || sh <= 0.0) return false;
    out_ux = pt.x * sw / client.right;
    out_uy = pt.y * sh / client.bottom;
    return true;
}

void hit_test_talk_ui(HWND hwnd, POINT client_pt, bool& out_dlg_open, bool& out_over_dlg, bool& out_over_interact) {
    out_over_dlg = false;
    out_over_interact = false;
    Ptr dlg = dialog(DIALOG_ID);
    out_dlg_open = safe_effectively_shown(dlg);
    Ptr interact_dlg = find_visible_plugin_dialog("AFHInteract");
    if (!out_dlg_open && !interact_dlg) return;
    double ux = 0.0, uy = 0.0;
    if (!client_point_to_ui(hwnd, client_pt, ux, uy)) return;
    if (out_dlg_open && in_ui_rect(ux, uy, screen_rect(dlg))) out_over_dlg = true;
    if (interact_dlg && in_ui_rect(ux, uy, screen_rect(interact_dlg))) out_over_interact = true;
}

bool cursor_over_talk_ui(bool& out_dlg_open, bool& out_over_dlg, bool& out_over_interact) {
    out_dlg_open = false;
    out_over_dlg = false;
    out_over_interact = false;
    if (!attached_hwnd) return false;
    POINT pt{};
    if (!GetCursorPos(&pt) || !ScreenToClient(attached_hwnd, &pt)) return false;
    hit_test_talk_ui(attached_hwnd, pt, out_dlg_open, out_over_dlg, out_over_interact);
    return out_over_dlg || out_over_interact;
}

int mouse_forward_poll_hook(uint32_t key) {
    if (!physical_lmb_down()) {
        lmb_started_on_ui.store(false, std::memory_order_release);
    }
    if (image) {
        int raw_vk = int(key & 0xfffu);
        if (GetSystemMetrics(SM_SWAPBUTTON)) {
            if (raw_vk == 1) raw_vk = 2;
            else if (raw_vk == 2) raw_vk = 1;
        }
        const bool key_down = raw_vk > 0 && (GetAsyncKeyState(raw_vk) & 0x8000) != 0;
        if (!key_down) return 0;
        const bool in_game = live_in_game();
        const bool fg = in_game && action_interact::game_foreground();
        const bool tf = fg && action_interact::is_text_input_focused();
        const bool mb = fg && !tf && live_modal_blocking();
        const ULONGLONG now = GetTickCount64();
        const ULONGLONG last_f = action_interact::last_talk_f_ms.load(std::memory_order_acquire);
        const bool latched = lmb_started_on_ui.load(std::memory_order_acquire);
        bool dlg_open = false, over_dlg = false, over_interact = false;
        if (fg && !tf && !mb && !latched && !safety::within_interact_move_grace(now, last_f)) {
            cursor_over_talk_ui(dlg_open, over_dlg, over_interact);
        }
        if (safety::should_suppress_mouse_forward(in_game, fg, tf, mb, now, last_f,
                                                    dlg_open, over_dlg, over_interact, latched)) {
            return 0;
        }
    }
    return native<int(*)(uint32_t)>(MOUSE_FORWARD_TARGET)(key);
}

bool install_mouse_forward_hook() {
    auto* g = game();
    if (!g) return false;
    auto* site = g + MOUSE_FORWARD_POLL_SITE;
    static const unsigned char p_mouse_fwd[] = {0x48, 0x83, 0xec, 0x28, 0x48, 0x89, 0x5c, 0x24, 0x40, 0x8b};
    if (!camera_turn_fix::check_call(site, MOUSE_FORWARD_POLL_SITE, MOUSE_FORWARD_TARGET)
        || !action_interact::check_bytes(MOUSE_FORWARD_TARGET, p_mouse_fwd, sizeof p_mouse_fwd)) {
        return false;
    }
    unsigned char* slot = camera_turn_fix::alloc_near();
    if (!slot) return false;
    camera_turn_fix::emit_relay(slot, reinterpret_cast<const void*>(&mouse_forward_poll_hook));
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
    mouse_forward_hook_installed = true;
    return true;
}

void poll_movement_hook() {
    const ULONGLONG last_f = action_interact::last_talk_f_ms.load(std::memory_order_acquire);
    if (last_f && image
        && safety::within_interact_move_grace(GetTickCount64(), last_f)
        && live_in_game() && !action_interact::is_text_input_focused() && !live_modal_blocking()) {
        return;
    }
    if (dialog_nav_blocks_movement()) return;
    if (image && live_in_game() && movers_open_unfocused()
        && (((GetAsyncKeyState(VK_LEFT) | GetAsyncKeyState(VK_RIGHT)
              | GetAsyncKeyState(VK_UP) | GetAsyncKeyState(VK_DOWN)) & 0x8000) != 0)) {
        return;
    }
    native<void(*)()>(POLL_MOVEMENT_TARGET)();
}

bool install_movement_hook() {
    auto* g = game();
    if (!g) return false;
    auto* site = g + POLL_MOVEMENT_SITE;
    if (!camera_turn_fix::check_call(site, POLL_MOVEMENT_SITE, POLL_MOVEMENT_TARGET)) return false;
    unsigned char* slot = camera_turn_fix::alloc_near();
    if (!slot) return false;
    camera_turn_fix::emit_relay(slot, reinterpret_cast<const void*>(&poll_movement_hook));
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
    movement_hook_installed = true;
    return true;
}

void sm_dialog_enter_talk_hook(Ptr player_char, int state, int a3, int a4, int a5) {
    native<void(*)(Ptr, int, int, int, int)>(CHANGE_STATE_TARGET)(player_char, state, a3, a4, a5);
    if (player_char && readable(player_char, 0x17f0)) {
        const int cur_state = field<int>(player_char, 0x17e8);
        safety::promote_server_talk_substate(cur_state, field<int>(player_char, 0x17ec));
        if (cur_state == 3) {
            action_interact::refresh_talk_grace_on_open(GetTickCount64());
        }
    }
}

bool install_talk_state_hook() {
    auto* g = game();
    if (!g) return false;
    auto* site = g + SM_DIALOG_ENTER_TALK_SITE;
    static const unsigned char p_change_state[] = {0x66, 0x44, 0x89, 0x4c, 0x24, 0x20, 0x44, 0x89, 0x44, 0x24};
    if (!camera_turn_fix::check_call(site, SM_DIALOG_ENTER_TALK_SITE, CHANGE_STATE_TARGET)
        || !action_interact::check_bytes(CHANGE_STATE_TARGET, p_change_state, sizeof p_change_state)) {
        return false;
    }
    unsigned char* slot = camera_turn_fix::alloc_near();
    if (!slot) return false;
    camera_turn_fix::emit_relay(slot, reinterpret_cast<const void*>(&sm_dialog_enter_talk_hook));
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
    talk_state_hook_installed = true;
    return true;
}

bool selected_matches_object_id(int obj_id) {
    if (obj_id <= 0 || !game() || !readable(game() + target_portrait::SELECTED, sizeof(uint16_t))) return false;
    const uint16_t sel = global<uint16_t>(target_portrait::SELECTED);
    if (!sel) return false;
    Ptr ent = action_interact::resolve_entity_by_handle(sel);
    if (!ent) return false;
    Ptr base_obj = action_interact::entity_component(ent, 0);
    return readable(base_obj, 0x34) && field<int>(base_obj, 0x30) == obj_id;
}

int update_state_talk_target_hook(Ptr player_char) {
    if (player_char && readable(player_char, 0x17f0)
        && game() && readable(game() + CGAME_DIALOG_NPC_RVA, sizeof(int))) {
        const int dialog_npc_id = global<int>(CGAME_DIALOG_NPC_RVA);
        const int state = field<int>(player_char, 0x17e8);
        int& substate = field<int>(player_char, 0x17ec);
        if (safety::keep_server_talk_alive(state, substate, dialog_npc_id,
                                           selected_matches_object_id(dialog_npc_id))) {
            return 1;
        }
    }
    return native<int(*)(Ptr)>(HAS_VALID_TARGET_TARGET)(player_char);
}

bool install_talk_keepalive_hook() {
    auto* g = game();
    if (!g) return false;
    auto* site = g + UPDATE_TALK_CHECK_SITE;
    static const unsigned char p_has_valid_target[] = {0x48, 0x83, 0xec, 0x28, 0x8b, 0x81, 0xe8, 0x17, 0x00, 0x00};
    if (!camera_turn_fix::check_call(site, UPDATE_TALK_CHECK_SITE, HAS_VALID_TARGET_TARGET)
        || !action_interact::check_bytes(HAS_VALID_TARGET_TARGET, p_has_valid_target, sizeof p_has_valid_target)) {
        return false;
    }
    unsigned char* slot = camera_turn_fix::alloc_near();
    if (!slot) return false;
    camera_turn_fix::emit_relay(slot, reinterpret_cast<const void*>(&update_state_talk_target_hook));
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
    talk_keepalive_hook_installed = true;
    return true;
}

void close_all_dialogs_trace_hook(Ptr cgame, int flag) {
    if (game() && readable(game() + CGAME_DIALOG_NPC_RVA, sizeof(int))) {
        const int dialog_npc = global<int>(CGAME_DIALOG_NPC_RVA);
        if (dialog_npc != 0 || live_dialog_open()) {
            safety::CloseRecord rec{};
            rec.dialog_npc = dialog_npc;
            if (readable(game() + target_portrait::SELECTED, sizeof(uint16_t))) {
                rec.selected = global<uint16_t>(target_portrait::SELECTED);
            }
            const ULONGLONG now = GetTickCount64();
            const ULONGLONG last_f = action_interact::last_talk_f_ms.load(std::memory_order_acquire);
            rec.dt_ms = (last_f && now >= last_f) ? uint32_t(std::min<ULONGLONG>(now - last_f, 999999ull)) : 999999u;
            Ptr p_ent = nullptr, p_char = nullptr;
            if (action_interact::resolve_player(p_ent, p_char) && readable(p_char, 0x17f0)) {
                rec.flags = field<uint32_t>(p_char, 0xb50);
                rec.state = field<int>(p_char, 0x17e8);
                rec.substate = field<int>(p_char, 0x17ec);
                rec.posture = field<int>(p_char, 0x2d8);
            }
            const auto ret_slot = reinterpret_cast<uintptr_t>(_AddressOfReturnAddress());
            const auto gbase = reinterpret_cast<uintptr_t>(game());
            const auto read_rva = [&](uintptr_t slot, uint32_t& out_rva) -> bool {
                if (!readable(reinterpret_cast<const void*>(slot), sizeof(uintptr_t))) return false;
                const uintptr_t addr = *reinterpret_cast<const uintptr_t*>(slot);
                if (!in_game_image(addr, 1)) return false;
                out_rva = uint32_t(addr - gbase);
                return true;
            };
            uint32_t cur_rva = 0;
            if (read_rva(ret_slot, cur_rva) && cur_rva == CLOSE_ALL_DIALOGS_RET_RVA) {
                const uintptr_t s1 = ret_slot + CLOSE_ALL_FRAME_STRIDE;
                if (read_rva(s1, rec.caller_rva) && rec.caller_rva == ON_EXIT_STATE_RET_RVA) {
                    const uintptr_t s2 = s1 + ON_EXIT_STATE_FRAME_STRIDE;
                    uint32_t exit_fn_ret = 0;
                    if (read_rva(s2, exit_fn_ret) && exit_fn_ret == EXIT_STATE_RET_RVA) {
                        const uintptr_t s3 = s2 + EXIT_STATE_FRAME_STRIDE;
                        if (read_rva(s3, rec.exit_rva) && rec.exit_rva == CHANGE_STATE_EXIT_RET_RVA) {
                            const uintptr_t s4 = s3 + CHANGE_STATE_FRAME_STRIDE;
                            read_rva(s4, rec.chg_rva);
                            if (rec.chg_rva == 0x84b8u) {
                                rec.mov_mask = snapshot_movement_mask();
                            }
                        }
                    }
                }
            }
            close_trace.push(rec);
        }
    }
    native<void(*)(Ptr, int)>(CLOSE_NPC_DIALOG_TARGET)(cgame, flag);
}

bool install_close_trace_hook() {
    auto* g = game();
    if (!g) return false;
    auto* site = g + CLOSE_ALL_DIALOGS_CALL_SITE;
    static const unsigned char p_close_npc[] = {0x48, 0x83, 0xec, 0x48, 0x83, 0xb9, 0xa8, 0x14, 0x00, 0x00, 0x00, 0x48};
    static const unsigned char p_close_all[] = {0x48, 0x83, 0xec, 0x48};
    static const unsigned char p_on_exit[]   = {0x4c, 0x8b, 0xdc, 0x48, 0x81, 0xec, 0x78, 0x04, 0x00, 0x00};
    static const unsigned char p_exit[]      = {0x48, 0x8b, 0xc4, 0x48, 0x83, 0xec, 0x68};
    static const unsigned char p_chg[]       = {
        0x66, 0x44, 0x89, 0x4c, 0x24, 0x20, 0x44, 0x89, 0x44, 0x24, 0x18,
        0x48, 0x8b, 0xc4, 0x48, 0x81, 0xec, 0xf8, 0x04, 0x00, 0x00
    };
    if (!camera_turn_fix::check_call(site, CLOSE_ALL_DIALOGS_CALL_SITE, CLOSE_NPC_DIALOG_TARGET)
        || !action_interact::check_bytes(CLOSE_NPC_DIALOG_TARGET, p_close_npc, sizeof p_close_npc)
        || !action_interact::check_bytes(CLOSE_ALL_DIALOGS_ENTRY_RVA, p_close_all, sizeof p_close_all)
        || !action_interact::check_bytes(ON_EXIT_STATE_ENTRY_RVA, p_on_exit, sizeof p_on_exit)
        || !action_interact::check_bytes(EXIT_STATE_ENTRY_RVA, p_exit, sizeof p_exit)
        || !action_interact::check_bytes(CHANGE_STATE_TARGET, p_chg, sizeof p_chg)) {
        return false;
    }
    unsigned char* slot = camera_turn_fix::alloc_near();
    if (!slot) return false;
    camera_turn_fix::emit_relay(slot, reinterpret_cast<const void*>(&close_all_dialogs_trace_hook));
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
    close_trace_hook_installed = true;
    return true;
}

ULONGLONG last_bot_cmd_ms = 0;

bool live_on_bot_cmd(int idx) {
    if (idx < 0 || idx >= native_keymap::logic::BOT_CMD_COUNT) return false;
    auto* g = game();
    if (!g) return false;
    const auto& def = native_keymap::logic::BOT_COMMANDS[idx];
    if (def.slash_cmd) {
        native<int(*)(const char*)>(CHAT_COMMAND)(def.slash_cmd);
        ++native_keymap::AetherfallKeymapDiagnostics[2];
        return true;
    }
    const bool connected = *reinterpret_cast<Ptr*>(g + 0x133bb30)
        && *reinterpret_cast<unsigned char*>(g + 0x133bb38) != 0;
    if (!connected || !def.chat_cmd) return false;
    const ULONGLONG now = GetTickCount64();
    if (now - last_bot_cmd_ms < 250) return true;
    last_bot_cmd_ms = now;
    native<void(*)(Ptr, int, const wchar_t*)>(0x33d790)(nullptr, 0, def.chat_cmd);
    ++native_keymap::AetherfallKeymapDiagnostics[2];
    return true;
}

const input::Hooks LIVE_HOOKS = {
    &live_in_game,
    &action_interact::game_foreground,
    &live_dialog_open,
    &action_interact::dialog_keys_enabled,
    &action_interact::is_text_input_focused,
    &live_modal_blocking,
    &live_current_mods,
    &native_keymap::read_live,
    &action_interact::note_manual_input,
    &activate_dialog,
    &action_interact::try_interact_key,
    &live_on_consumed,
    &live_on_passthrough,
    &live_on_key_up,
    &live_on_bot_cmd,
};

// Addon UI mouse wheel + EditBox Enter / MoveUI arrow key latchers (low-frequency discrete events only;
// zero work on WM_MOUSEMOVE/WM_INPUT/WM_SETCURSOR/WM_NCHITTEST).
enum UiWheelOwner { WHEEL_AFUI_OPTIONS = 0, WHEEL_SEASON_PASS = 1, WHEEL_WARDROBE = 2, WHEEL_CODEX = 3, WHEEL_OWNER_COUNT = 4 };
enum UiKeyOwner { KEY_AFUI = 0, KEY_WARDROBE = 1, KEY_CODEX = 2, KEY_OWNER_COUNT = 3 };
std::atomic<int> ui_wheel_raw[WHEEL_OWNER_COUNT]{};
std::atomic<uint32_t> ui_key_mask[KEY_OWNER_COUNT]{};
bool swallow_return_char = false;

int parse_wheel_owner(const char* name) {
    if (!name || !*name || !std::strcmp(name, "AFUIOptions")) return WHEEL_AFUI_OPTIONS;
    if (!std::strcmp(name, "PrivateSeasonPass")) return WHEEL_SEASON_PASS;
    if (!std::strcmp(name, "PrivateWardrobe")) return WHEEL_WARDROBE;
    if (!std::strcmp(name, "DlgNewMap")) return WHEEL_CODEX;
    return -1;
}

int parse_key_owner(const char* name) {
    if (!name || !*name || !std::strcmp(name, "AFUIOptions") || !std::strcmp(name, "AFUIMovers")) return KEY_AFUI;
    if (!std::strcmp(name, "PrivateWardrobe")) return KEY_WARDROBE;
    if (!std::strcmp(name, "DlgNewMap")) return KEY_CODEX;
    return -1;
}

void clear_ui_latches() {
    for (int i = 0; i < WHEEL_OWNER_COUNT; ++i) ui_wheel_raw[i].store(0, std::memory_order_release);
    for (int i = 0; i < KEY_OWNER_COUNT; ++i) ui_key_mask[i].store(0, std::memory_order_release);
    swallow_return_char = false;
}

void clear_wheel_slot(int owner) {
    if (ui_wheel_raw[owner].load(std::memory_order_relaxed) != 0) {
        ui_wheel_raw[owner].store(0, std::memory_order_release);
    }
}

int take_ui_wheel(int owner = WHEEL_AFUI_OPTIONS) {
    if (owner < 0 || owner >= WHEEL_OWNER_COUNT) return 0;
    auto& slot = ui_wheel_raw[owner];
    int cur = slot.load(std::memory_order_acquire);
    for (;;) {
        const int notches = cur / WHEEL_DELTA;
        if (notches == 0) return 0;
        const int rem = cur - notches * WHEEL_DELTA;
        if (slot.compare_exchange_weak(cur, rem, std::memory_order_acq_rel)) {
            return notches;
        }
    }
}

uint32_t take_ui_key_poll(int owner = KEY_AFUI) {
    if (owner < 0 || owner >= KEY_OWNER_COUNT) return 0;
    return ui_key_mask[owner].exchange(0, std::memory_order_acq_rel);
}

bool in_ui_rect(double ux, double uy, const Rect& r) {
    return r.w > 0 && r.h > 0 && ux >= r.x && ux < r.x + r.w && uy >= r.y && uy < r.y + r.h;
}

Ptr find_visible_plugin_dialog(const char* wanted) {
    if (!image || !wanted) return nullptr;
    for (int id = 0x20e; id <= int(PLUGIN_LAST); ++id) {
        if (!is_plugin_dialog_slot(id)) continue;
        Ptr d = dialog(id);
        if (!d || !readable(d, 0x298) || !safe_effectively_shown(d)) continue;
        const char* name = method<const char*(*)(Ptr)>(d, 0xa8)(d);
        if (name && readable(name, 1) && !std::strcmp(name, wanted)) return d;
    }
    return nullptr;
}

Ptr find_visible_codex_panel() {
    Ptr map = dialog(0xe5);
    if (!map || !readable(map, 0x298) || !safe_effectively_shown(map)) return nullptr;
    const char* name = method<const char*(*)(Ptr)>(map, 0xa8)(map);
    if (!name || !readable(name, 1) || std::strcmp(name, "new_map_dialog")) return nullptr;
    Ptr panel = resolve_widget(map, "af_codex_panel", 0);
    return (panel && safe_effectively_shown(panel)) ? panel : nullptr;
}

int focused_editbox_owner() {
    auto* g = game();
    if (!g || !readable(g + action_interact::UI_ROOT, sizeof(Ptr))) return -1;
    Ptr root = global<Ptr>(action_interact::UI_ROOT);
    if (!readable(root, 0x100) || field<Ptr>(root, 0xf0) != nullptr) return -1;
    Ptr focused = field<Ptr>(root, 0x38);
    if (!readable(focused, 0x298) || !safe_effectively_shown(focused)) return -1;
    if (method<int(*)(Ptr)>(focused, 0x10)(focused) != action_interact::EDITBOX_TYPE) return -1;
    Ptr cur = focused;
    for (int depth = 0; cur && depth < 32 && readable(cur, 0x298); ++depth) {
        const char* name = method<const char*(*)(Ptr)>(cur, 0xa8)(cur);
        if (name && readable(name, 1)) {
            if (!std::strcmp(name, "AFUIOptions") || !std::strcmp(name, "AFUIMovers")) {
                return safe_effectively_shown(cur) ? KEY_AFUI : -1;
            }
            if (!std::strcmp(name, "PrivateWardrobe") || !std::strcmp(name, "WardrobeConfirm")) {
                return safe_effectively_shown(cur) ? KEY_WARDROBE : -1;
            }
            if (!std::strcmp(name, "af_codex_panel")) {
                return safe_effectively_shown(cur) ? KEY_CODEX : -1;
            }
        }
        cur = field<Ptr>(cur, 0x290);
    }
    return -1;
}

bool movers_open_unfocused() {
    return find_visible_plugin_dialog("AFUIMovers") != nullptr && !action_interact::is_text_input_focused();
}

bool handle_ui_wheel(HWND hwnd, WPARAM key, LPARAM flags) {
    if (!image || !live_in_game() || !action_interact::game_foreground()) return false;
    Ptr opt = find_visible_plugin_dialog("AFUIOptions");
    Ptr sp = find_visible_plugin_dialog("PrivateSeasonPass");
    Ptr wr = find_visible_plugin_dialog("PrivateWardrobe");
    Ptr codex_panel = find_visible_codex_panel();
    if (!opt) clear_wheel_slot(WHEEL_AFUI_OPTIONS);
    if (!sp) clear_wheel_slot(WHEEL_SEASON_PASS);
    if (!wr) clear_wheel_slot(WHEEL_WARDROBE);
    if (!codex_panel) clear_wheel_slot(WHEEL_CODEX);
    if (!opt && !sp && !wr && !codex_panel) return false;
    POINT pt{static_cast<short>(LOWORD(flags)), static_cast<short>(HIWORD(flags))};
    RECT client{};
    if (!ScreenToClient(hwnd, &pt) || !GetClientRect(hwnd, &client)
        || client.right <= 0 || client.bottom <= 0) {
        return false;
    }
    const double sw = global<double>(UI_WIDTH), sh = global<double>(UI_HEIGHT);
    if (sw <= 0 || sh <= 0) return false;
    const double ux = pt.x * sw / client.right;
    const double uy = pt.y * sh / client.bottom;
    int owner = -1;
    if (opt && in_ui_rect(ux, uy, screen_rect(opt))) {
        owner = WHEEL_AFUI_OPTIONS;
    } else if (sp && in_ui_rect(ux, uy, screen_rect(sp))) {
        owner = WHEEL_SEASON_PASS;
    } else if (wr) {
        // Do not latch wheel while the confirmation modal is visible, and preserve
        // 3D preview zoom owned by wardrobe_mouse.h.
        Ptr confirm = resolve_widget(wr, "WardrobeConfirm", 0);
        if (!confirm) confirm = find_visible_plugin_dialog("WardrobeConfirm");
        if (confirm && safe_effectively_shown(confirm)) {
            clear_wheel_slot(WHEEL_WARDROBE);
        } else {
            Ptr preview = resolve_widget(wr, "WardrobePreviewFrame", 0);
            if (preview && in_ui_rect(ux, uy, screen_rect(preview))) return false;
            Ptr scroll = resolve_widget(wr, "WardrobeScroll", 0);
            if (scroll && in_ui_rect(ux, uy, screen_rect(scroll))) {
                owner = WHEEL_WARDROBE;
            }
        }
    }
    if (owner < 0 && codex_panel && in_ui_rect(ux, uy, screen_rect(codex_panel))) {
        owner = WHEEL_CODEX;
    }
    if (owner < 0) return false;
    const int delta = int(static_cast<short>(HIWORD(key)));
    if (delta != 0) ui_wheel_raw[owner].fetch_add(delta, std::memory_order_acq_rel);
    return true;
}

bool handle_ui_keys(UINT event, WPARAM key) {
    if (event == WM_KILLFOCUS || event == WM_CANCELMODE || (event == WM_ACTIVATEAPP && !key)) {
        clear_ui_latches();
        return false;
    }
    if (event == WM_CHAR) {
        if (swallow_return_char && key == VK_RETURN) {
            swallow_return_char = false;
            return true;
        }
        return false;
    }
    if (event != WM_KEYDOWN || !image || !live_in_game() || !action_interact::game_foreground()) return false;
    if (key == VK_RETURN) {
        const int owner = focused_editbox_owner();
        if (owner >= 0) {
            const uint32_t bit = 1u | (((GetKeyState(VK_SHIFT) & 0x8000) != 0) ? 32u : 0u);
            ui_key_mask[owner].fetch_or(bit, std::memory_order_acq_rel);
            swallow_return_char = true;
            return true;
        }
        return false;
    }
    if (key == VK_LEFT || key == VK_RIGHT || key == VK_UP || key == VK_DOWN) {
        if (movers_open_unfocused()) {
            uint32_t bit = (key == VK_LEFT) ? 2u : (key == VK_RIGHT) ? 4u : (key == VK_UP) ? 8u : 16u;
            if ((GetKeyState(VK_SHIFT) & 0x8000) != 0) bit |= 32u;
            ui_key_mask[KEY_AFUI].fetch_or(bit, std::memory_order_acq_rel);
            return true;
        }
    }
    return false;
}

LRESULT CALLBACK subclass_proc(HWND hwnd, UINT event, WPARAM key, LPARAM flags, UINT_PTR id, DWORD_PTR) {
    if (event == WM_NCDESTROY) {
        RemoveWindowSubclass(hwnd, &subclass_proc, id);
        if (attached_hwnd == hwnd) attached_hwnd = nullptr;
        input_state.clear();
        clear_ui_latches();
        lmb_started_on_ui.store(false, std::memory_order_release);
        nav_hold_key = 0;
        nav_hold_act = input::ACT_NONE;
        return DefSubclassProc(hwnd, event, key, flags);
    }
    if (event == WM_LBUTTONUP || event == WM_KILLFOCUS || event == WM_CANCELMODE
        || (event == WM_ACTIVATEAPP && !key)) {
        lmb_started_on_ui.store(false, std::memory_order_release);
    } else if (image && event == WM_LBUTTONDOWN && live_in_game() && action_interact::game_foreground()) {
        POINT pt{static_cast<short>(LOWORD(flags)), static_cast<short>(HIWORD(flags))};
        bool dlg_open = false, over_dlg = false, over_interact = false;
        hit_test_talk_ui(hwnd, pt, dlg_open, over_dlg, over_interact);
        lmb_started_on_ui.store(over_dlg || over_interact, std::memory_order_release);
    }
    if (image && event == WM_MOUSEWHEEL && handle_ui_wheel(hwnd, key, flags)) {
        return 0;
    }
    if (image
        && (event == WM_KEYDOWN || event == WM_CHAR || event == WM_KILLFOCUS
            || event == WM_CANCELMODE || event == WM_ACTIVATEAPP)
        && handle_ui_keys(event, key)) {
        return 0;
    }
    if (image && input::is_relevant_message(event)
        && input::filter_message(input_state, LIVE_HOOKS, event, key, flags)) {
        return (event == WM_XBUTTONDOWN || event == WM_XBUTTONUP) ? TRUE : 0;
    }
    return DefSubclassProc(hwnd, event, key, flags);
}

BOOL CALLBACK enum_thread_game_hwnd(HWND candidate, LPARAM out_ptr) {
    RECT r{};
    if (IsWindowVisible(candidate) && GetClientRect(candidate, &r) && r.right >= 640 && r.bottom >= 480) {
        *reinterpret_cast<HWND*>(out_ptr) = candidate;
        return FALSE;
    }
    return TRUE;
}

HWND find_game_hwnd() {
    if (HWND hwnd = camera_turn_fix::find_game_hwnd()) return hwnd;
    HWND found = nullptr;
    EnumThreadWindows(GetCurrentThreadId(), &enum_thread_game_hwnd, reinterpret_cast<LPARAM>(&found));
    return camera_turn_fix::owns_current_thread(found) ? found : nullptr;
}

void ensure_attached() {
    HWND hwnd = find_game_hwnd();
    if (!hwnd) return;
    if (attached_hwnd == hwnd) return;
    if (attached_hwnd && camera_turn_fix::owns_current_thread(attached_hwnd)) {
        RemoveWindowSubclass(attached_hwnd, &subclass_proc, SUBCLASS_ID);
    }
    attached_hwnd = nullptr;
    input_state.clear();
    nav_hold_key = 0;
    nav_hold_act = input::ACT_NONE;
    if (SetWindowSubclass(hwnd, &subclass_proc, SUBCLASS_ID, 0)) {
        attached_hwnd = hwnd;
        installed = true;
        AetherfallDialogDiagnostics[0] = 1;
        write_diag("attached", 0, live_dialog_open(), false, "subclass_ok", true);
    } else {
        AetherfallDialogDiagnostics[0] = 3;
        write_diag("attach_fail", 0, false, false, "SetWindowSubclass_failed", true);
    }
}

// Decorate or restore BDO keybind badges on dlg_dialog's option and confirm buttons.
// Change-driven: only writes SetText / SetRect when a button's label does not yet match.
struct ConfirmOrig {
    uintptr_t addr = 0; // Opaque identity only; never dereferenced.
    Rect rect{};
    bool widened = false;
};
ConfirmOrig confirm_orig[3]{};

void tick() {
    ensure_attached();
    if (ui_wheel_raw[WHEEL_AFUI_OPTIONS].load(std::memory_order_relaxed) != 0 && !find_visible_plugin_dialog("AFUIOptions")) {
        clear_wheel_slot(WHEEL_AFUI_OPTIONS);
    }
    if (ui_wheel_raw[WHEEL_SEASON_PASS].load(std::memory_order_relaxed) != 0 && !find_visible_plugin_dialog("PrivateSeasonPass")) {
        clear_wheel_slot(WHEEL_SEASON_PASS);
    }
    if (ui_wheel_raw[WHEEL_WARDROBE].load(std::memory_order_relaxed) != 0 && !find_visible_plugin_dialog("PrivateWardrobe")) {
        clear_wheel_slot(WHEEL_WARDROBE);
    }
    if (ui_wheel_raw[WHEEL_CODEX].load(std::memory_order_relaxed) != 0 && !find_visible_codex_panel()) {
        clear_wheel_slot(WHEEL_CODEX);
    }
    native_keymap::sync_and_seed(live_in_game(), action_interact::keymap_cleared_ref(), &action_interact::save_preference);
    Ptr self = dialog(DIALOG_ID);
    const bool dlg_open = safe_effectively_shown(self);
    if (dlg_open != last_dlg_open) {
        last_dlg_open = dlg_open;
        if (dlg_open) {
            action_interact::refresh_talk_grace_on_open(GetTickCount64());
            last_page_sig = 0;
            last_highlighted_addr = 0;
            selected_idx = -1;
            user_navigated = false;
            nav_hold_key = 0;
            nav_hold_act = input::ACT_NONE;
            write_diag("dlg_open", 0, true, false, "shown", true);
        } else {
            action_interact::clear_talk_grace_pending();
            last_highlighted_addr = 0;
            last_page_sig = 0;
            selected_idx = -1;
            user_navigated = false;
            nav_hold_key = 0;
            nav_hold_act = input::ACT_NONE;
            if (close_trace.seq != last_logged_close_seq) {
                last_logged_close_seq = close_trace.seq;
                write_diag("dlg_close", 0, false, false, "closed", true);
            }
        }
    }
    if (!dlg_open) {
        if (close_trace.seq != last_logged_close_seq) {
            last_logged_close_seq = close_trace.seq;
            write_diag("dlg_close", 0, false, false, "closed", true);
        }
        return;
    }

    // Unified hold-repeat for bound Dialogue Option Up/Down keys (keyboard + controller SendInput sticks).
    if (nav_hold_key && input::is_nav_action(nav_hold_act)) {
        const uint16_t hvk = uint16_t(nav_hold_key & 0xFFFFu);
        const bool still_down = input_state.has_vk(hvk) && ((GetKeyState(int(hvk)) & 0x8000) != 0);
        if (!still_down || !action_interact::game_foreground() || !action_interact::dialog_keys_enabled()) {
            nav_hold_key = 0;
            nav_hold_act = input::ACT_NONE;
            nav_hold_next_ms = 0;
        } else {
            const ULONGLONG now = GetTickCount64();
            if (now >= nav_hold_next_ms) {
                step_dialog_nav(input::nav_delta_action(nav_hold_act));
                nav_hold_next_ms = now + 145;
            }
        }
    }

    const bool on = action_interact::dialog_keys_enabled();
    Ptr html = dialog_html_view(self);

    // 1. Sync page selection, apply native hover highlight, and decorate option buttons [1]..[9] / >.
    Choice choices[MAX_CHOICES]{};
    const size_t count = collect_choices(self, html, choices);
    Ptr confirm = ready_confirm_button();
    sync_page_selection(choices, count, confirm);
    apply_visual_highlight(html, choices, count, on);
    bool any_changed = decorate_choices(html, choices, count, on);

    // 2. Decorate / restore bottom primary confirm buttons ("accept", "accept_simple", "ok") with bound Interact key.
    wchar_t confirm_badge[16]{};
    const native_keymap::logic::Bindings live_binds = native_keymap::read_live();
    const bool has_confirm_key = native_keymap::logic::format_short_wide(
        native_keymap::logic::primary(live_binds.interact), confirm_badge);
    static constexpr const char* CONFIRM_NAMES[3] = {"accept", "accept_simple", "ok"};
    for (int i = 0; i < 3; ++i) {
        Ptr btn = widget(DIALOG_ID, CONFIRM_NAMES[i], 0x2001);
        if (!readable(btn, 0x3a8) || !vtable_slot_ok(btn, 0x290) || !vtable_slot_ok(btn, 0x1a8)) continue;
        const wchar_t* cur = read_button_text(btn);
        if (!cur || !*cur) continue;
        const uintptr_t btn_addr = reinterpret_cast<uintptr_t>(btn);
        if (confirm_orig[i].addr != btn_addr) {
            confirm_orig[i] = ConfirmOrig{btn_addr, field<Rect>(btn, 0x50), false};
        }
        const bool ready = button_ready(btn);
        if (on && ready && has_confirm_key) {
            std::wstring want = action_interact::logic::apply_dialog_badge_str(cur, confirm_badge, false);
            if (!want.empty() && std::wcscmp(cur, want.c_str()) != 0) {
                if (!confirm_orig[i].widened) {
                    Rect local = confirm_orig[i].rect;
                    const double want_extra = 22.0 + double(std::wcslen(confirm_badge)) * 5.0;
                    const double extra = std::min(want_extra, std::max(0.0, local.x - 10.0));
                    if (extra > 0.5 && local.w < 110.0) {
                        local.x -= extra;
                        local.w += extra;
                        method<void(*)(Ptr, const Rect*)>(btn, 0x1a8)(btn, &local);
                        confirm_orig[i].widened = true;
                    }
                }
                method<void(*)(Ptr, const wchar_t*)>(btn, 0x290)(btn, want.c_str());
                any_changed = true;
            }
        } else if (std::wstring restored; safety::stripped_badge_copy(cur, restored)) {
            method<void(*)(Ptr, const wchar_t*)>(btn, 0x290)(btn, restored.c_str());
            if (confirm_orig[i].widened) {
                method<void(*)(Ptr, const Rect*)>(btn, 0x1a8)(btn, &confirm_orig[i].rect);
                confirm_orig[i].widened = false;
            }
            any_changed = true;
        }
    }
    if (any_changed) ++AetherfallDialogDiagnostics[5];
}

bool install() {
    // Subclass attaches on the live UI thread inside tick() once the game HWND exists;
    // movement-poll hook (0x625d5 -> 0x171ee0) keeps W/S/Up/Down from walking during dialogue,
    // mouse-forward hook (0x172009 -> 0x171dd0) blocks LMB+RMB cancel when clicking UI while panning,
    // talk-state hook (0x5d2ee -> 0xb000) promotes substate 1->2 on SM_DIALOG_WINDOW entry, and
    // talk-keepalive hook (0x546db -> 0x43b60) keeps UpdateStateTalk (0x54690) open without targeting.
    install_movement_hook();
    install_mouse_forward_hook();
    install_talk_state_hook();
    install_talk_keepalive_hook();
    install_close_trace_hook();
    AetherfallDialogDiagnostics[0] = attached_hwnd ? 1 : 0;
    return true;
}

#endif // QUEST_DIALOG_TEST_HARNESS
} // namespace quest_dialog
