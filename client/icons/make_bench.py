"""The Gunsmith's Bench look (owner 2026-12-21: its own craftable block instead of the fletching table): a dark steel
worktop with a vise and a brand-green crosshair etched in it, over a walnut cabinet with steel corners and a tool drawer.
Original art (no TaCZ assets). smp-polish shows the model on an item display around the block, and on the item.
Run to regenerate the PNGs under assets/smp/textures/block/ and the model + item definition."""
import json
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).parent / "assets/smp"
OUT = ROOT / "textures/block"
GLOW = (143, 209, 158)       # brand glow #8fd19e

# '#' steel frame, 's' steel plate, 'b' bolt, 'v' vise jaw, 'g' etched glow, 'w' walnut, 'd' drawer, 'h' handle
TOP = [
    "################",
    "#b............b#",
    "#..ssssssssss..#",
    "#.s....gg....s.#",
    "#.s....gg....s.#",
    "#.s..........s.#",
    "#.sgg..gg..ggs.#",
    "#.sgg..gg..ggs.#",
    "#.s..........s.#",
    "#.s....gg....s.#",
    "#.s....gg....s.#",
    "#..ssssssssss..#",
    "#..vvvv..vvvv..#",
    "#..vvvv..vvvv..#",
    "#b............b#",
    "################",
]
SIDE = [
    "################",
    "#ssssssssssssss#",
    "################",
    "#wwwwwwwwwwwwww#",
    "#wddddddddddddw#",
    "#wd..........dw#",
    "#wd...hhhh...dw#",
    "#wd..........dw#",
    "#wddddddddddddw#",
    "#wwwwwwwwwwwwww#",
    "#wwwwwwgwwwwwww#",
    "#wwwwwgggwwwwww#",
    "#wwwwwwgwwwwwww#",
    "#wwwwwwwwwwwwww#",
    "#wwwwwwwwwwwwww#",
    "################",
]
BOTTOM = ["################"] + ["#" + "w" * 14 + "#"] * 14 + ["################"]


def px(c, x, y):
    n = (x * 73 + y * 151 + x * y * 7) % 13             # deterministic grain: reproducible builds
    if c == "#":
        v = 70 + n % 4 * 5
        return (v, v + 3, v + 8, 255)
    if c in "s.":
        v = 44 + n % 3 * 4
        return (v, v + 2, v + 5, 255)
    if c == "b":
        return (150, 156, 166, 255)
    if c == "v":
        v = 96 + n % 3 * 6
        return (v, v + 4, v + 10, 255)
    if c == "g":
        return GLOW + (255,)
    if c == "w":
        r = 92 + n % 5 * 4 - (8 if y % 4 == 0 else 0)  # walnut planks with seams
        return (r, int(r * 0.62), int(r * 0.4), 255)
    if c == "d":
        return (64, 40, 26, 255)
    if c == "h":
        return (168, 172, 180, 255)
    raise ValueError(c)


def draw(pattern, name):
    img = Image.new("RGBA", (16, 16))
    for y, row in enumerate(pattern):
        assert len(row) == 16, (name, y)
        for x, c in enumerate(row):
            img.putpixel((x, y), px(c, x, y))
    img.save(OUT / f"{name}.png")


OUT.mkdir(parents=True, exist_ok=True)
draw(TOP, "gun_bench_top")
draw(SIDE, "gun_bench_side")
draw(BOTTOM, "gun_bench_bottom")
(ROOT / "models/item").mkdir(parents=True, exist_ok=True)
(ROOT / "models/item/gun_bench.json").write_text(json.dumps({
    "parent": "minecraft:block/cube_bottom_top",
    "textures": {"top": "smp:block/gun_bench_top", "bottom": "smp:block/gun_bench_bottom", "side": "smp:block/gun_bench_side"},
}, indent=2) + "\n")
(ROOT / "items").mkdir(parents=True, exist_ok=True)
(ROOT / "items/gun_bench.json").write_text(json.dumps({"model": {"type": "minecraft:model", "model": "smp:item/gun_bench"}}, indent=2) + "\n")
print("wrote", OUT)
