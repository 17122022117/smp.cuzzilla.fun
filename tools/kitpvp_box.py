#!/usr/bin/env python3
"""Print the KitPvP arena's x/z box ("x1 z1 x2 z2") from the map's WorldEdit schematic (docs/KITPVP-PLAN.md).

kitpvp_box.py <unzipped map dir>

Map downloads often ship the arena as a .schematic next to the world; its WEOrigin + Width/Length say where the arena
sits in that world. ./ops.sh kitpvp-install force-loads this box once so every arena chunk is converted to the current
version and saved. Without a schematic, set KITPVP_BOX by hand. Stdlib only.
"""
import gzip
import struct
import sys
from pathlib import Path


def ints(data: bytes, names) -> dict:
    """Named TAG_Int (3) / TAG_Short (2) values (good enough for these few unique scalar keys)."""
    out = {}
    for name, tag in names:
        key = bytes([tag]) + struct.pack(">H", len(name)) + name.encode()
        i = data.find(key)
        if i < 0:
            raise ValueError(f"no {name} in the schematic")
        j = i + len(key)
        out[name] = struct.unpack(">i", data[j:j + 4])[0] if tag == 3 else struct.unpack(">h", data[j:j + 2])[0]
    return out


def box(schematic: Path) -> str:
    v = ints(gzip.open(schematic).read(), [("WEOriginX", 3), ("WEOriginZ", 3), ("Width", 2), ("Length", 2)])
    x1, z1 = v["WEOriginX"], v["WEOriginZ"]
    return f"{x1} {z1} {x1 + v['Width'] - 1} {z1 + v['Length'] - 1}"


def main() -> int:
    root = Path(sys.argv[1])
    found = sorted(root.rglob("*.schematic"))
    if not found:
        print('no schematic in the map: set KITPVP_BOX="x1 z1 x2 z2"', file=sys.stderr)
        return 1
    print(box(found[0]))
    return 0


if __name__ == "__main__":
    sys.exit(main())
