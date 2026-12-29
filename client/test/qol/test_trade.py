"""/trade: two real browser players. Every test checks the item ledger across both players (+ open offers).

Exploit focus: no swap without a full quiet countdown after both ready; changes reset it; close/disconnect/death
return everything exactly once; the mirrored side is read-only; shift-click only fills your own offer.
"""
import time

import pytest

from qol_fixtures import GROUND, Box

X, Z = 480, 0
A, B, C = "smptester", "smpalt", "smpthird"
AREA = Box(X - 8, GROUND - 3, Z - 8, X + 8, GROUND + 8, Z + 8)
ROWS = 6
HOT = 54 + 27                                  # hotbar slot 0 in a 6-row screen
READY, MIRROR0 = 45, 5


@pytest.fixture
def two(qol):
    pa, pb = qol.player(A), qol.player(B)
    qol.player(C)
    qol.scene.clear_area(X, Z, r=8)
    qol.con.test("reset", "graves")
    for n in (A, B, C):
        qol.player(n).close_any_screen()
        qol.scene.clear_inv(n)
        qol.con.food(n, 20)
    qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z + 0.5}")
    qol.con.run(f"tp {B} {X + 40.5} {GROUND} {Z + 0.5}")           # anywhere: far apart
    qol.con.run(f"tp {C} {X - 40.5} {GROUND} {Z + 0.5}")
    yield pa, pb
    for n in (A, B):
        qol.player(n).close_any_screen()


def start(qol, pa, pb):
    pa.chat(f"/trade {B}")
    time.sleep(0.6)
    pb.chat(f"/trade accept {A}")
    time.sleep(1.0)
    assert qol.con.player(A)["open"] == "CHEST" and qol.con.player(B)["open"] == "CHEST"


def offer_from_hotbar(p, i=0):
    p.click(p.container_slot_xy(ROWS, HOT + i), shift=True)


def ready(p):
    p.click(p.container_slot_xy(ROWS, READY))


def done_since(qol, mark):
    return [l for l in qol.con.logs("SMPTRADE", mark) if l.get("event") == "done"]


def inv_types(qol, name):
    return sorted((v["type"], v["amount"]) for v in qol.con.inv(name)["slots"].values())


def test_a_full_trade_across_the_map(qol, two):
    pa, pb = two
    qol.con.run(f"item replace entity {A} hotbar.0 with diamond 5")
    qol.con.run(f"item replace entity {B} hotbar.0 with emerald 3")
    led = qol.ledger(AREA)
    before = led.totals()
    mark = qol.con.mark
    start(qol, pa, pb)
    offer_from_hotbar(pa)
    offer_from_hotbar(pb)
    time.sleep(0.5)
    ready(pa)
    ready(pb)
    time.sleep(4)
    assert done_since(qol, mark), qol.con.logs("SMPTRADE", mark)
    assert inv_types(qol, A) == [("emerald", 3)] and inv_types(qol, B) == [("diamond", 5)]
    led.assert_conserved(before)
    qol.brand.assert_ok([m for m in qol.con.logs("SMPMSG", mark) if m["key"].startswith("trade")])


def test_a_finished_trade_is_on_disk_for_both(qol, two):
    """Red team 12-24 #8: both players' files are saved when the trade executes. Before, neither was: a crash could find
    one side saved (a quit, a chest shop's own save of that player) and the other not, and the items existed twice."""
    pa, pb = two
    qol.con.run(f"item replace entity {A} hotbar.0 with diamond 5")
    qol.con.run(f"item replace entity {B} hotbar.0 with emerald 3")
    qol.con.run("save-all flush", expect="Saved the game")
    mark = qol.con.mark
    start(qol, pa, pb)
    offer_from_hotbar(pa)
    offer_from_hotbar(pb)
    time.sleep(0.5)
    ready(pa)
    ready(pb)
    time.sleep(4)
    assert done_since(qol, mark), qol.con.logs("SMPTRADE", mark)
    qol.restart_server(hard=True)                       # kill -9: only what was saved survives
    assert inv_types(qol, A) == [("emerald", 3)] and inv_types(qol, B) == [("diamond", 5)], \
        (inv_types(qol, A), inv_types(qol, B))


def test_a_change_during_the_countdown_resets_it(qol, two):
    pa, pb = two
    qol.con.run(f"item replace entity {A} hotbar.0 with diamond 5")
    qol.con.run(f"item replace entity {A} hotbar.1 with dirt 1")
    led = qol.ledger(AREA)
    before = led.totals()
    mark = qol.con.mark
    start(qol, pa, pb)
    offer_from_hotbar(pa)
    time.sleep(0.4)
    ready(pa)
    ready(pb)
    time.sleep(1.0)
    offer_from_hotbar(pa, 1)                    # sneak the dirt in mid-countdown
    time.sleep(4)
    assert not done_since(qol, mark), "a change during the countdown still traded"
    pa.close_screen()                           # cancel: everything goes back
    time.sleep(1)
    assert inv_types(qol, A) == [("diamond", 5), ("dirt", 1)] and inv_types(qol, B) == []
    led.assert_conserved(before)


def test_closing_disconnecting_or_dying_returns_everything_once(qol, two):
    pa, pb = two
    qol.con.run(f"item replace entity {A} hotbar.0 with gold_ingot 8")
    qol.con.run(f"item replace entity {B} hotbar.0 with iron_ingot 9")
    led = qol.ledger(AREA)
    before = led.totals()
    # 1) B closes
    start(qol, pa, pb)
    offer_from_hotbar(pa)
    offer_from_hotbar(pb)
    time.sleep(0.4)
    pb.close_screen()
    time.sleep(1)
    assert inv_types(qol, A) == [("gold_ingot", 8)] and inv_types(qol, B) == [("iron_ingot", 9)]
    led.assert_conserved(before)
    # 2) B disconnects
    start(qol, pa, pb)
    offer_from_hotbar(pa)
    offer_from_hotbar(pb)
    time.sleep(0.4)
    qol.con.run(f"kick {B} test")
    pb.page.reload()
    pb.g.in_world = False
    pb.g.wait_until(lambda: pb.g.in_world, "B back")
    pb.page.wait_for_timeout(2500)
    led.assert_conserved(before)
    assert inv_types(qol, A) == [("gold_ingot", 8)] and inv_types(qol, B) == [("iron_ingot", 9)]
    # 3) A dies with an offer on the table: it goes into A's death drops (grave), not into thin air
    qol.con.run(f"tp {B} {X + 40.5} {GROUND} {Z + 0.5}")
    start(qol, pa, pb)
    offer_from_hotbar(pa)
    time.sleep(0.4)
    qol.con.run("gamerule immediate_respawn true")
    try:
        qol.con.run(f"kill {A}")
        time.sleep(2)
    finally:
        qol.con.run("gamerule immediate_respawn false")
    led.assert_conserved(before)
    assert inv_types(qol, B) == [("iron_ingot", 9)]


def test_the_partner_side_is_read_only_and_shift_click_fills_only_your_offer(qol, two):
    pa, pb = two
    qol.con.run(f"item replace entity {A} hotbar.0 with diamond 5")
    qol.con.run(f"item replace entity {B} hotbar.0 with stone 64")
    led = qol.ledger(AREA)
    before = led.totals()
    start(qol, pa, pb)
    offer_from_hotbar(pa)
    offer_from_hotbar(pb)
    time.sleep(0.5)
    pb.click(pb.container_slot_xy(ROWS, MIRROR0))           # B tries to grab A's diamonds from the mirror
    pb.click(pb.container_slot_xy(ROWS, MIRROR0), shift=True)
    time.sleep(0.4)
    assert qol.con.inv(B)["cursor"] is None
    led.assert_conserved(before)
    pa.close_screen()
    time.sleep(0.8)
    assert inv_types(qol, A) == [("diamond", 5)] and inv_types(qol, B) == [("stone", 64)]


def test_busy_expired_and_self(qol, two):
    pa, pb = two
    pc = qol.player(C)
    start(qol, pa, pb)
    mark = qol.con.mark
    pc.chat(f"/trade {A}")
    time.sleep(0.8)
    assert any(m["to"] == C and m["key"] == "trade-busy" for m in qol.con.logs("SMPMSG", mark))
    pa.close_screen()
    time.sleep(0.5)
    pc.chat(f"/trade {A}")
    time.sleep(0.5)
    qol.con.clock(61)
    mark = qol.con.mark
    pa.chat(f"/trade accept {C}")
    pc.chat(f"/trade {C}")
    time.sleep(0.8)
    keys = {(m["to"], m["key"]) for m in qol.con.logs("SMPMSG", mark)}
    assert (A, "trade-no-request") in keys and (C, "trade-self") in keys, keys


def test_hint_when_two_players_stand_together(qol, two):
    qol.con.test("hints", B)
    mark = qol.con.mark
    qol.con.run(f"tp {B} {X + 2.5} {GROUND} {Z + 0.5}")
    time.sleep(6)
    assert not [m for m in qol.con.logs("SMPMSG", mark) if m["to"] == B and m["key"] == "hint-trade"], "how to be friends comes first"
    qol.con.test("state", "nudges", B, 15)                     # a quarter of an hour in: friends-how, once they stood here 10 s
    time.sleep(12)
    qol.con.test("state", "nudges", B)
    keys = [m["key"] for m in qol.con.logs("SMPMSG", mark) if m["to"] == B]
    assert "hint-friends-how" in keys, keys
    time.sleep(6)
    got = [m for m in qol.con.logs("SMPMSG", mark) if m["to"] == B and m["key"] == "hint-trade"]
    assert len(got) == 1 and A in got[0]["plain"], got



def test_no_trading_mid_fight_and_a_fight_cancels_an_open_trade(qol, two):
    pa, pb = two
    qol.con.clock(30)
    qol.con.run(f"damage {A} 1 minecraft:player_attack by {C}")
    time.sleep(0.4)
    mark = qol.con.mark
    pa.chat(f"/trade {B}")
    time.sleep(0.8)
    assert any(m["key"] == "trade-combat" for m in qol.con.logs("SMPMSG", mark) if m["to"] == A), "traded mid-fight"
    qol.con.clock(15)
    start(qol, pa, pb)
    qol.con.give(A, "diamond", 3) if hasattr(qol.con, "give") else qol.con.run(f"give {A} diamond 3")
    time.sleep(0.4)
    offer_from_hotbar(pa)
    time.sleep(0.6)
    qol.con.run(f"damage {B} 1 minecraft:player_attack by {C}")
    time.sleep(1.0)
    assert qol.con.player(A)["open"] != "CHEST" and qol.con.player(B)["open"] != "CHEST", "the trade stayed open"
    assert ("diamond", 3) in inv_types(qol, A), "the offer didn't come back"
    assert not done_since(qol, mark)
