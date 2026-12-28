"""Our own two resource packs (smp-guns.zip: guns and cars, smp-icons.zip: the signs in texts and on buttons) are always on
and always on top (owner 2026-12-28: they could be switched off in the Resource Packs menu until the next page load).
SmpPacks "forced packs". What counts is what the game says it loads, in that order: "Reloading ResourceManager: a, b, c".

  SMP_GPU=1 SMP_SITE=<built site, test packs or real ones> tools/heavy.sh .venv/bin/python -m pytest -q test_forced_packs.py
"""
import io
import json
import os
from pathlib import Path
from types import SimpleNamespace

import numpy as np
import pytest
from PIL import Image

from conftest import SITE, Game
from fingers import Finger
from qol.test_gamepad import STUB, Pad
from test_lockdown import IDB_KEYS_JS

OURS = ["file/smp-guns.zip", "file/smp-icons.zip"]                       # in this order, at the end = on top
PLAYERS = [e["file"] for e in json.loads((SITE / "smp-packs/manifest.json").read_text())["resourcepacks"] if e["file"] != "smp-guns.zip"]
TEST_PACKS = PLAYERS == ["SMP-Test-Resources.zip"]                      # made for another version: the game asks, and keeps a second list
SHOTS = Path(os.environ.get("SMP_SHOTS", Path(__file__).parent / "stack" / "shots"))
VIEW = {"width": 1280, "height": 720}                                   # GUI scale 3: 427 x 240
S = 3
LEFT, RIGHT = 427 // 2 - 15 - 200, 427 // 2 + 15                        # the two lists' x, 200 wide

# From the FAIL_FROM-th resource load on, FAILS loads in a row can't make a texture: they fail like a broken pack's.
BREAK = """(() => { const F = window.__breakLoads = {next: 0, on: false, said: 0}; const log = console.log, info = console.info;
  const see = (a) => { if (String(a[0]).includes('Reloading ResourceManager')) { F.said++; F.on = F.next > 0; if (F.on) F.next--; }
                       if (String(a[0]).includes('Resource reload finished')) F.on = false; };
  console.log = function () { see(arguments); return log.apply(this, arguments); };
  console.info = function () { see(arguments); return info.apply(this, arguments); };
  const P = WebGL2RenderingContext.prototype, t = P.texStorage2D, i = P.texImage2D;
  P.texStorage2D = function () { if (F.on) { F.hit = (F.hit || 0) + 1; throw new Error('test: no texture'); } return t.apply(this, arguments); };
  P.texImage2D = function () { if (F.on) { F.hit = (F.hit || 0) + 1; throw new Error('test: no texture'); } return i.apply(this, arguments); }; })();"""


def loads(g) -> list:
    return [c.split("Reloading ResourceManager: ", 1)[1].strip().split(", ") for c in g.console if "Reloading ResourceManager: " in c]


def written(g) -> list:
    o = g.js("() => localStorage.getItem('mc:/options.txt') || ''")
    return json.loads(next(l for l in o.splitlines() if l.startswith("resourcePacks:")).split(":", 1)[1])


def boot(ctx, base) -> Game:
    g = Game(ctx.new_page(), base).open()
    g.wait_screen(lambda s: s == "SmpScreen")
    g.wait_until(lambda: any("Resource reload finished" in c for c in g.console), "the first load")
    return g


def stored(g):
    g.wait_until(lambda: all(any(f"[smp] installed resourcepacks/{f}" in c for c in g.console) for f in PLAYERS), "every pack stored")


def press(g, x, y, want, touch=None):
    """Press until that screen is there (the start screen changes under the pointer while it looks for the server)."""
    for _ in range(12):
        if g.screens[-1] == want:
            return
        touch(x, y) if touch else g.page.mouse.click(x, y)
        for _ in range(8):
            g.page.wait_for_timeout(150)
            if g.screens[-1] == want:
                g.page.wait_for_timeout(500)
                return
    raise AssertionError(f"no {want}: {g.screens[-8:]}")


def pack_menu(g, touch=None):
    if g.screens[-1] != "OptionsScreen":
        press(g, 640, 533, "OptionsScreen", touch)
    press(g, 400, 518, "PackSelectionScreen", touch)


def done(g, touch=None):
    press(g, *DONE, "OptionsScreen", touch)
    g.page.wait_for_timeout(1500)
    g.wait_until(lambda: not g.overlay, "loaded")


def switch_own_on(g):
    """The player's own pack, by its picture. The test packs' one is for another version: the game asks first."""
    search(g, PLAYERS[-1][:8])
    g.page.mouse.click((LEFT + 2 + 16) * S, row(0) * S)
    g.page.wait_for_timeout(500)
    if g.screens[-1] == "ConfirmScreen":
        g.page.keyboard.press("Tab")
        g.page.keyboard.press("Enter")                                     # Yes
        g.wait_until(lambda: g.screens[-1] == "PackSelectionScreen", "back in the menu")
        g.page.wait_for_timeout(500)


def row(n):
    """The middle of row n's picture (GUI pixels down): the title row is 13 high, every pack 36."""
    return TOP + 13 + 36 * n + 18


TOP, DONE = 50, ((427 // 2 + 4 + 75) * S, (240 - 16) * S)


def white(g, x0) -> int:
    """How many pixels of pure white (pack names) one list shows, below its title."""
    im = np.asarray(Image.open(io.BytesIO(g.page.screenshot())).convert("RGB"))
    a = im[(TOP + 14) * S:(240 - 34) * S, (x0 + 34) * S:(x0 + 196) * S]
    return int((a.min(axis=2) >= 252).sum())


def search(g, text, touch=None):
    x, y = 640, 41 * S
    touch(x, y) if touch else g.page.mouse.click(x, y)
    g.page.keyboard.press("Control+A")
    g.page.keyboard.press("Backspace")
    g.page.keyboard.type(text)
    g.page.wait_for_timeout(500)


def shot(g, name):
    SHOTS.mkdir(parents=True, exist_ok=True)
    g.page.screenshot(path=str(SHOTS / f"{name}.png"))


def switch_everything_off(g, how, touch=None):
    if how == "keyboard":
        for _ in range(10):                                               # every place Tab and the arrows get to: Enter, and moving
            g.page.keyboard.press("Tab")
            for _ in range(4):
                g.page.keyboard.press("ArrowDown")
                g.page.keyboard.press("Shift+ArrowDown")
                if g.screens[-1] != "PackSelectionScreen":
                    return
        for _ in range(2):                                                # a row in hand: Enter switches it (a second Enter: back on)
            g.page.mouse.click((RIGHT + 60) * S, row(0) * S)
            g.page.wait_for_timeout(200)
            g.page.keyboard.press("Enter")
            g.page.wait_for_timeout(300)
            if g.screens[-1] != "PackSelectionScreen":
                return
        return
    for n in (0, 0, 0, 1, 1, 2):
        x, y = (RIGHT + 2 + 6) * S, row(n) * S
        touch(x, y) if touch else g.page.mouse.move(x, y)
        g.page.wait_for_timeout(120)
        touch(x, y) if touch else g.page.mouse.click(x, y)
        g.page.wait_for_timeout(250)


@pytest.mark.parametrize("how", ["mouse", "touch", "keyboard", "controller"])
def test_the_menu_cant_switch_them_off(browser, server, how):
    ctx = browser.new_context(viewport=VIEW, has_touch=how == "touch")
    try:
        g = boot(ctx, server)
        stored(g)
        f = Finger(g) if how == "touch" else None
        tap = (lambda x, y: (f.start(1, x, y), g.page.wait_for_timeout(60), f.end(1))) if f else None
        assert loads(g)[-1][-2:] == OURS, loads(g)
        pack_menu(g, tap)
        if how == "controller":                                            # its cursor, and A
            g.js(STUB)
            pad = Pad(SimpleNamespace(g=g, page=g.page))
            pad.axes(0.6, 0)
            g.page.wait_for_timeout(200)
            pad.neutral()
            g.wait_until(pad.cursor, "the controller's cursor")
            tap = lambda x, y: (pad.steer_to((x, y)), pad.tap(0))  # noqa: E731
        g.page.wait_for_timeout(500)
        shot(g, f"packs-{how}")
        switch_everything_off(g, how, tap)
        shot(g, f"packs-{how}-after")
        if g.screens[-1] == "PackSelectionScreen":
            done(g, tap)
        assert loads(g)[-1][-2:] == OURS, f"switched off by {how}: {loads(g)}"
        assert written(g)[-2:] == OURS, written(g)
    finally:
        ctx.close()


def test_the_menu_doesnt_list_them(browser, server):
    ctx = browser.new_context(viewport=VIEW)
    try:
        g = boot(ctx, server)
        stored(g)
        pack_menu(g)
        search(g, "zz-nothing")
        assert (white(g, LEFT), white(g, RIGHT)) == (0, 0), "an empty list has no white in it"
        search(g, PLAYERS[0][:8])
        assert white(g, LEFT) > 50, "one of the player's packs is found"
        for text in ("smp-icons", "smp-guns", "cuzzilla"):
            search(g, text)
            shot(g, f"packs-search-{text}")
            assert (white(g, LEFT), white(g, RIGHT)) == (0, 0), f"'{text}' finds something of ours"
        # looking and leaving loads nothing again
        search(g, "")
        n = len(loads(g))
        done(g)
        pack_menu(g)
        done(g)
        assert len(loads(g)) == n, f"Done without a change loaded everything again: {loads(g)}"
    finally:
        ctx.close()


def test_the_players_own_choice_works_below_ours_and_is_kept(browser, server):
    ctx = browser.new_context(viewport=VIEW)
    try:
        g = boot(ctx, server)
        stored(g)
        pack_menu(g)
        n = len(loads(g))
        switch_own_on(g)
        search(g, "")
        shot(g, "packs-own-choice")
        done(g)
        g.wait_until(lambda: len(loads(g)) > n and not g.overlay, "loaded with it")
        want = ["vanilla", "file/" + PLAYERS[-1], *OURS]
        assert loads(g)[-1] == want and written(g) == want, (loads(g), written(g))
        g.page.close()
        g = boot(ctx, server)                                              # remembered, in the same place, one load
        assert loads(g) == [want], loads(g)
        # and off again
        pack_menu(g)
        search(g, PLAYERS[-1][:8])
        g.page.mouse.click((RIGHT + 2 + 6) * S, row(0) * S)
        g.page.wait_for_timeout(400)
        done(g)
        g.wait_until(lambda: len(loads(g)) > 1 and not g.overlay, "loaded without it")
        assert loads(g)[-1] == ["vanilla", *OURS] == written(g), (loads(g), written(g))
    finally:
        ctx.close()


@pytest.mark.parametrize("packs", ["none", "vanilla only", "ours below", "ours by their short names", "nonsense"])
def test_editing_options_txt_changes_nothing_about_them(browser, server, packs):
    own = "file/" + PLAYERS[-1]
    line = {"none": "[]", "vanilla only": '["vanilla"]', "ours below": json.dumps([*reversed(OURS), "vanilla", own]),
            "ours by their short names": json.dumps(["smp-icons.zip", "smp-guns.zip", "vanilla", own]), "nonsense": '["vanilla",'}[packs]
    ctx = browser.new_context(viewport=VIEW)
    try:
        g = boot(ctx, server)
        stored(g)
        g.wait_until(lambda: any(k.endswith("/" + PLAYERS[-1]) for k in g.js(IDB_KEYS_JS)), "written down by the browser")   # (said before)
        g.page.close()
        p = ctx.new_page()
        p.goto(server + "/favicon.png")                                     # same origin, no game running that saves its own
        p.evaluate("""([line, other]) => { const k = 'mc:/options.txt', o = localStorage.getItem(k).split('\\n').filter(l => !/^(incompatibleR|r)esourcePacks:/.test(l));
            o.push('resourcePacks:' + line);
            if (other) o.push('incompatibleResourcePacks:' + JSON.stringify([other])); localStorage.setItem(k, o.filter(Boolean).join('\\n') + '\\n'); }""", [line, own if TEST_PACKS else None])
        p.close()
        g = boot(ctx, server)
        assert loads(g)[-1][-2:] == OURS and len(loads(g)[-1]) == len(set(loads(g)[-1])), loads(g)
        assert (own in loads(g)[-1]) == (own in line), (loads(g), [c for c in g.console if "Removed resource pack" in c or "installed" in c])
    finally:
        ctx.close()


def test_the_guns_arriving_late_with_the_menu_open(browser, server):
    """The first download fails: the game starts without the guns, they come in on the second try, here while the player is
    in the pack menu."""
    ctx = browser.new_context(viewport=VIEW)
    try:
        tries = []
        ctx.route("**/smp-guns.zip", lambda r: (tries.append(1), r.abort() if len(tries) == 1 else r.continue_()))
        g = boot(ctx, server)
        assert loads(g)[0][-1] == OURS[1] and OURS[0] not in loads(g)[0], loads(g)
        pack_menu(g)
        g.wait_until(lambda: any("[smp] installed resourcepacks/smp-guns.zip" in c for c in g.console), "the second try", 60000)
        g.wait_until(lambda: len(loads(g)) > 1 and not g.overlay, "loaded with the guns")
        switch_everything_off(g, "mouse")
        done(g)
        assert loads(g)[-1][-2:] == OURS and written(g)[-2:] == OURS, (loads(g), written(g))
    finally:
        ctx.close()


def reload_with_own_pack(g, fails):
    stored(g)
    pack_menu(g)
    switch_own_on(g)
    n = len(loads(g))
    g.js("(k) => { window.__breakLoads.next = k; }", fails)
    press(g, *DONE, "OptionsScreen")
    g.wait_until(lambda: len(loads(g)) >= n + fails + 1, f"{fails} failed loads and one more", 60000)
    g.page.wait_for_timeout(3000)
    g.wait_until(lambda: not g.overlay, "loaded")
    assert g.js("() => window.__breakLoads.hit") > 0, "the load didn't fail: nothing tested"
    return loads(g)[n:]


def test_a_failed_load_drops_the_players_packs_and_keeps_ours(browser, server):
    ctx = browser.new_context(viewport=VIEW)
    ctx.add_init_script(BREAK)
    try:
        g = boot(ctx, server)
        got = reload_with_own_pack(g, 1)
        assert got == [["vanilla", "file/" + PLAYERS[-1], *OURS], ["vanilla", *OURS]], got
        assert g.screens[-1] == "OptionsScreen", g.screens[-5:]
        assert not any("going on without them" in c for c in g.console)
        n = len(loads(g))
        pack_menu(g)
        done(g)
        assert len(loads(g)) == n, f"Done without a change loaded everything again: {loads(g)}"
    finally:
        ctx.close()


def test_when_ours_are_the_broken_ones_the_game_goes_on_without_them(browser, server):
    """Never a player who can't play because of our pack: after the second failure in a row the session runs without ours."""
    ctx = browser.new_context(viewport=VIEW)
    ctx.add_init_script(BREAK)
    try:
        g = boot(ctx, server)
        got = reload_with_own_pack(g, 2)
        assert got == [["vanilla", "file/" + PLAYERS[-1], *OURS], ["vanilla", *OURS], ["vanilla"]], got
        assert g.screens[-1] == "OptionsScreen", f"thrown out: {g.screens[-5:]}"
        assert any("going on without them" in c for c in g.console)
        g.page.close()
        g = boot(ctx, server)
        assert loads(g) == [["vanilla", *OURS]], "back with the next page load"
    finally:
        ctx.close()
