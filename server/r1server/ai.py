"""Which model answers the R1 and from which account: chosen on the owner's page, kept in /data/ai.json.

One model for everything, or two: a simple one for short questions and a stronger one for photos, routes, search and long
thought. The words of the question decide (i18n `chat.hard`), and the simple model can hand a question over itself. If the
chosen one fails, the other answers.

The providers' API keys are in that file encrypted (crypto.rest_key) and never leave the server except to their provider:
the page gets the last 4 characters. The file is not in `r1-server dump`.
"""
from __future__ import annotations

import json
import os
import re
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import httpx

from . import crypto, i18n, providers
from .chat import OllamaChat, _fn

PROVIDERS = ("local", "cloud", "claude", "openai")
KEYED = {"claude": (providers.ClaudeChat, providers.CLAUDE_URL, providers.claude_models),
         "openai": (providers.OpenAiChat, providers.OPENAI_URL, providers.openai_models)}
SLOTS = ("all", "simple", "hard")
LIST_TTL = 60
LOCAL_CTX = 16384    # Ollama's own default would cut the tools off
HARD_TIMEOUT = 60.0  # the R1 waits 120 s: there must be time left for the simple model
LONG_QUESTION = 200
HAND_OVER = _fn("hard_question", "Передать вопрос старшей модели: если нужны долгое рассуждение, сравнение, несколько источников, длинный текст "
                "или ты не уверен в ответе. Погоду, короткие вопросы и команды устройству выполняй сам.")


class AiError(Exception):
    def __init__(self, code: str, status: int = 400):
        super().__init__(code)
        self.code, self.status = code, status


def hard(messages: list[dict]) -> bool:
    """Is this question for the stronger model? The same answer on every step of one question."""
    if any(m.get("images") for m in messages):
        return True
    q = next((m["content"] for m in reversed(messages) if m["role"] == "user"), "")
    return len(q) > LONG_QUESTION or any(re.search(d["chat.hard"], q, re.I) for d in i18n.TEXTS.values())


class Brain:
    def __init__(self, path: Path, server_key: crypto.ServerKey, ollama_url: str, env_model: str = "", transport: httpx.BaseTransport | None = None):
        self.web = self.geo = None
        self._path, self._rest, self._url, self._transport = path, crypto.rest_key(server_key), ollama_url, transport
        self._lock = threading.Lock()
        self._lists: dict[str, tuple[float, str, list[str]]] = {}
        self._bots: dict = {}
        default = {"p": "cloud" if env_model.endswith("cloud") else "local", "m": env_model}
        self._c = {"split": False, **{s: dict(default) for s in SLOTS}, "keys": {}}
        if path.exists():
            self._c.update(json.loads(path.read_text(encoding="utf-8")))

    # ---- answering ----

    @property
    def ready(self) -> bool:
        return all(self._c[s]["m"] for s in self._used())

    def _used(self) -> tuple[str, ...]:
        return ("simple", "hard") if self._c["split"] else ("all",)

    def _bot(self, slot: str):
        c, bots = self._c[slot], self._bots  # a save meanwhile puts a new dict there: this bot stays out of it
        k = (c["p"], c["m"], slot == "hard")
        bot = bots.get(k)
        if bot is None:
            timeout = HARD_TIMEOUT if slot == "hard" else 90.0
            if c["p"] in KEYED:
                bot = KEYED[c["p"]][0](self._key(c["p"]), c["m"], timeout, self._transport)
            else:
                bot = OllamaChat(self._url, c["m"], timeout, self._transport, LOCAL_CTX if c["p"] == "local" else 0)
            bots[k] = bot
        bot.web, bot.geo = self.web, self.geo
        return bot

    def alive(self) -> bool:
        return all(self._bot(s).alive() for s in self._used())

    def _try(self, first: str, f):
        """[f] with the bot of [first]; if it fails, with the other one."""
        if first == "all":
            return f(self._bot("all"))
        try:
            return f(self._bot(first))
        except Exception as e:
            print(f"ai: {first} model failed: {type(e).__name__}", flush=True)
            return f(self._bot("simple" if first == "hard" else "hard"))

    def reply(self, messages: list[dict], *a) -> tuple[str, list[dict], int]:
        if not self._c["split"]:
            return self._bot("all").reply(messages, *a)
        if hard(messages):
            return self._try("hard", lambda b: b.reply(messages, *a))
        big = self._bot("hard")
        text, calls, ms = self._try("simple", lambda b: b.reply(messages, *a) if b is big else b.reply(messages, *a, extra=(HAND_OVER,)))
        if any(c["name"] == "hard_question" for c in calls):
            text, calls, more = self._try("hard", lambda b: b.reply(messages, *a))
            ms += more
        return text, calls, ms

    def json(self, prompt: str, schema: dict, long: bool = False) -> dict:
        return self._try("hard" if self._c["split"] else "all", lambda b: b.json(prompt, schema, long))

    # ---- the page ----

    def _key(self, p: str) -> str:
        k = self._c["keys"].get(p)
        if not k:
            raise AiError("no_key", 409)
        return crypto.open_(self._rest, json.dumps(k).encode(), p.encode()).decode()

    def _save(self, **change) -> None:
        with self._lock:
            c = {**self._c, **change}
            tmp = self._path.with_suffix(".tmp")
            with os.fdopen(os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), "w", encoding="utf-8") as f:
                json.dump(c, f, ensure_ascii=False)
            os.replace(tmp, self._path)
            self._c, self._bots = c, {}

    def _ask_list(self, p: str, key: str = "") -> tuple[str, list[str]]:
        """→ (ok | bad | off | denied, models). Asks for lists only: costs nothing."""
        if p in KEYED:
            try:
                key = key or self._key(p)
            except AiError:
                return "off", []
            except Exception:  # the server's own key was replaced: this one cannot be read any more
                return "denied", []
            _, url, models = KEYED[p]
            headers = {"x-api-key": key, "anthropic-version": "2026-10-21"} if p == "claude" else {"Authorization": f"Bearer {key}"}
            with httpx.Client(base_url=url, headers=headers, timeout=8.0, transport=self._transport) as http:
                try:
                    return "ok", models(http)
                except httpx.HTTPStatusError as e:
                    return ("denied" if e.response.status_code in (401, 403) else "bad"), []
                except Exception:
                    return "bad", []
        try:
            with httpx.Client(base_url=self._url, timeout=5.0, transport=self._transport) as http:
                r = http.get("/api/tags")
                r.raise_for_status()
                models = [m["name"] for m in r.json().get("models") or []
                          if "completion" in (m.get("capabilities") or ["completion"])
                          and (bool(m.get("remote_host")) or m["name"].endswith("cloud")) == (p == "cloud")]
                if p == "cloud" and (not models or http.post("/api/me").status_code == 401):  # Ollama is not signed in to ollama.com
                    return "off", []
                return "ok", models
        except Exception:
            return "bad", []

    def models(self, p: str, fresh: bool = False) -> tuple[str, list[str]]:
        x = self._lists.get(p)
        if fresh or x is None or time.monotonic() - x[0] > LIST_TTL:
            x = self._lists[p] = (time.monotonic(), *self._ask_list(p))
        return x[1], x[2]

    def view(self, fresh: str = "") -> dict:
        with ThreadPoolExecutor(len(PROVIDERS)) as pool:
            lists = list(pool.map(lambda p: self.models(p, p == fresh), PROVIDERS))
        return {"split": self._c["split"], **{s: self._c[s] for s in SLOTS},
                "providers": [{"id": p, "state": state, "models": models, "last4": (self._c["keys"].get(p) or {}).get("last4", "")}
                              for p, (state, models) in zip(PROVIDERS, lists)]}

    def choose(self, b: dict) -> None:
        split = b.get("split") is True
        new = {}
        for s in ("simple", "hard") if split else ("all",):
            c = b.get(s) if isinstance(b.get(s), dict) else {}
            c = {"p": c.get("p"), "m": c.get("m")}
            if c["p"] not in PROVIDERS or not isinstance(c["m"], str) or not c["m"]:
                raise AiError("bad_choice")
            if c != self._c[s] and c["m"] not in self.models(c["p"])[1]:
                raise AiError("bad_choice")
            if c["p"] in KEYED and c["p"] not in self._c["keys"]:
                raise AiError("no_key", 409)
            new[s] = c
        self._save(split=split, **new)

    def connect(self, p: str, key: str) -> None:
        key = key.strip()
        if p not in KEYED or not re.fullmatch(r"[\x21-\x7e]{16,400}", key):
            raise AiError("bad_key")
        state, models = self._ask_list(p, key)
        if state != "ok":
            raise AiError("bad_key" if state == "denied" else "no_answer", 400 if state == "denied" else 502)
        sealed = json.loads(crypto.seal(self._rest, key.encode(), p.encode()))
        self._save(keys={**self._c["keys"], p: {**sealed, "last4": key[-4:]}})
        self._lists[p] = (time.monotonic(), "ok", models)

    def disconnect(self, p: str) -> None:
        if any(self._c[s]["p"] == p for s in self._used()):
            raise AiError("in_use", 409)
        self._save(keys={k: v for k, v in self._c["keys"].items() if k != p})
        self._lists.pop(p, None)


def from_env(data: Path, server_key: crypto.ServerKey) -> Brain:
    """R1_CHAT_MODEL is what answers until something is chosen on the page."""
    return Brain(data / "ai.json", server_key, os.environ.get("OLLAMA_URL", "http://host.docker.internal:11434"), os.environ.get("R1_CHAT_MODEL", "").strip())
