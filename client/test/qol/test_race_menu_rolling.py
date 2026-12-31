"""The race menu's item at the wheel of a car in manual (docs/GEARBOX-PLAN.md § Controls): standing it opens the menu; rolling, the
same right-click shifts down, says so once and names the way that works; R leads to the race menu from there; in automatic it opens
the menu at any speed. (Before 12-30 the rolling click was swallowed without a word: it looked like a broken menu.)

    SMP_STACK=stack-dt1 SMP_GPU=1 SMP_SITE=<site> RACE_SHOTS=<folder> .venv/bin/python -m pytest -q -s qol/test_race_menu_rolling.py
"""
import pytest

from fingers import Finger
from qol_fixtures import RACE_PLAYERS

from .test_drift import D, R, by_the_racing_page, driver, join, race                                                       # noqa: F401 (fixtures)
from .test_race import (MENU_KEY, RESTART_KEY, TRACK, act, car_state, click_menu, client_now, close_dialog, driving_real, events, level,
                        mark, menu_shown, run_of, shot, wait_for)

HINT = "hint-race-menu-rolling"


def said(race, since, who):                                                                                  # noqa: F811
    return [m["key"] for m in race.logs("SMPMSG", since) if m["to"] == who and m["key"].startswith(HINT)]


def downs(d):
    return car_state(d)["input"]["downs"]


def speed(d):
    return car_state(d)["own"]["speed"]


def seat(race, d, track):                                                                                    # noqa: F811
    act(race, d.name, "trial", track)
    driving_real(race, d.name)
    wait_for(lambda: car_state(d).get("own"), "the car on the client", 15)


def roll(d):
    """Gas until it rolls well past walking pace; the caller lets go."""
    d.page.keyboard.down("w")
    wait_for(lambda: speed(d) > 4, "rolling", 25)


def click(race, d, key=MENU_KEY):                                                                            # noqa: F811
    d.grab()
    d.page.keyboard.press(key)
    d.page.wait_for_timeout(300)
    since, csince, before = mark(race), client_now(d), downs(d)
    d.use()
    return since, csince, before


def opens(race, d):                                                                                          # noqa: F811
    since, csince, before = click(race, d)
    wait_for(lambda: events(race, since, "menu", d.name), "the race menu", 8)
    menu_shown(race, d, since, csince, "lobby")
    assert not said(race, since, d.name), "nothing to explain"
    close_dialog(d)
    return before


def shifts(race, d, key=MENU_KEY):                                                                           # noqa: F811
    """The click is a shift down and nothing else; what was said."""
    since, _c, before = click(race, d, key)
    wait_for(lambda: downs(d) == before + 1, "one shift down", 5)
    d.page.wait_for_timeout(1200)
    assert not events(race, since, "menu", d.name) and not events(race, since, "restart-item", d.name)
    return said(race, since, d.name)


def by_hand(race, d, on):                                                                                    # noqa: F811
    """The gearbox by the car menu's own button."""
    if car_state(d)["input"]["manual"] != on:
        since, csince = mark(race), client_now(d)
        d.page.keyboard.press("r")
        click_menu(race, d, menu_shown(race, d, since, csince, "car-trial"), "gearbox")
        wait_for(lambda: car_state(d)["input"]["manual"] is on, f"manual: {on}", 8)
        close_dialog(d)


@pytest.fixture
def at_wheel(race, driver):                                                                                  # noqa: F811
    race.test("hints", D)
    driver.close_any_screen()
    close_dialog(driver)
    yield driver
    driver.page.keyboard.up("w")
    close_dialog(driver)
    if run_of(race, D):
        act(race, D, "lobby")


def test_the_drag_strip_standing_opens_rolling_shifts_and_says_it_once(race, at_wheel):                      # noqa: F811
    d = at_wheel
    seat(race, d, "proving")
    level(d)
    d.grab()
    before = opens(race, d)
    assert downs(d) == before, "standing, the click is no shift"
    d.grab()
    roll(d)
    since = mark(race)
    assert shifts(race, d) == [HINT]
    shot(d, "menu-rolling-hint")
    assert shifts(race, d) == [], "said once"
    csince = client_now(d)
    d.page.keyboard.press("r")                                    # where the line sends them, still rolling
    car = menu_shown(race, d, since, csince, "car-proving")
    shot(d, "menu-rolling-r")
    assert "other_track" in car["buttons"] and "lobby" in car["buttons"], car
    since, csince = mark(race), client_now(d)
    click_menu(race, d, car, "other_track")
    menu_shown(race, d, since, csince, "lobby")


def test_a_time_trial_by_hand_shifts_and_in_automatic_opens_at_any_speed(race, at_wheel):                    # noqa: F811
    d = at_wheel
    seat(race, d, TRACK)
    level(d)
    by_hand(race, d, False)
    d.grab()
    roll(d)
    before = opens(race, d)
    assert downs(d) == before, "in automatic a click never shifts"
    d.page.keyboard.up("w")
    act(race, D, "restart", "standing")
    try:
        by_hand(race, d, True)
        d.grab()
        roll(d)
        assert shifts(race, d) == [HINT]
        assert shifts(race, d, RESTART_KEY) == [], "the restart item too: a shift, said once"
        since, csince = mark(race), client_now(d)
        d.page.keyboard.press("r")
        car = menu_shown(race, d, since, csince, "car-trial")
        assert car["buttons"][0] == "restart_flying" and "other_track" in car["buttons"], car
        close_dialog(d)
        d.page.keyboard.up("w")
    finally:
        d.page.keyboard.up("w")
        close_dialog(d)
        by_hand(race, d, False)


def button(d, name):
    """Taps one of the page's own buttons."""
    d.page.touchscreen.tap(*d.g.js("s => { const b = document.querySelector(s).getBoundingClientRect(); return [b.left + b.width / 2, b.top + b.height / 2]; }", name))


@pytest.mark.parametrize("taps", ["look only", "use"])
def test_a_phone_at_the_wheel_by_hand(qol, race, taps):                                                      # noqa: F811
    """As it comes, a tap on the picture only looks and the car menu's button leads to the race menu. With the setting "Screen taps" on use
    (Controls) a tap opens the menu standing; rolling it does nothing (a phone shifts with its own buttons) and says why, once."""
    ctx = qol.browser.new_context(viewport={"width": 844, "height": 390}, device_scale_factor=2, is_mobile=True, has_touch=True)
    if taps == "use":
        ctx.add_init_script("try { localStorage.setItem('smp.touch.taps', '1'); } catch (e) {}")
    try:
        d = join(qol, race, ctx, R, RACE_PLAYERS[1][0])
        by_the_racing_page(qol, race, d)
        if d.g.js("() => !!document.getElementById('smp-voice-choice')"):
            x, y = d.g.js("() => { const b = document.querySelector('#smp-voice-choice [data-mode=vad]').getBoundingClientRect();"
                          " return [b.left + b.width / 2, b.top + b.height / 2]; }")
            d.page.touchscreen.tap(x, y)
        race.test("hints", R)
        seat(race, d, "proving")
        d.page.wait_for_timeout(1000)
        since, csince, before = mark(race), client_now(d), downs(d)
        d.page.touchscreen.tap(500, 150)
        if taps == "look only":
            d.page.wait_for_timeout(2000)
            assert not events(race, since, "menu", R) and not said(race, since, R) and downs(d) == before
        else:
            wait_for(lambda: events(race, since, "menu", R), "a tap opens the race menu, standing", 8)
            menu_shown(race, d, since, csince, "lobby")
            assert downs(d) == before and not said(race, since, R)
            act(race, R, "lobby")
            close_dialog(d)
            seat(race, d, "proving")
        f = Finger(d.g)                                           # (a key would make it a keyboard player's: the words follow the hand)
        gas = d.g.js("() => { const b = document.querySelector('.st-gas').getBoundingClientRect(); return [b.left + b.width / 2, b.top + b.height / 2]; }")
        if taps == "use":
            # a key of this test closed the menu, and the page tells what is played with after 3 s of it, every 5 s at most
            f.tap(*gas)
            d.page.wait_for_timeout(9000)
            assert d.g.js("() => window.__smpInputUsed()") == "touch"
        f.start(1, *gas)
        try:
            wait_for(lambda: speed(d) > 4, "rolling", 25)
            since, csince, before = mark(race), client_now(d), downs(d)
            f.tap(500, 150)
            if taps == "look only":
                d.page.wait_for_timeout(1500)
                assert not said(race, since, R)
            else:
                wait_for(lambda: said(race, since, R), "why not", 5)
                shot(d, "menu-rolling-phone")
                assert said(race, since, R) == [HINT + "-touch"]
            assert not events(race, since, "menu", R) and downs(d) == before, "a tap never shifts"
            f.end(1)
            button(d, ".st-carmenu")
            assert "other_track" in menu_shown(race, d, since, csince, "car-proving")["buttons"]
            shot(d, "menu-rolling-phone-r-" + taps.split()[0])
        finally:
            if 1 in f.down:
                f.end(1)
    finally:
        if run_of(race, R):
            act(race, R, "lobby")
        ctx.close()
