"""Drift together in our own client (docs/DRIFT-PLAN.md § Drift together): one shared copy of a drift map, everybody in a run of their
own. Two drivers see each other and the points over the other's car, go through each other without a correction, come and go, and
everybody else hears once that somebody is there. A full map says so. Alone it stays as it was: a copy of one's own.

    SMP_STACK=stack-drift SMP_GPU=1 SMP_SITE=<site> RACE_SHOTS=<folder> .venv/bin/python -m pytest -q -s qol/test_drift_together.py
"""
import time

import pytest
import yaml

from qol_fixtures import RACE_PLAYERS, SMP, VIEW, HarnessError, cap_frames, chat_lines
from race_rival import Rival

from .test_drift import D, LOT, R, PadPursuit, car, driver, join, keys                                                       # noqa: F401 (fixtures)
from .test_race import act, close_dialog, driving_real, events, game, mark, path, run_of, shot, wait_for
from .test_race_cards import bring, cards, opened, press
from .test_race_tab import footer

MAP = "dockyard"
OFF = yaml.safe_load((SMP / "smp/polish/src/main/resources/config.yml").read_text())["race"].get("tracks-off", [])        # (closed ones are on no card)


@pytest.fixture(scope="module")
def race(qol):
    if getattr(qol.stack, "race", None) is not None:
        pytest.skip("this stack's racing server already runs with other settings")
    f = qol.stack.race_private
    conf = yaml.safe_load(f.read_text()) or {}
    conf.setdefault("race", {}).update({"drift-trial": True, "menus": {"cards": True}, "drift-together": {"most": 2, "away": 100, "quiet": 300}})
    f.write_text(yaml.safe_dump(conf))
    con = qol.stack.start_race()
    wait_for(lambda: game(con)["built"], "every track built", 900)
    yield con


@pytest.fixture(scope="module")
def other(qol, race, driver):                                                                               # noqa: F811
    ctx = cap_frames(qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]}))
    yield join(qol, race, ctx, R, RACE_PLAYERS[1][0])
    ctx.close()


def together(race, d, model="diplomat", track=MAP):
    close_dialog(d)
    act(race, d.name, "together", track, model)
    driving_real(race, d.name)
    wait_for(lambda: car(d).get("driving"), f"{d.name}'s client drives", 30)
    r = run_of(race, d.name)
    assert r["together"] and r["copy"] == 0 and r["track"] == track, r
    return r


def test_solo_has_a_copy_of_its_own(race, driver):                                                          # noqa: F811
    act(race, D, "trial", MAP, "diplomat")
    driving_real(race, D)
    r = run_of(race, D)
    assert not r["together"] and r["copy"] != 0, "copy 0 is everybody's"
    act(race, D, "lobby")


def test_two_on_one_map_from_the_menu(race, driver, other):                                                 # noqa: F811
    act(race, R, "lobby")
    _, c = opened(race, driver)
    press(driver, c["tabs"]["together"])
    press(driver, cards(driver)["cards"][MAP])
    c = cards(driver)
    assert c["others"] and c["button"] == "Drift with others", c
    since = mark(race)
    press(driver, c["go"])
    wait_for(lambda: (run_of(race, D) or {}).get("together"), "on the shared map", 20)
    driving_real(race, D)
    e = events(race, since, "together", D)[-1]
    assert e["there"] == 1 and e["told"], e
    # the other one's menu: it opens there, says who is on it, and joins with one press
    _, c = opened(race, other, R)
    assert (c["tab"], c["card"]) == ("together", MAP), c
    assert c["button"] == "Join · 1 there", c
    other.page.wait_for_timeout(1500)
    shot(other, "together-menu")
    since = mark(race)
    press(other, c["go"])
    wait_for(lambda: (run_of(race, R) or {}).get("together"), "the second one is on it", 20)
    driving_real(race, R)
    e = events(race, since, "together", R)[-1]
    assert e["there"] == 2 and not e["told"], e
    side = wait_for(lambda: (lambda s: s if len(s) == 2 else None)(run_of(race, D)["sidebar"]), "who is here, in the list", 10)
    assert any(D in s for s in side) and any(R in s for s in side), side
    shot(driver, "together-start")


def test_through_each_other_and_the_points_are_over_the_car(race, driver, other):                           # noqa: F811
    """One stands at the start, the other drives off through it, sliding: no correction, no hit, and its points on the other's screen."""
    together(race, driver)
    together(race, other)
    before = {d.name: car(d)["corrections"] for d in (driver, other)}
    stood = run_of(race, D)
    me = run_of(race, R)["carId"]
    wait_for(lambda: str(me) in car(driver)["ghost"], "the other car is known here", 10)
    assert car(driver)["ghost"][str(me)] == 0, f"both at the start: no face in front of one's own, no car round it: {car(driver)['ghost']}"
    shot(driver, "together-both-at-the-start")
    other.grab()
    gas, steer, hand = keys(other)
    seen, end = [], time.time() + 14
    gas(True)
    t0 = time.time()
    while time.time() < end:
        t = time.time() - t0
        steer(1 if 2.5 < t < 4.5 else -1 if 4.5 <= t < 7 else 0)
        hand(2.5 < t < 2.9)
        o = (car(driver).get("over") or {}).get(str(me))
        if o:
            seen.append(o)
            if len(seen) == 3:
                shot(driver, "together-points-over")
        driver.page.wait_for_timeout(60)
    gas(False)
    steer(0)
    shot(driver, "together-after")
    assert [o for o in seen if o["sliding"] and o["points"] > 0], f"its slide's points over the car: {seen[:5]}"
    assert not (car(other).get("over") or {}).get(str(me)), "nothing over one's own car"
    assert car(driver)["ghost"][str(me)] == 1, f"solid again from a few lengths away: {car(driver)['ghost']}"
    now = {d.name: car(d)["corrections"] for d in (driver, other)}
    assert now == before, f"nobody is corrected: {before} -> {now}"
    r = run_of(race, D)
    assert abs(r["x"] - stood["x"]) + abs(r["z"] - stood["z"]) < 0.2, "the car that stood there was not moved"


def test_a_run_together_counts_like_one_alone(race, driver, other):                                         # noqa: F811
    """To the finish while the other stands there: the list has its points, best first; so has the board of the solo runs; the finish has its sign."""
    together(race, other)
    together(race, driver)
    driver.grab()
    since = mark(race)
    p = PadPursuit(race, D, driver, path(race, 0, track=MAP)["points"], v=15.0, ahead=12.0, gain=2.0)
    flick, sign, end = 0, [750, 765], time.time() + 120
    try:
        while time.time() < end and not events(race, since, "drift-run", D):
            r = run_of(race, D)
            if flick == 0 and r["along"] > 45:                     # the first corner with a tap of the handbrake
                flick = time.time()
                p.pad.button(0, 1.0)
            if flick and time.time() - flick > 0.3:
                p.pad.button(0, 0.0)
            if sign and r["along"] > sign[0]:
                assert r["drift"]["sign"] == 4, "the finish has its sign: a beam, two posts, the word"
                shot(driver, f"together-finish-ahead-{sign.pop(0)}")
            p.step()
        run = wait_for(lambda: events(race, since, "drift-run", D), "the end of the run", 5)[-1]
    finally:
        p.stop()
    assert not sign and run["counts"] and run["points"] > 0 and run["pb"] and run["record"], run
    n = f"{round(run['points']):,}"
    side = wait_for(lambda: (lambda s: s if any(n in line for line in s) else None)(run_of(race, R)["sidebar"]), "its points on the other's list", 10)
    assert D in side[0] and n in side[0] and R in side[1], side
    t = footer(race, f"racing  ·  Dockyard  ·  your best run {n}  ·", "the tab list has the map and one's best")
    assert t["list"][D].endswith(f"drift {n}") and t["list"][R].endswith("🏆 0"), f"each driver's best run here, or their wins: {t['list']}"
    act(race, D, "trial", MAP, "diplomat")
    driving_real(race, D)
    alone = wait_for(lambda: run_of(race, D)["sidebar"], "the list alone", 10)
    assert any(n in line for line in alone), f"the same board as alone: {alone}"
    act(race, D, "lobby")


def test_the_lot_with_others_is_practice(race, driver, other):                                              # noqa: F811
    """The last card with others: nothing counts, no time, who is there without points; alone it has a copy of its own."""
    act(race, R, "lobby")
    _, c = opened(race, driver)
    press(driver, c["tabs"]["together"])
    c = cards(driver)
    assert list(c["cards"])[-1] == LOT, c["cards"]
    press(driver, bring(driver, LOT, "cards"))                    # (the row is longer than this window)
    c = cards(driver)
    assert (c["card"], c["others"], c["button"], c["cut"]) == (LOT, True, "Drift with others", ""), c
    shot(driver, "together-lot-menu")
    since, lines = mark(race), len(driver.g.console)
    press(driver, c["go"])
    wait_for(lambda: (run_of(race, D) or {}).get("track") == LOT, "on The Lot", 20)
    driving_real(race, D)
    said = wait_for(lambda: [s for s in chat_lines(driver.g, lines) if "The Lot" in s], "the first line", 10)[0]
    assert "with others" in said and "come and go any time" in said and "practice, no records" in said and "finish" not in said, said
    assert len(run_of(race, D)["sidebar"]) == 3 and D not in str(run_of(race, D)["sidebar"]), "nobody else: how to drift"
    _, c = opened(race, other, R)
    assert (c["tab"], c["card"], c["button"]) == ("together", LOT, "Join · 1 there"), f"where somebody is comes first: {c}"
    press(other, c["go"])
    wait_for(lambda: (run_of(race, R) or {}).get("together"), "the second one is there", 20)
    driving_real(race, R)
    side = wait_for(lambda: (lambda s: s if len(s) == 2 else None)(run_of(race, D)["sidebar"]), "who is here", 10)
    assert {s.strip() for s in side} == {D, R}, f"names, no points, no runs: {side}"
    st = run_of(race, D)
    assert st["copy"] == 0 and st["drift"]["left"] == -1, st
    t = footer(race, "racing  ·  The Lot  ·", "the tab list has the place")
    assert "best" not in t["footer"] and t["list"][D].endswith("🏆 0") and t["list"][R].endswith("🏆 0"), f"nothing is recorded here: {t}"
    wait_for(lambda: str(run_of(race, R)["carId"]) in car(driver)["ghost"], "through each other here too", 10)
    shot(driver, "together-lot")
    # solo: a copy of one's own, while the other stays on everybody's
    act(race, D, "trial", LOT, "diplomat")
    driving_real(race, D)
    r = run_of(race, D)
    assert not r["together"] and r["copy"] != 0, r
    assert not events(race, since, "drift-run") and not events(race, since, "drift-late")
    act(race, D, "lobby")
    act(race, R, "lobby")


@pytest.mark.parametrize("track,pay", [(t, pay) for t, pay in [("long_mile", 0.35), ("bayline", 0.45)] if t not in OFF])
@pytest.mark.parametrize("mode", ["trial", "together"])
def test_a_highway_has_a_time_limit_and_its_own_rules_and_pay(race, driver, mode, track, pay):              # noqa: F811
    """Two branches met in the one line that begins a run: neither the limit nor the map's own rules and pay may be lost."""
    act(race, D, "trial", MAP, "diplomat")
    driving_real(race, D)
    road = run_of(race, D)["drift"]
    act(race, D, mode, track, "diplomat")
    driving_real(race, D)
    r = run_of(race, D)
    assert r["track"] == track and r["together"] == (mode == "together"), r
    d = r["drift"]
    assert 180 <= d["left"] <= 300 and d["left"] % 5 == 0, f"some 2240 blocks: {d['left']} s"
    assert d["times"] == pytest.approx(road["times"] * pay), (road, d)
    assert d["rules"] == ":x8.0:s0.25:a25.0:g0.1/0.1/2.0" and road["rules"] == ":x8.0", (road["rules"], d["rules"])
    act(race, D, "lobby")


def test_long_mile_has_one_finish_sign_and_time_to_spare_with_somebody_there(race, driver, other):          # noqa: F811
    """The road's own sign stands over its finish: a second one would hang in it. Down the middle, no slide, the other one beside the start."""
    together(race, other, track="long_mile")
    together(race, driver, track="long_mile")
    driver.grab()
    since = mark(race)
    p = PadPursuit(race, D, driver, path(race, 0, track="long_mile")["points"], v=28.0, ahead=25.0, gain=1.0)
    at, left, end, held, since_key = [30, 2100, 2200], None, time.time() + 150, False, time.time()
    try:
        while time.time() < end and not events(race, since, "drift-run", D):
            r = run_of(race, D)
            if r and r["drift"]["left"] > 0:                        # (-1 once it is over)
                left = r["drift"]["left"]
            if at and r and r["along"] > at[0]:
                assert r["drift"]["sign"] == 0, "the road has its own"
                shot(driver, f"together-long-mile-{at.pop(0)}")
            if time.time() - since_key > (0.3 if held else 30):     # the other one touches the wheel now and then: after 100 s without (`away` above) its place is free,
                held, since_key = not held, time.time()            # and this road takes longer than that
                (other.page.keyboard.down if held else other.page.keyboard.up)("a")
            p.step()
        wait_for(lambda: events(race, since, "drift-run", D), "the end of the run", 5)
    finally:
        p.stop()
        other.page.keyboard.up("a")
    assert not at and left > 60, (at, left)
    assert not events(race, since, "drift-late", D) and run_of(race, R)["track"] == "long_mile"
    act(race, D, "lobby")
    act(race, R, "lobby")


def left_out(d, lines, had):
    """The line that says why they sit in another car, once."""
    # (the page's console only reaches us while the page is asked something, and waiting alone asks nothing)
    wait_for(lambda: d.page.wait_for_timeout(50) or any("scores too easily" in s for s in chat_lines(d.g, lines)), "told why", 10)
    said = " ".join(chat_lines(d.g, lines))
    assert said.count("scores too easily") == 1 and f"the {had} scores too easily on this map, so you drive the " in said and "you can take" in said, said


def test_a_car_a_map_leaves_out_is_swapped_and_said_with_others_too(race, driver, other):                   # noqa: F811
    """By the card, by joining somebody who is there, and by a page that still offers the car (the action itself)."""
    # the action itself
    act(race, R, "lobby")
    lines = len(driver.g.console)
    act(race, D, "together", "long_mile", "cagouille")
    driving_real(race, D)
    r = run_of(race, D)
    assert r["together"] and r["track"] == "long_mile" and r["car"] == game(race)["tracks"]["long_mile"]["oneMake"], r
    left_out(driver, lines, "Cagouille")
    # the card, nobody there: their last car was one this map leaves out
    act(race, D, "lobby")
    for d, who in ((driver, D), (other, R)):                        # (the second one joins the first there)
        _, c = opened(race, d, who)
        press(d, c["tabs"]["together"])
        press(d, bring(d, MAP, "cards"))
        press(d, bring(d, "car:cagouille"))
        press(d, cards(d)["go"])
        wait_for(lambda: (run_of(race, who) or {}).get("car") == "cagouille", "in the one they like", 20)
        driving_real(race, who)
        _, c = opened(race, d, who)
        press(d, cards(d)["tabs"]["together"])
        press(d, bring(d, "long_mile", "cards"))
        c = cards(d)
        assert c["card"] == "long_mile" and "car:cagouille" not in c["items"] and c["button"] == ("Drift with others" if d is driver else "Join · 1 there"), c
        shot(d, f"left-out-{'open' if d is driver else 'join'}")
        lines = len(d.g.console)
        press(d, c["go"])
        wait_for(lambda: (run_of(race, who) or {}).get("track") == "long_mile", "on the Long Mile", 20)
        driving_real(race, who)
        r = run_of(race, who)
        assert r["together"] and r["car"] == c["item"].split(":")[1] != "cagouille", r
        left_out(d, lines, "Cagouille")
    assert game(race)["runs"][D]["track"] == game(race)["runs"][R]["track"] == "long_mile"
    for who in (D, R):
        act(race, who, "lobby")


def test_a_full_map_says_so_and_leaving_makes_room(qol, race, driver, other):                               # noqa: F811
    together(race, driver)
    together(race, other)
    third = Rival(race, qol.stack.procs["velocity"], qol.stack.ports["velocity"], RACE_PLAYERS[2][1])
    try:
        with pytest.raises(HarnessError, match="not on it"):                                                # two are the most here
            race.test("state", "race-do", third.name, "together", MAP)
        assert run_of(race, third.name) is None
        act(race, R, "lobby")
        wait_for(lambda: len(run_of(race, D)["sidebar"]) == 1, "gone from the list", 10)
        since = mark(race)
        act(race, third.name, "together", MAP)
        e = wait_for(lambda: events(race, since, "together", third.name), "room again", 20)[-1]
        assert e["there"] == 2, e
        # and on the menu of the one outside the card is shut, with the reason
        _, c = opened(race, other, R)
        press(other, c["tabs"]["together"])
        press(other, cards(other)["cards"][MAP])
        c = cards(other)
        assert c["button"] == "", c
        shot(other, "together-full")
        other.page.keyboard.press("Escape")
    finally:
        third.close()
    wait_for(lambda: len(run_of(race, D)["sidebar"]) == 1, "whoever leaves the server leaves the map", 20)


def test_whoever_does_nothing_makes_room(race, driver, other):                                              # noqa: F811
    act(race, R, "lobby")
    together(race, driver)
    wait_for(lambda: run_of(race, D) is None, "back in the lobby after 100 s without a pedal", 130)
