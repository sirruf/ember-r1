from fastapi.testclient import TestClient

from r1server.main import create_app
from r1server.speech import FakeAsr
from r1server.store import Store

from test_api import NOW, paired


def raw(client, dev, path):
    h, _, _ = dev.prepare("GET", path)
    return client.get(path, headers=h)


def test_the_spanish_pack_is_served_to_a_paired_device_only(tmp_path, monkeypatch):
    (tmp_path / "packs/es").mkdir(parents=True)
    (tmp_path / "packs/es/tokens.txt").write_bytes(b"a 1")
    (tmp_path / "packs/es/secret").write_bytes(b"x")
    monkeypatch.setenv("R1_SPEECH_PACKS", str(tmp_path / "packs"))
    store = Store(tmp_path / "r1.sqlite")
    client = TestClient(create_app(store=store, data_dir=str(tmp_path), clock=lambda: NOW, asr=FakeAsr()))
    assert client.get("/v1/speech/pack/es/tokens.txt").status_code == 401
    dev = paired(client, store)
    r = raw(client, dev, "/v1/speech/pack/es/tokens.txt")
    assert (r.status_code, r.content) == (200, b"a 1")
    for path in ("es/secret", "es/voice.onnx", "fr/tokens.txt", "es/..%2F..%2Fr1.sqlite"):
        assert raw(client, dev, "/v1/speech/pack/" + path).status_code == 404, path
