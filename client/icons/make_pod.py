"""The Signal Drop pod's look (smp-polish SignalDrops): dark riveted metal, a brand-green band that pulses, a hatch on top.
Run to regenerate the PNGs + .mcmeta under assets/smp/textures/block/ (worn by an item display around a barrel)."""
import json
import math
from pathlib import Path

from PIL import Image

OUT = Path(__file__).parent / "assets/smp/textures/block"
FRAMES = 12
GLOW = (143, 209, 158)
DOOM = (79, 122, 82)


def metal(x, y):
    n = (x * 31 + y * 17 + x * y * 3) % 11
    v = 54 + n * 2
    if x in (0, 15) or y in (0, 15):
        v -= 16                                                        # dark seams at the edges
    if (x, y) in ((2, 2), (13, 2), (2, 13), (13, 13)):
        v += 40                                                        # rivets
    return (v, v + 3, v + 6, 255)


def lit(t, base=DOOM, top=GLOW):
    return tuple(int(base[i] + (top[i] - base[i]) * t) for i in range(3)) + (255,)


def side(level):
    img = Image.new("RGBA", (16, 16))
    for y in range(16):
        for x in range(16):
            px = metal(x, y)
            if y in (7, 8):
                px = lit(level)                                        # the band
            elif y in (6, 9):
                px = (30, 32, 36, 255)
            elif 3 <= x <= 12 and y == 12 and x % 3 == 0:
                px = lit(level * 0.6)                                  # little vent lights
            img.putpixel((x, y), px)
    return img


def top(level):
    img = Image.new("RGBA", (16, 16))
    for y in range(16):
        for x in range(16):
            d = math.hypot(x - 7.5, y - 7.5)
            px = metal(x, y)
            if 5.2 < d < 6.4:
                px = lit(level)                                        # hatch ring
            elif d <= 2.2:
                px = lit(min(1.0, level + 0.3), GLOW, (230, 255, 236))  # core light
            elif 3.5 < d < 4.3 and (x + y) % 2 == 0:
                px = (34, 36, 40, 255)
            img.putpixel((x, y), px)
    return img


def animated(fn, name):
    strip = Image.new("RGBA", (16, 16 * FRAMES))
    for f in range(FRAMES):
        strip.paste(fn(0.3 + 0.7 * (0.5 + 0.5 * math.sin(2 * math.pi * f / FRAMES))), (0, 16 * f))
    strip.save(OUT / f"{name}.png")
    (OUT / f"{name}.png.mcmeta").write_text(json.dumps({"animation": {"frametime": 3, "interpolate": True}}) + "\n")


OUT.mkdir(parents=True, exist_ok=True)
animated(side, "signal_pod_side")
animated(top, "signal_pod_top")
img = Image.new("RGBA", (16, 16))
for y in range(16):
    for x in range(16):
        img.putpixel((x, y), metal(x, y))
img.save(OUT / "signal_pod_bottom.png")
print("wrote", OUT)
