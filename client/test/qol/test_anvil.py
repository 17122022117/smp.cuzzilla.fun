"""Anvil: no 40-level cap, Mending + Infinity on bows. Real anvil GUI clicks in the browser client."""
import time

import pytest

from qol_fixtures import GROUND

X, Z = 360, 0
ANVIL = (X, GROUND, Z + 2)
HOTBAR = 30                                       # anvil_xy index of hotbar slot 0


@pytest.fixture
def smith(qol):
    p = qol.player("smptester")
    qol.scene.clear_area(X, Z, r=6)
    qol.scene.clear_inv(p.name)
    p.close_any_screen()
    qol.scene.set(*ANVIL, "anvil")
    yield p
    p.close_any_screen()


def open_anvil(qol, p):
    p.aim(X, GROUND, Z, at=ANVIL, dy=0.6)
    p.use()
    assert qol.con.player(p.name)["open"] == "ANVIL"


def combine(qol, p, first_hotbar=0, second_hotbar=1):
    p.click(p.anvil_xy(HOTBAR + first_hotbar), shift=True)
    p.click(p.anvil_xy(HOTBAR + second_hotbar), shift=True)
    time.sleep(0.5)
    return qol.con.test("state", "anvil-last")


def level(qol, name):
    return qol.con.player(name)["level"]


def held(qol, name, slot="0"):
    return qol.con.inv(name)["slots"].get(slot)


@pytest.mark.parametrize("bow,book,expect", [
    ("bow[enchantments={infinity:1}]", "enchanted_book[stored_enchantments={mending:1}]", "mending"),
    ("bow[enchantments={mending:1}]", "enchanted_book[stored_enchantments={infinity:1}]", "infinity"),
])
def test_mending_and_infinity_on_one_bow(qol, smith, bow, book, expect):
    qol.con.run(f"item replace entity {smith.name} hotbar.0 with {bow}")
    qol.con.run(f"item replace entity {smith.name} hotbar.1 with {book}")
    qol.con.run(f"xp set {smith.name} 30 levels")
    open_anvil(qol, smith)
    mark = qol.con.mark
    st = combine(qol, smith)
    assert st["result"] == "bow", st
    added = qol.con.logs("SMPANVIL", mark)
    assert added and added[-1]["added"] == expect, added
    cost = st["cost"]
    smith.click(smith.anvil_xy(2), shift=True)                 # take the result
    time.sleep(0.6)
    smith.close_screen()
    inv = qol.con.inv(smith.name)["slots"]
    bows = [v for v in inv.values() if v["type"] == "bow"]
    assert len(bows) == 1 and "mending" in bows[0]["components"] and "infinity" in bows[0]["components"], inv
    assert not any(v["type"] == "enchanted_book" for v in inv.values()), "the book wasn't used up"
    assert level(qol, smith.name) == 30 - cost


def test_other_incompatible_pairs_stay_vanilla(qol, smith):
    qol.con.run(f"item replace entity {smith.name} hotbar.0 with diamond_sword[enchantments={{sharpness:1}}]")
    qol.con.run(f"item replace entity {smith.name} hotbar.1 with enchanted_book[stored_enchantments={{smite:1}}]")
    qol.con.run(f"xp set {smith.name} 30 levels")
    open_anvil(qol, smith)
    mark = qol.con.mark
    combine(qol, smith)
    assert not qol.con.logs("SMPANVIL", mark)
    smith.click(smith.anvil_xy(2), shift=True)
    time.sleep(0.5)
    smith.close_screen()
    swords = [v for v in qol.con.inv(smith.name)["slots"].values() if v["type"] == "diamond_sword"]
    assert len(swords) == 1 and "smite" not in swords[0]["components"], swords


def test_no_too_expensive_cap(qol, smith):
    qol.con.run(f"item replace entity {smith.name} hotbar.0 with diamond_sword[repair_cost=39]")
    qol.con.run(f"item replace entity {smith.name} hotbar.1 with enchanted_book[stored_enchantments={{sharpness:1}}]")
    qol.con.run(f"xp set {smith.name} 10 levels")
    open_anvil(qol, smith)
    mark = qol.con.mark
    st = combine(qol, smith)
    assert st["result"] == "diamond_sword" and st["cost"] >= 40 and st["max"] > 40, st
    cost = st["cost"]
    shown = [m for m in qol.con.logs("SMPMSG", mark) if m["key"] == "anvil-cost"]
    assert shown and str(cost) in shown[-1]["plain"], shown
    qol.brand.assert_ok(shown)
    smith.click(smith.anvil_xy(2), shift=True)                 # 10 levels: can't afford it
    time.sleep(0.5)
    assert level(qol, smith.name) == 10
    qol.con.run(f"xp set {smith.name} {cost + 5} levels")
    smith.close_screen()
    open_anvil(qol, smith)
    st = combine(qol, smith)
    smith.click(smith.anvil_xy(2), shift=True)
    time.sleep(0.6)
    smith.close_screen()
    swords = [v for v in qol.con.inv(smith.name)["slots"].values() if v["type"] == "diamond_sword"]
    assert len(swords) == 1 and "sharpness" in swords[0]["components"], qol.con.inv(smith.name)
    assert level(qol, smith.name) == 5
