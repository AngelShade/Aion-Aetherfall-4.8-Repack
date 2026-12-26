// In-process CrySystem.dll fullscreen resolution clamp guard for Aion 4.8 NA x64.
// CrySystem.dll + 0x4ff30 builds the SystemOptionGraphics.cfg CVar bounds table:
//   - 0x50800: FULLSCREEN_WIDTH  / r_FullScreenWidth  [800, 2560]  (0x320 .. 0xa00)
//   - 0x50840: FULLSCREEN_HEIGHT / r_FullScreenHeight [600, 1920]  (0x258 .. 0x780)
// On save (0x4fc43), CrySystem skips clamping keys containing "FULLSCREEN", so
// ultrawide/4K+ values (e.g. 3440x1440, 3840x2160, 5120x1440) write to disk intact.
// On load (0x57277 -> 0x4fb60 -> 0x4fe2c..0x4fec1), CrySystem clamps both back down
// to 2560x1920, and XRenderD3D9.dll + 0xf58b5 copies them over r_Width/r_Height for
// both Fullscreen and Fullscreen Windowed modes (FULLSCREEN = "1").
//
// Scope:
//   - Registered from AionRememberLogin.dll (statically imported by aion.bin, ahead
//     of dynamic crysystem.dll load) via LdrRegisterDllNotification, plus an
//     immediate check if crysystem.dll is already mapped.
//   - Touches ONLY the sibling crysystem.dll in the same bin64 directory, strictly
//     in memory (zero on-disk edits to protected bin64/crysystem.dll).
//   - Verifies both unique 22-byte instruction sequences before patching either
//     upper bound immediate from 2560/1920 to 16384 (0x4000).
//   - Set AETHERFALL_DISABLE_CRYSYSTEM_RES_GUARD=1 to bypass for diagnostics.
#pragma once

#include <windows.h>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <cwchar>
#include <string_view>

namespace crysystem_res_guard {

constexpr size_t RVA_WIDTH_BOUNDS  = 0x50800u;
constexpr size_t RVA_HEIGHT_BOUNDS = 0x50840u;
constexpr size_t BOUNDS_PATCH_LEN  = 22u;
constexpr size_t MAX_DIM_OFFSET    = 18u;
constexpr size_t PATCH_SPAN_BYTES  = (RVA_HEIGHT_BOUNDS - RVA_WIDTH_BOUNDS) + BOUNDS_PATCH_LEN;
constexpr size_t MIN_IMAGE_SIZE    = RVA_HEIGHT_BOUNDS + BOUNDS_PATCH_LEN;
constexpr uint32_t LIFTED_MAX_DIM  = 16384u;  // 0x4000: covers 4K, 5K, 8K, super-ultrawide, multi-monitor

// mov dword ptr [rsp + 0xdd8], 0x320 (800) ; mov dword ptr [rsp + 0xddc], 0xa00 (2560)
constexpr unsigned char EXPECTED_WIDTH_STOCK[BOUNDS_PATCH_LEN] = {
    0xc7, 0x84, 0x24, 0xd8, 0x0d, 0x00, 0x00, 0x20, 0x03, 0x00, 0x00,
    0xc7, 0x84, 0x24, 0xdc, 0x0d, 0x00, 0x00, 0x00, 0x0a, 0x00, 0x00
};
constexpr unsigned char EXPECTED_WIDTH_PATCHED[BOUNDS_PATCH_LEN] = {
    0xc7, 0x84, 0x24, 0xd8, 0x0d, 0x00, 0x00, 0x20, 0x03, 0x00, 0x00,
    0xc7, 0x84, 0x24, 0xdc, 0x0d, 0x00, 0x00, 0x00, 0x40, 0x00, 0x00
};

// mov dword ptr [rsp + 0xe30], 0x258 (600) ; mov dword ptr [rsp + 0xe34], 0x780 (1920)
constexpr unsigned char EXPECTED_HEIGHT_STOCK[BOUNDS_PATCH_LEN] = {
    0xc7, 0x84, 0x24, 0x30, 0x0e, 0x00, 0x00, 0x58, 0x02, 0x00, 0x00,
    0xc7, 0x84, 0x24, 0x34, 0x0e, 0x00, 0x00, 0x80, 0x07, 0x00, 0x00
};
constexpr unsigned char EXPECTED_HEIGHT_PATCHED[BOUNDS_PATCH_LEN] = {
    0xc7, 0x84, 0x24, 0x30, 0x0e, 0x00, 0x00, 0x58, 0x02, 0x00, 0x00,
    0xc7, 0x84, 0x24, 0x34, 0x0e, 0x00, 0x00, 0x00, 0x40, 0x00, 0x00
};

enum class PatchResult : int {
    Mismatch       = 0,
    Patched        = 1,
    AlreadyPatched = 2,
    InvalidHeader  = 3
};

inline std::wstring_view strip_extended_prefix(std::wstring_view path) {
    if (path.size() >= 4 && path[0] == L'\\' && path[1] == L'\\' && path[2] == L'?' && path[3] == L'\\') {
        path.remove_prefix(4);
    }
    return path;
}

inline bool iequals_ascii_path(std::wstring_view a, std::wstring_view b) {
    return a.size() == b.size() && (a.empty() || _wcsnicmp(a.data(), b.data(), a.size()) == 0);
}

inline bool is_sibling_crysystem_path(std::wstring_view full_path, std::wstring_view self_dir) {
    full_path = strip_extended_prefix(full_path);
    self_dir = strip_extended_prefix(self_dir);
    while (!self_dir.empty() && (self_dir.back() == L'\\' || self_dir.back() == L'/')) {
        self_dir.remove_suffix(1);
    }
    constexpr std::wstring_view kDll = L"crysystem.dll";
    if (self_dir.empty() || full_path.size() != self_dir.size() + 1 + kDll.size()) {
        return false;
    }
    if (!iequals_ascii_path(full_path.substr(0, self_dir.size()), self_dir)) {
        return false;
    }
    const wchar_t sep = full_path[self_dir.size()];
    if (sep != L'\\' && sep != L'/') {
        return false;
    }
    return iequals_ascii_path(full_path.substr(self_dir.size() + 1), kDll);
}

inline PatchResult patch_bytes_in_place(unsigned char* base, size_t image_size, bool change_protection) {
    if (!base || image_size < MIN_IMAGE_SIZE) {
        return PatchResult::InvalidHeader;
    }
    unsigned char* w = base + RVA_WIDTH_BOUNDS;
    unsigned char* h = base + RVA_HEIGHT_BOUNDS;
    const bool w_done = std::memcmp(w, EXPECTED_WIDTH_PATCHED, BOUNDS_PATCH_LEN) == 0;
    const bool h_done = std::memcmp(h, EXPECTED_HEIGHT_PATCHED, BOUNDS_PATCH_LEN) == 0;
    if (w_done && h_done) {
        return PatchResult::AlreadyPatched;
    }
    const bool w_stock = std::memcmp(w, EXPECTED_WIDTH_STOCK, BOUNDS_PATCH_LEN) == 0;
    const bool h_stock = std::memcmp(h, EXPECTED_HEIGHT_STOCK, BOUNDS_PATCH_LEN) == 0;
    if (!w_stock || !h_stock) {
        return PatchResult::Mismatch;
    }
    DWORD old_prot = 0;
    if (change_protection && !VirtualProtect(w, PATCH_SPAN_BYTES, PAGE_EXECUTE_READWRITE, &old_prot)) {
        return PatchResult::Mismatch;
    }
    const uint32_t lifted = LIFTED_MAX_DIM;
    std::memcpy(w + MAX_DIM_OFFSET, &lifted, sizeof(lifted));
    std::memcpy(h + MAX_DIM_OFFSET, &lifted, sizeof(lifted));
    if (change_protection) {
        DWORD ignored = 0;
        VirtualProtect(w, PATCH_SPAN_BYTES, old_prot, &ignored);
        FlushInstructionCache(GetCurrentProcess(), w, PATCH_SPAN_BYTES);
    }
    return PatchResult::Patched;
}

inline PatchResult patch_mapped_pe(unsigned char* base, size_t backing_limit, bool change_protection) {
    if (!base || backing_limit < sizeof(IMAGE_DOS_HEADER)) {
        return PatchResult::InvalidHeader;
    }
    const auto* dos = reinterpret_cast<const IMAGE_DOS_HEADER*>(base);
    if (dos->e_magic != IMAGE_DOS_SIGNATURE || dos->e_lfanew <= 0 || dos->e_lfanew > 0x10000) {
        return PatchResult::InvalidHeader;
    }
    const size_t nt_off = static_cast<size_t>(dos->e_lfanew);
    if (nt_off + sizeof(IMAGE_NT_HEADERS64) > backing_limit) {
        return PatchResult::InvalidHeader;
    }
    const auto* nt = reinterpret_cast<const IMAGE_NT_HEADERS64*>(base + nt_off);
    if (nt->Signature != IMAGE_NT_SIGNATURE || nt->OptionalHeader.Magic != IMAGE_NT_OPTIONAL_HDR64_MAGIC) {
        return PatchResult::InvalidHeader;
    }
    const size_t image_size = nt->OptionalHeader.SizeOfImage;
    const size_t safe_limit = image_size < backing_limit ? image_size : backing_limit;
    return patch_bytes_in_place(base, safe_limit, change_protection);
}

inline volatile LONG g_status = 0;  // 0=pending, 1=patched/already patched, -1=disabled, -2=mismatch/invalid

#ifndef REMEMBER_TEST

struct UnicodeString {
    USHORT Length;
    USHORT MaximumLength;
    PWSTR Buffer;
};

struct LdrDllLoadedData {
    ULONG Flags;
    const UnicodeString* FullDllName;
    const UnicodeString* BaseDllName;
    PVOID DllBase;
    ULONG SizeOfImage;
};

union LdrDllNotificationData {
    LdrDllLoadedData Loaded;
    LdrDllLoadedData Unloaded;
};

using PfnLdrDllNotification = VOID (CALLBACK*)(ULONG Reason, const LdrDllNotificationData* Data, PVOID Context);
using PfnLdrRegisterDllNotification = LONG (NTAPI*)(ULONG Flags, PfnLdrDllNotification Fn, PVOID Context, PVOID* Cookie);

constexpr ULONG kLdrDllNotificationLoaded = 1;

inline PVOID g_ldr_cookie = nullptr;
inline wchar_t g_self_dir[32768]{};
inline size_t g_self_dir_len = 0;

inline void init_self_dir(HMODULE self) {
    DWORD n = GetModuleFileNameW(self, g_self_dir, static_cast<DWORD>(sizeof(g_self_dir) / sizeof(g_self_dir[0])));
    if (!n || n >= sizeof(g_self_dir) / sizeof(g_self_dir[0])) {
        g_self_dir_len = 0;
        return;
    }
    while (n > 0 && g_self_dir[n - 1] != L'\\' && g_self_dir[n - 1] != L'/') {
        --n;
    }
    while (n > 0 && (g_self_dir[n - 1] == L'\\' || g_self_dir[n - 1] == L'/')) {
        --n;
    }
    g_self_dir[n] = L'\0';
    g_self_dir_len = n;
}

inline bool try_patch_module(PVOID dll_base, size_t size_hint) {
    if (!dll_base) return false;
    const size_t limit = size_hint ? size_hint : static_cast<size_t>(0x10000000u);
    const PatchResult res = patch_mapped_pe(static_cast<unsigned char*>(dll_base), limit, true);
    if (res == PatchResult::Patched || res == PatchResult::AlreadyPatched) {
        InterlockedExchange(&g_status, 1);
        return true;
    }
    InterlockedExchange(&g_status, -2);
    return false;
}

inline VOID CALLBACK on_dll_notify(ULONG reason, const LdrDllNotificationData* data, PVOID) {
    if (reason != kLdrDllNotificationLoaded || !data || !data->Loaded.DllBase || !data->Loaded.BaseDllName) {
        return;
    }
    if (InterlockedCompareExchange(&g_status, 0, 0) == 1) {
        return;
    }
    const UnicodeString* bn = data->Loaded.BaseDllName;
    if (!bn->Buffer || bn->Length != 13 * sizeof(wchar_t)) {
        return;
    }
    if (_wcsnicmp(bn->Buffer, L"crysystem.dll", 13) != 0) {
        return;
    }
    const UnicodeString* fn = data->Loaded.FullDllName;
    if (!fn || !fn->Buffer || g_self_dir_len == 0) {
        return;
    }
    const std::wstring_view full_view(fn->Buffer, fn->Length / sizeof(wchar_t));
    if (!is_sibling_crysystem_path(full_view, std::wstring_view(g_self_dir, g_self_dir_len))) {
        return;
    }
    try_patch_module(data->Loaded.DllBase, data->Loaded.SizeOfImage);
}

inline void install(HMODULE self) {
    wchar_t opt_out[8]{};
    if (GetEnvironmentVariableW(L"AETHERFALL_DISABLE_CRYSYSTEM_RES_GUARD", opt_out, 8) > 0
        && opt_out[0] == L'1') {
        InterlockedExchange(&g_status, -1);
        return;
    }
    init_self_dir(self);
    if (g_self_dir_len == 0) {
        return;
    }
    if (HMODULE existing = GetModuleHandleW(L"CrySystem.dll")) {
        static wchar_t mod_path[32768]{};
        const DWORD n = GetModuleFileNameW(existing, mod_path, static_cast<DWORD>(sizeof(mod_path) / sizeof(mod_path[0])));
        if (n > 0 && n < sizeof(mod_path) / sizeof(mod_path[0])
            && is_sibling_crysystem_path(std::wstring_view(mod_path, n), std::wstring_view(g_self_dir, g_self_dir_len))) {
            try_patch_module(existing, 0);
            return;
        }
    }
    HMODULE ntdll = GetModuleHandleW(L"ntdll.dll");
    if (!ntdll) return;
    auto reg = reinterpret_cast<PfnLdrRegisterDllNotification>(GetProcAddress(ntdll, "LdrRegisterDllNotification"));
    if (reg) {
        reg(0, &on_dll_notify, nullptr, &g_ldr_cookie);
    }
}

inline void uninstall() {
    if (!g_ldr_cookie) return;
    using PfnLdrUnregisterDllNotification = LONG (NTAPI*)(PVOID Cookie);
    if (HMODULE ntdll = GetModuleHandleW(L"ntdll.dll")) {
        auto unreg = reinterpret_cast<PfnLdrUnregisterDllNotification>(
            GetProcAddress(ntdll, "LdrUnregisterDllNotification"));
        if (unreg) unreg(g_ldr_cookie);
    }
    g_ldr_cookie = nullptr;
}

#endif  // !REMEMBER_TEST

}  // namespace crysystem_res_guard
