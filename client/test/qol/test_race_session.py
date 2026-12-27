"""The whole life of a race with three real clients on a real racing server (RaceGame, RaceSession): the race, the finish,
the results, the vote and the next race. The driving is CarBot's (test_race.py); the vote is what the dialog's buttons do.
Owner's friends, 12-27: with three in a race, "race again" left the third one out."""
import math
import time

import pytest

from conftest import Game
from qol.test_race import (D, R, RACE_PLAYERS, TRACK, VIEW, Driver, Pursuit, act, bot, bot_off, built, cap_frames,  # noqa: F401
                       driver, events, game, mark, path, played_before, race, rival, run_of, seated, shot, wait_for)

T = RACE_PLAYERS[2][1]
ALL = (D, R, T)


@pytest.fixture(scope="module")
def third(qol, race):
    ctx = cap_frames(qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]}))
    ctx.add_cookies([qol.stack.cookie(RACE_PLAYERS[2][0])])
    g = Game(ctx.new_page(), qol.stack.base)
    g.open()
    g.wait_until(lambda: g.in_world, f"{T} on the smp", 240000)
    played_before(g, T)
    qol.stack.procs["velocity"].send(f"send {T} race")
    wait_for(lambda: T in race.test("state", "race")["players"], f"{T} on the racing server", 60)
    g.page.wait_for_timeout(2500)
    yield Driver(g, T, race)
    ctx.close()


@pytest.fixture
def three(race, driver, rival, third, built):
    everyone_out(race)
    yield ALL
    everyone_out(race)


def online(race):
    return [w for w in ALL if w in race.test("state", "race")["players"]]


def everyone_out(race):
    for who in online(race):
        if run_of(race, who):
            act(race, who, "lobby")
        bot_off(race, who)
    wait_for(lambda: not live(race), "no race left over", 90)


def live(race):
    return [r for r in game(race)["races"] if r["phase"] != "CLOSED"]


class Together(Pursuit):
    """Several cars steered at once: one look at the race for all of them and nobody waits for an answer, so a round takes
    a tick or two however many drive (one by one, three cars were steered twice a second and lived in the barriers)."""
    now = {}

    def look(self):
        return self.now.get(self.who)

    def out(self, throttle, steer, brake):
        self.race.proc.send(f"smppolish test state x car-bot {self.who} drive {throttle:.3f} {steer:.3f} {brake:.3f}")


def to_results(race, who, parked=None):
    """They race one lap of TRACK; `parked` stops half way round and stays there. Returns the log's mark at the start."""
    since = mark(race)
    for w in who:
        bot(race, w, "on")
    act(race, who[0], "open", TRACK, game(race)["tracks"][TRACK]["oneMake"], 1)
    for w in who[1:]:
        act(race, w, "open", TRACK)
    for w in who:
        seated(race, w)
    for w in who:
        act(race, w, "ready")
    wait_for(lambda: events(race, since, "go"), "lights out", 60)
    pts = path(race, 0)["points"]
    # the one in front is a little faster: this is about the session, not about overtaking
    drivers = {w: Together(race, w, pts, v=11.0 - 0.7 * i, ahead=10.0, gain=1.5) for i, w in enumerate(by_grid(race, who))}
    began = last = time.time()
    rounds = 0
    while not events(race, since, "results"):
        assert time.time() < began + 300, (f"{(last - began) / max(1, rounds) * 1000:.0f} ms a steering round", game(race)["races"],
                                           events(race, since, "reset"))
        Together.now = game(race)["runs"]
        for w in list(drivers):
            r = Together.now.get(w) or {}
            if r.get("carId", -1) < 0:
                drivers.pop(w)
            elif w == parked and r.get("passed", 0) >= 4:
                drivers.pop(w).stop()
            else:
                drivers[w].step()
        rounds, last = rounds + 1, time.time()
        time.sleep(0.03)
    print(f"RACE of {len(who)}: {last - began:.0f} s, {(last - began) / rounds * 1000:.0f} ms a steering round, "
          f"resets {len(events(race, since, 'reset'))}")
    return since


def by_grid(race, who):
    """The drivers from pole back, by where their cars stand (projected on where they look)."""
    r = {w: run_of(race, w) for w in who}
    yaw = math.radians(r[who[0]]["yaw"])
    return sorted(who, key=lambda w: -(r[w]["x"] * -math.sin(yaw) + r[w]["z"] * math.cos(yaw)))


def the_next_race(race, who, timeout):
    """The rematch: one race with exactly these drivers, on the grid together, each in the race's car on a place of their own."""
    r = wait_for(lambda: next((x for x in live(race) if x["phase"] in ("GRID", "LIGHTS")), None), f"the next race's grid ({game(race)['races']})", timeout)
    assert sorted(r["drivers"]) == sorted(who), f"everyone who came along is in: {r}"
    for w in who:
        run = wait_for(lambda w=w: (lambda x: x if x and x["carId"] >= 0 and x["track"] == r["track"] else None)(run_of(race, w)), f"{w}'s car on the new grid", 15)
        assert r["car"] == "null" or run["car"] == r["car"], (r, run)
    wait_for(lambda: all(run_of(race, w)["x"] != 0 and run_of(race, w)["held"] for w in who), "held on the grid", 15)
    time.sleep(0.5)
    # the race's own order (its grid) against where the cars stand: P1 in front, one car to a place
    bars = {w: run_of(race, w)["bar"] for w in who}
    stand = by_grid(race, who)
    assert [f"you start P{i + 1} " in bars[w] for i, w in enumerate(stand)] == [True] * len(who), (stand, bars)
    at = [(run_of(race, w)["x"], run_of(race, w)["z"]) for w in stand]
    assert all(math.dist(a, b) > 5 for i, a in enumerate(at) for b in at[i + 1:]), at
    return r


def test_all_three_race_again_on_the_next_track(race, three, driver):
    since = to_results(race, ALL)
    assert [e["place"] for e in events(race, since, "finished")] == [1, 2, 3]
    voted = mark(race)
    for w in ALL:
        act(race, w, "vote", "next")
    r = the_next_race(race, ALL, 10)
    assert r["track"] != TRACK, "the next track, not the same one"
    refused = [m for m in race.logs("SMPMSG", voted) if m["key"] == "race-full"]
    assert not refused, f"nobody is told the race is full: {refused}"
    shot(driver, "rematch-of-three")


def test_silence_doesnt_stop_the_next_race_and_a_slow_driver_isnt_out(race, three, third):
    """One votes, two say nothing: the time runs out and the vote decides. The third stops half way round with the brake held
    (which reverses: the resets take them back to the start), so they never finish: still racing when
    the time after the winner is up (60 s here: 1.3 reference laps are less), so placed by distance, not "out", and
    their car leaves the finished track."""
    since = to_results(race, ALL, parked=T)
    assert [e["player"] for e in events(race, since, "finished")].count(T) == 0
    said = [m["key"] for m in race.logs("SMPMSG", since) if m["key"].startswith("race-")]
    assert "race-dnf" not in said, "nobody was called out"
    wait_for(lambda: run_of(race, T) and run_of(race, T)["carId"] < 0, "the parked car off the finished track", 5)
    shot(third, "placed-by-distance")
    act(race, R, "vote", "same")
    time.sleep(15)
    assert not live(race) or live(race)[0]["phase"] == "RESULTS", "still time to answer"
    r = the_next_race(race, ALL, 25)
    assert r["track"] == TRACK


def test_a_driver_without_a_time_starts_in_the_middle(race, three, driver):
    """The reverse grid: the slower of the two with a time in front, the faster behind, and the one without a time between
    them (they were on pole, in front of the whole field)."""
    car = game(race)["tracks"][TRACK]["oneMake"]
    since = mark(race)
    for w in (D, R):
        bot(race, w, "on")
        act(race, w, "trial", TRACK, car)
        seated(race, w)
    drivers = {w: Together(race, w, path(race, run_of(race, w)["copy"])["points"], v=v, ahead=10.0, gain=1.5) for w, v in ((D, 11.0), (R, 9.5))}
    began = time.time()
    while drivers:
        assert time.time() < began + 240, (list(drivers), events(race, since, "lap"))
        Together.now = game(race)["runs"]
        for w in list(drivers):
            if any(e["valid"] for e in events(race, since, "lap", w)):
                drivers.pop(w).stop()
            else:
                drivers[w].step()
        time.sleep(0.03)
    best = {w: run_of(race, w)["best"] for w in (D, R)}
    assert run_of(race, T) is None and best[D] > 0 and best[R] > 0 and best[D] != best[R], best
    for w in ALL:
        bot(race, w, "on")
        act(race, w, "open", TRACK, car, 1)
    for w in ALL:
        seated(race, w)
    for w in ALL:
        act(race, w, "ready")
    wait_for(lambda: live(race)[0]["phase"] in ("GRID", "LIGHTS") and all(run_of(race, w)["held"] for w in ALL), "the grid", 20)
    time.sleep(0.5)
    slow, fast = sorted((D, R), key=lambda w: -best[w])
    print(f"GRID {by_grid(race, ALL)}, bests {best}")
    assert by_grid(race, ALL) == [slow, T, fast], best
    shot(driver, "grid-untimed-in-the-middle")


def test_leaving_and_dropping_out_during_the_vote(race, three, third):
    """After the results one goes to the lobby and one loses the connection: the vote doesn't wait for them, and the one who
    stays gets a race that others can join."""
    to_results(race, ALL)
    third.page.context.close()                                    # (the last test: its client doesn't come back)
    wait_for(lambda: T not in race.test("state", "race")["players"], f"{T} gone", 40)
    act(race, R, "lobby")
    act(race, D, "vote", "same")
    r = wait_for(lambda: next((x for x in live(race) if x["phase"] == "FORMING"), None), "the race opened again, at once", 5)
    assert r["drivers"] == [D], r
    assert run_of(race, R) is None
    act(race, R, "quick")
    seated(race, R)
    wait_for(lambda: (run_of(race, D) or {}).get("carId", -1) >= 0, f"{D}'s car", 15)
    act(race, R, "ready")                                         # (whoever voted for another race is ready already)
    the_next_race(race, (D, R), 10)
