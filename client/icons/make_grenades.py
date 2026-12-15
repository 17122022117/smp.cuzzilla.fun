"""Grenade items (smp-polish Grenades): frag, flash and smoke, small 3D models (cuboids) so a thrown one reads as a
grenade rolling on the ground and the inventory shows a little 3D icon. Ours (no third-party art).
Run to regenerate assets/smp/textures/item/grenade_*.png and assets/smp/{models/item,items}/grenade_*.json.

Each texture is one 16x16 palette: rows 0-3 body, 4-7 metal (fuse, spoon), 8-11 accent (band / label), 12-15 the pin.
"""
import json
from pathlib import Path

from PIL import Image

HERE = Path(__file__).parent
TEX = HERE / "assets/smp/textures/item"
MODELS = HERE / "assets/smp/models/item"
ITEMS = HERE / "assets/smp/items"

METAL = (128, 132, 136)
PIN = (196, 168, 84)
KINDS = {
    #         body             accent          shape
    "frag":  ((74, 88, 52),   (52, 62, 36),   "frag"),
    "flash": ((178, 182, 186), (236, 236, 228), "can"),
    "smoke": ((70, 74, 78),   (170, 60, 52),  "can"),
}
BODY, MET, ACC, PINR = 0, 4, 8, 12          # palette rows


def shade(c, n):
    return tuple(max(0, min(255, v + n)) for v in c) + (255,)


def texture(body, accent, frag):
    img = Image.new("RGBA", (16, 16))
    for y in range(16):
        for x in range(16):
            n = ((x * 7 + y * 13 + x * y) % 5) * 3 - 6
            if y < 4:
                c = body
                if frag and (x % 4 == 0 or y % 4 == 0):
                    n -= 22                                  # the frag body's grooves
            elif y < 8:
                c = METAL
                n += 10 if y == 4 else 0
            elif y < 12:
                c = accent
            else:
                c = PIN
                n += 20 if (x + y) % 3 == 0 else 0
            img.putpixel((x, y), shade(c, n))
    return img


def box(frm, to, row):
    """A cuboid whose every face samples a 4-pixel band of the palette."""
    uv = [0, row, 16, row + 4]
    return {"from": frm, "to": to, "faces": {f: {"uv": uv, "texture": "#t"} for f in ("north", "south", "east", "west", "up", "down")}}


def elements(shape):
    if shape == "frag":
        return [
            box([5, 1, 5], [11, 8, 11], BODY),                 # body
            box([5.5, 0.5, 5.5], [10.5, 8.5, 10.5], BODY),     # rounded edges
            box([6.5, 8, 6.5], [9.5, 10, 9.5], MET),           # fuse
            box([10.5, 4, 7.25], [11.5, 10, 8.75], MET),       # spoon down the side
            box([9.5, 9.5, 7.25], [11.5, 10.5, 8.75], MET),
            box([5, 9, 7.5], [6.5, 10.5, 8.5], PINR),          # the pin's ring
        ]
    return [                                                   # a can: flash / smoke
        box([5.5, 0, 5.5], [10.5, 10, 10.5], BODY),
        box([5.25, 4, 5.25], [10.75, 6.5, 10.75], ACC),        # band / label
        box([6.5, 10, 6.5], [9.5, 11.5, 9.5], MET),            # fuse
        box([10.25, 3, 7.25], [11.25, 11.5, 8.75], MET),       # spoon
        box([5, 10.5, 7.5], [6.5, 12, 8.5], PINR),
    ]


DISPLAY = {
    "gui": {"rotation": [25, -40, 0], "translation": [0, 1, 0], "scale": [1.45, 1.45, 1.45]},
    "fixed": {"rotation": [0, 0, 0], "translation": [0, 0, 0], "scale": [1.2, 1.2, 1.2]},
    "thirdperson_righthand": {"rotation": [0, 0, 0], "translation": [0, 2, 1], "scale": [0.75, 0.75, 0.75]},
    "thirdperson_lefthand": {"rotation": [0, 0, 0], "translation": [0, 2, 1], "scale": [0.75, 0.75, 0.75]},
    "firstperson_righthand": {"rotation": [0, -20, 0], "translation": [1, 3, 0], "scale": [0.85, 0.85, 0.85]},
    "firstperson_lefthand": {"rotation": [0, -20, 0], "translation": [1, 3, 0], "scale": [0.85, 0.85, 0.85]},
}


# On the ground every kind stands ~0.6 block tall (a dropped vanilla item is ~0.5 wide): big enough to spot with the
# server's blinking marker light (Grenades.java), not a block-sized can. Frag is 10 px tall, the cans 12 px.
GROUND_HEIGHT = 0.6


def ground(shape):
    s = round(GROUND_HEIGHT * 16 / (10 if shape == "frag" else 12), 2)
    return {"rotation": [0, 0, 0], "translation": [0, 2, 0], "scale": [s, s, s]}


def main():
    for name, (body, accent, shape) in KINDS.items():
        texture(body, accent, shape == "frag").save(TEX / f"grenade_{name}.png")
        model = {"textures": {"t": f"smp:item/grenade_{name}", "particle": f"smp:item/grenade_{name}"},
                 "elements": elements(shape), "display": {**DISPLAY, "ground": ground(shape)}}
        (MODELS / f"grenade_{name}.json").write_text(json.dumps(model, indent=1) + "\n")
        (ITEMS / f"grenade_{name}.json").write_text(json.dumps(
            {"model": {"type": "minecraft:model", "model": f"smp:item/grenade_{name}"}}, indent=2) + "\n")
    print("grenades:", ", ".join(KINDS))


if __name__ == "__main__":
    main()
