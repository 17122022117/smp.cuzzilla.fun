"""Skeptic's probe for the optics (scopes, the lens edge, thermal sights): full-size PNG frames for eyes plus a few
numbers that say where to look first (a black or pink lens, frames of a still scene that differ). Only runs when asked:

    SMP_SS=matrix SMP_GPU=1 SMP_SITE=... .venv/bin/python -m pytest -q -s qol/test_optic_skeptic.py
    SMP_SS=matrix,scenes,views,thermal,soft       (parts; `soft` is meant for a run WITHOUT SMP_GPU)
    SMP_SS_OPTICS=scope_acog_ta31,...              (matrix: only these)
    SMP_SHADER=MakeUp-UltraFast-9.6b.zip ...       (a site with the real packs)

Frames go to the stack's shots/ss-<part>[-<pack>]/, numbers to report.json beside them.
"""
import io
import json
import os
import re
import time

import pytest
from PIL import Image, ImageChops

from qol_fixtures import GROUND, PLAYERS, VIEW
from gun_sheets import Cast, look, past_tutorial
from stack import SMP, STACK

PARTS = [p for p in os.environ.get("SMP_SS", "").split(",") if p]
pytestmark = pytest.mark.skipif(not PARTS, reason="SMP_SS not set")
A, B = PLAYERS[0][1], PLAYERS[1][1]
X, Z = 760, 400
SHADER = os.environ.get("SMP_SHADER", "")
TAG = ("-" + SHADER.split("-")[0].split("_")[0]) if SHADER else ""
ONLY = [o for o in os.environ.get("SMP_SS_OPTICS", "").split(",") if o]
PREFER = ["m4a1", "p90", "m107", "aug", "deagle", "glock_17", "ak47", "hk_mp7a1", "m1014", "kar98", "m700", "rhino357"]
SUBSET = [("scope_acog_ta31", "m4a1"), ("scope_standard_8x", "m700"), ("scope_hamr", "m4a1"), ("scope_vudu", "m107"),
          ("scope_lpvo_1_6", "p90"), ("scope_pso_1", "ak47"), ("sight_exp3", "p90"), ("sight_rmr_dot", "glock_17"),
          ("sight_t1", "m4a1"), ("scope_reap_ir", "m4a1"), ("sight_infitac_fmp13", "glock_17"), ("scope_aug_default", "aug")]


def table():
    text = (SMP / "smp/polish/src/main/resources/attachments.yml").read_text()
    names = re.findall(r"^  (\w+): scope$", text, re.M)
    fits = {g: set(v.split(", ")) for g, v in re.findall(r"^  (\w+): \[(.*)\]$", text, re.M)}
    return names, fits


def combos(per=3):
    names, fits = table()
    order = PREFER + sorted(g for g in fits if g not in PREFER)
    out = []
    for n in names:
        if ONLY and n not in ONLY:
            continue
        out += [(n, g) for g in [g for g in order if n in fits.get(g, ())][:per]]
    return out


def shot(page):
    return Image.open(io.BytesIO(page.screenshot(type="png"))).convert("RGB")


def stats(im, box=None):
    """Mean brightness, share of near-black and of pink pixels in a box (fractions of the frame)."""
    w, h = im.size
    x0, y0, x1, y1 = box or (0, 0, 1, 1)
    px = list(im.crop((int(x0 * w), int(y0 * h), int(x1 * w), int(y1 * h))).resize((96, 96)).getdata())
    n = len(px)
    return {"mean": round(sum(sum(p) for p in px) / (3 * n), 1),
            "black": round(sum(1 for p in px if max(p) < 8) / n, 3),
            "pink": round(sum(1 for p in px if p[0] > 200 and p[2] > 200 and p[1] < 90) / n, 3)}


def flicker(frames):
    """Largest share of pixels that differ by more than 48 between consecutive frames, and the pair's index."""
    worst, at = 0.0, 0
    for i in range(len(frames) - 1):
        d = ImageChops.difference(frames[i], frames[i + 1]).convert("L").point(lambda v: 255 if v > 48 else 0)
        share = sum(d.resize((160, 90), Image.BILINEAR).getdata()) / (255 * 160 * 90)
        if share > worst:
            worst, at = share, i
    return round(worst, 4), at


def use_shader(qol, players):
    for p in players if SHADER else ():
        p.g.js("(n) => window.__shaderPack(n)", SHADER)
        p.g.wait_until(lambda: (p.g.js("() => window.__shaderPackStatus()") or "\n").split("\n")[1].strip() == "Active",
                       "the shader pack active", 120000)
        p.g.page.wait_for_timeout(3000)


def errors_of(p, since=0):
    return [c for c in p.g.console[since:] if ("[smp] gun" in c and "gun pack ready before the game started" not in c)
            or "INVALID" in c or "WebGL" in c or "GL_" in c or "[smp] tv" in c]


def ready(qol, both=True):
    a = qol.player(A)
    b = qol.player(B) if both else None
    for p, name in ((a, A), (b, B)):
        if p:
            p.close_any_screen()
            qol.con.run(f"gamemode survival {name}")
            past_tutorial(p)
    return a, b


def posts(qol, z=14):
    for i in range(-3, 4):
        for y in range(4):
            qol.scene.set(X + i * 3, GROUND + y, Z + z, ["red_concrete", "white_concrete", "blue_concrete"][(i + y) % 3])


def arm(qol, a, gun, optic, at=None, dy=0.5):
    qol.scene.clear_inv(A)
    qol.con.test("state", "gun-give", f"{A} {gun}")
    for kind in ("rifle", "pistol", "sniper"):
        qol.con.test("state", "gun-give", f"{A} ammo {kind} 64")
    a.key("1")
    a.aim(X, GROUND, Z, at=at or (X, GROUND + 1, Z + 14), stand_y=GROUND, dy=dy)
    assert qol.con.test("state", "gun-attach", f"{A} scope={optic}")["ok"], (gun, optic)
    a.page.wait_for_timeout(1500)
    a.grab()


def hip_and_aimed(page, out, name, rep, n=4):
    """Stills at the hip and sighted in (`n` frames each for the flicker number); the first of each is kept."""
    frames = [shot(page) for _ in range(n)]
    frames[0].save(out / f"{name}-hip.png")
    f, i = flicker(frames)
    rep[name + " hip"] = dict(stats(frames[0]), flicker=f)
    if f > 0.02:
        frames[i].save(out / f"{name}-hip-flick-a.png")
        frames[i + 1].save(out / f"{name}-hip-flick-b.png")
    page.mouse.down(button="right")
    page.wait_for_timeout(1700)
    frames = [shot(page) for _ in range(n)]
    frames[0].save(out / f"{name}-aimed.png")
    f, i = flicker(frames)
    rep[name + " aimed"] = dict(stats(frames[0], (0.42, 0.36, 0.58, 0.64)), flicker=f)
    if f > 0.02:
        frames[i].save(out / f"{name}-aimed-flick-a.png")
        frames[i + 1].save(out / f"{name}-aimed-flick-b.png")
    page.mouse.up(button="right")
    page.wait_for_timeout(700)


def finish(out, rep, a, since=0):
    rep["errors"] = sorted(set(errors_of(a, since)))[:40]
    (out / "report.json").write_text(json.dumps(rep, indent=1))
    print("SSREPORT", out, json.dumps({k: v for k, v in rep.items() if k == "errors" or (isinstance(v, dict) and (
        v.get("flicker", 0) > 0.02 or v.get("pink", 0) > 0.01 or v.get("black", 0) > 0.5))}, indent=1), flush=True)


@pytest.mark.skipif("matrix" not in PARTS, reason="part not asked for")
def test_matrix(qol):
    """Every optic on up to three guns, at the hip and sighted in, in front of the coloured posts."""
    a, _ = ready(qol, both=False)
    qol.scene.clear_area(X, Z, r=12)
    qol.con.run("time set 6000")
    qol.con.run("weather clear")
    posts(qol)
    use_shader(qol, [a])
    out = STACK / "shots" / f"ss-matrix{TAG}"
    out.mkdir(parents=True, exist_ok=True)
    rep, mark = {}, len(a.g.console)
    for optic, gun in combos():
        arm(qol, a, gun, optic)
        hip_and_aimed(a.g.page, out, f"{optic}-{gun}", rep)
        (out / "report.json").write_text(json.dumps(rep, indent=1))
    finish(out, rep, a, mark)


def scene_sky(qol, a):
    qol.con.run("time set 6000")
    qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z + 0.5} 0 -55")


def scene_cave(qol, a):
    qol.scene.fill(X - 3, GROUND - 1, Z + 40, X + 3, GROUND + 4, Z + 60, "stone")
    qol.scene.fill(X - 2, GROUND, Z + 41, X + 2, GROUND + 3, Z + 59, "air")
    qol.scene.set(X + 1, GROUND, Z + 55, "torch")
    qol.scene.set(X - 1, GROUND + 1, Z + 57, "diamond_ore")
    qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z + 42.5} 0 0")


def scene_water(qol, a):
    qol.con.run("time set 6000")
    qol.scene.fill(X + 20, GROUND - 4, Z + 4, X + 30, GROUND - 1, Z + 14, "water")
    qol.scene.set(X + 25, GROUND - 4, Z + 10, "sea_lantern")
    qol.con.run(f"tp {A} {X + 25.5} {GROUND} {Z + 1.5} 0 25")


def scene_player(qol, a):
    qol.con.run("time set 6000")
    qol.con.run(f"tp {B} {X + 0.5} {GROUND} {Z + 7.5} 180 0")
    qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z + 0.5} 0 0")


SCENES = {"sky": scene_sky, "cave": scene_cave, "water": scene_water, "player": scene_player}


@pytest.mark.skipif("scenes" not in PARTS, reason="part not asked for")
def test_scenes(qol):
    """A dozen optics against the bright sky, in a dark cave, over water and looking at another player; then the raise in
    three points, the reload, the sprint and the third-person view of each."""
    a, b = ready(qol)
    qol.scene.clear_area(X, Z, r=12)
    qol.scene.clear_area(X + 25, Z + 9, r=8)
    qol.con.run("weather clear")
    posts(qol)
    use_shader(qol, [a, b])
    out = STACK / "shots" / f"ss-scenes{TAG}"
    out.mkdir(parents=True, exist_ok=True)
    rep, mark = {}, len(a.g.console)
    page = a.g.page
    want = [c for c in SUBSET if not ONLY or c[0] in ONLY]
    for optic, gun in want:
        arm(qol, a, gun, optic)
        for name, build in SCENES.items():
            qol.con.run(f"tp {B} {X + 30} {GROUND} {Z - 30}")
            build(qol, a)
            page.wait_for_timeout(1200)
            a.grab()
            hip_and_aimed(page, out, f"{optic}-{gun}-{name}", rep, n=3)
        qol.con.run(f"tp {B} {X + 30} {GROUND} {Z - 30}")
        qol.con.run("time set 6000")
        a.aim(X, GROUND, Z, at=(X, GROUND + 1, Z + 14), stand_y=GROUND, dy=0.5)
        with Cast(page) as c:                                  # the raise, the way back, a reload, a sprint
            page.wait_for_timeout(200)
            t0 = c.now()
            page.mouse.down(button="right")
            page.wait_for_timeout(1300)
            t1 = c.now()
            page.mouse.up(button="right")
            page.wait_for_timeout(700)
            a.attack_hold(60)
            page.wait_for_timeout(600)
            t2 = c.now()
            page.keyboard.press("r")
            page.wait_for_timeout(1800)
            page.wait_for_timeout(1200)
            t3 = c.now()
            page.keyboard.down("Control")            # sprint (Ctrl, like vanilla)
            page.keyboard.down("w")
            page.wait_for_timeout(1300)
            page.keyboard.up("w")
            page.keyboard.up("Control")
            page.wait_for_timeout(300)
        for label, t in ([(f"raise+{d:.2f}", t0 + d) for d in (0.06, 0.12, 0.18, 0.26)] + [(f"lower+{d:.2f}", t1 + d) for d in (0.06, 0.14, 0.24)]
                         + [(f"reload+{d:.1f}", t2 + d) for d in (0.4, 0.9, 1.4)] + [(f"run+{d:.1f}", t3 + d) for d in (0.5, 0.9, 1.2)]):
            c.at(t)[0].save(out / f"{optic}-{gun}-move-{label}.png")
        a.aim(X, GROUND, Z, at=(X, GROUND + 1, Z + 14), stand_y=GROUND, dy=0.5)
        for i in (1, 2):                                       # F5: behind, then in front
            page.keyboard.press("F5")
            page.wait_for_timeout(700)
            shot(page).save(out / f"{optic}-{gun}-f5-{i}.png")
        page.keyboard.press("F5")
        page.wait_for_timeout(400)
        look(qol, B, (X + 1.3, GROUND + 1.6, Z + 1.4), (X + 0.35, GROUND + 1.3, Z + 0.9))    # in A's hands, close
        b.page.wait_for_timeout(900)
        shot(b.page).save(out / f"{optic}-{gun}-world-hands.png")
        a.key("q")                                             # dropped
        look(qol, B, (X + 1.6, GROUND + 1.0, Z + 2.6), (X + 0.5, GROUND + 0.35, Z + 3.0))
        b.page.wait_for_timeout(2200)
        shot(b.page).save(out / f"{optic}-{gun}-world-dropped.png")
        qol.con.run(f"kill @e[type=item,distance=..20,x={X},y={GROUND},z={Z}]")
        (out / "report.json").write_text(json.dumps(rep, indent=1))
    finish(out, rep, a, mark)


def reboot(p, options):
    """Reload the page with these options.txt lines changed (the game reads them at boot)."""
    page = p.g.page
    page.evaluate("""(o) => { const k = 'mc:/options.txt'; let s = localStorage.getItem(k) || '';
        for (const [n, v] of Object.entries(o)) { const re = new RegExp('^' + n + ':.*$', 'm');
            s = re.test(s) ? s.replace(re, n + ':' + v) : s + (s.endsWith('\\n') || !s ? '' : '\\n') + n + ':' + v + '\\n'; }
        localStorage.setItem(k, s); }""", options)
    page.reload()
    deadline, last = time.time() + 300, -1
    while time.time() < deadline:
        try:
            n = page.evaluate("() => window.__smpTv ? window.__smpTv.frames : -1")
        except Exception:  # noqa: BLE001 - the page is mid-navigation
            n = -1
        if n > 200 and n > last >= 0:
            break
        last = n
        page.wait_for_timeout(2000)
    else:
        raise AssertionError("the game didn't come back after the reload")
    page.wait_for_timeout(6000)


VIEWS = {"16x9": (1280, 720), "21x9": (1720, 720), "portrait": (390, 844), "landscape": (844, 390)}
SETS = {"fov70-gui0-bob": {"fov": "0.0", "guiScale": "0", "bobView": "true"},
        "fov110-gui1-nobob": {"fov": "1.0", "guiScale": "1", "bobView": "false"},
        "fov110-gui4-bob": {"fov": "1.0", "guiScale": "4", "bobView": "true"},
        "fov70-gui2-nobob": {"fov": "0.0", "guiScale": "2", "bobView": "false"}}


@pytest.mark.skipif("views" not in PARTS, reason="part not asked for")
def test_views(qol):
    """FOV 70 / 110, GUI scale 1-4, view bobbing on / off, each at 16:9, 21:9, phone portrait and phone landscape."""
    a, _ = ready(qol, both=False)
    qol.scene.clear_area(X, Z, r=12)
    qol.con.run("time set 6000")
    qol.con.run("weather clear")
    posts(qol)
    out = STACK / "shots" / f"ss-views{TAG}"
    out.mkdir(parents=True, exist_ok=True)
    rep, mark = {}, len(a.g.console)
    page = a.g.page
    want = [c for c in SUBSET[:8] if not ONLY or c[0] in ONLY]
    try:
        for sname, opts in SETS.items():
            reboot(a, opts)
            a.grab()
            use_shader(qol, [a])
            rep[sname + " options"] = page.evaluate("() => (localStorage.getItem('mc:/options.txt') || '').split('\\n').filter(l => /^(fov|guiScale|bobView):/.test(l))")
            for optic, gun in want:
                arm(qol, a, gun, optic)
                for vname, (w, h) in VIEWS.items():
                    page.set_viewport_size({"width": w, "height": h})
                    page.wait_for_timeout(1500)
                    hip_and_aimed(page, out, f"{sname}-{vname}-{optic}-{gun}", rep, n=2)
                page.set_viewport_size({"width": VIEW[0], "height": VIEW[1]})
                page.wait_for_timeout(1200)
                page.mouse.down(button="right")                # walking while sighted in: bobbing on / off
                page.wait_for_timeout(1500)
                page.keyboard.down("w")
                with Cast(page) as c:
                    page.wait_for_timeout(900)
                page.keyboard.up("w")
                page.mouse.up(button="right")
                for d in (0.3, 0.5, 0.7):
                    c.at(d)[0].save(out / f"{sname}-walk-{optic}-{gun}-{d}.png")
                page.wait_for_timeout(500)
                (out / "report.json").write_text(json.dumps(rep, indent=1))
    finally:
        page.set_viewport_size({"width": VIEW[0], "height": VIEW[1]})
        reboot(a, SETS["fov70-gui0-bob"])
    finish(out, rep, a, mark)


def centre(im, fx=0.0, fy=0.0, r=4):
    w, h = im.size
    x, y = int(w / 2 + fx * h), int(h / 2 + fy * h)
    px = [im.getpixel((i, j)) for i in range(x - r, x + r) for j in range(y - r, y + r)]
    return tuple(round(sum(p[k] for p in px) / len(px)) for k in range(3))


THERMALS = [("scope_reap_ir", "m4a1"), ("scope_xl50", "m700"), ("sight_infitac_fmp13", "glock_17")]


@pytest.mark.skipif("thermal" not in PARTS, reason="part not asked for")
def test_thermal_hides(qol):
    """What a thermal sight shows of things it must and must not show: the other player plain, invisible, in spectator
    mode, behind a wall, behind glass, stained glass, leaves and water; fire and lava; day and night. Colours of a patch
    on the other player's chest go to the report (a little beside the reticle's lines)."""
    a, b = ready(qol)
    qol.scene.clear_area(X, Z, r=14)
    qol.con.run("kill @e[type=!player,distance=..40,x=%d,y=%d,z=%d]" % (X, GROUND, Z))
    qol.con.run("weather clear")
    posts(qol, 16)
    qol.scene.set(X - 3, GROUND, Z + 8, "fire")
    qol.scene.set(X - 5, GROUND, Z + 8, "campfire")
    qol.scene.fill(X + 3, GROUND - 1, Z + 8, X + 4, GROUND - 1, Z + 8, "lava")
    mob = "{NoAI:1b,Silent:1b,PersistenceRequired:1b,Invulnerable:1b,Rotation:[180f,0f]}"
    qol.con.run(f"summon cow {X - 1.5} {GROUND} {Z + 9.5} {mob}")
    use_shader(qol, [a, b])
    out = STACK / "shots" / f"ss-thermal{TAG}"
    out.mkdir(parents=True, exist_ok=True)
    rep, mark = {}, len(a.g.console)
    page = a.g.page
    spot = (X, GROUND, Z + 8)

    def cover(block):
        qol.scene.fill(X - 1, GROUND, Z + 5, X + 1, GROUND + 2, Z + 5, block)

    cases = [("plain", None, None), ("invisible", "effect", None), ("invisible in armour", "armour", None),
             ("spectator", "spectator", None), ("behind stone", None, "stone"), ("behind glass", None, "glass"),
             ("behind stained glass", None, "red_stained_glass"), ("behind leaves", None, "oak_leaves[persistent=true]"),
             ("behind water", None, "water"), ("behind a glass pane", None, "glass_pane"), ("behind iron bars", None, "iron_bars")]
    for when, ticks in (("day", 6000), ("night", 18000)):
        qol.con.run(f"time set {ticks}")
        for optic, gun in THERMALS:
            arm(qol, a, gun, optic, at=(X, GROUND + 1, Z + 8), dy=0.25)
            for name, how, block in cases if when == "day" else cases[:2]:
                qol.con.run(f"gamemode survival {B}")
                qol.con.run(f"effect clear {B}")
                qol.con.run(f"clear {B}")
                qol.con.run(f"tp {B} {spot[0] + 0.5} {spot[1]} {spot[2] + 0.5} 180 0")
                cover("air")
                if how in ("effect", "armour"):
                    qol.con.run(f"effect give {B} invisibility 600 0 true")
                if how == "armour":
                    qol.con.run(f"item replace entity {B} armor.chest with iron_chestplate")
                if how == "spectator":
                    qol.con.run(f"gamemode spectator {B}")
                    qol.con.run(f"tp {B} {spot[0] + 0.5} {spot[1]} {spot[2] + 0.5} 180 0")
                if block:
                    cover(block)
                page.wait_for_timeout(1500)
                im = shot(page)
                im.save(out / f"{when}-{optic}-{name.replace(' ', '_')}-hip.png")
                page.mouse.down(button="right")
                page.wait_for_timeout(1700)
                im = shot(page)
                page.mouse.up(button="right")
                page.wait_for_timeout(600)
                im.save(out / f"{when}-{optic}-{name.replace(' ', '_')}-aimed.png")
                rep[f"{when} {optic} {name}"] = {"chest": centre(im, 0.02, 0.03), "far beside": centre(im, 0.05, -0.2)}
            cover("air")
            (out / "report.json").write_text(json.dumps(rep, indent=1))
    qol.con.run(f"gamemode survival {B}")
    qol.con.run(f"effect clear {B}")
    finish(out, rep, a, mark)


@pytest.mark.skipif("soft" not in PARTS, reason="part not asked for")
def test_webgl_errors_and_context_loss(qol):
    """Aim every kind of optic and collect what WebGL says (run without SMP_GPU for the software renderer); then lose
    and restore the context while sighted in: the scope must work again."""
    a, _ = ready(qol, both=False)
    qol.scene.clear_area(X, Z, r=12)
    qol.con.run("time set 6000")
    posts(qol)
    use_shader(qol, [a])
    out = STACK / "shots" / f"ss-soft{TAG}{'-gpu' if os.environ.get('SMP_GPU') == '1' else ''}"
    out.mkdir(parents=True, exist_ok=True)
    rep, mark = {}, len(a.g.console)
    page = a.g.page
    page.evaluate("""() => { const gl = document.getElementById('game_frame').getContext('webgl2'); window.__ssErr = [];
        window.__ssPoll = setInterval(() => { const e = gl.getError(); if (e) { window.__ssErr.push(e); } }, 50); }""")
    for optic, gun in [c for c in SUBSET if not ONLY or c[0] in ONLY]:
        arm(qol, a, gun, optic)
        before = len(a.g.console)
        hip_and_aimed(page, out, f"{optic}-{gun}", rep, n=2)
        rep[f"{optic}-{gun} console"] = sorted(set(errors_of(a, before)))[:10]
        rep[f"{optic}-{gun} glGetError"] = page.evaluate("() => { const e = window.__ssErr; window.__ssErr = []; return e; }")
        (out / "report.json").write_text(json.dumps(rep, indent=1))
    page.evaluate("() => clearInterval(window.__ssPoll)")
    arm(qol, a, "m4a1", "scope_acog_ta31")
    page.mouse.down(button="right")
    page.wait_for_timeout(1700)
    shot(page).save(out / "loss-0-before.png")
    before = len(a.g.console)
    page.evaluate("() => { const gl = document.getElementById('game_frame').getContext('webgl2');"
                  " window.__ssLose = gl.getExtension('WEBGL_lose_context'); window.__ssLose.loseContext(); }")
    page.wait_for_timeout(2500)
    shot(page).save(out / "loss-1-lost.png")
    page.evaluate("() => window.__ssLose.restoreContext()")
    for i, wait in enumerate((3000, 12000, 30000)):
        page.wait_for_timeout(wait)
        im = shot(page)
        im.save(out / f"loss-{i + 2}-restored.png")
        rep[f"restored +{wait} ms"] = stats(im, (0.42, 0.36, 0.58, 0.64))
    page.mouse.up(button="right")
    rep["context loss console"] = a.g.console[before:][-25:]
    rep["context lost now"] = page.evaluate("() => document.getElementById('game_frame').getContext('webgl2').isContextLost()")
    finish(out, rep, a, mark)
