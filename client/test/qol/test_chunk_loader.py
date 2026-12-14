"""Chunk loaders (owner, 2026-12-09): an expensive crafted lodestone keeps its own chunk loaded (smp-polish ChunkLoaders).

Real crafting-table clicks in the browser client, real placing and breaking; the "does it keep running" check is a
furnace that keeps smelting while nobody is near, next to a control furnace in an unloaded chunk that doesn't.
"""
import time

import pytest

from qol_fixtures import GROUND

X, Z = 2200, 8                    # chunk 137, 0 (its own chunks: nothing else in the suite is out here)
TABLE = (X, GROUND, Z + 2)
# grid cell (row-major) -> ingredient; each sits alone in inventory.<cell> so plain clicks move exactly one
RECIPE = ["obsidian", "ender_eye", "obsidian",
          "diamond_block", "netherite_ingot", "diamond_block",
          "obsidian", "diamond_block", "obsidian"]


@pytest.fixture
def builder(qol):
    p = qol.player("smptester")
    qol.con.test("reset", "loaders")
    qol.scene.clear_area(X, Z, r=6)
    qol.scene.clear_inv(p.name)
    p.close_any_screen()
    yield p
    qol.con.test("state", "respawn", p.name)                          # never leave a death screen to the next test
    qol.con.run(f"gamemode survival {p.name}")
    p.close_any_screen()
    qol.con.test("reset", "loaders")


def loaders(qol):
    return qol.con.test("state", "loaders")


def held_loader(qol, name):
    return [v for v in qol.con.inv(name)["slots"].values()
            if v["type"] == "lodestone" and "chunk-loader" in str(v.get("components", ""))]


def place_loader(qol, p, x, z):
    """The tagged item in hotbar 0, placed on the ground at (x, GROUND, z)."""
    qol.scene.clear_inv(p.name)
    qol.con.test("state", "loader-item", p.name)
    time.sleep(0.3)
    p.aim(x - 2, GROUND, z, at=(x, GROUND - 1, z), dy=0.9)
    mark = qol.con.mark
    p.use()
    time.sleep(0.5)
    return qol.con.logs("SMPLOADER", mark)


def test_the_recipe_crafts_a_tagged_loader(qol, builder):
    p = builder
    assert loaders(qol)["recipe"], "the recipe is registered on the season server"
    qol.scene.set(*TABLE, "crafting_table")
    for cell, item in enumerate(RECIPE):
        qol.con.run(f"item replace entity {p.name} inventory.{cell} with {item}")
    p.aim(X, GROUND, Z, at=TABLE, dy=0.6)
    p.open_screen(p.use, name="CraftingScreen")
    def cursor():
        return (qol.con.inv(p.name).get("cursor") or {}).get("type")
    # each pick and put is checked (a slow software-rendered frame can swallow a click, and one lost click would
    # shift every later pair)
    for cell in range(9):
        r, c = divmod(cell, 3)
        p.click_until(p.screen_xy(8 + (cell % 9) * 18, 84), lambda: cursor() == RECIPE[cell])
        p.click_until(p.screen_xy(30 + c * 18, 17 + r * 18), lambda: cursor() is None)
    p.click_until(p.screen_xy(124, 35), lambda: cursor() == "lodestone")      # the result
    p.click_until(p.screen_xy(8, 142), lambda: cursor() is None)               # -> hotbar 0
    p.close_screen()
    inv = qol.con.inv(p.name)["slots"]
    assert len(held_loader(qol, p.name)) == 1, inv
    assert not any(v["type"] in set(RECIPE) for v in inv.values()), f"ingredients left over: {inv}"


def test_a_placed_loader_keeps_its_chunk_running_while_nobody_is_near(qol, builder):
    p = builder
    log = place_loader(qol, p, X + 2, Z)
    assert log and log[-1]["event"] == "placed", log
    st = loaders(qol)["loaders"]
    assert len(st) == 1 and st[0]["ticket"] and st[0]["x"] == X + 2, st
    furnace = 'furnace{Items:[{Slot:0b,id:"minecraft:raw_iron",count:3},{Slot:1b,id:"minecraft:coal",count:2}]}'
    qol.scene.set(X + 4, GROUND, Z + 4, furnace)                     # same chunk as the loader
    control = (X + 40, GROUND, Z + 4)                                # two chunks east: nobody keeps it loaded
    qol.scene.set(*control, furnace)
    qol.scene.tp(p.name, X + 3000, GROUND + 20, Z)                   # far away (spectating from the sky)
    qol.con.run(f"gamemode spectator {p.name}")
    try:
        qol.con.run("forceload remove all")                         # the harness's own force-loads would hide the point
        # 10 s per item: >= 2 cooked if it kept ticking. 520 game ticks as fast as the server can (review REV-020: this
        # was 26 s of real time); only the loader's chunk is read until the control is looked at
        qol.con.run("tick sprint 520")
        deadline, out = time.time() + 40, None
        while time.time() < deadline:
            out = qol.con.container(X + 4, GROUND, Z + 4)["slots"].get("2")
            if out and out["amount"] >= 2:
                break
            time.sleep(0.5)
        qol.con.run("tick sprint stop")
        qol.con.run(f"forceload add {X} {Z} {X + 48} {Z + 8}")       # look at both furnaces
        time.sleep(1)
        ctl = qol.con.container(*control)["slots"].get("2")
        assert out and out["type"] == "iron_ingot" and out["amount"] >= 2, f"loaded chunk didn't run: {out}"
        assert not ctl or ctl["amount"] < out["amount"], f"the control furnace ran as much without a loader: {ctl}"
        assert loaders(qol)["loaders"][0]["ticket"]
    finally:
        qol.con.run(f"gamemode survival {p.name}")


def displays(qol, x, z, kind):
    m = qol.con.run(f"execute if entity @e[type=minecraft:{kind},x={x + 0.5},y={GROUND + 1},z={z + 0.5},distance=..1.5]",
                    expect=r"Test (passed|failed)(?:[.,] [Cc]ount: (\d+))?")
    return int(m.group(2) or 0) if m.group(1) == "passed" else 0


def test_it_wears_its_look_and_the_placers_name(qol, builder):
    p = builder
    place_loader(qol, p, X + 2, Z)
    st = loaders(qol)["loaders"][0]
    assert st["look"] and st["label"] == f"▚ {p.name}'s chunk loader", st     # owner 2026-12-10: "X's chunk loader"
    assert displays(qol, X + 2, Z, "item_display") == 1 and displays(qol, X + 2, Z, "text_display") == 1
    assert "chunk_loader" in str(held_loader_model(qol, p)), "the item carries the client model"
    qol.scene.clear_inv(p.name)
    qol.con.run(f"item replace entity {p.name} hotbar.0 with diamond_pickaxe")
    p.aim(X, GROUND, Z, at=(X + 2, GROUND, Z), dy=0.4)
    p.mine_until_gone((X + 2, GROUND, Z))
    time.sleep(0.5)
    assert displays(qol, X + 2, Z, "item_display") == 0 and displays(qol, X + 2, Z, "text_display") == 0, "look left behind"


def held_loader_model(qol, p):
    qol.con.test("state", "loader-item", p.name)
    time.sleep(0.3)
    return [v.get("components") for v in qol.con.inv(p.name)["slots"].values() if v["type"] == "lodestone"]


def test_a_loader_sleeps_while_its_owner_is_away(qol, builder):
    """dormant-days 3 (owner 2026-12-10): an owner away for longer loads nothing; one seen recently still does."""
    qol.scene.set(X + 20, GROUND - 1, Z, "grass_block")
    away = qol.con.test("state", "loader-fake", f"{X + 20} {GROUND} {Z} 80")     # last seen 80 h ago
    fresh = qol.con.test("state", "loader-fake", f"{X + 40} {GROUND} {Z} 10")    # 10 h ago
    assert away == {"active": False} and fresh == {"active": True}
    st = {l["x"]: l for l in loaders(qol)["loaders"]}
    assert not st[X + 20]["ticket"] and st[X + 40]["ticket"], st
    assert st[X + 20]["label"].endswith("· asleep") and not st[X + 40]["label"].endswith("asleep"), st


def test_one_per_chunk_and_two_per_player(qol, builder):
    p = builder
    assert place_loader(qol, p, X + 2, Z)[-1]["event"] == "placed"
    same = place_loader(qol, p, X + 4, Z + 3)                         # still chunk 137, 0
    assert same and same[-1] == {"event": "refused", "player": p.name, "why": "SAME_CHUNK"}, same
    assert place_loader(qol, p, X + 18, Z)[-1]["event"] == "placed"  # next chunk
    third = place_loader(qol, p, X + 34, Z)
    assert third and third[-1]["why"] == "OWN_LIMIT", third
    assert len(held_loader(qol, p.name)) == 1, "a refused loader stays in the hand"
    assert len(loaders(qol)["loaders"]) == 2


def test_explosions_cant_take_it(qol, builder):
    p = builder
    place_loader(qol, p, X + 2, Z)
    qol.scene.tp(p.name, X - 30, GROUND, Z)                          # well out of the blast
    qol.con.run(f"summon tnt {X + 2} {GROUND + 1} {Z + 1} {{fuse:0}}")
    time.sleep(1.5)
    assert qol.con.block(X + 2, GROUND, Z)["type"] == "lodestone", "TNT took the loader"
    assert len(loaders(qol)["loaders"]) == 1


def test_pistons_cant_move_it(qol, builder):
    """Review TEST-8: a moved loader would leave its registry entry behind (and its look in the air)."""
    place_loader(qol, builder, X, Z)
    assert qol.con.block(X, GROUND, Z)["type"] == "lodestone"
    qol.scene.set(X + 1, GROUND, Z, "piston[facing=west]")
    qol.scene.set(X + 2, GROUND, Z, "redstone_block")
    time.sleep(0.6)
    assert qol.con.block(X, GROUND, Z)["type"] == "lodestone" and qol.con.block(X - 1, GROUND, Z)["type"] != "lodestone"
    qol.scene.set(X + 2, GROUND, Z, "air")
    qol.scene.set(X + 1, GROUND, Z, "air")


def test_breaking_gives_it_back(qol, builder):
    p = builder
    place_loader(qol, p, X + 2, Z)
    qol.scene.clear_inv(p.name)
    qol.con.run(f"item replace entity {p.name} hotbar.0 with diamond_pickaxe")
    p.aim(X, GROUND, Z, at=(X + 2, GROUND, Z), dy=0.4)
    p.mine_until_gone((X + 2, GROUND, Z))
    qol.scene.tp(p.name, X + 2, GROUND, Z)                           # onto the dropped item (pickup range is ~1 block)
    deadline = time.time() + 6
    while not held_loader(qol, p.name) and time.time() < deadline:
        time.sleep(0.3)
    assert held_loader(qol, p.name), qol.con.inv(p.name)
    assert not loaders(qol)["loaders"], "the ticket stayed after the block went"


def test_a_plain_lodestone_loads_nothing(qol, builder):
    p = builder
    qol.con.run(f"item replace entity {p.name} hotbar.0 with lodestone")
    p.aim(X - 2 + 2, GROUND, Z, at=(X + 2, GROUND - 1, Z), dy=0.9)
    p.use()
    time.sleep(0.5)
    assert qol.con.block(X + 2, GROUND, Z)["type"] == "lodestone"
    assert not loaders(qol)["loaders"]


def test_loaders_survive_a_restart(qol, builder):
    p = builder
    place_loader(qol, p, X + 2, Z)
    qol.restart_server()
    st = loaders(qol)["loaders"]
    assert len(st) == 1 and st[0]["ticket"] and st[0]["look"] and st[0]["label"], st
