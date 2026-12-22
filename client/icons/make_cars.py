"""Cars (docs/CARS-PLAN.md § Survival): the Car Workshop block and the car items' icons. Original art, drawn here
(never Immersive Vehicles art: the cars themselves come from the private pack, these are only our items).
Workshop: a steel worktop with a brand-green wrench etched in it, over a garage-door front with a hazard stripe.
Items: a generic little car per tier (grey, iron-gold trim, diamond-blue trim), the wreckage, and the parts: chassis,
engine, body, wheel, seat, tyre, repair kit. smp-polish shows the workshop's model on an item display around a polished
tuff block. Run to regenerate the PNGs, models and item definitions under assets/smp/."""
import json
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).parent / "assets/smp"
GLOW = (143, 209, 158)       # brand glow #8fd19e


def grain(x, y, m=13):
    return (x * 73 + y * 151 + x * y * 7) % m            # deterministic: reproducible builds


# ---------------------------------------------------------------- the workshop block
# '#' steel frame, 's' plate, 'b' bolt, 'g' glow, 'd' door slat, 'y' / 'k' hazard stripe, 'w' window
TOP = [
    "################",
    "#b............b#",
    "#.ssssssssssss.#",
    "#.s.........gs.#",
    "#.s........ggs.#",
    "#.s.......gg.s.#",
    "#.s......gg..s.#",
    "#.s.....gg...s.#",
    "#.s....gg....s.#",
    "#.s.ggg g....s.#".replace(" ", "."),
    "#.s.g.gg.....s.#",
    "#.s.ggg......s.#",
    "#.s..........s.#",
    "#.ssssssssssss.#",
    "#b............b#",
    "################",
]
SIDE = [
    "################",
    "#ssssssssssssss#",
    "################",
    "#dddddddddddddd#",
    "#..............#",
    "#dwwwddddddwwwd#",
    "#..............#",
    "#dddddddddddddd#",
    "#..............#",
    "#ddddddggdddddd#",
    "#..............#",
    "#dddddddddddddd#",
    "#..............#",
    "#ykykykykykykyk#",
    "#kykykykykykyky#",
    "################",
]
BOTTOM = ["################"] + ["#" + "s" * 14 + "#"] * 14 + ["################"]


def block_px(c, x, y):
    n = grain(x, y)
    if c == "#":
        v = 70 + n % 4 * 5
        return (v, v + 3, v + 8, 255)
    if c in "s.":
        v = 44 + n % 3 * 4
        return (v, v + 2, v + 5, 255)
    if c == "b":
        return (150, 156, 166, 255)
    if c == "g":
        return GLOW + (255,)
    if c == "d":
        v = 104 + n % 4 * 5
        return (v, v + 4, v + 9, 255)
    if c == "w":
        return (52, 70, 84, 255)
    if c == "y":
        return (214, 178, 54, 255)
    if c == "k":
        return (30, 30, 32, 255)
    raise ValueError(c)


# ---------------------------------------------------------------- items (16x16, transparent background)
CAR = [
    "................",
    "................",
    "................",
    "................",
    ".....######.....",
    "....#wwwwww#....",
    "...#ww#ww#ww#...",
    "..############..",
    ".#bbbbbbbbbbbb#.",
    ".#bLbbbbbbbbtb#.",
    ".#bbbbbbbbbbbb#.",
    ".##TT######TT##.",
    "..#ttt#..#ttt#..",
    "...#t#....#t#...",
    "................",
    "................",
]
WRECK = [
    "................",
    "................",
    "................",
    "................",
    "................",
    "......#####.....",
    "....##w.#ww#....",
    "...#########....",
    ".#bbbrbbbbbb##..",
    ".#brrbbbbbrbbb#.",
    ".#bbbbbrrbbbbb#.",
    ".##TT######TT##.",
    "..#ttt#...#tt#..",
    "...#t#.....#....",
    "................",
    "................",
]
CHASSIS = [
    "................",
    "................",
    "................",
    "................",
    "..##........##..",
    "..##........##..",
    "..############..",
    "..#bbbbbbbbbb#..",
    "..############..",
    "..##...##...##..",
    "..############..",
    "..#bbbbbbbbbb#..",
    "..############..",
    "..##........##..",
    "..##........##..",
    "................",
]
ENGINE = [
    "................",
    "................",
    "....##.##.##....",
    "...#bb#bb#bb#...",
    "..############..",
    "..#bbbbbbbbbb#..",
    ".##b########b##.",
    ".#bb#gggggg#bb#.",
    ".#bb########bb#.",
    ".##bbbbbbbbbb##.",
    "..#bbbbbbbbbb#..",
    "..############..",
    "...#t#....#t#...",
    "................",
    "................",
    "................",
]
BODY = [
    "................",
    "................",
    "................",
    "................",
    ".....######.....",
    "....#wwwwww#....",
    "...#ww#ww#ww#...",
    "..############..",
    ".#bbbbbbbbbbbb#.",
    ".#b#bbbbbb#bbb#.",
    ".#bbbbbbbbbbbb#.",
    ".###..####..###.",
    "................",
    "................",
    "................",
    "................",
]
WHEEL = [
    "................",
    "................",
    ".....######.....",
    "....#tttttt#....",
    "...#tt####tt#...",
    "..#tt#bbbb#tt#..",
    "..#t#bb##bb#t#..",
    "..#t#b#gg#b#t#..",
    "..#t#b#gg#b#t#..",
    "..#t#bb##bb#t#..",
    "..#tt#bbbb#tt#..",
    "...#tt####tt#...",
    "....#tttttt#....",
    ".....######.....",
    "................",
    "................",
]
TYRE = [
    "................",
    "................",
    ".....######.....",
    "....#tttttt#....",
    "...#tt####tt#...",
    "..#tt#....#tt#..",
    "..#t#......#t#..",
    "..#t#......#t#..",
    "..#t#......#t#..",
    "..#t#......#t#..",
    "..#tt#....#tt#..",
    "...#tt####tt#...",
    "....#tttttt#....",
    ".....######.....",
    "................",
    "................",
]
SEAT = [
    "................",
    "................",
    "......####......",
    ".....#llll#.....",
    ".....#llll#.....",
    ".....#llll#.....",
    ".....#llll#.....",
    ".....#llll#.....",
    ".....#llll####..",
    ".....#lllllll#..",
    ".....#lllllll#..",
    ".....#########..",
    "......#b..#b....",
    "......#b..#b....",
    "................",
    "................",
]
KIT = [
    "................",
    "................",
    "................",
    "......####......",
    "......#..#......",
    "..############..",
    "..#rrrrrrrrrr#..",
    "..#rrrrggrrrr#..",
    "..#rrrrggrrrr#..",
    "..#rrggggggrr#..",
    "..#rrggggggrr#..",
    "..#rrrrggrrrr#..",
    "..#rrrrggrrrr#..",
    "..############..",
    "................",
    "................",
]
TIER_TRIM = {1: (150, 156, 166), 2: (214, 178, 54), 3: (92, 219, 213)}


def item_px(c, x, y, trim=(150, 156, 166), paint=(118, 124, 132)):
    n = grain(x, y, 7)
    if c == ".":
        return (0, 0, 0, 0)
    if c == "#":
        return (24, 26, 30, 255)
    if c == "b":
        return tuple(min(255, v + n % 3 * 5) for v in paint) + (255,)
    if c == "w":
        return (120, 170, 196, 255)
    if c in "tT":
        v = 34 + n % 3 * 4 if c == "t" else 22
        return (v, v, v + 2, 255)
    if c == "L":
        return (250, 236, 170, 255)
    if c == "g":
        return GLOW + (255,)
    if c == "r":
        return (150 + n % 3 * 8, 52, 44, 255)
    if c == "l":
        v = 96 + n % 3 * 6
        return (v, int(v * 0.64), int(v * 0.42), 255)
    raise ValueError(c)


def draw(pattern, path, fn):
    img = Image.new("RGBA", (16, 16))
    for y, row in enumerate(pattern):
        assert len(row) == 16, (path, y, row)
        for x, c in enumerate(row):
            img.putpixel((x, y), fn(c, x, y))
    path.parent.mkdir(parents=True, exist_ok=True)
    img.save(path)


def item(name, model):
    (ROOT / "models/item").mkdir(parents=True, exist_ok=True)
    (ROOT / "models/item" / f"{name}.json").write_text(json.dumps(model, indent=2) + "\n")
    (ROOT / "items").mkdir(parents=True, exist_ok=True)
    (ROOT / "items" / f"{name}.json").write_text(json.dumps({"model": {"type": "minecraft:model", "model": f"smp:item/{name}"}}, indent=2) + "\n")


def flat(name, pattern, fn=item_px):
    draw(pattern, ROOT / "textures/item" / f"{name}.png", fn)
    item(name, {"parent": "minecraft:item/generated", "textures": {"layer0": f"smp:item/{name}"}})


blocks = ROOT / "textures/block"
draw(TOP, blocks / "car_workshop_top.png", block_px)
draw(SIDE, blocks / "car_workshop_side.png", block_px)
draw(BOTTOM, blocks / "car_workshop_bottom.png", block_px)
item("car_workshop", {"parent": "minecraft:block/cube_bottom_top",
                      "textures": {"top": "smp:block/car_workshop_top", "bottom": "smp:block/car_workshop_bottom", "side": "smp:block/car_workshop_side"}})
for tier, trim in TIER_TRIM.items():
    flat(f"car_t{tier}", [row.replace("t", "t") for row in CAR],
         lambda c, x, y, trim=trim: item_px("b", x, y, paint=trim) if c == "#" and 8 <= y <= 10 else item_px(c, x, y))
flat("car_wreckage", WRECK, lambda c, x, y: item_px(c, x, y, paint=(84, 76, 70)))
flat("car_chassis", CHASSIS)
flat("car_engine", ENGINE)
flat("car_body", BODY)
flat("car_wheel", WHEEL)
flat("car_tyre", TYRE)
flat("car_seat", SEAT)
flat("car_repair_kit", KIT)
print("wrote", ROOT)
