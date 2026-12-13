#!/usr/bin/env python3
"""Biome HUD art generator: 96x48 side-scroller style scenes + blink skin.
usage: python tools/gen_art.py <gui_texture_dir> [skin.png]
Writes <dir>/bg/<biome>.png and <dir>/skin_blink.png"""
import math, os, random, sys
from PIL import Image, ImageChops, ImageFilter, ImageOps

W, H, GY = 96, 48, 36          # scene size, ground (feet) line
OL = (26, 18, 16)               # outline colour

def hx(s): s = s.lstrip("#"); return tuple(int(s[i:i+2], 16) for i in (0, 2, 4))
def mix(a, b, t): return tuple(int(a[i] + (b[i] - a[i]) * t) for i in range(3))
def shade(c, f): return tuple(max(0, min(255, int(v * f))) for v in c)

class Layer:
    def __init__(s): s.im = Image.new("RGBA", (W, H), (0, 0, 0, 0)); s.px = s.im.load()
    def put(s, x, y, c, a=255):
        if 0 <= x < W and 0 <= y < H: s.px[x, y] = (c[0], c[1], c[2], a)
    def rect(s, x, y, w, h, c, a=255):
        for j in range(h):
            for i in range(w): s.put(x + i, y + j, c, a)
    def erase(s, x, y):
        if 0 <= x < W and 0 <= y < H: s.px[x, y] = (0, 0, 0, 0)
    def get(s, x, y): return s.px[x, y] if 0 <= x < W and 0 <= y < H else (0, 0, 0, 0)

class Scene:
    def __init__(s, seed):
        s.r = random.Random(seed); s.img = Image.new("RGBA", (W, H), (0, 0, 0, 255)); s.px = s.img.load()
    def comp(s, L, outline=True):
        if outline:
            a = L.im.split()[3].point(lambda v: 255 if v > 0 else 0)
            ring = ImageChops.subtract(a.filter(ImageFilter.MaxFilter(3)), a)
            ol = Image.new("RGBA", (W, H), OL + (255,)); ol.putalpha(ring)
            s.img.alpha_composite(ol)
        s.img.alpha_composite(L.im)
    def save(s, d, name): s.img.convert("RGB").save(os.path.join(d, name + ".png"))

    # ---------------- sky / far
    def sky(s, top, bot, ymax=GY + 3):
        n = 7
        for y in range(ymax):
            t = y / (ymax - 1) * n; b = int(t); fr = t - b
            for x in range(W):
                thr = (0.25, 0.75, 0.5, 0.0)[(x % 2) + 2 * (y % 2)]
                tt = min(n, b + (1 if fr > thr else 0))
                s.px[x, y] = mix(top, bot, tt / n) + (255,)
    def fill(s, c, y0=0, y1=H):
        for y in range(y0, y1):
            for x in range(W): s.px[x, y] = tuple(c) + (255,)
    def stars(s, n, c=(255, 255, 255), ymax=GY):
        for _ in range(n): s.px[s.r.randint(0, W - 1), s.r.randint(0, ymax - 1)] = c + (255,)
    def sun(s, x, y, c=(255, 250, 200), r=3, halo=None):
        L = Layer()
        if halo:
            for j in range(-r - 3, r + 4):
                for i in range(-r - 3, r + 4):
                    if (i + j) % 2 == 0 and max(abs(i), abs(j)) <= r + 2: L.put(x + i, y + j, halo, 120)
        L.rect(x - r, y - r, 2 * r + 1, 2 * r + 1, c); s.comp(L, False)
    def clouds(s, n=2, ymin=3, ymax=12, col=(255, 255, 255), under=(205, 226, 240)):
        for k in range(n):
            L = Layer(); x = s.r.randint(2, W - 30); y = s.r.randint(ymin, ymax); w = s.r.randint(16, 26)
            L.rect(x + 3, y, w - 8, 3, col); L.rect(x, y + 2, w, 3, col); L.rect(x + 6, y - 2, w // 2 - 2, 3, col)
            L.rect(x, y + 4, w, 1, under); s.comp(L, False)
    def far_hills(s, col, base, amp, per, ph=0.0, y1=GY + 3):
        for x in range(W):
            h = int(base - amp * (0.6 * math.sin(x / per + ph) + 0.4 * math.sin(x / (per * 0.42) + ph * 2)))
            for y in range(h, y1): s.px[x, y] = tuple(col) + (255,)
    def far_trees(s, col, y, n, hmin=6, hmax=11, round_top=True):
        for i in range(n):
            x = int((i + 0.5) * W / n) + s.r.randint(-4, 4); hh = s.r.randint(hmin, hmax)
            for yy in range(y - hh, y + 2):
                ww = 3 if yy > y - hh // 2 else 5
                for xx in range(x - ww // 2, x + ww // 2 + 1):
                    if 0 <= xx < W and yy < GY + 3: s.px[xx, yy] = tuple(col) + (255,)

    # ---------------- ground
    def hmap(s, kind="step", step_x=62, up=6):
        h = [GY] * W
        if kind == "step":
            for x in range(step_x, W): h[x] = GY - up
        elif kind == "steps2":
            for x in range(54, 72): h[x] = GY - 6
            for x in range(72, W): h[x] = GY - 12
        elif kind == "hill":
            for x in range(52, W): h[x] = GY - 6
            for x in range(74, W): h[x] = GY - 12
        elif kind == "down":
            for x in range(60, W): h[x] = GY + 6
        return h
    def terrain(s, h, top_hi, top, dirt, dark, light, thick=2, outline=True, bands=None, snow=False):
        L = Layer(); r = s.r
        for x in range(W):
            t = h[x]
            for y in range(t, H):
                d = y - t
                if d == 0: c = top_hi
                elif d < thick: c = top
                else:
                    c = dirt
                    if bands: c = bands[((y - GY) // 3) % len(bands)]
                    if y % 6 == 0 or x % 6 == 0: c = dark
                    elif r.random() < 0.10: c = light
                    elif r.random() < 0.12: c = dark
                f = 1.0 - 0.55 * max(0.0, (y - (H - 14)) / 14.0)
                L.put(x, y, shade(c, f))
        for x in range(W):                      # ragged top fringe
            if r.random() < 0.28: L.put(x, h[x] + thick, shade(top, 0.8))
        s.comp(L, outline); return L

    def water(s, x0, x1, ys, top, deep, a=205):
        L = Layer()
        for x in range(x0, x1):
            for y in range(ys, H):
                t = min(1, (y - ys) / 12.0)
                c = mix(top, deep, t)
                if y == ys: c = shade(top, 1.25)
                elif (x // 4 + y) % 7 == 0 and y < ys + 8: c = shade(c, 1.12)
                L.put(x, y, c, a if y > ys else 235)
        s.comp(L, False)

    # ---------------- objects (drawn on outlined layers)
    def leaf_block(s, L, x, y, w, h, main, light, dark):
        r = s.r
        L.rect(x, y, w, h, main); L.rect(x, y, w, 1, light); L.rect(x, y + h - 2, w, 2, dark)
        for _ in range(w * h // 8):
            L.put(r.randint(x, x + w - 1), r.randint(y, y + h - 1), light if r.random() < 0.5 else dark)
        for cx, cy in ((x, y), (x + w - 1, y), (x, y + h - 1), (x + w - 1, y + h - 1)): L.erase(cx, cy)
        for _ in range((w + h) // 5):
            if r.random() < 0.5: L.erase(r.randint(x, x + w - 1), r.choice((y, y + h - 1)))
            else: L.erase(r.choice((x, x + w - 1)), r.randint(y, y + h - 1))
    def trunk(s, L, x, y0, y1, w, main, dark, light=None):
        L.rect(x, y0, w, y1 - y0, main); L.rect(x + w - 1, y0, 1, y1 - y0, dark)
        if light: L.rect(x, y0, 1, y1 - y0, light)
        for _ in range(max(1, (y1 - y0) // 3)): L.put(x + s.r.randint(0, w - 1), s.r.randint(y0, y1 - 1), dark)
    def oak(s, L, cx, gy, pal, big=1.0):
        main, light, dark, tm, td = pal
        th = int(14 * big); s.trunk(L, cx - 2, gy - th, gy, 4, tm, td)
        s.leaf_block(L, cx - int(12 * big), gy - th - 7, int(24 * big), 9, main, light, dark)
        s.leaf_block(L, cx - int(8 * big), gy - th - 14, int(16 * big), 8, main, light, dark)
    def birch(s, L, cx, gy, leaf=("#8cc050", "#aee070", "#5f9a36")):
        s.trunk(L, cx - 1, gy - 16, gy, 3, hx("#e8e4dc"), hx("#b8b4a8"))
        for yy in range(gy - 15, gy, 4): L.put(cx, yy, hx("#3a3a3a")); L.put(cx + 1, yy + 2, hx("#3a3a3a"))
        s.leaf_block(L, cx - 8, gy - 23, 17, 8, *map(hx, leaf)); s.leaf_block(L, cx - 5, gy - 28, 11, 6, *map(hx, leaf))
    def spruce(s, L, cx, gy, h, main, dark, snow=None):
        s.trunk(L, cx - 1, gy - 5, gy, 2, hx("#5a3d22"), hx("#3e2916"))
        tiers = h // 4
        for i in range(tiers):
            ty = gy - 4 - (tiers - i) * 4 + 4; w = 3 + i * 3
            L.rect(cx - w // 2, ty, w, 4, main if i % 2 else dark)
            if snow: L.rect(cx - w // 2, ty, w, 1, snow)
    def acacia(s, L, cx, gy, leaf, tm="#8a6a3a"):
        t = hx(tm); L.rect(cx, gy - 9, 2, 9, t); L.rect(cx + 2, gy - 12, 2, 4, t); L.rect(cx + 3, gy - 17, 2, 6, t)
        s.leaf_block(L, cx - 8, gy - 21, 28, 5, *leaf); s.leaf_block(L, cx - 1, gy - 25, 14, 5, *leaf)
    def cactus(s, L, x, gy, h=12):
        g, d = hx("#4a9a3a"), hx("#2f6e2a")
        L.rect(x, gy - h, 4, h, g); L.rect(x + 3, gy - h, 1, h, d)
        L.rect(x - 3, gy - h // 2 - 1, 3, 2, g); L.rect(x - 3, gy - h // 2 - 5, 2, 5, g)
        L.rect(x + 4, gy - h // 2 + 1, 3, 2, g); L.rect(x + 5, gy - h // 2 - 3, 2, 4, g)
        for yy in range(gy - h + 1, gy, 3): L.put(x + 1, yy, hx("#b8e090"))
    def giant_mushroom(s, L, cx, gy, h, cap, spot):
        L.rect(cx - 2, gy - h, 4, h, hx("#efe6dc")); L.rect(cx + 1, gy - h, 1, h, hx("#cfc4b4"))
        L.rect(cx - 8, gy - h - 7, 17, 8, cap); L.rect(cx - 6, gy - h - 9, 13, 2, cap); L.rect(cx - 8, gy - h, 17, 1, shade(cap, .75))
        for dx, dy in ((-5, -6), (1, -7), (4, -4), (-2, -3)): L.rect(cx + dx, gy - h + dy, 2, 2, spot)
    def rock(s, L, x, gy, w, h, c):
        L.rect(x, gy - h, w, h, c); L.rect(x, gy - h, w, 1, shade(c, 1.25)); L.rect(x + w - 1, gy - h, 1, h, shade(c, .75))
        L.erase(x, gy - h); L.erase(x + w - 1, gy - h)
    def flower(s, x, gy, col, stem="#4a8a32"):
        L = Layer(); L.rect(x, gy - 3, 1, 3, hx(stem)); L.put(x - 1, gy - 2, hx(stem)); L.rect(x - 1, gy - 5, 3, 2, col)
        L.put(x, gy - 4, (255, 240, 120)); s.comp(L, False)
    def tuft(s, x, gy, col):
        L = Layer()
        for dx, hh in ((-1, 2), (0, 4), (1, 3), (2, 2)): L.rect(x + dx, gy - hh, 1, hh, col)
        s.comp(L, False)
    def torch(s, x, y):
        glow = Layer()
        for j in range(-11, 12):
            for i in range(-11, 12):
                d = i * i + j * j
                if d < 121 and (i + j) % 2 == 0: glow.put(x + i, y + j, (255, 190, 90), int(70 * (1 - d / 121.0)))
        s.comp(glow, False)
        L = Layer(); L.rect(x, y, 1, 5, hx("#7a5a30")); L.rect(x - 1, y - 2, 3, 2, (255, 210, 80)); L.put(x, y - 3, (255, 120, 30)); s.comp(L, False)
    def pits(s, h, x0, x1, depth):
        for x in range(x0, x1): h[x] = GY + depth
        return h

def outdoor(name, seed, sky, far, ground, trees, kind="step", props=(), sunpos=None, clouds=2, far_kind="hills", extra=None):
    s = Scene(seed); s.sky(hx(sky[0]), hx(sky[1]))
    if sunpos: s.sun(*sunpos)
    if clouds: s.clouds(clouds)
    fc = mix(hx(sky[1]), hx(far), 0.55)
    if far_kind == "hills": s.far_hills(fc, 29, 6, 11, s.r.random() * 3)
    elif far_kind == "trees": s.far_hills(mix(fc, hx(far), 0.3), 31, 3, 9); s.far_trees(fc, 33, 9)
    if extra and "before" in extra: extra["before"](s)
    h = s.hmap(kind)
    g = [hx(c) for c in ground]
    s.terrain(h, g[0], g[1], g[2], g[3], g[4], thick=2)
    L = Layer()
    for t in trees: t(s, L)
    s.comp(L)
    for p in props: p(s)
    if extra and "after" in extra: extra["after"](s)
    return s

OAK = (hx("#4f8a2a"), hx("#7fb840"), hx("#356a1e"), hx("#6a4a2b"), hx("#47301a"))
GRASS = ("#8ccb3a", "#5f9a2a", "#6a4630", "#3a2416", "#82583a")

def gen(d):
    os.makedirs(d, exist_ok=True)
    fl = lambda x, c: (lambda s: s.flower(x, GY if x < 62 else GY - 6, hx(c)))
    tf = lambda x, c: (lambda s: s.tuft(x, GY if x < 62 else GY - 6, hx(c)))
    S = lambda *a: a

    # ---- plains
    s = outdoor("plains", 1, ("#8fe3ec", "#eef3d6"), "#7ab05a", GRASS, [lambda s, L: s.oak(L, 70, GY - 6, OAK, 0.8)],
                props=[fl(8, "#e03a3a"), fl(46, "#f2d03a"), fl(52, "#e8f0ff"), fl(86, "#c060e0"), tf(40, "#4f8a2a"), tf(58, "#4f8a2a")], sunpos=(84, 9, (255, 250, 210), 3, (255, 250, 210)))
    s.save(d, "plains")
    # ---- forest
    s = outdoor("forest", 2, ("#8ad8e8", "#e3efcf"), "#4c8a40", GRASS, [lambda s, L: s.oak(L, 50, GY, OAK, 0.9), lambda s, L: s.oak(L, 82, GY - 6, OAK, 1.0), lambda s, L: s.oak(L, 4, GY, OAK, 0.7)],
                far_kind="trees", props=[tf(44, "#3f7a2a"), fl(60, "#f2d03a"), tf(70, "#3f7a2a")])
    s.save(d, "forest")
    # ---- birch
    s = outdoor("birch", 3, ("#92e6ee", "#f0f4d8"), "#8cc060", ("#9bd84a", "#6aa832", "#76503a", "#3e281a", "#8a6446"), [lambda s, L: s.birch(L, 54, GY), lambda s, L: s.birch(L, 82, GY - 6), lambda s, L: s.birch(L, 4, GY)],
                far_kind="trees", props=[fl(44, "#e8f0ff"), tf(64, "#5f9a36")])
    s.save(d, "birch")
    # ---- dark forest
    DK = (hx("#2a5a26"), hx("#3d7a34"), hx("#1c4018"), hx("#3a2616"), hx("#26180e"))
    def dark_big(s, L):
        s.trunk(L, 60, GY - 14, GY, 6, hx("#3a2616"), hx("#26180e")); s.leaf_block(L, 40, GY - 24, 50, 11, DK[0], DK[1], DK[2]); s.leaf_block(L, 50, GY - 31, 32, 8, DK[0], DK[1], DK[2])
    s = outdoor("dark_forest", 4, ("#5a7480", "#a9b4a6"), "#2e4a30", ("#5a8a3a", "#3f6a2a", "#4a3220", "#2a1a10", "#5c4030"), [dark_big], far_kind="trees", clouds=2,
                props=[tf(44, "#2f5a26")])
    s.save(d, "dark_forest")
    # ---- taiga
    def spr(cx, gy, h, snow=None):
        return lambda s, L: s.spruce(L, cx, gy, h, hx("#2f6a40"), hx("#255a34"), hx(snow) if snow else None)
    s = outdoor("taiga", 5, ("#9fc8d8", "#e0ecea"), "#4a7a5a", ("#79a85a", "#527f40", "#6a4a2e", "#3a2416", "#7c5a3a"), [spr(56, GY, 24), spr(84, GY - 6, 20), spr(4, GY, 18)],
                far_kind="trees", props=[tf(46, "#3f7a4a"), tf(68, "#3f7a4a")])
    s.save(d, "taiga")
    # ---- snowy
    s = outdoor("snowy", 6, ("#a8c8e0", "#eef4fa"), "#c8dae8", ("#ffffff", "#e8f0f8", "#b8c8d8", "#8498ac", "#d4e0ea"), [spr(56, GY, 24, "#ffffff"), spr(86, GY - 6, 18, "#ffffff")],
                far_kind="hills", props=[lambda s: [s.tuft(x, GY if x < 62 else GY - 6, (230, 240, 250)) for x in (44, 50, 70)]], clouds=2)
    s.save(d, "snowy")
    # ---- jungle
    def jt(cx, gy):
        def f(s, L):
            s.trunk(L, cx - 2, gy - 28, gy, 5, hx("#6a5030"), hx("#4a3620"), hx("#8a6a40"))
            s.leaf_block(L, cx - 15, gy - 34, 31, 8, hx("#2f9a38"), hx("#52c452"), hx("#1f7a2a")); s.leaf_block(L, cx - 9, gy - 40, 19, 7, hx("#2f9a38"), hx("#52c452"), hx("#1f7a2a"))
            for dx in (-12, -6, 6, 12): L.rect(cx + dx, gy - 27, 1, 8 + abs(dx) % 5, hx("#1f7a2a"))
        return f
    s = outdoor("jungle", 7, ("#6fd8d8", "#d8f0c8"), "#2f8a46", ("#5fc040", "#3f9a30", "#6a4a2a", "#3a2416", "#7c5a36"), [jt(62, GY), jt(90, GY - 6)], far_kind="trees",
                props=[tf(44, "#2f9a38"), tf(50, "#2f9a38"), fl(72, "#ff8ab0")], clouds=1)
    s.save(d, "jungle")
    # ---- desert
    SAND = ("#f3df9a", "#e8cf86", "#e0c27a", "#b89a56", "#f0dd9c")
    def cac(x, h, gy=GY): return lambda s, L: s.cactus(L, x, gy, h)
    s = outdoor("desert", 8, ("#86d4ee", "#f8e8c0"), "#e6cf90", SAND, [cac(62, 14), cac(84, 10, GY - 6), cac(6, 9)], far_kind="hills", sunpos=(24, 9, (255, 250, 200), 4, (255, 245, 190)), clouds=1,
                props=[lambda s: [s.tuft(x, GY if x < 62 else GY - 6, hx("#8a7040")) for x in (46, 72)]])
    s.save(d, "desert")
    # ---- savanna
    AC = (hx("#8fae3a"), hx("#b4d04a"), hx("#6e8a2a"))
    s = outdoor("savanna", 9, ("#f4a860", "#fde8b0"), "#d0a850", ("#c9b040", "#a8963a", "#9a6a34", "#6e4622", "#b27c3e"), [lambda s, L: s.acacia(L, 58, GY, AC), lambda s, L: s.acacia(L, 4, GY, AC)],
                sunpos=(80, 16, (255, 244, 200), 4, (255, 230, 170)), props=[tf(44, "#c0a038"), tf(48, "#c0a038"), tf(86, "#c0a038")], clouds=1)
    s.save(d, "savanna")
    # ---- badlands
    BAND = [hx(c) for c in ("#c0643a", "#d98a52", "#b0502a", "#e4c4a0", "#a8482a")]
    def mesa(s):
        L = Layer()
        for x0, w, hh in ((50, 22, 20), (76, 18, 14)):
            for y in range(GY - hh, GY):
                for x in range(x0, x0 + w): L.put(x, y, BAND[((y - GY) // 3) % 5])
        s.comp(L)
    s = outdoor("badlands", 10, ("#e49a5c", "#f8d8a8"), "#c8683a", ("#d4703c", "#c0643a", "#b0502a", "#7a3420", "#d98a52"), [], far_kind="hills",
                extra={"after": mesa}, props=[lambda s: s.tuft(46, GY, hx("#8a5028")), lambda s: s.flower(40, GY, (230, 230, 230))], clouds=1)
    s.save(d, "badlands")
    # ---- swamp
    def mang(cx, gy):
        def f(s, L):
            s.trunk(L, cx - 1, gy - 14, gy, 3, hx("#4a3a22"), hx("#33261a"))
            L.rect(cx - 4, gy - 4, 3, 1, hx("#4a3a22")); L.rect(cx - 5, gy - 2, 2, 2, hx("#4a3a22")); L.rect(cx + 3, gy - 4, 3, 1, hx("#4a3a22")); L.rect(cx + 5, gy - 2, 2, 2, hx("#4a3a22"))
            s.leaf_block(L, cx - 11, gy - 21, 23, 9, hx("#4a7a3a"), hx("#6a9a4a"), hx("#335a28"))
            for dx in (-8, -3, 5, 9): L.rect(cx + dx, gy - 12, 1, 5 + abs(dx) % 4, hx("#335a28"))
        return f
    def swamp_water(s): s.water(58, 96, GY + 2, hx("#4a7a5a"), hx("#22402e"))
    def swamp_h(s):
        h = [GY] * W
        for x in range(58, W): h[x] = GY + 7
        return h
    s = Scene(11); s.sky(hx("#7a9a7a"), hx("#c8d4a8")); s.clouds(2, col=(220, 230, 215), under=(170, 190, 170)); s.far_hills(mix(hx("#c8d4a8"), hx("#3a5a3a"), .5), 29, 6, 10, 1.3)
    s.terrain(swamp_h(s), hx("#6a8a3a"), hx("#4a6a2a"), hx("#4a3a26"), hx("#2a2016"), hx("#5a4a30"))
    s.water(58, 96, GY + 2, hx("#4e8068"), hx("#1e3a2c"))
    L = Layer(); mang(70, GY + 5)(s, L); s.comp(L)
    L = Layer(); mang(88, GY + 5)(s, L); s.comp(L)
    for x in (62, 76, 84): 
        P = Layer(); P.rect(x, GY + 2, 5, 1, hx("#3a8a3a")); P.put(x + 4, GY + 2, hx("#e8a0c0")); s.comp(P, False)
    s.tuft(46, GY, hx("#3a6a2a")); s.tuft(50, GY, hx("#3a6a2a"))
    s.save(d, "swamp")
    # ---- cherry
    CH = (hx("#f4a0c8"), hx("#ffd0e4"), hx("#d878a8"), hx("#5a3a3a"), hx("#3a2424"))
    def cherry(cx, gy, big=1.0):
        def f(s, L):
            s.trunk(L, cx - 2, gy - 12, gy, 4, CH[3], CH[4]); L.rect(cx + 2, gy - 12, 5, 2, CH[3])
            s.leaf_block(L, cx - 15, gy - 20, 32, 11, *CH[:3]); s.leaf_block(L, cx - 10, gy - 28, 22, 9, *CH[:3]); s.leaf_block(L, cx - 4, gy - 33, 11, 6, *CH[:3])
        return f
    def petals(s):
        for _ in range(22):
            x, y = s.r.randint(0, W - 1), s.r.randint(14, GY - 1); s.px[x, y] = (255, 205, 228, 255)
    def lantern(s):
        L = Layer(); L.rect(46, GY - 14, 2, 14, hx("#5a3a22")); L.rect(46, GY - 14, 8, 2, hx("#5a3a22")); L.rect(52, GY - 12, 1, 2, hx("#3a2a1a"))
        L.rect(51, GY - 10, 3, 4, (255, 214, 90)); L.rect(52, GY - 9, 1, 2, (255, 250, 200)); s.comp(L)
    def sakura_ground(s):
        for _ in range(26):
            x = s.r.randint(0, W - 1); y = s.r.randint(GY - 6 if x > 62 else GY - 1, GY - 1 if x > 62 else GY + 1)
            s.px[x, y] = (255, 190, 220, 255)
        petals(s)
    s = outdoor("cherry", 12, ("#b898ec", "#fbe4f6"), "#d890c8", ("#9fd860", "#6aa838", "#7a5038", "#3e281a", "#8a6446"), [cherry(62, GY - 6), cherry(14, GY)], far_kind="hills",
                extra={"after": sakura_ground}, props=[tf(40, "#6aa838"), tf(74, "#6aa838"), lantern], clouds=1)
    s.save(d, "cherry")

    # ---- dappled forest (26.3): red / orange / yellow poplar trees, leaf litter, shrubs, mushrooms
    POP = {"red": (hx("#c8402a"), hx("#ea6240"), hx("#8c2818")), "orange": (hx("#e0872a"), hx("#f6aa44"), hx("#b05c18")),
           "yellow": (hx("#e6c640"), hx("#f8e268"), hx("#b09420"))}
    def poplar(cx, gy, kind, h=20):
        def f(s, L):
            c = POP[kind]
            s.trunk(L, cx - 1, gy - h, gy, 3, hx("#a89888"), hx("#6a5a4a"), hx("#c4b8a8"))
            s.leaf_block(L, cx - 11, gy - h - 2, 23, 8, *c); s.leaf_block(L, cx - 8, gy - h - 8, 17, 8, *c); s.leaf_block(L, cx - 5, gy - h - 13, 11, 6, *c)
            L.rect(cx + 2, gy - 8, 4, 2, hx("#d8b890")); L.rect(cx + 2, gy - 6, 4, 1, hx("#a08060"))      # shelf mushroom
        return f
    def litter(x0, x1):
        def f(s):
            for _ in range(int((x1 - x0) * 0.9)):
                x = s.r.randint(x0, x1 - 1); y = (GY if x < 62 else GY - 6)
                s.px[x, y - s.r.randint(0, 1)] = s.r.choice(((224, 135, 42, 255), (200, 64, 42, 255), (230, 198, 64, 255)))
        return f
    def shrub(x):
        def f(s):
            L = Layer(); gy = GY if x < 62 else GY - 6; s.leaf_block(L, x, gy - 5, 8, 5, hx("#c8402a"), hx("#ea6240"), hx("#8c2818")); s.comp(L)
        return f
    def brown_mush(x):
        def f(s):
            L = Layer(); gy = GY if x < 62 else GY - 6; L.rect(x, gy - 2, 1, 2, hx("#d8c8a8")); L.rect(x - 1, gy - 3, 3, 1, hx("#8a5a3a")); s.comp(L, False)
        return f
    s = outdoor("dappled_forest", 41, ("#a4c4e4", "#f6e2c4"), "#c8844a", ("#b4ac44", "#8c8c30", "#6a4630", "#3a2416", "#82583a"),
                [poplar(54, GY, "red"), poplar(80, GY - 6, "orange", 22), poplar(5, GY, "yellow", 18)], far_kind="trees", clouds=2,
                props=[litter(0, 96), shrub(42), shrub(88), brown_mush(46), brown_mush(68), tf(60, "#8c8c30")])
    s.save(d, "dappled_forest")
    # ---- mountain
    STN = ("#a8b8a0", "#8a9a86", "#7c8088", "#3e4048", "#9aa0a6")
    s = outdoor("mountain", 13, ("#80c8f0", "#e0f0f4"), "#7e8c9c", STN, [spr(74, GY - 12, 16, "#ffffff"), lambda s, L: s.rock(L, 52, GY - 6, 8, 5, hx("#8a9098"))], kind="hill",
                props=[lambda s: s.tuft(44, GY, hx("#5a8a4a"))], clouds=2)
    s.save(d, "mountain")
    # ---- peaks
    s = Scene(14); s.sky(hx("#a0d0f4"), hx("#eef6fc")); s.clouds(2)
    for x in range(W):
        hh = int(22 - 12 * math.sin(x / 11.0 + 2.0) - 5 * math.sin(x / 4.0))
        for y in range(max(2, hh), GY + 3): s.px[x, y] = ((255, 255, 255) if y - hh < 3 else (214, 226, 238) if y - hh < 6 else (150, 168, 188)) + (255,)
    h = s.hmap("hill"); s.terrain(h, hx("#ffffff"), hx("#eef4fa"), hx("#a8b8c8"), hx("#6a7e92"), hx("#d0dce8"))
    L = Layer(); s.spruce(L, 84, GY - 12, 14, hx("#2f5a48"), hx("#25483a"), hx("#ffffff")); s.comp(L)
    s.save(d, "peaks")
    # ---- beach
    s = Scene(15); s.sky(hx("#86d8f0"), hx("#f8f0d0")); s.sun(78, 9, (255, 252, 214), 3, (255, 250, 210)); s.clouds(2)
    h = [GY] * W
    for x in range(56, W): h[x] = GY + min(9, (x - 56) // 2 + 1)
    s.terrain(h, hx("#f6e8b0"), hx("#ecd898"), hx("#e0c882"), hx("#b89a56"), hx("#f4e6b6"))
    s.water(54, 96, GY + 1, hx("#58b8e8"), hx("#1c5aa8"))
    for x in range(58, 94, 6): 
        P = Layer(); P.rect(x, GY + 1, 4, 1, (255, 255, 255)); s.comp(P, False)
    L = Layer(); s.rock(L, 44, GY, 5, 3, hx("#8a8e94")); s.comp(L)
    s.tuft(48, GY, hx("#b8a85a")); s.tuft(8, GY, hx("#b8a85a"))
    s.save(d, "beach")
    # ---- river
    s = Scene(16); s.sky(hx("#8ee0ee"), hx("#eef3d6")); s.clouds(2); s.far_hills(mix(hx("#eef3d6"), hx("#4c8a40"), .5), 29, 6, 10, 0.6)
    h = [GY] * W
    for x in range(52, 90): h[x] = GY + 7
    for x in range(90, W): h[x] = GY
    s.terrain(h, hx("#8ccb3a"), hx("#5f9a2a"), hx("#6a4630"), hx("#3a2416"), hx("#82583a"))
    s.water(52, 90, GY + 2, hx("#4ea0e8"), hx("#1c4a9a"))
    L = Layer(); s.oak(L, 92, GY, OAK, 0.7); s.comp(L)
    L = Layer(); s.oak(L, 3, GY, OAK, 0.6); s.comp(L)
    for x in (56, 70, 80):
        P = Layer(); P.rect(x, GY + 2, 4, 1, hx("#3a8a3a")); s.comp(P, False)
    s.tuft(44, GY, hx("#4f8a2a")); s.flower(48, GY, hx("#f2d03a"))
    s.save(d, "river")
    # ---- ocean (character on a boat)
    s = Scene(17); s.sky(hx("#7ad4f0"), hx("#e6f6f8")); s.sun(78, 10, (255, 252, 220), 3, (255, 250, 214)); s.clouds(3); s.fill(hx("#14428a"), GY - 8, H)
    s.water(GY - 8, W, GY + 1, hx("#3a9ae0"), hx("#14428a"), 215)
    for y in range(GY - 7, H, 4):
        for x in range((y * 5) % 11, W, 11): 
            P = Layer(); P.rect(x, y, 4, 1, hx("#8cd0ff")); s.comp(P, False)
    B = Layer(); wood, wd, wl = hx("#8a5a2a"), hx("#5a3818"), hx("#b07c3e")
    B.rect(8, GY, 34, 2, wl); B.rect(9, GY + 2, 32, 2, wood); B.rect(11, GY + 4, 28, 2, wd)
    for x in range(10, 40, 5): B.rect(x, GY, 1, 2, wd)
    B.rect(8, GY - 3, 2, 3, wood); B.rect(40, GY - 3, 2, 3, wood); s.comp(B)
    s.save(d, "ocean")
    # ---- mushroom fields
    s = outdoor("mushroom", 18, ("#b8a0e8", "#f0d8f0"), "#b090c8", ("#8a7a9a", "#7a6a8a", "#5a4a6a", "#382c46", "#6a5a7a"),
                [lambda s, L: s.giant_mushroom(L, 62, GY, 12, hx("#d8342e"), (255, 255, 255)), lambda s, L: s.giant_mushroom(L, 88, GY - 6, 8, hx("#9a6a46"), hx("#e8d8c0"))],
                clouds=2)
    s.save(d, "mushroom")
    # ---- pale garden
    PL = (hx("#9aa890"), hx("#b8c4ae"), hx("#7a8a72"), hx("#c4c4bc"), hx("#8a8a84"))
    def pale(cx, gy):
        def f(s, L):
            s.trunk(L, cx - 3, gy - 16, gy, 6, PL[3], PL[4], hx("#dcdcd4")); s.leaf_block(L, cx - 16, gy - 24, 34, 10, *PL[:3])
            for dx in (-12, -6, 0, 8, 13): L.rect(cx + dx, gy - 14, 1, 4 + abs(dx) % 5, PL[2])
        return f
    s = outdoor("pale", 19, ("#8e9aa0", "#cdd2d0"), "#7a8a82", ("#8a9a80", "#76866c", "#5a5a52", "#34342e", "#6c6c62"), [pale(66, GY - 6), pale(10, GY)], far_kind="trees", clouds=2,
                props=[tf(46, "#6a7a62"), tf(52, "#6a7a62")])
    s.save(d, "pale")

    # =============== indoor scenes ===============
    def indoor(name, seed, wall, wall_dark, wall_light, floor, ceil, ores, extra_cb=None, top=None, glow_bg=None, floor_top=None):
        s = Scene(seed); r = s.r
        for y in range(H):
            for x in range(W):
                c = wall
                if y % 6 == 3 or (x + (y // 6) * 3) % 6 == 0: c = wall_dark
                elif r.random() < 0.10: c = wall_light
                elif r.random() < 0.10: c = wall_dark
                f = 0.78 + 0.22 * (1 - abs(x - 48) / 48.0)
                s.px[x, y] = shade(c, f) + (255,)
        for oc, n in ores:
            for _ in range(n):
                x, y = r.randint(2, W - 4), r.randint(10, GY - 4); L = Layer(); L.rect(x, y, 2, 2, oc); L.put(x + 2, y + 1, oc); s.comp(L, False)
        C = Layer()
        for x in range(W):
            hh = 5 + int(2 * math.sin(x / 5.0) + r.random() * 2)
            for y in range(hh): C.put(x, y, shade(ceil, 0.8 + 0.2 * (y / hh)))
        for _ in range(7):
            x = r.randint(2, W - 3); n = r.randint(3, 8)
            for j in range(n):
                ww = max(1, (n - j) * 3 // n)
                C.rect(x - ww // 2, 5 + j, ww, 1, shade(ceil, 0.9))
        s.comp(C)
        h = s.hmap("step")
        g = [hx(c) for c in floor]
        s.terrain(h, g[0], g[1], g[2], g[3], g[4], thick=2)
        if floor_top: pass
        if extra_cb: extra_cb(s)
        return s
    STONE = ("#7a7a7a", "#6c6c6c", "#5e5e5e", "#3a3a3a", "#8a8a8a")
    def cave_extra(s):
        s.torch(76, GY - 12 - 5 + 6)
        L = Layer(); s.rock(L, 46, GY, 6, 4, hx("#6a6a6a")); s.comp(L)
    s = indoor("cave", 20, hx("#5a5a5a"), hx("#454545"), hx("#686868"), STONE, hx("#6c6c6c"), [((26, 26, 26), 5), ((196, 150, 90), 3), ((236, 200, 60), 2)], cave_extra)
    s.save(d, "cave")
    DS = ("#4a4c54", "#40424a", "#3a3c44", "#222328", "#52545c")
    def ds_extra(s):
        s.torch(76, GY - 6)
        L = Layer(); L.rect(48, GY - 4, 4, 4, hx("#30e0e8")); L.rect(49, GY - 3, 2, 2, hx("#a8ffff")); s.comp(L)
    s = indoor("deepslate", 21, hx("#33353c"), hx("#24262b"), hx("#3d3f47"), DS, hx("#3a3c44"), [((60, 230, 232), 3), ((190, 40, 40), 4), ((230, 190, 60), 2)], ds_extra)
    s.save(d, "deepslate")
    def lush_extra(s):
        L = Layer(); r = s.r
        for x in range(2, W, 5):
            n = 5 + r.randint(0, 9); L.rect(x, 5, 1, n, hx("#5aa83a"))
            if r.random() < 0.6: L.rect(x, 5 + n, 1, 2, (255, 170, 40)); L.put(x, 5 + n, (255, 220, 100))
        s.comp(L, False)
        for x in (44, 56, 72, 84): s.flower(x, GY if x < 62 else GY - 6, hx("#ff9ac8"))
        L = Layer(); L.rect(66, GY - 8, 6, 8, hx("#3a8a30")); L.rect(67, GY - 10, 4, 2, hx("#4aa83a")); L.rect(68, GY - 11, 2, 1, hx("#ff9ac8")); s.comp(L)
    s = indoor("lush_caves", 22, hx("#566a3e"), hx("#3e5030"), hx("#647c48"), ("#6ad04a", "#4aa83a", "#6a5a3a", "#3e3022", "#7a6a46"), hx("#5a7040"), [((240, 120, 160), 3)], lush_extra)
    s.save(d, "lush_caves")
    def drip_extra(s):
        L = Layer(); r = s.r; c, d2 = hx("#a8896a"), hx("#7e6246")
        for x in (6, 24, 50, 70, 88):
            n = r.randint(8, 16)
            for j in range(n):
                ww = max(1, (n - j) * 4 // n); L.rect(x - ww // 2, 5 + j, ww, 1, c if j % 3 else d2)
        for x in (44, 58, 82):
            n = r.randint(6, 10); hh = GY if x < 62 else GY - 6
            for j in range(n):
                ww = max(1, (n - j) * 4 // n); L.rect(x - ww // 2, hh - j, ww, 1, c if j % 3 else d2)
        s.comp(L)
    s = indoor("dripstone", 23, hx("#8a7660"), hx("#6c5a46"), hx("#9a866e"), ("#a8896a", "#94775a", "#7a6048", "#4e3c2c", "#8a6e52"), hx("#8a7660"), [((236, 200, 60), 2)], drip_extra)
    s.save(d, "dripstone")
    def dd_extra(s):
        r = s.r
        for x, y in ((24, 14), (60, 12), (84, 20), (40, 26)):
            L = Layer(); L.rect(x, y, 3, 4, hx("#0e3a44")); L.rect(x + 1, y + 1, 1, 2, hx("#38e8f8")); s.comp(L, False)
        for x in range(40, 90, 7): 
            P = Layer(); P.rect(x, GY - 1 if x < 62 else GY - 7, 3, 1, hx("#38e8f8")); s.comp(P, False)
        L = Layer(); L.rect(70, GY - 10 - 0, 3, 4, hx("#0a2a34")); L.rect(70, GY - 6, 1, 6, hx("#0e3a44")); L.rect(71, GY - 9, 1, 2, hx("#38e8f8")); s.comp(L)
    s = indoor("deep_dark", 24, hx("#0f1c24"), hx("#08121a"), hx("#16262f"), ("#10303a", "#0c2630", "#0a1a24", "#050d14", "#143a46"), hx("#12222c"), [((40, 232, 248), 4)], dd_extra)
    s.save(d, "deep_dark")

    # ---- nether
    def nether(name, seed, wall, wdark, wlight, floor, ceil, extra, glow=(255, 120, 30)):
        s = indoor(name, seed, wall, wdark, wlight, floor, ceil, [], None)
        # glow at the bottom
        for y in range(H):
            for x in range(W):
                f = max(0.0, (y - 22) / 26.0) * 0.45
                c = s.px[x, y][:3]; s.px[x, y] = mix(c, glow, f) + (255,)
        if extra: extra(s)
        return s
    NR = ("#8a3a3a", "#6e2a2a", "#4e1c1c", "#2a0e0e", "#9a4a4a")
    def lava_pool(s, x0, x1, c1="#ff7a1a", c2="#ffb03a"):
        L = Layer()
        for x in range(x0, x1):
            for y in range(GY + 2, H):
                c = hx(c1) if (x + y // 2) % 5 else hx(c2); L.put(x, y, c)
        s.comp(L, False)
    s = nether("nether_wastes", 30, hx("#5a1c1c"), hx("#3e1010"), hx("#6a2424"), NR, hx("#4e1c1c"), None)
    # re-draw floor with lava pit
    h = [GY] * W
    for x in range(58, W): h[x] = GY + 8
    s.terrain(h, hx("#9a4a4a"), hx("#8a3a3a"), hx("#6e2a2a"), hx("#2a0e0e"), hx("#8a3a3a"), thick=2); lava_pool(s, 58, 96)
    for x in (46, 52):
        F = Layer(); F.rect(x, GY - 3, 3, 3, (255, 150, 30)); F.rect(x + 1, GY - 5, 1, 2, (255, 220, 80)); s.comp(F, False)
    L = Layer(); s.rock(L, 40, GY, 5, 3, hx("#5a2424")); s.comp(L)
    s.save(d, "nether_wastes")
    SS = ("#6a5a48", "#5a4a3a", "#4a3c2e", "#2a2018", "#7a6a56")
    s = nether("soul_sand", 31, hx("#1c3a46"), hx("#12282f"), hx("#264a58"), SS, hx("#26404c"), None, glow=(50, 190, 220))
    for x in (46, 70, 84):
        hh = GY if x < 62 else GY - 6
        F = Layer(); F.rect(x, hh - 4, 2, 4, hx("#2a2018")); F.rect(x - 1, hh - 7, 4, 3, (60, 230, 240)); F.rect(x, hh - 9, 2, 2, (180, 255, 255)); s.comp(F, False)
    L = Layer()
    for x in (60, 80):
        hh = GY - 6; s.trunk(L, x, hh - 22, hh, 4, hx("#d8d4c4"), hx("#a8a494"));
    s.comp(L)
    s.save(d, "soul_sand")
    def fungus(cx, gy, cap, light, dark, dots):
        def f(s, L):
            s.trunk(L, cx - 2, gy - 22, gy, 4, hx("#7a2a38") if dots else hx("#1a8a8a"), hx("#5a1a26") if dots else hx("#106a6a"))
            s.leaf_block(L, cx - 13, gy - 30, 27, 9, cap, light, dark); s.leaf_block(L, cx - 8, gy - 36, 17, 7, cap, light, dark)
            if dots:
                for dx in (-9, 0, 8): L.rect(cx + dx, gy - 22, 2, 2, (255, 215, 90))
            for dx in (-10, -4, 6, 11): L.rect(cx + dx, gy - 22, 1, 6 + abs(dx) % 4, shade(dark, 1.1))
        return f
    s = nether("crimson", 32, hx("#4a1018"), hx("#340a10"), hx("#5a1820"), ("#c02a3a", "#8a1c2a", "#6a1a22", "#2a0a10", "#9a2a34"), hx("#4e1c1c"), None, glow=(255, 60, 70))
    L = Layer(); fungus(58, GY, hx("#b02030"), hx("#d84050"), hx("#7a1420"), True)(s, L); fungus(88, GY - 6, hx("#b02030"), hx("#d84050"), hx("#7a1420"), True)(s, L); s.comp(L)
    s.save(d, "crimson")
    s = nether("warped", 33, hx("#0a2e34"), hx("#061e24"), hx("#103c44"), ("#14b098", "#0e8a7a", "#0e5a5a", "#062a2e", "#168a80"), hx("#0e3a3a"), None, glow=(40, 230, 200))
    L = Layer(); fungus(58, GY, hx("#14a890"), hx("#2fe0b8"), hx("#0a7a6a"), False)(s, L); fungus(88, GY - 6, hx("#14a890"), hx("#2fe0b8"), hx("#0a7a6a"), False)(s, L); s.comp(L)
    s.save(d, "warped")
    s = nether("basalt", 34, hx("#34343a"), hx("#242428"), hx("#42424a"), ("#46464e", "#3a3a42", "#2e2e34", "#161619", "#52525a"), hx("#3a3a42"), None, glow=(255, 120, 30))
    L = Layer()
    for x, hh in ((46, 12), (54, 8), (70, 22), (80, 14), (90, 28)):
        base = GY if x < 62 else GY - 6; L.rect(x, base - hh, 5, hh, hx("#4a4a52")); L.rect(x, base - hh, 5, 1, hx("#6a6a74")); L.rect(x + 4, base - hh, 1, hh, hx("#2e2e34"))
    s.comp(L)
    s.save(d, "basalt")
    # ---- the end
    s = Scene(40); s.sky((6, 3, 14), (40, 20, 70)); s.stars(60, (216, 200, 255)); s.stars(14)
    for x, y, w in ((8, 26, 14), (70, 22, 18), (44, 30, 8)):
        L = Layer(); L.rect(x, y, w, 3, hx("#dcd8a0")); L.rect(x + 2, y + 3, w - 4, 2, hx("#b0ac78")); L.rect(x + 4, y + 5, w - 8, 1, hx("#8a865a")); s.comp(L, True)
    h = [GY] * W
    s.terrain(h, hx("#f4f0c0"), hx("#e6e2a8"), hx("#d2cd90"), hx("#8a865a"), hx("#e6e2a8"), thick=2)
    L = Layer()
    for x, hh in ((54, 22), (82, 30)):
        L.rect(x, GY - hh, 6, hh, hx("#1a1424")); L.rect(x, GY - hh, 6, 1, hx("#34284a")); L.rect(x + 5, GY - hh, 1, hh, hx("#0c0812"))
        L.rect(x + 1, GY - hh - 5, 4, 4, (210, 60, 220)); L.rect(x + 2, GY - hh - 4, 2, 2, (255, 160, 255))
    s.comp(L)
    for x in (44, 70):
        P = Layer(); P.rect(x, GY - 7, 2, 7, hx("#8a4aa8")); P.rect(x - 1, GY - 9, 4, 2, hx("#b070d0")); s.comp(P, False)
    s.save(d, "end")

    # ---- the void: nothing but a small floating slab
    s = Scene(50); s.sky((2, 1, 8), (16, 9, 36), H); s.stars(70, (170, 160, 240)); s.stars(16)
    for x, y, w in ((68, 12, 6), (84, 25, 4), (58, 20, 3), (88, 8, 3)):
        L = Layer(); L.rect(x, y, w, 2, (74, 66, 98)); L.rect(x + 1, y + 2, max(1, w - 2), 1, (46, 40, 66)); s.comp(L, False)
    L = Layer(); r = s.r
    for x in range(2, 52):
        depth = 8 - int(abs(x - 27) / 4) + r.randint(0, 2)
        for y in range(GY, GY + max(3, depth)):
            dd = y - GY
            c = (122, 112, 152) if dd == 0 else (92, 84, 124) if dd < 2 else (60, 54, 84)
            if y % 6 == 0 or x % 6 == 0: c = shade(c, 0.72)
            elif r.random() < 0.12: c = (176, 90, 255)
            L.put(x, y, c)
    s.comp(L)
    for x, y in ((14, GY + 13), (30, GY + 15), (42, GY + 12)):
        P = Layer(); P.rect(x, y, 3, 2, (60, 54, 84)); P.put(x + 1, y + 2, (60, 54, 84)); s.comp(P)
    s.save(d, "void")

# ------------------------------------------------------------------ blink skin
def gen_blink(skin_path, out_path):
    im = Image.open(skin_path).convert("RGBA"); px = im.load()
    skin = px[8 + 3, 8 + 6][:3] if False else (255, 200, 147)
    for fx in (1, 2, 5, 6):
        px[8 + fx, 8 + 5] = skin + (255,)               # eye row -> skin
        px[8 + fx, 8 + 6] = (120, 64, 48, 255)          # closed lid line
    im.save(out_path)
    ImageOps.mirror(im).save(out_path.replace("skin_blink.png", "skin_blink_flip.png"))
    ImageOps.mirror(Image.open(skin_path).convert("RGBA")).save(out_path.replace("skin_blink.png", "skin_flip.png"))

if __name__ == "__main__":
    out = sys.argv[1] if len(sys.argv) > 1 else "src/main/resources/assets/biomehud/textures/gui"
    gen(os.path.join(out, "bg"))
    skin = sys.argv[2] if len(sys.argv) > 2 else "skin.png"
    if os.path.exists(skin): gen_blink(skin, os.path.join(out, "skin_blink.png"))
    print("generated into", out)
