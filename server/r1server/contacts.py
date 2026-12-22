"""Contacts for the R1s, dropped here as a vCard file from the owner page.

The file waits until every R1 in use has taken it (each imports it into its own contacts), then it is deleted: the
server keeps no address book. The owner can take it back earlier. R1s that were cut or have expired do not count.
"""
from __future__ import annotations

import hashlib
import json
import re
import threading
from pathlib import Path

MAX_BYTES = 1_000_000
CARD = re.compile(r"^BEGIN:VCARD\s*$", re.I | re.M)


class ContactsError(Exception):
    def __init__(self, code: str, status: int = 400):
        super().__init__(code)
        self.code, self.status = code, status


class ContactsDrop:
    def __init__(self, data: Path):
        self.dir = data / "contacts"
        self._lock = threading.Lock()

    def _meta(self) -> dict | None:
        try:
            return json.loads((self.dir / "drop.json").read_text(encoding="utf-8"))
        except (OSError, ValueError):
            return None

    def _write(self, meta: dict) -> None:
        tmp = self.dir / "drop.json.tmp"
        tmp.write_text(json.dumps(meta), encoding="utf-8")
        tmp.replace(self.dir / "drop.json")

    def put(self, vcf: str, now: int) -> dict:
        """A new file replaces the one waiting. Returns its summary."""
        raw = vcf.encode("utf-8")
        if len(raw) > MAX_BYTES:
            raise ContactsError("too_large", 413)
        cards = len(CARD.findall(vcf))
        if cards == 0:
            raise ContactsError("not_vcard")
        with self._lock:
            self.dir.mkdir(parents=True, exist_ok=True)
            (self.dir / "drop.vcf").write_bytes(raw)
            meta = {"id": hashlib.sha256(raw).hexdigest()[:16], "cards": cards, "at": now, "taken": {}}
            self._write(meta)
            return meta

    def get(self) -> tuple[dict, str] | None:
        with self._lock:
            meta = self._meta()
            if meta is None:
                return None
            try:
                return meta, (self.dir / "drop.vcf").read_bytes().decode("utf-8")
            except OSError:
                return None

    def taken(self, device: str, id_: str, now: int, active: set[str]) -> bool:
        """[device] imported file [id_]. When every R1 in [active] has, the file goes. True — it went."""
        with self._lock:
            meta = self._meta()
            if meta is None or meta["id"] != id_:
                return False
            meta["taken"][device] = now
            if active and active <= set(meta["taken"]):
                self._drop()
                return True
            self._write(meta)
            return False

    def view(self) -> dict | None:
        with self._lock:
            meta = self._meta()
            return None if meta is None else {k: meta[k] for k in ("id", "cards", "at", "taken")}

    def delete(self) -> bool:
        with self._lock:
            had = self._meta() is not None
            self._drop()
            return had

    def _drop(self) -> None:
        for n in ("drop.vcf", "drop.json"):
            (self.dir / n).unlink(missing_ok=True)
