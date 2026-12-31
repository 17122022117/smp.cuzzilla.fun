"""In the real game: all game sound goes through the one limiter (overlay SmpOut)."""
import pytest

ME = "smptester"
LOUD = "minecraft:entity.generic.explode"
# the loudest sample that leaves the limiter, and what went in, from now on
TAP = """() => { const c = window.__smpOut.context(); window.__tap = {in: 0, out: 0};
  for (const [k, n] of [['in', c.__smpIn], ['out', c.__smpLimiter]]) { const a = c.createAnalyser(), b = new Float32Array(8192); a.fftSize = 8192;
    n.connect(a); setInterval(() => { a.getFloatTimeDomainData(b); for (const v of b) window.__tap[k] = Math.max(window.__tap[k], Math.abs(v)); }, 60); } }"""


@pytest.fixture
def ear(qol):
    p = qol.player(ME)
    p.close_any_screen()
    p.grab()
    qol.con.run(f"stopsound {ME}")
    qol.con.run(f"playsound minecraft:block.note_block.harp master {ME}")
    p.g.wait_until(lambda: p.g.js("() => !!window.__smpOut.context().__smpLimiter"), "the limiter is in", 10000)
    return p


def test_game_and_guns_share_one_output(ear):
    assert ear.g.js("() => window.__smpOut.context() === window.__smpFxCtx")
    assert ear.g.js("() => window.__minecraftAudio().state") == "running"
    assert ear.g.js("() => window.__smpOut.context().sampleRate === new AudioContext().sampleRate"), "the browser's own rate"


@pytest.mark.parametrize("n", [1, 3, 8])
def test_loud_at_once_in_the_game(qol, ear, n):
    qol.con.run(f"stopsound {ME}")
    ear.page.wait_for_timeout(600)
    qol.con.run(f"execute at {ME} run playsound {LOUD} master {ME}")     # (loaded once)
    ear.page.wait_for_timeout(4000)
    ear.g.js(TAP)
    for _ in range(n):
        qol.con.run(f"execute at {ME} run playsound {LOUD} master {ME}")
    ear.page.wait_for_timeout(1500)
    r = ear.g.js("() => window.__tap")
    print(f"{n} explosions at once: {r}")
    assert r["in"] > (0.4 if n == 1 else 1.0), "really loud before the limiter"
    assert r["out"] <= 0.9851, r
