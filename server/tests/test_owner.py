import json

import pytest
from fastapi.testclient import TestClient

from r1server.main import create_app
from r1server.owner import browser, page_lang, typed_code
from r1server.store import WEB_IDLE, WEB_MAX, Store

from test_api import NOW, Device, call, paired

URL = "https://r1.example.org"
WEB = {"X-R1-Web": "1", "User-Agent": "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) Chrome/140 Safari/537", "CF-IPCountry": "US"}


@pytest.fixture
def env(tmp_path, monkeypatch):
    monkeypatch.setenv("R1_PUBLIC_URL", URL)
    clock = {"t": NOW}
    store = Store(tmp_path / "r1.sqlite")
    app = create_app(store=store, data_dir=str(tmp_path), clock=lambda: clock["t"], asr=None, chat=None, web=None, geo=None, tiles=None, router=None)
    new = lambda: TestClient(app, base_url=URL)
    return new, store, clock


def post(c, path, body=None, **h):
    return c.post("/web/" + path, json=body or {}, headers={**WEB, **h})


def login_id(monkeypatch_calls):
    return monkeypatch_calls[-1].split("/login#")[1]


@pytest.fixture
def qrs(monkeypatch):
    """What the page's QRs say."""
    seen = []
    from r1server import owner
    monkeypatch.setattr(owner, "qr", lambda text: seen.append(text) or {"size": 1, "path": ""})
    return seen


def let_in(new, dev, qrs):
    c = new()
    x = post(c, "login").json()
    assert call(c, dev, "POST", "/v1/web/login", {"id": login_id(qrs)}).json()["number"] == x["number"]
    assert call(c, dev, "POST", "/v1/web/login/answer", {"id": login_id(qrs), "ok": True}).status_code == 200
    r = post(c, "login/poll", {"secret": x["secret"]})
    assert r.json()["state"] == "ok"
    return c, r


def test_the_r1_lets_the_browser_in(env, qrs):
    new, store, _ = env
    dev = paired(new(), store)
    c = new()
    assert post(c, "devices").status_code == 401
    x = post(c, "login").json()
    assert qrs[-1].startswith(URL + "/login#") and x["secret"] not in qrs[-1] and 10 <= x["number"] <= 99
    assert post(c, "login/poll", {"secret": x["secret"]}).json() == {"state": "wait"}
    # an answer before the person could see the number is not taken
    assert call(c, dev, "POST", "/v1/web/login/answer", {"id": login_id(qrs), "ok": True}).status_code == 404
    info = call(c, dev, "POST", "/v1/web/login", {"id": login_id(qrs)}).json()
    assert info == {"number": x["number"], "browser": "Chrome · macOS", "country": "US"}
    assert post(c, "login/poll", {"secret": x["secret"]}).json() == {"state": "seen"}
    # the id, which anyone near the screen can read, opens nothing
    assert post(new(), "login/poll", {"secret": login_id(qrs)}).json() == {"state": "gone"}
    call(c, dev, "POST", "/v1/web/login/answer", {"id": login_id(qrs), "ok": True})
    r = post(c, "login/poll", {"secret": x["secret"]})
    cookie = r.headers["set-cookie"]
    assert r.json() == {"state": "ok"} and cookie.startswith("__Host-r1=")
    assert all(w in cookie for w in ("HttpOnly", "Secure", "SameSite=strict", "Path=/"))
    assert [d["id"] for d in post(c, "devices").json()["devices"]] == [dev.id]
    # once: the same secret does not make a second session
    assert post(new(), "login/poll", {"secret": x["secret"]}).json() == {"state": "gone"}
    assert post(c, "logout").status_code == 200
    assert post(c, "devices").status_code == 401


def test_refused_expired_and_unsigned(env, qrs):
    new, store, clock = env
    dev = paired(new(), store)
    c = new()
    x = post(c, "login").json()
    call(c, dev, "POST", "/v1/web/login", {"id": login_id(qrs)})
    call(c, dev, "POST", "/v1/web/login/answer", {"id": login_id(qrs), "ok": False})
    assert post(c, "login/poll", {"secret": x["secret"]}).json() == {"state": "no"}
    x = post(c, "login").json()
    assert c.post("/v1/web/login", json={"id": login_id(qrs)}).status_code == 401
    clock["t"] += 121
    assert call(c, dev, "POST", "/v1/web/login", {"id": login_id(qrs)}, ts=clock["t"]).status_code == 404
    assert post(c, "login/poll", {"secret": x["secret"]}).json() == {"state": "gone"}
    assert "set-cookie" not in post(c, "login/poll", {"secret": ""}).headers


def test_only_our_own_page_can_ask(env, qrs):
    new, store, _ = env
    c, _ = let_in(new, paired(new(), store), qrs)
    assert c.post("/web/devices", json={}).status_code == 403
    assert post(c, "devices", Origin="https://evil.example").status_code == 403
    assert post(c, "devices", Origin=URL).status_code == 200
    assert c.post("/web/devices", content="[1]", headers=WEB).status_code == 400
    for i in range(25):
        last = post(new(), "login", **{"CF-Connecting-IP": "203.0.113.5"}).status_code
    assert last == 429 and post(new(), "login", **{"CF-Connecting-IP": "203.0.113.6"}).status_code == 200


def test_a_session_ends(env, qrs):
    new, store, clock = env
    c, _ = let_in(new, paired(new(), store), qrs)
    clock["t"] += WEB_IDLE - 10
    assert post(c, "devices").status_code == 200
    clock["t"] += WEB_IDLE + 1
    assert post(c, "devices").status_code == 401
    tok = store.new_web_session(None, NOW)
    for h in range(0, WEB_MAX + 1, 3600):
        assert store.web_session(tok, NOW + h)
    assert store.web_session(tok, NOW + WEB_MAX + 1) is None


def test_the_code_from_the_server(env):
    new, store, clock = env
    code = store.new_web_code(NOW)
    c = new()
    assert post(c, "login/code", {"code": code.lower().replace("-", " ")}).json() == {"state": "ok"}
    assert post(c, "devices").status_code == 200
    assert post(new(), "login/code", {"code": code}).status_code == 403  # once
    code = store.new_web_code(NOW)
    guess = {"CF-Connecting-IP": "198.51.100.3"}
    for _ in range(5):
        assert post(new(), "login/code", {"code": "AAAAA-AAAAA"}, **guess).status_code == 403
    assert post(new(), "login/code", {"code": code}, **guess).status_code == 429  # this address waits after five wrong ones
    assert post(new(), "login/code", {"code": code}, **{"CF-Connecting-IP": "203.0.113.9"}).json() == {"state": "ok"}
    code = store.new_web_code(NOW)
    clock["t"] += 601
    assert post(new(), "login/code", {"code": code}).status_code == 403
    # a pairing code is not a sign-in code, nor the other way round
    assert post(new(), "login/code", {"code": store.new_pair_code("x", clock["t"])}).status_code == 403


def test_cutting_off_an_r1_and_letting_it_back(env, qrs):
    new, store, clock = env
    dev = paired(new(), store)
    mine, _ = let_in(new, dev, qrs)
    other, _ = let_in(new, dev, qrs)
    assert post(mine, "devices/cut", {"id": dev.id}).json() == {"ok": True}
    assert call(mine, dev, "GET", "/v1/me").status_code == 403
    assert post(other, "devices").status_code == 401  # let in by the lost R1
    assert post(mine, "devices").json()["devices"][0]["state"] == "off"
    assert post(mine, "devices/restore", {"id": dev.id}).status_code == 200
    assert call(mine, dev, "GET", "/v1/me").status_code == 200
    post(mine, "devices/cut", {"id": dev.id})
    assert post(mine, "devices/cut", {"id": "r1_nobody"}).status_code == 404
    assert store.restore(dev.id, NOW + 8 * 86400) is False


def test_a_cut_off_r1_cannot_let_in(env, qrs):
    new, store, _ = env
    dev = paired(new(), store)
    c = new()
    x = post(c, "login").json()
    call(c, dev, "POST", "/v1/web/login", {"id": login_id(qrs)})
    call(c, dev, "POST", "/v1/web/login/answer", {"id": login_id(qrs), "ok": True})
    store.revoke(dev.id)
    assert post(c, "login/poll", {"secret": x["secret"]}).json() == {"state": "gone"}


def test_pairing_a_new_r1_from_the_page(env, qrs):
    new, store, _ = env
    c, _ = let_in(new, paired(new(), store), qrs)
    x = post(c, "pair", {"name": "Second"}).json()
    q = json.loads(qrs[-1])
    assert q["url"] == URL and x["code"] == q["code"] + "@r1.example.org"
    d = Device()
    assert c.post("/v1/pair", json={"code": q["code"], "public_key": d.spki()}).status_code == 201
    assert [v["name"] for v in post(c, "devices").json()["devices"]] == ["R1 test", "Second"]
    post(c, "pair")
    code = json.loads(qrs[-1])["code"]
    post(c, "pair/drop")
    assert c.post("/v1/pair", json={"code": code, "public_key": Device().spki()}).status_code == 403


def test_status_and_the_page(env, qrs):
    new, store, _ = env
    c, _ = let_in(new, paired(new(), store), qrs)
    assert post(c, "status").json() == {"search": "off", "ai": "off", "backup": None, "launcher": None, "os": None}
    for lang, word in (("ru-RU,ru;q=0.9", "Вход с R1"), ("es-MX", "Entrar con el R1"), ("de", "Sign in with the R1")):
        r = c.get("/", headers={"Accept-Language": lang})
        assert r.status_code == 200 and word in r.text and "{{" not in r.text and "<!--texts" not in r.text
        assert "script-src 'self'" in r.headers["content-security-policy"]
    for f in ("app.js", "app.css", "tektur_800.woff"):
        assert c.get("/ui/" + f).status_code == 200
    assert c.get("/ui/index.html").status_code == 404 and c.get("/ui/..%2fowner.py").status_code == 404


def test_a_new_server_asks_for_its_code(env, qrs):
    new, store, _ = env
    c = new()
    assert post(c, "login").json() == {"first": True} and not qrs
    assert post(c, "login/code", {"code": store.new_web_code(NOW)}).status_code == 200
    assert post(c, "devices").json()["devices"] == []
    dev = paired(new(), store)
    assert "secret" in post(new(), "login").json()
    store.revoke(dev.id, NOW)  # the only R1 is cut off: it could not let anyone in
    assert post(new(), "login").json() == {"first": True}


def test_deleting_a_cut_off_r1(env, qrs):
    new, store, clock = env
    dev, old, older = (paired(new(), store) for _ in range(3))
    c, _ = let_in(new, dev, qrs)
    assert post(c, "devices/delete", {"id": old.id}).status_code == 404  # still has access: cut it off first
    for d in (old, older):
        post(c, "devices/cut", {"id": d.id})
    assert post(c, "devices/delete", {"id": old.id}).json() == {"ok": True}
    assert [d["id"] for d in post(c, "devices").json()["devices"]] == [dev.id, older.id]
    assert post(c, "devices/restore", {"id": old.id}).status_code == 404
    assert call(new(), old, "GET", "/v1/me").status_code in (401, 403)
    store.forget_old(clock["t"] + 6 * 86400)
    assert store.device(older.id)
    store.forget_old(clock["t"] + 8 * 86400)
    assert store.device(older.id) is None and store.device(dev.id)


def test_small_things():
    assert browser("Mozilla/5.0 (iPhone; CPU iPhone OS 20_0 like Mac OS X) Version/20 Safari/604") == "Safari · iPhone"
    assert browser("curl/8") == "" and page_lang("fr, es;q=0.5") == "es"
    assert typed_code(URL, "R1P-A") == "R1P-A@r1.example.org"


def test_terminal_commands(tmp_path, monkeypatch, capsys):
    from r1server import cli, i18n
    monkeypatch.setenv("R1_DATA", str(tmp_path))
    monkeypatch.setenv("R1_PUBLIC_URL", URL)
    dev = paired(TestClient(create_app(data_dir=str(tmp_path), clock=lambda: NOW, asr=None, chat=None, web=None, geo=None, tiles=None, router=None)), Store(tmp_path / "r1.sqlite"))
    for lang in i18n.TEXTS:
        monkeypatch.setenv("R1_LANG", lang)
        for args, code in ((["pair", "R1"], 0), (["login"], 0), (["devices"], 0), (["revoke", "nobody"], 1), (["release", "show"], 0), (["os", "show"], 0), (["audit"], 0)):
            assert cli.main(args) == code, (lang, args)
        out = capsys.readouterr().out
        assert "@r1.example.org" in out and dev.id in out and "{" not in out.replace('{"v"', "")
