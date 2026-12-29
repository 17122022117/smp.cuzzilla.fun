"""The race menu as picture cards (docs/DRIFT-PLAN.md § Race menu) in our own client: with the mouse, the keys, a controller and a
phone's thumb; a race that is forming says so on its card; an answer the server never offered does nothing. (The dialogs, for a client
without cards, are test_race.py's.)

    SMP_STACK=stack-drift SMP_GPU=1 SMP_SITE=<site> RACE_SHOTS=<folder> .venv/bin/python -m pytest -q -s qol/test_race_cards.py
"""
import json

import pytest

from qol_fixtures import RACE_PLAYERS

from .test_drift import D, R, driver, join                                                                  # noqa: F401 (fixtures)
from .test_gamepad import RB, RIGHT, STUB, A, Pad
from .test_race import act, events, game, mark, run_of, screen_now, shot, wait_for


@pytest.fixture(scope="module")
def race(qol):
    if getattr(qol.stack, "race", None) is not None:
        pytest.skip("this stack's racing server already runs with the dialogs")
    qol.stack.race_config({"drift-trial": True, "menus": {"cards": True}})
    con = qol.stack.start_race()
    wait_for(lambda: game(con)["built"], "every track built", 900)
    yield con


def cards(d):
    raw = d.g.js("() => window.__smpCar")
    return (json.loads(raw).get("cards") if raw else None) or None


def opened(race, d, who=D):
    act(race, who, "lobby")
    since = mark(race)
    act(race, who, "menu")
    e = wait_for(lambda: events(race, since, "cards", who), "the server's cards", 10)[-1]
    c = wait_for(lambda: (lambda c: c if c and c["seq"] == e["seq"] else None)(cards(d)), "the cards on the screen", 10)
    return e, c


def press(d, at):
    x, y = d.gui_xy(*at[:2])
    d.page.mouse.move(x, y)
    d.page.wait_for_timeout(120)
    d.page.mouse.click(x, y)
    d.page.wait_for_timeout(450)                                   # (the row slides to its place)


def bring(d, item):
    """The item's place in the lower row, at rest and on the screen: more cars than fit are reached with the wheel, as by hand."""
    wide = d.page.viewport_size["width"]
    for _ in range(40):
        a = cards(d)["items"][item]
        d.page.wait_for_timeout(200)
        b = cards(d)["items"][item]
        x, y = d.gui_xy(*b[:2])
        print("ITEM", item, a, b, round(x), "of", wide)
        if a[0] != b[0]:
            continue
        if 60 < x < wide - 60:
            return b
        d.page.mouse.move(wide / 2, y)
        d.page.mouse.wheel(0, 120 if x > wide / 2 else -120)
    raise AssertionError(f"{item} never came onto the screen: {cards(d)}")


def driving(race, who, track, car):
    r = wait_for(lambda: (lambda r: r if r and r["track"] == track else None)(run_of(race, who)), f"a run on {track}", 15)
    assert r["car"] == car, r
    return r


def test_the_mouse_picks_a_mode_a_map_and_a_car(race, driver):                                               # noqa: F811
    e, c = opened(race, driver)
    assert set(c["tabs"]) == {"race", "trial", "drift"}, c["tabs"]
    assert set(e["tabs"]["drift"]) == {"the_lot", "dockyard", "cedar_pass", "old_town"}, e["tabs"]
    assert e["tabs"]["drift"][0] == "the_lot", "the one to learn on comes first"
    assert e["items"]["car:diplomat"] == "road" and e["items"]["car:cagouille"] == "one-make only", "a car in no class race says so"
    assert not [i for i, line in e["items"].items() if "null" in line], e["items"]
    driver.page.wait_for_timeout(2500)                             # (the pictures come one after the other)
    shot(driver, "cards-first")
    press(driver, c["tabs"]["race"])
    shot(driver, "cards-race")
    assert cards(driver)["tab"] == "race"
    press(driver, c["tabs"]["drift"])
    driver.page.wait_for_timeout(1500)
    press(driver, cards(driver)["cards"]["dockyard"])
    c = cards(driver)
    assert (c["tab"], c["card"]) == ("drift", "dockyard"), c
    press(driver, bring(driver, "car:quad"))
    c = cards(driver)
    assert c["item"] == "car:quad", c
    shot(driver, "cards-drift")
    press(driver, c["go"])
    driving(race, D, "dockyard", "quad")
    wait_for(lambda: screen_now(driver) == "-", "the menu is gone", 5)
    # and the next time it starts there: the same map and car, one press
    e, c = opened(race, driver)
    assert (c["tab"], c["card"]) == ("drift", "again"), c
    press(driver, c["go"])
    driving(race, D, "dockyard", "quad")


def test_the_keys(race, driver):                                                                             # noqa: F811
    _, c = opened(race, driver)
    while cards(driver)["tab"] != "trial":
        driver.page.keyboard.press("Tab")
        driver.page.wait_for_timeout(250)
    names = list(cards(driver)["cards"])
    assert cards(driver)["card"] == "foundry", "no time trial yet: it starts on race.first-track, wherever that is in the row"
    driver.page.keyboard.press("ArrowRight")
    driver.page.wait_for_timeout(400)
    assert cards(driver)["card"] == names[names.index("foundry") + 1], cards(driver)
    before = cards(driver)["item"]
    driver.page.keyboard.press("ArrowDown")
    driver.page.wait_for_timeout(400)
    c = cards(driver)
    assert c["item"] != before, c
    driver.page.keyboard.press("Enter")
    driving(race, D, c["card"], c["item"].split(":")[1])


def test_a_controller(race, driver):                                                                         # noqa: F811
    _, c = opened(race, driver)
    driver.g.js(STUB)
    pad = Pad(driver)
    try:
        order = list(c["tabs"])
        pad.tap(RB)
        pad.tap(RB)
        now = cards(driver)
        assert now["tab"] == order[(order.index(c["tab"]) + 2) % len(order)] or now["tab"] == order[(order.index(c["tab"]) + 1) % len(order)], now
        while cards(driver)["tab"] != "drift":
            pad.tap(RB)
        x, y = driver.gui_xy(*cards(driver)["cards"]["the_lot"][:2])
        pad.steer_to((x, y))
        pad.tap(A)
        assert cards(driver)["card"] == "the_lot", cards(driver)
        pad.tap(RIGHT)
        pad.tap(A)
        assert cards(driver)["card"] != "the_lot", "the d-pad goes to the next card"
        chosen = cards(driver)
        pad.steer_to(driver.gui_xy(*chosen["go"]))
        shot(driver, "cards-pad")
        pad.tap(A)
        driving(race, D, chosen["card"], chosen["item"].split(":")[1])
    finally:
        pad.neutral()
        pad.connected(False)


def test_what_was_not_offered_is_refused(race, driver):                                                      # noqa: F811
    e, _ = opened(race, driver)

    def answer(seq, what):
        raw = bytes([22, 1]) + int(seq).to_bytes(4, "big") + len(what).to_bytes(2, "big") + what.encode()
        return race.test("state", "qol-raw", D, raw.hex())
    since = mark(race)
    for seq, what in ((e["seq"] + 1, "drift|dockyard|car:quad"), (e["seq"], "drift|nowhere|car:quad"), (e["seq"], "drift|dockyard|car:tank"),
                      (e["seq"], "drift|dockyard"), (e["seq"], "")):
        assert answer(seq, what)["thrown"] == "", what
    driver.page.wait_for_timeout(1000)
    assert run_of(race, D) is None and not events(race, since, "choose", D), "none of these does anything"
    answer(e["seq"], "drift|dockyard|car:quad")
    driving(race, D, "dockyard", "quad")
    act(race, D, "lobby")
    driver.page.keyboard.press("Escape")


def test_a_phone_and_a_race_that_waits(qol, race, driver):                                                   # noqa: F811
    ctx = qol.browser.new_context(viewport={"width": 844, "height": 390}, device_scale_factor=2, is_mobile=True, has_touch=True)
    try:
        d = join(qol, race, ctx, R, RACE_PLAYERS[1][0])
        if d.g.js("() => !!document.getElementById('smp-voice-choice')"):
            x, y = d.g.js("() => { const b = document.querySelector('#smp-voice-choice [data-mode=vad]').getBoundingClientRect();"
                          " return [b.left + b.width / 2, b.top + b.height / 2]; }")
            d.page.touchscreen.tap(x, y)
        _, c = opened(race, driver)
        press(driver, c["tabs"]["race"])
        press(driver, cards(driver)["cards"]["foundry"])
        press(driver, cards(driver)["go"])
        wait_for(lambda: (run_of(race, D) or {}).get("track") == "foundry", "a race forms on Foundry", 15)
        _, c = opened(race, d, R)
        assert (c["tab"], c["card"]) == ("race", "quick"), f"a race that waits comes first: {c}"
        d.page.wait_for_timeout(2500)
        shot(d, "cards-phone")
        w, h = c["size"]
        # a flick moves the row and picks nothing
        x0, y0 = d.gui_xy(w * 0.8, c["cards"]["quick"][1])
        x1, _ = d.gui_xy(w * 0.3, 0)
        cdp = d.page.context.new_cdp_session(d.page)
        cdp.send("Input.dispatchTouchEvent", {"type": "touchStart", "touchPoints": [{"x": x0, "y": y0}]})
        for i in range(1, 9):
            cdp.send("Input.dispatchTouchEvent", {"type": "touchMove", "touchPoints": [{"x": x0 + (x1 - x0) * i / 8, "y": y0}]})
            d.page.wait_for_timeout(16)
        cdp.send("Input.dispatchTouchEvent", {"type": "touchEnd", "touchPoints": []})
        d.page.wait_for_timeout(900)
        after = cards(d)
        assert after["card"] == "quick" and after["cards"]["quick"][0] < c["cards"]["quick"][0] - 40, (c["cards"], after["cards"])
        shot(d, "cards-phone-flicked")
        d.page.touchscreen.tap(*d.gui_xy(*c["go"]))
        r = wait_for(lambda: run_of(race, R), "in the race", 15)
        assert r["track"] == "foundry" and r["mode"] == "RACE", r
    finally:
        act(race, R, "lobby")
        act(race, D, "lobby")
        ctx.close()
