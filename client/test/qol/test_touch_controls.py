"""Phase 3 touch controls (client/smp-touch.js + overlay SmpTouch): a touch-emulated player, real touch events (CDP).

Its own browser for smpthird (test_afk_sleep and test_touch_chat, which run earlier, also use that player: a new tab
replaces the old session).
"""
import math
import time

import pytest

from fingers import Finger
from qol_fixtures import GROUND, GUI_SCALE, PLAYERS, VIEW, Driver, chat_lines

NAME = "smpthird"
X, Z = 416, 0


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
    # first time on a phone: voice asks how it should work before the mic prompt (owner 2026-12-13)
    g.wait_until(lambda: g.js("() => !!document.getElementById('smp-voice-choice')"), "the voice choice", 10000)
    r = g.js("""() => { const b = document.querySelector('#smp-voice-choice [data-mode=vad]').getBoundingClientRect();
        return [b.left + b.width / 2, b.top + b.height / 2]; }""")
    g.page.touchscreen.tap(r[0], r[1])
    g.wait_until(lambda: g.js("() => !document.getElementById('smp-voice-choice')"), "the choice closes", 5000)
    assert g.js("() => window.__smpVoice.get('mode')") == "vad"
    assert g.js("() => !document.getElementById('smp-voice-icons')"), "no badge canvas under the thumb on a phone"
    assert g.js("() => !document.getElementById('smp-radio') || getComputedStyle(document.getElementById('smp-radio')).top !== 'auto'"), \
        "a phone's radio pill stays at the top"
    assert (g.js("() => JSON.parse(window.__smpVoice.debug()).hud") or {}).get("drawn", {}) == {}, \
        "no HUD badge under the thumb on a phone either (the talk button shows the state)"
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


def facing(qol):
    p = pos(qol)
    return p["yaw"], p["z"]


def test_moving_and_looking_at_the_same_time(qol, phone, f):
    """Owner (iPhone, 2026-12-24): "only one touch at a time: you can't move with the stick and look (drag) at the same
    time". Walk, turn while walking, lift the camera finger, still walking; then the other order, with jump on top."""
    f.start(1, 200, 520)
    f.move(1, 200, 480)
    phone.page.wait_for_timeout(500)
    y0, z0 = facing(qol)
    f.start(2, 900, 300)
    f.move(2, 960, 300, steps=12, ms=600)                  # 60 px = 19 degrees: still mostly south
    phone.page.wait_for_timeout(150)
    y1, z1 = facing(qol)
    assert abs((y1 - y0 + 540) % 360 - 180) > 12, "the second finger didn't turn the view"
    assert z1 - z0 > 1.5, f"walking stopped while looking: {z1 - z0}"
    f.end(2)
    phone.page.wait_for_timeout(600)
    y2, z2 = facing(qol)
    assert z2 - z1 > 1.2, f"lifting the camera finger stopped the walk: {z2 - z1}"
    assert abs(y2 - y1) < 1
    f.end(1)
    phone.page.wait_for_timeout(400)
    z3 = pos(qol)["z"]
    phone.page.wait_for_timeout(500)
    assert abs(pos(qol)["z"] - z3) < 0.05, "still walking with no finger down"
    # looking first, then the stick, then jump as a third finger
    qol.con.run(f"tp {NAME} {X + 0.5} {GROUND} {Z + 0.5} 0 0")
    phone.page.wait_for_timeout(400)
    f.start(2, 900, 300)
    f.move(2, 930, 300)
    f.start(1, 200, 520)
    f.move(1, 200, 480)
    f.start(3, *center(phone, ".st-jump"))
    y0, z0 = facing(qol)
    top = 0
    for k in range(6):
        f.move(2, 940 + 5 * k, 300, steps=2, ms=100)
        top = max(top, pos(qol)["y"] - GROUND)
    y1, z1 = facing(qol)
    assert top > 0.3 and z1 - z0 > 1.5 and abs((y1 - y0 + 540) % 360 - 180) > 5, (top, z1 - z0, y1 - y0)
    f.end(1)                                                # the stick first: jump and look go on, walking ends
    phone.page.wait_for_timeout(700)
    z2, y2 = pos(qol)["z"], pos(qol)["yaw"]
    f.move(2, 1000, 300)
    phone.page.wait_for_timeout(200)
    assert abs(pos(qol)["yaw"] - y2) > 5 and abs(pos(qol)["z"] - z2) < 0.3
    f.end(3)
    f.end(2)
    phone.page.wait_for_timeout(900)
    assert abs(pos(qol)["y"] - GROUND) < 0.01, "still jumping with no finger down"


def test_breaking_a_block_while_walking_into_it_and_looking(qol, phone, f):
    """Attack as the third finger, and a menu that opens under all three: nothing stays held after it closes."""
    qol.scene.set(X, GROUND, Z + 2, "dirt")
    aim(qol, phone, (X, GROUND, Z + 2))
    f.start(3, *center(phone, ".st-attack"))
    f.start(2, 900, 300)
    f.start(1, 200, 520)
    f.move(2, 903, 301, steps=2, ms=60)
    t0 = time.time()
    while time.time() - t0 < 6 and not qol.con.block(X, GROUND, Z + 2)["type"].endswith("air"):
        time.sleep(0.1)
    assert qol.con.block(X, GROUND, Z + 2)["type"].endswith("air")
    f.move(1, 200, 480)
    phone.page.wait_for_timeout(300)
    phone.page.keyboard.press("e")
    phone.wait_until(lambda: phone.screens[-1] == "InventoryScreen", "the inventory", 5000)
    for i in (1, 2, 3):
        f.end(i)
    phone.page.keyboard.press("Escape")
    phone.wait_until(lambda: phone.screens[-1] == "-", "back in the world", 5000)
    phone.page.wait_for_timeout(400)
    a = pos(qol)
    qol.scene.set(X, GROUND, Z + 5, "dirt")
    phone.page.wait_for_timeout(800)
    b = pos(qol)
    assert abs(a["z"] - b["z"]) < 0.05 and a["yaw"] == b["yaw"], (a, b)


def center(g, sel, text=None):
    return g.js("""([s, t]) => { const b = [...document.querySelectorAll(s)].find(e => !t || e.textContent.startsWith(t));
        if (b.closest('.st-panel')) { b.scrollIntoView({block: 'nearest'}); }      // the "…" menu is taller than the screen
        const r = b.getBoundingClientRect(); return [r.left + r.width / 2, r.top + r.height / 2]; }""", [sel, text])


def set_screen_taps(g, f, on):
    """Through the UI: More, Touch settings, the Screen taps row until it says what we want, Done."""
    f.tap(*center(g, ".st-top [aria-label='More']"))
    f.tap(*center(g, ".st-menu .st-item", "Touch settings"))
    want = "tap use" if on else "look only"
    for _ in range(3):
        if want in g.js("() => [...document.querySelectorAll('.st-settings .st-item')].find(e => e.textContent.startsWith('Screen taps')).textContent"):
            break
        f.tap(*center(g, ".st-settings .st-item", "Screen taps"))
    f.tap(*center(g, ".st-settings .st-item", "Done"))
    g.page.wait_for_timeout(300)


@pytest.fixture
def taps(phone, f):
    set_screen_taps(phone, f, True)
    yield
    set_screen_taps(phone, f, False)


def test_screen_taps_are_look_only_by_default(qol, phone, f):
    qol.con.run(f"item replace entity {NAME} weapon.mainhand with stone 4")
    qol.scene.set(X, GROUND, Z + 3, "dirt")
    aim(qol, phone, (X, GROUND - 1, Z + 2), dy=1.0)
    f.tap(900, 360)
    f.hold(900, 360, 1500)
    assert qol.con.block(X, GROUND, Z + 2)["type"].endswith("air")      # the tap placed nothing
    aim(qol, phone, (X, GROUND, Z + 3))
    f.hold(900, 360, 1500)
    assert qol.con.block(X, GROUND, Z + 3)["type"] == "dirt"          # the hold broke nothing


def test_use_and_attack_buttons_place_break_and_hit(qol, phone, f):
    qol.con.run(f"item replace entity {NAME} weapon.mainhand with stone 4")
    aim(qol, phone, (X, GROUND - 1, Z + 2), dy=1.0)
    f.tap(*center(phone, ".st-use"))
    assert qol.con.block(X, GROUND, Z + 2)["type"] == "stone"
    qol.con.run(f"item replace entity {NAME} weapon.mainhand with air")
    qol.scene.set(X, GROUND, Z + 2, "dirt")
    aim(qol, phone, (X, GROUND, Z + 2))
    x, y = center(phone, ".st-attack")
    f.start(3, x, y)
    t0 = time.time()
    while time.time() - t0 < 6 and not qol.con.block(X, GROUND, Z + 2)["type"].endswith("air"):
        time.sleep(0.1)
    f.end(3)
    assert qol.con.block(X, GROUND, Z + 2)["type"].endswith("air")
    qol.con.run("kill @e[type=pig,tag=tp]")
    qol.con.run(f"summon pig {X + 0.5} {GROUND} {Z + 2.5} {{NoAI:1b,Silent:1b,Tags:[\"tp\"]}}")
    try:
        aim(qol, phone, (X, GROUND, Z + 2), dy=0.5)
        phone.js("""() => { const b = document.querySelector('.st-attack');     // press + release inside one frame
            for (const t of ['pointerdown', 'pointerup']) { b.dispatchEvent(new PointerEvent(t, { pointerId: 9,
                pointerType: 'touch', bubbles: true, cancelable: true })); } }""")
        t0 = time.time()
        while time.time() - t0 < 3 and pig_health(qol) >= 10.0:
            time.sleep(0.1)
        assert pig_health(qol) < 10.0
    finally:
        qol.con.run("kill @e[type=pig,tag=tp]")


def test_tap_places_and_hold_breaks(qol, phone, f, taps):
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


def test_a_wobbly_hold_still_breaks(qol, phone, f, taps):
    """A thumb held to break moves a few px; that used to count as a look drag and broke nothing."""
    qol.scene.set(X, GROUND, Z + 2, "dirt")
    aim(qol, phone, (X, GROUND, Z + 2))
    f.start(3, 900, 360)
    f.move(3, 906, 352, steps=4, ms=120)                   # 14 px of wobble inside the hold time
    t0 = time.time()
    while time.time() - t0 < 6 and not qol.con.block(X, GROUND, Z + 2)["type"].endswith("air"):
        time.sleep(0.1)
    f.end(3)
    assert qol.con.block(X, GROUND, Z + 2)["type"].endswith("air")


def pig_health(qol):
    m = qol.con.run("data get entity @e[type=pig,tag=tp,limit=1] Health", expect=r"data: ([\d.]+)f")
    return float(m.group(1))


def test_a_tap_hits_a_mob_but_feeds_it_food(qol, phone, f, taps):
    qol.con.run("kill @e[type=pig,tag=tp]")
    qol.con.run(f"summon pig {X + 0.5} {GROUND} {Z + 2.5} {{NoAI:1b,Silent:1b,Tags:[\"tp\"]}}")
    try:
        aim(qol, phone, (X, GROUND, Z + 2), dy=0.5)
        qol.con.run(f"item replace entity {NAME} weapon.mainhand with carrot 4")
        phone.page.wait_for_timeout(300)
        f.tap(900, 360)
        phone.page.wait_for_timeout(600)
        assert pig_health(qol) == 10.0                    # food in hand: the tap feeds, never hits
        qol.con.run(f"item replace entity {NAME} weapon.mainhand with air")
        phone.page.wait_for_timeout(300)
        f.tap(900, 360)
        t0 = time.time()
        while time.time() - t0 < 3 and pig_health(qol) >= 10.0:
            time.sleep(0.1)
        assert pig_health(qol) < 10.0                     # empty hand: the tap hits
    finally:
        qol.con.run("kill @e[type=pig,tag=tp]")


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
    # slide along it (review CIN-26): the slot follows the finger, and a slow slide never drops the held item
    qol.con.run(f"item replace entity {NAME} hotbar.0 with cobblestone 10")
    qol.con.run(f"item replace entity {NAME} hotbar.4 with dirt 3")
    f.start(7, x - w / 2 + w / 9 * 0.5, y)
    f.move(7, x - w / 2 + w / 9 * 4.5, y, steps=8, ms=800)
    phone.page.wait_for_timeout(200)
    f.end(7)
    phone.page.wait_for_timeout(300)
    inv = qol.con.inv(NAME)
    assert inv["held"] == 4, inv
    assert inv["slots"]["0"]["amount"] == 10 and inv["slots"]["4"]["amount"] == 3, "a slide dropped something"


def test_inventory_tap_moves_and_long_press_splits(qol, phone, f):
    from qol_fixtures import Driver
    qol.con.run(f"item replace entity {NAME} hotbar.0 with cobblestone 10")
    n = len(phone.screens)
    x, y, _, _ = rect(phone, ".st-top [aria-label='Inventory']")
    f.tap(x, y)
    phone.wait_until(lambda: "InventoryScreen" in phone.screens[n:], "the inventory", 5000)
    phone.page.wait_for_timeout(400)
    geo = Driver(phone, NAME, qol.con)                   # slot geometry from the live canvas (GUI scale may not be 3)
    s0 = geo.player_inv_slot_xy(0)
    s20 = geo.player_inv_slot_xy(20)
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


def open_chat(phone, f):
    n = len(phone.screens)
    x, y, _, _ = rect(phone, ".st-top [aria-label='Chat']")
    f.tap(x, y)
    phone.wait_until(lambda: "ChatScreen" in phone.screens[n:], "chat", 5000)
    phone.wait_until(lambda: phone.js("() => document.querySelector('.tc-field').classList.contains('smp-chatbar')"),
                     "the chat bar", 3000)


def said(phone, n, text):
    return any(line.endswith("» " + text) for line in chat_lines(phone, n))


def test_chat_history_backspace_and_command_completion(qol, phone, f):
    """Checklist #20: older / newer recall sent messages, Backspace edits recalled text, complete = Tab."""
    msg = f"hist{int(time.time()) % 100000}"
    open_chat(phone, f)
    phone.page.tap(".tc-field")
    phone.page.keyboard.type(msg)
    n = len(phone.console)
    phone.page.keyboard.press("Enter")
    phone.wait_until(lambda: said(phone, n, msg), "the message", 8000)

    open_chat(phone, f)
    phone.page.tap(".tc-field")
    x, y, _, _ = rect(phone, ".st-older")
    f.tap(x, y)                                            # the last sent message is back in the chat line
    assert phone.js("() => document.activeElement === document.querySelector('.tc-field')"), "the keyboard went away"
    phone.page.keyboard.press("Backspace")                 # the field is empty: this must still edit the game's line
    n = len(phone.console)
    phone.page.keyboard.press("Enter")
    phone.wait_until(lambda: said(phone, n, msg[:-1]), "the recalled, edited message", 8000)

    open_chat(phone, f)
    phone.page.tap(".tc-field")
    phone.page.keyboard.type("/vaul")
    phone.page.wait_for_timeout(800)                       # the server's suggestions
    x, y, _, _ = rect(phone, ".st-complete")
    f.tap(x, y)
    n = len(phone.screens)
    phone.page.keyboard.press("Enter")                     # "/vault" (completed) opens the vault
    phone.wait_until(lambda: "ContainerScreen" in phone.screens[n:], "/vault completed + run", 8000)


def test_people_nearby_from_the_more_menu(qol, phone, f):
    x, y, _, _ = rect(phone, ".st-top [aria-label='More']")
    f.tap(x, y)
    pos_ = phone.js("""() => { const b = [...document.querySelectorAll('.st-menu .st-item')]
        .find(e => e.textContent === 'People nearby'); const r = b.getBoundingClientRect();
        return [r.left + r.width / 2, r.top + r.height / 2]; }""")
    n = len(phone.screens)
    f.tap(*pos_)
    phone.wait_until(lambda: any("People" in s for s in phone.screens[n:]), "the People nearby screen", 5000)


def test_world_map_from_the_more_menu(qol, phone, f):
    """Review DOC-19: phones have no J key; the "…" menu opens the world map."""
    x, y, _, _ = rect(phone, ".st-top [aria-label='More']")
    f.tap(x, y)
    pos_ = phone.js("""() => { const b = [...document.querySelectorAll('.st-menu .st-item')]
        .find(e => e.textContent === 'World map'); b.scrollIntoView({block: 'center'}); const r = b.getBoundingClientRect();
        return [r.left + r.width / 2, r.top + r.height / 2]; }""")
    phone.page.wait_for_timeout(300)
    n = len(phone.screens)
    f.tap(*pos_)
    phone.wait_until(lambda: any("SmpMapScreen" in s for s in phone.screens[n:]), "the world map", 5000)
    phone.page.keyboard.press("Escape")
    phone.page.wait_for_timeout(300)


def test_scrolling_the_more_menu_presses_nothing(qol, phone, f):
    """Touch pointers stay captured by the button they start on, so lifting after a scroll pressed that button."""
    x, y, _, _ = rect(phone, ".st-top [aria-label='More']")
    f.tap(x, y)
    pos_ = phone.js("""() => { const b = [...document.querySelectorAll('.st-menu .st-item')]
        .find(e => e.textContent === 'People nearby'); const r = b.getBoundingClientRect();
        return [r.left + r.width / 2, r.top + r.height / 2]; }""")
    n = len(phone.screens)
    # what iOS sends while the panel scrolls: no pointercancel, the release lands on the button the finger began on
    phone.js("""([x, y]) => { const b = document.elementFromPoint(x, y);
        const pe = (t, yy) => b.dispatchEvent(new PointerEvent(t, { pointerId: 7, pointerType: 'touch', bubbles: true,
            cancelable: true, clientX: x, clientY: yy }));
        pe('pointerdown', y); for (let i = 1; i <= 6; i++) { pe('pointermove', y - 10 * i); } pe('pointerup', y - 60); }""",
             pos_)
    time.sleep(1.0)
    assert not any("People" in s for s in phone.screens[n:])
    assert phone.js("() => document.querySelector('.st-menu').classList.contains('open')")
    f.tap(*pos_)
    phone.wait_until(lambda: any("People" in s for s in phone.screens[n:]), "the People nearby screen", 5000)


def test_spectator_fly_speed_buttons_and_sneak_held_while_flying(qol, phone, f):
    qol.con.run(f"gamemode spectator {NAME}")
    try:
        phone.wait_until(lambda: phone.js("() => getComputedStyle(document.querySelector('.st-faster')).display") == "flex",
                         "the fly speed buttons", 5000)
        assert not phone.js("() => document.getElementById('smp-touch').classList.contains('st-chat')")
        slow = speed(qol, phone, f, 35)
        x, y, _, _ = rect(phone, ".st-faster")
        for _ in range(6):
            f.tap(x, y)
        fast = speed(qol, phone, f, 35)
        assert fast > slow * 1.3, (slow, fast)
        # flying: the sneak button is held (fly down), not latched
        qol.con.run(f"tp {NAME} {X + 0.5} {GROUND + 12} {Z + 0.5} 0 0")
        phone.page.wait_for_timeout(500)
        y0 = pos(qol)["y"]
        sx, sy, _, _ = rect(phone, ".st-sneak")
        f.hold(sx, sy, 700)
        y1 = pos(qol)["y"]
        phone.page.wait_for_timeout(600)
        assert y1 < y0 - 1.0, (y0, y1)
        assert abs(pos(qol)["y"] - y1) < 0.2, "kept flying down after letting go"
        assert not phone.js("() => document.querySelector('.st-sneak').classList.contains('latched')")
    finally:
        x, y, _, _ = rect(phone, ".st-slower")
        for _ in range(6):
            f.tap(x, y)
        qol.con.run(f"gamemode survival {NAME}")
        phone.page.wait_for_timeout(300)
    assert phone.js("() => getComputedStyle(document.querySelector('.st-faster')).display") == "none"


def test_touch_screens_start_on_voice_activated(qol, phone, f):
    """No V key on a phone: voice-activated until the player picks a mode (fresh profile here)."""
    assert phone.js("() => matchMedia('(pointer: coarse)').matches && !matchMedia('(any-pointer: fine)').matches")
    assert phone.js("() => window.__smpVoice.get('mode')") == "vad"


def test_talk_button_mutes_when_voice_activated(qol, phone, f):
    phone.js("() => window.__smpVoice.set('mode', 'vad')")
    x, y, _, _ = rect(phone, ".st-talk")
    f.tap(x, y)
    assert phone.js("() => document.querySelector('.st-talk').classList.contains('latched')")    # muted
    f.tap(x, y)
    assert not phone.js("() => document.querySelector('.st-talk').classList.contains('latched')")


def test_talk_button_is_push_to_talk(qol, phone, f):
    phone.js("() => window.__smpVoice.set('mode', 'ptt')")
    import json
    n = len(json.loads(phone.js("() => window.__smpVoice.debug()"))["ptt"])
    x, y, _, _ = rect(phone, ".st-talk")
    f.hold(x, y, 400)
    log = json.loads(phone.js("() => window.__smpVoice.debug()"))["ptt"]
    assert log[-2:] == [True, False] and len(log) > n or len(log) == 8, log


def test_radio_on_a_phone_talk_button_survives_a_second_finger_and_never_sticks(qol, phone, f):
    """Skeptic sr: a radio in the hand makes the talk button a transmitter for a whole channel. It must hold while the
    other thumb turns the camera, let go when the finger slides off and lifts elsewhere or the app goes to the
    background, and the pill must say what the mic does; tuning works by tapping the dial."""
    import json
    from qol_fixtures import stack_mod
    v = lambda: json.loads(phone.js("() => window.__smpVoice.debug()"))
    shots = stack_mod.STACK / "shots"
    shots.mkdir(exist_ok=True)

    def until(cond, what, timeout=10):
        end = time.time() + timeout
        while not cond():
            assert time.time() < end, f"{what}: {v()}"
            phone.page.wait_for_timeout(150)
    phone.js("() => { window.__smpVoice.set('mode', 'ptt'); window.__smpVoice.askMic(); }")
    assert qol.con.test("state", "radio-item", f"{NAME} 17")["given"]
    try:
        until(lambda: v()["mic"] == "ok" and v()["radio"]["tx"] == 17, "mic + radio in the hand")
        until(lambda: v()["radio"]["pill"] == "radio CH 17 | hold talk", "the pill names the talk button")
        phone.page.screenshot(path=str(shots / "sk-sr-phone-held.png"))
        x, y, _, _ = rect(phone, ".st-talk")
        f.start(1, x, y)
        until(lambda: v()["state"] == "talking" and v()["radio"]["pill"] == "TX | CH 17", "holding talk: on the air")
        phone.page.screenshot(path=str(shots / "sk-sr-phone-tx.png"))
        yaw = pos(qol)["yaw"]
        f.start(2, VIEW[0] * 0.6, VIEW[1] * 0.55)            # the other thumb turns the camera
        f.move(2, VIEW[0] * 0.8, VIEW[1] * 0.6)
        phone.page.wait_for_timeout(300)
        assert abs(pos(qol)["yaw"] - yaw) > 3, "the second finger turned the view"
        assert v()["state"] == "talking", "a second finger cut the call"
        f.end(2)                                              # lift only the camera finger
        phone.page.wait_for_timeout(300)
        assert v()["state"] == "talking", "lifting the second finger cut the call"
        f.move(1, x - 250, y + 220)                           # slides off the button, lifts over the world
        f.end(1)
        until(lambda: v()["state"] == "idle" and "TX" not in v()["radio"]["pill"], "finger gone: off the air")
        f.start(1, x, y)                                      # holding, and the app goes to the background
        until(lambda: v()["state"] == "talking", "on the air again")
        phone.js("() => { Object.defineProperty(document, 'hidden', { get: () => true, configurable: true });"
                 " document.dispatchEvent(new Event('visibilitychange')); }")
        phone.js("() => { delete document.hidden; document.dispatchEvent(new Event('visibilitychange')); }")
        until(lambda: v()["state"] == "idle", "back from the background: the mic is closed")
        f.end(1)
        # voice-activated (the phone default): the pill must not say "hold talk"
        phone.js("() => window.__smpVoice.set('mode', 'vad')")
        until(lambda: v()["radio"]["pill"] in ("radio CH 17 | on air when you speak", "TX | CH 17"), "voice-activated pill")
        # tuning by touch: the use button opens the dial, a tap on +1 tunes
        n = len(phone.screens)
        f.tap(*center(phone, ".st-use"))
        phone.wait_until(lambda: "ContainerScreen" in phone.screens[n:], "the dial", 5000)
        phone.page.wait_for_timeout(500)
        phone.page.screenshot(path=str(shots / "sk-sr-phone-dial.png"))
        geo = Driver(phone, NAME, qol.con)
        f.tap(*geo.container_slot_xy(1, 5))
        until(lambda: qol.con.test("state", "radio", NAME)["held"] == 18, "a tap on +1 tunes to 18")
        phone.page.keyboard.press("Escape")
    finally:
        for i in list(f.down):
            f.end(i)
        phone.js("() => { try { delete document.hidden; } catch (e) {} window.__smpVoice.set('mode', 'vad'); }")
        qol.con.run(f"clear {NAME} minecraft:paper")


def test_no_pointer_lock_while_touch_controls_are_on(qol, phone, f):
    """After a menu closes the game asks for pointer lock; with it, a finger's moves went to the canvas and the
    joystick died (found after People nearby). The touch layer refuses it while it's on."""
    x, y, _, _ = rect(phone, ".st-top [aria-label='Inventory']")
    f.tap(x, y)
    phone.wait_until(lambda: phone.screens[-1] == "InventoryScreen", "the inventory", 5000)
    bx, by, _, _ = rect(phone, ".st-back")
    f.tap(bx, by)
    phone.wait_until(lambda: phone.screens[-1] == "-", "back in the world", 5000)
    phone.page.wait_for_timeout(500)
    assert phone.js("() => document.pointerLockElement") is None
    a = pos(qol)
    f.start(1, 200, 520)
    f.move(1, 200, 485)
    phone.page.wait_for_timeout(800)
    f.end(1)
    assert pos(qol)["z"] - a["z"] > 1.0                   # the joystick still walks


def test_a_touchscreen_laptop_keeps_its_mouse_until_touched(qol):
    """maxTouchPoints > 0 with a fine pointer (Windows touch laptop): the layer stays off (the mouse reaches the
    game) until a finger touches the screen, and goes away again when the mouse is used."""
    from conftest import Game
    name = "smpalt"
    qol.forget(name)                                      # this browser takes smpalt's session; others re-boot it
    uid = next(u for u, n in PLAYERS if n == name)
    ctx = qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]}, has_touch=True)
    # headless Chromium has no mouse device: report one, like a touch laptop (fine primary pointer, touch as well)
    ctx.add_init_script("""(() => { const real = window.matchMedia.bind(window);
        const fake = {'(pointer: coarse)': false, '(any-pointer: fine)': true, '(pointer: fine)': true};
        window.matchMedia = (q) => { const m = real(q); if (!(q in fake)) return m;
            return new Proxy(m, {get: (t, k) => k === 'matches' ? fake[q] : (typeof t[k] === 'function' ? t[k].bind(t) : t[k])}); }; })()""")
    try:
        ctx.add_cookies([qol.stack.cookie(uid)])
        g = Game(ctx.new_page(), qol.stack.base)
        g.open()
        g.wait_until(lambda: g.in_world, f"{name} in the world")
        on = "() => document.getElementById('smp-touch').classList.contains('st-on')"
        assert g.js("() => navigator.maxTouchPoints > 0 && matchMedia('(any-pointer: fine)').matches")
        assert not g.js(on)
        assert g.js("() => window.__smpVoice.get('mode')") == "ptt"       # it has a keyboard: hold V
        g.page.touchscreen.tap(VIEW[0] / 2, VIEW[1] / 2)
        g.wait_until(lambda: g.js(on), "the touch layer after a touch", 3000)
        g.page.mouse.click(VIEW[0] / 2, VIEW[1] / 2)
        g.wait_until(lambda: not g.js(on), "the layer to go away for the mouse", 3000)
    finally:
        ctx.close()


def test_holding_attack_on_a_mob_keeps_hitting(qol, phone, f):
    """1.8 combat (SmpCombat.Repeat): holding the Attack button on a mob re-hits every 10 ticks (the hit window)."""
    qol.con.run("kill @e[type=pig,tag=tp]")
    qol.con.run(f"summon pig {X + 0.5} {GROUND} {Z + 2.5} {{NoAI:1b,Silent:1b,Tags:[\"tp\"],Health:200f,"
                f"attributes:[{{id:\"minecraft:max_health\",base:200}}]}}")
    try:
        aim(qol, phone, (X, GROUND, Z + 2), dy=0.5)
        since = qol.con.mark
        x, y = center(phone, ".st-attack")
        f.start(3, x, y)
        phone.page.wait_for_timeout(1600)
        f.end(3)
        phone.page.wait_for_timeout(300)
        hits = [h for h in qol.con.logs("SMPCOMBAT", since) if h["event"] == "hit" and h["victim"] == "Pig"]
        assert 2 <= len(hits) <= 4, hits   # one press, then every 10 ticks (without the repeat: 1)
    finally:
        qol.con.run("kill @e[type=pig,tag=tp]")


def test_a_long_press_on_the_world_map_asks_before_it_adds_a_waypoint(qol, phone, f):
    """Review CMAP-17: a still finger is a right click; on the map one long-press only asks, the second adds."""
    import json

    def hud():
        s = phone.js("() => window.__smpHud || null")
        return json.loads(s) if s else {}
    phone.js("() => { window.__smpHudCmd = 'minimap'; }")
    phone.page.keyboard.press("Escape")
    phone.wait_until(lambda: phone.screens[-1] == "-", "back in the world", 5000)
    phone.wait_until(lambda: hud().get("minimap", {}).get("size", 0) > 0, "the minimap drawn", 10000)
    mm = hud()["minimap"]
    assert mm["size"] <= max(32, mm["guiH"] // 3), f"the minimap covers too much of a short screen: {mm}"   # CMAP-15
    before = len(hud().get("waypoints", []))
    phone.js("() => { window.__smpHudCmd = 'worldmap'; }")
    phone.wait_until(lambda: hud().get("mapscreen", {}).get("open"), "the map", 5000)
    cx, cy = VIEW[0] / 2 + 60, VIEW[1] / 2 + 30
    f.hold(cx, cy, 700)
    phone.wait_until(lambda: hud().get("mapscreen", {}).get("asked"), "the map asks", 3000)
    assert len(hud()["waypoints"]) == before, "one long-press added a waypoint"
    f.hold(cx, cy, 700)
    phone.wait_until(lambda: len(hud()["waypoints"]) == before + 1, "the second long-press adds it", 3000)
    phone.js("() => { window.__smpHudCmd = 'delete " + str(before) + "'; }")
    phone.page.wait_for_timeout(300)
    phone.js("() => { window.__smpHudCmd = 'worldmap off'; }")
    phone.wait_until(lambda: not hud().get("mapscreen", {}).get("open"), "the map closes", 5000)


def test_a_back_gesture_in_the_world_keeps_the_game(qol, phone, f):
    """Review CIN-9: iOS Safari's edge swipe / Android's back went back to the login page and lost the world."""
    url = phone.page.url
    phone.js("() => history.back()")
    phone.page.wait_for_timeout(800)
    assert phone.page.url == url and phone.in_world, phone.page.url
    assert phone.js("() => (document.getElementById('st-toast') || {}).textContent || ''").startswith("To leave")


def test_the_screenshot_button_takes_one_and_offers_the_gallery(qol, phone, f):
    """Owner 2026-12-14 (iPhone): the Screenshot button did nothing. A tap is F2: the picture downloads and the gallery
    window opens, as on a PC."""
    # where the Pause icon is now (the top bar hides once the window opens)
    icon, game = phone.js("""() => { const b = document.querySelector(".st-top [aria-label='Pause'] svg").getBoundingClientRect();
        const g = document.getElementById('game_frame').getBoundingClientRect();
        return [[b.left, b.top, b.width], [g.left, g.top, g.width, g.height]]; }""")
    with phone.page.expect_download(timeout=15000) as dl:
        f.tap(*center(phone, ".st-top [aria-label='Screenshot']"))
        phone.wait_screen(lambda s: s == "SmpGalleryScreen", 10000)
    assert dl.value.suggested_filename.endswith(".png")
    # owner 2026-12-14: the touch controls are in the picture (they're page elements, drawn onto it): the Pause icon's
    # left bar (x 5-7 of 16) is light grey where the game shows sky or ground
    from PIL import Image
    import stack as stack_mod
    out = stack_mod.STACK / "shots" / "touch-download.png"
    out.parent.mkdir(parents=True, exist_ok=True)
    dl.value.save_as(str(out))
    with Image.open(out) as im:
        sx, sy = im.width / game[2], im.height / game[3]
        px = im.convert("RGB").getpixel((int((icon[0] - game[0] + icon[2] * 6 / 16) * sx),
                                         int((icon[1] - game[1] + icon[2] * 8 / 16) * sy)))
    assert min(px) > 150 and max(px) - min(px) < 40, f"the Pause icon isn't in the picture: {px}"
    phone.page.keyboard.press("Escape")
    phone.page.wait_for_timeout(800)


def test_tapping_the_caption_box_brings_up_the_keyboard_and_the_caption_is_posted(qol, phone, f):
    """Owner 2026-12-14 (iPhone): tapping the caption box after a screenshot didn't open the keyboard. iOS only opens it
    for a page field focused inside the tap: a tap on any of the game's text boxes focuses the hidden field in the
    touchend (SmpTouch publishes where they are); a tap elsewhere in the menu puts it away."""
    import sqlite3
    import stack as stack_mod
    f.tap(*center(phone, ".st-top [aria-label='Screenshot']"))
    phone.wait_screen(lambda s: s == "SmpGalleryScreen", 10000)
    phone.wait_until(lambda: bool(phone.js("() => window.__smpFields || ''")), "the caption box published", 5000)
    from qol_fixtures import gui_geometry
    gs, dens, w, h = gui_geometry(phone)
    k = gs / dens                                                    # GUI px -> page px
    focused = lambda: phone.js("() => document.activeElement && document.activeElement.classList.contains('tc-field')")  # noqa: E731
    f.tap(w // 2 * k, (h - 28 - 16) * k)                             # the caption box
    assert focused(), "the tap on the caption box focuses the field (the phone keyboard comes up)"
    assert phone.js("() => document.querySelector('.tc-field').classList.contains('smp-chatbar')"), \
        "the field shows as the typing bar at the top (iOS ignored the invisible one; the box is under the keyboard)"
    phone.page.keyboard.type("from my phone")
    phone.page.wait_for_timeout(500)
    f.tap(w // 2 * k, h // 2 * k)                                    # the picture: not a text box
    assert not focused(), "a tap elsewhere puts the keyboard away"
    phone.page.wait_for_timeout(400)
    assert not phone.js("() => document.querySelector('.tc-field').classList.contains('smp-chatbar')"), "and the bar"
    with sqlite3.connect(stack_mod.STACK / "gateway.db") as c:
        before = c.execute("SELECT count(*) FROM shots").fetchone()[0]
    f.tap((w // 2 - 150 + 74) * k, (h - 28 + 10) * k)               # "Post to the gallery"
    deadline = time.time() + 30
    got = None
    while time.time() < deadline:
        with sqlite3.connect(stack_mod.STACK / "gateway.db") as c:
            rows = c.execute("SELECT caption FROM shots ORDER BY created_at").fetchall()
        if len(rows) > before:
            got = rows[-1][0]
            break
        phone.page.wait_for_timeout(300)
    assert got == "from my phone", got


IPHONE_UA = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148"


def test_on_an_iphone_the_screenshot_isnt_downloaded_and_save_to_photos_shares_it(qol, phone, f):
    """Owner 2026-12-14 (video): on iOS the download opened Safari's preview over the page and the connection dropped,
    so the gallery window never got used. There: no download; the window's "Save to Photos" opens the share sheet with
    the PNG. A tap reaches the game a frame late: if iOS refuses that (no user gesture), the next tap opens it from the
    touch itself, once (a sheet already up isn't opened twice)."""
    phone.js("""(ua) => {
        const def = (k, v) => Object.defineProperty(navigator, k, { value: v, configurable: true, writable: true });
        Object.defineProperty(navigator, 'userAgent', { get: () => ua, configurable: true });
        window.__shares = []; let n = 0;
        def('canShare', (d) => !!(d && d.files && d.files.length));
        def('share', (d) => {
            n++;
            if (n === 1) { return Promise.reject(new DOMException('no gesture', 'NotAllowedError')); }
            const x = d.files[0];
            window.__shares.push([x.name, x.type, x.size, navigator.userActivation.isActive]);
            return new Promise((ok) => { window.__shareDone = ok; });       // the sheet stays up until "Save Image"
        });
    }""", IPHONE_UA)
    downloads = []
    seen = lambda d: downloads.append(d)          # noqa: E731 (Playwright can't take a bound builtin)
    phone.page.on("download", seen)
    try:
        f.tap(*center(phone, ".st-top [aria-label='Screenshot']"))
        phone.wait_screen(lambda s: s == "SmpGalleryScreen", 10000)
        phone.page.wait_for_timeout(2000)
        assert downloads == [], "no download on an iPhone: it drops the connection there"
        assert phone.in_world
        from qol_fixtures import gui_geometry
        gs, dens, w, h = gui_geometry(phone)
        save = ((w // 2 + 11) * gs / dens, (h - 28 + 10) * gs / dens)   # "Save to Photos", the middle button
        f.tap(*save)                                  # the game's press is refused (stub: as if too late for iOS)
        phone.page.wait_for_timeout(500)
        assert phone.js("() => window.__shares.length") == 0
        f.tap(*save)                                  # armed: the touch itself opens the sheet, the game's press doesn't
        phone.wait_until(lambda: phone.js("() => window.__shares.length") >= 1, "the share sheet opens", 5000)
        phone.page.wait_for_timeout(800)
        got = phone.js("() => window.__shares")
        assert len(got) == 1, f"one sheet, not two: {got}"
        name, kind, size, active = got[0]
        assert name.endswith(".png") and kind == "image/png" and size > 10000 and active, got
        phone.js("() => window.__shareDone()")
        phone.page.wait_for_timeout(500)
        assert phone.screens[-1] == "SmpGalleryScreen", "the window stays: they can still post it"
        assert downloads == [] and phone.in_world
    finally:
        phone.page.remove_listener("download", seen)
        phone.js("() => { for (const k of ['userAgent', 'share', 'canShare']) { delete navigator[k]; } }")
        phone.page.keyboard.press("Escape")
        phone.page.wait_for_timeout(800)


def test_coordinates_in_the_menu_toggles_the_debug_screen(qol, phone, f):
    """Owner 2026-12-14: "Coordinates" did nothing (the debug screen only toggles from a real F3 key event)."""
    import json
    debug = lambda: json.loads(phone.js("() => window.__smpHud || '{}'")).get("debug")
    assert debug() is False
    f.tap(*center(phone, ".st-top [aria-label='More']"))
    f.tap(*center(phone, ".st-menu .st-item", "Coordinates"))
    phone.wait_until(lambda: debug() is True, "the debug screen on", 5000)
    f.tap(*center(phone, ".st-top [aria-label='More']"))
    f.tap(*center(phone, ".st-menu .st-item", "Coordinates"))
    phone.wait_until(lambda: debug() is False, "and off again", 5000)


def test_one_finger_scrolls_a_menu_list_and_sideways_still_drags(qol, phone, f):
    """Owner 2026-12-14: lists like Video Settings didn't scroll on a phone (only two fingers did). Up / down with one
    finger scrolls now, following the finger; a tap still clicks."""
    import json
    scroll = lambda: json.loads(phone.js("() => window.__smpHud || '{}'")).get("scroll")
    phone.js("() => { window.__smpHudCmd = 'video'; }")
    phone.wait_screen(lambda s: s == "VideoSettingsScreen", 8000)
    phone.wait_until(lambda: scroll() == 0, f"the list at the top: {scroll()}", 5000)
    w, h = phone.page.viewport_size["width"], phone.page.viewport_size["height"]
    f.start(1, w / 2, h * 0.7)
    f.move(1, w / 2, h * 0.3)                                # finger up: the list moves up with it
    f.end(1)
    phone.wait_until(lambda: (scroll() or 0) > 20, f"scrolled down: {scroll()}", 5000)
    top = scroll()
    f.start(1, w / 2, h * 0.3)
    f.move(1, w / 2, h * 0.6)
    f.end(1)
    phone.wait_until(lambda: scroll() < top, f"and back up: {scroll()} (was {top})", 5000)
    phone.page.keyboard.press("Escape")
    phone.page.wait_for_timeout(800)


def test_the_ping_button_pings_the_looked_at_spot(qol, phone, f):
    """QoL batch 4 #14: phones ping from the top bar."""
    import time
    block = (X, GROUND, Z + 4)
    qol.scene.set(*block, "gold_block")
    aim(qol, phone, block)
    time.sleep(1.6)
    mark = qol.con.mark
    f.tap(*center(phone, ".st-top [aria-label='Ping this spot']"))
    deadline = time.time() + 4
    while not qol.con.logs("SMPPING", mark) and time.time() < deadline:
        time.sleep(0.2)
    got = qol.con.logs("SMPPING", mark)
    assert got and got[-1]["player"] == NAME and (got[-1]["x"], got[-1]["z"]) == (block[0], block[2]), got
