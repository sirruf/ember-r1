"""Limits that keep one caller from hurting the rest: body size, wrong-code strikes per address, request budgets.

All in memory: a restart forgets them, which only gives an attacker a fresh start of a few minutes.
"""
from __future__ import annotations

import os
import threading

from fastapi import HTTPException, Request


def client_ip(request: Request) -> str:
    """The caller's address for per-address limits. R1_CLIENT_IP_HEADER names the header a proxy in front sets and
    overwrites: CF-Connecting-IP behind Cloudflare (default), e.g. X-Real-IP behind nginx; empty = the TCP peer.
    A header nobody in front overwrites can be forged by the caller: set it only to what your proxy controls."""
    name = os.environ.get("R1_CLIENT_IP_HEADER", "cf-connecting-ip").strip().lower()
    return (request.headers.get(name) if name else None) or (request.client.host if request.client else "")


async def read_body(request: Request, limit: int) -> bytes:
    """The body, refused as soon as it passes [limit] — also for chunked uploads that declare no length."""
    declared = request.headers.get("content-length")
    if declared and declared.isdigit() and int(declared) > limit:
        raise HTTPException(413, "too_large")
    out = bytearray()
    async for chunk in request.stream():
        out += chunk
        if len(out) > limit:
            raise HTTPException(413, "too_large")
    return bytes(out)


class Strikes:
    """Wrong codes per address: after [tries] within [window] seconds that address waits out the window."""

    def __init__(self, tries: int = 5, window: int = 900):
        self.tries, self.window = tries, window
        self._d: dict[str, tuple[int, int]] = {}
        self._lock = threading.Lock()

    def blocked(self, key: str, now: int) -> bool:
        with self._lock:
            n, since = self._d.get(key, (0, now))
            return n >= self.tries and now - since < self.window

    def fail(self, key: str, now: int) -> None:
        with self._lock:
            if len(self._d) > 10_000:
                self._d = {k: v for k, v in self._d.items() if now - v[1] < self.window}
            n, since = self._d.get(key, (0, now))
            if now - since >= self.window:
                n, since = 0, now
            self._d[key] = (n + 1, since)


class Budget:
    """Requests per key per minute and per day (fixed windows). 0 = no limit."""

    def __init__(self, per_min: int, per_day: int):
        self.per_min, self.per_day = per_min, per_day
        self._d: dict[str, list[int]] = {}  # key → [minute, count in it, day, count in it]
        self._lock = threading.Lock()

    def take(self, key: str, now: int) -> bool:
        minute, day = now // 60, now // 86400
        with self._lock:
            if len(self._d) > 10_000:  # keys of past days only take room
                self._d = {k: v for k, v in self._d.items() if v[2] == day}
            m, mc, d, dc = self._d.get(key, [minute, 0, day, 0])
            if m != minute:
                m, mc = minute, 0
            if d != day:
                d, dc = day, 0
            if (self.per_min and mc >= self.per_min) or (self.per_day and dc >= self.per_day):
                self._d[key] = [m, mc, d, dc]
                return False
            self._d[key] = [m, mc + 1, d, dc + 1]
            return True


def ai_budget() -> Budget:
    """Model calls a device may make: the owner's paid keys are behind them. R1_AI_PER_MIN / R1_AI_PER_DAY in .env."""
    return Budget(int(os.environ.get("R1_AI_PER_MIN", "20")), int(os.environ.get("R1_AI_PER_DAY", "600")))
