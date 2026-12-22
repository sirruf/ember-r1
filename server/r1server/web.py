"""Web for the assistant, run on the server: search through our SearXNG, and reading one page.

Page fetching is guarded against SSRF: http(s) only, every address the name resolves to must be public
(no loopback, private, link-local — so not Ollama on the host, not SearXNG, not the Docker network),
redirects re-checked, size and time capped, HTML reduced to text.
"""
from __future__ import annotations

import html
import os
import re
import socket
from urllib.parse import urljoin

import httpx

from . import netguard

UA = "Mozilla/5.0 (compatible; ember-r1/0.1)"
MAX_PAGE = 600_000
MAX_TEXT = 5000


class Web:
    def __init__(self, searx_url: str, transport: httpx.BaseTransport | None = None, resolve=socket.getaddrinfo):
        self._searx = searx_url.rstrip("/")
        # No keep-alive: requests go to pinned IPs (netguard), and a pooled connection is matched by IP only — a second
        # site on the same CDN address would ride the first site's TLS session, its own certificate never checked.
        self._http = httpx.Client(timeout=12.0, headers={"User-Agent": UA}, transport=transport, follow_redirects=False,
                                  limits=httpx.Limits(max_keepalive_connections=0))
        self._resolve = resolve

    def search(self, query: str, lang: str = "") -> str:
        q = query.strip()[:200]
        if not q:
            return "ошибка: пустой запрос"
        params = {"q": q, "format": "json"}
        if lang:
            params["language"] = lang
        r = self._http.get(f"{self._searx}/search", params=params)
        r.raise_for_status()
        j = r.json()
        out = []
        for a in (j.get("answers") or [])[:2]:
            out.append(f"Ответ: {a if isinstance(a, str) else a.get('answer', '')}")
        for x in (j.get("infoboxes") or [])[:1]:
            out.append(f"Справка: {x.get('infobox', '')}: {str(x.get('content', ''))[:400]}")
        for i, x in enumerate((j.get("results") or [])[:6], 1):
            out.append(f"{i}. {x.get('title', '').strip()} — {x.get('url', '')}\n{str(x.get('content', '')).strip()[:300]}")
        return "\n".join(out) if out else "ничего не найдено"

    def alive(self) -> bool:
        return self._http.get(f"{self._searx}/healthz", timeout=4.0).status_code == 200

    def fetch(self, url: str) -> str:
        for _ in range(4):
            target = netguard.pin(url, self._resolve)
            if target is None:
                return "ошибка: такой адрес открыть нельзя"
            with netguard.send(self._http, target) as r:
                if r.status_code in (301, 302, 303, 307, 308) and r.headers.get("location"):
                    url = urljoin(url, r.headers["location"])
                    continue
                if r.status_code >= 400:
                    return f"ошибка: страница ответила {r.status_code}"
                ctype = r.headers.get("content-type", "")
                if "html" not in ctype and "text" not in ctype and "json" not in ctype:
                    return f"ошибка: это не текстовая страница ({ctype or 'тип неизвестен'})"
                body = b""
                for chunk in r.iter_bytes():
                    body += chunk
                    if len(body) > MAX_PAGE:
                        break
                text = body.decode(r.encoding or "utf-8", errors="replace")
                return _text(text) if "html" in ctype else text[:MAX_TEXT]
        return "ошибка: слишком много перенаправлений"


def _text(page: str) -> str:
    title = re.search(r"<title[^>]*>(.*?)</title>", page, re.S | re.I)
    page = re.sub(r"(?is)<(script|style|noscript|svg|nav|footer|header|form)[^>]*>.*?</\1>", " ", page)
    page = re.sub(r"(?i)<br\s*/?>|</p>|</li>|</h\d>|</div>", "\n", page)
    page = html.unescape(re.sub(r"<[^>]+>", " ", page))
    page = re.sub(r"[ \t\r\f\v]+", " ", page)
    page = re.sub(r"\n\s*\n+", "\n", page).strip()
    head = (html.unescape(title.group(1)).strip() + "\n") if title else ""
    return (head + page)[:MAX_TEXT]


def from_env() -> Web | None:
    url = os.environ.get("SEARXNG_URL", "").strip()
    return Web(url) if url else None
