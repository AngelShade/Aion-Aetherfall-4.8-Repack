// Additive Silkroad-grade +X weapon & shield enhancement FX (+3/+5/+7/+9/+12/+15/+20) — zero Game.dll
// or CryAnimation.dll disk edits per ADR-0001. Combines THREE 100% additive layers while
// leaving stock `sys_weapon.enhance.*` (slot 4), entity slots `0x10/0x11` & `0x14/0x15`,
// socketed Godstones (`0x12/0x13`), `TransformFX`, and `FXStatusMat` completely untouched:
//
//   Layer A — Real 3D Weapon/Shield Mesh Shader Overlay (CryCharInstance vtbl+0x110/+0x138/+0x118):
//     Coats the actual 3D triangles of every weapon shape AND shields (`115xxxxxx`). Uses
//     `desc+0x04 = -1` (CryAnimation 0x71151) so the shader attaches ONLY to that mesh instance —
//     never leaking onto character body/armor. Uses unique layer keys "AetherfallPlusMat" and
//     "AetherfallPlusMat2" with native compiled shaders (`AIONFXHalo_Simple`, `AIONFXGlow_Simple`,
//     `AIONFXGlow_Post`, `AIONFXStatusShock`) and per-tier RGBA tint (`vtbl+0x138`).
//
//   Layer B — Multi-Point 3D Spine Particles (CryAnimation.dll + 0x18bd2c inline hook):
//     For weapons, intercepts `weapon->GetDummyPos(dummy_name, out)` inside CryAnimation's FX
//     update loop so "__af_sp_25/33/50/67/75" resolve to `lerp(FX_Trail_End, FX_Trail_Front, t)`
//     in 3D weapon-local space (slots `0x41..0x43`, plus `0x0c` base and `0x0b` tip).
//     For shields (`115xxxxxx`), attaches a compact single-anchor aura (`slot 0x0c` @ `FX_Trail_End`,
//     fallback `FX_enhance_0`, clamped `0.30..0.65`) with NO stretched sword spine or tip accent.
//
//   Layer C — Trail Warp Override (Game.dll + 0x26e4c5):
//     Enables `Aion_Char_Weapon_TrailWarp` (`eax = 1`) for tier >= 6 (+15/+20) weapon swings.
//
//   Non-World 3D Views (Game.dll + 0x48c16e inside UI3DView::ApplyGear 0x4896d0):
//     Covers all 11 preview callers (Profile/Paperdoll, Inspect, Portrait, Wardrobe/ItemPreview
//     `dialog 0x110`, Select/Preview). Inside Wardrobe (`dialog 0x110`), when preview data passes
//     `enchant = 0` for the player's own model look, falls back to the player's equipped
//     `enchantParam` for that hand slot while keeping Profile/Inspect/Portrait exact.
//
// Config: `<client>/Mods/AetherfallUI/weapon-plus-fx.cfg` (`0`/`1` or `enabled=0/1`, plus
// optional `mat=0/1`, `spine=0/1`; all default `1`). Purely event-driven on weapon FX / trail
// refresh, except the 2-byte fast-path check inside CryAnimation's dummy resolver.
#pragma once

#include <array>
#include <atomic>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstring>

#ifndef WEAPON_PLUS_FX_LOGIC_ONLY
// Read-only telemetry (binary-compatible 8-entry array):
//   [0] state: 0=idle, 1=all hooks installed, 2=byte mismatch, 3=alloc/protect fail,
//              4=weapon-fx installed (trail-warp site skipped)
//   [1] on_weapon_fx calls
//   [2] af_plus emitter attaches (0x0c + 0x41..0x43 + 0x0b)
//   [3] 0x20a380 effect load misses
//   [4] slot detaches (all 5 additive slots)
//   [5] last attached tier (0..7)
//   [6] trail-warp overrides (tier >= 6 -> eax = 1)
//   [7] config enabled state (1=enabled, 0=disabled)
extern "C" __declspec(dllexport) volatile uintptr_t AetherfallWeaponPlusDiagnostics[8] = {
    0, 0, 0, 0, 0, 0, 0, 1
};
#endif

namespace weapon_plus_fx {

namespace logic {

constexpr const char* CONFIG_FILE = "weapon-plus-fx.cfg";
constexpr const char* DIAG_FILE   = "weapon-plus-diag.cfg";
constexpr const char* DUMMY_TRAIL_END   = "FX_Trail_End";
constexpr const char* DUMMY_TRAIL_FRONT = "FX_Trail_Front";
constexpr const char* DUMMY_ENHANCE     = "FX_enhance_0";
constexpr const char* DUMMY_SPINE_25    = "__af_sp_25";
constexpr const char* DUMMY_SPINE_33    = "__af_sp_33";
constexpr const char* DUMMY_SPINE_50    = "__af_sp_50";
constexpr const char* DUMMY_SPINE_67    = "__af_sp_67";
constexpr const char* DUMMY_SPINE_75    = "__af_sp_75";
constexpr const char* MAT_LAYER_KEY_1   = "AetherfallPlusMat";
constexpr const char* MAT_LAYER_KEY_2   = "AetherfallPlusMat2";

constexpr int WEAPON_SLOT_ADDITIVE = 0x0c;  // weapon_fx_group_08 (0 stock xrefs in Game.dll)
constexpr int WEAPON_SLOT_TIP      = 0x0b;  // weapon_fx_group_07 (0 stock xrefs in Game.dll)
constexpr int WEAPON_SLOT_MID_1    = 0x41;  // arbitrary unused key in CryAnimation std::map<int, CAttach*>
constexpr int WEAPON_SLOT_MID_2    = 0x42;
constexpr int WEAPON_SLOT_MID_3    = 0x43;
constexpr int WEAPON_SLOT_HELIX    = 0x44;  // 3D double-helix coil CGF @ FX_Trail_End, scaled by span_m
constexpr int WEAPON_SLOT_DARK       = 0x45;  // v18 drawn-only af_dark_sheath.cgf smooth fade-in / fade-out
constexpr int WEAPON_SLOT_VOID_BASE  = 0x46;  // v19 drawn-only af_void_smoke @ FX_Trail_End (fit_scale)
constexpr int WEAPON_SLOT_VOID_MID_1 = 0x47;  // v19 drawn-only af_void_smoke @ spine dummy 0 (mid_scale)
constexpr int WEAPON_SLOT_VOID_MID_2 = 0x48;
constexpr int WEAPON_SLOT_VOID_MID_3 = 0x49;
constexpr int WEAPON_SLOT_VOID_TIP   = 0x4a;  // v19 drawn-only af_void_smoke @ FX_Trail_Front (fit_scale)
constexpr size_t OFF_PLAYER_POSTURE = 0x2d8;  // PlayerChar+0x2d8 verified Game.dll 0x1b5db / action_interact.h: 1=Combat, 7=Flying Combat
constexpr ULONGLONG DARK_OUT_CLEAR_DELAY_MS = 700;

inline bool is_weapon_drawn_posture(int posture) {
    return posture == 1 || posture == 7;
}

constexpr uint32_t PARAMS_FLAGS_SINGLE_DUMMY = 0x21u;  // single-dummy branch (CryAnimation 0x18bcfd)
constexpr uint32_t PARAMS_CONST_5D = 0x5du;
constexpr size_t PARAMS_SIZE = 0x58;
constexpr size_t SHADER_DESC_SIZE = 0x50;  // SCharEffect descriptor (Game.dll 0x2f9390 / CryAnimation 0x710e0)

constexpr uint32_t WEAPON_ID_MIN = 100000000u;
constexpr uint32_t WEAPON_ID_MAX = 102999999u;  // excludes 103xxxxxx tools
constexpr uint32_t SHIELD_ID_MIN = 115000000u;
constexpr uint32_t SHIELD_ID_MAX = 115999999u;  // ItemGroup.SHIELD (1,652 items; excludes CL_SHIELD arrow)
constexpr float TIP_MIN_SPAN_M    = 0.20f;
constexpr float SPINE_2_MIN_SPAN  = 0.55f;
constexpr float SPINE_3_MIN_SPAN  = 0.95f;
constexpr float CM_DETECT_THRESH  = 3.50f;
constexpr float FIT_SCALE_MIN     = 0.30f;
constexpr float FIT_SCALE_MAX     = 0.95f;
constexpr float MID_SCALE_MUL     = 0.72f;
constexpr float MID_SCALE_MIN     = 0.30f;
constexpr float MID_SCALE_MAX     = 0.85f;
constexpr float FIT_SCALE_COMPACT = 0.35f;
constexpr float SHIELD_SCALE_MUL  = 0.55f;
constexpr float SHIELD_SCALE_MIN  = 0.30f;
constexpr float SHIELD_SCALE_MAX  = 0.65f;

constexpr unsigned int TIER_MIN = 1;
constexpr unsigned int TIER_MAX = 7;
constexpr unsigned int TIER_TRAIL_WARP_MIN = 6;  // +15 (t15) and +20 (t20)

constexpr size_t OFF_PLAYER_ENTITY      = 0x08;
constexpr size_t OFF_CHAR_LOOK          = 0x24c;
constexpr size_t OFF_PLAYER_SKIN_0      = 0x1240;
constexpr size_t OFF_PLAYER_ENCHANT_0   = 0x124c;
constexpr size_t OFF_PLAYER_HAND_STRIDE = 0x10;
constexpr size_t OFF_EQUIP_REC_SCALE    = 0x60;
constexpr size_t OFF_TRAIL_WEAPON_SLOT  = 0x22;

// UI3DView::ApplyGear (Game.dll + 0x4896d0) & Wardrobe/Paperdoll dialog 0x110 offsets.
constexpr size_t RVA_HOOK_UI3DVIEW       = 0x48c16e;
constexpr size_t RVA_RESUME_UI3DVIEW     = 0x48c175;
// Pedestal / initial-equip hooks:
//   1. CustomizeMgr (Game.dll + 0x2fcfd6, rdi = PlayerChar*, 8 B zero RIP-rel)
//   2. Character Select 23-slot equip loop finish (Game.dll + 0x31b231, r14 = PlayerChar*,
//      6 B zero RIP-rel right after call 0x2668b0 — cold path, kept guarded)
//   3. ApplyEquip finish (Game.dll + 0x260b42, r13 = PlayerChar*, 7 B zero RIP-rel right after call 0x2668b0)
//   4. CharSelectMgr pedestal update (Game.dll + 0x2fc188..0x2fc193, 11 B zero RIP-rel,
//      mov rdi, [rsp+0xd0]; test rdi, rdi; resume 0x2fc193; ebx = slot_idx, r14 = 0x1327ac0)
constexpr size_t RVA_HOOK_CUSTOMIZE      = 0x2fcfd6;
constexpr size_t RVA_RESUME_CUSTOMIZE    = 0x2fcfde;
constexpr size_t RVA_HOOK_SELCHAR        = 0x31b231;
constexpr size_t RVA_RESUME_SELCHAR      = 0x31b237;
constexpr size_t RVA_HOOK_APPLYEQUIP     = 0x260b42;
constexpr size_t RVA_RESUME_APPLYEQUIP   = 0x260b49;
constexpr size_t RVA_HOOK_CHARSEL_PED    = 0x2fc188;
constexpr size_t RVA_RESUME_CHARSEL_PED  = 0x2fc193;
constexpr size_t RVA_CHAR_SELECT_MGR     = 0x1327ac0;
// MSVCP80 std::vector<CharListEntry*> header: +0x00 is _Myproxy/_Alval, +0x08 _Myfirst (begin), +0x10 _Mylast (end).
constexpr size_t OFF_CSEL_VEC_BEGIN      = 0x08;
constexpr size_t OFF_CSEL_VEC_END        = 0x10;
constexpr size_t OFF_CSEL_SELECTED       = 0x510;
constexpr size_t OFF_CSEL_ENTITIES       = 0x1850;
constexpr size_t MAX_CSEL_SLOTS          = 0x45;
constexpr size_t OFF_PLAYER_MODEL        = 0x1238;
constexpr size_t RVA_DIALOGS             = 0x13875c0;
constexpr size_t DIALOG_ITEM_PREVIEW     = 0x110;
constexpr size_t RVA_WORLD               = 0x130c5d0;
constexpr size_t OFF_UI3D_LOOK           = 0x360;
constexpr size_t OFF_UI3D_MODEL          = 0x480;
constexpr size_t OFF_UI3D_GEAR           = 0x48c;
constexpr size_t OFF_UI3D_ENCHANT        = 0x498;
constexpr size_t OFF_MODEL_SLOT_MAIN     = 0x2e0;
constexpr size_t OFF_MODEL_SLOT_OFF      = 0x2e8;
constexpr size_t OFF_EQUIP_INST_PRIMARY  = 0x68;
constexpr size_t OFF_EQUIP_INST_FALLBACK = 0x70;
constexpr uint32_t UI3D_ENTITY_TAG       = 0xffffu;
constexpr uint8_t  UI3D_PLAYER_FLAG      = 5u;  // match live self PlayerChar::vtbl[0x98]() == 5
constexpr float    HELIX_SCALE_MIN       = 0.30f;
constexpr float    HELIX_SCALE_MAX       = 1.85f;

constexpr size_t RVA_HOOK_WEAPON_FX   = 0x267dd1;
constexpr size_t RVA_RESUME_WEAPON_FX = 0x267dd9;
constexpr size_t RVA_HOOK_TRAIL_WARP  = 0x26e4c5;
constexpr size_t RVA_RESUME_TRAIL     = 0x26e4cc;
constexpr size_t RVA_LOAD_EFFECT      = 0x20a380;
constexpr size_t RVA_SLOT_FLAG_HELPER = 0x265e00;
constexpr size_t RVA_ISYSTEM          = 0x1311088;

// CryAnimation.dll RVAs (verified directly on bin64/CryAnimation.dll).
constexpr size_t CA_RVA_SPINE_HOOK    = 0x18bd2c;
constexpr size_t CA_RVA_SPINE_RESUME  = 0x18bd41;
constexpr size_t CA_RVA_ADD_SHADER_FX = 0xefae0;
constexpr size_t CA_RVA_REM_SHADER_FX = 0xefc30;
constexpr size_t CA_RVA_SET_FX_COLOR  = 0xefe50;
constexpr size_t CA_RVA_SUB_CHECK_NEG = 0x71151;
constexpr size_t CA_RVA_CHAR_INST_VTBL = 0x1aa328;
constexpr size_t CA_RVA_ANIM_OBJ_VTBL  = 0x1b2708;
constexpr size_t CA_OFF_MODEL_SUB     = 0x338;
constexpr size_t CA_OFF_SHADER_LIST   = 0x5e0;
constexpr size_t CA_OFF_SHADER_PTR    = 0x88;

// Cry3DEngine.dll RVAs (verified directly on bin64/Cry3DEngine.dll).
// Static .cgf weapons & shields live at [equipRec + 0x70] and are CStatObjInstance* (0x78 B),
// created by C3DEngine::vtbl[0x110] (0x15f560). Unlike CryAnimation's CAnimObject, +0x68/+0x70
// are m_nPartMask (-1) and flags (0), NOT a Ptr* vector; MatFXInfo lives at [this + 0x60].
constexpr size_t C3D_RVA_STATOBJ_VTBL      = 0x212578;
constexpr size_t C3D_RVA_STATOBJ_ADD_SHFX  = 0x224b0;
constexpr size_t C3D_RVA_STATOBJ_REM_SHFX  = 0x22470;
constexpr size_t C3D_RVA_STATOBJ_SET_COLOR = 0x1ec90;
constexpr size_t C3D_RVA_STATOBJ_DRAW      = 0x1e9d0;
constexpr size_t C3D_OFF_STATOBJ_MATFX_VEC = 0x60;
constexpr size_t C3D_OFF_STATOBJ_PART_MASK = 0x68;
constexpr size_t C3D_OFF_STATOBJ_FLAGS     = 0x70;
constexpr int32_t MAX_MATFX_LAYERS         = 64;

enum class WeaponObjKind : int {
    Unknown = 0,
    StatObjInstance = 1,
    CharInstance = 2,
    AnimObject = 3
};

inline const char* weapon_obj_kind_tag(WeaponObjKind kind) {
    switch (kind) {
        case WeaponObjKind::StatObjInstance: return "st";
        case WeaponObjKind::CharInstance:    return "ci";
        case WeaponObjKind::AnimObject:      return "ao";
        default:                             return "unk";
    }
}

inline WeaponObjKind classify_weapon_vtable(uintptr_t vtbl, uintptr_t c3d_base, uintptr_t ca_base) {
    if (vtbl == 0) return WeaponObjKind::Unknown;
    if (c3d_base != 0 && vtbl == c3d_base + C3D_RVA_STATOBJ_VTBL) return WeaponObjKind::StatObjInstance;
    if (ca_base != 0 && vtbl == ca_base + CA_RVA_CHAR_INST_VTBL)  return WeaponObjKind::CharInstance;
    if (ca_base != 0 && vtbl == ca_base + CA_RVA_ANIM_OBJ_VTBL)   return WeaponObjKind::AnimObject;
    return WeaponObjKind::Unknown;
}

inline bool mat_api_ready_for_kind(WeaponObjKind kind, bool ca_ok, bool c3d_ok) {
    switch (kind) {
        case WeaponObjKind::StatObjInstance: return c3d_ok;
        case WeaponObjKind::CharInstance:
        case WeaponObjKind::AnimObject:      return ca_ok;
        default:                             return false;
    }
}

inline bool is_valid_matfx_vec_counts(int32_t cnt, int32_t cap) {
    return cnt >= 0 && cap >= cnt && cnt <= MAX_MATFX_LAYERS;
}

inline bool ui3d_should_count_attach(int mat_cnt, int mat_sh, bool mat_enabled) {
    return mat_enabled && mat_cnt > 0 && mat_sh > 0;
}

// Game.dll's own imported MSVCP80 std::string helpers.
constexpr size_t RVA_IAT_STR_CTOR   = 0xb7fa48;
constexpr size_t RVA_IAT_STR_CLEAR  = 0xb7fac8;
constexpr size_t RVA_IAT_STR_ASSIGN = 0xb7fa50;
constexpr size_t RVA_IAT_STR_DTOR   = 0xb7f9a0;

constexpr size_t VTBL_ISYSTEM_3DENGINE   = 0x148;
constexpr size_t VTBL_PLAYER_FLAG        = 0x98;
constexpr size_t VTBL_ENTITY_TAG         = 0x2c0;
constexpr size_t VTBL_WEAPON_DUMMY_POS   = 0x100;
constexpr size_t VTBL_WEAPON_ADD_SHFX    = 0x110;
constexpr size_t VTBL_WEAPON_REM_SHFX    = 0x118;
constexpr size_t VTBL_WEAPON_SET_SHCOLOR = 0x138;
constexpr size_t VTBL_WEAPON_ATTACH_FX   = 0x160;
constexpr size_t VTBL_WEAPON_DETACH_FX   = 0x168;

constexpr std::array<unsigned char, 15> SIG_HOOK_WEAPON_FX = {
    0x46, 0x8b, 0xa4, 0xe3, 0x44, 0x12, 0x00, 0x00,
    0x48, 0x8d, 0x0d, 0x50, 0xb5, 0x12, 0x01
};
constexpr std::array<unsigned char, 19> SIG_HOOK_TRAIL_WARP = {
    0x8b, 0x84, 0x24, 0x58, 0x04, 0x00, 0x00,
    0xf3, 0x44, 0x0f, 0x10, 0x84, 0x24, 0x54, 0x04, 0x00, 0x00,
    0x85, 0xc0
};
// Game.dll 0x48c16e..0x48c17d (7 B replaced: mov [rdi+0x610], r12d; next: mov rbx, [rsp+0x7a0]).
constexpr std::array<unsigned char, 15> SIG_HOOK_UI3DVIEW = {
    0x44, 0x89, 0xa7, 0x10, 0x06, 0x00, 0x00,
    0x48, 0x8b, 0x9c, 0x24, 0xa0, 0x07, 0x00, 0x00
};
// Game.dll 0x2fcfd6..0x2fcfe6 (8 B replaced: mov rcx, [rsp+0x1278]; zero RIP-rel; runs unconditionally after call 0x266b80).
constexpr std::array<unsigned char, 16> SIG_HOOK_CUSTOMIZE = {
    0x48, 0x8b, 0x8c, 0x24, 0x78, 0x12, 0x00, 0x00,
    0x48, 0x8b, 0xac, 0x24, 0x20, 0x12, 0x00, 0x00
};
// Game.dll 0x31b231..0x31b23e (6 B replaced: mov r11, [r14]; mov rcx, r14; zero RIP-rel after 23-slot equip loop).
constexpr std::array<unsigned char, 13> SIG_HOOK_SELCHAR = {
    0x4d, 0x8b, 0x1e, 0x49, 0x8b, 0xce,
    0x41, 0xff, 0x93, 0x98, 0x03, 0x00, 0x00
};
// Game.dll 0x260b42..0x260b50 (7 B replaced: mov r11, [r13]; mov rcx, r13; zero RIP-rel after ApplyEquip).
constexpr std::array<unsigned char, 14> SIG_HOOK_APPLYEQUIP = {
    0x4d, 0x8b, 0x5d, 0x00, 0x49, 0x8b, 0xcd,
    0x41, 0xff, 0x93, 0x98, 0x03, 0x00, 0x00
};
// Game.dll 0x2fc188..0x2fc193 (11 B replaced: mov rdi, [rsp+0xd0]; test rdi, rdi; zero RIP-rel).
constexpr std::array<unsigned char, 11> SIG_HOOK_CHARSEL_PED = {
    0x48, 0x8b, 0xbc, 0x24, 0xd0, 0x00, 0x00, 0x00,
    0x48, 0x85, 0xff
};
constexpr std::array<unsigned char, 12> SIG_LOAD_EFFECT = {
    0x48, 0x8b, 0xc4, 0x48, 0x81, 0xec, 0xa8, 0x00, 0x00, 0x00, 0x48, 0x85
};
constexpr std::array<unsigned char, 12> SIG_SLOT_FLAG = {
    0x83, 0xf9, 0x0e, 0x77, 0x2e, 0x48, 0x8d, 0x15, 0xf4, 0xa1, 0xd9, 0xff
};
constexpr std::array<unsigned char, 7> SIG_ISYSTEM_LOAD = {
    0x48, 0x8b, 0x0d, 0x2c, 0x9b, 0x0a, 0x01
};
constexpr std::array<unsigned char, 11> SIG_STR_CTOR = {
    0x48, 0x8d, 0x4c, 0x24, 0x48, 0xff, 0x15, 0x5a, 0x84, 0x91, 0x00
};
constexpr std::array<unsigned char, 6> SIG_STR_CLEAR = {
    0xff, 0x15, 0xc5, 0x84, 0x91, 0x00
};
constexpr std::array<unsigned char, 6> SIG_STR_ASSIGN = {
    0xff, 0x15, 0xff, 0x83, 0x91, 0x00
};
constexpr std::array<unsigned char, 6> SIG_STR_DTOR = {
    0xff, 0x15, 0xb5, 0x82, 0x91, 0x00
};
constexpr std::array<unsigned char, 15> SIG_VTBL_160 = {
    0x48, 0x8b, 0x45, 0x00, 0x8b, 0xd3, 0x48, 0x8b, 0xcd, 0xff, 0x90, 0x60, 0x01, 0x00, 0x00
};
constexpr std::array<unsigned char, 15> SIG_VTBL_168 = {
    0x4c, 0x8b, 0x07, 0x48, 0x8b, 0xcf, 0x8b, 0xd0, 0x41, 0xff, 0x90, 0x68, 0x01, 0x00, 0x00
};
constexpr std::array<unsigned char, 24> SIG_VTBL_100 = {
    0x48, 0x8b, 0x07, 0x4c, 0x8d, 0x44, 0x24, 0x20, 0x48, 0x8d, 0x15, 0x46,
    0x9d, 0x9b, 0x00, 0x48, 0x8b, 0xcf, 0xff, 0x90, 0x00, 0x01, 0x00, 0x00
};

// CryAnimation.dll 0x18bd2c..0x18bd41 (21 B, zero RIP-rel):
//   mov rcx, [r15+8]; lea r8, [rsp+0xa8]; mov rdx, rax; call [rdi+0x100]
constexpr std::array<unsigned char, 21> SIG_CA_SPINE_HOOK = {
    0x49, 0x8b, 0x4f, 0x08,
    0x4c, 0x8d, 0x84, 0x24, 0xa8, 0x00, 0x00, 0x00,
    0x48, 0x8b, 0xd0,
    0xff, 0x97, 0x00, 0x01, 0x00, 0x00
};
constexpr std::array<unsigned char, 10> SIG_CA_ADD_SHFX = {
    0x4c, 0x8b, 0xdc, 0x48, 0x81, 0xec, 0x98, 0x00, 0x00, 0x00
};
constexpr std::array<unsigned char, 12> SIG_CA_REM_SHFX = {
    0x48, 0x83, 0xec, 0x28, 0x48, 0x83, 0xb9, 0x38, 0x03, 0x00, 0x00, 0x00
};
constexpr std::array<unsigned char, 12> SIG_CA_SET_SHCOLOR = {
    0x48, 0x83, 0xec, 0x28, 0x48, 0x83, 0xb9, 0x38, 0x03, 0x00, 0x00, 0x00
};
constexpr std::array<unsigned char, 6> SIG_CA_SUB_CHECK_NEG = {
    0x83, 0x7e, 0x04, 0xff, 0x0f, 0x85
};
constexpr std::array<unsigned char, 14> SIG_C3D_STATOBJ_ADD_SHFX = {
    0x48, 0x83, 0xec, 0x78, 0x4c, 0x8b, 0x94, 0x24, 0xc0, 0x00, 0x00, 0x00, 0x48, 0x89
};
constexpr std::array<unsigned char, 14> SIG_C3D_STATOBJ_REM_SHFX = {
    0x48, 0x83, 0xec, 0x28, 0x4d, 0x85, 0xc0, 0x74, 0x10, 0x44, 0x8b, 0x49, 0x68, 0x41
};
constexpr std::array<unsigned char, 14> SIG_C3D_STATOBJ_SET_COLOR = {
    0x48, 0x83, 0xec, 0x48, 0x4d, 0x85, 0xc9, 0x48, 0x89, 0x6c, 0x24, 0x58, 0x4c, 0x89
};
constexpr std::array<unsigned char, 14> SIG_C3D_STATOBJ_DRAW = {
    0x48, 0x8b, 0xc4, 0x48, 0x81, 0xec, 0xe8, 0x01, 0x00, 0x00, 0x48, 0x89, 0x58, 0x10
};

// Dark-sheath hardware Cull=Back override (zero Game.dll/Cry3DEngine/XRenderD3D9 disk edits):
//   - Cry3DEngine.dll + 0x1a45eb (9 B replaced, resume 0x1a45f4): captures SRenderShaderResources*
//     from [rsp+0x220] whenever CMaterialFX name ([rsi+0x28]) is "af_plus.helix.*_dark".
//   - XRenderD3D9.dll + 0x84a57 (7 B replaced, resume 0x84a5e): Light Pass m_eCull load.
//   - XRenderD3D9.dll + 0x827bf (5 B replaced, resume 0x827c4): General/Fog Pass m_eCull load.
// When m_eCull==2 (TwoSided) and m_RP.m_pShaderResources (+0x1f8) matches a registered dark FXM,
// forces m_eCull=0 (Back -> D3DCULL_CW normal, D3DCULL_CCW mirrored), culling ONLY the near wall
// of inward-only af_dark_sheath.cgf (1792 faces) while preserving 100% of v15 behind the blade.
constexpr size_t C3D_RVA_DARK_FXM_HOOK   = 0x1a45eb;
constexpr size_t C3D_RVA_DARK_FXM_RESUME = 0x1a45f4;
constexpr size_t C3D_DARK_FXM_PATCH_LEN  = 9;
constexpr size_t XR_RVA_CULL_LIGHT       = 0x84a57;
constexpr size_t XR_RVA_CULL_LIGHT_RES   = 0x84a5e;
constexpr size_t XR_CULL_LIGHT_PATCH_LEN = 7;
constexpr size_t XR_RVA_CULL_GEN         = 0x827bf;
constexpr size_t XR_RVA_CULL_GEN_RES     = 0x827c4;
constexpr size_t XR_CULL_GEN_PATCH_LEN   = 5;
constexpr size_t XR_RVA_SETCULL          = 0x684f0;
constexpr size_t XR_RVA_SETCULL_RES      = 0x684fa;
constexpr size_t XR_SETCULL_PATCH_LEN    = 10;
constexpr size_t XR_RVA_RES_CULL         = 0x68952;
constexpr size_t XR_RVA_RES_CULL_RES     = 0x6895d;
constexpr size_t XR_RES_CULL_PATCH_LEN   = 11;
constexpr size_t XR_RVA_OVP_CULL         = 0x91320;
constexpr size_t XR_RVA_OVP_CULL_RES     = 0x9132b;
constexpr size_t XR_OVP_CULL_PATCH_LEN   = 11;
constexpr size_t XR_RVA_SHS_CULL         = 0x6e99d;
constexpr size_t XR_RVA_SHS_CULL_RES     = 0x6e9a4;
constexpr size_t XR_RVA_SHS_CULL_SET     = 0x6e9dd;
constexpr size_t XR_SHS_CULL_PATCH_LEN   = 7;
constexpr size_t DARK_RES_CAP            = 16;

constexpr std::array<unsigned char, 15> SIG_C3D_DARK_FXM = {
    0x48, 0x83, 0xbc, 0x24, 0x18, 0x02, 0x00, 0x00, 0x00,
    0x0f, 0x84, 0xcb, 0x00, 0x00, 0x00
};
constexpr std::array<unsigned char, 17> SIG_XR_CULL_LIGHT = {
    0x41, 0x8b, 0x5d, 0x54, 0x83, 0xfb, 0xff, 0x74, 0x78,
    0x3b, 0x9f, 0x40, 0x3a, 0x02, 0x00, 0x74, 0x70
};
constexpr std::array<unsigned char, 16> SIG_XR_CULL_GEN = {
    0x41, 0x8b, 0x7c, 0x24, 0x54, 0x83, 0xff, 0xff, 0x74, 0x78,
    0x3b, 0xbb, 0x40, 0x3a, 0x02, 0x00
};
constexpr std::array<unsigned char, 16> SIG_XR_SETCULL = {
    0x48, 0x83, 0xec, 0x28, 0x3b, 0x91, 0x40, 0x3a, 0x02, 0x00,
    0x48, 0x89, 0x5c, 0x24, 0x40, 0x48
};
constexpr std::array<unsigned char, 16> SIG_XR_RES_CULL = {
    0x48, 0x8b, 0x81, 0xf8, 0x01, 0x00, 0x00, 0xf6, 0x40, 0x08, 0x02,
    0x74, 0x46, 0x83, 0xb9, 0x40
};
constexpr std::array<unsigned char, 16> SIG_XR_OVP_CULL = {
    0x4c, 0x8b, 0x9f, 0xd8, 0x01, 0x00, 0x00, 0x41, 0x8b, 0x5b, 0x70,
    0x3b, 0x9f, 0x40, 0x3a, 0x02
};
constexpr std::array<unsigned char, 11> SIG_XR_SHS_CULL = {
    0xbf, 0x01, 0x00, 0x00, 0x00, 0xa8, 0x20, 0x74, 0x40, 0x83, 0xbb
};

inline bool is_dark_fxm_name(const char* name) {
    if (!name) return false;
    static constexpr const char kPrefix[] = "af_plus.helix.";
    static constexpr const char kSuffix[] = "_dark";
    constexpr size_t kPreLen = sizeof(kPrefix) - 1;
    constexpr size_t kSufLen = sizeof(kSuffix) - 1;
    if (std::strncmp(name, kPrefix, kPreLen) != 0) return false;
    const size_t len = std::strlen(name);
    return len >= kPreLen + kSufLen && std::memcmp(name + len - kSufLen, kSuffix, kSufLen) == 0;
}

constexpr std::array<const char*, 8> EFFECT_NAMES = {
    nullptr,
    "af_plus.tier.t03",
    "af_plus.tier.t05",
    "af_plus.tier.t07",
    "af_plus.tier.t09",
    "af_plus.tier.t12",
    "af_plus.tier.t15",
    "af_plus.tier.t20"
};

constexpr std::array<const char*, 8> MID_EFFECT_NAMES = {
    nullptr,
    "af_plus.mid.t03",
    "af_plus.mid.t05",
    "af_plus.mid.t07",
    "af_plus.mid.t09",
    "af_plus.mid.t12",
    "af_plus.mid.t15",
    "af_plus.mid.t20"
};

constexpr std::array<const char*, 8> TIP_EFFECT_NAMES = {
    nullptr,
    "af_plus.tip.t03",
    "af_plus.tip.t05",
    "af_plus.tip.t07",
    "af_plus.tip.t09",
    "af_plus.tip.t12",
    "af_plus.tip.t15",
    "af_plus.tip.t20"
};

constexpr std::array<const char*, 8> HELIX_EFFECT_NAMES = {
    nullptr,
    "af_plus.helix.t03",
    "af_plus.helix.t05",
    "af_plus.helix.t07",
    "af_plus.helix.t09",
    "af_plus.helix.t12",
    "af_plus.helix.t15",
    "af_plus.helix.t20"
};

struct MeshOverlaySpec {
    const char* shader1;
    uint32_t rgba1;  // little-endian (A<<24)|(B<<16)|(G<<8)|R per CryAnimation 0x6cdc2..0x6ce06
    float shift_x1;
    float shift_y1;
    float scale1;
    float amp1;
    const char* shader2;
    uint32_t rgba2;
    float shift_x2;
    float shift_y2;
    float scale2;
    float amp2;
};

constexpr uint32_t pack_rgba(uint8_t r, uint8_t g, uint8_t b, uint8_t a) {
    return (static_cast<uint32_t>(a) << 24) |
           (static_cast<uint32_t>(b) << 16) |
           (static_cast<uint32_t>(g) << 8) |
           static_cast<uint32_t>(r);
}

// Strictly monotonic Silkroad weapon-mesh shader overlays (+3 -> +20+); toned down on +12/+15/+20 so
// v12's dark obsidian flowing sheath CGF is never washed out by white bloom/StatusShock blowout.
constexpr std::array<MeshOverlaySpec, 8> MESH_OVERLAYS = {{
    {nullptr, 0, 0.f, 0.f, 1.f, 1.f, nullptr, 0, 0.f, 0.f, 1.f, 1.f},
    // +3..+4 Mist Glint: subtle cold silver-cyan rim sheen
    {"AIONFXHalo_Simple", pack_rgba(150, 225, 255, 105), 0.00f, 0.00f, 1.00f, 0.58f, nullptr, 0, 0.f, 0.f, 1.f, 1.f},
    // +5..+6 Aether Gale: silky emerald-cyan rim glow
    {"AIONFXHalo_Simple", pack_rgba(72, 245, 195, 138), 0.08f, 0.12f, 1.15f, 0.80f, nullptr, 0, 0.f, 0.f, 1.f, 1.f},
    // +7..+8 Emberforge: molten orange-gold mesh glow (Post avoids Simple_Out's 25% white lerp!)
    {"AIONFXGlow_Post", pack_rgba(255, 126, 28, 152), 0.00f, 0.22f, 1.28f, 0.86f, nullptr, 0, 0.f, 0.f, 1.f, 1.f},
    // +9..+11 Glacial Sovereign: electric frost-cyan wrap (Post avoids white washout)
    {"AIONFXGlow_Post", pack_rgba(44, 196, 255, 168), 0.14f, 0.20f, 1.40f, 0.94f, nullptr, 0, 0.f, 0.f, 1.f, 1.f},
    // +12..+14 Abyssal Eclipse: deep dark-violet rim glow (leaves obsidian sheath dark & bold)
    {"AIONFXGlow_Post", pack_rgba(116, 30, 212, 132), 0.20f, 0.30f, 1.52f, 0.78f, nullptr, 0, 0.f, 0.f, 1.f, 1.f},
    // +15..+19 Stormcaller: deep electric indigo-cyan post glow, NO StatusShock white washout
    {"AIONFXGlow_Post", pack_rgba(52, 124, 242, 148), 0.28f, 0.42f, 1.65f, 0.92f, nullptr, 0, 0.f, 0.f, 1.f, 1.f},
    // +20+ Celestial Rupture (MAX): rich gold-amber post glow + restrained violet-gold StatusShock
    {"AIONFXGlow_Post", pack_rgba(235, 178, 56, 172), 0.38f, 0.55f, 1.82f, 1.12f,
     "AIONFXStatusShock", pack_rgba(168, 118, 255, 115), 0.50f, 0.66f, 1.80f, 0.72f}
}};

struct RuntimeConfig {
    bool enabled = true;
    bool mat_enabled = true;
    bool spine_enabled = true;
};

struct SpinePlan {
    int count = 0;
    int slots[3] = {0, 0, 0};
    const char* dummies[3] = {nullptr, nullptr, nullptr};
};

inline bool is_weapon_skin_id(uint32_t skin_id) {
    return skin_id >= WEAPON_ID_MIN && skin_id <= WEAPON_ID_MAX;
}

inline bool is_shield_skin_id(uint32_t skin_id) {
    return skin_id >= SHIELD_ID_MIN && skin_id <= SHIELD_ID_MAX;
}

inline bool is_aura_skin_id(uint32_t skin_id) {
    return is_weapon_skin_id(skin_id) || is_shield_skin_id(skin_id);
}

inline float compute_shield_fit_scale(float base_scale) {
    const float safe_base = (std::isfinite(base_scale) && base_scale > 0.0f) ? base_scale : 1.0f;
    float factor = safe_base * SHIELD_SCALE_MUL;
    if (factor < SHIELD_SCALE_MIN) factor = SHIELD_SCALE_MIN;
    if (factor > SHIELD_SCALE_MAX) factor = SHIELD_SCALE_MAX;
    return factor;
}

inline unsigned int unpack_tier(uint16_t enchant_param) {
    return (static_cast<unsigned int>(enchant_param) >> 5) & 0x7ffu;
}

inline const char* effect_name_for_tier(unsigned int tier) {
    return (tier >= TIER_MIN && tier <= TIER_MAX) ? EFFECT_NAMES[tier] : nullptr;
}

inline const char* mid_effect_name_for_tier(unsigned int tier) {
    return (tier >= TIER_MIN && tier <= TIER_MAX) ? MID_EFFECT_NAMES[tier] : nullptr;
}

inline const char* tip_effect_name_for_tier(unsigned int tier) {
    return (tier >= TIER_MIN && tier <= TIER_MAX) ? TIP_EFFECT_NAMES[tier] : nullptr;
}

inline const char* helix_effect_name_for_tier(unsigned int tier) {
    return (tier >= TIER_MIN && tier <= TIER_MAX) ? HELIX_EFFECT_NAMES[tier] : nullptr;
}

constexpr std::array<const char*, 8> DARK_IN_EFFECT_NAMES = {
    nullptr, nullptr, nullptr, nullptr,
    "af_plus.dark.t09",
    "af_plus.dark.t12",
    "af_plus.dark.t15",
    "af_plus.dark.t20"
};

constexpr std::array<const char*, 8> DARK_OUT_EFFECT_NAMES = {
    nullptr, nullptr, nullptr, nullptr,
    "af_plus.dark_out.t09",
    "af_plus.dark_out.t12",
    "af_plus.dark_out.t15",
    "af_plus.dark_out.t20"
};

inline const char* dark_in_effect_name_for_tier(unsigned int tier) {
    return (tier >= 4 && tier <= TIER_MAX) ? DARK_IN_EFFECT_NAMES[tier] : nullptr;
}

inline const char* dark_out_effect_name_for_tier(unsigned int tier) {
    return (tier >= 4 && tier <= TIER_MAX) ? DARK_OUT_EFFECT_NAMES[tier] : nullptr;
}

constexpr std::array<const char*, 8> VOID_BASE_EFFECT_NAMES = {
    nullptr, nullptr, nullptr, nullptr, nullptr,
    "af_plus.void_base.t12", "af_plus.void_base.t15", "af_plus.void_base.t20"
};
constexpr std::array<const char*, 8> VOID_MID_EFFECT_NAMES = {
    nullptr, nullptr, nullptr, nullptr,
    "af_plus.void_mid.t09", "af_plus.void_mid.t12", "af_plus.void_mid.t15", "af_plus.void_mid.t20"
};
constexpr std::array<const char*, 8> VOID_TIP_EFFECT_NAMES = {
    nullptr, nullptr, nullptr, nullptr, nullptr,
    "af_plus.void_tip.t12", "af_plus.void_tip.t15", "af_plus.void_tip.t20"
};
inline const char* void_base_name_for_tier(unsigned int tier) {
    return (tier >= 5 && tier <= TIER_MAX) ? VOID_BASE_EFFECT_NAMES[tier] : nullptr;
}
inline const char* void_mid_name_for_tier(unsigned int tier) {
    return (tier >= 4 && tier <= TIER_MAX) ? VOID_MID_EFFECT_NAMES[tier] : nullptr;
}
inline const char* void_tip_name_for_tier(unsigned int tier) {
    return (tier >= 5 && tier <= TIER_MAX) ? VOID_TIP_EFFECT_NAMES[tier] : nullptr;
}

inline float compute_helix_scale(float base_scale, float span_m) {
    const float safe_base = (std::isfinite(base_scale) && base_scale > 0.0f) ? base_scale : 1.0f;
    if (!std::isfinite(span_m) || span_m < TIP_MIN_SPAN_M) return 0.0f;
    float s = safe_base * span_m;
    if (s < HELIX_SCALE_MIN) s = HELIX_SCALE_MIN;
    if (s > HELIX_SCALE_MAX) s = HELIX_SCALE_MAX;
    return s;
}

inline bool parse_spine_dummy_t(const char* name, float& out_t) {
    if (!name || name[0] != '_' || name[1] != '_' || name[2] != 'a' || name[3] != 'f' ||
        name[4] != '_' || name[5] != 's' || name[6] != 'p' || name[7] != '_' ||
        name[8] == '\0' || name[9] == '\0' || name[10] != '\0') {
        return false;
    }
    const char c0 = name[8];
    const char c1 = name[9];
    if (c0 == '2' && c1 == '5') { out_t = 0.25f; return true; }
    if (c0 == '3' && c1 == '3') { out_t = 1.0f / 3.0f; return true; }
    if (c0 == '5' && c1 == '0') { out_t = 0.50f; return true; }
    if (c0 == '6' && c1 == '7') { out_t = 2.0f / 3.0f; return true; }
    if (c0 == '7' && c1 == '5') { out_t = 0.75f; return true; }
    return false;
}

inline SpinePlan compute_spine_plan(bool has_end, bool has_front, float span_m) {
    SpinePlan plan{};
    if (!has_end || !has_front || !std::isfinite(span_m) || span_m < TIP_MIN_SPAN_M) {
        return plan;
    }
    if (span_m >= SPINE_3_MIN_SPAN) {
        plan.count = 3;
        plan.slots[0] = WEAPON_SLOT_MID_1; plan.dummies[0] = DUMMY_SPINE_25;
        plan.slots[1] = WEAPON_SLOT_MID_2; plan.dummies[1] = DUMMY_SPINE_50;
        plan.slots[2] = WEAPON_SLOT_MID_3; plan.dummies[2] = DUMMY_SPINE_75;
    } else if (span_m >= SPINE_2_MIN_SPAN) {
        plan.count = 2;
        plan.slots[0] = WEAPON_SLOT_MID_1; plan.dummies[0] = DUMMY_SPINE_33;
        plan.slots[1] = WEAPON_SLOT_MID_3; plan.dummies[1] = DUMMY_SPINE_67;
    } else {
        plan.count = 1;
        plan.slots[0] = WEAPON_SLOT_MID_2; plan.dummies[0] = DUMMY_SPINE_50;
    }
    return plan;
}

inline float compute_span_m(const float a[3], const float b[3]) {
    const float dx = b[0] - a[0];
    const float dy = b[1] - a[1];
    const float dz = b[2] - a[2];
    const float d2 = dx * dx + dy * dy + dz * dz;
    if (!std::isfinite(d2) || d2 <= 0.0f) return 0.0f;
    const float raw = std::sqrt(d2);
    if (!std::isfinite(raw) || raw <= 0.0f) return 0.0f;
    return raw > CM_DETECT_THRESH ? (raw * 0.01f) : raw;
}

inline float compute_fit_scale(float base_scale, bool has_end, bool has_front, float span_m) {
    const float safe_base = (std::isfinite(base_scale) && base_scale > 0.0f) ? base_scale : 1.0f;
    if (!has_end || !has_front || !std::isfinite(span_m) || span_m < TIP_MIN_SPAN_M) {
        return safe_base * FIT_SCALE_COMPACT;
    }
    float factor = span_m;
    if (factor < FIT_SCALE_MIN) factor = FIT_SCALE_MIN;
    if (factor > FIT_SCALE_MAX) factor = FIT_SCALE_MAX;
    return safe_base * factor;
}

inline float compute_mid_scale(float base_scale, float span_m) {
    const float safe_base = (std::isfinite(base_scale) && base_scale > 0.0f) ? base_scale : 1.0f;
    if (!std::isfinite(span_m) || span_m < TIP_MIN_SPAN_M) return safe_base * FIT_SCALE_COMPACT;
    float factor = span_m * MID_SCALE_MUL;
    if (factor < MID_SCALE_MIN) factor = MID_SCALE_MIN;
    if (factor > MID_SCALE_MAX) factor = MID_SCALE_MAX;
    return safe_base * factor;
}

inline bool should_attach_tip(bool has_front, float span_m) {
    return has_front && std::isfinite(span_m) && span_m >= TIP_MIN_SPAN_M;
}

inline RuntimeConfig parse_config(const char* data, size_t len) {
    RuntimeConfig cfg{};
    if (!data || len == 0) return cfg;
    size_t i = 0;
    if (len >= 3 && static_cast<unsigned char>(data[0]) == 0xef &&
        static_cast<unsigned char>(data[1]) == 0xbb &&
        static_cast<unsigned char>(data[2]) == 0xbf) {
        i = 3;
    }
    while (i < len) {
        while (i < len && (data[i] == ' ' || data[i] == '\t' || data[i] == '\r' || data[i] == '\n')) ++i;
        if (i >= len) break;
        if (data[i] == '#') {
            while (i < len && data[i] != '\n') ++i;
            continue;
        }
        if (data[i] == '0' && (i + 1 == len || data[i + 1] == '\r' || data[i + 1] == '\n' || data[i + 1] == ' ')) {
            cfg.enabled = false;
        } else if (data[i] == '1' && (i + 1 == len || data[i + 1] == '\r' || data[i + 1] == '\n' || data[i + 1] == ' ')) {
            cfg.enabled = true;
        } else if (len - i >= 9 && std::memcmp(data + i, "enabled=0", 9) == 0) {
            cfg.enabled = false;
        } else if (len - i >= 9 && std::memcmp(data + i, "enabled=1", 9) == 0) {
            cfg.enabled = true;
        } else if (len - i >= 5 && std::memcmp(data + i, "mat=0", 5) == 0) {
            cfg.mat_enabled = false;
        } else if (len - i >= 5 && std::memcmp(data + i, "mat=1", 5) == 0) {
            cfg.mat_enabled = true;
        } else if (len - i >= 7 && std::memcmp(data + i, "spine=0", 7) == 0) {
            cfg.spine_enabled = false;
        } else if (len - i >= 7 && std::memcmp(data + i, "spine=1", 7) == 0) {
            cfg.spine_enabled = true;
        }
        while (i < len && data[i] != '\n') ++i;
    }
    return cfg;
}

inline bool parse_enabled_config(const char* data, size_t len) {
    return parse_config(data, len).enabled;
}

inline void emit_bytes(unsigned char*& out, std::initializer_list<unsigned char> v) {
    for (unsigned char b : v) *out++ = b;
}
inline void emit_u64(unsigned char*& out, uintptr_t v) {
    std::memcpy(out, &v, sizeof(v));
    out += sizeof(v);
}
inline void emit_abs_jmp(unsigned char*& out, uintptr_t target) {
    emit_bytes(out, {0xff, 0x25, 0x00, 0x00, 0x00, 0x00});
    emit_u64(out, target);
}
inline void emit_save_xmm0_5(unsigned char*& out) {
    emit_bytes(out, {0x0f, 0x29, 0x44, 0x24, 0x20});
    emit_bytes(out, {0x0f, 0x29, 0x4c, 0x24, 0x30});
    emit_bytes(out, {0x0f, 0x29, 0x54, 0x24, 0x40});
    emit_bytes(out, {0x0f, 0x29, 0x5c, 0x24, 0x50});
    emit_bytes(out, {0x0f, 0x29, 0x64, 0x24, 0x60});
    emit_bytes(out, {0x0f, 0x29, 0x6c, 0x24, 0x70});
}
inline void emit_restore_xmm0_5(unsigned char*& out) {
    emit_bytes(out, {0x0f, 0x28, 0x44, 0x24, 0x20});
    emit_bytes(out, {0x0f, 0x28, 0x4c, 0x24, 0x30});
    emit_bytes(out, {0x0f, 0x28, 0x54, 0x24, 0x40});
    emit_bytes(out, {0x0f, 0x28, 0x5c, 0x24, 0x50});
    emit_bytes(out, {0x0f, 0x28, 0x64, 0x24, 0x60});
    emit_bytes(out, {0x0f, 0x28, 0x6c, 0x24, 0x70});
}

inline size_t emit_cry3d_dark_fxm_stub(unsigned char* start, uintptr_t target_fn, uintptr_t resume) {
    unsigned char* out = start;
    emit_bytes(out, {0x9c});                                      // pushfq
    emit_bytes(out, {0x50, 0x51, 0x52});                          // push rax, rcx, rdx
    emit_bytes(out, {0x41, 0x50, 0x41, 0x51, 0x41, 0x52, 0x41, 0x53});  // push r8..r11
    emit_bytes(out, {0x55});                                      // push rbp (9 pushes = 0x48 B)
    emit_bytes(out, {0x48, 0x89, 0xe5});                          // mov rbp, rsp
    emit_bytes(out, {0x48, 0x83, 0xe4, 0xf0});                    // and rsp, -16
    emit_bytes(out, {0x48, 0x81, 0xec, 0x80, 0x00, 0x00, 0x00});  // sub rsp, 0x80
    emit_save_xmm0_5(out);
    emit_bytes(out, {0x48, 0x89, 0xf1});                          // mov rcx, rsi (CMaterialFX*)
    emit_bytes(out, {0x48, 0x8b, 0x95, 0x68, 0x02, 0x00, 0x00});  // mov rdx, [rbp + 0x268] (orig [rsp+0x220])
    emit_bytes(out, {0x48, 0xb8}); emit_u64(out, target_fn);      // mov rax, target_fn
    emit_bytes(out, {0xff, 0xd0});                                // call rax
    emit_restore_xmm0_5(out);
    emit_bytes(out, {0x48, 0x89, 0xec});                          // mov rsp, rbp
    emit_bytes(out, {0x5d});                                      // pop rbp
    emit_bytes(out, {0x41, 0x5b, 0x41, 0x5a, 0x41, 0x59, 0x41, 0x58});  // pop r11..r8
    emit_bytes(out, {0x5a, 0x59, 0x58});                          // pop rdx, rcx, rax
    emit_bytes(out, {0x9d});                                      // popfq
    emit_bytes(out, {0x48, 0x83, 0xbc, 0x24, 0x18, 0x02, 0x00, 0x00, 0x00});  // cmp qword ptr [rsp+0x218], 0
    emit_abs_jmp(out, resume);
    return static_cast<size_t>(out - start);
}

inline size_t emit_xr_cull_stub(
    unsigned char* start,
    bool is_light_pass,
    uintptr_t arr_ptr,
    uintptr_t hit_ptr,
    uintptr_t resume) {
    unsigned char* out = start;
    if (is_light_pass) {
        emit_bytes(out, {0x41, 0x8b, 0x5d, 0x54});                // mov ebx, [r13+0x54]
        emit_bytes(out, {0x83, 0xfb, 0x02});                      // cmp ebx, 2
    } else {
        emit_bytes(out, {0x41, 0x8b, 0x7c, 0x24, 0x54});          // mov edi, [r12+0x54]
        emit_bytes(out, {0x83, 0xff, 0x02});                      // cmp edi, 2
    }
    emit_bytes(out, {0x75, 0x00});
    unsigned char* j_done = out - 1;
    emit_bytes(out, {0x50, 0x51, 0x52});                          // push rax, rcx, rdx
    if (is_light_pass) {
        emit_bytes(out, {0x48, 0x8b, 0x87, 0xf8, 0x01, 0x00, 0x00});  // mov rax, [rdi+0x1f8]
    } else {
        emit_bytes(out, {0x48, 0x8b, 0x83, 0xf8, 0x01, 0x00, 0x00});  // mov rax, [rbx+0x1f8]
    }
    emit_bytes(out, {0x48, 0x85, 0xc0});                          // test rax, rax
    emit_bytes(out, {0x74, 0x00});
    unsigned char* j_nomatch_null = out - 1;
    emit_bytes(out, {0x48, 0xb9}); emit_u64(out, arr_ptr);        // mov rcx, arr_ptr
    emit_bytes(out, {0xba});
    const uint32_t cap = static_cast<uint32_t>(DARK_RES_CAP);
    std::memcpy(out, &cap, sizeof(cap));
    out += sizeof(cap);                                           // mov edx, DARK_RES_CAP
    unsigned char* loop_top = out;
    emit_bytes(out, {0x48, 0x39, 0x01});                          // cmp [rcx], rax
    emit_bytes(out, {0x74, 0x00});
    unsigned char* j_matched = out - 1;
    emit_bytes(out, {0x48, 0x83, 0xc1, 0x08});                    // add rcx, 8
    emit_bytes(out, {0xff, 0xca});                                // dec edx
    const ptrdiff_t back_disp = loop_top - (out + 2);
    emit_bytes(out, {0x75, static_cast<unsigned char>(back_disp)});  // jnz loop_top
    emit_bytes(out, {0xeb, 0x00});
    unsigned char* j_nomatch_end = out - 1;

    *j_matched = static_cast<unsigned char>(out - (j_matched + 1));
    if (is_light_pass) {
        emit_bytes(out, {0x31, 0xdb});                            // xor ebx, ebx (Back)
    } else {
        emit_bytes(out, {0x31, 0xff});                            // xor edi, edi (Back)
    }
    emit_bytes(out, {0x48, 0xb9}); emit_u64(out, hit_ptr);        // mov rcx, hit_ptr
    emit_bytes(out, {0xf0, 0x48, 0xff, 0x01});                    // lock inc qword ptr [rcx]

    *j_nomatch_null = static_cast<unsigned char>(out - (j_nomatch_null + 1));
    *j_nomatch_end = static_cast<unsigned char>(out - (j_nomatch_end + 1));
    emit_bytes(out, {0x5a, 0x59, 0x58});                          // pop rdx, rcx, rax

    *j_done = static_cast<unsigned char>(out - (j_done + 1));
    if (is_light_pass) {
        emit_bytes(out, {0x83, 0xfb, 0xff});                      // cmp ebx, -1
    }
    emit_abs_jmp(out, resume);
    return static_cast<size_t>(out - start);
}

inline void emit_dark_match_check(
    unsigned char*& out,
    std::initializer_list<unsigned char> load_res_to_rax,
    uintptr_t arr_ptr,
    unsigned char*& j_matched_out,
    unsigned char*& j_nomatch_null_out,
    unsigned char*& j_nomatch_end_out) {
    emit_bytes(out, load_res_to_rax);
    emit_bytes(out, {0x48, 0x85, 0xc0});                          // test rax, rax
    emit_bytes(out, {0x74, 0x00});
    j_nomatch_null_out = out - 1;
    emit_bytes(out, {0x48, 0xb9}); emit_u64(out, arr_ptr);        // mov rcx, arr_ptr
    emit_bytes(out, {0xba});
    const uint32_t cap = static_cast<uint32_t>(DARK_RES_CAP);
    std::memcpy(out, &cap, sizeof(cap));
    out += sizeof(cap);
    unsigned char* loop_top = out;
    emit_bytes(out, {0x48, 0x39, 0x01});                          // cmp [rcx], rax
    emit_bytes(out, {0x74, 0x00});
    j_matched_out = out - 1;
    emit_bytes(out, {0x48, 0x83, 0xc1, 0x08});                    // add rcx, 8
    emit_bytes(out, {0xff, 0xca});                                // dec edx
    const ptrdiff_t back_disp = loop_top - (out + 2);
    emit_bytes(out, {0x75, static_cast<unsigned char>(back_disp)});
    emit_bytes(out, {0xeb, 0x00});
    j_nomatch_end_out = out - 1;
}

inline size_t emit_xr_setcull_stub(
    unsigned char* start,
    uintptr_t arr_ptr,
    uintptr_t hit_ptr,
    uintptr_t resume) {
    unsigned char* out = start;
    emit_bytes(out, {0x83, 0xfa, 0x02});                          // cmp edx, 2
    emit_bytes(out, {0x75, 0x00});
    unsigned char* j_done = out - 1;
    emit_bytes(out, {0x50, 0x51, 0x52});                          // push rax, rcx, rdx
    unsigned char *jm = nullptr, *jnn = nullptr, *jne = nullptr;
    emit_dark_match_check(out, {0x48, 0x8b, 0x81, 0xf8, 0x01, 0x00, 0x00}, arr_ptr, jm, jnn, jne);
    *jm = static_cast<unsigned char>(out - (jm + 1));
    emit_bytes(out, {0x48, 0xb9}); emit_u64(out, hit_ptr);
    emit_bytes(out, {0xf0, 0x48, 0xff, 0x01});                    // lock inc [hit_ptr]
    emit_bytes(out, {0x5a, 0x59, 0x58});                          // pop rdx, rcx, rax
    emit_bytes(out, {0x31, 0xd2});                                // xor edx, edx (Back)
    emit_bytes(out, {0xeb, 0x00});
    unsigned char* j_after = out - 1;
    *jnn = static_cast<unsigned char>(out - (jnn + 1));
    *jne = static_cast<unsigned char>(out - (jne + 1));
    emit_bytes(out, {0x5a, 0x59, 0x58});                          // pop rdx, rcx, rax
    *j_after = static_cast<unsigned char>(out - (j_after + 1));
    *j_done = static_cast<unsigned char>(out - (j_done + 1));
    emit_bytes(out, {0x48, 0x83, 0xec, 0x28});                    // sub rsp, 0x28
    emit_bytes(out, {0x3b, 0x91, 0x40, 0x3a, 0x02, 0x00});        // cmp edx, [rcx+0x23a40]
    emit_abs_jmp(out, resume);
    return static_cast<size_t>(out - start);
}

inline size_t emit_xr_res_cull_stub(
    unsigned char* start,
    uintptr_t arr_ptr,
    uintptr_t hit_ptr,
    uintptr_t resume) {
    unsigned char* out = start;
    emit_bytes(out, {0x48, 0x8b, 0x81, 0xf8, 0x01, 0x00, 0x00});  // mov rax, [rcx+0x1f8]
    emit_bytes(out, {0xf6, 0x40, 0x08, 0x02});                    // test byte ptr [rax+8], 2
    emit_bytes(out, {0x74, 0x00});
    unsigned char* j_zf1 = out - 1;                               // ZF=1 -> je 0x689a5
    emit_bytes(out, {0x50, 0x51, 0x52});                          // push rax, rcx, rdx
    unsigned char *jm = nullptr, *jnn = nullptr, *jne = nullptr;
    // rax already holds [rcx+0x1f8]
    emit_dark_match_check(out, {}, arr_ptr, jm, jnn, jne);
    *jm = static_cast<unsigned char>(out - (jm + 1));
    emit_bytes(out, {0x48, 0xb9}); emit_u64(out, hit_ptr);
    emit_bytes(out, {0xf0, 0x48, 0xff, 0x01});
    emit_bytes(out, {0x5a, 0x59, 0x58});                          // pop rdx, rcx, rax
    emit_bytes(out, {0x38, 0xc0});                                // cmp al, al (ZF=1 -> skip NONE)
    emit_bytes(out, {0xeb, 0x00});
    unsigned char* j_after = out - 1;
    *jnn = static_cast<unsigned char>(out - (jnn + 1));
    *jne = static_cast<unsigned char>(out - (jne + 1));
    emit_bytes(out, {0x5a, 0x59, 0x58});                          // pop rdx, rcx, rax
    emit_bytes(out, {0xf6, 0x40, 0x08, 0x02});                    // restore ZF=0
    *j_after = static_cast<unsigned char>(out - (j_after + 1));
    *j_zf1 = static_cast<unsigned char>(out - (j_zf1 + 1));
    emit_abs_jmp(out, resume);
    return static_cast<size_t>(out - start);
}

inline size_t emit_xr_ovp_cull_stub(
    unsigned char* start,
    uintptr_t arr_ptr,
    uintptr_t hit_ptr,
    uintptr_t resume) {
    unsigned char* out = start;
    emit_bytes(out, {0x4c, 0x8b, 0x9f, 0xd8, 0x01, 0x00, 0x00});  // mov r11, [rdi+0x1d8]
    emit_bytes(out, {0x41, 0x8b, 0x5b, 0x70});                    // mov ebx, [r11+0x70]
    emit_bytes(out, {0x83, 0xfb, 0x02});                          // cmp ebx, 2
    emit_bytes(out, {0x75, 0x00});
    unsigned char* j_done = out - 1;
    emit_bytes(out, {0x50, 0x51, 0x52});                          // push rax, rcx, rdx
    unsigned char *jm = nullptr, *jnn = nullptr, *jne = nullptr;
    emit_dark_match_check(out, {0x48, 0x8b, 0x87, 0xf8, 0x01, 0x00, 0x00}, arr_ptr, jm, jnn, jne);
    *jm = static_cast<unsigned char>(out - (jm + 1));
    emit_bytes(out, {0x31, 0xdb});                                // xor ebx, ebx (Back)
    emit_bytes(out, {0x48, 0xb9}); emit_u64(out, hit_ptr);
    emit_bytes(out, {0xf0, 0x48, 0xff, 0x01});
    *jnn = static_cast<unsigned char>(out - (jnn + 1));
    *jne = static_cast<unsigned char>(out - (jne + 1));
    emit_bytes(out, {0x5a, 0x59, 0x58});                          // pop rdx, rcx, rax
    *j_done = static_cast<unsigned char>(out - (j_done + 1));
    emit_abs_jmp(out, resume);
    return static_cast<size_t>(out - start);
}

inline size_t emit_xr_shs_cull_stub(
    unsigned char* start,
    uintptr_t arr_ptr,
    uintptr_t hit_ptr,
    uintptr_t setcull_fn,
    uintptr_t resume_no,
    uintptr_t resume_set) {
    unsigned char* out = start;
    emit_bytes(out, {0xbf, 0x01, 0x00, 0x00, 0x00});              // mov edi, 1
    emit_bytes(out, {0xa8, 0x20});                                // test al, 0x20
    emit_bytes(out, {0x74, 0x00});
    unsigned char* j_zf1 = out - 1;
    emit_bytes(out, {0x50, 0x51, 0x52});                          // push rax, rcx, rdx
    unsigned char *jm = nullptr, *jnn = nullptr, *jne = nullptr;
    emit_dark_match_check(out, {0x48, 0x8b, 0x83, 0xf8, 0x01, 0x00, 0x00}, arr_ptr, jm, jnn, jne);
    *jm = static_cast<unsigned char>(out - (jm + 1));
    emit_bytes(out, {0x48, 0xb9}); emit_u64(out, hit_ptr);
    emit_bytes(out, {0xf0, 0x48, 0xff, 0x01});
    emit_bytes(out, {0x5a, 0x59, 0x58});                          // pop rdx, rcx, rax
    // Call D3DSetCull(rcx=rbx, edx=0) with aligned stack + shadow space
    emit_bytes(out, {0x50, 0x51, 0x52});
    emit_bytes(out, {0x41, 0x50, 0x41, 0x51, 0x41, 0x52, 0x41, 0x53});
    emit_bytes(out, {0x55});
    emit_bytes(out, {0x48, 0x89, 0xe5});
    emit_bytes(out, {0x48, 0x83, 0xe4, 0xf0});
    emit_bytes(out, {0x48, 0x83, 0xec, 0x20});
    emit_bytes(out, {0x48, 0x89, 0xd9});                          // mov rcx, rbx
    emit_bytes(out, {0x31, 0xd2});                                // xor edx, edx (Back)
    emit_bytes(out, {0x48, 0xb8}); emit_u64(out, setcull_fn);
    emit_bytes(out, {0xff, 0xd0});
    emit_bytes(out, {0x48, 0x89, 0xec});
    emit_bytes(out, {0x5d});
    emit_bytes(out, {0x41, 0x5b, 0x41, 0x5a, 0x41, 0x59, 0x41, 0x58});
    emit_bytes(out, {0x5a, 0x59, 0x58});
    emit_abs_jmp(out, resume_set);                                // 0x6e9dd (sets 0x594|=2, jmp 0x6ea62)
    *jnn = static_cast<unsigned char>(out - (jnn + 1));
    *jne = static_cast<unsigned char>(out - (jne + 1));
    emit_bytes(out, {0x5a, 0x59, 0x58});
    emit_bytes(out, {0xa8, 0x20});                                // restore ZF=0
    *j_zf1 = static_cast<unsigned char>(out - (j_zf1 + 1));
    emit_abs_jmp(out, resume_no);                                 // 0x6e9a4
    return static_cast<size_t>(out - start);
}

inline size_t emit_weapon_fx_stub(unsigned char* start, uintptr_t target_fn, uintptr_t resume) {
    unsigned char* out = start;
    emit_bytes(out, {0x50, 0x51, 0x52, 0x41, 0x50, 0x41, 0x51, 0x41, 0x52, 0x41, 0x53, 0x9c});
    emit_bytes(out, {0x48, 0x81, 0xec, 0x80, 0x00, 0x00, 0x00});
    emit_save_xmm0_5(out);
    emit_bytes(out, {0x48, 0x89, 0xd9});  // rcx = rbx (PlayerChar*)
    emit_bytes(out, {0x48, 0x89, 0xfa});  // rdx = rdi (weapon ICharacterInstance*)
    emit_bytes(out, {0x49, 0x89, 0xe8});  // r8  = rbp (equipRec)
    emit_bytes(out, {0x4d, 0x89, 0xe9});  // r9  = r13 (hand_idx)
    emit_bytes(out, {0x48, 0xb8});
    emit_u64(out, target_fn);
    emit_bytes(out, {0xff, 0xd0});
    emit_restore_xmm0_5(out);
    emit_bytes(out, {0x48, 0x81, 0xc4, 0x80, 0x00, 0x00, 0x00});
    emit_bytes(out, {0x9d, 0x41, 0x5b, 0x41, 0x5a, 0x41, 0x59, 0x41, 0x58, 0x5a, 0x59, 0x58});
    emit_bytes(out, {0x46, 0x8b, 0xa4, 0xe3, 0x44, 0x12, 0x00, 0x00});
    emit_abs_jmp(out, resume);
    return static_cast<size_t>(out - start);
}

inline size_t emit_trail_warp_stub(unsigned char* start, uintptr_t target_fn, uintptr_t resume) {
    unsigned char* out = start;
    emit_bytes(out, {0x8b, 0x84, 0x24, 0x58, 0x04, 0x00, 0x00});
    emit_bytes(out, {0x50, 0x51, 0x52, 0x41, 0x50, 0x41, 0x51, 0x41, 0x52, 0x41, 0x53, 0x9c});
    emit_bytes(out, {0x48, 0x81, 0xec, 0x80, 0x00, 0x00, 0x00});
    emit_save_xmm0_5(out);
    emit_bytes(out, {0x89, 0xc1});        // ecx = stock_trail
    emit_bytes(out, {0x48, 0x89, 0xda});  // rdx = rbx (PlayerChar*)
    emit_bytes(out, {0x4d, 0x89, 0xf8});  // r8  = r15 (weapon_info)
    emit_bytes(out, {0x48, 0xb8});
    emit_u64(out, target_fn);
    emit_bytes(out, {0xff, 0xd0});
    emit_restore_xmm0_5(out);
    emit_bytes(out, {0x48, 0x81, 0xc4, 0x80, 0x00, 0x00, 0x00});
    emit_bytes(out, {0x9d, 0x41, 0x5b, 0x41, 0x5a, 0x41, 0x59, 0x41, 0x58, 0x5a, 0x59});
    emit_bytes(out, {0x48, 0x83, 0xc4, 0x08});
    emit_abs_jmp(out, resume);
    return static_cast<size_t>(out - start);
}

// Stub for CryAnimation.dll + 0x18bd2c (caller rsp % 16 == 0). Replaces 21 bytes:
//   mov rcx, [r15+8]; lea r8, [rsp+0xa8]; mov rdx, rax; call [rdi+0x100]
// 8 pushes (64 B) keep rsp % 16 == 0; sub rsp 0x80 provides shadow + xmm0..xmm5 save area.
// Returns resolve_dummy_pos()'s int in eax directly to `test eax, eax` at 0x18bd41.
inline size_t emit_spine_dummy_stub(unsigned char* start, uintptr_t target_fn, uintptr_t resume) {
    unsigned char* out = start;
    emit_bytes(out, {0x49, 0x8b, 0x4f, 0x08});                                // mov rcx, [r15+8]
    emit_bytes(out, {0x4c, 0x8d, 0x84, 0x24, 0xa8, 0x00, 0x00, 0x00});        // lea r8, [rsp+0xa8]
    emit_bytes(out, {0x48, 0x8b, 0xd0});                                      // mov rdx, rax
    emit_bytes(out, {0x51, 0x52, 0x41, 0x50, 0x41, 0x51, 0x41, 0x52, 0x41, 0x53, 0x57, 0x9c});
    emit_bytes(out, {0x48, 0x81, 0xec, 0x80, 0x00, 0x00, 0x00});
    emit_save_xmm0_5(out);
    emit_bytes(out, {0x48, 0xb8});
    emit_u64(out, target_fn);
    emit_bytes(out, {0xff, 0xd0});
    emit_restore_xmm0_5(out);
    emit_bytes(out, {0x48, 0x81, 0xc4, 0x80, 0x00, 0x00, 0x00});
    emit_bytes(out, {0x9d, 0x5f, 0x41, 0x5b, 0x41, 0x5a, 0x41, 0x59, 0x41, 0x58, 0x5a, 0x59});
    emit_abs_jmp(out, resume);
    return static_cast<size_t>(out - start);
}

// Stub for Game.dll + 0x48c16e inside UI3DView::ApplyGear (rsp % 16 == 0, rdi = UI3DView*, r12d = 1).
// Saves volatile GPRs + rflags (64 B keeps rsp % 16 == 0) + xmm0..xmm5, calls on_ui3dview_gear(rdi),
// restores registers, executes replaced `mov [rdi+0x610], r12d`, and jumps to 0x48c175.
inline size_t emit_ui3d_stub(unsigned char* start, uintptr_t target_fn, uintptr_t resume) {
    unsigned char* out = start;
    emit_bytes(out, {0x50, 0x51, 0x52, 0x41, 0x50, 0x41, 0x51, 0x41, 0x52, 0x41, 0x53, 0x9c});
    emit_bytes(out, {0x48, 0x81, 0xec, 0x80, 0x00, 0x00, 0x00});
    emit_save_xmm0_5(out);
    emit_bytes(out, {0x48, 0x89, 0xf9});  // rcx = rdi (UI3DView*)
    emit_bytes(out, {0x48, 0xb8});
    emit_u64(out, target_fn);
    emit_bytes(out, {0xff, 0xd0});
    emit_restore_xmm0_5(out);
    emit_bytes(out, {0x48, 0x81, 0xc4, 0x80, 0x00, 0x00, 0x00});
    emit_bytes(out, {0x9d, 0x41, 0x5b, 0x41, 0x5a, 0x41, 0x59, 0x41, 0x58, 0x5a, 0x59, 0x58});
    emit_bytes(out, {0x44, 0x89, 0xa7, 0x10, 0x06, 0x00, 0x00});  // mov dword ptr [rdi+0x610], r12d
    emit_abs_jmp(out, resume);
    return static_cast<size_t>(out - start);
}

// Stub for Game.dll + 0x2fcfd6 inside CustomizeMgr pedestal setup (rdi = PlayerChar*).
// Aligns rsp unconditionally via rbp so Win64 ABI holds regardless of entry alignment.
inline size_t emit_customize_stub(unsigned char* start, uintptr_t target_fn, uintptr_t resume) {
    unsigned char* out = start;
    emit_bytes(out, {0x50, 0x51, 0x52, 0x41, 0x50, 0x41, 0x51, 0x41, 0x52, 0x41, 0x53, 0x9c});
    emit_bytes(out, {0x55, 0x48, 0x89, 0xe5, 0x48, 0x83, 0xe4, 0xf0});  // push rbp; mov rbp, rsp; and rsp, -16
    emit_bytes(out, {0x48, 0x81, 0xec, 0x80, 0x00, 0x00, 0x00});
    emit_save_xmm0_5(out);
    emit_bytes(out, {0x48, 0x89, 0xf9});  // rcx = rdi (PlayerChar*)
    emit_bytes(out, {0x48, 0xb8});
    emit_u64(out, target_fn);
    emit_bytes(out, {0xff, 0xd0});
    emit_restore_xmm0_5(out);
    emit_bytes(out, {0x48, 0x89, 0xec, 0x5d});  // mov rsp, rbp; pop rbp
    emit_bytes(out, {0x9d, 0x41, 0x5b, 0x41, 0x5a, 0x41, 0x59, 0x41, 0x58, 0x5a, 0x59, 0x58});
    emit_bytes(out, {0x48, 0x8b, 0x8c, 0x24, 0x78, 0x12, 0x00, 0x00});  // mov rcx, qword ptr [rsp+0x1278]
    emit_abs_jmp(out, resume);
    return static_cast<size_t>(out - start);
}

// Stub for Game.dll + 0x31b231 right after Character Select 23-slot equip loop (r14 = PlayerChar*).
inline size_t emit_selchar_stub(unsigned char* start, uintptr_t target_fn, uintptr_t resume) {
    unsigned char* out = start;
    emit_bytes(out, {0x50, 0x51, 0x52, 0x41, 0x50, 0x41, 0x51, 0x41, 0x52, 0x41, 0x53, 0x9c});
    emit_bytes(out, {0x55, 0x48, 0x89, 0xe5, 0x48, 0x83, 0xe4, 0xf0});
    emit_bytes(out, {0x48, 0x81, 0xec, 0x80, 0x00, 0x00, 0x00});
    emit_save_xmm0_5(out);
    emit_bytes(out, {0x4c, 0x89, 0xf1});  // rcx = r14 (PlayerChar*)
    emit_bytes(out, {0x48, 0xb8});
    emit_u64(out, target_fn);
    emit_bytes(out, {0xff, 0xd0});
    emit_restore_xmm0_5(out);
    emit_bytes(out, {0x48, 0x89, 0xec, 0x5d});
    emit_bytes(out, {0x9d, 0x41, 0x5b, 0x41, 0x5a, 0x41, 0x59, 0x41, 0x58, 0x5a, 0x59, 0x58});
    emit_bytes(out, {0x4d, 0x8b, 0x1e, 0x49, 0x8b, 0xce});  // mov r11, [r14]; mov rcx, r14
    emit_abs_jmp(out, resume);
    return static_cast<size_t>(out - start);
}

// Stub for Game.dll + 0x260b42 right after ApplyEquip -> AttachManeWorld (r13 = PlayerChar*).
inline size_t emit_applyequip_stub(unsigned char* start, uintptr_t target_fn, uintptr_t resume) {
    unsigned char* out = start;
    emit_bytes(out, {0x50, 0x51, 0x52, 0x41, 0x50, 0x41, 0x51, 0x41, 0x52, 0x41, 0x53, 0x9c});
    emit_bytes(out, {0x55, 0x48, 0x89, 0xe5, 0x48, 0x83, 0xe4, 0xf0});
    emit_bytes(out, {0x48, 0x81, 0xec, 0x80, 0x00, 0x00, 0x00});
    emit_save_xmm0_5(out);
    emit_bytes(out, {0x4c, 0x89, 0xe9});  // rcx = r13 (PlayerChar*)
    emit_bytes(out, {0x48, 0xb8});
    emit_u64(out, target_fn);
    emit_bytes(out, {0xff, 0xd0});
    emit_restore_xmm0_5(out);
    emit_bytes(out, {0x48, 0x89, 0xec, 0x5d});
    emit_bytes(out, {0x9d, 0x41, 0x5b, 0x41, 0x5a, 0x41, 0x59, 0x41, 0x58, 0x5a, 0x59, 0x58});
    emit_bytes(out, {0x4d, 0x8b, 0x5d, 0x00, 0x49, 0x8b, 0xcd});  // mov r11, [r13]; mov rcx, r13
    emit_abs_jmp(out, resume);
    return static_cast<size_t>(out - start);
}

// Stub for Game.dll + 0x2fc188 inside CharSelectMgr::SelectSlot (0x2fc0e0).
// Executes `mov rdi, [rsp+0xd0]` FIRST, calls target_fn(rdi=PlayerChar*, ebx=slot_idx),
// restores everything, executes `test rdi, rdi`, and jumps to 0x2fc193 (`je 0x2fc24b`).
inline size_t emit_charsel_ped_stub(unsigned char* start, uintptr_t target_fn, uintptr_t resume) {
    unsigned char* out = start;
    emit_bytes(out, {0x48, 0x8b, 0xbc, 0x24, 0xd0, 0x00, 0x00, 0x00});  // mov rdi, [rsp+0xd0]
    emit_bytes(out, {0x50, 0x51, 0x52, 0x41, 0x50, 0x41, 0x51, 0x41, 0x52, 0x41, 0x53, 0x9c});
    emit_bytes(out, {0x55, 0x48, 0x89, 0xe5, 0x48, 0x83, 0xe4, 0xf0});
    emit_bytes(out, {0x48, 0x81, 0xec, 0x80, 0x00, 0x00, 0x00});
    emit_save_xmm0_5(out);
    emit_bytes(out, {0x48, 0x89, 0xf9});  // rcx = rdi (PlayerChar*)
    emit_bytes(out, {0x89, 0xda});        // edx = ebx (slot_idx)
    emit_bytes(out, {0x48, 0xb8});
    emit_u64(out, target_fn);
    emit_bytes(out, {0xff, 0xd0});
    emit_restore_xmm0_5(out);
    emit_bytes(out, {0x48, 0x89, 0xec, 0x5d});
    emit_bytes(out, {0x9d, 0x41, 0x5b, 0x41, 0x5a, 0x41, 0x59, 0x41, 0x58, 0x5a, 0x59, 0x58});
    emit_bytes(out, {0x48, 0x85, 0xff});  // test rdi, rdi
    emit_abs_jmp(out, resume);
    return static_cast<size_t>(out - start);
}

inline bool write_rel_jmp_padded(unsigned char* dst, const unsigned char* site,
                                 const unsigned char* target, size_t patch_len) {
    if (patch_len < 5) return false;
    const intptr_t delta = reinterpret_cast<intptr_t>(target) - (reinterpret_cast<intptr_t>(site) + 5);
    if (delta < INT32_MIN || delta > INT32_MAX) return false;
    dst[0] = 0xe9;
    const int32_t rel = static_cast<int32_t>(delta);
    std::memcpy(dst + 1, &rel, sizeof(rel));
    if (patch_len > 5) std::memset(dst + 5, 0x90, patch_len - 5);
    return true;
}

}  // namespace logic

#ifndef WEAPON_PLUS_FX_LOGIC_ONLY

namespace detail {

using StrCtorFn    = void(__cdecl*)(Ptr);
using StrClearFn   = void(__cdecl*)(Ptr);
using StrAssignFn  = void(__cdecl*)(Ptr, const char*);
using StrDtorFn    = void(__cdecl*)(Ptr);
using LoadFxFn     = Ptr(*)(Ptr, const char*);
using DummyPosFn   = int(*)(Ptr, const char*, float*);
using AttachFxFn   = void(*)(Ptr, int, Ptr);
using DetachFxFn   = unsigned char(*)(Ptr, int);
using AddShFxFn    = void(*)(Ptr, int, const char*, const char*, Ptr, Ptr, int, Ptr, Ptr);
using RemShFxFn    = void(*)(Ptr, const char*, Ptr);
using SetShColorFn = void(*)(Ptr, const char*, const uint32_t*, Ptr);

std::atomic<bool> g_installed{false};
std::atomic<bool> g_enabled{true};
std::atomic<bool> g_mat_enabled{true};
std::atomic<bool> g_spine_enabled{true};
std::atomic<bool> g_spine_hook_ok{false};
std::atomic<bool> g_mat_api_ok{false};
std::atomic<bool> g_c3d_mat_api_ok{false};
std::atomic<bool> g_c3d_mat_checked{false};
std::atomic<uintptr_t> g_ca_base{0};
std::atomic<uintptr_t> g_c3d_base{0};
std::atomic<bool> g_ui3d_hook_ok{false};
std::atomic<uintptr_t> g_ui3d_calls{0};
std::atomic<uintptr_t> g_ui3d_attaches{0};
std::atomic<uint32_t> g_ui3d_last_skin{0};
std::atomic<unsigned int> g_ui3d_last_tier{0};
std::atomic<int> g_ui3d_last_hand{-1};
std::atomic<int> g_ui3d_last_kind{0};
std::atomic<int> g_ui3d_last_mc{0};
std::atomic<int> g_ui3d_last_msh{0};
std::atomic<int> g_ui3d_last_0c{0};
std::atomic<int> g_ui3d_last_hlx{0};
std::atomic<uint32_t> g_ui3d_last_sp_bits{0};
std::atomic<bool> g_cust_hook_ok{false};
std::atomic<bool> g_sel_hook_ok{false};
std::atomic<bool> g_aeq_hook_ok{false};
std::atomic<bool> g_csel_hook_ok{false};
std::atomic<uintptr_t> g_cust_calls{0};
std::atomic<uintptr_t> g_sel_calls{0};
std::atomic<uintptr_t> g_aeq_calls{0};
std::atomic<uintptr_t> g_cust_attaches{0};
std::atomic<uint32_t> g_cust_last_skin{0};
std::atomic<unsigned int> g_cust_last_tier{0};
std::atomic<int> g_cust_last_hand{-1};
std::atomic<int> g_cust_last_src{0};
std::atomic<int> g_cust_dbg_m{0};
std::atomic<int> g_cust_dbg_eq0{0};
std::atomic<int> g_cust_dbg_w0{0};
std::atomic<uint32_t> g_cust_dbg_s0{0};
std::atomic<uint32_t> g_cust_dbg_p0{0};
std::atomic<uintptr_t> g_sel_fx_sweeps{0};
std::atomic<uintptr_t> g_sel_fx_attaches{0};
std::atomic<uint32_t> g_sel_fx_last_pid{0};
std::atomic<uint32_t> g_sel_fx_last_skin{0};
std::atomic<unsigned int> g_sel_fx_last_tier{0};
std::atomic<int> g_sel_fx_last_hand{-1};
std::atomic<uint32_t> g_sel_fx_last_seq{0};
std::atomic<int> g_sel_fx_last_cnt{0};
std::atomic<int> g_sel_fx_last_found{0};
std::atomic<int> g_sel_fx_last_slot{-1};
std::atomic<int> g_sel_fx_bridge_ok{0};
std::atomic<uintptr_t> g_sel_dbg_player{0};
std::atomic<uintptr_t> g_sel_dbg_w{0};
std::atomic<int> g_sel_dbg_er{0};
std::atomic<int> g_sel_dbg_end{0};
std::atomic<int> g_sel_dbg_fr{0};
std::atomic<uint32_t> g_sel_dbg_sp_bits{0};
std::atomic<uint32_t> g_sel_dbg_et{0};
std::atomic<uint32_t> g_sel_dbg_pf{0};
std::atomic<int> g_sel_dbg_0c{0};
std::atomic<int> g_sel_dbg_0b{0};
std::atomic<int> g_sel_dbg_hlx{0};
std::atomic<int> g_sel_dbg_mc{0};
std::atomic<int> g_sel_dbg_msh{0};
std::atomic<int> g_sel_dbg_kind{0};
std::atomic<uint32_t> g_sel_dbg_det_after{0};
std::atomic<int> g_sel_dbg_det_src{0};
std::atomic<uint32_t> g_sel_dbg_aeq_miss{0};
std::atomic<int> g_sel_dbg_vis{0};
thread_local int tl_detach_src = 0;  // 1=world_fx, 2=ui3d, 3=cust, 4=sel, 5=aeq, 6=sel_sweep
bool g_was_in_lobby = false;
uint32_t g_lobby_last_seq = 0;
int g_lobby_last_cnt = -1;
int g_lobby_last_sel = -2;
uintptr_t g_lobby_last_w = 0;
uint32_t g_lobby_last_det = 0;
int g_lobby_sweep_tries = 0;
ULONGLONG g_lobby_last_sweep_ms = 0;
std::atomic<uintptr_t> g_spine_hits{0};
std::atomic<int> g_dark_cry_hook_ok{0};
std::atomic<int> g_dark_xr_hook_ok{0};
std::atomic<uint64_t> g_dark_cull_reg{0};
std::atomic<uint64_t> g_dark_cull_hit84{0};
std::atomic<uint64_t> g_dark_cull_hit82{0};
std::atomic<uint64_t> g_dark_cull_hit68{0};
std::atomic<uint64_t> g_dark_cull_hit689{0};
std::atomic<uint64_t> g_dark_cull_hit91{0};
std::atomic<uint64_t> g_dark_cull_hit6e{0};
alignas(8) std::atomic<uintptr_t> g_dark_res[logic::DARK_RES_CAP]{};

static_assert(sizeof(std::atomic<uintptr_t>) == sizeof(uintptr_t), "atomic ptr layout");
static_assert(sizeof(std::atomic<uint64_t>) == sizeof(uint64_t), "atomic u64 layout");

inline void __cdecl register_dark_fxm_res(Ptr mfx, Ptr res) {
    if (!mfx || !res) return;
    if (!readable(static_cast<const unsigned char*>(mfx) + 0x28, 0x40)) return;
    char nm[64]{};
    std::memcpy(nm, static_cast<const unsigned char*>(mfx) + 0x28, 63);
    if (!logic::is_dark_fxm_name(nm)) return;
    const uintptr_t pv = reinterpret_cast<uintptr_t>(res);
    for (size_t i = 0; i < logic::DARK_RES_CAP; ++i) {
        uintptr_t cur = g_dark_res[i].load(std::memory_order_acquire);
        if (cur == pv) return;
        if (cur == 0) {
            uintptr_t expected = 0;
            if (g_dark_res[i].compare_exchange_strong(expected, pv, std::memory_order_release, std::memory_order_relaxed)) {
                g_dark_cull_reg.fetch_add(1, std::memory_order_relaxed);
                return;
            }
            if (expected == pv) return;
        }
    }
}
std::atomic<uint64_t> g_dark_in_count{0};
std::atomic<uint64_t> g_dark_out_count{0};
std::atomic<uint64_t> g_dark_clr_count{0};
std::atomic<int> g_dark_last_posture{0};
std::atomic<int> g_dark_last_drawn_flag{0};
std::atomic<uint64_t> g_dark_tick_count{0};
std::atomic<int> g_dark_dbg_lob{0};
std::atomic<int> g_dark_dbg_lob_mask{0};
std::atomic<int> g_dark_dbg_self{0};
std::atomic<int> g_dark_dbg_mod{0};
std::atomic<int> g_dark_dbg_er{0};
std::atomic<uintptr_t> g_dark_dbg_w{0};
std::atomic<uint32_t> g_dark_dbg_skin{0};
std::atomic<uint32_t> g_dark_dbg_param{0};
std::atomic<unsigned int> g_dark_dbg_tier{0};
std::atomic<int> g_dark_dbg_he{0};
std::atomic<int> g_dark_dbg_hf{0};
std::atomic<uint32_t> g_dark_dbg_sp_bits{0};
std::atomic<uint32_t> g_dark_dbg_ds_bits{0};
std::atomic<int> g_dark_dbg_ctx{0};
std::atomic<int> g_dark_dbg_why{0};  // 0=ok,1=lobby,2=no_self,3=no_model,4=no_w,5=no_tier,6=peace,7=no_ctx,8=no_scale,9=attach_fail,10=skip_same
std::atomic<int> g_dark_dbg_onfx_p{-1};
std::atomic<int> g_dark_dbg_onfx_d{0};
std::atomic<uint64_t> g_dark_dbg_last_key{0};
ULONGLONG g_dark_dbg_last_flush_ms = 0;
uintptr_t g_dark_last_w[2]{};
unsigned int g_dark_last_tier[2]{};
bool g_dark_last_drawn[2]{};
ULONGLONG g_dark_clear_ms[2]{};

inline void reset_dark_state() {
    for (int h = 0; h < 2; ++h) {
        g_dark_last_w[h] = 0;
        g_dark_last_tier[h] = 0;
        g_dark_last_drawn[h] = false;
        g_dark_clear_ms[h] = 0;
    }
}

std::atomic<int> g_sp_last_pct{0};
std::atomic<uint32_t> g_sp_end_bits[3]{};
std::atomic<uint32_t> g_sp_front_bits[3]{};
std::atomic<uint32_t> g_sp_out_bits[3]{};
std::atomic<ULONGLONG> g_last_cfg_check_ms{0};

inline uint32_t f2u(float v) {
    uint32_t b = 0;
    std::memcpy(&b, &v, sizeof(b));
    return b;
}
inline float u2f(uint32_t b) {
    float v = 0.0f;
    std::memcpy(&v, &b, sizeof(v));
    return v;
}

constexpr size_t DIAG_HI_CAP = 8;
constexpr size_t DIAG_LO_CAP = 6;
constexpr size_t DIAG_LAST_CAP = 4;
struct DiagEvent {
    bool valid = false;
    int64_t hand = -1;
    uint32_t skin_id = 0;
    uint16_t param = 0;
    unsigned int tier = 0;
    int fx_ptr_ok = 0;
    int has_end = 0;
    float p_end[3] = {0.0f, 0.0f, 0.0f};
    int has_front = 0;
    float p_front[3] = {0.0f, 0.0f, 0.0f};
    int has_enh = 0;
    float p_enh[3] = {0.0f, 0.0f, 0.0f};
    float span_m = 0.0f;
    float base_scale = 0.0f;
    float fit_scale = 0.0f;
    float mid_scale = 0.0f;
    const char* base_dummy = "";
    int tip_ok = 0;
    int spine_n = 0;
    int spine_ok = 0;
    int mat_cnt = 0;
    int mat_sh = 0;
    int obj_kind = 0;
    int root_sub = 0;
    int n_children = 0;
    uintptr_t sub_vt0 = 0;   // sub->vtbl[0] - CryAnimation base (expect 0x710e0)
    int sub_vec_ok = 0;      // 1 if *(sub+0x5e0) != nullptr
    int sub_vec_sz = 0;
    int sub_vec_cap = 0;
    uint32_t flags = 0;
    uint32_t entity_tag = 0;
    uint8_t player_flag = 0;
    int slot0c_ok = 0;
    int slot0b_ok = 0;
    uint32_t seen_count = 1;
};
struct DiagRing {
    DiagEvent items[DIAG_HI_CAP]{};
    size_t cap = DIAG_HI_CAP;
    size_t next = 0;
    size_t count = 0;
    void push(const DiagEvent& ev) {
        if (count > 0) {
            const size_t prev_idx = (next + cap - 1) % cap;
            DiagEvent& prev = items[prev_idx];
            if (prev.valid && prev.hand == ev.hand && prev.skin_id == ev.skin_id &&
                prev.param == ev.param && prev.slot0c_ok == ev.slot0c_ok &&
                prev.slot0b_ok == ev.slot0b_ok && prev.spine_ok == ev.spine_ok &&
                prev.mat_cnt == ev.mat_cnt && prev.mat_sh == ev.mat_sh) {
                const uint32_t sc = prev.seen_count + 1;
                prev = ev;
                prev.valid = true;
                prev.seen_count = sc;
                return;
            }
        }
        DiagEvent& slot = items[next];
        slot = ev;
        slot.valid = true;
        slot.seen_count = 1;
        next = (next + 1) % cap;
        if (count < cap) ++count;
    }
};
DiagRing g_hi_ring{{}, DIAG_HI_CAP, 0, 0};
DiagRing g_lo_ring{{}, DIAG_LO_CAP, 0, 0};
DiagRing g_last_ring{{}, DIAG_LAST_CAP, 0, 0};
uint32_t g_last_trail_skin = 0;
unsigned int g_last_trail_tier = 0;

inline size_t append_diag_ring(char* buf, size_t cap, size_t pos, const char* prefix, const DiagRing& ring) {
    const size_t start = (ring.count == ring.cap) ? ring.next : 0;
    for (size_t i = 0; i < ring.count && pos + 1 < cap; ++i) {
        const DiagEvent& e = ring.items[(start + i) % ring.cap];
        if (!e.valid) continue;
        const int wrote = std::snprintf(
            buf + pos, cap - pos,
            "%s%zu=x%u,h:%lld,skin:%u,p:0x%04x,t:%u,fx:%d,"
            "end:%d(%.2f,%.2f,%.2f),fr:%d(%.2f,%.2f,%.2f),enh:%d(%.2f,%.2f,%.2f),"
            "sp:%.3f,bs:%.3f,fs:%.3f,ms:%.3f,dm:%s,tip:%d,sn:%d,sok:%d,"
            "mc:%d,msh:%d,rs:%d,nc:%d,sv0:0x%llx,sv:%d/%d/%d,fl:0x%x,et:%u,pf:%u,0c:%d,0b:%d\n",
            prefix, i, e.seen_count,
            static_cast<long long>(e.hand),
            e.skin_id,
            static_cast<unsigned int>(e.param),
            e.tier,
            e.fx_ptr_ok,
            e.has_end, e.p_end[0], e.p_end[1], e.p_end[2],
            e.has_front, e.p_front[0], e.p_front[1], e.p_front[2],
            e.has_enh, e.p_enh[0], e.p_enh[1], e.p_enh[2],
            e.span_m, e.base_scale, e.fit_scale, e.mid_scale,
            (e.base_dummy && *e.base_dummy) ? e.base_dummy : "none",
            e.tip_ok, e.spine_n, e.spine_ok, e.mat_cnt, e.mat_sh, e.root_sub, e.n_children,
            static_cast<unsigned long long>(e.sub_vt0), e.sub_vec_ok, e.sub_vec_sz, e.sub_vec_cap,
            e.flags, e.entity_tag, static_cast<unsigned int>(e.player_flag),
            e.slot0c_ok, e.slot0b_ok);
        if (wrote <= 0) break;
        const size_t step = static_cast<size_t>(wrote);
        pos += (pos + step < cap) ? step : (cap - 1 - pos);
    }
    return pos;
}

inline void write_diag_snapshot() {
    char buf[7680]{};
    int n = std::snprintf(
        buf, sizeof(buf),
        "ver=1.3.112\nstate=%llu\nenabled=%llu\nmat_api=%d\nc3d_mat_api=%d\nmat_en=%d\n"
        "spine_hook=%d\nspine_en=%d\nspine_hits=%llu\n"
        "dark_fade=drawn:%d,p:%d,in:%llu,out:%llu,clr:%llu\n"
        "dark_dbg=tk:%llu,lob:%d(0x%x),self:%d,mod:%d,er:%d,w:0x%llx,sk:%u,pr:0x%x,t:%u,he:%d,hf:%d,sp:%.3f,ds:%.3f,ctx:%d,why:%d,onfx:%d/%d\n"
        "dark_cull=cry:%d,xr:%d,reg:%llu,h84:%llu,h82:%llu,h68:%llu,h689:%llu,h91:%llu,h6e:%llu\n"
        "ui3d_hook=%d\nui3d_calls=%llu\nui3d_attaches=%llu\nui3d_last=%u/%u/h%d/pf%u/k:%s/mc:%d/msh:%d/0c:%d/hlx:%d/sp:%.3f\n"
        "cust_hook=%d\nsel_hook=%d\naeq_hook=%d\ncsel_hook=%d\ncust_calls=%llu\nsel_calls=%llu\naeq_calls=%llu\ncust_attaches=%llu\n"
        "cust_last=%u/%u/h%d/src%d\ncust_dbg=m:%d,eq0:%d,w0:%d,s0:%u,p0:0x%x\n"
        "sel_fx=b:%d,sw:%llu,at:%llu,seq:%u,cnt:%d,fnd:%d,slot:%d,last:%u/%u/%u/h%d\n"
        "sel_dbg=w:0x%llx,er:0x%x,k:%s,end:%d,fr:%d,sp:%.3f,et:%u,pf:%u,0c:%d,0b:%d,hlx:%d,mc:%d,msh:%d,det:%u/src:%d,miss:%u,vis:%d\n"
        "sp_last=pct:%d,end:(%.2f,%.2f,%.2f),fr:(%.2f,%.2f,%.2f),out:(%.2f,%.2f,%.2f)\n"
        "calls=%llu\nattaches=%llu\nmisses=%llu\ndetaches=%llu\n"
        "trail_warp=%llu\ntrail_last=%u/%u\nlast_tier=%llu\n"
        "hi_events=%zu\nlo_events=%zu\nlast_events=%zu\n",
        static_cast<unsigned long long>(AetherfallWeaponPlusDiagnostics[0]),
        static_cast<unsigned long long>(AetherfallWeaponPlusDiagnostics[7]),
        g_mat_api_ok.load(std::memory_order_relaxed) ? 1 : 0,
        g_c3d_mat_api_ok.load(std::memory_order_relaxed) ? 1 : 0,
        g_mat_enabled.load(std::memory_order_relaxed) ? 1 : 0,
        g_spine_hook_ok.load(std::memory_order_relaxed) ? 1 : 0,
        g_spine_enabled.load(std::memory_order_relaxed) ? 1 : 0,
        static_cast<unsigned long long>(g_spine_hits.load(std::memory_order_relaxed)),
        g_dark_last_drawn_flag.load(std::memory_order_relaxed),
        g_dark_last_posture.load(std::memory_order_relaxed),
        static_cast<unsigned long long>(g_dark_in_count.load(std::memory_order_relaxed)),
        static_cast<unsigned long long>(g_dark_out_count.load(std::memory_order_relaxed)),
        static_cast<unsigned long long>(g_dark_clr_count.load(std::memory_order_relaxed)),
        static_cast<unsigned long long>(g_dark_tick_count.load(std::memory_order_relaxed)),
        g_dark_dbg_lob.load(std::memory_order_relaxed),
        g_dark_dbg_lob_mask.load(std::memory_order_relaxed),
        g_dark_dbg_self.load(std::memory_order_relaxed),
        g_dark_dbg_mod.load(std::memory_order_relaxed),
        g_dark_dbg_er.load(std::memory_order_relaxed),
        static_cast<unsigned long long>(g_dark_dbg_w.load(std::memory_order_relaxed)),
        g_dark_dbg_skin.load(std::memory_order_relaxed),
        g_dark_dbg_param.load(std::memory_order_relaxed),
        g_dark_dbg_tier.load(std::memory_order_relaxed),
        g_dark_dbg_he.load(std::memory_order_relaxed),
        g_dark_dbg_hf.load(std::memory_order_relaxed),
        u2f(g_dark_dbg_sp_bits.load(std::memory_order_relaxed)),
        u2f(g_dark_dbg_ds_bits.load(std::memory_order_relaxed)),
        g_dark_dbg_ctx.load(std::memory_order_relaxed),
        g_dark_dbg_why.load(std::memory_order_relaxed),
        g_dark_dbg_onfx_p.load(std::memory_order_relaxed),
        g_dark_dbg_onfx_d.load(std::memory_order_relaxed),
        g_dark_cry_hook_ok.load(std::memory_order_relaxed),
        g_dark_xr_hook_ok.load(std::memory_order_relaxed),
        static_cast<unsigned long long>(g_dark_cull_reg.load(std::memory_order_relaxed)),
        static_cast<unsigned long long>(g_dark_cull_hit84.load(std::memory_order_relaxed)),
        static_cast<unsigned long long>(g_dark_cull_hit82.load(std::memory_order_relaxed)),
        static_cast<unsigned long long>(g_dark_cull_hit68.load(std::memory_order_relaxed)),
        static_cast<unsigned long long>(g_dark_cull_hit689.load(std::memory_order_relaxed)),
        static_cast<unsigned long long>(g_dark_cull_hit91.load(std::memory_order_relaxed)),
        static_cast<unsigned long long>(g_dark_cull_hit6e.load(std::memory_order_relaxed)),
        g_ui3d_hook_ok.load(std::memory_order_relaxed) ? 1 : 0,
        static_cast<unsigned long long>(g_ui3d_calls.load(std::memory_order_relaxed)),
        static_cast<unsigned long long>(g_ui3d_attaches.load(std::memory_order_relaxed)),
        g_ui3d_last_skin.load(std::memory_order_relaxed),
        g_ui3d_last_tier.load(std::memory_order_relaxed),
        g_ui3d_last_hand.load(std::memory_order_relaxed),
        static_cast<unsigned int>(logic::UI3D_PLAYER_FLAG),
        logic::weapon_obj_kind_tag(static_cast<logic::WeaponObjKind>(g_ui3d_last_kind.load(std::memory_order_relaxed))),
        g_ui3d_last_mc.load(std::memory_order_relaxed),
        g_ui3d_last_msh.load(std::memory_order_relaxed),
        g_ui3d_last_0c.load(std::memory_order_relaxed),
        g_ui3d_last_hlx.load(std::memory_order_relaxed),
        u2f(g_ui3d_last_sp_bits.load(std::memory_order_relaxed)),
        g_cust_hook_ok.load(std::memory_order_relaxed) ? 1 : 0,
        g_sel_hook_ok.load(std::memory_order_relaxed) ? 1 : 0,
        g_aeq_hook_ok.load(std::memory_order_relaxed) ? 1 : 0,
        g_csel_hook_ok.load(std::memory_order_relaxed) ? 1 : 0,
        static_cast<unsigned long long>(g_cust_calls.load(std::memory_order_relaxed)),
        static_cast<unsigned long long>(g_sel_calls.load(std::memory_order_relaxed)),
        static_cast<unsigned long long>(g_aeq_calls.load(std::memory_order_relaxed)),
        static_cast<unsigned long long>(g_cust_attaches.load(std::memory_order_relaxed)),
        g_cust_last_skin.load(std::memory_order_relaxed),
        g_cust_last_tier.load(std::memory_order_relaxed),
        g_cust_last_hand.load(std::memory_order_relaxed),
        g_cust_last_src.load(std::memory_order_relaxed),
        g_cust_dbg_m.load(std::memory_order_relaxed),
        g_cust_dbg_eq0.load(std::memory_order_relaxed),
        g_cust_dbg_w0.load(std::memory_order_relaxed),
        g_cust_dbg_s0.load(std::memory_order_relaxed),
        g_cust_dbg_p0.load(std::memory_order_relaxed),
        g_sel_fx_bridge_ok.load(std::memory_order_relaxed),
        static_cast<unsigned long long>(g_sel_fx_sweeps.load(std::memory_order_relaxed)),
        static_cast<unsigned long long>(g_sel_fx_attaches.load(std::memory_order_relaxed)),
        g_sel_fx_last_seq.load(std::memory_order_relaxed),
        g_sel_fx_last_cnt.load(std::memory_order_relaxed),
        g_sel_fx_last_found.load(std::memory_order_relaxed),
        g_sel_fx_last_slot.load(std::memory_order_relaxed),
        g_sel_fx_last_pid.load(std::memory_order_relaxed),
        g_sel_fx_last_skin.load(std::memory_order_relaxed),
        g_sel_fx_last_tier.load(std::memory_order_relaxed),
        g_sel_fx_last_hand.load(std::memory_order_relaxed),
        static_cast<unsigned long long>(g_sel_dbg_w.load(std::memory_order_relaxed)),
        static_cast<unsigned int>(g_sel_dbg_er.load(std::memory_order_relaxed)),
        logic::weapon_obj_kind_tag(static_cast<logic::WeaponObjKind>(g_sel_dbg_kind.load(std::memory_order_relaxed))),
        g_sel_dbg_end.load(std::memory_order_relaxed),
        g_sel_dbg_fr.load(std::memory_order_relaxed),
        u2f(g_sel_dbg_sp_bits.load(std::memory_order_relaxed)),
        g_sel_dbg_et.load(std::memory_order_relaxed),
        g_sel_dbg_pf.load(std::memory_order_relaxed),
        g_sel_dbg_0c.load(std::memory_order_relaxed),
        g_sel_dbg_0b.load(std::memory_order_relaxed),
        g_sel_dbg_hlx.load(std::memory_order_relaxed),
        g_sel_dbg_mc.load(std::memory_order_relaxed),
        g_sel_dbg_msh.load(std::memory_order_relaxed),
        g_sel_dbg_det_after.load(std::memory_order_relaxed),
        g_sel_dbg_det_src.load(std::memory_order_relaxed),
        g_sel_dbg_aeq_miss.load(std::memory_order_relaxed),
        g_sel_dbg_vis.load(std::memory_order_relaxed),
        g_sp_last_pct.load(std::memory_order_relaxed),
        u2f(g_sp_end_bits[0].load(std::memory_order_relaxed)),
        u2f(g_sp_end_bits[1].load(std::memory_order_relaxed)),
        u2f(g_sp_end_bits[2].load(std::memory_order_relaxed)),
        u2f(g_sp_front_bits[0].load(std::memory_order_relaxed)),
        u2f(g_sp_front_bits[1].load(std::memory_order_relaxed)),
        u2f(g_sp_front_bits[2].load(std::memory_order_relaxed)),
        u2f(g_sp_out_bits[0].load(std::memory_order_relaxed)),
        u2f(g_sp_out_bits[1].load(std::memory_order_relaxed)),
        u2f(g_sp_out_bits[2].load(std::memory_order_relaxed)),
        static_cast<unsigned long long>(AetherfallWeaponPlusDiagnostics[1]),
        static_cast<unsigned long long>(AetherfallWeaponPlusDiagnostics[2]),
        static_cast<unsigned long long>(AetherfallWeaponPlusDiagnostics[3]),
        static_cast<unsigned long long>(AetherfallWeaponPlusDiagnostics[4]),
        static_cast<unsigned long long>(AetherfallWeaponPlusDiagnostics[6]),
        g_last_trail_skin, g_last_trail_tier,
        static_cast<unsigned long long>(AetherfallWeaponPlusDiagnostics[5]),
        g_hi_ring.count, g_lo_ring.count, g_last_ring.count);
    if (n <= 0) return;
    size_t pos = static_cast<size_t>(n);
    pos = append_diag_ring(buf, sizeof(buf), pos, "hi", g_hi_ring);
    pos = append_diag_ring(buf, sizeof(buf), pos, "lo", g_lo_ring);
    pos = append_diag_ring(buf, sizeof(buf), pos, "ev", g_last_ring);
    if (pos >= sizeof(buf)) pos = sizeof(buf) - 1;
    save_file(logic::DIAG_FILE, buf, pos);
}

inline void record_diag_event(const DiagEvent& ev) {
    const bool is_hi = (ev.tier >= 5);
    const bool is_lo = (ev.tier >= 1 && ev.tier < 5);
    if (is_hi) g_hi_ring.push(ev);
    else if (is_lo) g_lo_ring.push(ev);
    g_last_ring.push(ev);
    const uintptr_t calls = AetherfallWeaponPlusDiagnostics[1];
    if (is_hi || is_lo || calls <= 4 || (calls & 63) == 0) {
        write_diag_snapshot();
    }
}

inline bool check_mod_bytes(unsigned char* base, size_t rva, const unsigned char* expected, size_t len) {
    return base && readable(base + rva, len) && std::memcmp(base + rva, expected, len) == 0;
}

inline bool check_bytes(size_t rva, const unsigned char* expected, size_t len) {
    return check_mod_bytes(game(), rva, expected, len);
}

inline unsigned char* alloc_near_addr(unsigned char* mod_base) {
    if (!mod_base) return nullptr;
    const uintptr_t origin = reinterpret_cast<uintptr_t>(mod_base);
    const uintptr_t step = 0x100000;
    for (uintptr_t off = step; off < 0x70000000; off += step) {
        if (origin > off) {
            if (auto* p = static_cast<unsigned char*>(VirtualAlloc(
                    reinterpret_cast<void*>((origin - off) & ~uintptr_t(0xffff)),
                    0x10000, MEM_COMMIT | MEM_RESERVE, PAGE_READWRITE))) {
                return p;
            }
        }
        if (auto* p = static_cast<unsigned char*>(VirtualAlloc(
                reinterpret_cast<void*>((origin + off) & ~uintptr_t(0xffff)),
                0x10000, MEM_COMMIT | MEM_RESERVE, PAGE_READWRITE))) {
            return p;
        }
    }
    return nullptr;
}

inline bool iat_ready(unsigned char* g) {
    return readable(g + logic::RVA_IAT_STR_CTOR, sizeof(Ptr)) &&
           readable(g + logic::RVA_IAT_STR_CLEAR, sizeof(Ptr)) &&
           readable(g + logic::RVA_IAT_STR_ASSIGN, sizeof(Ptr)) &&
           readable(g + logic::RVA_IAT_STR_DTOR, sizeof(Ptr)) &&
           *reinterpret_cast<Ptr*>(g + logic::RVA_IAT_STR_CTOR) != nullptr &&
           *reinterpret_cast<Ptr*>(g + logic::RVA_IAT_STR_CLEAR) != nullptr &&
           *reinterpret_cast<Ptr*>(g + logic::RVA_IAT_STR_ASSIGN) != nullptr &&
           *reinterpret_cast<Ptr*>(g + logic::RVA_IAT_STR_DTOR) != nullptr;
}

inline logic::RuntimeConfig refresh_config(bool force_refresh = false) {
    const ULONGLONG now = GetTickCount64();
    const ULONGLONG last = g_last_cfg_check_ms.load(std::memory_order_relaxed);
    if (force_refresh || last == 0 || now - last >= 2000) {
        g_last_cfg_check_ms.store(now, std::memory_order_relaxed);
        char buf[256]{};
        DWORD got = 0;
        const logic::RuntimeConfig cfg = read_mod_file(logic::CONFIG_FILE, buf, got)
            ? logic::parse_config(buf, size_t(got))
            : logic::RuntimeConfig{};
        g_enabled.store(cfg.enabled, std::memory_order_relaxed);
        g_mat_enabled.store(cfg.mat_enabled, std::memory_order_relaxed);
        g_spine_enabled.store(cfg.spine_enabled, std::memory_order_relaxed);
        AetherfallWeaponPlusDiagnostics[7] = cfg.enabled ? 1u : 0u;
        return cfg;
    }
    return {
        g_enabled.load(std::memory_order_relaxed),
        g_mat_enabled.load(std::memory_order_relaxed),
        g_spine_enabled.load(std::memory_order_relaxed)
    };
}

inline void detach_slots(Ptr weapon) {
    if (!weapon) return;
    const uintptr_t tracked = g_sel_dbg_w.load(std::memory_order_relaxed);
    if (tracked && reinterpret_cast<uintptr_t>(weapon) == tracked && tl_detach_src != 6) {
        g_sel_dbg_det_after.fetch_add(1, std::memory_order_relaxed);
        g_sel_dbg_det_src.store(tl_detach_src, std::memory_order_relaxed);
    }
    auto detach = method<DetachFxFn>(weapon, logic::VTBL_WEAPON_DETACH_FX);
    detach(weapon, logic::WEAPON_SLOT_ADDITIVE);
    detach(weapon, logic::WEAPON_SLOT_TIP);
    detach(weapon, logic::WEAPON_SLOT_MID_1);
    detach(weapon, logic::WEAPON_SLOT_MID_2);
    detach(weapon, logic::WEAPON_SLOT_MID_3);
    detach(weapon, logic::WEAPON_SLOT_HELIX);
    detach(weapon, logic::WEAPON_SLOT_DARK);
    detach(weapon, logic::WEAPON_SLOT_VOID_BASE);
    detach(weapon, logic::WEAPON_SLOT_VOID_MID_1);
    detach(weapon, logic::WEAPON_SLOT_VOID_MID_2);
    detach(weapon, logic::WEAPON_SLOT_VOID_MID_3);
    detach(weapon, logic::WEAPON_SLOT_VOID_TIP);
    AetherfallWeaponPlusDiagnostics[4] += 12;
}

inline void detach_dark_slot(Ptr weapon) {
    if (!weapon) return;
    auto detach = method<DetachFxFn>(weapon, logic::VTBL_WEAPON_DETACH_FX);
    detach(weapon, logic::WEAPON_SLOT_DARK);
    detach(weapon, logic::WEAPON_SLOT_VOID_BASE);
    detach(weapon, logic::WEAPON_SLOT_VOID_MID_1);
    detach(weapon, logic::WEAPON_SLOT_VOID_MID_2);
    detach(weapon, logic::WEAPON_SLOT_VOID_MID_3);
    detach(weapon, logic::WEAPON_SLOT_VOID_TIP);
}

inline bool attach_one_raw(unsigned char* g, Ptr weapon, Ptr engine, int slot_id,
                           const char* effect_name, const char* dummy_name, float scale,
                           uint32_t entity_tag, uint8_t player_flag);

inline void attach_void_smoke_slots(unsigned char* g, Ptr weapon, Ptr engine, unsigned int tier,
                                    bool has_end, bool has_front, float span_m,
                                    float fit_scale, float mid_scale,
                                    uint32_t entity_tag, uint8_t player_flag,
                                    bool spine_on) {
    if (const char* vb = logic::void_base_name_for_tier(tier)) {
        attach_one_raw(g, weapon, engine, logic::WEAPON_SLOT_VOID_BASE, vb,
                       logic::DUMMY_TRAIL_END, fit_scale, entity_tag, player_flag);
    }
    if (spine_on && g_spine_hook_ok.load(std::memory_order_relaxed)) {
        if (const char* vm = logic::void_mid_name_for_tier(tier)) {
            const logic::SpinePlan plan = logic::compute_spine_plan(has_end, has_front, span_m);
            static constexpr int kVoidMidSlots[3] = {
                logic::WEAPON_SLOT_VOID_MID_1, logic::WEAPON_SLOT_VOID_MID_2, logic::WEAPON_SLOT_VOID_MID_3
            };
            for (int i = 0; i < plan.count && i < 3; ++i) {
                attach_one_raw(g, weapon, engine, kVoidMidSlots[i], vm,
                               plan.dummies[i], mid_scale, entity_tag, player_flag);
            }
        }
    }
    if (logic::should_attach_tip(has_front, span_m)) {
        if (const char* vt = logic::void_tip_name_for_tier(tier)) {
            attach_one_raw(g, weapon, engine, logic::WEAPON_SLOT_VOID_TIP, vt,
                           logic::DUMMY_TRAIL_FRONT, fit_scale, entity_tag, player_flag);
        }
    }
}

inline bool query_dummy_pos(Ptr weapon, const char* name, float out[3]) {
    if (!weapon || !name) return false;
    return method<DummyPosFn>(weapon, logic::VTBL_WEAPON_DUMMY_POS)(weapon, name, out) != 0;
}

inline void init_shader_desc(unsigned char* g, unsigned char* desc,
                             float shift_x, float shift_y, float tex_scale, float color_amp) {
    std::memset(desc, 0, logic::SHADER_DESC_SIZE);
    auto str_ctor  = *reinterpret_cast<StrCtorFn*>(g + logic::RVA_IAT_STR_CTOR);
    auto str_clear = *reinterpret_cast<StrClearFn*>(g + logic::RVA_IAT_STR_CLEAR);
    str_ctor(desc + 0x10);
    str_clear(desc + 0x10);
    const int32_t neg1 = -1;
    std::memcpy(desc + 0x00, &neg1, sizeof(neg1));
    std::memcpy(desc + 0x04, &neg1, sizeof(neg1));  // restrict strictly to THIS weapon mesh
    std::memcpy(desc + 0x38, &shift_x, sizeof(shift_x));
    std::memcpy(desc + 0x3c, &shift_y, sizeof(shift_y));
    std::memcpy(desc + 0x40, &tex_scale, sizeof(tex_scale));
    std::memcpy(desc + 0x44, &color_amp, sizeof(color_amp));
}

inline void destroy_shader_desc(unsigned char* g, unsigned char* desc) {
    auto str_dtor = *reinterpret_cast<StrDtorFn*>(g + logic::RVA_IAT_STR_DTOR);
    str_dtor(desc + 0x10);
}

inline bool verify_vtbl_slot(unsigned char* base, size_t vtbl_rva, size_t slot_off, size_t expected_fn_rva) {
    if (!base || !readable(base + vtbl_rva + slot_off, sizeof(Ptr))) return false;
    const uintptr_t actual = *reinterpret_cast<const uintptr_t*>(base + vtbl_rva + slot_off);
    return actual == reinterpret_cast<uintptr_t>(base) + expected_fn_rva;
}

inline void ensure_c3d_mat_api() {
    if (g_c3d_mat_checked.load(std::memory_order_acquire)) return;
    auto* c3d = reinterpret_cast<unsigned char*>(GetModuleHandleA("Cry3DEngine.dll"));
    if (!c3d) return;
    g_c3d_base.store(reinterpret_cast<uintptr_t>(c3d), std::memory_order_release);
    const bool ok =
        verify_vtbl_slot(c3d, logic::C3D_RVA_STATOBJ_VTBL, logic::VTBL_WEAPON_ADD_SHFX, logic::C3D_RVA_STATOBJ_ADD_SHFX) &&
        verify_vtbl_slot(c3d, logic::C3D_RVA_STATOBJ_VTBL, logic::VTBL_WEAPON_REM_SHFX, logic::C3D_RVA_STATOBJ_REM_SHFX) &&
        verify_vtbl_slot(c3d, logic::C3D_RVA_STATOBJ_VTBL, logic::VTBL_WEAPON_SET_SHCOLOR, logic::C3D_RVA_STATOBJ_SET_COLOR) &&
        verify_vtbl_slot(c3d, logic::C3D_RVA_STATOBJ_VTBL, 0x50, logic::C3D_RVA_STATOBJ_DRAW) &&
        check_mod_bytes(c3d, logic::C3D_RVA_STATOBJ_ADD_SHFX, logic::SIG_C3D_STATOBJ_ADD_SHFX.data(), logic::SIG_C3D_STATOBJ_ADD_SHFX.size()) &&
        check_mod_bytes(c3d, logic::C3D_RVA_STATOBJ_REM_SHFX, logic::SIG_C3D_STATOBJ_REM_SHFX.data(), logic::SIG_C3D_STATOBJ_REM_SHFX.size()) &&
        check_mod_bytes(c3d, logic::C3D_RVA_STATOBJ_SET_COLOR, logic::SIG_C3D_STATOBJ_SET_COLOR.data(), logic::SIG_C3D_STATOBJ_SET_COLOR.size()) &&
        check_mod_bytes(c3d, logic::C3D_RVA_STATOBJ_DRAW, logic::SIG_C3D_STATOBJ_DRAW.data(), logic::SIG_C3D_STATOBJ_DRAW.size());
    g_c3d_mat_api_ok.store(ok, std::memory_order_release);
    g_c3d_mat_checked.store(true, std::memory_order_release);
}

inline logic::WeaponObjKind classify_weapon_obj(Ptr weapon) {
    if (!weapon || !readable(weapon, sizeof(Ptr))) return logic::WeaponObjKind::Unknown;
    ensure_c3d_mat_api();
    const uintptr_t vtbl = *reinterpret_cast<const uintptr_t*>(weapon);
    return logic::classify_weapon_vtable(
        vtbl,
        g_c3d_base.load(std::memory_order_acquire),
        g_ca_base.load(std::memory_order_acquire));
}

inline void inspect_matfx_vec(Ptr vec, int& out_cnt, int& out_sh_ok) {
    if (!vec || !readable(vec, 0x10)) return;
    const int32_t cnt = field<int32_t>(vec, 0x08);
    const int32_t cap = field<int32_t>(vec, 0x0c);
    if (!logic::is_valid_matfx_vec_counts(cnt, cap) || cnt <= 0) return;
    Ptr* arr = field<Ptr*>(vec, 0x00);
    out_cnt += cnt;
    if (!arr || !readable(arr, static_cast<size_t>(cnt) * sizeof(Ptr))) return;
    for (int32_t i = 0; i < cnt; ++i) {
        Ptr layer = arr[i];
        if (layer && readable(layer, logic::CA_OFF_SHADER_PTR + sizeof(Ptr)) &&
            field<Ptr>(layer, logic::CA_OFF_SHADER_PTR) != nullptr) {
            out_sh_ok = 1;
        }
    }
}

inline void remove_mesh_overlays(unsigned char* g, Ptr weapon, logic::WeaponObjKind kind) {
    if (!g || !weapon || !iat_ready(g)) return;
    if (!logic::mat_api_ready_for_kind(
            kind,
            g_mat_api_ok.load(std::memory_order_acquire),
            g_c3d_mat_api_ok.load(std::memory_order_acquire))) {
        return;
    }
    alignas(16) unsigned char desc[logic::SHADER_DESC_SIZE]{};
    init_shader_desc(g, desc, 0.0f, 0.0f, 1.0f, 1.0f);
    auto rem_fn = method<RemShFxFn>(weapon, logic::VTBL_WEAPON_REM_SHFX);
    rem_fn(weapon, logic::MAT_LAYER_KEY_1, desc);
    rem_fn(weapon, logic::MAT_LAYER_KEY_2, desc);
    destroy_shader_desc(g, desc);
}

inline void inspect_mesh_layers_rec(Ptr inst, int& out_cnt, int& out_sh_ok, int depth) {
    if (!inst || depth > 2) return;
    if (readable(inst, logic::CA_OFF_MODEL_SUB + sizeof(Ptr))) {
        Ptr sub = field<Ptr>(inst, logic::CA_OFF_MODEL_SUB);
        if (sub && readable(sub, logic::CA_OFF_SHADER_LIST + sizeof(Ptr))) {
            inspect_matfx_vec(field<Ptr>(sub, logic::CA_OFF_SHADER_LIST), out_cnt, out_sh_ok);
        }
    }
    // Compound weapons (e.g., greatswords, guns, swords) keep sub-instances in [inst+0x10..0x18]
    // matching CryAnimation 0xefb6a..0xefbe7: child = *(Ptr*)(*it).
    if (!readable(inst, 0x20)) return;
    Ptr* begin = field<Ptr*>(inst, 0x10);
    Ptr* end   = field<Ptr*>(inst, 0x18);
    if (!begin || !end || end <= begin) return;
    const ptrdiff_t n = end - begin;
    if (n <= 0 || n > 32 || !readable(begin, static_cast<size_t>(n) * sizeof(Ptr))) return;
    for (ptrdiff_t i = 0; i < n; ++i) {
        Ptr holder = begin[i];
        if (!holder || !readable(holder, sizeof(Ptr))) continue;
        Ptr child = *reinterpret_cast<Ptr*>(holder);
        inspect_mesh_layers_rec(child, out_cnt, out_sh_ok, depth + 1);
    }
}

// Walks CAnimObject* -> [weapon+0x68..0x70] -> elem = begin[i] -> CryCharInstance* = *(elem+0xa8),
// matching CryAnimation.dll 0x16dad0. Only call on verified WeaponObjKind::AnimObject.
inline Ptr first_char_model(Ptr weapon, int* out_elem_cnt = nullptr) {
    if (out_elem_cnt) *out_elem_cnt = 0;
    if (!weapon || !readable(weapon, 0x78)) return nullptr;
    Ptr* begin = field<Ptr*>(weapon, 0x68);
    Ptr* end   = field<Ptr*>(weapon, 0x70);
    if (!begin || !end || end <= begin) return nullptr;
    const ptrdiff_t n = end - begin;
    if (n <= 0 || n > 64 || !readable(begin, static_cast<size_t>(n) * sizeof(Ptr))) return nullptr;
    if (out_elem_cnt) *out_elem_cnt = static_cast<int>(n);
    for (ptrdiff_t i = 0; i < n; ++i) {
        Ptr elem = begin[i];
        if (!elem || !readable(elem, 0xb0)) continue;
        Ptr model = field<Ptr>(elem, 0xa8);
        if (model && readable(model, sizeof(Ptr))) return model;
    }
    return nullptr;
}

inline void probe_sub_shader_diag(Ptr weapon, logic::WeaponObjKind kind, DiagEvent* out_ev) {
    if (!weapon || !out_ev) return;
    out_ev->obj_kind = static_cast<int>(kind);
    if (kind == logic::WeaponObjKind::StatObjInstance) {
        out_ev->n_children = 0;
        out_ev->root_sub = 1;
        out_ev->sub_vt0 = logic::C3D_RVA_STATOBJ_VTBL;
        if (!readable(weapon, logic::C3D_OFF_STATOBJ_MATFX_VEC + sizeof(Ptr))) return;
        Ptr vec = field<Ptr>(weapon, logic::C3D_OFF_STATOBJ_MATFX_VEC);
        if (vec && readable(vec, 0x10)) {
            out_ev->sub_vec_ok = 1;
            out_ev->sub_vec_sz = field<int32_t>(vec, 0x08);
            out_ev->sub_vec_cap = field<int32_t>(vec, 0x0c);
        }
        return;
    }
    Ptr cmodel = nullptr;
    if (kind == logic::WeaponObjKind::CharInstance) {
        out_ev->n_children = 0;
        cmodel = weapon;
    } else if (kind == logic::WeaponObjKind::AnimObject) {
        int elem_cnt = 0;
        cmodel = first_char_model(weapon, &elem_cnt);
        out_ev->n_children = elem_cnt;
    } else {
        return;
    }
    if (!cmodel || !readable(cmodel, logic::CA_OFF_MODEL_SUB + sizeof(Ptr))) return;
    Ptr sub = field<Ptr>(cmodel, logic::CA_OFF_MODEL_SUB);
    out_ev->root_sub = sub ? 1 : 0;
    if (!sub || !readable(sub, sizeof(Ptr))) return;
    const uintptr_t ca_base = g_ca_base.load(std::memory_order_acquire);
    if (ca_base) {
        void** vtbl = *reinterpret_cast<void***>(sub);
        if (vtbl && readable(vtbl, sizeof(Ptr)) && vtbl[0]) {
            const uintptr_t fn = reinterpret_cast<uintptr_t>(vtbl[0]);
            out_ev->sub_vt0 = fn >= ca_base ? (fn - ca_base) : fn;
        }
    }
    if (!readable(sub, logic::CA_OFF_SHADER_LIST + sizeof(Ptr))) return;
    Ptr vec = field<Ptr>(sub, logic::CA_OFF_SHADER_LIST);
    if (vec && readable(vec, 0x10)) {
        out_ev->sub_vec_ok = 1;
        out_ev->sub_vec_sz = field<int32_t>(vec, 0x08);
        out_ev->sub_vec_cap = field<int32_t>(vec, 0x0c);
    }
}

inline void inspect_mesh_layers(Ptr weapon, logic::WeaponObjKind kind, int& out_cnt, int& out_sh_ok) {
    out_cnt = 0;
    out_sh_ok = 0;
    if (!weapon) return;
    if (kind == logic::WeaponObjKind::StatObjInstance) {
        // Static .cgf weapons (Cry3DEngine::CStatObjInstance, 0x78 B) store MatFXInfo vec at +0x60;
        // +0x68/+0x70 are m_nPartMask (-1) and flags (0), NOT a sub-element pointer vector.
        if (readable(weapon, logic::C3D_OFF_STATOBJ_MATFX_VEC + sizeof(Ptr))) {
            inspect_matfx_vec(field<Ptr>(weapon, logic::C3D_OFF_STATOBJ_MATFX_VEC), out_cnt, out_sh_ok);
        }
        return;
    }
    if (kind == logic::WeaponObjKind::CharInstance) {
        // CryAnimation::CryCharInstance stores CryModelState* at +0x338 and children at +0x10..+0x18.
        inspect_mesh_layers_rec(weapon, out_cnt, out_sh_ok, 0);
        return;
    }
    if (kind != logic::WeaponObjKind::AnimObject) return;
    if (readable(weapon, 0x78)) {
        Ptr* begin = field<Ptr*>(weapon, 0x68);
        Ptr* end   = field<Ptr*>(weapon, 0x70);
        if (begin && end && end > begin) {
            const ptrdiff_t n = end - begin;
            if (n > 0 && n <= 64 && readable(begin, static_cast<size_t>(n) * sizeof(Ptr))) {
                for (ptrdiff_t i = 0; i < n; ++i) {
                    Ptr elem = begin[i];
                    if (!elem || !readable(elem, 0xb0)) continue;
                    Ptr cmodel = field<Ptr>(elem, 0xa8);
                    if (cmodel) inspect_mesh_layers_rec(cmodel, out_cnt, out_sh_ok, 0);
                }
            }
        }
    }
    // CAnimObject::AddShaderFX (0x16dbaf..0x16dc30) also propagates to attached [weapon+0x10..0x18] children.
    if (readable(weapon, 0x20)) {
        Ptr* begin = field<Ptr*>(weapon, 0x10);
        Ptr* end   = field<Ptr*>(weapon, 0x18);
        if (begin && end && end > begin) {
            const ptrdiff_t n = end - begin;
            if (n > 0 && n <= 32 && readable(begin, static_cast<size_t>(n) * sizeof(Ptr))) {
                for (ptrdiff_t i = 0; i < n; ++i) {
                    Ptr holder = begin[i];
                    if (!holder || !readable(holder, sizeof(Ptr))) continue;
                    Ptr child = *reinterpret_cast<Ptr*>(holder);
                    if (child) inspect_mesh_layers_rec(child, out_cnt, out_sh_ok, 1);
                }
            }
        }
    }
}

inline void apply_one_mesh_layer(unsigned char* g, Ptr weapon, const char* key,
                                 const char* shader_name, uint32_t rgba,
                                 float sx, float sy, float scale, float amp) {
    if (!shader_name || !*shader_name) return;
    alignas(16) unsigned char desc[logic::SHADER_DESC_SIZE]{};
    init_shader_desc(g, desc, sx, sy, scale, amp);
    auto add_fn = method<AddShFxFn>(weapon, logic::VTBL_WEAPON_ADD_SHFX);
    auto col_fn = method<SetShColorFn>(weapon, logic::VTBL_WEAPON_SET_SHCOLOR);
    add_fn(weapon, 0, key, shader_name, nullptr, nullptr, 0, nullptr, desc);
    const uint32_t color3[3] = {0u, rgba, 0u};
    col_fn(weapon, key, color3, desc);
    destroy_shader_desc(g, desc);
}

inline void apply_mesh_overlays(unsigned char* g, Ptr weapon, logic::WeaponObjKind kind,
                                unsigned int tier, int& out_cnt, int& out_sh_ok) {
    out_cnt = 0;
    out_sh_ok = 0;
    if (!g || !weapon || !iat_ready(g)) return;
    if (!logic::mat_api_ready_for_kind(
            kind,
            g_mat_api_ok.load(std::memory_order_acquire),
            g_c3d_mat_api_ok.load(std::memory_order_acquire))) {
        return;
    }
    if (tier < logic::TIER_MIN || tier > logic::TIER_MAX) return;
    const logic::MeshOverlaySpec& spec = logic::MESH_OVERLAYS[tier];
    apply_one_mesh_layer(g, weapon, logic::MAT_LAYER_KEY_1, spec.shader1, spec.rgba1,
                         spec.shift_x1, spec.shift_y1, spec.scale1, spec.amp1);
    if (spec.shader2) {
        apply_one_mesh_layer(g, weapon, logic::MAT_LAYER_KEY_2, spec.shader2, spec.rgba2,
                             spec.shift_x2, spec.shift_y2, spec.scale2, spec.amp2);
    }
    inspect_mesh_layers(weapon, kind, out_cnt, out_sh_ok);
}

inline int resolve_dummy_pos(Ptr weapon, const char* name, float* out) {
    if (!weapon || !name || !out) return 0;
    auto get_dummy = method<DummyPosFn>(weapon, logic::VTBL_WEAPON_DUMMY_POS);
    float t = 0.0f;
    if (logic::parse_spine_dummy_t(name, t)) {
        float p_end[3]{}, p_front[3]{};
        if (get_dummy(weapon, logic::DUMMY_TRAIL_END, p_end) != 0 &&
            get_dummy(weapon, logic::DUMMY_TRAIL_FRONT, p_front) != 0) {
            out[0] = p_end[0] + (p_front[0] - p_end[0]) * t;
            out[1] = p_end[1] + (p_front[1] - p_end[1]) * t;
            out[2] = p_end[2] + (p_front[2] - p_end[2]) * t;
            g_sp_last_pct.store(static_cast<int>(t * 100.0f + 0.5f), std::memory_order_relaxed);
            for (int k = 0; k < 3; ++k) {
                g_sp_end_bits[k].store(f2u(p_end[k]), std::memory_order_relaxed);
                g_sp_front_bits[k].store(f2u(p_front[k]), std::memory_order_relaxed);
                g_sp_out_bits[k].store(f2u(out[k]), std::memory_order_relaxed);
            }
            g_spine_hits.fetch_add(1, std::memory_order_relaxed);
            return 1;
        }
        return 0;
    }
    return get_dummy(weapon, name, out);
}

inline bool attach_one_raw(unsigned char* g, Ptr weapon, Ptr engine, int slot_id,
                           const char* effect_name, const char* dummy_name, float scale,
                           uint32_t entity_tag, uint8_t player_flag) {
    Ptr effect = native<LoadFxFn>(logic::RVA_LOAD_EFFECT)(engine, effect_name);
    if (!effect) {
        ++AetherfallWeaponPlusDiagnostics[3];
        return false;
    }

    alignas(16) unsigned char params[logic::PARAMS_SIZE]{};
    auto str_ctor   = *reinterpret_cast<StrCtorFn*>(g + logic::RVA_IAT_STR_CTOR);
    auto str_clear  = *reinterpret_cast<StrClearFn*>(g + logic::RVA_IAT_STR_CLEAR);
    auto str_assign = *reinterpret_cast<StrAssignFn*>(g + logic::RVA_IAT_STR_ASSIGN);
    auto str_dtor   = *reinterpret_cast<StrDtorFn*>(g + logic::RVA_IAT_STR_DTOR);

    Ptr dummy_str = params + 0x08;
    str_ctor(dummy_str);
    str_clear(dummy_str);
    str_assign(dummy_str, dummy_name);

    const uint32_t flags = logic::PARAMS_FLAGS_SINGLE_DUMMY;
    const uint32_t const_5d = logic::PARAMS_CONST_5D;

    std::memcpy(params + 0x00, &flags, sizeof(flags));
    std::memcpy(params + 0x30, &effect, sizeof(effect));
    std::memcpy(params + 0x40, &entity_tag, sizeof(entity_tag));
    std::memcpy(params + 0x44, &const_5d, sizeof(const_5d));
    params[0x4c] = player_flag;
    std::memcpy(params + 0x50, &scale, sizeof(scale));

    method<AttachFxFn>(weapon, logic::VTBL_WEAPON_ATTACH_FX)(weapon, slot_id, params);
    str_dtor(dummy_str);
    ++AetherfallWeaponPlusDiagnostics[2];
    return true;
}

inline bool apply_to_weapon(unsigned char* g, Ptr weapon, Ptr equip_rec, int64_t hand_idx,
                            uint32_t skin_id, uint16_t param, uint32_t entity_tag,
                            uint8_t player_flag, bool is_ui3d, DiagEvent* out_ev,
                            bool attach_dark = false) {
    (void)hand_idx;
    if (!g || !weapon || !equip_rec) return false;

    const logic::WeaponObjKind obj_kind = classify_weapon_obj(weapon);

    // Always strip all previous additive particle slots + mesh shader layers first.
    detach_slots(weapon);
    remove_mesh_overlays(g, weapon, obj_kind);

    const logic::RuntimeConfig cfg = refresh_config();
    if (!cfg.enabled) return false;

    const unsigned int tier = logic::unpack_tier(param);
    if (out_ev) {
        out_ev->skin_id = skin_id;
        out_ev->param = param;
        out_ev->tier = tier;
    }
    if (!logic::is_aura_skin_id(skin_id)) return false;

    const char* effect_name = logic::effect_name_for_tier(tier);
    if (!effect_name || !iat_ready(g)) return false;

    Ptr isystem = global<Ptr>(logic::RVA_ISYSTEM);
    if (!isystem) return false;
    Ptr engine = method<Ptr(*)(Ptr)>(isystem, logic::VTBL_ISYSTEM_3DENGINE)(isystem);
    if (!engine) return false;

    const bool is_shield = logic::is_shield_skin_id(skin_id);
    auto get_dummy = method<DummyPosFn>(weapon, logic::VTBL_WEAPON_DUMMY_POS);
    float p_end[3]{}, p_front[3]{}, p_enh[3]{};
    const bool has_end   = get_dummy(weapon, logic::DUMMY_TRAIL_END, p_end) != 0;
    const bool has_front = !is_shield && get_dummy(weapon, logic::DUMMY_TRAIL_FRONT, p_front) != 0;
    const bool has_enh   = get_dummy(weapon, logic::DUMMY_ENHANCE, p_enh) != 0;
    const char* base_dummy = has_end ? logic::DUMMY_TRAIL_END : (has_enh ? logic::DUMMY_ENHANCE : logic::DUMMY_TRAIL_END);
    const float span_m = (!is_shield && has_end && has_front) ? logic::compute_span_m(p_end, p_front) : 0.0f;
    const float base_scale = field<float>(equip_rec, logic::OFF_EQUIP_REC_SCALE);
    const float fit_scale = is_shield
        ? logic::compute_shield_fit_scale(base_scale)
        : logic::compute_fit_scale(base_scale, has_end, has_front, span_m);
    const float mid_scale = is_shield ? 0.0f : logic::compute_mid_scale(base_scale, span_m);

    if (out_ev) {
        out_ev->has_end = has_end ? 1 : 0;
        std::memcpy(out_ev->p_end, p_end, sizeof(p_end));
        out_ev->has_front = has_front ? 1 : 0;
        std::memcpy(out_ev->p_front, p_front, sizeof(p_front));
        out_ev->has_enh = has_enh ? 1 : 0;
        std::memcpy(out_ev->p_enh, p_enh, sizeof(p_enh));
        out_ev->span_m = span_m;
        out_ev->base_scale = base_scale;
        out_ev->fit_scale = fit_scale;
        out_ev->mid_scale = mid_scale;
        out_ev->base_dummy = base_dummy;
        out_ev->flags = logic::PARAMS_FLAGS_SINGLE_DUMMY;
        out_ev->entity_tag = entity_tag;
        out_ev->player_flag = player_flag;
        out_ev->obj_kind = static_cast<int>(obj_kind);
    }

    // Layer A: Real 3D weapon/shield mesh shader overlay (CStatObjInstance / CryCharInstance / CAnimObject).
    int mat_cnt = 0, mat_sh = 0;
    if (cfg.mat_enabled) {
        apply_mesh_overlays(g, weapon, obj_kind, tier, mat_cnt, mat_sh);
        if (out_ev) {
            out_ev->mat_cnt = mat_cnt;
            out_ev->mat_sh = mat_sh;
            probe_sub_shader_diag(weapon, obj_kind, out_ev);
        }
    }

    // UI3DView::Render (Game.dll 0x48d270..0x48da70) renders offscreen RTT with no CParticleManager
    // pass and CryAnim Draw (0x16e0a0) never calls UpdateFX; keep Layer A mesh shader only there.
    if (is_ui3d) {
        const bool attached = logic::ui3d_should_count_attach(mat_cnt, mat_sh, cfg.mat_enabled);
        if (attached) {
            g_ui3d_attaches.fetch_add(1, std::memory_order_relaxed);
        }
        g_ui3d_last_skin.store(skin_id, std::memory_order_relaxed);
        g_ui3d_last_tier.store(tier, std::memory_order_relaxed);
        g_ui3d_last_hand.store(static_cast<int>(hand_idx), std::memory_order_relaxed);
        g_ui3d_last_kind.store(static_cast<int>(obj_kind), std::memory_order_relaxed);
        g_ui3d_last_mc.store(mat_cnt, std::memory_order_relaxed);
        g_ui3d_last_msh.store(mat_sh, std::memory_order_relaxed);
        g_ui3d_last_0c.store(0, std::memory_order_relaxed);
        g_ui3d_last_hlx.store(0, std::memory_order_relaxed);
        g_ui3d_last_sp_bits.store(f2u(span_m), std::memory_order_relaxed);
        return attached;
    }

    // Layer B1: Compact base/hilt anchor (weapons & shields; shields stop here — no stretched spine).
    const bool attached_base = attach_one_raw(
        g, weapon, engine, logic::WEAPON_SLOT_ADDITIVE, effect_name, base_dummy,
        fit_scale, entity_tag, player_flag);
    if (out_ev) {
        out_ev->fx_ptr_ok = attached_base ? 1 : 0;
        out_ev->slot0c_ok = attached_base ? 1 : 0;
    }
    if (attached_base) {
        AetherfallWeaponPlusDiagnostics[5] = tier;
    }

    if (is_shield) return attached_base;

    // Layer B4: True 3D double-helix plasma + crackling lightning CGF coils along FX_Trail_End -> FX_Trail_Front.
    if (has_end && has_front && span_m >= logic::TIP_MIN_SPAN_M) {
        if (const char* helix_name = logic::helix_effect_name_for_tier(tier)) {
            const float helix_scale = logic::compute_helix_scale(base_scale, span_m);
            if (helix_scale > 0.0f) {
                attach_one_raw(
                    g, weapon, engine, logic::WEAPON_SLOT_HELIX, helix_name, logic::DUMMY_TRAIL_END,
                    helix_scale, entity_tag, player_flag);
            }
        }
        // Layer B5 (v18/v19): Full v15 af_dark_sheath.cgf (0x45) + af_void_smoke.dds (0x46..0x4a) ONLY when drawn.
        if (attach_dark) {
            if (const char* dark_name = logic::dark_in_effect_name_for_tier(tier)) {
                const float dark_scale = logic::compute_helix_scale(base_scale, span_m);
                if (dark_scale > 0.0f &&
                    attach_one_raw(g, weapon, engine, logic::WEAPON_SLOT_DARK, dark_name,
                                   logic::DUMMY_TRAIL_END, dark_scale, entity_tag, player_flag)) {
                    g_dark_in_count.fetch_add(1, std::memory_order_relaxed);
                }
            }
            attach_void_smoke_slots(g, weapon, engine, tier, has_end, has_front, span_m,
                                    fit_scale, mid_scale, entity_tag, player_flag, cfg.spine_enabled);
        }
    }

    // Layer B2: Adaptive multi-point spine particles along lerp(FX_Trail_End, FX_Trail_Front, t).
    if (cfg.spine_enabled && g_spine_hook_ok.load(std::memory_order_relaxed)) {
        const logic::SpinePlan plan = logic::compute_spine_plan(has_end, has_front, span_m);
        if (out_ev) out_ev->spine_n = plan.count;
        if (const char* mid_name = logic::mid_effect_name_for_tier(tier)) {
            int ok = 0;
            for (int i = 0; i < plan.count; ++i) {
                if (attach_one_raw(g, weapon, engine, plan.slots[i], mid_name, plan.dummies[i],
                                   mid_scale, entity_tag, player_flag)) {
                    ++ok;
                }
            }
            if (out_ev) out_ev->spine_ok = ok;
        }
    }

    // Layer B3: Refined tip accent (slot 0x0b @ FX_Trail_Front when span_m >= 0.20 m).
    if (logic::should_attach_tip(has_front, span_m)) {
        if (out_ev) out_ev->tip_ok = 1;
        if (const char* tip_name = logic::tip_effect_name_for_tier(tier)) {
            const bool attached_tip = attach_one_raw(
                g, weapon, engine, logic::WEAPON_SLOT_TIP, tip_name, logic::DUMMY_TRAIL_FRONT,
                fit_scale, entity_tag, player_flag);
            if (out_ev) out_ev->slot0b_ok = attached_tip ? 1 : 0;
        }
    }
    return attached_base;
}

inline bool lookup_char_select_fx(unsigned char* g, Ptr target_player,
                                  uint32_t& out_ms, uint16_t& out_mp,
                                  uint32_t& out_os, uint16_t& out_op);

inline Ptr resolve_self_char_world(unsigned char* g) {
    if (!g) return nullptr;
    Ptr world = g + logic::RVA_WORLD;
    if (!readable(world, sizeof(Ptr))) return nullptr;
    Ptr world_vt = *reinterpret_cast<Ptr*>(world);
    if (!world_vt || !readable(world_vt, 0x1e8)) return nullptr;
    Ptr entity = method<Ptr(*)(Ptr)>(world, 0x1e0)(world);
    if (!entity || !readable(entity, sizeof(Ptr))) return nullptr;
    Ptr components = method<Ptr(*)(Ptr)>(entity, 0xc0)(entity);
    if (!components || !readable(components, sizeof(Ptr))) return nullptr;
    Ptr self_char = nullptr;
    method<void(*)(Ptr, int, Ptr*)>(components, 0x50)(components, 2, &self_char);
    if (!self_char || !readable(self_char, logic::OFF_PLAYER_ENCHANT_0 + logic::OFF_PLAYER_HAND_STRIDE + sizeof(uint16_t))) {
        return nullptr;
    }
    return self_char;
}

inline void on_weapon_fx(Ptr player, Ptr weapon, Ptr equip_rec, int64_t hand_idx) {
    ++AetherfallWeaponPlusDiagnostics[1];
    DiagEvent ev{};
    ev.hand = hand_idx;
    if (!player || !weapon || !equip_rec || (hand_idx != 0 && hand_idx != 1)) {
        record_diag_event(ev);
        return;
    }
    auto* g = game();
    if (!g) {
        record_diag_event(ev);
        return;
    }
    const auto* player_bytes = static_cast<const unsigned char*>(player);
    const size_t hand_off = static_cast<size_t>(hand_idx) * logic::OFF_PLAYER_HAND_STRIDE;
    uint32_t skin_id = 0;
    uint16_t param = 0;
    std::memcpy(&skin_id, player_bytes + logic::OFF_PLAYER_SKIN_0 + hand_off, sizeof(skin_id));
    std::memcpy(&param, player_bytes + logic::OFF_PLAYER_ENCHANT_0 + hand_off, sizeof(param));
    // Guard against 0x2679c0 -> 0x267dd1 stripping a CharSelect pedestal whose player+0x124c is 0.
    if (logic::unpack_tier(param) == 0 && aion2_lobby::visible_lobby()) {
        uint32_t csel_s[2]{};
        uint16_t csel_p[2]{};
        if (lookup_char_select_fx(g, player, csel_s[0], csel_p[0], csel_s[1], csel_p[1]) &&
            logic::unpack_tier(csel_p[hand_idx]) > 0) {
            skin_id = csel_s[hand_idx];
            param = csel_p[hand_idx];
        }
    }
    ev.skin_id = skin_id;
    ev.param = param;
    ev.tier = logic::unpack_tier(param);

    Ptr entity = field<Ptr>(player, logic::OFF_PLAYER_ENTITY);
    const uint32_t entity_tag = entity
        ? static_cast<uint32_t>(method<uint16_t(*)(Ptr)>(entity, logic::VTBL_ENTITY_TAG)(entity))
        : 0u;
    const uint8_t player_flag = method<uint8_t(*)(Ptr)>(player, logic::VTBL_PLAYER_FLAG)(player);
    Ptr self_world = resolve_self_char_world(g);
    int posture = 0;
    if (self_world && readable(player_bytes + logic::OFF_PLAYER_POSTURE, sizeof(int))) {
        std::memcpy(&posture, player_bytes + logic::OFF_PLAYER_POSTURE, sizeof(posture));
    }
    const bool drawn = (self_world != nullptr) && logic::is_weapon_drawn_posture(posture);
    tl_detach_src = 1;
    apply_to_weapon(g, weapon, equip_rec, hand_idx, skin_id, param, entity_tag, player_flag, false, &ev, drawn);
    tl_detach_src = 0;
    if (self_world && player == self_world) {
        const size_t h = static_cast<size_t>(hand_idx);
        g_dark_last_w[h] = reinterpret_cast<uintptr_t>(weapon);
        g_dark_last_tier[h] = logic::is_aura_skin_id(skin_id) ? logic::unpack_tier(param) : 0u;
        g_dark_last_drawn[h] = drawn;
        g_dark_clear_ms[h] = 0;
        g_dark_last_posture.store(posture, std::memory_order_relaxed);
        g_dark_last_drawn_flag.store(drawn ? 1 : 0, std::memory_order_relaxed);
        g_dark_dbg_onfx_p.store(posture, std::memory_order_relaxed);
        g_dark_dbg_onfx_d.store(drawn ? 1 : 0, std::memory_order_relaxed);
    }
    record_diag_event(ev);
}

inline Ptr resolve_self_char_for_wardrobe(unsigned char* g, Ptr ui3dview) {
    if (!g || !ui3dview || !readable(g + logic::RVA_DIALOGS + logic::DIALOG_ITEM_PREVIEW * 8, sizeof(Ptr))) {
        return nullptr;
    }
    Ptr dlg110 = *reinterpret_cast<Ptr*>(g + logic::RVA_DIALOGS + logic::DIALOG_ITEM_PREVIEW * 8);
    if (!dlg110 || !readable(dlg110, 0x540)) return nullptr;
    if (ui3dview != field<Ptr>(dlg110, 0x528) &&
        ui3dview != field<Ptr>(dlg110, 0x530) &&
        ui3dview != field<Ptr>(dlg110, 0x538)) {
        return nullptr;
    }
    Ptr world = g + logic::RVA_WORLD;
    if (!readable(world, sizeof(Ptr))) return nullptr;
    Ptr world_vt = *reinterpret_cast<Ptr*>(world);
    if (!world_vt || !readable(world_vt, 0x1e8)) return nullptr;
    Ptr entity = method<Ptr(*)(Ptr)>(world, 0x1e0)(world);
    if (!entity || !readable(entity, sizeof(Ptr))) return nullptr;
    Ptr components = method<Ptr(*)(Ptr)>(entity, 0xc0)(entity);
    if (!components || !readable(components, sizeof(Ptr))) return nullptr;
    Ptr self_char = nullptr;
    method<void(*)(Ptr, int, Ptr*)>(components, 0x50)(components, 2, &self_char);
    if (!self_char || !readable(self_char, logic::OFF_PLAYER_ENCHANT_0 + logic::OFF_PLAYER_HAND_STRIDE + sizeof(uint16_t))) {
        return nullptr;
    }
    // Guard against Companion Recruitment preview (which borrows dialog 0x110 for a bot's look).
    if (!readable(ui3dview, logic::OFF_UI3D_LOOK + 0x3e) ||
        !readable(static_cast<unsigned char*>(self_char) + logic::OFF_CHAR_LOOK, 0x3e)) {
        return nullptr;
    }
    if (std::memcmp(static_cast<const unsigned char*>(ui3dview) + logic::OFF_UI3D_LOOK,
                    static_cast<const unsigned char*>(self_char) + logic::OFF_CHAR_LOOK, 0x3e) != 0) {
        return nullptr;
    }
    return self_char;
}

inline void on_ui3dview_gear(Ptr ui3dview) {
    const uintptr_t calls = g_ui3d_calls.fetch_add(1, std::memory_order_relaxed) + 1;
    auto* g = game();
    if (!g || !ui3dview || !readable(ui3dview, logic::OFF_UI3D_ENCHANT + logic::OFF_PLAYER_HAND_STRIDE + sizeof(uint32_t))) {
        return;
    }
    Ptr model = field<Ptr>(ui3dview, logic::OFF_UI3D_MODEL);
    if (!model || !readable(model, logic::OFF_MODEL_SLOT_OFF + sizeof(Ptr))) return;

    Ptr self_char = nullptr;
    bool self_checked = false;
    bool attached_any = false;
    for (int hand = 0; hand < 2; ++hand) {
        const size_t slot_off = (hand == 0) ? logic::OFF_MODEL_SLOT_MAIN : logic::OFF_MODEL_SLOT_OFF;
        Ptr equip_rec = field<Ptr>(model, slot_off);
        if (!equip_rec || !readable(equip_rec, logic::OFF_EQUIP_INST_FALLBACK + sizeof(Ptr))) continue;
        Ptr weapon = field<Ptr>(equip_rec, logic::OFF_EQUIP_INST_PRIMARY);
        if (!weapon) weapon = field<Ptr>(equip_rec, logic::OFF_EQUIP_INST_FALLBACK);
        if (!weapon || !readable(weapon, sizeof(Ptr))) continue;

        const size_t hand_off = static_cast<size_t>(hand) * logic::OFF_PLAYER_HAND_STRIDE;
        const uint32_t skin_id = field<uint32_t>(ui3dview, logic::OFF_UI3D_GEAR + hand_off);
        uint16_t param = static_cast<uint16_t>(field<uint32_t>(ui3dview, logic::OFF_UI3D_ENCHANT + hand_off));
        if (logic::unpack_tier(param) == 0 && logic::is_aura_skin_id(skin_id)) {
            if (!self_checked) {
                self_char = resolve_self_char_for_wardrobe(g, ui3dview);
                self_checked = true;
            }
            if (self_char) {
                std::memcpy(&param, static_cast<const unsigned char*>(self_char) + logic::OFF_PLAYER_ENCHANT_0 + hand_off,
                            sizeof(param));
            }
        }
        tl_detach_src = 2;
        if (apply_to_weapon(g, weapon, equip_rec, hand, skin_id, param,
                            logic::UI3D_ENTITY_TAG, logic::UI3D_PLAYER_FLAG, true, nullptr)) {
            attached_any = true;
        }
        tl_detach_src = 0;
    }
    if (attached_any || calls <= 8 || (calls & 31) == 0) {
        write_diag_snapshot();
    }
}

using GetCharWeaponFxFn = int(__cdecl*)(uint32_t, uint32_t*, uint16_t*, uint32_t*, uint16_t*);
using GetCharWeaponFxSeqFn = uint32_t(__cdecl*)();

inline GetCharWeaponFxFn resolve_bridge_char_fx() {
    static std::atomic<GetCharWeaponFxFn> cached{nullptr};
    if (auto fn = cached.load(std::memory_order_acquire)) return fn;
    HMODULE mod = GetModuleHandleW(L"AionIconBridge.dll");
    if (!mod) return nullptr;
    auto fn = reinterpret_cast<GetCharWeaponFxFn>(GetProcAddress(mod, "AionIconBridgeGetCharWeaponFx"));
    if (fn) {
        cached.store(fn, std::memory_order_release);
        g_sel_fx_bridge_ok.store(1, std::memory_order_relaxed);
    }
    return fn;
}

inline uint32_t query_bridge_char_fx_seq() {
    static std::atomic<GetCharWeaponFxSeqFn> cached{nullptr};
    auto fn = cached.load(std::memory_order_acquire);
    if (!fn) {
        HMODULE mod = GetModuleHandleW(L"AionIconBridge.dll");
        if (!mod) return 0;
        fn = reinterpret_cast<GetCharWeaponFxSeqFn>(GetProcAddress(mod, "AionIconBridgeCharWeaponFxSeq"));
        if (!fn) return 0;
        cached.store(fn, std::memory_order_release);
    }
    return fn();
}

inline Ptr resolve_pedestal_player_char(unsigned char* mgr, size_t slot_idx) {
    if (!mgr || slot_idx >= logic::MAX_CSEL_SLOTS) return nullptr;
    if (!readable(mgr + logic::OFF_CSEL_ENTITIES + slot_idx * sizeof(Ptr), sizeof(Ptr))) return nullptr;
    Ptr entity = field<Ptr>(mgr, logic::OFF_CSEL_ENTITIES + slot_idx * sizeof(Ptr));
    if (!entity || !readable(entity, sizeof(Ptr))) return nullptr;
    Ptr ent_vt = *reinterpret_cast<Ptr*>(entity);
    if (!ent_vt || !readable(ent_vt, 0xc8)) return nullptr;
    Ptr components = method<Ptr(*)(Ptr)>(entity, 0xc0)(entity);
    if (!components || !readable(components, sizeof(Ptr))) return nullptr;
    Ptr comp_vt = *reinterpret_cast<Ptr*>(components);
    if (!comp_vt || !readable(comp_vt, 0x58)) return nullptr;
    Ptr player_char = nullptr;
    method<void(*)(Ptr, int, Ptr*)>(components, 0x50)(components, 1, &player_char);
    if (!player_char || !readable(player_char, logic::OFF_PLAYER_MODEL + sizeof(Ptr))) return nullptr;
    return player_char;
}

inline bool lookup_char_select_fx(unsigned char* g, Ptr target_player,
                                  uint32_t& out_ms, uint16_t& out_mp,
                                  uint32_t& out_os, uint16_t& out_op) {
    out_ms = out_os = 0; out_mp = out_op = 0;
    auto get_fx = resolve_bridge_char_fx();
    if (!g || !target_player || !get_fx) return false;
    unsigned char* mgr = g + logic::RVA_CHAR_SELECT_MGR;
    if (!readable(mgr, logic::OFF_CSEL_VEC_END + sizeof(Ptr))) return false;
    Ptr* begin = field<Ptr*>(mgr, logic::OFF_CSEL_VEC_BEGIN);
    Ptr* end = field<Ptr*>(mgr, logic::OFF_CSEL_VEC_END);
    if (!begin || !end || end <= begin) return false;
    size_t count = static_cast<size_t>(end - begin);
    if (count > logic::MAX_CSEL_SLOTS) count = logic::MAX_CSEL_SLOTS;
    if (!readable(begin, count * sizeof(Ptr))) return false;
    for (size_t i = 0; i < count; ++i) {
        if (resolve_pedestal_player_char(mgr, i) != target_player) continue;
        Ptr entry = begin[i];
        if (!entry || !readable(entry, sizeof(uint32_t))) return false;
        const uint32_t pid = field<uint32_t>(entry, 0x00);
        return get_fx(pid, &out_ms, &out_mp, &out_os, &out_op) != 0;
    }
    return false;
}

inline void sweep_char_select_pedestals(unsigned char* g, int hint_slot, Ptr hint_player) {
    const uintptr_t sweeps = g_sel_fx_sweeps.fetch_add(1, std::memory_order_relaxed) + 1;
    g_sel_fx_last_slot.store(hint_slot, std::memory_order_relaxed);
    if (!g) return;
    unsigned char* mgr = g + logic::RVA_CHAR_SELECT_MGR;
    if (!readable(mgr, logic::OFF_CSEL_VEC_END + sizeof(Ptr))) return;
    auto get_fx = resolve_bridge_char_fx();
    g_sel_fx_last_seq.store(query_bridge_char_fx_seq(), std::memory_order_relaxed);
    Ptr* begin = field<Ptr*>(mgr, logic::OFF_CSEL_VEC_BEGIN);
    Ptr* end = field<Ptr*>(mgr, logic::OFF_CSEL_VEC_END);
    if (!begin || !end || end <= begin) {
        g_sel_fx_last_cnt.store(0, std::memory_order_relaxed);
        if (sweeps <= 4) write_diag_snapshot();
        return;
    }
    size_t count = static_cast<size_t>(end - begin);
    if (count > logic::MAX_CSEL_SLOTS) count = logic::MAX_CSEL_SLOTS;
    if (!readable(begin, count * sizeof(Ptr))) return;
    g_sel_fx_last_cnt.store(static_cast<int>(count), std::memory_order_relaxed);

    if (!get_fx) {
        if (sweeps <= 4) write_diag_snapshot();
        return;
    }

    int found = 0;
    bool attached_any = false;
    for (size_t i = 0; i < count; ++i) {
        Ptr entry = begin[i];
        if (!entry || !readable(entry, sizeof(uint32_t))) continue;
        const uint32_t pid = field<uint32_t>(entry, 0x00);
        uint32_t skins[2]{};
        uint16_t params[2]{};
        if (get_fx(pid, &skins[0], &params[0], &skins[1], &params[1]) == 0) continue;
        ++found;
        Ptr player = (hint_player && static_cast<int>(i) == hint_slot)
            ? hint_player
            : resolve_pedestal_player_char(mgr, i);
        if (!player || !readable(player, logic::OFF_PLAYER_MODEL + sizeof(Ptr))) continue;
        Ptr model = field<Ptr>(player, logic::OFF_PLAYER_MODEL);
        if (!model || !readable(model, logic::OFF_MODEL_SLOT_OFF + sizeof(Ptr))) continue;
        Ptr entity = field<Ptr>(player, logic::OFF_PLAYER_ENTITY);
        const uint32_t entity_tag = entity
            ? static_cast<uint32_t>(method<uint16_t(*)(Ptr)>(entity, logic::VTBL_ENTITY_TAG)(entity))
            : logic::UI3D_ENTITY_TAG;
        for (int hand = 0; hand < 2; ++hand) {
            if (!logic::is_aura_skin_id(skins[hand]) || logic::unpack_tier(params[hand]) == 0) continue;
            const size_t slot_off = (hand == 0) ? logic::OFF_MODEL_SLOT_MAIN : logic::OFF_MODEL_SLOT_OFF;
            Ptr equip_rec = field<Ptr>(model, slot_off);
            if (!equip_rec || !readable(equip_rec, logic::OFF_EQUIP_INST_FALLBACK + sizeof(Ptr))) continue;
            Ptr weapon = field<Ptr>(equip_rec, logic::OFF_EQUIP_INST_PRIMARY);
            int er_src = static_cast<int>(logic::OFF_EQUIP_INST_PRIMARY);
            if (!weapon) {
                weapon = field<Ptr>(equip_rec, logic::OFF_EQUIP_INST_FALLBACK);
                er_src = static_cast<int>(logic::OFF_EQUIP_INST_FALLBACK);
            }
            if (!weapon || !readable(weapon, sizeof(Ptr))) continue;
            DiagEvent sev{};
            tl_detach_src = 6;
            const bool ok = apply_to_weapon(g, weapon, equip_rec, hand, skins[hand], params[hand],
                                            entity_tag, logic::UI3D_PLAYER_FLAG, false, &sev);
            tl_detach_src = 0;
            if (ok) {
                g_sel_fx_attaches.fetch_add(1, std::memory_order_relaxed);
                g_sel_fx_last_pid.store(pid, std::memory_order_relaxed);
                g_sel_fx_last_skin.store(skins[hand], std::memory_order_relaxed);
                g_sel_fx_last_tier.store(logic::unpack_tier(params[hand]), std::memory_order_relaxed);
                g_sel_fx_last_hand.store(hand, std::memory_order_relaxed);
                if (i == 0 || g_sel_dbg_w.load(std::memory_order_relaxed) == 0) {
                    const uintptr_t wptr = reinterpret_cast<uintptr_t>(weapon);
                    if (wptr != g_sel_dbg_w.load(std::memory_order_relaxed)) {
                        g_sel_dbg_det_after.store(0, std::memory_order_relaxed);
                        g_sel_dbg_det_src.store(0, std::memory_order_relaxed);
                        g_sel_dbg_aeq_miss.store(0, std::memory_order_relaxed);
                    }
                    g_sel_dbg_player.store(reinterpret_cast<uintptr_t>(player), std::memory_order_relaxed);
                    g_sel_dbg_w.store(wptr, std::memory_order_relaxed);
                    g_sel_dbg_er.store(er_src, std::memory_order_relaxed);
                    g_sel_dbg_end.store(sev.has_end, std::memory_order_relaxed);
                    g_sel_dbg_fr.store(sev.has_front, std::memory_order_relaxed);
                    g_sel_dbg_sp_bits.store(f2u(sev.span_m), std::memory_order_relaxed);
                    g_sel_dbg_et.store(sev.entity_tag, std::memory_order_relaxed);
                    g_sel_dbg_pf.store(sev.player_flag, std::memory_order_relaxed);
                    g_sel_dbg_0c.store(sev.slot0c_ok, std::memory_order_relaxed);
                    g_sel_dbg_0b.store(sev.slot0b_ok, std::memory_order_relaxed);
                    g_sel_dbg_hlx.store((sev.has_end && sev.has_front && sev.span_m >= logic::TIP_MIN_SPAN_M &&
                                         logic::helix_effect_name_for_tier(sev.tier) != nullptr) ? 1 : 0,
                                        std::memory_order_relaxed);
                    g_sel_dbg_mc.store(sev.mat_cnt, std::memory_order_relaxed);
                    g_sel_dbg_msh.store(sev.mat_sh, std::memory_order_relaxed);
                    g_sel_dbg_kind.store(sev.obj_kind, std::memory_order_relaxed);
                    g_sel_dbg_vis.store(aion2_lobby::visible_lobby() ? 1 : 0, std::memory_order_relaxed);
                }
                attached_any = true;
            }
        }
    }
    g_sel_fx_last_found.store(found, std::memory_order_relaxed);
    if (attached_any || sweeps <= 8 || (sweeps & 15) == 0) {
        write_diag_snapshot();
    }
}

inline void on_charsel_pedestal(Ptr player, int32_t slot_idx) {
    sweep_char_select_pedestals(game(), static_cast<int>(slot_idx), player);
}

inline void apply_pedestal_player(Ptr player, int src_id) {
    const uintptr_t calls = (src_id == 1)
        ? (g_cust_calls.fetch_add(1, std::memory_order_relaxed) + 1)
        : (src_id == 2 ? (g_sel_calls.fetch_add(1, std::memory_order_relaxed) + 1)
                       : (g_aeq_calls.fetch_add(1, std::memory_order_relaxed) + 1));
    auto* g = game();
    if (!g || !player || !readable(player, logic::OFF_PLAYER_ENCHANT_0 + logic::OFF_PLAYER_HAND_STRIDE + sizeof(uint16_t))) {
        return;
    }
    Ptr model = field<Ptr>(player, logic::OFF_PLAYER_MODEL);
    uint32_t s0 = 0;
    uint16_t p0 = 0;
    std::memcpy(&s0, static_cast<const unsigned char*>(player) + logic::OFF_PLAYER_SKIN_0, sizeof(s0));
    std::memcpy(&p0, static_cast<const unsigned char*>(player) + logic::OFF_PLAYER_ENCHANT_0, sizeof(p0));
    Ptr eq0 = (model && readable(model, logic::OFF_MODEL_SLOT_OFF + sizeof(Ptr)))
        ? field<Ptr>(model, logic::OFF_MODEL_SLOT_MAIN) : nullptr;
    Ptr w0 = nullptr;
    if (eq0 && readable(eq0, logic::OFF_EQUIP_INST_FALLBACK + sizeof(Ptr))) {
        w0 = field<Ptr>(eq0, logic::OFF_EQUIP_INST_PRIMARY);
        if (!w0) w0 = field<Ptr>(eq0, logic::OFF_EQUIP_INST_FALLBACK);
    }
    if (src_id == 2 || g_cust_attaches.load(std::memory_order_relaxed) == 0 || s0 != 0) {
        g_cust_dbg_m.store(model ? 1 : 0, std::memory_order_relaxed);
        g_cust_dbg_eq0.store(eq0 ? 1 : 0, std::memory_order_relaxed);
        g_cust_dbg_w0.store(w0 ? 1 : 0, std::memory_order_relaxed);
        g_cust_dbg_s0.store(s0, std::memory_order_relaxed);
        g_cust_dbg_p0.store(p0, std::memory_order_relaxed);
        g_cust_last_src.store(src_id, std::memory_order_relaxed);
    }
    if (!model || !readable(model, logic::OFF_MODEL_SLOT_OFF + sizeof(Ptr))) {
        if (calls <= 12) write_diag_snapshot();
        return;
    }

    uint32_t csel_s[2]{};
    uint16_t csel_p[2]{};
    const bool vis_lobby = aion2_lobby::visible_lobby();
    const bool has_csel = vis_lobby &&
        lookup_char_select_fx(g, player, csel_s[0], csel_p[0], csel_s[1], csel_p[1]);
    if (reinterpret_cast<uintptr_t>(player) == g_sel_dbg_player.load(std::memory_order_relaxed) &&
        (!has_csel || logic::unpack_tier(csel_p[0]) == 0)) {
        g_sel_dbg_aeq_miss.fetch_add(1, std::memory_order_relaxed);
        g_sel_dbg_vis.store(vis_lobby ? 1 : 0, std::memory_order_relaxed);
    }

    Ptr entity = field<Ptr>(player, logic::OFF_PLAYER_ENTITY);
    const uint32_t entity_tag = entity
        ? static_cast<uint32_t>(method<uint16_t(*)(Ptr)>(entity, logic::VTBL_ENTITY_TAG)(entity))
        : logic::UI3D_ENTITY_TAG;
    bool attached_any = false;
    for (int hand = 0; hand < 2; ++hand) {
        const size_t slot_off = (hand == 0) ? logic::OFF_MODEL_SLOT_MAIN : logic::OFF_MODEL_SLOT_OFF;
        Ptr equip_rec = field<Ptr>(model, slot_off);
        if (!equip_rec || !readable(equip_rec, logic::OFF_EQUIP_INST_FALLBACK + sizeof(Ptr))) continue;
        Ptr weapon = field<Ptr>(equip_rec, logic::OFF_EQUIP_INST_PRIMARY);
        if (!weapon) weapon = field<Ptr>(equip_rec, logic::OFF_EQUIP_INST_FALLBACK);
        if (!weapon || !readable(weapon, sizeof(Ptr))) continue;

        const size_t hand_off = static_cast<size_t>(hand) * logic::OFF_PLAYER_HAND_STRIDE;
        uint32_t skin_id = 0;
        uint16_t param = 0;
        std::memcpy(&skin_id, static_cast<const unsigned char*>(player) + logic::OFF_PLAYER_SKIN_0 + hand_off, sizeof(skin_id));
        std::memcpy(&param, static_cast<const unsigned char*>(player) + logic::OFF_PLAYER_ENCHANT_0 + hand_off, sizeof(param));
        if (has_csel && logic::unpack_tier(param) == 0 && logic::unpack_tier(csel_p[hand]) > 0) {
            skin_id = csel_s[hand];
            param = csel_p[hand];
        }
        if (logic::is_aura_skin_id(skin_id)) {
            g_cust_last_skin.store(skin_id, std::memory_order_relaxed);
            g_cust_last_tier.store(logic::unpack_tier(param), std::memory_order_relaxed);
            g_cust_last_hand.store(hand, std::memory_order_relaxed);
            g_cust_last_src.store(src_id, std::memory_order_relaxed);
        }
        tl_detach_src = src_id + 2;  // 3=cust, 4=sel, 5=aeq
        if (apply_to_weapon(g, weapon, equip_rec, hand, skin_id, param, entity_tag, logic::UI3D_PLAYER_FLAG, false, nullptr)) {
            g_cust_attaches.fetch_add(1, std::memory_order_relaxed);
            attached_any = true;
        }
        tl_detach_src = 0;
    }
    if (attached_any || calls <= 16 || (calls & 15) == 0) {
        write_diag_snapshot();
    }
}

inline void on_customize_player(Ptr player) { apply_pedestal_player(player, 1); }
inline void on_selchar_player(Ptr player)   { apply_pedestal_player(player, 2); }
inline void on_applyequip_player(Ptr player){ apply_pedestal_player(player, 3); }

inline uint32_t trail_override(uint32_t stock_trail, Ptr player, Ptr weapon_info) {
    if (!player || !weapon_info || !g_enabled.load(std::memory_order_relaxed)) return stock_trail;
    const size_t hand = static_cast<const unsigned char*>(weapon_info)[logic::OFF_TRAIL_WEAPON_SLOT] == 2 ? 1u : 0u;
    const auto* player_bytes = static_cast<const unsigned char*>(player);
    const size_t hand_off = hand * logic::OFF_PLAYER_HAND_STRIDE;
    uint32_t skin_id = 0;
    std::memcpy(&skin_id, player_bytes + logic::OFF_PLAYER_SKIN_0 + hand_off, sizeof(skin_id));
    if (!logic::is_weapon_skin_id(skin_id)) return stock_trail;
    uint16_t param = 0;
    std::memcpy(&param, player_bytes + logic::OFF_PLAYER_ENCHANT_0 + hand_off, sizeof(param));
    const unsigned int tier = logic::unpack_tier(param);
    if (tier >= logic::TIER_TRAIL_WARP_MIN && tier <= logic::TIER_MAX) {
        g_last_trail_skin = skin_id;
        g_last_trail_tier = tier;
        ++AetherfallWeaponPlusDiagnostics[6];
        return 1u;
    }
    return stock_trail;
}

inline bool patch_site(unsigned char* site, const unsigned char* patch_bytes, size_t len) {
    DWORD old_prot = 0, unused = 0;
    if (!VirtualProtect(site, len, PAGE_EXECUTE_READWRITE, &old_prot)) return false;
    std::memcpy(site, patch_bytes, len);
    VirtualProtect(site, len, old_prot, &unused);
    FlushInstructionCache(GetCurrentProcess(), site, len);
    return true;
}

inline void install_cryanim_hooks() {
    auto* ca = reinterpret_cast<unsigned char*>(GetModuleHandleA("CryAnimation.dll"));
    if (!ca) return;
    g_ca_base.store(reinterpret_cast<uintptr_t>(ca), std::memory_order_release);

    const bool mat_ok =
        verify_vtbl_slot(ca, logic::CA_RVA_CHAR_INST_VTBL, logic::VTBL_WEAPON_ADD_SHFX, logic::CA_RVA_ADD_SHADER_FX) &&
        verify_vtbl_slot(ca, logic::CA_RVA_CHAR_INST_VTBL, logic::VTBL_WEAPON_REM_SHFX, logic::CA_RVA_REM_SHADER_FX) &&
        verify_vtbl_slot(ca, logic::CA_RVA_CHAR_INST_VTBL, logic::VTBL_WEAPON_SET_SHCOLOR, logic::CA_RVA_SET_FX_COLOR) &&
        check_mod_bytes(ca, logic::CA_RVA_ADD_SHADER_FX, logic::SIG_CA_ADD_SHFX.data(), logic::SIG_CA_ADD_SHFX.size()) &&
        check_mod_bytes(ca, logic::CA_RVA_REM_SHADER_FX, logic::SIG_CA_REM_SHFX.data(), logic::SIG_CA_REM_SHFX.size()) &&
        check_mod_bytes(ca, logic::CA_RVA_SET_FX_COLOR, logic::SIG_CA_SET_SHCOLOR.data(), logic::SIG_CA_SET_SHCOLOR.size()) &&
        check_mod_bytes(ca, logic::CA_RVA_SUB_CHECK_NEG, logic::SIG_CA_SUB_CHECK_NEG.data(), logic::SIG_CA_SUB_CHECK_NEG.size()) &&
        verify_vtbl_slot(ca, logic::CA_RVA_ANIM_OBJ_VTBL, logic::VTBL_WEAPON_ADD_SHFX, 0x16dad0) &&
        verify_vtbl_slot(ca, logic::CA_RVA_ANIM_OBJ_VTBL, logic::VTBL_WEAPON_REM_SHFX, 0x16dc70) &&
        verify_vtbl_slot(ca, logic::CA_RVA_ANIM_OBJ_VTBL, logic::VTBL_WEAPON_SET_SHCOLOR, 0x16dfc0);
    g_mat_api_ok.store(mat_ok, std::memory_order_release);

    if (!check_mod_bytes(ca, logic::CA_RVA_SPINE_HOOK, logic::SIG_CA_SPINE_HOOK.data(), logic::SIG_CA_SPINE_HOOK.size())) {
        return;
    }
    unsigned char* ca_relay = alloc_near_addr(ca);
    if (!ca_relay) return;
    const size_t stub_len = logic::emit_spine_dummy_stub(
        ca_relay,
        reinterpret_cast<uintptr_t>(&resolve_dummy_pos),
        reinterpret_cast<uintptr_t>(ca + logic::CA_RVA_SPINE_RESUME));
    unsigned char* spine_site = ca + logic::CA_RVA_SPINE_HOOK;
    unsigned char spine_patch[logic::SIG_CA_SPINE_HOOK.size()]{};
    if (!logic::write_rel_jmp_padded(spine_patch, spine_site, ca_relay, sizeof(spine_patch))) {
        VirtualFree(ca_relay, 0, MEM_RELEASE);
        return;
    }
    DWORD old_prot = 0;
    if (!VirtualProtect(ca_relay, 0x10000, PAGE_EXECUTE_READ, &old_prot)) {
        VirtualFree(ca_relay, 0, MEM_RELEASE);
        return;
    }
    FlushInstructionCache(GetCurrentProcess(), ca_relay, stub_len);
    if (!patch_site(spine_site, spine_patch, sizeof(spine_patch))) {
        VirtualFree(ca_relay, 0, MEM_RELEASE);
        return;
    }
    g_spine_hook_ok.store(true, std::memory_order_release);
}

inline void install_dark_sheath_cull_hooks() {
    auto* c3d = reinterpret_cast<unsigned char*>(GetModuleHandleA("Cry3DEngine.dll"));
    auto* xr = reinterpret_cast<unsigned char*>(GetModuleHandleA("XRenderD3D9.dll"));
    if (c3d && check_mod_bytes(c3d, logic::C3D_RVA_DARK_FXM_HOOK, logic::SIG_C3D_DARK_FXM.data(), logic::SIG_C3D_DARK_FXM.size())) {
        if (unsigned char* relay = alloc_near_addr(c3d)) {
            const size_t stub_len = logic::emit_cry3d_dark_fxm_stub(
                relay,
                reinterpret_cast<uintptr_t>(&register_dark_fxm_res),
                reinterpret_cast<uintptr_t>(c3d + logic::C3D_RVA_DARK_FXM_RESUME));
            unsigned char* site = c3d + logic::C3D_RVA_DARK_FXM_HOOK;
            unsigned char patch[logic::C3D_DARK_FXM_PATCH_LEN]{};
            DWORD old_prot = 0;
            if (logic::write_rel_jmp_padded(patch, site, relay, sizeof(patch)) &&
                VirtualProtect(relay, 0x10000, PAGE_EXECUTE_READ, &old_prot)) {
                FlushInstructionCache(GetCurrentProcess(), relay, stub_len);
                if (patch_site(site, patch, sizeof(patch))) {
                    g_dark_cry_hook_ok.store(1, std::memory_order_release);
                } else {
                    VirtualFree(relay, 0, MEM_RELEASE);
                }
            } else {
                VirtualFree(relay, 0, MEM_RELEASE);
            }
        }
    }
    if (xr &&
        check_mod_bytes(xr, logic::XR_RVA_CULL_LIGHT, logic::SIG_XR_CULL_LIGHT.data(), logic::SIG_XR_CULL_LIGHT.size()) &&
        check_mod_bytes(xr, logic::XR_RVA_CULL_GEN, logic::SIG_XR_CULL_GEN.data(), logic::SIG_XR_CULL_GEN.size()) &&
        check_mod_bytes(xr, logic::XR_RVA_SETCULL, logic::SIG_XR_SETCULL.data(), logic::SIG_XR_SETCULL.size()) &&
        check_mod_bytes(xr, logic::XR_RVA_RES_CULL, logic::SIG_XR_RES_CULL.data(), logic::SIG_XR_RES_CULL.size()) &&
        check_mod_bytes(xr, logic::XR_RVA_OVP_CULL, logic::SIG_XR_OVP_CULL.data(), logic::SIG_XR_OVP_CULL.size()) &&
        check_mod_bytes(xr, logic::XR_RVA_SHS_CULL, logic::SIG_XR_SHS_CULL.data(), logic::SIG_XR_SHS_CULL.size())) {
        if (unsigned char* relay = alloc_near_addr(xr)) {
            unsigned char* light_stub = relay;
            unsigned char* gen_stub = relay + 0x100;
            unsigned char* set_stub = relay + 0x200;
            unsigned char* res_stub = relay + 0x300;
            unsigned char* ovp_stub = relay + 0x400;
            unsigned char* shs_stub = relay + 0x500;
            const uintptr_t arr_ptr = reinterpret_cast<uintptr_t>(&g_dark_res[0]);
            const size_t light_len = logic::emit_xr_cull_stub(
                light_stub, true, arr_ptr,
                reinterpret_cast<uintptr_t>(&g_dark_cull_hit84),
                reinterpret_cast<uintptr_t>(xr + logic::XR_RVA_CULL_LIGHT_RES));
            const size_t gen_len = logic::emit_xr_cull_stub(
                gen_stub, false, arr_ptr,
                reinterpret_cast<uintptr_t>(&g_dark_cull_hit82),
                reinterpret_cast<uintptr_t>(xr + logic::XR_RVA_CULL_GEN_RES));
            const size_t set_len = logic::emit_xr_setcull_stub(
                set_stub, arr_ptr,
                reinterpret_cast<uintptr_t>(&g_dark_cull_hit68),
                reinterpret_cast<uintptr_t>(xr + logic::XR_RVA_SETCULL_RES));
            const size_t res_len = logic::emit_xr_res_cull_stub(
                res_stub, arr_ptr,
                reinterpret_cast<uintptr_t>(&g_dark_cull_hit689),
                reinterpret_cast<uintptr_t>(xr + logic::XR_RVA_RES_CULL_RES));
            const size_t ovp_len = logic::emit_xr_ovp_cull_stub(
                ovp_stub, arr_ptr,
                reinterpret_cast<uintptr_t>(&g_dark_cull_hit91),
                reinterpret_cast<uintptr_t>(xr + logic::XR_RVA_OVP_CULL_RES));
            const size_t shs_len = logic::emit_xr_shs_cull_stub(
                shs_stub, arr_ptr,
                reinterpret_cast<uintptr_t>(&g_dark_cull_hit6e),
                reinterpret_cast<uintptr_t>(xr + logic::XR_RVA_SETCULL),
                reinterpret_cast<uintptr_t>(xr + logic::XR_RVA_SHS_CULL_RES),
                reinterpret_cast<uintptr_t>(xr + logic::XR_RVA_SHS_CULL_SET));
            unsigned char light_patch[logic::XR_CULL_LIGHT_PATCH_LEN]{};
            unsigned char gen_patch[logic::XR_CULL_GEN_PATCH_LEN]{};
            unsigned char set_patch[logic::XR_SETCULL_PATCH_LEN]{};
            unsigned char res_patch[logic::XR_RES_CULL_PATCH_LEN]{};
            unsigned char ovp_patch[logic::XR_OVP_CULL_PATCH_LEN]{};
            unsigned char shs_patch[logic::XR_SHS_CULL_PATCH_LEN]{};
            DWORD old_prot = 0;
            if (logic::write_rel_jmp_padded(light_patch, xr + logic::XR_RVA_CULL_LIGHT, light_stub, sizeof(light_patch)) &&
                logic::write_rel_jmp_padded(gen_patch, xr + logic::XR_RVA_CULL_GEN, gen_stub, sizeof(gen_patch)) &&
                logic::write_rel_jmp_padded(set_patch, xr + logic::XR_RVA_SETCULL, set_stub, sizeof(set_patch)) &&
                logic::write_rel_jmp_padded(res_patch, xr + logic::XR_RVA_RES_CULL, res_stub, sizeof(res_patch)) &&
                logic::write_rel_jmp_padded(ovp_patch, xr + logic::XR_RVA_OVP_CULL, ovp_stub, sizeof(ovp_patch)) &&
                logic::write_rel_jmp_padded(shs_patch, xr + logic::XR_RVA_SHS_CULL, shs_stub, sizeof(shs_patch)) &&
                VirtualProtect(relay, 0x10000, PAGE_EXECUTE_READ, &old_prot)) {
                FlushInstructionCache(GetCurrentProcess(), relay, shs_stub - relay + shs_len);
                (void)light_len; (void)gen_len; (void)set_len; (void)res_len; (void)ovp_len;
                int mask = 0;
                if (patch_site(xr + logic::XR_RVA_CULL_LIGHT, light_patch, sizeof(light_patch))) mask |= 1;
                if (patch_site(xr + logic::XR_RVA_CULL_GEN, gen_patch, sizeof(gen_patch))) mask |= 2;
                if (patch_site(xr + logic::XR_RVA_SETCULL, set_patch, sizeof(set_patch))) mask |= 4;
                if (patch_site(xr + logic::XR_RVA_RES_CULL, res_patch, sizeof(res_patch))) mask |= 8;
                if (patch_site(xr + logic::XR_RVA_OVP_CULL, ovp_patch, sizeof(ovp_patch))) mask |= 16;
                if (patch_site(xr + logic::XR_RVA_SHS_CULL, shs_patch, sizeof(shs_patch))) mask |= 32;
                g_dark_xr_hook_ok.store(mask, std::memory_order_release);
            } else {
                VirtualFree(relay, 0, MEM_RELEASE);
            }
        }
    }
}

}  // namespace detail

inline bool install() {
    if (detail::g_installed.load(std::memory_order_acquire)) return true;
    unsigned char* g = game();
    if (!g) return false;

    const bool weapon_ok =
        detail::check_bytes(logic::RVA_HOOK_WEAPON_FX, logic::SIG_HOOK_WEAPON_FX.data(), logic::SIG_HOOK_WEAPON_FX.size()) &&
        detail::check_bytes(logic::RVA_LOAD_EFFECT, logic::SIG_LOAD_EFFECT.data(), logic::SIG_LOAD_EFFECT.size()) &&
        detail::check_bytes(logic::RVA_SLOT_FLAG_HELPER, logic::SIG_SLOT_FLAG.data(), logic::SIG_SLOT_FLAG.size()) &&
        detail::check_bytes(0x267555, logic::SIG_ISYSTEM_LOAD.data(), logic::SIG_ISYSTEM_LOAD.size()) &&
        detail::check_bytes(0x2675e3, logic::SIG_STR_CTOR.data(), logic::SIG_STR_CTOR.size()) &&
        detail::check_bytes(0x2675fd, logic::SIG_STR_CLEAR.data(), logic::SIG_STR_CLEAR.size()) &&
        detail::check_bytes(0x26764b, logic::SIG_STR_ASSIGN.data(), logic::SIG_STR_ASSIGN.size()) &&
        detail::check_bytes(0x2676e5, logic::SIG_STR_DTOR.data(), logic::SIG_STR_DTOR.size()) &&
        detail::check_bytes(0x2676c1, logic::SIG_VTBL_160.data(), logic::SIG_VTBL_160.size()) &&
        detail::check_bytes(0x267dc2, logic::SIG_VTBL_168.data(), logic::SIG_VTBL_168.size()) &&
        detail::check_bytes(0x265b63, logic::SIG_VTBL_100.data(), logic::SIG_VTBL_100.size());
    if (!weapon_ok) {
        AetherfallWeaponPlusDiagnostics[0] = 2;
        detail::write_diag_snapshot();
        return false;
    }

    detail::install_cryanim_hooks();
    detail::ensure_c3d_mat_api();
    // v18: dark sheath moved to drawn-only slot 0x45 smooth fade-in/out; global XRenderD3D9/Cry3DEngine cull hooks retired.

    const bool trail_ok =
        detail::check_bytes(logic::RVA_HOOK_TRAIL_WARP, logic::SIG_HOOK_TRAIL_WARP.data(), logic::SIG_HOOK_TRAIL_WARP.size());
    const bool ui3d_ok =
        detail::check_bytes(logic::RVA_HOOK_UI3DVIEW, logic::SIG_HOOK_UI3DVIEW.data(), logic::SIG_HOOK_UI3DVIEW.size());
    const bool cust_ok =
        detail::check_bytes(logic::RVA_HOOK_CUSTOMIZE, logic::SIG_HOOK_CUSTOMIZE.data(), logic::SIG_HOOK_CUSTOMIZE.size());
    const bool sel_ok =
        detail::check_bytes(logic::RVA_HOOK_SELCHAR, logic::SIG_HOOK_SELCHAR.data(), logic::SIG_HOOK_SELCHAR.size());
    const bool aeq_ok =
        detail::check_bytes(logic::RVA_HOOK_APPLYEQUIP, logic::SIG_HOOK_APPLYEQUIP.data(), logic::SIG_HOOK_APPLYEQUIP.size());
    const bool csel_ok =
        detail::check_bytes(logic::RVA_HOOK_CHARSEL_PED, logic::SIG_HOOK_CHARSEL_PED.data(), logic::SIG_HOOK_CHARSEL_PED.size());

    unsigned char* relay = membership_icon::alloc_near();
    if (!relay) {
        AetherfallWeaponPlusDiagnostics[0] = 3;
        detail::write_diag_snapshot();
        return false;
    }
    unsigned char* fx_stub = relay;
    unsigned char* trail_stub = relay + 0x100;
    unsigned char* ui3d_stub = relay + 0x200;
    unsigned char* cust_stub = relay + 0x300;
    unsigned char* sel_stub = relay + 0x400;
    unsigned char* aeq_stub = relay + 0x500;
    unsigned char* csel_stub = relay + 0x600;
    const size_t fx_stub_len = logic::emit_weapon_fx_stub(
        fx_stub,
        reinterpret_cast<uintptr_t>(&detail::on_weapon_fx),
        reinterpret_cast<uintptr_t>(g + logic::RVA_RESUME_WEAPON_FX));
    size_t trail_stub_len = 0;
    if (trail_ok) {
        trail_stub_len = logic::emit_trail_warp_stub(
            trail_stub,
            reinterpret_cast<uintptr_t>(&detail::trail_override),
            reinterpret_cast<uintptr_t>(g + logic::RVA_RESUME_TRAIL));
    }
    size_t ui3d_stub_len = 0;
    if (ui3d_ok) {
        ui3d_stub_len = logic::emit_ui3d_stub(
            ui3d_stub,
            reinterpret_cast<uintptr_t>(&detail::on_ui3dview_gear),
            reinterpret_cast<uintptr_t>(g + logic::RVA_RESUME_UI3DVIEW));
    }
    size_t cust_stub_len = 0;
    if (cust_ok) {
        cust_stub_len = logic::emit_customize_stub(
            cust_stub,
            reinterpret_cast<uintptr_t>(&detail::on_customize_player),
            reinterpret_cast<uintptr_t>(g + logic::RVA_RESUME_CUSTOMIZE));
    }
    size_t sel_stub_len = 0;
    if (sel_ok) {
        sel_stub_len = logic::emit_selchar_stub(
            sel_stub,
            reinterpret_cast<uintptr_t>(&detail::on_selchar_player),
            reinterpret_cast<uintptr_t>(g + logic::RVA_RESUME_SELCHAR));
    }
    size_t aeq_stub_len = 0;
    if (aeq_ok) {
        aeq_stub_len = logic::emit_applyequip_stub(
            aeq_stub,
            reinterpret_cast<uintptr_t>(&detail::on_applyequip_player),
            reinterpret_cast<uintptr_t>(g + logic::RVA_RESUME_APPLYEQUIP));
    }
    size_t csel_stub_len = 0;
    if (csel_ok) {
        csel_stub_len = logic::emit_charsel_ped_stub(
            csel_stub,
            reinterpret_cast<uintptr_t>(&detail::on_charsel_pedestal),
            reinterpret_cast<uintptr_t>(g + logic::RVA_RESUME_CHARSEL_PED));
    }

    unsigned char* fx_site = g + logic::RVA_HOOK_WEAPON_FX;
    unsigned char fx_patch[8]{};
    if (!logic::write_rel_jmp_padded(fx_patch, fx_site, fx_stub, sizeof(fx_patch))) {
        VirtualFree(relay, 0, MEM_RELEASE);
        AetherfallWeaponPlusDiagnostics[0] = 3;
        detail::write_diag_snapshot();
        return false;
    }

    unsigned char* trail_site = g + logic::RVA_HOOK_TRAIL_WARP;
    unsigned char trail_patch[7]{};
    bool trail_ready = trail_ok && logic::write_rel_jmp_padded(trail_patch, trail_site, trail_stub, sizeof(trail_patch));

    unsigned char* ui3d_site = g + logic::RVA_HOOK_UI3DVIEW;
    unsigned char ui3d_patch[7]{};
    bool ui3d_ready = ui3d_ok && logic::write_rel_jmp_padded(ui3d_patch, ui3d_site, ui3d_stub, sizeof(ui3d_patch));

    unsigned char* cust_site = g + logic::RVA_HOOK_CUSTOMIZE;
    unsigned char cust_patch[8]{};
    bool cust_ready = cust_ok && logic::write_rel_jmp_padded(cust_patch, cust_site, cust_stub, sizeof(cust_patch));

    unsigned char* sel_site = g + logic::RVA_HOOK_SELCHAR;
    unsigned char sel_patch[6]{};
    bool sel_ready = sel_ok && logic::write_rel_jmp_padded(sel_patch, sel_site, sel_stub, sizeof(sel_patch));

    unsigned char* aeq_site = g + logic::RVA_HOOK_APPLYEQUIP;
    unsigned char aeq_patch[7]{};
    bool aeq_ready = aeq_ok && logic::write_rel_jmp_padded(aeq_patch, aeq_site, aeq_stub, sizeof(aeq_patch));

    unsigned char* csel_site = g + logic::RVA_HOOK_CHARSEL_PED;
    unsigned char csel_patch[11]{};
    bool csel_ready = csel_ok && logic::write_rel_jmp_padded(csel_patch, csel_site, csel_stub, sizeof(csel_patch));

    DWORD old_prot = 0;
    if (!VirtualProtect(relay, 0x10000, PAGE_EXECUTE_READ, &old_prot)) {
        VirtualFree(relay, 0, MEM_RELEASE);
        AetherfallWeaponPlusDiagnostics[0] = 3;
        detail::write_diag_snapshot();
        return false;
    }
    FlushInstructionCache(GetCurrentProcess(), relay, 0x700);
    (void)fx_stub_len;
    (void)trail_stub_len;
    (void)ui3d_stub_len;
    (void)cust_stub_len;
    (void)sel_stub_len;
    (void)aeq_stub_len;
    (void)csel_stub_len;

    detail::refresh_config(true);

    if (!detail::patch_site(fx_site, fx_patch, sizeof(fx_patch))) {
        VirtualFree(relay, 0, MEM_RELEASE);
        AetherfallWeaponPlusDiagnostics[0] = 3;
        detail::write_diag_snapshot();
        return false;
    }

    if (trail_ready && !detail::patch_site(trail_site, trail_patch, sizeof(trail_patch))) {
        trail_ready = false;
    }

    if (ui3d_ready && detail::patch_site(ui3d_site, ui3d_patch, sizeof(ui3d_patch))) {
        detail::g_ui3d_hook_ok.store(true, std::memory_order_release);
    }

    if (cust_ready && detail::patch_site(cust_site, cust_patch, sizeof(cust_patch))) {
        detail::g_cust_hook_ok.store(true, std::memory_order_release);
    }

    if (sel_ready && detail::patch_site(sel_site, sel_patch, sizeof(sel_patch))) {
        detail::g_sel_hook_ok.store(true, std::memory_order_release);
    }

    if (aeq_ready && detail::patch_site(aeq_site, aeq_patch, sizeof(aeq_patch))) {
        detail::g_aeq_hook_ok.store(true, std::memory_order_release);
    }

    if (csel_ready && detail::patch_site(csel_site, csel_patch, sizeof(csel_patch))) {
        detail::g_csel_hook_ok.store(true, std::memory_order_release);
    }

    AetherfallWeaponPlusDiagnostics[0] = trail_ready ? 1u : 4u;
    detail::g_installed.store(true, std::memory_order_release);
    detail::write_diag_snapshot();
    return true;
}

// Change-driven UI-thread tick: zero work in-world; sweeps CharSelectMgr pedestals once on lobby
// entry, AFW1 v3 sequence change, char list/selection change, or bounded 500 ms retry while streaming.
inline void tick() {
    if (!detail::g_installed.load(std::memory_order_acquire)) return;
    unsigned char* g = game();
    if (!g) return;
    const ULONGLONG dbg_now = GetTickCount64();
    detail::g_dark_tick_count.fetch_add(1, std::memory_order_relaxed);
    auto maybe_flush_dark = [&](int why) {
        detail::g_dark_dbg_why.store(why, std::memory_order_relaxed);
        const uint64_t key =
            (uint64_t(detail::g_dark_dbg_lob.load(std::memory_order_relaxed) & 1) << 0) |
            (uint64_t(detail::g_dark_dbg_self.load(std::memory_order_relaxed) & 1) << 1) |
            (uint64_t(detail::g_dark_last_drawn_flag.load(std::memory_order_relaxed) & 1) << 2) |
            (uint64_t(uint32_t(detail::g_dark_last_posture.load(std::memory_order_relaxed)) & 0x3f) << 3) |
            (uint64_t(why & 0x0f) << 9) |
            (uint64_t(detail::g_dark_dbg_tier.load(std::memory_order_relaxed) & 0x0f) << 13) |
            ((uint64_t(detail::g_dark_in_count.load(std::memory_order_relaxed)) & 0xff) << 17) |
            ((uint64_t(detail::g_dark_out_count.load(std::memory_order_relaxed)) & 0xff) << 25) |
            ((uint64_t(detail::g_dark_clr_count.load(std::memory_order_relaxed)) & 0xff) << 33) |
            ((uint64_t(detail::g_dark_dbg_w.load(std::memory_order_relaxed)) & 0xfffff) << 41);
        const uint64_t prev_key = detail::g_dark_dbg_last_key.load(std::memory_order_relaxed);
        if (prev_key == 0 || (key != prev_key && dbg_now - detail::g_dark_dbg_last_flush_ms >= 500)) {
            detail::g_dark_dbg_last_key.store(key, std::memory_order_relaxed);
            detail::g_dark_dbg_last_flush_ms = dbg_now;
            detail::write_diag_snapshot();
        }
    };
    int lob_mask = 0;
    {
        static constexpr int kOwners[9] = {2, 3, 506, 508, 510, 517, 521, 522, 524};
        for (int i = 0; i < 9; ++i) {
            if (shown(dialog(kOwners[i]))) lob_mask |= (1 << i);
        }
    }
    const bool vis_lobby = (lob_mask != 0);
    detail::g_dark_dbg_lob.store(vis_lobby ? 1 : 0, std::memory_order_relaxed);
    detail::g_dark_dbg_lob_mask.store(lob_mask, std::memory_order_relaxed);
    // Gate in-world dark_fade on live world self PlayerChar* (never visible_lobby(), which stays 1 in Sanctum!).
    Ptr self = detail::resolve_self_char_world(g);
    detail::g_dark_dbg_self.store(self ? 1 : 0, std::memory_order_relaxed);
    if (self) {
        detail::g_was_in_lobby = false;
        detail::g_lobby_sweep_tries = 0;
        // v18/v19: Drive smooth fade-in (draw) and fade-out (sheathe) of full v15 dark sheath (0x45) + void smoke (0x46..0x4a).
        if (!readable(self, logic::OFF_PLAYER_ENCHANT_0 + logic::OFF_PLAYER_HAND_STRIDE + sizeof(uint16_t))) {
            detail::reset_dark_state();
            maybe_flush_dark(2);
            return;
        }
        const auto* sb = static_cast<const unsigned char*>(self);
        int posture = 0;
        std::memcpy(&posture, sb + logic::OFF_PLAYER_POSTURE, sizeof(posture));
        const bool drawn = logic::is_weapon_drawn_posture(posture);
        detail::g_dark_last_posture.store(posture, std::memory_order_relaxed);
        detail::g_dark_last_drawn_flag.store(drawn ? 1 : 0, std::memory_order_relaxed);
        Ptr model = field<Ptr>(self, logic::OFF_PLAYER_MODEL);
        detail::g_dark_dbg_mod.store(model ? 1 : 0, std::memory_order_relaxed);
        if (!model || !readable(model, logic::OFF_MODEL_SLOT_OFF + sizeof(Ptr))) {
            detail::reset_dark_state();
            maybe_flush_dark(3);
            return;
        }
        const logic::RuntimeConfig cfg = detail::refresh_config();
        const ULONGLONG now = dbg_now;
        Ptr engine = nullptr;
        uint32_t entity_tag = 0;
        uint8_t player_flag = 0;
        bool ctx_loaded = false;
        auto load_ctx = [&]() -> bool {
            if (ctx_loaded) return engine != nullptr;
            ctx_loaded = true;
            if (!detail::iat_ready(g)) return false;
            Ptr isystem = global<Ptr>(logic::RVA_ISYSTEM);
            if (!isystem) return false;
            engine = method<Ptr(*)(Ptr)>(isystem, logic::VTBL_ISYSTEM_3DENGINE)(isystem);
            Ptr ent = field<Ptr>(self, logic::OFF_PLAYER_ENTITY);
            entity_tag = ent ? static_cast<uint32_t>(method<uint16_t(*)(Ptr)>(ent, logic::VTBL_ENTITY_TAG)(ent)) : 0u;
            player_flag = method<uint8_t(*)(Ptr)>(self, logic::VTBL_PLAYER_FLAG)(self);
            return engine != nullptr;
        };
        int h0_why = 4;
        for (int hand = 0; hand < 2; ++hand) {
            const size_t slot_off = (hand == 0) ? logic::OFF_MODEL_SLOT_MAIN : logic::OFF_MODEL_SLOT_OFF;
            Ptr er = field<Ptr>(model, slot_off);
            Ptr w = nullptr;
            if (er && readable(er, logic::OFF_EQUIP_INST_FALLBACK + sizeof(Ptr))) {
                w = field<Ptr>(er, logic::OFF_EQUIP_INST_PRIMARY);
                if (!w) w = field<Ptr>(er, logic::OFF_EQUIP_INST_FALLBACK);
            }
            if (hand == 0) {
                detail::g_dark_dbg_er.store(er ? 1 : 0, std::memory_order_relaxed);
                detail::g_dark_dbg_w.store(reinterpret_cast<uintptr_t>(w), std::memory_order_relaxed);
            }
            if (!w || !readable(w, sizeof(Ptr))) {
                detail::g_dark_last_w[hand] = 0;
                detail::g_dark_last_tier[hand] = 0;
                detail::g_dark_last_drawn[hand] = false;
                detail::g_dark_clear_ms[hand] = 0;
                continue;
            }
            const size_t hand_off = static_cast<size_t>(hand) * logic::OFF_PLAYER_HAND_STRIDE;
            uint32_t skin_id = 0;
            uint16_t param = 0;
            std::memcpy(&skin_id, sb + logic::OFF_PLAYER_SKIN_0 + hand_off, sizeof(skin_id));
            std::memcpy(&param, sb + logic::OFF_PLAYER_ENCHANT_0 + hand_off, sizeof(param));
            const unsigned int tier = (cfg.enabled && logic::is_aura_skin_id(skin_id) && !logic::is_shield_skin_id(skin_id))
                ? logic::unpack_tier(param) : 0u;
            if (hand == 0) {
                detail::g_dark_dbg_skin.store(skin_id, std::memory_order_relaxed);
                detail::g_dark_dbg_param.store(param, std::memory_order_relaxed);
                detail::g_dark_dbg_tier.store(tier, std::memory_order_relaxed);
            }
            const uintptr_t wp = reinterpret_cast<uintptr_t>(w);
            const bool prev_drawn = detail::g_dark_last_drawn[hand];
            const bool same_w = (wp == detail::g_dark_last_w[hand] && tier == detail::g_dark_last_tier[hand]);
            if (same_w && drawn == prev_drawn) {
                if (!drawn && detail::g_dark_clear_ms[hand] != 0 && now >= detail::g_dark_clear_ms[hand]) {
                    detail::detach_dark_slot(w);
                    detail::g_dark_clear_ms[hand] = 0;
                    detail::g_dark_clr_count.fetch_add(1, std::memory_order_relaxed);
                }
                if (hand == 0) h0_why = drawn ? 0 : 6;
                continue;
            }
            const char* fx_name = drawn
                ? logic::dark_in_effect_name_for_tier(tier)
                : ((prev_drawn && wp == detail::g_dark_last_w[hand])
                    ? logic::dark_out_effect_name_for_tier(detail::g_dark_last_tier[hand])
                    : nullptr);
            detail::detach_dark_slot(w);
            detail::g_dark_clear_ms[hand] = 0;
            if (!fx_name) {
                if (hand == 0) h0_why = !drawn ? 6 : 5;
            } else {
                const bool ctx_ok = load_ctx();
                if (hand == 0) detail::g_dark_dbg_ctx.store(ctx_ok ? 1 : 0, std::memory_order_relaxed);
                if (!ctx_ok) {
                    if (hand == 0) h0_why = 7;
                } else {
                    float end_pos[3]{}, front_pos[3]{};
                    const bool has_end = detail::query_dummy_pos(w, logic::DUMMY_TRAIL_END, end_pos);
                    const bool has_front = detail::query_dummy_pos(w, logic::DUMMY_TRAIL_FRONT, front_pos);
                    const float span_m = (has_end && has_front) ? logic::compute_span_m(end_pos, front_pos) : 0.0f;
                    float base_scale = 1.0f;
                    if (readable(er, logic::OFF_EQUIP_REC_SCALE + sizeof(float))) {
                        std::memcpy(&base_scale, static_cast<const unsigned char*>(er) + logic::OFF_EQUIP_REC_SCALE, sizeof(float));
                    }
                    const float dark_scale = logic::compute_helix_scale(base_scale, span_m);
                    if (hand == 0) {
                        detail::g_dark_dbg_he.store(has_end ? 1 : 0, std::memory_order_relaxed);
                        detail::g_dark_dbg_hf.store(has_front ? 1 : 0, std::memory_order_relaxed);
                        detail::g_dark_dbg_sp_bits.store(detail::f2u(span_m), std::memory_order_relaxed);
                        detail::g_dark_dbg_ds_bits.store(detail::f2u(dark_scale), std::memory_order_relaxed);
                    }
                    if (!(dark_scale > 0.0f)) {
                        if (hand == 0) h0_why = 8;
                    } else if (detail::attach_one_raw(g, w, engine, logic::WEAPON_SLOT_DARK, fx_name,
                                                      logic::DUMMY_TRAIL_END, dark_scale, entity_tag, player_flag)) {
                        if (drawn) {
                            const float fit_scale = logic::compute_fit_scale(base_scale, has_end, has_front, span_m);
                            const float mid_scale = logic::compute_mid_scale(base_scale, span_m);
                            detail::attach_void_smoke_slots(g, w, engine, tier, has_end, has_front, span_m,
                                                            fit_scale, mid_scale, entity_tag, player_flag, cfg.spine_enabled);
                            detail::g_dark_in_count.fetch_add(1, std::memory_order_relaxed);
                            if (hand == 0) h0_why = 0;
                        } else {
                            detail::g_dark_out_count.fetch_add(1, std::memory_order_relaxed);
                            detail::g_dark_clear_ms[hand] = now + logic::DARK_OUT_CLEAR_DELAY_MS;
                            if (hand == 0) h0_why = 6;
                        }
                    } else if (hand == 0) {
                        h0_why = 9;
                    }
                }
            }
            detail::g_dark_last_w[hand] = wp;
            detail::g_dark_last_tier[hand] = tier;
            detail::g_dark_last_drawn[hand] = drawn;
        }
        maybe_flush_dark(h0_why);
        return;
    }
    detail::reset_dark_state();
    maybe_flush_dark(1);
    unsigned char* mgr = g + logic::RVA_CHAR_SELECT_MGR;
    int cnt = 0;
    int sel = -1;
    if (readable(mgr, logic::OFF_CSEL_VEC_END + sizeof(Ptr))) {
        Ptr* begin = field<Ptr*>(mgr, logic::OFF_CSEL_VEC_BEGIN);
        Ptr* end = field<Ptr*>(mgr, logic::OFF_CSEL_VEC_END);
        if (begin && end && end > begin) {
            const size_t raw = static_cast<size_t>(end - begin);
            cnt = static_cast<int>(raw > logic::MAX_CSEL_SLOTS ? logic::MAX_CSEL_SLOTS : raw);
        }
    }
    if (readable(mgr + logic::OFF_CSEL_SELECTED, sizeof(int))) {
        sel = field<int>(mgr, logic::OFF_CSEL_SELECTED);
    }
    const uint32_t seq = detail::query_bridge_char_fx_seq();
    uintptr_t cur_slot0_w = 0;
    if (cnt > 0) {
        if (Ptr p0 = detail::resolve_pedestal_player_char(mgr, 0)) {
            if (Ptr m0 = field<Ptr>(p0, logic::OFF_PLAYER_MODEL); m0 && readable(m0, logic::OFF_MODEL_SLOT_MAIN + sizeof(Ptr))) {
                if (Ptr er0 = field<Ptr>(m0, logic::OFF_MODEL_SLOT_MAIN); er0 && readable(er0, logic::OFF_EQUIP_INST_FALLBACK + sizeof(Ptr))) {
                    Ptr w0 = field<Ptr>(er0, logic::OFF_EQUIP_INST_PRIMARY);
                    if (!w0) w0 = field<Ptr>(er0, logic::OFF_EQUIP_INST_FALLBACK);
                    cur_slot0_w = reinterpret_cast<uintptr_t>(w0);
                }
            }
        }
    }
    const ULONGLONG now = GetTickCount64();
    const uint32_t det = detail::g_sel_dbg_det_after.load(std::memory_order_relaxed);
    const bool det_changed = det != detail::g_lobby_last_det;
    const bool changed = !detail::g_was_in_lobby || seq != detail::g_lobby_last_seq ||
        cnt != detail::g_lobby_last_cnt || sel != detail::g_lobby_last_sel ||
        (cur_slot0_w != 0 && cur_slot0_w != detail::g_lobby_last_w) ||
        (det_changed && (now - detail::g_lobby_last_sweep_ms) >= 200);
    const bool retry = detail::g_sel_fx_attaches.load(std::memory_order_relaxed) == 0 &&
        cnt > 0 && detail::g_lobby_sweep_tries < 30 &&
        (now - detail::g_lobby_last_sweep_ms) >= 500;
    if (!changed && !retry) return;
    detail::g_was_in_lobby = true;
    detail::g_lobby_last_seq = seq;
    detail::g_lobby_last_cnt = cnt;
    detail::g_lobby_last_sel = sel;
    detail::g_lobby_last_w = cur_slot0_w;
    detail::g_lobby_last_det = det;
    detail::g_lobby_last_sweep_ms = now;
    if (changed) detail::g_lobby_sweep_tries = 0;
    else ++detail::g_lobby_sweep_tries;
    detail::sweep_char_select_pedestals(g, -1, nullptr);
}

#endif  // WEAPON_PLUS_FX_LOGIC_ONLY

}  // namespace weapon_plus_fx
