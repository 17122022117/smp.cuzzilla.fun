"""TV spike (docs/TV-PLAN.md step 1): a player page BEHIND the game canvas, seen through a hole the game leaves where a
screen is (SmpTv). Pictures for eyes, numbers for the 5 % bar; only runs when asked:

    SMP_TV=1 SMP_GPU=1 SMP_STACK=stack-e SMP_SITE=... .venv/bin/python -m pytest -q qol/test_tv_spike.py -k looks
    SMP_TV=1 SMP_UNCAP=1 [SMP_GPU=1] ... -k cost          (no vsync, no frame cap, one page: frames per second)
    SMP_SHADER=MakeUp-UltraFast-9.6b.zip ...               (a site with the real packs)

The stand-in player is a page with moving colour stripes (no network in tests).
"""
import json
import os
import statistics
import time

import pytest

from qol_fixtures import GROUND, PLAYERS
from gun_sheets import Cast, crop, grid, past_tutorial
from stack import STACK

pytestmark = pytest.mark.skipif(not os.environ.get("SMP_TV"), reason="SMP_TV not set")
A, B = PLAYERS[0][1], PLAYERS[1][1]
X, Z = 900, 600
SHADER = os.environ.get("SMP_SHADER", "")
TAG = SHADER.split("-")[0].split("_")[0] if SHADER else "vanilla"
OUT = STACK / "shots" / "tv"
SCREEN = {"bl": [X + 2, GROUND + 1, Z + 6], "face": "north", "w": 3, "h": 2}


def build(qol):
    qol.scene.clear_area(X, Z + 3, r=10)
    qol.con.run("time set 6000")
    qol.con.run("weather clear")
    qol.scene.fill(X - 2, GROUND + 1, Z + 7, X + 2, GROUND + 3, Z + 7, "white_concrete")     # a wall behind
    qol.scene.fill(X - 1, GROUND + 1, Z + 6, X + 1, GROUND + 2, Z + 6, "black_concrete")     # the case
    for i in range(-3, 4):
        qol.scene.set(X + i * 2, GROUND + 1, Z + 12, "red_concrete")


# The stand-in player, animated on the compositor only (transform), like a cross-origin video frame that paints in its
# own process: the build's default stand-in animates background-position, which repaints on the game's main thread.
CHEAP = ("<!doctype html><style>html,body{margin:0;height:100%;overflow:hidden;background:#123}"
         "@keyframes s{to{transform:translateX(-240px)}}@keyframes b{to{transform:translateX(860px)}}"
         "div{position:absolute;left:0;top:0;width:1200px;height:100%;will-change:transform;animation:s 2s linear infinite;"
         "background:repeating-linear-gradient(90deg,#e33 0 40px,#3e3 40px 80px,#33e 80px 120px,#fe3 120px 160px,#e3e 160px 200px,#3ee 200px 240px)}"
         "i{position:absolute;left:0;top:200px;width:100px;height:140px;background:#fff;will-change:transform;animation:b 3s linear infinite alternate}"
         "p{position:absolute;left:30px;top:20px;margin:0;font:bold 80px sans-serif;color:#fff;text-shadow:0 0 8px #000}</style>"
         "<div></div><p>TV TEST</p><i></i>")


def own_frame(p):
    """The page's account protection refuses the player frame, so without this nothing shows and there is no hole at all (the
    cost runs then compared "no TV" with "no TV"). The browser's own createElement, kept aside before the page's scripts run;
    it stays kept through later reloads (reboot)."""
    from .test_tv_skeptic import unblock
    if not p.g.js("() => !!window.__ssNative"):
        unblock(p)


def tv(p, on=True):
    if on and p.g.js("() => !!window.__ssNative"):
        from .test_tv_skeptic import PLANT
        p.g.js(PLANT, CHEAP)
    p.g.js("(s) => { window.__smpTvSpike = s; }", SCREEN if on else None)
    if on and os.environ.get("SMP_TV_DOC", "cheap") == "cheap":
        p.g.page.wait_for_timeout(300)
        p.g.js("(d) => { const e = document.getElementById('smp-tv'); if (e && !e.src && e.srcdoc !== d) { e.srcdoc = d; } }", CHEAP)


def shader(p):
    if SHADER:
        p.g.js("(n) => window.__shaderPack(n)", SHADER)
        p.g.wait_until(lambda: (p.g.js("() => window.__shaderPackStatus()") or "\n").split("\n")[1].strip() == "Active",
                       "the shader pack active", 90000)


def frame(page, wait=600):
    page.wait_for_timeout(wait)
    with Cast(page) as c:
        page.wait_for_timeout(400)
        c.some()
        return c.at(c.now())[0]


LEAKS = {}
COVER = {}


def leak(page, name, im):
    """Pixels where the magenta page behind the canvas shows, outside the player frame's box: alpha leaks."""
    box = page.evaluate("""() => { const e = document.getElementById('smp-tv');
        const r = e && e.style.display !== 'none' ? e.getBoundingClientRect() : null;
        return [innerWidth, r ? [r.left, r.top, r.right, r.bottom] : null]; }""")
    k = im.width / box[0]
    bx = [v * k for v in box[1]] if box[1] else None
    px = im.convert("RGB").load()
    n = 0
    for y in range(0, im.height, 2):
        for x in range(0, im.width, 2):
            if bx and bx[0] - 2 <= x <= bx[2] + 2 and bx[1] - 2 <= y <= bx[3] + 2:
                continue
            r, g, b = px[x, y]
            if r > 245 and b > 245 and g < 25:     # the page's pure magenta (the stand-in's #e3e stripe is not)
                n += 1
    LEAKS[name] = n * 4
    return im


def magenta_all(im):
    """Magenta pixels anywhere in the frame (the page behind the canvas): an alpha leak, or the picture trailing
    the hole (the hole's edge shows the page) when moving."""
    px = im.convert("RGB").load()
    n = 0
    for y in range(0, im.height, 2):
        for x in range(0, im.width, 2):
            r, g, b = px[x, y]
            if r > 245 and b > 245 and g < 25:     # the page's pure magenta (the stand-in's #e3e stripe is not)
                n += 1
    return n * 4


def patch(page, im, u, v):
    """Mean colour and spread of a 9x9 patch at (u, v) across the screen (0, 0 = its top-left as seen)."""
    c = page.evaluate("() => window.__smpTv && window.__smpTv.corners")
    assert c, "the screen's corners (all in front of the eye)"
    k = im.width / page.evaluate("() => innerWidth")
    x = (c[0][0] + u * (c[1][0] - c[0][0]) + v * (c[2][0] - c[0][0])) * k
    y = (c[0][1] + u * (c[1][1] - c[0][1]) + v * (c[2][1] - c[0][1])) * k
    px = im.convert("RGB").load()
    pts = [px[int(x) + i, int(y) + j] for i in range(-4, 5) for j in range(-4, 5)]
    mean = [sum(p[i] for p in pts) / len(pts) for i in range(3)]
    return mean, max(max(p) - min(p) for p in pts)


def stone_like(mean, spread):
    """The stone, however a pack lights it (MakeUp: dark blue-grey): an even patch. The picture behind is the
    stand-in's 40 px colour stripes, so a 9 px patch of it spans two stripes (spread ~190); never magenta."""
    return spread < 60 and not (mean[0] > 230 and mean[2] > 230 and mean[1] < 40)


def magenta(page):
    page.evaluate("() => { document.documentElement.style.background = document.body.style.background = '#ff00ff'; }")


def test_looks(qol):
    a, b = qol.player(A), qol.player(B)
    for p, name in ((a, A), (b, B)):
        p.close_any_screen()
        qol.con.run(f"gamemode survival {name}")
        past_tutorial(p)
    build(qol)
    own_frame(a)
    shader(a)
    page = a.g.page
    qol.scene.clear_inv(A)
    a.aim(X, GROUND, Z, at=(X, GROUND + 1, Z + 6), stand_y=GROUND, dy=1.0)
    qol.con.run(f"tp {B} {X + 30} {GROUND} {Z + 30}")
    shots = []
    tv(a, False)
    shots.append(("1 no TV (as today)", frame(page)))
    magenta(page)
    tv(a)
    shots.append(("2 the screen: stand-in player behind the canvas", leak(page, "2 the screen: stand-in player behind the canvas", frame(page, 1500))))
    st = a.g.js("() => window.__smpTv")
    assert st and st["shown"] > 0, st
    # in front of it: a block, glass, another player, particles, the hand with an item
    qol.scene.set(X + 1, GROUND + 1, Z + 4, "stone")
    qol.scene.set(X - 1, GROUND + 2, Z + 4, "light_blue_stained_glass")
    qol.scene.set(X, GROUND + 2, Z + 3, "glass_pane")
    qol.con.run(f"tp {B} {X - 0.2} {GROUND} {Z + 4.5} 180 0")
    qol.scene.give(A, "diamond_sword")
    a.key("1")
    qol.con.run(f"particle minecraft:campfire_cosy_smoke {X} {GROUND + 2} {Z + 5} 0.6 0.4 0.1 0.01 40 force")
    im2 = shots[-1][1]
    shots.append(("3 in front: stone, blue glass, pane, a player, smoke, hand", leak(page, "3 in front: stone, blue glass, pane, a player, smoke, hand", frame(page, 900))))
    # the stone stands in front of the screen's lower left: there it must be stone, not the picture
    before, after = patch(page, im2, 0.1, 0.7), patch(page, shots[-1][1], 0.1, 0.7)
    COVER["stone patch before"], COVER["stone patch after"] = before, after
    COVER["stone covers"] = not stone_like(*before) and stone_like(*after)
    qol.con.run(f"particle minecraft:flame {X + 0.5} {GROUND + 1.5} {Z + 5} 0.5 0.4 0.1 0.01 60 force")
    shots.append(("4 flames in front", leak(page, "4 flames in front", frame(page, 300))))
    # turning fast: does the player trail the hole?
    for name, block in ((f"{X + 1} {GROUND + 1} {Z + 4}", "air"), (f"{X - 1} {GROUND + 2} {Z + 4}", "air"),
                        (f"{X} {GROUND + 2} {Z + 3}", "air")):
        qol.con.run(f"setblock {name} {block}")
    qol.con.run(f"tp {B} {X + 30} {GROUND} {Z + 30}")
    a.aim(X, GROUND, Z, at=(X, GROUND + 1, Z + 6), stand_y=GROUND, dy=1.0)
    # yaw only (pitch untouched), set by the client every frame: +-20 degrees at 1.5 Hz, up to ~190 degrees a second
    page.evaluate("""() => { const s = window.__smpTvSpike, t0 = performance.now();
        s.spin = setInterval(() => { s.yaw = 20 * Math.sin((performance.now() - t0) / 1000 * 2 * Math.PI * 1.5); }, 4); }""")
    with Cast(page) as c:
        page.wait_for_timeout(300)
        t0 = c.now()
        probe = []
        for _ in range(7):
            page.wait_for_timeout(200)
            probe.append(page.evaluate("() => [window.__smpTvSpike && window.__smpTvSpike.yaw, window.__smpTv && window.__smpTv.tf]"))
    COVER["turn probe"] = probe
    page.evaluate("() => { const s = window.__smpTvSpike; clearInterval(s.spin); delete s.yaw; }")
    page.wait_for_timeout(200)
    turn = [(f"5 turning fast +{(t - t0):.2f}s", im) for im, t in (c.at(t0 + d) for d in (0.1, 0.25, 0.4, 0.55, 0.7, 0.85))]
    for n, im in turn:
        LEAKS[n] = magenta_all(im)
    a.aim(X, GROUND, Z, at=(X, GROUND + 1, Z + 6), stand_y=GROUND, dy=1.0)
    # walking (view bobbing): the screen must stay glued
    page.keyboard.down("s")
    walk = []
    with Cast(page) as c:
        page.wait_for_timeout(900)
    page.keyboard.up("s")
    walk = [(f"6 walking back (bobbing) +{d:.1f}s", c.at(d)[0]) for d in (0.3, 0.5, 0.7)]
    for n, im in walk:
        LEAKS[n] = magenta_all(im)
    a.aim(X, GROUND, Z, at=(X, GROUND + 1, Z + 6), stand_y=GROUND, dy=1.0)
    # a scope at the hip (SmpLens copies the world into its glass) and aimed
    qol.scene.clear_inv(A)
    qol.con.test("state", "gun-give", f"{A} m4a1")
    a.key("1")
    assert qol.con.test("state", "gun-attach", f"{A} scope=scope_acog_ta31")["ok"]
    shots.append(("7 a scope at the hip, pointed at the screen", leak(page, "7 a scope at the hip, pointed at the screen", frame(page, 1500))))
    page.mouse.down(button="right")
    shots.append(("8 the scope aimed at the screen", leak(page, "8 the scope aimed at the screen", frame(page, 1600))))
    page.mouse.up(button="right")
    # a corner of the screen behind the eye: stand just in front of its left end, looking along it to the right
    qol.con.run(f"tp {A} {X + 1.5} {GROUND} {Z + 4.5} 78 -8")
    im = frame(page, 900)
    stripes = sum(1 for y in range(0, im.height, 3) for x in range(0, im.width, 3)
                  if max(im.getpixel((x, y))) - min(im.getpixel((x, y))) > 120 and not (im.getpixel((x, y))[1] < 25 and min(im.getpixel((x, y))[0], im.getpixel((x, y))[2]) > 245))
    LEAKS["9 a corner behind the eye"] = magenta_all(im)
    COVER["9 picture pixels with a corner behind the eye"] = stripes * 9
    shots.append(("9 a corner behind the eye: the part in front still shows", im))
    OUT.mkdir(parents=True, exist_ok=True)
    (OUT / f"leaks-{TAG}.json").write_text(json.dumps(LEAKS, indent=1))
    COVER["brightness"] = {n[:2]: round(sum(sum(px) for px in im.convert("RGB").resize((64, 36)).getdata()) / (64 * 36 * 3))
                           for n, im in shots + turn + walk}
    COVER["console"] = [l for l in a.g.console if "[smp] tv" in l][-5:]
    (OUT / f"cover-{TAG}.json").write_text(json.dumps(COVER, indent=1))
    print("TVLEAKS", json.dumps(LEAKS), flush=True)
    print("TVCOVER", json.dumps(COVER), flush=True)
    for i, (n, im) in enumerate(shots + turn + walk):
        im.save(OUT / f"{TAG}-{i:02d}.png")
    grid([(n, crop(im, 0.5, 0.5, 1.0, 640, 400)) for n, im in shots], OUT / f"{TAG}-looks.png", 3, 640, 400)
    grid([(n, crop(im, 0.5, 0.5, 1.0, 640, 400)) for n, im in turn + walk], OUT / f"{TAG}-moving.png", 3, 640, 400)
    tv(a, False)
    # no leak anywhere: magenta outside the screen (still shots), or anywhere (moving, a corner behind the eye)
    bad = {n: v for n, v in LEAKS.items() if v > 40}
    assert not bad, f"the page behind the canvas shows: {bad}"
    assert not stone_like(*COVER["stone patch before"]), f"the sample spot should show the picture before the stone: {COVER}"
    assert stone_like(*COVER["stone patch after"]), f"the stone in front must cover the picture: {COVER}"
    assert COVER["9 picture pixels with a corner behind the eye"] > 3000, COVER


def fps(page, secs):
    """World frames per second over `secs` (SmpTv counts each world render)."""
    f0, t0 = page.evaluate("() => [window.__smpTv.frames, performance.now()]")
    page.wait_for_timeout(int(secs * 1000))
    f1, t1 = page.evaluate("() => [window.__smpTv.frames, performance.now()]")
    return (f1 - f0) / ((t1 - t0) / 1000)


def reboot(qol, p, no_alpha):
    page = p.g.page
    page.add_init_script("window.__smpNoAlpha = %s;" % ("true" if no_alpha else "false"))
    page.reload()
    deadline = time.time() + 240
    last = -1
    while time.time() < deadline:
        try:
            n = page.evaluate("() => window.__smpTv ? window.__smpTv.frames : -1")
        except Exception:
            n = -1
        if n > 200 and n > last >= 0:
            break
        last = n
        page.wait_for_timeout(2000)
    else:
        raise AssertionError("the game didn't come back after the reload")
    page.wait_for_timeout(8000)
    alpha = page.evaluate("() => { const c = document.getElementById('game_frame'); const gl = c && c.getContext('webgl2');"
                          " return gl ? gl.getContextAttributes().alpha : null; }")
    assert alpha == (not no_alpha), alpha


def test_cost(qol):
    a = qol.player(A)
    a.close_any_screen()
    build(qol)
    own_frame(a)
    page = a.g.page
    a.aim(X, GROUND, Z, at=(X, GROUND + 1, Z + 6), stand_y=GROUND, dy=1.0)
    shader(a)
    page.wait_for_timeout(5000)
    res = {"gpu": os.environ.get("SMP_GPU") == "1", "shader": SHADER or None, "runs": []}
    secs = float(os.environ.get("SMP_TV_SECS", "8"))

    def series(label, rounds):
        for _ in range(rounds):
            for on in (False, True):
                tv(a, on)
                page.wait_for_timeout(1500)
                n0 = page.evaluate("() => window.__smpTv.shown")
                page.wait_for_timeout(300)
                assert (page.evaluate("() => window.__smpTv.shown") > n0) == on, f"the screen should be {'on' if on else 'off'}"
                res["runs"].append({"canvas": label, "tv": on, "fps": round(fps(page, secs), 2)})
                print("TVRUN", res["runs"][-1], flush=True)

    series("alpha", 3)
    reboot(qol, a, True)
    a.aim(X, GROUND, Z, at=(X, GROUND + 1, Z + 6), stand_y=GROUND, dy=1.0)
    shader(a)
    page.wait_for_timeout(5000)
    series("opaque", 3)
    reboot(qol, a, False)
    a.aim(X, GROUND, Z, at=(X, GROUND + 1, Z + 6), stand_y=GROUND, dy=1.0)
    shader(a)
    page.wait_for_timeout(5000)
    series("alpha", 2)
    tv(a, False)
    summary = {}
    for canvas in ("alpha", "opaque"):
        for on in (False, True):
            v = [r["fps"] for r in res["runs"] if r["canvas"] == canvas and r["tv"] == on]
            summary[f"{canvas} tv={'on' if on else 'off'}"] = {"median": statistics.median(v), "all": v}
    res["summary"] = summary
    OUT.mkdir(parents=True, exist_ok=True)
    name = f"cost-{TAG}-{'gpu' if res['gpu'] else 'soft'}.json"
    (OUT / name).write_text(json.dumps(res, indent=1))
    print(json.dumps(summary, indent=1))


@pytest.mark.skipif(not os.environ.get("SMP_TV_REAL"), reason="needs the network and a test CSP with frame-src")
def test_real_embed(qol):
    """One real youtube-nocookie embed behind the canvas (Blender's open movie; muted autoplay)."""
    a = qol.player(A)
    a.close_any_screen()
    build(qol)
    a.aim(X, GROUND, Z, at=(X, GROUND + 1, Z + 6), stand_y=GROUND, dy=1.0)
    shader(a)
    page = a.g.page
    s = dict(SCREEN, src="https://www.youtube-nocookie.com/embed/aqz-KE-bpKQ?autoplay=1&mute=1&controls=0&start=60")
    a.g.js("(s) => { window.__smpTvSpike = s; }", s)
    page.wait_for_timeout(12000)
    OUT.mkdir(parents=True, exist_ok=True)
    shots = [(f"real youtube embed +{i * 3}s", frame(page, 3000 if i else 0)) for i in range(2)]
    grid([(n, crop(im, 0.5, 0.5, 1.0, 640, 400)) for n, im in shots], OUT / f"{TAG}-real.png", 2, 640, 400)
    a.g.js("() => { window.__smpTvSpike = null; }")


def test_a_refused_player_frame_does_not_stop_the_game(qol):
    """The pinned webcraft's account protection refuses document.createElement('iframe'). SmpTv made its player frame
    that way inside the world render: the error came out of every frame and the game stood still for as long as a screen
    was in view (skeptic ss, 2026-12-22). Whatever the page says, a screen in view must leave the game running: either
    the picture shows, or the screen stays as the world draws it and the console says why, once."""
    qol.forget(A)                             # a page of its own: every page load says it once, and earlier tests reloaded theirs
    a = qol.player(A)
    a.close_any_screen()
    build(qol)
    a.aim(X, GROUND, Z, at=(X, GROUND + 1, Z + 6), stand_y=GROUND, dy=1.0)
    page = a.g.page
    mark = len(a.g.console)
    try:
        page.evaluate("(s) => { window.__smpTvSpike = s; }", SCREEN)
        page.wait_for_timeout(2500)
        st = page.evaluate("() => ({shown: window.__smpTv.shown, blocked: window.__smpTv.blocked || null})")
        failed = [c for c in a.g.console[mark:] if "frame attempt" in c and "failed" in c]
        said = [c for c in a.g.console if "[smp] tv: no player frame" in c]
    finally:
        page.evaluate("() => { window.__smpTvSpike = null; }")
        page.wait_for_timeout(500)
    assert not failed, f"the world render threw {len(failed)} times with a screen in view: {failed[0][:200]}"
    assert st["shown"] > 0 or (st["blocked"] and len(said) == 1), (st, said)
