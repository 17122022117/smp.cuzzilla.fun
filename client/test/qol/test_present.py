"""Who plays is there, whatever they play with (12-29): the game drops to 30 frames a second after a minute without input and to 10
after ten, and it only counted key and button *events* and the mouse. A controller, a finger on the glass, a key or a mouse button that
is simply held counted as nobody. Somebody really away still costs as little as before.

Nobody waits a minute here: the page's clock (performance.now, which is the game's) is put ahead. Frames are the game's own, uncapped.
"""
import math
import time

import pytest

from conftest import Game
from qol_fixtures import GROUND, VIEW, PLAYERS, Driver

from .test_gamepad import RT, STUB, A as PAD_A, Pad

ME, PHONE = "smptester", "smpthird"
CLOCK = """(() => { const real = performance.now.bind(performance); let ahead = 0;
  performance.now = () => real() + ahead; window.__ahead = ms => { ahead += ms; }; })()"""


def boot(qol, name, **ctx_args):
    qol.forget(name)
    ctx = qol.browser.new_context(**ctx_args)
    ctx.add_init_script(CLOCK)
    ctx.add_cookies([qol.stack.cookie(next(u for u, n in PLAYERS if n == name))])
    g = Game(ctx.new_page(), qol.stack.base)
    g.open()
    g.wait_until(lambda: g.in_world, f"{name} in the world")
    g.page.wait_for_timeout(2500)
    return ctx, Driver(g, name, qol.con)


def fps(p, secs=2.0) -> float:
    n = p.g.js("""async (ms) => { const rows = window.__smpGf = []; await new Promise(r => setTimeout(r, ms));
        window.__smpGf = null; return rows.length; }""", secs * 1000)
    return n / secs


def later(p, minutes) -> float:
    """The frame rate after that long, with whatever is held now still held (and no new event since)."""
    p.page.wait_for_timeout(500)                                  # (a press just made is handled before the clock jumps)
    p.g.js("(ms) => window.__ahead(ms)", (minutes * 60 + 1) * 1000)
    p.page.wait_for_timeout(700)
    rate = fps(p)
    print(f"PRESENT {minutes} min later: {rate:.1f} fps")
    return rate


def playing(rate):
    return rate > 40


def away(p):
    """Nothing held: the saving still works, both steps."""
    assert 20 < later(p, 1) < 34, "a minute away: 30"
    assert 5 < later(p, 10) < 13, "ten minutes away: 10"


@pytest.fixture(scope="module")
def pc(qol):
    qol.park_all()
    ctx, p = boot(qol, ME, viewport={"width": VIEW[0], "height": VIEW[1]})
    qol.scene.clear_area(400, 40, r=8)
    qol.con.run(f"tp {ME} 400 {GROUND} 40 0 30")
    p.grab()
    yield p
    ctx.close()
    time.sleep(1.5)


@pytest.fixture
def back(pc):
    """Each test starts with somebody there: a tapped key."""
    pc.page.keyboard.press("Shift")
    pc.page.wait_for_timeout(700)
    assert playing(fps(pc)), "the frame rate of somebody who plays"
    return pc


def test_nobody_there_still_saves_and_a_key_ends_it(back):
    away(back)
    back.page.keyboard.press("Shift")
    back.page.wait_for_timeout(700)
    assert playing(fps(back))


def test_a_held_key(back):
    back.page.keyboard.down("w")                                  # (one event: another key ends a real keyboard's repeats)
    try:
        assert playing(later(back, 1)) and playing(later(back, 10))
    finally:
        back.page.keyboard.up("w")
    away(back)


def test_a_held_mouse_button(back):
    back.page.mouse.down()
    try:
        assert playing(later(back, 1)) and playing(later(back, 10))
    finally:
        back.page.mouse.up()
    away(back)


def test_caps_lock_is_not_somebody(back):
    back.page.keyboard.down("CapsLock")                           # (a Mac says "down" once and "up" when it is switched off again)
    try:
        away(back)
    finally:
        back.page.keyboard.up("CapsLock")


@pytest.fixture
def pad(back):
    back.g.js(STUB)
    p = Pad(back)
    back.page.wait_for_timeout(300)
    yield p
    p.neutral()
    back.g.js("() => { navigator.getGamepads = window.__smpRealPads; }")


@pytest.mark.parametrize("what", ["stick", "stick gently", "trigger", "button"])
def test_a_controller_only(back, pad, what):
    if what.startswith("stick"):
        pad.axes(rx=0.9 if what == "stick" else 0.4)
    else:
        pad.button(RT if what == "trigger" else PAD_A, 0.4 if what == "trigger" else 1)
    back.page.wait_for_timeout(3000)                              # (long enough for the pad's own idea of where it rests)
    assert playing(later(back, 1)) and playing(later(back, 10))
    pad.neutral()
    away(back)


def test_a_drifting_stick_at_rest_is_not_somebody(back, pad):
    pad.axes(lx=0.25, ly=-0.22)                                   # outside the dead zone, and never moving
    back.page.wait_for_timeout(3000)
    away(back)


@pytest.fixture(scope="module")
def phone(qol, pc):
    ctx, p = boot(qol, PHONE, viewport={"width": 844, "height": 390}, is_mobile=True, has_touch=True, device_scale_factor=2)
    yield p, ctx.new_cdp_session(p.page)
    ctx.close()
    time.sleep(1.5)


def finger(cdp, kind, *at):
    cdp.send("Input.dispatchTouchEvent", {"type": kind, "touchPoints": [{"x": at[0], "y": at[1]}] if at else []})


def test_the_names_of_the_top_buttons_leave_the_boss_bars_alone(phone):
    """First, while a new player's names stand (8 s): they hung 6 px under their buttons, on the first bar's text."""
    p, _ = phone
    p.g.js("""() => { const b = document.querySelector('#smp-voice-choice [data-mode=vad]'); if (b) b.click(); }""")
    p.g.wait_until(lambda: p.g.js("() => document.querySelectorAll('.st-top .st-b[data-name]').length") > 3, "the names", 30000)
    p.screenshot("present-names")
    rows, k, down = p.g.js("""() => { const c = document.getElementById('game_frame').getBoundingClientRect(), s = JSON.parse(window.__smpHud).screen;
        return [[...document.querySelectorAll('.st-top .st-b[data-name]')].map(b => { const r = b.getBoundingClientRect(), a = getComputedStyle(b, '::after'),
            i = b.querySelector('svg').getBoundingClientRect(), low = r.bottom - parseFloat(getComputedStyle(b).borderBottomWidth) - parseFloat(a.bottom);
            return [b.dataset.name, low - c.top, low - c.top - parseFloat(a.height) - parseFloat(a.paddingTop) - parseFloat(a.paddingBottom), i.top - c.top, i.bottom - c.top, r.top - c.top]; }),
          s[0] / c.width, s[2]]; }""")
    print("NAMES", rows, k, down)
    for name, low, top, icon_top, icon_low, button in rows:
        assert math.ceil(low * k - 1e-6) <= down + 3, f"{name} ends at {low * k:.1f}, a bar's text starts at {down + 3}"
        assert icon_low <= top + 1.5 and icon_top >= button, f"{name}: the icon stays readable above its name"


def test_a_finger_on_the_glass(phone):
    p, cdp = phone
    finger(cdp, "touchStart", 130, 270)                           # the stick, pushed and then held still
    finger(cdp, "touchMove", 130, 215)
    try:
        assert playing(later(p, 1)) and playing(later(p, 10))
    finally:
        finger(cdp, "touchEnd")
    away(p)
    finger(cdp, "touchStart", 520, 150)                           # a short tap ends it
    finger(cdp, "touchEnd")
    p.page.wait_for_timeout(700)
    assert playing(fps(p))


def test_a_finger_whose_button_vanished_is_gone_when_lifted(phone):
    """The end of a touch goes to the element it began on, also when that is no longer in the page."""
    p, cdp = phone
    p.g.js("""() => { const d = document.createElement('div'); d.style.cssText = 'position:fixed;left:300px;top:150px;width:90px;height:90px;z-index:99999';
        d.addEventListener('touchstart', () => setTimeout(() => d.remove(), 50)); document.body.appendChild(d); }""")
    finger(cdp, "touchStart", 340, 190)
    p.page.wait_for_timeout(300)
    finger(cdp, "touchEnd")
    away(p)
