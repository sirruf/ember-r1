"""Request signing (protocol r1-v2; body encryption is in crypto.py).

The device holds an EC P-256 key in Android Keystore (never exported). Every request carries:

    X-R1-Device: <device id from pairing>
    X-R1-Time:   <unix seconds>
    X-R1-Nonce:  <16+ random bytes, base64url>
    X-R1-Eph:    one-time P-256 public key (SPKI, base64url) for the body encryption
    X-R1-Sig:    base64url(DER ECDSA-SHA256 over the string below)

    r1-v2\n<METHOD>\n<path with query>\n<time>\n<nonce>\n<eph>\n<sha256 hex of the (encrypted) body>

The server accepts it only if the device is paired, not revoked and not expired, the time is within
60 s, the nonce is new and the signature verifies. This works through Cloudflare, which ends TLS at
its edge: Cloudflare cannot forge a request, and with the body encryption it reads only ciphertext.
"""
from __future__ import annotations

import base64
import hashlib
from dataclasses import dataclass

from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

from .store import Device, Store

MAX_SKEW = 60


def b64u_decode(s: str) -> bytes:
    return base64.urlsafe_b64decode(s + "=" * (-len(s) % 4))


def b64u(b: bytes) -> str:
    return base64.urlsafe_b64encode(b).rstrip(b"=").decode()


def signing_string(method: str, path: str, ts: str, nonce: str, eph: str, body: bytes) -> bytes:
    return f"r1-v2\n{method.upper()}\n{path}\n{ts}\n{nonce}\n{eph}\n{hashlib.sha256(body).hexdigest()}".encode()


def load_public_key(spki_der: bytes) -> ec.EllipticCurvePublicKey:
    key = serialization.load_der_public_key(spki_der)
    if not isinstance(key, ec.EllipticCurvePublicKey) or key.curve.name != "secp256r1":
        raise ValueError("expected an EC P-256 public key")
    return key


@dataclass
class AuthError(Exception):
    status: int
    code: str


def verify(store: Store, headers, method: str, path: str, body: bytes, now: int) -> Device:
    dev_id = headers.get("x-r1-device")
    ts = headers.get("x-r1-time")
    nonce = headers.get("x-r1-nonce")
    sig = headers.get("x-r1-sig")
    eph = headers.get("x-r1-eph")
    if not (dev_id and ts and nonce and sig and eph):
        raise AuthError(401, "unsigned")
    dev = store.device(dev_id)
    if dev is None:
        raise AuthError(401, "unknown_device")
    if dev.revoked_at is not None:
        raise AuthError(403, "revoked")
    if dev.expires_at < now:
        raise AuthError(403, "expired")
    try:
        t = int(ts)
    except ValueError:
        raise AuthError(401, "bad_time")
    if abs(now - t) > MAX_SKEW:
        raise AuthError(401, "clock_skew")
    if len(nonce) < 16 or len(nonce) > 64:
        raise AuthError(401, "bad_nonce")
    try:
        load_public_key(dev.public_key).verify(
            b64u_decode(sig), signing_string(method, path, ts, nonce, eph, body), ec.ECDSA(hashes.SHA256())
        )
    except (InvalidSignature, ValueError):
        raise AuthError(401, "bad_signature")
    # Only after the signature: an attacker cannot burn the device's nonces.
    if not store.use_nonce(dev.id, nonce, now):
        raise AuthError(401, "replay")
    store.touch(dev.id, now)
    return dev
