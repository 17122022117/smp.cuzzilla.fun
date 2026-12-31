#!/usr/bin/env python3
"""Take the machinery out of the Brawl map (Minecraft 1.4.7) before it is converted.

brawl_world.py <world folder>          changes it in place
brawl_world.py --check <world folder>  only counts; exit 1 if a machine is left

The original runs on command blocks, spawners, dispensers and redstone in hidden rooms. Our plugin does all of that, so
they go, everywhere: nothing in the world acts by itself anymore. What people see stays: arenas, rooms, portraits, the
lamp wall, the arena buttons, the plates, doors with their buttons. Mobs, carts and items lying around go too.
Blocks that held a machine turn into what keeps the room looking whole: command blocks into iron, the rest into air.
Nothing of the map is in this file or in the repo; the tests build a tiny world of their own.
"""
import gzip
import io
import json
import os
import struct
import sys
import time
import zlib
from pathlib import Path

sys.path.insert(0, os.path.dirname(os.path.realpath(__file__)))
from season0_void import read, write  # noqa: E402  the NBT reader/writer

AIR, IRON = 0, 42
COMMAND, SPAWNER, DISPENSER = 137, 52, 23
REDSTONE = {55, 75, 76, 93, 94, 149, 150, 151, 131, 132, 69, 28, 46, 152}   # wire, torches, repeaters, comparators, hooks, levers...
PLATES_BUTTONS = {70, 72, 77, 143, 147, 148}
LAMP_ON, LAMP_OFF = 124, 123
KEEP_ENTITIES = {"ItemFrame", "Painting"}
# The Fortress is Nether (8) or not set (255). In 1.4.7 its sky was blue all the same; today the Nether brings its dark fog.
# Plains (1) like everywhere else. The End (9) stays.
BIOMES = {8: 1, 255: 1}
# The End's biome had a black sky in any world, which made the arena's horizon grey. Today only that dimension is dark, so a
# datapack says it for the biome (26.3's own file without what grows there, plus the sky). Only this server's world has it.
SKY = "datapacks/brawl-sky"
SKY_FILES = {
    "pack.mcmeta": {"pack": {"description": "Brawl: The End's black sky", "min_format": [121, 0], "max_format": [121, 0]}},
    "data/minecraft/worldgen/biome/the_end.json": {
        "attributes": {"minecraft:visual/sky_color": "#000000"}, "carvers": [], "downfall": 0.5,
        "effects": {"water_color": "#3f76e4"}, "features": [], "has_precipitation": False, "temperature": 0.5},
}


def seen(x, y, z):
    """Plates and buttons people use: the rest of them belongs to machines."""
    if x == -7:                                  # colour and fighter plates
        return True
    if x == 48 and y == 65 and -45 <= z <= -38:  # arena buttons
        return True
    return x > 1000 and 5 < x % 1000 < 900       # inside an arena (the machines of the next one start at 975)


def tower_gear(x):
    """Tower Control's lifts: the plugin moves them, their pistons stay as blocks."""
    return x >= 6006


def machine(b, x, y, z):
    """What takes this block's place, or None if it may stay."""
    if b == COMMAND:
        return IRON
    if b == SPAWNER or b in REDSTONE:
        return AIR
    if b == DISPENSER:
        return None if tower_gear(x) else IRON     # the healing stations' dispensers are part of the picture (emptied below)
    if b in PLATES_BUTTONS:
        return None if seen(x, y, z) else AIR
    return LAMP_OFF if b == LAMP_ON and x % 1000 == 5 else None   # the lives' lamps start dark


def clean_chunk(root, count):
    level = root[1]["Level"][1][1]
    ox, oz = level["xPos"][1][1] * 16, level["zPos"][1][1] * 16
    gone = set()
    for sec in level["Sections"][1][2]:
        s = sec[1]
        blocks, data, oy = bytearray(s["Blocks"][1][1]), bytearray(s["Data"][1][1]), s["Y"][1][1] * 16
        dirty = False
        for i, b in enumerate(blocks):
            if b < 23:
                continue
            x, y, z = ox + (i & 15), oy + (i >> 8), oz + (i >> 4 & 15)
            to = machine(b, x, y, z)
            if to is None:
                continue
            count[b] = count.get(b, 0) + 1
            blocks[i] = to
            data[i >> 1] &= 0x0F if i & 1 else 0xF0
            gone.add((x, y, z))
            dirty = True
        if dirty:
            s["Blocks"] = (7, ("ba", bytes(blocks)))
            s["Data"] = (7, ("ba", bytes(data)))
    changed = bool(gone)

    def keep_tile(t):
        d = t[1]
        ident = d["id"][1][1]
        if ident in ("Control", "MobSpawner") or (d["x"][1][1], d["y"][1][1], d["z"][1][1]) in gone:
            return False
        if ident == "Trap":
            d["Items"] = (9, ("list", 10, []))
        return True

    for name, keep in (("TileEntities", keep_tile), ("Entities", lambda e: e[1]["id"][1][1] in KEEP_ENTITIES)):
        if name not in level:
            continue
        old = level[name][1][2]
        new = [e for e in old if keep(e)]
        if len(new) != len(old):
            count[name] = count.get(name, 0) + len(old) - len(new)
            changed = True
        level[name] = (9, ("list", 10 if new else level[name][1][1], new))
    if "Biomes" in level:
        old = bytes(level["Biomes"][1][1])
        new = bytes(BIOMES.get(b, b) for b in old)
        if new != old:
            count["Biomes"] = count.get("Biomes", 0) + sum(a != b for a, b in zip(old, new))
            level["Biomes"] = (7, ("ba", new))
            changed = True
    if "TileTicks" in level:                       # redstone that was about to switch
        del level["TileTicks"]
        changed = True
    return changed


def chunks(raw):
    for i in range(1024):
        off = struct.unpack(">I", raw[i * 4:i * 4 + 4])[0]
        if off >> 8:
            p = (off >> 8) * 4096
            n, kind = struct.unpack(">IB", raw[p:p + 5])
            body = raw[p + 5:p + 4 + n]
            yield i, (gzip.decompress(body) if kind == 1 else zlib.decompress(body))


def parse(raw):
    f = io.BytesIO(raw)
    t = f.read(1)[0]
    name = f.read(struct.unpack(">H", f.read(2))[0])
    return t, name, read(f, t)


def clean_region(path, count, check):
    raw = path.read_bytes()
    if len(raw) < 8192:
        return
    out, table, stamps, sector = [], bytearray(4096), bytearray(4096), 2
    now = struct.pack(">I", int(time.time()))
    for i, nbt in chunks(raw):
        t, name, root = parse(nbt)
        if clean_chunk(root, count):
            f = io.BytesIO()
            f.write(bytes([t]) + struct.pack(">H", len(name)) + name)
            write(f, t, root)
            nbt = f.getvalue()
        body = zlib.compress(nbt)
        rec = struct.pack(">IB", len(body) + 1, 2) + body
        rec += b"\0" * (-len(rec) % 4096)
        if len(rec) // 4096 > 255:
            raise ValueError(f"{path.name}: chunk {i} is too big")
        table[i * 4:i * 4 + 4] = struct.pack(">I", sector << 8 | len(rec) // 4096)
        stamps[i * 4:i * 4 + 4] = now
        out.append(rec)
        sector += len(rec) // 4096
    if not check:
        tmp = path.with_suffix(".tmp")
        tmp.write_bytes(bytes(table) + bytes(stamps) + b"".join(out))
        tmp.replace(path)


def main(argv):
    check = argv[:1] == ["--check"]
    if len(argv) != 1 + check:
        sys.exit(__doc__)
    world = Path(argv[-1])
    files = sorted((world / "region").glob("*.mca"))
    if not files:
        print(f"no region/*.mca in {world}: is that the old map?", file=sys.stderr)
        return 1
    count = {}
    for p in files:
        clean_region(p, count, check)
    if not check:
        for name, what in SKY_FILES.items():
            f = world / SKY / name
            f.parent.mkdir(parents=True, exist_ok=True)
            f.write_text(json.dumps(what, indent=2) + "\n")
    print(("left: " if check else "taken out: ") + (", ".join(f"{k}: {v}" for k, v in sorted(count.items(), key=str)) or "nothing"))
    return 1 if check and count else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
