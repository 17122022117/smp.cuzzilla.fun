"""The input badges (keyboard, gamepad, phone) and the name tag voice marks (mic, struck mic) as an 8x8 bitmap font
strip: U+E100..U+E104, in this order (font/default.json). White pixels, so the text colour tints them. Run to regenerate
the PNG."""
from pathlib import Path
from PIL import Image

KEYBOARD = [
    "........",
    "........",
    "########",
    "#.#.#.##",
    "##.#.#.#",
    "#......#",
    "########",
    "........",
]
GAMEPAD = [
    "........",
    ".######.",
    "##.###.#",
    "#...#.##",
    "##.#####",
    "########",
    "###..###",
    "##....##",
]
PHONE = [
    "..####..",
    ".#....#.",
    ".#....#.",
    ".#....#.",
    ".#....#.",
    ".#....#.",
    ".#.##.#.",
    "..####..",
]

MIC = [                     # was the name tag mic (until 2026-12-23; now SmpVoiceTags + make_voice_tags.py), unused
    "..####..",
    "..####..",
    "..####..",
    "#.####.#",
    "#..##..#",
    ".#....#.",
    "..####..",
    "...##...",
]
# muted / deafened: the mic with a slash, cleared on one side so it reads at 8 px
MIC_OFF = ["".join("#" if x == y else "." if x == y + 1 else c for x, c in enumerate(row)) for y, row in enumerate(MIC)]

GLYPHS = (KEYBOARD, GAMEPAD, PHONE, MIC, MIC_OFF)
img = Image.new("RGBA", (8 * len(GLYPHS), 8), (0, 0, 0, 0))
for i, g in enumerate(GLYPHS):
    for y, row in enumerate(g):
        for x, c in enumerate(row):
            if c == "#":
                img.putpixel((i * 8 + x, y), (255, 255, 255, 255))
out = Path(__file__).parent / "assets/minecraft/textures/font/smp_input.png"
img.save(out)
img.resize((8 * len(GLYPHS) * 16, 8 * 16), Image.NEAREST).save(Path(__file__).parent / "preview.png")
print("wrote", out)
