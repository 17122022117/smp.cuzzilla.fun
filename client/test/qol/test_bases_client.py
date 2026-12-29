"""Bases as a player meets them (docs/FRIENDS-BASES-PLAN.md § 3-6): the border while the block is in hand, putting it up,
the menus by mouse, touch and controller, a raid with the mine button held, the hints. What the server decides is in
test_bases.py. SMP_BASE_SHOTS=1 also takes the pictures (border from inside and outside, the menus, a raid).
"""
import json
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
GENERIC = 22                                          # the plain panel (core/LiveMenus)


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
        qol.con.test("state", "card", n, "new")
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


def wait_card(qol, p, card, seconds=4):
    """The how-it-works card, if this player gets it now (once ever)."""
    end = time.time() + seconds
    while time.time() < end:
        if qol.con.test("state", "card", p.name)["open"] == card:
            p.page.wait_for_timeout(600)
            return True
        time.sleep(0.2)
    return False


def put_up(qol, p, level=0):
    in_hand(qol, p, level)
    p.aim(X - 2, GROUND, Z, at=(X, GROUND - 1, Z), dy=0.95)
    p.use()
    wait(lambda: base(qol, p.name), "the base block")
    # (a new player's card; never while the last test's fight is still warm, so it can take its time)
    if wait_card(qol, p, "base", 25):
        close_dialog(p)
    time.sleep(1.6)                                   # (the click that put it up doesn't open it)


def pages(qol, mark, who):
    return [e["page"] for e in qol.con.logs("SMPBASE", mark) if e["event"] == "menu" and e["player"] == who]


def open_menu(qol, p, east=False):
    p.aim(X + (2 if east else -2), GROUND, Z, at=AT)
    n = len(p.g.screens)
    p.use()
    wait_screen(p, "Dialog", n, timeout=40)
    p.page.wait_for_timeout(400)


def open_shop(p, at):
    """Their own shop's menu, whatever screen that is."""
    p.aim(at[0], GROUND, at[2] + 2, at=at)
    n = len(p.g.screens)
    p.use()
    wait(lambda: len(p.g.screens) > n, "the shop's menu")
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
    assert "base-placed" in said(qol, mark, A)
    wait(lambda: qol.con.test("state", "card", A)["open"] == "base", "and the card that says what it is")
    pa.page.wait_for_timeout(600)
    pa.screenshot("base-card")
    close_dialog(pa)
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
    press(pa, "strangers' things")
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
    press(pa, "grow")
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


def test_someone_beside_you_sees_your_base_and_shop_menu_only_as_an_empty_panel(qol, home):
    """Live activity (docs/DECISIONS.md): that a menu is open shows; what it is, or one item of it, doesn't. Friends too."""
    pa, pc = home
    at = (X + 5, GROUND, Z + 3)
    qol.con.run(f"tp {A} {X + 5}.5 {GROUND} {Z + 5}.5")
    sell_shop(qol, A, at, stock=8)
    qol.con.run(f"tp {C} {X + 30}.5 {GROUND} {Z + 30}.5")
    put_up(qol, pa)
    put(qol, A, "inventory.4", "diamond", 20)                       # (a real thing to leak: they pay with it)

    def seen():
        return json.loads(pc.g.js("() => window.__smpHud"))["live"]["bodies"].get(A, {})

    for friends in (False, True):
        if friends:
            qol.con.test("state", "friends-make", A, C)
        for what, open_it in (("base", lambda: open_menu(qol, pa)), ("shop", lambda: open_shop(pa, at))):
            pa.aim(X - 2, GROUND, Z, at=AT)
            wx, wz = (X - 2, Z + 5) if what == "base" else (X + 5, Z + 9)     # facing them
            qol.con.run(f"tp {C} {wx}.5 {GROUND} {wz}.5 180 0")
            open_it()
            s = wait(lambda: (b := seen()).get("panel") and b["open"] > 0.95 and b, f"{what}: the panel")
            time.sleep(1)
            s = seen()
            assert s["items"] == {} and not s["readable"], (what, friends, s)
            assert what != "base" or s["kind"] == GENERIC, s
            if what == "base" and not friends:
                pc.screenshot("base-menu-seen-by-a-stranger")
            if what == "shop" and not friends:
                pc.screenshot("shop-menu-seen-by-a-stranger")
            close_dialog(pa)
            pa.close_any_screen()
            wait(lambda: not seen(), f"{what}: gone")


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
        f.tap(*widget_xy(p, "grow", exact=False))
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
        pad.steer_to(list(widget_xy(p, "grow", exact=False)))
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


def start_raid(qol, p, aim=True):
    """A breach charge on the ground beside the base block; `aim`: with the real mouse, else what the server does with that click."""
    qol.scene.clear_inv(p.name)
    qol.con.test("state", "base-charge", p.name)
    time.sleep(0.5)
    if aim:
        p.aim(X + 2, GROUND, Z + 1, at=(X + 1, GROUND - 1, Z + 1), dy=0.95)
        p.use()
    else:
        qol.con.test("state", "base-charge-use", p.name, X - 1, GROUND - 1, Z + 1)
    wait(lambda: bases(qol)[A]["raid"], "the raid is on")


def test_a_raid_with_the_button_held(qol, home):
    pa, pc = home
    put_up(qol, pa)
    qol.scene.clear_inv(A)
    qol.con.run(f"tp {A} {X}.5 {GROUND} {Z + 6}.5 180 20")
    qol.scene.clear_inv(C)
    with qol.override({"bases.raid.minutes": 0.25}):               # 15 s
        mark = qol.con.mark
        start_raid(qol, pc)
        pc.aim(X + 2, GROUND, Z, at=AT)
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
        qol.con.test("state", "base-inputs", '{"%s":"touch"}' % C)
        with qol.override(HELD):
            start_raid(qol, p, aim=False)
            x, y = center(g, ".st-attack")
            f.start(1, x, y)
            try:
                wait(lambda: (bases(qol)[A]["raid"] or {}).get("progress", 0) > 0.4, "a finger on attack raids", 30)
                assert bases(qol)[A]["raid"]["phones"] == [C], "no bar under the touch buttons"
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
                qol.con.test("state", "base-inputs", "{}")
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
            start_raid(qol, pc)
            pc.aim(X + 2, GROUND, Z, at=AT)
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


def test_digging_goes_faster_after_a_while_and_the_client_agrees(qol, home, request):
    """With the button held, block after block: the client counts by itself, so a wrong speed shows as a block that comes back
    or as one that takes too long. Obsidian: 4 s, 4 s, then a second each; the one put back 4 s again."""
    pa, pc = home
    wall = [(X + 13, GROUND + 1, Z - i) for i in range(5)]
    qol.scene.fill(X + 13, GROUND, Z - 4, X + 13, GROUND, Z, "bedrock")
    qol.scene.fill(X + 13, GROUND + 1, Z - 4, X + 13, GROUND + 1, Z, "obsidian")
    request.addfinalizer(lambda: qol.scene.fill(X + 13, GROUND, Z - 4, X + 13, GROUND + 1, Z, "air"))
    put_up(qol, pa)
    qol.scene.clear_inv(A)
    qol.scene.give(A, "dirt", 4)
    qol.con.run(f"tp {A} {X + 11}.5 {GROUND} {Z - 1}.5 -90 0")
    with qol.override({"bases.raid.dig-warm-seconds": 7}):
        start_raid(qol, pc)
        qol.scene.clear_inv(C)
        qol.scene.give(C, "diamond_pickaxe")
        pc.key("1")
        mark = qol.con.mark
        took = []
        for b in wall[:4]:
            pc.aim(X + 15, GROUND, b[2], at=b)          # (from straight in front: at an angle the neighbour is in the way)
            took.append(pc.mine_until_gone(b, timeout=10))
        assert all(3.5 < t < 5.2 for t in took[:2]) and all(0.7 < t < 2.2 for t in took[2:]), took
        assert said(qol, mark, C).count("base-dig-fast") == 1 and said(qol, mark, A).count("base-dig-fast-ours") == 1
        pc.screenshot("base-dig-fast")
        pa.screenshot("base-dig-fast-owner")
        pc.page.wait_for_timeout(1000)
        assert all(qol.con.block(*b)["type"] == "air" for b in wall[:4]), "none came back"
        # its owner fills one: that one holds
        pa.key("1")
        pa.aim(X + 11, GROUND, Z - 1, at=(X + 13, GROUND, Z - 1), dy=0.98)
        pa.use()
        wait(lambda: qol.con.block(*wall[1])["type"] == "obsidian", "the wall is back")
        pc.aim(X + 15, GROUND, wall[1][2], at=wall[1])
        again = pc.mine_until_gone(wall[1], timeout=10)
        assert 3.5 < again < 5.2, again
    qol.con.clock(301)
    wait(lambda: not bases(qol)[A]["raid"], "over")


def test_a_raid_for_two_who_have_read_nothing(qol, home, request):
    """Every step says what it is and what comes next, to both sides, with real mice: the first refusal, the charge, digging a
    wall, the bars, dying in it, the end."""
    pa, pc = home
    qol.scene.fill(X + 13, GROUND, Z - 1, X + 13, GROUND + 2, Z + 1, "stone")
    request.addfinalizer(lambda: qol.scene.fill(X + 13, GROUND, Z - 1, X + 13, GROUND + 2, Z + 1, "air"))
    put_up(qol, pa)
    qol.scene.clear_inv(A)
    qol.con.run(f"tp {A} {X - 1}.5 {GROUND} {Z + 5}.5 -140 15")
    qol.scene.clear_inv(C)
    qol.scene.give(C, "iron_pickaxe")
    wall = (X + 13, GROUND, Z)
    pc.aim(X + 15, GROUND, Z, at=wall)
    # 1. somebody else's: the first try says so, and what to do about it
    mark = qol.con.mark
    pc.grab()
    pc.page.mouse.down(button="left")
    pc.page.wait_for_timeout(2500)
    pc.page.mouse.up(button="left")
    pc.screenshot("base-refused")
    assert qol.con.block(*wall)["type"] == "stone"
    assert {"base-not-yours", "hint-base-refused"} <= set(said(qol, mark, C))
    # 2. crafting the charge says how it works
    qol.con.run(f"xp set {C} 0 levels")
    for item, n in (("tnt", 4), ("iron_ingot", 4), ("ender_pearl", 1)):
        qol.scene.give(C, item, n)
    qol.con.test("state", "base-craft", C, "breach_charge")
    assert wait_card(qol, pc, "breach-charge", 8), "the card, once the screen is closed"
    pc.screenshot("base-card-charge")
    close_dialog(pc)
    # 3. the raid: both know what to do
    qol.scene.clear_inv(C)
    qol.con.test("state", "base-charge", C)
    qol.scene.give(C, "iron_pickaxe")
    pc.key("1")
    pc.aim(X + 15, GROUND, Z, at=(X + 14, GROUND - 1, Z + 1), dy=0.95)
    mark = qol.con.mark
    with qol.override({"bases.raid.minutes": 0.1}):
        pc.use()
        wait(lambda: bases(qol)[A]["raid"], "it is on")
        assert "hint-base-raid" in said(qol, mark, C) and {"base-alarm", "hint-base-defend"} <= set(said(qol, mark, A))
        r = bases(qol)[A]["raid"]
        assert "get to the base block" in r["in"] and "keep them away" in r["out"], r
        pc.key("2")
        pc.aim(X + 15, GROUND, Z, at=(X + 13, GROUND + 1, Z))
        pc.page.wait_for_timeout(1200)
        pc.screenshot("base-raid-way")
        took = pc.mine_until_gone((X + 13, GROUND + 1, Z), timeout=10)
        assert 0.5 < took < 3, f"an iron pickaxe on stone, twice as long as normal: {took}"
        pc.aim(X + 15, GROUND, Z, at=wall)
        pc.mine_until_gone(wall, timeout=10)
        pa.page.wait_for_timeout(600)
        assert f"they dig at {X + 13} {GROUND} {Z}" in bases(qol)[A]["raid"]["out"]
        pa.screenshot("base-raid-defender")
        qol.con.run(f"tp {C} {X + 2}.5 {GROUND} {Z}.5")
        pc.aim(X + 2, GROUND, Z, at=AT)
        pc.page.mouse.down(button="left")
        try:
            pc.page.wait_for_timeout(1500)
            assert "break the base block" in bases(qol)[A]["raid"]["in"] and "stop them at the base block" in bases(qol)[A]["raid"]["out"]
            pc.screenshot("base-raid-block")
        finally:
            pc.page.mouse.up(button="left")
        # 4. over: why, and what now
        mark = qol.con.mark
        qol.con.clock(301)
        wait(lambda: not bases(qol)[A]["raid"], "nobody did anything")
        wait(lambda: qol.con.block(*wall)["type"] == "stone", "the wall is back")
        pc.page.wait_for_timeout(700)
        pc.screenshot("base-raid-over")
        pa.screenshot("base-raid-held")
        assert "base-over-idle" in said(qol, mark, C) and "base-held" in said(qol, mark, A)


def test_the_jammer_on_the_block(qol, home):
    pa, pc = home
    put_up(qol, pa)
    qol.scene.clear_inv(A)
    qol.con.test("state", "base-jammer", A, 1)
    pa.key("1")
    pa.aim(X - 2, GROUND, Z, at=AT)
    mark = qol.con.mark
    pa.use()
    wait(lambda: "base-jam-on" in said(qol, mark, A), "on")
    wait(lambda: bases(qol)[A]["jam-seen"], "on the block")
    pa.page.wait_for_timeout(1500)
    pa.screenshot("base-jammer")
    open_menu(qol, pa)
    pa.screenshot("base-menu-jammed")
    press(pa, "how it works")
    assert wait_card(qol, pa, "base"), "to read again"
    close_dialog(pa)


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
