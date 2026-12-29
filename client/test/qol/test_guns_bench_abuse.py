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


def displays(qol, x, y, z):
    m = qol.con.run(f"execute if entity @e[type=item_display,x={x + 0.5},y={y + 0.5},z={z + 0.5},distance=..1]",
                    expect=r"Test (?:passed\. Count: (\d+)|failed)")
    return int(m.group(1) or 0)


def qol_world():
    from qol_fixtures import WORLD
    return WORLD


def test_a_bench_is_still_one_bench_after_a_restart(qol):
    """A placed bench over a server restart: still a bench, with exactly one look (the display entity loads after its
    chunk: looking for it too early would add a second one on every load, and breaking the bench would leave a ghost)."""
    p = qol.player(A)
    fresh(qol, p)
    bx, by, bz = X, GROUND, Z + 2
    qol.con.test("state", "gun-bench-at", f"{bx} {by} {bz}")
    assert displays(qol, bx, by, bz) == 1
    qol.restart_server()

    def back():
        try:
            return qol.con.player(A)["world"] == qol_world()
        except AssertionError:
            return False
    wait_for(back, "the player is back after the restart", timeout=120)
    p = qol.player(A)
    qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z + 0.5} 0 0")
    time.sleep(4)
    st = qol.con.test("state", "gun-bench", f"{bx} {by} {bz}")
    assert st["bench"] and st["look"] and st["name"] == "Gunsmith's Bench", st
    assert displays(qol, bx, by, bz) == 1, "one look, not one per chunk load"
    # away and back (the chunk unloads and loads again)
    qol.con.run("forceload remove all")
    qol.con.run(f"tp {A} {X + 2000.5} {GROUND} {Z + 0.5} 0 0")
    time.sleep(12)
    qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z + 0.5} 0 0")
    time.sleep(5)
    assert displays(qol, bx, by, bz) == 1, "one look after the chunk came back"
    qol.con.run(f"gamemode survival {A}")
    qol.con.run(f"item replace entity {A} hotbar.0 with iron_pickaxe")
    p.key("1")
    p.aim(X, GROUND, Z, at=(bx, by, bz), stand_y=GROUND, dy=0.5)
    p.mine_until_gone((bx, by, bz), timeout=12)
    time.sleep(1)
    assert displays(qol, bx, by, bz) == 0, "no ghost bench left behind"


def gun_of(qol, who):
    return next(v for v in qol.con.inv(who)["slots"].values() if v["type"] == "carrot_on_a_stick")


def mag(item):
    m = re.search(r'smppolish:gun-mag"?[:=]\s*(\d+)', item["components"])
    return int(m.group(1)) if m else 0


def rounds(qol, who):
    """Rounds they own: in the gun's magazine + as ammo items."""
    b = bag(qol, who)
    guns = [v for v in qol.con.inv(who)["slots"].values() if v["type"] == "carrot_on_a_stick"]
    return sum(mag(g) for g in guns) + sum(n for k, n in b.items() if k.startswith("ammo:"))


def test_taking_an_attachment_off_with_a_full_inventory_loses_nothing(qol):
    """Checked, sound: the half refund of a removed grip (1 plank) with 36 full slots lies at the player's feet; a key
    pressed over 'Remove' does nothing; removing twice gives one refund."""
    p = qol.player(A)
    fresh(qol, p)
    qol.con.test("state", "gun-give", f"{A} m4a1")
    p.key("1")
    p.page.wait_for_timeout(600)
    assert qol.con.test("state", "gun-attach", f"{A} grip=grip_magpul_afg")["ok"]
    for i in range(1, 9):
        qol.con.run(f"item replace entity {A} hotbar.{i} with cobblestone 64")
    for i in range(27):
        qol.con.run(f"item replace entity {A} inventory.{i} with cobblestone 64")
    mark = qol.con.mark
    open_bench(qol, p)
    p.click(slot_xy(p, 6))                                            # Attachments
    p.page.wait_for_timeout(800)
    p.click(p.screen_xy(8 + 3 * 18, 18 + 18, h=168))                  # overview: Grip
    p.page.wait_for_timeout(800)
    remove = p.screen_xy(8 + 18, 18, h=222)
    p.page.mouse.move(*remove)
    p.page.wait_for_timeout(300)
    for k in ("q", "5"):
        p.page.keyboard.press(k)
        p.page.wait_for_timeout(500)
    assert not qol.con.logs("SMPATTACH", mark), "a key over Remove is not a click"
    p.click(remove)
    wait_for(lambda: qol.con.logs("SMPATTACH", mark), "removed")
    p.page.wait_for_timeout(800)
    p.click(p.screen_xy(8 + 3 * 18, 18 + 18, h=168))                  # again: nothing fitted, nothing back
    p.page.wait_for_timeout(800)
    p.click(remove)
    p.page.wait_for_timeout(600)
    p.close_any_screen()
    assert len(qol.con.logs("SMPATTACH", mark)) == 1
    assert "grip_magpul_afg" not in gun_of(qol, A)["components"]
    assert bag(qol, A) == {"gun:m4a1": 1, "cobblestone": 35 * 64}, bag(qol, A)
    qol.con.run(f"item replace entity {A} inventory.0 with air")
    wait_for(lambda: bag(qol, A).get("oak_planks") == 1, "the refund is picked up from the ground")
    time.sleep(1)
    assert bag(qol, A) == {"gun:m4a1": 1, "cobblestone": 34 * 64, "oak_planks": 1}, bag(qol, A)


def test_the_anvil_never_renames_enchants_or_merges_a_gun(qol):
    """Checked, sound: a gun in an anvil gives no result (a rename, a Mending book, a second gun), so vanilla
    durability tricks never get around the bench; the gun leaves the anvil as it went in."""
    p = qol.player(A)
    fresh(qol, p)
    qol.con.run(f"xp set {A} 30 levels")
    qol.con.test("state", "gun-give", f"{A} glock_17")
    p.key("1")
    p.page.wait_for_timeout(600)
    qol.con.test("state", "gun-wear", A)
    qol.con.run(f"item replace entity {A} hotbar.1 with enchanted_book[stored_enchantments={{mending:1,unbreaking:3}}]")
    qol.con.test("state", "gun-give", f"{A} glock_17")                 # a second one (hotbar 2)
    before = gun_of(qol, A)["components"]
    qol.scene.set(X, GROUND, Z + 2, "anvil")
    p.aim(X, GROUND, Z, at=(X, GROUND, Z + 2), stand_y=GROUND, dy=0.5)
    p.open_screen(p.use, name="AnvilScreen")

    def cursor():
        return (qol.con.inv(A).get("cursor") or {}).get("type")

    def result_refused(what):
        p.click(p.anvil_xy(2))
        p.page.wait_for_timeout(600)
        assert cursor() is None, f"the anvil gave a result for {what}"
    p.click_until(p.anvil_xy(30), lambda: cursor() == "carrot_on_a_stick")
    p.click_until(p.anvil_xy(0), lambda: cursor() is None)
    p.page.keyboard.type("pew")                                        # a rename
    p.page.wait_for_timeout(600)
    p.screenshot("abuse-anvil-gun")
    result_refused("a rename")
    p.click_until(p.anvil_xy(31), lambda: cursor() == "enchanted_book")
    p.click_until(p.anvil_xy(1), lambda: cursor() is None)
    p.page.wait_for_timeout(500)
    result_refused("Mending + Unbreaking")
    p.click_until(p.anvil_xy(1), lambda: cursor() == "enchanted_book")
    p.click_until(p.anvil_xy(31), lambda: cursor() is None)
    p.click_until(p.anvil_xy(32), lambda: cursor() == "carrot_on_a_stick")
    p.click_until(p.anvil_xy(1), lambda: cursor() is None)
    p.page.wait_for_timeout(500)
    result_refused("two guns")
    p.close_screen()
    time.sleep(0.6)
    slots = qol.con.inv(A)["slots"].values()
    guns = [v for v in slots if v["type"] == "carrot_on_a_stick"]
    assert len(guns) == 2 and before in [g["components"] for g in guns], guns
    assert not [g for g in guns if "enchantments" in g["components"].replace("stored_enchantments", "")], guns
    assert qol.con.player(A)["level"] == 30


def test_two_worn_guns_in_a_crafting_grid_are_not_vanilla_repaired(qol):
    """Checked, sound: vanilla merges two damaged items of one kind into a plain repaired one (it would turn two guns
    into a bare carrot on a stick). No result comes out."""
    p = qol.player(A)
    fresh(qol, p)
    for _ in range(2):
        qol.con.test("state", "gun-give", f"{A} glock_17")
    for k in ("1", "2"):
        p.key(k)
        p.page.wait_for_timeout(500)
        qol.con.test("state", "gun-wear", A)
    qol.scene.set(X - 2, GROUND, Z, "crafting_table")
    p.aim(X, GROUND, Z, at=(X - 2, GROUND, Z), stand_y=GROUND, dy=0.6)
    mark = qol.con.mark
    p.open_screen(p.use, name="CraftingScreen")

    def cursor():
        return (qol.con.inv(A).get("cursor") or {}).get("type")
    for cell in range(2):
        p.click_until(p.screen_xy(8 + cell * 18, 142), lambda: cursor() == "carrot_on_a_stick")
        p.click_until(p.screen_xy(30 + cell * 18, 17), lambda: cursor() is None)
    p.page.wait_for_timeout(500)
    p.click(p.screen_xy(124, 35))
    p.page.wait_for_timeout(600)
    assert cursor() is None, "two guns made something"
    assert any(l["event"] == "craft-blocked" for l in qol.con.logs("SMPSPECIAL", mark))
    p.close_screen()
    time.sleep(0.6)
    assert bag(qol, A) == {"gun:glock_17": 2}, bag(qol, A)


def test_a_zombie_that_picks_a_gun_up_gives_it_back_whole(qol):
    """Checked, sound: mobs pick up anything; a gun taken by a zombie drops again when it dies, with its magazine,
    wear and attachments."""
    p = qol.player(A)
    fresh(qol, p)
    qol.con.run("time set noon")
    qol.con.test("state", "gun-give", f"{A} m4a1")
    p.key("1")
    p.page.wait_for_timeout(600)
    assert qol.con.test("state", "gun-attach", f"{A} scope=scope_acog_ta31")["ok"]
    qol.con.test("state", "gun-mag", f"{A} 7")
    qol.con.test("state", "gun-wear", A)
    before = gun_of(qol, A)["components"]
    qol.con.run(f"gamemode creative {A}")                              # the zombie leaves them alone
    qol.scene.fill(X - 1, GROUND + 3, Z + 1, X + 1, GROUND + 3, Z + 5, "glass")   # shade
    qol.con.run(f"summon zombie {X + 0.5} {GROUND} {Z + 3.5} {{CanPickUpLoot:1b,PersistenceRequired:1b,Tags:[\"taker\"]}}")
    qol.con.run("effect give @e[type=zombie,tag=taker] fire_resistance infinite")    # it strolls out of the shade, and at noon it burned before it took the gun (6 of 20)
    p.aim(X, GROUND, Z, at=(X, GROUND, Z + 3), stand_y=GROUND, dy=0.5)
    p.key("q")
    wait_for(lambda: not bag(qol, A), "the gun was dropped")

    def held():
        try:
            m = qol.con.run("data get entity @e[type=zombie,tag=taker,limit=1] equipment.mainhand.id", expect=r'(has the following entity data: "([a-z_:]+)"|Found no elements|No entity)', timeout=5)
            return m.group(2)
        except Exception:  # noqa: BLE001
            return None
    def takes():
        # onto the gun, again until it has it: it only takes what lies within a block of it, nothing in the first two seconds, and it strolls off
        qol.con.run(f"execute at @e[type=item,x={X},y={GROUND},z={Z},distance=..12,sort=nearest,limit=1] run tp @e[type=zombie,tag=taker] ~ ~ ~")
        time.sleep(0.5)
        return held() == "minecraft:carrot_on_a_stick"
    wait_for(takes, "the zombie took the gun", timeout=25)
    qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z - 3.5} 0 0")
    qol.con.run("kill @e[type=zombie,tag=taker]")
    # two questions: did it drop, and does the player who walks there get it. It lands up to two blocks from the zombie, so the player goes to it
    # (at a fixed spot they missed it now and then)
    # (the gun by its item: the zombie drops rotten flesh as well, which may lie nearer)
    item = f'@e[type=item,x={X},y={GROUND},z={Z},distance=..16,sort=nearest,limit=1,nbt={{Item:{{id:"minecraft:carrot_on_a_stick"}}}}]'

    def lies():
        try:
            return qol.con.run(f"data get entity {item} Pos", expect=r"entity data: \[(-?[\d.]+)d, -?[\d.]+d, (-?[\d.]+)d\]", timeout=3)
        except Exception:  # noqa: BLE001
            return None
    at = wait_for(lies, "the gun dropped where the zombie died", timeout=10)
    print(f"GUN fell {((float(at.group(1)) - X - 0.5) ** 2 + (float(at.group(2)) - Z - 3.5) ** 2) ** 0.5:.2f} blocks from {X + 0.5}, {Z + 3.5}")
    time.sleep(1)
    qol.con.run(f"gamemode survival {A}")
    qol.con.run(f"execute at {item} run tp {A} ~ ~ ~")
    wait_for(lambda: bag(qol, A).get("gun:m4a1") == 1, "the gun was picked up", timeout=10)
    assert gun_of(qol, A)["components"] == before
    qol.con.run(f"kill @e[type=item,x={X},y={GROUND},z={Z},distance=..12]")


def test_a_reload_takes_the_last_round_and_dying_mid_reload_keeps_every_round(qol):
    """Checked, sound: one round in the inventory goes into the gun (1 in the magazine, none left); a death in the
    middle of a shell-by-shell reload neither loses nor doubles a shell (gun + ammo come back from the grave)."""
    p = qol.player(A)
    fresh(qol, p)
    qol.con.test("state", "gun-give", f"{A} glock_17")
    p.key("1")
    p.page.wait_for_timeout(1200)
    qol.con.test("state", "gun-mag", f"{A} 0")
    qol.con.test("state", "gun-give", f"{A} ammo pistol 1")
    assert rounds(qol, A) == 1
    p.aim(X, GROUND, Z, at=(X, GROUND + 30, Z + 30), stand_y=GROUND, dy=0.5)
    mark = qol.con.mark
    p.key("r")
    wait_for(lambda: [l for l in qol.con.logs("SMPGUN", mark) if l["event"] == "reloaded"], "reloaded", timeout=12)
    assert mag(gun_of(qol, A)) == 1 and bag(qol, A) == {"gun:glock_17": 1}, bag(qol, A)
    # a pump shotgun: shells go in one by one; die after the first few
    qol.scene.clear_inv(A)
    qol.con.test("state", "gun-give", f"{A} m870")
    p.key("1")
    p.page.wait_for_timeout(1200)
    qol.con.test("state", "gun-mag", f"{A} 0")
    qol.con.test("state", "gun-give", f"{A} ammo shell 20")
    assert rounds(qol, A) == 20
    qol.con.run("gamerule immediate_respawn true")
    qol.con.test("reset", "graves")
    try:
        mark = qol.con.mark
        p.key("r")
        wait_for(lambda: len([l for l in qol.con.logs("SMPGUN", mark) if l["event"] == "round-in"]) >= 2, "two shells in", timeout=12)
        qol.con.run(f"kill {A}")
        wait_for(lambda: [g for g in qol.con.logs("SMPGRAVE", mark) if g.get("event") == "created"], "a grave")
        time.sleep(3)                                                  # the rest of the reload's timers run out
        assert rounds(qol, A) == 0
        qol.con.run(f"tp {A} {X + 0.5} {GROUND} {Z - 1.5} 0 0")
        time.sleep(0.5)
        p.aim(X, GROUND, Z - 1, at=(X, GROUND, Z), dy=0.25)
        p.use()
        wait_for(lambda: qol.con.player(A)["open"] == "CHEST", "the grave opened")
        for s in (0, 1):
            p.click(p.container_slot_xy(1, s), shift=True)
        wait_for(lambda: len(qol.con.inv(A)["slots"]) == 2, "gun + shells back", timeout=8)
        p.close_any_screen()
        fed = sum(l["rounds"] for l in qol.con.logs("SMPGUN", mark) if l["event"] == "round-in")
        assert mag(gun_of(qol, A)) == fed, (mag(gun_of(qol, A)), fed)
        assert rounds(qol, A) == 20, rounds(qol, A)
    finally:
        qol.con.test("reset", "graves")
        qol.con.run("gamerule immediate_respawn false")


def test_the_recipe_book_makes_ammo_from_real_nuggets_not_from_ammo(qol):
    """The recipe book is how players learn the ammo recipes. Rounds and gun parts are iron nuggets underneath, and
    the book's 'fill the grid' took them as the nugget of the recipe (they come first in the hotbar): the grid then
    showed no result. It has to take the real nuggets."""
    p = qol.player(A)
    fresh(qol, p)
    qol.con.test("state", "gun-give", f"{A} ammo pistol 10")           # hotbar 0: looks like an iron nugget to vanilla
    qol.con.test("state", "gun-part", f"{A} barrel 1")                 # hotbar 1: so does a part
    qol.scene.give(A, "copper_ingot", 1)
    qol.scene.give(A, "gunpowder", 1)
    qol.scene.give(A, "iron_nugget", 1)
    qol.scene.set(X - 2, GROUND, Z, "crafting_table")
    p.aim(X, GROUND, Z, at=(X - 2, GROUND, Z), stand_y=GROUND, dy=0.6)
    p.open_screen(p.use, name="CraftingScreen")
    _, _, gw, gh = p.gui()
    left, top = (gw - 176) // 2, (gh - 166) // 2
    p.click(p.gui_xy(left + 5 + 10, gh // 2 - 49 + 9))                 # the book button
    p.page.wait_for_timeout(800)
    try:
        bleft, btop = (gw - 147) // 2 - 86, (gh - 166) // 2               # the book panel; the grid moved 77 px right
        p.click(p.gui_xy(bleft + 25 + 30, btop + 13 + 6))                  # the search box
        p.page.keyboard.type("pistol rounds")
        p.page.wait_for_timeout(1000)
        p.screenshot("abuse-recipe-book")
        mark = qol.con.mark
        p.click(p.gui_xy(bleft + 11 + 12, btop + 31 + 12))                 # the only recipe they know
        p.page.wait_for_timeout(1000)
        p.screenshot("abuse-recipe-book-filled")

        def cursor():
            return qol.con.inv(A).get("cursor") or {}
        p.click(p.gui_xy(left + 77 + 124 + 8, top + 35 + 8))               # the result
        p.page.wait_for_timeout(800)
        got = cursor()
        assert got.get("type") == "iron_nugget" and got.get("amount") == 6 and "ammo" in got.get("components", ""), (
            "the book's fill gave no pistol rounds", got, bag(qol, A), qol.con.logs("SMPSPECIAL", mark))
        p.click(p.gui_xy(left + 77 + 8 + 4 * 18 + 8, top + 142 + 8))       # put them down (hotbar 4)
        wait_for(lambda: not cursor(), "put down")
        assert bag(qol, A) == {"ammo:pistol": 16, "gun-part:barrel": 1}, bag(qol, A)
        # Shift + the recipe: as many sets as there are real materials (3), never a round or the part
        qol.scene.give(A, "copper_ingot", 3)
        qol.scene.give(A, "gunpowder", 3)
        qol.scene.give(A, "iron_nugget", 3)
        time.sleep(0.5)
        mark = qol.con.mark
        p.click(p.gui_xy(bleft + 11 + 12, btop + 31 + 12), shift=True)
        fills = wait_for(lambda: [l for l in qol.con.logs("SMPSPECIAL", mark) if l["event"] == "book-fill"], "the fill")
        assert fills[-1]["sets"] == 3, fills
        p.screenshot("abuse-recipe-book-all")
        p.click(p.gui_xy(left + 77 + 124 + 8, top + 35 + 8), shift=True)   # take all of the result
        wait_for(lambda: bag(qol, A).get("ammo:pistol") == 34, f"three more crafts: {bag(qol, A)}")
    finally:
        # the client remembers the book as open, and an open book moves the grid 77 px: later crafting tests click blind
        p.click(p.gui_xy(left + 77 + 5 + 10, gh // 2 - 49 + 9))
        p.page.wait_for_timeout(600)
        p.screenshot("abuse-recipe-book-closed")
    p.close_screen()
    time.sleep(0.6)
    assert bag(qol, A) == {"ammo:pistol": 34, "gun-part:barrel": 1}, bag(qol, A)


def test_breaking_the_bench_closes_its_menu_for_whoever_has_it_open(qol):
    """Like a crafting table: when the block goes, the screen goes. The menu (and the attachment screens opened from
    it) used to stay open on a bench that someone else had just carried off."""
    a, b = qol.player(A), qol.player(B)
    fresh(qol, a)
    b.close_any_screen()
    qol.scene.clear_inv(B)
    bx, by, bz = X, GROUND, Z + 2
    qol.con.test("state", "gun-bench-at", f"{bx} {by} {bz}")
    qol.con.run(f"gamemode creative {B}")
    qol.con.test("state", "gun-give", f"{A} m4a1")
    a.key("1")
    b.aim(X, GROUND, Z + 4, at=(bx, by, bz), stand_y=GROUND, dy=0.5)
    a.aim(X, GROUND, Z, at=(bx, by, bz), stand_y=GROUND, dy=0.5)
    for screen in ("bench", "attachments"):
        if screen == "attachments":
            qol.con.test("state", "gun-bench-at", f"{bx} {by} {bz}")
            time.sleep(0.5)
        a.open_screen(a.use)
        if screen == "attachments":
            a.click(slot_xy(a, 6))
            a.page.wait_for_timeout(800)
        assert qol.con.player(A)["open"] == "CHEST"
        mark = qol.con.mark
        b.attack_hold(150)
        wait_for(lambda: [l for l in qol.con.logs("SMPGUNSMITH", mark) if l["event"] == "bench-broken"], "B broke the bench")
        wait_for(lambda: qol.con.player(A)["open"] == "CRAFTING", f"the {screen} screen closed with the bench", timeout=5)
        a.page.wait_for_timeout(500)
    qol.con.run(f"gamemode survival {B}")


def test_the_grindstone_never_takes_a_gun(qol):
    """Checked, sound: two worn guns in a grindstone would merge into one with their wear added up (a repair without
    the bench); no result comes out."""
    p = qol.player(A)
    fresh(qol, p)
    for _ in range(2):
        qol.con.test("state", "gun-give", f"{A} glock_17")
    for k in ("1", "2"):
        p.key(k)
        p.page.wait_for_timeout(500)
        qol.con.test("state", "gun-wear", A)
    before = sorted(g["components"] for g in qol.con.inv(A)["slots"].values())
    qol.scene.set(X, GROUND, Z + 2, "grindstone[face=floor]")
    p.aim(X, GROUND, Z, at=(X, GROUND, Z + 2), stand_y=GROUND, dy=0.4)
    p.open_screen(p.use, name="GrindstoneScreen")

    def cursor():
        return (qol.con.inv(A).get("cursor") or {}).get("type")
    for n, (gx, gy) in enumerate(((49, 19), (49, 40))):
        p.click(p.screen_xy(8 + n * 18, 142))
        p.page.wait_for_timeout(400)
        if cursor() == "carrot_on_a_stick":                            # (the slot may refuse it outright)
            p.click(p.screen_xy(gx, gy))
            p.page.wait_for_timeout(400)
    p.screenshot("abuse-grindstone")
    if cursor() is None:
        p.click(p.screen_xy(129, 34))
        p.page.wait_for_timeout(600)
        assert cursor() is None, "the grindstone gave a result for two guns"
    p.close_screen()
    time.sleep(0.8)
    after = sorted(g["components"] for g in qol.con.inv(A)["slots"].values())
    assert after == before, (before, after)
