"""Bases, the hard cases (docs/FRIENDS-BASES-PLAN.md § 7): a shop sent back in the same tick as a trade, every change while
a backup has saving switched off, raids whose defenders go AFK, pistons, crystals, a wither and the dragon against the
block, bases in the Nether and the End, and one raid at its real eight minutes. Raw protocol clients (test_bases.py).
Items are counted by full fingerprint (test_shops_core.py's ledger) before and after every trade.
"""
import json
import struct
import time

import pytest

from mcclient import SB
from qol_fixtures import GROUND

from .test_bases import (A, AT, B, C, FAST, X, Z, aim, base, bases, charge, held, nets, place, raid, said, three, tp)   # noqa: F401
from .test_friends import wait
from .test_shops_core import chest, conserved, fp, put, run, sell_shop, shop, shops

SB.setdefault("set_carried_item", 54)
SHOP = (X + 6, GROUND, Z)


def look(qol, at=AT, world="overworld"):
    x, y, z = at
    qol.con.run(f"execute in minecraft:{world} positioned {x + 0.5} {y + 0.5} {z + 0.5} if entity @e[type=item_display,distance=..0.6]",
                expect=r"Test passed")


# ------------------------------------------------------------------ 1. sent back while somebody trades

def together(qol, gap, first, second):
    """Two test hooks in the same tick (gap 0) or `gap` ticks apart: both answers."""
    mark = qol.con.mark
    qol.con.test("state", "together", gap, first, ";;", second)
    r = wait(lambda: len(l := qol.con.logs("SMPTOGETHER", mark)) == 2 and l, "both")
    assert r[1]["tick"] - r[0]["tick"] == gap, r
    return r[0]["answer"], r[1]["answer"]


def trade(who, **req):
    return f"shop-run {who} {json.dumps(req, separators=(',', ':'))}"


@pytest.fixture
def strangers_shop(qol, three):
    """C's sell shop (2 diamonds for 3 emeralds, 20 in stock) in what is now A's base, B next to it with 9 emeralds."""
    a, *_ = three
    tp(qol, C, SHOP[0], Z + 2, facing=SHOP)
    sid = sell_shop(qol, C, SHOP, stock=20)
    tp(qol, B, SHOP[0] + 1, Z + 2, facing=SHOP)
    qol.scene.clear_inv(B)
    put(qol, B, "hotbar.0", "emerald", 9)
    place(qol, a, X, Z)
    return sid


def collected(qol, sid, before, diamonds, emeralds):
    """C collects everything and has exactly this; nothing appeared or vanished anywhere."""
    qol.scene.clear_area(X + 100, Z, r=2)
    conserved(qol, before)
    r = run(qol, C, kind="COLLECT_LOST", shop=sid)
    assert r["ok"], r
    assert (held(qol, C, "diamond"), held(qol, C, "emerald")) == (diamonds, emeralds)
    conserved(qol, before)
    assert not run(qol, C, kind="COLLECT_LOST", shop=sid)["ok"], "once"
    conserved(qol, before)


@pytest.mark.parametrize("gap", [0, 1])
@pytest.mark.parametrize("first", ["buy", "back"])
def test_a_purchase_and_a_send_back_at_the_same_moment(qol, strangers_shop, gap, first):
    sid = strangers_shop
    before = fp(qol)
    buy, back = trade(B, kind="BUY", shop=sid, want=2), f"base-back {A} shop {sid}"
    got = together(qol, gap, *((buy, back) if first == "buy" else (back, buy)))
    bought, sent = got if first == "buy" else got[::-1]
    assert sent["ok"] and bought["ok"] is (first == "buy"), got
    s = shop(qol, sid)
    assert s["lost"] and s["evicted"]
    paid = first == "buy"
    assert (held(qol, B, "diamond"), held(qol, B, "emerald")) == ((4, 3) if paid else (0, 9))
    collected(qol, sid, before, 16 if paid else 20, 6 if paid else 0)


@pytest.mark.parametrize("gap", [0, 1])
@pytest.mark.parametrize("first", ["sell", "back"])
def test_selling_to_a_shop_that_goes_back(qol, three, gap, first):
    """The other kind: C's shop buys diamonds (one for 2 emeralds) and has 10 emeralds to pay with."""
    a, *_ = three
    x, y, z = SHOP
    tp(qol, C, x, Z + 2, facing=SHOP)
    chest(qol, C, SHOP)
    qol.scene.clear_inv(C)
    qol.con.test("state", "shop-sign", C)
    put(qol, C, "hotbar.1", "diamond", 1)
    put(qol, C, "hotbar.2", "emerald", 1)
    r = run(qol, C, kind="SETUP", x=x, y=y, z=z, type="BUY", sellSlot=1, paySlot=2, amount=1, price=2)
    assert r["ok"], r
    sid = r["shop"]
    qol.scene.clear_inv(C)
    put(qol, C, "hotbar.3", "emerald", 10)
    assert run(qol, C, kind="TILL_IN", shop=sid, playerSlot=3)["ok"]
    tp(qol, B, x + 1, Z + 2, facing=SHOP)
    qol.scene.clear_inv(B)
    put(qol, B, "hotbar.0", "diamond", 5)
    place(qol, a, X, Z)
    before = fp(qol)
    sell, back = trade(B, kind="SELL_TO_SHOP", shop=sid, want=3), f"base-back {A} shop {sid}"
    got = together(qol, gap, *((sell, back) if first == "sell" else (back, sell)))
    sold, sent = got if first == "sell" else got[::-1]
    paid = first == "sell"
    assert sent["ok"] and sold["ok"] is paid, got
    assert (held(qol, B, "diamond"), held(qol, B, "emerald")) == ((2, 6) if paid else (5, 0))
    collected(qol, sid, before, 3 if paid else 0, 4 if paid else 10)


@pytest.mark.parametrize("gap", [0, 1])
@pytest.mark.parametrize("first", ["owner", "back"])
@pytest.mark.parametrize("what", ["STOCK_IN", "CLOSE"])
def test_its_owner_stocks_or_closes_it_at_that_moment(qol, strangers_shop, gap, first, what):
    sid = strangers_shop
    qol.scene.clear_inv(C)
    put(qol, C, "hotbar.3", "diamond", 7)
    before = fp(qol)
    req = dict(kind=what, shop=sid, **({"playerSlot": 3} if what == "STOCK_IN" else {}))
    own, back = trade(C, **req), f"base-back {A} shop {sid}"
    got = together(qol, gap, *((own, back) if first == "owner" else (back, own)))
    mine, sent = got if first == "owner" else got[::-1]
    assert mine["ok"] is (first == "owner"), got
    if what == "CLOSE" and first == "owner":
        assert not sent["ok"], "nothing left to send back"
        assert held(qol, C, "diamond") == 27
        conserved(qol, before)
        return
    assert sent["ok"], got
    collected(qol, sid, before, 27, 0)


# ------------------------------------------------------------------ 3. while a backup copies the files

@pytest.fixture
def saving(qol):
    yield lambda on: qol.con.run("save-on" if on else "save-off", expect=r"(?i)saving is (now|already)|automatic saving")
    qol.con.run("save-on")


def test_nothing_changes_while_a_backup_runs(qol, strangers_shop, three, saving):
    a, b, c = three
    sid = strangers_shop
    mail_at = (X + 3, GROUND, Z + 6)
    qol.scene.clear_inv(C)
    # (C's mailbox stood there before the base: taken down for a moment)
    assert qol.con.test("state", "base-down", A)["ok"]
    qol.con.test("state", "mail-item", C)
    tp(qol, C, mail_at[0], mail_at[2] + 2)
    c.click_block(mail_at[0], GROUND - 1, mail_at[2])
    wait(lambda: qol.con.block(*mail_at)["type"] == "smooth_stone", "C's mailbox")
    place(qol, a, X, Z)
    put(qol, A, "hotbar.3", "diamond", 20)
    key = next(s["id"] for s in qol.con.test("state", "base-strangers", A)["list"] if not s["shop"])
    before, was = fp(qol), bases(qol)
    saving(False)
    for what in (("base-upgrade", A), ("base-down", A), ("base-back", A, "shop", sid), ("base-back", A, "mailbox", key)):
        mark = qol.con.mark
        assert not qol.con.test("state", *what)["ok"], what
        assert "base-busy" in said(qol, mark, A), what
    assert not qol.con.test("state", "base-fall", A)["ok"], "a raid can't finish now either"
    assert bases(qol) == was and qol.con.block(*AT)["type"] == "bedrock"
    assert not shop(qol, sid)["lost"] and qol.con.block(*mail_at)["type"] == "smooth_stone"
    conserved(qol, before)
    # putting one up: C, far enough away
    far = X + 200
    saving(True)
    qol.scene.clear_area(far, Z, r=4)
    tp(qol, C, far + 2, Z)
    qol.scene.clear_inv(C)
    qol.con.test("state", "base-item", C, 1)
    time.sleep(1)
    saving(False)
    mark = qol.con.mark
    c.click_block(far, GROUND - 1, Z)
    wait(lambda: "base-busy" in said(qol, mark, C), "refused")
    assert base(qol, C) is None and held(qol, C, "bedrock") == 1 and qol.con.block(far, GROUND, Z)["type"] == "air"
    # and afterwards everything goes again
    saving(True)
    c.click_block(far, GROUND - 1, Z)
    wait(lambda: base(qol, C), "put up")
    assert held(qol, C, "bedrock") == 0
    for what in (("base-upgrade", A), ("base-back", A, "shop", sid), ("base-back", A, "mailbox", key), ("base-down", A)):
        assert qol.con.test("state", *what)["ok"], what
    assert held(qol, A, "diamond") == 4 and held(qol, A, "bedrock") == 1


def test_a_raid_that_ends_during_a_backup_ends_after_it(qol, three, saving):
    a, b, c = three
    place(qol, a, X, Z)
    aim(qol, C)
    with qol.override(FAST):
        raid(qol, c)
        saving(False)
        c.hit(AT, 9)
        assert base(qol, A) and qol.con.block(*AT)["type"] == "bedrock", "through, but nothing may be written"
        saving(True)
        c.hit(AT, 2)
        wait(lambda: base(qol, A) is None, "now it falls")
    c.let_go(AT)
    wait(lambda: held(qol, A, "bedrock") == 1, "and comes back once")
    time.sleep(4)
    assert held(qol, A, "bedrock") == 1 and not bases(qol)[A]["owed"]


# ------------------------------------------------------------------ 4. defenders who aren't there

def slot(n, i):
    n.c.send(SB["set_carried_item"], struct.pack(">h", i))


def awake(qol, *ns):
    """A real input each: another hotbar slot."""
    for n in ns:
        slot(n, 5)
        time.sleep(0.15)
        slot(n, 0)
    wait(lambda: not any(qol.con.test("state", "afk")[n.name] for n in ns), "awake")


def afk(qol, who):
    return qol.con.test("state", "afk")[who]


def test_afk_is_like_offline_but_only_after_a_while(qol, three):
    """Standing there AFK protects like being offline, no better; going AFK at the sight of a raider doesn't."""
    a, b, c = three
    place(qol, a, X, Z)
    aim(qol, C)
    awake(qol, a, b)
    time.sleep(1.5)                                    # (seen awake: it looks once a second)
    qol.con.clock(290)
    with qol.override({**FAST, "bases.raid.afk-minutes": 1}):
        time.sleep(1.5)                                # awake until just now ...
        qol.con.clock(11)
        wait(lambda: afk(qol, A) and afk(qol, B), "... both AFK now")
        raid(qol, c)                                   # a moment ago somebody was there: it starts
        c.hit(AT, 2)
        assert bases(qol)[A]["raid"]["progress"] > 0.1, "and goes on, AFK or not"
        c.let_go(AT)
        qol.con.test("reset", "bases")
        place(qol, a, X, Z)
        aim(qol, C)
        qol.con.clock(301)
        wait(lambda: afk(qol, A) and afk(qol, B), "both AFK again")
        time.sleep(1.5)
        qol.con.clock(61)                              # for longer than that: nobody is home
        qol.scene.clear_inv(C)
        mark = qol.con.mark
        assert "base-charge-nobody" in charge(qol, c)
        assert not [e for e in qol.con.logs("SMPBASE", mark) if e["event"] in ("alarm", "dm")]
        awake(qol, b)                                  # one friend is enough
        raid(qol, c)


@pytest.mark.parametrize("how", ["afk", "quit"])
def test_the_last_defender_goes_and_the_raid_goes_on(qol, three, nets, how):
    a, b, c = three
    qol.con.test("reset", "friends")                   # only the owner
    place(qol, a, X, Z)
    aim(qol, C)
    awake(qol, a)
    time.sleep(1.5)
    with qol.override(FAST):
        raid(qol, c)
        c.hit(AT, 2)
        if how == "quit":
            a.c.close()
        else:
            qol.con.clock(240)                         # (under the five minutes without a hit that would end it)
            c.hit(AT, 0.5)
            qol.con.clock(61)
            wait(lambda: afk(qol, A), "AFK in the middle of it")
        c.hit(AT, 9)
        wait(lambda: base(qol, A) is None, "it falls all the same")
        c.let_go(AT)
    if how == "quit":
        nets[A] = type(a)(qol, A)


# ------------------------------------------------------------------ 5. what could move or break it

def around(at=AT):
    x, y, z = at
    return [(x + dx, y + dy, z + dz) for dx in (-1, 0, 1) for dy in (0, 1) for dz in (-1, 0, 1) if (dx, dy, dz) != (0, 0, 0)]


def ring(qol, block="stone"):
    """The same blast or bite must reach these: a control."""
    for p in around():
        qol.scene.set(*p, block)


def broken(qol):
    return [p for p in around() if qol.con.block(*p)["type"].endswith("air")]


def still_there(qol):
    assert qol.con.block(*AT)["type"] == "bedrock" and base(qol, A)
    look(qol)


@pytest.fixture
def lonely(qol, three):
    a, *_ = three
    place(qol, a, X, Z)
    for i, n in enumerate((A, B, C)):
        tp(qol, n, X + 100 + i, Z)
    yield
    for kind in ("wither", "ender_dragon", "end_crystal", "item", "wither_skull", "area_effect_cloud"):
        qol.con.run(f"kill @e[type={kind}]")


def test_pistons_slime_and_honey(qol, lonely):
    x, y, z = AT
    s = qol.scene.set
    # pushing at it: the head stays in
    s(x - 1, y, z, "piston[facing=east]")
    s(x - 2, y, z, "redstone_block")
    time.sleep(0.8)
    assert "extended=false" in qol.con.block(x - 1, y, z)["data"]
    still_there(qol)
    # pulling: a sticky piston whose head touches it draws back alone
    s(x + 2, y, z, "sticky_piston[facing=west]")
    s(x + 3, y, z, "redstone_block")
    time.sleep(0.8)
    assert qol.con.block(x + 1, y, z)["type"] == "piston_head"
    s(x + 3, y, z, "air")
    time.sleep(0.8)
    assert qol.con.block(x + 1, y, z)["type"].endswith("air")
    still_there(qol)
    # slime and honey on top of it are pushed and pulled, and it stays
    for sticky in ("slime_block", "honey_block"):
        s(x, y + 1, z, sticky)
        s(x - 1, y + 1, z, "sticky_piston[facing=east]")
        s(x - 2, y + 1, z, "redstone_block")
        time.sleep(0.8)
        assert qol.con.block(x + 1, y + 1, z)["type"] == sticky, "the piston did push"
        still_there(qol)
        s(x - 2, y + 1, z, "air")
        time.sleep(0.8)
        assert qol.con.block(x, y + 1, z)["type"] == sticky, "and pull"
        still_there(qol)
        for dx in (-1, 0, 1):
            s(x + dx, y + 1, z, "air")


def with_and_without(qol, blow):
    """In the base nothing breaks, the block neither; the same thing on the same spot without a base does break the ring
    (so a green first half can't mean that nothing happened)."""
    n = blow(qol)
    assert max(n) == 0, f"a base: every block stays {n}"
    still_there(qol)
    qol.con.run("kill @e[type=!player,type=!item_display,type=!text_display]")
    qol.con.test("reset", "bases")
    n = blow(qol)
    assert min(n) > 3, f"no base: it does what it always does {n}"


def test_an_end_crystal(qol, lonely):
    x, y, z = AT

    def blow(qol):
        ring(qol)
        qol.scene.set(x, y + 1, z, "air")
        qol.con.run(f"summon end_crystal {x + 0.5} {y + 1} {z + 0.5}")
        time.sleep(0.3)
        before = len(broken(qol))
        qol.con.run("damage @e[type=end_crystal,limit=1] 5 minecraft:generic")
        time.sleep(1.5)
        return [len(broken(qol)) - before]
    with_and_without(qol, blow)


def test_a_wither(qol, lonely):
    qol.con.run("difficulty normal")
    x, y, z = AT

    def blow(qol):
        """Its birth, then its bite: a hurt wither breaks every block it touches."""
        ring(qol)
        before = len(broken(qol))
        qol.con.run(f"summon wither {x + 0.5} {y + 2} {z + 0.5} {{Invul:10}}")
        time.sleep(4)
        n = len(broken(qol)) - before
        ring(qol)
        for _ in range(8):
            qol.con.run(f"tp @e[type=wither] {x + 0.5} {y + 1} {z + 0.5}")
            qol.con.run("damage @e[type=wither,limit=1] 1 minecraft:generic")
            time.sleep(0.7)
        return [n, len(broken(qol)) - before]
    with_and_without(qol, blow)


def test_the_dragon(qol, lonely):
    x, y, z = AT

    def blow(qol):
        ring(qol, "dirt")
        before = n = len(broken(qol))
        for _ in range(12):
            qol.con.run("kill @e[type=ender_dragon]")
            qol.con.run(f"summon ender_dragon {x + 0.5} {y} {z + 0.5} {{DragonPhase:10}}")
            time.sleep(0.7)
            n = len(broken(qol))
            if n - before > 3:
                break
        return [n - before]
    with_and_without(qol, blow)


# ------------------------------------------------------------------ 6. the Nether and the End

@pytest.mark.parametrize("dim,world,y", [("the_nether", "qolworld_nether", 100), ("the_end", "qolworld_the_end", 60)])
def test_a_base_in_another_dimension(qol, three, dim, world, y):
    a, b, c = three
    x, z = 1500, 1500
    at = (x, y, z)
    there = f"execute in minecraft:{dim} run "

    def go(who, dx, dz, facing=None):
        import math
        ang = ""
        if facing:
            fx, fy, fz = facing[0] - (x + dx), facing[1] + 0.5 - (y + 1.62), facing[2] - (z + dz)
            ang = f" {-math.degrees(math.atan2(fx, fz)):.2f} {-math.degrees(math.atan2(fy, math.hypot(fx, fz))):.2f}"
        qol.con.run(there + f"tp {who} {x + dx + 0.5} {y} {z + dz + 0.5}{ang}")
        time.sleep(0.4)

    def block(p):
        return qol.con.block(*p, world=world)["type"]

    qol.con.run(there + f"forceload add {x - 16} {z - 16} {x + 16} {z + 16}", expect=r"(?i)chunk|force")
    qol.con.run(there + "gamerule spawn_mobs false")         # (the harness only says so for the overworld)
    qol.con.run(there + f"kill @e[type=!player,x={x},y={y},z={z},distance=..80]")
    # (walls and a roof first: the land is another one each run, and lava beside the cleared room ran in and burned the raider)
    qol.con.run(there + f"fill {x - 11} {y - 1} {z - 11} {x + 11} {y + 6} {z + 11} obsidian")
    qol.con.run(there + f"fill {x - 10} {y} {z - 10} {x + 10} {y + 5} {z + 10} air")
    qol.con.run(there + f"fill {x - 10} {y - 1} {z - 10} {x + 10} {y - 1} {z + 10} obsidian")
    try:
        for i, n in enumerate((A, B, C)):
            go(n, 2 + 2 * i, 6)
        time.sleep(4)                                    # (a new world: the server takes no clicks for the first three seconds)
        # C's shop and mailbox were there first
        s_at, m_at = (x + 5, y, z), (x + 5, y, z + 4)
        go(C, 5, 2, s_at)
        qol.con.run(there + f"setblock {s_at[0]} {y} {z} chest")
        qol.con.test("state", "shop-mark", C, *s_at)
        qol.con.test("state", "shop-sign", C)
        put(qol, C, "hotbar.1", "diamond", 1)
        put(qol, C, "hotbar.2", "emerald", 1)
        r = run(qol, C, kind="SETUP", x=s_at[0], y=y, z=z, type="SELL", sellSlot=1, paySlot=2, amount=1, price=1)
        assert r["ok"], r
        sid = r["shop"]
        qol.scene.clear_inv(C)
        put(qol, C, "hotbar.1", "diamond", 9)
        assert run(qol, C, kind="STOCK_IN", shop=sid, playerSlot=1)["ok"]
        qol.con.test("state", "mail-item", C)
        c.click_block(m_at[0], y - 1, m_at[2])
        wait(lambda: block(m_at) == "smooth_stone", "C's mailbox")
        # put up, with its border while it is in hand
        go(A, 2, 0, (x, y - 1, z))
        qol.con.test("state", "base-item", A, 0)
        bd = wait(lambda: (v := qol.con.test("state", "base-border", A))["shown"] and v, "the border")
        assert bd["parts"] == 12 and not bd["bad"], bd
        a.click_block(x, y - 1, z)
        got = wait(lambda: base(qol, A), "up")
        assert got == {"world": world, "x": x, "y": y, "z": z, "level": 0, "radius": 48} and block(at) == "bedrock"
        look(qol, at, dim)
        # nobody else's, by world: the same spot in the overworld belongs to nobody
        assert qol.con.test("state", "base-at", world, x + 48, z - 48)["owner"] == A
        assert qol.con.test("state", "base-at", "qolworld", x, z)["owner"] == ""
        # grow
        put(qol, A, "hotbar.3", "diamond", 16)
        assert qol.con.test("state", "base-upgrade", A)["ok"]
        assert held(qol, A, "diamond") == 0 and base(qol, A)["radius"] == 64
        # send back
        before = fp(qol)
        ids = {s["shop"]: s["id"] for s in qol.con.test("state", "base-strangers", A)["list"]}
        assert ids[True] == sid and len(ids) == 2, ids
        assert qol.con.test("state", "base-back", A, "shop", sid)["ok"]
        conserved(qol, before)
        r = run(qol, C, kind="COLLECT_LOST", shop=sid)
        assert r["ok"], r
        assert held(qol, C, "diamond") == 9, qol.con.inv(C)["slots"]
        conserved(qol, before)
        assert qol.con.test("state", "base-back", A, "mailbox", ids[False])["ok"]
        wait(lambda: held(qol, C, "smooth_stone") == 1, "C has the mailbox")
        assert block(m_at).endswith("air")
        # down and up again
        assert qol.con.test("state", "base-down", A)["ok"] and block(at).endswith("air")
        assert held(qol, A, "bedrock") == 1
        a.click_block(x, y - 1, z)
        assert wait(lambda: base(qol, A), "up again")["level"] == 1
        # raid
        go(C, 0, 2, at)
        with qol.override(FAST):
            qol.scene.clear_inv(C)
            raid(qol, c, at=(at[0] + 1, at[1] - 1, at[2] + 1))
            c.hit(at, 8)
            wait(lambda: base(qol, A) is None, "it fell")
        assert block(at).endswith("air")
        wait(lambda: held(qol, A, "bedrock") == 1, "and came back")
    finally:
        for n in (A, B, C):
            tp(qol, n, X, Z + 5)
        qol.con.run(there + "gamerule spawn_mobs true")
        qol.con.run(there + "forceload remove all")
        time.sleep(4)


# ------------------------------------------------------------------ 7. as configured

def test_a_raid_takes_eight_real_minutes(qol, three):
    """No override, no clock jump: the button held for eight minutes by the wall clock, the owner awake."""
    a, b, c = three
    place(qol, a, X, Z)
    tp(qol, A, X + 60, Z)
    aim(qol, C)
    raid(qol, c)
    t0 = time.time()
    c.dig(*AT)
    woke = 0
    while base(qol, A) and time.time() - t0 < 520:
        end = time.time() + 1
        while time.time() < end:
            c.swing()
            time.sleep(0.1)
        if time.time() - woke > 60:
            woke = time.time()
            awake(qol, a)
    took = time.time() - t0
    assert 478 <= took <= 492, f"{took:.0f} s"
    wait(lambda: held(qol, A, "bedrock") == 1, "back with its owner")
    assert held(qol, C, "bedrock") == 0 and bases(qol)[A]["wait"] > 3500_000
