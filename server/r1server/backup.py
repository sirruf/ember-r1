"""Encrypted backups of an R1: the device encrypts, this only keeps the bytes.

The key comes from 12 words the person wrote down; it never reaches the server. A vault (its id comes from the same
words, so a new R1 finds it) holds blobs named by a keyed hash and snapshots: a sealed list of what the device had, plus
the names of the blobs it needs, so old ones can be cleared without reading anything.
"""
from __future__ import annotations

import json
import os
import re
import shutil
import threading
from pathlib import Path

VAULT = re.compile(r"[0-9a-f]{32}")
NAME = re.compile(r"[0-9a-f]{64}")
MAX_NAMES = 50_000
DAYS, WEEKS = 7, 5  # the last copy of each of the last 7 days that have one, and of 5 weeks (about a month back)


class BackupError(Exception):
    def __init__(self, status: int, code: str):
        self.status, self.code = status, code


class Backups:
    def __init__(self, data: Path, max_bytes: int | None = None):
        self.root = data / "backup"
        self.max_bytes = max_bytes or int(float(os.environ.get("R1_BACKUP_MAX_GB", "10")) * 1024 ** 3)
        self._lock = threading.Lock()

    def _vault(self, vault) -> Path:
        if not isinstance(vault, str) or not VAULT.fullmatch(vault):
            raise BackupError(400, "bad_vault")
        return self.root / vault

    @staticmethod
    def _names(names) -> list[str]:
        if not isinstance(names, list) or len(names) > MAX_NAMES or not all(isinstance(n, str) and NAME.fullmatch(n) for n in names):
            raise BackupError(400, "bad_names")
        return names

    def missing(self, vault, names) -> list[str]:
        d = self._vault(vault) / "blobs"
        return [n for n in dict.fromkeys(self._names(names)) if not (d / n).exists()]

    def put(self, vault, name, raw: bytes) -> None:
        d = self._vault(vault) / "blobs"
        self._names([name])
        with self._lock:
            if (d / name).exists():
                return
            if self.size() + len(raw) > self.max_bytes:
                raise BackupError(507, "backup_full")
            d.mkdir(parents=True, exist_ok=True)
            self._write(d / name, raw)

    def snapshot(self, vault, sealed: str, names, now: int) -> int:
        v = self._vault(vault)
        if self.missing(vault, names):
            raise BackupError(409, "missing_blobs")
        with self._lock:
            d = v / "snapshots"
            d.mkdir(parents=True, exist_ok=True)
            at = max([now, *(i + 1 for i in self._ids(v))])
            self._write(d / f"{at}.json", json.dumps({"at": at, "data": sealed, "names": names}).encode())
            self._prune(v)
        return at

    def list(self, vault) -> dict:
        v = self._vault(vault)
        return {"snapshots": sorted(self._ids(v), reverse=True), "bytes": self._size(v)}

    def read(self, vault, at) -> str:
        f = self._vault(vault) / "snapshots" / f"{int(at)}.json"
        if not f.is_file():
            raise BackupError(404, "no_snapshot")
        return json.loads(f.read_text())["data"]

    def get(self, vault, name) -> bytes:
        f = self._vault(vault) / "blobs" / self._names([name])[0]
        if not f.is_file():
            raise BackupError(404, "no_blob")
        return f.read_bytes()

    def delete(self, vault) -> None:
        v = self._vault(vault)
        with self._lock:
            if v.is_dir():
                shutil.rmtree(v)

    def last(self) -> int | None:
        """When the newest copy of any R1 came."""
        return max((i for v in self.root.glob("*") for i in self._ids(v)), default=None)

    def size(self) -> int:
        return self._size(self.root)

    @staticmethod
    def _size(d: Path) -> int:
        return sum(f.stat().st_size for f in d.rglob("*") if f.is_file()) if d.is_dir() else 0

    @staticmethod
    def _ids(v: Path) -> list[int]:
        return [int(f.stem) for f in (v / "snapshots").glob("*.json")]

    @staticmethod
    def _write(f: Path, raw: bytes) -> None:
        tmp = f.with_name(f.name + ".tmp")
        with open(tmp, "wb") as out:
            out.write(raw)
            out.flush()
            os.fsync(out.fileno())
        os.replace(tmp, f)

    def _prune(self, v: Path) -> None:
        ids = sorted(self._ids(v), reverse=True)
        keep: set[int] = set()
        for span, count in ((86400, DAYS), (7 * 86400, WEEKS)):
            seen: dict[int, int] = {}
            for i in ids:
                if i // span not in seen and len(seen) < count:
                    seen[i // span] = i
            keep |= set(seen.values())
        used: set[str] = set()
        for i in ids:
            f = v / "snapshots" / f"{i}.json"
            if i in keep:
                used |= set(json.loads(f.read_text())["names"])
            else:
                f.unlink()
        for f in (v / "blobs").glob("*"):
            if f.name not in used:
                f.unlink()
