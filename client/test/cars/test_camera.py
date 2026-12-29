"""The chase view that follows where the car is going (docs/CARS-PLAN.md § Driving client, Cameras): numbers that it
keeps still when the car is, and strips of pictures of the same six drives through the old rigid view and the new one
at three spring times, for choosing by eye. One player; every drive at its own place on the flat test world.

    SMP_STACK=stack-d2 SMP_GPU=1 SMP_SITE=... SMP_CAR_SHOTS=<private folder> .venv/bin/python -m pytest -q -s cars/test_camera.py
"""
import json
import os
import time

import pytest

from qol_fixtures import GROUND, PLAYERS, slow_frames
from stack import STACK

from .carkit import ask, car_of, fill, get_in, get_out, place, shot, spawn, state, stop, trace_start, trace_take, wait
from .conftest import SHOTS

A = PLAYERS[0][1]
MODEL = os.environ.get("SMP_CAR_MODEL", "thunderclap")     # rear-drive: it shows a slide
REPORT: dict = {}
PLACE = iter(range(1, 200))
CAMS = ["old", "0.15", "0.22", "0.30"]
RATE = "fastest the view went round the car (degrees a second)"
BACK = "rolled back (blocks)"
JUMP = 400            # a swing to the car's other end peaks near 265 degrees a second; the old fault did 152 in one frame


@pytest.fixture(scope="module")
def scene(cars):
    env = cars
    a = env.player(A)
    for cmd in ("gamerule spawn_mobs false", "time set 6000", "weather clear", f"gamemode survival {A}"):
        env.con.run(cmd)
    a.close_any_screen()
    wait(lambda: state(a) and state(a)["hello"], why="the car channel never came up")
    a.grab()
    yield env, a
    # back to the seat's view: the game keeps the view for the next car, and the files after this one start from the seat
    # (test_driving's first F5 went to the front view, red whenever this file ran before it)
    if not state(a)["car"]:
        seated(env, a)
    for _ in range(3):
        if state(a)["cam"]["mode"] == "seat":
            break
        a.key("F5")
        a.page.wait_for_timeout(400)
    left_in = state(a)["cam"]["mode"]
    get_out(a)
    assert left_in == "seat", f"left in the {left_in} view"
    (STACK / "car-camera.json").write_text(json.dumps(REPORT, indent=1))
    print("\nCAR CAMERA " + json.dumps(REPORT, indent=1))


def seated(env, a, build=None):
    """A fresh car at a fresh place, the player at its wheel in the chase view; `build(x, z)` lays what the drive needs."""
    if state(a)["car"]:
        get_out(a)
    x, z = 16000.5 + 300 * next(PLACE), 3000.5
    place(env, a, x, z, pitch=18)
    if build:
        build(int(x), int(z))
    car = spawn(env, A, MODEL, 4)["car"]
    wait(lambda: car_of(state(a), car) and car_of(state(a), car)["loaded"], 60, why="the car never arrived")
    get_in(a, car, 0, env)
    for _ in range(3):                                     # (the view is kept from the last car)
        if state(a)["cam"]["mode"] == "chase":
            break
        a.key("F5")
        a.page.wait_for_timeout(400)
    assert state(a)["cam"]["mode"] == "chase", f"no chase view: {state(a)['cam']}"
    return car


def drive(a, car, keys, name=None, frames=8):
    """A script of (key | -key | None, ms); pictures at even times when named; what the view did all the way. The ms are
    real ones, the reads and pictures in between included: on a busy PC a planned 1.1 s of S was held for 4.8 s (12-27)."""
    kb, held, total = a.page.keyboard, set(), sum(ms for _, ms in keys)
    every, taken, rows = total / frames, 0, []
    before = 0                                             # ms of the keys done
    for key, ms in keys:
        if key and key.startswith("-"):
            kb.up(key[1:])
            held.discard(key[1:])
        elif key:
            kb.down(key)
            held.add(key)
        t0 = time.monotonic()
        gone = lambda: (time.monotonic() - t0) * 1000
        while gone() < ms:
            if name and taken < frames and before + gone() >= taken * every:
                shot(a, SHOTS, f"{name}-{taken:02d}")
                taken += 1
            cam = state(a)["cam"]
            rows.append((cam["yawOff"], cam["slip"], cam["fovAdd"], cam["distance"], car_of(state(a), car)["speed"]))
            if gone() < ms:
                a.page.wait_for_timeout(min(ms - gone(), 120))
        before += ms
    for k in list(held):
        kb.up(k)
    ends = [abs(r[0]) > 90 for r in rows]
    return {"times the view went round to the car's other end": sum(1 for i in range(1, len(ends)) if ends[i] != ends[i - 1]),
            "largest angle from behind the car (degrees)": round(max(abs(r[0]) for r in rows), 1),
            "largest slide followed (degrees)": round(max(abs(r[1]) for r in rows), 1),
            "widest (degrees of FOV added)": round(max(r[2] for r in rows), 2),
            "furthest back (blocks)": round(max(r[3] for r in rows), 2), "top speed": round(max(r[4] for r in rows), 1),
            "largest move of the view about the car in one frame (degrees)": round(state(a)["cam"]["yawStepMax"], 3),
            "fastest the view went round the car (degrees a second)": round(state(a)["cam"]["yawRateMax"], 1)}


def test_the_view_is_still_when_the_car_is_and_on_a_straight(scene):
    env, a = scene

    def road(x, z):                                        # (on open ground a car is held short of its top speed)
        env.con.run(f"forceload add {x - 8} {z - 8} {x + 8} {z + 620}")       # (from a stand to top speed takes 20 s and 400 blocks)
        for z0 in range(z - 4, z + 600, 60):
            fill(env, x - 4, GROUND - 1, z0, x + 4, GROUND - 1, z0 + 59, "gray_concrete")
        env.con.run(f"forceload remove {x - 8} {z - 8} {x + 8} {z + 620}")

    car = seated(env, a, road)
    ask(a, "cam 0.22")
    a.page.wait_for_timeout(2500)                          # standing
    rest = state(a)["cam"]
    ask(a, "cam 0.22")                                     # (asking again starts the measure again)
    a.page.wait_for_timeout(300)
    out = drive(a, car, [("w", 20000)])
    stop(a, car)
    REPORT["standing 2.5 s"] = {"largest move in a frame": rest["yawStepMax"], "angle from behind": rest["yawOff"], "fov added": rest["fovAdd"]}
    REPORT["a straight launch to top speed"] = out
    assert rest["yawStepMax"] < 0.05 and abs(rest["yawOff"]) < 0.05 and rest["fovAdd"] == 0, f"the view moves with the car standing: {REPORT}"
    assert out["largest move of the view about the car in one frame (degrees)"] < 0.05, f"the view moves on a straight: {out}"
    assert out["largest angle from behind the car (degrees)"] < 0.5 and out["largest slide followed (degrees)"] < 0.5, f"{out}"
    assert 4.0 < out["widest (degrees of FOV added)"] <= 5.0, f"at top speed on a road the view is 5 degrees wider: {out}"
    get_out(a)


def test_a_steady_bend_shows_the_cars_side_by_the_spring_time(scene):
    """In a steady circle the view runs tau seconds of turning behind (plus six tenths of the slide)."""
    env, a = scene
    car = seated(env, a)
    out = {}
    kb = a.page.keyboard
    kb.down("w")
    a.page.wait_for_timeout(1500)
    kb.down("d")
    for tau in (0.15, 0.22, 0.30):
        ask(a, f"cam {tau}")
        a.page.wait_for_timeout(2500)
        c0, t0 = car_of(state(a), car), a.g.js("() => performance.now()") / 1000
        a.page.wait_for_timeout(600)
        st = state(a)
        c1, t1 = car_of(st, car), a.g.js("() => performance.now()") / 1000
        rate = ((c1["yaw"] - c0["yaw"] + 180) % 360 - 180) / (t1 - t0)            # degrees a second, to the right
        want = max(-28.0, min(28.0, 0.6 * st["cam"]["slip"] - rate * tau))
        out[str(tau)] = {"turning (degrees a second)": round(rate, 1), "slide (degrees)": round(st["cam"]["slip"], 1),
                         "the view from behind (degrees)": round(st["cam"]["yawOff"], 1), "expected": round(want, 1)}
        assert abs(st["cam"]["yawOff"] - want) < 2.0, f"tau {tau}: {out}"
    kb.up("d")
    kb.up("w")
    stop(a, car)
    REPORT["steady bend"] = out
    get_out(a)


def rolled_back(rows):
    """How far the car (it faces +z) came back from its furthest point, blocks."""
    furthest = back = 0.0
    for row in rows:
        z = row[4] - rows[0][4]
        furthest = max(furthest, z)
        back = max(back, furthest - z)
    return back


def ramp(env):
    def build(x, z):                                       # up two blocks in eight, then nothing: a jump
        for i in range(8):
            h = (i + 1) / 4
            whole = int(h)
            if whole:
                fill(env, x - 3, GROUND, z + 40 + i, x + 3, GROUND + whole - 1, z + 40 + i, "stone")
            if h - whole >= 0.5:
                fill(env, x - 3, GROUND + whole, z + 40 + i, x + 3, GROUND + whole, z + 40 + i, "smooth_stone_slab[type=bottom]")
    return build


def wall(env):
    return lambda x, z: fill(env, x - 5, GROUND, z + 60, x + 5, GROUND + 3, z + 60, "stone")


DRIVES = {
    "slalom": (None, [("w", 3000), ("d", 600), ("-d", 0), ("a", 1200), ("-a", 0), ("d", 1200), ("-d", 0), ("a", 1200), ("-a", 0), ("d", 600), ("-d", 600)]),
    "handbrake-turn": (None, [("w", 3500), ("-w", 0), ("d", 150), ("Space", 1400), ("-Space", 0), ("-d", 0), ("w", 1500)]),
    "circle": (None, [("w", 1500), ("d", 4500)]),
    "reversing": (None, [("s", 3500), ("-s", 300), ("w", 2500)]),
    # forward on full right lock, back on full left lock, forward again: the view goes round once and comes back once
    "three-point": (None, [("w", 0), ("d", 1800), ("-w", 0), ("-d", 0), ("s", 0), ("a", 2600), ("-s", 0), ("-a", 0), ("w", 0), ("d", 2200)]),
    # a nudge back of well under a block between two pulls forward: the view stays behind the tail
    "shunt": (None, [("w", 1200), ("-w", 0), ("Space", 900), ("-Space", 0), ("s", 450), ("-s", 0), ("w", 1500)]),
    "jump": (ramp, [("w", 5500)]),
    "wall": (wall, [("w", 5000)]),
}


@pytest.mark.parametrize("name", list(DRIVES))
def test_pictures_of_this_drive_through_each_view(scene, name):
    """Not a judgement: the same drive four times, for the eye. The numbers of each go into the report."""
    env, a = scene
    build, keys = DRIVES[name]
    out = {}
    for cam in CAMS:
        car = seated(env, a, build(env) if build else None)
        ask(a, f"cam {cam}")
        a.page.wait_for_timeout(400)
        trace_start(a)
        out[cam] = drive(a, car, keys, name=f"60-cam-{name}-{cam}")
        rows = trace_take(a, car)
        if name == "shunt":
            out[cam][BACK] = round(rolled_back(rows), 2)
        stop(a, car)
        get_out(a)
    ask(a, "cam 0.22")
    REPORT[name] = out
    for cam in CAMS[1:]:
        went = out[cam]["times the view went round to the car's other end"]
        if name == "shunt" and out[cam][BACK] > 0.9:
            # one S too long (a hung PC): a block back is where the view does go round, and then it has to
            assert went or out[cam][BACK] < 1.5, f"shunt: rolled back past a block and the view stayed: {out[cam]}"
        else:
            assert went == {"reversing": 2, "three-point": 2}.get(name, 0), f"{name}: the view went round {went} times: {out[cam]}"
        assert out[cam]["largest angle from behind the car (degrees)"] <= 28.5 or went, f"{name}: past the clamp: {out}"
        # going round to the tail for reversing is a swing, never a jump (half a turn on a half-second spring peaks
        # near 265 degrees a second). Measured in degrees a second, never per frame: a busy PC's slow frames moved it 24.9
        # degrees at once on that same swing (12-27)
        assert out[cam][RATE] < JUMP, f"{name}: the view jumped: {out[cam]}"


def test_a_jump_is_told_from_a_slow_frame(scene):
    """What the drives above are measured with, checked itself: reversing on slow frames is still a swing, and the old
    fault (the view thrown round to the car's tail in one frame) is a jump at both frame rates."""
    env, a = scene
    out = {}
    try:
        for slow in (0, 90):
            slow_frames(a.page, slow)
            for cam in ("0.22", "fault"):
                car = seated(env, a)
                ask(a, f"cam {cam}")
                a.page.wait_for_timeout(400)
                f0, t0 = state(a)["frames"], a.g.js("() => performance.now()")
                got = drive(a, car, DRIVES["reversing"][1])
                fps = (state(a)["frames"] - f0) / (a.g.js("() => performance.now()") - t0) * 1000
                out[f"{cam}, {slow} ms more a frame"] = {"fps": round(fps, 1), **got}
                stop(a, car)
                get_out(a)
    finally:
        slow_frames(a.page, 0)
        ask(a, "cam 0.22")
    REPORT["a jump and a slow frame"] = out
    print(json.dumps(out, indent=1))
    assert out["0.22, 90 ms more a frame"]["fps"] < 0.6 * out["0.22, 0 ms more a frame"]["fps"], f"the slow run wasn't slow: {out}"
    for name, got in out.items():
        assert (got[RATE] > JUMP) == name.startswith("fault"), f"{name}: {got}"
