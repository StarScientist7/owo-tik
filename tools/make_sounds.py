#!/usr/bin/env python3
"""Synthesise OWO TIK's sounds from scratch (no samples, no copyright).
Media-lab sounds: tape button, shutter, marimba, bells. Output: app/src/main/res/raw/*.ogg"""
import numpy as np, wave, subprocess, pathlib, tempfile

SR = 44100
OUT = pathlib.Path(__file__).resolve().parent.parent / "app/src/main/res/raw"

def t(sec): return np.arange(int(SR * sec)) / SR

def env(n, attack=0.003, decay=0.1):
    x = np.arange(n) / SR
    a = np.clip(x / attack, 0, 1)
    return a * np.exp(-x / decay)

def marimba(f, sec=0.9, decay=0.28):
    x = t(sec)
    tone = np.sin(2*np.pi*f*x) + 0.25*np.sin(2*np.pi*f*3.93*x)*np.exp(-x/0.05)   # woody 4th partial dies fast
    return tone * env(len(x), 0.002, decay)

def bell(f, sec=2.2, decay=0.7):
    x = t(sec)
    parts = [(1, 1, 1), (2.0, 0.45, 0.6), (2.76, 0.3, 0.4), (5.4, 0.12, 0.2)]   # soft inharmonic bell
    tone = sum(a*np.sin(2*np.pi*f*r*x)*np.exp(-x/(decay*d)) for r, a, d in parts)
    return tone * np.clip(x / 0.004, 0, 1)

def noise(sec, lo, hi):
    n = int(SR*sec); spec = np.fft.rfft(np.random.default_rng(7).standard_normal(n))
    fr = np.fft.rfftfreq(n, 1/SR); spec[(fr < lo) | (fr > hi)] = 0
    return np.fft.irfft(spec, n)

def mix(*parts):
    n = max(len(p) + int(o*SR) for o, p in parts); y = np.zeros(n)
    for o, p in parts: s = int(o*SR); y[s:s+len(p)] += p
    return y

def save(name, y, peak_db=-6.0):
    y = y / (np.max(np.abs(y)) + 1e-9) * 10**(peak_db/20)
    fade = min(len(y), int(SR*0.01)); y[-fade:] *= np.linspace(1, 0, fade)
    with tempfile.NamedTemporaryFile(suffix=".wav") as tmp:
        with wave.open(tmp.name, "wb") as w:
            w.setnchannels(1); w.setsampwidth(2); w.setframerate(SR)
            w.writeframes((y*32767).astype(np.int16).tobytes())
        subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", tmp.name, "-c:a", "libvorbis", "-q:a", "5",
                        str(OUT / f"{name}.ogg")], check=True)
    print(f"{name}.ogg  {len(y)/SR:.2f}s")

OUT.mkdir(parents=True, exist_ok=True)
# link pasted / shared in: a tape-deck button - plastic click with a small low thump
x = t(0.07)
click = noise(0.07, 1800, 7000)*env(len(x), 0.0004, 0.005) + 0.6*np.sin(2*np.pi*140*x)*env(len(x), 0.001, 0.02)
save("paste", mix((0, click), (0.035, 0.5*noise(0.05, 2500, 8000)*env(int(SR*0.05), 0.0004, 0.004))), -10)
# video/audio saved: bright two-note marimba "ta-da", C6 then G6, with a quiet octave on top
save("saved", mix((0, marimba(1046.5, 0.6, 0.2)), (0.1, marimba(1568.0, 1.0, 0.32)), (0.1, 0.22*marimba(3136.0, 0.5, 0.1))), -7)
# picture saved: a camera shutter - two quick mechanical clicks and a tiny spring
x1 = t(0.05); x2 = t(0.08)
c1 = noise(0.05, 2500, 9000)*env(len(x1), 0.0003, 0.006) + 0.5*np.sin(2*np.pi*220*x1)*env(len(x1), 0.001, 0.012)
c2 = noise(0.08, 1500, 7000)*env(len(x2), 0.0003, 0.01) + 0.4*np.sin(2*np.pi*180*x2)*env(len(x2), 0.001, 0.02)
save("shutter", mix((0, c1), (0.075, c2)), -8)
# download failed: two soft falling tones, G4 then E-flat 4 (sad, not harsh)
def soft(f, sec, decay):
    x = t(sec); return (np.sin(2*np.pi*f*x) + 0.15*np.sin(2*np.pi*f*2*x)) * env(len(x), 0.01, decay)
save("failed", mix((0, soft(392.0, 0.35, 0.14)), (0.16, soft(311.1, 0.6, 0.25))), -10)
# queued for free Wi-Fi: a gentle "later" - two soft bells falling a fourth
save("queued", mix((0, 0.9*bell(1174.7, 1.2, 0.35)), (0.15, bell(880.0, 1.5, 0.45))), -11)
# yt-dlp updated: a quick rising bell sparkle E6 G6 C7
save("fresh", mix((0, bell(1318.5, 1.0, 0.3)), (0.07, bell(1568.0, 1.0, 0.3)), (0.14, 0.9*bell(2093.0, 1.4, 0.4))), -9)
