"""The "Save build" window on the plot server (docs/PLOTWORLD-PLAN.md § 5) in a real browser, with a mouse, on a phone and with
a controller: each opens it its own way, gives a name or none, and the save starts under that name.

Pictures go to $SMP_SHOTS when it is set.
"""
from __future__ import annotations

import os
import time

import pytest

from conftest import Game
from fingers import Finger
from plotstack import G
from qol.test_gamepad import A as PAD_A, B as PAD_B, LT, STUB, Pad
from qol.test_mailbox_inputs import wake_cursor
from qol.test_shops import find
from qol.test_touch_controls import center
from qol_fixtures import VIEW, Driver
from test_plots_page import NAME, s, shot  # noqa: F401 (s: the plot server asleep behind the real gateway)

pytestmark = pytest.mark.skipif(os.environ.get("SMP_SKIP_SERVER") == "1", reason="SMP_SKIP_SERVER=1")


def enter(browser, s, **how):
    ctx = browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]}, **how)
    ctx.add_cookies([s.cookie()])
    g = Game(ctx.new_page(), s.base)
    g.open("/plots/")
    g.wait_until(lambda: g.in_world, "being on the plot server", 400000)
    g.page.wait_for_timeout(2500)
    if g.js("() => !!document.getElementById('smp-voice-choice')"):       # first time on a phone: the voice question
        g.page.touchscreen.tap(*center(g, "#smp-voice-choice [data-mode=vad]"))
        g.page.wait_for_timeout(600)
    s.console.clock(11)                                                   # the ten seconds between two saves
    s.console.run(f"item replace entity {NAME} hotbar.0 with wooden_axe")
    s.console.run(f"tp {NAME} 40.5 {G + 1} 40.5 0 60")
    g.page.wait_for_timeout(800)
    return ctx, g, Driver(g, NAME, s.console)


def mark_box(s):
    s.console.test("state", "build-corners", NAME, 38, G, 41, 44, G + 2, 47)


def until(p, cond, what, timeout=15):
    end = time.time() + timeout
    while time.time() < end:
        got = cond()
        if got:
            return got
        p.page.wait_for_timeout(100)
    shot(p.g, "save-fail")
    raise AssertionError(f"waited {timeout} s for {what}; screens {p.g.screens[-5:]}")


def asked(s, mark):
    return [e for e in s.console.logs("SMPBUILD", mark) if e["event"] == "ask"]


def window(s, p, mark, picture):
    until(p, lambda: asked(s, mark), "the server opening the window")
    until(p, lambda: "Dialog" in (p.g.screens or ["-"])[-1], "the window")
    find(p, lambda l: l == "save build")
    p.page.wait_for_timeout(500)
    shot(p.g, picture)


def button_xy(p, label):
    w = find(p, lambda l: l == label)
    return p.gui_xy(w["x"] + w["w"] / 2, w["y"] + w["h"] / 2)


def box_xy(p):
    """Inside the name's text box: 20 high, a little above the buttons (the widget called "name" is only its caption)."""
    w = find(p, lambda l: l == "save build")
    return p.gui_xy(w["x"] + w["w"] / 2, w["y"] - 21)


def saved_as(s, p, mark, name):
    line = until(p, lambda: [m["plain"] for m in s.console.logs("SMPMSG", mark) if m["to"] == NAME and m["key"] == "build-saving"], "the save")
    assert name in line[0], line
    until(p, lambda: p.g.screens[-1] == "-", "being back in the world")


def test_a_mouse_clicks_the_button_in_the_chat(browser, s):
    ctx, g, p = enter(browser, s)
    try:
        p.grab()
        mark = s.console.mark
        mark_box(s)
        g.page.wait_for_timeout(600)
        g.page.keyboard.press("t")
        g.page.wait_for_timeout(700)
        shot(g, "save-1-line")
        _, _, _, gh = p.gui()
        # the last chat line, its button at the end: looked for from the left, a click on the plain text does nothing
        for gx in range(100, 320, 12):
            p.page.mouse.click(*p.gui_xy(gx, gh - 44))
            p.page.wait_for_timeout(250)
            if asked(s, mark):
                break
        window(s, p, mark, "save-2-window")
        p.click(box_xy(p))
        g.page.keyboard.type("Small Shed", delay=30)
        g.page.wait_for_timeout(300)
        shot(g, "save-3-typed")
        p.click(button_xy(p, "save build"))
        saved_as(s, p, mark, "Small Shed")
    finally:
        ctx.close()


def test_a_phone_sneaks_and_presses_use(browser, s):
    ctx, g, p = enter(browser, s, is_mobile=True, has_touch=True)
    try:
        f = Finger(g)
        mark_box(s)
        mark = s.console.mark
        f.tap(*center(g, ".st-sneak"))
        g.page.wait_for_timeout(400)
        f.tap(*center(g, ".st-use"))
        window(s, p, mark, "save-4-phone")
        f.tap(*button_xy(p, "save build"))                       # no name: nobody has to type on a phone
        saved_as(s, p, mark, "my build")
    finally:
        ctx.close()


def test_a_controller_holds_b_and_presses_lt(browser, s):
    ctx, g, p = enter(browser, s)
    try:
        p.grab()
        g.js(STUB)
        pad = Pad(p)
        pad.neutral()
        mark_box(s)
        mark = s.console.mark
        pad.button(PAD_B, 1)
        g.page.wait_for_timeout(400)
        pad.tap(LT)
        pad.button(PAD_B, 0)
        window(s, p, mark, "save-5-pad")
        assert wake_cursor(pad) is not None, "no controller cursor on the window"
        pad.steer_to(button_xy(p, "save build"))
        pad.tap(PAD_A)
        saved_as(s, p, mark, "my build")
    finally:
        ctx.close()
