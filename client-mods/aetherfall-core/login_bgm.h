// Redirects Game.dll's main login / character-select BGM table slots from the
// 4.8 vocal track ("Login_BGM-main.ogg" inside 336 MB Sounds/music/Pak_001.pak)
// to the restored original 1.x Aion Title Screen Theme ("aetherfall_login_bgm.ogg"
// placed loosely under Sounds/music/aetherfall_login_bgm.ogg) — zero Game.dll
// disk edits per ADR-0001 and zero 336 MB Pak_001.pak repack churn.
//
// Runtime chain verified in Game.dll (ImageBase 0x10000000):
//   - Game.dll + 0x25440..0x256f0 indexes static pointer table 0xea94b0
//     (28 pairs of const char*):
//       * 0x25512: lea r9, [rip + 0xe83f97] -> 0xea94b0 (table base)
//       * 0x25529: lea r9, [rip + 0xbef510] -> 0xc14a40 ("Sounds/Music/")
//     Builds "Sounds/Music/" + table[slot], checks optional L10N/<lang>/ override,
//     and loads via ISoundSystem::LoadSound (CryPak reads loose files on disk
//     when not present in any PAK, across all client languages).
//   - 22 table entries point to 0xc10428 ("Login_BGM-main.ogg"):
//       * Span A: 0xea94e0..0xea9568 (18 pointers, slots 3..11 [0..1])
//       * Span B: 0xea9640..0xea9658 ( 4 pointers, slots 25..26 [0..1])
//   - Race-specific creation tracks (0xea9580/88/a0/a8 Login_BGM-light/dark.ogg)
//     and Death BGM tracks (0xea9620..0xea9638) remain untouched.
//   - Safety fallback: if <client>\Sounds\music\aetherfall_login_bgm.ogg is not
//     present on disk, no pointers are modified and stock Login_BGM-main.ogg plays.
#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <cstring>

#ifndef LOGIN_BGM_LOGIC_ONLY
// Read-only telemetry:
//   [0] state (0=idle, 1=installed, 2=audio_file_missing_fallback, 3=guard_mismatch)
//   [1] redirected table pointer slots (22 when installed)
//   [2] verified table RVA (0xea94b0)
//   [3] on-disk aetherfall_login_bgm.ogg byte size
extern "C" __declspec(dllexport) volatile uintptr_t AetherfallLoginBgmDiagnostics[4] = {0, 0, 0, 0};
#endif

namespace login_bgm {

namespace logic {

constexpr size_t RVA_BGM_LOAD_LEA_TABLE  = 0x25512;
constexpr size_t RVA_BGM_LOAD_LEA_PREFIX = 0x25529;
constexpr size_t RVA_LOGIN_BGM_MAIN_STR  = 0xc10428;
constexpr size_t RVA_LOGIN_BGM_LIGHT_STR = 0xc10410;
constexpr size_t RVA_LOGIN_BGM_DARK_STR  = 0xc103f8;
constexpr size_t RVA_SOUNDS_MUSIC_PREFIX = 0xc14a40;
constexpr size_t RVA_LOGIN_BGM_TABLE     = 0xea94b0;

constexpr size_t RVA_SPAN_A_START = 0xea94e0;
constexpr size_t SPAN_A_COUNT     = 18;  // slots 3..11 [0..1]
constexpr size_t RVA_SPAN_B_START = 0xea9640;
constexpr size_t SPAN_B_COUNT     = 4;   // slots 25..26 [0..1]
constexpr size_t TOTAL_SLOTS      = SPAN_A_COUNT + SPAN_B_COUNT;

constexpr char STOCK_LOGIN_BGM[]     = "Login_BGM-main.ogg";
constexpr char SOUNDS_MUSIC_PREFIX[] = "Sounds/Music/";
constexpr char CUSTOM_LOGIN_BGM[]    = "aetherfall_login_bgm.ogg";

constexpr std::array<unsigned char, 7> SIG_LEA_TABLE = {
    0x4c, 0x8d, 0x0d, 0x97, 0x3f, 0xe8, 0x00,  // lea r9, [rip + 0xe83f97] -> 0xea94b0
};
constexpr std::array<unsigned char, 7> SIG_LEA_PREFIX = {
    0x4c, 0x8d, 0x0d, 0x10, 0xf5, 0xbe, 0x00,  // lea r9, [rip + 0xbef510] -> 0xc14a40
};

}  // namespace logic

#ifndef LOGIN_BGM_LOGIC_ONLY

inline bool resolve_custom_bgm_size(unsigned char* g, uintptr_t& out_size) {
    out_size = 0;
    std::wstring folder(32768, L'\0');
    const DWORD got = GetModuleFileNameW(reinterpret_cast<HMODULE>(g), folder.data(), DWORD(folder.size()));
    if (!got || got >= folder.size()) return false;
    folder.resize(got);
    for (int up = 0; up < 2; ++up) {
        const size_t cut = folder.find_last_of(L"\\/");
        if (cut == std::wstring::npos) return false;
        folder.resize(cut);  // <client>\bin64\Game.dll -> <client>
    }
    const std::wstring ogg_path = win32_long_path(folder + L"\\Sounds\\music\\aetherfall_login_bgm.ogg");
    WIN32_FILE_ATTRIBUTE_DATA info{};
    if (!GetFileAttributesExW(ogg_path.c_str(), GetFileExInfoStandard, &info)) return false;
    if (info.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) return false;
    const uint64_t bytes = (uint64_t(info.nFileSizeHigh) << 32) | uint64_t(info.nFileSizeLow);
    if (bytes < 1024) return false;
    out_size = static_cast<uintptr_t>(bytes);
    return true;
}

inline bool verify_span(unsigned char* g, size_t span_rva, size_t count, const char* expected_stock) {
    auto* slots = reinterpret_cast<const char**>(g + span_rva);
    if (!readable(slots, count * sizeof(const char*))) return false;
    for (size_t i = 0; i < count; ++i) {
        if (slots[i] != expected_stock && slots[i] != logic::CUSTOM_LOGIN_BGM) return false;
    }
    return true;
}

inline bool patch_span(unsigned char* g, size_t span_rva, size_t count) {
    auto* slots = reinterpret_cast<const char**>(g + span_rva);
    DWORD old = 0;
    if (!VirtualProtect(slots, count * sizeof(const char*), PAGE_READWRITE, &old)) return false;
    for (size_t i = 0; i < count; ++i) {
        slots[i] = logic::CUSTOM_LOGIN_BGM;
    }
    DWORD unused = 0;
    VirtualProtect(slots, count * sizeof(const char*), old, &unused);
    return true;
}

inline bool install(unsigned char* g) {
    if (!g) return false;
    AetherfallLoginBgmDiagnostics[2] = logic::RVA_LOGIN_BGM_TABLE;

    uintptr_t file_bytes = 0;
    if (!resolve_custom_bgm_size(g, file_bytes)) {
        AetherfallLoginBgmDiagnostics[0] = 2;
        return false;
    }
    AetherfallLoginBgmDiagnostics[3] = file_bytes;

    // Guard code anchors, string constants, and every target table slot before writing.
    if (!readable(g + logic::RVA_BGM_LOAD_LEA_TABLE, logic::SIG_LEA_TABLE.size()) ||
        std::memcmp(g + logic::RVA_BGM_LOAD_LEA_TABLE, logic::SIG_LEA_TABLE.data(), logic::SIG_LEA_TABLE.size()) != 0) {
        AetherfallLoginBgmDiagnostics[0] = 3;
        return false;
    }
    if (!readable(g + logic::RVA_BGM_LOAD_LEA_PREFIX, logic::SIG_LEA_PREFIX.size()) ||
        std::memcmp(g + logic::RVA_BGM_LOAD_LEA_PREFIX, logic::SIG_LEA_PREFIX.data(), logic::SIG_LEA_PREFIX.size()) != 0) {
        AetherfallLoginBgmDiagnostics[0] = 3;
        return false;
    }
    const char* stock_str = reinterpret_cast<const char*>(g + logic::RVA_LOGIN_BGM_MAIN_STR);
    if (!readable(stock_str, sizeof(logic::STOCK_LOGIN_BGM)) ||
        std::memcmp(stock_str, logic::STOCK_LOGIN_BGM, sizeof(logic::STOCK_LOGIN_BGM)) != 0) {
        AetherfallLoginBgmDiagnostics[0] = 3;
        return false;
    }
    const char* prefix_str = reinterpret_cast<const char*>(g + logic::RVA_SOUNDS_MUSIC_PREFIX);
    if (!readable(prefix_str, sizeof(logic::SOUNDS_MUSIC_PREFIX)) ||
        std::memcmp(prefix_str, logic::SOUNDS_MUSIC_PREFIX, sizeof(logic::SOUNDS_MUSIC_PREFIX)) != 0) {
        AetherfallLoginBgmDiagnostics[0] = 3;
        return false;
    }
    if (!verify_span(g, logic::RVA_SPAN_A_START, logic::SPAN_A_COUNT, stock_str) ||
        !verify_span(g, logic::RVA_SPAN_B_START, logic::SPAN_B_COUNT, stock_str)) {
        AetherfallLoginBgmDiagnostics[0] = 3;
        return false;
    }

    if (!patch_span(g, logic::RVA_SPAN_A_START, logic::SPAN_A_COUNT)) {
        AetherfallLoginBgmDiagnostics[0] = 3;
        return false;
    }
    if (!patch_span(g, logic::RVA_SPAN_B_START, logic::SPAN_B_COUNT)) {
        // Roll back Span A so table never stays half-patched.
        auto* span_a = reinterpret_cast<const char**>(g + logic::RVA_SPAN_A_START);
        DWORD old = 0;
        if (VirtualProtect(span_a, logic::SPAN_A_COUNT * sizeof(const char*), PAGE_READWRITE, &old)) {
            for (size_t i = 0; i < logic::SPAN_A_COUNT; ++i) span_a[i] = stock_str;
            DWORD unused = 0;
            VirtualProtect(span_a, logic::SPAN_A_COUNT * sizeof(const char*), old, &unused);
        }
        AetherfallLoginBgmDiagnostics[0] = 3;
        return false;
    }

    AetherfallLoginBgmDiagnostics[1] = logic::TOTAL_SLOTS;
    AetherfallLoginBgmDiagnostics[0] = 1;
    return true;
}

#endif  // LOGIN_BGM_LOGIC_ONLY

}  // namespace login_bgm
