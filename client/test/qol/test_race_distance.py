"""Distance raced (the stats page's row): what a car really drove on a track, and nothing else. A reset, a restart and a jump to another track add
nothing, nor does walking about in the lobby; it is there again after the racing server was started again, also when it stopped in the middle of a drive.

    SMP_STACK=<stack> SMP_GPU=1 .venv/bin/python -m pytest -q -s qol/test_race_distance.py
"""
import json
import math

import pytest

from .test_race import D, TRACK, Pursuit, act, bot, bot_off, events, game, mark, path, run_of, seated, wait_for
from .test_race_medals import drive                                                                          # noqa: F401 (a fixture)

FAR = "ridgeway"


def km(con):
    rows = json.loads(con.test("state", "stats-export", "now")["json"])["players"]
    return next((p.get("raceKm", 0) for p in rows if p["name"] == D), 0)


class Watched(Pursuit):
    """Adds up what the server says about where the car is: the other way to know how far it went."""
    went = 0.0
    last = None

    def look(self):
        r = super().look()
        if r:
            if self.last:
                self.went += math.hypot(r["x"] - self.last[0], r["z"] - self.last[1])
            self.last = r["x"], r["z"]
        return r


def go(con, blocks):
    """Drives that far along the track and stands again; the blocks driven."""
    d = Watched(con, D, path(con, run_of(con, D)["copy"])["points"], v=14.0)
    d.until(lambda r: d.went > blocks, f"{blocks} blocks", 120)
    d.stop()
    wait_for(lambda: d.look()["speed"] < 0.05, "the car stands", 15)
    return d.went


def test_only_what_was_really_driven_counts(drive):                                                          # noqa: F811
    con, d = drive({"menus": {"cards": False}})
    assert km(con) == 0
    bot(con, D, "on")
    act(con, D, "trial", TRACK, "diplomat")
    seated(con, D)
    went = go(con, 300)

    # moved, not driven: back onto the road, to the start, onto another track
    since = mark(con)
    act(con, D, "reset")
    wait_for(lambda: events(con, since, "release", D), "let go after the reset", 15)
    at = run_of(con, D)
    act(con, D, "restart", "standing")
    wait_for(lambda: math.hypot(run_of(con, D)["x"] - at["x"], run_of(con, D)["z"] - at["z"]) > 50, "the car at the start", 15)
    bot(con, D, "on")
    act(con, D, "trial", FAR, "vandal")
    wait_for(lambda: (run_of(con, D) or {}).get("track") == FAR, "the other track", 40)
    seated(con, D)

    # the lobby: on foot, far
    bot_off(con, D)
    act(con, D, "lobby")
    wait_for(lambda: run_of(con, D) is None, "the lobby", 20)
    d.page.keyboard.down("w")
    d.page.wait_for_timeout(3000)
    d.page.keyboard.up("w")
    got = km(con) * 1000
    print(f"DISTANCE: {went:.0f} blocks driven, {got:.0f} counted")
    assert got == pytest.approx(went, rel=0.05, abs=15)

    # the server stops in the middle of a drive: that drive counts too, and nothing before it is lost or doubled
    bot(con, D, "on")
    act(con, D, "trial", TRACK, "diplomat")
    seated(con, D)
    went += go(con, 200)
    con.proc.stop("stop")
    con, d = drive({"menus": {"cards": False}})
    got = km(con) * 1000
    print(f"DISTANCE after another start: {went:.0f} blocks driven, {got:.0f} counted")
    assert got == pytest.approx(went, rel=0.05, abs=20)
    assert game(con)["runs"] == {}
