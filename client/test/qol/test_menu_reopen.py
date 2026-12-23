"""A menu opened again while it is already open (cars-audit finding 2026-12-22, checked on every live menu).

A second right-click on a mailbox or grave, or /vault typed while the vault is open (a modified client can send either
at will), makes the server open the SAME inventory again: Paper first closes the current view (InventoryCloseEvent,
reason OPEN_NEW) and then opens it anew. If the close handler took that close for "the last viewer left" and dropped
the menu's bookkeeping, the reopened screen would be an orphan that no longer writes back: items taken out would stay
in the stored copy too (dupe), items put in would vanish (loss).

`smppolish test reopen <player>` does exactly what Paper does on the re-click (close the view, open the same
inventory again). Every test takes items out of the reopened screen and puts items back in, closes it, and then checks
the stored copy, the item ledger, and that the bookkeeping is gone once nobody looks any more.
"""
import time

import pytest

from qol_fixtures import GROUND, Box

from .test_graves import die_at, grave_at, immediate_respawn, open_grave, players   # noqa: F401 (fixtures)
from .test_graves import SPOT, VICTIM, X as GX, Z as GZ, AREA as GAREA
from .test_mailbox import (A, B, AREA as MAREA, BOX, O_HOT, O_ROWS, X as MX, Z as MZ, cursor, inv_count,   # noqa: F401
                           mail, mb, open_parcel, place_box, send_from_hotbar, stock)
from .test_vault import AREA as VAREA, HOTBAR0, OWNER, open_vault, vault, vault_types, vp   # noqa: F401


def reopen(qol, name, times=1):
    for _ in range(times):
        r = qol.con.test("reopen", name)
        assert r["viewers"] == 1, r
        time.sleep(0.3)


# --------------------------------------------------------------------------------------------------- vault
def test_vault_reopened_while_open_still_writes_back(qol, vp):
    qol.con.run(f"item replace entity {OWNER} hotbar.0 with diamond 10")
    qol.con.run(f"item replace entity {OWNER} hotbar.1 with gold_ingot 6")
    led = qol.ledger(VAREA)
    before = led.totals()
    open_vault(qol, vp)
    vp.move(vp.container_slot_xy(1, HOTBAR0), vp.container_slot_xy(1, 0))           # diamonds in
    time.sleep(0.5)
    assert vault_types(qol, OWNER) == ["diamond"]
    reopen(qol, OWNER, 3)                                                           # /vault again, three times
    assert qol.con.player(OWNER)["open"] == "CHEST" and vault(qol, OWNER)["open"]
    vp.move(vp.container_slot_xy(1, 0), vp.container_slot_xy(1, HOTBAR0 + 5))       # diamonds out again
    vp.move(vp.container_slot_xy(1, HOTBAR0 + 1), vp.container_slot_xy(1, 3))       # gold in
    time.sleep(0.6)
    assert vault_types(qol, OWNER) == ["gold_ingot"], vault(qol, OWNER)
    led.assert_conserved(before)
    vp.close_screen()
    time.sleep(0.6)
    st = vault(qol, OWNER)
    assert not st["open"], "nobody looks any more: the open copy is let go"
    assert [s.get("type") for s in st["slots"] if s] == ["gold_ingot"], st
    assert inv_count(qol, OWNER, "diamond") == 10 and inv_count(qol, OWNER, "gold_ingot") == 0
    led.assert_conserved(before)
    open_vault(qol, vp)                                                             # opened fresh: the same contents
    assert vault_types(qol, OWNER) == ["gold_ingot"]
    vp.close_screen()


# --------------------------------------------------------------------------------------------------- mailbox
def test_mailbox_reopened_while_open_still_gives_each_item_once(qol, mb):
    pa, pb = mb
    place_box(qol, pa)
    stock(qol, B, "hotbar.0", "emerald", 20)
    open_parcel(qol, pb)
    send_from_hotbar(qol, pb)
    assert [s["type"] for s in mail(qol)["slots"]] == ["emerald"]
    led = qol.ledger(MAREA)
    before = led.totals()
    pa.aim(MX - 2, GROUND, MZ, at=BOX, dy=0.5)
    pa.open_screen(pa.use, name="ContainerScreen")
    time.sleep(0.5)
    assert mail(qol)["open"]
    reopen(qol, A, 3)
    # a plain pick-up and put-down (not a shift-click): the stack object itself moves to the cursor, so a screen
    # that stopped writing back would leave the emeralds in the stored copy as well
    pa.move(pa.container_slot_xy(O_ROWS, 0), pa.container_slot_xy(O_ROWS, O_HOT + 4))
    time.sleep(0.8)
    assert mail(qol)["slots"] == [] and inv_count(qol, A, "emerald") == 20, mail(qol)
    led.assert_conserved(before)
    # new mail lands in the reopened view itself (a view that lost its bookkeeping would never show it) and comes out once
    stock(qol, B, "hotbar.0", "gold_ingot", 5)
    before = led.totals()
    open_parcel(qol, pb)
    send_from_hotbar(qol, pb)
    assert [s["type"] for s in mail(qol)["slots"]] == ["gold_ingot"]
    pa.move(pa.container_slot_xy(O_ROWS, 0), pa.container_slot_xy(O_ROWS, O_HOT + 5))
    time.sleep(0.8)
    assert mail(qol)["slots"] == [] and inv_count(qol, A, "gold_ingot") == 5, (mail(qol), qol.con.inv(A))
    led.assert_conserved(before)
    pa.close_screen()
    time.sleep(2.5)                                                                 # the debounced save
    m = mail(qol)
    assert m["slots"] == [] and not m["open"], m
    led.assert_conserved(before)


# --------------------------------------------------------------------------------------------------- grave
def test_grave_reopened_while_open_gives_each_item_once(qol, players):
    qol.con.run(f"give {VICTIM} diamond 5")
    qol.con.run(f"give {VICTIM} bread 12")
    time.sleep(0.3)
    g, _ = die_at(qol, SPOT)
    assert g is not None
    led = qol.ledger(GAREA)
    before = led.totals()
    p = players[VICTIM]
    open_grave(p, SPOT, (GX, GROUND, GZ + 1))
    time.sleep(0.5)
    assert qol.con.player(VICTIM)["open"] == "CHEST"
    reopen(qol, VICTIM, 3)
    p.move(p.container_slot_xy(1, 0), p.container_slot_xy(1, 9 + 27 + 4))           # one stack out, picked up whole
    time.sleep(0.8)
    led.assert_conserved(before)
    left = grave_at(qol, *SPOT)
    assert left is not None
    p.close_screen()
    time.sleep(0.8)
    led.assert_conserved(before)
    open_grave(p, SPOT, (GX, GROUND, GZ + 1))                                       # the rest, from a fresh screen
    time.sleep(0.5)
    for slot in range(9):
        p.click(p.container_slot_xy(1, slot), shift=True)
    time.sleep(1.0)
    assert grave_at(qol, *SPOT) is None, "an emptied grave disappears"
    assert inv_count(qol, VICTIM, "diamond") == 5 and inv_count(qol, VICTIM, "bread") == 12
    led.assert_conserved(before)
