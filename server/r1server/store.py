"""SQLite storage: devices, one-time pairing codes, seen nonces, audit log."""
from __future__ import annotations

import hashlib
import secrets
import sqlite3
import threading
import time
from dataclasses import dataclass
from pathlib import Path

DEVICE_TTL = 30 * 24 * 3600          # key lives 30 days, extended while the device is in use
PAIR_CODE_TTL = 10 * 60              # a pairing code works for 10 minutes, once
PAIR_CODE_MAX_TRIES = 50             # wrong codes from all addresses before every open code is dropped
                                     # (each address is stopped after 5 by limits.Strikes; this is the backstop)
NONCE_TTL = 10 * 60
WEB_CODE_TTL = 10 * 60               # `r1-server login`: signs in to the owner page without an R1, once
WEB_IDLE = 12 * 3600                 # an owner page session ends after 12 hours without use…
WEB_MAX = 7 * 24 * 3600              # …and after a week in any case
RESTORE_TTL = 7 * 24 * 3600          # a cut-off R1 can be let back in for a week, without pairing

_ALPHABET = "ABCDEFGHJKMNPQRSTVWXYZ23456789"  # no 0/O, 1/I/L, U


@dataclass
class Device:
    id: str
    name: str
    public_key: bytes  # SubjectPublicKeyInfo, DER
    created_at: int
    expires_at: int
    revoked_at: int | None
    last_seen_at: int | None


def _h(s: str) -> str:
    return hashlib.sha256(s.encode()).hexdigest()


def normalize_code(code: str) -> str:
    code = code.strip().upper()
    if code.startswith("R1P"):
        code = code[3:]
    return "".join(ch for ch in code if ch in _ALPHABET)


class Store:
    def __init__(self, path: str | Path):
        self._db = sqlite3.connect(str(path), check_same_thread=False, isolation_level=None)
        self._db.row_factory = sqlite3.Row
        self._lock = threading.Lock()
        self._db.executescript(
            """
            PRAGMA journal_mode=WAL;
            CREATE TABLE IF NOT EXISTS devices(
              id TEXT PRIMARY KEY, name TEXT NOT NULL, public_key BLOB NOT NULL UNIQUE,
              created_at INTEGER NOT NULL, expires_at INTEGER NOT NULL,
              revoked_at INTEGER, last_seen_at INTEGER);
            CREATE TABLE IF NOT EXISTS pair_codes(
              code_hash TEXT PRIMARY KEY, name TEXT NOT NULL, expires_at INTEGER NOT NULL);
            CREATE TABLE IF NOT EXISTS nonces(
              device_id TEXT NOT NULL, nonce TEXT NOT NULL, seen_at INTEGER NOT NULL,
              PRIMARY KEY(device_id, nonce));
            CREATE TABLE IF NOT EXISTS audit(
              at INTEGER NOT NULL, device_id TEXT, method TEXT, path TEXT, status INTEGER, note TEXT);
            CREATE TABLE IF NOT EXISTS web_codes(code_hash TEXT PRIMARY KEY, expires_at INTEGER NOT NULL);
            CREATE TABLE IF NOT EXISTS web_sessions(
              token_hash TEXT PRIMARY KEY, device_id TEXT, created_at INTEGER NOT NULL, seen_at INTEGER NOT NULL);
            CREATE TABLE IF NOT EXISTS meta(k TEXT PRIMARY KEY, v TEXT);
            """
        )

    # -- pairing --------------------------------------------------------------------------------
    def new_pair_code(self, name: str, now: int | None = None) -> str:
        now = now or int(time.time())
        raw = "".join(secrets.choice(_ALPHABET) for _ in range(10))  # ~49 bits
        with self._lock:
            self._db.execute("DELETE FROM pair_codes WHERE expires_at < ?", (now,))
            self._db.execute("INSERT INTO pair_codes VALUES(?,?,?)", (_h(raw), name, now + PAIR_CODE_TTL))
            self._db.execute("INSERT OR REPLACE INTO meta VALUES('pair_failures','0')")
        return f"R1P-{raw[:5]}-{raw[5:]}"

    def redeem_pair_code(self, code: str, public_key: bytes, now: int | None = None) -> Device | None:
        """One use. Too many wrong codes drop every open code (no brute force within 10 minutes)."""
        now = now or int(time.time())
        with self._lock:
            row = self._db.execute(
                "SELECT name, expires_at FROM pair_codes WHERE code_hash=?", (_h(normalize_code(code)),)
            ).fetchone()
            if row is None or row["expires_at"] < now:
                fails = int((self._db.execute("SELECT v FROM meta WHERE k='pair_failures'").fetchone() or ["0"])[0]) + 1
                if fails >= PAIR_CODE_MAX_TRIES:
                    self._db.execute("DELETE FROM pair_codes")
                    fails = 0
                self._db.execute("INSERT OR REPLACE INTO meta VALUES('pair_failures',?)", (str(fails),))
                return None
            self._db.execute("DELETE FROM pair_codes WHERE code_hash=?", (_h(normalize_code(code)),))
            existing = self._db.execute("SELECT id FROM devices WHERE public_key=?", (public_key,)).fetchone()
            if existing:
                return None
            dev_id = "r1_" + secrets.token_hex(8)
            self._db.execute(
                "INSERT INTO devices VALUES(?,?,?,?,?,NULL,NULL)",
                (dev_id, row["name"], public_key, now, now + DEVICE_TTL),
            )
        return self.device(dev_id)

    def drop_pair_codes(self) -> None:
        with self._lock:
            self._db.execute("DELETE FROM pair_codes")

    # -- the owner page -------------------------------------------------------------------------
    def new_web_code(self, now: int | None = None) -> str:
        now = now or int(time.time())
        raw = "".join(secrets.choice(_ALPHABET) for _ in range(10))
        with self._lock:
            self._db.execute("DELETE FROM web_codes")  # the newest one only
            self._db.execute("INSERT INTO web_codes VALUES(?,?)", (_h("web " + raw), now + WEB_CODE_TTL))
            self._db.execute("INSERT OR REPLACE INTO meta VALUES('web_failures','0')")
        return f"{raw[:5]}-{raw[5:]}"

    def redeem_web_code(self, code: str, now: int) -> bool:
        """One use; after a few wrong ones the open code is dropped."""
        with self._lock:
            self._db.execute("DELETE FROM web_codes WHERE expires_at < ?", (now,))
            if self._db.execute("DELETE FROM web_codes WHERE code_hash=?", (_h("web " + normalize_code(code)),)).rowcount == 1:
                return True
            fails = int((self._db.execute("SELECT v FROM meta WHERE k='web_failures'").fetchone() or ["0"])[0]) + 1
            if fails >= PAIR_CODE_MAX_TRIES:
                self._db.execute("DELETE FROM web_codes")
                fails = 0
            self._db.execute("INSERT OR REPLACE INTO meta VALUES('web_failures',?)", (str(fails),))
            return False

    def new_web_session(self, device_id: str | None, now: int) -> str:
        """[device_id] — the R1 that let the browser in; none for a code from the server."""
        token = secrets.token_urlsafe(32)
        with self._lock:
            self._db.execute("DELETE FROM web_sessions WHERE seen_at < ? OR created_at < ?", (now - WEB_IDLE, now - WEB_MAX))
            self._db.execute("INSERT INTO web_sessions VALUES(?,?,?,?)", (_h(token), device_id, now, now))
        return token

    def web_session(self, token: str, now: int) -> sqlite3.Row | None:
        with self._lock:
            r = self._db.execute("SELECT * FROM web_sessions WHERE token_hash=? AND seen_at >= ? AND created_at >= ?",
                                 (_h(token), now - WEB_IDLE, now - WEB_MAX)).fetchone()
            if r and now - r["seen_at"] >= 60:
                self._db.execute("UPDATE web_sessions SET seen_at=? WHERE token_hash=?", (now, r["token_hash"]))
        return r

    def end_web_session(self, token: str) -> None:
        with self._lock:
            self._db.execute("DELETE FROM web_sessions WHERE token_hash=?", (_h(token),))

    # -- devices --------------------------------------------------------------------------------
    def device(self, dev_id: str) -> Device | None:
        r = self._db.execute("SELECT * FROM devices WHERE id=?", (dev_id,)).fetchone()
        return Device(**dict(r)) if r else None

    def devices(self) -> list[Device]:
        return [Device(**dict(r)) for r in self._db.execute("SELECT * FROM devices ORDER BY created_at")]

    def revoke(self, dev_id: str, now: int | None = None, keep_session: str = "") -> bool:
        """The R1 loses access at once, and so do the browsers it let in ([keep_session] — but the one asking)."""
        now = now or int(time.time())
        with self._lock:
            self._db.execute("DELETE FROM web_sessions WHERE device_id=? AND token_hash<>?", (dev_id, _h(keep_session)))
            cur = self._db.execute("UPDATE devices SET revoked_at=? WHERE id=? AND revoked_at IS NULL", (now, dev_id))
        return cur.rowcount == 1

    def restore(self, dev_id: str, now: int) -> bool:
        with self._lock:
            cur = self._db.execute("UPDATE devices SET revoked_at=NULL WHERE id=? AND revoked_at >= ?", (dev_id, now - RESTORE_TTL))
        return cur.rowcount == 1

    def forget(self, dev_id: str) -> bool:
        """The record of a cut-off R1 goes for good; one that still has access is not touched."""
        with self._lock:
            return self._db.execute("DELETE FROM devices WHERE id=? AND revoked_at IS NOT NULL", (dev_id,)).rowcount == 1

    def forget_old(self, now: int) -> int:
        """Those that can no longer be let back in."""
        with self._lock:
            return self._db.execute("DELETE FROM devices WHERE revoked_at < ?", (now - RESTORE_TTL,)).rowcount

    def touch(self, dev_id: str, now: int) -> None:
        """Seen now; extend the key while the device is in use (sliding 30 days)."""
        with self._lock:
            self._db.execute(
                "UPDATE devices SET last_seen_at=?, expires_at=MAX(expires_at, ?) WHERE id=?",
                (now, now + DEVICE_TTL, dev_id),
            )

    # -- replay protection ----------------------------------------------------------------------
    def use_nonce(self, dev_id: str, nonce: str, now: int) -> bool:
        with self._lock:
            self._db.execute("DELETE FROM nonces WHERE seen_at < ?", (now - NONCE_TTL,))
            try:
                self._db.execute("INSERT INTO nonces VALUES(?,?,?)", (dev_id, nonce, now))
                return True
            except sqlite3.IntegrityError:
                return False

    # -- audit ----------------------------------------------------------------------------------
    def audit(self, dev_id: str | None, method: str, path: str, status: int, note: str = "") -> None:
        with self._lock:
            self._db.execute("INSERT INTO audit VALUES(?,?,?,?,?,?)", (int(time.time()), dev_id, method, path, status, note))

    def audit_prune(self, before: int) -> int:
        with self._lock:
            return self._db.execute("DELETE FROM audit WHERE at < ?", (before,)).rowcount

    def audit_tail(self, n: int = 50) -> list[sqlite3.Row]:
        return list(self._db.execute("SELECT * FROM audit ORDER BY rowid DESC LIMIT ?", (n,)))
