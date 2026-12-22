"""Admin commands, run inside the container:

    docker compose exec r1 r1-server pair "My R1"   # one-time code + QR, valid 10 minutes
    docker compose exec r1 r1-server login              # one-time code for the owner page, when no R1 is at hand
    docker compose exec r1 r1-server devices
    docker compose exec r1 r1-server revoke r1_ab12...
    docker compose exec r1 r1-server audit
    docker compose exec r1 r1-server release publish /data/incoming.apk --code 2 --name 0.2.0
    docker compose exec r1 r1-server release show
    r1-server serve                                     # what the container runs
"""
from __future__ import annotations

import argparse
import json
import os
import sys
import time
from pathlib import Path

from . import i18n
from .store import Store


def _store() -> Store:
    data = Path(os.environ.get("R1_DATA", "/data"))
    data.mkdir(parents=True, exist_ok=True)
    return Store(data / "r1.sqlite")


def _t(name: str, /, **a) -> str:
    """Terminal texts, in R1_LANG (ru, en, es)."""
    return i18n.t(i18n.norm(os.environ.get("R1_LANG")), "cli." + name).format(**a)


def _ts(t: int | None) -> str:
    return time.strftime("%Y-%m-%d %H:%M", time.localtime(t)) if t else "—"


def main(argv: list[str] | None = None) -> int:
    p = argparse.ArgumentParser(prog="r1-server")
    sub = p.add_subparsers(dest="cmd", required=True)
    sp = sub.add_parser("pair"); sp.add_argument("name", nargs="?", default="R1")
    sub.add_parser("login")
    sub.add_parser("devices")
    sr = sub.add_parser("revoke"); sr.add_argument("device_id")
    sa = sub.add_parser("audit"); sa.add_argument("-n", type=int, default=30)
    sub.add_parser("dump", help="key, database and encrypted R1 backups as a tar on stdout")
    ss = sub.add_parser("serve"); ss.add_argument("--port", type=int, default=8080)
    srel = sub.add_parser("release"); rs = srel.add_subparsers(dest="rcmd", required=True)
    rp = rs.add_parser("publish"); rp.add_argument("apk"); rp.add_argument("--code", type=int, required=True)
    rp.add_argument("--name", required=True)
    rp.add_argument("--min-os", default=None, help="only for devices on this EMBER or newer (new privileged permissions)")
    rs.add_parser("show")
    sos = sub.add_parser("os"); osub = sos.add_subparsers(dest="ocmd", required=True)
    op = osub.add_parser("publish"); op.add_argument("dir"); op.add_argument("--version", required=True)
    osub.add_parser("show")
    a = p.parse_args(argv)
    if a.cmd == "os":
        from . import osreleases
        data = Path(os.environ.get("R1_DATA", "/data"))
        if a.ocmd == "publish":
            try:
                m = osreleases.publish(data, Path(a.dir), a.version)
            except (ValueError, OSError) as e:
                print(_t("failed", why=e), file=sys.stderr)
                return 1
            print(_t("published", what=f"EMBER {m['version']}", mb=m["size"] // 1048576, sha=m["sha256"][:16]))
        else:
            m = osreleases.current(data)
            print(json.dumps(m, ensure_ascii=False, indent=1) if m else _t("noos"))
        return 0
    if a.cmd == "release":
        from . import releases
        data = Path(os.environ.get("R1_DATA", "/data"))
        if a.rcmd == "publish":
            try:
                m = releases.publish(data, Path(a.apk), a.code, a.name, min_os=a.min_os)
            except (ValueError, OSError) as e:
                print(_t("failed", why=e), file=sys.stderr)
                return 1
            if Path(a.apk).resolve().parent == data.resolve():
                releases.remove_incoming(Path(a.apk))
            print(_t("published", what=f"{m['version_name']} (code {m['version_code']})", mb=m["size"] // 1048576, sha=m["sha256"][:16]))
        else:
            m = releases.current(data)
            print(json.dumps(m, ensure_ascii=False, indent=1) if m else _t("norelease"))
        return 0

    if a.cmd == "dump":
        from . import upkeep
        upkeep.dump(Path(os.environ.get("R1_DATA", "/data")), sys.stdout.buffer)
        return 0

    if a.cmd == "serve":
        import uvicorn
        from . import upkeep
        data = Path(os.environ.get("R1_DATA", "/data"))
        upkeep.start(data, _store())
        uvicorn.run("r1server.main:create_app", factory=True, host="0.0.0.0", port=a.port, log_level="info")
        return 0

    store = _store()
    if a.cmd == "pair":
        code = store.new_pair_code(a.name)
        from . import owner
        url = owner.public_url()
        from .crypto import ServerKey
        key = ServerKey.load_or_create(Path(os.environ.get("R1_DATA", "/data")) / "server_ec.pem")
        payload = owner.pair_payload(url, code, key.key_id)
        print(_t("pair", code=owner.typed_code(url, code), url=url, key=key.key_id))
        try:
            import qrcode
            qr = qrcode.QRCode(border=1)
            qr.add_data(payload)
            qr.print_ascii(invert=True)
        except Exception:
            print(payload)
        return 0
    if a.cmd == "login":
        from . import owner
        print(_t("login", code=store.new_web_code(), url=owner.public_url()))
        return 0
    if a.cmd == "devices":
        for d in store.devices():
            state = _t("revoked") + " " + _ts(d.revoked_at) if d.revoked_at else _t("expired" if d.expires_at < time.time() else "active")
            print(f"{d.id}  {d.name:<20} {state:<22} {_t('device', until=_ts(d.expires_at), seen=_ts(d.last_seen_at))}")
        return 0
    if a.cmd == "revoke":
        ok = store.revoke(a.device_id)
        print(_t("revoked" if ok else "nodevice"))
        return 0 if ok else 1
    if a.cmd == "audit":
        for r in store.audit_tail(a.n):
            print(f"{_ts(r['at'])}  {r['device_id'] or '—':<20} {r['method']:<5} {r['path']:<32} {r['status']}  {r['note'] or ''}")
        return 0
    return 1


if __name__ == "__main__":
    sys.exit(main())
