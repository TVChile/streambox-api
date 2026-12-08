# Música y efectos de la trivia, compuestos y sintetizados aquí (originales, sin muestras de nadie).
# Uso: python3 scripts/trivia-sonidos.py <carpeta>; después pasar cada .wav a .ogg (ffmpeg -c:a libvorbis -q:a 3) y copiarlos a android/app/src/main/res/raw/
import numpy as np, wave, sys, os
SR = 32000
OUT = sys.argv[1]
def note(n):  # n = número MIDI
    return 440.0 * 2 ** ((n - 69) / 12)
def env(n, a=0.005, d=0.08, s=0.6, r=0.05):
    t = np.arange(n) / SR; e = np.ones(n) * s
    na, nd, nr = min(n, int(a * SR)), min(n, int(d * SR)), min(n, int(r * SR))
    if na: e[:na] = np.linspace(0, 1, na)
    if nd: e[na:na + nd] = np.linspace(1, s, len(e[na:na + nd]))
    if nr: e[-nr:] *= np.linspace(1, 0, nr)
    return e
def osc(f, dur, kind='sine', duty=0.5):
    t = np.arange(int(dur * SR)) / SR
    ph = (f * t) % 1.0 if np.isscalar(f) else np.cumsum(f / SR) % 1.0
    if kind == 'sine': return np.sin(2 * np.pi * ph)
    if kind == 'square': return np.where(ph < duty, 1.0, -1.0)
    if kind == 'tri': return 4 * np.abs(ph - 0.5) - 1
    if kind == 'saw': return 2 * ph - 1
def soft(x, k=1.2): return np.tanh(k * x) / np.tanh(k)
def lp(x, a=0.15):  # filtro simple paso bajo
    y = np.empty_like(x); acc = 0.0
    for i, v in enumerate(x): acc += a * (v - acc); y[i] = acc
    return y
def save(name, x, gain=0.9):
    x = x / max(1e-9, np.max(np.abs(x))) * gain
    wav = os.path.join(OUT, name + '.wav')
    with wave.open(wav, 'w') as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(SR)
        w.writeframes((x * 32767).astype(np.int16).tobytes())
def mix(total, parts):
    y = np.zeros(int(total * SR))
    for start, sig in parts:
        i = int(start * SR); j = min(len(y), i + len(sig)); y[i:j] += sig[:j - i]
    return y
def tone(n, dur, kind='square', vol=0.5, a=0.004, d=0.06, s=0.5, r=0.04, duty=0.5):
    x = osc(note(n), dur, kind, duty); return x * env(len(x), a, d, s, r) * vol

# ---------------- Efectos ----------------
save('trivia_mover', tone(84, 0.045, 'square', 0.4, d=0.02, s=0.3, r=0.02, duty=0.25), 0.5)
save('trivia_ok', mix(0.12, [(0, tone(76, 0.05, 'square', duty=0.25)), (0.05, tone(83, 0.07, 'square', duty=0.25))]), 0.6)
correcto = mix(0.55, [(i * 0.07, tone(n, 0.22 if i == 3 else 0.1, 'square', 0.5, duty=0.25, s=0.6, r=0.08)) for i, n in enumerate([72, 76, 79, 84])])
correcto += mix(0.55, [(0.21, tone(88, 0.3, 'sine', 0.35, s=0.7, r=0.2))])
save('trivia_correcto', correcto, 0.8)
f = np.concatenate([np.full(int(0.18 * SR), note(55)), np.full(int(0.32 * SR), note(49))])
mal = osc(f, 0.5, 'saw') * 0.5 + osc(f * 1.01, 0.5, 'square') * 0.3
save('trivia_error', soft(lp(mal, 0.25)) * env(len(mal), 0.005, 0.05, 0.8, 0.12), 0.75)
t = np.arange(int(0.05 * SR)) / SR
tick = np.sin(2 * np.pi * 1800 * t) * np.exp(-t * 90) + np.sin(2 * np.pi * 900 * t) * np.exp(-t * 60) * 0.5
save('trivia_tic', tick, 0.6)
f = np.full(int(0.7 * SR), note(43))
zumb = osc(f, 0.7, 'square') * 0.6 + osc(f * 1.5, 0.7, 'square') * 0.3
save('trivia_tiempo', soft(lp(zumb, 0.2)) * env(len(zumb), 0.005, 0.05, 0.9, 0.15), 0.75)
n = int(0.35 * SR); noise = np.random.default_rng(3).uniform(-1, 1, n)
sweep = np.empty(n); acc = 0.0
for i in range(n):
    a = 0.02 + 0.5 * (i / n); acc += a * (noise[i] - acc); sweep[i] = acc
save('trivia_comodin', sweep * env(n, 0.05, 0.1, 0.8, 0.15), 0.6)
ronda = mix(1.0, [(i * 0.11, tone(nn, 0.1 if i < 3 else 0.5, 'square', 0.5, duty=0.25, s=0.7, r=0.25)) for i, nn in enumerate([67, 72, 76, 79])])
ronda += mix(1.0, [(0.33, tone(55, 0.6, 'tri', 0.6, s=0.8, r=0.3)), (0.33, tone(64, 0.6, 'tri', 0.3, s=0.8, r=0.3))])
save('trivia_ronda', ronda, 0.8)
fin = []
for i, (nn, st, du) in enumerate([(72, 0, .12), (72, .14, .12), (72, .28, .12), (77, .42, .5), (76, .94, .14), (77, 1.1, .14), (81, 1.26, .9)]):
    fin.append((st, tone(nn, du, 'square', 0.5, duty=0.25, s=0.7, r=0.12)))
    fin.append((st, tone(nn - 12, du, 'tri', 0.4, s=0.8, r=0.12)))
fin.append((1.26, tone(65, 0.9, 'tri', 0.4, s=0.8, r=0.4))); fin.append((1.26, tone(69, 0.9, 'tri', 0.3, s=0.8, r=0.4)))
save('trivia_final', mix(2.3, fin), 0.8)
pierde = mix(2.0, [(i * 0.35, tone(nn, 0.33 if i < 3 else 1.0, 'saw', 0.5, a=0.02, s=0.8, r=0.2)) for i, nn in enumerate([62, 61, 60, 59])])
save('trivia_perdio', soft(lp(pierde, 0.12)), 0.7)

# ---------------- Música (vuelta de 8 compases, se repite sin corte) ----------------
BPM = 124; beat = 60 / BPM; bars = 8; total = bars * 4 * beat
prog = [(60, [60, 64, 67]), (57, [57, 60, 64]), (53, [53, 57, 60]), (55, [55, 59, 62])] * 2  # Do - Lam - Fa - Sol
parts = []
for b, (root, chord) in enumerate(prog):
    t0 = b * 4 * beat
    for k in range(8):  # bajo en corcheas saltando de octava
        n = root - 24 + (12 if k % 2 else 0)
        parts.append((t0 + k * beat / 2, tone(n, beat / 2 * 0.9, 'tri', 0.55, s=0.7, r=0.03)))
    for k, off in enumerate([0, 1.5, 2, 3.5]):  # acordes sincopados
        for n in chord:
            parts.append((t0 + off * beat, tone(n, beat * 0.45, 'square', 0.12, duty=0.3, s=0.5, r=0.05)))
    arp = chord + [chord[0] + 12]
    for k in range(16):  # arpegio en semicorcheas, una octava arriba
        n = arp[[0, 1, 2, 3, 2, 1, 2, 3][k % 8]] + 12
        parts.append((t0 + k * beat / 4, tone(n, beat / 4 * 0.8, 'square', 0.09 if k % 4 else 0.13, duty=0.125, s=0.4, r=0.02)))
mel = [(0, 79, 1), (1, 76, .5), (1.5, 79, .5), (2, 81, 1), (3, 79, 1),
       (4, 76, 1), (5, 72, .5), (5.5, 76, .5), (6, 77, 1.5), (7.5, 76, .5),
       (8, 74, 1), (9, 72, .5), (9.5, 74, .5), (10, 77, 1), (11, 74, 1),
       (12, 74, 1), (13, 71, .5), (13.5, 74, .5), (14, 79, 1.5), (15.5, 77, .5)]
for rep in (0, 16):  # la melodía va en la 2.ª mitad, así la vuelta tiene respiro
    if rep == 0: continue
    for st, n, du in mel:
        parts.append(((rep + st) * beat, tone(n, du * beat * 0.92, 'square', 0.16, duty=0.5, s=0.65, r=0.06)))
rng = np.random.default_rng(1)
for k in range(bars * 4):  # batería: bombo en cada tiempo, caja en 2 y 4, platillo en corcheas
    t0 = k * beat; t = np.arange(int(0.16 * SR)) / SR
    kick = np.sin(2 * np.pi * (50 + 90 * np.exp(-t * 30)) * t) * np.exp(-t * 18) * 0.8
    parts.append((t0, kick))
    if k % 2 == 1:
        sn = rng.uniform(-1, 1, int(0.12 * SR)) * np.exp(-np.arange(int(0.12 * SR)) / SR * 30) * 0.35
        parts.append((t0, sn))
    for h in (0, 0.5):
        hh = rng.uniform(-1, 1, int(0.03 * SR)); hh = hh - lp(hh, 0.5)
        parts.append((t0 + h * beat, hh * np.exp(-np.arange(len(hh)) / SR * 120) * 0.25))
music = mix(total + 0.5, parts)
tail = music[int(total * SR):]; music = music[:int(total * SR)]; music[:len(tail)] += tail  # la cola vuelve al comienzo: sin corte
save('trivia_musica', soft(music, 1.1), 0.7)
