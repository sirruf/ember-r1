"""Launcher releases for over-the-air updates of the R1.

The device asks GET /v1/update (encrypted, like everything) and gets version + SHA-256 + size;
then GET /v1/update/apk streams the APK as is (an APK is not secret). The device installs it only if
the SHA-256 matches the encrypted manifest, the APK is signed with the same key as the running launcher
and its versionCode is higher. A swapped server or file cannot push a foreign build.

Publishing (inside the container; /data is the volume):
    docker compose cp app-release.apk r1:/data/incoming.apk
    docker compose exec r1 r1-server release publish /data/incoming.apk --code 2 --name 0.2.0
"""
from __future__ import annotations

import hashlib
import json
import os
import time
from pathlib import Path


def _dir(data: Path) -> Path:
    d = data / "releases"
    d.mkdir(exist_ok=True)
    return d


def current(data: Path) -> dict | None:
    f = _dir(data) / "current.json"
    if not f.exists():
        return None
    m = json.loads(f.read_text())
    return m if (_dir(data) / m["file"]).exists() else None


def apk_path(data: Path, manifest: dict) -> Path:
    return _dir(data) / manifest["file"]


def allowed(manifest: dict, os_version: str) -> bool:
    """A release with min_os (it asks for privileged permissions the older image does not allowlist: a boot loop there)
    goes only to devices that said they run that EMBER or newer; a device that says nothing gets none of them."""
    from .osreleases import ver
    need = manifest.get("min_os")
    return not need or (ver(os_version) != () and ver(os_version) >= ver(need))


def publish(data: Path, apk: Path, code: int, name: str, now: float | None = None, min_os: str | None = None) -> dict:
    if code <= 0:
        raise ValueError("version code must be positive")
    raw = apk.read_bytes()
    if raw[:2] != b"PK":
        raise ValueError("not an APK (zip)")
    old = current(data)
    if old and code <= old["version_code"]:
        raise ValueError(f"version code {code} is not above the current {old['version_code']}")
    d = _dir(data)
    file = f"ember-r1-{code}.apk"
    tmp = d / (file + ".tmp")
    tmp.write_bytes(raw)
    os.replace(tmp, d / file)
    manifest = {"version_code": code, "version_name": name, "sha256": hashlib.sha256(raw).hexdigest(),
                "size": len(raw), "file": file, "published_at": int(now or time.time())}
    if min_os:
        from .osreleases import ver
        if ver(min_os) == ():
            raise ValueError(f"min_os {min_os!r} is not a version")
        manifest["min_os"] = min_os
    t = d / "current.json.tmp"
    t.write_text(json.dumps(manifest))
    os.replace(t, d / "current.json")
    return manifest


def remove_incoming(path: Path) -> None:
    try:
        path.unlink()
    except OSError:
        pass

