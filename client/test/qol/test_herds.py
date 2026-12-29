"""Animal stacking (docs/DECISIONS.md § Animals that stand together), on a real server: every action with the animals, their
drops and their XP counted before and after. No animal may appear, vanish or change. The player is a raw protocol client.

`herd-count` counts every animal in a square (stacked ones too) and lists every uuid; `herd-look` runs the 5 s look at once.
Crashes, restarts and a server without the plugin: test_herds_crash.py. Pictures: test_herds_client.py.
"""
import time

import pytest

from qol_fixtures import GROUND, WORLD

from .test_friends import Net, wait

X, Z = 4808, 2408                       # the middle of a chunk; the pen stays inside it
ME = "herder"
COW = "cow/temperate"


def count(qol, x=X, z=Z, r=7.5):
    return qol.con.test("state", "herd-count", WORLD, x, z, r)


def herds(qol, x=X, z=Z, r=7.5):
    return [h for h in qol.con.test("state", "herds")["herds"] if abs(h["at"][0] - x) <= r and abs(h["at"][2] - z) <= r]


def clean(qol, x=X, z=Z, r=12):
    box = f"x={x - r},y=-64,z={z - r},dx={2 * r},dy=60,dz={2 * r}"
    for _ in range(3):                  # (what dies drops something)
        qol.con.run(f"kill @e[type=!player,{box}]")
        time.sleep(0.15)
    time.sleep(1.2)                     # (a dead cow stays for a second)
    qol.con.run(f"kill @e[type=!player,{box}]")


def pen(qol, x=X, z=Z, half=2, block="oak_fence"):
    """A fenced square, (2 * half - 1) spots wide."""
    qol.scene.clear_area(x, z, r=9)
    clean(qol, x, z)
    y = GROUND
    qol.con.run(f"fill {x - half} {y} {z - half} {x + half} {y} {z + half} {block} hollow")
    qol.con.run(f"fill {x - half + 1} {y} {z - half + 1} {x + half - 1} {y} {z + half - 1} air")
    time.sleep(0.2)


def summon(qol, kind="cow", n=1, nbt="", x=X, z=Z, y=GROUND):
    for _ in range(n):
        qol.con.run(f"summon {kind} {x + 0.5} {y} {z + 0.5} {{{nbt}}}")
    time.sleep(0.3)


SPECIES = {"cow": 'variant:"minecraft:temperate"', "pig": 'variant:"minecraft:temperate"', "chicken": 'variant:"minecraft:temperate"', "sheep": "Color:0b"}


def flock(qol, kind="cow", n=12, extra="", **kw):
    summon(qol, kind, n, SPECIES[kind] + extra, **kw)


def calm(qol):
    """A minute later: one look sees them in the pen, the next one a minute on puts them together."""
    qol.con.test("state", "herd-look")
    qol.con.clock(61)
    qol.con.test("state", "herd-look")


def stack(qol, kind="cow", n=12, extra="", **kw):
    flock(qol, kind, n, extra, **kw)
    before = count(qol)
    assert before["total"] == n, before
    calm(qol)
    after = count(qol)
    assert after["entities"] == 1 and after["total"] == n and sorted(after["ids"]) == sorted(before["ids"]), after
    return herds(qol)[0]


@pytest.fixture(scope="module")
def me(qol):
    qol.park_all()
    n = Net(qol, ME)
    yield n
    n.c.close()
    time.sleep(1)


@pytest.fixture
def farm(qol, me):
    qol.con.run(f"gamemode survival {ME}")
    qol.con.run(f"attribute {ME} entity_interaction_range base set 8")      # (they walk about: everyone in the pen is in reach)
    qol.con.run(f"effect clear {ME}")
    qol.con.run(f"effect give {ME} resistance 1000 4 true")
    qol.scene.clear_inv(ME)
    qol.con.run(f"xp set {ME} 0 levels")
    qol.con.run(f"xp set {ME} 0 points")
    qol.con.run(f"execute in minecraft:overworld run tp {ME} {X + 0.5} {GROUND} {Z - 2.5} 0 30")
    pen(qol)
    time.sleep(0.5)
    me.c.move(X + 0.5, GROUND, Z - 2.5, 0.0, 30.0, ground=True)                    # (or it is kicked for floating after a while)
    yield me
    clean(qol)


def eid(qol, uuid):
    return count(qol)["eids"][uuid]


def hold(qol, item, n=1):
    qol.con.run(f"item replace entity {ME} hotbar.0 with {item} {n}")
    time.sleep(0.15)


def front(qol):
    return herds(qol)[0]["front"]


# ---------------------------------------------------------------- who stands together
def test_twelve_cows_become_one_with_a_tag(qol, farm):
    h = stack(qol)
    assert (h["size"], h["kind"], h["tag"], h["riding"]) == (12, COW, "×12", True), h


@pytest.mark.parametrize("kind", ["pig", "chicken", "sheep"])
def test_the_other_kinds_too(qol, farm, kind):
    assert stack(qol, kind, 7)["tag"] == "×7"


def test_four_stay_apart_the_fifth_makes_a_herd(qol, farm):
    flock(qol, n=4)
    calm(qol)
    assert count(qol)["entities"] == 4
    flock(qol, n=1)
    calm(qol)
    assert (count(qol)["entities"], count(qol)["total"]) == (1, 5)
    flock(qol, n=1)
    qol.con.test("state", "herd-look")
    assert count(qol)["entities"] == 2, "a new one is left alone for a minute"
    calm(qol)
    assert (count(qol)["entities"], count(qol)["total"]) == (1, 6)


def test_not_in_the_open_and_not_with_the_gate_open(qol, farm):
    qol.con.run(f"setblock {X + 2} {GROUND} {Z} oak_fence_gate[facing=east,open=true]")
    flock(qol, n=8, extra=",NoGravity:0b")
    calm(qol)
    assert count(qol)["entities"] == 8
    qol.con.run(f"setblock {X + 2} {GROUND} {Z} oak_fence_gate[facing=east,open=false]")
    calm(qol)
    c = count(qol)
    assert c["total"] == 8 and c["entities"] < 8, c


SPECIAL = {"named": ',CustomName:"Berta"', "calf": ",Age:-24000", "resting": ",Age:3000", "in love": ",InLove:600",
           "tagged": ',Tags:["mine"]', "still": ",NoAI:1b", "somebody's data": ',BukkitValues:{"smp:lucky-sheep":1b}',
           "glowing": ",Glowing:1b", "invulnerable": ",Invulnerable:1b"}


@pytest.mark.parametrize("what", SPECIAL)
def test_special_ones_stay_themselves(qol, farm, what):
    flock(qol, n=6)
    flock(qol, n=2, extra=SPECIAL[what])
    calm(qol)
    c = count(qol)
    assert (c["total"], c["entities"]) == (8, 3), (what, c)


def test_a_saddled_pig_and_one_in_a_boat_stay_out(qol, farm):
    flock(qol, "pig", 6)
    flock(qol, "pig", 1, extra=',equipment:{saddle:{id:"minecraft:saddle"}}')
    qol.con.run(f"summon oak_boat {X + 1.5} {GROUND} {Z + 1.5} {{Passengers:[{{id:pig,{SPECIES['pig']}}}]}}")
    time.sleep(0.3)
    calm(qol)
    c = count(qol)
    assert c["total"] == 8 and c["kinds"] == {"pig/temperate": 8}, c
    # the boat may take a second pig on board (vanilla), the saddled one stands alone
    boat = c["entities"] - 2
    assert boat in (1, 2) and [h["size"] for h in herds(qol)] == [7 - boat], c


def test_colours_wool_and_variants_never_mix(qol, farm):
    for extra in (",Color:0b", ",Color:14b", ",Color:0b,Sheared:1b"):
        summon(qol, "sheep", 5, extra[1:])
    summon(qol, "cow", 5, 'variant:"minecraft:warm"')
    summon(qol, "cow", 5, 'variant:"minecraft:cold"')
    calm(qol)
    c = count(qol)
    assert c["entities"] == 5 and c["kinds"] == {"cow/cold": 5, "cow/warm": 5, "sheep/RED": 5, "sheep/WHITE": 5, "sheep/WHITE/shorn": 5}, c


def test_forty_make_two_stacks(qol, farm):
    for x in (X - 1, X + 1):                                # (over 24 pressed together and vanilla's cramming hurts some: not calm)
        for z in (Z - 1, Z + 1):
            flock(qol, n=10, x=x, z=z)
    calm(qol)
    c = count(qol)
    assert c["total"] == 40 and sorted(h["size"] for h in herds(qol)) == [16, 24], c


# ---------------------------------------------------------------- one at a time
def test_killing_one_by_one(qol, farm):
    stack(qol)
    hold(qol, "netherite_sword[enchantments={sharpness:5}]")
    for left in range(11, -1, -1):
        farm.c.attack(eid(qol, front(qol) if herds(qol) else next(iter(count(qol)["eids"]))))
        wait(lambda: count(qol)["total"] == left, f"one dies, {left} stay", 3)
        c = count(qol)
        assert c["entities"] == (1 if left else 0), c
        if left > 1:
            assert herds(qol)[0]["tag"] == f"×{left}"
        time.sleep(0.35)
    time.sleep(1.5)
    items = count(qol)["items"]
    for k, v in inv(qol).items():
        items[k] = items.get(k, 0) + v
    assert 12 <= items.get("beef", 0) <= 36 and items.get("leather", 0) <= 24, items
    assert 12 <= xp(qol) + count(qol)["xp"] <= 36


def inv(qol):
    out = {}
    for s in qol.con.inv(ME)["slots"].values() if isinstance(qol.con.inv(ME)["slots"], dict) else qol.con.inv(ME)["slots"]:
        k = s["type"].lower().removeprefix("minecraft:")
        out[k] = out.get(k, 0) + s["amount"]
    return out


def xp(qol):
    p = qol.con.player(ME)
    level = p.get("level", 0)
    return level * level + 6 * level + round(p.get("exp", 0) * (2 * level + 7)) if level <= 16 else 999


def test_a_hit_that_doesnt_kill_stays_with_the_one_that_was_hit(qol, farm):
    stack(qol)
    hold(qol, "wooden_sword")
    farm.c.attack(eid(qol, front(qol)))
    time.sleep(0.6)
    c = count(qol)
    assert (c["total"], c["hurt"]) == (12, 1), c


@pytest.fixture
def bare_floor(qol, farm):
    """No grass: a shorn sheep eats it now and then and is woolly again (vanilla)."""
    box = f"{X - 1} {GROUND - 1} {Z - 1} {X + 1} {GROUND - 1} {Z + 1}"
    qol.con.run(f"fill {box} stone")
    yield
    qol.con.run(f"fill {box} grass_block")


def test_shearing(qol, farm, bare_floor):
    stack(qol, "sheep")
    hold(qol, "shears")
    for done in range(1, 13):
        woolly = [h for h in herds(qol) if h["kind"] == "sheep/WHITE"]
        target = woolly[0]["front"] if woolly else woolly_one(qol)
        farm.c.interact(eid(qol, target))
        wait(lambda: count(qol)["kinds"].get("sheep/WHITE/shorn") == done, f"{done} shorn", 3)
        c = count(qol)
        assert c["total"] == 12 and c["kinds"].get("sheep/WHITE", 0) == 12 - done, c
    wool = count(qol)["items"].get("white_wool", 0) + inv(qol).get("white_wool", 0)
    assert 12 <= wool <= 36
    calm(qol)
    c = count(qol)
    assert (c["entities"], c["kinds"]) == (1, {"sheep/WHITE/shorn": 12}), "the shorn ones stand together again"


def woolly_one(qol):
    time.sleep(2)                                          # (a front somebody stepped out of gets its new uuid within a second)
    for u in count(qol)["eids"]:
        if "Sheared: 0b" in qol.con.run(f"data get entity {u} Sheared", expect=r"(?:following entity data: |has the following.*: )(.*)$").group(0).replace("data: ", "data: Sheared: "):
            return u
    raise AssertionError("no woolly sheep left")


def test_dyeing_one(qol, farm):
    stack(qol, "sheep")
    hold(qol, "red_dye", 3)
    farm.c.interact(eid(qol, front(qol)))
    wait(lambda: count(qol)["kinds"] == {"sheep/WHITE": 11, "sheep/RED": 1}, "one red, eleven white", 3)
    assert herds(qol)[0]["tag"] == "×11" and inv(qol).get("red_dye") == 2


def test_naming_one(qol, farm):
    stack(qol)
    hold(qol, 'name_tag[custom_name="Berta"]')
    farm.c.interact(eid(qol, front(qol)))
    wait(lambda: count(qol)["entities"] == 2, "Berta steps out", 3)
    calm(qol)
    c = count(qol)
    assert (c["entities"], c["total"], herds(qol)[0]["size"]) == (2, 12, 11), c
    qol.con.run(f"execute as @e[type=cow,name=Berta,x={X},y={GROUND},z={Z},distance=..8] run say here", expect=r"\[Berta\] here")


def test_leading_one(qol, farm):
    h = stack(qol)
    hold(qol, "lead")
    farm.c.interact(eid(qol, h["front"]))
    wait(lambda: count(qol)["entities"] == 2, "one on the lead", 3)
    calm(qol)
    assert (count(qol)["total"], herds(qol)[0]["size"]) == (12, 11)
    assert h["self"] not in herds(qol)[0]["rest"] and h["self"] != herds(qol)[0]["self"], "the one on the lead is the one clicked"


def test_milking_changes_nothing(qol, farm):
    stack(qol)
    hold(qol, "bucket")
    farm.c.interact(eid(qol, front(qol)))
    wait(lambda: inv(qol).get("milk_bucket") == 1, "milk", 3)
    c = count(qol)
    assert (c["total"], c["entities"]) == (12, 1), c


def test_a_saddle_on_one_pig(qol, farm):
    stack(qol, "pig")
    hold(qol, "saddle")
    farm.c.interact(eid(qol, front(qol)))
    wait(lambda: count(qol)["entities"] == 2, "the saddled one steps out", 3)
    assert (count(qol)["total"], herds(qol)[0]["size"]) == (12, 11)


def test_breeding_two_from_one_stack(qol, farm):
    stack(qol)
    hold(qol, "wheat", 5)
    farm.c.interact(eid(qol, front(qol)))
    wait(lambda: count(qol)["entities"] == 2, "one in love", 3)
    farm.c.interact(eid(qol, front(qol)))
    wait(lambda: count(qol)["kinds"].get(COW + "/baby") == 1, "a calf", 15)
    c = count(qol)
    assert c["kinds"] == {COW: 12, COW + "/baby": 1} and c["resting"] == 2, c
    assert inv(qol).get("wheat") == 3 and herds(qol)[0]["size"] == 10
    wait(lambda: count(qol)["xp"] == 0 and xp(qol), "the orb is picked up (never count it on the ground and in the bar)", 10)
    assert 1 <= xp(qol) <= 7, "one calf's worth"
    calm(qol)
    c = count(qol)
    assert (c["entities"], c["total"], c["resting"]) == (4, 13, 2), "parents and calf stay out until they are ready again"


def test_love_nobody_answers_ends_with_twelve(qol, farm):
    stack(qol)
    hold(qol, "wheat")
    farm.c.interact(eid(qol, front(qol)))
    wait(lambda: count(qol)["entities"] == 2, "one in love", 3)
    qol.con.run("tick sprint 700")
    time.sleep(3)
    calm(qol)
    c = count(qol)
    assert (c["entities"], c["total"], c["resting"]) == (1, 12, 0), c


def test_a_dispenser_shears_one(qol, farm):
    pen(qol, half=1)
    stack(qol, "sheep", 6)
    qol.con.run(f'setblock {X} {GROUND} {Z - 1} dispenser[facing=south]{{Items:[{{Slot:0b,id:"minecraft:shears",count:1}}]}}')
    qol.con.run(f"setblock {X} {GROUND} {Z - 2} redstone_block")
    wait(lambda: count(qol)["kinds"] == {"sheep/WHITE": 5, "sheep/WHITE/shorn": 1}, "one shorn", 5)
    assert 1 <= count(qol)["items"]["white_wool"] <= 3


def test_the_chunk_cap_counts_the_whole_stack(qol, farm):
    for x in (X - 1, X, X + 1):                            # (over 24 pressed together: see above)
        flock(qol, n=10, x=x)
    calm(qol)
    flock(qol, n=2, extra=",InLove:600")
    time.sleep(6)
    c = count(qol)
    assert c["total"] == 32 and COW + "/baby" not in c["kinds"], c
    clean(qol)
    for x in (X - 1, X + 1):
        for z in (Z - 1, Z + 1):
            flock(qol, n=7, x=x, z=z)
    calm(qol)
    assert count(qol)["entities"] == 2
    flock(qol, n=2, extra=",InLove:600")
    wait(lambda: count(qol)["kinds"].get(COW + "/baby") == 1, "room for one more", 15)


# ---------------------------------------------------------------- what meets everybody
HURT = {"lava": 4, "fall": 5, "drown": 2, "in_wall": 1, "freeze": 1}


@pytest.mark.parametrize("kind", HURT)
def test_damage_that_meets_everyone(qol, farm, kind):
    h = stack(qol)
    qol.con.test("state", "herd-hurt", h["front"], kind, HURT[kind])
    c = count(qol)
    assert (c["total"], c["entities"], c["hurt"]) == (12, 12, 12), (kind, c)
    assert sorted(c["ids"]) == sorted([h["self"], *h["rest"]])


@pytest.mark.parametrize("kind", ["mob_attack", "arrow", "magic", "cramming"])
def test_damage_that_meets_one(qol, farm, kind):
    h = stack(qol)
    qol.con.test("state", "herd-hurt", h["front"], kind, 3)
    c = count(qol)
    assert (c["total"], c["entities"], c["hurt"]) == (12, 1, 1), (kind, c)


def test_a_real_fall(qol, farm):
    h = stack(qol)
    qol.con.run(f"tp {h['front']} {X + 0.5} {GROUND + 8} {Z + 0.5}")
    wait(lambda: count(qol)["hurt"] == 12, "everybody fell 8 blocks", 5)
    assert count(qol)["total"] == 12
    calm(qol)
    c = count(qol)
    assert (c["total"], c["entities"]) == (12, 1) and sorted(c["ids"]) == sorted([h["self"], *h["rest"]]), c


def test_real_lava_cooks_everyone(qol, farm):
    pen(qol, half=1)
    stack(qol)
    qol.con.run(f"setblock {X} {GROUND} {Z} lava")
    wait(lambda: count(qol)["total"] == 0, "all twelve burn", 25)
    # (the lava burns the drops too: count what dies on fire outside it instead)
    qol.con.run(f"setblock {X} {GROUND} {Z} air")
    clean(qol)
    stack(qol)
    qol.con.run(f"setblock {X} {GROUND} {Z} lava")
    wait(lambda: count(qol)["hurt"] + 12 - count(qol)["total"] >= 12, "all on fire", 5)
    qol.con.run(f"setblock {X} {GROUND} {Z} air")
    wait(lambda: count(qol)["total"] == 0, "they burn on", 25)
    items = count(qol)["items"]
    assert items.get("cooked_beef", 0) + items.get("beef", 0) >= 12 and items.get("cooked_beef", 0) >= 10, items


def test_real_tnt(qol, farm):
    pen(qol, half=2, block="obsidian")
    qol.con.run(f"fill {X - 2} {GROUND + 1} {Z - 2} {X + 2} {GROUND + 1} {Z + 2} obsidian hollow")
    qol.con.run(f"fill {X - 1} {GROUND + 1} {Z - 1} {X + 1} {GROUND + 1} {Z + 1} air")
    stack(qol)
    qol.con.run(f"summon tnt {X + 0.5} {GROUND} {Z + 0.5} {{fuse:1}}")
    wait(lambda: count(qol)["total"] == 0, "twelve cows at the blast's centre die", 5)
    time.sleep(1)
    assert 12 <= count(qol)["items"].get("beef", 0) <= 36, count(qol)["items"]


def test_slash_kill_kills_them_all(qol, farm):
    h = stack(qol)
    qol.con.run(f"kill {h['front']}")
    wait(lambda: count(qol)["total"] == 0, "all twelve", 3)
    assert 12 <= count(qol)["items"].get("beef", 0) <= 36


def test_lightning_strikes_all(qol, farm):
    """(Cows with 100 hearts: a bolt flashes up to three times and sets the ground on fire, 5 hearts don't last.)"""
    stack(qol, extra=',Health:200f,attributes:[{id:"minecraft:max_health",base:200}]')
    qol.con.run(f"summon lightning_bolt {X + 0.5} {GROUND} {Z + 0.5}")
    time.sleep(0.7)
    c = count(qol)
    assert (c["total"], c["entities"], c["hurt"]) == (12, 12, 12), c


def test_fire_aspect_burns_one(qol, farm):
    stack(qol)
    hold(qol, "stick[enchantments={fire_aspect:3}]")
    farm.c.attack(eid(qol, front(qol)))
    wait(lambda: count(qol)["total"] < 12, "it burns to death", 15)
    qol.con.run(f"execute in minecraft:overworld run tp {ME} {X + 0.5} {GROUND} {Z - 4.5}")
    time.sleep(6)
    assert (count(qol)["total"], count(qol)["entities"]) == (11, 1)


def test_sweeping_edge_reaches_the_others(qol, farm):
    stack(qol)
    hold(qol, "wooden_sword[enchantments={sweeping_edge:3}]")
    time.sleep(1.5)
    f = front(qol)
    qol.con.run(f"tp {f} {X + 0.5} {GROUND} {Z + 0.2}")      # (vanilla sweeps no further than 3 blocks from the player)
    farm.c.attack(eid(qol, f))
    time.sleep(0.6)
    c = count(qol)
    assert c["total"] == 12 and c["entities"] == 12, c
    assert c["hurt"] > 1, "vanilla sweeps over whoever stands next to the target"


def test_a_splash_potion_meets_everyone(qol, farm):
    stack(qol, "cow", 8)
    qol.con.run(f'summon splash_potion {X + 0.5} {GROUND + 3} {Z + 0.5} {{Item:{{id:"minecraft:splash_potion",count:1,components:{{"minecraft:potion_contents":{{potion:"minecraft:harming"}}}}}}}}')
    wait(lambda: count(qol)["hurt"] == 8 or count(qol)["total"] == 0, "all eight", 4)


# ---------------------------------------------------------------- moving about
def test_a_piston_and_water_move_the_whole_stack(qol, farm):
    pen(qol, half=1)
    qol.con.run(f"setblock {X + 1} {GROUND} {Z} air")
    qol.con.run(f"fill {X + 2} {GROUND} {Z - 1} {X + 5} {GROUND} {Z + 1} oak_fence")
    qol.con.run(f"fill {X + 2} {GROUND} {Z} {X + 4} {GROUND} {Z} air")
    # a second row on top: a cow hops onto the piston (one block high, a fence is one and a half) and over the fence from
    # there, alone or stacked (one in five within these 8 seconds)
    qol.con.run(f"fill {X - 1} {GROUND + 1} {Z - 1} {X + 5} {GROUND + 1} {Z + 1} oak_fence")
    qol.con.run(f"fill {X} {GROUND + 1} {Z} {X + 4} {GROUND + 1} {Z} air")
    h = stack(qol)
    qol.con.run(f"setblock {X - 1} {GROUND} {Z} piston[facing=east]")
    qol.con.run(f"setblock {X - 2} {GROUND} {Z} redstone_block")
    time.sleep(1.5)
    c = count(qol)
    assert c["total"] == 12 and sorted(c["ids"]) == sorted([h["self"], *h["rest"]]), c
    qol.con.run(f"setblock {X - 2} {GROUND} {Z} air")
    time.sleep(0.5)
    qol.con.run(f"setblock {X} {GROUND} {Z} water")
    time.sleep(6)
    c = count(qol)
    assert c["total"] == 12 and sorted(c["ids"]) == sorted([h["self"], *h["rest"]]), c


def test_a_boat_takes_two(qol, farm):
    stack(qol)
    qol.con.run(f"tp {front(qol)} {X + 0.5} {GROUND} {Z + 0.5}")   # (a boat takes who touches it; one in the corner doesn't)
    qol.con.run(f"summon oak_boat {X + 0.5} {GROUND} {Z + 0.5}")
    time.sleep(3)
    c = count(qol)
    assert c["total"] == 12 and c["entities"] == 3 and herds(qol)[0]["size"] == 10, c


def test_through_a_nether_portal_and_back(qol, farm):
    h = stack(qol)
    ids = sorted([h["self"], *h["rest"]])
    qol.con.run(f"execute in minecraft:the_nether run forceload add {X} {Z}")
    qol.con.run(f"execute in minecraft:the_nether run fill {X - 3} 99 {Z - 3} {X + 3} 99 {Z + 3} stone")
    qol.con.run(f"execute in minecraft:the_nether run fill {X - 3} 100 {Z - 3} {X + 3} 103 {Z + 3} air")
    time.sleep(1)
    qol.con.run(f"execute in minecraft:the_nether run tp {h['front']} {X + 0.5} 100 {Z + 0.5}")
    time.sleep(1)
    there = qol.con.test("state", "herd-count", f"{WORLD}_nether", X, Z, 7)
    assert there["total"] == 12 and sorted(there["ids"]) == ids and count(qol)["total"] == 0, there
    qol.con.run(f"execute in minecraft:overworld run tp {h['front']} {X + 0.5} {GROUND} {Z + 0.5}")
    time.sleep(1)
    c = count(qol)
    assert c["total"] == 12 and sorted(c["ids"]) == ids, c
    wait(lambda: herds(qol)[0]["riding"] and herds(qol)[0]["tag"] == "×12", "its tag again", 4)


def test_a_killing_farm_over_hoppers(qol, farm):
    """Twelve chickens onto a magma floor over a hopper: every feather and chicken ends in the chest."""
    pen(qol, half=1)
    stack(qol, "chicken", 12)
    qol.con.run(f"setblock {X} {GROUND - 3} {Z} chest")
    qol.con.run(f"setblock {X} {GROUND - 2} {Z} hopper[facing=down]")
    qol.con.run(f"setblock {X} {GROUND - 1} {Z} magma_block")
    qol.con.run(f"fill {X - 1} {GROUND - 1} {Z - 1} {X + 1} {GROUND - 1} {Z + 1} magma_block")
    wait(lambda: count(qol)["total"] == 0, "the floor kills them", 20)
    dropped = count(qol)["items"]
    qol.con.run(f"setblock {X} {GROUND - 1} {Z} air")
    time.sleep(12)
    got = {}
    for y in (GROUND - 2, GROUND - 3):
        slots = qol.con.container(X, y, Z)["slots"]
        for s in slots.values() if isinstance(slots, dict) else slots:
            k = s["type"].lower().removeprefix("minecraft:")
            got[k] = got.get(k, 0) + s["amount"]
    for k, v in count(qol)["items"].items():             # (what lies beside the hole)
        got[k] = got.get(k, 0) + v
    meat = got.get("chicken", 0) + got.get("cooked_chicken", 0)
    assert meat == 12 and got.get("feather", 0) <= 24, (got, dropped)


def test_led_out_it_comes_apart_again(qol, farm):
    h = stack(qol, "cow", 12)
    qol.con.run(f"setblock {X + 2} {GROUND} {Z} air")
    calm(qol)
    for _ in range(3):
        qol.con.test("state", "herd-look")
    c = count(qol, r=12)
    assert (c["total"], c["entities"]) == (12, 12) and sorted(c["ids"]) == sorted([h["self"], *h["rest"]]), c


# ---------------------------------------------------------------- eggs and wool
def sprint(qol, ticks):
    qol.con.run(f"tick sprint {ticks}", expect=r"[Ss]print completed", timeout=120)


def test_eggs_at_vanillas_rate(qol, farm):
    qol.con.run(f"gamemode spectator {ME}")              # (nobody picks the eggs up)
    pen(qol, half=2)
    two_stacks_of_chickens(qol)
    eggs = 0
    for _ in range(6):
        sprint(qol, 5000)
        eggs += count(qol)["items"].get("egg", 0)
        qol.con.run(f"kill @e[type=item,x={X},y={GROUND},z={Z},distance=..9]")
        time.sleep(0.2)
    c = count(qol)
    assert c["total"] == 30, c
    # Vanilla's own timers (first egg and every next one after 6000-11999 ticks), 20 000 simulated runs: 86.3 eggs, sd 2.4.
    assert 74 <= eggs <= 98, eggs                         # 5 sd


def test_wool_grows_back_one_by_one(qol, farm):
    h = stack(qol, "sheep", 12, extra=",Sheared:1b")
    woolly = []
    for _ in range(6):
        sprint(qol, 400)
        c = count(qol)
        assert c["total"] == 12 and sorted(c["ids"]) == sorted([h["self"], *h["rest"]]), c
        woolly.append(c["kinds"].get("sheep/WHITE", 0))
        qol.con.run(f"fill {X - 1} {GROUND - 1} {Z - 1} {X + 1} {GROUND - 1} {Z + 1} grass_block")
    assert woolly == sorted(woolly) and woolly[-1] >= 6, f"1 in 1000 a tick each: ~11 of 12 after 2400, got {woolly}"


# ---------------------------------------------------------------- the switch, the hint, the panel
def test_off_brings_them_back(qol, farm):
    h = stack(qol, "cow", 24)
    with qol.override({"animal-stacking.enabled": False}):
        for _ in range(8):
            qol.con.test("state", "herd-look")
        c = count(qol)
        assert (c["total"], c["entities"], c["hurt"]) == (24, 24, 0) and sorted(c["ids"]) == sorted([h["self"], *h["rest"]]), c
        calm(qol)
        assert count(qol)["entities"] == 24
    calm(qol)
    assert count(qol)["entities"] < 24


def two_stacks_of_chickens(qol):
    flock(qol, "chicken", 15)
    calm(qol)
    flock(qol, "chicken", 15)
    calm(qol)
    c = count(qol)
    assert (c["total"], c["entities"], c["hurt"]) == (30, 2, 0), c
    return c["ids"]


def test_off_in_a_tiny_pen_crushes_nobody(qol, farm):
    pen(qol, half=1)
    ids = sorted(two_stacks_of_chickens(qol))
    with qol.override({"animal-stacking.enabled": False}):
        for _ in range(8):
            qol.con.test("state", "herd-look")
            time.sleep(0.4)
        time.sleep(4)
        c = count(qol)
        assert (c["total"], c["hurt"]) == (30, 0) and sorted(c["ids"]) == ids and c["entities"] < 24, c
        qol.con.run(f"fill {X + 1} {GROUND} {Z} {X + 6} {GROUND} {Z} air")      # room: the rest comes out
        for _ in range(8):
            qol.con.test("state", "herd-look")
            time.sleep(1)
        c = count(qol, r=30)                             # (they walk off)
        assert (c["total"], c["entities"]) == (30, 30) and sorted(c["ids"]) == ids, c


def test_the_hint_comes_once(qol, farm):
    qol.con.test("hints", ME)
    mark = qol.con.mark
    stack(qol)
    wait(lambda: [m for m in qol.con.logs("SMPMSG", mark) if m["key"] == "hint-herds" and m["to"] == ME], "the hint", 8)
    qol.scene.clear_inv(ME)
    farm.c.interact(eid(qol, front(qol)))
    time.sleep(1)
    assert len([m for m in qol.con.logs("SMPMSG", mark) if m["key"] == "hint-herds"]) == 1


def test_the_server_lets_seventy_monsters_near_a_player(qol, farm):
    """DECISIONS § Monsters per player: 70, as Paper counts it for somebody who is there (with nobody online it says 0/0)."""
    m = qol.con.run(f"paper playermobcaps {ME}", expect=r"monster: (\d+)/(\d+)")
    assert int(m.group(2)) == 70, m.group(0)
