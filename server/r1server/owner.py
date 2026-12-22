"""The owner's web page: sign-in through a paired R1, the devices, the state of the server, the AI and its accounts.

Sign-in. The page asks for a login and gets an id (goes into the QR), a secret (stays in the page) and a number. The R1
reads the QR, asks over its own signed channel what that login is, and shows the same number with the browser and the
country; the side button lets it in. The page, asking with its secret, then gets a session cookie. The id alone opens
nothing. Without an R1, and on a new server, where none is paired yet: a one-time code from `r1-server login`.

Unlike the R1's requests, the page is under plain TLS, which ends at Cloudflare when the server is behind its tunnel.
So an API key typed there is encrypted in the browser for this server's own key first: the tunnel's logs and proxies get
ciphertext only. (Whoever could change the page itself on its way would still get the key: this is not a defence from that.)
"""
from __future__ import annotations

import hashlib
import html
import json
import os
import re
import secrets
import threading
import time
from pathlib import Path
from urllib.parse import urlparse

from fastapi import HTTPException, Request
from fastapi.concurrency import run_in_threadpool
from fastapi.responses import HTMLResponse, JSONResponse, Response

from . import limits
from . import contacts as contacts_mod
from . import crypto, i18n, osreleases, releases
from .ai import AiError
from .store import RESTORE_TTL, WEB_MAX

DEFAULT_URL = ""  # the launcher build's own server (Gradle r1Server); empty: every typed code carries its host
LOGIN_TTL = 120
MAX_LOGINS, MAX_PER_IP = 5000, 20
UI = Path(__file__).parent / "webui"
TYPES = {".css": "text/css", ".js": "text/javascript", ".woff": "font/woff"}
HEADERS = {
    "Content-Security-Policy": "default-src 'none'; script-src 'self'; style-src 'self'; font-src 'self'; img-src 'self'; connect-src 'self'; "
                               "base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
    "X-Content-Type-Options": "nosniff", "Referrer-Policy": "no-referrer", "X-Robots-Tag": "noindex",
    "Strict-Transport-Security": "max-age=31536000",
}


def public_url() -> str:
    return os.environ.get("R1_PUBLIC_URL", DEFAULT_URL).rstrip("/")


def qr(text: str) -> dict:
    """A QR as one SVG path: {size, path}."""
    import qrcode
    q = qrcode.QRCode(border=0, error_correction=qrcode.constants.ERROR_CORRECT_M)
    q.add_data(text)
    m = q.get_matrix()
    return {"size": len(m), "path": "".join(f"M{x} {y}h1v1h-1z" for y, row in enumerate(m) for x, on in enumerate(row) if on)}


def pair_payload(url: str, code: str, key_id: str) -> str:
    return json.dumps({"v": 2, "url": url, "code": code, "k": key_id}, separators=(",", ":"))


def typed_code(url: str, code: str) -> str:
    """The code to type on the R1: with the address when the server is not the one the launcher knows."""
    return code if url == DEFAULT_URL else f"{code}@{url.split('://', 1)[-1]}"


def browser(ua: str) -> str:
    """«Chrome · macOS» for the R1's screen. A hint for the person, not a check."""
    def first(pairs):
        return next((name for mark, name in pairs if mark in ua), "")
    b = first((("Edg", "Edge"), ("OPR/", "Opera"), ("Firefox/", "Firefox"), ("FxiOS", "Firefox"), ("CriOS", "Chrome"),
               ("Chrome/", "Chrome"), ("Safari/", "Safari")))
    o = first((("iPhone", "iPhone"), ("iPad", "iPad"), ("Android", "Android"), ("Mac OS X", "macOS"), ("Windows", "Windows"), ("Linux", "Linux")))
    return " · ".join(x for x in (b, o) if x)


class Logins:
    """Sign-ins being waited for. In memory: a restart only means a new QR."""

    def __init__(self):
        self._d: dict[str, dict] = {}
        self._lock = threading.Lock()

    def new(self, ip: str, name: str, country: str, now: int) -> dict:
        with self._lock:
            self._d = {k: v for k, v in self._d.items() if v["until"] > now}
            if len(self._d) >= MAX_LOGINS or sum(v["ip"] == ip for v in self._d.values()) >= MAX_PER_IP:
                raise HTTPException(429, "too_many")
            x = {"id": secrets.token_urlsafe(16), "secret": secrets.token_urlsafe(32), "number": 10 + secrets.randbelow(90),
                 "until": now + LOGIN_TTL, "ip": ip, "browser": name, "country": country, "state": "wait", "device": None}
            self._d[x["id"]] = x
            return dict(x)

    def seen(self, id_, now: int) -> dict | None:
        """The R1 read the QR."""
        with self._lock:
            x = self._d.get(id_) if isinstance(id_, str) else None
            if x is None or x["until"] <= now or x["state"] not in ("wait", "seen"):
                return None
            x["state"] = "seen"
            return dict(x)

    def decide(self, id_, ok: bool, device: str, now: int) -> bool:
        with self._lock:
            x = self._d.get(id_) if isinstance(id_, str) else None
            if x is None or x["until"] <= now or x["state"] != "seen":
                return False
            x["state"], x["device"] = ("ok" if ok else "no"), device
            return True

    def poll(self, secret: str, now: int) -> dict:
        """What became of the login; an answer is given once."""
        with self._lock:
            x = next((v for v in self._d.values() if secrets.compare_digest(v["secret"].encode(), secret.encode())), None)
            if x is None or x["until"] <= now:
                return {"state": "gone", "device": None}
            if x["state"] in ("ok", "no"):
                del self._d[x["id"]]
            return dict(x)


def page_lang(accept: str) -> str:
    for part in accept.split(","):
        lang = part.split(";")[0].strip().lower().split("-")[0]
        if lang in i18n.TEXTS:
            return lang
    return "en"


def mount(app, store, data: Path, server_key, backups, now, authed, done) -> None:
    logins = Logins()
    drop = contacts_mod.ContactsDrop(data)
    url = public_url()
    secure = url.startswith("https://")
    cookie = "__Host-r1" if secure else "r1"  # plain http is for a test on this very computer
    files = {f.name: f.read_bytes() for f in UI.iterdir() if f.suffix in TYPES}
    version = hashlib.sha256(b"".join(files[k] for k in sorted(files))).hexdigest()[:12]
    page = (UI / "index.html").read_text(encoding="utf-8")
    checks: dict = {"at": -1e9, "v": {}}

    # ---- the page ----

    @app.get("/", include_in_schema=False)
    @app.get("/login", include_in_schema=False)
    def index(request: Request):
        lang = page_lang(request.headers.get("accept-language", ""))
        texts = {k[4:]: v for k, v in i18n.TEXTS[lang].items() if k.startswith("web.")}
        out = re.sub(r"{{([\w.]+)}}", lambda m: html.escape(texts[m[1]]), page.replace("{{lang}}", lang).replace("{{v}}", version))
        out = out.replace("<!--texts-->", json.dumps(texts, ensure_ascii=False).replace("<", "\\u003c"))
        return HTMLResponse(out, headers={**HEADERS, "Cache-Control": "no-store", "Vary": "Accept-Language"})

    @app.get("/ui/{name}", include_in_schema=False)
    def static(name: str):
        if name not in files:
            raise HTTPException(404, "not_found")
        return Response(files[name], media_type=TYPES[Path(name).suffix], headers={**HEADERS, "Cache-Control": "public, max-age=31536000, immutable"})

    # ---- its requests ----

    def reply(payload: dict, status: int = 200) -> JSONResponse:
        return JSONResponse(payload, status, headers={**HEADERS, "Cache-Control": "no-store"})

    code_strikes = limits.Strikes()  # wrong sign-in codes per address

    async def body(request: Request, limit: int = 4096) -> dict:
        """Only our own page can send this header; another site's form or script cannot."""
        origin = request.headers.get("origin")
        if request.headers.get("x-r1-web") != "1" or (origin and urlparse(origin).netloc != request.headers.get("host")):
            raise HTTPException(403, "bad_origin")
        raw = await limits.read_body(request, limit)
        try:
            b = json.loads(raw or b"{}")
        except ValueError:
            b = None
        if not isinstance(b, dict):
            raise HTTPException(400, "bad_request")
        return b

    async def owner(request: Request, limit: int = 4096) -> tuple[dict, str]:
        b = await body(request, limit)
        token = request.cookies.get(cookie, "")
        if not token or store.web_session(token, now()) is None:
            raise HTTPException(401, "signed_out")
        return b, token

    def let_in(device: str | None, note: str) -> JSONResponse:
        store.audit(device, "WEB", "/login", 200, note)
        r = reply({"state": "ok"})
        r.set_cookie(cookie, store.new_web_session(device, now()), max_age=WEB_MAX, path="/", secure=secure, httponly=True, samesite="strict")
        return r

    @app.post("/web/login")
    async def login(request: Request):
        await body(request)
        if not any(not d.revoked_at and d.expires_at >= now() for d in store.devices()):
            return reply({"first": True})  # no R1 could read a QR: the page asks for the code from the server
        h = request.headers
        ip = limits.client_ip(request)
        country = h.get("cf-ipcountry", "")
        x = logins.new(ip, browser(h.get("user-agent", "")), country if re.fullmatch("[A-Z]{2}", country) else "", now())
        return reply({"secret": x["secret"], "number": x["number"], "ttl": LOGIN_TTL, "qr": qr(f"{url}/login#{x['id']}")})

    @app.post("/web/login/poll")
    async def poll(request: Request):
        x = logins.poll(str((await body(request)).get("secret") or ""), now())
        if x["state"] == "ok":
            d = store.device(x["device"])
            if d is not None and d.revoked_at is None:
                return let_in(d.id, x["browser"])
            return reply({"state": "gone"})
        return reply({"state": x["state"]})

    @app.post("/web/login/code")
    async def by_code(request: Request):
        ip = limits.client_ip(request)
        if code_strikes.blocked(ip, now()):
            raise HTTPException(429, "too_many")
        code = str((await body(request)).get("code") or "")[:40]
        if not store.redeem_web_code(code, now()):
            code_strikes.fail(ip, now())
            store.audit(None, "WEB", "/login", 403, "bad_code")
            raise HTTPException(403, "bad_code")
        return let_in(None, "code from the server")

    @app.post("/web/logout")
    async def logout(request: Request):
        await body(request)
        store.end_web_session(request.cookies.get(cookie, ""))
        r = reply({"ok": True})
        r.delete_cookie(cookie, path="/", secure=secure, httponly=True, samesite="strict")
        return r

    @app.post("/web/devices")
    async def devices(request: Request):
        await owner(request)
        t = now()
        return reply({"now": t, "devices": [
            {"id": d.id, "name": d.name, "seen": d.last_seen_at, "created": d.created_at,
             "state": "off" if d.revoked_at else "expired" if d.expires_at < t else "on"}
            for d in store.devices() if not d.revoked_at or d.revoked_at >= t - RESTORE_TTL]})

    @app.post("/web/devices/cut")
    async def cut(request: Request):
        b, token = await owner(request)
        ok = store.revoke(str(b.get("id") or ""), now(), keep_session=token)
        store.audit(str(b.get("id") or "")[:40], "WEB", "/devices/cut", 200 if ok else 404)
        return reply({"ok": ok}, 200 if ok else 404)

    @app.post("/web/devices/restore")
    async def restore(request: Request):
        b, _ = await owner(request)
        ok = store.restore(str(b.get("id") or ""), now())
        store.audit(str(b.get("id") or "")[:40], "WEB", "/devices/restore", 200 if ok else 404)
        return reply({"ok": ok}, 200 if ok else 404)

    @app.post("/web/devices/delete")
    async def delete(request: Request):
        b, _ = await owner(request)
        ok = store.forget(str(b.get("id") or ""))
        store.audit(str(b.get("id") or "")[:40], "WEB", "/devices/delete", 200 if ok else 404)
        return reply({"ok": ok}, 200 if ok else 404)

    @app.post("/web/pair")
    async def pair(request: Request):
        b, _ = await owner(request)
        code = store.new_pair_code(str(b.get("name") or "").strip()[:60] or "R1", now())
        store.audit(None, "WEB", "/pair", 200)
        return reply({"code": typed_code(url, code), "qr": qr(pair_payload(url, code, server_key.key_id))})

    @app.post("/web/pair/drop")
    async def pair_drop(request: Request):
        await owner(request)
        store.drop_pair_codes()
        return reply({"ok": True})

    @app.post("/web/status")
    async def status(request: Request):
        await owner(request)

        def ask(what):
            if what is None:
                return "off"
            try:
                return ("ok" if what.alive() else "bad") if getattr(what, "ready", True) else "off"
            except Exception:
                return "bad"

        def run() -> dict:
            if time.monotonic() - checks["at"] > 30:
                checks["v"] = {"search": ask(app.state.web), "ai": ask(app.state.chat)}
                checks["at"] = time.monotonic()
            rel, os_ = releases.current(data), osreleases.current(data)
            return {**checks["v"], "backup": backups.last(), "launcher": rel and rel["version_name"], "os": os_ and os_["version"]}

        return reply(await run_in_threadpool(run))

    # ---- contacts (contacts.py): a vCard for the R1s, gone once they all took it ----

    def contacts_view() -> dict:
        v = drop.view()
        if v is None:
            return {"drop": None}
        names = {d.id: d.name for d in store.devices()}
        t = now()
        waiting = [d.name for d in store.devices() if not d.revoked_at and d.expires_at >= t and d.id not in v["taken"]]
        return {"drop": {"cards": v["cards"], "at": v["at"], "taken": [{"name": names.get(k, "R1"), "at": a} for k, a in v["taken"].items()],
                         "waiting": waiting}}

    @app.post("/web/contacts")
    async def contacts_get(request: Request):
        await owner(request)
        return reply(contacts_view())

    @app.post("/web/contacts/put")
    async def contacts_put(request: Request):
        b, _ = await owner(request, contacts_mod.MAX_BYTES * 2)
        try:
            meta = drop.put(str(b.get("vcf") or ""), now())
        except contacts_mod.ContactsError as e:
            store.audit(None, "WEB", "/contacts/put", e.status, e.code)
            return reply({"error": e.code}, e.status)
        store.audit(None, "WEB", "/contacts/put", 200, f"cards={meta['cards']}")
        return reply(contacts_view())

    @app.post("/web/contacts/delete")
    async def contacts_delete(request: Request):
        await owner(request)
        drop.delete()
        store.audit(None, "WEB", "/contacts/delete", 200)
        return reply(contacts_view())

    @app.get("/v1/contacts")
    async def contacts_take(request: Request):
        """The waiting vCard, unless this R1 has it already ([have] — the id it imported)."""
        dev, _, k = await authed(request)
        got = drop.get()
        if got is None:
            return done(dev, request, k, {"id": None})
        meta, vcf = got
        if request.query_params.get("have", "") == meta["id"] or dev.id in meta["taken"]:
            return done(dev, request, k, {"id": meta["id"]})
        return done(dev, request, k, {"id": meta["id"], "vcf": vcf}, note=f"cards={meta['cards']}")

    @app.post("/v1/contacts/taken")
    async def contacts_taken(request: Request):
        dev, b, k = await authed(request)
        t = now()
        active = {d.id for d in store.devices() if not d.revoked_at and d.expires_at >= t}
        gone = drop.taken(dev.id, str(b.get("id") or ""), t, active)
        return done(dev, request, k, {"ok": True, "deleted": gone})

    # ---- the AI ----

    async def ai(request: Request, note, change=None) -> JSONResponse:
        """[change] what the page asked for, then answer with how things are now. The audit never gets a key."""
        b, _ = await owner(request)
        brain = app.state.ai
        if brain is None:
            raise HTTPException(404, "no_ai")
        try:
            if change is not None:
                await run_in_threadpool(change, brain, b)
                store.audit(None, "WEB", request.url.path[4:], 200, note(b))
                checks["at"] = -1e9
        except AiError as e:
            store.audit(None, "WEB", request.url.path[4:], e.status, e.code)
            return reply({"error": e.code}, e.status)
        fresh = str(b.get("check") or "")
        return reply({**await run_in_threadpool(brain.view, fresh), "server_key": crypto.b64u(server_key.spki)})

    def provider(b: dict) -> str:
        return str(b.get("provider") or "")[:20]

    @app.post("/web/ai")
    async def ai_view(request: Request):
        return await ai(request, None)

    @app.post("/web/ai/choose")
    async def ai_choose(request: Request):
        return await ai(request, lambda b: "two models" if b.get("split") is True else "one model", lambda brain, b: brain.choose(b))

    @app.post("/web/ai/connect")
    async def ai_connect(request: Request):
        def change(brain, b):
            try:
                key = crypto.open_from_page(server_key, b["box"], provider(b))
            except Exception:
                raise AiError("bad_box")
            brain.connect(provider(b), key)
        return await ai(request, provider, change)

    @app.post("/web/ai/disconnect")
    async def ai_disconnect(request: Request):
        return await ai(request, provider, lambda brain, b: brain.disconnect(provider(b)))

    # ---- the R1's side, signed and encrypted like everything it sends ----

    @app.post("/v1/web/login")
    async def r1_login(request: Request):
        dev, b, k = await authed(request)
        x = logins.seen(b.get("id"), now())
        if x is None:
            return done(dev, request, k, {"error": "login_gone"}, 404)
        return done(dev, request, k, {"number": x["number"], "browser": x["browser"], "country": x["country"]})

    @app.post("/v1/web/login/answer")
    async def r1_answer(request: Request):
        dev, b, k = await authed(request)
        ok = b.get("ok") is True
        if not logins.decide(b.get("id"), ok, dev.id, now()):
            return done(dev, request, k, {"error": "login_gone"}, 404)
        return done(dev, request, k, {"ok": True}, note="let in" if ok else "refused")
