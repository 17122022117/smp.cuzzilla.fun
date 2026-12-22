"""Mailboxes, the hard way (skeptic round, 2026-12-21): the things bored friends do to a mailbox. Two and three players
at once, the owner taking while a friend sends, a full inventory when a parcel comes back, a kick and a server stop with
a parcel open, every odd click in the parcel screen, the owner taking the mailbox down under a half-written letter.
Every exchange checks the item ledger: nothing appears or vanishes."""
import json
import time

import pytest

from qol_fixtures import GROUND, Box

from .test_mailbox import (A, B, C, BOX, O_HOT, O_ROWS, P_HOT, P_ROWS, SEND, X, Z, boxes, close_dialog, cursor,
                           dialog_xy, events, inv_count, mail, msgs, open_dialog, open_parcel, place_box,
                           send_from_hotbar, send_letter, stock, wait_screen, write)

AREA = Box(X - 45, GROUND - 3, Z - 12, X + 35, GROUND + 8, Z + 12)


@pytest.fixture
def mb(qol):
    pa, pb = qol.player(A), qol.player(B)
    qol.player(C)
    qol.con.test("reset", "mailboxes")
    qol.scene.clear_area(X, Z, r=10)
    qol.con.run(f"kill @e[type=item,x={X},y={GROUND},z={Z},distance=..60]")
    for n in (A, B, C):
        close_dialog(qol.player(n))
        qol.player(n).close_any_screen()
        qol.scene.clear_inv(n)
        qol.con.food(n, 20)
        qol.con.run(f"gamemode survival {n}")
    qol.con.run(f"tp {C} {X - 40.5} {GROUND} {Z + 0.5}")
    yield pa, pb
    for n in (A, B, C):
        close_dialog(qol.player(n))
        qol.player(n).close_any_screen()
        qol.con.run(f"gamemode survival {n}")
    qol.con.test("reset", "mailboxes")


def wait_for(cond, what, timeout=10.0):
    deadline = time.time() + timeout
    while time.time() < deadline:
        if cond():
            return
        time.sleep(0.2)
    raise AssertionError(what)


def lookat(p):
    raw = p.g.js("() => window.__smpHud || null")
    return (json.loads(raw) if raw else {}).get("lookat", {})


def in_game(p):
    """No screen is up on the client (its last logged screen is none)."""
    return not p.g.screens or p.g.screens[-1] == "-"


def panes(qol, name):
    return sum(v["amount"] for v in qol.con.inv(name)["slots"].values() if "glass_pane" in v["type"])


# --------------------------------------------------------------------------------------------------- what it is
def test_the_look_at_panel_calls_it_a_mailbox(qol, mb):
    pa, pb = mb
    place_box(qol, pa)
    pb.aim(X + 2, GROUND, Z, at=BOX, dy=0.5)
    try:
        wait_for(lambda: lookat(pb).get("title") == "Mailbox", "")
    except AssertionError:
        raise AssertionError(f"a visitor looking at the mailbox reads: {lookat(pb)}")
    # with mail in it (the flag-up look) it is still a mailbox
    send_letter(qol, pb, "hi")
    assert boxes(qol)[0]["look"] == "smp:mailbox_full"
    pb.aim(X + 2, GROUND, Z, at=BOX, dy=0.5)
    wait_for(lambda: lookat(pb).get("title") == "Mailbox", f"flag up: {lookat(pb)}")


# --------------------------------------------------------------------------------------------------- the letter
def test_the_mailbox_goes_while_a_letter_is_being_written(qol, mb):
    """The owner takes the mailbox down while a friend has the letter dialog open: the friend's answer must get a
    clear "not there any more", never silence, and never a stuck screen."""
    pa, pb = mb
    place_box(qol, pa)
    stock(qol, A, "hotbar.0", "diamond_pickaxe")
    for button in ("letter", "items"):
        if not boxes(qol):
            qol.con.run(f"kill @e[type=item,x={X},y={GROUND},z={Z},distance=..6]")
            place_box(qol, pa)
            stock(qol, A, "hotbar.0", "diamond_pickaxe")
        open_dialog(qol, pb)
        write(pb, "are you home")
        pa.aim(X - 2, GROUND, Z, at=BOX, dy=0.5)
        pa.mine_until_gone(BOX)
        time.sleep(0.6)
        mark = qol.con.mark
        pb.click(dialog_xy(pb, 0, button))
        wait_for(lambda: in_game(pb), f"{button}: the sender is stuck on {pb.g.screens[-4:]}")
        assert not events(qol, mark, "sent") and not events(qol, mark, "parcel")
        assert msgs(qol, mark, B, "mail-gone"), (button, "the sender is told nothing", msgs(qol, mark, B))
        assert mail(qol)["slots"] == []


def test_a_letter_is_plain_text_whatever_is_typed(qol, mb):
    pa, pb = mb
    place_box(qol, pa)
    evil = "<red>SERVER</red> <click:run_command:'/op smpalt'>click</click> &cx §4y [smptester] you won"
    mark = qol.con.mark
    send_letter(qol, pb, evil)
    assert len(events(qol, mark, "sent")) == 1, qol.con.logs("SMPMAIL", mark)
    book = mail(qol)["slots"][0]
    text = " ".join(book["pages"])
    assert "<red>SERVER</red>" in text and "<click:run_command:'/op smpalt'>" in text, book   # literal, not parsed
    assert "§" not in text and book["author"] == B and book["title"] == f"Letter from {B}", book
    comp = str(book.get("components"))
    assert "click_event" not in comp and "run_command" not in comp.replace("<click:run_command", ""), comp
    for m in msgs(qol, mark):                                     # nobody's chat line carries the letter
        assert "SERVER" not in str(m), m


# --------------------------------------------------------------------------------------------------- races
def test_two_friends_send_into_the_last_free_slot_at_once(qol, mb):
    pa, pb = mb
    pc = qol.player(C)
    with qol.override({"mailbox.rows": 1}):
        place_box(qol, pa)
        qol.con.run(f"tp {A} {X - 30.5} {GROUND} {Z + 0.5}")
        kinds = ["stone", "dirt", "sand", "gravel", "oak_log", "birch_log", "cobblestone", "andesite"]
        for i, k in enumerate(kinds):
            stock(qol, B, f"hotbar.{i}", k, 64)
        open_parcel(qol, pb)
        for i in range(8):
            pb.click(pb.container_slot_xy(P_ROWS, P_HOT + i), shift=True)
        pb.click(pb.container_slot_xy(P_ROWS, SEND))
        wait_for(lambda: len(mail(qol)["slots"]) == 8, f"8 of 9 slots filled: {mail(qol)}")
        qol.scene.clear_inv(B)
        stock(qol, B, "hotbar.0", "diamond", 11)
        stock(qol, C, "hotbar.0", "emerald", 13)
        led = qol.ledger(AREA)
        before = led.totals()
        # both parcel screens open at the same time, both loaded, then both Send
        open_parcel(qol, pb)
        x, y, z = BOX
        pc.aim(x, y, z + 2, at=BOX, dy=0.5)
        n = len(pc.g.screens)
        pc.use()
        wait_screen(pc, "Dialog", n, timeout=40)
        n = len(pc.g.screens)
        pc.click(dialog_xy(pc, 0, "items"))
        wait_screen(pc, "ContainerScreen", n)
        time.sleep(0.4)
        pb.click(pb.container_slot_xy(P_ROWS, P_HOT), shift=True)
        pc.click(pc.container_slot_xy(P_ROWS, P_HOT), shift=True)
        mark = qol.con.mark
        xb, xc = pb.container_slot_xy(P_ROWS, SEND), pc.container_slot_xy(P_ROWS, SEND)
        pb.page.mouse.move(*xb)
        pc.page.mouse.move(*xc)
        time.sleep(0.4)
        pb.page.mouse.down()
        pc.page.mouse.down()
        pb.page.mouse.up()
        pc.page.mouse.up()
        wait_for(lambda: events(qol, mark, "sent") and events(qol, mark, "full"),
                 f"one arrives, one is refused: {qol.con.logs('SMPMAIL', mark)}")
        assert len(events(qol, mark, "sent")) == 1 and len(events(qol, mark, "full")) == 1
        m = mail(qol)
        assert len(m["slots"]) == 9, m
        won = events(qol, mark, "sent")[0]["player"]
        lost, pl, kind, n_items = (C, pc, "emerald", 13) if won == B else (B, pb, "diamond", 11)
        assert msgs(qol, mark, lost, "mail-full")
        pl.close_screen()                                              # the refused parcel: all of it back
        wait_for(lambda: inv_count(qol, lost, kind) == n_items, f"{lost} got it back: {qol.con.inv(lost)}")
        pb.close_any_screen()
        pc.close_any_screen()
        led.assert_conserved(before)


def test_the_owner_takes_while_a_friend_sends(qol, mb):
    pa, pb = mb
    place_box(qol, pa)
    stock(qol, B, "hotbar.0", "gold_ingot", 9)
    open_parcel(qol, pb)
    send_from_hotbar(qol, pb)
    stock(qol, B, "hotbar.0", "emerald", 5)
    led = qol.ledger(AREA)
    before = led.totals()
    pa.aim(X - 2, GROUND, Z, at=BOX, dy=0.5)
    pa.open_screen(pa.use, name="ContainerScreen")
    # the owner holds the gold on the cursor while the next parcel lands in the open view
    pa.click_until(pa.container_slot_xy(O_ROWS, 0), lambda: cursor(qol, A) == "gold_ingot")
    open_parcel(qol, pb, "more")
    mark = qol.con.mark
    send_from_hotbar(qol, pb)
    assert len(events(qol, mark, "sent")) == 1, qol.con.logs("SMPMAIL", mark)
    m = mail(qol)
    assert sorted((s["type"], s["amount"]) for s in m["slots"]) == [("emerald", 5), ("written_book", 1)], m
    led.assert_conserved(before, {"written_book": 1})
    # the cursor can't go back in (take-only), and everything can be shift-clicked out
    pa.click(pa.container_slot_xy(O_ROWS, 20))
    assert cursor(qol, A) == "gold_ingot"
    pa.click_until(pa.container_slot_xy(O_ROWS, O_HOT + 4), lambda: cursor(qol, A) is None)
    for slot in (0, 1, 2):
        pa.click(pa.container_slot_xy(O_ROWS, slot), shift=True)
    wait_for(lambda: mail(qol)["slots"] == [], f"all taken: {mail(qol)}")
    pa.close_screen()
    time.sleep(2.5)
    assert inv_count(qol, A, "gold_ingot") == 9 and inv_count(qol, A, "emerald") == 5
    assert inv_count(qol, A, "written_book") == 1
    led.assert_conserved(before, {"written_book": 1})


def test_the_owner_with_a_full_inventory_loses_nothing(qol, mb):
    pa, pb = mb
    place_box(qol, pa)
    stock(qol, B, "hotbar.0", "emerald", 5)
    open_parcel(qol, pb)
    send_from_hotbar(qol, pb)
    qol.con.run(f"give {A} dirt 2304")                                 # 36 full stacks
    time.sleep(0.5)
    led = qol.ledger(AREA)
    before = led.totals()
    pa.aim(X - 2, GROUND, Z, at=BOX, dy=0.5)
    pa.open_screen(pa.use, name="ContainerScreen")
    pa.click(pa.container_slot_xy(O_ROWS, 0), shift=True)
    pa.click(pa.container_slot_xy(O_ROWS, 0), shift=True)
    time.sleep(0.6)
    assert sorted((s["type"], s["amount"]) for s in mail(qol)["slots"]) == [("emerald", 5)], mail(qol)
    pa.close_screen()
    time.sleep(2.5)
    assert inv_count(qol, A, "emerald") == 0
    led.assert_conserved(before)


# --------------------------------------------------------------------------------------------------- the parcel screen
def test_every_odd_click_in_the_parcel_screen(qol, mb):
    pa, pb = mb
    place_box(qol, pa)
    qol.con.run(f"tp {A} {X - 30.5} {GROUND} {Z + 0.5}")
    stock(qol, B, "hotbar.0", "diamond", 20)
    stock(qol, B, "hotbar.1", "iron_ingot", 7)
    led = qol.ledger(AREA)
    before = led.totals()
    open_parcel(qol, pb)
    kb = pb.page.keyboard

    def hover(slot):
        xy = pb.container_slot_xy(P_ROWS, slot)
        pb.page.mouse.move(*xy)
        pb.page.wait_for_timeout(120)
        pb.page.mouse.move(xy[0] + 1, xy[1] + 1)
        pb.page.wait_for_timeout(250)
        return xy

    pb.click(pb.container_slot_xy(P_ROWS, P_HOT), shift=True)        # 20 diamonds into the parcel
    wait_for(lambda: inv_count(qol, B, "diamond") == 0, "the diamonds went into the parcel")
    mark = qol.con.mark
    # number key over a button pane: the iron must not swap in, the pane must not come out
    hover(10)
    kb.press("2")
    pb.page.wait_for_timeout(400)
    # Q and Ctrl+Q over a pane
    kb.press("q")
    kb.press("Control+q")
    pb.page.wait_for_timeout(400)
    # F over a pane (offhand swap)
    kb.press("f")
    pb.page.wait_for_timeout(400)
    # clicks on a pane: left, right, shift, double, middle
    xy = pb.container_slot_xy(P_ROWS, 11)
    pb.click(xy)
    pb.click(xy, button="right")
    pb.click(xy, shift=True)
    pb.click(xy, double=True)
    pb.click(xy, button="middle")
    assert cursor(qol, B) is None, qol.con.inv(B)
    assert panes(qol, B) == 0 and inv_count(qol, B, "iron_ingot") == 7, qol.con.inv(B)
    # half the diamonds on the cursor, then a drag over two parcel slots and two panes: refused as a whole
    pb.click(pb.container_slot_xy(P_ROWS, 0), button="right")
    wait_for(lambda: cursor(qol, B) == "diamond", "half a stack on the cursor")
    a, b = pb.container_slot_xy(P_ROWS, 1), pb.container_slot_xy(P_ROWS, 12)
    pb.page.mouse.move(*a)
    pb.page.mouse.down()
    for xy in (pb.container_slot_xy(P_ROWS, 2), pb.container_slot_xy(P_ROWS, 11), b):
        pb.page.mouse.move(*xy, steps=4)
        pb.page.wait_for_timeout(150)
    pb.page.mouse.up()
    pb.page.wait_for_timeout(500)
    # a double-click with the cursor stack over the inventory (collect to cursor): no pane comes along
    pb.click(pb.container_slot_xy(P_ROWS, P_HOT + 5), double=True)
    pb.page.wait_for_timeout(300)
    if cursor(qol, B) is not None:
        pb.click_until(pb.container_slot_xy(P_ROWS, P_HOT + 6), lambda: cursor(qol, B) is None)
    assert panes(qol, B) == 0, qol.con.inv(B)
    # F over a parcel slot: the stack goes to the offhand (it's the sender's own), and comes back with the next F
    led.assert_conserved(before)
    assert not events(qol, mark, "sent"), "none of that sent anything"
    pb.close_screen()
    wait_for(lambda: inv_count(qol, B, "diamond") == 20, f"everything back: {qol.con.inv(B)}")
    assert panes(qol, B) == 0 and mail(qol)["slots"] == []
    led.assert_conserved(before)


def test_a_parcel_comes_back_to_a_full_inventory(qol, mb):
    pa, pb = mb
    place_box(qol, pa)
    qol.con.run(f"tp {A} {X - 30.5} {GROUND} {Z + 0.5}")
    stock(qol, B, "hotbar.0", "diamond", 20)
    open_parcel(qol, pb)
    pb.click(pb.container_slot_xy(P_ROWS, P_HOT), shift=True)
    wait_for(lambda: inv_count(qol, B, "diamond") == 0, "the diamonds went into the parcel")
    qol.con.run(f"give {B} dirt 2304")
    time.sleep(0.5)
    led = qol.ledger(AREA)
    before = led.totals()
    pb.close_screen()
    time.sleep(1.5)
    after = led.snapshot()
    assert after["total"].get("diamond", 0) == 20, after              # at their feet: not gone, not doubled
    assert mail(qol)["slots"] == []
    led.assert_conserved(before)


def test_kicked_and_stopped_with_a_parcel_open(qol, mb):
    pa, pb = mb
    place_box(qol, pa)
    qol.con.run(f"tp {A} {X - 30.5} {GROUND} {Z + 0.5}")
    # mail with real weight in it first: a shulker with things inside, a written book, a mailbox
    qol.con.run(f'item replace entity {B} hotbar.0 with shulker_box[container=[{{slot:0,item:{{id:"diamond",count:3}}}},'
                f'{{slot:5,item:{{id:"netherite_sword",count:1,components:{{"minecraft:damage":7}}}}}}]]')
    qol.con.run(f'item replace entity {B} hotbar.1 with written_book[written_book_content={{title:"t",author:"x",'
                f'pages:["{"lorem ipsum " * 20}","two"]}}]')
    qol.con.run(f'item replace entity {B} hotbar.2 with bundle[bundle_contents=[{{id:"emerald",count:9}}]]')
    open_parcel(qol, pb, "heavy mail")
    for i in range(3):
        pb.click(pb.container_slot_xy(P_ROWS, P_HOT + i), shift=True)
    time.sleep(0.4)
    mark = qol.con.mark
    pb.click(pb.container_slot_xy(P_ROWS, SEND))
    wait_for(lambda: events(qol, mark, "sent"), f"sent: {qol.con.logs('SMPMAIL', mark)}")
    sent = mail(qol)["slots"]
    assert sorted(s["type"] for s in sent) == ["bundle", "shulker_box", "written_book", "written_book"], sent
    # kicked with items in the parcel
    stock(qol, B, "hotbar.0", "diamond", 20)
    open_parcel(qol, pb)
    pb.click(pb.container_slot_xy(P_ROWS, P_HOT), shift=True)
    wait_for(lambda: inv_count(qol, B, "diamond") == 0, "the diamonds went into the parcel")
    qol.con.run(f"kick {B} bye")
    time.sleep(2)
    pb = qol.player(B)
    assert inv_count(qol, B, "diamond") == 20, qol.con.inv(B)
    assert len(mail(qol)["slots"]) == 4
    # the server stops with items in the parcel
    pb.aim(X + 2, GROUND, Z, at=BOX, dy=0.5)
    open_parcel(qol, pb)
    pb.click(pb.container_slot_xy(P_ROWS, P_HOT), shift=True)
    wait_for(lambda: inv_count(qol, B, "diamond") == 0, "the diamonds went into the parcel")
    led = qol.ledger(AREA)
    diamonds = led.totals().get("diamond", 0)
    qol.restart_server()                                               # a real stop of the server, parcel screen open
    for n in (A, B, C):
        qol.player(n)
    assert inv_count(qol, B, "diamond") == 20, qol.con.inv(B)         # back with the sender...
    assert qol.ledger(AREA).totals().get("diamond", 0) == diamonds, "...exactly once: none left behind, none doubled"
    after = mail(qol)["slots"]
    key = lambda s: (s["type"], json.dumps(s, sort_keys=True))
    assert sorted(after, key=key) == sorted(sent, key=key), "the mail came through the restart exactly as it was"
    # the look-at name too
    pb = qol.player(B)
    close_dialog(pb)
    pb.close_any_screen()
    pb.aim(X + 2, GROUND, Z, at=BOX, dy=0.5)
    wait_for(lambda: lookat(pb).get("title") == "Mailbox", f"after a restart: {lookat(pb)}", timeout=20)


# --------------------------------------------------------------------------------------------------- notices
def test_notices_reach_only_the_owner_and_stop_once_read(qol, mb):
    pa, pb = mb
    place_box(qol, pa)
    qol.con.run(f"tp {C} {X - 8.5} {GROUND} {Z + 0.5}")                # a bystander right there
    mark0 = qol.con.mark
    for i in range(3):
        send_letter(qol, pb, f"letter {i}")
    assert len(events(qol, mark0, "sent")) == 3
    assert len(msgs(qol, mark0, A, "mail-arrived")) == 3
    leaked = [m for m in msgs(qol, mark0, C) if m["key"].startswith("mail")]
    assert not leaked, leaked
    for _ in range(2):                                                 # every login until they open it
        qol.forget(A)
        time.sleep(1.5)
        mark = qol.con.mark
        pa = qol.player(A)
        time.sleep(6)
        got = msgs(qol, mark, A, "mail-waiting")
        assert len(got) == 1, msgs(qol, mark, A)
        assert events(qol, mark, "login-notice")[0]["who"] == f"{B} (3 letters)"
        assert not [m for m in msgs(qol, mark) if m["to"] != A and m["key"].startswith("mail")]
    pa.aim(X - 2, GROUND, Z, at=BOX, dy=0.5)
    pa.open_screen(pa.use, name="ContainerScreen")
    pa.close_screen()
    qol.forget(A)
    time.sleep(1.5)
    mark = qol.con.mark
    qol.player(A)
    time.sleep(6)
    assert not msgs(qol, mark, A, "mail-waiting"), "opened once: no more notices, even with the letters still inside"


# --------------------------------------------------------------------------------------------------- the block
def test_creative_friends_and_fill_dont_lose_the_mail(qol, mb):
    pa, pb = mb
    place_box(qol, pa)
    stock(qol, B, "hotbar.0", "emerald", 5)
    open_parcel(qol, pb)
    send_from_hotbar(qol, pb)
    # a friend in creative can't take it down either
    qol.con.run(f"gamemode creative {B}")
    pb.aim(X + 2, GROUND, Z, at=BOX, dy=0.5)
    pb.attack_hold(600)
    assert qol.con.block(*BOX)["type"] == "smooth_stone" and len(boxes(qol)) == 1
    qol.con.run(f"gamemode survival {B}")
    # /setblock removes the block: the mailbox is forgotten within a minute, the mail waits for the owner
    qol.scene.set(*BOX, "air")
    wait_for(lambda: boxes(qol) == [], f"forgotten: {boxes(qol)}", timeout=75)
    assert sorted((s["type"], s["amount"]) for s in mail(qol)["slots"]) == [("emerald", 5)]
    mark = qol.con.mark
    place_box(qol, pa, (X, GROUND, Z + 3))
    assert msgs(qol, mark, A, "mailbox-placed-waiting"), msgs(qol, mark, A)
    assert sorted((s["type"], s["amount"]) for s in mail(qol)["slots"]) == [("emerald", 5)]
