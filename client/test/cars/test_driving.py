"""The driving client beyond the first drive (docs/CARS-PLAN.md § Driving client): how soon a key shows on the car, a
passenger's ride and view, the wheel changing hands while the car rolls, pushing a parked car, crashes, and the strips
of pictures the feel is judged from (launch, slalom, handbrake turn, a slab road up and down, a kerb at speed, a night
drive). Each test builds what it needs on the flat test world, at its own place.

    SMP_STACK=stack-d2 SMP_GPU=1 SMP_SITE=... SMP_CAR_SHOTS=<private folder> .venv/bin/python -m pytest -q -s cars/test_driving.py
"""
import json
import re
import math
import os

import pytest

from qol_fixtures import GROUND, PLAYERS
from stack import STACK

from .carkit import (ask, car_of, fill, get_in, get_out, place, server, server_car, shot, smoothness, spawn, state, stop, strip,
                     trace_start, trace_take, wait)
from .conftest import SHOTS

A, B = PLAYERS[0][1], PLAYERS[1][1]
MODEL = os.environ.get("SMP_CAR_MODEL", "diplomat")
STEP_MS = 1000 / 120
REPORT: dict = {}
PLACE = iter(range(1, 100))


@pytest.fixture(scope="module")
def scene(cars):
    env = cars
    a, b = env.player(A), env.player(B)
    for cmd in ("gamerule spawn_mobs false", "time set 6000", "weather clear", f"gamemode survival {A}", f"gamemode survival {B}"):
        env.con.run(cmd)
    for d in (a, b):
        d.close_any_screen()
        wait(lambda: state(d) and state(d)["hello"], why=f"{d.name}: the car channel never came up")
    yield env, a, b
    (STACK / "car-driving.json").write_text(json.dumps(REPORT, indent=1))
    print("\nCAR DRIVING " + json.dumps(REPORT, indent=1))


def site(env, a, b, watcher=(-7, 14, -110, 5)):
    """A fresh stretch of the flat world: the driver at its start looking along +z, the watcher beside the road."""
    x, z = 4000.5 + 300 * next(PLACE), 3000.5
    for d in (a, b):
        if state(d)["car"]:
            get_out(d)
    place(env, a, x, z)
    place(env, b, x + watcher[0], z + watcher[1], yaw=watcher[2], pitch=watcher[3])
    a.page.wait_for_timeout(1200)
    return x, z


def new_car(env, a, b, model=MODEL, ahead=4.0, who=A):
    car = spawn(env, who, model, ahead)["car"]
    for d in (a, b):
        wait(lambda: car_of(state(d), car), why=lambda: f"{d.name} was never told about car {car}: {state(d)}")
        wait(lambda: car_of(state(d), car)["loaded"], 60, why=f"{d.name}: the car's files never arrived")
    return car


def counters(env, d):
    s, st = server(env), state(d)
    return {"client corrections": st["corrections"], "server corrected": s["corrected"], "server dropped": s["dropped"],
            "malformed": s["malformed"] + st["malformed"], "tows": st["tows"], "joints": st["joints"]}


def since(before: dict, after: dict) -> dict:
    return {k: after[k] - before[k] for k in after}


# ------------------------------------------------------------------------------------------------ input latency

def test_a_key_shows_on_the_car_within_a_frame_and_a_step(scene):
    """The time from a key going down (the browser's own event time) to the first drawn frame whose car was stepped
    with it: at most one frame (the key waits for the next frame to be sampled) plus one 120 Hz step. The frame that
    samples the key must be the frame that shows it: no extra frame in between."""
    env, a, b = scene
    site(env, a, b)
    car = new_car(env, a, b)
    get_in(a, car, 0, env)
    a.g.js("""() => { window.__keys = []; window.addEventListener('keydown', e => { if (!e.repeat) window.__keys.push([e.code, performance.now()]); }, true); }""")
    kb = a.page.keyboard
    trace_start(a)
    for i in range(10):
        a.page.wait_for_timeout(350 + 37 * i)          # (never in step with the frames)
        kb.down("w")
        a.page.wait_for_timeout(260)
        kb.up("w")
        stop(a, car)
    rows = trace_take(a, car)
    downs = [t for code, t in a.g.js("() => window.__keys") if code == "KeyW"]
    frame_ms = smoothness(rows)["frame ms median"]
    samples = []
    for t in downs:
        later = [r for r in rows if r[0] >= t]
        base = next((r for r in reversed(rows) if r[0] < t), None)
        sampled = next((r for r in later if int(r[10]) & 1), None)                    # the controls sample has the throttle
        shown = next((r for r in later if base is not None and r[11] != base[11]), None)    # the drawn car's input changed
        assert sampled is not None and shown is not None, f"the key at {t} never reached the car"
        samples.append({"key to sampled (ms)": round(sampled[0] - t, 2), "key to shown (ms)": round(shown[0] - t, 2),
                        "frames between sampled and shown": sum(1 for r in later if sampled[0] <= r[0] < shown[0])})
    worst = max(s["key to shown (ms)"] for s in samples)
    REPORT["input latency"] = {"presses": len(samples), "frame (ms, median)": frame_ms, "worst key to shown (ms)": worst,
                               "mean key to shown (ms)": round(sum(s["key to shown (ms)"] for s in samples) / len(samples), 2),
                               "bound: one frame + one step (ms)": round(frame_ms + STEP_MS, 2), "each": samples}
    assert len(samples) == 10
    assert all(s["frames between sampled and shown"] == 0 for s in samples), "the frame that samples a key shows it"
    assert worst <= frame_ms + STEP_MS, f"a key took {worst} ms to show; the bound is {frame_ms + STEP_MS:.2f}"
    get_out(a)


# ------------------------------------------------------------------------------------------------ passenger, handover

def test_a_passenger_rides_and_takes_the_wheel_while_it_rolls(scene):
    env, a, b = scene
    x, z = site(env, a, b, watcher=(0, 0, 0, 0))                  # both at the car: the second rides
    car = new_car(env, a, b)
    get_in(a, car, 0, env)
    get_in(b, car, 1, env)                                        # the next free seat
    wait(lambda: car_of(state(a), car)["riders"] == 2, why="the driver never saw the passenger sit down")
    assert state(b)["driving"] == 0 and state(b)["cam"]["mode"] == "seat"
    b.page.wait_for_timeout(600)
    shot(b, SHOTS, "10-passenger-in-the-seat")
    before = counters(env, a)
    kb = a.page.keyboard
    kb.down("w")
    a.page.wait_for_timeout(3500)
    shot(b, SHOTS, "11-passenger-under-way")
    riding = state(b)
    assert car_of(riding, car)["speed"] > 6 and riding["hud"]["speed"] > 20, f"the passenger sees the ride: {riding['hud']}"
    assert riding["cam"]["seatOffMax"] < 1e-6, f"the passenger's eyes stay on the drawn seat: {riding['cam']}"
    # the driver lets go at speed and gets out; the passenger slides over (the car menu's seat change) while it rolls
    kb.up("w")
    get_out(a)
    rolling = car_of(state(b), car)["speed"]
    trace_start(a)
    ask(b, f"enter {car} 0")
    wait(lambda: state(b)["driving"] == car and state(b)["seat"] == 0, why=lambda: f"the passenger never got the wheel: {state(b)}")
    took_at = car_of(state(b), car)["speed"]
    bk = b.page.keyboard
    b.grab()
    bk.down("w")
    b.page.wait_for_timeout(2500)
    bk.up("w")
    faster = car_of(state(b), car)["speed"]
    stop(b, car)
    b.page.wait_for_timeout(1200)
    rows = trace_take(a, car)
    end = car_of(state(b), car)
    sc = server_car(env, car)
    apart = max(abs(sc["x"] - end["x"]), abs(sc["y"] - end["y"]), abs(sc["z"] - end["z"]))
    REPORT["passenger and handover"] = {"speed when the driver left": round(rolling, 2), "speed when the new driver had the wheel": round(took_at, 2),
                                        "speed after driving on": round(faster, 2), "passenger's eyes to the drawn seat, largest gap": riding["cam"]["seatOffMax"],
                                        "the car on the old driver's screen through the handover": smoothness(rows),
                                        "counters": since(before, counters(env, b)) | {"new driver's corrections": state(b)["corrections"]},
                                        "client and server apart at rest": apart}
    assert took_at > 1, "the wheel changed hands while the car was still rolling"
    assert faster > took_at, "the new driver drove on"
    assert state(b)["corrections"] == 0, "the new driver's honest driving is never corrected"
    assert apart < 1e-3
    get_out(b)


# ------------------------------------------------------------------------------------------------ pushing, crashes

def _mag(env, who):
    held = env.con.inv(who)["slots"].get("0")
    m = re.search(r'gun-mag"?\s*:\s*(\d+)', str(held["components"])) if held else None
    return int(m.group(1)) if m else -1


def test_the_driver_clicks_with_a_gun_and_is_told_once_the_passenger_shoots(scene):
    """Both hands on the wheel: the driver's click with a gun fires nothing, costs no round, and the SERVER says why,
    once per drive (the client only tells it that a click was swallowed); the passenger beside them shoots as ever."""
    env, a, b = scene
    site(env, a, b)
    car = new_car(env, a, b)
    get_in(a, car, 0, env)
    get_in(b, car, 1, env)
    try:
        _the_gun_clicks(env, a, b, car)
    finally:                                               # (a gun left in a hand would be every later case's click)
        for who in (A, B):
            env.con.run(f"clear {who}")
    for d in (b, a):
        get_out(d)


def _the_gun_clicks(env, a, b, car):
    for d, who in ((a, A), (b, B)):
        env.con.run(f"clear {who}")
        assert env.con.test("state", "gun-give", f"{who} glock_17")["given"]
        d.page.keyboard.press("1")
    a.page.wait_for_timeout(800)
    mags = {A: _mag(env, A), B: _mag(env, B)}
    assert all(m > 0 for m in mags.values()), f"no loaded gun in the first slot: {mags}"
    mark, sent = env.con.mark, state(a)["fx"]["armedClicks"]
    for _ in range(3):                                     # three clicks, more than a second apart
        a.grab()
        a.page.mouse.down(button="left")
        a.page.wait_for_timeout(120)
        a.page.mouse.up(button="left")
        a.page.wait_for_timeout(1200)
    told = [m for m in env.con.logs("SMPMSG", mark) if m["key"] == "car-hands-full"]
    shots = [l for l in env.con.logs("SMPGUN", mark) if l.get("player") == A]
    REPORT["a driver's click with a gun"] = {"notices sent": state(a)["fx"]["armedClicks"] - sent, "lines from the server": [m["plain"] for m in told],
                                             "gun events for the driver": shots, "rounds": [mags[A], _mag(env, A)]}
    shot(a, SHOTS, "32-driver-gun-click")
    assert state(a)["fx"]["armedClicks"] - sent >= 1, "the client told the server nothing"
    assert not shots, f"the driver's click reached the guns: {shots}"
    assert _mag(env, A) == mags[A], "the driver's click cost a round"
    assert state(a)["driving"] == car
    b.grab()
    b.page.mouse.down(button="left")
    b.page.wait_for_timeout(120)
    b.page.mouse.up(button="left")
    wait(lambda: _mag(env, B) == mags[B] - 1, 5, why=lambda: f"the passenger's shot did not go off: {mags[B]} -> {_mag(env, B)}")
    # last, so that everything above is checked whatever the server says: the one line, from the server
    assert len(told) == 1 and told[0]["to"] == A, f"the driver was told {len(told)} times: {told}"


def test_pushing_a_parked_car(scene):
    env, a, b = scene
    x, z = site(env, a, b, watcher=(-8, 12, -100, 8))
    pushed = new_car(env, a, b, "quad", ahead=13)
    car = new_car(env, a, b)
    get_in(a, car, 0, env)
    start = {d.name: car_of(state(d), pushed) for d in (a, b)}
    before = counters(env, a)
    trace_start(b)
    kb = a.page.keyboard
    kb.down("w")
    a.page.wait_for_timeout(900)                                   # a gentle run-up, then roll into it
    kb.up("w")
    wait(lambda: car_of(state(a), pushed)["z"] - start[a.name]["z"] > 1.0, 20, why=lambda: f"the parked car never moved: {car_of(state(a), pushed)}")
    shot(a, SHOTS, "20-pushing-driver")
    shot(b, SHOTS, "20-pushing-watcher")
    stop(a, car)
    a.page.wait_for_timeout(2500)
    rows = [r for r in trace_take(b, pushed)]
    moved = {d.name: round(car_of(state(d), pushed)["z"] - start[d.name]["z"], 3) for d in (a, b)}
    sp, mine = server_car(env, pushed), car_of(state(a), pushed)
    apart = max(abs(sp["x"] - mine["x"]), abs(sp["y"] - mine["y"]), abs(sp["z"] - mine["z"]))
    REPORT["pushing a parked car"] = {"pushed car moved (blocks) as each saw it": moved, "counters": since(before, counters(env, a)),
                                      "the pushed car on the watcher's screen": smoothness(rows), "pushed car: driver's picture and server apart at rest": apart}
    assert state(a)["tows"] - before["tows"] >= 1, "the driver's client simulated the car it pushed"
    assert moved[b.name] > 1.0, "the watcher saw it pushed too"
    assert abs(moved[a.name] - moved[b.name]) < 0.05, f"both saw it end in the same place: {moved}"
    assert apart < 0.02, f"the pushed car rests where the server has it: {apart}"
    get_out(a)


def test_a_crash_into_a_wall_and_into_a_parked_car(scene):
    env, a, b = scene
    x, z = site(env, a, b, watcher=(-9, 30, -100, 5))
    fill(env, x - 4, GROUND, z + 44, x + 4, GROUND + 3, z + 44, "stone")
    car = new_car(env, a, b)
    get_in(a, car, 0, env)
    before, fx_a, fx_b = counters(env, a), state(a)["fx"], state(b)["fx"]
    kb = a.page.keyboard
    kb.down("w")
    wait(lambda: car_of(state(a), car)["speed"] > 9, 20, why="never got up to speed before the wall")
    top = car_of(state(a), car)["speed"]
    wait(lambda: state(a)["fx"]["ownCrashes"] > fx_a["ownCrashes"], 20, why=lambda: f"the crash was never felt: {state(a)['fx']}")
    shot(a, SHOTS, "30-wall-crash-driver")
    shot(b, SHOTS, "30-wall-crash-watcher")
    kb.up("w")
    stop(a, car)
    a.page.wait_for_timeout(1500)
    end, sc = car_of(state(a), car), server_car(env, car)
    apart = max(abs(sc["x"] - end["x"]), abs(sc["y"] - end["y"]), abs(sc["z"] - end["z"]))
    REPORT["crash into a wall"] = {"speed before": round(top, 2), "stopped at z (wall at)": [round(end["z"], 2), z + 44 - 0.5],
                                   "driver's crash sounds": state(a)["sound"]["crashes"], "last crash sound": state(a)["sound"]["lastCrash"],
                                   "watcher heard (S_FX crash)": state(b)["fx"]["crash"] - fx_b["crash"],
                                   "counters": since(before, counters(env, a)), "client and server apart at rest": apart}
    assert end["z"] < z + 44, "the wall held"
    assert state(b)["fx"]["crash"] > fx_b["crash"], "the watcher was told of the crash"
    assert apart < 1e-3
    get_out(a)

    # ---- into a parked car, at speed
    x, z = site(env, a, b, watcher=(-9, 30, -100, 5))
    parked = new_car(env, a, b, "hippo", ahead=44)
    car = new_car(env, a, b)
    get_in(a, car, 0, env)
    before, fx_a = counters(env, a), state(a)["fx"]
    p0 = car_of(state(a), parked)
    trace_start(b)
    kb.down("w")
    wait(lambda: state(a)["fx"]["ownCrashes"] > fx_a["ownCrashes"], 30, why=lambda: f"never hit the parked car: {state(a)['fx']}")
    hit_speed = car_of(state(a), car)["speed"]
    strip(b, SHOTS, "31-car-crash-watcher", 4, 200)
    kb.up("w")
    stop(a, car)
    a.page.wait_for_timeout(3000)
    rows = trace_take(b, parked)
    moved = {d.name: round(math.dist([car_of(state(d), parked)[k] for k in "xz"], [p0[k] for k in "xz"]), 3) for d in (a, b)}
    sp, mine = server_car(env, parked), car_of(state(a), parked)
    apart = max(abs(sp["x"] - mine["x"]), abs(sp["y"] - mine["y"]), abs(sp["z"] - mine["z"]))
    REPORT["crash into a parked car"] = {"speed just after the hit": round(hit_speed, 2), "parked car thrown (blocks) as each saw it": moved,
                                         "the hit car on the watcher's screen": smoothness(rows), "counters": since(before, counters(env, a)),
                                         "hit car: driver's picture and server apart at rest": apart}
    assert moved[a.name] > 0.5 and abs(moved[a.name] - moved[b.name]) < 0.1, f"both saw the parked car thrown the same: {moved}"
    assert apart < 0.02
    get_out(a)


# ------------------------------------------------------------------------------------------------ the strips

@pytest.mark.parametrize("model", ["diplomat", "quad", "thunderclap"])
def test_the_lean_in_a_corner_and_a_stop_on_both_screens(scene, model):
    """The packs' own small motions (the body on its springs, riders, aerials, an ornament) run on the car's true
    accelerations on every screen: in a steady circle the driver's client and a watcher's get the same body roll
    (the watcher's from the car's interpolated motion), short of the clamp; a hard stop dips the nose; at rest nothing."""
    env, a, b = scene
    x, z = site(env, a, b, watcher=(-14, 12, -90, 6))
    car = new_car(env, a, b, model=model)
    place(env, a, x, z, pitch=18)                             # (a low car is under a level look)
    get_in(a, car, 0, env)
    a.key("F5")
    wait(lambda: state(a)["cam"]["mode"] == "chase", why="no chase view")
    try:
        lean(env, a, b, car, model)
    finally:
        for _ in range(2):                                     # back to the seat's view for whoever comes next
            if state(a)["cam"]["mode"] != "seat" and a.g.js("() => window.__smpCar") and state(a)["car"]:
                a.key("F5")
                a.page.wait_for_timeout(300)
        for k in ("w", "s", "d"):
            a.page.keyboard.up(k)
    get_out(a)


def lean(env, a, b, car, model):
    kb = a.page.keyboard
    kb.down("w")
    a.page.wait_for_timeout(1500)
    kb.down("d")
    a.page.wait_for_timeout(3000)                              # round and round, steady by now
    # the watcher stands at the middle of the circle (a slow-steering car's is 35 blocks across: from the start line
    # it would leave the range in which the server shows a car at all)
    c0, t0 = car_of(state(a), car), a.g.js("() => performance.now()") / 1000
    a.page.wait_for_timeout(500)
    c1, t1 = car_of(state(a), car), a.g.js("() => performance.now()") / 1000
    rate = math.radians((c1["yaw"] - c0["yaw"] + 180) % 360 - 180) / (t1 - t0)
    assert rate > 0.1, f"not turning right: {rate} rad/s"
    r, yaw = c1["speed"] / rate, math.radians(c1["yaw"])
    mx, mz = c1["x"] - r * math.cos(yaw), c1["z"] - r * math.sin(yaw)      # (the car's right, with yaw 0 = +z)
    place(env, b, mx, mz, yaw=math.degrees(yaw) - 90, pitch=6)
    wait(lambda: car_of(state(b), car), why="the watcher at the middle of the circle was never shown the car")
    a.page.wait_for_timeout(1000)
    pairs, path = [], []
    for i in range(12):
        ca, cb = car_of(state(a), car), car_of(state(b), car)
        pairs.append((ca["bodyRoll"], cb["bodyRoll"], ca["lateral"], cb["lateral"], ca["speed"]))
        path.append((a.g.js("() => performance.now()") / 1000, ca["x"], ca["z"], ca["yaw"], ca["speed"], ca["tilt"], cb["tilt"]))
        if i == 5:                                           # the drawn front wheels are at the physics' own angles
            fed, phys, of = ca["wheelSteer"], ca["steerPhys"], ca["wheelOf"]
            steered = [(fed[w], phys[of[w]]) for w in range(len(fed)) if fed[w] is not None]
            watched = [v for v in cb["wheelSteer"] if v is not None]
            steer_report = {"fed to the model (degrees right, per steered wheel)": [round(f, 2) for f, _ in steered],
                            "the physics' wheels": [round(p, 2) for _, p in steered], "on the watcher's client": [round(v, 2) for v in watched]}
            assert steered and max(f for f, _ in steered) > 3, f"D held: no wheel drawn turned to the right: {steer_report}"
            assert all(abs(f - p) < 0.5 for f, p in steered), f"drawn wheels off the physics' angle: {steer_report}"
            assert len(watched) == len(steered) and all(abs(v - f) < 1.5 for v, (f, _) in zip(watched, steered)), f"the watcher's wheels: {steer_report}"
        if i in (2, 7):
            shot(a, SHOTS, f"50-lean-{model}-corner-chase-{i}")
            ahead = math.radians(ca["yaw"]) + 0.35 * rate                     # (where it will be when the picture is taken)
            env.con.run(f"tp {b.name} {mx} {GROUND} {mz} {math.degrees(ahead) - 90} 6")
            b.page.wait_for_timeout(350)
            shot(b, SHOTS, f"50-lean-{model}-corner-watcher-{i}")
        a.page.wait_for_timeout(250)
    kb.up("d")
    a.page.wait_for_timeout(1200)
    ca, cb = car_of(state(a), car), car_of(state(b), car)
    assert ca and cb, (f"a client lost the car after the corner: driver's {ca and [ca[k] for k in ('x', 'y', 'z', 'speed', 'tilt')]}, "
                       f"watcher's {cb and [cb[k] for k in ('x', 'y', 'z', 'speed')]}; the circle: {[tuple(round(v, 1) for v in p[1:5]) for p in path]}")
    after = ca["bodyRoll"], cb["bodyRoll"]
    # the watcher turns to where the car will be braking (pictures), then the stop
    now = car_of(state(a), car)
    yaw = math.radians(now["yaw"])
    tx, tz = now["x"] - math.sin(yaw) * (now["speed"] * 0.9 + 8) - mx, now["z"] + math.cos(yaw) * (now["speed"] * 0.9 + 8) - mz
    env.con.run(f"tp {b.name} {mx} {GROUND} {mz} {math.degrees(math.atan2(-tx, tz))} 4")
    b.page.wait_for_timeout(500)
    v0 = car_of(state(a), car)["speed"]
    kb.up("w")
    kb.down("s")
    dips = []

    def sample(below):
        dips.append((car_of(state(a), car)["bodyPitch"], car_of(state(b), car)["bodyPitch"]))
        return car_of(state(a), car)["speed"] < below

    wait(lambda: sample(0.6 * v0), 30, 0.03, why="the car never slowed")
    shot(a, SHOTS, f"50-lean-{model}-stop-chase")              # in the middle of the stop
    shot(b, SHOTS, f"50-lean-{model}-stop-watcher")
    wait(lambda: sample(2), 30, 0.03, why="the car never slowed")
    kb.up("s")
    stop(a, car)
    a.page.wait_for_timeout(1200)
    rest = [(car_of(state(d), car)["bodyRoll"], car_of(state(d), car)["bodyPitch"]) for d in (a, b)]
    roll_a, roll_b = sum(p[0] for p in pairs) / len(pairs), sum(p[1] for p in pairs) / len(pairs)
    lat_a, lat_b = sum(p[2] for p in pairs) / len(pairs), sum(p[3] for p in pairs) / len(pairs)
    # the circle itself, from where the car was: radius by a least-squares fit, v²/r, and the yaw rate from the headings
    import numpy as np
    xs, zs = np.array([p[1] for p in path]), np.array([p[2] for p in path])
    A = np.c_[2 * xs, 2 * zs, np.ones(len(xs))]
    cx, cz, c = np.linalg.lstsq(A, xs ** 2 + zs ** 2, rcond=None)[0]
    radius = float(np.sqrt(c + cx ** 2 + cz ** 2))
    speed = sum(p[4] for p in path) / len(path)
    turned = sum((path[i + 1][3] - path[i][3] + 180) % 360 - 180 for i in range(len(path) - 1))
    yaw_rate = math.radians(turned) / (path[-1][0] - path[0][0])
    circle = {"speed (b/s)": round(speed, 2), "radius from the positions (blocks)": round(radius, 2),
              "fit error (blocks)": round(float(np.max(np.abs(np.hypot(xs - cx, zs - cz) - radius))), 3),
              "v²/r (m/s²)": round(speed * speed / radius, 2), "yaw rate from the headings (rad/s)": round(yaw_rate, 3),
              "speed × yaw rate (m/s²)": round(speed * abs(yaw_rate), 2), "path's turn rate v/r (rad/s)": round(speed / radius, 3),
              "physics tilt (degrees; driver, watcher)": [round(sum(p[5] for p in path) / len(path), 2), round(sum(p[6] for p in path) / len(path), 2)]}
    REPORT[f"lean: {model}"] = out = {
        "the circle": circle, "wheels at lock": steer_report,
        "steady circle": {"speed": round(pairs[-1][4], 2), "lateral acceleration (m/s², driver, watcher)": [round(lat_a, 2), round(lat_b, 2)],
                          "pack body roll (driver, watcher)": [round(roll_a, 3), round(roll_b, 3)],
                          "largest gap between the two at one moment": round(max(abs(p[0] - p[1]) for p in pairs), 3)},
        "1.2 s after straightening (driver, watcher)": [round(v, 3) for v in after],
        "hard stop, largest body pitch (driver, watcher)": [round(max(d[0] for d in dips), 3), round(max(d[1] for d in dips), 3)],
        "hard stop, smallest body pitch (driver, watcher)": [round(min(d[0] for d in dips), 3), round(min(d[1] for d in dips), 3)],
        "at rest: roll, pitch (driver, watcher)": [[round(v, 4) for v in r] for r in rest]}
    assert abs(lat_a) > 2, f"not much of a corner: {out}"
    for roll, lat in ((roll_a, lat_a), (roll_b, lat_b)):
        assert 0.3 < roll / lat < 0.7 and abs(roll) < 11, f"body roll is half a unit per m/s², short of the clamp: {out}"
    # the watcher draws the car a little in the past and between snapshots; in a steady circle both see one and the same
    # acceleration, so their rolls agree to a tenth of the roll itself (+ 0.1 for the 250 ms the two readings are apart)
    assert abs(roll_a - roll_b) < 0.1 * abs(roll_a) + 0.1, f"driver and watcher see another lean: {out}"
    assert all(abs(v) < 0.3 for v in after), f"still leaning after the corner: {out}"
    for k in (0, 1):
        vals = [d[k] for d in dips]
        braking = vals[next((i for i, v in enumerate(vals) if v > 0.03), len(vals)):]   # (before that the throttle's own lift fades)
        assert braking and max(braking) < 1.5 and min(braking) > -0.05, f"the nose dips under braking, a little, and never lifts: {out}"
    assert all(abs(v) < 0.05 for r in rest for v in r), f"at rest the body is level: {out}"


def slab_road(env, x, z0, rise=4, top=8):
    """A 1:2 slab road up `rise` blocks along +z from z0, a flat top, and the same down again. Returns where it ends."""
    def column(z, half_steps):                     # the road's height here, in half blocks above the ground
        full, half = divmod(half_steps, 2)
        if full:
            fill(env, x - 3, GROUND, z, x + 3, GROUND + full - 1, z, "stone")
        if half:
            fill(env, x - 3, GROUND + full, z, x + 3, GROUND + full, z, "smooth_stone_slab[type=bottom]")
    n = rise * 2
    for i in range(n):
        column(z0 + i, i + 1)
    for i in range(top):
        column(z0 + n + i, n)
    for i in range(n):
        column(z0 + n + top + i, n - 1 - i)
    return z0 + 2 * n + top


def drive_strip(env, a, b, name, keys, frames=10, every=250, chase=True):
    """Drive a script of (key or None, hold ms) while both players' views are photographed; returns the counters."""
    kb = a.page.keyboard
    car = state(a)["car"]
    if chase and state(a)["cam"]["mode"] != "chase":
        a.key("F5")
        wait(lambda: state(a)["cam"]["mode"] == "chase", why="no chase camera")
    before = counters(env, a)
    trace_start(a)
    trace_start(b)
    held = set()
    n = 0
    for key, ms in keys:
        if key and key.startswith("-"):
            kb.up(key[1:])
            held.discard(key[1:])
        elif key:
            kb.down(key)
            held.add(key)
        left = ms
        while left > 0:
            if n < frames * 2:
                shot(a if n % 2 == 0 else b, SHOTS, f"{name}-{'driver' if n % 2 == 0 else 'watcher'}-{n // 2:02d}")
                n += 1
            a.page.wait_for_timeout(min(left, every))
            left -= every
    for k in list(held):
        kb.up(k)
    top = car_of(state(a), car)["speed"]
    stop(a, car)
    a.page.wait_for_timeout(1000)
    end, sc = car_of(state(a), car), server_car(env, car)
    out = {"speed at the end of the script": round(top, 2), "counters": since(before, counters(env, a)),
           "driver's car on screen": smoothness(trace_take(a, car)), "the car on the watcher's screen": smoothness(trace_take(b, car)),
           "client and server apart at rest": max(abs(sc["x"] - end["x"]), abs(sc["y"] - end["y"]), abs(sc["z"] - end["z"])),
           "camera": state(a)["cam"]["mode"]}
    while state(a)["cam"]["mode"] != "seat":
        a.key("F5")
    return out


STRIPS = {
    "40-launch": [("w", 4000)],
    "41-slalom": [("w", 3000), ("d", 600), ("-d", 0), ("a", 1200), ("-a", 0), ("d", 1200), ("-d", 0), ("a", 1200), ("-a", 0), ("d", 600), ("-d", 600)],
    "42-handbrake-turn": [("w", 3500), ("-w", 0), ("d", 150), ("Space", 1400), ("-Space", 0), ("-d", 0), ("w", 1200)],
}


@pytest.mark.parametrize("name", list(STRIPS))
def test_strip_on_the_flat(scene, name):
    env, a, b = scene
    site(env, a, b, watcher=(-10, 34, -90, 4))
    car = new_car(env, a, b)
    get_in(a, car, 0, env)
    out = drive_strip(env, a, b, name, STRIPS[name], frames=12)
    REPORT[name] = out
    assert out["counters"]["client corrections"] == 0 and out["counters"]["server corrected"] == 0, f"{name}: honest driving was corrected: {out}"
    assert out["client and server apart at rest"] < 1e-3
    get_out(a)


def test_strip_slab_road_up_and_down(scene):
    env, a, b = scene
    x, z = site(env, a, b, watcher=(-11, 26, -90, -4))
    end = slab_road(env, int(math.floor(x)), int(math.floor(z)) + 16)
    car = new_car(env, a, b)
    get_in(a, car, 0, env)
    out = drive_strip(env, a, b, "43-slab-road", [("w", 7000)], frames=14, every=450)
    out["road ended at z, car ended at z"] = [end, round(car_of(state(a), car)["z"], 1)]
    REPORT["43-slab-road"] = out
    assert car_of(state(a), car)["z"] > end, "the car went up the slab road and down the other side"
    assert out["counters"]["client corrections"] == 0 and out["counters"]["server corrected"] == 0, f"corrected on the slab road: {out}"
    get_out(a)


def test_strip_kerb_at_speed(scene):
    env, a, b = scene
    x, z = site(env, a, b, watcher=(-9, 38, -90, 2))
    fill(env, x - 4, GROUND, z + 40, x + 4, GROUND, z + 40, "smooth_stone_slab[type=bottom]")
    car = new_car(env, a, b)
    get_in(a, car, 0, env)
    out = drive_strip(env, a, b, "44-kerb", [("w", 5000)], frames=12, every=350)
    REPORT["44-kerb"] = out
    assert car_of(state(a), car)["z"] > z + 44, "the car took the kerb"
    assert out["counters"]["client corrections"] == 0 and out["counters"]["server corrected"] == 0, f"corrected at the kerb: {out}"
    get_out(a)


def test_strip_night_drive(scene):
    env, a, b = scene
    site(env, a, b, watcher=(-9, 30, -90, 3))
    env.con.run("time set 18000")
    try:
        car = new_car(env, a, b)
        get_in(a, car, 0, env)
        a.key("k")                                                 # headlights
        wait(lambda: state(a)["input"]["lights"], why="the lights never came on")
        shot(a, SHOTS, "45-night-seat-lights-on")
        wait(lambda: car_of(state(b), car)["lights"], why="the watcher never saw the lights come on")
        shot(b, SHOTS, "45-night-watcher-lights-on")
        out = drive_strip(env, a, b, "45-night", [("w", 2500), ("d", 500), ("-d", 1500)], frames=10)
        REPORT["45-night"] = out
        assert out["counters"]["client corrections"] == 0
        get_out(a)
    finally:
        env.con.run("time set 6000")
