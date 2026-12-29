"""What the slipstream's faint lines cost on the Low preset (docs/DECISIONS.md § The slipstream): a new player's own settings, the same
straight behind the same car, with the lines and without (prefers-reduced-motion, which is read once a page load), in the order with,
without, without, with. No vsync, no frame cap; once at full speed and once with the CPU slowed down four times. Only when asked:

    SMP_COST=1 SMP_UNCAP=1 SMP_STACK=stack-drift SMP_GPU=1 SMP_SITE=<site> .venv/bin/python -m pytest -q -s qol/test_wake_cost.py
"""
import json
import os
import statistics
import time

import pytest

from conftest import Game
from qol_fixtures import RACE_PLAYERS, VIEW, Driver, cap_frames
from race_rival import Rival

from .test_drift import D, R, PadPursuit, car, race                                         # noqa: F401 (race is a fixture)
from .test_race import act, driving_real, events, game, mark, path, played_before, run_of, wait_for

pytestmark = pytest.mark.skipif(not os.environ.get("SMP_COST"), reason="SMP_COST not set (a measurement, not a check)")
FRAMES = """(() => { const raf = window.requestAnimationFrame.bind(window), rows = window.__rows = []; let last = 0;
  window.requestAnimationFrame = f => raf(t => { const a = performance.now(); f(t); const b = performance.now();
    if (window.__on) rows.push([a, a - last, b - a]); last = a; }); })()"""


def follow(qol, race, d, slow):
    """One race behind the rival; the frames while the tow is at its full: (interval, work) in ms."""
    rival, keyed = Rival(race, qol.stack.procs["velocity"], qol.stack.ports["velocity"], R), None
    try:
        since = mark(race)
        act(race, D, "open", "night_shift", game(race)["tracks"]["night_shift"]["oneMake"], 1)
        driving_real(race, D)
        rival.join("night_shift")
        rival.limit = 17.0
        d.grab()
        d.key("F5")
        act(race, D, "ready")
        wait_for(lambda: events(race, since, "go"), "lights out", 90)
        d.page.context.new_cdp_session(d.page).send("Emulation.setCPUThrottlingRate", {"rate": slow})
        keyed = PadPursuit(race, D, d, path(race, run_of(race, D).get("copy", 0), track="night_shift")["points"], v=8.0, ahead=16.0, gain=1.5)
        d.g.js("() => { window.__rows.length = 0; window.__on = true; }")
        full, lines, end = [], set(), time.time() + 25
        while time.time() < end:
            runs = game(race)["runs"]
            rival.step(runs.get(R))
            mine, his = runs.get(D), runs.get(R)
            if not mine or not his:
                break
            gap = 2.0 * (rival.along(his) - rival.along(mine))
            keyed.v = min(24.0, his["speed"] + (gap - 11) * 0.6) if gap > 7 else 7.0
            keyed.step()
            own = car(d).get("own") or {}
            if (own.get("wake") or 0) > 0.8:
                full.append(d.g.js("() => performance.now()"))
                lines.add(own.get("lines"))
        rows = d.g.js("() => { window.__on = false; return window.__rows; }")
        inside = [r for r in rows if any(t - 100 <= r[0] <= t for t in full)]
        return inside, lines
    finally:
        d.page.context.new_cdp_session(d.page).send("Emulation.setCPUThrottlingRate", {"rate": 1})
        d.key("F5")
        d.key("F5")
        if keyed:
            keyed.stop()
        rival.close()
        act(race, D, "lobby")


def test_the_faint_lines_cost(qol, race):                                                  # noqa: F811
    qol.park_all()
    out = {1: {True: [], False: []}, 4: {True: [], False: []}}
    for with_lines in (True, False, False, True):
        ctx = cap_frames(qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]},
                                                reduced_motion="no-preference" if with_lines else "reduce"))
        try:
            ctx.add_init_script(FRAMES)
            ctx.add_cookies([qol.stack.cookie(RACE_PLAYERS[0][0])])
            g = Game(ctx.new_page(), qol.stack.base)
            g.open()
            g.wait_until(lambda: g.in_world, f"{D} on the smp", 240000)
            played_before(g, D)
            qol.stack.procs["velocity"].send(f"send {D} race")
            wait_for(lambda: D in race.test("state", "race")["players"], f"{D} on the racing server", 60)
            g.page.wait_for_timeout(2500)
            d = Driver(g, D, race)
            print("SETTINGS", g.js("() => (localStorage.getItem('mc:/options.txt') || '').split('\\n').filter(l => /^(particles|graphicsPreset):/.test(l)).join(' ')"))
            for slow in (1, 4):
                rows, lines = follow(qol, race, d, slow)
                assert len(rows) > 100, f"too few frames in the tow: {len(rows)}"
                assert lines == {1 if with_lines else 0}, f"the lines drawn: {lines}"
                one = [round(statistics.median(r[i] for r in rows), 3) for i in (1, 2)] + [len(rows)]
                out[slow][with_lines].append(one)
                print("COST", "lines" if with_lines else "none ", f"cpu/{slow}", "median ms between frames, in the frame, frames:", one)
        finally:
            ctx.close()
    print("COSTS", json.dumps({s: {("with" if k else "without"): v for k, v in o.items()} for s, o in out.items()}))
