// Asmodian 5.x-style customization runtime hooks for Aion 4.8 NA x64 (included by aetherfall_core.cpp):
//   1. Expanded Asmodian skin color hue wheel (DlgCreateCharFace FUN_106a5b70, RVA 0x6A6346):
//      Repoints `movss xmm5, [rip + 0x6870A6]` (0xD2D3F4 = 84.0f) to existing read-only 10.0f
//      at 0xD1F9AC (disp32 0x0067965E), widening Asmodian skin hue from 84..270 deg to 10..270 deg
//      in both Character Creation and Plastic Surgery while preserving canonical bin64/Game.dll on disk.
//   2. Per-character Asmodian back mane & tail hide gates driven by the unused 66th appearance byte
//      look[0x41] (PlayerChar + 0x28D, UI3DView + 0x3A1, g_CustomizeLook + 0x41 at 0x1328071):
//      Hooks all four [model + 0x4A0] == 0 checks (World/Creator 0x2669E1 / 0x266A59,
//      UI3DView Paperdoll/Wardrobe/Portraits 0x48922A / 0x4892D3) with leaf 23-byte stubs that
//      preserve every register and treat (([model + 0x4A0] != 0) || ((look[0x41] & 1) != 0))
//      as hidden, matching listed 4.8 outfits whether clothed or unarmored.
//   3. Native UI controls (created dynamically via portrait_view::CREATE_WIDGET — zero PAK/Game.dll disk edits):
//      - Character Creation & Plastic Surgery: `Body Details` tab (DlgCreateCharBodyDetail 0x20C, vtable 0xC921B8,
//        ui/ui_loginstage.xml create_char_body_detail_dialog), `v5_check` checkbox `af_hide_mane_creator` inside
//        the 306x70 buttons container directly below `random` ([d+0x5d8], y=47..66 < 70), shown for Asmodians only.
//      - Options -> Game Options -> Character (DlgGlobalOption 0xF8, vtable 0xCA4C48, chaining cleanly to
//        AionGraphicsMenu): `v5_check` checkbox `af_hide_mane_opt` below `cb_hide_guild_emblem`,
//        sending backward-compatible CM_CUSTOM_SETTINGS (0x40 | (hide ? 0x10 : 0)) via 0x344CF0 on Apply/OK.
//      - Live refresh: change-driven sync on self PlayerChar + 0x28D refreshes the world character (0x2668B0)
//        and Wardrobe/Paperdoll UI3DViews (dialog 0x110 -> 0x4890A0) immediately when toggled via Options,
//        Wardrobe, or `.mane`.
#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <cstring>

#ifndef ASMODIAN_CUSTOM_LOGIC_ONLY
// Read-only telemetry: [0]=installed_mask (0x1F = all 5 patches active), [1]=creator_box_ready,
// [2]=option_box_ready, [3]=last_self_hide, [4]=creator_toggles, [5]=option_sends.
extern "C" __declspec(dllexport) volatile uintptr_t AetherfallAsmodianDiagnostics[6] = {0, 0, 0, 0, 0, 0};
#endif

namespace asmodian_custom {

namespace logic {

constexpr size_t RVA_SKIN_HUE_INSTR       = 0x6a6346;
constexpr size_t RVA_SKIN_HUE_DISP        = 0x6a634a;
constexpr uint32_t STOCK_SKIN_HUE_DISP    = 0x006870a6u;  // 0x6A634E + 0x6870A6 = 0xD2D3F4 (84.0f)
constexpr uint32_t NEW_SKIN_HUE_DISP      = 0x0067965eu;  // 0x6A634E + 0x67965E = 0xD1F9AC (10.0f)
constexpr size_t RVA_CONST_84F            = 0xd2d3f4;
constexpr size_t RVA_CONST_10F            = 0xd1f9ac;

constexpr size_t RVA_WORLD_TAIL_GATE      = 0x2669e1;
constexpr size_t RVA_WORLD_MANE_GATE      = 0x266a59;
constexpr size_t RVA_VIEW_TAIL_GATE       = 0x48922a;
constexpr size_t RVA_VIEW_MANE_GATE       = 0x4892d3;

constexpr size_t RVA_BODY_DETAIL_VTABLE   = 0xc921b8;
constexpr size_t RVA_BODY_DETAIL_CMD      = 0x6ab9c0;
constexpr int    DIALOG_BODY_DETAIL       = 0x20c;
constexpr int    DIALOG_CREATE_MENU_RIGHT = 0x204;  // Game.dll + 0x58f6b4 (dlg_create_char_menu_right)

constexpr size_t RVA_GLOBAL_OPT_VTABLE    = 0xca4c48;
constexpr size_t RVA_GLOBAL_OPT_CMD       = 0x6f8650;
constexpr size_t RVA_GLOBAL_OPT_LOAD      = 0x6fca60;
constexpr int    DIALOG_GLOBAL_OPT        = 0xf8;
constexpr int    DIALOG_PAPERDOLL         = 0x110;

// DlgGlobalOption::ApplyHelper (0x6fd620) updates CVars in memory without calling
// ISystem::SaveConfiguration ([0x1311088] + 0x3d8 -> CrySystem.dll 0x4f8e0). Stock
// Game.dll calls it only from SaveAllSettings (0x6a7c0 -> 0x6a7e7) on logout/quit,
// so closing unexpectedly after Apply/OK drops system.cfg & SystemOptionGraphics.cfg.
constexpr size_t RVA_ISYSTEM               = 0x1311088;
constexpr size_t VTBL_ISYSTEM_SAVE_CONFIG  = 0x3d8;
constexpr size_t RVA_SAVE_ALL_CONFIG_CALL  = 0x6a7d8;
constexpr unsigned char EXPECTED_SAVE_ALL_CONFIG_CALL[21] = {
    0x48, 0x8b, 0x0d, 0xa9, 0x68, 0x2a, 0x01,  // mov rcx, [rip + 0x12a68a9] (0x1311088)
    0x48, 0x85, 0xc9,                          // test rcx, rcx
    0x74, 0x09,                                // je +9
    0x48, 0x8b, 0x01,                          // mov rax, [rcx]
    0xff, 0x90, 0xd8, 0x03, 0x00, 0x00         // call [rax + 0x3d8]
};

// UIDialog::vtbl+0x2d0 (0x4afe10) returns [dialog + 0x348] (UIScreen* widget-registry owner);
// UIWidget/UIContainer/UIGrid::vtbl+0x2d0 (0x5ad910) recurses up [widget + 0x290] until UIDialog.
// CREATE_WIDGET (0x58a190) passes R8 to RegisterWidget (0x53d5d0), and REMOVE_WIDGET (0x53d700)
// takes that same UIScreen* in RCX, reading the std::map sentinel at [screen + 0x70].
constexpr size_t RVA_DIALOG_GET_OWNER           = 0x4afe10;
constexpr size_t RVA_WIDGET_GET_OWNER           = 0x5ad910;
constexpr size_t RVA_CONTAINER_VTABLE           = 0xc55f38;
constexpr size_t RVA_GRID_VTABLE                = 0xc46578;
constexpr size_t RVA_BODY_DETAIL_STORE_RANDOM   = 0x6ab706;
constexpr size_t RVA_REGISTER_HEAD_READ         = 0x53d5e0;
constexpr size_t RVA_REMOVE_HEAD_READ           = 0x53d719;
constexpr size_t SCREEN_MAP_HEAD_OFF            = 0x70;
constexpr unsigned char EXPECTED_DIALOG_GET_OWNER[8] = {
    0x48, 0x8b, 0x81, 0x48, 0x03, 0x00, 0x00, 0xc3
};
constexpr unsigned char EXPECTED_WIDGET_GET_OWNER[25] = {
    0x48, 0x8b, 0x89, 0x90, 0x02, 0x00, 0x00, 0x48, 0x85, 0xc9, 0x74, 0x0a,
    0x48, 0x8b, 0x01, 0x48, 0xff, 0xa0, 0xd0, 0x02, 0x00, 0x00, 0x33, 0xc0, 0xc3
};
constexpr unsigned char EXPECTED_BODY_DETAIL_STORE_RANDOM[7] = {
    0x48, 0x89, 0x83, 0xd8, 0x05, 0x00, 0x00
};
constexpr unsigned char EXPECTED_REGISTER_HEAD_READ[4] = {0x4c, 0x8b, 0x49, 0x70};
constexpr unsigned char EXPECTED_REMOVE_HEAD_READ[4]   = {0x4c, 0x8b, 0x41, 0x70};

// ui/ui_loginstage.xml create_char_body_detail_dialog buttons container is 306x70 with
// `random` at frame="46,14,100,25" and `reset` at frame="150,14,100,25" (sliders container is only
// 465px tall with create_slide_body_12 ending at y=462, which clipped y>465 completely).
// `v5_check` is the live checkbox preset in ui/ui_preload.xml (v4_check does not exist in 4.8).
constexpr wchar_t CREATOR_BOX_XML[] =
    L"<Widget font=\"default\" font_size=\"12\" frame=\"46,47,204,19\" name=\"af_hide_mane_creator\" "
    L"preset=\"v5_check\" style=\"checkbox\" text_color=\"0.875,0.914,0.941,1.0\" "
    L"text_offset=\"5,0\" text_shade=\"True\" type=\"button\" valign=\"middle\"/>";

constexpr wchar_t OPTION_BOX_XML[] =
    L"<Widget font=\"v3_option\" frame=\"45,406,240,19\" name=\"af_hide_mane_opt\" "
    L"preset=\"v5_check\" style=\"checkbox\" text_offset=\"5,0\" type=\"button\" valign=\"middle\"/>";

struct BoxRect { double x, y, w, h; };

constexpr BoxRect compute_creator_box_rect(BoxRect random_btn){
    const double s = random_btn.w / 100.0;
    return BoxRect{random_btn.x, random_btn.y + random_btn.h + 8.0 * s, 204.0 * s, 19.0 * s};
}

// Stock ui_loginstage.xml places button_menu_1..4 at frame="37,Y,133,32" inside the 170-wide
// right dialog with halign="right" text_offset="24,0", leaving only 109 units for "Customize Face".
// Widening to x=0, w=parent_w yields 146 units while keeping the 24-unit right margin identical.
constexpr BoxRect compute_menu_right_btn_rect(BoxRect btn, double parent_w){
    return BoxRect{0.0, btn.y, parent_w, btn.h};
}

constexpr size_t RVA_ATTACH_MANE_WORLD    = 0x2668b0;
constexpr size_t RVA_ATTACH_MANE_VIEW     = 0x4890a0;
constexpr size_t RVA_APPLY_CUSTOM_LOOK    = 0x308e50;
constexpr size_t RVA_SEND_CUSTOM_SETTINGS = 0x344cf0;

constexpr size_t RVA_CUSTOMIZE_MGR        = 0x1327ac0;
constexpr size_t RVA_CUSTOMIZE_RACE       = 0x1328024;
constexpr size_t RVA_CUSTOMIZE_HIDE_MANE  = 0x1328071;  // g_CustomizeLook (0x1328030) + 0x41
constexpr size_t RVA_CUSTOMIZE_ENTITIES   = 0x1329310;
constexpr size_t RVA_NET_MGR              = 0x1313948;
constexpr size_t RVA_WORLD                = 0x130c5d0;

constexpr size_t CHAR_MODEL_ID            = 0x34;
constexpr size_t CHAR_LOOK                = 0x24c;
constexpr size_t CHAR_HIDE_MANE           = 0x28d;  // CHAR_LOOK + 0x41
constexpr size_t VIEW_MODEL_ID            = 0x348;
constexpr size_t VIEW_LOOK                = 0x360;
constexpr size_t VIEW_HIDE_MANE           = 0x3a1;  // VIEW_LOOK + 0x41
constexpr size_t VIEW_DIRTY               = 0x610;

constexpr uint32_t HIDE_ASMODIAN_MANE     = 0x10u;
constexpr uint32_t MANE_ONLY_UPDATE       = 0x40u;

constexpr size_t GATE_PATCH_LEN           = 13;
constexpr size_t GATE_STUB_LEN            = 23;

constexpr unsigned char EXPECTED_SKIN_HUE[8] = {
    0xf3, 0x0f, 0x10, 0x2d, 0xa6, 0x70, 0x68, 0x00
};
constexpr unsigned char EXPECTED_WORLD_TAIL[15] = {
    0x48, 0x8b, 0x8b, 0x38, 0x12, 0x00, 0x00, 0x39, 0xb1, 0xa0, 0x04, 0x00, 0x00, 0x75, 0x28
};
constexpr unsigned char EXPECTED_WORLD_MANE[19] = {
    0x48, 0x8b, 0xbb, 0x38, 0x12, 0x00, 0x00, 0x39, 0xb7, 0xa0, 0x04, 0x00, 0x00, 0x0f, 0x85, 0xb0, 0x00, 0x00, 0x00
};
constexpr unsigned char EXPECTED_VIEW_TAIL[15] = {
    0x48, 0x8b, 0x8f, 0x80, 0x04, 0x00, 0x00, 0x39, 0xa9, 0xa0, 0x04, 0x00, 0x00, 0x75, 0x2c
};
constexpr unsigned char EXPECTED_VIEW_MANE[19] = {
    0x48, 0x8b, 0xb7, 0x80, 0x04, 0x00, 0x00, 0x39, 0xae, 0xa0, 0x04, 0x00, 0x00, 0x0f, 0x85, 0x96, 0x00, 0x00, 0x00
};

inline bool is_asmodian_model(int model){
    return model == 100002 || model == 100003;
}

inline uint32_t build_mane_settings_packet(bool hide){
    return MANE_ONLY_UPDATE | (hide ? HIDE_ASMODIAN_MANE : 0u);
}

// Emits a 23-byte leaf trampoline preserving all registers (except the original model-load register
// and EFLAGS): runs the original 13-byte load+cmp; if non-zero (outfit hides mane/tail) returns
// with ZF=0; otherwise executes `test byte ptr [owner + look_off], 1` so ZF=0 iff look[0x41] bit 0 is set.
inline void emit_gate_stub(unsigned char* out, const unsigned char* orig13, bool is_view){
    std::memcpy(out, orig13, GATE_PATCH_LEN);
    out[13] = 0x75;  // jne +7 (skip test -> ret, preserving ZF=0)
    out[14] = 0x07;
    if(!is_view){
        // test byte ptr [rbx + 0x28D], 1
        static const unsigned char test_char[7] = {0xf6, 0x83, 0x8d, 0x02, 0x00, 0x00, 0x01};
        std::memcpy(out + 15, test_char, sizeof(test_char));
    }else{
        // test byte ptr [rdi + 0x3A1], 1
        static const unsigned char test_view[7] = {0xf6, 0x87, 0xa1, 0x03, 0x00, 0x00, 0x01};
        std::memcpy(out + 15, test_view, sizeof(test_view));
    }
    out[22] = 0xc3;  // ret
}

inline bool write_call_patch(unsigned char* dst, const unsigned char* site_addr, const unsigned char* stub){
    const intptr_t delta = reinterpret_cast<intptr_t>(stub) - (reinterpret_cast<intptr_t>(site_addr) + 5);
    if(delta < INT32_MIN || delta > INT32_MAX)return false;
    dst[0] = 0xe8;
    const int32_t rel = static_cast<int32_t>(delta);
    std::memcpy(dst + 1, &rel, sizeof(rel));
    std::memset(dst + 5, 0x90, GATE_PATCH_LEN - 5);
    return true;
}

}  // namespace logic

#ifndef ASMODIAN_CUSTOM_LOGIC_ONLY

namespace detail {

constexpr int COMBOBOX_TYPE = 0x2006;

unsigned char* stub_page = nullptr;
uintptr_t installed_mask = 0;

struct CreatorState {
    Ptr owner = nullptr;
    Ptr anchor = nullptr;
    Ptr container = nullptr;
    Ptr box = nullptr;
    Rect anchorRect{};
    int lastRace = -1;
    int lastHide = -1;
    int attempts = 0;
    bool laidOut = false;
} creator;

struct OptionState {
    Ptr owner = nullptr;
    Ptr anchor = nullptr;
    Ptr container = nullptr;
    Ptr box = nullptr;
    Rect anchorRect{};
    int lastAsmo = -1;
    int attempts = 0;
    int hookAttempts = 0;
    bool hooked = false;
    bool laidOut = false;
} opt;

struct CreateMenuRightState {
    Ptr owner = nullptr;
    double lastParentW = 0.0;
    bool lastShown = false;
    unsigned appliedMask = 0;
} menu_right;

Ptr last_self_char = nullptr;
int last_self_hide = -1;

inline void show_widget(Ptr w, bool on){
    if(w && shown(w) != on)method<void(*)(Ptr, uint64_t, int)>(w, on ? 0xd0 : 0xd8)(w, 1, 0);
}

inline int is_checked(Ptr w){
    return w ? method<int(*)(Ptr)>(w, 0x5a8)(w) : 0;
}

inline void set_checked(Ptr w, int value){
    if(w && is_checked(w) != (value ? 1 : 0))method<void(*)(Ptr, int)>(w, 0x598)(w, value ? 1 : 0);
}

inline void set_text(Ptr w, const wchar_t* value){
    if(w)method<void(*)(Ptr, const wchar_t*)>(w, 0x290)(w, mod_text::label(value));
}

inline void set_rect(Ptr w, const Rect& r){
    const auto& old = field<Rect>(w, 0x50);
    if(old.x != r.x || old.y != r.y || old.w != r.w || old.h != r.h)
        method<SetRectFn>(w, SET_RECT)(w, &r);
}

inline Ptr create_checkbox(Ptr parent, const char* name, const wchar_t* xml, const wchar_t* label){
    if(!parent || !readable(parent, 0x2a8))return nullptr;
    if(Ptr existing = direct_child(parent, name)){
        if(readable(existing, 0x2a8) && method<int(*)(Ptr)>(existing, 0x10)(existing) == BUTTON
           && field<Ptr>(existing, 0x290) == parent){
            set_text(existing, label);
            return existing;
        }
    }
    // Resolve the dialog's UIScreen* widget-registry owner (vtbl+0x2d0 -> [UIDialog + 0x348]),
    // matching portrait_view::get and UIDialog::CreateCloseButton (0x4ad938). Passing UIDialog*
    // directly into CREATE_WIDGET/REMOVE_WIDGET crashes at 0x53d5ed because [UIDialog + 0x70] is null.
    Ptr screen = method<Ptr(*)(Ptr)>(parent, 0x2d0)(parent);
    if(!screen || !readable(screen, logic::SCREEN_MAP_HEAD_OFF + sizeof(Ptr)))return nullptr;
    Ptr map_head = field<Ptr>(screen, logic::SCREEN_MAP_HEAD_OFF);
    if(!map_head || !readable(map_head, 0x30))return nullptr;
    portrait_view::Document doc;
    if(!native<int(*)(Ptr, const wchar_t*)>(portrait_view::DOC_PARSE)(doc.bytes, xml)
       || !field<Ptr>(doc.bytes, 0))return nullptr;
    Ptr created = native<Ptr(*)(Ptr, Ptr, Ptr, Ptr)>(portrait_view::CREATE_WIDGET)(
        game() + portrait_view::LOADER, field<Ptr>(doc.bytes, 0), screen, parent);
    if(!created || !readable(created, 0x2a8))return nullptr;
    if(method<int(*)(Ptr)>(created, 0x10)(created) != BUTTON || field<Ptr>(created, 0x290) != parent){
        native<void(*)(Ptr, Ptr)>(portrait_view::REMOVE_WIDGET)(screen, created);
        return nullptr;
    }
    set_text(created, label);
    return created;
}

inline Ptr self_player_char(){
    Ptr world = game() + logic::RVA_WORLD;
    if(!readable(world, sizeof(Ptr)))return nullptr;
    Ptr entity = method<Ptr(*)(Ptr)>(world, 0x1e0)(world);
    if(!readable(entity, sizeof(Ptr)))return nullptr;
    Ptr components = method<Ptr(*)(Ptr)>(entity, 0xc0)(entity);
    if(!readable(components, sizeof(Ptr)))return nullptr;
    Ptr ch = nullptr;
    method<void(*)(Ptr, int, Ptr*)>(components, 0x50)(components, 2, &ch);
    if(!ch || !readable(ch, 0x1240))return nullptr;
    return ch;
}

inline bool self_is_asmodian(Ptr ch){
    return ch && logic::is_asmodian_model(field<int>(ch, logic::CHAR_MODEL_ID));
}

inline bool self_hide_mane(Ptr ch){
    return self_is_asmodian(ch) && (field<uint8_t>(ch, logic::CHAR_HIDE_MANE) & 1) != 0;
}

inline unsigned char* alloc_near_page(unsigned char* g){
    if(stub_page)return stub_page;
    SYSTEM_INFO si{};
    GetSystemInfo(&si);
    const uintptr_t gran = si.dwAllocationGranularity ? si.dwAllocationGranularity : 0x10000u;
    const uintptr_t base = reinterpret_cast<uintptr_t>(g);
    const uintptr_t lo = base > 0x70000000u ? base - 0x70000000u : gran;
    const uintptr_t hi = base + 0x70000000u;
    auto try_range = [&](uintptr_t start, uintptr_t end) -> unsigned char* {
        for(uintptr_t addr = (start + gran - 1) & ~(gran - 1); addr < end;){
            MEMORY_BASIC_INFORMATION mbi{};
            if(!VirtualQuery(reinterpret_cast<void*>(addr), &mbi, sizeof(mbi)))break;
            if(mbi.State == MEM_FREE && mbi.RegionSize >= 0x1000){
                if(void* p = VirtualAlloc(reinterpret_cast<void*>(addr), 0x1000, MEM_COMMIT | MEM_RESERVE, PAGE_EXECUTE_READWRITE))
                    return static_cast<unsigned char*>(p);
            }
            const uintptr_t next = reinterpret_cast<uintptr_t>(mbi.BaseAddress) + mbi.RegionSize;
            if(next <= addr)break;
            addr = (next + gran - 1) & ~(gran - 1);
        }
        return nullptr;
    };
    stub_page = try_range(base + 0x2000000u, hi);
    if(!stub_page)stub_page = try_range(lo, base);
    return stub_page;
}

inline bool patch_skin_hue(unsigned char* g){
    unsigned char* site = g + logic::RVA_SKIN_HUE_INSTR;
    unsigned char* c84  = g + logic::RVA_CONST_84F;
    unsigned char* c10  = g + logic::RVA_CONST_10F;
    if(!readable(site, 8) || !readable(c84, 4) || !readable(c10, 4))return false;
    float v84 = 0.0f, v10 = 0.0f;
    std::memcpy(&v84, c84, sizeof(v84));
    std::memcpy(&v10, c10, sizeof(v10));
    if(v84 != 84.0f || v10 != 10.0f)return false;
    uint32_t cur = 0;
    std::memcpy(&cur, site + 4, sizeof(cur));
    if(cur == logic::NEW_SKIN_HUE_DISP && !std::memcmp(site, logic::EXPECTED_SKIN_HUE, 4))return true;
    if(std::memcmp(site, logic::EXPECTED_SKIN_HUE, sizeof(logic::EXPECTED_SKIN_HUE)))return false;
    DWORD old = 0;
    if(!VirtualProtect(site + 4, sizeof(uint32_t), PAGE_EXECUTE_READWRITE, &old))return false;
    std::memcpy(site + 4, &logic::NEW_SKIN_HUE_DISP, sizeof(uint32_t));
    DWORD unused = 0;
    VirtualProtect(site + 4, sizeof(uint32_t), old, &unused);
    FlushInstructionCache(GetCurrentProcess(), site, 8);
    return true;
}

inline bool patch_gate(unsigned char* g, size_t rva, const unsigned char* expected, size_t expected_len,
                       bool is_view, unsigned char* stub){
    unsigned char* site = g + rva;
    if(!readable(site, expected_len))return false;
    if(site[0] == 0xe8){
        // Already patched on an earlier pass.
        return true;
    }
    if(std::memcmp(site, expected, expected_len))return false;
    logic::emit_gate_stub(stub, expected, is_view);
    unsigned char patch[logic::GATE_PATCH_LEN]{};
    if(!logic::write_call_patch(patch, site, stub))return false;
    DWORD old = 0;
    if(!VirtualProtect(site, logic::GATE_PATCH_LEN, PAGE_EXECUTE_READWRITE, &old))return false;
    std::memcpy(site, patch, logic::GATE_PATCH_LEN);
    DWORD unused = 0;
    VirtualProtect(site, logic::GATE_PATCH_LEN, old, &unused);
    FlushInstructionCache(GetCurrentProcess(), site, logic::GATE_PATCH_LEN);
    return true;
}

inline void refresh_creator_pedestal(){
    if(global<int>(logic::RVA_CUSTOMIZE_RACE) != 1)return;
    native<void(*)(Ptr, uint8_t)>(logic::RVA_APPLY_CUSTOM_LOOK)(game() + logic::RVA_CUSTOMIZE_MGR, 0);
    // Entity index 0x42 = Asmodian customization pedestal (FUN_10308e50: (_DAT_11328024 == 1) + 0x41).
    Ptr ent = *reinterpret_cast<Ptr*>(game() + logic::RVA_CUSTOMIZE_ENTITIES + size_t(0x42) * 8);
    if(!ent || !readable(ent, sizeof(Ptr)))return;
    Ptr components = method<Ptr(*)(Ptr)>(ent, 0xc0)(ent);
    if(!components || !readable(components, sizeof(Ptr)))return;
    Ptr pedestal = nullptr;
    method<void(*)(Ptr, int, Ptr*)>(components, 0x50)(components, 1, &pedestal);
    if(pedestal && readable(pedestal, 0x1240)){
        native<void(*)(Ptr)>(logic::RVA_ATTACH_MANE_WORLD)(pedestal);
    }
}

inline void refresh_paperdoll_views(Ptr ch, bool hide){
    Ptr paper = dialog(logic::DIALOG_PAPERDOLL);
    if(!paper || !readable(paper, 0x540))return;
    const int model = field<int>(ch, logic::CHAR_MODEL_ID);
    for(size_t off : {size_t(0x528), size_t(0x530)}){
        Ptr view = field<Ptr>(paper, off);
        if(!view || !readable(view, VIEW3D_BYTES))continue;
        if(field<int>(view, logic::VIEW_MODEL_ID) != model)continue;
        // Guard against Companion Recruitment preview (which borrows dialog 0x110 for a bot's look).
        if(std::memcmp(static_cast<const unsigned char*>(view) + logic::VIEW_LOOK,
                       static_cast<const unsigned char*>(ch) + logic::CHAR_LOOK, 0x3e) != 0)continue;
        field<uint8_t>(view, logic::VIEW_HIDE_MANE) = hide ? 1 : 0;
        native<void(*)(Ptr)>(logic::RVA_ATTACH_MANE_VIEW)(view);
        field<int>(view, logic::VIEW_DIRTY) = 1;
    }
}

inline void layout_creator(){
    if(!creator.box || !creator.anchor)return;
    const Rect r = field<Rect>(creator.anchor, 0x50);
    const double s = r.w / 100.0;
    if(!std::isfinite(s) || s <= 0.0)return;
    const logic::BoxRect b = logic::compute_creator_box_rect(logic::BoxRect{r.x, r.y, r.w, r.h});
    set_rect(creator.box, Rect{b.x, b.y, b.w, b.h});
    creator.anchorRect = r;
    creator.laidOut = true;
}

inline void poll_create_menu_right(){
    Ptr d = dialog(logic::DIALOG_CREATE_MENU_RIGHT);
    if(d != menu_right.owner){
        menu_right = CreateMenuRightState{};
        menu_right.owner = d;
    }
    if(!d || !readable(d, 0x2a8))return;
    const bool is_shown = shown(d);
    const Rect pr = field<Rect>(d, 0x50);
    if(!std::isfinite(pr.w) || pr.w <= 0.0)return;
    if(menu_right.appliedMask == 0x0fu && pr.w == menu_right.lastParentW && is_shown == menu_right.lastShown)return;
    if(!is_shown && menu_right.appliedMask == 0x0fu && pr.w == menu_right.lastParentW)return;
    static const char* const kButtons[4] = {
        "button_menu_1", "button_menu_2", "button_menu_3", "button_menu_4"
    };
    unsigned mask = 0;
    for(size_t i = 0; i < 4; ++i){
        Ptr btn = direct_child(d, kButtons[i]);
        if(!btn || !readable(btn, 0x2a8))continue;
        if(method<int(*)(Ptr)>(btn, 0x10)(btn) != BUTTON || field<Ptr>(btn, 0x290) != d)continue;
        const Rect br = field<Rect>(btn, 0x50);
        const logic::BoxRect nb = logic::compute_menu_right_btn_rect(logic::BoxRect{br.x, br.y, br.w, br.h}, pr.w);
        set_rect(btn, Rect{nb.x, nb.y, nb.w, nb.h});
        mask |= (1u << i);
    }
    menu_right.lastParentW = pr.w;
    menu_right.lastShown = is_shown;
    menu_right.appliedMask = mask;
}

inline void poll_creator(){
    Ptr d = dialog(logic::DIALOG_BODY_DETAIL);
    if(d != creator.owner){
        creator = CreatorState{};
        creator.owner = d;
        AetherfallAsmodianDiagnostics[1] = 0;
    }
    if(!d)return;
    if(!creator.box){
        if(creator.attempts >= 60 || !readable(d, 0x5e8))return;
        ++creator.attempts;
        Ptr randomBtn = resolve_widget(d, "random", BUTTON);
        if(!randomBtn || randomBtn != field<Ptr>(d, 0x5d8))return;
        Ptr container = field<Ptr>(randomBtn, 0x290);
        if(!container || !hook(d))return;
        Ptr box = create_checkbox(container, "af_hide_mane_creator", logic::CREATOR_BOX_XML, L"Hide Back Mane");
        if(!box)return;
        creator.anchor = randomBtn;
        creator.container = container;
        creator.box = box;
        AetherfallAsmodianDiagnostics[1] = 1;
        layout_creator();
    }
    if(!creator.box || !creator.anchor)return;
    const Rect r = field<Rect>(creator.anchor, 0x50);
    if(!creator.laidOut || r.x != creator.anchorRect.x || r.y != creator.anchorRect.y
       || r.w != creator.anchorRect.w || r.h != creator.anchorRect.h){
        layout_creator();
    }
    const int race = global<int>(logic::RVA_CUSTOMIZE_RACE);
    const int hide = (global<uint8_t>(logic::RVA_CUSTOMIZE_HIDE_MANE) & 1) != 0 ? 1 : 0;
    if(race != creator.lastRace){
        show_widget(creator.box, race == 1);
        creator.lastRace = race;
    }
    if(hide != creator.lastHide){
        set_checked(creator.box, hide);
        creator.lastHide = hide;
    }
}

inline void layout_option(){
    if(!opt.box || !opt.anchor)return;
    const Rect r = field<Rect>(opt.anchor, 0x50);
    const double s = r.w / 108.0;
    if(!std::isfinite(s) || s <= 0.0)return;
    // Align left edge with cb_show_name_me (XML x=45 = 240-195) and match 30px row pitch below cb_hide_guild_emblem.
    set_rect(opt.box, Rect{r.x - 195.0 * s, r.y + r.h + 8.0 * s, 240.0 * s, 19.0 * s});
    opt.anchorRect = r;
    opt.laidOut = true;
}

inline void sync_option_from_self(){
    if(!opt.box)return;
    Ptr ch = self_player_char();
    const bool asmo = self_is_asmodian(ch);
    show_widget(opt.box, asmo);
    opt.lastAsmo = asmo ? 1 : 0;
    if(asmo)set_checked(opt.box, self_hide_mane(ch) ? 1 : 0);
}

inline void poll_option(){
    Ptr d = dialog(logic::DIALOG_GLOBAL_OPT);
    if(d != opt.owner){
        opt = OptionState{};
        opt.owner = d;
        AetherfallAsmodianDiagnostics[2] = 0;
    }
    if(!d)return;
    if(!opt.hooked && opt.hookAttempts < 60 && readable(d, 0x5d0)){
        ++opt.hookAttempts;
        opt.hooked = hook(d);
    }
    if(!opt.box){
        if(opt.attempts >= 60 || !readable(d, 0x5d0))return;
        ++opt.attempts;
        Ptr cb = resolve_widget(d, "cb_hide_guild_emblem", COMBOBOX_TYPE);
        if(!cb)return;
        Ptr page = field<Ptr>(cb, 0x290);
        if(!page || (!opt.hooked && !(opt.hooked = hook(d))))return;
        Ptr box = create_checkbox(page, "af_hide_mane_opt", logic::OPTION_BOX_XML, L"Hide Back Mane");
        if(!box)return;
        opt.anchor = cb;
        opt.container = page;
        opt.box = box;
        AetherfallAsmodianDiagnostics[2] = 1;
        layout_option();
        sync_option_from_self();
    }
    if(!opt.box || !opt.anchor)return;
    const Rect r = field<Rect>(opt.anchor, 0x50);
    if(!opt.laidOut || r.x != opt.anchorRect.x || r.y != opt.anchorRect.y
       || r.w != opt.anchorRect.w || r.h != opt.anchorRect.h){
        layout_option();
    }
    const int asmo = self_is_asmodian(self_player_char()) ? 1 : 0;
    if(asmo != opt.lastAsmo)sync_option_from_self();
}

inline void sync_self_live(){
    Ptr ch = self_player_char();
    if(!ch){
        last_self_char = nullptr;
        last_self_hide = -1;
        return;
    }
    if(!self_is_asmodian(ch)){
        last_self_char = ch;
        last_self_hide = 0;
        return;
    }
    const int hide = self_hide_mane(ch) ? 1 : 0;
    const bool same_char = (ch == last_self_char);
    if(same_char && hide == last_self_hide){
        // Keep visible Paperdoll/Wardrobe preview in sync if it was initialized before SM_PLAYER_INFO settled.
        if(Ptr paper = dialog(logic::DIALOG_PAPERDOLL); paper && readable(paper, 0x540) && shown(paper)){
            const uint8_t want = hide ? 1 : 0;
            bool mismatch = false;
            for(size_t off : {size_t(0x528), size_t(0x530)}){
                Ptr view = field<Ptr>(paper, off);
                if(view && readable(view, VIEW3D_BYTES)
                   && field<int>(view, logic::VIEW_MODEL_ID) == field<int>(ch, logic::CHAR_MODEL_ID)
                   && (field<uint8_t>(view, logic::VIEW_HIDE_MANE) & 1) != want){
                    mismatch = true;
                    break;
                }
            }
            if(mismatch)refresh_paperdoll_views(ch, hide != 0);
        }
        return;
    }
    last_self_char = ch;
    last_self_hide = hide;
    AetherfallAsmodianDiagnostics[3] = uintptr_t(hide);
    if(same_char){
        native<void(*)(Ptr)>(logic::RVA_ATTACH_MANE_WORLD)(ch);
    }
    refresh_paperdoll_views(ch, hide != 0);
    if(opt.owner && shown(opt.owner) && opt.box)set_checked(opt.box, hide);
}

inline void flush_system_configuration(){
    if(!image)return;
    Ptr sys = global<Ptr>(logic::RVA_ISYSTEM);
    if(!sys || !readable(sys, sizeof(Ptr)))return;
    auto* vt = *static_cast<Ptr**>(sys);
    if(!vt || !readable(vt, logic::VTBL_ISYSTEM_SAVE_CONFIG + sizeof(Ptr)))return;
    Ptr fn = vt[logic::VTBL_ISYSTEM_SAVE_CONFIG / sizeof(Ptr)];
    if(!fn)return;
    reinterpret_cast<void(*)(Ptr)>(fn)(sys);
}

}  // namespace detail

inline bool install(){
    unsigned char* g = game();
    if(!g)return false;
    uintptr_t mask = 0;
    if(detail::patch_skin_hue(g))mask |= 1u;
    if(unsigned char* page = detail::alloc_near_page(g)){
        DWORD page_old = 0;
        VirtualProtect(page, 0x1000, PAGE_EXECUTE_READWRITE, &page_old);
        if(detail::patch_gate(g, logic::RVA_WORLD_TAIL_GATE, logic::EXPECTED_WORLD_TAIL, sizeof(logic::EXPECTED_WORLD_TAIL), false, page + 0))mask |= 2u;
        if(detail::patch_gate(g, logic::RVA_WORLD_MANE_GATE, logic::EXPECTED_WORLD_MANE, sizeof(logic::EXPECTED_WORLD_MANE), false, page + 32))mask |= 4u;
        if(detail::patch_gate(g, logic::RVA_VIEW_TAIL_GATE,  logic::EXPECTED_VIEW_TAIL,  sizeof(logic::EXPECTED_VIEW_TAIL),  true,  page + 64))mask |= 8u;
        if(detail::patch_gate(g, logic::RVA_VIEW_MANE_GATE,  logic::EXPECTED_VIEW_MANE,  sizeof(logic::EXPECTED_VIEW_MANE),  true,  page + 96))mask |= 16u;
        DWORD unused = 0;
        VirtualProtect(page, 0x1000, PAGE_EXECUTE_READ, &unused);
        FlushInstructionCache(GetCurrentProcess(), page, 128);
    }
    detail::installed_mask = mask;
    AetherfallAsmodianDiagnostics[0] = mask;
    return mask == 0x1Fu;
}

inline void tick(){
    if(!image)return;
    detail::poll_creator();
    detail::poll_create_menu_right();
    detail::poll_option();
    detail::sync_self_live();
}

#endif  // ASMODIAN_CUSTOM_LOGIC_ONLY

}  // namespace asmodian_custom

#ifndef ASMODIAN_CUSTOM_LOGIC_ONLY

inline int asmo_body_detail_command(Ptr self, Ptr event){
    Ptr w = event ? *static_cast<Ptr*>(event) : nullptr;
    if(self == asmodian_custom::detail::creator.owner && w && w == asmodian_custom::detail::creator.box){
        const int hide = asmodian_custom::detail::is_checked(w) != 0 ? 1 : 0;
        global<uint8_t>(asmodian_custom::logic::RVA_CUSTOMIZE_HIDE_MANE) = uint8_t(hide);
        asmodian_custom::detail::creator.lastHide = hide;
        asmodian_custom::detail::refresh_creator_pedestal();
        AetherfallAsmodianDiagnostics[4] = AetherfallAsmodianDiagnostics[4] + 1;
        return 1;
    }
    return reinterpret_cast<CommandFn>(own_table(self)->original[START_COMMAND / 8])(self, event);
}

inline void asmo_option_load(Ptr self, int visible){
    reinterpret_cast<void(*)(Ptr, int)>(own_table(self)->original[0x468 / 8])(self, visible);
    if(self == asmodian_custom::detail::opt.owner && visible){
        asmodian_custom::detail::sync_option_from_self();
    }
    login_bgm::on_option_load(self, visible);
}

inline int asmo_option_command(Ptr self, Ptr event){
    Ptr w = event ? *static_cast<Ptr*>(event) : nullptr;
    if(self == asmodian_custom::detail::opt.owner && w && w == asmodian_custom::detail::opt.box){
        // Same dirty flag used by AionGraphicsClick (graphics_menu.cpp:37).
        field<int>(self, 0xf6c) = 1;
        return 1;
    }
    login_bgm::on_option_command(self, w);
    const char* name = (w && readable(w, 0x2a8))
        ? method<const char*(*)(Ptr)>(w, 0xa8)(w) : nullptr;
    if(name && !readable(name, 1))name = nullptr;
    const bool is_apply_or_ok = name && (!std::strcmp(name, "apply") || !std::strcmp(name, "ok"));
    const bool is_cancel = name && !std::strcmp(name, "cancel");
    const bool is_tracked = (self == asmodian_custom::detail::opt.owner);
    bool want_hide = false;
    bool should_sync = false;
    if(is_tracked && is_apply_or_ok && asmodian_custom::detail::opt.box){
        if(Ptr ch = asmodian_custom::detail::self_player_char(); asmodian_custom::detail::self_is_asmodian(ch)){
            want_hide = asmodian_custom::detail::is_checked(asmodian_custom::detail::opt.box) != 0;
            should_sync = (want_hide != asmodian_custom::detail::self_hide_mane(ch));
        }
    }
    const bool was_dirty = is_apply_or_ok && self && readable(self, 0xf70) && field<int>(self, 0xf6c) != 0;
    const int result = reinterpret_cast<CommandFn>(own_table(self)->original[START_COMMAND / 8])(self, event);
    if(is_apply_or_ok){
        const bool theme_changed = login_bgm::on_option_apply(self);
        if(login_bgm::logic::should_flush_system_config(was_dirty, should_sync, theme_changed)){
            asmodian_custom::detail::flush_system_configuration();
        }
    }
    if(should_sync){
        native<void(*)(Ptr, uint32_t)>(asmodian_custom::logic::RVA_SEND_CUSTOM_SETTINGS)(
            game() + asmodian_custom::logic::RVA_NET_MGR,
            asmodian_custom::logic::build_mane_settings_packet(want_hide));
        AetherfallAsmodianDiagnostics[5] = AetherfallAsmodianDiagnostics[5] + 1;
    }else if(is_cancel){
        if(is_tracked && asmodian_custom::detail::opt.box){
            asmodian_custom::detail::sync_option_from_self();
        }
        login_bgm::on_option_cancel(self);
    }
    return result;
}

#endif  // ASMODIAN_CUSTOM_LOGIC_ONLY
