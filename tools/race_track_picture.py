#!/usr/bin/env python3
"""A race track's map picture: the real blocks from above at an angle, looking north.

Input: <id>.json and <id>.blocks.gz, written by TrackDumpTest into smp/polish/build/race/:
    cd smp/polish && ./gradlew test --tests '*TrackDumpTest'
Output: race/tracks/<id>.map.png (tracked; the same blocks give the same picture). The menu card's own picture is
<id>.card.png, shot in the game (client/test/qol/test_race_tracks.py), its words are <id>.card.json.

    python3 tools/race_track_picture.py [id ...] [--out DIR] [--full]     default: every track; --full: the big picture too

A map is 640 x 360 (16:9): the whole track, its road traced in the brand's glow green, the start marked. Night tracks
(time 13000-23000) are drawn dark with their lights glowing. No car models, no player names: safe for the public repo.
"""
import argparse
import gzip
import json
import pathlib

import numpy as np
from PIL import Image, ImageChops, ImageDraw, ImageFilter

ROOT = pathlib.Path(__file__).resolve().parent.parent
DUMP = ROOT / "smp" / "polish" / "build" / "race"
S, T = 3, 2          # a block's top is 3 x 2 px, its south face 3 x 2 px below it

RGB = {
    "grass_block": (98, 142, 66), "dirt": (124, 90, 62), "coarse_dirt": (119, 85, 59), "podzol": (96, 68, 38), "stone": (125, 125, 125),
    "andesite": (136, 136, 137), "gravel": (131, 127, 126), "smooth_stone": (158, 158, 158), "stone_bricks": (122, 121, 122),
    "sand": (219, 207, 163), "sandstone": (216, 203, 155), "red_sand": (190, 102, 33), "red_sandstone": (186, 99, 29),
    "terracotta": (152, 94, 67), "white_terracotta": (209, 178, 161), "orange_terracotta": (161, 83, 37), "yellow_terracotta": (186, 133, 35),
    "red_terracotta": (143, 61, 46), "light_gray_terracotta": (135, 106, 97), "cyan_terracotta": (86, 91, 91), "blue_terracotta": (52, 48, 70),
    "white_concrete": (207, 213, 214), "black_concrete": (12, 14, 18), "gray_concrete": (54, 57, 61), "light_gray_concrete": (125, 125, 115),
    "red_concrete": (142, 32, 32), "lime_concrete": (94, 168, 24), "green_concrete": (73, 91, 36), "yellow_concrete": (240, 175, 21),
    "light_blue_concrete": (35, 137, 198), "polished_blackstone": (53, 48, 56), "blackstone": (42, 36, 41), "polished_deepslate": (72, 72, 73),
    "deepslate_tiles": (54, 54, 55), "polished_andesite": (132, 134, 133), "water": (44, 92, 128), "prismarine": (99, 156, 151),
    "dark_prismarine": (51, 91, 75), "bricks": (150, 97, 83), "orange_carpet": (240, 118, 19), "spruce_leaves": (48, 78, 48), "oak_leaves": (74, 112, 40), "birch_leaves": (104, 136, 70),
    "spruce_log": (58, 37, 16), "oak_log": (109, 85, 50), "birch_log": (216, 215, 210), "stripped_oak_log": (177, 144, 86), "hay_block": (166, 139, 12),
    "white_wool": (233, 236, 236), "red_wool": (160, 39, 34), "black_wool": (20, 21, 25), "red_nether_brick": (69, 7, 9), "smooth_quartz": (235, 229, 222),
    "sea_lantern": (190, 220, 212), "verdant_froglight": (150, 226, 164), "ochre_froglight": (247, 226, 160), "pearlescent_froglight": (240, 222, 236),
    "shroomlight": (240, 146, 70), "redstone_lamp": (96, 58, 30), "glowstone": (250, 212, 130), "moss_block": (89, 109, 45), "obsidian": (15, 10, 24),
    "blue_wool": (53, 57, 157), "yellow_wool": (249, 198, 40), "green_wool": (85, 110, 28), "orange_wool": (241, 118, 20), "cyan_wool": (21, 138, 145),
    "blue_concrete": (45, 47, 143), "cyan_concrete": (21, 119, 136), "orange_concrete": (224, 97, 1), "spruce_planks": (115, 85, 49),
    "polished_diorite": (193, 193, 195), "smooth_sandstone": (223, 214, 170),
    "mossy_cobblestone": (110, 118, 94), "mud_brick": (137, 103, 79), "cobblestone": (127, 127, 127), "cut_red_sandstone": (189, 101, 31),
}
GLOW = {"sea_lantern", "verdant_froglight", "ochre_froglight", "pearlescent_froglight", "shroomlight", "glowstone"}


def colour(name):
    n = name.split("[")[0]
    if n.endswith("_slab"):
        n = n[:-5]
        n = {"stone_brick": "stone_bricks", "deepslate_tile": "deepslate_tiles"}.get(n, n)
    if n not in RGB:
        print("no colour for", n)
    return RGB.get(n, (255, 0, 255)), n in GLOW


def load(tid):
    meta = json.loads((DUMP / (tid + ".json")).read_text())
    with gzip.open(DUMP / (tid + ".blocks.gz")) as f:
        palette = json.loads(f.readline())
        b = np.frombuffer(f.read(), dtype=">i2").reshape(-1, 4).astype(np.int32)
    return meta, palette, b


def draw(palette, b, night):
    """The picture in full size and (col, row) of a point (x, y, z)."""
    _, last = np.unique(b[::-1, :3], axis=0, return_index=True)       # the last block placed in a cell counts
    b = b[len(b) - 1 - last]
    x, y, z, i = b[:, 0], b[:, 1], b[:, 2], b[:, 3]
    order = np.lexsort((y, z))
    x, y, z, i = x[order], y[order], z[order], i[order]
    x0, r0 = x.min(), (z - y).min()
    w, h = (x.max() - x0 + 1) * S, ((z - y).max() - r0 + 2) * T
    cols = [colour(n) for n in palette]
    rgb = np.array([c for c, _ in cols], dtype=np.float32)[i]
    glow = np.array([g for _, g in cols])[i]
    grain = 1 + 0.05 * (((x * 73856093) ^ (y * 19349663) ^ (z * 83492791)) % 17 / 8.0 - 1)
    light = (0.92 + 0.10 * np.clip((y - y.min()) / 30, 0, 1)) * grain
    if night:
        rgb = np.where(glow[:, None], rgb, rgb * np.array([0.42, 0.46, 0.58], dtype=np.float32))
    img = np.zeros((h, w, 3), np.uint8)
    img[:] = (5, 6, 7)
    emit = np.zeros((h, w, 3), np.uint8)
    col, row = (x - x0) * S, (z - y - r0) * T
    top = np.clip(rgb * light[:, None], 0, 255).astype(np.uint8)
    south = np.clip(rgb * (np.where(glow, 1.0, 0.70) * light)[:, None], 0, 255).astype(np.uint8)
    for chunk in np.array_split(np.arange(len(x)), max(1, len(x) // 200000)):
        c, r = col[chunk], row[chunk]
        rr = np.concatenate([np.repeat((r + dr)[:, None], S, 1) for dr in range(2 * T)], 1)
        cc = np.concatenate([c[:, None] + np.arange(S)] * (2 * T), 1)
        px = np.concatenate([np.repeat(top[chunk][:, None], S * T, 1), np.repeat(south[chunk][:, None], S * T, 1)], 1)
        img[rr.ravel(), cc.ravel()] = px.reshape(-1, 3)
        if night:
            emit[rr.ravel(), cc.ravel()] = np.where(np.repeat(glow[chunk], 2 * S * T)[:, None], px.reshape(-1, 3), 0)
    pic = Image.fromarray(img)
    if night:
        e = Image.fromarray(emit)
        for radius, gain in ((3, 1.6), (12, 2.2)):
            halo = e.filter(ImageFilter.GaussianBlur(radius)).point(lambda v, g=gain: min(255, int(v * g)))
            pic = ImageChops.screen(pic, halo)
    return pic, lambda px, py, pz: ((px - x0) * S, (pz - py - r0) * T)


def card(tid, out, full):
    meta, palette, b = load(tid)
    time = meta.get("time", -1)
    night = 13000 <= time <= 23000
    pic, at = draw(palette, b, night)
    if full:
        pic.save(out / (tid + "-full.png"))
    # the road as one clear line, so the shape reads at card size
    k = 4
    line = Image.new("L", pic.size, 0)
    d = ImageDraw.Draw(line)
    pts = [at(s[0], s[1], s[2]) for s in meta["samples"][::k]]
    if meta["kind"] == "circuit":
        pts.append(pts[0])
    trace = meta["kind"] != "proving"
    if trace:
        d.line(pts, fill=255, width=9, joint="curve")
    box = Image.new("RGB", pic.size, (143, 209, 158))
    dark = Image.new("RGB", pic.size, (5, 6, 7))
    pic.paste(dark, (0, 0), line.filter(ImageFilter.MaxFilter(7)).point(lambda v: v * 2 // 3))
    pic.paste(box, (0, 0), line)
    if trace:
        g = next(g for g in meta["gates"] if g["kind"] == "start")
        s0 = min(meta["samples"], key=lambda s: abs(s[3] - g["s"]))
        gx, gz = (g["x0"] + g["x1"]) / 2, (g["z0"] + g["z1"]) / 2
        ux, uz = g["x0"] - gx, g["z0"] - gz
        n = (ux * ux + uz * uz) ** 0.5 / 18
        a, c = at(gx - ux / n, s0[1], gz - uz / n), at(gx + ux / n, s0[1], gz + uz / n)
        dr = ImageDraw.Draw(pic)
        dr.line([a, c], fill=(5, 6, 7), width=17)
        dr.line([a, c], fill=(233, 236, 239), width=9)
    # 16:9 round the track itself
    xs, ys = [p[0] for p in pts], [p[1] for p in pts]
    tip = b[np.argmax(b[:, 1])]                                      # the highest block is the landmark's tip: it stays in the picture
    ys.append(at(tip[0], tip[1], tip[2])[1] + 75)
    w, h = max(xs) - min(xs) + 190, max(ys) - min(ys) + 190
    w, h = max(w, h * 16 / 9), max(h, w * 9 / 16)
    cx, cy = (max(xs) + min(xs)) / 2, (max(ys) + min(ys)) / 2
    canvas = Image.new("RGB", (int(w), int(h)), (5, 6, 7))
    canvas.paste(pic, (int(w / 2 - cx), int(h / 2 - cy)))
    canvas.resize((640, 360), Image.LANCZOS).quantize(192, dither=Image.Dither.NONE).save(out / (tid + ".map.png"), optimize=True)
    print(out / (tid + ".map.png"))


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("ids", nargs="*")
    ap.add_argument("--out", type=pathlib.Path, default=ROOT / "race" / "tracks")
    ap.add_argument("--full", action="store_true")
    a = ap.parse_args()
    a.out.mkdir(parents=True, exist_ok=True)
    for tid in a.ids or sorted(p.name[:-10] for p in DUMP.glob("*.blocks.gz")):
        card(tid, a.out, a.full)


if __name__ == "__main__":
    main()
