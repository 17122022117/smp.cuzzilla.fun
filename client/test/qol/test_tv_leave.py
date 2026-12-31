"""What becomes of a running film when its viewer leaves the world, by every way out, and when they only seem to (2026-12-31: after a kick it went on,
in full screen over "connection lost" and its Reconnect button: nothing of ours ran without a world).

    SMP_STACK=<stack> SMP_GPU=1 SMP_SITE=<built site> tools/heavy.sh .venv/bin/python -m pytest -q -s qol/test_tv_leave.py
"""
import signal
import time

import pytest
from qol_fixtures import gui_geometry

from .test_friends_client import cmd, leave
from .test_tv_client import A, B, GROUND, OUT, V1, X, Z, build, embeds, fake, frame, iframes, look, player, put_on, room, stand_in, tv, tvs, two, wait  # noqa: F401 (room, two: fixtures)


@pytest.fixture
def film(qol, room):
    """B watches A's TV. (b, the page's requests to YouTube)"""
    a, b = room
    build(qol, a)
    put_on(qol, a)
    leave(a)
    b.page.unroute("https://www.youtube-nocookie.com/**")
    asked = stand_in(b.page)
    look(b, 5, 2)
    wait(b, lambda: player(b).get("begun"), "it plays", 30)
    b.page.wait_for_timeout(1500)
    assert iframes(b) == 1 and fake(b, "fake.state") == 1
    yield b, asked
    if B in qol._drivers and not b.g.in_world:
        qol.forget(B)


def full(b):
    cmd(b, "tv full")
    wait(b, lambda: tv(b)["full"], "full screen")
    b.page.wait_for_timeout(700)


def heard(b):
    """The film's state as its own player has it: what goes on, and how loud. None = there is no player."""
    f = frame(b)
    return f and f.evaluate("() => ({state: fake.state, at: fake.pos(), volume: fake.volume, muted: fake.muted})")


def silent_and_free(b, what, y=34):
    """No player (so no picture and no sound), and the button at y GUI pixels under the middle gets the click."""
    b.page.wait_for_timeout(1000)
    b.page.screenshot(path=str(OUT / f"left-{what}.png"))
    scale, dens, gw, gh = gui_geometry(b.g)
    at = [gw / 2 * scale / dens, (gh / 2 + y) * scale / dens]
    hit = b.page.evaluate("([x, y]) => document.elementFromPoint(x, y).tagName", at)
    print("TVLEFT", what, "frames", iframes(b), "film", heard(b), "a click hits", hit, flush=True)
    assert iframes(b) == 0 and heard(b) is None, f"{what}: the film goes on: {heard(b)}"
    assert hit == "CANVAS", f"{what}: {hit} lies over the button"
    if not b.g.in_world:
        b.page.evaluate("() => { window.__smpHud = null; }")  # (written only in a world: the last one's state would pass for the new one's)
    return at


def on_again(qol, b, what, asked=None, players=None, patience=60):
    """By itself, once, on the TV, at the server's moment, with all its tries left. A new player starts a little off and is slowed or hurried
    to the server's moment: never more than a second off after 3 s, within half a second after 8 s at the latest, and it stays there."""
    wait(b, lambda: b.g.in_world and player(b).get("begun"), f"{what}: the film is back", patience)
    t0, since, first, at3 = time.time(), None, None, None
    while since is None or time.time() - since < 2 or at3 is None:
        off = fake(b) - tvs(qol)[0]["play"]["position"] / 1000
        first = off if first is None else first
        since = (since or time.time()) if abs(off) < 0.5 else None
        if at3 is None and time.time() - t0 >= 3:
            at3 = off
            assert abs(at3) <= 1, f"{what}: {at3} s off after 3 s (at the start {first})"
        assert time.time() - t0 < 10, f"{what}: still {off} s off (at the start {first})"
        b.page.wait_for_timeout(200)
    print("TVBACKIN", what, "frames", iframes(b), "at the start", round(first, 2), "after 3 s", round(at3, 2), "in step after", round(since - t0, 1), "s, off", round(off, 2), "tries", tv(b)["tries"], "players asked for", asked is not None and len(embeds(asked, V1)), flush=True)
    assert iframes(b) == 1 and abs(off) < 0.5 and tv(b)["tries"] == 0 and not tv(b)["gaveUp"] and fake(b, "fake.state") == 1, f"{what}: {off} {tv(b)}"
    if players is not None:
        assert len(embeds(asked, V1)) == players, f"{what}: {len(embeds(asked, V1))} players"


def in_front(qol):
    qol.con.run(f"execute in minecraft:overworld run tp {B} {X + 2.5} {GROUND} {Z - 4.5} 25 4")


@pytest.mark.parametrize("where", ["full", "tv"])
def test_a_kick(qol, film, where):
    b, asked = film
    if where == "full":
        full(b)
    qol.con.run(f"kick {B}")
    b.g.wait_until(lambda: not b.g.in_world and "SmpScreen" in b.g.screens[-2:], "the screen that says so", 15000)
    at = silent_and_free(b, f"kick-{where}")
    b.page.mouse.click(*at)                                  # Reconnect
    on_again(qol, b, f"kick-{where}", asked, 2)


def test_disconnect_in_the_pause_menu(qol, film):
    b, asked = film
    b.page.keyboard.press("Escape")
    b.g.wait_screen(lambda s: s == "PauseScreen", 15000)
    b.page.keyboard.press("Shift+Tab")
    b.page.keyboard.press("Enter")
    b.g.wait_until(lambda: not b.g.in_world and "SmpScreen" in b.g.screens[-2:], "out", 30000)
    at = silent_and_free(b, "pause-menu")
    b.page.mouse.click(*at)
    on_again(qol, b, "pause-menu", asked, 2)


@pytest.mark.parametrize("where", ["full", "tv", "by-hand"])
def test_a_lost_connection(qol, film, where):
    """The proxy is gone in the middle of the film. Out of a world the client always waits for Reconnect; pressed too early it fails and then
    tries again by itself (full, tv), pressed once the proxy is back it connects (by-hand)."""
    b, asked = film
    a = qol.player(A)
    if where == "full":
        full(b)
    qol.stack.procs["velocity"].stop("end")
    try:
        for p in (a, b):
            p.g.wait_until(lambda: not p.g.in_world and "SmpScreen" in p.g.screens[-3:], f"{p.name}'s connection is lost", 60000)
        at = silent_and_free(b, f"lost-{where}")
        if where != "by-hand":
            n = len(b.g.screens)
            b.page.mouse.click(*at)
            wait(b, lambda: "ConnectScreen" in b.g.screens[n:] and b.g.screens[-1] == "SmpScreen", "too early: it says so and will try again", 60)
            assert iframes(b) == 0
    finally:
        qol.stack.start_velocity()
    t0, n = time.time(), len(b.g.screens)
    if where == "by-hand":
        b.page.mouse.click(*at)
        wait(b, lambda: "ConnectScreen" in b.g.screens[n:], "the click connects", 5)
    on_again(qol, b, f"lost-{where}", asked, 2, patience=30 if where == "by-hand" else 150)   # (its own tries come after 3, 10, 20, 30, 60 s)
    print("TVBACKAFTER", where, round(time.time() - t0, 1), "s after the proxy was back (2 s of watching in it)", flush=True)
    a.page.mouse.click(*at)                                  # (the builder was thrown out too; the same window size)
    a.g.wait_until(lambda: a.g.in_world, "the builder is back", 60000)


def test_the_server_stops(qol, film):
    """The players wait in the limbo meanwhile: a world of its own, without TVs."""
    b, asked = film
    full(b)

    def while_down(_):
        b.page.wait_for_timeout(6000)
        silent_and_free(b, "server-stop")
        assert not tv(b).get("full")
    qol.restart_server(between=while_down)
    in_front(qol)
    on_again(qol, b, "server-stop", asked, 2)


def test_another_server_from_the_menu(qol, film):
    """Each server is a page of its own: the old one lets go of the film before the new one comes, and back again."""
    b, _ = film
    full(b)
    home = b.page.url
    counts = []
    assert b.page.evaluate("() => window.__smpOpen('/kitpvp/')")
    end = time.time() + 20
    while "/kitpvp/" not in b.page.url:
        assert time.time() < end, "it goes there"
        try:
            counts.append((iframes(b), b.g.screens[-1]))
        except Exception:                                    # noqa: BLE001 (the page changes right now)
            pass
        time.sleep(0.05)
    b.page.wait_for_timeout(3000)
    print("TVLEFT menu", counts[-6:], "there", iframes(b), flush=True)
    assert iframes(b) == 0
    b.page.goto(home)
    b.g.wait_until(lambda: b.g.in_world, "home again", 120000)
    in_front(qol)
    on_again(qol, b, "menu")


def test_what_isnt_leaving_keeps_the_film(qol, film):
    """All of these keep the very same player, or it comes back by itself."""
    b, asked = film
    b.page.keyboard.down("F3")
    b.page.keyboard.press("a")                               # every chunk drawn anew
    b.page.keyboard.up("F3")
    on_again(qol, b, "chunks anew", asked, 1)
    b.page.evaluate("() => { const t = performance.now(); while (performance.now() - t < 3000); }")
    on_again(qol, b, "the page stood 3 s", asked, 1)
    p = qol.stack.procs["paper"].p
    p.send_signal(signal.SIGSTOP)
    try:
        b.page.wait_for_timeout(5000)
        assert iframes(b) == 1 and heard(b)["state"] == 1, "the server stands still for 5 s, the film doesn't"
    finally:
        p.send_signal(signal.SIGCONT)
    b.page.wait_for_timeout(6000)                            # (the server's own clock catches up)
    on_again(qol, b, "the server stood 5 s", asked, 1)


@pytest.mark.parametrize("trip", ["death", "nether"])
def test_a_trip_and_back(qol, film, trip):
    b, asked = film
    if trip == "death":
        full(b)
        qol.con.run(f"kill {B}")
        b.g.wait_screen(lambda s: s == "DeathScreen", 15000)
        b.page.wait_for_timeout(500)
        assert not tv(b)["full"], "the death screen is free"
        qol._respawn(B)
    else:
        home = qol.con.player(B)["world"]
        qol.con.run(f"execute in minecraft:the_nether run tp {B} 0.5 128 0.5")
        b.g.wait_until(lambda: qol.con.player(B)["world"] != home, "in the Nether", 15000)
        b.page.wait_for_timeout(4000)
        assert iframes(b) == 0, "nobody hears it there"
    in_front(qol)
    on_again(qol, b, trip)
    assert len(embeds(asked, V1)) <= 2
