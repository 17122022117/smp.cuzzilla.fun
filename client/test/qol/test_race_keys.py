"""A phone has no R and no Shift, a controller neither: the racing lines name the button this player really has (the car menu and get out buttons, as they are
named on a phone; X and B on a controller). Told by the server, for what the page says is played with (Messenger.keyFor).

    SMP_STACK=stack-dt1 SMP_GPU=1 SMP_SITE=<site> RACE_SHOTS=<folder> .venv/bin/python -m pytest -q -s qol/test_race_keys.py
"""
import re

import pytest

from fingers import Finger
from qol_fixtures import RACE_PLAYERS, VIEW
from race_rival import Rival

from .test_drift import D, R, by_the_racing_page, join, race                                                               # noqa: F401 (race is a fixture)
from .test_gamepad import STUB, Pad
from .test_race import TRACK, act, driving_real, events, mark, run_of, shot, wait_for

KEYS = re.compile(r"\b(R|Shift)\b")
DEVICES = {"touch": dict(viewport={"width": 844, "height": 390}, device_scale_factor=2, is_mobile=True, has_touch=True),
           "pad": dict(viewport={"width": VIEW[0], "height": VIEW[1]})}


@pytest.mark.parametrize("device", DEVICES)
def test_no_line_names_a_key_this_player_does_not_have(qol, race, device):                                   # noqa: F811
    ctx, rival, wrong = qol.browser.new_context(**DEVICES[device]), None, []
    try:
        d = join(qol, race, ctx, R, RACE_PLAYERS[1][0])
        by_the_racing_page(qol, race, d)
        if d.g.js("() => !!document.getElementById('smp-voice-choice')"):
            x, y = d.g.js("() => { const b = document.querySelector('#smp-voice-choice [data-mode=vad]').getBoundingClientRect(); return [b.left + b.width / 2, b.top + b.height / 2]; }")
            d.page.touchscreen.tap(x, y) if device == "touch" else d.page.mouse.click(x, y)
        race.test("hints", R)                                  # (the one-time hints come again: they name buttons too, and the line over the seat follows them)
        if device == "touch":
            Finger(d.g).tap(500, 150)
        else:
            d.g.js(STUB)
            pad = Pad(d)
            pad.neutral()
            d.page.wait_for_timeout(500)                       # (where the sticks are at first is taken for their rest)
            pad.axes(lx=1.0)
            d.page.wait_for_timeout(400)
            pad.neutral()
        d.page.wait_for_timeout(9000)                          # (told after 3 s of it, every 5 s at most)
        assert d.g.js("() => window.__smpInputUsed()") == device

        def seated(since, key):
            line = wait_for(lambda: events(race, since, "seated-line", R), "the line over the seat", 20)[-1]["key"]
            shot(d, f"keys-{device}-{key}")
            print("SEATED", device, line)
            if line != f"race-seated-{key}-{device}":
                wrong.append(line)

        whole = since = mark(race)
        act(race, R, "trial", TRACK)
        driving_real(race, R)
        seated(since, "trial")
        act(race, R, "lobby")

        since = mark(race)
        act(race, R, "trial", "proving")
        driving_real(race, R)
        seated(since, "proving")
        bar = wait_for(lambda: run_of(race, R)["bar"], "the bar", 10)
        print("BAR", device, bar)
        if KEYS.search(bar):
            wrong.append(bar)
        act(race, R, "lobby")

        since = mark(race)
        act(race, R, "open", TRACK)
        driving_real(race, R)
        seated(since, "warm-up")
        rival = Rival(race, qol.stack.procs["velocity"], qol.stack.ports["velocity"], D)
        rival.join(TRACK)                                      # (in and ready: whoever warmed up goes to the grid)
        said = lambda start: [m for m in race.logs("SMPMSG", since) if m["to"] == R and m["key"].startswith(start)]
        wait_for(lambda: said("race-gather"), "somebody joined", 20)
        d.page.wait_for_timeout(600)
        shot(d, f"keys-{device}-gather")
        act(race, R, "open", TRACK)
        wait_for(lambda: said("race-already-in"), "in it already", 10)
        act(race, R, "ready")
        wait_for(lambda: said("race-grid-slot"), "the place on the grid", 40)
        shot(d, f"keys-{device}-grid")
        for m in race.logs("SMPMSG", whole):
            if m["to"] == R and m["key"].startswith(("race-", "hint-race-")):
                print("SAID", device, m["key"], "|", m["plain"])
                if KEYS.search(m["plain"]):
                    wrong.append(m["plain"])
        assert not wrong, f"keys a player with {device} doesn't have: {wrong}"
    finally:
        for who in (R, D):
            if run_of(race, who):
                act(race, who, "lobby")
        if rival:
            rival.close()
        ctx.close()
