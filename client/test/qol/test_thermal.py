"""Thermal sights (docs/GUNS-PLAN.md § Attachments, SmpThermal): TaCZ's REAP-IR and XL50 (white hot) and FMP13 (ironbow).
Living things under the crosshair are hot when sighted in, the world around them cold, day and night; the sheets show
the rest for eyes (at the hip, raising, Z, reloading; a mob behind a wall and an armour stand stay cold; a player is hot):

    SMP_GPU=1 SMP_SITE=... .venv/bin/python -m pytest -q qol/test_thermal.py
    SMP_SHADER=MakeUp-UltraFast-9.6b.zip ...      (a site with the real packs)
"""
import os
import time

from qol_fixtures import GROUND, PLAYERS
from gun_sheets import Cast, crop, grid, past_tutorial
from stack import STACK

A, B = PLAYERS[0][1], PLAYERS[1][1]
X, Z = 760, 400
SHADER = os.environ.get("SMP_SHADER", "")
OUT = STACK / "shots" / ("thermal-" + SHADER.split("-")[0].split("_")[0] if SHADER else "thermal")
OPTICS = [("scope_reap_ir", "m4a1", "white"), ("scope_xl50", "m700", "white"), ("sight_infitac_fmp13", "glock_17", "ironbow")]


def patch(im, fx, fy, r=5):
    """Mean colour of a small square at (fx, fy) of the frame (fractions of its height from the centre)."""
    iw, ih = im.size
    x, y = int(iw / 2 + fx * ih), int(ih / 2 + fy * ih)
    px = [im.getpixel((i, j))[:3] for i in range(x - r, x + r) for j in range(y - r, y + r)]
    return tuple(sum(p[k] for p in px) / len(px) for k in range(3))


def hot(c, palette):
    return (min(c) > 170 and max(c) - min(c) < 14) if palette == "white" else (c[0] > 200 and c[1] > 140)


def cold(c, palette):
    return (max(c) < 120 and max(c) - min(c) < 14) if palette == "white" else (c[0] < 140 and c[1] < 60)


def test_thermal_sights(qol):
    a, b = qol.player(A), qol.player(B)
    for p, name in ((a, A), (b, B)):
        p.close_any_screen()
        qol.con.run(f"gamemode survival {name}")
        past_tutorial(p)
    qol.scene.clear_area(X, Z, r=14)
    qol.con.run("kill @e[type=!player,distance=..40,x=%d,y=%d,z=%d]" % (X, GROUND, Z))
    for i in range(-3, 4):                                        # the optic sheets' coloured posts, further back
        for y in range(4):
            qol.scene.set(X + i * 3, GROUND + y, Z + 16, ["red_concrete", "white_concrete", "blue_concrete"][(i + y) % 3])
    qol.scene.fill(X + 3, GROUND, Z + 7, X + 6, GROUND + 3, Z + 7, "stone")    # a wall with a mob behind it
    mob = "{NoAI:1b,Silent:1b,PersistenceRequired:1b,Invulnerable:1b,Rotation:[180f,0f]}"
    qol.con.run(f"summon villager {X + 0.5} {GROUND} {Z + 10.5} {mob}")      # under the crosshair
    qol.con.run(f"summon pig {X - 5.5} {GROUND} {Z + 9.5} {mob}")
    qol.con.run(f"summon villager {X + 4.5} {GROUND} {Z + 9.5} {mob}")       # behind the wall: cold
    qol.con.run(f"summon armor_stand {X - 2.5} {GROUND} {Z + 10.5} {{Rotation:[180f,0f]}}")   # not a heat source
    qol.con.run(f"tp {B} {X + 2.5} {GROUND} {Z + 11.5} 180 0")                # a player: hot
    if SHADER:
        for p in (a, b):
            p.g.js("(n) => window.__shaderPack(n)", SHADER)
            p.g.wait_until(lambda: (p.g.js("() => window.__shaderPackStatus()") or "\n").split("\n")[1].strip() == "Active",
                           "the shader pack active", 90000)
    page = a.g.page
    bad = []
    for when, ticks in (("day", 6000), ("night", 18000)):
        qol.con.run(f"time set {ticks}")
        for optic, gun, palette in OPTICS:
            qol.scene.clear_inv(A)
            qol.con.test("state", "gun-give", f"{A} {gun}")
            qol.con.test("state", "gun-give", f"{A} ammo rifle 64")
            qol.con.test("state", "gun-give", f"{A} ammo pistol 64")
            qol.con.test("state", "gun-give", f"{A} ammo sniper 64")
            a.key("1")
            a.aim(X, GROUND, Z, at=(X + 0.5, GROUND + 1.1, Z + 10.5), stand_y=GROUND, dy=0.5)
            assert qol.con.test("state", "gun-attach", f"{A} scope={optic}")["ok"]
            page.wait_for_timeout(1500)
            a.grab()
            with Cast(page) as c:
                page.wait_for_timeout(200)
                t0 = time.time() - c.start
                page.mouse.down(button="right")
                page.wait_for_timeout(1700)
                page.mouse.up(button="right")
                page.wait_for_timeout(400)
            shots = [(n, *c.at(t0 + d)) for n, d in (("hip", -0.1), ("aim +0.14", 0.14), ("aim +0.22", 0.22), ("sighted in", 1.5))]
            if optic != "sight_infitac_fmp13":                   # the next zoom level
                page.mouse.down(button="right")
                page.wait_for_timeout(900)
                with Cast(page) as c:
                    page.keyboard.press("z")
                    page.wait_for_timeout(1500)
                shots.append(("Z +1.4", *c.at(1.4)))
                page.keyboard.press("z")
                page.mouse.up(button="right")
                page.wait_for_timeout(900)
            a.attack_hold(60)
            page.wait_for_timeout(700)
            with Cast(page) as c:
                page.keyboard.press("r")
                page.wait_for_timeout(1200)
            shots.append(("reload +0.5", *c.at(0.5)))
            page.wait_for_timeout(2000)
            for name, im, _ in shots:
                if name in ("sighted in", "Z +1.4"):
                    centre, side = patch(im, 0, 0), patch(im, 0.32, -0.02)
                    if not hot(centre, palette) or not cold(side, palette):
                        bad.append(f"{optic} {when} {name}: villager {centre}, beside {side}")
            grid([(f"{optic} · {gun} · {when} · {name} ({t:.2f} s)", crop(im)) for name, im, t in shots],
                 OUT / f"{optic}-{when}.png", 3)
    errors = [c for c in a.g.console if "[smp] gun" in c or "INVALID" in c]
    assert not errors, errors[-3:]
    assert not bad, bad
