"""Ruins: a broken rotunda on a crag. A great stone ring frames the moon, an aqueduct walks across a forest valley, a lake with
drowned halls lies on the other side, mountains close the horizon."""
from __future__ import annotations

import numpy as np

from .. import parts
from ..voxels import Canvas

FLOOR = 118
LAKE = 71
CAMERA = (0.5, 131.6, 0.5)
GRADE = {"floor": 0.24}                      # a pale stone floor: darker than the others need
YAW = -76.0                                # what the menu shows first: the ring, a little left (at -90 the columns' corners lie exactly on the face edges)
RING = (68, 147, 0)                        # x, y of the centre, z
ENV = {
    "layers": [("deepslate", 112)],
    "sky": "#050d0d", "fog": "#17332c", "fog_start": 50.0, "fog_end": 560.0, "sky_fog_end": 300.0,
    "moon_angle": -71.0, "star_angle": 200.0, "stars": 0.7, "moon_phase": "full_moon",
    "sky_light": "#86aeb4", "sky_light_factor": 0.42, "ambient": "#090f0f", "block_light": "#9fe8a6",
    "water": "#1f5b50", "grass": "#41684d", "foliage": "#2f5540",
}
BRICK = ["stone_bricks", "stone_bricks", "stone_bricks", "cracked_stone_bricks", "mossy_stone_bricks", "andesite"]
PALE = ["polished_andesite", "stone_bricks", "polished_andesite", "cracked_stone_bricks", "mossy_stone_bricks"]
ROCK = ["stone", "stone", "andesite", "tuff"]


def build() -> Canvas:
    c = Canvas(256, 48, 184, seed=907)
    x, z = c.grid()
    r = np.hypot(x, z)
    n1, n2 = c.noise(50, 4), c.noise(16, 3)
    valley = 76 + n1 * 7 + n2 * 2
    ring = np.clip((r + n1 * 26 - 128) / 110, 0, 1)
    h = valley + ring ** 1.2 * (30 + 118 * c.ridges(130))
    # the lake to the west
    d = np.hypot((x + 104) / 1.2, (z - 6) / 1.45) + c.noise(26, 3) * 13
    h = np.where(d < 70, np.minimum(h, 58 + d * 0.2), np.where(d < 100, np.minimum(h, 72 + (d - 70) * 1.0), h))
    crag = FLOOR - np.maximum(0, r + n2 * 4 - 19) ** 1.12 * 2.3
    h = np.maximum(h, crag)
    h = np.where(r < 18, FLOOR, h)
    d = np.hypot((x - RING[0]) / 0.85, (z - RING[2]) / 1.6) + n2 * 4                    # the ring's own crag
    h = np.maximum(h, FLOOR - 1 - np.maximum(0, d - 17) ** 1.1 * 1.9)
    d = np.hypot(x + 4, z - 88) + n2 * 6                                              # the temple's hill
    h = np.maximum(h, 113 - np.maximum(0, d - 19) ** 1.08 * 1.5)
    h = np.where(r > 244, h - (r - 244) * 1.2, h)                                      # the far side of the mountains
    c.terrain(h, "grass_block", "dirt", ROCK, snow_from=150, steep=1.35)
    water = (c.h < LAKE) & (x < -20)
    ys = np.arange(c.Y0, c.Y0 + c.H)[None, :, None]
    c.where((ys <= LAKE) & (ys > c.h[:, None, :]) & water[:, None, :], "water")

    _rotunda(c)
    _ring(c)
    _causeway(c)
    _aqueduct(c)
    _temple(c)
    _drowned(c)
    dens = np.where((r > 27) & (c.h > LAKE + 1), 0.9, 0) * (c.noise(34, 2) > -0.62)
    dens *= (np.abs(z + 82) > 8) & (np.hypot(x + 4, z - 86) > 32)                      # nothing under the aqueduct or before the temple
    dens *= np.clip((142 - c.h) / 22, 0, 1)                                            # the tree line
    dens *= np.hypot(x - RING[0], (z - RING[2]) / 1.5) > 25
    c.forest(dens, 9, 24, 34000, max_slope=1.5)
    for _ in range(26):                                                                # small lights down in the forest
        i, j = c.rng.integers(60, 452, 2)
        px, pz = i - 256, j - 256
        if 50 < np.hypot(px, pz) < 170 and c.h[i, j] > LAKE + 1 and c.slope[i, j] < 1.2:
            y = c.h[i, j]
            parts.column(c, px, pz, y, int(c.rng.integers(4, 9)), True, 0.9)
            for q, s in ((3, 0), (-3, 1), (0, 3), (1, -3)):
                c.set(px + q, c.ground(px + q, pz + s) + 1, pz + s, parts.GREEN)
    return c


def _rotunda(c) -> None:
    for i in range(-18, 19):
        for k in range(-18, 19):
            d, a = np.hypot(i, k), np.degrees(np.arctan2(k, i))
            if d > 17.6:
                continue
            star = abs((a + 22.5) % 45 - 22.5)                                          # an eight-pointed star in the floor
            tip = 10.5 - star * 0.34
            b = c.pick(BRICK)
            if d < 2.3:
                b = parts.GREEN if d < 1.2 else "chiseled_stone_bricks"
            elif d < tip:
                b = "dark_prismarine" if star < 11 else "polished_andesite"
            elif 11.2 < d < 12.3:
                b = parts.GREEN if int(a // 7.5) % 3 == 0 else "polished_deepslate"
            elif 12.3 <= d < 15:
                b = c.pick(PALE)
            c.box(i, FLOOR - 6, k, i, FLOOR - 1, k, "stone_bricks")
            c.set(i, FLOOR, k, b)
            if d > 11 and c.rng.random() < 0.07 and b != parts.GREEN:
                c.set(i, FLOOR + 1, k, c.pick(["moss_carpet", "moss_carpet", "stone_brick_slab[type=bottom]", "short_grass"]))
    whole = {1: 21, 2: 21, 3: 21, 7: 19, 8: 19}                                          # still standing: a span south-east, one north-west
    for n in range(12):
        a = np.radians(15 + n * 30)
        px, pz = round(14.4 * np.cos(a)), round(14.4 * np.sin(a))
        height = whole.get(n) or (3 if n in (0, 11) else int(c.rng.integers(5, 11)))
        parts.column(c, px, pz, FLOOR + 1, height, n not in whole, 1.0, PALE)
        if n not in whole:
            c.set(px, FLOOR + 1 + height, pz, parts.GREEN)
    for n in (1, 2, 7):                                                                 # the entablature they carry
        for t in np.linspace(15 + n * 30 - 7, 45 + n * 30 + 7, 70):
            a = np.radians(t)
            for rad in (13.2, 14, 14.8, 15.6):
                y = FLOOR + 1 + whole[n] + 3
                for k, b in enumerate((BRICK, PALE, BRICK)):
                    c.set(round(rad * np.cos(a)), y + k, round(rad * np.sin(a)), c.pick(b))
    for px, pz, n in ((-8, 6, 5), (3, -10, 4), (-4, -9, 3)):                            # fallen drums
        for k in range(n):
            for dy in range(3):
                for dz in range(3):
                    if (dy, dz) != (2, 0) and (dy, dz) != (2, 2):
                        c.set(px + k, FLOOR + 1 + dy, pz + dz, c.pick(PALE))


def _ring(c) -> None:
    cx, cy, cz = RING
    base = FLOOR - 1
    c.box(cx - 5, base - 20, cz - 15, cx + 5, base + 1, cz + 15, BRICK)
    c.box(cx - 7, base - 20, cz - 18, cx + 7, base, cz + 18, BRICK)
    for y in range(cy - 31, cy + 32):
        for z in range(cz - 31, cz + 32):
            d, a = np.hypot(y - cy, z - cz), np.degrees(np.arctan2(y - cy, z - cz))
            ragged = 4 * np.sin(y * 1.3) + 3 * np.sin(z * 0.9 + 1)
            if 28 + ragged < a < 63 + ragged * 0.7 or not 21.5 <= d <= 30.5 or y < base:
                continue
            for k in range(-3, 4):
                edge = abs(k) == 3
                if edge and (d > 29.4 or d < 22.6):
                    continue
                b = c.pick(BRICK)
                if edge and 25 <= d <= 26.6:
                    b = parts.GREEN if (a % 15) < 8.5 else "polished_deepslate"
                elif d < 22.6 and k == 0:
                    b = parts.GREEN if (a % 15) < 5 else "polished_deepslate"
                elif edge and (24.2 <= d < 25 or 26.6 < d <= 27.5):
                    b = "polished_deepslate"
                c.set(cx + k, y, z, b)
    for sx, sz, n in ((-9, 19, 6), (-8, 25, 4), (9, 22, 5), (-10, -20, 3)):             # what fell from the gap
        y = c.ground(cx + sx, cz + sz)
        for _ in range(n * 16):
            q = c.rng.normal(0, n / 2.6, 3)
            c.set(cx + sx + q[0], y + 1 + abs(q[1]), cz + sz + q[2], c.pick(BRICK))
        c.set(cx + sx, y + n // 2 + 2, cz + sz, parts.GREEN)


def _causeway(c) -> None:
    for x in range(16, 63):
        t = (x - 16) / 46
        y = FLOOR + round(2.4 * np.sin(np.pi * t))
        for z in range(-3, 4):
            if abs(z) == 3:
                c.set(x, y + 1, z, "stone_brick_wall" if x % 5 else "polished_deepslate")
            c.box(x, y - 2, z, x, y, z, BRICK)
        arch = abs((x - 20) % 14 - 7)
        c.box(x, y - 3 - int(max(0, arch - 3) ** 1.5), -2, x, y - 3, 2, BRICK)
        if arch >= 6:
            c.box(x, 72, -2, x, y - 3, 2, BRICK)
        if x % 10 == 5:
            for z in (-3, 3):
                c.set(x, y + 2, z, parts.LANTERN)


def _aqueduct(c) -> None:
    """Two tiers of arches right across the valley, side on, one span down."""
    deck, mid, z0, bay = 126, 104, -82, 16
    for x in range(-250, 250):
        k = (x + 256) % bay
        arch = abs(k - bay // 2)                                                       # bay/2 at a pier, 0 at the crown
        n = (x + 256 + bay // 2) // bay
        gap = n in (18, 19) and not (n == 18 and arch > 6)
        for z in range(z0 - 3, z0 + 4):
            side = abs(z - z0) == 3
            low = side is False or arch == bay // 2
            if arch >= 6 and low and c.ground(x, z) < mid:                             # lower tier
                c.box(x, c.ground(x, z) - 2, z, x, mid, z, BRICK)
            if low and c.ground(x, z) < mid:
                c.box(x, mid - 3 - int(max(0, arch - 1) ** 1.25), z, x, mid - 2, z, BRICK)
            if c.ground(x, z) < mid + 6:
                c.box(x, mid - 1, z, x, mid, z, PALE)
            if gap:
                if arch >= 6 and low:
                    c.box(x, mid, z, x, mid + 5 + int(c.rng.integers(0, 6)), z, BRICK)
                continue
            if c.ground(x, z) >= deck:
                continue
            if arch >= 6 and low:                                                      # upper tier
                c.box(x, max(mid, c.ground(x, z)), z, x, deck - 3, z, BRICK)
            if low:
                c.box(x, deck - 4 - int(max(0, arch - 1) ** 1.25), z, x, deck - 3, z, BRICK)
            c.box(x, deck - 2, z, x, deck, z, PALE if side else BRICK)
            if side:
                c.box(x, deck + 1, z, x, deck + 1, z, BRICK)
        if arch == bay // 2 and not gap and c.ground(x, z0) < deck:
            c.set(x, deck + 2, z0 + 3, "polished_deepslate_wall"), c.set(x, deck + 3, z0 + 3, parts.GREEN)
            if c.ground(x, z0) < mid:
                c.set(x, mid + 1, z0 + 3, parts.GREEN)
            c.set(x, deck - 12, z0 + 3, parts.GREEN) if n % 2 else None


def _temple(c) -> None:
    cx, cz, y = -4, 88, 113
    for k in range(5):
        c.box(cx - 17 + k, y - 12 if k == 0 else y + k, cz - 13 + k, cx + 17 - k, y + k, cz + 13 - k, BRICK)
    f = y + 5
    for i in range(-12, 13, 4):
        for s in (-8, 8):
            broken = (i, s) in ((8, -8), (12, -8), (12, 8), (4, 8))
            parts.column(c, cx + i, cz + s, f, 5 if broken else 13, broken, 1.0, PALE)
    for k in range(9):                                                                 # roof: half of it is left
        for i in range(-14, 6 - k // 2):
            for s in (-1, 1):
                c.box(cx + i, f + 16 + k, cz + s * (10 - k), cx + i, f + 16 + k, cz + s * (9 - k), "dark_prismarine" if (i + k) % 7 else "deepslate_tiles")
    c.box(cx - 14, f + 15, cz - 10, cx + 5, f + 15, cz - 7, BRICK), c.box(cx - 14, f + 15, cz + 7, cx + 5, f + 15, cz + 10, BRICK)
    c.box(cx - 10, f, cz - 4, cx + 4, f + 9, cz + 4, BRICK), c.box(cx - 9, f, cz - 3, cx + 3, f + 8, cz + 3, "")
    c.box(cx - 5, f, cz - 4, cx - 1, f + 6, cz - 4, "")
    c.box(cx - 6, f + 1, cz, cx, f + 4, cz + 2, parts.GREEN)
    for i in (-7, 1):
        c.box(cx + i, f + 2, cz - 4, cx + i, f + 5, cz - 4, "lime_stained_glass"), c.box(cx + i, f + 2, cz - 2, cx + i, f + 5, cz - 2, parts.GREEN)
    for i in range(-10, 13, 4):                                                        # light at the foot of the colonnade
        c.set(cx + i, f - 1, cz - 7, parts.GREEN)
    for i in range(-12, 13, 6):
        c.set(cx + i, f, cz - 11, "polished_deepslate_wall"), c.set(cx + i, f + 1, cz - 11, parts.GREEN)


def _drowned(c) -> None:
    for px, pz, n in ((-62, -16, 6), (-84, 28, 8), (-112, -30, 7), (-74, 52, 5), (-140, 20, 6)):
        for i in range(n):
            for s in (0, 9):
                hgt = int(c.rng.integers(6, 19))
                parts.column(c, px - i * 6, pz + s, 60, hgt + 8, hgt < 15, 1.0, PALE)
                if hgt >= 15 and s == 0:
                    c.set(px - i * 6, 60 + hgt + 11, pz, parts.GREEN)
        c.set(px - 3, LAKE + 1, pz + 4, "dark_prismarine"), c.set(px - 3, LAKE + 2, pz + 4, parts.GREEN)
    for _ in range(60):                                                                # lights under the water
        px, pz = int(c.rng.normal(-96, 26)), int(c.rng.normal(4, 34))
        if c.get(px, LAKE, pz) == "water":
            c.set(px, LAKE - int(c.rng.integers(1, 4)), pz, "sea_lantern")
    cx, cz = -88, 4                                                                   # a small lit shrine on an islet
    for k in range(4):
        c.disc(cx, 68 + k + 1, cz, 11 - k * 1.5, ["stone", "mossy_cobblestone", "andesite"])
    for n in range(8):
        a = np.radians(n * 45 + 22)
        c.box(cx + 5 * np.cos(a), 73, cz + 5 * np.sin(a), cx + 5 * np.cos(a), 80, cz + 5 * np.sin(a), PALE)
    c.disc(cx, 81, cz, 6.4, PALE)
    for k in range(6):
        c.disc(cx, 82 + k, cz, 5.6 - k, "dark_prismarine")
    c.box(cx, 73, cz, cx, 76, cz, parts.GREEN), c.set(cx, 88, cz, parts.GREEN)
