"""The driving client's smaller checks (d2's open list, docs/CARS-PLAN.md § Driving client): the pack's gear-lever sound
(as the pack defines it), the idle creep and the stop that stays a stop, the pad's buzz when the roll cap holds the wheel back. Real
browser, real server, keyboard driving (the pad buzz is counted by the client: no pad is connected in the harness).

    SMP_STACK=... SMP_GPU=1 SMP_SITE=... .venv/bin/python -m pytest -q -s cars/test_leftovers.py
"""
import re

import json

from .carkit import car_of, get_in, get_out, server_car, state, to_door, wait
from .test_driving import A, new_car, place, scene, site   # noqa: F401 (scene: the fixture)


def _gear(st):
    g = str(st["hud"]["gear"])                               # "R", "N", "1", "2", ...
    return -1 if g == "R" else int(g) if g.isdigit() else 0


def _trace(a, rows, ms):
    """Every 100 ms for ms: the HUD's gear and the gear-lever sounds so far, a row at each gear change (and the last)."""
    for _ in range(ms // 100):
        st = state(a)
        row = (_gear(st), st["sound"]["shifts"])
        if not rows or row[0] != rows[-1][0]:
            rows.append(row)
        else:
            rows[-1] = (rows[-1][0], rows[-1][1], row[1])    # (the sounds counted by the end of this gear)
        a.page.wait_for_timeout(100)


def test_the_gear_lever_sound_plays_as_the_pack_defines_it(scene):
    """The diplomat's pack plays its gear-lever sound while the clutch is in for an upshift into a gear at most 1 or a
    downshift into a gear at most 0 (its sound list: engine_clutch_upshift with engine_gear -1..1, _downshift with
    -1..0): pulling away into first and dropping into reverse, not 1->2. Back up, then drive off: each such shift
    plays it once, the upshifts past first play nothing (e2e 2026-12-23: a 1->2 run gave 0, as the pack says)."""
    env, a, b = scene
    x, z = site(env, a, b)
    car = new_car(env, a, b, model="diplomat")
    place(env, a, x, z)
    get_in(a, car, 0, env)
    kb = a.page.keyboard
    rows = []
    try:
        kb.down("s")                                         # backwards (the brake held at a stop is reverse)
        _trace(a, rows, 3000)
        kb.up("s")
        kb.down("w")                                         # the brake, a stop, then forward through the gears
        _trace(a, rows, 7000)
    finally:
        kb.up("s")
        kb.up("w")
    # the sounds each change brought: those counted from that change until the next one
    ends = [r[-1] for r in rows]
    changes = [(rows[i - 1][0], rows[i][0], ends[i] - ends[i - 1]) for i in range(1, len(rows))]
    lever = [(p, q, n) for p, q, n in changes if (q > p and q <= 1) or (q < p and q <= 0)]
    other = [(p, q, n) for p, q, n in changes if (p, q, n) not in lever]
    print(f"GEAR LEVER SOUND: gears {[r[0] for r in rows]}; sounds per change {changes}")
    assert -1 in [r[0] for r in rows] and max(r[0] for r in rows) >= 2, f"the drive backed up and went past first: {rows}"
    assert lever, f"no shift the pack gives a sound: {changes}"
    assert all(n == 1 for _, _, n in lever), f"one sound for each lever shift (into first, neutral or reverse): {lever}"
    assert all(n == 0 for _, _, n in other), f"no sound for the shifts past first: {other}"
    get_out(a)


def test_the_idle_creep_and_a_stop_that_stays_a_stop(scene):
    env, a, b = scene
    x, z = site(env, a, b)
    car = new_car(env, a, b, model="diplomat")
    place(env, a, x, z)
    get_in(a, car, 0, env)
    kb = a.page.keyboard
    kb.down("w")
    a.page.wait_for_timeout(1200)
    kb.up("w")
    seen = []                                                # nothing pressed: it settles at walking pace (still
    for _ in range(60):                                      # coasting down from the push for several seconds)
        a.page.wait_for_timeout(500)
        seen.append(server_car(env, car)["speed"])
        if len(seen) >= 4 and max(seen[-4:]) - min(seen[-4:]) < 0.03:
            break
    creep = seen[-4:]
    print(f"IDLE CREEP settling: {[round(v, 2) for v in seen]}")
    kb.down("s")                                             # the brake pedal to a stop, let go at once
    wait(lambda: car_of(state(a), car)["speed"] < 0.1, 10, why="the brake never stopped it")
    kb.up("s")
    a.page.wait_for_timeout(3000)
    rest = server_car(env, car)
    print(f"IDLE CREEP: {[round(v, 2) for v in creep]} m/s with nothing pressed; 3 s after the brake: {rest['speed']:.3f} m/s")
    assert all(0.9 <= v <= 1.4 for v in creep), f"creeps at walking pace (1.0-1.3 on road and grass): {creep}"
    assert rest["speed"] < 0.05, f"a stop with the brake stays a stop: {rest['speed']}"
    get_out(a)


def test_the_pad_buzzes_when_the_roll_cap_holds_the_wheel_back(scene):
    env, a, b = scene
    x, z = site(env, a, b)
    car = new_car(env, a, b, model="quad")
    place(env, a, x, z)
    get_in(a, car, 0, env)
    kb = a.page.keyboard
    c0 = state(a)["fx"]["capRumbles"]
    kb.down("w")
    try:
        a.page.wait_for_timeout(3000)
        kb.down("d")
        a.page.wait_for_timeout(2500)
    finally:
        kb.up("d")
        kb.up("w")
    n = state(a)["fx"]["capRumbles"] - c0
    print(f"ROLL CAP BUZZ: {n} at full lock from {car_of(state(a), car)['speed']:.1f} m/s")
    assert 1 <= n <= 5, f"one short buzz as the cap starts holding, at most every 0.6 s: {n}"
    get_out(a)


def test_a_car_that_burns_and_wears_nothing_shows_no_fuel_bar_or_tyre_dots(scene):
    """The race server's cars (fuel use and tyre wear 0 in the spec the server sends with S_ADD): the HUD drops the fuel
    bar and the tyre dots; a survival car keeps both. The race car comes from the server's car-spawn hook with "race"
    (the spec zeroed server-side), so the whole path runs: server spec -> S_ADD -> the client's view -> the HUD."""
    env, a, b = scene
    x, z = site(env, a, b)
    car = new_car(env, a, b, model="diplomat")
    place(env, a, x, z)
    get_in(a, car, 0, env)
    wait(lambda: state(a)["hud"]["fuel"] >= 0 and state(a)["hud"]["tyres"], why=lambda: f"a survival car's HUD: {state(a)['hud']}")
    survival = dict(state(a)["hud"])
    get_out(a)
    race_car = env.con.test("state", "car-spawn", A, "diplomat", 9, "race", timeout=60)["car"]
    for d in (a, b):
        wait(lambda: car_of(state(d), race_car) and car_of(state(d), race_car)["loaded"], 60, why=f"{d.name}: the race car")
    get_in(a, race_car, 0, env)
    wait(lambda: state(a)["hud"]["fuel"] < 0 and state(a)["hud"]["tyres"] == "", why=lambda: f"the race car's HUD: {state(a)['hud']}")
    race = state(a)["hud"]
    print(f"HUD: survival car fuel {survival['fuel']} tyres {survival['tyres']!r}; race car fuel {race['fuel']} tyres {race['tyres']!r} note {race['note']!r}")
    assert "fuel" not in race["note"], race
    get_out(a)


def test_the_look_at_panel_is_truthful_across_the_roof_line(scene):
    """Beside the car at the driver's door, the view swept from the door up over the roof and past it: at each angle
    the look-at panel either says "right-click to get in" or says nothing about the car, and one right-click there
    does exactly that (seats the player, or does nothing). The roof line is where the client's picture and the
    server's ray against the car's box could part."""
    env, a, b = scene
    x, z = site(env, a, b)
    car = new_car(env, a, b, model="diplomat")
    place(env, a, x, z)
    rows = []
    for pitch in [20, 6, 0, -4, -8, -12, -16, -20, -25, -32, -40]:   # (from 2.3 m the box top is above the eye)
        if state(a)["car"]:
            get_out(a)
        to_door(env, a, car, 0)
        env.con.run(f"execute as {A} at @s run tp @s ~ ~ ~ ~ {pitch}")
        a.page.wait_for_timeout(600)
        a.grab()
        wait(lambda: a.locked(), 5, why="the game never captured the mouse")
        a.page.wait_for_timeout(300)
        look = json.loads(a.g.js("() => window.__smpHud || '{}'")).get("lookat") or {}
        says = any("get in" in ln for ln in look.get("lines", []))
        a.use()
        try:
            wait(lambda: state(a)["car"] == car, 1.5)
            seated = True
        except AssertionError:
            seated = False
        rows.append((pitch, says, seated, look.get("title", "")))
    if state(a)["car"]:
        get_out(a)
    print(f"LOOK-AT AT THE ROOF LINE (pitch, panel says get in, one click seated, title): {rows}")
    assert any(r[1] for r in rows) and not all(r[1] for r in rows), f"the sweep crossed the roof line: {rows}"
    wrong = [r for r in rows if r[1] != r[2]]
    assert not wrong, f"the panel and the click disagree at: {wrong}"
