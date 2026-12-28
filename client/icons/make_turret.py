"""The base turret's look (docs/BASE-TURRETS.md): a steel foot with an ammo box, and a head with two barrels that turns on it. The head
is its own model because smp-polish turns it as its own item display; which head is shown says how the turret is (lamp + pose): watching,
aiming, shooting, empty, off, broken. Original art. Run to regenerate textures, models and item definitions;
`make_turret.py preview <file.png>` draws them from several sides without a client."""
import json
import math
import sys
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).parent / "assets/smp"
OUT = ROOT / "textures/block"


def noise(x, y):
    return (x * 73 + y * 151 + x * y * 7) % 7 - 3


def plate(base, edge=14, bolts=False, scratched=False):
    """A metal plate: lit at the top and left, dark at the bottom and right, a little grain."""
    img = Image.new("RGBA", (16, 16))
    for y in range(16):
        for x in range(16):
            v = noise(x, y) + (edge if x == 0 or y == 0 else -edge if x == 15 or y == 15 else 0)
            if bolts and (x in (2, 13)) and (y in (2, 13)):
                v = 55
            if scratched and ((x * 5 + y * 3) % 23 == 0 or abs(x - y) == 3 and x % 4):
                v = -34
            img.putpixel((x, y), tuple(max(0, min(255, c + v)) for c in base) + (255,))
    return img


def flat(c):
    return Image.new("RGBA", (16, 16), c + (255,))


def flash():
    """One muzzle flash seen from the side: white at the barrel (right), gone at the tip."""
    img = Image.new("RGBA", (16, 16), (0, 0, 0, 0))
    for y in range(16):
        for x in range(16):
            reach = x / 15                                             # 0 = tip, 1 = barrel
            wide = 1.2 + 6.2 * math.sin(reach * math.pi * 0.62) * (0.75 + 0.25 * ((x * 5) % 3))
            d = abs(y - 7.5) / wide
            if d < 1 and reach > 0.03:
                hot = (1 - d) * (0.35 + reach)
                img.putpixel((x, y), (255, int(170 + 85 * min(1, hot)), int(60 + 180 * min(1, hot * hot)), 255 if hot > 0.35 else 190))
    return img


def hatch():
    """The ammo box's front: brass rounds behind a slot."""
    img = plate((62, 70, 76))
    for y in range(5, 11):
        for x in range(3, 13):
            img.putpixel((x, y), (28, 33, 36, 255) if y in (5, 10) or x % 3 == 0 else (214, 176, 92, 255) if y > 6 else (240, 205, 120, 255))
    return img


TEX = {
    "steel": plate((74, 83, 90), bolts=True), "dark": plate((40, 46, 50), 9), "mid": plate((56, 64, 70), 10), "barrel": plate((30, 34, 38), 7),
    "stripe": plate((79, 122, 82), 12), "wreck": plate((46, 48, 50), 8, scratched=True), "hatch": hatch(), "flash": flash(),
    "lamp_on": flat((143, 209, 158)), "lamp_warn": flat((240, 176, 72)), "lamp_empty": flat((208, 66, 58)), "lamp_off": flat((34, 38, 40)),
}


# In a slot, a menu or the look-at box: drawn flat and light, because the model itself is dark steel and 16 pixels of it are a smudge.
ICON = """
................
.....gg.........
....oggo........
...osssso.......
..osmmmmsooooooo
..osbbmmskkkkkks
..osbbmmsooooooo
..osmmmmskkkkkks
..osssssoooooooo
...ooooo........
....ommo........
...osmmso.......
..ossmmsso......
.odsssssssdo....
.odmmmmmmmdo....
.ooooooooooo....
"""
INK = {"o": (36, 43, 48), "s": (190, 203, 210), "m": (122, 137, 146), "k": (156, 169, 177), "g": (143, 209, 158), "d": (99, 158, 108), "b": (240, 205, 120)}


def icon():
    img = Image.new("RGBA", (16, 16), (0, 0, 0, 0))
    for y, row in enumerate(ICON.split()):
        assert len(row) == 16, row
        for x, c in enumerate(row):
            if c != ".":
                img.putpixel((x, y), INK[c] + (255,))
    return img


def box(a, b, tex, glow=False, rot=None, only=None, faces=None):
    """One box; every face shows as much of its texture as it is big, so nothing is stretched."""
    w, h, d = (b[i] - a[i] for i in range(3))
    size = {"north": (w, h), "south": (w, h), "east": (d, h), "west": (d, h), "up": (w, d), "down": (w, d)}
    f = {}
    for k, (u, v) in size.items():
        if only and k not in only:
            continue
        t = (faces or {}).get(k, tex)
        f[k] = {"uv": [0, 0, 16, 16] if t in ("hatch", "flash") or max(u, v) > 16 else [0, 0, max(1, min(16, u)), max(1, min(16, v))], "texture": "#" + t}
        if t == "flash" and k == "east":
            f[k]["uv"] = [16, 0, 0, 16]                                 # (its bright end at the barrel from this side too)
    e = {"from": list(a), "to": list(b), "faces": f}
    if glow:
        e["shade"] = False
        e["light_emission"] = 15
    if rot:
        e["rotation"] = rot
    return e


FOOT = [
    box((1, 0, 1), (15, 2, 15), "steel"),
    box((2.5, 2, 2.5), (13.5, 3, 13.5), "dark"),
    box((5, 3, 5), (11, 6, 11), "mid"),
    box((1.5, 2, 1.5), (3.5, 4.5, 3.5), "stripe"), box((12.5, 2, 1.5), (14.5, 4.5, 3.5), "stripe"),
    box((1.5, 2, 12.5), (3.5, 4.5, 14.5), "stripe"), box((12.5, 2, 12.5), (14.5, 4.5, 14.5), "stripe"),
    box((4, 6, 4), (12, 7, 12), "dark"),
    box((6.25, 7, 6.25), (9.75, 9, 9.75), "barrel"),                    # what the head turns on
]


def head(lamp, body="steel", back=0.0, fire=False, broken=False):
    """Around (8, 8, 8), where it turns; it looks north (an item display shows north to where it looks). {back}: how far the barrels recoil."""
    glow = not broken and lamp != "lamp_off"
    e = [
        box((5, 5.5, 4.5), (11, 10.5, 12), body),                       # the body
        box((5.5, 6, 3), (10.5, 9.5, 4.5), "dark"),                     # its face
        box((6, 10.5, 6), (10, 11.25, 11), "dark"),                     # the lid
        box((3.25, 4.75, 5.5), (5, 9.5, 10.5), "mid", faces={"west": "hatch"}), box((11, 4.75, 5.5), (12.75, 9.5, 10.5), "mid", faces={"east": "hatch"}),
        box((6.5, 6.5, 12), (9.5, 9.5, 13), "stripe"),
        box((7, 11.25, 7), (9, 12.5, 9), lamp, glow=glow),
        box((7.25, 7.25, 2.75), (8.75, 8.75, 3), lamp, glow=glow),
    ]
    for i, x in enumerate((5.75, 8.75)):
        shot_off = broken and i == 1
        tip = 0.5 if shot_off else -3 + back
        e.append(box((x, 7, tip), (x + 1.5, 8.5, 3 + back), "barrel"))
        if not shot_off:
            e.append(box((x - 0.25, 6.75, tip + 0.25), (x + 1.75, 8.75, tip + 1.75), "dark"))
        if fire:
            c = x + 0.75
            for angle in (45, -45):
                e.append(box((c, 5.25, -10), (c, 10.25, tip + 0.5), "flash", glow=True, only=("east", "west"), rot={"origin": [c, 7.75, -3], "axis": "z", "angle": angle}))
    if broken:
        e.append(box((6, 10, 5), (7.5, 11.8, 6.5), "wreck", rot={"origin": [7, 10.5, 6], "axis": "z", "angle": 22.5}))
    return e


HEADS = {
    "turret_head": head("lamp_on"), "turret_head_warn": head("lamp_warn"), "turret_head_fire": head("lamp_warn", back=1.25, fire=True),
    "turret_head_empty": head("lamp_empty"), "turret_head_off": head("lamp_off"), "turret_head_broken": head("lamp_off", body="wreck", broken=True),
}


def raised(elements, up):
    """The head on its foot."""
    out = json.loads(json.dumps(elements))
    for e in out:
        for k in ("from", "to"):
            e[k][1] += up
        if "rotation" in e:
            e["rotation"]["origin"][1] += up
    return out


MODELS = {"turret_foot": FOOT, **HEADS, "base_turret": FOOT + raised(HEADS["turret_head"], 2.5)}


def write():
    OUT.mkdir(parents=True, exist_ok=True)
    for name, img in TEX.items():
        img.save(OUT / f"turret_{name}.png")
    (ROOT / "textures/item").mkdir(parents=True, exist_ok=True)
    icon().save(ROOT / "textures/item/turret_icon.png")
    (ROOT / "models/item/turret_icon.json").write_text(json.dumps({"parent": "minecraft:item/generated", "textures": {"layer0": "smp:item/turret_icon"}}, indent=1) + "\n")
    for name, elements in MODELS.items():
        used = sorted({f["texture"][1:] for e in elements for f in e["faces"].values()})
        m = {"textures": {**{t: f"smp:block/turret_{t}" for t in used}, "particle": "smp:block/turret_steel"}, "elements": elements}
        if name == "base_turret":
            m = {"parent": "minecraft:block/block", **m}
        (ROOT / f"models/item/{name}.json").write_text(json.dumps(m, indent=1) + "\n")
        (ROOT / f"items/{name}.json").write_text(json.dumps({"model": {
            "type": "minecraft:select", "property": "minecraft:display_context",
            "cases": [{"when": "gui", "model": {"type": "minecraft:model", "model": "smp:item/turret_icon"}}],
            "fallback": {"type": "minecraft:model", "model": f"smp:item/{name}"}}}, indent=2) + "\n")


# ---------------------------------------------------------------- a look without a client
CORNERS = {  # top left, top right, bottom left of each side: which end of the box on each axis
    "north": ((1, 1, 0), (0, 1, 0), (1, 0, 0)), "south": ((0, 1, 1), (1, 1, 1), (0, 0, 1)), "west": ((0, 1, 0), (0, 1, 1), (0, 0, 0)),
    "east": ((1, 1, 1), (1, 1, 0), (1, 0, 1)), "up": ((0, 1, 0), (1, 1, 0), (0, 1, 1)), "down": ((0, 0, 1), (1, 0, 1), (0, 0, 0))}
LIGHT = {"up": 1, "down": 0.5, "north": 0.8, "south": 0.8, "east": 0.6, "west": 0.6}


def draw(elements, yaw, pitch, size=300, zoom=11.5):
    """yaw 180 = from the front (north), pitch = from how far above."""
    import numpy as np
    img, deep = np.zeros((size, size, 3)) + (118, 158, 196), np.full((size, size), -1e9)
    cy, sy = math.cos(math.radians(yaw)), math.sin(math.radians(yaw))
    cp, sp = math.cos(math.radians(pitch)), math.sin(math.radians(pitch))

    def view(p):
        x, y, z = p[0] - 8, p[1] - 8, p[2] - 8
        x, z = x * cy + z * sy, -x * sy + z * cy
        return np.array((size / 2 + x * zoom, size / 2 - (y * cp - z * sp) * zoom, y * sp + z * cp))
    for e in elements:
        for side, f in e["faces"].items():
            pts = []
            for c in CORNERS[side]:
                p = [e["to"][i] if c[i] else e["from"][i] for i in range(3)]
                if "rotation" in e:
                    a, o = math.radians(e["rotation"]["angle"]), e["rotation"]["origin"]
                    dx, dy = p[0] - o[0], p[1] - o[1]
                    p[0], p[1] = o[0] + dx * math.cos(a) - dy * math.sin(a), o[1] + dx * math.sin(a) + dy * math.cos(a)
                pts.append(view(p))
            tl, right, down = pts[0], pts[1] - pts[0], pts[2] - pts[0]
            det = right[0] * down[1] - right[1] * down[0]
            if det <= 1e-6:                                            # (seen from behind; a flash has both sides)
                continue
            tex = np.asarray(TEX[f["texture"][1:]], dtype=float)
            q = np.array([tl, pts[1], pts[2], pts[1] + down])
            x0, x1 = int(max(0, q[:, 0].min())), int(min(size - 1, q[:, 0].max() + 1))
            y0, y1 = int(max(0, q[:, 1].min())), int(min(size - 1, q[:, 1].max() + 1))
            ys, xs = np.mgrid[y0:y1 + 1, x0:x1 + 1]
            px, py = xs + 0.5 - tl[0], ys + 0.5 - tl[1]
            s, t = (px * down[1] - py * down[0]) / det, (right[0] * py - right[1] * px) / det
            u0, v0, u1, v1 = f["uv"]
            c = tex[np.clip(v0 + t * (v1 - v0), 0, 15).astype(int), np.clip(u0 + s * (u1 - u0), 0, 15).astype(int)]
            z = tl[2] + s * right[2] + t * down[2]
            on = (s >= 0) & (s < 1) & (t >= 0) & (t < 1) & (c[..., 3] > 127) & (z > deep[y0:y1 + 1, x0:x1 + 1])
            deep[y0:y1 + 1, x0:x1 + 1][on] = z[on]
            img[y0:y1 + 1, x0:x1 + 1][on] = c[on][:, :3] * (1 if e.get("light_emission") else LIGHT[side])
    return Image.fromarray(img.clip(0, 255).astype("uint8"))


if __name__ == "__main__":
    write()
    if len(sys.argv) > 2:
        whole = {k: FOOT + raised(v, 2.56) for k, v in HEADS.items()}
        shots = [(whole["turret_head"], y, p) for y, p in ((205, 25), (180, 0), (90, 0), (0, 15), (150, 70), (215, -25))] \
            + [(whole[f"turret_head{s}"], 215, 22) for s in ("", "_warn", "_fire", "_empty", "_off", "_broken")]
        sheet = Image.new("RGB", (300 * 6, 600))
        for i, (m, y, p) in enumerate(shots):
            sheet.paste(draw(m, y, p), (300 * (i % 6), 300 * (i // 6)))
        sheet.save(sys.argv[2])
