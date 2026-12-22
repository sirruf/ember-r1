"""Map tiles for the R1: OpenMapTiles vector tiles from OpenFreeMap (https://openfreemap.org, data © OpenStreetMap
contributors), fetched by the server, slimmed and cached on disk.

The R1 never talks to the tile host: the request goes encrypted to us (Cloudflare sees only the path /v1/map/tiles,
not which tiles), and OpenFreeMap sees the server. Slimming keeps the layers and fields the R1 draws and one name in the
device's language — a city-centre tile goes from ~400 KB to a fraction of it.
"""
from __future__ import annotations

import os
import threading
import time
from pathlib import Path

import httpx

UA = "ember-r1/0.1 (map tiles)"
TILEJSON = "https://tiles.openfreemap.org/planet"
MAX_Z = 14

# layer → fields kept (besides the localized "name")
KEEP = {
    "water": {"class"}, "waterway": {"class", "brunnel"}, "landcover": {"class"}, "landuse": {"class"},
    "park": {"class"}, "building": set(), "transportation": {"class", "brunnel", "ramp"},
    "transportation_name": {"class", "ref"}, "place": {"class", "rank"}, "water_name": {"class"},
    "poi": {"class", "subclass", "rank"}, "boundary": {"admin_level", "maritime", "disputed"},
    "aeroway": {"class"},
}
NAMED = {"park", "transportation_name", "place", "water_name", "poi"}
POI_MAX_RANK = 15  # OpenMapTiles ranks POIs inside each tile; more than that is clutter on a 3-inch screen


# --- protobuf, just enough for MVT ---------------------------------------------------------------------------

def _varint(b: bytes, i: int) -> tuple[int, int]:
    r = s = 0
    while True:
        c = b[i]
        i += 1
        r |= (c & 0x7F) << s
        s += 7
        if c < 0x80:
            return r, i


def _fields(b: bytes):
    i, n = 0, len(b)
    while i < n:
        k, i = _varint(b, i)
        f, w = k >> 3, k & 7
        if w == 2:
            ln, i = _varint(b, i)
            yield f, w, b[i:i + ln]
            i += ln
        elif w == 0:
            v, i = _varint(b, i)
            yield f, w, v
        elif w == 5:
            yield f, w, b[i:i + 4]
            i += 4
        elif w == 1:
            yield f, w, b[i:i + 8]
            i += 8
        else:
            raise ValueError("wire type")


def _enc_varint(v: int) -> bytes:
    out = bytearray()
    while True:
        c = v & 0x7F
        v >>= 7
        if v:
            out.append(c | 0x80)
        else:
            out.append(c)
            return bytes(out)


def _key(f: int, w: int) -> bytes:
    return _enc_varint(f << 3 | w)


def _bytes(f: int, data: bytes) -> bytes:
    return _key(f, 2) + _enc_varint(len(data)) + data


def _packed(b: bytes) -> list[int]:
    out, i = [], 0
    while i < len(b):
        v, i = _varint(b, i)
        out.append(v)
    return out


def _value_str(v: bytes) -> str | None:
    for f, w, x in _fields(v):
        if f == 1 and w == 2:
            return x.decode("utf-8", "replace")
    return None


def _value_int(v: bytes) -> int | None:
    for f, w, x in _fields(v):
        if w == 0 and f in (4, 5):
            return x
        if w == 0 and f == 6:
            return (x >> 1) ^ -(x & 1)
    return None


def slim_layer(layer: bytes, lang: str) -> bytes | None:
    name = None
    keys: list[str] = []
    values: list[bytes] = []
    feats: list[bytes] = []
    extent, version = 4096, 2
    for f, w, x in _fields(layer):
        if f == 1:
            name = x.decode()
        elif f == 3:
            keys.append(x.decode())
        elif f == 4:
            values.append(x)
        elif f == 2:
            feats.append(x)
        elif f == 5 and w == 0:
            extent = x
        elif f == 15 and w == 0:
            version = x
    if name not in KEEP:
        return None
    keep = KEEP[name]
    pref = [f"name:{lang}", "name:latin", "name"] if lang else ["name"]
    if lang in ("ru",):
        pref = ["name:ru", "name", "name:latin"]
    out_keys: list[str] = []
    out_vals: list[bytes] = []
    kidx: dict[str, int] = {}
    vidx: dict[bytes, int] = {}
    body = bytearray()
    for feat in feats:
        tags: dict[str, bytes] = {}
        geom = b""
        gtype = 0
        for f, w, x in _fields(feat):
            if f == 2:
                t = _packed(x)
                for a in range(0, len(t) - 1, 2):
                    if t[a] < len(keys) and t[a + 1] < len(values):
                        tags[keys[t[a]]] = values[t[a + 1]]
            elif f == 3 and w == 0:
                gtype = x
            elif f == 4:
                geom = x
        if name == "poi":
            r = _value_int(tags.get("rank", b""))
            if r is None or r > POI_MAX_RANK or not any(k.startswith("name") for k in tags):
                continue
        kept = {k: v for k, v in tags.items() if k in keep}
        if name in NAMED:
            nm = next((tags[k] for k in pref if k in tags and _value_str(tags[k])), None)
            if nm is not None:
                kept["name"] = nm
        packed = bytearray()
        for k, v in kept.items():
            if k not in kidx:
                kidx[k] = len(out_keys)
                out_keys.append(k)
            if v not in vidx:
                vidx[v] = len(out_vals)
                out_vals.append(v)
            packed += _enc_varint(kidx[k]) + _enc_varint(vidx[v])
        fb = bytearray()
        if packed:
            fb += _bytes(2, bytes(packed))
        fb += _key(3, 0) + _enc_varint(gtype)
        fb += _bytes(4, geom)
        body += _bytes(2, bytes(fb))
    if not body:
        return None
    out = bytearray(_key(15, 0) + _enc_varint(version) + _bytes(1, name.encode()))
    out += body
    for k in out_keys:
        out += _bytes(3, k.encode())
    for v in out_vals:
        out += _bytes(4, v)
    out += _key(5, 0) + _enc_varint(extent)
    return bytes(out)


def slim(tile: bytes, lang: str) -> bytes:
    out = bytearray()
    for f, w, x in _fields(tile):
        if f == 3 and w == 2:
            s = slim_layer(x, lang)
            if s:
                out += _bytes(3, s)
    return bytes(out)


# --- fetching and the cache ----------------------------------------------------------------------------------

class Tiles:
    def __init__(self, cache_dir: Path, tilejson: str = TILEJSON, transport: httpx.BaseTransport | None = None,
                 clock=time.time, max_bytes: int = 2_000_000_000):
        self._dir = Path(cache_dir)
        self._tilejson = tilejson
        self._http = httpx.Client(timeout=15.0, headers={"User-Agent": UA}, transport=transport, follow_redirects=True)
        self._clock = clock
        self._template: str | None = None
        self._template_at = 0.0
        self._lock = threading.Lock()
        self._max = max_bytes
        self._written = 0

    def _url(self) -> str:
        with self._lock:
            if self._template is None or self._clock() - self._template_at > 86400:
                j = self._http.get(self._tilejson).raise_for_status().json()
                t = (j.get("tiles") or [""])[0]
                if not t.startswith("https://") or "{z}" not in t:
                    raise ValueError("tilejson")
                self._template, self._template_at = t, self._clock()
            return self._template

    def get(self, z: int, x: int, y: int, lang: str = "ru") -> bytes:
        if not (0 <= z <= MAX_Z and 0 <= x < 2 ** z and 0 <= y < 2 ** z):
            raise ValueError("tile")
        lang = lang if lang in ("ru", "en", "es") else "en"
        url = self._url()
        ver = url.rstrip("/").split("/")[-4] if url.count("/") >= 6 else "v"
        path = self._dir / ver / lang / str(z) / str(x) / f"{y}.mvt"
        try:
            return path.read_bytes()
        except FileNotFoundError:
            pass
        r = self._http.get(url.replace("{z}", str(z)).replace("{x}", str(x)).replace("{y}", str(y)))
        if r.status_code == 404 or r.status_code == 204:
            data = b""
        else:
            r.raise_for_status()
            data = slim(r.content, lang)
        path.parent.mkdir(parents=True, exist_ok=True)
        tmp = path.with_suffix(".tmp")
        tmp.write_bytes(data)
        tmp.replace(path)
        self._written += len(data)
        if self._written > 50_000_000:
            self._written = 0
            threading.Thread(target=self.prune, daemon=True).start()
        return data

    def prune(self) -> None:
        """Oldest files go when the cache grows past its cap; other versions' folders go first."""
        files = [(p.stat().st_atime, p.stat().st_size, p) for p in self._dir.rglob("*.mvt")]
        total = sum(s for _, s, _ in files)
        for _, s, p in sorted(files):
            if total <= self._max * 0.8:
                break
            p.unlink(missing_ok=True)
            total -= s


def from_env(data: Path) -> Tiles | None:
    if os.environ.get("R1_MAPS", "on").lower() in ("off", "0", "no"):
        return None
    return Tiles(data / "tiles", os.environ.get("R1_TILEJSON", TILEJSON),
                 max_bytes=int(os.environ.get("R1_TILES_MAX_MB", "2000")) * 1_000_000)
