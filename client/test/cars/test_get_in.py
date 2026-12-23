"""Getting into a car is one right-click, always (docs/CARS-PLAN.md § Driving client): the moment the car appears,
from the rear, from either side, from the front, on a small car and on the longest one. One click each, never a
second try: a click that does nothing is the bug this suite exists for. When it fails the message says what the
server saw of the click (the car-clicks test hook).

    SMP_STACK=stack-d2 SMP_GPU=1 SMP_SITE=... .venv/bin/python -m pytest -q -s cars/test_get_in.py
"""
import json

import pytest

from qol_fixtures import PLAYERS
from stack import STACK

from .carkit import car_of, clicks, get_in, get_out, place, seats_of, spawn, state, wait

A = PLAYERS[0][1]
REPORT: dict = {}
SPOT = iter(range(100))


@pytest.fixture(scope="module")
def scene(cars):
    env = cars
    a = env.player(A)
    for cmd in ("gamerule spawn_mobs false", "time set 6000", "weather clear", f"gamemode survival {A}"):
        env.con.run(cmd)
    a.close_any_screen()
    wait(lambda: state(a) and state(a)["hello"], why="the car channel never came up")
    # a measurement, not a check: does the game's first capture of the mouse turn the view? (a click on a car then
    # misses it: seen in suites that aimed first and captured after; the harness moves its mouse to the middle of
    # the page for that click, a person's mouse is already there)
    env.con.run(f"tp {A} 11990.5 -60 3000.5 0 18")
    a.page.wait_for_timeout(800)
    num = r"(-?[\d.]+(?:E-?\d+)?)f"

    def looks():
        m = env.con.run(f"data get entity {A} Rotation", expect=rf"\[{num}, {num}\]")
        return [round(float(m.group(1)), 1), round(float(m.group(2)), 1)]

    before = looks()
    a.grab()
    a.page.wait_for_timeout(600)
    REPORT["the view (yaw, pitch) before and after the first mouse capture"] = [before, looks()]
    yield env, a
    (STACK / "car-get-in.json").write_text(json.dumps(REPORT, indent=1))
    print("\nCAR GET IN " + json.dumps(REPORT, indent=1))


def fresh(env, a):
    if state(a)["car"]:
        get_out(a)
    x, z = 12000.5 + 200 * next(SPOT), 3000.5
    place(env, a, x, z, pitch=18)                         # looking at where a car 4 blocks ahead is (a low one too)
    a.page.wait_for_timeout(800)
    return x, z


@pytest.mark.parametrize("model", ["diplomat", "quad", "longhauler"])
def test_one_click_the_moment_the_car_appears(scene, model):
    """The car is clicked as soon as the client was told of it: before its files have arrived, before it is drawn."""
    env, a = scene
    fresh(env, a)
    car = spawn(env, A, model, 4)["car"]
    wait(lambda: car_of(state(a), car), 10, 0.02, why="never told about the car")
    took = get_in(a, car, 0, env)
    REPORT[f"{model}: at once"] = {"seconds from the click to the seat": round(took, 2), "clicks the server saw": clicks(env)}
    get_out(a)


# where the player stands, from the car's model origin (the rear axle), in the car's own axes (left, forward), and the
# way they face; the car heads along +z, its left is +x
SIDES = {
    "the rear": (0.0, -2.4, 0),
    "the left side": (2.3, 1.4, 90),
    "the right side": (-2.3, 1.4, -90),
    "the front": (0.0, 5.6, 180),                         # (both noses end 4.0 to 4.7 ahead of the model's origin)
    "the rear corner, at arm's length": (1.2, -3.0, 20),
}


@pytest.mark.parametrize("model", ["diplomat", "longhauler"])
@pytest.mark.parametrize("side", list(SIDES))
def test_one_click_from_every_side(scene, model, side):
    env, a = scene
    x, z = fresh(env, a)
    car = spawn(env, A, model, 30)["car"]                  # well ahead; the player then walks up to it
    wait(lambda: car_of(state(a), car) and car_of(state(a), car)["loaded"], 60, why="the car never arrived")
    box = env.con.test("state", "cars")
    left, fwd, yaw = SIDES[side]
    place(env, a, x + left, z + 30 + fwd, yaw=yaw, pitch=12)
    a.page.wait_for_timeout(700)
    took = get_in(a, car, None, env)
    REPORT[f"{model}: from {side}"] = {"seat": state(a)["seat"], "seconds from the click to the seat": round(took, 2),
                                       "clicks the server saw": clicks(env)}
    assert box is not None
    seat = state(a)["seat"]
    if "side" in side:                                     # a door takes its seat: one on the side that was clicked
        assert seats_of(model)[seat][0] * left > 0, f"clicked {side} and got seat {seat} on the other side"
    else:                                                  # the nose, the tail, a corner: the wheel
        assert seat == 0, f"clicked {side} of an empty car and got seat {seat}, not the wheel"
    get_out(a)


@pytest.mark.parametrize("model", ["diplomat", "longhauler"])
def test_a_click_on_a_passenger_door_of_an_empty_car_takes_that_seat(scene, model):
    """Every passenger door in turn, the car empty each time: the seat behind that door, never the wheel."""
    env, a = scene
    x, z = fresh(env, a)
    car = spawn(env, A, model, 30)["car"]
    wait(lambda: car_of(state(a), car) and car_of(state(a), car)["loaded"], 60, why="the car never arrived")
    got = {}
    for seat in range(1, len(seats_of(model))):
        took = get_in(a, car, seat, env)                   # (asserts that very seat)
        got[seat] = round(took, 2)
        assert state(a)["driving"] == 0, f"seat {seat} and the wheel: {state(a)['driving']}"
        get_out(a)
        a.page.wait_for_timeout(300)
    REPORT[f"{model}: each passenger door"] = {"seconds from the click to the seat, by seat": got}
