"""Base turrets (docs/BASE-TURRETS.md) on a real server: whom they shoot and whom never, the warning, three hearts, the border both ways, what
their kills leave, raids, rounds, and that a turret and its rounds are there exactly once whatever happens. The rules alone are
TurretRulesTest, the balance TurretBalanceTest. Raw protocol clients (test_bases.py).
"""
import time

import pytest

from qol_fixtures import GROUND

from .test_bases import (A, AT, B, C, FAST, X, Z, Hands, base, bases, held, nets, place, raid, said, three, tp)   # noqa: F401
from .test_bases_crash import crew, kill_at           # noqa: F401
from .test_friends import wait
from .test_herds import SPECIES, calm, count, pen
from .test_herds import summon as herd
from .test_shops_core import sell_shop

G = GROUND
GUN = (X + 4, G, Z + 4)
W = "execute in minecraft:overworld run "
EDGE = X + 48                                         # the last column of the land


def key(at=GUN):
    return "%s:%d:%d:%d" % (WORLD[0], *at)


WORLD = ["world"]


def events(qol, mark, name):
    return [e for e in qol.con.logs("SMPBASE", mark) if e["event"] == name]


def guns(qol, who=A):
    return ((bases(qol).get(who) or {}).get("turrets") or {"all": []})["all"]


def gun(qol, i=0):
    return guns(qol)[i]


def health(qol, who):
    return qol.con.player(who)["health"]


def do(qol, who, what, at=None):
    return qol.con.test("state", "turret-do", who, what, *([key(at)] if at else []))["did"]


def put_gun(qol, n, at=GUN, rounds=64):
    """`n` clicks the ground with a turret in hand; returns the messages they got."""
    x, y, z = at
    qol.scene.clear_inv(n.name)
    qol.con.test("state", "turret-item", n.name, rounds)
    tp(qol, n.name, x + 2, z)
    mark = qol.con.mark
    n.click_block(x, y - 1, z)
    wait(lambda: events(qol, mark, "turret-place") or events(qol, mark, "turret-refused"), "the click did something")
    time.sleep(0.3)
    return [k for k in said(qol, mark, n.name) if not k.startswith("hint-")]      # (those come when they like)


@pytest.fixture
def guarded(qol, three):
    """A's base with a loaded turret; A, B (a friend) and C (a stranger) are away, nothing is near it."""
    a, b, c = three
    WORLD[0] = "world"
    place(qol, a, X, Z)
    WORLD[0] = base(qol, A)["world"]
    assert "turret-placed" in put_gun(qol, a)
    for who, dz in ((A, 0), (B, 3), (C, 6)):
        qol.scene.clear_inv(who)
        tp(qol, who, X + 100, Z + dz)
    qol.con.run(W + f"kill @e[type=!player,type=!item_display,x={X},y={G},z={Z},distance=..60]")
    yield a, b, c
    qol.con.run(W + f"kill @e[type=!player,type=!item_display,x={X},y={G},z={Z},distance=..60]")


def shots(qol, mark):
    return events(qol, mark, "turret-shot")


def watch(qol, seconds):
    mark = qol.con.mark
    time.sleep(seconds)
    return shots(qol, mark)


def summon(qol, kind, x, z, extra="", tag="t"):
    qol.con.run(W + f'summon {kind} {x + 0.5} {G} {z + 0.5} {{Tags:["{tag}"],PersistenceRequired:1b{"," + extra if extra else ""}}}')


# a monster that stays where it is. (Not NoAI: without a mind it is somebody's decoration, and no target anywhere.)
STANDS = "attributes:[{id:\"minecraft:movement_speed\",base:0.0d}]"


def alive(qol, tag="t"):
    return int(qol.con.run(W + f"execute if entity @e[tag={tag}]", expect=r"Test (?:passed\D*(\d+)|failed)")[1] or 0)


def test_what_it_costs(qol):
    """A netherite ingot, 4 diamonds, 3 iron blocks, a redstone block (owner, 12-28), and no other recipe takes them."""
    grid = "DIAMOND NETHERITE_INGOT DIAMOND DIAMOND REDSTONE_BLOCK DIAMOND IRON_BLOCK IRON_BLOCK IRON_BLOCK"
    assert qol.con.test("state", "base-crafts-to", grid)["recipe"] == "smp:base_turret"


def test_where_it_goes_and_who_may(qol, three):
    a, b, c = three
    qol.scene.clear_area(X + 80, Z, r=5)
    assert put_gun(qol, a) == ["turret-no-base"]
    place(qol, a, X, Z)
    WORLD[0] = base(qol, A)["world"]
    assert put_gun(qol, a, (X + 80, G, Z)) == ["turret-outside"]
    assert put_gun(qol, b) == ["turret-friends-base"], "a friend can't put one up"
    qol.scene.clear_inv(C)
    qol.con.test("state", "turret-item", C, 64)
    tp(qol, C, GUN[0] + 2, GUN[2])
    mark = qol.con.mark
    c.click_block(GUN[0], G - 1, GUN[2])
    wait(lambda: "base-not-yours" in said(qol, mark, C), "nor a stranger")
    assert guns(qol) == [] and held(qol, B, "barrier") == held(qol, C, "barrier") == 1, "and nobody lost it"
    for i in range(4):
        got = put_gun(qol, a, (X - 6 + 3 * i, G, Z + 6), rounds=i)
        assert ("turret-placed" if i else "turret-placed-empty") in got, got
    assert put_gun(qol, a, (X - 6, G, Z + 9)) == ["turret-most"], "four, whatever the size"
    assert [g["rounds"] for g in guns(qol)] == [0, 1, 2, 3] and all(g["heads"] == 1 for g in guns(qol))
    # nobody breaks it by hand, and the block doesn't move or burst
    at = (X - 6, G, Z + 6)
    tp(qol, C, X - 6, Z + 8, facing=at)
    c.hit(at, 2)
    assert qol.con.block(*at)["type"] == "barrier" and len(guns(qol)) == 4


def test_monsters_and_nothing_else(qol, guarded):
    tp(qol, A, X + 14, Z + 14)                         # (somebody has to be near)
    wait(lambda: gun(qol)["awake"], "awake", 5)
    kinds = ["cow", "villager", "iron_golem", "wandering_trader", "enderman", "piglin", "zombified_piglin", "trader_llama"]
    for i, k in enumerate(kinds):
        summon(qol, k, X + 6 + i % 4 * 2, Z + 8 + i // 4 * 2, ("NoAI:1b" if k == "iron_golem" else "NoAI:0b") + (",IsImmuneToZombification:1b" if k == "piglin" else ""))
    summon(qol, "wolf", X, Z + 6, "Tame:1b")
    summon(qol, "zombie", X + 2, Z + 8, 'CustomName:"Bob",equipment:{head:{id:"stone_button",count:1}}')
    got = watch(qol, 5)
    assert got == [] and alive(qol) == len(kinds) + 2, got
    qol.con.run(W + "kill @e[tag=t]")
    mark = qol.con.mark
    summon(qol, "zombie", X + 8, Z + 8, "equipment:{head:{id:\"stone_button\",count:1}}", "z")
    wait(lambda: alive(qol, "z") == 0, "a zombie dies", 12)
    s = shots(qol, mark)
    assert {x["who"] for x in s} == {"MONSTER"} and gun(qol)["rounds"] == 64 - len(s)
    assert events(qol, mark, "turret-killed")


def test_its_kills_leave_nothing_but_what_was_somebodys(qol, guarded):
    tp(qol, A, X + 14, Z + 14)
    items = f"@e[type=item,x={X},y={G},z={Z},distance=..30]"
    orbs = f"@e[type=experience_orb,x={X},y={G},z={Z},distance=..30]"
    n = lambda sel: int(qol.con.run(W + f"execute if entity {sel}", expect=r"Test (?:passed\D*(\d+)|failed)")[1] or 0)
    qol.con.run(f"effect give {A} resistance 60 4")    # (they all go for A, and the turret has to hit them in that crowd)
    qol.con.run(f"attribute {A} minecraft:knockback_resistance base set 1")       # (or they shove A out of its reach)
    for i in range(5):
        summon(qol, "skeleton", X + 7 + i, Z + 9, 'equipment:{head:{id:"stone_button",count:1}}')
    try:
        for _ in range(8):                             # (they keep 15 blocks from A, so one often ends up behind A, out of the turret's 16: back in)
            end = time.time() + 6
            while alive(qol) and time.time() < end:
                time.sleep(0.3)
            if not alive(qol):
                break
            qol.con.run(W + f"tp @e[type=skeleton,tag=t] {X + 9} {G} {Z + 9}")
        assert alive(qol) == 0, "five skeletons"
    finally:
        qol.con.run(f"attribute {A} minecraft:knockback_resistance base reset")
    assert n(items) == 0 and n(orbs) == 0, "no farm"
    # one that picked up a sword from the ground (drop chance 2 = as the game marks it)
    mark = qol.con.mark
    summon(qol, "zombie", X + 8, Z + 8, 'equipment:{mainhand:{id:"diamond_sword",count:1},head:{id:"stone_button",count:1}},drop_chances:{mainhand:2.0f}')
    wait(lambda: alive(qol) == 0, "the thief", 15)
    assert events(qol, mark, "turret-killed")[-1]["kept"] == 1 and n(items) == 1, "somebody's sword is still there"


def test_visitors_are_left_alone_until_its_owner_says_so(qol, guarded):
    tp(qol, C, X + 8, Z + 8)
    assert watch(qol, 6) == [], "a new turret doesn't shoot visitors"
    mark, t = qol.con.mark, time.time()
    assert do(qol, A, "strangers")
    wait(lambda: "turret-warning" in said(qol, mark, C), "warned", 5)
    first = wait(lambda: shots(qol, mark), "the first shot", 12)
    assert 4.5 <= time.time() - t < 9 and first[0]["who"] == "STRANGER", "after five seconds"
    assert len(events(qol, mark, "turret-warns")) == 1
    at = qol.con.player(C)
    time.sleep(25)
    now = qol.con.player(C)
    assert abs(now["x"] - at["x"]) + abs(now["z"] - at["z"]) < 0.1, "a hit doesn't shove"
    assert 6 <= health(qol, C) < 12, health(qol, C)
    assert "turret-shooting" in said(qol, mark, C)
    # out for a moment and in again: they know. Friends and the owner stand right there all the time
    tp(qol, B, X + 6, Z + 8)
    tp(qol, A, X + 8, Z + 6)
    qol.con.run(f"effect give {C} instant_health 1 5")
    time.sleep(5)
    who = {x.get("player") for x in shots(qol, mark)}
    assert who == {C}
    assert health(qol, A) == 20 and health(qol, B) == 20


def test_no_shot_through_a_friend_a_pet_or_a_wall(qol, guarded):
    do(qol, A, "strangers")
    x, y, z = GUN
    tp(qol, B, x + 3, z)                               # the friend stands in the line
    tp(qol, C, x + 8, z)
    assert watch(qol, 9) == [], "not past a friend"
    tp(qol, B, X + 100, Z)
    summon(qol, "cow", x + 4, z, "NoAI:1b")
    assert watch(qol, 5) == [], "not past an animal"
    qol.con.run(W + "kill @e[tag=t]")
    qol.scene.fill(x + 4, G, z - 6, x + 4, G + 4, z + 6, "stone")
    try:
        assert watch(qol, 5) == [], "not through a wall"
    finally:
        qol.scene.fill(x + 4, G, z - 6, x + 4, G + 4, z + 6, "air")
    mark = qol.con.mark
    wait(lambda: shots(qol, mark), "and now it does", 12)


@pytest.mark.parametrize("mode", ["creative", "spectator"])
def test_whoever_only_watches_is_no_target(qol, guarded, mode):
    do(qol, A, "strangers")
    qol.con.run(f"gamemode {mode} {C}")
    tp(qol, C, X + 8, Z + 8)
    assert watch(qol, 7) == []
    qol.con.run(f"gamemode survival {C}")


@pytest.mark.parametrize("way", ["default", "each", "flag"])
def test_a_hidden_admin_is_neither_shot_nor_given_away(qol, guarded, way):
    """Hidden for everybody (Paper), from each player (what vanish plugins do), or only marked as "vanished" (their common sign)."""
    do(qol, A, "strangers")
    try:
        qol.con.test("state", "turret-admin", C, way)
        before, mark = gun(qol)["yaw"], qol.con.mark
        tp(qol, C, GUN[0] + 5, GUN[2])
        assert watch(qol, 7) == [], "it doesn't shoot at them"
        assert gun(qol)["yaw"] == before, "nor turn to them"
        assert events(qol, mark, "turret-warns") == [], "nor aim"
        # standing in the line they don't stop it either: a gun that holds its fire for nobody shows that somebody is there
        summon(qol, "husk", GUN[0] + 9, GUN[2], STANDS)
        wait(lambda: any(e["type"] == "HUSK" for e in shots(qol, mark)), "it shoots a monster behind them", 12)
        assert health(qol, C) == 20 and all(e["type"] == "HUSK" for e in shots(qol, mark))
    finally:
        qol.con.test("state", "turret-admin", C, "off")
    qol.con.run(W + "kill @e[tag=t]")
    mark = qol.con.mark
    wait(lambda: any(e["type"] == "PLAYER" for e in shots(qol, mark)), "seen again, they are a stranger like any other", 15)


def test_a_hidden_admin_alone_in_the_world(qol, guarded):
    """Everybody who can't see them is in the Nether."""
    do(qol, A, "strangers")
    try:
        for who in (A, B):
            qol.con.run(f"gamemode spectator {who}")
            qol.con.run(f"execute in minecraft:the_nether run tp {who} 0 100 0")
        qol.con.test("state", "turret-admin", C, "each")
        mark = qol.con.mark
        tp(qol, C, GUN[0] + 5, GUN[2])
        assert watch(qol, 7) == [] and events(qol, mark, "turret-warns") == []
    finally:
        qol.con.test("state", "turret-admin", C, "off")
        for who in (A, B):
            qol.con.run(W + f"tp {who} {X + 100} {G} {Z}")
            qol.con.run(f"gamemode survival {who}")


def test_shop_customers_are_safe(qol, guarded):
    do(qol, A, "strangers")
    tp(qol, A, X + 14, Z + 10)
    sell_shop(qol, A, (X + 12, G, Z + 12))
    tp(qol, C, X + 11, Z + 9)
    assert watch(qol, 9) == []


@pytest.fixture
def edge(qol, three):
    """A turret two blocks from the border."""
    a, b, c = three
    place(qol, a, X, Z)
    WORLD[0] = base(qol, A)["world"]
    qol.scene.fill(EDGE - 6, G, Z - 6, EDGE + 8, G + 4, Z + 6, "air")
    qol.scene.fill(EDGE - 6, G - 1, Z - 6, EDGE + 8, G - 1, Z + 6, "grass_block")
    at = (EDGE - 2, G, Z)
    assert "turret-placed" in put_gun(qol, a, at)
    do(qol, A, "strangers")
    tp(qol, A, X, Z + 6)
    tp(qol, B, X, Z + 9)
    yield at, a, b, c


def test_never_at_anybody_outside_the_border_and_they_cant_hurt_it_from_there(qol, edge):
    at, a, b, c = edge
    tp(qol, C, EDGE + 1, Z)                            # one step outside, three blocks from the barrel
    summon(qol, "husk", EDGE + 2, Z + 3, STANDS)
    assert watch(qol, 8) == [], "no stranger and no monster out there"
    # the same in a raid, for a raider who stands outside
    tp(qol, C, X + 3, Z + 3)
    raid(qol, c)
    tp(qol, C, EDGE + 1, Z)
    qol.con.run(f"effect give {C} instant_health 1 5")
    assert watch(qol, 6) == []
    mark = qol.con.mark
    qol.con.test("state", "turret-hurt", C, *at, 500)
    time.sleep(0.5)
    assert not gun(qol)["broken"] and "turret-from-outside" in said(qol, mark, C) and events(qol, mark, "turret-edge"), "told, and shown where the edge is"
    # one step inside: both ways again
    tp(qol, C, EDGE, Z)
    s = wait(lambda: shots(qol, mark), "inside it shoots", 6)
    assert s[0]["who"] == "RAIDER"
    qol.con.test("state", "turret-hurt", C, *at, 500)
    assert gun(qol)["broken"]


# ------------------------------------------------------------------ shooting back
def at(qol, who, x, z):
    """Exactly there (tp() puts them on the middle of a block)."""
    qol.con.run(W + f"tp {who} {x:.3f} {G} {z:.3f}")
    time.sleep(0.5)


def hurt(qol, who, amount=2.0, at=GUN):
    qol.con.test("state", "turret-hurt", who, *at, amount)


@pytest.fixture
def raided(qol, guarded):
    """A raid by C, who is out of the turret's own range and doesn't die of it."""
    a, b, c = guarded
    qol.con.run(f"effect give {C} instant_health 1 5")
    tp(qol, C, X + 3, Z + 3)
    time.sleep(1.5)                                    # (the land around is loaded with them)
    for x0 in (GUN[0] - 40, GUN[0] + 1):               # (never over the turret or the base block)
        qol.scene.fill(x0, G, GUN[2] - 3, x0 + 39, G + 4, GUN[2] + 3, "air")
    raid(qol, c)
    tp(qol, C, GUN[0] - 30, GUN[2])
    qol.con.run(f"effect give {C} resistance 600 4")
    time.sleep(1.5)
    yield a, b, c
    qol.con.run(f"effect clear {C}")


def test_a_raider_who_hits_it_from_far_away_is_shot_at(qol, raided):
    assert watch(qol, 5) == [], "30 blocks away: nobody looks that far by itself"
    mark = qol.con.mark
    hurt(qol, C)
    got = wait(lambda: len(shots(qol, mark)) >= 6 and shots(qol, mark), "it shoots back", 8)
    assert {(s["player"], s["who"]) for s in got} == {(C, "RAIDER")} and all(29 < s["dist"] < 31 for s in got)
    assert gun(qol)["look"] in ("turret_head_warn", "turret_head_fire")
    hurt(qol, C)
    time.sleep(1)
    assert said(qol, mark, C).count("turret-back") == 1, "said once in a raid, not at every shot"
    # ten seconds after their last hit it is over
    qol.con.clock(11)
    time.sleep(1.5)
    assert watch(qol, 4) == []
    hurt(qol, C)
    wait(lambda: len(shots(qol, mark)) > len(got) + 2, "again", 5)
    # a friend at the same place is never one it shoots at
    mark = qol.con.mark
    qol.con.clock(11)
    tp(qol, B, GUN[0] - 28, GUN[2] + 2)
    hurt(qol, B, 500)
    time.sleep(1.5)
    assert watch(qol, 3) == [] and not gun(qol)["broken"]


def test_48_blocks_is_the_end_for_both(qol, raided):
    x, z = GUN[0] + 0.5, GUN[2] + 0.5
    qol.scene.fill(GUN[0] - 3, G, GUN[2] - 50, GUN[0] + 3, G + 4, GUN[2] - 8, "air")
    # (from its eye, 0.66 up, to their chest, 1.08 up)
    side = (48 ** 2 - 0.42 ** 2) ** 0.5
    at(qol, C, x, z - side - 0.02)
    mark = qol.con.mark
    hurt(qol, C, 500)
    assert not gun(qol)["broken"] and "turret-too-far" in said(qol, mark, C), "a hair too far: nothing, and why"
    assert watch(qol, 3) == []
    at(qol, C, x, z - side + 0.02)
    mark = qol.con.mark
    hurt(qol, C)
    s = wait(lambda: shots(qol, mark), "a hair nearer: it can be hurt, and it shoots", 5)
    assert 47.9 < s[0]["dist"] <= 48
    at(qol, C, x, z - side - 0.02)
    time.sleep(1)
    assert watch(qol, 3) == [], "and a step back is out of it, at once"


def test_getting_behind_something_stops_it(qol, raided):
    x, z = GUN[0], GUN[2]
    mark = qol.con.mark
    hurt(qol, C)
    wait(lambda: shots(qol, mark), "it shoots back", 5)
    qol.scene.fill(x - 25, G, z - 2, x - 25, G + 3, z + 2, "stone")
    try:
        time.sleep(0.5)
        assert watch(qol, 4) == []
        qol.scene.fill(x - 25, G, z - 2, x - 25, G + 3, z + 2, "air")
        mark = qol.con.mark
        wait(lambda: shots(qol, mark), "out again, within the ten seconds", 3)
    finally:
        qol.scene.fill(x - 25, G, z - 2, x - 25, G + 3, z + 2, "air")


def test_leaving_the_land_stops_it(qol, edge):
    at_, a, b, c = edge
    do(qol, A, "monsters")
    tp(qol, C, X + 3, Z + 3)
    raid(qol, c)
    qol.con.run(f"effect give {C} resistance 600 4")
    tp(qol, C, EDGE - 25, Z)
    time.sleep(1)
    mark = qol.con.mark
    hurt(qol, C, at=at_)
    wait(lambda: shots(qol, mark), "it shoots back", 5)
    tp(qol, C, EDGE + 1, Z)
    time.sleep(0.6)
    assert watch(qol, 4) == [], "three blocks from it, but off the land"
    tp(qol, C, EDGE - 25, Z)
    qol.con.run(f"effect clear {C}")


def test_two_raiders_in_turns(qol, raided):
    a, b, c = raided
    qol.con.test("reset", "friends")                   # (B raids too)
    tp(qol, B, GUN[0] + 30, GUN[2])
    qol.con.run(f"effect give {B} resistance 600 4")
    x, z = GUN[0], GUN[2]
    wall = {C: x - 25, B: x + 25}

    def cover(who, block):
        qol.scene.fill(wall[who], G, z - 2, wall[who], G + 3, z + 2, block)
    try:
        cover(B, "stone")
        for _ in range(3):
            for up, down in ((C, B), (B, C)):
                cover(up, "air")
                cover(down, "stone")
                time.sleep(0.6)
                mark = qol.con.mark
                hurt(qol, up)
                wait(lambda: len(shots(qol, mark)) >= 2, f"at {up}, who is the one in the open", 5)
                assert {s["player"] for s in shots(qol, mark)} == {up}
        # both in the open: one after the other or not, nobody gets more than the one heart a second
        cover(B, "air")
        cover(C, "air")
        hurt(qol, B)
        hurt(qol, C)
        mark, t = qol.con.mark, time.time()
        time.sleep(8)
        n, sec = [s["player"] for s in shots(qol, mark)], time.time() - t
        assert n and max(n.count(B), n.count(C)) <= 2 * sec + 2
    finally:
        cover(B, "air")
        cover(C, "air")
        qol.con.run(f"effect clear {B}")


@pytest.mark.parametrize("model,open_", [("cagouille", False), ("highwayman", True)], ids=["closed", "open"])
def test_a_raider_in_a_car(qol, raided, request, model, open_):
    request.addfinalizer(lambda: qol.con.test("reset", "garage"))
    x, z = GUN[0] - 30, GUN[2]
    car = qol.con.test("state", "garage-spawn", C, model, x, G, z)["id"]
    qol.con.test("state", "garage-seat", C, car, 1)
    time.sleep(1.5)
    assert C in next(k for k in qol.con.test("state", "garage")["cars"] if k["id"] == car)["riders"]
    mark = qol.con.mark
    hurt(qol, C, 30)
    left = [e for e in events(qol, mark, "turret-hurt")]
    if open_:
        assert left
        wait(lambda: any(s["player"] == C and s["hit"] for s in shots(qol, mark)), "an open car is no cover", 8)
    else:
        assert not left and "turret-from-car" in said(qol, mark, C), "nobody can hit them in there: they can't hurt it either"
        assert watch(qol, 4) == []


def test_running_sideways_makes_it_miss(qol, raided):
    """At 47 blocks: somebody who stands there is hit nearly every time, somebody who runs across much less."""
    x, z = GUN[0] + 0.5, GUN[2] + 0.5
    qol.scene.fill(GUN[0] - 8, G, GUN[2] - 48, GUN[0] + 8, G + 4, GUN[2] - 8, "air")

    def play(step, seconds=22):
        """tp ten times a second, back and forth over ten blocks."""
        mark, end, where, way = qol.con.mark, time.time() + seconds, 0.0, 1
        hurt(qol, C, 0.5)
        nxt = again = time.time()
        while time.time() < end:
            if time.time() - again > 5:
                again = time.time()
                hurt(qol, C, 0.5)
            if step:
                where += way * step
                if abs(where) > 5:
                    way = -way
                qol.con.proc.send(W + f"tp {C} {x + where:.3f} {G} {z - 47:.3f}")
            nxt += 0.1
            time.sleep(max(0, nxt - time.time()))
        got = shots(qol, mark)[4:]                      # (until it knows how fast they are)
        assert len(got) > 15, len(got)
        return sum(s["hit"] for s in got) / len(got), got
    at(qol, C, x, z - 47)
    still, _ = play(0)
    runs, got = play(0.56)                              # 5.6 blocks a second: a sprint
    print(f"hit: standing {still:.2f}, sprinting {runs:.2f}; measured {sum(s['across'] for s in got) / len(got):.1f} blocks/s")
    assert still > 0.8 and runs < 0.6 * still


def test_a_raid_it_kills_it_breaks_it_comes_back(qol, guarded):
    a, b, c = guarded
    tp(qol, A, X + 40, Z + 40)
    tp(qol, C, X + 3, Z + 3)
    mark = qol.con.mark
    raid(qol, c)
    wait(lambda: "turret-raider" in said(qol, mark, C), "told once what shoots at them", 6)
    wait(lambda: qol.con.player(C).get("dead"), "it kills raiders", 60)
    d = events(qol, mark, "turret-death")
    assert d and d[0]["player"] == C
    line = [ln for ln in qol.con.logs("SMPBASE", mark) if ln["event"] == "respawn"]
    qol.con.test("state", "respawn", C)
    time.sleep(1)
    # by hand: not at once, then broken for the rest of the raid
    qol.con.run(f"effect give {C} resistance 60 4")
    tp(qol, C, GUN[0], GUN[2] + 2, facing=GUN)
    c.hit(GUN, 2)
    assert not gun(qol)["broken"]
    c.hit(GUN, 6)
    st = gun(qol)
    assert st["broken"] and st["look"] == "turret_head_broken" and "turret-broken-raider" in said(qol, mark, C) and "turret-broken" in said(qol, mark, A)
    assert watch(qol, 3) == [], "broken: it's quiet"
    n = st["rounds"]
    qol.con.clock(301)
    wait(lambda: not bases(qol)[A]["raid"], "the raid is over", 10)
    st = gun(qol)
    assert not st["broken"] and st["rounds"] == n == st["written"], "whole again, with the rounds that were left"
    assert line is not None


def test_raiders_shoot_it_and_throw_grenades(qol, guarded):
    a, b, c = guarded
    qol.con.run(f"effect give {C} resistance 60 4")
    tp(qol, C, GUN[0], GUN[2] + 6)
    qol.con.test("state", "turret-hurt", C, *GUN, 500)
    assert not gun(qol)["broken"], "no raid: nobody hurts it"
    tp(qol, C, X + 3, Z + 3)
    raid(qol, c)
    tp(qol, C, GUN[0], GUN[2] + 6)
    qol.con.test("state", "turret-hurt", B, *GUN, 500)
    assert not gun(qol)["broken"], "a friend's bullets don't"
    qol.con.test("state", "turret-hurt", C, *GUN, 30)
    assert not gun(qol)["broken"]
    qol.con.test("state", "turret-hurt", C, *GUN, 51)
    assert gun(qol)["broken"]


def test_rounds_in_and_out_owner_and_friend(qol, guarded):
    a, b, c = guarded
    qol.con.test("state", "turret-rounds", A, 100)
    assert do(qol, A, "load", GUN) == 100 and gun(qol)["rounds"] == 164 and held(qol, A, "iron_nugget") == 0
    qol.con.test("state", "turret-rounds", B, 128)
    assert do(qol, B, "load", GUN) == 92 and gun(qol)["rounds"] == 256, "full: the rest stays"
    assert held(qol, B, "iron_nugget") == 36 and not (bases(qol).get(B) or {}).get("owed")
    assert do(qol, B, "load", GUN) == 0
    qol.con.test("state", "turret-rounds", C, 10)
    assert do(qol, C, "load", GUN) == 0 and held(qol, C, "iron_nugget") == 10, "not a stranger"
    for who in (B, C):
        assert do(qol, who, "unload", GUN) == 0 and do(qol, who, "down", GUN) == 0
    assert do(qol, A, "unload", GUN) == 256 and held(qol, A, "iron_nugget") == 256 and gun(qol)["look"] == "turret_head_empty"
    assert do(qol, A, "load", GUN) == 256
    # it keeps them in the item, and there must be room for it
    for i in range(36):
        qol.con.run(f"item replace entity {A} {'hotbar' if i < 9 else 'inventory'}.{i if i < 9 else i - 9} with stone 64")
    assert do(qol, A, "down", GUN) == 0 and len(guns(qol)) == 1, "no room: it stays up"
    qol.scene.clear_inv(A)
    assert do(qol, A, "down", GUN) == 1 and guns(qol) == [] and qol.con.block(*GUN)["type"] == "air" and held(qol, A, "barrier") == 1
    tp(qol, A, GUN[0] + 2, GUN[2])
    a.click_block(GUN[0], G - 1, GUN[2])
    wait(lambda: guns(qol), "up again")
    assert gun(qol)["rounds"] == 256


def test_it_comes_back_when_the_base_goes(qol, guarded):
    a, b, c = guarded
    put_gun(qol, a, (X - 5, G, Z + 5), rounds=7)
    qol.scene.clear_inv(A)
    assert qol.con.test("state", "base-down", A)["ok"]
    assert held(qol, A, "barrier") == 2 and held(qol, A, "bedrock") == 1 and qol.con.block(*GUN)["type"] == "air"
    # and when it falls, with the owner away and no room afterwards
    qol.scene.clear_inv(A)
    place(qol, a, X, Z)
    put_gun(qol, a, rounds=33)
    for i in range(36):
        qol.con.run(f"item replace entity {A} {'hotbar' if i < 9 else 'inventory'}.{i if i < 9 else i - 9} with stone 64")
    assert qol.con.test("state", "base-fall", A)["ok"]
    a.c.close()
    owed = lambda: sorted((o["kind"], o["level"]) for o in bases(qol)[A]["owed"])
    time.sleep(4)
    assert owed() == [("BASE", 0), ("TURRET", 33)], "they wait"
    n = Hands(qol, A)
    try:
        time.sleep(5)
        assert owed() == [("BASE", 0), ("TURRET", 33)] and held(qol, A, "barrier") == 0, "no room: still"
        qol.scene.clear_inv(A)
        wait(lambda: not owed(), "handed over", 10)
        assert held(qol, A, "barrier") == 1 and held(qol, A, "bedrock") == 1
    finally:
        n.c.close()
        time.sleep(1)


def test_a_base_that_moves_takes_them_along_as_items(qol, guarded):
    """Moving = taking the block up and putting it down somewhere else: nothing stays behind, and they go up at the new place as they were."""
    a, b, c = guarded
    qol.scene.clear_inv(A)
    assert qol.con.test("state", "base-down", A)["ok"]
    assert guns(qol) == [] and held(qol, A, "barrier") == 1
    qol.scene.clear_area(X + 30, Z + 30, r=6)
    n = held(qol, A, "barrier")
    qol.scene.clear_inv(A)
    place(qol, a, X + 30, Z + 30)
    assert guns(qol) == [] and qol.con.block(*GUN)["type"] == "air" and n == 1
    assert put_gun(qol, a, (X + 34, G, Z + 34)) and gun(qol)["rounds"] == 64
    qol.con.run(W + f"kill @e[type=item,x={X},y={G},z={Z},distance=..60]")


def test_gone_offline_in_the_middle(qol, guarded):
    """Its target logs out while it shoots, its owner right after loading it."""
    a, b, c = guarded
    qol.con.test("state", "turret-rounds", A, 50)
    qol.con.test("state", "turret-do", A, "load", key())
    a.c.close()
    time.sleep(2)
    assert gun(qol)["rounds"] == 114
    a = Hands(qol, A)
    try:
        time.sleep(2)
        assert held(qol, A, "iron_nugget") == 0 and gun(qol)["rounds"] == 114, "in the turret, and only there"
        do(qol, A, "strangers")
        tp(qol, C, X + 8, Z + 8)
        mark = qol.con.mark
        wait(lambda: shots(qol, mark), "it shoots", 15)
        c.c.close()
        time.sleep(1.5)
        assert watch(qol, 4) == [] and gun(qol)["look"] == "turret_head", "nobody there any more: it watches again"
        assert not [ln for ln in qol.con.proc.lines[mark:] if "Exception" in ln]
    finally:
        a.c.close()
        time.sleep(1)


def test_no_shot_through_a_stack_of_animals(qol, guarded):
    """The one cow that stands for many is in the way like any animal, and nobody loses one of them."""
    do(qol, A, "strangers")
    x, y, z = GUN
    pen(qol, X + 24, Z + 24)
    tp(qol, A, X + 24, Z + 30)
    herd(qol, "cow", 6, SPECIES["cow"], x=X + 24, z=Z + 24)
    for _ in range(4):                                 # (whoever stood in another corner of the pen joins at a later look)
        calm(qol)
        if count(qol, X + 24, Z + 24)["entities"] == 1:
            break
    def hold():                                        # (not with NoAI: that makes it different from the others, and they step out)
        qol.con.run(W + f"tp @e[type=cow] {x + 3.5} {y} {z + 0.5} 0 0")
    hold()
    time.sleep(0.5)
    before = count(qol, x + 3, z)
    assert (before["entities"], before["total"]) == (1, 6), before
    tp(qol, C, x + 8, z)
    mark = qol.con.mark
    for _ in range(45):
        hold()
        time.sleep(0.2)
    assert shots(qol, mark) == []
    after = count(qol, x + 3, z)
    assert (after["entities"], after["total"]) == (1, 6), after
    qol.con.run(W + "kill @e[type=cow]")


def test_off_is_off(qol, guarded):
    tp(qol, C, X + 8, Z + 8)
    do(qol, A, "strangers")
    do(qol, A, "off")
    assert watch(qol, 7) == [] and gun(qol)["look"] == "turret_head_off"
    do(qol, A, "on")
    with qol.override({"bases.turret.enabled": False}):
        assert watch(qol, 7) == [], "the server's own switch"
        assert do(qol, A, "down", GUN) == 1, "taking it down still works"
        assert "turret-closed" in put_gun(qol, guarded[0])


def settled(qol, rounds):
    """One turret and every round, wherever they are."""
    r = bases(qol).get(A) or {}
    up, owed = guns(qol), r.get("owed") or []
    n = len(up) + held(qol, A, "barrier") + sum(o["kind"] == "TURRET" for o in owed)
    in_it = sum(g["rounds"] for g in up) + held(qol, A, "iron_nugget") + sum(o["level"] for o in owed if o["kind"] in ("TURRET", "ROUNDS"))
    assert n == 1, (up, owed)
    if not held(qol, A, "barrier"):
        assert in_it == rounds, (in_it, up, owed)
    assert (qol.con.block(*GUN)["type"] == "barrier") == bool(up)


@pytest.mark.parametrize("point", ["APPLIED", "WRITTEN", "SAVED", "DONE"])
@pytest.mark.parametrize("step", ["load", "down"])
def test_kill_9(qol, crew, point, step):
    n = crew()
    place(qol, n[A], X, Z)
    WORLD[0] = base(qol, A)["world"]
    put_gun(qol, n[A], rounds=20)
    qol.scene.clear_inv(A)
    qol.con.test("state", "turret-rounds", A, 50)
    qol.con.run("save-all flush", expect="Saved the game")
    kill_at(qol, point, "turret-do", A, step, key())
    crew(again=True)
    settled(qol, 70)
    done = point in ("SAVED", "DONE")
    if step == "load":
        assert gun(qol)["rounds"] == (70 if done else 20)
    else:
        assert len(guns(qol)) == (0 if done else 1)


def test_kill_9_while_a_friends_rounds_are_on_their_way(qol, crew):
    n = crew()
    place(qol, n[A], X, Z)
    WORLD[0] = base(qol, A)["world"]
    put_gun(qol, n[A], rounds=20)
    qol.scene.clear_inv(A)
    qol.con.test("state", "friends-make", A, C)
    qol.con.test("state", "turret-rounds", C, 50)
    qol.con.run("save-all flush", expect="Saved the game")
    kill_at(qol, "rounds", "turret-do", C, "load", key())
    crew(again=True)
    wait(lambda: held(qol, C, "iron_nugget") == 50, "they come back to the friend", 15)
    assert gun(qol)["rounds"] == 20


def test_kill_9_in_a_raid_and_while_it_shoots(qol, crew):
    n = crew()
    place(qol, n[A], X, Z)
    WORLD[0] = base(qol, A)["world"]
    put_gun(qol, n[A], rounds=200)
    qol.scene.clear_inv(A)
    qol.con.run(f"effect give {C} resistance 60 4")
    tp(qol, C, X + 3, Z + 3)
    raid(qol, n[C])
    mark = qol.con.mark
    wait(lambda: len(shots(qol, mark)) > 5, "shooting", 15)
    qol.con.test("state", "turret-hurt", C, *GUN, 500)
    assert gun(qol)["broken"]
    left = gun(qol)["rounds"]
    qol.restart_server(hard=True)
    crew(again=True)
    g = gun(qol)
    assert not g["broken"] and left <= g["rounds"] <= 200 and g["heads"] == 1, "whole, never fewer rounds than it had"
