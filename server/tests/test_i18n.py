import json
import re

import httpx
from fastapi.testclient import TestClient

from r1server.chat import OllamaChat, system_prompt
from r1server.i18n import TEXTS, norm
from r1server.main import create_app
from r1server.speech import FakeAsr
from r1server.store import Store

from test_api import NOW, call, paired


def test_every_language_has_the_same_texts():
    assert set(TEXTS) == {"ru", "en", "es"}
    ru = TEXTS["ru"]
    for lang, d in TEXTS.items():
        assert d.keys() == ru.keys(), lang
        for k, v in d.items():
            assert type(v) is type(ru[k]) and (v or k in ("chat.lang", "compact.lang") and lang == "ru"), (lang, k)
            if isinstance(v, (list, dict)):
                assert len(v) == len(ru[k])
            else:
                assert set(re.findall(r"{\w+}", v)) == set(re.findall(r"{\w+}", ru[k])), (lang, k)
    assert (norm("es"), norm("de"), norm(None, ""), norm(["es"])) == ("es", "ru", "", "ru")


def test_the_prompt_names_the_language_only_when_it_is_not_russian():
    assert system_prompt() == system_prompt(lang="ru")
    assert "en español" in system_prompt(lang="es") and "in English" in system_prompt(lang="en")


def test_spanish_goes_through_the_chat(tmp_path):
    seen = []

    def ollama(req: httpx.Request):
        seen.append(json.loads(req.content))
        if seen[-1].get("format") == "json":
            return httpx.Response(200, json={"message": {"content": json.dumps({"summary": "s", "facts": []})}})
        if seen[-1]["messages"][-1]["role"] == "tool":
            return httpx.Response(200, json={"message": {"content": "No lo sé."}})
        return httpx.Response(200, json={"message": {"content": "", "tool_calls": [
            {"function": {"name": "web_search", "arguments": {"query": "tiempo"}}}]}})

    class Broken:
        def search(self, q, lang=""):
            raise TimeoutError

    store = Store(tmp_path / "r1.sqlite")
    client = TestClient(create_app(store=store, data_dir=str(tmp_path), clock=lambda: NOW, asr=FakeAsr(),
                                   chat=OllamaChat("http://o", "m", transport=httpx.MockTransport(ollama)), web=Broken(), geo=None))
    dev = paired(client, store)
    q = [{"role": "user", "content": "¿qué tiempo hace?"}]
    r = call(client, dev, "POST", "/v1/chat", {"messages": q, "lang": "es"})
    assert r.json()["notes"] == ["[search] la búsqueda no respondió"]
    assert "en español" in seen[0]["messages"][0]["content"]
    call(client, dev, "POST", "/v1/chat/compact", {"messages": q, "lang": "es"})
    assert "idioma de la conversación" in seen[-1]["messages"][0]["content"]
    call(client, dev, "POST", "/v1/recording/summary", {"text": "hola", "lang": "es"})
    assert "en español" in seen[-1]["messages"][0]["content"]
