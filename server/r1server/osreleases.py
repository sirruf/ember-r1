"""EMBER system releases (A/B payloads for update_engine) for over-the-air updates of the R1.

A release is what AOSP's payload generator makes: payload.bin + payload_properties.txt (FILE_HASH, FILE_SIZE,
METADATA_HASH, METADATA_SIZE). The device asks GET /v1/os (encrypted) for version, size, SHA-256 and those
header lines, downloads GET /v1/os/payload into /data/ota_package, checks the SHA-256 and hands the file to
update_engine with the headers. update_engine itself checks the payload signature against the EMBER key in the
image (otacerts.zip), so neither a swapped server nor a swapped file can install a foreign system.

Publishing (inside the container; /data is the volume):
    docker compose cp out/ r1:/data/incoming-os
    docker compose exec r1 r1-server os publish /data/incoming-os --version 0.1.6
"""
from __future__ import annotations

import hashlib
import json
import os
import shutil
import time
from pathlib import Path

KEYS = ("FILE_HASH", "FILE_SIZE", "METADATA_HASH", "METADATA_SIZE")


def ver(v: str) -> tuple[int, ...]:
    """«0.1.6» → (0, 1, 6); anything else → () (older than every release)."""
    try:
        return tuple(int(x) for x in v.strip().split("."))
    except ValueError:
        return ()


def _dir(data: Path) -> Path:
    d = data / "os"
    d.mkdir(exist_ok=True)
    return d


def current(data: Path) -> dict | None:
    f = _dir(data) / "current.json"
    if not f.exists():
        return None
    m = json.loads(f.read_text())
    return m if (_dir(data) / m["file"]).exists() else None


def payload_path(data: Path, m: dict) -> Path:
    return _dir(data) / m["file"]


def parse_properties(text: str) -> dict[str, str]:
    props = {}
    for line in text.splitlines():
        if "=" in line:
            k, v = line.strip().split("=", 1)
            props[k] = v
    missing = [k for k in KEYS if k not in props]
    if missing:
        raise ValueError(f"payload_properties.txt без {', '.join(missing)}")
    return props


def publish(data: Path, src: Path, version: str, now: float | None = None) -> dict:
    if not ver(version):
        raise ValueError("версия вида 0.1.6")
    payload, props_file = src / "payload.bin", src / "payload_properties.txt"
    if not payload.is_file() or not props_file.is_file():
        raise ValueError("нужны payload.bin и payload_properties.txt")
    with payload.open("rb") as f:
        if f.read(4) != b"CrAU":
            raise ValueError("payload.bin не пакет update_engine (нет CrAU)")
    props = parse_properties(props_file.read_text())
    size = payload.stat().st_size
    if int(props["FILE_SIZE"]) != size:
        raise ValueError("FILE_SIZE не совпадает с размером payload.bin")
    old = current(data)
    if old and ver(version) <= ver(old["version"]):
        raise ValueError(f"версия {version} не новее {old['version']}")
    h = hashlib.sha256()
    with payload.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    d = _dir(data)
    file = f"ember-{version}.payload.bin"
    tmp = d / (file + ".tmp")
    shutil.copyfile(payload, tmp)
    os.replace(tmp, d / file)
    manifest = {"version": version, "sha256": h.hexdigest(), "size": size, "file": file,
                "headers": [f"{k}={props[k]}" for k in KEYS], "published_at": int(now or time.time())}
    t = d / "current.json.tmp"
    t.write_text(json.dumps(manifest))
    os.replace(t, d / "current.json")
    for old_file in [*d.glob("ember-*.payload.bin")]:  # keep only the live payload (they are large)
        if old_file.name != file:
            old_file.unlink(missing_ok=True)
    return manifest
