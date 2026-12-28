"""A base protects (docs/BASE-PROTECTION.md § 1): what an outsider can't do in it by hand, by machine, by blast or by anything
they let loose; what still works for them; and what is refused as land. Every machine is also run where no base is: there it
does what the game does, so a green test here can't mean that nothing happened. Raw protocol clients (test_bases.py).
"""
import time

import pytest

from qol_fixtures import GROUND

from .test_bases import (A, AT, B, C, X, Z, base, bases, held, nets, place, said, three, tp)   # noqa: F401
from .test_friends import wait

BX = X + 48                                           # the last column inside
G = GROUND
W = "execute in minecraft:overworld run "


@pytest.fixture
def land(qol, three):
    """A's base, with C at its border (outside) and a clean strip on both sides of it."""
    a, b, c = three
    place(qol, a, X, Z)
    qol.scene.clear_inv(A)
    clean(qol)
    tp(qol, C, BX + 6, Z + 6)
    tp(qol, A, BX - 8, Z + 6)
    tp(qol, B, BX - 8, Z + 8)
    time.sleep(0.5)
    yield a, b, c
    qol.con.run(W + f"kill @e[type=!player,x={BX},y={G},z={Z},distance=..60,type=!item_display,type=!text_display]")
    clean(qol)


def clean(qol):
    qol.scene.fill(BX - 9, G, Z - 9, BX + 9, G + 9, Z + 9, "air")
    qol.scene.fill(BX - 9, G - 2, Z - 9, BX + 9, G - 1, Z + 9, "stone")


def kind(qol, x, y, z):
    return qol.con.block(x, y, z)["type"]


def breaks(qol, who, x, y, z):
    return qol.con.test("state", "base-break", who, x, y, z)["gone"] == 1


# ------------------------------------------------------------------ by hand

def test_only_friends_break_and_build(qol, land):
    a, b, c = land
    x = BX - 4
    for i in range(4):
        qol.scene.set(x, G, Z + i, "dirt")
    qol.con.test("hints", C)
    mark = qol.con.mark
    assert not breaks(qol, C, x, G, Z) and kind(qol, x, G, Z) == "dirt"
    assert said(qol, mark, C) == ["base-not-yours", "hint-base-refused"], "the first time it explains itself"
    assert not breaks(qol, C, x, G, Z)
    assert len(said(qol, mark, C)) == 2, "no spam"
    time.sleep(2.1)
    mark = qol.con.mark
    assert not breaks(qol, C, x, G, Z)
    assert said(qol, mark, C) == ["base-not-yours"], "later only the short line"
    # an answer is never swallowed because a tip happens to be on the action bar
    time.sleep(3.1)
    qol.con.test("hints", C)
    assert qol.con.test("state", "base-tip", C)["holds"] is True
    mark = qol.con.mark
    assert not breaks(qol, C, x, G, Z)
    assert "base-not-yours" in said(qol, mark, C), "refused without a word"
    assert breaks(qol, A, x, G, Z) and breaks(qol, B, x, G, Z + 1)
    qol.scene.set(BX + 1, G, Z, "dirt")
    assert breaks(qol, C, BX + 1, G, Z), "one block further it's nobody's"
    # building
    qol.scene.give(C, "cobblestone", 5)
    tp(qol, C, x, Z + 6)
    c.click_block(x, G - 1, Z + 5)
    time.sleep(0.6)
    assert kind(qol, x, G, Z + 5) == "air" and held(qol, C, "cobblestone") == 5
    qol.scene.give(A, "cobblestone", 5)
    tp(qol, A, x, Z + 6)
    a.click_block(x, G - 1, Z + 5)
    wait(lambda: kind(qol, x, G, Z + 5) == "cobblestone", "its owner builds")


def test_what_opens_and_what_doesnt(qol, land):
    a, b, c = land
    x = BX - 4
    qol.scene.set(x, G, Z, "chest")
    qol.scene.set(x, G, Z + 1, "lever[face=floor]")
    qol.scene.set(x, G, Z + 2, "oak_trapdoor[half=top]")
    qol.scene.set(x, G, Z + 3, "oak_door[half=lower]")
    qol.scene.set(x, G + 1, Z + 3, "oak_door[half=upper]")
    qol.scene.set(x, G, Z + 4, "barrel")
    tp(qol, C, x + 2, Z + 2)
    qol.scene.clear_inv(C)
    for dz in (1, 2):
        before = qol.con.block(x, G, Z + dz)["data"]
        c.click_block(x, G, Z + dz)
        time.sleep(0.4)
        assert qol.con.block(x, G, Z + dz)["data"] == before, dz
    c.click_block(x, G, Z + 3)
    wait(lambda: "open=true" in qol.con.block(x, G, Z + 3)["data"], "a hand door opens for visitors")
    assert qol.con.test("state", "can-open", C, x, G, Z)["why"] == "base", "quick-stack and peek neither"
    assert qol.con.test("state", "can-open", B, x, G, Z)["why"] in ("", "sight")
    tp(qol, B, x + 2, Z + 1)
    b.click_block(x, G, Z + 1)
    wait(lambda: "powered=true" in qol.con.block(x, G, Z + 1)["data"], "a friend pulls the lever")


def test_what_somebody_put_there_before_the_base_stays_theirs(qol, three):
    a, b, c = three
    clean(qol)
    x = BX - 4
    tp(qol, C, x + 2, Z)
    qol.scene.give(C, "chest", 2)
    c.click_block(x, G - 1, Z)
    wait(lambda: kind(qol, x, G, Z) == "chest", "C's chest")
    put_in = qol.con.run(W + f"item replace block {x} {G} {Z} container.0 with diamond 3")
    place(qol, a, X, Z)
    tp(qol, C, x + 2, Z)
    assert qol.con.test("state", "can-open", C, x, G, Z)["why"] in ("", "sight"), put_in
    assert breaks(qol, C, x, G, Z), "their chest, their right to take it"
    tp(qol, C, x, Z)
    wait(lambda: held(qol, C, "diamond") == 3 and held(qol, C, "chest") == 2, "and what was in it")
    qol.scene.set(x, G, Z, "chest")
    assert not breaks(qol, C, x, G, Z), "one that isn't theirs"


def test_only_your_own_drops(qol, land):
    a, b, c = land
    x = BX - 4
    tp(qol, C, x, Z)
    qol.con.run(W + f'summon item {x}.5 {G + 0.2} {Z + 0.5} {{Item:{{id:"minecraft:emerald",count:3}}}}')
    time.sleep(1.5)
    assert held(qol, C, "emerald") == 0
    tp(qol, A, x, Z)
    wait(lambda: held(qol, A, "emerald") == 3, "the owner's side takes it")


# ------------------------------------------------------------------ animals and things

@pytest.mark.parametrize("what,by", [("cow", "player_attack"), ("villager", "player_attack"), ("armor_stand", "player_attack"), ("oak_boat", "player_attack"),
                                     ("iron_golem", "arrow"), ("cow", "explosion")])
def test_nobody_hurts_what_lives_in_a_base(qol, land, what, by):
    x = BX - 4
    qol.con.run(W + f"summon {what} {x}.5 {G} {Z + 0.5} {{NoAI:1b,Tags:[\"bt\"]}}")
    sel = "@e[tag=bt,limit=1]"

    def hurt(who, ok):
        mark = qol.con.mark
        qol.con.run(W + f"damage {sel} 1 minecraft:{by} by {who}")
        time.sleep(0.3)
        lines = said(qol, mark, who)
        return ("base-not-yours" in lines) != ok
    time.sleep(2.1)                                   # the line comes at most every 2 s: not the last test's refusal
    assert hurt(C, False), "refused with a line"
    assert hurt(A, True), "its owner may"
    qol.con.run(W + f"tp {sel} {BX + 4}.5 {G} {Z + 0.5}")
    time.sleep(2)
    assert hurt(C, True), "outside anybody may"
    qol.con.run(W + "kill @e[tag=bt]")


# ------------------------------------------------------------------ machines: outside the border, into it

def tnt(qol, at):
    qol.con.run(W + f"summon tnt {at}.5 {G} {Z + 0.5} {{fuse:5}}")


def creeper(qol, at):
    qol.con.run(W + f"summon creeper {at}.5 {G} {Z + 0.5} {{Fuse:1,ignited:1b}}")


def wall(qol, at, block="dirt"):
    qol.scene.fill(at, G, Z - 1, at, G + 1, Z + 1, block)


MACHINES = {}


def machine(f):
    MACHINES[f.__name__] = f
    return f


@machine
def tnt_beside(qol, x):
    """x: the last column inside. Returns: did anything inside change."""
    wall(qol, x)
    tnt(qol, x + 2)
    time.sleep(1.5)
    return any(kind(qol, x, G + dy, Z + dz) != "dirt" for dy in (0, 1) for dz in (-1, 0, 1))


@machine
def creeper_beside(qol, x):
    wall(qol, x)
    creeper(qol, x + 2)
    time.sleep(1.5)
    return any(kind(qol, x, G + dy, Z + dz) != "dirt" for dy in (0, 1) for dz in (-1, 0, 1))


@machine
def water(qol, x):
    qol.scene.set(x + 2, G, Z, "water")
    time.sleep(2)
    return kind(qol, x, G, Z) == "water"


@machine
def lava(qol, x):
    qol.scene.set(x + 1, G, Z, "lava")
    time.sleep(3)
    return kind(qol, x, G, Z) == "lava"


@machine
def piston_push(qol, x):
    qol.scene.set(x + 1, G, Z, "gold_block")
    qol.scene.set(x + 2, G, Z, "piston[facing=west]")
    qol.scene.set(x + 3, G, Z, "redstone_block")
    time.sleep(0.8)
    return kind(qol, x, G, Z) == "gold_block"


@machine
def piston_pull(qol, x):
    qol.scene.set(x, G, Z, "gold_block")
    qol.scene.set(x + 2, G, Z, "sticky_piston[facing=west]")
    qol.scene.set(x + 3, G, Z, "redstone_block")
    time.sleep(0.8)
    qol.scene.set(x + 3, G, Z, "air")
    time.sleep(0.8)
    return kind(qol, x, G, Z) != "gold_block"


@machine
def dispenser(qol, x):
    qol.scene.set(x + 1, G, Z, "dispenser[facing=west]")
    qol.con.run(W + f"item replace block {x + 1} {G} {Z} container.0 with water_bucket")
    qol.scene.set(x + 2, G, Z, "redstone_block")
    time.sleep(1)
    return kind(qol, x, G, Z) == "water"


@machine
def falling(qol, x):
    qol.con.run(W + f'summon falling_block {x + 1}.5 {G + 5} {Z + 0.5} {{BlockState:{{Name:"minecraft:gold_block"}},Time:1,Motion:[-0.25,0.1,0.0]}}')
    time.sleep(2)
    return any(kind(qol, x - d, G, Z) != "air" for d in range(8))


@machine
def wither_skull(qol, x):
    wall(qol, x)
    qol.con.run(W + f"summon fireball {x + 3}.5 {G + 1} {Z + 0.5} {{Motion:[-0.6,0.0,0.0],acceleration_power:0.1d,ExplosionPower:2}}")
    time.sleep(2)
    return any(kind(qol, x, G + dy, Z + dz) != "dirt" for dy in (0, 1) for dz in (-1, 0, 1))


@pytest.mark.parametrize("what", list(MACHINES))
def test_nothing_comes_in_over_the_border(qol, land, what):
    for p in (A, B, C):
        qol.con.run(f"gamemode creative {p}")
    assert not MACHINES[what](qol, BX), "a base: nothing inside changed"
    qol.con.run(W + f"kill @e[type=!player,x={BX},y={G},z={Z},distance=..30,type=!item_display,type=!text_display]")
    qol.con.test("reset", "bases")
    clean(qol)
    time.sleep(0.5)
    assert MACHINES[what](qol, BX), "no base there: it does what the game does"


def test_a_strangers_hopper_cart_takes_nothing(qol, land):
    a, b, c = land
    qol.scene.fill(BX - 6, G, Z, BX + 3, G, Z, "rail[shape=east_west]")
    qol.scene.set(BX - 4, G + 1, Z, "barrel")
    qol.con.run(W + f"item replace block {BX - 4} {G + 1} {Z} container.0 with diamond 5")
    tp(qol, C, BX + 3, Z + 2)
    qol.scene.clear_inv(C)
    qol.scene.give(C, "hopper_minecart", 1)
    c.click_block(BX + 2, G, Z)
    wait(lambda: held(qol, C, "hopper_minecart") == 0, "C's cart is on the rails")
    cart = "@e[type=hopper_minecart,limit=1]"

    def enabled():
        return "1" in qol.con.run(f"data get entity {cart} Enabled", expect=r"entity data: (.*)")[1]
    assert enabled(), "outside it works"
    qol.con.run(W + f"data merge entity {cart} {{Motion:[-0.4,0.0,0.0]}}")
    wait(lambda: not enabled(), "inside it's off", 10)
    qol.con.run(W + f"tp {cart} {BX - 4}.5 {G} {Z + 0.5}")
    time.sleep(2)
    assert "diamond" in str(qol.con.container(BX - 4, G + 1, Z)) and "5" in str(qol.con.container(BX - 4, G + 1, Z))


# ------------------------------------------------------------------ land that can't be anybody's

def test_a_place_of_the_world_is_nobodys_and_isnt_given_away(qol, three):
    a, *_ = three
    qol.con.test("state", "base-place-of-the-world", "qolworld", X + 40, Z + 40, 10)
    got = place(qol, a, X, Z)
    assert "base-land" in got and base(qol, A) is None and held(qol, A, "bedrock") == 1
    assert not qol.con.test("state", "base-border", A)["bad"], "the border doesn't turn red: nobody finds it by walking around"
    tp(qol, A, X - 60, Z)
    assert place(qol, a, X - 60, Z) and base(qol, A), "further away it's fine"


def test_growing_asks_about_the_land_too(qol, three):
    a, *_ = three
    place(qol, a, X, Z)
    qol.con.test("state", "base-place-of-the-world", "qolworld", X + 60, Z, 5)
    qol.scene.give(A, "diamond", 16)
    mark = qol.con.mark
    qol.con.test("state", "base-grow", A)
    wait(lambda: "base-land" in said(qol, mark, A), "refused")
    assert base(qol, A)["radius"] == 48 and held(qol, A, "diamond") == 16, "and nothing paid"


@pytest.mark.parametrize("chests,ok", [(5, True), (6, False)])
def test_somebodys_home_without_a_bed(qol, three, chests, ok):
    a, b, c = three
    clean(qol)
    tp(qol, C, BX - 4, Z + 2)
    qol.scene.give(C, "barrel", chests)
    for i in range(chests):
        c.click_block(BX - 7 + i, G - 1, Z)
        wait(lambda i=i: kind(qol, BX - 7 + i, G, Z) == "barrel", "C's barrel")
    got = place(qol, a, X, Z)
    fine = base(qol, A) is not None
    clean(qol)                                        # (they would live there for every test after this one)
    assert fine is ok and ("base-lived" in got) is not ok, got


def test_no_signal_drop_lands_in_a_base(qol, land):
    clean(qol)
    qol.scene.fill(BX - 9, G - 1, Z - 9, BX + 9, G - 1, Z + 9, "grass_block")
    assert qol.con.test("state", "drop-dry", BX + 1, Z)["dry"] is True
    assert qol.con.test("state", "drop-dry", BX, Z)["dry"] is False, "only its owner could get to it"


# ------------------------------------------------------------------ what it costs

def test_next_to_no_cost_on_hot_events(qol, three):
    """A flow of water and a piston push, through every listener there is: with no base, with twenty in the world, and inside one."""
    a, *_ = three
    at = ("qolworld", X + 5, G, Z + 5)
    qol.con.test("state", "base-cost", *at, timeout=60)           # (warm)
    none = qol.con.test("state", "base-cost", *at, timeout=60)
    qol.con.test("state", "base-many", 20)
    wild = qol.con.test("state", "base-cost", *at, timeout=60)
    place(qol, a, X, Z)
    within = qol.con.test("state", "base-cost", *at, timeout=60)
    print(f"COST ns per event: no base {none}, 20 bases elsewhere {wild}, inside one {within}")
    for k in none:
        assert wild[k] - none[k] < 2000 and within[k] - none[k] < 3000, (k, none, wild, within)


# ------------------------------------------------------------------ the real world's places (last: it makes two worlds)

@pytest.fixture(scope="module")
def probes(qol):
    yield
    qol.con.test("state", "base-probe", "off")


@pytest.mark.parametrize("dim,what,radius,no", [
    ("NORMAL", "stronghold", 48, "base-land"), ("NORMAL", "monument", 48, "base-land"), ("NORMAL", "trial_chambers", 48, "base-land"),
    ("NORMAL", "ancient_city", 48, "base-land"), ("NETHER", "fortress", 48, "base-land"), ("NETHER", "bastion_remnant", 48, "base-land"),
    ("NORMAL", "village_plains", 96, "")])
def test_the_real_places_of_a_real_world(qol, three, probes, dim, what, radius, no):
    """Worlds of their own, generated with structures (the test worlds have none): the game's own places are recognised."""
    mark = qol.con.mark
    at = qol.con.test("state", "base-probe", dim, what, radius, timeout=120)
    assert at["found"], at
    e = wait(lambda: [e for e in qol.con.logs("SMPBASE", mark) if e["event"] == "looked"], "looked at", 180)[0]
    print(f"LAND {what} {at} {e}")
    assert e["why"] == no, e
