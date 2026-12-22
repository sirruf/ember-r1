import json
import os
import secrets

import pytest
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from fastapi.testclient import TestClient

from r1server import crypto
from r1server.auth import b64u, b64u_decode, signing_string
from r1server.main import create_app
from r1server.speech import FakeAsr
from r1server.store import Store

NOW = 1_800_000_000


class Device:
    """Plays the R1: holds a P-256 key, signs and encrypts requests like the launcher."""

    def __init__(self):
        self.key = ec.generate_private_key(ec.SECP256R1())
        self.id = None
        self.server_spki = None

    def spki(self) -> str:
        return b64u(self.key.public_key().public_bytes(
            serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo))

    def prepare(self, method, path, payload=None, ts=NOW, nonce=None):
        """-> (headers, body bytes, k_resp)"""
        nonce = nonce or b64u(secrets.token_bytes(18))
        eph = ec.generate_private_key(ec.SECP256R1())
        eph_b64 = b64u(eph.public_key().public_bytes(
            serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo))
        server_pub = serialization.load_der_public_key(self.server_spki)
        k_req, k_resp = crypto.derive(eph.exchange(ec.ECDH(), server_pub), nonce, self.id)
        body = b""
        if payload is not None:
            body = crypto.seal(k_req, json.dumps(payload).encode(), crypto.req_aad(method, path))
        sig = self.key.sign(signing_string(method, path, str(ts), nonce, eph_b64, body), ec.ECDSA(hashes.SHA256()))
        h = {"X-R1-Device": self.id, "X-R1-Time": str(ts), "X-R1-Nonce": nonce, "X-R1-Eph": eph_b64,
             "X-R1-Sig": b64u(sig)}
        if body:
            h["Content-Type"] = "application/json"
        return h, body, k_resp

    def headers(self, method, path, body=b"", ts=NOW, nonce=None):
        h, _, _ = self.prepare(method, path, None, ts, nonce)
        return h


@pytest.fixture
def env(tmp_path):
    clock = {"t": NOW}
    store = Store(tmp_path / "r1.sqlite")
    app = create_app(store=store, data_dir=str(tmp_path), clock=lambda: clock["t"], asr=FakeAsr())
    return TestClient(app), store, clock, tmp_path


def paired(client, store):
    dev = Device()
    code = store.new_pair_code("R1 test", now=NOW)
    r = client.post("/v1/pair", json={"code": code.lower(), "public_key": dev.spki(), "name": "R1"})
    assert r.status_code == 201, r.text
    dev.id = r.json()["device_id"]
    dev.server_spki = b64u_decode(r.json()["server_key"])
    assert crypto.fingerprint(dev.server_spki) == r.json()["server_key_id"]
    return dev


class Reply:
    """Decrypted reply; errors (plain JSON) pass through."""

    def __init__(self, r, k_resp, path):
        self.status_code = r.status_code
        self.raw = r
        if r.headers.get("x-r1-enc") == "r1-v2":
            self._json = json.loads(crypto.open_(k_resp, r.content, crypto.resp_aad(path)))
        else:
            self._json = r.json()

    def json(self):
        return self._json


def call(client, dev, method, path, payload=None, **kw):
    h, body, k_resp = dev.prepare(method, path, payload, **kw)
    return Reply(client.request(method, path, content=body, headers=h), k_resp, path)


def test_pairing_code_works_once(env):
    client, store, *_ = env
    dev = Device()
    code = store.new_pair_code("R1", now=NOW)
    assert client.post("/v1/pair", json={"code": code, "public_key": dev.spki()}).status_code == 201
    other = Device()
    assert client.post("/v1/pair", json={"code": code, "public_key": other.spki()}).status_code == 403


def test_pairing_code_expires(env):
    client, store, *_ = env
    code = store.new_pair_code("R1", now=NOW - 11 * 60)
    assert client.post("/v1/pair", json={"code": code, "public_key": Device().spki()}).status_code == 403


def test_wrong_codes_lock_out_the_address(env):
    """Five wrong codes stop that address; someone else's open code keeps working (no denial of pairing)."""
    client, store, *_ = env
    code = store.new_pair_code("R1", now=NOW)
    bad = {"CF-Connecting-IP": "198.51.100.7"}
    for _ in range(5):
        assert client.post("/v1/pair", json={"code": "R1P-AAAAA-AAAAA", "public_key": Device().spki()}, headers=bad).status_code == 403
    assert client.post("/v1/pair", json={"code": code, "public_key": Device().spki()}, headers=bad).status_code == 429
    assert client.post("/v1/pair", json={"code": code, "public_key": Device().spki()}).status_code == 201


def test_many_wrong_codes_burn_open_codes(env):
    """The backstop against guessing from many addresses: 50 wrong codes drop every open code."""
    client, store, *_ = env
    code = store.new_pair_code("R1", now=NOW)
    for i in range(50):
        client.post("/v1/pair", json={"code": "R1P-AAAAA-AAAAA", "public_key": Device().spki()},
                    headers={"CF-Connecting-IP": f"198.51.100.{i}"})
    assert client.post("/v1/pair", json={"code": code, "public_key": Device().spki()}).status_code == 403


def test_pair_body_is_small_and_an_object(env):
    client, *_ = env
    assert client.post("/v1/pair", content=b"[1]", headers={"content-type": "application/json"}).status_code == 400
    assert client.post("/v1/pair", content=b"x" * 9000, headers={"content-type": "application/json"}).status_code == 413


def test_chunked_body_over_the_limit_is_refused(env):
    client, store, *_ = env
    def chunks():
        for _ in range(40):
            yield b"x" * 8192
    assert client.post("/v1/telemetry", content=chunks()).status_code == 413


def test_pairing_rejects_non_p256_key(env):
    client, store, *_ = env
    k = ec.generate_private_key(ec.SECP384R1()).public_key().public_bytes(
        serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)
    code = store.new_pair_code("R1", now=NOW)
    assert client.post("/v1/pair", json={"code": code, "public_key": b64u(k)}).status_code == 400


def test_signed_me(env):
    client, store, *_ = env
    dev = paired(client, store)
    r = call(client, dev, "GET", "/v1/me")
    assert r.status_code == 200
    assert r.json()["device_id"] == dev.id


def test_unsigned_and_forged_requests_fail(env):
    client, store, *_ = env
    dev = paired(client, store)
    assert client.get("/v1/me").status_code == 401
    stranger = Device(); stranger.id = dev.id; stranger.server_spki = dev.server_spki  # knows the id, not the key
    assert call(client, stranger, "GET", "/v1/me").status_code == 401
    # signature for another path does not work here
    h = dev.headers("GET", "/v1/update")
    assert client.get("/v1/me", headers=h).status_code == 401


def test_replay_and_clock_skew(env):
    client, store, *_ = env
    dev = paired(client, store)
    h = dev.headers("GET", "/v1/me")
    assert client.get("/v1/me", headers=h).status_code == 200
    assert client.get("/v1/me", headers=h).json()["detail"] == "replay"
    assert call(client, dev, "GET", "/v1/me", ts=NOW - 120).json()["detail"] == "clock_skew"


def test_body_is_covered_by_signature(env):
    client, store, *_ = env
    dev = paired(client, store)
    h, body, _ = dev.prepare("POST", "/v1/telemetry", {"events": [{"t": "да"}]})
    _, other, _ = dev.prepare("POST", "/v1/telemetry", {"events": [{"t": "нет"}]})
    r = client.post("/v1/telemetry", content=other, headers=h)
    assert r.json()["detail"] == "bad_signature"


def test_bodies_are_encrypted_on_the_wire(env):
    client, store, *_ = env
    dev = paired(client, store)
    h, body, _ = dev.prepare("POST", "/v1/telemetry", {"events": [{"t": "переносим на пятницу"}]})
    assert b"\xd0" not in body and "пятниц".encode() not in body and set(json.loads(body)) == {"iv", "c"}
    h, _, _ = dev.prepare("GET", "/v1/me")
    r = client.get("/v1/me", headers=h)
    assert r.headers["x-r1-enc"] == "r1-v2"
    assert dev.id.encode() not in r.content and set(r.json()) == {"iv", "c"}


def test_swapped_one_time_key_is_rejected(env):
    client, store, *_ = env
    dev = paired(client, store)
    h, _, _ = dev.prepare("GET", "/v1/me")
    h2, _, _ = dev.prepare("GET", "/v1/me")
    h["X-R1-Eph"] = h2["X-R1-Eph"]  # someone in the middle wants the reply for their own key
    assert client.get("/v1/me", headers=h).json()["detail"] == "bad_signature"


def test_reply_cannot_be_read_with_another_key(env):
    client, store, *_ = env
    dev = paired(client, store)
    h, _, k_resp = dev.prepare("GET", "/v1/me")
    r = client.get("/v1/me", headers=h)
    with pytest.raises(Exception):
        crypto.open_(bytes(32), r.content, crypto.resp_aad("/v1/me"))
    assert crypto.open_(k_resp, r.content, crypto.resp_aad("/v1/me"))


def test_server_key_survives_restart(tmp_path):
    a = crypto.ServerKey.load_or_create(tmp_path / "k.pem")
    b = crypto.ServerKey.load_or_create(tmp_path / "k.pem")
    assert a.key_id == b.key_id
    assert oct((tmp_path / "k.pem").stat().st_mode & 0o777) == "0o600"


def test_revoked_device_is_refused(env):
    client, store, *_ = env
    dev = paired(client, store)
    store.revoke(dev.id, now=NOW)
    assert call(client, dev, "GET", "/v1/me").json()["detail"] == "revoked"


def test_key_expires_without_use_and_slides_with_use(env):
    client, store, clock, _ = env
    dev = paired(client, store)
    clock["t"] = NOW + 29 * 86400
    assert call(client, dev, "GET", "/v1/me", ts=clock["t"]).status_code == 200  # extends
    clock["t"] = NOW + 58 * 86400
    assert call(client, dev, "GET", "/v1/me", ts=clock["t"]).status_code == 200
    clock["t"] = NOW + 100 * 86400
    assert call(client, dev, "GET", "/v1/me", ts=clock["t"]).json()["detail"] == "expired"


def test_telemetry_is_stored(env):
    client, store, _, tmp = env
    dev = paired(client, store)
    r = call(client, dev, "POST", "/v1/telemetry", {"events": [{"t": "boot", "ms": 812}, {"t": "asr", "ms": 340}]})
    assert r.status_code == 202
    lines = (tmp / "telemetry").glob("*.jsonl")
    rows = [json.loads(l) for f in lines for l in f.read_text().splitlines()]
    assert [r["event"]["t"] for r in rows] == ["boot", "asr"]
    assert all(r["device"] == dev.id for r in rows)


def test_audit_records_failures(env):
    client, store, *_ = env
    client.get("/v1/me")
    assert store.audit_tail(1)[0]["note"] == "unsigned"


# --- /v1/speech: clean text for the device's draft ---------------------------------------------

def _pcm(seconds: float) -> str:
    import base64
    return base64.b64encode(b"\x01\x00" * int(16000 * seconds)).decode()


def test_speech_returns_text_and_logs_no_words(env):
    client, store, *_ = env
    dev = paired(client, store)
    r = call(client, dev, "POST", "/v1/speech", {"rate": 16000, "pcm": _pcm(2.5)})
    assert r.status_code == 200
    assert r.json()["text"] == "Да, переносим на пятницу."
    assert r.json()["audio_ms"] == 2500
    assert r.raw.headers["x-r1-enc"] == "r1-v2"
    assert "пятницу" not in r.raw.text  # encrypted on the wire
    notes = [row["note"] for row in store.audit_tail(5)]
    assert any("audio=2500ms" in n for n in notes) and not any("пятниц" in n for n in notes)


def test_speech_rejects_bad_audio(env):
    client, store, *_ = env
    dev = paired(client, store)
    assert call(client, dev, "POST", "/v1/speech", {"rate": 8000, "pcm": _pcm(1)}).status_code == 400
    assert call(client, dev, "POST", "/v1/speech", {"rate": 16000, "pcm": "not base64!"}).status_code == 400
    assert call(client, dev, "POST", "/v1/speech", {"rate": 16000, "pcm": ""}).status_code == 400
    assert call(client, dev, "POST", "/v1/speech", {"rate": 16000, "pcm": _pcm(31)}).status_code == 400


def test_speech_needs_a_paired_device(env):
    client, *_ = env
    r = client.post("/v1/speech", content=b'{"rate":16000,"pcm":"AAAA"}', headers={"Content-Type": "application/json"})
    assert r.status_code == 401


def test_speech_body_limit_is_its_own(env):
    client, store, *_ = env
    dev = paired(client, store)
    # 6 s of audio is over the 256 KB limit of other endpoints but fine here.
    assert call(client, dev, "POST", "/v1/speech", {"rate": 16000, "pcm": _pcm(6)}).status_code == 200
    h, body, _ = dev.prepare("POST", "/v1/speech", {"rate": 16000, "pcm": _pcm(1)})
    h["Content-Length"] = str(10_000_000)
    assert client.post("/v1/speech", content=body, headers=h).status_code in (400, 413)


def test_speech_without_model_answers_503(tmp_path):
    store = Store(tmp_path / "r1.sqlite")
    client = TestClient(create_app(store=store, data_dir=str(tmp_path), clock=lambda: NOW, asr=None))
    dev = paired(client, store)
    assert call(client, dev, "POST", "/v1/speech", {"rate": 16000, "pcm": _pcm(1)}).status_code == 503


# --- launcher updates ------------------------------------------------------------------------------

def test_update_flow(env):
    from r1server import releases
    import hashlib
    client, store, _, data = env
    dev = paired(client, store)
    assert call(client, dev, "GET", "/v1/update?have=1").json() == {"available": False}
    apk = data / "in.apk"
    apk.write_bytes(b"PK\x03\x04" + b"x" * 5000)
    m = releases.publish(data, apk, 2, "0.2.0")
    r = call(client, dev, "GET", "/v1/update?have=1")
    assert r.json()["available"] is True and r.json()["sha256"] == hashlib.sha256(apk.read_bytes()).hexdigest()
    assert call(client, dev, "GET", "/v1/update?have=2").json()["available"] is False
    h, _, _ = dev.prepare("GET", "/v1/update/apk")
    got = client.get("/v1/update/apk", headers=h)
    assert got.status_code == 200 and hashlib.sha256(got.content).hexdigest() == m["sha256"]
    assert got.headers["x-r1-sha256"] == m["sha256"]


def test_release_with_min_os_goes_only_to_new_enough_systems(env):
    """A launcher with a privileged permission the old image does not allowlist would boot-loop it."""
    from r1server import releases
    client, store, _, data = env
    dev = paired(client, store)
    apk = data / "in.apk"
    apk.write_bytes(b"PK\x03\x04" + b"y" * 100)
    releases.publish(data, apk, 5, "0.9.0", min_os="0.1.7")
    avail = lambda q: call(client, dev, "GET", f"/v1/update?have=4{q}").json()["available"]
    assert avail("") is False                 # an older launcher says nothing about its system: nothing for it
    assert avail("&os=0.1.6") is False
    assert avail("&os=") is False
    assert avail("&os=0.1.7") is True
    assert avail("&os=0.1.10") is True
    # without min_os every system gets it, as before
    releases.publish(data, apk, 6, "0.9.1")
    assert avail("") is True
    with pytest.raises(ValueError):
        releases.publish(data, apk, 7, "x", min_os="new")


def test_update_apk_needs_signature_and_versions_only_go_up(env):
    from r1server import releases
    client, store, _, data = env
    assert client.get("/v1/update/apk").status_code == 401
    apk = data / "in.apk"
    apk.write_bytes(b"PK\x03\x04data")
    releases.publish(data, apk, 3, "0.3.0")
    with pytest.raises(ValueError):
        releases.publish(data, apk, 3, "again")
    bad = data / "bad.apk"
    bad.write_bytes(b"not a zip")
    with pytest.raises(ValueError):
        releases.publish(data, bad, 4, "0.4.0")


def test_os_release_manifest_and_payload(tmp_path):
    from r1server import osreleases
    src = tmp_path / "out"; src.mkdir()
    body = b"CrAU" + b"\0" * 60
    (src / "payload.bin").write_bytes(body)
    (src / "payload_properties.txt").write_text(f"FILE_HASH=aa\nFILE_SIZE={len(body)}\nMETADATA_HASH=bb\nMETADATA_SIZE=12\n")
    data = tmp_path / "data"; data.mkdir()
    m = osreleases.publish(data, src, "0.1.6")
    assert m["headers"] == ["FILE_HASH=aa", f"FILE_SIZE={len(body)}", "METADATA_HASH=bb", "METADATA_SIZE=12"]
    import pytest
    with pytest.raises(ValueError):
        osreleases.publish(data, src, "0.1.6")  # not newer
    assert osreleases.ver("0.1.10") > osreleases.ver("0.1.9") and osreleases.ver("x") == ()


def test_budget_per_minute_and_day():
    from r1server.limits import Budget, Strikes
    b = Budget(2, 3)
    assert [b.take("d", 60) for _ in range(3)] == [True, True, False]   # 2 a minute
    assert b.take("d", 120) and not b.take("d", 180)                     # 3 a day
    assert b.take("other", 180) and b.take("d", 86400)                  # per key; a new day
    s = Strikes(tries=2, window=100)
    s.fail("ip", 0); s.fail("ip", 1)
    assert s.blocked("ip", 50) and not s.blocked("ip", 101) and not s.blocked("x", 50)
