// Expands the native plugin dialog pool from 20 slots (0x20e..0x221) to 65 slots by
// reclaiming the 45 verified-unused expansion slots (0x1bc..0x1e8) inside Game.dll's
// fixed 549-entry dialog pointer table (g_Dialogs at 0x13875c0, valid index 0..0x224).
//
// Why this is 100% crash-free:
//   - Game.dll has ~1,357 inlined GetDialog(id) checks (`cmp eax, 0x224; ja skip; mov [g_Dialogs+id*8]`)
//     and packs unrelated globals immediately after g_Dialogs[0x224] at 0x13886e8.
//   - Slots 0x1bc..0x1e8 sit in the unused enum reserve between in-game dialogs (..0x1bb)
//     and lobby dialogs (0x1ec..0x20d), with zero InitDialogFactory entries and zero RIP-rel
//     references anywhere in Game.dll.
//   - Because every allocated slot is <= 0x224, every native GetDialog, modal/focus check,
//     Escape/click route, AddonDialog::~AddonDialog slot clear (0x635170), and native item
//     tooltip call (0x12e7e0) works natively with zero extra patches.
//   - Only ONE site is patched: AddonDialog::Create slot-search loop at Game.dll + 0x635085
//     (36 stock bytes verified verbatim before writing a 5-byte jump to a near stub).
namespace plugin_dialogs {

constexpr int BASE_FIRST  = 0x20e;
constexpr int BASE_LAST   = 0x221; // 20 stock plugin slots
constexpr int EXTRA_FIRST = 0x1bc;
constexpr int EXTRA_LAST  = 0x1e8; // 45 verified-unused slots inside g_Dialogs[0..0x224]
constexpr int TOTAL_SLOTS = (BASE_LAST - BASE_FIRST + 1) + (EXTRA_LAST - EXTRA_FIRST + 1); // 65

inline bool is_plugin_slot(int id) {
    return (id >= BASE_FIRST && id <= BASE_LAST) || (id >= EXTRA_FIRST && id <= EXTRA_LAST);
}

#ifndef PLUGIN_DIALOGS_LOGIC_ONLY

extern "C" __declspec(dllexport) volatile uintptr_t AetherfallPluginDialogsDiagnostics[4] = {0, TOTAL_SLOTS, 0, 0};
// [0] 0 untried, 1 installed, 2 bytes mismatch, 3 alloc/protect failed
// [1] total capacity (65)
// [2] allocations served from stock pool (0x20e..0x221)
// [3] allocations served from expanded pool (0x1bc..0x1e8)

constexpr size_t CREATE_LOOP_RVA  = 0x635085;
constexpr size_t CREATE_FAIL_RVA  = 0x6350a9;
constexpr size_t CREATE_FOUND_RVA = 0x6350fa;

// Exact 36 bytes at Game.dll + 0x635085..0x6350a9:
//   lea rax,[g_Dialogs+0x20e*8]; lea rcx,[g_Dialogs+0x221*8]; mov esi,0x20e;
//   loop: cmp [rax],rbp; je 0x6350fa; add rax,8; add esi,1; cmp rax,rcx; jle loop
constexpr unsigned char EXPECTED_CREATE_LOOP[36] = {
    0x48, 0x8d, 0x05, 0xa4, 0x35, 0xd5, 0x00,
    0x48, 0x8d, 0x0d, 0x35, 0x36, 0xd5, 0x00,
    0xbe, 0x0e, 0x02, 0x00, 0x00,
    0x48, 0x39, 0x28,
    0x74, 0x5d,
    0x48, 0x83, 0xc0, 0x08,
    0x83, 0xc6, 0x01,
    0x48, 0x3b, 0xc1,
    0x7e, 0xef,
};

bool installed = false;

int __cdecl allocate_slot() {
    auto* g = game();
    if (!g) return -1;
    auto* table = reinterpret_cast<Ptr*>(g + DIALOGS);
    if (!readable(table, size_t(DIALOG_LIMIT + 1) * sizeof(Ptr))) return -1;
    for (int id = BASE_FIRST; id <= BASE_LAST; ++id) {
        if (!table[id]) {
            ++AetherfallPluginDialogsDiagnostics[2];
            return id;
        }
    }
    for (int id = EXTRA_FIRST; id <= EXTRA_LAST; ++id) {
        if (!table[id]) {
            ++AetherfallPluginDialogsDiagnostics[3];
            return id;
        }
    }
    return -1;
}

bool install() {
    if (installed) return true;
    auto* g = game();
    if (!g) return false;
    unsigned char* site = g + CREATE_LOOP_RVA;
    if (!readable(site, sizeof EXPECTED_CREATE_LOOP)
        || std::memcmp(site, EXPECTED_CREATE_LOOP, sizeof EXPECTED_CREATE_LOOP) != 0) {
        AetherfallPluginDialogsDiagnostics[0] = 2;
        return false;
    }
    unsigned char* stub = camera_turn_fix::alloc_near();
    if (!stub) {
        AetherfallPluginDialogsDiagnostics[0] = 3;
        return false;
    }
    auto emit_jmp = [](unsigned char*& at, const unsigned char* target) -> bool {
        const intptr_t d = reinterpret_cast<intptr_t>(target) - reinterpret_cast<intptr_t>(at + 5);
        if (d < INT32_MIN || d > INT32_MAX) return false;
        const int32_t disp = int32_t(d);
        *at++ = 0xe9;
        std::memcpy(at, &disp, 4);
        at += 4;
        return true;
    };

    // Stack at 0x635085 is 16-byte aligned; 6 pushes (-48) + sub rsp, 0x20 (-32) keeps
    // 16-byte alignment with 32 bytes shadow space for Win64 ABI call to allocate_slot().
    unsigned char* p = stub;
    static const unsigned char prolog[] = {
        0x51, 0x52, 0x41, 0x50, 0x41, 0x51, 0x41, 0x52, 0x41, 0x53, // push rcx,rdx,r8,r9,r10,r11
        0x48, 0x83, 0xec, 0x20,                                     // sub rsp, 0x20
        0x48, 0xb8,                                                 // mov rax, imm64
    };
    std::memcpy(p, prolog, sizeof prolog); p += sizeof prolog;
    const void* fn = reinterpret_cast<const void*>(&allocate_slot);
    std::memcpy(p, &fn, 8); p += 8;
    static const unsigned char epilog[] = {
        0xff, 0xd0,                                                 // call rax
        0x48, 0x83, 0xc4, 0x20,                                     // add rsp, 0x20
        0x41, 0x5b, 0x41, 0x5a, 0x41, 0x59, 0x41, 0x58, 0x5a, 0x59, // pop r11..rcx
        0x89, 0xc6,                                                 // mov esi, eax
        0x85, 0xf6,                                                 // test esi, esi
        0x79, 0x05,                                                 // jns +5 (skip fail jmp)
    };
    std::memcpy(p, epilog, sizeof epilog); p += sizeof epilog;
    if (!emit_jmp(p, g + CREATE_FAIL_RVA) || !emit_jmp(p, g + CREATE_FOUND_RVA)) {
        VirtualFree(stub, 0, MEM_RELEASE);
        AetherfallPluginDialogsDiagnostics[0] = 3;
        return false;
    }

    DWORD prior = 0, old = 0, unused = 0;
    if (!VirtualProtect(stub, 0x10000, PAGE_EXECUTE_READ, &prior)) {
        VirtualFree(stub, 0, MEM_RELEASE);
        AetherfallPluginDialogsDiagnostics[0] = 3;
        return false;
    }
    FlushInstructionCache(GetCurrentProcess(), stub, size_t(p - stub));

    const intptr_t entry_disp = reinterpret_cast<intptr_t>(stub) - reinterpret_cast<intptr_t>(site + 5);
    if (entry_disp < INT32_MIN || entry_disp > INT32_MAX) {
        VirtualFree(stub, 0, MEM_RELEASE);
        AetherfallPluginDialogsDiagnostics[0] = 3;
        return false;
    }
    if (!VirtualProtect(site, sizeof EXPECTED_CREATE_LOOP, PAGE_EXECUTE_READWRITE, &old)) {
        VirtualFree(stub, 0, MEM_RELEASE);
        AetherfallPluginDialogsDiagnostics[0] = 3;
        return false;
    }
    const int32_t d32 = int32_t(entry_disp);
    site[0] = 0xe9;
    std::memcpy(site + 1, &d32, 4);
    std::memset(site + 5, 0x90, sizeof EXPECTED_CREATE_LOOP - 5);
    VirtualProtect(site, sizeof EXPECTED_CREATE_LOOP, old, &unused);
    FlushInstructionCache(GetCurrentProcess(), site, sizeof EXPECTED_CREATE_LOOP);

    installed = true;
    AetherfallPluginDialogsDiagnostics[0] = 1;
    return true;
}

#endif // PLUGIN_DIALOGS_LOGIC_ONLY
} // namespace plugin_dialogs
