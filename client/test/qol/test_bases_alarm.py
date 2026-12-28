"""The base alarm (docs/BASE-PROTECTION.md § 3b): when a private Discord message goes out and when not, what the game says instead,
that whoever sets it off notices nothing, where the block and its item go, and its menus by mouse, touch and controller.
The bot is the fake one (stack.py; `bot_answers` makes it say that a message can't be delivered); the real one's half is
bot/tests, the rules on their own are AlarmWatchTest. SMP_BASE_SHOTS=1 also takes the pictures of the block.
"""
import os
import time

import pytest

from qol_fixtures import GROUND

from . import test_bases_client as ui
from .test_bases import (A, AT, B, C, FAST, X, Z, Hands, aim, base, bases, held, nets, place, raid, said, three, tp)   # noqa: F401
from .test_bases_client import home                    # noqa: F401
from .test_bases_crash import crew, kill_at           # noqa: F401
from .test_friends import wait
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
    assert [e["player"] for e in dms(qol, n)] == [A] and said(qol, mark, B) == []
    assert alarm(qol)["friends"] == 0


def test_a_raid_has_its_own_alarm(qol, watched):
    a, b, c = watched
    n = len(qol.stack.bot_events)
    qol.con.test("state", "alarm-set", A, "off")
    aim(qol, C)
    raid(qol, c)
    qol.con.test("state", "alarm-set", A, "on")
    mark = qol.con.mark
    quiet(qol, n, 5)
    assert len(dms(qol, n, "base-raid")) == 1, "the raid's message comes, once"
    assert "alarm-line" not in said(qol, mark, A)
    assert not qol.con.test("state", "alarm-down", A)["ok"], "and it stays up until it is over"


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
    put_alarm(qol, n[A])
    qol.con.test("state", "alarm-set", A, "AWAY")
    qol.restart_server()
    crew(again=True)
    st = alarm(qol)
    assert st["up"] and st["on"] and st["dm"] == "AWAY" and qol.con.block(*BELL)["type"] == "bedrock"
    # somebody who logs in inside: the same rules
    events_before = qol.con.mark
    wait(lambda: events(qol, events_before, "alarm-seen") or events(qol, 0, "alarm-seen"), "C stands in there", 15)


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
    close_dialog(pa)
    click_up(qol, pa)
    if os.environ.get("SMP_BASE_SHOTS"):
        qol.con.run(f"tp {UA} {SPOT[0] - 2}.5 {G} {SPOT[2] + 2}.5 -130 25")
        pa.page.wait_for_timeout(2500)
        pa.screenshot("alarm-block-on")
    open_alarm(qol, pa)
    pa.screenshot("alarm-menu")
    ui.press(pa, "Discord · always")
    find(pa, lambda s: s == "Discord · when away")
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
        p.aim(SPOT[0] - 2, G, SPOT[2], at=SPOT)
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
