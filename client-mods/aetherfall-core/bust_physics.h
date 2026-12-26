// Real-time bust spring-damper physics for Aion 4.8 NA x64 (included by aetherfall_core.cpp).
//
// Why this exists:
//   CryAnimation.dll's .phy cloth/hair solver (0x48ba4..0x4922e) operates on parent-child bone
//   chains using squared segment lengths (0x48f1a / 0x48fe2). Female bust bones (L_Bust / R_Bust
//   in lf.cgf & df.cgf) are leaf bones with zero children, so .phy files cannot simulate them.
//
// How it works (zero Game.dll / CryAnimation.dll disk patches; zero heap churn):
//   1. Guards exact CryAnimation.dll vtable/function RVAs and 16-byte prologues on load.
//   2. Hooks CryCharInstance::vtable (0x1aa328):
//        - slot[0x568] SetBoneScalesAndTrans (0xede80): captures BodyTypes.xml baseline L_Bust /
//          R_Bust scale & trans factors whenever Aion applies character appearance customization.
//        - slot[0x050] Draw (0xf2840): runs every visible frame for both UI3DView (Character
//          Creation, Plastic Surgery, Wardrobe) and world PlayerChars.
//   3. Evaluates a bounded 3D damped spring-oscillator driven by:
//        - World linear acceleration (rParams->vPos: walk, run, strafe, jump, land, knockback, glide)
//        - World angular yaw acceleration (rParams->pMatrix: turning in place, pedestal rotation)
//        - Model-space Spine1 animation motion (pose+0x60[Spine1]: idle weight shifts, melee swings,
//          spell casts, emotes, crouching, flying transitions)
//        - Gentle continuous breathing rhythm (~0.30 Hz) so the chest never looks frozen
//      Amplitude scales smoothly with the character's Chest slider (neutral 1.0 => 0.0 amplitude),
//      keeping flat/male/default characters completely untouched.
//   4. Writes displaced bone scales via SetBoneScaleById (0x64970), displaced bone trans factors
//      via SetBoneTransOnJoint (0xd9780), and refreshes absolute pose via MarkDirty (0x64c20).
//
// Disable at runtime via environment variable AETHERFALL_DISABLE_BUST_PHYSICS=1.
#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstdlib>
#include <cstring>

#ifndef BUST_PHYSICS_LOGIC_ONLY
// Read-only telemetry:
//   [0] state (0=idle/waiting, 1=installed, 2=disabled_by_env, 3=refused_bytes)
//   [1] tracked active actor count
//   [2] SetBoneScalesAndTrans hook calls observing L_Bust/R_Bust
//   [3] Draw physics step evaluations
//   [4] Native bone writes (SetBoneScaleById/SetBoneTransOnJoint/MarkDirty batches)
//   [5] Stale/invalidated slot evictions
extern "C" __declspec(dllexport) volatile uintptr_t AetherfallBustPhysicsDiagnostics[6] = {0, 0, 0, 0, 0, 0};
#endif

namespace bust_physics {

namespace logic {

// Verified CryAnimation.dll (ImageBase 0x10000000, TimeDateStamp 0x561c76c5) RVAs & slots.
constexpr size_t RVA_CHAR_INST_VTBL            = 0x1aa328;
constexpr size_t VTBL_SLOT_DRAW                = 0x050;
constexpr size_t VTBL_SLOT_SET_BONE_SCALES     = 0x568;

constexpr size_t RVA_SET_BONE_SCALES           = 0xede80;
constexpr size_t RVA_DRAW                      = 0xf2840;
constexpr size_t RVA_SET_BONE_SCALE_BY_ID      = 0x64970;
constexpr size_t RVA_SET_BONE_TRANS_BY_NAME    = 0x64b20;
constexpr size_t RVA_SET_BONE_TRANS_ON_JOINT   = 0xd9780;
constexpr size_t RVA_MARK_DIRTY                = 0x64c20;
constexpr size_t RVA_GET_BONE_ID               = 0x34060;

// Exact 16-byte prologues verified against live CryAnimation.dll.
constexpr std::array<unsigned char, 16> SIG_SET_BONE_SCALES = {
    0x48, 0x83, 0xec, 0x38, 0x48, 0x89, 0x5c, 0x24, 0x48, 0x48, 0x8b, 0x5a, 0x08, 0x48, 0x89, 0x74
};
constexpr std::array<unsigned char, 16> SIG_DRAW = {
    0x48, 0x8b, 0xc4, 0x48, 0x81, 0xec, 0x88, 0x01, 0x00, 0x00, 0x48, 0x89, 0x58, 0x08, 0x48, 0x89
};
constexpr std::array<unsigned char, 16> SIG_SET_BONE_SCALE_BY_ID = {
    0x4c, 0x8b, 0xdc, 0x48, 0x83, 0xec, 0x38, 0x85, 0xd2, 0x49, 0x89, 0x5b, 0x10, 0x49, 0x89, 0x73
};
constexpr std::array<unsigned char, 16> SIG_SET_BONE_TRANS_BY_NAME = {
    0x48, 0x83, 0xec, 0x38, 0x48, 0x89, 0x5c, 0x24, 0x40, 0x48, 0x89, 0x6c, 0x24, 0x48, 0x48, 0x8b
};
constexpr std::array<unsigned char, 16> SIG_SET_BONE_TRANS_ON_JOINT = {
    0x48, 0x83, 0xec, 0x18, 0x8b, 0x41, 0x74, 0xf3, 0x0f, 0x10, 0x02, 0xf3, 0x0f, 0x10, 0x25, 0x6d
};
constexpr std::array<unsigned char, 16> SIG_MARK_DIRTY = {
    0x48, 0x83, 0xec, 0x68, 0x48, 0x83, 0x79, 0x50, 0x00, 0x48, 0x89, 0xbc, 0x24, 0x88, 0x00, 0x00
};
constexpr std::array<unsigned char, 16> SIG_GET_BONE_ID = {
    0x48, 0x83, 0xec, 0x38, 0x48, 0x85, 0xd2, 0x48, 0x89, 0x5c, 0x24, 0x40, 0x48, 0x89, 0x6c, 0x24
};

// Verified CryCharInstance / CSkeletonPose / SRendParams offsets.
constexpr size_t OFF_INST_POSE        = 0x338;
constexpr size_t OFF_POSE_JOINTS      = 0x48;
constexpr size_t OFF_POSE_BONE_COUNT  = 0x50;
constexpr size_t OFF_POSE_MATRICES    = 0x60;   // 0x40-byte column-major matrices (+0x30..+0x38 translation)
constexpr size_t OFF_POSE_SCALES      = 0x538;  // 16-byte entries: float x,y,z; uint32 nonIdentity
constexpr size_t OFF_POSE_SCALE_READY = 0x540;
constexpr size_t OFF_POSE_SKEL_BEGIN  = 0x568;
constexpr size_t OFF_POSE_SKEL_END    = 0x570;
constexpr size_t OFF_HOLDER_SKEL      = 0x20;
constexpr size_t OFF_SKEL_PARENT_REF  = 0xd0;

constexpr size_t JOINT_STRIDE         = 0xa0;
constexpr size_t MATRIX_STRIDE        = 0x40;
constexpr size_t OFF_MAT_TRANS        = 0x30;

constexpr size_t OFF_RPARAMS_POS      = 0x00;   // Vec3 vPos
constexpr size_t OFF_RPARAMS_MATRIX   = 0x80;   // const float* pMatrix (may be null)

// BoneScaleAndTrans list layout (0xede80): vector<Entry> at +0x08/+0x10 and +0x28/+0x30, stride 0x2c.
constexpr size_t OFF_LIST_SCALES_B    = 0x08;
constexpr size_t OFF_LIST_SCALES_E    = 0x10;
constexpr size_t OFF_LIST_TRANS_B     = 0x28;
constexpr size_t OFF_LIST_TRANS_E     = 0x30;
constexpr size_t ENTRY_STRIDE         = 0x2c;
constexpr size_t ENTRY_NAME_LEN       = 0x20;
constexpr size_t MAX_LIST_ENTRIES     = 256;

constexpr float PI_F      = 3.14159265358979323846f;
constexpr float TWO_PI_F  = 6.28318530717958647692f;

inline float clampf(float v, float lo, float hi) {
    return v < lo ? lo : (v > hi ? hi : v);
}

inline bool finite3(const float v[3]) {
    return std::isfinite(v[0]) && std::isfinite(v[1]) && std::isfinite(v[2]);
}

inline float wrap_pi(float a) {
    while (a > PI_F) a -= TWO_PI_F;
    while (a < -PI_F) a += TWO_PI_F;
    return a;
}

// Realistic superlinear amplitude scaling from BodyTypes.xml scale factors (mass ~ size^2..3):
//   - flat / neutral / male (<= 1.05x): 0.00 (completely inert)
//   - small (1.35x):                    ~0.06 (tight, barely moves)
//   - modest-medium (1.65x):            ~0.22 (subtle natural firmness)
//   - full (2.00x):                     ~0.51 (clearly bouncy)
//   - large (2.25x):                    ~0.80 (heavy & very bouncy)
//   - huge (>= 2.40x):                   1.00 (full dramatic round bounce)
inline float compute_amplitude(const float base_scale_l[3], const float base_scale_r[3]) {
    const float peak = std::max(
        std::max(base_scale_l[0], base_scale_l[1]),
        std::max(base_scale_r[0], base_scale_r[1]));
    if (!std::isfinite(peak) || peak <= 1.05f) return 0.0f;
    const float t = clampf((peak - 1.0f) / 1.4f, 0.0f, 1.0f);
    return t * t;
}

struct SpringState {
    bool initialized = false;
    float phase = 0.0f;  // continuous breathing accumulator (radians)

    // Previous kinematic samples.
    float prev_wpos[3] = {0.0f, 0.0f, 0.0f};
    float prev_wvel[3] = {0.0f, 0.0f, 0.0f};
    float prev_spos[3] = {0.0f, 0.0f, 0.0f};
    float prev_svel[3] = {0.0f, 0.0f, 0.0f};
    float prev_sfwd[3] = {0.0f, 0.0f, 0.0f};
    float prev_sfvel[3] = {0.0f, 0.0f, 0.0f};
    float prev_yaw = 0.0f;
    float prev_yaw_rate = 0.0f;
    bool has_yaw = false;
    bool has_spine = false;

    // 3D spring displacements & velocities (in Spine1-relative trans factor units).
    // Axes: [0]=Up, [1]=Forward, [2]=Side (+left / -right in world space).
    float disp[3] = {0.0f, 0.0f, 0.0f};
    float vel[3]  = {0.0f, 0.0f, 0.0f};
};

struct StepInput {
    float dt = 0.016f;
    float amplitude = 0.0f;
    float world_pos[3] = {0.0f, 0.0f, 0.0f};
    float world_fwd_xy[2] = {1.0f, 0.0f};
    float world_yaw = 0.0f;
    bool has_world_yaw = false;
    float spine_pos[3] = {0.0f, 0.0f, 0.0f};
    float spine_fwd[3] = {1.0f, 0.0f, 0.0f};
    bool has_spine = false;
    float base_scale_l[3] = {1.0f, 1.0f, 1.0f};
    float base_scale_r[3] = {1.0f, 1.0f, 1.0f};
    float base_trans_l[3] = {1.0f, 1.0f, 1.0f};
    float base_trans_r[3] = {1.0f, 1.0f, 1.0f};
};

struct StepOutput {
    float scale_l[3] = {1.0f, 1.0f, 1.0f};
    float scale_r[3] = {1.0f, 1.0f, 1.0f};
    float trans_l[3] = {1.0f, 1.0f, 1.0f};
    float trans_r[3] = {1.0f, 1.0f, 1.0f};
};

inline void reset_kinematics(SpringState& s, const StepInput& in) {
    for (int i = 0; i < 3; ++i) {
        s.prev_wpos[i] = in.world_pos[i];
        s.prev_wvel[i] = 0.0f;
        s.prev_spos[i] = in.spine_pos[i];
        s.prev_svel[i] = 0.0f;
        s.prev_sfwd[i] = in.spine_fwd[i];
        s.prev_sfvel[i] = 0.0f;
    }
    s.prev_yaw = in.has_world_yaw ? in.world_yaw : 0.0f;
    s.prev_yaw_rate = 0.0f;
    s.has_yaw = in.has_world_yaw;
    s.has_spine = in.has_spine;
    s.initialized = true;
}

// Semi-implicit Euler step for a single damped harmonic oscillator: x'' + 2*zeta*w*x' + w^2*x = drive.
inline void integrate_axis(float& x, float& v, float drive, float omega, float zeta, float dt,
                           float lo, float hi) {
    const float acc = drive - (2.0f * zeta * omega * v) - (omega * omega * x);
    v += acc * dt;
    v = clampf(v, -20.0f, 20.0f);
    x += v * dt;
    if (x < lo) {
        x = lo;
        if (v < 0.0f) v *= -0.18f;
    } else if (x > hi) {
        x = hi;
        if (v > 0.0f) v *= -0.18f;
    }
}

// Pure physics step mapping world motion + turning + Spine1 animation + breathing into
// bounded, volume-preserving L_Bust / R_Bust scale & trans factors around the BodyTypes baseline.
inline StepOutput step(SpringState& s, const StepInput& in) {
    StepOutput out{};
    for (int i = 0; i < 3; ++i) {
        out.scale_l[i] = in.base_scale_l[i];
        out.scale_r[i] = in.base_scale_r[i];
        out.trans_l[i] = in.base_trans_l[i];
        out.trans_r[i] = in.base_trans_r[i];
    }

    const float amp = clampf(in.amplitude, 0.0f, 1.15f);
    if (amp <= 0.001f || !finite3(in.world_pos)) {
        return out;
    }

    const float dt = clampf(std::isfinite(in.dt) ? in.dt : 0.016f, 0.001f, 0.05f);
    if (!s.initialized) {
        reset_kinematics(s, in);
        return out;
    }

    // Detect teleports, zone swaps, or camera/view jumps (> 1.5 m per frame).
    const float dpos[3] = {
        in.world_pos[0] - s.prev_wpos[0],
        in.world_pos[1] - s.prev_wpos[1],
        in.world_pos[2] - s.prev_wpos[2]
    };
    const float dist_sq = dpos[0] * dpos[0] + dpos[1] * dpos[1] + dpos[2] * dpos[2];
    if (dist_sq > 2.25f) {
        s.disp[0] = s.disp[1] = s.disp[2] = 0.0f;
        s.vel[0] = s.vel[1] = s.vel[2] = 0.0f;
        reset_kinematics(s, in);
        return out;
    }

    // 1. World-space acceleration projected into character-local (fwd, side, up).
    float wvel[3] = {dpos[0] / dt, dpos[1] / dt, dpos[2] / dt};
    float wacc[3] = {
        clampf((wvel[0] - s.prev_wvel[0]) / dt, -35.0f, 35.0f),
        clampf((wvel[1] - s.prev_wvel[1]) / dt, -35.0f, 35.0f),
        clampf((wvel[2] - s.prev_wvel[2]) / dt, -45.0f, 45.0f)
    };
    float fx = in.world_fwd_xy[0];
    float fy = in.world_fwd_xy[1];
    const float flen = std::sqrt(fx * fx + fy * fy);
    if (flen > 1e-4f && std::isfinite(flen)) {
        fx /= flen;
        fy /= flen;
    } else {
        fx = 1.0f;
        fy = 0.0f;
    }
    const float lx = -fy;
    const float ly = fx;
    const float a_wfwd  = wacc[0] * fx + wacc[1] * fy;
    const float a_wside = wacc[0] * lx + wacc[1] * ly;
    const float a_wup   = wacc[2];

    for (int i = 0; i < 3; ++i) {
        s.prev_wpos[i] = in.world_pos[i];
        s.prev_wvel[i] = wvel[i];
    }

    // 2. Angular yaw acceleration (turning in place, strafing turns, Character Creation pedestal).
    float yaw_acc = 0.0f;
    if (in.has_world_yaw && std::isfinite(in.world_yaw)) {
        if (s.has_yaw) {
            const float dyaw = wrap_pi(in.world_yaw - s.prev_yaw);
            const float rate = clampf(dyaw / dt, -14.0f, 14.0f);
            yaw_acc = clampf((rate - s.prev_yaw_rate) / dt, -60.0f, 60.0f);
            s.prev_yaw_rate = rate;
        } else {
            s.prev_yaw_rate = 0.0f;
            s.has_yaw = true;
        }
        s.prev_yaw = in.world_yaw;
    } else {
        s.has_yaw = false;
        s.prev_yaw_rate = 0.0f;
    }

    // 3. Model-space Spine1 animation acceleration (catches idle, combat, casts, emotes, jumps).
    float a_sup = 0.0f, a_sfwd = 0.0f, a_sside = 0.0f;
    if (in.has_spine && finite3(in.spine_pos) && finite3(in.spine_fwd)) {
        if (s.has_spine) {
            float ds[3] = {
                in.spine_pos[0] - s.prev_spos[0],
                in.spine_pos[1] - s.prev_spos[1],
                in.spine_pos[2] - s.prev_spos[2]
            };
            const float sdist_sq = ds[0] * ds[0] + ds[1] * ds[1] + ds[2] * ds[2];
            if (sdist_sq < 1.0f) {
                float sv[3] = {ds[0] / dt, ds[1] / dt, ds[2] / dt};
                float sa[3] = {
                    clampf((sv[0] - s.prev_svel[0]) / dt, -30.0f, 30.0f),
                    clampf((sv[1] - s.prev_svel[1]) / dt, -30.0f, 30.0f),
                    clampf((sv[2] - s.prev_svel[2]) / dt, -30.0f, 30.0f)
                };
                // CryAnimation character model space: X=right/side, Y=forward, Z=up.
                a_sside = -sa[0];
                a_sfwd  = sa[1];
                a_sup   = sa[2];
                for (int i = 0; i < 3; ++i) s.prev_svel[i] = sv[i];
            } else {
                for (int i = 0; i < 3; ++i) s.prev_svel[i] = 0.0f;
            }

            float df[3] = {
                in.spine_fwd[0] - s.prev_sfwd[0],
                in.spine_fwd[1] - s.prev_sfwd[1],
                in.spine_fwd[2] - s.prev_sfwd[2]
            };
            const float fdist_sq = df[0] * df[0] + df[1] * df[1] + df[2] * df[2];
            if (fdist_sq < 2.0f) {
                float fv[3] = {df[0] / dt, df[1] / dt, df[2] / dt};
                float fa[3] = {
                    clampf((fv[0] - s.prev_sfvel[0]) / dt, -40.0f, 40.0f),
                    clampf((fv[1] - s.prev_sfvel[1]) / dt, -40.0f, 40.0f),
                    clampf((fv[2] - s.prev_sfvel[2]) / dt, -40.0f, 40.0f)
                };
                // Rotational torso twist/lean (melee swings, casts, bows, idle weight shifts).
                a_sside += -fa[0] * 1.4f;
                a_sfwd  += fa[1] * 1.2f;
                a_sup   += fa[2] * 1.3f;
                for (int i = 0; i < 3; ++i) s.prev_sfvel[i] = fv[i];
            } else {
                for (int i = 0; i < 3; ++i) s.prev_sfvel[i] = 0.0f;
            }
        } else {
            s.has_spine = true;
            for (int i = 0; i < 3; ++i) {
                s.prev_svel[i] = 0.0f;
                s.prev_sfvel[i] = 0.0f;
            }
        }
        for (int i = 0; i < 3; ++i) {
            s.prev_spos[i] = in.spine_pos[i];
            s.prev_sfwd[i] = in.spine_fwd[i];
        }
    } else {
        s.has_spine = false;
    }

    // 4. Continuous gentle breathing cycle (~0.33 Hz; slightly fuller when moving).
    const float speed_xy = std::sqrt(wvel[0] * wvel[0] + wvel[1] * wvel[1]);
    const float breath_rate = 2.07f + clampf(speed_xy * 0.22f, 0.0f, 1.85f);
    s.phase += dt * breath_rate;
    if (s.phase > TWO_PI_F) s.phase -= TWO_PI_F;
    const float breath_sin = std::sin(s.phase);
    const float breath_cos = std::cos(s.phase);

    // 5. Combine inertial forces (opposite to acceleration) + stride bob + breathing.
    //    1.3.79: Keeps 1.3.78's anti-triangle ribcage anchor & round teardrop shape while
    //    raising bounce energy & loosening large-bust damping so full/large chests visibly
    //    bounce in 3-4 smooth waves (small busts stay tight & fast-settling).
    const float w_up   = 14.5f - 5.8f * amp;   // small ~14.5 rad/s (firm) -> large ~8.7 rad/s (heavy)
    const float w_fwd  = 15.5f - 4.5f * amp;
    const float w_side = 13.5f - 5.0f * amp;

    const float z_up   = 0.44f - 0.29f * amp;  // small ~0.44 (stops fast) -> large ~0.15 (bouncy!)
    const float z_fwd  = 0.48f - 0.20f * amp;  // restrained forward oscillation (no cone/triangle)
    const float z_side = 0.44f - 0.27f * amp;

    const float stride_drive = clampf(speed_xy * 0.24f, 0.0f, 1.4f) * std::sin(s.phase * 2.0f);
    const float drive_up = amp * (
        -a_wup * 7.20f
        - a_sup * 7.60f
        + stride_drive * 78.0f
        + breath_sin * 26.0f);
    // Keep forward inertia gentle so the root stays seated against the torso instead of pulling out into a cone.
    const float drive_fwd = amp * (
        -a_wfwd * 1.10f
        - a_sfwd * 1.25f
        + breath_cos * 3.2f
        - s.vel[0] * 0.90f);
    const float drive_side = amp * (
        -a_wside * 5.80f
        - a_sside * 6.40f
        - yaw_acc * 3.60f);

    // Bouncy vertical/lateral pendulum arc with tight forward/inward anchor (zero triangle!).
    const float max_up_d   = 0.72f * amp;
    const float max_up_u   = 0.62f * amp;
    const float max_fwd_in = 0.10f * amp;
    const float max_fwd_ot = 0.16f * amp;
    const float max_side   = 0.68f * amp;

    integrate_axis(s.disp[0], s.vel[0], drive_up,   w_up,   z_up,   dt, -max_up_d,   max_up_u);
    integrate_axis(s.disp[1], s.vel[1], drive_fwd,  w_fwd,  z_fwd,  dt, -max_fwd_in, max_fwd_ot);
    integrate_axis(s.disp[2], s.vel[2], drive_side, w_side, z_side, dt, -max_side,   max_side);

    // Organic L/R counter-phase from lateral sway so left & right feel independently alive.
    const float lr_split = s.disp[2] * 0.36f;
    const float up_l = clampf(s.disp[0] + lr_split, -max_up_d, max_up_u);
    const float up_r = clampf(s.disp[0] - lr_split, -max_up_d, max_up_u);

    // Trans factors: X=up, Y=fwd, Z=outward (L=+left, R=-right => opposite signs on disp[2]).
    out.trans_l[0] = std::max(0.15f, in.base_trans_l[0] + up_l);
    out.trans_l[1] = std::max(0.15f, in.base_trans_l[1] + s.disp[1]);
    out.trans_l[2] = std::max(0.15f, in.base_trans_l[2] + s.disp[2]);

    out.trans_r[0] = std::max(0.15f, in.base_trans_r[0] + up_r);
    out.trans_r[1] = std::max(0.15f, in.base_trans_r[1] + s.disp[1]);
    out.trans_r[2] = std::max(0.15f, in.base_trans_r[2] - s.disp[2]);

    // Round, anatomically natural shape deformation (L_Bust axes: X=fwd, Y=vert, Z=width):
    //   - Drop (up < 0): soft teardrop hang (taller & wider, relaxes slightly back).
    //   - Lift (up > 0): gentle perk without flattening vertical height into a sharp triangle.
    //   - Forward/back inertia: mild spherical puff on all 3 axes (vertical >= forward).
    const float drop_l = clampf(-up_l * 0.34f, -0.18f, 0.22f);
    const float drop_r = clampf(-up_r * 0.34f, -0.18f, 0.22f);
    const float puff   = clampf(s.disp[1] * 0.40f, -0.05f, 0.10f);

    out.scale_l[0] = std::max(0.10f, in.base_scale_l[0] * clampf(1.0f - drop_l * 0.30f + puff * 0.60f, 0.86f, 1.10f));
    out.scale_l[1] = std::max(0.10f, in.base_scale_l[1] * clampf(1.0f + drop_l * 0.38f + puff * 0.95f, 0.88f, 1.20f));
    out.scale_l[2] = std::max(0.10f, in.base_scale_l[2] * clampf(1.0f + drop_l * 0.48f + puff * 0.90f, 0.88f, 1.18f));

    out.scale_r[0] = std::max(0.10f, in.base_scale_r[0] * clampf(1.0f - drop_r * 0.30f + puff * 0.60f, 0.86f, 1.10f));
    out.scale_r[1] = std::max(0.10f, in.base_scale_r[1] * clampf(1.0f + drop_r * 0.38f + puff * 0.95f, 0.88f, 1.20f));
    out.scale_r[2] = std::max(0.10f, in.base_scale_r[2] * clampf(1.0f + drop_r * 0.48f + puff * 0.90f, 0.88f, 1.18f));

    return out;
}

} // namespace logic

#ifndef BUST_PHYSICS_LOGIC_ONLY

namespace runtime {

using SetBoneScalesFn     = void (*)(void* inst, const void* list);
using DrawFn              = uintptr_t (*)(void* inst, const void* rParams, void* a3, uint32_t a4);
using SetBoneScaleByIdFn  = bool (*)(void* pose, int bone_id, const float scale[3]);
using SetBoneTransJointFn = void (*)(void* joint, const float trans[3]);
using MarkDirtyFn         = void (*)(void* pose);
using GetBoneIdFn         = int (*)(void* skel, const char* name);

constexpr size_t MAX_ACTORS   = 64;
constexpr ULONGLONG IDLE_MS   = 2000;
constexpr ULONGLONG RETRY_MS  = 250;

struct ActorSlot {
    uintptr_t inst = 0;
    uintptr_t pose = 0;
    uintptr_t skel = 0;
    int bone_count = 0;
    int id_l = -1;
    int id_r = -1;
    int id_spine = -1;
    float base_scale_l[3] = {1.0f, 1.0f, 1.0f};
    float base_scale_r[3] = {1.0f, 1.0f, 1.0f};
    float base_trans_l[3] = {1.0f, 1.0f, 1.0f};
    float base_trans_r[3] = {1.0f, 1.0f, 1.0f};
    float last_scale_l[3] = {1.0f, 1.0f, 1.0f};
    float last_scale_r[3] = {1.0f, 1.0f, 1.0f};
    float last_trans_l[3] = {1.0f, 1.0f, 1.0f};
    float last_trans_r[3] = {1.0f, 1.0f, 1.0f};
    bool has_written = false;
    float amplitude = 0.0f;
    ULONGLONG last_seen_ms = 0;
    LARGE_INTEGER last_qpc{};
    logic::SpringState spring{};
};

SRWLOCK g_lock = SRWLOCK_INIT;
ActorSlot g_slots[MAX_ACTORS]{};
std::atomic<uintptr_t> g_inst_hint[MAX_ACTORS]{};  // lock-free Draw miss fast path
std::atomic<uint32_t> g_active_count{0};
std::atomic<int> g_state{0};  // 0=waiting, 1=installed, 2=disabled, 3=refused
ULONGLONG g_last_retry_ms = 0;
double g_qpc_inv_freq = 0.0;

SetBoneScalesFn     g_orig_set_bone_scales = nullptr;
DrawFn              g_orig_draw            = nullptr;
SetBoneScaleByIdFn  g_set_bone_scale_id    = nullptr;
SetBoneTransJointFn g_set_bone_trans_joint = nullptr;
MarkDirtyFn         g_mark_dirty           = nullptr;
GetBoneIdFn         g_get_bone_id          = nullptr;

inline bool disabled_by_env() {
    char buf[8]{};
    const DWORD n = GetEnvironmentVariableA("AETHERFALL_DISABLE_BUST_PHYSICS", buf, sizeof(buf));
    return n > 0 && buf[0] != '0';
}

inline bool match_sig(const unsigned char* base, size_t rva, const std::array<unsigned char, 16>& sig) {
    const unsigned char* p = base + rva;
    return readable(p, sig.size()) && std::memcmp(p, sig.data(), sig.size()) == 0;
}

inline bool patch_vtable_slot(void** slot, void* expected, void* replacement) {
    if (!readable(slot, sizeof(void*)) || *slot != expected) return false;
    DWORD old_prot = 0;
    if (!VirtualProtect(slot, sizeof(void*), PAGE_READWRITE, &old_prot)) return false;
    void* prev = InterlockedCompareExchangePointer(slot, replacement, expected);
    DWORD unused = 0;
    VirtualProtect(slot, sizeof(void*), old_prot, &unused);
    return prev == expected;
}

inline bool resolve_skel(uintptr_t pose, uintptr_t& out_skel) {
    out_skel = 0;
    if (!pose || !readable(reinterpret_cast<const void*>(pose + logic::OFF_POSE_SKEL_BEGIN), 16)) {
        return false;
    }
    const uintptr_t begin = *reinterpret_cast<const uintptr_t*>(pose + logic::OFF_POSE_SKEL_BEGIN);
    const uintptr_t end   = *reinterpret_cast<const uintptr_t*>(pose + logic::OFF_POSE_SKEL_END);
    if (!begin || end <= begin || ((end - begin) / sizeof(void*)) == 0) return false;
    if (!readable(reinterpret_cast<const void*>(begin), sizeof(void*))) return false;
    const uintptr_t holder = *reinterpret_cast<const uintptr_t*>(begin);
    if (!holder || !readable(reinterpret_cast<const void*>(holder + logic::OFF_HOLDER_SKEL), sizeof(void*))) {
        return false;
    }
    const uintptr_t skel = *reinterpret_cast<const uintptr_t*>(holder + logic::OFF_HOLDER_SKEL);
    if (!skel || !readable(reinterpret_cast<const void*>(skel + logic::OFF_SKEL_PARENT_REF), sizeof(void*))) {
        return false;
    }
    out_skel = skel;
    return true;
}

inline bool valid_pose_live(const ActorSlot& s) {
    if (!s.inst || !s.pose || !s.skel || s.bone_count <= 0) return false;
    if (!readable(reinterpret_cast<const void*>(s.inst + logic::OFF_INST_POSE), sizeof(void*))) return false;
    if (*reinterpret_cast<const uintptr_t*>(s.inst + logic::OFF_INST_POSE) != s.pose) return false;
    if (!readable(reinterpret_cast<const void*>(s.pose + logic::OFF_POSE_JOINTS), 0x20)) return false;
    if (*reinterpret_cast<const int*>(s.pose + logic::OFF_POSE_BONE_COUNT) != s.bone_count) return false;
    const uintptr_t joints = *reinterpret_cast<const uintptr_t*>(s.pose + logic::OFF_POSE_JOINTS);
    const uintptr_t mats   = *reinterpret_cast<const uintptr_t*>(s.pose + logic::OFF_POSE_MATRICES);
    if (!joints || !mats) return false;
    if (!readable(reinterpret_cast<const void*>(s.pose + logic::OFF_POSE_SCALES), 16)) return false;
    if (*reinterpret_cast<const uintptr_t*>(s.pose + logic::OFF_POSE_SCALE_READY) == 0) return false;
    uintptr_t cur_skel = 0;
    if (!resolve_skel(s.pose, cur_skel) || cur_skel != s.skel) return false;
    if (s.id_l >= 0 && (s.id_l >= s.bone_count ||
        !readable(reinterpret_cast<const void*>(joints + size_t(s.id_l) * logic::JOINT_STRIDE), logic::JOINT_STRIDE))) {
        return false;
    }
    if (s.id_r >= 0 && (s.id_r >= s.bone_count ||
        !readable(reinterpret_cast<const void*>(joints + size_t(s.id_r) * logic::JOINT_STRIDE), logic::JOINT_STRIDE))) {
        return false;
    }
    return true;
}

inline void recount_locked() {
    uint32_t n = 0;
    for (size_t i = 0; i < MAX_ACTORS; ++i) {
        g_inst_hint[i].store(g_slots[i].inst, std::memory_order_release);
        if (g_slots[i].inst != 0) ++n;
    }
    g_active_count.store(n, std::memory_order_release);
    AetherfallBustPhysicsDiagnostics[1] = n;
}

inline void evict_locked(size_t idx) {
    g_slots[idx] = ActorSlot{};
    recount_locked();
    ++AetherfallBustPhysicsDiagnostics[5];
}

inline bool scan_vec_for_bust(uintptr_t begin, uintptr_t end,
                              float out_l[3], bool& found_l,
                              float out_r[3], bool& found_r) {
    found_l = false;
    found_r = false;
    if (!begin || end <= begin || end < begin) return false;
    const size_t bytes = size_t(end - begin);
    if (bytes % logic::ENTRY_STRIDE != 0) return false;
    const size_t count = bytes / logic::ENTRY_STRIDE;
    if (count == 0 || count > logic::MAX_LIST_ENTRIES) return false;
    if (!readable(reinterpret_cast<const void*>(begin), bytes)) return false;
    for (size_t i = 0; i < count; ++i) {
        const unsigned char* e = reinterpret_cast<const unsigned char*>(begin + i * logic::ENTRY_STRIDE);
        char name[logic::ENTRY_NAME_LEN + 1]{};
        std::memcpy(name, e, logic::ENTRY_NAME_LEN);
        if (std::strcmp(name, "L_Bust") == 0) {
            std::memcpy(out_l, e + logic::ENTRY_NAME_LEN, sizeof(float) * 3);
            found_l = logic::finite3(out_l);
        } else if (std::strcmp(name, "R_Bust") == 0) {
            std::memcpy(out_r, e + logic::ENTRY_NAME_LEN, sizeof(float) * 3);
            found_r = logic::finite3(out_r);
        }
    }
    return true;
}

inline bool diff_gt(const float a[3], const float b[3], float eps) {
    return std::fabs(a[0] - b[0]) > eps ||
           std::fabs(a[1] - b[1]) > eps ||
           std::fabs(a[2] - b[2]) > eps;
}

void hook_set_bone_scales(void* inst, const void* list) {
    g_orig_set_bone_scales(inst, list);
    if (!inst || !list || !readable(list, 0x38)) return;

    const auto* lp = static_cast<const unsigned char*>(list);
    const uintptr_t sb = *reinterpret_cast<const uintptr_t*>(lp + logic::OFF_LIST_SCALES_B);
    const uintptr_t se = *reinterpret_cast<const uintptr_t*>(lp + logic::OFF_LIST_SCALES_E);
    const uintptr_t tb = *reinterpret_cast<const uintptr_t*>(lp + logic::OFF_LIST_TRANS_B);
    const uintptr_t te = *reinterpret_cast<const uintptr_t*>(lp + logic::OFF_LIST_TRANS_E);

    float sl[3] = {1.0f, 1.0f, 1.0f}, sr[3] = {1.0f, 1.0f, 1.0f};
    float tl[3] = {1.0f, 1.0f, 1.0f}, tr[3] = {1.0f, 1.0f, 1.0f};
    bool has_sl = false, has_sr = false, has_tl = false, has_tr = false;
    const bool any_scale = scan_vec_for_bust(sb, se, sl, has_sl, sr, has_sr);
    const bool any_trans = scan_vec_for_bust(tb, te, tl, has_tl, tr, has_tr);

    const uintptr_t inst_u = reinterpret_cast<uintptr_t>(inst);
    if (!has_sl && !has_sr && !has_tl && !has_tr) {
        // Game.dll 0x287b10 calls slot[0x568] twice: first with BodyTypes.xml (incl. L_Bust/R_Bust
        // at 0x287b66), then immediately with a secondary 42-bone list (0x2828d0 at 0x287bd8).
        // Never evict on a partial list that omits L_Bust/R_Bust; only evict if the live skeleton
        // itself no longer has bust bones (e.g. model swap to a male skeleton).
        if ((any_scale || any_trans) &&
            readable(reinterpret_cast<const void*>(inst_u + logic::OFF_INST_POSE), sizeof(void*))) {
            const uintptr_t cur_pose = *reinterpret_cast<const uintptr_t*>(inst_u + logic::OFF_INST_POSE);
            uintptr_t cur_skel = 0;
            if (!resolve_skel(cur_pose, cur_skel) ||
                (g_get_bone_id(reinterpret_cast<void*>(cur_skel), "L_Bust") < 0 &&
                 g_get_bone_id(reinterpret_cast<void*>(cur_skel), "R_Bust") < 0)) {
                AcquireSRWLockExclusive(&g_lock);
                for (size_t i = 0; i < MAX_ACTORS; ++i) {
                    if (g_slots[i].inst == inst_u) {
                        evict_locked(i);
                        break;
                    }
                }
                ReleaseSRWLockExclusive(&g_lock);
            }
        }
        return;
    }

    if (!readable(reinterpret_cast<const void*>(inst_u + logic::OFF_INST_POSE), sizeof(void*))) return;
    const uintptr_t pose = *reinterpret_cast<const uintptr_t*>(inst_u + logic::OFF_INST_POSE);
    uintptr_t skel = 0;
    if (!resolve_skel(pose, skel)) return;
    if (!readable(reinterpret_cast<const void*>(pose + logic::OFF_POSE_BONE_COUNT), sizeof(int))) return;
    const int bone_count = *reinterpret_cast<const int*>(pose + logic::OFF_POSE_BONE_COUNT);
    if (bone_count <= 0 || bone_count > 1024) return;

    const int id_l = g_get_bone_id(reinterpret_cast<void*>(skel), "L_Bust");
    const int id_r = g_get_bone_id(reinterpret_cast<void*>(skel), "R_Bust");
    if ((id_l < 0 || id_l >= bone_count) && (id_r < 0 || id_r >= bone_count)) return;
    // Aion 4.8 live runtime skeleton names the upper chest bone "Bip01 Spine1" (not "Spine1").
    int id_spine = g_get_bone_id(reinterpret_cast<void*>(skel), "Bip01 Spine1");
    if (id_spine < 0 || id_spine >= bone_count) {
        id_spine = g_get_bone_id(reinterpret_cast<void*>(skel), "Bip01 Spine");
    }
    if (id_spine < 0 || id_spine >= bone_count) {
        id_spine = g_get_bone_id(reinterpret_cast<void*>(skel), "Spine1");
    }

    const float amp = logic::compute_amplitude(sl, sr);
    const ULONGLONG now_ms = GetTickCount64();
    ++AetherfallBustPhysicsDiagnostics[2];

    AcquireSRWLockExclusive(&g_lock);
    size_t idx = MAX_ACTORS;
    size_t free_idx = MAX_ACTORS;
    size_t oldest_idx = 0;
    ULONGLONG oldest_ms = ~0ULL;

    for (size_t i = 0; i < MAX_ACTORS; ++i) {
        if (g_slots[i].inst == inst_u) {
            idx = i;
            break;
        }
        if (g_slots[i].inst == 0 && free_idx == MAX_ACTORS) {
            free_idx = i;
        } else if (g_slots[i].inst != 0 && (now_ms - g_slots[i].last_seen_ms) > IDLE_MS &&
                   free_idx == MAX_ACTORS) {
            free_idx = i;
        }
        if (g_slots[i].last_seen_ms < oldest_ms) {
            oldest_ms = g_slots[i].last_seen_ms;
            oldest_idx = i;
        }
    }

    if (amp <= 0.001f) {
        if (idx < MAX_ACTORS) evict_locked(idx);
        ReleaseSRWLockExclusive(&g_lock);
        return;
    }

    if (idx == MAX_ACTORS) {
        idx = (free_idx < MAX_ACTORS) ? free_idx : oldest_idx;
        g_slots[idx] = ActorSlot{};
        QueryPerformanceCounter(&g_slots[idx].last_qpc);
    } else if (g_slots[idx].pose != pose || g_slots[idx].skel != skel ||
               g_slots[idx].id_l != id_l || g_slots[idx].id_r != id_r) {
        g_slots[idx] = ActorSlot{};
        QueryPerformanceCounter(&g_slots[idx].last_qpc);
    }

    ActorSlot& s = g_slots[idx];
    s.inst = inst_u;
    s.pose = pose;
    s.skel = skel;
    s.bone_count = bone_count;
    s.id_l = (id_l >= 0 && id_l < bone_count) ? id_l : -1;
    s.id_r = (id_r >= 0 && id_r < bone_count) ? id_r : -1;
    s.id_spine = (id_spine >= 0 && id_spine < bone_count) ? id_spine : -1;
    if (has_sl) std::memcpy(s.base_scale_l, sl, sizeof(sl));
    if (has_sr) std::memcpy(s.base_scale_r, sr, sizeof(sr));
    if (has_tl) std::memcpy(s.base_trans_l, tl, sizeof(tl));
    if (has_tr) std::memcpy(s.base_trans_r, tr, sizeof(tr));
    s.amplitude = amp;
    s.has_written = false;
    s.last_seen_ms = now_ms;
    recount_locked();
    ReleaseSRWLockExclusive(&g_lock);
}

uintptr_t hook_draw(void* inst, const void* rParams, void* a3, uint32_t a4) {
    if (g_active_count.load(std::memory_order_acquire) != 0 && inst && rParams) {
        const uintptr_t inst_u = reinterpret_cast<uintptr_t>(inst);
        size_t hit = MAX_ACTORS;
        for (size_t i = 0; i < MAX_ACTORS; ++i) {
            if (g_inst_hint[i].load(std::memory_order_relaxed) == inst_u) {
                hit = i;
                break;
            }
        }

        if (hit < MAX_ACTORS && readable(rParams, 0x88)) {
            const auto* rp = static_cast<const unsigned char*>(rParams);
            logic::StepInput in{};
            std::memcpy(in.world_pos, rp + logic::OFF_RPARAMS_POS, sizeof(in.world_pos));
            const uintptr_t mat_ptr = *reinterpret_cast<const uintptr_t*>(rp + logic::OFF_RPARAMS_MATRIX);
            if (mat_ptr && readable(reinterpret_cast<const void*>(mat_ptr), 0x40)) {
                const auto* m = reinterpret_cast<const float*>(mat_ptr);
                // Extract horizontal facing vector & yaw from world transform matrix.
                const float fx = m[1];
                const float fy = m[5];
                if (std::isfinite(fx) && std::isfinite(fy) && (fx * fx + fy * fy) > 1e-4f) {
                    in.world_fwd_xy[0] = fx;
                    in.world_fwd_xy[1] = fy;
                    in.world_yaw = std::atan2(fy, fx);
                    in.has_world_yaw = true;
                }
            }

            LARGE_INTEGER now_qpc{};
            QueryPerformanceCounter(&now_qpc);
            const ULONGLONG now_ms = GetTickCount64();

            uintptr_t pose_to_write = 0;
            uintptr_t joints_to_write = 0;
            int id_l = -1, id_r = -1;
            logic::StepOutput out{};
            bool should_write = false;

            AcquireSRWLockExclusive(&g_lock);
            ActorSlot& s = g_slots[hit];
            if (s.inst == inst_u) {
                if (!valid_pose_live(s)) {
                    evict_locked(hit);
                } else {
                    const double dt_sec = double(now_qpc.QuadPart - s.last_qpc.QuadPart) * g_qpc_inv_freq;
                    if (dt_sec >= 0.002) {
                        s.last_qpc = now_qpc;
                        s.last_seen_ms = now_ms;
                        in.dt = float(dt_sec);
                        in.amplitude = s.amplitude;
                        std::memcpy(in.base_scale_l, s.base_scale_l, sizeof(in.base_scale_l));
                        std::memcpy(in.base_scale_r, s.base_scale_r, sizeof(in.base_scale_r));
                        std::memcpy(in.base_trans_l, s.base_trans_l, sizeof(in.base_trans_l));
                        std::memcpy(in.base_trans_r, s.base_trans_r, sizeof(in.base_trans_r));

                        if (s.id_spine >= 0 && s.id_spine < s.bone_count) {
                            const uintptr_t mats = *reinterpret_cast<const uintptr_t*>(s.pose + logic::OFF_POSE_MATRICES);
                            const uintptr_t sp = mats + size_t(s.id_spine) * logic::MATRIX_STRIDE;
                            if (readable(reinterpret_cast<const void*>(sp), logic::MATRIX_STRIDE)) {
                                const auto* sm = reinterpret_cast<const float*>(sp);
                                in.spine_pos[0] = sm[12];
                                in.spine_pos[1] = sm[13];
                                in.spine_pos[2] = sm[14];
                                in.spine_fwd[0] = sm[4];
                                in.spine_fwd[1] = sm[5];
                                in.spine_fwd[2] = sm[6];
                                in.has_spine = logic::finite3(in.spine_pos) && logic::finite3(in.spine_fwd);
                            }
                        }

                        out = logic::step(s.spring, in);
                        ++AetherfallBustPhysicsDiagnostics[3];

                        if (!s.has_written ||
                            diff_gt(out.scale_l, s.last_scale_l, 1e-4f) ||
                            diff_gt(out.scale_r, s.last_scale_r, 1e-4f) ||
                            diff_gt(out.trans_l, s.last_trans_l, 1e-4f) ||
                            diff_gt(out.trans_r, s.last_trans_r, 1e-4f)) {
                            std::memcpy(s.last_scale_l, out.scale_l, sizeof(out.scale_l));
                            std::memcpy(s.last_scale_r, out.scale_r, sizeof(out.scale_r));
                            std::memcpy(s.last_trans_l, out.trans_l, sizeof(out.trans_l));
                            std::memcpy(s.last_trans_r, out.trans_r, sizeof(out.trans_r));
                            s.has_written = true;
                            pose_to_write = s.pose;
                            joints_to_write = *reinterpret_cast<const uintptr_t*>(s.pose + logic::OFF_POSE_JOINTS);
                            id_l = s.id_l;
                            id_r = s.id_r;
                            should_write = true;
                        }
                    }
                }
            }
            ReleaseSRWLockExclusive(&g_lock);

            // Invoke native CryAnimation setters outside our lock.
            if (should_write && pose_to_write && joints_to_write) {
                void* pose_p = reinterpret_cast<void*>(pose_to_write);
                if (id_l >= 0) {
                    g_set_bone_scale_id(pose_p, id_l, out.scale_l);
                    g_set_bone_trans_joint(
                        reinterpret_cast<void*>(joints_to_write + size_t(id_l) * logic::JOINT_STRIDE),
                        out.trans_l);
                }
                if (id_r >= 0) {
                    g_set_bone_scale_id(pose_p, id_r, out.scale_r);
                    g_set_bone_trans_joint(
                        reinterpret_cast<void*>(joints_to_write + size_t(id_r) * logic::JOINT_STRIDE),
                        out.trans_r);
                }
                g_mark_dirty(pose_p);
                ++AetherfallBustPhysicsDiagnostics[4];
            }
        }
    }
    return g_orig_draw(inst, rParams, a3, a4);
}

inline bool install_impl() {
    if (g_state.load(std::memory_order_acquire) != 0) {
        return g_state.load(std::memory_order_relaxed) == 1;
    }
    if (disabled_by_env()) {
        g_state.store(2, std::memory_order_release);
        AetherfallBustPhysicsDiagnostics[0] = 2;
        return false;
    }

    auto* base = reinterpret_cast<unsigned char*>(GetModuleHandleW(L"CryAnimation.dll"));
    if (!base) return false;

    const bool ok =
        match_sig(base, logic::RVA_SET_BONE_SCALES,         logic::SIG_SET_BONE_SCALES) &&
        match_sig(base, logic::RVA_DRAW,                    logic::SIG_DRAW) &&
        match_sig(base, logic::RVA_SET_BONE_SCALE_BY_ID,    logic::SIG_SET_BONE_SCALE_BY_ID) &&
        match_sig(base, logic::RVA_SET_BONE_TRANS_BY_NAME,  logic::SIG_SET_BONE_TRANS_BY_NAME) &&
        match_sig(base, logic::RVA_SET_BONE_TRANS_ON_JOINT, logic::SIG_SET_BONE_TRANS_ON_JOINT) &&
        match_sig(base, logic::RVA_MARK_DIRTY,              logic::SIG_MARK_DIRTY) &&
        match_sig(base, logic::RVA_GET_BONE_ID,             logic::SIG_GET_BONE_ID);
    if (!ok) {
        g_state.store(3, std::memory_order_release);
        AetherfallBustPhysicsDiagnostics[0] = 3;
        return false;
    }

    auto** slot_scales = reinterpret_cast<void**>(base + logic::RVA_CHAR_INST_VTBL + logic::VTBL_SLOT_SET_BONE_SCALES);
    auto** slot_draw   = reinterpret_cast<void**>(base + logic::RVA_CHAR_INST_VTBL + logic::VTBL_SLOT_DRAW);
    void* exp_scales   = base + logic::RVA_SET_BONE_SCALES;
    void* exp_draw     = base + logic::RVA_DRAW;
    if (!readable(slot_scales, sizeof(void*)) || !readable(slot_draw, sizeof(void*)) ||
        *slot_scales != exp_scales || *slot_draw != exp_draw) {
        g_state.store(3, std::memory_order_release);
        AetherfallBustPhysicsDiagnostics[0] = 3;
        return false;
    }

    LARGE_INTEGER freq{};
    if (!QueryPerformanceFrequency(&freq) || freq.QuadPart <= 0) {
        g_state.store(3, std::memory_order_release);
        AetherfallBustPhysicsDiagnostics[0] = 3;
        return false;
    }
    g_qpc_inv_freq = 1.0 / double(freq.QuadPart);

    g_orig_set_bone_scales = reinterpret_cast<SetBoneScalesFn>(exp_scales);
    g_orig_draw            = reinterpret_cast<DrawFn>(exp_draw);
    g_set_bone_scale_id    = reinterpret_cast<SetBoneScaleByIdFn>(base + logic::RVA_SET_BONE_SCALE_BY_ID);
    g_set_bone_trans_joint = reinterpret_cast<SetBoneTransJointFn>(base + logic::RVA_SET_BONE_TRANS_ON_JOINT);
    g_mark_dirty           = reinterpret_cast<MarkDirtyFn>(base + logic::RVA_MARK_DIRTY);
    g_get_bone_id          = reinterpret_cast<GetBoneIdFn>(base + logic::RVA_GET_BONE_ID);

    if (!patch_vtable_slot(slot_scales, exp_scales, reinterpret_cast<void*>(&hook_set_bone_scales))) {
        g_state.store(3, std::memory_order_release);
        AetherfallBustPhysicsDiagnostics[0] = 3;
        return false;
    }
    if (!patch_vtable_slot(slot_draw, exp_draw, reinterpret_cast<void*>(&hook_draw))) {
        patch_vtable_slot(slot_scales, reinterpret_cast<void*>(&hook_set_bone_scales), exp_scales);
        g_state.store(3, std::memory_order_release);
        AetherfallBustPhysicsDiagnostics[0] = 3;
        return false;
    }

    g_state.store(1, std::memory_order_release);
    AetherfallBustPhysicsDiagnostics[0] = 1;
    return true;
}

} // namespace runtime

inline bool install() {
    return runtime::install_impl();
}

inline void tick() {
    if (runtime::g_state.load(std::memory_order_acquire) != 0) return;
    const ULONGLONG now = GetTickCount64();
    if (now - runtime::g_last_retry_ms < runtime::RETRY_MS) return;
    runtime::g_last_retry_ms = now;
    runtime::install_impl();
}

#endif // BUST_PHYSICS_LOGIC_ONLY

} // namespace bust_physics
