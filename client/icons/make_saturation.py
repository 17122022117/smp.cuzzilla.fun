#!/usr/bin/env python3
"""Saturation outlines for the food bar (SmpFood, owner 2026-12-15: "the boxes are ugly", picked an AppleSkin-style
outline). The edge of vanilla's 9x9 hunger icon shape, in gold, so the outline hugs each drumstick exactly: only the
silhouette is used, no Mojang pixels are copied. Writes assets/smp/textures/gui/sprites/hud/saturation_{full,half}.png
(the GUI atlas picks up gui/sprites from every namespace: SmpFood draws smp:hud/saturation_*).

Usage: python3 make_saturation.py [path to the 26.x client jar]
"""
import io
import sys
import zipfile
from pathlib import Path

from PIL import Image

HERE = Path(__file__).parent
OUT = HERE / "assets/smp/textures/gui/sprites/hud"
sys.path.insert(0, str(HERE.resolve().parents[1] / "client/test"))
from workdir import WEBCRAFT_BUILD  # noqa: E402

JAR = WEBCRAFT_BUILD / "mc-official/versions/26.3/26.3.jar"
GOLD = (232, 192, 48, 255)


def outline(mask: Image.Image) -> Image.Image:
    w, h = mask.size
    a = mask.getchannel("A")
    solid = lambda x, y: 0 <= x < w and 0 <= y < h and a.getpixel((x, y)) > 0
    out = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    for y in range(h):
        for x in range(w):
            if solid(x, y) and not all(solid(x + dx, y + dy) for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1))):
                out.putpixel((x, y), GOLD)
    return out


def main():
    jar = Path(sys.argv[1]) if len(sys.argv) > 1 else JAR
    OUT.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(jar) as z:
        for kind in ("full", "half"):
            icon = Image.open(io.BytesIO(z.read(f"assets/minecraft/textures/gui/sprites/hud/food_{kind}.png"))).convert("RGBA")
            outline(icon).save(OUT / f"saturation_{kind}.png")
    print("saturation outlines:", ", ".join(p.name for p in sorted(OUT.glob("saturation_*.png"))))


if __name__ == "__main__":
    main()
