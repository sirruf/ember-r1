import io
import sqlite3
import tarfile

from r1server.backup import Backups
from r1server.crypto import ServerKey
from r1server.store import Store
from r1server.upkeep import DAY, clean, dump

from test_api import NOW


def test_old_diagnostics_go_and_the_rest_stays(tmp_path):
    store = Store(tmp_path / "r1.sqlite")
    for age in (0, 89, 91, 400):
        store._db.execute("INSERT INTO audit VALUES(?,?,?,?,?,?)", (NOW - age * DAY, None, "GET", f"/{age}", 200, ""))
    (tmp_path / "telemetry").mkdir()
    for name in ("2026-01-01.jsonl", "2027-01-14.jsonl", "notes.txt"):
        (tmp_path / "telemetry" / name).write_text("x")
    assert clean(tmp_path, store, NOW) == (2, 1)
    assert {r["path"] for r in store.audit_tail()} == {"/0", "/89"}
    assert {f.name for f in (tmp_path / "telemetry").iterdir()} == {"2027-01-14.jsonl", "notes.txt"}


def test_a_dump_brings_the_server_back(tmp_path):
    old = tmp_path / "old"
    old.mkdir()
    store = Store(old / "r1.sqlite")
    key = ServerKey.load_or_create(old / "server_ec.pem").key_id
    code = store.new_pair_code("R1", now=NOW)
    dev = store.redeem_pair_code(code, b"key", now=NOW)
    b = Backups(old)
    b.put("ab" * 16, "a" * 64, b"sealed")
    b.snapshot("ab" * 16, "s", ["a" * 64], NOW)
    out = io.BytesIO()
    dump(old, out)
    assert not [f for f in old.iterdir() if f.name.startswith("tmp")]
    new = tmp_path / "new"
    new.mkdir()
    with tarfile.open(fileobj=io.BytesIO(out.getvalue())) as t:
        t.extractall(new, filter="data")
    assert ServerKey.load_or_create(new / "server_ec.pem").key_id == key
    assert Store(new / "r1.sqlite").device(dev.id).name == "R1"
    assert Backups(new).get("ab" * 16, "a" * 64) == b"sealed"
    assert sqlite3.connect(new / "r1.sqlite").execute("PRAGMA integrity_check").fetchone()[0] == "ok"
