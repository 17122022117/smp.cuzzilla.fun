"""Graves: death → grave (head) with the drops + XP; 10 min owner-only, until 30 min anyone, then it breaks open.

Exploit focus (every test checks the item ledger): items come out exactly once (two looters at once), nothing can be
put in, the head survives breaking/TNT/creepers/pistons/fluids, void/lava deaths still get a grave, an expiry in an
unloaded chunk drops exactly once, a restart keeps everything, Curse of Vanishing still vanishes, totems/keep_inventory
mean no grave. Real browser players; deaths respawn immediately.
"""
import time

import pytest

from qol_fixtures import GROUND, WORLD, Box

X, Z = 200, 0
SPOT = (X, GROUND, Z + 3)
AREA = Box(X - 12, GROUND - 3, Z - 8, X + 12, GROUND + 10, Z + 14)
VICTIM, ALT, THIRD = "smptester", "smpalt", "smpthird"


@pytest.fixture(scope="module", autouse=True)
def immediate_respawn(qol):
    # 26.x renamed doImmediateRespawn; try the new name, then the old one
    qol.con.run("gamerule immediate_respawn true")
    qol.con.run("gamerule do_immediate_respawn true")
    yield
    qol.con.test("reset", "graves")                     # leave no graves for the next module
    qol.con.run("gamerule immediate_respawn false")
    qol.con.run("gamerule do_immediate_respawn false")


@pytest.fixture
def players(qol):
    ps = {n: qol.player(n) for n in (VICTIM, ALT, THIRD)}
    qol.con.test("reset", "graves")                     # every test starts without graves
    qol.con.test("reset", "vaults")                     # ... and empty vaults: the ledger counts both as "extras" (a
    #                                                     vault test before this module left 6 gold in one: expiry red)
    qol.scene.clear_area(X, Z + 3, r=12)
    for n, p in ps.items():
        p.sneak(False)
        p.close_any_screen()
        qol.scene.clear_inv(n)
        qol.con.food(n, 20)
        qol.con.run(f"xp set {n} 0 levels")
        qol.con.run(f"xp set {n} 0 points")
    qol.con.run(f"tp {ALT} {X - 3 + 0.5} {GROUND} {Z + 0.5}")
    qol.con.run(f"tp {THIRD} {X + 3 + 0.5} {GROUND} {Z + 0.5}")
    yield ps
    for p in ps.values():
        p.close_any_screen()


def graves(qol):
    return qol.con.test("state", "graves")


def grave_at(qol, x, y, z):
    return next((g for g in graves(qol) if (g["x"], g["y"], g["z"]) == (x, y, z)), None)


def kit(qol, who=VICTIM):
    c = qol.con
    c.run(f"give {who} diamond 5")
    c.run(f"give {who} iron_sword[damage=40]")
    c.run(f"give {who} bread 12")
    c.run(f"item replace entity {who} armor.head with minecraft:iron_helmet")
    c.run(f"item replace entity {who} weapon.offhand with minecraft:torch 7")
    c.run(f"give {who} stick[enchantments={{vanishing_curse:1}}]")
    time.sleep(0.3)


def die_at(qol, spot, who=VICTIM):
    """Stand at spot and die there; wait for the grave log line (or the no-grave death line)."""
    mark = qol.con.mark
    qol.con.run(f"tp {who} {spot[0] + 0.5} {spot[1]} {spot[2] + 0.5} 0 0")
    time.sleep(0.4)
    qol.con.run(f"kill {who}")
    deadline = time.time() + 10
    while time.time() < deadline:
        made = [g for g in qol.con.logs("SMPGRAVE", mark) if g.get("event") == "created" and g.get("owner") == who]
        msgs = [m for m in qol.con.logs("SMPMSG", mark) if m["to"] == who and m["key"].startswith("death-")]
        if msgs:
            return (made[0] if made else None), mark
        time.sleep(0.2)
    raise AssertionError(f"{who} died but no death line arrived")


def open_grave(p, at, stand):
    p.aim(*stand, at=at, dy=0.25)
    p.use()


def test_death_makes_a_grave_with_everything_but_vanishing_items(qol, players):
    kit(qol)
    qol.con.run(f"xp set {VICTIM} 5 levels")
    led = qol.ledger(AREA)
    before = led.totals()
    g, mark = die_at(qol, SPOT)
    assert g is not None and (g["x"], g["y"], g["z"]) == SPOT, g
    assert g["xp"] == 35, g                                   # vanilla: min(level * 7, 100)
    assert qol.con.block(*SPOT)["type"] == "player_head"
    led.assert_conserved(before, allowed={"stick": -1})        # Curse of Vanishing vanishes, everything else is kept
    msgs = [m for m in qol.con.logs("SMPMSG", mark) if m["to"] == VICTIM]
    keys = [m["key"] for m in msgs]
    assert "death-grave" in keys, keys
    line = next(m for m in msgs if m["key"] == "death-grave")
    assert f"{SPOT[0]} {SPOT[1]} {SPOT[2]}" in line["plain"] and "overworld" in line["plain"], line
    qol.brand.assert_ok(msgs)


def test_only_the_owner_for_ten_minutes_then_anyone(qol, players):
    kit(qol)
    qol.con.run(f"xp set {VICTIM} 3 levels")
    g, _ = die_at(qol, SPOT)
    alt = players[ALT]
    led = qol.ledger(AREA)
    before = led.totals()
    mark = qol.con.mark
    open_grave(alt, SPOT, (X, GROUND, Z + 1))
    assert qol.con.player(ALT)["open"] == "CRAFTING", "someone else opened a protected grave"
    locked = [m for m in qol.con.logs("SMPMSG", mark) if m["to"] == ALT and m["key"] == "grave-locked"]
    assert locked and "smptester's grave" in locked[0]["plain"] and "protected for" in locked[0]["plain"], locked
    xp0 = qol.con.player(ALT)["totalExp"]
    qol.con.clock(600)
    time.sleep(1.2)
    assert grave_at(qol, *SPOT)["state"] == "PUBLIC"
    mark = qol.con.mark
    open_grave(alt, SPOT, (X, GROUND, Z + 1))
    st = qol.con.player(ALT)
    assert st["open"] == "CHEST" and "smptester" in st["openTitle"], st
    assert qol.con.player(ALT)["totalExp"] - xp0 == 21              # the grave's XP went to the opener
    told = [m for m in qol.con.logs("SMPMSG", mark) if m["to"] == VICTIM and m["key"] == "grave-opened"]
    assert told and "smpalt" in told[0]["plain"], told
    alt.close_screen()
    led.assert_conserved(before)


def test_two_looters_at_once_get_each_item_exactly_once(qol, players):
    kit(qol)
    die_at(qol, SPOT)
    qol.con.clock(600)
    time.sleep(1.2)
    led = qol.ledger(AREA)
    before = led.totals()
    alt, third = players[ALT], players[THIRD]
    open_grave(alt, SPOT, (X - 1, GROUND, Z + 1))
    open_grave(third, SPOT, (X + 1, GROUND, Z + 1))
    assert qol.con.player(ALT)["open"] == "CHEST" and qol.con.player(THIRD)["open"] == "CHEST"
    rows = 1
    for slot in range(rows * 9):                                # both shift-click every slot, interleaved
        alt.click(alt.container_slot_xy(rows, slot), shift=True)
        third.click(third.container_slot_xy(rows, slot), shift=True)
    time.sleep(1)
    assert grave_at(qol, *SPOT) is None, "an emptied grave must disappear"
    assert qol.con.block(*SPOT)["type"] == "air"
    led.assert_conserved(before)


def test_nothing_can_be_put_into_a_grave(qol, players):
    kit(qol)
    die_at(qol, SPOT)
    owner = players[VICTIM]
    qol.con.run(f"give {VICTIM} emerald 10")
    qol.con.run(f"item replace entity {VICTIM} hotbar.3 with minecraft:gold_ingot 4")
    time.sleep(0.3)
    open_grave(owner, SPOT, (X, GROUND, Z + 1))
    assert qol.con.player(VICTIM)["open"] == "CHEST"
    before_g = grave_at(qol, *SPOT)["stacks"]
    led = qol.ledger(AREA)
    before = led.totals()
    rows = 1
    inv = qol.con.inv(VICTIM)["slots"]
    emerald_slot = next(int(k) for k, v in inv.items() if v["type"] == "emerald")
    # 1) shift-click the emeralds from the own inventory (would move them into the grave)
    emerald_gui = rows * 9 + (emerald_slot - 9) if emerald_slot >= 9 else rows * 9 + 27 + emerald_slot
    owner.click(owner.container_slot_xy(rows, emerald_gui), shift=True)
    # 2) pick them up and left/right-click an empty grave slot
    owner.click(owner.container_slot_xy(rows, emerald_gui))
    empty_slot = 8
    owner.click(owner.container_slot_xy(rows, empty_slot))
    owner.click(owner.container_slot_xy(rows, empty_slot), button="right")
    owner.click(owner.container_slot_xy(rows, emerald_gui))     # put them back
    # 3) number key 4 (hotbar.3 = gold) while hovering an empty grave slot
    owner.page.mouse.move(*owner.container_slot_xy(rows, empty_slot))
    owner.key("4")
    time.sleep(0.5)
    assert grave_at(qol, *SPOT)["stacks"] == before_g, "an item went into the grave"
    inv = qol.con.inv(VICTIM)
    assert inv["cursor"] is None and any(v["type"] == "gold_ingot" for v in inv["slots"].values()), inv
    owner.close_screen()
    led.assert_conserved(before)


def test_the_grave_survives_breaking_explosions_pistons_and_fluids(qol, players):
    kit(qol)
    die_at(qol, SPOT)
    g0 = grave_at(qol, *SPOT)
    led = qol.ledger(AREA)
    before = led.totals()
    alt = players[ALT]
    # mining it (owner too: a grave is opened, never broken)
    qol.scene.give(ALT, "diamond_pickaxe[enchantments={efficiency:5}]")
    alt.aim(X, GROUND, Z + 1, at=SPOT, dy=0.25)
    alt.attack_hold(1500)
    assert qol.con.block(*SPOT)["type"] == "player_head"
    # TNT and a creeper right next to it
    qol.con.run(f"tp {ALT} {X - 10} {GROUND} {Z - 6}")
    qol.con.run(f"tp {VICTIM} {X + 10} {GROUND} {Z - 6}")
    qol.con.run(f"summon tnt {SPOT[0] + 1.5} {SPOT[1]} {SPOT[2] + 0.5} {{fuse:1}}")
    time.sleep(1.5)
    qol.con.run(f"summon creeper {SPOT[0] - 0.5} {SPOT[1]} {SPOT[2] + 0.5} {{Fuse:1,ignited:1b}}")
    time.sleep(2)
    assert qol.con.block(*SPOT)["type"] == "player_head", "an explosion took the grave"
    # a piston pushing it, water and lava poured on it
    qol.scene.set(SPOT[0] - 1, SPOT[1], SPOT[2], "piston[facing=east]")
    qol.scene.set(SPOT[0] - 2, SPOT[1], SPOT[2], "redstone_block")
    time.sleep(1)
    qol.scene.set(SPOT[0], SPOT[1] + 1, SPOT[2], "water")
    time.sleep(1.5)
    qol.scene.set(SPOT[0], SPOT[1] + 1, SPOT[2], "lava")
    time.sleep(1.5)
    qol.scene.set(SPOT[0], SPOT[1] + 1, SPOT[2], "air")
    assert qol.con.block(*SPOT)["type"] == "player_head"
    assert grave_at(qol, *SPOT)["stacks"] == g0["stacks"]
    # nothing the explosions destroyed was ours: the grave's items are all still counted
    for k, v in before.items():
        if k in ("iron_sword", "diamond", "iron_helmet", "bread", "torch"):
            assert led.totals().get(k, 0) >= v, k


def test_expiry_drops_exactly_once_even_in_an_unloaded_chunk(qol, players):
    far = (X + 2000, GROUND, Z)
    qol.scene.clear_area(far[0], far[2], r=4)
    kit(qol)
    g, _ = die_at(qol, far)
    assert g is not None
    gbox = Box(far[0] - 6, GROUND - 3, far[2] - 6, far[0] + 6, GROUND + 6, far[2] + 6)
    stacks = grave_at(qol, *far)["stacks"]
    expected = {k: v for k, v in qol.ledger(gbox).snapshot()["sources"]["extras"].items()}
    qol.con.run(f"tp {VICTIM} {X + 0.5} {GROUND} {Z + 0.5}")
    qol.con.run(f"forceload remove {far[0] - 32} {far[2] - 32} {far[0] + 32} {far[2] + 32}")
    time.sleep(2)
    mark = qol.con.mark
    qol.con.clock(1800)
    deadline = time.time() + 8
    while not [l for l in qol.con.logs("SMPGRAVE", mark) if l.get("event") == "removed" and l.get("why") == "expired"]:
        assert time.time() < deadline, "the grave didn't expire"
        time.sleep(0.3)
    time.sleep(2)
    gone = [l for l in qol.con.logs("SMPGRAVE", mark) if l.get("event") == "removed" and (l["x"], l["y"], l["z"]) == far]
    assert len(gone) == 1, gone
    qol.con.run(f"forceload add {far[0] - 16} {far[2] - 16} {far[0] + 16} {far[2] + 16}")
    time.sleep(1.5)
    ground = qol.ledger(gbox).snapshot()["sources"]["ground"]
    assert stacks > 0 and ground == expected, f"dropped {ground}, the grave held {expected}"
    assert qol.con.block(*far)["type"] == "air"
    expired = [m for m in qol.con.logs("SMPMSG", mark) if m["key"] == "grave-expired"]
    assert expired and expired[0]["to"] == VICTIM
    qol.con.run(f"kill @e[type=item,x={far[0] - 6},y={GROUND - 3},z={far[2] - 6},dx=12,dy=10,dz=12]")


def test_void_death_puts_the_grave_on_the_last_safe_ground(qol, players):
    v = players[VICTIM]
    kit(qol)
    qol.con.run(f"tp {VICTIM} {X + 0.5} {GROUND} {Z + 8.5} 0 0")
    time.sleep(0.5)
    v.walk("w", 500)                                     # real steps: the last safe spot comes from moving
    safe = qol.con.player(VICTIM)
    mark = qol.con.mark
    qol.con.run(f"tp {VICTIM} {X + 0.5} -200 {Z + 8.5}")
    deadline = time.time() + 15
    made = []
    while not made and time.time() < deadline:
        made = [g for g in qol.con.logs("SMPGRAVE", mark) if g.get("event") == "created"]
        time.sleep(0.3)
    assert made, "no grave after a void death"
    g = made[0]
    assert abs(g["x"] - int(safe["x"] // 1)) <= 3 and abs(g["z"] - int(safe["z"] // 1)) <= 3 and g["y"] >= GROUND, (g, safe)


def test_lava_death_grave_sits_on_dry_ground(qol, players):
    kit(qol)
    qol.scene.set(X, GROUND - 1, Z + 3, "lava")
    qol.scene.set(X, GROUND, Z + 3, "lava")
    g, _ = die_at(qol, SPOT)
    assert g is not None
    b = qol.con.block(g["x"], g["y"], g["z"])
    assert b["type"] == "player_head", (g, b)
    assert (g["x"], g["y"], g["z"]) != SPOT, "the grave went into the lava although dry ground was next to it"


def test_no_grave_without_items_or_with_keep_inventory_or_a_totem(qol, players):
    mark = qol.con.mark
    die_at(qol, SPOT)                                    # empty inventory
    assert not [g for g in qol.con.logs("SMPGRAVE", mark) if g.get("event") == "created"]
    assert [m for m in qol.con.logs("SMPMSG", mark) if m["key"] == "death-nograve"]
    kit(qol)
    qol.con.run("gamerule keep_inventory true")
    try:
        mark = qol.con.mark
        die_at(qol, SPOT)
        assert not [g for g in qol.con.logs("SMPGRAVE", mark) if g.get("event") == "created"]
        assert any(v["type"] == "diamond" for v in qol.con.inv(VICTIM)["slots"].values())
    finally:
        qol.con.run("gamerule keep_inventory false")
    qol.scene.clear_inv(VICTIM)
    qol.con.run(f"item replace entity {VICTIM} weapon.offhand with minecraft:totem_of_undying")
    mark = qol.con.mark
    qol.con.run(f"damage {VICTIM} 1000 minecraft:generic")
    time.sleep(1.5)
    assert not qol.con.player(VICTIM)["dead"] and not [g for g in qol.con.logs("SMPGRAVE", mark) if g.get("event") == "created"]


def test_the_grave_gui_is_not_sortable(qol, players):
    kit(qol)
    die_at(qol, SPOT)
    owner = players[VICTIM]
    open_grave(owner, SPOT, (X, GROUND, Z + 1))
    before = grave_at(qol, *SPOT)["stacks"]
    mark = qol.con.mark
    owner.click(owner.container_slot_xy(1, 8), button="right")
    time.sleep(0.4)
    owner.close_screen()
    assert not qol.con.logs("SMPSORT", mark)
    assert grave_at(qol, *SPOT)["stacks"] == before


def test_a_restart_keeps_the_grave_and_its_items(qol, players):
    kit(qol)
    die_at(qol, SPOT)
    g0 = grave_at(qol, *SPOT)
    led = qol.ledger(AREA)
    before = led.totals()
    qol.restart_server()
    g1 = grave_at(qol, *SPOT)
    assert g1 is not None and g1["stacks"] == g0["stacks"] and g1["xp"] == g0["xp"], (g0, g1)
    assert qol.con.block(*SPOT)["type"] == "player_head"
    led2 = qol.ledger(AREA)
    led2.assert_conserved(before)
    owner = qol.player(VICTIM)
    open_grave(owner, SPOT, (X, GROUND, Z + 1))
    assert qol.con.player(VICTIM)["open"] == "CHEST"
    owner.close_screen()


def test_every_grave_message_is_branded(qol):
    qol.brand.assert_ok([m for m in qol.con.logs("SMPMSG") if m["key"].startswith(("grave", "death", "hint-graves"))])


def test_a_fourth_grave_breaks_open_the_oldest_exactly_once(qol, players):
    spots = [(X - 6 + 4 * i, GROUND, Z + 6) for i in range(4)]
    led = qol.ledger(AREA)
    keys = []
    for i, spot in enumerate(spots):
        qol.con.run(f"give {VICTIM} diamond {i + 1}")
        time.sleep(0.3)
        before = led.totals() if i == 3 else None
        g, mark = die_at(qol, spot)
        assert g is not None, i
        time.sleep(1.5)                                 # respawn lines arrive a few ticks later
        keys.append([m["key"] for m in qol.con.logs("SMPMSG", mark) if m["to"] == VICTIM])
    mine = [g for g in graves(qol) if g["owner"] == VICTIM]
    assert sorted((g["x"], g["z"]) for g in mine) == sorted((s[0], s[2]) for s in spots[1:]), mine
    assert qol.con.block(*spots[0])["type"] == "air"
    assert "grave-cap-warn" in keys[2] and "grave-cap-warn" in keys[3] and "grave-cap-broke" in keys[3], keys
    assert "grave-cap-broke" not in keys[2]
    # the 4th death moved 4 diamonds into a grave, the oldest grave's 1 diamond went to the ground: nothing appeared
    led.assert_conserved(before)
    box0 = Box(spots[0][0] - 2, GROUND - 2, spots[0][2] - 2, spots[0][0] + 2, GROUND + 3, spots[0][2] + 2)
    assert qol.ledger(box0).snapshot()["sources"]["ground"].get("diamond") == 1
    qol.brand.assert_ok([m for m in qol.con.logs("SMPMSG") if m["key"].startswith("grave-cap")])
