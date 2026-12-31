"""TVs (docs/TV-PLAN.md), the server's half: the parts and that none is lost or doubled, putting one up, growing, taking down,
breaking, power, who may choose, the queue and votes, hostile bytes, kill -9, and what it costs. The players are raw protocol
clients; pictures, sound and the page are test_tv_client.py. No test here reaches YouTube (canned titles).
"""
import math
import os
import struct
import time
import uuid

import pytest

from mcclient import SB, varint
from qol_fixtures import GROUND, Box

from .test_bases import FAST, Hands, X as BX, bases, charge, packed, place as base_place, reset as base_reset, tp
from .test_friends import wait

X, Z = BX + 400, -4000
A, B, C = "tv_a", "tv_b", "tv_c"                      # A builds, B is a friend, C a stranger
SIZES = [(3, 2), (5, 3), (7, 4), (9, 5), (16, 9)]
PRICE = [None, {"panel": 9, "plastic": 8, "gold_ingot": 4}, {"panel": 13, "plastic": 16, "diamond": 4},
         {"panel": 17, "plastic": 32, "netherite_ingot": 1}, {"panel": 99, "plastic": 64, "diamond_block": 8, "netherite_ingot": 4, "nether_star": 1}]
V1, V2, V3, NOEMBED, GONE = "aaaaaaaaaa1", "aaaaaaaaaa2", "aaaaaaaaaa3", "aaaaaaaaaa4", "aaaaaaaaaa5"
PLAY, PAUSE, SEEK, SKIP, VOTE, REMOVE, LOCK, WHO, CLEAR, UPGRADE, DOWN = range(1, 12)
VOTING = 13
AT = (X, GROUND, Z)
STOP = 3                                              # (26.3: 1 = change direction, 2 = give up)
NAMES = {"raw": "Raw Plastic", "plastic": "Plastic", "panel": "Screen Panel", "cable": "TV Cable"}


class Viewer(Hands):
    """A raw client that speaks the TV messages."""

    def act(self, tv, op, arg=0):
        self.c.plugin("smp:qol", struct.pack(">Bibi", 17, tv, op, arg))

    def link(self, tv, text):
        time.sleep(1.6)                                # (one lookup at a time)
        self.c.plugin("smp:qol", struct.pack(">Bi", 18, tv) + struct.pack(">H", len(text)) + text.encode())

    def report(self, tv, entry, what=0, length=0):
        self.c.plugin("smp:qol", struct.pack(">Biibi", 19, tv, entry, what, length))

    def tv_got(self, kind, since=0.0):
        return [d[1:] for t, ch, d in list(self.c.payloads) if ch == "smp:qol" and t >= since and d[:1] == bytes([kind])]

    def said(self, since):
        """(kind, text) of every SAY 1 (the answer to you) and 3 (news at the TV)."""
        return [(d[0], d[7:].decode()) for d in self.tv_got(19, since) if d[0] in (1, 3)]


@pytest.fixture(scope="module")
def crew(qol):
    """TVs are off as shipped; this module's server runs with them on."""
    qol.park_all()
    with qol.override({"tvs.enabled": True, "tvs.per-player": 3, "tvs.per-chunk": 4}):
        qol.restart_server()                            # recipes and the frozen stems are set up at start
        n = {name: Viewer(qol, name) for name in (A, B, C)}
        yield n
        for x in n.values():
            x.c.close()
    time.sleep(1)


@pytest.fixture
def three(qol, crew):
    con = qol.con
    for name, n in list(crew.items()):
        if n.c.closed:
            crew[name] = Viewer(qol, name)
    con.test("reset", "tvs")
    con.test("reset", "friends")
    base_reset(qol)
    qol.scene.clear_area(X, Z, r=14)
    con.run("kill @e[type=item]")                       # (what an earlier test's craters threw about)
    for i, name in enumerate((A, B, C)):
        if con.player(name).get("dead"):
            con.test("state", "respawn", name)
        con.run(f"gamemode survival {name}")
        qol.scene.clear_inv(name)
        con.food(name, 20)
        con.run(f"effect give {name} minecraft:resistance 600 4 true")      # (the blasts are for the blocks)
        tp(qol, name, X + 2 * i, Z - 4, facing=(X, GROUND, Z))
    con.test("state", "friends-make", A, B)
    for v, what in ((V1, "200 First Film"), (V2, "200 Second Film"), (V3, "200 Third Film"), (NOEMBED, "401"), (GONE, "404")):
        con.test("state", "tv-title", v, what)
    yield crew[A], crew[B], crew[C]
    qol.con.test("reset", "tvs")                        # (the console of now: some tests restart the server)


def tvs(qol):
    return qol.con.test("state", "tvs")["tvs"]


def held(qol, who):
    """What `who` carries: our parts by their names, TVs as tv0-tv4, the rest by type."""
    out = {}
    inv = qol.con.test("state", "tv-count", who)
    for k, n in inv.items():
        if k not in ("id", "type") and isinstance(n, int):
            out[k] = n
    return out


def near(qol, box=None):
    """The same for everything lying on the ground here."""
    return {k: n for k, n in qol.con.test("state", "tv-ground", X, Z).items() if k not in ("id", "type") and isinstance(n, int)}


def all_of(qol, who):
    """In `who`'s hands and on the ground, added up from one moment: two questions, and something picked up between them
    would be in neither (or in both). So the hands are asked before and after the ground, until both say the same."""
    while True:
        h, g = held(qol, who), near(qol)
        if held(qol, who) == h:
            return {k: h.get(k, 0) + g.get(k, 0) for k in {*h, *g}}


def give(qol, who, what, n=1):
    what = str(what)
    if what in NAMES or what.startswith("block_") or str(what).isdigit():
        left = n
        while left > 0:
            qol.con.test("state", "tv-item", who, what, min(left, 64))
            left -= 64
    else:
        qol.scene.give(who, what, n)


def put_up(qol, n, tier=0, x=X, z=Z):
    """`n` stands north of the spot, looks south, right-clicks the ground there with a TV."""
    qol.scene.clear_inv(n.name)
    give(qol, n.name, tier)
    qol.con.run(f"execute in minecraft:overworld run tp {n.name} {x + 0.5} {GROUND} {z - 3.5} 0 20")
    time.sleep(0.4)
    mark, had = qol.con.mark, len(tvs(qol))
    n.click_block(x, GROUND - 1, z)
    try:
        wait(lambda: len(tvs(qol)) > had, "it stands", 4)
    except AssertionError:
        return None, [m["key"] for m in qol.con.logs("SMPMSG", mark) if m["to"] == n.name]
    t = [t for t in tvs(qol) if t["owner"] == n.name][-1]
    return t, [m["key"] for m in qol.con.logs("SMPMSG", mark) if m["to"] == n.name]


def lit(qol, x=X, z=Z, n=1):
    """A redstone block beside its foot, on the side nobody looks at."""
    qol.scene.set(x, GROUND, z + n, "redstone_block")


def running(qol, n, tier=0):
    t, _ = put_up(qol, n, tier)
    lit(qol)
    return wait(lambda: next((t for t in tvs(qol) if t["powered"]), None), "it has power")


def film(qol, who, video=V1):
    """A running TV of A's with a film on; returns (its number, the film's entry number)."""
    n = running(qol, who)["play"].get("number") or wait(lambda: tvs(qol)[0]["play"].get("number"), "it has a number")
    who.link(n, f"https://youtu.be/{video}")
    p = wait(lambda: (lambda p: p if p.get("video") == video else None)(tvs(qol)[0]["play"]), "it plays")
    return n, p["entry"]


def play(qol):
    return tvs(qol)[0]["play"]


# ------------------------------------------------------------------ parts

def test_every_part_can_be_made_and_only_from_what_it_says(qol, three):
    got = qol.con.test("state", "tv-recipes")
    assert set(got["craft"]) >= {"tv_raw", "tv_panel", "tv_cable", "tv_small"} | {f"tv_block_{c}" for c in ("white", "black", "light_blue", "red")}
    assert got["bad"] == [], "a recipe takes a look-alike (a plain prismarine shard, string, stem) for one of our parts"


def mine(qol, n, x, y, z, seconds):
    """Holds the button until the block is gone, as the game does: start, swings, stop."""
    n.hit((x, y, z), seconds)
    n.dig(x, y, z, what=STOP)
    time.sleep(0.3)


def test_the_raw_client_can_break_a_block(qol, three):
    """The control for the tests below: plain dirt goes, and so does its look-alike of ours, with its own drop."""
    a, _, _ = three
    qol.scene.set(X, GROUND, Z, "dirt")
    qol.scene.set(X + 1, GROUND, Z, "tripwire")
    tp(qol, A, X, Z - 2, facing=(X, GROUND, Z))
    mine(qol, a, X, GROUND, Z, 1.2)
    a.dig(X + 1, GROUND, Z)
    time.sleep(0.5)
    print("TVDIG", qol.con.block(X, GROUND, Z), qol.con.block(X + 1, GROUND, Z), qol.con.player(A), a.c.closed, near(qol))
    assert qol.con.block(X, GROUND, Z)["type"] == "air" and qol.con.block(X + 1, GROUND, Z)["type"] == "air"


@pytest.mark.parametrize("how", ["hand", "tnt", "piston", "water", "creative"])
def test_plastic_and_cable_are_never_lost_or_doubled(qol, three, how):
    a, _, _ = three
    colours = ["white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray", "light_gray", "cyan", "purple", "blue", "brown", "green", "red", "black"]
    spots = {}
    for i, c in enumerate(colours):
        qol.scene.clear_inv(A)
        give(qol, A, f"block_{c}")
        x, z = X - 4 + i % 4 * 2, Z + i // 4 * 2
        tp(qol, A, x, z - 2, facing=(x, GROUND, z))
        a.click_block(x, GROUND - 1, z)
        wait(lambda: qol.con.block(x, GROUND, z)["type"] == "mushroom_stem", f"{c} stands")
        spots[(x, z)] = c
    qol.scene.clear_inv(A)
    assert {k: qol.con.test("state", "tv-block", k[0], GROUND, k[1])["part"] for k in spots} == {k: f"block_{c}" for k, c in spots.items()}, "each its own colour"
    # beside each other they keep it
    for (x, z) in spots:
        qol.scene.set(x + 1, GROUND, z, "stone")
        qol.scene.set(x + 1, GROUND, z, "air")
    assert {k: qol.con.test("state", "tv-block", k[0], GROUND, k[1])["part"] for k in spots} == {k: f"block_{c}" for k, c in spots.items()}, "after a neighbour changed"
    want = {f"block_{c}": 1 for c in colours}
    if how in ("hand", "creative"):
        qol.con.run(f"gamemode {'creative' if how == 'creative' else 'survival'} {A}")
        for (x, z) in spots:
            tp(qol, A, x, z - 2, facing=(x, GROUND, z))
            if how == "hand":
                mine(qol, a, x, GROUND, z, 1.2)
            else:
                a.dig(x, GROUND, z)
            wait(lambda: qol.con.block(x, GROUND, z)["type"] == "air", "broken")
        time.sleep(1.5)
        got = all_of(qol, A)
        have = {k: got.get(k, 0) for k in want}
        assert have == (want if how == "hand" else {k: 0 for k in want}), "creative breaks without a drop, like any block"
    elif how == "tnt":
        for (x, z) in list(spots)[::3]:
            qol.con.run(f"summon tnt {x + 0.5} {GROUND + 1} {z + 0.5} {{fuse:1}}")
        time.sleep(2.5)
        there = {}
        for (x, z), c in spots.items():
            there[f"block_{c}"] = int(qol.con.block(x, GROUND, z)["type"] == "mushroom_stem")
        got = all_of(qol, A)
        assert {k: there[k] + got.get(k, 0) for k in want} == want
        assert sum(there.values()) < 16, "the blasts took some of them, or this proves nothing"
    elif how == "piston":
        (x, z), c = list(spots.items())[0]
        qol.scene.set(x - 1, GROUND, z, "sticky_piston[facing=east]")
        qol.scene.set(x - 2, GROUND, z, "redstone_block")
        wait(lambda: qol.con.test("state", "tv-block", x + 1, GROUND, z)["part"] == f"block_{c}", "pushed, the same colour")
        qol.scene.set(x - 2, GROUND, z, "air")
        wait(lambda: qol.con.test("state", "tv-block", x, GROUND, z)["part"] == f"block_{c}", "pulled back")
    else:
        qol.scene.clear_inv(A)
        give(qol, A, "cable", 3)
        for i in range(3):
            # The server ignores a click while it waits for the answer to a teleport (measured 2026-12-30: 10 of 10, and the piece stays in the
            # pocket). On a busy PC this client can take longer to answer than tp() waits, so: click when it has answered.
            tp(qol, A, X + i, Z - 6, facing=(X + i, GROUND, Z - 8))
            wait(lambda: a.c.pos and abs(a.c.pos[0] - (X + i + 0.5)) < 0.01 and abs(a.c.pos[2] - (Z - 5.5)) < 0.01, "the client knows where it is")
            time.sleep(0.1)
            a.click_block(X + i, GROUND - 1, Z - 8)
        try:
            wait(lambda: qol.con.count(Box(X, GROUND, Z - 8, X + 2, GROUND, Z - 8), "tripwire") == 3, "three pieces lie there")
        except AssertionError as e:                      # (one of three lay there once, 2026-12-30: say what is where, lost clicks or lost pieces)
            lie = [qol.con.block(X + i, GROUND, Z - 8)["type"] for i in range(3)]
            got = all_of(qol, A)
            n = lie.count("tripwire") + got.get("cable", 0)
            raise AssertionError(f"{'a click was lost, no piece' if n == 3 else f'PIECES LOST OR DOUBLED: {n} of 3'}: {lie}, in the pocket {got}, player {qol.con.player(A)}") from e
        qol.scene.set(X + 1, GROUND, Z - 9, "water")
        qol.con.run(f"summon tnt {X + 1.5} {GROUND} {Z - 7.5} {{fuse:1}}")
        time.sleep(2.5)
        assert [qol.con.test("state", "tv-block", X + i, GROUND, Z - 8)["part"] for i in range(3)] == ["cable"] * 3, "water and a blast leave it lying"
        assert near(qol).get("cable", 0) == 0
        qol.scene.set(X + 1, GROUND, Z - 9, "air")
        tp(qol, A, X + 1, Z - 6, facing=(X + 1, GROUND, Z - 8))
        a.dig(X + 1, GROUND, Z - 8)
        wait(lambda: qol.con.block(X + 1, GROUND, Z - 8)["type"] in ("air", "water"), "taken up by hand")
        time.sleep(1.5)
        got = all_of(qol, A)
        print("TVCABLE", got, qol.con.player(A), qol.con.test("state", "tv-block", X + 1, GROUND, Z - 8), flush=True)
        assert got.get("cable", 0) == 1


# ------------------------------------------------------------------ the TV

def test_one_goes_up_with_room_and_says_what_is_in_the_way(qol, three):
    a, _, c = three
    qol.scene.set(X + 1, GROUND + 1, Z, "stone")
    t, said = put_up(qol, a)
    assert t is None and "tv-blocked" in said and held(qol, A) == {"tv0": 1}, said
    qol.scene.set(X + 1, GROUND + 1, Z, "air")
    t, said = put_up(qol, a)
    assert t["spot"] == {"x": X + 1, "y": GROUND, "z": Z, "face": "NORTH", "w": 3, "h": 2}, "it looks at whoever put it up"
    assert t["cells"] == 6 and held(qol, A) == {} and "tv-placed-dark" in said and not t["powered"]


def test_it_grows_through_every_size_for_its_price_and_comes_down_as_big_as_it_was(qol, three):
    a, _, _ = three
    t, _ = put_up(qol, a)
    for tier in range(1, 5):
        w, h = SIZES[tier]
        assert not qol.con.test("state", "tv-upgrade", A, t["id"])["ok"], "nothing in the pockets"
        for k, n in PRICE[tier].items():
            give(qol, A, k, n)
        before = held(qol, A)
        qol.scene.set(X, GROUND + h - 1, Z, "stone")               # in the way of the new size only
        mark = qol.con.mark
        assert not qol.con.test("state", "tv-upgrade", A, t["id"])["ok"]
        assert "tv-blocked" in [m["key"] for m in qol.con.logs("SMPMSG", mark)] and held(qol, A) == before, "said before anything is taken"
        qol.scene.set(X, GROUND + h - 1, Z, "air")
        assert qol.con.test("state", "tv-upgrade", A, t["id"])["ok"], tier
        now = tvs(qol)[0]
        assert (now["spot"]["w"], now["spot"]["h"], now["cells"], now["tier"]) == (w, h, w * h, tier)
        assert held(qol, A) == {}, "exactly its price"
    assert not qol.con.test("state", "tv-upgrade", A, t["id"])["ok"], "there is nothing bigger"
    assert qol.con.test("state", "tv-down", A, t["id"])["ok"]
    assert held(qol, A) == {"tv4": 1} and tvs(qol) == []
    assert qol.con.count(Box(X - 9, GROUND, Z, X + 9, GROUND + 9, Z), "iron_trapdoor") == 0
    t, _ = put_up(qol, a, 4)
    assert t["cells"] == 144, "up again in its size (it spans chunks)"


def answer(said):
    """What a click was answered with, without the tips that come by themselves when their time is up."""
    return [k for k in said if not k.startswith("hint-")]


def screens(qol):
    return qol.con.count(Box(X - 9, GROUND - 1, Z - 2, X + 9, GROUND + 9, Z + 2), "iron_trapdoor")


def iron(qol, *who):
    """Trapdoors that came out of a TV: on the ground and in these hands."""
    return near(qol).get("iron_trapdoor", 0) + sum(held(qol, n).get("iron_trapdoor", 0) for n in who)


def mine_it(qol, n, x=X, y=GROUND, z=Z, seconds=3):
    qol.scene.clear_inv(n.name)
    tp(qol, n.name, X, Z - 2, facing=(x, y, z))
    qol.scene.give(n.name, "iron_pickaxe")
    time.sleep(0.4)
    n.hit((x, y, z), seconds)
    n.dig(x, y, z, what=STOP)


def sides(spot, w, h):
    """Where power can stand beside a TV that looks north (its x is its east end): a line or a wall of it on each side."""
    left, right = spot["x"] - w + 1, spot["x"]
    return {"behind": (left, GROUND, Z + 1, right, GROUND + h - 1, Z + 1), "west": (left - 1, GROUND, Z, left - 1, GROUND + h - 1, Z),
            "east": (right + 1, GROUND, Z, right + 1, GROUND + h - 1, Z), "above": (left, GROUND + h, Z, right, GROUND + h, Z),
            "below": (left, GROUND - 1, Z, right, GROUND - 1, Z)}


@pytest.mark.parametrize("tier", range(5))
def test_down_and_up_again_beside_its_power(qol, three, tier):
    """Power on any side of it: down leaves nothing behind, and the same TV goes up in the same place again and runs at once."""
    a, _, _ = three
    w, h = SIZES[tier]
    t, _ = put_up(qol, a, tier)
    for side, box in sides(t["spot"], w, h).items():
        qol.scene.fill(*box, "redstone_block")
        wait(lambda: tvs(qol)[0]["powered"], f"power from {side}")
        assert tvs(qol)[0]["cells"] == w * h, (side, "redstone doesn't move the panel")
        assert qol.con.test("state", "tv-down", A, t["id"])["ok"]
        assert (tvs(qol), held(qol, A), screens(qol)) == ([], {f"tv{tier}": 1}, 0), (side, "all of it is gone")
        time.sleep(0.4)
        mark = qol.con.mark
        a.click_block(X, GROUND - 1, Z)
        try:
            wait(lambda: tvs(qol), f"it stands again, power {side}", 4)
        finally:
            said = [m["key"] for m in qol.con.logs("SMPMSG", mark) if m["to"] == A]
            print("AGAIN", tier, side, said, held(qol, A))
        t = tvs(qol)[0]
        assert (t["tier"], t["cells"], t["powered"], held(qol, A)) == (tier, w * h, True, {}) and "tv-placed-dark" not in said, (side, t, said)
        qol.scene.fill(*box, "grass_block" if side == "below" else "air")
        wait(lambda: not tvs(qol)[0]["powered"], f"dark again without {side}")


@pytest.mark.parametrize("who", ["builder", "stranger", "reset"])
def test_no_block_of_it_stays_when_it_goes_beside_power(qol, three, who):
    """Redstone behind every block of it. Whoever takes it away, no screen block is left (each would be an iron trapdoor for nothing)."""
    a, _, c = three
    t, _ = put_up(qol, a, 1)
    qol.scene.fill(*sides(t["spot"], 5, 3)["behind"], "redstone_block")
    wait(lambda: tvs(qol)[0]["powered"], "it has power")
    assert screens(qol) == 15
    qol.scene.clear_inv(A)
    if who == "reset":
        qol.con.test("reset", "tvs")
    else:
        mine_it(qol, a if who == "builder" else c)
        wait(lambda: held(qol, A).get("tv1") == 1, "it is in A's hands, as big as it was", 12)
    time.sleep(0.5)
    assert (tvs(qol), screens(qol), iron(qol, A, C)) == ([], 0, 0)


@pytest.mark.parametrize("state", ["open=true,powered=true", "open=false,powered=false", "open=true,powered=false,waterlogged=true"])
def test_a_block_of_a_standing_tv_is_the_tv_whatever_its_state(qol, three, state):
    """Something put one of its blocks into another state (a command, WorldEdit, the old jar). It is still the TV: a blast and a piston leave it,
    a stranger who mines it gets no iron, and its builder has the whole TV."""
    a, _, c = three
    put_up(qol, a, 1)
    qol.scene.set(X, GROUND, Z, f"iron_trapdoor[facing=north,{state}]")
    qol.con.run(f"summon tnt {X + 0.5} {GROUND} {Z - 0.5} {{fuse:1}}")
    qol.scene.set(X, GROUND, Z + 2, "sticky_piston[facing=north]")
    qol.scene.set(X, GROUND, Z + 3, "redstone_block")
    time.sleep(2)
    assert (screens(qol), iron(qol, A, C)) == (15, 0)
    qol.scene.fill(X - 4, GROUND - 1, Z - 3, X + 4, GROUND - 1, Z - 1, "grass_block")
    qol.scene.clear_inv(A)
    mine_it(qol, c)
    wait(lambda: held(qol, A).get("tv1") == 1, "it is in A's hands, as big as it was", 12)
    time.sleep(0.5)
    assert (tvs(qol), screens(qol), iron(qol, A, C)) == ([], 0, 0)


def test_what_is_left_of_a_tv_is_worth_nothing_and_a_players_own_trapdoor_stays(qol, three):
    """The world is from before the TV went (a crash). Its blocks don't turn into ordinary trapdoors beside redstone and drop nothing.
    A player's own trapdoor in the same place, opened by power, is theirs and drops itself."""
    a, _, c = three
    t, said = put_up(qol, a)
    assert t, said
    qol.con.test("reset", "tvs")
    qol.scene.clear_inv(A)
    qol.scene.fill(X - 1, GROUND, Z, X + 1, GROUND + 1, Z, "iron_trapdoor[open=true,powered=false,facing=north]")
    qol.con.test("state", "tv-mark", X - 1, GROUND, Z, X + 1, GROUND + 1, Z)
    lit(qol)
    time.sleep(0.5)
    mine_it(qol, c)
    wait(lambda: qol.con.block(X, GROUND, Z)["type"] == "air", "it is mined")
    time.sleep(0.5)
    assert iron(qol, A, C) == 0
    qol.scene.fill(X - 1, GROUND, Z, X + 1, GROUND + 1, Z + 1, "air")
    qol.scene.set(X, GROUND, Z, "iron_trapdoor[facing=north]")      # (somebody's own; the redstone beside it opens it)
    lit(qol)
    time.sleep(0.5)
    mine_it(qol, c)
    wait(lambda: iron(qol, A, C) == 1, "their own trapdoor comes back to them")


@pytest.mark.parametrize("marks", [True, False], ids=["marked", "from-before-the-marks"])
def test_a_players_own_trapdoors_on_an_old_tvs_place_outlast_the_check(qol, three, marks):
    """A player's own on an old TV's place stays, whatever opens it: a lever that is already on, power that comes later, a button again and
    again, a piston that pushes it there open. So does one pasted there open and unpowered (WorldEdit), a state the game itself never makes:
    only a TV from before its blocks were marked (12-31) is still known by that state, there the once-a-minute check takes it."""
    a, b, c = three
    old = []
    for x in (X - 5, X, X + 5):
        t, said = put_up(qol, a, x=x)
        assert t, said
        old.append(t["id"])
    if not marks:
        qol.con.test("state", "tv-old")
    for i in old:
        assert qol.con.test("state", "tv-down", A, i)["ok"]
    assert screens(qol) == 0

    def by_hand(n, x):
        qol.scene.clear_inv(n.name)
        qol.scene.give(n.name, "iron_trapdoor", 1)
        tp(qol, n.name, x, Z - 2, facing=(x, GROUND - 1, Z))
        time.sleep(0.4)
        n.click_block(x, GROUND - 1, Z)
        wait(lambda: is_door(x), f"{n.name}'s trapdoor stands at {x - X}")

    def is_door(x, y=GROUND):
        return qol.con.block(x, y, Z)["type"] == "iron_trapdoor"

    def state(x, want):
        """As the world has it (`execute if block`)."""
        return qol.con.run(f"execute in minecraft:overworld if block {x} {GROUND} {Z} iron_trapdoor[{want}]", expect=r"Test (passed|failed)").group(1) == "passed"
    OPEN, SHUT = "open=true,powered=true", "open=false,powered=false"
    lever, later, button, pushed, made = X - 6, X - 4, X, X + 4, (X - 1, GROUND + 1)
    qol.scene.set(lever, GROUND, Z + 1, "lever[face=floor,facing=north,powered=true]")
    by_hand(b, lever)
    assert state(lever, OPEN), "the lever is on already: it stands open"
    by_hand(b, later)
    assert state(later, SHUT)
    lit(qol, later)
    wait(lambda: state(later, OPEN), "power opens it")
    qol.scene.set(button, GROUND, Z + 1, "stone_button[face=floor,facing=north]")
    by_hand(a, button)
    assert state(button, SHUT)
    for x in (pushed - 1, pushed):
        lit(qol, x)
    by_hand(a, pushed - 1)
    assert state(pushed - 1, OPEN)
    qol.scene.set(pushed - 2, GROUND, Z, "piston[facing=east]")
    qol.scene.set(pushed - 2, GROUND, Z - 1, "redstone_block")
    wait(lambda: state(pushed, OPEN), "the piston pushed it there, open")
    qol.scene.clear_inv(A)
    tp(qol, A, X + 1, Z - 1, facing=(button, GROUND, Z + 1))
    qol.scene.set(made[0], made[1], Z, "iron_trapdoor[open=true,powered=false,facing=north]")
    seen, gone, end = set(), None, time.time() + 130                      # (two checks at least, the button all the time)
    while time.time() < end:
        a.click_block(button, GROUND, Z + 1)
        for _ in range(6):
            assert all(is_door(x) for x in (lever, later, button, pushed)), f"{[x - X for x in (lever, later, button, pushed) if not is_door(x)]} went"
            seen |= {w for w in (OPEN, SHUT) if state(button, w)}
            time.sleep(0.2)
        if gone is None and not is_door(*made):
            gone = round(130 - (end - time.time()))
    print("TVOWN the made one went after", gone, "s; the button's was seen", sorted(seen), flush=True)
    assert (gone is None) == marks, "the pasted one stays; without marks it goes, so the check did come by"
    assert seen == {OPEN, SHUT}, "the button opened it and let it close"
    assert [state(x, OPEN) for x in (lever, later, pushed)] == [True] * 3
    qol.con.run("kill @e[type=item]")
    mine_it(qol, c, x=button)
    wait(lambda: iron(qol, A, B, C) == 1, "and mined it comes back as itself")


def test_it_says_what_stands_where_its_foot_goes(qol, three):
    """The game itself says nothing there and asks nobody."""
    a, _, _ = three
    qol.scene.set(X, GROUND, Z, "stone")
    t, said = put_up(qol, a)
    assert t is None and answer(said) == ["tv-blocked"] and held(qol, A) == {"tv0": 1}, said
    qol.scene.set(X, GROUND, Z, "air")
    tp(qol, C, X, Z)
    t, said = put_up(qol, a)
    print("SOMEBODY THERE", bool(t), said)
    assert t or answer(said) == ["tv-blocked"] and held(qol, A) == {"tv0": 1}, said


def test_flowing_water_leaves_no_source(qol, three):
    """A TV in flowing water: when it goes there is no water of its own. In a real source the source is there again."""
    a, _, _ = three
    water = lambda: qol.con.count(Box(X - 9, GROUND, Z - 9, X + 9, GROUND + 3, Z + 9), "water")
    qol.scene.set(X + 3, GROUND, Z, "water")
    time.sleep(3)
    assert qol.con.block(X, GROUND, Z)["type"] == "water", "it flowed there"
    t, said = put_up(qol, a)
    assert t, said
    qol.scene.set(X + 3, GROUND, Z, "air")
    time.sleep(5)                                           # (what flowed dries up)
    assert qol.con.test("state", "tv-down", A, t["id"])["ok"]
    time.sleep(2)
    assert (water(), screens(qol)) == (0, 0)
    qol.scene.set(X, GROUND, Z, "water")
    time.sleep(1)
    t, said = put_up(qol, a)
    assert t, said
    assert qol.con.test("state", "tv-down", A, t["id"])["ok"]
    assert qol.con.block(X, GROUND, Z)["type"] == "water"


@pytest.mark.parametrize("last", ["hook", "cable", "string"])
def test_tripwire_hooks_cant_turn_cable_into_something_else(qol, three, last):
    """The game marks the string between two hooks that face each other; our cable is told apart by that mark. Whatever would close such a line
    is refused with a word and stays in the hand, the TV keeps its power, and every piece of cable is cable when it is dug."""
    a, _, _ = three
    put_up(qol, a)
    z = Z + 2
    for x in (X - 5, X + 5):
        qol.scene.set(x, GROUND, z, "stone")
    line, gap = list(range(X - 3, X + 4)), X + 2            # cable between the hooks' places X - 4 and X + 4
    qol.con.test("state", "tv-lay", line[0], GROUND, z, line[-1], GROUND, z)
    qol.con.test("state", "tv-lay", X, GROUND, Z + 1, X, GROUND, Z + 1)
    qol.scene.set(X - 2, GROUND, z + 1, "redstone_block")
    wait(lambda: tvs(qol)[0]["powered"], "power through the cable")

    def place(item, support, face, ours=False):
        """A real click on a face of a block with this item in the hand."""
        qol.scene.clear_inv(A)
        give(qol, A, item) if ours else qol.scene.give(A, item)
        qol.con.run(f"execute in minecraft:overworld run tp {A} {min(max(support[0], X - 3), X + 3) + 0.5} {GROUND} {z + 3.5} 180 30")
        time.sleep(0.5)
        mark = qol.con.mark
        a.c.send(SB["use_item_on"], varint(0) + struct.pack(">Q", packed(*support)) + varint(face) + struct.pack(">fff??", 0.5, 0.5, 0.5, False, False) + varint(1))
        time.sleep(0.8)
        return [m["key"] for m in qol.con.logs("SMPMSG", mark) if m["to"] == A], held(qol, A)

    if last != "hook":
        qol.scene.set(gap, GROUND, z, "air")
    said, _ = place("tripwire_hook", (X - 5, GROUND, z), 5)
    assert qol.con.block(X - 4, GROUND, z)["type"] == "tripwire_hook" and "tv-cable-hook" not in said, "one hook does no harm"
    said, inv = place("tripwire_hook", (X + 5, GROUND, z), 4)
    if last == "hook":
        time.sleep(1.2)
        print("SECOND HOOK", said, inv, qol.con.block(X + 4, GROUND, z)["type"], tvs(qol)[0]["powered"])
        assert answer(said) == ["tv-cable-hook"] and inv.get("tripwire_hook") == 1 and qol.con.block(X + 4, GROUND, z)["type"] == "air", (said, inv)
    else:
        assert qol.con.block(X + 4, GROUND, z)["type"] == "tripwire_hook", (said, inv)
        said, inv = place(last, (gap, GROUND - 1, z), 1, ours=last == "cable")
        assert answer(said) == ["tv-cable-hook"] and inv.get(last) == 1 and qol.con.block(gap, GROUND, z)["type"] == "air", (said, inv)
    time.sleep(1.2)
    assert tvs(qol)[0]["powered"], "the TV keeps its power"
    for x in (X - 4, X + 4):                                # the hooks go again, dug by a player
        if qol.con.block(x, GROUND, z)["type"] == "tripwire_hook":
            qol.con.run(f"execute in minecraft:overworld run tp {A} {min(max(x, X - 3), X + 3) + 0.5} {GROUND} {z + 2.5} 180 30")
            time.sleep(0.4)
            a.dig(x, GROUND, z)
            wait(lambda: qol.con.block(x, GROUND, z)["type"] == "air", "the hook is dug")
    time.sleep(1.2)
    assert tvs(qol)[0]["powered"], "the TV keeps its power without them too"
    left = [x for x in line if last == "hook" or x != gap]
    assert [qol.con.test("state", "tv-block", x, GROUND, z)["part"] for x in left] == ["cable"] * len(left)
    qol.con.run("kill @e[type=item]")
    qol.scene.clear_inv(A)
    for x in left:
        qol.con.run(f"execute in minecraft:overworld run tp {A} {x + 0.5} {GROUND} {z + 2.5} 180 40")
        time.sleep(0.4)
        a.dig(x, GROUND, z)
        time.sleep(0.2)
    wait(lambda: all_of(qol, A).get("cable", 0) == len(left), "every piece of it is cable again", 6)


def test_every_refusal_says_why_and_leaves_the_tv_in_the_hand(qol, three):
    a, _, _ = three

    def no(key, x=X, z=Z):
        had = len(tvs(qol))
        t, said = put_up(qol, a, x=x, z=z)
        assert t is None and answer(said) == [key] and held(qol, A) == {"tv0": 1} and len(tvs(qol)) == had, (key, said, held(qol, A))

    with qol.override({"tvs.enabled": False}):
        no("tv-world")
    qol.con.run("save-off")
    try:
        no("tv-busy")                                          # (a backup is copying the files)
    finally:
        qol.con.run("save-on")
    size = 40
    qol.con.run(f"worldborder center {X + 1 - size / 2} {Z}")
    qol.con.run(f"worldborder set {size}")
    try:
        no("tv-border")                                        # its middle is inside, its edge isn't
    finally:
        qol.con.run("worldborder center 0 0")
        qol.con.run("worldborder set 59999968")
    assert put_up(qol, a)[0]
    with qol.override({"tvs.per-chunk": 1}):
        no("tv-chunk", z=Z + (2 if Z % 16 < 13 else -2))
    qol.con.test("reset", "tvs")
    top = 319
    qol.scene.fill(X - 1, top - 1, Z - 5, X + 1, top - 1, Z, "stone")
    qol.scene.clear_inv(A)
    give(qol, A, 0)
    qol.con.run(f"execute in minecraft:overworld run tp {A} {X + 0.5} {top} {Z - 3.5} 0 20")
    time.sleep(0.4)
    mark = qol.con.mark
    a.click_block(X, top - 1, Z)
    time.sleep(1.5)
    said = [m["key"] for m in qol.con.logs("SMPMSG", mark) if m["to"] == A]
    qol.scene.fill(X - 1, top - 1, Z - 5, X + 1, top - 1, Z, "air")
    assert answer(said) == ["tv-height"] and tvs(qol) == [] and held(qol, A) == {"tv0": 1}, said


def test_nothing_in_the_world_breaks_it_and_a_stranger_who_does_gives_it_back(qol, three):
    a, b, c = three
    t, _ = put_up(qol, a, 1)
    qol.con.run(f"summon tnt {X + 0.5} {GROUND} {Z - 0.5} {{fuse:1}}")
    qol.scene.set(X, GROUND, Z + 2, "sticky_piston[facing=north]")
    qol.scene.set(X, GROUND, Z + 3, "redstone_block")
    qol.scene.set(X + 1, GROUND, Z - 1, "water")
    time.sleep(2.5)
    assert tvs(qol)[0]["cells"] == 15 and not [k for k in near(qol) if k.startswith("tv")]        # (the crater's dirt lies there)
    qol.scene.fill(X - 4, GROUND, Z - 2, X + 4, GROUND, Z - 1, "air")
    qol.scene.clear_inv(A)
    tp(qol, C, X, Z - 2, facing=(X, GROUND, Z))
    qol.scene.clear_inv(C)
    qol.scene.give(C, "iron_pickaxe")                       # (by hand it takes 25 s, like any iron trapdoor)
    c.hit((X, GROUND, Z), 3)
    c.dig(X, GROUND, Z, what=STOP)
    wait(lambda: not [x for x in tvs(qol) if x["spot"]], "C broke it", 12)
    wait(lambda: held(qol, A).get("tv1") == 1, "it is back in A's hands, as big as it was", 12)
    got = held(qol, C)
    got.pop("iron_pickaxe", None)
    assert got == {} and not [k for k in near(qol) if k.startswith("tv")] and tvs(qol) == []


def test_limits_and_somebody_elses_base(qol, three):
    a, b, c = three
    for i, x in enumerate((X - 10, X - 4, X + 3)):
        assert put_up(qol, a, x=x)[0], i
    t, said = put_up(qol, a, x=X + 9)
    assert t is None and "tv-limit" in said
    qol.con.test("reset", "tvs")
    qol.scene.clear_area(X, Z, r=14)
    base_place(qol, a, X + 8, Z + 8)
    t, said = put_up(qol, c)
    assert t is None and held(qol, C) == {"tv0": 1}, said
    assert put_up(qol, b)[0], "a friend may"


@pytest.mark.parametrize("ends", ["held", "lost"])
def test_a_raider_gets_through_a_tv_and_its_builder_has_it_back(qol, three, ends):
    """A TV is no wall: raiders dig it like one, all of it goes, and it is its builder's again, once, however the raid ends. The walls come
    back after a raid that failed; the TV doesn't (its builder has it). None goes up while a raid is on: the old wall comes back there."""
    a, b, c = three
    base_place(qol, a, X + 8, Z + 8)
    t, said = put_up(qol, a, x=X - 6)
    assert t, said
    tp(qol, C, X - 6, Z - 2, facing=(X - 6, GROUND, Z))
    gone = lambda who: qol.con.test("state", "base-break", who, X - 6, GROUND, Z, X - 6, GROUND, Z)["gone"]
    assert not gone(C) and tvs(qol)[0]["cells"] == 6, "a stranger breaks nothing in a base"
    with qol.override(FAST):
        qol.scene.set(X + 2, GROUND, Z, "stone")
        got = charge(qol, c, (X - 3, GROUND - 1, Z - 3))
        assert bases(qol)[A]["raid"], got
        tp(qol, C, X - 6, Z - 2, facing=(X - 6, GROUND, Z))
        qol.scene.clear_inv(C)
        qol.scene.give(C, "netherite_pickaxe")
        time.sleep(0.5)
        c.hit((X - 6, GROUND, Z), 6)                        # with the button, at the raid's speed, not by a hook
        c.dig(X - 6, GROUND, Z, what=STOP)
        wait(lambda: not [x for x in tvs(qol) if x["spot"]], "the raider is through", 12)
        assert qol.con.count(Box(X - 9, GROUND, Z, X - 3, GROUND + 3, Z), "iron_trapdoor") == 0, "all of it is gone"
        wait(lambda: held(qol, A).get("tv0") == 1 and tvs(qol) == [], "its builder has it", 12)
        assert not [k for k in {**held(qol, C), **near(qol)} if k.startswith("tv")], "not the raider, not the ground"
        assert qol.con.test("state", "base-break", C, X + 2, GROUND, Z, X + 2, GROUND, Z)["gone"], "a wall too"
        for _ in range(5):                                  # (nobody builds faster than it can be dug: that line comes first)
            t, said = put_up(qol, a, x=X + 1)
            if "base-wall-wait" not in said:
                break
        assert t is None and "tv-raid" in said and held(qol, A) == {"tv0": 1}, said
        if ends == "lost":
            tp(qol, C, X + 8, Z + 10, facing=(X + 8, GROUND, Z + 8))
            c.hit((X + 8, GROUND, Z + 8), 8)
            wait(lambda: not bases(qol)[A]["base"], "the base block fell")
        else:
            qol.con.clock(301)                              # nobody digs or hits for five minutes
            wait(lambda: not bases(qol)[A]["raid"] and not bases(qol)[A]["restoring"], "it is over and everything is back", 30)
            wait(lambda: qol.con.block(X + 2, GROUND, Z)["type"].endswith("stone"), "the wall is back", 20)
        time.sleep(4)                                       # (a round of handing over, and of putting back)
        assert everything(qol).get("tv0") == 1 and tvs(qol) == [] and held(qol, A).get("tv0") == 1, "one TV, in its builder's hands"
        assert qol.con.count(Box(X - 9, GROUND, Z, X - 3, GROUND + 3, Z), "iron_trapdoor") == 0


@pytest.mark.parametrize("first", ["base", "tv", "grown"])
def test_a_tv_across_the_border_is_all_inside(qol, three, first):
    """All of a TV goes at once, so its half outside must not open the half inside: a stranger breaks neither, however it came to
    stand there; a raider gets through on both sides, at the raid's speed, and it is its builder's again."""
    a, b, c = three
    bx = X + 50                                             # (48 blocks each way: its land starts at X + 2)
    if first != "tv":
        base_place(qol, a, bx, Z + 8)
    t, said = put_up(qol, a, x=X + 2)
    assert t, said
    tier = int(first == "grown")
    if tier:
        for k, n in PRICE[1].items():
            give(qol, A, k, n)
        assert qol.con.test("state", "tv-upgrade", A, t["id"])["ok"]
    if first == "tv":
        base_place(qol, a, bx, Z + 8)
    assert bases(qol)[A]["base"]
    cells = [x for x in range(X - 3, X + 8) if qol.con.block(x, GROUND, Z)["type"] == "iron_trapdoor"]
    inside = [x for x in cells if qol.con.test("state", "base-at", "qolworld", x, Z)["owner"] == A]
    out = [x for x in cells if x not in inside]
    assert inside and out, (cells, inside)
    size = tvs(qol)[0]["cells"]
    qol.scene.clear_inv(A)
    gone = lambda x: qol.con.test("state", "base-break", C, x, GROUND, Z, x, GROUND, Z)["gone"]
    for x in (out[0], inside[-1]):
        tp(qol, C, x, Z - 2, facing=(x, GROUND, Z))
        mark = qol.con.mark
        assert not gone(x)
        time.sleep(2.2)                                     # (its line comes every 2 s at most)
        assert tvs(qol)[0]["cells"] == size, "it stands"
        assert "base-not-yours" in [m["key"] for m in qol.con.logs("SMPMSG", mark) if m["to"] == C], "and says why"
    x = out[0] if first != "grown" else inside[-1]
    with qol.override(FAST):
        tp(qol, C, bx - 3, Z + 6, facing=(bx, GROUND, Z + 8))
        got = charge(qol, c, (bx - 1, GROUND - 1, Z + 6))
        assert bases(qol)[A]["raid"], got
        tp(qol, C, x, Z - 2, facing=(x, GROUND, Z))
        qol.scene.clear_inv(C)
        qol.scene.give(C, "netherite_pickaxe")
        time.sleep(0.5)
        mark = qol.con.mark
        c.hit((x, GROUND, Z), 6)
        c.dig(x, GROUND, Z, what=STOP)
        wait(lambda: held(qol, A).get(f"tv{tier}") == 1 and tvs(qol) == [], "a raider is through, its builder has it", 14)
        assert [e for e in qol.con.logs("SMPBASE", mark) if e["event"] == "dug"], "as a raider, not as a passer-by"
        qol.con.clock(301)
        wait(lambda: not bases(qol)[A]["raid"] and not bases(qol)[A]["restoring"], "over", 30)
        time.sleep(1)
        assert everything(qol).get(f"tv{tier}") == 1 and tvs(qol) == []


def test_a_tv_across_two_bases(qol, three):
    """Friends live side by side, a TV across their border: a stranger, and a friend of only one of them, must not break it. A raid on one of
    them doesn't take it (the other's half is protected), but the raider gets past it."""
    a, b, c = three
    base_place(qol, a, X + 50, Z + 8)                       # (X + 2 and east)
    base_place(qol, b, X - 47, Z + 8)                       # (X + 1 and west)
    assert bases(qol)[A]["base"] and bases(qol)[B]["base"]
    t, said = put_up(qol, a, x=X + 1)
    assert t, said
    owners = {qol.con.test("state", "base-at", "qolworld", x, Z)["owner"] for x in (X, X + 2)}
    assert owners == {A, B}
    gone = lambda x: qol.con.test("state", "base-break", C, x, GROUND, Z, x, GROUND, Z)["gone"]
    tp(qol, C, X + 1, Z - 2, facing=(X + 1, GROUND, Z))
    assert not gone(X) and not gone(X + 2), "a stranger"
    qol.con.test("state", "friends-make", A, C)
    assert not gone(X) and not gone(X + 2) and tvs(qol)[0]["cells"] == 6, "a friend of A is a stranger to B"
    qol.con.test("reset", "friends")
    qol.con.test("state", "friends-make", A, B)
    qol.scene.fill(X - 3, GROUND, Z + 1, X + 1, GROUND + 3, Z + 4, "stone")
    qol.scene.fill(X - 2, GROUND, Z + 1, X + 1, GROUND + 1, Z + 3, "air")          # B's room, right behind B's half
    qol.scene.set(X + 2, GROUND, Z + 9, "chest")                                  # A's last column, B's land behind it
    with qol.override(FAST):
        tp(qol, C, X + 47, Z + 6, facing=(X + 50, GROUND, Z + 8))
        got = charge(qol, c, (X + 49, GROUND - 1, Z + 6))
        assert bases(qol)[A]["raid"] and not bases(qol)[B]["raid"], got
        for x, y in ((X, "B's"), (X + 2, "A's")):
            tp(qol, C, x, Z - 2, facing=(x, GROUND, Z))
            assert not gone(x), "a raid on A only"
            c.hit((x, GROUND, Z), 7, face=2)                # (its north side)
            time.sleep(0.5)
            p = qol.con.player(C)
            if y == "B's":
                assert p["z"] < Z, f"nobody raids B: not into B's room {p}"
            else:
                assert p["z"] > Z and qol.con.test("state", "base-at", "qolworld", math.floor(p["x"]), math.floor(p["z"]))["owner"] == A, p
            assert tvs(qol)[0]["cells"] == 6, "and it stands"
        # the same without a TV: past A's chest there is only B's land
        tp(qol, C, X + 4, Z + 9, facing=(X + 2, GROUND, Z + 9))
        c.hit((X + 2, GROUND, Z + 9), 7, face=5)
        time.sleep(0.5)
        assert qol.con.player(C)["x"] > X + 2, "not into the base next door"
        qol.con.clock(301)
        wait(lambda: not bases(qol)[A]["raid"], "over", 20)


def test_nobody_puts_or_grows_a_tv_into_a_base_that_isnt_theirs(qol, three):
    a, _, c = three
    base_place(qol, a, X + 50, Z + 8)                       # (its land starts at X + 2)
    t, said = put_up(qol, c, x=X + 1)                       # one of its three columns would lie inside
    assert t is None and "base-not-yours" in said and held(qol, C) == {"tv0": 1}, said
    t, said = put_up(qol, c, x=X)
    assert t, said
    for k, n in PRICE[1].items():
        give(qol, C, k, n)
    before = held(qol, C)
    assert not qol.con.test("state", "tv-upgrade", C, t["id"])["ok"] and held(qol, C) == before, "five wide it would"
    assert tvs(qol)[0]["tier"] == 0


def test_your_own_tv_on_land_that_became_somebody_elses_base(qol, three):
    a, _, c = three
    t, said = put_up(qol, c, x=X - 6)
    assert t, said
    base_place(qol, a, X + 8, Z + 8)
    assert bases(qol)[A]["base"]
    qol.scene.clear_inv(C)
    tp(qol, C, X - 6, Z - 2, facing=(X - 6, GROUND, Z))
    qol.con.test("state", "base-break", C, X - 6, GROUND, Z, X - 6, GROUND, Z)
    wait(lambda: held(qol, C) == {"tv0": 1} and tvs(qol) == [], "its builder takes it down")


# ------------------------------------------------------------------ power

def test_power_through_cable_as_far_as_it_reaches(qol, three):
    a, _, _ = three
    put_up(qol, a)
    qol.con.test("state", "tv-lay", X, GROUND, Z + 1, X, GROUND, Z + 12)
    assert not tvs(qol)[0]["powered"]
    qol.scene.set(X, GROUND, Z + 13, "redstone_block")
    wait(lambda: tvs(qol)[0]["powered"], "the light goes on")
    qol.scene.set(X, GROUND, Z + 6, "air")
    wait(lambda: not tvs(qol)[0]["powered"], "a cut cable")


def test_a_lever_beside_it_is_enough(qol, three):
    """What the texts say (tooltip, card, screen, /help tv): no cable needed when the lever stands right there."""
    a, _, _ = three
    put_up(qol, a)
    for at in ((X + 2, Z), (X, Z - 1)):                  # at its side, and in front of its foot
        qol.scene.set(at[0], GROUND, at[1], "lever[face=floor]")
        time.sleep(1)
        assert not tvs(qol)[0]["powered"], "a lever that is off"
        qol.scene.set(at[0], GROUND, at[1], "lever[face=floor,powered=true]")
        wait(lambda: tvs(qol)[0]["powered"], f"switched on at {at}")
        qol.scene.set(at[0], GROUND, at[1], "air")
        wait(lambda: not tvs(qol)[0]["powered"], "taken away")


def test_somebody_who_never_made_a_part_is_told_once(qol, three):
    def told(mark):
        return [m["key"] for m in qol.con.logs("SMPMSG", mark) if m.get("to") == A and m["key"] == "hint-tv"]
    qol.con.test("hints", A)
    mark = qol.con.mark
    try:
        assert "tv" not in qol.con.test("state", "nudges", A, 39)["met"], "not in the first hour's crowd of hints"
        assert "tv" in qol.con.test("state", "nudges", A, 40)["met"]
        end = time.time() + 40                           # (one a round, each waits for the one before it: how many are due depends on what A did so far)
        while not told(mark) and time.time() < end:
            qol.con.test("state", "nudges", A)
            time.sleep(1.5)
        for _ in range(4):
            qol.con.test("state", "nudges", A)
            time.sleep(1.5)
        assert len(told(mark)) == 1, told(mark)
        with qol.override({"tvs.enabled": False}):
            assert "tv" not in qol.con.test("state", "nudges", A)["met"], "never while they are off"
    finally:
        qol.con.test("state", "nudges", A, 0)


# ------------------------------------------------------------------ what plays

def test_links_and_who_may_choose(qol, three):
    a, b, c = three
    n, e = film(qol, a)
    t0 = time.time()
    for text, say in (("hello", "link"), ("https://evil.example/watch?v=aaaaaaaaaa1", "YouTube"), ("https://www.youtube.com/@somebody", "no video"),
                      (f"https://youtu.be/{NOEMBED}", "maker"), (f"https://www.youtube.com/watch?v={GONE}", "doesn't have")):
        t = time.time()
        a.link(n, text)
        wait(lambda: any(k == 1 and say in s for k, s in a.said(t)), f"{text}: {a.said(t)}")
    assert play(qol)["title"] == "First Film" and play(qol)["queue"] == []
    a.link(n, f"https://youtu.be/{V3}")
    wait(lambda: play(qol)["queue"] == ["Third Film"], "on the list")
    t = time.time()
    a.link(n, f"https://youtu.be/{V3}")
    wait(lambda: any(k == 1 and "already" in s for k, s in a.said(t)), "the same one twice")
    a.act(n, CLEAR)                                     # (stops what is on, too)
    wait(lambda: play(qol)["queue"] == [] and play(qol)["video"] == "", "all off")
    a.link(n, f"https://youtu.be/{V1}")
    wait(lambda: play(qol)["video"] == V1, "on again")
    b.link(n, f"https://www.youtube.com/watch?v={V2}&t=42")
    wait(lambda: play(qol)["queue"] == ["Second Film"], "a friend adds")
    c.link(n, f"https://youtu.be/{V3}")
    c.act(n, PAUSE)
    c.act(n, SKIP)
    c.act(n, LOCK, 1)
    c.act(n, WHO, 2)
    c.act(n, CLEAR)
    c.act(n, DOWN)
    time.sleep(1)
    p = play(qol)
    assert p["queue"] == ["Second Film"] and p["playing"] and not p["locked"] and tvs(qol)[0]["who"] == "FRIENDS", "a stranger changes nothing"
    a.act(n, WHO, 1)
    wait(lambda: tvs(qol)[0]["who"] == "ME", "only me")
    b.act(n, PAUSE)
    time.sleep(0.7)
    assert play(qol)["playing"]
    a.act(n, WHO, 2)
    wait(lambda: tvs(qol)[0]["who"] == "ANYONE", "anyone")
    c.act(n, PAUSE)
    wait(lambda: not play(qol)["playing"], "now C may")
    assert any(k == 3 and C in s for k, s in b.said(t0)), "everybody there reads who did it"
    a.act(n, LOCK, 1)
    wait(lambda: play(qol)["locked"], "locked")
    c.act(n, PLAY)
    b.act(n, PLAY)
    time.sleep(0.7)
    assert not play(qol)["playing"]
    a.act(n, PLAY)
    wait(lambda: play(qol)["playing"], "its builder still does")


def test_the_clock_the_queue_and_votes(qol, three):
    a, b, c = three
    n, e = film(qol, a)
    a.link(n, f"https://youtu.be/{V2}")
    wait(lambda: play(qol)["queue"], "waits")
    p0, t0 = play(qol)["position"], time.time()
    time.sleep(3)
    assert abs(play(qol)["position"] - p0 - (time.time() - t0) * 1000) < 400, "it runs on the server's clock"
    a.act(n, SEEK, 60_000)
    wait(lambda: 59_000 < play(qol)["position"] < 64_000, "it jumped")
    # two of three who watch are enough (0.66 of 3 = 2); somebody who doesn't watch has no vote
    c.act(n, VOTE)
    time.sleep(0.5)
    assert play(qol)["votes"] == 0
    for x in (a, b, c):
        x.report(n, e, 0, 120_000)
    wait(lambda: play(qol)["length"] == 120_000, "its length, from the players")
    c.act(n, VOTE)
    wait(lambda: play(qol)["votes"] == 1, "one")
    c.act(n, VOTE)
    b.act(n, VOTE, e + 1000)                            # (a press that names another film than the one that runs: it was meant for the one before)
    a.act(n, SKIP, e + 1000)
    time.sleep(0.4)
    assert play(qol)["video"] == V1 and play(qol)["votes"] == 1, "nobody votes twice, and nothing happens to a film that wasn't meant"
    b.act(n, VOTE, e)
    wait(lambda: play(qol)["video"] == V2, "voted off, the next one runs")
    # one who can't play it is not enough while others can; the end comes by the clock
    e2 = play(qol)["entry"]
    for x in (a, b):
        x.report(n, e2, 0, 10_000)
    c.report(n, e2, 1)
    time.sleep(0.6)
    assert play(qol)["video"] == V2
    wait(lambda: play(qol)["video"] == "", "it ends by itself", 16)


def test_the_builder_decides_whether_viewers_vote(qol, three, crew):
    a, b, c = three
    n, e = film(qol, a)
    a.link(n, f"https://youtu.be/{V2}")
    wait(lambda: play(qol)["queue"], "waits")
    for x in (a, b, c):
        x.report(n, e, 0, 600_000)
    wait(lambda: play(qol)["length"] == 600_000, "they watch")
    flags = lambda x: x.tv_got(17)[-1][4]
    assert tvs(qol)[0]["voting"] and not flags(b) & 64, "on, as it comes"
    for x in (b, c):
        x.act(n, VOTING, 0)
    time.sleep(0.7)
    assert tvs(qol)[0]["voting"], "nobody else's switch"
    c.act(n, VOTE)
    wait(lambda: play(qol)["votes"] == 1, "one of two")
    t = time.time()
    a.act(n, VOTING, 0)
    wait(lambda: not tvs(qol)[0]["voting"], "off")
    assert play(qol)["votes"] == 0, "a running vote is over"
    wait(lambda: any(k == 3 and "turned skip votes off" in s for k, s in b.said(t)), "everybody there reads it")
    wait(lambda: flags(b) & 64, "their page knows")
    t = time.time()
    b.act(n, VOTE)
    c.act(n, VOTE)
    wait(lambda: all(any(k == 1 and s == f"only {A} or whoever put it on can skip" for k, s in x.said(t)) for x in (b, c)), "and says who can")
    assert play(qol)["video"] == V1 and play(qol)["votes"] == 0
    b.link(n, f"https://youtu.be/{V3}")
    wait(lambda: len(play(qol)["queue"]) == 2, "B adds one")
    a.act(n, SKIP)
    a.act(n, SKIP)
    wait(lambda: play(qol)["video"] == V3, "the builder skips")
    t = time.time()
    c.act(n, SKIP)
    wait(lambda: any(k == 1 and "whoever put it on" in s for k, s in c.said(t)), "C didn't put it on")
    assert play(qol)["video"] == V3
    a.link(n, f"https://youtu.be/{V1}")
    wait(lambda: play(qol)["queue"], "one waits")
    b.act(n, SKIP)
    wait(lambda: play(qol)["video"] == V1, "B put that one on: no vote, their own")
    b.act(n, SKIP)
    time.sleep(0.7)
    assert play(qol)["video"] == V1, "but not A's"
    qol.restart_server()
    for name in (A, B, C):
        crew[name].c.close()
        crew[name] = Viewer(qol, name)
        tp(qol, name, X, Z - 4, facing=(X, GROUND, Z))
    a, b, c = (crew[x] for x in (A, B, C))
    assert not tvs(qol)[0]["voting"], "a restart keeps it"
    n = wait(lambda: play(qol).get("number"), "its number")
    a.act(n, VOTING, 1)
    wait(lambda: tvs(qol)[0]["voting"], "on again")
    e = play(qol)["entry"]
    for x in (a, b, c):
        x.report(n, e, 0, 600_000)
    time.sleep(0.5)
    b.act(n, VOTE)
    c.act(n, VOTE)
    wait(lambda: play(qol)["video"] == "", "two of three skip it")


def test_an_empty_room_holds_the_film(qol, three):
    a, b, c = three
    n, e = film(qol, a)
    a.report(n, e, 0, 3_600_000)
    for i, x in enumerate((a, b, c)):
        tp(qol, x.name, X + 200 + i, Z)
    wait(lambda: play(qol)["idle"], "held", 30)
    at = play(qol)["position"]
    time.sleep(3)
    assert play(qol)["position"] == at
    tp(qol, A, X, Z - 4, facing=(X, GROUND, Z))
    wait(lambda: not play(qol)["idle"], "it runs on", 6)
    assert 0 <= play(qol)["position"] - at < 5000


def test_hostile_bytes(qol, three):
    """Nothing a client sends does more than its buttons could: wrong lengths, numbers, ops, floods."""
    a, _, c = three
    n, e = film(qol, a)
    a.report(n, e, 0, 600_000)                          # (as A's game does every 3 s while it plays there)
    wait(lambda: play(qol)["length"] == 600_000, "A watches")
    before = play(qol)
    mark = qol.con.mark
    junk = [b"", b"\x00", b"\xff" * 9, struct.pack(">ibi", n, 99, 0), struct.pack(">ibi", 2 ** 31 - 1, 1, 0), struct.pack(">ibi", -1, 11, 0), b"\x7f" * 4000]
    for kind in (16, 17, 18, 19):
        for j in junk:
            c.c.plugin("smp:qol", bytes([kind]) + j)
            time.sleep(0.05)
    c.c.plugin("smp:qol", struct.pack(">BiH", 18, n, 65535) + b"x")
    for _ in range(300):
        c.report(n, e, 1)
    for arg in (-1, 2 ** 31 - 1, -2 ** 31):
        for op in range(0, 15):
            c.act(n, op, arg)
    time.sleep(1.5)
    if c.c.closed:                                      # (a flood may cost the sender its connection, nobody else)
        assert not a.c.closed
    now = play(qol)
    assert (now["video"], now["playing"], now["locked"], now["queue"]) == (before["video"], True, False, [])
    assert len(tvs(qol)) == 1 and tvs(qol)[0]["tier"] == 0 and tvs(qol)[0]["voting"]
    bad = [l for l in qol.con.proc.lines[mark:] if "Exception" in l or "ERROR]" in l]
    assert not bad, bad[:5]


def test_the_op_switch_and_the_config_switch(qol, three):
    a, _, _ = three
    n, _ = film(qol, a)
    t = time.time()
    qol.con.run("smppolish tvs off")
    wait(lambda: any(d[4] & 1 == 0 for d in a.tv_got(17, t)), "every screen goes dark")
    t = time.time()
    qol.con.run("smppolish tvs on")
    wait(lambda: any(d[4] & 1 for d in a.tv_got(17, t)), "and comes back")
    t = time.time()
    with qol.override({"tvs.enabled": False}):
        time.sleep(1.5)
        a.act(n, PAUSE)
        a.link(n, f"https://youtu.be/{V2}")
        time.sleep(1)
        assert qol.con.block(X, GROUND, Z)["type"] == "iron_trapdoor", "standing ones stay"
    assert play(qol)["queue"] == []


def test_a_reload_changes_sizes_and_prices_at_once(qol, three):
    """The sizes are read once per loaded config: a TV that already stands grows by the new one right after `smppolish reload`, and back."""
    a, _, _ = three
    def grows(w, h, price):
        t, _ = put_up(qol, a)
        assert not qol.con.test("state", "tv-upgrade", A, t["id"])["ok"], "nothing in the pockets"
        for k, n in price.items():
            give(qol, A, k, n)
        assert qol.con.test("state", "tv-upgrade", A, t["id"])["ok"], held(qol, A)
        now = next(x for x in tvs(qol) if x["id"] == t["id"])
        assert (now["spot"]["w"], now["spot"]["h"], now["cells"], held(qol, A)) == (w, h, w * h, {}), "this size, exactly this price"
        assert qol.con.test("state", "tv-down", A, t["id"])["ok"]
    grows(*SIZES[1], PRICE[1])
    t, _ = put_up(qol, a)                                      # stands since before the reload
    with qol.override({"tvs.tiers": [{"name": "Small", "w": 3, "h": 2, "range": 24},
                                     {"name": "Medium", "w": 7, "h": 3, "range": 32, "cost": {"GOLD_INGOT": 2}}]}):
        qol.scene.clear_inv(A)
        give(qol, A, "gold_ingot", 2)
        assert qol.con.test("state", "tv-upgrade", A, t["id"])["ok"], "the new price is enough"
        now = tvs(qol)[0]
        assert (now["spot"]["w"], now["spot"]["h"], now["cells"], held(qol, A)) == (7, 3, 21, {})
        assert not qol.con.test("state", "tv-upgrade", A, t["id"])["ok"], "there are only two sizes now"
        assert qol.con.test("state", "tv-down", A, t["id"])["ok"]
    grows(*SIZES[1], PRICE[1])


# ------------------------------------------------------------------ restarts

def test_a_restart_keeps_everything(qol, three, crew):
    a, _, _ = three
    n, e = film(qol, a)
    a.link(n, f"https://youtu.be/{V2}")
    wait(lambda: play(qol)["queue"], "waits")
    give(qol, A, "panel", 7)
    before = held(qol, A)
    qol.restart_server()
    for name in (A, B, C):
        crew[name].c.close()
        crew[name] = Viewer(qol, name)
    tp(qol, A, X, Z - 4, facing=(X, GROUND, Z))
    t = wait(lambda: tvs(qol)[0], "it is there")
    assert t["cells"] == 6 and t["play"]["video"] == V1 and t["play"]["queue"] == ["Second Film"] and held(qol, A) == before


def test_switched_off_and_on_again_is_the_way_back(qol, three, crew):
    """tvs.enabled off and a restart: how TVs are taken back after a release (docs: tv-release). Nobody gets a part of one meanwhile,
    and on again everything is there once."""
    a, _, c = three
    t, _ = put_up(qol, a, 1, x=X - 6)
    u, _ = put_up(qol, a, 0, x=X + 6)
    assert t and u

    def again():
        qol.restart_server()
        for name in (A, B, C):
            crew[name].c.close()
            crew[name] = Viewer(qol, name)
            qol.scene.clear_inv(name)
    with qol.override({"tvs.enabled": False}):
        again()
        a, c = crew[A], crew[C]
        assert sorted(x["cells"] for x in tvs(qol)) == [6, 15], "they stand"
        tp(qol, C, X + 6, Z - 2, facing=(X + 6, GROUND, Z))
        qol.scene.give(C, "iron_pickaxe")
        time.sleep(0.5)
        c.hit((X + 6, GROUND, Z), 3)
        c.dig(X + 6, GROUND, Z, what=STOP)
        wait(lambda: held(qol, A).get("tv0") == 1, "broken it is its builder's, off or on", 12)
        assert "iron_trapdoor" not in {**held(qol, C), **near(qol)} and not [k for k in held(qol, C) if k.startswith("tv")]
        qol.con.run(f"execute in minecraft:overworld run tp {A} {X + 6.5} {GROUND} {Z - 3.5} 0 20")
        time.sleep(0.4)
        a.click_block(X + 6, GROUND - 1, Z)
        time.sleep(1)
        assert held(qol, A).get("tv0") == 1 and len(tvs(qol)) == 1, "none goes up"
        qol.con.run("save-all flush", expect="Saved the game")
    qol.restart_server()
    for name in (A, B, C):
        crew[name].c.close()
        crew[name] = Viewer(qol, name)
    assert [x["cells"] for x in tvs(qol)] == [15] and held(qol, A).get("tv0") == 1
    qol.con.run(f"execute in minecraft:overworld run tp {A} {X + 6.5} {GROUND} {Z - 3.5} 0 20")
    time.sleep(0.4)
    crew[A].click_block(X + 6, GROUND - 1, Z)
    wait(lambda: len(tvs(qol)) == 2, "up again")
    assert sorted(x["cells"] for x in tvs(qol)) == [6, 15] and "tv0" not in held(qol, A)


def everything(qol):
    """Every TV there is, in hands, on the ground, standing, owed; and what lies in A's pockets otherwise."""
    got = all_of(qol, A)
    up = {}
    for t in tvs(qol):
        up[f"tv{t['tier']}"] = up.get(f"tv{t['tier']}", 0) + 1
    return {k: got.get(k, 0) + up.get(k, 0) for k in {*got, *up}}


@pytest.mark.parametrize("what", ["place", "upgrade", "down"])
@pytest.mark.parametrize("point", ["APPLIED", "WRITTEN", "SAVED", "DONE"])
def test_kill_9_in_the_middle(qol, three, crew, what, point):
    a, _, _ = three
    if what != "place":
        t, _ = put_up(qol, a)
        for k, m in PRICE[1].items():
            give(qol, A, k, m)
    else:
        qol.scene.clear_inv(A)
        give(qol, A, 0)
        qol.con.run(f"execute in minecraft:overworld run tp {A} {X + 0.5} {GROUND} {Z - 3.5} 0 20")
        time.sleep(0.4)
    if what != "place":
        lit(qol)                                        # (beside power its blocks change as soon as nothing holds them)
        wait(lambda: tvs(qol)[0]["powered"], "it has power")
    qol.con.run("save-all flush", expect="Saved the game")
    was = everything(qol)
    qol.con.test("state", "tv-crash", point)
    mark = qol.con.mark
    if what == "place":
        a.click_block(X, GROUND - 1, Z)
    else:
        qol.con.run(f"smppolish test state {uuid.uuid4().hex[:10]} tv-{what} {A} {t['id']}")
    wait(lambda: [e for e in qol.con.logs("SMPTV", mark) if e.get("event") == "crash-point"], f"{point} was never reached", 20)
    qol.restart_server(hard=True)
    for name in (A, B, C):
        crew[name].c.close()
        crew[name] = Viewer(qol, name)
    tp(qol, A, X, Z - 4, facing=(X, GROUND, Z))
    time.sleep(7)                                       # (two rounds of handing over and checking)
    now = everything(qol)
    grown = {k: v for k, v in {**{k: was[k] - PRICE[1].get(k, 0) for k in was if k != "tv0"}, "tv1": 1}.items() if v} if what == "upgrade" else None
    assert now in ([was, grown] if grown else [was]), (what, point)
    for t in tvs(qol):
        assert t["spot"] and t["cells"] == t["spot"]["w"] * t["spot"]["h"], "the world follows the file"
    if not tvs(qol):
        assert qol.con.count(Box(X - 9, GROUND, Z, X + 9, GROUND + 9, Z), "iron_trapdoor") == 0


HALF = ["at once", "client", "client late", "kill -9", "new one", "from before the marks", "from before the marks, kill -9"]


@pytest.mark.parametrize("how", HALF)
def test_a_tv_that_goes_while_its_chunk_is_not_loaded_leaves_nothing(qol, three, crew, how):
    """The biggest TV, everything around it unloaded, its builder teleports there and takes it down in that moment: the TV was in their hands, and
    all of its 144 blocks stood in the chunk that came a moment later, each worth an iron trapdoor (12-31). Its place is known at once now."""
    a, _, c = three
    x0, z0 = X + 3000, Z + 100 * HALF.index(how)
    z0 -= z0 % 16                                           # (the first row of a chunk: who stands before the TV is in the next one)
    t, said = put_up(qol, a, 4, x=x0, z=z0)
    assert t, said
    west, east = t["spot"]["x"] - t["spot"]["w"] + 1, t["spot"]["x"]
    box = Box(west - 1, GROUND, z0 - 1, east + 1, GROUND + 10, z0 + 1)
    assert qol.con.count(box, "iron_trapdoor") == 144
    if how.startswith("from before"):
        qol.con.test("state", "tv-old")
    n = wait(lambda: tvs(qol)[0]["play"].get("number"), "it has a number", 10)
    there = f"execute in minecraft:overworld run tp {{}} {west + 0.5} {GROUND} {z0 - 1.5} 0 0"

    def loaded(x):
        return qol.con.run(f"execute in minecraft:overworld if loaded {x} {GROUND} {z0}", expect=r"Test (passed|failed)").group(1) == "passed"

    def lying():
        return qol.con.test("state", "tv-ground", west, z0).get("iron_trapdoor", 0)
    for p in (A, B, C):
        tp(qol, p, X, Z - 4)
    qol.scene.clear_inv(A)
    qol.con.run("save-all flush", expect="Saved the game")
    wait(lambda: not loaded(west) and not loaded(east), "all of it is unloaded", 120)
    if how.startswith("client"):
        for i in range(60):                                 # (the page's button, pressed all the time: too far away at first)
            if i == 10:
                qol.con.run(there.format(A))
            if i < 10 or how == "client" or i > 16:
                a.act(n, DOWN)
            time.sleep(0.05)
    else:
        qol.con.run(there.format(A))
        qol.con.run(f"smppolish test state {uuid.uuid4().hex[:10]} tv-down {A} {t['id']}")
    wait(lambda: not tvs(qol), "it is down", 5)
    if how.endswith("kill -9"):
        qol.restart_server(hard=True)
        for name in (A, B, C):
            crew[name].c.close()
            crew[name] = Viewer(qol, name)
        a, c = crew[A], crew[C]
        qol.con.run(there.format(A))
    wait(lambda: loaded(west) and loaded(east), "its chunk is there", 20)
    if how == "new one":                                    # within the same minute: it is a TV like any other, whole over the next looks
        time.sleep(0.5)
        t, said = put_up(qol, a, 4, x=x0, z=z0)
        assert t, said
        time.sleep(125)
        assert [x["cells"] for x in tvs(qol)] == [144] and qol.con.count(box, "iron_trapdoor") == 144
        qol.scene.clear_inv(A)
        assert qol.con.test("state", "tv-down", A, t["id"])["ok"]
        assert (qol.con.count(box, "iron_trapdoor"), lying(), held(qol, A)) == (0, 0, {"tv4": 1})
        return
    qol.scene.clear_inv(C)
    qol.scene.give(C, "iron_pickaxe")
    qol.con.run(there.format(C))
    time.sleep(0.7)
    left = qol.con.count(box, "iron_trapdoor")
    c.hit((west, GROUND, z0), 3)
    c.dig(west, GROUND, z0, what=STOP)
    time.sleep(1.5)
    print("TVHALF", how, "west", west, "z", z0, "blocks left", left, qol.con.count(box, "iron_trapdoor"), "iron on the ground", lying(), "C", held(qol, C), "A", held(qol, A), flush=True)
    assert (left, qol.con.count(box, "iron_trapdoor"), lying(), held(qol, C).get("iron_trapdoor", 0), held(qol, A)) == (0, 0, 0, 0, {"tv4": 1})


CELL = "iron_trapdoor[open=true,powered=false,facing=north]"


def three_by_two(qol, x=X, z=Z):
    return qol.con.count(Box(x - 1, GROUND, z, x + 1, GROUND + 1, z), "iron_trapdoor")


def again(qol, crew, **how):
    qol.restart_server(**how)
    for name in (A, B, C):
        crew[name].c.close()
        crew[name] = Viewer(qol, name)
    tp(qol, A, X, Z - 4, facing=(X, GROUND, Z))
    time.sleep(4)


@pytest.mark.parametrize("marks", [True, False], ids=["marked", "from-before-the-marks"])
def test_only_blocks_of_a_tv_that_stood_there_are_ever_taken_away(qol, three, crew, marks):
    """The server died after a TV was taken down and before the world was saved: its blocks are back without a TV, and go. The same block
    anywhere else (WorldEdit, an imported map) is somebody's build: never touched. While TVs are off nothing is touched at all."""
    a, _, _ = three
    t, _ = put_up(qol, a)
    if not marks:
        qol.con.test("state", "tv-old")
    far, close = Z + 11, Z + 9
    qol.scene.fill(X - 9, GROUND, far, X - 7, GROUND + 1, far, CELL)      # nobody's TV ever stood here
    qol.scene.fill(X + 5, GROUND, close, X + 7, GROUND + 1, close, CELL)  # ... nor here, in the same chunk
    qol.con.run("save-all flush", expect="Saved the game")
    assert qol.con.test("state", "tv-down", A, t["id"])["ok"]
    with qol.override({"tvs.enabled": False}):
        again(qol, crew, hard=True)
        assert tvs(qol) == []
        assert (three_by_two(qol), three_by_two(qol, X - 8, far), three_by_two(qol, X + 6, close)) == (6, 6, 6), "off: nothing is touched"
    again(qol, crew)
    wait(lambda: three_by_two(qol) == 0, "what was left of the TV is gone", 10)
    assert (three_by_two(qol, X - 8, far), three_by_two(qol, X + 6, close)) == (6, 6), "somebody's build stays"


@pytest.mark.parametrize("hard", [False, True], ids=["restart", "kill -9"])
def test_what_is_pasted_on_an_old_tvs_place_outlasts_a_restart(qol, three, crew, hard):
    """A schematic with open iron trapdoors where a TV stood a minute ago, and a player's own beside it that a lever holds open."""
    a, b, _ = three
    for x in (X, X + 6):
        t, said = put_up(qol, a, x=x)
        assert t, said
    qol.con.run("save-all flush", expect="Saved the game")
    for t in tvs(qol):
        assert qol.con.test("state", "tv-down", A, t["id"])["ok"]
    qol.scene.fill(X - 1, GROUND, Z, X + 1, GROUND + 1, Z, CELL)
    qol.scene.set(X + 6, GROUND, Z + 1, "lever[face=floor,facing=north,powered=true]")
    qol.scene.clear_inv(B)
    qol.scene.give(B, "iron_trapdoor", 1)
    tp(qol, B, X + 6, Z - 2, facing=(X + 6, GROUND - 1, Z))
    time.sleep(0.4)
    b.click_block(X + 6, GROUND - 1, Z)
    wait(lambda: three_by_two(qol, X + 6) == 1, "B's own stands")
    qol.con.run("save-all flush", expect="Saved the game")
    again(qol, crew, hard=hard)
    end = time.time() + 70                              # (one check at least)
    while time.time() < end:
        assert (three_by_two(qol), three_by_two(qol, X + 6)) == (6, 1)
        time.sleep(2)


@pytest.mark.parametrize("marks", [True, False], ids=["marked", "from-before-the-marks"])
def test_a_crash_in_a_take_down_and_then_a_full_disk_give_no_iron(qol, three, crew, marks):
    """B34: the server dies when the TV is back in its builder's hands and before the file is tidied up, and at the next start tvs.yml can't be
    written. The world still has the blocks. Whoever mines one gets nothing, and they go."""
    a, _, _ = three
    t, _ = put_up(qol, a)
    if not marks:
        qol.con.test("state", "tv-old")
    qol.con.run("save-all flush", expect="Saved the game")
    qol.con.test("state", "tv-crash", "SAVED")
    mark = qol.con.mark
    qol.con.run(f"smppolish test state {uuid.uuid4().hex[:10]} tv-down {A} {t['id']}")
    wait(lambda: [e for e in qol.con.logs("SMPTV", mark) if e.get("event") == "crash-point"], "SAVED was never reached", 20)
    blocks = []

    def full(folder):
        f, = folder.glob("plugins/*/tvs.yml")
        blocks.append(f.with_name("tvs.yml.tmp"))
        blocks[0].mkdir()                               # (the file written first can't be made)
    try:
        qol.restart_server(hard=True, between=full)
        for name in (A, B, C):
            crew[name].c.close()
            crew[name] = Viewer(qol, name)
        assert tvs(qol) == [] and held(qol, A).get("tv0") == 1
        qol.scene.clear_inv(C)
        qol.scene.give(C, "iron_pickaxe")
        tp(qol, C, X, Z - 2, facing=(X, GROUND, Z))
        time.sleep(0.7)
        crew[C].hit((X, GROUND, Z), 3)
        crew[C].dig(X, GROUND, Z, what=STOP)
        time.sleep(1.5)
        assert iron(qol, A, C) == 0
        wait(lambda: three_by_two(qol) == 0, "its blocks go", 70)
        assert iron(qol, A, C) == 0
    finally:
        blocks[0].rmdir()


def test_a_record_nobody_can_read_costs_no_tv_and_pays_no_iron(qol, three, crew):
    """tvs.yml is damaged: TVs are off, and nobody knows whose blocks those are. They can't be mined, blown up or switched by redstone, and
    whoever tries is told why. With the file back every TV is there again."""
    a, _, _ = three
    put_up(qol, a)
    lit(qol)
    wait(lambda: tvs(qol)[0]["powered"], "it has power")
    kept = {}

    def damage(folder):
        f, = folder.glob("plugins/*/tvs.yml")
        kept[f] = f.read_bytes()
        f.write_text("tvs: [this: is, no {yaml")

    def mend(_):
        for f, was in kept.items():
            f.write_bytes(was)

    def again(change):
        qol.restart_server(between=change)
        for name in (A, B, C):
            crew[name].c.close()
            crew[name] = Viewer(qol, name)
        tp(qol, A, X + 6, Z - 4, facing=(X, GROUND, Z))
        time.sleep(4)

    try:
        again(damage)
        assert tvs(qol) == []
        mark = qol.con.mark
        mine_it(qol, crew[C])
        qol.scene.set(X + 2, GROUND, Z, "redstone_block")
        qol.con.run(f"summon tnt {X + 0.5} {GROUND} {Z - 1.5} {{fuse:1}}")
        time.sleep(2)
        # (the crater: bare clients don't fall, and the server would throw them out for flying)
        qol.scene.fill(X - 9, GROUND - 4, Z - 9, X + 9, GROUND - 2, Z - 1, "dirt")
        qol.scene.fill(X - 9, GROUND - 1, Z - 9, X + 9, GROUND - 1, Z - 1, "grass_block")
        assert "tv-unreadable" in [m["key"] for m in qol.con.logs("SMPMSG", mark) if m["to"] == C]
        assert (screens(qol), iron(qol, A, C)) == (6, 0)
    finally:
        again(mend)
    t, = tvs(qol)
    assert (t["cells"], screens(qol), held(qol, A).get("tv0", 0)) == (6, 6, 0)


# ------------------------------------------------------------------ cost

def test_what_it_costs(qol, three):
    """The network tick (4 a second) with a full house: three TVs running, three players, everything changing."""
    a, b, c = three
    for x in (X - 10, X - 4, X + 3):
        put_up(qol, a, x=x)
        lit(qol, x=x)
    wait(lambda: sum(t["powered"] for t in tvs(qol)) == 3, "all three run")
    for i, t in enumerate(tvs(qol)):
        a.link(t["play"]["number"], f"https://youtu.be/{(V1, V2, V3)[i]}")
    wait(lambda: all(t["play"]["video"] for t in tvs(qol)), "all three play")
    qol.con.test("state", "tv-cost")
    for i in range(40):
        for t in tvs(qol):
            b.act(t["play"]["number"], PAUSE if i % 2 else PLAY)
        time.sleep(0.25)
    r = qol.con.test("state", "tv-cost")
    print("TVCOST", {k: r[k] for k in ("ticks", "avgUs", "worstUs")}, "load", os.getloadavg())
    assert r["avgUs"] < 1000, r
