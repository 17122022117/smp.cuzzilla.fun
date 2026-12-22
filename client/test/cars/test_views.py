"""The driver sees their own character at the wheel in the outside views, as in vanilla third person; in first
person only their arms (docs/CARS-PLAN.md § Driving client). Pictures of each view for a closed car and an open one,
and for a passenger's own outside view.

    SMP_STACK=stack-d2 SMP_GPU=1 SMP_SITE=... SMP_CAR_SHOTS=<private folder> .venv/bin/python -m pytest -q -s cars/test_views.py
"""
import json
import os
from pathlib import Path

import pytest

from qol_fixtures import PLAYERS
from stack import STACK

from .carkit import ask, car_of, clicks, get_in, get_out, place, shot, spawn, state, wait

SHOTS = Path(os.environ.get("SMP_CAR_SHOTS", ""))
A, B = PLAYERS[0][1], PLAYERS[1][1]
REPORT: dict = {}
SPOT = iter(range(100))


@pytest.fixture(scope="module")
def scene(cars):
    env = cars
    a, b = env.player(A), env.player(B)
    for cmd in ("gamerule spawn_mobs false", "time set 6000", "weather clear", f"gamemode survival {A}", f"gamemode survival {B}"):
        env.con.run(cmd)
    for d in (a, b):
        d.close_any_screen()
        wait(lambda: state(d) and state(d)["hello"], why="the car channel never came up")
    yield env, a, b
    (STACK / "car-views.json").write_text(json.dumps(REPORT, indent=1))
    print("\nCAR VIEWS " + json.dumps(REPORT, indent=1))


def views(d, tag: str) -> dict:
    """F5 through the outside views and back, a picture and the camera's and the body's numbers in each."""
    got = {}
    for want in ("chase", "front"):
        d.key("F5")
        wait(lambda: state(d)["cam"]["mode"] == want, why=lambda: f"no {want} view: {state(d)['cam']}")
        d.page.wait_for_timeout(700)
        shot(d, SHOTS, f"views-{tag}-{want}")
        st = state(d)
        got[want] = {"camera": {k: st["cam"][k] for k in ("distance", "height", "yawOff")}, "own body": st.get("self")}
        # the camera's own player is drawn, whole, on the seat
        assert st["self"]["drawn"] and not st["self"]["armsOnly"], f"{d.name}'s own character is not drawn in the {want} view: {st['self']}"
        assert st["self"]["offSeat"] < 1e-3, f"{d.name}'s character is not on its seat in the {want} view: {st['self']}"
    d.key("F5")
    wait(lambda: state(d)["cam"]["mode"] == "seat", why="not back in the seat's view")
    d.page.wait_for_timeout(400)
    shot(d, SHOTS, f"views-{tag}-seat")
    got["seat"] = state(d).get("self")
    return got


@pytest.mark.parametrize("model", ["diplomat", "quad"])
def test_the_driver_sees_themself_in_the_outside_views(scene, model):
    env, a, b = scene
    x, z = 14000.5 + 200 * next(SPOT), 3000.5
    place(env, a, x, z, pitch=18)
    place(env, b, x + 4, z + 2, yaw=60, pitch=10)
    car = spawn(env, A, model, 4)["car"]
    wait(lambda: car_of(state(a), car) and car_of(state(a), car)["loaded"], 60, why="the car never arrived")
    get_in(a, car, 0, env)
    a.page.wait_for_timeout(600)
    shot(b, SHOTS, f"views-{model}-driver-watcher")
    REPORT[f"{model}: driver"] = got = views(a, f"{model}-driver")
    if model == "diplomat":                               # a passenger's own outside views (the seat beside the driver)
        place(env, b, x + 2.3, z + 5.4, yaw=90, pitch=12)
        get_in(b, car, None, env)
        b.page.wait_for_timeout(600)
        REPORT[f"{model}: passenger"] = views(b, f"{model}-passenger")
        get_out(b)
    # in first person the driver has their arms alone (on the wheel), the passenger nothing of themself
    assert got["seat"]["armsOnly"], f"first person shows more than the arms: {got['seat']}"
    get_out(a)


@pytest.mark.parametrize("model", ["diplomat", "thunderclap"])
def test_pictures_of_the_chase_view_at_three_angles(scene, model):
    """For choosing the chase camera's angle: 8, 10 and 14 degrees down, a closed car's driver through the rear window."""
    env, a, b = scene
    x, z = 14000.5 + 200 * next(SPOT), 3000.5
    place(env, a, x, z, pitch=18)
    car = spawn(env, A, model, 4)["car"]
    wait(lambda: car_of(state(a), car) and car_of(state(a), car)["loaded"], 60, why="the car never arrived")
    get_in(a, car, 0, env)
    a.key("F5")
    wait(lambda: state(a)["cam"]["mode"] == "chase", why="no chase view")
    for pitch in (8, 10, 14):
        ask(a, f"pitch {pitch}")
        a.page.wait_for_timeout(700)
        shot(a, SHOTS, f"views-{model}-chase-pitch-{pitch}")
        REPORT[f"{model}: chase at {pitch}"] = {k: round(state(a)["cam"][k], 2) for k in ("distance", "height")}
    a.key("F5")
    a.key("F5")
    get_out(a)


def test_a_second_player_clicks_the_door_beside_a_seated_driver_many_times(scene):
    """One click by the driver's door with the driver in their seat, twelve times over: every one must seat the
    second player (the nearest free seat). A miss keeps the picture and what the server saw of the click."""
    env, a, b = scene
    x, z = 14000.5 + 200 * next(SPOT), 3000.5
    place(env, a, x, z, pitch=18)
    place(env, b, x + 4, z + 2, yaw=60, pitch=10)
    car = spawn(env, A, "diplomat", 4)["car"]
    for d in (a, b):
        wait(lambda: car_of(state(d), car) and car_of(state(d), car)["loaded"], 60, why="the car never arrived")
    get_in(a, car, 0, env)
    rows, missed = [], []
    for i in range(12):
        place(env, b, x + 2.3, z + 5.4, yaw=90, pitch=12)
        b.grab()
        hud = b.g.js("() => window.__smpHud || null")
        looking = json.loads(hud).get("lookat") if hud else None
        clicks(env)
        b.use()
        try:
            wait(lambda: state(b)["car"] == car, 3.0, why="not seated")
            rows.append({"try": i, "seat": state(b)["seat"], "looking at": (looking or {}).get("title")})
            get_out(b)
        except AssertionError:
            shot(b, SHOTS, f"fail-door-click-{i}")
            missed.append({"try": i, "looking at": looking, "the server saw": clicks(env), "mouse captured": b.locked()})
    REPORT["door clicks beside a seated driver"] = {"seated": len(rows), "missed": missed, "rows": rows}
    get_out(a)
    assert not missed, f"{len(missed)} of 12 clicks seated nobody: {missed}"
