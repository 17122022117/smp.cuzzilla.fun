"""Schematics for the tests: .litematic files as Litematica writes them (minus extras), from a dict or a whole grid."""
import importlib.util
import math
from pathlib import Path

_spec = importlib.util.spec_from_file_location("smpnbt", Path(__file__).resolve().parents[2] / "gateway/smpgate/nbt.py")
nbt = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(nbt)

AIR = ("minecraft:air", {})


def b(name, **props):
    return ("minecraft:" + name, {k: str(v).lower() for k, v in props.items()})


def pack(values, bits):
    words = [0] * ((len(values) * bits + 63) // 64)
    for i, v in enumerate(values):
        start = i * bits
        w, off = start >> 6, start & 63
        words[w] |= (v << off) & 0xFFFFFFFFFFFFFFFF
        if off + bits > 64:
            words[w + 1] |= v >> (64 - off)
    return [w - (1 << 64) if w >= 1 << 63 else w for w in words]


def grid(name, size, palette, values) -> bytes:
    """palette[0] is air; values in Litematica's order, (y * sz + z) * sx + x."""
    bits = max(2, (len(palette) - 1).bit_length())
    pal = [{"Name": (nbt.STRING, n), **({"Properties": (nbt.COMPOUND, {k: (nbt.STRING, v) for k, v in pr.items()})} if pr else {})}
           for n, pr in palette]
    return nbt.write_gzip({"Version": (nbt.INT, 6), "MinecraftDataVersion": (nbt.INT, 4556),
                           "Metadata": (nbt.COMPOUND, {"Name": (nbt.STRING, name)}),
                           "Regions": (nbt.COMPOUND, {name: (nbt.COMPOUND, {
                               "Position": (nbt.COMPOUND, {k: (nbt.INT, 0) for k in "xyz"}),
                               "Size": (nbt.COMPOUND, {k: (nbt.INT, v) for k, v in zip("xyz", size)}),
                               "BlockStatePalette": (nbt.LIST, (nbt.COMPOUND, pal)),
                               "BlockStates": (nbt.LONG_ARRAY, pack(values, bits))})})})


def litematic(name, blocks: dict) -> bytes:
    """{(x, y, z): ("minecraft:stone", {props})} -> a one-region .litematic."""
    sx, sy, sz = (max(k[a] for k in blocks) + 1 for a in range(3))
    palette, index = [AIR], {}
    values = [0] * (sx * sy * sz)
    for (x, y, z), st in blocks.items():
        key = (st[0], tuple(sorted(st[1].items())))
        if key not in index:
            index[key] = len(palette)
            palette.append(st)
        values[(y * sz + z) * sx + x] = index[key]
    return grid(name, (sx, sy, sz), palette, values)


def showcase() -> dict:
    """One of each thing a preview gets wrong easily: tints, see-through, water, part blocks, block entities."""
    out = {(x, 0, z): b("grass_block", snowy=False) for x in range(13) for z in range(13)}
    def row(z, *blocks):
        for i, s in enumerate(blocks):
            if s:
                out[(1 + i * 2, 1, z)] = s
    chest = dict(facing="south", waterlogged=False)
    row(1, b("chest", type="single", **chest), b("ender_chest", **chest), b("shulker_box", facing="up"),
        b("decorated_pot", facing="south", cracked=False, waterlogged=False), b("bell", attachment="floor", facing="south", powered=False),
        b("enchanting_table"))
    row(3, b("oak_sign", rotation=0, waterlogged=False), b("red_banner", rotation=0), b("creeper_head", rotation=0, powered=False),
        b("player_head", rotation=2, powered=False), b("campfire", facing="south", lit=True, signal_fire=False, waterlogged=False),
        b("lectern", facing="south", has_book=False, powered=False))
    row(5, b("oak_stairs", facing="north", half="bottom", shape="straight", waterlogged=False), b("stone_slab", type="bottom", waterlogged=False),
        b("oak_fence", east=True, west=False, north=False, south=False, waterlogged=False), b("iron_bars", east=True, west=True, north=False,
        south=False, waterlogged=False), b("torch"), b("poppy"))
    out[(1, 1, 7)] = b("red_bed", facing="south", occupied=False, part="foot")
    out[(1, 1, 8)] = b("red_bed", facing="south", occupied=False, part="head")
    for y in (1, 2):
        for z in (7, 8):
            for x in (4, 5):
                out[(x, y, z)] = b("lime_stained_glass")
    for y in (1, 2, 3):
        out[(8, y, 8)] = b("oak_log", axis="y")
    for x in range(7, 10):
        for z in range(7, 10):
            for y in (4, 5):
                out[(x, y, z)] = b("oak_leaves", distance=1, persistent=True, waterlogged=False)
    for x in range(2, 6):
        for z in range(10, 13):
            edge = x in (2, 5) or z in (10, 12)
            out[(x, 1, z)] = b("stone_bricks") if edge else b("water", level=0)
    for x in range(8, 12):
        out[(x, 1, 11)] = b("glass")
        out[(x, 2, 11)] = b("lava", level=0) if x == 9 else b("ice")
    return out


def tower(w=21, h=40) -> dict:
    """A medium build: a hollow brick tower with floors, windows, stairs and furniture inside."""
    out = {}
    for y in range(h):
        for x in range(w):
            for z in range(w):
                wall = x in (0, w - 1) or z in (0, w - 1)
                if y % 8 == 0:
                    out[(x, y, z)] = b("spruce_planks")
                elif wall:
                    window = y % 8 in (3, 4) and (x + z) % 5 in (1, 2)
                    out[(x, y, z)] = b("glass") if window else b("stone_bricks") if (x * 7 + y * 3 + z) % 6 else b("mossy_stone_bricks")
                elif y % 8 == 1 and (x + 2 * z) % 9 == 0:
                    out[(x, y, z)] = b("chest", type="single", facing="south", waterlogged=False)
    return out


def landscape(n=128) -> tuple:
    """The biggest box as somebody would really save it: hills with grass, a lake, trees, a town of small houses."""
    pal = [AIR, b("stone"), b("dirt"), b("grass_block", snowy=False), b("water", level=0), b("sand"), b("oak_log", axis="y"),
           b("oak_leaves", distance=1, persistent=True, waterlogged=False), b("oak_planks"), b("glass"), b("stone_bricks"), b("short_grass"),
           b("oak_fence", east=True, west=True, north=False, south=False, waterlogged=False), b("chest", type="single", facing="south", waterlogged=False)]
    v = [0] * (n * n * n)
    top = [[int(40 + 16 * math.sin(x / 17) + 13 * math.cos(z / 13) + 5 * math.sin((x + z) / 6)) for x in range(n)] for z in range(n)]
    def put(x, y, z, c):
        if 0 <= x < n and 0 <= y < n and 0 <= z < n:
            v[(y * n + z) * n + x] = c
    for z in range(n):
        for x in range(n):
            t = top[z][x]
            for y in range(t + 1):
                put(x, y, z, 1 if y < t - 3 else 2 if y < t else (5 if t < 32 else 3))
            for y in range(t + 1, 30):
                put(x, y, z, 4)
            if t >= 32 and (x * 31 + z * 17) % 7 == 0:
                put(x, t + 1, z, 11)
    for z in range(4, n - 8, 11):
        for x in range(4, n - 8, 11):
            t = top[z][x]
            if t < 32:
                continue
            if (x * 5 + z * 3) % 4 == 0:                    # a house
                for y in range(t, t + 7):
                    for i in range(8):
                        for j in range(8):
                            edge = i in (0, 7) or j in (0, 7)
                            put(x + i, y, z + j, 10 if y in (t, t + 6) else (9 if edge and (i + j) % 3 == 0 and y in (t + 2, t + 3) else 8 if edge else 0))
                put(x + 3, t + 1, z + 3, 13)
            else:                                            # a tree
                for y in range(t + 1, t + 7):
                    put(x, y, z, 6)
                for y in range(t + 5, t + 9):
                    for i in range(-2, 3):
                        for j in range(-2, 3):
                            if i or j or y > t + 6:
                                put(x + i, y, z + j, 7)
    return (n, n, n), pal, v


def worst(n=128) -> tuple:
    """The worst case: every second block of the biggest box, so no face hides another."""
    pal = [AIR, b("stone"), b("chest", type="single", facing="south", waterlogged=False), b("glass")]
    return (n, n, n), pal, [(1 + (x // 2 + y + z) % 3) if (x + y + z) & 1 else 0 for y in range(n) for z in range(n) for x in range(n)]
