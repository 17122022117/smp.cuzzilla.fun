"""The Gunsmith's Bench (docs/GUNS-PLAN.md § survival): right-clicking a fletching table opens the menu, parts are made
from materials, a gun from parts, and nothing is made while something is missing. Real clicks in a real browser.
"""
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
    qol.scene.set(X, GROUND, Z + 2, "fletching_table")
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
    assert "netherite_scrap" in costs["part:mechanism"] and "mechanism" in costs["ai_awp"], costs["ai_awp"]
    assert "rpg7" not in costs                         # deathmatch only


def test_a_worn_gun_stops_until_the_bench_repairs_it(qol):
    p = qol.player(A)
    p.close_any_screen()
    qol.scene.clear_area(X, Z, r=6)                                     # loads the chunk (setblock needs it)
    qol.scene.clear_inv(A)
    qol.con.run(f"gamemode survival {A}")
    qol.scene.set(X, GROUND, Z + 2, "fletching_table")
    qol.con.test("state", "gun-give", f"{A} glock_17")
    qol.con.test("state", "gun-give", f"{A} ammo pistol 20")
    p.key("1")
    p.page.wait_for_timeout(1500)
    assert qol.con.test("state", "gun-wear", A)["max"] == 800        # tier 1 (config guns.durability)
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
