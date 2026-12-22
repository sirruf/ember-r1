"""Real model check; runs only where R1_ASR_MODEL points at GigaAM v4 and R1_TEST_WAVS at 16 kHz WAVs."""
import os
import wave
from pathlib import Path

import pytest

from r1server.speech import Asr

MODEL = os.environ.get("R1_ASR_MODEL")
WAVS = os.environ.get("R1_TEST_WAVS")
pytestmark = pytest.mark.skipif(not (MODEL and WAVS), reason="no model or WAVs on this machine")


def pcm(name: str) -> bytes:
    with wave.open(str(Path(WAVS) / name)) as w:
        assert w.getframerate() == 16000 and w.getnchannels() == 1
        return w.readframes(w.getnframes())


def test_ru_and_en_with_punctuation():
    asr = Asr(MODEL)
    ru, _ = asr.transcribe(pcm("ru1.wav"))
    en, _ = asr.transcribe(pcm("en2.wav"))
    assert ru.startswith("Да, переносим на пятницу.")
    assert en == "Please check the launcher build and tell me if it fails."
