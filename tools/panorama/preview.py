#!/usr/bin/env python3
"""A rough look at a set without a server or a browser (a small ray marcher in numpy): for composing, not for the result.

  client/test/.venv/bin/python tools/panorama/preview.py harbour out.jpg --jar <minecraft client jar>
"""
from __future__ import annotations

import argparse
import importlib
import io
import re
import sys
import zipfile
from pathlib import Path

import numpy as np
from PIL import Image

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from panorama import cube  # noqa: E402

EMIT = {"froglight": 15, "sea_lantern": 15, "lantern": 15, "glowstone": 15}
THIN = ("fence", "bars", "wall", "lantern", "rod", "carpet", "short_grass", "chain")


def colours(names, jar):
    z = zipfile.ZipFile(jar)
    have = {n.rsplit("/", 1)[1][:-4]: n for n in z.namelist() if n.startswith("assets/minecraft/textures/block/") and n.endswith(".png")}
    out = np.zeros((len(names), 3), np.float32)
    for i, n in enumerate(names[1:], 1):
        b = n.split("[")[0].removeprefix("waxed_")
        for c in (b, b + "_top", b + "_side", re.sub(r"_(stairs|slab|wall|fence|pane|trapdoor)$", "", b), re.sub(r"_(stairs|slab|wall|fence)$", "s", b),
                  re.sub(r"_(stairs|slab|fence)$", "_planks", b), b.replace("_wood", "_log"), b + "_still"):
            if c in have:
                im = np.asarray(Image.open(io.BytesIO(z.read(have[c]))).convert("RGBA"), np.float32) / 255
                a = im[..., 3:] + 1e-3
                out[i] = (im[..., :3] * a).sum((0, 1)) / a.sum()
                break
        if b in ("grass_block", "short_grass") or "leaves" in b:
            out[i] = out[i] * [0.25, 0.42, 0.3] * (1.6 if "leaves" in b else 1)
        if b == "water":
            out[i] = [0.05, 0.16, 0.14]
    return out


def light(c, names):
    e = np.array([next((v for k, v in EMIT.items() if k in n), 0) for n in names], np.uint8)[c.v]
    clear = np.array([True] + [n == "air" or any(k in n for k in THIN + ("glass", "leaves", "stairs", "slab", "water")) for n in names[1:]])[c.v]
    lv = e.copy()
    for _ in range(14):
        m = lv.copy()
        m[1:] = np.maximum(m[1:], lv[:-1]); m[:-1] = np.maximum(m[:-1], lv[1:])
        m[:, 1:] = np.maximum(m[:, 1:], lv[:, :-1]); m[:, :-1] = np.maximum(m[:, :-1], lv[:, 1:])
        m[:, :, 1:] = np.maximum(m[:, :, 1:], lv[:, :, :-1]); m[:, :, :-1] = np.maximum(m[:, :, :-1], lv[:, :, 1:])
        m = np.where(m > 0, m - 1, 0).astype(np.uint8)
        lv = np.maximum(np.where(clear, m, 0), e).astype(np.uint8)
    return lv


def march(c, env, col, lv, eye, d):
    """d: (..., 3) unit directions. Returns linear-ish colours."""
    shape = d.shape[:-1]
    d = d.reshape(-1, 3).astype(np.float64)
    d = np.where(np.abs(d) < 1e-6, 1e-6, d)
    p = np.array(eye, float) + [c.R, -c.Y0, c.R]
    cell = np.repeat(np.floor(p).astype(int)[None], len(d), 0)
    step = np.sign(d).astype(int)
    tmax = (cell + (step > 0) - p) / d
    dt = np.abs(1 / d)
    hexc = lambda s: np.array([int(s[i:i + 2], 16) for i in (1, 3, 5)], np.float32) / 255
    sky, fog = hexc(env["sky"]), hexc(env["fog"])
    el = np.clip(d[:, 1:2] / 0.45, 0, 1)
    out = (fog * (1 - el) + sky * el).astype(np.float32)
    live = np.arange(len(d))
    sl, tint, amb = hexc(env["sky_light"]) * env["sky_light_factor"], hexc(env["block_light"]), hexc(env["ambient"])
    solid = np.array([False] + [n != "air" for n in c.names[1:]])
    dims = np.array(c.v.shape)
    face_shade = np.array([0.6, 1.0, 0.8])
    for _ in range(900):
        ax = tmax[live].argmin(1)
        t = tmax[live, ax]
        prev = cell[live].copy()
        cell[live, ax] += step[live, ax]
        tmax[live, ax] += dt[live, ax]
        q = cell[live]
        inside = ((q >= 0) & (q < dims)).all(1)
        gone = (~inside & ((q[:, 1] < 0) | (np.abs(q - dims / 2).max(1) > 300))) | (t > env["fog_end"])
        b = np.zeros(len(live), int)
        b[inside] = c.v[tuple(q[inside].T)]
        hit = solid[b]
        if hit.any():
            i = live[hit]
            pv = np.clip(prev[hit], 0, dims - 1)
            L = np.maximum(lv[tuple(pv.T)], np.where(lv[tuple(q[hit].T)] == 15, 15, 0))[:, None] / 15.0
            br = L / (4 - 3 * L) * 1.4
            shade = face_shade[ax[hit]][:, None] * np.where((ax[hit] == 1) & (step[i, 1] > 0), 0.5, 1)[:, None]
            em = np.where(lv[tuple(q[hit].T)] == 15, 1.0, 0)[:, None]
            c0 = col[b[hit]] * np.where(em > 0, 1, np.clip(amb + sl + tint * br, 0, 1) * shade)
            f = np.clip((t[hit] - env["fog_start"]) / (env["fog_end"] - env["fog_start"]), 0, 1)[:, None]
            out[i] = c0 * (1 - f) + fog * f
        live = live[~(hit | gone)]
        if not len(live):
            break
    return out.reshape(*shape, 3)


def main() -> None:
    a = argparse.ArgumentParser()
    a.add_argument("set"), a.add_argument("out", type=Path), a.add_argument("--jar", required=True)
    a.add_argument("--size", type=int, default=300)
    a = a.parse_args()
    m = importlib.import_module(f"panorama.sets.{a.set}")
    c = m.build()
    names = c.names
    lv, col = light(c, names), colours(names, a.jar)
    faces = np.stack([march(c, m.ENV, col, lv, m.CAMERA, cube.directions(f, a.size)) for f in range(6)]) * 255
    w, h = int(a.size * 2.4), int(a.size * 1.35)
    rows = [np.concatenate([cube.view(faces, w, h, y, 10) for y in (q, q + 90)], 1) for q in (0, 180)]
    rows.append(np.concatenate([cube.view(faces, w, h, 0, -89.9, 100), cube.view(faces, w, h, 0, 89.9, 100)], 1))
    Image.fromarray(np.clip(np.concatenate(rows) * 1.25, 0, 255).astype(np.uint8)).save(a.out, quality=90)


if __name__ == "__main__":
    main()
