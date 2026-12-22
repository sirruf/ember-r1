"""Prints the hex DER of the first signer certificate of an APK signed with scheme v2/v3 (APK Signing Block).

mac_permissions.xml matches apps by that exact certificate. Usage: python3 apk_cert.py app.apk
"""
import struct
import sys

V2, V3 = 0x7109871A, 0xF05368C0


def blocks(apk: bytes) -> dict:
    eocd = apk.rfind(b"PK\x05\x06")
    cd_off = struct.unpack_from("<I", apk, eocd + 16)[0]
    assert apk[cd_off - 16:cd_off] == b"APK Sig Block 42", "no APK Signing Block"
    size = struct.unpack_from("<Q", apk, cd_off - 24)[0]
    start = cd_off - size - 8
    pos, end, out = start + 8, cd_off - 24, {}
    while pos < end:
        ln, bid = struct.unpack_from("<QI", apk, pos)
        out[bid] = apk[pos + 12:pos + 8 + ln]
        pos += 8 + ln
    return out


def lp(buf: bytes, pos: int) -> tuple[bytes, int]:
    n = struct.unpack_from("<I", buf, pos)[0]
    return buf[pos + 4:pos + 4 + n], pos + 4 + n


def first_cert(block: bytes) -> bytes:
    signers, _ = lp(block, 0)
    signer, _ = lp(signers, 0)
    signed, _ = lp(signer, 0)
    _digests, p = lp(signed, 0)
    certs, _ = lp(signed, p)
    cert, _ = lp(certs, 0)
    return cert


apk = open(sys.argv[1], "rb").read()
b = blocks(apk)
block = b.get(V3) or b.get(V2)
assert block, "no v2/v3 signature"
print(first_cert(block).hex())
