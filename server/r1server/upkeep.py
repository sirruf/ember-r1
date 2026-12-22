"""Housekeeping of /data: old diagnostics go by themselves; `r1-server dump` writes what a new server needs."""
from __future__ import annotations

import io
import os
import sqlite3
import tarfile
import tempfile
import threading
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path

KEEP_DAYS = 90
DAY = 86400


def clean(data: Path, store, now: float, days: int | None = None) -> tuple[int, int]:
    """The request log and the telemetry files older than [days] → how many rows and files went. R1s cut off over a week ago go too."""
    days = days or int(os.environ.get("R1_KEEP_DAYS", KEEP_DAYS))
    store.forget_old(int(now))
    rows = store.audit_prune(int(now) - days * DAY)
    first = (datetime.fromtimestamp(now, timezone.utc) - timedelta(days=days)).strftime("%Y-%m-%d")
    files = 0
    for f in (data / "telemetry").glob("????-??-??.jsonl"):
        if f.stem < first:
            f.unlink()
            files += 1
    return rows, files


def start(data: Path, store) -> None:
    def run():
        while True:
            try:
                clean(data, store, time.time())
            except Exception as e:  # housekeeping never takes the server down
                print(f"upkeep: {type(e).__name__}: {e}", flush=True)
            time.sleep(DAY)

    threading.Thread(target=run, name="upkeep", daemon=True).start()


def dump(data: Path, out) -> None:
    """A tar of the server's key, the database (a consistent copy of the live one) and the R1s' encrypted backups.
    Releases, map tiles and telemetry are not in it: they are made or fetched again."""
    with tempfile.TemporaryDirectory(dir=data) as tmp, tarfile.open(fileobj=out, mode="w|") as tar:
        src = sqlite3.connect(f"file:{data / 'r1.sqlite'}?mode=ro", uri=True)
        dst = sqlite3.connect(Path(tmp) / "r1.sqlite")
        with dst:
            src.backup(dst)
        src.close()
        dst.close()
        tar.add(Path(tmp) / "r1.sqlite", "r1.sqlite")
        tar.add(data / "server_ec.pem", "server_ec.pem")
        if (data / "backup").is_dir():
            for f in sorted((data / "backup").rglob("*")):
                try:
                    raw = f.read_bytes() if f.is_file() and f.suffix != ".tmp" else None
                except FileNotFoundError:  # an old copy went meanwhile
                    raw = None
                if raw is not None:
                    info = tarfile.TarInfo(str(f.relative_to(data)))
                    info.size = len(raw)
                    info.mode = 0o600
                    tar.addfile(info, io.BytesIO(raw))
