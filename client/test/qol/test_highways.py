"""The drift maps without bends that are open (docs/DRIFT-PLAN.md § The two highways' own rules; race.tracks-off keeps one closed), in our own client: a car the
map doesn't offer isn't on its card, and whoever comes with one reads why and which cars they can take; all wheels beside the road say what
that costs at that moment; the end of a run says nothing about corners.

    SMP_STACK=stack-hwy1 SMP_GPU=1 SMP_SITE=<site> RACE_SHOTS=<folder> .venv/bin/python -m pytest -q -s qol/test_highways.py
"""
import re
import time

import pytest
import yaml

from qol_fixtures import SMP, chat_lines

from .test_drift import D, car, driver, keys, sit                                                           # noqa: F401 (fixtures)
from .test_drift_points import hud
from .test_race import act, client_now, driving_real, events, mark, menu_shown, path, run_of, shot, wait_for
from .test_race_cards import bring, cards, driving, opened, press, race                                     # noqa: F401 (fixtures)
from .test_race_tracks import KeyLap, plan, runout

CONF = yaml.safe_load((SMP / "smp/polish/src/main/resources/config.yml").read_text())
OFF = CONF["race"]["tracks-off"]
MAPS = {t: m for t, m in CONF["race"]["drift-points"]["maps"].items() if t not in OFF}
LEFT_OUT = {"long_mile": ["cagouille"], "bayline": ["cagouille", "hippo", "diplomat_estate"]}


def answer(race, seq, what):                                                                                # noqa: F811
    raw = bytes([22, 1]) + int(seq).to_bytes(4, "big") + len(what).to_bytes(2, "big") + what.encode()
    assert race.test("state", "qol-raw", D, raw.hex())["thrown"] == "", what


@pytest.mark.parametrize("track", MAPS)
def test_a_left_out_car_says_why_and_what_to_take(race, driver, track):                                     # noqa: F811
    left = MAPS[track]["without"]
    assert left == LEFT_OUT[track], left
    for n, model in enumerate(left):
        e, _ = opened(race, driver)
        answer(race, e["seq"], f"drift|dockyard|car:{model}")
        driving(race, D, "dockyard", model)
        e, c = opened(race, driver)
        while cards(driver)["tab"] != "drift":
            press(driver, cards(driver)["tabs"]["drift"])
        at = bring_card(driver, track)
        press(driver, at)
        c = cards(driver)
        assert c["card"] == track, c
        offered = [i.split(":")[1] for i in c["items"]]
        assert offered and not set(left) & set(offered), offered
        driver.page.wait_for_timeout(1500)
        shot(driver, f"highway-left-out-card-{track}-{model}")
        since = len(driver.g.console)
        press(driver, cards(driver)["go"])
        r = wait_for(lambda: (lambda r: r if r and r["track"] == track else None)(run_of(race, D)), f"a run on {track}", 15)
        assert r["car"] in offered, r
        said = wait_for(lambda: next((x for x in chat_lines(driver.g, since) if "too easily" in x), None), "why, in chat", 8)
        print("LEFT OUT", model, "->", r["car"], "|", said)
        named = said.split("you can take ")[1].split(", ")
        assert len(named) == len(offered) and len(set(named)) == len(named), (named, offered)
        driver.page.wait_for_timeout(700)
        shot(driver, f"highway-left-out-chat-{track}-{model}")
    # a car the map takes: not a word
    e, _ = opened(race, driver)
    answer(race, e["seq"], "drift|dockyard|car:quad")
    driving(race, D, "dockyard", "quad")
    e, _ = opened(race, driver)
    since = len(driver.g.console)
    answer(race, e["seq"], f"drift|{track}|car:quad")
    driving(race, D, track, "quad")
    driver.page.wait_for_timeout(1500)
    assert not [x for x in chat_lines(driver.g, since) if "too easily" in x]
    driver.page.keyboard.press("Escape")                           # (answered behind the screen's back: it is still up)
    driver.page.wait_for_timeout(500)


def test_a_closed_map_is_nowhere(race, driver):                                                             # noqa: F811
    """race.tracks-off: not built, on no card, and asking for it by name (an old menu, a made-up answer) starts nothing."""
    assert OFF, "nothing is switched off: this test has nothing to look at"
    e, c = opened(race, driver)
    for track in OFF:
        assert track not in race.test("state", "race-game")["tracks"]
        assert not [t for t in e["tabs"].values() if track in t], e["tabs"]
        answer(race, e["seq"], f"drift|{track}|car:quad")
        driver.page.wait_for_timeout(2500)
        r = run_of(race, D)
        assert not r or r["track"] != track, r
        e, c = opened(race, driver)
    driver.page.keyboard.press("Escape")
    driver.page.wait_for_timeout(500)


def bring_card(d, track):
    """The card on the screen: a row wider than the window is moved with the wheel."""
    wide = d.page.viewport_size["width"]
    for _ in range(40):
        a = cards(d)["cards"][track]
        d.page.wait_for_timeout(200)
        b = cards(d)["cards"][track]
        x, y = d.gui_xy(*b[:2])
        if a[0] == b[0] and 60 < x < wide - 60:
            return b
        if a[0] == b[0]:
            d.page.mouse.move(wide / 2, y)
            d.page.mouse.wheel(0, 120 if x > wide / 2 else -120)
    raise AssertionError(f"{track} never came onto the screen: {cards(d)}")


def test_the_grass_says_what_it_costs(race, driver):                                                        # noqa: F811
    """A slide held to one side goes off the road: at that moment the display says how much went and that more is going, and the number falls.
    Also for somebody still being taught (12-30: "now steer the other way" stood there while the number fell without a word)."""
    sit(race, driver, "long_mile", "diplomat")
    driver.grab()
    gas, steer, hand = keys(driver)
    seen, since, off = [], mark(race), None
    gas(True)
    try:
        # (from 28 b/s the car stays out at least 2.6 s however long the handbrake is held; from 20 it is back on the road before the second line is due)
        wait_for(lambda: run_of(race, D)["speed"] > 28, "up to speed", 40)
        steer(1)
        hand(True)
        driver.page.wait_for_timeout(350)
        hand(False)
        end = time.time() + 14
        while time.time() < end and (off is None or time.time() < off + 2.5):
            h = hud(driver)
            if h.get("points"):
                seen.append((round(time.time(), 2), int(h["points"].replace(",", "")), h["why"], h["combo"]))
                if off is None and h["why"].startswith("off the road"):
                    off = time.time()
                    shot(driver, "highway-grass")
    finally:
        steer(0)
        gas(False)
    print("GRASS", seen)
    cost = events(race, since, "drift-grass", D)
    assert off and cost and cost[0]["value"] > 0, (seen[-5:], cost)
    says = [w for _, _, w, _ in seen]
    first = next(i for i, w in enumerate(says) if re.fullmatch(r"off the road, -[\d,]+", w))
    assert "off the road: points running out" in says[first:], says[first:]
    before, after = max(n for _, n, _, _ in seen[:first]), seen[first][1]
    assert after < before, f"the number itself goes down: {before} -> {after}"


def test_the_end_of_a_run_speaks_of_no_corners(race, driver):                                               # noqa: F811
    """Long Mile down the middle without a swing (skeptic P6): the result and the tip, as read on the screen."""
    sit(race, driver, "long_mile", "diplomat")
    driver.grab()
    since, csince = mark(race), client_now(driver)
    # the hand of test_race_tracks' long drive, which holds this road at 35 b/s (12-30: a pad at full gas snaked, spun and stood nose to the hedge)
    pts = runout(path(race, run_of(race, D)["copy"], track="long_mile")["points"], False)
    p = KeyLap(race, D, driver.page, pts, gain=1.3).paced(plan(pts, 40.0, lateral=9.0, circuit=False))
    end = time.time() + 200
    try:
        while time.time() < end and not events(race, since, "drift-run", D):
            p.step()
            time.sleep(0.04)
        run = wait_for(lambda: events(race, since, "drift-run", D), "the end of the run", 5)[-1]
    finally:
        p.stop()
    menu_shown(race, driver, since, csince, "drift-result")
    lines = run_of(race, D)["drift"]["result"]
    print("RESULT", run, lines)
    driver.page.wait_for_timeout(500)
    shot(driver, "highway-result")
    assert "swings" in lines[1] and not re.search(r"corner|bend|tight", " ".join(lines)), lines
    assert len(lines) == (3 if run["tip"] == "NONE" else 4) and lines[2].startswith("time "), (run, lines)
