"""The base block's look: a dark steel cube with brand-green lamps, a square border drawn on top (the land it claims)
and a door-sized house mark on the sides. smp-polish shows it on an item display around a bedrock block, and on the item.
Run to regenerate the PNGs under assets/smp/textures/block/ and the model + item definition."""
import json
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).parent / "assets/smp"
OUT = ROOT / "textures/block"

KEY = {
    "#": (28, 33, 36),        # frame
    ".": (62, 70, 76),        # steel
    "-": (92, 102, 109),      # steel, lit edge
    "=": (45, 51, 56),        # steel, shaded edge
    "g": (143, 209, 158),     # brand glow
    "d": (79, 122, 82),       # brand doom
    "e": (200, 162, 74),      # brand ember
    "o": (154, 163, 168),     # bolt
}

SIDE = [
    "################",
    "#o------------o#",
    "#-............=#",
    "#-.....gg.....=#",
    "#-....gddg....=#",
    "#-...gddddg...=#",
    "#-..gddddddg..=#",
    "#-.gddddddddg.=#",
    "#-..gddddddg..=#",
    "#-..gddeeddg..=#",
    "#-..gddeeddg..=#",
    "#-..gddeeddg..=#",
    "#-..gggggggg..=#",
    "#-............=#",
    "#o============o#",
    "################",
]
TOP = [
    "################",
    "#o------------o#",
    "#-gg.gg..gg.gg=#",
    "#-g..........g=#",
    "#-............=#",
    "#-g..------..g=#",
    "#-g..-gggg=..g=#",
    "#-...-geeg=...=#",
    "#-...-geeg=...=#",
    "#-g..-gggg=..g=#",
    "#-g..======..g=#",
    "#-............=#",
    "#-g..........g=#",
    "#-gg.gg..gg.gg=#",
    "#o============o#",
    "################",
]
BOTTOM = ["#" * 16] + ["#" + "=" * 14 + "#"] * 14 + ["#" * 16]


def draw(pattern, name):
    img = Image.new("RGBA", (16, 16))
    assert len(pattern) == 16, name
    for y, row in enumerate(pattern):
        assert len(row) == 16, (name, y, row)
        for x, c in enumerate(row):
            n = (x * 37 + y * 91) % 7 - 3 if c in ".=" else 0     # faint deterministic grain on the metal
            img.putpixel((x, y), tuple(max(0, min(255, v + n)) for v in KEY[c]) + (255,))
    img.save(OUT / f"{name}.png")


OUT.mkdir(parents=True, exist_ok=True)
draw(SIDE, "base_block_side")
draw(TOP, "base_block_top")
draw(BOTTOM, "base_block_bottom")
(ROOT / "models/item/base_block.json").write_text(json.dumps({
    "parent": "minecraft:block/cube_bottom_top",
    "textures": {"side": "smp:block/base_block_side", "top": "smp:block/base_block_top",
                 "bottom": "smp:block/base_block_bottom", "particle": "smp:block/base_block_side"}}, indent=2) + "\n")
(ROOT / "items/base_block.json").write_text(json.dumps(
    {"model": {"type": "minecraft:model", "model": "smp:item/base_block"}}, indent=2) + "\n")
print("wrote", OUT)
