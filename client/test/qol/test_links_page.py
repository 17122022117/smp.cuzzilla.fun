"""Esc → Server Links… as picture cards (client overlay SmpLinks, smp-polish LinkCards): every link of the server is a card with its line,
its picture and who is there now; mouse, wheel, keys, a controller and a finger open it the way vanilla's list does ("Open link?" first);
without the server's half, without a picture, and when the page itself fails there is still a way to every link.
(What a link then does, this tab or a new one: test_server_links.py.)

    SMP_STACK=stack-links SMP_GPU=1 SMP_SITE=<site> SMP_LINK_SHOTS=<folder> .venv/bin/python -m pytest -q -s qol/test_links_page.py
"""
import json
import os
from pathlib import Path

import pytest
import yaml

from conftest import Game
from fingers import between_two_frames
from qol_fixtures import FPS_PLAYERS, KITPVP_PLAYERS, MUSEUM_PLAYER, SMP, VIEW, Driver, cap_frames

from .test_gamepad import A as PAD_A, B as PAD_B, DOWN, RIGHT, STUB, Pad
from .test_shops import find, wait, widgets
from .test_shops_inputs import phone
from .test_touch_controls import center

A, B = "smptester", "smpalt"
SHOTS = Path(os.environ.get("SMP_LINK_SHOTS", "/tmp/links"))
CFG = yaml.safe_load((SMP / "smp/polish/src/main/resources/config.yml").read_text())
BUTTONS = """() => [...document.querySelectorAll('#smp-touch.st-on .st-b')].map(b => { const r = b.getBoundingClientRect(), s = getComputedStyle(b);
    return [b.className, r.left, r.top, r.right, r.bottom, s.display !== 'none' && s.visibility !== 'hidden' && r.width > 0]; }).filter(b => b[5])"""


def page(g):
    raw = g.js("() => window.__smpLinks")
    return json.loads(raw) if raw and raw != "null" else None


def until(g, cond, what, timeout=15):
    return wait(lambda: g.page.wait_for_timeout(100) or cond(), what, timeout)


def top(g):
    return g.screens[-1] if g.screens else "-"


def shot(g, name):
    SHOTS.mkdir(parents=True, exist_ok=True)
    g.page.screenshot(path=str(SHOTS / f"{name}.png"))


def pause(g):
    for _ in range(6):
        if top(g) == "PauseScreen":
            return
        g.page.keyboard.press("Escape")
        g.page.wait_for_timeout(900)
    raise AssertionError(g.screens[-6:])


def opened(p):
    pause(p.g)
    w = find(p, lambda s: s.startswith("server links"))
    p.click(p.gui_xy(w["x"] + w["w"] / 2, w["y"] + w["h"] / 2))
    until(p.g, lambda: page(p.g), "the links page")
    p.page.wait_for_timeout(500)
    return page(p.g)


def leave(g):
    for _ in range(6):
        if top(g) == "-":
            return
        g.page.keyboard.press("Escape")
        g.page.wait_for_timeout(600)


def middle(p, card, dy=0.4):
    x, y, w, h = card["box"]
    return p.gui_xy(x + w / 2, y + h * dy)


def rested(g):
    """The page once it has stopped sliding."""
    last = None
    for _ in range(60):
        now = page(g)
        if last and now["y"] == last["y"]:
            return now
        last = now
        g.page.wait_for_timeout(150)
    raise AssertionError("it never stops")


def asks(p, url, back="Escape"):
    """Vanilla's "Open link?" about exactly this address. Then not: back in the pause menu, as from vanilla's list."""
    until(p.g, lambda: top(p.g) == "ConfirmLinkScreen", f"the question about {url}")
    p.page.wait_for_timeout(400)
    said = [w["label"] for w in widgets(p)]
    assert any(url in x for x in said), (url, said)
    if back:
        p.page.keyboard.press(back)
        until(p.g, lambda: top(p.g) == "PauseScreen", "back in the pause menu")


def whole(c):
    """The cards that are wholly in sight."""
    return [x for x in c["cards"] if x["box"][1] >= c["view"][0] and x["box"][1] + x["box"][3] <= c["view"][1]]


@pytest.fixture
def me(qol):
    p = qol.player(A)
    p.close_any_screen()
    yield p
    leave(p.g)
    p.page.set_viewport_size({"width": VIEW[0], "height": VIEW[1]})


def test_every_link_is_a_card(qol, me):
    links = qol.con.test("state", "server-links")["links"]
    c = opened(me)
    assert [x["url"] for x in c["cards"]] == [x["url"] for x in links], "every link, in the server's order"
    want = {x["url"]: x["card"] for x in CFG["server-links"]}
    for x in c["cards"]:
        w = want[x["url"]]
        assert x["line"] == w["line"] and x["title"] and not x["cut"], x
    shot(me.g, "page-1")
    n = 0
    for _ in range(12):                                            # down to the end: every picture comes, once it is in sight
        c = rested(me.g)
        if all(x["picture"] == 1 for x in c["cards"]):
            break
        me.page.mouse.move(VIEW[0] / 2, VIEW[1] / 2)
        me.page.mouse.wheel(0, 240)
        me.page.wait_for_timeout(700)
        n += 1
    assert [x["title"] for x in c["cards"] if x["picture"] != 1] == [], c
    me.page.mouse.wheel(0, 5000)
    me.page.wait_for_timeout(1200)
    c = rested(me.g)
    last = c["cards"][-1]["box"]
    assert last[1] >= c["view"][0] and last[1] + last[3] <= c["view"][1], "the last card is whole at the end of the page"
    shot(me.g, "page-end")
    leave(me.g)
    me.page.set_viewport_size({"width": 1920, "height": 950})      # a full window on a usual screen
    me.page.wait_for_timeout(1500)
    c = opened(me)
    assert not [x["title"] for x in c["cards"] if x["cut"]], c
    me.page.wait_for_timeout(1500)
    shot(me.g, "page-wide")


def test_the_mouse_opens_a_link_and_a_drag_does_not(qol, me):
    c = opened(me)
    card = c["cards"][1]
    x, y = middle(me, card)
    me.page.mouse.move(x, y)
    me.page.mouse.down()
    for i in range(1, 9):
        me.page.mouse.move(x, y - 12 * i)
        me.page.wait_for_timeout(16)
    me.page.mouse.up()
    me.page.wait_for_timeout(900)
    after = page(me.g)
    assert after and after["y"] > c["y"], "a drag moves the page and opens nothing"
    after = rested(me.g)
    card = next(x for x in after["cards"] if after["view"][0] < x["box"][1] + 0.4 * x["box"][3] < after["view"][1] - 4)
    me.click(middle(me, card))
    asks(me, card["url"])


def test_close_and_esc_lead_where_vanillas_list_does(qol, me):
    c = opened(me)
    x, y, w, h = c["close"]
    me.click(me.gui_xy(x + w / 2, y + h / 2))
    until(me.g, lambda: top(me.g) == "PauseScreen" and page(me.g) is None, "Close: the pause menu")
    opened(me)
    me.page.keyboard.press("Escape")
    until(me.g, lambda: top(me.g) == "PauseScreen" and page(me.g) is None, "Esc: the pause menu")


def test_the_keys(qol, me):
    c = opened(me)
    me.page.keyboard.press("Enter")
    me.page.wait_for_timeout(500)
    assert page(me.g), "Enter before anything is chosen opens nothing"
    me.page.keyboard.press("Tab")
    me.page.wait_for_timeout(200)
    assert page(me.g)["at"] == 0
    cols = sum(1 for x in c["cards"] if x["box"][1] == c["cards"][0]["box"][1])
    for key, want in (("ArrowRight", 1), ("ArrowDown", 1 + cols), ("ArrowLeft", cols), ("ArrowUp", 0), ("ArrowUp", 0), ("Shift+Tab", len(c["cards"]) - 1)):
        me.page.keyboard.press(key)
        me.page.wait_for_timeout(200)
        assert page(me.g)["at"] == want, (key, page(me.g)["at"], want)
    c = rested(me.g)
    assert c["cards"][-1] in whole(c), "the page follows the chosen card"
    me.page.keyboard.press("Enter")
    asks(me, c["cards"][-1]["url"])


def test_a_controller(qol, me):
    opened(me)
    me.g.js(STUB)
    pad = Pad(me)
    try:
        pad.neutral()
        pad.tap(DOWN)
        assert page(me.g)["at"] == 0
        pad.tap(RIGHT)
        c = page(me.g)
        assert c["at"] == 1
        shot(me.g, "page-pad")
        pad.tap(PAD_A)
        asks(me, c["cards"][1]["url"])
        c = opened(me)                                             # (by the mouse: the pad's cursor shows once its stick moves)
        pad.axes(lx=0.5)
        me.page.wait_for_timeout(100)
        card = whole(c)[-1]                                        # (one in sight: a place under the page's edge is no card)
        pad.steer_to(middle(me, card))                             # and with the stick's own cursor
        pad.tap(PAD_A)
        asks(me, card["url"])
        opened(me)
        pad.tap(PAD_B)
        until(me.g, lambda: top(me.g) == "PauseScreen", "B: the pause menu")
    finally:
        pad.neutral()
        me.g.js("() => { if (window.__smpRealPads) navigator.getGamepads = window.__smpRealPads; }")


def test_on_phones(qol):
    ctx, g, p, f = phone(qol, B, (844, 390))
    try:
        bad = {}
        for size in ((844, 390), (667, 375), (568, 320), (390, 844), (360, 640), (768, 1024)):
            p.page.set_viewport_size({"width": size[0], "height": size[1]})
            p.page.wait_for_timeout(1500)
            c = opened(p)
            c = rested(g)
            assert c["close"] is None, "a phone has its own back button"
            shot(g, f"page-{size[0]}x{size[1]}")
            for name, x0, y0, x1, y1, _ in g.js(BUTTONS):
                for card in c["cards"]:
                    x, y, w, h = card["box"]
                    (a0, b0), (a1, b1) = p.gui_xy(x, max(y, c["view"][0])), p.gui_xy(x + w, min(y + h, c["view"][1]))
                    if min(a1, x1) - max(a0, x0) > 1 and min(b1, y1) - max(b0, y0) > 1:
                        bad.setdefault(size, []).append((name, card["title"]))
            for card in c["cards"]:
                if card["cut"]:
                    bad.setdefault(size, []).append(("cut off", card["title"]))
            leave(g)
        assert not bad, bad
        p.page.set_viewport_size({"width": 568, "height": 320})    # (on the larger ones every link is in sight at once: nothing to slide)
        p.page.wait_for_timeout(1500)
        c = opened(p)
        assert c["most"] > 30, c
        x, y = middle(p, c["cards"][1], 0.7)
        cdp = p.page.context.new_cdp_session(p.page)               # a flick up: the page goes on sliding, nothing opens
        cdp.send("Input.dispatchTouchEvent", {"type": "touchStart", "touchPoints": [{"x": x, "y": y}]})
        for i in range(1, 7):
            cdp.send("Input.dispatchTouchEvent", {"type": "touchMove", "touchPoints": [{"x": x, "y": y - 14 * i}]})
            p.page.wait_for_timeout(16)
        cdp.send("Input.dispatchTouchEvent", {"type": "touchEnd", "touchPoints": []})
        p.page.wait_for_timeout(200)
        after = rested(g)
        assert after["y"] > c["y"] + 30, (c["y"], after["y"])
        card = whole(after)[-1]
        f.tap(*middle(p, card))
        asks(p, card["url"], back=None)
        f.tap(*center(g, ".st-back"))
        until(g, lambda: top(g) == "PauseScreen", "back")
        opened(p)
        f.tap(*center(g, ".st-back"))
        until(g, lambda: top(g) == "PauseScreen", "the phone's back button closes it")
    finally:
        ctx.close()
        qol.forget(B)


def test_a_flick_between_two_frames_opens_no_link(qol):
    """The game hands on a finger's way once a frame, but its lifting at once: on a slow phone a fast flick asked to open the link under it."""
    ctx, g, p, f = phone(qol, B, (568, 320))                       # (small: there is something to slide)
    try:
        c = opened(p)
        assert c["most"] > 30, c
        x, y = middle(p, c["cards"][1], 0.7)
        with between_two_frames(p.page):
            f.start(0, x, y)
            f.move(0, x, y - 84, steps=6, ms=90)
            f.end(0)
        p.page.wait_for_timeout(1200)
        assert top(g) != "ConfirmLinkScreen", "a flick is no tap"
        after = rested(g)
        assert after["y"] > c["y"] + 20, ("the page went along", c["y"], after["y"])
        card = whole(after)[-1]
        f.tap(*middle(p, card))                                    # and a tap is still a tap
        asks(p, card["url"], back=None)
    finally:
        ctx.close()
        qol.forget(B)


def side(qol, uid, name, path, con):
    ctx = cap_frames(qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]}))
    ctx.add_cookies([qol.stack.cookie(uid)])
    g = Game(ctx.new_page(), qol.stack.base)
    g.open(path)
    g.wait_until(lambda: g.in_world, f"{name} on {path}", 240000)
    g.page.wait_for_timeout(3000)
    return ctx, Driver(g, name, con)


def test_the_side_servers_and_who_is_there(qol, me):
    """Every side server's page begins with the way back and says where you are; the smp's says who plays there meanwhile."""
    fps = qol.stack.start_fps()
    places = [("fps", FPS_PLAYERS[0], "/fps/", fps, "1 playing")]
    if qol.stack.kitpvp:
        places.append(("kitpvp", KITPVP_PLAYERS[0], "/kitpvp/", qol.stack.kitpvp, "1 playing"))
    if qol.stack.museum:
        places.append(("season0", MUSEUM_PLAYER, "/season0/", qol.stack.museum, "1 visiting"))
    assert len(places) == 3, "the worlds of the arena and season 0 are missing on this PC"
    for name, (uid, who), path, con, badge in places:
        ctx, p = side(qol, uid, who, path, con)
        try:
            links = con.test("state", "server-links")["links"]
            leave(p.g)
            c = opened(p)
            assert [x["url"] for x in c["cards"]] == [x["url"] for x in links]
            assert c["cards"][0]["title"] == "back to the smp" and c["cards"][0]["url"].endswith(":8443/"), c["cards"][0]
            here = next(x for x in c["cards"] if x["url"].endswith(path))
            assert here["badge"] == "you are here", here
            p.page.wait_for_timeout(1500)
            shot(p.g, f"page-{name}")

            def seen():
                leave(me.g)
                return next(x for x in opened(me)["cards"] if x["url"].endswith(path))["badge"] == badge
            until(me.g, seen, f"the smp's page says {badge} for {path}", 40)
            if name == "fps":
                shot(me.g, "page-playing")
            leave(me.g)
        finally:
            ctx.close()


def test_an_older_server_still_gets_cards(qol, me):
    qol.con.test("state", "link-cards", "bare")
    try:
        opened(me)
        until(me.g, lambda: all(x["line"] == "" or "(" not in x["title"] for x in page(me.g)["cards"]) and page(me.g)["cards"][0]["picture"] == 2, "bare cards")
        c = page(me.g)
        links = qol.con.test("state", "server-links")["links"]
        assert [x["url"] for x in c["cards"]] == [x["url"] for x in links]
        s0 = next(x for x in c["cards"] if x["url"].endswith("/season0/"))
        assert (s0["title"], s0["line"]) == ("season 0", "last year's world"), s0
        shot(me.g, "page-bare")
        me.click(middle(me, c["cards"][0]))
        asks(me, c["cards"][0]["url"])
    finally:
        qol.con.test("state", "link-cards", "full")


@pytest.mark.parametrize("where", ["open", "draw"])
def test_when_it_fails_the_plain_list_opens(qol, me, where):
    """(Last: from then on this page load keeps to vanilla's list; the second case starts the game again.)"""
    leave(me.g)
    if where == "draw":
        me.g.in_world = False
        me.g.open()
        me.g.wait_until(lambda: me.g.in_world, "in the world again", 240000)
        me.page.wait_for_timeout(2500)
    me.g.js("w => { window.__smpLinksFail = w; }", where)
    pause(me.g)
    for again in range(2):
        w = find(me, lambda s: s.startswith("server links") and s != "server links")   # the button, not the title of the list just left
        me.click(me.gui_xy(w["x"] + w["w"] / 2, w["y"] + w["h"] / 2))
        until(me.g, lambda: "Dialog" in top(me.g), "vanilla's list")
        w = find(me, lambda s: s == "kitpvp arena")
        if again:
            me.click(me.gui_xy(w["x"] + w["w"] / 2, w["y"] + w["h"] / 2))
            asks(me, "https://play.smp.cuzzilla.fun:8443/kitpvp/")
        else:
            shot(me.g, f"plain-{where}")
            me.page.keyboard.press("Escape")
            until(me.g, lambda: top(me.g) == "PauseScreen", "the pause menu")
