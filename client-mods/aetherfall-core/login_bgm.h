// Unified live Login Theme switcher for Aion 4.8 NA x64 (included by aetherfall_core.cpp):
// Switches BOTH the 3D login background scene (Levels/login_classic <-> Levels/login) AND all
// 26 non-death login / character-creation music pointers (aetherfall_login_bgm{,_light,_dark}.ogg
// <-> stock Login_BGM-{main,light,dark}.ogg) together, persisted in Mods/AetherfallUI/login-theme.cfg,
// with a native `Login Theme` ComboBox inside Options -> Sound Options -> Sound Function
// (`page_option_2/sheet_option_2/page_function`, anchored to `cb_background_sound` below in-game
// `cb_pet_sound`), mounted across all 4 DlgGlobalOption slots (0xF8, 0x1F0, 0x1F1, 0x1F2).
// Zero Game.dll disk edits per ADR-0001 and zero stock PAK edits.
//
// Verified Game.dll (ImageBase 0x10000000) anchors:
//   - BGM table (0xea94b0, 28x2 const char*):
//       * Main (22 ptrs -> 0xc10428 "Login_BGM-main.ogg"): 0xea94e0..0xea9568 [18] + 0xea9640..0xea9658 [4]
//       * Elyos creation (2 ptrs -> 0xc10410 "Login_BGM-light.ogg"): 0xea9580 (0x0d[0]), 0xea95a0 (0x0f[0])
//       * Asmodian creation (2 ptrs -> 0xc103f8 "Login_BGM-dark.ogg"): 0xea9588 (0x0d[1]), 0xea95a8 (0x0f[1])
//       * Death BGM (0x17 = 0xea9620, 0x18 = 0xea9630): UNTOUCHED.
//     Loader 0x6ceb0 -> 0x6d554 -> 0x25310(CXGame* = game()+0x130c5d0):
//       * ISound* cache at CXGame+0x1058 (28x2 ptrs), failed-load flags at CXGame+0x1218 (28x2 ints).
//       * On live switch (UI thread), Stop (vtbl+0x48), Release (vtbl+0x130), null non-death cached
//         ISound* slots, and zero their failed flags so 0x25310 starts the new track next frame.
//   - 3D Login Level:
//       * LoadLevel 0x1c9170(0xeccdb0, baseDir, levelName, missionName, bUnk, bUnk2)
//         - Callers: 0xc000 (e8 6b d1 1b 00), 0x33838 (e8 33 59 19 00) -> 5-byte rel32 call hooks.
//       * BeginLoadScreen 0x1c9840 (caller 0x1c9581: e8 ba 02 00 00) checks strcmp(levelName, "login")
//         at 0x1c9a2b; call hook rewrites "login_classic" -> "login" so no zone loading screen appears.
//         On success (0x1c9707 -> 0x1c9750), LoadLevel leaves BeginLoadScreen active (CXConsole+0x1c5=1
//         via IConsole->vtbl+0x40(1) at 0x1c997a, swallowing all input in CrySystem 0x6d5f4 via
//         CInput+0x38); live reload calls EndLoadScreen 0x1ca4e0(loader, 0) matching OnLevelLoaded 0x144d4d.
//       * Neither Cry3DEngine::UnloadLevel (0x179f90) nor LoadLevel calls ICryPak::ClosePacks
//         (ISystem->vtbl+0x190 -> vtbl+0x40, flags 0x10000); we close previous login packs explicitly.
//       * Camera/pedestal mission parsers (0x1cff54, 0x1d037d) run only when
//         (0x10 <= GameState <= 0x12 || GameState == 0x14). Live reload temporarily sets GameState=0x10
//         (avoids 0x1c9a1c's gstate==0x11 side effect) and restores prev GameState + DAT_10ed2941.
//       * CharSelectMgr (0x1327ac0): detaches 0x1329310[0..0x44] via 0x3007e0 before LoadLevel,
//         then rebuilds stage 0 (0x2fd7d0 + 0x2fc0e0), stage 2 (0x2fe5c0), stage 3/4 (0x2ff680),
//         and reapplies camera via 0x304fe0(mgr, prev_cam, 1).
//   - Native UIComboBox (0x2006, vtbl 0xc419c8) non-virtual helpers:
//       * GetCount 0x4ab9d0, Clear 0x4aba20, AddItem 0x4abae0, SetCurSel 0x4abb30, CreateList 0x4ac3e0
//         (preset UTF-16 "v5_combobox_list" at 0xc488d0); GetCurSel reads *(*(Ptr*)(cb+0x358)+0x368).
#pragma once

#include <algorithm>
#include <array>
#include <cctype>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <string>
#include <string_view>

#ifndef LOGIN_BGM_LOGIC_ONLY
// Read-only telemetry (existing export preserved):
//   [0] state (0=idle, 1=classic_active, 2=modern_or_missing_fallback, 3=guard_mismatch)
//   [1] currently redirected BGM pointer slots (0..26)
//   [2] verified table RVA (0xea94b0)
//   [3] on-disk aetherfall_login_bgm.ogg byte size
extern "C" __declspec(dllexport) volatile uintptr_t AetherfallLoginBgmDiagnostics[4] = {0, 0, 0, 0};

// Extended Login Theme telemetry:
//   [0] hook mask (0x01=BGM table, 0x02=call1 0xc000, 0x04=call2 0x33838, 0x08=loadscr 0x1c9581, 0x10=entry guards, 0x20=update_login_cam 0x4cddc, 0x40=class cutscene 0x2fa854)
//   [1] effective theme (0=classic, 1=modern)
//   [2] asset presence mask (0x01=level_classic, 0x02=bgm_main, 0x04=bgm_light, 0x08=bgm_dark)
//   [3] option UI ready bitmask across {0xf8, 0x1f0, 0x1f1, 0x1f2}
//   [4] theme switches applied
//   [5] live 3D reloads executed
//   [6] BGM cache slots stopped/released
//   [7] last live-reload GameState
extern "C" __declspec(dllexport) volatile uintptr_t AetherfallLoginThemeDiagnostics[8] = {0, 0, 0, 0, 0, 0, 0, 0};

// Read-only Login camera / flock telemetry (updated change-driven in tick()):
//   [0] GameState (0x1312fd0), [1] cam_id (0x132834c), [2] stage (0x13295a8),
//   [3] CFlockManager tree count (*(*0x12ed7a0 + 0x10)),
//   [4..6] active cam pos x,y,z (float bits at 0x1328350),
//   [7..9] active cam look/dir x,y,z (float bits at 0x132835c)
extern "C" __declspec(dllexport) volatile uintptr_t AetherfallLoginCameraDiagnostics[10] = {0};
#endif

namespace login_bgm {

namespace logic {

enum class Theme : int {
    Classic = 0,
    Modern  = 1,
};

struct AssetPresence {
    bool level_classic = false;
    bool bgm_main      = false;
    bool bgm_light     = false;
    bool bgm_dark      = false;

    constexpr bool any_classic() const {
        return level_classic || bgm_main || bgm_light || bgm_dark;
    }

    constexpr uintptr_t mask() const {
        return (level_classic ? 1u : 0u)
             | (bgm_main      ? 2u : 0u)
             | (bgm_light     ? 4u : 0u)
             | (bgm_dark      ? 8u : 0u);
    }
};

constexpr size_t RVA_BGM_LOAD_LEA_TABLE  = 0x25512;
constexpr size_t RVA_BGM_LOAD_LEA_PREFIX = 0x25529;
constexpr size_t RVA_LOGIN_BGM_MAIN_STR  = 0xc10428;
constexpr size_t RVA_LOGIN_BGM_LIGHT_STR = 0xc10410;
constexpr size_t RVA_LOGIN_BGM_DARK_STR  = 0xc103f8;
constexpr size_t RVA_SOUNDS_MUSIC_PREFIX = 0xc14a40;
constexpr size_t RVA_LOGIN_BGM_TABLE     = 0xea94b0;

constexpr size_t RVA_SPAN_A_START = 0xea94e0;
constexpr size_t SPAN_A_COUNT     = 18;  // rows 0x03..0x0b [0..1]
constexpr size_t RVA_SPAN_B_START = 0xea9640;
constexpr size_t SPAN_B_COUNT     = 4;   // rows 0x19..0x1a [0..1]
constexpr size_t RVA_LIGHT_SLOT_0 = 0xea9580;  // row 0x0d [0]
constexpr size_t RVA_LIGHT_SLOT_1 = 0xea95a0;  // row 0x0f [0]
constexpr size_t RVA_DARK_SLOT_0  = 0xea9588;  // row 0x0d [1]
constexpr size_t RVA_DARK_SLOT_1  = 0xea95a8;  // row 0x0f [1]
constexpr size_t TOTAL_MAIN_SLOTS = SPAN_A_COUNT + SPAN_B_COUNT;
constexpr size_t TOTAL_SLOTS      = TOTAL_MAIN_SLOTS + 4;  // 26

constexpr size_t BGM_ROW_COUNT = 28;
constexpr size_t BGM_COL_COUNT = 2;
constexpr size_t DEATH_ROW_0   = 0x17;
constexpr size_t DEATH_ROW_1   = 0x18;

constexpr size_t RVA_CXGAME             = 0x130c5d0;
constexpr size_t CXGAME_SOUND_CACHE_OFF = 0x1058;
constexpr size_t CXGAME_SOUND_FAIL_OFF  = 0x1218;
constexpr size_t VTBL_ISOUND_STOP       = 0x48;
constexpr size_t VTBL_ISOUND_RELEASE    = 0x130;

constexpr size_t RVA_LOAD_LEVEL        = 0x1c9170;
constexpr size_t RVA_LOAD_LEVEL_CALL_1 = 0xc000;
constexpr size_t RVA_LOAD_LEVEL_CALL_2 = 0x33838;
constexpr size_t RVA_BEGIN_LOAD_SCREEN = 0x1c9840;
constexpr size_t RVA_BEGIN_LOAD_CALL   = 0x1c9581;
constexpr size_t RVA_END_LOAD_SCREEN   = 0x1ca4e0;
constexpr size_t RVA_LEVEL_LOADER_OBJ  = 0xeccdb0;
constexpr size_t RVA_LOGIN_RELOAD_FLAG = 0xed2941;  // DAT_10ed2941 set when gstate==0x11

constexpr size_t RVA_GAME_STATE        = 0x1312fd0;
constexpr size_t RVA_CHAR_SELECT_MGR   = 0x1327ac0;
constexpr size_t RVA_CHAR_SELECT_SEL   = 0x1327fd0;
constexpr size_t RVA_CHAR_SELECT_CAM   = 0x132834c;
constexpr size_t RVA_CHAR_SELECT_CPOS  = 0x1328350;
constexpr size_t RVA_CHAR_SELECT_CLOOK = 0x132835c;
constexpr size_t RVA_CAM_TABLE         = 0x13287c4;
constexpr size_t RVA_CHAR_SELECT_ENTS  = 0x1329310;
constexpr size_t CHAR_SELECT_SLOT_CNT  = 0x45;
constexpr size_t RVA_CHAR_SELECT_STAGE = 0x13295a8;
constexpr uint32_t MAX_CAMERA_ID       = 0x2b;

constexpr size_t RVA_UPDATE_LOGIN_CAM      = 0x2faa70;
constexpr size_t RVA_UPDATE_LOGIN_CAM_CALL = 0x4cddc;

constexpr size_t   RVA_CUTSCENE_MGR_PTR  = 0x1311070;
constexpr size_t   RVA_LOGIN_CUTSCENE_ID = 0x2711;     // 10001 (Game.dll 0x144dc1)
constexpr size_t   RVA_CUTSCENE_TABLE    = 0xed1590;   // Game.dll 0x144dba
constexpr size_t   RVA_LOGIN_CAM_MODE    = 0x13131d0;  // uint16_t: 0xffff in Modern cutscene, 0 in Classic
constexpr size_t   RVA_FIND_CUTSCENE_FN  = 0xa77870;   // const wchar_t*(Ptr table, int id)
constexpr size_t   RVA_PLAY_CUTSCENE_FN  = 0x404b60;   // bool(Ptr cutscene_mgr, const char* path)
constexpr size_t   RVA_CLASS_CS_FIND_CALL = 0x2fa854;  // call 0xa77870 inside 0x2fa7a0 (plays 11001..12012)
constexpr size_t   RVA_QUEUED_CLASS_CS    = 0x132959c; // int32_t queued by 0x2fb198 / 0x309e2c on stage==2
constexpr int      CLASS_CS_LIGHT_FIRST   = 11001;     // cam[13..24] + 0x2aec -> login_lightclass_*.seq
constexpr int      CLASS_CS_LIGHT_LAST    = 11012;
constexpr int      CLASS_CS_DARK_FIRST    = 12001;     // cam[25..36] + 0x2ec8 -> login_darkclass_*.seq
constexpr int      CLASS_CS_DARK_LAST     = 12012;
constexpr size_t   CUTSCENE_SEQ_ID_OFF   = 0x30;
constexpr size_t   CAM_ENTRY_BYTES       = 0x1c;
constexpr size_t   LOGIN_CAM_CLEAR_COUNT = 3;          // cam[0..2] populated only by Classic

constexpr size_t RVA_CLEAR_LEVEL_ENTITIES = 0x1c4d40;
constexpr size_t RVA_FLOCK_MGR            = 0x12ed7a0;
constexpr size_t RVA_CLEAR_FLOCK_MGR      = 0x2b5da0;

constexpr size_t RVA_CLEAR_CHAR_SLOT   = 0x3007e0;
constexpr size_t RVA_REBUILD_CHAR_SEL  = 0x2fd7d0;
constexpr size_t RVA_SELECT_CHAR_SLOT  = 0x2fc0e0;
constexpr size_t RVA_REBUILD_CLASS_SEL = 0x2fe5c0;
constexpr size_t RVA_REBUILD_CUSTOMIZE = 0x2ff680;
constexpr size_t RVA_APPLY_CAMERA      = 0x304fe0;

constexpr size_t RVA_ISYSTEM           = 0x1311088;
constexpr size_t VTBL_ISYSTEM_CONSOLE  = 0x138;
constexpr size_t VTBL_ISYSTEM_SOUND    = 0x150;
constexpr size_t VTBL_ISYSTEM_CRYPAK   = 0x190;
constexpr size_t VTBL_ICONSOLE_GETCVAR = 0xc0;
constexpr size_t VTBL_ICVAR_GETI       = 0x08;
constexpr size_t VTBL_ICVAR_SETI       = 0x20;
constexpr size_t VTBL_ISOUNDSYS_UPDATE = 0x78;
constexpr size_t VTBL_CRYPAK_CLOSEPACKS = 0x40;
constexpr uint32_t CRYPAK_LEVEL_FLAGS  = 0x10000u;

constexpr size_t RVA_GLOBAL_OPT_VTABLE = 0xca4c48;
constexpr size_t RVA_GLOBAL_OPT_CMD    = 0x6f8650;
constexpr size_t RVA_GLOBAL_OPT_LOAD   = 0x6fca60;
constexpr int    DIALOG_GLOBAL_OPT     = 0xf8;
// All 4 option dialogs share ctor 0x6f31d0, vtbl 0xca4c48, OnShow 0x6fca60, OnCmd 0x6f8650.
constexpr std::array<int, 4> OPTION_DIALOG_IDS = {0xf8, 0x1f0, 0x1f1, 0x1f2};

constexpr int    STATIC_TYPE           = 0x2022;
constexpr int    COMBOBOX_TYPE         = 0x2006;
constexpr size_t CB_LIST_OFF           = 0x358;
constexpr size_t CB_LIST_CURSEL_OFF    = 0x368;
constexpr size_t RVA_CB_GET_COUNT      = 0x4ab9d0;
constexpr size_t RVA_CB_CLEAR          = 0x4aba20;
constexpr size_t RVA_CB_ADD_ITEM       = 0x4abae0;
constexpr size_t RVA_CB_SET_CUR_SEL    = 0x4abb30;
constexpr size_t RVA_CB_CREATE_LIST    = 0x4ac3e0;
constexpr size_t RVA_CB_LIST_PRESET    = 0xc488d0;
constexpr size_t SCREEN_MAP_HEAD_OFF   = 0x70;

constexpr char STOCK_LOGIN_BGM[]       = "Login_BGM-main.ogg";
constexpr char STOCK_LOGIN_BGM_LIGHT[] = "Login_BGM-light.ogg";
constexpr char STOCK_LOGIN_BGM_DARK[]  = "Login_BGM-dark.ogg";
constexpr char SOUNDS_MUSIC_PREFIX[]   = "Sounds/Music/";
constexpr char CUSTOM_LOGIN_BGM[]      = "aetherfall_login_bgm.ogg";
constexpr char CUSTOM_LOGIN_BGM_LIGHT[] = "aetherfall_login_bgm_light.ogg";
constexpr char CUSTOM_LOGIN_BGM_DARK[] = "aetherfall_login_bgm_dark.ogg";
constexpr char LEVEL_MODERN[]          = "login";
constexpr char LEVEL_CLASSIC[]         = "login_classic";
constexpr char PACK_WILDCARD_MODERN[]  = "Levels/login/*.pak";
constexpr char PACK_WILDCARD_CLASSIC[] = "Levels/login_classic/*.pak";

constexpr std::array<unsigned char, 7> SIG_LEA_TABLE = {
    0x4c, 0x8d, 0x0d, 0x97, 0x3f, 0xe8, 0x00,  // lea r9, [rip + 0xe83f97] -> 0xea94b0
};
constexpr std::array<unsigned char, 7> SIG_LEA_PREFIX = {
    0x4c, 0x8d, 0x0d, 0x10, 0xf5, 0xbe, 0x00,  // lea r9, [rip + 0xbef510] -> 0xc14a40
};
constexpr std::array<unsigned char, 5> SIG_LOAD_LEVEL_CALL_1 = {0xe8, 0x6b, 0xd1, 0x1b, 0x00};
constexpr std::array<unsigned char, 5> SIG_LOAD_LEVEL_CALL_2 = {0xe8, 0x33, 0x59, 0x19, 0x00};
constexpr std::array<unsigned char, 5> SIG_BEGIN_LOAD_CALL   = {0xe8, 0xba, 0x02, 0x00, 0x00};
constexpr std::array<unsigned char, 16> SIG_END_LOAD_SCREEN = {
    0x48, 0x83, 0xec, 0x38, 0x4c, 0x89, 0x64, 0x24, 0x30, 0x4c, 0x89, 0x6c, 0x24, 0x28, 0x4c, 0x8b,
};
constexpr std::array<unsigned char, 17> SIG_LOAD_LEVEL_ENTRY = {
    0x4c, 0x89, 0x44, 0x24, 0x18,
    0x48, 0x89, 0x54, 0x24, 0x10,
    0x48, 0x8b, 0xc4,
    0x48, 0x81, 0xec, 0x78,
};
constexpr std::array<unsigned char, 16> SIG_CLEAR_LEVEL_ENTITIES = {
    0x48, 0x89, 0x4c, 0x24, 0x08, 0x48, 0x83, 0xec, 0x28, 0x48, 0x8b, 0x0d, 0x38, 0xc3, 0x14, 0x01,
};
constexpr std::array<unsigned char, 16> SIG_CLEAR_FLOCK_MGR = {
    0x48, 0x83, 0xec, 0x28, 0x48, 0x8b, 0x41, 0x08, 0x48, 0x89, 0x5c, 0x24, 0x38, 0x48, 0x89, 0x74,
};
constexpr std::array<unsigned char, 5> SIG_UPDATE_LOGIN_CAM_CALL = {0xe8, 0x8f, 0xdc, 0x2a, 0x00};
constexpr std::array<unsigned char, 17> SIG_UPDATE_LOGIN_CAM_ENTRY = {
    0x48, 0x8b, 0xc4, 0x48, 0x81, 0xec, 0x38, 0x01, 0x00, 0x00, 0x48, 0x89, 0x58, 0x18, 0x0f, 0xb6, 0xda,
};
constexpr std::array<unsigned char, 5> SIG_CLASS_CS_FIND_CALL = {0xe8, 0x17, 0xd0, 0x77, 0x00};
constexpr std::array<unsigned char, 16> SIG_FIND_CUTSCENE_FN = {
    0x48, 0x83, 0xec, 0x58, 0x85, 0xd2, 0x44, 0x8b, 0xc2, 0x4c, 0x8b, 0xd1, 0x75, 0x0c, 0x48, 0x8d,
};
constexpr std::array<unsigned char, 16> SIG_PLAY_CUTSCENE_FN = {
    0x48, 0x83, 0xec, 0x28, 0x80, 0x3a, 0x00, 0x48, 0x89, 0x5c, 0x24, 0x40, 0x48, 0x89, 0x7c, 0x24,
};
constexpr std::array<unsigned char, 14> SIG_CB_LIST_PRESET = {
    'v', 0, '5', 0, '_', 0, 'c', 0, 'o', 0, 'm', 0, 'b', 0,
};

constexpr wchar_t LABEL_XML[] =
    L"<Widget font=\"v3_option\" frame=\"45,171,118,19\" name=\"af_login_theme_label\" "
    L"scroll_type=\"invisible\" type=\"static\" valign=\"middle\"/>";

constexpr wchar_t COMBO_XML[] =
    L"<Widget font=\"v3_option\" frame=\"169,168,160,24\" name=\"af_login_theme_cb\" "
    L"preset=\"v5_staticbox3\" type=\"combobox\"/>";

constexpr wchar_t NOTE_XML[] =
    L"<Widget flag=\"multiline;wordwrap;transparent\" font=\"v3_option\" frame=\"45,200,390,44\" "
    L"name=\"af_login_theme_note\" scroll_type=\"invisible\" type=\"static\"/>";

inline bool ascii_ieq(std::string_view a, std::string_view b) {
    if (a.size() != b.size()) return false;
    for (size_t i = 0; i < a.size(); ++i) {
        const unsigned char ca = static_cast<unsigned char>(a[i]);
        const unsigned char cb = static_cast<unsigned char>(b[i]);
        if (std::tolower(ca) != std::tolower(cb)) return false;
    }
    return true;
}

inline int parse_theme_cfg(std::string_view raw) {
    while (!raw.empty() && std::isspace(static_cast<unsigned char>(raw.front()))) raw.remove_prefix(1);
    while (!raw.empty() && std::isspace(static_cast<unsigned char>(raw.back()))) raw.remove_suffix(1);
    if (ascii_ieq(raw, "classic")) return static_cast<int>(Theme::Classic);
    if (ascii_ieq(raw, "modern"))  return static_cast<int>(Theme::Modern);
    return -1;
}

inline const char* format_theme_cfg(Theme theme) {
    return theme == Theme::Classic ? "classic\n" : "modern\n";
}

inline Theme resolve_default_theme(const AssetPresence& assets) {
    return (assets.level_classic || assets.bgm_main) ? Theme::Classic : Theme::Modern;
}

inline Theme resolve_effective_theme(Theme desired, const AssetPresence& assets) {
    if (desired == Theme::Classic && !assets.any_classic()) return Theme::Modern;
    return desired;
}

inline bool is_classic_login_level_name(const char* name) {
    return name && ascii_ieq(name, LEVEL_CLASSIC);
}

inline bool is_login_level_name(const char* name) {
    return name && (ascii_ieq(name, LEVEL_MODERN) || ascii_ieq(name, LEVEL_CLASSIC));
}

inline const char* target_level_name(Theme effective, const AssetPresence& assets) {
    return (effective == Theme::Classic && assets.level_classic) ? LEVEL_CLASSIC : LEVEL_MODERN;
}

inline bool is_death_bgm_row(size_t row) {
    return row == DEATH_ROW_0 || row == DEATH_ROW_1;
}

inline bool is_in_world_state(int gstate) {
    return gstate == 0x0e || gstate == 0x13;
}

inline bool is_class_select_cutscene_id(int id) {
    return (id >= CLASS_CS_LIGHT_FIRST && id <= CLASS_CS_LIGHT_LAST)
        || (id >= CLASS_CS_DARK_FIRST  && id <= CLASS_CS_DARK_LAST);
}

// Live Game.dll verification: Login screen is gstate 0x03 (Server Select 0x04..0x09).
inline bool is_login_static_cam_state(int gstate) {
    return gstate >= 0x03 && gstate <= 0x09;
}

inline bool is_live_reload_state(int gstate) {
    return is_login_static_cam_state(gstate) || gstate == 0x0b || gstate == 0x0d || gstate == 0x0f;
}

inline bool is_main_bgm_row(size_t row) {
    return (row >= 0x03 && row <= 0x0b) || row == 0x19 || row == 0x1a;
}

inline bool is_creation_bgm_row(size_t row) {
    return row == 0x0d || row == 0x0f;
}

inline const char* bgm_slot_target(size_t row, size_t col, Theme effective, const AssetPresence& assets,
                                   const char* stock_main, const char* stock_light, const char* stock_dark) {
    if (is_main_bgm_row(row)) {
        return (effective == Theme::Classic && assets.bgm_main) ? CUSTOM_LOGIN_BGM : stock_main;
    }
    if (is_creation_bgm_row(row)) {
        if (col == 0) {
            return (effective == Theme::Classic && assets.bgm_light) ? CUSTOM_LOGIN_BGM_LIGHT : stock_light;
        }
        return (effective == Theme::Classic && assets.bgm_dark) ? CUSTOM_LOGIN_BGM_DARK : stock_dark;
    }
    return nullptr;
}

inline bool should_close_classic_packs(const char* target_level, const char* mounted_login_dir) {
    if (!is_classic_login_level_name(mounted_login_dir)) return false;
    return !is_classic_login_level_name(target_level);
}

inline bool should_close_modern_packs(const char* target_level, const char* mounted_login_dir) {
    if (!mounted_login_dir || !ascii_ieq(mounted_login_dir, LEVEL_MODERN)) return false;
    return is_classic_login_level_name(target_level);
}

inline const wchar_t* build_note_text(Theme desired, Theme effective, const AssetPresence& assets, int gstate) {
    if (!assets.any_classic()) {
        return L"Classic 1.x files are not installed; using Modern (4.8).";
    }
    if (desired == Theme::Classic && effective == Theme::Classic && !assets.level_classic) {
        return L"Classic music active (classic scene pack not installed).";
    }
    if (is_live_reload_state(gstate)) {
        return L"Applies live without restarting (Apply keeps open; OK closes).";
    }
    return L"Applies immediately on next return to Character Select or Login.";
}

struct OptionLayout {
    double label_x, label_y, label_w, label_h;
    double cb_x, cb_y, cb_w, cb_h;
    double note_x, note_y, note_w, note_h;
};

// Anchored beneath `cb_background_sound` (45, 105, 260, 19) inside `page_option_2/sheet_option_2/page_function` (479x460),
// which exists identically across UI_Login.xml, ui_loginstage.xml, and global_option_dialog.xml.
// Offset +44*s clears in-game `cb_pet_sound` (45, 135, 260, 19 -> bottom 154) with 14 units margin.
inline OptionLayout compute_option_layout(double ax, double ay, double aw, double ah) {
    const double s = aw / 260.0;
    const double cb_y = ay + ah + 44.0 * s;
    return OptionLayout{
        ax,              cb_y + 3.0 * s,  118.0 * s, 19.0 * s,
        ax + 124.0 * s,  cb_y,            160.0 * s, 24.0 * s,
        ax,              cb_y + 32.0 * s, 390.0 * s, 44.0 * s,
    };
}

inline bool should_flush_system_config(bool was_dirty, bool asmo_changed, bool theme_changed) {
    return was_dirty || asmo_changed || theme_changed;
}

inline constexpr bool should_call_end_load_screen(uint8_t load_ok) {
    return load_ok != 0;
}

inline bool format_cutscene_path(const wchar_t* wide_name, char* out, size_t out_cap) {
    if (!wide_name || !*wide_name || !out || out_cap < 32) return false;
    static constexpr char PREFIX[] = "data/CutScene/";
    constexpr size_t prefix_len = sizeof(PREFIX) - 1;
    std::memcpy(out, PREFIX, prefix_len);
    size_t pos = prefix_len;
    for (const wchar_t* p = wide_name; *p; ++p) {
        if (*p > 0x7f || pos + 1 >= out_cap) return false;
        out[pos++] = static_cast<char>(*p);
    }
    out[pos] = '\0';
    return pos > prefix_len;
}

inline bool write_call_rel32(unsigned char* dst, const unsigned char* site_addr, const unsigned char* target) {
    const intptr_t delta = reinterpret_cast<intptr_t>(target) - (reinterpret_cast<intptr_t>(site_addr) + 5);
    if (delta < INT32_MIN || delta > INT32_MAX) return false;
    dst[0] = 0xe8;
    const int32_t rel = static_cast<int32_t>(delta);
    std::memcpy(dst + 1, &rel, sizeof(rel));
    return true;
}

inline void emit_abs_jmp_stub(unsigned char* dst, const void* target) {
    dst[0] = 0xff;
    dst[1] = 0x25;
    dst[2] = 0x00;
    dst[3] = 0x00;
    dst[4] = 0x00;
    dst[5] = 0x00;
    const uintptr_t addr = reinterpret_cast<uintptr_t>(target);
    std::memcpy(dst + 6, &addr, sizeof(addr));
}

}  // namespace logic

#ifndef LOGIN_BGM_LOGIC_ONLY

namespace detail {

using LoadLevelFn       = uint8_t(*)(Ptr, const char*, const char*, const char*, uint8_t, uint8_t);
using BeginLoadScreenFn = void(*)(Ptr, uint8_t, uint8_t, const char*, uint32_t);
using CbGetCountFn      = int(*)(Ptr);
using CbClearFn         = void(*)(Ptr);
using CbAddItemFn       = int(*)(Ptr, const wchar_t*, int64_t, int, uint8_t, Ptr);
using CbSetCurSelFn     = void(*)(Ptr, int);
using CbCreateListFn    = void(*)(Ptr, Ptr, const wchar_t*);

bool bgm_table_ok        = false;
bool level_hooks_ok      = false;
bool reloading           = false;
bool syncing_ui          = false;
bool pending_reload      = false;
int  pending_reload_wait = 0;
uintptr_t hook_mask      = 0;
unsigned char* stub_page = nullptr;

const char* stock_main_str  = nullptr;
const char* stock_light_str = nullptr;
const char* stock_dark_str  = nullptr;

logic::AssetPresence assets{};
logic::Theme desired_theme   = logic::Theme::Modern;
logic::Theme effective_theme = logic::Theme::Modern;
std::string mounted_login_dir;

struct OptionUiState {
    Ptr owner      = nullptr;
    Ptr anchor     = nullptr;
    Ptr container  = nullptr;
    Ptr label      = nullptr;
    Ptr combo      = nullptr;
    Ptr note       = nullptr;
    Rect anchorRect{};
    int attempts     = 0;
    int hookAttempts = 0;
    bool hooked      = false;
    bool laidOut     = false;
};

std::array<OptionUiState, logic::OPTION_DIALOG_IDS.size()> opts{};

inline OptionUiState* find_opt(Ptr self) {
    if (!self) return nullptr;
    for (auto& st : opts) {
        if (st.owner == self) return &st;
    }
    return nullptr;
}

inline void update_camera_diagnostics(unsigned char* g) {
    if (!g) return;
    if (readable(g + logic::RVA_GAME_STATE, sizeof(int))) {
        AetherfallLoginCameraDiagnostics[0] = static_cast<uintptr_t>(static_cast<uint32_t>(global<int>(logic::RVA_GAME_STATE)));
    }
    if (readable(g + logic::RVA_CHAR_SELECT_CAM, sizeof(uint32_t))) {
        AetherfallLoginCameraDiagnostics[1] = global<uint32_t>(logic::RVA_CHAR_SELECT_CAM);
    }
    if (readable(g + logic::RVA_CHAR_SELECT_STAGE, sizeof(int))) {
        AetherfallLoginCameraDiagnostics[2] = static_cast<uintptr_t>(static_cast<uint32_t>(global<int>(logic::RVA_CHAR_SELECT_STAGE)));
    }
    uintptr_t flock_cnt = 0;
    if (readable(g + logic::RVA_FLOCK_MGR, sizeof(Ptr))) {
        if (Ptr fm = global<Ptr>(logic::RVA_FLOCK_MGR); fm && readable(fm, 0x18)) {
            flock_cnt = field<uintptr_t>(fm, 0x10);
        }
    }
    AetherfallLoginCameraDiagnostics[3] = flock_cnt;
    if (readable(g + logic::RVA_CHAR_SELECT_CPOS, 24)) {
        uint32_t bits[6]{};
        std::memcpy(bits, g + logic::RVA_CHAR_SELECT_CPOS, sizeof(bits));
        for (size_t i = 0; i < 6; ++i) AetherfallLoginCameraDiagnostics[4 + i] = bits[i];
    }
}

inline bool client_root(unsigned char* g, std::wstring& out) {
    out.assign(32768, L'\0');
    const DWORD got = GetModuleFileNameW(reinterpret_cast<HMODULE>(g), out.data(), DWORD(out.size()));
    if (!got || got >= out.size()) return false;
    out.resize(got);
    for (int up = 0; up < 2; ++up) {
        const size_t cut = out.find_last_of(L"\\/");
        if (cut == std::wstring::npos) return false;
        out.resize(cut);  // <client>\bin64\Game.dll -> <client>
    }
    return true;
}

inline bool file_exists_min_bytes(const std::wstring& full_path, uint64_t min_bytes, uintptr_t* out_size = nullptr) {
    const std::wstring lp = win32_long_path(full_path);
    WIN32_FILE_ATTRIBUTE_DATA info{};
    if (!GetFileAttributesExW(lp.c_str(), GetFileExInfoStandard, &info)) return false;
    if (info.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) return false;
    const uint64_t bytes = (uint64_t(info.nFileSizeHigh) << 32) | uint64_t(info.nFileSizeLow);
    if (bytes < min_bytes) return false;
    if (out_size) *out_size = static_cast<uintptr_t>(bytes);
    return true;
}

inline void probe_assets(unsigned char* g) {
    assets = logic::AssetPresence{};
    std::wstring root;
    if (!client_root(g, root)) return;
    uintptr_t main_bytes = 0;
    assets.level_classic = file_exists_min_bytes(root + L"\\Levels\\login_classic\\Level.pak", 4096);
    assets.bgm_main      = file_exists_min_bytes(root + L"\\Sounds\\music\\aetherfall_login_bgm.ogg", 1024, &main_bytes);
    assets.bgm_light     = file_exists_min_bytes(root + L"\\Sounds\\music\\aetherfall_login_bgm_light.ogg", 1024);
    assets.bgm_dark      = file_exists_min_bytes(root + L"\\Sounds\\music\\aetherfall_login_bgm_dark.ogg", 1024);
    AetherfallLoginBgmDiagnostics[3] = main_bytes;
    AetherfallLoginThemeDiagnostics[2] = assets.mask();
}

inline int read_persisted_theme(unsigned char* g) {
    std::wstring root;
    if (!client_root(g, root)) return -1;
    const std::wstring cfg = win32_long_path(root + L"\\Mods\\AetherfallUI\\login-theme.cfg");
    HANDLE f = CreateFileW(cfg.c_str(), GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE,
                           nullptr, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, nullptr);
    if (f == INVALID_HANDLE_VALUE) return -1;
    char buf[64]{};
    DWORD got = 0;
    LARGE_INTEGER sz{};
    const bool ok = GetFileSizeEx(f, &sz) && sz.QuadPart > 0 && sz.QuadPart < static_cast<LONGLONG>(sizeof(buf))
                 && ReadFile(f, buf, DWORD(sz.QuadPart), &got, nullptr) && got == DWORD(sz.QuadPart);
    CloseHandle(f);
    return ok ? logic::parse_theme_cfg(std::string_view(buf, got)) : -1;
}

inline bool save_persisted_theme(unsigned char* g, logic::Theme theme) {
    std::wstring root;
    if (!client_root(g, root)) return false;
    const std::wstring dir = win32_long_path(root + L"\\Mods\\AetherfallUI");
    CreateDirectoryW(win32_long_path(root + L"\\Mods").c_str(), nullptr);
    CreateDirectoryW(dir.c_str(), nullptr);
    const std::wstring target = win32_long_path(root + L"\\Mods\\AetherfallUI\\login-theme.cfg");
    const std::wstring tmp    = win32_long_path(root + L"\\Mods\\AetherfallUI\\login-theme.cfg.tmp");
    const char* text = logic::format_theme_cfg(theme);
    const DWORD len  = static_cast<DWORD>(std::strlen(text));
    HANDLE f = CreateFileW(tmp.c_str(), GENERIC_WRITE, 0, nullptr, CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, nullptr);
    if (f == INVALID_HANDLE_VALUE) return false;
    DWORD written = 0;
    const bool wrote = WriteFile(f, text, len, &written, nullptr) && written == len && FlushFileBuffers(f);
    CloseHandle(f);
    if (!wrote) {
        DeleteFileW(tmp.c_str());
        return false;
    }
    if (!MoveFileExW(tmp.c_str(), target.c_str(), MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH)) {
        DeleteFileW(tmp.c_str());
        return false;
    }
    return true;
}

inline bool verify_table_slot(const char* ptr, const char* stock_ptr, const char* custom_ptr) {
    return ptr == stock_ptr || ptr == custom_ptr;
}

inline bool verify_bgm_table(unsigned char* g) {
    if (!readable(g + logic::RVA_BGM_LOAD_LEA_TABLE, logic::SIG_LEA_TABLE.size()) ||
        std::memcmp(g + logic::RVA_BGM_LOAD_LEA_TABLE, logic::SIG_LEA_TABLE.data(), logic::SIG_LEA_TABLE.size()) != 0)
        return false;
    if (!readable(g + logic::RVA_BGM_LOAD_LEA_PREFIX, logic::SIG_LEA_PREFIX.size()) ||
        std::memcmp(g + logic::RVA_BGM_LOAD_LEA_PREFIX, logic::SIG_LEA_PREFIX.data(), logic::SIG_LEA_PREFIX.size()) != 0)
        return false;

    stock_main_str  = reinterpret_cast<const char*>(g + logic::RVA_LOGIN_BGM_MAIN_STR);
    stock_light_str = reinterpret_cast<const char*>(g + logic::RVA_LOGIN_BGM_LIGHT_STR);
    stock_dark_str  = reinterpret_cast<const char*>(g + logic::RVA_LOGIN_BGM_DARK_STR);
    const char* prefix_str = reinterpret_cast<const char*>(g + logic::RVA_SOUNDS_MUSIC_PREFIX);

    if (!readable(stock_main_str, sizeof(logic::STOCK_LOGIN_BGM)) ||
        std::memcmp(stock_main_str, logic::STOCK_LOGIN_BGM, sizeof(logic::STOCK_LOGIN_BGM)) != 0) return false;
    if (!readable(stock_light_str, sizeof(logic::STOCK_LOGIN_BGM_LIGHT)) ||
        std::memcmp(stock_light_str, logic::STOCK_LOGIN_BGM_LIGHT, sizeof(logic::STOCK_LOGIN_BGM_LIGHT)) != 0) return false;
    if (!readable(stock_dark_str, sizeof(logic::STOCK_LOGIN_BGM_DARK)) ||
        std::memcmp(stock_dark_str, logic::STOCK_LOGIN_BGM_DARK, sizeof(logic::STOCK_LOGIN_BGM_DARK)) != 0) return false;
    if (!readable(prefix_str, sizeof(logic::SOUNDS_MUSIC_PREFIX)) ||
        std::memcmp(prefix_str, logic::SOUNDS_MUSIC_PREFIX, sizeof(logic::SOUNDS_MUSIC_PREFIX)) != 0) return false;

    auto* table = reinterpret_cast<const char**>(g + logic::RVA_LOGIN_BGM_TABLE);
    if (!readable(table, logic::BGM_ROW_COUNT * logic::BGM_COL_COUNT * sizeof(const char*))) return false;
    for (size_t row = 0; row < logic::BGM_ROW_COUNT; ++row) {
        if (logic::is_death_bgm_row(row)) continue;
        for (size_t col = 0; col < logic::BGM_COL_COUNT; ++col) {
            const char* cur = table[row * logic::BGM_COL_COUNT + col];
            if (logic::is_main_bgm_row(row)) {
                if (!verify_table_slot(cur, stock_main_str, logic::CUSTOM_LOGIN_BGM)) return false;
            } else if (logic::is_creation_bgm_row(row)) {
                const char* s = (col == 0) ? stock_light_str : stock_dark_str;
                const char* c = (col == 0) ? logic::CUSTOM_LOGIN_BGM_LIGHT : logic::CUSTOM_LOGIN_BGM_DARK;
                if (!verify_table_slot(cur, s, c)) return false;
            }
        }
    }
    return true;
}

inline size_t apply_bgm_table(unsigned char* g) {
    if (!bgm_table_ok) return 0;
    auto* table = reinterpret_cast<const char**>(g + logic::RVA_LOGIN_BGM_TABLE);
    constexpr size_t table_bytes = logic::BGM_ROW_COUNT * logic::BGM_COL_COUNT * sizeof(const char*);
    DWORD old = 0;
    if (!VirtualProtect(table, table_bytes, PAGE_READWRITE, &old)) return 0;
    size_t redirected = 0;
    for (size_t row = 0; row < logic::BGM_ROW_COUNT; ++row) {
        if (logic::is_death_bgm_row(row)) continue;
        for (size_t col = 0; col < logic::BGM_COL_COUNT; ++col) {
            const char* target = logic::bgm_slot_target(
                row, col, effective_theme, assets, stock_main_str, stock_light_str, stock_dark_str);
            if (!target) continue;
            table[row * logic::BGM_COL_COUNT + col] = target;
            if (target == logic::CUSTOM_LOGIN_BGM ||
                target == logic::CUSTOM_LOGIN_BGM_LIGHT ||
                target == logic::CUSTOM_LOGIN_BGM_DARK) {
                ++redirected;
            }
        }
    }
    DWORD unused = 0;
    VirtualProtect(table, table_bytes, old, &unused);
    AetherfallLoginBgmDiagnostics[1] = redirected;
    AetherfallLoginBgmDiagnostics[0] = (redirected > 0) ? 1u : 2u;
    return redirected;
}

inline void flush_bgm_cache_ui_thread(unsigned char* g) {
    if (!g || !bgm_table_ok || !ui_thread::is_current()) return;
    auto* cxgame = g + logic::RVA_CXGAME;
    if (!readable(cxgame + logic::CXGAME_SOUND_CACHE_OFF,
                  logic::BGM_ROW_COUNT * logic::BGM_COL_COUNT * sizeof(Ptr))) return;
    if (!readable(cxgame + logic::CXGAME_SOUND_FAIL_OFF,
                  logic::BGM_ROW_COUNT * logic::BGM_COL_COUNT * sizeof(int32_t))) return;
    auto* cache = reinterpret_cast<Ptr*>(cxgame + logic::CXGAME_SOUND_CACHE_OFF);
    auto* fails = reinterpret_cast<int32_t*>(cxgame + logic::CXGAME_SOUND_FAIL_OFF);
    uintptr_t stopped = 0;
    for (size_t row = 0; row < logic::BGM_ROW_COUNT; ++row) {
        if (logic::is_death_bgm_row(row)) continue;  // Never touch Death_BGM!
        for (size_t col = 0; col < logic::BGM_COL_COUNT; ++col) {
            const size_t idx = row * logic::BGM_COL_COUNT + col;
            Ptr sound = cache[idx];
            if (sound && readable(sound, sizeof(Ptr))) {
                auto* vt = *static_cast<Ptr**>(sound);
                if (vt && readable(vt, logic::VTBL_ISOUND_RELEASE + sizeof(Ptr))) {
                    auto stop_fn = reinterpret_cast<void(*)(Ptr)>(vt[logic::VTBL_ISOUND_STOP / sizeof(Ptr)]);
                    auto rel_fn  = reinterpret_cast<void(*)(Ptr)>(vt[logic::VTBL_ISOUND_RELEASE / sizeof(Ptr)]);
                    if (stop_fn) stop_fn(sound);
                    if (rel_fn)  rel_fn(sound);
                    ++stopped;
                }
                cache[idx] = nullptr;
            }
            fails[idx] = 0;
        }
    }
    AetherfallLoginThemeDiagnostics[6] = AetherfallLoginThemeDiagnostics[6] + stopped;
}

inline void close_pack_wildcard(unsigned char* g, const char* wildcard) {
    if (!g || !readable(g + logic::RVA_ISYSTEM, sizeof(Ptr))) return;
    Ptr sys = *reinterpret_cast<Ptr*>(g + logic::RVA_ISYSTEM);
    if (!sys || !readable(sys, sizeof(Ptr))) return;
    auto* sys_vt = *static_cast<Ptr**>(sys);
    if (!sys_vt || !readable(sys_vt, logic::VTBL_ISYSTEM_CRYPAK + sizeof(Ptr))) return;
    auto get_pak = reinterpret_cast<Ptr(*)(Ptr)>(sys_vt[logic::VTBL_ISYSTEM_CRYPAK / sizeof(Ptr)]);
    if (!get_pak) return;
    Ptr pak = get_pak(sys);
    if (!pak || !readable(pak, sizeof(Ptr))) return;
    auto* pak_vt = *static_cast<Ptr**>(pak);
    if (!pak_vt || !readable(pak_vt, logic::VTBL_CRYPAK_CLOSEPACKS + sizeof(Ptr))) return;
    auto close_packs = reinterpret_cast<bool(*)(Ptr, const char*, uint32_t)>(
        pak_vt[logic::VTBL_CRYPAK_CLOSEPACKS / sizeof(Ptr)]);
    if (close_packs) close_packs(pak, wildcard, logic::CRYPAK_LEVEL_FLAGS);
}

inline Ptr get_cvar(const char* name) {
    Ptr sys = global<Ptr>(logic::RVA_ISYSTEM);
    if (!sys || !readable(sys, sizeof(Ptr))) return nullptr;
    auto* sys_vt = *static_cast<Ptr**>(sys);
    if (!sys_vt || !readable(sys_vt, logic::VTBL_ISYSTEM_CONSOLE + sizeof(Ptr))) return nullptr;
    auto get_con = reinterpret_cast<Ptr(*)(Ptr)>(sys_vt[logic::VTBL_ISYSTEM_CONSOLE / sizeof(Ptr)]);
    if (!get_con) return nullptr;
    Ptr con = get_con(sys);
    if (!con || !readable(con, sizeof(Ptr))) return nullptr;
    auto* con_vt = *static_cast<Ptr**>(con);
    if (!con_vt || !readable(con_vt, logic::VTBL_ICONSOLE_GETCVAR + sizeof(Ptr))) return nullptr;
    auto find_var = reinterpret_cast<Ptr(*)(Ptr, const char*, int)>(
        con_vt[logic::VTBL_ICONSOLE_GETCVAR / sizeof(Ptr)]);
    return find_var ? find_var(con, name, 1) : nullptr;
}

inline int cvar_get_int(Ptr var) {
    if (!var || !readable(var, sizeof(Ptr))) return 0;
    auto* vt = *static_cast<Ptr**>(var);
    if (!vt || !readable(vt, logic::VTBL_ICVAR_GETI + sizeof(Ptr))) return 0;
    auto fn = reinterpret_cast<int(*)(Ptr)>(vt[logic::VTBL_ICVAR_GETI / sizeof(Ptr)]);
    return fn ? fn(var) : 0;
}

inline void cvar_set_int(Ptr var, int value) {
    if (!var || !readable(var, sizeof(Ptr))) return;
    auto* vt = *static_cast<Ptr**>(var);
    if (!vt || !readable(vt, logic::VTBL_ICVAR_SETI + sizeof(Ptr))) return;
    auto fn = reinterpret_cast<void(*)(Ptr, int)>(vt[logic::VTBL_ICVAR_SETI / sizeof(Ptr)]);
    if (fn) fn(var, value);
}

inline void sound_system_update() {
    Ptr sys = global<Ptr>(logic::RVA_ISYSTEM);
    if (!sys || !readable(sys, sizeof(Ptr))) return;
    auto* sys_vt = *static_cast<Ptr**>(sys);
    if (!sys_vt || !readable(sys_vt, logic::VTBL_ISYSTEM_SOUND + sizeof(Ptr))) return;
    auto get_snd = reinterpret_cast<Ptr(*)(Ptr)>(sys_vt[logic::VTBL_ISYSTEM_SOUND / sizeof(Ptr)]);
    if (!get_snd) return;
    Ptr snd = get_snd(sys);
    if (!snd || !readable(snd, sizeof(Ptr))) return;
    auto* snd_vt = *static_cast<Ptr**>(snd);
    if (!snd_vt || !readable(snd_vt, logic::VTBL_ISOUNDSYS_UPDATE + sizeof(Ptr))) return;
    auto upd = reinterpret_cast<void(*)(Ptr)>(snd_vt[logic::VTBL_ISOUNDSYS_UPDATE / sizeof(Ptr)]);
    if (upd) upd(snd);
}

inline unsigned char* alloc_near_page(unsigned char* g) {
    if (stub_page) return stub_page;
    SYSTEM_INFO si{};
    GetSystemInfo(&si);
    const uintptr_t gran = si.dwAllocationGranularity ? si.dwAllocationGranularity : 0x10000u;
    const uintptr_t base = reinterpret_cast<uintptr_t>(g);
    const uintptr_t lo   = base > 0x70000000u ? base - 0x70000000u : gran;
    const uintptr_t hi   = base + 0x70000000u;
    auto try_range = [&](uintptr_t start, uintptr_t end) -> unsigned char* {
        for (uintptr_t addr = (start + gran - 1) & ~(gran - 1); addr < end;) {
            MEMORY_BASIC_INFORMATION mbi{};
            if (!VirtualQuery(reinterpret_cast<void*>(addr), &mbi, sizeof(mbi))) break;
            if (mbi.State == MEM_FREE && mbi.RegionSize >= 0x1000) {
                if (void* p = VirtualAlloc(reinterpret_cast<void*>(addr), 0x1000,
                                           MEM_COMMIT | MEM_RESERVE, PAGE_EXECUTE_READWRITE)) {
                    return static_cast<unsigned char*>(p);
                }
            }
            const uintptr_t next = reinterpret_cast<uintptr_t>(mbi.BaseAddress) + mbi.RegionSize;
            if (next <= addr) break;
            addr = (next + gran - 1) & ~(gran - 1);
        }
        return nullptr;
    };
    stub_page = try_range(base + 0x2000000u, hi);
    if (!stub_page) stub_page = try_range(lo, base);
    return stub_page;
}

inline bool patch_call_site(unsigned char* g, size_t rva, const std::array<unsigned char, 5>& sig,
                            unsigned char* stub, const void* target) {
    unsigned char* site = g + rva;
    if (!readable(site, sig.size())) return false;
    if (std::memcmp(site, sig.data(), sig.size()) != 0) return false;
    logic::emit_abs_jmp_stub(stub, target);
    unsigned char patch[5]{};
    if (!logic::write_call_rel32(patch, site, stub)) return false;
    DWORD old = 0;
    if (!VirtualProtect(site, sizeof(patch), PAGE_EXECUTE_READWRITE, &old)) return false;
    std::memcpy(site, patch, sizeof(patch));
    DWORD unused = 0;
    VirtualProtect(site, sizeof(patch), old, &unused);
    FlushInstructionCache(GetCurrentProcess(), site, sizeof(patch));
    return true;
}

inline uint8_t load_level_hook(Ptr self, const char* base_dir, const char* level_name,
                               const char* mission_name, uint8_t b_unk, uint8_t b_unk2) {
    unsigned char* g = game();
    const char* chosen = level_name;
    if (logic::is_login_level_name(level_name)) {
        chosen = logic::target_level_name(effective_theme, assets);
        if (logic::should_close_classic_packs(chosen, mounted_login_dir.c_str())) {
            close_pack_wildcard(g, logic::PACK_WILDCARD_CLASSIC);
        } else if (logic::should_close_modern_packs(chosen, mounted_login_dir.c_str())) {
            close_pack_wildcard(g, logic::PACK_WILDCARD_MODERN);
        }
        mounted_login_dir = chosen;
    } else if (!mounted_login_dir.empty()) {
        if (logic::should_close_classic_packs(level_name, mounted_login_dir.c_str())) {
            close_pack_wildcard(g, logic::PACK_WILDCARD_CLASSIC);
        }
        mounted_login_dir.clear();
    }
    return native<LoadLevelFn>(logic::RVA_LOAD_LEVEL)(self, base_dir, chosen, mission_name, b_unk, b_unk2);
}

inline void begin_load_screen_hook(Ptr loader, uint8_t b_unk, uint8_t b_unk2,
                                   const char* level_name, uint32_t flag) {
    const char* screen_name = logic::is_classic_login_level_name(level_name)
        ? logic::LEVEL_MODERN
        : level_name;
    native<BeginLoadScreenFn>(logic::RVA_BEGIN_LOAD_SCREEN)(loader, b_unk, b_unk2, screen_name, flag);
}

inline bool is_classic_scene_active() {
    return effective_theme == logic::Theme::Classic && assets.level_classic;
}

inline const wchar_t* find_class_cutscene_hook(Ptr table, int id) {
    // Block 4.8's hardcoded login_{light,dark}class_*.seq tracks (11001..11012, 12001..12012)
    // in Classic mode so Select Class keeps the 1.0 camera pedestals instead of flying into
    // 4.8 coordinates (e.g. 971.85,1535.27,300.14 or 658.8,1856,299.9).
    if (is_classic_scene_active() && logic::is_class_select_cutscene_id(id)) {
        return nullptr;
    }
    return native<const wchar_t*(*)(Ptr, int)>(logic::RVA_FIND_CUTSCENE_FN)(table, id);
}

inline void update_login_cam_hook(Ptr mgr, uint8_t force) {
    unsigned char* g = game();
    if (g && is_classic_scene_active() && readable(g + logic::RVA_GAME_STATE, sizeof(int))) {
        const int gstate = global<int>(logic::RVA_GAME_STATE);
        if (logic::is_login_static_cam_state(gstate)) {
            // Suppress 4.8's animated Z=1749 login fly-through ([0x1311070]/[0xeccdc8]) and keep
            // Classic Camera_Login_01 (cam[0]) applied on Login/Server Select.
            bool need_apply = readable(g + logic::RVA_CHAR_SELECT_CAM, sizeof(uint32_t))
                           && global<uint32_t>(logic::RVA_CHAR_SELECT_CAM) != 0;
            if (!need_apply && readable(g + logic::RVA_CHAR_SELECT_CPOS + 8, sizeof(float))
                            && readable(g + logic::RVA_CAM_TABLE + 8, sizeof(float))) {
                float cur_z = 0.0f, want_z = 0.0f;
                std::memcpy(&cur_z, g + logic::RVA_CHAR_SELECT_CPOS + 8, sizeof(float));
                std::memcpy(&want_z, g + logic::RVA_CAM_TABLE + 8, sizeof(float));
                if (want_z > 1.0f && std::fabs(cur_z - want_z) > 1.0f) {
                    need_apply = true;
                }
            }
            if (need_apply && readable(g + logic::RVA_CAM_TABLE + 8, sizeof(float))) {
                float want_z = 0.0f;
                std::memcpy(&want_z, g + logic::RVA_CAM_TABLE + 8, sizeof(float));
                if (want_z > 1.0f) {
                    native<void(*)(Ptr, uint32_t, int)>(logic::RVA_APPLY_CAMERA)(mgr, 0, 1);
                }
            }
            return;
        }
    }
    native<void(*)(Ptr, uint8_t)>(logic::RVA_UPDATE_LOGIN_CAM)(mgr, force);
    // Clear queued 4.8 class-select cutscene IDs right after 0x2fb198 writes them so 0x2fa813
    // does not even run its fallback SetViewCamera path on Classic Select Class.
    if (g && is_classic_scene_active() && readable(g + logic::RVA_QUEUED_CLASS_CS, sizeof(int32_t))) {
        const int32_t queued = global<int32_t>(logic::RVA_QUEUED_CLASS_CS);
        if (logic::is_class_select_cutscene_id(queued)) {
            global<int32_t>(logic::RVA_QUEUED_CLASS_CS) = 0;
        }
    }
}

inline bool install_level_hooks(unsigned char* g) {
    if (!readable(g + logic::RVA_LOAD_LEVEL, logic::SIG_LOAD_LEVEL_ENTRY.size()) ||
        std::memcmp(g + logic::RVA_LOAD_LEVEL, logic::SIG_LOAD_LEVEL_ENTRY.data(),
                    logic::SIG_LOAD_LEVEL_ENTRY.size()) != 0) {
        return false;
    }
    hook_mask |= 0x10u;
    unsigned char* page = alloc_near_page(g);
    if (!page) return false;
    DWORD page_old = 0;
    VirtualProtect(page, 0x1000, PAGE_EXECUTE_READWRITE, &page_old);
    if (patch_call_site(g, logic::RVA_LOAD_LEVEL_CALL_1, logic::SIG_LOAD_LEVEL_CALL_1,
                        page + 0, reinterpret_cast<const void*>(&load_level_hook))) {
        hook_mask |= 0x02u;
    }
    if (patch_call_site(g, logic::RVA_LOAD_LEVEL_CALL_2, logic::SIG_LOAD_LEVEL_CALL_2,
                        page + 32, reinterpret_cast<const void*>(&load_level_hook))) {
        hook_mask |= 0x04u;
    }
    if (patch_call_site(g, logic::RVA_BEGIN_LOAD_CALL, logic::SIG_BEGIN_LOAD_CALL,
                        page + 64, reinterpret_cast<const void*>(&begin_load_screen_hook))) {
        hook_mask |= 0x08u;
    }
    if (readable(g + logic::RVA_UPDATE_LOGIN_CAM, logic::SIG_UPDATE_LOGIN_CAM_ENTRY.size()) &&
        std::memcmp(g + logic::RVA_UPDATE_LOGIN_CAM, logic::SIG_UPDATE_LOGIN_CAM_ENTRY.data(),
                    logic::SIG_UPDATE_LOGIN_CAM_ENTRY.size()) == 0 &&
        patch_call_site(g, logic::RVA_UPDATE_LOGIN_CAM_CALL, logic::SIG_UPDATE_LOGIN_CAM_CALL,
                        page + 96, reinterpret_cast<const void*>(&update_login_cam_hook))) {
        hook_mask |= 0x20u;
    }
    if (readable(g + logic::RVA_FIND_CUTSCENE_FN, logic::SIG_FIND_CUTSCENE_FN.size()) &&
        std::memcmp(g + logic::RVA_FIND_CUTSCENE_FN, logic::SIG_FIND_CUTSCENE_FN.data(),
                    logic::SIG_FIND_CUTSCENE_FN.size()) == 0 &&
        patch_call_site(g, logic::RVA_CLASS_CS_FIND_CALL, logic::SIG_CLASS_CS_FIND_CALL,
                        page + 128, reinterpret_cast<const void*>(&find_class_cutscene_hook))) {
        hook_mask |= 0x40u;
    }
    DWORD unused = 0;
    VirtualProtect(page, 0x1000, PAGE_EXECUTE_READ, &unused);
    FlushInstructionCache(GetCurrentProcess(), page, 160);
    return (hook_mask & 0x7eu) == 0x7eu;
}

inline bool start_modern_login_cutscene(unsigned char* g) {
    if (!g) return false;
    if (!readable(g + logic::RVA_FIND_CUTSCENE_FN, logic::SIG_FIND_CUTSCENE_FN.size()) ||
        std::memcmp(g + logic::RVA_FIND_CUTSCENE_FN, logic::SIG_FIND_CUTSCENE_FN.data(),
                    logic::SIG_FIND_CUTSCENE_FN.size()) != 0) return false;
    if (!readable(g + logic::RVA_PLAY_CUTSCENE_FN, logic::SIG_PLAY_CUTSCENE_FN.size()) ||
        std::memcmp(g + logic::RVA_PLAY_CUTSCENE_FN, logic::SIG_PLAY_CUTSCENE_FN.data(),
                    logic::SIG_PLAY_CUTSCENE_FN.size()) != 0) return false;
    if (!readable(g + logic::RVA_CUTSCENE_MGR_PTR, sizeof(Ptr))) return false;
    Ptr cs_mgr = global<Ptr>(logic::RVA_CUTSCENE_MGR_PTR);
    if (!cs_mgr || !readable(cs_mgr, logic::CUTSCENE_SEQ_ID_OFF + sizeof(int32_t))) return false;
    const wchar_t* wname = native<const wchar_t*(*)(Ptr, int)>(logic::RVA_FIND_CUTSCENE_FN)(
        g + logic::RVA_CUTSCENE_TABLE, static_cast<int>(logic::RVA_LOGIN_CUTSCENE_ID));
    if (!wname || !readable(wname, sizeof(wchar_t))) return false;
    char path[260]{};
    if (!logic::format_cutscene_path(wname, path, sizeof(path))) return false;
    const uint8_t started = native<uint8_t(*)(Ptr, const char*)>(logic::RVA_PLAY_CUTSCENE_FN)(cs_mgr, path);
    if (started && readable(g + logic::RVA_LOGIN_CAM_MODE, sizeof(uint16_t))) {
        global<uint16_t>(logic::RVA_LOGIN_CAM_MODE) = 0xffffu;
    }
    return started != 0;
}

inline void live_reload_login_level(unsigned char* g) {
    if (!g || !level_hooks_ok || reloading || !ui_thread::is_current()) return;
    if (!readable(g + logic::RVA_GAME_STATE, sizeof(int))) return;
    const int gstate = global<int>(logic::RVA_GAME_STATE);
    if (!logic::is_live_reload_state(gstate)) return;

    const char* target = logic::target_level_name(effective_theme, assets);
    if (!mounted_login_dir.empty() && logic::ascii_ieq(mounted_login_dir, target)) return;

    reloading = true;
    AetherfallLoginThemeDiagnostics[7] = static_cast<uintptr_t>(gstate);

    const uint32_t prev_cam   = readable(g + logic::RVA_CHAR_SELECT_CAM, sizeof(uint32_t))
                              ? global<uint32_t>(logic::RVA_CHAR_SELECT_CAM) : 0;
    const uint32_t prev_sel   = readable(g + logic::RVA_CHAR_SELECT_SEL, sizeof(uint32_t))
                              ? global<uint32_t>(logic::RVA_CHAR_SELECT_SEL) : 0xffffffffu;
    const int      prev_stage = readable(g + logic::RVA_CHAR_SELECT_STAGE, sizeof(int))
                              ? global<int>(logic::RVA_CHAR_SELECT_STAGE) : 5;
    const uint8_t  prev_reload_flag = readable(g + logic::RVA_LOGIN_RELOAD_FLAG, 1)
                                    ? global<uint8_t>(logic::RVA_LOGIN_RELOAD_FLAG) : 0;

    Ptr mgr = g + logic::RVA_CHAR_SELECT_MGR;
    if (readable(g + logic::RVA_CHAR_SELECT_ENTS, logic::CHAR_SELECT_SLOT_CNT * sizeof(Ptr))) {
        auto* ents = reinterpret_cast<Ptr*>(g + logic::RVA_CHAR_SELECT_ENTS);
        for (uint32_t i = 0; i < uint32_t(logic::CHAR_SELECT_SLOT_CNT); ++i) {
            if (ents[i]) {
                native<void(*)(Ptr, uint32_t)>(logic::RVA_CLEAR_CHAR_SLOT)(mgr, i);
            }
        }
    }

    Ptr cvar_ec = get_cvar("e_entitycontext_enable");
    const int saved_ec = cvar_ec ? cvar_get_int(cvar_ec) : 0;
    if (cvar_ec) cvar_set_int(cvar_ec, 0);

    // Clear level entities (0xecce00) and any remaining CFlockManager entries before LoadLevel
    // (matches stock 0x142b30 without calling 0x3008b0/0x301160 which wipe CharSelectMgr).
    if (readable(g + logic::RVA_CLEAR_LEVEL_ENTITIES, logic::SIG_CLEAR_LEVEL_ENTITIES.size()) &&
        std::memcmp(g + logic::RVA_CLEAR_LEVEL_ENTITIES, logic::SIG_CLEAR_LEVEL_ENTITIES.data(),
                    logic::SIG_CLEAR_LEVEL_ENTITIES.size()) == 0) {
        native<void(*)(Ptr)>(logic::RVA_CLEAR_LEVEL_ENTITIES)(g + logic::RVA_LEVEL_LOADER_OBJ);
    }
    if (readable(g + logic::RVA_FLOCK_MGR, sizeof(Ptr)) &&
        readable(g + logic::RVA_CLEAR_FLOCK_MGR, logic::SIG_CLEAR_FLOCK_MGR.size()) &&
        std::memcmp(g + logic::RVA_CLEAR_FLOCK_MGR, logic::SIG_CLEAR_FLOCK_MGR.data(),
                    logic::SIG_CLEAR_FLOCK_MGR.size()) == 0) {
        if (Ptr fm = global<Ptr>(logic::RVA_FLOCK_MGR); fm && readable(fm, 0x20)) {
            native<void(*)(Ptr)>(logic::RVA_CLEAR_FLOCK_MGR)(fm);
        }
    }

    // Explicitly close both login pack wildcards so no internal terrain/detail/LM path shadows.
    close_pack_wildcard(g, logic::PACK_WILDCARD_CLASSIC);
    close_pack_wildcard(g, logic::PACK_WILDCARD_MODERN);

    // 0x10 satisfies both 0x1cff54 & 0x1d037d camera/position reload checks without triggering 0x1c9a1c.
    // Pass mission_name=nullptr (matches 0x1c9509 default mission lookup) rather than empty string "".
    global<int>(logic::RVA_GAME_STATE) = 0x10;
    const uint8_t ok = native<LoadLevelFn>(logic::RVA_LOAD_LEVEL)(
        g + logic::RVA_LEVEL_LOADER_OBJ, "Levels/", target, nullptr, 0, 0);
    if (readable(g + logic::RVA_LOGIN_RELOAD_FLAG, 1)) {
        global<uint8_t>(logic::RVA_LOGIN_RELOAD_FLAG) = prev_reload_flag;
    }
    global<int>(logic::RVA_GAME_STATE) = gstate;
    // On success (0x1c9707 -> 0x1c9750), LoadLevel intentionally leaves BeginLoadScreen (0x1c9840)
    // active (setting CXConsole+0x1c5=1 via IConsole->vtbl+0x40(1) at 0x1c997a, which makes
    // CXConsole::OnInputEvent swallow all mouse/keyboard input before CXGame::OnWindowMessage).
    // Call EndLoadScreen (0x1ca4e0(loader, 0)) once, matching OnLevelLoaded (0x144d4d); on failure,
    // LoadLevel already called EndLoadScreen at 0x1c959a / 0x1c9716.
    if (logic::should_call_end_load_screen(ok) &&
        readable(g + logic::RVA_END_LOAD_SCREEN, logic::SIG_END_LOAD_SCREEN.size()) &&
        std::memcmp(g + logic::RVA_END_LOAD_SCREEN, logic::SIG_END_LOAD_SCREEN.data(),
                    logic::SIG_END_LOAD_SCREEN.size()) == 0) {
        native<void(*)(Ptr, uint8_t)>(logic::RVA_END_LOAD_SCREEN)(
            g + logic::RVA_LEVEL_LOADER_OBJ, 0);
    }
    if (ok) mounted_login_dir = target;
    else mounted_login_dir.clear();

    if (cvar_ec) cvar_set_int(cvar_ec, saved_ec);
    if (Ptr cvar_wx = get_cvar("e_weather_change_immediate")) cvar_set_int(cvar_wx, 1);
    sound_system_update();

    if (logic::is_login_static_cam_state(gstate)) {
        if (is_classic_scene_active()) {
            if (readable(g + logic::RVA_LOGIN_CAM_MODE, sizeof(uint16_t))) {
                global<uint16_t>(logic::RVA_LOGIN_CAM_MODE) = 0;
            }
            native<void(*)(Ptr, uint32_t, int)>(logic::RVA_APPLY_CAMERA)(mgr, 0, 1);
        } else {
            // Modern 4.8 Levels/login leaves cam[0..2] empty and drives the Z=1749 login fly-through
            // via cutscene 0x2711 (10001) on [0x1311070] with [0x13131d0] = 0xffff.
            if (readable(g + logic::RVA_CAM_TABLE, logic::LOGIN_CAM_CLEAR_COUNT * logic::CAM_ENTRY_BYTES)) {
                std::memset(g + logic::RVA_CAM_TABLE, 0, logic::LOGIN_CAM_CLEAR_COUNT * logic::CAM_ENTRY_BYTES);
            }
            if (readable(g + logic::RVA_CHAR_SELECT_CAM, sizeof(uint32_t))) {
                global<uint32_t>(logic::RVA_CHAR_SELECT_CAM) = 0;
            }
            start_modern_login_cutscene(g);
            native<void(*)(Ptr, uint8_t)>(logic::RVA_UPDATE_LOGIN_CAM)(mgr, 1);
        }
    } else if (prev_stage == 0) {
        native<void(*)(Ptr)>(logic::RVA_REBUILD_CHAR_SEL)(mgr);
        if (readable(g + logic::RVA_CHAR_SELECT_SEL, sizeof(uint32_t))) {
            global<uint32_t>(logic::RVA_CHAR_SELECT_SEL) = 0xffffffffu;
        }
        if (prev_sel != 0xffffffffu) {
            native<void(*)(Ptr, uint32_t, uint8_t)>(logic::RVA_SELECT_CHAR_SLOT)(mgr, prev_sel, 1);
        }
    } else if (prev_stage == 2) {
        native<void(*)(Ptr)>(logic::RVA_REBUILD_CLASS_SEL)(mgr);
    } else if (prev_stage == 3 || prev_stage == 4) {
        native<void(*)(Ptr)>(logic::RVA_REBUILD_CUSTOMIZE)(mgr);
    }
    if (!logic::is_login_static_cam_state(gstate) && prev_cam <= logic::MAX_CAMERA_ID) {
        if (is_classic_scene_active() && readable(g + logic::RVA_QUEUED_CLASS_CS, sizeof(int32_t))) {
            global<int32_t>(logic::RVA_QUEUED_CLASS_CS) = 0;
        }
        native<void(*)(Ptr, uint32_t, int)>(logic::RVA_APPLY_CAMERA)(mgr, prev_cam, 1);
    }

    AetherfallLoginThemeDiagnostics[5] = AetherfallLoginThemeDiagnostics[5] + 1;
    reloading = false;
}

inline void set_static_text(Ptr w, const wchar_t* value) {
    if (w) method<void(*)(Ptr, const wchar_t*)>(w, 0x290)(w, mod_text::label(value));
}

inline void set_rect(Ptr w, const Rect& r) {
    const auto& old = field<Rect>(w, 0x50);
    if (old.x != r.x || old.y != r.y || old.w != r.w || old.h != r.h) {
        method<SetRectFn>(w, SET_RECT)(w, &r);
    }
}

inline Ptr resolve_screen_owner(Ptr parent) {
    if (!parent || !readable(parent, 0x2a8)) return nullptr;
    Ptr screen = method<Ptr(*)(Ptr)>(parent, 0x2d0)(parent);
    if (!screen || !readable(screen, logic::SCREEN_MAP_HEAD_OFF + sizeof(Ptr))) return nullptr;
    Ptr map_head = field<Ptr>(screen, logic::SCREEN_MAP_HEAD_OFF);
    if (!map_head || !readable(map_head, 0x30)) return nullptr;
    return screen;
}

inline Ptr create_widget_safe(Ptr parent, const char* name, int expected_type, const wchar_t* xml) {
    if (Ptr existing = direct_child(parent, name)) {
        if (readable(existing, 0x2a8) && method<int(*)(Ptr)>(existing, 0x10)(existing) == expected_type
            && field<Ptr>(existing, 0x290) == parent) {
            return existing;
        }
    }
    Ptr screen = resolve_screen_owner(parent);
    if (!screen) return nullptr;
    portrait_view::Document doc;
    if (!native<int(*)(Ptr, const wchar_t*)>(portrait_view::DOC_PARSE)(doc.bytes, xml)
        || !field<Ptr>(doc.bytes, 0)) return nullptr;
    Ptr created = native<Ptr(*)(Ptr, Ptr, Ptr, Ptr)>(portrait_view::CREATE_WIDGET)(
        game() + portrait_view::LOADER, field<Ptr>(doc.bytes, 0), screen, parent);
    if (!created || !readable(created, 0x2a8)) return nullptr;
    if (method<int(*)(Ptr)>(created, 0x10)(created) != expected_type || field<Ptr>(created, 0x290) != parent) {
        native<void(*)(Ptr, Ptr)>(portrait_view::REMOVE_WIDGET)(screen, created);
        return nullptr;
    }
    return created;
}

inline int cb_get_cur_sel(Ptr cb) {
    if (!cb || !readable(cb, logic::CB_LIST_OFF + sizeof(Ptr))) return -1;
    Ptr list = field<Ptr>(cb, logic::CB_LIST_OFF);
    if (!list || !readable(list, logic::CB_LIST_CURSEL_OFF + sizeof(int32_t))) return -1;
    return field<int32_t>(list, logic::CB_LIST_CURSEL_OFF);
}

inline bool init_combo_items(Ptr cb, Ptr parent) {
    if (!cb || !readable(cb, logic::CB_LIST_OFF + sizeof(Ptr))) return false;
    Ptr screen = resolve_screen_owner(parent);
    if (!screen) return false;
    if (!field<Ptr>(cb, logic::CB_LIST_OFF)) {
        unsigned char* preset = game() + logic::RVA_CB_LIST_PRESET;
        if (!readable(preset, logic::SIG_CB_LIST_PRESET.size()) ||
            std::memcmp(preset, logic::SIG_CB_LIST_PRESET.data(), logic::SIG_CB_LIST_PRESET.size()) != 0) {
            return false;
        }
        native<CbCreateListFn>(logic::RVA_CB_CREATE_LIST)(cb, screen, reinterpret_cast<const wchar_t*>(preset));
    }
    if (!field<Ptr>(cb, logic::CB_LIST_OFF)) return false;
    syncing_ui = true;
    const int count = native<CbGetCountFn>(logic::RVA_CB_GET_COUNT)(cb);
    if (count != 2) {
        native<CbClearFn>(logic::RVA_CB_CLEAR)(cb);
        native<CbAddItemFn>(logic::RVA_CB_ADD_ITEM)(cb, mod_text::label(L"Classic (1.x)"), 0, 0, 1, nullptr);
        native<CbAddItemFn>(logic::RVA_CB_ADD_ITEM)(cb, mod_text::label(L"Modern (4.8)"), 1, 0, 1, nullptr);
    }
    syncing_ui = false;
    return true;
}

inline void sync_option_from_state(OptionUiState& st) {
    if (!st.combo) return;
    const int want = static_cast<int>(effective_theme);
    syncing_ui = true;
    if (cb_get_cur_sel(st.combo) != want) {
        native<CbSetCurSelFn>(logic::RVA_CB_SET_CUR_SEL)(st.combo, want);
    }
    syncing_ui = false;
    if (st.note) {
        const int gstate = (image && readable(game() + logic::RVA_GAME_STATE, sizeof(int)))
                         ? global<int>(logic::RVA_GAME_STATE) : 0;
        set_static_text(st.note, logic::build_note_text(desired_theme, effective_theme, assets, gstate));
    }
}

inline void sync_all_options() {
    for (auto& st : opts) {
        if (st.combo) sync_option_from_state(st);
    }
}

inline void layout_option(OptionUiState& st) {
    if (!st.anchor || !st.label || !st.combo || !st.note) return;
    const Rect r = field<Rect>(st.anchor, 0x50);
    if (!std::isfinite(r.w) || r.w <= 0.0) return;
    const logic::OptionLayout l = logic::compute_option_layout(r.x, r.y, r.w, r.h);
    set_rect(st.label, Rect{l.label_x, l.label_y, l.label_w, l.label_h});
    set_rect(st.combo, Rect{l.cb_x,    l.cb_y,    l.cb_w,    l.cb_h});
    set_rect(st.note,  Rect{l.note_x,  l.note_y,  l.note_w,  l.note_h});
    st.anchorRect = r;
    st.laidOut = true;
}

inline void poll_option() {
    uintptr_t ready_mask = 0;
    for (size_t i = 0; i < logic::OPTION_DIALOG_IDS.size(); ++i) {
        OptionUiState& st = opts[i];
        Ptr d = dialog(logic::OPTION_DIALOG_IDS[i]);
        if (d != st.owner) {
            st = OptionUiState{};
            st.owner = d;
        }
        if (!d) continue;
        if (!st.hooked && st.hookAttempts < 60 && readable(d, 0x5d0)) {
            ++st.hookAttempts;
            st.hooked = hook(d);
        }
        if (!st.combo) {
            if (st.attempts >= 60 || !readable(d, 0x5d0)) continue;
            ++st.attempts;
            // Anchor uniquely inside page_option_2/sheet_option_2/page_function (Sound Options -> Sound Function),
            // identically present across UI_Login.xml, ui_loginstage.xml, and global_option_dialog.xml.
            Ptr anchor = resolve_widget(d, "cb_background_sound", BUTTON);
            if (!anchor) continue;
            Ptr page = field<Ptr>(anchor, 0x290);
            if (!page || (!st.hooked && !(st.hooked = hook(d)))) continue;
            Ptr label = create_widget_safe(page, "af_login_theme_label", logic::STATIC_TYPE, logic::LABEL_XML);
            Ptr combo = create_widget_safe(page, "af_login_theme_cb",    logic::COMBOBOX_TYPE, logic::COMBO_XML);
            Ptr note  = create_widget_safe(page, "af_login_theme_note",  logic::STATIC_TYPE, logic::NOTE_XML);
            if (!label || !combo || !note || !init_combo_items(combo, page)) continue;
            set_static_text(label, L"Login Theme");
            st.anchor    = anchor;
            st.container = page;
            st.label     = label;
            st.combo     = combo;
            st.note      = note;
            layout_option(st);
            sync_option_from_state(st);
        }
        if (st.anchor && st.combo) {
            ready_mask |= (uintptr_t(1) << i);
            const Rect r = field<Rect>(st.anchor, 0x50);
            if (!st.laidOut || r.x != st.anchorRect.x || r.y != st.anchorRect.y
                || r.w != st.anchorRect.w || r.h != st.anchorRect.h) {
                layout_option(st);
            }
        }
    }
    AetherfallLoginThemeDiagnostics[3] = ready_mask;
}

inline void apply_theme_choice(unsigned char* g, logic::Theme chosen, bool from_ui) {
    probe_assets(g);
    desired_theme   = chosen;
    effective_theme = logic::resolve_effective_theme(desired_theme, assets);
    AetherfallLoginThemeDiagnostics[1] = static_cast<uintptr_t>(effective_theme);
    save_persisted_theme(g, desired_theme);
    apply_bgm_table(g);
    if (from_ui) {
        // Defer BGM flush + 3D level reload until next UI frame (login_bgm::tick())
        // so DlgGlobalOption::OnCommand (Apply/OK) returns and closes cleanly first.
        pending_reload = true;
        pending_reload_wait = 1;
        AetherfallLoginThemeDiagnostics[4] = AetherfallLoginThemeDiagnostics[4] + 1;
    }
    sync_all_options();
}

}  // namespace detail

inline bool install(unsigned char* g) {
    if (!g) return false;
    AetherfallLoginBgmDiagnostics[2] = logic::RVA_LOGIN_BGM_TABLE;
    detail::probe_assets(g);

    const int saved = detail::read_persisted_theme(g);
    detail::desired_theme = (saved >= 0)
        ? static_cast<logic::Theme>(saved)
        : logic::resolve_default_theme(detail::assets);
    detail::effective_theme = logic::resolve_effective_theme(detail::desired_theme, detail::assets);
    AetherfallLoginThemeDiagnostics[1] = static_cast<uintptr_t>(detail::effective_theme);

    detail::bgm_table_ok = detail::verify_bgm_table(g);
    if (detail::bgm_table_ok) {
        detail::hook_mask |= 0x01u;
        detail::apply_bgm_table(g);
    } else {
        AetherfallLoginBgmDiagnostics[0] = 3;
    }

    detail::level_hooks_ok = detail::install_level_hooks(g);
    AetherfallLoginThemeDiagnostics[0] = detail::hook_mask;
    return detail::bgm_table_ok && detail::level_hooks_ok;
}

inline void tick() {
    if (!image) return;
    if (detail::pending_reload && ui_thread::is_current()) {
        if (detail::pending_reload_wait > 0) {
            --detail::pending_reload_wait;
        } else {
            detail::pending_reload = false;
            detail::flush_bgm_cache_ui_thread(image);
            detail::live_reload_login_level(image);
        }
    }
    detail::update_camera_diagnostics(image);
    detail::poll_option();
}

inline void on_option_load(Ptr self, int visible) {
    if (auto* st = detail::find_opt(self); st && visible) {
        detail::sync_option_from_state(*st);
    }
}

inline void on_option_command(Ptr self, Ptr widget_sender) {
    if (detail::syncing_ui || !widget_sender) return;
    auto* st = detail::find_opt(self);
    if (!st || !st->combo) return;
    Ptr list = readable(st->combo, logic::CB_LIST_OFF + sizeof(Ptr))
             ? field<Ptr>(st->combo, logic::CB_LIST_OFF) : nullptr;
    if (widget_sender == st->combo || (list && widget_sender == list) ||
        (readable(widget_sender, 0x298) && field<Ptr>(widget_sender, 0x290) == st->combo)) {
        // Same dirty flag used by AionGraphicsClick (graphics_menu.cpp:37) and asmodian_custom.h.
        field<int>(self, 0xf6c) = 1;
    }
}

inline bool on_option_apply(Ptr self) {
    auto* st = detail::find_opt(self);
    if (!st || !st->combo || !image) return false;
    const int sel = detail::cb_get_cur_sel(st->combo);
    if (sel != 0 && sel != 1) return false;
    const auto chosen = static_cast<logic::Theme>(sel);
    if (chosen != detail::desired_theme || (chosen == logic::Theme::Classic && detail::effective_theme != logic::Theme::Classic)) {
        detail::apply_theme_choice(image, chosen, true);
        return true;
    }
    return false;
}

inline void on_option_cancel(Ptr self) {
    if (auto* st = detail::find_opt(self); st && st->combo) {
        detail::sync_option_from_state(*st);
    }
}

#endif  // LOGIN_BGM_LOGIC_ONLY

}  // namespace login_bgm
