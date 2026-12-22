"""Routes for the R1's map: OSRM on routing.openstreetmap.de (FOSSGIS: car, bike and foot profiles, data ©
OpenStreetMap contributors). Only the two points go there, never anything about the device. R1_ROUTER_URL points it
at an own OSRM instead (same API, profiles as path prefixes «routed-foot» etc.).
"""
from __future__ import annotations

import math
import os

import httpx

from .i18n import norm, t as text

UA = "ember-r1/0.1 (routing)"
BASE = "https://routing.openstreetmap.de"
PROFILES = {"foot": ("routed-foot", "foot"), "bike": ("routed-bike", "bike"), "car": ("routed-car", "driving")}
MAX_POINTS = 600

def _coord(v, lo, hi) -> float:
    f = float(v)
    if not math.isfinite(f) or not lo <= f <= hi:
        raise ValueError("coord")
    return f


def _dist(m: float, w: dict) -> str:
    return f"{int(round(m, -1))} {w['m']}" if m < 1000 else f"{m / 1000:.1f} {w['km']}"


def thin(points: list[list[float]], cap: int = MAX_POINTS) -> list[list[float]]:
    """Every n-th point, ends kept: enough for a 3-inch screen."""
    if len(points) <= cap:
        return points
    step = math.ceil(len(points) / cap)
    out = points[::step]
    if out[-1] != points[-1]:
        out.append(points[-1])
    return out


def step_text(s: dict, lang: str) -> str:
    w, t = text(lang, "route.words"), text(lang, "route.turn")
    m = s.get("maneuver") or {}
    kind, mod, name = m.get("type", ""), m.get("modifier", ""), (s.get("name") or "").strip()
    onto = f" {w['onto']} {name}" if name else ""
    if kind == "depart":
        return f"{w['depart']}{': ' + name if name else ''}, {_dist(s.get('distance', 0), w)}"
    if kind == "arrive":
        return w["arrive"]
    if kind in ("roundabout", "rotary", "exit roundabout", "exit rotary"):
        return f"{w['roundabout']} {m.get('exit', 1)}{onto}"
    direction = t.get(mod, "")
    if kind in ("continue", "new name") or mod == "straight":
        return f"{w['go']} {t['straight']}{onto}, {_dist(s.get('distance', 0), w)}"
    return f"{w['turn']} {direction}{onto}, {_dist(s.get('distance', 0), w)}".replace("  ", " ")


class Router:
    def __init__(self, base: str = BASE, transport: httpx.BaseTransport | None = None):
        self._http = httpx.Client(base_url=base.rstrip("/"), timeout=15.0, headers={"User-Agent": UA}, transport=transport)

    def route(self, frm, to, mode: str = "foot", lang: str = "ru") -> dict:
        lang = norm(lang, "en")
        if mode not in PROFILES:
            raise ValueError("mode")
        a = (_coord(frm[0], -90, 90), _coord(frm[1], -180, 180))
        b = (_coord(to[0], -90, 90), _coord(to[1], -180, 180))
        prefix, profile = PROFILES[mode]
        r = self._http.get(f"/{prefix}/route/v1/{profile}/{a[1]:.6f},{a[0]:.6f};{b[1]:.6f},{b[0]:.6f}",
                           params={"overview": "full", "geometries": "geojson", "steps": "true"})
        r.raise_for_status()
        j = r.json()
        if j.get("code") != "Ok" or not j.get("routes"):
            return {"error": "no_route"}
        route = j["routes"][0]
        pts = [[round(lat, 6), round(lon, 6)] for lon, lat in route["geometry"]["coordinates"]]
        steps = [step_text(s, lang) for leg in route.get("legs", []) for s in leg.get("steps", [])]
        return {"distance_m": round(route["distance"]), "duration_s": round(route["duration"]), "mode": mode,
                "points": thin(pts), "steps": steps[:40]}


def from_env() -> Router | None:
    if os.environ.get("R1_ROUTES", "on").lower() in ("off", "0", "no"):
        return None
    return Router(os.environ.get("R1_ROUTER_URL", BASE))
