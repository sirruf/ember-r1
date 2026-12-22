import base64

import pytest
from fastapi.testclient import TestClient

from r1server.backup import BackupError, Backups
from r1server.main import create_app
from r1server.speech import FakeAsr
from r1server.store import Store

from test_api import NOW, call, paired

V = "ab" * 16
A, B, C = ("a" * 64, "b" * 64, "c" * 64)
DAY = 86400


def test_a_new_r1_reads_what_the_old_one_saved(tmp_path):
    store = Store(tmp_path / "r1.sqlite")
    client = TestClient(create_app(store=store, data_dir=str(tmp_path), clock=lambda: NOW, asr=FakeAsr()))
    old = paired(client, store)

    def post(dev, what, **body):
        return call(client, dev, "POST", f"/v1/backup/{what}", {"vault": V, **body})

    assert post(old, "missing", names=[A, B, A]).json()["missing"] == [A, B]
    assert post(old, "snapshot", data="sealed", names=[A]).status_code == 409
    assert post(old, "put", name=A, data=base64.b64encode(b"\x00secret").decode()).status_code == 200
    assert post(old, "missing", names=[A, B]).json()["missing"] == [B]
    at = post(old, "snapshot", data="sealed", names=[A]).json()["at"]
    new = paired(client, store)
    assert post(new, "list").json()["snapshots"] == [at]
    assert post(new, "read", at=at).json()["data"] == "sealed"
    assert base64.b64decode(post(new, "get", name=A).json()["data"]) == b"\x00secret"
    for what, body in (("put", {"name": "../x", "data": ""}), ("get", {"name": "../../r1.sqlite"}), ("read", {"at": "../1"}), ("missing", {"names": "x"})):
        assert post(new, what, **body).status_code == 400, what
    assert call(client, new, "POST", "/v1/backup/list", {"vault": "../x"}).status_code == 400
    assert post(new, "nothing").status_code == 404
    assert client.post("/v1/backup/list", json={"vault": V}).status_code == 401
    assert post(new, "delete").status_code == 200
    assert post(new, "list").json() == {"snapshots": [], "bytes": 0}


def test_old_copies_go_and_their_blobs_with_them(tmp_path):
    b = Backups(tmp_path)
    start = NOW // (7 * DAY) * 7 * DAY
    for day in range(60):
        name = f"{day:064x}"
        b.put(V, name, b"x")
        b.put(V, A, b"always")
        b.snapshot(V, "s", [name, A], start + day * DAY)
    kept = b.list(V)["snapshots"]
    assert kept[:7] == [start + d * DAY for d in range(59, 52, -1)]
    assert 7 < len(kept) <= 12
    assert kept[-1] <= start + 59 * DAY - 21 * DAY
    left = {f.name for f in (tmp_path / "backup" / V / "blobs").iterdir()}
    assert left == {A} | {f"{(i - start) // DAY:064x}" for i in kept}


def test_a_full_disk_limit_and_two_copies_in_one_second(tmp_path):
    b = Backups(tmp_path, max_bytes=10)
    b.put(V, A, b"12345")
    with pytest.raises(BackupError) as e:
        b.put(V, B, b"1234567")
    assert e.value.code == "backup_full"
    assert b.snapshot(V, "1", [A], NOW) == NOW
    assert b.snapshot(V, "2", [A], NOW) == NOW + 1
    assert b.read(V, NOW + 1) == "2"
