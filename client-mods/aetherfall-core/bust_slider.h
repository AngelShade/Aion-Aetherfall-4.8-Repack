// Widens the female Bust body slider range ONLY (BodyScale id=6 / entry[30] / slide[5],
// look[0x34] = player_appearance.chest) from Game.dll's stock [0.05f, 1.40f] clamp to the
// full [0.00f, 2.00f] range supported by Data/custompreset/custompreset.pak bodytypes.xml
// (min=0.1, max=5.0) — zero Game.dll disk edits per ADR-0001.
//
// Why two sites are required:
//   1. Table Game.dll + 0xec97c0 (12-byte <min, mid, max> float entries, stride 12,
//      index = (race_gender * 6 + class_group) * 17 + slider_idx):
//      all 12 female (race_gender in {1, 3}, class_group in {0..5}) slide[5] entries hold
//      (0.0f, 1.0f, 1.4f), capping slider drag (0x301ac0), reload (0x301c80), and
//      clamp_body_scale (0x74eb0) at 1.40f (chest=40 -> body_val=2.60). Male entries
//      (race_gender in {0, 2}) remain (1.0f, 1.0f, 1.0f) and are never modified.
//   2. Game.dll + 0x74eb0 (clamp_body_scale(race, gender, cls, entry_idx, look_from_0x16)):
//      called by 0x294356 (customization apply), 0x302e75 (customization load),
//      0x367bff (S_PUT_USER / SM_PLAYER_INFO), and target_portrait.h:80.
//      Enforces shared global floor 0xd1fa50 (0.05f — shared with Elyos/Asmodian skin
//      saturation, MUST NOT be overwritten in place!) and ceiling 0xd23a24 (1.95f) on ALL
//      kind == 2 body sliders. A 5-byte jmp rel32 detour delegates everything except female
//      bust (race in {0, 1}, gender == 1, entry_idx == 30, look != nullptr) straight to the
//      original 9-byte prologue + (Game.dll + 0x74eb9).
//
// Runs once inside try_install() before Lua registration and before any login/world packet;
// zero heap allocations per call.
#pragma once

#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <cstring>

#ifndef BUST_SLIDER_LOGIC_ONLY
// Read-only telemetry:
//   [0] state (0=idle, 1=installed, 3=refused_bytes_or_alloc)
//   [1] patched 0xec97c0 female bust entry count (12 when installed)
//   [2] 0x74eb0 detour installed (1 when installed)
//   [3] female bust 0x74eb0 hook calls
extern "C" __declspec(dllexport) volatile uintptr_t AetherfallBustSliderDiagnostics[4] = {0, 0, 0, 0};
#endif

namespace bust_slider {

namespace logic {

constexpr size_t RVA_CLAMP_BODY_SCALE = 0x74eb0;
constexpr size_t RVA_CLAMP_RESUME     = 0x74eb9;
constexpr size_t RVA_CLAMP_FLOOR_LOAD = 0x74f56;
constexpr size_t RVA_CLAMP_CEIL_LOAD  = 0x74fa3;
constexpr size_t RVA_CONST_FLOOR_005  = 0xd1fa50;
constexpr size_t RVA_CONST_CEIL_195   = 0xd23a24;
constexpr size_t RVA_SLIDER_BOUNDS    = 0xec97c0;

constexpr size_t CLAMP_PROLOGUE_COPY  = 9;   // sub rsp,0x18 (4) + mov [rsp+0x10],rbx (5)
constexpr size_t SLIDER_STRIDE_FLOATS = 3;   // min, mid, max
constexpr size_t SLIDER_STRIDE_BYTES  = 12;
constexpr size_t SLIDERS_PER_GROUP    = 17;
constexpr size_t CLASS_GROUPS         = 6;
constexpr int    BUST_SLIDE_IDX       = 5;   // BodyScale id=6 name="bust"
constexpr int    BUST_ENTRY_IDX       = 30;  // 0xec9450[30] -> look[0x16 + 30] = look[0x34]

constexpr float FEMALE_BUST_MIN       = 0.0f;
constexpr float FEMALE_BUST_MID       = 1.0f;
constexpr float FEMALE_BUST_OLD_MAX   = 1.4f;
constexpr float FEMALE_BUST_NEW_MAX   = 2.0f;
constexpr float STOCK_CLAMP_FLOOR     = 0.05f;
constexpr float STOCK_CLAMP_CEIL      = 1.95f;

// Verified Game.dll (ImageBase 0x10000000) bytes; zero RIP-relative bytes in [0..19].
constexpr std::array<unsigned char, 20> SIG_CLAMP_PROLOGUE = {
    0x48, 0x83, 0xec, 0x18,                          // sub rsp, 0x18
    0x48, 0x89, 0x5c, 0x24, 0x10,                    // mov [rsp + 0x10], rbx
    0x48, 0x8b, 0x5c, 0x24, 0x40,                    // mov rbx, [rsp + 0x40]
    0x44, 0x8b, 0xda,                                // mov r11d, edx
    0x48, 0x85, 0xdb                                 // test rbx, rbx
};
constexpr std::array<unsigned char, 8> SIG_CLAMP_FLOOR_LOAD = {
    0xf3, 0x0f, 0x10, 0x15, 0xf2, 0xaa, 0xca, 0x00   // movss xmm2, [rip + 0xcaaaf2] (0xd1fa50)
};
constexpr std::array<unsigned char, 8> SIG_CLAMP_CEIL_LOAD = {
    0xf3, 0x0f, 0x10, 0x1d, 0x79, 0xea, 0xca, 0x00   // movss xmm3, [rip + 0xcaea79] (0xd23a24)
};

// Exact RVAs of all 12 female (race_gender in {1, 3}, class_group in {0..5}) slide[5] entries.
constexpr std::array<size_t, 12> FEMALE_BUST_ENTRY_RVAS = {
    0xec9cc4, 0xec9d90, 0xec9e5c, 0xec9f28, 0xec9ff4, 0xeca0c0,  // Elyos female
    0xeca654, 0xeca720, 0xeca7ec, 0xeca8b8, 0xeca984, 0xecaa50   // Asmodian female
};

// Exact raw <0.0f, 1.0f, 1.4f> and <0.0f, 1.0f, 2.0f> 12-byte table entries.
constexpr std::array<unsigned char, SLIDER_STRIDE_BYTES> FEMALE_BUST_STOCK_BYTES = {
    0x00, 0x00, 0x00, 0x00,  0x00, 0x00, 0x80, 0x3f,  0x33, 0x33, 0xb3, 0x3f
};
constexpr std::array<unsigned char, SLIDER_STRIDE_BYTES> FEMALE_BUST_PATCHED_BYTES = {
    0x00, 0x00, 0x00, 0x00,  0x00, 0x00, 0x80, 0x3f,  0x00, 0x00, 0x00, 0x40
};

constexpr size_t female_bust_rva(int race_gender, int class_group) {
    return RVA_SLIDER_BOUNDS +
           (static_cast<size_t>(race_gender) * CLASS_GROUPS + static_cast<size_t>(class_group)) *
               SLIDERS_PER_GROUP * SLIDER_STRIDE_BYTES +
           static_cast<size_t>(BUST_SLIDE_IDX) * SLIDER_STRIDE_BYTES;
}

inline bool is_female_bust(int race, int gender, int entry_idx) {
    return (race == 0 || race == 1) && gender == 1 && entry_idx == BUST_ENTRY_IDX;
}

inline float decode_female_bust(const unsigned char* look_from_0x16) {
    const int8_t raw = static_cast<int8_t>(look_from_0x16[BUST_ENTRY_IDX]);
    const float v = static_cast<float>(static_cast<int>(raw) + 100) / 100.0f;
    if (v < FEMALE_BUST_MIN) return FEMALE_BUST_MIN;
    if (v > FEMALE_BUST_NEW_MAX) return FEMALE_BUST_NEW_MAX;
    return v;
}

inline void write_abs_jmp(unsigned char* out, uintptr_t target) {
    out[0] = 0xff;
    out[1] = 0x25;
    out[2] = 0x00;
    out[3] = 0x00;
    out[4] = 0x00;
    out[5] = 0x00;
    std::memcpy(out + 6, &target, sizeof(target));
}

inline bool write_rel_jmp9(unsigned char* dst, const unsigned char* site, const unsigned char* target) {
    const intptr_t delta = reinterpret_cast<intptr_t>(target) - (reinterpret_cast<intptr_t>(site) + 5);
    if (delta < INT32_MIN || delta > INT32_MAX) return false;
    dst[0] = 0xe9;
    const int32_t rel = static_cast<int32_t>(delta);
    std::memcpy(dst + 1, &rel, sizeof(rel));
    std::memset(dst + 5, 0x90, CLAMP_PROLOGUE_COPY - 5);
    return true;
}

}  // namespace logic

#ifndef BUST_SLIDER_LOGIC_ONLY

namespace detail {

using ClampBodyScaleFn = float (*)(int race, int gender, int cls, int entry_idx, const unsigned char* look_from_0x16);

std::atomic<bool> g_installed{false};
std::atomic<uintptr_t> g_female_calls{0};
ClampBodyScaleFn g_orig_clamp = nullptr;
unsigned char* g_stub_page = nullptr;

inline unsigned char* alloc_near_page(unsigned char* g) {
    if (g_stub_page) return g_stub_page;
    SYSTEM_INFO si{};
    GetSystemInfo(&si);
    const uintptr_t gran = si.dwAllocationGranularity ? si.dwAllocationGranularity : 0x10000u;
    const uintptr_t base = reinterpret_cast<uintptr_t>(g);
    const uintptr_t lo = base > 0x70000000u ? base - 0x70000000u : gran;
    const uintptr_t hi = base + 0x70000000u;
    auto try_range = [&](uintptr_t start, uintptr_t end) -> unsigned char* {
        for (uintptr_t addr = (start + gran - 1) & ~(gran - 1); addr < end;) {
            MEMORY_BASIC_INFORMATION mbi{};
            if (!VirtualQuery(reinterpret_cast<void*>(addr), &mbi, sizeof(mbi))) break;
            if (mbi.State == MEM_FREE && mbi.RegionSize >= 0x1000) {
                if (void* p = VirtualAlloc(reinterpret_cast<void*>(addr), 0x1000, MEM_COMMIT | MEM_RESERVE, PAGE_READWRITE)) {
                    return static_cast<unsigned char*>(p);
                }
            }
            const uintptr_t next = reinterpret_cast<uintptr_t>(mbi.BaseAddress) + mbi.RegionSize;
            if (next <= addr) break;
            addr = (next + gran - 1) & ~(gran - 1);
        }
        return nullptr;
    };
    g_stub_page = try_range(base + 0x2000000u, hi);
    if (!g_stub_page) g_stub_page = try_range(lo, base);
    return g_stub_page;
}

inline float hook_clamp_body_scale(int race, int gender, int cls, int entry_idx, const unsigned char* look_from_0x16) {
    if (look_from_0x16 && logic::is_female_bust(race, gender, entry_idx)) {
        AetherfallBustSliderDiagnostics[3] = g_female_calls.fetch_add(1, std::memory_order_relaxed) + 1;
        return logic::decode_female_bust(look_from_0x16);
    }
    return g_orig_clamp(race, gender, cls, entry_idx, look_from_0x16);
}

inline bool write_table_max(unsigned char* g, size_t entry_rva, float value) {
    unsigned char* dst = g + entry_rva + 8;
    DWORD old_prot = 0;
    if (!VirtualProtect(dst, sizeof(value), PAGE_READWRITE, &old_prot)) return false;
    std::memcpy(dst, &value, sizeof(value));
    DWORD unused = 0;
    VirtualProtect(dst, sizeof(value), old_prot, &unused);
    return true;
}

}  // namespace detail

inline bool install() {
    if (detail::g_installed.load(std::memory_order_acquire)) return true;
    unsigned char* g = game();
    if (!g) return false;

    // 1. Validate every target byte before modifying anything.
    unsigned char* clamp_site = g + logic::RVA_CLAMP_BODY_SCALE;
    unsigned char* floor_load = g + logic::RVA_CLAMP_FLOOR_LOAD;
    unsigned char* ceil_load  = g + logic::RVA_CLAMP_CEIL_LOAD;
    unsigned char* floor_val  = g + logic::RVA_CONST_FLOOR_005;
    unsigned char* ceil_val   = g + logic::RVA_CONST_CEIL_195;
    if (!readable(clamp_site, logic::SIG_CLAMP_PROLOGUE.size()) ||
        !readable(floor_load, logic::SIG_CLAMP_FLOOR_LOAD.size()) ||
        !readable(ceil_load,  logic::SIG_CLAMP_CEIL_LOAD.size()) ||
        !readable(floor_val, sizeof(float)) ||
        !readable(ceil_val,  sizeof(float))) {
        AetherfallBustSliderDiagnostics[0] = 3;
        return false;
    }

    float cur_floor = 0.0f, cur_ceil = 0.0f;
    std::memcpy(&cur_floor, floor_val, sizeof(cur_floor));
    std::memcpy(&cur_ceil,  ceil_val,  sizeof(cur_ceil));
    if (std::memcmp(clamp_site, logic::SIG_CLAMP_PROLOGUE.data(), logic::SIG_CLAMP_PROLOGUE.size()) != 0 ||
        std::memcmp(floor_load, logic::SIG_CLAMP_FLOOR_LOAD.data(), logic::SIG_CLAMP_FLOOR_LOAD.size()) != 0 ||
        std::memcmp(ceil_load,  logic::SIG_CLAMP_CEIL_LOAD.data(),  logic::SIG_CLAMP_CEIL_LOAD.size()) != 0 ||
        cur_floor != logic::STOCK_CLAMP_FLOOR ||
        cur_ceil  != logic::STOCK_CLAMP_CEIL) {
        AetherfallBustSliderDiagnostics[0] = 3;
        return false;
    }

    for (size_t entry_rva : logic::FEMALE_BUST_ENTRY_RVAS) {
        const unsigned char* e = g + entry_rva;
        if (!readable(e, logic::SLIDER_STRIDE_BYTES) ||
            std::memcmp(e, logic::FEMALE_BUST_STOCK_BYTES.data(), logic::SLIDER_STRIDE_BYTES) != 0) {
            AetherfallBustSliderDiagnostics[0] = 3;
            return false;
        }
    }

    // 2. Build trampoline (page + 0) and entry relay (page + 32) on a near RX page.
    unsigned char* page = detail::alloc_near_page(g);
    if (!page) {
        AetherfallBustSliderDiagnostics[0] = 3;
        return false;
    }
    unsigned char* tramp = page;
    unsigned char* relay = page + 32;
    std::memcpy(tramp, logic::SIG_CLAMP_PROLOGUE.data(), logic::CLAMP_PROLOGUE_COPY);
    logic::write_abs_jmp(tramp + logic::CLAMP_PROLOGUE_COPY, reinterpret_cast<uintptr_t>(g + logic::RVA_CLAMP_RESUME));
    logic::write_abs_jmp(relay, reinterpret_cast<uintptr_t>(&detail::hook_clamp_body_scale));

    unsigned char patch_bytes[logic::CLAMP_PROLOGUE_COPY]{};
    if (!logic::write_rel_jmp9(patch_bytes, clamp_site, relay)) {
        VirtualFree(page, 0, MEM_RELEASE);
        detail::g_stub_page = nullptr;
        AetherfallBustSliderDiagnostics[0] = 3;
        return false;
    }

    DWORD page_old = 0;
    if (!VirtualProtect(page, 0x1000, PAGE_EXECUTE_READ, &page_old)) {
        VirtualFree(page, 0, MEM_RELEASE);
        detail::g_stub_page = nullptr;
        AetherfallBustSliderDiagnostics[0] = 3;
        return false;
    }
    FlushInstructionCache(GetCurrentProcess(), page, 64);

    // 3. Patch all 12 female slide[5] max entries (1.40f -> 2.00f), rolling back on failure.
    size_t patched = 0;
    for (size_t entry_rva : logic::FEMALE_BUST_ENTRY_RVAS) {
        if (!detail::write_table_max(g, entry_rva, logic::FEMALE_BUST_NEW_MAX)) {
            for (size_t i = 0; i < patched; ++i) {
                detail::write_table_max(g, logic::FEMALE_BUST_ENTRY_RVAS[i], logic::FEMALE_BUST_OLD_MAX);
            }
            VirtualFree(page, 0, MEM_RELEASE);
            detail::g_stub_page = nullptr;
            AetherfallBustSliderDiagnostics[0] = 3;
            return false;
        }
        ++patched;
    }

    // 4. Publish original trampoline before detouring Game.dll + 0x74eb0.
    detail::g_orig_clamp = reinterpret_cast<detail::ClampBodyScaleFn>(tramp);
    DWORD old_prot = 0;
    if (!VirtualProtect(clamp_site, logic::CLAMP_PROLOGUE_COPY, PAGE_EXECUTE_READWRITE, &old_prot)) {
        for (size_t entry_rva : logic::FEMALE_BUST_ENTRY_RVAS) {
            detail::write_table_max(g, entry_rva, logic::FEMALE_BUST_OLD_MAX);
        }
        detail::g_orig_clamp = nullptr;
        VirtualFree(page, 0, MEM_RELEASE);
        detail::g_stub_page = nullptr;
        AetherfallBustSliderDiagnostics[0] = 3;
        return false;
    }
    std::memcpy(clamp_site, patch_bytes, logic::CLAMP_PROLOGUE_COPY);
    DWORD unused = 0;
    VirtualProtect(clamp_site, logic::CLAMP_PROLOGUE_COPY, old_prot, &unused);
    FlushInstructionCache(GetCurrentProcess(), clamp_site, logic::CLAMP_PROLOGUE_COPY);

    AetherfallBustSliderDiagnostics[1] = patched;
    AetherfallBustSliderDiagnostics[2] = 1;
    AetherfallBustSliderDiagnostics[0] = 1;
    detail::g_installed.store(true, std::memory_order_release);
    return true;
}

#endif  // BUST_SLIDER_LOGIC_ONLY

}  // namespace bust_slider
