"""The inventory button icons (QoL batch 4, overlay SmpInvBar) as an 8x8 bitmap font strip: U+E110..U+E115 = sort,
stack into chests, rotate, spread, clear, trash (font smp:qol, assets/smp/font/qol.json). White pixels, so the text colour tints them. Run to
regenerate the PNG."""
from pathlib import Path
from PIL import Image

SORT = [
    "########",
    "........",
    "######..",
    "........",
    "####....",
    "........",
    "##......",
    "........",
]
STACK = [                   # an arrow down into a chest
    "...##...",
    "...##...",
    ".######.",
    "..####..",
    "...##...",
    "#......#",
    "#......#",
    "########",
]
ROTATE = [                  # a clockwise turn
    "..###...",
    ".#...#.#",
    "#.....##",
    "#....###",
    "#.......",
    "#......#",
    ".#....#.",
    "..####..",
]
SPREAD = [                  # out to both sides
    "........",
    "..#..#..",
    ".##..##.",
    "########",
    ".##..##.",
    "..#..#..",
    "........",
    "........",
]
CLEAR = [
    "#......#",
    ".#....#.",
    "..#..#..",
    "...##...",
    "...##...",
    "..#..#..",
    ".#....#.",
    "#......#",
]
TRASH = [
    "...##...",
    ".######.",
    "........",
    ".######.",
    ".#.##.#.",
    ".#.##.#.",
    ".#.##.#.",
    "..####..",
]

GLYPHS = (SORT, STACK, ROTATE, SPREAD, CLEAR, TRASH)
img = Image.new("RGBA", (8 * len(GLYPHS), 8), (0, 0, 0, 0))
for i, g in enumerate(GLYPHS):
    assert len(g) == 8 and all(len(r) == 8 for r in g)
    for y, row in enumerate(g):
        for x, c in enumerate(row):
            if c == "#":
                img.putpixel((i * 8 + x, y), (255, 255, 255, 255))
out = Path(__file__).parent / "assets/smp/textures/font/qol.png"
img.save(out)
img.resize((8 * len(GLYPHS) * 16, 8 * 16), Image.NEAREST).save(Path(__file__).parent / "preview-qol.png")
print("wrote", out)
