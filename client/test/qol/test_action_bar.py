"""The action bar's line and the chat (owner's pictures 2026-12-29: "base block: 28 blocks" lay under the chat's lines, unreadable): the line sits just
above them, moves once a message at most, goes back when vanilla's place is free, and where there is no room it lies on the chat on a dark ground."""
import time

import pytest

from .test_client_mods import GROUND, X, Z, hud, player, wait      # noqa: F401
from .test_optic_skeptic import reboot
from .test_race_hud import BUTTONS, off_the_buttons
from .test_shops_inputs import phone

SHOTS = "action-bar-"


def bar(qol, p, text):
    qol.con.run(f'title {p.name} actionbar "{text}"')


def say(qol, p, n, text="a line of chat that is as long as the game's own messages are, more or less"):
    for i in range(n):
        qol.con.run(f'tellraw {p.name} "{i} {text}"')


def full(qol, p, n):
    """n lines of chat, and the client has drawn them (its own account: where the lines begin)."""
    say(qol, p, n)

    def there():
        bar(qol, p, "looking")
        p.page.wait_for_timeout(250)
        b = lying(p)
        return b and b["chat"][0] < hud(p)["screen"][1] - 40
    wait(there, f"{n} lines of chat on screen", 12)


def quiet(qol, p):
    """No line of chat and no action bar on screen."""
    p.grab()
    p.page.keyboard.down("F3")                                  # F3 + D: an empty chat
    p.page.keyboard.press("d")
    p.page.keyboard.up("F3")
    wait(lambda: not lying(p), "the line before is gone", 8)


def lying(p):
    """What the client drew in the last moment, or None. (Its state comes twice a second: a shorter look takes a standing message for a gone one.)"""
    a = hud(p).get("overlay")
    if not a:
        return None
    p.page.wait_for_timeout(700)
    b = hud(p).get("overlay")
    return b if b and b["tick"] != a["tick"] else None


def watch(p):
    """From now on the page keeps every picture of it."""
    p.g.js("""() => { const seen = window.__bars = []; let last = null; clearInterval(window.__barsTimer);
        window.__barsTimer = setInterval(() => { const h = JSON.parse(window.__smpHud || '{}'), o = h.overlay;
            if (o && last !== null && o.tick !== last) seen.push({...o, h: h.screen[1]}); last = o ? o.tick : -1; }, 25); }""")


def seen(p):
    return p.g.js("() => window.__bars")


def on_chat(b):
    return b["box"][0] < b["chat"][1] and b["box"][3] > b["chat"][0]


def readable(b):
    assert b["dark"] == on_chat(b), f"on the chat only with a dark ground, and that only there: {b}"


def normal(b, h):
    return b["box"][1] == h - 74


@pytest.mark.parametrize("scale", [0, 2, 3, 4])
def test_it_is_just_above_the_chat(qol, player, scale):
    p = player
    reboot(p, {"guiScale": str(scale)})
    try:
        for size in ((1280, 720), (1920, 1080), (2560, 1440)):
            p.page.set_viewport_size({"width": size[0], "height": size[1]})
            p.page.wait_for_timeout(800)
            quiet(qol, p)
            h = hud(p)["screen"][1]
            bar(qol, p, "base block: 28 blocks")
            b = wait_for(p)
            assert normal(b, h) and not b["dark"], f"no chat: the game's own place: {b}"
            quiet(qol, p)
            full(qol, p, 7)
            bar(qol, p, "base block: 28 blocks")
            b = wait_for(p)
            p.screenshot(f"{SHOTS}{size[0]}-scale{scale}")
            readable(b)
            if b["box"][0] < b["chat"][1]:
                lines, cross = b["chat"][0], h // 2
                # (a step higher where it would lie on the crosshair or on the line under it: "LOW AMMO", "click to play")
                at = cross - 8 if lines - 13 < cross + 24 and lines > cross - 8 else lines
                assert not b["dark"] and b["box"][3] == at, f"just above the lines, off the crosshair and the line under it: {b}"
            else:
                assert normal(b, h), b
            assert abs(b["box"][0] + b["box"][2] - hud(p)["screen"][0]) <= 2, f"in the middle: {b}"
    finally:
        p.page.set_viewport_size({"width": 1280, "height": 720})
        reboot(p, {"guiScale": "0"})


def wait_for(p):
    out = []
    wait(lambda: out.append(lying(p)) or out[-1] and out[-1]["text"] != "looking", "the action bar", 5)
    return out[-1]


def test_a_message_moves_once_at_most(qol, player):
    p = player
    quiet(qol, p)
    watch(p)
    bar(qol, p, "one message, three seconds")
    wait(lambda: seen(p), "the message", 2)
    say(qol, p, 2)                                              # four rows: they reach it, it goes up
    wait(lambda: seen(p)[-1]["moves"] > seen(p)[0]["moves"], "it moves", 2)
    say(qol, p, 2)                                              # and reach it again
    wait(lambda: seen(p)[-1]["dark"], "the later lines reached it: then it has its dark ground", 2)
    quiet(qol, p)
    got = seen(p)
    places = [b["box"][1] for b in got]
    steps = sum(x != y for x, y in zip(places, places[1:]))
    # the page's state comes twice a second; the client's own counter has the moves between two of them as well
    assert steps == 1 and got[-1]["moves"] - got[0]["moves"] == 1, f"once: {places}"
    for b in got:
        readable(b)


def test_it_waits_up_there_until_the_chat_has_faded(qol, player):
    """A countdown that comes again every second, and lines that fade one after the other."""
    p = player
    quiet(qol, p)
    watch(p)
    for i in range(5):
        say(qol, p, 1)
        time.sleep(0.9)
    end, n = time.time() + 17, 0
    while time.time() < end:
        n += 1
        bar(qol, p, f"base block: {n} blocks")
        time.sleep(0.9)
    got = seen(p)
    assert all(b["text"].startswith("base block: ") for b in got), {b["text"] for b in got}
    for b in got:
        readable(b)
    places = [b["box"][1] for b in got]
    h = got[-1]["h"]
    moves = [(x, y) for x, y in zip(places, places[1:]) if x != y]
    assert len(moves) == 1 and moves[0][1] == h - 74 and places[0] < h - 74, f"up there, and back in one step: {moves}"


def test_over_the_open_chat(qol, player):
    """Twenty lines and the chat open: at 1280 x 720 they reach the top of the screen, at 1920 x 1080 there is room above them."""
    p = player
    try:
        for size, room in (((1280, 720), False), ((1920, 1080), True)):
            p.page.set_viewport_size({"width": size[0], "height": size[1]})
            p.page.wait_for_timeout(800)
            quiet(qol, p)
            full(qol, p, 20)
            p.grab()
            p.page.keyboard.press("t")
            p.page.wait_for_timeout(800)
            bar(qol, p, "base block: 28 blocks")
            b = wait_for(p)
            p.screenshot(f"{SHOTS}open-{size[0]}")
            readable(b)
            assert b["dark"] is not room, b
            p.page.keyboard.press("Escape")
            p.page.wait_for_timeout(500)
    finally:
        p.page.set_viewport_size({"width": 1280, "height": 720})


CHAT = {"hidden": {"chatVisibility": "2"}, "tall": {"chatHeightUnfocused": "1.0"}, "small": {"chatScale": "0.5"}, "narrow": {"chatWidth": "0.0"},
        "spaced": {"chatLineSpacing": "1.0"}}
PLAIN = {"chatVisibility": "0", "chatHeightUnfocused": "0.4375", "chatScale": "1.0", "chatWidth": "1.0", "chatLineSpacing": "0.0"}


@pytest.mark.parametrize("name", list(CHAT))
def test_the_chat_as_somebody_set_it(qol, player, name):
    p = player
    reboot(p, CHAT[name])
    try:
        quiet(qol, p)
        h = hud(p)["screen"][1]
        if name == "hidden":
            say(qol, p, 20)
            p.page.wait_for_timeout(1000)
        else:
            full(qol, p, 20)
        bar(qol, p, "base block: 28 blocks")
        b = wait_for(p)
        p.screenshot(f"{SHOTS}chat-{name}")
        readable(b)
        assert b["dark"] == (name == "tall"), f"only the tall chat leaves no room above it: {b}"
        if name == "tall":
            assert normal(b, h), b
            return
        if name in ("hidden", "narrow"):
            assert normal(b, h), f"nothing is in its way: {b}"
        else:
            assert b["box"][1] < h - 74, b
        assert not (b["box"][3] > h / 2 - 8 and b["box"][1] < h / 2 + 24), f"off the crosshair: {b}"
    finally:
        reboot(p, PLAIN)


def test_with_a_car_and_a_sidebar(qol, player):
    p = player
    qol.scene.clear_area(X, Z, r=12)
    car = qol.con.test("state", "garage-spawn", p.name, "cagouille", X, GROUND, Z)["id"]
    try:
        qol.con.test("state", "garage-seat", p.name, car, 0)
        qol.con.run('scoreboard objectives add bartest dummy "a sidebar with a long title"')
        for i in range(12):
            qol.con.run(f"scoreboard players set someone_{i} bartest {i}")
        qol.con.run("scoreboard objectives setdisplay sidebar bartest")
        p.page.wait_for_timeout(2500)
        quiet(qol, p)
        full(qol, p, 7)
        bar(qol, p, "a line as long as the longest hints are, so it nearly reaches from side to side")
        b = wait_for(p)
        p.screenshot(f"{SHOTS}car")
        readable(b)
        top, bottom, _, gauges, left = hud(p)["side"]
        w = hud(p)["screen"][0]
        assert b["scale"] >= 70 and b["box"][3] <= gauges, f"off the gauges: {b}, from {gauges}"
        assert b["box"][2] <= left or b["box"][3] <= top or b["box"][1] >= bottom, f"off the sidebar ({left}-{w}, {top}-{bottom}): {b}"
    finally:
        qol.con.run("scoreboard objectives remove bartest")
        qol.con.test("reset", "garage")


@pytest.mark.parametrize("view", [(844, 390), (390, 844)], ids=["lying", "upright"])
def test_on_a_phone(qol, view):
    ctx, g, p, f = phone(qol, "smptester", view)
    try:
        p.page.wait_for_timeout(1500)
        full(qol, p, 7)
        bar(qol, p, "base block: 28 blocks")
        b = wait_for(p)
        p.screenshot(f"{SHOTS}phone-{view[0]}")
        readable(b)
        off_the_buttons(b, g.js(BUTTONS, hud(p)["screen"][0]))
    finally:
        ctx.close()
        time.sleep(1.5)
        qol.forget("smptester")
