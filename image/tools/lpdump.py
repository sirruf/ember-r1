"""Read-only dump of an Android super image's LP metadata (liblp format v10).

python3 lpdump.py super.bin            → partitions, groups, extents
python3 lpdump.py super.bin NAME OUT   → copy one logical partition out (linear extents only)
"""
import struct
import sys

SECTOR = 512
GEOMETRY_MAGIC = 0x616C4467
HEADER_MAGIC = 0x414C5030


def read_metadata(f):
    f.seek(4096)
    magic, struct_size = struct.unpack_from("<II", f.read(8))
    assert magic == GEOMETRY_MAGIC, hex(magic)
    f.seek(4096)
    g = f.read(struct_size)
    _, _, _checksum, max_size, slot_count, block_size = struct.unpack_from("<II32sIII", g)
    f.seek(4096 + 4096 * 2)  # primary metadata, slot 0
    h = f.read(256)
    magic, major, minor, header_size = struct.unpack_from("<IHHI", h)
    assert magic == HEADER_MAGIC, hex(magic)
    off = 4 + 2 + 2 + 4 + 32 + 4 + 32
    tables = []
    for _ in range(4):
        tables.append(struct.unpack_from("<III", h, off)); off += 12
    f.seek(4096 + 4096 * 2 + header_size)
    blob = f.read(tables[-1][0] + tables[-1][1] * tables[-1][2])
    def rows(i):
        o, n, sz = tables[i]
        return [blob[o + k * sz: o + (k + 1) * sz] for k in range(n)]
    parts = [dict(name=r[:36].split(b"\0")[0].decode(), attrs=struct.unpack_from("<I", r, 36)[0],
                  first=struct.unpack_from("<I", r, 40)[0], n=struct.unpack_from("<I", r, 44)[0],
                  group=struct.unpack_from("<I", r, 48)[0]) for r in rows(0)]
    extents = [struct.unpack_from("<QIQI", r) for r in rows(1)]  # sectors, target_type, target_data, source
    groups = [r[:36].split(b"\0")[0].decode() for r in rows(2)]
    return dict(version=f"{major}.{minor}", slots=slot_count, block=block_size, parts=parts, extents=extents, groups=groups)


def main():
    path = sys.argv[1]
    with open(path, "rb") as f:
        md = read_metadata(f)
        if len(sys.argv) == 2:
            print(f"lp {md['version']} slots={md['slots']} block={md['block']} groups={md['groups']}")
            for p in md["parts"]:
                ex = md["extents"][p["first"]:p["first"] + p["n"]]
                size = sum(e[0] for e in ex) * SECTOR
                first = ex[0][2] * SECTOR if ex else 0
                print(f"{p['name']:<24} {size/1048576:9.1f} MB  group={md['groups'][p['group']]:<22} extents={len(ex)} at={first}")
            return
        name, out = sys.argv[2], sys.argv[3]
        p = next(p for p in md["parts"] if p["name"] == name)
        with open(out, "wb") as o:
            for sectors, ttype, data, _src in md["extents"][p["first"]:p["first"] + p["n"]]:
                assert ttype == 0, "only linear extents"
                f.seek(data * SECTOR)
                left = sectors * SECTOR
                while left:
                    chunk = f.read(min(left, 8 << 20)); o.write(chunk); left -= len(chunk)
        print("wrote", out)


if __name__ == "__main__":
    main()
