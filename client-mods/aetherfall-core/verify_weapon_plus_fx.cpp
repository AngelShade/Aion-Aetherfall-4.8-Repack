#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>

#include <algorithm>
#include <array>
#include <cassert>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <string>
#include <vector>

namespace {

using Ptr = void*;

std::vector<unsigned char> g_mock_game(0x1400000, 0);
std::string g_last_diag;
std::string g_mock_cfg;
bool g_mock_cfg_present = false;
bool g_mock_lobby = false;
Ptr g_mock_dialogs[0x230]{};
Ptr g_mock_self_char = nullptr;
bool g_mock_shader_null = false;

unsigned char* game() { return g_mock_game.data(); }

bool readable(const void* p, size_t n) {
    if (!p) return false;
    const auto addr = reinterpret_cast<uintptr_t>(p);
    if (addr < 0x10000) return false;
    MEMORY_BASIC_INFORMATION m{};
    if (!VirtualQuery(p, &m, sizeof(m)) || m.State != MEM_COMMIT || (m.Protect & (PAGE_GUARD | PAGE_NOACCESS))) {
        return false;
    }
    return reinterpret_cast<const unsigned char*>(p) + n <=
           static_cast<const unsigned char*>(m.BaseAddress) + m.RegionSize;
}

template <class T>
T& field(Ptr p, size_t offset) {
    return *reinterpret_cast<T*>(static_cast<unsigned char*>(p) + offset);
}

template <class T>
T& global(size_t rva) {
    return *reinterpret_cast<T*>(game() + rva);
}

template <class T>
T method(Ptr p, size_t slot) {
    return reinterpret_cast<T>((*reinterpret_cast<void***>(p))[slot / 8]);
}

template <class T>
T native(size_t rva) {
    return reinterpret_cast<T>(game() + rva);
}

void save_file(const char* name, const char* data, size_t len) {
    if (name && std::strcmp(name, "weapon-plus-diag.cfg") == 0) {
        g_last_diag.assign(data, len);
    }
}

bool read_mod_file(const char* name, char* out, DWORD& got) {
    got = 0;
    if (!g_mock_cfg_present || !name || std::strcmp(name, "weapon-plus-fx.cfg") != 0) return false;
    const size_t n = std::min(g_mock_cfg.size(), size_t(255));
    std::memcpy(out, g_mock_cfg.data(), n);
    got = static_cast<DWORD>(n);
    return true;
}

Ptr dialog(int id) {
    return (id >= 0 && id < 0x230) ? g_mock_dialogs[id] : nullptr;
}

bool shown(Ptr d) {
    return d != nullptr;
}

namespace membership_icon {
unsigned char* alloc_near() { return nullptr; }
}  // namespace membership_icon

namespace aion2_lobby {
bool visible_lobby() { return g_mock_lobby; }
}  // namespace aion2_lobby

}  // namespace

#include "weapon_plus_fx.h"

namespace {

int g_failures = 0;

void check(bool cond, const char* msg, int line) {
    if (!cond) {
        std::fprintf(stderr, "[FAIL] line %d: %s\n", line, msg);
        ++g_failures;
    }
}

#define CHECK(cond) check((cond), #cond, __LINE__)

// ---- Mock CryEngine / Game objects ----
struct MockMatFXLayer {
    void* vtbl = nullptr;
    char key[0x80]{};
    Ptr shader = nullptr;
    Ptr res = nullptr;
    uint32_t pad98 = 0;
    uint32_t pad9c = 0;
    float rgba[4]{};
    int32_t desc_08 = 0;
    int32_t desc_4c = 0;
    uint32_t col2 = 0;
};
static_assert(offsetof(MockMatFXLayer, shader) == weapon_plus_fx::logic::CA_OFF_SHADER_PTR, "shader ptr offset");

struct MockMatFXVec {
    MockMatFXLayer** arr = nullptr;
    int32_t count = 0;
    int32_t capacity = 0;
};

struct MockEventLog {
    std::vector<int> attached_slots;
    std::vector<int> detached_slots;
    std::vector<std::string> attached_effects;
    std::vector<std::string> attached_dummies;
    std::vector<std::string> added_shaders;
    std::vector<std::string> removed_shaders;
    std::vector<uint32_t> set_colors;
};

MockEventLog g_log;
uintptr_t g_mock_c3d_base = 0x50000000ull;
uintptr_t g_mock_ca_base  = 0x60000000ull;
void* g_statobj_vtbl[0x30]{};
void* g_charinst_vtbl[0x30]{};
void* g_animobj_vtbl[0x30]{};
void* g_sub_vtbl[4]{};
void* g_isys_vtbl[0x30]{};
void* g_entity_vtbl[0x60]{};
void* g_world_vtbl[0x40]{};
void* g_comp_vtbl[0x20]{};

struct MockISystem { void** vtbl = g_isys_vtbl; };
struct MockEntity  { void** vtbl = g_entity_vtbl; uint16_t tag = 0xffffu; };
struct MockComp    { void** vtbl = g_comp_vtbl; };
struct MockWorld   { void** vtbl = g_world_vtbl; };

MockISystem g_mock_isys;
MockEntity  g_mock_ent;
MockComp    g_mock_comp;
MockWorld   g_mock_world;
int g_dummy_effect_token = 1;

// Base mock weapon header supporting vtbl calls + shared backing vectors
struct MockWeaponCommon {
    void** vtbl = nullptr;
    bool has_end = true;
    bool has_front = true;
    float p_end[3] = {0.0f, -0.20f, 0.0f};
    float p_front[3] = {0.0f, -1.829f, 0.0f};
    MockMatFXVec* target_vec = nullptr;
    std::vector<MockMatFXLayer*> owned_layers;
    std::vector<MockMatFXLayer> layer_storage;
    int add_calls = 0;
    int rem_calls = 0;

    void reset_layers() {
        owned_layers.clear();
        layer_storage.clear();
        if (target_vec) {
            target_vec->arr = nullptr;
            target_vec->count = 0;
            target_vec->capacity = 0;
        }
    }
};

// Mirrors Cry3DEngine::CStatObjInstance (0x78 B) followed by test-only metadata pointer.
struct alignas(16) MockStatObj {
    unsigned char raw[0x78]{};
    MockWeaponCommon* meta = nullptr;
    MockMatFXVec vec{};
};

// Mirrors CryAnimation::CryCharInstance layout (+0x10..0x18 children, +0x338 sub).
struct alignas(16) MockCryModelState {
    unsigned char pad[0x5e0]{};
    MockMatFXVec* matfx_vec = nullptr;
    unsigned char tail[0x18]{};
};

struct alignas(16) MockCharInst {
    unsigned char raw[0x348]{};
    MockWeaponCommon* meta = nullptr;
    MockCryModelState sub{};
    MockMatFXVec vec{};
};

// Mirrors CryAnimation::CAnimObject layout (+0x10..0x18 children, +0x68..0x70 sub-elements).
struct alignas(16) MockAnimElem {
    unsigned char pad[0xa8]{};
    Ptr char_inst = nullptr;
};

struct alignas(16) MockAnimObj {
    unsigned char raw[0x80]{};
    MockWeaponCommon* meta = nullptr;
    unsigned char pad_end[8]{};
};

// Map mock weapon pointers back to MockWeaponCommon without changing object offsets.
struct WeaponBinding { Ptr obj; MockWeaponCommon* meta; };
std::vector<WeaponBinding> g_bindings;

MockWeaponCommon* find_meta(Ptr obj) {
    for (const auto& b : g_bindings) {
        if (b.obj == obj) return b.meta;
    }
    return nullptr;
}

void __cdecl mock_str_ctor(Ptr) {}
void __cdecl mock_str_clear(Ptr) {}
void __cdecl mock_str_assign(Ptr p, const char* s) {
    if (p && s) {
        std::memset(p, 0, 0x20);
        const size_t n = std::min(std::strlen(s), size_t(0x1f));
        std::memcpy(p, s, n);
    }
}
void __cdecl mock_str_dtor(Ptr) {}

Ptr mock_load_fx(Ptr, const char* name) {
    if (!name || !*name) return nullptr;
    static std::string last;
    last = name;
    g_log.attached_effects.push_back(last);
    return &g_dummy_effect_token;
}

Ptr mock_get_3dengine(Ptr) { return reinterpret_cast<Ptr>(0x77770000ull); }
uint16_t mock_entity_tag(Ptr e) { return static_cast<MockEntity*>(e)->tag; }
uint8_t mock_player_flag(Ptr) { return 5u; }
Ptr mock_world_entity(Ptr) { return &g_mock_ent; }
Ptr mock_entity_comps(Ptr) { return &g_mock_comp; }
void mock_comp_get(Ptr, int, Ptr* out) { *out = g_mock_self_char; }

int mock_get_dummy_pos(Ptr weapon, const char* name, float* out) {
    auto* m = find_meta(weapon);
    if (!m || !name || !out) return 0;
    if (std::strcmp(name, "FX_Trail_End") == 0 && m->has_end) {
        std::memcpy(out, m->p_end, 12);
        return 1;
    }
    if (std::strcmp(name, "FX_Trail_Front") == 0 && m->has_front) {
        std::memcpy(out, m->p_front, 12);
        return 1;
    }
    return 0;
}

void mock_add_shfx(Ptr weapon, int, const char* key, const char* shader, Ptr, Ptr, int, Ptr, Ptr) {
    auto* m = find_meta(weapon);
    if (!m) return;
    ++m->add_calls;
    g_log.added_shaders.emplace_back(shader ? shader : "");
    if (!m->target_vec) return;
    if (m->layer_storage.empty()) m->layer_storage.reserve(8);
    MockMatFXLayer layer{};
    if (key) {
        const size_t kn = std::min(std::strlen(key), sizeof(layer.key) - 1);
        std::memcpy(layer.key, key, kn);
    }
    layer.shader = g_mock_shader_null ? nullptr : reinterpret_cast<Ptr>(0x99990001ull);
    m->layer_storage.push_back(layer);
    m->owned_layers.clear();
    for (auto& l : m->layer_storage) m->owned_layers.push_back(&l);
    m->target_vec->arr = m->owned_layers.data();
    m->target_vec->count = static_cast<int32_t>(m->owned_layers.size());
    m->target_vec->capacity = static_cast<int32_t>(m->owned_layers.capacity());
}

void mock_rem_shfx(Ptr weapon, const char* key, Ptr) {
    auto* m = find_meta(weapon);
    if (!m) return;
    ++m->rem_calls;
    g_log.removed_shaders.emplace_back(key ? key : "");
    if (!m->target_vec || !key) return;
    m->layer_storage.erase(
        std::remove_if(m->layer_storage.begin(), m->layer_storage.end(),
                       [key](const MockMatFXLayer& l) { return std::strcmp(l.key, key) == 0; }),
        m->layer_storage.end());
    m->owned_layers.clear();
    for (auto& l : m->layer_storage) m->owned_layers.push_back(&l);
    m->target_vec->arr = m->owned_layers.empty() ? nullptr : m->owned_layers.data();
    m->target_vec->count = static_cast<int32_t>(m->owned_layers.size());
    m->target_vec->capacity = static_cast<int32_t>(m->owned_layers.capacity());
}

void mock_set_shcolor(Ptr weapon, const char* key, const uint32_t* color3, Ptr) {
    auto* m = find_meta(weapon);
    if (!m || !color3) return;
    g_log.set_colors.push_back(color3[1]);
    for (auto& l : m->layer_storage) {
        if (key && std::strcmp(l.key, key) == 0) {
            l.rgba[0] = static_cast<float>(color3[1] & 0xffu) / 255.0f;
            l.rgba[1] = static_cast<float>((color3[1] >> 8) & 0xffu) / 255.0f;
            l.rgba[2] = static_cast<float>((color3[1] >> 16) & 0xffu) / 255.0f;
            l.rgba[3] = static_cast<float>((color3[1] >> 24) & 0xffu) / 255.0f;
        }
    }
}

void mock_attach_fx(Ptr, int slot_id, Ptr params) {
    g_log.attached_slots.push_back(slot_id);
    if (params) {
        const char* dummy = static_cast<const char*>(params) + 0x08;
        g_log.attached_dummies.emplace_back(dummy);
    }
}

unsigned char mock_detach_fx(Ptr, int slot_id) {
    g_log.detached_slots.push_back(slot_id);
    return 1;
}

void install_mock_vtables() {
    auto init_wvt = [](void** vt) {
        vt[weapon_plus_fx::logic::VTBL_WEAPON_DUMMY_POS / 8]   = reinterpret_cast<void*>(&mock_get_dummy_pos);
        vt[weapon_plus_fx::logic::VTBL_WEAPON_ADD_SHFX / 8]    = reinterpret_cast<void*>(&mock_add_shfx);
        vt[weapon_plus_fx::logic::VTBL_WEAPON_REM_SHFX / 8]    = reinterpret_cast<void*>(&mock_rem_shfx);
        vt[weapon_plus_fx::logic::VTBL_WEAPON_SET_SHCOLOR / 8] = reinterpret_cast<void*>(&mock_set_shcolor);
        vt[weapon_plus_fx::logic::VTBL_WEAPON_ATTACH_FX / 8]   = reinterpret_cast<void*>(&mock_attach_fx);
        vt[weapon_plus_fx::logic::VTBL_WEAPON_DETACH_FX / 8]   = reinterpret_cast<void*>(&mock_detach_fx);
    };
    init_wvt(g_statobj_vtbl);
    init_wvt(g_charinst_vtbl);
    init_wvt(g_animobj_vtbl);
    g_sub_vtbl[0] = reinterpret_cast<void*>(static_cast<uintptr_t>(0x600710e0ull));
    g_isys_vtbl[weapon_plus_fx::logic::VTBL_ISYSTEM_3DENGINE / 8] = reinterpret_cast<void*>(&mock_get_3dengine);
    g_entity_vtbl[weapon_plus_fx::logic::VTBL_ENTITY_TAG / 8]     = reinterpret_cast<void*>(&mock_entity_tag);
    g_world_vtbl[0x1e0 / 8] = reinterpret_cast<void*>(&mock_world_entity);
    g_entity_vtbl[0xc0 / 8] = reinterpret_cast<void*>(&mock_entity_comps);
    g_comp_vtbl[0x50 / 8]   = reinterpret_cast<void*>(&mock_comp_get);

    // Wire Game.dll IAT helpers & globals in mock image.
    *reinterpret_cast<Ptr*>(game() + weapon_plus_fx::logic::RVA_IAT_STR_CTOR)   = reinterpret_cast<Ptr>(&mock_str_ctor);
    *reinterpret_cast<Ptr*>(game() + weapon_plus_fx::logic::RVA_IAT_STR_CLEAR)  = reinterpret_cast<Ptr>(&mock_str_clear);
    *reinterpret_cast<Ptr*>(game() + weapon_plus_fx::logic::RVA_IAT_STR_ASSIGN) = reinterpret_cast<Ptr>(&mock_str_assign);
    *reinterpret_cast<Ptr*>(game() + weapon_plus_fx::logic::RVA_IAT_STR_DTOR)   = reinterpret_cast<Ptr>(&mock_str_dtor);
    *reinterpret_cast<Ptr*>(game() + weapon_plus_fx::logic::RVA_ISYSTEM)        = &g_mock_isys;
    *reinterpret_cast<void***>(game() + weapon_plus_fx::logic::RVA_WORLD)       = g_world_vtbl;

    // Install jmp stub at mock RVA_LOAD_EFFECT to redirect to mock_load_fx.
    unsigned char* fx_fn = game() + weapon_plus_fx::logic::RVA_LOAD_EFFECT;
    DWORD old_prot = 0;
    VirtualProtect(fx_fn, 16, PAGE_EXECUTE_READWRITE, &old_prot);
    fx_fn[0] = 0xff; fx_fn[1] = 0x25;
    std::memset(fx_fn + 2, 0, 4);
    const uintptr_t target = reinterpret_cast<uintptr_t>(&mock_load_fx);
    std::memcpy(fx_fn + 6, &target, 8);
    FlushInstructionCache(GetCurrentProcess(), fx_fn, 14);

    // Point mock DLL bases so classify_weapon_vtable maps our mock vtable pointers accurately.
    g_mock_c3d_base = reinterpret_cast<uintptr_t>(g_statobj_vtbl) - weapon_plus_fx::logic::C3D_RVA_STATOBJ_VTBL;
    g_mock_ca_base  = reinterpret_cast<uintptr_t>(g_charinst_vtbl) - weapon_plus_fx::logic::CA_RVA_CHAR_INST_VTBL;
    g_sub_vtbl[0]   = reinterpret_cast<void*>(g_mock_ca_base + 0x710e0ull);

    weapon_plus_fx::detail::g_c3d_base.store(g_mock_c3d_base, std::memory_order_release);
    weapon_plus_fx::detail::g_c3d_mat_api_ok.store(true, std::memory_order_release);
    weapon_plus_fx::detail::g_c3d_mat_checked.store(true, std::memory_order_release);
    weapon_plus_fx::detail::g_ca_base.store(g_mock_ca_base, std::memory_order_release);
    weapon_plus_fx::detail::g_mat_api_ok.store(true, std::memory_order_release);
    weapon_plus_fx::detail::g_spine_hook_ok.store(true, std::memory_order_release);
}

void reset_telemetry() {
    g_log = {};
    g_last_diag.clear();
    g_mock_shader_null = false;
    g_mock_cfg_present = false;
    g_mock_cfg.clear();
    g_mock_lobby = false;
    weapon_plus_fx::detail::g_ui3d_attaches.store(0);
    weapon_plus_fx::detail::g_ui3d_calls.store(0);
    weapon_plus_fx::detail::g_ui3d_last_kind.store(0);
    weapon_plus_fx::detail::g_ui3d_last_mc.store(0);
    weapon_plus_fx::detail::g_ui3d_last_msh.store(0);
    weapon_plus_fx::detail::g_ui3d_last_0c.store(0);
    weapon_plus_fx::detail::g_ui3d_last_hlx.store(0);
    weapon_plus_fx::detail::g_last_cfg_check_ms.store(0);
    weapon_plus_fx::detail::refresh_config(true);
}

bool has_slot(const std::vector<int>& v, int s) {
    return std::find(v.begin(), v.end(), s) != v.end();
}

void test_pure_logic() {
    using namespace weapon_plus_fx::logic;
    CHECK(unpack_tier(0x00c2) == 6);
    CHECK(unpack_tier(0x00e0) == 7);
    CHECK(unpack_tier(0x0020) == 1);
    CHECK(unpack_tier(0x001f) == 0);

    CHECK(is_weapon_skin_id(100900233u));
    CHECK(!is_weapon_skin_id(103000000u));
    CHECK(!is_weapon_skin_id(115000734u));
    CHECK(is_shield_skin_id(115000734u));
    CHECK(is_aura_skin_id(115000734u));

    CHECK(!is_weapon_drawn_posture(0));
    CHECK(is_weapon_drawn_posture(1));
    CHECK(is_weapon_drawn_posture(7));

    const float p_end[3] = {0.0f, -0.20f, 0.0f};
    const float p_fr[3]  = {0.0f, -1.829f, 0.0f};
    const float span = compute_span_m(p_end, p_fr);
    CHECK(std::fabs(span - 1.629f) < 0.001f);
    CHECK(compute_spine_plan(true, true, 1.629f).count == 3);
    CHECK(compute_spine_plan(true, true, 0.70f).count == 2);
    CHECK(compute_spine_plan(true, true, 0.30f).count == 1);
    CHECK(compute_spine_plan(true, true, 0.10f).count == 0);

    float t = 0.0f;
    CHECK(parse_spine_dummy_t("__af_sp_25", t) && std::fabs(t - 0.25f) < 1e-6f);
    CHECK(parse_spine_dummy_t("__af_sp_50", t) && std::fabs(t - 0.50f) < 1e-6f);
    CHECK(parse_spine_dummy_t("__af_sp_75", t) && std::fabs(t - 0.75f) < 1e-6f);
    CHECK(!parse_spine_dummy_t("__af_sp_99", t));

    CHECK(compute_shield_fit_scale(0.85f) >= SHIELD_SCALE_MIN && compute_shield_fit_scale(0.85f) <= SHIELD_SCALE_MAX);
    CHECK(compute_helix_scale(0.85f, 1.629f) > 0.0f);
    CHECK(compute_helix_scale(0.85f, 0.10f) == 0.0f);

    const RuntimeConfig c1 = parse_config("enabled=1\nmat=0\nspine=1\n", 28);
    CHECK(c1.enabled && !c1.mat_enabled && c1.spine_enabled);
    const RuntimeConfig c2 = parse_config("0\n", 2);
    CHECK(!c2.enabled);

    CHECK(is_dark_fxm_name("af_plus.helix.t15_dark"));
    CHECK(!is_dark_fxm_name("af_plus.helix.t15_flow"));

    CHECK(classify_weapon_vtable(0x50000000ull + C3D_RVA_STATOBJ_VTBL, 0x50000000ull, 0x60000000ull) == WeaponObjKind::StatObjInstance);
    CHECK(classify_weapon_vtable(0x60000000ull + CA_RVA_CHAR_INST_VTBL, 0x50000000ull, 0x60000000ull) == WeaponObjKind::CharInstance);
    CHECK(classify_weapon_vtable(0x60000000ull + CA_RVA_ANIM_OBJ_VTBL,  0x50000000ull, 0x60000000ull) == WeaponObjKind::AnimObject);
    CHECK(classify_weapon_vtable(0xdeadbeefull, 0x50000000ull, 0x60000000ull) == WeaponObjKind::Unknown);

    CHECK(mat_api_ready_for_kind(WeaponObjKind::StatObjInstance, false, true));
    CHECK(!mat_api_ready_for_kind(WeaponObjKind::StatObjInstance, true, false));
    CHECK(mat_api_ready_for_kind(WeaponObjKind::CharInstance, true, false));
    CHECK(mat_api_ready_for_kind(WeaponObjKind::AnimObject, true, false));
    CHECK(!mat_api_ready_for_kind(WeaponObjKind::Unknown, true, true));

    CHECK(is_valid_matfx_vec_counts(0, 0));
    CHECK(is_valid_matfx_vec_counts(2, 4));
    CHECK(!is_valid_matfx_vec_counts(-1, 4));
    CHECK(!is_valid_matfx_vec_counts(5, 4));
    CHECK(!is_valid_matfx_vec_counts(65, 65));

    CHECK(ui3d_should_count_attach(1, 1, true));
    CHECK(!ui3d_should_count_attach(1, 0, true));
    CHECK(!ui3d_should_count_attach(0, 0, true));
    CHECK(!ui3d_should_count_attach(1, 1, false));
}

void test_statobj_charinst_animobj() {
    using namespace weapon_plus_fx::logic;
    g_bindings.clear();

    // 1. Static .cgf weapon: Cry3DEngine::CStatObjInstance (0x78 B, +0x68 = -1, +0x70 = 0!)
    MockStatObj stat{};
    MockWeaponCommon stat_meta{};
    stat_meta.vtbl = g_statobj_vtbl;
    stat_meta.target_vec = &stat.vec;
    *reinterpret_cast<void***>(stat.raw) = g_statobj_vtbl;
    *reinterpret_cast<Ptr*>(stat.raw + C3D_OFF_STATOBJ_MATFX_VEC) = &stat.vec;
    *reinterpret_cast<uint32_t*>(stat.raw + C3D_OFF_STATOBJ_PART_MASK) = 0xffffffffu;
    *reinterpret_cast<uint32_t*>(stat.raw + C3D_OFF_STATOBJ_PART_MASK + 4) = 0xffffffffu;
    *reinterpret_cast<uint32_t*>(stat.raw + C3D_OFF_STATOBJ_FLAGS) = 0u;
    g_bindings.push_back({&stat, &stat_meta});

    unsigned char equip_rec[0x88]{};
    const float base_scale = 0.85f;
    std::memcpy(equip_rec + OFF_EQUIP_REC_SCALE, &base_scale, sizeof(base_scale));

    reset_telemetry();
    CHECK(weapon_plus_fx::detail::classify_weapon_obj(&stat) == WeaponObjKind::StatObjInstance);

    weapon_plus_fx::detail::DiagEvent ev{};
    CHECK(weapon_plus_fx::detail::apply_to_weapon(game(), &stat, equip_rec, 0, 100900233u, 0x00c2u, 0xffffu, 5u, true, &ev, false));
    CHECK(ev.obj_kind == static_cast<int>(WeaponObjKind::StatObjInstance));
    CHECK(ev.mat_cnt == 1 && ev.mat_sh == 1);
    CHECK(ev.sub_vec_ok == 1 && ev.sub_vec_sz == 1 && ev.sub_vec_cap >= 1);
    CHECK(weapon_plus_fx::detail::g_ui3d_attaches.load() == 1);
    CHECK(weapon_plus_fx::detail::g_ui3d_last_0c.load() == 0);
    CHECK(weapon_plus_fx::detail::g_ui3d_last_hlx.load() == 0);
    CHECK(g_log.attached_slots.empty());  // UI3DView keeps Layer A only, zero Layer B/dark/void!
    CHECK(g_log.added_shaders.size() == 1 && g_log.added_shaders[0] == "AIONFXGlow_Post");

    // +20 weapon adds 2 layers (AIONFXGlow_Post + AIONFXStatusShock)
    stat_meta.reset_layers();
    reset_telemetry();
    ev = {};
    CHECK(weapon_plus_fx::detail::apply_to_weapon(game(), &stat, equip_rec, 0, 100900233u, 0x00e0u, 0xffffu, 5u, true, &ev, false));
    CHECK(ev.mat_cnt == 2 && ev.mat_sh == 1);
    CHECK(weapon_plus_fx::detail::g_ui3d_attaches.load() == 1);

    // Null shader returned by EF_LoadShader must NOT count as attached in UI3DView!
    stat_meta.reset_layers();
    reset_telemetry();
    g_mock_shader_null = true;
    ev = {};
    CHECK(!weapon_plus_fx::detail::apply_to_weapon(game(), &stat, equip_rec, 0, 100900233u, 0x00c2u, 0xffffu, 5u, true, &ev, false));
    CHECK(ev.mat_cnt == 1 && ev.mat_sh == 0);
    CHECK(weapon_plus_fx::detail::g_ui3d_attaches.load() == 0);

    // Corrupted MatFXInfoVec (count > capacity) must be rejected safely!
    stat.vec.count = 10;
    stat.vec.capacity = 4;
    int bad_cnt = 0, bad_sh = 0;
    weapon_plus_fx::detail::inspect_mesh_layers(&stat, WeaponObjKind::StatObjInstance, bad_cnt, bad_sh);
    CHECK(bad_cnt == 0 && bad_sh == 0);
    stat_meta.reset_layers();

    // Unknown vtable must never invoke AddShaderFX/RemShaderFX!
    void* fake_vtbl[0x30]{};
    fake_vtbl[VTBL_WEAPON_ADD_SHFX / 8] = reinterpret_cast<void*>(&mock_add_shfx);
    fake_vtbl[VTBL_WEAPON_REM_SHFX / 8] = reinterpret_cast<void*>(&mock_rem_shfx);
    fake_vtbl[VTBL_WEAPON_DETACH_FX / 8] = reinterpret_cast<void*>(&mock_detach_fx);
    fake_vtbl[VTBL_WEAPON_DUMMY_POS / 8] = reinterpret_cast<void*>(&mock_get_dummy_pos);
    struct { void** vtbl; } unk{fake_vtbl};
    MockWeaponCommon unk_meta{};
    g_bindings.push_back({&unk, &unk_meta});
    reset_telemetry();
    CHECK(weapon_plus_fx::detail::classify_weapon_obj(&unk) == WeaponObjKind::Unknown);
    CHECK(!weapon_plus_fx::detail::apply_to_weapon(game(), &unk, equip_rec, 0, 100900233u, 0x00c2u, 0xffffu, 5u, true, nullptr, false));
    CHECK(unk_meta.add_calls == 0 && unk_meta.rem_calls == 0);

    // If Cry3DEngine guard failed (g_c3d_mat_api_ok=false), StatObjInstance must NOT call AddShaderFX/RemShaderFX!
    stat_meta.add_calls = 0;
    stat_meta.rem_calls = 0;
    weapon_plus_fx::detail::g_c3d_mat_api_ok.store(false, std::memory_order_release);
    reset_telemetry();
    CHECK(!weapon_plus_fx::detail::apply_to_weapon(game(), &stat, equip_rec, 0, 100900233u, 0x00c2u, 0xffffu, 5u, true, nullptr, false));
    CHECK(stat_meta.add_calls == 0 && stat_meta.rem_calls == 0);
    weapon_plus_fx::detail::g_c3d_mat_api_ok.store(true, std::memory_order_release);

    // 2. Animated CryCharInstance (vtbl 0x1aa328, +0x338 -> +0x5e0, garbage at +0x68/+0x70!)
    MockCharInst ci{};
    MockWeaponCommon ci_meta{};
    ci_meta.vtbl = g_charinst_vtbl;
    ci_meta.target_vec = &ci.vec;
    ci.sub.matfx_vec = &ci.vec;
    *reinterpret_cast<void***>(ci.sub.pad) = g_sub_vtbl;
    *reinterpret_cast<void***>(ci.raw) = g_charinst_vtbl;
    *reinterpret_cast<Ptr*>(ci.raw + CA_OFF_MODEL_SUB) = &ci.sub;
    *reinterpret_cast<uint64_t*>(ci.raw + 0x68) = 0xdeadbeefdeadbeefull;  // must NEVER be dereferenced!
    *reinterpret_cast<uint64_t*>(ci.raw + 0x70) = 0xfeedfacefeedfaceull;
    g_bindings.push_back({&ci, &ci_meta});

    reset_telemetry();
    ev = {};
    CHECK(weapon_plus_fx::detail::apply_to_weapon(game(), &ci, equip_rec, 0, 100900233u, 0x00c2u, 0xffffu, 5u, true, &ev, false));
    CHECK(ev.obj_kind == static_cast<int>(WeaponObjKind::CharInstance));
    CHECK(ev.mat_cnt == 1 && ev.mat_sh == 1 && ev.root_sub == 1 && ev.sub_vt0 == 0x710e0);
    CHECK(weapon_plus_fx::detail::g_ui3d_attaches.load() == 1);

    // 3. Compound CAnimObject (vtbl 0x1b2708, +0x68..+0x70 -> elem+0xa8 -> CryCharInstance)
    //    Ensure weapon_plus_fx::detail::g_ca_base resolves it without crashing.
    MockAnimObj ao{};
    MockWeaponCommon ao_meta{};
    MockAnimElem elem{};
    ci_meta.reset_layers();
    elem.char_inst = &ci;
    Ptr elem_arr[1] = {&elem};
    ao_meta.vtbl = g_animobj_vtbl;
    ao_meta.target_vec = &ci.vec;
    *reinterpret_cast<void***>(ao.raw) = g_animobj_vtbl;
    *reinterpret_cast<Ptr**>(ao.raw + 0x68) = elem_arr;
    *reinterpret_cast<Ptr**>(ao.raw + 0x70) = elem_arr + 1;
    g_bindings.push_back({&ao, &ao_meta});

    // Align mock_animobj_vtbl offset relative to g_ca_base? In unit test, verify directly via inspect_mesh_layers with AnimObject kind.
    mock_add_shfx(&ao, 0, MAT_LAYER_KEY_1, "AIONFXGlow_Post", nullptr, nullptr, 0, nullptr, nullptr);
    int ao_cnt = 0, ao_sh = 0;
    weapon_plus_fx::detail::inspect_mesh_layers(&ao, WeaponObjKind::AnimObject, ao_cnt, ao_sh);
    CHECK(ao_cnt == 1 && ao_sh == 1);

    // 4. Dual-wield + shield + Wardrobe (dialog 0x110 enchant=0 fallback) + Companion mismatch + Inspect explicit enchant
    stat_meta.reset_layers();
    MockStatObj off_stat{};
    MockWeaponCommon off_meta{};
    off_meta.vtbl = g_statobj_vtbl;
    off_meta.target_vec = &off_stat.vec;
    *reinterpret_cast<void***>(off_stat.raw) = g_statobj_vtbl;
    *reinterpret_cast<Ptr*>(off_stat.raw + C3D_OFF_STATOBJ_MATFX_VEC) = &off_stat.vec;
    *reinterpret_cast<uint32_t*>(off_stat.raw + C3D_OFF_STATOBJ_PART_MASK) = 0xffffffffu;
    g_bindings.push_back({&off_stat, &off_meta});

    unsigned char equip_rec_off[0x88]{};
    std::memcpy(equip_rec_off + OFF_EQUIP_REC_SCALE, &base_scale, sizeof(base_scale));
    *reinterpret_cast<Ptr*>(equip_rec + OFF_EQUIP_INST_FALLBACK) = &stat;
    *reinterpret_cast<Ptr*>(equip_rec_off + OFF_EQUIP_INST_FALLBACK) = &off_stat;

    unsigned char model[0x300]{};
    *reinterpret_cast<Ptr*>(model + OFF_MODEL_SLOT_MAIN) = equip_rec;
    *reinterpret_cast<Ptr*>(model + OFF_MODEL_SLOT_OFF)  = equip_rec_off;

    unsigned char self_char[0x1300]{};
    std::memset(self_char + OFF_CHAR_LOOK, 0x42, 0x3e);
    const uint16_t main_ench = 0x00c2u;  // +15 (tier 6)
    const uint16_t off_ench  = 0x00a2u;  // +12 (tier 5)
    std::memcpy(self_char + OFF_PLAYER_ENCHANT_0, &main_ench, 2);
    std::memcpy(self_char + OFF_PLAYER_ENCHANT_0 + OFF_PLAYER_HAND_STRIDE, &off_ench, 2);
    *reinterpret_cast<Ptr*>(self_char + OFF_PLAYER_ENTITY) = &g_mock_ent;
    *reinterpret_cast<Ptr*>(self_char + OFF_PLAYER_MODEL)  = model;
    g_mock_self_char = self_char;

    unsigned char ui3d[0x500]{};
    unsigned char dlg110[0x550]{};
    *reinterpret_cast<Ptr*>(dlg110 + 0x528) = ui3d;
    *reinterpret_cast<Ptr*>(game() + RVA_DIALOGS + DIALOG_ITEM_PREVIEW * 8) = dlg110;
    *reinterpret_cast<Ptr*>(ui3d + OFF_UI3D_MODEL) = model;
    std::memset(ui3d + OFF_UI3D_LOOK, 0x42, 0x3e);  // matches self_char (Wardrobe!)
    *reinterpret_cast<uint32_t*>(ui3d + OFF_UI3D_GEAR) = 100900233u;
    *reinterpret_cast<uint32_t*>(ui3d + OFF_UI3D_ENCHANT) = 0u;  // Wardrobe sends 0!
    *reinterpret_cast<uint32_t*>(ui3d + OFF_UI3D_GEAR + OFF_PLAYER_HAND_STRIDE) = 115000734u;  // shield!
    *reinterpret_cast<uint32_t*>(ui3d + OFF_UI3D_ENCHANT + OFF_PLAYER_HAND_STRIDE) = 0u;

    reset_telemetry();
    weapon_plus_fx::detail::on_ui3dview_gear(ui3d);
    CHECK(weapon_plus_fx::detail::g_ui3d_attaches.load() == 2);  // both main weapon + offhand shield attached Layer A!
    CHECK(g_log.attached_slots.empty());  // zero particles/dark in UI3DView!
    CHECK(g_last_diag.find("ui3d_attaches=2") != std::string::npos);
    CHECK(g_last_diag.find("/k:st/mc:1/msh:1/0c:0/hlx:0/sp:") != std::string::npos);

    // Companion Pull (different look in dialog 0x110) must NOT inherit player's enchant!
    stat_meta.reset_layers();
    off_meta.reset_layers();
    std::memset(ui3d + OFF_UI3D_LOOK, 0x77, 0x3e);
    reset_telemetry();
    weapon_plus_fx::detail::on_ui3dview_gear(ui3d);
    CHECK(weapon_plus_fx::detail::g_ui3d_attaches.load() == 0);

    // Inspect / Character Info (explicit enchant in ui3d+0x498, NOT dialog 0x110) must attach!
    *reinterpret_cast<Ptr*>(game() + RVA_DIALOGS + DIALOG_ITEM_PREVIEW * 8) = nullptr;
    *reinterpret_cast<uint32_t*>(ui3d + OFF_UI3D_ENCHANT) = 0x00c2u;
    *reinterpret_cast<uint32_t*>(ui3d + OFF_UI3D_ENCHANT + OFF_PLAYER_HAND_STRIDE) = 0x0082u;  // +9 (tier 4)
    reset_telemetry();
    weapon_plus_fx::detail::on_ui3dview_gear(ui3d);
    CHECK(weapon_plus_fx::detail::g_ui3d_attaches.load() == 2);

    // 5. In-world shield (115000734): base slot 0x0c ONLY (no spine, no tip, no helix, no dark/void)
    off_meta.reset_layers();
    reset_telemetry();
    CHECK(weapon_plus_fx::detail::apply_to_weapon(game(), &off_stat, equip_rec_off, 1, 115000734u, 0x00c2u, 0xffffu, 5u, false, nullptr, true));
    CHECK(g_log.attached_slots.size() == 1 && g_log.attached_slots[0] == WEAPON_SLOT_ADDITIVE);

    // 6. Sheathed dark-cloak suppression vs drawn weapon in-world
    stat_meta.reset_layers();
    reset_telemetry();
    CHECK(weapon_plus_fx::detail::apply_to_weapon(game(), &stat, equip_rec, 0, 100900233u, 0x00c2u, 0xffffu, 5u, false, nullptr, false));
    CHECK(has_slot(g_log.attached_slots, WEAPON_SLOT_ADDITIVE));
    CHECK(has_slot(g_log.attached_slots, WEAPON_SLOT_HELIX));
    CHECK(has_slot(g_log.attached_slots, WEAPON_SLOT_TIP));
    CHECK(!has_slot(g_log.attached_slots, WEAPON_SLOT_DARK));
    CHECK(!has_slot(g_log.attached_slots, WEAPON_SLOT_VOID_BASE));

    stat_meta.reset_layers();
    reset_telemetry();
    CHECK(weapon_plus_fx::detail::apply_to_weapon(game(), &stat, equip_rec, 0, 100900233u, 0x00c2u, 0xffffu, 5u, false, nullptr, true));
    CHECK(has_slot(g_log.attached_slots, WEAPON_SLOT_DARK));
    CHECK(has_slot(g_log.attached_slots, WEAPON_SLOT_VOID_BASE));
    CHECK(has_slot(g_log.attached_slots, WEAPON_SLOT_VOID_TIP));
}

// ---- Read-only PE loader for live Game.dll / CryAnimation.dll / Cry3DEngine.dll byte-guards ----
struct PeView {
    std::vector<unsigned char> file;
    uint64_t image_base = 0;
    std::vector<IMAGE_SECTION_HEADER> sections;

    bool load(const std::string& path) {
        std::ifstream f(path, std::ios::binary | std::ios::ate);
        if (!f) return false;
        const auto sz = f.tellg();
        if (sz <= 0) return false;
        file.resize(static_cast<size_t>(sz));
        f.seekg(0);
        f.read(reinterpret_cast<char*>(file.data()), sz);
        if (file.size() < sizeof(IMAGE_DOS_HEADER)) return false;
        const auto* dos = reinterpret_cast<const IMAGE_DOS_HEADER*>(file.data());
        if (dos->e_magic != IMAGE_DOS_SIGNATURE) return false;
        if (static_cast<size_t>(dos->e_lfanew) + sizeof(IMAGE_NT_HEADERS64) > file.size()) return false;
        const auto* nt = reinterpret_cast<const IMAGE_NT_HEADERS64*>(file.data() + dos->e_lfanew);
        if (nt->Signature != IMAGE_NT_SIGNATURE || nt->OptionalHeader.Magic != IMAGE_NT_OPTIONAL_HDR64_MAGIC) return false;
        image_base = nt->OptionalHeader.ImageBase;
        const auto* sec = IMAGE_FIRST_SECTION(nt);
        sections.assign(sec, sec + nt->FileHeader.NumberOfSections);
        return true;
    }

    const unsigned char* at_rva(size_t rva, size_t len) const {
        for (const auto& s : sections) {
            const size_t start = s.VirtualAddress;
            const size_t span = std::max(s.Misc.VirtualSize, s.SizeOfRawData);
            if (rva >= start && rva + len <= start + span) {
                const size_t off = s.PointerToRawData + (rva - start);
                if (off + len <= file.size()) return file.data() + off;
            }
        }
        return nullptr;
    }

    bool match_bytes(size_t rva, const unsigned char* exp, size_t len) const {
        const auto* p = at_rva(rva, len);
        return p && std::memcmp(p, exp, len) == 0;
    }

    bool match_vtbl(size_t vtbl_rva, size_t slot_off, size_t exp_fn_rva) const {
        const auto* p = at_rva(vtbl_rva + slot_off, sizeof(uint64_t));
        if (!p) return false;
        uint64_t val = 0;
        std::memcpy(&val, p, sizeof(val));
        return val == image_base + exp_fn_rva;
    }
};

void test_live_dll_guards(const std::string& bin64_dir) {
    using namespace weapon_plus_fx::logic;
    PeView g, ca, c3d;
    CHECK(g.load(bin64_dir + "\\Game.dll"));
    CHECK(ca.load(bin64_dir + "\\CryAnimation.dll"));
    CHECK(c3d.load(bin64_dir + "\\Cry3DEngine.dll"));

    // Game.dll hooks & helpers
    CHECK(g.match_bytes(RVA_HOOK_WEAPON_FX, SIG_HOOK_WEAPON_FX.data(), SIG_HOOK_WEAPON_FX.size()));
    CHECK(g.match_bytes(RVA_HOOK_TRAIL_WARP, SIG_HOOK_TRAIL_WARP.data(), SIG_HOOK_TRAIL_WARP.size()));
    CHECK(g.match_bytes(RVA_HOOK_UI3DVIEW, SIG_HOOK_UI3DVIEW.data(), SIG_HOOK_UI3DVIEW.size()));
    CHECK(g.match_bytes(RVA_HOOK_CUSTOMIZE, SIG_HOOK_CUSTOMIZE.data(), SIG_HOOK_CUSTOMIZE.size()));
    CHECK(g.match_bytes(RVA_HOOK_SELCHAR, SIG_HOOK_SELCHAR.data(), SIG_HOOK_SELCHAR.size()));
    CHECK(g.match_bytes(RVA_HOOK_APPLYEQUIP, SIG_HOOK_APPLYEQUIP.data(), SIG_HOOK_APPLYEQUIP.size()));
    CHECK(g.match_bytes(RVA_HOOK_CHARSEL_PED, SIG_HOOK_CHARSEL_PED.data(), SIG_HOOK_CHARSEL_PED.size()));
    CHECK(g.match_bytes(RVA_LOAD_EFFECT, SIG_LOAD_EFFECT.data(), SIG_LOAD_EFFECT.size()));
    CHECK(g.match_bytes(RVA_SLOT_FLAG_HELPER, SIG_SLOT_FLAG.data(), SIG_SLOT_FLAG.size()));
    CHECK(g.match_bytes(0x267555, SIG_ISYSTEM_LOAD.data(), SIG_ISYSTEM_LOAD.size()));
    CHECK(g.match_bytes(0x2675e3, SIG_STR_CTOR.data(), SIG_STR_CTOR.size()));
    CHECK(g.match_bytes(0x2675fd, SIG_STR_CLEAR.data(), SIG_STR_CLEAR.size()));
    CHECK(g.match_bytes(0x26764b, SIG_STR_ASSIGN.data(), SIG_STR_ASSIGN.size()));
    CHECK(g.match_bytes(0x2676e5, SIG_STR_DTOR.data(), SIG_STR_DTOR.size()));
    CHECK(g.match_bytes(0x2676c1, SIG_VTBL_160.data(), SIG_VTBL_160.size()));
    CHECK(g.match_bytes(0x267dc2, SIG_VTBL_168.data(), SIG_VTBL_168.size()));
    CHECK(g.match_bytes(0x265b63, SIG_VTBL_100.data(), SIG_VTBL_100.size()));

    // CryAnimation.dll signatures & vtables
    CHECK(ca.match_bytes(CA_RVA_SPINE_HOOK, SIG_CA_SPINE_HOOK.data(), SIG_CA_SPINE_HOOK.size()));
    CHECK(ca.match_bytes(CA_RVA_ADD_SHADER_FX, SIG_CA_ADD_SHFX.data(), SIG_CA_ADD_SHFX.size()));
    CHECK(ca.match_bytes(CA_RVA_REM_SHADER_FX, SIG_CA_REM_SHFX.data(), SIG_CA_REM_SHFX.size()));
    CHECK(ca.match_bytes(CA_RVA_SET_FX_COLOR, SIG_CA_SET_SHCOLOR.data(), SIG_CA_SET_SHCOLOR.size()));
    CHECK(ca.match_bytes(CA_RVA_SUB_CHECK_NEG, SIG_CA_SUB_CHECK_NEG.data(), SIG_CA_SUB_CHECK_NEG.size()));
    CHECK(ca.match_vtbl(CA_RVA_CHAR_INST_VTBL, VTBL_WEAPON_ADD_SHFX, CA_RVA_ADD_SHADER_FX));
    CHECK(ca.match_vtbl(CA_RVA_CHAR_INST_VTBL, VTBL_WEAPON_REM_SHFX, CA_RVA_REM_SHADER_FX));
    CHECK(ca.match_vtbl(CA_RVA_CHAR_INST_VTBL, VTBL_WEAPON_SET_SHCOLOR, CA_RVA_SET_FX_COLOR));
    CHECK(ca.match_vtbl(CA_RVA_ANIM_OBJ_VTBL, VTBL_WEAPON_ADD_SHFX, 0x16dad0));
    CHECK(ca.match_vtbl(CA_RVA_ANIM_OBJ_VTBL, VTBL_WEAPON_REM_SHFX, 0x16dc70));
    CHECK(ca.match_vtbl(CA_RVA_ANIM_OBJ_VTBL, VTBL_WEAPON_SET_SHCOLOR, 0x16dfc0));

    // Cry3DEngine.dll CStatObjInstance signatures & vtable
    CHECK(c3d.match_bytes(C3D_RVA_STATOBJ_ADD_SHFX, SIG_C3D_STATOBJ_ADD_SHFX.data(), SIG_C3D_STATOBJ_ADD_SHFX.size()));
    CHECK(c3d.match_bytes(C3D_RVA_STATOBJ_REM_SHFX, SIG_C3D_STATOBJ_REM_SHFX.data(), SIG_C3D_STATOBJ_REM_SHFX.size()));
    CHECK(c3d.match_bytes(C3D_RVA_STATOBJ_SET_COLOR, SIG_C3D_STATOBJ_SET_COLOR.data(), SIG_C3D_STATOBJ_SET_COLOR.size()));
    CHECK(c3d.match_bytes(C3D_RVA_STATOBJ_DRAW, SIG_C3D_STATOBJ_DRAW.data(), SIG_C3D_STATOBJ_DRAW.size()));
    CHECK(c3d.match_vtbl(C3D_RVA_STATOBJ_VTBL, VTBL_WEAPON_ADD_SHFX, C3D_RVA_STATOBJ_ADD_SHFX));
    CHECK(c3d.match_vtbl(C3D_RVA_STATOBJ_VTBL, VTBL_WEAPON_REM_SHFX, C3D_RVA_STATOBJ_REM_SHFX));
    CHECK(c3d.match_vtbl(C3D_RVA_STATOBJ_VTBL, VTBL_WEAPON_SET_SHCOLOR, C3D_RVA_STATOBJ_SET_COLOR));
    CHECK(c3d.match_vtbl(C3D_RVA_STATOBJ_VTBL, 0x50, C3D_RVA_STATOBJ_DRAW));
}

}  // namespace

int main(int argc, char** argv) {
    install_mock_vtables();
    test_pure_logic();
    test_statobj_charinst_animobj();
    if (argc >= 2 && argv[1] && *argv[1]) {
        test_live_dll_guards(argv[1]);
        std::printf("Live PE guards checked against %s\n", argv[1]);
    }
    if (g_failures != 0) {
        std::fprintf(stderr, "FAILED: %d check(s) failed\n", g_failures);
        return 1;
    }
    std::printf("OK: all weapon_plus_fx unit, mock-runtime, and PE byte-guard checks passed.\n");
    return 0;
}
