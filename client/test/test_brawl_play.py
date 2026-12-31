"""Playing Brawl in real browsers: one, two and four players, a watcher, a phone, a controller, and 250 ms of ping.

    SMP_SITE=<built client that knows /brawl/> SMP_BRAWL_MAP=<installed map> .venv/bin/python -m pytest -q -s test_brawl_play.py

The others are bots (mcclient): what is checked is what the player in the browser can do and is told, with their own
mouse, keyboard, fingers and controller; only walking up to a plate is done with a teleport next to it.
"""
import json
import math
import re
import time

import pytest

from brawlstack import ARENAS, MAP, PLAYERS, PLATE_X, BrawlStack
from conftest import SITE
from fingers import Finger
from qol_fixtures import ANSI

pytestmark = pytest.mark.skipif(not (MAP / ".smp-arena").exists(), reason="no installed map (SMP_BRAWL_MAP)")
RED, GREEN, AQUA, YELLOW, WATCHER = (n for _, n in PLAYERS)


@pytest.fixture(scope="module")
def b():
    s = BrawlStack(SITE)
    try:
        s.start()
        yield s
    finally:
        s.stop()


@pytest.fixture(scope="module")
def red(b, browser):
    d = b.browser(browser, RED)
    yield d
    d.ctx.close()


@pytest.fixture
def bots(b):
    made = {}

    def get(*names):
        for n in names:
            made[n] = b.bot(n)
        return [made[n] for n in names]
    yield get
    settle(b)                                                # (while they're still here: a place of somebody gone is kept a minute)
    for c in made.values():
        c.close()


@pytest.fixture(autouse=True)
def clean(b):
    b.lag.ms = 0
    yield
    settle(b)


def settle(b):
    b.lag.ms = 0
    for n in list(b.state()["players"]):                     # everybody back to the lobby, whatever a failure left
        if b.me(n).get("state") not in (None, "LOBBY", "AWAY"):
            b.console.test("state", "brawl-leave", n)
    b.until(lambda s: s["phase"] == "LOBBY", "the lobby again", 60)


def right_click(d):
    d.grab()
    d.page.mouse.down(button="right")
    d.page.wait_for_timeout(120)
    d.page.mouse.up(button="right")


def press_arena(b, d, i=2):
    """Stands in front of the arena's button, looks at it and presses it with the mouse."""
    d.aim(50, 64, -40 - i, (48, 65, -40 - i))
    right_click(d)


def fall(b, name):
    """Off the map; waits until the life is gone."""
    s = b.until(lambda s: s["players"][name]["state"] == "FIGHT", f"{name} is up", 15)
    had = s["players"][name]["lives"]
    b.tp(name, 0, -10, 0)
    b.until(lambda s: s["players"][name]["lives"] < had, f"{name} fell", 10)


def hearts(b, name):
    """Lives left in the sidebar, all players together: the coloured hearts (a lost life is a grey one, everybody has five)."""
    return b.view(name)["lives"]


def sidebar(b, name):
    return " | ".join(b.view(name)["sidebar"])


def test_alone_from_the_door_to_a_practice_fight_and_back(b, red):
    assert "step on a colour" in sidebar(b, RED)
    b.tp(RED, PLATE_X + 2.2, 64, 3.5, 90)                    # facing the red plate: walk onto it for real
    red.walk("w", 900)
    b.until(lambda s: s["players"][RED]["colour"] == 1, "walked onto red")
    assert b.view(RED)["tool"] == "FIGHTERS"
    red.page.wait_for_timeout(800)
    red.open_screen(lambda: right_click(red))                # the star in the hand
    red.page.mouse.click(*red.container_slot_xy(1, 5))       # the blaze
    b.until(lambda s: s["players"][RED]["fighter"] == "blaze", "chose the blaze in the menu")
    red.page.wait_for_timeout(600)
    side = sidebar(b, RED)
    assert "Blaze" in side and "jumps 6" in side and "press an arena" in side
    press_arena(b, red)
    b.until(lambda s: s["phase"] == "FIGHT", "alone it starts too", 30)
    assert "practice" in sidebar(b, RED) and b.view(RED)["tool"] == "LEAVE"
    b.tp(RED, 0, -10, 0)
    b.until(lambda s: s["players"][RED]["state"] == "DOWN", "fell")
    b.until(lambda s: s["players"][RED]["state"] == "FIGHT", "back in", 10)
    red.key("9")
    right_click(red)                                         # the door: end the practice
    b.until(lambda s: s["players"][RED]["state"] == "LOBBY" and s["phase"] == "LOBBY", "the practice is over", 15)


def test_the_start_says_who_is_missing_and_how_long(b, red, bots):
    bots(GREEN, AQUA)
    b.pick(RED, 1, "zombie")
    b.pick(GREEN, 2)
    press_arena(b, red)
    b.until(lambda s: s["phase"] == "GATHER", "waiting for green")
    red.page.wait_for_timeout(600)
    assert GREEN in b.view(RED)["bar"] and "waiting for" in b.view(RED)["bar"]
    assert "pick a fighter" in b.view(GREEN)["bar"]
    assert "colour" in b.view(AQUA)["bar"]
    first = int(b.view(GREEN)["bar"].split("fighter:")[1].split("·")[0])
    time.sleep(3)
    assert int(b.view(GREEN)["bar"].split("fighter:")[1].split("·")[0]) < first, "it counts"
    b.pick(GREEN, None, "cactus")
    b.until(lambda s: s["phase"] == "PODIUM", "nobody chosen is missing any more", 25)
    assert b.view(RED)["bar"] == ""


def test_whoever_never_chooses_gets_a_random_fighter_when_the_time_is_up(b, red, bots):
    """A beginner stands on a colour and does nothing: the others don't wait for ever."""
    bots(GREEN)
    b.pick(GREEN, 2)
    b.pick(RED, 1, "zombie")
    press_arena(b, red)
    t0 = time.time()
    b.until(lambda s: s["phase"] == "PODIUM", "the start", 45)
    assert 20 < time.time() - t0 < 40, f"after about 30 s, not {time.time() - t0:.0f}"
    b.until(lambda s: s["phase"] == "FIGHT", "the fight", 20)
    me = b.me(GREEN)
    assert me["state"] == "FIGHT" and me["fighter"], me
    assert b.console.inv(GREEN)["slots"], "with the fighter's things"
    assert b.me(RED)["fighter"] == "zombie", "whoever chose keeps the choice"


def test_two_players_five_lives_winner_and_again_without_the_chat(b, red, bots):
    bots(GREEN)
    b.pick(RED, 1, "zombie")
    b.pick(GREEN, 2, "cactus")
    press_arena(b, red)
    b.until(lambda s: s["phase"] == "FIGHT", "the fight", 40)
    assert hearts(b, RED) == 10 and sidebar(b, RED).count("❤") == 10
    assert b.view(RED)["tag"] == "&cP1 " and b.view(GREEN)["tag"] == "&aP2 "
    fall(b, GREEN)
    red.page.wait_for_timeout(500)
    assert hearts(b, RED) == 9 and sidebar(b, RED).count("❤") == 10
    assert b.view(RED)["bar"] == f"{GREEN} fell · 4 lives left", "who fell stands at the top, not in the chat over the hearts"
    red.page.wait_for_timeout(4500)
    assert b.view(RED)["bar"] == "", "and goes again"
    b.until(lambda s: s["players"][GREEN]["state"] == "FIGHT", "green is back", 10)
    assert b.view(GREEN)["glowing"], "protected: the others see that hitting is no use"
    for _ in range(4):
        fall(b, GREEN)
    b.until(lambda s: s["phase"] == "LOBBY", "over", 15)
    red.page.wait_for_timeout(600)
    assert b.view(RED)["tool"] == "AGAIN" and "again" in sidebar(b, RED)
    right_click(red)
    b.until(lambda s: s["players"][RED]["state"] == "READY" and s["players"][RED]["fighter"] == "zombie", "again with one click")


def test_who_fell_is_told_to_fighters_and_watchers_and_gone_with_the_round(b, red, bots):
    bots(GREEN, YELLOW)
    b.pick(RED, 1, "zombie")
    b.pick(GREEN, 2, "cactus")
    b.pick(YELLOW, 4, "spider")
    press_arena(b, red)
    b.until(lambda s: s["phase"] == "FIGHT", "the fight", 40)
    fall(b, YELLOW)
    bots(AQUA)                                                # comes in the middle of it
    b.until(lambda s: s["players"].get(AQUA, {}).get("state") == "WATCH", "aqua watches", 15)
    fall(b, GREEN)
    time.sleep(0.5)
    told = f"{GREEN} fell · 4 lives left"
    assert [b.view(n)["bar"] for n in (RED, GREEN, YELLOW, AQUA)] == [told] * 4, "everybody in the arena, the late one too"
    b.console.test("state", "brawl-leave", YELLOW)            # /leave in a fight: watching from now on, so still told
    b.until(lambda s: s["players"][YELLOW]["state"] == "OUT", "yellow is out")
    fall(b, GREEN)
    time.sleep(0.5)
    assert b.view(YELLOW)["bar"] == f"{GREEN} fell · 3 lives left"
    for _ in range(3):
        fall(b, GREEN)
    b.until(lambda s: s["phase"] == "LOBBY", "over", 15)
    time.sleep(0.5)
    assert [b.view(n)["bar"] for n in (RED, GREEN, YELLOW, AQUA)] == [""] * 4, "gone with the round"
    won = [m for m in b.console.logs("SMPMSG") if "is the winner" in str(m)]
    assert won and won[-1].get("channel", "CHAT").upper() == "CHAT", f"the result stays in the chat: {won[-1:]}"


def test_the_client_runs_in_1_8_mode_for_holding_down_attack(b, red, bots):
    bots(GREEN)
    b.pick(RED, 1, "zombie")
    b.pick(GREEN, 2, "cactus")
    press_arena(b, red)
    b.until(lambda s: s["phase"] == "FIGHT", "the fight", 40)
    assert b.console.test("state", "combat", RED)["attackSpeedBase"] >= 20, "the client's hold-to-hit needs this"


@pytest.mark.parametrize("how", ("keyboard", "mouse", "finger", "controller"))
def test_a_watcher_is_asked_once_and_plays_the_next_one(b, red, bots, browser, how):
    bots(GREEN)
    b.pick(RED, 1, "zombie")
    b.pick(GREEN, 2, "cactus")
    press_arena(b, red)
    b.until(lambda s: s["phase"] == "FIGHT", "the fight", 40)
    w = b.browser(browser, WATCHER, view=(844, 390), is_mobile=True, has_touch=True) if how == "finger" else b.browser(browser, WATCHER)
    try:
        b.until(lambda s: s["players"][WATCHER]["state"] == "WATCH", "watching")
        w.g.wait_until(lambda: "DialogScreen" in w.g.screens or any("Dialog" in s for s in w.g.screens), "asked", 15000)
        if how == "keyboard":
            w.page.keyboard.press("Tab")
            w.page.keyboard.press("Enter")                   # the first button: play the next one
        else:
            w.page.wait_for_timeout(800)
            if how == "finger" and w.g.js("() => !!document.getElementById('smp-voice-choice')"):
                Finger(w.g).tap(*centre(w.g, "#smp-voice-choice [data-mode=vad]"))
                w.page.wait_for_timeout(500)
            yes = [x for x in json.loads(w.g.js("() => window.__smpHud || '{}'")).get("widgets", []) if x["h"] == 20 and x["w"] >= 150][0]
            at = w.gui_xy(yes["x"] + yes["w"] / 2, yes["y"] + yes["h"] / 2)
            if how == "mouse":
                w.page.mouse.click(*at)
            elif how == "finger":
                Finger(w.g).tap(*at)
            else:
                from qol.test_gamepad import A, STUB, Pad
                w.g.js(STUB)
                pad = Pad(w)
                pad.neutral()
                w.page.wait_for_timeout(500)
                pad.axes(lx=0.5)                             # the first push shows the cursor
                w.g.wait_until(lambda: pad.cursor() is not None, "the controller's cursor", 5000)
                pad.neutral()
                pad.steer_to(at)
                pad.tap(A)
        w.page.wait_for_timeout(1000)
        assert "you play the next one" in sidebar(b, WATCHER), (w.g.screens[-5:], w.g.js("() => window.__smpHud || ''")[-600:])
        for _ in range(5):
            fall(b, GREEN)
        b.until(lambda s: s["phase"] == "LOBBY", "over", 15)
        b.until(lambda s: s["players"][WATCHER]["colour"] > 0, "has a colour without doing anything", 10)
    finally:
        w.ctx.close()


def test_the_question_goes_away_when_the_fight_is_over(b, red, bots):
    """Whoever doesn't answer isn't left with a dialog over the lobby (found by the controller test, 2026-12-30)."""
    green, _ = bots(GREEN, AQUA)
    b.pick(GREEN, 2, "zombie")
    b.pick(AQUA, 3, "cactus")
    n = len(red.g.screens)
    b.tp(GREEN, 50.5, 64, -41.5, 90)
    time.sleep(0.6)
    green.use_on(48, 65, -42, 5)
    b.until(lambda s: s["players"][RED]["state"] == "WATCH", "red didn't pick a colour", 40)
    red.g.wait_until(lambda: any("Dialog" in s for s in red.g.screens[n:]), "asked", 15000)
    b.until(lambda s: s["phase"] == "FIGHT", "the fight", 30)
    for _ in range(5):
        fall(b, AQUA)
    b.until(lambda s: s["phase"] == "LOBBY", "over", 15)
    red.g.wait_until(lambda: red.g.screens[-1] == "-", "nothing over the lobby", 5000)


def test_four_players_a_whole_round(b, red, bots):
    bots(GREEN, AQUA, YELLOW)
    for i, (n, f) in enumerate(((RED, "zombie"), (GREEN, "cactus"), (AQUA, "spider"), (YELLOW, "wither"))):
        b.pick(n, i + 1, f)
    press_arena(b, red, 5)
    s = b.until(lambda s: s["phase"] == "FIGHT", "the fight", 30)
    assert ARENAS[s["arena"]] == "towers" and hearts(b, RED) == 20
    for n in (YELLOW, AQUA, GREEN):
        for _ in range(5):
            fall(b, n)
        assert b.me(n)["state"] in ("OUT", "LOBBY")
    b.until(lambda s: s["phase"] == "LOBBY", "red won", 15)


def test_sneaking_hides_nobody_and_still_holds_on_to_the_edge(b, red, bots):
    bots(GREEN)
    b.pick(RED, 1, "zombie")
    b.pick(GREEN, 2, "cactus")
    press_arena(b, red)
    b.until(lambda s: s["phase"] == "FIGHT", "the fight", 40)
    p = b.console.player(RED)
    x, y, z = int(p["x"]) + 0.5, int(p["y"]) + 12, int(p["z"]) + 0.5
    b.console.run(f"setblock {int(x)} {y - 1} {int(z)} stone")
    b.tp(RED, x, y, z, 0)
    red.page.wait_for_timeout(500)
    red.sneak(True)
    red.walk("w", 1500)
    at = b.console.player(RED)
    assert abs(at["y"] - y) < 0.2, "sneaking keeps them on the block"
    assert not at.get("sneaking", False), "the others see them standing"
    red.sneak(False)
    red.walk("w", 900)
    assert b.console.player(RED)["y"] < y - 0.5 or b.me(RED)["state"] == "DOWN", "without it they walk off: nothing held them back"
    b.console.run(f"setblock {int(x)} {y - 1} {int(z)} air")


def test_sneaking_through_a_fall_and_the_end_looks_normal_to_the_others(b, red, bots):
    """The server is never told about sneaking in a fight; the key stays down over coming back and over the end."""
    bots(GREEN)
    b.pick(RED, 1, "zombie")
    b.pick(GREEN, 2, "cactus")
    press_arena(b, red)
    b.until(lambda s: s["phase"] == "FIGHT", "the fight", 40)
    red.sneak(True)
    try:
        fall(b, RED)
        b.until(lambda s: s["players"][RED]["state"] == "FIGHT", "red is back", 10)
        red.page.wait_for_timeout(500)
        assert not b.console.player(RED)["sneaking"], "back in, key still down: the others see them standing"
        for _ in range(5):
            fall(b, GREEN)
        b.until(lambda s: s["phase"] == "LOBBY", "over", 15)
    finally:
        red.sneak(False)
    red.page.wait_for_timeout(500)
    assert not b.console.player(RED)["sneaking"], "let go in the lobby: standing"
    red.sneak(True)
    assert b.console.player(RED)["sneaking"], "in the lobby sneaking is sneaking again"
    red.sneak(False)


def test_the_same_round_at_250_ms(b, red, bots):
    bots(GREEN)
    b.lag.ms = 125
    b.pick(RED, 1)
    red.page.wait_for_timeout(1200)
    red.open_screen(lambda: right_click(red))
    red.page.mouse.click(*red.container_slot_xy(1, 1))
    b.until(lambda s: s["players"][RED]["fighter"] == "zombie", "the menu works with a slow line")
    b.pick(GREEN, 2, "cactus")
    press_arena(b, red)
    b.until(lambda s: s["phase"] == "FIGHT", "the fight", 40)
    p = b.console.player(GREEN)
    before = p["health"]
    b.until(lambda s: not b.view(GREEN)["glowing"], "nobody is protected", 15)
    at = b.console.player(GREEN)
    red.grab()
    b.tp(RED, at["x"], at["y"], at["z"] - 2, 0, 10)
    red.page.wait_for_timeout(900)
    for _ in range(3):
        red.page.mouse.down(button="left")                   # (mouse.click would move the mouse first, and that turns the head)
        red.page.wait_for_timeout(60)
        red.page.mouse.up(button="left")
        red.page.wait_for_timeout(250)
    red.page.wait_for_timeout(500)
    assert b.console.player(GREEN)["health"] < before, "hits land at 250 ms"


# ------------------------------------------------------------------ a phone, a controller

def centre(g, sel):
    return g.js("(s) => { const r = document.querySelector(s).getBoundingClientRect(); return [r.left + r.width / 2, r.top + r.height / 2]; }", sel)


def to_the_clock(b, winner, loser):
    """The round goes on until `winner` stands in the lobby with the clock in hand."""
    while b.state()["players"][loser]["lives"] > 0 and b.state()["phase"] == "FIGHT":
        fall(b, loser)
    b.until(lambda s: s["phase"] == "LOBBY", "over", 15)
    b.until(lambda s: b.view(winner)["tool"] == "AGAIN", "the clock in hand", 5)
    time.sleep(1)                                            # (seen, then pressed)


def test_a_phone_from_the_colour_to_again(b, browser, bots):
    bots(GREEN)
    d = b.browser(browser, AQUA, view=(844, 390), is_mobile=True, has_touch=True)
    try:
        f = Finger(d.g)
        if d.g.js("() => !!document.getElementById('smp-voice-choice')"):
            f.tap(*centre(d.g, "#smp-voice-choice [data-mode=vad]"))
        b.pick(AQUA, 3)
        d.page.wait_for_timeout(1000)
        d.open_screen(lambda: f.tap(*centre(d.g, "#smp-touch .st-use")))
        f.tap(*d.container_slot_xy(1, 1))
        b.until(lambda s: s["players"][AQUA]["fighter"] == "zombie", "the zombie, with a thumb")
        b.pick(GREEN, 2, "cactus")
        b.tp(AQUA, 50.5, 64, -41.5, 90, 0)
        d.page.wait_for_timeout(600)
        f.tap(*centre(d.g, "#smp-touch .st-use"))
        b.until(lambda s: s["phase"] == "FIGHT", "started from a phone", 40)
        b.until(lambda s: not b.view(GREEN)["glowing"], "nobody is protected", 15)
        had = b.console.player(GREEN)["health"]
        at = b.console.player(GREEN)
        b.tp(AQUA, at["x"], at["y"], at["z"] - 2, 0, 10)
        d.page.wait_for_timeout(600)
        f.hold(*centre(d.g, "#smp-touch .st-attack"), 1600)
        assert b.console.player(GREEN)["health"] < had, "holding Attack hits"
        to_the_clock(b, AQUA, GREEN)
        f.tap(*centre(d.g, "#smp-touch .st-use"))
        b.until(lambda s: s["players"][AQUA]["state"] == "READY" and s["players"][AQUA]["fighter"] == "zombie", "again with one tap", 5)
    finally:
        d.ctx.close()


def test_a_controller_starts_hits_and_plays_again(b, red, bots):
    from qol.test_gamepad import LT, RT, STUB, Pad
    bots(GREEN)
    b.pick(RED, 1, "zombie")
    b.pick(GREEN, 2, "cactus")
    red.grab()
    red.g.js(STUB)
    pad = Pad(red)
    pad.neutral()
    red.page.wait_for_timeout(800)
    b.tp(RED, 50.5, 64, -41.5, 90, 0)
    red.page.wait_for_timeout(600)
    pad.tap(LT)                                              # LT is Use: the button of the arena
    b.until(lambda s: s["phase"] == "FIGHT", "started from the controller", 40)
    b.until(lambda s: not b.view(GREEN)["glowing"], "nobody is protected", 15)
    had, at = b.console.player(GREEN)["health"], b.console.player(GREEN)
    b.tp(RED, at["x"], at["y"], at["z"] - 2, 0, 10)
    red.page.wait_for_timeout(600)
    pad.button(RT)
    red.page.wait_for_timeout(1600)
    pad.button(RT, 0)
    assert b.console.player(GREEN)["health"] < had, "holding RT hits"
    to_the_clock(b, RED, GREEN)
    pad.tap(LT)
    b.until(lambda s: s["players"][RED]["state"] == "READY" and s["players"][RED]["fighter"] == "zombie", "again with LT", 5)
    pad.connected(False)


# ------------------------------------------------------------------ bow and throwing, without a mouse

class ByFinger:
    """A phone: the Use button under one finger, the view under another, a tap on the hotbar."""
    def __init__(self, d):
        self.d, self.f = d, Finger(d.g)

    def press(self):
        self.f.start(1, *centre(self.d.g, "#smp-touch .st-use"))

    def release(self):
        self.f.end(1)

    def turn(self):
        self.f.start(2, 520, 150)
        self.f.move(2, 600, 150, 10, 300)
        self.f.end(2)

    def slot(self, i):
        x, y, w, h = self.d.g.js("() => { const r = document.querySelector('#smp-touch .st-hotbar').getBoundingClientRect(); return [r.left, r.top, r.width, r.height]; }")
        self.f.tap(x + w * (i + 0.5) / 9, y + h / 2)

    def elsewhere(self):
        self.f.tap(420, 150)                                 # on the world, no button


class ByPad:
    def __init__(self, d):
        from qol.test_gamepad import STUB, Pad
        d.grab()
        d.g.js(STUB)
        self.d, self.pad = d, Pad(d)
        self.pad.neutral()
        d.page.wait_for_timeout(500)

    def press(self):
        self.pad.button(6)                                   # LT

    def release(self):
        self.pad.button(6, 0)

    def turn(self):
        self.pad.axes(rx=0.6)
        self.d.page.wait_for_timeout(300)
        self.pad.axes()

    def slot(self, i):
        for _ in range(9):
            if self.now() == i:
                return
            self.pad.tap(5)                                  # RB: one to the right
        assert self.now() == i

    def elsewhere(self):
        self.pad.tap(11)                                     # a stick pressed by accident


@pytest.fixture(params=("phone", "controller"))
def hands(request, b, browser, red):
    if request.param == "phone":
        d = b.browser(browser, AQUA, view=(844, 390), is_mobile=True, has_touch=True)
        if d.g.js("() => !!document.getElementById('smp-voice-choice')"):
            Finger(d.g).tap(*centre(d.g, "#smp-voice-choice [data-mode=vad]"))
        h = ByFinger(d)
    else:
        d, h = red, ByPad(red)
    h.now = lambda: b.console.inv(d.name)["held"]
    yield h
    if request.param == "phone":
        settle(b)
        d.ctx.close()
    else:
        h.pad.neutral()
        h.pad.connected(False)


def slots(b, name, kind):
    """{slot: how many} of one item."""
    return {int(i): it["amount"] for i, it in b.console.inv(name)["slots"].items() if kind in it["type"].split("_")}


def motion(b, kind):
    """Which way the only thing of this kind in the air flies: (yaw, blocks a tick), or None."""
    since = b.console.mark
    b.console.run(f"execute as @e[type={kind}] run data get entity @s Motion")
    time.sleep(0.15)
    for line in b.console.proc.lines[since:]:
        m = re.search(r"entity data: \[(-?[\d.E-]+)d, (-?[\d.E-]+)d, (-?[\d.E-]+)d\]", ANSI.sub("", line))      # the console colours numbers
        if m:
            x, y, z = map(float, m.groups())
            return math.degrees(math.atan2(-x, z)), math.sqrt(x * x + y * y + z * z)
    return None


def flying(b, kind, timeout=2.0):
    end = time.time() + timeout
    while time.time() < end:
        m = motion(b, kind)
        if m:
            return m
    return None


def in_the_fight(b, h, bots, fighter):
    """`h`'s player as this fighter, unprotected, looking up over the edge of the island."""
    me = h.d.name
    bots(GREEN)
    b.pick(GREEN, 2, "cactus")
    b.pick(me, 3 if me == AQUA else 1, fighter)
    b.tp(me, 50.5, 64, -42.5, 90, 0)
    h.d.page.wait_for_timeout(600)
    h.press()
    h.d.page.wait_for_timeout(120)
    h.release()
    b.until(lambda s: s["phase"] == "FIGHT", "the fight", 40)
    b.until(lambda s: not b.view(me)["glowing"], "nobody is protected", 15)
    at = b.console.player(me)
    b.tp(me, at["x"], at["y"], at["z"], 90, -45)
    h.d.page.wait_for_timeout(600)
    b.console.run("kill @e[type=arrow]")
    return me


def turned(a, b_):
    return (a - b_ + 180) % 360 - 180


def test_the_bow_draws_aims_and_shoots_without_a_mouse(b, hands, bots):
    me = in_the_fight(b, hands, bots, "skeleton")
    bow = next(iter(slots(b, me, "bow")))
    hands.slot(bow)
    before = b.console.player(me)["yaw"]
    hands.press()
    hands.d.page.wait_for_timeout(500)
    hands.turn()                                             # aims while it is drawn
    hands.d.page.wait_for_timeout(900)
    aimed = b.console.player(me)["yaw"]
    assert abs(turned(aimed, before)) > 5, "the view turns while the bow is drawn"
    assert motion(b, "arrow") is None, "nothing flies before it is let go"
    hands.release()
    shot = flying(b, "arrow")
    assert shot, "an arrow flies"
    assert abs(turned(shot[0], aimed)) < 4, f"the way it was aimed: {shot} {aimed}"
    assert shot[1] > 1.8, f"fully drawn: {shot}"
    # another item in the middle of drawing: no shot, and the bow works again after it
    b.console.run("kill @e[type=arrow]")
    free = next(i for i in range(8, -1, -1) if str(i) not in b.console.inv(me)["slots"])
    hands.press()
    hands.d.page.wait_for_timeout(700)
    hands.slot(free)
    hands.d.page.wait_for_timeout(200)
    hands.release()
    assert flying(b, "arrow", 0.8) is None, "put away, not shot"
    hands.slot(bow)
    hands.press()
    hands.d.page.wait_for_timeout(1300)
    hands.release()
    assert flying(b, "arrow"), "and it shoots again"


def test_one_press_is_one_throw_and_the_bomb_goes_away_from_you(b, hands, bots):
    me = in_the_fight(b, hands, bots, "creeper")
    slot, had = next(iter(slots(b, me, "splash").items()))
    hands.slot(slot)
    for i in range(1, 6):
        hands.press()
        hands.d.page.wait_for_timeout(120)
        hands.release()
        hands.d.page.wait_for_timeout(500)
        assert slots(b, me, "splash").get(slot, 0) == had - i, f"press {i}: one each"
    hands.elsewhere()
    hands.d.page.wait_for_timeout(400)
    assert slots(b, me, "splash").get(slot, 0) == had - 5, "a touch beside the buttons throws nothing"
    kit = set(slots(b, me, "splash"))
    b.console.test("state", "brawl-give", me, "BOMB")
    bomb = (set(slots(b, me, "splash")) - kit).pop()
    hands.slot(bomb)
    at = b.console.player(me)
    b.tp(me, at["x"], at["y"], at["z"], 90, 0)               # straight ahead, as one stands
    hands.d.page.wait_for_timeout(2500)
    health = b.console.player(me)["health"]
    hands.press()
    hands.d.page.wait_for_timeout(120)
    hands.release()
    hands.d.page.wait_for_timeout(300)
    assert bomb not in slots(b, me, "splash"), "thrown"
    hands.d.page.wait_for_timeout(2500)
    assert b.me(me)["state"] == "FIGHT" and b.console.player(me)["health"] >= health, "whoever throws it ahead is not hit"
