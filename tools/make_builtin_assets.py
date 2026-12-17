"""Generates MolliKey's original built-in AAC symbols (PNG) and chime (WAV). Standard library only; deterministic."""
import math, struct, zlib, wave, os, sys

OUT = os.path.join(os.path.dirname(__file__), '..', 'app', 'src', 'main', 'assets', 'builtin')
S = 192

def png(path, px):
    raw = b''.join(b'\x00' + bytes(v for p in row for v in p) for row in px)
    def chunk(t, d): return struct.pack('>I', len(d)) + t + d + struct.pack('>I', zlib.crc32(t + d) & 0xffffffff)
    data = b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('>IIBBBBB', S, S, 8, 6, 0, 0, 0)) + chunk(b'IDAT', zlib.compress(raw, 9)) + chunk(b'IEND', b'')
    open(path, 'wb').write(data)

def canvas(bg):
    px = [[(0, 0, 0, 0)] * S for _ in range(S)]
    r = 36
    for y in range(S):
        for x in range(S):
            dx = max(r - x, 0, x - (S - 1 - r)); dy = max(r - y, 0, y - (S - 1 - r))
            if dx * dx + dy * dy <= r * r: px[y][x] = bg + (255,)
    return px

def fill(px, test, col):
    for y in range(S):
        for x in range(S):
            if test(x + .5, y + .5): px[y][x] = col + (255,)

def seg(ax, ay, bx, by, w):
    def t(x, y):
        vx, vy = bx - ax, by - ay; L = vx * vx + vy * vy
        k = max(0, min(1, ((x - ax) * vx + (y - ay) * vy) / L)) if L else 0
        return math.hypot(x - ax - k * vx, y - ay - k * vy) <= w / 2
    return t

def circle(cx, cy, r): return lambda x, y: (x - cx) ** 2 + (y - cy) ** 2 <= r * r
def ring(cx, cy, r, w): return lambda x, y: abs(math.hypot(x - cx, y - cy) - r) <= w / 2
def tri(a, b, c):
    def s(p, q, r): return (p[0] - r[0]) * (q[1] - r[1]) - (q[0] - r[0]) * (p[1] - r[1])
    return lambda x, y: (lambda d1, d2, d3: not ((d1 < 0 or d2 < 0 or d3 < 0) and (d1 > 0 or d2 > 0 or d3 > 0)))(s((x, y), a, b), s((x, y), b, c), s((x, y), c, a))
def rect(x0, y0, x1, y1): return lambda x, y: x0 <= x <= x1 and y0 <= y <= y1
def arc(cx, cy, r, w, a0, a1):
    return lambda x, y: abs(math.hypot(x - cx, y - cy) - r) <= w / 2 and a0 <= math.degrees(math.atan2(y - cy, x - cx)) <= a1

W = (255, 255, 255)
icons = {
    'water': ((33, 111, 219), [(circle(96, 116, 42), W), (tri((96, 36), (58, 104), (134, 104)), W)]),
    'food': ((230, 126, 34), [(circle(96, 100, 52), W), (circle(96, 100, 34), (230, 126, 34)), (seg(36, 150, 156, 150, 10), W)]),
    'yes': ((39, 174, 96), [(seg(52, 100, 84, 134, 18), W), (seg(84, 134, 144, 62, 18), W)]),
    'no': ((192, 57, 43), [(seg(58, 58, 134, 134, 18), W), (seg(134, 58, 58, 134, 18), W)]),
    'help': ((241, 196, 15), [(tri((96, 34), (32, 150), (160, 150)), (40, 40, 40)), (rect(88, 70, 104, 116), W), (circle(96, 134, 9), W)]),
    'toilet': ((22, 160, 133), [(rect(62, 40, 130, 78), W), (rect(52, 84, 140, 108), W), (tri((62, 108), (130, 108), (112, 152)), W)]),
    'happy': ((243, 156, 18), [(circle(96, 96, 62), (255, 224, 102)), (circle(74, 80, 8), (40, 40, 40)), (circle(118, 80, 8), (40, 40, 40)), (arc(96, 96, 36, 9, 20, 160), (40, 40, 40))]),
    'tired': ((142, 68, 173), [(circle(96, 96, 62), (215, 189, 226)), (seg(62, 84, 86, 84, 7), (40, 40, 40)), (seg(106, 84, 130, 84, 7), (40, 40, 40)), (seg(80, 124, 112, 124, 7), (40, 40, 40))]),
}
os.makedirs(OUT, exist_ok=True)
for name, (bg, shapes) in icons.items():
    px = canvas(bg)
    for test, col in shapes: fill(px, lambda x, y, t=test: px[int(y)][int(x)][3] and t(x, y), col)
    png(os.path.join(OUT, name + '.png'), px)

rate = 22050
frames = bytearray()
for i in range(int(rate * 0.7)):
    t = i / rate
    f = 880 if t < 0.25 else 1320
    env = math.exp(-4 * (t if t < 0.25 else t - 0.25))
    frames += struct.pack('<h', int(12000 * env * math.sin(2 * math.pi * f * t)))
with wave.open(os.path.join(OUT, 'chime.wav'), 'wb') as w:
    w.setnchannels(1); w.setsampwidth(2); w.setframerate(rate); w.writeframes(bytes(frames))
print('generated', sorted(os.listdir(OUT)))
