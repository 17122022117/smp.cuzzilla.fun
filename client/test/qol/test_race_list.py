"""The race menu as a list of buttons (a client without the picture cards, race.menus.cards off) is longer than the screen since the
drift maps opened: every button in it can be reached and pressed, with a thumb on a phone and with a controller. (Mouse: test_race.py.
The cards: test_race_cards.py.)

    SMP_STACK=stack-list SMP_GPU=1 SMP_SITE=<site> RACE_SHOTS=<folder> .venv/bin/python -m pytest -q -s qol/test_race_list.py
"""
import pytest

from fingers import Finger
from qol_fixtures import RACE_PLAYERS

from .test_drift import D, R, driver, join                                                                  # noqa: F401 (a fixture)
from .test_gamepad import STUB, A, Pad
from .test_race import (DIALOG_FOOTER, DIALOG_HEADER, act, bring_button, client_now, close_dialog, dialog_button, events, game, mark,
                        menu_shown, shot, wait_for)


@pytest.fixture(scope="module")
def race(qol):
    con = qol.stack.start_race()                                   # (qol_fixtures: the list, not the cards)
    wait_for(lambda: game(con)["built"], "every track built", 900)
    yield con


def lobby(race, d):
    since, csince = mark(race), client_now(d)
    act(race, d.name, "menu")
    scr = menu_shown(race, d, since, csince, "lobby")
    d.page.wait_for_timeout(500)
    return scr


def every_map_opens(race, d, scroll, press, name):
    """Each map of the list, from the top of a newly opened list every time: pressed for real, heard by the server."""
    scr = lobby(race, d)
    maps = [b for b in scr["buttons"] if b.startswith(("track:", "drift:"))]
    built = {i for i, t in game(race)["tracks"].items() if t.get("ready", True)}
    print("LIST", name, d.gui(), scr["buttons"], sorted(built))
    assert {b.split(":")[1] for b in maps} | {"proving"} >= built - {"proving_ground", "proving"}, (maps, built)
    if d.gui()[3] < 400:                                           # (a phone held upright shows all of it at once)
        assert any(not dialog_button(d, scr, b)[1] for b in maps), "longer than this screen, or this test says nothing"
    for n, b in enumerate(maps):
        if n:
            scr = lobby(race, d)
        since = mark(race)
        xy = bring_button(d, scr, b, scroll)
        if b == maps[-1]:
            shot(d, f"list-{name}")
        press(xy)
        got = wait_for(lambda: events(race, since, "choose", d.name), f"{name}: a press on {b}", 10)[0]
        assert (got["kind"], got["button"]) == ("lobby", b), got
        d.page.wait_for_timeout(600)
        close_dialog(d)


@pytest.mark.parametrize("w,h", [(844, 390), (390, 844)])
def test_with_a_thumb_on_a_phone(qol, race, w, h):
    ctx = qol.browser.new_context(viewport={"width": w, "height": h}, device_scale_factor=2, is_mobile=True, has_touch=True)
    try:
        d = join(qol, race, ctx, R, RACE_PLAYERS[1][0])
        f = Finger(d.g)
        if d.g.js("() => !!document.getElementById('smp-voice-choice')"):
            f.tap(*d.g.js("() => { const b = document.querySelector('#smp-voice-choice [data-mode=vad]').getBoundingClientRect();"
                          " return [b.left + b.width / 2, b.top + b.height / 2]; }"))

        def swipe(down):
            _, _, gw, gh = d.gui()
            low, high = gh - DIALOG_FOOTER - 8, DIALOG_HEADER + 8
            reach = min(low - high, 60)
            a, b = (low, low - reach) if down else (high, high + reach)
            f.start(0, *d.gui_xy(gw / 2, a))
            f.move(0, *d.gui_xy(gw / 2, b))
            d.page.wait_for_timeout(120)                           # held still before it lifts: no fling past the button
            f.end(0)
        every_map_opens(race, d, swipe, lambda xy: f.tap(*xy), f"phone-{w}x{h}")
    finally:
        ctx.close()


def test_with_a_controller(race, driver):                                                                    # noqa: F811
    driver.g.js(STUB)
    pad = Pad(driver)

    def awake():
        """The stick wakes the cursor."""
        for _ in range(10):
            if pad.cursor():
                return
            pad.axes(lx=0.6)
            driver.page.wait_for_timeout(150)
            pad.axes()
            driver.page.wait_for_timeout(100)
        raise AssertionError("the controller's cursor never showed")

    def stick(down):
        awake()
        pad.steer_to(driver.gui_xy(driver.gui()[2] / 2, driver.gui()[3] / 2))
        pad.axes(ry=1.0 if down else -1.0)                         # (a light, short push is less than one click of the wheel)
        driver.page.wait_for_timeout(180)
        pad.axes()

    def press(xy):
        awake()
        pad.steer_to(xy)
        pad.tap(A)
    try:
        every_map_opens(race, driver, stick, press, "controller")
    finally:
        pad.neutral()
        pad.connected(False)
