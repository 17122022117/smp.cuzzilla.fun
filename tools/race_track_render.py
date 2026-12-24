#!/usr/bin/env python3
"""Top-down sheet of a race track (docs/RACING-PLAN.md § How tracks are built and tested).

Input: the generator's dump (BuiltTrack.toJson(), written by the headless track test into
smp/polish/build/race/<id>.json), optionally with the bot's lap in it ("bot": [[x, z, speed], ...]).
Output: a PNG with the road, kerbs (corners only; white edge lines elsewhere), run-off, barriers, chevron walls,
braking boards, line labels, pit lane, start/finish, sector lines, numbered checkpoints,
grid slots, reset poses, the bot's line coloured by speed, a scale bar and a legend.

    python3 tools/race_track_render.py <dump.json> <out.png> [--px N]

Pictures of tracks only (no car models), so they are safe to share; still, keep them out of git (scratchpad).
"""
import argparse
import json
import math
import sys

from PIL import Image, ImageDraw, ImageFont

COL = {
    ".": (24, 26, 30),        # nothing (void)
    ",": (70, 112, 58),       # ground (grass)
    "#": (92, 94, 100),       # road
    "k": (196, 52, 48),       # kerb
    "o": (186, 168, 132),     # run-off (gravel)
    "p": (80, 96, 128),       # pit lane
    "w": (235, 235, 235),     # pit wall
    "B": (245, 245, 245),     # barrier
}
BLOCK = {                     # top blocks the generator lays, by family
    "smooth_stone": (104, 106, 112), "stone_brick": (112, 112, 112), "polished_andesite": (120, 124, 124),
    "concrete": None, "red_concrete": (196, 52, 48), "red_nether_brick": (196, 52, 48), "white_concrete": (236, 236, 236),
    "smooth_quartz": (236, 236, 236), "black_concrete": (20, 20, 22), "polished_blackstone": (20, 20, 22),
    "yellow_concrete": (240, 196, 30), "gravel": (150, 140, 134), "andesite": (150, 140, 134), "grass_block": (96, 150, 60),
    "mossy_cobblestone": (96, 150, 60), "coarse_dirt": (122, 88, 60), "dirt": (122, 88, 60), "mud_brick": (122, 88, 60),
    "red_sand": (196, 104, 44), "red_sandstone": (196, 104, 44), "sand": (220, 206, 160), "sandstone": (220, 206, 160),
    "podzol": (100, 72, 40), "spruce": (100, 72, 40),
}


def block_colour(name):
    n = name[:-5] if name.endswith("_slab") else name
    if n in BLOCK and BLOCK[n]:
        return BLOCK[n]
    if n.endswith("_concrete"):
        return (160, 160, 160)
    return None


SECTOR = [(255, 214, 0), (0, 220, 255), (255, 90, 220), (140, 255, 90), (255, 150, 40)]


def font(size):
    for name in ("DejaVuSans-Bold.ttf", "/usr/share/fonts/TTF/DejaVuSans-Bold.ttf",
                 "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf", "/usr/share/fonts/noto/NotoSans-Bold.ttf"):
        try:
            return ImageFont.truetype(name, size)
        except OSError:
            continue
    return ImageFont.load_default()


def speed_colour(t):
    """0 (slow) blue → green → yellow → red (fast)."""
    t = max(0.0, min(1.0, t))
    stops = [(0.0, (40, 90, 255)), (0.35, (0, 210, 120)), (0.65, (255, 220, 0)), (1.0, (255, 40, 30))]
    for (a, ca), (b, cb) in zip(stops, stops[1:]):
        if t <= b:
            u = (t - a) / (b - a)
            return tuple(int(ca[i] + (cb[i] - ca[i]) * u) for i in range(3))
    return stops[-1][1]


def render(d, out, px=None):
    sx, sz = d["sizeX"], d["sizeZ"]
    if px is None:
        px = max(1, min(6, int(1800 / max(sx, sz))))
    head, legend_w = 70, 300
    W, H = sx * px + legend_w, sz * px + head
    img = Image.new("RGB", (W, H), (16, 17, 20))
    pix = img.load()
    rows, heights = d["rows"], d["heights"]
    tops, top_rows = d.get("tops", []), d.get("topRows")
    top_col = [block_colour(n) for n in tops]
    hs = [h for r in heights for h in r if h is not None]
    hmin, hmax = (min(hs), max(hs)) if hs else (0, 0)
    for z in range(sz):
        row, hrow = rows[z], heights[z]
        for x in range(sx):
            c = COL.get(row[x], (255, 0, 255))
            if top_rows and top_rows[z][x] != ".":
                tc = top_col[ord(top_rows[z][x]) - 65]
                if tc:
                    c = tc
            h = hrow[x]
            if h is not None and hmax > hmin:                 # higher = lighter
                f = 0.82 + 0.36 * (h - hmin) / (hmax - hmin)
                c = tuple(min(255, int(v * f)) for v in c)
            for dy in range(px):
                for dx in range(px):
                    pix[x * px + dx, head + z * px + dy] = c
    mx, mz = d["minX"], d["minZ"]
    # chevron walls (red/white barrier outside the tight corners) and braking boards (black, numbered)
    for (x, z, red) in d.get("chevrons", []):
        c = (210, 40, 36) if red else (250, 250, 250)
        for dy in range(px):
            for dx in range(px):
                pix[(x - mx) * px + dx, head + (z - mz) * px + dy] = c
    for b in d.get("boards", []) + d.get("labels", []):
        for (x, z) in b["cells"]:
            for dy in range(px):
                for dx in range(px):
                    pix[(x - mx) * px + dx, head + (z - mz) * px + dy] = (10, 10, 12)
    dr = ImageDraw.Draw(img)

    def P(x, z):
        return ((x - mx) * px, head + (z - mz) * px)

    f_small, f_mid, f_big = font(max(10, px * 3)), font(14), font(22)

    # the bot's line, coloured by speed
    bot = d.get("bot")
    if bot:
        vmax = max(b[2] for b in bot) or 1
        vmin = min(b[2] for b in bot)
        for a, b in zip(bot, bot[1:]):
            t = (a[2] - vmin) / max(1e-6, vmax - vmin)
            dr.line([P(a[0], a[1]), P(b[0], b[1])], fill=speed_colour(t), width=max(2, px))
    # pit lane line
    if d.get("pit"):
        line = d["pit"]["line"]
        for i in range(0, len(line) - 1, 4):
            dr.line([P(*line[i]), P(*line[min(i + 2, len(line) - 1)])], fill=(150, 190, 255), width=max(1, px // 2))
    # gates
    sector_no = 0
    # checkpoints first, then the lines that matter on top (a sector line often shares its spot with a checkpoint)
    order = {"checkpoint": 0, "line": 1, "sector": 2, "start": 3, "finish": 3}
    for g in sorted(d["gates"], key=lambda g: order.get(g["kind"], 0)):
        a, b = P(g["x0"], g["z0"]), P(g["x1"], g["z1"])
        k = g["kind"]
        if k in ("start", "finish"):
            n = 12
            for i in range(n):
                p0 = (a[0] + (b[0] - a[0]) * i / n, a[1] + (b[1] - a[1]) * i / n)
                p1 = (a[0] + (b[0] - a[0]) * (i + 1) / n, a[1] + (b[1] - a[1]) * (i + 1) / n)
                dr.line([p0, p1], fill=(0, 0, 0) if i % 2 else (255, 255, 255), width=max(3, px * 2))
            dr.text((b[0] + 4, b[1] - 8), "START/FINISH" if k == "start" and d["kind"] == "circuit" else k.upper(), font=f_mid, fill=(255, 255, 255))
        elif k == "sector":
            sector_no += 1
            dr.line([a, b], fill=SECTOR[(sector_no - 1) % len(SECTOR)], width=max(3, px * 2))
            label = "S%d | S%d" % (g["index"], g["index"] + 1)          # the line ends sector index, starts index + 1
            tw = dr.textlength(label, font=f_mid)
            dr.rectangle([b[0] + 2, b[1] - 10, b[0] + 8 + tw, b[1] + 8], fill=(20, 20, 24))
            dr.text((b[0] + 5, b[1] - 8), label, font=f_mid, fill=SECTOR[(sector_no - 1) % len(SECTOR)])
        elif k == "checkpoint":
            dr.line([a, b], fill=(255, 255, 255), width=1)
            dr.text((b[0] + 2, b[1] - 6), str(g["index"]), font=f_small, fill=(255, 255, 255))
        else:
            dr.line([a, b], fill=(255, 140, 0), width=max(2, px))
            dr.text((b[0] + 3, b[1] - 7), g["name"] or "line", font=f_mid, fill=(255, 160, 40))
    for b in d.get("boards", []):
        x, z = b["cells"][-1]
        dr.text(((x - mx) * px + px + 2, head + (z - mz) * px - 4), str(b["n"]), font=f_small, fill=(255, 255, 255))
    for b in d.get("labels", []):
        x, z = b["cells"][-1]
        dr.text(((x - mx) * px + px + 3, head + (z - mz) * px - 6), b["text"].replace("|", " "), font=f_mid, fill=(255, 255, 255))
    # grid slots: a car-sized box (2.4 × 5) facing its yaw, numbered
    for i, (x, y, z, yaw) in enumerate(d["grid"]):
        r = math.radians(yaw)
        fx, fz = -math.sin(r), math.cos(r)
        lx, lz = fz, -fx
        corners = []
        for (u, v) in ((-1.2, -1.0), (1.2, -1.0), (1.2, 4.0), (-1.2, 4.0)):
            corners.append(P(x + lx * u + fx * v, z + lz * u + fz * v))
        dr.polygon(corners, outline=(255, 255, 0), width=max(1, px // 2))
        cx, cz = P(x + fx * 1.5, z + fz * 1.5)
        dr.text((cx - 4, cz - 6), str(i + 1), font=f_small, fill=(255, 255, 0))
    # reset poses: little arrows
    for (x, y, z, yaw) in d["resets"]:
        r = math.radians(yaw)
        fx, fz = -math.sin(r), math.cos(r)
        dr.line([P(x, z), P(x + fx * 4, z + fz * 4)], fill=(120, 255, 255), width=max(1, px // 2))
        dr.ellipse([P(x, z)[0] - px, P(x, z)[1] - px, P(x, z)[0] + px, P(x, z)[1] + px], fill=(120, 255, 255))
    # markers
    for (x, z) in d.get("markers", []):
        p = P(x + 0.5, z + 0.5)
        dr.ellipse([p[0] - px, p[1] - px, p[0] + px, p[1] + px], fill=(255, 120, 0))
    # direction arrows every ~100 blocks on the centerline
    s = d["samples"]
    for i in range(0, len(s) - 4, 200):
        a, b = s[i], s[i + 4]
        p, q = P(a[0], a[2]), P(b[0], b[2])
        ang = math.atan2(q[1] - p[1], q[0] - p[0])
        tip = (p[0] + math.cos(ang) * 6 * px, p[1] + math.sin(ang) * 6 * px)
        l = (p[0] + math.cos(ang + 2.6) * 3 * px, p[1] + math.sin(ang + 2.6) * 3 * px)
        rr = (p[0] + math.cos(ang - 2.6) * 3 * px, p[1] + math.sin(ang - 2.6) * 3 * px)
        dr.polygon([tip, l, rr], fill=(255, 255, 255))

    # header, scale bar, legend
    dr.text((12, 10), "%s  (%s, %s)" % (d["name"], d["id"], d["kind"]), font=f_big, fill=(255, 255, 255))
    ys = [x[1] for x in s]
    info = "length %.0f blocks   %d blocks placed   height %.1f..%.1f   hash %s" % (d["length"], d["blocks"], min(ys), max(ys), d["hash"][:12])
    dr.text((12, 40), info, font=f_mid, fill=(200, 200, 200))
    bar = 50
    x0, y0 = 12, H - 20
    dr.rectangle([x0, y0, x0 + bar * px, y0 + 6], fill=(255, 255, 255))
    dr.text((x0, y0 - 18), "%d blocks" % bar, font=f_mid, fill=(255, 255, 255))
    lx = sx * px + 16
    ly = head
    items = [("road", COL["#"]), ("kerb", COL["k"]), ("run-off", COL["o"]), ("barrier / pit wall", COL["B"]),
             ("pit lane", COL["p"]), ("ground", COL[","]), ("sector line", SECTOR[0]), ("checkpoint", (255, 255, 255)),
             ("grid slot", (255, 255, 0)), ("reset pose", (120, 255, 255)), ("named line", (255, 140, 0)),
             ("chevron wall", (210, 40, 36)), ("braking board 3/2/1", (10, 10, 12))]
    for name, c in items:
        dr.rectangle([lx, ly, lx + 16, ly + 16], fill=c)
        dr.text((lx + 24, ly), name, font=f_mid, fill=(230, 230, 230))
        ly += 24
    if bot:
        ly += 8
        dr.text((lx, ly), "bot line by speed (b/s)", font=f_mid, fill=(230, 230, 230))
        ly += 22
        for i in range(200):
            dr.line([(lx + i, ly), (lx + i, ly + 12)], fill=speed_colour(i / 199))
        dr.text((lx, ly + 16), "%.0f" % vmin, font=f_mid, fill=(230, 230, 230))
        dr.text((lx + 175, ly + 16), "%.0f" % vmax, font=f_mid, fill=(230, 230, 230))
        ly += 40
        if d.get("botLabel"):
            for line in d["botLabel"].split("\n"):
                dr.text((lx, ly), line, font=f_mid, fill=(230, 230, 230))
                ly += 20
    if tops:
        ly += 8
        dr.text((lx, ly), "surfaces (top blocks):", font=f_mid, fill=(230, 230, 230))
        ly += 22
        seen = set()
        for n, c in zip(tops, top_col):
            base = n[:-5] if n.endswith("_slab") else n
            if c is None or base in seen:
                continue
            seen.add(base)
            dr.rectangle([lx, ly, lx + 16, ly + 16], fill=c)
            dr.text((lx + 24, ly), n, font=f_mid, fill=(230, 230, 230))
            ly += 22
    for line in d.get("notes", []):
        dr.text((lx, ly), line, font=f_mid, fill=(230, 230, 230))
        ly += 20
    img.save(out)
    return out


def main(argv):
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("dump")
    ap.add_argument("out")
    ap.add_argument("--px", type=int, default=None, help="pixels per block (default: fit 1800 px)")
    a = ap.parse_args(argv)
    with open(a.dump) as f:
        d = json.load(f)
    print(render(d, a.out, a.px))


if __name__ == "__main__":
    main(sys.argv[1:])
