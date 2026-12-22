#!/usr/bin/env python3
"""EMBER//OS interface sounds, synthesized from scratch (no samples, nothing to license).

    python3 tools/sfx.py [<out-dir>] [--demo]      # default out: app/src/main/res/raw

Writes 48 kHz mono 16-bit WAV, one file per cue, named sfx_<cue>.wav (res/raw needs lower-case names). --demo also writes demo.wav: every cue in a row with gaps,
to listen to a whole style at once. Every sound is a few lines below: change a number, rerun.
"""
import argparse
import os
import wave

import numpy as np

SR = 48000
RNG = np.random.default_rng(7)  # fixed seed: the same noise every build


# ---------- building blocks ----------

def t(dur):
    return np.arange(int(SR * dur)) / SR


def phase(freq, dur):
    """Phase for a constant or swept frequency. A sweep shorter than dur holds its last value."""
    n = len(t(dur))
    f = np.asarray(freq, dtype=float)
    f = np.full(n, float(f)) if f.ndim == 0 else np.concatenate([f, np.full(max(0, n - len(f)), f[-1])])[:n]
    return 2 * np.pi * np.cumsum(f) / SR


def sweep(f0, f1, dur, curve=1.0):
    x = np.linspace(0, 1, int(SR * dur)) ** curve
    return f0 * (f1 / f0) ** x  # exponential: sounds even


def sine(freq, dur):
    return np.sin(phase(freq, dur))


def square(freq, dur, duty=0.5):
    p = (phase(freq, dur) / (2 * np.pi)) % 1.0
    return np.where(p < duty, 1.0, -1.0)


def tri(freq, dur):
    p = (phase(freq, dur) / (2 * np.pi)) % 1.0
    return 4 * np.abs(p - 0.5) - 1


def noise(dur):
    return RNG.uniform(-1, 1, int(SR * dur))


def fm(carrier, ratio, index, dur):
    m = np.sin(phase(np.asarray(carrier) * ratio, dur)) * index
    return np.sin(phase(carrier, dur) + m)


def env(n, a=0.002, d=0.05, s=0.0, r=0.0, hold=0.0):
    """Attack / decay to sustain / hold / release, all in seconds; n = samples."""
    out = np.zeros(n)
    i = 0
    for seg, start, end in ((a, 0, 1), (d, 1, s), (hold, s, s), (r, s, 0)):
        k = min(int(SR * seg), n - i)
        if k > 0:
            out[i:i + k] = np.linspace(start, end, k, endpoint=False)
            i += k
    return out


def perc(x, a=0.001, decay=0.06):
    """Percussive: fast attack, exponential decay."""
    n = len(x)
    e = np.exp(-np.arange(n) / (SR * decay))
    k = max(1, int(SR * a))
    e[:k] *= np.linspace(0, 1, k)
    return x * e


def lowpass(x, cutoff):
    """One-pole low-pass; cutoff may be an array (a sweeping filter)."""
    c = np.broadcast_to(np.asarray(cutoff, dtype=float), x.shape)
    a = 1 - np.exp(-2 * np.pi * c / SR)
    y = np.empty_like(x)
    acc = 0.0
    for i in range(len(x)):
        acc += a[i] * (x[i] - acc)
        y[i] = acc
    return y


def highpass(x, cutoff):
    return x - lowpass(x, cutoff)


def crush(x, bits=6, hold=4):
    """Bit and sample-rate reduction: the 'terminal' grit."""
    q = 2 ** (bits - 1)
    y = np.round(x * q) / q
    return np.repeat(y[::hold], hold)[:len(x)]


def drive(x, k=2.0):
    return np.tanh(x * k) / np.tanh(k)


def room(x, size=0.18, mix=0.18, tail=0.35):
    """Small dark room: convolution with decaying filtered noise (FFT, numpy only)."""
    ir = lowpass(noise(tail), 3500) * np.exp(-np.arange(int(SR * tail)) / (SR * size * 0.5))
    ir /= np.abs(ir).sum() / 6
    n = len(x) + len(ir)
    wet = np.fft.irfft(np.fft.rfft(x, n) * np.fft.rfft(ir, n), n)
    dry = np.concatenate([x, np.zeros(len(ir))])
    return dry * (1 - mix) + wet * mix


def seq(*parts, gap=0.0):
    out = []
    for p in parts:
        out += [p, np.zeros(int(SR * gap))]
    return np.concatenate(out[:-1]) if out else np.zeros(0)


def at(total, *placed):
    """Mix (start_seconds, signal) pairs into one buffer of total seconds."""
    out = np.zeros(int(SR * total))
    for start, s in placed:
        i = int(SR * start)
        s = s[:len(out) - i]
        out[i:i + len(s)] += s
    return out


def note(n):
    """MIDI note number to Hz."""
    return 440.0 * 2 ** ((n - 69) / 12)


# ---------- the "terminal" style (chosen 2026-12-19) ----------
# Dry square waves, bit-crushed, high and short, like a CRT terminal. Wheel ticks are off by default in the app.

def terminal():
    s = {}
    s["tick"] = crush(perc(square(2400, 0.012, 0.3), decay=0.003), 5, 3) * 0.35
    s["tick_edge"] = crush(perc(square(sweep(300, 120, 0.05), 0.05), decay=0.02), 5, 6) * 0.5
    s["select"] = crush(seq(perc(square(1320, 0.03, 0.25), decay=0.012),
                            perc(square(1980, 0.05, 0.25), decay=0.02)), 6, 2) * 0.4
    s["back"] = crush(seq(perc(square(1320, 0.03, 0.25), decay=0.012),
                          perc(square(880, 0.05, 0.25), decay=0.02)), 6, 2) * 0.4
    s["listen_start"] = crush(perc(square(sweep(600, 2400, 0.09, 0.7), 0.11, 0.4), decay=0.06), 6, 2) * 0.35
    s["listen_end"] = crush(perc(square(sweep(2400, 900, 0.08, 0.7), 0.1, 0.4), decay=0.05), 6, 2) * 0.35
    s["cancel"] = crush(perc(noise(0.08), decay=0.025) * 0.6 + perc(square(220, 0.08), decay=0.03) * 0.4, 4, 8) * 0.45
    s["answer"] = crush(at(0.3, *[(i * 0.045, perc(square(f, 0.04, 0.2), decay=0.015))
                                 for i, f in enumerate((1760, 2093, 2637, 2093, 3136))]), 6, 2) * 0.3
    s["error"] = crush(seq(perc(square(196, 0.09), decay=0.06), perc(square(147, 0.16), decay=0.1), gap=0.03), 5, 4) * 0.45
    s["notify"] = crush(seq(perc(square(2637, 0.05, 0.25), decay=0.03),
                            perc(square(3520, 0.09, 0.25), decay=0.05), gap=0.02), 6, 2) * 0.35
    s["flash"] = crush(perc(square(1568, 0.05, 0.12), decay=0.02), 6, 2) * 0.3
    boot = at(1.6,
              (0.00, crush(perc(noise(0.25), decay=0.08) * 0.4, 4, 10)),
              *[(0.18 + i * 0.07, perc(square(note(n), 0.06, 0.3), decay=0.03) * 0.5)
                for i, n in enumerate((57, 64, 69, 72, 76, 81))],
              (0.62, perc(square(note(81), 0.9, 0.5), a=0.003, decay=0.35) * 0.4),
              (0.62, perc(square(note(69) * 1.004, 0.9, 0.5), a=0.003, decay=0.35) * 0.3))
    s["boot"] = crush(boot, 6, 2) * 0.5

    # Shutter: a noise burst and a low click.
    s["shutter"] = crush(perc(highpass(noise(0.07), 1500), decay=0.012) * 0.7
                         + at(0.07, (0.035, perc(square(330, 0.03), decay=0.01) * 0.5)), 5, 3) * 0.5
    # Cable in: three rising notes; low battery: two falling, slow.
    s["charge"] = crush(at(0.36, *[(i * 0.08, perc(square(note(n), 0.08, 0.3), decay=0.05))
                                   for i, n in enumerate((72, 76, 79, 84))]), 6, 2) * 0.35
    s["battery_low"] = crush(seq(perc(square(note(72), 0.18, 0.4), decay=0.1),
                                 perc(square(note(65), 0.3, 0.4), decay=0.18), gap=0.08), 6, 2) * 0.4
    # MESH message: a radio-packet chirp, data bits, then a tone.
    bits = at(0.2, *[(i * 0.022, perc(square(3000 if b else 2200, 0.018, 0.5), decay=0.008))
                      for i, b in enumerate((1, 0, 1, 1, 0, 1, 0, 0))])
    s["mesh"] = crush(seq(bits, perc(square(note(88), 0.14, 0.25), decay=0.08), gap=0.02), 6, 2) * 0.3
    # Timer done: a short repeated pattern (plays once; the alarm loops).
    s["timer"] = crush(at(1.2, *[(k * 0.4 + i * 0.08, perc(square(note(n), 0.07, 0.3), decay=0.04))
                                 for k in range(3) for i, n in enumerate((84, 84, 91))]), 6, 2) * 0.5
    # Alarm: one 2 s bar that loops seamlessly (ends in silence before the bar repeats).
    bar = [(0.0, 79), (0.12, 84), (0.24, 88), (0.36, 91), (0.6, 79), (0.72, 84), (0.84, 88), (0.96, 91), (1.08, 96)]
    s["alarm"] = crush(at(2.0, *[(st, perc(square(note(n), 0.11, 0.35), decay=0.07)) for st, n in bar]), 6, 2) * 0.6
    # SOS: · · · — — — · · · in a harsh square, unmistakable; it must be loud.
    u = 0.09
    sos = []
    pos = 0.0
    for sym in "...---...":
        d = u if sym == "." else u * 3
        sos.append((pos, env(int(SR * d), a=0.002, d=0.0, s=1.0, hold=d - 0.01, r=0.008) * square(1000, d)))
        pos += d + u
    s["sos"] = crush(at(pos + u * 3, *sos), 5, 2) * 0.8
    return s


ORDER = ["boot", "tick", "tick", "tick", "tick_edge", "select", "back", "listen_start", "listen_end",
         "answer", "cancel", "error", "notify", "flash", "shutter", "charge", "battery_low", "mesh", "timer",
         "alarm", "alarm", "sos"]


def write(path, x):
    x = np.asarray(x, dtype=float)
    peak = np.max(np.abs(x)) or 1.0
    if peak > 0.98:
        x = x / peak * 0.98
    fade = min(len(x), int(SR * 0.004))  # no click at the end
    x[-fade:] *= np.linspace(1, 0, fade)
    with wave.open(path, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SR)
        w.writeframes((x * 32767).astype("<i2").tobytes())


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("out", nargs="?", default=os.path.join(os.path.dirname(__file__), "..", "app/src/main/res/raw"))
    ap.add_argument("--demo", action="store_true", help="also demo.wav, all cues in a row (not into res/raw!)")
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    cues = terminal()
    for name, x in cues.items():
        write(os.path.join(a.out, f"sfx_{name}.wav"), x)
    if a.demo:
        gap = np.zeros(int(SR * 0.45))
        write(os.path.join(a.out, "demo.wav"), np.concatenate([np.concatenate([cues[n], gap]) for n in ORDER]))
    print(len(cues), "cues ->", os.path.normpath(a.out))


if __name__ == "__main__":
    main()
