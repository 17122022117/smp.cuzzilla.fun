"""Racing (docs/RACING-PLAN.md; smp-polish Racing.java, RaceCars.java): its own server behind the same gateway and
Velocity. Until the client build that knows the /race/ page, a player reaches it the way a Server Link will: logged in
on the smp, then moved by Velocity (`send <player> race`, the console's own command).

G3.2 (cars supervisor's condition): on the racing server CarNet's rules are the race's from the plugin's start, never
CarNet's placeholder (which hurts players on foot by speed), and every rule is safe for a car that isn't a race car
and a player with no race session: a click or a seat is refused, nobody is hurt, nothing throws.
"""
import time

import pytest

from conftest import Game
from qol_fixtures import RACE_PLAYERS, VIEW, cap_frames

D = RACE_PLAYERS[0][1]


def wait_for(cond, what, timeout=20):
    deadline = time.time() + timeout
    while True:
        v = cond()
        if v:
            return v
        assert time.time() < deadline, f"{what}: {v}"
        time.sleep(0.3)


@pytest.fixture(scope="module")
def race(qol):
    return qol.stack.start_race()


def test_the_race_rules_govern_cars_from_the_start(race):
    """Straight after "Done": nobody has joined and no car exists, and CarNet already asks the race's rules."""
    st = race.test("state", "race-cars")
    assert st["rules"] == "race", st
    assert st["cars"] == {}
    assert race.test("state", "garage")["on"] is False, "no survival cars on the racing server"


@pytest.fixture(scope="module")
def driver(qol, race):
    qol.park_all()
    uid = RACE_PLAYERS[0][0]
    ctx = cap_frames(qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]}))
    ctx.add_cookies([qol.stack.cookie(uid)])
    g = Game(ctx.new_page(), qol.stack.base)
    g.open()
    g.wait_until(lambda: g.in_world, f"{D} on the smp", 240000)
    qol.stack.procs["velocity"].send(f"send {D} race")
    wait_for(lambda: D in race.test("state", "race")["players"], f"{D} on the racing server", 60)
    g.page.wait_for_timeout(2500)
    yield g
    ctx.close()


def test_no_session_click_and_seat_are_refused_and_nothing_throws(race, driver):
    """An op's test car (car-spawn: not a race car) and a player with no race session: every rule CarNet can call
    (click, seats, crash, ram with and without a driver, stuck, void, menu, impact, horn) answers without throwing; the
    click was all it did, nobody sits in it, nobody is hurt, and the car never becomes a race car."""
    car = race.test("state", "car-spawn", D)["car"]
    got = race.test("state", "race-cars", "probe", D, car)
    assert got == {"clickWasAll": True, "seated": False, "hurt": False, "raceCar": False}, got
    st = race.test("state", "race-cars")
    assert st["rules"] == "race" and st["cars"] == {}
    assert any(l.startswith("click refused") for l in st["log"]), st["log"]
