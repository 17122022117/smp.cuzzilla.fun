"""TVs in the browser (docs/TV-PLAN.md): the question before the first video, the page, the same moment for everybody, stalls,
the full screen, sound through distance and walls, what the screens say, and that nothing but the one player gets a frame.
YouTube is a stand-in here (fake_youtube.html, the same messages): the real one is test_tv_real.py.
"""
import base64
import json
import math
import os
import shutil
import time
from pathlib import Path

import pytest

from qol_fixtures import GROUND, PLAYERS, gui_geometry
from stack import STACK

from . import test_friends_client as fc
from .test_friends_client import cmd, hud, leave, middle, press, widget
from .test_gamepad import A as PAD_A, LT, STUB, Pad
from .test_shops import close_dialog
from .test_shops_inputs import phone, wake_cursor
from .test_touch_controls import center, set_screen_taps

X, Z = 1700, 700
A, B = PLAYERS[0][1], PLAYERS[1][1]
HOST = "https://www.youtube-nocookie.com"
V1, V2, NOPLAY = "aaaaaaaaaa1", "aaaaaaaaaa2", "err101aaaaa"
FAKE = (Path(__file__).parent / "fake_youtube.html").read_text()
SHADER = os.environ.get("SMP_SHADER", "")
OUT = STACK / "shots" / "tv"
LINK = "https://www.youtube.com/watch?v="


def wait(p, cond, what, timeout=10.0):
    """As in test_friends_client, and a step that never came leaves a picture and what the TV code thinks."""
    try:
        return fc.wait(p, cond, what, timeout)
    except AssertionError as e:
        name = f"fail-{p.name}-{what.replace(' ', '-').replace('/', '')[:40]}"
        try:
            p.page.screenshot(path=str(OUT / f"{name}.png"))
            raise AssertionError(f"{what}; picture {name}.png; screens {p.g.screens[-4:]}; tv {json.dumps(hud(p).get('tv'))[:900]}") from e
        except AssertionError:
            raise


def says_yes(p):
    """Yes to videos, as a player does it: the switch on the settings page."""
    if tv(p).get("consent") != 1:
        cmd(p, "tv settings")
        press(p, "Videos on TVs: OFF")
        wait(p, lambda: tv(p)["consent"] == 1, "videos are on")
        leave(p)


def stand_in(page):
    """This page's YouTube is ours, and everything it asked for is kept."""
    asked = []

    def film(route):
        asked.append((route.request.url, route.request.headers.get("referer", "")))
        route.fulfill(status=200, content_type="text/html", body=FAKE)
    page.route(HOST + "/**", film)
    page.route("https://i.ytimg.com/**", lambda r: (asked.append((r.request.url, "")), r.fulfill(
        status=200, headers={"access-control-allow-origin": "*"}, content_type="image/png", path=str(STACK / "still.png"))))
    return asked


def left_alone(qol, *names):
    """The shared players as other files expect them: friends can't hurt or push each other, resistance takes the hits."""
    qol.con.test("reset", "friends")
    for n in names:
        qol.con.run(f"effect clear {n} minecraft:resistance")


@pytest.fixture(scope="module")
def two(qol):
    from PIL import Image
    STACK.mkdir(exist_ok=True)
    im = Image.new("RGB", (320, 180), (40, 90, 200))
    im.paste((240, 180, 40), (0, 0, 160, 180))
    im.save(STACK / "still.png")
    OUT.mkdir(parents=True, exist_ok=True)
    with qol.override({"tvs.enabled": True, "tvs.per-player": 8, "tvs.per-chunk": 8}):
        qol.restart_server()
        yield
        qol.con.test("reset", "tvs")
        left_alone(qol, A, B)


@pytest.fixture
def room(qol, two):
    """A's TV, running, in a clean spot; A in front of it, B far away. Both said yes to YouTube before."""
    a, b = qol.player(A), qol.player(B)                     # (a test may have closed one: this boots them again)
    for p in (a, b):
        p.page.unroute(HOST + "/**")
        stand_in(p.page)
        close_dialog(p)
        leave(p)
        cmd(p, "tv leave")
        says_yes(p)
        qol.con.run(f"gamemode survival {p.name}")
        qol.con.run(f"effect give {p.name} minecraft:resistance 600 4 true")
        qol.con.food(p.name, 20)
    qol.con.test("reset", "tvs")
    for u, what in ((V1, "200 First Film"), (V2, "200 Second Film"), (NOPLAY, "200 Home Only")):
        qol.con.test("state", "tv-title", u, what)
    qol.con.run("time set 6000")
    qol.scene.clear_area(X, Z, r=14)
    qol.con.run(f"execute in minecraft:overworld run tp {B} {X + 300} {GROUND} {Z}")      # (where the last test left them, they stand in the way)
    qol.con.test("state", "friends-make", A, B)
    yield a, b
    leave(a)
    leave(b)


def tv(p):
    return hud(p).get("tv", {})


def player(p):
    return tv(p).get("player") or {}


def tvs(qol):
    return qol.con.test("state", "tvs")["tvs"]


def frame(p):
    return next((f for f in p.page.frames if f.url.startswith(HOST)), None)


def fake(p, what="fake.pos()"):
    return frame(p).evaluate(f"() => {what}")


def look(p, back=5, dx=0):
    p.close_any_screen()
    p.aim(X + dx, GROUND, Z - back, at=(X, GROUND + 1, Z), dy=0.2)


def build(qol, a, tier=0):
    qol.scene.clear_inv(A)
    qol.con.test("state", "tv-item", A, tier)
    a.aim(X, GROUND, Z - 3, at=(X, GROUND - 1, Z), dy=1.0)
    a.use()
    t = wait(a, lambda: next(iter(tvs(qol)), None), "the TV stands")
    qol.scene.set(X, GROUND, Z + 1, "redstone_block")
    wait(a, lambda: tvs(qol)[0]["powered"], "it has power")
    wait(a, lambda: any(x["on"] == 1 for x in tv(a).get("tvs", [])), "the screen is on")
    a.page.wait_for_timeout(1500)
    close_dialog(a)                                         # (the how-it-works card, once)
    return t


def open_page(p):
    look(p, 3, 0 if p.name == A else 2)                     # (two players on one spot: the click lands on the other one)
    p.use()
    p.page.wait_for_timeout(400)


def put_on(qol, a, video=V1):
    open_page(a)
    wait(a, lambda: widget(a, "Done"), "the TV's page")
    press(a, "YouTube link")
    a.page.keyboard.type(LINK + video)
    a.page.keyboard.press("Enter")
    wait(a, lambda: tvs(qol)[0]["play"].get("video") == video or tvs(qol)[0]["play"].get("queue"), "the server has it")


def both_watch(qol, a, b):
    build(qol, a)
    put_on(qol, a)
    leave(a)
    look(a)
    wait(a, lambda: player(a).get("begun"), "A sees it", 20)
    a.page.wait_for_timeout(5000)
    look(b, 5, 2)
    wait(b, lambda: player(b).get("begun"), "B, who comes later, sees it", 20)


def apart(a, b):
    """How far the two players' pictures are from each other, in seconds (asked at nearly the same time)."""
    x = [(fake(a) - time.time(), fake(b) - time.time()) for _ in range(3)]
    return min((abs(p - q) for p, q in x))


def pic(p, name):
    path = OUT / f"{name}.png"
    p.page.screenshot(path=str(path))
    if os.environ.get("TV_SHOTS"):
        Path(os.environ["TV_SHOTS"]).mkdir(parents=True, exist_ok=True)
        shutil.copy(path, os.environ["TV_SHOTS"])
    from PIL import Image
    return Image.open(path).convert("RGB")


def frames(p):
    """The game's own frames in 2 s (window.__smpGf; never a loop of ours: with the test pages' 30 fps cap the two starve each other)."""
    p.page.keyboard.press("1")                              # (a minute without a key and the game idles)
    p.g.js("() => { window.__smpGf = []; }")
    p.page.wait_for_timeout(2000)
    return p.g.js("() => { const r = window.__smpGf; window.__smpGf = null; return r.length; }")


MENU_DIM = 0.7                                              # the pause menu's shade over the world (and the film)


def reds(im, dim=1.0):
    """Pixels of the stand-in's own red: the picture shows there. dim: how much of its light a menu over it leaves."""
    px = im.load()
    return sum(px[x, y][0] > 190 * dim and 40 * dim < px[x, y][1] < 80 * dim and 40 * dim < px[x, y][2] < 80 * dim
               for x in range(0, im.width, 4) for y in range(0, im.height, 4))


# ------------------------------------------------------------------ the first time

def test_asked_once_and_nothing_from_youtube_before_yes(qol, room):
    a, _ = room
    build(qol, a)
    put_on(qol, a)
    qol.forget(B)                                           # a new visit: nothing answered yet
    b = qol.player(B)
    asked = stand_in(b.page)
    look(b, 6, 2)
    wait(b, lambda: any(t["entry"] for t in tv(b).get("tvs", [])), "B's game knows of the film")
    b.page.wait_for_timeout(4000)
    assert asked == [] and frame(b) is None, "not one request before B says yes"
    pic(b, "ask-0-world")
    open_page(b)
    wait(b, lambda: widget(b, "Yes, play them"), "the question")
    pic(b, "ask-1-question")
    press(b, "Yes, play them")
    leave(b)
    look(b, 5, 2)
    wait(b, lambda: player(b).get("begun"), "it plays", 20)
    url, ref = next(x for x in asked if "/embed/" in x[0])
    assert url.startswith(f"{HOST}/embed/{V1}?") and ref, "the player learns which site it is on (YouTube's rule)"
    assert b.g.js("() => localStorage.getItem('smp.tv')").startswith("1,")
    # and OFF in the settings ends it at once
    cmd(b, "tv settings")
    press(b, "Videos on TVs: ON")
    wait(b, lambda: frame(b) is None, "the frame is gone")
    press(b, "Videos on TVs: OFF")
    leave(b)


# ------------------------------------------------------------------ the same moment

def test_two_players_see_the_same_moment(qol, room):
    a, b = room
    both_watch(qol, a, b)
    b.page.wait_for_timeout(6000)
    steady = []
    for _ in range(20):
        b.page.wait_for_timeout(500)
        steady.append(round(apart(a, b), 3))
    print("TVFAKE apart s", steady, player(a), player(b), flush=True)
    assert max(steady) < 0.5, steady
    ia, ib = pic(a, "same-A"), pic(b, "same-B")
    assert reds(ia) > 200 and reds(ib) > 200, "both have the picture on the TV"
    # one hangs for 5 s: the other goes on, the first comes back to the same moment
    a0, t0 = fake(a), time.time()
    fake(b, "fake.hang(5)")
    a.page.wait_for_timeout(4000)
    assert abs(fake(a) - a0 - (time.time() - t0)) < 0.4, "A noticed nothing"
    wait(b, lambda: apart(a, b) < 0.5, "B caught up", 15)
    # pause, jump and play are everybody's
    open_page(a)
    press(a, "Pause")
    wait(b, lambda: fake(b, "fake.state") == 2, "B's stands too")
    b.page.wait_for_timeout(3500)
    assert apart_paused(a, b) < 0.35, "at the same picture"
    press(a, "+15 s")
    wait(b, lambda: apart_paused(a, b) < 0.35, "both jumped", 8)
    press(a, "Play")
    leave(a)
    look(a)
    wait(b, lambda: fake(b, "fake.state") == 1 and fake(a, "fake.state") == 1, "both run")
    wait(b, lambda: apart(a, b) < 0.5, "together", 15)
    # B reloads the page: back at the running moment, not at the start, and not asked again
    n = len(b.g.screens)
    b.page.reload()
    b.g.wait_until(lambda: "LevelLoadingScreen" in b.g.screens[n:] and b.g.screens[-1] == "-", "in the world again", 90000)
    look(b, 5, 2)
    wait(b, lambda: player(b).get("begun"), "again", 25)
    wait(b, lambda: apart(a, b) < 0.5, "at the same moment", 15)


def test_jumps_in_quick_succession_are_all_followed(qol, room):
    """The film is moved again while the last jump still settles, five times: the picture is there within a second or two of
    the last one. (A client took somebody else's move for its own failed jump and waited longer and longer.)"""
    a, _ = room
    build(qol, a)
    put_on(qol, a)
    leave(a)
    look(a)
    wait(a, lambda: player(a).get("begun"), "it plays", 20)
    a.page.wait_for_timeout(3000)
    open_page(a)
    slow = []
    for i in range(4):
        for label in ("+15 s", "+15 s", "-15 s", "+15 s", "+15 s"):
            press(a, label)
            a.page.wait_for_timeout(700)
        t0 = time.time()
        wait(a, lambda: abs(player(a)["time"] - player(a)["should"]) < 1, f"there after round {i}", 20)
        slow.append(round(time.time() - t0, 1))
    print("TVJUMPS s", slow, player(a), flush=True)
    assert max(slow) < 2, slow


def apart_paused(a, b):
    return abs(fake(a) - fake(b))


def test_the_film_changes_for_both_and_says_why_it_cant(qol, room):
    a, b = room
    both_watch(qol, a, b)
    put_on(qol, a, V2)
    press(a, "Skip")
    leave(a)
    look(a)
    for p in (a, b):
        wait(p, lambda: frame(p) and fake(p, "fake.id") == V2, "the next film", 12)
    put_on(qol, a, NOPLAY)
    press(a, "Skip")
    wait(a, lambda: "outside YouTube" in tv(a).get("news", "") + tv(a).get("why", "") + tv(a).get("reply", "") or "can't be played" in tv(a).get("news", ""), "it says why", 15)


# ------------------------------------------------------------------ the picture

def test_what_stands_in_front_covers_it_and_every_size(qol, room):
    a, _ = room
    build(qol, a)
    im = pic(a, "size-0-empty")
    put_on(qol, a)
    leave(a)
    look(a)
    wait(a, lambda: player(a).get("begun"), "it plays", 20)
    a.page.wait_for_timeout(800)
    free = reds(pic(a, "size-0"))
    qol.scene.fill(X - 1, GROUND + 1, Z - 2, X + 1, GROUND + 2, Z - 2, "stone")
    a.page.wait_for_timeout(1000)
    covered = reds(pic(a, "covered"))
    assert free > 300 and covered < free * 0.35, (free, covered)
    qol.scene.fill(X - 1, GROUND + 1, Z - 2, X + 1, GROUND + 2, Z - 2, "air")
    cost = {1: ("panel 9", "plastic 8", "gold_ingot 4"), 2: ("panel 13", "plastic 16", "diamond 4"), 3: ("panel 17", "plastic 32", "netherite_ingot 1"),
            4: ("panel 64", "panel 35", "plastic 64", "diamond_block 8", "netherite_ingot 4", "nether_star 1")}
    for tier, back in ((1, 6), (2, 7), (3, 8), (4, 13)):
        for c in cost[tier]:
            k, n = c.split()
            if k in ("panel", "plastic"):
                qol.con.test("state", "tv-item", A, k, n)
            else:
                qol.scene.give(A, k, int(n))
        assert qol.con.test("state", "tv-upgrade", A, tvs(qol)[0]["id"])["ok"], tier
        look(a, back)
        a.page.wait_for_timeout(1500)
        assert fake(a, "fake.id") == V1 and player(a)["begun"], "it grew without a new start"
        assert reds(pic(a, f"size-{tier}")) > 300
    qol.con.run("time set 18000")
    a.page.wait_for_timeout(1500)
    pic(a, "size-4-night")
    # its hall: the lamps go down while it plays, and come back when it stops
    wait(a, lambda: tv(a)["house"] < 0.5, "the lamps go down", 6)
    pic(a, "size-4-night-dim")
    qol.scene.set(X, GROUND, Z + 1, "air")
    wait(a, lambda: tv(a)["house"] > 0.99, "lights on again", 8)
    qol.scene.set(X, GROUND, Z + 1, "redstone_block")
    qol.con.run("time set 6000")
    assert im


def test_only_the_screen_lets_the_page_through(qol, room):
    """The canvas is see-through where the film shows and nowhere else, and not at all without a TV in view: not at the horizon
    (qol/test_opaque_canvas.py), and not in what comes after a frame with a TV. SMP_SHADER=<pack>: the same under a pack."""
    from qol.test_opaque_canvas import WATCH, see_through
    a, _ = room
    page = a.page
    page.evaluate("() => { " + WATCH + " window.__alpha.label = 'play'; }")
    if SHADER:
        a.g.js("(n) => window.__shaderPack(n)", SHADER)
        a.g.wait_until(lambda: (a.g.js("() => window.__shaderPackStatus()") or "\n").split("\n")[1].strip() == "Active", "the shader pack active", 90000)
        page.wait_for_timeout(5000)
    build(qol, a)
    put_on(qol, a)
    leave(a)
    look(a)
    wait(a, lambda: player(a).get("begun"), "it plays", 20)
    page.wait_for_timeout(1500)
    n, last = see_through(page), page.evaluate("() => window.__alpha.last")
    film = page.evaluate("() => { const f = [...document.querySelectorAll('iframe')].find(e => getComputedStyle(e).display !== 'none' && e.getBoundingClientRect().width > 50);"
                         " const r = f.getBoundingClientRect(); return [r.left, r.top, r.right, r.bottom]; }")
    print("TVALPHA", {"see": n, "box": last["box"], "film": film}, flush=True)
    pic(a, "alpha-hole" + ("-pack" if SHADER else ""))
    assert n > 5000, "the film shows through its hole"
    x0, y0, x1, y1 = last["box"]
    assert x0 >= film[0] - 3 and y0 >= film[1] - 3 and x1 <= film[2] + 3 and y1 <= film[3] + 3, (last["box"], film)
    qol.con.run(f"execute in minecraft:overworld run tp {A} {X + 0.5} {GROUND} {Z - 4.5} 180 0")    # the TV behind them: the bare horizon
    page.wait_for_timeout(1500)
    assert see_through(page) == 0, "no TV in view"
    look(a)
    wait(a, lambda: player(a).get("begun"), "it plays again", 20)
    page.wait_for_timeout(1000)
    assert see_through(page) > 5000
    a.g.in_world = False                                    # out of the world with the TV in view: menus and loading screens
    qol.con.run(f"kick {A} test")
    seen = []
    for _ in range(40):
        page.evaluate("() => { window.__alphaWant = 1; }")
        page.wait_for_timeout(150)
        x = page.evaluate("() => window.__alpha.last")
        if not a.g.in_world and "level=false" in a.g._last_frame:
            seen.append(x["see"])
    print("TVALPHA", {"after the world": seen}, flush=True)
    page.reload()                                           # (a kicked player stays on the screen that says so)
    a.g.wait_until(lambda: a.g.in_world, "back in the world")
    page.wait_for_timeout(2500)
    assert len(seen) > 3 and max(seen[1:]) == 0, seen


def stand(qol, a, x, z, face=0):
    """One more small TV on the ground, by hand: face 0 looks north (as build's), 180 south. Its number."""
    had, s = {t["id"] for t in tvs(qol)}, 1 if face == 0 else -1
    qol.scene.clear_inv(A)
    qol.con.test("state", "tv-item", A, 0)
    a.aim(x, GROUND, z - 3 * s, at=(x, GROUND - 1, z), dy=1.0)
    a.use()
    new = wait(a, lambda: next((t for t in tvs(qol) if t["id"] not in had), None), "one more TV stands")
    qol.scene.set(x, GROUND, z + s, "redstone_block")
    wait(a, lambda: next(t for t in tvs(qol) if t["id"] == new["id"])["powered"], "it has power")
    close_dialog(a)
    return wait(a, lambda: next(t for t in tvs(qol) if t["id"] == new["id"])["play"].get("number"), "its number")


def film_at(qol, a, x, z, n, video):
    """The link typed in at the TV that stands there."""
    a.close_any_screen()
    a.aim(x, GROUND, z - 3, at=(x, GROUND + 1, z), dy=0.2)
    a.use()
    wait(a, lambda: widget(a, "Done"), "the TV's page")
    press(a, "YouTube link")
    a.page.keyboard.type(LINK + video)
    a.page.keyboard.press("Enter")
    wait(a, lambda: next(t for t in tvs(qol) if t["play"].get("number") == n)["play"].get("video") == video, "the server has it")
    leave(a)


def hole(p):
    """The canvas' see-through pixels as a share of the film's box on the screen: (share, the film's visible box, nothing outside it)."""
    from qol.test_opaque_canvas import see_through
    n, last = see_through(p.page, 2), p.page.evaluate("() => window.__alpha.last")
    f = p.page.evaluate("""() => { const f = [...document.querySelectorAll('iframe')].find(e => getComputedStyle(e).display !== 'none' && e.src.includes('youtube'));
        if (!f) return [0, 0, 0, 0]; const r = f.getBoundingClientRect(); return [Math.max(0, r.left), Math.max(0, r.top), Math.min(innerWidth, r.right), Math.min(innerHeight, r.bottom)]; }""")
    w, h, b = max(0, f[2] - f[0]), max(0, f[3] - f[1]), last["box"]
    inside = n == 0 or b[0] >= f[0] - 3 and b[1] >= f[1] - 3 and b[2] <= f[2] + 3 and b[3] <= f[3] + 3
    return n / max(1, w * h), (round(w), round(h)), inside


@pytest.mark.parametrize("runs", ["first", "middle", "last"])
def test_several_tvs_in_view_and_the_film_shows_on_the_one_that_plays(qol, room, runs):
    """2026-12-29, seen with five TVs side by side: the running one was black, its hole was cut where the TV handled last in the frame
    stands. Three in a row and one behind the viewer's back; near, far, half covered, turning, with a menu, and one more film next to it.
    SMP_SHADER=<pack>: the same under a pack (it cuts the hole a second time, from its own copy of the corners)."""
    from qol.test_opaque_canvas import WATCH
    a, _ = room
    page, bad = a.page, []
    page.evaluate("() => { if (!window.__alpha) { " + WATCH + " } window.__alpha.label = 'play'; }")
    if SHADER:
        a.g.js("(n) => window.__shaderPack(n)", SHADER)
        a.g.wait_until(lambda: (a.g.js("() => window.__shaderPackStatus()") or "\n").split("\n")[1].strip() == "Active", "the shader pack active", 90000)
        page.wait_for_timeout(5000)
    n = {dx: stand(qol, a, X + dx, Z) for dx in (-5, 0, 5)}
    back = stand(qol, a, X, Z - 13, 180)
    dx = {"first": -5, "middle": 0, "last": 5}[runs]
    film_at(qol, a, X + dx, Z, n[dx], V1)
    order = [t["n"] for t in tv(a)["tvs"]]
    assert set(order) == {*n.values(), back} and order.index(n[dx]) == ("first", "middle", "last").index(runs), ("the order they are drawn in", order, n)
    tag = f"many-{runs}" + ("-pack" if SHADER else "")

    def shows(what, least, most=1.05):
        share, size, inside = hole(a)
        print("TVMANY", {"runs": runs, "what": what, "share": round(share, 2), "film": size, "inside": inside}, flush=True)
        if not (least <= share <= most and inside):
            bad.append((what, round(share, 2), size, inside))
            pic(a, f"{tag}-{what}")

    def at(x, back_, yaw=None):
        a.aim(x, GROUND, Z - back_, at=(X + dx, GROUND + 1, Z), dy=0)
        if yaw is not None:
            qol.con.run(f"execute in minecraft:overworld run tp {A} {x + 0.5} {GROUND} {Z - back_ + 0.5} {yaw} 0")
        page.wait_for_timeout(400)
    at(X + dx, 4)
    wait(a, lambda: player(a).get("begun") and player(a)["tv"] == n[dx], "it plays", 20)
    page.wait_for_timeout(1000)
    shows("near", 0.85)
    pic(a, tag)
    at(X, 11)
    shows("far", 0.8)
    at(X, 6)
    shows("aslant", 0.6)
    # half of it behind a wall
    qol.scene.fill(X + dx + 1, GROUND, Z - 2, X + dx + 3, GROUND + 3, Z - 2, "stone")
    at(X + dx, 6)
    page.wait_for_timeout(800)
    shows("covered", 0.15, 0.75)
    qol.scene.fill(X + dx + 1, GROUND, Z - 2, X + dx + 3, GROUND + 3, Z - 2, "air")
    # turning on the spot: which TVs are in view changes, and the film goes out of the picture and back
    parts = 0
    for yaw in (*range(-100, 101, 20), 180, 0):
        at(X, 6, yaw)
        share, (w, h), inside = hole(a)
        if w > 60 and h > 60:
            parts += 1
        if not inside or w > 60 and h > 60 and share < 0.45:
            bad.append((f"turned {yaw}", round(share, 2), (w, h), inside))
            pic(a, f"{tag}-turned-{yaw}")
    assert parts >= 3, "the film was hardly ever in the picture"
    at(X + dx, 4)
    page.keyboard.press("Escape")
    page.wait_for_timeout(900)
    im = pic(a, f"{tag}-menu")
    seen = reds(im.crop((0, 0, im.width, im.height * 3 // 4)), MENU_DIM)    # (without the hearts)
    if seen < 100:
        bad.append(("under the menu", seen))
    leave(a)
    # another film on its neighbour: the nearer one plays, each in its own place, there and back
    near = 0 if dx else 5
    film_at(qol, a, X + near, Z, n[near], V2)
    for x, other, v in ((near, dx, V2), (dx, near, V1), (near, dx, V2)):
        out = 6 if x > other else -6                        # from beyond it: the running one has a head start of 3 blocks, so nothing flaps
        a.aim(X + x + out, GROUND, Z - 5, at=(X + x, GROUND + 1, Z), dy=0)
        wait(a, lambda: player(a).get("begun") and player(a)["tv"] == n[x] and fake(a, "fake.id") == v, "the nearer one plays", 20)
        page.wait_for_timeout(900)
        shows(f"next door {x}", 0.5)
    assert not bad, bad


# calls whose answer waits until the card has done all that is queued. WAITS counts them, and how the card's state stands at the end of each frame
ASKS = ("getParameter getIndexedParameter isEnabled getError finish readPixels getBufferSubData checkFramebufferStatus getProgramParameter getShaderParameter "
        "getProgramInfoLog getShaderInfoLog getUniformLocation getFramebufferAttachmentParameter getTexParameter getActiveUniform clientWaitSync").split()
WAITS = """(asks) => new Promise(done => { const P = WebGL2RenderingContext.prototype, gl = document.getElementById('game_frame').getContext('webgl2'), n = {frames: 0, draws: 0}, old = {}, ends = {};
  const wrap = (k, f) => { old[k] = Object.getOwnPropertyDescriptor(P, k); const o = P[k]; Object.defineProperty(P, k, {configurable: true, writable: true, enumerable: true, value: f(o)}); };
  let on = true;
  asks.forEach(k => wrap(k, o => function (...a) { if (on) { n[k] = (n[k] || 0) + 1; } return o.apply(this, a); }));
  ['drawArrays', 'drawElements', 'drawArraysInstanced', 'drawElementsInstanced'].forEach(k => wrap(k, o => function (...a) { n.draws++; return o.apply(this, a); }));
  const t0 = performance.now(), ix = gl.getExtension('OES_draw_buffers_indexed');
  const end = () => { on = false; const g = gl, masks = []; for (let i = 0; ix && i < 8; i++) { masks.push(g.getIndexedParameter(g.COLOR_WRITEMASK, i).map(Number).join('')); }
      const s = JSON.stringify([masks, [...g.getParameter(g.VIEWPORT)], g.isEnabled(g.DEPTH_TEST), g.isEnabled(g.CULL_FACE), g.isEnabled(g.SCISSOR_TEST), g.isEnabled(g.POLYGON_OFFSET_FILL),
        g.isEnabled(g.STENCIL_TEST), g.isEnabled(g.BLEND), g.getParameter(g.DEPTH_WRITEMASK), !g.getParameter(g.DRAW_FRAMEBUFFER_BINDING), !g.getParameter(g.READ_FRAMEBUFFER_BINDING)]);
      ends[s] = (ends[s] || 0) + 1; on = true; n.frames++;
      if (performance.now() - t0 < 2000) { requestAnimationFrame(end); } else { Object.keys(old).forEach(k => Object.defineProperty(P, k, old[k])); done({calls: n, ends: ends}); } };
  requestAnimationFrame(end); })"""


def waits(p):
    p.page.keyboard.press("1")
    p.g.js("() => { if (window.__alpha) { window.__alpha.off = true; } }")      # (test_opaque_canvas' watcher asks the card itself, at every draw)
    r = p.g.js(WAITS, ASKS)
    p.g.js("() => { if (window.__alpha) { window.__alpha.off = false; } }")
    n = r["calls"]
    assert n["frames"] > 10 and n["draws"] > n["frames"], f"it counts nothing: {n}"
    return {k: v for k, v in n.items() if k in ASKS}, r["ends"]


def test_nothing_waits_for_the_card(qol, room):
    """While a film shows, no frame asks the card for anything: on a busy one every answer took up to a second, and the game stood still (2026-12-30).
    And what the hole's passes change is put back: the card's state at the end of a frame is one of those it has with the TV dark.
    Every size, after the window changed, back from full screen. SMP_SHADER=<pack>: the same under a pack."""
    a, _ = room
    build(qol, a)
    if SHADER:
        a.g.js("(n) => window.__shaderPack(n)", SHADER)
        a.g.wait_until(lambda: (a.g.js("() => window.__shaderPackStatus()") or "\n").split("\n")[1].strip() == "Active", "the shader pack active", 90000)
        a.page.wait_for_timeout(5000)
    size, tag = a.page.viewport_size, "-pack" if SHADER else ""
    try:
        put_on(qol, a)
        leave(a)
        for tier, back in ((0, 5), (1, 6), (2, 7), (3, 8), (4, 13)):
            if tier:
                for k, n in (("panel", 64), ("panel", 64), ("plastic", 64)):
                    qol.con.test("state", "tv-item", A, k, n)
                for k, n in (("gold_ingot", 4), ("diamond", 4), ("netherite_ingot", 5), ("diamond_block", 8), ("nether_star", 1)):
                    qol.scene.give(A, k, n)
                assert qol.con.test("state", "tv-upgrade", A, tvs(qol)[0]["id"])["ok"], tier
                qol.scene.clear_inv(A)
            look(a, back)
            qol.scene.set(X, GROUND, Z + 1, "air")
            wait(a, lambda: frame(a) is None, "dark", 40)
            a.page.wait_for_timeout(1500)
            asked, dark = waits(a)
            print("TVWAITS", tier, "dark", asked, len(dark), flush=True)
            qol.scene.set(X, GROUND, Z + 1, "redstone_block")
            wait(a, lambda: player(a).get("begun"), "it plays", 20)
            a.page.wait_for_timeout(1500)
            asked, ends = waits(a)
            print("TVWAITS", tier, "playing", asked, len(ends), flush=True)
            assert not asked, f"size {tier}: {asked}"
            assert set(ends) <= set(dark), f"size {tier}: left behind {set(ends) - set(dark)}, with the TV dark {dark}"
            assert reds(pic(a, f"waits-{tier}{tag}")) > 200, tier
        for w, h in ((900, 700), (1600, 800), (size["width"], size["height"])):
            a.page.set_viewport_size({"width": w, "height": h})
            a.page.wait_for_timeout(2500)
            asked, _ = waits(a)
            assert not asked, f"{w} x {h}: {asked}"
            im = pic(a, f"waits-{w}{tag}")
            assert im.size == (w, h) and reds(im) > 200, (w, h)
        a.page.keyboard.press("F8")
        wait(a, lambda: tv(a)["full"], "full")
        a.page.wait_for_timeout(800)
        a.page.keyboard.press("Escape")
        wait(a, lambda: not tv(a)["full"], "Esc leaves")
        a.page.wait_for_timeout(800)
        asked, _ = waits(a)
        assert not asked and reds(pic(a, f"waits-after-full{tag}")) > 200, asked
    finally:
        a.page.set_viewport_size(size)


def writing(p, name, back, h, y0, y1):
    """Light pixels of the words on a TV of that height, seen straight on from so many blocks: between y0 and y1 of its height."""
    p.aim(X, GROUND, Z - back, at=(X, GROUND + h // 2, Z), dy=0.5 * (h % 2))
    p.page.wait_for_timeout(700)
    im = pic(p, f"{name}-{back}")
    s = im.height / 2 / math.tan(math.radians(35)) / (back + 0.3)                                # pixels a block, 70 degrees
    c = im.crop((int(im.width / 2 - 5 * s), int(im.height / 2 + (y0 - 0.5) * h * s), int(im.width / 2 + 5 * s), int(im.height / 2 + (y1 - 0.5) * h * s)))
    c.save(OUT / f"{name}-{back}-read.png")
    v = sorted(sum(q) / 3 for q in c.get_flattened_data())
    return sum(q > v[len(v) // 4] + 25 for q in v)


def test_the_words_on_a_tv_reach_as_far_as_they_are_meant_to(qol, room):
    """2026-12-29, seen in the overview of all sizes: the title under a still was gone at 28 blocks, not at 40, and left an empty black
    strip (the way in front of the TV was counted twice). The same number says how far the words of a dark TV reach: 12."""
    a, _ = room
    build(qol, a, 4)
    put_on(qol, a)
    leave(a)
    cmd(a, "tv settings")                                   # without the yes the TV keeps its card: title and "right-click to watch"
    press(a, "Videos on TVs: ON")
    wait(a, lambda: tv(a)["consent"] != 1, "videos are off")
    leave(a)
    for z in (Z - 27, Z - 52):                              # the way to walk back (the TV's own spot is clear)
        qol.scene.clear_area(X, z, r=12)
    title = {b: writing(a, "words", b, 9, 0.68, 0.92) for b in (15, 25, 31, 37, 44)}
    qol.scene.set(X, GROUND, Z + 1, "air")
    wait(a, lambda: not tvs(qol)[0]["powered"] and all(t["on"] == 0 for t in tv(a)["tvs"]), "the TV is dark")
    dark = {b: writing(a, "dark", b, 9, 0.56, 0.72) for b in (7, 11, 15)}
    print("TVWORDS", title, dark, flush=True)
    assert all(title[b] > 20 for b in (15, 25, 31, 37)) and title[44] == 0, title
    assert dark[7] > 20 and dark[11] > 20 and dark[15] == 0, dark


def behind(im):
    """The world behind a menu: the middle colour of the left edge's strip, high (sky) and low (grass); no button, TV or HUD there."""
    out = []
    for y0, y1 in ((0.28, 0.36), (0.74, 0.82)):
        px = sorted(im.crop((4, int(im.height * y0), 60, int(im.height * y1))).get_flattened_data(), key=sum)
        out.append(px[len(px) // 2])
    return out


@pytest.mark.parametrize("blur", [0, 5])
def test_a_menu_over_a_running_tv_keeps_the_world_behind_it(qol, room, blur):
    """Owner's check, 2026-12-28: the pause menu over a running TV stood on black, only the film was left. The same menus without
    a picture (the TV dark) say how the world behind them should look; SMP_SHADER=<pack>: the same under a pack."""
    a, _ = room
    a.page.evaluate("""(v) => { const k = 'mc:/options.txt', l = (localStorage.getItem(k) || 'version:5023\\n').split('\\n')
        .filter(x => x && !x.startsWith('menuBackgroundBlurriness:')); l.push('menuBackgroundBlurriness:' + v); localStorage.setItem(k, l.join('\\n') + '\\n'); }""", blur)
    a.g.in_world = False
    a.page.reload()
    a.g.wait_until(lambda: a.g.in_world, "back in the world")
    a.page.wait_for_timeout(2500)
    a.page.mouse.click(*a._pos)
    if SHADER:
        a.g.js("(n) => window.__shaderPack(n)", SHADER)
        a.g.wait_until(lambda: (a.g.js("() => window.__shaderPackStatus()") or "\n").split("\n")[1].strip() == "Active", "the shader pack active", 90000)
        a.page.wait_for_timeout(5000)

    def pause():
        a.page.keyboard.press("Escape")

    def options():
        pause()
        a.page.wait_for_timeout(700)
        press(a, "Options...")

    def chat():
        a.page.keyboard.press("t")

    def inventory():
        a.page.keyboard.press("e")

    def dialog():
        qol.con.run(f"dialog show {A} minecraft:server_links")

    def page():
        open_page(a)
    menus = {"pause": pause, "options": options, "chat": chat, "inventory": inventory, "dialog": dialog, "tv-page": page}

    def tour(name):
        got = {}
        for what, go in menus.items():
            leave(a)
            look(a)
            a.page.wait_for_timeout(500)
            n = len(a.g.screens)
            go()
            a.page.wait_for_timeout(1500)
            assert len(a.g.screens) > n, f"{what} opened"
            got[what] = behind(pic(a, f"menu-{name}-{blur}-{what}" + ("-pack" if SHADER else "")))
        leave(a)
        return got
    build(qol, a)
    put_on(qol, a)
    leave(a)
    qol.scene.set(X, GROUND, Z + 1, "air")                  # dark: no picture, no hole
    wait(a, lambda: tv(a)["player"] is None, "the TV is dark")
    without = tour("dark")
    qol.scene.set(X, GROUND, Z + 1, "redstone_block")
    look(a)
    wait(a, lambda: player(a).get("begun"), "it plays", 20)
    a.page.wait_for_timeout(1000)
    film = tour("film")
    print("TVMENU", blur, {k: (without[k], film[k]) for k in menus}, flush=True)
    assert all(sum(c) > 40 for k in menus for c in without[k]), f"the world is behind a menu without a TV: {without}"
    off = {k: (without[k], film[k]) for k in menus if any(abs(x - y) > 12 for p, q in zip(without[k], film[k]) for x, y in zip(p, q))}
    assert not off, f"the world behind these menus is gone while the film runs: {off}"


def test_the_panel_calls_our_blocks_by_their_names(qol, room):
    """Top left: "TV", not "Iron Trapdoor, needs a better tool"; and a real trapdoor keeps its own name."""
    a, _ = room
    build(qol, a)
    qol.con.test("state", "tv-lay", X + 4, GROUND, Z, X + 4, GROUND, Z)
    qol.scene.set(X + 6, GROUND, Z, "mushroom_stem[up=true,down=false,north=true,east=true,south=false,west=false]")
    qol.scene.set(X - 4, GROUND, Z, "iron_trapdoor[open=true,powered=true,facing=north]")   # (as power opens it; unpowered is what a crash leaves of a TV, and goes)
    for dx, dy, name in ((0, 1.5, "TV"), (4, 0.05, "TV Cable"), (6, 0.5, "Light Blue Plastic"), (-4, 0.5, "Iron Trapdoor")):
        a.close_any_screen()
        a.aim(X + dx, GROUND, Z - 2, at=(X + dx, GROUND, Z), dy=dy)
        wait(a, lambda: hud(a)["lookat"]["title"] == name, f"{name}: {hud(a)['lookat']}", 5)
        if dx >= 0:
            assert not any("tool" in l for l in hud(a)["lookat"]["lines"]), hud(a)["lookat"]
        if dx == 0:
            pic(a, "named")


def test_no_power_goes_dark_and_comes_back_at_the_right_place(qol, room):
    a, _ = room
    build(qol, a)
    put_on(qol, a)
    leave(a)
    look(a)
    wait(a, lambda: player(a).get("begun"), "it plays", 20)
    qol.scene.set(X, GROUND, Z + 1, "air")
    wait(a, lambda: frame(a) is None and all(t["on"] == 0 for t in tv(a)["tvs"]), "dark")
    pic(a, "no-power")
    qol.scene.set(X, GROUND, Z + 1, "redstone_block")
    wait(a, lambda: player(a).get("begun"), "it is back", 15)


# ------------------------------------------------------------------ sound

def test_sound_fades_with_distance_and_stops_at_walls_and_doors(qol, room):
    a, _ = room
    build(qol, a)
    put_on(qol, a)
    leave(a)
    look(a, 3)
    wait(a, lambda: player(a).get("begun"), "it plays", 20)

    def loud(back):
        look(a, back)
        a.page.wait_for_timeout(2500)
        return 0 if fake(a, "fake.muted") else fake(a, "fake.volume")
    close, mid, far = loud(3), loud(9), loud(16)
    assert close > mid > far > 0, (close, mid, far)
    qol.scene.fill(X - 6, GROUND, Z - 6, X + 6, GROUND + 5, Z - 6, "stone")
    wall = loud(9)
    qol.scene.fill(X, GROUND, Z - 6, X, GROUND + 1, Z - 6, "air")
    qol.con.run(f"setblock {X} {GROUND} {Z - 6} oak_door[half=lower,facing=north,open=false]")
    qol.con.run(f"setblock {X} {GROUND + 1} {Z - 6} oak_door[half=upper,facing=north,open=false]")
    shut = loud(9)
    qol.con.run(f"setblock {X} {GROUND} {Z - 6} oak_door[half=lower,facing=north,open=true]")
    qol.con.run(f"setblock {X} {GROUND + 1} {Z - 6} oak_door[half=upper,facing=north,open=true]")
    ajar = loud(9)
    print("TVSOUND", dict(close=close, mid=mid, far=far, wall=wall, shut=shut, ajar=ajar), flush=True)
    assert wall < mid * 0.2 and shut < mid * 0.2 and ajar > shut
    # out of range: gone, and back at the running moment
    a.aim(X, GROUND, Z - 60, at=(X, GROUND + 1, Z))
    wait(a, lambda: frame(a) is None, "out of earshot")


# ------------------------------------------------------------------ the whole screen

def test_full_screen_and_what_ends_it(qol, room):
    a, b = room
    build(qol, a)
    put_on(qol, a)
    leave(a)
    look(a)
    wait(a, lambda: player(a).get("begun"), "it plays", 20)
    before, t0 = fake(a), time.time()
    a.page.keyboard.press("F8")
    wait(a, lambda: tv(a)["full"], "full")
    a.page.wait_for_timeout(800)
    im = pic(a, "full")
    assert reds(im) > im.width * im.height / 16 * 0.4, "the picture is nearly the whole window"
    assert abs(fake(a) - before - (time.time() - t0)) < 0.6, "the same player, no new start"
    # a click on the picture may go to YouTube, the keyboard never stays there
    a.page.mouse.click(a._pos[0], a._pos[1] / 2)
    a.page.wait_for_timeout(300)
    assert a.g.js("() => document.hasFocus() && document.activeElement.tagName") != "IFRAME"
    a.page.keyboard.press("t")
    a.page.wait_for_timeout(700)
    a.page.keyboard.type("nice film")
    pic(a, "full-chat")
    mark = qol.con.mark
    a.page.keyboard.press("Enter")
    wait(a, lambda: any("nice film" in l for l in qol.con.proc.lines[mark:]), "said")
    a.page.wait_for_timeout(500)
    assert tv(a)["full"] and a.g.screens[-1] == "SmpTvFull", "back to the picture"
    a.page.keyboard.press("Escape")
    wait(a, lambda: not tv(a)["full"], "Esc leaves")
    assert reds(pic(a, "full-left")) > 200, "it plays on on the TV"
    a.page.keyboard.press("F8")
    wait(a, lambda: tv(a)["full"], "full again")
    qol.con.run(f"effect clear {A}")
    qol.con.run(f"damage {A} 2 minecraft:generic")
    wait(a, lambda: not tv(a)["full"], "a hit ends it")


def test_a_browser_that_wants_a_tap_first(qol, room):
    """Autoplay with sound refused: it starts silent, and sound comes with the player's next press."""
    a, _ = room
    build(qol, a)
    a.page.unroute(HOST + "/**")
    a.page.route(HOST + "/**", lambda r: r.fulfill(status=200, content_type="text/html", body=FAKE.replace("blocked: false", "blocked: true")))
    try:
        put_on(qol, a)
        leave(a)
        look(a)
        a.page.wait_for_timeout(1500)
        qol.scene.set(X, GROUND, Z + 1, "air")              # a new player: the click in look() counts as a press and may have brought the sound
        wait(a, lambda: tv(a)["player"] is None, "the TV is dark")
        qol.scene.set(X, GROUND, Z + 1, "redstone_block")
        wait(a, lambda: player(a).get("begun"), "it plays without sound", 20)
        assert fake(a, "fake.muted")
        frame(a).evaluate("() => { fake.blocked = false; }")
        open_page(a)
        press(a, "-15 s")
        wait(a, lambda: not fake(a, "fake.muted"), "now it sounds")
    finally:
        stand_in(a.page)


def test_one_click_anywhere_brings_the_sound(qol, room):
    """The browser refused sound: the film runs without it, and the next click in the game, wherever, turns it on."""
    a, _ = room
    build(qol, a)
    a.page.unroute(HOST + "/**")
    a.page.route(HOST + "/**", lambda r: r.fulfill(status=200, content_type="text/html", body=FAKE.replace("blocked: false", "blocked: true")))
    try:
        put_on(qol, a)
        leave(a)
        look(a)
        a.page.wait_for_timeout(1500)
        qol.scene.set(X, GROUND, Z + 1, "air")              # a new player, and nobody presses anything meanwhile
        wait(a, lambda: tv(a)["player"] is None, "the TV is dark")
        qol.scene.set(X, GROUND, Z + 1, "redstone_block")
        t = time.time()
        wait(a, lambda: player(a).get("begun"), "it plays without sound", 20)
        assert time.time() - t < 6 and fake(a, "fake.muted"), "soon, and silent"
        frame(a).evaluate("() => { fake.blocked = false; }")
        a.aim(X, GROUND, Z - 5, at=(X + 6, GROUND + 3, Z - 5), dy=0.2)      # (not at the TV)
        a.page.mouse.click(*a._pos)
        wait(a, lambda: not fake(a, "fake.muted") and fake(a, "fake.volume") > 0, "now it sounds", 3)
    finally:
        stand_in(a.page)


def test_a_film_that_comes_late_is_not_the_browsers_fault(qol, room):
    """Owner's second check, 2026-12-29: after a reload YouTube took its time, and the TV sent them clicking around in full screen and muted
    the film. Now it says that YouTube is slow, touches nothing, and the film starts by itself, with sound."""
    a, _ = room
    video = "held11aaaaa"
    titled(qol, video)
    build(qol, a)
    put_on(qol, a, video)
    leave(a)
    look(a)
    whys, end = [], time.time() + 25
    while not player(a).get("begun"):
        assert time.time() < end, (whys, tv(a))
        w = (tv(a)["why"], player(a).get("needsTap"))
        if w not in whys:
            whys.append(w)
            pic(a, f"late-{len(whys)}")
        a.page.wait_for_timeout(150)
    a.page.wait_for_timeout(1000)
    said = [x[0] for x in fake(a, "fake.said")]
    print("TVLATE", whys, said, flush=True)
    assert not any(t or "tap" in w or "browser" in w or "blocking" in w for w, t in whys), f"nobody is sent clicking: {whys}"
    assert any("slow" in w for w, _ in whys), f"it says what is going on: {whys}"
    assert "mute" not in said and not fake(a, "fake.muted") and fake(a, "fake.volume") > 0, f"with its sound: {said}"
    assert said.count("playVideo") <= 1, f"it isn't nagged: {said}"
    assert tv(a)["why"] == "" and tv(a)["tries"] == 0 and abs(player(a)["apart"]) < 1.5, tv(a)


def test_a_film_that_never_comes_is_tried_again_a_few_times_only(qol, room):
    """No film and no error either: one new player after 45 s, not one after the other."""
    a, _ = room
    a.page.unroute(HOST + "/**")
    asked = stand_in(a.page)
    video = "held99aaaaa"
    titled(qol, video)
    build(qol, a)
    put_on(qol, a, video)
    leave(a)
    look(a)
    a.page.wait_for_timeout(30000)
    assert len(embeds(asked, video)) == 1 and "slow" in tv(a)["why"], (tv(a), asked)
    wait(a, lambda: len(embeds(asked, video)) == 2, "a second player", 25)
    a.page.wait_for_timeout(15000)
    assert len(embeds(asked, video)) == 2 and "slow" in tv(a)["why"], (tv(a), asked)


def test_after_a_reload_without_a_click_the_tv_says_click_to_watch(qol, room):
    """The browser's own rule: nothing sounds before the first click. Playwright's evaluate counts as a click, so after the
    reload this test only reads through the debugger, which doesn't."""
    a, b = room
    build(qol, a)
    put_on(qol, a)
    leave(a)
    qol.scene.set(X, GROUND, Z + 1, "air")                  # dark until B is back: the page before the reload must not ask for a player
    wait(a, lambda: not tvs(qol)[0]["powered"], "dark")
    qol.con.run(f"execute in minecraft:overworld run tp {B} {X + 2.5} {GROUND} {Z - 3} 31 9")
    page = b.page
    page.unroute(HOST + "/**")
    asked = stand_in(page)
    cdp = page.context.new_cdp_session(page)

    def quiet(js):
        return cdp.send("Runtime.evaluate", {"expression": js, "returnByValue": True, "userGesture": False})["result"].get("value")

    def state():
        return json.loads(quiet("window.__smpHud || '{}'")).get("tv", {})
    page.wait_for_timeout(1000)
    page.add_init_script("""window.__acts = []; ['pointerdown', 'pointerup', 'mousedown', 'keydown', 'touchend'].forEach(k =>
        window.addEventListener(k, e => window.__acts.push([k, e.isTrusted, e.key || e.button]), true));""")
    page.reload()
    assert not [u for u, _ in asked if "/embed/" in u], "the page before didn't ask"
    end = time.time() + 90
    while not state().get("tvs"):
        assert time.time() < end, f"B is back in front of the TV: {state()}"
        page.wait_for_timeout(500)
    qol.scene.set(X, GROUND, Z + 1, "redstone_block")
    while not any(t["entry"] and t["on"] == 1 for t in state().get("tvs", [])):
        assert time.time() < end, f"B is back in front of the TV: {state()}"
        page.wait_for_timeout(500)
    page.wait_for_timeout(5000)
    # (the picture through the debugger too: Playwright's own screenshot runs scripts that count as a click)
    (OUT / "reload-no-click.png").write_bytes(base64.b64decode(cdp.send("Page.captureScreenshot", {"format": "png"})["data"]))
    page.wait_for_timeout(1000)
    acts = quiet("JSON.stringify([navigator.userActivation.hasBeenActive, window.__acts])")
    assert json.loads(acts) == [False, []], f"nothing was clicked, or this proves nothing: {acts}"
    assert state()["clicked"] is False and state()["player"] is None
    assert json.loads(quiet("window.__smpHud"))["lookat"]["title"] == "TV", "it looked at the blocks before it was told what they are"
    assert not [u for u, _ in asked if "/embed/" in u], "no player that would only be black or silent"
    page.mouse.click(*b._pos)
    end = time.time() + 20
    while not (state().get("player") or {}).get("begun"):
        assert time.time() < end, state()
        page.wait_for_timeout(300)
    page.wait_for_timeout(1500)
    assert not fake(b, "fake.muted") and fake(b, "fake.refused") == 0, "one click, and it plays with sound"
    pic(b, "reload-clicked")


def test_youtube_refuses_us_and_the_game_doesnt_notice(qol, room):
    """Blocked for our site, down, or an ad blocker: the TV says so, the game runs on, and the page still works."""
    a, _ = room
    build(qol, a)
    look(a)
    before = frames(a)
    a.page.unroute(HOST + "/**")
    a.page.route(HOST + "/**", lambda r: r.abort())
    try:
        put_on(qol, a)
        leave(a)
        look(a)
        wait(a, lambda: "YouTube" in tv(a)["why"], "it says so", 25)
        px = pic(a, "refused").load()                       # (the still's lower third is dark, so the reason can be read)
        gold = sum(px[x, y][0] > 100 and px[x, y][2] < 60 and px[x, y][0] - px[x, y][1] < 45 and px[x, y][1] > 70 for x in range(520, 630, 2) for y in range(405, 445, 2))
        assert gold < 60, f"the still lies over the line that says why ({gold} of 1100)"
        after = [frames(a) for _ in range(3)]
        print("TVREFUSED frames in 2 s", before, after, flush=True)
        assert min(after) > 0.8 * before > 32, f"the game runs on: {before} {after}"
        open_page(a)
        wait(a, lambda: widget(a, "Skip"), "its page works")
    finally:
        a.page.unroute(HOST + "/**")
        stand_in(a.page)


def embeds(asked, video):
    return [u for u, _ in asked if f"/embed/{video}" in u]


def titled(qol, *videos):
    for v in videos:
        qol.con.test("state", "tv-title", v, "200 Moody Film")


@pytest.mark.parametrize("what", ["005", "non", "999"])
def test_an_error_isnt_the_end_the_player_is_built_again(qol, room, what):
    """Owner's check, 2026-12-28: after a reload one error (5, or one without a number) left "this browser can't play this video" on
    the TV for good. Now a new player is tried by itself; the number YouTube gave is in the console."""
    a, _ = room
    a.page.unroute(HOST + "/**")
    asked = stand_in(a.page)
    video = f"fl2{what}aaaaa"
    titled(qol, video)
    build(qol, a)
    mark = len(a.g.console)
    put_on(qol, a, video)
    leave(a)
    look(a)
    wait(a, lambda: "again" in tv(a)["why"], "it says that it tries again", 15)
    assert "browser" not in tv(a)["why"], tv(a)["why"]
    wait(a, lambda: player(a).get("begun") and not tv(a)["why"], "the third player plays", 30)
    assert len(embeds(asked, video)) == 3, asked
    a.page.wait_for_timeout(1500)
    assert abs(player(a)["apart"]) < 1.5, "at everybody's moment"
    said = [c for c in a.g.console[mark:] if "YouTube error" in c]
    assert len(said) == 2 and all(f"YouTube error {'null' if what == 'non' else int(what)} for {video}" in c for c in said), said
    assert tvs(qol)[0]["play"].get("video") == video, "the film stayed on for everybody"


def test_a_player_that_never_starts_says_so_and_a_click_tries_again(qol, room):
    """YouTube keeps refusing (a private window it doesn't trust, for one): it stops asking after a few tries, doesn't blame the browser,
    leaves the film to the others, and the TV's page has "Try again" and the way to the video on YouTube itself."""
    a, _ = room
    a.page.unroute(HOST + "/**")
    asked = stand_in(a.page)
    video = "fl9005aaaaa"
    titled(qol, video)
    build(qol, a)
    put_on(qol, a, video)
    leave(a)
    look(a)
    at, seen = [], 0
    end = time.time() + 75
    while time.time() < end and not tv(a).get("gaveUp"):
        if len(embeds(asked, video)) > seen:
            seen = len(embeds(asked, video))
            at.append(time.time())
        a.page.wait_for_timeout(200)
    assert tv(a)["gaveUp"], tv(a)
    gaps = [y - x for x, y in zip(at, at[1:])]
    assert len(at) == 5 and all(y > x for x, y in zip(gaps, gaps[1:])), f"four more tries, each after a longer pause: {gaps}"
    assert "YouTube" in tv(a)["why"] and "try again" in tv(a)["why"] and "browser" not in tv(a)["why"], tv(a)["why"]
    pic(a, "gave-up")
    a.page.wait_for_timeout(6000)
    assert len(embeds(asked, video)) == 5, "it stopped asking"
    assert tvs(qol)[0]["play"].get("video") == video, "one player's trouble doesn't take the film from the others"
    open_page(a)
    tabs, opened = [], lambda t: tabs.append(t)
    a.page.context.route(LINK.split("/watch")[0] + "/**", lambda r: r.fulfill(status=200, content_type="text/html", body="youtube"))
    a.page.context.on("page", opened)
    wait(a, lambda: widget(a, "Try again") and widget(a, "On YouTube"), "both ways out")
    pic(a, "gave-up-page")
    press(a, "On YouTube")
    wait(a, lambda: tabs and tabs[0].url.startswith("http"), "a new tab", 10)
    a.page.context.remove_listener("page", opened)
    went = [t.url for t in tabs]
    for t in tabs:
        t.close()
    a.page.bring_to_front()
    assert len(went) == 1 and went[0].startswith(LINK + video), went
    press(a, "Try again")
    wait(a, lambda: len(embeds(asked, video)) == 6, "a click asks again", 5)


# ------------------------------------------------------------------ a film that is lost in the middle
def running(qol, a, video=V1):
    """A's TV with a fresh stand-in, playing `video`, in view. Returns what the page asked YouTube for."""
    a.page.unroute(HOST + "/**")
    asked = stand_in(a.page)
    titled(qol, video)
    build(qol, a)
    put_on(qol, a, video)
    leave(a)
    look(a)
    wait(a, lambda: player(a).get("begun"), "it plays", 20)
    return asked


def iframes(p):
    return p.page.evaluate("() => document.querySelectorAll('iframe').length")


def test_a_film_lost_in_the_middle_comes_back(qol, room):
    """2026-12-31, real YouTube: a film that ran fell back to "not started" without an error, and the TV stayed black until F5."""
    a, _ = room
    asked = running(qol, a)
    look(a, 7)                                              # (not at full volume, so that it could differ)
    a.page.wait_for_timeout(3000)
    before = (fake(a, "fake.volume"), fake(a, "fake.muted"))
    fake(a, "fake.die()")
    t0, most = time.time(), 0
    wait(a, lambda: "isn't running" in tv(a)["why"], "it says so after a few seconds", 14)
    said = time.time() - t0
    wait(a, lambda: "isn't running" in json.dumps(hud(a).get("overlay"), ensure_ascii=False), "above the hotbar", 4)
    assert 7 < said and reds(pic(a, "lost-says")) > 100 and len(embeds(asked, V1)) == 1, f"nothing lies over the picture (it may be an ad): {said}"
    while len(embeds(asked, V1)) < 2:
        assert time.time() - t0 < 70, f"no new player: {tv(a)}"
        most = max(most, iframes(a))
        a.page.keyboard.press("1")
        a.page.wait_for_timeout(200)
    took = round(time.time() - t0, 1)
    wait(a, lambda: player(a).get("begun") and player(a).get("state") == 1, "the new one plays", 15)
    a.page.wait_for_timeout(4000)
    off = fake(a) - tvs(qol)[0]["play"]["position"] / 1000
    print("TVLOST", took, "s, off", round(off, 2), "volume", before, (fake(a, "fake.volume"), fake(a, "fake.muted")), flush=True)
    assert 40 < took and abs(off) < 0.5, f"at the server's moment: {off}, after {took} s"
    assert (fake(a, "fake.volume"), fake(a, "fake.muted")) == before and 0 < before[0] < 100, before
    assert max(most, iframes(a)) == 1, "never two players"
    assert len(embeds(asked, V1)) == 2 and tv(a)["why"] == "", tv(a)


def overlay(p):
    return json.dumps(hud(p).get("overlay"), ensure_ascii=False)


def test_a_film_that_loads_for_long_says_so(qol, room):
    """2026-12-31, real YouTube with its film servers gone: "loading" once and then nothing. The TV stood there without a word."""
    a, _ = room
    asked = running(qol, a)
    fake(a, "fake.hang(4)")                                 # an ordinary jump, or a slow moment: no word
    t0 = time.time()
    while time.time() - t0 < 6:
        assert not tv(a)["why"] and "loading" not in overlay(a), tv(a)
        a.page.wait_for_timeout(200)
    fake(a, "fake.hang(22)")
    t0 = time.time()
    wait(a, lambda: tv(a)["why"] == "YouTube is loading ...", "it says so", 12)
    said = time.time() - t0
    wait(a, lambda: "YouTube is loading" in overlay(a), "above the hotbar", 3)
    assert 7 < said < 10 and reds(pic(a, "loading-says")) > 100, f"nothing lies over the picture: {said}"
    a.page.keyboard.press("F8")
    wait(a, lambda: tv(a)["full"], "full screen")
    pic(a, "loading-full")
    a.page.keyboard.press("Escape")
    wait(a, lambda: not tv(a)["full"], "out of it")
    wait(a, lambda: "YouTube is loading" in overlay(a), "it still says so", 4)
    wait(a, lambda: player(a).get("state") == 1, "it runs", 20)
    a.page.wait_for_timeout(500)
    assert not tv(a)["why"], tv(a)
    assert "loading" not in overlay(a), "gone at once, not three seconds later"
    assert len(embeds(asked, V1)) == 1 and not tv(a)["errors"], "nothing was asked again"


def test_an_error_in_a_running_film(qol, room):
    """2026-12-31, real YouTube: servers gone and back, then error 5 in the middle. This player gets a new one with a word, the others keep the film."""
    a, b = room
    asked = running(qol, a)
    look(b, 5, 2)
    wait(b, lambda: player(b).get("begun"), "B watches", 20)
    n = tvs(qol)[0]["play"]["entry"]
    fake(a, "fake.err(5)")
    wait(a, lambda: "trying again" in tv(a)["why"], "it says that it tries again", 3)
    wait(a, lambda: "trying again" in tv(a)["card"], "on the TV itself", 2)
    pic(a, "error-in-the-middle")
    wait(a, lambda: len(embeds(asked, V1)) == 2 and player(a).get("begun") and not tv(a)["why"], "a new player runs", 15)
    a.page.wait_for_timeout(4000)
    off = fake(a) - tvs(qol)[0]["play"]["position"] / 1000
    print("TVERR5 off", round(off, 2), flush=True)
    assert abs(off) < 0.5, "at everybody's moment"
    play = tvs(qol)[0]["play"]
    assert play["entry"] == n and play["video"] == V1, "nobody lost the film"
    assert player(b)["state"] == 1 and len(embeds(asked, V1)) == 2 and not tv(b)["errors"], tv(b)


def test_try_again_on_a_lost_film(qol, room):
    """The first press builds the new player at once, the next ones wait longer and longer, and then it gives up: nobody presses past ad after ad."""
    a, _ = room
    video = "die03aaaaaa"
    asked = running(qol, a, video)
    press_at, built_at = [], []

    def pressed_one(full=False):
        n = len(embeds(asked, video))
        if full:
            leave(a)
            look(a)
            a.page.wait_for_timeout(500)
            a.page.keyboard.press("F8")
            wait(a, lambda: tv(a)["full"], "full screen")
        wait(a, lambda: widget(a, "Try again"), "the button", 20)
        pic(a, f"lost-{'full' if full else 'page'}")
        a.page.wait_for_timeout(700)                        # (on the page a press in the first half second after the button came does nothing)
        press_at.append(time.time())
        press(a, "Try again")
        if len(press_at) <= 4:
            wait(a, lambda: len(embeds(asked, video)) == n + 1, "a new player", 40)
            built_at.append(time.time())
            wait(a, lambda: player(a).get("begun"), "it plays", 10)
    wait(a, lambda: tv(a)["lost"] > 0, "it dies", 10)
    pressed_one(full=True)
    a.page.keyboard.press("Escape")
    wait(a, lambda: not tv(a)["full"], "out of the full screen")
    open_page(a)
    for _ in range(4):
        pressed_one()
    took = [round(y - x, 1) for x, y in zip(press_at, built_at)]
    print("TVAGAIN", took, flush=True)
    assert took[0] < 1.5 and 4.5 < took[1] < 8 and 11.5 < took[2] < 15 and 29.5 < took[3] < 34, took
    wait(a, lambda: tv(a)["gaveUp"], "it gave up", 5)
    a.page.wait_for_timeout(4000)
    assert len(embeds(asked, video)) == 5, "and asks for nothing more by itself"
    # one more press after that: one player, and its next loss is the last again
    wait(a, lambda: widget(a, "Try again"), "still the way out", 5)
    press(a, "Try again")
    wait(a, lambda: len(embeds(asked, video)) == 6, "one more", 5)
    seen = []                                               # (what the page tells the test is up to a few ticks old)
    wait(a, lambda: seen.append((tv(a)["gaveUp"], tv(a)["tries"])) or not seen[-1][0], "the new player is known", 3)
    print("TVONEMORE", seen, flush=True)
    assert tv(a)["tries"] == 3, tv(a)


@pytest.mark.parametrize("what", ["loads", "ad", "paused", "ended", "click", "live"])
def test_a_film_that_isnt_lost_keeps_its_player(qol, room, what):
    """55 s of everything that can look like it: still the same player."""
    a, _ = room
    asked = running(qol, a)
    if what == "loads":
        fake(a, "fake.hang(50)")
    elif what == "ad":                                      # (whether an ad says "not started" is not known: 40 s of it must be fine)
        fake(a, "fake.ad(40)")
    elif what == "paused":
        open_page(a)
        press(a, "Pause")
        wait(a, lambda: fake(a, "fake.state") == 2, "it stands")
        leave(a)
        look(a)
        fake(a, "fake.die()")                               # stopped by its owner: "not started" is nobody's trouble now
    elif what == "ended":
        fake(a, "fake.over()")
    elif what == "click":
        fake(a, "(fake.blocked = true, fake.no())")
    elif what == "live":
        fake(a, "fake.live()")
    t0 = time.time()
    while time.time() - t0 < 55:
        a.page.keyboard.press("1")
        a.page.wait_for_timeout(500)
        assert len(embeds(asked, V1)) == 1 and not tv(a)["errors"], (what, round(time.time() - t0), tv(a))
    assert iframes(a) == 1


def test_a_film_that_is_lost_again_and_again_gives_up(qol, room):
    """Every player dies 21 s after its start (long enough to count as "runs well" before): four more, each later than the one before, then "Try again".
    Three such TVs side by side: still one player at a time, and the other two don't add tries."""
    a, _ = room
    video = "die21aaaaaa"
    running(qol, a, video)
    others = ["die21bbbbbb", "die21cccccc"]
    titled(qol, *others)
    for x, v in zip((X - 5, X + 5), others):
        film_at(qol, a, x, Z, stand(qol, a, x, Z), v)
    asked = stand_in(a.page)                                # (lies over the one before; counts from here)
    look(a, 3)
    # (it may have played on since the start: all three dark and the middle one on first, so that its first player counts too and none beside it takes over)
    for x in (X - 5, X, X + 5):
        qol.scene.set(x, GROUND, Z + 1, "air")
    wait(a, lambda: not player(a).get("video"), "all are dark")
    qol.scene.set(X, GROUND, Z + 1, "redstone_block")
    wait(a, lambda: player(a).get("video") == video and embeds(asked, video), "the middle one plays", 15)
    for x in (X - 5, X + 5):
        qol.scene.set(x, GROUND, Z + 1, "redstone_block")
    wait(a, lambda: all(t["powered"] for t in tvs(qol)) and len(tvs(qol)) == 3, "all three have power")
    beside = len([u for u, _ in asked if "/embed/" in u and video not in u])
    t0, at, most = time.time(), [], 0
    while not tv(a).get("gaveUp"):
        assert time.time() - t0 < 480, f"it goes on for ever: {at} {tv(a)}"
        if len(embeds(asked, video)) > len(at):
            at.append(round(time.time() - t0, 1))
        most = max(most, iframes(a))
        a.page.keyboard.press("1")
        a.page.wait_for_timeout(250)
    print("TVLOST again", at, flush=True)
    assert len(embeds(asked, video)) == 5 and most == 1, (at, most)
    assert "YouTube" in tv(a)["why"] and "try again" in tv(a)["why"], tv(a)["why"]
    a.page.wait_for_timeout(8000)
    assert len(embeds(asked, video)) == 5, "it stopped asking"
    assert len([u for u, _ in asked if "/embed/" in u and video not in u]) == beside, "and the two beside it asked for nothing"
    assert video in [t["play"].get("video") for t in tvs(qol)], "one player's trouble doesn't take the film from the others"


def test_a_jump_back_while_nobody_looks(qol, room):
    """Nobody looks for 30 s: the player pauses. Somebody jumps back meanwhile; the next look shows everybody's moment."""
    a, b = room
    asked = running(qol, a)
    look(b, 3, 2)
    open_page(b)
    a.aim(X, GROUND, Z - 5, at=(X, GROUND + 1, Z - 12), dy=0.2)
    t0 = time.time()
    while fake(a, "fake.state") != 2:
        assert time.time() - t0 < 36, "it pauses"
        a.page.keyboard.press("1")
        a.page.wait_for_timeout(300)
    was = fake(a)
    press(b, "-15 s")
    a.page.wait_for_timeout(1500)
    assert fake(a, "fake.state") == 2 and was > 30, "nobody looks yet"
    qol.con.run(f"tp {A} {X + .5} {GROUND} {Z - 4.5} 0 4.8")
    t0, back = time.time(), None
    while time.time() - t0 < 8:
        off = fake(a) - tvs(qol)[0]["play"]["position"] / 1000
        back = (back or round(time.time() - t0, 1)) if fake(a, "fake.state") == 1 and abs(off) < 0.5 else None
        a.page.wait_for_timeout(100)
    print("TVBACK", back, "s, off", round(off, 2), flush=True)
    assert back is not None and back < 4 and len(embeds(asked, V1)) == 1, (back, off)


# ------------------------------------------------------------------ phone

def test_on_a_phone(qol, room):
    a, _ = room
    build(qol, a)
    put_on(qol, a)
    leave(a)
    qol.forget(B)
    ctx, g, p, f = phone(qol, B, (844, 390))
    try:
        stand_in(p.page)
        says_yes(p)
        p.con.run(f"tp {B} {X + 0.5} {GROUND} {Z - 4.5} 0 -5")
        wait(p, lambda: tv(p).get("tvs"), "the phone knows the TV", 15)
        wait(p, lambda: player(p).get("begun"), "it plays on the phone", 30)
        assert reds(pic(p, "phone")) > 60
        cmd(p, "tv full")
        wait(p, lambda: tv(p)["full"], "full")
        p.page.wait_for_timeout(600)
        pic(p, "phone-full")
    finally:
        ctx.close()


def told_to_paste(qol, name):
    """The server's one-time hint when a TV gets power, as this player's own device gets it (which one: the page reports it by itself)."""
    qol.scene.set(X, GROUND, Z + 1, "air")
    wait_for(lambda: not tvs(qol)[0]["powered"], "dark")
    time.sleep(12)                                          # (the report's spacing and its way back with the voice positions)
    qol.con.test("hints", name)
    mark = qol.con.mark
    qol.scene.set(X, GROUND, Z + 1, "redstone_block")
    return wait_for(lambda: [m for m in qol.con.logs("SMPMSG", mark) if m.get("to") == name and m["key"].startswith("hint-tv-paste")], "the hint", 15)


def wait_for(cond, what, timeout=10.0):
    end = time.time() + timeout
    while not (v := cond()):
        assert time.time() < end, what
        time.sleep(0.2)
    return v


@pytest.mark.parametrize("taps", [False, True], ids=["as-it-comes", "screen-taps-on"])
def test_a_phone_is_told_what_works_on_it(qol, room, taps):
    """2026-12-31: the TV said "tap" on phones, where a tap on the picture only looks around unless "Screen taps" is on.
    Every line that names an action is read here, and then exactly that is done with a finger."""
    a, _ = room
    build(qol, a)
    qol.con.run(f"execute in minecraft:overworld run tp {A} {X + 300} {GROUND} {Z}")
    qol.forget(B)
    ctx, g, p, f = phone(qol, B, (844, 390))
    word, on = ("tap", "tap the TV") if taps else ("press Use", "press Use on the TV")

    def picture():
        f.tap(422, 170)                                     # the middle of the view: the TV

    def stand_there():
        qol.con.run(f"tp {B} {X + 0.5} {GROUND} {Z - 2.5} 0 10")
        p.page.wait_for_timeout(700)

    def does(what, there):
        """The other way does nothing with the phone as it comes; the named one does it."""
        stand_there()
        if taps:
            picture()
        else:
            n = len(g.screens)
            picture()
            p.page.wait_for_timeout(1200)
            assert len(g.screens) == n, f"{what}: a tap on the picture did something: {g.screens[n:]}"
            f.tap(*center(g, ".st-use"))
        wait(p, there, what)
        pic(p, f"phone-{'taps' if taps else 'use'}-{what.replace(' ', '-')}")

    def finger(label):
        w = wait(p, lambda: widget(p, label), label)
        f.tap(*p.gui_xy(w["x"] + w["w"] / 2, w["y"] + w["h"] / 2))

    def overlay():
        return json.dumps(hud(p).get("overlay"), ensure_ascii=False)
    try:
        asked = stand_in(p.page)
        if taps:
            set_screen_taps(g, f, True)
        # 0. the server's own hint when the TV gets power
        stand_there()
        f.tap(*center(g, ".st-use"))
        leave(p)
        got = told_to_paste(qol, B)
        assert [m["key"] for m in got] == ["hint-tv-paste-touch"] and "press Use on the TV" in got[0]["plain"], got
        # 1. the empty TV: the line on it
        stand_there()
        wait(p, lambda: f"{word} · paste a YouTube link" in tv(p).get("card", ""), "the empty TV names it", 15)
        does("the empty TV's page", lambda: widget(p, "YouTube link") or widget(p, "Yes, play them"))
        leave(p)
        # 2. somebody put a film on, this phone wasn't asked yet: above the hotbar and on the TV
        qol.con.run(f"tp {B} {X + 4.5} {GROUND} {Z - 2.5} 60 10")   # (out of A's way: the click would land on this player)
        put_on(qol, a)
        leave(a)
        qol.con.run(f"execute in minecraft:overworld run tp {A} {X + 300} {GROUND} {Z}")
        wait(p, lambda: f"a video is on here · {on} to watch" in overlay(), "above the hotbar", 10)
        stand_there()
        wait(p, lambda: f"{word} to watch" in tv(p)["card"], "the TV with a film names it", 15)
        does("the question", lambda: widget(p, "Yes, play them"))
        finger("Yes, play them")
        leave(p)
        stand_there()
        wait(p, lambda: player(p).get("begun"), "it plays", 20)
        # 3. the film is lost: the line above the hotbar, then the page's button
        fake(p, "fake.die()")
        wait(p, lambda: f"{word}: try again" in overlay(), "the lost film names it", 16)
        n = len(embeds(asked, V1))
        does("the button", lambda: widget(p, "Try again"))
        finger("Try again")
        wait(p, lambda: len(embeds(asked, V1)) == n + 1 and player(p).get("begun"), "a new player", 15)
        leave(p)
        # 4. a browser that starts a film only by a tap on the player itself (iOS)
        p.page.unroute(HOST + "/**")
        p.page.route(HOST + "/**", lambda r: r.fulfill(status=200, content_type="text/html", body=FAKE.replace("needs: false", "needs: true")))
        qol.scene.set(X, GROUND, Z + 1, "air")
        wait(p, lambda: tv(p)["player"] is None, "dark")
        qol.scene.set(X, GROUND, Z + 1, "redstone_block")
        stand_there()
        wait(p, lambda: "open the TV, Full screen, tap the picture" in tv(p)["why"], "it says how", 40)
        does("the TV opens", lambda: widget(p, "Full screen"))
        finger("Full screen")
        wait(p, lambda: tv(p)["full"], "full screen")
        p.page.wait_for_timeout(700)
        picture()
        wait(p, lambda: player(p).get("begun"), "a tap on the picture starts it", 10)
        # 5. the page loaded anew, nothing touched yet: here any tap is enough, and the TV says "tap" (read through the debugger: evaluate counts as a tap)
        page = p.page
        page.unroute(HOST + "/**")
        stand_in(page)
        cdp = page.context.new_cdp_session(page)

        def quiet(js):
            return cdp.send("Runtime.evaluate", {"expression": js, "returnByValue": True, "userGesture": False})["result"].get("value")

        def there():
            return json.loads(quiet("window.__smpHud || '{}'") or "{}").get("tv", {})
        page.reload()
        end = time.time() + 90
        while "tap to watch" not in there().get("card", ""):
            assert time.time() < end, f"it says tap: {there()}"
            page.wait_for_timeout(500)
        assert quiet("navigator.userActivation.hasBeenActive") is False and there()["player"] is None, "nothing was touched, or this proves nothing"
        picture()
        end = time.time() + 20
        while not (there().get("player") or {}).get("begun"):
            assert time.time() < end, f"one tap anywhere starts it: {there()}"
            page.wait_for_timeout(300)
    finally:
        ctx.close()


# what an ad brings along: a button of its own, and links as YouTube's player has them (its title: a new tab; the worst case: one meant for the whole tab)
AD = """<style>#ad,#new,#top{position:absolute;z-index:9;top:42%;width:22%;height:16%;background:#ee3;font:4vh sans-serif}#ad{left:39%}#new{left:5%}#top{left:73%}</style>
<button id="ad" onclick="window.skipped = (window.skipped || 0) + 1">Skip</button><a id="new" target="_blank" href="/watch?v=new">title</a><a id="top" target="_top" href="/watch?v=top">top</a>"""


@pytest.mark.parametrize("size", [(844, 390), (568, 320)])
def test_a_finger_reaches_the_full_picture_on_a_phone(qol, room, size):
    """2026-12-31: the touch controls' layer lay over the picture, so no finger ever reached YouTube ("tap the picture", an ad's Skip).
    Now it has a hole there: exactly the picture, wherever that goes, only while it shows, and every way out stays outside."""
    a, _ = room
    build(qol, a)
    put_on(qol, a)
    leave(a)
    look(a, 5, 2)
    qol.forget(B)
    ctx, g, p, f = phone(qol, B, size)
    page, tabs = p.page, []

    def lay():
        """What a finger would hit, on a grid over the whole page: inside the picture only the frame or something of ours (a button, the
        chat's text box, which a phone has at the top), outside never the frame."""
        page.wait_for_timeout(700)
        return page.evaluate("""() => {
            const r = document.querySelector('iframe').getBoundingClientRect(), bad = [], n = {in: 0, ours: 0, out: 0};
            for (let x = 3; x < innerWidth; x += 9) for (let y = 3; y < innerHeight; y += 9) {
                const e = document.elementFromPoint(x, y), f = e && e.tagName === 'IFRAME', dx = Math.min(x - r.left, r.right - x), dy = Math.min(y - r.top, r.bottom - y), d = Math.min(dx, dy);
                if (Math.abs(d) < 2) continue;
                if (d > 0) { if (f) n.in++; else if (e && e.closest('.st-m, .tc-field')) n.ours++; else bad.push([x, y, e && e.className]); }
                else { if (f) bad.push([x, y, 'frame']); else n.out++; }
            }
            const out = [...document.querySelectorAll('#smp-touch .st-back, #smp-touch .st-kb')].filter(e => e.offsetParent !== null || e.getBoundingClientRect().width).map(e => {
                const b = e.getBoundingClientRect(), at = document.elementFromPoint(b.left + b.width / 2, b.top + b.height / 2); return !!(at && e.contains(at)); });
            return {n, bad: bad.slice(0, 5), out, frame: [r.left, r.top, r.right, r.bottom]}; }""")

    def right(when):
        at = lay()
        print("TVHOLE", size, when, at, flush=True)
        assert not at["bad"] and at["n"]["in"] > 50 and at["out"] and all(at["out"]), f"{when}: {at}"
        return at

    def no_hole():
        return page.evaluate("() => { const z = document.querySelector('#smp-touch .st-screen'); return !z || getComputedStyle(z).clipPath === 'none'; }")

    def finger(label):
        w = wait(p, lambda: widget(p, label), label)
        x, y = p.gui_xy(w["x"] + w["w"] / 2, w["y"] + w["h"] / 2)
        assert page.evaluate("([x, y]) => document.elementFromPoint(x, y).tagName", [x, y]) != "IFRAME", f"{label} lies in the picture"
        f.tap(x, y)

    def full():
        cmd(p, "tv full")
        wait(p, lambda: tv(p)["full"], "full screen")

    def ad(which="ad"):
        """A finger on this thing in the frame."""
        r = page.evaluate("() => { const r = document.querySelector('iframe').getBoundingClientRect(); return [r.left, r.top, r.width, r.height]; }")
        x = {"ad": 0.5, "new": 0.16, "top": 0.84}[which]
        f.tap(r[0] + r[2] * x, r[1] + r[3] * 0.5)
        page.wait_for_timeout(500)
    try:
        page.route(HOST + "/**", lambda r: r.fulfill(status=200, content_type="text/html", body=FAKE + AD))
        page.context.route(HOST + "/watch**", lambda r: r.fulfill(status=200, content_type="text/html", body="youtube"))
        says_yes(p)
        qol.con.run(f"tp {B} {X + 0.5} {GROUND} {Z - 2.5} 0 10")
        wait(p, lambda: player(p).get("begun"), "it plays", 30)
        assert no_hole(), "none before"
        full()
        first = right("lying")
        ad()
        assert fake(p, "window.skipped") == 1, "the ad's own button, by finger"
        # its links: a new tab at most, never this one
        here = page.url
        page.context.on("page", lambda t: tabs.append(t))
        ad("new")
        wait(p, lambda: len(tabs) == 1, "the title opens a new tab", 10)
        tabs[0].close()
        page.bring_to_front()
        ad("top")
        page.wait_for_timeout(2000)
        assert page.url == here and g.in_world and tv(p)["full"] and len(tabs) == 1, "the game stays where it is"
        # turned, the address bar, the chat with its keyboard
        for when, view in (("standing", (size[1], size[0])), ("standing, address bar", (size[1], size[0] - 56)), ("lying again", size)):
            page.set_viewport_size({"width": view[0], "height": view[1]})
            assert right(when)["frame"] != first["frame"] or view == size
        finger("Chat")
        wait(p, lambda: g.screens[-1] == "ChatScreen", "the chat")
        assert right("chat")["frame"] != first["frame"], "it is smaller beside the chat"
        page.set_viewport_size({"width": size[0], "height": size[1] - 120})
        right("chat, keyboard up")
        page.set_viewport_size({"width": size[0], "height": size[1]})
        page.wait_for_timeout(500)
        f.tap(*center(g, ".st-back"))
        wait(p, lambda: g.screens[-1] == "SmpTvFull", "back to the picture")
        right("after the chat")
        # both ways out, by finger, lying and standing
        f.tap(*center(g, ".st-back"))
        wait(p, lambda: not tv(p)["full"] and no_hole(), "the back button leaves")
        full()
        page.set_viewport_size({"width": size[1], "height": size[0]})
        right("standing")
        finger("Leave")
        wait(p, lambda: not tv(p)["full"] and no_hole(), "the bar's button leaves")
        page.set_viewport_size({"width": size[0], "height": size[1]})
        # the film goes away under it: no hole from then on, not even for the 3 s the full screen waits for the next one
        full()
        right("before the end")
        qol.scene.set(X, GROUND, Z + 1, "air")
        wait(p, lambda: tv(p)["player"] is None, "no film")
        page.wait_for_timeout(300)
        assert no_hole(), "no film, no hole"
        wait(p, lambda: not tv(p)["full"], "it leaves by itself", 8)
        page.wait_for_timeout(500)
        assert no_hole()
        qol.scene.set(X, GROUND, Z + 1, "redstone_block")
        wait(p, lambda: player(p).get("begun"), "it plays again", 30)
        full()
        right("before the TV goes")
        qol.con.test("reset", "tvs")
        wait(p, lambda: tv(p)["player"] is None and no_hole(), "the TV is gone, and the hole")
        wait(p, lambda: not tv(p)["full"], "out", 8)
        qol.con.run(f"tp {B} {X + 4.5} {GROUND} {Z - 2.5} 60 10")       # (out of A's way)
        build(qol, a)
        put_on(qol, a)
        leave(a)
        wait(p, lambda: player(p).get("begun"), "a new TV", 30)
        full()
        right("before the kick")
        qol.con.run(f"kick {B}")
        end = time.time() + 15
        while not (no_hole() and iframes(p) == 0):
            assert time.time() < end, "the connection is gone, the hole isn't"
            page.wait_for_timeout(200)
        page.wait_for_timeout(1000)
        scale, dens, gw, gh = gui_geometry(g)
        n = len(g.screens)
        page.evaluate("() => { window.__smpHud = null; }")               # (written only in a world: it still tells of the old one)
        f.tap(gw / 2 * scale / dens, (gh / 2 + 34) * scale / dens)       # Reconnect, right where the picture was
        wait(p, lambda: "LevelLoadingScreen" in g.screens[n:] and g.in_world and player(p).get("begun"), "back, and the film with it", 60)
        assert iframes(p) == 1 and not tv(p)["full"] and no_hole(), "one player, on the TV"
        page.reload()
        wait(p, lambda: tv(p).get("tvs"), "back in the world", 120)      # (the page's own state: it starts empty with the reload)
        assert no_hole() and not tv(p)["full"], "nor after a reload"
    finally:
        ctx.close()


@pytest.mark.parametrize("away", [20, 45])
def test_a_phone_that_goes_to_fetch_the_link(qol, room, away):
    """On a phone somebody leaves the game to copy a link in YouTube and comes back. The page is frozen meanwhile, as a phone does it
    (emulated: a real one may freeze later, or throw the page away). The proxy waits 30 s for a sign of life: 20 s is nothing, after
    45 s they may have to come back in, by themselves or with one press; then the link goes in through the text bar."""
    a, _ = room
    build(qol, a)
    qol.con.run(f"execute in minecraft:overworld run tp {A} {X + 300} {GROUND} {Z}")      # (they stand where the phone will: every tap would land on them)
    qol.forget(B)
    ctx, g, p, f = phone(qol, B, (844, 390))
    try:
        stand_in(p.page)
        says_yes(p)
        leave(p)
        cdp = p.page.context.new_cdp_session(p.page)
        cdp.send("Page.setWebLifecycleState", {"state": "frozen"})
        time.sleep(away)
        cdp.send("Page.setWebLifecycleState", {"state": "active"})
        t = time.time()
        p.page.wait_for_timeout(3000)
        pic(p, f"back-after-{away}")
        print("TVAWAY", away, "in world:", g.in_world, "screens:", g.screens[-4:], "online:", online(qol, B))
        if away == 20:
            assert g.in_world and online(qol, B), "a short trip loses nothing"
        g.wait_until(lambda: g.in_world and online(qol, B), "back in the world, without a press", 60000)
        print("TVAWAY", away, "playing again after", round(time.time() - t, 1), "s")
        qol.con.run(f"tp {B} {X + 0.5} {GROUND} {Z - 2.5} 0 10")
        wait(p, lambda: tv(p).get("tvs"), "the phone knows the TV", 15)
        p.page.wait_for_timeout(500)
        use = g.js("""() => { const b = document.querySelector(".st-use").getBoundingClientRect();
            return [b.left + b.width / 2, b.top + b.height / 2]; }""")
        f.tap(*use)
        wait(p, lambda: widget(p, "YouTube link"), "the TV's page")
        w = widget(p, "YouTube link")
        f.tap(*p.gui_xy(w["x"] + w["w"] / 2, w["y"] + w["h"] / 2))
        paste(p, LINK + V1)
        p.page.wait_for_timeout(400)
        pic(p, f"pasted-after-{away}")
        p.page.keyboard.press("Enter")
        wait(p, lambda: tvs(qol)[0]["play"].get("video") == V1, "the link is on")
    finally:
        ctx.close()


def paste(p, text):
    """Into the text bar that just came up on a phone, as its keyboard does it."""
    assert p.g.js("() => document.activeElement && document.activeElement.classList.contains('tc-field')"), "the phone's keyboard comes up"
    p.g.js("""(text) => { const d = new DataTransfer(); d.setData('text/plain', text); const e = document.activeElement;
        if (e.dispatchEvent(new ClipboardEvent('paste', {clipboardData: d, bubbles: true, cancelable: true}))) document.execCommand('insertText', false, text); }""",
         text)


def online(qol, name):
    return name in qol.con.run("list", expect=r"players online:(.*)").group(1)


def fits(p):
    """The page's buttons: none past the edge, none over another."""
    w, h = hud(p)["screen"][:2]
    l = hud(p)["widgets"]
    for i, m in enumerate(l):
        assert m["x"] >= 0 and m["y"] >= 0 and m["x"] + m["w"] <= w and m["y"] + m["h"] <= h, (m, w, h)
        for n in l[i + 1:]:
            assert m["x"] + m["w"] <= n["x"] or n["x"] + n["w"] <= m["x"] or m["y"] + m["h"] <= n["y"] or n["y"] + n["h"] <= m["y"], (m, n)


def test_the_builder_switches_skip_votes_and_the_others_read_why(qol, room):
    a, b = room
    build(qol, a)
    put_on(qol, a)
    leave(a)
    look(a)
    look(b, 5, 2)
    wait(b, lambda: player(b).get("begun"), "B watches", 30)
    open_page(b)
    wait(b, lambda: widget(b, "Vote skip"), "B may vote")
    assert not widget(b, "Votes:"), "the switch is the builder's"
    fits(b)
    open_page(a)
    press(a, "Votes: ON")
    wait(a, lambda: widget(a, "Votes: OFF") and not tvs(qol)[0]["voting"], "off")
    assert widget(a, "Skip"), "the builder still skips"
    fits(a)
    pic(a, "votes-off-builder")
    wait(b, lambda: widget(b, "Full screen") and not widget(b, "Vote skip") and not widget(b, "Skip"), "no dead button for B")
    b.page.wait_for_timeout(2500)
    fits(b)
    pic(b, "votes-off-viewer")
    press(b, "YouTube link")
    b.page.keyboard.type(LINK + V2)
    b.page.keyboard.press("Enter")
    wait(b, lambda: tvs(qol)[0]["play"].get("queue"), "B's own waits")
    press(a, "Skip")
    wait(b, lambda: tvs(qol)[0]["play"].get("video") == V2 and widget(b, "Skip"), "their own video: they skip it")
    fits(b)
    b.page.wait_for_timeout(700)                            # (a press in the first half second of a new film does nothing)
    press(b, "Skip")
    wait(b, lambda: tvs(qol)[0]["play"].get("video") == "", "and it is gone")
    press(a, "YouTube link")
    a.page.keyboard.type(LINK + V1)
    a.page.keyboard.press("Enter")
    wait(a, lambda: tvs(qol)[0]["play"].get("video") == V1 and widget(a, "Skip"), "A's again, on A's page too")
    press(a, "Votes: OFF")
    wait(b, lambda: widget(b, "Vote skip"), "back")


def places(p):
    return {w["label"].split(":")[0]: (w["x"], w["y"], w["w"]) for w in hud(p)["widgets"] if w["label"].split(":")[0] in
            ("Who picks", "Lock", "Votes", "Take it down", "TV volume", "Make it bigger", "Done")}


def test_the_pages_buttons_keep_their_places(qol, room):
    """2026-12-30: "Votes" was pressed as a film started; its row came above the others and "Skip" was under the mouse."""
    a, b = room
    build(qol, a)
    open_page(a)
    wait(a, lambda: widget(a, "Make it bigger"), "all of the page")
    pic(a, "places-nothing-on")
    without = places(a)
    assert {"Who picks", "Lock", "Votes", "Take it down", "TV volume"} <= without.keys(), without
    leave(a)                                                # (put_on opens the page itself)
    put_on(qol, a)
    wait(a, lambda: widget(a, "Skip"), "a film's row")
    fits(a)
    with_film = places(a)
    a.page.wait_for_timeout(700)
    press(a, "Skip")
    wait(a, lambda: not tvs(qol)[0]["play"].get("video") and not widget(a, "Skip"), "nothing on again")
    print("TVPLACES", without, with_film, places(a), flush=True)
    assert without == with_film == places(a)
    # a viewer who may not vote, and whose own film may be skipped by them: the line about it takes no more room than before
    press(a, "Votes: ON")
    wait(a, lambda: not tvs(qol)[0]["voting"], "votes off")
    leave(a)
    open_page(b)
    wait(b, lambda: widget(b, "TV volume"), "B's page")
    b.page.wait_for_timeout(1500)
    before = places(b)
    put_on(qol, a)
    wait(b, lambda: widget(b, "Full screen") and not widget(b, "Skip"), "A's film: B may not skip it")
    assert places(b) == before


def test_a_press_meant_for_the_film_before_does_nothing(qol, room):
    """The film changes in the moment somebody presses: "Skip" was meant for the one that is gone, and must not end the new one."""
    a, _ = room
    build(qol, a)
    put_on(qol, a)
    leave(a)                                                # (put_on opens the page itself)
    put_on(qol, a, V2)
    wait(a, lambda: widget(a, "Skip") and tvs(qol)[0]["play"]["queue"], "A's page, one more waits")
    a.page.wait_for_timeout(700)
    at = middle(a, "Skip")
    first = tvs(qol)[0]["play"]["entry"]
    a.page.mouse.click(*at)
    end = time.time() + 5
    while tvs(qol)[0]["play"]["entry"] == first:
        assert time.time() < end, "the first press skips"
    t0 = time.time()
    a.page.wait_for_timeout(120)                            # (the news reaches the page)
    a.page.mouse.click(*at)
    late = time.time() - t0
    a.page.wait_for_timeout(1000)
    now = tvs(qol)[0]["play"]
    print("TVMEANT", round(late, 2), now["video"], flush=True)
    assert late < 0.45, "too late to prove anything"
    assert now["video"] == V2, "the new film stays"
    a.page.mouse.click(*at)
    wait(a, lambda: tvs(qol)[0]["play"]["entry"] != now["entry"], "and a press meant for it ends it")


@pytest.mark.parametrize("why", ["down", "power", "list"])
def test_the_full_picture_says_why_it_ends(qol, room, why):
    """2026-12-31: it said "that was the last one" when its builder had taken the TV down. The view closes by itself after 3 s, as before."""
    a, b = room
    build(qol, a)
    put_on(qol, a)
    leave(a)
    look(b, 5, 2)
    wait(b, lambda: player(b).get("begun"), "B watches", 30)
    cmd(b, "tv full")
    wait(b, lambda: tv(b)["full"], "full screen")
    if why == "down":
        assert qol.con.test("state", "tv-down", A, tvs(qol)[0]["id"])["ok"]
    elif why == "power":
        qol.scene.set(X, GROUND, Z + 1, "air")
    else:
        open_page(a)
        press(a, "Skip")
    wait(b, lambda: iframes(b) == 0, "the film is gone", 5)
    t0 = time.time()
    said = wait(b, lambda: tv(b).get("over"), "it says why", 1.5)
    pic(b, f"over-{why}")
    wait(b, lambda: not tv(b)["full"], "and closes", 4.5)
    print("TVOVER", why, said, round(time.time() - t0, 1), flush=True)
    assert said == {"down": "the TV is gone", "power": "the TV has no power", "list": "that was the last one"}[why]


@pytest.mark.parametrize("size", [(844, 390), (667, 375), (568, 320)])
def test_the_builders_page_on_a_phone(qol, room, size):
    """All of the builder's buttons, the vote switch too, with a finger; and what a viewer reads there."""
    qol.con.run(f"execute in minecraft:overworld run tp {A} {X + 300} {GROUND} {Z}")      # (they stand where the phone will: every tap would land on them)
    qol.forget(B)
    ctx, g, p, f = phone(qol, B, size)
    try:
        stand_in(p.page)
        says_yes(p)
        leave(p)
        qol.con.run(f"gamemode survival {B}")
        qol.scene.clear_inv(B)
        qol.con.test("state", "tv-item", B, 0)
        qol.con.run(f"tp {B} {X + 0.5} {GROUND} {Z - 2.5} 0 32")
        p.page.wait_for_timeout(1500)
        use = lambda: f.tap(*g.js("""() => { const b = document.querySelector(".st-use").getBoundingClientRect();
            return [b.left + b.width / 2, b.top + b.height / 2]; }"""))
        use()
        wait(p, lambda: tvs(qol), "the TV stands")
        spot = tvs(qol)[0]["spot"]
        qol.scene.set(spot["x"], GROUND, spot["z"] + 1, "redstone_block")
        wait(p, lambda: any(x["power"] for x in tv(p).get("tvs", [])), "it runs")
        p.page.wait_for_timeout(1500)
        close_dialog(p)
        leave(p)
        qol.con.run(f"tp {B} {spot['x'] + 0.5} {GROUND} {spot['z'] - 2.5} 0 10")
        p.page.wait_for_timeout(1000)
        use()
        tap = lambda label: (f.tap(*middle(p, label)), p.page.wait_for_timeout(400))

        def slider():
            w = widget(p, "TV volume")
            (x0, y0), (x1, y1) = p.gui_xy(w["x"], w["y"]), p.gui_xy(w["x"] + w["w"], w["y"] + w["h"])
            return p.page.screenshot(clip={"x": x0, "y": y0, "width": x1 - x0, "height": y1 - y0})
        p.page.wait_for_timeout(5000)                          # (whatever the touch on "Use" left behind)
        bare = slider()
        tap("Votes: ON")
        explained = slider()
        p.page.wait_for_timeout(5000)
        assert explained != bare, "the button's explanation lies over the slider, or the next line proves nothing"
        assert slider() == bare, "and goes by itself, without another touch"
        wait(p, lambda: widget(p, "Votes: OFF") and not tvs(qol)[0]["voting"], "off")
        pic(p, f"votes-off-phone-builder-{size[0]}")
        print("TVROW", size, hud(p)["screen"], [(w["label"], w["x"], w["w"]) for w in hud(p)["widgets"]], flush=True)
        fits(p)
        for who in ("Friends", "Only me", "Anyone"):          # (four buttons in one row: is any of the words cut?)
            wait(p, lambda: widget(p, "Who picks: " + who), who)
            pic(p, "who-" + who.replace(" ", "-").lower() + f"-phone-{size[0]}")
            tap("Who picks")
        tap("TV volume")                                       # (the button's explanation may lie over it: the touch goes through and it is gone)
        wait(p, lambda: not widget(p, "TV volume: 70%"), "the slider took the touch")
        pic(p, f"volume-phone-{size[0]}")
        tap("YouTube link")
        paste(p, LINK + V1)
        p.page.keyboard.press("Enter")
        wait(p, lambda: tvs(qol)[0]["play"].get("video") == V1 and widget(p, "Full screen"), "a video is on")
        p.page.wait_for_timeout(600)
        fits(p)                                                # (one more row now)
        pic(p, f"video-on-phone-{size[0]}")
    finally:
        ctx.close()


def test_whoever_watches_is_there(qol, room):
    """A film in view and no key for ten minutes: the game goes on as for somebody who plays. A paused film, or a look away, is nobody."""
    from .test_present import away, boot, fps, later, playing
    a, _ = room
    build(qol, a)
    put_on(qol, a)
    leave(a)
    qol.con.run(f"execute in minecraft:overworld run tp {A} {X + 6.5} {GROUND} {Z - 2.5} 60 0")
    ctx, p = boot(qol, B, viewport={"width": 1280, "height": 720})
    try:
        stand_in(p.page)
        says_yes(p)
        leave(p)
        look(p, 5)
        wait(p, lambda: player(p).get("begun"), "it plays", 40)
        assert playing(fps(p))
        assert playing(later(p, 1)) and playing(later(p, 10)), "they watch"
        qol.con.run(f"execute in minecraft:overworld run tp {B} {X + 0.5} {GROUND} {Z - 4.5} 180 0")
        p.page.wait_for_timeout(1500)
        away(p)
        look(p, 5)
        wait(p, lambda: player(p).get("state") == 1, "it runs again", 20)
        assert playing(fps(p))
        open_page(a)
        press(a, "Pause")
        wait(p, lambda: player(p).get("state") == 2, "paused")
        p.page.wait_for_timeout(1500)
        away(p)
    finally:
        ctx.close()


# ------------------------------------------------------------------ controller

def test_with_a_controller_only(qol, room):
    """Nobody types a link with a controller (a friend does), but everything else on the TV's page works with it."""
    a, _ = room
    build(qol, a)
    put_on(qol, a)
    leave(a)
    look(a, 3)
    wait(a, lambda: player(a).get("begun"), "it plays", 20)
    a.g.js(STUB)
    pad = Pad(a)

    def choose(label):
        assert wake_cursor(pad) is not None, f"no controller cursor for {label}"
        pad.steer_to(list(middle(a, label)))
        pad.tap(PAD_A)
    try:
        pad.neutral()
        fake(a, "fake.die()")
        pad.tap(PAD_A)                                      # (a jump: the last thing used is the controller)
        wait(a, lambda: "LT: try again" in tv(a)["why"], "a lost film names the controller's button", 16)
        pad.tap(LT)
        wait(a, lambda: widget(a, "Try again"), "and it opens the page")
        choose("Try again")
        wait(a, lambda: player(a).get("begun") and player(a).get("state") == 1, "a new player", 15)
        leave(a)
        look(a, 3)
        pad.tap(LT)                                         # use: the TV's page
        wait(a, lambda: widget(a, "Pause"), "the page opens")
        choose("Pause")
        wait(a, lambda: fake(a, "fake.state") == 2, "paused")
        pic(a, "pad-page")
        choose("Play")
        wait(a, lambda: fake(a, "fake.state") == 1, "it runs")
        choose("Votes: ON")
        wait(a, lambda: widget(a, "Votes: OFF") and not tvs(qol)[0]["voting"], "nobody else skips now")
        choose("Full screen")
        wait(a, lambda: tv(a)["full"], "full")
        choose("Leave")
        wait(a, lambda: not tv(a)["full"], "back in the world")
        got = told_to_paste(qol, A)
        assert [m["key"] for m in got] == ["hint-tv-paste-pad"] and "LT on the TV" in got[0]["plain"], got
    finally:
        pad.neutral()
        a.g.js("() => { window.__pad.on = false; navigator.getGamepads = window.__smpRealPads; }")


# ------------------------------------------------------------------ the one frame

def test_the_page_makes_no_other_frame_and_takes_no_ones_word(qol, room):
    a, _ = room
    page = a.page
    r = page.evaluate("""() => { const out = {}, P = window.__smpTvPlayer, t = (k, f) => { try { out[k] = f(); } catch (e) { out[k] = 'threw'; } };
        t('iframe', () => { const f = document.createElement('iframe'); f.src = 'https://evil.example/'; document.body.appendChild(f); return !!f.isConnected; });
        t('bad', () => ['https://evil.example', '../../x', 'aaaaaaaaaa1?x=1', 'aaaaaaaaaa', '', null, 'aaaaaaaaaa1/..'].map(i => P.open(i, 0)));
        t('bad start', () => ['x', -1, 1e9, NaN].map(n => P.open('aaaaaaaaaa1', n)));
        t('frozen', () => { P.open = () => true; window.__smpTvPlayer = 1; return Object.isFrozen(window.__smpTvPlayer) && typeof window.__smpTvPlayer.open; });
        t('own', () => Object.keys(P).sort().join());
        return out; }""")
    assert r["iframe"] in (False, "threw"), r
    assert r["bad"] == [False] * 7 and r["bad start"] == [False] * 4 and r["frozen"] in ("function", "threw"), r
    assert r["own"] == "close,open,pin,read,say,seen", "no way to the frame itself"
    build(qol, a)
    put_on(qol, a)
    leave(a)
    look(a)
    wait(a, lambda: player(a).get("begun"), "it plays", 20)
    s = page.evaluate("""() => { const was = __smpTvPlayer.read().split('|').slice(0, 3).join();
        window.postMessage(JSON.stringify({event: 'onError', info: 101}), '*');
        __smpTvPlayer.say('loadVideoById', 1); __smpTvPlayer.say('constructor', 1); __smpTvPlayer.say('seek', NaN);
        return new Promise(done => setTimeout(() => done([was, __smpTvPlayer.read().split('|')[9]]), 500)); }""")
    assert s[1] == "0", "a message from anywhere else is nobody's"
    said = [x[0] for x in fake(a, "fake.said")]
    assert set(said) <= {"playVideo", "pauseVideo", "seekTo", "setVolume", "mute", "unMute", "setPlaybackRate"}, said
    el = page.evaluate("() => { const f = document.querySelectorAll('iframe'); return [f.length, f[0].getAttribute('sandbox'), f[0].getAttribute('allow'), f[0].src]; }")
    assert el[0] == 1 and el[1] == "allow-scripts allow-same-origin allow-popups allow-popups-to-escape-sandbox" and el[2] == "autoplay; encrypted-media"
    assert el[3].startswith(HOST + "/embed/" + V1)
    csp = page.request.get(a.g.base + "/game/").headers["content-security-policy"]
    assert f"frame-src {HOST};" in csp and csp.count("youtube") == 1 and csp.count("ytimg") == 1, csp
