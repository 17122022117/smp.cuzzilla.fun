"""Skeptic's probe for the TV spike, step 2a (docs/TV-PLAN.md): the page behind the canvas is magenta and the stand-in
player is plain green with a white frame, so every pixel says what it is: magenta = the canvas leaks where there is no
player (an alpha leak, or the hole bigger than / ahead of the player), green/white = the player, anything else = the game.
Full-size PNG frames for eyes plus the magenta count of each. Only runs when asked:

    SMP_SS_TV=1 SMP_GPU=1 SMP_SITE=... .venv/bin/python -m pytest -q -s qol/test_tv_skeptic.py
    SMP_SHADER=MakeUp-UltraFast-9.6b.zip ...       (a site with the real packs)
    SMP_SS_TV=dpr ...                               (only the device-pixel-ratio part: its own browser contexts)
"""
import io
import json
import os
import time

import pytest
from PIL import Image

from qol_fixtures import GROUND, PLAYERS, VIEW, cap_frames
from gun_sheets import Cast, past_tutorial
from stack import STACK

WANT = os.environ.get("SMP_SS_TV", "")
pytestmark = pytest.mark.skipif(not WANT, reason="SMP_SS_TV not set")
A, B, C3 = PLAYERS[0][1], PLAYERS[1][1], PLAYERS[2][1]
X, Z = 900, 600
SHADER = os.environ.get("SMP_SHADER", "")
TAG = SHADER.split("-")[0].split("_")[0] if SHADER else "vanilla"
OUT = STACK / "shots" / f"ss-tv-{TAG}"
SCREEN = {"bl": [X + 2, GROUND + 1, Z + 6], "face": "north", "w": 3, "h": 2}
# plain green, a white frame 12 px wide (of 960x540), a black cross in the middle: nothing moves, so frames compare
DOC = ("<!doctype html><style>html,body{margin:0;height:100%;overflow:hidden;background:#00c000}"
       "b{position:absolute;left:0;top:0;right:0;bottom:0;border:12px solid #fff;box-sizing:border-box}"
       "i{position:absolute;left:470px;top:268px;width:20px;height:4px;background:#000}"
       "u{position:absolute;left:478px;top:260px;width:4px;height:20px;background:#000}</style><b></b><i></i><u></u>")


def build(qol):
    qol.scene.clear_area(X, Z + 3, r=12)
    qol.con.run("time set 6000")
    qol.con.run("weather clear")
    qol.scene.fill(X - 2, GROUND + 1, Z + 7, X + 2, GROUND + 3, Z + 7, "white_concrete")
    qol.scene.fill(X - 1, GROUND + 1, Z + 6, X + 1, GROUND + 2, Z + 6, "black_concrete")


# The pinned webcraft's account protection (minecraft-web-auth-vault.js) blocks document.createElement('iframe'), so on
# this build SmpTv can't make its player frame (it throws every frame: see the report). To look at the hole and alpha
# logic anyway, the probe keeps the browser's own createElement from before the vault loaded and plants the frame the
# way SmpTv.jsPlace would have (same element, same style, same bookkeeping).
NATIVE = "window.__ssNative = {ce: Document.prototype.createElement, ib: Node.prototype.insertBefore};"
PLANT = """(d) => { if (document.getElementById('smp-tv')) { return 'there'; }
    const N = window.__ssNative, c = document.getElementById('game_frame');
    const el = N.ce.call(document, 'iframe'); el.id = 'smp-tv'; el.__src = ''; el.setAttribute('allow', 'autoplay; encrypted-media');
    el.style.cssText = 'position:fixed;left:0;top:0;width:960px;height:540px;border:0;margin:0;padding:0;transform-origin:0 0;z-index:0;pointer-events:none;background:#000;will-change:transform;display:none';
    el.srcdoc = d; N.ib.call(c.parentNode, el, c);
    const S = window.__smpTv || (window.__smpTv = {frames: 0, shown: 0}); S.el = el; S.c = c; S.tf = ''; S.r = null;
    if (getComputedStyle(c).position === 'static') { c.style.position = 'relative'; } c.style.zIndex = '1';
    if (!S.watch) { S.watch = true; const dirty = () => { S.r = null; }; addEventListener('resize', dirty); addEventListener('scroll', dirty, true);
        new ResizeObserver(dirty).observe(c); }
    return 'planted'; }"""


def unblock(p):
    """Reload the page with the browser's own createElement kept aside (see NATIVE)."""
    page = p.g.page
    page.add_init_script(NATIVE)
    page.reload()
    deadline, last = time.time() + 300, -1
    while time.time() < deadline:
        try:
            n = page.evaluate("() => window.__smpTv ? window.__smpTv.frames : -1")
        except Exception:  # noqa: BLE001 - mid-navigation
            n = -1
        if n > 200 and n > last >= 0:
            break
        last = n
        page.wait_for_timeout(2000)
    else:
        raise AssertionError("the game didn't come back after the reload")
    page.wait_for_timeout(6000)
    page.mouse.click(VIEW[0] / 2, VIEW[1] / 2)
    page.wait_for_timeout(600)


def tv(p, on=True, screen=SCREEN):
    page = p.g.page
    if on:
        page.evaluate(PLANT, DOC)
    page.evaluate("(s) => { window.__smpTvSpike = s; }", dict(screen) if on else None)
    if on:
        page.wait_for_timeout(800)


def magenta_page(page):
    page.evaluate("() => { document.documentElement.style.background = document.body.style.background = '#ff00ff'; }")


def shot(page):
    return Image.open(io.BytesIO(page.screenshot(type="png"))).convert("RGB")


def count(im):
    """(magenta: the bare page; pinkish: the page through something half see-through; green: the player)."""
    mag = pink = green = 0
    for r, g, b in im.getdata():
        if r > 240 and b > 240 and g < 30:
            mag += 1
        elif r - g > 70 and b - g > 70:
            pink += 1
        elif g > 150 and r < 60 and b < 60:
            green += 1
    return {"magenta": mag, "pinkish": pink, "green": green}


def use_shader(p):
    if SHADER:
        p.g.js("(n) => window.__shaderPack(n)", SHADER)
        p.g.wait_until(lambda: (p.g.js("() => window.__shaderPackStatus()") or "\n").split("\n")[1].strip() == "Active",
                       "the shader pack active", 120000)
        p.g.page.wait_for_timeout(3000)


class Probe:
    def __init__(self, qol, a):
        self.qol, self.a, self.page, self.rep, self.n = qol, a, a.g.page, {}, 0
        OUT.mkdir(parents=True, exist_ok=True)

    def keep(self, name, im=None, wait=900):
        if im is None:
            self.page.wait_for_timeout(wait)
            im = shot(self.page)
        self.n += 1
        im.save(OUT / f"{self.n:02d}-{name.replace(' ', '_').replace('/', '_')}.png")
        self.rep[f"{self.n:02d} {name}"] = count(im)
        (OUT / "report.json").write_text(json.dumps(self.rep, indent=1))
        return im

    def stand(self, dx, dz, yaw, pitch=0.0):
        self.qol.con.run(f"tp {A} {X + 0.5 + dx} {GROUND} {Z + dz} {yaw} {pitch}")
        self.page.wait_for_timeout(600)

    def front(self):
        self.a.aim(X, GROUND, Z, at=(X, GROUND + 1, Z + 6), stand_y=GROUND, dy=1.0)


@pytest.mark.skipif(WANT == "dpr", reason="only the dpr part asked for")
def test_tv_hole(qol):
    a, b = qol.player(A), qol.player(B)
    for p, name in ((a, A), (b, B)):
        p.close_any_screen()
        qol.con.run(f"gamemode survival {name}")
        past_tutorial(p)
    build(qol)
    unblock(a)
    use_shader(a)
    qol.scene.clear_inv(A)
    qol.con.run(f"tp {B} {X + 30} {GROUND} {Z + 30}")
    t = Probe(qol, a)
    page, con, scene = t.page, qol.con, qol.scene
    mark = len(a.g.console)
    t.front()
    # --- no TV has ever been on: is the page behind the canvas visible anywhere? (sky band, lens)
    magenta_page(page)
    t.keep("no TV yet, magenta page: front")
    t.stand(0, 0.5, 0, -50)
    t.keep("no TV yet: the sky")
    con.run("time set 18000")
    t.stand(0, 0.5, 0, -30)
    t.keep("no TV yet: night sky")
    con.run("time set 6000")
    t.front()
    tv(a)
    st = page.evaluate("() => window.__smpTv")
    assert st and st["shown"] > 0, st
    # --- the hole against the screen: distance and angle
    t.keep("front 6 blocks")
    for name, dx, dz, yaw, pitch in (("near 1.2 blocks", 0, 4.3, 0, -10), ("far 20 blocks", 0, -14, 0, 0), ("far 45 blocks", 0, -39, 0, 0),
                                     ("45 degrees", -5, 1.5, -48, -5), ("grazing 80 degrees", -3.2, 5.45, -80, -8),
                                     ("grazing other side", 3.2, 5.45, 80, -8), ("from above", 0, 4.2, 0, 35),
                                     ("partly off screen left", 0, 2, 42, 0), ("partly off screen top", 0, 2, 0, 28),
                                     ("behind the camera", 0, 2, 180, 0), ("from behind the wall", 0, 12, 180, 0)):
        t.stand(dx, dz, yaw, pitch)
        t.keep(name)
    con.run("time set 18000")
    t.front()
    t.keep("night")
    t.stand(0, 2, 0, -35)
    t.keep("night: sky above the TV")
    con.run("time set 6000")
    # --- slow sideways walk (sneaking): edge crawl; frames from the screencast (JPEG), magenta counted
    t.stand(-1.5, 1.5, 0, -8)
    page.keyboard.down("Shift")
    page.keyboard.down("d")
    with Cast(page) as c:
        page.wait_for_timeout(1500)
    page.keyboard.up("d")
    page.keyboard.up("Shift")
    for d in (0.3, 0.6, 0.9, 1.2):
        t.keep(f"sneak walk +{d}", c.at(d)[0])
    # --- consecutive stills: a static scene must give the same frame
    t.front()
    frames = [shot(page) for _ in range(4)]
    from PIL import ImageChops
    t.rep["static frames max diff"] = [ImageChops.difference(frames[i], frames[i + 1]).convert("L").getextrema()[1] for i in range(3)]
    # --- things in front
    scene.set(X + 1, GROUND + 1, Z + 4, "stone")
    scene.set(X - 1, GROUND + 2, Z + 4, "light_blue_stained_glass")
    scene.set(X, GROUND + 2, Z + 3, "glass_pane")
    scene.set(X, GROUND + 1, Z + 4, "water")
    con.run(f"tp {B} {X - 0.2} {GROUND} {Z + 4.5} 180 0")
    t.keep("in front: stone, blue glass, pane, water, a player")
    for nm, blk in ((f"{X + 1} {GROUND + 1} {Z + 4}", "air"), (f"{X - 1} {GROUND + 2} {Z + 4}", "air"), (f"{X} {GROUND + 2} {Z + 3}", "air"),
                    (f"{X} {GROUND + 1} {Z + 4}", "air")):
        con.run(f"setblock {nm} {blk}")
    con.run(f"tp {B} {X + 30} {GROUND} {Z + 30}")
    scene.fill(X - 2, GROUND, Z + 4, X + 2, GROUND + 3, Z + 4, "water")
    t.keep("a wall of water in front")
    scene.fill(X - 2, GROUND, Z + 4, X + 2, GROUND + 3, Z + 4, "air")
    scene.fill(X - 2, GROUND + 1, Z + 4, X + 2, GROUND + 3, Z + 4, "oak_leaves[persistent=true]")
    t.keep("leaves in front")
    scene.fill(X - 2, GROUND + 1, Z + 4, X + 2, GROUND + 3, Z + 4, "air")
    scene.fill(X - 2, GROUND + 1, Z + 4, X + 2, GROUND + 3, Z + 4, "ice")
    t.keep("ice in front")
    scene.fill(X - 2, GROUND + 1, Z + 4, X + 2, GROUND + 3, Z + 4, "air")
    con.run(f"particle minecraft:campfire_cosy_smoke {X} {GROUND + 2} {Z + 5} 0.6 0.4 0.1 0.01 60 force")
    con.run(f"particle minecraft:flame {X + 0.5} {GROUND + 1.5} {Z + 5} 0.5 0.4 0.1 0.01 60 force")
    con.run(f"particle minecraft:end_rod {X - 0.5} {GROUND + 2} {Z + 5} 0.5 0.4 0.1 0.01 40 force")
    t.keep("smoke, flames, end rod sparks", wait=400)
    con.run("weather rain")
    t.keep("rain", wait=6000)
    t.stand(0, 2, 0, -35)
    t.keep("rain: the sky above")
    con.run("weather thunder")
    t.front()
    t.keep("thunderstorm", wait=5000)
    con.run("weather clear")
    page.wait_for_timeout(3000)
    con.run(f"summon armor_stand {X + 0.5} {GROUND} {Z + 4.5} {{CustomName:'\"Name Tag Over The Screen\"',CustomNameVisible:1b,Invisible:1b,Marker:1b}}")
    con.run(f"summon item {X + 1.2} {GROUND + 1.6} {Z + 4.5} {{Item:{{id:\"minecraft:red_stained_glass\",count:1}},NoGravity:1b,PickupDelay:32767}}")
    con.run(f"summon item_frame {X - 1} {GROUND + 2} {Z + 5} {{Facing:2b,Item:{{id:\"minecraft:filled_map\",count:1}},Invisible:1b,Fixed:1b}}")
    t.keep("a name tag, a floating glass item")
    con.run(f"kill @e[type=!player,distance=..12,x={X},y={GROUND},z={Z + 4}]")
    # --- held things, HUD, chat, screens
    for item in ("red_stained_glass", "filled_map", "shield", "torch", "trident[enchantments={loyalty:1}]"):
        scene.clear_inv(A)
        scene.give(A, item)
        a.key("1")
        t.keep(f"holding {item.split('[')[0]}")
    scene.clear_inv(A)
    con.run(f"effect give {A} night_vision 30 0 true")
    t.keep("night vision effect")
    con.run(f"effect clear {A}")
    con.run(f"item replace entity {A} armor.head with carved_pumpkin")
    t.keep("pumpkin on the head")
    con.run(f"item replace entity {A} armor.head with air")
    t.stand(0, 0.5, 0, -32)                                    # the hotbar and hearts over the screen
    scene.give(A, "diamond_sword")
    t.keep("the hotbar over the screen")
    t.front()
    t.stand(0, 3.5, 0, -12)                                    # the crosshair on the picture, close
    t.keep("the crosshair over the screen")
    con.run(f'tellraw {A} "a chat line over the screen, long enough to reach across the whole picture, and then some more words"')
    t.stand(0, 0.5, 0, -24)
    t.keep("chat lines (closed chat)")
    page.keyboard.press("t")
    t.keep("chat open")
    page.keyboard.press("Escape")
    page.wait_for_timeout(400)
    a.grab()
    t.front()
    page.keyboard.down("Tab")
    t.keep("the player list (Tab)")
    page.keyboard.up("Tab")
    page.keyboard.press("e")
    t.keep("inventory open")
    page.keyboard.press("Escape")
    page.wait_for_timeout(400)
    page.keyboard.press("Escape")
    t.keep("the pause menu")
    page.keyboard.press("Escape")
    page.wait_for_timeout(400)
    a.grab()
    t.front()
    page.keyboard.press("F1")
    t.keep("F1: no HUD")
    page.keyboard.press("F1")
    page.keyboard.press("F5")
    t.keep("F5: third person")
    page.keyboard.press("F5")
    t.keep("F5 again: from the front")
    page.keyboard.press("F5")
    # --- a scope: hip, the raise, aimed; red dot; thermal
    for optic, gun in (("scope_acog_ta31", "m4a1"), ("sight_exp3", "m4a1"), ("scope_reap_ir", "m4a1"), ("scope_standard_8x", "m700")):
        scene.clear_inv(A)
        con.test("state", "gun-give", f"{A} {gun}")
        a.key("1")
        t.front()
        assert con.test("state", "gun-attach", f"{A} scope={optic}")["ok"]
        t.keep(f"{optic} at the hip", wait=1500)
        with Cast(page) as c:
            page.wait_for_timeout(200)
            t0 = c.now()
            page.mouse.down(button="right")
            page.wait_for_timeout(1500)
        for d in (0.08, 0.16, 0.26):
            t.keep(f"{optic} raise +{d}", c.at(t0 + d)[0])
        t.keep(f"{optic} aimed", wait=300)
        page.mouse.up(button="right")
        page.wait_for_timeout(600)
    scene.clear_inv(A)
    # --- under water, in lava haze, on fire
    scene.fill(X - 1, GROUND, Z, X + 1, GROUND + 2, Z + 2, "water")
    t.front()
    t.keep("the viewer under water")
    scene.fill(X - 1, GROUND, Z, X + 1, GROUND + 2, Z + 2, "air")
    con.run(f"gamemode survival {A}")
    con.run(f"effect give {A} fire_resistance 60 0 true")
    scene.set(X, GROUND, Z, "fire")
    t.keep("the viewer on fire", wait=1500)
    scene.set(X, GROUND, Z, "air")
    con.run(f"effect clear {A}")
    page.wait_for_timeout(2500)
    # --- fog: as far as the test world draws
    for dist in (70, 110, 150):
        t.stand(0, 6 - dist, 0, 0)
        t.keep(f"{dist} blocks away", wait=2500)
    t.front()
    # --- resizing while it shows
    with Cast(page) as c:
        for w, h in ((900, 720), (1280, 500), (640, 360), (VIEW[0], VIEW[1])):
            page.set_viewport_size({"width": w, "height": h})
            page.wait_for_timeout(450)
    for d in (0.2, 0.5, 0.65, 0.95, 1.1, 1.4, 1.6, 1.9):
        t.keep(f"resizing +{d}", c.at(d)[0])
    for name, (w, h) in (("21x9", (1720, 720)), ("phone portrait", (390, 844)), ("phone landscape", (844, 390))):
        page.set_viewport_size({"width": w, "height": h})
        t.keep(name, wait=1500)
    page.set_viewport_size({"width": VIEW[0], "height": VIEW[1]})
    page.wait_for_timeout(1200)
    # --- a second screen: the spike takes one; what happens when it moves to another place in one step
    tv(a, True, {"bl": [X - 4, GROUND + 1, Z + 6], "face": "north", "w": 2, "h": 2})
    t.keep("the screen moved 6 blocks left")
    tv(a, True, dict(SCREEN, face="south", bl=[X - 1, GROUND + 1, Z + 8]))
    t.stand(0, 12, 180, -5)
    t.keep("facing south, seen from behind the wall")
    tv(a)
    t.front()
    # --- F2: what is in the picture where the TV is
    try:
        with page.expect_download(timeout=15000) as dl:
            a.grab()
            page.keyboard.press("F2")
        dl.value.save_as(str(OUT / "f2-download.png"))
        im = Image.open(OUT / "f2-download.png")
        t.rep["f2 download"] = {"mode": im.mode, "size": im.size, "counts": count(im.convert("RGB")),
                                "screen centre": im.convert("RGBA").getpixel((im.width // 2, int(im.height * 0.42)))}
        t.keep("the F2 window over the game")
    except Exception as e:  # noqa: BLE001 - written down, the rest still runs
        t.rep["f2 download"] = f"failed: {e}"
    page.keyboard.press("Escape")
    page.wait_for_timeout(600)
    a.grab()
    # --- off again: the canvas must be opaque again
    tv(a, False)
    t.keep("TV off again")
    t.rep["errors"] = sorted(set(c for c in a.g.console[mark:] if "[smp] tv" in c or "INVALID" in c or "WebGL" in c or "GL_" in c))[:30]
    (OUT / "report.json").write_text(json.dumps(t.rep, indent=1))
    print("TVSS", json.dumps({k: v for k, v in t.rep.items() if not isinstance(v, dict) or v.get("magenta", 0) > 30 or v.get("pinkish", 0) > 200}, indent=1), flush=True)


@pytest.mark.skipif(WANT not in ("dpr", "all"), reason="the dpr part runs when asked (SMP_SS_TV=dpr or all)")
def test_tv_dpr(qol):
    """devicePixelRatio 2 and 3 (its own browser context each, as the third player), plus a zoomed page."""
    from conftest import Game
    build(qol)
    OUT.mkdir(parents=True, exist_ok=True)
    rep = {}
    uid = next(u for u, n in PLAYERS if n == C3)
    for dpr in (2, 3):
        ctx = cap_frames(qol.browser.new_context(viewport={"width": 960, "height": 540}, device_scale_factor=dpr))
        try:
            ctx.add_cookies([qol.stack.cookie(uid)])
            ctx.add_init_script(NATIVE)
            g = Game(ctx.new_page(), qol.stack.base)
            g.open()
            g.wait_until(lambda: g.in_world, f"{C3} being in the world")
            page = g.page
            page.wait_for_timeout(4000)
            page.mouse.click(480, 270)
            page.wait_for_timeout(600)
            qol.con.run(f"gamemode creative {C3}")
            magenta_page(page)
            page.evaluate(PLANT, DOC)
            page.evaluate("(s) => { window.__smpTvSpike = s; }", dict(SCREEN))
            for name, pos in (("front", f"{X + 0.5} {GROUND} {Z + 0.5} 0 -12"), ("45 degrees", f"{X - 4.5} {GROUND} {Z + 1.5} -48 -5"),
                              ("grazing", f"{X - 2.7} {GROUND} {Z + 5.45} -80 -8")):
                qol.con.run(f"tp {C3} {pos}")
                page.wait_for_timeout(1800)
                im = shot(page)
                im.save(OUT / f"dpr{dpr}-{name.replace(' ', '_')}.png")
                rep[f"dpr {dpr} {name}"] = dict(count(im), size=im.size, canvas=page.evaluate(
                    "() => { const c = document.getElementById('game_frame'); return [c.width, c.height, devicePixelRatio]; }"))
            (OUT / "report-dpr.json").write_text(json.dumps(rep, indent=1))
        finally:
            ctx.close()
            time.sleep(2)
    print("TVSSDPR", json.dumps(rep, indent=1), flush=True)


@pytest.mark.skipif(WANT == "dpr", reason="only the dpr part asked for")
def test_the_tv_plays_through_a_scope_sighted_in(qol):
    """Sighted in, a scope's glass shows exactly what is behind it, so a TV seen through it must show its picture. It
    was a black lens (the 8x: a black screen with a black reticle), because the eyepiece always wrote alpha 1 over a copy
    of the screen whose TV part is the empty hole."""
    a = qol.player(A)
    a.close_any_screen()
    qol.con.run(f"gamemode survival {A}")
    build(qol)
    page = a.g.page
    if not page.evaluate("() => !!window.__ssNative"):
        unblock(a)
    use_shader(a)
    magenta_page(page)
    bad = {}
    try:
        for optic, gun in (("scope_acog_ta31", "m4a1"), ("scope_standard_8x", "m700")):
            qol.scene.clear_inv(A)
            qol.con.test("state", "gun-give", f"{A} {gun}")
            a.key("1")
            a.aim(X, GROUND, Z, at=(X, GROUND + 1, Z + 6), stand_y=GROUND, dy=1.0)
            assert qol.con.test("state", "gun-attach", f"{A} scope={optic}")["ok"]
            tv(a)
            page.wait_for_timeout(1200)
            a.grab()
            page.mouse.down(button="right")
            page.wait_for_timeout(1800)
            im = shot(page)
            page.mouse.up(button="right")
            page.wait_for_timeout(600)
            OUT.mkdir(parents=True, exist_ok=True)
            im.save(OUT / f"through-{optic}.png")
            w, h = im.size                                     # beside the reticle's lines, inside the glass
            px = [im.getpixel((w // 2 + dx, h // 2 + dy)) for dx in (-40, -28, 28, 40) for dy in (-34, -24, 24, 34)]
            green = sum(1 for r, g, b in px if g > 120 and r < 90 and b < 90)
            if green < 12:
                bad[optic] = px[:4]
            tv(a, False)
    finally:
        tv(a, False)
        qol.scene.clear_inv(A)
    assert not bad, f"the scope shows no TV picture where it looks at the screen: {bad}"


@pytest.mark.skipif(WANT == "dpr", reason="only the dpr part asked for")
def test_the_picture_stays_in_its_hole_while_the_view_shakes(qol):
    """The world is drawn with the camera's projection times the view shake (hurt tilt, view bobbing, a gun's recoil
    shake, the nausea warp: GameRenderer.renderLevel). The player element was placed with the bare projection, so the
    picture slid out of its hole whenever the view shook: a strip of the page beside the screen, the picture cut on the
    other side. Bare page (magenta here) = the hole is where the player isn't."""
    a = qol.player(A)
    a.close_any_screen()
    build(qol)
    page = a.g.page
    if not page.evaluate("() => !!window.__ssNative"):
        unblock(a)
    use_shader(a)
    magenta_page(page)
    OUT.mkdir(parents=True, exist_ok=True)
    worst = {}

    def off(im):
        """Pixels that show the picture out of place: the bare page, and (a shader pack: the hole is cut again where the
        player is, so no bare page) the dark screen block uncovered beside the picture, which sits in a light wall."""
        px, (w, h) = im.load(), im.size
        m = count(im)["magenta"]
        gx = [(x, y) for y in range(0, h, 2) for x in range(0, w, 2)
              if px[x, y][1] > 150 and px[x, y][0] < 60 and px[x, y][2] < 60]
        assert len(gx) > 2000, f"the screen left the view ({len(gx)} green samples): this frame says nothing"
        x0, x1 = min(p[0] for p in gx) - 14, max(p[0] for p in gx) + 14
        y0, y1 = min(p[1] for p in gx) - 14, max(p[1] for p in gx) + 14
        ix, iy = (x1 - x0) // 4, (y1 - y0) // 4                # not the middle: the stand-in page has a dark mark there
        dark = sum(1 for y in range(max(0, y0), min(h, y1)) for x in range(max(0, x0), min(w, x1))
                   if max(px[x, y]) < 50 and not (x0 + ix < x < x1 - ix and y0 + iy < y < y1 - iy))
        return m + dark

    def watch(name, n, gap=60):
        for i in range(n):
            im = shot(page)
            m = off(im)
            if m > worst.get(name, (-1, None))[0]:
                worst[name] = (m, im)
            page.wait_for_timeout(gap)

    try:
        qol.con.run(f"gamemode survival {A}")
        qol.con.run(f"effect clear {A}")
        a.aim(X, GROUND, Z, at=(X, GROUND + 1, Z + 6), stand_y=GROUND, dy=1.0)
        tv(a)
        page.wait_for_timeout(1000)
        a.grab()
        watch("still", 2)
        still = worst["still"][0]                               # a few dark pixels of the frame's corners
        if SHADER and still >= 20:                             # MakeUp shades the north wall as dark as the screen block
            pytest.skip(f"{TAG} shades the wall around the screen too dark to tell the bare screen block from it ({still} px still)")
        assert still < 20, f"out of place with the view still ({still} px): the rest means nothing"
        for _ in range(3):                                     # hurt: the view tilts for half a second
            qol.con.run(f"damage {A} 1")
            watch("hurt", 3, 40)
        qol.con.run(f"effect give {A} instant_health 1 3 true")
        page.keyboard.down("s")                                # walking (backwards: the screen stays in view, and out of
        #                                                        reach: no block outline over it): view bobbing
        page.wait_for_timeout(250)
        watch("walking", 3, 30)
        page.keyboard.up("s")
        page.wait_for_timeout(500)
        a.aim(X, GROUND, Z, at=(X, GROUND + 1, Z + 6), stand_y=GROUND, dy=1.0)
        a.grab()
        qol.con.run(f"effect give {A} nausea 30 0 true")        # the warp grows over a few seconds
        page.wait_for_timeout(7000)
        watch("nausea", 4, 300)
    finally:
        page.keyboard.up("s")
        qol.con.run(f"effect clear {A}")
        tv(a, False)
        qol.con.run(f"gamemode creative {A}")
    for name, (m, im) in worst.items():
        im.save(OUT / f"shake-{name}.png")
    print("out-of-place pixels, worst frame:", {k: v[0] for k, v in worst.items()})
    bad = {k: v[0] for k, v in worst.items() if v[0] > still + 10}
    assert not bad, f"the picture left its place (bare page or uncovered screen, pixels in the worst frame): {bad}"


@pytest.mark.skipif(WANT == "dpr", reason="only the dpr part asked for")
def test_the_world_stays_when_a_tv_and_a_player_are_in_view(qol):
    """MakeUp-UltraFast: with a TV on and another player in view the whole world went black (HUD and hand stayed), for
    as long as both were in view. The hole's draw turned the colour writes off under a pack and left them off until the
    next pipeline bind; with the hole as the last draw before the pack's own passes, those ran with the writes off."""
    a, b = qol.player(A), qol.player(B)
    a.close_any_screen()
    build(qol)
    page = a.g.page
    if not page.evaluate("() => !!window.__ssNative"):
        unblock(a)
    use_shader(a)
    OUT.mkdir(parents=True, exist_ok=True)

    def world(name):
        """Mean brightness of the sky and of the ground, away from the screen, HUD and hand; the worst of 4 frames."""
        worst = None
        for i in range(4):
            page.wait_for_timeout(350)
            im = shot(page)
            w, h = im.size
            v = [sum(im.crop(box).convert("L").getdata()) / (120 * 80) for box in ((60, 60, 180, 140), (60, 420, 180, 500))]
            if worst is None or sum(v) < sum(worst[0]):
                worst = (v, im)
        worst[1].save(OUT / f"world-{name}.png")
        return [round(x) for x in worst[0]]

    try:
        qol.con.run(f"tp {B} {X + 3.5} {GROUND} {Z + 4.5}")     # beside the screen, in view
        a.aim(X, GROUND, Z, at=(X, GROUND + 1, Z + 6), stand_y=GROUND, dy=1.0)
        page.wait_for_timeout(1500)
        off = world("tv-off")
        tv(a)
        page.wait_for_timeout(1500)
        on = world("tv-on")
    finally:
        tv(a, False)
        qol.con.run(f"tp {B} {X + 30} {GROUND} {Z + 30}")
    print("sky, ground brightness: TV off", off, "TV on", on)
    assert all(o > 25 for o in off), f"the world is dark without a TV: {off}"
    assert all(n > 0.6 * o for n, o in zip(on, off)), f"the world went dark with the TV on: off {off}, on {on}"
