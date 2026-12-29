"""Inventory buttons (QoL batch 4, docs/QOL4-PLAN.md § 6, 7, 3, 4): the client draws them (overlay SmpInvBar), the server
moves the items (smp-polish InvButtons over smp:qol). Real clicks in the browser client, plus forged smp:qol messages
(`state qol-raw`) for what a modified client could send.

Anti-dupe focus: every mover is checked with the ledger (players + cursors + open crafting grids + containers + ground)
before and after, including spam, a full inventory, a stale screen (state id), the screen closing right after a click,
a disconnect right after a click, death, and another player holding a chest open.
"""
import json
import shutil
import struct
import time
from collections import Counter

import pytest

from qol_fixtures import GROUND, PLAYERS, VIEW, Box, gui_geometry, stack_mod

X, Z = 5600, 1200                     # its own chunks, far from every other QoL scene
STAND = (X, GROUND, Z)
AREA = Box(X - 10, GROUND - 2, Z - 10, X + 10, GROUND + 6, Z + 10)
ME = "smptester"
SHOTS = stack_mod.STACK / "shots" / "inv-buttons"


# ---------------------------------------------------------------------------------------------- helpers

def bar(p) -> dict | None:
    s = p.g.js("() => window.__smpQol || null")
    return json.loads(s) if s else None


def wait_bar(p, screen, need=(), timeout=8.0) -> dict:
    """The bar as the client draws it on `screen`, once every id in `need` is there."""
    deadline = time.time() + timeout
    b = None
    while time.time() < deadline:
        b = bar(p)
        if b and b["screen"] == screen and set(need) <= {x["id"] for x in b["buttons"]}:
            return b
        p.page.wait_for_timeout(100)
    raise AssertionError(f"{p.name}: no {screen} bar with {need}; last {b}")


def btn(b, id_):
    return next(x for x in b["buttons"] if x["id"] == id_)


def btn_xy(p, b, id_):
    x = btn(b, id_)
    return p.gui_xy(x["x"] + x["w"] / 2, x["y"] + x["h"] / 2)


def press(p, id_, screen, button="left"):
    b = wait_bar(p, screen, [id_])
    p.click(btn_xy(p, b, id_), button=button)


def raw(qol, who, *fields) -> dict:
    """A smp:qol message as `who`'s client could send it: fields are (fmt, value) pairs, big-endian."""
    data = b"".join(struct.pack(">" + f, v) for f, v in fields)
    return qol.con.test("state", "qol-raw", who, data.hex() or "-")


def raw_many(qol, who, times, *fields) -> dict:
    data = b"".join(struct.pack(">" + f, v) for f, v in fields)
    return qol.con.test("state", "qol-raw", who, data.hex(), times)


def ops_since(qol, mark):
    return qol.con.logs("SMPINVBTN", mark)


def shot(p, name):
    SHOTS.mkdir(parents=True, exist_ok=True)
    src = p.screenshot(f"qol4-{name}")
    shutil.copy(src, SHOTS / f"{name}.png")


def put(qol, pos, slot, item, n=1):
    qol.con.run(f"item replace block {pos[0]} {pos[1]} {pos[2]} container.{slot} with {item} {n}")


def contents(qol, pos):
    return qol.con.container(*pos)["slots"]


def kinds(slots: dict) -> Counter:
    c = Counter()
    for it in slots.values():
        c[it["type"]] += it["amount"]
    return c


def inv_slots(qol, who) -> dict:
    return qol.con.inv(who)["slots"]


def back_to_world(p):
    """Close whatever the client shows (close_any_screen leaves the own inventory open: the server can't see it)."""
    for _ in range(5):
        if not p.g.screens or p.g.screens[-1] == "-":
            break
        p.close_screen()


def open_inventory(p):
    back_to_world(p)
    p.grab()
    p.open_screen(lambda: p.key("e"), name="InventoryScreen")


def menu_ids(qol, who) -> dict:
    return qol.con.test("state", "menu-ids", who)


def quiet_toasts(qol, page, name):
    """No toasts over the buttons in the pictures: every recipe known (no "new recipe"), the tutorial walked past
    (move, look, jump) and time for the join toasts to go."""
    qol.con.run(f"recipe give {name} *")
    page.mouse.click(VIEW[0] / 2, VIEW[1] / 2)
    page.keyboard.down("w")
    for i in range(6):
        page.keyboard.press("Space")
        page.mouse.move(300 + 80 * (i % 2), 250 + 30 * (i % 2))
        page.wait_for_timeout(500)
    page.keyboard.up("w")
    for i in range(80):                                      # the look step wants a few seconds of turning, up and down too
        page.mouse.move(200 + 300 * (i % 2), 200 + 120 * (i % 3), steps=6)
        page.wait_for_timeout(150)
    page.wait_for_timeout(9000)


@pytest.fixture(scope="module", autouse=True)
def quiet(qol):
    p = qol.player(ME)
    quiet_toasts(qol, p.page, ME)
    p.page.keyboard.press("Escape") if p.g.screens and p.g.screens[-1] != "-" else None


@pytest.fixture
def me(qol):
    p = qol.player(ME)
    s = qol.scene
    s.clear_area(X, Z, r=10)
    s.clear_inv(ME)
    qol.con.run(f"gamemode survival {ME}")
    qol.con.test("state", "qol-reset", "x")
    back_to_world(p)
    p.sneak(False)
    qol.con.run(f"tp {ME} {X + 0.5} {GROUND} {Z + 0.5} 0 0")
    p.page.wait_for_timeout(300)
    yield p
    back_to_world(qol.player(ME))                            # a test may have reconnected (a new page)
    qol.con.run(f"gamemode survival {ME}")


# ---------------------------------------------------------------------------------------------- the channel

def test_the_client_says_hello_and_gets_the_features(qol, me):
    st = qol.con.test("state", "qol-net", ME)
    assert st["hello"] == 1, st
    want = 1023 | 1024 | 2048 | 4096 | 8192 | 16384 | 32768 | (1 << 20)         # ... ladders, mouse tweaks, peek, feed, ping, activity | typing | friends | moving pictures | lucky reel | live activity | asleep | the links as pictures
    assert st["features"] == want, st
    open_inventory(me)
    b = wait_bar(me, "inventory", ["rotate", "spread", "clear", "quick", "sort-main", "trash"])
    assert b["net"]["features"] == want, b
    shot(me, "desktop-inventory")


def test_nonsense_on_the_channel_is_dropped_never_kicks(qol, me):
    qol.con.test("state", "qol-reset", "x")
    raw(qol, ME, ("B", 99))                                  # unknown type
    raw(qol, ME, ("B", 1), ("i", 0))                         # SORT, short
    raw(qol, ME, ("B", 1), ("i", 0), ("b", 1), ("i", 7))     # SORT, too long
    raw(qol, ME, ("B", 3), ("b", 9), ("i", 0), ("i", 0))     # CRAFT, unknown op
    qol.con.test("state", "qol-raw", ME, "01" + "00" * 80)   # over the size cap
    st = qol.con.test("state", "qol-net", ME)
    d = st["dropped"]
    assert d.get("type") == 1 and d.get("length") == 2 and d.get("size") == 1, d
    assert qol.con.test("state", "inv-buttons", "")["refused"] == "op"
    # a burst past the budget is dropped, not answered
    r = raw_many(qol, ME, 60, ("B", 1), ("i", 0), ("b", 1))
    assert r["online"], r
    assert qol.con.test("state", "qol-net", ME)["dropped"].get("rate", 0) >= 30


# ---------------------------------------------------------------------------------------------- 6. sort button

C = (X, GROUND, Z + 2)


def test_sort_button_sorts_a_chest_and_your_inventory_with_exact_counts(qol, me):
    qol.scene.set(*C, "chest")
    for slot, item, n in [(0, "dirt", 10), (4, "cobblestone", 20), (8, "dirt", 30), (13, "cobblestone", 50), (20, "dirt", 40)]:
        put(qol, C, slot, item, n)
    for slot, item, n in [(2, "stone", 10), (10, "dirt", 7), (17, "stone", 60)]:
        qol.con.run(f"item replace entity {ME} inventory.{slot} with minecraft:{item} {n}")
    qol.con.run(f"item replace entity {ME} hotbar.3 with minecraft:torch 5")
    led = qol.ledger(AREA)
    t0 = led.totals()
    before = contents(qol, C)
    me.aim(*STAND, at=C)
    me.open_screen(me.use)
    b = wait_bar(me, "container", ["sort-top", "sort-main"])
    shot(me, "desktop-chest")
    mark = qol.con.mark
    me.click(btn_xy(me, b, "sort-top"))
    after = contents(qol, C)
    assert kinds(after) == kinds(before)
    assert sorted(after, key=int) == ["0", "1", "2", "3"], after
    me.page.wait_for_timeout(300)                            # the 250 ms gap between two sorts
    me.click(btn_xy(me, b, "sort-main"))
    sorts = qol.con.logs("SMPSORT", mark)
    assert [s["inventory"] for s in sorts] == ["CHEST", "PLAYER"] and all(s["via"] == "button" for s in sorts), sorts
    main = {k: v for k, v in inv_slots(qol, ME).items() if 9 <= int(k) <= 35}
    assert sorted(int(k) for k in main) == [9, 10, 11], main         # stone 64 + 6, dirt 7 packed from the first slot
    assert inv_slots(qol, ME)["3"]["type"] == "torch", "the hotbar is never sorted"
    me.close_screen()
    led.assert_conserved(t0)


def test_sort_button_only_on_real_containers(qol, me):
    """A furnace gets no bar; the vault (a plugin GUI that looks like a chest) gets only your-inventory sort."""
    qol.scene.set(*C, "furnace")
    me.aim(*STAND, at=C)
    me.open_screen(me.use, name="FurnaceScreen")
    b = wait_bar(me, "other")
    assert b["buttons"] == [], b
    me.close_screen()
    me.chat("/vault")
    b = wait_bar(me, "container", ["sort-main"])
    me.page.wait_for_timeout(600)                            # VIEW arrives a tick after the open
    assert "sort-top" not in {x["id"] for x in bar(me)["buttons"]}, bar(me)
    # forged: sorting the vault's top anyway is refused (not a block container)
    w = menu_ids(qol, ME)["window"]
    mark = qol.con.mark
    raw(qol, ME, ("B", 1), ("i", w), ("b", 0))
    assert ops_since(qol, mark)[-1]["refused"] == "not-sortable"
    me.close_screen()


def test_sort_button_works_in_the_creative_inventory(qol, me):
    qol.con.run(f"gamemode creative {ME}")
    me.page.wait_for_timeout(500)
    for slot, item, n in [(4, "stone", 10), (12, "dirt", 7), (20, "stone", 60)]:
        qol.con.run(f"item replace entity {ME} inventory.{slot} with minecraft:{item} {n}")
    me.grab()
    me.open_screen(lambda: me.key("e"), name="CreativeModeInventoryScreen")
    _, _, w, h = me.gui()
    left, top = (w - 195) // 2, (h - 136) // 2
    me.click(me.gui_xy(left + 182, top + 152))               # the survival-inventory tab (bottom right)
    b = wait_bar(me, "creative", ["sort-main", "quick"])
    shot(me, "desktop-creative")
    mark = qol.con.mark
    me.click(btn_xy(me, b, "sort-main"))
    deadline = time.time() + 5
    while not qol.con.logs("SMPSORT", mark) and time.time() < deadline:
        time.sleep(0.1)
    assert qol.con.logs("SMPSORT", mark), "the sort button didn't sort in creative"
    main = {k: v for k, v in inv_slots(qol, ME).items() if 9 <= int(k) <= 35}
    assert Counter({"stone": 70, "dirt": 7}) == kinds(main) and sorted(int(k) for k in main) == [9, 10, 11], main
    assert "trash" not in {x["id"] for x in b["buttons"]}, "creative has its own destroy slot"
    me.close_screen()


# ---------------------------------------------------------------------------------------------- where they sit

def gap(a, b):
    """Free pixels between two [x, y, w, h] boxes; 0 = they touch, negative = they overlap."""
    dx = max(a[0] - (b[0] + b[2]), b[0] - (a[0] + a[2]))
    dy = max(a[1] - (b[1] + b[3]), b[1] - (a[1] + a[3]))
    return max(dx, dy)


def check_layout(b, where):
    """No button touches another button, a slot or the recipe book button; all stay inside the panel, have one size
    (the trash is a slot), and every group ends flush with the right edge of the slots."""
    box = {x["id"]: [x["x"], x["y"], x["w"], x["h"]] for x in b["buttons"]}
    assert box and b["slots"], (where, b)
    px, py, pw, ph = b["panel"]
    for id_, r in box.items():
        assert r[2:] == ([18, 18] if id_ == "trash" else [10, 10]), (where, id_, r)
        assert px + 4 <= r[0] and py + 4 <= r[1] and r[0] + r[2] <= px + pw - 4 and r[1] + r[3] <= py + ph - 4, (where, id_, "leaves the panel", r)
        for other, o in box.items():
            assert other == id_ or gap(r, o) >= 2, f"{where}: {id_} {r} and {other} {o} are {gap(r, o)} px apart"
        for sl in b["slots"]:
            assert gap(r, sl) >= 1, f"{where}: {id_} {r} touches the slot {sl}"
        if "book" in b:
            assert gap(r, b["book"]) >= 2, f"{where}: {id_} {r} touches the recipe book button {b['book']}"
    right = max(r[0] + r[2] for r in box.values())
    main = sorted(b["slots"], key=lambda q: q[1])[-1]                        # the hotbar row
    edge = max(q[0] + q[2] for q in b["slots"] if q[1] == main[1] and q[0] < px + 172)
    assert right == edge, f"{where}: the buttons end at {right}, the slots at {edge}"


def at_scale(p, n):
    p.g.js("(n) => { window.__smpHudCmd = 'guiscale ' + n }", n)
    p.page.wait_for_timeout(700)


def scaled(p, n, gx, gy):
    """gui_xy for a GUI scale set by hand."""
    k = p.g.js("() => { const c = document.getElementById('game_frame'); return c.width / c.clientWidth }")
    return gx * n / k, gy * n / k


KINDS = [("chest", "container"), ("barrel", "container"), ("shulker_box", "shulker"), ("ender_chest", "container"),
         ("crafting_table", "crafting")]


@pytest.mark.parametrize("scale", [3, 2, 1])
def test_no_button_touches_anything_on_any_screen(qol, me, scale):
    try:
        for i, (block, _) in enumerate(KINDS):
            qol.scene.set(X - 4 + 2 * i, GROUND, Z + 2, block)
        qol.scene.set(X + 6, GROUND, Z + 2, "chest[type=left,facing=north]")
        qol.scene.set(X + 7, GROUND, Z + 2, "chest[type=right,facing=north]")
        at_scale(me, scale)
        spots = [(X - 4 + 2 * i, n, k) for i, (n, k) in enumerate(KINDS)] + [(X + 6, "double chest", "container")]
        for x, name, kind in spots:
            back_to_world(me)
            me.aim(x, GROUND, Z, at=(x, GROUND, Z + 2))
            me.use()
            need = ["rotate", "spread", "clear"] if kind == "crafting" else ["sort-top", "sort-main"]
            b = wait_bar(me, kind, need)
            check_layout(b, f"{name} at scale {scale}")
            assert len(b["slots"]) == {"double chest": 90, "crafting_table": 46}.get(name, 63), (name, len(b["slots"]))
            shot(me, f"s{scale}-{name.replace(' ', '-')}")
        for name in ("InventoryScreen", "CraftingScreen"):                       # the recipe book open (then closed again)
            back_to_world(me)
            if name == "InventoryScreen":
                open_inventory(me)
                b = wait_bar(me, "inventory", ["rotate", "spread", "clear", "quick", "sort-main", "trash"])
                check_layout(b, f"inventory at scale {scale}")
                shot(me, f"s{scale}-inventory")
            else:
                me.aim(X + 4, GROUND, Z, at=(X + 4, GROUND, Z + 2))
                me.use()
                b = wait_bar(me, "crafting", ["rotate"])
            was = b["panel"][0]
            for want_moved in (True, False):
                k = bar(me)["book"]
                me.click(scaled(me, scale, k[0] + 10, k[1] + 9))
                me.page.mouse.move(5, 5)
                me.g.wait_until(lambda: (bar(me)["panel"][0] != was) == want_moved, f"{name}: the book open = {want_moved}", 5000)
                check_layout(bar(me), f"{name} with the recipe book {'open' if want_moved else 'closed'} at scale {scale}")
                if want_moved:
                    shot(me, f"s{scale}-{name}-book")
        back_to_world(me)
        qol.con.run(f"gamemode creative {ME}")
        me.page.wait_for_timeout(500)
        me.grab()
        me.open_screen(lambda: me.key("e"), name="CreativeModeInventoryScreen")
        css = me.g.js("() => { const c = document.getElementById('game_frame'); return [c.width, c.height] }")
        left, top = (-(-css[0] // scale) - 195) // 2, (-(-css[1] // scale) - 136) // 2
        me.click(scaled(me, scale, left + 182, top + 152))
        me.page.mouse.move(5, 5)
        check_layout(wait_bar(me, "creative", ["quick", "sort-main"]), f"creative at scale {scale}")
        shot(me, f"s{scale}-creative")
    finally:
        back_to_world(me)
        at_scale(me, 0)


# ---------------------------------------------------------------------------------------------- 7. quick-stack

A = (X + 2, GROUND, Z)                # chest: dirt 10
E = (X - 2, GROUND, Z)                # barrel: dirt 60
FULL = (X, GROUND, Z + 2)             # chest full of cobblestone
LOCKED = (X, GROUND, Z - 2)           # locked chest: sand
WALLED = (X + 4, GROUND, Z - 4)       # barrel inside stone: gravel
FAR = (X + 8, GROUND, Z)              # chest out of range: dirt
UNDER = (X - 2, GROUND, Z - 2)        # chest under a solid block: dirt
OPEN = (X - 2, GROUND, Z + 2)         # chest smpalt holds open: dirt


def build_quick_stack_scene(qol):
    s = qol.scene
    s.set(*A, "chest")
    put(qol, A, 0, "dirt", 10)
    s.set(*E, "barrel")
    put(qol, E, 0, "dirt", 60)
    s.set(*FULL, "chest")
    for i in range(27):
        put(qol, FULL, i, "cobblestone", 64)
    s.set(*LOCKED, 'chest{lock:{items:"minecraft:stick"}}')
    put(qol, LOCKED, 0, "sand", 1)
    s.fill(WALLED[0] - 1, WALLED[1] - 1, WALLED[2] - 1, WALLED[0] + 1, WALLED[1] + 1, WALLED[2] + 1, "stone")
    s.set(*WALLED, "barrel")
    put(qol, WALLED, 0, "gravel", 1)
    s.set(*FAR, "chest")
    put(qol, FAR, 0, "dirt", 1)
    s.set(*UNDER, "chest")
    s.set(UNDER[0], UNDER[1] + 1, UNDER[2], "stone")
    put(qol, UNDER, 0, "dirt", 1)
    s.set(*OPEN, "chest")
    put(qol, OPEN, 0, "dirt", 1)
    for slot, item, n in [(0, "dirt", 64), (1, "dirt", 64), (2, "cobblestone", 32), (3, "sand", 20), (4, "gravel", 10),
                          (5, "stone", 5)]:
        qol.con.run(f"item replace entity {ME} inventory.{slot} with minecraft:{item} {n}")
    qol.con.run(f"item replace entity {ME} hotbar.0 with minecraft:dirt 30")


def test_container_access_rules(qol, me):
    build_quick_stack_scene(qol)
    why = lambda pos: qol.con.test("state", "can-open", ME, *pos)["why"]
    assert why(A) == "" and why(E) == "" and why(FULL) == ""
    assert why(LOCKED) == "locked"
    assert why(WALLED) == "sight"
    assert why(UNDER) == "blocked"
    qol.scene.set(X + 1, GROUND, Z + 1, "furnace")
    assert why((X + 1, GROUND, Z + 1)) == "kind"
    qol.scene.set(X + 1, GROUND, Z + 1, "ender_chest")
    assert why((X + 1, GROUND, Z + 1)) == "kind"


def test_quick_stack_fills_only_chests_that_hold_the_kind(qol, me):
    build_quick_stack_scene(qol)
    alt = qol.player("smpalt")
    qol.con.run("gamemode survival smpalt")
    alt.aim(X - 3, GROUND, Z + 2, at=OPEN)
    alt.open_screen(alt.use)
    led = qol.ledger(AREA)
    t0 = led.totals()
    open_inventory(me)
    mark = qol.con.mark
    press(me, "quick", "inventory")
    deadline = time.time() + 5
    while not ops_since(qol, mark) and time.time() < deadline:
        time.sleep(0.1)
    op = ops_since(qol, mark)[-1]
    assert op["op"] == "quick-stack" and op["stacks"] == 2 and op["chests"] == 2 and op["items"] == 128, op
    dirt_in = kinds(contents(qol, A))["dirt"] + kinds(contents(qol, E))["dirt"]
    assert dirt_in == 10 + 60 + 128, (contents(qol, A), contents(qol, E))
    main = kinds({k: v for k, v in inv_slots(qol, ME).items() if 9 <= int(k) <= 35})
    assert main == Counter({"cobblestone": 32, "sand": 20, "gravel": 10, "stone": 5}), main
    hot = inv_slots(qol, ME)["0"]
    assert hot["type"] == "dirt" and hot["amount"] == 30, "the hotbar stays"
    for pos, what in [(FAR, "dirt"), (UNDER, "dirt"), (OPEN, "dirt"), (LOCKED, "sand"), (WALLED, "gravel")]:
        assert kinds(contents(qol, pos)) == Counter({what: 1}), (pos, contents(qol, pos))
    assert kinds(contents(qol, FULL)) == Counter({"cobblestone": 27 * 64})
    msg = [m for m in qol.con.logs("SMPMSG", mark) if m["key"] == "qol-quick-stack"]
    assert msg and "2 stacks into 2 chests" in msg[-1]["plain"], msg
    me.close_screen()
    alt.close_screen()
    led.assert_conserved(t0)


def test_quick_stack_spam_and_a_disconnect_never_dupe(qol, me):
    build_quick_stack_scene(qol)
    led = qol.ledger(AREA)
    t0 = led.totals()
    mark = qol.con.mark
    raw_many(qol, ME, 25, ("B", 2), ("i", 0))
    ok = [o for o in ops_since(qol, mark) if o["op"] == "quick-stack" and "refused" not in o]
    assert 1 <= len(ok) <= 2, ok                              # the 400 ms gap: one burst = one quick-stack
    led.assert_conserved(t0)
    # back to the start, then a real click and the page closed at once
    qol.scene.clear_inv(ME)
    build_quick_stack_scene(qol)
    t1 = led.totals()
    open_inventory(me)
    b = wait_bar(me, "inventory", ["quick"])
    xy = btn_xy(me, b, "quick")
    me.page.mouse.move(*xy)
    me.page.wait_for_timeout(150)
    me.page.mouse.click(*xy)
    qol.forget(ME)
    time.sleep(2)
    p = qol.player(ME)                                        # back in (the ledger only counts online players)
    p.page.wait_for_timeout(1000)
    quiet_toasts(qol, p.page, ME)                             # a new page: the tutorial again, out of later pictures
    led.assert_conserved(t1)


# ---------------------------------------------------------------------------------------------- 3. crafting grid

T = (X, GROUND, Z + 2)                # the crafting table
GRID = [(30 + 18 * (i % 3), 17 + 18 * (i // 3)) for i in range(9)]


def table_grid_xy(p, i):
    return p.screen_xy(*GRID[i])


def table_inv_xy(p, inv_index):
    """Player inventory index (9..35 main, 0..8 hotbar) inside the crafting table screen."""
    if inv_index >= 9:
        s = inv_index - 9
        return p.screen_xy(8 + (s % 9) * 18, 84 + (s // 9) * 18)
    return p.screen_xy(8 + inv_index * 18, 142)


def grid(qol, who=ME):
    return qol.con.test("state", "grid", who)


def open_table(qol, p):
    qol.scene.set(*T, "crafting_table")
    p.aim(*STAND, at=T)
    p.open_screen(p.use, name="CraftingScreen")


def test_crafting_buttons_rotate_spread_clear_with_exact_counts(qol, me):
    qol.con.run(f"item replace entity {ME} inventory.0 with minecraft:oak_planks 12")
    qol.con.run(f"item replace entity {ME} inventory.1 with minecraft:stick 2")
    open_table(qol, me)
    led = qol.ledger(AREA)
    t0 = led.totals()
    # planks: 10 in slot 0, one each in 1 and 2 (right-clicks); a stick in 4 and one in 7
    me.click(table_inv_xy(me, 9))
    me.click(table_grid_xy(me, 1), button="right")
    me.click(table_grid_xy(me, 2), button="right")
    me.click(table_grid_xy(me, 0))
    me.click(table_inv_xy(me, 10))
    me.click(table_grid_xy(me, 4), button="right")
    me.click(table_grid_xy(me, 7), button="right")
    me.click(table_inv_xy(me, 10))
    assert grid(qol)["grid"] == ["oak_planks:10", "oak_planks:1", "oak_planks:1", None, "stick:1", None, None, "stick:1", None]
    b = wait_bar(me, "crafting", ["rotate", "spread", "clear"])
    assert all(btn(b, i)["active"] for i in ("rotate", "spread", "clear")), b
    shot(me, "desktop-crafting")
    me.click(btn_xy(me, b, "spread"))
    g = grid(qol)
    assert g["grid"][:3] == ["oak_planks:4"] * 3 and g["result"] == "wooden_pickaxe:1", g
    me.click(btn_xy(me, b, "rotate"))
    g = grid(qol)
    # turned clockwise: the top row becomes the right column, the middle column the middle row
    assert g["grid"] == [None, None, "oak_planks:4", "stick:1", "stick:1", "oak_planks:4", None, None, "oak_planks:4"], g
    assert g["result"] == "", "a pickaxe on its side is no recipe"
    led.assert_conserved(t0)
    me.click(btn_xy(me, b, "clear"))
    assert grid(qol)["grid"] == [None] * 9
    main = kinds({k: v for k, v in inv_slots(qol, ME).items() if 9 <= int(k) <= 35})
    assert main == Counter({"oak_planks": 12, "stick": 2}), main
    me.close_screen()
    led.assert_conserved(t0)


def test_crafting_buttons_refuse_what_could_dupe(qol, me):
    """A held item, a stale screen (state id), a closed screen, spam, clearing into a full inventory."""
    qol.con.run(f"item replace entity {ME} inventory.0 with minecraft:oak_planks 9")
    qol.con.run(f"item replace entity {ME} inventory.1 with minecraft:cobblestone 1")
    open_table(qol, me)
    led = qol.ledger(AREA)
    t0 = led.totals()
    me.click(table_inv_xy(me, 9))
    for i in (0, 1, 2):
        me.click(table_grid_xy(me, i), button="right")
    me.click(table_inv_xy(me, 9))                             # 6 planks back, 3 in the top row
    ids = menu_ids(qol, ME)
    mark = qol.con.mark
    raw(qol, ME, ("B", 3), ("b", 0), ("i", ids["window"]), ("i", ids["state"] + 5))
    assert ops_since(qol, mark)[-1]["refused"] == "state"
    raw(qol, ME, ("B", 3), ("b", 0), ("i", ids["window"] + 1), ("i", ids["state"]))
    assert ops_since(qol, mark)[-1]["refused"] == "window"
    # an item on the cursor: refused, and the bar shows the buttons off
    me.click(table_inv_xy(me, 10))                            # holds the cobblestone
    b = wait_bar(me, "crafting", ["rotate"])
    assert not btn(b, "rotate")["active"], b
    ids = menu_ids(qol, ME)
    raw(qol, ME, ("B", 3), ("b", 0), ("i", ids["window"]), ("i", ids["state"]))
    assert ops_since(qol, mark)[-1]["refused"] == "cursor"
    me.click(table_inv_xy(me, 10))
    # spam: 40 rotations at once; whatever got through, the grid holds the same items
    ids = menu_ids(qol, ME)
    raw_many(qol, ME, 40, ("B", 3), ("b", 0), ("i", ids["window"]), ("i", ids["state"]))
    assert Counter(x for x in grid(qol)["grid"] if x) == Counter({"oak_planks:1": 3}), grid(qol)
    led.assert_conserved(t0)
    # clear into a full inventory: nothing fits, nothing moves
    for i in range(36):
        if i not in (9,):                                     # inventory.0 (index 9) holds the 6 planks
            qol.con.run(f"item replace entity {ME} {'hotbar.' + str(i) if i < 9 else 'inventory.' + str(i - 9)} with minecraft:stone 64")
    qol.con.run(f"item replace entity {ME} inventory.0 with minecraft:dirt 64")
    t1 = led.totals()
    b = wait_bar(me, "crafting", ["clear"])
    me.click(btn_xy(me, b, "clear"))
    assert Counter(x for x in grid(qol)["grid"] if x) == Counter({"oak_planks:1": 3}), grid(qol)
    led.assert_conserved(t1)
    # a click and the screen closed right after it: the grid empties into the inventory the vanilla way
    qol.scene.clear_inv(ME)
    t2 = led.totals()
    b = wait_bar(me, "crafting", ["rotate"])
    xy = btn_xy(me, b, "rotate")
    me.page.mouse.move(*xy)
    me.page.mouse.click(*xy)
    me.page.keyboard.press("Escape")
    me.page.wait_for_timeout(800)
    assert qol.con.inv(ME)["open"] != "WORKBENCH"
    led.assert_conserved(t2)


def test_crafting_buttons_in_the_inventory_grid(qol, me):
    qol.con.run(f"item replace entity {ME} inventory.0 with minecraft:oak_log 3")
    open_inventory(me)
    led = qol.ledger(AREA)
    t0 = led.totals()
    two = [(98, 18), (116, 18), (98, 36), (116, 36)]
    me.click(me.player_inv_slot_xy(9))
    me.click(me.screen_xy(*two[0]), button="right")
    me.click(me.screen_xy(*two[0]), button="right")
    me.click(me.screen_xy(*two[1]))
    assert grid(qol)["grid"] == ["oak_log:2", "oak_log:1", None, None], grid(qol)
    b = wait_bar(me, "inventory", ["rotate", "spread", "clear"])
    me.click(btn_xy(me, b, "rotate"))
    assert grid(qol)["grid"] == [None, "oak_log:2", None, "oak_log:1"], grid(qol)
    me.click(btn_xy(me, b, "spread"))                          # 3 over 2 slots: 2 + 1 (the first gets the remainder)
    assert grid(qol)["grid"] == [None, "oak_log:2", None, "oak_log:1"], grid(qol)
    me.click(btn_xy(me, b, "clear"))
    assert grid(qol)["grid"] == [None] * 4
    led.assert_conserved(t0)
    me.close_screen()


# ---------------------------------------------------------------------------------------------- 4. trash slot

def trash_state(qol):
    return qol.con.test("state", "trash-kept", ME)


def test_trash_deletes_and_undo_brings_it_back(qol, me):
    qol.con.run(f"item replace entity {ME} inventory.0 with minecraft:diamond 20")
    qol.con.run(f"item replace entity {ME} inventory.1 with minecraft:emerald 64")
    led = qol.ledger(AREA)
    t0 = led.totals()
    open_inventory(me)
    me.click(me.player_inv_slot_xy(9))                         # 20 diamonds on the cursor
    mark = qol.con.mark
    press(me, "trash", "inventory")
    deadline = time.time() + 5
    while not trash_state(qol)["kept"] and time.time() < deadline:
        time.sleep(0.1)
    assert trash_state(qol) == {"kept": True, "type": "diamond", "amount": 20}
    assert qol.con.inv(ME)["cursor"] is None
    led.assert_conserved(t0, allowed={"diamond": -20})
    me.g.wait_until(lambda: (bar(me) or {}).get("net", {}).get("trash") not in (None, "null"), "the trash slot shows it", 5000)
    shot(me, "desktop-trash")
    hint = [m for m in qol.con.logs("SMPMSG", mark) if m["key"] == "hint-trash"]
    assert len(hint) <= 1
    press(me, "trash", "inventory")                            # undo: back on the cursor
    me.g.wait_until(lambda: qol.con.inv(ME)["cursor"] is not None, "the diamonds back on the cursor", 5000)
    assert qol.con.inv(ME)["cursor"]["type"] == "diamond" and qol.con.inv(ME)["cursor"]["amount"] == 20
    me.click(me.player_inv_slot_xy(9))
    led.assert_conserved(t0)
    assert not trash_state(qol)["kept"]
    # a full stack, then a second deletion replaces the first (the first is gone for good)
    me.click(me.player_inv_slot_xy(10))
    press(me, "trash", "inventory")
    me.g.wait_until(lambda: trash_state(qol).get("type") == "emerald", "emeralds kept", 5000)
    me.click(me.player_inv_slot_xy(9))
    press(me, "trash", "inventory")
    me.g.wait_until(lambda: trash_state(qol).get("type") == "diamond", "diamonds kept", 5000)
    led.assert_conserved(t0, allowed={"diamond": -20, "emerald": -64})
    me.close_screen()


def test_trash_refuses_stale_screens_creative_and_forgets_on_death_and_disconnect(qol, me):
    qol.con.run(f"item replace entity {ME} inventory.0 with minecraft:gold_ingot 5")
    led = qol.ledger(AREA)
    t0 = led.totals()
    open_inventory(me)
    me.click(me.player_inv_slot_xy(9))
    ids = menu_ids(qol, ME)
    kept = trash_state(qol)                                  # maybe the last test's deletion: still the undo item
    mark = qol.con.mark
    raw(qol, ME, ("B", 4), ("i", 0), ("i", ids["state"] + 3), ("i", 77))
    assert ops_since(qol, mark)[-1]["refused"] == "state"
    assert qol.con.inv(ME)["cursor"]["amount"] == 5 and trash_state(qol) == kept
    # spam: a burst of deletions deletes one cursor, never more than there was (the refusal resynced: a new state id)
    ids = menu_ids(qol, ME)
    raw_many(qol, ME, 30, ("B", 4), ("i", 0), ("i", ids["state"]), ("i", 78))
    led.assert_conserved(t0, allowed={"gold_ingot": -5})
    me.close_screen()
    # death forgets it
    qol.con.run(f"kill {ME}")
    me.page.wait_for_timeout(1500)
    qol.player(ME)                                             # presses Respawn
    assert not trash_state(qol)["kept"]
    # disconnect forgets it
    qol.con.run(f"item replace entity {ME} inventory.0 with minecraft:iron_ingot 3")
    open_inventory(me)
    me.click(me.player_inv_slot_xy(9))
    press(me, "trash", "inventory")
    me.g.wait_until(lambda: trash_state(qol).get("kept"), "iron kept", 5000)
    qol.forget(ME)
    time.sleep(2)
    p = qol.player(ME)
    assert not trash_state(qol)["kept"]
    quiet_toasts(qol, p.page, ME)
    # creative: no trash button, a forged request is refused
    qol.con.run(f"gamemode creative {ME}")
    p.page.wait_for_timeout(500)
    mark = qol.con.mark
    raw(qol, ME, ("B", 4), ("i", 0), ("i", menu_ids(qol, ME)["state"]), ("i", 79))
    assert ops_since(qol, mark)[-1]["refused"] == "mode"


# ---------------------------------------------------------------------------------------------- phone + controller

def test_a_phone_taps_the_sort_button(qol):
    """Touch sends real mouse events: a tap on the bar sorts. Screenshot of the bar on a phone."""
    from conftest import Game
    from qol.test_touch_controls import Finger
    name = "smpthird"
    uid = next(u for u, n in PLAYERS if n == name)
    qol.forget(name)
    ctx = qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]}, is_mobile=True, has_touch=True)
    try:
        ctx.add_cookies([qol.stack.cookie(uid)])
        g = Game(ctx.new_page(), qol.stack.base)
        g.open()
        g.wait_until(lambda: g.in_world, f"{name} in the world")
        g.page.wait_for_timeout(2500)
        if g.js("() => !!document.getElementById('smp-voice-choice')"):
            r = g.js("""() => { const b = document.querySelector('#smp-voice-choice [data-mode=vad]').getBoundingClientRect();
                return [b.left + b.width / 2, b.top + b.height / 2]; }""")
            g.page.touchscreen.tap(r[0], r[1])
            g.page.wait_for_timeout(500)
        qol.con.run(f"gamemode survival {name}")
        qol.con.run(f"tp {name} {X + 3.5} {GROUND} {Z + 3.5}")
        quiet_toasts(qol, g.page, name)
        qol.scene.clear_inv(name)
        for slot, item, n in [(3, "stone", 10), (12, "dirt", 7), (20, "stone", 60)]:
            qol.con.run(f"item replace entity {name} inventory.{slot} with minecraft:{item} {n}")
        n0 = len(g.screens)
        g.page.keyboard.press("e")
        g.wait_until(lambda: "InventoryScreen" in g.screens[n0:], "the inventory on the phone", 8000)
        g.page.wait_for_timeout(600)

        class P:
            pass
        ph = P()
        ph.g, ph.page, ph.name = g, g.page, name
        b = wait_bar(ph, "inventory", ["sort-main", "trash"])
        scale, dens, _, _ = gui_geometry(g)
        x = btn(b, "sort-main")
        xy = ((x["x"] + x["w"] / 2) * scale / dens, (x["y"] + x["h"] / 2) * scale / dens)
        SHOTS.mkdir(parents=True, exist_ok=True)
        g.page.screenshot(path=str(SHOTS / "phone-inventory.png"))
        mark = qol.con.mark
        Finger(g).tap(*xy)
        deadline = time.time() + 6
        while not qol.con.logs("SMPSORT", mark) and time.time() < deadline:
            time.sleep(0.1)
        sorts = qol.con.logs("SMPSORT", mark)
        assert sorts and sorts[-1]["via"] == "button" and sorts[-1]["player"] == name, sorts
        main = {k: v for k, v in inv_slots(qol, name).items() if 9 <= int(k) <= 35}
        assert sorted(int(k) for k in main) == [9, 10, 11], main
    finally:
        ctx.close()


def test_the_controller_cursor_presses_a_button(qol, me):
    from qol.test_gamepad import A as PAD_A, B as PAD_B, STUB, Pad
    for slot, item, n in [(3, "stone", 10), (12, "dirt", 7), (20, "stone", 60)]:
        qol.con.run(f"item replace entity {ME} inventory.{slot} with minecraft:{item} {n}")
    me.g.js(STUB)
    pad = Pad(me)
    pad.neutral()
    try:
        open_inventory(me)
        b = wait_bar(me, "inventory", ["sort-main"])
        pad.axes(lx=0.4)                                      # the drawn cursor wakes up once the pad is used here
        me.page.wait_for_timeout(120)
        pad.axes()
        me.page.wait_for_timeout(300)
        pad.steer_to(btn_xy(me, b, "sort-main"), tol=3)
        shot(me, "controller-inventory")
        mark = qol.con.mark
        pad.tap(PAD_A)
        deadline = time.time() + 6
        while not qol.con.logs("SMPSORT", mark) and time.time() < deadline:
            time.sleep(0.1)
        sorts = qol.con.logs("SMPSORT", mark)
        assert sorts and sorts[-1]["via"] == "button", sorts
        main = {k: v for k, v in inv_slots(qol, ME).items() if 9 <= int(k) <= 35}
        assert sorted(int(k) for k in main) == [9, 10, 11], main
        pad.tap(PAD_B)
    finally:
        pad.neutral()
        me.g.js("() => { if (window.__smpRealPads) navigator.getGamepads = window.__smpRealPads; }")
