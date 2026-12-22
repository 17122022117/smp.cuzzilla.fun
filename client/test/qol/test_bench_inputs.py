"""The Gunsmith's Bench and the attachment menu on a phone and with a controller (hard-test phase, skeptic "sx").
The bench acts only on LEFT / RIGHT / SHIFT clicks since the double-click fix (GunsmithRules.makes): a phone's tap and a
controller's A press must be one of those, or nobody on a phone or a pad could make a part, a gun or fit an attachment.
The server's own click log (SMPCLICK) says which click type each input really sends."""
import math
import time

import pytest

from conftest import Game
from qol_fixtures import GROUND, PLAYERS, VIEW, Driver

from .test_gamepad import A as PAD_A, LT, STUB, Pad
from .test_touch_controls import Finger, center

B = PLAYERS[1][1]
X, Z = 880, 520
BENCH = (X, GROUND, Z + 2)


def slot_xy(p, slot, h):
    return p.screen_xy(8 + (slot % 9) * 18, 18 + (slot // 9) * 18, h=h)


def made(qol, mark):
    return [l["item"] for l in qol.con.logs("SMPGUNSMITH", mark) if l["event"] == "made"]


def clicks(qol, mark):
    return [(l["raw"], l["click"]) for l in qol.con.logs("SMPCLICK", mark) if l["player"] == B]


def wait_for(cond, what, timeout=10):
    deadline = time.time() + timeout
    while not (v := cond()):
        assert time.time() < deadline, what() if callable(what) else what
        time.sleep(0.2)
    return v


def wait_screen(p, part, n, timeout=30):
    wait_for(lambda: any(part in s for s in p.g.screens[n:]), lambda: f"no {part} screen: {p.g.screens[-6:]}", timeout)


def setup(qol):
    """B in front of the bench, looking at it, an M4 in hand (slot 0), the materials for a barrel and a grip."""
    qol.scene.clear_area(X, Z, r=6)
    qol.scene.clear_inv(B)
    qol.con.run(f"gamemode survival {B}")
    qol.con.test("state", "gun-bench-at", f"{X} {GROUND} {Z + 2}")
    assert qol.con.test("state", "gun-give", f"{B} m4a1")["given"]
    qol.scene.give(B, "iron_ingot", 5)                  # barrel 4 + grip 1
    qol.scene.give(B, "oak_planks", 2)                  # grip
    dy, dz = GROUND + 0.5 - (GROUND + 1.62), 2.0
    qol.con.run(f"tp {B} {X + 0.5} {GROUND} {Z + 0.5} 0 {-math.degrees(math.atan2(dy, dz)):.3f}")
    time.sleep(0.8)


def bench_flow(qol, p, press, shot):
    """With the bench menu open: make a barrel, then Attachments -> Grip -> the first grip. `press(xy)` is the input."""
    mark = qol.con.mark
    press(slot_xy(p, 0, 222))                                         # barrel
    wait_for(lambda: made(qol, mark) == ["part:barrel"], lambda: f"a barrel: made {made(qol, mark)}, clicks {clicks(qol, mark)}")
    p.page.wait_for_timeout(700)
    assert made(qol, mark) == ["part:barrel"], f"one press, one barrel: {made(qol, mark)} {clicks(qol, mark)}"
    n = len(p.g.screens)
    press(slot_xy(p, 6, 222))                                         # Attachments (the gun in hand)
    p.page.wait_for_timeout(900)
    press(slot_xy(p, 12, 168))                                        # overview (3 rows): Grip
    p.page.wait_for_timeout(900)
    p.screenshot(shot)
    press(slot_xy(p, 9, 222))                                         # the list (6 rows): the first grip
    wait_for(lambda: qol.con.logs("SMPATTACH", mark), lambda: f"no attachment fitted: clicks {clicks(qol, mark)}")
    assert qol.con.logs("SMPATTACH", mark)[-1]["now"].startswith("grip="), qol.con.logs("SMPATTACH", mark)
    kinds = {c for _, c in clicks(qol, mark)}
    assert kinds <= {"LEFT", "RIGHT", "SHIFT_LEFT", "SHIFT_RIGHT", "DOUBLE_CLICK"}, f"click types this input sends: {kinds}"
    slots = {v["type"]: v["amount"] for v in qol.con.inv(B)["slots"].values()}
    assert slots == {"carrot_on_a_stick": 1, "iron_nugget": 1}, f"the gun + the barrel; 5 iron and 2 planks paid: {slots}"


def test_a_phone_makes_a_part_and_fits_an_attachment(qol):
    uid = next(u for u, n in PLAYERS if n == B)
    qol.forget(B)                                          # its desktop browser: this phone takes the session
    ctx = qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]}, is_mobile=True, has_touch=True)
    try:
        ctx.add_cookies([qol.stack.cookie(uid)])
        g = Game(ctx.new_page(), qol.stack.base)
        g.open()
        g.wait_until(lambda: g.in_world, f"{B} in the world")
        g.page.wait_for_timeout(2500)
        if g.js("() => !!document.getElementById('smp-voice-choice')"):       # first time on a phone: the voice question
            r = g.js("""() => { const b = document.querySelector('#smp-voice-choice [data-mode=vad]').getBoundingClientRect();
                return [b.left + b.width / 2, b.top + b.height / 2]; }""")
            g.page.touchscreen.tap(r[0], r[1])
            g.page.wait_for_timeout(600)
        p = Driver(g, B, qol.con)
        f = Finger(g)
        setup(qol)
        g.page.wait_for_timeout(1500)
        n = len(g.screens)
        f.tap(*center(g, ".st-use"))
        wait_screen(p, "ContainerScreen", n, timeout=40)
        g.page.wait_for_timeout(700)
        p.screenshot("sk-sx-phone-bench")
        bench_flow(qol, p, lambda xy: f.tap(*xy), "sk-sx-phone-grips")
    finally:
        ctx.close()
        time.sleep(1.5)


def test_a_controller_makes_a_part_and_fits_an_attachment(qol):
    p = qol.player(B)
    p.close_any_screen()
    setup(qol)
    p.g.js(STUB)
    pad = Pad(p)
    pad.neutral()
    p.page.wait_for_timeout(1200)
    try:
        n = len(p.g.screens)
        pad.tap(LT)                                        # use
        wait_screen(p, "ContainerScreen", n, timeout=40)
        p.page.wait_for_timeout(700)
        assert pad.cursor() is not None, "no controller cursor on the bench menu"
        p.screenshot("sk-sx-pad-bench")

        def press(xy):
            pad.steer_to(list(xy))
            pad.tap(PAD_A)

        bench_flow(qol, p, press, "sk-sx-pad-grips")
    finally:
        pad.neutral()
        p.g.js("() => { if (window.__smpRealPads) navigator.getGamepads = window.__smpRealPads; }")
        p.page.wait_for_timeout(200)
        p.close_any_screen()
