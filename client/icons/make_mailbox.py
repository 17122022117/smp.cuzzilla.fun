"""The mailbox's look (owner 2026-12-21): a brand-green post box with a letter slot and an envelope on the front, and
a red flag on the sides that is down (no new mail) or up (mail the owner hasn't opened yet). smp-polish shows the model
on an item display around a smooth stone block, and on the item. Run to regenerate the PNGs under
assets/smp/textures/block/ and the models + item definitions."""
import json
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).parent / "assets/smp"
OUT = ROOT / "textures/block"

BODY = (79, 122, 82)          # brand doom #4f7a52
LIGHT = (104, 150, 108)
DARK = (52, 84, 56)
EDGE = (36, 58, 39)
GLOW = (143, 209, 158)        # brand glow
PAPER = (233, 236, 239)       # brand text
INK = (96, 106, 112)          # envelope lines (darker than brand iron, to read at 16 px)
SLOT = (18, 24, 20)
FLAG = (192, 80, 77)          # brand blood
FLAG_DARK = (140, 56, 54)
POLE = (154, 163, 168)
RIVET = (143, 209, 158)

KEY = {"#": EDGE, ".": BODY, "-": LIGHT, "=": DARK, "s": SLOT, "p": PAPER, "i": INK, "f": FLAG, "F": FLAG_DARK,
       "|": POLE, "o": RIVET, "g": GLOW}

FRONT = [
    "################",
    "#o------------o#",
    "#-............=#",
    "#-.ssssssssss.=#",
    "#-.ssssssssss.=#",
    "#-............=#",
    "#-............=#",
    "#-..iiiiiiii..=#",
    "#-..iippppii..=#",
    "#-..ipippipi..=#",
    "#-..ippiippi..=#",
    "#-..ippppppi..=#",
    "#-..iiiiiiii..=#",
    "#-............=#",
    "#o============o#",
    "################",
]
SIDE_DOWN = [
    "################",
    "#--------------#",
    "#..............#",
    "#==============#",
    "#..............#",
    "#..............#",
    "#==============#",
    "#..............#",
    "#.||||||||ffff.#",
    "#.||||||||fFFf.#",
    "#==========ff==#",
    "#..............#",
    "#..............#",
    "#==============#",
    "#..............#",
    "################",
]
SIDE_UP = [
    "################",
    "#--------ffff--#",
    "#........fFFf..#",
    "#========ffff==#",
    "#........|.....#",
    "#........|.....#",
    "#========|=====#",
    "#........|.....#",
    "#........|.....#",
    "#........|.....#",
    "#========|=====#",
    "#........|.....#",
    "#..............#",
    "#==============#",
    "#..............#",
    "################",
]
TOP = [
    "################",
    "#==============#",
    "#=------------=#",
    "#=-..........-=#",
    "#=-.--------.-=#",
    "#=-.-gggggg-.-=#",
    "#=-.-g----g-.-=#",
    "#=-.-g-gg-g-.-=#",
    "#=-.-g-gg-g-.-=#",
    "#=-.-g----g-.-=#",
    "#=-.-gggggg-.-=#",
    "#=-.--------.-=#",
    "#=-..........-=#",
    "#=------------=#",
    "#==============#",
    "################",
]
BOTTOM = ["#" * 16] + ["#" + "=" * 14 + "#"] * 14 + ["#" * 16]


def draw(pattern, name):
    img = Image.new("RGBA", (16, 16))
    for y, row in enumerate(pattern):
        assert len(row) == 16, (name, y, row)
        for x, c in enumerate(row):
            base = KEY[c]
            n = (x * 37 + y * 91) % 7 - 3 if c in ".=" else 0     # faint deterministic grain on the metal
            img.putpixel((x, y), tuple(max(0, min(255, v + n)) for v in base) + (255,))
    img.save(OUT / f"{name}.png")


OUT.mkdir(parents=True, exist_ok=True)
draw(FRONT, "mailbox_front")
draw(SIDE_DOWN, "mailbox_side")
draw(SIDE_UP, "mailbox_side_full")
draw(TOP, "mailbox_top")
draw(BOTTOM, "mailbox_bottom")
for name, side in (("mailbox", "mailbox_side"), ("mailbox_full", "mailbox_side_full")):
    (ROOT / "models/item" / f"{name}.json").write_text(json.dumps({
        "parent": "minecraft:block/orientable_with_bottom",
        "textures": {"front": "smp:block/mailbox_front", "side": f"smp:block/{side}", "top": "smp:block/mailbox_top",
                     "bottom": "smp:block/mailbox_bottom", "particle": f"smp:block/{side}"}}, indent=2) + "\n")
    (ROOT / "items" / f"{name}.json").write_text(json.dumps(
        {"model": {"type": "minecraft:model", "model": f"smp:item/{name}"}}, indent=2) + "\n")
print("wrote", OUT)
