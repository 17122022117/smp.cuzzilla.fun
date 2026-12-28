"""A lucky block's trap beside a parked car. The trap asks the other features which blocks it may change by firing an explosion event;
nothing explodes, and a car must know that. A real blast (a bed in the Nether, a respawn anchor) still hurts it. Raw client.
"""
import time

import pytest

from qol_fixtures import GROUND, WORLD

from .test_friends import Net, wait

X, Z = 4400, 900                                     # its own chunks
ME = "lucky_driver"


@pytest.fixture(scope="module")
def me(qol):
    qol.park_all()
    n = Net(qol, ME)
    yield n
    n.c.close()
    time.sleep(1)


@pytest.fixture
def ready(qol, me):
    qol.con.test("reset", "lucky")
    qol.scene.clear_inv(ME)
    qol.con.run(f"effect give {ME} resistance 600 4 true")
    yield me
    qol.con.test("reset", "lucky")
    qol.con.test("reset", "garage")
    qol.con.run(f"execute in minecraft:overworld run tp {ME} {X + 0.5} {GROUND} {Z - 20}")


def park(qol, x, y, z):
    return qol.con.test("state", "garage-spawn", ME, "cagouille", x, y, z)["id"]


def health(qol, cid):
    return next(c for c in qol.con.test("state", "garage")["cars"] if c["id"] == cid)["health"]


@pytest.mark.parametrize("trap,block", [("cage", "iron_bars"), ("pit", "water"), ("lava", "lava")])
def test_a_trap_is_no_blast_to_a_car(qol, ready, trap, block):
    y = GROUND + 12                                  # (stone to stand on: the pit needs depth, the flat world has none)
    qol.scene.clear_area(X, Z, r=12, h=30)
    qol.scene.fill(X - 10, GROUND, Z - 8, X + 10, y - 1, Z + 11, "stone")
    qol.con.test("state", "lucky-place", f"{X} {y} {Z}")
    qol.scene.tp(ME, X - 1.5, y, Z + 0.5, facing=(X + 0.5, y + 1.6, Z + 0.5))
    car = park(qol, X - 1, y, Z + 6)
    time.sleep(0.5)
    full = health(qol, car)
    qol.con.test("state", "lucky-next", trap)
    mark = qol.con.mark
    assert qol.con.test("break", ME, X, y, Z)["broke"]
    done = wait(lambda: [e for e in qol.con.logs("SMPLUCKY", mark) if e["event"] == "opened"], "it springs", 15)
    assert done[0]["detail"] not in ("failed", "0 blocks"), done
    time.sleep(0.5)
    after = health(qol, car)
    sprang = qol.con.test("count", WORLD, X - 8, y - 11, Z - 6, X + 6, y + 4, Z + 4, block)["total"]
    qol.scene.clear_area(X, Z, r=12, h=30)
    assert sprang > 0, "the trap really sprang"
    assert after == full


@pytest.mark.parametrize("block,world", [("red_bed[part=foot,facing=east]", "the_nether"), ("respawn_anchor[charges=1]", "overworld")])
def test_a_real_blast_still_hurts_a_car(qol, ready, block, world):
    con = qol.con
    ow = f"execute in minecraft:{world} run "
    con.run(ow + "forceload add 180 180 224 224", expect=r"(?i)chunk|force")
    con.run(ow + "fill 194 98 194 210 106 210 air")
    con.run(ow + "fill 194 97 194 210 97 210 bedrock")
    con.run(ow + f"tp {ME} 200.5 98 200.5")
    con.run(ow + f"setblock 202 98 200 {block}")
    if "bed" in block:
        con.run(ow + "setblock 203 98 200 red_bed[part=head,facing=east]")
    time.sleep(4)                                    # (a new world: the server takes no click for up to 60 ticks)
    car = park(qol, 202, 98, 206)
    time.sleep(0.5)
    full = health(qol, car)
    ready.click_block(202, 98, 200)
    time.sleep(1)
    assert health(qol, car) < full
