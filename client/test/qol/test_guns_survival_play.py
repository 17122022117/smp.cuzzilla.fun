"""Guns in survival, played like a player would (docs/GUNS-SURVIVAL-REVIEW.md): every survival gun has a recipe that
resolves to real materials, a tier-3 gun is built from raw materials through every part at the bench with exactly its
cost taken, ammo recipes sit in the recipe book, a gun survives a death through the grave with everything on it, and
the carrot-on-a-stick base never leaks vanilla behaviour (pigs following, riding a pig wearing the gun out or turning
it into a fishing rod)."""
import json
import re
import time

from qol_fixtures import GROUND, PLAYERS

A = PLAYERS[0][1]
X, Z = 880, 400
H = 222                      # the bench: a 6-row chest screen


def slot_xy(p, slot):
    return p.screen_xy(8 + (slot % 9) * 18, 18 + (slot // 9) * 18, h=H)


def wait_for(cond, what, timeout=10):
    deadline = time.time() + timeout
    while not (v := cond()):
        assert time.time() < deadline, what
        time.sleep(0.2)
    return v


def guns_in(qol, who):
    return [v for v in qol.con.inv(who)["slots"].values() if v["type"] == "carrot_on_a_stick"]


def damage(item):
    m = re.search(r"minecraft:damage=(\d+)", item["components"])
    return int(m.group(1)) if m else 0


def fresh(qol, p, r=8):
    p.close_any_screen()
    qol.scene.clear_area(X, Z, r=r)
    qol.scene.clear_inv(A)
    qol.con.run(f"gamemode survival {A}")
    qol.con.run(f"kill @e[type=!player,x={X},y={GROUND},z={Z},distance=..30]")
    qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z + 0.5} 0 0")


def test_every_survival_gun_has_a_recipe_of_real_things(qol):
    p = qol.player(A)
    fresh(qol, p)
    costs = qol.con.test("state", "gunsmith", A)["costs"]
    p.close_any_screen()
    parts = {k[5:] for k in costs if k.startswith("part:")}
    guns = {k: v for k, v in costs.items() if not k.startswith("part:")}
    # every gun of tier t1..t3 in the shipped list (rpg7 + m320 are deathmatch-only)
    assert len(guns) == 36, sorted(guns)
    assert "rpg7" not in guns and "m320" not in guns
    for gun, cost in guns.items():
        for key in cost:
            assert key in parts or key.startswith("#") or re.fullmatch(r"[a-z_]+", key), (gun, key)
    with open("/tmp/claude-1000/s/962768514991/scratchpad/survival-costs.json", "w") as f:
        json.dump(costs, f, indent=1)


def test_a_tier3_gun_from_raw_materials_through_every_part(qol):
    """Vector (t3 smg) = barrel + receiver + mechanism (needs precision parts) + stock. Exactly its cost is taken."""
    p = qol.player(A)
    fresh(qol, p)
    qol.con.test("state", "gun-bench-at", f"{X} {GROUND} {Z + 2}")   # the Gunsmith's Bench block
    raw = {"iron_ingot": 7, "gold_ingot": 1, "redstone": 4, "blaze_rod": 1, "quartz": 4, "netherite_ingot": 1,
           "diamond": 2, "oak_planks": 4, "leather": 1}
    for item, n in raw.items():
        qol.scene.give(A, item, n)
    qol.scene.give(A, "cobblestone", 5)                                 # a bystander: never taken
    p.aim(X, GROUND, Z, at=(X, GROUND, Z + 2), stand_y=GROUND, dy=0.5)
    mark = qol.con.mark
    p.open_screen(p.use)
    made = lambda: [l["item"] for l in qol.con.logs("SMPGUNSMITH", mark) if l["event"] == "made"]   # noqa: E731
    for slot, part in ((0, "barrel"), (1, "receiver"), (2, "stock"), (3, "precision"), (4, "mechanism")):
        p.click(slot_xy(p, slot))
        wait_for(lambda: f"part:{part}" in made(), part)
    p.click(slot_xy(p, 36))                                             # tier 3 starts on row 4: the Vector first
    wait_for(lambda: "gun:vector45" in made(), "vector")
    p.screenshot("survival-bench-t3")
    p.close_screen()
    slots = qol.con.inv(A)["slots"].values()
    left = {v["type"]: v["amount"] for v in slots if v["type"] != "carrot_on_a_stick"}
    assert left == {"cobblestone": 5}, ("everything else was eaten, nothing more", left)
    assert [g for g in guns_in(qol, A) if "vector45" in g["components"]], "the Vector is in the inventory"


def test_ammo_recipes_are_in_the_recipe_book(qol):
    p = qol.player(A)
    fresh(qol, p)
    known = qol.con.test("state", "gun-recipes", A)
    assert known == {"pistol": True, "rifle": True, "shell": True, "sniper": True}, known


def test_pigs_dont_follow_a_gun(qol):
    """Carrot on a stick tempts pigs: a gun sits on that base, so a held gun must not (a carrot still does)."""
    p = qol.player(A)
    fresh(qol, p, r=12)
    qol.scene.fill(X - 9, GROUND, Z - 9, X + 9, GROUND + 2, Z - 9, "glass")   # a pen in front of the player
    qol.scene.fill(X - 9, GROUND, Z + 9, X + 9, GROUND + 2, Z + 9, "glass")
    qol.scene.fill(X - 9, GROUND, Z - 9, X - 9, GROUND + 2, Z + 9, "glass")
    qol.scene.fill(X + 9, GROUND, Z - 9, X + 9, GROUND + 2, Z + 9, "glass")

    def pig_distance(held_cmd):
        qol.con.run(f"kill @e[type=pig,x={X},y={GROUND},z={Z},distance=..20]")
        qol.scene.clear_inv(A)
        held_cmd()
        p.key("1")
        qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z - 3.5} 0 0")   # pigs notice a lure within 10 blocks
        qol.con.run(f"summon pig {X + 0.5} {GROUND} {Z + 4.5} {{Tags:[\"lure\"],PersistenceRequired:1b}}")
        time.sleep(7)
        pig = qol.con.run(f"data get entity @e[type=pig,tag=lure,limit=1] Pos", expect=r"\[([-\d.]+)d, [-\d.]+d, ([-\d.]+)d\]")
        return ((float(pig.group(1)) - (X + 0.5)) ** 2 + (float(pig.group(2)) - (Z - 3.5)) ** 2) ** 0.5

    near = pig_distance(lambda: qol.con.run(f"item replace entity {A} hotbar.0 with carrot"))
    assert near < 4, f"control: a carrot brings the pig over ({near:.1f} blocks)"
    mark = qol.con.mark
    far = pig_distance(lambda: qol.con.test("state", "gun-give", f"{A} glock_17"))
    blocked = [l for l in qol.con.logs("SMPGUN", mark) if l["event"] == "tempt-blocked"]
    assert blocked, ("the guard turned the pig away", far)
    assert far > 5, f"the pig ignores a gun ({far:.1f} blocks)"
    qol.con.run(f"kill @e[type=pig,x={X},y={GROUND},z={Z},distance=..20]")
    qol.scene.clear_area(X, Z, r=12)


def test_riding_a_pig_never_wears_or_breaks_a_gun(qol):
    """Vanilla: a carrot on a stick used on a saddled pig boosts it for 7 durability and becomes a fishing rod when it
    breaks. A gun one shot from worn is used while riding: it stays a gun, with its wear unchanged."""
    p = qol.player(A)
    fresh(qol, p)
    qol.con.test("state", "gun-give", f"{A} glock_17")
    p.key("1")
    p.page.wait_for_timeout(800)
    qol.con.test("state", "gun-wear", A)                               # damage = max - 2
    before = damage(guns_in(qol, A)[0])
    qol.con.run(f"summon pig {X + 0.5} {GROUND} {Z + 0.5} "
                "{Tags:[\"mount\"],PersistenceRequired:1b,equipment:{saddle:{id:\"minecraft:saddle\",count:1}}}")
    qol.con.run(f"ride {A} mount @e[type=pig,tag=mount,limit=1]")
    p.page.wait_for_timeout(800)
    for _ in range(3):
        p.use()
        p.page.wait_for_timeout(500)
    qol.con.run(f"ride {A} dismount")
    guns = guns_in(qol, A)
    rods = [v for v in qol.con.inv(A)["slots"].values() if v["type"] == "fishing_rod"]
    assert guns and not rods, ("the gun is still a gun", qol.con.inv(A)["slots"])
    assert damage(guns[0]) == before, (before, guns[0]["components"])
    qol.con.run("kill @e[type=pig,tag=mount]")


def test_a_gun_comes_back_from_the_grave_with_everything_on_it(qol):
    p = qol.player(A)
    fresh(qol, p)
    qol.con.run("gamerule immediate_respawn true")
    qol.con.test("reset", "graves")
    try:
        qol.con.test("state", "gun-give", f"{A} m4a1")
        p.key("1")
        p.page.wait_for_timeout(800)
        assert qol.con.test("state", "gun-attach", f"{A} scope=scope_acog_ta31;muzzle=muzzle_silencer_ursus")["ok"]
        qol.con.test("state", "gun-mag", f"{A} 13")
        qol.con.test("state", "gun-wear", A)
        before = guns_in(qol, A)[0]["components"]
        spot = (X + 3, GROUND, Z + 3)
        mark = qol.con.mark
        qol.con.run(f"tp {A} {spot[0] + 0.5} {spot[1]} {spot[2] + 0.5} 0 0")
        time.sleep(0.4)
        qol.con.run(f"kill {A}")
        wait_for(lambda: [g for g in qol.con.logs("SMPGRAVE", mark) if g.get("event") == "created"], "a grave")
        time.sleep(1)
        assert not guns_in(qol, A), "the gun went into the grave, not along"
        qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z + 0.5} 0 0")
        time.sleep(0.5)
        p.aim(X, GROUND, Z + 1, at=spot, dy=0.25)
        p.use()
        wait_for(lambda: qol.con.player(A)["open"] == "CHEST", "the grave opened")
        p.click(p.container_slot_xy(1, 0), shift=True)                # the only item: the gun
        wait_for(lambda: guns_in(qol, A), "the gun came back", timeout=8)
        p.close_any_screen()
        after = guns_in(qol, A)[0]["components"]
        assert after == before, (before, after)
    finally:
        qol.con.test("reset", "graves")
        qol.con.run("gamerule immediate_respawn false")
