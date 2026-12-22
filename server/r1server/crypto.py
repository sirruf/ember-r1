"""Body encryption on top of TLS (protocol r1-v2), so that Cloudflare sees only ciphertext.

Server: a static P-256 key in /data/server_ec.pem, created on first start. Its public key goes to the
device at pairing; the QR carries its fingerprint `k`, so a scanned pairing cannot be given another key.

Per request the device makes a one-time P-256 key (X-R1-Eph, SubjectPublicKeyInfo, base64url; the
signature covers it) and derives:

    shared   = ECDH(eph, server)
    okm      = HKDF-SHA256(shared, salt = nonce, info = "r1-v2 " + device_id, 64 bytes)
    k_req    = okm[:32]    k_resp = okm[32:]

Bodies are {"iv": b64u(12 bytes), "c": b64u(AES-256-GCM ciphertext+tag)} with
AAD "r1-v2 req\n<METHOD>\n<path>" for requests and "r1-v2 resp\n<path>" for responses.
Error replies (401/403/…) stay plain: they carry only a code.
"""
from __future__ import annotations

import hashlib
import json
import os
from pathlib import Path

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.hkdf import HKDF

from .auth import b64u, b64u_decode, load_public_key


class ServerKey:
    def __init__(self, private: ec.EllipticCurvePrivateKey):
        self.private = private
        self.spki = private.public_key().public_bytes(
            serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)
        self.key_id = fingerprint(self.spki)

    @classmethod
    def load_or_create(cls, path: Path) -> "ServerKey":
        if path.exists():
            return cls(serialization.load_pem_private_key(path.read_bytes(), None))
        key = ec.generate_private_key(ec.SECP256R1())
        pem = key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                                serialization.NoEncryption())
        try:
            fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        except FileExistsError:  # created a moment ago by the other process (server / cli)
            return cls(serialization.load_pem_private_key(path.read_bytes(), None))
        with os.fdopen(fd, "wb") as f:
            f.write(pem)
        return cls(key)


def fingerprint(spki: bytes) -> str:
    """Short pin of a public key: base64url of the first 16 bytes of SHA-256."""
    return b64u(hashlib.sha256(spki).digest()[:16])


def derive(shared: bytes, nonce: str, device_id: str) -> tuple[bytes, bytes]:
    okm = HKDF(hashes.SHA256(), 64, nonce.encode(), f"r1-v2 {device_id}".encode()).derive(shared)
    return okm[:32], okm[32:]


def server_keys(server: ServerKey, eph_spki_b64: str, nonce: str, device_id: str) -> tuple[bytes, bytes]:
    eph = load_public_key(b64u_decode(eph_spki_b64))
    return derive(server.private.exchange(ec.ECDH(), eph), nonce, device_id)


def req_aad(method: str, path: str) -> bytes:
    return f"r1-v2 req\n{method.upper()}\n{path}".encode()


def resp_aad(path: str) -> bytes:
    return f"r1-v2 resp\n{path}".encode()


def seal(key: bytes, plaintext: bytes, aad: bytes, iv: bytes | None = None) -> bytes:
    iv = iv or os.urandom(12)
    c = AESGCM(key).encrypt(iv, plaintext, aad)
    return json.dumps({"iv": b64u(iv), "c": b64u(c)}, separators=(",", ":")).encode()


def open_(key: bytes, envelope: bytes, aad: bytes) -> bytes:
    env = json.loads(envelope)
    return AESGCM(key).decrypt(b64u_decode(env["iv"]), b64u_decode(env["c"]), aad)


# ---- keys of the AI providers (owner.py, ai.py) ----

def open_from_page(server: ServerKey, box: dict, provider: str) -> str:
    """An API key the owner's page encrypted for this server in the browser (WebCrypto): a one-time P-256 key, HKDF, AES-GCM."""
    eph = load_public_key(b64u_decode(box["eph"]))
    key = HKDF(hashes.SHA256(), 32, b64u_decode(box["salt"]), b"r1-web key").derive(server.private.exchange(ec.ECDH(), eph))
    return AESGCM(key).decrypt(b64u_decode(box["iv"]), b64u_decode(box["c"]), f"r1-web key\n{provider}".encode()).decode()


def rest_key(server: ServerKey) -> bytes:
    """What the providers' keys are encrypted with on the disk: made from the server's own key, so their file alone opens nothing."""
    raw = server.private.private_numbers().private_value.to_bytes(32, "big")
    return HKDF(hashes.SHA256(), 32, None, b"r1-server ai keys").derive(raw)
