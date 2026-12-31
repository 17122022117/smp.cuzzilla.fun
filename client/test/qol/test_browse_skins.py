"""Browse skins in a real client: from the Skins screen, take one with one press, search, a name, a friend's skin with its off switch, the
controller, fingers, and what it costs a phone (skeptic W9). Mojang isn't asked: its answers lie in the gateway's cache already.
Probes (local pages only): window.__smpBrowse (SmpBrowseScreen), window.__smpSkins, __smpSkinView; __smpCarAsk = "browse" opens it.
SMP_SCHEM_SHOTS = a folder for the pictures; SMP_BROWSE_FAMOUS = a folder like <db dir>/browse/famous to show instead of the made one."""
import base64
import hashlib
import json
import os
import re
import shutil
import time
from pathlib import Path

import pytest

from qol_fixtures import PLAYERS, Driver
import stack as stack_mod
from qol.test_browse_schem import browse, keep
from qol.test_skins_library import full_skin, post, skins_screen, to_world, wait

A, B, C = (n for _, n in PLAYERS)
UID = {n: u for u, n in PLAYERS}
PHONE = (844, 390)
# the page's question about voice chat is answered already: it would lie over the cards
VOICE = "try { localStorage.setItem('smp.voice', JSON.stringify({mode: 'vad'})) } catch (e) {}"
MB = 1024 * 1024
MANY = 60                                                       # famous ones: two pages and a half to scroll through
SOMEBODY = "0f" * 16


def shot(p, name):
    path = p.screenshot("browse-" + name)
    if os.environ.get("SMP_SCHEM_SHOTS"):
        shutil.copy(path, Path(os.environ["SMP_SCHEM_SHOTS"]) / f"{name}.png")


@pytest.fixture(scope="module")
def shelves(qol):
    folder = stack_mod.STACK / "browse" / "famous"
    shutil.rmtree(folder, ignore_errors=True)
    if os.environ.get("SMP_BROWSE_FAMOUS"):
        shutil.copytree(os.environ["SMP_BROWSE_FAMOUS"], folder)
    else:
        folder.mkdir(parents=True)
        index = []
        for i in range(MANY):
            (folder / f"one{i}.png").write_bytes(full_skin((40 + i * 3, 200 - i * 3, 90, 255), (230, 220, 200, 255)))
            index.append({"id": f"one{i}", "name": f"Famous {i}", "model": "slim" if i % 2 else "classic", "line": "made for a test", "tags": ["test"]})
        (folder / "index.json").write_text(json.dumps(index))
    png = full_skin((20, 120, 220, 255), (250, 250, 250, 255))
    digest = hashlib.sha256(png).hexdigest()
    value = base64.b64encode(json.dumps({"textures": {"SKIN": {"url": f"http://textures.minecraft.net/texture/{digest}", "metadata": {"model": "slim"}}}}).encode())
    keep("mojang", "name:somebody", json.dumps({"id": SOMEBODY, "name": "Somebody"}).encode())
    keep("mojang", "nobody:nobodyatall", b"-")
    keep("mojang", f"profile:{SOMEBODY}", json.dumps({"id": SOMEBODY, "name": "Somebody", "properties": [{"name": "textures", "value": value.decode()}]}).encode())
    keep("mojang", f"skin:{digest}", png)
    yield folder
    shutil.rmtree(folder, ignore_errors=True)


@pytest.fixture
def player(qol, shelves):
    p = qol.player(A)
    to_world(p)
    post(p, "DELETE")
    yield p
    to_world(p)
    post(p, "DELETE")


def press_browse(p):
    """The button in the Skins screen's header."""
    _, _, w, _ = p.gui()
    total = min(308, w - 16)
    p.click(p.gui_xy((w - total) // 2 + total - 50, 18))
    p.g.wait_screen(lambda s: s == "SmpBrowseSkins", 8000)


def cards(p, tab, n=1):
    """On this tab, its cards there."""
    x, y, w, h = next(t["box"] for t in wait(lambda: browse(p).get("tabs"), "the browse screen") if t["id"] == tab)
    if browse(p)["tab"] != tab:
        p.click(p.gui_xy(x + w // 2, y + h // 2))
    return wait(lambda: (b := browse(p))["tab"] == tab and b["state"] == "cards" and len(b["cards"]) >= n and b["cards"], f"cards under {tab}: {browse(p)}")


def middle(box):
    x, y, w, h = box
    return x + w // 2, y + h // 2


def worn(p):
    """What everybody gets for this player's skin."""
    return p.g.js("""async () => { const m = await fetch('/browse/skins/list?tab=friends&q=&page=0').then(r => r.json());
        return m.cards.filter(c => c.badge === 'you').map(c => c.model)[0] || null; }""")


def copying(p, on):
    assert p.g.js("""async on => (await fetch('/browse/skins/copy', { method: 'POST', credentials: 'same-origin',
        headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ copy: on }) })).status""", on) == 200


def test_from_the_skins_screen_to_wearing_one(player):
    p = player
    before = skins_screen(p)["files"]
    shot(p, "skins-screen")
    press_browse(p)
    first = cards(p, "famous", 4)[0]
    wait(lambda: browse(p)["textures"] >= 4, f"their skins arrive: {browse(p)}")
    time.sleep(1.5)
    shot(p, "famous")
    p.click(p.gui_xy(*middle(first["button"])))
    wait(lambda: f"wearing {first['title']}" in browse(p)["toast"], f"{browse(p)['toast']}")
    assert worn(p) in ("slim", "classic")
    p.close_screen()
    p.g.wait_screen(lambda s: s == "SmpSkinScreen", 8000)
    to_world(p)
    got = skins_screen(p)
    assert len(got["files"]) == len(before) + 1 and got["worn"] in set(got["files"]) - set(before), f"in the list and marked worn: {before} {got}"


def test_look_at_it_large_and_only_keep_it(player):
    p = player
    before = skins_screen(p)["files"]
    press_browse(p)
    ours = cards(p, "ours", 8)
    time.sleep(1.5)
    shot(p, "ours")
    x, y, w, h = ours[0]["box"]
    p.click(p.gui_xy(x + w // 2, y + h // 3))
    p.g.wait_screen(lambda s: s == "Large", 8000)
    time.sleep(1.2)
    shot(p, "large")
    _, _, gw, gh = p.gui()
    p.click(p.gui_xy(gw // 2, gh - 18))                         # "Only to my list", the middle one
    p.g.wait_screen(lambda s: s == "SmpBrowseSkins", 8000)
    wait(lambda: "in your list" in browse(p)["toast"], f"{browse(p)['toast']}")
    assert worn(p) is None, "not put on"
    to_world(p)
    assert len(skins_screen(p)["files"]) == len(before) + 1


def test_search_and_any_name(player):
    p = player
    skins_screen(p)
    press_browse(p)
    cards(p, "ours", 8)
    x, y, w, h = browse(p)["search"]
    p.click(p.gui_xy(x + w // 2, y + h // 2))
    p.page.keyboard.type("pumpkin", delay=30)
    wait(lambda: [c["title"] for c in browse(p)["cards"]] == ["Pumpkin Farmer"], f"{browse(p)}")
    x, y, w, h = next(t["box"] for t in browse(p)["tabs"] if t["id"] == "name")
    p.click(p.gui_xy(x + w // 2, y + h // 2))
    wait(lambda: browse(p)["tab"] == "name", "the tab")
    for name, there in (("NobodyAtAll", False), ("somebody", True)):
        x, y, w, h = browse(p)["search"]
        p.click(p.gui_xy(x + w // 2, y + h // 2))
        p.page.keyboard.press("Control+a")
        p.page.keyboard.type(name, delay=30)
        p.page.keyboard.press("Enter")
        if there:
            wait(lambda: [c["title"] for c in browse(p)["cards"]] == ["Somebody"], f"{browse(p)}")
        else:
            wait(lambda: "Nobody is called" in browse(p)["note"], f"{browse(p)}")
    time.sleep(1)
    shot(p, "name")


def test_a_friends_skin_until_they_switch_it_off(qol, player):
    p, b = player, qol.player(B)
    to_world(b)
    assert post(b, "POST", full_skin((90, 30, 160, 255), (240, 200, 60, 255)), "slim") == 200
    try:
        copying(b, True)
        skins_screen(p)
        press_browse(p)
        theirs = next(c for c in cards(p, "friends") if c["title"] == B)
        copying(b, False)                                       # while it is on the other's screen
        p.click(p.gui_xy(*middle(theirs["button"])))
        wait(lambda: all(c["title"] != B for c in browse(p)["cards"]), f"the card goes: {browse(p)}")
        assert worn(p) is None, "and wasn't put on"
        # the wearer's own button for it
        skins_screen(b)
        _, _, w, _ = b.gui()
        time.sleep(1)
        b.click(b.gui_xy((w - min(308, w - 16)) // 2 + 63, 18))
        wait(lambda: b.g.js("async () => (await fetch('/browse/skins/copy').then(r => r.json())).copy") is True, "on again with one press")
        shot(b, "copy-switch")
        _, _, w, h = b.gui()
        b.click(b.gui_xy(w // 2 - 104, h - 18))                 # out of their list again: the next module expects an empty one
    finally:
        copying(b, True)
        to_world(b)
        post(b, "DELETE")


def test_a_controller_picks_one(player):
    from qol.test_gamepad import STUB, Pad, A as PRESS, B as BACK
    p = player
    p.g.js(STUB)
    pad = Pad(p)
    pad.neutral()
    try:
        skins_screen(p)
        press_browse(p)
        cards(p, "famous", 4)
        pad.tap(5)                                                          # RB: the next tab
        wait(lambda: browse(p)["tab"] == "friends", f"{browse(p)}")
        pad.tap(5)
        cards(p, "ours", 8)
        pad.tap(13)                                                         # d-pad down: the first card
        wait(lambda: browse(p)["at"] == 0, f"{browse(p)}")
        pad.tap(15)
        wait(lambda: browse(p)["at"] == 1, f"{browse(p)}")
        pad.tap(PRESS)
        p.g.wait_screen(lambda s: s == "Large", 8000)
        pad.tap(BACK)
        p.g.wait_screen(lambda s: s == "SmpBrowseSkins", 5000)
        assert wait(lambda: browse(p).get("tab"), "its first frame") == "ours", "back where it was"
    finally:
        pad.neutral()
        p.g.js("() => { if (window.__smpRealPads) navigator.getGamepads = window.__smpRealPads; }")


WORK = """() => { if (!window.__work) { window.__work = []; const raf = window.requestAnimationFrame;
    window.requestAnimationFrame = f => raf.call(window, t => { const a = performance.now(); f(t); window.__work.push(performance.now() - a); }); }
  window.__work.length = 0; }"""


# every real input the page gets (keys, mouse, fingers; none a script made up), and when: without one the game itself draws 30 pictures a second
# after a minute and 10 after ten, and a frame time from then says nothing (teams/RULES.md, 12-31)
INPUTS = """(() => { window.__inputs = []; for (const t of ['keydown', 'pointerdown', 'touchstart', 'mousedown', 'mousemove', 'touchmove'])
  window.addEventListener(t, e => { if (e.isTrusted) window.__inputs.push(performance.now()); }, { capture: true, passive: true }); })()"""
LONGEST = """from => { const now = performance.now(), all = window.__inputs, before = all.filter(t => t < from), at = [before.length ? before.at(-1) : 0,
  ...all.filter(t => t >= from), now]; return Math.max(...at.slice(1).map((t, i) => t - at[i])) / 1000; }"""


def test_a_phone_and_what_it_costs(qol, shelves):
    """A phone's screen in Chromium, not a real phone. Frame work = the time the game's own code takes per frame; a phone is taken to be
    four times slower (the browser's CPU throttle is not used: qol_fixtures.slow_frames says why)."""
    from conftest import Game
    from fingers import Finger
    qol.forget(C)
    ctx = qol.browser.new_context(viewport={"width": PHONE[0], "height": PHONE[1]}, device_scale_factor=3, is_mobile=True, has_touch=True)
    try:
        ctx.add_cookies([qol.stack.cookie(UID[C])])
        ctx.add_init_script(VOICE)
        ctx.add_init_script(path=str(Path(__file__).parent / "memhook.js"))
        ctx.add_init_script(INPUTS)
        g = Game(ctx.new_page(), qol.stack.base)
        g.open()
        g.wait_until(lambda: g.in_world, f"{C} in the world")
        g.page.wait_for_timeout(4000)
        p, f, cdp = Driver(g, C, qol.con), Finger(g), ctx.new_cdp_session(g.page)

        def mem():
            g.page.wait_for_timeout(700)
            cdp.send("HeapProfiler.collectGarbage")
            return {"tex": g.js("() => window.__smpMem.texBytes") / MB, "heap": cdp.send("Runtime.getHeapUsage")["usedSize"] / MB}

        skins_screen(p)
        shot(p, "phone-skins-screen")
        start = mem()
        to_world(p)

        def work_of(do):
            """How long the game's own code takes for each frame meanwhile."""
            g.js(WORK)
            since = g.js("() => performance.now()")
            do()
            work, took = g.js("from => [window.__work.slice(), (performance.now() - from) / 1000]", since)
            parts.append({"seconds": round(took, 1), "pictures a second": round(len(work) / took), "longest without input, s": round(g.js(LONGEST, since), 1)})
            return work

        parts = []                                              # every measured stretch, in order: still, then world and scrolling in turns

        def numbers(work):
            """Half of the frames, 95 % of them, how many there were."""
            work = sorted(work)
            return {"p50": round(work[len(work) // 2], 2), "p95": round(work[int(len(work) * .95)], 2), "frames": len(work)}

        skins_screen(p)
        _, _, w, h = p.gui()
        total = min(308, w - 16)
        f.tap(*p.gui_xy((w - total) // 2 + total - 50, 18))
        g.wait_screen(lambda s: s == "SmpBrowseSkins", 8000)
        cards(p, "famous", 4)
        wait(lambda: browse(p)["textures"] >= 3, f"{browse(p)}")
        g.page.wait_for_timeout(1500)
        shot(p, "phone-famous")
        opened = mem()
        still = numbers(work_of(lambda: g.page.wait_for_timeout(5000)))
        top, bottom = browse(p)["view"]
        seen = []

        def flick():                                            # a finger flicks down through all of it
            for _ in range(14):
                f.start(0, *p.gui_xy(w // 2, bottom - 12))
                f.move(0, *p.gui_xy(w // 2, top + 10), steps=8, ms=160)
                f.end(0)
                g.page.wait_for_timeout(350)
                seen.append(browse(p)["textures"])
                assert "Press Wear" not in browse(p)["toast"], "the first-time hint goes with the first scroll"

        flick()
        b = browse(p)
        assert b["y"] > 0 and b["at"] == -1, f"it scrolled and nothing opened: {b}"
        if not os.environ.get("SMP_BROWSE_FAMOUS"):
            assert len(b["cards"]) == MANY, f"the next pages came by themselves: {len(b['cards'])}"
        shot(p, "phone-scrolled")
        far = mem()
        x, y, cw, ch = next(c["box"] for c in b["cards"] if top + 8 < c["box"][1] + c["box"][3] // 3 < bottom - 8)   # its picture is in sight
        f.tap(*p.gui_xy(x + cw // 2, y + ch // 3))
        g.wait_screen(lambda s: s == "Large", 8000)
        g.page.wait_for_timeout(1000)
        shot(p, "phone-large")
        to_world(p)
        alone, moving, rounds = [], [], []                      # the world without Browse and Browse while it scrolls, in turns: the same PC for both
        for _ in range(4):
            g.page.wait_for_timeout(1000)
            a = work_of(lambda: g.page.wait_for_timeout(5000))
            g.js("() => { window.__smpCarAsk = 'browse'; }")
            g.wait_screen(lambda s: s == "SmpBrowseSkins", 8000)
            cards(p, "famous", 4)
            y = browse(p)["y"]
            m = work_of(flick)
            assert browse(p)["y"] > y, f"it really scrolled: {browse(p)}"
            to_world(p)
            alone += a
            moving += m
            rounds.append([numbers(a), numbers(m)])
        world, scrolling = numbers(alone), numbers(moving)
        for _ in range(20):
            g.js("() => { window.__smpCarAsk = 'browse'; }")
            g.wait_screen(lambda s: s == "SmpBrowseSkins", 8000)
            g.page.wait_for_timeout(300)
            to_world(p)
        skins_screen(p)
        closed = mem()
        line = {"start": start, "opened": opened, "scrolled": far, "closed 20x": closed, "textures at once": max(seen),
                "the game takes it for a phone": g.js(IS_PHONE), "frame work ms": {"world": world, "open": still, "scrolling": scrolling}, "in turns [world, scrolling]": rounds}
        print("W9", json.dumps(line))
        print("W9 parts", json.dumps(parts))
        if os.environ.get("SMP_SCHEM_SHOTS"):
            (Path(os.environ["SMP_SCHEM_SHOTS"]) / "w9-skins.json").write_text(json.dumps(line, indent=1))
        assert all(q["longest without input, s"] < 30 for q in parts), f"the game slows down by itself without input: {parts}"
        assert max(opened["tex"], far["tex"]) - start["tex"] <= 20, line
        assert closed["tex"] - start["tex"] <= 5 and closed["heap"] - start["heap"] <= 5, line
        assert (scrolling["p95"] - world["p95"]) * 4 <= 4, f"what Browse adds to the world's own frame: {line}"
        assert scrolling["p95"] * 4 <= 33, f"the world alone: {world['p95'] * 4:.1f}. {line}"
        to_world(p)
    finally:
        ctx.close()
        qol.forget(C)


# the game's next frame waits as long as the test wants: what fingers do meanwhile lies between two frames, as on a slow phone
FRAMES = """() => { const raf = window.requestAnimationFrame, held = []; let hold = false;
  window.requestAnimationFrame = f => hold ? held.push(f) : raf.call(window, f);
  window.__hold = on => { hold = on; if (!on) { held.splice(0).forEach(f => raf.call(window, f)); } }; }"""


def test_a_flick_between_two_frames_is_no_tap(qol, shelves):
    """The game hands on a finger's way once a frame, but its lifting at once: a flick that fits between two frames came as a press on the
    spot and opened the card under the finger. And scrolling on a phone moves the finished skins, it doesn't draw them again."""
    from conftest import Game
    from fingers import Finger
    qol.forget(C)
    ctx = qol.browser.new_context(viewport={"width": PHONE[0], "height": PHONE[1]}, device_scale_factor=3, is_mobile=True, has_touch=True)
    try:
        ctx.add_cookies([qol.stack.cookie(UID[C])])
        ctx.add_init_script(VOICE)
        g = Game(ctx.new_page(), qol.stack.base)
        g.open()
        g.wait_until(lambda: g.in_world, f"{C} in the world")
        p, f = Driver(g, C, qol.con), Finger(g)
        g.js("() => { window.__smpCarAsk = 'browse'; }")
        g.wait_screen(lambda s: s == "SmpBrowseSkins", 8000)
        cards(p, "famous", 4)
        g.page.wait_for_timeout(2500)
        g.js(FRAMES)
        x, y, w, h = browse(p)["cards"][0]["box"]
        for i in range(6):
            before = browse(p)["y"]
            down = i % 2 == 0                                   # down the page and up again, always on a card
            y0, y1 = (y + h - 40, y + 20) if down else (y + 20, y + h - 40)
            g.js("() => window.__hold(true)")
            f.start(0, *p.gui_xy(x + w // 2, y0))
            f.move(0, *p.gui_xy(x + w // 2, y1), steps=4, ms=80)
            f.end(0)
            g.js("() => window.__hold(false)")
            g.page.wait_for_timeout(900)
            assert g.screens[-1] == "SmpBrowseSkins", f"flick {i} opened {g.screens[-1]}"
            now = browse(p)["y"]
            assert (now - before) * (1 if down else -1) > 10, f"flick {i} scrolled: {before} -> {now}"
        g.page.wait_for_timeout(1500)
        a = browse(p)
        g.page.wait_for_timeout(1000)
        b = browse(p)
        frames = g.js("() => new Promise(r => { let n = 0; const t = performance.now(), f = () => { n++; performance.now() - t < 1000 ? requestAnimationFrame(f) : r(n); }; requestAnimationFrame(f); })")
        assert b["drawn"] - a["drawn"] <= 1.6 * frames, f"at rest at most the pointed-at skin is drawn: {b['drawn'] - a['drawn']} in a second of {frames} frames"
        f.tap(*p.gui_xy(x + w // 2, y + h // 3))                # and a tap is still a tap
        g.wait_screen(lambda s: s == "Large", 8000)
        to_world(p)
    finally:
        ctx.close()
        qol.forget(C)


def test_a_kept_skin_is_drawn_again_when_it_must_be(qol, shelves):
    """On a phone's screen a finished skin stays (SmpSkinShelf). It has to be drawn again when its file comes late, when it stops being the
    chosen one (it stands as before again) and when the window gets another size (skeptic WEIGHT)."""
    import io
    from PIL import Image, ImageChops
    from conftest import Game
    qol.forget(C)
    ctx = qol.browser.new_context(viewport={"width": PHONE[0], "height": PHONE[1]}, device_scale_factor=2, is_mobile=True, has_touch=True)
    try:
        ctx.add_cookies([qol.stack.cookie(UID[C])])
        ctx.add_init_script(VOICE)
        g = Game(ctx.new_page(), qol.stack.base)
        g.open()
        g.wait_until(lambda: g.in_world, f"{C} in the world")
        p = Driver(g, C, qol.con)
        seen, late, wait_for_it = [], [], [True]
        g.page.route("**/browse/skins/file/**", lambda r: late.append(r) if wait_for_it[0] else r.continue_())
        g.js("() => { window.__smpCarAsk = 'browse'; }")
        g.wait_screen(lambda s: s == "SmpBrowseSkins", 8000)
        cards(p, "famous", 4)
        wait(lambda: late, "the skins are asked for")
        g.page.wait_for_timeout(1000)

        def look(i):
            """The upper half of a card's picture, inside its frame (the ground behind it is the same everywhere)."""
            x, y, w, h = browse(p)["cards"][i]["box"]
            (x0, y0), (x1, y1) = p.gui_xy(x + 4, y + 4), p.gui_xy(x + w - 4, y + h // 2)
            seen.append(shot(p, f"kept-{len(seen)}"))             # (the whole screen, to see what was compared)
            return Image.open(io.BytesIO(g.page.screenshot(clip={"x": x0, "y": y0, "width": x1 - x0, "height": y1 - y0}))).convert("RGB")

        def differ(a, b):
            """How much of the picture has another colour (not only another brightness: a brown skin on the dark ground is as dark as that)."""
            red, green, blue = ImageChops.difference(a, b).split()
            d = ImageChops.lighter(ImageChops.lighter(red, green), blue).point(lambda v: 255 if v > 24 else 0)
            return d.histogram()[255] / (d.width * d.height)

        empty, none = look(1), browse(p)["drawn"]
        wait_for_it[0] = False
        for r in list(late):
            r.continue_()
        wait(lambda: browse(p)["textures"] >= 4, f"{browse(p)}")
        g.page.wait_for_timeout(2500)
        still = look(1)
        assert browse(p)["drawn"] > none and differ(empty, still) > .1, f"it came late and is there: {none} drawn, now {browse(p)}, {differ(empty, still)}"
        g.page.keyboard.press("ArrowRight")
        g.page.keyboard.press("ArrowRight")
        wait(lambda: browse(p)["at"] == 1, f"{browse(p)}")
        g.page.wait_for_timeout(5000)
        assert differ(still, look(1)) > .05, "the chosen one turns"
        g.page.keyboard.press("ArrowRight")
        wait(lambda: browse(p)["at"] == 2, f"{browse(p)}")
        g.page.wait_for_timeout(500)
        assert differ(still, look(1)) < .01, "not chosen any more: it stands as before"
        g.page.set_viewport_size({"width": 740, "height": 360})
        g.page.wait_for_timeout(2500)
        shot(p, "phone-resized")
        assert browse(p)["size"] and len(set(look(1).getdata())) > 20, "another window: the skins are there again"
        to_world(p)
    finally:
        ctx.close()
        qol.forget(C)


# the game's own question whether this is a phone (SmpHeavy.mobile), word for word
IS_PHONE = """() => /iPhone|iPad|iPod|Android|Mobile/.test(navigator.userAgent) || (/Macintosh/.test(navigator.userAgent) && navigator.maxTouchPoints > 1)
  || (matchMedia('(pointer: coarse)').matches && !matchMedia('(hover: hover)').matches)"""
ANDROID = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Mobile Safari/537.36"


def names():
    """What each function of the site is called: SMP_NAMES = the file wasm_names.py made right after the build (the site has no names in it)."""
    f = os.environ.get("SMP_NAMES")
    return json.loads(Path(f).read_text()) if f else {}


def spent(profile, frames):
    """A CPU profile as milliseconds per frame: for each function with all it calls ("all"), and by itself ("self")."""
    nodes = {n["id"]: n for n in profile["nodes"]}
    own = dict.fromkeys(nodes, 0)
    for i, us in zip(profile["samples"], profile["timeDeltas"]):
        own[i] += us
    alls, selfs = {}, {}

    def walk(i, above):
        name, total = nodes[i]["callFrame"]["functionName"] or "(no name)", own[i]
        selfs[name] = selfs.get(name, 0) + own[i]
        for c in nodes[i].get("children", []):
            total += walk(c, above | {name})
        if name not in above:                                   # (a function that calls itself counts once)
            alls[name] = alls.get(name, 0) + total
        return total

    import sys
    sys.setrecursionlimit(20000)
    walk(profile["nodes"][0]["id"], frozenset())
    ms = lambda d: {k: round(v / 1000 / frames, 3) for k, v in sorted(d.items(), key=lambda kv: -kv[1]) if v / 1000 / frames >= .004}
    return {"frames": frames, "all": ms(alls), "self": ms(selfs)}


@pytest.mark.skipif(not (os.environ.get("SMP_SCHEM_SHOTS") and os.environ.get("SMP_NAMES")), reason="a measurement, not a check: SMP_SCHEM_SHOTS = the folder for its numbers, SMP_NAMES")
@pytest.mark.parametrize("agent", ["no-name", "phone"])
def test_where_a_frames_time_goes(qol, shelves, agent):
    """The world alone and Browse while it scrolls on a phone's screen, function by function. Touch without a mouse is a phone for the game
    even without a phone's name (SmpHeavy.mobile): both runs should say so, and only the chosen skin turns."""
    from conftest import Game
    from fingers import Finger
    qol.forget(C)
    ctx = qol.browser.new_context(viewport={"width": PHONE[0], "height": PHONE[1]}, device_scale_factor=3, is_mobile=True, has_touch=True,
                                  **({"user_agent": ANDROID} if agent == "phone" else {}))
    try:
        ctx.add_cookies([qol.stack.cookie(UID[C])])
        ctx.add_init_script(VOICE)
        g = Game(ctx.new_page(), qol.stack.base)
        g.open()
        g.wait_until(lambda: g.in_world, f"{C} in the world")
        g.page.wait_for_timeout(4000)
        p, f, cdp = Driver(g, C, qol.con), Finger(g), ctx.new_cdp_session(g.page)
        cdp.send("Profiler.enable")
        cdp.send("Profiler.setSamplingInterval", {"interval": 200})

        def profile(do):
            g.js(WORK)
            cdp.send("Profiler.start")
            do()
            got = cdp.send("Profiler.stop")["profile"]
            for n in got["nodes"]:                              # "wasm-function[123]"
                at = re.fullmatch(r".*wasm-function\[(\d+)\]", n["callFrame"]["functionName"])
                if at:
                    n["callFrame"]["functionName"] = called.get(at[1], n["callFrame"]["functionName"])
            return spent(got, max(1, len(g.js("() => window.__work"))))

        called = names()
        out = {"the game takes it for a phone": g.js(IS_PHONE), "world": profile(lambda: g.page.wait_for_timeout(8000))}
        g.js("() => { window.__smpCarAsk = 'browse'; }")
        g.wait_screen(lambda s: s == "SmpBrowseSkins", 8000)
        cards(p, "famous", 4)
        g.page.wait_for_timeout(1500)
        _, _, w, _ = p.gui()
        top, bottom = browse(p)["view"]

        def flick():
            for _ in range(14):
                f.start(0, *p.gui_xy(w // 2, bottom - 12))
                f.move(0, *p.gui_xy(w // 2, top + 10), steps=8, ms=160)
                f.end(0)
                g.page.wait_for_timeout(350)

        out["scrolling"] = profile(flick)
        assert browse(p)["y"] > 0, f"it really scrolled: {browse(p)}"
        shot(p, f"profile-{agent}")
        (Path(os.environ["SMP_SCHEM_SHOTS"]) / f"profile-{agent}.json").write_text(json.dumps(out, indent=1))
        assert any("SmpBrowse" in k for k in out["scrolling"]["all"]), f"{len(called)} names, but: {list(out['scrolling']['all'])[:20]}"
        to_world(p)
    finally:
        ctx.close()
        qol.forget(C)
