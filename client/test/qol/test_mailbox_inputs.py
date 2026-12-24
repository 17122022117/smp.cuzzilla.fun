"""Mailboxes on a phone and with a controller (skeptic round, 2026-12-21): the whole sender flow (right-click, the letter
dialog, the parcel screen, Send) with touch input only, and with a gamepad only."""
import time

import pytest

from qol_fixtures import GROUND, PLAYERS, VIEW, Driver

from .test_gamepad import A as PAD_A, LT, STUB, Pad
from .test_mailbox import (A, B, BOX, P_HOT, P_ROWS, SEND, X, Z, close_dialog, cursor, dialog_xy, events, inv_count, mail,
                           place_box, stock, wait_screen)
from .test_touch_controls import Finger, center


@pytest.fixture
def box(qol):
    pa = qol.player(A)
    qol.con.test("reset", "mailboxes")
    qol.scene.clear_area(X, Z, r=10)
    pa.close_any_screen()
    qol.con.run(f"gamemode survival {A}")
    place_box(qol, pa)
    qol.con.run(f"tp {A} {X - 30.5} {GROUND} {Z + 0.5}")
    yield pa
    qol.con.test("reset", "mailboxes")


def stand(qol, p):
    """`p` in front of the mailbox (east of it), looking at it, without touching the mouse."""
    import math
    x, y, z = BOX
    fx, fy, fz = x + 2.5, y, z + 0.5
    dx, dy, dz = x + 0.5 - fx, y + 0.5 - (fy + 1.62), z + 0.5 - fz
    yaw = -math.degrees(math.atan2(dx, dz))
    pitch = -math.degrees(math.atan2(dy, math.hypot(dx, dz)))
    qol.con.run(f"tp {p.name} {fx} {fy} {fz} {yaw:.3f} {pitch:.3f}")
    p.page.wait_for_timeout(600)


def test_a_phone_sends_a_letter_and_items(qol, box):
    from conftest import Game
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
        qol.scene.clear_inv(B)
        qol.con.run(f"gamemode survival {B}")
        stock(qol, B, "hotbar.0", "diamond", 6)
        stand(qol, p)
        n = len(g.screens)
        mark = qol.con.mark
        f.tap(*center(g, ".st-use"))
        wait_screen(p, "Dialog", n, timeout=40)
        assert events(qol, mark, "dialog")
        g.page.wait_for_timeout(600)
        p.screenshot("sk-sm-phone-dialog")
        # the letter: tap the box, bring the phone keyboard up with the touch layer's keyboard button, type
        f.tap(*dialog_xy(p, 0, "box"))
        g.page.wait_for_timeout(300)
        f.tap(*center(g, ".st-kb"))
        g.page.wait_for_timeout(400)
        g.page.keyboard.type("from my phone", delay=40)
        g.page.wait_for_timeout(500)
        p.screenshot("sk-sm-phone-dialog-typed")
        n = len(g.screens)
        f.tap(*dialog_xy(p, 0, "items"))
        wait_screen(p, "ContainerScreen", n)
        g.page.wait_for_timeout(600)
        assert mail(qol, B)["parcel"] == "from my phone", mail(qol, B)
        # the parcel: tap the stack, tap a parcel slot, tap Send
        f.tap(*p.container_slot_xy(P_ROWS, P_HOT))
        g.page.wait_for_timeout(500)
        assert cursor(qol, B) == "diamond", qol.con.inv(B)
        f.tap(*p.container_slot_xy(P_ROWS, 0))
        g.page.wait_for_timeout(500)
        assert cursor(qol, B) is None, qol.con.inv(B)
        p.screenshot("sk-sm-phone-parcel")
        mark = qol.con.mark
        f.tap(*p.container_slot_xy(P_ROWS, SEND))
        deadline = time.time() + 8
        while time.time() < deadline and not events(qol, mark, "sent"):
            time.sleep(0.2)
        sent = events(qol, mark, "sent")
        assert len(sent) == 1 and sent[0]["items"] == 6 and sent[0]["letter"], qol.con.logs("SMPMAIL", mark)
        assert inv_count(qol, B, "diamond") == 0
        g.page.wait_for_timeout(600)
        assert g.screens[-1] == "-", g.screens[-4:]
    finally:
        ctx.close()
        time.sleep(1.5)


def wake_cursor(pad):
    """The drawn cursor of a NEW screen shows once the pad is used on it (SmpGamepad: screenMode). The button that opened
    the screen counts only while still held when the screen arrives: with a slow, software-drawn client (a weak GPU's
    canvas) the server's answer comes after the release. A player then just moves the stick, so does this: a short nudge
    when the cursor is hidden (steer_to puts it where it has to go afterwards)."""
    c = pad.cursor()
    for _ in range(3):
        if c is not None:
            return c
        pad.axes(lx=0.6)
        pad.p.page.wait_for_timeout(150)
        pad.axes()
        pad.p.page.wait_for_timeout(350)
        c = pad.cursor()
    return c


def test_a_controller_sends_items(qol, box):
    p = qol.player(B)
    close_dialog(p)
    p.close_any_screen()
    qol.scene.clear_inv(B)
    qol.con.run(f"gamemode survival {B}")
    stock(qol, B, "hotbar.3", "emerald", 4)                # not the held slot: an empty hand right-clicks
    p.aim(X + 2, GROUND, Z, at=BOX, dy=0.5)
    p.g.js(STUB)
    pad = Pad(p)
    pad.neutral()
    p.page.wait_for_timeout(300)
    try:
        n = len(p.g.screens)
        mark = qol.con.mark
        pad.tap(LT)                                        # use
        wait_screen(p, "Dialog", n, timeout=40)
        assert events(qol, mark, "dialog")
        p.page.wait_for_timeout(500)
        assert wake_cursor(pad) is not None, "no controller cursor on the letter dialog"
        n = len(p.g.screens)
        pad.steer_to(list(dialog_xy(p, 0, "items")))
        p.screenshot("sk-sm-pad-dialog")
        pad.tap(PAD_A)
        wait_screen(p, "ContainerScreen", n)
        p.page.wait_for_timeout(600)
        assert wake_cursor(pad) is not None, "no controller cursor on the parcel screen"
        pad.steer_to(list(p.container_slot_xy(P_ROWS, P_HOT + 3)))
        pad.tap(PAD_A)
        p.page.wait_for_timeout(400)
        assert cursor(qol, B) == "emerald", qol.con.inv(B)
        pad.steer_to(list(p.container_slot_xy(P_ROWS, 0)))
        pad.tap(PAD_A)
        p.page.wait_for_timeout(400)
        assert cursor(qol, B) is None, qol.con.inv(B)
        mark = qol.con.mark
        pad.steer_to(list(p.container_slot_xy(P_ROWS, SEND)))
        p.screenshot("sk-sm-pad-parcel")
        pad.tap(PAD_A)
        deadline = time.time() + 8
        while time.time() < deadline and not events(qol, mark, "sent"):
            time.sleep(0.2)
        sent = events(qol, mark, "sent")
        assert len(sent) == 1 and sent[0]["items"] == 4, qol.con.logs("SMPMAIL", mark)
        assert inv_count(qol, B, "emerald") == 0
    finally:
        pad.neutral()
        p.g.js("() => { if (window.__smpRealPads) navigator.getGamepads = window.__smpRealPads; }")
        p.page.wait_for_timeout(200)
        close_dialog(p)
        p.close_any_screen()
