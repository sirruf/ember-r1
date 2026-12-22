"""Map tiles: slimming real OpenMapTiles data (tests/data, © OpenStreetMap contributors) and the encrypted endpoint."""
import base64
import gzip
import json
from pathlib import Path

import httpx
from fastapi.testclient import TestClient

from r1server.main import create_app
from r1server.speech import FakeAsr
from r1server.store import Store
from r1server.tiles import KEEP, Tiles, _fields, slim
from test_api import NOW, call, paired

RAW = (Path(__file__).parent / "data" / "tile_14_8700_5450.pbf").read_bytes()


def layers(tile: bytes) -> dict[str, tuple[list[str], int]]:
    out = {}
    for f, _, x in _fields(tile):
        if f == 3:
            name = keys = None
            ks, n = [], 0
            for g, _, y in _fields(x):
                if g == 1:
                    name = y.decode()
                elif g == 3:
                    ks.append(y.decode())
                elif g == 2:
                    n += 1
            out[name] = (ks, n)
    return out


def test_slim_keeps_what_the_r1_draws():
    before, after = layers(RAW), layers(slim(RAW, "ru"))
    assert "housenumber" in before and "housenumber" not in after and "mountain_peak" not in after
    assert set(after) <= set(KEEP)
    for name, (keys, n) in after.items():
        assert not [k for k in keys if k.startswith("name:")], name
        if name != "poi":
            assert n == before[name][1], name  # every feature stays; only fields go
    assert len(slim(RAW, "ru")) < len(RAW) * 0.8


def _tiles(tmp_path, seen):
    def handler(req: httpx.Request):
        seen.append(str(req.url))
        if req.url.path == "/planet":
            return httpx.Response(200, json={"tiles": ["https://t.test/planet/v1/{z}/{x}/{y}.pbf"]})
        return httpx.Response(200, content=RAW)
    return Tiles(tmp_path / "tiles", "https://t.test/planet", transport=httpx.MockTransport(handler))


def test_tiles_are_cached_by_version_and_language(tmp_path):
    seen = []
    t = _tiles(tmp_path, seen)
    a = t.get(14, 8700, 5450, "es")
    assert t.get(14, 8700, 5450, "es") == a and len(seen) == 2  # tilejson + one tile
    assert (tmp_path / "tiles" / "v1" / "es" / "14" / "8700" / "5450.mvt").exists()
    t.get(14, 8700, 5450, "ru")
    assert len(seen) == 3
    for bad in ((15, 0, 0), (2, 4, 0), (-1, 0, 0)):
        try:
            t.get(*bad)
            assert False
        except ValueError:
            pass


def test_endpoint_sends_gzip_tiles_inside_the_encrypted_body(tmp_path):
    seen = []
    store = Store(tmp_path / "r1.sqlite")
    client = TestClient(create_app(store=store, data_dir=str(tmp_path), clock=lambda: NOW, asr=FakeAsr(), chat=None,
                                   web=None, geo=None, tiles=_tiles(tmp_path, seen)))
    dev = paired(client, store)
    r = call(client, dev, "POST", "/v1/map/tiles", {"tiles": [[14, 8700, 5450], [3, 9, 0]], "lang": "en"})
    assert r.status_code == 200, r.json()
    got = r.json()["tiles"]
    assert got["3/9/0"] is None
    assert gzip.decompress(base64.b64decode(got["14/8700/5450"])) == slim(RAW, "en")
    rows = [x for x in store.audit_tail() if x["path"] == "/v1/map/tiles"]
    assert rows and "8700" not in json.dumps(rows, default=str)
    for bad in ({"tiles": []}, {"tiles": [[1, 2]] }, {"tiles": [[1, 0, 0]] * 13}, {"tiles": [["1", 0, 0]]}):
        assert call(client, dev, "POST", "/v1/map/tiles", bad).status_code == 400
