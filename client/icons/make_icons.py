"""The input badges (keyboard, gamepad, phone) as an 8x8 bitmap font strip. Run to regenerate the PNG."""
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

img = Image.new("RGBA", (24, 8), (0, 0, 0, 0))
for i, g in enumerate((KEYBOARD, GAMEPAD, PHONE)):
    for y, row in enumerate(g):
        for x, c in enumerate(row):
            if c == "#":
                img.putpixel((i * 8 + x, y), (255, 255, 255, 255))
out = Path(__file__).parent / "assets/minecraft/textures/font/smp_input.png"
img.save(out)
img.resize((24 * 16, 8 * 16), Image.NEAREST).save(Path(__file__).parent / "preview.png")
print("wrote", out)
