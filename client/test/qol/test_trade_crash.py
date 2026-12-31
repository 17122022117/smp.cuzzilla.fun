"""/trade and kill -9: whatever the server was doing when it died, afterwards every item exists exactly once.

`state trade-crash <point>` stops the main thread at that step of the next trade (like a frozen server); the test then kills
Paper with -9 and starts it again on the same world. Counted: everything both players own, before and after.
"""
import time

import pytest

from .test_shops_core import wait_for
from .test_trade import A, B, C, HOT, ROWS, done_since, offer_from_hotbar, ready, start, two  # noqa: F401 - `two` is the fixture

POINTS = ["SAVED_BEFORE", "NOTED", "MOVED_ONE", "MOVED", "SAVED_ONE", "SAVED_ALL", "CLOSED"]


def owned(qol):
    """What A and B have together: {type: amount}."""
    out = {}
    for n in (A, B):
        for v in qol.con.inv(n)["slots"].values():
            out[v["type"]] = out.get(v["type"], 0) + v["amount"]
    return out


def goods(qol):
    qol.con.run(f"item replace entity {A} hotbar.0 with diamond 5")
    qol.con.run(f"item replace entity {A} hotbar.1 with dirt 7")
    qol.con.run(f"item replace entity {B} hotbar.0 with emerald 3")
    time.sleep(0.3)
    qol.con.run("save-all flush", expect="Saved the game")
    time.sleep(1)
    return owned(qol)


def back(qol, between=None, hard=True):
    qol.restart_server(hard=hard, between=between)
    for n in (A, B, C):
        qol.player(n)
    time.sleep(1)


@pytest.mark.parametrize("point", POINTS)
def test_kill_9_at_every_step_of_a_trade(qol, two, point):
    pa, pb = two
    before = goods(qol)
    qol.con.test("state", "trade-crash", point)
    mark = qol.con.mark
    start(qol, pa, pb)
    offer_from_hotbar(pa)
    offer_from_hotbar(pb)
    time.sleep(0.5)
    ready(pa)
    ready(pb)
    wait_for(lambda: qol.con.logs("SMPTRADECRASH", mark), f"{point} was never reached", timeout=20)
    back(qol)
    assert owned(qol) == before, point
    sold = any(v["type"] == "emerald" for v in qol.con.inv(A)["slots"].values())
    assert sold == any(v["type"] == "diamond" for v in qol.con.inv(B)["slots"].values()), f"{point}: half a trade"
    qol.restart_server(hard=False)                       # a second start changes nothing
    for n in (A, B, C):
        qol.player(n)
    assert owned(qol) == before, point


def test_kill_9_while_the_offers_lie_in_the_window(qol, two):
    """The items on the trade screen belong to nobody's inventory: an autosave now and a crash, and they were gone."""
    pa, pb = two
    before = goods(qol)
    start(qol, pa, pb)
    offer_from_hotbar(pa)
    offer_from_hotbar(pb)
    time.sleep(0.5)
    qol.con.run("save-all flush", expect="Saved the game")
    time.sleep(1)
    back(qol)
    assert owned(qol) == before


def test_what_doesnt_fit_waits_for_room(qol, two):
    """It used to drop at their feet: a crash could then find it on the ground and in the file, or in neither."""
    pa, pb = two
    qol.con.run(f"item replace entity {A} hotbar.0 with diamond 5")
    qol.con.run(f"item replace entity {B} hotbar.0 with stone 64")
    for i in range(1, 9):
        qol.con.run(f"item replace entity {B} hotbar.{i} with stone 64")
    for i in range(27):
        qol.con.run(f"item replace entity {B} inventory.{i} with stone 64")
    time.sleep(0.5)
    mark = qol.con.mark
    start(qol, pa, pb)
    offer_from_hotbar(pa)
    time.sleep(0.5)
    ready(pa)
    ready(pb)
    time.sleep(4)
    assert done_since(qol, mark)
    assert any(m["to"] == B and m["key"] == "trade-rest" for m in qol.con.logs("SMPMSG", mark))
    assert "diamond" not in owned(qol)
    back(qol)                                            # it is in B's file while it waits
    qol.con.run(f"clear {B} stone 64")
    time.sleep(2.5)
    assert owned(qol)["diamond"] == 5
    time.sleep(2)
    assert owned(qol)["diamond"] == 5


def test_a_stack_on_the_cursor_survives_a_crash_after_the_swap(qol, two):
    """The cursor is in no player file, and the swap saves exactly then."""
    pa, pb = two
    before = goods(qol)
    qol.con.test("state", "trade-crash", "SAVED_ALL")
    mark = qol.con.mark
    start(qol, pa, pb)
    offer_from_hotbar(pa)
    offer_from_hotbar(pb)
    time.sleep(0.5)
    pa.click(pa.container_slot_xy(ROWS, HOT + 1))        # the dirt, held in the hand of the mouse
    time.sleep(0.5)
    assert qol.con.inv(A)["cursor"], "nothing on the cursor"
    ready(pa)
    ready(pb)
    wait_for(lambda: qol.con.logs("SMPTRADECRASH", mark), "the swap never came", timeout=20)
    back(qol)
    assert owned(qol) == before


def test_a_drag_into_a_window_that_just_closed(qol, two):
    """A closes; before B's screen is gone, B drags a stack over their offer slots: it went into a window thrown away."""
    pa, pb = two
    before = goods(qol)
    start(qol, pa, pb)
    pb.click(pb.container_slot_xy(ROWS, HOT))
    time.sleep(0.5)
    assert qol.con.inv(B)["cursor"], "nothing on the cursor"
    xy = [pb.container_slot_xy(ROWS, i) for i in (0, 1, 2)]
    mark = qol.con.mark
    qol.con.test("state", "trade-stall", 14000)          # both of them act while the server stands still: one tick for it
    time.sleep(0.5)
    pa.close_screen()
    time.sleep(1)
    page = pb.page
    for d in (0, 2, 0):                                  # (the game follows the mouse only after a few moves, like PlayerDriver.click)
        page.mouse.move(xy[0][0] + d, xy[0][1] + d / 2)
        page.wait_for_timeout(200)
    page.mouse.down()
    for q in xy:
        page.mouse.move(*q, steps=3)
        page.wait_for_timeout(700)
    page.mouse.up()
    wait_for(lambda: [l for l in qol.con.logs("SMPTRADE", mark) if l.get("event") == "cancelled"], "A's closing never arrived", timeout=40)
    wait_for(lambda: [l for l in qol.con.logs("SMPTRADE", mark) if l.get("event") == "drag"], "B's drag never reached the server: this test shows nothing", timeout=10)
    assert [l["over"] for l in qol.con.logs("SMPTRADE", mark) if l.get("event") == "drag"] == [True], "the drag came before the closing"
    time.sleep(1.5)
    assert owned(qol) == before


@pytest.mark.parametrize("point", ["NOTED", "SAVED_ONE"])
def test_a_journal_nobody_can_read_gives_nothing_away(qol, two, point):
    """trades.yml is broken after the crash: the offers in the trays may be the partner's by now. They wait until it is repaired."""
    pa, pb = two
    before = goods(qol)
    qol.con.test("state", "trade-crash", point)
    mark = qol.con.mark
    start(qol, pa, pb)
    offer_from_hotbar(pa)
    offer_from_hotbar(pb)
    time.sleep(0.5)
    ready(pa)
    ready(pb)
    wait_for(lambda: qol.con.logs("SMPTRADECRASH", mark), f"{point} was never reached", timeout=20)
    good = {}

    def broken(paper):
        f = paper / "plugins" / "SmpPolish" / "trades.yml"
        good["text"] = f.read_text()
        f.write_text("version: 1\nopen: [unclosed\n")

    def repaired(paper):
        (paper / "plugins" / "SmpPolish" / "trades.yml").write_text(good["text"])

    back(qol, broken)
    time.sleep(2.5)
    now = owned(qol)
    assert all(n <= before.get(k, 0) for k, n in now.items()), f"doubled: {now}"
    mark = qol.con.mark
    pa.chat(f"/trade {B}")
    time.sleep(0.8)
    assert any(m["key"] == "trade-not-now" for m in qol.con.logs("SMPMSG", mark) if m["to"] == A)
    back(qol, repaired, hard=False)
    assert owned(qol) == before
    assert any(v["type"] == "emerald" for v in qol.con.inv(A)["slots"].values()), "the trade had happened"


def test_the_note_of_an_offer_follows_every_click(qol, two):
    pa, pb = two
    goods(qol)
    start(qol, pa, pb)
    for do in (lambda: offer_from_hotbar(pa), lambda: offer_from_hotbar(pa, 1), lambda: offer_from_hotbar(pb),
               lambda: pa.click(pa.container_slot_xy(ROWS, 0)), lambda: pa.click(pa.container_slot_xy(ROWS, 3), button="right")):
        do()
        time.sleep(0.4)
        st = qol.con.test("state", "trade")
        assert st["sessions"] == 1 and st["traysMatch"], st
