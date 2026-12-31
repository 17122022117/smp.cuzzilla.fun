"""The time limit of a drift run (docs/DRIFT-PLAN.md § The time limit): it is said at the start, waits until the car moves, stands beside the
points, is red at the end; who isn't at the finish by then gets nothing, is told so and starts again with one press; a server that stands
still takes no more off than really went by (the car drives on in the browser).

    SMP_STACK=stack-dtime SMP_GPU=1 SMP_SITE=<site> RACE_SHOTS=<folder> .venv/bin/python -m pytest -q -s qol/test_drift_time.py
"""
import contextlib
import os
import signal
import subprocess
import time

import pytest
import yaml

from qol_fixtures import RACE_PLAYERS

from .test_drift import D, R, LOT, PadPursuit, car, driver, join, keys, race, sit                                # noqa: F401 (fixtures)
from .test_drift_points import hud
from .test_race import act, click_menu, client_now, close_dialog, driving_real, events, game, mark, menu_shown, path, run_of, shot, wait_for

TOLD = "reach the finish in "


@contextlib.contextmanager
def limit(qol, race, factor, extra):                                                                         # noqa: F811
    """Another time limit (race.drift-points.time) from the next car on."""
    f = qol.stack.race_private
    before = f.read_text()
    conf = yaml.safe_load(before) or {}
    conf["race"].setdefault("drift-points", {})["time"] = {"factor": factor, "extra": extra}
    f.write_text(yaml.safe_dump(conf))
    race.run("smppolish reload", expect=r"(?i)reload", timeout=20)
    try:
        yield
    finally:
        f.write_text(before)
        race.run("smppolish reload", expect=r"(?i)reload", timeout=20)


def slide_off(race, d, look, until):                                                                         # noqa: F811
    """Gas, then a flick to the right and hold it, round and round on the wide concrete; {look} each time until {until}."""
    gas, steer, hand = keys(d)
    gas(True)
    try:
        wait_for(lambda: look() or run_of(race, d.name)["along"] > 45, "the first corner", 20)
        steer(1)
        hand(True)
        d.page.wait_for_timeout(350)
        hand(False)
        return wait_for(until, "the end of the time", 60)
    finally:
        gas(False)
        steer(0)
        hand(False)


def test_a_run_in_time_says_how_long_it_took(race, driver):                                                  # noqa: F811
    sit(race, driver, "dockyard", "diplomat")
    h = wait_for(lambda: hud(driver) if hud(driver).get("why", "").startswith(TOLD) else None, "the limit, before they move", 15)
    whole = run_of(race, D)["drift"]["left"]
    assert whole >= 40 and h["why"] == f"{TOLD}{whole // 60}:{whole % 60:02d} or it doesn't count", h
    shot(driver, "time-start")
    driver.page.wait_for_timeout(4000)
    assert run_of(race, D)["drift"]["left"] == whole, "the clock waits for the car"
    side = run_of(race, D)["sidebar"]
    assert any("time limit" in line for line in side), side
    driver.grab()
    since, csince, moved = mark(race), client_now(driver), time.time()
    p = PadPursuit(race, D, driver, path(race, run_of(race, D)["copy"], track="dockyard")["points"], v=15.0, ahead=12.0, gain=2.0)
    flick, seen, end = 0, [], time.time() + 120
    try:
        while time.time() < end and not events(race, since, "drift-run", D):
            r = run_of(race, D)
            if flick == 0 and r["along"] > 45:
                flick = time.time()
                p.pad.button(0, 1.0)
            if flick and time.time() - flick > 0.3:
                p.pad.button(0, 0.0)
            p.step()
            h = hud(driver)
            if h.get("clock"):
                if not seen:
                    shot(driver, "time-beside-the-points")
                seen.append(h)
        run = wait_for(lambda: events(race, since, "drift-run", D), "the end of the run", 5)[-1]
        took = time.time() - moved
    finally:
        p.stop()
    assert run["counts"] and run["record"] and 0 < run["seconds"] <= took + 0.5 and run["seconds"] < whole, (run, took, whole)
    assert seen, "the time stood beside the points"
    for h in seen:
        x0, y0, x1, y1 = h["clock"]
        assert x0 >= h["top"][4] and y0 >= h["top"][5] and y1 <= h["top"][3], f"right of the points, under the line: {h}"
    far = [int(h["far"].split()[0]) for h in seen if h["far"]]
    assert len(far) == len(seen) and far == sorted(far, reverse=True) and far[-1] < far[0], far
    lefts = [h["left"] for h in seen]
    assert lefts == sorted(lefts, reverse=True), lefts
    menu_shown(race, driver, since, csince, "drift-result")
    said = run_of(race, D)["drift"]["result"]
    assert any(line.startswith("time ") and line.endswith(f" of {whole // 60}:{whole % 60:02d}") for line in said), said


def test_out_of_time_counts_for_nothing_and_one_press_starts_again(qol, race, driver):                       # noqa: F811
    with limit(qol, race, 0.001, 20):
        sit(race, driver, "dockyard", "quad")
        driver.grab()
        since, csince, rows = mark(race), client_now(driver), []

        def look():
            h = hud(driver)
            if h.get("clock"):
                rows.append(h)
                if h["left"] <= 10 and not any(x["left"] <= 10 for x in rows[:-1]):
                    shot(driver, "time-last-ten")
            return None

        late = slide_off(race, driver, look, lambda: look() or events(race, since, "drift-late", D))[-1]
        driver.page.wait_for_timeout(600)
        shot(driver, "time-out")
        r = run_of(race, D)
        assert r["drift"]["late"] and late["limit"] == 25, (late, r["drift"])
        h = hud(driver)
        assert h["why"] == "" and h["points"] == "" and h["total"] == 0, f"the big title says it, no small line as well: {h}"
        scr = menu_shown(race, driver, since, csince, "drift-result")
        said = run_of(race, D)["drift"]["result"]
        assert said[0] == "out of time, this run doesn't count" and "m away" in said[1], said
        shot(driver, "time-out-menu")
        assert not events(race, since, "drift-run", D), "no result"
        click_menu(race, driver, scr, "again")
        driver.page.wait_for_timeout(700)
        r = run_of(race, D)
        assert r["along"] < 5 and not r["drift"]["late"] and r["drift"]["left"] == 25 and r["drift"]["total"] == 0, r["drift"]
        assert any(line.strip() == "your best -" for line in r["sidebar"]), r["sidebar"]


def test_a_server_that_stands_still_takes_no_more_than_went_by(qol, race, driver):                                    # noqa: F811
    sit(race, driver, "dockyard", "prospector")
    driver.grab()
    root = qol.stack.procs["race"].p.pid
    pids = [root] + [int(x) for x in subprocess.run(["pgrep", "-P", str(root)], capture_output=True, text=True).stdout.split()]
    gas, steer, _ = keys(driver)
    whole = run_of(race, D)["drift"]["left"]
    moved = time.time()
    gas(True)
    driver.page.wait_for_timeout(1500)
    gas(False)
    for p in pids:
        os.kill(p, signal.SIGSTOP)
    try:
        time.sleep(4)
    finally:
        for p in pids:
            os.kill(p, signal.SIGCONT)
    driver.page.wait_for_timeout(3000)
    left, gone = run_of(race, D)["drift"]["left"], time.time() - moved
    print("STALL", whole, left, round(gone, 1))
    assert left >= whole - gone - 1, "never more than really went by"
    assert run_of(race, D)["drift"]["late"] is False


@pytest.mark.parametrize("mode", ["trial", "together"])
def test_a_reconnect_in_the_middle_of_a_run_ends_it_and_the_next_has_the_full_time(qol, race, driver, mode):             # noqa: F811
    """The page is loaded again while the clock runs: nothing of that run counts or is left, and the next one starts like any other."""
    def start():
        close_dialog(driver)
        act(race, D, mode, "dockyard", "prospector")
        driving_real(race, D)
        wait_for(lambda: car(driver).get("driving"), "the client drives", 30)
        r = run_of(race, D)
        assert (r["copy"] == 0) == (mode == "together"), r
        return r

    first = start()
    whole = first["drift"]["left"]
    driver.grab()
    gas, _, _ = keys(driver)
    since = mark(race)
    gas(True)
    try:
        wait_for(lambda: 0 <= run_of(race, D)["drift"]["left"] <= whole - 4, "the clock runs", 30)
    finally:
        gas(False)
    proxy, smp = qol.stack.procs["velocity"], qol.stack.procs["paper"]
    before, joined = len(proxy.lines), len(smp.lines)
    driver.g.open()                                                # (the page again, as after a lost connection: the browser closes the old one)
    wait_for(lambda: D not in game(race)["runs"], "their run is over", 60)
    # (by the proxy: the client's "in a world" can still be the one from before the reload, and it can't send somebody who isn't there yet)
    proxy.wait_for(f"[server connection] {D} -> smp has connected", 240, before)
    smp.wait_for(f"{D}[/", 60, joined)                             # ("connected" comes before they are in: a send in between is lost, 12-31)
    driver.g.wait_until(lambda: driver.g.in_world, "in the world of the smp", 60000)
    proxy.send(f"send {D} race")
    wait_for(lambda: D in race.test("state", "race")["players"], "back on the racing server", 60)
    driver.g.wait_until(lambda: driver.g.in_world, "in the world there", 60000)
    driver.page.wait_for_timeout(2500)
    assert run_of(race, D) is None, "back in the lobby, in no run"
    time.sleep(2)
    assert not events(race, since, "drift-run", D) and not events(race, since, "drift-late", D), "the broken-off run counts for nothing"
    r = start()
    d = r["drift"]
    assert r["carId"] != first["carId"] and d["left"] == whole and not d["late"] and d["total"] == 0, (whole, r)
    h = wait_for(lambda: hud(driver) if hud(driver).get("why", "").startswith(TOLD) else None, "the limit is said again", 15)
    assert h["why"] == f"{TOLD}{whole // 60}:{whole % 60:02d} or it doesn't count", h
    driver.page.wait_for_timeout(3000)
    assert run_of(race, D)["drift"]["left"] == whole, "the clock waits for the car again"
    driver.grab()
    gas(True)
    try:
        wait_for(lambda: run_of(race, D)["drift"]["left"] < whole, "and runs again once it moves", 20)
    finally:
        gas(False)
        act(race, D, "lobby")


def test_the_lot_has_no_limit(race, driver):                                                                 # noqa: F811
    sit(race, driver, LOT, "diplomat")
    driver.page.wait_for_timeout(1500)
    assert run_of(race, D)["drift"]["left"] == -1
    assert not hud(driver).get("why", "").startswith(TOLD) and not hud(driver).get("clock")


def test_a_phone_shows_the_time_beside_the_points(qol, race):                                                # noqa: F811
    ctx = qol.browser.new_context(viewport={"width": 844, "height": 390}, device_scale_factor=2, is_mobile=True, has_touch=True)
    try:
        d = join(qol, race, ctx, R, RACE_PLAYERS[1][0])
        if d.g.js("() => !!document.getElementById('smp-voice-choice')"):
            x, y = d.g.js("() => { const b = document.querySelector('#smp-voice-choice [data-mode=vad]').getBoundingClientRect();"
                          " return [b.left + b.width / 2, b.top + b.height / 2]; }")
            d.page.touchscreen.tap(x, y)
        sit(race, d, "dockyard", "diplomat")
        wait_for(lambda: hud(d).get("why", "").startswith(TOLD), "the limit, on a phone", 15)
        shot(d, "time-phone-start")
        seen = []

        def look():
            h = hud(d)
            if h.get("clock"):
                seen.append(h)
            return seen or None

        slide_off(race, d, lambda: None, look)
        shot(d, "time-phone")
        width = d.g.js("() => innerWidth")
        h = seen[-1]
        assert h["clock"][0] >= h["top"][4] and h["clock"][2] < width, h
    finally:
        act(race, R, "lobby")
        ctx.close()
