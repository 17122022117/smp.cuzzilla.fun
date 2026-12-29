"""Inventory sorting: right-click an empty slot (empty cursor). Real clicks in the browser client.

Exploit focus: the item multiset never changes (ledger) even with another viewer holding items on their cursor and a
hopper feeding the chest; items with different data never merge; hotbar/armour/offhand untouched; only real
containers (not furnaces, not plugin GUIs); a right-click with an item on the cursor stays vanilla.
"""
import time
from collections import Counter

import pytest

from qol_fixtures import GROUND, Box

X, Z = 160, 0
STAND = (X, GROUND, Z)
C = (X, GROUND, Z + 2)                          # the container
AREA = Box(X - 8, GROUND - 3, Z - 6, X + 8, GROUND + 8, Z + 10)


@pytest.fixture
def sorter(qol):
    p = qol.player("smptester")
    s = qol.scene
    s.clear_area(X, Z + 2, r=8)
    s.clear_inv(p.name)
    p.sneak(False)
    yield p
    p.close_any_screen()


def put(qol, slot, item, count=1, pos=C):
    qol.con.run(f"item replace block {pos[0]} {pos[1]} {pos[2]} container.{slot} with {item} {count}")


def open_container(p, pos=C):
    p.aim(*STAND, at=pos, dy=0.5)
    p.use()


def contents(qol, pos=C):
    return qol.con.container(*pos)["slots"]


def multiset(slots: dict) -> Counter:
    c = Counter()
    for it in slots.values():
        c[(it["type"], it["components"])] += it["amount"]
    return c


def sorts_since(qol, mark):
    return qol.con.logs("SMPSORT", mark)


def test_right_click_on_an_empty_slot_sorts_and_merges_a_chest(qol, sorter):
    qol.scene.set(*C, "chest")
    for slot, item, n in [(0, "dirt", 10), (4, "cobblestone", 20), (8, "dirt", 30), (13, "cobblestone", 50), (20, "dirt", 40)]:
        put(qol, slot, item, n)
    before = contents(qol)
    led = qol.ledger(AREA)
    t0 = led.totals()
    open_container(sorter)
    mark = qol.con.mark
    sorter.click(sorter.container_slot_xy(3, 26), button="right")
    after = contents(qol)
    assert len(sorts_since(qol, mark)) == 1
    assert multiset(after) == multiset(before)
    assert sorted(after, key=int) == ["0", "1", "2", "3"], after          # packed from slot 0
    amounts = [(after[k]["type"], after[k]["amount"]) for k in ("0", "1", "2", "3")]
    assert sorted(amounts) == sorted([("dirt", 64), ("dirt", 16), ("cobblestone", 64), ("cobblestone", 6)]), amounts
    types = [a[0] for a in amounts]
    assert types[0] == types[1] and types[2] == types[3], f"kinds not grouped: {amounts}"
    sorter.close_screen()
    led.assert_conserved(t0)


def test_items_with_different_data_never_merge(qol, sorter):
    qol.scene.set(*C, "chest")
    items = [(1, "diamond_sword[damage=10]", 1), (3, "diamond_sword", 1), (5, "diamond_sword[damage=10]", 1),
             (7, "enchanted_book[stored_enchantments={sharpness:3}]", 1), (9, "enchanted_book[stored_enchantments={sharpness:2}]", 1),
             (11, 'paper[custom_name="Bob"]', 5), (12, "paper", 5), (14, 'paper[custom_name="Bob"]', 3),
             (16, 'shulker_box[container=[{slot:0,item:{id:"minecraft:diamond",count:2}}]]', 1), (18, "shulker_box", 1),
             (22, 'writable_book[writable_book_content={pages:["hello"]}]', 1)]
    for slot, item, n in items:
        put(qol, slot, item, n)
    before = contents(qol)
    assert len(before) == len(items), f"setup failed: {before}"
    open_container(sorter)
    sorter.click(sorter.container_slot_xy(3, 26), button="right")
    after = contents(qol)
    sorter.close_screen()
    assert multiset(after) == multiset(before), "item data changed or items merged across data"
    named = [it for it in after.values() if it["type"] == "paper" and "Bob" in it["components"]]
    plain = [it for it in after.values() if it["type"] == "paper" and "Bob" not in it["components"]]
    assert [it["amount"] for it in named] == [8] and [it["amount"] for it in plain] == [5], after
    swords = sorted(it.get("damage", 0) for it in after.values() if it["type"] == "diamond_sword")
    assert swords == [0, 10, 10], after
    assert len(after) == 10, after                          # 11 stacks, the two named papers merged


def test_own_inventory_sorts_only_the_main_area(qol, sorter):
    con = qol.con
    con.run(f"item replace entity {sorter.name} hotbar.0 with minecraft:diamond_pickaxe")
    con.run(f"item replace entity {sorter.name} hotbar.4 with minecraft:dirt 3")
    con.run(f"item replace entity {sorter.name} weapon.offhand with minecraft:shield")
    con.run(f"item replace entity {sorter.name} armor.head with minecraft:iron_helmet")
    for slot, item, n in [(2, "stone", 10), (10, "dirt", 7), (17, "stone", 60), (26, "torch", 5)]:
        con.run(f"item replace entity {sorter.name} inventory.{slot} with minecraft:{item} {n}")   # inv index 9+slot
    time.sleep(1.0)   # 1.8 combat (smp-polish Combat) stamps the pickaxe + shield within half a second: snapshot after
    before = con.inv(sorter.name)["slots"]
    sorter.key("e")
    mark = con.mark
    sorter.click(sorter.player_inv_slot_xy(31), button="right")      # inventory.22 = index 31: empty
    sorter.close_screen()
    after = con.inv(sorter.name)["slots"]
    assert len(sorts_since(qol, mark)) == 1
    for keep in ("0", "4", "40", "39"):                     # hotbar 0, hotbar 4, offhand, helmet
        assert after[keep] == before[keep], keep
    main_before = {k: v for k, v in before.items() if 9 <= int(k) <= 35}
    main_after = {k: v for k, v in after.items() if 9 <= int(k) <= 35}
    assert multiset(main_after) == multiset(main_before)
    assert sorted(int(k) for k in main_after) == [9, 10, 11, 12], main_after   # stone 64+6, dirt, torch packed


def test_right_click_with_an_item_on_the_cursor_stays_vanilla(qol, sorter):
    qol.scene.set(*C, "chest")
    put(qol, 0, "dirt", 10)
    put(qol, 9, "stone", 4)
    led = qol.ledger(AREA)
    t0 = led.totals()
    open_container(sorter)
    mark = qol.con.mark
    sorter.click(sorter.container_slot_xy(3, 0))                     # pick up the dirt
    sorter.click(sorter.container_slot_xy(3, 26), button="right")    # vanilla: places ONE dirt
    after = contents(qol)
    assert after.get("26", {}).get("amount") == 1 and not sorts_since(qol, mark), after
    sorter.click(sorter.container_slot_xy(3, 0))                     # put the rest back
    sorter.close_screen()
    led.assert_conserved(t0)


def test_no_dupe_with_a_second_viewer_holding_items_and_a_hopper_feeding(qol, sorter):
    """smpalt watches the same chest holding a stack on the cursor; a hopper keeps feeding it; smptester sorts
    repeatedly. Every item is accounted for at the end."""
    alt = qol.player("smpalt")
    s = qol.scene
    s.set(*C, "chest")
    s.set(C[0], C[1] + 1, C[2], 'hopper[facing=down]{Items:[{Slot:0b,id:"minecraft:cobblestone",count:64},'
                                '{Slot:1b,id:"minecraft:dirt",count:64}]}')
    for slot, item, n in [(0, "dirt", 10), (3, "cobblestone", 20), (8, "sand", 30), (13, "dirt", 50), (20, "sand", 40)]:
        put(qol, slot, item, n)
    led = qol.ledger(AREA)
    t0 = led.totals()
    # smpalt opens the chest from the other side and takes the sand stack onto the cursor
    alt.aim(C[0], GROUND, C[2] + 2, at=C, dy=0.5)
    alt.use()
    assert qol.con.player(alt.name)["open"] == "CHEST"
    alt.click(alt.container_slot_xy(3, 8))
    assert qol.con.inv(alt.name)["cursor"]["type"] == "sand"
    open_container(sorter)
    mark = qol.con.mark
    for _ in range(5):
        sorter.click(sorter.container_slot_xy(3, 26), button="right")
        time.sleep(0.3)
    assert len(sorts_since(qol, mark)) >= 3
    led.assert_conserved(t0)                                # mid-flight: hopper moving, cursor held
    alt.click(alt.container_slot_xy(3, 26))                 # drop the cursor stack back in
    alt.close_screen()
    sorter.close_screen()
    led.assert_conserved(t0)
    assert qol.con.inv(alt.name)["cursor"] is None


@pytest.mark.parametrize("block,rows", [("barrel[facing=up]", 3), ("shulker_box", 3)])
def test_barrel_and_shulker_box(qol, sorter, block, rows):
    qol.scene.set(*C, block)
    for slot, item, n in [(1, "dirt", 5), (7, "stone", 5), (19, "dirt", 5)]:
        put(qol, slot, item, n)
    before = contents(qol)
    open_container(sorter)
    sorter.click(sorter.container_slot_xy(rows, 26), button="right")
    after = contents(qol)
    sorter.close_screen()
    assert multiset(after) == multiset(before) and sorted(after, key=int) == ["0", "1"], after


def test_double_chest(qol, sorter):
    qol.scene.set(C[0], C[1], C[2], "chest[type=left,facing=north]")
    qol.scene.set(C[0] + 1, C[1], C[2], "chest[type=right,facing=north]")
    for slot, item, n in [(0, "dirt", 5), (26, "stone", 5)]:
        put(qol, slot, item, n)
    for slot, item, n in [(5, "dirt", 5), (20, "stone", 60)]:
        put(qol, slot, item, n, pos=(C[0] + 1, C[1], C[2]))
    led = qol.ledger(AREA)
    t0 = led.totals()
    open_container(sorter)
    assert qol.con.player(sorter.name)["open"] == "CHEST"
    mark = qol.con.mark
    sorter.click(sorter.container_slot_xy(6, 40), button="right")   # empty in both halves' layouts
    sorter.close_screen()
    assert len(sorts_since(qol, mark)) == 1
    assert sorts_since(qol, mark)[0]["slots"] == 54
    led.assert_conserved(t0)


def test_own_ender_chest(qol, sorter):
    for slot, item, n in [(2, "dirt", 5), (20, "dirt", 5), (9, "emerald", 3)]:
        qol.con.run(f"item replace entity {sorter.name} enderchest.{slot} with minecraft:{item} {n}")
    qol.scene.set(*C, "ender_chest")
    open_container(sorter)
    assert qol.con.player(sorter.name)["open"] == "ENDER_CHEST"
    mark = qol.con.mark
    sorter.click(sorter.container_slot_xy(3, 26), button="right")
    sorter.close_screen()
    assert len(sorts_since(qol, mark)) == 1


def test_a_furnace_is_not_sorted(qol, sorter):
    qol.scene.set(*C, "furnace")
    open_container(sorter)
    assert qol.con.player(sorter.name)["open"] == "FURNACE"
    mark = qol.con.mark
    # furnace fuel slot (vanilla layout: 56,53 in a 176x166 screen)
    sorter.click(sorter.screen_xy(56, 53), button="right")
    sorter.close_screen()
    assert not sorts_since(qol, mark)


def test_rapid_clicks_are_rate_limited(qol, sorter):
    qol.scene.set(*C, "chest")
    put(qol, 0, "dirt", 5)
    put(qol, 5, "dirt", 5)
    open_container(sorter)
    xy = sorter.container_slot_xy(3, 26)
    sorter.page.mouse.move(*xy)
    mark = qol.con.mark
    for _ in range(4):
        sorter.page.mouse.click(*xy, button="right")
        sorter.page.wait_for_timeout(40)
    time.sleep(0.8)
    sorter.close_screen()
    assert len(sorts_since(qol, mark)) == 1


def test_one_hint_about_the_buttons_once_the_first_chest_is_closed(qol, sorter):
    """Two chat lines used to come at once behind the open chest (EXPLAIN-AUDIT # 28): now one, when it can be read."""
    qol.con.test("hints", sorter.name)
    mark = qol.con.mark
    for _ in range(2):
        qol.scene.set(*C, "air")
        qol.scene.set(*C, "chest")
        open_container(sorter)
        time.sleep(1.5)
        if _ == 0:
            assert not [m for m in qol.con.logs("SMPMSG", mark) if m["to"] == sorter.name], "nothing behind the open chest"
        sorter.close_screen()
        time.sleep(1.5)
    msgs = [m for m in qol.con.logs("SMPMSG", mark) if m["to"] == sorter.name and m["key"] == "hint-inv-buttons"]
    assert len(msgs) == 1, qol.con.logs("SMPMSG", mark)
    qol.brand.assert_ok(msgs)
