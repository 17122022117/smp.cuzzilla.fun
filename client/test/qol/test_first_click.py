"""Owner 2026-12-27: the click that hands the cursor to the game broke blocks on the creative test plot. While the game
wants the mouse and the browser hasn't given it, a press only takes the mouse; "click to play" says so.
(SDLBrowser.smpWantsCursor in apply_smp.py, overlay SmpClick; probe window.__smpClickHint)"""
import re
import time

import pytest

from qol_fixtures import GROUND, PLAYERS, VIEW

ME = PLAYERS[0][1]
X, Z = 4300, 300
MID = (VIEW[0] / 2, VIEW[1] / 2)
WALL = (X, GROUND + 1, Z + 2)
CON = []


def wait(cond, what, timeout=10):
    end = time.time() + timeout
    while not cond():
        assert time.time() < end, what
        time.sleep(0.1)


def lose_cursor(p):
    """The game keeps wanting the mouse, the browser took it back (as after alt-tab, or Esc out of a menu)."""
    p.grab()
    p.g.js("() => document.exitPointerLock()")
    wait(lambda: not p.locked(), "the cursor is free")
    p.page.wait_for_timeout(300)
    assert p.g.screens[-1:] in ([], ["-"]), f"no menu opened: {p.g.screens[-3:]}"


def there(p):
    return CON[0].block(*WALL)["type"].lower().endswith("stone")


@pytest.fixture
def me(qol):
    p = qol.player(ME)
    CON[:] = [qol.con]
    for _ in range(5):
        if not p.g.screens or p.g.screens[-1] == "-":
            break
        p.close_screen()
    qol.scene.clear_area(X, Z, r=6)
    qol.scene.clear_inv(ME)
    qol.scene.set(*WALL, "stone")
    qol.con.run(f"gamemode creative {ME}")
    p.aim(X, GROUND, Z, at=WALL)
    yield p
    qol.con.run(f"gamemode survival {ME}")
    qol.scene.clear_inv(ME)


@pytest.mark.parametrize("button", ["left", "right", "middle"])
def test_the_click_that_takes_the_cursor_does_nothing_else(qol, me, button):
    p = me
    qol.scene.give(ME, "dirt")
    lose_cursor(p)
    p.page.wait_for_timeout(1500)
    hint = p.g.js("() => window.__smpClickHint === true")
    p.screenshot(f"first-click-{button}")
    p.page.mouse.move(*MID)
    p.page.mouse.down(button=button)
    p.page.wait_for_timeout(700)                                  # held: creative would break or place again and again
    p.page.mouse.up(button=button)
    wait(p.locked, "the click took the cursor", 3)
    p.page.wait_for_timeout(500)
    assert there(p), "the first click broke the block"
    assert qol.con.block(X, GROUND + 1, Z + 1)["type"].lower().endswith("air"), "the first click placed a block"
    assert hint, "click to play shows"
    wait(lambda: p.g.js("() => window.__smpClickHint !== true"), "the line is gone")
    # and the next one plays as always
    if button == "left":
        p.page.mouse.down()
        p.page.wait_for_timeout(120)
        p.page.mouse.up()
        wait(lambda: not there(p), "the second click breaks it")
    elif button == "right":
        p.use()
        wait(lambda: not qol.con.block(X, GROUND + 1, Z + 1)["type"].lower().endswith("air"), "the second click places")


def test_a_menu_click_still_counts(qol, me):
    """A menu wants no locked mouse: its clicks are never swallowed."""
    p = me
    p.grab()
    p.page.keyboard.press("Escape")
    p.g.wait_screen(lambda s: s == "PauseScreen", 8000)
    p.page.wait_for_timeout(400)
    assert p.g.js("() => window.__smpClickHint !== true"), "no line over a menu"
    _, _, w, h = p.gui()
    p.click(p.gui_xy(w // 2, h // 4 + 8 + 10))                     # Back to Game
    wait(lambda: p.g.screens[-1] == "-", f"the button worked at the first click: {p.g.screens[-3:]}")
    assert there(p)


def test_a_browser_that_never_gives_the_cursor_stays_playable(qol, me):
    p = me
    lose_cursor(p)
    p.g.js("""() => { window.__realLock = Element.prototype.requestPointerLock;
        Element.prototype.requestPointerLock = function () { return Promise.reject(new DOMException('no', 'NotAllowedError')); }; }""")
    try:
        p.page.mouse.move(*MID)
        for _ in range(3):
            p.page.mouse.click(*MID)
            p.page.wait_for_timeout(300)
        assert there(p), "the first clicks only ask"
        p.page.wait_for_timeout(3000)
        p.page.mouse.down()
        p.page.wait_for_timeout(120)
        p.page.mouse.up()
        wait(lambda: not there(p), "after that the clicks play")
    finally:
        p.g.js("() => { Element.prototype.requestPointerLock = window.__realLock; }")


def yaw(p):
    out = CON[0].run(f"data get entity {p.name} Rotation[0]")
    return float(re.search(r"entity data: (-?[\d.]+)f", out).group(1))


def test_moving_the_mouse_before_the_click_does_not_turn_the_view(qol, me):
    p = me
    p.page.mouse.move(*MID)
    lose_cursor(p)
    p.page.wait_for_timeout(700)
    before = yaw(p)
    for x in range(10):
        p.page.mouse.move(MID[0] - 32 * (x + 1), MID[1])
    p.page.wait_for_timeout(600)
    assert abs(yaw(p) - before) < 0.5, f"turned {yaw(p) - before:.1f} degrees without the cursor"


def test_taking_the_cursor_never_jumps_the_view(qol, me):
    """The browser sends one big move to the page's corner with the lock, now and then before it says the lock is there."""
    p = me
    bad = []
    for i, x in enumerate([MID[0], 2, VIEW[0] - 3] * 4):
        p.page.mouse.move(x, MID[1])
        lose_cursor(p)
        p.page.wait_for_timeout(1400)                              # Chromium refuses a lock right after it was given back
        before = yaw(p)
        p.page.mouse.click(x, MID[1])
        wait(p.locked, "the click took the cursor", 4)
        p.page.wait_for_timeout(400)
        if abs(yaw(p) - before) > 0.5:
            bad.append((i, x, round(yaw(p) - before, 1)))
    assert not bad, f"(round, x, degrees): {bad}"


def test_the_view_still_turns_once_the_cursor_is_taken(qol, me):
    p = me
    p.grab()
    before = yaw(p)
    for x in range(10):
        p.page.mouse.move(MID[0] - 12 * (x + 1), MID[1])
    p.page.wait_for_timeout(600)
    assert abs(yaw(p) - before) > 5, "the view follows the mouse"
