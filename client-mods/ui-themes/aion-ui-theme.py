#!/usr/bin/env python3
"""aion-ui-theme.py: more colour themes for the Aion Aetherfall repack's in-game interface.

  ./aion-ui-theme.py apply               add the themes to the launcher's list (and choose Pink & purple)
  ./aion-ui-theme.py apply babypastel    the same, and choose Baby blue & pink
  ./aion-ui-theme.py apply black         the same, and choose Minimal black
  ./aion-ui-theme.py remove              take them out again and go back to the theme you had
  ./aion-ui-theme.py status              what is installed

Themes: pinkpurple (Pink & purple), babypastel (Baby blue & pink) and black (Minimal black). All of them always go
into the list; 'apply' without a name keeps the one of them that is selected.

The repack's interface (Client/Mods/AetherfallUI) has its own theme list, which its launcher applies when you
press Play. 'apply' makes the recoloured art from the repack's own files and adds it to that list; the launcher puts
the selected theme into the game's archives at the next Play. Themes show in the "Full HUD" interface only. After a
repack update, run 'apply' again.

It covers the classic look, the Aion 2 look and the Wardrobe. The last two keep their art as loose files, which the
launcher's themes can't reach. 'apply' therefore adds copies of them to Textures/ui/ui.pak, where the game looks
first and where the theme list can switch them. The loose files themselves aren't touched, and 'remove' takes the
copies out again.

Shades: --panel sets the panel colour and --accent the highlight colour of the theme you name, as a hue in degrees
(blue 205, violet 260, purple 278, magenta 300, pink 325, rose 340). For example:
  apply pinkpurple --panel 285 --accent 335
Minimal black has no hues to set.
A later 'apply' keeps the shades you gave; 'apply --default-shades' puts every theme back to its original ones.

Python 3 only, no other packages. Close the game and the launcher first; the servers can keep running.
"""

import argparse
import base64
import colorsys
import concurrent.futures
import glob
import gzip
import hashlib
import json
import os
import re
import struct
import subprocess
import sys
import zlib

VERSION = "1.2.0"
# mono: black, grey and white only. lift: how much dark panels are brightened; soft: how far strong colours fade to pastel (0 = not at all).
THEMES = {
    "pinkpurple": {"name": "Pink & purple", "panel": 278.0, "accent": 325.0, "lift": 0.0, "soft": 0.0},
    "babypastel": {"name": "Baby blue & pink", "panel": 203.0, "accent": 342.0, "lift": 0.46, "soft": 0.5},
    "black": {"name": "Minimal black", "panel": 0.0, "accent": 0.0, "lift": 0.0, "soft": 0.0, "mono": True},
}
UI_DIR = "Mods/AetherfallUI"
RECORD = "aion-ui-theme.json"           # in UI_DIR; kept by updates because it isn't one of the repack's files
GENERATED = "Mods/Launcher/generated-files.json"
UI_PAK = "Textures/ui/ui.pak"

# The interface skin's own text colours (what they are for), and how the theme tints them: which hue, how strong,
# how bright. Colours that carry a meaning (item quality, warnings, white) aren't listed and stay as they are.
TEXT = {
    "0.788,0.941,0.961": ("accent", 0.17, 1.00),    # under the mouse
    "0.945,0.863,0.659": ("accent", 0.32, 1.00),    # titles
    "0.576,0.671,0.737": ("panel", 0.21, 0.80),     # quiet labels
    "0.57,0.67,0.74": ("panel", 0.21, 0.80),
    "0.561,0.890,0.925": ("accent", 0.42, 1.00),    # selected
    "0.875,0.914,0.941": ("panel", 0.07, 0.96),     # normal text
    "0.839,0.722,0.471": ("accent", 0.50, 0.96),    # selected, gold
    "0.84,0.72,0.47": ("accent", 0.50, 0.96),
    "0.663,0.749,0.804": ("panel", 0.17, 0.85),     # normal text, dimmer
    "0.957,0.910,0.784": ("accent", 0.13, 1.00),    # headings
    "0.227,0.624,0.745": ("accent", 0.62, 0.85),    # links
}
# Loose art that gets a switchable copy in ui.pak: folders under Textures/ui, and what stays as it is.
LOOSE_UI = "Textures/ui"
AION2 = "AetherfallAion2"
AION2_DEFAULT = "-aether.dds"           # the Aion 2 look uses these for any theme it doesn't know, so for ours
GAUGES = re.compile(r"^hud/(player|party|target)-(health|power|dp)\.dds$", re.I)
TEXT_KEYS = ("text_color", "text_over_color", "text_selected_color")

# Aion .pak archives are ZIP files with their own record signatures; the first 32 bytes of an entry are
# XOR-ed with one of two tables. Plain ZIP records are accepted too.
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


class ToolError(Exception):
    pass


def say(msg=""):
    print(msg, flush=True)


def sha(b):
    return hashlib.sha256(b).hexdigest()


def read_bytes(path):
    with open(path, "rb") as f:
        return f.read()


def write_atomic(path, data):
    """Write next to the target, flush to disk, then swap it in."""
    tmp = os.path.join(os.path.dirname(path), ".%s.ui-theme.tmp" % os.path.basename(path))
    try:
        with open(tmp, "wb") as f:
            f.write(data)
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp, path)
    finally:
        if os.path.exists(tmp):
            try:
                os.unlink(tmp)
            except OSError:
                pass


class Tree:
    """Finds files under a client folder whatever the letter case of each part of the path."""

    def __init__(self, root):
        self.root = root
        self._dirs = {}

    def _listing(self, real_dir):
        if real_dir not in self._dirs:
            try:
                names = sorted(os.listdir(real_dir))
            except OSError:
                names = []
            found = {}
            for n in names:
                found.setdefault(n.lower(), []).append(n)
            self._dirs[real_dir] = found
        return self._dirs[real_dir]

    def find(self, rel):
        """The real path of client-relative `rel` (any case, / or \\), or None. Folders that differ only in
        letter case (possible on Linux) are all looked into."""
        parts = [p for p in re.split(r"[\\/]+", rel.strip("\\/")) if p]
        if not parts or "." in parts or ".." in parts:
            return None
        spots = [self.root]
        for part in parts:
            spots = [os.path.join(d, n) for d in spots for n in self._listing(d).get(part.lower(), ())]
        return spots[0] if spots else None


# --------------------------------------------------------------------------
# Aion binary XML
# --------------------------------------------------------------------------

def _bx_packed(d, p):
    b = d[p]; p += 1
    num, shift = 0, 0
    while b & 0x80:
        num |= (b & 0x7F) << shift
        shift += 7
        b = d[p]; p += 1
    return num | (b << shift), p


def _bx_pack(n):
    out = bytearray()
    while n >= 0x80:
        out.append((n & 0x7F) | 0x80)
        n >>= 7
    out.append(n)
    return bytes(out)


def _bx_str(t, idx):
    off = idx * 2
    end = off
    while end + 1 < len(t) and (t[end] or t[end + 1]):
        end += 2
    return t[off:end].decode("utf-16-le")


class XNode:
    __slots__ = ("name", "ni", "flags", "value", "vi", "attrs", "kids")

    def __init__(self, name, value=None, attrs=None, kids=None):
        self.name, self.ni = name, None
        self.value, self.vi = value, None
        self.attrs = [[k, None, v, None] for k, v in (attrs or [])]
        self.kids = list(kids or [])
        self.flags = None


def bxml_decode(d):
    if not d or d[0] != 0x80:
        raise ValueError("not binary XML")
    n, p = _bx_packed(d, 1)
    table = d[p:p + n]
    p += n

    def node(p):
        nd = XNode(None)
        nd.ni, p = _bx_packed(d, p)
        nd.name = _bx_str(table, nd.ni)
        nd.flags = d[p]; p += 1
        if nd.flags & 1:
            nd.vi, p = _bx_packed(d, p)
            nd.value = _bx_str(table, nd.vi)
        if nd.flags & 2:
            c, p = _bx_packed(d, p)
            for _ in range(c):
                ki, p = _bx_packed(d, p)
                vi, p = _bx_packed(d, p)
                nd.attrs.append([_bx_str(table, ki), ki, _bx_str(table, vi), vi])
        if nd.flags & 4:
            c, p = _bx_packed(d, p)
            for _ in range(c):
                kid, p = node(p)
                nd.kids.append(kid)
        return nd, p

    root, p = node(p)
    if p != len(d):
        raise ValueError("%d bytes left over" % (len(d) - p))
    return table, root


def bxml_encode(table, root):
    table = bytearray(table)
    index = {}

    def idx(s, given):
        if given is not None and _bx_str(table, given) == s:
            return given
        if s not in index:
            # an existing string at an even offset
            enc = s.encode("utf-16-le") + b"\x00\x00"
            pos = 0
            found = None
            while True:
                pos = table.find(enc, pos)
                if pos < 0:
                    break
                if pos % 2 == 0 and (pos == 0 or table[pos - 2:pos] == b"\x00\x00"):
                    found = pos // 2
                    break
                pos += 1
            if found is None:
                found = len(table) // 2
                table.extend(enc)
            index[s] = found
        return index[s]

    out = bytearray()

    def node(nd):
        flags = nd.flags
        if flags is None:
            flags = (1 if nd.value is not None else 0) | (2 if nd.attrs else 0) | (4 if nd.kids else 0)
        else:
            flags = (flags & ~7) | (1 if nd.value is not None else 0) | (2 if (nd.attrs or flags & 2) else 0) | \
                (4 if (nd.kids or flags & 4) else 0)
        out.extend(_bx_pack(idx(nd.name, nd.ni)))
        out.append(flags)
        if flags & 1:
            out.extend(_bx_pack(idx(nd.value, nd.vi)))
        if flags & 2:
            out.extend(_bx_pack(len(nd.attrs)))
            for k, ki, v, vi in nd.attrs:
                out.extend(_bx_pack(idx(k, ki)))
                out.extend(_bx_pack(idx(v, vi)))
        if flags & 4:
            out.extend(_bx_pack(len(nd.kids)))
            for kid in nd.kids:
                node(kid)

    node(root)
    body = bytes(out)
    return b"\x80" + _bx_pack(len(table)) + bytes(table) + body


# --------------------------------------------------------------------------
# .pak archives
# --------------------------------------------------------------------------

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
        raise ToolError("The archive has no directory this tool can read.")
    eocd, count, cd_size, cd_off = found
    records = []
    pos = cd_off
    for _ in range(count):
        if data[pos:pos + 4] not in CDIR_SIGS:
            raise ToolError("The archive's directory is damaged.")
        flags, method = struct.unpack("<HH", data[pos + 8:pos + 12])
        crc, csize, usize, nlen, xlen, clen = struct.unpack("<IIIHHH", data[pos + 16:pos + 34])
        lho = struct.unpack("<I", data[pos + 42:pos + 46])[0]
        name = data[pos + 46:pos + 46 + nlen].decode("latin-1").replace("\\", "/")
        records.append({"pos": pos, "len": 46 + nlen + xlen + clen, "name": name, "flags": flags, "method": method,
                        "crc": crc, "csize": csize, "usize": usize, "lho": lho})
        pos += 46 + nlen + xlen + clen
    if pos != cd_off + cd_size:
        raise ToolError("The archive's directory has an unexpected size.")
    lhos = sorted(r["lho"] for r in records)
    if len(set(lhos)) != len(lhos):
        raise ToolError("The archive has entries sharing data, which this tool doesn't handle.")
    ends = dict(zip(lhos, lhos[1:] + [cd_off]))
    for r in records:
        r["end"] = ends[r["lho"]]
        if data[r["lho"]:r["lho"] + 4] not in LOCAL_SIGS:
            raise ToolError("The archive's entry %s is damaged." % r["name"])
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
    raise ToolError("Couldn't read %s in the archive." % rec["name"])


def encode_member(content, method, variant):
    """(stored bytes, crc, csize, usize) for content, compressed and encoded the way `variant` says."""
    if method == 8:
        co = zlib.compressobj(9, zlib.DEFLATED, -15)
        comp = bytearray(co.compress(content) + co.flush())
    elif method == 0:
        comp = bytearray(content)
    else:
        raise ToolError("The archive entry uses a compression this tool doesn't know (%d)." % method)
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
        raise ToolError("The archive is stored in a way this tool doesn't handle.")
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
        raise ToolError("The archive has too many entries.")
    eocd = bytearray(data[layout["eocd"]:])
    struct.pack_into("<HHII", eocd, 8, count, count, len(central), len(out))
    return bytes(out + central + eocd)


# --------------------------------------------------------------------------
# Finding the repack and the game
# --------------------------------------------------------------------------

def is_repack(d):
    return bool(d) and os.path.isfile(os.path.join(d, "REPACK.json")) and Tree(d).find("Client") is not None


def find_repack(arg, here):
    """The repack folder: the one given (or the one whose Client folder was given), else the first one found
    near the package, in the usual places, or typed in."""
    if arg:
        p = os.path.abspath(os.path.expanduser(arg.strip().strip('"')))
        for d in (p, os.path.dirname(p)):
            if is_repack(d):
                return d
        raise ToolError("%s isn't the repack folder (the folder that holds REPACK.json and Client)." % p)
    starts = []
    for s in (os.getcwd(), os.path.dirname(os.path.abspath(here))):
        for _ in range(4):
            if s not in starts:
                starts.append(s)
            s = os.path.dirname(s)
    pats = []
    for s in starts:
        pats += [s, os.path.join(s, "Aetherfall*"), os.path.join(s, "Games", "Aetherfall*")]
    home = os.path.expanduser("~")
    pats += [os.path.join(home, "Games", "AION", "Games", "Aetherfall*"),
             os.path.join(home, "Games", "*", "Games", "Aetherfall*"),
             os.path.join(home, "Games", "Aetherfall*"), os.path.join(home, "Games", "*", "Aetherfall*"),
             os.path.join(home, "Aetherfall*"), os.path.join(home, "Desktop", "Aetherfall*")]
    if os.name == "nt":
        for letter in "CDEFGHIJ":
            drive = letter + ":\\"
            if os.path.isdir(drive):
                pats += [os.path.join(drive, "Aetherfall*"), os.path.join(drive, "*", "Aetherfall*"),
                         os.path.join(drive, "Games", "*", "Aetherfall*"), os.path.join(drive, "*")]
    for pat in pats:
        for d in sorted(glob.glob(pat)):
            if is_repack(d):
                return os.path.realpath(d)
    if sys.stdin and sys.stdin.isatty():
        say("Couldn't find the Aetherfall repack folder (the one that holds REPACK.json and Client).")
        typed = input("Type or paste its path (or drag the folder here), then press Enter: ").strip().strip('"')
        if typed:
            return find_repack(typed, here)
    raise ToolError("Couldn't find the repack folder. Give it with --repack FOLDER.")


def game_running():
    """True when the game client (aion.bin) runs, on Windows or under Wine."""
    if os.name == "nt":
        try:
            out = subprocess.run(["tasklist", "/FO", "CSV", "/NH"], stdout=subprocess.PIPE,
                                 stderr=subprocess.DEVNULL, universal_newlines=True, timeout=30).stdout.lower()
        except (OSError, subprocess.SubprocessError):
            return False
        return '"aion.bin"' in out or '"aion.exe"' in out
    if not os.path.isdir("/proc"):
        return False
    me = str(os.getpid())
    for pid in os.listdir("/proc"):
        if not pid.isdigit() or pid == me:
            continue
        try:
            argv0 = read_bytes("/proc/%s/cmdline" % pid).split(b"\0")[0].lower()
        except OSError:
            continue
        if re.search(rb"(^|[\\/])aion\.(bin|exe)$", argv0):
            return True
    return False


# --------------------------------------------------------------------------
# Recolouring
# --------------------------------------------------------------------------

def smooth(lo, hi, x):
    t = min(1.0, max(0.0, (x - lo) / (hi - lo)))
    return t * t * (3 - 2 * t)


class Shades:
    def __init__(self, panel, accent, lift=0.0, soft=0.0, mono=False):
        self.panel, self.accent, self.lift, self.soft = panel % 360, accent % 360, lift, soft
        self.mono = mono
        self._cache = {}

    def pixel(self, bgr):
        """One colour, as 0xRRGGBB. Steel and navy take the panel colour, bright blue and gold the highlight
        colour; reds, greens and purples keep their own."""
        got = self._cache.get(bgr)
        if got is None:
            r, g, b = bgr >> 16, bgr >> 8 & 255, bgr & 255
            h, s, v = colorsys.rgb_to_hsv(r / 255, g / 255, b / 255)
            h *= 360
            tint = (0.30 + 0.4 * self.soft) * (1 - v)   # near-black glass gets a hint of colour, white none
            dark = bool(self.lift) and v < 0.35         # brightening shows it when neighbours are split up
            if self.mono:
                if s >= 0.12 and (h < (14 if v < 0.35 else 25) or 65 < h < 150 or h > 285):
                    self._cache[bgr] = bgr              # warnings and other colours that mean something
                    return bgr
                gold = v >= 0.35 and s >= 0.12 and h <= 65
                v *= 0.60 if gold else 0.32 + 0.68 * smooth(0.25, 0.90, v)
                grey = round(v * 255)
                got = self._cache[bgr] = grey << 16 | grey << 8 | grey
                return got
            if s >= 0.12 and (14 if dark else 25) <= h <= 65:           # gold
                h, s, light = self.accent, s * 0.9, 1.0
            elif s < 0.12 or (120 if dark else 150) <= h <= (285 if dark else 255):     # grey, steel, navy, blue
                up = 0.3 * self.soft                    # pastel: only the brightest blues turn pink
                light = smooth(0.40 + up, 0.58 + up, v) * smooth(0.18, 0.34, s)
                s = max(s * (0.95 - 0.10 * light), tint)
                h = self.panel
                if not self.soft:
                    h += ((self.accent - self.panel + 180) % 360 - 180) * light
            else:
                self._cache[bgr] = bgr
                return bgr
            if self.lift:                               # true black (outlines, empty gauges) stays black
                v += self.lift * (1 - v) ** 2 * smooth(0.02, 0.16, v)
            if self.soft:                               # blend the two pastels directly, not through purple
                top = 1 - self.soft
                one = colorsys.hsv_to_rgb(self.panel / 360, min(s, 0.90 * top), v)
                two = colorsys.hsv_to_rgb(self.accent / 360, min(s, 0.64 * top), v)
                r, g, b = (x + (y - x) * light for x, y in zip(one, two))
            else:
                r, g, b = colorsys.hsv_to_rgb(h % 360 / 360, min(1.0, s), v)
            got = round(r * 255) << 16 | round(g * 255) << 8 | round(b * 255)
            self._cache[bgr] = got
        return got

    def text(self, value):
        """A colour attribute such as "0.561,0.890,0.925,1.0", tinted; None if the theme leaves it alone."""
        parts = value.split(",")
        rule = TEXT.get(",".join(parts[:3])) if len(parts) == 4 else None
        if rule is None:
            return None
        if self.mono:
            return ",".join(["%.3f" % rule[2]] * 3 + parts[3:])
        # On lighter panels the text has to be lighter too.
        rgb = colorsys.hsv_to_rgb((self.accent if rule[0] == "accent" else self.panel) / 360,
                                  rule[1] * (1 - 1.3 * self.soft), 1 - (1 - rule[2]) * (1 - 1.4 * self.soft))
        return ",".join(["%.3f" % c for c in rgb] + parts[3:])


def dds_pixels(d, what):
    """The 32-bit pixels of an uncompressed BGRA texture (with any smaller copies that follow)."""
    if d[:4] != b"DDS " or len(d) < 132 or (len(d) - 128) % 4:
        raise ToolError("%s isn't a texture this tool knows." % what)
    flags, fourcc, bits, r, g, b, a = struct.unpack("<I4sIIIII", d[80:108])
    if fourcc != b"\0\0\0\0" or (bits, r, g, b, a) != (32, 0xFF0000, 0xFF00, 0xFF, 0xFF000000):
        raise ToolError("%s is stored in a format this tool doesn't handle." % what)
    return struct.unpack("<%dI" % ((len(d) - 128) // 4), d[128:])


def goldish(v):
    """Parchment, brass and the like: art that is warm by itself, not steel the skin gave a gold line."""
    r, g, b = v >> 16 & 255, v >> 8 & 255, v & 255
    return min(r, g) > b and max(r, g) - b > 0.08 * max(r, g)


def recolour(base, pairs, shades, what, original=None):
    """`base` with every pixel recoloured that differs between the two textures of a pair. Those are the pixels
    the interface skin itself recolours, so icons, maps and gauges stay as they are. No pairs: every pixel.
    `original` is the game's own version of the sheet, whose warm-coloured art is left alone."""
    px = list(dds_pixels(base, what))
    todo = set() if pairs else range(len(px))
    for one, two in pairs:
        p, q = dds_pixels(one, what), dds_pixels(two, what)
        if not len(p) == len(q) == len(px):
            raise ToolError("%s has versions of different sizes." % what)
        todo.update(i for i, (x, y) in enumerate(zip(p, q)) if x != y)
    if original is not None:
        own = dds_pixels(original, what)
        todo = [i for i in todo if not goldish(own[i])]
    if shades.lift and pairs:       # near-black dots the skin skipped would stay behind as specks: fill them in
        width = struct.unpack("<I", base[16:20])[0]
        todo = set(todo)
        for _ in range(3):
            near = {j for i in todo for j in (i - 1, i + 1, i - width, i + width) if 0 <= j < len(px)} - todo
            todo |= {j for j in near if px[j] >> 24 and max(px[j] >> 16 & 255, px[j] >> 8 & 255, px[j] & 255) < 60
                     and sum(k in todo for k in (j - 1, j + 1, j - width, j + width)) >= 2}
    pixel = shades.pixel
    for i in todo:
        v = px[i]
        if v & 0xFF000000:
            px[i] = v & 0xFF000000 | pixel(v & 0xFFFFFF)
    return base[:128] + struct.pack("<%dI" % len(px), *px)


def retint_xml(data, shades):
    """A dialog with the skin's text colours tinted, or None if it has none of them."""
    table, root = bxml_decode(data)
    hits = 0
    stack = [root]
    while stack:
        nd = stack.pop()
        stack.extend(nd.kids)
        for at in nd.attrs:
            if at[0] in TEXT_KEYS:
                new = shades.text(at[2])
                if new is not None and new != at[2]:
                    at[2] = new
                    hits += 1
    return bxml_encode(table, root) if hits else None


# --------------------------------------------------------------------------
# The repack's interface mod
# --------------------------------------------------------------------------

def dump(o):
    return json.dumps(o, indent=2, ensure_ascii=False).encode("utf-8")


class Interface:
    def __init__(self, repack):
        self.repack = repack
        self.client = Tree(repack).find("Client")
        self.tree = Tree(self.client)
        self.dir = self.tree.find(UI_DIR)
        self.manifest_path = self.tree.find(UI_DIR + "/manifest.json")
        self.payload_dir = self.tree.find(UI_DIR + "/payloads")
        if not self.manifest_path or not self.payload_dir:
            raise ToolError("This repack has no Aetherfall Interface (Client/%s). Update the repack first." % UI_DIR)
        try:
            self.manifest = json.loads(read_bytes(self.manifest_path).decode("utf-8-sig"))
            self.themes = self.manifest["themes"]
            self.themes["list"], self.themes["layout"], self.manifest["archives"][UI_PAK]["entries"]
        except (ValueError, KeyError, TypeError):
            raise ToolError("The interface's manifest.json isn't in the form this tool knows; nothing was changed.")
        self.state_path = os.path.join(self.dir, "state.json")
        self.record_path = os.path.join(self.dir, RECORD)

    # ---- small files
    def state(self):
        try:
            st = json.loads(read_bytes(self.state_path).decode("utf-8-sig"))
        except FileNotFoundError:
            return {"Desired": "on"}
        except ValueError:
            raise ToolError("Client/%s/state.json is damaged; nothing was changed." % UI_DIR)
        return st if isinstance(st, dict) else {"Desired": "on"}

    def save_state(self, st):
        write_atomic(self.state_path, json.dumps(st, separators=(",", ":"), ensure_ascii=False).encode("utf-8"))

    def record(self):
        try:
            rec = json.loads(read_bytes(self.record_path).decode("utf-8"))
            return rec if isinstance(rec, dict) else {}
        except (OSError, ValueError):
            return {}

    def save_record(self, rec):
        write_atomic(self.record_path, dump(rec))

    def mark_generated(self, changes):
        """Tell the repack's file check about files changed here: {client-relative path: sha256, or None}."""
        path = self.tree.find(GENERATED)
        if not path:
            return
        try:
            rec = json.loads(read_bytes(path).decode("utf-8-sig"))
            files = rec["files"]
            have = {k.replace("\\", "/").lower(): k for k in files}
        except (ValueError, KeyError, TypeError, AttributeError):
            return
        for rel, value in changes.items():
            key = have.get(rel.lower(), rel)
            if value is None:
                files.pop(key, None)
            else:
                files[key] = value
        write_atomic(path, json.dumps(rec, separators=(",", ":"), ensure_ascii=False).encode("utf-8"))

    # ---- payloads
    def payload_path(self, h):
        if not re.match(r"^[0-9a-f]{64}$", str(h)):
            raise ToolError("The interface's manifest.json names an unexpected file.")
        return os.path.join(self.payload_dir, h + ".gz")

    def payload(self, h):
        try:
            data = gzip.decompress(read_bytes(self.payload_path(h)))
        except (OSError, EOFError, zlib.error):
            raise ToolError("The interface file %s.gz is missing or damaged. Verify the repack's files first." % h[:16])
        if sha(data) != h:
            raise ToolError("The interface file %s.gz is damaged. Verify the repack's files first." % h[:16])
        return data

    def listed(self):
        return [t["id"] for t in self.themes["list"] if isinstance(t, dict) and t.get("id") in THEMES]

    def theme_name(self, i):
        for t in self.themes["list"]:
            if t.get("id") == i:
                return t.get("name") or i
        return i or "none"

    def stock_hashes(self):
        """Every content hash that belongs to the repack itself."""
        out = set()
        for part in list(self.manifest["archives"].values()) + [{"entries": self.manifest.get("files") or {}}]:
            for e in part["entries"].values():
                out.update(e.values())
        for name, theme in self.themes["layout"].items():
            if name not in THEMES:
                for entries in theme.values():
                    out.update(entries.values())
        return out

    def build(self, shades):
        """{archive: {entry: contents}} of the theme."""
        others = [t for k, t in self.themes["layout"].items() if k not in THEMES]
        out, done = {}, {}
        for archive, part in self.manifest["archives"].items():
            for name, e in part["entries"].items():
                key = (e["off"], e["on"], e["layout"])
                if archive == UI_PAK:
                    alts = sorted({t.get(archive, {}).get(name) for t in others} - {None, e["layout"]})
                    key += tuple(alts)
                    if key not in done:
                        base = self.payload(e["layout"])
                        # The HUD's own sheet: what the repack's themes recolour. Window sheets: what its skin does.
                        pairs, own = [(base, self.payload(a)) for a in alts], None
                        if not pairs and e["off"] != e["on"] and e["on"] == e["layout"]:
                            own = self.payload(e["off"])
                            pairs = [(own, base)]
                        done[key] = recolour(base, pairs, shades, name, own) if pairs else None
                else:
                    if key not in done:
                        done[key] = retint_xml(self.payload(e["layout"]), shades)
                data = done[key]
                if data is not None and sha(data) != e["layout"]:
                    out.setdefault(archive, {})[name] = data
        if UI_PAK not in out:
            raise ToolError("The interface's art isn't in the form this tool knows; nothing was changed.")
        return out

    def loose_art(self):
        """{name inside ui.pak: (contents in the off, on and layout states)} of the loose art to add there."""
        out = {}
        for rel, e in (self.manifest.get("files") or {}).items():       # the classic look's Wardrobe
            if rel.lower().startswith(LOOSE_UI.lower() + "/") and rel.lower().endswith(".dds"):
                out[rel[len(LOOSE_UI) + 1:]] = tuple(self.payload(e[k]) for k in ("off", "on", "layout"))
        top = self.tree.find(LOOSE_UI + "/" + AION2)
        for folder, dirs, files in os.walk(top) if top else ():
            dirs.sort()
            for name in sorted(files):
                rel = os.path.relpath(os.path.join(folder, name), top).replace(os.sep, "/")
                low = rel.lower()
                if not low.endswith(".dds") or GAUGES.match(low):
                    continue
                variant = re.search(r"-(\w+)\.dds$", low) if low.startswith("native/") else None
                if variant and not low.endswith(AION2_DEFAULT):
                    continue
                out[AION2 + "/" + rel] = (read_bytes(os.path.join(folder, name)),) * 3
        return out

    def build_loose(self, art, shades):
        """{name inside ui.pak: recoloured contents} for loose_art()."""
        sheets = {k.lower(): e for k, e in self.manifest["archives"][UI_PAK]["entries"].items()}
        others = [t.get(UI_PAK, {}) for k, t in self.themes["layout"].items() if k not in THEMES]
        out = {}
        for name, (_, _, base) in art.items():
            low = name.lower()
            pairs, own = [], None
            if low.startswith(AION2.lower() + "/native/"):
                sheet = low.rsplit("/", 1)[1]
                themed = sheet.endswith(AION2_DEFAULT)
                e = sheets.get(sheet[:-len(AION2_DEFAULT)] + ".dds" if themed else sheet)
                if e is None:
                    continue                                    # nothing to tell its frames from its pictures
                if themed:
                    classic = self.payload(e["layout"])
                    pairs = [(classic, base)]
                    for t in others:
                        h = {k.lower(): v for k, v in t.items()}.get(sheet[:-len(AION2_DEFAULT)] + ".dds")
                        if h:
                            pairs.append((classic, self.payload(h)))
                    for t in self.themes["list"]:
                        path = self.tree.find("%s/%s" % (LOOSE_UI, name[:-len(AION2_DEFAULT)] + "-%s.dds" % t.get("id")))
                        if path and not path.lower().endswith(AION2_DEFAULT):
                            pairs.append((base, read_bytes(path)))
                else:
                    own = self.payload(e["off"])
                    pairs = [(own, base)]
            data = recolour(base, pairs, shades, name, own)
            if data != base:
                out[name] = data
        return out

    # ---- the game's archives
    def fix_archives(self, ours, extra, drop):
        """Bring the archives to contents the launcher will know. Entries holding one of `ours` (content hashes)
        get the repack's default version back: the launcher only replaces what it can name, so this has to happen
        before they leave its list. `extra` {name: contents} is added to ui.pak, `drop` names are taken out."""
        writes = []
        for archive, part in self.manifest["archives"].items():
            path = self.tree.find(archive)
            if not path:
                raise ToolError("Client/%s is missing. Verify the repack's files first." % archive)
            data = read_bytes(path)
            layout = pak_layout(data)
            have = {r["name"].lower(): r for r in layout["records"]}
            wanted = {}
            for name, e in part["entries"].items():
                rec = have.get(name.lower())
                if rec is not None and ours and sha(member_variant(data, rec)[1]) in ours:
                    wanted[rec["name"]] = self.payload(e["layout"])
            new, gone = {}, set()
            if archive == UI_PAK:
                gone = {n.lower() for n in drop} & set(have) - {n.lower() for n in extra}
                for name, content in extra.items():
                    rec = have.get(name.lower())
                    if rec is None:
                        new[name] = content
                    elif member_variant(data, rec)[1] != content:
                        wanted[rec["name"]] = content
            if not (wanted or new or gone):
                continue
            out = rebuild_pak(data, layout, wanted, new, gone)
            check = pak_layout(out)
            after = {r["name"].lower(): r for r in check["records"]}
            if len(after) != len(have) + len(new) - len(gone):
                raise ToolError("Checking the rebuilt %s failed; nothing was changed." % archive)
            for name, content in list(wanted.items()) + list(new.items()):
                if member_variant(out, after[name.lower()])[1] != content:
                    raise ToolError("Checking the rebuilt %s failed; nothing was changed." % archive)
            writes.append((archive, path, out, len(wanted), len(new), len(gone)))
        marks = {}
        for archive, path, out, a, b, c in writes:
            write_atomic(path, out)
            marks[archive] = sha(out)
            say("  %s: %s" % (archive, ", ".join(t for n, t in (
                (a, "%d entries back to the repack's own" % a), (b, "%d added" % b), (c, "%d taken out" % c)) if n)))
        return marks

    def strip(self, added):
        """Take this tool's theme and entries out of the manifest (in memory)."""
        self.unlist()
        entries = self.manifest["archives"][UI_PAK]["entries"]
        for name in added:
            entries.pop(name, None)

    def unlist(self):
        self.themes["list"] = [t for t in self.themes["list"] if t.get("id") not in THEMES]
        for i in THEMES:
            self.themes["layout"].pop(i, None)

    def drop_payloads(self, hashes, keep):
        for h in hashes:
            if h not in keep:
                try:
                    os.unlink(self.payload_path(h))
                except OSError:
                    pass


def require_closed():
    if game_running():
        raise ToolError("The game is running. Close it first (the servers can keep running).")
    if os.path.isdir("/proc"):
        for pid in os.listdir("/proc"):
            if pid.isdigit():
                try:
                    argv0 = read_bytes("/proc/%s/cmdline" % pid).split(b"\0")[0].lower()
                except OSError:
                    continue
                if argv0.endswith(b"aetherfall launcher.exe"):
                    raise ToolError("The Aetherfall launcher is open. Close it first.")


def saved_shades(rec):
    """{theme: {"panel": hue, "accent": hue}} from the record (version 1.0.0 had one theme and kept them flat)."""
    got = rec.get("shades")
    if not isinstance(got, dict):
        got = {"pinkpurple": rec} if "panel" in rec else {}
    return {i: {k: float(got.get(i, {}).get(k, t[k])) for k in ("panel", "accent")} for i, t in THEMES.items()}


def build_theme(ui, art, i, hue):
    t = THEMES[i]
    shades = Shades(hue["panel"], hue["accent"], t["lift"], t["soft"], t.get("mono", False))
    built = ui.build(shades)
    built[UI_PAK].update(ui.build_loose(art, shades))
    return built


def cmd_apply(ui, args):
    require_closed()
    rec, st = ui.record(), ui.state()
    chosen = args.theme or (st.get("Theme") if st.get("Theme") in THEMES else "pinkpurple")
    hues = saved_shades({} if args.default_shades else rec)
    if THEMES[chosen].get("mono") and (args.panel is not None or args.accent is not None):
        raise ToolError("%s has no hues to set." % THEMES[chosen]["name"])
    for key in ("panel", "accent"):
        if getattr(args, key) is not None:
            hues[chosen][key] = getattr(args, key) % 360
    was_added = rec.get("added") or []
    ui.strip(was_added)
    stock = ui.stock_hashes()
    entries = ui.manifest["archives"][UI_PAK]["entries"]
    taken = {n.lower() for n in entries}
    art = {n: v for n, v in ui.loose_art().items() if n.lower() not in taken}
    for i, t in THEMES.items():
        say("Colouring %s%s..." % (t["name"], "" if t.get("mono") else
                                   " (panels %g, highlights %g)" % (hues[i]["panel"], hues[i]["accent"])))
    with concurrent.futures.ProcessPoolExecutor(min(len(THEMES), os.cpu_count() or 1)) as pool:
        jobs = {i: pool.submit(build_theme, ui, art, i, hues[i]) for i in THEMES}
        built = {i: job.result() for i, job in jobs.items()}
    art = {n: v for n, v in art.items() if any(n in b[UI_PAK] for b in built.values())}

    layouts, contents = {}, {}
    for i, archives in built.items():
        for archive, items in archives.items():
            for name, data in items.items():
                h = sha(data)
                contents[h] = data
                layouts.setdefault(i, {}).setdefault(archive, {})[name] = h
    for name, states in art.items():
        hashes = [sha(d) for d in states]
        contents.update(zip(hashes, states))
        entries[name] = dict(zip(("off", "on", "layout"), hashes))
    before = set(rec.get("hashes") or []) - stock
    now = set(contents) - stock
    previous = rec.get("previous") if st.get("Theme") in THEMES else st.get("Theme")

    # Remember everything first: whatever happens next, 'remove' can still recognise this tool's art.
    rec = {"tool": VERSION, "shades": hues, "previous": previous,
           "added": sorted(set(was_added) | set(art)), "hashes": sorted(before | now)}
    ui.save_record(rec)
    for h, data in contents.items():
        if h not in stock:
            write_atomic(ui.payload_path(h), gzip.compress(data, 6, mtime=0))
    marks = ui.fix_archives(before - now, {n: v[2] for n, v in art.items()}, was_added)
    for i, t in THEMES.items():
        ui.themes["list"].append({"id": i, "name": t["name"]})
        ui.themes["layout"][i] = layouts[i]
    data = dump(ui.manifest)
    write_atomic(ui.manifest_path, data)
    marks[UI_DIR + "/manifest.json"] = sha(data)
    ui.mark_generated(marks)
    st["Theme"] = chosen
    ui.save_state(st)
    ui.drop_payloads(before - now, stock)
    rec["hashes"], rec["added"] = sorted(now), sorted(art)
    ui.save_record(rec)
    say("Done: %s are in the launcher's theme list, and %s is selected."
        % (", ".join('"%s"' % t["name"] for t in THEMES.values()), '"%s"' % THEMES[chosen]["name"]))
    if st.get("Desired") != "layout":
        say('The interface is set to "%s", and themes only show in the Full HUD. Choose Full HUD for Aetherfall '
            "Interface in the launcher's Mods window." % ("skin only" if st.get("Desired") == "on" else "off"))
    say("The launcher puts it into the game the next time you press Play.")


def cmd_remove(ui, args):
    rec = ui.record()
    st = ui.state()
    if not rec and not ui.listed() and st.get("Theme") not in THEMES:
        say("The themes aren't installed.")
        return
    require_closed()
    ours = set(rec.get("hashes") or [])
    for i in THEMES:
        for entries in (ui.themes["layout"].get(i) or {}).values():
            ours.update(entries.values())
    added = rec.get("added") or []
    ui.strip(added)
    stock = ui.stock_hashes()
    ours -= stock
    marks = ui.fix_archives(ours, {}, added)
    write_atomic(ui.manifest_path, dump(ui.manifest))
    marks[UI_DIR + "/manifest.json"] = None
    ui.mark_generated(marks)
    if st.get("Theme") in THEMES:
        known = [t.get("id") for t in ui.themes["list"]]
        st["Theme"] = rec.get("previous") if rec.get("previous") in known else ui.themes.get("default") or "aether"
        ui.save_state(st)
    ui.drop_payloads(ours, stock)
    try:
        os.unlink(ui.record_path)
    except OSError:
        pass
    say("Removed. The interface theme is %s again from the next Play." % ui.theme_name(st.get("Theme")))


def cmd_status(ui, args):
    rec, st = ui.record(), ui.state()
    say("Repack:    %s" % ui.repack)
    say("Interface: %s, version %s" % ({"layout": "Full HUD", "on": "skin only", "off": "off"}.get(
        st.get("Desired"), st.get("Desired")), ui.manifest.get("version", "?")))
    listed, hues = ui.listed(), saved_shades(rec)
    for i in listed:
        say('Theme:     "%s" is in the launcher\'s list%s' % (THEMES[i]["name"], "" if THEMES[i].get("mono") else
            " (panels %g, highlights %g)" % (hues[i]["panel"], hues[i]["accent"])))
    if listed:
        missing = [h for h in rec.get("hashes") or [] if not os.path.isfile(ui.payload_path(h))]
        if missing:
            say("           %d of their files are missing. Run 'apply' again." % len(missing))
    elif rec:
        say("Themes:    a repack update took them out of the launcher's list. Run 'apply' again.")
    else:
        say("Themes:    not installed")
    say("Selected:  %s" % ui.theme_name(st.get("Theme")))
    say("In game:   %s" % (ui.theme_name(st.get("AppliedTheme")) if st.get("Applied") == "layout" else "no theme"))


def main(argv=None):
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--version", action="version", version=VERSION)
    sub = p.add_subparsers(dest="command", metavar="COMMAND")
    sub.required = True
    for name, func, text in (("apply", cmd_apply, "add the themes and choose one (again after a repack update)"),
                             ("remove", cmd_remove, "take the themes out again"),
                             ("status", cmd_status, "show what is installed")):
        s = sub.add_parser(name, help=text)
        s.set_defaults(func=func)
        s.add_argument("--repack", help="the repack folder (found by itself in the usual places)")
        if name == "apply":
            s.add_argument("theme", nargs="?", choices=list(THEMES), help="the theme to choose")
            s.add_argument("--panel", type=float, metavar="HUE", help="that theme's panel colour, 0-360")
            s.add_argument("--accent", type=float, metavar="HUE", help="that theme's highlight colour, 0-360")
            s.add_argument("--default-shades", action="store_true", help="forget the shades given earlier")
    args = p.parse_args(argv)
    try:
        args.func(Interface(find_repack(args.repack, __file__)), args)
    except ToolError as e:
        say("Error: %s" % e)
        return 1
    except OSError as e:
        say("Error: %s" % e)
        return 1
    except KeyboardInterrupt:
        say("Stopped.")
        return 130
    return 0


if __name__ == "__main__":
    sys.exit(main())
