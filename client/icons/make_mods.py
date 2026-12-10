"""Models for the mod-style pack (owner 2026-12-10): the elevator block look (wool sides with an iron band, a metal
plate on top with up/down arrows; smp-polish shows it on an item display around the placed block, and on the item) and
the hang glider item sprite (a leather delta wing on a stick frame). Run to regenerate the PNGs + model JSONs."""
import json
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).parent / "assets/smp"
WOOL = (226, 226, 220)
IRON = (168, 172, 176)
DARK = (92, 96, 100)
GLOW = (143, 209, 158)       # brand glow #8fd19e


def speck(x, y, base, spread=10):
    n = (x * 73 + y * 151 + x * y * 7) % 17
    d = n % 5 * spread // 5 - spread // 2
    return tuple(max(0, min(255, c + d)) for c in base) + (255,)


def elevator():
    side = Image.new("RGBA", (16, 16))
    for y in range(16):
        for x in range(16):
            if y in (0, 15) or x in (0, 15):
                side.putpixel((x, y), speck(x, y, DARK, 6))
            elif 6 <= y <= 9:
                side.putpixel((x, y), speck(x, y, IRON, 8))
            else:
                side.putpixel((x, y), speck(x, y, WOOL, 12))
    top = Image.new("RGBA", (16, 16))
    arrows = ["................", "................", ".......##.......", "......####......", ".....######.....",
              "....########....", "................", "................", "................", "................",
              "....########....", ".....######.....", "......####......", ".......##.......", "................",
              "................"]
    for y in range(16):
        for x in range(16):
            edge = y in (0, 15) or x in (0, 15)
            top.putpixel((x, y), speck(x, y, DARK, 6) if edge else (GLOW + (255,)) if arrows[y][x] == "#" else speck(x, y, IRON, 8))
    tex = ROOT / "textures/block"
    tex.mkdir(parents=True, exist_ok=True)
    side.save(tex / "elevator_side.png")
    top.save(tex / "elevator_top.png")
    (ROOT / "models/item").mkdir(parents=True, exist_ok=True)
    (ROOT / "models/item/elevator.json").write_text(json.dumps({
        "parent": "minecraft:block/cube_bottom_top",
        "textures": {"top": "smp:block/elevator_top", "bottom": "smp:block/elevator_side", "side": "smp:block/elevator_side"}}, indent=2) + "\n")
    (ROOT / "items/elevator.json").write_text(json.dumps({"model": {"type": "minecraft:model", "model": "smp:item/elevator"}}, indent=2) + "\n")


def glider():
    LEATHER, SEAM, STICK, KNOT = (139, 90, 52), (108, 66, 36), (120, 88, 50), (222, 222, 210)
    # 16x16: '#' leather wing, '=' seam, 'S' stick frame, 'k' string knot
    rows = ["................", "................", ".......SS.......", "......S##S......", ".....S####S.....",
            "....S##=###S....", "...S###=####S...", "..S####=#####S..", ".S#####=######S.", "SSSSSSSSSSSSSSSS",
            ".......kk.......", ".......S........", ".......S........", ".......S........", "......SSS.......",
            "................"]
    im = Image.new("RGBA", (16, 16), (0, 0, 0, 0))
    for y, row in enumerate(rows):
        for x, c in enumerate(row):
            if c == "#":
                im.putpixel((x, y), speck(x, y, LEATHER, 14))
            elif c == "=":
                im.putpixel((x, y), SEAM + (255,))
            elif c == "S":
                im.putpixel((x, y), speck(x, y, STICK, 10))
            elif c == "k":
                im.putpixel((x, y), KNOT + (255,))
    tex = ROOT / "textures/item"
    tex.mkdir(parents=True, exist_ok=True)
    im.save(tex / "hang_glider.png")
    (ROOT / "models/item/hang_glider.json").write_text(json.dumps({
        "parent": "minecraft:item/handheld", "textures": {"layer0": "smp:item/hang_glider"}}, indent=2) + "\n")
    (ROOT / "items/hang_glider.json").write_text(json.dumps({"model": {"type": "minecraft:model", "model": "smp:item/hang_glider"}}, indent=2) + "\n")


if __name__ == "__main__":
    elevator()
    glider()
    print("elevator + hang glider models written")
