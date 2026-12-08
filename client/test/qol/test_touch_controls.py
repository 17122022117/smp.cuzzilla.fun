"""Phase 3 touch controls (client/smp-touch.js + overlay SmpTouch): a touch-emulated player, real touch events (CDP).

Its own browser for smpthird (test_afk_sleep and test_touch_chat, which run earlier, also use that player: a new tab
replaces the old session).
"""
import math
import time

import pytest

from qol_fixtures import GROUND, PLAYERS, VIEW

NAME = "smpthird"
X, Z = 416, 0


class Finger:
    """Multi-touch through the DevTools protocol (Playwright's touchscreen only taps)."""

    def __init__(self, g):
        self.g = g
        self.cdp = g.page.context.new_cdp_session(g.page)
        self.down = {}

    def _send(self, kind):
        pts = [{"x": x, "y": y, "id": i} for i, (x, y) in self.down.items()]
        self.cdp.send("Input.dispatchTouchEvent", {"type": kind, "touchPoints": pts})

    def start(self, i, x, y):
        self.down[i] = (x, y)
        self._send("touchStart")

    def move(self, i, x, y, steps=8, ms=200):
        x0, y0 = self.down[i]
        for k in range(1, steps + 1):
            self.down[i] = (x0 + (x - x0) * k / steps, y0 + (y - y0) * k / steps)
            self._send("touchMove")
            self.g.page.wait_for_timeout(ms // steps)

    def end(self, i):
        self.down.pop(i)
        self._send("touchEnd" if not self.down else "touchMove")
        if self.down:                                       # touchEnd for one finger while others stay
            self.cdp.send("Input.dispatchTouchEvent", {"type": "touchEnd", "touchPoints": [
                {"x": x, "y": y, "id": j} for j, (x, y) in self.down.items()]})

    def tap(self, x, y, ms=60):
        self.start(9, x, y)
        self.g.page.wait_for_timeout(ms)
        self.end(9)
        self.g.page.wait_for_timeout(250)

    def hold(self, x, y, ms):
        self.start(8, x, y)
        self.g.page.wait_for_timeout(ms)
        self.end(8)
        self.g.page.wait_for_timeout(250)


@pytest.fixture(scope="module")
def phone(qol):
    from conftest import Game
    uid = next(u for u, n in PLAYERS if n == NAME)
    qol.forget(NAME)                                       # its desktop browser: this phone takes the session
    ctx = qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]}, is_mobile=True, has_touch=True)
    ctx.add_cookies([qol.stack.cookie(uid)])
    g = Game(ctx.new_page(), qol.stack.base)
    g.open()
    g.wait_until(lambda: g.in_world, f"{NAME} in the world")
    g.page.wait_for_timeout(2500)
    yield g
    ctx.close()


@pytest.fixture
def f(qol, phone):
    qol.scene.clear_area(X, Z, r=6)
    qol.scene.clear_inv(NAME)
    qol.con.run(f"gamemode survival {NAME}")
    qol.con.run(f"tp {NAME} {X + 0.5} {GROUND} {Z + 0.5} 0 0")
    phone.page.wait_for_timeout(600)
    fing = Finger(phone)
    yield fing
    for i in list(fing.down):
        fing.end(i)
    for _ in range(4):
        if phone.screens and phone.screens[-1] != "-":
            phone.page.keyboard.press("Escape")
            phone.page.wait_for_timeout(300)


def pos(qol):
    return qol.con.player(NAME)


def rect(g, sel):
    return g.js("(s) => { const r = document.querySelector(s).getBoundingClientRect(); return [r.left + r.width / 2, r.top + r.height / 2, r.width, r.height]; }", sel)


def aim(qol, g, at, dy=0.5):
    fx, fy, fz = X + 0.5, GROUND, Z + 0.5
    ex, ey, ez = at[0] + 0.5 - fx, at[1] + dy - (fy + 1.62), at[2] + 0.5 - fz
    yaw = -math.degrees(math.atan2(ex, ez))
    pitch = -math.degrees(math.atan2(ey, math.hypot(ex, ez)))
    qol.con.run(f"tp {NAME} {fx} {fy} {fz} {yaw:.3f} {pitch:.3f}")
    g.page.wait_for_timeout(500)


def test_upstream_touch_layers_are_gone_and_ours_is_there(phone, f):
    assert phone.js("() => !document.getElementById('tc-touch') && !document.querySelector('[aria-label=\"Touch controls\"]')")
    assert phone.js("() => document.getElementById('smp-touch').classList.contains('st-playing')")


def speed(qol, phone, f, dy):
    """Blocks per second forward while the joystick is pushed dy px up (steady state, after the push)."""
    qol.con.run(f"tp {NAME} {X + 0.5} {GROUND} {Z + 0.5} 0 0")
    phone.page.wait_for_timeout(400)
    f.start(1, 200, 520)
    f.move(1, 200, 520 - dy)
    phone.page.wait_for_timeout(500)                       # up to speed
    a, t0 = pos(qol)["z"], time.time()
    phone.page.wait_for_timeout(1000)
    v = (pos(qol)["z"] - a) / (time.time() - t0)
    f.end(1)
    phone.page.wait_for_timeout(500)
    return v


def test_joystick_walks_and_sprints_at_the_edge(qol, phone, f):
    walk = speed(qol, phone, f, 35)                        # 35 of 56 px: a direction, not the edge
    sprint = speed(qol, phone, f, 100)                     # past the edge
    assert walk > 2.5 and sprint > walk * 1.15, (walk, sprint)   # vanilla: 4.3 vs 5.6 blocks/s
    b = pos(qol)
    phone.page.wait_for_timeout(500)
    assert abs(pos(qol)["z"] - b["z"]) < 0.05              # released: stopped


def test_drag_looks_around(qol, phone, f):
    y0 = pos(qol)["yaw"]
    f.start(2, 900, 300)
    f.move(2, 1100, 300)
    f.end(2)
    phone.page.wait_for_timeout(400)
    turned = (pos(qol)["yaw"] - y0 + 540) % 360 - 180
    assert turned > 30, turned


def test_tap_places_and_hold_breaks(qol, phone, f):
    qol.con.run(f"item replace entity {NAME} weapon.mainhand with stone 4")
    aim(qol, phone, (X, GROUND - 1, Z + 2), dy=1.0)
    f.tap(900, 360)
    assert qol.con.block(X, GROUND, Z + 2)["type"] == "stone"
    qol.con.run(f"item replace entity {NAME} weapon.mainhand with air")
    qol.scene.set(X, GROUND, Z + 2, "dirt")
    aim(qol, phone, (X, GROUND, Z + 2))
    f.start(3, 900, 360)
    t0 = time.time()
    while time.time() - t0 < 6 and not qol.con.block(X, GROUND, Z + 2)["type"].endswith("air"):
        time.sleep(0.1)
    f.end(3)
    assert qol.con.block(X, GROUND, Z + 2)["type"].endswith("air")


def test_hold_to_use_eats(qol, phone, f):
    qol.con.food(NAME, 10)
    qol.con.run(f"item replace entity {NAME} weapon.mainhand with bread 4")
    phone.page.wait_for_timeout(300)
    x, y, _, _ = rect(phone, ".st-use")
    f.hold(x, y, 2200)                                     # eating takes 1.6 s of holding use
    assert qol.con.player(NAME)["food"] > 10


def test_tapping_the_hotbar_selects_a_slot(qol, phone, f):
    x, y, w, _ = rect(phone, ".st-hotbar")
    f.tap(x - w / 2 + w / 9 * 6.5, y)                       # slot index 6
    assert qol.con.inv(NAME)["held"] == 6
    f.tap(x - w / 2 + w / 9 * 0.5, y)
    assert qol.con.inv(NAME)["held"] == 0


def test_inventory_tap_moves_and_long_press_splits(qol, phone, f):
    from qol_fixtures import Driver
    qol.con.run(f"item replace entity {NAME} hotbar.0 with cobblestone 10")
    n = len(phone.screens)
    x, y, _, _ = rect(phone, ".st-top [aria-label='Inventory']")
    f.tap(x, y)
    phone.wait_until(lambda: "InventoryScreen" in phone.screens[n:], "the inventory", 5000)
    phone.page.wait_for_timeout(400)
    s0 = Driver.player_inv_slot_xy(0)
    s20 = Driver.player_inv_slot_xy(20)
    f.hold(*s0, 700)                                       # long-press = right click: half the stack on the cursor
    f.tap(*s20)                                            # put it down
    phone.page.wait_for_timeout(300)
    slots = qol.con.inv(NAME)["slots"]
    assert slots.get("0", {}).get("amount") == 5 and slots.get("20", {}).get("amount") == 5, slots


def test_chat_button_opens_chat_with_the_bar(qol, phone, f):
    n = len(phone.screens)
    x, y, _, _ = rect(phone, ".st-top [aria-label='Chat']")
    f.tap(x, y)
    phone.wait_until(lambda: "ChatScreen" in phone.screens[n:], "chat", 5000)
    phone.wait_until(lambda: phone.js("() => document.querySelector('.tc-field').classList.contains('smp-chatbar')"),
                     "the chat bar", 3000)


def test_talk_button_is_push_to_talk(qol, phone, f):
    phone.js("""() => { window.__ptt = []; const v = window.__smpVoice, o = v.ptt;
        v.ptt = (d) => { window.__ptt.push(d); return o(d); }; }""")
    x, y, _, _ = rect(phone, ".st-talk")
    f.hold(x, y, 400)
    assert phone.js("() => window.__ptt") == [True, False]
