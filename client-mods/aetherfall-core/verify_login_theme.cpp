// Offline MSVC /std:c++17 /EHsc /W4 /WX checks for unified Login Theme logic in login_bgm.h.
#define LOGIN_BGM_LOGIC_ONLY
#include "login_bgm.h"

#include <cmath>
#include <cstdio>
#include <cstring>

using namespace login_bgm::logic;

static int failures = 0;

static void check(bool cond, const char* label) {
    if (!cond) {
        ++failures;
        std::printf("FAILED: %s\n", label);
    }
}

int main() {
    // 1. Config parsing & formatting
    check(parse_theme_cfg("classic\n") == int(Theme::Classic), "parse classic\\n");
    check(parse_theme_cfg("  CLASSIC \r\n") == int(Theme::Classic), "parse uppercase trimmed classic");
    check(parse_theme_cfg("modern\n") == int(Theme::Modern), "parse modern\\n");
    check(parse_theme_cfg("Modern") == int(Theme::Modern), "parse mixed-case modern");
    check(parse_theme_cfg("") == -1, "parse empty invalid");
    check(parse_theme_cfg("retro\n") == -1, "parse unknown invalid");
    check(std::strcmp(format_theme_cfg(Theme::Classic), "classic\n") == 0, "format classic");
    check(std::strcmp(format_theme_cfg(Theme::Modern), "modern\n") == 0, "format modern");

    // 2. Default & fallback resolution
    AssetPresence none{};
    AssetPresence level_only{true, false, false, false};
    AssetPresence main_only{false, true, false, false};
    AssetPresence light_only{false, false, true, false};
    AssetPresence full{true, true, true, true};

    check(!none.any_classic() && none.mask() == 0u, "none asset mask");
    check(full.any_classic() && full.mask() == 0x0fu, "full asset mask");
    check(resolve_default_theme(none) == Theme::Modern, "default modern when no classic assets");
    check(resolve_default_theme(level_only) == Theme::Classic, "default classic when level exists");
    check(resolve_default_theme(main_only) == Theme::Classic, "default classic when main ogg exists");
    check(resolve_default_theme(light_only) == Theme::Modern, "default modern when only light ogg exists");
    check(resolve_effective_theme(Theme::Classic, none) == Theme::Modern, "classic falls back to modern when absent");
    check(resolve_effective_theme(Theme::Classic, light_only) == Theme::Classic, "classic stays active with partial ogg");
    check(resolve_effective_theme(Theme::Modern, full) == Theme::Modern, "modern respected even when classic present");

    // 3. BGM table routing (all 26 pointers + Death BGM rows 0x17/0x18 untouched)
    size_t main_slots = 0, light_slots = 0, dark_slots = 0, other_slots = 0;
    for (size_t row = 0; row < BGM_ROW_COUNT; ++row) {
        for (size_t col = 0; col < BGM_COL_COUNT; ++col) {
            const char* f = bgm_slot_target(row, col, Theme::Classic, full,
                                            STOCK_LOGIN_BGM, STOCK_LOGIN_BGM_LIGHT, STOCK_LOGIN_BGM_DARK);
            const char* m = bgm_slot_target(row, col, Theme::Modern, full,
                                            STOCK_LOGIN_BGM, STOCK_LOGIN_BGM_LIGHT, STOCK_LOGIN_BGM_DARK);
            if (is_death_bgm_row(row)) {
                check(f == nullptr && m == nullptr, "death bgm row untouched");
                continue;
            }
            if (row >= 0x03 && row <= 0x0b || row == 0x19 || row == 0x1a) {
                check(f && std::strcmp(f, CUSTOM_LOGIN_BGM) == 0, "classic main slot redirected");
                check(m && std::strcmp(m, STOCK_LOGIN_BGM) == 0, "modern main slot restored");
                ++main_slots;
            } else if (row == 0x0d || row == 0x0f) {
                if (col == 0) {
                    check(f && std::strcmp(f, CUSTOM_LOGIN_BGM_LIGHT) == 0, "classic light slot redirected");
                    check(m && std::strcmp(m, STOCK_LOGIN_BGM_LIGHT) == 0, "modern light slot restored");
                    ++light_slots;
                } else {
                    check(f && std::strcmp(f, CUSTOM_LOGIN_BGM_DARK) == 0, "classic dark slot redirected");
                    check(m && std::strcmp(m, STOCK_LOGIN_BGM_DARK) == 0, "modern dark slot restored");
                    ++dark_slots;
                }
            } else {
                check(f == nullptr && m == nullptr, "non-login row untouched");
                ++other_slots;
            }
        }
    }
    check(main_slots == 22, "exact 22 main bgm slots");
    check(light_slots == 2, "exact 2 light bgm slots");
    check(dark_slots == 2, "exact 2 dark bgm slots");
    check(other_slots == (BGM_ROW_COUNT - 2) * 2 - 26, "exact non-login slot count");

    // Partial per-file OGG fallback
    AssetPresence partial_audio{true, true, false, true};
    check(std::strcmp(bgm_slot_target(0x03, 0, Theme::Classic, partial_audio,
                      STOCK_LOGIN_BGM, STOCK_LOGIN_BGM_LIGHT, STOCK_LOGIN_BGM_DARK), CUSTOM_LOGIN_BGM) == 0,
          "partial audio keeps main custom");
    check(std::strcmp(bgm_slot_target(0x0d, 0, Theme::Classic, partial_audio,
                      STOCK_LOGIN_BGM, STOCK_LOGIN_BGM_LIGHT, STOCK_LOGIN_BGM_DARK), STOCK_LOGIN_BGM_LIGHT) == 0,
          "partial audio falls back missing light ogg to stock");
    check(std::strcmp(bgm_slot_target(0x0d, 1, Theme::Classic, partial_audio,
                      STOCK_LOGIN_BGM, STOCK_LOGIN_BGM_LIGHT, STOCK_LOGIN_BGM_DARK), CUSTOM_LOGIN_BGM_DARK) == 0,
          "partial audio keeps present dark ogg custom");

    // 4. Level naming & pack-close policy
    check(is_login_level_name("Login"), "Login matched");
    check(is_login_level_name("login"), "login matched");
    check(is_login_level_name("LOGIN_CLASSIC"), "LOGIN_CLASSIC matched");
    check(!is_login_level_name("lf1"), "world map rejected");
    check(!is_login_level_name(nullptr), "null level rejected");
    check(is_classic_login_level_name("login_classic"), "classic level recognized");
    check(!is_classic_login_level_name("login"), "modern level not classic");
    check(std::strcmp(target_level_name(Theme::Classic, full), "login_classic") == 0, "target classic level");
    check(std::strcmp(target_level_name(Theme::Classic, main_only), "login") == 0, "target modern if level missing");
    check(std::strcmp(target_level_name(Theme::Modern, full), "login") == 0, "target modern level");
    check(should_close_classic_packs("login", "login_classic"), "close classic when entering modern");
    check(should_close_classic_packs("lf1", "login_classic"), "close classic when entering world");
    check(!should_close_classic_packs("login_classic", "login_classic"), "keep classic when staying classic");
    check(should_close_modern_packs("login_classic", "login"), "close modern when entering classic");
    check(!should_close_modern_packs("login", "login"), "keep modern when staying modern");

    // 5. GameState reload policy & note text
    check(is_login_static_cam_state(0x03) && is_login_static_cam_state(0x04) && is_login_static_cam_state(0x09),
          "login/server select static camera states");
    check(!is_login_static_cam_state(0x0b) && !is_login_static_cam_state(0x0d) && !is_login_static_cam_state(0x0e),
          "charselect/world not static login cam");
    check(is_live_reload_state(0x03), "login screen (0x03) allows live reload");
    check(is_live_reload_state(0x04), "server select (0x04) allows live reload");
    check(is_live_reload_state(0x0b), "login ready (0x0b) allows live reload");
    check(is_live_reload_state(0x0d), "charselect ready allows live reload");
    check(is_live_reload_state(0x0f), "logout return allows live reload");
    check(!is_live_reload_state(0x0e), "in-world defers reload");
    check(!is_live_reload_state(0x13), "loading world defers reload");
    check(is_in_world_state(0x0e) && is_in_world_state(0x13), "in-world states recognized");
    check(std::wcsstr(build_note_text(Theme::Classic, Theme::Modern, none, 0x0b), L"not installed") != nullptr,
          "note explains missing classic files");
    check(std::wcsstr(build_note_text(Theme::Classic, Theme::Classic, full, 0x0b), L"Apply keeps open; OK closes") != nullptr,
          "note explains Apply keeps open and OK closes");
    check(std::wcsstr(build_note_text(Theme::Classic, Theme::Classic, full, 0x0e), L"next return") != nullptr,
          "note explains deferred in-world switch");
    check(!should_flush_system_config(false, false, false), "skip SaveConfiguration on clean no-op");
    check(should_flush_system_config(true, false, false), "flush SaveConfiguration when native dirty");
    check(should_flush_system_config(false, true, false), "flush SaveConfiguration when asmo changed");
    check(should_flush_system_config(false, false, true), "flush SaveConfiguration when theme changed");

    // 6. Patch encoding helpers
    unsigned char buf[16]{};
    const unsigned char* site = buf;
    const unsigned char* target_pos = buf + 0x100;
    check(write_call_rel32(buf, site, target_pos), "rel32 positive fits");
    check(buf[0] == 0xe8, "call opcode");
    int32_t rel = 0;
    std::memcpy(&rel, buf + 1, 4);
    check(rel == 0x100 - 5, "rel32 displacement exact");
    unsigned char jmp_stub[14]{};
    const uintptr_t fake_fn = 0x00007ff612345678ULL;
    emit_abs_jmp_stub(jmp_stub, reinterpret_cast<const void*>(fake_fn));
    check(jmp_stub[0] == 0xff && jmp_stub[1] == 0x25, "abs jmp opcode");
    uintptr_t decoded = 0;
    std::memcpy(&decoded, jmp_stub + 6, 8);
    check(decoded == fake_fn, "abs jmp target exact");

    // 7. Native Options layout scaling (0.8x, 1.0x, 1.125x, 1.5x) inside 459x403 system_scrollable
    for (double scale : {0.8, 1.0, 1.125, 1.5}) {
        const OptionLayout l = compute_option_layout(45.0 * scale, 45.0 * scale, 220.0 * scale, 19.0 * scale);
        check(std::fabs(l.label_x - 45.0 * scale) < 1e-6, "label x aligned");
        check(l.cb_x > l.label_x + l.label_w, "combo strictly right of label");
        check(l.cb_y >= (64.0 + 10.0) * scale, "combo clears cb_ncping bottom (64)");
        check(l.cb_x + l.cb_w <= 459.0 * scale, "combo fits inside system_scrollable width");
        check(l.note_y > l.cb_y + l.cb_h, "note strictly below combo");
        check(l.note_x + l.note_w <= 459.0 * scale, "note fits inside system_scrollable width");
        check(l.note_y + l.note_h <= 403.0 * scale, "note fits inside system_scrollable height");
    }

    // 8. All 4 shared DlgGlobalOption dialog slots present
    check(OPTION_DIALOG_IDS.size() == 4, "four option dialog slots");
    check(OPTION_DIALOG_IDS[0] == 0xf8 && OPTION_DIALOG_IDS[1] == 0x1f0
       && OPTION_DIALOG_IDS[2] == 0x1f1 && OPTION_DIALOG_IDS[3] == 0x1f2, "exact option dialog ids");

    // 9. Modern login cutscene path formatting
    char cs_path[64]{};
    check(format_cutscene_path(L"cs_login_001.seq", cs_path, sizeof(cs_path))
       && std::strcmp(cs_path, "data/CutScene/cs_login_001.seq") == 0, "format cutscene path");
    check(!format_cutscene_path(nullptr, cs_path, sizeof(cs_path)), "reject null cutscene");
    check(!format_cutscene_path(L"", cs_path, sizeof(cs_path)), "reject empty cutscene");
    check(!format_cutscene_path(L"bad\u00e9.seq", cs_path, sizeof(cs_path)), "reject non-ascii cutscene");
    check(!format_cutscene_path(L"012345678901234567890123456789.seq", cs_path, 32), "reject truncated cutscene");

    check(should_call_end_load_screen(1), "end load screen runs after successful LoadLevel");
    check(!should_call_end_load_screen(0), "skip extra end load screen after failed LoadLevel");

    check(!is_class_select_cutscene_id(10001), "Modern login flythrough 10001 is not a class cutscene");
    check(!is_class_select_cutscene_id(11000), "below Light class cutscene range");
    check(is_class_select_cutscene_id(11001), "Light WarriorM class cutscene");
    check(is_class_select_cutscene_id(11009), "Light EngineerM class cutscene");
    check(is_class_select_cutscene_id(11012), "Light ArtistF class cutscene");
    check(!is_class_select_cutscene_id(11013), "above Light class cutscene range");
    check(!is_class_select_cutscene_id(12000), "below Dark class cutscene range");
    check(is_class_select_cutscene_id(12001), "Dark WarriorM class cutscene");
    check(is_class_select_cutscene_id(12004), "Dark ScoutF class cutscene");
    check(is_class_select_cutscene_id(12012), "Dark ArtistF class cutscene");
    check(!is_class_select_cutscene_id(12013), "above Dark class cutscene range");

    std::printf(failures ? "%d failed\n" : "all login_theme checks passed\n", failures);
    return failures != 0;
}
