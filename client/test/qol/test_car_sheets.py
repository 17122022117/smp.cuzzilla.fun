"""Every car from every side (docs/CARS-PLAN.md § Client): eight sides, above, below, from every seat, doors open, lamps at
night, every paint, near and far; plus checks a computer can make: nothing missing or see-through, the size on screen is
the pack's, nothing flickers when the camera moves by a hair. For eyes, so the sheets only run when asked:

    SMP_SHEETS=all SMP_GPU=1 SMP_SITE=... .venv/bin/python -m pytest -q qol/test_car_sheets.py
    SMP_SHEETS=diplomat,quad ... ; SMP_CAR_PACKS=1 adds the shader pack sheets

The pictures show the private pack: they stay in the stack folder (gitignored), never commit them.
"""
import json
import sys
import io
import math
import os

import numpy as np
import pytest
from PIL import Image

from car_sheets import FOV, VIEW, Lab, changed, flicker, magenta, orbit, project
from gun_sheets import grid
from qol_fixtures import GROUND, PLAYERS
from stack import SMP, STACK

WANT = os.environ.get("SMP_SHEETS", "")
GEOMETRY = SMP / "smp/private/cars-geometry.json"
CARS = list(json.loads(GEOMETRY.read_text())["cars"]) if GEOMETRY.exists() else []
pytestmark = [pytest.mark.skipif(not WANT, reason="SMP_SHEETS not set"),
              pytest.mark.skipif(not GEOMETRY.exists(), reason="no car pack here (tools/cars_pack.py, private)")]
PICK = [c for c in CARS if WANT == "all" or c in WANT.split(",")]
A = PLAYERS[0][1]
X, Z = 900.5, 400.5
OUT = STACK / "shots" / "cars"
PACKS = ["MakeUp-UltraFast-9.6b.zip", "ComplementaryReimagined_r5.10.zip", "miniature-shader-2.19.zip"]
THREE = ["diplomat", "quad", "longhauler"]
SW, SH = 480, 270


@pytest.fixture(scope="module")
def geometry():
    return json.loads(GEOMETRY.read_text())["cars"]


@pytest.fixture(scope="module")
def lab(qol):
    p = qol.player(A)
    p.close_any_screen()
    # an open, plain place: light grey ground, nothing else in sight
    qol.con.run(f"gamemode spectator {A}")
    qol.con.run(f"tp {A} {X} {GROUND + 4} {Z}")
    qol.scene.clear_area(int(X), int(Z), r=24)
    for dx in (-32, 0):
        for dz in (-32, 0):
            qol.con.run(f"fill {int(X) + dx} {GROUND - 1} {int(Z) + dz} {int(X) + dx + 31} {GROUND - 1} {int(Z) + dz + 31} light_gray_concrete")
    for rule in ("advance_time", "advance_weather", "spawn_mobs"):
        qol.con.run(f"gamerule {rule} false")
    qol.con.run("weather clear")
    qol.con.run("time set 5000")
    p.grab()
    p.page.keyboard.press("F1")
    p.page.wait_for_timeout(1500)
    return Lab(qol, p)


def ground(g):
    """How high the model's origin (the rear axle) is over the ground when it stands on its wheels."""
    return max(w["radius"] - w["pos"][1] for w in g["wheels"])


def stand(car, g, **more):
    """A car on the ground, its middle at X Z."""
    mid = (g["bbox"]["min"][2] + g["bbox"]["max"][2]) / 2
    return {"car": car, "at": [X, GROUND + ground(g), Z - mid], **more}


def middle(g):
    return (X, GROUND + ground(g) + (g["bbox"]["min"][1] + g["bbox"]["max"][1]) / 2, Z)


def size(g):
    return max(b - a for a, b in zip(g["bbox"]["min"], g["bbox"]["max"]))


@pytest.mark.parametrize("car", PICK)
def test_all_sides(lab, geometry, car):
    g = geometry[car]
    c, d = middle(g), size(g) * 1.05 + 0.6
    shots = []
    lab.show(time=0)
    views = [(f"{y}", orbit(c, d, y, 18), c) for y in range(0, 360, 45)] + [("above", orbit(c, d * 1.2, 1, 88), c)]
    for name, eye, at in views:
        lab.look(eye, at)
        empty = lab.shot()
        st = lab.show(stand(car, g), time=0)
        im = lab.shot()
        lab.show(time=0)
        assert magenta(im) == 0, f"{car} {name}: missing texture"
        assert st["shadows"] > 0, f"{car} {name}: no ground shadow ({st['shadowsSkipped']} skipped)"
        assert changed(im, empty).mean() > 0.03, f"{car} {name}: hardly anything drawn"
        shots.append((f"{car} {name}", im.resize((SW, SH))))
    # below: the car hangs in the air
    up = 6
    high = stand(car, g)
    high["at"][1] += up
    at = (c[0], c[1] + up, c[2])
    lab.show(high, time=0)
    for name, pitch in (("below", -80), ("below, side", -35)):
        lab.look(orbit(at, d if pitch > -70 else d * 1.1, 60, pitch), at)
        im = lab.shot()
        assert magenta(im) == 0
        shots.append((f"{car} {name}", im.resize((SW, SH))))
    # far away: 16 and 64 blocks (2 blocks: close to the nose); an armour stand beside it fogs as an entity does
    lab.show(stand(car, g), time=0)
    lab.qol.con.run(f"summon armor_stand {X + size(g) / 2 + 1.5} {GROUND} {Z} {{NoGravity:1b,Tags:[\"carlab\"]}}")
    for dist in (2, 16, 64):
        nose = (X, c[1], Z + (g["bbox"]["max"][2] - g["bbox"]["min"][2]) / 2)
        lab.look(orbit(nose if dist == 2 else c, dist, 30, 12), nose if dist == 2 else c)
        im = lab.shot()
        if dist == 64:
            im = im.crop((VIEW[0] // 2 - 120, VIEW[1] // 2 - 68, VIEW[0] // 2 + 120, VIEW[1] // 2 + 67))
        shots.append((f"{car} from {dist} blocks" + (" (cut out)" if dist == 64 else ""), im.resize((SW, SH))))
    lab.qol.con.run("kill @e[tag=carlab]")
    grid(shots, OUT / f"{car}-sides.png", 4, SW, SH)


@pytest.mark.parametrize("car", PICK)
def test_size_is_the_packs(lab, geometry, car):
    """From the side and from the front the car's outline is as wide and high as the pack says (cars-geometry.json): between
    the box seen at its far face and the whole box (yellow and green on the picture; magenta is the car)."""
    g = geometry[car]
    c, lo, hi = middle(g), g["bbox"]["min"], g["bbox"]["max"]
    up = 8                                      # in the air, so its shadow isn't measured with it
    at = (c[0], c[1] + up, c[2])
    for yaw, across in ((90, 2), (0, 0)):
        eye = orbit(at, 14, yaw, 0)
        lab.show(time=0)
        lab.look(eye, at)
        empty = lab.shot()
        s = stand(car, g)
        s["at"][1] += up
        lab.show(s, time=0)
        im = lab.shot()
        lab.show(time=0)
        empty2 = lab.shot()
        # what the car changed, and not what changed anyway (clouds drift)
        m = changed(im, empty, 10) & changed(im, empty2, 10) & ~changed(empty, empty2, 6)
        rows, cols = m.sum(1), m.sum(0)
        ys, xs = np.nonzero(rows)[0], np.nonzero(cols)[0]      # (an aerial is one pixel wide)
        x0, y0, z0 = X, s["at"][1], s["at"][2]
        corners = [(x0 + (hi if i & 1 else lo)[0], y0 + (hi if i & 2 else lo)[1], z0 + (hi if i & 4 else lo)[2]) for i in range(8)]
        px = project(corners, eye, at)
        w, h = np.ptp(px[:, 0]), np.ptp(px[:, 1])
        got_w, got_h = xs[-1] - xs[0] + 1, ys[-1] - ys[0] + 1
        from PIL import ImageDraw
        pic = im.copy()
        dr = ImageDraw.Draw(pic)
        dr.rectangle([xs[0], ys[0], xs[-1], ys[-1]], outline=(255, 0, 255))
        dr.rectangle([px[:, 0].min(), px[:, 1].min(), px[:, 0].max(), px[:, 1].max()], outline=(0, 255, 0))
        pic.save(OUT / f"{car}-size-{yaw}.png")
        if yaw == 90:
            # the scale, unambiguously: the wheelbase in pixels against the pack's wheel positions. The car hangs in the
            # air, so its lowest 3 pixel rows are the tyres' bottoms: two clusters, front and rear, under the axles.
            low = m[max(ys[-1] - 2, 0):ys[-1] + 1].any(axis=0)
            runs, start = [], None
            for xcol in range(len(low) + 1):
                on = xcol < len(low) and low[xcol]
                if on and start is None:
                    start = xcol
                elif not on and start is not None:
                    runs.append([start, xcol - 1])
                    start = None
            merged = []
            for r in runs:                                     # (a tread's gaps are no gap between wheels)
                if merged and r[0] - merged[-1][1] <= 4:
                    merged[-1][1] = r[1]
                else:
                    merged.append(r)
            merged = [r for r in merged if r[1] - r[0] >= 3]   # the front-most and rear-most axles (trucks have three)
            merged = [merged[0], merged[-1]] if len(merged) >= 2 else merged
            zs = [w["pos"][2] for w in g["wheels"]]
            # the tyres we see are the near side's, nearer than the car's middle
            near = max(w["pos"][0] for w in g["wheels"]) if eye[0] > X else min(w["pos"][0] for w in g["wheels"])
            wp = project([(x0 + near, y0 + g["wheels"][0]["pos"][1], z0 + z) for z in (min(zs), max(zs))], eye, at)
            want_base = abs(wp[1, 0] - wp[0, 0])
            mids = [(r[0] + r[1]) / 2 for r in merged]
            got_base = abs(mids[1] - mids[0]) if len(mids) == 2 else 0
            if mids:
                dr.line([(mids[0], ys[-1] + 2), (mids[-1], ys[-1] + 2)], fill=(255, 255, 0), width=2)
            dr.line([(wp[0, 0], ys[-1] + 6), (wp[1, 0], ys[-1] + 6)], fill=(0, 255, 255), width=2)
            pic.save(OUT / f"{car}-size-{yaw}.png")
            assert abs(got_base - want_base) <= 0.04 * want_base, \
                f"{car}: wheelbase {got_base:.0f} px, the pack's wheels are {want_base:.0f} px apart"
        # The pack's box is what is drawn at rest, so the outline lies between the box seen at its far face (the widest
        # and highest parts are somewhere in the box, so no further off than that face: the outline is at least that big)
        # and the box's whole outline (at most that big). Exact bounds, from the side and from ahead.
        axis = 0 if yaw == 90 else 2                     # the eye looks along this axis (from its + side)
        far = [p for p in corners if abs(p[axis] - (x0 + lo[0] if axis == 0 else z0 + lo[2])) < 1e-6]
        fp = project(far, eye, at)
        fw, fh = np.ptp(fp[:, 0]), np.ptp(fp[:, 1])
        dr.rectangle([fp[:, 0].min(), fp[:, 1].min(), fp[:, 0].max(), fp[:, 1].max()], outline=(255, 255, 0))
        pic.save(OUT / f"{car}-size-{yaw}.png")
        assert fw - 2 <= got_w <= w + 4 and fh - 2 <= got_h <= h + 4, \
            f"{car} from {yaw}: {got_w} x {got_h} px, the pack's box {fw:.0f}..{w:.0f} x {fh:.0f}..{h:.0f}"


@pytest.mark.parametrize("car", PICK)
def test_inside_doors_and_paints(lab, geometry, car):
    g = geometry[car]
    c, d = middle(g), size(g) * 1.05 + 0.6
    s = lab.show(stand(car, g), time=0)
    shots = []
    for i, eye in enumerate(s["on"]["1"]["eyes"]):
        if eye is None:
            continue                                             # an empty slot (no seat in it)
        for name, yaw, pitch in (("ahead", 0, 12), ("down at the dash", 0, 40), ("left", -90, 10), ("back", 180, 10)):
            lab.turn(eye, yaw, pitch)
            im = lab.shot()
            assert magenta(im) == 0
            shots.append((f"{car} seat {i + 1}, {name}", im.resize((SW, SH))))
            if name == "ahead":
                bright = (np.asarray(im, int).sum(axis=2) > 450).mean()
                assert bright > 0.05, f"{car} seat {i + 1}: the eye sees no daylight ahead ({bright:.3f}): inside the body?"
    doors = ["door_l", "door_r", "door_fl", "door_fr", "door_rl", "door_rr", "door_hood", "door_trunk", "door_hatch",
             "door_tailgate", "door_tailgate_8"]
    lab.show(stand(car, g, switches={k: 1 for k in doors}))      # the clock runs: they swing open
    lab.page.wait_for_timeout(2500)
    for yaw in (40, 140, 220, 320):
        lab.look(orbit(c, d, yaw, 25), c)
        shots.append((f"{car} open, {yaw}", lab.shot().resize((SW, SH))))
    grid(shots, OUT / f"{car}-inside.png", 4, SW, SH)

    index = json.loads((SMP_SITE() / "smp-cars/assets/smpcars/index.json").read_text())
    paints = [v["paint"] for v in next(x for x in index["cars"] if x["id"] == car)["variants"]]
    shots, seen = [], []
    lab.look(orbit(c, d, 40, 18), c)
    for p in paints:
        lab.show(stand(car, g, paint=p), time=0)
        im = lab.shot()
        assert magenta(im) == 0, p
        seen.append(im)
        shots.append((f"{car} {p}", im.resize((SW, SH))))
    lab.show(stand(car, g, paint=paints[0], vars={"wrecked": True}, health=0), time=0)
    lab.page.wait_for_timeout(1500)
    shots.append((f"{car} wrecked", lab.shot().resize((SW, SH))))
    lab.show(stand(car, g, health=0.25))
    lab.page.wait_for_timeout(3000)
    shots.append((f"{car} a quarter of its health", lab.shot().resize((SW, SH))))
    grid(shots, OUT / f"{car}-paints.png", 5, SW, SH)
    for i in range(1, len(seen)):
        assert changed(seen[i], seen[0], 8).mean() > 0.005, f"{paints[i]} looks like {paints[0]}"


def SMP_SITE():
    from conftest import SITE
    return SITE


def _colours(im, ref):
    """Pixels the lamps added over `ref`: (white, red, amber) counts."""
    a, o = np.asarray(im, int), np.asarray(ref, int)
    up = (a - o).max(axis=2) > 60
    r, g, b = a[..., 0], a[..., 1], a[..., 2]
    white = up & (b > 170) & (r > 170) & (g > 170)
    red = up & (r > 120) & (g < r * 0.55) & (b < r * 0.55)
    amber = up & (r > 170) & (g > r * 0.45) & (g < r * 0.85) & (b < r * 0.45)     # (warmly lit road is paler)
    return int(white.sum()), int(red.sum()), int(amber.sum())


def _lamp(car, colour, front):
    """Whether the car's pack has a lamp of this colour facing ahead (front) or behind that isn't a turn signal (amber
    ahead counts only when the headlights switch it)."""
    import zipfile
    with zipfile.ZipFile(STACK.parent.parent / "cars" / "smp-cars.zip") as z:
        j = json.loads(z.read(f"assets/smpcars/cars/{car}/car.json"))
    for light in j.get("lights") or []:
        rgb = [int(light.get("color", "FFFFFF")[i:i + 2], 16) for i in (0, 2, 4)]
        kind = "white" if min(rgb) > 150 else "amber" if rgb[0] > 200 and 80 < rgb[1] < 200 and rgb[2] < 80 else "red"
        if kind != colour:
            continue
        vars_ = {op.get("var") for op in light.get("brightness") or []}
        if colour == "amber" and "headlight" not in vars_:
            continue
        if any((c.get("axis") or [0, 0, 0])[2] * (1 if front else -1) > 0.5 for c in light.get("components") or []):
            return True
    return False


def _lights(car):
    import zipfile
    with zipfile.ZipFile(STACK.parent.parent / "cars" / "smp-cars.zip") as z:
        return json.loads(z.read(f"assets/smpcars/cars/{car}/car.json")).get("lights") or []


def _kind(light):
    rgb = [int(light.get("color", "FFFFFF")[i:i + 2], 16) for i in (0, 2, 4)]
    return "white" if min(rgb) > 150 else "amber" if rgb[0] > 200 and 80 < rgb[1] < 200 and rgb[2] < 80 else "red"


def _signal(car, colour, front):
    """Whether a turn signal lamp of this colour faces ahead (front) or behind, by the pack."""
    for light in _lights(car):
        vars_ = {op.get("var") for op in light.get("brightness") or []}
        if _kind(light) == colour and vars_ & {"left_turn_signal", "right_turn_signal"} and \
                any((c.get("axis") or [0, 0, 0])[2] * (1 if front else -1) > 0.5 for c in light.get("components") or []):
            return True
    return False


def _amber_with_lights(car):
    """Whether an amber lamp comes on with the headlights (marker lamps), by the pack."""
    return any(_kind(l) == "amber" and "headlight" in {op.get("var") for op in l.get("brightness") or []} for l in _lights(car))


_SCENES = {}


def _rest_scene(car):
    """The car at rest by the pack tool (cars_pack.scene): every drawn triangle in model space with its object, kind,
    texture layer and UVs; the masks' left-out triangles dropped. Cached per car."""
    if car in _SCENES:
        return _SCENES[car]
    import base64
    import zipfile
    sys.path.insert(0, str(STACK.parent.parent.parent / "tools"))
    import cars_pack
    with zipfile.ZipFile(STACK.parent.parent / "cars" / "smp-cars.zip") as z:
        read = lambda p: z.read(f"assets/smpcars/{p}")
        j = json.loads(read(f"cars/{car}/car.json"))
        body = cars_pack.mesh_from_bin(j["mesh"]["objects"], read(j["mesh"]["bin"]))
        parts = {k: cars_pack.mesh_from_bin(p["mesh"]["objects"], read(p["mesh"]["bin"])) for k, p in j["parts"].items()}
        paint = [np.asarray(Image.open(io.BytesIO(read(j["variants"][0]["textures"][0]))).convert("RGBA"))]
    on = {v: 1.0 for v in j["initial"] if not v.startswith("door_")}
    tris = []
    for w in cars_pack.scene(j, body, parts, on):
        n = len(w["P"])
        layer = np.zeros(n, int)
        if w["src"] == "body":
            head = j["mesh"]["objects"].get(w["obj"], {})
            acc = 0
            for li, cnt in enumerate(head.get("layers") or []):
                layer[acc:acc + cnt] = li
                acc += cnt
        keep = np.ones(n, bool)
        if w["src"] == "body":                          # a mask is per texture: the paint's first, as the car wears at rest
            for entry in (j.get("masks") or {}).get(w["obj"]) or []:
                if j["variants"][0]["textures"][0] in entry["textures"]:
                    bits = np.unpackbits(np.frombuffer(base64.b64decode(entry["drawn"]), np.uint8), bitorder="little")
                    keep &= np.r_[bits, np.zeros(max(0, n - len(bits)), np.uint8)][:n].astype(bool)
        tris.append({"obj": w["obj"], "src": w["src"], "kind": w["kind"], "P": w["P"][keep], "UV": w["UV"][keep],
                     "layer": layer[keep], "tex": w["tex"]})
    _SCENES[car] = (j, tris, paint)
    return _SCENES[car]


_PART_TEX = {}


def _part_tex(path):
    """A part's own texture (RGBA), by its pack path; None if it isn't in the pack."""
    if path not in _PART_TEX:
        import zipfile
        with zipfile.ZipFile(STACK.parent.parent / "cars" / "smp-cars.zip") as z:
            try:
                _PART_TEX[path] = np.asarray(Image.open(io.BytesIO(z.read(f"assets/smpcars/{path}"))).convert("RGBA"))
            except KeyError:
                _PART_TEX[path] = None
    return _PART_TEX[path]


def _texel_lit(rgba, kind, emissive):
    """Whether texels show as this lamp colour when the lamp is lit (the same classes as _colours): an emissive lamp
    lights every opaque texel in its colour; a plain one shows its own texture at full brightness."""
    r, g, b, a = (rgba[..., i].astype(int) for i in range(4))
    solid = a >= 26
    if emissive:
        return solid
    if kind == "white":
        return solid & (r > 170) & (g > 170) & (b > 170)
    if kind == "red":
        return solid & (r > 120) & (g < r * 0.55) & (b < r * 0.55)
    return solid & (r > 170) & (g > r * 0.45) & (g < r * 0.85) & (b < r * 0.45)


def _lamp_px(car, g, names, eye, at):
    """How many pixels of the lamp objects `names` light up on screen from `eye`: their lens triangles facing the eye,
    sampled, counting only samples on texels that show the lamp's colour when lit (the pack's own texture) and that the
    car's other drawn, solid triangles don't hide from the eye. The bar a lit lamp is held to."""
    j, tris, paint = _rest_scene(car)
    lights = {l.get("object"): l for l in j.get("lights") or []}
    o = np.asarray(stand(car, g)["at"], float)
    e = np.asarray(eye, float)
    occ = [t for t in tris if t["kind"] not in ("translucent", "window", "glass") and len(t["P"])]
    O = np.concatenate([t["P"] for t in occ]) + o if occ else np.zeros((0, 3, 3))
    owner = np.concatenate([[t["obj"]] * len(t["P"]) for t in occ]) if occ else np.zeros(0, object)
    OUV = np.concatenate([t["UV"] for t in occ]) if occ else np.zeros((0, 3, 2))
    otex = np.concatenate([[t["tex"] or ""] * len(t["P"]) for t in occ]) if occ else np.zeros(0, object)
    k = 6
    bary = np.array([(i / k, jj / k) for i in range(k + 1) for jj in range(k + 1 - i)])
    bary = np.c_[1 - bary.sum(1), bary]
    total = 0.0
    for t in tris:
        if t["obj"] not in names or t["src"] != "body" or not len(t["P"]):
            continue
        light = lights.get(t["obj"], {})
        kind = _kind(light) if light else "white"
        P = t["P"] + o
        n = np.cross(P[:, 1] - P[:, 0], P[:, 2] - P[:, 0])
        facing = (n * (e - P[:, 0])).sum(1) > 0
        for ti in np.nonzero(facing)[0]:
            tex = paint[0]                                 # (every decal layer wears the paint's texture: § Pack)
            pts = bary @ P[ti]
            uv = bary @ t["UV"][ti]
            h, w = tex.shape[:2]
            tx = np.clip((uv[:, 0] % 1) * w, 0, w - 1).astype(int)
            ty = np.clip((1 - uv[:, 1] % 1) * h, 0, h - 1).astype(int)   # stored v is OBJ's, bottom up (tri_drawn)
            lit = _texel_lit(tex[ty, tx], kind, bool(light.get("emissive")))
            if not lit.any():
                continue
            seen = lit.copy()
            others = owner != t["obj"]
            A, B, C = O[others, 0], O[others, 1], O[others, 2]
            UVo, To = OUV[others], otex[others]
            for si in np.nonzero(lit)[0]:
                d = e - pts[si]
                dist = np.linalg.norm(d)
                d /= dist
                e1, e2 = B - A, C - A                          # Moller-Trumbore, every occluder at once
                pv = np.cross(d, e2)
                det = (e1 * pv).sum(1)
                ok = np.abs(det) > 1e-12
                inv = np.where(ok, 1 / np.where(ok, det, 1), 0)
                tv = pts[si] - A
                u = (tv * pv).sum(1) * inv
                qv = np.cross(tv, e1)
                v = (d * qv).sum(1) * inv
                tt = (e2 * qv).sum(1) * inv
                hit = np.nonzero(ok & (u >= 0) & (v >= 0) & (u + v <= 1) & (tt > 2e-3) & (tt < dist))[0]   # (flush: not hidden)
                for hi in hit:                                 # hidden only where the occluder's texel is drawn (cut-out)
                    huv = (1 - u[hi] - v[hi]) * UVo[hi, 0] + u[hi] * UVo[hi, 1] + v[hi] * UVo[hi, 2]
                    otx = paint[0] if not To[hi] else _part_tex(To[hi])
                    if otx is None:
                        seen[si] = False
                        break
                    oh, ow = otx.shape[:2]
                    if otx[int(np.clip((1 - huv[1] % 1) * oh, 0, oh - 1)), int(np.clip((huv[0] % 1) * ow, 0, ow - 1)), 3] >= 26:
                        seen[si] = False
                        break
            p2 = project(P[ti], eye, at)
            area = abs((p2[1, 0] - p2[0, 0]) * (p2[2, 1] - p2[0, 1]) - (p2[1, 1] - p2[0, 1]) * (p2[2, 0] - p2[0, 0])) / 2
            total += area * seen.sum() / len(bary)
    return total


def _lamp_names(car, colour=None, var=None, front=None):
    """The light objects of the pack with this colour, lit by this variable, facing ahead (front) or behind."""
    out = []
    for light in _lights(car):
        vars_ = {op.get("var") for op in light.get("brightness") or []}
        faces = [(c.get("axis") or [0, 0, 0])[2] for c in light.get("components") or []]
        if (colour is None or _kind(light) == colour) and (var is None or var in vars_) and \
                (front is None or any(f * (1 if front else -1) > 0.5 for f in faces)):
            out.append(light.get("object") or light.get("name"))
    return out


@pytest.mark.parametrize("car", PICK)
def test_lamps_at_night(lab, geometry, car):
    """Every lamp state at night, each picture checked for the lamps it names (white ahead only with the headlights,
    red behind, more red braking, white behind reversing, amber only with a signal), and the light on the road from
    above: ahead of the car, at four headings."""
    g = geometry[car]
    c, d = middle(g), size(g) * 1.05 + 1.5
    lab.qol.con.run("time set 18000")
    try:
        lab.page.wait_for_timeout(2500)
        on = {"running": True, "rpm": 900}
        looks = [("off", 30, {}), ("off", 200, {}), ("headlights", 30, {**on, "headlight": True}),
                 ("headlights", 335, {**on, "headlight": True}), ("tail lights", 200, {**on, "headlight": True}),
                 ("braking", 200, {**on, "headlight": True, "brake": 1}), ("reversing", 200, {**on, "gear": -1}),
                 ("left signal", 30, {**on, "leftSignal": True}), ("both signals", 200, {**on, "leftSignal": True, "rightSignal": True})]
        # the left signal from where its lens shows most (a lens on the far corner can't be judged from the near side)
        left = _lamp_names(car, "amber", "left_turn_signal")
        sig = max((0, 30, 60, 90, 120, 330), key=lambda y: _lamp_px(car, g, left, orbit(c, d, y, 14), c)) if left else 30
        if sig != 30:
            looks = [lk if lk[0] != "left signal" else ("left signal", sig, lk[2]) for lk in looks] + [("off", sig, {})]
            looks.sort(key=lambda lk: lk[0] != "off")
        shots, seen = [], {}
        for name, yaw, v in looks:
            best = None
            for t in ((0, 4, 8, 12, 16, 24, 32) if "signal" in name else (0,)):   # a blinker: its brightest moment
                lab.show(stand(car, g, vars=v), time=1000 + t)
                lab.look(orbit(c, d, yaw, 14), c)
                lab.page.wait_for_timeout(700)               # light blocks relight the road
                im = lab.shot()
                if best is None or _colours(im, seen.get(("off", 30 if yaw < 90 or yaw > 270 else 200), im))[2] > \
                        _colours(best, seen.get(("off", 30 if yaw < 90 or yaw > 270 else 200), best))[2]:
                    best = im
            assert magenta(best) == 0
            seen[name, yaw] = best
            ref = seen.get(("off", 30 if yaw < 90 or yaw > 270 else 200), best)
            w, rd, am = _colours(best, ref)
            shots.append((f"{car} {name} (white {w}, red {rd}, amber {am})", best.resize((SW, SH))))
        ref = lambda y: seen["off", y] if ("off", y) in seen else seen["off", 30 if y < 90 or y > 270 else 200]
        k = {key: _colours(im, ref(key[1])) for key, im in seen.items()}
        lens = lambda names, y: _lamp_px(car, g, names, orbit(c, d, y, 14), c)
        problems = []
        want = lambda ok, what: ok or problems.append(what)
        want(k["headlights", 30][0] > 150 and k["headlights", 335][0] > 150, "headlights: no white lamps ahead")
        want(k["left signal", sig][0] < k["headlights", 30][0] * 0.3, "a signal alone shows headlights")
        # a lit lamp shows on at least 30 % of the lit texels of its lens that the eye can see (grazing edges, the glare's
        # white core); a lens the bodywork hides still has to show (its flare), 8 px at least
        want(k["left signal", sig][2] > max(8, 0.3 * lens(left, sig)), f"left signal from {sig}: no amber "
             f"({k['left signal', sig][2]} px, lens {lens(left, sig):.0f})")
        if _signal(car, "amber", front=False):         # (some cars signal behind in red: the tail lamps blink)
            want(k["both signals", 200][2] > 15, "both signals: no amber behind")
        else:
            want(k["both signals", 200][1] > k["off", 200][1] + 40, "both signals: nothing blinks behind")
        # (no amber check ahead with the headlights on: their light blocks light the car's own amber lenses; which lamps
        # are lit is checked against the pack itself in CarLab states())
        if not _amber_with_lights(car):                 # (a truck's amber roof markers come on with the headlights)
            want(k["tail lights", 200][2] < 15, "amber behind without a signal")
        want(k["tail lights", 200][1] > 40, "tail lights: no red")
        # braking: the brake lamps' pixels change (a lamp of its own lighting up, or the tail lamp brightening), on at
        # least 30 % of their projected lens
        brake = _lamp_names(car, "red", "brake", front=False)
        moved = int(changed(seen["tail lights", 200], seen["braking", 200], 14).sum())
        want(moved > max(40, 0.3 * lens(brake, 200)), f"braking changes {moved} px, its lamps' lens is {lens(brake, 200):.0f} px")
        if _lamp(car, "white", front=False):            # (the quad has no reversing lamp)
            back = _lamp_names(car, "white", "engine_reversed", front=False)
            want(k["reversing", 200][0] > max(40, 0.3 * lens(back, 200)), f"reversing: {k['reversing', 200][0]} px white, "
                 f"its lens is {lens(back, 200):.0f} px")
        # the road ahead: from above, the lit ground in front of the nose against behind the tail
        nose, tail = g["bbox"]["max"][2], g["bbox"]["min"][2]
        for heading in (0, 90, 180, 270):
            car_at = stand(car, g, vars={**on, "headlight": True}, ypr=[heading, 0, 0])
            mid = (X, GROUND, Z)
            lab.show(car_at, time=1000)
            lab.look((X + 0.01, GROUND + 26, Z + 0.01), mid)
            lab.page.wait_for_timeout(900)
            im = lab.shot()
            fwd = (-math.sin(math.radians(heading)), math.cos(math.radians(heading)))
            mz = (nose + tail) / 2
            def ground(dist):
                pts = [(X + fwd[0] * (dist + k2) , GROUND, Z + fwd[1] * (dist + k2)) for k2 in (-1, 0, 1)]
                px = project(pts, (X + 0.01, GROUND + 26, Z + 0.01), mid)
                a = np.asarray(im, int).sum(axis=2)
                return float(np.mean([a[int(y) - 6:int(y) + 6, int(x) - 6:int(x) + 6].mean() for x, y in px]))
            ahead, behind = ground(nose - mz + 6), ground(tail - mz - 6)
            shots.append((f"{car} heading {heading} from above: ahead {ahead:.0f}, behind {behind:.0f}", im.resize((SW, SH))))
            want(ahead > behind * 1.3, f"heading {heading}: the road ahead ({ahead:.0f}) is no brighter than behind ({behind:.0f})")
        # the glow on the road is block light: the same light blocks put there by the server, no car, look the same
        spots = lab.show(stand(car, g, vars={**on, "headlight": True}), time=1000)["on"]["1"]["spots"]
        lab.look((X + 0.01, GROUND + 26, Z + 0.01), (X, GROUND, Z))
        lab.page.wait_for_timeout(900)
        shots.append((f"{car} heading 0, its light blocks {[sp[3] for sp in spots]}", lab.shot().resize((SW, SH))))
        lab.show(time=0)
        try:
            for x, y, z, level in spots:
                lab.qol.con.run(f"setblock {x} {y} {z} minecraft:light[level={level}]")
            lab.page.wait_for_timeout(1500)
            shots.append(("the same light blocks set by the server, no car", lab.shot().resize((SW, SH))))
        finally:
            for x, y, z, level in spots:
                lab.qol.con.run(f"setblock {x} {y} {z} minecraft:air")
        lab.page.wait_for_timeout(1000)
        # from the driver's seat: the road ahead is lit
        s = lab.show(stand(car, g, vars={**on, "headlight": True}), time=1000)
        lab.turn(s["on"]["1"]["eyes"][0], 0, 6)
        lab.page.wait_for_timeout(700)
        shots.append((f"{car} the driver's view", lab.shot().resize((SW, SH))))
        lab.show(time=0)
        lab.page.wait_for_timeout(700)
        shots.append(("the same place, no car", lab.shot().resize((SW, SH))))
        want(lab.state()["lights"] == 0, "light blocks left behind")
        grid(shots, OUT / f"{car}-night.png", 4, SW, SH)
        assert not problems, f"{car}: {problems}; {k}"
    finally:
        lab.qol.con.run("time set 5000")


@pytest.mark.parametrize("car", PICK)
def test_dashboard(lab, geometry, car):
    """The gauges from the driver's eye and straight on: idle, fast, and fast at night with the dash lit; and no piece
    of a gauge fights another when the eye moves by a hair."""
    g = geometry[car]
    idle = {"running": True, "rpm": 900, "gear": 0, "engineTemp": 70, "fuel": 0.9, "odometer": 1234.5, "engineHours": 12.3}
    fast = {**idle, "rpm": 5200, "gear": 3, "speed": 30, "velocity": 30, "engineTemp": 100, "fuel": 0.25}
    shots, bad, faces = [], [], []
    s = lab.show(stand(car, g, vars=idle), time=0)["on"]["1"]
    eye, dials = s["eyes"][0], s["gauges"]
    assert dials, f"{car} has no gauges"
    near = [d for d in dials if abs(d[0] - eye[0]) < 0.45] or dials
    at = [sum(d[k] for d in near) / len(near) for k in range(3)]
    spread = max(math.dist(d[:3], at) for d in near)
    n = [sum(d[3 + k] for d in near) / len(near) for k in range(3)]
    front = tuple(a + b * (0.12 + spread * 1.1) for a, b in zip(at, n))
    try:
        for name, v, night in (("idle", idle, False), ("30 blocks/s", fast, False), ("30 blocks/s, night", {**fast, "headlight": True}, True)):
            lab.qol.con.run(f"time set {18000 if night else 5000}")
            lab.show(stand(car, g, vars=v), time=0)
            lab.look(tuple(eye), tuple(at))                # (the gauges are counted as drawn: look at them first)
            lab.page.wait_for_timeout(1500 if night else 300)
            st = lab.state()["on"]["1"]
            assert (st["lit"] > 0) == night, f"{car} {name}: {st['lit']} of {st['pieces']} gauge pieces lit"
            shots.append((f"{car} {name}, the driver's eye", lab.shot().resize((SW * 2, SH * 2))))
            lab.show(stand(car, g, vars=v, noWheel=True), time=0)   # the steering wheel out of the way
            lab.look(front, tuple(at))
            im = lab.shot()
            faces.append(im)
            assert magenta(im) == 0
            shots.append((f"{car} {name}, straight on", im.resize((SW * 2, SH * 2))))
            for k, off in enumerate(((0.05, 0.03, 0), (-0.06, 0.05, 0))):
                e = tuple(a + b for a, b in zip(front, off))
                f = [b - a for a, b in zip(e, at)]
                y0, p0 = -math.degrees(math.atan2(f[0], f[2])), -math.degrees(math.atan2(f[1], math.hypot(f[0], f[2])))
                seen = []
                for i in range(4):
                    # a tenth of a pixel a step from 0.4 blocks away: fine print may not move, a z-fight changes anyway
                    lab.turn((e[0] + 0.00002 * i, e[1] + 0.000013 * i, e[2]), y0, p0)
                    seen.append(lab.shot())
                count, where = flicker(seen)
                if count > 25:
                    bad.append((name, k, count))
                    red = np.asarray(seen[0]).copy()
                    red[where] = (255, 0, 255)
                    Image.fromarray(red).save(OUT / f"{car}-dash-flicker-{len(bad)}.png")
    finally:
        lab.qol.con.run("time set 5000")
    grid(shots, OUT / f"{car}-dash.png", 2, SW * 2, SH * 2)
    # a needle that moved: its old and new place both change (a thin red needle straight on is a few hundred pixels; a
    # share of the whole screen missed the crocodile's, whose needles move a whole needle's area: 900 of 921600)
    moved = int(changed(faces[0], faces[1], 30).sum())
    assert moved > 200, f"{car}: the gauges read the same at idle and at 30 blocks/s ({moved} px changed)"
    assert not bad, f"{car}: gauges flicker (state, view, pixels): {bad}"


@pytest.mark.parametrize("car", PICK)
def test_riders(lab, geometry, car):
    """Somebody else at the wheel, straight ahead and at full lock both ways, from outside, close up and from their eyes;
    then the car on a slope: the driver leans with it."""
    b = lab.qol.player(PLAYERS[1][1])
    b.close_any_screen()
    lab.qol.con.run(f"gamemode creative {b.name}")
    lab.qol.con.run(f"tp {b.name} {X + 6} {GROUND} {Z + 6} 0 0")
    lab.page.wait_for_timeout(1500)
    g = geometry[car]
    c, d = middle(g), size(g) * 0.8 + 0.6
    shots, hands_bad = [], []
    for name, rudder in (("straight", 0), ("full left", -45), ("full right", 45)):
        s = lab.show(stand(car, g, riders={"0": b.name}, vars={"rudder": rudder}), time=0)
        eye = s["on"]["1"]["eyes"][0]
        lab.qol.con.run(f"tp {b.name} {eye[0]:.4f} {eye[1] - 1.62:.4f} {eye[2]:.4f}")   # where the server keeps a rider
        lab.page.wait_for_timeout(600)
        chest = (eye[0], eye[1] - 0.45, eye[2] + 0.2)
        lab.look(orbit(c, d, 60, 22), c)
        shots.append((f"{car} {name}", lab.shot().resize((SW, SH))))
        back = next((e for e in s["on"]["1"]["eyes"][1:] if e and e[2] < eye[2] - 0.3), None)
        views = [("from ahead", (eye[0], eye[1] + 0.1, eye[2] + 1.6), chest)]
        if back:                                           # from the back seat, over the driver's shoulder
            views.append(("from the back seat", (eye[0] + (back[0] - eye[0]) * 0.5, back[1] + 0.1, back[2]), (eye[0], eye[1] - 0.35, eye[2] + 0.5)))
        else:
            views.append(("from beside", (eye[0] + 1.6, eye[1] + 0.2, eye[2] + 0.2), chest))
        for k, at, to in views:
            lab.look(at, to)
            shots.append((f"{car} {name}, {k}", lab.shot().resize((SW, SH))))
        # in the driver's seat ourselves: first person (our own body isn't drawn, as in vanilla), and from behind (F5)
        lab.qol.con.run(f"tp {b.name} {X + 200} {GROUND} {Z + 200}")
        lab.qol.con.run(f"gamemode creative {lab.name}")
        lab.qol.con.run(f"attribute {lab.name} minecraft:gravity base set 0")      # stays at the seat, no falling
        lab.show(stand(car, g, riders={"0": lab.name}, vars={"rudder": rudder}), time=0)
        lab.turn(eye, 0, 8)                               # looking at the road, as a driver does
        for fov in (70, 90, 110):                         # the game's default, wide, "Quake Pro"
            st = lab.show(stand(car, g, riders={"0": lab.name}, vars={"rudder": rudder}), time=0, fov=fov)["on"]["1"]
            lab.page.wait_for_timeout(300)
            arms = lab.shot()
            shots.append((f"{car} {name}, first person, fov {fov}", arms.resize((SW, SH))))
            # the owner's switch: carArms off, no arms of our own (vanilla's hand, hidden like the HUD in these pictures)
            lab.page.evaluate("window.__smpHudCmd = 'carArms off'")
            lab.page.wait_for_timeout(400)
            bare = lab.shot()
            lab.page.evaluate("window.__smpHudCmd = 'carArms on'")
            lab.page.wait_for_timeout(400)
            if fov == 110:
                shots.append((f"{car} {name}, first person, fov 110, carArms off", bare.resize((SW, SH))))
            if name == "straight":
                assert changed(arms, bare, 20).sum() > 500, f"{car}: carArms off changes nothing (fov {fov})"
            # the hands are on the wheel or the grips: looking down at them (a driver glancing at their hands), the arms
            # change the picture right where the hands hold
            if st["grips"]:
                def look_at(point, label):
                    dx, dy, dz = point[0] - eye[0], point[1] - eye[1], point[2] - eye[2]
                    yaw_g = math.degrees(math.atan2(-dx, dz))
                    pitch_g = math.degrees(math.atan2(-dy, math.hypot(dx, dz)))
                    lab.turn(eye, yaw_g, pitch_g)
                    lab.page.wait_for_timeout(300)
                    held = lab.shot()
                    lab.page.evaluate("window.__smpHudCmd = 'carArms off'")
                    lab.page.wait_for_timeout(400)
                    bare_g = lab.shot()
                    lab.page.evaluate("window.__smpHudCmd = 'carArms on'")
                    lab.page.wait_for_timeout(400)
                    lab.turn(eye, 0, 8)
                    shots.append((f"{car} {name}, first person, fov {fov}, {label}", held.resize((SW, SH))))
                    yr, pr = math.radians(yaw_g), math.radians(pitch_g)
                    at = (eye[0] - math.sin(yr) * math.cos(pr), eye[1] - math.sin(pr), eye[2] + math.cos(yr) * math.cos(pr))
                    return held, bare_g, project(st["grips"], eye, at, held.size, fov)

                def check(side, xy, held, bare_g):
                    diff = changed(held, bare_g, 20)
                    h, w = diff.shape
                    rr = max(6, int(h * 0.03))
                    x0, y0 = int(round(xy[0])), int(round(xy[1]))
                    patch = diff[max(0, y0 - rr):y0 + rr, max(0, x0 - rr):x0 + rr]
                    if patch.sum() <= rr * rr * 0.4:
                        hands_bad.append(f"{name} fov {fov}: no hand on the {side} grip ({int(patch.sum())} px changed "
                                         f"round ({x0}, {y0}))")
                        box = (max(0, x0 - 4 * rr), max(0, y0 - 3 * rr), min(w, x0 + 4 * rr), min(h, y0 + 3 * rr))
                        for k, pic in (("arms", held), ("carArms off", bare_g)):
                            g2 = pic.crop(box).resize((SW, SH), Image.NEAREST)
                            from PIL import ImageDraw
                            ImageDraw.Draw(g2).rectangle([SW / 2 - SW * rr / (box[2] - box[0]), SH / 2 - SH * rr / (box[3] - box[1]),
                                                          SW / 2 + SW * rr / (box[2] - box[0]), SH / 2 + SH * rr / (box[3] - box[1])], outline=(255, 0, 255))
                            shots.append((f"{car} {name} fov {fov}, the {side} grip ({k})", g2))

                # both hands in one look (a driver glancing at their hands); a grip outside that view (a big wheel's grips
                # at full lock span more than the picture at fov 70) gets a look of its own
                mid = [(st["grips"][0][i] + st["grips"][1][i]) / 2 for i in range(3)]
                held, bare_g, xys = look_at(mid, "looking at the hands")
                w, h = held.size
                for i, (side, xy) in enumerate(zip(("left", "right"), xys)):
                    if not (0 <= round(xy[0]) < w and 0 <= round(xy[1]) < h):
                        held1, bare1, xys1 = look_at(st["grips"][i], f"looking at the {side} hand")
                        xy = xys1[i]
                        if not (0 <= round(xy[0]) < w and 0 <= round(xy[1]) < h):
                            hands_bad.append(f"{name} fov {fov}: the {side} grip is off screen looking right at it ({xy})")
                            continue
                        check(side, xy, held1, bare1)
                    else:
                        check(side, xy, held, bare_g)
        lab.show(stand(car, g, riders={"0": lab.name}, vars={"rudder": rudder}), time=0, fov=70)
        lab.page.keyboard.press("F5")                     # (the camera in front of the face is the driving side's)
        lab.page.wait_for_timeout(500)
        shots.append((f"{car} {name}, third person", lab.shot().resize((SW, SH))))
        lab.page.keyboard.press("F5")
        lab.page.keyboard.press("F5")
        lab.qol.con.run(f"attribute {lab.name} minecraft:gravity base reset")
        lab.qol.con.run(f"gamemode spectator {lab.name}")
    # the people beside you, first person: the passenger looks at the driver and the driver at the passenger (a rider's
    # head 0.6 blocks from the eye: the near plane, and the light it is drawn with, sampled inside the car)
    eyes = lab.show(stand(car, g), time=0)["on"]["1"]["eyes"]
    e0 = eyes[0]
    others = [i for i, e in enumerate(eyes) if i and e]
    beside = min(others, key=lambda i: abs(eyes[i][2] - e0[2]) + (0 if (eyes[i][0] - e0[0]) * e0[0] < 0 else 5)) if others else None
    if beside is not None:
        lab.qol.con.run(f"gamemode creative {lab.name}")
        lab.qol.con.run(f"attribute {lab.name} minecraft:gravity base set 0")
        for k, me_seat, them_seat in (("the passenger looks at the driver", beside, 0),
                                      ("the driver looks at the passenger", 0, beside)):
            me, them = eyes[me_seat], eyes[them_seat]
            lab.qol.con.run(f"tp {b.name} {them[0]:.4f} {them[1] - 1.62:.4f} {them[2]:.4f}")
            lab.show(stand(car, g, riders={str(me_seat): lab.name, str(them_seat): b.name}), time=0)
            yaw = math.degrees(math.atan2(-(them[0] - me[0]), them[2] - me[2]))
            lab.turn(me, yaw, 10)
            lab.page.wait_for_timeout(600)
            pic = lab.shot()
            dark = (np.asarray(pic.convert("L")) < 12).mean()
            shots.append((f"{car} {k}, first person ({dark:.0%} near black)", pic.resize((SW, SH))))
            print(f"{car}: {k}: seat {me_seat} -> {them_seat}, {dark:.1%} of the picture near black")
        lab.qol.con.run(f"attribute {lab.name} minecraft:gravity base reset")
        lab.qol.con.run(f"gamemode spectator {lab.name}")
    for name, ypr in (("nose down", [0, 25, 0]), ("leaning", [0, 0, 25])):
        s = stand(car, g, riders={"0": b.name}, ypr=ypr)
        s["at"][1] += 2
        e = lab.show(s, time=0)["on"]["1"]["eyes"][0]
        lab.qol.con.run(f"tp {b.name} {e[0]:.4f} {e[1] - 1.62:.4f} {e[2]:.4f}")
        lab.page.wait_for_timeout(600)
        at = (c[0], c[1] + 2, c[2])
        lab.look(orbit(at, d, 60, 15), at)
        shots.append((f"{car} {name}", lab.shot().resize((SW, SH))))
    grid(shots, OUT / f"{car}-riders.png", 4, SW, SH)
    assert not hands_bad, f"{car}: {hands_bad}; see {OUT / f'{car}-riders.png'}"


@pytest.mark.parametrize("car", PICK)
def test_ground_shadow(lab, geometry, car):
    """The car's soft shadow on flat ground, a slab and snow, at noon and at night: the same picture with and without
    it (the lab can hide just the shadow), from above at a slant, so what it darkens is measured on the ground itself."""
    lab.qol.con.run(f"tp {PLAYERS[1][1]} {X + 200} {GROUND} {Z + 200}")      # nobody else in the picture
    g = geometry[car]
    reach = size(g) / 2 + 2
    c = middle(g)
    eye, at = orbit((X, GROUND, Z), size(g) * 1.1 + 2, 35, 62), (X, GROUND, Z)
    sx, sz, ex, ez = int(X - reach), int(Z - reach), int(X + reach), int(Z + reach)
    shots, bad = [], []
    try:
        for floor, fill in (("flat", None), ("a slab", "smooth_stone_slab[type=bottom]"), ("snow", "snow[layers=3]")):
            if fill:
                y = GROUND - 1 if "slab" in fill else GROUND
                lab.qol.con.run(f"fill {sx} {y} {sz} {ex} {y} {ez} minecraft:{fill}")
            for when, t in (("noon", 6000), ("night", 18000)):
                lab.qol.con.run(f"time set {t}")
                lab.look(eye, at)
                lab.show(stand(car, g, noShadow=True), time=0)
                lab.page.wait_for_timeout(600)
                without = np.asarray(lab.shot(), float).mean(axis=2)
                st = lab.show(stand(car, g), time=0)
                im = lab.shot()
                a = np.asarray(im, float).mean(axis=2)
                dark = (without - a) / np.maximum(without, 8)
                shade = dark > 0.06
                lighter = int(((a - without) > 12).sum())      # nothing but darkening: the car itself is the same
                depth = float(np.percentile(dark[shade], 90)) if shade.any() else 0.0
                mark = np.asarray(im).copy()
                mark[shade] = (mark[shade] * 0.4 + np.array([255, 0, 255]) * 0.6).astype(np.uint8)
                shots.append((f"{car} on {floor}, {when}: {int(shade.sum())} px darker, by {depth:.2f} (90 %), {st['shadows']} pieces",
                              Image.fromarray(mark).resize((SW * 2, SH * 2))))
                if when == "noon" and (shade.sum() < 400 or depth < 0.2 or lighter > 50):
                    bad.append((floor, int(shade.sum()), round(depth, 2), lighter, st["shadows"]))
            lab.qol.con.run(f"fill {sx} {GROUND} {sz} {ex} {GROUND} {ez} air")
            lab.qol.con.run(f"fill {sx} {GROUND - 1} {sz} {ex} {GROUND - 1} {ez} light_gray_concrete")
    finally:
        lab.qol.con.run("time set 5000")
        lab.show(time=0)
    grid(shots, OUT / f"{car}-shadow.png", 2, SW * 2, SH * 2)
    assert not bad, f"{car}: shadow too faint (floor, pixels darker, by, pixels lighter, pieces): {bad}"


@pytest.mark.parametrize("car", PICK)
def test_armoured_riders(lab, geometry, car):
    """Somebody in full armour with a gun in hand in every seat: nothing of them through the roof, the doors or the
    windows, from both sides, ahead and above."""
    b = lab.qol.player(PLAYERS[1][1])
    b.close_any_screen()
    lab.qol.con.run(f"gamemode creative {b.name}")
    for slot, item in (("head", "netherite_helmet"), ("chest", "netherite_chestplate"), ("legs", "netherite_leggings"),
                       ("feet", "netherite_boots")):
        lab.qol.con.run(f"item replace entity {b.name} armor.{slot} with minecraft:{item}")
    lab.qol.con.test("state", "gun-give", f"{b.name} m4a1")
    g = geometry[car]
    c, d = middle(g), size(g) * 0.75 + 1
    shots = []
    try:
        eyes = lab.show(stand(car, g), time=0)["on"]["1"]["eyes"]
        for i, eye in enumerate(eyes):
            if eye is None:
                continue
            lab.show(stand(car, g, riders={str(i): b.name}), time=0)
            lab.qol.con.run(f"tp {b.name} {eye[0]:.4f} {eye[1] - 1.62:.4f} {eye[2]:.4f}")
            lab.page.wait_for_timeout(800)
            for name, yaw, pitch in (("left", 90, 8), ("right", 270, 8), ("ahead", 20, 10), ("above", 200, 55)):
                lab.look(orbit(c, d, yaw, pitch), c)
                shots.append((f"{car} seat {i + 1}, {name}", lab.shot().resize((SW, SH))))
    finally:
        lab.qol.con.run(f"clear {b.name}")
        lab.qol.con.run(f"tp {b.name} {X + 200} {GROUND} {Z + 200}")
    grid(shots, OUT / f"{car}-armour.png", 4, SW, SH)


@pytest.mark.parametrize("car", PICK)
def test_nothing_flickers(lab, geometry, car):
    """Decals over panels, lenses over lamps: the same view from places less than a pixel apart. Two measures (supervisor
    ruling): z-fighting, a patch inside the car where most pixels jump, must be 0 at every distance and side; thin-feature
    shimmer (a 1-2 px chrome post, a mirror stalk, an edge: geometry finer than a pixel, no MSAA) is counted per pixel of
    edge and may be no worse than vanilla's own thin things (an armour stand, end rods, iron bars) seen the same way."""
    g = geometry[car]
    c = middle(g)
    shots, worst, fights = [], [], []
    car_thin = car_edges = car_thin_m = car_edges_m = 0
    true = worst_m = None
    lab.qol.con.run(f"tp {PLAYERS[1][1]} {X + 200} {GROUND} {Z + 200}")

    def views(dist, yaw, scene):
        eye = orbit(c, dist + (0 if dist > 5 else size(g) * 0.4), yaw, 14)
        f = [b - a for a, b in zip(eye, c)]
        y0, p0 = -math.degrees(math.atan2(f[0], f[2])), -math.degrees(math.atan2(f[1], math.hypot(f[0], f[2])))
        lab.show(time=0)
        lab.turn(eye, y0, p0)
        empty = lab.shot()
        scene()
        seen = []
        for k in range(5):
            e = (eye[0] + 0.0007 * k * dist / 5, eye[1] + 0.0004 * k * dist / 5, eye[2] - 0.0005 * k * dist / 5)
            lab.turn(e, y0, p0)
            seen.append(lab.shot())
        return seen, changed(seen[0], empty, 10)

    for dist in (5, 16, 40, 64):
        for yaw in (0, 35, 90, 180, 215):
            seen, mine = views(dist, yaw, lambda: lab.show(stand(car, g), time=0))
            fight, thin, edges = _shimmer(seen, mine)
            patch_px = fight
            true = np.zeros(mine.shape, bool)
            if fight:
                # a patch is a z-fight only where a depth tie can happen (the two nearest drawn front-facing surfaces
                # within ZFIGHT_GAP, same layer); the rest of it is thin shimmer (dense edges moving by a pixel), counted
                fw, _ = _shimmer(seen, mine, where=True)
                eye = orbit(c, dist + (0 if dist > 5 else size(g) * 0.4), yaw, 14)
                true, pairs = _true_fights(car, g, eye, c, fw)
                thin += fight - int(true.sum())
                fight = int(true.sum())
                if fight:
                    fights.append((fight, dist, yaw, sorted(pairs.items(), key=lambda x: -x[1])))
                if patch_px >= 8 or fight:
                    # the patch at full size for a human to look at (the sheet's downscaled frames lose it): first and
                    # last of the five pictures a hair apart, 8x, the patch's pixels outlined (magenta a true fight)
                    from PIL import ImageDraw
                    ys, xs = np.nonzero(fw)
                    x0, y0 = int(np.median(xs)), int(np.median(ys))
                    box = (max(0, x0 - 30), max(0, y0 - 20), min(seen[0].width, x0 + 30), min(seen[0].height, y0 + 20))
                    under = _objects_at(car, g, eye, c, (float(x0), float(y0)), seen[0].size)
                    cells = []
                    for k, pic in (("first", seen[0]), ("last", seen[-1])):
                        cimg = pic.crop(box).resize(((box[2] - box[0]) * 8, (box[3] - box[1]) * 8), Image.NEAREST)
                        dr = ImageDraw.Draw(cimg)
                        for yy, xx in zip(ys, xs):
                            if box[0] <= xx < box[2] and box[1] <= yy < box[3]:
                                dr.rectangle([(xx - box[0]) * 8, (yy - box[1]) * 8, (xx - box[0]) * 8 + 7, (yy - box[1]) * 8 + 7],
                                             outline=(255, 0, 255) if true[yy, xx] else (255, 200, 0))
                        cells.append((f"{car} {dist} blocks, yaw {yaw}, {k} of 5: {patch_px} px patch, {fight} a depth tie "
                                      f"{dict(pairs) or ''}; under: {', '.join(under)}", cimg))
                    grid(cells, OUT / f"{car}-zfight-{dist}-{yaw}.png", 2, cells[0][1].width, cells[0][1].height)
            # the car without its lattices (a grille over the fan: compared with vanilla's own lattices on its own,
            # test_lattices_against_vanilla); the bar applies to this share
            lat = _lattice_mask(car, g, orbit(c, dist + (0 if dist > 5 else size(g) * 0.4), yaw, 14), c) if _lattices(car) else None
            if lat is not None and lat.any():
                fm, tm, em = _shimmer(seen, mine & ~lat)
                tm += fm - (int((true & ~lat).sum()) if patch_px else 0)
            else:
                tm, em = thin, edges
            car_thin_m += tm
            car_edges_m += em
            if worst_m is None or tm > worst_m[0]:
                worst_m = (tm, dist, yaw, lat)
            if not worst or thin > max(w[0] for w in worst):
                worst_view = (thin, dist, yaw, seen, _shimmer(seen, mine, where=True)[1])
            worst.append((thin, dist, yaw))
            car_thin += thin
            car_edges += edges
            if fight or thin > 25:
                fw, tw = _shimmer(seen, mine, where=True)
                a = np.asarray(seen[0]).copy()
                a[tw] = (255, 200, 0)                       # thin shimmer: amber
                a[fw] = (255, 0, 255)                       # z-fight: magenta
                shots.append((f"{car} {dist} blocks, {yaw}: z-fight {fight} px, thin {thin} of {edges} edge px",
                              Image.fromarray(a).resize((SW * 2, SH * 2))))
    # vanilla's thin things at the car's place, seen from the same places (the car gone): each view's "empty" picture is
    # taken before they are put, so their own pixels are what is measured; a view without them in frame is a test error
    lab.show(time=0)
    put = [f"setblock {int(X) - 1} {GROUND} {int(Z)} minecraft:end_rod", f"setblock {int(X) + 1} {GROUND} {int(Z)} minecraft:iron_bars",
           f"setblock {int(X) + 1} {GROUND + 1} {int(Z)} minecraft:iron_bars", f"setblock {int(X) - 1} {GROUND + 1} {int(Z)} minecraft:end_rod",
           f"summon minecraft:armor_stand {X} {GROUND} {Z + 1} {{NoGravity:1b,ShowArms:1b,Tags:[\"carref\"]}}"]

    def clear():
        lab.qol.con.run("kill @e[tag=carref]")
        lab.qol.con.run(f"fill {int(X) - 1} {GROUND} {int(Z)} {int(X) + 1} {GROUND + 1} {int(Z)} air")

    def place():
        for cmd in put:
            lab.qol.con.run(cmd)
        lab.page.wait_for_timeout(600)

    van_thin = van_edges = 0
    van_views = []
    ref_lo = (int(X) - 1, GROUND, int(Z))                    # end rods, iron bars and the armour stand (with its arms)
    ref_hi = (int(X) + 2, GROUND + 2, int(Z) + 2)
    try:
        for dist in (5, 16, 40, 64):
            for yaw in (0, 35, 90, 180, 215):
                clear()
                lab.page.wait_for_timeout(400)
                seen, mine = views(dist, yaw, place)
                # the reference's own pixels: what changed, inside the blocks' and the stand's box on screen (the end rods'
                # light reaching the ground, settled or not when the picture is taken, moved the count between runs)
                mine &= _box_mask(ref_lo, ref_hi, orbit(c, dist + (0 if dist > 5 else size(g) * 0.4), yaw, 14), c)
                _, thin, edges = _shimmer(seen, mine)
                assert edges > 0, f"vanilla reference out of frame at {dist} blocks, yaw {yaw}: a test error, not a pass"
                van_views.append((dist, yaw, thin, edges))
                van_thin += thin
                van_edges += edges
    finally:
        clear()
    car_rate, van_rate = car_thin / max(1, car_edges), van_thin / max(1, van_edges)
    car_rate_m = car_thin_m / max(1, car_edges_m)
    (OUT / f"{car}-flicker.txt").write_text(f"z-fight pixels: {sum(f[0] for f in fights)} {fights}\n"
                                            f"thin shimmer: car {car_thin} of {car_edges} edge px ({car_rate:.4f}), "
                                            f"vanilla {van_thin} of {van_edges} ({van_rate:.4f})\n"
                                            f"without its lattices ({len(_lattices(car))} faces): car {car_thin_m} of "
                                            f"{car_edges_m} edge px ({car_rate_m:.4f}, {car_rate_m / max(van_rate, 1e-9):.2f} x)\n"
                                            f"vanilla by view (blocks, yaw, shimmer px, edge px): {van_views}\n")
    if shots:
        grid(shots, OUT / f"{car}-flicker.png", 2, SW * 2, SH * 2)
    # the worst place of the worst view, two of its pictures a hair apart side by side, 6x (what shimmers there)
    thin_px, wd, wy, wseen, wmask = worst_view
    if wmask.any():
        from PIL import ImageFilter
        dens = np.asarray(Image.fromarray((wmask * 255).astype(np.uint8)).filter(ImageFilter.BoxBlur(12)))
        cy, cx = np.unravel_index(int(dens.argmax()), dens.shape)
        box = (max(0, cx - 40), max(0, cy - 25), cx + 40, cy + 25)
        pair = [wseen[0].crop(box).resize((480, 300), Image.NEAREST), wseen[-1].crop(box).resize((480, 300), Image.NEAREST)]
        grid([(f"{car} {wd} blocks, yaw {wy}: picture 1 of 5", pair[0]), (f"picture 5 of 5 ({thin_px} shimmer px in the view)", pair[1])],
             OUT / f"{car}-shimmer-worst.png", 2, 480, 300)
    # both bars reported together: a z-fight failure must not hide the shimmer number
    bad = []
    if fights:
        bad.append(f"z-fights (pixels, blocks, yaw): {fights}; see {OUT / f'{car}-flicker.png'}")
    # 1.15 x vanilla (supervisor ruling 2026-12-22): 1-px trim aliases a little more than blocks do with no multisampling
    # in the pipeline, a true limit of it; more than that is a place to explain (CARS-PLAN § Client)
    # (a car with a lattice: the bar on the rest of it; the lattice against vanilla's lattices, test_lattices_against_vanilla)
    carriers = []
    if car_rate_m > 1.15 * van_rate and worst_m is not None:
        # over the bar: which objects carry the shimmer, at its worst view: each object under the densest spot left out
        # in turn, and how much of that view's shimmer goes with it
        from PIL import ImageFilter
        tm0, wd2, wy2, lat2 = worst_m
        seen, mine = views(wd2, wy2, lambda: lab.show(stand(car, g), time=0))
        region = mine & ~lat2 if lat2 is not None else mine
        _, tw = _shimmer(seen, region, where=True)
        dens = np.asarray(Image.fromarray((tw * 255).astype(np.uint8)).filter(ImageFilter.BoxBlur(12)))
        cy, cx = np.unravel_index(int(dens.argmax()), dens.shape)
        eye2 = orbit(c, wd2 + (0 if wd2 > 5 else size(g) * 0.4), wy2, 14)
        base = _shimmer(seen, region)[1]
        for name in _objects_at(car, g, eye2, c, (float(cx), float(cy)), seen[0].size)[:5]:
            s2, m2 = views(wd2, wy2, lambda n=name: lab.show(stand(car, g, hide=[n]), time=0))
            r2 = m2 & ~lat2 if lat2 is not None else m2
            carriers.append((name, base - _shimmer(s2, r2)[1]))
        with open(OUT / f"{car}-flicker.txt", "a") as fh:
            fh.write(f"over the bar; at {wd2} blocks, yaw {wy2} ({base} shimmer px without lattices), left out in turn "
                     f"(object, shimmer px gone): {carriers}\n")
    if car_rate_m > 1.15 * van_rate:
        bad.append(f"shimmers {car_rate_m:.4f} per edge pixel{' without its lattices' if _lattices(car) else ''}, vanilla "
                   f"{van_rate:.4f} ({car_rate_m / max(van_rate, 1e-9):.2f} x, bar 1.15 x; whole car {car_rate:.4f}); "
                   f"worst {sorted(worst, reverse=True)[:4]}; carried by (object, px gone when left out) {carriers}")
    assert not bad, f"{car}: {bad}"


ZFIGHT_GAP = 0.002     # cars_pack.ZFIGHT_GAP: closer than this, two same-facing faces could tie in depth


def _region_shimmer(seen, region):
    """(jumping pixels, edge pixels) inside a screen region over pictures a hair apart (_shimmer's measures)."""
    s = np.stack([np.asarray(i, np.int16) for i in seen])
    jump = (s.max(axis=0) - s.min(axis=0)).max(axis=2) > 36
    a = s[0]
    edge = np.zeros(jump.shape, bool)
    edge[:, 1:] = np.abs(np.diff(a, axis=1)).max(axis=2) > 24
    edge[1:] |= np.abs(np.diff(a, axis=0)).max(axis=2) > 24
    return int((jump & region).sum()), int((edge & region).sum())


@pytest.mark.parametrize("car", PICK)
def test_lattices_against_vanilla(lab, geometry, car):
    """A car's cut-out lattice (the longhauler's grille) against vanilla's own lattices (supervisor ruling 2026-12-22):
    the same screen region, the same distances and eye motion as the flicker test, with an iron-bars wall where the
    lattice is (and an oak-leaves wall as a second reference). The lattice may shimmer up to 1.15 x the iron bars per
    edge pixel. Ruling 2026-12-23, the contrast-matched reference: the grille is a light mesh over the dark fan and
    body, the bare iron bars dark bars over the light ground, so the bar is measured against iron bars with a black
    concrete wall one block behind them (light bars over a dark ground, the grille's own contrast, in the same light)."""
    if not _lattices(car):
        pytest.skip(f"{car} has no cut-out lattice")
    g = geometry[car]
    c = middle(g)
    o = np.asarray(stand(car, g)["at"], float)
    W = np.concatenate([P for _, P in _lattices(car)]) + o
    lo, hi = np.floor(W.min(0)).astype(int), np.floor(W.max(0)).astype(int)
    z = int(np.floor(W[:, 2].mean())) if hi[2] - lo[2] <= hi[0] - lo[0] else None
    x = None if z is not None else int(np.floor(W[:, 0].mean()))
    box = (f"{lo[0]} {lo[1]} {z} {hi[0]} {hi[1]} {z}" if z is not None else f"{x} {lo[1]} {lo[2]} {x} {hi[1]} {hi[2]}")
    # (a lattice faces forwards, +z: the dark wall goes one block further back, the bars' own block in front of it)
    back = (f"{lo[0] - 1} {lo[1] - 1} {z - 1} {hi[0] + 1} {hi[1] + 1} {z - 1}" if z is not None
            else f"{x - 1} {lo[1] - 1} {lo[2] - 1} {x - 1} {hi[1] + 1} {hi[2] + 1}")
    sums = {"car": [0, 0], "iron bars": [0, 0], "oak leaves": [0, 0], "iron bars on black": [0, 0]}
    rows, shots = [], []

    def shots5(eye, y0, p0, dist):
        out = []
        for k in range(5):
            e = (eye[0] + 0.0007 * k * dist / 5, eye[1] + 0.0004 * k * dist / 5, eye[2] - 0.0005 * k * dist / 5)
            lab.turn(e, y0, p0)
            out.append(lab.shot())
        return out
    try:
        for dist in (5, 16, 40, 64):
            for yaw in range(0, 360, 35):
                eye = orbit(c, dist + (0 if dist > 5 else size(g) * 0.4), yaw, 14)
                # only where the lattice faces the eye within 40 degrees: from a grazing side the wall of blocks and the
                # grille don't cover the same screen region (iron bars sit mid-block, a pane edge on)
                facing = [float(np.dot(np.cross(P[1] - P[0], P[2] - P[0]) / np.linalg.norm(np.cross(P[1] - P[0], P[2] - P[0])),
                                       (np.asarray(eye) - (P.mean(0) + o)) / np.linalg.norm(np.asarray(eye) - (P.mean(0) + o))))
                          for _, P in _lattices(car)]
                region = _lattice_mask(car, g, eye, c)
                if max(facing) < math.cos(math.radians(40)) or region.sum() < 100:
                    continue
                f = [b - a for a, b in zip(eye, c)]
                y0, p0 = -math.degrees(math.atan2(f[0], f[2])), -math.degrees(math.atan2(f[1], math.hypot(f[0], f[2])))
                line = []
                for name, setup in (("car", lambda: lab.show(stand(car, g), time=0)),
                                    ("iron bars", lambda: lab.qol.con.run(f"fill {box} minecraft:iron_bars")),
                                    ("oak leaves", lambda: lab.qol.con.run(f"fill {box} minecraft:oak_leaves[persistent=true]")),
                                    ("iron bars on black", lambda: (lab.qol.con.run(f"fill {back} minecraft:black_concrete"),
                                                                    lab.qol.con.run(f"fill {box} minecraft:iron_bars")))):
                    lab.show(time=0)
                    lab.qol.con.run(f"fill {box} minecraft:air")
                    lab.qol.con.run(f"fill {back} minecraft:air")
                    setup()
                    lab.page.wait_for_timeout(800)
                    seen = shots5(eye, y0, p0, dist)
                    jumps, edges = _region_shimmer(seen, region)
                    assert edges > 0, f"{name} at {dist} blocks, yaw {yaw}: no edges in the lattice's region (a test error)"
                    sums[name][0] += jumps
                    sums[name][1] += edges
                    line.append(f"{name} {jumps}/{edges}")
                    if dist in (5, 16):
                        a = np.asarray(seen[0]).copy()
                        a[~region] = a[~region] // 3
                        shots.append((f"{car} {dist} blocks, yaw {yaw}: {name}, {jumps} of {edges} edge px jump", Image.fromarray(a).resize((SW, SH))))
                rows.append(f"{dist} blocks, yaw {yaw} ({int(region.sum())} px): " + ", ".join(line))
    finally:
        lab.qol.con.run(f"fill {box} minecraft:air")
        lab.qol.con.run(f"fill {back} minecraft:air")
        lab.show(time=0)
    rate = {k: v[0] / max(1, v[1]) for k, v in sums.items()}
    rows.append("per edge pixel: " + ", ".join(f"{k} {v:.4f}" for k, v in rate.items())
                + f"; lattice / iron bars on black (the bar's reference) {rate['car'] / max(rate['iron bars on black'], 1e-9):.2f} x, "
                  f"/ iron bars {rate['car'] / max(rate['iron bars'], 1e-9):.2f} x, "
                  f"/ oak leaves {rate['car'] / max(rate['oak leaves'], 1e-9):.2f} x")
    (OUT / f"{car}-lattice.txt").write_text("\n".join(rows) + "\n")
    if shots:
        grid(shots, OUT / f"{car}-lattice.png", 4, SW, SH)
    print("\n" + "\n".join(rows))
    assert rows[:-1], f"{car}: its lattice is never in view (a test error)"
    assert rate["car"] <= 1.15 * rate["iron bars on black"], f"{car}: the lattice shimmers {rows[-1]}"


@pytest.mark.parametrize("car", [c for c in ("diplomat",) if c in PICK] or PICK[:1])
def test_a_planted_fight_is_caught(lab, geometry, car):
    """The flicker test's controls (supervisor rulings 2026-12-22/23): a lab-only copy of the left door drawn over itself
    (SmpCars twin: the same faces split along the other diagonal, tinted) is a true depth tie, and the same copy one decal
    layer up, held apart by its depth offset, the negative control. On this renderer an exact tie is mostly stable (the
    later draw wins GREATER_EQUAL; CARS-PLAN § Client), so what the tie changes on screen is measured: the pixels that jump
    across the five pictures with the tied copy and not with the layered one. Wherever that is any pixel the detector must
    flag the tie and name the door and its copy; at 5 and 16 blocks it must be some pixels (the control can't go blind);
    where it is none, nothing may be flagged. The layered copy is never flagged."""
    g = geometry[car]
    c = middle(g)
    obj = "door_l"
    j, tris, _ = _rest_scene(car)
    door = next(t for t in tris if t["obj"] == obj)
    o = np.asarray(stand(car, g)["at"], float)
    P = door["P"] + o
    nrm = np.cross(P[:, 1] - P[:, 0], P[:, 2] - P[:, 0])
    area = np.linalg.norm(nrm, axis=1)
    # the side the door faces most: the orbit yaw that sees the most door area face on
    yaw = max(range(0, 360, 15), key=lambda y: float((np.maximum(0, (nrm * (np.asarray(orbit(c, 10, y, 14)) - P[:, 0])).sum(1))
                                                    / np.maximum(area, 1e-12) / 10 * area).sum()))
    rows, bad, shots = [], [], []
    from PIL import ImageFilter
    try:
        for dist in (5, 16, 40):
            eye = orbit(c, dist + (0 if dist > 5 else size(g) * 0.4), yaw, 14)
            f = [b - a for a, b in zip(eye, c)]
            y0, p0 = -math.degrees(math.atan2(f[0], f[2])), -math.degrees(math.atan2(f[1], math.hypot(f[0], f[2])))
            got = {}
            for layer in (0, 1):
                lab.show(time=0)
                lab.turn(eye, y0, p0)
                empty = lab.shot()
                lab.show(stand(car, g, twin={"obj": obj, "layer": layer}), time=0)
                seen = []
                for k in range(5):
                    e = (eye[0] + 0.0007 * k * dist / 5, eye[1] + 0.0004 * k * dist / 5, eye[2] - 0.0005 * k * dist / 5)
                    lab.turn(e, y0, p0)
                    seen.append(lab.shot())
                mine = changed(seen[0], empty, 10)
                st = np.stack([np.asarray(i, np.int16) for i in seen])
                jump = (st.max(axis=0) - st.min(axis=0)).max(axis=2) > 36
                fw, _ = _shimmer(seen, mine, where=True)
                true, pairs = _true_fights(car, g, eye, c, fw, twin=(obj, layer))
                got[layer] = (seen, mine, jump, fw, true, pairs)
            inside = np.asarray(Image.fromarray((got[0][1] * 255).astype(np.uint8)).filter(ImageFilter.MinFilter(3))) > 0
            tie = got[0][2] & ~got[1][2] & inside             # what the tie itself changes on screen
            for layer in (0, 1):
                seen, mine, jump, fw, true, pairs = got[layer]
                n = int(true.sum())
                rows.append(f"{car} {obj} copy {layer} layer(s) up, {dist} blocks, yaw {yaw}: "
                            + (f"the tie changes {int(tie.sum())} px on screen; " if layer == 0 else "")
                            + f"{int(fw.sum())} px patch, {n} flagged a depth tie {dict(pairs)}")
                a = np.asarray(seen[0]).copy()
                if layer == 0:
                    a[tie] = (0, 255, 255)
                a[fw & ~true] = (255, 200, 0)
                a[true] = (255, 0, 255)
                shots.append((rows[-1], Image.fromarray(a).resize((SW, SH))))
                named = any(obj in p[0] and obj in p[1] for p in pairs)
                if layer == 0:
                    if tie.any() and not (n > 0 and named):
                        bad.append(f"{dist} blocks: the tie changes {int(tie.sum())} px but wasn't caught ({n} px, pairs {dict(pairs)})")
                    if not tie.any():
                        if dist in (5, 16):
                            bad.append(f"{dist} blocks: the planted tie changes nothing on screen: the control went blind")
                        elif n:
                            bad.append(f"{dist} blocks: nothing changes on screen, yet {n} px flagged")
                        else:
                            rows.append(f"  ({dist} blocks: the tie changes no pixel across the five pictures; 0 flagged)")
                if layer == 1 and n > 0:
                    bad.append(f"{dist} blocks: the copy a layer up counted as a fight ({n} px, pairs {dict(pairs)})")
    finally:
        lab.show(time=0)
    grid(shots, OUT / f"{car}-planted-fight.png", 2, SW, SH)
    (OUT / f"{car}-planted-fight.txt").write_text("\n".join(rows) + "\n")
    print("\n" + "\n".join(rows))
    assert not bad, f"{car}: {bad}"


_LATTICES = {}


def _lattices(car):
    """The car's front grille as a cut-out lattice: a face of at least 0.5 block² facing forwards within a quarter block
    of the nose, its texture between 15 and 85 % holes over 45 samples: [(object, triangle corners in car space)]. The
    longhauler's grille (two body triangles of 0.72 block² over the fan) is one."""
    if car not in _LATTICES:
        j, tris, paint = _rest_scene(car)
        zmax = max(float(t["P"][:, :, 2].max()) for t in tris if len(t["P"]))
        out = []
        k = 8
        bary = np.array([(x / k, y / k) for x in range(k + 1) for y in range(k + 1 - x)])
        bary = np.c_[1 - bary.sum(1), bary]
        for t in tris:
            if not len(t["P"]) or t["kind"] in ("translucent", "window", "glass"):
                continue
            img = paint[0] if not t.get("tex") else _part_tex(t["tex"])
            if img is None:
                continue
            h, w = img.shape[:2]
            nrm = np.cross(t["P"][:, 1] - t["P"][:, 0], t["P"][:, 2] - t["P"][:, 0])
            area = np.linalg.norm(nrm, axis=1) / 2
            front = (nrm[:, 2] / np.maximum(2 * area, 1e-12) > 0.9) & (t["P"][:, :, 2].mean(1) > zmax - 0.25)
            for i in np.nonzero((area >= 0.5) & front)[0]:
                u = bary @ t["UV"][i]
                al = img[np.clip(((1 - u[:, 1] % 1) * h).astype(int), 0, h - 1), np.clip((u[:, 0] % 1 * w).astype(int), 0, w - 1), 3]
                holes = float((al < 26).mean())
                if 0.15 <= holes <= 0.85:
                    out.append((t["obj"], t["P"][i]))
        _LATTICES[car] = out
    return _LATTICES[car]


def _box_mask(lo, hi, eye, at, grow=4):
    """Where a world box is on screen (bool, VIEW): its six faces drawn, grown by `grow` px (an edge's own pixels)."""
    from PIL import ImageDraw, ImageFilter
    m = Image.new("L", VIEW, 0)
    dr = ImageDraw.Draw(m)
    C = np.array([[(hi if i & 1 else lo)[0], (hi if i & 2 else lo)[1], (hi if i & 4 else lo)[2]] for i in range(8)], float)
    if ((C - np.asarray(eye, float)) @ (np.asarray(at, float) - np.asarray(eye, float)) <= 0).any():
        raise AssertionError("a reference box reaches behind the eye (a test error)")
    q = project(C, eye, at)
    for face in ((0, 1, 3, 2), (4, 5, 7, 6), (0, 1, 5, 4), (2, 3, 7, 6), (0, 2, 6, 4), (1, 3, 7, 5)):
        dr.polygon([tuple(q[k]) for k in face], fill=255)
    return np.asarray(m.filter(ImageFilter.MaxFilter(2 * grow + 1))) > 0


def _lattice_mask(car, g, eye, at):
    """Where the car's lattices are on screen (bool, VIEW), front faces only."""
    from PIL import ImageDraw
    o = np.asarray(stand(car, g)["at"], float)
    m = Image.new("L", VIEW, 0)
    dr = ImageDraw.Draw(m)
    e = np.asarray(eye, float)
    fwd = np.asarray(at, float) - e
    for _, P in _lattices(car):
        W = P + o
        nrm = np.cross(W[1] - W[0], W[2] - W[0])
        if np.dot(nrm, e - W[0]) <= 0 or ((W - e) @ fwd <= 0).any():
            continue
        dr.polygon([tuple(p) for p in project(W, eye, at).tolist()], fill=255)
    return np.asarray(m) > 0


def _surfaces_at(car, g, eye, at, pixels, twin=None):
    """For each screen pixel (x, y) of a view from `eye` towards `at` (the car at rest, as the flicker test shows it):
    the two nearest drawn, front-facing surfaces along its ray, [(dist, object, layer, gap)] where gap is the second
    one's distance from the first one's plane. A hit on a texel under the cut-out is no surface (the GPU discards it):
    the ray goes on to what is behind. Windows and blended overlays don't take part. `twin` = (object, layers up): the
    lab's planted copy of an object (SmpCars twin), its faces added with their layer raised."""
    j, tris, paint = _rest_scene(car)
    o = np.asarray(stand(car, g)["at"], float)
    e = np.asarray(eye, float)
    f = np.asarray(at, float) - e
    f /= np.linalg.norm(f)
    r = np.cross(f, [0, 1, 0])
    r /= np.linalg.norm(r)
    u = np.cross(r, f)
    k = VIEW[1] / 2 / math.tan(math.radians(FOV) / 2)
    batches = [t for t in tris if len(t["P"]) and t["kind"] not in ("translucent", "window", "glass")]
    if twin:
        batches += [{**t, "obj": t["obj"] + " (planted copy)", "layer": np.asarray(t["layer"]) + twin[1]}
                    for t in batches if t["obj"] == twin[0]]
    P = np.concatenate([t["P"] for t in batches]) + o
    UV = np.concatenate([t["UV"] for t in batches])
    L = np.concatenate([np.asarray(t["layer"]) for t in batches])
    owner = np.concatenate([[t["obj"]] * len(t["P"]) for t in batches])
    tex = np.concatenate([[t.get("tex") or ""] * len(t["P"]) for t in batches])
    A, B, C = P[:, 0], P[:, 1], P[:, 2]
    N = np.cross(B - A, C - A)
    N /= np.maximum(np.linalg.norm(N, axis=1), 1e-12)[:, None]
    front = (N * (e - A)).sum(1) > 0
    out = []
    for px, py in pixels:
        d = f + (px + 0.5 - VIEW[0] / 2) / k * r - (py + 0.5 - VIEW[1] / 2) / k * u
        d /= np.linalg.norm(d)
        e1, e2 = B - A, C - A
        pv = np.cross(d, e2)
        det = (e1 * pv).sum(1)
        ok = (np.abs(det) > 1e-12) & front
        inv = np.where(ok, 1 / np.where(ok, det, 1), 0)
        tv = e - A
        bu = (tv * pv).sum(1) * inv
        qv = np.cross(tv, e1)
        bv = (d * qv).sum(1) * inv
        tt = (e2 * qv).sum(1) * inv
        hit = np.nonzero(ok & (bu >= 0) & (bv >= 0) & (bu + bv <= 1) & (tt > 0))[0]
        hit = hit[np.argsort(tt[hit])]
        got = []
        for hi in hit:
            uv = (1 - bu[hi] - bv[hi]) * UV[hi, 0] + bu[hi] * UV[hi, 1] + bv[hi] * UV[hi, 2]
            img = paint[0] if not tex[hi] else _part_tex(tex[hi])
            if img is not None:
                h, w = img.shape[:2]
                if img[int(np.clip((1 - uv[1] % 1) * h, 0, h - 1)), int(np.clip((uv[0] % 1) * w, 0, w - 1)), 3] < 26:
                    continue                                 # a cut-out hole: nothing drawn here, look behind
            got.append((float(tt[hi]), str(owner[hi]), int(L[hi]), hi))
            if len(got) == 2:
                break
        if len(got) == 2:
            p2 = e + d * got[1][0]
            gap = abs(float(np.dot(p2 - A[got[0][3]], N[got[0][3]])))
            out.append([(got[0][0], got[0][1], got[0][2], 0.0), (got[1][0], got[1][1], got[1][2], gap)])
        else:
            out.append([(x[0], x[1], x[2], 0.0) for x in got])
    return out


def _true_fights(car, g, eye, at, patch, twin=None):
    """Of a view's patch pixels (bool h x w: the screen detector's z-fight candidates), those where a depth tie can
    happen: the two nearest drawn front-facing surfaces within ZFIGHT_GAP in the same layer (supervisor ruling
    2026-12-22). Returns (bool mask of the true fights, {(object, object): pixels})."""
    ys, xs = np.nonzero(patch)
    true = np.zeros(patch.shape, bool)
    pairs = {}
    for (x, y), s2 in zip(zip(xs, ys), _surfaces_at(car, g, eye, at, list(zip(xs, ys)), twin)):
        if len(s2) == 2 and s2[1][3] < ZFIGHT_GAP and s2[0][2] == s2[1][2]:
            true[y, x] = True
            key = tuple(sorted((s2[0][1], s2[1][1])))
            pairs[key] = pairs.get(key, 0) + 1
    return true, pairs


def _objects_at(car, g, eye, at, px, size_):
    """The pack objects (body and parts, at rest) with a triangle under screen pixel `px`, nearest first."""
    j, tris, _ = _rest_scene(car)
    o = np.asarray(stand(car, g)["at"], float)
    e = np.asarray(eye, float)
    hits = {}
    for t in tris:
        if not len(t["P"]):
            continue
        P = t["P"] + o
        q = project(P.reshape(-1, 3), eye, at, size_).reshape(-1, 3, 2)
        a, b, cc = q[:, 0], q[:, 1], q[:, 2]
        def side(p1, p2):
            return (p2[:, 0] - p1[:, 0]) * (px[1] - p1[:, 1]) - (p2[:, 1] - p1[:, 1]) * (px[0] - p1[:, 0])
        s1, s2, s3 = side(a, b), side(b, cc), side(cc, a)
        inside = ((s1 >= 0) & (s2 >= 0) & (s3 >= 0)) | ((s1 <= 0) & (s2 <= 0) & (s3 <= 0))
        if inside.any():
            dist = float(np.linalg.norm(P[inside].mean(1) - e, axis=1).min())
            hits[t["obj"]] = min(hits.get(t["obj"], 1e9), dist)
    return sorted(hits, key=hits.get)[:8]


def _shimmer(seen, mine, where=False):
    """(z-fight pixels, thin-shimmer pixels, edge pixels) of the object's pixels `mine` (grown by 3) over pictures a
    hair apart. A z-fight is a patch: a jumping pixel whose 5x5 window mostly jumps, inside the object (its 3x3 all the
    object's). The rest of the jumping pixels are thin features and edges moving by a pixel."""
    from PIL import ImageFilter
    s = np.stack([np.asarray(i, np.int16) for i in seen])
    jump = (s.max(axis=0) - s.min(axis=0)).max(axis=2) > 36
    m8 = (mine * 255).astype(np.uint8)
    grown = np.asarray(Image.fromarray(m8).filter(ImageFilter.MaxFilter(7))) > 0
    inside = np.asarray(Image.fromarray(m8).filter(ImageFilter.MinFilter(3))) > 0
    dense = np.asarray(Image.fromarray((jump * 255).astype(np.uint8)).filter(ImageFilter.BoxBlur(2))) > 160
    fight = jump & dense & inside
    thin = jump & grown & ~fight
    a = s[0]
    edge = np.zeros(jump.shape, bool)
    edge[:, 1:] = np.abs(np.diff(a, axis=1)).max(axis=2) > 24
    edge[1:] |= np.abs(np.diff(a, axis=0)).max(axis=2) > 24
    if where:
        return fight, thin
    return int(fight.sum()), int(thin.sum()), int((edge & grown).sum())


# ---------------------------------------------------------------------------------------------------- shader packs, speed
def _pack(lab, name):
    g = lab.p.g
    g.js("(n) => window.__shaderPack(n)", name)
    if name:
        g.wait_until(lambda: (g.js("() => window.__shaderPackStatus()") or "\n").split("\n")[1].strip() == "Active",
                     f"{name} active", 240000)
    lab.page.wait_for_timeout(4000)


@pytest.mark.skipif(not os.environ.get("SMP_CAR_PACKS"), reason="SMP_CAR_PACKS not set")
@pytest.mark.parametrize("pack", PACKS)
def test_shader_pack(lab, geometry, pack):
    """The same views under each curated shader pack: sides, above, inside, doors open, lamps at night, far away."""
    _pack(lab, pack)
    try:
        for car in [c for c in PICK if c in THREE]:
            g = geometry[car]
            c, d = middle(g), size(g) * 1.05 + 0.6
            shots, on = [], {"running": True, "rpm": 900, "headlight": True}
            s = lab.show(stand(car, g), time=0)
            views = [(str(y), orbit(c, d, y, 18), c) for y in (20, 65, 110, 155, 200, 245, 290, 335)]
            views += [("above", orbit(c, d * 1.2, 1, 80), c), ("2 blocks", orbit(c, size(g) / 2 + 1.5, 30, 12), c), ("16 blocks", orbit(c, 16, 30, 12), c)]
            for name, eye, at in views:
                lab.look(eye, at)
                lab.page.wait_for_timeout(600)
                im = lab.shot()
                assert magenta(im) == 0
                shots.append((f"{car} {name}", im.resize((SW, SH))))
            lab.turn(s["on"]["1"]["eyes"][0], 0, 20)
            lab.page.wait_for_timeout(600)
            shots.append((f"{car} inside", lab.shot().resize((SW, SH))))
            lab.qol.con.run("time set 18000")
            lab.page.wait_for_timeout(2000)
            for name, yaw, v in (("night, off", 30, {}), ("headlights", 30, on), ("headlights", 335, on), ("braking", 200, {**on, "brake": 1})):
                lab.show(stand(car, g, vars=v), time=1000)
                lab.look(orbit(c, d, yaw, 14), c)
                lab.page.wait_for_timeout(1500)
                shots.append((f"{car} {name} {yaw}", lab.shot().resize((SW, SH))))
            lab.qol.con.run("time set 5000")
            lab.page.wait_for_timeout(1500)
            grid(shots, OUT / f"{car}-pack-{pack.split('-')[0].split('_')[0].lower()}.png", 4, SW, SH)
    finally:
        lab.qol.con.run("time set 5000")
        _pack(lab, None)


def test_twenty_cars(lab, geometry):
    """What 20 moving cars in view cost (written down in § Client). Numbers, not a pass mark: the machine decides them."""
    rows = []
    centre = (X, GROUND + 1, Z)
    lab.look(orbit(centre, 24, 20, 25), centre)
    lab.qol.con.run("time set 18000")
    frames = """ms => new Promise(r => { const t = []; let last = performance.now(), end = last + ms;
        const f = n => { t.push(n - last); last = n; n < end ? requestAnimationFrame(f) : r(t.slice(2).sort((a, b) => a - b)); };
        requestAnimationFrame(f); })"""
    for n in (0, 5, 20, 20, 6):
        lit = len(rows) >= 3
        driving = len(rows) == 4                    # 6 lit cars driving circles past the camera: moving light blocks
        cars = []
        for i in range(n):
            if driving:
                car = CARS[i % len(CARS)]
                st = stand(car, geometry[car], vars={"running": True, "rpm": 3000, "headlight": True},
                           drive={"speed": 20, "turn": 40 + 5 * i}, ypr=[60 * i, 0, 0])
                st["at"][0] += (i % 3 - 1) * 6
                st["at"][2] += (i // 3 - 0.5) * 10
                cars.append(st)
                continue
            car = CARS[i % len(CARS)]
            st = stand(car, geometry[car], vars={"running": True, "rpm": 3000, "speed": 10, "velocity": 10, "headlight": lit})
            st["at"][0] += (i % 5 - 2) * 4
            st["at"][2] += (i // 5 - 1.5) * 8
            cars.append(st)
        lab.show(*cars)
        lab.page.wait_for_timeout(2000)
        t = lab.page.evaluate(frames, 6000)
        s = lab.state()
        rows.append({"cars": n, "lamps": lit, "driving": driving, "median ms": round(t[len(t) // 2], 2), "95 % ms": round(t[int(len(t) * .95)], 2),
                     "fps": round(1000 * len(t) / sum(t), 1), "ours ms": round(s["ms"], 2), "quads": s["quads"], "drawn": s["drawn"]})
        assert s["drawn"] == n or driving and 0 < s["drawn"] <= n    # (driving circles take some out of view)
    lab.shot().save(OUT / "twenty.png")
    # what the drawn-triangle masks cost when a car's files arrive (built once per car model, § Client)
    masks = []
    for car in CARS:
        o = lab.show(stand(car, geometry[car]), time=0)["on"]["1"]
        masks.append(f"{car}: masked meshes built in {o['maskMs']:.1f} ms, {o['maskQuads']} quads")
    (OUT / "twenty-masks.txt").write_text("\n".join(masks) + "\n")
    print("\n" + "\n".join(masks))
    (OUT / f"twenty-{'gpu' if os.environ.get('SMP_GPU') == '1' else 'swiftshader'}.json").write_text(json.dumps(rows, indent=1))
    print("\n" + "\n".join(map(str, rows)))
    lab.show(time=0)
    lab.qol.con.run("time set 5000")


def _road(eye_h, size):
    """Pixels of the road 5-15 blocks ahead and 1.5 to each side, from a driver's eye looking 8 degrees down."""
    from PIL import ImageDraw
    at = (0, eye_h - math.tan(math.radians(8)) * 10, 10)
    pts = project([(-1.5, 0, 5), (1.5, 0, 5), (1.5, 0, 15), (-1.5, 0, 15)], (0.0001, eye_h, 0), at)
    kx, ky = size[0] / VIEW[0], size[1] / VIEW[1]
    im = Image.new("L", size, 0)
    ImageDraw.Draw(im).polygon([(x * kx, y * ky) for x, y in pts], fill=255)
    return np.asarray(im) > 0


@pytest.mark.parametrize("car", PICK)
def test_body_follows_the_physics(lab, geometry, car):
    """At rest and on a straight the packs' own body roll and pitch are 0 (CARS-PLAN Later owner decisions, item 14):
    the lean inputs are fed as true values and the pack's running sum ("delta") follows them, so nothing is left over;
    also right after a corner, once the car is back on a straight."""
    g = geometry[car]
    on = {"running": True, "rpm": 2500, "gear": 3}
    rows = []
    try:
        for name, drive in (("at rest", None), ("straight 20 blocks/s", {"speed": 20}),
                            ("turning 20 blocks/s", {"speed": 20, "turn": 45})):
            lab.show(stand(car, g, vars=on, **({"drive": drive} if drive else {})), time=None)
            lab.page.wait_for_timeout(3000)              # 60 ticks of the car's own modifiers
            st = lab.state()["on"]["1"]
            rows.append((name, st["packRoll"], st["packPitch"]))
        # out of a 2 s corner onto a straight: what the corner put in has to come back out
        lab.show(stand(car, g, vars=on, drive={"speed": 2, "turn": 45, "turnFor": 2}), time=None)   # (slow: it stays in sight)
        # 12 s on: the packs' body lean keeps 0.75 (most cars) or 0.875 (the crocodile) of itself a tick, so what the
        # corner left is down by 0.875^240 = 1e-14 by then (at 6 s the crocodile still had 1.6e-7 of 1.1e-7 x its peak)
        lab.page.wait_for_timeout(14000)
        st = lab.state()["on"]["1"]
        rows.append(("straight after the corner", st["packRoll"], st["packPitch"]))
    finally:
        lab.show(time=0)
    text = "\n".join(f"{n:>26}: pack body_roll {r:+.6f}, body_pitch {p:+.6f}" for n, r, p in rows)
    (OUT / f"{car}-body.txt").write_text(text + "\n")
    print("\n" + text)
    # a fresh car at rest or on a straight: exactly 0. After a corner the running sum gets back what went in, but the
    # yaw term (0.005 x turn_indicator) adds in floating point, so a rounding remainder near 1e-17 can stay: 1e-9 units
    # is a billionth of a degree of lean
    bad = [r for r in rows if r[0] in ("at rest", "straight 20 blocks/s") and (r[1] != 0 or r[2] != 0)]
    bad += [r for r in rows if r[0] == "straight after the corner" and (abs(r[1]) > 1e-9 or abs(r[2]) > 1e-9)]
    assert not bad, f"{car}: the pack leans the body with no corner or stop: {bad}"


@pytest.fixture(scope="module")
def physics_lean(tmp_path_factory):
    """Every car's physics in a steady 8 m/s² corner at 50 km/h and a hard stop (client/test/physprobe LeanProbe on the
    cars/physics library, with the pack's geometry): roll, pitch and each wheel's travel."""
    import subprocess
    out = tmp_path_factory.mktemp("physprobe")
    (OUT / "lean-summary.txt").unlink(missing_ok=True)      # test_lean appends one line per car and scene
    root = STACK.parent.parent.parent
    src = [str(p) for p in (root / "cars/physics/src/main/java").rglob("*.java")]
    src += [str(root / "cars/physics/src/test/java/fun/cuzzilla/smp/cars/physics/Json.java"),
            str(root / "client/test/physprobe/fun/cuzzilla/smp/cars/physics/LeanProbe.java")]
    r = subprocess.run(["javac", "-nowarn", "-d", str(out), *src], capture_output=True, text=True, timeout=300)
    assert r.returncode == 0, r.stderr[-3000:]
    r = subprocess.run(["java", "-cp", str(out), "fun.cuzzilla.smp.cars.physics.LeanProbe", str(GEOMETRY)],
                       capture_output=True, text=True, timeout=600)
    assert r.returncode == 0, r.stderr[-3000:]
    return json.loads(r.stdout)


def _lean_readers(car):
    """Every op in the pack that turns something by body_roll / body_pitch: (where, var, axis) with where = an object
    name or "seat <n>" (a slot), and the body object's own axis for the sum."""
    import zipfile
    with zipfile.ZipFile(STACK.parent.parent / "cars" / "smp-cars.zip") as z:
        j = json.loads(z.read(f"assets/smpcars/cars/{car}/car.json"))
    out = []
    for o in j["objects"]:
        for op in o.get("ops") or []:
            if op.get("op") == "rot" and op.get("var") in ("body_roll", "body_pitch"):
                out.append((o["name"], op["var"], op.get("axis") or [0, 0, 0]))
    for sl in j["slots"]:
        for op in sl.get("ops") or []:
            if op.get("op") == "rot" and op.get("var") in ("body_roll", "body_pitch"):
                out.append((f"{sl.get('type', 'slot')} {sl['slot']}", op["var"], op.get("axis") or [0, 0, 0]))
    direct = {}
    for sl in j["slots"]:
        part = j["parts"].get(sl.get("part") or "", {})
        for m in part.get("modifiers") or []:
            if any(op.get("var") in ("acceleration", "lateral_acceleration") for op in m.get("ops") or []):
                direct.setdefault(sl["slot"], []).extend(mm["var"] for mm in part["modifiers"])
    return j, out, {k: sorted(set(v)) for k, v in direct.items()}


def _wheel_travel(j, probe):
    """The physics' wheel travel (by wheel position) in car.json's wheel order: nearest by side and axle."""
    out = []
    for w in j["wheels"]:
        x, z = w["pos"][0], w["pos"][2]
        best = min(probe, key=lambda p: (np.sign(p[0]) != np.sign(x), abs(p[1] - z) + abs(p[0] - x)))
        out.append(best[2])
    return out


@pytest.mark.parametrize("car", PICK)
def test_lean(lab, geometry, physics_lean, car):
    """The packs' small motions with the lean inputs fed as true values (CARS-PLAN Later owner decisions, item 14), on top
    of our physics' own lean: a steady 8 m/s² corner at 50 km/h and the peak of a hard stop, each with the physics' roll,
    pitch and wheel travel, someone at the wheel; and the pack's largest seat lean (its clamp). Printed: the physics'
    lean, the pack's extra on the body, the sum, and what every other reader does (seats, aerials, flaps, the
    ornament). Checked: the pack's extra leans the same way as the physics (outwards in the corner, nose down braking),
    and at the largest seat lean the rider's head stays inside the car."""
    b = lab.qol.player(PLAYERS[1][1])
    b.close_any_screen()
    lab.qol.con.run(f"gamemode creative {b.name}")
    g = geometry[car]
    ph = physics_lean[car]
    j, readers, direct = _lean_readers(car)
    watch = ["body_roll", "body_pitch", "sideways_movement_math", "acceleration_math"] + \
        [f"{sl}:{v}" for sl, vs in direct.items() for v in vs]
    body_k = {var: next((ax for name, v, ax in readers if name == "body" and v == var), [0, 0, 0]) for var in ("body_roll", "body_pitch")}
    on = {"running": True, "rpm": 2500, "gear": 3, "ignition": True}
    c = middle(g)
    d = size(g) * 0.9 + 1.5
    shots, lines, bad, big_shots = [], [], [], []
    cor, stop = ph["corner"], ph["stop"]
    right = 1 if cor["yawRight"] else -1
    scenes = [("corner", [0, cor["pitch"], cor["roll"]], _wheel_travel(j, cor["travel"]),
               {**on, "speed": cor["speed"], "velocity": cor["speed"], "lateral": right * cor["lateral"],
                "yawRate": right * math.degrees(cor["lateral"] / cor["speed"]) / 20}),
              ("hard stop", [0, stop["peakPitch"], 0], _wheel_travel(j, stop["travel"]),
               {**on, "speed": stop["atSpeed"], "velocity": stop["atSpeed"], "brake": 1, "acceleration": -stop["decelAtPeak"] / 400}),
              ("largest seat lean", [0, 0, 0], [0] * len(j["wheels"]),
               {**on, "speed": 14, "velocity": 14, "lateral": 40.0, "yawRate": 0.0})]
    try:
        for name, ypr, travel, vars_ in scenes:
            lab.qol.con.run(f"tp {b.name} {X + 6} {GROUND} {Z + 6} 0 0")
            st = lab.show(stand(car, g, ypr=ypr, riders={"0": b.name}, vars={**vars_, "wheelTravel": travel}, watch=watch), time=None)
            lab.page.wait_for_timeout(3000)            # 60 ticks: the chains settle
            st = lab.state()["on"]["1"]
            eye = st["eyes"][0]
            lab.qol.con.run(f"tp {b.name} {eye[0]:.4f} {eye[1] - 1.62:.4f} {eye[2]:.4f}")
            lab.page.wait_for_timeout(600)
            st = lab.state()["on"]["1"]
            wv = st["watch"]
            roll_u, pitch_u = wv["body_roll"], wv["body_pitch"]
            # the body object's extra turn: units x its axis (z turns about the length: + raises the left side = leans
            # right; x about the width: + drops the nose), the right-hand rule as the ops apply it
            extra_roll = roll_u * body_k["body_roll"][2]
            extra_pitch = pitch_u * body_k["body_pitch"][0]
            phys_roll, phys_pitch = ypr[2], ypr[1]
            lines.append(f"{name}: physics roll {phys_roll:+.2f}°, pitch {phys_pitch:+.2f}° | pack body_roll {roll_u:+.3f} u, "
                         f"body_pitch {pitch_u:+.3f} u -> body extra roll {extra_roll:+.2f}°, pitch {extra_pitch:+.2f}° | "
                         f"sum roll {phys_roll + extra_roll:+.2f}°, pitch {phys_pitch + extra_pitch:+.2f}°")
            for where, var, ax in readers:
                if where == "body":
                    continue
                u = roll_u if var == "body_roll" else pitch_u
                lines.append(f"    {where}: {var} turns it {u * ax[0]:+.2f}° about x, {u * ax[1]:+.2f}° about y, {u * ax[2]:+.2f}° about z")
            for k2, v in wv.items():
                if ":" in k2:
                    lines.append(f"    part slot {k2}: {v:+.4f}")
            if name in ("corner", "hard stop"):
                tot, alone = (phys_roll + extra_roll, phys_roll) if name == "corner" else (phys_pitch + extra_pitch, phys_pitch)
                what = "roll" if name == "corner" else "pitch"
                seen_line = (f"{car:16} {name:9}: a watcher sees {tot:+.2f}° of {what} (physics alone {alone:+.2f}°, "
                             f"the pack adds {tot - alone:+.2f}°, x{tot / alone:.2f})" if abs(alone) > 1e-9 else
                             f"{car:16} {name:9}: a watcher sees {tot:+.2f}° of {what} (physics alone 0)")
                lines.append("    " + seen_line.split(": ", 1)[1])
                with open(OUT / "lean-summary.txt", "a") as f:
                    f.write(seen_line + "\n")
            if name == "corner" and abs(phys_roll) > 0.2 and extra_roll * phys_roll < 0:
                bad.append(f"corner: the pack leans the body {extra_roll:+.2f}° against the physics' {phys_roll:+.2f}°")
            if name == "hard stop" and phys_pitch > 0.2 and extra_pitch < 0:
                bad.append(f"hard stop: the pack lifts the nose {extra_pitch:+.2f}° while the physics dives {phys_pitch:+.2f}°")
            if name == "largest seat lean":
                # the head: a 0.5 block cube on the eyes; inside the car's box with the roof and doors around it
                lo, hi = np.asarray(g["bbox"]["min"], float), np.asarray(g["bbox"]["max"], float)
                o = np.asarray(stand(car, g)["at"], float)
                he = np.asarray(eye, float) - o
                top = he[1] + 0.25
                side = max(abs(he[0]) + 0.25 - max(abs(lo[0]), abs(hi[0])), 0)
                lines.append(f"    the driver's head at the largest seat lean: top {top:.2f} (car's top {hi[1]:.2f}), "
                             f"{side:.2f} past the side")
                if side > 0:
                    bad.append(f"largest seat lean: the head pokes {side:.2f} out of the side")
            for k2, (yaw, pit) in (("from behind", (180, 12)), ("from the side", (90, 8))):
                lab.look(orbit(c, d, yaw, pit), c)
                full = lab.shot()
                shots.append((f"{car} {name}, {k2}", full.resize((SW, SH))))
                if name == "hard stop" and k2 == "from the side":
                    big_shots.append((f"{car} hard stop from the side", full))
            if name == "largest seat lean":
                lab.look((eye[0], eye[1] + 0.15, eye[2] + 1.4), eye)
                shots.append((f"{car} {name}, the driver from ahead", lab.shot().resize((SW, SH))))
    finally:
        lab.qol.con.run(f"tp {b.name} {X + 200} {GROUND} {Z + 200}")
        lab.show(time=0)
    grid(shots, OUT / f"{car}-lean.png", 2, SW, SH)
    big = big_shots[0][1] if big_shots else None
    if big is not None:
        big.save(OUT / f"{car}-lean-stop.png")              # the hard stop from the side at full size, to judge the dive
    (OUT / f"{car}-lean.txt").write_text("\n".join(lines) + "\n")
    print("\n" + "\n".join(lines))
    assert not bad, f"{car}: {bad}"


@pytest.mark.parametrize("car", PICK)
def test_headlights_while_driving(lab, geometry, car):
    """At night, from the driver's eye, at 10/20/30 blocks/s on a straight and in a turn: the road 5-15 blocks ahead per
    frame (screen pixels and the client's block light there). Looks for pulsing and for the car outrunning its light."""
    import base64
    g = geometry[car]
    on = {"running": True, "rpm": 2500, "gear": 3, "headlight": True}
    lab.qol.con.run(f"gamemode spectator {lab.name}")
    lab.qol.con.run("time set 18000")
    cdp = lab.page.context.new_cdp_session(lab.page)
    frames = []

    def got(e):
        frames.append((e["metadata"]["timestamp"], e["data"]))
        cdp.send("Page.screencastFrameAck", {"sessionId": e["sessionId"]})
    cdp.on("Page.screencastFrame", got)
    rows, plots = [], []
    try:
        for speed in (10, 20, 30):
            for turn in (0, 45):
                lab.show(time=None)
                lab.qol.con.run(f"tp {lab.name} {X} {GROUND + 2} {Z}")       # back where the chunks are loaded
                lab.page.wait_for_timeout(2500)
                frames.clear()
                car_at = stand(car, g, vars=on, drive={"speed": speed, "turn": turn, "follow": 0})
                lab.show(car_at, time=None)
                cdp.send("Page.startScreencast", {"format": "jpeg", "quality": 70, "everyNthFrame": 1})
                lab.page.wait_for_timeout(9000)          # the lab page draws ~10 fps while screencasting: 8 s to judge
                cdp.send("Page.stopScreencast")
                st = lab.state()
                lit = [(t / 1000, v) for t, v in st["trace"] if t > 1000]
                pix, ts = [], []
                mask = None
                for t, data in frames:
                    im = Image.open(io.BytesIO(base64.b64decode(data))).convert("L")
                    if mask is None:
                        mask = _road(max(0.6, GROUND_EYE(st)), im.size)
                    pix.append(float(np.asarray(im, float)[mask].mean()))
                    ts.append(t)
                ts = [t - ts[0] for t in ts] if ts else []
                keep = [i for i, t in enumerate(ts) if t > 1.0]
                p = np.array([pix[i] for i in keep]) if keep else np.zeros(1)
                steps = np.abs(np.diff(p)) / max(p.mean(), 1) if len(p) > 1 else np.zeros(1)
                lv = np.array([v for _, v in lit]) if lit else np.zeros(1)
                lsteps = np.abs(np.diff(lv)) if len(lv) > 1 else np.zeros(1)
                name = f"{speed} blocks/s, {'turning' if turn else 'straight'}"
                rows.append((name, round(float(p.mean()), 1), round(float(p.std() / max(p.mean(), 1)), 3),
                             round(float(np.percentile(steps, 95)), 3), round(float(lv.mean()), 2), round(float(lv.min()), 2), len(lv),
                             round(float(np.percentile(lsteps, 95)), 2), round(float(lsteps.max()), 2), len(p)))
                plots.append((name, [ts[i] for i in keep], list(p), lit))
                if frames:
                    last = Image.open(io.BytesIO(base64.b64decode(frames[-1][1]))).convert("RGB")
                    last.save(OUT / f"{car}-drive-{speed}-{'turn' if turn else 'straight'}.png")
    finally:
        try:
            cdp.send("Page.stopScreencast")
        except Exception:
            pass
        lab.show(time=0)
        lab.qol.con.run("time set 5000")
    _trace_picture(plots, OUT / f"{car}-drive-trace.png")
    text = "\n".join(f"{r[0]:>26}: block light ahead mean {r[4]:5.2f} min {r[5]:5.2f}, frame step 95% {r[7]:.2f} max {r[8]:.2f} "
                     f"({r[6]} frames); screen road {r[1]:6.1f}, spread {r[2]:.3f}, step 95% {r[3]:.3f} ({r[9]} screencast frames)" for r in rows)
    (OUT / f"{car}-drive.txt").write_text(text + "\n")
    print("\n" + text)
    # the client's own light on the road ahead, every frame (the screencast drops frames: its pixels are only a picture)
    assert all(r[6] > 60 for r in rows), f"{car}: too few frames to judge: {rows}"
    assert all(r[5] > 6 for r in rows), f"{car}: the car outruns its own light (block light ahead fell to {min(r[5] for r in rows)})"
    assert all(r[7] < 1.0 for r in rows), f"{car}: the light on the road pulses (95 % of frame steps under {max(r[7] for r in rows)} levels)"


def GROUND_EYE(st):
    return st["on"]["1"]["eyes"][0][1] - GROUND


def _trace_picture(plots, path):
    from PIL import ImageDraw
    w, h = 900, 160
    im = Image.new("RGB", (w, h * len(plots)), (20, 20, 20))
    d = ImageDraw.Draw(im)
    for k, (name, ts, p, lit) in enumerate(plots):
        y0 = k * h
        d.text((6, y0 + 4), name + "  (white: road pixels; orange: block light x 10)", fill=(230, 230, 230))
        if len(p) > 1:
            lo, hi = min(p) - 2, max(p) + 2
            pts = [(40 + (t - 1) / 4 * (w - 60), y0 + h - 12 - (v - lo) / max(hi - lo, 1) * (h - 30)) for t, v in zip(ts, p)]
            d.line(pts, fill=(255, 255, 255), width=1)
        if len(lit) > 1:
            pts = [(40 + (t - 1) / 4 * (w - 60), y0 + h - 12 - v * 10 / 150 * (h - 30)) for t, v in lit]
            d.line(pts, fill=(255, 150, 40), width=1)
    im.save(path)


def _has_trunk(car):
    import zipfile
    with zipfile.ZipFile(STACK.parent.parent / "cars" / "smp-cars.zip") as z:
        return bool(json.loads(z.read(f"assets/smpcars/cars/{car}/car.json")).get("trunk_seat"))


@pytest.mark.parametrize("car", PICK)
def test_trunk_seat(lab, geometry, car):
    """The joke seat (owner, item 8): someone in full armour lying in the trunk. Lid closed: nothing of them is seen
    from anywhere, name tag included, nothing pokes through the bodywork. Lid open: there they are. And their own view:
    dark with the lid closed, light coming in when it opens."""
    if not _has_trunk(car):
        pytest.skip(f"{car} has no trunk seat")
    b = lab.qol.player(PLAYERS[1][1])
    b.close_any_screen()
    lab.qol.con.run(f"gamemode creative {b.name}")
    for slot, item in (("head", "netherite_helmet"), ("chest", "netherite_chestplate"), ("legs", "netherite_leggings"),
                       ("feet", "netherite_boots")):
        lab.qol.con.run(f"item replace entity {b.name} armor.{slot} with minecraft:{item}")
    g = geometry[car]
    c, d = middle(g), size(g) * 0.75 + 1.2
    views = [("left", 90, 12), ("right", 270, 12), ("behind", 180, 20), ("above", 160, 70)]
    shots, bad = [], []
    try:
        eye = lab.show(stand(car, g), time=0)["on"]["1"]["trunkEye"]
        assert eye, f"{car}: no trunk eye"
        for name, yaw, pitch in views:
            lab.look(orbit(c, d, yaw, pitch), c)
            lab.qol.con.run(f"tp {b.name} {X + 200} {GROUND} {Z + 200}")
            lab.show(stand(car, g), time=0)
            lab.page.wait_for_timeout(400)
            empty = lab.shot()
            for opened in (False, True):
                lab.show(stand(car, g, trunk={"rider": b.name, "open": opened}), time=0)
                lab.qol.con.run(f"tp {b.name} {eye[0]:.4f} {eye[1] - 1.62:.4f} {eye[2]:.4f}")    # where the server keeps them
                lab.page.wait_for_timeout(1200 if opened else 600)                                # the lid swings
                im = lab.shot()
                n = int(changed(im, empty, 14).sum())
                shots.append((f"{car} {name}, lid {'open' if opened else 'closed'}: {n} px changed", im.resize((SW, SH))))
                if not opened and n > 30:
                    bad.append(f"{name}: {n} px of the stowaway show with the lid closed")
                    # where: the changed pixels' box, the empty scene beside the closed lid, magnified
                    ys, xs = np.nonzero(changed(im, empty, 14))
                    box = (max(0, xs.min() - 20), max(0, ys.min() - 20), min(im.width, xs.max() + 21), min(im.height, ys.max() + 21))
                    for k, pic in (("empty", empty), ("closed", im)):
                        shots.append((f"{car} {name}: where ({k}, box {box})", pic.crop(box).resize((SW, SH), Image.NEAREST)))
            lab.show(stand(car, g), time=0)
        if not any("open" in t and int(t.split(": ")[1].split()[0]) > 300 for t, _ in shots):
            bad.append("with the lid open the rider is nowhere to be seen")
        # our own view from inside
        lab.qol.con.run(f"tp {b.name} {X + 200} {GROUND} {Z + 200}")
        lab.qol.con.run(f"gamemode creative {lab.name}")
        lab.qol.con.run(f"attribute {lab.name} minecraft:gravity base set 0")
        light = {}
        lab.page.keyboard.press("F1")                       # the HUD back: the dark is drawn there (like a pumpkin's)
        for opened in (False, True):
            lab.show(stand(car, g, trunk={"rider": lab.name, "open": opened}), time=0)
            lab.turn(eye, 180, -70)                         # lying on our back, looking up at the lid
            lab.page.wait_for_timeout(1200)
            im = lab.shot()
            light[opened] = float(np.asarray(im, float).mean())
            shots.append((f"{car} our own view, lid {'open' if opened else 'closed'}: mean {light[opened]:.0f}", im.resize((SW, SH))))
        lab.page.keyboard.press("F1")
        if not light[False] < 25:
            bad.append(f"inside the closed trunk it isn't dark (mean {light[False]:.0f})")
        if not light[True] > light[False] + 30:
            bad.append(f"opening the lid lets no light in ({light[False]:.0f} -> {light[True]:.0f})")
    finally:
        lab.qol.con.run(f"attribute {lab.name} minecraft:gravity base reset")
        lab.qol.con.run(f"gamemode spectator {lab.name}")
        lab.qol.con.run(f"clear {b.name}")
        lab.qol.con.run(f"tp {b.name} {X + 200} {GROUND} {Z + 200}")
        lab.show(time=0)
    grid(shots, OUT / f"{car}-trunk.png", 3, SW, SH)
    assert not bad, f"{car}: {bad}"


@pytest.mark.parametrize("car", PICK)
def test_no_ghost_at_a_distance(lab, geometry, car):
    """The drawn-triangle masks (§ Pack): triangles a texture leaves see-through (a light bar only police paints show,
    slivers) must not come back as a mip ghost far away. From 2 to 48 blocks (the test stack's fog), slightly above, the same picture with the
    masks off ("before") and on: with them, nothing is drawn above the roof (the pack's box is what is drawn). The two
    pictures differ even up close: seen at a slant a surface takes a coarser mip level at any distance, and the light
    bar's mount ghosted flat on the roof. That the masks take away only what is see-through at full size is held
    exactly elsewhere (tools/cars_pack.py tri_drawn, test_no_invisible_triangle_shows_at_a_distance, CarLab masked)."""
    lab.qol.con.run(f"tp {PLAYERS[1][1]} {X + 200} {GROUND} {Z + 200}")
    g = geometry[car]
    lo, hi = g["bbox"]["min"], g["bbox"]["max"]
    y0 = GROUND + ground(g)
    mid = (lo[2] + hi[2]) / 2
    c = middle(g)
    shots, bad, rows = [], [], []
    palette = {}                                       # per view: the colours of the car at 2 blocks (32-steps, grown by one)
    try:
        lab.qol.con.run("time set 6000")
        # the side the masks matter most from: where masks off and on differ most at 16 blocks
        score = []
        for yaw in (0, 30, 60, 90, 120, 150, 180, 210, 240, 270, 300, 330):
            eye = orbit((X, y0 + hi[1], Z), 16 + size(g) / 2, yaw, 0)
            lab.look(eye, (X, y0 + hi[1] - 0.3, Z))
            lab.show(stand(car, g, noMasks=True), time=0)
            lab.page.wait_for_timeout(300)
            b0 = lab.shot()
            lab.show(stand(car, g), time=0)
            lab.page.wait_for_timeout(300)
            score.append((int(changed(b0, lab.shot(), 6).sum()), yaw))
        worst_yaw = max(score)[1]
        rows.append(f"{car} masks off vs on at 16 blocks, by side: {sorted(score, reverse=True)}")
        # (no 64-block row: the test stack's view distance is 4 chunks, so its fog starts near 58 blocks and a car at 64
        # is lost in it; in game cars show from 128, the server's display tracking range)
        rows.append("rows stop at 48 blocks: the test stack's view distance 4 fogs from ~58 (in game cars appear at 128)")
        for d in (2, 4, 8, 16, 32, 48):
            for yaw in sorted({worst_yaw, 30}):
                # level with the roof: anything a mip level brings back on top of it stands out against the sky
                eye = orbit((X, y0 + hi[1], Z), d + size(g) / 2, yaw, 0)
                at = (X, y0 + hi[1] - 0.3, Z)
                lab.look(eye, at)
                lab.show(time=0)
                lab.page.wait_for_timeout(400)
                empty = lab.shot()
                lab.show(stand(car, g, noMasks=True), time=0)
                lab.page.wait_for_timeout(500)
                before = lab.shot()
                lab.show(stand(car, g), time=0)
                lab.page.wait_for_timeout(300)
                after = lab.shot()
                # above the roof: every pixel above the projected top face of the box (+1 px), within its columns
                top = project([(X + x, y0 + hi[1], Z - mid + z) for x in (lo[0], hi[0]) for z in (lo[2], hi[2])], eye, at)
                xs = [p[0] for p in top]
                x1, x2 = int(max(0, min(xs) - 2)), int(min(VIEW[0] - 1, max(xs) + 2))
                ymin = int(min(p[1] for p in top)) - 1
                region = np.zeros((VIEW[1], VIEW[0]), bool)
                if ymin > 0:
                    region[:ymin, x1:x2 + 1] = True
                ghost_b = int((changed(before, empty, 6) & region).sum())
                ghost_a = int((changed(after, empty, 6) & region).sum())
                diff = int(changed(before, after, 6).sum())
                # the shadow never lighter than the ground it lies on (fog must not tint it pale)
                lab.show(stand(car, g, noShadow=True), time=0)
                lab.page.wait_for_timeout(300)
                bare = np.asarray(lab.shot(), float).mean(axis=2)
                lighter = int(((np.asarray(after, float).mean(axis=2) - bare) > 8).sum())
                if lighter:
                    bad.append(f"{d} blocks yaw {yaw}: {lighter} px lighter with the shadow than without")
                # no colour far outside what the car shows up close from the same side (a mip level bleeding a colour
                # that is never drawn at full size)
                car_px = changed(after, empty, 6)
                q = (np.asarray(after, int) // 32)[car_px]
                if d == 2:
                    grown = set()
                    for c3 in {tuple(v) for v in q}:
                        for dr in (-1, 0, 1):
                            for dg in (-1, 0, 1):
                                for db in (-1, 0, 1):
                                    grown.add((c3[0] + dr, c3[1] + dg, c3[2] + db))
                    palette[yaw] = grown
                odd = sum(1 for v in q if tuple(v) not in palette[yaw])
                if odd > max(3, 0.01 * len(q)):
                    bad.append(f"{d} blocks yaw {yaw}: {odd} of {len(q)} car pixels in colours the car never shows close up")
                rows.append(f"{car} {d:>2} blocks yaw {yaw}: above the roof before {ghost_b} px, after {ghost_a} px; "
                            f"before vs after {diff} px; shadow lighter {lighter} px; odd colours {odd} of {len(q)}")
                if ghost_a:
                    bad.append(f"{d} blocks yaw {yaw}: {ghost_a} px above the roof with the masks")
                k = max(1.0, 160 / max(1, x2 - x1))
                box = (max(0, x1 - 20), max(0, ymin - 40), min(VIEW[0], x2 + 20), min(VIEW[1], ymin + 120))
                for name, im in (("before", before), ("after", after)):
                    crop = im.crop(box)
                    crop = crop.resize((int(crop.width * k), int(crop.height * k)), Image.NEAREST)
                    shots.append((f"{car} {d} b yaw {yaw} {name}", crop.resize((SW, SH))))
    finally:
        lab.qol.con.run("time set 5000")
        lab.show(time=0)
    (OUT / f"{car}-ghost.txt").write_text("\n".join(rows) + "\n")
    grid(shots, OUT / f"{car}-ghost.png", 4, SW, SH)
    assert not bad, f"{car}: {bad}"

