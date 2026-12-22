"""Outside addresses the server is asked to open (a page for the assistant, a podcast feed): SSRF guard.

The name is resolved once, every address must be public (no loopback, private, link-local, reserved), and the
request then goes to that very address, with the name kept for the Host header and TLS (SNI and certificate
check). Resolving again inside the HTTP client would let a rebinding DNS answer a public address to the check and
a private one (Ollama on the host, SearXNG, the Docker network) to the connection.
"""
from __future__ import annotations

import ipaddress
import socket
from contextlib import contextmanager
from dataclasses import dataclass
from urllib.parse import urlparse, urlunparse

import httpx


@dataclass(frozen=True)
class Target:
    url: str          # the URL with the checked address in place of the name
    host: str         # Host header
    sni: str          # TLS server name, also what the certificate is checked against


def pin(url: str, resolve=socket.getaddrinfo) -> Target | None:
    """→ where to connect, or None when the URL is not http(s) to a public address."""
    try:
        u = urlparse(url)
        if u.scheme not in ("http", "https") or not u.hostname:
            return None
        port = u.port or (443 if u.scheme == "https" else 80)
        infos = resolve(u.hostname, port, proto=socket.IPPROTO_TCP)
        addrs = [str(i[4][0]).split("%")[0] for i in infos]
        if not addrs or not all(ipaddress.ip_address(a).is_global for a in addrs):
            return None
    except Exception:
        return None
    ip = addrs[0]
    netloc = (f"[{ip}]" if ":" in ip else ip) + (f":{u.port}" if u.port else "")
    host = (f"[{u.hostname}]" if ":" in u.hostname else u.hostname) + (f":{u.port}" if u.port else "")
    return Target(urlunparse(u._replace(netloc=netloc)), host, u.hostname)


@contextmanager
def send(client: httpx.Client, t: Target):
    """GET to a pinned target, streamed; closed when the block ends."""
    req = client.build_request("GET", t.url, headers={"Host": t.host}, extensions={"sni_hostname": t.sni})
    r = client.send(req, stream=True)
    try:
        yield r
    finally:
        r.close()
