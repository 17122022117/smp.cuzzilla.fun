#!/usr/bin/env python3
"""Make a 26.x world's missing chunks generate as empty void (Season 0 museum, docs/QOL3-PLAN.md M).

season0_void.py <world folder>

Every dimensions/minecraft/*/data/minecraft/world_gen_settings.dat lists the generator of each dimension; each is
replaced with an empty flat generator (no layers, void biome, no lakes/features) and generate_structures is turned
off. Chunks that exist on disk load as they were; anything never generated last year stays air. Idempotent.
A tiny NBT reader/writer (stdlib only) keeps this dependency-free.
"""
import gzip
import io
import struct
import sys
from pathlib import Path


def read(f, t):
    if t == 1: return ("b", struct.unpack(">b", f.read(1))[0])
    if t == 2: return ("s", struct.unpack(">h", f.read(2))[0])
    if t == 3: return ("i", struct.unpack(">i", f.read(4))[0])
    if t == 4: return ("l", struct.unpack(">q", f.read(8))[0])
    if t == 5: return ("f", struct.unpack(">f", f.read(4))[0])
    if t == 6: return ("d", struct.unpack(">d", f.read(8))[0])
    if t == 7: n = struct.unpack(">i", f.read(4))[0]; return ("ba", f.read(n))
    if t == 8: n = struct.unpack(">H", f.read(2))[0]; return ("str", f.read(n).decode("utf-8"))
    if t == 9:
        et = f.read(1)[0]; n = struct.unpack(">i", f.read(4))[0]
        return ("list", et, [read(f, et) for _ in range(n)])
    if t == 10:
        out = {}
        while True:
            ct = f.read(1)[0]
            if ct == 0: return ("c", out)
            n = struct.unpack(">H", f.read(2))[0]; name = f.read(n).decode("utf-8")
            out[name] = (ct, read(f, ct))
    if t == 11: n = struct.unpack(">i", f.read(4))[0]; return ("ia", list(struct.unpack(f">{n}i", f.read(4 * n))))
    if t == 12: n = struct.unpack(">i", f.read(4))[0]; return ("la", list(struct.unpack(f">{n}q", f.read(8 * n))))
    raise ValueError(f"bad tag {t}")


def write(f, t, v):
    k = v[0]
    if t == 1: f.write(struct.pack(">b", v[1]))
    elif t == 2: f.write(struct.pack(">h", v[1]))
    elif t == 3: f.write(struct.pack(">i", v[1]))
    elif t == 4: f.write(struct.pack(">q", v[1]))
    elif t == 5: f.write(struct.pack(">f", v[1]))
    elif t == 6: f.write(struct.pack(">d", v[1]))
    elif t == 7: f.write(struct.pack(">i", len(v[1]))); f.write(v[1])
    elif t == 8: b = v[1].encode("utf-8"); f.write(struct.pack(">H", len(b))); f.write(b)
    elif t == 9:
        f.write(bytes([v[1]])); f.write(struct.pack(">i", len(v[2])))
        for e in v[2]: write(f, v[1], e)
    elif t == 10:
        for name, (ct, cv) in v[1].items():
            f.write(bytes([ct])); b = name.encode("utf-8"); f.write(struct.pack(">H", len(b))); f.write(b)
            write(f, ct, cv)
        f.write(b"\x00")
    elif t == 11: f.write(struct.pack(">i", len(v[1]))); f.write(struct.pack(f">{len(v[1])}i", *v[1]))
    elif t == 12: f.write(struct.pack(">i", len(v[1]))); f.write(struct.pack(f">{len(v[1])}q", *v[1]))
    else: raise ValueError(f"bad tag {t} ({k})")


def S(s): return (8, ("str", s))


VOID = (10, ("c", {
    "type": S("minecraft:flat"),
    "settings": (10, ("c", {
        "biome": S("minecraft:the_void"),
        "layers": (9, ("list", 0, [])),
        "lakes": (1, ("b", 0)),
        "features": (1, ("b", 0)),
    })),
}))


def voidify(path: Path) -> int:
    raw = gzip.open(path).read()
    f = io.BytesIO(raw)
    t = f.read(1)[0]; n = struct.unpack(">H", f.read(2))[0]; rootname = f.read(n)
    root = read(f, t)
    data = root[1]["data"][1][1]
    changed = 0
    if data.get("generate_structures", (1, ("b", 1)))[1][1] != 0:
        data["generate_structures"] = (1, ("b", 0)); changed += 1
    for name, (_, dim) in data["dimensions"][1][1].items():
        gen = dim[1].get("generator")
        if gen is None or gen[1][1]["type"][1][1] != "minecraft:flat" or gen[1][1].get("settings", (0, ("c", {})))[1][1].get("layers", (9, ("list", 0, [1])))[1][2]:
            dim[1]["generator"] = VOID; changed += 1
    if changed:
        out = io.BytesIO()
        out.write(bytes([t])); out.write(struct.pack(">H", len(rootname))); out.write(rootname)
        write(out, t, root)
        tmp = path.with_suffix(".dat.tmp")
        with gzip.open(tmp, "wb") as g:
            g.write(out.getvalue())
        tmp.replace(path)
    return changed


def main(world: Path) -> int:
    files = sorted(world.glob("dimensions/minecraft/*/data/minecraft/world_gen_settings.dat"))
    if not files:
        print(f"no world_gen_settings.dat under {world}", file=sys.stderr)
        return 1
    for p in files:
        print(f"{p.relative_to(world)}: {voidify(p)} change(s)")
    return 0


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    sys.exit(main(Path(sys.argv[1])))
