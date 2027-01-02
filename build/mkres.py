#!/usr/bin/env python3
"""Encode binary AndroidManifest.xml and resources.arsc (no aapt2 needed)."""
import struct, sys

ANDROID_NS = "http://schemas.android.com/apk/res/android"
ATTR = {  # android.R.attr ids
    "theme": 0x01010000, "label": 0x01010001, "icon": 0x01010002, "name": 0x01010003,
    "exported": 0x01010010, "launchMode": 0x0101001d, "screenOrientation": 0x0101001e,
    "configChanges": 0x0101001f, "minSdkVersion": 0x0101020c, "versionCode": 0x0101021b,
    "versionName": 0x0101021c, "windowSoftInputMode": 0x0101022b, "targetSdkVersion": 0x01010270,
    "allowBackup": 0x01010280, "required": 0x0101028e, "hardwareAccelerated": 0x010102d3,
    "largeHeap": 0x0101035a, "resizeableActivity": 0x010104f6,
}
T_REF, T_STR, T_DEC, T_HEX, T_BOOL = 0x01, 0x03, 0x10, 0x11, 0x12


def utf16_pool(strings):
    offs, data = [], b""
    for s in strings:
        offs.append(len(data))
        u = s.encode("utf-16-le")
        data += struct.pack("<H", len(u) // 2) + u + b"\0\0"
    while len(data) % 4:
        data += b"\0"
    hdr_size = 28
    start = hdr_size + 4 * len(strings)
    size = start + len(data)
    out = struct.pack("<HHIIIIII", 0x0001, hdr_size, size, len(strings), 0, 0, start, 0)
    out += b"".join(struct.pack("<I", o) for o in offs) + data
    return out


def utf8_pool(strings):
    offs, data = [], b""
    for s in strings:
        offs.append(len(data))
        b = s.encode("utf-8")
        assert len(s) < 128 and len(b) < 128
        data += bytes([len(s), len(b)]) + b + b"\0"
    while len(data) % 4:
        data += b"\0"
    hdr_size = 28
    start = hdr_size + 4 * len(strings)
    size = start + len(data)
    out = struct.pack("<HHIIIIII", 0x0001, hdr_size, size, len(strings), 0, 0x100, start, 0)
    out += b"".join(struct.pack("<I", o) for o in offs) + data
    return out


class El:
    def __init__(self, tag, attrs=(), kids=()):
        self.tag, self.attrs, self.kids = tag, list(attrs), list(kids)


def A(name, typ, val):  # android: attribute
    return (ANDROID_NS, name, typ, val)


def P(name, val):  # plain attribute (string)
    return (None, name, T_STR, val)


def encode_manifest(root):
    # collect strings: resource-mapped attribute names first
    used = []

    def walk(e):
        for ns, n, t, v in e.attrs:
            if ns and n not in used:
                used.append(n)
        for k in e.kids:
            walk(k)
    walk(root)
    used.sort(key=lambda n: ATTR[n])
    strings = list(used)
    resmap = [ATTR[n] for n in used]

    def sid(s):
        if s not in strings[len(used):]:
            strings.append(s)
            return len(strings) - 1
        return strings.index(s, len(used))

    def attr_name_id(ns, n):
        return strings.index(n) if ns else sid(n)

    i_android, i_ns = sid("android"), sid(ANDROID_NS)
    body = b""
    line = [1]

    def emit(e):
        nonlocal body
        attrs = sorted(e.attrs, key=lambda a: (0, ATTR[a[1]]) if a[0] else (1, a[1]))
        ab = b""
        for ns, n, t, v in attrs:
            nsid = i_ns if ns else 0xFFFFFFFF
            nid = attr_name_id(ns, n)
            if t == T_STR:
                raw = sid(v)
                data = raw
            else:
                raw = 0xFFFFFFFF
                data = (0xFFFFFFFF if v else 0) if t == T_BOOL else v & 0xFFFFFFFF
            ab += struct.pack("<IIIHBBI", nsid, nid, raw, 8, 0, t, data)
        tagid = sid(e.tag)
        size = 16 + 20 + len(ab)
        body += struct.pack("<HHIII", 0x0102, 16, size, line[0], 0xFFFFFFFF)
        body += struct.pack("<IIHHHHHH", 0xFFFFFFFF, tagid, 20, 20, len(attrs), 0, 0, 0) + ab
        line[0] += 1
        for k in e.kids:
            emit(k)
        body += struct.pack("<HHIII", 0x0103, 16, 24, line[0], 0xFFFFFFFF)
        body += struct.pack("<II", 0xFFFFFFFF, tagid)

    emit(root)
    ns_start = struct.pack("<HHIIIII", 0x0100, 16, 24, 1, 0xFFFFFFFF, i_android, i_ns)
    ns_end = struct.pack("<HHIIIII", 0x0101, 16, 24, line[0], 0xFFFFFFFF, i_android, i_ns)
    pool = utf16_pool(strings)
    rm = struct.pack("<HHI", 0x0180, 8, 8 + 4 * len(resmap)) + b"".join(struct.pack("<I", r) for r in resmap)
    payload = pool + rm + ns_start + body + ns_end
    return struct.pack("<HHI", 0x0003, 8, 8 + len(payload)) + payload


def encode_arsc(package, files):
    """files: list of (type, name, path, density). One entry per distinct (type,name); returns bytes + id map."""
    gpool = utf8_pool([f[2] for f in files])
    types = []
    for f in files:
        if f[0] not in types:
            types.append(f[0])
    keys = []
    for f in files:
        if f[1] not in keys:
            keys.append(f[1])
    tpool = utf8_pool(types)
    kpool = utf8_pool(keys)
    ids = {}
    chunks = b""
    for ti, t in enumerate(types):
        names = []
        for f in files:
            if f[0] == t and f[1] not in names:
                names.append(f[1])
        for ei, n in enumerate(names):
            ids[(t, n)] = 0x7F000000 | ((ti + 1) << 16) | ei
        densities = sorted(set(f[3] for f in files if f[0] == t))
        flags = 0x0100 if len(densities) > 1 else 0  # CONFIG_DENSITY
        chunks += struct.pack("<HHIBBHI", 0x0202, 16, 16 + 4 * len(names), ti + 1, 0, 0, len(names))
        chunks += b"".join(struct.pack("<I", flags) for _ in names)
        for d in densities:
            cfg = bytearray(64)
            struct.pack_into("<I", cfg, 0, 64)
            struct.pack_into("<H", cfg, 14, d)
            offs, ent = [], b""
            for n in names:
                m = [i for i, f in enumerate(files) if f[0] == t and f[1] == n and f[3] == d]
                if not m:
                    offs.append(0xFFFFFFFF)
                    continue
                offs.append(len(ent))
                ent += struct.pack("<HHI", 8, 0, keys.index(n)) + struct.pack("<HBBI", 8, 0, T_STR, m[0])
            hsize = 20 + 64
            estart = hsize + 4 * len(names)
            chunks += struct.pack("<HHIBBHII", 0x0201, hsize, estart + len(ent), ti + 1, 0, 0, len(names), estart)
            chunks += bytes(cfg) + b"".join(struct.pack("<I", o) for o in offs) + ent
    name16 = package.encode("utf-16-le")
    name16 = name16 + b"\0" * (256 - len(name16))
    phs = 288
    pk = struct.pack("<HHII", 0x0200, phs, phs + len(tpool) + len(kpool) + len(chunks), 0x7F) + name16
    pk += struct.pack("<IIIII", phs, len(types), phs + len(tpool), len(keys), 0)
    pk += tpool + kpool + chunks
    out = struct.pack("<HHII", 0x0002, 12, 12 + len(gpool) + len(pk), 1) + gpool + pk
    return out, ids


if __name__ == "__main__":
    outdir, pkg, vcode, vname = sys.argv[1], sys.argv[2], int(sys.argv[3]), sys.argv[4]
    files = [("mipmap", "ic_launcher", "res/mipmap-xxxhdpi-v4/ic_launcher.png", 640),
             ("mipmap", "ic_launcher", "res/mipmap-xhdpi-v4/ic_launcher.png", 320)]
    arsc, ids = encode_arsc(pkg, files)
    icon = ids[("mipmap", "ic_launcher")]
    CC = 0x20 | 0x80 | 0x100 | 0x200 | 0x400 | 0x800 | 0x1000 | 0x10 | 0x40
    perms = ["android.permission.CAMERA", "android.permission.RECORD_AUDIO"]
    man = El("manifest", [A("versionCode", T_DEC, vcode), A("versionName", T_STR, vname), P("package", pkg)], [
        El("uses-sdk", [A("minSdkVersion", T_DEC, 29), A("targetSdkVersion", T_DEC, 34)]),
        *[El("uses-permission", [A("name", T_STR, p)]) for p in perms],
        El("uses-feature", [A("name", T_STR, "android.hardware.camera.any"), A("required", T_BOOL, True)]),
        El("application", [A("label", T_STR, "UltraZoom SR"), A("icon", T_REF, icon), A("largeHeap", T_BOOL, True),
                           A("hardwareAccelerated", T_BOOL, True), A("allowBackup", T_BOOL, False),
                           A("theme", T_REF, 0x0103022E)], [
            El("activity", [A("name", T_STR, pkg + ".MainActivity"), A("exported", T_BOOL, True),
                            A("screenOrientation", T_DEC, 1), A("configChanges", T_HEX, CC),
                            A("launchMode", T_DEC, 1), A("resizeableActivity", T_BOOL, False)], [
                El("intent-filter", [], [
                    El("action", [A("name", T_STR, "android.intent.action.MAIN")]),
                    El("category", [A("name", T_STR, "android.intent.category.LAUNCHER")])])]),
            El("activity", [A("name", T_STR, pkg + ".LabActivity"), A("exported", T_BOOL, False),
                            A("screenOrientation", T_DEC, 1), A("configChanges", T_HEX, CC),
                            A("resizeableActivity", T_BOOL, False)]),
            El("activity", [A("name", T_STR, pkg + ".PanoActivity"), A("exported", T_BOOL, False),
                            A("screenOrientation", T_DEC, 1), A("configChanges", T_HEX, CC),
                            A("resizeableActivity", T_BOOL, False)]),
            El("activity", [A("name", T_STR, pkg + ".LongExpTestActivity"), A("exported", T_BOOL, False),
                            A("screenOrientation", T_DEC, 1), A("configChanges", T_HEX, CC),
                            A("resizeableActivity", T_BOOL, False)]),
            El("activity", [A("name", T_STR, pkg + ".SnapActivity"), A("exported", T_BOOL, False),
                            A("screenOrientation", T_DEC, 1), A("configChanges", T_HEX, CC),
                            A("resizeableActivity", T_BOOL, False)]),
            El("activity", [A("name", T_STR, pkg + ".Capture3DActivity"), A("exported", T_BOOL, False),
                            A("screenOrientation", T_DEC, 1), A("configChanges", T_HEX, CC),
                            A("resizeableActivity", T_BOOL, False)]),
            El("activity", [A("name", T_STR, pkg + ".Scan3DActivity"), A("exported", T_BOOL, False),
                            A("screenOrientation", T_DEC, 1), A("configChanges", T_HEX, CC),
                            A("resizeableActivity", T_BOOL, False)]),
            El("activity", [A("name", T_STR, pkg + ".SpectroActivity"), A("exported", T_BOOL, False),
                            A("screenOrientation", T_DEC, 1), A("configChanges", T_HEX, CC),
                            A("resizeableActivity", T_BOOL, False)]),
            El("activity", [A("name", T_STR, pkg + ".StackActivity"), A("exported", T_BOOL, False),
                            A("screenOrientation", T_DEC, 1), A("configChanges", T_HEX, CC),
                            A("resizeableActivity", T_BOOL, False)]),
        ]),
    ])
    open(outdir + "/AndroidManifest.xml", "wb").write(encode_manifest(man))
    open(outdir + "/resources.arsc", "wb").write(arsc)
    print("manifest+arsc ok, icon id %#x" % icon)
