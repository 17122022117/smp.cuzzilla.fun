"""Input badges (owner, 2026-12-07): the icon beside a name in chat follows what the player plays with.

Real path: the client reports to the gateway (POST /input, its own session), smp-polish gets the value back with its
voice position posts and puts U+E100 (keyboard) / U+E101 (controller) / U+E102 (phone) before the name. The icon
pack that draws them is embedded in the client and switched on before the options load.
"""
import time

import pytest

from qol_fixtures import chat_lines

ME = "smptester"
KB, PAD = "", ""

STUB = """() => {
  if (!window.__smpRealPads) window.__smpRealPads = navigator.getGamepads.bind(navigator);
  window.__pad = {axes: [0, 0, 0, 0], buttons: new Array(17).fill(0)};
  navigator.getGamepads = function () {
    const p = window.__pad;
    return [{id: 'test pad', index: 0, connected: true, mapping: 'standard', timestamp: performance.now(),
             axes: p.axes.slice(), buttons: p.buttons.map(v => ({value: v, pressed: v > 0.5}))}];
  };
}"""


@pytest.fixture
def me(qol):
    p = qol.player(ME)
    yield p
    p.g.js("() => { if (window.__smpRealPads) navigator.getGamepads = window.__smpRealPads; }")


def badge_in_chat(qol, p, glyph, timeout=25.0):
    """Say something until our own chat line carries the glyph before the name (reports are debounced)."""
    t0 = time.time()
    while time.time() - t0 < timeout:
        n = len(p.g.console)
        word = f"badge{int(time.time() * 10) % 100000}"
        p.chat(word)
        p.page.wait_for_timeout(800)
        lines = [l for l in chat_lines(p.g, n) if word in l]
        if lines and (f"{glyph} {ME}" in lines[-1] or f"{glyph} [unknown player head] {ME}" in lines[-1]):   # chat heads
            return lines[-1]
        time.sleep(2)
    raise AssertionError(f"no {glyph!r} badge for {ME}; last lines: {chat_lines(p.g)[-3:]}")


def test_the_icon_pack_loads_without_errors(me):
    assert not [c for c in me.g.console if "[smp] icon pack" in c], [c for c in me.g.console if "[smp] icon" in c]


def test_keyboard_then_controller_changes_the_badge(qol, me):
    me.grab()
    me.page.keyboard.press("w")                          # keyboard use
    line = badge_in_chat(qol, me, KB)
    assert "»" in line
    me.g.js(STUB)
    # the right stick moving back and forth keeps the pad "in use" (typing the test's chat line is keyboard use, and
    # without this the badge would rightly go back to the keyboard). A stick merely resting off-centre is drift and
    # never counts (SmpGamepad.freshInput), so it has to move.
    me.g.js("() => { let s = 1; window.__padWiggle = setInterval(() => { s = -s; window.__pad.axes = [0, 0, 0.6 * s, 0]; }, 250); }")
    me.page.wait_for_timeout(9000)                       # 3 s steady + the 5 s report spacing
    badge_in_chat(qol, me, PAD)
    me.screenshot("input-badge-chat")
    me.g.js("() => { clearInterval(window.__padWiggle); window.__pad.axes = [0, 0, 0, 0]; }")
