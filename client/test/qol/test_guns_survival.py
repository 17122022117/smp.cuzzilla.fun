"""Guns in survival, end to end (guns are live on the smp since 2026-12-15): ammo from a vanilla crafting grid, a pistol
kills a mob and the gunfire draws an idle monster, and the redstone Crafter can't eat gun items (they sit on vanilla
bases: ammo and parts are iron nuggets, grenades firework stars). The bench, wear + repair and grenades have their own
files (test_gunsmith.py, test_grenades.py)."""
import time

from qol_fixtures import GROUND, PLAYERS

A = PLAYERS[0][1]
X, Z = 760, 400
INV_H = 166                               # the player inventory screen


def wait_for(cond, what, timeout=10):
    deadline = time.time() + timeout
    while not (v := cond()):
        assert time.time() < deadline, what
        time.sleep(0.2)
    return v


def husks(qol, tag):
    m = qol.con.run(f"execute if entity @e[type=husk,tag={tag}]", expect=r"Test (?:passed\. Count: (\d+)|failed)")
    return int(m.group(1) or 0)


def test_pistol_rounds_come_from_a_crafting_grid(qol):
    p = qol.player(A)
    p.close_any_screen()
    qol.scene.clear_area(X, Z, r=4)
    qol.scene.clear_inv(A)
    qol.con.run(f"gamemode survival {A}")
    qol.con.run(f"item replace entity {A} hotbar.0 with copper_ingot")
    qol.con.run(f"item replace entity {A} hotbar.1 with gunpowder")
    qol.con.run(f"item replace entity {A} hotbar.2 with iron_nugget")
    p.open_screen(lambda: p.key("e"), name="InventoryScreen")
    hot = lambda i: p.screen_xy(8 + i * 18, 142, h=INV_H)            # noqa: E731
    grid = [p.screen_xy(98, 18, h=INV_H), p.screen_xy(116, 18, h=INV_H), p.screen_xy(98, 36, h=INV_H)]
    for i in range(3):
        p.move(hot(i), grid[i])
        p.page.wait_for_timeout(300)
    p.page.wait_for_timeout(500)
    p.click(p.screen_xy(154, 28, h=INV_H))                            # the result onto the cursor
    p.page.wait_for_timeout(400)
    p.click(hot(5))                                                   # and down into the hotbar
    p.page.wait_for_timeout(400)
    p.close_screen()
    slots = qol.con.inv(A)["slots"]
    rounds = [v for v in slots.values() if "ammo" in v["components"]]
    assert rounds and rounds[0]["amount"] == 6, slots                # config guns.ammo.pistol.yield


def test_a_pistol_kills_a_mob_and_the_gunfire_draws_another(qol):
    p = qol.player(A)
    p.close_any_screen()
    qol.scene.clear_area(X, Z, r=20)
    qol.scene.clear_inv(A)
    qol.con.run(f"gamemode survival {A}")
    qol.con.run("kill @e[type=husk]")
    qol.con.run(f"effect give {A} minecraft:resistance 60 4")      # the drawn husk really comes for you
    qol.con.run(f"effect give {A} minecraft:instant_health 1 3")
    qol.con.test("state", "gun-give", f"{A} glock_17")
    qol.con.test("state", "gun-give", f"{A} ammo pistol 34")
    p.key("1")
    p.page.wait_for_timeout(1500)
    qol.con.run(f"summon husk {X + 6.5} {GROUND} {Z + 0.5} {{NoAI:1b,PersistenceRequired:1b,Tags:[\"target\"]}}")
    qol.con.run(f"summon husk {X - 14.5} {GROUND} {Z + 0.5} {{PersistenceRequired:1b,Tags:[\"idle\"]}}")
    for slot in ("armor.head", "armor.chest", "armor.legs", "armor.feet"):   # a summoned husk can spawn armoured
        qol.con.run(f"item replace entity @e[type=husk,tag=target] {slot} with air")
    mark = qol.con.mark
    for _ in range(16):                                               # aimed single shots, like a player
        if husks(qol, "target") == 0:
            break
        p.aim(X, GROUND, Z, at=(X + 6, GROUND, Z), stand_y=GROUND, dy=1.1)   # block coords: aim() centres them
        p.attack_hold(40)
        p.page.wait_for_timeout(450)
    shots = [(l["event"], l.get("why") or l.get("victim") or "") for l in qol.con.logs("SMPGUN", mark)
             if l.get("player") == A and l["event"] in ("hit", "miss", "refused")]
    assert husks(qol, "target") == 0, ("a husk dies to the pistol (5.5 a shot, 20 health)", shots)
    noise = [l for l in qol.con.logs("SMPGUN", mark) if l["event"] == "noise"]
    assert noise and noise[0]["drawn"] >= 1, "gunfire draws the idle husk 15 blocks away (guns.noise-range 24)"
    qol.con.run("kill @e[type=husk]")


def test_the_crafter_never_eats_gun_items(qol):
    qol.scene.clear_area(X, Z + 8, r=4)
    cx, cy, cz = X, GROUND, Z + 8
    mark = qol.con.mark

    def run_crafter(item):
        qol.con.run(f"setblock {cx} {cy} {cz} crafter[orientation=up_north]")
        for i in range(9):
            qol.con.run(f"item replace block {cx} {cy} {cz} container.{i} with {item}")
        qol.con.run(f"kill @e[type=item,x={cx},y={cy},z={cz},distance=..4]")
        qol.con.run(f"setblock {cx + 1} {cy} {cz} redstone_block")      # a pulse: the crafter crafts once
        time.sleep(1.5)
        qol.con.run(f"setblock {cx + 1} {cy} {cz} air")
        m = qol.con.run(f"execute if entity @e[type=item,x={cx},y={cy + 1},z={cz},distance=..3]",
                        expect=r"Test (?:passed\. Count: (\d+)|failed)")
        return int(m.group(1) or 0)

    assert run_crafter("iron_nugget") >= 1, "control: plain nuggets still make an ingot"
    ammo = 'iron_nugget[custom_data={PublicBukkitValues:{"smppolish:ammo":"pistol"}}]'
    assert run_crafter(ammo) == 0, "nine rounds of ammo don't become an iron ingot"
    blocked = [l for l in qol.con.logs("SMPSPECIAL", mark) if l["event"] == "crafter-blocked"]
    assert blocked, "the guard logged it"
    qol.con.run(f"setblock {cx} {cy} {cz} air")
