"""The Gunsmith's Bench and survival guns, used the wrong way (hard-test phase): everything a bored player does to a
menu and to a gun that the happy-path tests don't. Each test here was written failing first, against a bug that was
there, or pins a path that was checked and found sound (those say so)."""
import re
import time

from qol_fixtures import GROUND, PLAYERS

A, B = PLAYERS[0][1], PLAYERS[1][1]
X, Z = 1200, 400
H = 222                      # the bench: a 6-row chest screen


def slot_xy(p, slot):
    return p.screen_xy(8 + (slot % 9) * 18, 18 + (slot // 9) * 18, h=H)


def wait_for(cond, what, timeout=10):
    deadline = time.time() + timeout
    while not (v := cond()):
        assert time.time() < deadline, what
        time.sleep(0.2)
    return v


def made(qol, mark):
    return [l["item"] for l in qol.con.logs("SMPGUNSMITH", mark) if l["event"] == "made"]


def bag(qol, who):
    """{type or our tag: amount} of everything they carry."""
    out = {}
    for v in qol.con.inv(who)["slots"].values():
        comp = str(v.get("components", ""))
        m = re.search(r'smppolish:(gun-part|ammo|gun)"?[:=]\s*"?([a-z0-9_]+)', comp)
        key = f"{m.group(1)}:{m.group(2)}" if m else v["type"]
        out[key] = out.get(key, 0) + v["amount"]
    return out


def damage(item):
    m = re.search(r"minecraft:damage=(\d+)", item["components"])
    return int(m.group(1)) if m else 0


def fresh(qol, p, r=6):
    p.close_any_screen()
    qol.scene.clear_area(X, Z, r=r)
    qol.scene.clear_inv(A)
    qol.con.run(f"gamemode survival {A}")
    qol.con.run(f"kill @e[type=!player,x={X},y={GROUND},z={Z},distance=..30]")
    qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z + 0.5} 0 0")
    time.sleep(0.5)


def open_bench(qol, p):
    p.open_screen(lambda: qol.con.test("state", "gunsmith", A))


def test_repairing_a_gun_that_is_like_new_costs_nothing(qol):
    """The repair button shows for any gun in hand. On a gun without a scratch it took the barrel, the iron (and a
    tier-3 gun's diamond) and repaired nothing."""
    p = qol.player(A)
    fresh(qol, p)
    qol.con.test("state", "gun-give", f"{A} glock_17")
    qol.con.test("state", "gun-part", f"{A} barrel 1")
    qol.scene.give(A, "iron_ingot", 2)
    p.key("1")
    before = bag(qol, A)
    assert before == {"gun:glock_17": 1, "gun-part:barrel": 1, "iron_ingot": 2}, before
    mark = qol.con.mark
    open_bench(qol, p)
    p.screenshot("abuse-repair-new")
    p.click(slot_xy(p, 7))
    p.page.wait_for_timeout(1200)
    p.close_screen()
    assert not [l for l in qol.con.logs("SMPGUNSMITH", mark) if l["event"] == "repaired"], "nothing to repair"
    assert bag(qol, A) == before, "a repair of a gun like new takes nothing"


def test_a_double_click_and_stray_keys_make_no_extra_items(qol):
    """A double-click is two clicks (at most two items), not three (the client adds a third 'collect' click to every
    double-click). Q, Ctrl+Q, a hotbar number or F over an entry are not 'click to make': they make nothing."""
    p = qol.player(A)
    fresh(qol, p)
    qol.scene.give(A, "iron_ingot", 20)                # five barrels' worth
    mark = qol.con.mark
    open_bench(qol, p)
    p.click(slot_xy(p, 0), double=True)
    p.page.wait_for_timeout(1500)
    n = len(made(qol, mark))
    assert 1 <= n <= 2, f"a double-click made {n} barrels"
    mark = qol.con.mark
    p.page.mouse.move(*slot_xy(p, 0))
    p.page.wait_for_timeout(300)
    for k in ("q", "Control+q", "5", "f"):
        p.page.keyboard.press(k)
        p.page.wait_for_timeout(500)
    assert made(qol, mark) == [], f"keys over an entry made {made(qol, mark)}"
    p.close_any_screen()
    got = bag(qol, A)
    assert got == {"iron_ingot": 20 - 4 * n, "gun-part:barrel": n}, got


def test_a_full_inventory_drops_the_new_part_at_your_feet(qol):
    """Checked, sound: 36 full slots, the barrel has nowhere to go; it lies at the player's feet and is theirs again
    as soon as there is room. Nothing vanishes, nothing doubles."""
    p = qol.player(A)
    fresh(qol, p)
    for i in range(9):
        qol.con.run(f"item replace entity {A} hotbar.{i} with cobblestone 64")
    for i in range(27):
        qol.con.run(f"item replace entity {A} inventory.{i} with cobblestone 64")
    qol.con.run(f"item replace entity {A} inventory.26 with iron_ingot 5")      # 4 go, 1 keeps the slot taken
    mark = qol.con.mark
    open_bench(qol, p)
    p.click(slot_xy(p, 0))
    wait_for(lambda: made(qol, mark) == ["part:barrel"], "barrel")
    p.close_screen()
    assert bag(qol, A) == {"cobblestone": 35 * 64, "iron_ingot": 1}, bag(qol, A)
    qol.con.run(f"item replace entity {A} inventory.0 with air")
    wait_for(lambda: bag(qol, A).get("gun-part:barrel") == 1, "the barrel is picked up from the ground")
    time.sleep(1)
    assert bag(qol, A) == {"cobblestone": 34 * 64, "iron_ingot": 1, "gun-part:barrel": 1}, bag(qol, A)
