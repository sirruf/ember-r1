#!/usr/bin/env python3
"""Extract one logical partition from a raw dump of the `super` partition.

Reads the liblp metadata (slot 0, primary copy) and concatenates the
partition's linear extents. Usage:

    lp_extract.py super.bin vendor_a out/vendor.img
    lp_extract.py super.bin --list
"""
import struct
import sys

SECTOR = 512
GEOMETRY_MAGIC = 0x616C4467
HEADER_MAGIC = 0x414C5030
TARGET_LINEAR = 0


def read_metadata(f):
    f.seek(4096)
    geo = f.read(4096)
    if struct.unpack_from('<I', geo, 0)[0] != GEOMETRY_MAGIC:
        raise SystemExit('not a super image: geometry magic missing')
    meta_max = struct.unpack_from('<I', geo, 40)[0]
    f.seek(4096 * 3)  # reserved 4K + primary geometry + backup geometry
    h = f.read(meta_max)
    magic, _major, _minor, hsize = struct.unpack_from('<IHHI', h, 0)
    if magic != HEADER_MAGIC:
        raise SystemExit('metadata header magic missing')
    # header: magic, major, minor, header_size, header_checksum[32],
    #         tables_size, tables_checksum[32], then 4 table descriptors
    descs = [struct.unpack_from('<III', h, 80 + 12 * i) for i in range(4)]
    t = h[hsize:]
    (po, pn, ps), (eo, en, es) = descs[0], descs[1]
    parts = {}
    for i in range(pn):
        e = t[po + i * ps: po + (i + 1) * ps]
        name = e[:36].split(b'\0')[0].decode()
        _attrs, first, count, _group = struct.unpack_from('<IIII', e, 36)
        parts[name] = (first, count)
    extents = []
    for i in range(en):
        e = t[eo + i * es: eo + (i + 1) * es]
        num, ttype, tdata, _src = struct.unpack_from('<QIQI', e, 0)
        extents.append((num, ttype, tdata))
    return parts, extents


def main():
    if len(sys.argv) == 3 and sys.argv[2] == '--list':
        with open(sys.argv[1], 'rb') as f:
            parts, ext = read_metadata(f)
        for name, (first, count) in parts.items():
            size = sum(ext[first + i][0] for i in range(count)) * SECTOR
            print(f'{name} {size}')
        return
    if len(sys.argv) != 4:
        raise SystemExit(__doc__)
    src, name, out = sys.argv[1:]
    with open(src, 'rb') as f:
        parts, ext = read_metadata(f)
        if name not in parts:
            raise SystemExit(f'no partition {name}; have {", ".join(parts)}')
        first, count = parts[name]
        with open(out, 'wb') as o:
            for num, ttype, tdata in ext[first:first + count]:
                if ttype != TARGET_LINEAR:
                    raise SystemExit(f'extent type {ttype} not supported')
                f.seek(tdata * SECTOR)
                left = num * SECTOR
                while left:
                    chunk = f.read(min(left, 8 << 20))
                    if not chunk:
                        raise SystemExit('super dump is truncated')
                    o.write(chunk)
                    left -= len(chunk)
    print(f'{name}: {sum(e[0] for e in ext[first:first + count]) * SECTOR} bytes -> {out}')


if __name__ == '__main__':
    main()
