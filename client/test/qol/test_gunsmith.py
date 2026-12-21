"""The Gunsmith's Bench (docs/GUNS-PLAN.md § survival): its own block (crafted from the recipe book, placed, right-clicked,
broken and taken along; nothing but a player's pickaxe moves it), the menu makes parts from materials and a gun from
parts, nothing is made while something is missing. Before the season starts a fletching table is still the old bench
(with a hint about the new one); once it has started, fletching tables are vanilla. Real clicks in a real browser.
"""
import json
import re
import time

from qol_fixtures import GROUND, PLAYERS

A = PLAYERS[0][1]
X, Z = 640, 400
H = 222                      # a 6-row chest screen


def slot_xy(p, slot):
    return p.screen_xy(8 + (slot % 9) * 18, 18 + (slot // 9) * 18, h=H)


def made(qol, mark):
    return [l["item"] for l in qol.con.logs("SMPGUNSMITH", mark) if l["event"] == "made"]


def wait_for(cond, what, timeout=8):
    deadline = time.time() + timeout
    while not (v := cond()):
        assert time.time() < deadline, what
        time.sleep(0.2)
    return v


def test_bench_makes_parts_then_a_gun(qol):
    p = qol.player(A)
    p.close_any_screen()
    qol.scene.clear_area(X, Z, r=6)
    qol.scene.clear_inv(A)
    qol.con.run(f"gamemode survival {A}")
    qol.con.test("state", "gun-bench-at", f"{X} {GROUND} {Z + 2}")   # the Gunsmith's Bench block
    qol.scene.give(A, "iron_ingot", 7)               # barrel 4 + receiver 3
    qol.scene.give(A, "gold_ingot", 1)
    qol.scene.give(A, "redstone", 2)
    qol.con.test("state", "gun-give", f"{A} ammo pistol 10")   # an iron nugget too, but never a material
    p.aim(X, GROUND, Z, at=(X, GROUND, Z + 2), stand_y=GROUND, dy=0.5)
    mark = qol.con.mark
    p.open_screen(p.use)
    assert any(l["event"] == "open" for l in qol.con.logs("SMPGUNSMITH", mark))
    p.screenshot("gunsmith-menu")

    p.click(slot_xy(p, 9))                            # glock first: parts are missing, nothing happens
    p.page.wait_for_timeout(600)
    assert made(qol, mark) == []
    p.click(slot_xy(p, 0))                            # barrel
    wait_for(lambda: made(qol, mark) == ["part:barrel"], f"barrel: {made(qol, mark)}")
    p.click(slot_xy(p, 1))                            # receiver
    wait_for(lambda: made(qol, mark)[-1:] == ["part:receiver"], f"receiver: {made(qol, mark)}")
    p.click(slot_xy(p, 9))                            # now the glock
    wait_for(lambda: made(qol, mark)[-1:] == ["gun:glock_17"], f"glock: {made(qol, mark)}")
    p.screenshot("gunsmith-made")
    p.close_screen()

    slots = qol.con.inv(A)["slots"].values()
    types = sorted(v["type"] for v in slots)
    assert types == ["carrot_on_a_stick", "iron_nugget"], types    # the gun + the untouched ammo, materials all used
    gun = next(v for v in slots if v["type"] == "carrot_on_a_stick")
    assert "glock_17" in gun["components"], gun
    ammo = next(v for v in slots if v["type"] == "iron_nugget")
    assert ammo["amount"] == 10 and "ammo/pistol" in ammo["components"], ammo


def test_the_server_reads_the_shipped_recipes(qol):
    """The live recipe table (merged config) is the one GunsmithRulesTest pins: tier parts + class extras."""
    costs = qol.con.test("state", "gunsmith", "nobody")["costs"]
    assert costs["glock_17"] == {"barrel": 1, "receiver": 1}, costs["glock_17"]
    assert costs["part:mechanism"].get("netherite_ingot") == 1 and "mechanism" in costs["ai_awp"], costs["ai_awp"]
    assert "rpg7" not in costs                         # deathmatch only


def test_a_worn_gun_stops_until_the_bench_repairs_it(qol):
    p = qol.player(A)
    p.close_any_screen()
    qol.scene.clear_area(X, Z, r=6)                                     # loads the chunk (setblock needs it)
    qol.scene.clear_inv(A)
    qol.con.run(f"gamemode survival {A}")
    qol.con.test("state", "gun-bench-at", f"{X} {GROUND} {Z + 2}")   # the Gunsmith's Bench block
    qol.con.test("state", "gun-give", f"{A} glock_17")
    qol.con.test("state", "gun-give", f"{A} ammo pistol 20")
    p.key("1")
    p.page.wait_for_timeout(1500)
    assert qol.con.test("state", "gun-wear", A)["max"] == 800        # tier 1 (config guns.durability)
    # repair scales with tier (owner 2026-12-21): the menu below charges the glock the tier-1 price
    rc = {g: qol.con.test("state", "gun-repair-cost", g)["cost"] for g in ("glock_17", "kar98", "ai_awp")}
    assert rc["glock_17"] == {"barrel": 1, "iron_ingot": 2}, rc
    assert rc["kar98"] == {"barrel": 1, "iron_ingot": 2, "quartz": 2}, rc   # the Kar98 is tier 2 now
    assert rc["ai_awp"] == {"barrel": 1, "iron_ingot": 2, "diamond": 1}, rc
    p.aim(X, GROUND, Z, at=(X, GROUND + 40, Z - 40), stand_y=GROUND, dy=0.5)
    mark = qol.con.mark
    for _ in range(3):
        p.attack_hold(40)
        p.page.wait_for_timeout(400)
    logs = qol.con.logs("SMPGUN", mark)
    assert [l["event"] for l in logs if l["event"] in ("miss", "hit")] == ["miss"], logs     # the last shot it had
    assert any(l["event"] == "worn" for l in logs), logs                # then it's dead (client: a dry click; server: refused)
    qol.scene.give(A, "iron_ingot", 6)                                  # barrel (4) + repair (2)
    p.aim(X, GROUND, Z, at=(X, GROUND, Z + 2), stand_y=GROUND, dy=0.5)
    mark = qol.con.mark
    p.open_screen(p.use)
    p.click(slot_xy(p, 0))                                              # a barrel first
    wait_for(lambda: made(qol, mark) == ["part:barrel"], "barrel")
    p.screenshot("gunsmith-repair")
    p.click(slot_xy(p, 7))                                              # repair the gun in hand
    wait_for(lambda: any(l["event"] == "repaired" for l in qol.con.logs("SMPGUNSMITH", mark)), "repaired")
    p.close_screen()
    gun = next(v for v in qol.con.inv(A)["slots"].values() if v["type"] == "carrot_on_a_stick")
    m = re.search(r"minecraft:damage=(\d+)", gun["components"])
    assert m is None or m.group(1) == "0", gun                          # back to new


BENCH_RECIPE = ["iron_ingot", "redstone", "iron_ingot", "iron_ingot", "crafting_table", "iron_ingot",
                "oak_log", "spruce_log", "birch_log"]                  # any logs


def bench_state(qol, x, y, z):
    return qol.con.test("state", "gun-bench", f"{x} {y} {z}")


def test_the_bench_is_crafted_placed_used_and_broken(qol):
    """Recipe book recipe: iron / redstone / iron, iron / crafting table / iron, three logs. Then place it, right-click
    it (the menu), and break it with a pickaxe: it comes back as the bench, not as deepslate."""
    p = qol.player(A)
    p.close_any_screen()
    qol.scene.clear_area(X, Z, r=6)
    qol.scene.clear_inv(A)
    qol.con.run(f"gamemode survival {A}")
    qol.scene.set(X - 2, GROUND, Z, "crafting_table")
    for cell, item in enumerate(BENCH_RECIPE):
        qol.con.run(f"item replace entity {A} inventory.{cell} with {item}")
    p.aim(X, GROUND, Z, at=(X - 2, GROUND, Z), stand_y=GROUND, dy=0.6)
    p.open_screen(p.use, name="CraftingScreen")

    def cursor():
        return (qol.con.inv(A).get("cursor") or {}).get("type")
    for cell in range(9):                                              # each pick and put checked (slow frames)
        r, c = divmod(cell, 3)
        p.click_until(p.screen_xy(8 + cell * 18, 84), lambda: cursor() == BENCH_RECIPE[cell])
        p.click_until(p.screen_xy(30 + c * 18, 17 + r * 18), lambda: cursor() is None)
    p.click_until(p.screen_xy(124, 35), lambda: cursor() == "polished_deepslate")    # the result
    p.click_until(p.screen_xy(8 + 5 * 18, 142), lambda: cursor() is None)           # -> hotbar 5
    p.close_screen()
    slots = qol.con.inv(A)["slots"]
    bench = [v for v in slots.values() if v["type"] == "polished_deepslate" and "gun-bench" in str(v.get("components", ""))]
    assert bench and bench[0]["amount"] == 1, slots
    assert bench_state(qol, X, GROUND, Z + 2)["recipe"], "the recipe is registered"
    # place it on the ground two blocks ahead
    p.key("6")
    p.page.wait_for_timeout(300)
    mark = qol.con.mark
    p.aim(X, GROUND, Z, at=(X, GROUND - 1, Z + 2), stand_y=GROUND, dy=1.0)
    p.use()
    wait_for(lambda: any(l["event"] == "bench-placed" for l in qol.con.logs("SMPGUNSMITH", mark)), "placed")
    st = bench_state(qol, X, GROUND, Z + 2)
    assert st["bench"] and st["look"], st
    assert st["sky"] >= 14, ("lit like the open sky around it, not black inside its block", st)
    assert st["name"] == "Gunsmith's Bench", st                        # the look-at panel's name for it
    p.key("1")
    p.aim(X + 2, GROUND, Z, at=(X, GROUND, Z + 2), stand_y=GROUND, dy=0.3)   # a corner view: top and two sides
    p.page.wait_for_timeout(800)

    def lookat():
        raw = p.g.js("() => window.__smpHud || null")
        return (json.loads(raw) if raw else {}).get("lookat", {})
    wait_for(lambda: lookat().get("title") == "Gunsmith's Bench", "the look-at panel names the bench")
    p.screenshot("survival-bench")
    # right-click it: the menu
    p.aim(X, GROUND, Z, at=(X, GROUND, Z + 2), stand_y=GROUND, dy=0.5)
    p.open_screen(p.use)
    assert any(l["event"] == "open" for l in qol.con.logs("SMPGUNSMITH", mark))
    p.close_screen()
    # break it: the bench comes back
    qol.con.run(f"item replace entity {A} hotbar.0 with iron_pickaxe")
    p.key("1")
    p.aim(X, GROUND, Z, at=(X, GROUND, Z + 2), stand_y=GROUND, dy=0.5)
    p.mine_until_gone((X, GROUND, Z + 2), timeout=12)
    qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z + 2.5}")              # onto the drop
    wait_for(lambda: [v for v in qol.con.inv(A)["slots"].values() if "gun-bench" in str(v.get("components", ""))],
             "the bench back", timeout=8)
    st = bench_state(qol, X, GROUND, Z + 2)
    assert not st["bench"] and not st["look"] and not st["recorded"], st
    assert not [v for v in qol.con.inv(A)["slots"].values() if v["type"] == "polished_deepslate" and "gun-bench" not in v["components"]]


def test_explosions_and_pistons_leave_the_bench_alone(qol):
    qol.player(A).close_any_screen()
    qol.con.run(f"gamemode creative {A}")                              # out of harm's way
    qol.scene.clear_area(X, Z, r=6)
    qol.con.test("state", "gun-bench-at", f"{X} {GROUND} {Z + 2}")
    qol.scene.set(X + 2, GROUND, Z + 2, "polished_deepslate")          # control: a plain block on the other side
    qol.con.run(f"summon tnt {X + 1.5} {GROUND} {Z + 2.5} {{fuse:1}}")
    time.sleep(2)
    assert bench_state(qol, X, GROUND, Z + 2)["bench"], "TNT next to it"
    assert bench_state(qol, X + 2, GROUND, Z + 2)["block"] != "polished_deepslate", "the control block went"
    qol.con.run(f"setblock {X - 1} {GROUND} {Z + 2} piston[facing=east]")
    qol.con.run(f"setblock {X - 2} {GROUND} {Z + 2} redstone_block")
    time.sleep(1)
    st = bench_state(qol, X, GROUND, Z + 2)
    assert st["bench"] and st["look"], ("a piston can't push it", st)
    qol.scene.clear_area(X, Z, r=6)


def test_a_fletching_table_is_the_old_bench_only_before_the_season(qol):
    p = qol.player(A)
    p.close_any_screen()
    qol.scene.clear_area(X, Z, r=6)
    qol.scene.clear_inv(A)
    qol.con.run(f"gamemode survival {A}")
    qol.scene.set(X, GROUND, Z + 2, "fletching_table")
    p.aim(X, GROUND, Z, at=(X, GROUND, Z + 2), stand_y=GROUND, dy=0.5)
    mark = qol.con.mark
    p.use()                                                             # the season is running in the test world
    time.sleep(1.5)
    assert not any(l["event"] == "open" for l in qol.con.logs("SMPGUNSMITH", mark)), "vanilla again"
    with qol.override({"season.start": "2099-01-01T00:00:00+00:00"}):  # the test phase, before the season
        qol.con.test("hints", A)
        mark = qol.con.mark
        p.open_screen(p.use)
        assert any(l["event"] == "open" for l in qol.con.logs("SMPGUNSMITH", mark)), "the old bench still works"
        p.close_screen()
        wait_for(lambda: [m for m in qol.con.logs("SMPMSG", mark) if m["to"] == A and m["key"] == "hint-gun-bench-moved"],
                 "the hint about the new bench")
    qol.scene.clear_area(X, Z, r=6)
