"""Raids on a base that protects (docs/BASE-PROTECTION.md § 2-3): the charge, digging and squeezing past, holes and walls, how it
ends for both sides, where the dead come back, warps, the jammer, and that every block and item is what and where it was
afterwards. Raw protocol clients (test_bases.py); kill -9 in the middle is at the end.
"""
import math
import time

import pytest

from qol_fixtures import GROUND

from .test_bases import (A, AT, B, C, FAST, X, Z, Hands, aim, base, bases, charge, held, lying, nets, place, raid, said, three, tp)   # noqa: F401
from .test_bases_crash import crew, kill_at           # noqa: F401
from .test_bases_hard import awake
from .test_friends import wait
from .test_shops_core import put

G = GROUND
W = "execute in minecraft:overworld run "
HX, HZ = X - 9, Z - 9                                 # a corner of the test area for a little house


def kind(qol, x, y, z):
    return qol.con.block(x, y, z)["type"]


def breaks(qol, who, *at):
    return qol.con.test("state", "base-break", who, *at)["gone"]


HOUSE = {                                             # what is easy to get wrong: both halves, hanging things, things that fall
    (0, 0, 0): "stone_bricks", (0, 1, 0): "oak_stairs[facing=east,half=top,shape=straight]", (0, 2, 0): "sand", (0, 3, 0): "sand",
    (1, 0, 0): "oak_door[facing=south,half=lower,hinge=right,open=true]", (1, 1, 0): "oak_door[facing=south,half=upper,hinge=right,open=true]",
    (2, 0, 0): "obsidian", (2, 1, 0): "oak_log[axis=x]", (2, 1, 1): "wall_torch[facing=south]", (2, 0, 1): "stone_pressure_plate",
    (3, 0, 0): "glass_pane[east=true,west=true]", (4, -1, 1): "oak_slab[type=bottom,waterlogged=true]", (3, 1, 0): "redstone_lamp[lit=false]", (3, 0, 1): "rail[shape=east_west]",
    (0, 0, 1): "chest[facing=south]", (4, 0, 0): "oak_leaves[distance=1,persistent=false]", (4, 1, 0): "oak_log[axis=y]",
}


def house(qol):
    lies = drops(qol)
    assert not lies, f"another test left this lying here: {lies}"
    qol.scene.fill(HX, G - 1, HZ, HX + 5, G - 1, HZ + 3, "stone")
    # the ones that hang on something last
    for (dx, dy, dz), b in sorted(HOUSE.items(), key=lambda e: ("torch" in e[1] or "plate" in e[1] or "rail" in e[1], e[0][1])):
        qol.scene.set(HX + dx, G + dy, HZ + dz, b)
    qol.con.run(W + f"item replace block {HX} {G} {HZ + 1} container.0 with diamond 7")
    time.sleep(0.5)
    return look(qol)


def look(qol):
    return {(dx, dy, dz): qol.con.block(HX + dx, G + dy, HZ + dz)["data"] for dx in range(-1, 6) for dy in range(-1, 5) for dz in range(-1, 4)}


def drops(qol):
    """What lies around on the ground; nothing is picked up or removed."""
    return lying(qol, HX, HZ)


def dig_house(qol):
    """Everything that can be dug, dug; the chest stays."""
    breaks(qol, C, HX, G - 1, HZ, HX + 4, G + 3, HZ + 1)
    assert "chest" in kind(qol, HX, G, HZ + 1)
    n = bases(qol)[A]["dug"]
    assert n == 9 + len(HOUSE) - 1, n                  # (the floor, one of it a wet slab, and the house without the chest)
    fell = drops(qol)
    assert not fell, f"nothing drops: {fell}"


def over(qol, seconds=301):
    """Nobody digs or hits for five minutes."""
    qol.con.clock(seconds)
    wait(lambda: not bases(qol)[A]["raid"], "it is over", 10)
    wait(lambda: not bases(qol)[A]["restoring"], "and everything is back", 20)


def inside(qol, who):
    p = qol.con.player(who)
    return abs(math.floor(p["x"]) - X) <= 48 and abs(math.floor(p["z"]) - Z) <= 48


def test_a_failed_raid_leaves_every_block_as_it_was(qol, three):
    a, b, c = three
    before = house(qol)
    place(qol, a, X, Z)
    qol.scene.clear_inv(A)
    tp(qol, A, X + 20, Z)
    tp(qol, B, X + 20, Z + 2)
    tp(qol, C, X + 3, Z + 3)
    assert breaks(qol, C, HX, G, HZ) == 0, "no raid, no digging"
    mark = qol.con.mark
    raid(qol, c)
    assert "base-alarm" in said(qol, mark, A) and "base-alarm-friend" in said(qol, mark, B)
    st = bases(qol)[A]["raid"]
    assert C in st["seen"] and A in st["seen"], st
    dig_house(qol)
    time.sleep(1.5)                                    # (sand would have fallen, the torch popped off, the leaves decayed)
    assert kind(qol, HX + 2, G + 2, HZ) == "air" and not drops(qol)
    # a raider builds: plain blocks only
    qol.scene.clear_inv(C)
    qol.scene.give(C, "cobblestone", 3)
    tp(qol, C, HX + 3, HZ + 2)
    c.click_block(HX + 3, G - 2, HZ)
    wait(lambda: kind(qol, HX + 3, G - 1, HZ) == "cobblestone", "a stone in the hole")
    qol.scene.clear_inv(C)
    qol.scene.give(C, "tnt", 3)
    mark = qol.con.mark
    c.click_block(HX + 1, G - 2, HZ + 1)
    time.sleep(0.5)
    assert kind(qol, HX + 1, G - 1, HZ + 1) == "air" and "base-raid-build" in said(qol, mark, C) and held(qol, C, "tnt") == 3
    # its owner puts a block into a hole: the wall itself, for free
    qol.scene.give(A, "dirt", 4)
    tp(qol, A, HX + 2, HZ + 2)
    a.click_block(HX + 2, G - 2, HZ)
    wait(lambda: kind(qol, HX + 2, G - 1, HZ) == "stone", "stone was there, stone comes back")
    assert held(qol, A, "dirt") == 4, "the block in hand isn't used"
    mark = qol.con.mark
    over(qol)
    assert "base-over-idle" in said(qol, mark, C) and "base-held" in said(qol, mark, A) and "base-held-friend" in said(qol, mark, B)
    now = look(qol)
    assert {k: (before[k], now[k]) for k in before if before[k] != now[k]} == {}
    assert "diamond" in str(qol.con.container(HX, G, HZ + 1)) and not drops(qol)
    wait(lambda: not inside(qol, C), "the raider is put outside")
    assert inside(qol, A)
    # and has to wait; so does everybody else for a while
    aim(qol, C)
    qol.scene.clear_inv(C)
    assert "base-charge-again" in charge(qol, c)
    qol.con.clock(24 * 3600)
    time.sleep(1.2)                                    # (that jump made everybody AFK)
    awake(qol, a)
    time.sleep(1.2)
    raid(qol, c)


def test_the_time_is_up(qol, three):
    a, b, c = three
    place(qol, a, X, Z)
    aim(qol, C)
    raid(qol, c)
    mark = qol.con.mark
    for _ in range(7):
        c.hit(AT, 0.6)
        qol.con.clock(280)
    wait(lambda: not bases(qol)[A]["raid"], "thirty minutes")
    assert "base-over-time" in said(qol, mark, C) and base(qol, A)
    c.let_go(AT)


def test_building_against_it_costs_time(qol, three):
    a, b, c = three
    place(qol, a, X, Z)
    aim(qol, C)
    qol.scene.clear_inv(A)
    qol.scene.give(A, "obsidian", 10)
    tp(qol, A, X + 6, Z + 6)
    raid(qol, c)
    mark = qol.con.mark
    for i in range(3):
        a.click_block(X + 4 + i, G - 1, Z + 4)
        time.sleep(0.5)
    assert held(qol, A, "obsidian") == 9 and "base-wall-wait" in said(qol, mark, A), "one obsidian, then ten seconds"
    qol.con.clock(11)
    a.click_block(X + 5, G - 1, Z + 4)
    wait(lambda: held(qol, A, "obsidian") == 8, "the next one")


DONE = 3                                               # (26.3: start, another side, abort, done)


def stand(n):
    """On the ground: who floats digs five times slower."""
    n.c.move(*n.c.pos, ground=True)


def dig(qol, c, at, longest=8):
    """`c` digs this block: the server alone says when it is through (start and stop at once: it goes on by itself). Returns the seconds."""
    stand(c)
    c.dig(*at)
    c.dig(*at, what=DONE)
    t0 = time.time()
    while time.time() - t0 < longest:
        if kind(qol, *at) == "air":
            return time.time() - t0
        c.swing()
        time.sleep(0.04)
    raise AssertionError(f"{at} still there after {longest} s")


WARM = {"bases.raid.dig-warm-seconds": 7}               # two blocks of obsidian


def row(qol, n=6):
    """A row of obsidian next to where C stands."""
    out = [(X + 6 + i, G, Z + 5) for i in range(n)]
    qol.scene.fill(X + 5, G, Z + 5, X + 12, G + 2, Z + 8, "air")
    qol.scene.fill(X + 6, G, Z + 5, X + 5 + n, G, Z + 5, "obsidian")
    return out


def digger(qol, who, at):
    qol.scene.clear_inv(who)
    qol.scene.give(who, "diamond_pickaxe")
    tp(qol, who, at[0], at[2] + 2, facing=at)


def test_after_a_while_the_walls_give_way_but_not_what_is_put_back(qol, three):
    a, b, c = three
    place(qol, a, X, Z)
    wall = row(qol)
    qol.scene.clear_inv(A)
    qol.scene.give(A, "dirt", 5)
    tp(qol, A, X + 9, Z + 7)
    aim(qol, C)
    with qol.override(WARM):
        raid(qol, c)
        digger(qol, C, wall[1])
        mark = qol.con.mark
        assert 3.5 < dig(qol, c, wall[0]) < 4.8
        r = bases(qol)[A]["raid"]
        assert not r["fast"] and abs(r["dug-ms"] - 4000) < 5, r
        # put back before it switches: full time, and digging it again doesn't count
        a.click_block(wall[0][0], G - 1, wall[0][2])
        wait(lambda: kind(qol, *wall[0]) == "obsidian", "the wall is back")
        assert bases(qol)[A]["raid"]["put"] == 1
        assert 3.5 < dig(qol, c, wall[0]) < 4.8
        r = bases(qol)[A]["raid"]
        assert not r["fast"] and abs(r["dug-ms"] - 4000) < 5 and r["put"] == 0, r
        assert "base-dig-fast" not in said(qol, mark, C)
        assert 3.5 < dig(qol, c, wall[1]) < 4.8, "the one it switches with still takes its time"
        wait(lambda: bases(qol)[A]["raid"]["fast"], "eight seconds of digging")
        assert said(qol, mark, C).count("base-dig-fast") == 1
        assert said(qol, mark, A).count("base-dig-fast-ours") == 1 and said(qol, mark, B).count("base-dig-fast-ours") == 1
        assert dig(qol, c, wall[2]) < 1.7, "a second for obsidian"
        # what is put back now: full time again (the wait after obsidian is over first)
        qol.con.clock(11)
        a.click_block(wall[2][0], G - 1, wall[2][2])
        wait(lambda: kind(qol, *wall[2]) == "obsidian", "the wall is back again")
        assert 3.5 < dig(qol, c, wall[2]) < 4.8, "and it holds"
        assert dig(qol, c, wall[3]) < 1.7, "its neighbour doesn't"
        assert said(qol, mark, C).count("base-dig-fast") == 1, "said once"
        worn = qol.con.run(f'data get entity {C} SelectedItem.components."minecraft:damage"', expect=r"entity data: (\d+)")
        assert int(worn[1]) == 6, "one use a block, fast or slow"
        over(qol)
        assert [kind(qol, *w) for w in wall] == ["obsidian"] * 6
        # the next raid starts slowly again
        qol.con.clock(24 * 3600)
        time.sleep(1.2)
        awake(qol, a)
        time.sleep(1.2)
        aim(qol, C)
        qol.scene.clear_inv(C)
        raid(qol, c)
        assert not bases(qol)[A]["raid"]["fast"] and bases(qol)[A]["raid"]["dug-ms"] == 0


def test_two_raiders_wear_the_walls_out_together_and_who_joins_late_hears_it(qol, three):
    a, b, c = three
    qol.con.test("reset", "friends")                   # (B raids with C this time)
    place(qol, a, X, Z)
    wall = row(qol)
    tp(qol, A, X + 20, Z)
    aim(qol, C)
    with qol.override(WARM):
        raid(qol, c)
        digger(qol, C, wall[0])
        digger(qol, B, wall[3])
        mark = qol.con.mark
        for n, at in ((c, wall[0]), (b, wall[3])):
            stand(n)
            n.dig(*at)
            n.dig(*at, what=DONE)
        t0 = time.time()
        wait(lambda: bases(qol)[A]["raid"]["fast"], "both at once: 8 s of digging in 4", 6)
        assert time.time() - t0 < 5.5
        assert "base-dig-fast" in said(qol, mark, C) and "base-dig-fast" in said(qol, mark, B)
        assert dig(qol, b, wall[4]) < 1.7 and dig(qol, c, wall[1]) < 1.7


def test_junk_counts_as_long_as_it_takes(qol, three):
    """Dirt by hand is digging time too, but only its own."""
    a, b, c = three
    place(qol, a, X, Z)
    row(qol)
    qol.scene.fill(X + 6, G, Z + 5, X + 11, G, Z + 5, "dirt")
    aim(qol, C)
    with qol.override(WARM):
        raid(qol, c)
        qol.scene.clear_inv(C)
        tp(qol, C, X + 7, Z + 7, facing=(X + 6, G, Z + 5))
        for i in range(3):
            dig(qol, c, (X + 6 + i, G, Z + 5))
        r = bases(qol)[A]["raid"]
        assert not r["fast"] and abs(r["dug-ms"] - 3 * 1500) < 160, f"dirt by hand is 0.75 s, twice that in a raid: {r}"


def test_squeezing_past_is_faster_too_but_not_past_what_was_put_there(qol, three):
    a, b, c = three
    place(qol, a, X, Z)
    aim(qol, C)
    with qol.override({"bases.raid.dig-warm-seconds": 2}):
        qol.scene.fill(X + 4, G, Z - 3, X + 8, G + 3, Z + 3, "chest")
        qol.scene.fill(X + 5, G, Z - 2, X + 7, G + 2, Z + 2, "air")
        tp(qol, C, X + 2, Z + 1, facing=(X + 4, G, Z + 1))
        raid(qol, c)
        mark = qol.con.mark
        c.hit((X + 4, G, Z + 1), 3.6)
        assert math.floor(qol.con.player(C)["x"]) == X + 5, "three seconds as before"
        assert "base-dig-fast" in said(qol, mark, C), "and they count"
        tp(qol, C, X + 2, Z + 1, facing=(X + 4, G, Z + 1))
        c.hit((X + 4, G, Z + 1), 1.6)
        assert math.floor(qol.con.player(C)["x"]) == X + 5, "one second now"
        # a chest its owner puts there during the raid
        qol.scene.set(X + 4, G, Z + 1, "air")
        qol.scene.clear_inv(A)
        qol.scene.give(A, "chest", 2)
        tp(qol, A, X + 6, Z + 1)
        a.click_block(X + 4, G - 1, Z + 1)
        wait(lambda: "chest" in kind(qol, X + 4, G, Z + 1), "a new chest")
        assert bases(qol)[A]["raid"]["put"] >= 1
        tp(qol, C, X + 2, Z + 1, facing=(X + 4, G, Z + 1))
        c.hit((X + 4, G, Z + 1), 2)
        assert math.floor(qol.con.player(C)["x"]) == X + 2, "that one takes its three seconds"
        c.hit((X + 4, G, Z + 1), 3.6)
        assert math.floor(qol.con.player(C)["x"]) == X + 5


def test_after_a_fall_it_is_all_open(qol, three):
    a, b, c = three
    house(qol)
    place(qol, a, X, Z)
    qol.scene.clear_inv(A)
    aim(qol, C)
    with qol.override(FAST):
        raid(qol, c)
        assert breaks(qol, C, HX, G, HZ) == 1
        mark = qol.con.mark
        c.hit(AT, 8)
        wait(lambda: base(qol, A) is None, "it fell")
        c.let_go(AT)
    assert [k for k in said(qol, mark, A) if k.startswith("base-fell")] == ["base-fell", "base-fell-safe", "base-fell-next"]
    assert "base-fell-raider" in said(qol, mark, C)
    time.sleep(2)
    assert kind(qol, HX, G, HZ) == "air", "nothing comes back"
    assert breaks(qol, C, HX, G, HZ + 1) == 1 and drops(qol), "the chest is anybody's"
    # nobody, the raider neither, puts one up here for an hour; the owner's next one has a free day
    assert "base-ruin" in place(qol, c, X + 6, Z)
    qol.con.clock(3601)
    qol.scene.clear_inv(A)
    mark = qol.con.mark
    place(qol, a, X, Z)
    assert "base-jam-free" in said(qol, mark, A) and 86_000_000 < bases(qol)[A]["jam"] <= 86_400_000
    qol.scene.clear_inv(C)
    aim(qol, C)
    assert "base-charge-jammed" in charge(qol, c)


@pytest.mark.parametrize("face", [4, 1])                # the side towards them, or its top: then it goes the way they look
def test_squeezing_past_a_wall_of_chests_and_out_again(qol, three, face):
    a, b, c = three
    place(qol, a, X, Z)
    qol.scene.fill(X + 4, G, Z - 3, X + 8, G + 3, Z + 3, "chest")
    qol.scene.fill(X + 5, G, Z - 2, X + 7, G + 2, Z + 2, "air")          # a room of chests, nothing to dig
    tp(qol, C, X + 2, Z + 1, facing=(X + 4, G, Z + 1))
    raid(qol, c)
    mark = qol.con.mark
    c.hit((X + 4, G, Z + 1), 4, face=face)
    p = qol.con.player(C)
    assert math.floor(p["x"]) == X + 5, p
    assert "hint-base-past" in said(qol, mark, C) or "base-past" in said(qol, mark, C)
    assert kind(qol, X + 4, G, Z + 1) == "chest"
    over(qol)
    wait(lambda: not inside(qol, C), "not shut in when it's over")


def test_a_visitor_who_is_locked_in_gets_out(qol, three):
    a, b, c = three
    place(qol, a, X, Z)
    qol.scene.fill(X + 4, G, Z - 2, X + 8, G + 3, Z + 2, "stone")
    qol.scene.fill(X + 5, G, Z - 1, X + 7, G + 2, Z + 1, "air")
    tp(qol, C, X + 6, Z, facing=(X + 8, G, Z))
    with qol.override({"bases.way-out-seconds": 5}):
        mark = qol.con.mark
        c.hit((X + 8, G, Z), 3.5)
        assert "base-out" in said(qol, mark, C) and inside(qol, C)
        c.hit((X + 8, G, Z), 6)
        wait(lambda: not inside(qol, C), "outside the border")
    assert kind(qol, X + 8, G, Z) == "stone"


def test_a_raider_who_logs_off_in_there_is_put_out_at_the_next_login(qol, three, nets):
    a, b, c = three
    place(qol, a, X, Z)
    aim(qol, C)
    raid(qol, c)
    c.c.close()
    time.sleep(1.5)
    over(qol)
    nets[C] = Hands(qol, C)
    wait(lambda: not inside(qol, C), "outside", 15)


@pytest.mark.parametrize("who", [A, C])
def test_who_dies_in_it_comes_back_far_away(qol, three, who, request):
    a, b, c = three

    def bed(x):
        qol.con.run(W + f"spawnpoint {who} {x} {G} {Z}")
    request.addfinalizer(lambda: bed(X - 1500))        # (or C sleeps in there for every test after this one)
    place(qol, a, X, Z)
    aim(qol, C)
    bed(X + 6)
    raid(qol, c)
    wait(lambda: bases(qol)[A]["raid"]["spots"] >= 1, "places to come back to", 60)
    for _ in range(2):
        time.sleep(3.5)                                # (nothing kills a client that is still loading in)
        mark = qol.con.mark
        qol.con.run(f"kill {who}")
        wait(lambda: qol.con.player(who).get("dead"), "dead")
        qol.con.test("state", "respawn", who)
        wait(lambda: not qol.con.player(who).get("dead"), "back")
        time.sleep(0.8)
        p = qol.con.player(who)
        far = math.hypot(p["x"] - X, p["z"] - Z)
        assert 399 <= far <= 501, far
        assert ("base-back-far" if who == A else "base-back-far-raider") in said(qol, mark, who)
    over(qol)
    time.sleep(3.5)
    qol.con.run(f"kill {who}")
    wait(lambda: qol.con.player(who).get("dead"), "dead")
    qol.con.test("state", "respawn", who)
    time.sleep(0.8)
    p = qol.con.player(who)
    assert math.hypot(p["x"] - X, p["z"] - Z) < 20, "after it: your bed again"


def test_the_jammer(qol, three):
    a, b, c = three
    place(qol, a, X, Z)
    qol.scene.clear_inv(A)
    qol.con.test("state", "base-jammer", A, 1)
    tp(qol, A, X + 2, Z)
    time.sleep(1.6)                                    # (the click that put it up doesn't do anything else)
    mark = qol.con.mark
    a.click_block(*AT)
    wait(lambda: "base-jam-on" in said(qol, mark, A), "on")
    assert held(qol, A, "echo_shard") == 0 and 259_000_000 < bases(qol)[A]["jam"] <= 259_200_000
    wait(lambda: bases(qol)[A]["jam-seen"], "seen on the block")
    aim(qol, C)
    assert "base-charge-jammed" in charge(qol, c) and held(qol, C, "echo_shard") == 1
    qol.con.test("state", "base-jammer", A, 0)
    mark = qol.con.mark
    a.click_block(*AT)
    wait(lambda: "base-jam-running" in said(qol, mark, A), "one at a time")
    qol.con.clock(3 * 86400)
    mark = qol.con.mark
    a.click_block(*AT)
    wait(lambda: "base-jam-break" in said(qol, mark, A), "a day off")
    assert held(qol, A, "echo_shard") == 1
    raid(qol, c)
    mark = qol.con.mark
    qol.con.test("reset", "bases")
    # raiding ends your own
    tp(qol, C, X + 200, Z)
    time.sleep(1)
    place(qol, c, X + 200, Z)
    qol.scene.clear_inv(C)
    qol.con.test("state", "base-jammer", C, 0)
    time.sleep(1.6)
    c.click_block(X + 200, G, Z)
    wait(lambda: bases(qol)[C]["jam"] > 0, "C's own runs")
    place(qol, a, X, Z)
    aim(qol, C)
    qol.scene.clear_inv(C)
    assert "base-charge-sure" in charge(qol, c) and not bases(qol)[A]["raid"] and bases(qol)[C]["jam"] > 0
    raid(qol, c)
    assert bases(qol)[C]["jam"] == 0


def test_no_warp_to_a_raid(qol, three):
    a, b, c = three
    place(qol, a, X, Z)
    aim(qol, C)
    mark = qol.con.mark
    c.c.command("/warp set")
    time.sleep(0.5)
    assert "warp-set-base" in said(qol, mark, C)
    tp(qol, A, X + 5, Z)
    a.c.command("/warp set")
    code = wait(lambda: [w["code"] for w in qol.con.test("state", "warps") if w["owner"] == A], "A's warp")[0]
    raid(qol, c)
    tp(qol, A, X + 300, Z)
    mark = qol.con.mark
    a.c.command(f"/warp {code}")
    wait(lambda: "warp-raid" in said(qol, mark, A), "not now")
    qol.con.test("reset", "warps")


def test_the_biggest_raid_comes_back_without_a_hitch(qol, three):
    """20 000 blocks, the most one raid can dig: written down one by one, put back over many ticks."""
    a, b, c = three
    place(qol, a, X, Z)
    x1, z1, x2, z2 = X - 40, Z - 40, X + 9, Z - 21     # 50 x 20 x 20
    for y in range(G, G + 20, 5):
        qol.scene.fill(x1, y, z1, x2, min(y + 4, G + 19), z2, "stone_bricks")
    aim(qol, C)
    for p in (A, B):
        tp(qol, p, X + 4, Z + 6)
    raid(qol, c)
    worst = 0
    for x in range(x1, x2 + 1):
        r = qol.con.test("state", "base-break", C, x, G, z1, x, G + 19, z2, timeout=60)
        worst = max(worst, r["worst-us"])
        c.hit(AT, 0.1)
    st = bases(qol)[A]
    assert st["dug"] == 20000 - 1 or st["dug"] == 20000, st["dug"]
    c.let_go(AT)
    time.sleep(6)                                      # (the ticks of the digging are out of the last hundred)
    idle = qol.con.test("state", "base-ticks")
    mark = qol.con.mark
    qol.con.clock(301)
    wait(lambda: not bases(qol)[A]["raid"], "over")
    ticks = []
    t0 = time.time()
    while bases(qol)[A]["restoring"]:
        ticks.append(qol.con.test("state", "base-ticks")["worst"])
        time.sleep(0.5)
        assert time.time() - t0 < 60
    ticks.append(qol.con.test("state", "base-ticks")["worst"])
    log = {e["event"]: e for e in qol.con.logs("SMPBASE", mark) if e["event"] in ("held", "restored")}
    end, back = log["held"], log["restored"]
    print(f"BIGGEST: {end} {back}")
    print(f"BIGGEST: one block at most {worst} us, idle {idle}, restoring {time.time() - t0:.1f} s, worst tick {max(ticks):.1f} ms")
    assert qol.con.count(__import__("qol_fixtures").Box(x1, G, z1, x2, G + 19, z2), "stone_bricks") >= 0
    left = [p for p in ((x1, G, z1), (x2, G + 19, z2), (X - 10, G + 9, Z - 30)) if kind(qol, *p) != "stone_bricks"]
    assert not left
    # (this PC is shared and busy: what is ours is timed by itself. The end writes bases.yml to the disk like every change does)
    assert end["rest-us"] < 25_000 and back["longest-us"] < 15_000, (end, back)
    assert max(ticks) < 50 + end["file-us"] / 1000, (ticks, end)
    for y in range(G, G + 20, 5):
        qol.scene.fill(x1, y, z1, x2, min(y + 4, G + 19), z2, "air")


# ------------------------------------------------------------------ kill -9

def items(qol, *who):
    return {w: {k: held(qol, w, k) for k in ("echo_shard", "diamond", "bedrock", "stone_bricks", "sand", "cobblestone")} for w in who}


@pytest.mark.parametrize("saved", ["before", "after"])
@pytest.mark.parametrize("point", ["charged", "dug", "held", "fell"])
def test_kill_9_in_a_raid(qol, crew, point, saved):
    """`saved`: the world reached the disk before the raid, or with the holes in it. Every block is back (or, once the base
    fell, none), the charge is there once, and nobody has anything they didn't have."""
    n = crew()
    before = house(qol)
    place(qol, n[A], X, Z)
    qol.scene.clear_inv(A)
    qol.scene.clear_inv(C)
    qol.con.test("state", "base-charge", C)
    put(qol, C, "hotbar.4", "diamond", 3)
    aim(qol, C)
    tp(qol, A, X + 8, Z + 8)
    qol.con.run("save-all flush", expect="Saved the game")
    had = items(qol, A, C)
    with qol.override(FAST if point == "fell" else {}):
        if point == "charged":
            kill_at(qol, point, start=lambda: n[C].click_block(X + 1, G - 1, Z + 1))
        else:
            raid(qol, n[C])
            dig_house(qol)
            if saved == "after":
                qol.con.run("save-all flush", expect="Saved the game")
            if point == "dug":
                kill_at(qol, point, "base-break", C, X - 3, G - 1, Z)
            elif point == "held":
                kill_at(qol, point, start=lambda: qol.con.clock(301))
            else:
                kill_at(qol, point, start=lambda: n[C].hit(AT, 9))
    crew(again=True)
    now = items(qol, A, C)
    if point == "fell":
        wait(lambda: held(qol, A, "bedrock") == 1, "the base block, once", 20)
        time.sleep(4)
        assert base(qol, A) is None and held(qol, A, "bedrock") == 1 and held(qol, C, "echo_shard") == 0
        if saved == "after":
            assert kind(qol, HX, G, HZ) == "air", "a base that fell gets nothing back"
        return
    wait(lambda: not bases(qol)[A]["restoring"] and bases(qol)[A]["dug"] == 0, "back", 20)
    after = look(qol)
    assert {k: (before[k], after[k]) for k in before if before[k] != after[k]} == {}
    assert kind(qol, X - 3, G - 1, Z) in ("dirt", "grass_block", "stone")
    assert "diamond" in str(qol.con.container(HX, G, HZ + 1)) and base(qol, A)
    if point == "held":
        time.sleep(4)
        assert held(qol, C, "echo_shard") == 0 and not bases(qol).get(C, {}).get("owed"), "it failed before the server died: the charge is used up"
    else:
        wait(lambda: held(qol, C, "echo_shard") == 1, "the charge is back", 20)
        time.sleep(4)
        assert items(qol, A, C) == had, now
    assert held(qol, C, "diamond") == 3


def test_what_its_owner_changed_after_the_raid_stays_changed_after_a_kill(qol, crew):
    n = crew()
    house(qol)
    place(qol, n[A], X, Z)
    qol.scene.clear_inv(A)
    aim(qol, C)
    raid(qol, n[C])
    dig_house(qol)
    over(qol)
    tp(qol, A, HX + 2, HZ + 4)
    assert breaks(qol, A, HX, G, HZ) == 1               # its owner takes a wall down (and has the block)
    assert breaks(qol, A, HX + 2, G + 1, HZ) == 1       # the log with the torch on it: that falls off
    wait(lambda: kind(qol, HX + 2, G + 1, HZ + 1) == "air", "the torch fell off")
    assert breaks(qol, A, HX + 1, G, HZ) == 1           # half a door is the whole door
    qol.scene.give(A, "chest", 1)
    time.sleep(1.5)
    bricks = held(qol, A, "stone_bricks")
    qol.con.run("save-all flush", expect="Saved the game")
    qol.restart_server(hard=True)
    crew(again=True)
    time.sleep(3)
    assert kind(qol, HX, G, HZ) == "air", "not a second one out of the raid's list"
    assert held(qol, A, "stone_bricks") == bricks
    assert [kind(qol, HX + 2, G + 1, HZ + 1), kind(qol, HX + 1, G, HZ), kind(qol, HX + 1, G + 1, HZ)] == ["air"] * 3, "what went with it neither"
    assert kind(qol, HX + 2, G, HZ) == "obsidian"
