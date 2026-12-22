"""What the server says itself, one file per language: `ru.py`, `en.py`, `es.py`, each with the same keys in T
(tests/test_i18n.py). A new language is a new file here, nothing else. The instructions to the model stay in chat.py.
"""
from __future__ import annotations

import importlib
import pkgutil

TEXTS: dict[str, dict] = {m.name: importlib.import_module(f"{__name__}.{m.name}").T for m in pkgutil.iter_modules(__path__)}


def norm(lang, default: str = "ru") -> str:
    """The language the device asked for, or [default] when it sent none or one there is no file for."""
    return lang if isinstance(lang, str) and lang in TEXTS else default


def t(lang: str, key: str):
    return TEXTS[lang if lang in TEXTS else "en"][key]
