import json
"""Controller support (overlay SmpGamepad): a stubbed standard gamepad drives a real browser player.

navigator.getGamepads is replaced in the page (the overlay polls it every frame), so sticks and buttons are exact.
Effects are checked server-side (position, held slot, blocks, inventory) or through the client's screen log.
"""
import math
import time

import pytest

from qol_fixtures import GROUND

ME = "smptester"
X, Z = 352, 0

A, B, X_BTN, Y, LB, RB, LT, RT, BACK, START, LS, RS, UP, DOWN, LEFT, RIGHT = range(16)

STUB = """() => {
  if (!window.__smpRealPads) window.__smpRealPads = navigator.getGamepads.bind(navigator);
  window.__pad = {axes: [0, 0, 0, 0], buttons: new Array(17).fill(0), on: true};
  navigator.getGamepads = function () {
    var p = window.__pad;
    if (!p.on) return [null];
    return [{id: 'test pad', index: 0, connected: true, mapping: 'standard', axes: p.axes.slice(),
             buttons: p.buttons.map(function (v) { return {value: v, pressed: v > 0.5, touched: v > 0}; })}];
  };
}"""


class Pad:
    def __init__(self, player):
        self.p = player

    def axes(self, lx=0.0, ly=0.0, rx=0.0, ry=0.0):
        self.p.g.js("(a) => { window.__pad.axes = a; }", [lx, ly, rx, ry])

    def button(self, b, v=1.0):
        self.p.g.js("([b, v]) => { window.__pad.buttons[b] = v; }", [b, v])

    def tap(self, b, ms=120):
        self.button(b, 1)
        self.p.page.wait_for_timeout(ms)
        self.button(b, 0)
        self.p.page.wait_for_timeout(250)

    def connected(self, on: bool):
        self.p.g.js("(on) => { window.__pad.on = on; }", on)

    def neutral(self):
        self.p.g.js("() => { window.__pad.axes = [0, 0, 0, 0]; window.__pad.buttons = new Array(17).fill(0); }")
        self.p.page.wait_for_timeout(150)

    def cursor(self):
        """Where the drawn virtual cursor is (page px), or None when hidden."""
        return self.p.g.js("""() => { var el = document.getElementById('smp-pad-cursor');
            if (!el || el.style.display === 'none') return null;
            var m = /translate\\(([-\\d.]+)px,\\s*([-\\d.]+)px\\)/.exec(el.style.transform);
            return m ? [parseFloat(m[1]), parseFloat(m[2])] : null; }""")

    def steer_to(self, target, tol=4, timeout=8.0):
        """Closed loop on the drawn cursor: stick deflection proportional to the distance, until within `tol` px."""
        t0 = time.time()
        while time.time() - t0 < timeout:
            c = self.cursor()
            assert c is not None, "the virtual cursor isn't showing"
            dx, dy = target[0] - c[0], target[1] - c[1]
            if abs(dx) <= tol and abs(dy) <= tol:
                self.axes()
                self.p.page.wait_for_timeout(150)
                return
            k = lambda d: math.copysign(max(0.3, min(1.0, abs(d) / 120)), d) if abs(d) > tol else 0.0
            self.axes(lx=k(dx), ly=k(dy))
            self.p.page.wait_for_timeout(30)
        self.axes()
        raise AssertionError(f"cursor never reached {target}, at {self.cursor()}")


@pytest.fixture
def pad(qol):
    p = qol.player(ME)
    qol.scene.clear_area(X, Z, r=6)
    qol.scene.clear_inv(ME)
    qol.con.run(f"gamemode survival {ME}")
    qol.con.run(f"tp {ME} {X + 0.5} {GROUND} {Z + 0.5} 0 0")       # facing south (+z), level
    p.g.js(STUB)
    pd = Pad(p)
    pd.neutral()
    p.page.wait_for_timeout(300)
    yield pd
    pd.neutral()
    p.g.js("() => { if (window.__smpRealPads) navigator.getGamepads = window.__smpRealPads; }")
    p.page.wait_for_timeout(200)
    for _ in range(5):                                    # back out of any screen (own inventory, options...)
        if not p.g.screens or p.g.screens[-1] == "-":
            break
        p.close_screen()
    p.close_any_screen()
    p.grab()
    p.key("1")                                            # other tests expect hotbar slot 1 in hand
    assert qol.con.inv(ME)["held"] == 0


def pos(qol):
    return qol.con.player(ME)


def test_left_stick_walks_and_release_stops(qol, pad):
    before = pos(qol)
    pad.axes(ly=-1.0)                                    # stick up = forward
    pad.p.page.wait_for_timeout(900)
    pad.axes()
    pad.p.page.wait_for_timeout(500)
    mid = pos(qol)
    assert mid["z"] - before["z"] > 1.0, (before, mid)    # walked south
    assert abs(mid["x"] - before["x"]) < 0.3, (before, mid)
    pad.p.page.wait_for_timeout(600)
    assert abs(pos(qol)["z"] - mid["z"]) < 0.05           # nothing left held down


def test_stick_off_the_pad_releases_held_keys(qol, pad):
    pad.axes(ly=-1.0)
    pad.p.page.wait_for_timeout(400)
    pad.connected(False)                                  # unplugged mid-walk
    pad.p.page.wait_for_timeout(500)
    a = pos(qol)
    pad.p.page.wait_for_timeout(600)
    assert abs(pos(qol)["z"] - a["z"]) < 0.05, "kept walking after the pad went away"


def test_keyboard_still_works_with_a_pad_connected(qol, pad):
    before = pos(qol)
    pad.p.walk("w", ms=700)
    after = pos(qol)
    # distance, not +z: the fixture's tp rotation can land after the walk starts (once walked "backwards", a flake)
    assert math.hypot(after["x"] - before["x"], after["z"] - before["z"]) > 0.8, (before, after)


def test_right_stick_turns_the_camera(qol, pad):
    y0 = pos(qol)["yaw"]
    pad.axes(rx=1.0)
    pad.p.page.wait_for_timeout(500)
    pad.axes()
    pad.p.page.wait_for_timeout(400)
    y1 = pos(qol)["yaw"]
    turned = (y1 - y0 + 540) % 360 - 180
    assert turned > 20, (y0, y1)                          # right = clockwise = yaw up


def test_bumpers_cycle_the_hotbar(qol, pad):
    h0 = qol.con.inv(ME)["held"]
    pad.tap(RB)
    pad.tap(RB)
    assert qol.con.inv(ME)["held"] == (h0 + 2) % 9
    pad.tap(LB)
    pad.tap(LB)
    pad.tap(LB)
    assert qol.con.inv(ME)["held"] == (h0 + 8) % 9            # wraps around


def test_a_jumps(qol, pad):
    y0 = pos(qol)["y"]
    pad.button(A, 1)
    peak = y0
    t0 = time.time()
    while time.time() - t0 < 0.8:
        peak = max(peak, pos(qol)["y"])
    pad.button(A, 0)
    assert peak - y0 > 0.5, (y0, peak)


def test_right_trigger_breaks_and_left_trigger_places(qol, pad):
    block = (X, GROUND, Z + 2)
    qol.scene.set(*block, "dirt")
    pad.p.aim(X, GROUND, Z, block)
    pad.button(RT, 1)
    t0 = time.time()
    while time.time() - t0 < 6 and not qol.con.block(*block)["type"].endswith("air"):
        time.sleep(0.05)
    pad.button(RT, 0)
    assert qol.con.block(*block)["type"].endswith("air"), "RT didn't break the dirt"

    qol.con.run(f"item replace entity {ME} weapon.mainhand with stone 4")   # whatever slot is selected
    floor = (X, GROUND - 1, Z + 2)
    pad.p.aim(X, GROUND, Z, floor, dy=1.0)
    pad.tap(LT)
    assert qol.con.block(X, GROUND, Z + 2)["type"] == "stone", "LT didn't place the stone"


def test_y_opens_inventory_cursor_shift_clicks_b_closes(qol, pad):
    qol.con.run(f"item replace entity {ME} hotbar.0 with diamond 3")
    pad.p.page.wait_for_timeout(300)
    n = len(pad.p.g.screens)
    pad.tap(Y)
    pad.p.g.wait_until(lambda: "InventoryScreen" in pad.p.g.screens[n:], "the inventory to open", 5000)
    pad.p.page.wait_for_timeout(300)
    assert pad.cursor() is not None                       # the pad opened it, so the cursor is drawn at once
    target = pad.p.player_inv_slot_xy(0)
    pad.steer_to(target)
    pad.tap(X_BTN)                                         # shift-click: hotbar → main inventory
    pad.p.page.wait_for_timeout(400)
    slots = qol.con.inv(ME)["slots"]
    assert "0" not in slots and any(9 <= int(k) <= 35 and v["type"] == "diamond"
                                    for k, v in slots.items()), slots
    m = len(pad.p.g.screens)
    pad.tap(B)
    pad.p.g.wait_until(lambda: any(s == "-" or s == "null" for s in pad.p.g.screens[m:])
                       or pad.cursor() is None, "the inventory to close", 5000)
    pad.p.page.wait_for_timeout(300)
    assert pad.cursor() is None


def test_a_quick_tap_opens_the_inventory_with_the_cursor(qol, pad):
    """Y let go again before the game's next step: the inventory opens with the pad at rest, and its cursor is there all the same."""
    for _ in range(8):
        n = len(pad.p.g.screens)
        pad.p.g.js("""() => new Promise(done => { window.__pad.buttons[3] = 1;
            requestAnimationFrame(() => requestAnimationFrame(() => { window.__pad.buttons[3] = 0; done(); })); })""")
        pad.p.g.wait_until(lambda: "InventoryScreen" in pad.p.g.screens[n:], "the inventory to open", 5000)
        pad.p.page.wait_for_timeout(300)
        assert pad.cursor() is not None, "the pad opened it, but there is no cursor"
        pad.tap(B)
        pad.p.g.wait_until(lambda: pad.cursor() is None, "the inventory to close", 5000)


def test_b_held_through_closing_the_inventory_doesnt_sneak(qol, pad):
    """Review CIN-16: a button still down when its screen closes is ignored in the world until it is let go."""
    pad.tap(Y)
    pad.p.g.wait_until(lambda: pad.cursor() is not None, "the inventory to open", 5000)
    m = len(pad.p.g.screens)
    pad.button(B, 1)                                       # B closes it ... and stays down
    try:
        pad.p.g.wait_until(lambda: any(s == "-" or s == "null" for s in pad.p.g.screens[m:]) or pad.cursor() is None,
                           "the inventory to close", 5000)
        pad.p.page.wait_for_timeout(500)
        assert qol.con.player(ME)["sneaking"] is False, "the held B became a sneak"
    finally:
        pad.button(B, 0)
    pad.p.page.wait_for_timeout(300)
    pad.tap(B, ms=400)                                     # pressed fresh in the world: B sneaks as usual
    pad.button(B, 1)
    pad.p.page.wait_for_timeout(400)
    try:
        assert qol.con.player(ME)["sneaking"] is True
    finally:
        pad.button(B, 0)


def test_a_drifting_stick_doesnt_take_over_the_menu(qol, pad):
    """Review CIN-17: a worn stick resting a little off-centre is not "using the controller"."""
    pad.neutral()
    pad.p.page.wait_for_timeout(300)
    pad.axes(lx=0.22)                                      # drift: past the dead zone, but steady
    pad.p.page.wait_for_timeout(400)
    pad.p.grab()
    pad.p.page.keyboard.press("e")
    pad.p.g.wait_until(lambda: "InventoryScreen" in pad.p.g.screens[-3:], "the inventory to open", 5000)
    pad.p.page.wait_for_timeout(600)
    try:
        assert pad.cursor() is None, "drift switched the menu to the controller cursor"
    finally:
        pad.neutral()
        pad.p.page.keyboard.press("Escape")
        pad.p.page.wait_for_timeout(300)


def test_a_drags_an_item_between_slots(qol, pad):
    qol.con.run(f"item replace entity {ME} hotbar.0 with emerald 5")
    pad.p.page.wait_for_timeout(300)
    n = len(pad.p.g.screens)
    pad.tap(Y)
    pad.p.g.wait_until(lambda: "InventoryScreen" in pad.p.g.screens[n:], "the inventory to open", 5000)
    pad.axes(lx=0.5)
    pad.p.page.wait_for_timeout(100)
    pad.steer_to(pad.p.player_inv_slot_xy(0))
    pad.tap(A)                                            # pick up
    pad.steer_to(pad.p.player_inv_slot_xy(20))
    pad.tap(A)                                            # put down
    pad.p.page.wait_for_timeout(400)
    slots = qol.con.inv(ME)["slots"]
    assert "0" not in slots and "20" in slots, slots
    pad.tap(B)


def test_x_tap_drops_one_and_x_hold_drops_the_stack(qol, pad):
    qol.con.run(f"item replace entity {ME} weapon.mainhand with cobblestone 10")
    pad.p.page.wait_for_timeout(300)
    held = lambda: qol.con.inv(ME)["slots"].get(str(qol.con.inv(ME)["held"]))
    pad.tap(X_BTN)
    pad.p.page.wait_for_timeout(400)
    assert held()["amount"] == 9, held()
    pad.button(X_BTN, 1)
    pad.p.page.wait_for_timeout(800)                       # past the 400 ms hold
    pad.button(X_BTN, 0)
    pad.p.page.wait_for_timeout(500)
    assert held() is None, held()                          # the whole stack, and no extra single drop on release


def test_dpad_down_tap_picks_the_block(qol, pad):
    block = (X, GROUND, Z + 2)
    qol.scene.set(*block, "oak_planks")
    qol.con.run(f"item replace entity {ME} hotbar.5 with oak_planks 3")
    pad.p.key("1")                                          # slot 0 selected
    pad.p.aim(X, GROUND, Z, block)
    pad.tap(DOWN)
    pad.p.page.wait_for_timeout(300)
    assert qol.con.inv(ME)["held"] == 5


def test_right_stick_click_is_push_to_talk(qol, pad):
    # the voice bridge is frozen (review CIN-15): its own log of push-to-talk calls, not a monkeypatch
    log = lambda: json.loads(pad.p.g.js("() => window.__smpVoice.debug()"))["ptt"]
    n = len(log())
    pad.button(RS, 1)
    pad.p.page.wait_for_timeout(300)
    pad.button(RS, 0)
    pad.p.page.wait_for_timeout(300)
    got = log()
    assert got[-2:] == [True, False] and (len(got) > n or len(got) == 8), got   # the log keeps the last 8


def test_push_to_talk_keeps_working_with_the_inventory_open(qol, pad):
    """Skeptic sr: the V key talks with the inventory open (owner), the stick click must too. It used to stop the
    moment a screen opened and could not start in one, so a controller player sorting a chest went silent mid-call."""
    g = pad.p.g
    state = lambda: json.loads(g.js("() => window.__smpVoice.debug()"))["state"]
    g.js("() => { window.__smpVoice.set('on', 'true'); window.__smpVoice.set('mode', 'ptt'); window.__smpVoice.askMic(); }")
    g.wait_until(lambda: json.loads(g.js("() => window.__smpVoice.debug()"))["mic"] == "ok", "the microphone", 10000)
    pad.button(RS, 1)
    try:
        g.wait_until(lambda: state() == "talking", "the stick click talks", 5000)
        n = len(g.screens)
        pad.tap(Y)
        g.wait_until(lambda: "InventoryScreen" in g.screens[n:], "the inventory to open", 5000)
        pad.p.page.wait_for_timeout(600)
        assert state() == "talking", "opening the inventory cut the call"
        pad.button(RS, 0)
        g.wait_until(lambda: state() == "idle", "let go: off", 5000)
        pad.button(RS, 1)
        g.wait_until(lambda: state() == "talking", "the stick click talks with the inventory open", 5000)
        pad.tap(B)                                         # close it: still talking, the stick never went up
        g.wait_until(lambda: g.screens[-1] == "-", "the inventory to close", 5000)
        pad.p.page.wait_for_timeout(600)
        assert state() == "talking", "closing the inventory cut the call"
        pad.connected(False)                               # the pad dies with the stick held: the mic must close
        g.wait_until(lambda: state() == "idle", "pad gone: off", 5000)
        pad.connected(True)
    finally:
        pad.button(RS, 0)
    g.wait_until(lambda: state() == "idle", "off at the end", 5000)


def test_a_pad_switched_off_and_on_still_works(qol, pad):
    """Owner's DualSense on Linux: after a power cycle the browser lists it twice; the stale first entry still says
    connected but never changes. The pad that sent input last must win."""
    pad.p.g.js("""() => {
        const idle = {id: 'stale', index: 0, connected: true, mapping: 'standard', timestamp: 1,
                      axes: [0, 0, 0, 0], buttons: new Array(17).fill(0).map(() => ({value: 0, pressed: false}))};
        navigator.getGamepads = function () {
            const p = window.__pad;
            return [idle, {id: 'live', index: 1, connected: true, mapping: 'standard', timestamp: performance.now(),
                           axes: p.axes.slice(), buttons: p.buttons.map(v => ({value: v, pressed: v > 0.5}))}];
        }; }""")
    before = pos(qol)
    pad.axes(ly=-1.0)
    pad.p.page.wait_for_timeout(800)
    pad.axes()
    pad.p.page.wait_for_timeout(400)
    assert pos(qol)["z"] - before["z"] > 1.0


def by_tab(g, here, target):
    """Open `target` from screen `here` by trying each Tab position (focus order differs per screen)."""
    g.wait_screen(lambda s: s == here, 10000)
    for k in range(0, 12):
        for _ in range(k):
            g.page.keyboard.press("Tab")
            g.page.wait_for_timeout(120)
        g.page.keyboard.press("Enter")
        g.page.wait_for_timeout(600)
        if g.screens[-1] == target:
            return
        if g.screens[-1] != here:
            g.page.keyboard.press("Escape")                   # opened something else: back
            g.wait_screen(lambda s: s == here, 5000)
    raise AssertionError(f"{target} not reachable from {here}: {g.screens[-8:]}")


def test_the_controller_page_lists_the_buttons(qol, pad):
    """Discovery (owner rule): Options → Controls → Controller is always there, pad or not."""
    g = pad.p.g
    g.page.keyboard.press("Escape")
    g.wait_screen(lambda s: s == "PauseScreen", 10000)
    for _ in range(3):                                        # from the end: Disconnect, World Options, Options
        g.page.keyboard.press("Shift+Tab")
        g.page.wait_for_timeout(150)
    g.page.keyboard.press("Enter")
    by_tab(g, "OptionsScreen", "SmpControls")               # vanilla Controls, with our extra entry
    # the Controls list is mostly toggles (Enter would change a setting): come from the end instead, where
    # "Controller..." is the last entry before Done
    for k in range(1, 4):
        for _ in range(k):
            g.page.keyboard.press("Shift+Tab")
            g.page.wait_for_timeout(120)
        g.page.keyboard.press("Enter")
        g.page.wait_for_timeout(600)
        if g.screens[-1] == "SmpControlsScreen":
            break
        if g.screens[-1] == "OptionsScreen":                  # that was Done
            by_tab(g, "OptionsScreen", "SmpControls")
    assert g.screens[-1] == "SmpControlsScreen", g.screens[-8:]
    pad.p.screenshot("controller-page")
    for _ in range(4):
        g.page.keyboard.press("Escape")
        g.page.wait_for_timeout(300)


def near(a, b, tol=3):
    return a is not None and abs(a[0] - b[0]) <= tol and abs(a[1] - b[1]) <= tol


def test_console_cursor_dpad_jumps_slots_and_the_stick_settles_on_one(qol, pad):
    n = len(pad.p.g.screens)
    pad.tap(Y)
    pad.p.g.wait_until(lambda: "InventoryScreen" in pad.p.g.screens[n:], "the inventory to open", 5000)
    pad.p.page.wait_for_timeout(300)
    pad.steer_to(pad.p.player_inv_slot_xy(0))
    pad.tap(RIGHT)
    assert near(pad.cursor(), pad.p.player_inv_slot_xy(1)), pad.cursor()
    pad.tap(UP)                                              # the main inventory row above the hotbar
    assert near(pad.cursor(), pad.p.player_inv_slot_xy(28)), pad.cursor()
    pad.tap(LEFT)
    assert near(pad.cursor(), pad.p.player_inv_slot_xy(27)), pad.cursor()
    # a short nudge, then let go: it settles on a slot centre, not between two
    pad.axes(lx=0.6)
    pad.p.page.wait_for_timeout(90)
    pad.axes()
    pad.p.page.wait_for_timeout(200)
    c = pad.cursor()
    assert any(near(c, pad.p.player_inv_slot_xy(s)) for s in range(36)), c
    pad.tap(B)


def test_connect_and_disconnect_show_a_toast(qol, pad):
    g = pad.p.g
    n = len(g.console)
    g.js("() => window.__smpPadEv.push('+DualSense Wireless Controller (STANDARD GAMEPAD Vendor: 054c Product: 0ce6)')")
    g.wait_until(lambda: g.js("() => window.__smpPadEv.length") == 0, "the event to be taken", 3000)
    g.page.wait_for_timeout(1500)
    pad.p.screenshot("controller-toast")
    g.page.wait_for_timeout(1500)
    pad.p.screenshot("controller-toast-3s")
    g.js("() => window.__smpPadEv.push('-DualSense Wireless Controller (STANDARD GAMEPAD Vendor: 054c Product: 0ce6)')")
    g.wait_until(lambda: g.js("() => window.__smpPadEv.length") == 0, "the event to be taken", 3000)
    assert not [c for c in g.console[n:] if "pad toast" in c], g.console[n:]


def test_typing_in_chat_with_only_a_controller(qol, pad):
    """On-screen keyboard: Back opens chat, d-pad + A type, LB/RB move the text cursor, Start sends (owner: typing with only a controller)."""
    g = pad.p.g
    n = len(g.screens)
    pad.tap(BACK)
    g.wait_until(lambda: "ChatScreen" in g.screens[n:], "chat", 5000)
    g.wait_until(lambda: g.js("() => { const k = document.getElementById('smp-osk'); return !!k && k.style.display !== 'none'; }"),
                 "the on-screen keyboard", 3000)
    # starts on 'q' (row 1, col 0): h = row 2 col 5, i = row 1 col 7
    pad.tap(DOWN)
    for _ in range(5):
        pad.tap(RIGHT)
    pad.tap(A)
    pad.tap(UP)
    for _ in range(2):
        pad.tap(RIGHT)
    pad.tap(Y)                                               # shift: the next letter is a capital
    pad.tap(A)
    pad.tap(LB)                                              # text cursor left (an arrow key: SDLKeymap edit)
    pad.tap(A)                                               # 'i' again, now between h and I
    pad.tap(X_BTN)                                           # space
    pad.tap(B)                                               # ...and delete it again
    c = len(g.console)
    pad.tap(START)                                           # send
    from qol_fixtures import chat_lines
    g.wait_until(lambda: any(line.endswith("» hiI") for line in chat_lines(g, c)), "hiI in chat", 8000)
    g.wait_until(lambda: g.js("() => { const k = document.getElementById('smp-osk'); return !k || k.style.display === 'none'; }"),
                 "the keyboard to go away", 3000)


def turned(qol, pad, rx=0.0, ry=0.0, ms=500):
    a = pos(qol)
    pad.axes(rx=rx, ry=ry)
    pad.p.page.wait_for_timeout(ms)
    pad.axes()
    pad.p.page.wait_for_timeout(400)
    b = pos(qol)
    return (b["yaw"] - a["yaw"] + 540) % 360 - 180, b["pitch"] - a["pitch"]


def test_look_speed_and_invert_settings(qol, pad):
    g = pad.p.g
    try:
        g.js("() => { localStorage.setItem('smp.pad.look', '1.0'); localStorage.removeItem('smp.pad.invert'); }")
        pad.p.page.wait_for_timeout(1300)                    # settings are re-read once a second
        base, _ = turned(qol, pad, rx=1.0, ms=250)       # short: 2x must stay under a half turn
        g.js("() => localStorage.setItem('smp.pad.look', '2.0')")
        pad.p.page.wait_for_timeout(1300)
        fast, _ = turned(qol, pad, rx=1.0, ms=250)
        assert fast > base * 1.5, (base, fast)
        qol.con.run(f"tp {ME} ~ ~ ~ ~ 0")
        pad.p.page.wait_for_timeout(400)
        _, down = turned(qol, pad, ry=0.6, ms=300)           # stick down = look down (pitch up)
        g.js("() => localStorage.setItem('smp.pad.invert', '1')")
        pad.p.page.wait_for_timeout(1300)
        qol.con.run(f"tp {ME} ~ ~ ~ ~ 0")
        pad.p.page.wait_for_timeout(400)
        _, inv = turned(qol, pad, ry=0.6, ms=300)
        assert down > 3 and inv < -3, (down, inv)
    finally:
        g.js("() => { localStorage.removeItem('smp.pad.look'); localStorage.removeItem('smp.pad.invert'); }")
        pad.p.page.wait_for_timeout(1300)


def test_dpad_presses_menu_buttons(qol, pad):
    g = pad.p.g
    n = len(g.screens)
    pad.tap(START)                                           # pause
    g.wait_until(lambda: "PauseScreen" in g.screens[n:], "the pause menu", 5000)
    pad.tap(DOWN)                                            # focus the first button: Back to Game
    pad.tap(A)
    g.wait_until(lambda: g.screens[-1] == "-", "back in the game", 5000)


def test_spectator_bumpers_change_fly_speed_not_the_hotbar(qol, pad):
    qol.con.run(f"gamemode spectator {ME}")
    try:
        pad.p.page.wait_for_timeout(500)
        h0 = qol.con.inv(ME)["held"]
        pad.tap(RB)
        pad.tap(RB)
        assert qol.con.inv(ME)["held"] == h0
    finally:
        qol.con.run(f"gamemode survival {ME}")


def test_bumpers_switch_creative_tabs(qol, pad):
    qol.con.run(f"gamemode creative {ME}")
    g = pad.p.g
    try:
        n = len(g.screens)
        pad.tap(Y)
        g.wait_until(lambda: "CreativeModeInventoryScreen" in g.screens[n:], "the creative inventory", 5000)
        pad.p.page.wait_for_timeout(500)
        pad.tap(RB)
        pad.tap(RB)
        pad.p.page.wait_for_timeout(500)
        pad.p.screenshot("creative-tabs")
        assert g.screens[-1] == "CreativeModeInventoryScreen"   # still in it (a tab click, not a close)
        pad.tap(B)
    finally:
        qol.con.run(f"gamemode survival {ME}")


def test_holding_back_opens_the_quick_menu_and_a_tap_still_opens_chat(qol, pad):
    """Back: tap = chat (on release), hold = the quick menu (hide HUD, coordinates, advancements, people, mute...)."""
    g = pad.p.g
    n = len(g.screens)
    pad.button(BACK)
    pad.p.page.wait_for_timeout(700)
    pad.button(BACK, 0)
    g.wait_until(lambda: "SmpPadMenu" in g.screens[n:], "the quick menu", 5000)
    assert "ChatScreen" not in g.screens[n:]                # a hold isn't a tap
    pad.p.page.wait_for_timeout(300)
    m = len(g.screens)
    pad.tap(DOWN)                                            # focus: Hide HUD
    pad.tap(DOWN)                                            # Advancements
    pad.tap(A)
    g.wait_until(lambda: any("Advancement" in s for s in g.screens[m:]), "advancements from the quick menu", 5000)
    pad.tap(B)
    g.wait_until(lambda: g.screens[-1] == "-", "back in the world", 5000)
    n = len(g.screens)
    pad.tap(BACK)
    g.wait_until(lambda: "ChatScreen" in g.screens[n:], "chat from a tap", 5000)
    pad.tap(BACK)                                            # closes chat again (on-screen keyboard: Back = Esc)
    g.wait_until(lambda: g.screens[-1] == "-", "chat closed", 5000)


def test_holding_y_spreads_one_item_per_slot(qol, pad):
    """Y held while the cursor moves = a right-drag: one item in every slot it passes."""
    qol.con.run(f"item replace entity {ME} hotbar.0 with cobblestone 4")
    pad.p.page.wait_for_timeout(300)
    g = pad.p.g
    n = len(g.screens)
    pad.tap(Y)
    g.wait_until(lambda: "InventoryScreen" in g.screens[n:], "the inventory", 5000)
    pad.p.page.wait_for_timeout(300)
    pad.steer_to(pad.p.player_inv_slot_xy(0))
    pad.tap(A)                                               # the stack on the cursor
    pad.p.page.wait_for_timeout(200)
    pad.steer_to(pad.p.player_inv_slot_xy(9))
    pad.button(Y)
    pad.p.page.wait_for_timeout(150)
    pad.tap(RIGHT)                                           # slot to slot with Y still down
    pad.tap(RIGHT)
    pad.button(Y, 0)
    pad.p.page.wait_for_timeout(400)
    slots = qol.con.inv(ME)["slots"]
    assert all(slots.get(str(i), {}).get("amount") == 1 for i in (9, 10, 11)), slots


def test_holding_rt_on_a_mob_keeps_hitting(qol, pad):
    """1.8 combat (SmpCombat.Repeat): holding RT on a mob re-hits every 10 ticks, like clicking at the hit window."""
    qol.con.run("kill @e[type=pig,tag=pr]")
    qol.con.run(f"summon pig {X + 0.5} {GROUND} {Z + 2.5} {{NoAI:1b,Silent:1b,Tags:[\"pr\"],Health:200f,"
                f"attributes:[{{id:\"minecraft:max_health\",base:200}}]}}")
    try:
        qol.con.run(f"tp {ME} {X + 0.5} {GROUND} {Z + 0.5} 0 20")
        pad.p.page.wait_for_timeout(400)
        since = qol.con.mark
        pad.button(RT, 1)
        pad.p.page.wait_for_timeout(1600)
        pad.button(RT, 0)
        pad.p.page.wait_for_timeout(300)
        hits = [h for h in qol.con.logs("SMPCOMBAT", since) if h["event"] == "hit" and h["victim"] == "Pig"]
        assert 2 <= len(hits) <= 4, hits   # one press, then ~every 11 ticks (without the repeat: 1)
    finally:
        qol.con.run("kill @e[type=pig,tag=pr]")


def test_dpad_left_takes_a_screenshot_and_offers_the_gallery(qol, pad):
    """Owner 2026-12-14: the touch Screenshot button did nothing; d-pad left had the same flaw (a binding click never
    takes a screenshot, only the key event does). Both start the capture themselves now."""
    g = pad.p.g
    pad.p.close_any_screen()
    with g.page.expect_download(timeout=15000) as dl:
        pad.tap(LEFT)
        g.wait_screen(lambda s: s == "SmpGalleryScreen", 10000)
    assert dl.value.suggested_filename.endswith(".png")
    g.page.keyboard.press("Escape")
    g.page.wait_for_timeout(800)


def test_dpad_up_tap_is_the_camera_view_and_a_hold_pings(qol, pad):
    """QoL batch 4 #14: D-pad up keeps the camera-view tap; holding it pings the looked-at spot."""
    block = (X, GROUND, Z + 4)
    qol.scene.set(*block, "gold_block")
    pad.p.aim(X, GROUND, Z, block)
    time.sleep(1.6)                                         # any earlier ping's gap is over
    mark = qol.con.mark
    pad.tap(UP)                                             # tap: third person, no ping
    assert not qol.con.logs("SMPPING", mark), qol.con.logs("SMPPING", mark)
    pad.tap(UP)
    pad.tap(UP)                                             # back to first person (three views)
    pad.tap(UP, ms=700)                                     # hold: a ping, and no view change
    deadline = time.time() + 4
    while not qol.con.logs("SMPPING", mark) and time.time() < deadline:
        time.sleep(0.2)
    got = qol.con.logs("SMPPING", mark)
    assert got and got[-1]["player"] == ME and (got[-1]["x"], got[-1]["z"]) == (block[0], block[2]), got
