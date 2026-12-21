"""The lucky block's look (owner 2026-12-21, docs/LUCKY-PLAN.md): a gold block with a big "?" on every side, a bevelled
frame and a glint that sweeps across now and then, so it reads as "open me" from across a base. Animated strip for the
sides and top; plain gold bottom. smp-polish shows the model on an item display around yellow wool, and on the item.
Run to regenerate the PNGs + .mcmeta under assets/smp/textures/block/."""
import json
from pathlib import Path

from PIL import Image

OUT = Path(__file__).parent / "assets/smp/textures/block"
FRAMES = 24
GOLD = (232, 183, 48)
LIGHT = (255, 226, 120)
DARK = (166, 112, 22)
MARK = (92, 52, 8)            # the "?"
MARK_HI = (255, 248, 214)     # the "?" when the glint passes it

# '#' bevel dark edge, '+' bevel light edge, '.' face, '?' mark, 's' mark shadow
FACE = [
    "++++++++++++++++",
    "+..............#",
    "+.....????.....#",
    "+....??ss??....#",
    "+....??s.??s...#",
    "+.....ss.??s...#",
    "+.......??ss...#",
    "+......??ss....#",
    "+......??s.....#",
    "+.......ss.....#",
    "+......??......#",
    "+......??s.....#",
    "+.......ss.....#",
    "+..............#",
    "+..............#",
    "################",
]


def noise(x, y):
    return ((x * 73 + y * 151 + x * y * 7) % 11) - 5            # deterministic: reproducible builds


def face(glint_pos):
    img = Image.new("RGBA", (16, 16))
    for y, row in enumerate(FACE):
        for x, c in enumerate(row):
            d = abs((x + y) - glint_pos)                         # a diagonal band sweeping across
            g = max(0.0, 1 - d / 2.5) if glint_pos >= 0 else 0.0
            if c == "?":
                col = tuple(int(MARK[i] + (MARK_HI[i] - MARK[i]) * g) for i in range(3))
            elif c == "s":
                col = tuple(int(DARK[i] * 0.8) for i in range(3))
            else:
                base = {"#": DARK, "+": LIGHT}.get(c, GOLD)
                n = noise(x, y) * 2
                col = tuple(max(0, min(255, int(base[i] + n + (255 - base[i]) * g * 0.7))) for i in range(3))
            img.putpixel((x, y), col + (255,))
    return img


def animated(name, offset):
    strip = Image.new("RGBA", (16, 16 * FRAMES))
    for f in range(FRAMES):
        # the glint crosses in the first 8 frames, then the face rests: a sparkle, not a strobe
        p = (f + offset) % FRAMES
        strip.paste(face(p * 4 - 2 if p < 9 else -1), (0, 16 * f))
    strip.save(OUT / f"{name}.png")
    (OUT / f"{name}.png.mcmeta").write_text(json.dumps({"animation": {"frametime": 2, "interpolate": False}}) + "\n")


OUT.mkdir(parents=True, exist_ok=True)
animated("lucky_block_side", 0)
animated("lucky_block_top", 4)
bottom = Image.new("RGBA", (16, 16))
for y in range(16):
    for x in range(16):
        edge = x in (0, 15) or y in (0, 15)
        base = DARK if edge else GOLD
        bottom.putpixel((x, y), tuple(max(0, min(255, base[i] + noise(x, y) * 2)) for i in range(3)) + (255,))
bottom.save(OUT / "lucky_block_bottom.png")
print("wrote", OUT)
