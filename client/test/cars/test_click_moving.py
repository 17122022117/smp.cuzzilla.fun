"""Clicking a car that drives past (docs/CARS-PLAN.md § Driving client): a watcher sees the car where its playback
draws it, some tens of ms in the past, while its click boxes are vanilla Interaction entities the client puts where the
server last said. This measures how far the boxes lead the picture at 5, 10 and 15 m/s on three links, and then clicks:
the crosshair on the visible rear door, on the visible tail and on the air ahead of the nose of a car passing at about
10 m/s, one use click on the very frame the drawn car is there (the client's test request "useat"), and what the server
did with it. A measurement: it asserts that it measured, the numbers are for a ruling.

    SMP_CAR_LAG=1 SMP_STACK=stack-d2 SMP_GPU=1 SMP_SITE=... .venv/bin/python -m pytest -q -s cars/test_click_moving.py
"""
import json
import os
import statistics

import pytest

from qol_fixtures import PLAYERS
from stack import STACK

from .carkit import ask, car_of, clicks, get_in, get_out, place, server_car, shot, spawn, state, stop, wait
from .conftest import GEOMETRY, LAG, SHOTS

A, B = PLAYERS[0][1], PLAYERS[1][1]
MODEL = "diplomat"
REPORT: dict = {}
KNOWN: dict = {}                                            # what the first drive learns: where the car does 10 m/s

LINKS = {"no added delay": (0, 0, 0.0, 0), "ping 60 ms": (30, 0, 0.0, 0), "ping 250 ms": (125, 0, 0.0, 0)}

pytestmark = pytest.mark.skipif(not LAG, reason="needs the delay relay: SMP_CAR_LAG=1")


def geometry() -> dict:
    with open(GEOMETRY) as f:
        return json.load(f)["cars"][MODEL]


@pytest.fixture(scope="module")
def scene(cars):
    env = cars
    a, b = env.player(A), env.player(B)
    for cmd in ("gamerule spawn_mobs false", "time set 6000", "weather clear", f"gamemode survival {A}", f"gamemode survival {B}",
                f"clear {A}", f"clear {B}"):
        env.con.run(cmd)
    for d in (a, b):
        d.close_any_screen()
        wait(lambda: state(d) and state(d)["hello"], why=f"{d.name}: the car channel never came up")
    yield env, a, b
    env.lag.set(0, 0, 0, 0)
    (STACK / "car-click-moving.json").write_text(json.dumps(REPORT, indent=1))
    print("\nCAR CLICK MOVING " + json.dumps(REPORT, indent=1))


def origin(env, car: int) -> tuple[float, float]:
    """The car's model origin on the server (its entity: seats and boxes are measured from it): x, z."""
    row = next(c for c in env.con.test("state", "cars")["cars"] if c["car"] == car)
    num = r"(-?[\d.]+(?:E-?\d+)?)[df]"
    pos = env.con.run(f"data get entity {row['uuid']} Pos", expect=rf"\[{num}, {num}, {num}\]")
    return float(pos.group(1)), float(pos.group(3))


def start(env, a, b, x, z, watcher_z, side, pitch):
    """A fresh car at the start of a lane along +z with A at the wheel, B beside the lane looking across it."""
    for d in (a, b):
        if state(d)["car"]:
            get_out(d)
    env.lag.set(0, 0, 0, 0)
    place(env, a, x, z)
    place(env, b, x + side, watcher_z, yaw=-90, pitch=pitch)
    a.page.wait_for_timeout(1000)
    car = spawn(env, A, MODEL, 4)["car"]
    for d in (a, b):
        wait(lambda: car_of(state(d), car) and car_of(state(d), car)["loaded"], 60, why=f"{d.name}: no car")
    get_in(a, car, 0, env)
    return car


def median(v):
    return round(statistics.median(v), 3) if v else None


@pytest.mark.parametrize("n,link", list(enumerate(LINKS)))
def test_how_far_the_click_boxes_lead_the_drawn_car(scene, n, link):
    env, a, b = scene
    x, z = 12000.5 + 200 * n, 4000.5
    car = start(env, a, b, x, z, z + 45, side=-8, pitch=6)
    env.lag.set(*LINKS[link])
    b.page.wait_for_timeout(2000)
    b.g.js("() => { window.__smpCarTrace = []; window.__smpCarBoxes = []; }")
    b.page.wait_for_timeout(1000)                           # the car at rest: where the boxes' middle is on the drawn car
    a.page.keyboard.down("w")
    a.page.wait_for_timeout(5500)
    a.page.keyboard.up("w")
    rows, boxes = b.g.js("() => { const r = [window.__smpCarTrace, window.__smpCarBoxes]; window.__smpCarTrace = null; window.__smpCarBoxes = null; return r; }")
    stop(a, car)
    env.lag.set(0, 0, 0, 0)
    car_at = {r[0]: r for r in rows if r[1] == car}
    both = [(car_at[bx[0]], bx) for bx in boxes if bx[1] == car and bx[0] in car_at and bx[2] > 0]
    assert len(both) > 100, f"the watcher's client gave {len(both)} frames with click boxes near the drawn car (of {len(rows)} car frames)"
    rest = [(bx[4] - r[4], bx[6] - r[4]) for r, bx in both if r[6] < 0.02]
    assert len(rest) > 10, "no frames of the car at rest before the drive"
    off, off_drawn = statistics.median(p[0] for p in rest), statistics.median(p[1] for p in rest)
    out = {"frames": len(both), "click boxes near the car": sorted({bx[2] for _, bx in both}),
           "the boxes' middle ahead of the drawn car's point at rest (blocks)": round(off, 3)}
    for v in (5, 10, 15):
        near = [(r, bx) for r, bx in both if v - 1 <= r[6] <= v + 1]
        lead = [bx[4] - r[4] - off for r, bx in near]                      # as the pick has them (the entity's position)
        drawn = [bx[6] - r[4] - off_drawn for r, bx in near]              # as a hitbox outline would be drawn this frame
        ms = [1000 * (bx[4] - r[4] - off) / r[6] for r, bx in near]
        out[f"at {v} m/s"] = {"frames": len(near), "lead in blocks (median, min, max)": [median(lead), round(min(lead), 2), round(max(lead), 2)] if lead else None,
                              "lead in ms (median)": median(ms), "lead of the boxes as drawn, blocks (median)": median(drawn)}
    # does the client move the boxes once a tick or every frame? (frames on which the position changed, at speed)
    moving = [(r[0], bx[4]) for r, bx in both if r[6] > 8]
    steps = [moving[i][1] - moving[i - 1][1] for i in range(1, len(moving)) if moving[i][1] != moving[i - 1][1]]
    seconds = (moving[-1][0] - moving[0][0]) / 1000 if len(moving) > 1 else 0
    out["the entity's position at speed"] = {"frames": len(moving), "seconds": round(seconds, 2), "frames on which it changed": len(steps),
                                              "changes a second": round(len(steps) / seconds, 1) if seconds else None,
                                              "largest single step (blocks)": round(max(steps, default=0), 2)}
    out["top speed seen (m/s)"] = round(max(r[6] for r, _ in both), 1)
    REPORT.setdefault("lead", {})[link] = out
    if n == 0:                                               # how far from its start the drawn car's point is when it does 10 m/s
        first = next(r for r, _ in both if r[6] >= 10)
        KNOWN["run"] = first[4] - statistics.median(r[4] for r, _ in both if r[6] < 0.02)
        out["blocks from the start to 10 m/s"] = round(KNOWN["run"], 1)
    for v in (5, 10, 15):
        assert out[f"at {v} m/s"]["frames"] >= 3, f"too few frames at {v} m/s: {out}"


def targets() -> dict:
    """Where on the car the crosshair is when the click goes: blocks ahead of the model's origin (the rear axle)."""
    g = geometry()
    rear_door = [s["pos"] for s in g["seats"] if not s.get("driver") and s["pos"][0] < 0 and s["pos"][2] < 1.0][0][2]
    return {"the visible rear door": rear_door, "the visible tail, 0.4 inside its end": g["bbox_body"]["min"][2] + 0.4,
            "the air 0.75 ahead of the visible nose": g["bbox_body"]["max"][2] + 0.75}


@pytest.mark.parametrize("go", range(4))                    # (where in the boxes' 3-tick step the click falls is chance: four goes each)
@pytest.mark.parametrize("link", list(LINKS))
@pytest.mark.parametrize("target", list(targets()) if GEOMETRY.is_file() else [])
def test_one_click_on_the_car_as_it_is_drawn_passing(scene, link, target, go):
    env, a, b = scene
    assert "run" in KNOWN, "the lead test did not run first"
    fwd = targets()[target]
    n = 3 + list(LINKS).index(link) * 3 + list(targets()).index(target) + 9 * go
    x, z = 12000.5 + 200 * n, 4000.5
    half = geometry()["bbox_body"]["max"][0]
    car = start(env, a, b, x, z, z + 4 + KNOWN["run"] + fwd, side=-half - 1.55, pitch=23)
    ox, oz = origin(env, car)
    shift = car_of(state(b), car)["z"] - oz                 # the drawn car's point is this far ahead of the model's origin
    # B stands on the passenger side (the car's right = -x) where the car does 10 m/s; their crosshair crosses the lane at watcher_z
    watcher_z = oz + KNOWN["run"] + fwd
    place(env, b, ox - half - 1.55, watcher_z, yaw=-90, pitch=23)
    b.page.wait_for_timeout(600)
    env.lag.set(*LINKS[link])
    b.page.wait_for_timeout(2000)
    clicks(env)
    b.g.js("() => { window.__smpCarUsed = null; }")
    ask(b, f"useat {car} {watcher_z - fwd + shift}")        # the frame the drawn car's `target` is on the crosshair
    b.page.wait_for_timeout(300)
    a.page.keyboard.down("w")
    wait(lambda: b.g.js("() => window.__smpCarUsed") is not None, 15, every=0.02, why="the drawn car never passed the watcher")
    used = json.loads(b.g.js("() => window.__smpCarUsed"))
    if SHOTS:
        shot(b, SHOTS, f"90-click-{list(LINKS).index(link)}-{list(targets()).index(target)}-{go}")
    b.page.wait_for_timeout(1500)
    a.page.keyboard.up("w")
    st = state(b)
    seen = clicks(env)
    sv = server_car(env, car)
    REPORT.setdefault("clicks", {}).setdefault(link, {}).setdefault(target, []).append({
        "the drawn car's speed at the click (m/s)": round(used["speed"], 1),
        "under the crosshair on that frame": used["hit"] + (" " + used["entity"] if used["entity"] else ""),
        "where the look landed, ahead of the drawn car's origin (blocks)": round(used["at"][2] - (used["z"] - shift), 2) if used["hit"] == "ENTITY" else None,
        "the click boxes' middle ahead of the drawn car's point on that frame": round(used["boxZ"] - used["z"], 2) if used["boxes"] else None,
        "clicks on an entity the server saw": len(seen), "seated": st["car"] == car, "seat": st["seat"] if st["car"] == car else None,
        "the server's car past the watcher 1.5 s later (blocks)": round(sv["z"] - watcher_z, 1)})
    stop(a, car)
    env.lag.set(0, 0, 0, 0)
    if state(b)["car"]:
        get_out(b)
    assert used["boxes"] > 0, f"no click boxes near the car on the frame of the click: {used}"
