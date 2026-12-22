"""Radio catalogue for the R1: Radio Browser (api.radio-browser.info), the same source as the iOS Radio app.

The device asks us, we ask a Radio Browser mirror (random one, falling over to others on error) and return
a short list. The audio stream itself the device plays straight from the station.
"""
from __future__ import annotations

import random
import time

import httpx

HOSTS = ["de1.api.radio-browser.info", "de2.api.radio-browser.info", "fi1.api.radio-browser.info"]
UA = "ember-r1-server/0.1"
MAX_LIMIT = 30
CACHE_S = 600


_RU = dict(zip("абвгдеёжзийклмнопрстуфхцчшщъыьэюя",
               ["a", "b", "v", "g", "d", "e", "e", "zh", "z", "i", "y", "k", "l", "m", "n", "o", "p", "r", "s", "t", "u", "f",
                "kh", "ts", "ch", "sh", "shch", "", "y", "", "e", "yu", "ya"]))
# Words people say in Russian but catalogues write in Latin: «фм» → FM, «радио» → Radio.
_WORDS = {"фм": "fm", "эфэм": "fm", "радио": "radio", "плюс": "plus", "хит": "hit", "джаз": "jazz", "рок": "rock"}


def translit(text: str) -> str:
    words = []
    for w in text.lower().split():
        words.append(_WORDS.get(w) or "".join(_RU.get(ch, ch) for ch in w))
    return " ".join(words)


def name_variants(name: str) -> list[str]:
    """«Радио Коммерсант ФМ» → itself, «radio kommersant fm», «kommersant fm», «kommersant»."""
    out = [name.strip()]
    lat = translit(name)
    if lat != name.strip().lower():
        out.append(lat)
    words = [w for w in lat.split() if w not in ("radio", "fm", "the")]
    if words:
        out.append(" ".join(words + (["fm"] if "fm" in lat.split() else [])))
        out.append(max(words, key=len))
    seen, res = set(), []
    for v in out:
        if v and v.lower() not in seen:
            seen.add(v.lower())
            res.append(v)
    return res


def _station(s: dict) -> dict | None:
    url = (s.get("url_resolved") or s.get("url") or "").strip()
    if not url.startswith(("http://", "https://")):
        return None
    return {
        "id": s.get("stationuuid", ""),
        "name": " ".join((s.get("name") or "").split())[:80] or "—",
        "url": url,
        "country": s.get("countrycode") or "",
        "tags": ",".join((s.get("tags") or "").split(",")[:4])[:80],
        "codec": s.get("codec") or "",
        "bitrate": int(s.get("bitrate") or 0),
        "hls": bool(s.get("hls")),
    }


class RadioBrowser:
    def __init__(self, transport: httpx.BaseTransport | None = None, clock=time.monotonic):
        self._http = httpx.Client(timeout=10.0, headers={"User-Agent": UA}, transport=transport)
        self._host: str | None = None
        self._cache: dict[tuple, tuple[float, list]] = {}
        self._clock = clock

    def search(self, name: str = "", country: str = "", tag: str = "", limit: int = 15) -> list[dict]:
        """By name tries the Latin spelling and shorter forms too: the catalogue writes «Kommersant FM»."""
        if not name.strip():
            return self._search("", country, tag, limit)
        for v in name_variants(name):
            found = self._search(v, country, tag, limit)
            if found:
                return found
        return []

    def _search(self, name: str, country: str, tag: str, limit: int) -> list[dict]:
        limit = max(1, min(int(limit), MAX_LIMIT))
        key = (name.strip().lower(), country.strip().upper(), tag.strip().lower(), limit)
        hit = self._cache.get(key)
        if hit and self._clock() - hit[0] < CACHE_S:
            return hit[1]
        q = {"order": "clickcount", "reverse": "true", "hidebroken": "true", "limit": str(limit * 2)}
        if key[0]:
            q["name"] = key[0]
        if key[1]:
            q["countrycode"] = key[1]
        if key[2]:
            q["tag"] = key[2]
        rows = self._get("/json/stations/search", q)
        out, seen = [], set()
        for s in rows:
            st = _station(s)
            if st and st["name"].lower() not in seen:
                seen.add(st["name"].lower())
                out.append(st)
            if len(out) >= limit:
                break
        self._cache[key] = (self._clock(), out)
        while len(self._cache) > 300:  # oldest first: dicts keep insertion order
            self._cache.pop(next(iter(self._cache)))
        return out

    def click(self, station_id: str) -> None:
        """Tell the catalogue someone listens: that is how station popularity is counted."""
        try:
            self._get(f"/json/url/{station_id}", {})
        except Exception:
            pass

    def _get(self, path: str, params: dict):
        hosts = ([self._host] if self._host else []) + random.sample(HOSTS, len(HOSTS))
        last: Exception = RuntimeError("no host")
        for h in list(dict.fromkeys(hosts))[:3]:
            try:
                r = self._http.get(f"https://{h}{path}", params=params)
                r.raise_for_status()
                self._host = h
                return r.json()
            except Exception as e:
                last = e
                self._host = None
        raise last
