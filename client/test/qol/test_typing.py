"""The typing bubble (owner 2026-12-26): a chat line shows live above the typist's head for players within 32 blocks.

The hard rule under test, on both sides: a line starting with "/" is never sent by the client (checked on what really
arrived at the server, `state typing` → got) and is refused by the server when a modified client sends it anyway.
"""
import json
import shutil
import struct
import time

import pytest

from qol.test_gamepad import BACK, DOWN, STUB, Pad
from qol.test_gamepad import A as PAD_A
from qol_fixtures import GROUND, PLAYERS, chat_lines
from workdir import WORKDIR

X, Z = 6400, 1300
A, B = "smptester", "smpalt"
PICS = WORKDIR / "webcraft-sites" / "wave1-notes" / "bubble-gifs-pictures"


def st(p):
    raw = p.g.js("() => window.__smpHud || null")
    return (json.loads(raw) if raw else {}).get("typing", {})


def bubble(p, who):
    return st(p).get("bubbles", {}).get(who)


_pump = []                                     # a page: console events (screens, chat lines) only arrive while playwright runs


def wait(cond, what, timeout=6.0):
    deadline = time.time() + timeout
    while True:
        got = cond()
        if got:
            return got
        assert time.time() < deadline, what() if callable(what) else what
        _pump[0].wait_for_timeout(100)


def wait_bubble(p, who, want, timeout=6.0):
    wait(lambda: bubble(p, who) == want, lambda: f"{p.name} sees {bubble(p, who)!r} over {who}, wanted {want!r}", timeout)


def server(qol, name=A):
    return qol.con.test("state", "typing", name)


def got(qol, name=A):
    """Every line the server really received from that player's client."""
    return [l for n, l in server(qol)["got"] if n == name]


def out(qol, to=B, who=A):
    return [t for v, n, t in server(qol)["out"] if v == to and n == who]


def forge(qol, line, name=A, raw=None):
    data = raw if raw is not None else b"\x08" + struct.pack(">H", len(line.encode("utf-8"))) + line.encode("utf-8")
    r = qol.con.test("state", "qol-raw", name, data.hex())
    assert r["ok"] and r["online"] and not r["thrown"], r


def hud(p, cmd):
    p.g.js("(c) => { window.__smpHudCmd = c; }", cmd)
    p.page.wait_for_timeout(300)


@pytest.fixture
def two(qol):
    a, b = qol.player(A), qol.player(B)
    _pump[:] = [b.page]                                              # (b's page stays open in every test)
    for p in (a, b):
        p.close_any_screen()
        qol.con.run(f"gamemode survival {p.name}")
        qol.con.run(f"effect clear {p.name}")
    qol.scene.clear_area(X, Z, r=8)
    qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z + 0.5} 0 0")
    qol.con.run(f"tp {B} {X + 0.5} {GROUND} {Z + 4.5} 180 -8")
    a.page.wait_for_timeout(1500)
    wait(lambda: bubble(b, A) is None and not server(qol)["text"], "a clean start")
    qol.con.test("state", "typing-reset")
    qol.con.test("state", "qol-reset")
    yield a, b
    b.page.wait_for_timeout(100)
    for p in (a, b):
        if not p.page.is_closed() and p.g.screens and p.g.screens[-1] == "ChatScreen":
            p.close_screen()


def open_chat(p, key="t"):
    n = len(p.g.screens)
    p.page.keyboard.press(key)
    wait(lambda: "ChatScreen" in p.g.screens[n:], "chat open")
    p.page.wait_for_timeout(200)


def test_the_line_shows_live_and_goes_when_it_is_sent_closed_or_emptied(qol, two):
    a, b = two
    open_chat(a)
    a.page.keyboard.type("hello", delay=60)
    wait_bubble(b, A, "hello")
    wait(lambda: A in st(b)["drawn"], "drawn over the head")
    a.page.keyboard.type(" there friend", delay=60)
    wait_bubble(b, A, "hello there friend")
    seen = [t for t in out(qol) if t]
    assert len(set(seen)) >= 4 and all("hello there friend".startswith(t.rstrip()) for t in seen), f"live, not at the end: {seen}"
    assert bubble(a, A) is None and st(a)["drawn"] == [], "never over your own head"
    b.page.wait_for_timeout(4500)                                    # standing still: it stays (the client repeats it)
    assert bubble(b, A) == "hello there friend"

    n = len(b.g.console)
    a.page.keyboard.press("Enter")                                   # sent
    wait(lambda: any("hello there friend" in l for l in chat_lines(b.g, n)), "the message itself")
    wait_bubble(b, A, None, 1.5)

    open_chat(a)
    a.page.keyboard.type("oops")
    wait_bubble(b, A, "oops")
    for _ in range(4):
        a.page.keyboard.press("Backspace")
    wait_bubble(b, A, None, 1.5)                                    # emptied
    a.page.keyboard.type("again")
    wait_bubble(b, A, "again")
    a.page.keyboard.press("Escape")                                  # closed without sending
    wait_bubble(b, A, None, 1.5)
    assert out(qol)[-1] == "", "cleared by a message, not by a time-out"


def test_a_command_never_leaves_the_client(qol, two):
    a, b = two
    secrets = ("secret", "msg", "hunter2")
    open_chat(a, "/")
    a.page.keyboard.type("msg smpalt secret one", delay=30)
    a.page.wait_for_timeout(600)
    a.page.keyboard.press("Tab")                                     # the game's own completion list
    a.page.wait_for_timeout(300)
    a.page.keyboard.press("Home")                                    # take the slash off: the rest is still a command's
    a.page.keyboard.press("Delete")
    a.page.wait_for_timeout(600)
    assert st(a)["quiet"] and got(qol) == [], got(qol)
    a.page.keyboard.press("Control+a")
    a.page.keyboard.press("Backspace")
    a.page.wait_for_timeout(300)
    a.page.keyboard.type("   /msg smpalt secret two", delay=30)      # vanilla runs this too: leading spaces are trimmed
    a.page.wait_for_timeout(600)
    assert got(qol) == [], got(qol)
    a.page.keyboard.press("Control+a")
    a.page.keyboard.press("Backspace")
    a.page.wait_for_timeout(300)
    a.page.keyboard.type("hi", delay=60)                             # an ordinary line again
    wait_bubble(b, A, "hi")
    a.page.keyboard.press("Home")                                    # ... made into a command: gone at once
    a.page.keyboard.type("/")
    wait_bubble(b, A, None, 1.5)
    a.page.keyboard.press("End")
    a.page.keyboard.type(" hunter2", delay=30)
    a.page.wait_for_timeout(600)
    a.page.keyboard.press("Control+a")
    a.page.keyboard.press("Backspace")
    a.page.keyboard.type("/list")                                    # sent for real, then fetched back from the history
    a.page.keyboard.press("Enter")
    a.page.wait_for_timeout(500)
    open_chat(a)
    a.page.keyboard.press("ArrowUp")
    a.page.wait_for_timeout(600)
    a.page.keyboard.press("Escape")
    a.page.wait_for_timeout(500)
    lines = got(qol)
    assert "hi" in lines and not [l for l in lines if "/" in l or any(s in l for s in secrets) or "list" in l], lines
    assert server(qol)["refused"] == 0


def test_a_forged_client_cannot_show_a_command_or_anything_nasty(qol, two):
    a, b = two
    forge(qol, "hello")
    wait_bubble(b, A, "hello")
    for line in ("/msg x secret", "  /secret", "\u200b/secret", "§c/secret", "\uff0fsecret", "\ue130/secret", "\u202e /secret"):
        forge(qol, "before")
        wait(lambda: server(qol)["text"] == "before", "the line before")
        forge(qol, line)
        assert server(qol)["text"] == "", repr(line)                  # refused, and it took the old bubble with it
        time.sleep(0.25)
    s = server(qol)
    assert s["refused"] == 7 and not [t for t in out(qol) if "secret" in t], s
    qol.con.test("state", "qol-reset")
    forge(qol, "§4§lred \u202ebidi\u0007 \ue120mic" + "x" * 10)
    wait_bubble(b, A, "red bidi mic" + "x" * 10)
    forge(qol, "w" * 256)
    wait(lambda: (bubble(b, A) or "").startswith("…ww") and len(bubble(b, A)) == 96, "cut to its end")
    before = server(qol)["text"]
    for raw in (b"\x08", b"\x08\x00", b"\x08\x00\x05ab", b"\x08\x00\x01a!!", b"\x08" + struct.pack(">H", 2000) + b"y" * 2000,
                b"\x08\x00\x02\xff\xff"):
        forge(qol, "", raw=raw)
    assert server(qol)["text"] == before
    forge(qol, "z" * 257)                                            # no chat box makes this
    assert server(qol)["text"] == ""
    qol.con.test("state", "qol-reset")


def test_a_flood_costs_the_others_nothing(qol, two):
    a, b = two
    qol.con.test("state", "typing-reset")
    t0 = time.time()
    while time.time() - t0 < 4:
        qol.con.test("state", "qol-raw", A, (b"\x08\x00\x03" + b"%03d" % (int(time.time() * 100) % 1000)).hex(), 50)
    took = time.time() - t0
    n = len(out(qol))
    assert 0 < n <= took / 0.15 + 2, f"{n} messages to the viewer in {took:.1f} s"
    assert qol.con.test("state", "qol-net", A)["dropped"].get("rate", 0) > 50
    wait_bubble(b, A, None, 9)                                       # nothing more is said: it goes by itself
    qol.con.test("state", "qol-reset")


def test_it_reveals_nobody_and_follows_the_range(qol, two):
    a, b = two
    open_chat(a)
    a.page.keyboard.type("psst")
    wait_bubble(b, A, "psst")
    qol.con.run(f"effect give {A} invisibility 30 0 true")
    wait_bubble(b, A, None, 1.5)
    a.page.wait_for_timeout(2500)
    assert bubble(b, A) is None and out(qol)[-1] == ""
    qol.con.run(f"effect clear {A}")
    wait_bubble(b, A, "psst")
    qol.con.run(f"tp {B} {X + 36.5} {GROUND} {Z + 0.5}")             # walks off
    wait_bubble(b, A, None, 1.5)
    qol.con.run(f"tp {B} {X + 0.5} {GROUND} {Z + 4.5} 180 -8")       # and back
    wait_bubble(b, A, "psst")
    qol.con.run(f"gamemode spectator {A}")
    wait_bubble(b, A, None, 1.5)
    qol.con.run(f"gamemode survival {A}")
    wait_bubble(b, A, "psst")


def test_death_world_change_and_leaving_end_it(qol, two):
    a, b = two
    open_chat(a)
    a.page.keyboard.type("last words")
    wait_bubble(b, A, "last words")
    qol.con.run(f"damage {A} 1000")
    wait(lambda: out(qol)[-1] == "", "cleared on death", 1.5)
    wait_bubble(b, A, None, 1.5)
    qol.player(A)                                                    # (respawns)
    qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z + 0.5} 0 0")
    a.page.wait_for_timeout(1500)
    forge(qol, "through the portal")
    wait_bubble(b, A, "through the portal")
    qol.con.run(f"execute in minecraft:the_end run tp {A} 0 80 0")
    wait(lambda: out(qol)[-1] == "" and server(qol)["text"] == "", "cleared on a world change", 1.5)
    qol.con.run(f"execute in minecraft:overworld run tp {A} {X + 0.5} {GROUND} {Z + 0.5} 0 0")
    a.page.wait_for_timeout(2500)
    forge(qol, "bye")
    wait_bubble(b, A, "bye")
    qol.forget(A)                                                    # the tab is closed
    wait(lambda: out(qol)[-1] == "", "cleared on leaving", 15)
    wait_bubble(b, A, None, 1.5)


def test_the_switch_covers_both_directions_and_sits_in_smp_settings(qol, two):
    a, b = two
    try:
        hud(a, "typing read")
        open_chat(a)
        a.page.keyboard.type("only for me")
        a.page.wait_for_timeout(800)
        assert got(qol) == [] and bubble(b, A) is None, "READ: yours isn't sent"
        a.page.keyboard.press("Escape")
        forge(qol, "from b", name=B)
        wait_bubble(a, B, "from b")
        hud(a, "typing off")
        wait_bubble(a, B, None, 1.5)
        forge(qol, "from b again", name=B)
        a.page.wait_for_timeout(800)
        assert bubble(a, B) is None, "OFF: nobody's shows"
        a.page.reload()                                              # kept in this browser
        a.g.wait_until(lambda: a.g.js("() => !!window.__smpHud") and a.g.in_world, "back in the world")
        a.page.wait_for_timeout(2500)
        assert st(a)["mode"] == "off"
        hud(a, "screen")                                             # the button: OFF → ON
        a.page.wait_for_timeout(500)
        shutil.copy(a.screenshot("typing-settings"), qol_shot("typing-settings"))
        _, _, w, _ = a.gui()
        a.click(a.gui_xy(w // 2 + 79, 30 + 44 + 10))
        wait(lambda: st(a)["mode"] == "on", "the button in SMP Settings", 3)
        a.close_screen()
    finally:
        hud(a, "typing on")


def test_off_by_config_and_a_hint_once(qol, two):
    a, b = two
    with qol.override({"qol4-client.typing.enabled": False}):
        a.page.wait_for_timeout(1000)
        open_chat(a)
        a.page.keyboard.type("nobody reads this")
        a.page.wait_for_timeout(800)
        assert got(qol) == []
        a.close_screen()
    a.page.wait_for_timeout(1000)
    qol.con.test("hints", A)
    qol.con.test("hints", B)
    mark = qol.con.mark
    hints = lambda: [m for m in qol.con.logs("SMPMSG", mark) if m["key"] == "hint-typing"]
    for _ in range(2):
        open_chat(a)
        a.page.keyboard.type("first time", delay=40)
        wait_bubble(b, A, "first time")
        a.page.keyboard.press("Escape")
        wait_bubble(b, A, None)
    # (another hint may be on a player's action bar: ours waits its turn, 3 s each)
    wait(lambda: [m["to"] for m in hints()] == [A], lambda: f"the one who types got the hint: {hints()}", 12)
    a.page.wait_for_timeout(500)
    assert [m["to"] for m in hints()] == [A], hints()                  # (who reads sees the line itself)
    qol.brand.assert_ok(hints())


def test_a_controller_players_line_shows_too(qol, two):
    a, b = two
    a.g.js(STUB)
    pad = Pad(a)
    pad.neutral()
    try:
        pad.tap(BACK)
        a.g.wait_until(lambda: a.g.js("() => { const k = document.getElementById('smp-osk'); return !!k && k.style.display !== 'none'; }"),
                       "the on-screen keyboard", 8000)
        pad.tap(PAD_A)
        pad.tap(DOWN)
        pad.tap(PAD_A)
        wait_bubble(b, A, "qa")                                      # q, and a below it
        a.close_screen()
        wait_bubble(b, A, None, 1.5)
    finally:
        pad.neutral()
        pad.connected(False)


def test_a_phone_players_line_shows_too(qol, two):
    from conftest import Game
    a, b = two
    name = "smpthird"
    qol.forget(name)
    ctx = qol.browser.new_context(viewport={"width": 844, "height": 390}, device_scale_factor=2, is_mobile=True, has_touch=True)
    ctx.add_cookies([qol.stack.cookie(next(u for u, n in PLAYERS if n == name))])
    ctx.add_init_script("try { localStorage.setItem('smp.voice', JSON.stringify({mode: 'off'})) } catch (e) {}")
    g = Game(ctx.new_page(), qol.stack.base)
    try:
        g.open()
        g.wait_until(lambda: g.in_world, "the phone in the world")
        g.page.wait_for_timeout(2000)
        g.page.touchscreen.tap(422, 195)
        g.wait_until(lambda: g.js("() => !!document.querySelector('.tc-field')"), "the touch layer", 10000)
        qol.con.run(f"tp {name} {X + 2.5} {GROUND} {Z + 1.5} 0 0")
        g.page.keyboard.press("t")
        g.wait_screen(lambda s: s == "ChatScreen", 8000)
        g.page.wait_for_timeout(500)
        g.page.tap(".tc-field")
        g.page.keyboard.type("/ms secret", delay=50)
        g.page.wait_for_timeout(600)
        g.js("""() => { const f = document.querySelector('.tc-field'); f.focus(); f.value = '';
                        f.dispatchEvent(new InputEvent('input', {bubbles: true, inputType: 'deleteContentBackward'})); }""")
        g.page.wait_for_timeout(400)
        assert got(qol, name) == [], got(qol, name)
        g.page.keyboard.type("from my phone", delay=50)
        wait_bubble(b, name, "from my phone")
        # what the phone itself sees: another player's bubble
        g.page.keyboard.press("Enter")
        wait_bubble(b, name, None, 1.5)
        qol.con.run(f"tp {name} {X - 2.5} {GROUND} {Z + 3.5} -135 -8")    # (beside the other viewer, not inside them)
        g.page.wait_for_timeout(1500)
        open_chat(a)
        a.page.keyboard.type("can you read this on your phone?")
        g.wait_until(lambda: json.loads(g.js("() => window.__smpHud"))["typing"]["bubbles"].get(A) == "can you read this on your phone?",
                     "the bubble on the phone", 6000)
        g.page.wait_for_timeout(600)
        g.page.screenshot(path=str(qol_shot("typing-phone")))
    finally:
        ctx.close()


def qol_shot(name):
    PICS.mkdir(parents=True, exist_ok=True)
    return PICS / f"{name}.png"


def test_pictures_of_the_whole_head(qol, two):
    """For the eye: tag alone, each mark, mic + inventory + bubble together, short and four lines, sneaking, a wall."""
    a, b = two

    def shot(name):
        b.page.wait_for_timeout(700)
        shutil.copy(b.screenshot(f"typing-{name}"), qol_shot(f"typing-{name}"))
    qol.con.run("time set 6000")
    from qol.test_voice import dbg, marks, setv
    for p in (a, b):
        setv(p, "on", "true")
        p.grab()
        p.g.js("() => window.__smpVoice.askMic()")
    wait(lambda: dbg(a)["mic"] == "ok" and dbg(a)["ws"] and dbg(b)["ws"], "voice ready", 20)
    setv(a, "mode", "always")                                        # the fake microphone never stops talking
    qol.con.run(f"tp {B} {X + 0.5} {GROUND} {Z + 3.5} 180 -12")
    wait(lambda: marks(b).get(A) == "talking", lambda: marks(b), 15)
    shot("mic")
    a.key("e")
    shot("mic-and-inventory")                                        # the icon in the mic's old spot, the mic after it
    a.close_screen()
    open_chat(a)
    a.page.wait_for_timeout(500)
    shot("mic-and-empty-line")
    a.page.keyboard.type("hi!")
    wait_bubble(b, A, "hi!")
    shot("short")
    a.page.keyboard.type(" does anyone have some spare iron? I need about two stacks for the rails to the village")
    b.page.wait_for_timeout(800)
    shot("long")
    a.page.keyboard.press("Control+a")
    a.page.keyboard.type("w" * 120)
    b.page.wait_for_timeout(800)
    shot("one-long-word")
    a.page.keyboard.press("Control+a")
    a.page.keyboard.type("behind a wall")
    wait_bubble(b, A, "behind a wall")
    qol.scene.fill(X - 2, GROUND, Z + 2, X + 2, GROUND + 4, Z + 2, "stone")
    shot("wall")
    qol.scene.fill(X - 2, GROUND, Z + 2, X + 2, GROUND + 4, Z + 2, "air")
    qol.con.run("time set 18000")
    shot("night")
    qol.con.run("time set 6000")
    qol.con.run(f"tp {B} {X + 0.5} {GROUND} {Z + 14.5} 180 0")
    shot("far")
    a.close_screen()
    qol.con.run(f"tp {B} {X + 0.5} {GROUND} {Z + 3.5} 180 -12")
    a.sneak(True)
    forge(qol, "psst, over here")
    wait_bubble(b, A, "psst, over here")
    shot("sneaking")
    a.sneak(False)
    for p in (a, b):
        setv(p, "mode", "ptt")
