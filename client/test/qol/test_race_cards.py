"""The race menu as picture cards (docs/DRIFT-PLAN.md § Race menu) in our own client: with the mouse, the keys, a controller and a
phone's thumb; a race that is forming says so on its card; an answer the server never offered does nothing. (The dialogs, for a client
without cards, are test_race.py's.)

    SMP_STACK=stack-drift SMP_GPU=1 SMP_SITE=<site> RACE_SHOTS=<folder> .venv/bin/python -m pytest -q -s qol/test_race_cards.py
"""
import json
from io import BytesIO

import pytest
from PIL import Image

from qol_fixtures import RACE_PLAYERS

from .test_drift import D, R, driver, join                                                                  # noqa: F401 (fixtures)
from .test_gamepad import LEFT, RB, RIGHT, STUB, A, Pad
from .test_race import act, events, game, mark, run_of, screen_now, shot, wait_for


TABS = ["race", "together", "trial", "drift", "practice"]
ALONE = {"trial", "drift", "practice"}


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


def bring(d, item, kind="items"):
    """The place of a car in the lower row (or of a card in the upper one), at rest and on the screen: more than fits is reached with the wheel, as by hand."""
    wide = d.page.viewport_size["width"]
    for _ in range(40):
        a = cards(d)[kind][item]
        d.page.wait_for_timeout(200)
        b = cards(d)[kind][item]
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
    assert list(c["tabs"]) == TABS, c["tabs"]
    assert set(e["tabs"]["drift"]) == {"dockyard", "cedar_pass", "old_town", "long_mile"}, "maps with a finish (Bayline is switched off: race.tracks-off)"
    assert set(e["tabs"]["together"][:-1]) == set(e["tabs"]["drift"]) and e["tabs"]["together"][-1] == "the_lot", "the same with others, and the practice map at the end"
    assert e["tabs"]["practice"] == ["the_lot", "proving"], "nothing ends there; the one to learn on comes first"
    assert "proving" not in e["tabs"]["trial"] + e["tabs"]["race"], e["tabs"]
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
        while cards(driver)["tab"] != "practice":
            pad.tap(RB)
        x, y = driver.gui_xy(*cards(driver)["cards"]["the_lot"][:2])
        pad.steer_to((x, y))
        pad.tap(A)
        assert cards(driver)["card"] == "the_lot", cards(driver)
        pad.tap(RIGHT)
        pad.tap(A)
        assert cards(driver)["card"] == "proving", "the d-pad goes to the next card"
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


def test_the_turn_your_phone_tip_is_not_on_the_menu(qol, race, driver):                                       # noqa: F811
    """The tip belongs to the world: it lay over the tabs of an upright phone for 15 s, and took the presses meant for them."""
    ctx = qol.browser.new_context(viewport={"width": 390, "height": 844}, device_scale_factor=2, is_mobile=True, has_touch=True)
    try:
        d = join(qol, race, ctx, R, RACE_PLAYERS[1][0])
        tip = lambda: d.g.js("() => { const t = document.getElementById('st-portrait'); return !!t && t.getClientRects().length > 0; }")  # noqa: E731
        if d.g.js("() => !!document.getElementById('smp-voice-choice')"):
            d.page.touchscreen.tap(*d.g.js("() => { const b = document.querySelector('#smp-voice-choice [data-mode=vad]').getBoundingClientRect();"
                                           " return [b.left + b.width / 2, b.top + b.height / 2]; }"))
        opened(race, d, R)
        d.g.js("() => { for (const k of Object.keys(localStorage)) if (k.endsWith('portrait')) localStorage.removeItem(k);"
               " const t = document.getElementById('st-portrait'); if (t) t.remove(); }")
        d.page.keyboard.press("Escape")
        wait_for(tip, "the tip, in the world", 10)
        _, c = opened(race, d, R)
        assert c["tab"] == "race", c["tab"]
        d.page.touchscreen.tap(*d.gui_xy(*c["tabs"]["together"]))
        d.page.wait_for_timeout(700)
        assert cards(d)["tab"] == "together", "a press on the tab opens it"
        assert not tip(), "nothing lies over the tabs"
        d.page.keyboard.press("Escape")
        wait_for(tip, "back in the world it is there again, for the rest of its time", 5)
    finally:
        act(race, R, "lobby")
        ctx.close()


def visible(d, at):
    """The middle of a thing is on the screen, not under its edge."""
    w, h = cards(d)["size"]
    return 4 <= at[0] <= w - 4 and 2 <= at[1] <= h - 2


def reach_all(d, tap, along):
    """Every tab, and on it every card and every car, is brought to where it can be pressed by {along} (a wheel or a thumb), pressed by {tap},
    and is the chosen one then; so is the button. No line of text is cut and the tab says whether one is alone."""
    for tab in TABS:
        at = cards(d)["tabs"][tab]
        assert visible(d, at), f"the tab {tab} is on the screen: {at} of {cards(d)['size']}"
        tap(at)
        c = wait_for(lambda: (lambda c: c if c["tab"] == tab else None)(cards(d)), f"one press opens the tab {tab}", 5)
        assert c["cut"] == "", (tab, c["cut"])
        assert c["others"] == (tab not in ALONE) and ("solo" in c["note"]) == (tab in ALONE), c["note"]
        for kind, chosen in (("cards", "card"), ("items", "item")):
            for name in list(cards(d)[kind]):
                along(kind, name)
                tap(cards(d)[kind][name])
                c = wait_for(lambda: (lambda c: c if c[chosen] == name else None)(cards(d)), f"one press picks {name} on {tab}", 5)
                assert c["cut"] == "", (tab, name, c["cut"])
                assert not c["button"] or visible(d, c["go"]), (tab, name, c["go"], c["size"])
                if kind == "cards" and c["button"] and tab in ALONE:
                    assert "solo" in c["button"].lower(), c["button"]


def settle(d, kind, name):
    was = None
    for _ in range(20):
        at = cards(d)[kind].get(name)
        if at is not None and at == was:
            return at
        was = at
        d.page.wait_for_timeout(120)
    raise AssertionError(f"{name} never comes to rest: {was}")


def test_everything_is_reached_with_the_mouse(race, driver):                                                 # noqa: F811
    opened(race, driver)
    w = driver.page.viewport_size["width"]

    def along(kind, name):
        for _ in range(40):
            at = settle(driver, kind, name)
            x, y = driver.gui_xy(*at[:2])
            if 60 < x < w - 60:
                return
            driver.page.mouse.move(w / 2, y)
            driver.page.mouse.wheel(0, 120 if x > w / 2 else -120)
        raise AssertionError(f"{name} never came onto the screen: {at}")

    reach_all(driver, lambda at: press(driver, at), along)
    driver.page.keyboard.press("Escape")


def test_the_light_has_the_groups_colour(race, driver):                                                      # noqa: F811
    """What the mouse is on, chosen or not, a map or a car: gold with others, green solo."""
    opened(race, driver)

    def frame(at, half):
        """The colour of the thing's frame, at its left edge, while the mouse is on it."""
        x, y = driver.gui_xy(*at[:2])
        driver.page.mouse.move(x, y)
        driver.page.wait_for_timeout(300)
        c = Image.open(BytesIO(driver.page.screenshot())).convert("RGB")
        left, step = driver.gui_xy(at[0] - half, at[1])[0], driver.gui_xy(1, 0)[0] - driver.gui_xy(0, 0)[0]
        return c.getpixel((round(left - step / 2), round(y)))
    for tab, gold in (("together", True), ("drift", False)):
        press(driver, cards(driver)["tabs"][tab])
        driver.page.wait_for_timeout(500)
        c = cards(driver)
        seen = {}
        for kind, chosen, half in (("cards", "card", c["cardW"] // 2), ("items", "item", 56)):
            for name, at in c[kind].items():
                if 60 < driver.gui_xy(*at[:2])[0] < driver.page.viewport_size["width"] - 60:
                    seen[name] = (*frame(at, half), name == c[chosen])
        shot(driver, f"cards-light-{tab}")
        print("LIGHT", tab, seen)
        assert {v[3] for v in seen.values()} == {True, False}, "chosen ones and others"
        for name, (r, g, b, _) in seen.items():
            assert (r > g > b if gold else g > r and g > b), f"{name} under {tab}: {(r, g, b)}"
    driver.page.keyboard.press("Escape")


def test_an_arrow_says_the_row_goes_on_and_takes_you_there(race, driver):                                    # noqa: F811
    _, c = opened(race, driver)
    press(driver, c["tabs"]["race"])
    c = cards(driver)
    assert c["more"] == ">", f"the tracks don't all fit, and the row starts on the left: {c['more']}"
    before = c["cards"]["quick"]
    press(driver, (c["size"][0] - 8, before[1]))                   # the arrow at the right edge
    driver.page.wait_for_timeout(600)
    c = cards(driver)
    assert c["cards"]["quick"][0] < before[0] - 100 and "<" in c["more"], (before, c["cards"]["quick"], c["more"])
    assert c["card"] == "quick", "it only moves the row"
    driver.page.keyboard.press("Escape")


@pytest.mark.parametrize("size", [(844, 390), (390, 844)], ids=["sideways", "upright"])
def test_everything_is_reached_with_a_thumb(qol, race, driver, size):                                        # noqa: F811
    ctx = qol.browser.new_context(viewport={"width": size[0], "height": size[1]}, device_scale_factor=2, is_mobile=True, has_touch=True)
    try:
        d = join(qol, race, ctx, R, RACE_PLAYERS[1][0])
        if d.g.js("() => !!document.getElementById('smp-voice-choice')"):
            x, y = d.g.js("() => { const b = document.querySelector('#smp-voice-choice [data-mode=vad]').getBoundingClientRect();"
                          " return [b.left + b.width / 2, b.top + b.height / 2]; }")
            d.page.touchscreen.tap(x, y)
        opened(race, d, R)
        cdp = d.page.context.new_cdp_session(d.page)

        def tap(at):
            d.page.touchscreen.tap(*d.gui_xy(*at[:2]))
            d.page.wait_for_timeout(450)

        def drag(y, x0, x1):
            cdp.send("Input.dispatchTouchEvent", {"type": "touchStart", "touchPoints": [{"x": x0, "y": y}]})
            for i in range(1, 9):
                cdp.send("Input.dispatchTouchEvent", {"type": "touchMove", "touchPoints": [{"x": x0 + (x1 - x0) * i / 8, "y": y}]})
                d.page.wait_for_timeout(16)
            cdp.send("Input.dispatchTouchEvent", {"type": "touchEnd", "touchPoints": []})

        def along(kind, name):
            for _ in range(40):
                at = settle(d, kind, name)
                x, y = d.gui_xy(*at[:2])
                if 30 < x < size[0] - 30:
                    return
                drag(y, size[0] * (0.7 if x > size[0] / 2 else 0.3), size[0] * (0.4 if x > size[0] / 2 else 0.6))
            raise AssertionError(f"{name} never came onto the screen: {at}")

        reach_all(d, tap, along)
        assert not cards(d)["lit"], f"no light stays where a finger was: {cards(d)['lit']}"
    finally:
        act(race, R, "lobby")
        ctx.close()


def test_everything_is_reached_with_a_controller(race, driver):                                              # noqa: F811
    """The shoulder button goes through all tabs; the d-pad through all cards of each and through the cars."""
    _, c = opened(race, driver)
    driver.g.js(STUB)
    pad = Pad(driver)
    try:
        pad.tap(RB)                                                # (the first press brings the cursor)
        seen = set()
        for _ in TABS:
            c = cards(driver)
            assert c["cut"] == "", c["cut"]
            seen.add(c["tab"])
            for kind, chosen in (("cards", "card"), ("items", "item")):
                c = cards(driver)
                names = list(c[kind])
                if not names:
                    continue
                settle(driver, kind, c[chosen])
                pad.steer_to(driver.gui_xy(*cards(driver)[kind][c[chosen]][:2]))
                got = {c[chosen]}
                for way in (RIGHT, LEFT):
                    for _ in range(2 * len(names) + 2):                # (the row's end brings the next ones, the press after that goes there)
                        pad.tap(way)
                        pad.tap(A)
                        assert cards(driver), f"left and right never press the button below: {c['tab']}, {kind}"
                        got.add(cards(driver)[chosen])
                assert got == set(names), (c["tab"], kind, set(names) - got)
            pad.tap(RB)
        assert seen == set(TABS), seen
    finally:
        pad.neutral()
        pad.connected(False)
        driver.page.keyboard.press("Escape")
