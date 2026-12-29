"""Clicking a car that drives past (docs/CARS-PLAN.md § Driving client, "Clicking a car that drives past"): a watcher
sees the car where its playback draws it, some tens of ms in the past, while its click boxes are vanilla Interaction
entities the client moves every third tick. The client therefore picks a passing car as it DRAWS it and sends the car
and the point (C_PICK); the server checks the point and the reach and seats by it.

First a measurement: how far the boxes lead the picture at 5, 10 and 15 m/s on three links (it also learns where the
car does 10, 11, 15 and 16 m/s), and how far a car coasts once its driver got out at 16 m/s. Then the pin, at no added delay, ping 60 and ping 250, the car at 10 and at 15 m/s,
four goes each, one use click on the very frame the drawn car's spot is on the crosshair (the client's test request
"useat"; the client judges the click on the picture on screen when the button went down):
 - the visible rear door (passenger side, the car driven): that seat, 4 of 4;
 - the visible front door of this two-row car (passenger side, driven): the front seat, 4 of 4;
 - the visible tail (its end, seen from behind and beside the lane; the driver got out at speed, so the wheel is free):
   the wheel, 4 of 4;
 - the air 0.75 ahead of the visible nose (passenger side, driven): nothing, 0 of 4;
 - at ping 250 only, the driver's door (driver's side, the driver got out at speed): the wheel, 4 of 4.
A miss fails its go with its cause (what the client noted, the picks the server judged, the clicks it saw); nothing is
tried again.

    SMP_CAR_LAG=1 SMP_STACK=stack-d2 SMP_GPU=1 SMP_SITE=... .venv/bin/python -m pytest -q -s cars/test_click_moving.py
"""
import json
import os
import statistics
import time

import pytest

from qol_fixtures import PLAYERS
from stack import STACK

import math

from .carkit import ask, car_of, clicks, get_in, get_out, picks, place, seats_of, server_car, shot, spawn, state, stop, wait
from .conftest import GEOMETRY, LAG, SHOTS

A, B = PLAYERS[0][1], PLAYERS[1][1]
MODEL = "diplomat"
REPORT: dict = {}
KNOWN: dict = {}                                            # what the first drive learns: where the car does 10 m/s

LINKS = {"no added delay": (0, 0, 0.0, 0), "ping 60 ms": (30, 0, 0.0, 0), "ping 250 ms": (125, 0, 0.0, 0)}
SPEEDS = (10, 15)
RUN_SPEEDS = (10, 11, 15, 16)
EXIT_AT = 16                                                # a driver who gets out at speed does so at 16 m/s (one of RUN_SPEEDS);
                                                            # the car then coasts on its gentle driverless brake (CarSpec), and the
                                                            # click is where the coast run of the third test had it at the click's speed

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
    # the watcher's frame record (supervisor rule 2026-12-23: a run counts if it starts at load < 20 and its frames
    # have a median of 25 fps or more; a go counts if the frames around its press are 50 ms apart or less)
    for d in (a, b):                                                   # uncaught page errors into the console record
        d.page.on("pageerror", lambda e, d=d: d.g.console.append(f"PAGEERROR {e}"))
    # (the game's own frames, recorded by the client: run 6/7's page requestAnimationFrame recorder froze the game loop
    # twice and run 8 without it did not, so no page loop of ours runs beside the game)
    if os.environ.get("SMP_CLICK_FRAMES", "1") != "0":
        b.g.js("() => { if (!window.__smpGf) window.__smpGf = []; }")
    yield env, a, b
    REPORT["watcher console (last 60)"] = b.g.console[-60:]
    fr = b.g.js("() => window.__smpGf || []")
    gaps = [fr[i] - fr[i - 1] for i in range(1, len(fr))]
    REPORT["frame rate"] = {"frames": len(fr), "median fps": round(1000 / statistics.median(gaps), 1) if gaps else None,
                            "share of frames over 50 ms": round(sum(g > 50 for g in gaps) / len(gaps), 3) if gaps else None}
    env.lag.set(0, 0, 0, 0)
    counted = {}
    for t, links in REPORT.get("clicks", {}).items():
        for l, sp in links.items():
            for v, rows in sp.items():
                miss = len([m for m in REPORT.get("set-up misses", []) + REPORT.get("invalid frame", [])
                            if m["target"] == t and m["link"] == l and str(m["speed"]) == v])
                counted[f"{t} | {l} | {v}"] = len(rows) - miss
    REPORT["counted goes per cell (at least 2)"] = counted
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
    a.page.wait_for_timeout(10000)                          # (16 m/s, the fastest go, takes some 7 s)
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
    if n == 0:                                               # how far from its start the drawn car's point is at 10, 11, 15, 16 m/s
        rest_z = statistics.median(r[4] for r, _ in both if r[6] < 0.02)
        for v in RUN_SPEEDS:
            first = next((r for r, _ in both if r[6] >= v), None)
            assert first is not None, f"the car never did {v} m/s in the drive: top {out['top speed seen (m/s)']}"
            KNOWN.setdefault("run", {})[v] = first[4] - rest_z
            out[f"blocks from the start to {v} m/s"] = round(KNOWN["run"][v], 1)
    for v in (5, 10, 15):
        assert out[f"at {v} m/s"]["frames"] >= 3, f"too few frames at {v} m/s: {out}"


def test_how_a_car_coasts_once_its_driver_got_out_at_speed(scene):
    """Where (blocks from the spot the driver got out at EXIT_AT) the driverless car has slowed to each click speed:
    the driverless targets (the tail, the driver's door) are clicked there. The first run took 1 m/s over 6 blocks and
    the car stopped short of the 10 m/s spot: the driverless brake takes about 5 m/s off in those 6 blocks."""
    env, a, b = scene
    x, z = 11000.5, 4000.5                                 # (its own lane: the passing tests use 12000.5 + 200 n)
    car = start(env, a, b, x, z, z + 45, side=-8, pitch=6)
    a.page.keyboard.down("w")
    wait(lambda: car_of(state(a), car)["speed"] >= EXIT_AT, 30, every=0.03, why="the car never got up to speed")
    a.page.keyboard.up("w")
    c0 = car_of(state(a), car)                               # (A's client: a console sample takes 0.3-0.5 s under load, run 4)
    z0 = c0["z"]
    a.sneak(True)                                            # get_out's own steps, sampling the car all the while (run 3:
    rows = [(0.0, round(c0["speed"], 2))]                    # sampled only after get_out returned, the first row was
    t0, out = time.monotonic(), False                        # already 9 blocks on at 8.8 m/s)
    while time.monotonic() - t0 < 15:
        st = state(a)
        sv = car_of(st, car)
        rows.append((round(sv["z"] - z0, 2), round(sv["speed"], 2)))
        if not out and st["car"] == 0 and st["driving"] == 0:
            out = True
            a.sneak(False)
        if sv["speed"] < 0.3:
            break
    assert out, f"{A} never got out: {state(a)}"
    coast = {}
    for v in SPEEDS:
        i = next((i for i, (_, sp) in enumerate(rows) if sp <= v), None)
        assert i, f"the car never slowed to {v} m/s from above it: {rows}"
        (d0, v0), (d1, v1) = rows[i - 1], rows[i]
        coast[v] = round(d0 + (d1 - d0) * (v0 - v) / (v0 - v1), 2)          # (between the two samples about v)
    KNOWN["coast"] = coast
    REPORT["coast"] = {"rows (blocks past the exit spot, m/s)": rows[::5], "click spot past the exit spot (blocks)": coast}


def frozen(d):
    """Fails with what the page shows when its game loop stopped (run 6: the watcher froze after a C_PICK seat):
    the frames counter over 1.5 s, whether requestAnimationFrame still runs, the last state, the console's tail."""
    f0 = state(d)["frames"]
    r0 = d.g.js("() => (window.__smpGf || []).length")
    t0 = d.g.js("() => performance.now()")
    d.page.wait_for_timeout(1500)
    st = state(d)
    if st["frames"] != f0:
        return
    r1 = d.g.js("() => (window.__smpGf || []).length")
    raf = d.g.js("() => new Promise(ok => { let n = 0; const t = performance.now(); const f = () => { n++; "
                 "if (performance.now() - t < 1000) requestAnimationFrame(f); else ok(n); }; requestAnimationFrame(f); })")
    last_gf = d.g.js("() => { const r = window.__smpGf || []; return r.length ? performance.now() - r[r.length - 1] : null; }")
    info = {"frames": st["frames"], "game frames recorded in 1.5 s": r1 - r0, "ms since the last game frame": last_gf,
            "page requestAnimationFrame callbacks in 1 s (probed only now)": raf, "page clock": t0, "page crashed": getattr(d.g, "crashed", None),
            "state": st, "console (last 40)": d.g.console[-40:]}
    REPORT.setdefault("freezes", []).append(info)
    pytest.fail(f"FROZEN: {d.name}'s game loop stopped: {json.dumps(info)[:4000]}")


def pick_box(env, car: int) -> list[float]:
    """The car's pick box in the model's frame (left, up, forward from the model origin): lo xyz, hi xyz."""
    return server_car(env, car)["pickBox"]


def seat_index(pos_pred) -> int:
    seats = seats_of(MODEL)
    return next(i for i, s in enumerate(seats) if pos_pred(s))


TARGETS = {
    "the visible rear door": {"side": -1, "driven": True},
    "the visible front door": {"side": -1, "driven": True},
    "the visible tail": {"side": -1, "driven": False},
    "the air 0.75 ahead of the visible nose": {"side": -1, "driven": True},
    "the driver's door": {"side": 1, "driven": False},
}


def cases():
    out = []
    for target in TARGETS:
        for link in LINKS:
            if target == "the driver's door" and link != "ping 250 ms":
                continue
            for speed in SPEEDS:
                out.append((target, link, speed))
    return out


def expected(target: str):
    """The seat the click must give (None: nothing at all)."""
    seats = seats_of(MODEL)
    if target == "the visible rear door":
        return seat_index(lambda s: s[0] < 0 and s[2] == min(p[2] for p in seats if p[0] < 0))
    if target == "the visible front door":
        return seat_index(lambda s: s[0] < 0 and s[2] == max(p[2] for p in seats if p[0] < 0))
    if target in ("the visible tail", "the driver's door"):
        return 0
    return None


@pytest.mark.parametrize("go", range(4))                    # (where in the frame and tick the click falls is chance: four goes each)
@pytest.mark.parametrize("target,link,speed", cases() if GEOMETRY.is_file() else [])
def test_one_click_on_the_car_as_it_is_drawn_passing(scene, target, link, speed, go):
    env, a, b = scene
    frozen(b)
    assert "run" in KNOWN, "the lead test did not run first"
    t = TARGETS[target]
    n = 3 + cases().index((target, link, speed)) * 4 + go
    x, z = 12000.5 + 200 * n, 4000.5
    car = start(env, a, b, x, z, z + 60, side=-8, pitch=6)
    ox, oz = origin(env, car)
    lo = pick_box(env, car)
    shift = car_of(state(b), car)["z"] - oz                 # the drawn car's point is this far ahead of the model's origin
    seats = seats_of(MODEL)
    rear, front = min(s[2] for s in seats if s[0] < 0), max(s[2] for s in seats if s[0] < 0)
    # the front door: half a seat spacing ahead of the front seat, on the door (the frame that draws the car past the
    # aim is up to one frame's travel late, 0.25-0.75 block at 15 m/s, and that moves the point back towards the rear
    # seat; aimed at the seat itself, the first run's 15 m/s clicks met the car at -0.65, past the midpoint)
    fwd = {"the visible rear door": rear, "the visible front door": front + (front - rear) / 2,
           "the visible tail": lo[2], "the air 0.75 ahead of the visible nose": lo[5] + 0.75,
           "the driver's door": max(p[2] for p in seats if p[0] > 0) + (front - rear) / 2}[target]   # (as the front door: run 10 met
                                                                                       # the driver's rear seat twice aimed at the seat)
    assert t["driven"] or "coast" in KNOWN, "the coast test did not run first"
    run = KNOWN["run"][speed] if t["driven"] else KNOWN["run"][EXIT_AT] + KNOWN["coast"][speed]
    T = oz + run + fwd                                       # where (z) the target point is when the click goes
    if target == "the visible tail":
        # from behind and beside the lane, 0.8 off the car's passenger side, 1.2 blocks behind where the tail will be;
        # the crosshair on the tail's end 0.25 in from its passenger-side corner, 0.9 above the ground
        ex, ez, ax = ox + lo[0] - 0.8, T - 1.2, ox + lo[0] + 0.25
        dx, dz, dy = ax - ex, T - ez, 0.9 - 1.62
        yaw = -math.degrees(math.atan2(dx, dz))
        pitch = math.degrees(math.atan2(-dy, math.hypot(dx, dz)))
        place(env, b, ex, ez, yaw=yaw, pitch=pitch)
    else:
        sx = ox + (lo[0] - 1.55 if t["side"] < 0 else lo[3] + 1.55)
        place(env, b, sx, T, yaw=-90 if t["side"] < 0 else 90, pitch=23)
    b.page.wait_for_timeout(600)
    env.lag.set(*LINKS[link])
    b.page.wait_for_timeout(2000)
    clicks(env)
    picks(env)
    b.g.js("() => { window.__smpCarUsed = null; }")
    before = json.loads(b.g.js("() => window.__smpCar"))["pick"]
    air = target == "the air 0.75 ahead of the visible nose"
    # the frame the drawn car's target point is at T; for the air, the last frame BEFORE the nose+0.75 point reaches T
    # (supervisor ruling 2026-12-23: at a low frame rate the car can jump past a z threshold in one frame)
    ask(b, f"{'usebefore' if air else 'useat'} {car} {T - fwd + shift}")
    b.page.wait_for_timeout(300)
    kb = a.page.keyboard
    kb.down("w")
    exited = None
    if not t["driven"]:                                      # A gets out at speed: the server rolls the car on, the wheel is free
        wait(lambda: car_of(state(a), car)["speed"] >= EXIT_AT, 30, every=0.03, why="the car never got up to speed")
        kb.up("w")
        exited = round(car_of(state(a), car)["speed"], 1)
        get_out(a)
        place(env, a, x - 30, z)                             # (out of the way: run 10's driver, out on the driver's side,
                                                             #  stood between the watcher and the driver's door once)
    wait(lambda: b.g.js("() => window.__smpCarUsed") is not None, 20, every=0.02, why="the drawn car never passed the watcher")
    used = json.loads(b.g.js("() => window.__smpCarUsed"))
    if SHOTS:
        shot(b, SHOTS, f"90-click-{cases().index((target, link, speed))}-{go}")
    b.page.wait_for_timeout(1500)
    kb.up("w")
    st = state(b)
    after = json.loads(b.g.js("() => window.__smpCar"))["pick"]
    judged = picks(env)
    seen = clicks(env)
    sv = server_car(env, car)
    seat = st["seat"] if st["car"] == car else None
    row = {"go": go, "speed at the click (m/s)": round(used["speed"], 1), "driver got out at (m/s)": exited,
           "the frame's pick": used["hit"] + (" " + used["entity"] if used["entity"] else ""), "picked on that frame": used.get("picked"),
           "notes taken (with a car under the crosshair)": [after["notes"] - before["notes"], after["notesWithCar"] - before["notesWithCar"]],
           "picks sent": after["use"] - before["use"], "refused as late": after["refusedLate"] - before["refusedLate"],
           "the server judged": [{k: (round(v, 2) if isinstance(v, float) else v) for k, v in p.items() if k in ("verdict", "first", "distance", "reach", "speed", "ping", "along")}
                                  for p in judged if p["player"] == B],
           "entity clicks the server saw": len([c for c in seen if c["player"] == B]),
           "seated": seat is not None, "seat": seat, "the server's car past the click spot 1.5 s later (blocks)": round(sv["z"] - T, 1)}
    REPORT.setdefault("clicks", {}).setdefault(target, {}).setdefault(link, {}).setdefault(str(speed), []).append(row)
    # tidy up: B out, the car stopped, A back at the wheel for the next go
    env.lag.set(0, 0, 0, 0)
    if seat == 0:
        stop(b, car)
    elif t["driven"]:
        stop(a, car)                                         # (a driverless car that nobody took rolls on: the next go has its own lane)
    if state(b)["car"]:
        get_out(b)
    fr = b.g.js("() => window.__smpGf || []")
    tp = used.get("t")
    around = None
    if tp is not None and fr:
        i = next((k for k, t in enumerate(fr) if t >= tp), len(fr) - 1)
        win = fr[max(0, i - 2):i + 2]
        around = round(max((win[k] - win[k - 1] for k in range(1, len(win))), default=0), 1)
    row["frame interval around the press (ms)"] = around
    if around is None or around > 50:
        REPORT.setdefault("invalid frame", []).append({"target": target, "link": link, "speed": speed, **row})
        pytest.skip(f"INVALID FRAME: {target}, {link}, {speed} m/s, go {go}: frames around the press {around} ms apart: {row}")
    if abs(used["speed"] - speed) > 1.5:
        # supervisor ruling 2026-12-23: the speed is the case's premise; off it, the go is a set-up miss, listed with its
        # speed and seat (not counted; every cell still needs 2 counted goes)
        REPORT.setdefault("set-up misses", []).append({"target": target, "link": link, "speed": speed, "why": "speed", **row})
        pytest.skip(f"SET-UP MISS (speed): {target}, {link}, {speed} m/s, go {go}: passed at {used['speed']:.1f} m/s, seat {seat}: {row}")
    want = expected(target)
    if air and row["notes taken (with a car under the crosshair)"][1] > 0:
        # the premise does not hold: at the press the drawn car WAS under the crosshair; a set-up miss, not counted
        REPORT.setdefault("set-up misses", []).append({"target": target, "link": link, "speed": speed, **row})
        pytest.skip(f"SET-UP MISS: {target}, {link}, {speed} m/s, go {go}: the car was drawn under the crosshair at the press: {row}")
    if want is None:
        assert seat is None and not any(p["verdict"] == "OK" and p["first"] for p in judged if p["player"] == B), \
            f"{target}, {link}, {speed} m/s, go {go}: the click did something: {row}"
    else:
        assert seat == want, f"{target}, {link}, {speed} m/s, go {go}: wanted seat {want}, got {seat}: {row}"
