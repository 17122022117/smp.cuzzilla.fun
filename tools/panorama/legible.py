#!/usr/bin/env python3
"""How readable the menu's text stays over a set of faces during a whole turn (no game needed).

  client/test/.venv/bin/python tools/panorama/legible.py <folder with panorama_0..5.png> [...] [--check <menu shot at yaw 0, 1920x1080>]

Draws the menu's view every 3 degrees the way the game does (85 degrees, 10 down, blurred, a quarter darker), looks at the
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
BLUR, DARK = 1.6, 0.75


def luminance(rgb):
    c = np.asarray(rgb, np.float64) / 255
    return np.where(c <= 0.04045, c / 12.92, ((c + 0.055) / 1.055) ** 2.4) @ [0.2126, 0.7152, 0.0722]


def load(folder: Path) -> np.ndarray:
    return np.stack([np.asarray(Image.open(folder / f"panorama_{i}.png").convert("RGB"), np.float32) for i in range(6)])


def menu_view(faces: np.ndarray, yaw: float) -> np.ndarray:
    im = Image.fromarray(np.clip(cube.view(faces, W, H, yaw, 10), 0, 255).astype(np.uint8)).filter(ImageFilter.GaussianBlur(BLUR))
    return np.asarray(im, np.float32) * DARK


def contrasts(faces: np.ndarray, step: int = 3) -> dict:
    worst = {k: [] for k in TEXT}
    for yaw in range(0, 360, step):
        lum = luminance(menu_view(faces, yaw))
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
    a.add_argument("--check", type=Path)
    a = a.parse_args()
    for folder in a.folders:
        faces = load(folder)
        for k, c in contrasts(faces).items():
            print(f"{folder}: {k}: lowest contrast {c.min():.1f} (yaw {int(c.argmin()) * 3}), half the turn above {np.median(c):.1f}, "
                  f"below 3 for {100 * (c < 3).mean():.0f} % of the turn")
        if a.check:
            shot = np.asarray(Image.open(a.check).convert("RGB").resize((W, H), Image.BOX), np.float32)
            best = min((float(np.abs(menu_view(faces, y)[8:60] - shot[8:60]).mean()), y) for y in np.arange(-4, 12, 0.5))
            v = menu_view(faces, best[1])[8:60]
            print(f"  against the real menu: yaw {best[1]}, mean difference {best[0]:.2f} of 255, brightness {v.mean():.2f} drawn, {shot[8:60].mean():.2f} real")


if __name__ == "__main__":
    main()
