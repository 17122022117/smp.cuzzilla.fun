"""Every car from every side (docs/CARS-PLAN.md § Client): eight sides, above, below, from every seat, doors open, lamps at
night, every paint, near and far; plus checks a computer can make: nothing missing or see-through, the size on screen is
the pack's, nothing flickers when the camera moves by a hair. For eyes, so the sheets only run when asked:

    SMP_SHEETS=all SMP_GPU=1 SMP_SITE=... .venv/bin/python -m pytest -q qol/test_car_sheets.py
    SMP_SHEETS=diplomat,quad ... ; SMP_CAR_PACKS=1 adds the shader pack sheets

The pictures show the private pack: they stay in the stack folder (gitignored), never commit them.
"""
import json
import math
import os

import numpy as np
import pytest

from car_sheets import VIEW, Lab, changed, flicker, magenta, orbit, project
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
        lab.show(stand(car, g), time=0)
        im = lab.shot()
        lab.show(time=0)
        assert magenta(im) == 0, f"{car} {name}: missing texture"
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
    # far away: 16 and 64 blocks (2 blocks: close to the nose)
    lab.show(stand(car, g), time=0)
    for dist in (2, 16, 64):
        nose = (X, c[1], Z + (g["bbox"]["max"][2] - g["bbox"]["min"][2]) / 2)
        lab.look(orbit(nose if dist == 2 else c, dist, 30, 12), nose if dist == 2 else c)
        im = lab.shot()
        if dist == 64:
            im = im.crop((VIEW[0] // 2 - 120, VIEW[1] // 2 - 68, VIEW[0] // 2 + 120, VIEW[1] // 2 + 67))
        shots.append((f"{car} from {dist} blocks" + (" (cut out)" if dist == 64 else ""), im.resize((SW, SH))))
    grid(shots, OUT / f"{car}-sides.png", 4, SW, SH)


@pytest.mark.parametrize("car", PICK)
def test_size_is_the_packs(lab, geometry, car):
    """From the side and from the front the car's outline is as wide and high as the pack says (cars-geometry.json)."""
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
        m = changed(lab.shot(), empty, 10)
        ys, xs = np.nonzero(m)
        x0, y0, z0 = X, s["at"][1], s["at"][2]
        corners = [(x0 + (hi if i & 1 else lo)[0], y0 + (hi if i & 2 else lo)[1], z0 + (hi if i & 4 else lo)[2]) for i in range(8)]
        px = project(corners, eye, at)
        w, h = np.ptp(px[:, 0]), np.ptp(px[:, 1])
        got_w, got_h = np.ptp(xs) + 1, np.ptp(ys) + 1
        # the box's near corners are nearer than the car's own outline: the outline may be a little smaller, never bigger
        assert 0.80 * w <= got_w <= w + 4 and 0.80 * h <= got_h <= h + 4, \
            f"{car} from {yaw}: {got_w} x {got_h} px, the pack's box is {w:.0f} x {h:.0f}"


@pytest.mark.parametrize("car", PICK)
def test_inside_doors_and_paints(lab, geometry, car):
    g = geometry[car]
    c, d = middle(g), size(g) * 1.05 + 0.6
    s = lab.show(stand(car, g), time=0)
    shots = []
    for i, eye in enumerate(s["on"]["1"]["eyes"]):
        for name, yaw, pitch in (("ahead", 0, 12), ("down at the dash", 0, 40), ("left", -90, 10), ("back", 180, 10)):
            lab.turn(eye, yaw, pitch)
            im = lab.shot()
            assert magenta(im) == 0
            shots.append((f"{car} seat {i + 1}, {name}", im.resize((SW, SH))))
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


@pytest.mark.parametrize("car", PICK)
def test_lamps_at_night(lab, geometry, car):
    g = geometry[car]
    c, d = middle(g), size(g) * 1.05 + 1.5
    lab.qol.con.run("time set 18000")
    try:
        lab.page.wait_for_timeout(2500)
        on = {"running": True, "rpm": 900}
        looks = [("off", 30, {}), ("headlights", 30, {**on, "headlight": True}), ("headlights", 335, {**on, "headlight": True}),
                 ("tail lights", 200, {**on, "headlight": True}), ("braking", 200, {**on, "headlight": True, "brake": 1}),
                 ("reversing", 200, {**on, "headlight": True, "gear": -1}), ("left signal", 30, {**on, "leftSignal": True}),
                 ("both signals", 200, {**on, "leftSignal": True, "rightSignal": True})]
        shots, seen = [], {}
        for name, yaw, v in looks:
            best = None
            # a signal blinks: the brightest of a few moments
            for t in ((0, 6, 12, 18, 24) if "signal" in name else (0,)):
                lab.show(stand(car, g, vars=v), time=1000 + t)
                lab.look(orbit(c, d, yaw, 14), c)
                if name != "off" and best is None:
                    lab.page.wait_for_timeout(700)               # light blocks relight the road
                im = lab.shot()
                if best is None or np.asarray(im, int).sum() > np.asarray(best, int).sum():
                    best = im
            assert magenta(best) == 0
            seen[name, yaw] = best
            shots.append((f"{car} {name}", best.resize((SW, SH))))
        # from the driver's seat: the road ahead is lit
        s = lab.show(stand(car, g, vars={**on, "headlight": True}), time=1000)
        lab.turn(s["on"]["1"]["eyes"][0], 0, 6)
        lab.page.wait_for_timeout(700)
        shots.append((f"{car} the driver's view", lab.shot().resize((SW, SH))))
        lab.show(time=0)
        lab.page.wait_for_timeout(700)
        shots.append(("the same place, no car", lab.shot().resize((SW, SH))))
        assert lab.state()["lights"] == 0, "light blocks left behind"
        grid(shots, OUT / f"{car}-night.png", 4, SW, SH)
        sums = {k: int(np.asarray(v, int).sum()) for k, v in seen.items()}
        assert sums["headlights", 30] > sums["off", 30] * 1.05, sums
        assert sums["braking", 200] > sums["tail lights", 200], sums
    finally:
        lab.qol.con.run("time set 5000")


@pytest.mark.parametrize("car", PICK)
def test_dashboard(lab, geometry, car):
    """The gauges from the driver's eye and straight on: idle, fast, and fast at night with the dash lit; and no piece
    of a gauge fights another when the eye moves by a hair."""
    g = geometry[car]
    idle = {"running": True, "rpm": 900, "gear": 0, "engineTemp": 70, "fuel": 0.9, "odometer": 1234.5, "engineHours": 12.3}
    fast = {**idle, "rpm": 5200, "gear": 3, "speed": 30, "velocity": 30, "engineTemp": 100, "fuel": 0.25}
    shots, bad = [], []
    s = lab.show(stand(car, g, vars=idle), time=0)["on"]["1"]
    eye, dials = s["eyes"][0], s["gauges"]
    assert dials, f"{car} has no gauges"
    near = [d for d in dials if abs(d[0] - eye[0]) < 0.45] or dials
    at = [sum(d[k] for d in near) / len(near) for k in range(3)]
    spread = max(math.dist(d[:3], at) for d in near)
    n = [sum(d[3 + k] for d in near) / len(near) for k in range(3)]
    front = tuple(a + b * (0.16 + spread * 1.2) for a, b in zip(at, n))
    try:
        for name, v, night in (("idle", idle, False), ("30 blocks/s", fast, False), ("30 blocks/s, night", {**fast, "headlight": True}, True)):
            lab.qol.con.run(f"time set {18000 if night else 5000}")
            lab.show(stand(car, g, vars=v), time=0)
            lab.page.wait_for_timeout(1500 if night else 300)
            lab.look(tuple(eye), tuple(at))
            shots.append((f"{car} {name}, the driver's eye", lab.shot().resize((SW * 2, SH * 2))))
            lab.look(front, tuple(at))
            im = lab.shot()
            assert magenta(im) == 0
            shots.append((f"{car} {name}, straight on", im.resize((SW * 2, SH * 2))))
            for k, off in enumerate(((0.05, 0.03, 0), (-0.06, 0.05, 0))):
                e = tuple(a + b for a, b in zip(front, off))
                f = [b - a for a, b in zip(e, at)]
                y0, p0 = -math.degrees(math.atan2(f[0], f[2])), -math.degrees(math.atan2(f[1], math.hypot(f[0], f[2])))
                seen = []
                for i in range(4):
                    lab.turn((e[0] + 0.00012 * i, e[1] + 0.00008 * i, e[2]), y0, p0)
                    seen.append(lab.shot())
                count, _ = flicker(seen)
                if count > 25:
                    bad.append((name, k, count))
    finally:
        lab.qol.con.run("time set 5000")
    grid(shots, OUT / f"{car}-dash.png", 2, SW * 2, SH * 2)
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
    shots = []
    for name, rudder in (("straight", 0), ("full left", -45), ("full right", 45)):
        s = lab.show(stand(car, g, riders={"0": b.name}, vars={"rudder": rudder}), time=0)
        eye = s["on"]["1"]["eyes"][0]
        chest = (eye[0], eye[1] - 0.45, eye[2] + 0.2)
        lab.look(orbit(c, d, 60, 22), c)
        shots.append((f"{car} {name}", lab.shot().resize((SW, SH))))
        for k, at in (("from ahead", (eye[0], eye[1] + 0.35, eye[2] + 1.5)), ("from behind", (eye[0] + 0.35, eye[1] + 0.35, eye[2] - 0.7))):
            lab.look(at, chest if k == "from ahead" else (eye[0], eye[1] - 0.5, eye[2] + 0.6))
            shots.append((f"{car} {name}, {k}", lab.shot().resize((SW, SH))))
        lab.turn(eye, 0, 35)
        shots.append((f"{car} {name}, the driver's eyes", lab.shot().resize((SW, SH))))
    for name, ypr in (("nose down", [0, 25, 0]), ("leaning", [0, 0, 25])):
        s = stand(car, g, riders={"0": b.name}, ypr=ypr)
        s["at"][1] += 2
        lab.show(s, time=0)
        at = (c[0], c[1] + 2, c[2])
        lab.look(orbit(at, d, 60, 15), at)
        shots.append((f"{car} {name}", lab.shot().resize((SW, SH))))
    grid(shots, OUT / f"{car}-riders.png", 4, SW, SH)


@pytest.mark.parametrize("car", PICK)
def test_nothing_flickers(lab, geometry, car):
    """Decals over panels, lenses over lamps: the same view from places less than a pixel apart must look the same."""
    g = geometry[car]
    c = middle(g)
    shots, worst = [], []
    lab.show(stand(car, g), time=0)
    for dist in (5, 16, 40, 64):
        for yaw in (0, 35, 90, 180, 215):
            eye = orbit(c, dist + (0 if dist > 5 else size(g) * 0.4), yaw, 14)
            f = [b - a for a, b in zip(eye, c)]
            y0, p0 = -math.degrees(math.atan2(f[0], f[2])), -math.degrees(math.atan2(f[1], math.hypot(f[0], f[2])))
            seen = []
            for k in range(5):
                e = (eye[0] + 0.0007 * k * dist / 5, eye[1] + 0.0004 * k * dist / 5, eye[2] - 0.0005 * k * dist / 5)
                lab.turn(e, y0, p0)
                seen.append(lab.shot())
            n, bad = flicker(seen)
            worst.append((n, dist, yaw))
            if n > 25:
                a = np.asarray(seen[0]).copy()
                a[bad] = (255, 0, 255)
                from PIL import Image
                shots.append((f"{car} {dist} blocks, {yaw}: {n} px", Image.fromarray(a).resize((SW * 2, SH * 2))))
    if shots:
        grid(shots, OUT / f"{car}-flicker.png", 2, SW * 2, SH * 2)
    assert not shots, f"{car} flickers (pixels, blocks, yaw): {sorted(worst, reverse=True)[:6]}; see {OUT / f'{car}-flicker.png'}"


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
    frames = """ms => new Promise(r => { const t = []; let last = performance.now(), end = last + ms;
        const f = n => { t.push(n - last); last = n; n < end ? requestAnimationFrame(f) : r(t.slice(2).sort((a, b) => a - b)); };
        requestAnimationFrame(f); })"""
    for n in (0, 5, 20, 20):
        lit = len(rows) == 3
        cars = []
        for i in range(n):
            car = CARS[i % len(CARS)]
            st = stand(car, geometry[car], vars={"running": True, "rpm": 3000, "speed": 10, "velocity": 10, "headlight": lit})
            st["at"][0] += (i % 5 - 2) * 4
            st["at"][2] += (i // 5 - 1.5) * 8
            cars.append(st)
        lab.show(*cars)
        lab.page.wait_for_timeout(2000)
        t = lab.page.evaluate(frames, 6000)
        s = lab.state()
        rows.append({"cars": n, "lamps": lit, "median ms": round(t[len(t) // 2], 2), "95 % ms": round(t[int(len(t) * .95)], 2),
                     "fps": round(1000 * len(t) / sum(t), 1), "ours ms": round(s["ms"], 2), "quads": s["quads"], "drawn": s["drawn"]})
        assert s["drawn"] == n
    lab.shot().save(OUT / "twenty.png")
    (OUT / f"twenty-{'gpu' if os.environ.get('SMP_GPU') == '1' else 'swiftshader'}.json").write_text(json.dumps(rows, indent=1))
    print("\n" + "\n".join(map(str, rows)))
    lab.show(time=0)
