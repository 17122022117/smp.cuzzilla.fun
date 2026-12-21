"""Thermal sights (docs/GUNS-PLAN.md § Attachments, SmpThermal): TaCZ's REAP-IR and XL50 (white hot) and FMP13 (ironbow).
Living things under the crosshair are hot when sighted in, the world around them cold, day and night; the sheets show
the rest for eyes (at the hip, raising, Z, reloading; a mob behind a wall and an armour stand stay cold; a player is hot):

    SMP_GPU=1 SMP_SITE=... .venv/bin/python -m pytest -q qol/test_thermal.py
    SMP_SHADER=MakeUp-UltraFast-9.6b.zip ...      (a site with the real packs)
    SMP_PERF=1 ... -k cost                         (frame time: thermal vs an ordinary scope)
"""
import os
import time

import pytest

from qol_fixtures import GROUND, PLAYERS
from gun_sheets import Cast, crop, grid, past_tutorial
from stack import STACK

A, B = PLAYERS[0][1], PLAYERS[1][1]
X, Z = 760, 400
SHADER = os.environ.get("SMP_SHADER", "")
OUT = STACK / "shots" / ("thermal-" + SHADER.split("-")[0].split("_")[0] if SHADER else "thermal")
OPTICS = [("scope_reap_ir", "m4a1", "white"), ("scope_xl50", "m700", "white"), ("sight_infitac_fmp13", "glock_17", "ironbow")]
BESIDE = {"scope_reap_ir": 0.2, "scope_xl50": 0.4, "sight_infitac_fmp13": 0.05}    # still on the sensor's screen


def patch(im, fx, fy, r=3):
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
            a.aim(X, GROUND, Z, at=(X, GROUND + 1, Z + 10), stand_y=GROUND, dy=0.1)   # the villager's middle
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
                    centre, side = patch(im, 0.015, 0.035), patch(im, BESIDE[optic], 0.035)   # beside the reticle's lines
                    if not hot(centre, palette) or not cold(side, palette):
                        bad.append(f"{optic} {when} {name}: villager {centre}, beside {side}")
            grid([(f"{optic} · {gun} · {when} · {name} ({t:.2f} s)", crop(im)) for name, im, t in shots],
                 OUT / f"{optic}-{when}.png", 3)
    errors = [c for c in a.g.console if "[smp] gun" in c or "INVALID" in c]
    assert not errors, errors[-3:]
    assert not bad, bad


FRAMES = """(ms) => new Promise(done => { const t = []; const step = (now) => { t.push(now);
    if (now - t[0] < ms) requestAnimationFrame(step); else { const d = t.slice(1).map((v, i) => v - t[i]).sort((a, b) => a - b);
    done({n: d.length, mean: d.reduce((a, b) => a + b, 0) / d.length, p90: d[Math.floor(d.length * 0.9)]}); } };
    requestAnimationFrame(step); })"""


@pytest.mark.skipif(not os.environ.get("SMP_PERF"), reason="SMP_PERF not set")
def test_thermal_cost(qol):
    """Frame time sighted in with a thermal sight vs an ordinary scope of the same kind (the lens path is the same, so
    the difference is the mask pass + the palette), 30 villagers in view; plain and with the CPU throttled 4x (a phone)."""
    a = qol.player(A)
    a.close_any_screen()
    qol.con.run(f"gamemode survival {A}")
    past_tutorial(a)
    qol.scene.clear_area(X, Z, r=14)
    qol.con.run("kill @e[type=!player,distance=..40,x=%d,y=%d,z=%d]" % (X, GROUND, Z))
    mob = "{NoAI:1b,Silent:1b,PersistenceRequired:1b,Invulnerable:1b,Rotation:[180f,0f]}"
    for i in range(30):
        qol.con.run(f"summon villager {X - 2.5 + i % 6} {GROUND} {Z + 9.5 + i // 6} {mob}")
    qol.con.run("time set 6000")
    page = a.g.page
    cdp = page.context.new_cdp_session(page)
    out = {}
    for optic in os.environ.get("SMP_PERF_OPTICS", "scope_acog_ta31,scope_reap_ir").split(","):
        qol.scene.clear_inv(A)
        qol.con.test("state", "gun-give", f"{A} m4a1")
        a.key("1")
        a.aim(X, GROUND, Z, at=(X, GROUND + 1, Z + 11), stand_y=GROUND, dy=0.1)
        assert qol.con.test("state", "gun-attach", f"{A} scope={optic}")["ok"]
        page.wait_for_timeout(1500)
        a.grab()
        page.mouse.down(button="right")
        page.wait_for_timeout(1500)
        heap0 = page.evaluate("() => performance.memory.usedJSHeapSize")
        if os.environ.get("SMP_PERF_TRACE"):                     # memory once a second, to the console (crash hunting)
            page.evaluate("() => setInterval(() => console.log('[mem] ' + (performance.memory.usedJSHeapSize / 1e6).toFixed(1)"
                          " + ' / ' + (performance.memory.totalJSHeapSize / 1e6).toFixed(1)), 1000)")
        for rate in (1, 4):
            cdp.send("Emulation.setCPUThrottlingRate", {"rate": rate})
            page.wait_for_timeout(1000)
            print(f"measuring {optic} cpu/{rate}", flush=True)
            try:
                out[(optic, rate)] = page.evaluate(FRAMES, 6000)
            except Exception:
                print("\n".join(a.g.console[-40:]), flush=True)       # what the page said last
                raise
        out[(optic, rate)]["heap"] = (page.evaluate("() => performance.memory.usedJSHeapSize") - heap0) / 1e6
        cdp.send("Emulation.setCPUThrottlingRate", {"rate": 1})
        page.mouse.up(button="right")
        page.wait_for_timeout(800)
    lines = [f"{o} cpu/{r}: mean {v['mean']:.2f} ms, p90 {v['p90']:.2f} ms ({v['n']} frames)"
             + (f", JS heap {v['heap']:+.1f} MB over the 14 s" if "heap" in v else "") for (o, r), v in out.items()]
    (OUT.parent / "thermal-cost.txt").write_text("\n".join(lines) + "\n")
    print("\n".join(lines))


def test_thermal_hint_once(qol):
    """The one-time hint (owner 2026-12-21): not for an ordinary scope, once for the first thermal sight in hand, never again
    (switching back to it, shooting with it)."""
    a = qol.player(A)
    a.close_any_screen()
    qol.con.run(f"gamemode survival {A}")
    past_tutorial(a)
    qol.con.test("hints", A)
    qol.scene.clear_inv(A)
    qol.con.test("state", "gun-give", f"{A} m4a1")
    qol.con.test("state", "gun-give", f"{A} ammo rifle 64")
    a.key("1")
    mark = qol.con.mark

    def hints():
        return [m for m in qol.con.logs("SMPMSG", mark) if m["to"] == A and m["key"] == "hint-thermal"]

    def switch():
        a.key("2")
        a.page.wait_for_timeout(400)
        a.key("1")
        a.page.wait_for_timeout(1200)

    assert qol.con.test("state", "gun-attach", f"{A} scope=scope_acog_ta31")["ok"]
    switch()
    assert not hints(), "an ordinary scope gave the thermal hint"
    assert qol.con.test("state", "gun-attach", f"{A} scope=scope_reap_ir")["ok"]
    switch()
    got = hints()
    assert len(got) == 1, qol.con.logs("SMPMSG", mark)
    qol.brand.assert_ok(got)
    switch()
    a.aim(X, GROUND, Z, at=(X, GROUND + 1, Z + 10), stand_y=GROUND)
    a.attack_hold(80)
    a.page.wait_for_timeout(1500)
    assert len(hints()) == 1, "the thermal hint came again"
