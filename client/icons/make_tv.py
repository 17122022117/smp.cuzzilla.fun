"""TVs and what they are made of: item icons, plastic blocks in 16 colours, the TV's case, the cable on the floor.
The blocks are vanilla ones in states the game itself never makes (smp-polish TvItems, Tvs), so three vanilla blockstate
files are written again here with those states added: iron trapdoor (open without power = a piece of TV case), tripwire
(disarmed = cable), mushroom stem (top yes, bottom no; its four sides count the colour). Every other state keeps
vanilla's look. The picture, frame and lamp are drawn by the client (SmpTv). Run to regenerate:
make_tv.py <folder with vanilla's assets/minecraft>."""
import json
import sys
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).parent / "assets/smp"
MC = Path(__file__).parent / "assets/minecraft/blockstates"
VANILLA = Path(sys.argv[1]) / "blockstates"
KEY = {
    "K": (12, 14, 16), "#": (28, 33, 36), "=": (45, 51, 56), ".": (62, 70, 76), "-": (92, 102, 109), "o": (154, 163, 168),
    "W": (242, 242, 242), "w": (214, 219, 222), "s": (176, 184, 189), "d": (128, 137, 143),
    "g": (143, 209, 158), "D": (79, 122, 82), "t": (24, 42, 32), "e": (200, 162, 74), "R": (176, 48, 42), "r": (120, 30, 28),
}
ICONS = {
    "tv": """
................
................
................
#==============#
=KKKKKKKKKKKKKK=
=KttttttttttttK=
=KtttggtttttttK=
=KtttggggtttttK=
=KtttggggggtttK=
=KtttggggtttttK=
=KtttggtttttttK=
=KttttttttttttK=
=KKKKKKKKKKKKKK=
#======ee======#
...##......##...
................""",
    "tv_raw": """
................
................
................
......ww........
.....wWWs.......
.....sWsd.ww....
......dd.wWWs...
...ww....sWsd...
..wWWs....dd....
..sWWsdww.......
...sddwWWs.ww...
.......sWsdWWs..
.........dsWsd..
...........dd...
................
................""",
    "tv_plastic": """
................
................
.........wwwww..
.......wwWWWWs..
.....wwWWWWWWs..
...wwWWWWWWWWs..
..wWWWWWWWWWsd..
..wWWWWWWWWWsd..
..wWWWWWWWssd...
..wWWWWWssdd....
..wWWWssdd......
..wWssdd........
..ssdd..........
................
................
................""",
    "tv_panel": """
................
.==============.
.=KKKKKKKKKKKK=.
.=KtttttttttgK=.
.=KttttttttgtK=.
.=KtttttttgttK=.
.=KttttttttttK=.
.=KtgttttttttK=.
.=KgtttttttttK=.
.=KttttttttttK=.
.=KKKKKKKKKKKK=.
.==============.
....ee.ee.ee....
....ee.ee.ee....
................
................""",
    "tv_cable": """
................
....========....
..==########==..
.=##==....==##=.
.=#=.======.=#=.
.=#=########=#=.
.=##==....==##=.
..==########==..
.=##==....==##=.
.=#=.======.=#=.
.=#=########=#=.
.=##==....==##=.
..==########==##
....========.=#=
............=RR=
.............oo.""",
}
DYES = {
    "white": (232, 236, 237), "orange": (224, 122, 40), "magenta": (190, 78, 180), "light_blue": (96, 176, 218), "yellow": (240, 198, 62),
    "lime": (128, 196, 52), "pink": (236, 150, 178), "gray": (74, 80, 85), "light_gray": (154, 159, 158), "cyan": (34, 142, 150),
    "purple": (124, 58, 168), "blue": (58, 72, 164), "brown": (118, 78, 48), "green": (86, 114, 40), "red": (170, 46, 42), "black": (26, 28, 32),
}
SIDES = ["north", "east", "south", "west"]


def write(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, indent=1) + "\n")


def item(name, model):
    write(ROOT / f"items/{name}.json", {"model": {"type": "minecraft:model", "model": model}})


def save(img, kind, name):
    p = ROOT / f"textures/{kind}/{name}.png"
    p.parent.mkdir(parents=True, exist_ok=True)
    img.save(p)


for name, art in ICONS.items():
    rows = art.strip("\n").split("\n")
    assert len(rows) == 16 and all(len(r) == 16 for r in rows), (name, [len(r) for r in rows])
    img = Image.new("RGBA", (16, 16))
    for y, row in enumerate(rows):
        for x, c in enumerate(row):
            if c != ".":
                img.putpixel((x, y), KEY[c] + (255,))
    save(img, "item", name)
    write(ROOT / f"models/item/{name}.json", {"parent": "minecraft:item/generated", "textures": {"layer0": f"smp:item/{name}"}})
    item(name, f"smp:item/{name}")

# plastic: one moulded panel per block, lit from the top left, its corner pins showing
for name, base in DYES.items():
    img = Image.new("RGBA", (16, 16))
    for y in range(16):
        for x in range(16):
            k = 1.0 + (7.5 - y) * 0.006
            if x == 0 or y == 0:
                k = 1.13
            if x == 15 or y == 15:
                k = 0.80
            if (x, y) in ((0, 15), (15, 0)):
                k = 0.95
            if x in (2, 13) and y in (2, 13):
                k = 0.86
            lift = 8 if k > 1.05 else 0                                      # (black needs its edge too)
            img.putpixel((x, y), tuple(max(0, min(255, round(v * k + lift))) for v in base) + (255,))
    save(img, "block", f"tv_plastic_{name}")
    write(ROOT / f"models/block/tv_plastic_{name}.json", {"parent": "minecraft:block/cube_all", "textures": {"all": f"smp:block/tv_plastic_{name}"}})
    item(f"tv_block_{name}", f"smp:block/tv_plastic_{name}")

# the case: plain and dark in front (the client draws the picture and frame there), vents at the back
front, back = Image.new("RGBA", (16, 16), (16, 18, 20, 255)), Image.new("RGBA", (16, 16), KEY["#"] + (255,))
for y in range(3, 13, 2):
    for x in range(2, 14):
        back.putpixel((x, y), KEY["K"] + (255,))
        back.putpixel((x, y + 1), KEY["="] + (255,))
save(front, "block", "tv_case")
save(back, "block", "tv_back")
write(ROOT / "models/block/tv_case.json", {
    "textures": {"front": "smp:block/tv_case", "back": "smp:block/tv_back", "particle": "smp:block/tv_back"},
    "elements": [{"from": [0, 0, 13], "to": [16, 16, 16], "faces": {
        "north": {"texture": "#front"}, "south": {"texture": "#back", "cullface": "south"},
        "up": {"texture": "#front", "uv": [0, 0, 16, 3]}, "down": {"texture": "#front", "uv": [0, 0, 16, 3]},
        "east": {"texture": "#front", "uv": [0, 0, 3, 16]}, "west": {"texture": "#front", "uv": [0, 0, 3, 16]}}}]})

# the cable: a flat dark lead with a red stripe (it carries redstone), a small box where it bends or ends
cable = Image.new("RGBA", (16, 16), KEY["#"] + (255,))
for y in range(16):
    cable.putpixel((7, y), KEY["R"] + (255,))
    cable.putpixel((8, y), KEY["r" if y % 4 < 2 else "R"] + (255,))
    cable.putpixel((6, y), KEY["="] + (255,))
save(cable, "block", "tv_cable")
tex = {"cable": "smp:block/tv_cable", "particle": "smp:block/tv_cable"}
write(ROOT / "models/block/tv_cable_middle.json", {"textures": tex, "elements": [{"from": [6, 0, 6], "to": [10, 2, 10], "faces": {
    f: {"texture": "#cable", "uv": [1, 1, 5, 3 if f not in ("up", "down") else 5]} for f in ("up", "north", "south", "east", "west")}}]})
write(ROOT / "models/block/tv_cable_arm.json", {"textures": tex, "elements": [{"from": [6.5, 0, 0], "to": [9.5, 1.5, 6], "faces": {
    "up": {"texture": "#cable", "uv": [6, 0, 9, 6]}, "north": {"texture": "#cable", "uv": [6, 0, 9, 1.5], "cullface": "north"},
    "east": {"texture": "#cable", "uv": [1, 0, 7, 1.5]}, "west": {"texture": "#cable", "uv": [1, 0, 7, 1.5]}}}]})


def vanilla(name):
    return json.loads((VANILLA / f"{name}.json").read_text())


door = {}
for key, v in vanilla("iron_trapdoor")["variants"].items():
    if "open=true" in key:
        side = key.split("facing=")[1].split(",")[0]
        door[key + ",powered=true"] = v
        door[key + ",powered=false"] = {"model": "smp:block/tv_case", **({"y": SIDES.index(side) * 90} if side != "north" else {})}
    else:
        door[key] = v
write(MC / "iron_trapdoor.json", {"variants": door})

wire = [{"apply": v, "when": {**dict(p.split("=") for p in key.split(",")), "disarmed": "false"}} for key, v in vanilla("tripwire")["variants"].items()]
wire.append({"apply": {"model": "smp:block/tv_cable_middle"}, "when": {"disarmed": "true"}})
for i, side in enumerate(SIDES):
    wire.append({"apply": {"model": "smp:block/tv_cable_arm", **({"y": i * 90} if i else {})}, "when": {"disarmed": "true", side: "true"}})
write(MC / "tripwire.json", {"multipart": wire})

stem = [{"apply": e["apply"], "when": {"AND": [e["when"], {"OR": [{"up": "false"}, {"down": "true"}]}]}} for e in vanilla("mushroom_stem")["multipart"]]
for n, name in enumerate(DYES):                                              # (the order of the dyes is the server's DyeColor)
    stem.append({"apply": {"model": f"smp:block/tv_plastic_{name}"},
                 "when": {"up": "true", "down": "false", **{s: str(bool(n >> i & 1)).lower() for i, s in enumerate(SIDES)}}})
write(MC / "mushroom_stem.json", {"multipart": stem})
print("wrote", ROOT)
