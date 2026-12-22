"""Places for the assistant: Nominatim (a mock transport here) and the chat loop around it."""
import json

import httpx
from fastapi.testclient import TestClient

from r1server.chat import OllamaChat
from r1server.geo import Geo, dist_bearing
from r1server.main import create_app
from r1server.speech import FakeAsr
from r1server.store import Store
from test_api import NOW, call, paired

REVERSE = {"name": "", "address": {"road": "Тверская улица", "house_number": "7", "suburb": "Тверской", "city": "Москва",
                                   "state": "Москва", "country": "Россия"}}


def _geo(seen, reply):
    def handler(req: httpx.Request):
        seen.append(req)
        return httpx.Response(200, json=reply(req))
    clock = [0.0]
    slept = []
    g = Geo("https://nominatim.test", transport=httpx.MockTransport(handler), clock=lambda: clock[0],
            sleep=lambda s: (slept.append(s), clock.__setitem__(0, clock[0] + s)))
    return g, slept


def test_lookup_makes_an_address_rounds_and_caches():
    seen = []
    g, slept = _geo(seen, lambda r: REVERSE)
    assert g.lookup(55.757812, 37.611234) == "Тверская улица 7, Тверской, Москва, Россия"
    assert g.lookup(55.75779, 37.61121) == "Тверская улица 7, Тверской, Москва, Россия"  # same ~10 m cell: cached
    assert len(seen) == 1
    q = seen[0].url.params
    assert q["lat"] == "55.7578" and q["lon"] == "37.6112" and seen[0].headers["user-agent"].startswith("ember-r1")
    g.lookup(59.93, 30.31)
    assert len(seen) == 2 and slept  # one request a second


def test_lookup_refuses_bad_coordinates():
    g, _ = _geo([], lambda r: REVERSE)
    for bad in ((91, 0), (0, 200), (float("nan"), 0), ("x", 0)):
        try:
            g.lookup(*bad)
            assert False, bad
        except ValueError:
            pass


def test_search_near_a_point_sorts_by_distance():
    seen = []
    g, _ = _geo(seen, lambda r: [{"display_name": "Аптека дальняя", "lat": "55.770", "lon": "37.611"},
                                 {"display_name": "Аптека рядом", "lat": "55.759", "lon": "37.611"}])
    out = g.search("аптека", 55.7578, 37.6112)
    assert out.splitlines()[0].startswith("1. Аптека рядом — 130 м, на север")
    assert seen[0].url.params["bounded"] == "1"
    assert g.search(" ") == "ошибка: пустой запрос"


def test_distance():
    m, deg = dist_bearing(55.0, 37.0, 56.0, 37.0)
    assert 111_000 < m < 111_400 and deg == 0


def test_chat_runs_place_lookup_on_the_server(tmp_path):
    seen = []

    def ollama(req: httpx.Request):
        body = json.loads(req.content)
        seen.append(body)
        if body["messages"][-1]["role"] == "tool":
            return httpx.Response(200, json={"message": {"content": "Ты на Тверской, 7."}})
        return httpx.Response(200, json={"message": {"content": "", "tool_calls": [
            {"function": {"name": "place_lookup", "arguments": {"lat": 55.7578, "lon": 37.6112}}}]}})

    class FakeGeo:
        def lookup(self, lat, lon, lang="ru"):
            assert lang == "en"
            return "Tverskaya 7, Moscow"

    store = Store(tmp_path / "r1.sqlite")
    client = TestClient(create_app(store=store, data_dir=str(tmp_path), clock=lambda: NOW, asr=FakeAsr(),
                                   chat=OllamaChat("http://o", "m", transport=httpx.MockTransport(ollama)), web=None, geo=FakeGeo()))
    dev = paired(client, store)
    r = call(client, dev, "POST", "/v1/chat", {"messages": [{"role": "user", "content": "где я"}], "features": ["location"], "lang": "en"})
    assert r.status_code == 200, r.json()
    assert r.json()["text"] == "Ты на Тверской, 7." and r.json()["notes"] == ["[geo] Tverskaya 7, Moscow"]
    names = {t["function"]["name"] for t in seen[0]["tools"]}
    assert {"device_location", "place_lookup", "place_search"} <= names and "web_search" not in names


def test_device_location_only_with_the_feature(tmp_path):
    seen = []

    def ollama(req: httpx.Request):
        seen.append(json.loads(req.content))
        return httpx.Response(200, json={"message": {"content": "ok"}})

    store = Store(tmp_path / "r1.sqlite")
    client = TestClient(create_app(store=store, data_dir=str(tmp_path), clock=lambda: NOW, asr=FakeAsr(),
                                   chat=OllamaChat("http://o", "m", transport=httpx.MockTransport(ollama)), web=None, geo=None))
    dev = paired(client, store)
    call(client, dev, "POST", "/v1/chat", {"messages": [{"role": "user", "content": "x"}]})
    names = {t["function"]["name"] for t in seen[0]["tools"]}
    assert "device_location" not in names and "place_lookup" not in names
