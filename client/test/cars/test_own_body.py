"""Owner 12-24 (test plot): on their own screen a player was drawn as two floating arms (one holding a bow), head, body
and legs gone, while the other player saw them whole. The driver's first-person "arms only" mark (SmpCarRiders) was only
cleared while seated, so leaving the driver's seat kept it. The model's parts are now derived per frame from the current
seat. Checked on both clients (window.__smpCar.self.posed: entity id → drawn as arms alone) after every change of seat.

    SMP_STACK=stack-x SMP_GPU=1 SMP_SITE=... SMP_CAR_SHOTS=<private folder> .venv/bin/python -m pytest -q -s cars/test_own_body.py
"""
import os
from pathlib import Path

from qol_fixtures import PLAYERS

from .carkit import ask, car_of, get_in, get_out, place, shot, spawn, state, wait

SHOTS = Path(os.environ.get("SMP_CAR_SHOTS", ""))
A, B = PLAYERS[0][1], PLAYERS[1][1]


def posed(d):
    return {int(k): v for k, v in state(d)["self"]["posed"].items()}


def whole(d, watcher, name, me, views=("back", "front")):
    """F5 round the outside views (back, then front): in each named one our own model is drawn whole on our own screen
    and never as arms alone on the watcher's; a third F5 is first person again."""
    for want in ("back", "front"):
        d.key("F5")
        d.page.wait_for_timeout(700)
        if want not in views:
            continue
        mine, theirs = posed(d), posed(watcher)
        shot(d, SHOTS, f"own-body-{name}-{want}")
        assert mine.get(me) is False, f"{name}, {want} view: our own model drawn as arms alone or not at all: {mine}"
        assert theirs.get(me) is not True, f"{name}: the watcher drew us as arms alone: {theirs}"
    d.key("F5")
    d.page.wait_for_timeout(500)


def test_the_own_body_is_whole_after_every_change_of_seat(cars):
    env = cars
    a, b = env.player(A), env.player(B)
    for cmd in ("gamerule spawn_mobs false", "time set 6000", "weather clear", f"gamemode survival {A}", f"gamemode survival {B}"):
        env.con.run(cmd)
    for d in (a, b):
        d.close_any_screen()
        wait(lambda: state(d) and state(d)["hello"], why="the car channel never came up")
    x, z = 15000.5, 5000.5                                 # (a lane of its own: at z 3000.5 its car stood on a spot of test_views)
    place(env, a, x, z, pitch=18)
    place(env, b, x + 5, z + 3, yaw=60, pitch=10)
    me = state(a)["me"]
    whole(a, b, "on-foot-before", me, views=("front",))
    car = spawn(env, A, "diplomat", 4)["car"]
    wait(lambda: car_of(state(a), car) and car_of(state(a), car)["loaded"], 60, why="the car never arrived")
    get_in(a, car, 0, env)
    a.page.wait_for_timeout(800)
    assert posed(a).get(me) is True, f"first person at the wheel: the arms alone: {posed(a)}"
    shot(a, SHOTS, "own-body-driver-first")
    ask(a, f"enter {car} 1")                                   # to the passenger seat
    wait(lambda: state(a)["seat"] == 1, 5, why=lambda: f"no seat change: {state(a)}")
    a.page.wait_for_timeout(800)
    assert posed(a).get(me) is not True, f"a passenger in first person isn't the driver's arms: {posed(a)} me {me} car {car_of(state(a), car)} self {state(a)['self']} seat {state(a)['seat']}"
    whole(a, b, "passenger", me)
    ask(a, f"enter {car} 0")                                   # back at the wheel
    wait(lambda: state(a)["seat"] == 0, 5, why=lambda: f"no seat change: {state(a)}")
    a.page.wait_for_timeout(800)
    assert posed(a).get(me) is True, f"back at the wheel, first person: {posed(a)}"
    get_out(a)
    a.page.wait_for_timeout(800)
    whole(a, b, "after-getting-out", me)
    a.page.keyboard.press("2")                                  # something in the hand, like the bow in the owner's picture
    whole(a, b, "after-getting-out-item", me, views=("front",))
