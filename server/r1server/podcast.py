"""Podcasts for the R1: shows from the Apple Podcasts directory (iTunes Search API, no key), episodes from the
show's own RSS feed. The device asks us for both; the audio it plays straight from the podcast's host.

The feed URL comes from the device, so it is checked like any outside address: http(s) only, a public address,
a size cap, no redirects to private networks (SSRF).
"""
from __future__ import annotations

import re
import socket
import time
import xml.etree.ElementTree as ET
from collections import OrderedDict
from email.utils import parsedate_to_datetime
from urllib.parse import urlparse

import httpx

from . import netguard

UA = "ember-r1-server/0.1 (podcasts)"
MAX_FEED = 40 * 1024 * 1024  # long-running shows: «Что случилось» is 17 MB
MAX_EPISODES = 60
CACHE_S = 900
CACHE_MAX = 200  # entries; a feed can be megabytes of parsed episodes
ITUNES = "https://itunes.apple.com/search"
NS = {"itunes": "http://www.itunes.com/dtds/podcast-1.0.dtd"}


def public_url(url: str, resolve=socket.getaddrinfo) -> bool:
    """http(s) to a host whose every address is public (not loopback, private, link-local, reserved)."""
    return netguard.pin(url, resolve) is not None


def seconds(v: str | None) -> int:
    """itunes:duration: «3600», «59:30» or «1:02:03» → seconds."""
    if not v:
        return 0
    v = v.strip()
    try:
        if ":" in v:
            s = 0
            for p in v.split(":"):
                s = s * 60 + int(float(p))
            return s
        return int(float(v))
    except ValueError:
        return 0


def _text(el, path: str) -> str:
    x = el.find(path, NS)
    return " ".join((x.text or "").split()) if x is not None and x.text else ""


def _plain(html: str, n: int) -> str:
    t = re.sub(r"<[^>]+>", " ", html or "")
    return " ".join(t.split())[:n]


def parse_feed(xml: bytes) -> dict:
    """RSS 2.0 → {"title", "author", "episodes": [{id, title, date, duration, url, summary}]}, newest first."""
    # No DTDs: entity expansion is the one XML trick ElementTree still allows (billion laughs).
    if b"<!ENTITY" in xml[:65536] or b"<!DOCTYPE" in xml[:65536]:
        raise ValueError("feed with a DTD")
    root = ET.fromstring(xml)
    ch = root.find("channel")
    if ch is None:
        raise ValueError("not rss")
    eps = []
    for it in ch.findall("item"):
        enc = it.find("enclosure")
        url = (enc.get("url") if enc is not None else "") or ""
        if not url.startswith(("http://", "https://")):
            continue
        date = 0
        pub = _text(it, "pubDate")
        if pub:
            try:
                date = int(parsedate_to_datetime(pub).timestamp())
            except Exception:
                date = 0
        eps.append({
            "id": (_text(it, "guid") or url)[:300],
            "title": _text(it, "title")[:200] or "—",
            "date": date,
            "duration": seconds(_text(it, "itunes:duration")),
            "url": url,
            "summary": _plain(_text(it, "itunes:summary") or _text(it, "description"), 400),
        })
    eps.sort(key=lambda e: e["date"], reverse=True)
    return {"title": _text(ch, "title")[:120] or "—", "author": (_text(ch, "itunes:author") or "")[:120], "episodes": eps[:MAX_EPISODES]}


class Podcasts:
    def __init__(self, transport: httpx.BaseTransport | None = None, clock=time.monotonic, resolve=socket.getaddrinfo):
        # No keep-alive: feeds go to pinned IPs (netguard), see web.Web.
        self._http = httpx.Client(timeout=15.0, headers={"User-Agent": UA}, transport=transport, follow_redirects=False,
                                  limits=httpx.Limits(max_keepalive_connections=0))
        self._cache: OrderedDict[tuple, tuple[float, object]] = OrderedDict()
        self._clock = clock
        self._resolve = resolve

    def _cached(self, key, make):
        hit = self._cache.get(key)
        if hit and self._clock() - hit[0] < CACHE_S:
            self._cache.move_to_end(key)
            return hit[1]
        v = make()
        self._cache[key] = (self._clock(), v)
        self._cache.move_to_end(key)
        while len(self._cache) > CACHE_MAX:
            self._cache.popitem(last=False)
        return v

    def search(self, term: str, limit: int = 15) -> list[dict]:
        term = term.strip()[:80]
        if not term:
            return []
        def go():
            r = self._http.get(ITUNES, params={"media": "podcast", "entity": "podcast", "term": term, "limit": str(max(1, min(limit, 25)))})
            r.raise_for_status()
            out = []
            for x in r.json().get("results", []):
                feed = x.get("feedUrl") or ""
                if feed.startswith(("http://", "https://")):
                    out.append({"title": (x.get("collectionName") or "—")[:120], "author": (x.get("artistName") or "")[:120],
                                "feed": feed, "episodes": int(x.get("trackCount") or 0), "genre": (x.get("primaryGenreName") or "")[:40]})
            return out
        return self._cached(("s", term.lower(), limit), go)

    def feed(self, url: str) -> dict:
        return self._cached(("f", url), lambda: self._fetch(url))

    def _fetch(self, url: str) -> dict:
        # Redirects by hand: each hop is checked (a public feed must not bounce us into the local network).
        for _ in range(5):
            target = netguard.pin(url, self._resolve)
            if target is None:
                raise ValueError("address not allowed")
            with netguard.send(self._http, target) as r:
                if r.is_redirect:
                    url = str(httpx.URL(url).join(r.headers.get("location", "")))
                    continue
                r.raise_for_status()
                body = bytearray()
                for chunk in r.iter_bytes():
                    body += chunk
                    if len(body) > MAX_FEED:
                        raise ValueError("feed too large")
                return parse_feed(bytes(body))
        raise ValueError("too many redirects")
