"""Veinminer: sneak + mine with real browser input.

Exploit focus: never more than the cap, never ancient debris, never other ores, never a log build (only natural
trees), tool never broken by it, nothing when starving; every block costs what mining it by hand costs (durability,
exhaustion) and yields exactly what mining it by hand yields (ledger).
"""
import time

import pytest
import yaml

from qol_fixtures import GROUND, WORLD, Box

X, Z = 120, 0
STAND = (X, GROUND, Z)
O = (X, GROUND + 1, Z + 2)                     # the block the player mines (eye level is ~GROUND+1.6)
AREA = Box(X - 10, GROUND - 3, Z - 6, X + 10, GROUND + 14, Z + 16)


@pytest.fixture
def miner(qol):
    p = qol.player("smptester")
    p.sneak(False)
    s = qol.scene
    s.clear_area(X, Z + 5, r=10, h=16)
    s.clear_inv(p.name)
    qol.con.food(p.name, 20)
    s.effect(p.name, "haste", 120, 1)
    return p


def give_tool(qol, p, item):
    qol.scene.give(p.name, item)


def cluster(qol, blocks):
    for (dx, dy, dz), b in blocks.items():
        qol.scene.set(O[0] + dx, O[1] + dy, O[2] + dz, b)


IRON = {(0, 0, 0): "iron_ore", (0, 0, 1): "deepslate_iron_ore", (0, 0, 2): "iron_ore",
        (0, 1, 0): "iron_ore", (0, 1, 1): "iron_ore", (0, 1, 2): "deepslate_iron_ore",
        (1, 0, 0): "iron_ore", (1, 0, 1): "iron_ore", (1, 0, 2): "iron_ore",
        (1, 1, 0): "deepslate_iron_ore", (1, 1, 1): "iron_ore", (1, 1, 2): "iron_ore",
        (2, 2, 3): "iron_ore"}                      # touches (1,1,2) only diagonally


def mine(p, sneaking=True, at=O, timeout=8.0):
    """Mines the block at `at`; returns the console mark from before it (for vein_last)."""
    since = p.con.mark
    if sneaking:
        p.sneak(True)
    try:
        p.aim(*STAND, at=at, sneaking=sneaking)
        p.mine_until_gone(at, timeout=timeout)
    finally:
        if sneaking:
            p.sneak(False)
    time.sleep(0.6)
    return since


def tool(qol, p):
    return qol.con.inv(p.name)["slots"].get("0")


def vein_last(qol, since):
    """The result of the vein mined after `since`. The rest of a vein breaks over several ticks (veinminer.tick-budget-ms;
    on a busy machine one block a tick, 3 s for a full one), so wait for its record, never read an older vein's."""
    end = time.time() + 15
    while time.time() < end:
        got = qol.con.logs("SMPVEIN", since)
        if got:
            return got[-1]
        time.sleep(0.05)
    raise AssertionError(f"no vein was mined; the last one: {qol.con.test('state', 'vein-last')}")


def collect(qol, p):
    """Walk onto the first block's spot so every gathered drop is picked up (they all lie there)."""
    qol.con.run(f"tp {p.name} {O[0] + 0.5} {GROUND} {O[2] + 0.5}")
    time.sleep(1.5)
    qol.con.run(f"tp {p.name} {STAND[0] + 0.5} {GROUND} {STAND[2] + 0.5}")


def test_sneak_mines_the_whole_vein_at_hand_mining_cost(qol, miner):
    give_tool(qol, miner, "diamond_pickaxe")
    cluster(qol, IRON)
    led = qol.ledger(AREA)
    before = led.totals()
    ex0 = qol.con.player(miner.name)["exhaustion"]
    v = vein_last(qol, mine(miner))
    assert v["group"] == "iron_ore" and v["planned"] == 13 and v["broken"] == 13 and v["stop"] == "done", v
    assert qol.con.count(AREA, "*iron_ore") == 0
    t = tool(qol, miner)
    assert t["type"] == "diamond_pickaxe" and t["damage"] == 13, f"durability must be 1 per block like hand mining: {t}"
    ex1 = qol.con.player(miner.name)["exhaustion"]
    assert abs(((ex1 - ex0) % 4.0) - 13 * 0.005) < 0.002, (ex0, ex1)
    collect(qol, miner)
    led.assert_conserved(before, allowed={"raw_iron": 13})


def test_without_sneaking_only_one_block_and_the_hint_shows_once(qol, miner):
    give_tool(qol, miner, "diamond_pickaxe")
    qol.con.test("hints", miner.name)
    mark = qol.con.mark
    for _ in range(2):
        cluster(qol, IRON)
        mine(miner, sneaking=False)
        assert qol.con.count(AREA, "*iron_ore") == 12
        qol.scene.clear_area(X, Z + 5, r=10, h=16)
    msgs = [m for m in qol.con.logs("SMPMSG", mark) if m["to"] == miner.name]
    msgs = [m for m in msgs if m["key"] == "hint-veinminer"]      # other one-time hints may arrive meanwhile
    assert len(msgs) == 1, msgs
    qol.brand.assert_ok(msgs)


@pytest.mark.parametrize("item", ["diamond_axe", "wooden_pickaxe", "diamond_shovel"])
def test_wrong_tool_mines_one_block(qol, miner, item):
    """Real sneak from the client; the break itself goes through the player-break hook (the same BlockBreakEvent
    path) because the wrong tool would take 5-10 s of real mining per block."""
    give_tool(qol, miner, item)
    cluster(qol, IRON)
    miner.sneak(True)
    try:
        assert qol.con.player(miner.name)["sneaking"] is True
        r = qol.con.test("break", miner.name, *O)
        assert r["broke"], r
        time.sleep(0.6)
    finally:
        miner.sneak(False)
    assert qol.con.count(AREA, "*iron_ore") == 12, f"{item} veinmined"


def test_cap_is_64_including_the_first_block(qol, miner):
    give_tool(qol, miner, "diamond_pickaxe")
    qol.scene.fill(O[0] - 2, O[1], O[2], O[0] + 2, O[1] + 4, O[2] + 4, "coal_ore")   # 125 blocks
    led = qol.ledger(AREA)
    before = led.totals()
    v = vein_last(qol, mine(miner))
    assert v["planned"] == 64 and v["broken"] == 64, v
    assert qol.con.count(AREA, "coal_ore") == 125 - 64
    collect(qol, miner)
    led.assert_conserved(before, allowed={"coal": 64})


def test_ancient_debris_and_other_ores_are_never_veinmined(qol, miner):
    give_tool(qol, miner, "netherite_pickaxe")
    cluster(qol, {(0, 0, 0): "ancient_debris", (0, 0, 1): "ancient_debris", (0, 1, 0): "ancient_debris"})
    mine(miner)
    assert qol.con.count(AREA, "ancient_debris") == 2
    qol.scene.clear_area(X, Z + 5, r=10, h=16)
    cluster(qol, {(0, 0, 0): "iron_ore", (0, 0, 1): "iron_ore", (0, 1, 0): "gold_ore", (1, 0, 0): "copper_ore"})
    mine(miner)
    assert qol.con.count(AREA, "iron_ore") == 0 and qol.con.count(AREA, "gold_ore") == 1 and qol.con.count(AREA, "copper_ore") == 1


def test_stops_before_the_tool_breaks(qol, miner):
    give_tool(qol, miner, "diamond_pickaxe[damage=1556]")       # 1561 max: 5 uses left
    cluster(qol, IRON)
    v = vein_last(qol, mine(miner))
    t = tool(qol, miner)
    assert t is not None and t["type"] == "diamond_pickaxe", "the tool broke"
    assert t["damage"] == 1560 and v["broken"] == 4 and v["stop"] == "tool-durability", (t, v)


def test_nothing_extra_when_starving(qol, miner):
    give_tool(qol, miner, "diamond_pickaxe")
    cluster(qol, IRON)
    qol.con.food(miner.name, 0)
    try:
        v = vein_last(qol, mine(miner))
        assert v["broken"] == 1 and v["stop"] == "hunger", v
        assert qol.con.count(AREA, "*iron_ore") == 12
    finally:
        qol.con.food(miner.name, 20)


def test_extra_hunger_cost_from_config(qol, miner):
    priv = qol.stack.private
    original = priv.read_text()
    cfg = yaml.safe_load(original)
    cfg.setdefault("veinminer", {})["exhaustion-per-block"] = 0.05
    priv.write_text(yaml.safe_dump(cfg, sort_keys=False))
    qol.con.run("smppolish reload", expect="reloaded")
    try:
        give_tool(qol, miner, "diamond_pickaxe")
        cluster(qol, {(0, 0, k): "iron_ore" for k in range(5)})
        ex0 = qol.con.player(miner.name)["exhaustion"]
        mine(miner)
        ex1 = qol.con.player(miner.name)["exhaustion"]
        # 5 blocks * vanilla 0.005 + 4 extra blocks * (0.05 - 0.005)
        assert abs(((ex1 - ex0) % 4.0) - (5 * 0.005 + 4 * 0.045)) < 0.003, (ex0, ex1)
    finally:
        priv.write_text(original)
        qol.con.run("smppolish reload", expect="reloaded")


def test_fortune_and_silk_touch_behave_like_hand_mining(qol, miner):
    give_tool(qol, miner, "diamond_pickaxe[enchantments={fortune:3}]")
    cluster(qol, {(0, 0, k): "diamond_ore" for k in range(5)})
    led = qol.ledger(AREA)
    before = led.totals()
    mine(miner)
    collect(qol, miner)
    got = led.diff(before, led.totals())
    assert 5 <= got.get("diamond", 0) <= 20 and set(got) == {"diamond"}, got   # fortune III: 1..4 per ore
    qol.scene.clear_area(X, Z + 5, r=10, h=16)
    qol.scene.clear_inv(miner.name)
    give_tool(qol, miner, "diamond_pickaxe[enchantments={silk_touch:1}]")
    cluster(qol, {(0, 0, 0): "iron_ore", (0, 0, 1): "deepslate_iron_ore", (0, 0, 2): "iron_ore"})
    before = led.totals()
    mine(miner)
    collect(qol, miner)
    led.assert_conserved(before, allowed={"iron_ore": 2, "deepslate_iron_ore": 1})


def test_xp_of_the_whole_vein_is_paid(qol, miner):
    give_tool(qol, miner, "diamond_pickaxe")
    qol.scene.fill(O[0], O[1], O[2], O[0] + 1, O[1] + 1, O[2] + 2, "coal_ore")    # 12 blocks: 0-2 xp each
    xp0 = qol.con.player(miner.name)["totalExp"]
    mine(miner)
    collect(qol, miner)
    time.sleep(1.5)
    assert qol.con.player(miner.name)["totalExp"] > xp0


# ---------------------------------------------------------------------------- trees
TREE_BOX = Box(X - 6, GROUND - 1, Z - 2, X + 6, GROUND + 14, Z + 10)


def test_a_natural_tree_falls_and_its_leaves_stay(qol, miner):
    give_tool(qol, miner, "diamond_axe")
    base = (X, GROUND, Z + 2)
    qol.scene.tp(miner.name, STAND[0] + 0.5, GROUND, STAND[2] + 0.5)   # load the chunk: features need it
    time.sleep(1)
    qol.con.run(f"place feature minecraft:oak {base[0]} {base[1]} {base[2]}", expect=r"(?i)placed|feature")
    # short oaks grow leaves low enough to block the view of the trunk base: clear those (the canopy stays natural)
    qol.con.run(f"fill {X - 3} {GROUND} {Z - 1} {X + 3} {GROUND + 1} {Z + 5} air replace oak_leaves")
    logs = qol.con.count(TREE_BOX, "oak_log")
    leaves = qol.con.count(TREE_BOX, "oak_leaves")
    assert logs >= 4 and leaves > 10, (logs, leaves)
    led = qol.ledger(TREE_BOX)
    before = led.totals()
    mine(miner, at=base)
    time.sleep(0.3)
    assert qol.con.count(TREE_BOX, "oak_log") == 0, "the tree didn't fall"
    assert qol.con.count(TREE_BOX, "oak_leaves") > 0
    t = tool(qol, miner)
    assert t["damage"] == logs, t
    collect(qol, miner)
    got = led.diff(before, led.totals())
    assert got.get("oak_log") == logs, got


def test_a_log_build_is_never_chopped_down(qol, miner):
    """Logs + player-placed (persistent) leaves = a build: only the block hit goes."""
    give_tool(qol, miner, "diamond_axe")
    qol.scene.fill(X - 2, GROUND, Z + 2, X + 2, GROUND + 3, Z + 2, "spruce_log")
    qol.scene.fill(X - 2, GROUND + 4, Z + 2, X + 2, GROUND + 4, Z + 2, "spruce_leaves[persistent=true]")
    mine(miner, at=(X, GROUND, Z + 2))
    assert qol.con.count(TREE_BOX, "spruce_log") == 19, "a log wall was veinmined"


def test_a_tree_grown_against_a_log_wall_never_takes_the_wall(qol, miner):
    """Audit DUPE-8: a griefer plants a sapling + bonemeal next to someone's log house; the tree's natural leaves used
    to make the whole connected group "a tree". Player-placed logs are never part of a vein."""
    give_tool(qol, miner, "diamond_axe")
    base = (X, GROUND, Z + 2)
    qol.scene.tp(miner.name, STAND[0] + 0.5, GROUND, STAND[2] + 0.5)
    time.sleep(1)
    qol.con.run(f"place feature minecraft:oak {base[0]} {base[1]} {base[2]}", expect=r"(?i)placed|feature")
    qol.con.run(f"fill {X - 3} {GROUND} {Z - 1} {X + 3} {GROUND + 1} {Z + 5} air replace oak_leaves")
    wall = Box(X + 1, GROUND, Z + 3, X + 3, GROUND + 2, Z + 3)        # touches the trunk diagonally
    qol.scene.fill(wall.x1, wall.y1, wall.z1, wall.x2, wall.y2, wall.z2, "oak_log")
    for x in range(wall.x1, wall.x2 + 1):
        for y in range(wall.y1, wall.y2 + 1):
            qol.con.test("state", "placed", f"{WORLD} {x} {y} {wall.z1}")
    mine(miner, at=base)
    time.sleep(0.5)
    assert qol.con.count(wall, "oak_log") == 9, "the veinminer took a player's wall"
    assert qol.con.count(Box(X, GROUND, Z + 2, X, GROUND + 8, Z + 2), "oak_log") == 0, "the tree itself didn't fall"
