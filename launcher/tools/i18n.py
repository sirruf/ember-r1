"""Find Cyrillic string literals in Kotlin sources and wrap them as tr("ru", "en").

python3 tools/i18n.py list  <src dir>              → JSON {literal: [file:line, ...]}
python3 tools/i18n.py apply <src dir> <map.json>   → rewrites files; literals without a translation are reported
A literal already inside tr( ... ) is left alone. Handles ${...} templates with nested quotes.
"""
import json
import re
import sys
from pathlib import Path

CYR = re.compile(r"[А-Яа-яЁё]")


def literals(src: str):
    """Yield (start, end, text) of each "..." literal (not raw strings), text without quotes."""
    i, n = 0, len(src)
    while i < n:
        c = src[i]
        if src.startswith("//", i):
            j = src.find("\n", i); i = n if j < 0 else j; continue
        if src.startswith("/*", i):
            j = src.find("*/", i + 2); i = n if j < 0 else j + 2; continue
        if src.startswith('"""', i):
            j = src.find('"""', i + 3); i = n if j < 0 else j + 3; continue
        if c == "'":
            j = i + 1
            while j < n and src[j] != "'":
                j += 2 if src[j] == "\\" else 1
            i = j + 1; continue
        if c == '"':
            j = i + 1
            while j < n:
                if src[j] == "\\":
                    j += 2; continue
                if src.startswith("${", j):
                    depth, j = 1, j + 2
                    while j < n and depth:
                        if src[j] == "{": depth += 1
                        elif src[j] == "}": depth -= 1
                        elif src[j] == '"':  # nested literal inside the template
                            j += 1
                            while j < n and src[j] != '"':
                                j += 2 if src[j] == "\\" else 1
                        j += 1
                    continue
                if src[j] == '"':
                    break
                j += 1
            yield i, j + 1, src[i + 1:j]
            i = j + 1; continue
        i += 1


def inside_tr(src: str, start: int) -> bool:
    k = src.rfind("tr(", 0, start)
    return k >= 0 and src.count("(", k, start) - src.count(")", k, start) >= 1 and "\n" not in src[k:start]


def main():
    cmd, root = sys.argv[1], Path(sys.argv[2])
    files = sorted(p for p in root.rglob("*.kt"))
    if cmd == "list":
        found = {}
        for f in files:
            s = f.read_text()
            for a, b, t in literals(s):
                if CYR.search(t) and not inside_tr(s, a):
                    found.setdefault(t, []).append(f"{f.relative_to(root)}:{s.count(chr(10), 0, a) + 1}")
        print(json.dumps(found, ensure_ascii=False, indent=1))
    elif cmd == "apply":
        tmap = json.loads(Path(sys.argv[3]).read_text())
        missing = set()
        for f in files:
            s = f.read_text(); out, last = [], 0
            for a, b, t in literals(s):
                if not CYR.search(t) or inside_tr(s, a):
                    continue
                en = tmap.get(t)
                if en is None:
                    missing.add(t); continue
                if en == "=":  # keep as is (sample data, logs)
                    continue
                out.append(s[last:a]); out.append(f'tr("{t}", "{en}")'); last = b
            if out:
                out.append(s[last:]); f.write_text("".join(out))
        for m in sorted(missing):
            print("нет перевода:", m)


if __name__ == "__main__":
    main()
