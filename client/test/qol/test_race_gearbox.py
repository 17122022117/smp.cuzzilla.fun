"""The race side of changing gear by hand (docs/GEARBOX-PLAN.md): the proving ground's drag strip is manual whatever the
driver chose, holds the car for the count with a mark for the revs, and says so; the braking box is as they chose; the
time trial's car menu has the choice and a lap driven by hand carries its M on the board.
"""
import json

import pytest

from .test_race import (D, DIALOG_FOOTER, DIALOG_HEADER, TRACK, KeyPursuit, act, bot_off, built, click_menu, client_now, close_dialog, driver, driving_real,   # noqa: F401
                        events, game, level, mark, menu_shown, path, race, run_of, shot, wait_for)


def st(d):
    s = d.page.evaluate("window.__smpCar || ''")
    return json.loads(s) if s else None


@pytest.fixture
def wheel(race, driver, built):
    driver.close_any_screen()
    close_dialog(driver)
    bot_off(race, D)
    yield driver
    for k in ("w", "s", "x", "z"):
        driver.page.keyboard.up(k)
    close_dialog(driver)
    act(race, D, "lobby")


def test_the_drag_strip_is_manual_holds_for_the_count_and_says_so(race, wheel):
    d = wheel
    since = mark(race)
    act(race, D, "trial", "proving")
    driving_real(race, D)
    d.grab()
    s = wait_for(lambda: (s := st(d)) and s["input"]["forced"] and s, "manual on the strip")
    assert s["input"]["manual"]
    assert [m for m in race.logs("SMPMSG", since) if m["to"] == D and m["key"] == "race-strip"], "a line says that you change gear here"
    act(race, D, "carmenu")                                       # placed there again: the whole count, with us ready
    scr = menu_shown(race, d, since, 0, "car-proving")
    assert "gearbox" not in scr["buttons"], f"nothing to choose on the strip: {scr['buttons']}"
    since = mark(race)
    click_menu(race, d, scr, "drag")
    d.grab()
    d.page.keyboard.down("w")
    s = wait_for(lambda: (s := st(d))["hud"]["start"] and s["own"]["rpm"] > 2500 and s, "the revs rise while it is held, with their mark", 4)
    assert s["hud"]["speed"] == 0, "held"
    shot(d, "strip-held")
    rel = wait_for(lambda: events(race, since, "release", D), "let go after the count", 6)
    assert len(rel) == 1
    gears, trail, presses = [1], [], []                          # (the trail: where it was at each change)
    def here():
        x, body = st(d), run_of(race, D)
        return {"light": x["hud"]["light"], "gear": x["own"]["gear"], "rpm": round(x["own"]["rpm"]), "kmh": x["hud"]["speed"],
                "note": x["hud"].get("note"), "at": [body.get(k) for k in ("x", "y", "z")]}
    for g in range(2, 8):
        done = wait_for(lambda: "end" if [e for e in events(race, since, "proving", D) if e["kind"] == "DRAG"]
                        else st(d)["hud"]["light"] == 1, f"the light in gear {g - 1}, or the end of the strip", 40)
        if done == "end":                                         # (the last gear has no light, and past the strip the car drives into something)
            break
        # the speed (blocks/s) of the very car the key reaches, read in the page as the key goes down: a press under 0.5 is lost
        d.page.evaluate("""() => { window.__pressed = null; addEventListener('keydown', () => {
            const s = JSON.parse(window.__smpCar); window.__pressed = {speed: s.own.speed, kmh: s.hud.speed, light: s.hud.light, rpm: s.own.rpm}; },
            {once: true, capture: true}); }""")
        assert st(d)["own"]["gear"] == g - 1, "never by itself"
        d.page.keyboard.press("x", delay=60)
        presses.append(d.page.evaluate("() => window.__pressed"))
        print(f"PRESS out of gear {g - 1}: {presses[-1]}")
        trail.append(here())
        try:
            wait_for(lambda: st(d)["own"]["gear"] == g, f"gear {g}", 3)
        except AssertionError:
            shot(d, "strip-stuck")
            raise AssertionError(f"gear {g} never came: pressed at {presses[-1]}, {trail}, now {here()}") from None
        gears.append(g)
    assert len(gears) >= 5, f"every gear to the end of the strip: {gears}"
    assert presses[0]["speed"] >= 0.5, f"the light asks only where a press counts: {presses[0]}"
    shot(d, "strip-top-gear")
    hud = st(d)["hud"]
    assert hud["speed"] >= 100, f"three digits to fit: {hud['speed']}"
    assert 0 < hud["unitEnd"] < hud["gearAt"], f"km/h ends before the gear's box: {hud['unitEnd']}, {hud['gearAt']}"


def test_the_braking_box_is_as_the_driver_chose(race, wheel):
    d = wheel
    act(race, D, "trial", "proving")
    driving_real(race, D)
    wait_for(lambda: st(d)["input"]["forced"], "the strip first")
    since, csince = mark(race), client_now(d)
    act(race, D, "carmenu")
    click_menu(race, d, menu_shown(race, d, since, csince, "car-proving"), "braking")
    wait_for(lambda: not st(d)["input"]["forced"] and not st(d)["input"]["manual"], "automatic again, as chosen", 5)


def test_a_time_driven_by_hand_carries_an_m(race, wheel):
    d = wheel
    act(race, D, "trial", TRACK, "highwayman")                    # (nobody else here drives it: this lap is its best whatever ran before)
    driving_real(race, D)
    since, csince = mark(race), client_now(d)
    act(race, D, "carmenu")
    click_menu(race, d, menu_shown(race, d, since, csince, "car-trial"), "gearbox")
    wait_for(lambda: st(d)["input"]["manual"], "manual chosen in the race's car menu", 5)
    d.grab()
    level(d)
    try:
        drv = KeyPursuit(race, D, d.page, path(race, run_of(race, D)["copy"])["points"], v=13.0)
        since = mark(race)

        def lap(_):
            s = st(d)
            if s["hud"]["light"] == 1:
                d.page.keyboard.press("x", delay=40)
            elif s["own"]["gear"] > 1 and s["own"]["rpm"] < 2300:
                d.page.keyboard.press("z", delay=40)
            return [e for e in events(race, since, "lap", D) if e["valid"]]
        drv.until(lap, "a valid lap by hand", 240)
        drv.stop()
        side = wait_for(lambda: [x for x in run_of(race, D)["sidebar"] if "your time trial" in x and x.strip().endswith("M")], "the M on the sidebar's best", 10)
        assert side
    finally:
        d.page.evaluate("() => localStorage.removeItem('smp.car.manual')")
        since, csince = mark(race), client_now(d)
        act(race, D, "carmenu")
        click_menu(race, d, menu_shown(race, d, since, csince, "car-trial"), "gearbox")


def test_the_trial_menu_fits_the_window(race, wheel):
    """Seven buttons and the body: nothing to scroll at 1280x720 (GUI scale 3, 240 px high), the longest car name on one line."""
    d = wheel
    act(race, D, "trial", TRACK, "diplomat_estate")
    driving_real(race, D)
    since, csince = mark(race), client_now(d)
    act(race, D, "carmenu")
    scr = menu_shown(race, d, since, csince, "car-trial")
    shot(d, "menu-trial-fits")
    rows = -(-len(scr["buttons"]) // scr["columns"])
    room = d.gui()[3] - DIALOG_HEADER - DIALOG_FOOTER
    assert 28 + rows * 22 - 2 <= room, f"{rows} rows of buttons in {room} px"      # (28: a one-line body with its gaps, measured)
    click_menu(race, d, scr, "gearbox")                             # the click's place assumes one line: a wrapped one misses
    wait_for(lambda: st(d)["input"]["manual"], "manual chosen", 5)
