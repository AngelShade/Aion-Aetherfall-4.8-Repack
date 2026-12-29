// Aion 2-style forward auto-target & nearby [F] interact + BDO NPC dialogue hotkey settings.
// Included by aetherfall_core.cpp after unit_class.h, target_portrait.h and save_file/read_mod_file.
//
// Everything runs on the native UI thread (AetherfallCodexTick + quest_dialog::subclass_proc):
//  - Settings persist in Mods/AetherfallUI/action-interact.cfg (autotarget=0, interact=0, dialogkeys=1).
//  - Auto-target in front (default OFF): softly targets the best visible mob or nearby interactable
//    in front of the character using Game.dll's verified FindAutoTarget primitives (OBJECT_HANDLES
//    0x1313000, Entity::GetPos vtable+0x08, VecToAngles 0x1c2740, player_char+0x173c yaw, CCamera
//    6-plane frustum, IsAttackable 0x1e7a50, IsDead 0x148b40, GetDefaultAction 0x4d4c0, and
//    ObjectManager::SelectTarget 0x148d20). Respects manual target selections, combat targets,
//    open NPC dialogue (0xb3), modal alerts, and focused chat/UIEditBox inputs.
//  - Nearby [F] interact (default OFF): tracks the closest interactable NPC, lootable corpse,
//    gatherable node, or usable object within 5.5 m, publishes it to Lua via AFCore.InteractPrompt()
//    for the passive HUD [F] prompt, and triggers SelectTarget + Player::Execute (0x52e70) on F
//    without hijacking chat, editboxes, or stock F when nothing is nearby.
//  - BDO dialogue hotkeys toggle (default ON): consumed by quest_dialog.h so F advances/confirms
//    without ever closing dlg_dialog (0xb3), 1..9 select options, Backspace goes back, and visible
//    [1]..[9] / [F] key labels decorate the native dialogue buttons.

namespace action_interact {

namespace logic {

struct Settings {
    bool auto_target = false;
    bool nearby_interact = false;
    bool dialog_keys = true;
    bool keymap_cleared = false;
};

inline float wrap_deg_180(float deg) {
    while (deg > 180.0f) deg -= 360.0f;
    while (deg <= -180.0f) deg += 360.0f;
    return deg;
}

inline bool is_interactable_action(int action_code) {
    switch (action_code) {
        case 0x15: // Lootable dead corpse
        case 4:    // Gatherable node
        case 3:    // Talkable NPC / object
        case 6:    // Usable object / chest / portal / door
        case 0xb:  // Housing / special interact
        case 0xc:  // Housing / special interact
        case 0x18: // Sit / mount / usable fixture
            return true;
        default:
            return false;
    }
}

inline const char* action_verb(int action_code) {
    switch (action_code) {
        case 0x15: return "Loot";
        case 4:    return "Gather";
        case 3:    return "Talk";
        case 6:
        case 0xb:
        case 0xc:
        case 0x18: return "Use";
        default:   return "";
    }
}

inline float interact_priority_bonus(int action_code) {
    switch (action_code) {
        case 0x15: return 0.75f; // Lootable corpse highest priority when nearby
        case 4:    return 0.40f; // Gatherable
        case 3:    return 0.25f; // Talkable NPC
        case 6:
        case 0xb:
        case 0xc:
        case 0x18: return 0.15f; // Usable object / chest / portal
        default:   return 0.0f;
    }
}

// Lower score wins; returns a negative sentinel (< 0) when ineligible.
// Actually returns +1e9f when ineligible so callers simply minimize score < 1e8f.
constexpr float INELIGIBLE_SCORE = 1e9f;
constexpr float AUTO_HOSTILE_MAX_DIST = 25.0f;
constexpr float AUTO_HOSTILE_MAX_YAW = 42.0f;
constexpr float AUTO_INTERACT_MAX_DIST = 8.0f;
constexpr float AUTO_INTERACT_MAX_YAW = 55.0f;
constexpr float NEARBY_INTERACT_MAX_DIST = 5.5f;

inline float score_auto_target(bool hostile, int action_code, float dist, float abs_yaw_deg,
                               bool is_current_auto, bool sticky_engaged) {
    if (!(dist >= 0.0f) || !(abs_yaw_deg >= 0.0f)) return INELIGIBLE_SCORE;
    if (hostile) {
        if (dist > AUTO_HOSTILE_MAX_DIST || abs_yaw_deg > AUTO_HOSTILE_MAX_YAW) return INELIGIBLE_SCORE;
        float score = dist + abs_yaw_deg * 0.22f;
        if (is_current_auto) score -= sticky_engaged ? 4.5f : 1.8f;
        return score;
    }
    if (!is_interactable_action(action_code) || action_code == 3) return INELIGIBLE_SCORE;
    if (dist > AUTO_INTERACT_MAX_DIST || abs_yaw_deg > AUTO_INTERACT_MAX_YAW) return INELIGIBLE_SCORE;
    float score = (dist <= NEARBY_INTERACT_MAX_DIST)
        ? (dist + abs_yaw_deg * 0.10f - interact_priority_bonus(action_code))
        : (dist + 6.0f + abs_yaw_deg * 0.15f);
    if (is_current_auto) score -= 1.2f;
    return score;
}

inline float score_nearby_interact(int action_code, float dist, float abs_yaw_deg, bool is_selected) {
    if (!is_interactable_action(action_code)) return INELIGIBLE_SCORE;
    if (!(dist >= 0.0f) || dist > NEARBY_INTERACT_MAX_DIST) return INELIGIBLE_SCORE;
    if (!(abs_yaw_deg >= 0.0f)) abs_yaw_deg = 0.0f;
    float score = dist + abs_yaw_deg * 0.014f - interact_priority_bonus(action_code);
    if (is_selected) score -= 0.45f;
    return score;
}

// PlayerChar+0x17e8 states verified from Game.dll 0x7850 jump table & 0x53820:
// 1 = Attack, 2 = Skill, 9 = Attack (moving), 10 = Attack (flying).
inline bool is_combat_action_state(int state) {
    return state == 1 || state == 2 || state == 9 || state == 10;
}

// PlayerChar+0x17e8 non-combat interact states: 3 = Talk, 4 = Gather, 6 = Use, 0x15 = Loot.
inline bool is_interact_busy_state(int state) {
    return state == 3 || state == 4 || state == 6 || state == 0x15;
}

// PlayerChar+0x2d8 posture verified from Game.dll 0x1b5db / 0x1b74f: 1 = Combat, 7 = Flying Combat.
inline bool is_combat_posture(int posture) {
    return posture == 1 || posture == 7;
}

// Lock an auto-acquired hostile target once the player attacks/casts on it, damages it in combat,
// or draws its aggro (creature+0x360 == player objectId, verified Game.dll 0x53820).
inline bool should_acquire_combat_lock(bool hostile_alive, int player_state, int player_posture,
                                       int player_object_id, int target_target_oid,
                                       int target_hp, int target_max_hp) {
    if (!hostile_alive) return false;
    if (is_combat_action_state(player_state)) return true;
    if (player_object_id > 0 && target_target_oid == player_object_id) return true;
    if (target_max_hp > 0 && target_hp > 0 && target_hp < target_max_hp
        && (is_combat_posture(player_posture) || target_target_oid != 0)) {
        return true;
    }
    return false;
}

inline bool should_keep_combat_lock(bool target_exists, bool hostile_alive, float dist_sq) {
    return target_exists && hostile_alive && dist_sq >= 0.0f && dist_sq <= 35.0f * 35.0f;
}

inline bool should_suppress_auto_target(bool want_auto, bool dialog_open, bool loot_open,
                                        bool manual_lock, bool combat_lock, int player_state,
                                        uint16_t cur_handle, bool foreground, bool text_focus,
                                        bool modal, bool manual_grace, bool lbutton_down) {
    return !want_auto || dialog_open || loot_open || manual_lock || combat_lock
        || is_interact_busy_state(player_state)
        || (cur_handle != 0 && is_combat_action_state(player_state))
        || !foreground || text_focus || modal || manual_grace || lbutton_down;
}

// Guard against Game.dll ChangeState (0xb000 -> 0xb069) silently returning when PlayerChar is
// already stuck in state 0x15 (LOOT) for the same target while DlgLooting (0x10f) is closed.
inline bool should_reset_stale_loot_state(int player_state, bool loot_dialog_open) {
    return player_state == 0x15 && !loot_dialog_open;
}

// Match Game.dll QuickLoot (0x16d6c0 -> 0x52e70(player_char, 0x15, 1)) so [F] Loot sets
// [player_char+0x1870]=1 and DlgLooting (0x7a61f0 -> 0x7a7110) auto-loots all items on open.
inline void execute_args_for_interact(int action_code, int& out_action, int& out_arg3) {
    if (action_code == 0x15) {
        out_action = 0x15;
        out_arg3 = 1;
    } else {
        out_action = action_code;
        out_arg3 = 0;
    }
}

// Mirror Game.dll CharacterObject::UpdateCursor (0x2887f0) & CheckTalkDistance (0x284e0..0x28697):
// non-talkable NPCs (traps, summoned spirits/servants/energies, ambient/decorative NPCs) have
// talking_distance <= 1e-4f in NpcTemplate (+0x12c) or cursor_type == attack (0xd at +0x08).
// Returns -1.0f when ineligible so dist <= max_d rejects them even at dist == 0.
constexpr float MIN_TALK_DISTANCE = 0.0001f;
constexpr int NPC_CURSOR_ATTACK = 0x0d;

inline float effective_nearby_talk_max_dist(float talk_dist, float player_r, float npc_r,
                                            bool has_template = true, int cursor_type = 0) {
    if (!has_template || cursor_type == NPC_CURSOR_ATTACK) return -1.0f;
    if (!std::isfinite(talk_dist) || talk_dist <= MIN_TALK_DISTANCE) return -1.0f;
    if (!(player_r >= 0.0f) || !std::isfinite(player_r)) player_r = 0.0f;
    if (!(npc_r >= 0.0f) || !std::isfinite(npc_r)) npc_r = 0.0f;
    const float client_limit = talk_dist + player_r + npc_r - 0.15f;
    if (client_limit <= 0.5f) return 0.5f;
    return client_limit < NEARBY_INTERACT_MAX_DIST ? client_limit : NEARBY_INTERACT_MAX_DIST;
}

inline Settings parse_config(const char* data, size_t len) {
    Settings s{};
    if (!data || !len) return s;
    size_t i = 0;
    while (i < len) {
        while (i < len && (data[i] == ' ' || data[i] == '\t' || data[i] == '\r' || data[i] == '\n')) ++i;
        size_t line_start = i;
        while (i < len && data[i] != '\r' && data[i] != '\n') ++i;
        size_t line_end = i;
        size_t eq = line_start;
        while (eq < line_end && data[eq] != '=') ++eq;
        if (eq == line_start || eq + 1 >= line_end) continue;
        std::string_view key(data + line_start, eq - line_start);
        bool on = data[eq + 1] == '1';
        if (key == "autotarget") s.auto_target = on;
        else if (key == "interact") s.nearby_interact = on;
        else if (key == "dialogkeys") s.dialog_keys = on;
        else if (key == "keymap_cleared") s.keymap_cleared = on;
    }
    return s;
}

inline std::string format_config(const Settings& s) {
    char buf[128]{};
    if (s.keymap_cleared) {
        std::snprintf(buf, sizeof buf, "autotarget=%d\ninteract=%d\ndialogkeys=%d\nkeymap_cleared=1\n",
                      s.auto_target ? 1 : 0, s.nearby_interact ? 1 : 0, s.dialog_keys ? 1 : 0);
    } else {
        std::snprintf(buf, sizeof buf, "autotarget=%d\ninteract=%d\ndialogkeys=%d\n",
                      s.auto_target ? 1 : 0, s.nearby_interact ? 1 : 0, s.dialog_keys ? 1 : 0);
    }
    return std::string(buf);
}

inline bool is_key_badge_token(const wchar_t* s, size_t n) {
    if (!n || n > 10) return false;
    // Strip optional modifier prefixes C+ / A+ / S+
    while (n > 2 && (s[0] == L'C' || s[0] == L'A' || s[0] == L'S') && s[1] == L'+') {
        s += 2; n -= 2;
    }
    if (n == 1) {
        const wchar_t c = s[0];
        return (c >= L'1' && c <= L'9') || (c >= L'A' && c <= L'Z') || c == L'0'
            || c == L'`' || c == L'-' || c == L'=' || c == L'[' || c == L']'
            || c == L'\\' || c == L';' || c == L'\'' || c == L',' || c == L'.' || c == L'/';
    }
    if (n == 2 && s[0] == L'F' && s[1] >= L'1' && s[1] <= L'9') return true;
    if (n == 3 && s[0] == L'F' && s[1] == L'1' && s[2] >= L'0' && s[2] <= L'2') return true;
    if (n == 2 && s[0] == L'N' && ((s[1] >= L'0' && s[1] <= L'9') || s[1] == L'+' || s[1] == L'-' || s[1] == L'*' || s[1] == L'/')) return true;
    if (n == 2 && s[0] == L'M' && (s[1] == L'3' || s[1] == L'4' || s[1] == L'5')) return true;
    static constexpr const wchar_t* NAMED[] = {
        L"Space", L"Tab", L"Enter", L"Bksp", L"Up", L"Down", L"Left", L"Right",
        L"Ins", L"Del", L"Home", L"End", L"PgUp", L"PgDn", L"Caps"
    };
    for (const wchar_t* k : NAMED) {
        if (std::wcslen(k) == n && std::wcsncmp(s, k, n) == 0) return true;
    }
    return false;
}

// Strip a single leading keybind/selection badge ("> ", "[1] " .. "[9] ", "[F] ", "[Space] ", "[A+F] ", etc.)
// without ever touching genuine Aion quest tags like "[Group] ", "[Coin] ", or "[Daily] ".
inline const wchar_t* strip_dialog_badge(const wchar_t* text) {
    if (!text) return L"";
    if (text[0] == L'>' && text[1] == L' ') {
        text += 2;
    }
    if (text[0] == L'[') {
        size_t close = 1;
        while (close <= 11 && text[close] && text[close] != L']') ++close;
        if (close > 1 && close <= 11 && text[close] == L']' && text[close + 1] == L' '
            && is_key_badge_token(text + 1, close - 1)) {
            return text + close + 2;
        }
    }
    return text;
}

inline std::wstring apply_dialog_badge_str(const wchar_t* text, const wchar_t* badge, bool selected = false) {
    const wchar_t* clean = strip_dialog_badge(text);
    if (!clean || !*clean) return std::wstring();
    const size_t blen = (badge && *badge) ? std::wcslen(badge) : 0;
    std::wstring out;
    out.reserve(std::wcslen(clean) + blen + 6);
    if (selected) {
        out.push_back(L'>');
        out.push_back(L' ');
    }
    if (blen > 0) {
        out.push_back(L'[');
        out.append(badge, blen);
        out.push_back(L']');
        out.push_back(L' ');
    }
    out.append(clean);
    return out;
}

inline std::wstring apply_dialog_badge(const wchar_t* text, wchar_t key_char, bool selected = false) {
    wchar_t buf[2]{key_char, 0};
    return apply_dialog_badge_str(text, key_char ? buf : nullptr, selected);
}

inline int step_selection(int current, size_t count, int delta) {
    if (count == 0) return -1;
    const int n = int(count);
    if (current < 0 || current >= n) {
        return delta < 0 ? (n - 1) : 0;
    }
    int next = (current + delta) % n;
    if (next < 0) next += n;
    return next;
}

inline bool is_close_action_str(const char* action) {
    if (!action || !*action) return false;
    auto eq_ci_n = [](const char* a, size_t len, const char* b) {
        size_t i = 0;
        for (; i < len && b[i]; ++i) {
            char ca = (a[i] >= 'A' && a[i] <= 'Z') ? char(a[i] + 32) : a[i];
            char cb = (b[i] >= 'A' && b[i] <= 'Z') ? char(b[i] + 32) : b[i];
            if (ca != cb) return false;
        }
        return i == len && b[i] == 0;
    };
    auto match_token = [&](const char* tok, size_t len) {
        while (len > 0 && (*tok == ' ' || *tok == '\t')) { ++tok; --len; }
        while (len > 0 && (tok[len - 1] == ' ' || tok[len - 1] == '\t')) --len;
        if (!len) return false;
        for (size_t i = 0; i < len; ++i) {
            if (tok[i] == ':') {
                tok += i + 1;
                len -= i + 1;
                break;
            }
        }
        return eq_ci_n(tok, len, "close")
            || eq_ci_n(tok, len, "cancel")
            || eq_ci_n(tok, len, "close_dialog")
            || eq_ci_n(tok, len, "haction_close")
            || eq_ci_n(tok, len, "haction_finish_dialog")
            || eq_ci_n(tok, len, "haction_quest_close")
            || eq_ci_n(tok, len, "haction_select_quest_close")
            || eq_ci_n(tok, len, "haction_null");
    };
    const char* cur = action;
    while (*cur) {
        const char* end = cur;
        while (*end && *end != ';') ++end;
        if (match_token(cur, size_t(end - cur))) return true;
        cur = *end ? end + 1 : end;
    }
    return false;
}

inline bool is_close_action_wstr(const wchar_t* action) {
    if (!action || !*action) return false;
    char ascii[256]{};
    size_t n = 0;
    while (action[n] && n + 1 < sizeof(ascii)) {
        wchar_t ch = action[n];
        ascii[n++] = (ch >= 0 && ch < 128) ? char(ch) : '?';
    }
    ascii[n] = 0;
    return is_close_action_str(ascii);
}

// Parse "select1".."select10" (case-insensitive) -> 0..9, else -1.
inline int parse_select_index(const char* action) {
    if (!action) return -1;
    static constexpr char PREFIX[] = "select";
    for (int i = 0; i < 6; ++i) {
        char c = action[i];
        if (c >= 'A' && c <= 'Z') c = char(c + 32);
        if (c != PREFIX[i]) return -1;
    }
    const char* p = action + 6;
    if (!*p || *p < '1' || *p > '9') return -1;
    int val = *p - '0';
    ++p;
    if (*p) {
        if (*p < '0' || *p > '9' || p[1] != 0) return -1;
        val = val * 10 + (*p - '0');
    }
    return (val >= 1 && val <= 10) ? (val - 1) : -1;
}

inline bool is_ignorable_html_href(const char* href) {
    if (!href || !*href) return true;
    auto starts_ci = [](const char* s, const char* prefix) {
        for (size_t i = 0; prefix[i]; ++i) {
            char a = s[i];
            if (!a) return false;
            if (a >= 'A' && a <= 'Z') a = char(a + 32);
            if (a != prefix[i]) return false;
        }
        return true;
    };
    return starts_ci(href, "http:") || starts_ci(href, "https:");
}

// Guard against stale pending talk-grace flags from a failed/timed-out [F] request refreshing
// an unrelated later click-to-talk. Allows one-shot arrival grace refresh when SM_DIALOG_WINDOW
// arrives within 2000ms of pressing [F] or clicking AFHInteract.
constexpr uint64_t TALK_GRACE_REFRESH_MAX_DELAY_MS = 2000;
inline bool should_refresh_talk_grace(bool pending, uint64_t now_ms, uint64_t request_ms) {
    return pending && request_ms != 0 && now_ms >= request_ms
        && (now_ms - request_ms) <= TALK_GRACE_REFRESH_MAX_DELAY_MS;
}

} // namespace logic

#ifndef ACTION_INTERACT_LOGIC_ONLY

constexpr const char* CONFIG_FILE = "action-interact.cfg";
constexpr size_t OBJECT_MANAGER = 0x1312fd0;
constexpr size_t GAME_STATE_RVA = 0x1312fd0; // +0x0 = int GameState (14 = in-game); +0xc2 = SELECTED
constexpr int GAME_STATE_INGAME = 14;
constexpr size_t UI_ROOT = 0x1378e58;
constexpr size_t SELECT_TARGET_RVA = 0x148d20;
constexpr size_t PLAYER_EXECUTE_RVA = 0x52e70;
constexpr size_t GET_DEFAULT_ACTION_RVA = 0x4d4c0;
constexpr size_t VEC_TO_ANGLES_RVA = 0x1c2740;
constexpr size_t IS_ATTACKABLE_RVA = 0x1e7a50;
constexpr size_t IS_DEAD_RVA = 0x148b40;
constexpr size_t NPC_TEMPLATE_RVA = 0xa17ad0;
constexpr size_t NPC_TABLE_RVA = 0xed0be0;
constexpr size_t TRIGGER_LOOT_ALL_RVA = 0x175260;
constexpr size_t EXIT_STATE_RVA = 0x600d0;

// Matches Game.dll 0x6255e..0x62596 exactly (0x200c is UIExtensible, never an editbox).
constexpr int EDITBOX_TYPE = 0x200b;
constexpr int KEYBOX_TYPE = 0x2013;
constexpr int WEBVIEW_TYPE = 0x2012;
constexpr int WEBVIEW_EX_TYPE = 0x202c;
constexpr int DIALOG_NPC_ID = 0xb3;
constexpr int DIALOG_RESURRECT_ID = 0x106;
constexpr int DIALOG_QUIT_ALERT_ID = 0x10b;
constexpr int DIALOG_COMMON_ALERT_ID = 0x10c;
constexpr int DIALOG_LOOT_ID = 0x10f;

extern "C" __declspec(dllexport) volatile uintptr_t AetherfallActionDiagnostics[6] = {0, 0, 0, 0, 0, 0};
// [0] 1 native guards verified, 2 prologue mismatch;
// [1] auto-target selections; [2] F nearby interacts; [3] last nearby objectId;
// [4] last nearby action code; [5] manual lock active (0/1).

std::atomic<bool> opt_auto_target{false};
std::atomic<bool> opt_nearby_interact{false};
std::atomic<bool> opt_dialog_keys{true};
bool opt_keymap_cleared = false;
std::atomic<bool> talk_request_running{false};
std::atomic<uint32_t> server_interact_sent{0};
std::atomic<ULONGLONG> last_talk_f_ms{0};
std::atomic<bool> talk_grace_pending{false};

inline void mark_talk_request(uint64_t now_ms) {
    last_talk_f_ms.store(now_ms, std::memory_order_release);
    talk_grace_pending.store(true, std::memory_order_release);
}

inline void clear_talk_grace_pending() {
    talk_grace_pending.store(false, std::memory_order_release);
}

inline bool refresh_talk_grace_on_open(uint64_t now_ms) {
    if (!talk_grace_pending.exchange(false, std::memory_order_acq_rel)) return false;
    const uint64_t req_ms = last_talk_f_ms.load(std::memory_order_acquire);
    if (!logic::should_refresh_talk_grace(true, now_ms, req_ms)) return false;
    last_talk_f_ms.store(now_ms, std::memory_order_release);
    return true;
}

int guards_state = 0; // 0 unchecked, 1 ok, -1 mismatch
ULONGLONG last_scan_ms = 0;
ULONGLONG last_auto_select_ms = 0;
ULONGLONG manual_input_until_ms = 0;
uint16_t last_seen_handle = 0;
uint16_t last_auto_handle = 0;
uint16_t combat_lock_handle = 0;
bool manual_lock = false;

struct PromptSnapshot {
    bool active = false;
    uint16_t handle = 0;
    int object_id = 0;
    int action_code = 0;
    float distance = 0.0f;
    char verb[16]{};
    char name[256]{};
};
PromptSnapshot prompt{};

bool check_bytes(size_t rva, const unsigned char* expected, size_t n) {
    auto* g = game();
    return g && readable(g + rva, n) && std::memcmp(g + rva, expected, n) == 0;
}

bool native_ready() {
    if (guards_state != 0) return guards_state > 0;
    static const unsigned char p_select[]  = {0x44, 0x89, 0x4c, 0x24, 0x20, 0x48, 0x89, 0x4c, 0x24, 0x08};
    static const unsigned char p_exec[]    = {0x4c, 0x8b, 0xdc, 0x48, 0x81, 0xec, 0x88, 0x02, 0x00, 0x00};
    static const unsigned char p_action[]  = {0x48, 0x83, 0xec, 0x28, 0x48, 0x89, 0x5c, 0x24, 0x30, 0x48};
    static const unsigned char p_angles[]  = {0x40, 0x53, 0x48, 0x81, 0xec, 0x80, 0x00, 0x00, 0x00, 0x8b};
    static const unsigned char p_attack[]  = {0x48, 0x83, 0xec, 0x38, 0x48, 0x89, 0x6c, 0x24, 0x48, 0x48};
    static const unsigned char p_dead[]    = {0x40, 0x53, 0x48, 0x83, 0xec, 0x20, 0x48, 0x85, 0xc9, 0x48};
    static const unsigned char p_npctpl[]  = {0x48, 0x83, 0xec, 0x48, 0x85, 0xd2, 0x48, 0x89, 0x5c, 0x24};
    static const unsigned char p_lootall[] = {0x40, 0x53, 0x48, 0x83, 0xec, 0x20, 0x48, 0x8b, 0x1d, 0xcb};
    static const unsigned char p_exitst[]  = {0x48, 0x8b, 0xc4, 0x48, 0x83, 0xec, 0x68};
    bool ok = check_bytes(SELECT_TARGET_RVA, p_select, sizeof p_select)
           && check_bytes(PLAYER_EXECUTE_RVA, p_exec, sizeof p_exec)
           && check_bytes(GET_DEFAULT_ACTION_RVA, p_action, sizeof p_action)
           && check_bytes(VEC_TO_ANGLES_RVA, p_angles, sizeof p_angles)
           && check_bytes(IS_ATTACKABLE_RVA, p_attack, sizeof p_attack)
           && check_bytes(IS_DEAD_RVA, p_dead, sizeof p_dead)
           && check_bytes(NPC_TEMPLATE_RVA, p_npctpl, sizeof p_npctpl)
           && check_bytes(TRIGGER_LOOT_ALL_RVA, p_lootall, sizeof p_lootall)
           && check_bytes(EXIT_STATE_RVA, p_exitst, sizeof p_exitst);
    guards_state = ok ? 1 : -1;
    AetherfallActionDiagnostics[0] = ok ? 1 : 2;
    return ok;
}

bool game_foreground() {
    HWND fg = GetForegroundWindow();
    if (!fg) return false;
    DWORD pid = 0;
    GetWindowThreadProcessId(fg, &pid);
    return pid == GetCurrentProcessId();
}

bool is_text_input_focused() {
    auto* g = game();
    if (!g || !readable(g + UI_ROOT, sizeof(Ptr))) return false;
    Ptr root = global<Ptr>(UI_ROOT);
    if (!readable(root, 0x100)) return false;
    // Matches Game.dll 0x62520..0x625a8 directly: never check shown(dialog(CHAT_INPUT_ID))
    // because chat_input_dialog (0xcf) is a permanently visible HUD frame even when not typing.
    if (field<Ptr>(root, 0xf0) != nullptr) return true;
    Ptr focused = field<Ptr>(root, 0x38);
    if (!readable(focused, 0x298) || !effectively_shown(focused)) return false;
    int type = method<int(*)(Ptr)>(focused, 0x10)(focused);
    if (type == EDITBOX_TYPE || type == KEYBOX_TYPE) return true;
    if ((type == WEBVIEW_TYPE || type == WEBVIEW_EX_TYPE) && readable(focused, 0x370)
        && (field<int>(focused, 0x368) != 0 || field<int>(focused, 0x36c) != 0)) {
        return true;
    }
    return false;
}

bool addon_modal_open() {
    for (int id = 0x20e; id <= int(PLUGIN_LAST); ++id) {
        if (!is_plugin_dialog_slot(id)) continue;
        Ptr d = dialog(id);
        if (!d || !readable(d, 0x298) || !shown(d)) continue;
        const char* name = method<const char*(*)(Ptr)>(d, 0xa8)(d);
        if (!name || !readable(name, 1)) continue;
        if (!std::strcmp(name, "PlayerBotPull")
            || !std::strcmp(name, "PrivateWardrobe")
            || !std::strcmp(name, "PrivateJourney")
            || !std::strcmp(name, "PrivateSeasonPass")
            || !std::strcmp(name, "PrivateWarehouse")
            || !std::strcmp(name, "PrivateAccount")
            || !std::strcmp(name, "PrivateCashShop")
            || !std::strcmp(name, "PrivateCompanions")
            || !std::strcmp(name, "AFUIOptions")
            || !std::strcmp(name, "AFUIMovers")) {
            return true;
        }
    }
    return false;
}

bool has_modal_dialog() {
    // Never call vtable+0x538 on UIScreen (0x1378e58): UIScreen has only 4 virtual methods
    // (+0x00..+0x18) and is NOT a UIDialog; calling +0x538 overflows into UIStatic::0x5afe60
    // and returns non-zero garbage on every frame! Check real native alert/modal dialogs instead.
    if (effectively_shown(dialog(DIALOG_QUIT_ALERT_ID))
        || effectively_shown(dialog(DIALOG_COMMON_ALERT_ID))
        || effectively_shown(dialog(DIALOG_RESURRECT_ID))) {
        return true;
    }
    return addon_modal_open();
}

bool dlg_has_modal_child(Ptr dlg) {
    if (!dlg || !readable(dlg, 0x460) || !readable(field<Ptr>(dlg, 0), 0x540)) return false;
    // Verified UIDialog::GetModalChild (0x4b0920) on real UIDialog* instances only.
    return method<Ptr(*)(Ptr)>(dlg, 0x538)(dlg) != nullptr;
}

bool post_server_interact_async(int object_id) {
    if (object_id <= 0) return false;
    if (talk_request_running.exchange(true, std::memory_order_acq_rel)) return true;
    std::string sid = help_quest::session();
    if (sid.empty()) {
        talk_request_running.store(false, std::memory_order_release);
        return false;
    }
    server_interact_sent.fetch_add(1, std::memory_order_relaxed);
    try {
        std::thread([sid, object_id]() {
            struct Guard { ~Guard() { talk_request_running.store(false, std::memory_order_release); } } guard;
            const auto endpoint = aetherfall_web::selected(sid.c_str());
            if (!endpoint.valid) return;
            struct Handle { HINTERNET h = nullptr; ~Handle() { if (h) WinHttpCloseHandle(h); } };
            Handle transport{WinHttpOpen(L"Aetherfall Interact/1", WINHTTP_ACCESS_TYPE_NO_PROXY, nullptr, nullptr, 0)};
            if (!transport.h) return;
            WinHttpSetTimeouts(transport.h, 400, 400, 600, 800);
            Handle conn{aetherfall_web::connect(transport.h, endpoint)};
            if (!conn.h) return;
            Handle req{aetherfall_web::request(conn.h, endpoint, L"POST", L"/market/companions/interact")};
            if (!req.h) return;
            std::wstring headers = aetherfall_web::form_headers(endpoint) + L"X-Aetherfall-Native: 1\r\n";
            std::string body = "session_id=" + sid + "&target=" + std::to_string(object_id);
            if (!WinHttpSendRequest(req.h, headers.c_str(), DWORD(-1), body.data(), DWORD(body.size()), DWORD(body.size()), 0)) return;
            WinHttpReceiveResponse(req.h, nullptr);
        }).detach();
        return true;
    } catch (const std::system_error&) {
        talk_request_running.store(false, std::memory_order_release);
        return false;
    }
}

void note_manual_input() {
    manual_input_until_ms = GetTickCount64() + 350;
}

void load_preference() {
    char buf[256]{};
    DWORD got = 0;
    logic::Settings s{};
    if (read_mod_file(CONFIG_FILE, buf, got) && got > 0) {
        s = logic::parse_config(buf, size_t(got));
    }
    opt_auto_target.store(s.auto_target, std::memory_order_release);
    opt_nearby_interact.store(s.nearby_interact, std::memory_order_release);
    opt_dialog_keys.store(s.dialog_keys, std::memory_order_release);
    opt_keymap_cleared = s.keymap_cleared;
}

void save_preference() {
    logic::Settings s{
        opt_auto_target.load(std::memory_order_acquire),
        opt_nearby_interact.load(std::memory_order_acquire),
        opt_dialog_keys.load(std::memory_order_acquire),
        opt_keymap_cleared,
    };
    std::string out = logic::format_config(s);
    save_file(CONFIG_FILE, out.data(), out.size());
}

bool& keymap_cleared_ref() { return opt_keymap_cleared; }

bool auto_target_enabled() { return opt_auto_target.load(std::memory_order_acquire); }
bool nearby_interact_enabled() { return opt_nearby_interact.load(std::memory_order_acquire); }
bool dialog_keys_enabled() { return opt_dialog_keys.load(std::memory_order_acquire); }

bool set_option(const char* key, bool on) {
    if (!key) return false;
    if (!std::strcmp(key, "autotarget")) {
        opt_auto_target.store(on, std::memory_order_release);
        if (!on) { manual_lock = false; combat_lock_handle = 0; last_auto_handle = 0; }
    } else if (!std::strcmp(key, "interact")) {
        opt_nearby_interact.store(on, std::memory_order_release);
        if (!on) prompt = PromptSnapshot{};
    } else if (!std::strcmp(key, "dialogkeys")) {
        opt_dialog_keys.store(on, std::memory_order_release);
    } else {
        return false;
    }
    save_preference();
    return true;
}

Ptr resolve_entity_by_handle(uint16_t handle) {
    if (!handle) return nullptr;
    Ptr entities = global<Ptr>(target_portrait::ENTITIES);
    if (!readable(entities, sizeof(Ptr))) return nullptr;
    Ptr entity = method<Ptr(*)(Ptr, uint16_t)>(entities, 0x30)(entities, handle);
    return readable(entity, sizeof(Ptr)) ? entity : nullptr;
}

Ptr entity_component(Ptr entity, int comp_type) {
    if (!readable(entity, sizeof(Ptr))) return nullptr;
    Ptr comps = method<Ptr(*)(Ptr)>(entity, 0xc0)(entity);
    if (!readable(comps, sizeof(Ptr))) return nullptr;
    Ptr out = nullptr;
    method<void(*)(Ptr, int, Ptr*)>(comps, 0x50)(comps, comp_type, &out);
    return out;
}

bool resolve_player(Ptr& out_entity, Ptr& out_char) {
    out_entity = nullptr;
    out_char = nullptr;
    Ptr world = game() + target_portrait::WORLD;
    if (!readable(world, sizeof(Ptr))) return false;
    Ptr entity = method<Ptr(*)(Ptr)>(world, 0x1e0)(world);
    if (!readable(entity, sizeof(Ptr))) return false;
    Ptr ch = entity_component(entity, 2);
    if (!readable(ch, 0x1878)) return false;
    int state = field<int>(ch, 0x2d8);
    if (state == 0xa || state == 0xb || state == 0xc) return false; // dead or transition
    out_entity = entity;
    out_char = ch;
    return true;
}

bool entity_position(Ptr entity, float out_pos[3]) {
    if (!readable(entity, sizeof(Ptr))) return false;
    const float* p = method<const float*(*)(Ptr, bool)>(entity, 8)(entity, true);
    if (!readable(p, sizeof(float) * 3)) return false;
    if (!std::isfinite(p[0]) || !std::isfinite(p[1]) || !std::isfinite(p[2])) return false;
    out_pos[0] = p[0]; out_pos[1] = p[1]; out_pos[2] = p[2];
    return true;
}

bool in_camera_frustum(Ptr entity, Ptr base_obj) {
    if (readable(base_obj, sizeof(Ptr)) && method<int(*)(Ptr)>(base_obj, 0xc8)(base_obj) == 1) {
        return true;
    }
    Ptr sys = global<Ptr>(SYSTEM);
    if (!readable(sys, sizeof(Ptr))) return true;
    Ptr renderer = method<Ptr(*)(Ptr)>(sys, 0x120)(sys);
    if (!readable(renderer, sizeof(Ptr))) return true;
    Ptr cam = method<Ptr(*)(Ptr)>(renderer, 0x168)(renderer);
    if (!readable(cam, 0xa4 + 6 * 16)) return true;
    float min_v[3]{}, max_v[3]{};
    method<void(*)(Ptr, float*, float*)>(entity, 0x30)(entity, min_v, max_v);
    const auto* planes = reinterpret_cast<const float*>(static_cast<const unsigned char*>(cam) + 0xa4);
    for (int i = 0; i < 6; ++i) {
        const float a = planes[i * 4 + 0];
        const float b = planes[i * 4 + 1];
        const float c = planes[i * 4 + 2];
        const float d = planes[i * 4 + 3];
        const float v = -d
            + (a >= 0.0f ? min_v[0] : max_v[0]) * a
            + (b >= 0.0f ? min_v[1] : max_v[1]) * b
            + (c >= 0.0f ? min_v[2] : max_v[2]) * c;
        if (v > 0.0f) return false;
    }
    return true;
}

bool npc_untargetable(Ptr base_obj) {
    if (field<int>(base_obj, 0x20) != 2) return false;
    int tpl_id = field<int>(base_obj, 0x34);
    if (tpl_id <= 0) return false;
    Ptr tpl = native<Ptr(*)(Ptr, int)>(NPC_TEMPLATE_RVA)(game() + NPC_TABLE_RVA, tpl_id);
    return readable(tpl, 0x190) && field<int>(tpl, 0x18c) != 0;
}

float client_npc_talk_max_dist(Ptr player_char, Ptr base_obj) {
    if (!readable(base_obj, 0x48) || field<int>(base_obj, 0x20) != 2) {
        return logic::NEARBY_INTERACT_MAX_DIST;
    }
    const int tpl_id = field<int>(base_obj, 0x34);
    if (tpl_id <= 0) return -1.0f;
    float talk_dist = 0.0f;
    bool has_template = false;
    int cursor_type = 0;
    if (tpl_id >= 100000 && tpl_id <= 149999) {
        talk_dist = 10.0f;
        has_template = true;
    } else {
        Ptr tpl = native<Ptr(*)(Ptr, int)>(NPC_TEMPLATE_RVA)(game() + NPC_TABLE_RVA, tpl_id);
        if (readable(tpl, 0x130)) {
            has_template = true;
            cursor_type = field<int>(tpl, 0x08);
            talk_dist = field<float>(tpl, 0x12c);
        }
    }
    const float player_r = readable(player_char, 0x178) ? field<float>(player_char, 0x174) : 0.0f;
    const float npc_r = readable(base_obj, 0x178) ? field<float>(base_obj, 0x174) : 0.0f;
    return logic::effective_nearby_talk_max_dist(talk_dist, player_r, npc_r, has_template, cursor_type);
}

void copy_utf8_name(Ptr base_obj, char (&out)[256]) {
    out[0] = 0;
    if (!readable(base_obj, 0x46 + 2)) return;
    const auto* w = reinterpret_cast<const wchar_t*>(static_cast<const unsigned char*>(base_obj) + 0x46);
    size_t len = 0;
    while (len < 63 && readable(w + len, 2) && w[len]) ++len;
    if (!len) return;
    int n = WideCharToMultiByte(CP_UTF8, 0, w, int(len), out, int(sizeof(out) - 1), nullptr, nullptr);
    out[n > 0 ? n : 0] = 0;
}

struct Candidate {
    uint16_t handle = 0;
    Ptr entity = nullptr;
    Ptr base_obj = nullptr;
    int object_id = 0;
    int action_code = 0;
    float distance = 0.0f;
    float score = logic::INELIGIBLE_SCORE;
};

void scan_world(Ptr player_entity, Ptr player_char, uint16_t cur_handle,
                bool want_auto, bool want_nearby,
                Candidate& best_auto, Candidate& best_nearby) {
    best_auto = Candidate{};
    best_nearby = Candidate{};
    float ppos[3]{};
    if (!entity_position(player_entity, ppos)) return;
    const float player_yaw = field<float>(player_char, 0x173c);
    if (!std::isfinite(player_yaw)) return;

    Ptr head = global<Ptr>(unit_class::OBJECT_HANDLES);
    if (!readable(head, 0x28)) return;
    Ptr node = field<Ptr>(head, 0);
    auto fn_is_dead = native<bool(*)(Ptr)>(IS_DEAD_RVA);
    auto fn_is_attackable = native<int(*)(Ptr)>(IS_ATTACKABLE_RVA);
    auto fn_default_action = native<int(*)(Ptr, Ptr, int)>(GET_DEFAULT_ACTION_RVA);
    auto fn_vec_to_angles = native<void(*)(float*, const float*)>(VEC_TO_ANGLES_RVA);

    for (int guard = 0; node && node != head && guard < 4096; ++guard) {
        if (!readable(node, 0x28) || field<char>(node, 0x21)) break;
        const uint16_t handle = field<uint16_t>(node, 0x1c);

        // Advance RB-tree iterator (identical to Game.dll 0x14cb7f..0x14cc30).
        Ptr right = field<Ptr>(node, 0x10);
        if (!readable(right, 0x28)) break;
        if (!field<char>(right, 0x21)) {
            node = right;
            for (int d = 0; d < 64 && readable(node, 0x28); ++d) {
                Ptr left = field<Ptr>(node, 0);
                if (!readable(left, 0x28) || field<char>(left, 0x21)) break;
                node = left;
            }
        } else {
            Ptr parent = field<Ptr>(node, 8);
            for (int d = 0; d < 64 && readable(parent, 0x28) && !field<char>(parent, 0x21)
                     && node == field<Ptr>(parent, 0x10); ++d) {
                node = parent;
                parent = field<Ptr>(node, 8);
            }
            node = parent;
        }

        if (!handle) continue;
        Ptr entity = resolve_entity_by_handle(handle);
        if (!entity || entity == player_entity) continue;
        Ptr base_obj = entity_component(entity, 0);
        if (!readable(base_obj, 0x48)) continue;
        const int obj_type = field<int>(base_obj, 0x20);
        if (obj_type == 1) continue; // never auto-target or F-interact other players
        if (npc_untargetable(base_obj)) continue;

        float epos[3]{};
        if (!entity_position(entity, epos)) continue;
        const float dx = epos[0] - ppos[0];
        const float dy = epos[1] - ppos[1];
        const float dz = epos[2] - ppos[2];
        const float dist_sq = dx * dx + dy * dy + dz * dz;
        const float max_r = want_auto ? logic::AUTO_HOSTILE_MAX_DIST : logic::NEARBY_INTERACT_MAX_DIST;
        if (dist_sq > max_r * max_r) continue;
        const float dist = std::sqrt(dist_sq);

        float abs_yaw = 0.0f;
        if (dist > 0.05f) {
            float dir[3]{dx / dist, dy / dist, dz / dist};
            float angles[3]{};
            fn_vec_to_angles(angles, dir);
            abs_yaw = std::fabs(logic::wrap_deg_180(angles[2] - player_yaw));
        }

        const int action_code = fn_default_action(player_char, base_obj, 0);

        // Nearby [F] interact candidate (any non-hostile interactable within range; talkable NPCs
        // match Game.dll CheckTalkDistance so [F] never opens in the client's instant-close band).
        if (want_nearby && dist <= logic::NEARBY_INTERACT_MAX_DIST && logic::is_interactable_action(action_code)) {
            const float max_d = (action_code == 3)
                ? client_npc_talk_max_dist(player_char, base_obj)
                : logic::NEARBY_INTERACT_MAX_DIST;
            if (dist <= max_d) {
                const float nscore = logic::score_nearby_interact(action_code, dist, abs_yaw, handle == cur_handle);
                if (nscore < best_nearby.score) {
                    best_nearby = {handle, entity, base_obj, field<int>(base_obj, 0x30), action_code, dist, nscore};
                }
            }
        }

        // Aion 2 forward-cone auto-target candidate (alive hostile mob or close interactable in frustum).
        if (want_auto) {
            bool hostile = false;
            bool sticky_engaged = false;
            if (obj_type == 2) {
                Ptr creature = entity_component(entity, 1);
                if (readable(creature, 0x14c8) && !fn_is_dead(entity) && fn_is_attackable(creature)) {
                    hostile = true;
                    const int hp = field<int>(creature, 0x1474);
                    const int max_hp = field<int>(creature, 0x1478);
                    sticky_engaged = (handle == cur_handle) && ((max_hp > 0 && hp > 0 && hp < max_hp) || dist <= 5.5f);
                }
            }
            const bool is_cur_auto = (handle == last_auto_handle && handle == cur_handle);
            const float ascore = logic::score_auto_target(hostile, action_code, dist, abs_yaw, is_cur_auto, sticky_engaged);
            if (ascore < best_auto.score && in_camera_frustum(entity, base_obj)) {
                best_auto = {handle, entity, base_obj, field<int>(base_obj, 0x30), action_code, dist, ascore};
            }
        }
    }
}

Ptr select_target_ptr(Ptr entity, Ptr base_obj) {
    if (readable(base_obj, 0x24) && field<int>(base_obj, 0x20) == 2) {
        Ptr creature = entity_component(entity, 1);
        if (readable(creature, 0x48)) return creature;
    }
    return base_obj;
}

void update_target_locks(Ptr player_entity, Ptr player_char, uint16_t cur_handle) {
    if (!cur_handle) {
        manual_lock = false;
        combat_lock_handle = 0;
        last_auto_handle = 0;
        last_seen_handle = 0;
        AetherfallActionDiagnostics[5] = 0;
        return;
    }
    if (cur_handle != last_seen_handle) {
        if (cur_handle != last_auto_handle) {
            manual_lock = true;
            combat_lock_handle = 0;
        } else {
            combat_lock_handle = 0;
        }
        last_seen_handle = cur_handle;
    }

    Ptr target_entity = resolve_entity_by_handle(cur_handle);
    bool target_exists = false;
    bool target_dead = true;
    bool target_hostile_alive = false;
    float dist_sq = 1e9f;
    Ptr target_creature = nullptr;
    if (target_entity && target_entity != player_entity) {
        float ppos[3]{}, epos[3]{};
        if (entity_position(player_entity, ppos) && entity_position(target_entity, epos)) {
            target_exists = true;
            const float dx = epos[0] - ppos[0], dy = epos[1] - ppos[1], dz = epos[2] - ppos[2];
            dist_sq = dx * dx + dy * dy + dz * dz;
            target_dead = native<bool(*)(Ptr)>(IS_DEAD_RVA)(target_entity);
            Ptr target_base = entity_component(target_entity, 0);
            if (readable(target_base, 0x24) && field<int>(target_base, 0x20) == 2) {
                target_creature = entity_component(target_entity, 1);
                if (readable(target_creature, 0x14c8) && !target_dead
                    && native<int(*)(Ptr)>(IS_ATTACKABLE_RVA)(target_creature)) {
                    target_hostile_alive = true;
                }
            }
        }
    }

    if (manual_lock) {
        // Release manual lock once the manually selected target despawns, dies (if hostile/empty), or exceeds 35m.
        bool keep = false;
        if (target_exists && dist_sq <= 35.0f * 35.0f) {
            if (!target_dead) keep = true;
            else if (readable(target_creature, 0x14c8) && field<int>(target_creature, 0x14c4) != 0) keep = true;
        }
        if (!keep) manual_lock = false;
    }

    if (combat_lock_handle) {
        if (combat_lock_handle != cur_handle
            || !logic::should_keep_combat_lock(target_exists, target_hostile_alive, dist_sq)) {
            combat_lock_handle = 0;
        }
    }

    // Lock an auto-targeted living hostile mob as soon as the player attacks/casts, damages it, or pulls aggro
    // so camera rotation during combat never swaps targets mid-fight.
    if (!manual_lock && !combat_lock_handle && cur_handle == last_auto_handle
        && target_hostile_alive && dist_sq <= 35.0f * 35.0f && readable(target_creature, 0x147c)) {
        const int player_state = field<int>(player_char, 0x17e8);
        const int player_posture = field<int>(player_char, 0x2d8);
        Ptr player_base = entity_component(player_entity, 0);
        const int player_oid = readable(player_base, 0x34) ? field<int>(player_base, 0x30) : 0;
        const int target_target_oid = field<int>(target_creature, 0x360);
        const int hp = field<int>(target_creature, 0x1474);
        const int max_hp = field<int>(target_creature, 0x1478);
        if (logic::should_acquire_combat_lock(true, player_state, player_posture, player_oid,
                                              target_target_oid, hp, max_hp)) {
            combat_lock_handle = cur_handle;
        }
    }
    AetherfallActionDiagnostics[5] = manual_lock ? 1 : (combat_lock_handle ? 2 : 0);
}

void tick() {
    const bool want_auto = auto_target_enabled();
    const bool want_nearby = nearby_interact_enabled();
    if (!want_auto && !want_nearby) {
        if (prompt.active) prompt = PromptSnapshot{};
        return;
    }
    if (!native_ready()) {
        if (prompt.active) prompt = PromptSnapshot{};
        return;
    }
    const ULONGLONG now = GetTickCount64();
    if (last_scan_ms && now - last_scan_ms < 85) return; // ~12 Hz bounded scan
    last_scan_ms = now;

    Ptr player_entity = nullptr, player_char = nullptr;
    if (!resolve_player(player_entity, player_char)) {
        prompt = PromptSnapshot{};
        manual_lock = false;
        combat_lock_handle = 0;
        last_auto_handle = 0;
        last_seen_handle = 0;
        return;
    }

    const uint16_t cur_handle = global<uint16_t>(target_portrait::SELECTED);
    update_target_locks(player_entity, player_char, cur_handle);

    const native_keymap::logic::Bindings binds = native_keymap::read_live();
    const bool has_interact_key = native_keymap::logic::primary(binds.interact).vk != 0;
    const bool dialog_open = effectively_shown(dialog(DIALOG_NPC_ID));
    const bool loot_open = effectively_shown(dialog(DIALOG_LOOT_ID));
    const int player_state = field<int>(player_char, 0x17e8);
    const bool suppress_auto = logic::should_suppress_auto_target(
        want_auto, dialog_open, loot_open, manual_lock, combat_lock_handle != 0,
        player_state, cur_handle, game_foreground(), is_text_input_focused(),
        has_modal_dialog(), now < manual_input_until_ms,
        ((GetKeyState(VK_LBUTTON) & 0x8000) != 0));

    Candidate best_auto{}, best_nearby{};
    scan_world(player_entity, player_char, cur_handle, !suppress_auto,
               want_nearby && has_interact_key && !dialog_open && !loot_open,
               best_auto, best_nearby);

    if (want_nearby && has_interact_key && !dialog_open && loot_open) {
        prompt.active = true;
        prompt.handle = 0;
        prompt.object_id = 0;
        prompt.action_code = 0x15;
        prompt.distance = 0.0f;
        std::snprintf(prompt.verb, sizeof prompt.verb, "Loot All");
        prompt.name[0] = 0;
    } else if (want_nearby && has_interact_key && !dialog_open && best_nearby.handle && best_nearby.base_obj) {
        prompt.active = true;
        prompt.handle = best_nearby.handle;
        prompt.object_id = best_nearby.object_id;
        prompt.action_code = best_nearby.action_code;
        prompt.distance = best_nearby.distance;
        std::snprintf(prompt.verb, sizeof prompt.verb, "%s", logic::action_verb(best_nearby.action_code));
        copy_utf8_name(best_nearby.base_obj, prompt.name);
        AetherfallActionDiagnostics[3] = uintptr_t(prompt.object_id);
        AetherfallActionDiagnostics[4] = uintptr_t(prompt.action_code);
    } else {
        prompt = PromptSnapshot{};
    }

    if (!suppress_auto && best_auto.handle && best_auto.base_obj && best_auto.handle != cur_handle) {
        if (!last_auto_select_ms || now - last_auto_select_ms >= 140) {
            native<void(*)(Ptr, Ptr, int, int, int)>(SELECT_TARGET_RVA)(
                game() + OBJECT_MANAGER, select_target_ptr(best_auto.entity, best_auto.base_obj), 1, 1, -1);
            last_auto_handle = best_auto.handle;
            last_seen_handle = best_auto.handle;
            combat_lock_handle = 0;
            last_auto_select_ms = now;
            ++AetherfallActionDiagnostics[1];
        }
    }
}

// Called from quest_dialog::process_message on F key-down when dlg_dialog (0xb3) is NOT open.
bool try_interact_key() {
    if (!nearby_interact_enabled() || !native_ready()) return false;
    if (is_text_input_focused() || has_modal_dialog()) return false;
    if (effectively_shown(dialog(DIALOG_LOOT_ID))) {
        clear_talk_grace_pending();
        last_talk_f_ms.store(GetTickCount64(), std::memory_order_release);
        note_manual_input();
        native<void(*)()>(TRIGGER_LOOT_ALL_RVA)();
        ++AetherfallActionDiagnostics[2];
        return true;
    }
    if (effectively_shown(dialog(DIALOG_NPC_ID))) return false;
    Ptr player_entity = nullptr, player_char = nullptr;
    if (!resolve_player(player_entity, player_char)) return false;

    const uint16_t cur_handle = global<uint16_t>(target_portrait::SELECTED);
    Candidate unused_auto{}, best_nearby{};
    scan_world(player_entity, player_char, cur_handle, false, true, unused_auto, best_nearby);
    if (!best_nearby.handle || !best_nearby.base_obj) {
        prompt = PromptSnapshot{};
        return false;
    }

    // Talkable NPC: open dialogue directly without acquiring/changing the player's target.
    if (best_nearby.action_code == 3 && best_nearby.object_id > 0
        && post_server_interact_async(best_nearby.object_id)) {
        mark_talk_request(GetTickCount64());
        note_manual_input();
        ++AetherfallActionDiagnostics[2];
        return true;
    }

    // Native loot / gather / use: hold brief arrival movement grace & suppress auto-target so
    // settling W/A/S/D keys or camera scans cannot abort UpdateStateLoot / UpdateStateGather.
    clear_talk_grace_pending();
    last_talk_f_ms.store(GetTickCount64(), std::memory_order_release);
    note_manual_input();
    if (cur_handle != best_nearby.handle) {
        const int selected = native<int(*)(Ptr, Ptr, int, int, int)>(SELECT_TARGET_RVA)(
            game() + OBJECT_MANAGER, select_target_ptr(best_nearby.entity, best_nearby.base_obj), 1, 1, -1);
        if (!selected && global<uint16_t>(target_portrait::SELECTED) != best_nearby.handle) {
            return false;
        }
        last_auto_handle = best_nearby.handle;
        last_seen_handle = best_nearby.handle;
        combat_lock_handle = 0;
    }
    if (best_nearby.action_code == 0x15
        && logic::should_reset_stale_loot_state(field<int>(player_char, 0x17e8), false)) {
        native<void(*)(Ptr)>(EXIT_STATE_RVA)(player_char);
    }
    int exec_action = 0, exec_arg3 = 0;
    logic::execute_args_for_interact(best_nearby.action_code, exec_action, exec_arg3);
    native<void(*)(Ptr, int, int)>(PLAYER_EXECUTE_RVA)(player_char, exec_action, exec_arg3);
    ++AetherfallActionDiagnostics[2];
    return true;
}

std::atomic<bool> pending_interact{false};

// Worker-thread entry point for AFCore('triggerinteract'); quest_dialog::subclass_proc
// continues calling try_interact_key() synchronously on the UI thread for WM_KEYDOWN 'F'.
bool request_interact_key() {
    if (ui_thread::is_current()) return try_interact_key();
    if (!nearby_interact_enabled()) return false;
    pending_interact.store(true, std::memory_order_release);
    return true;
}

void flush_pending_interact() {
    ui_thread::note();
    if (pending_interact.exchange(false, std::memory_order_acq_rel)) {
        try_interact_key();
    }
}

int query_prompt(Ptr L) {
    char key_label[16]{};
    const native_keymap::logic::Bindings b = native_keymap::read_live();
    if (!native_keymap::logic::format_short_utf8(native_keymap::logic::primary(b.interact), key_label)) {
        key_label[0] = 'F'; key_label[1] = 0;
    }
    if (!prompt.active) {
        boolean(L, false);
        return 1 + push(L, key_label);
    }
    boolean(L, true);
    push(L, prompt.verb);
    push(L, prompt.name);
    push(L, double(prompt.distance));
    push(L, double(prompt.action_code));
    push(L, double(prompt.object_id));
    return 6 + push(L, key_label);
}

int query_options(Ptr L) {
    boolean(L, auto_target_enabled());
    boolean(L, nearby_interact_enabled());
    return 2 + boolean(L, dialog_keys_enabled());
}

#endif // ACTION_INTERACT_LOGIC_ONLY
} // namespace action_interact
