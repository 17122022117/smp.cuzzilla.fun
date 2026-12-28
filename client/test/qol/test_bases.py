"""Bases (docs/FRIENDS-BASES-PLAN.md § 3-5), the server's half: putting one up, how close it may be, what growing costs, who
opens shops and puts up mailboxes inside, sending strangers' things back, raids. The players are raw protocol clients (as
in test_friends.py); the menus, the border and the inputs are test_bases_client.py, kill -9 is test_bases_crash.py.
"""
import math
import struct
import time

import pytest

from mcclient import SB, varint
from qol_fixtures import GROUND

from .test_friends import Net, wait
from .test_shops_core import chest, conserved, fp, put, run, sell_shop, shop

X, Z = 4000, -4000                                   # nobody else is out here
A, B, C = "base_a", "base_b", "base_c"               # A owns the base, B is a friend, C a stranger
SB.setdefault("player_action", 41)
SB.setdefault("punch", 46)                          # (26.3: a swing of the arm)
START, ABORT = 0, 2


def packed(x, y, z):
    return (x & 0x3FFFFFF) << 38 | (z & 0x3FFFFFF) << 12 | y & 0xFFF


class Hands(Net):
    """A raw client that can hold the mine button on a block."""
    seq = 100

    def dig(self, x, y, z, what=START, face=1):
        Hands.seq += 1
        self.c.send(SB["player_action"], varint(what) + struct.pack(">Qb", packed(x, y, z), face) + varint(Hands.seq))

    def swing(self):
        self.c.send(SB["punch"])

    def hit(self, at, seconds, face=1):
        """Holds the button for this long: a swing every tick or so, like the game."""
        self.dig(*at, face=face)
        end = time.time() + seconds
        while time.time() < end:
            self.swing()
            time.sleep(0.1)

    def let_go(self, at):
        self.dig(*at, what=ABORT)


@pytest.fixture(scope="module")
def nets(qol):
    qol.park_all()
    n = {name: Hands(qol, name) for name in (A, B, C)}
    yield n
    for x in n.values():
        x.c.close()
    time.sleep(1)


def reset(qol):
    for f in ("bases", "shops", "mailboxes", "friends"):
        qol.con.test("reset", f)


def tp(qol, who, x, z, y=GROUND, facing=None):
    f = ""
    if facing:                                       # (as angles: "facing" is a packet of its own, which these clients skip)
        dx, dy, dz = facing[0] - x, facing[1] + 0.5 - (y + 1.62), facing[2] - z
        f = f" {-math.degrees(math.atan2(dx, dz)):.2f} {-math.degrees(math.atan2(dy, math.hypot(dx, dz))):.2f}"
    qol.con.run(f"execute in minecraft:overworld run tp {who} {x + 0.5} {y} {z + 0.5}{f}")
    time.sleep(0.4)


def lying(qol, x, z, r=30):
    """The items on the ground within r blocks, nearest first: (item, count, age in ticks, where)."""
    w, items = "execute in minecraft:overworld run ", f"@e[type=item,x={x},y={GROUND},z={z},distance=..{r}"
    n = int(qol.con.run(w + f"execute if entity {items}]", expect=r"Test (?:passed\D*(\d+)|failed)")[1] or 0)
    out = []
    for _ in range(n):
        one = f"{items},limit=1,sort=nearest,tag=!seen]"
        get = lambda path, form: qol.con.run(w + f"data get entity {one} {path}", expect="entity data: " + form)
        what = get("Item.id", r'"([a-z_:]+)"')[1], int(get("Item.count", r"(\d+)")[1]), int(get("Age", r"(-?\d+)s")[1])
        out.append((*what, get("Pos", r"\[(.*)\]")[1]))
        qol.con.run(w + f"tag {one} add seen")
    qol.con.run(w + f"tag {items}] remove seen")
    return out


@pytest.fixture
def three(qol, nets):
    con = qol.con
    for name, n in list(nets.items()):
        if n.c.closed:
            nets[name] = Hands(qol, name)
    reset(qol)
    qol.scene.clear_area(X, Z, r=12)
    for i, name in enumerate((A, B, C)):
        if con.player(name).get("dead"):
            con.test("state", "respawn", name)
        con.run(f"gamemode survival {name}")
        con.run(f"effect clear {name}")
        qol.scene.clear_inv(name)
        con.food(name, 20)
        tp(qol, name, X + 3 * i, Z + 5)
    con.test("state", "friends-make", A, B)
    yield nets[A], nets[B], nets[C]
    reset(qol)


def bases(qol):
    return qol.con.test("state", "bases")


def base(qol, who):
    return (bases(qol).get(who) or {}).get("base")


def held(qol, who, kind):
    return sum(v["amount"] for v in qol.con.inv(who)["slots"].values() if v["type"] == kind)


def online(qol):
    line = qol.con.run("list", expect=r"There are \d+ of a max.*")[0]
    return {n for n in (A, B, C) if n in line}


def said(qol, mark, who):
    return [m["key"] for m in qol.con.logs("SMPMSG", mark) if m["to"] == who]


def place(qol, n, x, z, level=0, stand=True):
    """`n` right-clicks the ground at x, z with a base block in hand; returns the messages they got."""
    qol.scene.clear_inv(n.name)
    qol.con.test("state", "base-item", n.name, level)
    if stand:
        qol.scene.fill(x - 2, GROUND, z - 2, x + 3, GROUND + 3, z + 3, "air")
        qol.scene.fill(x - 2, GROUND - 1, z - 2, x + 3, GROUND - 1, z + 3, "grass_block")
        tp(qol, n.name, x + 2, z)
    mark = qol.con.mark
    n.click_block(x, GROUND - 1, z)
    wait(lambda: [e for e in qol.con.logs("SMPBASE", mark) if e["event"] in ("place", "refused")], "the click did something")
    time.sleep(0.2)
    return said(qol, mark, n.name)


def far(qol, n, x, z):
    """Ground out there to click on: the chunks first."""
    qol.con.run(f"execute in minecraft:overworld run forceload add {x - 4} {z - 4} {x + 4} {z + 4}")
    tp(qol, n.name, x + 2, z)
    time.sleep(1)


# ------------------------------------------------------------------ putting one up

def test_a_base_block_goes_up_and_comes_down_with_its_size(qol, three):
    a, b, c = three
    assert "base-placed" in place(qol, a, X, Z, level=1)
    assert base(qol, A) == {"world": "qolworld", "x": X, "y": GROUND, "z": Z, "level": 1, "radius": 64}
    assert qol.con.block(X, GROUND, Z)["type"] == "bedrock" and held(qol, A, "bedrock") == 0
    assert "base-have" in place(qol, a, X + 6, Z), "one per player"
    assert held(qol, A, "bedrock") == 1, "a refused block stays in the hand"
    qol.scene.clear_inv(A)
    # nothing in the world moves or breaks it
    qol.con.run(f"summon tnt {X + 0.5} {GROUND + 1} {Z + 0.5} {{fuse:1}}")
    qol.scene.fill(X + 1, GROUND, Z, X + 1, GROUND, Z, "air")
    time.sleep(1.5)
    assert qol.con.block(X, GROUND, Z)["type"] == "bedrock"
    for i in range(36):
        qol.con.run(f"item replace entity {A} {'hotbar.' + str(i) if i < 9 else 'inventory.' + str(i - 9)} with dirt 64")
    assert not qol.con.test("state", "base-down", A)["ok"], "no room: it stays up"
    assert base(qol, A)
    qol.scene.clear_inv(A)
    assert qol.con.test("state", "base-down", A)["ok"]
    assert base(qol, A) is None and held(qol, A, "bedrock") == 1
    assert qol.con.block(X, GROUND, Z)["type"] == "air"
    qol.scene.clear_area(X, Z, r=12)
    tp(qol, A, X + 2, Z)
    mark = qol.con.mark
    a.click_block(X, GROUND - 1, Z)
    wait(lambda: qol.con.logs("SMPBASE", mark), "placed again")
    assert wait(lambda: base(qol, A), "up again")["level"] == 1, "its size came along"


def test_spawn_strangers_and_beds_keep_a_base_away_friends_may_touch(qol, three):
    a, b, c = three
    far(qol, a, 190, 3)
    assert "base-spawn" in place(qol, a, 190, 3), "its border would be 142 blocks from spawn"
    place(qol, a, X, Z)
    assert base(qol, A)
    # 48 + 48 + 1 = 97: the squares touch
    far(qol, c, X + 97, Z)
    assert "base-overlap" in place(qol, c, X + 97, Z)
    far(qol, b, X + 96, Z)
    assert "base-friend-overlap" in place(qol, b, X + 96, Z)
    assert "base-placed" in place(qol, b, X + 97, Z), "a friend's may touch"
    far(qol, c, X, Z + 98)
    assert "base-placed" in place(qol, c, X, Z + 98), "a stranger's one block further"
    # A's can't grow into either, and that costs nothing
    put(qol, A, "hotbar.3", "diamond", 20)
    assert not qol.con.test("state", "base-upgrade", A)["ok"]
    assert held(qol, A, "diamond") == 20 and base(qol, A)["level"] == 0


def test_a_strangers_bed(qol, three):
    a, b, c = three
    qol.con.run(f"spawnpoint {C} {X + 40} {GROUND} {Z}")
    assert "base-bed" in place(qol, a, X, Z)
    qol.con.run(f"spawnpoint {C} {X + 60} {GROUND} {Z}")
    assert "base-placed" in place(qol, a, X, Z)
    put(qol, A, "hotbar.3", "diamond", 20)
    assert not qol.con.test("state", "base-upgrade", A)["ok"], "64 reaches the bed"
    qol.con.run(f"spawnpoint {C} {X + 600} {GROUND} {Z}")
    assert qol.con.test("state", "base-upgrade", A)["ok"]


def test_growing_costs_what_it_says_once(qol, three):
    a, *_ = three
    place(qol, a, X, Z)
    put(qol, A, "hotbar.3", "diamond", 10)
    put(qol, A, "inventory.7", "diamond", 5)
    assert not qol.con.test("state", "base-upgrade", A)["ok"]
    assert held(qol, A, "diamond") == 15, "one short: nothing taken"
    put(qol, A, "inventory.8", "diamond", 5)
    assert qol.con.test("state", "base-upgrade", A)["ok"]
    assert held(qol, A, "diamond") == 4 and base(qol, A)["radius"] == 64
    put(qol, A, "hotbar.5", "netherite_ingot", 5)
    assert qol.con.test("state", "base-upgrade", A)["ok"]
    assert held(qol, A, "netherite_ingot") == 1 and held(qol, A, "diamond") == 4 and base(qol, A)["radius"] == 96
    assert not qol.con.test("state", "base-upgrade", A)["ok"], "as big as it gets"


def test_paying_and_leaving_at_once(qol, three, nets):
    a, *_ = three
    place(qol, a, X, Z)
    put(qol, A, "hotbar.3", "diamond", 20)
    assert qol.con.test("state", "base-upgrade", A)["ok"]
    a.c.close()
    wait(lambda: A not in online(qol), "gone")
    nets[A] = Hands(qol, A)
    assert held(qol, A, "diamond") == 4 and base(qol, A)["radius"] == 64


def test_a_full_disk_or_a_lost_save_takes_nothing(qol, three):
    a, *_ = three
    qol.con.test("state", "base-diskfail", "on")
    assert "base-failed" in place(qol, a, X, Z)
    assert base(qol, A) is None and held(qol, A, "bedrock") == 1 and qol.con.block(X, GROUND, Z)["type"] == "air"
    qol.con.test("state", "base-diskfail", "off")
    qol.con.test("state", "base-savefail", A, "on")
    assert "base-failed" in place(qol, a, X, Z)
    assert base(qol, A) is None and held(qol, A, "bedrock") == 1
    qol.con.test("state", "base-savefail", A, "off")
    assert "base-placed" in place(qol, a, X, Z)
    assert held(qol, A, "bedrock") == 0


# ------------------------------------------------------------------ what a base does

def test_only_friends_open_shops_and_put_up_mailboxes_inside(qol, three):
    a, b, c = three
    place(qol, a, X, Z)
    for who, n, dx, ok in ((A, a, 4, True), (B, b, 6, True), (C, c, 8, False)):
        at = (X + dx, GROUND, Z)
        qol.scene.clear_inv(who)
        chest(qol, who, at)
        qol.con.test("state", "shop-sign", who)
        put(qol, who, "hotbar.1", "diamond", 1)
        put(qol, who, "hotbar.2", "emerald", 1)
        tp(qol, who, X + dx, Z + 2, facing=at)
        r = run(qol, who, kind="SETUP", x=at[0], y=at[1], z=at[2], type="SELL", sellSlot=1, paySlot=2, amount=1, price=1)
        assert r["ok"] is ok, (who, r)
        if not ok:
            assert r["key"] == "base-not-yours"
        qol.scene.clear_inv(who)
        qol.con.test("state", "mail-item", who)
        qol.con.test("hints", who)
        mark = qol.con.mark
        n.click_block(X + dx, GROUND - 1, Z + 3)
        time.sleep(0.6)
        assert (qol.con.block(X + dx, GROUND, Z + 3)["type"] == "smooth_stone") is ok, who
        if not ok:
            assert "hint-base-refused" in said(qol, mark, C), "why, and what to do about it"
            assert held(qol, C, "smooth_stone") == 1
    # and nobody else builds here (the owner's decision of 12-27; everything else about it: test_bases_guard.py)
    put(qol, C, "hotbar.0", "dirt", 1)
    c.click_block(X + 9, GROUND - 1, Z + 3)
    time.sleep(0.6)
    assert qol.con.block(X + 9, GROUND, Z + 3)["type"] == "air" and held(qol, C, "dirt") == 1


def test_a_strangers_older_shop_goes_back_with_everything(qol, three):
    a, b, c = three
    at = (X + 6, GROUND, Z)
    tp(qol, C, X + 6, Z + 2, facing=at)
    sid = sell_shop(qol, C, at, stock=20)
    tp(qol, B, X + 7, Z + 2, facing=at)
    put(qol, B, "hotbar.0", "emerald", 9)
    assert run(qol, B, kind="BUY", shop=sid, want=2)["ok"]
    place(qol, a, X, Z)
    assert [s["id"] for s in qol.con.test("state", "base-strangers", A)["list"]] == [sid]
    x, y, z = at
    qol.con.run(f"setblock {x} {y + 1} {z} hopper[facing=down]")
    qol.con.run(f"item replace block {x} {y + 1} {z} container.0 with diamond 5")
    wait(lambda: shop(qol, sid)["arriving"] == 5, "the hopper feeds it")
    before = fp(qol)
    assert not qol.con.test("state", "base-back", B, "shop", sid)["ok"], "a friend can't"
    assert not qol.con.test("state", "base-back", C, "shop", sid)["ok"]
    mark = qol.con.mark
    assert qol.con.test("state", "base-back", A, "shop", sid)["ok"]
    assert "shops-ux-note-sentback" in said(qol, mark, C)
    conserved(qol, before)
    assert shop(qol, sid)["lost"] and shop(qol, sid)["evicted"]
    assert not run(qol, B, kind="BUY", shop=sid, want=1)["ok"], "nobody buys from it any more"
    assert qol.con.test("state", "base-strangers", A)["list"] == []
    assert qol.con.block(x, y, z)["type"] == "chest", "an ordinary chest now"
    tp(qol, C, X + 300, Z)                            # from anywhere
    assert run(qol, C, kind="COLLECT_LOST", shop=sid)["ok"]
    assert held(qol, C, "diamond") == 16 and held(qol, C, "emerald") == 6
    conserved(qol, before)


def test_an_ex_friends_shop_stays_until_it_is_sent_back(qol, three):
    a, b, c = three
    place(qol, a, X, Z)
    at = (X + 6, GROUND, Z)
    tp(qol, B, X + 6, Z + 2, facing=at)
    sid = sell_shop(qol, B, at, stock=4)
    assert qol.con.test("state", "base-strangers", A)["list"] == []
    assert not qol.con.test("state", "base-back", A, "shop", sid)["ok"], "a friend's is no stranger's"
    a.who(5, B)                                       # (friends: END)
    wait(lambda: qol.con.test("state", "friends")["pairs"] == [], "not friends any more")
    assert not shop(qol, sid)["lost"], "it stays"
    assert len(qol.con.test("state", "base-strangers", A)["list"]) == 1
    assert qol.con.test("state", "base-back", A, "shop", sid)["ok"]


def test_a_strangers_mailbox_goes_back_and_its_mail_stays(qol, three):
    a, b, c = three
    at = (X + 6, GROUND, Z + 2)
    qol.con.test("state", "mail-item", C)
    tp(qol, C, X + 6, Z + 4, facing=at)
    c.click_block(at[0], GROUND - 1, at[2])
    wait(lambda: qol.con.block(*at)["type"] == "smooth_stone", "C's mailbox")
    place(qol, a, X, Z)
    key = qol.con.test("state", "base-strangers", A)["list"][0]["id"]
    mark = qol.con.mark
    assert qol.con.test("state", "base-back", A, "mailbox", key)["ok"]
    assert qol.con.block(*at)["type"] == "air"
    wait(lambda: held(qol, C, "smooth_stone") == 1, "back in C's hands")
    assert "base-news-mailbox" in said(qol, mark, C) and "base-back" in said(qol, mark, C)
    assert held(qol, A, "smooth_stone") == 0 and bases(qol).get(C) is None, "nothing owed any more"
    assert not qol.con.test("state", "base-back", A, "mailbox", key)["ok"]


def again(qol, nets, who):
    """Logs out and in."""
    nets[who].c.close()
    time.sleep(1.5)
    nets[who] = Hands(qol, who)


@pytest.mark.parametrize("what,key", [("shop", "shops-ux-note-sentback"), ("mailbox", "base-news-mailbox")])
@pytest.mark.parametrize("there", [True, False])
def test_the_owner_is_told_once(qol, three, nets, what, key, there):
    a, b, c = three
    at = (X + 6, GROUND, Z)
    tp(qol, C, X + 6, Z + 2, facing=at)
    if what == "shop":
        sell_shop(qol, C, at, stock=4)
    else:
        qol.con.test("state", "mail-item", C)
        c.click_block(at[0], GROUND - 1, at[2])
        wait(lambda: qol.con.block(*at)["type"] == "smooth_stone", "C's mailbox")
    place(qol, a, X, Z)
    thing = qol.con.test("state", "base-strangers", A)["list"][0]["id"]
    if not there:
        c.c.close()
        time.sleep(1.5)
    mark = qol.con.mark
    assert qol.con.test("state", "base-back", A, what, thing)["ok"]
    if not there:
        time.sleep(2)
        assert key not in said(qol, mark, C)
        nets[C] = Hands(qol, C)
    wait(lambda: key in said(qol, mark, C), "told", 15)
    again(qol, nets, C)
    time.sleep(9)
    assert said(qol, mark, C).count(key) == 1


def test_a_shops_owner_who_comes_during_a_backup_is_told_after_it(qol, three, nets):
    """Nothing may be written then, so nothing is said either: it would be said again."""
    a, b, c = three
    at = (X + 6, GROUND, Z)
    tp(qol, C, X + 6, Z + 2, facing=at)
    sid = sell_shop(qol, C, at, stock=4)
    place(qol, a, X, Z)
    c.c.close()
    time.sleep(1.5)
    mark = qol.con.mark
    assert qol.con.test("state", "base-back", A, "shop", sid)["ok"]
    qol.con.run("save-off")
    try:
        nets[C] = Hands(qol, C)
        time.sleep(9)
        assert "shops-ux-note-sentback" not in said(qol, mark, C)
    finally:
        qol.con.run("save-on")
    wait(lambda: "shops-ux-note-sentback" in said(qol, mark, C), "told")
    time.sleep(3)
    assert said(qol, mark, C).count("shops-ux-note-sentback") == 1


# ------------------------------------------------------------------ raids

FAST = {"bases.raid.minutes": 0.1, "bases.raid.keep-seconds": 2}         # 6 s of hitting
AT = (X, GROUND, Z)


def charge(qol, n, at=None):
    """`n` right-clicks a block of the base with a breach charge (in their first slot); returns what they were told."""
    x, y, z = at or (X + 1, GROUND - 1, Z + 1)
    if not held(qol, n.name, "echo_shard"):
        qol.con.test("state", "base-charge", n.name)
    mark = qol.con.mark
    n.click_block(x, y, z)
    wait(lambda: [e for e in qol.con.logs("SMPBASE", mark) if e["event"] in ("raid", "charge-refused")] or said(qol, mark, n.name), "the charge did something")
    time.sleep(0.3)
    return said(qol, mark, n.name)


def raid(qol, n, owner=A, at=None):
    """A raid on this owner's base, started the way a player does it."""
    got = charge(qol, n, at)
    assert bases(qol)[owner]["raid"], got


def aim(qol, who, dz=2):
    tp(qol, who, X, Z + dz, facing=AT)


def test_a_raid_from_the_first_hit_to_the_block_coming_back(qol, three):
    a, b, c = three
    place(qol, a, X, Z, level=1)
    qol.scene.clear_inv(A)
    tp(qol, A, X + 200, Z)
    aim(qol, C)
    with qol.override(FAST):
        c.hit(AT, 2)
        assert bases(qol)[A]["raid"] == {}, "bare hands start nothing"
        c.let_go(AT)
        mark = qol.con.mark
        raid(qol, c)
        assert held(qol, C, "echo_shard") == 0, "the charge is used up"
        c.hit(AT, 3)
        st = bases(qol)[A]["raid"]
        assert 0.3 < st["progress"] < 0.7 and C in st["seen"], st
        assert "base-alarm" in said(qol, mark, A) and "base-alarm-friend" in said(qol, mark, B)
        assert [e for e in qol.con.logs("SMPBASE", mark) if e["event"] == "dm"], "and a DM for the owner"
        assert not qol.con.test("state", "base-down", A)["ok"], "no taking it down in the middle of a raid"
        c.let_go(AT)
        time.sleep(1)
        assert abs(bases(qol)[A]["raid"]["progress"] - st["progress"]) < 0.12, "it keeps for a moment"
        c.hit(AT, 5)
        wait(lambda: base(qol, A) is None, "it fell")
    assert "base-fell" in said(qol, mark, A) and "base-fell-raider" in said(qol, mark, C)
    assert len([k for k in said(qol, mark, A) if k == "base-alarm"]) == 1
    wait(lambda: held(qol, A, "bedrock") == 1, "no mailbox: straight into the owner's hands")
    assert held(qol, C, "bedrock") == 0 and qol.con.block(*AT)["type"] == "air"
    qol.con.run(f"execute in minecraft:overworld run tp {A} {X + 2.5} {GROUND} {Z + 0.5}")
    time.sleep(0.4)
    mark = qol.con.mark
    a.click_block(X, GROUND - 1, Z)
    wait(lambda: "base-wait" in said(qol, mark, A), "not for an hour")
    qol.con.test("clock", 3601)
    a.click_block(X, GROUND - 1, Z)
    assert wait(lambda: base(qol, A), "an hour later")["level"] == 1


def test_a_fallen_block_comes_by_mail(qol, three):
    a, b, c = three
    qol.con.test("state", "mail-item", A)
    tp(qol, A, X + 6, Z + 4)
    a.click_block(X + 6, GROUND - 1, Z + 2)
    wait(lambda: qol.con.block(X + 6, GROUND, Z + 2)["type"] == "smooth_stone", "A's mailbox")
    place(qol, a, X, Z)
    aim(qol, C)
    with qol.override(FAST):
        raid(qol, c)
        c.hit(AT, 8)
    wait(lambda: base(qol, A) is None, "it fell")
    got = wait(lambda: [i for i in str(qol.con.test("state", "mail", A)).lower().split("'") if i == "bedrock"], "in the mail")
    assert len(got) == 1 and held(qol, A, "bedrock") == 0 and not bases(qol)[A]["owed"]


def test_nobody_home_no_raid_and_friends_cannot(qol, three, nets):
    a, b, c = three
    place(qol, a, X, Z)
    with qol.override(FAST):
        aim(qol, B)
        mark = qol.con.mark
        b.hit(AT, 1.5)
        assert bases(qol)[A]["raid"] == {} and "base-use-menu" in said(qol, mark, B)
        for n in (a, b):
            n.c.close()
        wait(lambda: not online(qol) & {A, B}, "only C is on")
        aim(qol, C)
        assert "base-charge-nobody" in charge(qol, c)
        assert bases(qol)[A]["raid"] == {} and held(qol, C, "echo_shard") == 1, "refused: the charge stays"
        # the last one logs off in the middle: it can still be finished
        nets[A] = Hands(qol, A)
        tp(qol, A, X + 100, Z)
        aim(qol, C)
        raid(qol, c)
        c.hit(AT, 1.5)
        nets[A].c.close()
        c.hit(AT, 7)
        wait(lambda: base(qol, A) is None, "logging off doesn't stop it")
        st = bases(qol)[A]
        assert st["owed"] == [{"kind": "BASE", "level": 0, "ready": True}] and held(qol, C, "bedrock") == 0
        mark = qol.con.mark
        nets[A], nets[B] = Hands(qol, A), Hands(qol, B)
        wait(lambda: held(qol, A, "bedrock") == 1, "waiting for them at the login", 15)
        wait(lambda: "base-news-fell" in said(qol, mark, A), "and told", 15)


def test_two_raiders_are_not_faster(qol, three):
    a, b, c = three
    qol.con.test("reset", "friends")
    place(qol, a, X, Z)
    aim(qol, C)
    aim(qol, B, dz=-2)
    with qol.override({"bases.raid.minutes": 0.2}):
        raid(qol, c)
        c.dig(*AT)
        b.dig(*AT)
        t0 = time.time()
        while time.time() - t0 < 5:
            c.swing(), b.swing()
            time.sleep(0.1)
        p = bases(qol)[A]["raid"]["progress"]
        assert 0.3 < p < 0.55, f"5 of 12 seconds, whoever hits: {p}"


def test_walking_in_tells_nobody(qol, three):
    a, b, c = three
    def walked(m, into):
        return [e for e in qol.con.logs("SMPBASE", m) if e["event"] == "walk" and e["player"] == C and bool(e["to"]) is into]
    mark = qol.con.mark
    place(qol, a, X, Z)
    wait(lambda: walked(mark, True), "C stands in it")
    tp(qol, C, X + 80, Z)
    wait(lambda: walked(mark, False), "out")
    mark = qol.con.mark
    tp(qol, C, X + 5, Z)
    wait(lambda: walked(mark, True), "the seam for the alarm hears it")
    assert said(qol, mark, C) == [] and said(qol, mark, A) == []
