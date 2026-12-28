#!/usr/bin/env python3
"""How readable the menu's text stays over a set of faces during a whole turn (no game needed).

  client/test/.venv/bin/python tools/panorama/legible.py <folder in client/menu-background/, or with panorama_0..5.png> [...] [--blur 1.6] [--check <menu shot at yaw 0, 1920x1080>]

Draws the menu's view every 3 degrees the way the game does (85 degrees, 10 down, a quarter darker, our soft shade behind the text; not
blurred: that is the Low preset every new player starts with, --blur 1.6 is High), looks at the
brightest letter-sized patch behind each line of text and prints its WCAG contrast (1 = invisible, 3 = fine for large text).
"""
from __future__ import annotations

import argparse
import sys
from pathlib import Path

import numpy as np
from PIL import Image, ImageFilter

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from panorama import cube  # noqa: E402

W, H = 480, 270                                     # GUI pixels of 1920x1080 at the automatic scale
TEXT = {"wordmark": ((154, 71, 326, 87), 0xE8), "reason": ((90, 98, 390, 109), 0xA0), "credit": ((0, 258, 268, 269), 0xA0)}
DARK = 0.75


def luminance(rgb):
    c = np.asarray(rgb, np.float64) / 255
    return np.where(c <= 0.04045, c / 12.92, ((c + 0.055) / 1.055) ** 2.4) @ [0.2126, 0.7152, 0.0722]


def load(folder: Path) -> np.ndarray:
    return np.stack([np.asarray(Image.open(next(f for f in (folder / f"{i}.webp", folder / f"panorama_{i}.png") if f.is_file()))
                                .convert("RGB"), np.float32) for i in range(6)])


def shade() -> np.ndarray:
    """How much light SmpMenu.under leaves at each GUI pixel (the clouds behind the text and the small print)."""
    x, y = np.abs(np.arange(W) + 0.5 - W / 2), np.arange(H) + 0.5
    t = np.clip(1 - (np.floor((x - 150) / 8) + 0.5) / 12, 0, 1)
    across = np.where(x < 150, 1, t * t * (3 - 2 * t))
    y0, y1 = H / 2 - 92, H / 2 + 26
    cloud = 0.45 * np.clip(np.minimum(y - y0, y1 - y) / 28, 0, 1)
    foot = 0x8C / 255 * np.clip((y - (H - 40)) / 28, 0, 1)
    return (1 - cloud[:, None] * across) * (1 - foot[:, None])


def menu_view(faces: np.ndarray, yaw: float, blur: float = 0) -> np.ndarray:
    im = Image.fromarray(np.clip(cube.view(faces, W, H, yaw, 10), 0, 255).astype(np.uint8))
    im = im.filter(ImageFilter.GaussianBlur(blur)) if blur else im
    return np.asarray(im, np.float32) * DARK * shade()[..., None]


def contrasts(faces: np.ndarray, blur: float = 0, step: int = 3) -> dict:
    worst = {k: [] for k in TEXT}
    for yaw in range(0, 360, step):
        lum = luminance(menu_view(faces, yaw, blur))
        for k, ((x0, y0, x1, y1), grey) in TEXT.items():
            box = lum[y0:y1, x0:x1]
            n = 6
            sums = np.pad(box.cumsum(0).cumsum(1), ((1, 0), (1, 0)))
            patch = (sums[n:, n:] - sums[:-n, n:] - sums[n:, :-n] + sums[:-n, :-n]).max() / n / n
            worst[k].append((luminance([grey] * 3) + 0.05) / (patch + 0.05))
    return {k: np.array(v) for k, v in worst.items()}


def main() -> None:
    a = argparse.ArgumentParser()
    a.add_argument("folders", nargs="+", type=Path)
    a.add_argument("--blur", type=float, default=0)
    a.add_argument("--check", type=Path)
    a = a.parse_args()
    for folder in a.folders:
        faces = load(folder)
        for k, c in contrasts(faces, a.blur).items():
            print(f"{folder}: {k}: lowest contrast {c.min():.1f} (yaw {int(c.argmin()) * 3}), half the turn above {np.median(c):.1f}, "
                  f"below 3 for {100 * (c < 3).mean():.0f} % of the turn")
        if a.check:
            shot = np.asarray(Image.open(a.check).convert("RGB").resize((W, H), Image.BOX), np.float32)
            best = min((float(np.abs(menu_view(faces, y, a.blur)[8:60] - shot[8:60]).mean()), y) for y in np.arange(-4, 30, 0.5))
            v = menu_view(faces, best[1], a.blur)[8:60]
            print(f"  against the real menu: yaw {best[1]}, mean difference {best[0]:.2f} of 255, brightness {v.mean():.2f} drawn, {shot[8:60].mean():.2f} real")


if __name__ == "__main__":
    main()
