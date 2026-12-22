"""Server-side speech to text: the clean pass after the device's live draft.

GigaAM v4 ru-en (MIT, salute-developers) through sherpa-onnx: Russian and English in one model,
with punctuation and case. Audio is decoded in memory and never written to disk.
"""
from __future__ import annotations

import os
import threading
import time
from pathlib import Path

SAMPLE_RATE = 16_000
MAX_SECONDS = 30


class Asr:
    def __init__(self, model_dir: str | Path, threads: int = 4):
        self.dir = Path(model_dir)
        self.threads = threads
        self._rec = None
        self._lock = threading.Lock()  # one decode at a time: a single R1 per person, no queue needed

    def _recognizer(self):
        if self._rec is None:
            import sherpa_onnx  # heavy import only where the model exists

            d = self.dir
            self._rec = sherpa_onnx.OfflineRecognizer.from_transducer(
                encoder=str(d / "encoder.int8.onnx"), decoder=str(d / "decoder.onnx"),
                joiner=str(d / "joiner.onnx"), tokens=str(d / "tokens.txt"),
                model_type="nemo_transducer", num_threads=self.threads)
        return self._rec

    def warm(self) -> None:
        with self._lock:
            self._recognizer()

    def transcribe(self, pcm16le: bytes) -> tuple[str, int]:
        """16 kHz mono 16-bit PCM → (text, decode ms)."""
        import numpy as np

        samples = np.frombuffer(pcm16le, dtype="<i2").astype(np.float32) / 32768.0
        with self._lock:
            rec = self._recognizer()
            t0 = time.perf_counter()
            stream = rec.create_stream()
            stream.accept_waveform(SAMPLE_RATE, samples)
            rec.decode_stream(stream)
            return stream.result.text.strip(), int((time.perf_counter() - t0) * 1000)


class FakeAsr:
    """Tests and machines without the model."""

    def __init__(self, text: str = "Да, переносим на пятницу."):
        self.text = text
        self.calls: list[int] = []

    def warm(self) -> None:
        pass

    def transcribe(self, pcm16le: bytes) -> tuple[str, int]:
        self.calls.append(len(pcm16le))
        return self.text, 1


def from_env():
    """R1_ASR_MODEL=<dir with encoder.int8.onnx…>; without it the endpoint answers 503 and the device keeps its draft."""
    d = os.environ.get("R1_ASR_MODEL", "/models/asr")
    if (Path(d) / "encoder.int8.onnx").exists():
        return Asr(d, int(os.environ.get("R1_ASR_THREADS", "4")))
    return None
