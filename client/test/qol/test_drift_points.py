"""The points of drift mode in our own client (docs/DRIFT-PLAN.md § Points): on The Lot a slide shows the angle, the points and the
combo beside each other, a swing raises the combo and says so, straightening up banks; on Dockyard a whole run ends with its result,
the car back at the start, a tip and a place on the board; a phone has room for all of it.

    SMP_STACK=stack-drift SMP_GPU=1 SMP_SITE=<site> RACE_SHOTS=<folder> .venv/bin/python -m pytest -q -s qol/test_drift_points.py
"""
import contextlib
import time

import pytest
import yaml
from fingers import Finger

from qol_fixtures import RACE_PLAYERS, SMP

from .test_drift import LOT, D, R, PadPursuit, Slide, car, driver, join, keys, race, sit                    # noqa: F401 (fixtures)
from .test_race import act, click_menu, client_now, close_dialog, events, game, mark, menu_shown, path, run_of, shot, wait_for


def hud(d):
    return (car(d).get("own") or {}).get("drift") or {}


def swing(d, name):
    """Gas, a flick to the right, then over to the left; every look at the HUD on the way."""
    gas, steer, hand = keys(d)
    s, seen = Slide(d), []

    def look():
        seen.append(hud(d))
        return s.look()
    try:
        gas(True)
        wait_for(lambda: look() is not None and s.rows and s.rows[-1][4] >= 16, "up to speed", 25)
        steer(1)
        hand(True)
        d.page.wait_for_timeout(350)
        hand(False)
        wait_for(lambda: look() > 20, "a slide to the right", 4)
        end = time.time() + 0.8
        while time.time() < end:
            look()
        shot(d, name + "-slide")
        steer(-1)
        wait_for(lambda: look() < -20, "a slide to the left", 4)
        end = time.time() + 0.9
        while time.time() < end:
            look()
        shot(d, name + "-swing")
        steer(0)
        gas(False)
        end = time.time() + 2.6
        while time.time() < end:
            look()
    finally:                                                      # (a key left down drove on in the next test)
        gas(False)
        steer(0)
        hand(False)
    return seen


@contextlib.contextmanager
def ceiling(qol, race, where, most):                                                                         # noqa: F811
    """The combo's ceiling (race.drift-points.combo-most) from the next car on."""
    f = qol.stack.race_private
    before = f.read_text()
    conf = yaml.safe_load(before) or {}
    conf["race"].setdefault("drift-points", {})["combo-most"] = {where: most}
    f.write_text(yaml.safe_dump(conf))
    race.run("smppolish reload", expect=r"(?i)reload", timeout=20)
    try:
        yield
    finally:
        f.write_text(before)
        race.run("smppolish reload", expect=r"(?i)reload", timeout=20)


def fills_the_combo(d, name, gas, steer, hand):
    """A slide to the right, swung over once and held: with a ceiling of 1.5 the word says that the combo is full."""
    s = Slide(d)
    gas(True)
    wait_for(lambda: s.look() is not None and s.rows and s.rows[-1][4] >= 16, "up to speed", 25)
    steer(1)
    hand(True)
    d.page.wait_for_timeout(350)
    hand(False)
    wait_for(lambda: s.look() > 20, "a slide to the right", 4)
    d.page.wait_for_timeout(2500)
    steer(-1)
    try:
        h = wait_for(lambda: (lambda h: h if h.get("why") == "combo full" else None)(hud(d)), "the word at the ceiling", 9)
        shot(d, name)
    finally:
        steer(0)
        gas(False)
    print("FULL", name, h)
    assert h["combo"] == "x1.5" and h["sliding"], h


def test_the_action_bar_stays_off_the_arc_and_the_chat(race, driver):                                       # noqa: F811
    """A server message while a full chat stands beside the drift arc: above the chat's lines, and clear of the arc and the points."""
    import json
    sit(race, driver, LOT, "diplomat")
    driver.grab()
    wait_for(lambda: hud(driver).get("rect"), "the arc", 15)
    for i in range(9):
        race.run(f'tellraw {D} "{i} a line of chat that is as long as the game\'s own messages are, more or less"')
    text = "a message of the server"

    def drawn():
        race.run(f'title {D} actionbar "{text}"')
        time.sleep(0.6)
        h = json.loads(driver.g.js("() => window.__smpHud || 'null'")) or {}
        o = h.get("overlay")
        return o if o and o["text"] == text and o["chat"][0] < h["screen"][1] - 80 else None        # (the chat reaches up to its place)
    b = wait_for(drawn, "the action bar", 10)
    d = wait_for(lambda: (lambda h: h if h.get("rect") else None)(hud(driver)), "the arc is still there", 3)
    shot(driver, "action-bar-arc")
    print("ARC", b, d["rect"], d["top"])
    for name in ("rect", "top"):
        r, x = d[name], b["box"]
        assert x[2] <= r[0] or x[0] >= r[2] or x[3] <= r[1] or x[1] >= r[3], f"on the drift HUD ({name} {r}): {b}"
    assert b["dark"] == (x[0] < b["chat"][1] and x[3] > b["chat"][0]), f"on the lines only with its dark ground: {b}"


def test_the_lot_counts_a_slide_and_says_why(race, driver):                                                  # noqa: F811
    sit(race, driver, LOT, "diplomat")
    driver.grab()
    # never slid before: the first step stands where the points come (after the one-time hint), not over the hotbar as well
    wait_for(lambda: hud(driver).get("why") == "gas + turn + a tap of the handbrake", "the first step", 15)
    since = mark(race)
    seen = swing(driver, "points")
    assert "keep the gas down" in {h["why"] for h in seen}, {h["why"] for h in seen}
    sliding = [h for h in seen if h.get("sliding")]
    assert sliding, f"no slide on the HUD: {seen[-3:]}"
    points = [int(h["points"].replace(",", "")) for h in sliding if h["points"]]
    assert points == sorted(points) and points[-1] > 2500, points
    assert max(abs(h["angle"]) for h in sliding) > 20
    whys = {h["why"] for h in seen}
    assert "swing +0.5" in whys and any(h["combo"] == "x1.5" for h in sliding), whys
    assert any(w.endswith(" banked") for w in whys), whys
    # the lines at the top (12-28): the server's name until the first score with a line, that line from there on, one colour for both
    lines = yaml.safe_load((SMP / "smp/polish/src/main/resources/config.yml").read_text())["race"]["drift-points"]["lines"]
    steps = sorted((int(k), v) for k, v in lines.items())
    for h in sliding:
        n = int(h["points"].replace(",", ""))
        assert h["line"] == [v for k, v in steps if k <= n][-1], h
        assert h["colour"] == (0xC8A24A if n >= 100000 else 0x8FD19E), h
    after = [h for h in seen if not h.get("sliding") and h.get("points") and h["why"].endswith(" banked")]
    assert after and all(h["line"] == lines["0"] for h in after), f"the number stays under the start line: {after[:2]}"
    assert after[-1]["points"] == f"{round(events(race, since, 'drift-banked', D)[-1]['value']):,}", after[-1]
    assert not sliding[-1]["plain"], "this browser hands out drawn letters"
    assert sliding[-1]["letters"] <= 2 + len({h["line"] for h in seen}) + 1, f"a line is drawn once, the digits once: {sliding[-1]}"
    wait_for(lambda: not hud(driver).get("points"), "the number goes after its seconds", 8)
    banked = wait_for(lambda: events(race, since, "drift-banked", D), "the bank", 10)[-1]
    st = run_of(race, D)["drift"]
    assert st["total"] == banked["total"] > 0 and not st["done"]
    assert run_of(race, D)["bar"].split("· ")[-1] == f"{round(st['total']):,}", run_of(race, D)["bar"]


def test_circling_the_lot_says_swing_over(race, driver):                                                     # noqa: F811
    """One side held pays less and less there (race.drift-points.one-side): the word says what to do, the number never falls."""
    sit(race, driver, LOT, "diplomat")
    driver.grab()
    gas, steer, hand = keys(driver)
    seen, told = [], None
    gas(True)
    driver.page.wait_for_timeout(2300)
    steer(1)
    hand(True)
    driver.page.wait_for_timeout(350)
    hand(False)
    end = time.time() + 30
    while time.time() < end and (told is None or time.time() < told + 3):
        h = hud(driver)
        if h.get("sliding"):
            seen.append((time.time(), int((h["points"] or "0").replace(",", "")), h["why"]))
            if told is None and h["why"] == "swing over for more":
                told = time.time()
                shot(driver, "points-one-side")
    steer(0)
    gas(False)
    assert told, seen[-3:]
    first = next(t for t, n, _ in seen if n > 0)
    assert 7 < told - first < 13, told - first
    points = [n for _, n, _ in seen]
    assert points == sorted(points), points
    assert points[-1] > 25000, points[-1]


def test_the_combo_says_when_it_is_full(qol, race, driver):                                                  # noqa: F811
    with ceiling(qol, race, "the-lot", 1.5):
        sit(race, driver, LOT, "diplomat")
        driver.grab()
        fills_the_combo(driver, "points-full", *keys(driver))


@pytest.mark.parametrize("most", [5, 8])
def test_a_run_on_dockyard_ends_with_its_result(qol, race, driver, most):                                    # noqa: F811
    """With both ceilings; the second one starts a board of its own."""
    with ceiling(qol, race, "roads", most):
        a_run_on_dockyard(race, driver)


def a_run_on_dockyard(race, driver):                                                                         # noqa: F811
    assert "dockyard" in game(race)["tracks"], "the drift maps are on this server"
    sit(race, driver, "dockyard", "diplomat")
    driver.grab()
    since, csince = mark(race), client_now(driver)
    p = PadPursuit(race, D, driver, path(race, run_of(race, D)["copy"], track="dockyard")["points"], v=15.0, ahead=12.0, gain=2.0)
    flick, end = 0, time.time() + 120
    try:
        while time.time() < end and not events(race, since, "drift-run", D):
            r = run_of(race, D)
            if flick == 0 and r["along"] > 45:                     # the first corner with a tap of the handbrake
                flick = time.time()
                p.pad.button(0, 1.0)
            if flick and time.time() - flick > 0.3:
                p.pad.button(0, 0.0)
            p.step()
        run = wait_for(lambda: events(race, since, "drift-run", D), "the end of the run", 5)[-1]
        shot(driver, "points-finish")
    finally:
        p.stop()
    print("RUN", run, [(e["event"], e.get("value")) for e in events(race, since) if e["event"].startswith("drift-")])
    assert run["counts"] and run["points"] > 0 and run["pb"] and run["record"], run
    scr = menu_shown(race, driver, since, csince, "drift-result")
    r = run_of(race, D)
    assert r["along"] < 5 and r["speed"] < 0.5, f"back at the start: {r['along']} at {r['speed']}"
    assert r["drift"]["total"] == 0, "a new run"
    assert r["drift"]["result"][0].startswith(f"{round(run['points']):,}"), r["drift"]["result"]
    assert r["drift"]["result"][0].endswith("before -"), f"an empty board: {r['drift']['result']}"
    driver.page.wait_for_timeout(500)
    shot(driver, "points-result")
    click_menu(race, driver, scr, "again")
    driver.page.wait_for_timeout(700)
    side = run_of(race, D)["sidebar"]
    assert any(f"{round(run['points']):,}" in line for line in side), side
    shot(driver, "points-again")
    since, csince = mark(race), client_now(driver)
    act(race, D, "menu")
    menu_shown(race, driver, since, csince, "lobby")
    shot(driver, "points-lobby")
    close_dialog(driver)


def test_a_phone_has_room_for_it(qol, race):                                                                 # noqa: F811
    ctx = qol.browser.new_context(viewport={"width": 844, "height": 390}, device_scale_factor=2, is_mobile=True, has_touch=True)
    try:
        d = join(qol, race, ctx, R, RACE_PLAYERS[1][0])
        if d.g.js("() => !!document.getElementById('smp-voice-choice')"):
            x, y = d.g.js("() => { const b = document.querySelector('#smp-voice-choice [data-mode=vad]').getBoundingClientRect();"
                          " return [b.left + b.width / 2, b.top + b.height / 2]; }")
            d.page.touchscreen.tap(x, y)
        sit(race, d, LOT, "diplomat")
        d.page.wait_for_timeout(1500)
        h = wait_for(lambda: hud(d) if "handbrake" in hud(d).get("why", "") else None, "the first step, on a phone", 15)
        shot(d, "points-phone-first-step")
        scale = d.g.js("() => { const c = document.getElementById('game_frame'); return c ? c.getBoundingClientRect().width : innerWidth; }")
        gui = car(d)["hud"]["slots"]
        print("PHONE", h["rect"], h["top"], scale, gui)
        shot(d, "points-phone")
        with ceiling(qol, race, "the-lot", 1.5):
            sit(race, d, LOT, "diplomat")
            d.page.wait_for_timeout(1500)
            f = Finger(d.g)
            at = {s: d.g.js("(s) => { const r = document.querySelector(s).getBoundingClientRect(); return [r.left + r.width / 2, r.top + r.height / 2]; }", s)
                  for s in (".st-gas", ".st-handbrake")}
            f.start(2, 140, 280)
            fills_the_combo(d, "points-phone-full", lambda on: f.start(1, *at[".st-gas"]) if on else f.end(1),
                            lambda way: f.move(2, 140 + 80 * way, 280, steps=1, ms=0),
                            lambda on: f.start(3, *at[".st-handbrake"]) if on else f.end(3))
            f.end(2)
    finally:
        act(race, R, "lobby")
        ctx.close()
