// Defensive NULL guard for Game.dll + 0x96165e nameplate/overhead renderer crash.
// Included by aetherfall_core.cpp.
//
// Root cause (verified on 4.8 NA x64 Game.dll, SHA-256 eaa60a480500f611...):
//   0x961659 calls GetSelfPlayerChar (0x71c0) when the selected entity (0x1313090)
//   matches the iterated entity (rbp == rdi), e.g. Return (first_target="ME").
//   Unlike sibling callers 0x963d3e and 0x96f2db, 0x96165e..0x961673 executes
//   memcpy(rsp+0x210, rax+0x17e8, 0xb8) without checking rax != nullptr, AVing at
//   0x1898 when GetSelfPlayerChar momentarily returns null.
//
// Fix: patch the 8-byte `lea rcx, [rsp+0x210]` at 0x96165e to `jmp rel32 + 3xNOP`
// targeting a near RX VirtualAlloc stub:
//   - If rax == 0: atomically increment diag[1], keep rax=0 & ZF=1, jump to the
//     void epilogue at 0x9649c9 (matching 0x961614, 0x961624, 0x961647, 0x961680).
//   - If rax != 0: execute `lea rcx, [rsp+0x210]` and jump to 0x961666.
// Zero Game.dll edits on disk; RSP, XMM, and all GPRs remain untouched on both paths.
namespace nameplate_self_guard {

namespace logic {

constexpr size_t CALL_SITE     = 0x961659;  // call 0x71c0 (GetSelfPlayerChar)
constexpr size_t SITE          = 0x96165e;  // lea rcx, [rsp+0x210] (8 B)
constexpr size_t RESUME_COPY   = 0x961666;  // mov r8d, 0xb8; lea rdx, [rax+0x17e8]; call 0xb22726
constexpr size_t SKIP_EPILOGUE = 0x9649c9;  // void epilogue of 0x961230 (restores regs, add rsp,0x1588; ret)
constexpr size_t PATCH_LEN     = 8;

constexpr unsigned char EXPECTED_CALL_SITE[5] = {
    0xe8, 0x62, 0x5b, 0x6a, 0xff,
};
constexpr unsigned char EXPECTED_SITE[26] = {
    0x48, 0x8d, 0x8c, 0x24, 0x10, 0x02, 0x00, 0x00,  // lea rcx, [rsp+0x210]
    0x41, 0xb8, 0xb8, 0x00, 0x00, 0x00,              // mov r8d, 0xb8
    0x48, 0x8d, 0x90, 0xe8, 0x17, 0x00, 0x00,        // lea rdx, [rax+0x17e8]
    0xe8, 0xae, 0x10, 0x1c, 0x00,                    // call 0xb22726
};
constexpr unsigned char EXPECTED_EPILOGUE[16] = {
    0x48, 0x8b, 0xac, 0x24, 0x78, 0x15, 0x00, 0x00,  // mov rbp, [rsp+0x1578]
    0x4c, 0x8b, 0xb4, 0x24, 0x50, 0x15, 0x00, 0x00,  // mov r14, [rsp+0x1550]
};

inline bool fits_rel32(uintptr_t next_ip, uintptr_t target) {
    const int64_t diff = static_cast<int64_t>(target) - static_cast<int64_t>(next_ip);
    return diff >= INT32_MIN && diff <= INT32_MAX;
}

inline bool write_jmp_nop3(unsigned char (&out)[PATCH_LEN], uintptr_t site_addr, uintptr_t target_addr) {
    const uintptr_t next_ip = site_addr + 5;
    if (!fits_rel32(next_ip, target_addr)) return false;
    const int32_t disp = static_cast<int32_t>(
        static_cast<int64_t>(target_addr) - static_cast<int64_t>(next_ip));
    out[0] = 0xe9;
    std::memcpy(out + 1, &disp, sizeof disp);
    out[5] = 0x90;
    out[6] = 0x90;
    out[7] = 0x90;
    return true;
}

inline void emit_bytes(unsigned char*& out, std::initializer_list<unsigned char> values) {
    for (unsigned char b : values) *out++ = b;
}

inline void emit_u64(unsigned char*& out, uintptr_t value) {
    std::memcpy(out, &value, sizeof value);
    out += sizeof value;
}

inline void emit_abs_jmp(unsigned char*& out, uintptr_t target) {
    emit_bytes(out, {0xff, 0x25, 0x00, 0x00, 0x00, 0x00});
    emit_u64(out, target);
}

// Emits <= 64 bytes into an RW page before switching it to PAGE_EXECUTE_READ.
inline size_t emit_stub(unsigned char* start, uintptr_t resume_copy,
                        uintptr_t skip_epilogue, uintptr_t counter_addr) {
    unsigned char* out = start;
    emit_bytes(out, {0x48, 0x85, 0xc0, 0x74, 0x00});               // test rax, rax; jz null_path
    unsigned char* jz_null = out - 1;
    emit_bytes(out, {0x48, 0x8d, 0x8c, 0x24, 0x10, 0x02, 0x00, 0x00}); // lea rcx, [rsp+0x210]
    emit_abs_jmp(out, resume_copy);
    const ptrdiff_t skip_bytes = out - (jz_null + 1);
    *jz_null = static_cast<unsigned char>(skip_bytes);
    emit_bytes(out, {0x48, 0xb8});                                 // mov rax, counter_addr
    emit_u64(out, counter_addr);
    emit_bytes(out, {0xf0, 0x48, 0xff, 0x00});                     // lock inc qword ptr [rax]
    emit_bytes(out, {0x31, 0xc0});                                 // xor eax, eax (preserve rax=0, ZF=1)
    emit_abs_jmp(out, skip_epilogue);
    return static_cast<size_t>(out - start);
}

} // namespace logic

#ifndef NAMEPLATE_SELF_GUARD_LOGIC_ONLY

extern "C" __declspec(dllexport) volatile uintptr_t AetherfallNameplateGuardDiagnostics[2] = {0, 0};
// [0] 0 untried, 1 installed, 2 byte-guard mismatch, 3 alloc/rel32/protect failed;
// [1] null GetSelfPlayerChar skips caught at Game.dll + 0x96165e.

bool installed = false;

unsigned char* alloc_near_game(unsigned char* center_ptr) {
    const uintptr_t center = reinterpret_cast<uintptr_t>(center_ptr);
    const uintptr_t lower = center > 0x60000000 ? center - 0x60000000 : 0x10000;
    const uintptr_t upper = center + 0x60000000;
    MEMORY_BASIC_INFORMATION region{};
    for (uintptr_t cursor = lower; cursor < upper;) {
        if (!VirtualQuery(reinterpret_cast<void*>(cursor), &region, sizeof region)) break;
        const uintptr_t begin = (reinterpret_cast<uintptr_t>(region.BaseAddress) + 0xffff) & ~uintptr_t(0xffff);
        const uintptr_t end = reinterpret_cast<uintptr_t>(region.BaseAddress) + region.RegionSize;
        if (region.State == MEM_FREE && begin < end && end - begin >= 0x10000) {
            if (auto* p = VirtualAlloc(reinterpret_cast<void*>(begin), 0x10000,
                                       MEM_RESERVE | MEM_COMMIT, PAGE_READWRITE)) {
                return static_cast<unsigned char*>(p);
            }
        }
        if (end <= cursor) break;
        cursor = end;
    }
    return nullptr;
}

bool install() {
    if (installed) return true;
    auto* g = game();
    if (!g) return false;
    auto* call_site = g + logic::CALL_SITE;
    auto* site = g + logic::SITE;
    auto* epilogue = g + logic::SKIP_EPILOGUE;
    if (!readable(call_site, sizeof logic::EXPECTED_CALL_SITE)
        || std::memcmp(call_site, logic::EXPECTED_CALL_SITE, sizeof logic::EXPECTED_CALL_SITE) != 0
        || !readable(site, sizeof logic::EXPECTED_SITE)
        || std::memcmp(site, logic::EXPECTED_SITE, sizeof logic::EXPECTED_SITE) != 0
        || !readable(epilogue, sizeof logic::EXPECTED_EPILOGUE)
        || std::memcmp(epilogue, logic::EXPECTED_EPILOGUE, sizeof logic::EXPECTED_EPILOGUE) != 0) {
        AetherfallNameplateGuardDiagnostics[0] = 2;
        return false;
    }
    unsigned char* relay = alloc_near_game(g);
    if (!relay) {
        AetherfallNameplateGuardDiagnostics[0] = 3;
        return false;
    }
    unsigned char patch[logic::PATCH_LEN]{};
    if (!logic::write_jmp_nop3(patch, reinterpret_cast<uintptr_t>(site),
                               reinterpret_cast<uintptr_t>(relay))) {
        VirtualFree(relay, 0, MEM_RELEASE);
        AetherfallNameplateGuardDiagnostics[0] = 3;
        return false;
    }
    const size_t stub_len = logic::emit_stub(
        relay,
        reinterpret_cast<uintptr_t>(g + logic::RESUME_COPY),
        reinterpret_cast<uintptr_t>(epilogue),
        reinterpret_cast<uintptr_t>(&AetherfallNameplateGuardDiagnostics[1]));
    DWORD prior = 0, old = 0, unused = 0;
    if (!VirtualProtect(relay, 0x10000, PAGE_EXECUTE_READ, &prior)) {
        VirtualFree(relay, 0, MEM_RELEASE);
        AetherfallNameplateGuardDiagnostics[0] = 3;
        return false;
    }
    FlushInstructionCache(GetCurrentProcess(), relay, stub_len);
    if (!VirtualProtect(site, logic::PATCH_LEN, PAGE_EXECUTE_READWRITE, &old)) {
        VirtualFree(relay, 0, MEM_RELEASE);
        AetherfallNameplateGuardDiagnostics[0] = 3;
        return false;
    }
    std::memcpy(site, patch, sizeof patch);
    VirtualProtect(site, logic::PATCH_LEN, old, &unused);
    FlushInstructionCache(GetCurrentProcess(), site, logic::PATCH_LEN);
    installed = true;
    AetherfallNameplateGuardDiagnostics[0] = 1;
    return true;
}

#endif // NAMEPLATE_SELF_GUARD_LOGIC_ONLY

} // namespace nameplate_self_guard
