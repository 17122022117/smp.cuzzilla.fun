"""The lucky block reel (docs/LUCKY-PLAN.md § The reel), the server's half: one block is one result, whatever happens.

The openers are raw protocol clients that speak smp:qol 11 like the overlay does, so what a client learns, and when, is read
off the wire; and the items are counted before and after in every case (`ledger`: the ground, every container and every
online player). What the strip looks like is in test_reel_client.py.
"""
import re
import struct
import time

import pytest

from mcclient import McClient, Reader
from qol_fixtures import GROUND, WORLD, Box

X, Z = 4200, 1500
A, B = "reel_a", "reel_b"
REST, ROLL = 0.5, 6.0                # it stands still, then it rolls
SECONDS = REST + ROLL
COUNT, LAND = 38, 34
TIERS = ["trap", "common", "uncommon", "rare", "epic", "jackpot"]


def wait(cond, what, timeout=10.0):
    end = time.time() + timeout
    while not (v := cond()):
        assert time.time() < end, what() if callable(what) else what
        time.sleep(0.05)
    return v


def utf(r):
    return r.take(r.unpack(">H")[0]).decode()


def item(r):
    tier, name, model, glint = r.unpack(">b")[0], utf(r), utf(r), r.unpack(">b")[0]
    return TIERS[tier], name, model, glint


class Opener:
    last = 0.0

    def __init__(self, qol, name, watch=True, host="127.0.0.1"):
        self.qol, self.name = qol, name
        time.sleep(max(0, Opener.last + 2.5 - time.time()))       # (Velocity: one login a second from one address)
        Opener.last = time.time()
        self.c = McClient(qol.stack.ports["velocity"], name, ("smp:qol",), host)
        assert self.c.loaded.wait(60), f"{name}: {self.c.kicked}"
        time.sleep(0.5)
        self.c.plugin("smp:qol", struct.pack(">Bi", 0, 1))
        if watch is not None:
            self.watch(watch)

    def watch(self, on):
        self.c.plugin("smp:qol", bytes([11, 1, int(on)]))
        time.sleep(0.2)

    def skip(self, show):
        self.c.plugin("smp:qol", struct.pack(">bbi", 11, 0, show))

    def messages(self, op, since=0.0):
        """Every message of that kind: (time, what's in it)."""
        out = []
        for t, ch, d in list(self.c.payloads):
            if ch != "smp:qol" or t < since or d[:2] != bytes([11, op]):
                continue
            r = Reader(d[2:])
            m = {"show": r.unpack(">i")[0]}
            if op == 0:
                m["ms"], m["count"], m["start"], m["land"], m["rest"], m["slack"], m["power"], n = r.unpack(">iBBBHHHB")
                m["items"] = [item(r) for _ in range(n)]
            elif op == 1:
                m["from"], n = r.unpack(">BB")
                m["items"] = [item(r) for _ in range(n)]
            else:
                m["item"], m["tier"], m["name"] = item(r), utf(r), utf(r)
            assert r.rest() == b""
            out.append((t, m))
        return out

    def started(self, since):
        return wait(lambda: self.messages(0, since), "the strip starts")[0]


@pytest.fixture(scope="module")
def nets(qol):
    qol.park_all()
    n = {}
    yield n
    for x in n.values():
        x.c.close()
    time.sleep(1)


def there(qol, nets, name, watch=True):
    """That player, online with a fresh connection if theirs is gone."""
    if name not in nets or nets[name].c.closed:
        nets[name] = Opener(qol, name, watch)
    else:
        nets[name].watch(watch)
    return nets[name]


def drop(nets):
    """After a restart: these clients come back through the waiting room, but say hello only once in their life."""
    for n in nets.values():
        n.c.close()


_site = [0]


@pytest.fixture
def place(qol, nets):
    """A clean spot with a lucky block (and a second one 3 south); returns a function that puts a player beside it."""
    con = qol.con
    con.test("reset", "lucky")
    _site[0] += 1
    bx, bz = X + 48 * _site[0], Z
    qol.scene.clear_area(bx, bz, r=12)
    qol.scene.fill(bx - 12, GROUND - 1, bz - 12, bx + 12, GROUND - 1, bz + 12, "bedrock")
    for dz in (0, 3):
        con.test("state", "lucky-place", f"{bx} {GROUND} {bz + dz}")

    class Place:
        x, y, z = bx, GROUND, bz
        box = Box(bx - 12, GROUND - 3, bz - 12, bx + 12, GROUND + 12, bz + 12)

        @staticmethod
        def stand(name, dz=0):
            c = qol.con
            if c.player(name).get("dead"):
                c.test("state", "respawn", name)
            c.run(f"gamemode survival {name}")
            c.run(f"effect clear {name}")
            qol.scene.clear_inv(name)
            c.food(name, 20)
            c.run(f"execute in minecraft:overworld run tp {name} {bx - 2}.5 {GROUND} {bz + dz}.5")
            time.sleep(0.5)

        @staticmethod
        def open(name, pick, dz=0):
            qol.con.test("state", "lucky-next", pick)
            mark, t = qol.con.mark, time.time()
            r = qol.con.test("break", name, bx, GROUND, bz + dz)
            assert r["broke"] and r["before"] == "yellow_wool", r
            return mark, t
    yield Place
    qol.con.run("kill @e[type=minecraft:tnt]")
    qol.con.run(f"kill @e[type=item,x={bx - 12},y={GROUND - 4},z={bz - 12},dx=24,dy=20,dz=24]")
    qol.con.test("reset", "lucky")


def lucky(qol):
    return qol.con.test("state", "lucky")


def events(qol, mark, kind, who=None):
    return [l for l in qol.con.logs("SMPLUCKY", mark) if l["event"] == kind and who in (None, l["player"])]


def opened(qol, mark, who, timeout=12):
    return wait(lambda: events(qol, mark, "opened", who), lambda: f"never opened: {qol.con.logs('SMPLUCKY', mark)}", timeout)[0]


def stock(qol, place):
    """Every item in the region and on every online player."""
    return qol.ledger(place.box).totals()


def diamonds(o):
    assert o["outcome"] == "diamonds", o
    return int("".join(ch for ch in o["detail"] if ch.isdigit()))


def owes_diamonds(qol, who):
    """The one debt there is, down to how many: {n} (empty = something else)."""
    m = [re.fullmatch(rf"{who} diamonds:(\d+) due", o) for o in lucky(qol)["owed"]]
    return m[0][1] if len(m) == 1 and m[0] else ""


def paid_once(qol, place, mark, who, before):
    """Exactly the logged number of diamonds came into the world, by one payment, and nothing is owed any more."""
    o = opened(qol, mark, who)
    time.sleep(2.5)                                       # anything paid a second time would be here by now
    assert len(events(qol, mark, "opened", who)) == 1, "paid twice"
    d = qol.ledger(place.box).diff(before, stock(qol, place))
    assert d == {"diamond": diamonds(o)} and 10 <= d["diamond"] <= 16, (d, o)
    st = lucky(qol)
    assert st["owed"] == [] and st["spinning"] == 0 and st["tally"][who]["opened"] == 1, st
    return o


# ------------------------------------------------------------------ what the client is told, and when

@pytest.mark.parametrize("pick, tier, picture", [("diamonds", "rare", "diamond"), ("totem", "jackpot", "totem_of_undying"), ("guns:ammo", "uncommon", None)])
def test_the_strip_is_filler_until_shortly_before_the_result(qol, nets, place, pick, tier, picture):
    a = there(qol, nets, A)
    place.stand(A)
    before = stock(qol, place)
    mark, t0 = place.open(A, pick)
    t, s = a.started(t0)
    assert (s["ms"], s["rest"], s["count"], s["start"], s["land"], s["power"]) == (ROLL * 1000, REST * 1000, COUNT, 3, LAND, 245) and 100 <= s["slack"] <= 900, s
    assert len(s["items"]) == LAND, "everything before the result, and only that"
    assert all((name == "") == (which == "jackpot") for which, name, _, _ in s["items"]), "gold is one plain emblem on the strip"
    time.sleep(1.5)
    assert not a.messages(1, t0) and not a.messages(2, t0), "the result is not on the client in the first part"
    t1, more = wait(lambda: a.messages(1, t0), "the last items")[0]
    assert more["from"] == LAND and len(more["items"]) == COUNT - LAND and more["items"][0][0] == tier
    assert more["items"][0][1] == ("" if tier == "jackpot" else picture or more["items"][0][1])
    assert 2.8 < t1 - t < 4.1, f"sent {t1 - t:.2f} s in: 0.4 s before it can roll into view"
    assert stock(qol, place) == before, "nothing is handed out before the reveal"
    t2, end = wait(lambda: a.messages(2, t0), "the reveal")[0]
    assert SECONDS - 0.15 < t2 - t < SECONDS + 0.5, t2 - t
    assert end["item"][0] == tier and end["tier"] == tier.upper() and end["name"] and (not picture or end["item"][1] == picture), end
    o = opened(qol, mark, A)
    assert o["tier"] == tier
    # everyone else: the block spins for as long, with the ticks and the bell it always had
    spin = events(qol, mark, "spin")
    assert spin[-1]["tick"] >= 120 and spin[-1]["sound"].endswith("bell") and spin[-1]["tier"] == tier, spin[-1]


def test_a_client_without_the_strip_opens_as_before(qol, nets, place):
    a = there(qol, nets, A, watch=False)
    place.stand(A)
    before = stock(qol, place)
    mark, t0 = place.open(A, "diamonds")
    o = opened(qol, mark, A)
    assert events(qol, mark, "spin")[-1]["tick"] <= 36
    assert not a.messages(0, t0) and not a.messages(1, t0) and not a.messages(2, t0)
    paid_once(qol, place, mark, A, before)
    assert o["outcome"] == "diamonds"


def test_the_switch_on_the_server_turns_it_off_for_everyone(qol, nets, place):
    a = there(qol, nets, A)
    place.stand(A)
    with qol.override({"lucky-blocks.reel": False}):
        mark, t0 = place.open(A, "coal")
        opened(qol, mark, A)
        assert not a.messages(0, t0) and events(qol, mark, "spin")[-1]["tick"] <= 36


# ------------------------------------------------------------------ skipping

def test_skipping_shows_the_same_result_at_once_and_only_your_own(qol, nets, place):
    a, b = there(qol, nets, A), there(qol, nets, B)
    place.stand(A)
    place.stand(B, 6)
    before = stock(qol, place)
    mark, t0 = place.open(A, "diamonds")
    t, s = a.started(t0)
    b.skip(s["show"])                                    # somebody else's, with the right number
    a.skip(s["show"] + 1)                                # a number that isn't running
    a.c.plugin("smp:qol", b"\x0b\x00\x00")               # cut off
    a.c.plugin("smp:qol", b"\x0b\x07")                   # no such message
    a.c.plugin("smp:qol", b"\x0b")
    time.sleep(0.8)
    assert not a.messages(2, t0) and lucky(qol)["spinning"] == 1 and not a.c.closed
    asked = time.time()
    for _ in range(4):
        a.skip(s["show"])
    t2, end = wait(lambda: a.messages(2, t0), "the reveal")[0]
    assert t2 - asked < 0.6 and end["item"][1] == "diamond"
    paid_once(qol, place, mark, A, before)
    assert len(a.messages(2, t0)) == 1


# ------------------------------------------------------------------ leaving, dying, switching: paid once, never lost

def test_leaving_mid_reel_makes_the_loot_wait_for_the_opener(qol, nets, place):
    a, b = there(qol, nets, A), there(qol, nets, B)
    place.stand(A)
    place.stand(B, 6)
    before = stock(qol, place)
    mark, t0 = place.open(A, "diamonds")
    a.started(t0)
    time.sleep(1)
    a.c.close()
    time.sleep(SECONDS + 1)
    assert not events(qol, mark, "opened") and owes_diamonds(qol, A), lucky(qol)
    assert stock(qol, place) == before, "nothing lies around for others in the meantime"
    a = there(qol, nets, A)
    o = paid_once(qol, place, mark, A, before)
    assert abs(o["x"] - place.x) <= 4 and abs(o["z"] - place.z) <= 4, "beside the opener, who came back where they left"
    assert "lucky-waited" in [m["key"] for m in qol.con.logs("SMPMSG", mark) if m["to"] == A]
    a.c.close()                                          # and once more through the door: nothing comes again
    time.sleep(1)
    there(qol, nets, A)
    time.sleep(4)
    assert len(events(qol, mark, "opened", A)) == 1
    assert qol.ledger(place.box).diff(before, stock(qol, place)) == {"diamond": diamonds(o)}


def test_going_to_another_server_mid_reel(qol, nets, place):
    if getattr(qol.stack, "kitpvp", None) is None:
        pytest.skip("no arena in this run")
    a = there(qol, nets, A)
    time.sleep(12)                                       # (smp-return refuses a newer tab right after a join)
    place.stand(A)
    before = stock(qol, place)
    mark, t0 = place.open(A, "diamonds")
    a.started(t0)
    arena = Opener(qol, A, watch=None, host="kitpvp.arena")   # the arena's page: a new session of the same player
    time.sleep(SECONDS)
    assert not events(qol, mark, "opened") and owes_diamonds(qol, A), lucky(qol)
    arena.c.close()
    a.c.close()
    time.sleep(1)
    there(qol, nets, A)
    paid_once(qol, place, mark, A, before)


def test_dying_mid_reel_pays_after_the_respawn(qol, nets, place):
    a = there(qol, nets, A)
    place.stand(A)
    before = stock(qol, place)
    mark, t0 = place.open(A, "diamonds")
    a.started(t0)
    time.sleep(0.5)
    qol.con.run(f"kill {A}")
    wait(lambda: a.messages(2, t0), "the strip ends as always")
    time.sleep(1.5)
    assert not events(qol, mark, "opened") and owes_diamonds(qol, A), lucky(qol)
    qol.con.test("state", "respawn", A)
    o = opened(qol, mark, A)
    # at the spawn, out of the counted region: come back with what they picked up, count the rest there
    time.sleep(2.5)
    assert len(events(qol, mark, "opened", A)) == 1
    near = Box(o["x"] - 6, o["y"] - 6, o["z"] - 6, o["x"] + 6, o["y"] + 6, o["z"] + 6)
    here = {k: v for k, v in qol.ledger(near).totals().items() if k == "diamond"}
    assert here.get("diamond", 0) - before.get("diamond", 0) == diamonds(o), (here, o)
    assert lucky(qol)["owed"] == []
    qol.con.run(f"kill @e[type=item,x={o['x'] - 6},y={o['y'] - 6},z={o['z'] - 6},dx=12,dy=12,dz=12]")


# ------------------------------------------------------------------ the server goes away

def test_a_server_stop_mid_reel(qol, nets, place):
    a = there(qol, nets, A)
    place.stand(A)
    before = stock(qol, place)
    _, t0 = place.open(A, "diamonds")
    a.started(t0)
    time.sleep(1)
    qol.restart_server()
    drop(nets)
    time.sleep(1)
    mark = 0                                             # a new console: everything since the start
    there(qol, nets, A)
    paid_once(qol, place, mark, A, before)
    st = [b for b in lucky(qol)["blocks"] if b["x"] == place.x]
    assert [b["z"] for b in st] == [place.z + 3], f"only the unopened one is left: {st}"


def test_a_debt_from_before_the_details_still_pays(qol, nets, place):
    """The first version of the reel only owed "tool"; it still pays one of the four, and says which."""
    a = there(qol, nets, A)
    place.stand(A)
    before = stock(qol, place)
    _, t0 = place.open(A, "tool:diamond_shovel")
    a.started(t0)
    a.c.close()
    time.sleep(SECONDS + 1)
    assert lucky(qol)["owed"] == [f"{A} tool:diamond_shovel due"]
    changed = []

    def older(server):
        f = next(server.glob("plugins/*/lucky.yml"))
        text = f.read_text()
        changed.append(text.count("tool:diamond_shovel"))
        f.write_text(text.replace("tool:diamond_shovel", "tool"))
    qol.restart_server(between=older)
    drop(nets)
    time.sleep(1)
    assert changed == [1] and lucky(qol)["owed"] == [f"{A} tool due"]
    there(qol, nets, A)
    o = opened(qol, 0, A)
    time.sleep(1)
    got = qol.ledger(place.box).diff(before, stock(qol, place))
    assert o["detail"] in TOOLS and got == {o["detail"]: 1, "diamond": 3}, (o, got)
    chat = " ".join(m["plain"] for m in qol.con.logs("SMPMSG", 0) if m["to"] == A and m["key"] == "lucky-tool")
    assert o["detail"].replace("_", " ") in chat, chat


@pytest.mark.parametrize("saved", ["before the break", "after the break"])
def test_a_crash_mid_reel(qol, nets, place, saved):
    """kill -9. The world is as old as its last save, lucky.yml as new as the break. Saved before: the block is back, and is
    the one result there is. Saved after: the block is gone, its result is owed."""
    a = there(qol, nets, A)
    place.stand(A)
    before = stock(qol, place)
    qol.con.run("save-all flush", expect=r"(?i)saved")
    _, t0 = place.open(A, "diamonds")
    a.started(t0)
    if saved == "after the break":
        qol.con.run("save-all flush", expect=r"(?i)saved")
    time.sleep(1)
    qol.restart_server(hard=True)
    drop(nets)
    time.sleep(1)
    there(qol, nets, A)
    time.sleep(5)
    block = qol.con.block(place.x, place.y, place.z)["type"]
    if saved == "after the break":
        assert block == "air", block
        paid_once(qol, place, 0, A, before)
        return
    assert block == "yellow_wool", "the world did not roll back (the test's premise)"
    st = lucky(qol)
    assert st["owed"] == [] and not events(qol, 0, "opened"), st
    assert place.z in [b["z"] for b in st["blocks"] if b["x"] == place.x], st["blocks"]
    assert stock(qol, place) == before
    place.stand(A)
    before = stock(qol, place)
    mark, _ = place.open(A, "diamonds")
    paid_once(qol, place, mark, A, before)


# ------------------------------------------------------------------ a trap can't be read off the wire and dodged

def test_a_trap_waits_for_whoever_leaves_or_hops_into_a_boat(qol, nets, place):
    a = there(qol, nets, A)
    place.stand(A)
    qol.con.run(f"effect give {A} resistance 120 4 true")
    mark, t0 = place.open(A, "zombies")
    wait(lambda: a.messages(1, t0), "the client can see it coming")
    a.c.close()                                          # ... and pulls the plug
    time.sleep(SECONDS)
    assert lucky(qol)["owed"] == [f"{A} zombies due"] and lucky(qol)["mobs"] == []
    there(qol, nets, A)
    qol.con.run(f"summon oak_boat {place.x - 5} {GROUND} {place.z}.5 {{Tags:[\"reel\"]}}")
    qol.con.run(f"ride {A} mount @e[tag=reel,limit=1]")     # back, and straight into a boat
    time.sleep(5)
    assert not events(qol, mark, "opened"), "it waits"
    qol.con.run(f"ride {A} dismount")
    assert opened(qol, mark, A)["outcome"] == "zombies"
    mobs = lucky(qol)["mobs"]
    assert len(mobs) == 3 and all(m["type"] == "zombie" for m in mobs), mobs
    qol.con.run("kill @e[tag=reel]")
    qol.con.run("kill @e[type=minecraft:zombie]")


def test_a_trap_springs_after_the_reveal(qol, nets, place):
    a = there(qol, nets, A)
    place.stand(A)
    mark, t0 = place.open(A, "blind")
    t2, _ = wait(lambda: a.messages(2, t0), "the reveal")[0]
    assert not events(qol, mark, "opened"), "a moment to read it"
    opened(qol, mark, A)
    assert 0.35 < time.time() - t2 < 1.2


# ------------------------------------------------------------------ busy moments

def test_one_at_a_time_and_two_players_at_once(qol, nets, place):
    a, b = there(qol, nets, A), there(qol, nets, B)
    place.stand(A)
    place.stand(B, 3)
    qol.con.test("state", "lucky-place", f"{place.x} {GROUND} {place.z - 3}")
    before = stock(qol, place)
    mark, t0 = place.open(A, "diamonds")
    place.open(B, "pearls", 3)
    qol.con.clock(11)                                    # past the 10 s between two: the first still isn't done
    r = qol.con.test("break", A, place.x, GROUND, place.z - 3)
    assert not r["broke"] and "lucky-block-owed" in [m["key"] for m in qol.con.logs("SMPMSG", mark) if m["to"] == A], r
    assert qol.con.block(place.x, GROUND, place.z - 3)["type"] == "yellow_wool"
    sa, sb = a.started(t0)[1], b.started(t0)[1]
    assert sa["show"] != sb["show"] and len(a.messages(0, t0)) == len(b.messages(0, t0)) == 1, "everyone their own strip"
    assert sa["items"] != sb["items"]
    da, pb = opened(qol, mark, A), opened(qol, mark, B)
    assert (da["outcome"], pb["outcome"]) == ("diamonds", "pearls")
    assert a.messages(2, t0)[0][1]["item"][1] == "diamond" and b.messages(2, t0)[0][1]["item"][1] == "ender_pearl"
    mark2, t1 = place.open(A, "coal", -3)                # and right after it the next one
    assert opened(qol, mark2, A)["outcome"] == "coal" and len(a.messages(0, t1)) == 1
    time.sleep(1)
    d = qol.ledger(place.box).diff(before, stock(qol, place))
    assert d.pop("diamond") == diamonds(da) and d.pop("coal") == 2, d
    assert 6 <= d.pop("ender_pearl") <= 10 and 4 <= d.pop("golden_apple") <= 6 and not d, d


def test_a_full_inventory_leaves_the_loot_on_the_ground(qol, nets, place):
    there(qol, nets, A)
    place.stand(A)
    for i in range(27):
        qol.con.run(f"item replace entity {A} inventory.{i} with cobblestone 64")
    for i in range(9):
        qol.con.run(f"item replace entity {A} hotbar.{i} with cobblestone 64")
    before = stock(qol, place)
    mark, _ = place.open(A, "diamonds")
    paid_once(qol, place, mark, A, before)
    assert not any(v["type"] == "diamond" for v in qol.con.inv(A)["slots"].values())
    qol.scene.clear_inv(A)


def test_walking_off_brings_the_loot_along(qol, nets, place):
    a = there(qol, nets, A)
    place.stand(A)
    before = stock(qol, place)
    mark, t0 = place.open(A, "diamonds")
    a.started(t0)
    fx = place.x - 20 * 16                               # out of sight of the block
    qol.scene.clear_area(fx, Z, r=8)
    qol.scene.fill(fx - 6, GROUND - 1, Z - 6, fx + 6, GROUND - 1, Z + 6, "bedrock")
    qol.con.run(f"tp {A} {fx}.5 {GROUND} {Z}.5")
    o = opened(qol, mark, A)
    assert abs(o["x"] - fx) <= 2, o
    qol.con.run(f"tp {A} {place.x - 2}.5 {GROUND} {place.z}.5")
    time.sleep(1)
    far = qol.ledger(Box(fx - 8, GROUND - 3, Z - 8, fx + 8, GROUND + 8, Z + 8)).totals()
    got = far.get("diamond", 0)                          # (the region there plus the player, wherever they are)
    assert got - before.get("diamond", 0) == diamonds(o), far
    qol.con.run(f"kill @e[type=item,x={fx - 8},y={GROUND - 3},z={Z - 8},dx=16,dy=10,dz=16]")


def test_nothing_holds_the_opener_while_it_rolls(qol, nets, place):
    """They can walk, get hurt and fight; being hit changes nothing about the strip."""
    a, b = there(qol, nets, A), there(qol, nets, B)
    place.stand(A)
    place.stand(B, 1)
    before = stock(qol, place)
    mark, t0 = place.open(A, "diamonds")
    t, _ = a.started(t0)
    full = qol.con.player(A)["health"]
    qol.con.run(f"damage {A} 4 minecraft:player_attack by {B}")
    a.c.move(place.x - 3.5, GROUND, place.z + 0.5)
    time.sleep(0.6)
    me = qol.con.player(A)
    assert me["health"] < full and me["x"] < place.x - 2.5, me
    qol.con.run(f"damage {B} 4 minecraft:player_attack by {A}")
    time.sleep(0.3)
    assert qol.con.player(B)["health"] < 20
    t2, _ = wait(lambda: a.messages(2, t0), "the reveal")[0]
    assert SECONDS - 0.15 < t2 - t < SECONDS + 0.5
    paid_once(qol, place, mark, A, before)


# ------------------------------------------------------------------ the card tells the truth

TOOLS = {"diamond_pickaxe", "diamond_axe", "diamond_shovel", "diamond_sword"}
EVERY = ["metals", "food", "diamonds", "books", "pearls", "discs", "tool:diamond_axe", "tool:diamond_shovel", "tool:diamond_sword", "tool:diamond_pickaxe",
         "tool", "guns:parts", "guns:ammo", "guns:grenades", "cars:part", "cars:wheels", "cars:service", "gadget:glider", "gadget:radio",
         "gadget:elevators", "sheep", "confetti", "dead-bush", "netherite", "totem", "loader",
         "coal", "zombies", "blind", "launch", "creeper", "lava", "cage", "pit", "tnt"]


@pytest.mark.parametrize("pick", EVERY)
def test_tile_card_chat_and_payout_are_the_same_thing(qol, nets, place, pick):
    """The epic card showed a pickaxe while the payout picked one of four tools (review 2026-12-27). Everything that is
    rolled is rolled with the result, so the tile, the card, the line in chat and what lands on the ground agree."""
    a = there(qol, nets, A)
    place.stand(A)
    qol.con.run(f"effect give {A} resistance 60 4 true")
    mark, t0 = place.open(A, pick)
    a.started(t0)
    _, more = wait(lambda: a.messages(1, t0), "the result's tile")[0]
    tile = more["items"][0]
    _, end = wait(lambda: a.messages(2, t0), "the card")[0]
    card, name = end["item"], end["name"]
    o = opened(qol, mark, A)
    if tile[0] == "jackpot":
        assert tile[1] == "" and card[1], "gold is the star until the card"
    else:
        assert tile == card, (tile, card)
    time.sleep(0.6)
    got = qol.con.test("state", "lucky-around", f"{place.x} {GROUND} {place.z} 6 {A}")
    items = dict(got["items"])
    for k, v in got["inv"].items():
        items[k] = items.get(k, 0) + v
    chat = " ".join(m["plain"] for m in qol.con.logs("SMPMSG", mark) if m["to"] == A and m["key"].startswith("lucky-")
                    and not m["key"].startswith("lucky-announce"))
    oid = pick.split(":")[0]
    told = (card, name, chat, o["detail"], items)
    if TIERS.index(tile[0]) and oid not in ("sheep", "confetti", "dead-bush"):
        assert card[1] in items, f"the card shows something that wasn't paid: {told}"
    if oid == "tool":
        tool = (TOOLS & set(items)).pop()
        assert o["detail"] == tool == card[1] and (":" not in pick or tool == pick.split(":")[1]), told
        assert tool.replace("_", " ") in name and tool.replace("_", " ") in chat, told
    if oid in ("metals", "food", "diamonds", "pearls", "netherite"):
        for n in items.values():
            assert str(n) in name.split() and str(n) in chat.split(), told
    if oid == "discs":
        assert sum(items.values()) == 4 and "2" in name, told
    if pick == "guns:ammo":
        assert str(items[card[1]]) in name and name in chat, told
        assert o["detail"].split()[1] in card[2], told
    if pick == "guns:parts":
        assert o["detail"][1] in name and o["detail"][1] in chat, told
    if pick == "guns:grenades":
        assert o["detail"].split(", ")[0].split("_")[0] in card[2], told
    if pick == "cars:part":
        kind, tier = o["detail"].split("_")                # (the tiers share their picture; the name says which)
        assert kind in card[2] and name == f"{kind} (tier {tier[1]})" and name in chat, told
    if tile[0] == "trap":
        assert name.startswith("your diamonds. now "), told
