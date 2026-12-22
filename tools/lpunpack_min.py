#!/usr/bin/env python3
"""Minimal read-only unpacker for Android dynamic partitions (super.img, LP metadata v10.x).

Usage: lpunpack_min.py <super.bin> <out_dir> [--list]
Reads the primary metadata (slot 0) and writes each logical partition as <name>.img.
Never writes to the input file.
"""
import os
import struct
import sys

LP_GEOMETRY_MAGIC = 0x616C4467
LP_HEADER_MAGIC = 0x414C5030
LP_PARTITION_RESERVED_BYTES = 4096
LP_METADATA_GEOMETRY_SIZE = 4096
SECTOR = 512


def main():
    if len(sys.argv) < 3:
        sys.exit(__doc__)
    src, out = sys.argv[1], sys.argv[2]
    list_only = "--list" in sys.argv
    with open(src, "rb") as f:
        f.seek(LP_PARTITION_RESERVED_BYTES)
        geo = f.read(52)
        magic, struct_size = struct.unpack_from("<II", geo, 0)
        if magic != LP_GEOMETRY_MAGIC:
            sys.exit(f"bad geometry magic {magic:#x}")
        metadata_max_size, metadata_slot_count, logical_block_size = struct.unpack_from("<III", geo, 40)
        meta_off = LP_PARTITION_RESERVED_BYTES + 2 * LP_METADATA_GEOMETRY_SIZE  # primary, slot 0
        f.seek(meta_off)
        hdr = f.read(256)
        (hmagic, major, minor, header_size) = struct.unpack_from("<IHHI", hdr, 0)
        if hmagic != LP_HEADER_MAGIC:
            sys.exit(f"bad header magic {hmagic:#x}")
        # tables descriptor: offset, num_entries, entry_size  (after checksums)
        # layout: magic(4) major(2) minor(2) header_size(4) header_checksum(32) tables_size(4) tables_checksum(32)
        base = 4 + 2 + 2 + 4 + 32 + 4 + 32
        descs = [struct.unpack_from("<III", hdr, base + i * 12) for i in range(4)]
        f.seek(meta_off + header_size)
        tables_size = struct.unpack_from("<I", hdr, 44)[0]
        tables = f.read(tables_size)

        def entries(idx):
            off, n, size = descs[idx]
            return [tables[off + i * size: off + (i + 1) * size] for i in range(n)]

        parts = entries(0)
        extents = entries(1)
        groups = entries(2)
        group_names = [g[:36].rstrip(b"\0").decode() for g in groups]
        print(f"LP metadata v{major}.{minor}, block {logical_block_size}, {len(parts)} partitions")
        os.makedirs(out, exist_ok=True)
        for p in parts:
            name = p[:36].rstrip(b"\0").decode()
            attrs, first_ext, num_ext, group = struct.unpack_from("<IIII", p, 36)
            exts = [struct.unpack_from("<QIQI", extents[first_ext + i], 0) for i in range(num_ext)]
            size = sum(e[0] for e in exts) * SECTOR
            print(f"  {name:24s} {size/1048576:9.1f} MiB  group={group_names[group]}  extents={num_ext}")
            if list_only or size == 0:
                continue
            with open(os.path.join(out, name + ".img"), "wb") as o:
                for num_sectors, target_type, target_data, _src in exts:
                    length = num_sectors * SECTOR
                    if target_type == 0:
                        f.seek(target_data * SECTOR)
                        remaining = length
                        while remaining:
                            chunk = f.read(min(remaining, 16 << 20))
                            if not chunk:
                                sys.exit("short read")
                            o.write(chunk)
                            remaining -= len(chunk)
                    else:
                        o.write(b"\0" * length)


if __name__ == "__main__":
    main()
