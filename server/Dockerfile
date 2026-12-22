# syntax=docker/dockerfile:1
FROM python:3.12-slim

ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 R1_DATA=/data R1_ASR_MODEL=/models/asr
WORKDIR /app

# Speech model: GigaAM v4 ru-en with punctuation (MIT), sherpa-onnx export. Pinned by sha256.
ARG ASR_NAME=sherpa-onnx-nemo-transducer-punct-giga-am-v4-ru-en-2026-11-28
ARG ASR_SHA256=e4221f872c942dd8b552df3c855eb7a7a01ab11893a0aceae7578bef2b5b2b23
RUN python - <<PY
import hashlib, tarfile, urllib.request, os
url = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/${ASR_NAME}.tar.bz2"
path = "/tmp/asr.tar.bz2"
urllib.request.urlretrieve(url, path)
digest = hashlib.sha256(open(path, "rb").read()).hexdigest()
assert digest == "${ASR_SHA256}", f"model checksum mismatch: {digest}"
keep = {"encoder.int8.onnx", "decoder.onnx", "joiner.onnx", "tokens.txt", "LICENSE"}
os.makedirs("/models/asr")
with tarfile.open(path) as t:
    for m in t.getmembers():
        name = os.path.basename(m.name)
        if m.isfile() and name in keep:
            m.name = name
            t.extract(m, "/models/asr", filter="data")
os.remove(path)
print(sorted(os.listdir("/models/asr")))
PY

# Spanish speech for the R1 itself (served by /v1/speech/pack, not run here): Kroko es recognition (CC-BY-SA 4.0, Banafo),
# Piper es_MX claude voice (Apache-2.0). The launcher pins the SHA-256 of each file: another version needs a new launcher.
RUN python - <<PY
import hashlib, io, os, tarfile, urllib.request
base = "https://github.com/k2-fsa/sherpa-onnx/releases/download/"
packs = [
    ("asr-models/sherpa-onnx-streaming-zipformer-es-kroko-2025-08-06.tar.bz2", "31b2230a95d23290b308b393da930015a4b2105cb3abb9367aed35f7fcf29cf1",
     {"encoder.onnx": "encoder.onnx", "decoder.onnx": "decoder.onnx", "joiner.onnx": "joiner.onnx", "tokens.txt": "tokens.txt"}),
    ("tts-models/vits-piper-es_MX-claude-high-int8.tar.bz2", "0f9fc9c07d2e17bdc0f5f33a657addae92085da85704cb86a861e59d32f3bbfa",
     {"es_MX-claude-high.onnx": "voice.onnx", "tokens.txt": "voice-tokens.txt"}),
]
os.makedirs("/models/packs/es")
for path, sha, keep in packs:
    raw = urllib.request.urlopen(base + path).read()
    digest = hashlib.sha256(raw).hexdigest()
    assert digest == sha, f"{path}: checksum mismatch: {digest}"
    with tarfile.open(fileobj=io.BytesIO(raw)) as t:
        for m in t.getmembers():
            name = os.path.basename(m.name)
            if m.isfile() and name in keep:
                with open(f"/models/packs/es/{keep[name]}", "wb") as f:
                    f.write(t.extractfile(m).read())
print(sorted(os.listdir("/models/packs/es")))
PY

# Libraries exactly as in uv.lock (versions and hashes): a rebuild gets what the tests ran on. To update: `uv lock --upgrade`, tests, commit.
COPY pyproject.toml uv.lock ./
RUN pip install --no-cache-dir uv==0.9.22 \
    && uv export --frozen --no-dev --no-emit-project -o /tmp/requirements.txt \
    && pip install --no-cache-dir --require-hashes -r /tmp/requirements.txt \
    && pip uninstall -y uv && rm /tmp/requirements.txt

COPY r1server ./r1server
RUN pip install --no-cache-dir --no-deps . && useradd -u 10001 -m r1 && mkdir -p /data && chown r1 /data
USER r1
VOLUME /data
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=3s CMD python -c "import urllib.request,sys; sys.exit(0 if urllib.request.urlopen('http://127.0.0.1:8080/v1/health').status==200 else 1)"
CMD ["r1-server", "serve"]
