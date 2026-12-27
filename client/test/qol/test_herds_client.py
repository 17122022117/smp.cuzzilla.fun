"""Animal stacking as a player sees it: the tag over the animals, the look-at line, not through a wall, on a phone too.
HERD_SHOTS=<folder> keeps the pictures."""
import os
import shutil
from pathlib import Path

import pytest

from qol_fixtures import GROUND

from .test_chest_peek import lookat, wait_lines
from .test_friends import wait
from .test_herds import calm, clean, count, flock, herds, pen
from .test_shops_inputs import phone

A = "smptester"
X, Z = 5208, 2408


def shot(p, name):
    path = p.screenshot(name)
    if d := os.environ.get("HERD_SHOTS"):
        Path(d).mkdir(parents=True, exist_ok=True)
        shutil.copy(path, d)


@pytest.fixture
def farm(qol):
    """Two pens in two chunks: cows, and sheep in two colours."""
    for x in (X, X + 16):
        pen(qol, x, Z, half=4)
        qol.con.run(f"execute in minecraft:overworld run forceload add {x} {Z}")
    flock(qol, "cow", 12, x=X, z=Z)
    flock(qol, "sheep", 9, x=X + 16, z=Z)
    qol.scene.con.run(f"fill {X - 3} {GROUND - 1} {Z - 3} {X + 3} {GROUND - 1} {Z + 3} grass_block")
    calm(qol)

    def together():                                        # (7 x 7 spots: two groups may stand further apart than the 5 blocks)
        for x, kind in ((X, "cow"), (X + 16, "sheep")):
            qol.con.run(f"tp @e[type={kind},x={x},y={GROUND},z={Z},distance=..7] {x + 0.5} {GROUND} {Z + 0.5}")
        qol.con.test("state", "herd-look")
        return count(qol, X, Z)["entities"] == 1 and count(qol, X + 16, Z)["entities"] == 1

    wait(together, "both farms stand together", 60)
    assert (count(qol, X, Z)["total"], count(qol, X + 16, Z)["total"]) == (12, 9)
    yield
    for x in (X, X + 16):
        clean(qol, x, Z)
    qol.con.run("forceload remove all")


def place(qol, p, back=5.5):
    """In front of the pen, eyes on the cow's head, the world standing still."""
    name = p.name
    qol.con.run("tick unfreeze")
    qol.con.run(f"gamemode survival {name}")
    qol.scene.clear_inv(name)
    qol.con.run(f"execute in minecraft:overworld run tp {name} {X + 0.5} {GROUND} {Z - 5.5}")
    p.page.wait_for_timeout(9000)                    # (chunks, the first toasts)
    qol.con.run("tick freeze")
    h = herds(qol, X, Z)[0]
    assert h["riding"] and h["tag"] == "×12", h
    x, _, z = h["at"]
    p.aim(x - 0.5, GROUND, max(z - back, Z - 5.5) - 0.5, at=(x - 0.5, GROUND, z - 0.5), dy=1.2)
    p.page.wait_for_timeout(1200)
    return x, z


def test_the_tag_and_the_look_at_line(qol, farm):
    p = qol.player(A)
    p.close_any_screen()
    try:
        x, z = place(qol, p)
        shot(p, "herd-desktop")
        p.aim(X + 8, GROUND, Z - 8, at=(X + 8, GROUND, Z))
        p.page.wait_for_timeout(1200)
        shot(p, "herd-both-pens")
        qol.con.run(f"gamemode spectator {A}")         # (inside the pen, wherever the cow is)
        p.aim(x - 0.5, GROUND, z - 3, at=(x - 0.5, GROUND, z - 0.5), dy=0.8)
        qol.con.run(f"gamemode survival {A}")
        wait_lines(p, lambda l: "12 standing together" in l, "the look-at line")
        shot(p, "herd-close")
    finally:
        qol.con.run("tick unfreeze")


def test_not_through_a_wall(qol, farm):
    p = qol.player(A)
    p.close_any_screen()
    try:
        place(qol, p)
        qol.con.run(f"fill {X - 6} {GROUND} {Z - 4} {X + 6} {GROUND + 4} {Z - 4} stone")
        p.page.wait_for_timeout(2500)
        shot(p, "herd-wall")
        assert "12 standing together" not in lookat(p).get("lines", [])
    finally:
        qol.con.run("tick unfreeze")


def test_on_a_phone(qol, farm):
    qol.park_all()
    ctx, g, p, f = phone(qol, A, (844, 390))
    p.grab = lambda: None                            # (a phone has no mouse to catch)
    try:
        place(qol, p)
        shot(p, "herd-phone")
    finally:
        qol.con.run("tick unfreeze")
        ctx.close()
