"""The base alarm (docs/BASE-PROTECTION.md § 3b): who glows through walls and for whom, breaking it in a raid, when a private Discord message goes out and when not, what the game says instead,
that whoever sets it off notices nothing, where the block and its item go, and its menus by mouse, touch and controller.
The bot is the fake one (stack.py; `bot_answers` makes it say that a message can't be delivered); the real one's half is
bot/tests, the rules on their own are AlarmWatchTest. SMP_BASE_SHOTS=1 also takes the pictures of the block.
"""
import json
import os
import time
import uuid

import pytest
from PIL import Image

from mcclient import Reader, offline_uuid
from qol_fixtures import GROUND

from . import test_bases_client as ui
from .test_bases import (A, AT, B, C, FAST, X, Z, Hands, aim, base, bases, held, nets, place, raid, said, three, tp)   # noqa: F401
from .test_bases_client import home                    # noqa: F401
from .test_bases_crash import crew, kill_at           # noqa: F401
from .test_friends import wait
from .test_friends_client import cmd, fr
from .test_gamepad import A as PAD_A, STUB, Pad
from .test_mailbox_inputs import wake_cursor
from .test_shops import close_dialog, find
from .test_shops_core import sell_shop
from .test_shops_inputs import phone, widget_xy

G = GROUND
BELL = (X + 4, G, Z + 4)
OUT = X + 80


@pytest.fixture(autouse=True)
def answers(qol):
    qol.stack.bot_answers.clear()
    yield
    qol.stack.bot_answers.clear()


def alarm(qol, who=A):
    return (bases(qol).get(who) or {}).get("alarm") or {"up": False}      # (nothing kept at all once both blocks are down)


def dms(qol, since=0, kind="base-alarm"):
    return [e for e in qol.stack.bot_events[since:] if e.get("type") == kind]


def events(qol, mark, name):
    return [e for e in qol.con.logs("SMPBASE", mark) if e["event"] == name]


def put_alarm(qol, n, at=BELL):
    """`n` clicks the ground with an alarm in hand; returns the messages they got."""
    x, y, z = at
    qol.scene.clear_inv(n.name)
    qol.con.test("state", "alarm-item", n.name)
    tp(qol, n.name, x + 2, z)
    mark = qol.con.mark
    n.click_block(x, y - 1, z)
    wait(lambda: events(qol, mark, "alarm-place") or events(qol, mark, "alarm-refused"), "the click did something")
    time.sleep(0.3)
    return said(qol, mark, n.name)


@pytest.fixture
def watched(qol, three):
    """A's base with an alarm; everybody else is outside. A stands in it, B (a friend) and C (a stranger) don't."""
    a, b, c = three
    tp(qol, B, OUT, Z)
    tp(qol, C, OUT, Z + 4)
    place(qol, a, X, Z)
    assert "alarm-placed" in put_alarm(qol, a)
    qol.scene.clear_inv(A)
    yield a, b, c


def come_in(qol, who=C, x=X + 20):
    tp(qol, who, x, Z)


def go(qol, who=C):
    tp(qol, who, OUT, Z + 4)
    time.sleep(0.7)


def quiet(qol, since, seconds=5.0):
    time.sleep(seconds)
    assert dms(qol, since) == []


def test_a_stranger_comes_in_and_the_owner_gets_one_message(qol, watched):
    n, mark = len(qol.stack.bot_events), qol.con.mark
    come_in(qol)
    e = wait(lambda: dms(qol, n), "a private message", 10)
    assert e == [{"type": "base-alarm", "player": A, "people": 1}], "to the owner, and it doesn't say who"
    assert C not in str(e)
    assert said(qol, mark, A).count("alarm-line") == 1, "and a line in the game"
    # in and out over the border: the same visit
    for _ in range(3):
        go(qol)
        come_in(qol)
        time.sleep(3.6)
    qol.con.clock(300)
    time.sleep(4)
    assert len(dms(qol, n)) == 1 and said(qol, mark, A).count("alarm-line") == 1
    # whoever set it off heard nothing at all
    assert [k for k in said(qol, mark, C) if k != "hint-activity"] == []      # (that one comes from the clock's jump)
    # ten minutes outside: a new visit
    go(qol)
    qol.con.clock(601)
    come_in(qol)
    wait(lambda: len(dms(qol, n)) == 2, "a new visit", 10)


def test_who_comes_right_after_is_in_the_next_message_as_a_number(qol, watched):
    a, b, c = watched
    qol.con.test("reset", "friends")
    n = len(qol.stack.bot_events)
    come_in(qol)
    wait(lambda: len(dms(qol, n)) == 1, "the first", 10)
    come_in(qol, B)
    wait(lambda: alarm(qol)["waiting"] == 1, "seen, and kept for the next one", 10)
    assert len(dms(qol, n)) == 1
    qol.con.clock(121)
    wait(lambda: len(dms(qol, n)) == 2, "two minutes later", 10)


@pytest.mark.parametrize("who", ["friend", "spectator", "creative", "passing"])
def test_who_it_is_not_about(qol, watched, who):
    n, mark = len(qol.stack.bot_events), qol.con.mark
    if who == "friend":
        come_in(qol, B)
    elif who == "passing":
        come_in(qol)
        time.sleep(1.2)
        go(qol)
    else:
        qol.con.run(f"gamemode {who} {C}")
        come_in(qol)
    quiet(qol, n)
    assert not events(qol, mark, "alarm-seen")


def test_somebody_riding_through_is_not_a_visitor_until_they_stay(qol, watched):
    n = len(qol.stack.bot_events)
    w = "execute in minecraft:overworld run "
    qol.con.run(w + f'summon pig {OUT} {G} {Z + 6} {{NoAI:1b,Tags:["alarmride"]}}')      # (nobody mounts a strange animal inside)
    try:
        qol.con.run(f"ride {C} mount @e[type=pig,tag=alarmride,limit=1]", expect="started riding")
        qol.con.run(w + f"tp @e[type=pig,tag=alarmride,limit=1] {X + 20} {G} {Z}")
        quiet(qol, n, 7)
        wait(lambda: dms(qol, n), "fifteen seconds in there", 15)
    finally:
        qol.con.run(f"ride {C} dismount")
        qol.con.run("kill @e[type=pig,tag=alarmride]")


def test_customers_of_a_shop_in_there_are_left_alone(qol, watched):
    tp(qol, A, X + 10, Z - 6)
    sell_shop(qol, A, (X + 8, G, Z - 8), stock=8)
    qol.con.clock(1)
    n = len(qol.stack.bot_events)
    come_in(qol, x=X + 12)
    tp(qol, C, X + 10, Z - 8)
    time.sleep(4)
    quiet(qol, n, 4)
    # away from the shop: a minute to find it, then it is somebody looking around
    tp(qol, C, X - 30, Z + 30)
    quiet(qol, n, 5)
    with qol.override({"bases.alarm.shop-seconds": 6}):
        wait(lambda: dms(qol, n), "they look around", 12)


def test_an_offline_owner_gets_it_and_hears_of_it_later_when_discord_cannot(qol, watched, nets):
    a, b, c = watched
    a.c.close()
    wait(lambda: A not in qol.con.run("list", expect=r"There are \d+ of a max.*")[0], "A is gone")
    n, mark = len(qol.stack.bot_events), qol.con.mark
    come_in(qol)
    assert wait(lambda: dms(qol, n), "the case that matters", 10)[0]["player"] == A
    wait(lambda: events(qol, mark, "alarm-dm-sent"), "it got there")
    assert alarm(qol)["missed"] == 0
    go(qol)
    qol.con.clock(601)
    qol.stack.bot_answers["base-alarm"] = 409                 # their messages are closed
    come_in(qol)
    wait(lambda: alarm(qol)["missed"] == 1 and alarm(qol)["closed"], "kept for later", 10)
    go(qol)
    qol.con.clock(601)
    qol.stack.bot_answers["base-alarm"] = 502                 # Discord is down
    come_in(qol)
    wait(lambda: alarm(qol)["missed"] == 2, "that one too", 10)
    mark = qol.con.mark
    nets[A] = Hands(qol, A)
    wait(lambda: "alarm-missed-more" in said(qol, mark, A), "told when they are back", 15)
    assert "alarm-dm-closed" in said(qol, mark, A), "and how to open them"
    wait(lambda: alarm(qol)["missed"] == 0, "once")


def test_closed_messages_with_the_owner_online_are_said_once(qol, watched):
    qol.stack.bot_answers["base-alarm"] = 409
    mark = qol.con.mark
    come_in(qol)
    wait(lambda: "alarm-dm-closed" in said(qol, mark, A), "a note in the game", 10)
    assert alarm(qol)["missed"] == 0, "they had the line"
    go(qol)
    qol.con.clock(601)
    come_in(qol)
    wait(lambda: said(qol, mark, A).count("alarm-line") == 2, "the line comes every time", 10)
    time.sleep(1)
    assert said(qol, mark, A).count("alarm-dm-closed") == 1


def test_its_switches(qol, watched):
    a, b, c = watched
    n = len(qol.stack.bot_events)
    qol.con.test("state", "alarm-set", A, "off")
    come_in(qol)
    quiet(qol, n)
    assert not alarm(qol)["on"]
    qol.con.test("state", "alarm-set", A, "on")
    wait(lambda: dms(qol, n), "on again: somebody is there", 10)
    go(qol)
    qol.con.clock(601)
    qol.con.test("state", "alarm-set", A, "OFF")               # only the Discord half
    mark = qol.con.mark
    come_in(qol)
    wait(lambda: "alarm-line" in said(qol, mark, A), "the line stays", 10)
    assert len(dms(qol, n)) == 1
    go(qol)
    qol.con.clock(601)
    qol.con.test("state", "alarm-set", A, "AWAY")              # they are here
    a.c.look(40, 5)                                              # (the clock's jump made them AFK)
    wait(lambda: not qol.con.test("state", "afk")[A], "A is back")
    mark = qol.con.mark
    come_in(qol)
    wait(lambda: "alarm-line" in said(qol, mark, A), "the line", 10)
    time.sleep(1)
    assert len(dms(qol, n)) == 1
    go(qol)
    qol.con.clock(601)                                        # and now they are AFK
    wait(lambda: qol.con.test("state", "afk")[A], "A is AFK")
    come_in(qol)
    wait(lambda: len(dms(qol, n)) == 2, "AFK is away", 10)


def test_a_friend_who_asked_is_told_too_while_they_are_one(qol, watched, nets):
    a, b, c = watched
    mark = qol.con.mark
    come_in(qol)
    wait(lambda: "alarm-line" in said(qol, mark, A), "A hears it", 10)
    assert said(qol, mark, B) == [], "B is elsewhere and never asked"
    qol.con.test("state", "alarm-tell", B, A, "on")
    go(qol)
    qol.con.clock(601)
    come_in(qol)
    wait(lambda: "alarm-line-friend" in said(qol, mark, B), "now B does", 10)
    b.c.close()
    time.sleep(1.5)
    go(qol)
    qol.con.clock(601)
    n = len(qol.stack.bot_events)
    come_in(qol)
    wait(lambda: len(dms(qol, n)) == 2, "and on Discord while away", 10)
    assert {"type": "base-alarm", "player": B, "base": A, "people": 1} in dms(qol, n)
    nets[B] = Hands(qol, B)
    qol.con.test("reset", "friends")
    go(qol)
    qol.con.clock(601)
    n, mark = len(qol.stack.bot_events), qol.con.mark
    tp(qol, B, OUT, Z)
    come_in(qol)
    wait(lambda: dms(qol, n), "A's", 10)
    time.sleep(1)
    assert [e["player"] for e in dms(qol, n)] == [A]
    assert [k for k in said(qol, mark, B) if k != "hint-activity"] == []      # (the clock's jump makes C next to them AFK: its icon's hint)
    assert alarm(qol)["friends"] == 0


def test_a_raid_has_its_own_alarm(qol, watched):
    a, b, c = watched
    n, mark = len(qol.stack.bot_events), qol.con.mark
    aim(qol, C)
    raid(qol, c)
    quiet(qol, n, 5)
    assert len(dms(qol, n, "base-raid")) == 1, "the raid's message comes, once"
    assert "alarm-line" not in said(qol, mark, A)
    assert not qol.con.test("state", "alarm-down", A)["ok"], "and it stays up until it is over"
    qol.con.test("state", "alarm-set", A, "off")
    assert alarm(qol)["on"], "nor can it be switched off to hide it from who listens for it"


# ------------------------------------------------------------------ showing them
def shows(qol):
    return alarm(qol).get("shows", {})


def sits(qol, car):
    return next(x for x in qol.con.test("state", "garage")["cars"] if x["id"] == car)["riders"]


def last(n, who, since=0.0):
    """Does `n` see `who` glow right now, as far as the packets they got say?"""
    g = n.c.glows(who.c.entity_id, since)
    return bool(g) and g[-1][1]


def heads(n, since):
    """The last map message `n` got: {name: (x, z, flags)}, or None."""
    got = n.got(0, since)
    if not got:
        return None
    r, out = Reader(got[-1][1]), {}
    for _ in range(r.unpack(">h")[0]):
        uid = r.take(16)
        name = r.take(r.unpack(">H")[0]).decode()
        x, y, z, f = r.unpack(">iiib")
        out[name] = (x, z, f, uid)
    return out


def test_only_the_owners_side_sees_them_glow(qol, watched, request):
    a, b, c = watched
    d = Hands(qol, "base_d")                                   # another stranger, who sees C from outside the border
    request.addfinalizer(d.c.close)
    qol.con.run("gamemode survival base_d")
    tp(qol, "base_d", X + 52, Z)
    tp(qol, B, X + 53, Z + 3)
    t = time.time()
    come_in(qol, x=X + 40)
    wait(lambda: shows(qol) == {A: [C], B: [C]}, "for A and for A's friend, wherever they stand", 10)
    wait(lambda: last(a, c, t) and last(b, c, t), "the glow")
    # flags change on their own (sneaking, burning): the glow is back in the same moment, and never on anybody else's screen
    for on in ["on", "off"] * 5:
        qol.con.test("state", "friends-sneak", C, on)
        time.sleep(0.2)
    time.sleep(1.5)
    g = a.c.glows(c.c.entity_id, t)
    first = next(i for i, x in enumerate(g) if x[1])
    gaps = [g[i + 1][0] - g[i][0] for i in range(first, len(g) - 1) if not g[i][1]]
    assert len(gaps) >= 5 and max(gaps) < 0.045, f"dark for less than a tick: {gaps}"
    assert g[-1][1]
    for other in (c, d):
        assert not any(x[1] for x in other.c.glows(c.c.entity_id)), other.name
    assert d.c.glows(c.c.entity_id, t), "D was told about the sneaking, so D's packets were really looked at"
    # out: dark at once
    go(qol)
    wait(lambda: not last(a, c) and not last(b, c), "dark again", 3)
    assert shows(qol) == {}


def test_the_mark_on_the_maps_comes_and_goes(qol, watched):
    a, b, c = watched
    qol.con.run(f"gamemode survival {A}")
    t = time.time()
    come_in(qol)
    h = wait(lambda: (heads(a, t) or {}).get("intruder"), "a mark on A's maps", 10)
    assert (h[0], h[1], h[2]) == (X + 20, Z, 2)
    assert C not in heads(a, t) and h[3] != uuid.UUID(bytes=offline_uuid(C)).bytes, "it doesn't say who"
    assert "intruder" in heads(b, t) and not c.got(0, t)
    t = time.time()
    go(qol)
    wait(lambda: (g := heads(a, t)) is not None and "intruder" not in g, "gone with them", 2)
    assert (OUT, Z + 4) not in [v[:2] for v in heads(a, t).values()], "nor where they went, under any name"
    # a friendship that ends, ends it
    come_in(qol)
    wait(lambda: "intruder" in (heads(b, t) or {}), "B again", 5)
    t = time.time()
    qol.con.test("reset", "friends")
    wait(lambda: B not in shows(qol) and not last(b, c), "B isn't a friend any more", 3)
    g = heads(b, t)
    assert g is not None and "intruder" not in g


@pytest.mark.parametrize("how", ["invisible", "customer", "spectator", "off", "relog", "nether"])
def test_who_glows_and_who_does_not(qol, watched, nets, how):
    a, b, c = watched
    if how == "customer":
        tp(qol, A, X + 10, Z - 6)
        sell_shop(qol, A, (X + 8, G, Z - 8), stock=8)
        tp(qol, C, X + 10, Z - 8)
        time.sleep(6)
        assert shows(qol) == {}, "a customer"
        with qol.override({"bases.alarm.shop-seconds": 5}):
            tp(qol, C, X - 30, Z + 30)
            wait(lambda: shows(qol).get(A) == [C], "looking around in there", 10)
            tp(qol, C, X + 10, Z - 8)
            wait(lambda: shows(qol) == {}, "a customer again", 3)
        return
    if how == "invisible":
        qol.con.run(f"effect give {C} invisibility 60")
    if how == "off":
        qol.con.test("state", "alarm-set", A, "off")
    if how == "spectator":
        qol.con.run(f"gamemode spectator {C}")
    come_in(qol)
    if how in ("off", "spectator"):
        time.sleep(5)
        assert shows(qol) == {} and not last(a, c)
        return
    wait(lambda: last(a, c), "shown, potion or not", 10)
    if how == "relog":
        nets[A].c.close()
        time.sleep(1.5)
        a = nets[A] = Hands(qol, A)
        tp(qol, A, X + 5, Z)
        wait(lambda: last(a, c), "and after a relog of who looks", 10)
        c.c.close()
        wait(lambda: C not in str(shows(qol)), "gone with who is looked at", 5)
        c = nets[C] = Hands(qol, C)
        come_in(qol)
        wait(lambda: last(a, c), "back: the same visit", 10)
    if how == "nether":
        qol.con.run(f"execute in minecraft:the_nether run tp {A} 0.5 100 0.5")
        wait(lambda: A not in shows(qol), "another world: nothing", 5)
        t = time.time()
        time.sleep(1.5)
        assert "intruder" not in (heads(a, t) or {})
        tp(qol, A, X + 5, Z)
        wait(lambda: last(a, c, t), "and back", 10)


def test_an_intruder_in_a_car_glows_like_on_foot(qol, watched, request):
    """In a real car on the land: after the 15 s of somebody driving through, not before; and it ends with them."""
    a, b, c = watched
    tp(qol, B, X + 53, Z + 3)                                  # (from X + 80 the server doesn't send B anybody at X + 20: too far)
    request.addfinalizer(lambda: qol.con.test("reset", "garage"))
    car = qol.con.test("state", "garage-spawn", C, "cagouille", OUT + 10, G, Z)["id"]
    qol.con.test("state", "garage-seat", C, car, 1)           # (the passenger: these clients can't drive)
    time.sleep(1)
    t = time.time()
    qol.con.test("state", "garage-jump", car, X + 20, G, Z)
    time.sleep(1)
    assert C in sits(qol, car) and abs(qol.con.player(C)["x"] - X - 20) < 4
    time.sleep(7)
    assert shows(qol) == {} and not last(a, c, t), "driving through"
    wait(lambda: shows(qol) == {A: [C], B: [C]}, "they stayed", 15)
    wait(lambda: last(a, c, t), "the glow, in the car, for A", 3)
    wait(lambda: last(b, c, t), "the glow, in the car, for B", 3)
    assert not any(x[1] for x in c.c.glows(c.c.entity_id))
    wait(lambda: "intruder" in (heads(a, t) or {}), "the mark on A's maps (once a second)", 3)
    assert C in sits(qol, car)


def test_raiders_find_it_break_it_and_are_hidden_until_it_is_over(qol, watched, nets):
    a, b, c = watched
    tp(qol, C, X + 3, Z + 3)
    mark, t = qol.con.mark, time.time()
    raid(qol, c)
    wait(lambda: last(a, c, t) and "alarm-seen" in said(qol, mark, C), "a raider is seen at once, and told", 5)
    wait(lambda: "alarm-near" in said(qol, mark, C), "how far it is", 6)
    assert said(qol, mark, C).count("alarm-seen") == 1
    tp(qol, C, BELL[0], BELL[2] + 2, facing=BELL)
    c.hit(BELL, 4)
    c.let_go(BELL)
    assert not alarm(qol)["broken"], "not that fast"
    c.hit(BELL, 11.5)
    assert alarm(qol)["broken"] and "alarm-broken-raider" in said(qol, mark, C)
    assert "alarm-broken" in said(qol, mark, A) and "alarm-broken-friend" in said(qol, mark, B)
    wait(lambda: shows(qol) == {} and not last(a, c), "hidden", 3)
    t = time.time()
    time.sleep(2)
    assert "intruder" not in (heads(a, t) or {})
    assert held(qol, C, "bedrock") == 0 and qol.con.block(*BELL)["type"] == "bedrock", "nothing to pick up, nothing to give back twice"
    qol.con.clock(301)                                         # nobody does anything for five minutes: it failed
    wait(lambda: not bases(qol)[A]["raid"] and not bases(qol)[A]["restoring"], "over", 20)
    st = alarm(qol)
    assert st["up"] and st["on"] and not st["broken"], "whole again"
    assert held(qol, A, "bedrock") == 0 and not bases(qol)[A]["owed"]


def test_walled_in_it_shows_nobody(qol, watched):
    a, b, c = watched
    x, y, z = BELL
    since, mark = len(qol.stack.bot_events), qol.con.mark
    around = [(x + 1, y, z), (x - 1, y, z), (x, y, z + 1), (x, y, z - 1), (x, y + 1, z)]
    try:
        for q in around:
            qol.scene.set(*q, "stone")
        come_in(qol)
        wait(lambda: dms(qol, since), "the message still comes", 10)
        time.sleep(1.2)
        assert not alarm(qol)["open"] and shows(qol) == {}
        assert said(qol, mark, A).count("alarm-walled-in") == 1, "A learns why nobody glows"
        qol.scene.set(*around[0], "air")
        qol.scene.set(around[0][0], y + 1, z, "air")
        wait(lambda: shows(qol).get(A) == [C], "a side open again", 3)
        # and nobody puts one up without
        assert qol.con.test("state", "alarm-down", A)["ok"]
        qol.scene.set(*around[0], "stone")
    finally:
        for q in around:
            qol.scene.set(*q, "air")


def test_the_base_falls_and_the_alarm_comes_back_with_the_block(qol, watched):
    a, b, c = watched
    aim(qol, C)
    with qol.override(FAST):
        raid(qol, c)
        c.hit(AT, 8)
    wait(lambda: base(qol, A) is None, "it fell")
    wait(lambda: held(qol, A, "bedrock") == 2, "the block and its alarm, in A's hands")
    assert held(qol, C, "bedrock") == 0 and not alarm(qol)["up"] and not bases(qol)[A]["owed"]
    wait(lambda: qol.con.block(*BELL)["type"] == "air", "nothing stays behind")
    n = len(qol.stack.bot_events)
    quiet(qol, n)


def test_what_it_costs(qol):
    """2 diamond blocks, 4 gold blocks, 2 ender pearls, a redstone block (owner, 12-28), and no other recipe takes them."""
    grid = "GOLD_BLOCK ENDER_PEARL GOLD_BLOCK DIAMOND_BLOCK REDSTONE_BLOCK DIAMOND_BLOCK GOLD_BLOCK ENDER_PEARL GOLD_BLOCK"
    assert qol.con.test("state", "base-crafts-to", grid)["recipe"] == "smp:base_alarm"


def test_it_waits_for_an_owner_who_was_away_and_has_no_room(qol, watched, nets):
    a, b, c = watched
    aim(qol, C)
    fill = [f"hotbar.{i}" for i in range(9)] + [f"inventory.{i}" for i in range(27)]
    for s in fill:
        qol.con.run(f"item replace entity {A} {s} with stone 64")
    with qol.override(FAST):
        raid(qol, c)
        a.c.close()
        c.hit(AT, 8)
    wait(lambda: base(qol, A) is None, "it fell, with a friend there")
    owed = lambda: sorted(o["kind"] for o in bases(qol)[A]["owed"])
    time.sleep(4)
    assert owed() == ["ALARM", "BASE"], "they wait"
    mark = qol.con.mark
    nets[A] = Hands(qol, A)
    wait(lambda: "base-back-room" in said(qol, mark, A), "no room: said so", 15)
    assert owed() == ["ALARM", "BASE"] and held(qol, A, "bedrock") == 0
    qol.con.run(f"item replace entity {A} hotbar.3 with air")
    wait(lambda: held(qol, A, "bedrock") == 1, "room for one: one", 10)
    assert len(owed()) == 1
    qol.con.run(f"item replace entity {A} hotbar.5 with air")
    wait(lambda: held(qol, A, "bedrock") == 2 and not owed(), "and the other", 10)


def test_the_item_survives_lava(qol, watched):
    x, z = X + 30, Z + 30
    tp(qol, A, x + 2, z)
    qol.scene.clear_inv(A)
    qol.con.test("state", "alarm-item", A)
    qol.scene.fill(x, G - 1, z, x, G - 1, z, "lava")
    try:
        qol.con.test("state", "base-drop", A, x, G, z)
        qol.con.run(f"summon item {x + 0.5} {G} {z + 0.5} {{Item:{{id:\"stone\",count:1}}}}")
        time.sleep(4)
        near = f"@e[type=item,x={x},y={G},z={z},distance=..4]"
        got = qol.con.run(f"execute in minecraft:overworld run execute if entity {near}", expect=r"Test (?:passed\D*(\d+)|failed)")[1]
        assert int(got or 0) == 1, "the stone burned, the alarm didn't"
    finally:
        qol.con.run(f"execute in minecraft:overworld run kill @e[type=item,x={x},y={G},z={z},distance=..4]")
        qol.scene.fill(x, G - 1, z, x, G - 1, z, "grass_block")


def test_where_it_goes_and_who_may(qol, three):
    a, b, c = three
    assert "alarm-no-base" in put_alarm(qol, a)
    assert held(qol, A, "bedrock") == 1, "a refusal keeps the item"
    place(qol, a, X, Z)
    assert "alarm-friends-base" in put_alarm(qol, b, (X + 8, G, Z))
    far = (X + 60, G, Z)
    assert "alarm-outside" in put_alarm(qol, a, far)
    assert "alarm-placed" in put_alarm(qol, a)
    assert held(qol, A, "bedrock") == 0 and qol.con.block(*BELL)["type"] == "bedrock"
    assert "alarm-have" in put_alarm(qol, a, (X + 8, G, Z)) and held(qol, A, "bedrock") == 1
    qol.scene.clear_inv(A)
    assert qol.con.test("state", "alarm-down", A)["ok"]
    assert held(qol, A, "bedrock") == 1 and qol.con.block(*BELL)["type"] == "air"
    # with the base: both, or neither when there is no room for both
    put_alarm(qol, a)
    qol.scene.clear_inv(A)
    for s in [f"hotbar.{i}" for i in range(9)] + [f"inventory.{i}" for i in range(27)]:
        if s != "hotbar.4":
            qol.con.run(f"item replace entity {A} {s} with dirt 64")
    assert not qol.con.test("state", "base-down", A)["ok"], "room for one of two"
    assert base(qol, A) and alarm(qol)["up"] and held(qol, A, "bedrock") == 0
    qol.con.run(f"item replace entity {A} hotbar.5 with air")
    assert qol.con.test("state", "base-down", A)["ok"]
    assert held(qol, A, "bedrock") == 2 and not alarm(qol)["up"]


def bells(qol):
    r = bases(qol).get(A) or {}
    return held(qol, A, "bedrock") + (1 if r.get("base") else 0) + (1 if r.get("alarm", {}).get("up") else 0) + len(r.get("owed") or [])


@pytest.mark.parametrize("point", ["WRITTEN", "SAVED"])
@pytest.mark.parametrize("what", ["up", "down", "with the base", "fall"])
def test_kill_9(qol, crew, what, point):
    n = crew()
    place(qol, n[A], X, Z)
    if what == "up":
        qol.con.test("state", "alarm-item", A)
        tp(qol, A, BELL[0] + 2, BELL[2])
    else:
        put_alarm(qol, n[A])
    qol.con.run("save-all flush", expect="Saved the game")
    if what == "up":
        kill_at(qol, point, start=lambda: n[A].click_block(BELL[0], G - 1, BELL[2]))
    else:
        kill_at(qol, point, {"down": "alarm-down", "with the base": "base-down", "fall": "base-fall"}[what], A)
    crew(again=True)
    time.sleep(5)
    assert bells(qol) == 2, "one block and one alarm"
    up = alarm(qol)["up"]
    if what != "fall":
        assert up is ((what == "up") == (point == "SAVED"))
    wait(lambda: qol.con.block(*BELL)["type"] == ("bedrock" if up else "air"), "the world follows the file")
    assert qol.con.block(*AT)["type"] == ("bedrock" if base(qol, A) else "air")


def test_a_restart_keeps_it_and_who_was_not_told_yet(qol, crew):
    n = crew()
    place(qol, n[A], X, Z)
    go(qol)
    put_alarm(qol, n[A])
    qol.con.test("state", "alarm-set", A, "AWAY")
    n[A].c.close()
    wait(lambda: A not in qol.con.run("list", expect=r"There are \d+ of a max.*")[0], "A is gone")
    qol.stack.bot_answers["base-alarm"] = 409
    come_in(qol)
    wait(lambda: alarm(qol)["missed"] == 1, "nobody could be told", 10)
    qol.restart_server()
    st = alarm(qol)
    assert st["up"] and st["on"] and st["dm"] == "AWAY" and st["missed"] == 1 and st["closed"]
    mark = qol.con.mark
    crew(again=True)
    assert qol.con.block(*BELL)["type"] == "bedrock"
    wait(lambda: "alarm-missed" in said(qol, mark, A), "told now", 15)
    # C logged in inside: the same rules as walking in
    wait(lambda: [e for e in events(qol, mark, "alarm-seen") if e["player"] == C], "C stands in there", 15)


def smash(qol, c):
    """C, a raider, breaks A's alarm by hand."""
    raid(qol, c)
    tp(qol, C, BELL[0], BELL[2] + 2, facing=BELL)
    c.hit(BELL, 11.5)
    assert alarm(qol)["broken"]


def test_kill_9_in_a_raid_with_the_alarm_broken(qol, crew):
    n = crew()
    place(qol, n[A], X, Z)
    assert "alarm-placed" in put_alarm(qol, n[A])
    qol.scene.clear_inv(A)
    smash(qol, n[C])
    qol.con.run("save-all flush", expect="Saved the game")
    qol.restart_server(hard=True)
    crew(again=True)
    st = alarm(qol)
    assert st["up"] and st["on"] and not st["broken"], "whole again: the raid ended with the server"
    assert qol.con.block(*BELL)["type"] == "bedrock" and held(qol, A, "bedrock") + held(qol, C, "bedrock") == 0
    assert not bases(qol)[A]["owed"]


def test_a_broken_alarm_comes_home_when_the_base_falls(qol, watched):
    a, b, c = watched
    aim(qol, C)
    with qol.override(FAST):
        smash(qol, c)
        tp(qol, C, X + 3, Z, facing=AT)
        c.hit(AT, 8)
    wait(lambda: base(qol, A) is None, "it fell")
    wait(lambda: held(qol, A, "bedrock") == 2, "the block and its alarm, once each")
    assert held(qol, C, "bedrock") == 0 and qol.con.block(*BELL)["type"] == "air" and not bases(qol)[A]["owed"]


# ------------------------------------------------------------------ as players meet it (browsers)
UA, UB, UC = ui.A, ui.B, ui.C
UX, UZ = ui.X, ui.Z
SPOT = (UX - 2, G, UZ + 4)


def click_up(qol, p):
    """Puts it up with the use button, two blocks from where it goes."""
    qol.scene.clear_inv(p.name)
    qol.con.test("state", "alarm-item", p.name)
    time.sleep(0.3)
    p.aim(SPOT[0] - 2, G, SPOT[2], at=(SPOT[0], G - 1, SPOT[2]), dy=0.95)
    p.use()
    wait(lambda: bases(qol)[p.name]["alarm"]["up"], "the alarm")
    if ui.wait_card(qol, p, "alarm", 25):
        p.screenshot("alarm-card")
        close_dialog(p)
    time.sleep(1.6)


def open_alarm(qol, p):
    p.aim(SPOT[0] - 2, G, SPOT[2], at=SPOT)
    n = len(p.g.screens)
    p.use()
    ui.wait_screen(p, "Dialog", n, timeout=40)
    p.page.wait_for_timeout(400)


def test_the_whole_way_by_mouse(qol, home):
    pa, pc = home
    ui.put_up(qol, pa)
    ui.open_menu(qol, pa)
    ui.press(pa, "alarm · none yet")
    find(pa, lambda s: s.startswith("next: craft one"))
    pa.page.wait_for_timeout(400)
    pa.screenshot("alarm-menu-none")
    for _ in range(2):                                         # (back to the base menu, and out of that one)
        close_dialog(pa)
        pa.page.wait_for_timeout(1500)
    click_up(qol, pa)
    if os.environ.get("SMP_BASE_SHOTS"):
        qol.con.run(f"tp {UA} {SPOT[0] - 2}.5 {G} {SPOT[2] + 2}.5 -130 25")
        pa.page.wait_for_timeout(2500)
        pa.screenshot("alarm-block-on")
    open_alarm(qol, pa)
    pa.screenshot("alarm-menu")
    ui.press(pa, "discord · always")
    find(pa, lambda s: s == "discord · when away")
    assert bases(qol)[UA]["alarm"]["dm"] == "AWAY"
    pa.page.wait_for_timeout(400)
    ui.press(pa, "switch it off")
    find(pa, lambda s: s == "switch it on")
    assert not bases(qol)[UA]["alarm"]["on"]
    pa.page.wait_for_timeout(400)
    pa.screenshot("alarm-menu-off")
    n, mark = len(qol.stack.bot_events), qol.con.mark
    ui.press(pa, "send a test")
    wait(lambda: dms(qol, n) == [{"type": "base-alarm", "player": UA, "people": 1, "test": True}], "a real message")
    wait(lambda: "alarm-test-sent" in said(qol, mark, UA), "and that it was sent")
    if os.environ.get("SMP_BASE_SHOTS"):
        qol.con.run(f"tp {UA} {SPOT[0] - 2}.5 {G} {SPOT[2] + 2}.5 -130 25")
        pa.page.wait_for_timeout(2500)
        pa.screenshot("alarm-block-off")
    open_alarm(qol, pa)
    ui.press(pa, "take it down")
    wait(lambda: not bases(qol)[UA]["alarm"]["up"], "down")
    assert held(qol, UA, "bedrock") == 1


def red(im):
    """Pixels in the mark's red (BLOOD, C0504D)."""
    return sum(1 for q in im.getdata() if abs(q[0] - 0xC0) < 6 and abs(q[1] - 0x50) < 6 and abs(q[2] - 0x4D) < 6)


def test_friend_and_intruder_side_by_side_on_the_maps(qol, home):
    """A friend keeps their face in a square; an intruder is a red diamond with a "!", drawn over a friend beside them, pinned to the edge when far."""
    pa, pc = home
    ui.put_up(qol, pa)
    click_up(qol, pa)
    qol.scene.clear_inv(UA)
    pc.g.page.wait_for_timeout(300)
    b = Hands(qol, "base_b")
    try:
        qol.con.test("state", "friends-make", UA, "base_b")
        qol.con.run(f"tp base_b {UX + 8}.5 {G} {UZ}.5")
        qol.con.run(f"tp {UC} {UX + 14}.5 {G} {UZ + 2}.5 90 0")
        qol.con.run(f"tp {UA} {UX}.5 {G} {UZ}.5 -90 0")
        wait(lambda: sorted((x["name"], x["intruder"]) for x in fr(pa)["heads"]) == [("base_b", False), ("intruder", True)], "both", 15)
        pa.page.wait_for_timeout(1500)
        pa.screenshot("alarm-maps-friend-and-intruder")
        cmd(pa, "worldmap")
        pa.page.wait_for_timeout(1500)
        pa.screenshot("alarm-worldmap-friend-and-intruder")
        cmd(pa, "worldmap off")
        qol.con.run(f"tp {UA} {UX - 200}.5 {G} {UZ}.5 -90 0")          # (the map's edge)
        pa.page.wait_for_timeout(3000)
        im = Image.open(pa.screenshot("alarm-maps-far")).convert("RGB")
        assert red(im.crop((im.width * 3 // 4, 0, im.width, im.height // 3))) > 40, "pinned to the edge"
    finally:
        b.c.close()


def test_an_intruder_in_a_car_glows_in_the_real_client(qol, home):
    pa, pc = home
    ui.put_up(qol, pa)
    click_up(qol, pa)
    qol.con.test("state", "alarm-set", UA, "off")
    qol.scene.clear_inv(UA)
    qol.scene.fill(UX + 6, G, UZ - 12, UX + 6, G + 5, UZ + 12, "stone")
    try:
        car = qol.con.test("state", "garage-spawn", UC, "cagouille", UX + 12, G, UZ)["id"]
        qol.con.test("state", "garage-seat", UC, car, 0)
        qol.con.run(f"tp {UA} {UX + 1}.5 {G} {UZ}.5 -90 0")
        pa.page.wait_for_timeout(2500)
        dark = Image.open(pa.screenshot("alarm-glow-car-before")).convert("RGB")
        qol.con.test("state", "alarm-set", UA, "on")
        wait(lambda: alarm(qol, UA)["shows"] == {UA: [UC]}, "shown", 25)
        pa.page.wait_for_timeout(2500)
        lit = Image.open(pa.screenshot("alarm-glow-car")).convert("RGB")
        assert UC in sits(qol, car)
        w, h = lit.size
        white = lambda im: sum(1 for q in im.crop((w * 7 // 20, h * 35 // 100, w * 13 // 20, h * 65 // 100)).getdata() if min(q) > 215)
        assert white(lit) > white(dark) + 60, (white(dark), white(lit))      # (as for somebody on foot)
    finally:
        qol.con.test("reset", "garage")
        qol.scene.fill(UX + 6, G, UZ - 12, UX + 6, G + 5, UZ + 12, "air")


@pytest.mark.parametrize("pack", ["", "ComplementaryReimagined_r5.10.zip"])
def test_the_glow_through_a_wall_and_the_mark_on_the_map(qol, home, pack):
    """Real clients: the owner sees the stranger's outline through stone; the stranger sees nothing on themselves."""
    pa, pc = home
    if pack:
        manifest = json.loads((qol.stack.site / "smp-packs" / "manifest.json").read_text())
        if pack not in [e["file"] for e in manifest["shaderpacks"]]:
            if os.environ.get("SMP_REQUIRE_REAL_PACKS"):
                pytest.fail("this site has the test packs only")
            pytest.skip("site built with test packs only (PACKS_DIR); needs the curated packs")
    ui.put_up(qol, pa)
    click_up(qol, pa)
    qol.con.test("state", "alarm-set", UA, "off")
    qol.scene.clear_inv(UA)
    qol.scene.fill(UX + 6, G, UZ - 12, UX + 6, G + 5, UZ + 12, "stone")
    try:
        qol.con.run(f"tp {UC} {UX + 11}.5 {G} {UZ}.5 90 0")
        qol.con.run(f"tp {UA} {UX + 1}.5 {G} {UZ}.5 -90 0")
        if pack:
            pa.g.js("(n) => window.__shaderPack(n)", pack)
            pa.g.wait_until(lambda: (pa.g.js("() => window.__shaderPackStatus()") or "\n").split("\n")[1].strip() == "Active", "the shader pack", 60000)
        pa.page.wait_for_timeout(4000)
        name = "shaders" if pack else "vanilla"
        dark = Image.open(pa.screenshot(f"alarm-glow-{name}-before")).convert("RGB")
        qol.con.test("state", "alarm-set", UA, "on")
        wait(lambda: alarm(qol, UA)["shows"] == {UA: [UC]}, "shown", 10)
        pa.page.wait_for_timeout(2500)
        lit = Image.open(pa.screenshot(f"alarm-glow-{name}")).convert("RGB")
        w, h = lit.size
        box = (w * 9 // 20, h * 42 // 100, w * 11 // 20, h * 65 // 100)      # the middle, over the chat: plain wall before, the outline now
        white = lambda im: sum(1 for q in im.crop(box).getdata() if min(q) > 215)
        assert white(lit) > white(dark) + 60, (white(dark), white(lit))
        pc.screenshot(f"alarm-glow-{name}-intruder")
        if not pack:
            assert [(h["name"], h["x"], h["z"], h["intruder"]) for h in fr(pa)["heads"]] == [("intruder", UX + 11.5, UZ + 0.5, True)] and fr(pc)["heads"] == []
            assert red(lit.crop((w * 3 // 4, 0, w, h // 3))) > 60 and red(dark.crop((w * 3 // 4, 0, w, h // 3))) == 0, "the red mark on the minimap"
            cmd(pa, "worldmap")
            pa.page.wait_for_timeout(1500)
            big = Image.open(pa.screenshot("alarm-worldmap")).convert("RGB")
            assert red(big) > 100, "and on the world map"
            cmd(pa, "worldmap off")
            pa.page.wait_for_timeout(500)
        qol.con.run(f"tp {UC} {UX + 80}.5 {G} {UZ}.5")
        pa.page.wait_for_timeout(2500)
        gone = Image.open(pa.screenshot(f"alarm-glow-{name}-gone")).convert("RGB")
        assert white(gone) < white(dark) + 30, "and gone with them"
    finally:
        if pack:
            pa.g.js("(n) => window.__shaderPack(n)", "")
        qol.scene.fill(UX + 6, G, UZ - 12, UX + 6, G + 5, UZ + 12, "air")


def test_a_raider_finds_and_breaks_it_with_the_mouse(qol, home):
    pa, pc = home
    ui.put_up(qol, pa)
    click_up(qol, pa)
    qol.scene.clear_inv(UA)
    qol.con.run(f"tp {UA} {UX}.5 {G} {UZ + 12}.5 180 20")
    mark = qol.con.mark
    ui.start_raid(qol, pc)
    wait(lambda: {"alarm-seen", "alarm-near"} <= set(said(qol, mark, UC)), "told, and how far it is", 10)
    pc.aim(SPOT[0] - 2, G, SPOT[2], at=SPOT)
    pc.page.wait_for_timeout(1200)
    pc.screenshot("alarm-raid-near")
    pc.grab()
    pc.page.mouse.down(button="left")
    try:
        pc.page.wait_for_timeout(4000)
        pc.screenshot("alarm-raid-breaking")
        wait(lambda: alarm(qol, UA)["broken"], "ten seconds with the button held", 15)
    finally:
        pc.page.mouse.up(button="left")
    pc.page.wait_for_timeout(1200)
    pc.screenshot("alarm-raid-broken")
    pa.screenshot("alarm-raid-broken-owner")
    assert alarm(qol, UA)["shows"] == {}


def test_a_strangers_click_says_nothing_about_an_alarm_a_friend_can_ask_in(qol, home):
    pa, pc = home
    ui.put_up(qol, pa)
    click_up(qol, pa)
    pc.aim(SPOT[0] + 2, G, SPOT[2], at=SPOT)
    mark = qol.con.mark
    pc.use()
    time.sleep(1.5)
    assert ui.pages(qol, mark, UC) == [] and not [k for k in said(qol, mark, UC) if k.startswith("alarm")]
    qol.con.test("state", "friends-make", UA, UC)
    n = len(pc.g.screens)
    pc.use()
    ui.wait_screen(pc, "Dialog", n, timeout=40)
    pc.page.wait_for_timeout(400)
    pc.screenshot("alarm-menu-friend")
    ui.press(pc, "tell me too")
    wait(lambda: bases(qol)[UA]["alarm"]["friends"] == 1, "asked")
    find(pc, lambda s: s == "stop telling me")


def test_on_a_phone(qol, home):
    pa, pc = home
    ui.put_up(qol, pa)
    click_up(qol, pa)
    ctx, g, p, f = phone(qol, UA, (844, 390))
    try:
        qol.scene.clear_inv(UA)
        qol.con.run(f"tp {UA} {SPOT[0] - 2}.5 {G} {SPOT[2]}.5 -90 32")      # (no mouse to look around with)
        p.page.wait_for_timeout(800)
        n = len(g.screens)
        f.tap(*ui.center(g, ".st-use"))
        ui.wait_screen(p, "Dialog", n, timeout=40)
        p.page.wait_for_timeout(600)
        p.screenshot("alarm-phone-menu")
        f.tap(*widget_xy(p, "switch it off", exact=False))
        wait(lambda: not bases(qol)[UA]["alarm"]["on"], "off with a tap")
    finally:
        ctx.close()
        time.sleep(1.5)


def test_with_a_controller(qol, home):
    p, pc = home
    ui.put_up(qol, p)
    click_up(qol, p)
    qol.scene.clear_inv(UA)
    p.aim(SPOT[0] - 2, G, SPOT[2], at=SPOT)
    p.g.js(STUB)
    pad = Pad(p)
    pad.neutral()
    p.page.wait_for_timeout(300)
    try:
        n = len(p.g.screens)
        pad.tap(ui.LT)
        ui.wait_screen(p, "Dialog", n, timeout=40)
        p.page.wait_for_timeout(500)
        assert wake_cursor(pad) is not None, "no controller cursor on the alarm's menu"
        pad.steer_to(list(widget_xy(p, "switch it off", exact=False)))
        pad.tap(PAD_A)
        wait(lambda: not bases(qol)[UA]["alarm"]["on"], "off with the controller")
    finally:
        pad.neutral()
        p.g.js("() => { if (window.__smpRealPads) navigator.getGamepads = window.__smpRealPads; }")
        p.page.wait_for_timeout(200)


def test_the_hint_comes_once(qol, home):
    pa, pc = home
    ui.put_up(qol, pa)
    qol.con.run(f"tp {UA} {UX + 80}.5 {G} {UZ}.5")
    time.sleep(1)
    qol.con.clock(31 * 60)
    mark = qol.con.mark
    qol.con.run(f"tp {UA} {UX + 5}.5 {G} {UZ}.5")
    wait(lambda: "hint-base-alarm" in said(qol, mark, UA), "that there is one", 15)
    for _ in range(2):
        qol.con.run(f"tp {UA} {UX + 80}.5 {G} {UZ}.5")
        time.sleep(1)
        qol.con.run(f"tp {UA} {UX + 5}.5 {G} {UZ}.5")
        time.sleep(1)
    assert said(qol, mark, UA).count("hint-base-alarm") == 1
