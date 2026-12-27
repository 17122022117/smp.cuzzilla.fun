#!/usr/bin/env python3
"""Turns the raw photographs of a set (render.py) into the six finished faces.

  client/test/.venv/bin/python tools/panorama/finish.py <folder of render.py> [--size 1024]

1. Of the shots of each face, picks the combination whose shared edges match best (water and lamps move a little between shots).
2. Shrinks them (the photographs are taken at twice the size or more).
3. Adds the glow around lights and a slight grade. Both work on the sphere (cube.py), so they can't make a seam.
4. Measures every shared edge, before and after, and writes faces/panorama_<n>.png, seams.json and sheet.jpg.
"""
from __future__ import annotations

import argparse
import importlib
import json
import sys
from pathlib import Path

import numpy as np
from PIL import Image

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from panorama import cube  # noqa: E402

GRADE = {"glow": ((0.7, 0.70), (2.4, 0.60), (8.0, 0.45)), "threshold": 0.16, "exposure": 1.35, "saturation": 1.0, "lift": (0, 0, 0), "mint": 0.85}


def load(p: Path) -> np.ndarray:
    return np.asarray(Image.open(p).convert("RGB"))                  # bytes: eight shots of six faces as floats are 2.4 GB


def pick(raw: Path) -> tuple[np.ndarray, dict]:
    shots = [[load(p) for p in sorted(raw.glob(f"f{f}_*.png"))] for f in range(6)]
    n = shots[0][0].shape[0]
    strips = cube.edge_strips(n, 1)
    cost = {}
    for a, b, ra, ca, rb, cb in strips:
        A = np.stack([s[ra[0], ca[0]] for s in shots[a]]).astype(np.float32)
        B = np.stack([s[rb[0], cb[0]] for s in shots[b]]).astype(np.float32)
        cost[a, b] = np.abs(A[:, None] - B[None]).mean((2, 3))
    total = lambda q: sum(c[q[a], q[b]] for (a, b), c in cost.items())
    best = None
    for start in range(len(shots[0])):
        q = [start] * 6
        while True:
            old = list(q)
            for f in range(6):
                q[f] = min(range(len(shots[f])), key=lambda k: total(q[:f] + [k] + q[f + 1:]))
            if q == old:
                break
        if best is None or total(q) < total(best):
            best = q
    return np.stack([shots[f][best[f]] for f in range(6)]).astype(np.float32), {"shots": best, "edge difference": round(float(total(best)) / 12, 3),
                                                             "first shots": round(float(total([0] * 6)) / 12, 3)}


def to_linear(c):
    c = c / 255
    return np.where(c <= 0.04045, c / 12.92, ((c + 0.055) / 1.055) ** 2.4).astype(np.float32)


def to_srgb(c):
    c = np.clip(c, 0, 1)
    return np.where(c <= 0.0031308, c * 12.92, 1.055 * c ** (1 / 2.4) - 0.055) * 255


def finish(big: np.ndarray, size: int, grade: dict) -> np.ndarray:
    g = {**GRADE, **grade}
    lin = cube.shrink(to_linear(big), size)
    # Lime glass is yellower than the brand's green (#8fd19e): give green-dominant pixels its blue share.
    green = np.clip((lin[..., 1] - np.maximum(lin[..., 0], lin[..., 2])) / np.maximum(lin[..., 1], 1e-4) * 2.5 - 0.3, 0, 1) * g["mint"]
    lin[..., 2] += np.maximum(0.53 * lin[..., 1] - lin[..., 2], 0) * green
    low = cube.shrink(lin, 256)
    lum = low.max(-1, keepdims=True)
    light = low * np.clip((lum - g["threshold"]) / (1 - g["threshold"]), 0, 1) / np.maximum(lum, 1e-4) * lum ** 0.5
    glow = np.zeros_like(lin)
    level, done = light, 0.0
    for sigma, weight in g["glow"]:
        n = 256 if sigma < 1.5 else 128 if sigma < 5 else 64
        if level.shape[1] > n:
            level = cube.shrink(level, n)
        level = cube.blur(level, (sigma ** 2 - done ** 2) ** 0.5)
        done = sigma
        p = cube.pad(level)
        for f in range(6):
            glow[f] += weight * cube.sample(level, cube.directions(f, size), p)
    out = lin * g["exposure"] + glow * np.array(g.get("glow_tint", (0.52, 1.0, 0.64)), np.float32)
    out = out + np.array(g["lift"], np.float32) / 255 / 12.92
    grey = (out * [0.2126, 0.7152, 0.0722]).sum(-1, keepdims=True)
    out = np.maximum(grey + (out - grey) * g["saturation"], 0)
    knee = 0.7                                          # soft shoulder: lights don't clip to flat white
    out = np.where(out > knee, knee + (1 - knee) * (1 - np.exp(-(out - knee) / (1 - knee))), out)
    return to_srgb(out).astype(np.float32)


def summary(rows):
    return {"seam": round(float(np.mean([r["seam"] for r in rows])), 3), "inside": round(float(np.mean([r["inside"] for r in rows])), 3),
            "worst ratio": round(max(r["seam"] / max(r["inside"], 0.05) for r in rows), 3),
            "largest offset": round(max((r["offset"] for r in rows), key=abs), 3), "worst stretch": round(max(r["worst"] for r in rows), 3)}


def sheet(c: np.ndarray, path: Path, w: int = 800, h: int = 450) -> None:
    rows = [np.concatenate([cube.view(c, w, h, y, 10) for y in (a, a + 90)], 1) for a in (0, 180)]
    rows.append(np.concatenate([cube.view(c, w, h, 0, -89.9, 100), cube.view(c, w, h, 0, 89.9, 100)], 1))
    Image.fromarray(np.clip(np.concatenate(rows), 0, 255).round().astype(np.uint8)).save(path, quality=92)


def main() -> None:
    a = argparse.ArgumentParser()
    a.add_argument("folder", type=Path)
    a.add_argument("--size", type=int, default=1024)
    a = a.parse_args()
    mod = importlib.import_module(f"panorama.sets.{a.folder.name}")
    big, info = pick(a.folder / "raw")
    out = np.clip(finish(big, a.size, getattr(mod, "GRADE", {})), 0, 255).round()
    faces = a.folder / "faces"
    faces.mkdir(exist_ok=True)
    for f in range(6):
        Image.fromarray(out[f].astype(np.uint8)).save(faces / f"panorama_{f}.png", optimize=True)
    raw_rows, rows = cube.seams(cube.shrink(big, a.size)), cube.seams(out)
    info |= {"photographs": summary(raw_rows), "finished": summary(rows), "edges": rows}
    (a.folder / "seams.json").write_text(json.dumps(info, indent=1) + "\n")
    sheet(out, a.folder / "sheet.jpg")
    print(json.dumps({k: v for k, v in info.items() if k != "edges"}, indent=1))
    print("KB:", [round((faces / f"panorama_{f}.png").stat().st_size / 1000) for f in range(6)])


if __name__ == "__main__":
    main()
