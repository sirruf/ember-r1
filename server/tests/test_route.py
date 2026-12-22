"""Routes: OSRM (a mock transport here) and the encrypted endpoint."""
import httpx
from fastapi.testclient import TestClient

from r1server.main import create_app
from r1server.route import Router, step_text, thin
from r1server.speech import FakeAsr
from r1server.store import Store
from test_api import NOW, call, paired

OSRM = {"code": "Ok", "routes": [{"distance": 1142.9, "duration": 914.6,
        "geometry": {"coordinates": [[37.6173, 55.7558], [37.61, 55.754], [37.605, 55.752]]},
        "legs": [{"steps": [
            {"maneuver": {"type": "depart", "modifier": "left"}, "name": "Тверская улица", "distance": 102},
            {"maneuver": {"type": "turn", "modifier": "right"}, "name": "", "distance": 63},
            {"maneuver": {"type": "roundabout", "exit": 2}, "name": "Арбат", "distance": 200},
            {"maneuver": {"type": "arrive"}, "name": "", "distance": 0}]}]}]}


def _router(seen, reply=OSRM):
    def handler(req: httpx.Request):
        seen.append(req)
        return httpx.Response(200, json=reply)
    return Router("https://osrm.test", transport=httpx.MockTransport(handler))


def test_route_asks_osrm_and_speaks_the_steps():
    seen = []
    r = _router(seen).route([55.7558, 37.6173], [55.752, 37.605], "foot", "ru")
    assert seen[0].url.path == "/routed-foot/route/v1/foot/37.617300,55.755800;37.605000,55.752000"
    assert seen[0].headers["user-agent"].startswith("ember-r1")
    assert r["distance_m"] == 1143 and r["duration_s"] == 915 and r["points"][0] == [55.7558, 37.6173]
    assert r["steps"] == ["Начало: Тверская улица, 100 м", "Поверни направо, 60 м", "На кольце съезд 2 на Арбат", "Прибытие"]
    assert _router([]).route([1, 2], [3, 4], "car", "es")["steps"][1] == "Gira a la derecha, 60 m"


def test_bad_input_and_no_route():
    for frm, mode in (([91, 0], "foot"), ([0, 0], "plane")):
        try:
            _router([]).route(frm, [0, 0], mode)
            assert False
        except ValueError:
            pass
    assert _router([], {"code": "NoRoute", "routes": []}).route([0, 0], [1, 1]) == {"error": "no_route"}


def test_thin_keeps_the_ends():
    pts = [[i, i] for i in range(1000)]
    t = thin(pts, 100)
    assert len(t) <= 101 and t[0] == [0, 0] and t[-1] == [999, 999]


def test_endpoint(tmp_path):
    store = Store(tmp_path / "r1.sqlite")
    client = TestClient(create_app(store=store, data_dir=str(tmp_path), clock=lambda: NOW, asr=FakeAsr(), chat=None,
                                   web=None, geo=None, tiles=None, router=_router([])))
    dev = paired(client, store)
    r = call(client, dev, "POST", "/v1/map/route", {"from": [55.7558, 37.6173], "to": [55.752, 37.605], "mode": "bike", "lang": "en"})
    assert r.status_code == 200, r.json()
    assert r.json()["steps"][0] == "Start: Тверская улица, 100 m"
    rows = [x for x in store.audit_tail() if x["path"] == "/v1/map/route"]
    assert rows and "55.75" not in str(rows)
    assert call(client, dev, "POST", "/v1/map/route", {"from": [1, 2], "to": [3], "mode": "foot"}).status_code == 400
    assert call(client, dev, "POST", "/v1/map/route", {"from": [1, 2], "to": [3, 4], "mode": "boat"}).status_code == 400


def test_map_tools_by_launcher_version():
    from r1server import chat as c
    v1 = {t["function"]["name"] for t in c.FEATURE_TOOLS["map"]}
    v2 = {t["function"]["name"] for t in c.FEATURE_TOOLS["map2"]}
    v3 = {t["function"]["name"] for t in c.FEATURE_TOOLS["map3"]}
    assert v1 == {"map_show"} and v2 == {"map_show", "map_route"}
    assert v3 == v2 | {"place_save", "place_list", "place_delete"} and "place_save" in c.TOOL_NAMES
    assert "map_route" in c.TOOL_NAMES and "map_route" not in c.SERVER_TOOL_NAMES
