"""Stage authentic Aion 1.0.2.11 classic login scene and music for 4.8 NA.

Outputs a sibling `Levels/login_classic/` folder (leaving stock `Levels/login/`
and `Mods/GraphicsOverhaul` untouched), a sibling `Data/skybox/xml/login_classic.xml`
(leaving stock `Data/skybox/xml/xml.pak` untouched), and the three authentic 1.0
login/creation OGG tracks (`aetherfall_login_bgm{,_light,_dark}.ogg`).

Uses `client-mods/expanded-warehouse/codec.py` (`read_pak`, `encode_pak`) for
archive read/write and preserves every untouched binary PAK entry byte-identically.
Never modifies live client files.
"""
import argparse
import binascii
import copy
import hashlib
import io
import json
import math
import re
import struct
import sys
import zipfile
import zlib
from pathlib import Path
from xml.etree import ElementTree as ET

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "expanded-warehouse"))
from codec import encode_pak, read_pak, tables

COMPANION_PAKS = ("leveletc.pak", "levellm.pak", "login.pak")
TERRAINLM_PAK = "terrainlm.pak"
MUSIC_MAP = (
    ("login_bgm-main.ogg", "aetherfall_login_bgm.ogg"),
    ("login_bgm-light.ogg", "aetherfall_login_bgm_light.ogg"),
    ("login_bgm-dark.ogg", "aetherfall_login_bgm_dark.ogg"),
)
SKYBOX_LIB_OLD = "LogIn"
SKYBOX_LIB_NEW = "login_classic"

# 4.8 Game.dll static tables (ImageBase 0x10000000)
CAM_TABLE_RVA_START = 0xE9E0B0
CAM_TABLE_COUNT = 44
POS_TABLE_RVA_START = 0xE9E4D0
POS_TABLE_COUNT = 30

CLASS_SLOTS = (
    ("WarriorM", "01"),
    ("WarriorF", "02"),
    ("ScoutM", "03"),
    ("ScoutF", "04"),
    ("MageM", "05"),
    ("MageF", "06"),
    ("ClericM", "07"),
    ("ClericF", "08"),
    ("EngineerM", "09"),
    ("EngineerF", "10"),
    ("ArtistM", "11"),
    ("ArtistF", "12"),
)

LOGIN_CAMERA_CLONES = {
    "Camera_Login_01": "Camera_Login_Light",
    "Camera_Login_02": "Camera_Login_Light",
    "Camera_Login_03": "Camera_Login_Light",
    "Camera_Login_04": "Camera_Login_Dark",
    "Camera_Login_05": "Camera_Login_Dark",
    "Camera_Login_06": "Camera_Login_Dark",
    "Camera_Race": "Camera_Login_Light",
}

# v8 eye-level single-row concave arcs:
# - Elyos (`Light`) faces South (-Y, yaw=0) from the flat dry sandy beach BEFORE the y>638
#   cliff rises, looking past all 12 pedestals (clear of every boulder/ammonite/palm!) out
#   over the calm cove, waves, palm grove, and distant Sanctum bridge & tower.
# - Asmodian (`Dark`) keeps exact v7 coords (live-verified 10/10 in v7_dark_classall.png!).
ELYOS_ARC_SPEC = {
    "cx": 256.5,
    "cy": 650.0,
    "radius": 20.8,
    "base_deg": -90.0,
    "half_span_deg": 21.5,
    "cam_dist": 3.05,
    "all_dist": 8.9,
    "all_fov": 1.39626,  # 80 deg vertical (112.4 deg HFOV on 16:9) frames all 12 cleanly
    "select_xy": (251.5, 631.5),
    "select_cam_xy": (251.5, 636.3),
}

# Asmodian plateau sits flat at z=226.88 m facing East (+X) over the snow clearing and alpine
# spires: Camera_DarkClassAll sits at (793.0, 1154.5, z=228.42, pitch=+2.82 deg) on flat snow.
ASMO_ARC_SPEC = {
    "cx": 789.0,
    "cy": 1154.5,
    "radius": 18.0,
    "base_deg": 0.0,
    "half_span_deg": 25.0,
    "cam_dist": 3.60,
    "all_dist": 14.0,
    "all_fov": 1.25664,  # 72 deg matching live-verified v7_dark_classall.png
    "select_xy": (810.0, 1154.5),
    "select_cam_xy": (805.2, 1154.5),
}

CLASSIC_LOGIN_FOV = 1.67552       # 96 deg zoomed-out vista matching classic wide framing
LOGIN_CAMERA_PULLBACK_M = 12.0    # obstacle-free pullback along -fwd (stays inside TZ_Login_Light)
LOGIN_CAMERA_DZ_M = 2.0           # +2 m lift (agl=9.63 m, lowers foreground meadow ridge)
CLASSIC_CLASS_FOV = 1.04720       # 60 deg natural telephoto matching 4.8 portrait framing
CLASSIC_CLASS_ALL_FOV = 1.25664   # 72 deg wide arc group framing (fits all 12 comfortably)
CLASSIC_CUSTOM_FOV = 1.04720      # 60 deg matching 4.8 Camera_Custom_{Light,Dark}
CLASS_TARGET_Z_OFFSET = 0.96
CLASS_CAM_Z_OFFSET = 1.05
SELECT_CAM_Z_OFFSET = 1.44
CLASS_ALL_TARGET_Z_OFFSET = 0.95
CLASS_ALL_CAM_Z_OFFSET = 1.55
MIN_PEDESTAL_OBS_CLEARANCE_M = 1.50
MIN_EXTRA_PEDESTAL_SPACING = 1.40
OCC_CORRIDOR_M = 0.90
OCC_HALF_CONE_DEG = 22.0
MAX_CLASS_ALL_PITCH_DEG = 8.0
MAX_CLASS_ALL_Z_DELTA_M = 2.50
MAX_IND_CAM_PITCH_DEG = 8.0
MIN_RAY_TERRAIN_CLEAR_M = 0.50

# 4.8 MRTSky defaults matching Levels/login and Levels/lf1 (no MRTOcean added).
MRT_SKY_ATTRS = {
    "HorizonColor": "86,103,127",
    "MieScattering": "0.0",
    "RayleighScattering": "0.0",
    "SunMultiplier": "0.0",
    "SunWavelength_B": "481.6",
    "SunWavelength_G": "599.704",
    "SunWavelength_R": "713.192",
    "ZenithColor": "67,132,180",
    "ZenithShift": "0.0",
}

# 4.8 TimeEnvOption MRT/gamma defaults matching Levels/login/Level.pak::mission_mission0.xml.
TIME_ENV_48_DEFAULTS = {
    "time_name": "Daylight",
    "GammaDestMax": "255",
    "GammaDestMin": "0",
    "GammaInterpolate": "1",
    "GammaSrcMax": "255",
    "GammaSrcMin": "0",
    "PhotoColor": "0,0,0",
    "PhotocolorInterpolate": "0",
    "SelectiveDest": "0,0,0",
    "SelectiveInterpolate": "0",
    "SelectiveSrc": "0,0,0",
    "skydome_name": "",
    "cutscenetype": "0",
}

# Classic zone presets for 4.8 <TimeofDayEnvSystem> (required under USE_MG="1" / r_mrt so
# Cry3DEngine never falls back to an uninitialized sky horizon with a (0,0,0) band at elev=0).
# v6/v8 balanced character lighting on TZ_Light/TZ_Dark/TZ_Custom (zero blowout, zero black band).
# v10 locks in owner-approved lf3_dusk golden-hour amber palette with zero MRTSky milky dome veil
# (Mie=0, Rayleigh=0, SunMultiplier=0.015), real alpha-masked drifting clouds from
# Textures/SKYS/CLOUDLAYERS/CLOUDLAYERS.pak::clouds_RGBA_dusk.dds (1.0/4.8 login_clouds.dds and
# lf1*_clouds.dds are 100% transparent a=0!), cool wind (env_windforce=0.30 at ratio="0,10" = 3.0),
# Render_SkyCloud="1" in leveldata.xml (4.8 Cry3DEngine 0x17678c zeroes it when omitted), and a
# zoomed-out Camera_Login_* vista (12 m pullback, +2 m lift, FOV=96 deg) revealing all 5 waterfalls.
TOD_LOGIN_VISTA_OVERRIDES = {
    "cloud2d": "login_classic.Weather.Login",
    "cloud3d": "login_classic.Weather.Login",
    "sky_lens_name": "Sun_Evening",
    "sky_lens_check": 1.0,
    "sky_sun_check": 1.0,
    "sky_dome_Alpha": 0.0,
    "env_windforce": 0.30,
    "SunMultiplier": 0.015,
    "SunShaftDisplayRatio": 0.20,
    "SunShaftFogShadowRatio": 0.25,
    "RayleighScattering": 0.0,
    "MieScattering": 0.0,
    "ZenithShift": 0.60,
    "ZenithColor": "44,54,96",
    "SunWavelength_r": 0.73,
    "SunWavelength_g": 0.52,
    "SunWavelength_b": 0.34,
}

LOGIN_WEATHER_SKYBOX_48 = {
    "skybox_texture0": r"data\skybox\lf3\lf3_dusk\lf3dusk_12.dds",
    "skybox_texture1": r"data\skybox\lf3\lf3_dusk\lf3dusk_34.dds",
    "skybox_texture2": r"data\skybox\lf3\lf3_dusk\lf3dusk_5.dds",
    "cloud_texture": r"textures\skys\cloudlayers\clouds_rgba_dusk.dds",
    "cloud_height": "12",
    "cloud_speed0": "4.0",
    "cloud_speed1": "2.5",
    "cloud3d_amount": "0.85",
    "cloud3d_speed": "1.5",
    "use_cloud2d": "1",
    "use_cloud3d": "1",
    "use_lensflare": "1",
}

TOD_CLASSIC_PRESETS = (
    # (zonename, sky_box_name, fog_rgb, env_rgb, ambient_rgb, sun_rgb, amb_amp, sun_amp, fog_start, fog_end, sun_dir_deg, sun_h_deg, sky_fx)
    ("TZ_Light", "login_classic.Weather.Light", "186,179,202", "158,150,140", "76,72,70", "132,140,162", 0.34, 0.28, 32.0, 1500.0, 35.0, 28.0, None),
    ("TZ_Dark", "login_classic.Weather.Dark", "51,43,60", "142,154,174", "58,66,84", "124,142,172", 0.36, 0.28, 100.0, 1500.0, 0.0, 20.0, None),
    ("TZ_Custom", "login_classic.Weather.Dark", "128,128,136", "140,136,134", "68,68,72", "122,126,136", 0.32, 0.26, 100.0, 300.0, 40.0, 40.0, None),
    ("TZ_Login_Light", "login_classic.Weather.Login", "138,118,108", "192,162,126", "58,64,90", "255,208,136", 0.40, 0.44, 120.0, 1500.0, 300.0, 58.0, TOD_LOGIN_VISTA_OVERRIDES),
    ("TZ_Login_Dark", "login_classic.Weather.Login", "138,118,108", "192,162,126", "58,64,90", "255,208,136", 0.40, 0.44, 120.0, 1500.0, 300.0, 58.0, TOD_LOGIN_VISTA_OVERRIDES),
    ("default", "login_classic.Weather.Login", "138,118,108", "192,162,126", "58,64,90", "255,208,136", 0.40, 0.44, 120.0, 1500.0, 300.0, 58.0, TOD_LOGIN_VISTA_OVERRIDES),
)

# Binary staticdeferredlights.lst (ver=3, 220 B records verified against Cry3DEngine.dll
# 0x16d77f..0x16d9a4). v6 removes stacked 11m group fills and softens key/fill intensities
# (v5 stacked 1.35+0.85+0.70 / 1.20+0.95 omnis on full daylight = chalk-white clipping).
STATIC_DEFERRED_RECORD_BYTES = 220
STATIC_DEFERRED_FAC = (45.0, 0.0)
SELECT_STATIC_LIGHTS = (
    ("AF_SelL_Key", (250.0, 634.1, 101.0), (1.0, 0.94, 0.86, 1.0), (0.0, 6.5, 0.45)),
    ("AF_SelL_Fill", (253.2, 633.7, 101.2), (0.88, 0.92, 1.0, 1.0), (0.0, 5.5, 0.25)),
    ("AF_SelD_Key", (807.4, 1156.2, 228.5), (0.90, 0.94, 1.0, 1.0), (0.0, 7.0, 0.55)),
    ("AF_SelD_Fill", (807.8, 1152.6, 228.7), (1.0, 0.91, 0.82, 1.0), (0.0, 5.5, 0.30)),
)
CUSTOM_STATIC_LIGHTS = (
    ("AF_Custom_Key", (1409.5, 1212.3, 228.4), (1.0, 0.94, 0.86, 1.0), (0.0, 7.0, 0.42)),
    ("AF_Custom_Rim", (1413.4, 1209.6, 229.1), (0.80, 0.88, 1.0, 1.0), (0.0, 6.0, 0.28)),
    ("AF_Custom_Top", (1411.6, 1211.2, 229.4), (1.0, 0.97, 0.92, 1.0), (0.0, 5.0, 0.20)),
)

RIDER_SPECS = (
    ("Camera_Custom_LRider", "Camera_Custom_Light", "Character_Position_Lcustom"),
    ("Camera_Custom_DRider", "Camera_Custom_Dark", "Character_Position_Dcustom"),
)

CUSTOM_TARGET_SPECS = (
    ("Character_Position_Lcustom_target_02", "Character_Position_Lcustom"),
    ("Character_Position_Dcustom_target_03", "Character_Position_Dcustom"),
)


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def parse_vec(text):
    vals = tuple(float(x) for x in text.split(","))
    if len(vals) != 3 or not all(math.isfinite(v) for v in vals):
        raise ValueError(f"Invalid 3D vector: {text!r}")
    return vals


def fmt_vec(vec):
    return ",".join(f"{v:.7g}" for v in vec)


def rot_z(vec, deg):
    rad = math.radians(deg)
    c, s = math.cos(rad), math.sin(rad)
    return (vec[0] * c - vec[1] * s, vec[0] * s + vec[1] * c, vec[2])


def sub_vec(a, b):
    return (a[0] - b[0], a[1] - b[1], a[2] - b[2])


def wrap_deg(deg):
    val = ((deg + 180.0) % 360.0) - 180.0
    return 180.0 if val == -180.0 else val


def add_vec(a, b):
    return (a[0] + b[0], a[1] + b[1], a[2] + b[2])


def scale_vec(v, s):
    return (v[0] * s, v[1] * s, v[2] * s)


def normalize_horiz(v):
    h = math.hypot(v[0], v[1])
    return (v[0] / h, v[1] / h, 0.0) if h > 1e-6 else (0.0, 0.0, 0.0)


def terrain_height(hmap, x, y):
    """Sample column-major 1024x1024x3 land_map.h32 (u16_le / 32.0)."""
    fx, fy = x / 2.0, y / 2.0
    x0, y0 = max(0, min(1022, int(fx))), max(0, min(1022, int(fy)))
    tx, ty = fx - x0, fy - y0

    def raw(ix, iy):
        return struct.unpack_from("<H", hmap, (ix * 1024 + iy) * 3)[0] / 32.0

    return (raw(x0, y0) * (1.0 - tx) + raw(x0 + 1, y0) * tx) * (1.0 - ty) + (
        raw(x0, y0 + 1) * (1.0 - tx) + raw(x0 + 1, y0 + 1) * tx
    ) * ty


def cam_angles_to_target(cam, target):
    """CryEngine/Aion camera convention: fwd=(sin(yaw)*cos(p), -cos(yaw)*cos(p), -sin(p))."""
    dx, dy, dz = sub_vec(target, cam)
    horiz = math.hypot(dx, dy)
    if horiz < 1e-6:
        raise ValueError(f"Degenerate camera ray: {cam} -> {target}")
    yaw = math.degrees(math.atan2(dx, -dy))
    pitch = math.degrees(math.atan2(-dz, horiz))
    return (pitch, 0.0, yaw)


def cam_forward(angles):
    pitch, _roll, yaw = (math.radians(v) for v in angles)
    cp = math.cos(pitch)
    return (math.sin(yaw) * cp, -math.cos(yaw) * cp, -math.sin(pitch))


def char_yaw_to_point(char_pos, look_xy):
    """Character forward convention verified against 1.0 L01..L08 & D01..D08."""
    return math.degrees(math.atan2(look_xy[0] - char_pos[0], -(look_xy[1] - char_pos[1])))


def read_xml_bytes(raw):
    if raw[:2] in (b"\xff\xfe", b"\xfe\xff"):
        return ET.fromstring(raw.decode("utf-16"))
    if raw[:3] == b"\xef\xbb\xbf":
        return ET.fromstring(raw[3:].decode("utf-8"))
    return ET.fromstring(raw.decode("utf-8"))


def read_raw_pak_entries(path):
    """Decrypt and return (version, [(norm_name, plain_bytes), ...]) even if local/CD slashes differ."""
    data = bytearray(Path(path).read_bytes())
    keys = tables()
    pos = 0
    version = None
    entries = []
    while pos < len(data):
        sig = bytes(data[pos : pos + 4])
        if sig == bytes.fromhex("af b4 fc fb"):
            fields = struct.unpack_from("<4sHHHHHIIIHH", data, pos)
            method = fields[3]
            crc, comp, uncomp, nlen, elen = fields[6:]
            local_name = bytes(data[pos + 30 : pos + 30 + nlen]).decode("ascii", errors="replace")
            start = pos + 30 + nlen + elen
            payload = bytearray(data[start : start + comp])
            if version is None and uncomp:
                for cand, table in enumerate(keys, 1):
                    off = (comp & 31) * 32 if cand == 1 else comp & 1023
                    probe = bytearray(payload)
                    for i in range(min(32, comp)):
                        probe[i] ^= table[off + i]
                    try:
                        plain = zlib.decompress(probe, -15) if method == 8 else bytes(probe)
                    except zlib.error:
                        continue
                    if len(plain) == uncomp and (binascii.crc32(plain) & 0xFFFFFFFF) == (crc & 0xFFFFFFFF):
                        version = cand
                        break
                if version is None:
                    raise ValueError(f"Unknown PAK key in {path} entry {local_name}")
            if comp:
                table = keys[version - 1]
                off = (comp & 31) * 32 if version == 1 else comp & 1023
                for i in range(min(32, comp)):
                    payload[i] ^= table[off + i]
            plain = zlib.decompress(payload, -15) if method == 8 else bytes(payload)
            if len(plain) != uncomp:
                raise ValueError(f"Size mismatch in {path}::{local_name}: {len(plain)} != {uncomp}")
            if (binascii.crc32(plain) & 0xFFFFFFFF) != (crc & 0xFFFFFFFF):
                raise ValueError(f"CRC mismatch in {path}::{local_name}")
            entries.append((local_name.replace("\\", "/"), plain))
            pos = start + comp
        elif sig == bytes.fromhex("af b4 fe fd"):
            fields = struct.unpack_from("<4sHHHHHHIIIHHHHHII", data, pos)
            pos += 46 + fields[10] + fields[11] + fields[12]
        elif sig == bytes.fromhex("af b4 fa f9"):
            break
        else:
            raise ValueError(f"Unexpected PAK signature at {pos} in {path}: {sig.hex()}")
    if not entries:
        raise ValueError(f"Empty PAK: {path}")
    return version, entries


def verify_raw_pak(path):
    """Validate every entry of an Aion PAK even if local/CD slash separators differ."""
    ver, entries = read_raw_pak_entries(path)
    return ver, [(name, len(raw)) for name, raw in entries]


def convert_cover_shadow_info_10_to_48(raw_10, ref_48=None):
    """Convert 1.0 32x32x32B cover_shadow_info.dat to 4.8 32x32x24B (strip 8B prefix/cell)."""
    if len(raw_10) != 32768:
        raise ValueError(f"Unexpected 1.0 cover_shadow_info.dat size: {len(raw_10)} (expected 32768)")
    out = bytearray(24576)
    for i in range(1024):
        out[i * 24 : (i + 1) * 24] = raw_10[i * 32 + 8 : (i + 1) * 32]
    result = bytes(out)
    if ref_48 is not None and result != ref_48:
        mismatches = sum(
            1 for i in range(1024) if result[i * 24 : (i + 1) * 24] != ref_48[i * 24 : (i + 1) * 24]
        )
        raise ValueError(f"Converted cover_shadow_info.dat mismatched 4.8 on {mismatches}/1024 cells")
    return result


def build_static_deferred_lights(light_specs):
    """Build Cry3DEngine.dll ver=3 binary staticdeferredlights.lst (16B header + N*220B)."""
    buf = bytearray(struct.pack("<4sIII", b"AION", 1, 3, len(light_specs)))
    for name, pos, rgba, params in light_specs:
        name_b = name.encode("ascii")
        if len(name_b) >= 64:
            raise ValueError(f"DeferredLight name too long: {name!r}")
        rec = bytearray(STATIC_DEFERRED_RECORD_BYTES)
        rec[0 : len(name_b)] = name_b
        # 0x40..0x43 reserved=0
        struct.pack_into("<3f", rec, 0x44, pos[0], pos[1], pos[2])
        struct.pack_into("<4f", rec, 0x50, rgba[0], rgba[1], rgba[2], rgba[3])
        struct.pack_into("<3f", rec, 0x60, params[0], params[1], params[2])
        # 0x6c..0xab proj_tex="" (omni)
        struct.pack_into("<2f", rec, 0xAC, STATIC_DEFERRED_FAC[0], STATIC_DEFERRED_FAC[1])
        # 0xb4..0xbf rot=(0,0,0), 0xc0 bCastShadow=0, 0xc1 flag=0
        buf.extend(rec)
    return bytes(buf)


def load_game_dll_tables(game_dll_path):
    """Read the 44-entry camera and 30-entry position tables from 4.8 Game.dll."""
    dll = Path(game_dll_path).read_bytes()
    pe_off = struct.unpack_from("<I", dll, 0x3C)[0]
    num_sec = struct.unpack_from("<H", dll, pe_off + 6)[0]
    opt_sz = struct.unpack_from("<H", dll, pe_off + 20)[0]
    image_base = struct.unpack_from("<Q", dll, pe_off + 24 + 24)[0]
    secs = [struct.unpack_from("<IIII", dll, pe_off + 24 + opt_sz + i * 40 + 8) for i in range(num_sec)]

    def rva_to_off(rva):
        for vsz, va, rsz, ra in secs:
            if va <= rva < va + max(vsz, rsz):
                return ra + (rva - va)
        raise ValueError(f"Unmapped RVA {hex(rva)}")

    def read_cstr(va):
        off = rva_to_off(va - image_base)
        end = dll.find(b"\x00", off)
        return dll[off:end].decode("ascii")

    cameras = []
    for i in range(CAM_TABLE_COUNT):
        idx, va, flag = struct.unpack_from("<QQQ", dll, rva_to_off(CAM_TABLE_RVA_START + i * 0x18))
        if idx != i:
            raise ValueError(f"Camera table index mismatch at {i}: got {idx}")
        cameras.append(read_cstr(va))

    positions = []
    for i in range(POS_TABLE_COUNT):
        idx, va, flag = struct.unpack_from("<QQQ", dll, rva_to_off(POS_TABLE_RVA_START + i * 0x18))
        positions.append(read_cstr(va))

    return cameras, positions


def rewrite_levelinfo(raw):
    text = raw.decode("utf-8")
    updated, count = re.subn(r'Name="Levels\\login"', r'Name="Levels\\login_classic"', text, flags=re.IGNORECASE)
    if count != 1:
        raise ValueError(f"Expected 1 Levels\\login replacement in levelinfo.xml, got {count}")
    ET.fromstring(updated)
    return updated.encode("utf-8")


def rewrite_leveldata(raw):
    text = raw.decode("utf-8")
    updated, name_count = re.subn(
        r'(<LevelInfo\b[^>]*\bName=")login(")',
        r"\1login_classic\2",
        text,
        flags=re.IGNORECASE,
    )
    if name_count != 1:
        raise ValueError(f"Expected 1 LevelInfo Name replacement in leveldata.xml, got {name_count}")
    updated, tex_count = re.subn(
        r'(DetailTexture="LEVELS\\)Login(\\)',
        r"\1login_classic\2",
        updated,
        flags=re.IGNORECASE,
    )
    if tex_count < 15:
        raise ValueError(f"Expected >=15 DetailTexture rewrites in leveldata.xml, got {tex_count}")
    # Ensure material library Name="Login" stays untouched so brush.lst shaders resolve.
    if 'Name="Login"' not in updated:
        raise ValueError("Material library Name=\"Login\" unexpectedly altered in leveldata.xml")
    updated, skycloud_count = enable_sky_clouds(updated)
    if re.search(r"levels[\\/]+login[\\/]", updated, re.IGNORECASE):
        raise ValueError("Residual levels\\login\\ reference remained in leveldata.xml")
    ET.fromstring(updated)
    return updated.encode("utf-8"), {"levelInfoName": name_count, "detailTextures": tex_count, "renderSkyCloud": skycloud_count}


def enable_sky_clouds(updated):
    # 4.8 Cry3DEngine (0x17678c) defaults Render_SkyCloud to 0 when omitted (1.0 omitted it);
    # every stock 4.8 level sets Render_SkyCloud="1" so SkyCloud2D/SkyCloud3D render.
    skycloud_count = 0
    if "Render_SkyCloud=" not in updated:
        updated, skycloud_count = re.subn(
            r'(<Initialize\b[^>]*\bRender_SkyBox="1")',
            r'\1 Render_SkyCloud="1"',
            updated,
            count=1,
            flags=re.IGNORECASE,
        )
        if skycloud_count != 1:
            raise ValueError("Failed to inject Render_SkyCloud=\"1\" in leveldata.xml <Initialize>")
    return updated, skycloud_count


def alloc_guid(name, used_guids):
    seed = binascii.crc32(f"aetherfall-classic-login:{name}".encode("utf-8")) & 0x7FFFFFFF
    while seed == 0 or seed in used_guids:
        seed = (seed + 1) & 0x7FFFFFFF
    used_guids.add(seed)
    return str(seed)


def _set_tod_kv(group_el, tag, attrs):
    child = group_el.find(tag)
    if child is None:
        return
    kv = child.find("keyvalue")
    if kv is None:
        kv = ET.SubElement(child, "keyvalue")
    kv.attrib.clear()
    kv.attrib.update(attrs)


def build_time_of_day_system(root_48):
    tpl = None
    for grp in root_48.findall("./TimeofDayEnvSystem/TimeofDayGroup"):
        if grp.get("zonename") == "TimeEnv_LoginScene_01":
            tpl = grp
            break
    if tpl is None:
        raise ValueError("4.8 Levels/login missing TimeEnv_LoginScene_01 TimeofDayGroup template")
    tod = ET.Element("TimeofDayEnvSystem")
    for (
        zname, sky_box, fog_rgb, env_rgb, amb_rgb, sun_rgb,
        amb_amp, sun_amp, fog_start, fog_end, sun_dir_deg, sun_h_deg, sky_fx,
    ) in TOD_CLASSIC_PRESETS:
        g = copy.deepcopy(tpl)
        g.set("zonename", zname)
        g.set("vartype", "0")
        fs = f"{max(0.0, min(1.0, fog_start / 2048.0)):.6f}"
        fe = f"{max(0.0, min(1.0, fog_end / 2048.0)):.6f}"
        sd = f"{(sun_dir_deg % 360.0) / 360.0:.6f}"
        sh = f"{max(0.0, min(1.0, sun_h_deg / 90.0)):.6f}"
        _set_tod_kv(g, "time_name", {"key0": "0.000000,Daylight"})
        _set_tod_kv(g, "sky_box_name", {"key0": f"0.000000,{sky_box}"})
        _set_tod_kv(g, "skydome_name", {})
        _set_tod_kv(g, "sky_dome_Alpha", {"key0": "0,0", "key1": "0,1"})
        _set_tod_kv(g, "cloud2d", {})
        _set_tod_kv(g, "cloud3d", {})
        _set_tod_kv(g, "sky_lens_name", {})
        _set_tod_kv(g, "sky_lens_check", {})
        _set_tod_kv(g, "sky_sun_check", {})
        _set_tod_kv(g, "fog_color", {"key0": f"{fog_rgb},0"})
        _set_tod_kv(g, "FogColor", {"key0": f"{fog_rgb},0"})
        _set_tod_kv(g, "HorizonColor", {"key0": f"{fog_rgb},0"})
        _set_tod_kv(g, "ZenithColor", {"key0": "0,0,0,0"})
        _set_tod_kv(g, "env_color", {"key0": f"{env_rgb},0"})
        _set_tod_kv(g, "outdoor_ambient", {"key0": f"{amb_rgb},0"})
        _set_tod_kv(g, "SunColor", {"key0": f"{sun_rgb},0"})
        _set_tod_kv(g, "SunColorMultiplier", {"key0": "1,0", "key1": "1,1"})
        _set_tod_kv(g, "AmbientAmplify", {"key0": f"{amb_amp:.4f},0", "key1": f"{amb_amp:.4f},1"})
        _set_tod_kv(g, "SunAmplify", {"key0": f"{sun_amp:.4f},0", "key1": f"{sun_amp:.4f},1"})
        _set_tod_kv(g, "sky_sun_direction", {"key0": f"{sd},0", "key1": f"{sd},1"})
        _set_tod_kv(g, "sky_sun_height", {"key0": f"{sh},0", "key1": f"{sh},1"})
        _set_tod_kv(g, "fog_start", {"key0": f"{fs},0", "key1": f"{fs},1"})
        _set_tod_kv(g, "fog_end", {"key0": f"{fe},0", "key1": f"{fe},1"})
        _set_tod_kv(g, "view_dist", {"key0": "0.5,0", "key1": "0.5,1"})
        for zero_tag in (
            "fog_density", "fogAtmosphereScale", "fogAtmosphereDistFog",
            "fogskyratio", "LayerFogOpacity", "FogDensity",
            "RayleighScattering", "MieScattering", "SunMultiplier",
            "SunShaftDisplayRatio", "SunShaftFogShadowRatio", "ZenithShift",
            "LayerIntensity", "LayerThaw", "PhotocolorInterpolate", "SelectiveInterpolate",
        ):
            _set_tod_kv(g, zero_tag, {"key0": "0,0", "key1": "0,1"})
        if sky_fx:
            for tag, val in sky_fx.items():
                if tag in ("cloud2d", "cloud3d", "sky_lens_name"):
                    _set_tod_kv(g, tag, {"key0": f"0.000000,{val}"})
                elif tag == "ZenithColor":
                    _set_tod_kv(g, tag, {"key0": f"{val},0"})
                else:
                    _set_tod_kv(g, tag, {"key0": f"{val:.6f},0", "key1": f"{val:.6f},1"})
        _set_tod_kv(g, "PhotoColor", {"key0": "0,0,0,0"})
        _set_tod_kv(g, "SelectiveSrc", {"key0": "0,0,0,0"})
        _set_tod_kv(g, "SelectiveDest", {"key0": "0,0,0,0"})
        _set_tod_kv(g, "GammaSrcMin", {"key0": "0,0", "key1": "0,1"})
        _set_tod_kv(g, "GammaSrcMax", {"key0": "1,0", "key1": "1,1"})
        _set_tod_kv(g, "GammaDestMin", {"key0": "0,0", "key1": "0,1"})
        _set_tod_kv(g, "GammaDestMax", {"key0": "1,0", "key1": "1,1"})
        _set_tod_kv(g, "GammaInterpolate", {"key0": "1,0", "key1": "1,1"})
        tod.append(g)
    return tod


def extract_obstacles(brush_raw, objects_raw, leveldata_raw, heightmap):
    """Parse brush.lst v0x0e prop/rock/wall AABBs + objects.lst trees for geometric clearance checks."""
    cgf_pos = [m.start() for m in re.finditer(rb"\xa0\x00\x00\x00levels\\", brush_raw)]
    if len(cgf_pos) < 2:
        raise ValueError("Unexpected brush.lst layout")
    stride = cgf_pos[1] - cgf_pos[0]
    cgfs = []
    for p in cgf_pos:
        nm = brush_raw[p + 4 : p + 132].split(b"\x00", 1)[0].decode("ascii", "replace").split("\\")[-1]
        bb = struct.unpack_from("<6f", brush_raw, p + stride - 24)
        cgfs.append((nm, bb))
    start_inst = cgf_pos[-1] + stride
    obstacles = []
    for m0 in re.finditer(rb"\xff\xff\xff\xff", brush_raw[start_inst:]):
        p = start_inst + m0.start()
        ci = struct.unpack_from("<I", brush_raw, p - 4)[0]
        if ci >= len(cgfs):
            continue
        nm, bb = cgfs[ci]
        low = nm.lower()
        if any(k in low for k in ("cloud", "gas", "aurora", "loginrock")):
            continue
        mt = struct.unpack_from("<12f", brush_raw, p + 12)
        pts = [
            (
                mt[0] * x + mt[1] * y + mt[2] * z + mt[3],
                mt[4] * x + mt[5] * y + mt[6] * z + mt[7],
                mt[8] * x + mt[9] * y + mt[10] * z + mt[11],
            )
            for x in (bb[0], bb[3])
            for y in (bb[1], bb[4])
            for z in (bb[2], bb[5])
        ]
        wbb = (
            min(q[0] for q in pts), min(q[1] for q in pts), min(q[2] for q in pts),
            max(q[0] for q in pts), max(q[1] for q in pts), max(q[2] for q in pts),
        )
        obstacles.append((nm, wbb, "brush"))
    ld_root = read_xml_bytes(leveldata_raw)
    veg = [el.get("FileName", "") for el in ld_root.findall("./Vegetation/Object")]
    n_obj = (len(objects_raw) - 4) // 16
    for i in range(n_obj):
        rx, ry, _zf, _b5, oi, _br, sc, _fl = struct.unpack_from("<HHBBBBfI", objects_raw, 4 + i * 16)
        fn = veg[oi].split("\\")[-1] if oi < len(veg) else f"oi{oi}"
        if any(k in fn.lower() for k in ("conifer", "filifera", "mature", "agedtree", "lodtree", "baobab")):
            x, y = rx / 32.0, ry / 32.0
            r = 1.2 * max(0.6, sc)
            tz = terrain_height(heightmap, x, y)
            obstacles.append((fn, (x - r, y - r, tz, x + r, y + r, tz + 6.0), "tree"))
    return obstacles


def min_obs_clearance(px, py, pz, obstacles):
    best = 999.0
    best_nm = ""
    for nm, w, _kind in obstacles:
        if w[5] < pz + 0.05 or w[2] > pz + 2.5:
            continue
        dx = max(w[0] - px, 0.0, px - w[3])
        dy = max(w[1] - py, 0.0, py - w[4])
        d = math.hypot(dx, dy)
        if d < best:
            best = d
            best_nm = nm
    return best, best_nm


def seg_pt_dist_xy(ax, ay, bx, by, px, py):
    vx, vy = bx - ax, by - ay
    l2 = vx * vx + vy * vy
    if l2 < 1e-9:
        return math.hypot(px - ax, py - ay)
    t = max(0.0, min(1.0, ((px - ax) * vx + (py - ay) * vy) / l2))
    return math.hypot(px - (ax + t * vx), py - (ay + t * vy))


def rewrite_mission(raw_10, raw_48, heightmap_10, required_cameras, required_positions, obstacles):
    root_10 = read_xml_bytes(raw_10)
    root_48 = read_xml_bytes(raw_48)

    objs_10 = root_10.find("Objects")
    objs_48 = root_48.find("Objects")
    if objs_10 is None or objs_48 is None:
        raise ValueError("Missing <Objects> in mission_mission0.xml")

    # Strip authentic 1.0 Birds flock entities + npcpath_boids so login_classic creates
    # zero CFlock objects (matching stock 4.8 Levels/login and eliminating CFlockManager
    # corruption/crashes on StartLevel LF5).
    removed_birds = []
    for el in list(objs_10):
        if (el.get("EntityClass") or "").lower() == "birds":
            removed_birds.append(el.get("Name") or el.get("EntityId") or "Birds")
            objs_10.remove(el)
    removed_boid_paths = 0
    boid_list = root_10.find("./CommonShapeList/npcpath_boids")
    if boid_list is not None:
        for child in list(boid_list):
            boid_list.remove(child)
            removed_boid_paths += 1

    # Rewrite skybox library references in <TimeEnvOption> to sibling login_classic.xml.
    sky_rewrites = 0
    for opt in root_10.findall("./TimeEnvSystem/TimeEnvOption"):
        for attr in ("sky_box_name", "cloud2d", "cloud3d"):
            val = opt.get(attr, "")
            if val.lower().startswith(SKYBOX_LIB_OLD.lower() + "."):
                opt.set(attr, SKYBOX_LIB_NEW + val[len(SKYBOX_LIB_OLD) :])
                sky_rewrites += 1
    if sky_rewrites < 5:
        raise ValueError(f"Expected >=5 skybox prefix rewrites in TimeEnvSystem, got {sky_rewrites}")

    # Add 4.8 <MRTSky> (without <MRTOcean>) with scattering zeroed, FogSkyRatio="0.0",
    # and explicit 4.8 <TimeofDayEnvSystem> so USE_MG="1" renders cleanly with zero black
    # horizon band and zero horizon whiteout (preserving USE_MG="0" classic rendering).
    removed_mrt = []
    for env_target in (root_10.find("Environment"), root_10.find("./EnvSetManager/EnvSet000/Environment")):
        if env_target is None:
            raise ValueError("1.0 mission_mission0.xml missing <Environment>")
        for tag in ("MRTSky", "MRTOcean"):
            existing = env_target.find(tag)
            if existing is not None:
                env_target.remove(existing)
                removed_mrt.append(tag)
        ET.SubElement(env_target, "MRTSky", MRT_SKY_ATTRS)
        fog_el = env_target.find("Fog")
        if fog_el is not None:
            fog_el.set("FogAtmosphereHeight", "300.0")
            fog_el.set("FogAtmosphereScale", "0.0")
            fog_el.set("FogDensity", "0.0")
            fog_el.set("FogSkyRatio", "0.0")
            fog_el.set("HeightFalloff", "0.0")
        env_state = env_target.find("EnvState")
        if env_state is not None:
            env_state.set("EnvColor", "195,188,180")
            env_state.set("OutdoorAmbientColor", "130,122,118")
            env_state.set("SunColor", "136,144,168")
            env_state.set("AmbientAmplify", "0.72")
            env_state.set("SunAmplify", "0.72")
            env_state.set("WindForce", "2.0")

    # Rotate TZ_Light sun to gently front-light the Elyos beach/character (avoiding SW
    # backlight and harsh blowout), balance TZ_Dark/TZ_Custom, and attach 4.8 gamma/MRT
    # attributes matching Levels/login.
    for opt in root_10.findall("./TimeEnvSystem/TimeEnvOption"):
        zname = opt.get("zonename")
        if zname == "TZ_Light":
            opt.set("env_color", "195,188,180")
            opt.set("sky_sun_direction", "35")
            opt.set("sky_sun_height", "28")
        elif zname == "TZ_Dark":
            opt.set("env_color", "168,180,204")
        elif zname == "TZ_Custom":
            opt.set("env_color", "168,166,164")
            opt.set("fog_color", "128,128,136")
            opt.set("fog_start", "100")
            opt.set("fog_end", "300")
        elif zname in ("TZ_Login_Light", "TZ_Login_Dark"):
            opt.set("env_color", "192,162,126")
            opt.set("fog_color", "138,118,108")
            opt.set("fog_start", "120")
            opt.set("env_windforce", "3.0")
            opt.set("sky_sun_direction", "300")
            opt.set("sky_sun_height", "58")
        for attr_k, attr_v in TIME_ENV_48_DEFAULTS.items():
            opt.set(attr_k, attr_v)

    old_tod = root_10.find("TimeofDayEnvSystem")
    if old_tod is not None:
        root_10.remove(old_tod)
    tod_el = build_time_of_day_system(root_48)
    tz_list = root_10.find("TimeEnvZoneList")
    if tz_list is not None:
        insert_idx = list(root_10).index(tz_list) + 1
        root_10.insert(insert_idx, tod_el)
    else:
        root_10.append(tod_el)

    by_name_10 = {el.get("Name"): el for el in objs_10 if el.get("Name")}
    by_name_48 = {el.get("Name"): el for el in objs_48 if el.get("Name")}

    # Track IDs/GUIDs across original 1.0 objects so new entities stay disjoint.
    used_eids = [int(el.get("EntityId")) for el in objs_10 if el.get("EntityId")]
    next_eid = max(used_eids) + 1
    used_guids = {int(el.get("EntityGUID")) & 0x7FFFFFFF for el in objs_10 if el.get("EntityGUID")}

    added_cameras = {}
    added_positions = {}

    def add_clone(new_name, src_name, pos=None, angles=None, fov=None, note=""):
        nonlocal next_eid
        if new_name in by_name_10:
            raise ValueError(f"Refusing to overwrite existing 1.0 object: {new_name}")
        src = by_name_10[src_name]
        clone = copy.deepcopy(src)
        clone.set("Name", new_name)
        clone.set("EntityId", str(next_eid))
        next_eid += 1
        clone.set("EntityGUID", alloc_guid(new_name, used_guids))
        if pos is not None:
            clone.set("Pos", fmt_vec(pos))
        if angles is not None:
            clone.set("Angles", fmt_vec(angles))
        if fov is not None:
            clone.set("FOV", f"{fov:.7g}")
        objs_10.append(clone)
        by_name_10[new_name] = clone
        record = {
            "source": src_name,
            "pos": clone.get("Pos"),
            "angles": clone.get("Angles"),
            "entityId": clone.get("EntityId"),
        }
        if clone.get("FOV") is not None:
            record["fov"] = clone.get("FOV")
        if note:
            record["note"] = note
        return record

    # Zoom out authentic 1.0 Camera_Login_{Light,Dark} before cloning Camera_Login_01..06 and
    # Camera_Race so the wider vista shows all 5 waterfalls, floating island, full Sanctum spires,
    # and a lower meadow ridge while staying strictly inside TZ_Login_Light with safe AGL.
    tz_login_poly = []
    for z_el in root_10.findall(".//timeenv_zone"):
        if z_el.get("name") == "TZ_Login_Light":
            tz_login_poly = [(float(d.get("x")), float(d.get("y"))) for d in z_el.findall("./points_info/points/data")]
            break
    if len(tz_login_poly) < 3:
        raise ValueError("Missing TZ_Login_Light polygon in 1.0 mission_mission0.xml")

    def _in_poly(px, py, poly):
        inside = False
        for i in range(len(poly)):
            x1, y1 = poly[i]
            x2, y2 = poly[(i + 1) % len(poly)]
            if ((y1 > py) != (y2 > py)) and (px < (x2 - x1) * (py - y1) / (y2 - y1) + x1):
                inside = not inside
        return inside

    login_cam_zoom = {}
    for base_login_cam in ("Camera_Login_Light", "Camera_Login_Dark"):
        c_el = by_name_10[base_login_cam]
        p0 = parse_vec(c_el.get("Pos"))
        a0 = parse_vec(c_el.get("Angles"))
        fwd0 = cam_forward(a0)
        new_pos = (
            p0[0] - fwd0[0] * LOGIN_CAMERA_PULLBACK_M,
            p0[1] - fwd0[1] * LOGIN_CAMERA_PULLBACK_M,
            p0[2] + LOGIN_CAMERA_DZ_M,
        )
        gz = terrain_height(heightmap_10, new_pos[0], new_pos[1])
        agl = new_pos[2] - gz
        if agl < 4.0:
            raise ValueError(f"{base_login_cam} pullback too low: agl={agl:.2f}m")
        if not _in_poly(new_pos[0], new_pos[1], tz_login_poly):
            raise ValueError(f"{base_login_cam} pullback exited TZ_Login_Light polygon: {new_pos}")
        obs_clr, obs_nm = min_obs_clearance(new_pos[0], new_pos[1], new_pos[2], obstacles)
        if obs_clr < 2.0:
            raise ValueError(f"{base_login_cam} pullback too close to {obs_nm}: {obs_clr:.2f}m")
        c_el.set("Pos", fmt_vec(new_pos))
        c_el.set("FOV", f"{CLASSIC_LOGIN_FOV:.7g}")
        login_cam_zoom[base_login_cam] = {
            "origPos": fmt_vec(p0),
            "newPos": fmt_vec(new_pos),
            "fov": CLASSIC_LOGIN_FOV,
            "aglM": round(agl, 2),
            "obsClearanceM": round(obs_clr, 2),
            "inTzLoginLight": True,
        }

    for new_name, src_name in LOGIN_CAMERA_CLONES.items():
        added_cameras[new_name] = add_clone(new_name, src_name)

    def add_faction_lineup(side, pfx, arc_spec):
        cx_c, cy_c = arc_spec["cx"], arc_spec["cy"]
        radius = arc_spec["radius"]
        base_deg = arc_spec["base_deg"]
        half_span = arc_spec["half_span_deg"]
        cam_dist = arc_spec["cam_dist"]
        all_dist = arc_spec["all_dist"]
        select_xy = arc_spec["select_xy"]
        select_cam_xy = arc_spec["select_cam_xy"]

        sel_pos = (select_xy[0], select_xy[1], terrain_height(heightmap_10, select_xy[0], select_xy[1]))
        sel_clr, sel_obs = min_obs_clearance(sel_pos[0], sel_pos[1], sel_pos[2], obstacles)
        if sel_clr < MIN_PEDESTAL_OBS_CLEARANCE_M:
            raise ValueError(f"Character_Position_{pfx}Select too close to {sel_obs}: {sel_clr:.2f}m")
        sel_cam = (
            select_cam_xy[0],
            select_cam_xy[1],
            max(terrain_height(heightmap_10, select_cam_xy[0], select_cam_xy[1]) + 0.75, sel_pos[2] + SELECT_CAM_Z_OFFSET),
        )
        sel_tgt = (sel_pos[0], sel_pos[1], sel_pos[2] + CLASS_TARGET_Z_OFFSET)
        added_positions[f"Character_Position_{pfx}Select"] = add_clone(
            f"Character_Position_{pfx}Select",
            f"Character_Position_{pfx}01",
            pos=sel_pos,
            angles=(0.0, 0.0, wrap_deg(char_yaw_to_point(sel_pos, sel_cam))),
            note=f"{side} rock-free select pedestal clr={sel_clr:.2f}m",
        )
        added_cameras[f"Camera_Select_{side}"] = add_clone(
            f"Camera_Select_{side}",
            f"Camera_{side}01",
            pos=sel_cam,
            angles=cam_angles_to_target(sel_cam, sel_tgt),
            fov=CLASSIC_CLASS_FOV,
            note=f"{side} select camera dh={math.hypot(sel_cam[0]-sel_pos[0], sel_cam[1]-sel_pos[1]):.2f}m FOV=60deg",
        )

        # Single-row concave amphitheater arc: every pedestal >= 1.50m clear of every rock,
        # wall, prop, and tree, and every camera placed radially inward so zero neighboring
        # characters enter the 0.90m corridor or 22 deg front cone.
        all_pts = []
        all_cams = []
        pedestal_light_specs = []
        min_ped_clr = 999.0
        min_los_clr = 999.0
        for idx, (cls_name, slot) in enumerate(CLASS_SLOTS):
            a_rad = math.radians(base_deg - half_span + idx * (2.0 * half_span / 11.0))
            px = cx_c + radius * math.cos(a_rad)
            py = cy_c + radius * math.sin(a_rad)
            pz = terrain_height(heightmap_10, px, py)
            p_vec = (px, py, pz)
            p_clr, p_obs = min_obs_clearance(px, py, pz, obstacles)
            if p_clr < MIN_PEDESTAL_OBS_CLEARANCE_M:
                raise ValueError(f"CLASS_Position_{pfx}{slot} ({cls_name}) too close to {p_obs}: {p_clr:.2f}m")
            min_ped_clr = min(min_ped_clr, p_clr)

            cx = cx_c + (radius - cam_dist) * math.cos(a_rad)
            cy = cy_c + (radius - cam_dist) * math.sin(a_rad)
            cam_pos = (cx, cy, max(terrain_height(heightmap_10, cx, cy) + 0.70, pz + CLASS_CAM_Z_OFFSET))
            tgt_pos = (px, py, pz + CLASS_TARGET_Z_OFFSET)
            cam_ang = cam_angles_to_target(cam_pos, tgt_pos)
            if abs(cam_ang[0]) > MAX_IND_CAM_PITCH_DEG:
                raise ValueError(f"Camera_{side}{cls_name} pitch too steep: {cam_ang[0]:.2f} deg")

            for step in range(21):
                t = step / 20.0
                sx, sy = cx + (px - cx) * t, cy + (py - cy) * t
                d_s, obs_s = min_obs_clearance(sx, sy, pz, obstacles)
                if d_s < MIN_PEDESTAL_OBS_CLEARANCE_M:
                    raise ValueError(f"Camera_{side}{cls_name} sightline blocked by {obs_s}: {d_s:.2f}m at t={t:.2f}")
                min_los_clr = min(min_los_clr, d_s)

            src_slot = slot if int(slot) <= 8 else "08"
            added_positions[f"CLASS_Position_{pfx}{slot}"] = add_clone(
                f"CLASS_Position_{pfx}{slot}",
                f"Character_Position_{pfx}{src_slot}",
                pos=p_vec,
                angles=(0.0, 0.0, wrap_deg(char_yaw_to_point(p_vec, cam_pos))),
                note=f"v6 {side} arc slot {slot} ({cls_name}) clr={p_clr:.2f}m",
            )
            added_cameras[f"Camera_{side}{cls_name}"] = add_clone(
                f"Camera_{side}{cls_name}",
                f"Camera_{side}{src_slot}",
                pos=cam_pos,
                angles=cam_ang,
                fov=CLASSIC_CLASS_FOV,
                note=f"v6 {side} radial cam d={math.dist(cam_pos, tgt_pos):.2f}m FOV=60deg",
            )

            fv = cam_forward(cam_ang)
            tv = sub_vec(tgt_pos, cam_pos)
            td = math.sqrt(sum(c * c for c in tv))
            dot = sum(a * b for a, b in zip(fv, tv)) / td
            if dot < 0.9999:
                raise ValueError(f"Camera_{side}{cls_name} alignment error: dot={dot:.6f}")

            all_pts.append(p_vec)
            all_cams.append(cam_pos)
            # Gentle individual key light (zero stacked 11m group fill!) so portraits keep natural skin shading.
            l_dir = normalize_horiz(sub_vec(cam_pos, p_vec))
            l_rgb = (1.0, 0.93, 0.85, 1.0) if side == "Light" else (0.88, 0.93, 1.0, 1.0)
            l_int = 0.34 if side == "Light" else 0.42
            pedestal_light_specs.append((
                f"AF_Cls{pfx}{slot}_Key",
                (p_vec[0] + l_dir[0] * 1.4, p_vec[1] + l_dir[1] * 1.4, p_vec[2] + 1.55),
                l_rgb,
                (0.0, 2.3, l_int),
            ))

        # Assert zero neighboring-character occlusion in every individual camera corridor/cone.
        for i in range(12):
            px, py, _ = all_pts[i]
            cx, cy, _ = all_cams[i]
            vx, vy = px - cx, py - cy
            vl = math.hypot(vx, vy)
            for j in range(12):
                if j == i:
                    continue
                ox, oy, _ = all_pts[j]
                d_corr = seg_pt_dist_xy(cx, cy, px, py, ox, oy)
                if d_corr < OCC_CORRIDOR_M:
                    raise ValueError(f"{side} slot {i+1} occluded by slot {j+1}: corridor={d_corr:.2f}m")
                wx, wy = ox - cx, oy - cy
                wl = math.hypot(wx, wy)
                if wl > 1e-3 and wl < vl * 1.05:
                    ang_deg = math.degrees(math.acos(max(-1.0, min(1.0, (vx * wx + vy * wy) / (vl * wl)))))
                    if ang_deg < OCC_HALF_CONE_DEG:
                        raise ValueError(f"{side} slot {i+1} occluded by slot {j+1}: cone={ang_deg:.1f}deg")

        min_all_pair = min(
            math.dist(all_pts[a][:2], all_pts[b][:2])
            for a in range(12)
            for b in range(a + 1, 12)
        )
        if min_all_pair < MIN_EXTRA_PEDESTAL_SPACING:
            raise ValueError(f"{side} arc pedestal spacing too tight: {min_all_pair:.3f}m")

        # Group camera looking straight along arc symmetry axis framing all 12 cleanly.
        avg_x = sum(p[0] for p in all_pts) / 12.0
        avg_y = sum(p[1] for p in all_pts) / 12.0
        avg_z = sum(p[2] for p in all_pts) / 12.0
        base_rad = math.radians(base_deg)
        all_cam_x = cx_c + (radius - all_dist) * math.cos(base_rad)
        all_cam_y = cy_c + (radius - all_dist) * math.sin(base_rad)
        all_cam_gz = terrain_height(heightmap_10, all_cam_x, all_cam_y)
        all_cam = (
            all_cam_x,
            all_cam_y,
            max(all_cam_gz + 1.00, avg_z + CLASS_ALL_CAM_Z_OFFSET),
        )
        all_tgt = (avg_x, avg_y, avg_z + CLASS_ALL_TARGET_Z_OFFSET)
        all_ang = cam_angles_to_target(all_cam, all_tgt)
        # Hard-assert eye-level ClassAll camera (no cliff-perch bird's-eye view) and clear terrain rays.
        cam_z_delta = abs(all_cam[2] - avg_z)
        if cam_z_delta > MAX_CLASS_ALL_Z_DELTA_M:
            raise ValueError(f"Camera_{side}ClassAll z delta too large: {cam_z_delta:.2f}m (cam_z={all_cam[2]:.2f}, avg_ped_z={avg_z:.2f})")
        if abs(all_ang[0]) > MAX_CLASS_ALL_PITCH_DEG:
            raise ValueError(f"Camera_{side}ClassAll pitch too steep: {all_ang[0]:.2f} deg (max {MAX_CLASS_ALL_PITCH_DEG})")
        min_ray_terrain_clr = 999.0
        for p in all_pts:
            pz_t = p[2] + CLASS_ALL_TARGET_Z_OFFSET
            for step in range(1, 20):
                t = step / 20.0
                rx = all_cam[0] + (p[0] - all_cam[0]) * t
                ry = all_cam[1] + (p[1] - all_cam[1]) * t
                rz = all_cam[2] + (pz_t - all_cam[2]) * t
                clr_t = rz - terrain_height(heightmap_10, rx, ry)
                min_ray_terrain_clr = min(min_ray_terrain_clr, clr_t)
                if clr_t < MIN_RAY_TERRAIN_CLEAR_M:
                    raise ValueError(f"Camera_{side}ClassAll ray clipped terrain at ({rx:.1f},{ry:.1f}): clr={clr_t:.2f}m")
        all_fov = arc_spec.get("all_fov", CLASSIC_CLASS_ALL_FOV)
        added_cameras[f"Camera_{side}ClassAll"] = add_clone(
            f"Camera_{side}ClassAll",
            f"Camera_{side}All",
            pos=all_cam,
            angles=all_ang,
            fov=all_fov,
            note=f"v8 {side} eye-level arc group camera d={math.dist(all_cam, all_tgt):.2f}m pitch={all_ang[0]:.2f}deg FOV={math.degrees(all_fov):.0f}deg",
        )

        fwd_all = cam_forward(all_ang)
        fl_h = math.hypot(fwd_all[0], fwd_all[1])
        max_half_deg = max(
            math.degrees(math.acos(max(-1.0, min(1.0, ((p[0] - all_cam[0]) * fwd_all[0] + (p[1] - all_cam[1]) * fwd_all[1]) / (math.hypot(p[0] - all_cam[0], p[1] - all_cam[1]) * fl_h)))))
            for p in all_pts
        )
        hfov_half_deg = math.degrees(math.atan(math.tan(all_fov * 0.5) * (16.0 / 9.0)))
        if max_half_deg > hfov_half_deg - 6.0:
            raise ValueError(f"{side} lineup exceeds safe 16:9 HFOV margin: max_half_deg={max_half_deg:.2f} vs safe {hfov_half_deg - 6.0:.2f}")

        # Strict floor-level rock/ammonite/prop clearance along every ClassAll ray.
        min_all_ray_obs_clr = 999.0
        for p in all_pts:
            for step in range(21):
                t = step / 20.0
                rx = all_cam[0] + (p[0] - all_cam[0]) * t
                ry = all_cam[1] + (p[1] - all_cam[1]) * t
                d_r, obs_r = min_obs_clearance(rx, ry, avg_z - 0.15, obstacles)
                if d_r < MIN_PEDESTAL_OBS_CLEARANCE_M:
                    raise ValueError(f"Camera_{side}ClassAll ray too close to {obs_r} at ({rx:.1f},{ry:.1f}): {d_r:.2f}m")
                min_all_ray_obs_clr = min(min_all_ray_obs_clr, d_r)

        return {
            "minSpacingM": round(min_all_pair, 3),
            "minObstacleClearanceM": round(min_ped_clr, 3),
            "minLosClearanceM": round(min_los_clr, 3),
            "minAllRayObsClrM": round(min_all_ray_obs_clr, 3),
            "selectClearanceM": round(sel_clr, 3),
            "classAllPitchDeg": round(all_ang[0], 2),
            "classAllZDeltaM": round(cam_z_delta, 2),
            "minRayTerrainClrM": round(min_ray_terrain_clr, 2),
            "occludedPairs": 0,
            "maxHalfAngleDeg": round(max_half_deg, 2),
            "hfovHalfDeg": round(hfov_half_deg, 2),
        }, pedestal_light_specs

    elyos_lineup, elyos_lights = add_faction_lineup("Light", "L", ELYOS_ARC_SPEC)
    asmo_lineup, asmo_lights = add_faction_lineup("Dark", "D", ASMO_ARC_SPEC)

    # Retune authentic 1.0 Camera_Custom_{Light,Dark} and Zoomin_{Light,Dark} to 4.8 telephoto
    # framing (FOV=60 deg, dh=4.55m full-body inside testbox_01a / dh=2.08m zoomin face shot)
    # so Character Creation no longer suffers 80 deg fisheye distortion.
    for cam_name, pos_name, target_dh, target_dz, fov in (
        ("Camera_Custom_Light", "Character_Position_Lcustom", 4.55, 1.38, CLASSIC_CUSTOM_FOV),
        ("Camera_Custom_Dark", "Character_Position_Dcustom", 4.55, 1.38, CLASSIC_CUSTOM_FOV),
        ("Camera_Custom_Zoomin_Light", "Character_Position_Lcustom", 2.08, 1.64, 0.523599),
        ("Camera_Custom_Zoomin_Dark", "Character_Position_Dcustom", 2.08, 1.64, 0.523599),
    ):
        c_el = by_name_10[cam_name]
        p_el = by_name_10[pos_name]
        pv = parse_vec(p_el.get("Pos"))
        cv = parse_vec(c_el.get("Pos"))
        dir_h = normalize_horiz(sub_vec(cv, pv))
        new_pos = (pv[0] + dir_h[0] * target_dh, pv[1] + dir_h[1] * target_dh, pv[2] + target_dz)
        tgt_z = pv[2] + (1.62 if "Zoomin" in cam_name else 0.96)
        c_el.set("Pos", fmt_vec(new_pos))
        c_el.set("Angles", fmt_vec(cam_angles_to_target(new_pos, (pv[0], pv[1], tgt_z))))
        c_el.set("FOV", f"{fov:.7g}")

    # Collect binary staticdeferredlights.lst specs (NO dead XML DeferredLight entities).
    deferred_light_specs = list(SELECT_STATIC_LIGHTS) + list(CUSTOM_STATIC_LIGHTS) + elyos_lights + asmo_lights
    added_lights = [spec[0] for spec in deferred_light_specs]

    # Derive Camera_Custom_{L,D}Rider by transforming 4.8's local camera pullback
    # from the 4.8 pedestal yaw frame into the 1.0 pedestal yaw frame.
    for new_name, base_cam_10, base_pos_10 in RIDER_SPECS:
        p48 = parse_vec(by_name_48[base_pos_10].get("Pos"))
        pa48 = parse_vec(by_name_48[base_pos_10].get("Angles"))
        c48 = parse_vec(by_name_48[base_cam_10].get("Pos"))
        r48 = parse_vec(by_name_48[new_name].get("Pos"))
        ca48 = parse_vec(by_name_48[base_cam_10].get("Angles"))
        ra48 = parse_vec(by_name_48[new_name].get("Angles"))
        local_delta = rot_z(sub_vec(r48, c48), -pa48[2])
        ang_delta = sub_vec(ra48, ca48)

        pa10 = parse_vec(by_name_10[base_pos_10].get("Angles"))
        c10 = parse_vec(by_name_10[base_cam_10].get("Pos"))
        ca10 = parse_vec(by_name_10[base_cam_10].get("Angles"))
        world_delta = rot_z(local_delta, pa10[2])
        rider_pos = add_vec(c10, world_delta)
        rider_ang = add_vec(ca10, ang_delta)
        rider_ang = (rider_ang[0], rider_ang[1], wrap_deg(rider_ang[2]))
        added_cameras[new_name] = add_clone(
            new_name,
            base_cam_10,
            pos=rider_pos,
            angles=rider_ang,
            fov=CLASSIC_CUSTOM_FOV,
            note=f"4.8 local pullback {tuple(round(v, 4) for v in local_delta)} rotated to 1.0 yaw {pa10[2]:.4f}",
        )

    # Derive Character_Position_{Lcustom_target_02,Dcustom_target_03} from 4.8 local offsets.
    for new_name, base_pos_name in CUSTOM_TARGET_SPECS:
        p48 = parse_vec(by_name_48[base_pos_name].get("Pos"))
        pa48 = parse_vec(by_name_48[base_pos_name].get("Angles"))
        t48 = parse_vec(by_name_48[new_name].get("Pos"))
        ta48 = parse_vec(by_name_48[new_name].get("Angles"))
        local_delta = rot_z(sub_vec(t48, p48), -pa48[2])
        ang_delta = sub_vec(ta48, pa48)

        p10 = parse_vec(by_name_10[base_pos_name].get("Pos"))
        pa10 = parse_vec(by_name_10[base_pos_name].get("Angles"))
        target_pos = add_vec(p10, rot_z(local_delta, pa10[2]))
        target_ang = add_vec(pa10, ang_delta)
        target_ang = (target_ang[0], target_ang[1], wrap_deg(target_ang[2]))
        added_positions[new_name] = add_clone(
            new_name,
            base_pos_name,
            pos=target_pos,
            angles=target_ang,
            note=f"4.8 local offset {tuple(round(v, 4) for v in local_delta)} rotated to 1.0 yaw {pa10[2]:.4f}",
        )

    # Validate every single Game.dll camera and position name is present and typed cleanly.
    for cam in required_cameras:
        el = by_name_10.get(cam)
        if el is None:
            raise ValueError(f"Missing required 4.8 camera in mission_mission0.xml: {cam}")
        if el.get("Type") != "Camera" or el.get("EntityClass") != "CameraSource":
            raise ValueError(f"Unexpected type/class for camera {cam}: {el.get('Type')}/{el.get('EntityClass')}")
        parse_vec(el.get("Pos"))
        parse_vec(el.get("Angles"))
        fov = float(el.get("FOV"))
        if not (0.2 < fov < 2.5):
            raise ValueError(f"Out-of-range FOV for {cam}: {fov}")

    for pos in required_positions:
        el = by_name_10.get(pos)
        if el is None:
            raise ValueError(f"Missing required 4.8 position in mission_mission0.xml: {pos}")
        if el.get("Type") != "SimpleEntity" or el.get("EntityClass") != "BasicEntity":
            raise ValueError(f"Unexpected type/class for position {pos}: {el.get('Type')}/{el.get('EntityClass')}")
        parse_vec(el.get("Pos"))
        parse_vec(el.get("Angles"))

    all_eids = [el.get("EntityId") for el in objs_10 if el.get("EntityId")]
    if len(all_eids) != len(set(all_eids)):
        raise ValueError("Duplicate EntityId detected in mission_mission0.xml")
    all_guids = [el.get("EntityGUID") for el in objs_10 if el.get("EntityGUID")]
    if len(all_guids) != len(set(all_guids)):
        raise ValueError("Duplicate EntityGUID detected in mission_mission0.xml")
    # Ensure zero remaining Birds entities, zero npcpath_boid children, zero MRTOcean,
    # zero dead XML DeferredLight stubs, and MRTSky present in both Environment blocks.
    if any((el.get("EntityClass") or "").lower() == "birds" for el in objs_10):
        raise ValueError("Residual Birds entity remained in mission_mission0.xml")
    if any((el.get("EntityClass") or "").lower() == "deferredlight" for el in objs_10):
        raise ValueError("Dead XML DeferredLight entity remained in mission_mission0.xml")
    rem_boids = root_10.find("./CommonShapeList/npcpath_boids")
    if rem_boids is not None and len(list(rem_boids)) != 0:
        raise ValueError("Residual npcpath_boid entry remained in mission_mission0.xml")
    for env_target in (root_10.find("Environment"), root_10.find("./EnvSetManager/EnvSet000/Environment")):
        if env_target.find("MRTOcean") is not None:
            raise ValueError("Residual <MRTOcean> remained in mission_mission0.xml")
        if env_target.find("MRTSky") is None:
            raise ValueError("Missing <MRTSky> in mission_mission0.xml")
        if env_target.find("Fog").get("FogSkyRatio") != "0.0":
            raise ValueError("Expected FogSkyRatio=0.0 in mission_mission0.xml")
    tod_groups = root_10.findall("./TimeofDayEnvSystem/TimeofDayGroup")
    tod_names = {g.get("zonename") for g in tod_groups}
    expected_tod = {p[0] for p in TOD_CLASSIC_PRESETS}
    if tod_names != expected_tod:
        raise ValueError(f"Unexpected TimeofDayGroup set: {sorted(tod_names)} != {sorted(expected_tod)}")
    expected_fx_zones = {p[0] for p in TOD_CLASSIC_PRESETS if p[12]}
    for grp in tod_groups:
        zn = grp.get("zonename")
        for ztag in ("fogskyratio", "LayerFogOpacity"):
            kv = grp.find(f"{ztag}/keyvalue")
            if kv is None or kv.get("key0") != "0,0":
                raise ValueError(f"Expected {zn}/{ztag} key0='0,0', got {None if kv is None else kv.attrib}")
        if zn in expected_fx_zones:
            for ctag in ("cloud2d", "cloud3d"):
                kv = grp.find(f"{ctag}/keyvalue")
                if kv is None or "login_classic.Weather.Login" not in kv.get("key0", ""):
                    raise ValueError(f"Expected {zn}/{ctag} classic login clouds, got {None if kv is None else kv.attrib}")
            kv_ln = grp.find("sky_lens_name/keyvalue")
            if kv_ln is None or kv_ln.get("key0") != "0.000000,Sun_Evening":
                raise ValueError(f"Expected {zn}/sky_lens_name='0.000000,Sun_Evening', got {None if kv_ln is None else kv_ln.attrib}")
            for stag in ("sky_lens_check", "sky_sun_check", "SunMultiplier", "SunShaftDisplayRatio", "env_windforce"):
                kv = grp.find(f"{stag}/keyvalue")
                val = float((kv.get("key0", "0,0") if kv is not None else "0,0").split(",", 1)[0])
                if val <= 0.0:
                    raise ValueError(f"Expected {zn}/{stag} > 0, got {None if kv is None else kv.attrib}")
            # Keep MRTSky scattering strictly 0.0 so the dome never paints a milky veil over clouds.
            for ztag in ("RayleighScattering", "MieScattering"):
                kv = grp.find(f"{ztag}/keyvalue")
                val = float((kv.get("key0", "0,0") if kv is not None else "0,0").split(",", 1)[0])
                if val != 0.0:
                    raise ValueError(f"Expected {zn}/{ztag} == 0.0, got {None if kv is None else kv.attrib}")
        else:
            for ztag in ("RayleighScattering", "MieScattering", "SunMultiplier", "env_windforce"):
                kv = grp.find(f"{ztag}/keyvalue")
                if kv is None or kv.get("key0") != "0,0":
                    raise ValueError(f"Expected {zn}/{ztag} key0='0,0', got {None if kv is None else kv.attrib}")
    # Ensure all 4.x expansion slots stay separated from 1.0 and fellow flank slots.
    for pfx in ("L", "D"):
        pts = [parse_vec(by_name_10[f"CLASS_Position_{pfx}{i:02d}"].get("Pos")) for i in range(1, 13)]
        min_extra = min(math.dist(pts[a][:2], pts[b][:2]) for a in range(8, 12) for b in range(12) if a != b)
        if min_extra < MIN_EXTRA_PEDESTAL_SPACING:
            raise ValueError(f"Duplicate/crowded extra CLASS_Position_{pfx}*: min_extra={min_extra:.3f}m")

    out_bytes = ET.tostring(root_10, encoding="utf-8", xml_declaration=False)
    # Round-trip check + residual path check
    ET.fromstring(out_bytes)
    if re.search(rb"levels[\\/]+login[\\/]", out_bytes, re.IGNORECASE):
        raise ValueError("Residual levels\\login\\ reference remained in mission_mission0.xml")

    stats = {
        "originalObjects": len(objs_10) - len(added_cameras) - len(added_positions),
        "totalObjects": len(objs_10),
        "addedCameras": len(added_cameras),
        "addedPositions": len(added_positions),
        "staticDeferredLights": added_lights,
        "removedBirdsEntities": removed_birds,
        "removedBoidPaths": removed_boid_paths,
        "removedMrtTags": removed_mrt,
        "timeOfDayGroups": [p[0] for p in TOD_CLASSIC_PRESETS],
        "skyboxPrefixRewrites": sky_rewrites,
        "loginCameraZoom": login_cam_zoom,
        "elyosLineup": elyos_lineup,
        "asmoLineup": asmo_lineup,
        "cameraMappings": added_cameras,
        "positionMappings": added_positions,
    }
    return out_bytes, deferred_light_specs, stats


def build_skybox_xml(classic_root, client_root):
    with read_pak(classic_root / "Data/skybox/xml/xml.pak") as z:
        src_xml = z.read("login.xml").decode("utf-8")
    root = ET.fromstring(src_xml)
    if root.tag != "SkyboxLibrary" or root.get("Name") != SKYBOX_LIB_OLD:
        raise ValueError(f"Unexpected 1.0 skybox login.xml header: {root.tag} Name={root.get('Name')}")
    root.set("Name", SKYBOX_LIB_NEW)
    # 4.8 replaced Data/skybox/lf1/lf1_daylight with a flat cyan dome, and both 1.0/4.8
    # login_clouds.dds and lf1*_clouds.dds have alpha=0 (completely invisible). Point
    # Weather.Login at stock 4.8 lf3dusk skybox + real alpha-masked clouds_RGBA_dusk.dds
    # (CLOUDLAYERS.pak) with active 2D/3D cloud scroll speeds and zero stock archive edits.
    for sb in root.findall("Skybox"):
        if sb.get("Name") == "Weather.Login":
            params = sb.find("Params")
            if params is not None:
                params.attrib.update(LOGIN_WEATHER_SKYBOX_48)

    # Verify every DDS texture referenced by the classic skybox library exists in 4.8 NA.
    tex_refs = sorted({
        val.replace("/", "\\")
        for params in root.iter("Params")
        for key, val in params.attrib.items()
        if ("texture" in key.lower()) and val
    })
    missing = []
    verified = []
    pak_cache = {}
    for ref in tex_refs:
        rel = Path(ref)
        folder = client_root / rel.parent
        filename = rel.name.lower()
        found = False
        if (client_root / rel).is_file():
            found = True
        elif folder.is_dir():
            for pak in sorted(folder.glob("*.pak")):
                if pak not in pak_cache:
                    with read_pak(pak) as pz:
                        pak_cache[pak] = {n.replace("\\", "/").split("/")[-1].lower() for n in pz.namelist()}
                if filename in pak_cache[pak]:
                    found = True
                    break
        if found:
            verified.append(ref)
        else:
            missing.append(ref)
    if missing:
        raise ValueError(f"Classic skybox textures missing in 4.8 NA: {missing}")

    # Preserve exact CRLF-clean UTF-8 XML matching 4.8 Data/skybox/xml entries.
    payload = ET.tostring(root, encoding="utf-8", xml_declaration=False)
    ET.fromstring(payload)
    return payload, verified


def extract_music(classic_root, out_root, write_repo_assets):
    pak_path = classic_root / "Sounds/music/Pak_001.pak"
    repo_assets = HERE / "assets"
    results = []
    with read_pak(pak_path) as z:
        lookup = {name.replace("\\", "/").lower(): name for name in z.namelist()}
        for src_name, dst_name in MUSIC_MAP:
            member = lookup.get(src_name.lower())
            if member is None:
                raise ValueError(f"Missing 1.0 music entry {src_name} in {pak_path}")
            raw = z.read(member)
            if raw[:4] != b"OggS" or b"\x01vorbis" not in raw[:64]:
                raise ValueError(f"Invalid Ogg Vorbis header in {src_name}")
            digest = sha256(raw)
            stage_dst = out_root / "Sounds/music" / dst_name
            stage_dst.parent.mkdir(parents=True, exist_ok=True)
            stage_dst.write_bytes(raw)
            assert sha256(stage_dst.read_bytes()) == digest
            repo_dst = None
            if write_repo_assets:
                repo_assets.mkdir(parents=True, exist_ok=True)
                repo_dst = repo_assets / dst_name
                repo_dst.write_bytes(raw)
                assert sha256(repo_dst.read_bytes()) == digest
            results.append({
                "sourceEntry": member,
                "stagedPath": f"Sounds/music/{dst_name}",
                "repoAssetPath": str(repo_dst.relative_to(HERE.parent.parent)).replace("\\", "/") if repo_dst else None,
                "size": len(raw),
                "sha256": digest,
                "headerHex": raw[:16].hex(),
            })
    return results


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--classic", type=Path, required=True, help="path to Aion 1.x classic client root")
    parser.add_argument("--client", type=Path, required=True, help="path to 4.8 NA client root")
    parser.add_argument("--output", type=Path, required=True, help="fresh external staging output directory")
    parser.add_argument("--no-write-repo-assets", action="store_true")
    args = parser.parse_args()

    classic = args.classic.resolve()
    client = args.client.resolve()
    out = args.output.resolve()
    if out.exists():
        raise ValueError(f"Use a fresh staging directory: {out} already exists")
    if out.is_relative_to(client):
        raise ValueError(f"Staging directory must be outside client root: {out}")

    required_cameras, required_positions = load_game_dll_tables(client / "bin64/Game.dll")
    out.mkdir(parents=True)

    level_dir_out = out / "Levels/login_classic"
    level_dir_out.mkdir(parents=True)

    # 1. Copy unchanged companion PAKs byte-identically and verify every entry's CRC32/size.
    companion_checks = []
    for name in COMPANION_PAKS:
        src = classic / "Levels/login" / name
        dst = level_dir_out / name
        raw = src.read_bytes()
        dst.write_bytes(raw)
        ver, entries = verify_raw_pak(dst)
        assert sha256(dst.read_bytes()) == sha256(raw)
        companion_checks.append({
            "path": f"Levels/login_classic/{name}",
            "pakVersion": ver,
            "entries": len(entries),
            "size": len(raw),
            "sha256": sha256(raw),
            "byteIdenticalTo10": True,
        })

    # 1b. Rebuild Levels/login_classic/terrainlm.pak fixing 1.0 -> 4.8 cover_shadow_info.dat
    # (32B/cell -> 24B/cell; 0/1024 mismatches vs 4.8) while keeping all 5 cover_*.dds identical.
    _, tlm_10_entries = read_raw_pak_entries(classic / "Levels/login" / TERRAINLM_PAK)
    _, tlm_48_entries = read_raw_pak_entries(client / "Levels/login" / TERRAINLM_PAK)
    tlm_48_map = {n.lower(): d for n, d in tlm_48_entries}
    tlm_stream = io.BytesIO()
    tlm_orig_dds_hashes = {}
    with zipfile.ZipFile(tlm_stream, "w", compression=zipfile.ZIP_DEFLATED) as tz:
        for entry_name, entry_raw in tlm_10_entries:
            if entry_name.lower() == "newterrain/cover_shadow_info.dat":
                payload = convert_cover_shadow_info_10_to_48(
                    entry_raw, ref_48=tlm_48_map.get("newterrain/cover_shadow_info.dat")
                )
            else:
                payload = entry_raw
                tlm_orig_dds_hashes[entry_name] = sha256(entry_raw)
            tz.writestr(entry_name, payload)
    tlm_bytes = bytes(encode_pak(tlm_stream.getvalue()))
    dst_tlm = level_dir_out / TERRAINLM_PAK
    dst_tlm.write_bytes(tlm_bytes)
    with read_pak(dst_tlm) as check_tlm:
        assert check_tlm.testzip() is None
        for dds_name, h in tlm_orig_dds_hashes.items():
            assert sha256(check_tlm.read(dds_name)) == h, f"Altered DDS in terrainlm.pak: {dds_name}"
        repacked_csi = check_tlm.read("newterrain/cover_shadow_info.dat")
        assert len(repacked_csi) == 24576
        if "newterrain/cover_shadow_info.dat" in tlm_48_map:
            assert repacked_csi == tlm_48_map["newterrain/cover_shadow_info.dat"]
    ver_tlm, entries_tlm = verify_raw_pak(dst_tlm)
    terrainlm_check = {
        "path": f"Levels/login_classic/{TERRAINLM_PAK}",
        "pakVersion": ver_tlm,
        "entries": len(entries_tlm),
        "size": len(tlm_bytes),
        "sha256": sha256(tlm_bytes),
        "byteIdenticalTo10": False,
        "changedEntries": ["newterrain/cover_shadow_info.dat"],
        "coverShadowInfoBytes": 24576,
    }

    # 2. Rebuild Levels/login_classic/Level.pak preserving all untouched entries byte-identically
    # and adding binary staticdeferredlights.lst (ver=3, 220 B records).
    with read_pak(client / "Levels/login/Level.pak") as z48:
        mission_48 = z48.read("mission_mission0.xml")

    src_level_pak = classic / "Levels/login/Level.pak"
    changed = {}
    orig_hashes = {}
    with read_pak(src_level_pak) as z10:
        for info in z10.infolist():
            orig_hashes[info.filename] = sha256(z10.read(info.filename))
        changed["levelinfo.xml"] = rewrite_levelinfo(z10.read("levelinfo.xml"))
        changed["leveldata.xml"], leveldata_stats = rewrite_leveldata(z10.read("leveldata.xml"))
        changed["mission_mission0.xml"], deferred_light_specs, mission_stats = rewrite_mission(
            z10.read("mission_mission0.xml"),
            mission_48,
            z10.read("terrain/land_map.h32"),
            required_cameras,
            required_positions,
            extract_obstacles(
                z10.read("brush.lst"),
                z10.read("objects.lst"),
                z10.read("leveldata.xml"),
                z10.read("terrain/land_map.h32"),
            ),
        )
        deferred_bytes = build_static_deferred_lights(deferred_light_specs)
        stream = io.BytesIO()
        with zipfile.ZipFile(stream, "w") as target:
            for info in z10.infolist():
                payload = changed.get(info.filename, z10.read(info.filename))
                target.writestr(copy.copy(info), payload)
            target.writestr("staticdeferredlights.lst", deferred_bytes, compress_type=zipfile.ZIP_DEFLATED)
        level_pak_bytes = bytes(encode_pak(stream.getvalue()))

    dst_level_pak = level_dir_out / "Level.pak"
    dst_level_pak.write_bytes(level_pak_bytes)

    # Round-trip verification of rebuilt Level.pak
    with read_pak(dst_level_pak) as check_z:
        assert check_z.testzip() is None
        expected_names = list(orig_hashes.keys()) + ["staticdeferredlights.lst"]
        assert check_z.namelist() == expected_names
        diffs = sorted(n for n, h in orig_hashes.items() if sha256(check_z.read(n)) != h)
        assert diffs == ["leveldata.xml", "levelinfo.xml", "mission_mission0.xml"], diffs
        repacked_sdl = check_z.read("staticdeferredlights.lst")
        assert repacked_sdl == deferred_bytes
        hdr = struct.unpack_from("<4sIII", repacked_sdl, 0)
        assert hdr == (b"AION", 1, 3, len(deferred_light_specs)), hdr
        assert len(repacked_sdl) == 16 + hdr[3] * STATIC_DEFERRED_RECORD_BYTES
        # Re-verify every required camera & position from the repacked archive itself.
        repacked_mission = ET.fromstring(check_z.read("mission_mission0.xml"))
        repacked_objs = {el.get("Name"): el for el in repacked_mission.find("Objects") if el.get("Name")}
        missing_cams = sorted(set(required_cameras) - set(repacked_objs))
        missing_pos = sorted(set(required_positions) - set(repacked_objs))
        assert not missing_cams, missing_cams
        assert not missing_pos, missing_pos
        for xml_name in ("levelinfo.xml", "leveldata.xml", "mission_mission0.xml"):
            if re.search(rb"levels[\\/]+login[\\/]", check_z.read(xml_name), re.IGNORECASE):
                raise ValueError(f"Residual levels\\login\\ path in repacked {xml_name}")
        if b'Render_SkyCloud="1"' not in check_z.read("leveldata.xml"):
            raise ValueError("Missing Render_SkyCloud=\"1\" in repacked leveldata.xml")
    ver_lvl, entries_lvl = verify_raw_pak(dst_level_pak)

    # 3. Stage sibling classic skybox library XML (leaving stock Data/skybox/xml/xml.pak untouched).
    skybox_bytes, verified_sky_tex = build_skybox_xml(classic, client)
    skybox_dst = out / f"Data/skybox/xml/{SKYBOX_LIB_NEW}.xml"
    skybox_dst.parent.mkdir(parents=True, exist_ok=True)
    skybox_dst.write_bytes(skybox_bytes)

    # 4. Extract all 3 authentic 1.0 login/creation music OGGs.
    music_checks = extract_music(classic, out, write_repo_assets=not args.no_write_repo_assets)

    receipt = {
        "feature": "aetherfall-classic-login-assets",
        "classicSource": str(classic),
        "clientReference": str(client),
        "outputRoot": str(out),
        "gameDllRequiredCameras": len(set(required_cameras)),
        "gameDllCameraSlots": len(required_cameras),
        "gameDllRequiredPositions": len(set(required_positions)),
        "gameDllPositionSlots": len(required_positions),
        "levelPak": {
            "path": "Levels/login_classic/Level.pak",
            "pakVersion": ver_lvl,
            "entries": len(entries_lvl),
            "changedEntries": ["leveldata.xml", "levelinfo.xml", "mission_mission0.xml"],
            "addedEntries": ["staticdeferredlights.lst"],
            "unchangedEntries": len(entries_lvl) - 4,
            "size": len(level_pak_bytes),
            "sha256": sha256(level_pak_bytes),
            "staticDeferredLightCount": len(deferred_light_specs),
            "leveldataRewrites": leveldata_stats,
            "missionStats": mission_stats,
        },
        "terrainlmPak": terrainlm_check,
        "companionPaks": companion_checks,
        "skyboxLibrary": {
            "path": f"Data/skybox/xml/{SKYBOX_LIB_NEW}.xml",
            "libraryName": SKYBOX_LIB_NEW,
            "size": len(skybox_bytes),
            "sha256": sha256(skybox_bytes),
            "verifiedTexturesIn48": verified_sky_tex,
        },
        "musicTracks": music_checks,
    }
    (out / "manifest.json").write_text(json.dumps(receipt, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({
        "output": str(out),
        "levelPakSha256": receipt["levelPak"]["sha256"],
        "levelPakSize": receipt["levelPak"]["size"],
        "terrainlmPakSha256": receipt["terrainlmPak"]["sha256"],
        "terrainlmPakSize": receipt["terrainlmPak"]["size"],
        "staticDeferredLightCount": receipt["levelPak"]["staticDeferredLightCount"],
        "addedCameras": mission_stats["addedCameras"],
        "addedPositions": mission_stats["addedPositions"],
        "totalObjects": mission_stats["totalObjects"],
        "verifiedCameras": len(set(required_cameras)),
        "verifiedPositions": len(set(required_positions)),
        "skyboxSha256": receipt["skyboxLibrary"]["sha256"],
        "skyboxTextures": len(verified_sky_tex),
        "music": [{k: m[k] for k in ("stagedPath", "size", "sha256")} for m in music_checks],
    }, indent=2))


if __name__ == "__main__":
    main()
