"""Where a driver looks in first person (SmpCarCam): down the road from the very first seat, and back to it after a glance
aside (12-27: a look once aside stayed there for the whole race).
The look is the player's own yaw as the client sends it to the server, against the car's."""
import time

import pytest

from conftest import Game
from qol.test_race import (RACE_PLAYERS, VIEW, Driver, act, built, cap_frames, close_dialog, driving_real, game,  # noqa: F401
                           menu_up, played_before, race, run_of, screen_now, shot, wait_for)

UID, WHO = RACE_PLAYERS[0]


def off(race, who):
    """Degrees between where they look and where their car points (to the right positive)."""
    m = race.run(f"data get entity {who} Rotation", r"\[(-?[\d.]+)f, (-?[\d.]+)f\]")
    return (float(m.group(1)) - run_of(race, who)["yaw"] + 180) % 360 - 180


@pytest.fixture
def newcomer(qol, race, built):
    """A browser that has never sat in a car (a new page: nothing of an earlier seat is left in the client)."""
    ctx = cap_frames(qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]}))
    ctx.add_cookies([qol.stack.cookie(UID)])
    g = Game(ctx.new_page(), qol.stack.base)
    g.open()
    g.wait_until(lambda: g.in_world, f"{WHO} on the smp", 240000)
    played_before(g, WHO)
    qol.stack.procs["velocity"].send(f"send {WHO} race")
    wait_for(lambda: WHO in race.test("state", "race")["players"], f"{WHO} on the racing server", 60)
    g.page.wait_for_timeout(2500)
    yield Driver(g, WHO, race)
    if run_of(race, WHO):
        act(race, WHO, "lobby")
    ctx.close()
    wait_for(lambda: WHO not in race.test("state", "race")["players"], f"{WHO} gone", 60)


def turn(d, px):
    """The mouse moves px to the right, exactly: headless Chromium sends a scripted move of a caught mouse as a jump from the
    page's corner and one back, and the client's spike filter drops only the first of the two (12-27)."""
    assert d.locked(), "the game has the mouse"
    d.page.evaluate("(px) => document.pointerLockElement.dispatchEvent(new MouseEvent('mousemove', {movementX: px, movementY: 0, bubbles: true}))", px)


def looks(race, track):
    """Their look against the car over the first four seconds in it."""
    act(race, WHO, "trial", track)
    driving_real(race, WHO)
    seen = []
    until = time.time() + 4
    while time.time() < until:
        seen.append(round(off(race, WHO), 1))
        time.sleep(0.1)
    return seen


@pytest.mark.parametrize("track", ["foundry", "ridgeway", "quarry_dash"])
def test_the_first_seat_looks_down_the_road(race, newcomer, track):
    first = looks(race, track)
    yaw = run_of(race, WHO)["yaw"]
    shot(newcomer, f"view-first-{track}")
    act(race, WHO, "lobby")
    wait_for(lambda: not run_of(race, WHO), "back in the lobby", 20)
    second = looks(race, track)
    shot(newcomer, f"view-second-{track}")
    print(f"VIEW {track} (the car faces {yaw:.0f}): first seat {first[::5]}, second {second[::5]}")
    assert abs(first[-1]) < 3 and abs(second[-1]) < 3, (first, second)


def test_a_glance_aside_comes_back_while_driving(race, newcomer):
    looks(race, "foundry")
    newcomer.grab()
    for _ in range(10):
        turn(newcomer, 40)
        time.sleep(0.05)
    wait_for(lambda: abs(off(race, WHO)) > 25, "the mouse looks aside", 5)
    time.sleep(0.5)                                               # (every move has arrived)
    aside = off(race, WHO)
    time.sleep(2.5)
    assert abs(off(race, WHO) - aside) < 3, "standing still: they look where they like"
    keys = newcomer.page.keyboard                                 # their own keys: with a CarBot at the wheel the client predicts another car
    try:
        keys.down("w")
        until, i = time.time() + 15, 0
        while run_of(race, WHO)["speed"] < 8 or i % 2:            # a hand on the mouse: the look is theirs, driving or not
            assert time.time() < until, "up to speed"
            turn(newcomer, -6 if i % 2 else 6)
            time.sleep(0.4)
            i += 1
        keys.up("w")                                              # (rolling on: the straight is 150 blocks)
        for i in range(6):
            turn(newcomer, -6 if i % 2 else 6)
            time.sleep(0.4)
        assert abs(off(race, WHO) - aside) < 5, "the look came back under a moving mouse"
        act(race, WHO, "carmenu")                                 # in the menu nothing turns
        wait_for(lambda: menu_up(screen_now(newcomer)), "the car menu", 10)
        time.sleep(2.5)
        assert run_of(race, WHO)["speed"] > 1.5, "still rolling"
        assert abs(off(race, WHO) - aside) < 5, "the look came back behind the menu"
        close_dialog(newcomer)
        keys.down("w")
        time.sleep(3.5)
        now, speed = off(race, WHO), run_of(race, WHO)["speed"]
        print(f"VIEW glance {aside:.0f} -> {now:.1f} after 3.5 s of driving, {speed:.0f} blocks a second")
        assert speed > 1.5, "driving all along"
        assert abs(now) < 5, (aside, now)
    finally:
        keys.up("w")
