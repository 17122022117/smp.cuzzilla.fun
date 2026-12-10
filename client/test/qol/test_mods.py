"""Mod-style gameplay pack (owner 2026-12-10, DECISIONS.md § Mod-style gameplay pack), with a real browser player:
sit on stairs/slabs, fast leaf decay after felling a tree, the durability warning, horse stats on the action bar and
the light level overlay while holding a torch.
"""
import time

import pytest

from qol_fixtures import GROUND, Box

X, Z = 3400, 200                  # its own chunks, far from every other QoL scene


def wait(cond, what, timeout=10):
    deadline = time.time() + timeout
    while not cond():
        assert time.time() < deadline, what
        time.sleep(0.25)


@pytest.fixture
def modder(qol):
    p = qol.player("smptester")
    qol.con.test("reset", "seats")
    qol.con.test("reset", "light-overlay")
    qol.con.test("reset", "horse-stats")
    qol.con.test("reset", "leaf-decay")
    qol.scene.clear_area(X, Z, r=9, h=30)
    qol.scene.clear_inv(p.name)
    qol.con.run(f"gamemode survival {p.name}")
    qol.con.run("time set noon")
    p.close_any_screen()
    yield p
    p.sneak(False)
    qol.con.test("reset", "seats")
    qol.con.test("state", "respawn", p.name)
    qol.con.run(f"gamemode survival {p.name}")
    qol.scene.clear_inv(p.name)
    p.close_any_screen()


# ------------------------------------------------------------------ sit
def test_sit_on_a_stair_then_stand_up_and_a_piston_ejects(qol, modder):
    p = modder
    stair = (X + 2, GROUND, Z)
    qol.scene.set(*stair, "oak_stairs[facing=north,half=bottom]")
    p.aim(X, GROUND, Z, at=stair, dy=0.4)
    mark = qol.con.mark
    p.use()
    wait(lambda: qol.con.player(p.name)["vehicle"] == "item_display", "sitting on the stair")
    pl = qol.con.player(p.name)
    assert abs(pl["x"] - (X + 2.5)) < 0.1 and abs(pl["z"] - (Z + 0.5)) < 0.1, pl
    # a sitting player's hips are ~0.75 above their position: on the stair's seat surface (0.5) means about -0.25
    assert GROUND - 0.4 < pl["y"] < GROUND - 0.1, f"seat height: {pl['y'] - GROUND:.2f} above the stair's bottom"
    assert abs(((pl["yaw"] + 180) % 360) - 180) < 1, f"faces away from the stair's back (south): {pl['yaw']}"
    assert any(l["event"] == "sit" for l in qol.con.logs("SMPSEAT", mark))
    viewer = qol.player("smpalt")                                      # how it looks to someone else
    viewer.aim(X + 2, GROUND, Z + 4, at=stair, dy=0.9)
    viewer.page.keyboard.press("F1")
    time.sleep(1.5)
    viewer.screenshot("mods-sitting")
    viewer.page.keyboard.press("F1")
    p.sneak(True)                                                      # sneak = stand up
    wait(lambda: qol.con.player(p.name)["vehicle"] is None, "stood up")
    p.sneak(False)
    time.sleep(0.5)
    assert qol.con.player(p.name)["y"] >= GROUND + 0.99, "put on top of the stair"
    assert qol.con.test("state", "seats") == {}
    # sit again, then a piston pushes the stair away
    p.aim(X, GROUND, Z, at=stair, dy=0.4)
    p.use()
    wait(lambda: qol.con.player(p.name)["vehicle"] == "item_display", "sitting again")
    qol.scene.set(X + 2, GROUND, Z - 1, "piston[facing=south]")
    qol.scene.set(X + 2, GROUND, Z - 2, "redstone_block")
    wait(lambda: qol.con.player(p.name)["vehicle"] is None, "the push ejects the sitter")


def test_no_seat_with_an_item_in_hand_or_on_a_top_slab(qol, modder):
    p = modder
    qol.scene.set(X + 2, GROUND, Z, "oak_slab[type=top]")
    p.aim(X, GROUND, Z, at=(X + 2, GROUND, Z), dy=0.8)
    p.use()
    time.sleep(0.8)
    assert qol.con.player(p.name)["vehicle"] is None, "sat on an upper slab"
    qol.scene.set(X + 2, GROUND, Z, "oak_slab[type=bottom]")
    qol.con.run(f"item replace entity {p.name} weapon.mainhand with dirt")
    p.aim(X, GROUND, Z, at=(X + 2, GROUND, Z), dy=0.3)
    p.use()
    time.sleep(0.8)
    assert qol.con.player(p.name)["vehicle"] is None, "sat down holding a block"


# ------------------------------------------------------------------ fast leaf decay
def test_a_felled_tree_drops_its_leaves_in_seconds_but_placed_leaves_stay(qol, modder):
    p = modder
    base = (X + 3, GROUND, Z)
    qol.con.run(f"place feature minecraft:oak {base[0]} {base[1]} {base[2]}", expect=r"(?i)placed|feature")
    box = Box(X - 1, GROUND, Z - 4, X + 7, GROUND + 9, Z + 4)
    leaves = qol.con.count(box, "oak_leaves")
    assert leaves > 10, f"the tree has {leaves} leaves"
    qol.scene.set(X - 1, GROUND + 4, Z - 4, "oak_leaves[persistent=true]")   # a player's hedge, inside the scan radius
    qol.con.run(f"item replace entity {p.name} weapon.mainhand with diamond_axe")
    p.sneak(True)                                                      # sneak-felling takes the whole tree
    p.aim(X + 2, GROUND, Z, at=base, dy=0.5, sneaking=True)
    p.mine_until_gone(base)
    p.sneak(False)
    wait(lambda: qol.con.count(Box(X + 3, GROUND, Z, X + 3, GROUND + 8, Z), "oak_log") == 0, "the tree is felled", 8)
    wait(lambda: qol.con.count(box, "oak_leaves") <= 1, "the canopy decayed", 8)
    assert qol.con.block(X - 1, GROUND + 4, Z - 4)["type"] == "oak_leaves", "placed leaves decayed"
    assert qol.con.test("state", "leaf-decay")["decayed"] >= leaves - 2


# ------------------------------------------------------------------ durability warning
def test_a_worn_pickaxe_warns_at_ten_percent(qol, modder):
    p = modder
    qol.con.run(f"item replace entity {p.name} weapon.mainhand with diamond_pickaxe[damage={1561 - 158}]")
    for i in range(2):
        qol.scene.set(X + 2 + i, GROUND, Z, "stone")
    mark = qol.con.mark
    p.aim(X, GROUND, Z, at=(X + 2, GROUND, Z), dy=0.5)
    p.mine_until_gone((X + 2, GROUND, Z))
    wait(lambda: any(l["left"] == 157 for l in qol.con.logs("SMPDURABILITY", mark)), "warned at 157 uses left")
    assert any(m["key"] == "durability-low" and "157" in m["plain"] for m in qol.con.logs("SMPMSG", mark))
    mark = qol.con.mark
    p.mine_until_gone((X + 3, GROUND, Z))
    time.sleep(0.5)
    assert not qol.con.logs("SMPDURABILITY", mark), "warned twice for the same level"


# ------------------------------------------------------------------ horse stats
def test_looking_at_a_horse_shows_its_stats(qol, modder):
    p = modder
    hx, hz = X + 4, Z
    qol.con.run(f"summon horse {hx + 0.5} {GROUND} {hz + 0.5} {{NoAI:1b,Tame:1b,Health:30f,attributes:["
                f'{{id:"minecraft:movement_speed",base:0.3}},{{id:"minecraft:jump_strength",base:0.8}},'
                f'{{id:"minecraft:max_health",base:30}}]}}', expect=r"Summoned new Horse")
    mark = qol.con.mark
    p.aim(X, GROUND, Z, at=(hx, GROUND, hz), dy=1.2)
    wait(lambda: p.name in qol.con.test("state", "horse-stats"), "stats shown")
    assert qol.con.test("state", "horse-stats")[p.name].startswith("12.6|3.6|15.0|"), qol.con.test("state", "horse-stats")
    assert any(m["key"] == "horse-stats" and "12.6 blocks/s" in m["plain"] for m in qol.con.logs("SMPMSG", mark))


# ------------------------------------------------------------------ light level overlay
def test_holding_a_torch_marks_dark_spawn_spots_until_lit(qol, modder):
    p = modder
    # a closed stone room (no sky): every floor spot is dark
    qol.scene.fill(X - 3, GROUND - 1, Z - 3, X + 3, GROUND + 3, Z + 3, "stone")
    qol.scene.fill(X - 2, GROUND, Z - 2, X + 2, GROUND + 2, Z + 2, "air")
    qol.scene.tp(p.name, X + 0.5, GROUND, Z + 0.5)
    mark = qol.con.mark
    qol.con.run(f"item replace entity {p.name} weapon.mainhand with torch")
    wait(lambda: qol.con.test("state", "light-overlay").get(p.name, {}).get("red", 0) >= 20, "red marks in the dark room")
    qol.scene.set(X, GROUND + 2, Z, "light[level=15]")                # light it up
    wait(lambda: qol.con.test("state", "light-overlay")[p.name]["red"] == 0, "lit: no red marks")
    qol.con.run(f"item replace entity {p.name} weapon.mainhand with air")
    wait(lambda: p.name not in qol.con.test("state", "light-overlay"), "nothing without a torch")
