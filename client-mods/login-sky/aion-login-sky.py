#!/usr/bin/env python3
"""Bring the moving clouds back to the repack's classic (1.x) login screen.

Usage:
  python3 aion-login-sky.py apply  [--repack FOLDER] [--flare] [--classic PATH]
  python3 aion-login-sky.py status [--repack FOLDER]
  python3 aion-login-sky.py remove [--repack FOLDER]

apply     fills in the scene's empty cloud settings and adds a cloud texture (drawn by this script;
          the 4.8 client's own login cloud texture is fully transparent). Run it again with other
          options to change them, and after a repack update.
--flare   also names the 1.x sun flare (Sun_Evening). No 4.8 map uses this
          setting, and a test in game showed no pink sun glow from it.
--classic a 1.x client, or a folder with its lf1_daylight.pak and login.pak (Data/skybox/...): uses
          the original sky pictures instead of the 4.8 ones.
remove    puts the original files back.

Changes Client/Levels/login_classic/Level.pak and Client/Data/skybox/xml/login_classic.xml, and adds
Client/Data/skybox/login_classic/. The originals are kept in Client/Mods/LoginSky/.
"""
import argparse
import base64
import glob
import hashlib
import json
import math
import os
import random
import re
import shutil
import struct
import sys
import tempfile
import zlib

VERSION = "1.0.0"
LEVEL = "Client/Levels/login_classic/Level.pak"
SKYXML = "Client/Data/skybox/xml/login_classic.xml"
SKYDIR = "Client/Data/skybox/login_classic"
KEEP = "Client/Mods/LoginSky"
STATE = KEEP + "/state.json"
MISSION = "mission_mission0.xml"
ZONES = ("TZ_Login_Light", "TZ_Login_Dark")
SKY = "login_classic.Weather.Login"
FACES = ("lf1daylight_12.dds", "lf1daylight_34.dds", "lf1daylight_5.dds")
CLOUDS = "login_clouds.dds"
# the 4.8 client's versions of the three pictures
STOCK_FACES = ("5404c93d5803b54a8dec2dce67fbc1cb1f1f3d2d4d76396522ea5c651c5d454e",
               "4ba369a8a66d208eb4b8f9a281ddc794a4b90e765025f622b65807f9c87bf009",
               "4b54e9fb11bd3f4e435c45f4d44aecfc533bc7a72169e1033241847ad3ef5e1e")


class PakError(Exception):
    pass


EOCD_SIGS = (b"\xaf\xb4\xfa\xf9", b"PK\x05\x06")
CDIR_SIGS = (b"\xaf\xb4\xfe\xfd", b"PK\x01\x02")
LOCAL_SIGS = (b"\xaf\xb4\xfc\xfb", b"PK\x03\x04")
KEY1 = (
    "L11R9wHptJNOUYE+rz/fmYBeE4ObRle1G1zssSl8qTFo5dqn9k+uFpp/A88dXtBRWuUC2RHQ+/T4fKKIJtgfokPaM6msTloN7XiG"
    "LbJqxJuqd4VXaqbYNdiXaxckt3od0zueefKunwHmnSlA7S+cFtoY0ZkO1ApjLZLX67SnUCHYD0XWxr/MR8xZ7T5x/qAm/NEHhYru"
    "EjYRWmDhj72e97ZkOc1JWpr3kBzBoguzgffKuCpLlRPcLkrlZBaUmcmxe1N2rsTfJvfIX3gxrq9af6TnKV4O4ruRQTIs8M5gnifc"
    "+twTrDf38bSkzfR63Kl7lYLaffuNa24MQ+cjbMBT+TmCON6b0P5XPXVlQ7CuWm5Os/uujMQPm2Unr6LG8YSRlBo5OVOlkGTwYsy1"
    "vx68pyiuMz8WxjC3sfKDsV6wNyCd93uVvjVuGwcFdzI6roo5Ja8QxRhWwiv5xEvW3ETXnahcf63viLxGX/7A495p4wPt+AYfOMEi"
    "I/TB1+ERezzLtI2vgiMwDXiC+e0+keFSp9XVdXFG2hGX+xbf6vOroDJm215euUNVDp6lKv1eMcaT1JqiKzcAuUYT9wVRp7KqIgyd"
    "xdI9YvQojLyJJXn6mv2NobwCKxWwtuakzbxy+Gi0mjMIumK3sbHKAAgBQGiO4UlP2PJnhfA3yWGrHsZqTcqvAy82AvC8XoE5iiU4"
    "LMoE+Q32RFtG2963e/SsO382DZB8LLAgSKupfznbbQuA4vE3UPqDndM+jFRI6+eSNGrrKxja2uV8ftM92bH9kCjNAEWTs4brMkvm"
    "6iS2l7QRlKAWU/uuptea6dn7pkHCbexLC1nXbC7sm11vdmbLsCPKLI22Om7cKdG9HYk/68ciCbgdLgSYcRo1Jn2q8tvAAYpWdtEn"
    "oyvIWOp2cub56qBU9LKkwLvsVIE/WDc8aUXIt7FgOz0gW5fO0vyx8q+iy2d0rVh5yP7BVHHqmAtZxiGglH+R3v1h/DyhcUefl4kN"
    "Q3SX7IX+Lg3nScpVDt30OPgisX5VnlbqD0o6PQ+GZFdR+aMMI+Qqat8gMfjdbajE30J9rtKsfdcfhWekT5chJWHQqWt3R8eXRxMD"
    "GvrI4gXXpg7acRhCxarYsJZTL9N4rY8rxJE7B9eQCctVzPfMvc/FO8E0HTU8WY11Nff3t9vWkFPbZiAO95iwvVGkSbQ/HeKCKwQ8"
    "E0s5tr2oAOczYOX68XvVmytMn4G2ubhVFl96BQfmsz68i8MvNyMZOdGiTLqBeKOZ07BTuThEK/yPew/+mcr7Nz4d1Jk83dVvSMLh"
    "gyOrf1KpicRhb64CZul6Z2ett4B/yKi1Yckas1dzbOnToPr+Q3DDcUYuvi4CF8p4oA=="
)
KEY2 = (
    "hvoaHAe92GTO7lmIzakdBvc9MViDoVx+36ZQnomoEtIlSXXiBw/rAZdKZjWrMp2nTqKJYg9VQcVSEB9HsKBjpvAcHEybPKzis06f"
    "8aSRKYLkdg2NT6M0SswcxxhIjv4YeQiHKI4kt2s48lgBLahYDpxUKc+hrgrSO0oQ+NgZMX3zrhuQ0i8Wx+U7zO/h4SyGAN01Z40l"
    "/O0yH6kaEm2w9z22H+iBTTbnJTAhkIYwDu5Avm7awTqv8uwoLPHNRJhy2s3G2d/37ogE4WIACA7NFjer+fUUqi4ATvgYQQvZb5v6"
    "rStUVi5/LDtqgqF8fKaPZl7nz4O56vziMdQQ8/Qi7HMUT5R4eY8eKepfIR4IN7j2mi3FNjTBl9x1sq3X4wSnwMkcGgDpLW/Wjbxz"
    "UsCKtrospn17b/RHGnLpsjB91NMJnGWw0BfP/PL/RtKmQxF2K+Ud5clHL0sb3Zr9nSC2Qxpk42jzIVdo1ASPw86vo6tpozw0vh+E"
    "qA50y7fmsTmNaAA6m5yxCRx9UhUSprCD00BHm+Qi424wxPxvT/6fURQTV/HrJfeVTJK2PNA0eVkzIL64v+AK0ne8Q1x9/OFZAN5a"
    "fUQRrBPyZIRPXaLENtcj+vjRFI353RcdUkEi9RpCOf421QoQAdLqEoJaSNKUlQr3q3D38piJoWj54dbhvZI4RV8Z4upGdsXD8rSf"
    "cFMJP7gGOvNGyGrNCuPwqjTZcpg0I9GWjDIyOwCjnk/tvJfUSiYVlh0ONrjuhkVXBG0rwNuRCkbOfB88OoGUIiaCbYO9Ey2WkVNs"
    "JgxE/r3u2sy9UqYRPhBCIGDrX1sNfLuArC+5+dJK61SAYGKF5RrwMEW3RILvOgzg5ZT6/S7Z641awu85UXGS+tvvFIgA/+P2tTQ0"
    "QPW7yNO1vfbPx7H5GD2idO9AvGs58shuAGR4UogT9Cd0FI/ONF754G1H/DhtsAPtbPZoAKwr/nMslJ4/FwwzuY8zNN4FGOEruUI/"
    "X6K0HulF8zhDu46wCpQ57v+a9C1sS2axHg/CGDLhdP+QlPI43VbceJGW0QQDCSE5stTMKqir6Jkc5+RDO1jBWVTovZwoxoH8rTNP"
    "JBagR9FMTTl6wfcdBM/nrhdx2TfcnAoOnQ4E1yTBUAxJ47zKmIlVhnPxw42PmTT3S+dpCrDBL4WXv8P90GJ1sa3zBPPzdwaqd1rn"
    "62c/tUChnFOW/YVTbu1SBTtuie+VmLZmNNCKP0TqBoYTOe8greRzLGF3ED25C8IM/fKZ2LFXgxskpqCrlz7lCQc/Q+0S4zbOFljy"
    "eABj92fc2V8Nqj6ao4Ny/rqS6dQi8Dg4YeJ5m16KYidZhHHA65UoDTTLqyXGO7xSpcprk8ojbTWHQYc+SLnfDv0wuNG4EGg9vAkE"
    "MZRcka9s"
)
KEYS = (base64.b64decode(KEY1), base64.b64decode(KEY2))


def _variants(raw, csize, usize):
    yield raw
    for ver in (2, 1):
        key = KEYS[ver - 1]
        for size in (csize, usize):
            off = (size & 31) * 32 if ver == 1 else (size & 1023)
            b = bytearray(raw)
            for i in range(min(32, len(b))):
                b[i] ^= key[(off + i) % len(key)]
            yield bytes(b)


def pak_layout(data):
    """The archive's directory: {"cd_off", "cd_size", "eocd", "records": [...]} (records in directory order)."""
    tail = data[-(65536 + 22):]
    base = len(data) - len(tail)
    found = None
    for sig in EOCD_SIGS:
        pos = tail.rfind(sig)
        while pos >= 0 and found is None:
            if pos + 22 <= len(tail):
                _, disk, cd_disk, n_disk, n_total, cd_size, cd_off, clen = struct.unpack("<4sHHHHIIH", tail[pos:pos + 22])
                if n_disk == n_total and cd_off + cd_size <= base + pos:
                    found = (base + pos, n_total, cd_size, cd_off)
            pos = tail.rfind(sig, 0, pos)
        if found:
            break
    if not found:
        raise PakError("The archive has no directory this tool can read.")
    eocd, count, cd_size, cd_off = found
    records = []
    pos = cd_off
    for _ in range(count):
        if data[pos:pos + 4] not in CDIR_SIGS:
            raise PakError("The archive's directory is damaged.")
        flags, method = struct.unpack("<HH", data[pos + 8:pos + 12])
        crc, csize, usize, nlen, xlen, clen = struct.unpack("<IIIHHH", data[pos + 16:pos + 34])
        lho = struct.unpack("<I", data[pos + 42:pos + 46])[0]
        name = data[pos + 46:pos + 46 + nlen].decode("latin-1").replace("\\", "/")
        records.append({"pos": pos, "len": 46 + nlen + xlen + clen, "name": name, "flags": flags, "method": method,
                        "crc": crc, "csize": csize, "usize": usize, "lho": lho})
        pos += 46 + nlen + xlen + clen
    if pos != cd_off + cd_size:
        raise PakError("The archive's directory has an unexpected size.")
    lhos = sorted(r["lho"] for r in records)
    if len(set(lhos)) != len(lhos):
        raise PakError("The archive has entries sharing data, which this tool doesn't handle.")
    ends = dict(zip(lhos, lhos[1:] + [cd_off]))
    for r in records:
        r["end"] = ends[r["lho"]]
        if data[r["lho"]:r["lho"] + 4] not in LOCAL_SIGS:
            raise PakError("The archive's entry %s is damaged." % r["name"])
    return {"cd_off": cd_off, "cd_size": cd_size, "eocd": eocd, "records": records, "first": lhos[0] if lhos else cd_off}


def find_member(layout, name):
    hits = [r for r in layout["records"] if r["name"].lower() == name.lower()]
    return hits[0] if len(hits) == 1 else None


def member_raw(data, rec):
    nlen, xlen = struct.unpack("<HH", data[rec["lho"] + 26:rec["lho"] + 30])
    start = rec["lho"] + 30 + nlen + xlen
    return data[start:start + rec["csize"]]


def member_variant(data, rec):
    """Which encoding the entry uses (an index into _variants), and its decoded contents."""
    raw = member_raw(data, rec)
    for i, b in enumerate(_variants(raw, rec["csize"], rec["usize"])):
        try:
            out = zlib.decompress(b, -15) if rec["method"] == 8 else b
        except zlib.error:
            continue
        if len(out) == rec["usize"] and zlib.crc32(out) & 0xFFFFFFFF == rec["crc"]:
            return i, out
    raise PakError("Couldn't read %s in the archive." % rec["name"])


def encode_member(content, method, variant):
    """(stored bytes, crc, csize, usize) for content, compressed and encoded the way `variant` says."""
    if method == 8:
        co = zlib.compressobj(9, zlib.DEFLATED, -15)
        comp = bytearray(co.compress(content) + co.flush())
    elif method == 0:
        comp = bytearray(content)
    else:
        raise PakError("The archive entry uses a compression this tool doesn't know (%d)." % method)
    csize, usize = len(comp), len(content)
    if variant:
        ver = 2 if variant in (1, 2) else 1
        size = csize if variant in (1, 3) else usize
        key = KEYS[ver - 1]
        off = (size & 31) * 32 if ver == 1 else (size & 1023)
        for i in range(min(32, len(comp))):
            comp[i] ^= key[(off + i) % len(key)]
    return bytes(comp), zlib.crc32(content) & 0xFFFFFFFF, csize, usize


def rebuild_pak(data, layout, replace, add, drop):
    """The archive with entries replaced {name: contents}, added {name: contents} and dropped (lower-case names).
    Every other entry is copied byte for byte."""
    records = layout["records"]
    model = next((r for r in records if r["csize"] > 1024 and r["method"] == 8), None)
    if model is None or any(r["flags"] & 8 for r in records):
        raise PakError("The archive is stored in a way this tool doesn't handle.")
    keep = [r for r in records if r["name"].lower() not in drop]
    out = bytearray(data[:layout["first"]])
    moved, fields = {}, {}
    for r in sorted(keep, key=lambda r: r["lho"]):
        moved[r["lho"]] = len(out)
        if r["name"] in replace:
            variant = member_variant(data, r)[0]
            stored, crc, csize, usize = encode_member(replace[r["name"]], r["method"], variant)
            nlen, xlen = struct.unpack("<HH", data[r["lho"] + 26:r["lho"] + 30])
            head = bytearray(data[r["lho"]:r["lho"] + 30 + nlen + xlen])
            struct.pack_into("<III", head, 14, crc, csize, usize)
            fields[r["lho"]] = (crc, csize, usize)
            out += head + stored
        else:
            out += data[r["lho"]:r["end"]]
    central = bytearray()
    for r in keep:
        cd = bytearray(data[r["pos"]:r["pos"] + r["len"]])
        struct.pack_into("<I", cd, 42, moved[r["lho"]])
        if r["lho"] in fields:
            struct.pack_into("<III", cd, 16, *fields[r["lho"]])
        central += cd
    variant = member_variant(data, model)[0] if add else 0
    for name, content in add.items():
        raw = name.encode("ascii")
        stored, crc, csize, usize = encode_member(content, 8, variant)
        head = bytearray(data[model["lho"]:model["lho"] + 30])
        struct.pack_into("<IIIHH", head, 14, crc, csize, usize, len(raw), 0)
        cd = bytearray(data[model["pos"]:model["pos"] + 46])
        struct.pack_into("<IIIHHH", cd, 16, crc, csize, usize, len(raw), 0, 0)
        struct.pack_into("<I", cd, 42, len(out))
        out += head + raw + stored
        central += cd + raw
    count = len(keep) + len(add)
    if count > 65535:
        raise PakError("The archive has too many entries.")
    eocd = bytearray(data[layout["eocd"]:])
    struct.pack_into("<HHII", eocd, 8, count, count, len(central), len(out))
    return bytes(out + central + eocd)


def game_running():
    for p in glob.glob("/proc/[0-9]*/cmdline"):
        try:
            with open(p, "rb") as f:
                exe = f.read().split(b"\0")[0].lower().replace(b"\\", b"/")
        except OSError:
            continue
        if exe.endswith((b"/aion.bin", b"/aion.exe", b"/aetherfall launcher.exe")) or exe in (b"aion.bin", b"aion.exe"):
            return True
    return False


def fail(msg):
    sys.exit("error: " + msg)


def sha(b):
    return hashlib.sha256(b).hexdigest()


def read(path):
    with open(path, "rb") as f:
        return f.read()


def write(path, data):
    """Write through a temporary file, so a failure can't leave half a file."""
    os.makedirs(os.path.dirname(path), exist_ok=True)
    fd, tmp = tempfile.mkstemp(dir=os.path.dirname(path), prefix=".aion-login-sky-")
    try:
        with os.fdopen(fd, "wb") as f:
            f.write(data)
        if os.path.exists(path):
            shutil.copymode(path, tmp)
        else:
            os.chmod(tmp, 0o644)
        os.replace(tmp, path)
    except BaseException:
        if os.path.exists(tmp):
            os.unlink(tmp)
        raise


def find_repack(arg):
    here = os.path.dirname(os.path.abspath(__file__))
    home = os.path.expanduser("~")
    cands = [arg] if arg else [os.getcwd(), here] + sorted(
        glob.glob(home + "/Games/Aetherfall-*") + glob.glob(home + "/Games/AION/Games/Aetherfall-*"))
    found = []
    for c in cands:
        c = os.path.realpath(os.path.expanduser(c))
        if os.path.basename(c).lower() == "client":
            c = os.path.dirname(c)
        if os.path.isfile(os.path.join(c, LEVEL)) and os.path.isfile(os.path.join(c, SKYXML)) and c not in found:
            found.append(c)
    if not found:
        fail("no Aetherfall folder with the classic login scene (0.98.28 or later) found%s; use --repack FOLDER"
             % (" at " + arg if arg else ""))
    if len(found) > 1 and found[0] != os.path.realpath(os.getcwd()):
        fail("more than one Aetherfall folder found; pick one with --repack:\n  " + "\n  ".join(found))
    return found[0]


def draw_clouds(size=512):
    """A tiling cloud picture (uncompressed BGRA DDS with mips): white to pale lavender, clear gaps."""
    rnd = random.Random(48)
    total = [0.0] * (size * size)
    for cells, weight in ((4, 1.0), (8, 0.55), (16, 0.3), (32, 0.16), (64, 0.08)):
        grid = [[rnd.random() for _ in range(cells)] for _ in range(cells)]
        step = size // cells
        ease = [(t / step) ** 2 * (3 - 2 * t / step) for t in range(step)]
        for y in range(size):
            gy, fy = y // step, ease[y % step]
            top, low = grid[gy], grid[(gy + 1) % cells]
            row = [a + (b - a) * fy for a, b in zip(top, low)]
            at = y * size
            for gx in range(cells):
                a, d = row[gx], row[(gx + 1) % cells] - row[gx]
                for t in range(step):
                    total[at] += weight * (a + d * ease[t])
                    at += 1
    ranked = sorted(total)
    clear, full = ranked[int(len(ranked) * 0.45)], ranked[int(len(ranked) * 0.95)]
    level = []
    for v in total:
        x = min(1.0, max(0.0, (v - clear) / (full - clear)))
        a = x * x * (3 - 2 * x)
        level.append((255.0, 236 + 12 * a, 232 + 20 * a, 215 * a))
    mips, w = [], size
    while True:
        mips.append(bytes(int(c + 0.5) for px in level for c in px))
        if w == 1:
            break
        half = w // 2
        level = [tuple(sum(q) / 4 for q in zip(level[2 * y * w + 2 * x], level[2 * y * w + 2 * x + 1],
                                               level[(2 * y + 1) * w + 2 * x], level[(2 * y + 1) * w + 2 * x + 1]))
                 for y in range(half) for x in range(half)]
        w = half
    head = struct.pack("<4s7I44x", b"DDS ", 124, 0x2100F, size, size, size * 4, 0, len(mips))
    head += struct.pack("<2I4s5I", 32, 0x41, b"\0" * 4, 32, 0xFF0000, 0xFF00, 0xFF, 0xFF000000)
    head += struct.pack("<5I", 0x401008, 0, 0, 0, 0)
    return head + b"".join(mips)


def see_through(dds):
    """True for a DXT5 picture whose largest mip has no visible pixel."""
    if dds[84:88] != b"DXT5":
        return False
    h, w = struct.unpack("<II", dds[12:20])
    body = dds[128:128 + max(1, w // 4) * max(1, h // 4) * 16]
    for i in range(0, len(body), 16):
        a0, a1 = body[i], body[i + 1]
        if (a0, a1) == (0, 0) or (a0 == 0 and a1 == 1 and not any(body[i + 2:i + 8])):
            continue
        return False
    return True


def classic_pictures(path):
    """{file name: contents} of the 1.x sky pictures under path."""
    path = os.path.realpath(os.path.expanduser(path))
    if not os.path.exists(path):
        fail("not found: " + path)
    want, got = set(FACES) | {CLOUDS}, {}
    files = [path] if os.path.isfile(path) else []
    for d, dirs, names in os.walk(path):
        dirs.sort()
        files += [os.path.join(d, n) for n in sorted(names)]
    for f in files:
        base = os.path.basename(f).lower()
        if base in want:
            got.setdefault(base, read(f))
        elif base in ("lf1_daylight.pak", "login.pak", "skybox.pak", "lf1.pak"):
            if base in ("login.pak", "lf1.pak") and "/levels/" in f.replace(os.sep, "/").lower():
                continue
            data = read(f)
            try:
                for r in pak_layout(data)["records"]:
                    n = os.path.basename(r["name"]).lower()
                    if n in want and n not in got:
                        got[n] = member_variant(data, r)[1]
            except (PakError, struct.error) as e:
                print("note: skipped %s (%s)" % (f, e))
    got = {k: v for k, v in got.items() if v[:4] == b"DDS "}
    missing = [n for n in FACES if n not in got]
    if missing:
        fail("no %s under %s; nothing was changed" % (", ".join(missing), path))
    if all(sha(got[n]) == h for n, h in zip(FACES, STOCK_FACES)):
        fail("those are the 4.8 pictures, not the 1.x ones; nothing was changed")
    if CLOUDS in got and see_through(got[CLOUDS]):
        print("note: the login_clouds.dds there is fully transparent, so the script's own clouds are used")
        del got[CLOUDS]
    return got


def edit_mission(text, flare):
    fields = {"cloud2d": SKY, "cloud3d": SKY}
    if flare:
        fields.update(sky_lens_name="Sun_Evening", sky_lens_check="1", sky_sun_check="1")
    for zone in ZONES:
        m = re.search(rb'<TimeofDayGroup\b[^>]*zonename="%s"[^>]*>.*?</TimeofDayGroup>' % zone.encode(), text, re.S)
        if not m:
            fail("the login scene has no %s settings; nothing was changed" % zone)
        block = m.group(0)
        for key, value in fields.items():
            pat = re.compile(rb"(<%s\b[^>]*>\s*)<keyvalue\s*(?:/>|>\s*</keyvalue>)" % key.encode())
            block, n = pat.subn(lambda k: k.group(1) + b'<keyvalue key0="0.000000,%s" />' % value.encode(), block)
            if n != 1:
                fail("%s in %s is not empty, so this version of the scene may already be fixed; nothing was changed"
                     % (key, zone))
        text = text[:m.start()] + block + text[m.end():]
    if b"Render_SkyCloud" not in text:                       # the 4.8 login scene sets it, the classic one lacks it
        text, n = re.subn(rb'(<Initialize\b[^>]*Render_SkyBox="1")', rb'\1 Render_SkyCloud="1"', text)
        if n != 1:
            fail("the login scene's options look different; nothing was changed")
    return text


def edit_sky(text, faces):
    m = re.search(rb'<Skybox\b[^>]*Name="Weather\.Login"[^>]*>.*?</Skybox>', text, re.S)
    if not m:
        fail("the login sky list has no Weather.Login; nothing was changed")
    block = m.group(0)
    new = {b"cloud_texture": CLOUDS}
    if faces:
        new.update(zip((b"skybox_texture0", b"skybox_texture1", b"skybox_texture2"), FACES))
    for key, name in new.items():
        block, n = re.subn(key + rb'="[^"]*"', lambda _: key + b'="data\\skybox\\login_classic\\' + name.encode() + b'"', block)
        if n != 1:
            fail("the login sky list looks different; nothing was changed")
    return text[:m.start()] + block + text[m.end():]


def load_state(root):
    p = os.path.join(root, STATE)
    return json.loads(read(p)) if os.path.isfile(p) else None


def restore(root, st):
    """Puts back each original whose file is still ours; a file changed since (an update) stays."""
    for rel, rec in st["files"].items():
        path, kept = os.path.join(root, rel), os.path.join(root, rec["kept"])
        if os.path.isfile(path) and sha(read(path)) == rec["after"]:
            old = read(kept) if os.path.isfile(kept) else b""
            if sha(old) != rec["before"]:
                fail("the kept original of %s is missing or damaged; repair the files with the Hub" % rel)
            write(path, old)
        elif os.path.isfile(path) and sha(read(path)) != rec["before"]:
            print("note: %s changed since apply (an update?), so it stays as it is" % rel)
    for name, digest in st["added"].items():
        path = os.path.join(root, SKYDIR, name)
        if os.path.isfile(path) and sha(read(path)) == digest:
            os.unlink(path)
    for rec in st["files"].values():
        if os.path.isfile(os.path.join(root, rec["kept"])):
            os.unlink(os.path.join(root, rec["kept"]))
    os.unlink(os.path.join(root, STATE))
    for d in (SKYDIR, KEEP):
        try:
            os.rmdir(os.path.join(root, d))
        except OSError:
            pass


def closed():
    if game_running():
        fail("close the game and the launcher first")


def cmd_apply(root, args):
    closed()
    pics = classic_pictures(args.classic) if args.classic else {}
    st = load_state(root)
    level_path, sky_path = os.path.join(root, LEVEL), os.path.join(root, SKYXML)

    def original(rel):
        """The file without our change, wherever it is now."""
        data = read(os.path.join(root, rel))
        rec = st["files"].get(rel) if st else None
        if rec and sha(data) == rec["after"]:
            data = read(os.path.join(root, rec["kept"]))
            if sha(data) != rec["before"]:
                fail("the kept original of %s is damaged; repair the files with the Hub" % rel)
        return data
    level, sky = original(LEVEL), original(SKYXML)
    layout = pak_layout(level)
    rec = find_member(layout, MISSION)
    if rec is None:
        fail("the login scene's archive has no %s; nothing was changed" % MISSION)
    mission = edit_mission(member_variant(level, rec)[1], args.flare)
    new_level = rebuild_pak(level, layout, {rec["name"]: mission}, {}, set())
    lay2 = pak_layout(new_level)                             # read it back before it replaces anything
    if [r["name"] for r in lay2["records"]] != [r["name"] for r in layout["records"]] or any(
            member_variant(new_level, b)[1] != (mission if a["name"] == rec["name"] else member_variant(level, a)[1])
            for a, b in zip(layout["records"], lay2["records"])):
        fail("the rebuilt archive did not check out; nothing was changed")
    new_sky = edit_sky(sky, bool(pics))
    if CLOUDS not in pics:
        print("Drawing the clouds...")
        pics[CLOUDS] = draw_clouds()
    if st:
        restore(root, st)
    for name in pics:
        if os.path.exists(os.path.join(root, SKYDIR, name)):
            fail("%s/%s exists and is not this script's; nothing was changed" % (SKYDIR, name))
    state = {"version": VERSION, "flare": args.flare, "classic": len(pics) > 1, "added": {k: sha(v) for k, v in pics.items()},
             "files": {LEVEL: {"kept": KEEP + "/Level.pak.original", "before": sha(level), "after": sha(new_level)},
                       SKYXML: {"kept": KEEP + "/login_classic.xml.original", "before": sha(sky), "after": sha(new_sky)}}}
    write(os.path.join(root, state["files"][LEVEL]["kept"]), level)
    write(os.path.join(root, state["files"][SKYXML]["kept"]), sky)
    write(os.path.join(root, STATE), json.dumps(state, indent=1).encode())
    for name, data in pics.items():
        write(os.path.join(root, SKYDIR, name), data)
    write(sky_path, new_sky)
    write(level_path, new_level)
    cmd_status(root, args)


def cmd_remove(root, args):
    closed()
    st = load_state(root)
    if st is None:
        print("Not applied; nothing to remove.")
        return
    restore(root, st)
    print("Removed.")


def cmd_status(root, args):
    st = load_state(root)
    if st is None:
        print("Not applied.")
        return
    ok = all(os.path.isfile(os.path.join(root, p)) and sha(read(os.path.join(root, p))) == r["after"]
             for p, r in st["files"].items())
    ok = ok and all(os.path.isfile(os.path.join(root, SKYDIR, n)) for n in st["added"])
    print("Applied: clouds%s, %s sky pictures." % (" and sun flare" if st["flare"] else "", "1.x" if st["classic"] else "4.8")
          if ok else "Files changed since apply (a repack update?). Run apply again.")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("command", choices=("apply", "status", "remove"))
    ap.add_argument("--repack")
    ap.add_argument("--flare", action="store_true")
    ap.add_argument("--classic", metavar="PATH")
    ap.add_argument("--version", action="version", version=VERSION)
    args = ap.parse_args()
    try:
        {"apply": cmd_apply, "status": cmd_status, "remove": cmd_remove}[args.command](find_repack(args.repack), args)
    except (PakError, OSError, ValueError, struct.error) as e:
        fail(str(e))


if __name__ == "__main__":
    main()
