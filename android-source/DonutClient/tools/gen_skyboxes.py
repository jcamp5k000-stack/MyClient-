#!/usr/bin/env python3
"""Real Bedrock skybox packs (a cubemap): six faces at textures/environment/overworld_cubemap/cubemap_0..5.png.
Face order used by Bedrock: 0 south (+Z), 1 east (+X), 2 north (-Z), 3 west (-X), 4 up, 5 down. Overworld only.
Every pixel is computed from its 3D direction, so the edges between faces line up. Run from the project root:
  python3 tools/gen_skyboxes.py          (needs numpy + Pillow)"""
import io, os, sys
import numpy as np
from PIL import Image
sys.path.insert(0, os.path.dirname(__file__))
from gen_packs import write_pack

N = 512

def face_dirs(face):
    u = (np.arange(N) + 0.5) / N * 2 - 1
    U, V = np.meshgrid(u, u)
    one = np.ones_like(U)
    if face == 0:   x, y, z = -U, -V, one            # south: image left = east, right = west
    elif face == 1: x, y, z = one, -V, U              # east:  left = north, right = south
    elif face == 2: x, y, z = U, -V, -one             # north: left = west, right = east
    elif face == 3: x, y, z = -one, -V, -U            # west:  left = south, right = north
    elif face == 4: x, y, z = U, one, V               # up:    top = north, left = west
    else:           x, y, z = U, -one, -V             # down
    n = np.sqrt(x * x + y * y + z * z)
    return x / n, y / n, z / n

def smooth(a, b, t):
    t = np.clip((t - a) / (b - a), 0.0, 1.0)
    return t * t * (3 - 2 * t)

def gradient(elev_deg, stops):
    """stops: list of (elevation_deg, (r,g,b)) from the horizon up; below the horizon it fades to the first colour darkened."""
    e = np.asarray(elev_deg)
    out = np.zeros(e.shape + (3,), dtype=np.float64)
    xs = [s[0] for s in stops]
    for c in range(3):
        out[..., c] = np.interp(e, xs, [s[1][c] for s in stops])
    below = smooth(0, -25, e)[..., None]
    return out * (1 - 0.8 * below)

def star_layer(count, seed, strength=1.0, tint=True):
    """Stars as small soft dots on all six faces (each star goes on the face it points at)."""
    rng = np.random.default_rng(seed)
    v = rng.normal(size=(count, 3)); v /= np.linalg.norm(v, axis=1)[:, None]
    bright = rng.random(count) ** 3.0 * 0.85 + 0.15
    layers = [np.zeros((N, N, 3)) for _ in range(6)]
    for (x, y, z), b in zip(v, bright):
        if y < -0.08: continue
        ax = max(abs(x), abs(y), abs(z))
        if ax == abs(z) and z > 0: f, U, V = 0, -x / z, -y / z
        elif ax == abs(x) and x > 0: f, U, V = 1, z / x, -y / x
        elif ax == abs(z) and z < 0: f, U, V = 2, x / -z, -y / -z
        elif ax == abs(x) and x < 0: f, U, V = 3, -z / -x, -y / -x
        elif y > 0: f, U, V = 4, x / y, z / y
        else: f, U, V = 5, x / -y, -z / -y
        cx, cy = (U + 1) / 2 * N - 0.5, (V + 1) / 2 * N - 0.5
        rad = 2.2 if b > 0.8 else 1.3
        col = np.array([1.0, 1.0, 1.0])
        if tint: col = np.array([0.8, 0.9, 1.0]) if rng.random() < 0.5 else np.array([1.0, 0.92, 0.8])
        for j in range(int(cy) - 3, int(cy) + 5):
            for i in range(int(cx) - 3, int(cx) + 5):
                if 0 <= i < N and 0 <= j < N:
                    d2 = (i - cx) ** 2 + (j - cy) ** 2
                    layers[f][j, i] += col * b * strength * np.exp(-d2 / (rad * rad * 0.55)) * 255
    return layers

def sky(box):
    faces = []
    if box == "night":
        stars = star_layer(1500, 11)
    elif box == "sunset":
        stars = star_layer(500, 12, 0.7)
    elif box == "aurora":
        stars = star_layer(1100, 13)
    elif box == "nebula":
        stars = star_layer(1700, 14)
    else:
        stars = star_layer(700, 15)
    for f in range(6):
        x, y, z = face_dirs(f)
        elev = np.degrees(np.arcsin(np.clip(y, -1, 1)))
        az = np.arctan2(-x, z)                       # 0 = south, turns toward the west; only used for smooth shapes
        if box == "night":
            img = gradient(elev, [(0, (40, 66, 124)), (12, (22, 38, 84)), (40, (9, 17, 44)), (90, (2, 4, 14))])
        elif box == "sunset":
            sun = np.array([0.5, 0.07, -0.85]); sun /= np.linalg.norm(sun)
            ang = np.degrees(np.arccos(np.clip(x * sun[0] + y * sun[1] + z * sun[2], -1, 1)))
            img = gradient(elev, [(0, (255, 196, 112)), (8, (255, 128, 92)), (25, (176, 70, 118)), (55, (84, 36, 118)), (90, (26, 14, 66))])
            img += (np.exp(-(ang / 22.0) ** 2)[..., None] * np.array([255, 150, 60]) * 0.55)
            img += (np.exp(-(ang / 5.0) ** 2)[..., None] * np.array([255, 235, 190]) * 0.9)
        elif box == "aurora":
            img = gradient(elev, [(0, (16, 52, 70)), (15, (7, 30, 42)), (45, (3, 14, 22)), (90, (1, 6, 12))])
            e0 = 22 + 6 * np.sin(3 * az + 1.0) + 3 * np.sin(7 * az + 0.4)     # ribbons stay low (below about 40 deg)
            for k, (shift, col, amp) in enumerate([(0.0, (60, 255, 170), 0.55), (9.0, (90, 255, 220), 0.35), (-7.0, (170, 90, 255), 0.30)]):
                band = np.exp(-(((elev - e0 - shift) / 7.0) ** 2))
                band *= 0.6 + 0.4 * np.sin(11 * az + k * 2.0)
                img += band[..., None] * np.array(col) * amp
        elif box == "nebula":
            img = gradient(elev, [(0, (120, 40, 140)), (14, (76, 24, 110)), (45, (30, 8, 62)), (90, (12, 3, 28))])
            low = smooth(42, 20, elev)                                        # clouds only low, so the top face stays plain
            n = (np.sin(2.3 * x + 1.1) * np.sin(2.9 * y + 0.4) + np.sin(3.1 * z + 2.0) * np.sin(2.1 * x + 3.0)
                 + 0.6 * np.sin(5.3 * x + 4.0 * z + 0.7)) * 0.5 + 0.5
            img += (low * smooth(0.35, 0.95, n))[..., None] * np.array([210, 70, 190]) * 0.55
            n2 = (np.sin(3.7 * z + 0.3) * np.sin(2.2 * x + 1.7) + np.sin(4.1 * y + 2.2)) * 0.5 + 0.5
            img += (low * smooth(0.5, 1.0, n2))[..., None] * np.array([70, 120, 255]) * 0.45
        else:
            img = gradient(elev, [(0, (22, 14, 46)), (10, (8, 6, 20)), (35, (2, 2, 6)), (90, (0, 0, 0))])
        img = img + stars[f]
        faces.append(np.clip(img, 0, 255).astype(np.uint8))
    return faces

def make(fname, title, desc, box):
    faces = sky(box)
    files = {}
    for i, a in enumerate(faces):
        buf = io.BytesIO(); Image.fromarray(a, "RGB").save(buf, "PNG", optimize=True)
        files["textures/environment/overworld_cubemap/cubemap_%d.png" % i] = buf.getvalue()
    write_pack(fname, title, desc, files, Image.fromarray(faces[0]).resize((64, 64), Image.LANCZOS))
    return faces

if __name__ == "__main__":
    note = " Replaces the Overworld sky. Turn off Vibrant Visuals / deferred lighting."
    sheets = []
    sheets.append(make("SkyNight", "Sky: Night", "Deep blue night sky with a field of stars." + note, "night"))
    sheets.append(make("SkySunset", "Sky: Sunset", "A sunset sky: purple overhead, orange glow at the horizon." + note, "sunset"))
    sheets.append(make("SkyAurora", "Sky: Aurora", "Dark sky with green and violet aurora ribbons." + note, "aurora"))
    sheets.append(make("SkyNebula", "Sky: Nebula", "Purple space sky with soft pink and blue nebula clouds." + note, "nebula"))
    sheets.append(make("SkyVoid", "Sky: Void", "Almost black sky with sharp stars. Easy on the eyes." + note, "void"))
    # preview: the four side faces side by side (west, south, east, north order is not important here), one row per sky
    row = Image.new("RGB", (N * 4 // 4 * 4 // 4 * 1 * 4 // 4 * 1, 1))
    prev = Image.new("RGB", (4 * 160 + 3 * 6, len(sheets) * 166), (30, 30, 30))
    for r, fs in enumerate(sheets):
        for c, idx in enumerate((3, 0, 1, 2)):
            prev.paste(Image.fromarray(fs[idx]).resize((160, 160), Image.LANCZOS), (c * 166, r * 166))
    prev.save("/home/claude/sky_preview.png")
