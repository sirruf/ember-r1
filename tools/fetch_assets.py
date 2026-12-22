#!/usr/bin/env python3
"""Downloads the large third-party files the repository does not carry, and checks every one by SHA-256.

  python3 tools/fetch_assets.py            # everything the launcher build needs
  python3 tools/fetch_assets.py --image    # also the keyboard APK the system image ships
  python3 tools/fetch_assets.py --no-voices   # without the Piper voices (the R1 then downloads them itself)

What it puts where:
  launcher/app/libs/sherpa-onnx-1.13.8.aar                 sherpa-onnx runtime (Apache-2.0)
  launcher/app/src/main/assets/asr/en-small/*.onnx          Kroko ASR English, streaming zipformer (CC-BY-SA-4.0, Banafo)
  launcher/app/src/main/assets/asr/ru-small/*.onnx          Vosk small-ru streaming zipformer, int8 (Apache-2.0, Alpha Cephei)
  launcher/app/src/voices/assets/tts/en/model.onnx          Piper voice en_US amy low (licence unclear: see THIRD_PARTY.md)
  launcher/app/src/voices/assets/tts/ru/model.onnx          Piper voice ru_RU irina medium (licence unclear: see THIRD_PARTY.md)

The voices go into your own builds only. Releases are built with -PbundleVoices=false and leave them out.
  image/third_party/AnySoftKeyboard-1.12.7138.apk           AnySoftKeyboard from F-Droid (Apache-2.0)

Files already present with the right hash are skipped. Python 3.9+, no third-party modules.
"""
from __future__ import annotations

import argparse
import fnmatch
import hashlib
import io
import os
import sys
import tarfile
import urllib.request

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
ASSETS = os.path.join(ROOT, "launcher/app/src/main/assets")
VOICES = os.path.join(ROOT, "launcher/app/src/voices/assets")
SHERPA = "https://github.com/k2-fsa/sherpa-onnx/releases/download/"

# (where, url, sha256)
FILES = [
    ("launcher/app/libs/sherpa-onnx-1.13.8.aar", SHERPA + "v1.13.8/sherpa-onnx-1.13.8.aar",
     "633c24321e06b1fe79feafa03ea16cbc0f8a286641e2da3559bac91bdb13bd96"),
]
IMAGE_FILES = [
    ("image/third_party/AnySoftKeyboard-1.12.7138.apk", "https://f-droid.org/repo/com.menny.android.anysoftkeyboard_7138.apk",
     "c6c7b58760bde7926cfec293c1af01bcfa1e9cb7b93f6e191b2f9761239c8b71"),
]
# (archive url, base folder, {target path under it: (pattern of the member's file name, sha256)})
ARCHIVES = [
    (SHERPA + "asr-models/sherpa-onnx-streaming-zipformer-en-kroko-2025-08-06.tar.bz2", ASSETS, {
        "asr/en-small/encoder.onnx": ("encoder*.onnx", "d4881c57449d581e0770fd53fa66c2fdc6cd167d92ece7c715e603defc96d9d4"),
        "asr/en-small/decoder.onnx": ("decoder*.onnx", "455ba38466fce8d5a57e7db68a323b684079ca4d9e1dd93a740d9b2429aae3b1"),
        "asr/en-small/joiner.onnx": ("joiner*.onnx", "d406f616736350e2a7df3e39398b78eb2fc1a2ca6973a19d3853fa3227e25b52"),
    }),
    (SHERPA + "asr-models/sherpa-onnx-streaming-zipformer-small-ru-vosk-int8-2025-08-16.tar.bz2", ASSETS, {
        "asr/ru-small/encoder.int8.onnx": ("encoder*.onnx", "e0db705e94ec35d803b1df4f40cda23d064e1142977c80ab288430b109777a9d"),
        "asr/ru-small/decoder.onnx": ("decoder*.onnx", "89b3088a9e20e1ef7f2e85ce1a3478afe6a9c4ac57369cabcc4beb8e95328ea0"),
        "asr/ru-small/joiner.int8.onnx": ("joiner*.onnx", "b55784b071ab7512eab4c7c44e4f5478284ef33c83562cc6a249b972515a31e5"),
    }),
    (SHERPA + "tts-models/vits-piper-en_US-amy-low.tar.bz2", VOICES, {
        "tts/en/model.onnx": ("*.onnx", "8275b02c37c4ce6483b26a91704807e6de0c3f0bf8068e5d3b3598ab0da4253e"),
    }),
    (SHERPA + "tts-models/vits-piper-ru_RU-irina-medium.tar.bz2", VOICES, {
        "tts/ru/model.onnx": ("*.onnx", "44c31fdb9de753d25380b558effb84f250d98acb2cc0971fea78ec40eda98cdd"),
    }),
]


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def have(path: str, sha: str) -> bool:
    if not os.path.isfile(path):
        return False
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest() == sha


def get(url: str) -> bytes:
    print(f"  downloading {url.rsplit('/', 1)[-1]} …", flush=True)
    req = urllib.request.Request(url, headers={"User-Agent": "ember-r1-fetch/1"})
    with urllib.request.urlopen(req, timeout=300) as r:
        return r.read()


def write(path: str, data: bytes) -> None:
    os.makedirs(os.path.dirname(path), exist_ok=True)
    tmp = path + ".part"
    with open(tmp, "wb") as f:
        f.write(data)
    os.replace(tmp, path)


def fetch_file(rel: str, url: str, sha: str) -> None:
    path = os.path.join(ROOT, rel)
    if have(path, sha):
        print(f"ok   {rel}")
        return
    data = get(url)
    if sha256(data) != sha:
        sys.exit(f"FAIL {rel}: checksum mismatch ({sha256(data)})")
    write(path, data)
    print(f"got  {rel}")


def fetch_archive(url: str, base: str, want: dict[str, tuple[str, str]]) -> None:
    todo = {rel: v for rel, v in want.items() if not have(os.path.join(base, rel), v[1])}
    for rel in want:
        if rel not in todo:
            print(f"ok   assets/{rel}")
    if not todo:
        return
    with tarfile.open(fileobj=io.BytesIO(get(url)), mode="r:bz2") as t:
        members = [m for m in t.getmembers() if m.isfile()]
        for rel, (pattern, sha) in todo.items():
            # Several files may match (e.g. encoder.onnx and encoder.int8.onnx): the hash decides.
            found = None
            for m in members:
                if fnmatch.fnmatch(os.path.basename(m.name), pattern):
                    data = t.extractfile(m).read()
                    if sha256(data) == sha:
                        found = data
                        break
            if found is None:
                names = ", ".join(sorted(os.path.basename(m.name) for m in members))
                sys.exit(f"FAIL assets/{rel}: no file matching {pattern} with the pinned hash in the archive ({names})")
            write(os.path.join(base, rel), found)
            print(f"got  assets/{rel}")


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--image", action="store_true", help="also the files the system image build needs")
    ap.add_argument("--no-voices", action="store_true", help="leave out the Piper voices (the R1 downloads them)")
    args = ap.parse_args()
    for rel, url, sha in FILES + (IMAGE_FILES if args.image else []):
        fetch_file(rel, url, sha)
    for url, base, want in ARCHIVES:
        if base == VOICES and args.no_voices:
            continue
        fetch_archive(url, base, want)
    print("all files in place")


if __name__ == "__main__":
    main()
