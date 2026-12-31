"""The plot server killed without a word (kill -9, a power cut) in the middle of building: it comes up by itself, everybody has their
plot and their friends, what was saved is there block for block, and nobody's neighbour or road changed. What was built after the last
save may be lost (the report says how much); it must never be a server that doesn't start or a plot that belongs to nobody."""
from __future__ import annotations

import signal
import time

import pytest

from plotstack import G
from test_plots_live import A, ANN, BEN, REPORT, around, blocks, box, desk, digest, friend, idle, s, typed, wait, who  # noqa: F401

FULL = (1, G + 1, 1, 100, G + 10, 100)      # 100,000 blocks: one edit's limit


def killed(s):
    p = s.procs["plots"]
    p.p.send_signal(signal.SIGKILL)
    p.p.wait(20)
    s.start_plots()
    s.console.run("gamerule random_tick_speed", expect="random_tick_speed")


@pytest.mark.parametrize("when", ["after the edit", "in the middle of the edit"])
def test_killed_while_somebody_builds(s, who, when):
    a = who[ANN]
    for c in who.values():
        s.console.run(f"gamemode creative {c.name}")
    friend(s, who, True)
    box(s, a, *FULL)
    assert typed(s, a, "//set stone") == "plot-we-done"
    s.console.run("save-all flush", expect="Saved the game")
    saved, beside, plots = digest(s, *A), around(s), s.console.test("state", "plots")["plots"]
    assert blocks(s, *FULL) == 100_000
    s.console.clock(61)
    a.command("//set gold_block")
    if when == "after the edit":
        time.sleep(0.5)
        idle(s, ANN)
    else:
        wait(lambda: desk(s, ANN)["busy"], 10, "the edit to begin")
    for c in who.values():
        c.close()
    killed(s)
    assert s.console.test("state", "plots")["plots"] == plots, "owners and friends as before"
    assert around(s) == beside, "nobody else's ground changed"
    now = digest(s, *A)
    REPORT[f"killed {when}"] = {"back to the last save": now == saved, "plot now": now}
    assert blocks(s, *FULL) == 100_000, f"every block is one or the other, no holes: {now}"
    who[ANN], who[BEN] = s.join(ANN), s.join(BEN)
    s.console.clock(61)
    a = who[ANN]
    box(s, a, *FULL)
    assert typed(s, a, "//set air") == "plot-we-done", "and she builds on"
    assert blocks(s, *FULL) == 0
    errors = [l for l in s.console.p.lines if "Exception" in l] if hasattr(s.console, "p") and hasattr(s.console.p, "lines") else []
    assert not errors, errors[:3]
