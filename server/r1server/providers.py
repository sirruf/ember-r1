"""Claude and OpenAI behind the same reply() / json() / alive() as Ollama (chat.py), over plain HTTPS.

The device's history has no ids for tool calls and no reasoning: ids are made here, from the order. The models' reasoning
is not kept between requests, both APIs take a history without it.
"""
from __future__ import annotations

import json
import re
import time

import httpx

from .chat import Chat, fixed_prompt, picked, system_prompt
from .i18n import t as said

CLAUDE_URL, OPENAI_URL = "https://api.anthropic.com", "https://api.openai.com"
MAX_OUT = 8000  # with the model's reasoning; the answers themselves are short
# Claude models that can hand a question their safety check declined to another model within the same request.
_WITH_FALLBACK = ("claude-fable-5", "claude-opus-5", "claude-sonnet-5-5")


class Refused(ValueError):
    pass


def turns(messages: list[dict]):
    """The history as ("user", text, images) | ("assistant", text) | ("calls", [(id, name, args, result)]):
    every call has its result, whatever the device sent."""
    out, n, i = [], 0, 0
    while i < len(messages):
        m = messages[i]
        i += 1
        if m["role"] == "user":
            out.append(("user", m["content"], m.get("images") or []))
        elif m["role"] == "tool":  # a result whose call was cut off
            out.append(("user", f"({m['tool_name']}: {m['content']})", []))
        else:
            if m.get("content"):
                out.append(("assistant", m["content"]))
            if m.get("tool_calls"):
                results = []
                while i < len(messages) and messages[i]["role"] == "tool":
                    results.append(messages[i])
                    i += 1
                calls = []
                for c in m["tool_calls"]:
                    f = c["function"]
                    r = next((x for x in results if x["tool_name"] == f["name"]), None)
                    if r is not None:
                        results.remove(r)
                    calls.append((f"call_{n}", f["name"], f.get("arguments") or {}, (r["content"] if r else "") or "нет ответа"))
                    n += 1
                out.append(("calls", calls))
    return out


class ClaudeChat(Chat):
    def __init__(self, key: str, model: str, timeout: float = 90.0, transport: httpx.BaseTransport | None = None):
        super().__init__(CLAUDE_URL, model, timeout, transport, {"x-api-key": key, "anthropic-version": "2026-10-21"})
        self._extra = {}
        if model.startswith(_WITH_FALLBACK):
            self._http.headers["anthropic-beta"] = "server-side-fallback-2026-07-01"
            self._extra = {"fallbacks": "default"}

    def alive(self) -> bool:
        return self._http.get(f"/v1/models/{self.model}", timeout=4.0).status_code == 200

    def _ask(self, body: dict) -> list[dict]:
        r = self._post("/v1/messages", {"model": self.model, "max_tokens": MAX_OUT, "output_config": {"effort": "low"}, **self._extra, **body}, {})
        if r.get("stop_reason") == "refusal":
            raise Refused("refusal")
        blocks = r.get("content") or []
        switched = max((i for i, b in enumerate(blocks) if b.get("type") == "fallback"), default=-1)
        return blocks[switched + 1:]

    def reply(self, messages, tools=True, memory=None, summary="", alarms="", features=(), screen="", lang="ru", extra=()):
        t = time.monotonic()
        msgs = []
        for x in turns(messages):
            if x[0] == "user":
                images = [{"type": "image", "source": {"type": "base64", "media_type": "image/jpeg", "data": i}} for i in x[2]]
                msgs.append({"role": "user", "content": [*images, {"type": "text", "text": x[1]}]})
            elif x[0] == "assistant":
                msgs.append({"role": "assistant", "content": x[1]})
            else:
                msgs.append({"role": "assistant", "content": [{"type": "tool_use", "id": i, "name": n, "input": a} for i, n, a, _ in x[1]]})
                msgs.append({"role": "user", "content": [{"type": "tool_result", "tool_use_id": i, "content": r} for i, _, _, r in x[1]]})
        # The tools and the fixed part of the prompt are cached: they are most of the request and the same every time.
        fixed = fixed_prompt(lang)
        rest = system_prompt(memory, summary, alarms, screen, lang)[len(fixed):].strip()
        system = [{"type": "text", "text": fixed, "cache_control": {"type": "ephemeral"}}] + ([{"type": "text", "text": rest}] if rest else [])
        body = {"system": system, "messages": msgs}
        if tools:
            body["tools"] = [{"name": f["name"], "description": f["description"], "input_schema": f["parameters"]}
                             for f in (x["function"] for x in self.tools(features, extra))]
        try:
            blocks = self._ask(body)
        except Refused:
            return said(lang, "chat.refused"), [], int((time.monotonic() - t) * 1000)
        text = "".join(b["text"] for b in blocks if b.get("type") == "text")
        calls = [(b.get("name"), b.get("input")) for b in blocks if b.get("type") == "tool_use"]
        return text.strip(), picked(calls, extra), int((time.monotonic() - t) * 1000)

    def json(self, prompt: str, schema: dict, long: bool = False) -> dict:
        blocks = self._ask({"output_config": {"effort": "low", "format": {"type": "json_schema", "schema": schema}},
                            "messages": [{"role": "user", "content": prompt}]})
        return json.loads("".join(b["text"] for b in blocks if b.get("type") == "text"))


class OpenAiChat(Chat):
    def __init__(self, key: str, model: str, timeout: float = 90.0, transport: httpx.BaseTransport | None = None):
        super().__init__(OPENAI_URL, model, timeout, transport, {"Authorization": f"Bearer {key}"})

    def alive(self) -> bool:
        return self._http.get(f"/v1/models/{self.model}", timeout=4.0).status_code == 200

    def _ask(self, body: dict) -> tuple[str, list]:
        """→ (text, calls). store: false — the conversation is not kept on OpenAI's side for later requests."""
        r = self._post("/v1/responses", {"model": self.model, "store": False, "max_output_tokens": MAX_OUT, "reasoning": {"effort": "low"}, **body},
                       {"reasoning": "reasoning"})
        text, calls = "", []
        for item in r.get("output") or []:
            if item.get("type") == "function_call":
                try:
                    calls.append((item.get("name"), json.loads(item.get("arguments") or "{}")))
                except ValueError:  # cut off by the limit: not a call
                    continue
            for part in (item.get("content") or []) if item.get("type") == "message" else []:
                if part.get("type") == "refusal":
                    raise Refused("refusal")
                text += part.get("text") or ""
        return text.strip(), calls

    def reply(self, messages, tools=True, memory=None, summary="", alarms="", features=(), screen="", lang="ru", extra=()):
        t = time.monotonic()
        items = []
        for x in turns(messages):
            if x[0] == "user":
                images = [{"type": "input_image", "image_url": f"data:image/jpeg;base64,{i}"} for i in x[2]]
                items.append({"role": "user", "content": [{"type": "input_text", "text": x[1]}, *images]})
            elif x[0] == "assistant":
                items.append({"role": "assistant", "content": x[1]})
            else:
                items += [{"type": "function_call", "call_id": i, "name": n, "arguments": json.dumps(a, ensure_ascii=False)} for i, n, a, _ in x[1]]
                items += [{"type": "function_call_output", "call_id": i, "output": r} for i, _, _, r in x[1]]
        body = {"instructions": system_prompt(memory, summary, alarms, screen, lang), "input": items}
        if tools:
            body["tools"] = [{"type": "function", "strict": False, **x["function"]} for x in self.tools(features, extra)]
        try:
            text, calls = self._ask(body)
        except Refused:
            text, calls = said(lang, "chat.refused"), []
        return text, picked(calls, extra), int((time.monotonic() - t) * 1000)

    def json(self, prompt: str, schema: dict, long: bool = False) -> dict:
        return json.loads(self._ask({"input": prompt, "text": {"format": {"type": "json_schema", "name": "answer", "strict": True, "schema": schema}}})[0])


def claude_models(http: httpx.Client) -> list[str]:
    """What the key may use, newest first. Older models without `effort` do not take our requests."""
    r = http.get("/v1/models", params={"limit": 100})
    r.raise_for_status()
    return [m["id"] for m in r.json()["data"] if (((m.get("capabilities") or {}).get("effort") or {}).get("supported", True))]


_NOT_CHAT = re.compile(r"audio|image|realtime|transcribe|tts|search|codex|instruct|cyber|-\d{4}-\d{2}-\d{2}$")


def openai_models(http: httpx.Client) -> list[str]:
    """The GPT models that talk, newest first: the list itself also has speech, pictures and dated copies."""
    r = http.get("/v1/models")
    r.raise_for_status()
    found = sorted(r.json()["data"], key=lambda m: -(m.get("created") or 0))
    return [m["id"] for m in found if re.match(r"gpt-\d", m["id"]) and not _NOT_CHAT.search(m["id"])][:30]
