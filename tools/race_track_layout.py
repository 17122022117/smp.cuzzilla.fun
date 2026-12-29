#!/usr/bin/env python3
"""Lays out a race track from straights and arcs and writes the centerline of race/tracks/<id>.yml.

    python3 tools/race_track_layout.py race/layouts/<id>.txt [race/tracks/<id>.yml]

A layout file has one command a line (# comments):
    start x z heading       heading in degrees: 0 = +x (east), 90 = +z (south); default 0 0 0
    S len [y=h] [w=n] [ro=l,r]     a straight; y: the road's height at its end (axis-parallel straights only: steps across a
                                   diagonal road are a jagged staircase), level for 15 blocks at both ends
    S len hump=h            a jump in the middle: h up over 4 h blocks, 4 level, h down over 4 h (off-road tracks; leave 40
                            straight blocks after it. Measured: docs/RACE-MAPS-PLAN.md)
    S ? ...                 circuits: a straight whose length closes the lap (exactly two, not parallel)
    R radius angle [w=n] [ro=l,r]  an arc to the right (L: to the left)
w (road width) and ro (run-off left, right) hold from there on: they are reached at the end of the command that sets them.
In the .yml everything up to the line "centerline:" is kept (hand-written), the points below it are replaced.
"""
import math
import pathlib
import sys

ARC = 4.0          # a point every this many blocks of arc
PIN = 4.0          # straights are pinned this far from both ends, so the spline doesn't swing into them
LEVEL = 15.0


def parse(path):
    pos, cmds = (0.0, 0.0, 0.0), []
    for no, line in enumerate(pathlib.Path(path).read_text().splitlines(), 1):
        line = line.split("#")[0].split()
        if not line:
            continue
        op, args = line[0], [a for a in line[1:] if "=" not in a]
        kw = dict(a.split("=", 1) for a in line[1:] if "=" in a)
        if op == "start":
            pos = tuple(float(a) for a in args)
            continue
        if op not in ("S", "L", "R") or set(kw) - {"y", "w", "ro", "hump"}:
            raise SystemExit("%s:%d: can't read %s" % (path, no, " ".join(line)))
        c = {"op": op, "no": no, "w": float(kw["w"]) if "w" in kw else None,
             "ro": tuple(float(v) for v in kw["ro"].split(",")) if "ro" in kw else None,
             "y": float(kw["y"]) if "y" in kw else None, "hump": float(kw.get("hump", 0))}
        if op == "S":
            c["len"] = None if args[0] == "?" else float(args[0])
        else:
            c["r"], c["ang"] = float(args[0]), float(args[1])
        cmds.append(c)
    return pos, cmds


def walk(pos, cmds, lens):
    """The end position for these straight lengths."""
    x, z, h = pos[0], pos[1], math.radians(pos[2])
    for c, n in zip(cmds, lens):
        if c["op"] == "S":
            x, z = x + math.cos(h) * n, z + math.sin(h) * n
        else:
            s = 1 if c["op"] == "R" else -1
            a = math.radians(c["ang"]) * s
            cx, cz = x - math.sin(h) * c["r"] * s, z + math.cos(h) * c["r"] * s
            h2 = h + a
            x, z, h = cx + math.sin(h2) * c["r"] * s, cz - math.cos(h2) * c["r"] * s, h2
    return x, z, math.degrees(h)


def solve(pos, cmds):
    lens = [c.get("len") if c["op"] == "S" else 0 for c in cmds]
    free = [i for i, c in enumerate(cmds) if c["op"] == "S" and c["len"] is None]
    if not free:
        return lens, False
    if len(free) != 2:
        raise SystemExit("a circuit needs exactly two 'S ?' straights, not %d" % len(free))
    for i in free:
        lens[i] = 0.0
    x, z, h = walk(pos, cmds, lens)
    if abs((h - pos[2] + 180) % 360 - 180) > 1e-6:
        raise SystemExit("the corners turn %.1f degrees more than whole laps" % ((h - pos[2] + 180) % 360 - 180))
    dirs = []
    for i in free:
        d = pos[2] + sum((1 if c["op"] == "R" else -1) * c["ang"] for c in cmds[:i] if c["op"] != "S")
        dirs.append((math.cos(math.radians(d)), math.sin(math.radians(d))))
    (ax, az), (bx, bz) = dirs
    det = ax * bz - az * bx
    if abs(det) < 0.05:
        raise SystemExit("the two closing straights are parallel")
    ex, ez = pos[0] - x, pos[1] - z
    a, b = (ex * bz - ez * bx) / det, (ax * ez - az * ex) / det
    print("closing straights: %.1f (line %d), %.1f (line %d)" % (a, cmds[free[0]]["no"], b, cmds[free[1]]["no"]))
    if a < 10 or b < 10:
        raise SystemExit("a closing straight is shorter than 10 blocks")
    lens[free[0]], lens[free[1]] = a, b
    return lens, True


def points(pos, cmds, lens, closed):
    x, z, h = pos[0], pos[1], math.radians(pos[2])
    w, ro, y = cmds[0]["w"] or 14.0, cmds[0]["ro"] or (8.0, 8.0), 0.0
    pts, total = [], 0.0

    def add(px, pz, py, pw, pr):
        if not pts or math.hypot(px - pts[-1][0], pz - pts[-1][1]) >= 2:
            pts.append((px, pz, py, pw, pr))

    add(x, z, y, w, ro)
    for c, n in zip(cmds, lens):
        w2, ro2, y2 = c["w"] or w, c["ro"] or ro, y if c["y"] is None else c["y"]

        def mix(t):
            return w + (w2 - w) * t, (ro[0] + (ro2[0] - ro[0]) * t, ro[1] + (ro2[1] - ro[1]) * t)
        if c["op"] == "S":
            if y2 != y and min(abs(math.sin(h)), abs(math.cos(h))) > 1e-6:
                raise SystemExit("line %d: a height change on a straight that isn't along an axis" % c["no"])
            at = [PIN, n - PIN] + ([LEVEL, n - LEVEL] if y2 != y else [])
            k = max(1, round((n - 2 * LEVEL) / 25))
            at += [LEVEL + (n - 2 * LEVEL) * i / k for i in range(1, k)] if n > 2 * LEVEL + 10 else []
            up = {}
            if c["hump"]:
                m, run = n / 2, 4 * c["hump"]
                up = {m - 22 - run: 0, m - 2 - run: 0, m - 2: c["hump"], m + 2: c["hump"], m + 2 + run: 0, m + 22 + run: 0}
                if y2 != y or m - 22 - run < PIN:
                    raise SystemExit("line %d: a hump needs a level straight of %.0f blocks or more" % (c["no"], 2 * (run + 22 + PIN)))
                at = [PIN, n - PIN] + list(up)
            for d in sorted(set(round(a, 3) for a in at if 2 <= a <= n - 2)):
                t = max(0.0, min(1.0, (d - LEVEL) / max(1e-9, n - 2 * LEVEL))) if y2 != y else 0
                pw, pr = mix(d / n)
                add(x + math.cos(h) * d, z + math.sin(h) * d, y + (y2 - y) * t + up.get(d, 0), pw, pr)
            x, z = x + math.cos(h) * n, z + math.sin(h) * n
            total += n
            add(x, z, y2, w2, ro2)
        else:
            s = 1 if c["op"] == "R" else -1
            a, r = math.radians(c["ang"]), c["r"]
            cx, cz = x - math.sin(h) * r * s, z + math.cos(h) * r * s
            k = max(3, round(a * r / ARC))
            for i in range(1, k + 1):
                q = h + s * a * i / k
                pw, pr = mix(min(1.0, i / k * 2) if c["ro"] or c["w"] else 1.0)
                add(cx + math.sin(q) * r * s, cz - math.cos(q) * r * s, y, pw, pr)
            h += s * a
            x, z = cx + math.sin(h) * r * s, cz - math.cos(h) * r * s
            total += a * r
        w, ro, y = w2, ro2, y2
    if closed:
        while math.hypot(pts[-1][0] - pts[0][0], pts[-1][1] - pts[0][1]) < 2:
            pts.pop()
        if y != 0:
            raise SystemExit("the lap ends at height %.1f, not 0" % y)
    return pts, total


def num(v):
    s = "%.2f" % v
    s = s.rstrip("0").rstrip(".")
    return "0" if s in ("-0", "") else s


def rows(pts):
    out, last = [], (None, None, None)
    for x, z, y, w, ro in pts:
        r = "[%s, %s]" % (num(ro[0]), num(ro[1]))
        cur = (num(y), num(w), r)
        keys = "".join(", %s: %s" % (k, v) for k, v, o in zip(("y", "w", "ro"), cur, last) if v != o)
        out.append("  - {x: %s, z: %s%s}" % (num(x), num(z), keys))
        last = cur
    return out


def main(argv):
    layout = pathlib.Path(argv[0])
    yml = pathlib.Path(argv[1]) if len(argv) > 1 else layout.parent.parent / "tracks" / (layout.stem + ".yml")
    pos, cmds = parse(layout)
    lens, closed = solve(pos, cmds)
    pts, total = points(pos, cmds, lens, closed)
    xs, zs = [p[0] for p in pts], [p[1] for p in pts]
    print("%s: %.0f blocks, %d points, x %.0f..%.0f, z %.0f..%.0f (%.0f x %.0f)" % (
        layout.stem, total, len(pts), min(xs), max(xs), min(zs), max(zs), max(xs) - min(xs), max(zs) - min(zs)))
    d = 0.0
    for c, n in zip(cmds, lens):            # where each command starts, for scenery and sectors
        n = n if c["op"] == "S" else math.radians(c["ang"]) * c["r"]
        print("  %6.0f  %s %s" % (d, c["op"], "%.0f" % n if c["op"] == "S" else "r%.0f %.0f deg (%.0f)" % (c["r"], c["ang"], n)))
        d += n
    head = yml.read_text().split("\ncenterline:\n")[0]
    yml.write_text(head + "\ncenterline:\n" + "\n".join(rows(pts)) + "\n")


if __name__ == "__main__":
    main(sys.argv[1:])
