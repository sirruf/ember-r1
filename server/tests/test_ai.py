"""The choice of the model, the providers' accounts, Claude and OpenAI (mock transports: nothing goes out)."""
import base64
import io
import json
import os
import tarfile

import httpx
import pytest
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.hkdf import HKDF
from fastapi.testclient import TestClient

from r1server import crypto
from r1server.ai import Brain, hard
from r1server.auth import b64u, b64u_decode, load_public_key
from r1server.main import create_app
from r1server.providers import turns
from r1server.store import Store
from r1server.upkeep import dump

from test_api import NOW, call, paired
from test_owner import URL, post

KEY = "sk-ant-test-0123456789-abcd"
JPG = base64.b64encode(b"\xff\xd8\xff\xe0" + b"x" * 40).decode()


class World:
    """Ollama, Claude and OpenAI in one transport. [down]: hosts that do not answer; [say]: what a model answers with."""

    def __init__(self):
        self.asked, self.down, self.say, self.signed_in = [], set(), {}, True

    def __call__(self, req: httpx.Request):
        host, path = req.url.host, req.url.path
        body = json.loads(req.content) if req.content else {}
        if host in self.down:
            raise httpx.ConnectError("down")
        if host == "api.anthropic.com":
            if req.headers["x-api-key"] != KEY:
                return httpx.Response(401, json={"error": {"type": "authentication_error"}})
            if path == "/v1/models":
                return httpx.Response(200, json={"data": [{"id": "claude-sonnet-5-5", "capabilities": {"effort": {"supported": True}}},
                                                          {"id": "claude-haiku-4-5", "capabilities": {"effort": {"supported": False}}}]})
            if path.startswith("/v1/models/"):
                return httpx.Response(200, json={})
        if host == "api.openai.com":
            if req.headers["authorization"] != "Bearer " + KEY:
                return httpx.Response(401, json={})
            if path == "/v1/models":
                return httpx.Response(200, json={"data": [{"id": i, "created": n} for n, i in enumerate(
                    ["text-embedding-3", "gpt-6-luna", "gpt-6.3-astra", "gpt-6.3-astra-2026-10-01", "gpt-realtime-2.1", "gpt-6-image"])]})
        if path == "/api/tags":
            return httpx.Response(200, json={"models": [
                {"name": "qwen:4b", "capabilities": ["completion", "tools"]}, {"name": "embed", "capabilities": ["embedding"]},
                {"name": "gemma4:31b-cloud", "remote_host": "https://ollama.com"}]})
        if path == "/api/me":
            return httpx.Response(200 if self.signed_in else 401, json={})
        if path == "/api/show":
            return httpx.Response(200, json={})
        self.asked.append((body["model"], body, dict(req.headers)))
        answer = self.say.get(body["model"], "ответ " + body["model"])
        if callable(answer):
            answer = answer(body)
        if isinstance(answer, httpx.Response):
            return answer
        if host == "api.anthropic.com":
            return httpx.Response(200, json=answer if isinstance(answer, dict) else {"stop_reason": "end_turn", "content": [{"type": "text", "text": answer}]})
        if host == "api.openai.com":
            return httpx.Response(200, json=answer if isinstance(answer, dict) else {"output": [
                {"type": "reasoning", "summary": []}, {"type": "message", "content": [{"type": "output_text", "text": answer}]}]})
        return httpx.Response(200, json={"message": answer if isinstance(answer, dict) else {"content": answer}})


@pytest.fixture
def world():
    return World()


def brain(tmp_path, world, model="gemma4:31b-cloud"):
    key = crypto.ServerKey.load_or_create(tmp_path / "server_ec.pem")
    return Brain(tmp_path / "ai.json", key, "http://ollama:11434", model, httpx.MockTransport(world))


@pytest.fixture
def site(tmp_path, monkeypatch, world):
    monkeypatch.setenv("R1_PUBLIC_URL", URL)
    store = Store(tmp_path / "r1.sqlite")
    b = brain(tmp_path, world)
    app = create_app(store=store, data_dir=str(tmp_path), clock=lambda: NOW, asr=None, chat=b, web=None, geo=None, tiles=None, router=None)
    c = TestClient(app, base_url=URL)
    assert post(c, "login/code", {"code": store.new_web_code(NOW)}).status_code == 200
    return c, store, b


def boxed(spki: str, provider: str, key: str) -> dict:
    """What app.js does with WebCrypto."""
    mine, salt, iv = ec.generate_private_key(ec.SECP256R1()), os.urandom(16), os.urandom(12)
    k = HKDF(hashes.SHA256(), 32, salt, b"r1-web key").derive(mine.exchange(ec.ECDH(), load_public_key(b64u_decode(spki))))
    eph = mine.public_key().public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)
    return {"eph": b64u(eph), "salt": b64u(salt), "iv": b64u(iv), "c": b64u(AESGCM(k).encrypt(iv, key.encode(), f"r1-web key\n{provider}".encode()))}


def q(text, **m):
    return [{"role": "user", "content": text, **m}]


def test_the_page_connects_an_account_and_chooses_a_model(site, tmp_path, world):
    c, store, _ = site
    v = post(c, "ai").json()
    assert v["split"] is False and v["all"] == {"p": "cloud", "m": "gemma4:31b-cloud"}
    assert [(p["id"], p["state"], p["models"]) for p in v["providers"]] == [
        ("local", "ok", ["qwen:4b"]), ("cloud", "ok", ["gemma4:31b-cloud"]), ("claude", "off", []), ("openai", "off", [])]
    spki = v["server_key"]
    claude = {"split": False, "all": {"p": "claude", "m": "claude-sonnet-5-5"}}
    assert post(c, "ai/choose", claude).json() == {"error": "bad_choice"}
    wrong = post(c, "ai/connect", {"provider": "claude", "box": boxed(spki, "claude", KEY[::-1])})
    assert (wrong.status_code, wrong.json()) == (400, {"error": "bad_key"})
    # a box made for another provider does not open
    assert post(c, "ai/connect", {"provider": "claude", "box": boxed(spki, "openai", KEY)}).json() == {"error": "bad_box"}
    assert post(c, "ai/connect", {"provider": "claude", "box": KEY}).json() == {"error": "bad_box"}
    r = post(c, "ai/connect", {"provider": "claude", "box": boxed(spki, "claude", KEY)})
    p = r.json()["providers"][2]
    assert p == {"id": "claude", "state": "ok", "models": ["claude-sonnet-5-5"], "last4": "abcd"} and KEY not in r.text
    assert post(c, "ai/choose", claude).json()["all"] == claude["all"]
    dev = paired(c, store)
    assert call(c, dev, "POST", "/v1/chat", {"messages": q("привет")}).json()["text"] == "ответ claude-sonnet-5-5"
    assert post(c, "ai/disconnect", {"provider": "claude"}).json() == {"error": "in_use"}
    assert post(c, "ai/choose", {"split": False, "all": {"p": "local", "m": "qwen:4b"}}).status_code == 200
    assert post(c, "ai/disconnect", {"provider": "claude"}).json()["providers"][2]["state"] == "off"
    # the key: not in the file in the clear, not in the audit, not readable by others
    assert KEY not in json.dumps([dict(x) for x in store.audit_tail()])


def test_the_key_on_the_disk(tmp_path, world):
    b = brain(tmp_path, world)
    b.connect("claude", KEY)
    b.choose({"split": False, "all": {"p": "claude", "m": "claude-sonnet-5-5"}})
    f = tmp_path / "ai.json"
    assert KEY not in f.read_text() and f.stat().st_mode & 0o077 == 0
    assert brain(tmp_path, world, "").reply(q("x"))[0] == "ответ claude-sonnet-5-5"  # after a restart
    Store(tmp_path / "r1.sqlite")
    out = io.BytesIO()
    dump(tmp_path, out)
    out.seek(0)
    assert "ai.json" not in tarfile.open(fileobj=out).getnames()
    # another server key: the account shows as refused, the server still starts
    (tmp_path / "server_ec.pem").unlink()
    assert brain(tmp_path, world).view()["providers"][2]["state"] == "denied"


def test_strangers_get_nothing(site):
    c, _, _ = site
    stranger = TestClient(c.app, base_url=URL)
    for path in ("ai", "ai/choose", "ai/connect", "ai/disconnect"):
        assert post(stranger, path).status_code == 401
        assert c.post("/web/" + path, json={}).status_code == 403  # without our own page's header


def test_no_model_yet(tmp_path, world):
    b = brain(tmp_path, world, "")
    store = Store(tmp_path / "r1.sqlite")
    c = TestClient(create_app(store=store, data_dir=str(tmp_path), clock=lambda: NOW, asr=None, chat=b, web=None, geo=None, tiles=None, router=None))
    dev = paired(c, store)
    assert call(c, dev, "POST", "/v1/chat", {"messages": q("x")}).status_code == 503
    b.choose({"split": False, "all": {"p": "local", "m": "qwen:4b"}})
    assert call(c, dev, "POST", "/v1/chat", {"messages": q("x")}).status_code == 200
    assert world.asked[-1][1]["options"]["num_ctx"] >= 16384


def test_ollama_cloud_without_a_sign_in(tmp_path, world):
    world.signed_in = False
    assert brain(tmp_path, world).models("cloud")[0] == "off"
    world.down.add("ollama")
    assert brain(tmp_path, world).models("local")[0] == "bad"


@pytest.mark.parametrize("text,big", [
    ("какая погода завтра", False), ("сколько будет 15 на 7", False), ("what's the weather", False), ("¿qué tiempo hace?", False), ("кто написал Мастера и Маргариту", False),
    ("проложи маршрут до вокзала", True), ("найди аптеку рядом", True), ("почему небо синее", True), ("why is the sky blue", True),
    ("busca un café cerca", True), ("¿por qué el cielo es azul?", True), ("а" * 201, True)])
def test_which_question_is_hard(text, big):
    assert hard(q(text)) is big
    # the same on the next step, when the last message is a tool's result
    assert hard(q(text) + [{"role": "tool", "tool_name": "web_search", "content": "маршрут почему " * 40}]) is big


def split(tmp_path, world):
    b = brain(tmp_path, world)
    b.choose({"split": True, "simple": {"p": "local", "m": "qwen:4b"}, "hard": {"p": "cloud", "m": "gemma4:31b-cloud"}})
    return b


def test_simple_and_hard(tmp_path, world):
    b = split(tmp_path, world)
    big, small = "ответ gemma4:31b-cloud", "ответ qwen:4b"
    assert b.reply(q("какая погода"))[0] == small
    assert "hard_question" in json.dumps(world.asked[-1][1]["tools"])
    assert b.reply(q("почему небо синее"))[0] == big
    assert "hard_question" not in json.dumps(world.asked[-1][1]["tools"])
    assert b.reply(q("что это", images=[JPG]))[0] == big
    # the simple model hands the question over
    world.say["qwen:4b"] = {"content": "", "tool_calls": [{"function": {"name": "hard_question", "arguments": {}}}]}
    assert b.reply(q("что лучше"))[:2] == (big, [])
    # the strong one is down: the simple one answers, and the other way round
    world.say["qwen:4b"] = small
    world.say["gemma4:31b-cloud"] = httpx.Response(500)
    assert b.reply(q("почему небо синее"))[0] == small
    world.say = {"qwen:4b": httpx.Response(500)}
    assert b.reply(q("какая погода"))[0] == big
    world.say["gemma4:31b-cloud"] = httpx.Response(500)
    with pytest.raises(httpx.HTTPStatusError):
        b.reply(q("какая погода"))


HISTORY = [{"role": "user", "content": "что на фото", "images": [JPG]}, {"role": "assistant", "content": "Кот."},
           {"role": "user", "content": "поставь два будильника"},
           {"role": "assistant", "content": "", "tool_calls": [{"function": {"name": "set_alarm", "arguments": {"time": "07:00"}}},
                                                               {"function": {"name": "set_alarm", "arguments": {"time": "08:00"}}}]},
           {"role": "tool", "tool_name": "set_alarm", "content": "ok 07:00"}]


def test_every_call_has_a_result():
    t = turns(HISTORY)
    assert [x[0] for x in t] == ["user", "assistant", "user", "calls"]
    assert [(c[0], c[3]) for c in t[3][1]] == [("call_0", "ok 07:00"), ("call_1", "нет ответа")]


def test_claude(tmp_path, world):
    b = brain(tmp_path, world)
    b.connect("claude", KEY)
    b.choose({"split": False, "all": {"p": "claude", "m": "claude-sonnet-5-5"}})
    world.say["claude-sonnet-5-5"] = {"stop_reason": "tool_use", "content": [
        {"type": "text", "text": "отклонённое"}, {"type": "fallback"}, {"type": "thinking", "thinking": ""}, {"type": "text", "text": "Готово. "},
        {"type": "tool_use", "id": "toolu_1", "name": "set_volume", "input": {"percent": 5}}, {"type": "tool_use", "id": "toolu_2", "name": "rm_rf", "input": {}}]}
    text, calls, _ = b.reply(HISTORY, True, ["Зовут Аня"], "", "", (), "", "ru")
    assert text == "Готово." and calls == [{"name": "set_volume", "arguments": {"percent": 5}}]
    _, sent, head = world.asked[-1]
    assert head["anthropic-version"] == "2026-10-21" and sent["fallbacks"] == "default" and "temperature" not in sent
    assert sent["system"][0]["cache_control"] and "Аня" not in sent["system"][0]["text"] and "Аня" in sent["system"][1]["text"]
    m = sent["messages"]
    assert [x["role"] for x in m] == ["user", "assistant", "user", "assistant", "user"]
    assert m[0]["content"][0]["source"] == {"type": "base64", "media_type": "image/jpeg", "data": JPG}
    assert [x["id"] for x in m[3]["content"]] == [x["tool_use_id"] for x in m[4]["content"]] == ["call_0", "call_1"]
    assert all({"name", "description", "input_schema"} == set(t) for t in sent["tools"])
    world.say["claude-sonnet-5-5"] = {"stop_reason": "refusal", "content": []}
    assert "отказалась" in b.reply(q("x"))[0]
    world.say["claude-sonnet-5-5"] = '{"summary": "s", "facts": []}'
    assert b.json("сожми", {"type": "object"}) == {"summary": "s", "facts": []}
    assert world.asked[-1][1]["output_config"]["format"]["type"] == "json_schema"
    assert b.alive()


def test_openai(tmp_path, world):
    b = brain(tmp_path, world)
    b.connect("openai", KEY)
    assert b.models("openai") == ("ok", ["gpt-6.3-astra", "gpt-6-luna"])
    b.choose({"split": False, "all": {"p": "openai", "m": "gpt-6-luna"}})

    def answer(body):
        if "reasoning" in body:
            return httpx.Response(400, json={"error": {"message": "Unsupported parameter: reasoning.effort"}})
        return {"output": [{"type": "message", "content": [{"type": "output_text", "text": "Сейчас."}]},
                           {"type": "function_call", "call_id": "c", "name": "set_volume", "arguments": '{"percent": 5}'},
                           {"type": "function_call", "call_id": "d", "name": "set_volume", "arguments": '{"perc'}]}
    world.say["gpt-6-luna"] = answer
    text, calls, _ = b.reply(HISTORY)
    assert text == "Сейчас." and calls == [{"name": "set_volume", "arguments": {"percent": 5}}]
    sent = world.asked[-1][1]
    assert sent["store"] is False and all(t["type"] == "function" and t["strict"] is False and "name" in t for t in sent["tools"])
    assert sent["input"][0]["content"][1] == {"type": "input_image", "image_url": "data:image/jpeg;base64," + JPG}
    assert [x.get("type") for x in sent["input"][-4:]] == ["function_call", "function_call", "function_call_output", "function_call_output"]
    assert json.loads(sent["input"][-4]["arguments"]) == {"time": "07:00"}
    world.say["gpt-6-luna"] = {"output": [{"type": "message", "content": [{"type": "refusal", "refusal": "no"}]}]}
    assert "отказалась" in b.reply(q("x"))[0]
