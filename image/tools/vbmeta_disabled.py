#!/usr/bin/env python3
"""An empty vbmeta image with verification and verity off (AVB flags 3), as Google's GSI instructions flash it.

    python3 vbmeta_disabled.py <out.img>

No descriptors and no signature: with an unlocked bootloader the R1 then boots any system, vendor and boot
without checking them (the «Orange State» screen). Made here, so installing EMBER 0.2 needs no dump of the device.
The header layout is libavb's AvbVBMetaImageHeader (avb_vbmeta_image.h), 256 bytes, big-endian.
"""
import struct
import sys

FLAGS = 1 | 2  # AVB_VBMETA_IMAGE_FLAGS_HASHTREE_DISABLED | AVB_VBMETA_IMAGE_FLAGS_VERIFICATION_DISABLED


def image() -> bytes:
    h = b"AVB0" + struct.pack(">II", 1, 0)          # magic, required libavb version 1.0
    h += struct.pack(">QQ", 0, 0)                   # authentication and auxiliary block sizes
    h += struct.pack(">I", 0)                       # algorithm: NONE
    h += struct.pack(">11Q", *([0] * 11))           # hash, signature, public key (+metadata), descriptors, rollback index
    h += struct.pack(">II", FLAGS, 0)               # flags, rollback index location
    h += b"EMBER vbmeta_disabled".ljust(48, b"\0")  # release string
    h += bytes(80)                                  # reserved
    assert len(h) == 256
    return h.ljust(4096, b"\0")


if __name__ == "__main__":
    with open(sys.argv[1], "wb") as f:
        f.write(image())
