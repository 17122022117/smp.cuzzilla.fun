#!/usr/bin/env python3
"""The inventory buttons (overlay SmpInvBar: sort, stack, rotate, spread, clear) and the trash slot, as GUI sprites
(smp:inv/<name>_{on,hover,off}, the GUI atlas picks up gui/sprites from every namespace). A button is 10x10: a raised
key in the greys of vanilla's container panel (light edge top left, dark edge bottom right, where a slot has them the
other way round), glow green under the mouse, flat when it can't be used. The trash is a slot (18x18, recessed) with a
bin of the same ink, blood red under the mouse. Our own art, one character = one GUI pixel.

Run to regenerate assets/smp/textures/gui/sprites/inv/ and preview-inv.png."""
from pathlib import Path

from PIL import Image

HERE = Path(__file__).parent
OUT = HERE / "assets/smp/textures/gui/sprites/inv"

# 6x6, inside the button's two-pixel edge
ICONS = {
    "sort": ["######", "......", "####..", "......", "##....", "......"],
    "quick": ["..##..", "..##..", ".####.", "..##..", "#....#", "######"],
    "rotate": [".###.#", "#...##", "#..###", "#.....", "#....#", ".####."],
    "spread": ["......", ".#..#.", "######", "######", ".#..#.", "......"],
    "clear": ["#....#", ".#..#.", "..##..", "..##..", ".#..#.", "#....#"],
}
BIN = ["...####...", "##########", "..........", ".########.", ".##.##.##.", ".##.##.##.", ".##.##.##.", ".##.##.##.",
       ".########.", "..######.."]

INK, INK_OFF, INK_HOVER = (43, 47, 50), (139, 142, 144), (5, 6, 7)
# outline, light edge, fill, dark edge
ON = ((55, 58, 60), (255, 255, 255), (214, 217, 219), (150, 154, 157))
HOVER = ((47, 74, 50), (213, 240, 218), (143, 209, 158), (79, 122, 82))
OFF = ((150, 152, 154), (190, 190, 190), (180, 181, 182), (170, 171, 172))
STATES = {"on": (ON, INK), "hover": (HOVER, INK_HOVER), "off": (OFF, INK_OFF)}


def button(state: str, icon: list[str]) -> Image.Image:
    (outline, light, fill, dark), ink = STATES[state]
    im = Image.new("RGBA", (10, 10), fill + (255,))
    for i in range(10):
        for x, y in ((i, 0), (i, 9), (0, i), (9, i)):
            im.putpixel((x, y), outline + (255,))
    for i in range(1, 9):
        im.putpixel((i, 8), dark + (255,))
        im.putpixel((8, i), dark + (255,))
    for i in range(1, 8):
        im.putpixel((i, 1), light + (255,))
        im.putpixel((1, i), light + (255,))
    for y, row in enumerate(icon):
        for x, c in enumerate(row):
            if c == "#":
                im.putpixel((2 + x, 2 + y), ink + (255,))
    return im


def trash(state: str) -> Image.Image:
    hover = state == "hover"
    im = Image.new("RGBA", (18, 18), ((176, 122, 121) if hover else (139, 139, 139)) + (255,))
    for i in range(18):
        for x, y in ((i, 17), (17, i)):
            im.putpixel((x, y), (255, 255, 255, 255))
    for i in range(17):
        for x, y in ((i, 0), (0, i)):
            im.putpixel((x, y), (55, 55, 55, 255))
    ink = (110, 30, 28) if hover else (75, 78, 80)
    for y, row in enumerate(BIN):
        for x, c in enumerate(row):
            if c == "#":
                im.putpixel((4 + x, 4 + y), ink + (255,))
    return im


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    made = {f"{n}_{s}": button(s, i) for n, i in ICONS.items() for s in STATES}
    made |= {f"trash_{s}": trash(s) for s in ("on", "hover")}
    for name, im in made.items():
        im.save(OUT / f"{name}.png")
    sheet = Image.new("RGBA", (12 * len(ICONS) + 22, 40), (198, 198, 198, 255))
    for c, n in enumerate(ICONS):
        for r, s in enumerate(STATES):
            sheet.paste(made[f"{n}_{s}"], (2 + 12 * c, 2 + 12 * r))
    for r, s in enumerate(("on", "hover")):
        sheet.paste(made[f"trash_{s}"], (12 * len(ICONS) + 2, 1 + 19 * r))
    sheet.resize((sheet.width * 8, sheet.height * 8), Image.NEAREST).save(HERE / "preview-inv.png")
    print("inventory buttons:", len(made))


if __name__ == "__main__":
    main()
