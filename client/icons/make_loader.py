"""The chunk loader's look (owner 2026-12-10: "glowing green runes"): dark chiselled stone, brand-green runes that pulse
slowly. Side = animated strip (smp-polish shows the model on an item display around a lodestone, and on the item).
Run to regenerate the PNGs + .mcmeta under assets/smp/textures/block/."""
import json
import math
from pathlib import Path

from PIL import Image

OUT = Path(__file__).parent / "assets/smp/textures/block"
FRAMES = 16
GLOW = (143, 209, 158)       # brand glow #8fd19e
DOOM = (79, 122, 82)         # brand doom #4f7a52

# 16x16 maps: '#' frame stone, '.' inner stone, 'r' rune (pulses), 'c' core (top only, brightest)
SIDE = [
    "################",
    "#..............#",
    "#.r.rrr..rrr.r.#",
    "#.r...r..r...r.#",
    "#.rrr.r..r.rrr.#",
    "#...r.rrrr.r...#",
    "#.r.r......r.r.#",
    "#.rrrr.rr.rrrr.#",
    "#.....r..r.....#",
    "#.rrr.r..r.rrr.#",
    "#.r...rrrr...r.#",
    "#.r.r......r.r.#",
    "#.rrr.rr.rr.rr.#",
    "#..............#",
    "#..............#",
    "################",
]
TOP = [
    "################",
    "#..............#",
    "#.rrrr....rrrr.#",
    "#.r..........r.#",
    "#.r...rrrr...r.#",
    "#.r..r....r..r.#",
    "#....r.cc.r....#",
    "#....r.cc.r....#",
    "#....r.cc.r....#",
    "#.r..r....r..r.#",
    "#.r...rrrr...r.#",
    "#.r..........r.#",
    "#.rrrr....rrrr.#",
    "#..............#",
    "#..............#",
    "################",
]


def stone(x, y, frame_edge):
    """Deterministic speckled dark stone (no randomness: reproducible builds)."""
    n = (x * 73 + y * 151 + x * y * 7) % 17
    base = 38 + n % 5 * 3 if not frame_edge else 58 + n % 4 * 4
    return (base, base + 2, base + 4, 255)


def draw(pattern, level, core_level):
    img = Image.new("RGBA", (16, 16))
    for y, row in enumerate(pattern):
        for x, c in enumerate(row):
            if c == "r":
                t = level
                img.putpixel((x, y), tuple(int(DOOM[i] + (GLOW[i] - DOOM[i]) * t) for i in range(3)) + (255,))
            elif c == "c":
                t = core_level
                img.putpixel((x, y), tuple(min(255, int(GLOW[i] + (255 - GLOW[i]) * t * 0.6)) for i in range(3)) + (255,))
            else:
                img.putpixel((x, y), stone(x, y, c == "#"))
    return img


def animated(pattern, name):
    strip = Image.new("RGBA", (16, 16 * FRAMES))
    for f in range(FRAMES):
        level = 0.35 + 0.65 * (0.5 + 0.5 * math.sin(2 * math.pi * f / FRAMES))   # slow breathe, never fully dark
        strip.paste(draw(pattern, level, min(1.0, level + 0.3)), (0, 16 * f))
    strip.save(OUT / f"{name}.png")
    (OUT / f"{name}.png.mcmeta").write_text(json.dumps({"animation": {"frametime": 4, "interpolate": True}}) + "\n")


OUT.mkdir(parents=True, exist_ok=True)
animated(SIDE, "chunk_loader_side")
animated(TOP, "chunk_loader_top")
draw(["#" * 16] + ["#" + "." * 14 + "#"] * 14 + ["#" * 16], 0, 0).save(OUT / "chunk_loader_bottom.png")
print("wrote", OUT)
