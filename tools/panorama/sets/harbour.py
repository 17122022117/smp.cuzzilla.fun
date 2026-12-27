"""Harbour: the end of a pier in a small bay at night. Town and quay, a lighthouse on a headland, mountains behind, open sea
under a low moon."""
from __future__ import annotations

import numpy as np

from .. import parts
from ..voxels import Canvas

GRADE: dict = {}
SEA = 63                                   # y of the water's surface block
CAMERA = (0.5, 83.2, 0.5)                  # the eye: above the end of the pier, level with the mastheads
YAW = -96.0                                # what the menu shows first: the town and its clock tower
ENV = {
    "layers": [("deepslate", 110), ("water", 18)],    # from y -64: an endless sea around the set, surface at y 63
    "sky": "#04100c", "fog": "#14302a", "fog_start": 70.0, "fog_end": 560.0, "sky_fog_end": 300.0,
    "moon_angle": 64.0, "star_angle": 40.0, "stars": 0.62, "moon_phase": "full_moon",
    "sky_light": "#7fb4a4", "sky_light_factor": 0.40, "ambient": "#0a120f", "block_light": "#a9e8a4",
    "water": "#1d5a4c", "grass": "#3f6a4c", "foliage": "#33583f",
}

STONE = ["stone", "stone", "andesite", "cobbled_deepslate"]
QUAY = ["stone_bricks", "stone_bricks", "stone_bricks", "cracked_stone_bricks", "mossy_stone_bricks"]


def build() -> Canvas:
    c = Canvas(256, 40, 176, seed=2611)
    x, z = c.grid()
    r = np.hypot(x, z)
    a = np.degrees(np.arctan2(z, x))                   # 0 = east, 90 = south, 180 = west, -90 = north
    wob = c.noise(60, 3) * 10 + c.noise(18, 2) * 3
    # the bay: land from the north round to the south-east, open sea on the rest
    mouth = np.clip(np.minimum(a + 134, 66 - a) / 16, 0, 1)               # 0 at sea, 1 on land
    mouth = mouth * mouth * (3 - 2 * mouth)
    shore = 50 + wob
    rise = np.clip((r - shore) / 190, -1, 1)
    hills = 66 + np.clip(r - shore, -60, 60) * 0.42 + np.clip(rise, 0, 1) ** 1.3 * (14 + 92 * c.ridges(120))
    sea_floor = 50 + c.noise(30, 3) * 3
    h = np.where(r < shore, np.maximum(sea_floor, 66 - (shore - r) * 0.9), hills)
    h = sea_floor + (h - sea_floor) * mouth
    # the headland with the lighthouse, south-west
    hx, hz = -34, 86
    d = np.hypot((x - hx) / 1.25, (z - hz) / 0.8) + c.noise(14, 3) * 5
    h = np.maximum(h, 84 - np.maximum(0, d - 11) ** 1.15 * 0.95)
    spine = np.abs(z - (86 + (x + 34) * 0.12)) + c.noise(20, 3) * 5      # a low spit ties it to the land
    h = np.where((x > -34) & (x < 80), np.maximum(h, 71 - spine * 1.2), h)
    # islets in the mouth
    for ix, iz, ih, ir in ((-128, -44, 84, 20), (-166, 58, 78, 15), (-205, -8, 73, 11)):
        dd = np.hypot(x - ix, z - iz) + c.noise(12, 3) * 6
        h = np.maximum(h, ih - np.maximum(0, dd - ir * 0.25) * 1.7)
    town = (r > shore - 4) & (a > -82) & (a < 46) & (r < 132)
    h = np.where(town, np.maximum(66, 66 + np.floor((r - shore - 9) / 13).clip(0, 9) * 4), h)       # terraces
    c.terrain(h, "grass_block", "dirt", STONE, snow_from=139, steep=1.35)
    rocky = (c.h <= 66) & (c.v[:, 66 - c.Y0, :] == 0) | (c.h < 66)
    ys = np.arange(c.Y0, c.Y0 + c.H)
    c.where((ys[None, :, None] == c.h[:, None, :]) & rocky[:, None, :] & (c.v > 0), ["gravel", "stone", "andesite", "sand"])

    _quay_and_town(c, shore, r, a)
    _pier(c)
    _lighthouse(c, hx, hz)
    parts.ship(c, -23, -24, SEA)
    parts.ship(c, 10, 21, SEA, length=23, beam=3, masts=(6, 14), mast_h=19, furled=True)
    parts.ship(c, -112, -58, SEA, length=25, masts=(6, 14), mast_h=20)
    for bx, bz, al in ((8, -8, "x"), (18, 7, "x"), (-12, 9, "z"), (30, -14, "z"), (-20, 14, "x"), (22, -24, "x")):
        parts.rowboat(c, bx, bz, SEA, al)
    for k in range(140):                                   # lights under the water along the quay and round the pier
        t, q = np.radians(c.rng.uniform(-82, 46)), c.rng.uniform(4, 11)
        s = shore[int(50 * np.cos(t)) + 256, int(50 * np.sin(t)) + 256] - 6 - q
        bx, bz = (round(s * np.cos(t)), round(s * np.sin(t))) if k < 50 else (int(c.rng.integers(-13, 46)), int(c.rng.integers(-10, 11)))
        if c.get(bx, SEA, bz) == "" and k % 3 == 0:
            c.set(bx, SEA - 2, bz, "sea_lantern")
    for bx, bz in ((-26, 4), (-52, 12), (-80, -20), (-70, 38)):          # buoys mark the way out
        c.box(bx, SEA, bz, bx, SEA + 1, bz, "dark_prismarine"), c.set(bx, SEA + 2, bz, parts.GREEN)
    dens = np.clip((r - 84) / 40, 0, 1) * np.where((a > -86) & (a < 48) & (r < 134), 0.13, 0.95) * mouth
    dens = np.maximum(dens, np.where((r > 62) & ((a > 50) | (a < -90)), 0.75, 0) * mouth) * (c.noise(40, 2) > -0.75)
    c.forest(dens, 8, 21, 30000)
    return c


def _quay_and_town(c, shore, r, a) -> None:
    rng = c.rng
    R = c.R
    front = (r > shore - 6) & (r < shore + 9) & (a > -84) & (a < 48)
    for i, j in zip(*np.nonzero(front)):
        c.box(i - R, 52, j - R, i - R, 66, j - R, QUAY)
        c.h[i, j] = 66
        edge = r[i, j] < shore[i, j] - 5
        if edge:
            c.set(i - R, 66, j - R, "polished_andesite")
    # lamps along the edge
    for deg in range(-81, 47, 8):
        t = np.radians(deg)
        s = shore[int(50 * np.cos(t)) + R, int(50 * np.sin(t)) + R] - 3.5
        parts.lamp(c, round(s * np.cos(t)), 67, round(s * np.sin(t)), 4)
    walls = ["calcite", "white_terracotta", "light_gray_terracotta", "stripped_spruce_wood[axis=y]", "mud_bricks", "cyan_terracotta", "stone_bricks"]
    roofs = ["deepslate_tile", "deepslate_tile", "dark_oak", "dark_prismarine", "spruce"]
    used = np.zeros((2 * R, 2 * R), bool)
    placed = 0
    for row in range(6):
        for deg in np.arange(-80, 44, 4.4 - row * 0.42):
            t = np.radians(deg + rng.uniform(-1.2, 1.2))
            base = 50 + 13 + row * 13
            cx, cz = base * np.cos(t), base * np.sin(t)
            w, d = int(rng.integers(7, 11)), int(rng.integers(7, 10))
            x0, z0 = int(cx - w / 2), int(cz - d / 2)
            s = (slice(x0 + R - 1, x0 + w + R + 1), slice(z0 + R - 1, z0 + d + R + 1))
            if used[s].any() or (r[s] < shore[s] + 7).any() or abs(cz) < 3 and row == 0:
                continue
            y = int(np.median(c.h[s]))
            used[s] = True
            for i in range(s[0].start, s[0].stop):                       # nothing grows through the floor
                for j in range(s[1].start, s[1].stop):
                    c.v[i, y + 1 - c.Y0:y + 6 - c.Y0, j] = 0
            floors = int(rng.integers(2, 4)) if row < 3 else int(rng.integers(1, 3))
            warm = rng.random() < 0.16
            parts.house(c, x0, z0, y, w, d, floors, c.pick(walls), c.pick(roofs), ridge=c.pick(["x", "z"]), lit=0.62,
                        glass=("yellow_stained_glass",) if warm else ("lime_stained_glass", "light_gray_stained_glass"),
                        light="ochre_froglight" if warm else parts.GREEN)
            if rng.random() < 0.6:
                fx, fz = int((base - 6.5) * np.cos(t)), int((base - 6.5) * np.sin(t))
                if not used[fx + R, fz + R]:
                    parts.lamp(c, fx, c.ground(fx, fz) + 1, fz, 3)
            placed += 1
    assert placed > 50, placed
    # the clock tower above the roofs
    t = np.radians(-34)
    tx, tz = int(92 * np.cos(t)), int(92 * np.sin(t))
    y = c.ground(tx, tz)
    c.box(tx - 4, y - 8, tz - 4, tx + 4, y + 30, tz + 4, QUAY)
    c.box(tx - 5, y + 30, tz - 5, tx + 5, y + 30, tz + 5, "polished_deepslate")
    for sx, sz in ((-1, -1), (1, -1), (-1, 1), (1, 1)):
        c.box(tx + 4 * sx, y + 31, tz + 4 * sz, tx + 4 * sx, y + 36, tz + 4 * sz, "stone_bricks")
    c.box(tx - 1, y + 32, tz - 1, tx + 1, y + 34, tz + 1, parts.GREEN)
    for k in range(9):
        q = 5 - k * 0.6
        c.box(round(tx - q), y + 37 + k, round(tz - q), round(tx + q), y + 37 + k, round(tz + q), "dark_prismarine")
    c.box(tx, y + 46, tz, tx, y + 49, tz, "lightning_rod[facing=up]")
    for dx, dz, ax in ((-4, 0, 0), (0, 4, 1), (4, 0, 0), (0, -4, 1)):                     # a dial on each side
        right = 1 if (dx, dz) in ((-4, 0), (0, 4)) else -1                                 # clockwise as seen from outside
        hands = {(0, 0), (0, 1), (0, 2), (right, -1)}                                      # five o'clock
        for u in range(-3, 4):
            for v in range(-3, 4):
                if u * u + v * v < 11:
                    p = (tx + dx, y + 24 + v, tz + u) if ax == 0 else (tx + u, y + 24 + v, tz + dz)
                    c.set(*p, "polished_blackstone" if (u, v) in hands else parts.GREEN)


def _pier(c) -> None:
    for x in range(-9, 52):
        head = x < 6
        for z in range(-6 if head else -2, 7 if head else 3):
            if c.get(x, 66, z).startswith(("stone", "polished", "cracked", "mossy")):
                continue
            c.set(x, 66, z, c.pick(["spruce_planks", "spruce_planks", "dark_oak_planks", "stripped_spruce_wood[axis=z]"]))
        if x % 4 == 0:
            for z in ((-6, 6) if head else (-2, 2)):
                if c.get(x, 66, z).startswith(("stone", "polished", "cracked", "mossy")):
                    continue
                c.box(x, 48, z, x, 67, z, "dark_oak_log[axis=y]")
                c.set(x, 68, z, "dark_oak_slab[type=bottom]")
        elif x % 4 == 2:
            for z in ((-6, 6) if head else (-2, 2)):
                c.set(x, 67, z, "dark_oak_fence")
    for z in range(-6, 7):
        c.set(-9, 67, z, "dark_oak_fence")
    for x, z, dx, dz in ((-8, -5, 1, 0), (-8, 5, 1, 0), (4, -5, 0, 1), (4, 5, 0, -1), (16, 2, 0, -1), (28, -2, 0, 1), (40, 2, 0, -1)):
        parts.arm_lamp(c, x, 67, z, dx, dz, 5)
    for x, z, n in ((-6, 4, 2), (-5, 5, 1), (-5, 4, 1), (2, -5, 1), (1, -5, 2), (1, -4, 1), (3, 4, 1)):
        for k in range(n):
            c.set(x, 67 + k, z, c.pick(["barrel[facing=up]", "spruce_wood[axis=y]", "barrel[facing=north]"]))
    c.set(-6, 69, 4, parts.LANTERN), c.set(2, 68, -5, parts.LANTERN)
    c.box(-3, 67, -5, -1, 67, -5, "hay_block[axis=x]")


def _lighthouse(c, x, z) -> None:
    y = c.ground(x, z)
    c.disc(x, y, z, 9, ["stone_bricks", "cobblestone", "andesite"])
    for k in range(38):
        rad = 5.2 - k * 0.055
        band = (k // 7) % 2
        c.disc(x, y + 1 + k, z, rad, "calcite" if band == 0 else "dark_prismarine", rad - 1.6 if k > 1 else -1)
        if k % 7 == 4 and k < 35:
            for dx, dz in ((1, 0), (0, 1), (-1, 0), (0, -1)):
                q = int(rad)
                c.box(x + dx * q, y + 1 + k, z + dz * q, x + dx * q, y + 2 + k, z + dz * q, "lime_stained_glass")
                c.set(x + dx * (q - 1), y + 1 + k, z + dz * (q - 1), parts.GREEN)
    t = y + 39
    c.disc(x, t, z, 6.4, "polished_deepslate")
    c.disc(x, t + 1, z, 6.4, "iron_bars", 5.4)
    for k in range(1, 6):
        c.disc(x, t + k, z, 3.2, "glass", 2.3)
        c.disc(x, t + k, z, 1.9, parts.GREEN if 1 < k < 6 else "polished_deepslate")
    c.disc(x, t + 6, z, 4.4, "polished_deepslate")
    for k in range(4):
        c.disc(x, t + 7 + k, z, 3.6 - k, "dark_prismarine")
    c.box(x, t + 11, z, x, t + 13, z, "lightning_rod[facing=up]")
    # the keeper's house and the steps
    parts.house(c, x + 9, z - 4, c.ground(x + 12, z), 9, 7, 1, "calcite", "deepslate_tile", lit=1.0, foot=12)
