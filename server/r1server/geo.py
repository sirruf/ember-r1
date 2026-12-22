"""Places for the assistant, run on the server: an address for coordinates and places by name, from OpenStreetMap's
Nominatim (https://operations.osmfoundation.org/policies/nominatim/: at most one request a second, an identifying
User-Agent, results cached). Only the coordinates or the query go to Nominatim, never anything about the device.
"""
from __future__ import annotations

import math
import os
import threading
import time
from collections import OrderedDict

import httpx

from .i18n import t

UA = "ember-r1/0.1 (assistant geocoder)"
BASE = "https://nominatim.openstreetmap.org"


def dist_bearing(lat1: float, lon1: float, lat2: float, lon2: float) -> tuple[float, int]:
    """→ (metres, degrees from north)."""
    p1, p2, dl = math.radians(lat1), math.radians(lat2), math.radians(lon2 - lon1)
    a = math.sin((p2 - p1) / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    d = 2 * 6371000 * math.asin(math.sqrt(a))
    y = math.sin(dl) * math.cos(p2)
    x = math.cos(p1) * math.sin(p2) - math.sin(p1) * math.cos(p2) * math.cos(dl)
    return d, int((math.degrees(math.atan2(y, x)) + 360) % 360)


def _side(deg: int, lang: str) -> str:
    return t(lang, "geo.sides")[((deg + 22) % 360) // 45]


def _dist(m: float, lang: str) -> str:
    w = t(lang, "route.words")
    return f"{int(round(m, -1))} {w['m']}" if m < 1000 else f"{m / 1000:.1f} {w['km']}"


def _coord(v, lo: float, hi: float) -> float:
    f = float(v)
    if not math.isfinite(f) or not lo <= f <= hi:
        raise ValueError("coord")
    return f


class Geo:
    def __init__(self, base: str = BASE, transport: httpx.BaseTransport | None = None, clock=time.monotonic, sleep=time.sleep):
        self._http = httpx.Client(base_url=base.rstrip("/"), timeout=10.0, headers={"User-Agent": UA}, transport=transport)
        self._lock = threading.Lock()
        self._last = -10.0
        self._clock, self._sleep = clock, sleep
        self._cache: OrderedDict[tuple, object] = OrderedDict()

    def _get(self, path: str, params: dict):
        key = (path, tuple(sorted(params.items())))
        with self._lock:
            if key in self._cache:
                self._cache.move_to_end(key)
                return self._cache[key]
            wait = self._last + 1.1 - self._clock()
            if wait > 0:
                self._sleep(wait)
            try:
                r = self._http.get(path, params={**params, "format": "jsonv2"})
            finally:
                self._last = self._clock()
            r.raise_for_status()
            j = r.json()
            self._cache[key] = j
            if len(self._cache) > 500:
                self._cache.popitem(last=False)
            return j

    def lookup(self, lat, lon, lang: str = "ru") -> str:
        """Coordinates → address. Rounded to ~10 m so the cache works and less precision leaves the server."""
        la, lo = round(_coord(lat, -90, 90), 4), round(_coord(lon, -180, 180), 4)
        j = self._get("/reverse", {"lat": la, "lon": lo, "zoom": 18, "addressdetails": 1, "accept-language": lang or "ru"})
        if not isinstance(j, dict) or j.get("error"):
            return t(lang, "geo.none")
        a = j.get("address") or {}
        street = " ".join(x for x in (a.get("road") or a.get("pedestrian") or a.get("footway") or "", a.get("house_number") or "") if x)
        place = a.get("city") or a.get("town") or a.get("village") or a.get("hamlet") or ""
        parts = [j.get("name") if j.get("name") and j.get("name") != street else "", street,
                 a.get("suburb") or a.get("city_district") or a.get("neighbourhood") or "", place,
                 a.get("state") or "", a.get("country") or ""]
        line = ", ".join(dict.fromkeys(p for p in parts if p))
        return line or str(j.get("display_name") or t(lang, "geo.noAddress"))[:300]

    def search(self, query: str, lat=None, lon=None, lang: str = "ru") -> str:
        """A place by name or kind («аптека», «Красная площадь»); near the point when one is given."""
        q = query.strip()[:150]
        if not q:
            return "ошибка: пустой запрос"
        params = {"q": q, "limit": 6, "accept-language": lang or "ru"}
        here = None
        if lat is not None and lon is not None and lat != "" and lon != "":
            here = (_coord(lat, -90, 90), _coord(lon, -180, 180))
            d = 0.05  # ~5 km around
            params["viewbox"] = f"{here[1] - d:.4f},{here[0] + d:.4f},{here[1] + d:.4f},{here[0] - d:.4f}"
            params["bounded"] = 1
        j = self._get("/search", params)
        if here and not j:  # nothing close: look wider, still ordered by distance
            params.pop("bounded")
            j = self._get("/search", params)
        if not isinstance(j, list) or not j:
            return t(lang, "geo.nothing")
        rows = []
        for x in j:
            try:
                pl, po = float(x["lat"]), float(x["lon"])
            except (KeyError, TypeError, ValueError):
                continue
            name = str(x.get("display_name") or "")[:160]
            if here:
                m, deg = dist_bearing(here[0], here[1], pl, po)
                rows.append((m, t(lang, "geo.near").format(name=name, dist=_dist(m, lang), side=_side(deg, lang), lat=f"{pl:.5f}", lon=f"{po:.5f}")))
            else:
                rows.append((0, f"{name} ({pl:.5f}, {po:.5f})"))
        rows.sort(key=lambda r: r[0])
        return "\n".join(f"{i}. {r[1]}" for i, r in enumerate(rows[:5], 1)) or t(lang, "geo.nothing")


def from_env() -> Geo | None:
    if os.environ.get("R1_GEO", "on").lower() in ("off", "0", "no"):
        return None
    return Geo(os.environ.get("R1_GEO_URL", BASE))
