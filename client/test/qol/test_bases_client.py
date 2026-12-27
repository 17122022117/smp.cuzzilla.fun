"""Bases as a player meets them (docs/FRIENDS-BASES-PLAN.md § 3-6): the border while the block is in hand, putting it up,
the menus by mouse, touch and controller, a raid with the mine button held, the hints. What the server decides is in
test_bases.py. SMP_BASE_SHOTS=1 also takes the pictures (border from inside and outside, the menus, a raid).
"""
import os
import time

import pytest

from qol_fixtures import GROUND

from .test_bases import base, bases, held, reset, said
from .test_gamepad import A as PAD_A, LT, RT, STUB, Pad
from .test_mailbox_inputs import wake_cursor
from .test_shops import close_dialog, find, wait, wait_screen
from .test_shops_core import put, sell_shop, shop
from .test_shops_inputs import phone, widget_xy
from .test_touch_controls import center

X, Z = 4000, 4000
A, B, C = "smptester", "smpalt", "smpthird"          # A owns the base, C raids it
AT = (X, GROUND, Z)


@pytest.fixture
def home(qol):
    pa = qol.player(A)
    pc = qol.player(C)
    reset(qol)
    qol.scene.clear_area(X, Z, r=12)
    for n in (A, C):
        close_dialog(qol.player(n))
        qol.player(n).close_any_screen()
        qol.scene.clear_inv(n)
        qol.con.food(n, 20)
        qol.con.run(f"gamemode survival {n}")
        qol.con.test("hints", n)
    qol.con.run(f"tp {C} {X + 8}.5 {GROUND} {Z + 8}.5")
    yield pa, pc
    for n in (A, C):
        close_dialog(qol.player(n))
        qol.player(n).close_any_screen()
    reset(qol)


def border(qol, who):
    return qol.con.test("state", "base-border", who)


def in_hand(qol, p, level=0):
    qol.scene.clear_inv(p.name)
    qol.con.test("state", "base-item", p.name, level)
    time.sleep(0.3)


def put_up(qol, p, level=0):
    in_hand(qol, p, level)
    p.aim(X - 2, GROUND, Z, at=(X, GROUND - 1, Z), dy=0.95)
    p.use()
    wait(lambda: base(qol, p.name), "the base block")
    time.sleep(1.6)                                   # (the click that put it up doesn't open it)


def pages(qol, mark, who):
    return [e["page"] for e in qol.con.logs("SMPBASE", mark) if e["event"] == "menu" and e["player"] == who]


def open_menu(qol, p, east=False):
    p.aim(X + (2 if east else -2), GROUND, Z, at=AT)
    n = len(p.g.screens)
    p.use()
    wait_screen(p, "Dialog", n, timeout=40)
    p.page.wait_for_timeout(400)


def press(p, label, exact=False):
    p.click(widget_xy(p, label, exact=exact))


def test_holding_the_block_shows_the_border_and_a_click_puts_it_up(qol, home):
    pa, pc = home
    in_hand(qol, pa)
    pa.aim(X - 2, GROUND, Z, at=(X, GROUND - 1, Z), dy=0.95)
    b = wait(lambda: (s := border(qol, A))["shown"] and s, "the border shows by itself")
    assert (b["x"], b["z"], b["radius"], b["bad"], b["parts"]) == (X, Z, 48, False, 12), b
    assert not border(qol, C)["shown"], "only for the one who holds it"
    if os.environ.get("SMP_BASE_SHOTS"):
        qol.con.run(f"tp {A} {X - 1.5} {GROUND} {Z + 0.5} 200 8")
        pa.page.wait_for_timeout(2500)
        pa.screenshot("base-border-holding")
        pa.aim(X - 2, GROUND, Z, at=(X, GROUND - 1, Z), dy=0.95)
        wait(lambda: border(qol, A).get("x") == X, "back where it was")
    pa.key("2")
    wait(lambda: not border(qol, A)["shown"], "another item in hand: gone")
    pa.key("1")
    wait(lambda: border(qol, A)["shown"], "and back")
    mark = qol.con.mark
    pa.use()
    wait(lambda: base(qol, A), "one click")
    assert "base-placed" in said(qol, mark, A) and "hint-base-placed" in said(qol, mark, A)
    assert held(qol, A, "bedrock") == 0
    assert not border(qol, A)["held"], "the new base's border stays a while"
    # too close to somebody else's: red, and why
    qol.scene.clear_inv(A)
    in_hand(qol, pc)
    mark = qol.con.mark
    pc.aim(X + 6, GROUND, Z, at=(X + 8, GROUND - 1, Z), dy=0.95)
    b = wait(lambda: (s := border(qol, C))["shown"] and s["bad"] and s, "a red border")
    wait(lambda: "base-overlap" in said(qol, mark, C), "and the reason")
    if os.environ.get("SMP_BASE_SHOTS"):
        qol.con.run(f"tp {C} {X + 8.5} {GROUND} {Z + 8.5} 200 8")
        pc.page.wait_for_timeout(2500)
        pc.screenshot("base-border-refused")


def test_the_menu_by_mouse(qol, home):
    pa, pc = home
    at = (X + 5, GROUND, Z + 3)
    qol.con.run(f"tp {C} {X + 5}.5 {GROUND} {Z + 5}.5")
    sid = sell_shop(qol, C, at, stock=8)
    qol.con.run(f"tp {C} {X + 30}.5 {GROUND} {Z + 30}.5")
    put_up(qol, pa)
    put(qol, A, "inventory.4", "diamond", 20)
    open_menu(qol, pa)
    pa.screenshot("base-menu")
    press(pa, "strangers' shops and mailboxes")
    find(pa, lambda s: s.startswith("shop: "))
    pa.page.wait_for_timeout(400)
    pa.screenshot("base-menu-strangers")
    press(pa, "shop: ")
    find(pa, lambda s: s == "send it back")
    pa.page.wait_for_timeout(400)
    pa.screenshot("base-menu-sendback")
    mark = qol.con.mark
    press(pa, "send it back", exact=True)          # (the title starts the same)
    wait(lambda: shop(qol, sid)["evicted"], "the shop went back")
    assert "shops-ux-note-sentback" in said(qol, mark, C) and "base-sentback" in said(qol, mark, A)
    find(pa, lambda s: s == "back")
    pa.page.wait_for_timeout(400)
    press(pa, "back")
    press(pa, "make it 129")
    find(pa, lambda s: s.startswith("pay 16"))
    pa.page.wait_for_timeout(400)
    pa.screenshot("base-menu-upgrade")
    press(pa, "pay 16")
    wait(lambda: base(qol, A)["radius"] == 64, "bigger")
    assert held(qol, A, "diamond") == 4
    wait(lambda: border(qol, A).get("radius") == 64, "its new border")
    # with the next price in hand a right-click is about growing
    put(qol, A, "hotbar.0", "netherite_ingot", 4)
    mark = qol.con.mark
    open_menu(qol, pa)
    assert pages(qol, mark, A) == ["grow"]
    press(pa, "back")
    press(pa, "take it down")
    find(pa, lambda s: s == "back")
    pa.page.wait_for_timeout(400)
    press(pa, "take it down", exact=True)
    wait(lambda: base(qol, A) is None, "down")
    assert held(qol, A, "bedrock") == 1 and held(qol, A, "netherite_ingot") == 4


def test_a_stranger_gets_one_line_a_friend_the_border(qol, home):
    pa, pc = home
    put_up(qol, pa)
    qol.scene.clear_inv(C)
    pc.aim(X + 2, GROUND, Z, at=AT)
    mark = qol.con.mark
    pc.use()
    wait(lambda: "base-theirs" in said(qol, mark, C), "one line")
    assert pages(qol, mark, C) == []
    qol.con.test("state", "friends-make", A, C)
    open_menu(qol, pc, east=True)
    assert pages(qol, mark, C) == ["friend"]
    pc.screenshot("base-menu-friend")
    press(pc, "show the border")
    wait(lambda: border(qol, C)["shown"], "the border for a friend")


def test_the_menu_on_a_phone(qol, home):
    pa, pc = home
    put_up(qol, pa)
    ctx, g, p, f = phone(qol, A, (844, 390))
    try:
        qol.scene.clear_inv(A)
        put(qol, A, "inventory.4", "diamond", 20)
        qol.con.run(f"tp {A} {X - 2}.5 {GROUND} {Z}.5 -90 32")
        p.page.wait_for_timeout(800)
        n = len(g.screens)
        f.tap(*center(g, ".st-use"))
        wait_screen(p, "Dialog", n, timeout=40)
        p.page.wait_for_timeout(600)
        p.screenshot("base-phone-menu")
        f.tap(*widget_xy(p, "make it 129", exact=False))
        find(p, lambda s: s.startswith("pay 16"))
        p.page.wait_for_timeout(500)
        p.screenshot("base-phone-upgrade")
        f.tap(*widget_xy(p, "pay 16", exact=False))
        wait(lambda: base(qol, A)["radius"] == 64, "paid with a tap")
        assert held(qol, A, "diamond") == 4
        qol.con.test("state", "base-down", A)
        qol.con.run(f"item replace entity {A} hotbar.0 with air")
        qol.scene.clear_inv(A)
        qol.con.test("state", "base-item", A, 0)
        p.page.wait_for_timeout(1200)
        qol.con.run(f"tp {A} {X - 2}.5 {GROUND} {Z}.5 -90 38")
        p.page.wait_for_timeout(1200)
        assert border(qol, A)["shown"]
        p.screenshot("base-phone-border")
        f.tap(*center(g, ".st-use"))
        wait(lambda: base(qol, A), "put up with a tap")
    finally:
        ctx.close()
        time.sleep(1.5)


def test_the_menu_with_a_controller(qol, home):
    pa, pc = home
    p = pa
    put_up(qol, p)
    qol.scene.clear_inv(A)
    qol.con.run(f"item replace entity {A} inventory.4 with diamond 20")
    p.aim(X - 2, GROUND, Z, at=AT)
    p.g.js(STUB)
    pad = Pad(p)
    pad.neutral()
    p.page.wait_for_timeout(300)
    try:
        n = len(p.g.screens)
        pad.tap(LT)
        wait_screen(p, "Dialog", n, timeout=40)
        p.page.wait_for_timeout(500)
        assert wake_cursor(pad) is not None, "no controller cursor on the base menu"
        pad.steer_to(list(widget_xy(p, "make it 129", exact=False)))
        pad.tap(PAD_A)
        find(p, lambda s: s.startswith("pay 16"))
        p.page.wait_for_timeout(500)
        wake_cursor(pad)
        pad.steer_to(list(widget_xy(p, "pay 16", exact=False)))
        pad.tap(PAD_A)
        wait(lambda: base(qol, A)["radius"] == 64, "paid with the controller")
    finally:
        pad.neutral()
        p.g.js("() => { if (window.__smpRealPads) navigator.getGamepads = window.__smpRealPads; }")
        p.page.wait_for_timeout(200)


def test_a_raid_with_the_button_held(qol, home):
    pa, pc = home
    put_up(qol, pa)
    qol.scene.clear_inv(A)
    qol.con.run(f"tp {A} {X}.5 {GROUND} {Z + 6}.5 180 20")
    qol.scene.clear_inv(C)
    pc.aim(X + 2, GROUND, Z, at=AT)
    with qol.override({"bases.raid.minutes": 0.25}):               # 15 s
        mark = qol.con.mark
        pc.grab()
        pc.page.mouse.down(button="left")
        try:
            wait(lambda: (bases(qol)[A]["raid"] or {}).get("progress", 0) > 0.5, "half way with the button held", 30)
            pc.screenshot("base-raid")
            pa.screenshot("base-raid-owner")
            assert "base-alarm" in said(qol, mark, A) and "hint-base-raid" in said(qol, mark, C)
            wait(lambda: base(qol, A) is None, "it fell", 30)
        finally:
            pc.page.mouse.up(button="left")
    pa.page.wait_for_timeout(500)
    pa.screenshot("base-fell")
    wait(lambda: held(qol, A, "bedrock") == 1, "its owner has it again")
    assert held(qol, C, "bedrock") == 0


HELD = {"bases.raid.minutes": 0.15}                    # 9 s


def test_a_raid_with_the_attack_button_on_a_phone(qol, home):
    pa, pc = home
    put_up(qol, pa)
    qol.scene.clear_inv(A)
    qol.con.run(f"tp {A} {X}.5 {GROUND} {Z + 6}.5 180 20")
    ctx, g, p, f = phone(qol, C, (844, 390))
    try:
        qol.scene.clear_inv(C)
        qol.con.run(f"tp {C} {X - 2}.5 {GROUND} {Z}.5 -90 32")
        p.page.wait_for_timeout(1500)
        with qol.override(HELD):
            x, y = center(g, ".st-attack")
            f.start(1, x, y)
            try:
                wait(lambda: (bases(qol)[A]["raid"] or {}).get("progress", 0) > 0.4, "a finger on attack raids", 30)
                p.screenshot("base-phone-raid")
            finally:
                f.end(1)
            time.sleep(1)
            r = bases(qol)[A]["raid"]["progress"]
            time.sleep(2)
            assert bases(qol)[A]["raid"]["progress"] == r and base(qol, A), "letting go stops it"
            f.start(1, x, y)
            try:
                wait(lambda: base(qol, A) is None, "it fell", 30)
            finally:
                f.end(1)
    finally:
        ctx.close()
        time.sleep(1.5)
    wait(lambda: held(qol, A, "bedrock") == 1, "its owner has it again")


def test_a_raid_with_the_right_trigger(qol, home):
    pa, pc = home
    put_up(qol, pa)
    qol.scene.clear_inv(A)
    qol.con.run(f"tp {A} {X}.5 {GROUND} {Z + 6}.5 180 20")
    pc.aim(X + 2, GROUND, Z, at=AT)
    pc.g.js(STUB)
    pad = Pad(pc)
    pad.neutral()
    pc.page.wait_for_timeout(300)
    try:
        with qol.override(HELD):
            pad.button(RT, 1)
            wait(lambda: (bases(qol)[A]["raid"] or {}).get("progress", 0) > 0.4, "the trigger raids", 30)
            pc.screenshot("base-pad-raid")
            pad.button(RT, 0)
            time.sleep(1)
            r = bases(qol)[A]["raid"]["progress"]
            time.sleep(2)
            assert bases(qol)[A]["raid"]["progress"] == r and base(qol, A), "letting go stops it"
            pad.button(RT, 1)
            wait(lambda: base(qol, A) is None, "it fell", 30)
    finally:
        pad.neutral()
        pc.g.js("() => { if (window.__smpRealPads) navigator.getGamepads = window.__smpRealPads; }")
        pc.page.wait_for_timeout(200)
    wait(lambda: held(qol, A, "bedrock") == 1, "its owner has it again")


def test_the_hint_next_to_your_bed_comes_once(qol, home):
    pa, _ = home
    qol.con.run(f"spawnpoint {A} {X + 5} {GROUND} {Z}")
    qol.con.run(f"tp {A} {X}.5 {GROUND} {Z}.5")
    time.sleep(0.5)
    with qol.override({"bases.hint-after-minutes": 0}):
        mark = qol.con.mark
        qol.con.test("state", "base-hint", A)
        qol.con.test("state", "base-hint", A)
        wait(lambda: "hint-base" in said(qol, mark, A), "the hint", 30)      # (hints queue, 3 s each)
        time.sleep(7)                                      # a second one would have had its turn by now
        assert said(qol, mark, A).count("hint-base") == 1


@pytest.mark.skipif(not os.environ.get("SMP_BASE_SHOTS"), reason="pictures only")
def test_pictures_of_the_border(qol, home):
    pa, pc = home
    qol.con.run("time set 6000")
    put_up(qol, pa)
    qol.con.run(f"gamemode creative {A}")
    open_menu(qol, pa)
    press(pa, "show the border")
    pa.page.wait_for_timeout(500)
    for name, x, y, z, yaw, pitch in (("inside", X + 12, GROUND + 6, Z - 22, 205, 8), ("wall", X + 40, GROUND, Z, -70, 5),
                                      ("corner", X + 58, GROUND + 14, Z + 58, 135, 18), ("block", X - 2, GROUND, Z + 2, -135, 30)):
        qol.con.run(f"setblock {x} {y - 1} {z} barrier")
        qol.con.run(f"tp {A} {x}.5 {y} {z}.5 {yaw} {pitch}")
        pa.page.wait_for_timeout(2500)
        pa.screenshot(f"base-border-{name}")
        qol.con.run(f"setblock {x} {y - 1} {z} {'grass_block' if y == GROUND else 'air'}")
    qol.con.run(f"gamemode survival {A}")
