"""What meets a base from other features (docs/BASE-PROTECTION.md § 1): guns, grenades, cars, animals that stand together, lucky
blocks and the one-time hints. An outsider does no harm with any of them, raid or not; its owner's side can do everything (or the
test proves nothing). Raw protocol clients (test_bases.py).
"""
import struct
import time

import pytest

from qol_fixtures import GROUND, WORLD, Box

from .test_bases import (A, B, C, X, Z, aim, held, nets, place, raid, said, three, tp)   # noqa: F401
from .test_bases_hard import awake
from .test_friends import wait
from .test_herds import SPECIES, calm, clean, count, herds, pen, summon

G = GROUND
PX, PZ = X - 14, Z - 14                               # where the animals stand
BIG = ',attributes:[{id:"minecraft:max_health",base:1000d}],Health:1000f'
HOWS = ["melee", "sweep", "mace", "arrow", "trident", "wind", "wind-feet", "firework", "splash", "cloud", "tnt", "crystal", "crystal-arrow",
        "lightning", "wolf", "arrow-wolf", "rocket", "mace-beside", "ram"]


def home(qol, three, war):
    a, b, c = three
    place(qol, a, X, Z)
    qol.scene.clear_inv(A)
    for i, who in enumerate((A, B, C)):
        tp(qol, who, X + 3 + i, Z + 3)
    if war:
        raid(qol, c)


@pytest.fixture
def garage(qol):
    yield
    qol.con.test("reset", "garage")


def spawn_car(qol, who, x, z):
    return qol.con.test("state", "garage-spawn", who, "cagouille", x, G, z)["id"]


def the_car(qol, cid):
    return next(c for c in qol.con.test("state", "garage")["cars"] if c["id"] == cid)


@pytest.mark.parametrize("war", [False, True], ids=["peace", "raid"])
def test_an_outsider_does_nothing_to_an_animal(qol, three, garage, war):
    pen(qol, PX, PZ)
    qol.scene.fill(PX - 7, G - 1, PZ - 7, PX + 7, G - 1, PZ + 7, "obsidian")      # (a friend's TNT may dig in here, also under their feet)
    car = spawn_car(qol, A, X + 12, Z + 12)
    home(qol, three, war)
    summon(qol, "cow", 1, SPECIES["cow"] + BIG, x=PX, z=PZ)
    cow = count(qol, PX, PZ)["ids"][0]

    def took(how, by):
        for who in (A, B, C):
            qol.con.run(f"effect give {who} resistance 30 4 true")
            qol.con.food(who, 20)
        # (a friend's lightning leaves fire that outlasts the next few hits: a cow in it burns, whoever hits it)
        qol.con.run(f"execute in minecraft:overworld run fill {PX - 9} {G} {PZ - 9} {PX + 9} {G + 3} {PZ + 9} air replace fire")
        qol.con.run(f"execute in minecraft:overworld run tp {cow} {PX + 0.5} {G} {PZ + 0.5}")
        tp(qol, by, PX + 3, PZ)
        for n in three:                                # (their own blasts throw them about; a client that never lands is kicked)
            p = qol.con.player(n.name)
            n.c.move(p["x"], p["y"], p["z"], 0.0, 0.0, ground=True)
        qol.con.test("state", "friend-took", cow)
        qol.con.test("state", "friend-hit", how, by, cow, *((car,) if how == "ram" else ()))
        time.sleep(3 if "wolf" in how else 1.2)
        return {k: v for k, v in qol.con.test("state", "friend-took", cow).items() if v}
    ours = {h: sorted(took(h, B)) for h in HOWS}
    assert {h: t for h, t in ours.items() if not t} == {}, "a friend's works"
    assert "targeted" in ours["arrow-wolf"], ours
    theirs = {h: took(h, C) for h in HOWS}
    assert {h: t for h, t in theirs.items() if t} == {}
    assert count(qol, PX, PZ)["ids"] == [cow]
    clean(qol, PX, PZ, r=6)
    qol.scene.fill(PX - 7, G - 1, PZ - 7, PX + 7, G - 1, PZ + 7, "grass_block")


@pytest.mark.parametrize("war", [False, True], ids=["peace", "raid"])
def test_wolves_in_a_base(qol, three, garage, war):
    """An outsider's wolf that was after an animal before it came onto the land gives up there. For everybody else nothing changes: the
    owner's and a friend's wolves go for their animals and defend them, and an outsider's wolf still defends its owner."""
    pen(qol, PX, PZ)
    home(qol, three, war)
    after = lambda wolf: qol.con.test("state", "pet-target", wolf)["target"]

    def wolf(by, to, *go):
        w = qol.con.test("state", "pet-wolf", by, to, *go)["id"]
        time.sleep(0.6)
        return w
    away = lambda who, x, z: qol.con.run(f"execute in minecraft:overworld run tp {who} {x + 0.5} {G} {z + 0.5}")
    ox, oz = X + 58, Z                                     # ten blocks outside the border
    try:
        qol.con.run(f"execute in minecraft:overworld run forceload add {ox - 16} {oz - 16} {ox + 16} {oz + 16}")
        time.sleep(1)
        summon(qol, "cow", 1, SPECIES["cow"] + BIG, x=ox, z=oz)
        cow = count(qol, ox, oz)["ids"][0]
        tp(qol, C, ox + 3, oz)
        w = wolf(C, cow, "go")
        assert after(w) == cow, "outside they may"
        away(cow, PX, PZ)
        away(w, PX + 1, PZ)
        tp(qol, C, PX + 4, PZ)                             # its owner walks in after it
        qol.con.test("state", "friend-took", cow)
        time.sleep(4)
        got = {k: v for k, v in qol.con.test("state", "friend-took", cow).items() if v}
        assert not got and after(w) == "", (got, after(w))
        qol.con.run("kill @e[type=wolf]")
        for who in (A, B):                                 # theirs may, in the same place
            tp(qol, who, PX + 3, PZ)
            away(cow, PX, PZ)                              # (the last wolf pushed it to the fence: this one would stand behind that)
            w = wolf(who, cow, "go")
            assert after(w) == cow, who
            time.sleep(2.5)
            assert qol.con.test("state", "friend-took", cow).get("damage"), f"{who}'s wolf bites"
            qol.con.run("kill @e[type=wolf]")
        # who hits its owner has the wolf after them: on either side
        for hitter, owner in ((C, A), (C, B), (A, C)):
            for i, who in enumerate((A, B, C)):
                qol.con.run(f"effect clear {who}")
                qol.con.run(f"effect give {who} instant_health 1 5 true")
                tp(qol, who, PX + 4 + 2 * i, PZ + 5)
            qol.con.test("state", "friend-hit", "melee", owner, cow)      # (a new wolf goes for whom its owner hit last: not this hitter, from before)
            w = wolf(owner, owner)
            assert after(w) != hitter, (hitter, owner)
            qol.con.test("state", "friend-hit", "melee", hitter, owner)
            wait(lambda: after(w) == hitter, f"{owner}'s wolf goes for {hitter}", 4)
            qol.con.run("kill @e[type=wolf]")
    finally:
        qol.con.run("kill @e[type=wolf]")
        for who in (A, B, C):
            qol.con.run(f"effect give {who} instant_health 1 5 true")
        clean(qol, PX, PZ, r=6)
        clean(qol, ox, oz, r=6)
        qol.con.run(f"execute in minecraft:overworld run forceload remove {ox - 16} {oz - 16} {ox + 16} {oz + 16}")


def herd(qol, n=6):
    summon(qol, "cow", n, SPECIES["cow"], x=PX, z=PZ)
    calm(qol)
    c = count(qol, PX, PZ)
    assert (c["entities"], c["total"]) == (1, n), c
    return c


@pytest.mark.parametrize("war", [False, True], ids=["peace", "raid"])
def test_a_stack_in_a_base(qol, three, garage, war):
    """An outsider neither hurts nor leads nor milks the one in front, and doesn't get them apart either."""
    a, b, c = three
    pen(qol, PX, PZ)
    car = spawn_car(qol, A, X + 12, Z + 12)
    home(qol, three, False)
    before = herd(qol)
    if war:
        awake(qol, a, b, c)                           # (that minute made them AFK)
        aim(qol, C)
        raid(qol, c)
    cow = herds(qol, PX, PZ)[0]["front"]
    apart = {}
    for how in ("splash", "cloud", "pierce", "punch", "mace-beside", "tnt", "rocket", "wind", "ram"):
        tp(qol, C, PX + 3, PZ)
        qol.con.run(f"effect give {C} resistance 30 4 true")
        qol.con.test("state", "friend-hit", how, C, cow, *((car,) if how == "ram" else ()))
        time.sleep(1.2)
        now = count(qol, PX, PZ)
        if (now["entities"], sorted(now["ids"])) != (1, sorted(before["ids"])):
            apart[how] = (now["entities"], now["total"])
            break
    assert apart == {}
    qol.con.run(f"attribute {C} entity_interaction_range base set 8")
    for item, left in (("lead", 2), ("bucket", 2), ("wheat", 2)):
        qol.scene.clear_inv(C)
        qol.con.run(f"item replace entity {C} hotbar.0 with {item} 2")
        tp(qol, C, PX + 3, PZ)
        c.c.interact(count(qol, PX, PZ)["eids"][cow])
        time.sleep(0.6)
        assert held(qol, C, item) == left and held(qol, C, "milk_bucket") == 0, item
        assert count(qol, PX, PZ)["entities"] == 1, item
    qol.con.run(f"attribute {C} entity_interaction_range base reset")
    # one of ours: one blow, one cow
    tp(qol, B, PX + 3, PZ)
    qol.con.run(f"damage {cow} 100 minecraft:player_attack by {B}")
    time.sleep(1.5)
    assert count(qol, PX, PZ)["total"] == 5
    clean(qol, PX, PZ, r=6)


def test_an_outsider_cant_lure_or_ship_an_animal(qol, three):
    a, b, c = three
    pen(qol, PX, PZ, half=6)
    home(qol, three, False)
    summon(qol, "cow", 1, SPECIES["cow"], x=PX, z=PZ)
    cow = count(qol, PX, PZ)["ids"][0]

    def lured(who):
        for n in (A, B, C):
            qol.scene.clear_inv(n)
            tp(qol, n, X + 8, Z + 8)
        qol.con.run(f"execute in minecraft:overworld run tp {cow} {PX + 0.5} {G} {PZ + 0.5}")
        qol.con.run(f"item replace entity {who} hotbar.0 with wheat 1")
        tp(qol, who, PX + 5, PZ)
        qol.con.test("state", "friend-hit", "watch", who, cow)
        time.sleep(6)
        return qol.con.test("state", "friend-took", cow).get("tempted", 0)
    assert lured(B), "a friend's wheat works"
    assert not lured(C)
    # a boat somebody else sent in takes nobody along; one of ours does
    def shipped(by):
        qol.con.run(f"execute in minecraft:overworld run tp {cow} {PX + 0.5} {G} {PZ + 0.5}")
        qol.con.test("state", "friend-hit", "boat", by, cow)
        time.sleep(2.5)
        got = qol.con.test("state", "friend-took", cow).get("shipped", 0)
        qol.con.run("kill @e[type=oak_boat]")
        time.sleep(0.4)
        return got
    assert not shipped(C)
    assert shipped(B)
    clean(qol, PX, PZ, r=6)


# ------------------------------------------------------------------ guns, grenades, cars

def shoot(qol, who, x, z, seq, pitch=10.0):
    """One round, from x, z to the south."""
    qol.con.run(f"execute in minecraft:overworld run tp {who} {x}.5 {G} {z}.5 0 {pitch}")
    time.sleep(0.6)
    mark = qol.con.mark
    msg = b"\x01" + struct.pack(">i", seq) + struct.pack(">H", 8) + b"glock_17" + struct.pack(">dddffbi", x + 0.5, G + 1.62, z + 0.5, 0, pitch, 1, 0)
    qol.con.test("state", "gun-raw", f"{who} {msg.hex()} 1")
    time.sleep(0.5)
    assert not [l for l in qol.con.logs("SMPGUN", mark) if l.get("event") == "refused"]


def gun(qol, who):
    qol.scene.clear_inv(who)
    qol.con.test("state", "gun-give", f"{who} glock_17")
    time.sleep(0.3)


CX, CZ = X - 12, Z + 8                                # where the empty car stands


class Crater:
    """The ground around the car, which a friend blows up."""

    def __init__(self, qol):
        self.qol = qol

    def mend(self):
        """Whole again, and nothing lies on it (the car stays)."""
        self.qol.scene.fill(CX - 14, G - 3, CZ - 14, CX + 14, G - 2, CZ + 14, "dirt")
        self.qol.scene.fill(CX - 14, G - 1, CZ - 14, CX + 14, G - 1, CZ + 14, "grass_block")
        self.qol.con.run(f"execute in minecraft:overworld run kill @e[type=item,x={CX},y={G},z={CZ},distance=..30]")

    def soil(self):
        # (both kinds in one tick: grass that spreads over a crater's dirt between two counts would be counted twice)
        n = self.qol.con.test("count", WORLD, CX - 14, G - 3, CZ - 14, CX + 14, G - 1, CZ + 14, "*")["counts"]
        return n.get("dirt", 0) + n.get("grass_block", 0)


@pytest.fixture
def crater(qol):
    """Whole before and after (three()'s cleanup ends at 12 blocks from the base block)."""
    qol.scene.clear_area(CX, CZ, r=14)
    c = Crater(qol)
    c.mend()
    yield c
    qol.scene.clear_area(CX, CZ, r=14)
    c.mend()


@pytest.mark.parametrize("war", [False, True], ids=["peace", "raid"])
def test_an_empty_car_in_a_base(qol, crater, three, garage, war):
    a, b, c = three
    car, theirs = spawn_car(qol, A, CX, CZ), spawn_car(qol, C, X + 14, Z + 14)
    qol.con.test("state", "garage-set", car, "trunk", 5)
    home(qol, three, war)
    full = the_car(qol, car)["health"]
    gun(qol, C)

    def harm(who):
        out = {}
        for i, how in enumerate(("bullet", "punch", "frag", "tnt", "creeper", "crash")):
            was = the_car(qol, car)["health"]
            tp(qol, who, CX, CZ - 5)
            if how == "bullet":
                gun(qol, who)
                shoot(qol, who, CX, CZ - 5, 1)
            else:
                qol.con.run(f"effect give {who} resistance 30 4 true")
                qol.con.test("state", "car-hit", how, who, car, *((theirs,) if how == "crash" else ()))
            time.sleep(1.5)
            out[how] = was - the_car(qol, car)["health"]
            qol.con.test("state", "garage-set", car, "health", full)
        return out
    assert {k: v for k, v in harm(C).items() if v} == {}
    mark = qol.con.mark
    qol.con.test("state", "car-hit", "wall", C, car)
    assert the_car(qol, car)["health"] == full, "shoved into a wall"
    # its trunk and its seats
    tp(qol, C, CX, CZ - 3)
    def opened(who):
        mark = qol.con.mark
        qol.con.test("state", "car-hit", "trunk", who, car)
        time.sleep(0.5)
        return [l for l in qol.con.logs("SMPCAR", mark) if l["event"] == "trunk-open"]
    assert not opened(C)
    time.sleep(2)                                      # (a refusal is said every 2 s at most)
    mark = qol.con.mark
    qol.con.test("state", "car-bot", C, "on")
    qol.con.test("state", "car-bot", C, "in", the_car(qol, car)["net"])
    time.sleep(0.5)
    assert not any(the_car(qol, car)["riders"])
    assert ("base-raid-not" if war else "base-not-yours") in said(qol, mark, C)
    # their own car is theirs in here too
    tp(qol, C, X + 14, Z + 11)
    qol.con.test("state", "car-bot", C, "in", the_car(qol, theirs)["net"])
    time.sleep(0.5)
    assert C in the_car(qol, theirs)["riders"]
    qol.con.test("state", "car-bot", C, "out")
    time.sleep(0.3)
    # a friend may do all of it
    got = harm(B)
    assert {k: v for k, v in got.items() if v <= 0 and k != "creeper"} == {}, got
    # their TNT digs, as TNT does: what is gone lies there once, nothing twice (by itself: a second blast burns the first one's dirt)
    for who in (A, B, C):
        qol.scene.clear_inv(who)
    crater.mend()
    qol.con.test("state", "garage-set", car, "health", full)
    tp(qol, B, CX, CZ - 5)
    ledger = qol.ledger(Box(CX - 30, G - 4, CZ - 30, CX + 30, G + 20, CZ + 30))    # (all of it in one tick: lying stacks merge)
    soil, items = crater.soil(), ledger.totals()
    qol.con.test("state", "car-hit", "tnt", B, car)
    time.sleep(1.5)
    gone = soil - crater.soil()
    print(f"SOIL gone {gone}, items {ledger.diff(items, ledger.totals())}")
    assert gone > 0
    ledger.assert_conserved(items, {"dirt": gone})
    crater.mend()
    qol.con.test("state", "garage-set", car, "health", full)
    tp(qol, B, CX, CZ - 3)
    assert opened(B)
    qol.con.test("state", "car-bot", B, "on")
    qol.con.test("state", "car-bot", B, "in", the_car(qol, car)["net"])
    time.sleep(0.5)
    assert B in the_car(qol, car)["riders"]
    # with one of ours in it a guest may ride along, and in a fight it is a car like any other
    tp(qol, C, CX, CZ - 3)
    qol.con.test("state", "car-bot", C, "in", the_car(qol, car)["net"])
    time.sleep(0.5)
    assert C in the_car(qol, car)["riders"]
    qol.con.test("state", "car-bot", C, "out")
    time.sleep(0.5)
    qol.con.test("state", "garage-set", car, "health", full)
    qol.con.test("state", "car-hit", "frag", C, car)
    assert the_car(qol, car)["health"] < full, "nobody sits out a raid in a car"


@pytest.mark.parametrize("war", [False, True], ids=["peace", "raid"])
def test_guns_and_grenades_break_nothing_in_a_base(qol, three, war):
    """They hurt who is in there, as anywhere, and leave every block, frame and stand as it was."""
    HX, HZ = X - 12, Z + 8
    qol.scene.fill(HX - 2, G, HZ, HX + 2, G + 2, HZ, "glass")
    qol.scene.set(HX, G, HZ - 1, "chest")
    at = f"{HX + 1.5} {G} {HZ - 0.5}"
    qol.con.run(f"execute in minecraft:overworld run summon armor_stand {at} {{Tags:[\"bp\"]}}")
    qol.con.run(f"execute in minecraft:overworld run summon item_frame {HX - 1} {G + 1} {HZ - 1} {{Facing:2b,Tags:[\"bp\"]}}")
    home(qol, three, war)
    look = lambda: [qol.con.block(HX + dx, G + dy, HZ + dz)["data"] for dx in range(-3, 4) for dy in range(-1, 4) for dz in range(-2, 2)]   # noqa: E731
    stands = lambda: qol.con.run("execute if entity @e[tag=bp]", expect=r"Test (passed|failed).*").group(0)                              # noqa: E731
    was, n = look(), stands()
    assert "2" in n
    gun(qol, C)
    tp(qol, A, X + 8, Z + 8)
    for i, pitch in enumerate((0.0, 10.0, 18.0, 30.0)):
        shoot(qol, C, HX + (i % 2), HZ - 5, i + 1, pitch)
    qol.con.food(A, 20)
    tp(qol, A, HX - 1, HZ - 3)
    qol.con.run(f"effect give {A} resistance 30 3 true")
    qol.con.test("state", "friend-took", A)
    qol.con.test("state", "friend-hit", "frag", C, A)
    time.sleep(1)
    assert qol.con.test("state", "friend-took", A).get("damage"), "whoever is in there is no safer"
    assert look() == was and stands() == n
    qol.con.run("kill @e[tag=bp]")


# ------------------------------------------------------------------ lucky blocks

def air(qol):
    r = lambda m: qol.con.test("count", WORLD, X - 6, G - 14, Z - 16, X + 6, G + 5, Z - 5, m)["total"]        # noqa: E731
    return {m: r(m) for m in ("air", "water", "lava", "iron_bars")}


@pytest.mark.parametrize("trap", ["pit", "lava", "cage"])
def test_an_outsiders_lucky_trap_waits_until_they_are_out(qol, three, trap):
    """Opened outside, and in through the gate while it still rolls: the trap would dig at their feet, in the base."""
    a, b, c = three
    qol.con.test("reset", "lucky")
    out = X + 70
    qol.con.run(f"execute in minecraft:overworld run forceload add {out - 8} {Z - 8} {out + 8} {Z + 8}")
    home(qol, three, False)
    qol.scene.clear_area(out, Z, r=8)
    qol.con.test("state", "lucky-place", f"{out} {G} {Z}")
    tp(qol, C, out - 2, Z)
    was = air(qol)
    qol.con.test("state", "lucky-next", trap)
    mark = qol.con.mark
    assert qol.con.test("state", "base-break", C, out, G, Z)["gone"] == 1
    tp(qol, C, X, Z - 10)
    time.sleep(9)
    ran = lambda: [l for l in qol.con.logs("SMPLUCKY", mark) if l["event"] == "opened"]         # noqa: E731
    assert air(qol) == was, "not one block of the base"
    assert not ran(), "it is still owed"
    tp(qol, C, out - 2, Z)
    wait(ran, "outside it comes", 6)
    qol.con.test("reset", "lucky")
    # its owner's own trap digs in their own base
    qol.con.clock(11)
    qol.con.test("state", "lucky-place", f"{X} {G} {Z - 12}")
    tp(qol, A, X, Z - 10)
    qol.con.test("state", "lucky-next", trap)
    assert qol.con.test("state", "base-break", A, X, G, Z - 12)["gone"] == 1
    wait(lambda: air(qol) != was, "at home it springs", 12)
    qol.con.test("reset", "lucky")


@pytest.mark.parametrize("war", [False, True], ids=["peace", "raid"])
def test_a_lucky_block_in_a_base_is_its_owners(qol, three, war):
    qol.con.test("reset", "lucky")
    home(qol, three, war)
    qol.con.test("state", "lucky-place", f"{X} {G} {Z - 12}")
    tp(qol, C, X + 2, Z - 12)
    assert qol.con.test("state", "base-break", C, X, G, Z - 12)["gone"] == 0
    assert len(qol.con.test("state", "lucky")["blocks"]) == 1
    qol.con.test("reset", "lucky")


# ------------------------------------------------------------------ the one-time hints

def test_a_refused_click_teaches_the_base_not_the_stack(qol, three):
    """An outsider clicks a stack in a base: they hear whose it is; how stacks work comes at their own first one."""
    a, b, c = three
    qol.con.test("hints", C)
    pen(qol, PX, PZ)
    home(qol, three, False)
    herd(qol)
    cow = herds(qol, PX, PZ)[0]["front"]
    qol.con.run(f"attribute {C} entity_interaction_range base set 8")
    tp(qol, C, PX + 3, PZ)
    mark = qol.con.mark
    c.c.interact(count(qol, PX, PZ)["eids"][cow])
    time.sleep(8)
    got = said(qol, mark, C)
    assert "base-not-yours" in got and "hint-base-refused" in got and "hint-herds" not in got, got
    qol.con.test("reset", "bases")
    mark = qol.con.mark
    c.c.interact(count(qol, PX, PZ)["eids"][cow])
    wait(lambda: "hint-herds" in said(qol, mark, C), "their own first one", 12)
    qol.con.run(f"attribute {C} entity_interaction_range base reset")
    clean(qol, PX, PZ, r=6)
