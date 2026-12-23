"""Screenshot sheets of every gun from every side (docs/GUNS-PLAN.md): in first person through all its actions (hip, aim,
shots, both reloads, inspect, running, putting it away) and in the world (someone's hands from eight sides and above, bare
and fully fitted, lying on the ground, in an item frame). For eyes, so it only runs when asked:

    SMP_SHEETS=all SMP_GPU=1 SMP_SITE=... .venv/bin/python -m pytest -q qol/test_gun_sheets.py
    SMP_SHEETS=m4a1,ak47 ...
"""
import math
import os

import pytest
import yaml

from qol_fixtures import GROUND, PLAYERS
from gun_sheets import past_tutorial, Cast, crop, grid, look, server_table
from stack import SMP, STACK

WANT = os.environ.get("SMP_SHEETS", "")
pytestmark = pytest.mark.skipif(not WANT, reason="SMP_SHEETS not set")
A, B = PLAYERS[0][1], PLAYERS[1][1]
X, Z = 760, 400
OUT = STACK / "shots" / "guns"
TYPES, FITS = server_table()
GUNS = yaml.safe_load((SMP / "smp/polish/src/main/resources/gun-actions.yml").read_text())["guns"]
AMMO = {g: v.get("ammo") for g, v in yaml.safe_load((SMP / "smp/polish/src/main/resources/config.yml").read_text())["guns"]["list"].items()}
PICK = [g for g in sorted(GUNS) if WANT == "all" or g in WANT.split(",")]


def kit(gun):
    """The first part of every kind that fits."""
    out = {}
    for a in FITS.get(gun, []):
        out.setdefault(TYPES[a], a)
    return ";".join(f"{t}={a}" for t, a in out.items())


def length(gun, empty):
    """Seconds the gun's reload takes in all."""
    r = GUNS[gun]["reload"]
    if "loop" in r:
        return r.get("intro", 0.5) + 2 * r["loop"] + r.get("ending", 0.5)
    return r["empty_cool_0" if empty else "cool_0"]


@pytest.fixture(scope="module")
def stage(qol):
    a, b = qol.player(A), qol.player(B)
    for p in (a, b):
        p.close_any_screen()
        qol.con.run(f"gamemode survival {A if p is a else B}")
        past_tutorial(p)
        qol.con.run(f"gamemode {'survival' if p is a else 'spectator'} {A if p is a else B}")
    qol.scene.clear_area(X, Z, r=12)
    qol.con.run("time set 6000")
    for i in range(-4, 5):
        for y in range(4):
            qol.scene.set(X + i * 3, GROUND + y, Z + 14, ["red_concrete", "white_concrete", "blue_concrete"][(i + y) % 3])
    return qol, a, b


@pytest.mark.parametrize("gun", PICK)
def test_gun(stage, gun):
    qol, a, b = stage
    page = a.g.page
    seen = [len(p.g.console) for p in (a, b)]
    qol.scene.clear_inv(A)
    qol.con.run("kill @e[type=item]")
    qol.con.run("kill @e[type=item_frame]")
    qol.con.test("state", "gun-give", f"{A} {gun}")
    qol.con.test("state", "gun-give", f"{A} ammo {AMMO[gun]} 64")
    qol.con.run(f"effect give {A} minecraft:saturation 5 5 true")
    a.key("2")
    a.aim(X, GROUND, Z, at=(X, GROUND + 1, Z + 14), stand_y=GROUND, dy=0.5)
    a.grab()
    page.wait_for_timeout(300)
    view = []

    def cast(act, times, name):
        with Cast(page) as c:
            t0 = act(c) or 0
            page.wait_for_timeout(int(max(times) * 1000) + 250)
        for t in times:
            im, at = c.at(t0 + t)
            view.append((f"{gun} · {name} {at - t0:+.2f} s", crop(im)))

    def key(k):
        def f(c):
            page.keyboard.press(k)
            return c.now()
        return f

    cast(key("1"), [0.1, 0.25, 0.5, 1.2], "draw")

    def aim(c):
        t = c.now()
        page.mouse.down(button="right")
        return t
    cast(aim, [0.1, 0.2, 0.3, 1.2], "aim")

    def fire(c):
        t = c.now()
        page.mouse.down()
        page.wait_for_timeout(50)
        page.mouse.up()
        return t
    cast(fire, [0.04, 0.12, 0.3, 0.7], "fire, aimed")
    page.mouse.up(button="right")
    page.wait_for_timeout(1300)
    n = length(gun, False)
    cast(key("r"), [n * k for k in (0.12, 0.3, 0.45, 0.6, 0.75, 0.9, 1, 1.1)], "reload")
    page.wait_for_timeout(1000)
    cast(fire, [0.04, 0.12, 0.3, 0.7], "fire, hip")
    assert qol.con.test("state", "gun-mag", f"{A} 0")["ok"]
    page.wait_for_timeout(1200)
    n = length(gun, True)
    cast(key("r"), [n * k for k in (0.12, 0.3, 0.45, 0.6, 0.75, 0.9, 1, 1.1)], "reload, empty")
    page.wait_for_timeout(int(n * 1000) if "loop" in GUNS[gun]["reload"] else 800)
    cast(key("i"), [0.3, 0.8, 1.3, 1.8, 2.3, 2.8, 3.4, 4.0], "inspect")

    page.wait_for_timeout(1500)

    def run(c):
        page.keyboard.down("Control")                              # the sprint key (Ctrl, like vanilla)
        page.keyboard.down("w")
        return c.now()
    cast(run, [0.15, 0.3, 0.6, 1.0], "run")
    page.keyboard.up("w")
    page.keyboard.up("Control")
    cast(key("2"), [0.05, 0.1, 0.15, 0.2, 0.25, 0.3, 0.4, 0.6], "put away")
    grid(view, OUT / "view" / f"{gun}.png", 8, 400, 250)

    # ---- in the world, through B's eyes
    world = []
    a.key("1")
    a.aim(X, GROUND, Z, at=(X, GROUND + 1.62, Z + 14), stand_y=GROUND, dy=0)
    for parts in ("", kit(gun)):
        assert qol.con.test("state", "gun-attach", f"{A} {parts}".strip())["ok"], parts
        for i in range(9):
            t = math.radians(i * 45)
            eye = (X + 0.5 + 1.7 * math.sin(t), GROUND + 1.6, Z + 0.8 + 1.7 * math.cos(t)) if i < 8 else (X + 0.3, GROUND + 3, Z + 1.0)
            look(qol, B, eye, (X + 0.35, GROUND + 1.25, Z + 0.9))
            b.page.wait_for_timeout(700 if i == 0 else 260)
            with Cast(b.page) as c:
                b.page.wait_for_timeout(120)
            side = f"{i * 45} deg" if i < 8 else "above"
            world.append((f"{gun} · {'fitted' if parts else 'bare'} · {side}", crop(c.at(9)[0], 0.5, 0.5, 0.75)))
    qol.scene.set(X + 6, GROUND + 1, Z + 3, "oak_planks")
    qol.con.run(f"summon item_frame {X + 6} {GROUND + 1} {Z + 2} {{Facing:2b}}")
    qol.con.run(f"item replace entity @e[type=item_frame,limit=1] contents from entity {A} weapon.mainhand")
    look(qol, B, (X + 6.5, GROUND + 1.5, Z + 1.5), (X + 6.5, GROUND + 1.5, Z + 3))
    b.page.wait_for_timeout(700)
    with Cast(b.page) as c:
        b.page.wait_for_timeout(120)
    world.append((f"{gun} · item frame", crop(c.at(9)[0], 0.5, 0.5, 0.9)))
    look(qol, B, (X + 2.4, GROUND + 1.1, Z + 2.6), (X + 0.5, GROUND + 0.4, Z + 3.4))
    a.key("q")
    with Cast(b.page) as c:
        b.page.wait_for_timeout(2600)
    for t in (1.6, 2.0, 2.5):
        world.append((f"{gun} · dropped", crop(c.at(t)[0], 0.5, 0.5, 0.9)))
    grid(world, OUT / "world" / f"{gun}.png", 9, 400, 250)
    errors = [c for p, n in zip((a, b), seen) for c in p.g.console[n:] if ("[smp] gun" in c and "gun pack ready before the game started" not in c) or "INVALID" in c]
    assert not errors, errors[-3:]
