"""Friends (docs/FRIENDS-BASES-PLAN.md § 1-2), the server's half: requests, positions, no friendly fire, elevators, pings.

The players are raw protocol clients (mcclient): what the server sends each of them is read off the wire, so "a hidden
friend's position never leaves the server" is checked on the bytes, not on a picture. The Friends page and the heads on
the maps are in test_friends_client.py.
"""
import struct
import time
import uuid

import pytest

from mcclient import SB, McClient, offline_uuid, varint
from qol_fixtures import GROUND, HarnessError

X, Z = 900, 300
A, B, C = "friend_a", "friend_b", "stranger_c"
IN, OUT = 9, 8
OPEN, ASK, ACCEPT, DENY, WITHDRAW, END, SWITCH = range(7)
HIDE, FIRE, QUIET = range(3)


def wait(cond, what, timeout=10.0):
    end = time.time() + timeout
    while not (v := cond()):
        assert time.time() < end, what
        time.sleep(0.1)
    return v


class Net:
    """One player: a protocol client that speaks smp:qol."""
    last = 0.0

    def __init__(self, qol, name):
        self.qol, self.name = qol, name
        time.sleep(max(0, Net.last + 2.5 - time.time()))     # (Velocity: one login a second from one address)
        Net.last = time.time()
        self.c = McClient(qol.stack.ports["velocity"], name, ("smp:qol",))
        assert self.c.loaded.wait(60), f"{name}: {self.c.kicked}"
        time.sleep(0.5)
        self.c.plugin("smp:qol", struct.pack(">Bi", 0, 1))
        qol.con.run(f"gamemode survival {name}")

    def send(self, op, body=b""):
        self.c.plugin("smp:qol", bytes([IN, op]) + body)

    def ask(self, name):
        self.send(ASK, struct.pack(">H", len(name)) + name.encode())

    def who(self, op, name):
        self.send(op, offline_uuid(name))

    def flip(self, which, on):
        self.send(SWITCH, bytes([which, int(on)]))

    def click_block(self, x, y, z):
        """use_item_on: a right-click with the main hand on that block's top."""
        pos = (x & 0x3FFFFFF) << 38 | (z & 0x3FFFFFF) << 12 | y & 0xFFF
        self.c.send(SB["use_item_on"], varint(0) + struct.pack(">Q", pos) + varint(1) + struct.pack(">fff??", 0.5, 0.5, 0.5, False, False) + varint(1))

    def got(self, sub, since=0.0):
        return [(t, d[2:]) for t, ch, d in list(self.c.payloads) if ch == "smp:qol" and t >= since and d[:2] == bytes([OUT, sub])]

    def heads(self, since):
        """Every HEADS message since then: a list of {name: (x, y, z, afk)}."""
        out = []
        for _, d in self.got(0, since):
            n, i, m = struct.unpack(">H", d[:2])[0], 2, {}
            for _ in range(n):
                i += 16
                ln = struct.unpack(">H", d[i:i + 2])[0]
                name = d[i + 2:i + 2 + ln].decode()
                i += 2 + ln
                m[name] = struct.unpack(">iiib", d[i:i + 13])
                i += 13
            assert i == len(d)
            out.append(m)
        return out


@pytest.fixture(scope="module")
def nets(qol):
    qol.park_all()
    n = {name: Net(qol, name) for name in (A, B, C)}
    yield n
    for x in n.values():
        x.c.close()
    time.sleep(1)


@pytest.fixture
def three(qol, nets):
    con = qol.con
    for name, n in list(nets.items()):
        if n.c.closed:
            nets[name] = Net(qol, name)
    con.test("reset", "friends")
    con.test("state", "qol-reset")
    qol.scene.clear_area(X, Z, r=10)
    qol.scene.fill(X - 10, GROUND - 1, Z - 10, X + 10, GROUND - 1, Z + 10, "bedrock")   # (over a crater these clients "fly": kicked)
    for i, name in enumerate((A, B, C)):
        if con.player(name).get("dead"):
            con.test("state", "respawn", name)
        con.run(f"gamemode survival {name}")
        con.run(f"effect clear {name}")
        qol.scene.clear_inv(name)
        con.food(name, 20)
        con.run(f"execute in minecraft:overworld run tp {name} {X + 4 * i}.5 {GROUND} {Z}.5")
    time.sleep(0.6)
    yield nets[A], nets[B], nets[C]


def book(qol):
    return qol.con.test("state", "friends")


def lines(qol, mark, player):
    return [m["key"] for m in qol.con.logs("SMPMSG", mark) if m["to"] == player]


def pairs(qol):
    return [sorted(p) for p in book(qol)["pairs"]]


# ------------------------------------------------------------------ asking and answering

def test_ask_accept_and_end(qol, three):
    a, b, c = three
    mark = qol.con.mark
    a.ask(B)
    wait(lambda: book(qol)["requests"] == [[A, B]], "the request waits")
    assert pairs(qol) == [], "nothing without B's yes"
    c.who(ACCEPT, A)                                         # a third player answers for B
    a.who(ACCEPT, B)                                         # ... and the asker for them
    time.sleep(0.5)
    assert pairs(qol) == []
    b.who(ACCEPT, A)
    wait(lambda: pairs(qol) == [[A, B]], "friends")
    assert "friend-request" in lines(qol, mark, B) and "friend-made" in lines(qol, mark, A) and "friend-made" in lines(qol, mark, B)
    assert "hint-friends" in lines(qol, mark, B), "the one-time hint at the first request"
    mark = qol.con.mark
    b.who(END, A)                                            # one of them is enough
    wait(lambda: pairs(qol) == [], "ended")
    wait(lambda: "friend-ended" in lines(qol, mark, A) and "friend-ended" in lines(qol, mark, B), "both see one line")
    qol.brand.assert_ok([m for m in qol.con.logs("SMPMSG", mark) if m["key"].startswith("friend")])


def test_both_sides_at_once(qol, three):
    a, b, _ = three
    a.ask(B)
    b.ask(A)
    wait(lambda: pairs(qol) == [[A, B]] and book(qol)["requests"] == [], "both asked: friends at once")
    mark = qol.con.mark
    a.who(END, B)
    b.who(END, A)
    wait(lambda: pairs(qol) == [], "both ended")
    time.sleep(0.5)
    assert lines(qol, mark, A).count("friend-ended") + lines(qol, mark, B).count("friend-ended") == 2, "ended once, told once each"
    a.ask(B)
    wait(lambda: book(qol)["requests"], "asked again")
    a.who(WITHDRAW, B)
    b.who(ACCEPT, A)
    time.sleep(0.6)
    assert book(qol)["requests"] == []                       # whichever came first: no half state


def test_no_means_a_day_and_requests_expire(qol, three):
    a, b, _ = three
    a.ask(B)
    wait(lambda: book(qol)["requests"], "asked")
    b.who(DENY, A)
    wait(lambda: book(qol)["refused"] == [[A, B]], "refused")
    mark = qol.con.mark
    a.ask(B)
    wait(lambda: "friend-refused" in lines(qol, mark, A), "told how long")
    assert book(qol)["requests"] == [] and "friend-request" not in lines(qol, mark, B)
    qol.con.clock(24 * 3600 + 1)
    a.ask(B)
    wait(lambda: book(qol)["requests"] == [[A, B]], "a day later they may")
    qol.con.clock(7 * 24 * 3600 + 1)
    b.who(ACCEPT, A)
    time.sleep(0.5)
    assert pairs(qol) == [] and book(qol)["requests"] == [], "a request older than 7 days is gone"


def test_what_a_modified_client_can_send_is_bounded(qol, three):
    a, b, _ = three
    con = qol.con
    for hexes in ("09", "0963", "0901", "090100", "0901ffff41", "0902", "0902" + "00" * 15, "0906", "090601", "09060901", "09060002",
                  "0900ff", "0902" + "00" * 17, "0901" + "0020" + "41" * 32):
        r = con.test("state", "qol-raw", A, hexes)
        assert r["thrown"] == "" and r["online"], hexes
    assert pairs(qol) == [] and book(qol)["requests"] == []
    con.test("state", "qol-reset")
    mark = con.mark
    for i in range(12):                                      # ask, take back, ask ...: 5 a minute, and B hears it once
        a.ask(B)
        time.sleep(0.12)
        a.who(WITHDRAW, B)
        time.sleep(0.12)
    assert lines(qol, mark, A).count("friend-asked") <= 5
    assert lines(qol, mark, B).count("friend-request") == 1


def test_a_request_and_an_ending_reach_someone_offline(qol, nets, three):
    a, b, _ = three
    b.c.close()
    wait(lambda: "error" not in str(book(qol)) and _gone(qol, B), "B left")
    a.ask(B)
    wait(lambda: book(qol)["requests"] == [[A, B]], "asked while B is away")
    qol.con.clock(61)
    mark = qol.con.mark
    nets[B] = Net(qol, B)
    wait(lambda: "friend-request" in lines(qol, mark, B), "B sees it at login")
    nets[B].who(ACCEPT, A)
    wait(lambda: pairs(qol), "friends")
    nets[B].c.close()
    wait(lambda: _gone(qol, B), "B left again")
    a.who(END, B)
    wait(lambda: not pairs(qol), "ended")
    qol.con.clock(61)
    mark = qol.con.mark
    nets[B] = Net(qol, B)
    wait(lambda: "friend-ended-away" in lines(qol, mark, B), "B hears of it at login")


def _gone(qol, name):
    try:
        qol.con.player(name)
        return False
    except HarnessError:
        return True


def test_sneak_right_click_with_empty_hands_only(qol, three):
    con = qol.con

    def click():
        return con.test("state", "friends-click", A, B)["cancelled"]
    assert not click() and not book(qol)["requests"], "not sneaking: nothing"
    con.test("state", "friends-sneak", A, "on")
    try:
        for slot in ("weapon.mainhand", "weapon.offhand"):   # (a shield in the off hand: this very click raises it)
            con.run(f"item replace entity {A} {slot} with shield")
            time.sleep(0.2)
            assert not click() and not book(qol)["requests"], slot
            con.run(f"item replace entity {A} {slot} with air")
        time.sleep(0.2)
        assert click()
        assert book(qol)["requests"] == [[A, B]]
    finally:
        con.test("state", "friends-sneak", A, "off")


# ------------------------------------------------------------------ positions, on the wire

def leaks(net, since, where):
    """smp:qol bytes sent to this player since then that hold one of these coordinates."""
    return [d.hex() for t, ch, d in list(net.c.payloads) if ch.startswith("smp:") and t >= since and struct.pack(">i", where) in d]


def test_only_mutual_friends_get_positions_and_never_a_hidden_ones(qol, three):
    a, b, c = three
    con = qol.con
    far = 7351                                               # an x nobody else has: any copy of it on the wire is B's position
    con.run(f"tp {B} {far}.5 {GROUND} {Z}.5")
    t = time.time()
    a.ask(B)                                                 # a request alone shows nothing
    time.sleep(2.5)
    assert a.heads(t) == [] and not leaks(a, t, far) and not leaks(c, t, far)
    con.test("state", "friends-make", A, B)
    con.test("state", "friends-make", B, C)                  # A and C are friends of a friend
    t = time.time()
    wait(lambda: a.heads(t) and B in a.heads(t)[-1], "A sees B")
    assert a.heads(t)[-1][B][:3] == (far, GROUND, Z)
    time.sleep(3)
    assert 2 <= len(a.heads(t)) <= 5, "once a second"
    assert all(set(h) <= {B} for h in a.heads(t)) and all(set(h) <= {B} for h in c.heads(t)), "friends of friends get nothing"

    def silent(what, name=B, x=far):
        time.sleep(1.3)                                      # (the last regular second)
        since = time.time()
        time.sleep(2.6)
        assert not [h for h in a.heads(since) if name in h], what
        assert not leaks(a, since, x), f"{what}: the position is on the wire"

    def back(what):
        since = time.time()
        wait(lambda: any(B in h for h in a.heads(since)), what)
    b.flip(HIDE, True)
    silent("hidden")
    t = time.time()
    wait(lambda: b.heads(t) and A in b.heads(t)[-1], "hiding is one way: B still sees A")
    b.flip(HIDE, False)
    back("shown again")
    con.run(f"gamemode spectator {B}")
    silent("a spectator")
    con.run(f"gamemode survival {B}")
    back("back from spectator")
    con.run(f"effect give {B} invisibility 60 0 true")
    silent("invisible")
    con.run(f"effect clear {B}")
    back("visible again")
    con.run(f"execute in minecraft:the_nether run tp {B} {far}.5 90 {Z}.5")
    silent("another dimension")
    con.run(f"execute in minecraft:overworld run tp {B} {far}.5 {GROUND} {Z}.5")
    back("back in this one")
    a.who(END, B)
    silent("not friends any more")


def test_the_list_says_nothing_about_where_someone_is(qol, three):
    a, b, _ = three
    qol.con.run(f"tp {B} 7351.5 {GROUND} {Z}.5")
    qol.con.test("state", "friends-make", A, B)
    b.flip(HIDE, True)
    time.sleep(1.5)
    t = time.time()
    a.send(OPEN)
    wait(lambda: a.got(1, t), "a list for the page")
    assert B.encode() in a.got(1, t)[-1][1]
    assert not leaks(a, t, 7351)
    time.sleep(6)                                            # the page closed (no more OPEN): no more lists
    t = time.time()
    b.flip(FIRE, True)
    time.sleep(1)
    assert not a.got(1, t)


# ------------------------------------------------------------------ no friendly fire

HURTS = ["melee", "sweep", "mace", "arrow", "trident", "wind", "wind-feet", "firework", "splash", "cloud", "tnt", "crystal", "crystal-arrow",
         "wolf", "rocket", "flash", "rod", "mace-beside", "ram", "crash"]


def hit(qol, how, by, to, wait_s=1.0, *more):
    qol.con.food(to, 20)
    qol.con.food(by, 20)
    for n in {by, to}:                                       # 20 % of the damage: nobody dies halfway
        qol.con.run(f"effect clear {n}")
        qol.con.run(f"effect give {n} resistance 30 3 true")
    qol.con.run(f"tp {to} {X + 4}.5 {GROUND} {Z}.5")
    qol.con.run(f"tp {by} {X + 1}.5 {GROUND} {Z}.5")
    time.sleep(0.6)                                          # (landing, hurt cooldowns)
    qol.con.test("state", "friend-hit", how, by, to, *more)
    time.sleep(wait_s)
    assert not qol.con.player(to).get("dead") and not qol.con.player(by).get("dead"), f"{how}: somebody died"
    return {k: v for k, v in qol.con.test("state", "friend-took", to).items() if v}


@pytest.fixture
def cars(qol, three):
    ids = [qol.con.test("state", "garage-spawn", A, "cagouille", X + dx, GROUND, Z + 7)["id"] for dx in (-6, 6)]
    yield ids
    qol.con.test("reset", "garage")


@pytest.mark.parametrize("how", HURTS)
def test_friends_cannot_hurt_or_push_each_other(qol, three, cars, how):
    """Each way three times: a stranger's works (or the test proves nothing), a friend's does nothing at all, and with
    friendly fire on for both it works again."""
    a, b, _ = three
    more = (cars[0],) if how in ("ram", "crash") else ()
    secs = 3.0 if how == "wolf" else 1.0
    took = hit(qol, how, A, B, secs, *more)
    assert took, f"{how}: a stranger's must reach them"
    qol.con.test("state", "friends-make", A, B)
    assert hit(qol, how, A, B, secs, *more) == {}, f"{how}: between friends"
    b.flip(FIRE, True)
    time.sleep(0.4)
    assert hit(qol, how, A, B, secs, *more) == {}, f"{how}: only one of them switched it on"
    a.flip(FIRE, True)
    time.sleep(0.4)
    qol.con.clock(11)
    again = hit(qol, how, A, B, secs, *more)
    assert set(again) == set(took), f"{how}: both switched it on: {again} against {took}"


def test_a_shield_is_not_knocked_down_by_a_friend(qol, three):
    assert hit(qol, "axe-on-shield", A, B, 1.2).get("shield-down"), "a stranger's axe does"
    qol.con.run(f"item replace entity {B} weapon.offhand with air")
    qol.con.test("state", "friends-make", A, B)
    time.sleep(6)                                            # (the cooldown of the first one)
    assert hit(qol, "axe-on-shield", A, B, 1.2) == {}


def test_what_is_nobodys_or_your_own_still_works(qol, three):
    qol.con.test("state", "friends-make", A, B)
    for how in ("lava", "falling-block", "tnt-nobody"):
        assert hit(qol, how, A, B).get("damage"), how
    assert hit(qol, "tnt", B, B).get("damage"), "your own TNT"
    assert hit(qol, "wind-feet", B, B).get("push"), "your own wind charge launches you"
    assert hit(qol, "splash-mixed", A, B).get("effect-resistance"), "a friend's Turtle Master helps"


def test_guns_stop_at_a_friend(qol, three):
    con = qol.con

    def shot(seq):
        con.food(B, 20)
        con.run(f"tp {B} {X}.5 {GROUND} {Z + 4}.5")
        con.run(f"tp {A} {X}.5 {GROUND} {Z}.5 0 0")
        time.sleep(0.6)
        con.test("state", "friend-took", B)
        mark = con.mark
        data = b"\x01" + struct.pack(">i", seq) + struct.pack(">H", 8) + b"glock_17" + struct.pack(">dddffbi", X + 0.5, GROUND + 1.62, Z + 0.5, 0, 0, 1, 0)
        t = time.time()
        con.test("state", "gun-raw", f"{A} {data.hex()} 1")
        time.sleep(0.5)
        refused = [l for l in con.logs("SMPGUN", mark) if l.get("event") == "refused"]
        assert not refused, refused
        return {k: v for k, v in con.test("state", "friend-took", B).items() if v}, t
    con.test("state", "gun-give", f"{A} glock_17")
    time.sleep(0.3)
    assert shot(1)[0].get("damage"), "a stranger's bullet"
    con.test("state", "friends-make", A, B)
    assert shot(2)[0] == {}
    con.test("state", "friends-make", A, B)
    # and it doesn't fly on through them
    con.run(f"tp {C} {X}.5 {GROUND} {Z + 7}.5")
    time.sleep(0.3)
    con.test("state", "friend-took", C)
    shot(3)
    assert not con.test("state", "friend-took", C).get("damage"), "a friend is no window to shoot through"


def test_friendly_fire_is_back_ten_seconds_after_the_end(qol, three):
    a, _, _ = three
    qol.con.test("state", "friends-make", A, B)
    a.who(END, B)
    wait(lambda: not pairs(qol), "ended")
    assert hit(qol, "melee", A, B) == {}, "not in the same moment"
    qol.con.clock(10)
    assert hit(qol, "melee", A, B).get("damage")


def test_a_friends_bed_and_anchor_in_the_wrong_dimension(qol, three):
    """The one blast with nobody's name on it: a real click on a bed in the nether."""
    a, _, _ = three
    con = qol.con

    def boom(block, world):
        ow = f"execute in minecraft:{world} run "
        con.run(ow + "forceload add 180 180 224 224", expect=r"(?i)chunk|force")   # (fill does nothing in unloaded chunks)
        con.run(ow + "fill 196 98 196 208 106 208 air")
        con.run(ow + "fill 196 97 196 208 97 208 bedrock")
        con.run(ow + f"tp {A} 200.5 98 200.5")
        con.run(ow + f"tp {B} 205.5 98 200.5")
        con.food(B, 20)
        con.run(ow + f"setblock 202 98 200 {block}")
        if "bed" in block:                                   # (half a bed does nothing)
            con.run(ow + "setblock 203 98 200 red_bed[part=head,facing=east]")
        time.sleep(4)                                        # (a new world: the server takes no click for up to 60 ticks)
        con.test("state", "friend-took", B)
        a.click_block(202, 98, 200)
        time.sleep(0.6)
        return {k: v for k, v in con.test("state", "friend-took", B).items() if v}
    for block, world in (("red_bed[part=foot,facing=east]", "the_nether"), ("respawn_anchor[charges=1]", "overworld")):
        con.test("reset", "friends")
        for n in (A, B):
            con.run(f"effect give {n} resistance 30 3 true")
        assert boom(block, world).get("push"), f"{block}: a stranger's"
        con.test("state", "friends-make", A, B)
        assert boom(block, world) == {}, f"{block}: a friend's"


# ------------------------------------------------------------------ elevators, restarts, pings

def test_friends_elevators_link_while_they_are_friends(qol, three):
    a, b, c = three
    con = qol.con
    con.test("reset", "elevators")
    ex = X + 6
    qol.scene.fill(ex, GROUND, Z, ex, GROUND + 14, Z, "air")
    con.test("state", "elevator-at", ex, GROUND, Z, A)
    con.test("state", "elevator-at", ex, GROUND + 6, Z, B)

    def ride(name):
        con.run(f"tp {name} {ex}.5 {GROUND + 1} {Z}.5")
        time.sleep(0.5)
        return con.test("state", "elevator-ride", name, "up")["to"]
    assert ride(A) is None, "strangers' elevators"
    con.test("state", "friends-make", A, B)
    assert ride(A) == GROUND + 6 and ride(B) == GROUND + 6
    assert ride(C) is None, "a stranger on them gets no further than before"
    a.who(END, B)
    wait(lambda: not pairs(qol), "ended")
    assert ride(A) is None, "split at once"
    con.test("reset", "elevators")


def test_join_pings(qol, nets, three):
    con = qol.con
    con.test("state", "friends-make", A, B)

    def rejoin(seconds):
        nets[B].c.close()
        wait(lambda: _gone(qol, B), "B left")
        con.clock(seconds)
        mark = con.mark
        nets[B] = Net(qol, B)
        time.sleep(1)
        return "friend-joined" in lines(qol, mark, A), "friend-joined" in lines(qol, mark, C)
    assert rejoin(61) == (True, False), "a friend hears it, a stranger doesn't"
    assert rejoin(5) == (False, False), "nothing for a relog"
    nets[A].flip(QUIET, True)
    time.sleep(0.3)
    assert rejoin(61) == (False, False), "switched off"


def test_a_friend_joining_a_side_server_pings_too(qol, nets, three):
    con = qol.con
    con.test("state", "friends-make", A, B)
    qol.stack.start_fps()
    time.sleep(6)                                            # (a first list from smp-return)
    mark = con.mark
    nets[B].c.plugin("smp:network", bytes.fromhex("02000100000000000000010000000000000002000566616b6564"))   # forged by a client
    qol.stack.procs["velocity"].send(f"send {B} fps")
    wait(lambda: "friend-joined-server" in lines(qol, mark, A), "B is on deathmatch", 25)
    said = [m for m in con.logs("SMPMSG", mark) if m["key"] == "friend-joined-server"]
    assert len(said) == 1 and "deathmatch" in str(said[0]), said
    nets[B].c.close()                                        # (the next test logs in to the smp again)
    time.sleep(1)


def test_everything_survives_a_restart(qol, nets, three):
    a, b, c = three
    con = qol.con
    con.test("state", "friends-make", A, B)
    a.ask(C)
    b.flip(HIDE, True)
    b.flip(FIRE, True)
    wait(lambda: book(qol)["requests"] == [[A, C]] and book(qol)["fire"] == [B], "set up")
    wait(lambda: book(qol)["saved"], "written")
    before = book(qol)
    for n in nets.values():
        n.c.close()
    time.sleep(1)
    qol.restart_server(hard=True)                            # a power cut: only what was written counts
    after = book(qol)
    assert {k: after[k] for k in before} == before
    for name in (A, B, C):
        nets[name] = Net(qol, name)
