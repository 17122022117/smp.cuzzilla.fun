"""The action bar that has gone up because of the chat, and what else stands in the middle of the screen: a gun's hit marker and its ammo ("LOW AMMO"
under the crosshair, the panel at the bottom right), the lucky block reel, "click to play" and a schematic's arrow. One line of chat more at a time,
so that the bar comes past every height."""
import time

import pytest

from schem_files import litematic

from .test_action_bar import SHOTS, bar, lying, quiet, readable, say
from .test_client_mods import GROUND, hud, player, wait      # noqa: F401
from .test_first_click import lose_cursor
from .test_mods_client import cmd as schematic, state as guide
from .test_race_hud import BUTTONS, off_the_buttons
from .test_shops_inputs import phone

X, Z = 4700, 300
VIEWS = ["desktop", "lying", "upright"]
LINES = 10
# (the chat is as wide as a third of a lying phone: a short message stands beside it and never has to move)
TEXT = {"desktop": "base block: {} blocks", "upright": "base block: {} blocks", "lying": "base block: {} blocks, and this many words reach the chat"}


@pytest.fixture(params=VIEWS)
def view(request, qol):
    """(how, the player, its page): the desktop's page, or a phone's."""
    if request.param == "desktop":
        p = request.getfixturevalue("player")
        qol.scene.clear_inv(p.name)
        yield request.param, p
        qol.scene.clear_inv(p.name)
        return
    ctx, _, p, _ = phone(qol, "smptester", (844, 390) if request.param == "lying" else (390, 844))
    try:
        qol.scene.clear_inv(p.name)
        p.page.wait_for_timeout(1500)
        yield request.param, p
    finally:
        qol.scene.clear_inv(p.name)
        ctx.close()
        time.sleep(1.5)
        qol.forget("smptester")


def fresh(p, text):
    """What the client drew for this very message."""
    out = []
    wait(lambda: out.append(hud(p)) or (out[-1].get("overlay") or {}).get("text") == text, f"'{text}' on screen", 5)
    return out[-1]


def touch(a, b):
    return a[0] < b[2] and b[0] < a[2] and a[1] < b[3] and b[1] < a[3]


def middle(h):
    """The crosshair with a hit marker on it, and the line under it (all four write at the same height)."""
    w, high = h["screen"][:2]
    return {"the crosshair": [w // 2 - 8, high // 2 - 8, w // 2 + 8, high // 2 + 8], "the line under it": [w // 2 - 20, high // 2 + 13, w // 2 + 20, high // 2 + 23]}


def clear(p, how, h, others):
    b = h["overlay"]
    readable(b)
    for what, r in others.items():
        assert not touch(b["box"], r), f"the action bar lies on {what} {r}: {b}, screen {h['screen']}"
    if how != "desktop":
        off_the_buttons(b, p.g.js(BUTTONS, h["screen"][0]))


def line_by_line(qol, p, how, name, stands):
    """Every height the chat can send it to. All of them are looked at before the verdict."""
    bad, went_up = [], False
    for n in range(LINES):
        t = TEXT[how].format(n)
        bar(qol, p, t)
        h = fresh(p, t)
        assert stands(), f"{name} is on screen"
        went_up |= h["overlay"]["box"][1] < h["screen"][1] - 74
        try:
            clear(p, how, h, middle(h))
        except AssertionError as e:
            bad.append(f"{n} lines: {str(e).splitlines()[0]}")
            p.screenshot(f"{SHOTS}{name}-{how}")
        say(qol, p, 1)
        p.page.wait_for_timeout(300)
    if not bad:
        p.screenshot(f"{SHOTS}{name}-{how}")
    assert not bad, "\n".join(bad)
    assert went_up, "the chat sent it up at least once"


def empty_chat(qol, p, how):
    if how == "desktop":
        quiet(qol, p)


def test_with_a_gun(qol, view):
    how, p = view
    qol.con.test("state", "gun-give", f"{p.name} glock_17")
    qol.con.run(f"tp {p.name} {X} {GROUND} {Z}")
    p.page.wait_for_timeout(2500)
    empty_chat(qol, p, how)
    assert qol.con.test("state", "gun-mag", f"{p.name} 1")["ok"], "the gun is in the hand: one round, LOW AMMO"
    p.page.wait_for_timeout(1500)
    line_by_line(qol, p, how, "gun", lambda: True)


def test_with_a_schematics_arrow(qol, view):
    how, p = view
    qol.scene.clear_area(X, Z, r=8)
    qol.con.run(f"gamemode survival {p.name}")
    data = litematic("Bar Hut", {(x, 0, z): ("minecraft:stone", {}) for x in range(3) for z in range(3)})
    r = p.page.request.post(qol.stack.base + "/schematics/upload", data=data, max_redirects=0,
                            headers={"Origin": qol.stack.base, "X-Schem-Name": "bar_hut.litematic", "Content-Type": "application/octet-stream"})
    assert r.status == 200 and r.json()["ok"], (r.status, r.text())
    schematic(p, "list")
    wait(lambda: any("Bar Hut" in e for e in guide(p).get("list", [])), f"in the list: {guide(p)}")
    sid = next(e for e in guide(p)["list"] if "Bar Hut" in e).split("|")[0]
    try:
        schematic(p, f"load {sid}")
        wait(lambda: guide(p).get("loaded") == "Bar Hut", f"loaded: {guide(p)}")
        qol.scene.tp(p.name, X + 0.5, GROUND, Z + 0.5)
        time.sleep(0.8)
        schematic(p, "place")
        qol.scene.tp(p.name, X + 0.5, GROUND, Z - 5.5)
        wait(lambda: guide(p).get("arrow"), f"the arrow: {guide(p)}")
        empty_chat(qol, p, how)
        line_by_line(qol, p, how, "arrow", lambda: guide(p).get("arrow"))
    finally:
        schematic(p, "remove")
        p.page.request.delete(qol.stack.base + "/schematics/" + sid, headers={"Origin": qol.stack.base})


def test_with_click_to_play(qol, player):
    """(A phone plays without the mouse and never shows it: the test below.)"""
    p = player
    quiet(qol, p)
    lose_cursor(p)
    shown = lambda: p.g.js("() => window.__smpClickHint === true")
    wait(shown, "click to play", 5)
    line_by_line(qol, p, "desktop", "click", shown)


@pytest.mark.parametrize("size", [(844, 390), (390, 844)], ids=["lying", "upright"])
def test_a_phone_never_says_click_to_play(qol, size):
    ctx, g, p, _ = phone(qol, "smptester", size)
    try:
        for _ in range(8):
            p.page.wait_for_timeout(500)
            assert not g.js("() => window.__smpClickHint === true")
    finally:
        ctx.close()
        time.sleep(1.5)
        qol.forget("smptester")


def reel(qol, p, n):
    qol.scene.clear_area(X + 32 * n, Z + 64, r=8)
    at = (X + 32 * n, GROUND, Z + 64)
    qol.con.test("state", "lucky-place", " ".join(map(str, at)))
    qol.con.run(f"gamemode survival {p.name}")
    qol.scene.tp(p.name, at[0] - 2.5, GROUND, at[2] + 0.5, facing=(at[0] + 0.5, GROUND + 0.5, at[2] + 0.5))
    time.sleep(1)
    qol.con.test("state", "lucky-next", "diamonds")
    return at


@pytest.mark.parametrize("first", ["reel", "message"])
def test_with_the_lucky_block_reel(qol, view, first):
    """The strip and then the card stand above the crosshair, where a bar goes that a long chat pushes past it. Either may be there first."""
    how, p = view
    qol.con.test("reset", "lucky")
    bad, text = [], TEXT[how].format(28)
    try:
        for i, n in enumerate((3, 5, 7)):
            at = reel(qol, p, i)
            empty_chat(qol, p, how)
            say(qol, p, n)
            p.page.wait_for_timeout(700)
            if first == "message":
                bar(qol, p, text)
                fresh(p, text)
            r = qol.con.test("break", p.name, *at)
            assert r["broke"], r
            wait(lambda: hud(p)["reel"]["phase"] == "strip", "the strip", 4)
            phases, end, standing = set(), time.time() + 9, first == "message"
            while time.time() < end and "card" not in phases:
                if standing:                                    # the message from before the reel, not sent again
                    assert lying(p), "the first message is still there"
                    standing = False
                else:
                    bar(qol, p, text)
                    p.page.wait_for_timeout(600)
                h = hud(p)
                if h["reel"]["phase"] == "none" or not h.get("overlay"):
                    continue
                phases.add(h["reel"]["phase"])
                try:
                    clear(p, how, h, {"the crosshair": middle(h)["the crosshair"], f"the {h['reel']['phase']}": h["reel"]["box"]})
                except AssertionError as e:
                    bad.append(f"{n} lines: {str(e).splitlines()[0]}")
                    p.screenshot(f"{SHOTS}reel-{first}-{how}")
            assert phases == {"strip", "card"}, phases
            if not bad:
                p.screenshot(f"{SHOTS}reel-{first}-{how}")
            wait(lambda: hud(p)["reel"]["phase"] == "none", "the reel is over", 15)
    finally:
        qol.con.test("reset", "lucky")
    assert not bad, "\n".join(bad)


def test_beside_a_passengers_ammo(qol, player):
    """In a car the ammo stands above the gauges, as high as the action bar: a long line stays beside it."""
    p = player
    qol.scene.clear_inv(p.name)
    qol.scene.clear_area(X, Z, r=12)
    car = qol.con.test("state", "garage-spawn", p.name, "cagouille", X, GROUND, Z)["id"]
    try:
        qol.con.test("state", "gun-give", f"{p.name} glock_17")
        qol.con.test("state", "garage-seat", p.name, car, 1)
        p.page.wait_for_timeout(2500)
        quiet(qol, p)
        assert qol.con.test("state", "gun-mag", f"{p.name} 17")["ok"]
        for n in (0, 4):
            say(qol, p, n)
            p.page.wait_for_timeout(500)
            text = f"a line that is about as long as the longer hints of the game are {n}"
            bar(qol, p, text)
            h = fresh(p, text)
            p.screenshot(f"{SHOTS}passenger-{n}")
            w, high = h["screen"][:2]
            # (as drawn, SmpGunFx.ammoPanel: 10 off the right edge, three digits of 12, the divider, the gun's picture of 66; its slot is a bit wider)
            clear(p, "desktop", h, {"the ammo": [w - 10 - 36 - 6 - 6 - 66, high - 107, w - 10, high - 59]})
            assert h["overlay"]["scale"] >= 70, h["overlay"]
    finally:
        qol.scene.clear_inv(p.name)
        qol.con.test("reset", "garage")
