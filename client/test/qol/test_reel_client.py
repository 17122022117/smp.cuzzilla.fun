"""The lucky block reel on screen (overlay SmpReel): what it looks like, how it moves, how it is skipped and switched off.

The movement is measured, not looked at: on local pages the client logs every frame's position and every tick
(window.__smpReelLog), and that is compared with the formula the server's core/LuckyReel has (LuckyReelTest compares that
one with the measured real thing). Curves and pictures go to webcraft-sites/wave1-notes/reel-pictures/.
"""
import json
import shutil
import time

import pytest
from PIL import Image

from fingers import Finger
from qol.test_gamepad import DOWN, STUB, Pad
from qol_fixtures import GROUND, PLAYERS
from workdir import WORKDIR

X, Z = 4200, 1900
ME, PHONE = "smptester", "smpthird"
PICS = WORKDIR / "webcraft-sites" / "wave1-notes" / "reel-pictures"
MS = 5000


def hud(p):
    s = p.g.js("() => window.__smpHud || null")
    return json.loads(s) if s else {}


def st(p):
    return hud(p).get("reel", {})


def wait(p, cond, what, timeout=10.0):
    end = time.time() + timeout
    while not (v := cond()):
        assert time.time() < end, f"{what}: {st(p)}"
        p.page.wait_for_timeout(50)
    return v


def cmd(p, c):
    p.g.js("(c) => { window.__smpHudCmd = c; }", c)
    p.page.wait_for_timeout(300)


def pic(p, name):
    PICS.mkdir(parents=True, exist_ok=True)
    path = p.screenshot(f"reel-{name}")
    shutil.copy(path, PICS / f"{name}.png")
    return path


_n = [0]


def spot(qol, name):
    """A fresh lucky block, the player 3 west of it looking at it."""
    _n[0] += 1
    bx, bz = X + 32 * _n[0], Z
    qol.scene.clear_area(bx, bz, r=8)
    qol.con.test("state", "lucky-place", f"{bx} {GROUND} {bz}")
    qol.con.run(f"gamemode survival {name}")
    qol.con.run(f"effect clear {name}")
    qol.scene.clear_inv(name)
    qol.scene.tp(name, bx - 2.5, GROUND, bz + 0.5, facing=(bx + 0.5, GROUND + 0.5, bz + 0.5))
    time.sleep(1)
    return bx, GROUND, bz


def roll(qol, p, pick, at=None):
    """Opens a lucky block (the server's own break path); returns when the strip is up."""
    at = at or spot(qol, p.name)
    p.g.js("() => { window.__smpReelLog = null; }")
    qol.con.test("state", "lucky-next", pick)
    mark = qol.con.mark
    r = qol.con.test("break", p.name, *at)
    assert r["broke"] and r["before"] == "yellow_wool", r
    wait(p, lambda: st(p).get("phase") == "strip", "the strip", 4)
    return mark


def log(p):
    return json.loads(wait(p, lambda: p.g.js("() => window.__smpReelLog || null"), "the end of the strip", 12))


def opened(qol, p, mark, timeout=12):
    return wait(p, lambda: [l for l in qol.con.logs("SMPLUCKY", mark) if l["event"] == "opened"], "opened", timeout)[0]


@pytest.fixture
def me(qol):
    p = qol.player(ME)
    qol.con.test("reset", "lucky")
    p.close_any_screen()
    cmd(p, "reel on")
    yield p
    qol.con.run("kill @e[type=minecraft:tnt]")
    qol.con.run(f"effect clear {p.name}")
    qol.con.test("state", "respawn", p.name)
    p.close_any_screen()
    qol.con.test("reset", "lucky")


@pytest.fixture(scope="module")
def phone(qol):
    from conftest import Game
    from qol_fixtures import Driver
    qol.forget(PHONE)
    ctx = qol.browser.new_context(viewport={"width": 844, "height": 390}, is_mobile=True, has_touch=True)
    ctx.add_cookies([qol.stack.cookie(next(u for u, n in PLAYERS if n == PHONE))])
    g = Game(ctx.new_page(), qol.stack.base)
    g.open()
    g.wait_until(lambda: g.in_world, f"{PHONE} in the world")
    g.page.wait_for_timeout(2500)
    g.wait_until(lambda: g.js("() => !!document.getElementById('smp-voice-choice')"), "the voice choice", 10000)
    r = g.js("""() => { const b = document.querySelector('#smp-voice-choice [data-mode=vad]').getBoundingClientRect();
        return [b.left + b.width / 2, b.top + b.height / 2]; }""")
    g.page.touchscreen.tap(r[0], r[1])
    p = Driver(g, PHONE, qol.con)
    yield p
    ctx.close()


def box_px(p):
    """The strip's box on the page, CSS px."""
    b = [float(v) for v in wait(p, lambda: p.g.js("() => window.__smpReelBox || ''"), "its box").split(",")]
    r = p.g.js("() => { const r = document.getElementById('game_frame').getBoundingClientRect(); return [r.left, r.top, r.width, r.height]; }")
    return [r[0] + b[0] * r[2] / 1000, r[1] + b[1] * r[3] / 1000, r[0] + b[2] * r[2] / 1000, r[1] + b[3] * r[3] / 1000]


# ------------------------------------------------------------------ how it moves

def test_every_frame_is_on_the_curve_and_every_item_ticks_once(qol, me):
    p = me
    p.grab()                                             # (a click on the page: browsers allow sound from then on)
    p.g.js("""() => { if (window.__starts) return; window.__starts = [];
        const s = AudioBufferSourceNode.prototype.start;
        AudioBufferSourceNode.prototype.start = function () { window.__starts.push(performance.now()); return s.apply(this, arguments); }; }""")
    at = spot(qol, p.name)
    p.page.wait_for_timeout(1000)
    p.g.js("() => { window.__starts.length = 0; }")
    mark = roll(qol, p, "diamonds", at)
    pic(p, "desktop-fast")
    l = log(p)
    heard = p.g.js("() => window.__starts.length")
    assert heard >= len(l["ticks"]) - 2, f"{heard} sounds for {len(l['ticks'])} ticks"
    opened(qol, p, mark)
    PICS.mkdir(parents=True, exist_ok=True)
    (PICS / "ours-curve.json").write_text(json.dumps(l))
    (PICS / "ours-curve.csv").write_text("ms,items\n" + "".join(f"{t},{x}\n" for t, x in l["frames"]))
    (PICS / "ours-ticks.csv").write_text("ms,item\n" + "".join(f"{t},{i}\n" for t, i in l["ticks"]))
    assert l["ms"] == MS and not l["skipped"] and MS - 1 <= l["revealed"] <= MS + 700, {k: v for k, v in l.items() if k not in ("frames", "ticks")}
    a, b = l["start"] + 0.5, l["land"] + l["slack"]
    off = [abs(x - (b - (b - a) * (1 - min(1, t / MS)) ** l["power"])) for t, x in l["frames"]]
    assert max(off) < 0.02, f"off the curve by {max(off)} items"
    xs = [x for _, x in l["frames"]]
    assert xs == sorted(xs) and len(xs) > 60 and l["land"] + 0.1 <= xs[-1] <= l["land"] + 0.9, (len(xs), xs[-1])
    assert [i for _, i in l["ticks"]] == list(range(l["start"] + 1, l["land"] + 1)), "one tick per item, none twice"
    gap = max(t2 - t1 for (t1, _), (t2, _) in zip(l["frames"], l["frames"][1:]))
    for t, i in l["ticks"]:
        due = MS * (1 - ((b - i) / (b - a)) ** (1 / l["power"]))
        assert -2 <= t - due <= gap + 2, f"item {i} ticked at {t}, due {due:.0f} (longest frame {gap} ms)"


def colours(path, box, want, tol=26):
    """How many pixels of the box are close to the colour."""
    im = Image.open(path).convert("RGB")
    return sum(1 for px in im.crop([int(v) for v in box]).getdata() if all(abs(a - b) <= tol for a, b in zip(px, want)))


@pytest.mark.parametrize("pick, tier, rgb", [("coal", "TRAP", (0xC0, 0x50, 0x4D)), ("metals", "COMMON", (0xB0, 0xC3, 0xD9)),
                                             ("pearls", "UNCOMMON", (0x4B, 0x69, 0xFF)), ("diamonds", "RARE", (0x88, 0x47, 0xFF)),
                                             ("tool", "EPIC", (0xD3, 0x2C, 0xE6)), ("netherite", "JACKPOT", (0xFF, 0xD7, 0x00))])
def test_the_reveal_in_every_rarity(qol, me, pick, tier, rgb):
    p = me
    mark = roll(qol, p, pick)
    p.page.wait_for_timeout(2200)
    strip = pic(p, f"desktop-{tier.lower()}-slow")
    b = box_px(p)
    assert colours(strip, b, (0x4A, 0x4F, 0x56), 12) > 200, "no tiles on the picture"
    log(p)
    p.page.wait_for_timeout(900)
    assert st(p)["phase"] == "card" and st(p)["tier"] == tier and st(p)["name"], st(p)
    card = pic(p, f"desktop-{tier.lower()}-reveal")
    assert colours(card, box_px(p), rgb) > 60, f"the card isn't in the colour of {tier}"
    opened(qol, p, mark)
    wait(p, lambda: st(p)["phase"] == "none", "the card goes by itself", 5)


def test_one_second_of_it_frame_by_frame(qol, me):
    """Pictures for the review: the last two seconds and the reveal, as fast as screenshots go."""
    p = me
    mark = roll(qol, p, "totem")
    b = [int(v) for v in box_px(p)]
    clip = {"x": b[0] - 10, "y": b[1] - 10, "width": b[2] - b[0] + 20, "height": b[3] - b[1] + 20}
    out = PICS / "sequence"
    shutil.rmtree(out, ignore_errors=True)
    out.mkdir(parents=True)
    t0, n = time.time(), 0
    while time.time() - t0 < 7:
        p.page.screenshot(path=str(out / f"{int((time.time() - t0) * 1000):05d}.png"), clip=clip)
        n += 1
    assert n >= 20, n
    opened(qol, p, mark)


# ------------------------------------------------------------------ skipping, and it never holds you

def test_enter_skips_and_never_reaches_past_the_strip(qol, me):
    p = me
    mark = roll(qol, p, "diamonds")
    p.page.wait_for_timeout(700)
    t = time.time()
    p.page.keyboard.press("Enter")
    l = log(p)
    assert l["skipped"] and l["revealed"] < 3000 and time.time() - t < 1.5, l["revealed"]
    wait(p, lambda: st(p)["tier"] == "RARE", "the card says what it was", 2)
    opened(qol, p, mark)
    p.page.keyboard.press("Enter")                       # once more: the card goes too
    wait(p, lambda: st(p)["phase"] == "none", "the card is gone", 1.5)
    n = len(p.g.screens)
    p.page.keyboard.press("Enter")                       # with nothing rolling the key does nothing
    p.page.wait_for_timeout(300)
    assert len(p.g.screens) == n
    assert len([x for x in qol.con.logs("SMPLUCKY", mark) if x["event"] == "opened"]) == 1


def test_a_controller_skips_with_d_pad_down(qol, me):
    p = me
    p.g.js(STUB)
    pad = Pad(p)
    try:
        pad.axes(ry=0.9)
        p.page.wait_for_timeout(200)
        pad.neutral()
        mark = roll(qol, p, "metals")
        p.page.wait_for_timeout(400)
        pic(p, "desktop-controller")
        pad.tap(DOWN)
        l = log(p)
        assert l["skipped"] and l["revealed"] < 3000, l["revealed"]
        opened(qol, p, mark)
    finally:
        pad.neutral()
        pad.connected(False)


def test_you_can_walk_and_open_your_inventory_meanwhile(qol, me):
    p = me
    mark = roll(qol, p, "metals")
    x0 = qol.con.player(p.name)["x"]
    p.page.keyboard.down("s")
    p.page.wait_for_timeout(700)
    p.page.keyboard.up("s")
    assert abs(qol.con.player(p.name)["x"] - x0) > 1, "the opener was held in place"
    p.open_screen(lambda: p.page.keyboard.press("e"), name="InventoryScreen")
    p.page.wait_for_timeout(300)
    pic(p, "desktop-inventory-open")
    p.page.keyboard.press("Enter")                       # in a screen that key isn't ours
    p.page.wait_for_timeout(600)
    assert st(p)["phase"] == "strip" and not st(p)["asked"], st(p)
    l = log(p)
    assert not l["skipped"]
    opened(qol, p, mark)
    p.close_screen()


# ------------------------------------------------------------------ the switch

def test_the_switch_in_smp_settings(qol, me):
    p = me
    p.open_screen(lambda: p.page.keyboard.press("u"), name="SmpHudScreen")
    p.page.wait_for_timeout(400)
    pic(p, "settings")
    p.close_screen()
    cmd(p, "reel off")
    wait(p, lambda: st(p)["on"] is False, "off", 3)
    wait(p, lambda: qol.con.test("state", "lucky-reel", p.name)["watch"] is False, "the server knows")
    at = spot(qol, p.name)
    qol.con.test("state", "lucky-next", "metals")
    mark = qol.con.mark
    qol.con.test("break", p.name, *at)
    opened(qol, p, mark, 5)
    assert st(p)["phase"] == "none"
    assert max(l["tick"] for l in qol.con.logs("SMPLUCKY", mark) if l["event"] == "spin") <= 36
    p.g.page.reload()                                    # it stays off
    p.g.wait_until(lambda: p.g.in_world, "back in the world")
    wait(p, lambda: st(p).get("on") is False, "remembered")
    p.page.wait_for_timeout(1500)
    cmd(p, "reel on")
    wait(p, lambda: qol.con.test("state", "lucky-reel", p.name)["watch"] is True, "and on again")


def test_the_hint_comes_once(qol, me):
    p = me
    qol.con.test("hints", p.name)
    start = qol.con.mark
    for _ in range(2):
        mark = roll(qol, p, "coal")
        opened(qol, p, mark)
        p.page.wait_for_timeout(11000)                   # 7 s after the opening, and the /help lucky one is before it
        qol.con.clock(11)
    got = [m for m in qol.con.logs("SMPMSG", start) if m["key"] == "hint-lucky-reel" and m["to"] == p.name]
    assert len(got) == 1 and "Enter" in got[0]["plain"], got


# ------------------------------------------------------------------ sizes

def test_readable_at_every_gui_scale(qol, me):
    p = me
    size = p.page.viewport_size
    try:
        for w, h in ((1920, 1080), (1280, 720), (1024, 600), (800, 450)):
            p.page.set_viewport_size({"width": w, "height": h})
            p.page.wait_for_timeout(1000)
            mark = roll(qol, p, "tool")
            p.page.wait_for_timeout(1800)
            b = box_px(p)
            pic(p, f"scale-{w}x{h}-strip")
            assert b[0] >= 0 and b[1] >= 0 and b[2] <= w and b[3] < h / 2, f"{b} on {w}x{h}: over the crosshair or off the screen"
            log(p)
            p.page.wait_for_timeout(700)
            b = box_px(p)
            pic(p, f"scale-{w}x{h}-card")
            assert b[0] >= 0 and b[1] >= 0 and b[2] <= w and b[3] < h / 2, f"{b} on {w}x{h}"
            opened(qol, p, mark)
            qol.con.clock(11)
    finally:
        p.page.set_viewport_size(size)
        p.page.wait_for_timeout(800)


# ------------------------------------------------------------------ phone

@pytest.mark.parametrize("size", [(844, 390), (667, 375), (390, 844)])
def test_a_tap_on_the_strip_skips_on_a_phone(qol, phone, size):
    p = phone
    p.page.set_viewport_size({"width": size[0], "height": size[1]})
    p.page.wait_for_timeout(1000)
    f = Finger(p.g)
    qol.con.test("reset", "lucky")
    mark = roll(qol, p, "diamonds")
    p.page.wait_for_timeout(700)
    pic(p, f"phone-{size[0]}x{size[1]}-strip")
    b = box_px(p)
    f.tap(size[0] / 2, min(size[1] - 5, b[3] + (size[1] - b[3]) / 2))     # beside it: looking around, no skip
    assert st(p)["phase"] == "strip" and not st(p)["asked"], st(p)
    f.tap((b[0] + b[2]) / 2 - 30, (b[1] + b[3]) / 2)
    l = log(p)
    assert l["skipped"] and l["revealed"] < 4000, l["revealed"]
    p.page.wait_for_timeout(500)
    pic(p, f"phone-{size[0]}x{size[1]}-card")
    assert 0 <= b[0] and b[2] <= size[0] and b[1] >= 0, b
    opened(qol, p, mark)
    p.page.set_viewport_size({"width": 844, "height": 390})
