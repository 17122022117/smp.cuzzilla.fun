"""Chest shops on a phone and with a controller: buying (one tap on the shop, one on Buy 1), the owner stocking from
their own inventory (one tap per stack), with touch
input only and with a gamepad only. Every flow is counted with worker A's full-fingerprint ledger before and after."""
import time

import pytest

from qol_fixtures import GROUND, PLAYERS, VIEW, Driver

from .test_bases import lying
from .test_chest_peek import lookat
from .test_gamepad import A as PAD_A, LT, RT, STUB, Pad
from .test_mailbox_inputs import wake_cursor
from .test_shops import (A, B, HOT, ROWS, SHOP, X, Z, close_dialog, displays, find, inv_count, owner_tap,   # noqa: F401
                         assert_displays_match, place_chest, runs, setup_shop, shops, stock, ux, wait, wait_screen)
from .test_shops_core import conserved, fp, run as core_run, shops as core_shops
from .test_touch_controls import Finger, center, set_screen_taps


def widget_xy(p, label, exact=True):
    w = find(p, (lambda s: s == label) if exact else (lambda s: s.startswith(label)))
    return p.gui_xy(w["x"] + w["w"] / 2, w["y"] + w["h"] / 2)


def face_shop(qol, p):
    import math
    x, y, z = SHOP
    fx, fy, fz = (x - 1.5 if p.name == A else x + 2.5), y, z + 0.5          # owner west, others east (never one spot)
    dx, dy, dz = x + 0.5 - fx, y + 0.5 - (fy + 1.62), z + 0.5 - fz
    yaw = -math.degrees(math.atan2(dx, dz))
    pitch = -math.degrees(math.atan2(dy, math.hypot(dx, dz)))
    qol.con.run(f"tp {p.name} {fx} {fy} {fz} {yaw:.3f} {pitch:.3f}")
    p.page.wait_for_timeout(600)


def sell_shop(qol, pa, logs=64, amount=4, price=2):
    place_chest(qol, pa)
    stock(qol, A, "hotbar.1", "oak_log", logs)
    setup_shop(qol, pa, "sell", sell_slot=1, pay=1, amount=amount, price=price)
    owner_tap(qol, pa, HOT + 1)
    pa.close_any_screen()
    qol.con.run(f"tp {A} {X - 8.5} {GROUND} {Z + 0.5}")


def phone(qol, name, view=VIEW):
    from conftest import Game
    uid = next(u for u, n in PLAYERS if n == name)
    qol.forget(name)
    ctx = qol.browser.new_context(viewport={"width": view[0], "height": view[1]}, is_mobile=True, has_touch=True)
    ctx.add_cookies([qol.stack.cookie(uid)])
    g = Game(ctx.new_page(), qol.stack.base)
    g.open()
    g.wait_until(lambda: g.in_world, f"{name} in the world")
    g.page.wait_for_timeout(2500)
    if g.js("() => !!document.getElementById('smp-voice-choice')"):
        r = g.js("""() => { const b = document.querySelector('#smp-voice-choice [data-mode=vad]').getBoundingClientRect();
            return [b.left + b.width / 2, b.top + b.height / 2]; }""")
        g.page.touchscreen.tap(r[0], r[1])
        g.page.wait_for_timeout(600)
    return ctx, g, Driver(g, name, qol.con), Finger(g)


def test_a_phone_buys_with_two_taps(qol, shops):
    pa, _ = shops
    sell_shop(qol, pa)
    ctx, g, p, f = phone(qol, B)
    try:
        qol.scene.clear_inv(B)
        qol.con.run(f"gamemode survival {B}")
        stock(qol, B, "hotbar.3", "emerald", 6)
        face_shop(qol, p)
        before = fp(qol)
        n = len(g.screens)
        f.tap(*center(g, ".st-use"))                       # tap 1: the shop
        wait_screen(p, "Dialog", n, timeout=40)
        g.page.wait_for_timeout(600)
        p.screenshot("shops-phone-buyer")
        mark = qol.con.mark
        f.tap(*widget_xy(p, "buy 1"))                      # tap 2: Buy 1
        wait(lambda: runs(qol, mark, "BUY"), "the phone's buy")
        assert runs(qol, mark, "BUY")[-1]["ok"], runs(qol, mark)
        assert inv_count(qol, B, "oak_log") == 4 and inv_count(qol, B, "emerald") == 4
        conserved(qol, before)
        find(p, lambda s: s == "buy max (2)")              # the dialog is back with the new numbers
        f.tap(*widget_xy(p, "buy max (2)"))
        wait(lambda: len(runs(qol, mark, "BUY")) == 2, "buy max")
        assert inv_count(qol, B, "oak_log") == 12 and inv_count(qol, B, "emerald") == 0
        conserved(qol, before)
        assert_displays_match(qol)
    finally:
        ctx.close()
        time.sleep(1.5)


def test_the_look_at_panel_stays_out_of_the_way(qol, shops):
    """A shop's terms make a long panel: under the phone's top buttons, never behind them, and gone while a menu is open
    (it lay over the dialog's title and the back button)."""
    pa, _ = shops
    sell_shop(qol, pa)
    ctx, g, p, f = phone(qol, B, (844, 390))
    try:
        face_shop(qol, p)
        wait(lambda: any("Shop" in l for l in lookat(p).get("lines", [])) and lookat(p)["box"], f"the panel: {lookat(p)}")
        x, y, w, h = map(int, lookat(p)["box"].split(","))
        left, bottom = g.js("""() => { const r = document.querySelector('#smp-touch .st-top').getBoundingClientRect();
            return [r.left, r.bottom]; }""")
        right, top = p.gui_xy(x + w, y)
        p.screenshot("shops-phone-panel")
        assert right <= left or top >= bottom, f"the panel (right {right:.0f}, top {top:.0f}) lies behind the buttons (left {left:.0f}, bottom {bottom:.0f})"
        n = len(g.screens)
        f.tap(*center(g, ".st-use"))
        wait_screen(p, "Dialog", n, timeout=40)
        wait(lambda: lookat(p)["box"] == "", f"the panel lies over the dialog: {lookat(p)}")
    finally:
        ctx.close()
        time.sleep(1.5)


def test_a_phone_owner_stocks_with_one_tap_per_stack(qol, shops):
    pa, _ = shops
    sell_shop(qol, pa, logs=1)
    qol.forget(A)
    ctx, g, p, f = phone(qol, A)
    try:
        qol.con.run(f"gamemode survival {A}")
        stock(qol, A, "hotbar.4", "oak_log", 64)
        stock(qol, A, "hotbar.5", "oak_log", 64)
        face_shop(qol, p)
        before = fp(qol)
        n = len(g.screens)
        f.tap(*center(g, ".st-use"))
        wait_screen(p, "ContainerScreen", n, timeout=40)
        assert ux(qol, A)["menu"] == "OWNER"
        for slot in (HOT + 4, HOT + 5):
            mark = qol.con.mark
            f.tap(*p.container_slot_xy(ROWS, slot))
            wait(lambda: runs(qol, mark, "STOCK_IN"), "a stock tap")
            assert runs(qol, mark, "STOCK_IN")[-1]["ok"], runs(qol, mark)
        assert inv_count(qol, A, "oak_log") == 0
        conserved(qol, before)
        assert_displays_match(qol, A)
        p.screenshot("shops-phone-owner")
    finally:
        ctx.close()
        time.sleep(1.5)


def test_a_controller_buys_from_a_shop(qol, shops):
    pa, pb = shops
    sell_shop(qol, pa)
    p = pb
    close_dialog(p)
    p.close_any_screen()
    qol.scene.clear_inv(B)
    stock(qol, B, "hotbar.3", "emerald", 4)                # not the held slot: an empty hand right-clicks
    face_shop(qol, p)
    p.g.js(STUB)
    pad = Pad(p)
    pad.neutral()
    p.page.wait_for_timeout(300)
    try:
        before = fp(qol)
        n = len(p.g.screens)
        pad.tap(LT)                                        # use
        wait_screen(p, "Dialog", n, timeout=40)
        p.page.wait_for_timeout(500)
        assert wake_cursor(pad) is not None, "no controller cursor on the shop dialog"
        mark = qol.con.mark
        pad.steer_to(list(widget_xy(p, "buy 1")))
        p.screenshot("shops-pad-buyer")
        pad.tap(PAD_A)
        wait(lambda: runs(qol, mark, "BUY"), "the controller's buy")
        assert runs(qol, mark, "BUY")[-1]["ok"]
        assert inv_count(qol, B, "oak_log") == 4 and inv_count(qol, B, "emerald") == 2
        conserved(qol, before)
        assert_displays_match(qol)
    finally:
        pad.neutral()
        p.g.js("() => { if (window.__smpRealPads) navigator.getGamepads = window.__smpRealPads; }")
        p.page.wait_for_timeout(200)
        close_dialog(p)
        p.close_any_screen()


def dig_up(qol, p, sid, hold, let_go):
    """The owner holds "dig" on their shop with an empty hand: stocked it stands and says why, empty it comes down, once."""
    qol.con.run(f"gamemode survival {A}")
    qol.scene.clear_inv(A)
    qol.con.run(f"kill @e[type=item,x={X},y={GROUND},z={Z},distance=..40]")
    face_shop(qol, p)
    standing = lambda: qol.con.block(*SHOP)["type"] == "chest"
    before, mark, n = fp(qol), qol.con.mark, len(p.g.screens)
    hold()
    try:
        wait(lambda: [m for m in qol.con.logs("SMPMSG", mark) if m["to"] == A and m["key"] == "shop-break-close-first"], "the reason", timeout=12)
    finally:
        let_go()
    p.page.wait_for_timeout(600)
    assert standing() and p.g.screens[n:] == [], f"holding opened something: {p.g.screens[n:]}"
    conserved(qol, before)
    assert core_run(qol, A, kind="STOCK_OUT", shop=sid, shopSlot=0)["ok"]
    for i in range(9):                                     # (the goods to the bag, so that the hand stays empty)
        qol.con.run(f"item replace entity {A} hotbar.{i} with air")
    before, mark = fp(qol), qol.con.mark
    hold()
    try:
        wait(lambda: not standing(), "the shop comes down", timeout=12)
    finally:
        let_go()
    time.sleep(1.5)
    assert [m for m in qol.con.logs("SMPMSG", mark) if m["to"] == A and m["key"] == "shop-broken"]
    got = sum(inv_count(qol, w, "chest") for w in (A, B))
    ground = lying(qol, X, Z, r=16)
    assert got + sum(i[1] for i in ground if i[0] == "minecraft:chest") == 1, (got, ground)
    assert sum(v["amount"] for v in qol.con.inv(A)["slots"].values() if v["type"].endswith("sign")) == 1
    conserved(qol, before, allowed={"chest": got})


@pytest.mark.parametrize("how", ("button", "screen"))
def test_a_phone_owner_digs_up_their_shop(qol, shops, how):
    pa, _ = shops
    sell_shop(qol, pa, logs=8)
    sid = next(s["id"] for s in core_shops(qol)["shops"] if not s["ended"])
    qol.forget(A)
    ctx, g, p, f = phone(qol, A)
    try:
        if how == "screen":
            set_screen_taps(g, f, True)
        at = center(g, ".st-attack") if how == "button" else (VIEW[0] * 0.7, VIEW[1] * 0.5)
        dig_up(qol, p, sid, lambda: f.start(3, *at), lambda: f.end(3))
        p.screenshot(f"shops-phone-dug-{how}")
    finally:
        ctx.close()
        time.sleep(1.5)


def test_a_controller_owner_digs_up_their_shop(qol, shops):
    pa, _ = shops
    sell_shop(qol, pa, logs=8)
    sid = next(s["id"] for s in core_shops(qol)["shops"] if not s["ended"])
    pa.g.js(STUB)
    pad = Pad(pa)
    pad.neutral()
    pa.page.wait_for_timeout(300)
    try:
        dig_up(qol, pa, sid, lambda: pad.button(RT, 1), lambda: pad.button(RT, 0))
    finally:
        pad.neutral()
        pa.g.js("() => { if (window.__smpRealPads) navigator.getGamepads = window.__smpRealPads; }")
        pa.page.wait_for_timeout(200)
        pa.close_any_screen()


def test_a_mouse_owner_digs_up_their_shop(qol, shops):
    pa, _ = shops
    sell_shop(qol, pa, logs=8)
    sid = next(s["id"] for s in core_shops(qol)["shops"] if not s["ended"])
    pa.grab()
    dig_up(qol, pa, sid, lambda: pa.page.mouse.down(button="left"), lambda: pa.page.mouse.up(button="left"))
