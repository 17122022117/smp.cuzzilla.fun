"""The first playable (docs/CARS-PLAN.md § Driving client): a player gets into a real car in the browser, drives it
with the keyboard through the real netcode (prediction: no corrections on a clean link), looks from the seat and from
behind, gets out; a second browser watches the car move smoothly with the driver in it.

    SMP_STACK=stack-d2 SMP_GPU=1 SMP_SITE=... SMP_CAR_SHOTS=<private folder> .venv/bin/python -m pytest -q -s cars/test_first_drive.py
"""
import json
import math
import os

import pytest

from qol_fixtures import GROUND, PLAYERS
from stack import STACK

from .carkit import car_of, get_in, outside, place, server, shot, smoothness, spawn, state, strip, trace_start, trace_take, wait
from .conftest import SHOTS

A, B = PLAYERS[0][1], PLAYERS[1][1]
X, Z = 3000.5, 3000.5
MODEL = os.environ.get("SMP_CAR_MODEL", "diplomat")
REPORT: dict = {}


@pytest.fixture(scope="module")
def scene(cars):
    env = cars
    a, b = env.player(A), env.player(B)
    for cmd in ("gamerule spawn_mobs false", "time set 6000", "weather clear", f"gamemode survival {A}", f"gamemode survival {B}"):
        env.con.run(cmd)
    for d in (a, b):
        d.close_any_screen()
    place(env, a, X, Z)
    place(env, b, X - 7, Z + 14, yaw=-110, pitch=5)
    a.page.wait_for_timeout(1500)
    yield env, a, b
    (STACK / "car-first-drive.json").write_text(json.dumps(REPORT, indent=1))
    print("\nCAR FIRST DRIVE " + json.dumps(REPORT, indent=1))


def test_both_clients_speak_the_car_channel(scene):
    env, a, b = scene
    for d in (a, b):
        st = wait(lambda: state(d), why="the client never showed its car state (window.__smpCar)")
        wait(lambda: state(d)["hello"], why=f"{d.name}: the server never answered the car hello")
        assert state(d)["malformed"] == 0


def level(d, car: int) -> dict:
    """At rest on flat ground the car as drawn is level: the physics body within half a degree of upright, the pack's
    own body animation (its roll and pitch of the body mesh) back at nothing, the chase camera square behind."""
    c, cam = car_of(state(d), car), state(d)["cam"]
    got = {"speed": c["speed"], "tilt of the physics body (degrees)": round(c["tilt"], 3), "pack body roll": round(c["bodyRoll"], 3),
           "pack body pitch": round(c["bodyPitch"], 3), "pack sideways_movement_math": round(c["sideways"], 3),
           "pack acceleration_math": round(c["accelMath"], 3), "lateral acceleration fed": round(c["lateral"], 4),
           "camera from square behind (degrees)": round(cam["yawOff"], 2)}
    assert c["tilt"] < 0.5 and abs(c["bodyRoll"]) < 0.05 and abs(c["bodyPitch"]) < 0.05, f"the car at rest is not level: {got}"
    assert abs(cam["yawOff"]) < 1, f"the chase camera is not square behind the car at rest: {got}"
    return got


def test_get_in_drive_look_and_get_out(scene):
    env, a, b = scene
    made = spawn(env, A, MODEL, 4)
    car = made["car"]
    for d in (a, b):
        wait(lambda: car_of(state(d), car), why=lambda: f"{d.name} was never told about the car: {state(d)}")
        wait(lambda: car_of(state(d), car)["loaded"], 60, why=f"{d.name}: the car's files never arrived")
    start = car_of(state(a), car)
    assert start["model"] == MODEL and start["speed"] < 0.05
    shot(a, SHOTS, "01-on-foot-behind-the-car")
    shot(b, SHOTS, "01-watcher-parked")

    # ---- get in: a right click on the car
    get_in(a, car, 0, env)
    wait(lambda: state(a)["driving"] == car, why=lambda: f"never got the wheel (S_DRIVE): {state(a)}")
    assert state(a)["cam"]["mode"] == "seat"
    a.page.wait_for_timeout(800)
    shot(a, SHOTS, "02-first-person-in-the-seat")
    wait(lambda: car_of(state(b), car)["riders"] == 1, why="the watcher never saw the driver sit down")
    shot(b, SHOTS, "02-watcher-driver-in")
    place(env, b, X - 4, Z + 30, yaw=-172, pitch=6)       # the watcher goes ahead, beside the road, looking back at the car
    wait(lambda: car_of(state(b), car), why="the watcher lost the car on the way")

    # ---- drive: full throttle 6 s (a little steering in the middle), lift, brake to a stop
    before = server(env)
    trace_start(a)
    trace_start(b)
    kb = a.page.keyboard
    kb.down("w")
    strip(b, SHOTS, "03-watcher-car-coming", 14, 250)     # the car drives up to the watcher and past
    shot(a, SHOTS, "03-first-person-under-way")
    a.page.wait_for_timeout(400)
    kb.down("d")
    a.page.wait_for_timeout(500)
    kb.up("d")
    a.page.wait_for_timeout(700)
    kb.down("a")
    a.page.wait_for_timeout(500)
    kb.up("a")
    a.page.wait_for_timeout(1800)
    fast = car_of(state(a), car)
    kb.up("w")
    kb.down("Space")
    wait(lambda: car_of(state(a), car)["speed"] < 0.05, 30, why=lambda: f"the car never stopped: {car_of(state(a), car)}")
    kb.up("Space")
    a.page.wait_for_timeout(1500)
    rows_a, rows_b = trace_take(a, car), trace_take(b, car)
    end, st = car_of(state(a), car), state(a)
    srv = server(env)
    scar = next(c for c in srv["cars"] if c["car"] == car)
    dist = math.hypot(end["x"] - start["x"], end["z"] - start["z"])
    apart = max(abs(scar["x"] - end["x"]), abs(scar["y"] - end["y"]), abs(scar["z"] - end["z"]))
    REPORT["drive"] = {"car": MODEL, "distance": round(dist, 2), "top speed seen": round(fast["speed"], 2),
                       "client corrections": st["corrections"], "server corrected": srv["corrected"] - before["corrected"],
                       "server accepted": srv["accepted"] - before["accepted"], "server dropped": srv["dropped"] - before["dropped"],
                       "malformed": srv["malformed"], "client and server apart at rest (blocks)": apart,
                       "driver's own car on screen": smoothness(rows_a), "the car on the watcher's screen": smoothness(rows_b),
                       "eyes to the drawn seat, largest gap (blocks, first person)": st["cam"]["seatOffMax"],
                       "eyes to the physics body, largest move in a frame (the model leans on it)": st["cam"]["relMovedMax"],
                       "driver's physics step, worst frame (ms)": st["maxStepMs"]}
    assert fast["speed"] > 8, f"the car got up to speed: {fast}"
    assert dist > 40, f"the car drove: {dist}"
    assert st["corrections"] == 0 and srv["corrected"] == before["corrected"], "an honest drive on a clean link is never corrected"
    assert srv["accepted"] - before["accepted"] > 50 and srv["dropped"] == before["dropped"] and srv["malformed"] == 0
    assert apart < 1e-3, f"the driver's car and the server's ended {apart} apart"
    eyes = st["cam"]                                      # (judged at the end: the views and getting out run first)

    # ---- the chase camera (F5), then the front view, then back to the seat
    a.key("F5")
    wait(lambda: state(a)["cam"]["mode"] == "chase", why=lambda: f"no chase camera: {state(a)['cam']}")
    a.page.wait_for_timeout(700)
    assert state(a)["cam"]["distance"] > 3
    assert state(a)["cam"]["height"] > 1, f"the chase view looks down on the car from above it: {state(a)['cam']}"
    shot(a, SHOTS, "04-chase-camera-at-rest")
    REPORT["at rest after the first drive"] = level(a, car)
    trace_start(a)
    kb.down("w")
    a.page.wait_for_timeout(1800)
    kb.down("d")
    a.page.wait_for_timeout(900)
    shot(a, SHOTS, "05-chase-camera-in-a-turn")
    a.page.wait_for_timeout(2600)                         # well into a steady turn
    turning = car_of(state(a), car)
    REPORT["in the turn"] = {k: round(turning[k], 3) for k in ("speed", "tilt", "bodyRoll", "bodyPitch", "lateral", "sideways")}
    shot(a, SHOTS, "05-chase-camera-steady-turn")
    # the pack's own lean of the body on its springs: half a unit per m/s² of the true lateral acceleration, to the
    # same side as it, short of the clamp (12); the sum behind it follows the acceleration and does not pile up
    assert abs(turning["lateral"]) > 2, f"not much of a turn: {turning}"
    assert 0.3 < turning["bodyRoll"] / turning["lateral"] < 0.7 and abs(turning["bodyRoll"]) < 11, f"the pack's body roll in a steady turn: {REPORT['in the turn']}"
    assert abs(turning["sideways"] + 0.5 * turning["lateral"]) < 0.25 * abs(turning["lateral"]), f"the pack's sum follows the acceleration: {REPORT['in the turn']}"
    a.page.wait_for_timeout(1500)                         # a 5 s turn in all
    kb.up("d")
    a.page.wait_for_timeout(1000)
    REPORT["a second after straightening"] = {k: round(car_of(state(a), car)[k], 3) for k in ("speed", "bodyRoll", "lateral")}
    assert abs(car_of(state(a), car)["bodyRoll"]) < 0.3, f"the body is still leaning a second after the turn: {REPORT['a second after straightening']}"
    a.page.wait_for_timeout(2000)
    straight = car_of(state(a), car)
    REPORT["on the straight after a 5 s turn"] = {k: round(straight[k], 3) for k in ("speed", "tilt", "bodyRoll", "bodyPitch", "sideways")}
    shot(a, SHOTS, "05-chase-camera-straight-after-the-turn")
    # on the straight the pack's lean is gone (the car still gathers a little speed: a trace of pitch)
    assert abs(straight["bodyRoll"]) < 0.05 and abs(straight["bodyPitch"]) < 0.1, f"the body leans on a straight road: {straight}"
    kb.up("w")
    kb.down("s")                                          # a hard stop on the brake: the nose dips, a little
    dip = []
    wait(lambda: dip.append(car_of(state(a), car)["bodyPitch"]) or car_of(state(a), car)["speed"] < 3, 30, 0.03, why="the car never slowed")
    kb.up("s")
    shot(a, SHOTS, "05-chase-camera-hard-stop")
    REPORT["hard stop"] = {"pack body pitch, largest": round(max(dip), 3), "smallest": round(min(dip), 3)}
    braking = dip[next((i for i, v in enumerate(dip) if v > 0.03), len(dip)):]          # (before that the throttle's own lift fades)
    assert braking and max(braking) < 1.5 and min(braking) > -0.05, f"the pack's body pitch under braking (nose down is positive): {REPORT['hard stop']}"
    kb.down("Space")
    wait(lambda: car_of(state(a), car)["speed"] < 0.05, 30, why="the car never stopped (chase)")
    kb.up("Space")
    a.page.wait_for_timeout(1000)                         # a second after the stop the car sits still and level
    REPORT["at rest after the turn"] = level(a, car)
    # the hubs sit where the physics' springs put them: per wheel, travel less compression is one constant, whatever the load
    rest_w, turn_w = car_of(state(a), car), turning
    gaps = [[round(c["travel"][w] - c["compression"][c["wheelOf"][w]], 6) for w in range(len(c["wheelOf"])) if c["wheelOf"][w] >= 0] for c in (rest_w, turn_w)]
    REPORT["wheel travel less compression (at rest, in the turn)"] = gaps
    REPORT["compression in the turn"] = [round(x, 3) for x in turn_w["compression"]]
    assert len(gaps[0]) >= 4 and all(abs(g0 - g1) < 1e-6 for g0, g1 in zip(*gaps)), f"wheel travel is not the physics' compression: {gaps}"
    assert max(turn_w["compression"]) - min(turn_w["compression"]) > 0.02, f"the springs did not load up in the turn: {turn_w['compression']}"
    shot(a, SHOTS, "05-chase-camera-at-rest-after-the-turn")
    REPORT["chase drive"] = {"driver's own car on screen": smoothness(trace_take(a, car)), "corrections": state(a)["corrections"]}
    a.key("F5")
    wait(lambda: state(a)["cam"]["mode"] == "front", why="no front view")
    a.page.wait_for_timeout(600)
    shot(a, SHOTS, "06-front-view")
    assert abs(state(a)["cam"]["yawOff"]) < 1, f"the front view starts square to the car: {state(a)['cam']}"
    assert state(a)["cam"]["height"] > 1, f"the front view looks down on the car from above it: {state(a)['cam']}"
    a.key("F5")
    wait(lambda: state(a)["cam"]["mode"] == "seat", why="not back in the seat's view")
    assert state(a)["corrections"] == 0

    # ---- get out: sneak (the watcher comes along first: the car is some 250 blocks from where they stood)
    at = car_of(state(a), car)
    place(env, b, at["x"] - 5, at["z"] - 5, yaw=-45, pitch=8)
    wait(lambda: car_of(state(b), car) and car_of(state(b), car)["riders"] == 1, 20, why=lambda: f"the watcher never saw the car and its driver again: {state(b)}")
    b.page.wait_for_timeout(1500)
    shot(b, SHOTS, "07-watcher-driver-still-in")
    a.sneak(True)
    wait(lambda: state(a)["car"] == 0 and state(a)["driving"] == 0, why=lambda: f"still in the car: {state(a)}")
    a.sneak(False)
    a.page.wait_for_timeout(600)
    wait(lambda: car_of(state(b), car)["riders"] == 0, why="the watcher still sees someone in the car")
    shot(a, SHOTS, "07-out-again")
    shot(b, SHOTS, "07-watcher-driver-out")
    stands = outside(env, A, a, car)
    REPORT["got out"] = stands

    # the eyes are put on the seat of the model as it is drawn: the seat the renderer then drew is the seat they were on
    # (against the physics body the model itself moves: it leans with the acceleration, by design)
    assert eyes["seatOffMax"] < 1e-6, f"in first person the eyes are rigid to the drawn car: {eyes}"
    # out of the car means beside it, on the ground: not on its roof, not inside it
    assert not stands["in the car's footprint"] and stands["above the car's origin"] < 0.6, f"where the driver stands after getting out: {stands}"
