"""Synthesize a calm, minimal lo-fi / electronic bed for the demo video -> music.wav

44.1 kHz stereo 16-bit, ~100 s, 100 BPM, Am7 - Fmaj7 - Cadd9 - G6 (two bars each).
Layers: detuned sine+triangle pads (slow attack/release), sub on chord roots,
very soft kick on beats 1 and 3, sparse off-beat hat ticks, a few soft bell notes,
one shared synthetic reverb. 3 s fade in, 6 s fade out, peak normalized to -6 dBFS.
Deterministic (fixed seed). Pure numpy.
"""
import os
import sys
import wave

import numpy as np

SR = 44100
BPM = 100
BEAT = 60.0 / BPM
BAR = 4 * BEAT
DUR = float(sys.argv[1]) if len(sys.argv) > 1 else 100.0
N = int(DUR * SR)
OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "music.wav")
rng = np.random.default_rng(1234)


def midi(n):
    return 440.0 * 2 ** ((n - 69) / 12)


# MIDI voicings with smooth voice leading. Root is for the sub.
CHORDS = [
    {"name": "Am7",   "root": 33, "notes": [57, 60, 64, 67]},       # A3 C4 E4 G4
    {"name": "Fmaj7", "root": 29, "notes": [53, 57, 60, 64]},       # F3 A3 C4 E4
    {"name": "Cadd9", "root": 36, "notes": [55, 60, 62, 64]},       # G3 C4 D4 E4
    {"name": "G6",    "root": 31, "notes": [55, 59, 62, 64]},       # G3 B3 D4 E4
]
BARS_PER_CHORD = 2


def tri(phase):
    return (2 / np.pi) * np.arcsin(np.sin(phase))


def env_asr(n, attack, release, sr=SR):
    """Attack / sustain / release envelope over n samples (release inside n)."""
    e = np.ones(n, np.float32)
    a = min(int(attack * sr), n)
    r = min(int(release * sr), n - a)
    if a:
        e[:a] = 0.5 - 0.5 * np.cos(np.linspace(0, np.pi, a))
    if r:
        e[n - r:] *= 0.5 + 0.5 * np.cos(np.linspace(0, np.pi, r))
    return e


def fft_filter(x, lo=None, hi=None, tilt=0.0):
    """Zero-phase spectral filter on a mono signal: smooth lowpass/highpass (+ optional tilt dB/oct)."""
    n = len(x)
    X = np.fft.rfft(x)
    f = np.fft.rfftfreq(n, 1 / SR)
    g = np.ones_like(f)
    if hi:
        g *= 1 / np.sqrt(1 + (f / hi) ** 4)            # ~12 dB/oct
    if lo:
        g *= 1 / np.sqrt(1 + (lo / np.maximum(f, 1e-3)) ** 4)
    if tilt:
        g *= (np.maximum(f, 20) / 1000) ** (tilt / 6.02)
    return np.fft.irfft(X * g, n).astype(np.float32)


def fft_convolve(x, ir):
    n = len(x) + len(ir) - 1
    size = 1 << (n - 1).bit_length()
    y = np.fft.irfft(np.fft.rfft(x, size) * np.fft.rfft(ir, size), size)[: len(x)]
    return y.astype(np.float32)


def reverb_ir(seconds=3.2, seed=0):
    r = np.random.default_rng(seed)
    n = int(seconds * SR)
    t = np.arange(n) / SR
    ir = r.standard_normal(n).astype(np.float32) * np.exp(-t * 6.9 / seconds)  # -60 dB at `seconds`
    ir = fft_filter(ir, lo=180, hi=5200)          # darker, no mud
    ir[: int(0.012 * SR)] = 0                      # 12 ms predelay
    return ir / np.sqrt(np.sum(ir ** 2))


def place(buf, start_s, sig):
    i = int(start_s * SR)
    if i >= len(buf):
        return
    j = min(len(buf), i + len(sig))
    buf[i:j] += sig[: j - i]


# ------------------------------------------------------------------ layers
padL = np.zeros(N, np.float32)
padR = np.zeros(N, np.float32)
sub = np.zeros(N, np.float32)
kick = np.zeros(N, np.float32)
hatL = np.zeros(N, np.float32)
hatR = np.zeros(N, np.float32)
bell = np.zeros(N, np.float32)

n_bars = int(np.ceil(DUR / BAR)) + 1
chord_len = BAR * BARS_PER_CHORD
n_chords = int(np.ceil(DUR / chord_len)) + 1

# Pads: each chord note = two sines detuned +-7 cents (panned L/R) + a quiet triangle in the middle.
for ci in range(n_chords):
    ch = CHORDS[ci % len(CHORDS)]
    start = ci * chord_len - 0.35                      # slight anticipation, overlaps previous release
    length = chord_len + 1.9                           # long release tail into the next chord
    n = int(length * SR)
    t = np.arange(n) / SR
    env = env_asr(n, attack=1.4, release=2.0)
    for k, m in enumerate(ch["notes"]):
        f = midi(m)
        cents = 7
        fl, fr = f * 2 ** (-cents / 1200), f * 2 ** (cents / 1200)
        ph = rng.uniform(0, 2 * np.pi, 3)
        trem = 1 + 0.08 * np.sin(2 * np.pi * (0.13 + 0.03 * k) * t + ph[0])
        vol = 0.11 * (0.85 if k == 0 else 1.0)
        s_l = np.sin(2 * np.pi * fl * t + ph[1]) + 0.22 * tri(2 * np.pi * f * t + ph[2])
        s_r = np.sin(2 * np.pi * fr * t + ph[2]) + 0.22 * tri(2 * np.pi * f * t + ph[1])
        place(padL, max(start, 0), (s_l * env * trem * vol)[int(max(0, -start) * SR):])
        place(padR, max(start, 0), (s_r * env * trem * vol)[int(max(0, -start) * SR):])

    # Sub on the root, enters on chord 2. Pure sine an octave below the root region.
    if ci >= 1:
        f0 = midi(ch["root"])
        sn = int((chord_len + 0.4) * SR)
        st = np.arange(sn) / SR
        s = np.sin(2 * np.pi * f0 * st) * env_asr(sn, 0.25, 0.6) * 0.13
        place(sub, ci * chord_len, s)

# Kick: beats 1 and 3, from bar 5 on. Very soft, rounded, short.
kn = int(0.42 * SR)
kt = np.arange(kn) / SR
k_freq = 46 + 70 * np.exp(-kt * 28)
k_phase = 2 * np.pi * np.cumsum(k_freq) / SR
k_sig = np.sin(k_phase) * np.exp(-kt * 9.5) * (1 - np.exp(-kt * 900))
k_sig = k_sig.astype(np.float32) * 0.42
# Hat: tiny highpassed noise tick.
hn = int(0.045 * SR)
ht = np.arange(hn) / SR

for b in range(n_bars):
    bar_t = b * BAR
    if b >= 4:
        for beat in (0, 2):
            place(kick, bar_t + beat * BEAT, k_sig)
    if b >= 8:
        for beat in range(4):
            # sparse: the "and" of beats 2 and 4 always, others sometimes
            if beat in (1, 3) or rng.random() < 0.35:
                noise = rng.standard_normal(hn + 2).astype(np.float32)
                hp = np.diff(np.diff(noise))                 # crude 2nd-order highpass
                h = hp * np.exp(-ht * 120) * (0.020 + 0.010 * rng.random())
                pan = rng.uniform(-0.35, 0.35)
                tt = bar_t + beat * BEAT + BEAT / 2 + rng.normal(0, 0.006)  # off-beat, tiny swing jitter
                place(hatL, tt, h * (1 - pan))
                place(hatR, tt, h * (1 + pan))

# Bell: a few soft FM-ish notes on chord tones, sparse, from bar 9.
bn = int(2.6 * SR)
bt = np.arange(bn) / SR
for b in range(8, n_bars):
    if rng.random() < 0.55:
        ch = CHORDS[(b // BARS_PER_CHORD) % len(CHORDS)]
        m = rng.choice(ch["notes"]) + 12
        f = midi(m)
        mod = np.sin(2 * np.pi * f * 2.0 * bt) * 1.1 * np.exp(-bt * 5)
        s = np.sin(2 * np.pi * f * bt + mod) * np.exp(-bt * 2.6) * (1 - np.exp(-bt * 400)) * 0.05
        beat = rng.choice([1.5, 2.5, 3.0])
        place(bell, b * BAR + beat * BEAT, s.astype(np.float32))

# ------------------------------------------------------------------ mix
padL = fft_filter(padL, lo=90, hi=2600)
padR = fft_filter(padR, lo=90, hi=2600)
bell = fft_filter(bell, lo=300, hi=6000)
sub = fft_filter(sub, hi=160)
hatL = fft_filter(hatL, lo=6000, hi=13000)
hatR = fft_filter(hatR, lo=6000, hi=13000)

# Reverb send (pads, bell, a touch of hats), different IR per side for width.
sendL = padL * 0.55 + bell * 0.9 + hatL * 0.5
sendR = padR * 0.55 + bell * 0.9 + hatR * 0.5
revL = fft_convolve(sendL, reverb_ir(3.4, seed=11))
revR = fft_convolve(sendR, reverb_ir(3.4, seed=29))

bell_echo = np.zeros_like(bell)                     # one dotted-eighth echo, panned opposite
d = int(BEAT * 0.75 * SR)
bell_echo[d:] = bell[:-d] * 0.45

L = padL + sub + kick + hatL + bell * 0.8 + bell_echo * 0.2 + revL * 0.30
R = padR + sub + kick + hatR + bell * 0.6 + bell_echo * 0.6 + revR * 0.30

# gentle warmth: soft saturation then a whisper of tilt to keep it dark and smooth
L = np.tanh(L * 1.3) / 1.3
R = np.tanh(R * 1.3) / 1.3
L = fft_filter(L, lo=28, tilt=-0.6)
R = fft_filter(R, lo=28, tilt=-0.6)

# fades
t = np.arange(N) / SR
fade = np.ones(N, np.float32)
fi, fo = int(3 * SR), int(6 * SR)
fade[:fi] = np.linspace(0, 1, fi) ** 2
fade[N - fo:] = np.linspace(1, 0, fo) ** 1.6
L *= fade
R *= fade

# normalize to -6 dBFS peak
peak = max(np.abs(L).max(), np.abs(R).max())
g = 10 ** (-6 / 20) / peak
L *= g
R *= g

st = np.empty(N * 2, np.int16)
st[0::2] = np.clip(L * 32767, -32768, 32767).astype(np.int16)
st[1::2] = np.clip(R * 32767, -32768, 32767).astype(np.int16)
with wave.open(OUT, "wb") as w:
    w.setnchannels(2)
    w.setsampwidth(2)
    w.setframerate(SR)
    w.writeframes(st.tobytes())

rms = np.sqrt(np.mean(np.concatenate([L, R]) ** 2))
print(f"music.wav: {DUR:.1f}s, {SR} Hz stereo, peak {20 * np.log10(max(np.abs(L).max(), np.abs(R).max())):.2f} dBFS, "
      f"RMS {20 * np.log10(rms):.1f} dBFS, {os.path.getsize(OUT) / 1e6:.1f} MB")
