"""The season finale, "signal loss" (owner 2026-12-10, smp-polish Finale): a test season end is set a few minutes
ahead and the clock jumps through it with three real browser players: the signal bar, the voice + screen static in the
browsers, the call to spawn, everyone pulled to spawn and untouchable for the blackout, then the signal restored.
"""
import json
import time

import pytest

NAMES = ("smptester", "smpalt", "smpthird")


def st(qol):
    return qol.con.test("state", "finale")


def wait(cond, what, timeout=15):
    deadline = time.time() + timeout
    while not cond():
        assert time.time() < deadline, what
        time.sleep(0.3)


@pytest.fixture
def finale(qol):
    players = [qol.player(n) for n in NAMES]
    for p in players:
        p.close_any_screen()
    qol.con.test("reset", "finale")
    for i, n in enumerate(NAMES):                                   # spread out, far from spawn
        qol.con.run(f"tp {n} {3000 + 40 * i} -60 3000")
    yield players
    qol.con.test("reset", "finale")
    qol.con.run("effect clear @a")


def test_the_signal_fades_then_everyone_is_pulled_to_spawn_and_it_comes_back(qol, finale):
    mark = qol.con.mark
    qol.con.test("state", "finale-end", 700)                         # ~11.7 min to the end: the final stretch
    wait(lambda: st(qol)["phase"] == "FINAL" and st(qol)["bar"] == 3, f"signal bar for all three: {st(qol)}")
    assert 0.15 < st(qol)["signal"] < 0.3, st(qol)
    assert "fading" in st(qol)["done"]
    # the signal reaches the browsers: voice static + the screen layer
    p0 = finale[0]
    wait(lambda: json.loads(p0.g.js("() => window.__smpVoice.debug()"))["signal"] < 0.3, "signal in the voice client", 20)
    wait(lambda: json.loads(p0.g.js("() => window.__smpSignal.state()"))["shown"], "the static layer on screen")
    # drawn by the game's HUD (overlay SmpSignal, owner 2026-12-23), not page elements over it
    sig = json.loads(p0.g.js("() => window.__smpSignal.state()"))
    assert sig["drawnBy"] == "game", sig
    wait(lambda: json.loads(p0.g.js("() => window.__smpSignal.state()"))["frames"] > 2, "the static moves")
    assert p0.g.js("() => !document.querySelector('#smp-signal-layer, #smp-signal, #smp-signal-shade')"), "a static layer over the game"

    qol.con.clock(120)                                              # 9.7 min left: gather
    wait(lambda: "gather" in st(qol)["done"], "the call to spawn")
    msgs = qol.con.logs("SMPMSG", mark)
    assert {m["to"] for m in msgs if m["key"] == "finale-gather"} == set(NAMES), msgs

    qol.con.clock(530)                                              # 50 s left: blackout
    wait(lambda: "blackout" in st(qol)["done"], "the blackout")
    pulled = {l["player"] for l in qol.con.logs("SMPFINALE", mark) if l["event"] == "pulled"}
    assert pulled == set(NAMES), pulled
    for n in NAMES:
        pl = qol.con.player(n)
        assert abs(pl["x"]) < 16 and abs(pl["z"]) < 16, f"{n} not at spawn: {pl}"
    assert all(st(qol)["invulnerable"][n] for n in NAMES), st(qol)
    before = qol.con.player(NAMES[0])["health"]                    # whatever the file before this one left them with
    qol.con.run(f"damage {NAMES[0]} 5 minecraft:generic")
    time.sleep(0.5)
    assert qol.con.player(NAMES[0])["health"] == before, f"hurt during the blackout (had {before})"
    # the last minutes darken through a black veil, never a lasting CSS filter on the game canvas (review EVENTS-13)
    wait(lambda: json.loads(p0.g.js("() => window.__smpSignal.state()"))["shade"] > 0.2, "the dark veil", 20)
    assert "brightness" not in p0.g.js("() => (document.getElementById('game_frame') || document.querySelector('canvas')).style.filter")

    qol.con.clock(60)                                               # over
    wait(lambda: "restored" in st(qol)["done"] and st(qol)["signal"] == 1.0, f"signal restored: {st(qol)}")
    assert st(qol)["bar"] == 0
    wait(lambda: not json.loads(p0.g.js("() => window.__smpSignal.state()"))["shown"], "the screen clears", 20)
    qol.con.clock(100)                                              # 90 s of safety, then normal again
    wait(lambda: not any(st(qol)["invulnerable"][n] for n in NAMES), "invulnerable wears off")


def test_glitches_happen_near_the_end(qol, finale):
    qol.con.test("state", "finale-end", 300)                         # 5 min left: strong glitches
    qol.con.test("state", "finale-rate", 20)                         # ~0.03/s per player is real; x20 so luck can't fail it
    wait(lambda: sum(st(qol)["counts"].get(k, 0) for k in ("flicker", "static")) >= 1, f"a glitch: {st(qol)}", 20)


def test_an_op_preview_is_the_real_thing_for_them_only(qol, finale):
    """Review EVENTS-14: the preview brings the op's own screen veil and voice crackle (nobody else's), its own bar,
    the pull at T-1 min and SIGNAL RESTORED at its end."""
    mark = qol.con.mark
    op, other = finale[0], finale[1]
    qol.con.test("state", "finale-preview", f"{NAMES[0]} 1.2")      # 72 s to the op's own end
    wait(lambda: st(qol)["previewBars"] == 1 and st(qol)["bar"] == 0, f"the op's own bar only: {st(qol)}")
    assert set(st(qol)["previewSignals"]) == {NAMES[0]}, st(qol)
    wait(lambda: json.loads(op.g.js("() => window.__smpVoice.debug()"))["signal"] < 0.3, "the op's voice crackles", 20)
    wait(lambda: json.loads(op.g.js("() => window.__smpSignal.state()"))["shown"], "the op's screen veil")
    assert json.loads(other.g.js("() => window.__smpVoice.debug()"))["signal"] == 1, "someone else got the preview"

    qol.con.clock(20)                                               # 52 s left: the op is pulled
    wait(lambda: any(l["event"] == "pulled" and l["player"] == NAMES[0] for l in qol.con.logs("SMPFINALE", mark)), "the pull")
    assert st(qol)["invulnerable"][NAMES[0]] and not st(qol)["invulnerable"][NAMES[1]], st(qol)

    qol.con.clock(60)                                               # the preview's end
    wait(lambda: any(l["event"] == "preview-restored" for l in qol.con.logs("SMPFINALE", mark)), "SIGNAL RESTORED for the op")
    wait(lambda: json.loads(op.g.js("() => window.__smpVoice.debug()"))["signal"] == 1, "the op's voice clears", 20)
    qol.con.clock(40)
    wait(lambda: st(qol)["previewBars"] == 0, "the preview bar goes")
    assert "restored" not in st(qol)["done"], "the preview ran the season's one-time step"
