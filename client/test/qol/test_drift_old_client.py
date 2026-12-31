"""A page that was open before the update (the client from before the run's time and drift together) on the new server: the drift points'
message is longer, the menu's cards are other ones, a drift car carries one more byte. It plays on until it is loaded again: the menu is
the list of buttons, the points are shown, the end of the time is said, nothing breaks.

    SMP_STACK=stack-old SMP_GPU=1 SMP_SITE=<the site that is live now> RACE_SHOTS=<folder> .venv/bin/python -m pytest -q -s qol/test_drift_old_client.py
"""
import pytest

from .test_drift import D, LOT, car, driver, keys                                                                  # noqa: F401 (fixtures)
from .test_drift_points import hud, swing
from .test_drift_time import limit
from .test_drift_together import race                                                                         # noqa: F401 (the cards are on)
from .test_race import (act, click_menu, client_now, close_dialog, driving_real, events, mark, menu_shown, run_of, shot, wait_for)

ERRORS = ("qol message:", "Malformed", "EOFException", "RuntimeError", "unreachable", "crash")


def clean(d, since):
    bad = [line for line in d.g.console[since:] if any(w in line for w in ERRORS)]
    assert not bad, bad[:5]


def into_a_car(race, d, track="dockyard"):                                                                                     # noqa: F811
    """From its own menu: no cards (it doesn't know these), the buttons."""
    close_dialog(d)
    since, csince = mark(race), client_now(d)
    act(race, D, "menu")
    scr = menu_shown(race, d, since, csince, "lobby")
    assert "drift:" + track in scr["buttons"], scr
    d.page.wait_for_timeout(500)
    shot(d, "old-menu")
    since, csince = mark(race), client_now(d)
    click_menu(race, d, scr, "drift:" + track)
    kind = wait_for(lambda: events(race, since, "screen", D), "the cars", 10)[-1]["kind"]
    scr = menu_shown(race, d, since, csince, kind)
    d.page.wait_for_timeout(500)
    click_menu(race, d, scr, "car:diplomat")
    driving_real(race, D)
    wait_for(lambda: car(d).get("driving"), "the old client drives", 30)
    h = wait_for(lambda: hud(d), "the drift HUD", 15)
    if "left" in h:
        pytest.skip("SMP_SITE is a client that knows the time: this test wants the one from before")


def test_the_points_are_shown_and_nothing_breaks(race, driver):                                               # noqa: F811
    lines = len(driver.g.console)
    into_a_car(race, driver, LOT)                                 # (wide open: on the dockyard's road this swing met the wall)
    driver.grab()
    since = mark(race)
    seen = swing(driver, "old-points")
    sliding = [int(h["points"].replace(",", "")) for h in seen if h.get("sliding") and h.get("points")]
    assert sliding == sorted(sliding) and sliding[-1] > 1000, sliding
    banked = wait_for(lambda: events(race, since, "drift-banked", D), "the slide is banked", 10)[-1]
    assert wait_for(lambda: hud(driver).get("total") == run_of(race, D)["drift"]["total"] > 0, "the total on its screen", 5), banked
    clean(driver, lines)


def test_the_end_of_the_time_is_said_and_it_drives_on(qol, race, driver):                                     # noqa: F811
    lines = len(driver.g.console)
    with limit(qol, race, 0.001, 8):
        into_a_car(race, driver)
        driver.grab()
        gas, steer, _ = keys(driver)
        since, csince = mark(race), client_now(driver)
        gas(True)
        driver.page.wait_for_timeout(1200)
        gas(False)
        wait_for(lambda: events(race, since, "drift-late", D), "out of time", 40)
        driver.page.wait_for_timeout(500)
        shot(driver, "old-time-out")
        scr = menu_shown(race, driver, since, csince, "drift-result")
        shot(driver, "old-time-out-menu")
        click_menu(race, driver, scr, "again")
        driver.page.wait_for_timeout(700)
        assert not run_of(race, D)["drift"]["late"] and car(driver).get("driving"), "the next run"
        driver.grab()
        gas(True)
        try:
            wait_for(lambda: run_of(race, D)["along"] > 8, "and it drives", 15)
        finally:
            gas(False)
    clean(driver, lines)
