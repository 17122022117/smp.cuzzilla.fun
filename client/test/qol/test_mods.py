"""Mod-style gameplay pack (owner 2026-12-10, DECISIONS.md § Mod-style gameplay pack), with a real browser player:
sit on stairs/slabs, fast leaf decay after felling a tree, the durability warning, horse stats on the action bar and
the light level overlay while holding a torch.
"""
import re
import time

import pytest

from qol_fixtures import GROUND, Box

X, Z = 3400, 200                  # its own chunks, far from every other QoL scene


def wait(cond, what, timeout=10):
    deadline = time.time() + timeout
    while not cond():
        assert time.time() < deadline, what
        time.sleep(0.25)


@pytest.fixture
def modder(qol):
    p = qol.player("smptester")
    qol.con.test("reset", "seats")
    qol.con.test("reset", "light-overlay")
    qol.con.test("reset", "horse-stats")
    qol.con.test("reset", "leaf-decay")
    qol.scene.clear_area(X, Z, r=9, h=30)
    qol.scene.clear_inv(p.name)
    qol.con.run(f"gamemode survival {p.name}")
    qol.con.run("time set noon")
    p.close_any_screen()
    yield p
    p.sneak(False)
    qol.con.test("reset", "seats")
    qol.con.test("state", "respawn", p.name)
    qol.con.run(f"gamemode survival {p.name}")
    qol.scene.clear_inv(p.name)
    p.close_any_screen()


# ------------------------------------------------------------------ what the action bar says in a seat
@pytest.mark.parametrize("device, line", [("touch", "sneak button: leave your seat"), ("pad", "B: leave your seat"), ("kbm", None)])
def test_a_seat_names_the_button_this_player_has(qol, modder, device, line):
    """Vanilla says "Press Left Shift to Dismount", also to a phone and a controller."""
    p = modder
    p.plays_with(device)
    try:
        p.aim(X, GROUND, Z, at=(X, GROUND, Z + 4))
        qol.con.run(f'summon oak_boat {X + 2.5} {GROUND} {Z + 0.5} {{Tags:["seatline"]}}')
        mark = qol.con.mark
        qol.con.run(f"ride {p.name} mount @e[tag=seatline,limit=1]")
        wait(lambda: qol.con.player(p.name)["vehicle"] == "oak_boat", "in the boat")
        time.sleep(0.8)
        said = [m["plain"] for m in qol.con.logs("SMPMSG", mark) if m["to"] == p.name and m["key"].startswith("seat-leave")]
        assert said == ([line] if line else []), said
        p.screenshot(f"seat-line-{device}")
    finally:
        qol.con.run(f"ride {p.name} dismount")
        qol.con.run("kill @e[tag=seatline]")
        p.plays_with("kbm")


# ------------------------------------------------------------------ sit
def test_sit_on_a_stair_then_stand_up_and_a_piston_ejects(qol, modder):
    p = modder
    stair = (X + 2, GROUND, Z)
    qol.scene.set(*stair, "oak_stairs[facing=north,half=bottom]")
    p.aim(X, GROUND, Z, at=stair, dy=0.4)
    mark = qol.con.mark
    p.use()
    wait(lambda: qol.con.player(p.name)["vehicle"] == "item_display", "sitting on the stair")
    pl = qol.con.player(p.name)
    assert abs(pl["x"] - (X + 2.5)) < 0.1 and abs(pl["z"] - (Z + 0.5)) < 0.1, pl
    # a sitting player's hips are ~0.75 above their position: on the stair's seat surface (0.5) means about -0.25
    assert GROUND - 0.4 < pl["y"] < GROUND - 0.1, f"seat height: {pl['y'] - GROUND:.2f} above the stair's bottom"
    assert abs(((pl["yaw"] + 180) % 360) - 180) < 1, f"faces away from the stair's back (south): {pl['yaw']}"
    assert any(l["event"] == "sit" for l in qol.con.logs("SMPSEAT", mark))
    viewer = qol.player("smpalt")                                      # how it looks to someone else
    viewer.aim(X + 2, GROUND, Z + 4, at=stair, dy=0.9)
    viewer.page.keyboard.press("F1")
    time.sleep(1.5)
    viewer.screenshot("mods-sitting")
    viewer.page.keyboard.press("F1")
    p.sneak(True)                                                      # sneak = stand up
    wait(lambda: qol.con.player(p.name)["vehicle"] is None, "stood up")
    p.sneak(False)
    time.sleep(0.5)
    assert qol.con.player(p.name)["y"] >= GROUND + 0.99, "put on top of the stair"
    assert qol.con.test("state", "seats") == {}
    # sit again, then a piston pushes the stair away
    p.aim(X, GROUND, Z, at=stair, dy=0.4)
    p.use()
    wait(lambda: qol.con.player(p.name)["vehicle"] == "item_display", "sitting again")
    qol.scene.set(X + 2, GROUND, Z - 1, "piston[facing=south]")
    qol.scene.set(X + 2, GROUND, Z - 2, "redstone_block")
    wait(lambda: qol.con.player(p.name)["vehicle"] is None, "the push ejects the sitter")


def test_no_seat_with_an_item_in_hand_or_on_a_top_slab(qol, modder):
    p = modder
    qol.scene.set(X + 2, GROUND, Z, "oak_slab[type=top]")
    p.aim(X, GROUND, Z, at=(X + 2, GROUND, Z), dy=0.8)
    p.use()
    time.sleep(0.8)
    assert qol.con.player(p.name)["vehicle"] is None, "sat on an upper slab"
    qol.scene.set(X + 2, GROUND, Z, "oak_slab[type=bottom]")
    qol.con.run(f"item replace entity {p.name} weapon.mainhand with dirt")
    p.aim(X, GROUND, Z, at=(X + 2, GROUND, Z), dy=0.3)
    p.use()
    time.sleep(0.8)
    assert qol.con.player(p.name)["vehicle"] is None, "sat down holding a block"


def test_no_seat_with_a_torch_in_the_off_hand(qol, modder):
    """Review MODS-12: sitting with a torch in the off hand also placed the torch."""
    p = modder
    qol.scene.set(X + 2, GROUND, Z, "oak_slab[type=bottom]")
    qol.con.run(f"item replace entity {p.name} weapon.mainhand with air")
    qol.con.run(f"item replace entity {p.name} weapon.offhand with torch 4")
    try:
        p.aim(X, GROUND, Z, at=(X + 2, GROUND, Z), dy=0.3)
        p.use()
        time.sleep(0.8)
        assert qol.con.player(p.name)["vehicle"] is None, "sat down with a torch in the off hand"
    finally:
        qol.con.run(f"item replace entity {p.name} weapon.offhand with air")


def test_a_glider_is_never_used_up_as_paper_in_a_recipe(qol, modder):
    """Review MODS-14: vanilla recipes only look at the material; a glider made a book with two paper and a leather."""
    p = modder
    qol.con.test("state", "glider-item", p.name)                          # in the off hand
    qol.con.run(f"item replace entity {p.name} inventory.3 from entity {p.name} weapon.offhand")
    qol.con.run(f"item replace entity {p.name} weapon.offhand with air")
    for i, item in enumerate(("paper", "paper", "leather")):
        qol.con.run(f"item replace entity {p.name} inventory.{i} with {item}")
    mark = qol.con.mark
    p.grab()
    p.open_screen(lambda: p.page.keyboard.press("e"), name="InventoryScreen")

    def cursor():
        return (qol.con.inv(p.name).get("cursor") or {}).get("type")
    try:
        grid = [(98, 18), (116, 18), (98, 36), (116, 36)]
        for i, want in enumerate(("paper", "paper", "leather", "paper")):
            p.click_until(p.screen_xy(8 + i * 18, 84), lambda w=want: cursor() == w)
            p.click_until(p.screen_xy(*grid[i]), lambda: cursor() is None)
        wait(lambda: any(l["event"] == "craft-blocked" for l in qol.con.logs("SMPSPECIAL", mark)), "the book was refused")
        p.click(p.screen_xy(154, 28))                                     # the result slot
        time.sleep(0.6)
        assert cursor() is None, "a book came out of a glider"
    finally:
        p.close_screen()
        qol.scene.clear_inv(p.name)


# ------------------------------------------------------------------ fast leaf decay
def test_a_felled_tree_drops_its_leaves_in_seconds_but_placed_leaves_stay(qol, modder):
    p = modder
    # the game decays loose leaves too, by random ticks, and we don't count those: 54 leaves loose for up to 2 s are 1 or 2 of them, 3 made it red
    # (12-29). Without random ticks every leaf must be ours
    qol.con.run("gamerule random_tick_speed 0", expect="random_tick_speed is now set to 0")
    try:
        base = (X + 3, GROUND, Z)
        qol.con.run(f"place feature minecraft:oak {base[0]} {base[1]} {base[2]}", expect=r"(?i)placed|feature")
        box = Box(X - 1, GROUND, Z - 4, X + 7, GROUND + 9, Z + 4)
        leaves = qol.con.count(box, "oak_leaves")
        assert leaves > 10, f"the tree has {leaves} leaves"
        qol.scene.set(X - 1, GROUND + 4, Z - 4, "oak_leaves[persistent=true]")   # a player's hedge, inside the scan radius
        qol.con.run(f"item replace entity {p.name} weapon.mainhand with diamond_axe")
        p.sneak(True)                                                      # sneak-felling takes the whole tree
        p.aim(X + 2, GROUND, Z, at=base, dy=0.5, sneaking=True)
        p.mine_until_gone(base)
        p.sneak(False)
        wait(lambda: qol.con.count(Box(X + 3, GROUND, Z, X + 3, GROUND + 8, Z), "oak_log") == 0, "the tree is felled", 8)
        wait(lambda: qol.con.count(box, "oak_leaves") <= 1, "the canopy decayed", 8)
        assert qol.con.block(X - 1, GROUND + 4, Z - 4)["type"] == "oak_leaves", "placed leaves decayed"
        assert qol.con.test("state", "leaf-decay")["decayed"] == leaves
    finally:
        qol.con.run("gamerule random_tick_speed 3", expect="random_tick_speed is now set to 3")


# ------------------------------------------------------------------ durability warning
def test_a_worn_pickaxe_warns_at_ten_percent(qol, modder):
    p = modder
    qol.con.run(f"item replace entity {p.name} weapon.mainhand with diamond_pickaxe[damage={1561 - 158}]")
    for i in range(2):
        qol.scene.set(X + 2 + i, GROUND, Z, "stone")
    mark = qol.con.mark
    p.aim(X, GROUND, Z, at=(X + 2, GROUND, Z), dy=0.5)
    p.mine_until_gone((X + 2, GROUND, Z))
    wait(lambda: any(l["left"] == 157 for l in qol.con.logs("SMPDURABILITY", mark)), "warned at 157 uses left")
    assert any(m["key"] == "durability-low" and "157" in m["plain"] for m in qol.con.logs("SMPMSG", mark))
    mark = qol.con.mark
    p.mine_until_gone((X + 3, GROUND, Z))
    time.sleep(0.5)
    assert not qol.con.logs("SMPDURABILITY", mark), "warned twice for the same level"


# ------------------------------------------------------------------ horse stats
def test_looking_at_a_horse_shows_its_stats(qol, modder):
    p = modder
    hx, hz = X + 4, Z
    qol.con.run(f"summon horse {hx + 0.5} {GROUND} {hz + 0.5} {{NoAI:1b,Tame:1b,Health:30f,attributes:["
                f'{{id:"minecraft:movement_speed",base:0.3}},{{id:"minecraft:jump_strength",base:0.8}},'
                f'{{id:"minecraft:max_health",base:30}}]}}', expect=r"Summoned new Horse")
    mark = qol.con.mark
    p.aim(X, GROUND, Z, at=(hx, GROUND, hz), dy=1.2)
    wait(lambda: p.name in qol.con.test("state", "horse-stats"), "stats shown")
    assert qol.con.test("state", "horse-stats")[p.name].startswith("12.6|3.6|15.0|"), qol.con.test("state", "horse-stats")
    assert any(m["key"] == "horse-stats" and "12.6 blocks/s" in m["plain"] for m in qol.con.logs("SMPMSG", mark))


# ------------------------------------------------------------------ light level overlay
def test_holding_a_torch_marks_dark_spawn_spots_until_lit(qol, modder):
    p = modder
    # a closed stone room (no sky): every floor spot is dark
    qol.scene.fill(X - 3, GROUND - 1, Z - 3, X + 3, GROUND + 3, Z + 3, "stone")
    qol.scene.fill(X - 2, GROUND, Z - 2, X + 2, GROUND + 2, Z + 2, "air")
    qol.scene.tp(p.name, X + 0.5, GROUND, Z + 0.5)
    mark = qol.con.mark
    qol.con.run(f"item replace entity {p.name} weapon.mainhand with torch")
    wait(lambda: qol.con.test("state", "light-overlay").get(p.name, {}).get("red", 0) >= 20, "red marks in the dark room")
    qol.scene.set(X, GROUND + 2, Z, "light[level=15]")                # light it up
    wait(lambda: qol.con.test("state", "light-overlay")[p.name]["red"] == 0, "lit: no red marks")
    qol.con.run(f"item replace entity {p.name} weapon.mainhand with air")
    wait(lambda: p.name not in qol.con.test("state", "light-overlay"), "nothing without a torch")


# ------------------------------------------------------------------ hang glider
def test_the_hang_glider_glides_from_the_off_hand_and_rockets_dont_boost_it(qol, modder):
    p = modder
    qol.con.test("state", "glider-item", p.name)
    assert qol.con.test("state", "glider", p.name)["offhand"] and qol.con.test("state", "glider", p.name)["recipe"]
    qol.con.run(f"effect give {p.name} resistance 60 4 true")             # no fall damage if a jump goes wrong
    qol.con.run(f"item replace entity {p.name} weapon.mainhand with firework_rocket 3")
    mark = qol.con.mark
    qol.scene.tp(p.name, X + 0.5, GROUND + 40, Z + 0.5)
    p.grab()
    p.page.wait_for_timeout(400)                                          # falling
    for _ in range(6):                                                    # Space in the air opens the glider
        p.page.keyboard.down("Space")                                     # held across a game tick (a tap can fall between)
        p.page.wait_for_timeout(200)
        p.page.keyboard.up("Space")
        p.page.wait_for_timeout(100)
        if qol.con.test("state", "glider", p.name)["gliding"]:
            break
    assert qol.con.test("state", "glider", p.name)["gliding"], "not gliding with the glider in the off hand"
    assert any(l["event"] == "glide" for l in qol.con.logs("SMPGLIDER", mark))
    p.use()                                                               # a rocket while gliding
    time.sleep(0.5)
    assert any(m["key"] == "glider-no-rockets" for m in qol.con.logs("SMPMSG", mark)), "a rocket boosted the glider"
    rockets = [v for v in qol.con.inv(p.name)["slots"].values() if v["type"] == "firework_rocket"]
    assert rockets and rockets[0]["amount"] == 3, f"a rocket was used up: {rockets}"
    wait(lambda: not qol.con.test("state", "glider", p.name)["gliding"], "landed", 30)


# ------------------------------------------------------------------ elevators
def test_elevators_jump_up_and_sneak_down_and_come_back_when_broken(qol, modder):
    p = modder
    qol.con.test("reset", "elevators")
    qol.con.test("state", "elevator-item", p.name)
    # place the bottom one with a real click, the top one 6 higher (with stone in between: elevators teleport)
    p.aim(X, GROUND, Z, at=(X + 2, GROUND - 1, Z), dy=0.95)
    mark = qol.con.mark
    p.use()
    wait(lambda: any(l["event"] == "placed" for l in qol.con.logs("SMPELEVATOR", mark)), "the elevator placed")
    assert qol.con.block(X + 2, GROUND, Z)["type"] == "smooth_stone"
    qol.scene.fill(X + 2, GROUND + 3, Z, X + 2, GROUND + 5, Z, "stone")
    qol.con.test("state", "elevator-at", X + 2, GROUND + 6, Z, p.name)    # same placer: they link
    qol.scene.tp(p.name, X + 2.5, GROUND + 1, Z + 0.5)
    time.sleep(0.6)
    p.grab()
    p.page.keyboard.down("Space")
    p.page.wait_for_timeout(200)
    p.page.keyboard.up("Space")
    wait(lambda: abs(qol.con.player(p.name)["y"] - (GROUND + 7)) < 0.2, "a jump took the elevator up")
    time.sleep(0.5)
    p.sneak(True)
    wait(lambda: abs(qol.con.player(p.name)["y"] - (GROUND + 1)) < 0.2, "sneaking took it down")
    p.sneak(False)
    # breaking it gives the elevator back (not plain smooth stone)
    qol.con.test("reset", "elevators")
    qol.con.test("state", "elevator-at", X + 4, GROUND, Z)
    qol.scene.clear_inv(p.name)
    qol.con.run(f"item replace entity {p.name} weapon.mainhand with diamond_pickaxe")
    p.aim(X + 2, GROUND, Z, at=(X + 4, GROUND, Z), dy=0.5)
    p.mine_until_gone((X + 4, GROUND, Z))
    qol.scene.tp(p.name, X + 4.5, GROUND, Z + 0.5)                        # walk onto the drop
    wait(lambda: any(v["type"] == "smooth_stone" and "elevator" in str(v.get("components", ""))
                     for v in qol.con.inv(p.name)["slots"].values()), "the elevator item came back")
    assert qol.con.test("state", "elevators")["elevators"] == []



def test_elevators_only_link_the_same_placer_and_never_into_danger(qol, modder):
    """Owner 2026-12-13: nobody can drop an elevator onto someone's sealed base; no landing in lava; never through bedrock."""
    p = modder
    qol.con.test("reset", "elevators")
    ex = X + 6

    def jump_from(y):
        qol.scene.tp(p.name, ex + 0.5, y + 1, Z + 0.5)
        time.sleep(0.6)
        mark = qol.con.mark
        p.grab()
        p.page.keyboard.down("Space")
        p.page.wait_for_timeout(200)
        p.page.keyboard.up("Space")
        time.sleep(1.0)
        return [l for l in qol.con.logs("SMPELEVATOR", mark) if l["event"] == "up"]

    qol.scene.fill(ex, GROUND, Z, ex, GROUND + 30, Z, "air")
    qol.con.test("state", "elevator-at", ex, GROUND, Z, p.name)
    qol.con.test("state", "elevator-at", ex, GROUND + 6, Z, "someone_else")
    assert jump_from(GROUND) == [], "linked to another player's elevator"
    qol.con.test("state", "elevator-at", ex, GROUND + 12, Z, p.name)
    qol.scene.set(ex, GROUND + 13, Z, "lava")
    assert jump_from(GROUND) == [], "landed in lava"
    qol.scene.set(ex, GROUND + 13, Z, "air")
    qol.scene.set(ex, GROUND + 9, Z, "bedrock")
    assert jump_from(GROUND) == [], "rode through bedrock"
    qol.scene.set(ex, GROUND + 9, Z, "air")
    up = jump_from(GROUND)
    assert up and up[0]["to"] == GROUND + 12, up
    qol.scene.fill(ex, GROUND, Z, ex, GROUND + 30, Z, "air")
    qol.con.test("reset", "elevators")


def test_elevators_and_their_placers_survive_a_restart(qol, modder):
    """Review TEST-8: elevators.yml keeps the column and who placed each one (same-placer links)."""
    p = modder
    qol.con.test("reset", "elevators")
    ex = X + 8
    qol.scene.fill(ex, GROUND, Z, ex, GROUND + 12, Z, "air")
    qol.con.test("state", "elevator-at", ex, GROUND, Z, p.name)
    qol.con.test("state", "elevator-at", ex, GROUND + 6, Z, p.name)
    qol.restart_server()
    assert len(qol.con.test("state", "elevators")["elevators"]) == 2
    qol.scene.tp(p.name, ex + 0.5, GROUND + 1, Z + 0.5)
    time.sleep(0.8)
    mark = qol.con.mark
    p.grab()
    p.page.keyboard.down("Space")
    p.page.wait_for_timeout(200)
    p.page.keyboard.up("Space")
    wait(lambda: any(l["event"] == "up" and l["to"] == GROUND + 6 for l in qol.con.logs("SMPELEVATOR", mark)),
         "still linked after the restart (the placer was kept)")
    qol.con.test("reset", "elevators")
    qol.scene.fill(ex, GROUND, Z, ex, GROUND + 12, Z, "air")

# ------------------------------------------------------------------ dynamic lights
def brightness(path, box=(320, 120, 960, 600)):
    from PIL import Image, ImageStat
    return sum(ImageStat.Stat(Image.open(path).convert("L").crop(box)).mean)


def test_a_held_torch_lights_up_the_room_for_everyone_and_follows_its_holder(qol, modder):
    p = modder
    viewer = qol.player("smpalt")
    qol.con.test("reset", "dynamic-lights")
    qol.con.run(f"gamemode survival {viewer.name}")
    qol.scene.clear_inv(viewer.name)
    qol.scene.fill(X - 6, GROUND - 1, Z - 6, X + 6, GROUND + 4, Z + 6, "stone")      # a closed, dark room
    qol.scene.fill(X - 5, GROUND, Z - 5, X + 5, GROUND + 3, Z + 5, "air")
    qol.scene.tp(p.name, X + 0.5, GROUND, Z + 0.5)
    viewer.aim(X - 4, GROUND, Z, at=(X, GROUND, Z), dy=1.2)
    viewer.page.keyboard.press("F1")
    time.sleep(2)
    dark = viewer.screenshot("mods-dynlight-dark")
    qol.con.run(f"item replace entity {p.name} weapon.mainhand with torch")
    wait(lambda: qol.con.test("state", "dynamic-lights")["lights"], "a fake light for the torch")
    light = qol.con.test("state", "dynamic-lights")["lights"][0]
    assert light["source"] == p.name and light["level"] == 14, light
    assert (light["x"], light["y"], light["z"]) == (X, GROUND + 1, Z), f"not at the holder's head: {light}"
    assert set(light["viewers"]) >= {p.name, viewer.name}, light
    time.sleep(2)
    lit = viewer.screenshot("mods-dynlight-lit")
    assert brightness(lit) > brightness(dark) * 1.5 + 10, f"the room didn't light up: {brightness(dark):.0f} -> {brightness(lit):.0f}"
    # it follows the holder
    qol.scene.tp(p.name, X + 3.5, GROUND, Z + 0.5)
    wait(lambda: qol.con.test("state", "dynamic-lights")["lights"][0]["x"] == X + 3, "the light moved with its holder")
    # put away: gone; dropped on the ground: the item shines
    qol.con.run(f"item replace entity {p.name} weapon.mainhand with air")
    wait(lambda: not qol.con.test("state", "dynamic-lights")["lights"], "no light once the torch is put away")
    qol.con.run(f"summon item {X - 2.5} {GROUND} {Z + 0.5} {{Item:{{id:\"minecraft:lantern\",count:1}},PickupDelay:32767}}")
    wait(lambda: any(l["source"] == "item" and l["level"] == 15 for l in qol.con.test("state", "dynamic-lights")["lights"]),
         "a dropped lantern shines")
    viewer.page.keyboard.press("F1")


def test_a_shader_pack_that_lights_your_own_hand_gets_no_second_light_from_us(qol, modder):
    """Complementary / Miniature light the holder's own torch (heldBlockLightValue); the client says so with its input
    report (smp-guard /input "handlight", set by SmpClouds), the gateway hands it to smp-polish, and the holder is
    left out of their own fake light: everyone else still gets it."""
    p = modder
    viewer = qol.player("smpalt")
    qol.con.test("reset", "dynamic-lights")
    qol.scene.tp(p.name, X + 0.5, GROUND, Z + 0.5)
    qol.scene.tp(viewer.name, X + 3.5, GROUND, Z + 0.5)
    p.g.js("() => { window.__smpHandLightTest = true; }")               # as if SmpClouds saw Complementary
    p.grab()
    p.page.keyboard.press("w")                                         # any input: the report goes out within ~5 s
    wait(lambda: p.name in qol.con.test("state", "handlight", "?")["handlight"], "the gateway passed the report on", 25)
    qol.con.run(f"item replace entity {p.name} weapon.mainhand with torch")
    wait(lambda: qol.con.test("state", "dynamic-lights")["lights"], "a fake light")
    light = qol.con.test("state", "dynamic-lights")["lights"][0]
    assert light["handLight"] and viewer.name in light["viewers"] and p.name not in light["viewers"], light
    p.g.js("() => { window.__smpHandLightTest = false; }")              # pack off again
    p.page.keyboard.press("s")
    wait(lambda: p.name in qol.con.test("state", "dynamic-lights")["lights"][0]["viewers"], "our light back for the holder", 25)
    qol.con.run(f"item replace entity {p.name} weapon.mainhand with air")


# ------------------------------------------------------------------ /help (owner 2026-12-10: themed like the server)
def test_help_is_in_the_brand_look_with_clickable_topics(qol):
    p = qol.player("smptester")
    p.close_any_screen()
    mark = qol.con.mark
    p.chat("/help")
    wait(lambda: any(l["key"] == "help-line" and l["plain"].startswith("/stats") for l in qol.con.logs("SMPHELP", mark)), "the index")
    logs = qol.con.logs("SMPHELP", mark)
    assert logs[0]["key"] == "help-header" and "smp.cuzzilla.fun" in logs[0]["plain"], logs[:2]
    assert any(l["plain"].startswith("/help features") for l in logs), [l["plain"] for l in logs]
    assert not any("Help: Index" in l["plain"] for l in logs)
    mark = qol.con.mark
    p.chat("/help features")
    wait(lambda: any(l["key"] == "help-topic-line" and l["plain"].lstrip("· ").startswith("/help survival") for l in qol.con.logs("SMPHELP", mark)),
         "the features index")
    head = [l for l in qol.con.logs("SMPHELP", mark) if l["key"] == "help-topic-header"]
    assert head and "</" not in head[0]["plain"] and "beyond vanilla" in head[0]["plain"], head
    mark2 = qol.con.mark
    p.chat("/help survival")
    wait(lambda: any(l["key"] == "help-topic-line" and "graves keep your things" in l["plain"] for l in qol.con.logs("SMPHELP", mark2)),
         "the survival page")
    assert any(l["key"] == "help-back" for l in qol.con.logs("SMPHELP", mark))
    p.page.keyboard.press("t")                                            # chat open: the lines are on screen
    time.sleep(1)
    p.screenshot("mods-help")
    p.page.keyboard.press("Escape")


# ------------------------------------------------------------------ armored elytra
def test_an_armored_elytra_combines_flies_and_splits_without_losing_anything(qol, modder):
    p = modder
    n = p.name
    qol.scene.clear_inv(n)
    qol.con.run(f"item replace entity {n} inventory.0 with netherite_ingot")
    qol.con.run(f"item replace entity {n} inventory.1 with diamond_chestplate[enchantments={{protection:4}},damage=30]")
    qol.con.run(f"item replace entity {n} inventory.2 with elytra[enchantments={{unbreaking:1,mending:1}},damage=100]")
    qol.scene.set(X + 2, GROUND, Z, "smithing_table")
    p.aim(X, GROUND, Z, at=(X + 2, GROUND, Z), stand_y=GROUND, dy=0.5)
    qol.con.test("hints", n)
    mark = qol.con.mark
    p.open_screen(p.use, name="SmithingScreen")
    # owner 12-22: the ingot's slot (vanilla's template slot) was missed: opening a smithing table with an elytra says how, once
    how = lambda: [m for m in qol.con.logs("SMPMSG", mark) if m["to"] == n and m["key"] == "hint-armored-elytra-how"]
    wait(lambda: how(), "the how-to hint", 5)
    for i in range(3):                                                   # shift-click: each goes to its own slot
        p.click(p.screen_xy(8 + i * 18, 84), shift=True)
        p.page.wait_for_timeout(250)
    p.page.wait_for_timeout(400)
    p.screenshot("armored-smithing")
    p.click(p.screen_xy(98, 48), shift=True)                             # the result
    wait(lambda: qol.con.logs("SMPARMORED", mark), "combined")
    p.close_screen()
    qol.con.run(f"item replace entity {n} inventory.20 with elytra")    # ... and only once, elytra in hand again
    p.open_screen(p.use, name="SmithingScreen")
    p.page.wait_for_timeout(800)
    p.close_screen()
    qol.con.run(f"item replace entity {n} inventory.20 with air")
    assert len(how()) == 1, how()
    slots = qol.con.inv(n)["slots"]
    assert [v["type"] for v in slots.values()] == ["diamond_chestplate"], slots   # one item; ingot + elytra used
    at = next(iter(slots))
    where = f"hotbar.{at}" if int(at) < 9 else f"inventory.{int(at) - 9}"
    qol.con.run(f"item replace entity {n} armor.chest from entity {n} {where}")
    qol.con.run(f"item replace entity {n} {where} with air")
    st = qol.con.test("state", "armored", n)
    assert st["armored"] and st["canGlide"] and st["wingsDamage"] == 100 and st["chestDamage"] == 30, st
    # it flies, and flying wears the wings, not the plate
    qol.con.run(f"effect give {n} resistance 60 4 true")
    qol.scene.tp(n, X + 0.5, GROUND + 60, Z + 0.5)
    p.grab()
    p.page.wait_for_timeout(400)
    for _ in range(6):
        p.page.keyboard.down("Space")
        p.page.wait_for_timeout(200)
        p.page.keyboard.up("Space")
        p.page.wait_for_timeout(100)
        if qol.con.test("state", "armored", n)["gliding"]:
            break
    assert qol.con.test("state", "armored", n)["gliding"], "not gliding"
    p.page.keyboard.press("F5")
    p.page.wait_for_timeout(700)
    p.screenshot("armored-gliding")
    p.page.keyboard.press("F5")
    p.page.keyboard.press("F5")
    wait(lambda: qol.con.test("state", "armored", n)["wingsDamage"] > 100, "the wings wear", 15)
    worn = qol.con.test("state", "armored", n)
    assert worn["chestDamage"] == 30, worn
    # apart again at a grindstone: too few levels does nothing, then both come back as they were
    qol.scene.set(X + 2, GROUND, Z, "grindstone[face=floor]")
    qol.scene.tp(n, X + 0.5, GROUND, Z + 0.5)
    p.page.wait_for_timeout(1500)                                        # landed, standing again
    p.aim(X, GROUND, Z, at=(X + 2, GROUND, Z), stand_y=GROUND, dy=0.4)
    qol.con.run(f"item replace entity {n} inventory.0 from entity {n} armor.chest")
    qol.con.run(f"item replace entity {n} armor.chest with air")
    worn = worn["wingsDamage"]
    qol.con.run(f"xp set {n} 0 points")
    qol.con.run(f"xp set {n} 2 levels")
    mark = qol.con.mark
    p.open_screen(p.use, name="GrindstoneScreen")
    p.click(p.screen_xy(8, 84), shift=True)
    p.page.wait_for_timeout(500)
    p.click(p.screen_xy(129, 34))
    wait(lambda: any(m["key"] == "armored-elytra-levels" for m in qol.con.logs("SMPMSG", mark)), "too few levels")
    assert not qol.con.logs("SMPARMORED", mark)
    qol.con.run(f"xp set {n} 7 levels")
    p.page.wait_for_timeout(300)
    p.click(p.screen_xy(129, 34))
    wait(lambda: qol.con.logs("SMPARMORED", mark), "split")
    p.close_screen()
    items = {v["type"]: v["components"] for v in qol.con.inv(n)["slots"].values()}
    assert set(items) == {"diamond_chestplate", "elytra"}, items
    assert "protection" in items["diamond_chestplate"] and "glider" not in items["diamond_chestplate"], items
    assert "smp:winged" not in items["diamond_chestplate"] and "inside" not in items["diamond_chestplate"], items
    assert "unbreaking" in items["elytra"] and "mending" in items["elytra"], items
    assert re.search(rf"damage\W+{worn}\b|damage\W+{worn + 1}\b", items["elytra"]), items["elytra"]
    qol.scene.set(X + 2, GROUND, Z, "air")
    qol.scene.clear_inv(n)


def test_an_armored_elytra_keeps_its_wings_when_moved_in_creative_on_the_test_plot(qol, modder):
    """Owner 12-22: in creative on the test plot the glide stopped mid-air. The creative client sends every moved item
    back as a new copy, and the test plot's clean-up rebuilt it as a plain chestplate (wings gone). An item the server
    really had a moment ago now keeps its data; a made-up one is still cleaned."""
    from qol_fixtures import WORLD
    p = modder
    n = p.name
    qol.scene.clear_inv(n)
    qol.con.run(f"item replace entity {n} inventory.0 with netherite_ingot")
    qol.con.run(f"item replace entity {n} inventory.1 with iron_chestplate")
    qol.con.run(f"item replace entity {n} inventory.2 with elytra")
    qol.scene.set(X + 2, GROUND, Z, "smithing_table")
    p.aim(X, GROUND, Z, at=(X + 2, GROUND, Z), stand_y=GROUND, dy=0.5)
    mark = qol.con.mark
    p.open_screen(p.use, name="SmithingScreen")
    for i in range(3):
        p.click(p.screen_xy(8 + i * 18, 84), shift=True)
        p.page.wait_for_timeout(250)
    p.page.wait_for_timeout(400)
    p.click(p.screen_xy(98, 48), shift=True)
    wait(lambda: qol.con.logs("SMPARMORED", mark), "combined")
    p.close_screen()
    qol.scene.set(X + 2, GROUND, Z, "air")
    at = int(next(iter(qol.con.inv(n)["slots"])))
    where = f"hotbar.{at}" if at < 9 else f"inventory.{at - 9}"
    qol.con.run(f"item replace entity {n} hotbar.0 from entity {n} {where}")
    if where != "hotbar.0":
        qol.con.run(f"item replace entity {n} {where} with air")
    qol.con.test("state", "test-guard", WORLD)
    qol.con.run(f"gamemode creative {n}")
    try:
        p.page.wait_for_timeout(500)
        p.open_screen(lambda: p.key("e"), name="CreativeModeInventoryScreen")
        p.page.wait_for_timeout(500)
        hot = lambda i: p.screen_xy(9 + i * 18, 112, w=195, h=136)        # the hotbar row, shown on every tab
        p.click(hot(0))                                                    # pick it up ...
        p.page.wait_for_timeout(400)
        p.click(hot(1))                                                    # ... and put it down: a creative copy each time
        p.page.wait_for_timeout(600)
        p.close_screen()
        slots = qol.con.inv(n)["slots"]
        assert list(slots) == ["1"], slots
        qol.con.run(f"item replace entity {n} armor.chest from entity {n} hotbar.1")
        qol.con.run(f"item replace entity {n} hotbar.1 with air")
        st = qol.con.test("state", "armored", n)
        assert st["armored"] and st["canGlide"], st                       # the wings are still inside
        # (a made-up item, never in this inventory, is still cleaned: RecentlyHeldTest; a browser can't forge one)
    finally:
        p.close_any_screen()
        qol.con.test("reset", "test-guard")
        qol.con.run(f"gamemode survival {n}")
        qol.scene.clear_inv(n)
