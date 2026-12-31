"""Friends (docs/FRIENDS-BASES-PLAN.md § 1-2), the client's half: the Friends page with a mouse, a phone and a controller,
and friends' heads on the minimap and the world map. The server's half (what may be sent at all) is test_friends.py."""
import json
import os
import shutil
import time
from pathlib import Path

import pytest

from qol_fixtures import GROUND, PLAYERS, VIEW, Driver

from .test_gamepad import A as PAD_A, BACK, STUB, Pad

X, Z = 1300, 300
A, B, C = "smptester", "smpalt", "smpthird"


def shot(p, name):
    path = p.screenshot(name)
    if os.environ.get("FRIEND_SHOTS"):
        Path(os.environ["FRIEND_SHOTS"]).mkdir(parents=True, exist_ok=True)
        shutil.copy(path, os.environ["FRIEND_SHOTS"])


def hud(p):
    s = p.g.js("() => window.__smpHud || null")
    return json.loads(s) if s else {}


def fr(p):
    return hud(p).get("friends", {})


def wait(p, cond, what, timeout=10.0):
    end = time.time() + timeout
    while not (v := cond()):
        assert time.time() < end, f"{what}: {fr(p)} {[w['label'] for w in hud(p).get('widgets', [])]}"
        p.page.wait_for_timeout(120)
    return v


def widget(p, label, n=0):
    got = [w for w in hud(p).get("widgets", []) if w["label"].startswith(label)]
    return got[n] if len(got) > n else None


def middle(p, label, n=0):
    w = wait(p, lambda: widget(p, label, n), f"the button {label!r}")
    return p.gui_xy(w["x"] + w["w"] / 2, w["y"] + w["h"] / 2)


def press(p, label, n=0):
    p.page.mouse.click(*middle(p, label, n))
    p.page.wait_for_timeout(300)


def cmd(p, c):
    p.g.js("(c) => { window.__smpHudCmd = c; }", c)


def leave(p):
    """Back to the game with Escape, page by page (the server knows nothing of them: close_any_screen leaves them open)."""
    for _ in range(6):                                       # friends, SMP Settings, Options, the pause menu
        if p.g.screens[-1] == "-":
            return
        n = len(p.g.screens)
        p.page.keyboard.press("Escape")
        p.g.wait_until(lambda: len(p.g.screens) > n, f"Escape leaves {p.g.screens[-1]}", 5000)
    raise AssertionError(f"Escape doesn't get out: {p.g.screens[-6:]}")


def book(qol):
    return qol.con.test("state", "friends")


@pytest.fixture
def two(qol):
    a, b = qol.player(A), qol.player(B)
    qol.con.test("reset", "friends")
    qol.scene.clear_area(X, Z, r=10)
    for i, p in enumerate((a, b)):
        p.close_any_screen()
        qol.scene.clear_inv(p.name)
        qol.con.run(f"gamemode survival {p.name}")
        qol.con.run(f"tp {p.name} {X + 20 * i}.5 {GROUND} {Z}.5 0 0")
    time.sleep(0.8)
    yield a, b
    for p in (a, b):
        leave(p)
        p.close_any_screen()


def test_the_page_from_the_settings_menu_to_a_friendship(qol, two):
    a, b = two
    a.open_screen(lambda: a.key("Escape"), "PauseScreen")
    for label, screen in (("Options...", "OptionsScreen"), ("SMP Settings...", "Hub"), ("Friends...", "SmpFriendsScreen")):
        n = len(a.g.screens)
        press(a, label)
        if label == "SMP Settings...":
            shot(a, "friends-hub")
        a.g.wait_until(lambda: any(screen in s for s in a.g.screens[n:]), screen, 8000)
    wait(a, lambda: widget(a, "Hide me: OFF") and widget(a, "Join pings: ON"), "the switches, once the list is here")
    shot(a, "friends-empty")
    a.page.mouse.click(*middle(a, "player name"))
    a.page.wait_for_timeout(300)
    a.page.keyboard.type(B[:3], delay=40)
    qol.con.test("state", "friends-make", A, "someone_else")     # the list changes under the typing hands
    wait(a, lambda: len(fr(a)["friends"]) == 1, "a new list")
    a.page.wait_for_timeout(300)
    a.page.keyboard.type(B[3:], delay=40)
    a.page.keyboard.press("Enter")
    wait(a, lambda: fr(a).get("outgoing") == [B], "asked by name")
    assert "asked" in fr(a)["reply"]
    a.page.wait_for_timeout(300)
    shot(a, "friends-asked")
    cmd(b, "friends")
    wait(b, lambda: fr(b).get("incoming") == [A], "B's page shows it")
    b.page.wait_for_timeout(400)
    shot(b, "friends-request")
    press(b, "Accept")
    wait(b, lambda: [f["name"] for f in fr(b)["friends"]] == [A], "friends on B's page")
    leave(b)
    wait(a, lambda: [f["name"] for f in fr(a)["friends"]] == [B, "someone_else"] and fr(a)["friends"][0]["here"], "and on A's, without touching it")
    a.page.wait_for_timeout(400)
    shot(a, "friends-list")
    for i, name in enumerate(("Hide me", "Friendly fire")):
        press(a, f"{name}: OFF")
        wait(a, lambda: widget(a, f"{name}: ON"), f"{name} on")
        assert fr(a)["switches"] == (1, 3)[i]
    press(a, "Join pings: ON")
    wait(a, lambda: widget(a, "Join pings: OFF"), "pings off")
    st = book(qol)
    assert st["hide"] == st["fire"] == st["quiet"] == [A], st
    # ending it takes two clicks on the same button
    press(a, "Remove")
    wait(a, lambda: widget(a, "Sure?"), "asks once")
    assert book(qol)["pairs"]
    press(a, "Sure?")
    wait(a, lambda: [f["name"] for f in fr(a)["friends"]] == ["someone_else"], "ended")
    assert len(book(qol)["pairs"]) == 1


def test_many_friends_fit_and_turn_pages(qol, two):
    a, _ = two
    for i in range(23):
        qol.con.test("state", "friends-make", A, f"buddy_number_{i:02d}")
    cmd(a, "friends")
    wait(a, lambda: len(fr(a).get("friends", [])) == 23, "the list")
    a.page.wait_for_timeout(400)
    shot(a, "friends-many")
    press(a, "›")
    a.page.wait_for_timeout(300)
    shot(a, "friends-many-2")
    ws = hud(a)["widgets"]
    done = next(w for w in ws if w["label"] == "Done")
    assert all(w["y"] + w["h"] <= done["y"] for w in ws if w["label"] == "Remove"), ws


def test_heads_on_the_minimap_and_the_world_map(qol, two):
    a, b = two
    from PIL import Image, ImageChops
    def clear(name):
        """A picture with the whole minimap on it: a pop-up (the one about voice chat, 9 s) lies over its upper half."""
        end = time.time() + 40
        while True:
            path = a.screenshot(name)
            im = Image.open(path).convert("RGB")
            w = im.size[0]
            if im.getpixel((w - 200 * w // 1280, 30)) == im.getpixel((w - 200 * w // 1280, 195)):    # flat grass: one colour all over
                return path
            assert time.time() < end, f"something lies over the minimap: {path}"
            a.page.wait_for_timeout(500)
    a.page.wait_for_timeout(1500)
    before = clear("friends-map-before")
    assert fr(a)["heads"] == []
    qol.con.test("state", "friends-make", A, B)
    wait(a, lambda: [h["name"] for h in fr(a)["heads"]] == [B], "B's head")
    h = fr(a)["heads"][0]
    assert (h["x"], h["y"], h["z"]) == (X + 20.5, GROUND, Z + 0.5), h
    a.page.wait_for_timeout(1200)
    shot(a, "friends-minimap")
    size = Image.open(before).size
    # the minimap: top right; B is 20 blocks east of the middle
    old, new = Image.open(before).convert("RGB"), Image.open(clear("friends-map-after")).convert("RGB")
    box = (size[0] * 3 // 4, 0, size[0], size[1] // 3)
    assert ImageChops.difference(old.crop(box), new.crop(box)).getbbox(), "nothing drawn on the minimap"
    cmd(a, "worldmap")
    a.page.wait_for_timeout(1500)
    shot(a, "friends-worldmap")
    cmd(a, "worldmap off")
    # far away: pinned to the minimap's edge; another dimension: gone
    qol.con.run(f"tp {B} {X + 400}.5 {GROUND} {Z + 100}.5")
    wait(a, lambda: fr(a)["heads"] and fr(a)["heads"][0]["x"] == X + 400.5, "moved")
    a.page.wait_for_timeout(1200)
    shot(a, "friends-minimap-far")
    qol.con.run(f"execute in minecraft:the_nether run tp {B} {X}.5 90 {Z}.5")
    wait(a, lambda: fr(a)["heads"] == [], "not from another dimension", 6)
    qol.con.run(f"execute in minecraft:overworld run tp {B} {X + 20}.5 {GROUND} {Z}.5")


def test_sneak_and_right_click_asks_a_player(qol, two):
    a, b = two
    qol.con.run(f"tp {B} {X}.5 {GROUND} {Z + 2}.5")
    a.close_any_screen()
    qol.con.run(f"tp {A} {X}.5 {GROUND} {Z}.5 0 10")
    a.page.wait_for_timeout(800)
    a.grab()
    a.use()
    a.page.wait_for_timeout(500)
    assert book(qol)["requests"] == [], "not without sneaking"
    a.sneak(True)
    a.page.wait_for_timeout(400)
    a.use()
    try:
        wait(a, lambda: book(qol)["requests"] == [[A, B]], "asked with a real click")
    finally:
        a.sneak(False)
    b.page.wait_for_timeout(400)
    shot(b, "friends-chat-request")


def test_on_a_phone(qol, two):
    from conftest import Game

    from .test_touch_controls import Finger, center
    a, _ = two
    uid = next(u for u, n in PLAYERS if n == C)
    qol.forget(C)
    ctx = qol.browser.new_context(viewport={"width": 844, "height": 390}, is_mobile=True, has_touch=True, device_scale_factor=2)
    try:
        ctx.add_cookies([qol.stack.cookie(uid)])
        g = Game(ctx.new_page(), qol.stack.base)
        g.open()
        g.wait_until(lambda: g.in_world, f"{C} in the world")
        g.page.wait_for_timeout(2500)
        if g.js("() => !!document.getElementById('smp-voice-choice')"):
            r = g.js("""() => { const b = document.querySelector('#smp-voice-choice [data-mode=vad]').getBoundingClientRect();
                return [b.left + b.width / 2, b.top + b.height / 2]; }""")
            g.page.touchscreen.tap(r[0], r[1])
            g.page.wait_for_timeout(600)
        p, f = Driver(g, C, qol.con), Finger(g)
        qol.con.test("state", "friends-make", C, B)
        f.tap(*center(g, ".st-top [aria-label='More']"))
        g.page.wait_for_timeout(400)
        shot(p, "friends-phone-menu")
        g.js("""() => [...document.querySelectorAll('.st-menu .st-item')].find(b => b.textContent === 'Friends').scrollIntoView({block: 'center'})""")
        g.page.wait_for_timeout(200)                         # (the menu scrolls on a phone held sideways)
        shot(p, "friends-phone-menu")
        f.tap(*center(g, ".st-menu .st-item", "Friends"))
        wait(p, lambda: [x["name"] for x in fr(p).get("friends", [])] == [B], "the list on the phone")
        g.page.wait_for_timeout(500)
        shot(p, "friends-phone")
        f.tap(*middle(p, "player name"))
        g.page.wait_for_timeout(400)
        g.page.keyboard.type(A, delay=40)
        g.page.wait_for_timeout(300)
        shot(p, "friends-phone-typed")
        bar = g.js("() => document.querySelector('.tc-field').getBoundingClientRect().bottom")
        assert middle(p, "Ask")[1] > bar + 20, "the typing bar takes the taps meant for the button under it"
        f.tap(*middle(p, "Ask"))
        wait(p, lambda: fr(p)["outgoing"] == [A], "asked from the phone")
        f.tap(*middle(p, "Take back"))
        wait(p, lambda: fr(p)["outgoing"] == [], "and taken back")
        f.tap(*middle(p, "Done"))
        g.page.wait_for_timeout(1500)
        shot(p, "friends-phone-minimap")
    finally:
        ctx.close()
        time.sleep(1.5)


def test_with_a_controller_only(qol, two):
    a, _ = two
    a.g.js(STUB)
    pad = Pad(a)

    def steer(label, n=0):
        """The drawn cursor onto that button, with the left stick, then A."""
        goal = middle(a, label, n)
        for _ in range(120):
            c = pad.cursor()
            if c is None:                                    # shown once the stick moves on this screen
                dx, dy = 1, 0
            else:
                dx, dy = goal[0] - c[0], goal[1] - c[1]
                if abs(dx) < 8 and abs(dy) < 6:
                    break
            m = max(abs(dx), abs(dy))
            k = 1.0 if m > 150 else 0.55 if m > 40 else 0.35
            pad.axes(k * dx / m, k * dy / m)
            a.page.wait_for_timeout(60)
            pad.axes()
            a.page.wait_for_timeout(40)
        pad.tap(PAD_A)
    try:
        n = len(a.g.screens)
        pad.button(BACK, 1)
        a.page.wait_for_timeout(900)
        pad.button(BACK, 0)
        a.g.wait_until(lambda: "SmpPadMenu" in a.g.screens[n:], "the quick menu", 5000)
        a.page.wait_for_timeout(300)
        shot(a, "friends-pad-menu")
        steer("Friends")
        a.g.wait_until(lambda: "SmpFriendsScreen" in a.g.screens[n:], "the page", 5000)
        steer("Who's online")                                # nobody types with a controller
        wait(a, lambda: widget(a, "Back to the list"), "who is online")
        a.page.wait_for_timeout(300)
        shot(a, "friends-online")
        steer("Ask", 1)                                      # (0 is the one by the text box)
        wait(a, lambda: len(book(qol)["requests"]) == 1, "asked with the pad")
    finally:
        pad.neutral()
        a.g.js("() => { window.__pad.on = false; navigator.getGamepads = window.__smpRealPads; }")
