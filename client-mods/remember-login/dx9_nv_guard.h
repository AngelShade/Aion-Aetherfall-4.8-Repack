// In-process DirectX 9 NVIDIA UMD multithreading guard for Aion 4.8 x64.
// Prevents nvd3dumx.dll's D3D9 deferred worker thread (0x1819d0 -> 0x182100 null pfnVolBlt/pfnTexBlt
// jump observed on RTX 4060 / 32.0.16.1088 under native DirectX 9) without modifying any system
// driver files, Windows registry keys, or NVIDIA Control Panel profiles.
//
// Uses only Microsoft's documented WDK D3D9 UMD ABI (d3dumddi.h):
//   d3d9.dll IAT GetProcAddress -> OpenAdapter(D3DDDIARG_OPENADAPTER*)
//     -> pAdapterFuncs->pfnCreateDevice(hAdapter, D3DDDIARG_CREATEDEVICE*)
//     -> clears Flags.AllowMultithreading (bit 0 at +0x50) before forwarding to NVIDIA.
//
// Scope:
//   - Activates ONLY when Windows's system d3d9.dll loads (never when DXVK/Vulkan is active).
//   - Wraps ONLY NVIDIA D3D9 UMDs (nvd3dumx.dll / nvldumdx.dll); no-op on AMD/Intel GPUs.
//   - Disables nvd3dumx.dll's worker thread when NVIDIA Threaded Optimization is at default Auto.
//   - Set AETHERFALL_DISABLE_DX9_NV_GUARD=1 to bypass for diagnostics.
#pragma once

#include <windows.h>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <cwchar>

namespace dx9_nv_guard {

using PfnGetProcAddress = FARPROC (WINAPI*)(HMODULE, LPCSTR);
using PfnOpenAdapter = HRESULT (APIENTRY*)(void*);
using PfnCreateDevice = HRESULT (APIENTRY*)(HANDLE, void*);

// Exact Microsoft WDK x64 d3dumddi.h layouts (D3DDDI_INTERFACE_VERSION == 9).
struct D3dddiAdapterFuncs {
    void* pfnGetCaps;
    PfnCreateDevice pfnCreateDevice;
    void* pfnCloseAdapter;
};

struct D3dddiArgOpenAdapter {
    HANDLE hAdapter;
    UINT Interface;
    UINT Version;
    const void* pAdapterCallbacks;
    D3dddiAdapterFuncs* pAdapterFuncs;
    UINT DriverVersion;
};

struct D3dddiArgCreateDevice {
    HANDLE hDevice;
    UINT Interface;
    UINT Version;
    const void* pCallbacks;
    void* pCommandBuffer;
    UINT CommandBufferSize;
    UINT pad1;
    void* pAllocationList;
    UINT AllocationListSize;
    UINT pad2;
    void* pPatchLocationList;
    UINT PatchLocationListSize;
    UINT pad3;
    void** pDeviceFuncs;
    UINT Flags; // bit 0 = AllowMultithreading
};

static_assert(offsetof(D3dddiAdapterFuncs, pfnCreateDevice) == 0x08, "D3DDDI_ADAPTERFUNCS layout mismatch");
static_assert(offsetof(D3dddiArgOpenAdapter, Interface) == 0x08, "D3DDDIARG_OPENADAPTER.Interface mismatch");
static_assert(offsetof(D3dddiArgOpenAdapter, pAdapterFuncs) == 0x18, "D3DDDIARG_OPENADAPTER.pAdapterFuncs mismatch");
static_assert(offsetof(D3dddiArgCreateDevice, Interface) == 0x08, "D3DDDIARG_CREATEDEVICE.Interface mismatch");
static_assert(offsetof(D3dddiArgCreateDevice, pDeviceFuncs) == 0x48, "D3DDDIARG_CREATEDEVICE.pDeviceFuncs mismatch");
static_assert(offsetof(D3dddiArgCreateDevice, Flags) == 0x50, "D3DDDIARG_CREATEDEVICE.Flags mismatch");

inline const wchar_t* path_basename(const wchar_t* path) {
    if (!path) return L"";
    const wchar_t* last = path;
    for (const wchar_t* p = path; *p; ++p) {
        if (*p == L'\\' || *p == L'/') last = p + 1;
    }
    return last;
}

inline bool is_nvidia_dx9_umd_path(const wchar_t* path) {
    const wchar_t* base = path_basename(path);
    return _wcsicmp(base, L"nvd3dumx.dll") == 0 || _wcsicmp(base, L"nvldumdx.dll") == 0;
}

inline bool is_system_d3d9_path(const wchar_t* full_path, const wchar_t* system_dir) {
    if (!full_path || !system_dir || !*system_dir) return false;
    if (_wcsicmp(path_basename(full_path), L"d3d9.dll") != 0) return false;
    size_t sys_len = std::wcslen(system_dir);
    while (sys_len > 0 && (system_dir[sys_len - 1] == L'\\' || system_dir[sys_len - 1] == L'/')) {
        --sys_len;
    }
    if (sys_len == 0) return false;
    if (_wcsnicmp(full_path, system_dir, sys_len) != 0) return false;
    const wchar_t sep = full_path[sys_len];
    if (sep != L'\\' && sep != L'/') return false;
    return _wcsicmp(full_path + sys_len + 1, L"d3d9.dll") == 0;
}

inline bool clear_allow_multithreading(D3dddiArgCreateDevice* cd, UINT* out_before = nullptr, UINT* out_after = nullptr) {
    if (!cd || cd->Interface != 9) return false;
    const UINT before = cd->Flags;
    cd->Flags = before & ~1u;
    if (out_before) *out_before = before;
    if (out_after) *out_after = cd->Flags;
    return (before & 1u) != 0;
}

#ifndef REMEMBER_TEST

// Minimal ntdll LdrRegisterDllNotification definitions (Windows Vista+ public loader API).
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
constexpr int kMaxSlots = 4;

inline PfnGetProcAddress g_orig_get_proc = nullptr;
inline PfnOpenAdapter g_orig_open_adapter[kMaxSlots]{};
inline PfnCreateDevice g_orig_create_device[kMaxSlots]{};
inline volatile LONG g_d3d9_patched = 0;
inline volatile LONG g_log_lines = 0;
inline PVOID g_ldr_cookie = nullptr;
inline wchar_t g_client_root[MAX_PATH]{};

inline void init_client_root(HMODULE self) {
    wchar_t path[MAX_PATH]{};
    DWORD n = GetModuleFileNameW(self, path, MAX_PATH);
    if (!n || n >= MAX_PATH) return;
    // Strip \bin64\AionRememberLogin.dll (two directory levels).
    for (int strip = 0; strip < 2; ++strip) {
        wchar_t* slash = std::wcsrchr(path, L'\\');
        if (!slash) return;
        *slash = L'\0';
    }
    std::wcsncpy(g_client_root, path, MAX_PATH - 1);
    g_client_root[MAX_PATH - 1] = L'\0';
}

inline void write_diag_log(const char* text) {
    if (!g_client_root[0] || !text) return;
    if (InterlockedIncrement(&g_log_lines) > 16) return;
    wchar_t dir[MAX_PATH]{}, file[MAX_PATH]{};
    swprintf_s(dir, L"%s\\Logs", g_client_root);
    CreateDirectoryW(dir, nullptr);
    swprintf_s(file, L"%s\\Logs\\Dx9NvGuard.log", g_client_root);
    HANDLE h = CreateFileW(file, FILE_APPEND_DATA, FILE_SHARE_READ | FILE_SHARE_WRITE,
                           nullptr, OPEN_ALWAYS, FILE_ATTRIBUTE_NORMAL, nullptr);
    if (h == INVALID_HANDLE_VALUE) return;
    SYSTEMTIME st{};
    GetLocalTime(&st);
    char line[384]{};
    int len = sprintf_s(line, "[%04u-%02u-%02u %02u:%02u:%02u pid=%lu] %s\r\n",
                        st.wYear, st.wMonth, st.wDay, st.wHour, st.wMinute, st.wSecond,
                        GetCurrentProcessId(), text);
    DWORD written = 0;
    if (len > 0) WriteFile(h, line, DWORD(len), &written, nullptr);
    CloseHandle(h);
}

template <int Slot>
HRESULT APIENTRY create_device_thunk(HANDLE hAdapter, void* pData) {
    PfnCreateDevice orig = g_orig_create_device[Slot];
    if (!orig) return E_FAIL;
    auto* cd = reinterpret_cast<D3dddiArgCreateDevice*>(pData);
    UINT before = 0, after = 0;
    const bool had_mt = clear_allow_multithreading(cd, &before, &after);
    const HRESULT hr = orig(hAdapter, pData);
    char msg[192]{};
    sprintf_s(msg, "CreateDevice slot=%d iface=%u ver=0x%x flags=0x%x->0x%x (%s) hr=0x%08lx",
              Slot, cd ? cd->Interface : 0u, cd ? cd->Version : 0u, before, after,
              had_mt ? "AllowMultithreading cleared" : "AllowMultithreading already 0",
              static_cast<unsigned long>(hr));
    write_diag_log(msg);
    return hr;
}

inline PfnCreateDevice wrap_create_device(PfnCreateDevice orig) {
    static const PfnCreateDevice kThunks[kMaxSlots] = {
        &create_device_thunk<0>, &create_device_thunk<1>,
        &create_device_thunk<2>, &create_device_thunk<3>,
    };
    if (!orig) return nullptr;
    for (int i = 0; i < kMaxSlots; ++i) {
        if (orig == kThunks[i]) return orig;
        if (g_orig_create_device[i] == orig) return kThunks[i];
    }
    for (int i = 0; i < kMaxSlots; ++i) {
        if (InterlockedCompareExchangePointer(reinterpret_cast<void* volatile*>(&g_orig_create_device[i]),
                                              reinterpret_cast<void*>(orig), nullptr) == nullptr) {
            return kThunks[i];
        }
        if (g_orig_create_device[i] == orig) return kThunks[i];
    }
    return orig;
}

template <int Slot>
HRESULT APIENTRY open_adapter_thunk(void* pOpenData) {
    PfnOpenAdapter orig = g_orig_open_adapter[Slot];
    if (!orig) return E_FAIL;
    const HRESULT hr = orig(pOpenData);
    auto* oa = reinterpret_cast<D3dddiArgOpenAdapter*>(pOpenData);
    if (SUCCEEDED(hr) && oa && oa->Interface == 9 && oa->pAdapterFuncs && oa->pAdapterFuncs->pfnCreateDevice) {
        oa->pAdapterFuncs->pfnCreateDevice = wrap_create_device(oa->pAdapterFuncs->pfnCreateDevice);
    }
    return hr;
}

inline PfnOpenAdapter wrap_open_adapter(PfnOpenAdapter orig) {
    static const PfnOpenAdapter kThunks[kMaxSlots] = {
        &open_adapter_thunk<0>, &open_adapter_thunk<1>,
        &open_adapter_thunk<2>, &open_adapter_thunk<3>,
    };
    if (!orig) return nullptr;
    for (int i = 0; i < kMaxSlots; ++i) {
        if (orig == kThunks[i]) return orig;
        if (g_orig_open_adapter[i] == orig) return kThunks[i];
    }
    for (int i = 0; i < kMaxSlots; ++i) {
        if (InterlockedCompareExchangePointer(reinterpret_cast<void* volatile*>(&g_orig_open_adapter[i]),
                                              reinterpret_cast<void*>(orig), nullptr) == nullptr) {
            return kThunks[i];
        }
        if (g_orig_open_adapter[i] == orig) return kThunks[i];
    }
    return orig;
}

inline FARPROC WINAPI hooked_get_proc_address(HMODULE mod, LPCSTR proc_name) {
    PfnGetProcAddress orig = g_orig_get_proc ? g_orig_get_proc : &GetProcAddress;
    FARPROC proc = orig(mod, proc_name);
    if (!proc || !proc_name || reinterpret_cast<ULONG_PTR>(proc_name) <= 0xFFFFu) return proc;
    if (proc_name[0] != 'O' || std::strcmp(proc_name, "OpenAdapter") != 0) return proc;
    wchar_t mod_path[MAX_PATH]{};
    DWORD n = GetModuleFileNameW(mod, mod_path, MAX_PATH);
    if (!n || n >= MAX_PATH || !is_nvidia_dx9_umd_path(mod_path)) return proc;
    return reinterpret_cast<FARPROC>(wrap_open_adapter(reinterpret_cast<PfnOpenAdapter>(proc)));
}

inline bool patch_d3d9_iat(HMODULE d3d9_mod) {
    if (!d3d9_mod) return false;
    wchar_t mod_path[MAX_PATH]{}, sys_dir[MAX_PATH]{};
    DWORD n = GetModuleFileNameW(d3d9_mod, mod_path, MAX_PATH);
    DWORD sn = GetSystemDirectoryW(sys_dir, MAX_PATH);
    if (!n || n >= MAX_PATH || !sn || sn >= MAX_PATH) return false;
    if (!is_system_d3d9_path(mod_path, sys_dir)) return false;

    auto* base = reinterpret_cast<unsigned char*>(d3d9_mod);
    auto* dos = reinterpret_cast<IMAGE_DOS_HEADER*>(base);
    if (dos->e_magic != IMAGE_DOS_SIGNATURE || dos->e_lfanew <= 0) return false;
    auto* nt = reinterpret_cast<IMAGE_NT_HEADERS64*>(base + dos->e_lfanew);
    if (nt->Signature != IMAGE_NT_SIGNATURE || nt->OptionalHeader.Magic != IMAGE_NT_OPTIONAL_HDR64_MAGIC) return false;

    const auto& dir = nt->OptionalHeader.DataDirectory[IMAGE_DIRECTORY_ENTRY_IMPORT];
    if (!dir.VirtualAddress || !dir.Size) return false;

    const ULONG_PTR real_gpa = reinterpret_cast<ULONG_PTR>(&GetProcAddress);
    auto* desc = reinterpret_cast<IMAGE_IMPORT_DESCRIPTOR*>(base + dir.VirtualAddress);
    for (; desc->Name; ++desc) {
        if (!desc->FirstThunk) continue;
        auto* thunk = reinterpret_cast<IMAGE_THUNK_DATA64*>(base + desc->FirstThunk);
        auto* orig_thunk = desc->OriginalFirstThunk
            ? reinterpret_cast<IMAGE_THUNK_DATA64*>(base + desc->OriginalFirstThunk)
            : nullptr;
        for (size_t i = 0; thunk[i].u1.Function; ++i) {
            bool match = (thunk[i].u1.Function == real_gpa);
            if (!match && orig_thunk && !IMAGE_SNAP_BY_ORDINAL64(orig_thunk[i].u1.Ordinal)) {
                auto* ibn = reinterpret_cast<IMAGE_IMPORT_BY_NAME*>(base + orig_thunk[i].u1.AddressOfData);
                if (std::strcmp(reinterpret_cast<const char*>(ibn->Name), "GetProcAddress") == 0) {
                    match = true;
                }
            }
            if (!match) continue;
            if (!g_orig_get_proc) {
                g_orig_get_proc = reinterpret_cast<PfnGetProcAddress>(thunk[i].u1.Function);
            }
            DWORD old_prot = 0;
            if (VirtualProtect(&thunk[i].u1.Function, sizeof(ULONG_PTR), PAGE_READWRITE, &old_prot)) {
                InterlockedExchangePointer(reinterpret_cast<void* volatile*>(&thunk[i].u1.Function),
                                             reinterpret_cast<void*>(&hooked_get_proc_address));
                DWORD ignored = 0;
                VirtualProtect(&thunk[i].u1.Function, sizeof(ULONG_PTR), old_prot, &ignored);
                InterlockedExchange(&g_d3d9_patched, 1);
                return true;
            }
        }
    }
    return false;
}

inline VOID CALLBACK on_dll_notify(ULONG reason, const LdrDllNotificationData* data, PVOID) {
    if (reason != kLdrDllNotificationLoaded || !data || !data->Loaded.DllBase || !data->Loaded.BaseDllName) return;
    if (InterlockedCompareExchange(&g_d3d9_patched, 0, 0) != 0) return;
    const UnicodeString* bn = data->Loaded.BaseDllName;
    if (!bn->Buffer || bn->Length != 8 * sizeof(wchar_t)) return; // L"d3d9.dll"
    if (_wcsnicmp(bn->Buffer, L"d3d9.dll", 8) != 0) return;
    patch_d3d9_iat(reinterpret_cast<HMODULE>(data->Loaded.DllBase));
}

inline void install(HMODULE self) {
    wchar_t opt_out[8]{};
    if (GetEnvironmentVariableW(L"AETHERFALL_DISABLE_DX9_NV_GUARD", opt_out, 8) > 0
        && opt_out[0] == L'1') {
        return;
    }
    init_client_root(self);
    if (HMODULE existing = GetModuleHandleW(L"d3d9.dll")) {
        if (patch_d3d9_iat(existing)) return;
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

#endif // !REMEMBER_TEST

} // namespace dx9_nv_guard
