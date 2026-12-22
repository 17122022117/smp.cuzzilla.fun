"""Screenshot sheets of every optic (docs/GUNS-PLAN.md § Attachments): at the hip, opening, half aimed, sighted in, and in
the middle of running and reloading. For eyes, not for asserts, so it only runs when asked:

    SMP_SHEETS=all SMP_GPU=1 SMP_SITE=... .venv/bin/python -m pytest -q qol/test_optic_sheets.py
    SMP_SHEETS=scope_acog_ta31,sight_rmr_dot ...
    SMP_SHADER=MakeUp-UltraFast-9.6b.zip SMP_SHEETS=...    (needs a site with the real packs)

Frames come from a DevTools screencast: a screenshot takes longer than the whole aim does.
"""
import math
import os
import re
import time

import pytest

from qol_fixtures import GROUND, PLAYERS, gun_errors
from gun_sheets import Cast, crop, grid, look, past_tutorial
from stack import SMP, STACK

WANT = os.environ.get("SMP_SHEETS", "")
pytestmark = pytest.mark.skipif(not WANT, reason="SMP_SHEETS not set")
A, B = PLAYERS[0][1], PLAYERS[1][1]
X, Z = 760, 400
SHADER = os.environ.get("SMP_SHADER", "")
OUT = STACK / "shots" / ("optics-" + SHADER.split("-")[0].split("_")[0] if SHADER else "optics")


ZOOMS = {"scope_amg_10", "scope_hamr", "scope_mk5hd", "scope_vudu", "scope_xm157", "scope_elcan_4x", "scope_lpvo_1_6",
         "scope_standard_8x", "scope_reap_ir", "scope_xl50"}


def optics():
    """(optic, a gun that takes it), from the server's own table."""
    text = (SMP / "smp/polish/src/main/resources/attachments.yml").read_text()
    names = re.findall(r"^  (\w+): scope$", text, re.M)
    fits = {g: set(v.split(", ")) for g, v in re.findall(r"^  (\w+): \[(.*)\]$", text, re.M)}
    first = ["m4a1", "m700", "glock_17"] + sorted(fits)
    out = [(n, next((g for g in first if n in fits[g]), None)) for n in names]
    return [o for o in out if o[1] and (WANT == "all" or o[0] in WANT.split(","))]


def test_sheets(qol):
    a, b = qol.player(A), qol.player(B)
    for p, name in ((a, A), (b, B)):
        p.close_any_screen()
        qol.con.run(f"gamemode survival {name}")
        past_tutorial(p)
    qol.con.run(f"gamemode spectator {B}")
    qol.scene.clear_area(X, Z, r=12)
    qol.con.run(f"gamemode survival {A}")
    qol.con.run("time set 6000")
    for i in range(-3, 4):                                        # something to look at: coloured posts at 14 blocks
        for y in range(4):
            qol.scene.set(X + i * 3, GROUND + y, Z + 14, ["red_concrete", "white_concrete", "blue_concrete"][(i + y) % 3])
    OUT.mkdir(parents=True, exist_ok=True)
    for p in (a, b) if SHADER else ():
        p.g.js("(n) => window.__shaderPack(n)", SHADER)
        p.g.wait_until(lambda: (p.g.js("() => window.__shaderPackStatus()") or "\n").split("\n")[1].strip() == "Active",
                       "the shader pack active", 90000)
    page = a.g.page
    for optic, gun in optics():
        qol.scene.clear_inv(A)
        qol.con.test("state", "gun-give", f"{A} {gun}")
        qol.con.test("state", "gun-give", f"{A} ammo rifle 64")
        a.key("1")
        a.aim(X, GROUND, Z, at=(X, GROUND + 1, Z + 14), stand_y=GROUND, dy=0.5)
        assert qol.con.test("state", "gun-attach", f"{A} scope={optic}")["ok"]
        page.wait_for_timeout(1500)
        a.grab()
        shots = []
        with Cast(page) as c:
            page.wait_for_timeout(200)
            t0 = time.time() - c.start
            page.mouse.down(button="right")
            page.wait_for_timeout(1500)
            page.mouse.up(button="right")
            page.wait_for_timeout(500)
        shots += [(n, *c.at(t0 + d)) for n, d in (("hip", -0.1), ("aim +0.08", 0.08), ("aim +0.14", 0.14), ("aim +0.22", 0.22),
                                                  ("sighted in", 1.3))]
        if optic in ZOOMS:                                       # its other sight / the next level
            page.mouse.down(button="right")
            page.wait_for_timeout(900)
            with Cast(page) as c:
                page.keyboard.press("z")
                page.wait_for_timeout(1500)
            shots += [("Z +0.2", *c.at(0.2)), ("Z +1.4", *c.at(1.4))]
            page.keyboard.press("z")
            page.mouse.up(button="right")
            page.wait_for_timeout(900)
        a.attack_hold(60)                                        # one round gone, so there's something to reload
        page.wait_for_timeout(700)
        with Cast(page) as c:
            page.keyboard.press("r")
            page.wait_for_timeout(1800)
        shots += [("reload +0.5", *c.at(0.5)), ("reload +1.2", *c.at(1.2))]
        page.wait_for_timeout(1500)
        with Cast(page) as c:
            page.keyboard.down("Control")            # sprint (Ctrl, like vanilla)
            page.keyboard.down("w")
            page.wait_for_timeout(1300)
            page.keyboard.up("w")
            page.keyboard.up("Control")
        shots += [("run +0.8", *c.at(0.8)), ("run +1.2", *c.at(1.2))]
        shots = [(n, crop(im), t) for n, im, t in shots]
        a.aim(X, GROUND, Z, at=(X, GROUND + 1.62, Z + 14), stand_y=GROUND, dy=0)
        for i, deg in enumerate((90, 45, 180, 225, 270, 315)):   # the model from the sides, in A's hands, close up
            t = math.radians(deg)
            mid = (X + 0.2, GROUND + 1.5, Z + 1.2)
            look(qol, B, (mid[0] + 0.8 * math.sin(t), mid[1] + 0.15, mid[2] + 0.8 * math.cos(t)), mid)
            b.page.wait_for_timeout(700 if i == 0 else 260)
            with Cast(b.page) as c:
                b.page.wait_for_timeout(120)
                c.some()
            shots.append((f"from {deg} deg", crop(c.at(9)[0], 0.5, 0.5, 0.9), 0))
        grid([(f"{optic} · {gun} · {name} ({t:.2f} s)", im) for name, im, t in shots], OUT / f"{optic}.png", 4)
    errors = gun_errors(a.g.console)
    assert not errors, errors[-3:]
