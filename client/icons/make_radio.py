"""The hand radio (owner 2026-12-21, smp-polish Radios): a small 3D walkie-talkie, dark plastic body with a speaker
grille, a green channel display, a brand-glow LED, a knob and an aerial. Run to regenerate its texture + models."""
import json
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).parent / "assets/smp"
BODY, EDGE, GRILLE, AERIAL = (46, 50, 54), (28, 31, 34), (20, 22, 24), (16, 17, 18)
LCD, LCD_DIM, GLOW, KNOB = (143, 209, 158), (52, 84, 62), (143, 209, 158), (120, 124, 128)


def speck(x, y, base, spread=8):
    n = (x * 73 + y * 151 + x * y * 7) % 17
    d = n % 5 * spread // 5 - spread // 2
    return tuple(max(0, min(255, c + d)) for c in base) + (255,)


def texture():
    im = Image.new("RGBA", (16, 16), (0, 0, 0, 0))
    px = im.putpixel
    # front (0,0)-(6,10): display on top, grille below, push-to-talk bar at the bottom
    for y in range(10):
        for x in range(6):
            c = speck(x, y, BODY)
            if x in (0, 5) or y in (0, 9):
                c = EDGE + (255,)
            elif 1 <= y <= 2:                                   # channel display: lit digits on a dim screen
                c = (LCD if (x, y) in ((2, 1), (3, 1), (2, 2), (4, 2)) else LCD_DIM) + (255,)
            elif 4 <= y <= 7 and y % 2 == 0:                    # speaker slots
                c = GRILLE + (255,)
            px((x, y), c)
    # back (6,0)-(12,10): plain, a belt clip in the middle
    for y in range(10):
        for x in range(6, 12):
            c = speck(x, y, BODY, 6)
            if x in (6, 11) or y in (0, 9):
                c = EDGE + (255,)
            elif x in (8, 9) and 2 <= y <= 7:
                c = speck(x, y, (66, 70, 74), 4)
            px((x, y), c)
    # sides (12,0)-(15,10): ribbed grip, the talk button on one side
    for y in range(10):
        for x in range(12, 15):
            c = speck(x, y, BODY, 6) if y % 3 else EDGE + (255,)
            if x == 13 and 3 <= y <= 5:
                c = (70, 74, 78, 255)
            px((x, y), c)
    # top/bottom (0,10)-(6,13)
    for y in range(10, 13):
        for x in range(6):
            px((x, y), EDGE + (255,) if x in (0, 5) else speck(x, y, BODY, 6))
    for y in range(10, 16):                                     # aerial (13,10)-(14,16), rubber tip at the top
        px((13, y), (AERIAL if y > 10 else (40, 42, 44)) + (255,))
    px((14, 10), GLOW + (255,))                                 # LED
    for y in range(10, 12):                                     # knob (15,10)-(16,12)
        px((15, y), speck(15, y, KNOB, 6))
    tex = ROOT / "textures/item"
    tex.mkdir(parents=True, exist_ok=True)
    im.save(tex / "radio.png")


def face(u0, v0, u1, v1, rot=0):
    f = {"uv": [u0, v0, u1, v1], "texture": "#t"}
    if rot:
        f["rotation"] = rot
    return f


def models():
    body_faces = {"north": face(0, 0, 6, 10), "south": face(6, 0, 12, 10), "east": face(12, 0, 15, 10),
                  "west": face(12, 0, 15, 10), "up": face(0, 10, 6, 13), "down": face(0, 10, 6, 13)}
    elements = [
        {"name": "body", "from": [5, 0, 6.5], "to": [11, 10, 9.5], "faces": body_faces},
        {"name": "aerial", "from": [9.25, 10, 7.5], "to": [10.25, 16, 8.5],
         "faces": {d: face(13, 10, 14, 16) for d in ("north", "south", "east", "west")} | {"up": face(13, 10, 14, 11), "down": face(13, 15, 14, 16)}},
        {"name": "knob", "from": [6, 10, 7.25], "to": [7.5, 11.5, 8.75],
         "faces": {d: face(15, 10, 16, 12) for d in ("north", "south", "east", "west", "up")}},
        {"name": "led", "from": [7.75, 10, 7.75], "to": [8.5, 10.5, 8.25],
         "faces": {d: face(14, 10, 15, 11) for d in ("north", "south", "east", "west", "up")}},
    ]
    model = {
        "textures": {"t": "smp:item/radio", "particle": "smp:item/radio"},
        "elements": elements,
        "gui_light": "front",
        "display": {
            "gui": {"rotation": [15, -150, 0], "translation": [0, 0, 0], "scale": [0.95, 0.95, 0.95]},
            "ground": {"translation": [0, 2, 0], "scale": [0.5, 0.5, 0.5]},
            "fixed": {"rotation": [0, 0, 0], "scale": [0.9, 0.9, 0.9]},
            "head": {"translation": [0, 13, 7], "scale": [1, 1, 1]},
            # third person: stood up in the fist like a held block (vanilla blocks tilt 75° on x), not lying along the arm.
            # The hand's origin is the bottom front edge of the arm; y = forward, z = up the arm. A block's [0, 2.5, 0]
            # left this slim body 1.5 px in front of the hand and mostly below it (it floated, seen from the side:
            # hard-test phase 2026-12-22). Here the body's back sits just inside the front of the fist, the fist round
            # its lower half (body centre = translation + rotated (0, -3, 0) * 0.45 = 0.5 forward, 1.5 up).
            "thirdperson_righthand": {"rotation": [75, 180, 0], "translation": [0, 0.85, 2.8], "scale": [0.45, 0.45, 0.45]},
            "thirdperson_lefthand": {"rotation": [75, 180, 0], "translation": [0, 0.85, 2.8], "scale": [0.45, 0.45, 0.45]},
            # first person: held low and a little turned, display towards you, about the size of a held block
            "firstperson_righthand": {"rotation": [-8, 165, 6], "translation": [-0.5, 4.75, 0.5], "scale": [0.42, 0.42, 0.42]},
            "firstperson_lefthand": {"rotation": [-8, 165, -6], "translation": [-0.5, 4.75, 0.5], "scale": [0.42, 0.42, 0.42]},
        },
    }
    (ROOT / "models/item").mkdir(parents=True, exist_ok=True)
    (ROOT / "models/item/radio.json").write_text(json.dumps(model, indent=2) + "\n")
    (ROOT / "items/radio.json").write_text(json.dumps({"model": {"type": "minecraft:model", "model": "smp:item/radio"}}, indent=2) + "\n")


if __name__ == "__main__":
    texture()
    models()
