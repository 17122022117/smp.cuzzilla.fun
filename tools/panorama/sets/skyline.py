"""Skyline: a roof garden in the middle of a night city. Lit towers in every direction, avenues glowing far below, a river with a
suspension bridge under the moon."""
from __future__ import annotations

import numpy as np

from .. import parts
from ..voxels import Canvas

STREET = 60
ROOF = 124
CAMERA = (0.5, 136.4, 0.5)
GRADE: dict = {}
YAW = 104.0                                # what the menu shows first: the river and the bridge
RIVER = (-150, -84)                        # x range
BRIDGE_Z = -69
ENV = {
    "layers": [("deepslate", 118), ("water", 6)],      # water up to y 59 beyond the set
    "sky": "#040b0b", "fog": "#173329", "fog_start": 60.0, "fog_end": 620.0, "sky_fog_end": 300.0,
    "moon_angle": 66.0, "star_angle": 120.0, "stars": 0.45, "moon_phase": "full_moon",
    "sky_light": "#7fa6ad", "sky_light_factor": 0.30, "ambient": "#0a1110", "block_light": "#a4ecaa",
    "water": "#1b4c45", "grass": "#446b4f", "foliage": "#3a6347",
}
GREEN = ("lime_stained_glass", parts.GREEN)
MINT = (parts.GREEN, parts.GREEN)
PALE = ("light_gray_stained_glass", parts.GREEN)
TEAL = ("cyan_stained_glass", "sea_lantern")
WARM = ("yellow_stained_glass", "ochre_froglight")
LIGHTS = (GREEN, MINT, MINT, PALE, PALE, TEAL, WARM)
BODIES = [("deepslate_tiles", "black_stained_glass"), ("polished_deepslate", "gray_stained_glass"), ("gray_concrete", "black_stained_glass"),
          ("polished_blackstone_bricks", "gray_stained_glass"), ("dark_prismarine", "black_stained_glass"), ("tuff_bricks", "gray_stained_glass"),
          ("black_concrete", "cyan_stained_glass"), ("waxed_oxidized_cut_copper", "black_stained_glass")]


def build() -> Canvas:
    c = Canvas(256, 48, 208, seed=4417)
    R = c.R
    c.h = np.full((2 * R, 2 * R), STREET)
    c.slope = np.zeros((2 * R, 2 * R))
    c.box(-R, STREET - 4, -R, R - 1, STREET, R - 1, ["stone", "andesite"])
    pitch, road = 46, 15
    lots = []
    for gx in range(-6, 7):
        for gz in range(-6, 7):
            x0, z0 = gx * pitch - (pitch - road) // 2, gz * pitch - (pitch - road) // 2
            lots.append((gx, gz, x0, z0, pitch - road))
    c.box(-R, STREET, -R, R - 1, STREET, R - 1, ["black_concrete", "gray_concrete", "black_concrete"])
    for gx, gz, x0, z0, s in lots:                                                     # pavements
        c.box(x0 - 2, STREET, z0 - 2, x0 + s + 1, STREET, z0 + s + 1, ["polished_andesite", "stone", "polished_andesite"])
        for k in range(-2, s + 2, 8):
            for px, pz in ((x0 + k, z0 - 2), (x0 + k, z0 + s + 1), (x0 - 2, z0 + k), (x0 + s + 1, z0 + k)):
                parts.lamp(c, px, STREET + 1, pz, 5, post="iron_bars")
    for g in range(-6, 7):                                                             # lane marks
        m = g * pitch + pitch // 2
        for k in range(-R, R):
            if k % 6 < 3:
                c.set(m, STREET, k, "white_concrete"), c.set(k, STREET, m, "white_concrete")
    a, b = RIVER
    c.box(a, 48, -R, b, STREET, R - 1, "")
    c.box(a, 48, -R, b, 50, R - 1, "deepslate")
    c.box(a, 51, -R, b, STREET - 2, R - 1, "water")
    for x in (a, b):
        c.box(x, 48, -R, x, STREET + 1, R - 1, "polished_deepslate")
        for k in range(-R, R, 9):
            c.set(x, STREET + 2, k, parts.LANTERN)
    for gx, gz, x0, z0, s in lots:
        if (gx, gz) == (0, 0) or (x0 - 3 < b and x0 + s + 3 > a):
            continue
        _lot(c, gx, gz, x0, z0, s)
    _bridge(c)
    _roof(c)
    return c


def _lot(c, gx, gz, x0, z0, s) -> None:
    rng = c.rng
    d = np.hypot(gx, gz)
    if (d < 5.5 and rng.random() < 0.1 and d > 1.5) or (gx, gz) in ((-1, 0), (-1, -1), (-1, -2)):      # a small park
        c.box(x0, STREET + 1, z0, x0 + s - 1, STREET + 1, z0 + s - 1, "grass_block")
        for _ in range(16):
            px, pz = x0 + int(rng.integers(3, s - 3)), z0 + int(rng.integers(3, s - 3))
            c.spruce(px, pz, STREET + 2, int(rng.integers(8, 15)))
        c.disc(x0 + s // 2, STREET + 1, z0 + s // 2, 4, parts.GREEN, 2.6)
        return
    split = rng.random() < (0.5 if d > 1.6 else 0.35)
    plots = [(0, 0, s, s)] if not split else [(0, 0, s, s // 2 - 1), (0, s // 2 + 1, s, s - s // 2 - 1)] if rng.random() < 0.5 \
        else [(0, 0, s // 2 - 1, s), (s // 2 + 1, 0, s - s // 2 - 1, s)]
    for px, pz, w, dd in plots:
        inset = int(rng.integers(0, 4))
        w2, d2 = w - 2 * inset, dd - 2 * inset
        if min(w2, d2) < 11:
            inset, w2, d2 = 0, w, dd
        # below the garden next door, higher further out, so there is depth in every direction
        lo, hi = (7, 14) if d < 1.6 else (11, 25) if d < 2.6 else (15, 40)
        floors = int(rng.integers(lo, hi))
        if d >= 2.6 and rng.random() < 0.2:
            floors = int(rng.integers(36, 47))
        if d > 5.4:                                                                    # lower at the far corners
            floors = int(rng.integers(8, 19))
        bx, bz = x0 + s / 2, z0 + s / 2
        if bx < RIVER[0] and abs(np.degrees(np.arctan2(bz - BRIDGE_Z * 0.95, bx)) % 360 - 180) < 28 and bz < 10:   # behind the bridge: low, so it stands out
            floors = int(rng.integers(4, 8))
        body, glass = BODIES[int(rng.integers(len(BODIES)))]
        crown = str(rng.choice(["spire", "band", "mast", "tank", "tank"])) if d >= 1.6 else str(rng.choice(["tank", "band"]))
        if floors > 40 and crown in ("spire", "mast"):
            floors = 40
        style = rng.random()
        lights = LIGHTS if style < 0.55 else (GREEN, MINT) if style < 0.75 else (PALE, TEAL) if style < 0.9 else (WARM, PALE)
        setbacks = ((0.55, 2), (0.8, 2)) if floors > 20 and min(w2, d2) > 18 else ()
        parts.tower(c, x0 + px + inset, z0 + pz + inset, STREET + 1, w2, d2, floors, body, glass, lit=float(rng.uniform(0.22, 0.5)),
                    lights=lights, pitch=int(rng.choice([1, 2, 2, 3])), crown=crown, setbacks=setbacks)


def _bridge(c) -> None:
    a, b = RIVER
    y, z = STREET + 13, BRIDGE_Z
    x0, x1 = a - 40, b + 40
    for x in range(x0, x1 + 1):
        t = min(1, (x - x0) / 34, (x1 - x) / 34)
        yy = round(STREET + 1 + (y - STREET - 1) * max(0, t))
        c.box(x, yy - 1, z - 5, x, yy, z + 5, ["gray_concrete", "black_concrete"])
        for s in (-5, 5):
            c.set(x, yy + 1, z + s, "polished_deepslate" if x % 4 else parts.GREEN)
        if x % 6 < 3:
            c.set(x, yy, z, "white_concrete")
        if t < 1 and x % 7 == 0:
            c.box(x, STREET + 1, z - 4, x, yy - 2, z + 4, "polished_deepslate")
    pa, pb, top = a + 10, b - 10, y + 58
    for px in (pa, pb):
        for s in (-6, 6):
            c.box(px - 1, 49, z + s - 1, px + 1, top, z + s + 1, "polished_deepslate")
            c.box(px, top + 1, z + s, px, top + 2, z + s, parts.GREEN)
            for yy in range(y + 6, top, 6):
                c.set(px - 2, yy, z + s, parts.GREEN), c.set(px + 2, yy, z + s, parts.GREEN)
        for yy in (y + 14, y + 28, top - 1):
            c.box(px - 1, yy, z - 5, px + 1, yy + 1, z + 5, "polished_deepslate")
    for x in range(x0 + 6, x1 - 5):
        if pa <= x <= pb:
            t = (x - (pa + pb) / 2) / ((pb - pa) / 2)
            yy = y + 4 + (top - y - 4) * t * t
        else:
            t = (pa - x) / (pa - x0 - 6) if x < pa else (x - pb) / (x1 - 6 - pb)
            yy = top - (top - y + 6) * t
        for s in (-6, 6):
            c.set(x, round(yy), z + s, "polished_deepslate"), c.set(x, round(yy) + 1, z + s, "polished_deepslate_slab[type=bottom]")
            if x % 3 == 0:
                c.set(x, round(yy) + 1, z + s, parts.GREEN)
                if yy > y + 2:
                    c.box(x, y + 2, z + s, x, round(yy) - 1, z + s, "iron_bars")


def _roof(c) -> None:
    n, y = 13, ROOF
    parts.tower(c, -n, -n, STREET + 1, 2 * n + 1, 2 * n + 1, (y - STREET - 1) // 4, "deepslate_tiles", "black_stained_glass", lit=0.4,
                lights=LIGHTS, pitch=2)
    c.box(-n, y - 1, -n, n, y - 1, n, "deepslate_tiles")
    c.box(-n - 1, y, -n - 1, n + 1, y, n + 1, "polished_deepslate")
    for i in range(-n, n + 1):
        for k in range(-n, n + 1):
            d = max(abs(i), abs(k))
            b = "deepslate_tiles" if (i // 2 + k // 2) % 2 else "polished_deepslate"
            if d == 5:
                b = "polished_andesite"
            c.set(i, y, k, b)
    c.box(-4, y - 1, -4, 4, y - 1, 4, parts.GREEN)                                     # a lit skylight right below
    for i in range(-4, 5):
        for k in range(-4, 5):
            c.set(i, y, k, "polished_deepslate" if i % 4 == 0 or k % 4 == 0 else "lime_stained_glass" if (i + k) % 2 else "gray_stained_glass")
    for i in range(-n - 1, n + 2):                                                     # parapet
        for p in ((i, -n - 1), (i, n + 1), (-n - 1, i), (n + 1, i)):
            c.set(p[0], y + 1, p[1], "polished_deepslate")
            c.set(p[0], y + 2, p[1], parts.LANTERN if i % 8 == 0 else "polished_deepslate_slab[type=bottom]")
    leaf = ["azalea_leaves[persistent=true]", "spruce_leaves[persistent=true]", "flowering_azalea_leaves[persistent=true]"]
    for x0, z0, x1, z1 in ((-12, -12, -4, -11), (5, 11, 12, 12), (-12, 4, -11, 12), (11, -12, 12, -6)):      # planters
        c.box(x0, y + 1, z0, x1, y + 1, z1, "dark_oak_planks")
        for i in range(x0, x1 + 1):
            for k in range(z0, z1 + 1):
                if c.rng.random() < 0.85:
                    c.box(i, y + 2, k, i, y + 2 + int(c.rng.random() < 0.45), k, leaf)
    for px, pz, hh in ((-11, -11, 9), (11, 12, 8), (-12, 11, 10), (12, -11, 7)):
        c.spruce(px, pz, y + 2, hh, lean=1.35)
    for px, pz in ((-7, -7), (7, 7), (-7, 7), (7, -7)):
        parts.lamp(c, px, y + 1, pz, 3, post="iron_bars")
    c.box(8, y + 1, -4, 12, y + 3, 2, "deepslate_bricks")                               # stair house
    c.box(9, y + 1, -3, 11, y + 2, 1, ""), c.box(8, y + 1, -2, 8, y + 2, -1, "")
    c.box(7, y + 4, -5, 13, y + 4, 3, "polished_deepslate_slab[type=bottom]")
    c.set(10, y + 2, 0, parts.GREEN), c.set(7, y + 3, -1, parts.LANTERN_HANG), c.set(7, y + 4, -1, "polished_deepslate")
    c.box(12, y + 4, 2, 12, y + 15, 2, "iron_bars"), c.set(12, y + 16, 2, parts.GREEN)
    c.box(-4, y + 1, -12, 4, y + 1, -7, "polished_deepslate"), c.box(-3, y + 1, -11, 3, y + 1, -8, "water")     # a lit pool
    c.box(-3, y, -11, 3, y, -8, ["sea_lantern", "dark_prismarine", "dark_prismarine"])
    for px in (-4, 4):
        c.set(px, y + 2, -12, parts.LANTERN), c.set(px, y + 2, -7, parts.LANTERN)
    c.box(-12, y + 1, -2, -10, y + 2, 1, "light_gray_concrete"), c.box(-12, y + 3, -2, -10, y + 3, 1, "iron_trapdoor[half=bottom]")
