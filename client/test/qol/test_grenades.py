"""Grenades (smp-polish Grenades): right-click throws; a frag hurts what it can see and never breaks a block, a flashbang
whites out the screen of a player looking at it, and the Gunsmith's Bench makes them. Real throws in real browsers.
"""
import time

from qol_fixtures import GROUND, PLAYERS

A, B = PLAYERS[0][1], PLAYERS[1][1]
X, Z = 680, 400


def wait_for(cond, what, timeout=10):
    deadline = time.time() + timeout
    while not (v := cond()):
        assert time.time() < deadline, what
        time.sleep(0.2)
    return v


def events(qol, mark, kind):
    return [l for l in qol.con.logs("SMPGRENADE", mark) if l["event"] == kind]


def test_frag_hurts_but_never_breaks_blocks(qol):
    a = qol.player(A)
    a.close_any_screen()
    qol.scene.clear_area(X, Z, r=10)
    qol.scene.clear_inv(A)
    qol.con.run(f"gamemode survival {A}")
    qol.scene.fill(X + 4, GROUND - 1, Z - 2, X + 8, GROUND - 1, Z + 2, "glass")      # a floor that breaks easily
    qol.scene.fill(X + 8, GROUND, Z - 2, X + 8, GROUND + 2, Z + 2, "glass")          # and a wall behind
    qol.con.run(f"summon husk {X + 6} {GROUND} {Z} {{NoAI:1b,PersistenceRequired:1b,Health:20f}}")
    qol.con.test("state", "grenade-give", f"{A} frag 2")
    a.key("1")
    a.aim(X, GROUND, Z, at=(X + 5, GROUND - 1, Z), stand_y=GROUND, dy=1.0)           # a short lob to its feet
    mark = qol.con.mark
    a.use()
    wait_for(lambda: events(qol, mark, "thrown"), "thrown")
    wait_for(lambda: events(qol, mark, "landed"), "it lands", 4)
    from PIL import Image
    best = 0
    for i in range(8):                                    # it blinks: a few frames ~0.15 s apart catch a lit one
        im = Image.open(a.screenshot("grenade-frag-landed" if i == 0 else "grenade-frag-blink")).convert("RGB")
        w, h = im.size
        red = sum(1 for x in range(w // 4, 3 * w // 4) for y in range(h // 4, 3 * h // 4)
                  if (c := im.getpixel((x, y)))[0] > 190 and c[1] < 90 and c[2] < 90)
        best = max(best, red)
        if best >= 12:
            break
        a.page.wait_for_timeout(150)
    assert best >= 12, "a live frag on the ground shows its red marker light"
    boom = wait_for(lambda: events(qol, mark, "frag"), "it goes off after its fuse", 8)[0]
    assert boom["hit"] >= 1, boom
    for x in range(X + 4, X + 9):
        assert qol.con.block(x, GROUND - 1, Z)["type"] == "glass", "the floor is untouched"
    assert qol.con.block(X + 8, GROUND + 1, Z)["type"] == "glass", "the wall is untouched"
    qol.con.run(f"kill @e[type=husk,x={X + 6},y={GROUND},z={Z},distance=..4]")


def test_flashbang_whites_out_whoever_looks_at_it(qol):
    a, b = qol.player(A), qol.player(B)
    for p in (a, b):
        p.close_any_screen()
    qol.scene.clear_area(X, Z, r=10)
    qol.scene.clear_inv(A)
    qol.con.run(f"gamemode survival {B}")
    qol.scene.tp(B, X + 8.5, GROUND, Z + 0.5, facing=(X, GROUND + 1, Z + 0.5))      # B looks back toward A
    from PIL import Image, ImageStat
    brightness = lambda: ImageStat.Stat(Image.open(b.screenshot("grenade-flash-before")).convert("L")).mean[0]
    # a freshly booted player hot-loads the gun pack (the dark reload screen) first: wait until they see the world
    deadline = time.time() + 90
    while brightness() < 70:
        assert time.time() < deadline, "B never got past the pack reload"
        b.page.wait_for_timeout(1000)
    qol.con.test("state", "grenade-give", f"{A} flash 1")
    a.key("1")
    a.aim(X, GROUND, Z, at=(X + 4, GROUND - 1, Z), stand_y=GROUND, dy=1.0)
    mark = qol.con.mark
    a.use()
    flash = wait_for(lambda: events(qol, mark, "flash"), "the flash goes off", 6)[0]
    b.page.wait_for_timeout(250)
    shot = b.screenshot("grenade-flash-victim")
    assert flash["hit"] >= 1, flash
    assert ImageStat.Stat(Image.open(shot).convert("L")).mean[0] > 200, "B's screen is white"


def test_the_bench_makes_grenades(qol):
    a = qol.player(A)
    a.close_any_screen()
    qol.scene.clear_area(X, Z, r=6)
    qol.scene.clear_inv(A)
    qol.con.test("state", "gun-bench-at", f"{X} {GROUND} {Z + 2}")   # the Gunsmith's Bench block
    qol.scene.give(A, "iron_ingot", 2)
    qol.scene.give(A, "gunpowder", 4)
    qol.scene.give(A, "copper_ingot", 1)
    a.aim(X, GROUND, Z, at=(X, GROUND, Z + 2), stand_y=GROUND, dy=0.5)
    mark = qol.con.mark
    a.open_screen(a.use)
    a.click(a.screen_xy(8 + (51 % 9) * 18, 18 + (51 // 9) * 18, h=222))             # frag: 51, flash 52, smoke 53
    wait_for(lambda: [l for l in qol.con.logs("SMPGUNSMITH", mark) if l.get("item") == "grenade:frag"], "a frag made")
    a.close_screen()
    slots = list(qol.con.inv(A)["slots"].values())
    assert [v["type"] for v in slots] == ["firework_star"] and "grenade_frag" in slots[0]["components"], slots
