"""Building blocks shared by the sets: houses, lamps, boats, columns, towers. All original, all drawn on a Canvas."""
from __future__ import annotations

import numpy as np

GREEN = "verdant_froglight"
LANTERN = "waxed_oxidized_copper_lantern[hanging=false]"
LANTERN_HANG = "waxed_oxidized_copper_lantern[hanging=true]"


def lamp(c, x, y, z, height=4, post="dark_oak_fence", head=GREEN, cap="deepslate_tile_slab[type=bottom]") -> None:
    """A street lamp: a post with a glowing head under a cap."""
    c.set(x, y, z, "polished_deepslate_wall")
    c.box(x, y + 1, z, x, y + height - 1, z, post)
    c.set(x, y + height, z, head)
    c.set(x, y + height + 1, z, cap)


def arm_lamp(c, x, y, z, dx, dz, height=5, post="dark_oak_fence") -> None:
    """A post with an arm and a lantern hanging from it."""
    c.box(x, y, z, x, y + height, z, post)
    c.set(x + dx, y + height, z + dz, post)
    c.set(x + dx, y + height - 1, z + dz, LANTERN_HANG)


def house(c, x, z, y, w, d, floors, wall, roof, beam="dark_oak_log", ridge="x", lit=0.6, glass=("lime_stained_glass",),
          light=GREEN, base="cobbled_deepslate", foot=8, chimney=True) -> None:
    """Footprint x..x+w-1, z..z+d-1, floor at y. Lit rooms hold a light block, so the windows glow and spill onto the street."""
    x1, z1, fh = x + w - 1, z + d - 1, 4
    top = y + floors * fh
    c.box(x, y - foot, z, x1, y, z1, base)
    c.box(x, y + 1, z, x1, top, z1, wall)
    c.box(x + 1, y + 1, z + 1, x1 - 1, top - 1, z1 - 1, "")
    for f in range(floors + 1):
        c.box(x + 1, y + f * fh, z + 1, x1 - 1, y + f * fh, z1 - 1, "spruce_planks")
        axis = beam + "[axis={}]"
        if f:
            c.box(x, y + f * fh, z, x1, y + f * fh, z, axis.format("x"))
            c.box(x, y + f * fh, z1, x1, y + f * fh, z1, axis.format("x"))
            c.box(x, y + f * fh, z, x, y + f * fh, z1, axis.format("z"))
            c.box(x1, y + f * fh, z, x1, y + f * fh, z1, axis.format("z"))
    for cx, cz in ((x, z), (x1, z), (x, z1), (x1, z1)):
        c.box(cx, y + 1, cz, cx, top, cz, beam + "[axis=y]")
    c.box(x, y + 1, z, x1, y + 1, z, base), c.box(x, y + 1, z1, x1, y + 1, z1, base)
    c.box(x, y + 1, z, x, y + 1, z1, base), c.box(x1, y + 1, z, x1, y + 1, z1, base)
    for f in range(floors):
        yy = y + f * fh + 2
        on = c.rng.random() < lit
        if on:
            for lx in range(x + 2, x1 - 1, 4):
                for lz in range(z + 2, z1 - 1, 4):
                    c.set(lx, yy + 1, lz, light)
        pane = c.pick(glass) if on else "gray_stained_glass"
        for k in range(2, w - 2, 3):
            for zz, i in ((z, 1), (z1, -1)):
                c.box(x + k, yy, zz, x + k, yy + 1, zz, pane)
                if on:
                    c.set(x + k, yy + 1, zz + i, light)
        for k in range(2, d - 2, 3):
            for xx, i in ((x, 1), (x1, -1)):
                c.box(xx, yy, z + k, xx, yy + 1, z + k, pane)
                if on:
                    c.set(xx + i, yy + 1, z + k, light)
    # gable roof with one block of overhang
    if ridge == "x":
        n = (d + 2 + 1) // 2
        for k in range(n):
            a, b = z - 1 + k, z1 + 1 - k
            c.box(x - 1, top + k, a, x1 + 1, top + k, a, f"{roof}_stairs[facing=south]")
            c.box(x - 1, top + k, b, x1 + 1, top + k, b, f"{roof}_stairs[facing=north]")
            if a == b:
                c.box(x - 1, top + k, a, x1 + 1, top + k, a, f"{roof}_slab[type=bottom]")
            for xx in (x, x1):
                if b - a > 1:
                    c.box(xx, top + k, a + 1, xx, top + k, b - 1, wall)
        if d % 2 == 0:
            c.box(x - 1, top + n, z + d // 2 - 1, x1 + 1, top + n, z + d // 2, f"{roof}_slab[type=bottom]")
    else:
        n = (w + 2 + 1) // 2
        for k in range(n):
            a, b = x - 1 + k, x1 + 1 - k
            c.box(a, top + k, z - 1, a, top + k, z1 + 1, f"{roof}_stairs[facing=east]")
            c.box(b, top + k, z - 1, b, top + k, z1 + 1, f"{roof}_stairs[facing=west]")
            if a == b:
                c.box(a, top + k, z - 1, a, top + k, z1 + 1, f"{roof}_slab[type=bottom]")
            for zz in (z, z1):
                if b - a > 1:
                    c.box(a + 1, top + k, zz, b - 1, top + k, zz, wall)
        if w % 2 == 0:
            c.box(x + w // 2 - 1, top + n, z - 1, x + w // 2, top + n, z1 + 1, f"{roof}_slab[type=bottom]")
    if chimney:
        c.box(x + w - 3, top, z + 2, x + w - 3, top + n + 2, z + 2, "deepslate_bricks")


def rowboat(c, x, z, y, along="x", n=5) -> None:
    """A small open boat floating at water level y."""
    for k in range(n):
        for s in (-1, 0, 1):
            p = (x + k, y, z + s) if along == "x" else (x + s, y, z + k)
            end = k in (0, n - 1)
            if s == 0:
                c.set(*p, "spruce_planks" if end else "spruce_slab[type=bottom,waterlogged=true]")
            elif not end:
                c.set(p[0], y + 1, p[2], "spruce_slab[type=bottom]"), c.set(*p, "spruce_planks")
            if end and s == 0:
                c.set(p[0], y + 1, p[2], "dark_oak_slab[type=bottom]")


def ship(c, x, z, y, length=27, beam=4, masts=(6, 15), mast_h=22, sail="light_gray_wool", furled=False) -> None:
    """A two-masted ship along x, bow towards +x; y = water level."""
    hull, trim = "dark_oak_planks", "stripped_spruce_wood[axis=x]"
    for k in range(length):
        t = k / (length - 1)
        half = beam * (1 - max(0, (t - 0.62) / 0.38) ** 2) * (0.82 + 0.18 * min(1, t / 0.12))
        sheer = 3 + int(round(2.2 * max(0, (t - 0.55) / 0.45) ** 1.6)) + (3 if t < 0.22 else 0)
        for s in range(-beam, beam + 1):
            if abs(s) > half + 0.2:
                continue
            edge = abs(s) + 1 > half + 0.2
            for h in range(-2, sheer + 1):
                keel = half - (0 if h >= 0 else 1.3 * -h)
                if abs(s) > keel:
                    continue
                if edge or h == sheer - 1 or h == -2 or k in (0, length - 1):
                    c.set(x + k, y + h, z + s, trim if (h == sheer and edge) or (h == 1 and edge) else hull if h != sheer else "" if not edge else hull)
                elif h < sheer - 1:
                    c.set(x + k, y + h, z + s, "air")
            if edge and k % 3 == 0:
                c.set(x + k, y + sheer + 1, z + s, "dark_oak_fence")
    # stern cabin windows and lanterns
    for s in range(-beam + 2, beam - 1, 2):
        c.set(x, y + 3, z + s, "lime_stained_glass")
        c.set(x + 1, y + 3, z + s, GREEN)
    c.set(x, y + 8, z, GREEN), c.set(x, y + 7, z, "dark_oak_fence")
    for i in range(6):                                    # bowsprit
        c.set(x + length - 1 + i, y + 5 + i // 2, z, "stripped_spruce_wood[axis=x]")
    for m, mk in enumerate(masts):
        mh = mast_h - 3 * m
        c.box(x + mk, y + 1, z, x + mk, y + mh, z, "stripped_spruce_wood[axis=y]")
        c.set(x + mk, y + mh + 1, z, "dark_oak_fence")
        for yy, hw in ((7, beam + 3), (7 + (mh - 8) // 2, beam + 1), (mh - 1, beam - 1)):
            c.box(x + mk, y + yy, z - hw, x + mk, y + yy, z + hw, "spruce_fence")
        for (y0, w0), (y1, w1) in (((7, beam + 3), (7 + (mh - 8) // 2, beam + 1)), ((7 + (mh - 8) // 2, beam + 1), (mh - 1, beam - 1))):
            for yy in range(y0 + 1, y1):
                t = (yy - y0) / (y1 - y0)
                hw = int(round(w0 + (w1 - w0) * t)) - 1
                belly = 1 if 0.15 < t < 0.8 else 0
                if furled and yy < y1 - 1:
                    continue
                c.box(x + mk + belly, y + yy, z - hw, x + mk + belly, y + yy, z + hw, sail)
        c.set(x + mk - 1, y + 6, z, LANTERN_HANG), c.set(x + mk - 1, y + 7, z, "spruce_fence")


def column(c, x, z, y, height, broken=False, r=1.6, stone=("stone_bricks", "stone_bricks", "cracked_stone_bricks", "mossy_stone_bricks")) -> None:
    """A round column on a square plinth; a broken one ends ragged, without its capital."""
    s = int(np.ceil(r)) + 1
    c.box(x - s, y, z - s, x + s, y + 1, z + s, list(stone))
    c.disc(x, y + 2, z, r + 0.7, stone)
    for k in range(3, height):
        c.disc(x, y + k, z, r, stone)
    if broken:
        for k in range(3):
            for dx in (-1, 0, 1):
                for dz in (-1, 0, 1):
                    if c.rng.random() < 0.62 - 0.2 * k:
                        c.set(x + dx, y + height + k, z + dz, c.pick(stone))
    else:
        c.disc(x, y + height, z, r + 0.7, stone)
        c.box(x - s, y + height + 1, z - s, x + s, y + height + 2, z + s, list(stone))


def tower(c, x, z, y, w, d, floors, body, glass_dark, lit=0.42, lights=(("lime_stained_glass", GREEN),), pitch=2, fh=4,
          crown=None, setbacks=(), groups=0.72) -> int:
    """A high-rise: piers every `pitch`+1 blocks, a window band per floor. Whole runs of a floor are lit together, like
    offices. setbacks: ((share of the height, blocks to step in), ...). Returns the roof's y."""
    x0, z0, x1, z1 = x, z, x + w - 1, z + d - 1
    steps = sorted((int(s * floors), k) for s, k in setbacks)
    for f in range(floors):
        while steps and f >= steps[0][0]:
            _, k = steps.pop(0)
            c.box(x0, y + f * fh, z0, x1, y + f * fh, z1, body)
            x0, z0, x1, z1 = x0 + k, z0 + k, x1 - k, z1 - k
        yy = y + f * fh
        c.box(x0, yy, z0, x1, yy + fh - 1, z1, body)
        for side in range(4):
            n = (x1 - x0 if side < 2 else z1 - z0) + 1
            run, state = 0, None
            for k in range(1, n - 1):
                if k % (pitch + 1) == 0:
                    continue
                if run <= 0:
                    state = c.pick(lights) if c.rng.random() < lit else None
                    run = int(c.rng.integers(1, 4)) * pitch if c.rng.random() < groups else pitch
                run -= 1
                for h in range(1, fh - 1):
                    if side == 0:
                        a, b = (x0 + k, yy + h, z0), (x0 + k, yy + h, z0 + 1)
                    elif side == 1:
                        a, b = (x0 + k, yy + h, z1), (x0 + k, yy + h, z1 - 1)
                    elif side == 2:
                        a, b = (x0, yy + h, z0 + k), (x0 + 1, yy + h, z0 + k)
                    else:
                        a, b = (x1, yy + h, z0 + k), (x1 - 1, yy + h, z0 + k)
                    c.set(*a, state[0] if state else glass_dark)
                    if state:
                        c.set(*b, state[1])
    top = y + floors * fh
    c.box(x0, top, z0, x1, top, z1, body)
    c.box(x0, top + 1, z0, x1, top + 1, z1, body), c.box(x0 + 1, top + 1, z0 + 1, x1 - 1, top + 1, z1 - 1, "")
    cx, cz = (x0 + x1) // 2, (z0 + z1) // 2
    if crown == "spire":
        for k in range(5):
            r = min(x1 - x0, z1 - z0) // 2 - 1 - k * 2
            if r < 1:
                break
            c.box(cx - r, top + 1 + k * 3, cz - r, cx + r, top + 3 + k * 3, cz + r, body)
            for s in (-r, r):
                c.set(cx + s, top + 3 + k * 3, cz + s, GREEN), c.set(cx + s, top + 3 + k * 3, cz - s, GREEN)
            last = top + 4 + k * 3
        c.box(cx, last, cz, cx, last + 12, cz, "iron_bars")
        c.set(cx, last + 13, cz, GREEN)
    elif crown == "band":
        c.box(x0 + 1, top + 1, z0 + 1, x1 - 1, top + 5, z1 - 1, body)
        for yy in (top + 3,):
            c.box(x0 + 1, yy, z0 + 1, x1 - 1, yy, z1 - 1, GREEN)
        c.box(x0 + 2, top + 3, z0 + 2, x1 - 2, top + 3, z1 - 2, body)
        c.box(x0 + 1, top + 6, z0 + 1, x1 - 1, top + 6, z1 - 1, body), c.box(x0 + 2, top + 6, z0 + 2, x1 - 2, top + 6, z1 - 2, "")
        c.box(x0 + 2, top + 5, z0 + 2, x1 - 2, top + 5, z1 - 2, "deepslate_tiles")          # the roof itself: a dark deck with plant on it
        for _ in range((x1 - x0) * (z1 - z0) // 45):
            vx, vz = int(c.rng.integers(x0 + 3, max(x0 + 4, x1 - 5))), int(c.rng.integers(z0 + 3, max(z0 + 4, z1 - 5)))
            vw, vd, vh = (int(q) for q in c.rng.integers(1, 4, 3))
            c.box(vx, top + 6, vz, vx + vw, top + 5 + vh, vz + vd, str(c.rng.choice(["polished_andesite", "polished_deepslate", "oxidized_cut_copper"])))
        c.set(x0 + 3, top + 6, z0 + 3, "polished_deepslate_wall"), c.set(x0 + 3, top + 7, z0 + 3, GREEN)
    elif crown == "mast":
        c.box(cx - 2, top + 1, cz - 2, cx + 2, top + 4, cz + 2, body)
        c.box(cx, top + 5, cz, cx, top + 18, cz, "iron_bars")
        c.set(cx, top + 19, cz, GREEN), c.set(cx, top + 11, cz, GREEN)
    elif crown == "tank":
        c.box(cx - 2, top + 1, cz - 2, cx + 2, top + 2, cz + 2, "")
        for dx, dz in ((-2, -2), (2, -2), (-2, 2), (2, 2)):
            c.box(cx + dx, top + 1, cz + dz, cx + dx, top + 3, cz + dz, "dark_oak_fence")
        for k in range(4, 8):
            c.disc(cx, top + k, cz, 2.8, "spruce_planks")
        c.disc(cx, top + 8, cz, 2.0, "deepslate_tile_slab[type=bottom]")
    return top
