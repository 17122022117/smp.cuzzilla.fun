"""Mailboxes (owner, 2026-12-21; smp-polish Mailboxes): a crafted mailbox block at your base; friends right-click it,
write a letter (a dialog) and/or put items in, and send; the owner gets a ping (and a line on login) and is the only one
who takes mail out.

Real browser players: crafting, placing, the letter dialog, the parcel screen, the owner's take-only screen. Every
exchange checks the item ledger (both players, the ground, the mail and open parcels): nothing appears or vanishes.
"""
import time

import pytest

from qol_fixtures import GROUND, Box

X, Z = 1000, 400                    # its own chunks: nothing else in the suite is out here
A, B, C = "smptester", "smpalt", "smpthird"        # A owns the mailbox, B sends, C is a bystander
AREA = Box(X - 10, GROUND - 3, Z - 10, X + 10, GROUND + 8, Z + 10)
BOX = (X, GROUND, Z)
TABLE = (X - 4, GROUND, Z + 3)
P_ROWS = 2                          # the parcel screen: 9 parcel slots + a button row
P_HOT = 18 + 27                     # hotbar 0 in the parcel screen
SEND = 13
O_ROWS = 3                          # the owner's mail: 27 slots
O_HOT = 27 + 27


@pytest.fixture
def mb(qol):
    pa, pb = qol.player(A), qol.player(B)
    qol.player(C)
    qol.con.test("reset", "mailboxes")
    qol.scene.clear_area(X, Z, r=10)
    for n in (A, B, C):
        close_dialog(qol.player(n))
        qol.player(n).close_any_screen()
        qol.scene.clear_inv(n)
        qol.con.food(n, 20)
        qol.con.run(f"gamemode survival {n}")
    qol.con.run(f"tp {C} {X - 40.5} {GROUND} {Z + 0.5}")
    yield pa, pb
    for n in (A, B):
        close_dialog(qol.player(n))
        qol.player(n).close_any_screen()
    qol.con.test("reset", "mailboxes")


def boxes(qol):
    return qol.con.test("state", "mailboxes")["boxes"]


def mail(qol, owner=A):
    return qol.con.test("state", "mail", owner)


def msgs(qol, mark, to=None, key=None):
    return [m for m in qol.con.logs("SMPMSG", mark) if (to is None or m["to"] == to) and (key is None or m["key"] == key)]


def events(qol, mark, ev):
    return [l for l in qol.con.logs("SMPMAIL", mark) if l.get("event") == ev]


def place_box(qol, p, at=BOX):
    """The tagged item in hotbar 0, placed on the ground at `at`, standing two blocks west of it."""
    x, y, z = at
    qol.scene.clear_inv(p.name)
    qol.con.test("state", "mail-item", p.name)
    time.sleep(0.3)
    p.aim(x - 2, y, z, at=(x, y - 1, z), dy=0.9)
    mark = qol.con.mark
    for _ in range(2):                    # a slow software-rendered frame can swallow a click: one retry
        p.use()
        deadline = time.time() + 5
        while time.time() < deadline and not qol.con.logs("SMPMAIL", mark):
            time.sleep(0.2)
        if qol.con.logs("SMPMAIL", mark):
            break
        print(f"place_box: {p.name}'s first click did nothing, clicking once more")   # logged; a 2nd miss fails below
    log = qol.con.logs("SMPMAIL", mark)
    assert log, f"nothing happened: block {qol.con.block(x, y, z)}, below {qol.con.block(x, y - 1, z)}, inv {qol.con.inv(p.name)}"
    return log


def close_dialog(p):
    """A dialog is no inventory, so the harness's close_any_screen (which asks the server) can't see it."""
    if p.g.screens and "Dialog" in p.g.screens[-1]:
        p.close_screen()


def wait_screen(p, part, n, timeout=20):
    deadline = time.time() + timeout
    while time.time() < deadline:
        if any(part in s for s in p.g.screens[n:]):
            return
        time.sleep(0.1)
    raise AssertionError(f"{p.name}: no {part} screen; screens {p.g.screens[-6:]}")


DIALOG_HEADER, DIALOG_FOOTER, DIALOG_CONTENT = 33, 33, 143   # GUI px: vanilla's header/footer, the letter column's height


def dialog_xy(p, _, what):
    """Page position of a part of the letter dialog, in the live GUI scale. Vanilla's HeaderAndFooterLayout puts the
    title in a 33 px header and "cancel" (the exit action) in a 33 px footer at the bottom; the column in between (body,
    letter box, then the two buttons) starts 30 px under the header, or higher when the screen is too short for that:
    y = min(header + 30, h - footer - content). So the buttons hang from the TOP, not from the footer: at GUI scale 3
    (240 px tall, a full 1280x720 canvas) both happen to be the same place, but webcraft draws a weak GPU's canvas
    (SwiftShader without SMP_GPU=1) at 1182x665, GUI scale 2, 333 px tall, and the buttons stay at y 187-206.
    Measured on both scales: box 112-176, buttons 187-206, with the column at y 63."""
    _, _, w, h = p.gui()
    cx = w / 2
    top = min(DIALOG_HEADER + 30, h - DIALOG_FOOTER - DIALOG_CONTENT)
    pos = {"box": (cx, top + 81), "items": (cx - 64, top + 133), "letter": (cx + 64, top + 133),
           "cancel": (cx, h - 22)}[what]
    return p.gui_xy(*pos)


def open_dialog(qol, p, at=BOX):
    """`p` right-clicks the mailbox from the east side (in front of it) and the letter dialog shows."""
    x, y, z = at
    p.aim(x + 2, y, z, at=at, dy=0.5)
    n = len(p.g.screens)
    mark = qol.con.mark
    p.use()
    wait_screen(p, "Dialog", n, timeout=40)      # a freshly booted client under load took > 20 s for its first one
    assert events(qol, mark, "dialog"), qol.con.logs("SMPMAIL", mark)


def write(p, letter):
    """Click into the dialog's letter box and type (a blank letter: nothing typed)."""
    if letter:
        p.click(dialog_xy(p, 0, "box"))
        p.page.keyboard.type(letter, delay=30)
        p.page.wait_for_timeout(400)


def open_parcel(qol, p, letter=""):
    """Dialog → (letter) → "add items…" → the parcel screen."""
    open_dialog(qol, p)
    write(p, letter)
    n = len(p.g.screens)
    p.click(dialog_xy(p, 0, "items"))
    wait_screen(p, "ContainerScreen", n)
    time.sleep(0.4)


def send_letter(qol, p, letter):
    """Dialog → letter → "send the letter"."""
    open_dialog(qol, p)
    write(p, letter)
    p.click(dialog_xy(p, 0, "letter"))
    time.sleep(1.0)


def stock(qol, name, slot, item, count=1):
    qol.con.run(f"item replace entity {name} {slot} with {item} {count}")


def inv_count(qol, name, kind):
    return sum(v["amount"] for v in qol.con.inv(name)["slots"].values() if v["type"] == kind)


def cursor(qol, name):
    return (qol.con.inv(name).get("cursor") or {}).get("type")


def send_from_hotbar(qol, p, hot=0):
    """Pick up hotbar `hot` and put it in parcel slot 0 with plain clicks, then press Send."""
    p.click_until(p.container_slot_xy(P_ROWS, P_HOT + hot), lambda: cursor(qol, p.name) is not None)
    p.click_until(p.container_slot_xy(P_ROWS, 0), lambda: cursor(qol, p.name) is None)
    p.click(p.container_slot_xy(P_ROWS, SEND))
    time.sleep(0.8)


# --------------------------------------------------------------------------------------------------- crafting
def test_the_recipe_book_entry_crafts_a_mailbox_and_the_next_step_is_hinted_once(qol, mb):
    pa, _ = mb
    assert qol.con.test("state", "mailboxes")["recipe"], "the recipe is registered on the season server"
    qol.con.test("hints", A)
    qol.scene.set(*TABLE, "crafting_table")
    recipe = {0: "iron_ingot", 1: "iron_ingot", 2: "iron_ingot", 3: "iron_ingot", 4: "barrel", 5: "iron_ingot",
              7: "spruce_fence"}                                     # any wooden fence
    for cell, item in recipe.items():
        stock(qol, A, f"inventory.{cell}", item)
    pa.aim(X - 4, GROUND, Z + 1, at=TABLE, dy=0.6)
    pa.open_screen(pa.use, name="CraftingScreen")
    for cell, item in recipe.items():
        r, c = divmod(cell, 3)
        pa.click_until(pa.screen_xy(8 + cell * 18, 84), lambda: cursor(qol, A) == item)
        pa.click_until(pa.screen_xy(30 + c * 18, 17 + r * 18), lambda: cursor(qol, A) is None)
    mark = qol.con.mark
    pa.click_until(pa.screen_xy(124, 35), lambda: cursor(qol, A) == "smooth_stone")
    pa.click_until(pa.screen_xy(8, 142), lambda: cursor(qol, A) is None)
    pa.close_screen()
    time.sleep(1.5)
    got = [v for v in qol.con.inv(A)["slots"].values() if v["type"] == "smooth_stone"]
    assert len(got) == 1 and "smp:mailbox" in str(got[0].get("components")), got
    assert "friends right-click it" in str(got[0].get("components")), "the item explains itself in its lore"
    hint = msgs(qol, mark, A, "hint-mailbox-crafted")
    assert len(hint) == 1, msgs(qol, mark, A)
    qol.brand.assert_ok(hint)
    # a second mailbox crafted (lost the first) doesn't hint again
    mark = qol.con.mark
    qol.scene.clear_inv(A)
    for cell, item in recipe.items():
        stock(qol, A, f"inventory.{cell}", item)
    pa.aim(X - 4, GROUND, Z + 1, at=TABLE, dy=0.6)
    pa.open_screen(pa.use, name="CraftingScreen")
    for cell, item in recipe.items():
        r, c = divmod(cell, 3)
        pa.click_until(pa.screen_xy(8 + cell * 18, 84), lambda: cursor(qol, A) == item)
        pa.click_until(pa.screen_xy(30 + c * 18, 17 + r * 18), lambda: cursor(qol, A) is None)
    pa.click_until(pa.screen_xy(124, 35), lambda: cursor(qol, A) == "smooth_stone")
    pa.click_until(pa.screen_xy(8, 142), lambda: cursor(qol, A) is None)
    pa.close_screen()
    time.sleep(1.5)
    assert not msgs(qol, mark, A, "hint-mailbox-crafted")


# --------------------------------------------------------------------------------------------------- place / look
def test_placed_it_wears_its_look_a_label_and_hints_once(qol, mb):
    pa, pb = mb
    qol.con.test("hints", A)
    mark = qol.con.mark
    log = place_box(qol, pa)
    assert log and log[-1]["event"] == "placed" and log[-1]["facing"] == 1, log      # faces the placer (west)
    st = boxes(qol)
    assert len(st) == 1 and st[0]["look"] == "smp:mailbox" and st[0]["label"] == f"✉ {A}'s mailbox", st
    assert qol.con.block(*BOX)["type"] == "smooth_stone"
    hint = msgs(qol, mark, A, "hint-mailbox-placed")
    assert len(hint) == 1 and not msgs(qol, mark, A, "mailbox-placed"), msgs(qol, mark, A)        # one line, not two
    qol.brand.assert_ok(msgs(qol, mark))
    # someone else can't take it down
    stock(qol, B, "hotbar.0", "diamond_pickaxe")
    pb.aim(X + 2, GROUND, Z, at=BOX, dy=0.5)
    mark = qol.con.mark
    pb.attack_hold(2500)
    assert qol.con.block(*BOX)["type"] == "smooth_stone" and len(boxes(qol)) == 1
    assert msgs(qol, mark, B, "mailbox-not-yours")
    # the owner moves it: break (item back, no plain smooth stone) and place again: the hint doesn't come back
    qol.scene.clear_inv(A)
    stock(qol, A, "hotbar.0", "diamond_pickaxe")
    pa.aim(X - 2, GROUND, Z, at=BOX, dy=0.5)
    pa.mine_until_gone(BOX)
    time.sleep(1.0)
    assert boxes(qol) == []
    # the friend 2 blocks away walks over it first: it stays on the ground (the drop pops up to a block from the
    # middle, and the player beside the owner used to take it, their one mailbox with it; 2026-12-22)
    qol.con.run(f"tp {B} {X + 0.5} {GROUND} {Z + 0.5}")
    time.sleep(1.5)
    assert not [v for v in qol.con.inv(B)["slots"].values() if v["type"] == "smooth_stone"], qol.con.inv(B)
    qol.con.run(f"tp {B} {X + 2.5} {GROUND} {Z + 0.5}")                # back out of the way (later places go here)
    qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z + 0.5}")                # walk over the drop
    time.sleep(1.5)
    got = [v for v in qol.con.inv(A)["slots"].values() if v["type"] == "smooth_stone"]
    assert len(got) == 1 and "smp:mailbox" in str(got[0].get("components")), qol.con.inv(A)
    mark = qol.con.mark
    place_box(qol, pa, (X, GROUND, Z + 3))
    assert len(boxes(qol)) == 1 and not msgs(qol, mark, A, "hint-mailbox-placed")
    assert len(msgs(qol, mark, A, "mailbox-placed")) == 1, "the short line from the second time on"
    # a second one is refused (one per player), with where the first one is
    mark = qol.con.mark
    log = place_box(qol, pa, (X, GROUND, Z - 3))
    assert [l for l in log if l["event"] == "refused" and l["why"] == "OWN_LIMIT"], log
    assert qol.con.block(X, GROUND, Z - 3)["type"] == "air" and len(boxes(qol)) == 1
    assert msgs(qol, mark, A, "mailbox-own-limit")


def test_refused_outside_the_season_worlds(qol, mb):
    pa, _ = mb
    with qol.override({"qol.worlds": ["somewhere_else"]}):
        mark = qol.con.mark
        place_box(qol, pa)
        assert boxes(qol) == [] and qol.con.block(*BOX)["type"] == "air"
        assert msgs(qol, mark, A, "mailbox-world")


# --------------------------------------------------------------------------------------------------- sending
def test_a_friend_sends_items_and_a_letter_through_the_dialog_and_the_owner_is_pinged(qol, mb):
    pa, pb = mb
    place_box(qol, pa)
    qol.con.run(f"tp {A} {X - 6.5} {GROUND} {Z + 0.5}")
    stock(qol, B, "hotbar.0", "diamond", 64)
    led = qol.ledger(AREA)
    before = led.totals()
    # the dialog, typed for real
    open_dialog(qol, pb)
    pb.screenshot("mailbox-dialog")
    n = len(pb.g.screens)
    write(pb, "hey, here's the diamonds I owe you. see you at spawn!")
    pb.click(dialog_xy(pb, 0, "items"))
    wait_screen(pb, "ContainerScreen", n)
    assert mail(qol, B)["parcel"].startswith("hey, here's the diamonds"), mail(qol, B)
    mark = qol.con.mark
    pb.click_until(pb.container_slot_xy(P_ROWS, P_HOT), lambda: cursor(qol, B) == "diamond")
    pb.click_until(pb.container_slot_xy(P_ROWS, 0), lambda: cursor(qol, B) is None)
    pb.screenshot("mailbox-parcel")
    pb.click(pb.container_slot_xy(P_ROWS, SEND))
    time.sleep(1.0)
    sent = events(qol, mark, "sent")
    assert len(sent) == 1 and sent[0]["items"] == 64 and sent[0]["letter"] and sent[0]["online"], qol.con.logs("SMPMAIL", mark)
    m = mail(qol)
    kinds = sorted((s["type"], s["amount"]) for s in m["slots"])
    assert kinds == [("diamond", 64), ("written_book", 1)], m
    book = [s for s in m["slots"] if s["type"] == "written_book"][0]
    assert book["title"] == f"Letter from {B}" and book["author"] == B, book
    assert "From smpalt" in book["pages"][0] and "diamonds I owe you" in " ".join(book["pages"]), book
    assert m["unseen"] == [{"sender": B, "items": 64, "letter": True}]
    assert inv_count(qol, B, "diamond") == 0
    assert len(msgs(qol, mark, B, "mail-sent")) == 1, "the sender sees a clear confirmation"
    assert len(msgs(qol, mark, A, "mail-arrived")) == 1, "the owner is pinged"
    qol.brand.assert_ok(msgs(qol, mark))
    assert boxes(qol)[0]["look"] == "smp:mailbox_full", "the flag goes up"
    led.assert_conserved(before, {"written_book": 1})


def test_a_letter_on_its_own_and_nothing_at_all(qol, mb):
    pa, pb = mb
    place_box(qol, pa)
    mark = qol.con.mark
    send_letter(qol, pb, "just saying hi")
    assert len(events(qol, mark, "sent")) == 1
    book = mail(qol)["slots"][0]
    assert book["type"] == "written_book" and "just saying hi" in book["pages"][0], book
    # an empty letter on its own sends nothing
    mark = qol.con.mark
    send_letter(qol, pb, "   ")
    assert not events(qol, mark, "sent") and msgs(qol, mark, B, "mail-nothing")
    assert len(mail(qol)["slots"]) == 1


def test_mail_reaches_an_offline_owner_who_is_told_on_login(qol, mb):
    pa, pb = mb
    place_box(qol, pa)
    qol.forget(A)
    time.sleep(1.5)
    stock(qol, B, "hotbar.0", "emerald", 5)
    open_parcel(qol, pb, "you weren't home")
    mark = qol.con.mark
    send_from_hotbar(qol, pb)
    s = events(qol, mark, "sent")
    assert len(s) == 1 and not s[0]["online"], qol.con.logs("SMPMAIL", mark)
    assert len(msgs(qol, mark, B, "mail-sent")) == 1
    mark = qol.con.mark
    qol.player(A)
    time.sleep(6)                                                     # the notice waits for the welcome lines
    got = msgs(qol, mark, A, "mail-waiting")
    assert len(got) == 1, msgs(qol, mark, A)
    assert events(qol, mark, "login-notice")[0]["who"] == f"{B} (5 items + a letter)"
    qol.brand.assert_ok(got)


# --------------------------------------------------------------------------------------------------- the owner's side
def test_only_the_owner_opens_it_and_it_only_gives(qol, mb):
    pa, pb = mb
    place_box(qol, pa)
    stock(qol, B, "hotbar.0", "gold_ingot", 32)
    open_parcel(qol, pb)
    send_from_hotbar(qol, pb)
    assert boxes(qol)[0]["look"] == "smp:mailbox_full"
    # B right-clicking gets a dialog to write, never the owner's mail
    open_dialog(qol, pb)
    close_dialog(pb)
    pb.close_any_screen()
    assert not mail(qol)["open"]
    stock(qol, A, "hotbar.0", "cobblestone", 10)
    stock(qol, A, "hotbar.1", "dirt", 3)
    led = qol.ledger(AREA)
    before = led.totals()
    pa.aim(X - 2, GROUND, Z, at=BOX, dy=0.5)
    mark = qol.con.mark
    pa.open_screen(pa.use, name="ContainerScreen")
    time.sleep(0.5)
    assert events(qol, mark, "opened-own") and mail(qol)["unseen"] == []
    assert boxes(qol)[0]["look"] == "smp:mailbox", "the flag goes down once opened"
    pa.screenshot("mailbox-own")
    # putting in: a plain place, a shift-click from below, a drag: all refused
    pa.click_until(pa.container_slot_xy(O_ROWS, O_HOT), lambda: cursor(qol, A) == "cobblestone")
    pa.click(pa.container_slot_xy(O_ROWS, 5))
    pa.click(pa.container_slot_xy(O_ROWS, O_HOT))                      # put it back if it stayed on the cursor
    pa.click(pa.container_slot_xy(O_ROWS, O_HOT + 1), shift=True)
    time.sleep(0.6)
    kinds = sorted(s["type"] for s in mail(qol)["slots"])
    assert kinds == ["gold_ingot"], mail(qol)
    assert msgs(qol, mark, A, "mailbox-take-only")
    # taking: a shift-click out
    pa.click(pa.container_slot_xy(O_ROWS, 0), shift=True)             # the gold sits in mail slot 0
    time.sleep(0.8)
    pa.close_screen()
    time.sleep(2.5)                                                    # the debounced save
    assert mail(qol)["slots"] == [] and inv_count(qol, A, "gold_ingot") == 32
    assert inv_count(qol, A, "cobblestone") == 10 and inv_count(qol, A, "dirt") == 3
    led.assert_conserved(before)


# --------------------------------------------------------------------------------------------------- dupe attempts
def test_an_unsent_parcel_goes_back_exactly_once(qol, mb):
    pa, pb = mb
    place_box(qol, pa)
    stock(qol, B, "hotbar.0", "diamond", 20)
    led = qol.ledger(AREA)
    before = led.totals()
    # Esc after putting items in
    open_parcel(qol, pb)
    pb.click_until(pb.container_slot_xy(P_ROWS, P_HOT), lambda: cursor(qol, B) == "diamond")
    pb.click_until(pb.container_slot_xy(P_ROWS, 0), lambda: cursor(qol, B) is None)
    pb.close_screen()
    time.sleep(0.6)
    assert inv_count(qol, B, "diamond") == 20 and mail(qol)["slots"] == []
    led.assert_conserved(before)
    # the owner takes the mailbox down while the parcel is open: back to the sender, nothing delivered
    open_parcel(qol, pb)
    pb.click_until(pb.container_slot_xy(P_ROWS, P_HOT), lambda: cursor(qol, B) == "diamond")
    pb.click_until(pb.container_slot_xy(P_ROWS, 0), lambda: cursor(qol, B) is None)
    stock(qol, A, "hotbar.0", "diamond_pickaxe")
    pa.aim(X - 2, GROUND, Z, at=BOX, dy=0.5)
    pa.mine_until_gone(BOX)
    time.sleep(1.0)
    assert inv_count(qol, B, "diamond") == 20 and mail(qol)["slots"] == []
    close_dialog(pb)
    pb.close_any_screen()
    led.assert_conserved(before, ignore=("smooth_stone", "diamond_pickaxe"))   # the mailbox item drops; the pick is new
    # the sender disconnects with items in the parcel: they come back with them
    qol.con.run(f"kill @e[type=item,x={X},y={GROUND},z={Z},distance=..4]")
    place_box(qol, pa)
    open_parcel(qol, pb)
    pb.click_until(pb.container_slot_xy(P_ROWS, P_HOT), lambda: cursor(qol, B) == "diamond")
    pb.click_until(pb.container_slot_xy(P_ROWS, 0), lambda: cursor(qol, B) is None)
    qol.forget(B)
    time.sleep(2)
    pb = qol.player(B)
    assert inv_count(qol, B, "diamond") == 20 and mail(qol)["slots"] == []


def test_a_send_that_doesnt_fit_is_refused_whole(qol, mb):
    pa, pb = mb
    with qol.override({"mailbox.rows": 1}):
        place_box(qol, pa)
        for i in range(9):
            stock(qol, B, f"hotbar.{i}", ["stone", "dirt", "sand", "gravel", "oak_log", "birch_log", "cobblestone",
                                          "andesite", "granite"][i], 64)
        led = qol.ledger(AREA)
        before = led.totals()
        open_parcel(qol, pb)
        for i in range(8):                                             # 8 stacks fill 8 of the 9 slots
            pb.click(pb.container_slot_xy(P_ROWS, P_HOT + i), shift=True)
        time.sleep(0.5)
        pb.click(pb.container_slot_xy(P_ROWS, SEND))
        time.sleep(0.8)
        assert len(mail(qol)["slots"]) == 8
        # a letter + 1 more stack + 1 more: 2 free slots needed... only 1 left: nothing goes in
        stock(qol, B, "hotbar.0", "diorite", 64)
        open_parcel(qol, pb, "two things")
        mark = qol.con.mark
        pb.click(pb.container_slot_xy(P_ROWS, P_HOT), shift=True)
        pb.click(pb.container_slot_xy(P_ROWS, P_HOT + 8), shift=True)
        time.sleep(0.5)
        pb.click(pb.container_slot_xy(P_ROWS, SEND))
        time.sleep(0.8)
        assert events(qol, mark, "full") and msgs(qol, mark, B, "mail-full")
        assert len(mail(qol)["slots"]) == 8, "nothing of a refused send went in"
        pb.close_screen()
        time.sleep(0.5)
        led.assert_conserved(before, {"diorite": 64})                 # the diorite was stocked after the snapshot


def test_explosions_pistons_and_hoppers_cant_touch_it(qol, mb):
    pa, pb = mb
    place_box(qol, pa)
    stock(qol, B, "hotbar.0", "diamond", 3)
    open_parcel(qol, pb)
    send_from_hotbar(qol, pb)
    qol.con.run(f"tp {B} {X + 30.5} {GROUND} {Z + 0.5}")
    qol.con.run(f"tp {A} {X - 30.5} {GROUND} {Z + 0.5}")
    qol.scene.set(X, GROUND - 1, Z, "hopper")                           # nothing to pull: it's no container
    qol.scene.set(X - 1, GROUND, Z, "sticky_piston[facing=east]")
    qol.scene.set(X - 2, GROUND, Z, "redstone_block")
    time.sleep(1.0)
    assert qol.con.block(*BOX)["type"] == "smooth_stone", "the piston pushed it"
    qol.con.run(f"summon tnt {X + 1.5} {GROUND} {Z + 0.5} {{fuse:1}}")
    time.sleep(2.0)
    assert qol.con.block(*BOX)["type"] == "smooth_stone" and len(boxes(qol)) == 1
    assert sorted((s["type"], s["amount"]) for s in mail(qol)["slots"]) == [("diamond", 3)]
    hop = qol.con.container(X, GROUND - 1, Z)["slots"] if qol.con.block(X, GROUND - 1, Z)["type"] == "hopper" else {}
    assert not hop, hop


# --------------------------------------------------------------------------------------------------- restarts + hints
def test_mail_and_mailboxes_survive_a_restart(qol, mb):
    pa, pb = mb
    place_box(qol, pa)
    stock(qol, B, "hotbar.0", "netherite_ingot", 2)
    open_parcel(qol, pb, "for safekeeping")
    send_from_hotbar(qol, pb)
    qol.restart_server()
    st = boxes(qol)
    assert len(st) == 1 and st[0]["owner"] == A, st
    assert st[0]["look"] == "smp:mailbox_full", "the look (flag up) is still there"
    m = mail(qol)
    assert sorted(s["type"] for s in m["slots"]) == ["netherite_ingot", "written_book"], m
    assert m["unseen"] == [{"sender": B, "items": 2, "letter": True}]
    assert inv_count(qol, B, "netherite_ingot") == 0, "the sender didn't get a copy back after the restart"


def test_the_first_day_hint_fires_once_and_not_for_mailbox_owners(qol, mb):
    pa, _ = mb
    qol.con.test("hints", C)
    qol.con.run(f"tp {C} {X - 30.5} {GROUND} {Z + 0.5}")
    mark = qol.con.mark
    qol.con.test("state", "mail-playtime", C, 40)                     # too early
    assert not msgs(qol, mark, C, "hint-mailbox")
    qol.con.test("state", "mail-playtime", C, 46)
    qol.con.test("state", "mail-playtime", C, 47)
    got = msgs(qol, mark, C, "hint-mailbox")
    assert len(got) == 1, msgs(qol, mark, C)
    qol.brand.assert_ok(got)
    # someone who already has a mailbox isn't told to craft one
    place_box(qol, pa)
    qol.con.test("hints", A)
    mark = qol.con.mark
    qol.con.test("state", "mail-playtime", A, 60)
    assert not msgs(qol, mark, A, "hint-mailbox")


def test_dying_with_a_parcel_open_drops_it_once(qol, mb):
    pa, pb = mb
    place_box(qol, pa)
    qol.con.test("reset", "graves")
    stock(qol, B, "hotbar.0", "diamond", 7)
    led = qol.ledger(AREA)
    before = led.totals()
    open_parcel(qol, pb)
    pb.click_until(pb.container_slot_xy(P_ROWS, P_HOT), lambda: cursor(qol, B) == "diamond")
    pb.click_until(pb.container_slot_xy(P_ROWS, 0), lambda: cursor(qol, B) is None)
    qol.con.run(f"kill {B}")
    time.sleep(2)
    try:
        assert mail(qol)["slots"] == []
        after = led.snapshot()
        total = after["total"].get("diamond", 0)
        assert total == 7, after                                       # on the ground or in a grave: once
    finally:
        qol.con.test("state", "respawn", B)
        qol.con.test("reset", "graves")
