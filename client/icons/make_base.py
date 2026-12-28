"""The base block's look (and, below, the alarm's, the breach charge's and the Signal Jammer's): a dark steel cube with brand-green lamps, a square border drawn on top (the land it claims)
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

# the alarm: the same steel, a bell on its sides and four lamps; off, the bell and the lamps are dark
BELL = [
    "################",
    "#o------------o#",
    "#-.....EE.....=#",
    "#-....eEEe....=#",
    "#-...eEEEEe...=#",
    "#-...eEEEEe...=#",
    "#-...eEEEEe...=#",
    "#-..eEEEEEEe..=#",
    "#-..eEEEEEEe..=#",
    "#-.eeeeeeeeee.=#",
    "#-.....##.....=#",
    "#-.....ee.....=#",
    "#-............=#",
    "#-gg........gg=#",
    "#o============o#",
    "################",
]
BELL_TOP = [
    "################",
    "#o------------o#",
    "#-gg........gg=#",
    "#-g..------..g=#",
    "#-..-......=..=#",
    "#-.-..eeee..=.=#",
    "#-.-.eEEEEe.=.=#",
    "#-.-.eE##Ee.=.=#",
    "#-.-.eE##Ee.=.=#",
    "#-.-.eEEEEe.=.=#",
    "#-.-..eeee..=.=#",
    "#-..-......=..=#",
    "#-g..======..g=#",
    "#-gg........gg=#",
    "#o============o#",
    "################",
]
KEY["E"] = (240, 205, 120)
DARK = {"E": (104, 110, 112), "e": (78, 84, 87), "g": (50, 58, 54)}
lit = dict(KEY)
CRACKS = [(3, 2), (4, 3), (4, 4), (5, 5), (6, 5), (7, 6), (7, 7), (8, 8), (9, 8), (10, 9), (10, 10), (11, 11), (12, 12), (12, 13), (9, 7), (10, 6), (11, 5), (12, 4),
          (6, 9), (5, 10), (4, 11), (7, 10), (7, 11), (6, 12)]


def cracked(rows):
    """Broken in a raid: the dark one, split open."""
    out = [list(r) for r in rows]
    for x, y in CRACKS:
        out[y][x] = "#"
    return ["".join(r) for r in out]


for name, colours in {"base_alarm": lit, "base_alarm_off": {**lit, **DARK}, "base_alarm_broken": {**lit, **DARK}}.items():
    KEY.update(colours)
    broken = name.endswith("broken")
    draw(cracked(BELL) if broken else BELL, f"{name}_side")
    draw(cracked(BELL_TOP) if broken else BELL_TOP, f"{name}_top")
    (ROOT / f"models/item/{name}.json").write_text(json.dumps({
        "parent": "minecraft:block/cube_bottom_top",
        "textures": {"side": f"smp:block/{name}_side", "top": f"smp:block/{name}_top",
                     "bottom": "smp:block/base_block_bottom", "particle": f"smp:block/{name}_side"}}, indent=2) + "\n")
    (ROOT / f"items/{name}.json").write_text(json.dumps({"model": {"type": "minecraft:model", "model": f"smp:item/{name}"}}, indent=2) + "\n")
KEY.update(lit)

# the two items around a base: flat, read at 16 px in a slot
ITEM = {".": (0, 0, 0, 0), "#": (28, 33, 36, 255), "=": (45, 51, 56, 255), "-": (92, 102, 109, 255), "o": (154, 163, 168, 255),
        "g": (143, 209, 158, 255), "d": (79, 122, 82, 255), "e": (200, 162, 74, 255), "E": (240, 205, 120, 255), "r": (176, 58, 46, 255), "R": (122, 38, 32, 255)}
CHARGE = [                                                          # three sticks strapped together, a timer on them
    "............eE..",
    "..........##.E..",
    "...##.##.##.....",
    "..#rR#rR#rR#....",
    "..#rR#rR#rR#....",
    "..#rR#rR#rR#....",
    ".############...",
    ".#-########=#...",
    ".#-#eeEEee#=#...",
    ".#-#eEEEEe#=#...",
    ".#-########=#...",
    ".############...",
    "..#rR#rR#rR#....",
    "..#rR#rR#rR#....",
    "..#rR#rR#rR#....",
    "...##.##.##.....",
]
JAMMER = [                                                          # a little box with an antenna that sends rings
    "..g....gg....g..",
    ".g..g..EE..g..g.",
    ".g.g..g##g..g.g.",
    ".g..g..##..g..g.",
    "..g....##....g..",
    ".......##.......",
    ".......##.......",
    "....########....",
    "...#--------#...",
    "...#-gddddg=#...",
    "...#-dggggd=#...",
    "...#-gddddg=#...",
    "...#-=======#...",
    "...#o#e##e#o#...",
    "...##########...",
    "....##....##....",
]
ITEMS = ROOT / "textures/item"
ITEMS.mkdir(parents=True, exist_ok=True)
for name, rows in {"breach_charge": CHARGE, "signal_jammer": JAMMER}.items():
    assert len(rows) == 16 and all(len(r) == 16 for r in rows), name
    img = Image.new("RGBA", (16, 16))
    for y, row in enumerate(rows):
        for x, c in enumerate(row):
            img.putpixel((x, y), ITEM[c])
    img.save(ITEMS / f"{name}.png")
    (ROOT / f"models/item/{name}.json").write_text(json.dumps(
        {"parent": "minecraft:item/generated", "textures": {"layer0": f"smp:item/{name}"}}, indent=2) + "\n")
    (ROOT / f"items/{name}.json").write_text(json.dumps({"model": {"type": "minecraft:model", "model": f"smp:item/{name}"}}, indent=2) + "\n")
print("wrote", OUT, ITEMS)
