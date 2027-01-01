#!/usr/bin/env python3
"""Aion 7.7's refreshed versions of the hairstyles the repack already has.

7.7 repainted the old hair textures and rebuilt the hair models to go with them, so the two only fit together: this
tool brings over both, either as extra styles next to the old ones (add-new) or in place of them (apply).

Usage:
  python3 aion-hair-refresh.py compare  [--source CLIENT] [--repack FOLDER] [--out FILE.html] [STYLE ...]
  python3 aion-hair-refresh.py add-new  [--source CLIENT] [--repack FOLDER] [STYLE ...]
  python3 aion-hair-refresh.py drop-new [--repack FOLDER] [STYLE ...]
  python3 aion-hair-refresh.py status   [--repack FOLDER]
  python3 aion-hair-refresh.py apply    [--source CLIENT] [--repack FOLDER] [STYLE ...]
  python3 aion-hair-refresh.py remove   [--repack FOLDER]
  python3 aion-hair-refresh.py add-old  STYLE ... [--repack FOLDER]
  python3 aion-hair-refresh.py drop-old STYLE ... [--repack FOLDER]

compare  changes nothing. Writes a page with pictures of every hairstyle, the repack's next to 7.7's.
add-new  adds 7.7's versions to the character creator as extra styles, all or only the ones named (lf012, dm003, or
         lf for all of Elyos female). The old styles don't change. 7.7's version of style 12 gets number 142: always
         130 more. Its picture in the creator is the old style's with a gold mark. After a repack update, run the
         same command again to put them back in the list.
drop-new takes the extra styles out again, all or only the ones named by their old number (lf012). First give
         characters who wear them another hairstyle: without the model they would be bald.
status   shows what is in place now.
apply    puts 7.7's versions in place of the old ones instead. The styles keep their numbers, so characters who wear
         them get the new look by themselves. It first undoes an earlier apply, so the last one counts.
remove   undoes apply. Styles made with add-old stay.
add-old  goes with apply: adds the repack's old version of a style (df054) to the character creator as an extra style
         with a number of its own. After a repack update, run add-old without a style to put them all back in the list.
drop-old takes such an extra style out again.

--new-bones  makes apply also bring over styles whose bones changed although 4.8 has animations for the old bones
             (lf001). add-new always does, because an extra style doesn't use those animations.

Only styles stored in the repack's own archives are brought over, not the ones added later from newer clients.
Without --source, the tool looks for a client folder with 7.7 in its path under your home folder.
The newer client is only read. Close the game before changing anything. A repack update or a repair may put the
repack's own archives back; then run the same commands again.
Only for your own install: the models and textures are NCsoft's.
"""
import argparse
import base64
import glob
import hashlib
import html
import json
import mmap
import os
import re
import shutil
import struct
import sys
import tempfile
import zlib

VERSION = "2.3.0"
KEEP = "Client/Mods/HairTextures"
STATE = KEEP + "/state.json"
EXTRA = KEEP + "/old-styles.json"
ADDED = KEEP + "/new-styles.json"
SHIFT, HIGHEST = 130, 200       # number of an extra style; 4.8's Game.dll shows style 1 for numbers over 200
GROUPS = {"lf": "Elyos female", "lm": "Elyos male", "df": "Asmodian female", "dm": "Asmodian male"}
FOLDERS = ("objects/pc2/%s/mesh", "objects/pc/%s/mesh")          # where newer and older clients keep hair


class PakError(Exception):
    pass


class ToolError(Exception):
    pass


HAIR_FILE = re.compile(r"^(lf|lm|df|dm)([0-9]{3})_hair(_lod[12])?\.(cgf|phy)$", re.I)
ENGINE_DEFAULT = re.compile(r"^textures/defaults/", re.I)
TEXTURE_REF = re.compile(rb"(?i)(?:objects|textures)[\\/][A-Za-z0-9_\-\\/. ]{1,200}?\.(?:dds|tif|tga)(?=\x00)")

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

def read_bytes(path):
    with open(path, "rb") as f:
        return f.read()



class Tree:
    """Finds files under a client folder whatever the letter case of each part of the path."""

    def __init__(self, root):
        self.root = root
        self._dirs = {}

    def _listing(self, real_dir):
        if real_dir not in self._dirs:
            try:
                names = os.listdir(real_dir)
            except OSError:
                names = []
            self._dirs[real_dir] = {n.lower(): n for n in names}
        return self._dirs[real_dir]

    def forget(self, real_dir=None):
        if real_dir is None:
            self._dirs.clear()
        else:
            self._dirs.pop(real_dir, None)

    def find(self, rel):
        """The real path of client-relative `rel` (any case, / or \\), or None."""
        cur = self.root
        for part in re.split(r"[\\/]+", rel.strip("\\/")):
            if part in ("", ".", ".."):
                return None
            real = self._listing(cur).get(part.lower())
            if real is None:
                return None
            cur = os.path.join(cur, real)
        return cur

    def spelled(self, rel):
        """`rel` with each existing folder spelled as it is on disk; missing parts kept as given."""
        cur = self.root
        out = []
        parts = [p for p in re.split(r"[\\/]+", rel.strip("\\/")) if p]
        for i, part in enumerate(parts):
            if part in (".", ".."):
                raise ToolError("Unexpected path %r." % rel)
            real = self._listing(cur).get(part.lower()) if os.path.isdir(cur) else None
            name = real if real is not None else part
            out.append(name)
            cur = os.path.join(cur, name)
        return "/".join(out)

    def paks_in(self, rel_dir):
        d = self.find(rel_dir) if rel_dir else self.root
        if not d or not os.path.isdir(d):
            return []
        return [os.path.join(d, real) for low, real in sorted(self._listing(d).items())
                if low.endswith(".pak") and os.path.isfile(os.path.join(d, real))]


# --------------------------------------------------------------------------
# .pak archives
# --------------------------------------------------------------------------

def find_eocd(f, size):
    tail = min(size, 65536 + 22)
    f.seek(size - tail)
    data = f.read(tail)
    for sig in EOCD_SIGS:
        pos = data.rfind(sig)
        while pos >= 0:
            if pos + 22 <= len(data):
                (_, disk, cd_disk, n_disk, n_total, cd_size, cd_off,
                 clen) = struct.unpack("<4sHHHHIIH", data[pos:pos + 22])
                if n_disk == n_total and cd_off + cd_size <= size:
                    return n_total, cd_size, cd_off
            pos = data.rfind(sig, 0, pos)
    return None


class Entry:
    __slots__ = ("pak", "name", "method", "crc", "csize", "usize", "offset")

    def __init__(self, pak, name, method, crc, csize, usize, offset):
        self.pak, self.name, self.method, self.crc = pak, name, method, crc
        self.csize, self.usize, self.offset = csize, usize, offset


_PAK_CACHE = {}


def pak_entries(path):
    """Entries of one archive; [] if it can't be read."""
    if path in _PAK_CACHE:
        return _PAK_CACHE[path]
    out = []
    try:
        size = os.path.getsize(path)
        with open(path, "rb") as f:
            found = find_eocd(f, size)
            if found:
                count, cd_size, cd_off = found
                f.seek(cd_off)
                cd = f.read(cd_size)
                pos = 0
                for _ in range(count):
                    if cd[pos:pos + 4] not in CDIR_SIGS:
                        break
                    method, crc, csize, usize, nlen, xlen, clen = struct.unpack("<6xH4xIIIHHH", cd[pos + 4:pos + 34])
                    offset = struct.unpack("<I", cd[pos + 42:pos + 46])[0]
                    raw = cd[pos + 46:pos + 46 + nlen]
                    name = raw.decode("latin-1").replace("\\", "/")
                    out.append(Entry(path, name, method, crc, csize, usize, offset))
                    pos += 46 + nlen + xlen + clen
    except (OSError, struct.error):
        out = []
    _PAK_CACHE[path] = out
    return out


def read_entry(e):
    """The entry's contents, decoded and checked against its CRC."""
    with open(e.pak, "rb") as f:
        f.seek(e.offset)
        head = f.read(30)
        if head[:4] not in LOCAL_SIGS:
            raise ToolError("%s is damaged (entry %s)." % (e.pak, e.name))
        nlen, xlen = struct.unpack("<HH", head[26:30])
        f.seek(e.offset + 30 + nlen + xlen)
        raw = f.read(e.csize)
    if len(raw) != e.csize:
        raise ToolError("%s is cut short (entry %s)." % (e.pak, e.name))
    for b in _variants(raw, e.csize, e.usize):
        try:
            data = zlib.decompress(b, -15) if e.method == 8 else b
        except zlib.error:
            continue
        if len(data) == e.usize and zlib.crc32(data) & 0xFFFFFFFF == e.crc:
            return data
    raise ToolError("Couldn't read %s from %s (it doesn't decode as this tool expects)." % (e.name, e.pak))


class Client:
    """A client folder: loose files and the files inside its archives, by client-relative path."""

    def __init__(self, root):
        self.root = root
        self.tree = Tree(root)
        self._index = {}

    def _dir_index(self, rel_dir):
        """{lower client-relative path: Entry} for the archives in rel_dir."""
        key = rel_dir.lower()
        if key not in self._index:
            idx = {}
            for pak in self.tree.paks_in(rel_dir):
                for e in pak_entries(pak):
                    full = (rel_dir + "/" + e.name if rel_dir else e.name).lower()
                    idx.setdefault(full, e)
            self._index[key] = idx
        return self._index[key]

    def archived(self, rel):
        """The archive entry holding client-relative `rel`, looking in its folder and the folders above."""
        rel = rel.replace("\\", "/").strip("/").lower()
        parts = rel.split("/")
        for depth in range(len(parts) - 1, -1, -1):
            d = "/".join(parts[:depth])
            e = self._dir_index(d).get(rel)
            if e is not None:
                return e
        return None

    def loose(self, rel):
        p = self.tree.find(rel)
        return p if p and os.path.isfile(p) else None

    def has(self, rel):
        return self.archived(rel) is not None or self.loose(rel) is not None

    def read(self, rel):
        p = self.loose(rel)
        if p:
            return read_bytes(p)
        e = self.archived(rel)
        if e is None:
            raise ToolError("%s isn't in %s." % (rel, self.root))
        return read_entry(e)

    def hair_numbers(self, group, dirs):
        """{number: {lower file name: Entry}} of the hair models and physics in the given folders. Archives
        in a folder above count too when their entries sit in one of these folders (some clients keep
        pc/lf/mesh/... entries in big archives directly in Objects)."""
        want = [d.lower().strip("/") for d in dirs]
        scan = []
        for d in want:
            parts = d.split("/")
            for depth in range(len(parts), -1, -1):
                rel_dir = "/".join(parts[:depth])
                if rel_dir not in scan:
                    scan.append(rel_dir)
        found = {}
        for rel_dir in scan:
            for pak in self.tree.paks_in(rel_dir):
                for e in pak_entries(pak):
                    base = e.name.rsplit("/", 1)[-1]
                    m = HAIR_FILE.match(base)
                    if not (m and m.group(1).lower() == group):
                        continue
                    full = (rel_dir + "/" + e.name if rel_dir else e.name).lower()
                    if full.rsplit("/", 1)[0] in want:
                        found.setdefault(int(m.group(2)), {}).setdefault(base.lower(), e)
        return found


# --------------------------------------------------------------------------
# Models


def chunk_table(d):
    if len(d) < 20 or not (d[:6] in (b"NCAion", b"CryTek")):
        raise ValueError("not a model file")
    tbl = struct.unpack("<I", d[16:20])[0]
    n = struct.unpack("<I", d[tbl:tbl + 4])[0]
    if n > 10000:
        raise ValueError("bad chunk table")
    return [struct.unpack("<IIII", d[tbl + 4 + i * 16:tbl + 20 + i * 16]) for i in range(n)]



def texture_refs(d):
    """Client-relative paths of the textures a model names (lower case, / separators, .dds)."""
    out = []
    for m in TEXTURE_REF.finditer(d):
        p = m.group(0).decode("ascii").replace("\\", "/").lower()
        p = re.sub(r"/+", "/", p)
        p = re.sub(r"\.(tif|tga)$", ".dds", p)
        if ".." in p.split("/"):
            continue
        if p not in out:
            out.append(p)
    return out



# ---- Aion binary XML -------------------------------------------------------------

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

    def find(self, name):
        for k in self.kids:
            if k.name == name:
                return k
        return None

    def text(self, name):
        k = self.find(name)
        return k.value if k is not None else None

    def attr(self, key):
        for k, _, v, _ in self.attrs:
            if k == key:
                return v
        return None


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

def hair_group(root, g):
    """The creator list's Hair items of one race and gender (an XNode), or None."""
    apps = root.find("appearances")
    for ap in (apps.kids if apps is not None else []):
        if (ap.text("name") or "").strip().lower() == "hair":
            attr = ap.find("attr")
            return attr.find(g) if attr is not None else None
    return None


# ---- small helpers -----------------------------------------------------------

def fail(msg):
    sys.exit("error: " + msg)


def sha(b):
    return hashlib.sha256(b).hexdigest()


def write(path, data):
    """Write through a temporary file, so a failure can't leave half a file."""
    os.makedirs(os.path.dirname(os.path.abspath(path)), exist_ok=True)
    fd, tmp = tempfile.mkstemp(dir=os.path.dirname(os.path.abspath(path)), prefix=".aion-hair-refresh-")
    try:
        with os.fdopen(fd, "wb") as f:
            f.write(data)
            f.flush()
            os.fsync(f.fileno())
        os.chmod(tmp, 0o644)
        os.replace(tmp, path)
    except BaseException:
        if os.path.exists(tmp):
            os.unlink(tmp)
        raise


def find_repack(arg):
    home = os.path.expanduser("~")
    here = os.path.dirname(os.path.abspath(__file__))
    cands = [arg] if arg else [os.getcwd(), here] + sorted(
        glob.glob(home + "/Games/Aetherfall-*") + glob.glob(home + "/Games/AION/Games/Aetherfall-*"))
    found = []
    for c in cands:
        c = os.path.realpath(os.path.expanduser(c))
        if os.path.basename(c).lower() == "client":
            c = os.path.dirname(c)
        if os.path.isdir(os.path.join(c, "Client")) and Tree(os.path.join(c, "Client")).find("objects/pc") \
                and c not in found:
            found.append(c)
    if not found:
        fail("no Aetherfall folder found%s; use --repack FOLDER" % (" at " + arg if arg else ""))
    if len(found) > 1 and found[0] != os.path.realpath(os.getcwd()):
        fail("more than one Aetherfall folder found; pick one with --repack:\n  " + "\n  ".join(found))
    return found[0]


def client_root(folder):
    """The folder itself or a folder just inside it that holds Objects and Data, or None."""
    try:
        subs = [os.path.join(folder, n) for n in sorted(os.listdir(folder))]
    except OSError:
        return None
    for d in [folder] + [s for s in subs if os.path.isdir(s)]:
        t = Tree(d)
        if t.find("objects") and t.find("data"):
            return d
    return None


def clients_at_home(repack):
    """Client folders up to seven levels under the home folder, the repack's own left out."""
    home, out = os.path.expanduser("~"), []
    for d, dirs, _ in os.walk(home):
        low = {n.lower() for n in dirs}
        if "objects" in low and "data" in low and ("bin32" in low or "bin64" in low or "l10n" in low):
            real = os.path.realpath(d)
            if real != os.path.realpath(os.path.join(repack, "Client")) and real not in out:
                out.append(real)
            dirs[:] = []
        elif d[len(home):].count(os.sep) >= 8:
            dirs[:] = []
        else:
            dirs[:] = [n for n in dirs if n not in ("node_modules", ".cache", ".git", "proc", "dosdevices")]
    return out


def find_source(arg, repack):
    if arg:
        got = client_root(os.path.realpath(os.path.expanduser(arg)))
        if not got:
            fail("no Aion client (a folder with Objects and Data) at " + arg)
    else:
        print("Looking for the 7.7 client ...", flush=True)
        found = clients_at_home(repack)
        hits = [d for d in found if re.search(r"(?<!\d)7[._ -]?7(?!\d)", d)]
        if len(hits) != 1:
            fail("couldn't tell which client is 7.7; name it with --source \"FOLDER\"."
                 + ("\nClients found:\n  " + "\n  ".join(found) if found else " No other client was found."))
        got = hits[0]
    if os.path.realpath(got) == os.path.realpath(os.path.join(repack, "Client")):
        fail("--source is the repack itself; give the 7.7 client's folder")
    return got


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


# ---- models and textures ------------------------------------------------------

def pieces(d):
    """[(type, version, contents)] of a model's chunks, each up to the next one."""
    table = sorted(chunk_table(d), key=lambda c: c[2])
    ends = [c[2] for c in table[1:]] + [len(d)]
    return [(t, v, d[off:end]) for (t, v, off, _), end in zip(table, ends)]


def bones(d):
    return [n for t, _, c in pieces(d) if t == 0xCCCC0005 for n in re.findall(rb"[\x20-\x7e]{2,}", c)]


def shaders(d):
    return {m.group(1) for t, _, c in pieces(d) if t == 0xCCCC000C for m in re.finditer(rb"\(([A-Za-z0-9_]+)\)/", c[:160])}


def shape(d):
    """(positions, [(corner, corner, corner)], texture points, [same for them]) of the first mesh, placed by its bones
    as in the game."""
    parts = pieces(d)
    mesh = next(c for t, v, c in parts if t == 0xCCCC0000 and v == 0x744)
    nv, nt, nf = struct.unpack("<iii", mesh[20:32])
    p = 36
    spots = [struct.unpack_from("<fff", mesh, p + i * 24) for i in range(nv)]
    p += nv * 24
    faces = [struct.unpack_from("<iii", mesh, p + i * 20) for i in range(nf)]
    p += nf * 20
    uvs = [struct.unpack_from("<ff", mesh, p + i * 8) for i in range(nt)]
    p += nt * 8
    corners = [struct.unpack_from("<iii", mesh, p + i * 12) for i in range(nf)] if nt else []
    p += nf * 12 if nt else 0
    rest = next((c for t, _, c in parts if t == 0xCCCC0012), None)
    if mesh[16] and rest:
        n = struct.unpack_from("<I", rest, 4)[0]
        mats = [struct.unpack_from("<12f", rest, 8 + i * 48) for i in range(n)]
        for i in range(nv):
            links, at = struct.unpack_from("<i", mesh, p)[0], p + 4
            p = at + links * 20
            got = [0.0, 0.0, 0.0]
            for k in range(links):
                b, x, y, z, w = struct.unpack_from("<iffff", mesh, at + k * 20)
                m = mats[b]
                for a in range(3):
                    got[a] += w * (x * m[a] + y * m[3 + a] + z * m[6 + a] + m[9 + a])
            if links:
                spots[i] = got
    return spots, faces, uvs, corners


def draw(d, texture, views=(-1, 1), w=150, h=190):
    """Rows of RGB: the model with its texture, seen from the front and from behind, on dark grey."""
    spots, faces, uvs, corners = shape(d)
    tw, th, tex = Dds(texture).small(256)
    lo = [min(p[a] for p in spots) for a in range(3)]
    hi = [max(p[a] for p in spots) for a in range(3)]
    scale = min((w - 8) / max(1, hi[0] - lo[0]), (h - 8) / max(1, hi[2] - lo[2]), 6)
    mid = [(a + b) / 2 for a, b in zip(lo, hi)]
    rows = [bytearray(b"\x30" * (w * len(views) * 3)) for _ in range(h)]
    for n, side in enumerate(views):
        depth = [[-1e9] * w for _ in range(h)]
        flat = [(w / 2 + (p[0] - mid[0]) * scale * side, h / 2 - (p[2] - mid[2]) * scale, (p[1] - mid[1]) * side) for p in spots]
        for f, c in zip(faces, corners):
            a, b, e = (flat[i] for i in f)
            area = (b[0] - a[0]) * (e[1] - a[1]) - (e[0] - a[0]) * (b[1] - a[1])
            if abs(area) < 1e-6:
                continue
            u = [(b[i] - a[i], e[i] - a[i]) for i in range(3)]
            nz = area / scale / scale
            nx, ny = u[1][0] * u[2][1] - u[2][0] * u[1][1], u[2][0] * u[0][1] - u[0][0] * u[2][1]
            light = 0.45 + 0.55 * abs(nz) / ((nx / scale) ** 2 + (ny / scale) ** 2 + nz * nz) ** 0.5
            ta, tb, te = (uvs[i] for i in c)
            for y in range(max(0, int(min(a[1], b[1], e[1]))), min(h - 1, int(max(a[1], b[1], e[1])) + 1) + 1):
                for x in range(max(0, int(min(a[0], b[0], e[0]))), min(w - 1, int(max(a[0], b[0], e[0])) + 1) + 1):
                    q = ((x - a[0]) * (e[1] - a[1]) - (e[0] - a[0]) * (y - a[1])) / area
                    r = ((b[0] - a[0]) * (y - a[1]) - (x - a[0]) * (b[1] - a[1])) / area
                    if q < 0 or r < 0 or q + r > 1:
                        continue
                    z = a[2] + q * u[2][0] + r * u[2][1]
                    if z <= depth[y][x]:
                        continue
                    tu = ta[0] + q * (tb[0] - ta[0]) + r * (te[0] - ta[0])
                    tv = ta[1] + q * (tb[1] - ta[1]) + r * (te[1] - ta[1])
                    at = int(tu * tw) % tw * 4
                    row = tex[int((1 - tv) * th) % th]
                    if row[at + 3] < 100:
                        continue
                    depth[y][x] = z
                    k = (x + n * w) * 3
                    rows[y][k:k + 3] = bytes(int(v * light) for v in row[at:at + 3])
    return w * len(views), h, rows


class Dds:
    def __init__(self, d):
        if len(d) < 128 or d[:4] != b"DDS ":
            raise ValueError("not a DDS file")
        self.data = d
        self.h, self.w = struct.unpack("<II", d[12:20])
        self.mips = max(1, struct.unpack("<I", d[28:32])[0])
        flags = struct.unpack("<I", d[80:84])[0]
        self.bits = struct.unpack("<I", d[88:92])[0]
        self.masks = struct.unpack("<IIII", d[92:108])
        self.kind = d[84:88].decode("latin-1") if flags & 4 else "%d-bit" % self.bits
        if not (0 < self.w <= 16384 and 0 < self.h <= 16384):
            raise ValueError("odd size")

    def level_size(self, w, h):
        if self.kind in ("DXT1", "DXT2", "DXT3", "DXT4", "DXT5"):
            return max(1, (w + 3) // 4) * max(1, (h + 3) // 4) * (8 if self.kind == "DXT1" else 16)
        return w * h * self.bits // 8 if self.kind.endswith("-bit") else None

    def complete(self):
        size, w, h = 0, self.w, self.h
        for _ in range(self.mips):
            one = self.level_size(w, h)
            if one is None:
                return False
            size, w, h = size + one, max(1, w // 2), max(1, h // 2)
        return len(self.data) >= 128 + size

    def small(self, want=256):
        """(width, height, rows of RGBA bytes) of the largest stored size within `want`, or the smallest one."""
        at, w, h = 128, self.w, self.h
        for _ in range(self.mips - 1):
            if max(w, h) <= want:
                break
            at, w, h = at + self.level_size(w, h), max(1, w // 2), max(1, h // 2)
        d, rows = self.data, [bytearray(w * 4) for _ in range(h)]
        if self.kind.endswith("-bit"):
            n, shifts = self.bits // 8, []
            for m in self.masks:
                low = (m & -m).bit_length() - 1 if m else 0
                shifts.append((m, low, (m >> low) if m else 0))
            for y in range(h):
                for x in range(w):
                    v = int.from_bytes(d[at:at + n], "little")
                    at += n
                    rows[y][x * 4:x * 4 + 4] = bytes(((v & m) >> s) * 255 // top if top else 255 for m, s, top in shifts)
            return w, h, rows
        for by in range(0, h, 4):
            for bx in range(0, w, 4):
                alpha = [255] * 16
                if self.kind != "DXT1":
                    a = int.from_bytes(d[at:at + 8], "little")
                    if self.kind in ("DXT2", "DXT3"):
                        alpha = [((a >> (4 * i)) & 15) * 17 for i in range(16)]
                    else:
                        p, q = a & 255, (a >> 8) & 255
                        ramp = [p, q] + ([((7 - i) * p + i * q) // 7 for i in range(1, 7)] if p > q else
                                         [((5 - i) * p + i * q) // 5 for i in range(1, 5)] + [0, 255])
                        alpha = [ramp[(a >> (16 + 3 * i)) & 7] for i in range(16)]
                    at += 8
                c0, c1, bits = struct.unpack("<HHI", d[at:at + 8])
                at += 8
                rgb = [((c >> 11) * 255 // 31, ((c >> 5) & 63) * 255 // 63, (c & 31) * 255 // 31) for c in (c0, c1)]
                if c0 > c1 or self.kind != "DXT1":
                    rgb += [tuple((2 * a + b) // 3 for a, b in zip(*rgb[:2])),
                            tuple((a + 2 * b) // 3 for a, b in zip(*rgb[:2]))]
                    clear = False
                else:
                    rgb += [tuple((a + b) // 2 for a, b in zip(*rgb[:2])), (0, 0, 0)]
                    clear = True
                for i in range(16):
                    y, x = by + i // 4, bx + i % 4
                    if y < h and x < w:
                        k = (bits >> (2 * i)) & 3
                        rows[y][x * 4:x * 4 + 4] = bytes(rgb[k] + (0 if clear and k == 3 else alpha[i],))
        return w, h, rows


def png(w, h, rows):
    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(b"".join(b"\0" + bytes(r) for r in rows), 6)) + chunk(b"IEND", b""))


def usable(old, new):
    """Why the 4.8 client couldn't use the new texture, or None."""
    if new.kind not in ("DXT1", "DXT3", "DXT5", "32-bit", "24-bit", old.kind if old else ""):
        return "its format (%s) is newer than the 4.8 client" % new.kind.strip("\0")
    if not new.complete():
        return "the file is shorter than its header says"
    if new.w & (new.w - 1) or new.h & (new.h - 1):
        return "its size (%dx%d) isn't a power of two" % (new.w, new.h)
    return None


# ---- what is where ------------------------------------------------------------

class Game(Client):
    def copies(self, rel):
        """Every archive entry of a file: the client's folder for it and the folders above may all have one."""
        rel = rel.replace("\\", "/").strip("/").lower()
        parts, out = rel.split("/"), []
        for depth in range(len(parts) - 1, -1, -1):
            rel_dir = "/".join(parts[:depth])
            for pak in self.tree.paks_in(rel_dir):
                if pak not in self._index:
                    names = {}
                    for e in pak_entries(pak):
                        names.setdefault(e.name.lower().strip("/"), []).append(e)
                    self._index[pak] = names
                out += self._index[pak].get("/".join(parts[depth:]), [])
        return out

    def get(self, rel):
        """The file's contents as the game sees them (archives before loose files), or None."""
        for e in self.copies(rel):
            return read_entry(e)
        p = self.loose(rel)
        return read_bytes(p) if p else None

    def models(self, folder, loose=True):
        """{style: {file name: contents reader}} of the hair models and their physics in one of FOLDERS."""
        out = {}
        for g in GROUPS:
            for n, files in self.hair_numbers(g, [folder % g]).items():
                out["%s%03d" % (g, n)] = {k: (lambda e=e: read_entry(e)) for k, e in files.items()}
            d = self.tree.find(folder % g) if loose else None
            for name in sorted(os.listdir(d)) if d else []:
                m = HAIR_FILE.match(name)
                if m and m.group(1).lower() == g:
                    out.setdefault("%s%03d" % (g, int(m.group(2))), {}).setdefault(
                        name.lower(), lambda p=os.path.join(d, name): read_bytes(p))
        return {k: v for k, v in out.items() if k + "_hair.cgf" in v}

    def animated(self):
        """Styles with animations of their own, which need the bones to stay the same."""
        out = set()
        for g in GROUPS:
            for pak in self.tree.paks_in("objects/pc/%s/animation" % g):
                for e in pak_entries(pak):
                    m = re.match(r"(?i)(?:.*/)?((?:lf|lm|df|dm)[0-9]{3})_hair_.*\.caf$", e.name)
                    if m:
                        out.add(m.group(1).lower())
        return out


class Style:
    def __init__(self, code):
        self.code, self.why, self.state = code, [], ""
        self.old, self.new = {}, {}     # {file name: contents} of the models and physics
        self.textures = {}              # {path: contents} that have to be added
        self.notes = []


def first_texture(d):
    return next((t for t in texture_refs(d) if not ENGINE_DEFAULT.match(t)), None)


def plan(style, ours, theirs, game, source, known, animated, new_bones=False):
    """Fills in what the style needs, or why it can't be done."""
    main = style.code + "_hair.cgf"
    style.old = {k: get() for k, get in ours.items()}
    new = {k: get() for k, get in theirs.items()}
    if new == style.old:
        style.state = "same"
        return
    for name, d in new.items():
        if name.endswith(".cgf"):
            shape(d)                                    # readable?
            if shaders(d) - known:
                style.why.append("%s needs a shader 4.8's hair doesn't use" % name)
    for name in style.old:
        if name in new:
            style.new[name] = new[name]
        elif name.endswith(".cgf"):                     # no such distance model in 7.7: the full one does
            style.new[name] = new[main]
    for name in new:
        if name.endswith(".phy") and name not in style.old:
            style.new[name] = new[name]
    if bones(new[main]) != bones(style.old[main]):
        if style.code in animated and not new_bones:
            style.why.append("its bones changed, and 4.8 has animations for them (--new-bones brings it over anyway)")
        else:
            style.notes.append("other bones" + (", and 4.8 has animations for the old ones" if style.code in animated else ""))
    a, b = shape(style.old[main])[0], shape(new[main])[0]
    far = max(abs(f(p[i] for p in a) - f(p[i] for p in b)) for i in range(3) for f in (min, max))
    if far > 12:
        style.notes.append("size differs by %d" % far)
    for t in {t for n, d in style.new.items() if n.endswith(".cgf") for t in texture_refs(d)}:
        if ENGINE_DEFAULT.match(t) or t in style.textures:
            continue
        data, here = source.get(t), game.get(t)
        if data is None and here is None:
            style.why.append("texture %s is missing" % t)
        elif data is None or here == data:
            continue
        elif here is not None:
            style.why.append("the repack has another %s" % t)
        else:
            why = usable(None, Dds(data))
            if why:
                style.why.append("%s: %s" % (t, why))
            style.textures[t] = data
    style.state = "skip" if style.why else "replace"


# ---- changing the archives ------------------------------------------------------

def directory(path):
    with open(path, "rb") as f, mmap.mmap(f.fileno(), 0, access=mmap.ACCESS_READ) as data:
        return pak_layout(data), bytes(data[pak_layout(data)["cd_off"]:])


def swapped(path, items):
    """(offset, new end of the archive, record) that give entries new contents. items: {name: contents}.
    The new contents go behind the old ones, which stay in the archive."""
    with open(path, "rb") as f, mmap.mmap(f.fileno(), 0, access=mmap.ACCESS_READ) as data:
        layout = pak_layout(data)
        cut, end = layout["cd_off"], layout["cd_off"] + layout["cd_size"]
        listing, blocks, at, entries = bytearray(data[cut:end]), [], cut, []
        for rec in layout["records"]:
            content = items.get(rec["name"].lower())
            if content is None:
                continue
            if rec["flags"] & 8:
                raise PakError("%s is stored in a way this tool doesn't handle" % path)
            variant = member_variant(data, rec)[0]
            stored, crc, csize, usize = encode_member(content, rec["method"], variant)
            nlen, xlen = struct.unpack("<HH", data[rec["lho"] + 26:rec["lho"] + 30])
            head = bytearray(data[rec["lho"]:rec["lho"] + 30 + nlen + xlen])
            struct.pack_into("<III", head, 14, crc, csize, usize)
            p = rec["pos"] - cut
            struct.pack_into("<III", listing, p + 16, crc, csize, usize)
            struct.pack_into("<I", listing, p + 42, at)
            entries.append({"name": rec["name"], "old": [rec["crc"], rec["csize"], rec["usize"], rec["lho"]],
                            "new": [crc, csize, usize, at]})
            blocks += [bytes(head), stored]
            at += len(head) + csize
        close = bytearray(data[end:])
        struct.pack_into("<I", close, layout["eocd"] - end + 16, at)
        tail = b"".join(blocks) + bytes(listing) + bytes(close)
        if cut + len(tail) >= (1 << 32 if cut >= 1 << 31 else 1 << 31):
            raise PakError("%s would get too big" % path)
        return cut, tail, {"cut": cut, "original": base64.b64encode(zlib.compress(data[cut:])).decode(),
                           "before": sha(data[max(0, cut - 4096):cut]), "check": sha(tail), "entries": entries}


def end_of(path, cut):
    with open(path, "rb") as f:
        f.seek(max(0, cut - 4096))
        return f.read(min(cut, 4096)), f.read()


def put_end(path, cut, tail):
    with open(path, "r+b") as f:
        f.seek(cut)
        f.write(tail)
        f.truncate()
        f.flush()
        os.fsync(f.fileno())


def load_state(root):
    p = os.path.join(root, STATE)
    return json.loads(read_bytes(p)) if os.path.isfile(p) else None


def undo(root, st):
    """Puts the repack's textures back. Returns the files that something else has replaced since."""
    gone = []
    for p in st["paks"]:
        path = os.path.join(root, p["pak"])
        if not os.path.isfile(path):
            gone.append(p["pak"])
            continue
        before, tail = end_of(path, p["cut"])
        original = zlib.decompress(base64.b64decode(p["original"]))
        if tail == original:
            continue
        if sha(before) == p["before"] and (sha(tail) == p["check"] or not st["done"]):
            put_end(path, p["cut"], original)
            continue
        # another tool changed the archive after this one: point our entries at the old contents again
        try:
            layout, rest = directory(path)
        except (PakError, OSError, ValueError):
            gone.append(p["pak"])
            continue
        listing, hits = bytearray(rest), 0
        mine = {e["name"]: e for e in p["entries"]}
        for r in layout["records"]:
            e = mine.get(r["name"])
            if e and [r["crc"], r["csize"], r["usize"], r["lho"]] == e["new"]:
                at = r["pos"] - layout["cd_off"]
                struct.pack_into("<III", listing, at + 16, *e["old"][:3])
                struct.pack_into("<I", listing, at + 42, e["old"][3])
                hits += 1
        if hits:
            put_end(path, layout["cd_off"], bytes(listing))
        else:
            gone.append(p["pak"])
    for f in st["added"]:
        path = os.path.join(root, f["file"])
        if os.path.isfile(path):
            if st["done"] and sha(read_bytes(path)) != f["sha"]:
                gone.append(f["file"])
                continue
            os.unlink(path)
        folder = os.path.dirname(path)
        while folder.startswith(os.path.join(root, "Client") + os.sep):
            try:
                os.rmdir(folder)                        # only when it is empty
            except OSError:
                break
            folder = os.path.dirname(folder)
    os.unlink(os.path.join(root, STATE))
    try:
        os.rmdir(os.path.join(root, KEEP))
    except OSError:
        pass
    return gone


def wanted(words):
    out = []
    for w in words:
        m = re.match(r"^(lf|lm|df|dm)0*(\d{0,3})$", w.lower())
        if not m:
            fail("%r isn't a style like lf012, or a group like lf" % w)
        out.append(m.group(1) + ("%03d" % int(m.group(2)) if m.group(2) else ""))
    return lambda code: not out or code.startswith(tuple(out))


def look(root, args, source, log=None):
    print("Repack: %s\n7.7 client: %s" % (root, source), flush=True)
    show, pick = sys.stdout.isatty(), wanted(args.styles)
    game, new = Game(os.path.join(root, "Client")), Game(source)
    ours = game.models(FOLDERS[1], loose=False)
    theirs = new.models(FOLDERS[0]) or new.models(FOLDERS[1])
    if not theirs:
        fail("no hair models could be read in " + source)
    known, animated, out = set(), game.animated(), []
    for code in sorted(ours):
        known |= shaders(ours[code][code + "_hair.cgf"]())
    for code in sorted(ours):
        if not pick(code):
            continue
        if show:
            print("\rReading " + code, end="", flush=True)
        style = Style(code)
        out.append(style)
        if code not in theirs:
            style.state = "not in 7.7"
            continue
        try:
            plan(style, ours[code], theirs[code], game, new, known, animated, args.new_bones)
        except (ToolError, OSError, ValueError, struct.error, IndexError, StopIteration) as e:
            style.state, style.why = "skip", ["can't be read (%s)" % (e or type(e).__name__)]
        if log:
            log(style, game, new)
    if show:
        print("\r" + " " * 20 + "\r", end="")
    return game, out


def counts(styles):
    c = {}
    for x in styles:
        c[x.state] = c.get(x.state, 0) + 1
    names = {"replace": "refreshed in 7.7, apply brings them over", "skip": "different in 7.7, but left alone",
             "same": "the same in both", "not in 7.7": "not in 7.7"}
    out = ["%4d %s" % (c[k], v) for k, v in names.items() if k in c]
    out += ["  left alone: %s: %s" % (x.code, "; ".join(x.why)) for x in styles if x.state == "skip"]
    out += ["  look at: %s: %s" % (x.code, "; ".join(x.notes)) for x in styles if x.state == "replace" and x.notes]
    return out


def cmd_compare(root, args):
    if load_state(root):
        fail("7.7's hairstyles are in place now, so there is nothing to compare; run remove first")
    cards, sizes = [], {}

    def picture(d, client):
        try:
            w, h, rows = draw(d, client.get(first_texture(d)))
            return '<img src="data:image/png;base64,%s">' % base64.b64encode(png(w, h, rows)).decode()
        except (ToolError, ValueError, struct.error, TypeError, IndexError, StopIteration, AttributeError):
            return "<i>no picture</i>"

    def card(style, game, new):
        sizes.update({k: len(v) for k, v in style.textures.items()})
        if style.state in ("replace", "skip"):
            main = style.code + "_hair.cgf"
            cards.append("<div><b>%s</b> %s<br>%s %s</div>" % (
                style.code, html.escape("; ".join(style.why + style.notes)), picture(style.old[main], game) if main in style.old else "",
                picture(style.new[main], new) if main in style.new else ""))
        style.old, style.new, style.textures = {}, {}, {}
    _, styles = look(root, args, find_source(args.source, root), card)
    out = os.path.abspath(os.path.expanduser(args.out))
    write(out, ("<!doctype html><meta charset=utf-8><title>Hairstyles: repack and 7.7</title><style>body{font:14px sans-serif;"
                "background:#222;color:#ddd}div{display:inline-block;margin:6px;padding:6px;border:1px solid #555}</style>"
                "<h1>Hairstyles: repack (left) and 7.7 (right)</h1><p>Front and back. Without the hair colour and the game's "
                "lighting.<pre>%s</pre>%s" % (html.escape("\n".join(counts(styles))), "\n".join(cards))).encode())
    print("\n".join(counts(styles)))
    print("Textures to add: %d (%d MB)" % (len(sizes), sum(sizes.values()) >> 20))
    print("Page: " + out)


def cmd_apply(root, args):
    if game_running():
        fail("close the game and the launcher first")
    if load_added(root):
        fail("7.7's versions are already there as extra styles; run drop-new first if you want them in place of the old ones")
    source = find_source(args.source, root)         # a wrong folder stops here, before any change
    st = load_state(root)
    if st:
        for f in undo(root, st):
            print("note: %s was already replaced (an update?)" % f)
    client = os.path.join(root, "Client")
    game, styles = look(root, args, source)
    paks, added = {}, {}
    for x in styles:
        if x.state != "replace":
            continue
        for name, data in x.new.items():
            rel = "%s/%s" % (FOLDERS[1] % x.code[:2], name)
            hits = game.copies(rel)
            for e in hits:
                paks.setdefault(e.pak, {})[e.name.lower()] = data
            if not hits:
                added[rel] = data
        added.update(x.textures)
    done = [x.code for x in styles if x.state == "replace"]
    if done:
        need = sum(map(len, added.values())) + sum(len(d) for p in paks.values() for d in p.values())
        if shutil.disk_usage(root).free < need * 1.2 + (64 << 20):
            fail("not enough free disk space (about %d MB needed)" % (need * 1.2 / (1 << 20) + 64))
        st = {"version": VERSION, "done": False, "styles": done, "paks": [], "added": []}
        ends = []
        for path, items in sorted(paks.items()):
            at, tail, rec = swapped(path, items)
            ends.append((path, at, tail))
            st["paks"].append(dict(rec, pak=os.path.relpath(path, root).replace(os.sep, "/")))
        for rel, data in sorted(added.items()):
            rel = game.tree.spelled(rel)
            if os.path.exists(os.path.join(client, rel)):
                continue                                        # it was there and unused: leave it
            st["added"].append({"file": "Client/" + rel, "sha": sha(data)})
        write(os.path.join(root, STATE), json.dumps(st).encode())
        try:
            for (rel, data) in sorted(added.items()):
                path = os.path.join(client, game.tree.spelled(rel))
                if not os.path.exists(path):
                    write(path, data)
            for (path, at, tail), rec in zip(ends, st["paks"]):
                put_end(path, at, tail)
                with open(path, "rb") as f, mmap.mmap(f.fileno(), 0, access=mmap.ACCESS_READ) as data:
                    mine = [r for r in pak_layout(data)["records"] if r["lho"] >= at]
                    if len(mine) != len(rec["entries"]):
                        raise PakError("an entry is missing in " + path)
                    for r in mine:
                        member_variant(data, r)
        except (PakError, OSError) as e:
            undo(root, st)
            fail("changing the files failed, so the old hairstyles were put back: %s" % e)
        st["done"] = True
        write(os.path.join(root, STATE), json.dumps(st).encode())
    print("\n".join(counts(styles)))
    print("Replaced %d hairstyles and added %d textures." % (len(done), sum(k.endswith(".dds") for k in added)))


def cmd_status(root, args):
    show_extras(root)
    if load_added(root):
        show_added(root)
        return
    st = load_state(root)
    if not st:
        print("The repack's own hairstyles are in place.")
        return
    ok = st["done"]
    for p in st["paks"]:
        try:
            now = {r["name"]: [r["crc"], r["csize"], r["usize"], r["lho"]]
                   for r in directory(os.path.join(root, p["pak"]))[0]["records"]}
        except (PakError, OSError, ValueError):
            now = {}
        good = sum(now.get(e["name"]) == e["new"] for e in p["entries"])
        print("%s: %d of %d models in place" % (p["pak"], good, len(p["entries"])))
        ok = ok and good == len(p["entries"])
    good = sum(os.path.isfile(os.path.join(root, f["file"])) and sha(read_bytes(os.path.join(root, f["file"]))) == f["sha"]
               for f in st["added"])
    print("added files: %d of %d in place" % (good, len(st["added"])))
    print("%d hairstyles from 7.7: %s" % (len(st["styles"]), "in place" if ok and good == len(st["added"]) else
                                          "not complete; run apply again"))


def cmd_remove(root, args):
    if game_running():
        fail("close the game and the launcher first")
    st = load_state(root)
    if not st:
        print("Nothing to remove.")
        return
    for f in undo(root, st):
        print("note: %s was changed since apply (an update?), so it stays as it is" % f)
    print("The repack's own hairstyles are back.")


# ---- old versions as extra styles ---------------------------------------------------

# The English creator shows the first list; the Korean one is kept in step.
LISTS = (("L10N/enu/data/data.pak", "ui/createinfos_ncwest.xml"), ("Data/ui/ui.pak", "createinfos.xml"))
ICON = "Data/Preset/icons/icon_preset_hair_%s_%03d.dds"


def extras(root):
    p = os.path.join(root, EXTRA)
    return json.loads(read_bytes(p)) if os.path.isfile(p) else {}


def old_model(root, game, rel):
    """A model or physics file as it was before apply, or None."""
    st = load_state(root)
    mine = {(p["pak"].lower(), e["name"].lower()): e for p in (st["paks"] if st else []) for e in p["entries"]}
    hits = game.copies(rel)
    for e in hits:
        was = mine.get((os.path.relpath(e.pak, root).replace(os.sep, "/").lower(), e.name.lower()))
        if was and [e.crc, e.csize, e.usize, e.offset] == was["new"]:
            e = Entry(e.pak, e.name, e.method, *was["old"])
        return read_entry(e)
    path = game.loose(rel)
    if path and st and any(f["file"].lower() == "client/" + rel.lower() for f in st["added"]):
        return None                                     # apply added it
    return read_bytes(path) if path else None


def tidy(data):
    """Whether the archive holds just its listed entries, one behind the other. The repack's launcher reads these
    archives from the start and stops at an entry that is there twice."""
    end = 0
    layout = pak_layout(data)
    for r in sorted(layout["records"], key=lambda r: r["lho"]):
        if r["lho"] != end:
            return False
        end += 30 + sum(struct.unpack("<HH", data[end + 26:end + 30])) + r["csize"]
    return end == layout["cd_off"]


def repacked(data, items):
    """The archive with new contents for entries {lower name: contents}, and without leftovers between the entries.
    Every other entry is copied byte for byte."""
    layout, out, central = pak_layout(data), [], {}
    at = 0
    for r in sorted(layout["records"], key=lambda r: r["lho"]):
        if r["flags"] & 8:
            raise PakError("the archive is stored in a way this tool doesn't handle")
        size = 30 + sum(struct.unpack("<HH", data[r["lho"] + 26:r["lho"] + 30]))
        head, cd = bytearray(data[r["lho"]:r["lho"] + size]), bytearray(data[r["pos"]:r["pos"] + r["len"]])
        stored = data[r["lho"] + size:r["lho"] + size + r["csize"]]
        if r["name"].lower() in items:
            stored, crc, csize, usize = encode_member(items[r["name"].lower()], r["method"], member_variant(data, r)[0])
            struct.pack_into("<III", head, 14, crc, csize, usize)
            struct.pack_into("<III", cd, 16, crc, csize, usize)
        struct.pack_into("<I", cd, 42, at)
        central[r["pos"]] = bytes(cd)
        out += [bytes(head), stored]
        at += len(head) + len(stored)
    close = bytearray(data[layout["eocd"]:])
    listing = b"".join(central[k] for k in sorted(central))
    struct.pack_into("<II", close, 12, len(listing), at)
    return b"".join(out) + listing + bytes(close)


class CreatorLists:
    def __init__(self, root, game):
        self.root, self.game, self.items = root, game, []
        for pak, name in LISTS:
            path = game.tree.find(pak)
            entry = next((e for e in pak_entries(path) if e.name.lower() == name), None) if path else None
            if entry is None:
                raise ToolError("the character creator's list (%s in %s) wasn't found" % (name, pak))
            old = read_entry(entry)
            table, xml = bxml_decode(old)
            for g in GROUPS:
                if hair_group(xml, g) is None:
                    raise ToolError("the character creator's list in %s is built differently than expected" % pak)
            self.items.append((path, entry.name.lower(), old, table, xml))
        self.guard()

    def guard(self):
        """An old Graphics menu record holds the whole archive's hash; leave the archive alone then."""
        path = self.game.loose("Mods/GraphicsMenu/installed.json")
        st = json.loads(read_bytes(path).decode("utf-8-sig")) if path else None
        if st and int(st.get("ownershipSchema") or 0) < 2 and not st.get("restoredAt") and any(
                str(f.get("path", "")).replace("\\", "/").lower() == LISTS[0][0].lower() for f in st.get("files") or []):
            raise ToolError("the Graphics menu has an older record of the same archive; press Play once, then try again")

    def numbers(self, g):
        return {int(k.attr("id")) + 1 for it in self.items for k in hair_group(it[4], g).kids if k.name == "item"}

    def has(self, g, number):
        return all(any(k.attr("id") == str(number - 1) for k in hair_group(it[4], g).kids) for it in self.items)

    def put(self, code, number):
        for it in self.items:
            group = hair_group(it[4], code[:2])
            if any(k.attr("id") == str(number - 1) for k in group.kids):
                continue
            like = next((k for k in group.kids if k.attr("id") == str(int(code[2:]) - 1)), None)
            if like is None:
                raise ToolError("%s isn't in the character creator's list" % code)
            kids = [XNode(k.name, "Hair %d" % number if k.name == "desc" else k.value) for k in like.kids]
            at = len(group.kids)
            while at and group.kids[at - 1].name == "item" and int(group.kids[at - 1].attr("id")) >= number:
                at -= 1                                 # in order, whichever was added first
            group.kids.insert(at, XNode("item", attrs=[(k, str(number - 1) if k == "id" else v) for k, _, v, _ in like.attrs],
                                        kids=kids))

    def drop(self, g, number):
        for it in self.items:
            group = hair_group(it[4], g)
            group.kids = [k for k in group.kids if k.attr("id") != str(number - 1)]

    def commit(self):
        marks = {}
        for path, name, old, table, xml in self.items:
            new = bxml_encode(table, xml)
            raw = read_bytes(path)
            if new == old and tidy(raw):
                continue
            data = repacked(raw, {name: new})
            checks = [r for r in pak_layout(data)["records"] if r["name"].lower() == name]
            if len(checks) != 1 or member_variant(data, checks[0])[1] != new or not tidy(data):
                raise ToolError("the changed %s didn't read back; nothing was changed there" % path)
            write(path, data)
            _PAK_CACHE.pop(path, None)
            marks[os.path.relpath(path, os.path.join(self.root, "Client")).replace(os.sep, "/")] = sha(data)
        path = self.game.loose("Mods/Launcher/generated-files.json")        # the repack's own file check
        if marks and path:
            doc = json.loads(read_bytes(path).decode("utf-8-sig"))
            files = doc.get("files")
            if isinstance(files, dict):
                have = {k.replace("\\", "/").lower(): k for k in files}
                for rel, h in marks.items():
                    files[have.get(rel.lower(), rel)] = h
                write(path, json.dumps(doc, separators=(",", ":"), ensure_ascii=False).encode())


def extra_files(root, game, code, number):
    """{path: contents} of the extra style's own files; its textures are the old ones, which apply leaves in place."""
    g, out = code[:2], {}
    for end in ("_hair.cgf", "_hair_lod1.cgf", "_hair_lod2.cgf", "_hair.phy"):
        data = old_model(root, game, "%s/%s%s" % (FOLDERS[1] % g, code, end))
        if data is not None:
            out["%s/%s%03d%s" % (FOLDERS[1] % g, g, number, end)] = data
    if FOLDERS[1] % g + "/%s%03d_hair.cgf" % (g, number) not in out:
        raise ToolError("the repack has no model for " + code)
    for end in {k for k in out if k.endswith(".cgf")}:
        for t in texture_refs(out[end]):
            if not ENGINE_DEFAULT.match(t) and not game.copies(t) and not game.loose(t):
                raise ToolError("the old texture %s isn't there any more" % t)
    icon = game.get(ICON % (g, int(code[2:])))
    if icon is not None:
        out[ICON % (g, number)] = icon
    return out


def codes_of(words):
    out = []
    for w in words:
        m = re.match(r"^(lf|lm|df|dm)0*(\d{1,3})$", w.lower())
        if not m:
            fail("%r isn't a style like df054" % w)
        out.append(m.group(1) + "%03d" % int(m.group(2)))
    return out


def cmd_add_old(root, args):
    if game_running():
        fail("close the game and the launcher first")
    client = os.path.join(root, "Client")
    game, st = Game(client), extras(root)
    codes = list(dict.fromkeys(codes_of(args.styles) + sorted(st)))
    if not codes:
        fail("name a style, for example df054")
    lists, files, new = CreatorLists(root, game), {}, dict(st)
    for code in codes:
        g = code[:2]
        rec = new.get(code)
        if rec is None:
            taken = lists.numbers(g) | {r["number"] for c, r in new.items() if c[:2] == g}
            for folder in FOLDERS:
                taken |= set(game.hair_numbers(g, [folder % g]))
                d = game.tree.find(folder % g)
                taken |= {int(m.group(2)) for m in map(HAIR_FILE.match, os.listdir(d) if d else []) if m and m.group(1).lower() == g}
            number = next((n for n in range(127, 70, -1) if n not in taken), None)
            if number is None:
                raise ToolError("there is no free style number left for " + GROUPS[g])
            got = extra_files(root, game, code, number)
            rec = new[code] = {"number": number, "files": {"Client/" + game.tree.spelled(k): sha(v) for k, v in got.items()}}
            files.update({"Client/" + game.tree.spelled(k): v for k, v in got.items()})
        elif any(not os.path.isfile(os.path.join(root, f)) for f in rec["files"]):
            got = extra_files(root, game, code, rec["number"])
            rec["files"] = {"Client/" + game.tree.spelled(k): sha(v) for k, v in got.items()}
            files.update({"Client/" + game.tree.spelled(k): v for k, v in got.items()})
        lists.put(code, rec["number"])
    write(os.path.join(root, EXTRA), json.dumps(new, indent=1).encode())
    for f, data in files.items():
        write(os.path.join(root, f), data)
    lists.commit()
    for code in codes:
        print("The old %s is now the extra style %s%03d (%s)." % (code, code[:2], new[code]["number"], GROUPS[code[:2]]))


def cmd_drop_old(root, args):
    if game_running():
        fail("close the game and the launcher first")
    st, codes = extras(root), codes_of(args.styles)
    if not codes or any(c not in st for c in codes):
        fail("name one of the extra styles: " + (", ".join(sorted(st)) or "there are none"))
    lists = CreatorLists(root, Game(os.path.join(root, "Client")))
    for code in codes:
        lists.drop(code[:2], st[code]["number"])
    lists.commit()
    for code in codes:
        for f, h in st.pop(code)["files"].items():
            path = os.path.join(root, f)
            if os.path.isfile(path) and sha(read_bytes(path)) == h:
                os.unlink(path)
        print("The extra old version of %s is gone." % code)
    if st:
        write(os.path.join(root, EXTRA), json.dumps(st, indent=1).encode())
    else:
        os.unlink(os.path.join(root, EXTRA))
        try:
            os.rmdir(os.path.join(root, KEEP))
        except OSError:
            pass


def show_extras(root):
    st = extras(root)
    if not st:
        return
    lists = CreatorLists(root, Game(os.path.join(root, "Client")))
    for code, rec in sorted(st.items()):
        ok = lists.has(code[:2], rec["number"]) and all(os.path.isfile(os.path.join(root, f)) for f in rec["files"])
        print("old %s as extra style %s%03d: %s" % (code, code[:2], rec["number"], "in place" if ok else
                                                    "not complete; run add-old again"))


# ---- 7.7's versions as extra styles ---------------------------------------------------

def load_added(root):
    """{old style: {"number": n, "files": {path: hash}, "shared": [textures other styles may use too]}}"""
    p = os.path.join(root, ADDED)
    return json.loads(read_bytes(p)) if os.path.isfile(p) else {}


def save_added(root, st):
    if st:
        write(os.path.join(root, ADDED), json.dumps(st, indent=1, sort_keys=True).encode())
        return
    os.unlink(os.path.join(root, ADDED))
    try:
        os.rmdir(os.path.join(root, KEEP))
    except OSError:
        pass


def marked(icon):
    """The creator picture with a gold mark in its upper right corner. The picture fills 5/8 of the file."""
    dds = Dds(icon)
    if not dds.complete() or dds.kind not in ("32-bit", "DXT1", "DXT3", "DXT5"):
        return icon
    out, at, w, h = bytearray(icon), 128, dds.w, dds.h
    gold = {m: v for m, v in zip(dds.masks, (255, 196, 48))}
    pixel = bytearray(b"\xff" * 4)
    for m, v in gold.items():
        if m in (0xFF, 0xFF00, 0xFF0000, 0xFF000000):
            pixel[(m.bit_length() - 1) // 8] = v
    block = struct.pack("<HHI", 0xFE26, 0xFE26, 0)
    if dds.kind != "DXT1":
        block = (b"\xff\xff" + b"\0" * 6 if dds.kind == "DXT5" else b"\xff" * 8) + block
    for _ in range(dds.mips):
        x0, x1, y0, y1 = w * 31 // 64, w * 37 // 64, h * 3 // 64, h * 9 // 64
        if dds.kind == "32-bit":
            for y in range(y0, y1):
                out[at + 4 * (y * w + x0):at + 4 * (y * w + x1)] = bytes(pixel) * (x1 - x0)
        else:
            wide = max(1, (w + 3) // 4)
            for y in range(y0 // 4, y1 // 4):
                out[at + len(block) * (y * wide + x0 // 4):at + len(block) * (y * wide + x1 // 4)] = block * (x1 // 4 - x0 // 4)
        at, w, h = at + dds.level_size(w, h), max(1, w // 2), max(1, h // 2)
    return bytes(out)


def new_files(game, x, number):
    """{path: contents} of the extra style's own files."""
    g, out = x.code[:2], {}
    for name, data in x.new.items():
        out["%s/%s%03d%s" % (FOLDERS[1] % g, g, number, name[5:])] = data
    icon = game.get(ICON % (g, int(x.code[2:])))
    if icon is not None:
        out[ICON % (g, number)] = marked(icon)
    return out


def cmd_add_new(root, args):
    if game_running():
        fail("close the game and the launcher first")
    if load_state(root):
        fail("7.7's versions are in place of the old hairstyles now; run remove first, then add-new")
    args.new_bones = True
    source, client, st = find_source(args.source, root), os.path.join(root, "Client"), load_added(root)
    game, styles = look(root, args, source)
    lists, files, done, left = CreatorLists(root, game), {}, [], []
    used = {t for r in st.values() for t in r["shared"]}
    for x in styles:
        g, number = x.code[:2], int(x.code[2:]) + SHIFT
        if x.state != "replace":
            left.append("%s: %s" % (x.code, "; ".join(x.why) or x.state))
            continue
        own = {"Client/" + game.tree.spelled(k): v for k, v in new_files(game, x, number).items()}
        if x.code not in st:
            there = number in lists.numbers(g) or any(os.path.exists(os.path.join(root, f)) for f in own)
            if number > HIGHEST or there:
                left.append("%s: number %d %s" % (x.code, number, "is taken" if there else "is too high for the client"))
                continue
        shared = {}
        for t in {t for n, d in x.new.items() if n.endswith(".cgf") for t in texture_refs(d)}:
            f = "Client/" + game.tree.spelled(t)
            if t in x.textures:
                shared[f] = x.textures[t]
            elif f in used:
                shared[f] = None                        # there already, from an earlier add-new
        st[x.code] = {"number": number, "files": {f: sha(d) for f, d in own.items()}, "shared": sorted(shared)}
        files.update(own)
        files.update({f: d for f, d in shared.items() if d is not None})
        lists.put(x.code, number)
        done.append(x.code)
    need = sum(map(len, files.values()))
    if shutil.disk_usage(root).free < need * 1.2 + (64 << 20):
        fail("not enough free disk space (about %d MB needed)" % (need * 1.2 / (1 << 20) + 64))
    if done:
        save_added(root, st)
        for f, data in sorted(files.items()):
            path = os.path.join(root, f)
            if not os.path.isfile(path) or read_bytes(path) != data:
                write(path, data)
        lists.commit()
    print("Added %d hairstyles from 7.7 as extra styles (%d MB). The old ones didn't change." % (len(done), need >> 20))
    for c in done if len(done) <= 12 else done[:1]:
        print("  7.7's %s is %s%03d" % (c, c[:2], st[c]["number"]))
    if len(done) > 12:
        print("  and so on: always %d more" % SHIFT)
    for line in left:
        print("  left out: " + line)


def cmd_drop_new(root, args):
    if game_running():
        fail("close the game and the launcher first")
    st, pick = load_added(root), wanted(args.styles)
    codes = [c for c in sorted(st) if pick(c)]
    if not codes:
        fail("there is no such extra style from 7.7")
    lists = CreatorLists(root, Game(os.path.join(root, "Client")))
    for c in codes:
        lists.drop(c[:2], st[c]["number"])
    lists.commit()
    gone = [st.pop(c) for c in codes]
    still = {t for r in st.values() for t in r["shared"]}
    folders = set()
    for r in gone:
        for f in list(r["files"]) + [t for t in r["shared"] if t not in still]:
            path = os.path.join(root, f)
            if os.path.isfile(path):
                os.unlink(path)
                folders.add(os.path.dirname(path))
    for folder in folders:
        while folder.startswith(os.path.join(root, "Client") + os.sep):
            try:
                os.rmdir(folder)                        # only when it is empty
            except OSError:
                break
            folder = os.path.dirname(folder)
    save_added(root, st)
    print("Took out %d extra hairstyles from 7.7." % len(codes))


def show_added(root):
    st, lists = load_added(root), CreatorLists(root, Game(os.path.join(root, "Client")))
    bad = [c for c, r in sorted(st.items()) if not lists.has(c[:2], r["number"]) or not all(
        os.path.isfile(os.path.join(root, f)) for f in list(r["files"]) + r["shared"])]
    print("%d extra hairstyles from 7.7: %s" % (len(st), "not complete; run add-new again (%s)" % ", ".join(bad[:5] + ["..."] * (len(bad) > 5))
                                                if bad else "in place"))


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("command", choices=("compare", "add-new", "drop-new", "status", "apply", "remove", "add-old", "drop-old"))
    ap.add_argument("styles", nargs="*")
    ap.add_argument("--source")
    ap.add_argument("--repack")
    ap.add_argument("--out", default="hair-compare.html")
    ap.add_argument("--new-bones", action="store_true")
    ap.add_argument("--version", action="version", version=VERSION)
    args = ap.parse_args()
    root = find_repack(args.repack)
    try:
        {"compare": cmd_compare, "apply": cmd_apply, "status": cmd_status, "remove": cmd_remove,
         "add-old": cmd_add_old, "drop-old": cmd_drop_old,
         "add-new": cmd_add_new, "drop-new": cmd_drop_new}[args.command](root, args)
    except (PakError, ToolError, OSError, ValueError, struct.error) as e:
        fail(str(e))


if __name__ == "__main__":
    main()
