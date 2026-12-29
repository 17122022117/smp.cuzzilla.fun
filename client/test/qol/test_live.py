"""Live player activity in two real browsers (docs/DECISIONS.md § Live activity): what B's client shows of A.

Who is sent what is pinned on the bytes in test_live_net.py; here it is the client's half: the panel, hands, sleep and names
ease in and out, follow the real mouse and the real contents, and leave nothing behind.
"""
import json
import time

import pytest

from mcclient import offline_uuid
from qol.test_gamepad import B as PAD_B
from qol.test_gamepad import STUB, X_BTN, Y, Pad
from qol.test_typing import _pump, hud, open_chat
from qol_fixtures import GROUND, PLAYERS, Driver

X, Z = 6800, 1300
A, B, PHONE = "smptester", "smpalt", "smpthird"


def state(p):
    raw = p.g.js("() => window.__smpHud || null")
    return json.loads(raw) if raw else {}


def live(p):
    return state(p).get("live", {})


def body(p, who=A):
    return live(p).get("bodies", {}).get(who, {})


def wait(p, cond, what, timeout=6.0):
    end = time.time() + timeout
    while not (v := cond()):
        assert time.time() < end, what() if callable(what) else what
        p.page.wait_for_timeout(80)
    return v


def befriend(qol, a, b):
    qol.con.test("reset", "friends")
    qol.con.test("state", "qol-reset", "")
    assert qol.con.test("state", "friends-make", a, b)["friends"]


def unfriend(qol, a, b):
    """The real END message (test_friends.py: one of the two is enough)."""
    r = qol.con.test("state", "qol-raw", a, "0905" + offline_uuid(b).hex())
    assert r["online"] and not r["thrown"] and not qol.con.test("state", "friends")["pairs"], r


@pytest.fixture
def two(qol):
    a, b = qol.player(A), qol.player(B)
    _pump[:] = [b.page]                                             # (test_typing's helpers wait on it)
    for p in (a, b):
        p.close_any_screen()
        qol.con.run(f"gamemode survival {p.name}")
        qol.con.run(f"effect clear {p.name}")
        qol.scene.clear_inv(p.name)
        hud(p, "live on")
    qol.scene.clear_area(X, Z, r=8)
    qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z + 0.5} 0 0")
    qol.con.run(f"tp {B} {X + 0.5} {GROUND} {Z + 4.5} 180 0")
    qol.scene.set(X, GROUND, Z - 1, "chest")
    qol.con.run(f"item replace block {X} {GROUND} {Z - 1} container.0 with diamond 5")
    qol.con.run(f"item replace block {X} {GROUND} {Z - 1} container.13 with emerald 3")
    a.key("3")
    a.key("1")
    befriend(qol, A, B)
    a.page.wait_for_timeout(1500)
    yield a, b
    for p in (a, b):
        if not p.page.is_closed():
            p.close_any_screen()
            hud(p, "live on")


def chest(a):
    a.aim(X, GROUND, Z, at=(X, GROUND, Z - 1))
    a.open_screen(lambda: a.use())


def test_the_open_chest_floats_with_its_items_the_hand_and_the_clicks(qol, two):
    a, b = two
    chest(a)
    wait(b, lambda: body(b).get("open", 0) > 0.95 and body(b)["panel"], lambda: f"{live(b)}")
    s = body(b)
    assert (s["kind"], s["rows"]) == (2, 3) and s["items"] == {"0": "diamond x5", "13": "emerald x3"}, s
    a.page.mouse.move(*a.container_slot_xy(3, 13))
    wait(b, lambda: max(abs(p - q) for p, q in zip(body(b)["cursor"], (8 + 4 * 18 + 8, 18 + 18 + 8))) <= 2, lambda: f"hand at {body(b)['cursor']}")
    n, sounds = body(b)["poked"], live(b)["sounds"]
    a.page.mouse.down()
    a.page.mouse.up()
    wait(b, lambda: body(b)["poked"] == n + 1, "one click, one poke")
    wait(b, lambda: body(b)["items"].get("cursor") == "emerald x3" and "13" not in body(b)["items"], lambda: f"{body(b)['items']}")
    assert live(b)["sounds"] == sounds + 1 and live(a)["sounds"] == 0, "heard next to them, never your own"
    a.page.mouse.down()                                             # held and dragged: one click, however far
    a.page.mouse.move(*a.container_slot_xy(3, 20), steps=12)
    a.page.wait_for_timeout(600)
    a.page.mouse.up()
    b.page.wait_for_timeout(700)
    assert body(b)["poked"] == n + 2 and live(b)["sounds"] == sounds + 2, "dragging doesn't click"
    marks = state(b)["activity"]["marks"]
    assert A not in marks, f"the icon would say it twice: {marks}"
    assert live(a)["bodies"] == {}, "nothing over your own body"
    a.close_screen()
    wait(b, lambda: not body(b), "eased out and forgotten")


def test_a_stack_flies_when_it_changes_hands(qol, two):
    a, b = two
    chest(a)
    wait(b, lambda: body(b).get("items"), "open")
    n = live(b)["flown"]
    a.click(a.container_slot_xy(3, 0), shift=True)
    wait(b, lambda: live(b)["flown"] > n, "diamonds fly to the player")
    wait(b, lambda: live(b)["flights"] == 0, "and arrive")
    a.close_screen()


def test_a_stranger_sees_the_menu_empty_and_an_ex_friend_too(qol, two):
    a, b = two
    chest(a)
    wait(b, lambda: body(b).get("items"), "a friend reads it")
    unfriend(qol, A, B)
    wait(b, lambda: body(b).get("items") == {} and not body(b)["readable"], lambda: f"{body(b)}")
    assert body(b)["panel"] and body(b)["kind"] == 2
    a.close_screen()


def test_own_inventory_and_a_quick_change_of_menus(qol, two):
    a, b = two
    qol.con.run(f"item replace entity {A} hotbar.4 with stone 7")
    a.key("e")
    wait(b, lambda: body(b).get("kind") == 1 and body(b)["items"].get("40") == "stone x7", lambda: f"{body(b)}")
    a.close_screen()
    for _ in range(3):                                              # open, shut, open: turned round in the middle
        a.key("e")
        b.page.wait_for_timeout(120)
    wait(b, lambda: body(b).get("open", 0) > 0.95, lambda: f"{body(b)}")
    leap = body(b)["leap"]                                          # measured by the client itself, frame by frame
    a.close_screen()
    wait(b, lambda: not body(b), "gone")
    assert 0 < leap < 0.4, f"nothing snaps: {leap}"


def test_typing_moves_the_hands_and_names_the_typist_only_for_text(qol, two):
    a, b = two
    open_chat(b)                                                    # the line stands over B's own open chat
    open_chat(a)
    wait(b, lambda: body(b).get("type", 0) > 0.9 and not body(b)["typing"], "chat open: hands up, at rest")
    a.page.keyboard.type("hello there", delay=70)
    wait(b, lambda: body(b)["typing"], "keys")
    wait(b, lambda: live(b)["who"].startswith(f"{A} is typing"), lambda: live(b)["who"])
    dots = {live(b)["who"].count(".") for _ in range(12) if b.page.wait_for_timeout(170) is None and live(b)["who"]}
    assert len(dots) >= 3, f"the dots move: {dots}"
    wait(b, lambda: live(b)["who"] == "", "three seconds after the last key", 6)
    for _ in range(11):
        a.page.keyboard.press("Backspace")
    a.page.wait_for_timeout(300)
    a.page.keyboard.type("/msg smpalt secret", delay=60)
    wait(b, lambda: not body(b).get("typing") and body(b).get("type", 0) < 0.1, lambda: f"a command: hands down {body(b)}")
    b.page.wait_for_timeout(700)
    assert live(b)["who"] == "" and A not in state(b)["activity"]["marks"], "not even an icon"
    a.close_screen()
    b.close_screen()


def test_a_sign_types_too_but_no_name_and_no_text(qol, two):
    a, b = two
    qol.con.run(f"item replace entity {A} hotbar.0 with oak_sign 2")
    a.key("1")
    open_chat(b)
    a.aim(X, GROUND, Z, at=(X + 1, GROUND - 1, Z + 1), dy=1.0)
    a.open_screen(lambda: a.use(), name="SignEditScreen")
    wait(b, lambda: body(b).get("type", 0) > 0.8, lambda: f"{live(b)}")
    a.page.keyboard.type("hidden words", delay=70)
    wait(b, lambda: body(b)["typing"], "the hands")
    b.page.wait_for_timeout(600)
    assert live(b)["who"] == "" and "hidden" not in json.dumps(state(b)["live"])
    a.close_screen()
    b.close_screen()


def test_asleep_when_away_and_awake_at_the_first_key(qol, two):
    a, b = two
    qol.con.clock(301)
    wait(b, lambda: body(b).get("sleep", 0) > 0.9, lambda: f"{live(b)}", 9)
    assert A not in state(b)["activity"]["marks"], "zZ says it"
    a.key("3")
    t = time.time()
    wait(b, lambda: body(b).get("sleep", 0) < 0.1, "awake", 2.5)
    assert time.time() - t < 2.5
    a.key("1")


@pytest.mark.parametrize("how", ["death", "teleport", "nether", "leave"])
def test_nothing_is_left_behind(qol, two, how):
    a, b = two
    chest(a)
    wait(b, lambda: body(b).get("open", 0) > 0.9, "open")
    if how == "leave":
        qol.forget(A)
    else:
        if how == "nether":                     # (a floor there: they fell into lava and burned to death once they were back)
            n = "execute in minecraft:the_nether run "
            qol.con.run(n + "forceload add -8 -8 8 8")
            qol.con.run(n + "fill -2 120 -2 2 123 2 air")
            qol.con.run(n + "fill -2 119 -2 2 119 2 netherrack", expect=r"Successfully filled|No blocks were filled")
        qol.con.run({"death": f"kill {A}", "teleport": f"tp {A} {X + 300} {GROUND} {Z}",
                     "nether": f"execute in minecraft:the_nether run tp {A} 0.5 120 0.5"}[how])
    wait(b, lambda: not live(b).get("bodies"), lambda: f"{live(b)}")
    if how != "leave":
        qol.player(A).close_any_screen()
        qol.con.run(f"execute in minecraft:overworld run tp {A} {X + 0.5} {GROUND} {Z + 0.5}")


def test_the_switch_on_read_off(qol, two):
    a, b = two
    hud(a, "live read")
    chest(a)
    b.page.wait_for_timeout(1200)
    assert not body(b) and A not in state(b)["activity"]["marks"], "read: nothing of A's shows"
    hud(a, "live on")
    wait(b, lambda: body(b).get("open", 0) > 0.9, "on again, in the middle of it")
    hud(b, "live off")
    b.page.wait_for_timeout(1200)
    assert live(b)["bodies"] == {}
    a.close_screen()


def test_a_gun_a_shield_and_water_keep_their_own_pose(qol, two):
    a, b = two
    qol.con.run(f"item replace entity {A} weapon.offhand with shield")
    a.grab()
    a.page.mouse.down(button="right")
    try:
        qol.con.clock(301)
        b.page.wait_for_timeout(2500)
        if body(b):
            assert body(b)["strong"] and body(b)["sleep"] < 0.1, body(b)
    finally:
        a.page.mouse.up(button="right")
        a.key("3")
        a.key("1")


def near(p, who, want):
    c = body(p, who).get("cursor") or (999, 999)
    return max(abs(c[0] - want[0]), abs(c[1] - want[1])) <= 4


def test_a_controllers_cursor_moves_the_hand(qol, two):
    a, b = two
    qol.con.run(f"item replace entity {A} hotbar.0 with diamond 3")
    a.g.js(STUB)
    pad = Pad(a)
    pad.neutral()
    try:
        pad.tap(Y)
        wait(b, lambda: body(b).get("open", 0) > 0.9, "its inventory")
        pad.steer_to(a.player_inv_slot_xy(13))
        wait(b, lambda: near(b, A, (8 + 4 * 18 + 8, 84 + 8)), lambda: f"{body(b)} server {qol.con.test('state', 'live', A)} pad {pad.cursor()} own {live(a)}")
        n = body(b)["poked"]
        pad.steer_to(a.player_inv_slot_xy(0))
        pad.tap(X_BTN)
        wait(b, lambda: body(b)["poked"] == n + 1 and "36" not in body(b)["items"], lambda: f"{body(b)}")
        pad.tap(PAD_B)
        wait(b, lambda: not body(b), "closed")
    finally:
        pad.neutral()
        a.g.js("() => { if (window.__smpRealPads) navigator.getGamepads = window.__smpRealPads; }")


def test_a_phones_finger_is_the_hand(qol, two):
    from conftest import Game
    a, b = two
    qol.forget(PHONE)
    ctx = qol.browser.new_context(viewport={"width": 844, "height": 390}, device_scale_factor=2, is_mobile=True, has_touch=True)
    ctx.add_cookies([qol.stack.cookie(next(u for u, n in PLAYERS if n == PHONE))])
    ctx.add_init_script("try { localStorage.setItem('smp.voice', JSON.stringify({mode: 'off'})) } catch (e) {}")
    g = Game(ctx.new_page(), qol.stack.base)
    try:
        g.open()
        g.wait_until(lambda: g.in_world, "the phone in the world")
        g.page.wait_for_timeout(2000)
        g.page.touchscreen.tap(422, 195)
        g.wait_until(lambda: g.js("() => !!document.querySelector('.tc-field')"), "the touch layer", 10000)
        qol.con.run(f"clear {PHONE}")
        qol.con.run(f"item replace entity {PHONE} hotbar.0 with cobblestone 10")
        qol.con.run(f"tp {PHONE} {X + 2.5} {GROUND} {Z + 1.5} 117 0")                 # facing A
        r = g.js("() => { const r = document.querySelector(\".st-top [aria-label='Inventory']\").getBoundingClientRect(); return [r.x + r.width / 2, r.y + r.height / 2]; }")
        g.page.touchscreen.tap(*r)
        wait(b, lambda: body(b, PHONE).get("open", 0) > 0.9, lambda: f"{live(b)}")
        geo = Driver(g, PHONE, qol.con)
        n = body(b, PHONE)["poked"]
        g.page.touchscreen.tap(*geo.player_inv_slot_xy(20))
        wait(b, lambda: near(b, PHONE, (8 + 2 * 18 + 8, 84 + 18 + 8)) and body(b, PHONE)["poked"] == n + 1, lambda: f"{body(b, PHONE)}")
        assert body(b, PHONE)["items"] == {}, "not a friend"
        # and the phone draws the others
        a.key("e")
        g.wait_until(lambda: json.loads(g.js("() => window.__smpHud"))["live"]["bodies"].get(A, {}).get("open", 0) > 0.9, "A's menu on the phone", 8000)
        a.close_screen()
    finally:
        ctx.close()
