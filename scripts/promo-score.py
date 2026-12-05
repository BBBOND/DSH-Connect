#!/usr/bin/env python3
"""Build the promo's original ambient score (requires numpy and ffmpeg).

No sampled audio, downloaded music, voice cloning, or external service is used.
Run from any directory: python3 scripts/promo-score.py
"""
from pathlib import Path
import subprocess
import wave

import numpy as np

ROOT = Path(__file__).resolve().parents[1]
RATE = 48_000
DURATION = 45
work = ROOT / 'docs/promo/.render'
assets = ROOT / 'docs/promo/assets'
work.mkdir(parents=True, exist_ok=True)
assets.mkdir(parents=True, exist_ok=True)
mix = np.zeros((RATE * DURATION, 2), dtype=np.float64)


def note(start, seconds, frequency, gain, pan=0.0, kind='bell'):
    start_sample = round(start * RATE)
    count = min(round(seconds * RATE), len(mix) - start_sample)
    if count <= 0:
        return
    time = np.arange(count) / RATE
    if kind == 'pad':
        attack = np.minimum(time / 1.1, 1)
        release = np.minimum((seconds - time) / 1.5, 1)
        envelope = attack * release
        tone = (np.sin(2 * np.pi * frequency * time)
                + .24 * np.sin(2 * np.pi * frequency * 1.002 * time)
                + .13 * np.sin(2 * np.pi * frequency * 2 * time)) / 1.37
    elif kind == 'bass':
        envelope = np.minimum(time / .02, 1) * np.exp(-time * 6)
        tone = np.sin(2 * np.pi * frequency * time)
    else:
        envelope = np.minimum(time / .008, 1) * np.exp(-time * 4.8)
        tone = (np.sin(2 * np.pi * frequency * time)
                + .12 * np.sin(2 * np.pi * frequency * 3 * time)) / 1.12
    signal = tone * envelope * gain
    pan = min(1, max(-1, pan))
    mix[start_sample:start_sample + count, 0] += signal * np.sqrt((1 - pan) / 2)
    mix[start_sample:start_sample + count, 1] += signal * np.sqrt((1 + pan) / 2)


chords = [
    [146.832, 184.997, 220.000, 277.183],
    [123.471, 146.832, 184.997, 220.000],
    [97.999, 123.471, 146.832, 184.997],
    [110.000, 164.814, 246.942, 277.183],
]
for bar in range(9):
    chord = chords[bar % len(chords)]
    for voice, frequency in enumerate(chord):
        note(bar * 5, 5.9, frequency * 2, .033, (voice - 1.5) / 3, 'pad')

# A gentle 96 BPM arpeggio; enough pulse to support the transitions.
beat = 60 / 96
pattern = [0, 2, 1, 3, 2, 1, 3, 2]
for step in range(int(DURATION / (beat / 2))):
    at = step * beat / 2
    chord = chords[int(at / 5) % len(chords)]
    frequency = chord[pattern[step % len(pattern)]] * 4
    note(at, 1.0, frequency, .018 if step % 2 == 0 else .011, -.3 if step % 2 else .3)
    if step % 4 == 0:
        note(at, .55, chord[0] / 2, .032, 0, 'bass')

# Soft, original UI confirmation tones, aligned with the HTML timeline.
for at in [8.3, 16.0, 17.9, 25.4, 31.3]:
    note(at, .19, 880, .036, -.08)
    note(at + .08, .28, 1318.51, .023, .1)

# Very short stereo echoes create space without obscuring UI sounds.
dry = mix.copy()
for delay, gain in [(.1875, .14), (.375, .07)]:
    offset = round(delay * RATE)
    mix[offset:, 0] += dry[:-offset, 1] * gain
    mix[offset:, 1] += dry[:-offset, 0] * gain
time = np.arange(len(mix)) / RATE
fade = np.minimum(time / 1.4, 1) * np.minimum((DURATION - time) / 2.3, 1)
mix *= fade[:, None]
mix *= .27 / max(np.max(np.abs(mix)), 1e-9)
pcm = (np.clip(mix, -1, 1) * 32767).astype('<i2')
wav = work / 'score.wav'
with wave.open(str(wav), 'wb') as output:
    output.setnchannels(2)
    output.setsampwidth(2)
    output.setframerate(RATE)
    output.writeframes(pcm.tobytes())
subprocess.run([
    'ffmpeg', '-hide_banner', '-loglevel', 'error', '-y', '-i', str(wav),
    '-c:a', 'aac', '-b:a', '192k', '-movflags', '+faststart',
    str(assets / 'score.m4a'),
], check=True)
print('Original soundtrack: 45 seconds, stereo 48 kHz AAC; peak −11.4 dBFS.')
