"""A race car put on the start from far away stands on the road. To the car physics a chunk that isn't loaded is a wall:
until 2026-12-27 a restart from a sprint's finish (39 chunks from its start) or from the far side of a circuit could put
the car into such a wall, which squeezed it up into the air, where it stayed. Here: the restart by itself after a sprint's
finish, a restart asked for on the far side of a circuit, and one with our own client at the wheel."""
import math
import os
import time

import pytest

from qol.test_race import (D, KeyPursuit, Pursuit, act, bot, bot_off, built, close_dialog, driver, driving_real,  # noqa: F401
                           events, mark, path, race, run_of, seated, wait_for)

SPRINT, CIRCUIT = "quarry_dash", "ridgeway"
ROUNDS = int(os.environ.get("RESTART_ROUNDS", "1"))              # how often it happens: more rounds


def line_of(race, track):
    p = path(race, run_of(race, D)["copy"], track=track)
    pts = p["points"]
    if not p["circuit"]:                                         # a sprint: straight on past the finish
        a, b = pts[-4], pts[-1]
        h = math.hypot(b[0] - a[0], b[2] - a[2])
        pts = pts + [[b[0] + (b[0] - a[0]) / h * 2 * k, b[1], b[2] + (b[2] - a[2]) / h * 2 * k, b[3] + 2 * k, 0, 0, 0] for k in range(1, 30)]
    return p, pts


def drive_until(drv, top, cond, what, timeout):
    """Calmly: slowly round bends and onto whole-block steps."""
    n = len(drv.pts)

    def judged(r):
        near = [drv.pts[(drv.i + k) % n] for k in range(12)]
        bend = max(abs(p[4]) for p in near)
        step = any(b[1] - a[1] > 0.6 for a, b in zip(near[:8], near[1:9]))
        drv.v = 6.0 if step else min(top, math.sqrt(6.0 / max(1e-6, bend)))
        return cond(r)
    got = drv.until(judged, what, timeout)
    drv.stop()
    if not isinstance(drv, KeyPursuit):
        # CarBot keeps its last input, and a brake held past standstill is reverse gear with its idle creep, which a
        # restart keeps (CarNet.place): so the last bit with the handbrake, then nothing pressed
        wait_for(lambda: run_of(drv.race, D)["speed"] < 2, "braking", 5)
        bot(drv.race, D, "drive", 0, 0, 0, 1)
        wait_for(lambda: run_of(drv.race, D)["speed"] < 0.3, "standing", 3)
        bot(drv.race, D, "drive", 0, 0, 0)
    return got


def stands(race, track, what, seconds=8):
    """Whether the car comes to stand on the start's road, let go (printed: where it was instead)."""
    road = min(path(race, run_of(race, D)["copy"], track=track)["points"], key=lambda q: abs(q[3]))
    time.sleep(1.5)
    deadline = time.time() + seconds
    while True:
        r = run_of(race, D)
        ok = math.hypot(r["x"] - road[0], r["z"] - road[2]) < 15 and abs(r["y"] - road[1]) < 1.2 and r["speed"] < 0.6 and not r["held"]
        if ok or time.time() > deadline:
            print(f"{'STANDS' if ok else 'NOT ON THE ROAD'} {what}: {r['y'] - road[1]:.1f} above it, "
                  f"{math.hypot(r['x'] - road[0], r['z'] - road[2]):.0f} from the line, {r['speed']:.1f} b/s, held {r['held']}")
            return ok
        time.sleep(0.2)


def drives_off(drv):
    drv.until(lambda r: r and r["speed"] > 3 and 25 < r["along"] < 80, "driving off after the restart", 25)
    drv.stop()


@pytest.fixture
def clean(race, driver, built):
    driver.close_any_screen()
    close_dialog(driver)
    bot_off(race, D)
    yield
    act(race, D, "lobby")
    bot_off(race, D)


def test_after_a_sprints_finish_the_car_stands_on_the_start_again(race, driver, clean):
    bot(race, D, "on")
    good = []
    for k in range(ROUNDS):
        act(race, D, "trial", SPRINT)
        seated(race, D)
        _, pts = line_of(race, SPRINT)
        since = mark(race)
        drive_until(Pursuit(race, D, pts, ahead=9.0, gain=1.4), 14.0, lambda r: events(race, since, "lap", D), "the finish", 300)
        wait_for(lambda: events(race, since, "restart", D), "back to the start by itself", 15)
        good.append(stands(race, SPRINT, f"sprint finish {k + 1}"))
    assert all(good), f"{good.count(False)} of {len(good)} restarts left the car off the road"
    drives_off(Pursuit(race, D, pts, v=8.0))


def test_a_restart_from_the_far_side_of_a_circuit(race, driver, clean):
    bot(race, D, "on")
    act(race, D, "trial", CIRCUIT)
    seated(race, D)
    p, pts = line_of(race, CIRCUIT)
    start = min(p["points"], key=lambda q: abs(q[3]))
    far = max(p["points"], key=lambda q: max(abs(q[0] - start[0]), abs(q[2] - start[2])))
    since = mark(race)
    drive_until(Pursuit(race, D, pts, gain=1.4), 16.0, lambda r: r and far[3] - 15 < r["along"] < far[3] + 60, "the far side", 200)
    act(race, D, "restart", "standing")
    wait_for(lambda: events(race, since, "restart", D), "the restart", 10)
    assert stands(race, CIRCUIT, f"circuit, from {math.hypot(far[0] - start[0], far[2] - start[2]):.0f} blocks away")
    drives_off(Pursuit(race, D, pts, v=8.0))


def test_our_own_client_after_a_restart_from_afar(race, driver, clean):
    """The real client predicts the car with the blocks it was sent: it too needs the start's ground before it drives."""
    act(race, D, "trial", SPRINT)
    driving_real(race, D)
    driver.grab()
    _, pts = line_of(race, SPRINT)
    since = mark(race)
    drive_until(KeyPursuit(race, D, driver.page, pts, ahead=9.0, gain=1.3), 13.0, lambda r: r and r["along"] > 520, "far from the start", 200)
    act(race, D, "restart", "standing")
    wait_for(lambda: events(race, since, "restart", D), "the restart", 10)
    assert stands(race, SPRINT, "our client, from half way")
    drives_off(KeyPursuit(race, D, driver.page, pts, v=8.0))


def test_whoever_braked_into_reverse_stands_on_the_start(race, driver, clean):
    """S held through the finish and past standstill is reverse gear with its creep armed: let go, and put on the start (by
    itself after a sprint, or by a restart), the car stands there until a key is pressed, and its driver's client needs no
    correction after the one that put it there."""
    bot(race, D, "on")
    act(race, D, "trial", SPRINT)
    seated(race, D)
    _, pts = line_of(race, SPRINT)

    def into_reverse():
        bot(race, D, "drive", 0, 0, 1)
        wait_for(lambda: run_of(race, D)["speed"] < 1, "braking", 5)
        time.sleep(0.8)                                          # held on: it backs up
        bot(race, D, "drive", 0, 0, 0)

    def stays(what):
        assert stands(race, SPRINT, what)
        r, seen = run_of(race, D), bot(race, D, "?")["corrections"]
        time.sleep(5)
        now = run_of(race, D)
        moved = math.hypot(now["x"] - r["x"], now["z"] - r["z"])
        print(f"STAYS {what}: {moved:.2f} blocks in 5 s, {bot(race, D, '?')['corrections'] - seen} corrections")
        assert moved < 0.1
        assert bot(race, D, "?")["corrections"] == seen

    pursuit = Pursuit(race, D, pts, ahead=9.0, gain=1.4)
    pursuit.v = 10.0
    since = mark(race)
    pursuit.until(lambda r: r and r["along"] > 45, "off the line", 40)
    into_reverse()
    act(race, D, "restart", "standing")
    wait_for(lambda: events(race, since, "restart", D), "the restart", 10)
    stays("a restart after braking into reverse")

    since = mark(race)
    drive = Pursuit(race, D, pts, ahead=9.0, gain=1.4)
    n = len(pts)

    def finished(r):
        near = [pts[(drive.i + k) % n] for k in range(12)]
        step = any(b[1] - a[1] > 0.6 for a, b in zip(near[:8], near[1:9]))
        drive.v = 6.0 if step else min(14.0, math.sqrt(6.0 / max(1e-6, max(abs(p[4]) for p in near))))
        return events(race, since, "lap", D)
    drive.until(finished, "the finish", 300)
    into_reverse()
    wait_for(lambda: events(race, since, "restart", D), "back to the start by itself", 15)
    stays("the finish with S held")
