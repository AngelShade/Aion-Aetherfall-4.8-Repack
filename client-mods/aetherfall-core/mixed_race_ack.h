// Persistent per-(endpoint, account, serverId) acknowledgment for the mixed-race server-merge
// notice (`STR_NOTICE_MIXED_RACED_AFTER_SERVER_MERGE`, string 902815 / 0xdc69f, title 902814 /
// 0xdc69e). Zero Game.dll disk edits per ADR-0001.
//
// Stock Game.dll behavior (verified in bin64/Game.dll, ImageBase 0x10000000):
//   - DlgSelectChar ctor (0x88ea1b) initializes [this + 0xb54] = -1 (RAM only).
//   - DlgSelectChar check (0x892cf5..0x892efa) reads serverId from [0x134e080] (-1 or low byte),
//     skips if [rbp + 0xb54] == serverId, else calls UIMsgBox factory 0x954970 at call site
//     0x892ef5 with flags=0x1a, confirm_word=str(0xdc69e) ("OK"), body=str(0xdc69f), cmd_ok=0x835.
//     0x954970 allocates/reuses a UIMsgBox slot in g_Dialogs[0x1d0..0x1d9], calls 0x52be30, copies
//     the confirm word into MSVCP80 std::wstring [msgbox + 0x5a0], ORs 0x800 into [msgbox + 0x528],
//     and returns slot index (-1 on failure). 0x892efa then writes [rbp + 0xb54] = serverId.
//   - UIMsgBox (vtable 0xc4d048, RTTI `.?AVUIMsgBox@@`):
//       +0x468 (0x52c580) OnShow(self, shown)   — clears pending state when hidden (shown == 0).
//       +0x490 (0x52ae10) OnCommand(self, evt)  — OK click only when sender == [self + 0x5e0],
//                                                 name == "ok", button enabled (flag & 2), and
//                                                 (if flag 0x800) editbox [self + 0x608] matches
//                                                 [self + 0x5a0]. Cancel/Close/Esc never persist.
//   - Account & auth endpoint:
//       - 0x635c0 writes normalized ASCII account name (max 64 bytes, lowercased/folded) into
//         Game.dll + 0x1315ab8 on both remembered and manual logins (cleared at 0x6f056).
//       - 0x134e0d8..0x134e0e0 holds the auth server list vector<Entry*>; first entry with
//         *(int*)entry == 0 provides int port (+0x40) and MSVCP80 std::string IP/host (+0x50).
//
// Privacy: only lowercase hex SHA-256 digests of "v1|<host>:<port>|<account>|<serverId>" are
// persisted in Mods/AetherfallUI/mixed-race-ack.cfg — never plaintext usernames, IPs, or passwords.
// Fail-safe: if account, serverId, or auth endpoint is unavailable/unreadable, the dialog is always
// shown and nothing is written.
#pragma once

#include <windows.h>
#include <bcrypt.h>

#include <algorithm>
#include <array>
#include <atomic>
#include <cctype>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <cwchar>
#include <string>
#include <string_view>
#include <vector>

#pragma comment(lib, "bcrypt.lib")

#ifndef MIXED_RACE_ACK_LOGIC_ONLY
// Read-only telemetry:
//   [0] installed (0=idle, 1=installed, 2=byte_mismatch, 3=alloc_or_protect_fail)
//   [1] hook calls (0x892ef5 entries)
//   [2] valid key checks
//   [3] skipped (already acknowledged)
//   [4] shown (forwarded to 0x954970)
//   [5] confirmed (accepted via OK button with matching confirm word)
//   [6] saved (config writes succeeded)
//   [7] last_err (0=none, 1=no_account_or_server, 2=no_endpoint, 3=hash_fail,
//                 4=vtable_hook_fail, 5=save_fail)
extern "C" __declspec(dllexport) volatile uintptr_t AetherfallMixedRaceAckDiagnostics[8] = {
    0, 0, 0, 0, 0, 0, 0, 0
};
#endif

namespace mixed_race_ack {

namespace logic {

constexpr const char* CONFIG_FILE = "mixed-race-ack.cfg";
constexpr size_t MAX_ENTRIES = 64;
constexpr size_t DIGEST_HEX_LEN = 64;  // SHA-256 hex length

constexpr size_t RVA_SERVER_ID        = 0x134e080;
constexpr size_t RVA_ACCOUNT_NAME     = 0x1315ab8;
constexpr size_t RVA_SERVER_VEC_BEGIN = 0x134e0d8;
constexpr size_t RVA_SERVER_VEC_END   = 0x134e0e0;
constexpr size_t RVA_DIALOGS          = 0x13875c0;
constexpr size_t RVA_SERVER_ID_CHECK  = 0x892cf5;
constexpr size_t RVA_CALL_SITE        = 0x892ef5;
constexpr size_t RVA_CALL_CTX         = 0x892ee0;
constexpr size_t RVA_MSGBOX_FACTORY   = 0x954970;
constexpr size_t RVA_MSGBOX_VTABLE    = 0xc4d048;
constexpr size_t RVA_MSGBOX_ON_SHOW   = 0x52c580;
constexpr size_t RVA_MSGBOX_ON_CMD    = 0x52ae10;
constexpr size_t VTBL_ON_SHOW_OFF     = 0x468;
constexpr size_t VTBL_ON_CMD_OFF      = 0x490;

constexpr size_t OFF_MSGBOX_FLAGS     = 0x528;
constexpr size_t OFF_MSGBOX_CMD_OK    = 0x52c;
constexpr size_t OFF_MSGBOX_CLOSED    = 0x568;
constexpr size_t OFF_MSGBOX_CONFIRM   = 0x5a0;  // MSVCP80 std::wstring (0x28 B)
constexpr size_t OFF_MSGBOX_BTN_OK    = 0x5e0;
constexpr size_t OFF_MSGBOX_EDITBOX   = 0x608;
constexpr size_t OFF_MSGBOX_AUX_BTN   = 0x618;
constexpr size_t OFF_SENDER_EVENT_TYPE = 0x420;
constexpr uint32_t MSGBOX_FLAG_CONFIRM = 0x800u;
constexpr int CMD_MIXED_RACE_OK       = 0x835;
constexpr int SLOT_MSGBOX_FIRST       = 0x1d0;
constexpr int SLOT_MSGBOX_LAST        = 0x1d9;

constexpr std::array<unsigned char, 21> SIG_SERVER_ID_CHECK = {
    0x8b, 0x05, 0x85, 0xb3, 0xab, 0x00,  // mov eax, [rip + 0xabb385] (0x134e080)
    0x83, 0xf8, 0xff,                    // cmp eax, -1
    0x74, 0x05,                          // je +5
    0x0f, 0xb6, 0xf0,                    // movzx esi, al
    0xeb, 0x05,                          // jmp +5
    0xbe, 0xff, 0xff, 0xff, 0xff         // mov esi, -1
};

constexpr std::array<unsigned char, 32> SIG_CALL_CTX = {
    0xc7, 0x44, 0x24, 0x30, 0x35, 0x08, 0x00, 0x00,  // mov dword [rsp+0x30], 0x835
    0x48, 0x89, 0x44, 0x24, 0x28,                    // mov [rsp+0x28], rax
    0x8d, 0x50, 0x1a,                                // lea edx, [rax+0x1a]
    0x48, 0x89, 0x44, 0x24, 0x20,                    // mov [rsp+0x20], rax
    0xe8, 0x76, 0x1a, 0x0c, 0x00,                    // call 0x954970
    0x89, 0xb5, 0x54, 0x0b, 0x00, 0x00               // mov [rbp+0xb54], esi
};

constexpr std::array<unsigned char, 10> SIG_FACTORY_ENTRY = {
    0x48, 0x8b, 0xc4,                    // mov rax, rsp
    0x48, 0x81, 0xec, 0x98, 0x00, 0x00, 0x00  // sub rsp, 0x98
};

constexpr std::array<unsigned char, 16> SIG_ON_COMMAND = {
    0x48, 0x83, 0xec, 0x58,              // sub rsp, 0x58
    0x48, 0x89, 0x5c, 0x24, 0x68,        // mov [rsp+0x68], rbx
    0x48, 0x8b, 0xd9,                    // mov rbx, rcx
    0x48, 0x8b, 0x0a,                    // mov rcx, [rdx]
    0x8b                                 // mov eax, [rcx+0x420]
};

constexpr std::array<unsigned char, 16> SIG_ON_SHOW = {
    0x48, 0x8b, 0xc4,                    // mov rax, rsp
    0x48, 0x83, 0xec, 0x78,              // sub rsp, 0x78
    0x85, 0xd2,                          // test edx, edx
    0x48, 0x89, 0x58, 0x08,              // mov [rax+8], rbx
    0x48, 0x89, 0x68                     // mov [rax+0x10], rbp
};

constexpr std::array<unsigned char, 16> SIG_ACCOUNT_SET = {
    0x45, 0x33, 0xc0,                    // xor r8d, r8d
    0x4c, 0x8b, 0xca,                    // mov r9, rdx
    0x4c, 0x8d, 0x1d, 0xeb, 0x24, 0x2b, 0x01,  // lea r11, [rip+0x12b24eb] (0x1315ab8)
    0x44, 0x38, 0x02                     // cmp [rdx], r8b
};

inline bool is_lower_hex(char c) {
    return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
}

inline bool is_valid_digest(std::string_view s) {
    if (s.size() != DIGEST_HEX_LEN) return false;
    for (char c : s) {
        if (!is_lower_hex(c)) return false;
    }
    return true;
}

inline std::string normalize_ascii_lower(std::string_view raw) {
    while (!raw.empty() && static_cast<unsigned char>(raw.front()) <= ' ') raw.remove_prefix(1);
    while (!raw.empty() && static_cast<unsigned char>(raw.back()) <= ' ') raw.remove_suffix(1);
    std::string out;
    out.reserve(raw.size());
    for (char c : raw) {
        const unsigned char uc = static_cast<unsigned char>(c);
        if (uc >= 'A' && uc <= 'Z') out.push_back(static_cast<char>(uc + 32));
        else if (uc > 0x20 && uc < 0x7f) out.push_back(c);
        else return std::string();
    }
    return out;
}

inline std::string format_key_input(std::string_view endpoint_host, int endpoint_port,
                                    std::string_view account, int server_id) {
    if (server_id < 0 || server_id > 255) return std::string();
    if (endpoint_port <= 0 || endpoint_port > 65535) return std::string();
    const std::string host = normalize_ascii_lower(endpoint_host);
    const std::string acct = normalize_ascii_lower(account);
    if (host.empty() || acct.empty()) return std::string();
    std::string out;
    out.reserve(host.size() + acct.size() + 32);
    out.append("v1|");
    out.append(host);
    out.push_back(':');
    out.append(std::to_string(endpoint_port));
    out.push_back('|');
    out.append(acct);
    out.push_back('|');
    out.append(std::to_string(server_id));
    return out;
}

inline std::string sha256_hex(std::string_view input) {
    BCRYPT_ALG_HANDLE alg = nullptr;
    if (BCryptOpenAlgorithmProvider(&alg, BCRYPT_SHA256_ALGORITHM, nullptr, 0) < 0) return std::string();
    BCRYPT_HASH_HANDLE hash = nullptr;
    DWORD obj_len = 0, cb = 0;
    std::vector<UCHAR> obj;
    UCHAR digest[32]{};
    bool ok = false;
    if (BCryptGetProperty(alg, BCRYPT_OBJECT_LENGTH, reinterpret_cast<PUCHAR>(&obj_len), sizeof(obj_len), &cb, 0) >= 0 &&
        obj_len > 0 && obj_len <= 65536) {
        obj.resize(obj_len);
        if (BCryptCreateHash(alg, &hash, obj.data(), obj_len, nullptr, 0, 0) >= 0) {
            if (BCryptHashData(hash, reinterpret_cast<PUCHAR>(const_cast<char*>(input.data())),
                               static_cast<ULONG>(input.size()), 0) >= 0 &&
                BCryptFinishHash(hash, digest, sizeof(digest), 0) >= 0) {
                ok = true;
            }
            BCryptDestroyHash(hash);
        }
    }
    BCryptCloseAlgorithmProvider(alg, 0);
    if (!ok) return std::string();
    static constexpr char HEX[] = "0123456789abcdef";
    std::string hex;
    hex.resize(DIGEST_HEX_LEN);
    for (size_t i = 0; i < 32; ++i) {
        hex[i * 2]     = HEX[(digest[i] >> 4) & 0xf];
        hex[i * 2 + 1] = HEX[digest[i] & 0xf];
    }
    return hex;
}

inline std::vector<std::string> parse_config(const char* data, size_t len) {
    std::vector<std::string> out;
    if (!data || !len) return out;
    size_t i = 0;
    bool version_ok = false;
    while (i < len && out.size() < MAX_ENTRIES) {
        while (i < len && (data[i] == ' ' || data[i] == '\t' || data[i] == '\r' || data[i] == '\n')) ++i;
        const size_t start = i;
        while (i < len && data[i] != '\r' && data[i] != '\n') ++i;
        std::string_view line(data + start, i - start);
        while (!line.empty() && (line.back() == ' ' || line.back() == '\t')) line.remove_suffix(1);
        if (line.empty() || line.front() == '#') continue;
        if (line == "v=1") { version_ok = true; continue; }
        if (!version_ok) continue;
        if (line.size() == DIGEST_HEX_LEN + 2 && line.substr(DIGEST_HEX_LEN) == "=1") {
            std::string_view dig = line.substr(0, DIGEST_HEX_LEN);
            if (is_valid_digest(dig) && std::find(out.begin(), out.end(), dig) == out.end()) {
                out.emplace_back(dig);
            }
        }
    }
    return out;
}

inline std::string format_config(const std::vector<std::string>& digests) {
    std::string out = "v=1\n";
    const size_t start = digests.size() > MAX_ENTRIES ? digests.size() - MAX_ENTRIES : 0;
    for (size_t i = start; i < digests.size(); ++i) {
        if (!is_valid_digest(digests[i])) continue;
        out.append(digests[i]);
        out.append("=1\n");
    }
    return out;
}

inline bool contains_digest(const std::vector<std::string>& digests, std::string_view dig) {
    if (!is_valid_digest(dig)) return false;
    for (const auto& entry : digests) {
        if (entry == dig) return true;
    }
    return false;
}

inline void append_digest(std::vector<std::string>& digests, std::string_view dig) {
    if (!is_valid_digest(dig) || contains_digest(digests, dig)) return;
    while (digests.size() >= MAX_ENTRIES) digests.erase(digests.begin());
    digests.emplace_back(dig);
}

inline bool confirm_text_matches(const wchar_t* entered, const wchar_t* required) {
    if (!entered || !required || !*entered || !*required) return false;
    return _wcsicmp(entered, required) == 0;
}

}  // namespace logic

#ifndef MIXED_RACE_ACK_LOGIC_ONLY

namespace detail {

using OpenMsgBoxFn = int (*)(Ptr mgr, int flags, const wchar_t* title, const wchar_t* body,
                             Ptr arg5, Ptr arg6, int cmd_ok, uintptr_t arg8, int arg9,
                             const wchar_t* confirm_word, uintptr_t arg11);
using MsgBoxOnShowFn = void (*)(Ptr self, int shown_flag);
using MsgBoxOnCmdFn  = int (*)(Ptr self, Ptr event);

struct PendingState {
    bool active = false;
    int slot = -1;
    Ptr dlg = nullptr;
    std::string digest;
};

PendingState g_pending{};
std::vector<std::string> g_digests;
bool g_loaded = false;
bool g_installed = false;
bool g_vtable_hooked = false;
MsgBoxOnShowFn g_orig_on_show = nullptr;
MsgBoxOnCmdFn  g_orig_on_cmd  = nullptr;

inline void set_err(uintptr_t code) {
    AetherfallMixedRaceAckDiagnostics[7] = code;
}

inline void load_once() {
    if (g_loaded) return;
    g_loaded = true;
    char buf[8192]{};
    DWORD got = 0;
    if (read_mod_file(logic::CONFIG_FILE, buf, got) && got > 0) {
        g_digests = logic::parse_config(buf, size_t(got));
    }
}

inline bool persist_digest(const std::string& digest) {
    load_once();
    if (!logic::is_valid_digest(digest)) return false;
    if (logic::contains_digest(g_digests, digest)) return true;
    logic::append_digest(g_digests, digest);
    const std::string serialized = logic::format_config(g_digests);
    if (!save_file(logic::CONFIG_FILE, serialized.data(), serialized.size())) {
        set_err(5);
        return false;
    }
    ++AetherfallMixedRaceAckDiagnostics[6];
    return true;
}

inline bool read_msvc_string_a(Ptr addr, std::string& out) {
    // MSVCP80 std::string (0x28 bytes): +0x08 buf/ptr, +0x18 len, +0x20 cap.
    out.clear();
    if (!readable(addr, 0x28)) return false;
    const auto* base = static_cast<const unsigned char*>(addr);
    const size_t len = *reinterpret_cast<const size_t*>(base + 0x18);
    const size_t cap = *reinterpret_cast<const size_t*>(base + 0x20);
    if (len == 0 || len > 128 || cap < len || cap > 4096) return false;
    const char* ptr = (cap >= 16) ? *reinterpret_cast<const char* const*>(base + 0x08)
                                  : reinterpret_cast<const char*>(base + 0x08);
    if (!ptr || !readable(ptr, len)) return false;
    out.assign(ptr, len);
    return true;
}

inline bool read_msvc_string_w(Ptr addr, std::wstring& out) {
    // MSVCP80 std::wstring (0x28 bytes): +0x08 buf/ptr, +0x18 len, +0x20 cap.
    out.clear();
    if (!readable(addr, 0x28)) return false;
    const auto* base = static_cast<const unsigned char*>(addr);
    const size_t len = *reinterpret_cast<const size_t*>(base + 0x18);
    const size_t cap = *reinterpret_cast<const size_t*>(base + 0x20);
    if (len == 0 || len > 64 || cap < len || cap > 4096) return false;
    const wchar_t* ptr = (cap >= 8) ? *reinterpret_cast<const wchar_t* const*>(base + 0x08)
                                    : reinterpret_cast<const wchar_t*>(base + 0x08);
    if (!ptr || !readable(ptr, (len + 1) * sizeof(wchar_t))) return false;
    out.assign(ptr, len);
    return true;
}

inline int read_server_id() {
    auto* g = game();
    if (!g || !readable(g + logic::RVA_SERVER_ID, sizeof(int))) return -1;
    const int raw = global<int>(logic::RVA_SERVER_ID);
    return raw == -1 ? -1 : (raw & 0xff);
}

inline bool read_account_name(std::string& out) {
    out.clear();
    auto* g = game();
    if (!g || !readable(g + logic::RVA_ACCOUNT_NAME, 65)) return false;
    const char* src = reinterpret_cast<const char*>(g + logic::RVA_ACCOUNT_NAME);
    const size_t len = strnlen(src, 64);
    if (len == 0 || len >= 64) return false;
    out.assign(src, len);
    return true;
}

inline bool read_auth_endpoint(std::string& out_host, int& out_port) {
    out_host.clear();
    out_port = 0;
    auto* g = game();
    if (!g || !readable(g + logic::RVA_SERVER_VEC_BEGIN, sizeof(Ptr) * 2)) return false;
    const auto* begin = global<const Ptr*>(logic::RVA_SERVER_VEC_BEGIN);
    const auto* end   = global<const Ptr*>(logic::RVA_SERVER_VEC_END);
    if (!begin || !end || end <= begin) return false;
    const size_t count = static_cast<size_t>(end - begin);
    if (count > 256 || !readable(begin, count * sizeof(Ptr))) return false;
    for (size_t i = 0; i < count; ++i) {
        Ptr entry = begin[i];
        if (!entry || !readable(entry, 0x78)) continue;
        if (field<int>(entry, 0) != 0) continue;
        const int port = field<int>(entry, 0x40);
        std::string host;
        if (port > 0 && port <= 65535 && read_msvc_string_a(static_cast<unsigned char*>(entry) + 0x50, host)) {
            out_host = std::move(host);
            out_port = port;
            return true;
        }
    }
    return false;
}

inline bool compute_current_digest(std::string& out_digest) {
    out_digest.clear();
    const int server_id = read_server_id();
    std::string account;
    if (server_id < 0 || !read_account_name(account)) {
        set_err(1);
        return false;
    }
    std::string host;
    int port = 0;
    if (!read_auth_endpoint(host, port)) {
        set_err(2);
        return false;
    }
    const std::string key_input = logic::format_key_input(host, port, account, server_id);
    if (key_input.empty()) {
        set_err(1);
        return false;
    }
    out_digest = logic::sha256_hex(key_input);
    if (!logic::is_valid_digest(out_digest)) {
        set_err(3);
        return false;
    }
    return true;
}

inline bool check_bytes(size_t rva, const unsigned char* expected, size_t n) {
    auto* g = game();
    return g && readable(g + rva, n) && std::memcmp(g + rva, expected, n) == 0;
}

inline void clear_pending() {
    g_pending = PendingState{};
}

inline bool patch_ptr_slot(void** slot, void* expected, void* replacement) {
    if (!slot || !readable(slot, sizeof(void*)) || *slot != expected) return false;
    DWORD old_prot = 0;
    if (!VirtualProtect(slot, sizeof(void*), PAGE_READWRITE, &old_prot)) return false;
    *slot = replacement;
    DWORD unused = 0;
    VirtualProtect(slot, sizeof(void*), old_prot, &unused);
    return true;
}

inline void hook_msgbox_on_show(Ptr self, int shown_flag) {
    if (shown_flag == 0 && g_pending.active && self == g_pending.dlg) {
        clear_pending();
    }
    g_orig_on_show(self, shown_flag);
}

inline int hook_msgbox_on_cmd(Ptr self, Ptr event) {
    if (!g_pending.active || self != g_pending.dlg || !event || !readable(event, sizeof(Ptr))) {
        return g_orig_on_cmd(self, event);
    }

    Ptr sender = *static_cast<Ptr*>(event);
    const bool is_pushbutton_cmd = sender && readable(sender, logic::OFF_SENDER_EVENT_TYPE + sizeof(int)) &&
        field<int>(sender, logic::OFF_SENDER_EVENT_TYPE) == 0 &&
        readable(self, logic::OFF_MSGBOX_AUX_BTN + sizeof(Ptr)) &&
        sender != field<Ptr>(self, logic::OFF_MSGBOX_AUX_BTN);
    bool is_ok_confirm = false;
    if (is_pushbutton_cmd && readable(sender, sizeof(Ptr)) &&
        sender == field<Ptr>(self, logic::OFF_MSGBOX_BTN_OK) &&
        field<int>(self, logic::OFF_MSGBOX_CMD_OK) == logic::CMD_MIXED_RACE_OK) {
        const char* name = method<const char* (*)(Ptr)>(sender, 0xa8)(sender);
        const int btn_flags = method<int (*)(Ptr)>(sender, 0xb8)(sender);
        if (name && readable(name, 3) && std::strcmp(name, "ok") == 0 && (btn_flags & 2) != 0) {
            if ((field<uint32_t>(self, logic::OFF_MSGBOX_FLAGS) & logic::MSGBOX_FLAG_CONFIRM) != 0) {
                Ptr edit = field<Ptr>(self, logic::OFF_MSGBOX_EDITBOX);
                std::wstring required;
                if (edit && readable(edit, sizeof(Ptr)) &&
                    read_msvc_string_w(static_cast<unsigned char*>(self) + logic::OFF_MSGBOX_CONFIRM, required)) {
                    const wchar_t* entered = method<const wchar_t* (*)(Ptr)>(edit, 0x298)(edit);
                    if (entered && readable(entered, sizeof(wchar_t)) &&
                        logic::confirm_text_matches(entered, required.c_str())) {
                        is_ok_confirm = true;
                    }
                }
            } else {
                is_ok_confirm = true;
            }
        }
    }

    if (!is_ok_confirm) {
        // Only pushbutton commands (event_type == 0, non-aux button) close the dialog; ignore
        // editbox/checkbox notifications (event_type == 1) and aux button ([self+0x618]) clicks.
        if (is_pushbutton_cmd && readable(sender, sizeof(Ptr))) {
            const char* name = method<const char* (*)(Ptr)>(sender, 0xa8)(sender);
            if (name && readable(name, 1) && std::strcmp(name, "ok") != 0) {
                clear_pending();
            }
        }
        return g_orig_on_cmd(self, event);
    }

    // Move pending digest off global state before original OnCommand can re-enter OnShow(0).
    std::string digest_to_save = std::move(g_pending.digest);
    clear_pending();
    const int rc = g_orig_on_cmd(self, event);
    const bool closed = !shown(self) || field<uint8_t>(self, logic::OFF_MSGBOX_CLOSED) != 0;
    if (closed && !digest_to_save.empty()) {
        ++AetherfallMixedRaceAckDiagnostics[5];
        persist_digest(digest_to_save);
    }
    return rc;
}

inline bool ensure_vtable_hooked() {
    if (g_vtable_hooked) return true;
    auto* g = game();
    if (!g) return false;
    auto** show_slot = reinterpret_cast<void**>(g + logic::RVA_MSGBOX_VTABLE + logic::VTBL_ON_SHOW_OFF);
    auto** cmd_slot  = reinterpret_cast<void**>(g + logic::RVA_MSGBOX_VTABLE + logic::VTBL_ON_CMD_OFF);
    void* exp_show = g + logic::RVA_MSGBOX_ON_SHOW;
    void* exp_cmd  = g + logic::RVA_MSGBOX_ON_CMD;
    if (!readable(show_slot, sizeof(void*)) || !readable(cmd_slot, sizeof(void*)) ||
        *show_slot != exp_show || *cmd_slot != exp_cmd) {
        set_err(4);
        return false;
    }
    g_orig_on_show = reinterpret_cast<MsgBoxOnShowFn>(exp_show);
    g_orig_on_cmd  = reinterpret_cast<MsgBoxOnCmdFn>(exp_cmd);
    if (!patch_ptr_slot(show_slot, exp_show, reinterpret_cast<void*>(&hook_msgbox_on_show))) {
        g_orig_on_show = nullptr;
        g_orig_on_cmd  = nullptr;
        set_err(4);
        return false;
    }
    if (!patch_ptr_slot(cmd_slot, exp_cmd, reinterpret_cast<void*>(&hook_msgbox_on_cmd))) {
        patch_ptr_slot(show_slot, reinterpret_cast<void*>(&hook_msgbox_on_show), exp_show);
        g_orig_on_show = nullptr;
        g_orig_on_cmd  = nullptr;
        set_err(4);
        return false;
    }
    g_vtable_hooked = true;
    return true;
}

inline int hook_open_mixed_race_notice(Ptr mgr, int flags, const wchar_t* title, const wchar_t* body,
                                       Ptr arg5, Ptr arg6, int cmd_ok, uintptr_t arg8, int arg9,
                                       const wchar_t* confirm_word, uintptr_t arg11) {
    ++AetherfallMixedRaceAckDiagnostics[1];
    load_once();

    std::string digest;
    const bool have_key = compute_current_digest(digest);
    if (have_key) {
        ++AetherfallMixedRaceAckDiagnostics[2];
        if (logic::contains_digest(g_digests, digest)) {
            ++AetherfallMixedRaceAckDiagnostics[3];
            clear_pending();
            return -1;
        }
    }

    auto orig = native<OpenMsgBoxFn>(logic::RVA_MSGBOX_FACTORY);
    const int slot = orig(mgr, flags, title, body, arg5, arg6, cmd_ok, arg8, arg9, confirm_word, arg11);
    ++AetherfallMixedRaceAckDiagnostics[4];
    if (have_key && slot >= logic::SLOT_MSGBOX_FIRST && slot <= logic::SLOT_MSGBOX_LAST) {
        Ptr dlg = global<Ptr>(logic::RVA_DIALOGS + size_t(slot) * sizeof(Ptr));
        if (dlg && readable(dlg, sizeof(Ptr)) &&
            *static_cast<void***>(dlg) == reinterpret_cast<void**>(game() + logic::RVA_MSGBOX_VTABLE) &&
            ensure_vtable_hooked()) {
            g_pending.active = true;
            g_pending.slot = slot;
            g_pending.dlg = dlg;
            g_pending.digest = std::move(digest);
        }
    }
    return slot;
}

}  // namespace detail

inline bool install() {
    if (detail::g_installed) return true;
    auto* g = game();
    if (!g) return false;

    auto* site = g + logic::RVA_CALL_SITE;
    if (!camera_turn_fix::check_call(site, logic::RVA_CALL_SITE, logic::RVA_MSGBOX_FACTORY) ||
        !detail::check_bytes(logic::RVA_SERVER_ID_CHECK, logic::SIG_SERVER_ID_CHECK.data(), logic::SIG_SERVER_ID_CHECK.size()) ||
        !detail::check_bytes(logic::RVA_CALL_CTX, logic::SIG_CALL_CTX.data(), logic::SIG_CALL_CTX.size()) ||
        !detail::check_bytes(logic::RVA_MSGBOX_FACTORY, logic::SIG_FACTORY_ENTRY.data(), logic::SIG_FACTORY_ENTRY.size()) ||
        !detail::check_bytes(logic::RVA_MSGBOX_ON_CMD, logic::SIG_ON_COMMAND.data(), logic::SIG_ON_COMMAND.size()) ||
        !detail::check_bytes(logic::RVA_MSGBOX_ON_SHOW, logic::SIG_ON_SHOW.data(), logic::SIG_ON_SHOW.size()) ||
        !detail::check_bytes(0x635c0, logic::SIG_ACCOUNT_SET.data(), logic::SIG_ACCOUNT_SET.size())) {
        AetherfallMixedRaceAckDiagnostics[0] = 2;
        return false;
    }

    // Validate UIMsgBox vtable slots are intact before installing the call-site relay.
    auto** show_slot = reinterpret_cast<void**>(g + logic::RVA_MSGBOX_VTABLE + logic::VTBL_ON_SHOW_OFF);
    auto** cmd_slot  = reinterpret_cast<void**>(g + logic::RVA_MSGBOX_VTABLE + logic::VTBL_ON_CMD_OFF);
    if (!readable(show_slot, sizeof(void*)) || !readable(cmd_slot, sizeof(void*)) ||
        *show_slot != g + logic::RVA_MSGBOX_ON_SHOW || *cmd_slot != g + logic::RVA_MSGBOX_ON_CMD) {
        AetherfallMixedRaceAckDiagnostics[0] = 2;
        return false;
    }

    unsigned char* slot = camera_turn_fix::alloc_near();
    if (!slot) {
        AetherfallMixedRaceAckDiagnostics[0] = 3;
        return false;
    }
    camera_turn_fix::emit_relay(slot, reinterpret_cast<const void*>(&detail::hook_open_mixed_race_notice));
    DWORD prior = 0, old = 0, unused = 0;
    if (!VirtualProtect(slot, 0x10000, PAGE_EXECUTE_READ, &prior)) {
        VirtualFree(slot, 0, MEM_RELEASE);
        AetherfallMixedRaceAckDiagnostics[0] = 3;
        return false;
    }
    FlushInstructionCache(GetCurrentProcess(), slot, 0x20);
    if (!VirtualProtect(site, 5, PAGE_EXECUTE_READWRITE, &old)) {
        VirtualFree(slot, 0, MEM_RELEASE);
        AetherfallMixedRaceAckDiagnostics[0] = 3;
        return false;
    }
    const intptr_t delta = reinterpret_cast<intptr_t>(slot) - (reinterpret_cast<intptr_t>(site) + 5);
    if (delta < INT32_MIN || delta > INT32_MAX) {
        VirtualProtect(site, 5, old, &unused);
        VirtualFree(slot, 0, MEM_RELEASE);
        AetherfallMixedRaceAckDiagnostics[0] = 3;
        return false;
    }
    const int32_t disp = static_cast<int32_t>(delta);
    site[0] = 0xe8;
    std::memcpy(site + 1, &disp, sizeof(disp));
    VirtualProtect(site, 5, old, &unused);
    FlushInstructionCache(GetCurrentProcess(), site, 5);

    detail::g_installed = true;
    AetherfallMixedRaceAckDiagnostics[0] = 1;
    return true;
}

#endif  // MIXED_RACE_ACK_LOGIC_ONLY

}  // namespace mixed_race_ack
