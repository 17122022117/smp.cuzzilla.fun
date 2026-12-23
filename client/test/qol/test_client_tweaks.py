"""Client tweaks (QoL batch 4, docs/QOL4-PLAN.md § 21 faster ladders, § 9 mouse tweaks): our client does them, the server
only switches them on (smp:qol FEATURES bits 16 and 32).

Ladders: climb speeds measured from the server's view of the player (what Paper's movement checks see), against the
same climb with the feature switched off, and the server log must show no movement complaint. Mouse tweaks: item counts
(the ledger) after every scroll and drag, spam included; they're made of vanilla clicks, so nothing can dupe, and the
test proves it.
"""
import time
from collections import Counter

import pytest

from qol_fixtures import GROUND, Box

X, Z = 5700, 1200                     # its own chunks, far from every other QoL scene
ME = "smptester"
AREA = Box(X - 8, GROUND - 2, Z - 8, X + 8, GROUND + 16, Z + 8)
TOP = 13                              # ladders from GROUND to GROUND + TOP - 1


def back_to_world(p):
    for _ in range(5):
        if not p.g.screens or p.g.screens[-1] == "-":
            break
        p.close_screen()


@pytest.fixture
def me(qol):
    p = qol.player(ME)
    qol.scene.clear_area(X, Z, r=8)
    qol.scene.clear_inv(ME)
    qol.con.run(f"gamemode survival {ME}")
    back_to_world(p)
    p.sneak(False)
    p.page.keyboard.up("w")
    qol.con.run(f"effect clear {ME}")
    qol.con.run(f"tp {ME} {X + 0.5} {GROUND} {Z - 2.5} 0 0")
    p.page.wait_for_timeout(300)
    yield p
    for k in ("w", "Shift"):
        p.page.keyboard.up(k)
    back_to_world(qol.player(ME))


# ---------------------------------------------------------------------------------------------- 21. ladders

def build_ladder(qol):
    s = qol.scene
    s.fill(X, GROUND, Z + 1, X, GROUND + TOP + 1, Z + 1, "stone")         # the wall the ladder hangs on
    s.fill(X, GROUND, Z, X, GROUND + TOP - 1, Z, "ladder[facing=north]")
    s.set(X, GROUND + TOP, Z, "air")


def y_of(qol):
    return qol.con.player(ME)["y"]


def climb_speed(qol, p, lo, hi, up=True, keys=("w",), timeout=12.0):
    """Blocks per second between heights lo and hi (relative to GROUND), from server positions; holds `keys`."""
    samples = []
    p.grab()
    for k in keys:
        p.page.keyboard.down(k)
    try:
        t0 = time.time()
        while time.time() - t0 < timeout:
            y = y_of(qol) - GROUND
            samples.append((time.time(), y))
            if (up and y >= hi + 0.5) or (not up and y <= lo - 0.5):
                break
            time.sleep(0.05)
    finally:
        for k in keys:
            p.page.keyboard.up(k)
    span = [(t, y) for t, y in samples if lo <= y <= hi]
    assert len(span) >= 4, f"not enough samples between {lo} and {hi}: {samples}"
    (t1, y1), (t2, y2) = span[0], span[-1]
    return abs(y2 - y1) / (t2 - t1)


def stand_at_ladder(qol, p, y=0.0):
    qol.con.run(f"tp {ME} {X + 0.5} {GROUND + y} {Z + 0.5} 0 0")              # facing south, into the ladder
    p.page.wait_for_timeout(700)


def movement_complaints(qol, mark):
    return [l for l in qol.con.proc.lines[mark:] if "moved wrongly" in l or "moved too quickly" in l]


def test_ladders_climb_faster_up_and_down(qol, me):
    build_ladder(qol)
    mark = qol.con.mark
    stand_at_ladder(qol, me)
    up = climb_speed(qol, me, 1.5, 9.0)
    stand_at_ladder(qol, me, TOP - 1.0)
    down = climb_speed(qol, me, 2.0, 10.0, up=False, keys=())
    me.page.wait_for_timeout(800)
    assert qol.con.player(ME)["health"] == 20.0, "sliding down fast never hurts"
    with qol.override({"qol4-client.ladders.enabled": False}):
        me.page.wait_for_timeout(800)
        assert qol.con.test("state", "qol-net", ME)["features"] & 16 == 0
        stand_at_ladder(qol, me)
        up0 = climb_speed(qol, me, 1.5, 9.0)
        stand_at_ladder(qol, me, TOP - 1.0)
        down0 = climb_speed(qol, me, 2.0, 10.0, up=False, keys=())
    print(f"ladder speeds b/s: up {up:.2f} (vanilla {up0:.2f}), down {down:.2f} (vanilla {down0:.2f})")
    assert 2.1 <= up0 <= 2.6 and 2.7 <= down0 <= 3.3, (up0, down0)           # vanilla: 2.35 and 3.0
    assert 3.2 <= up <= 3.9 and 4.1 <= down <= 4.9, (up, down)                # ours: 3.53 and 4.5
    assert not movement_complaints(qol, mark), movement_complaints(qol, mark)


def test_sneaking_still_holds_you_and_climbs_at_vanilla_speed(qol, me):
    build_ladder(qol)
    mark = qol.con.mark
    stand_at_ladder(qol, me, 5.0)
    me.sneak(True)
    try:
        y0 = y_of(qol)
        me.page.wait_for_timeout(1500)
        assert abs(y_of(qol) - y0) < 0.05, "sneaking holds you on the ladder"
        stand_at_ladder(qol, me)
        up = climb_speed(qol, me, 1.5, 7.0)
    finally:
        me.sneak(False)
    assert up <= 2.6, f"sneaking climbs at vanilla speed, got {up:.2f}"
    assert not movement_complaints(qol, mark)


def test_vines_stay_vanilla(qol, me):
    s = qol.scene
    s.fill(X, GROUND, Z + 1, X, GROUND + TOP + 1, Z + 1, "stone")
    s.fill(X, GROUND, Z, X, GROUND + TOP - 1, Z, "vine[south=true]")
    stand_at_ladder(qol, me)
    up = climb_speed(qol, me, 1.5, 9.0)
    assert up <= 2.6, f"only ladders are faster, vines climbed at {up:.2f}"


# ---------------------------------------------------------------------------------------------- 9. mouse tweaks

C = (X + 2, GROUND, Z - 2)


def put(qol, pos, slot, item, n=1):
    qol.con.run(f"item replace block {pos[0]} {pos[1]} {pos[2]} container.{slot} with {item} {n}")


def kinds(slots: dict) -> Counter:
    c = Counter()
    for it in slots.values():
        c[it["type"]] += it["amount"]
    return c


def chest(qol):
    return qol.con.container(*C)["slots"]


def inv(qol):
    return qol.con.inv(ME)["slots"]


def open_chest(qol, p):
    qol.scene.set(*C, "chest")
    p.aim(X, GROUND, Z - 2, at=C)
    p.open_screen(p.use)


def wheel(p, xy, notches, gap=60):
    """Mouse over xy, then `notches` wheel steps (positive = down, towards you)."""
    p.page.mouse.move(*xy)
    p.page.wait_for_timeout(120)
    for _ in range(abs(notches)):
        p.page.mouse.wheel(0, 100 if notches > 0 else -100)
        p.page.wait_for_timeout(gap)
    p.page.wait_for_timeout(500)


def test_scroll_moves_one_item_at_a_time_both_ways(qol, me):
    qol.scene.set(*C, "chest")
    put(qol, C, 0, "dirt", 10)
    qol.con.run(f"item replace entity {ME} inventory.0 with minecraft:dirt 5")
    led = qol.ledger(AREA)
    t0 = led.totals()
    open_chest(qol, me)
    wheel(me, me.container_slot_xy(3, 0), 3)                    # chest dirt: 3 down onto the player's dirt
    assert kinds(chest(qol))["dirt"] == 7 and inv(qol)["9"]["amount"] == 8, (chest(qol), inv(qol))
    wheel(me, me.container_slot_xy(3, 27), -2)                  # over the player's dirt: 2 back up from the chest
    assert kinds(chest(qol))["dirt"] == 5 and inv(qol)["9"]["amount"] == 10, (chest(qol), inv(qol))
    wheel(me, me.container_slot_xy(3, 27), 4)                   # the player's dirt: 4 into the chest's stack
    assert kinds(chest(qol))["dirt"] == 9 and inv(qol)["9"]["amount"] == 6
    led.assert_conserved(t0)
    me.close_screen()


def test_scroll_spam_never_loses_or_dupes(qol, me):
    qol.scene.set(*C, "chest")
    put(qol, C, 0, "cobblestone", 12)
    for i in range(1, 27):                                     # the chest is otherwise full: only the player's side
        put(qol, C, i, "stone", 64)
    qol.con.run(f"item replace entity {ME} inventory.0 with minecraft:cobblestone 60")
    led = qol.ledger(AREA)
    t0 = led.totals()
    open_chest(qol, me)
    wheel(me, me.container_slot_xy(3, 0), 40, gap=5)            # 40 notches over 12 items: 4 fill the 64, 8 a free slot
    wheel(me, me.container_slot_xy(3, 27), -40, gap=5)          # and back up, one at a time, as far as there's room
    wheel(me, me.container_slot_xy(3, 0), 25, gap=0)
    me.page.wait_for_timeout(1000)
    led.assert_conserved(t0)
    c = kinds(chest(qol))
    assert c["stone"] == 26 * 64 and c["cobblestone"] + kinds(inv(qol))["cobblestone"] == 72, (c, inv(qol))
    me.close_screen()
    led.assert_conserved(t0)


def test_shift_drag_quick_moves_every_slot_passed(qol, me):
    qol.scene.set(*C, "chest")
    for i, item in enumerate(["oak_log", "sand", "gravel", "clay_ball"]):
        qol.con.run(f"item replace entity {ME} inventory.{i} with minecraft:{item} {i + 3}")
    led = qol.ledger(AREA)
    t0 = led.totals()
    open_chest(qol, me)
    pts = [me.container_slot_xy(3, 27 + i) for i in range(4)]
    me.page.mouse.move(*pts[0])
    me.page.keyboard.down("Shift")
    me.page.mouse.down()
    for a, b in zip(pts, pts[1:3]):                             # across the first three, not the fourth
        for k in range(1, 7):
            me.page.mouse.move(a[0] + (b[0] - a[0]) * k / 6, a[1] + (b[1] - a[1]) * k / 6)
            me.page.wait_for_timeout(25)
    me.page.mouse.up()
    me.page.keyboard.up("Shift")
    me.page.wait_for_timeout(600)
    assert kinds(chest(qol)) == Counter({"oak_log": 3, "sand": 4, "gravel": 5}), chest(qol)
    assert kinds(inv(qol)) == Counter({"clay_ball": 6}), inv(qol)
    led.assert_conserved(t0)
    me.close_screen()


def test_own_inventory_scrolls_between_main_and_hotbar(qol, me):
    qol.con.run(f"item replace entity {ME} inventory.0 with minecraft:torch 10")
    qol.con.run(f"item replace entity {ME} hotbar.4 with minecraft:torch 1")
    me.grab()
    me.open_screen(lambda: me.key("e"), name="InventoryScreen")
    led = qol.ledger(AREA)
    t0 = led.totals()
    wheel(me, me.player_inv_slot_xy(9), 3)
    s = inv(qol)
    assert s["9"]["amount"] == 7 and s["4"]["amount"] == 4, s
    led.assert_conserved(t0)
    me.close_screen()


def test_no_scrolling_a_result_out_of_a_crafting_grid(qol, me):
    """A result slot takes no item back: scrolling over it must never craft."""
    t = (X + 2, GROUND, Z - 2)
    qol.scene.set(*t, "crafting_table")
    qol.con.run(f"item replace entity {ME} inventory.0 with minecraft:oak_log 2")
    me.aim(X, GROUND, Z - 2, at=t)
    me.open_screen(me.use, name="CraftingScreen")
    led = qol.ledger(AREA)
    t0 = led.totals()
    _, _, w, h = me.gui()
    left, top = (w - 176) // 2, (h - 166) // 2
    me.click(me.gui_xy(left + 8 + 9, top + 84 + 9))             # the logs
    me.click(me.gui_xy(left + 30 + 9, top + 17 + 9), button="right")   # one log in the grid: 4 planks shown
    me.click(me.gui_xy(left + 8 + 9, top + 84 + 9))
    wheel(me, me.gui_xy(left + 124 + 9, top + 35 + 9), 5)
    assert kinds(inv(qol)) == Counter({"oak_log": 1}), inv(qol)
    assert qol.con.test("state", "grid", ME)["result"] == "oak_planks:4"
    led.assert_conserved(t0)
    me.close_screen()


def test_mouse_tweaks_off_by_config(qol, me):
    qol.scene.set(*C, "chest")
    put(qol, C, 0, "dirt", 10)
    with qol.override({"qol4-client.mouse-tweaks.enabled": False}):
        me.page.wait_for_timeout(800)
        open_chest(qol, me)
        wheel(me, me.container_slot_xy(3, 0), 3)
        assert kinds(chest(qol))["dirt"] == 10 and not inv(qol)
        me.close_screen()


# ---------------------------------------------------------------------------------------------- 11. pickup feed

def feed(p):
    import json
    raw = p.g.js("() => window.__smpHud || null")
    return (json.loads(raw) if raw else {}).get("pickupFeed", [])


def hud_cmd(p, cmd):
    p.g.js("(c) => { window.__smpHudCmd = c; }", cmd)
    p.page.wait_for_timeout(400)


def drop_at_feet(qol, item, n):
    qol.con.run(f'execute at {ME} run summon item ~ ~0.5 ~ {{Item:{{id:"minecraft:{item}",count:{n}}},PickupDelay:0}}')


def wait_feed(p, pred, what, timeout=5.0):
    deadline = time.time() + timeout
    got = None
    while time.time() < deadline:
        got = feed(p)
        if pred(got):
            return got
        p.page.wait_for_timeout(100)
    raise AssertionError(f"{what}: feed {got}")


def test_pickup_feed_shows_merges_and_fades(qol, me):
    from qol.test_inv_buttons import quiet_toasts
    quiet_toasts(qol, me.page, me.name)                           # no tutorial toast in the picture
    me.page.wait_for_timeout(4000)                                # nothing left from an earlier pickup
    drop_at_feet(qol, "cobblestone", 12)
    wait_feed(me, lambda f: f == ["+12 Cobblestone"], "the first pickup")
    import shutil
    from pathlib import Path
    shots = Path("/tmp/claude-1000/s/962768514991/scratchpad/qol4-shots")
    shots.mkdir(parents=True, exist_ok=True)
    drop_at_feet(qol, "cobblestone", 5)
    drop_at_feet(qol, "oak_log", 3)
    wait_feed(me, lambda f: f == ["+17 Cobblestone", "+3 Oak Log"], "the merge and a second line")
    shutil.copy(me.screenshot("qol4-pickup-feed"), shots / "pickup-feed.png")
    assert kinds(inv(qol)) == Counter({"cobblestone": 17, "oak_log": 3})
    wait_feed(me, lambda f: f == [], "the lines fade after 3 s", timeout=6)


def test_pickup_feed_ignores_give_and_can_be_turned_off(qol, me):
    me.page.wait_for_timeout(4000)
    qol.con.run(f"give {ME} minecraft:diamond 4")                 # not a pickup from the ground
    me.page.wait_for_timeout(1200)
    assert feed(me) == [], feed(me)
    hud_cmd(me, "pickups off")
    try:
        drop_at_feet(qol, "dirt", 2)
        me.page.wait_for_timeout(1500)
        assert kinds(inv(qol))["dirt"] == 2 and feed(me) == [], feed(me)
    finally:
        hud_cmd(me, "pickups on")
