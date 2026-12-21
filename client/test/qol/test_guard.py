"""Season guard (anti-lag / anti-nuisance) + lag watchdog in the survival QoL world, with a real browser player.

Limits are scaled down through config overrides so each case is quick; the shipped limits are checked in
test_configs.py (far looser than the test plot's). Each refusal must also leave an owner note (SMPGUARD log line =
what goes to the bot's /event as type "admin"; the bot side is unit-tested in bot/tests).
"""
import re
import time

import pytest

from qol_fixtures import GROUND, WORLD

X, Z = 640, 0          # chunk (40, 0): x 640..655, z 0..15
ME = "smptester"


@pytest.fixture
def me(qol):
    p = qol.player(ME)
    p.close_any_screen()
    qol.scene.clear_area(X + 8, Z + 8, r=12)
    qol.scene.clear_inv(ME)
    qol.con.run(f"gamemode survival {ME}")
    qol.con.test("reset", "guard")
    qol.con.test("reset", "lag")
    yield p
    p.close_any_screen()


def notes(qol, mark, kind):
    return [l for l in qol.con.logs("SMPGUARD", mark) if l.get("kind") == kind]


def wait_note(qol, mark, kind, timeout=20):
    deadline = time.time() + timeout
    while time.time() < deadline:
        got = notes(qol, mark, kind)
        if got:
            return got
        time.sleep(0.4)
    raise AssertionError(f"no {kind} note; got {qol.con.logs('SMPGUARD', mark)}")


def count(qol, selector):
    m = qol.con.run(f"execute if entity {selector}", expect=r"Test (?:passed\. Count: (\d+)|failed)")
    return int(m.group(1)) if m.group(1) else 0


def keys(qol, mark):
    return [m["key"] for m in qol.con.logs("SMPMSG", mark) if m["to"] == ME]


CHUNK = f"x={X},y={GROUND - 2},z={Z},dx=15,dy=20,dz=15"


def test_breeding_is_refused_in_a_full_chunk(qol, me):
    with qol.override({"season-guard.animals-per-chunk": 4}):
        for i in range(4):
            qol.con.run(f"summon cow {X + 12}.5 {GROUND} {Z + 4 + i * 2}.5 {{NoAI:1b}}")
        # a 1×2 pen with two adult cows
        qol.scene.fill(X + 3, GROUND, Z + 3, X + 6, GROUND, Z + 5, "oak_fence")
        qol.scene.fill(X + 4, GROUND, Z + 4, X + 5, GROUND, Z + 4, "air")
        qol.con.run(f"summon cow {X + 4}.5 {GROUND} {Z + 4}.5")
        qol.con.run(f"summon cow {X + 5}.5 {GROUND} {Z + 4}.5")
        assert count(qol, f"@e[type=cow,{CHUNK}]") == 6
        qol.scene.give(ME, "wheat", 4)
        mark = qol.con.mark
        for cx in (X + 4, X + 5):
            me.aim(cx, GROUND, Z + 2, at=(cx, GROUND, Z + 4), dy=0.7)
            me.use()
            time.sleep(0.3)
        wait_note(qol, mark, "farm")
        time.sleep(3)
        assert count(qol, f"@e[type=cow,{CHUNK}]") == 6, "a calf was born in a full chunk"
        assert "guard-farm-full" in keys(qol, mark)
        qol.brand.assert_ok([m for m in qol.con.logs("SMPMSG", mark) if m["key"].startswith("guard")])


def test_entity_cap_per_chunk(qol, me):
    items = ["stone", "dirt", "oak_log", "sand", "gravel", "cobblestone", "glass", "andesite", "diorite", "granite",
             "clay_ball", "stick", "flint", "coal", "bone"]
    with qol.override({"season-guard.entity-caps.item": 10}):
        mark = qol.con.mark
        for it in items:
            qol.con.run(f"summon item {X + 8}.5 {GROUND} {Z + 8}.5 {{Item:{{id:\"minecraft:{it}\",count:1}},PickupDelay:32767}}")
        time.sleep(0.5)
        n = count(qol, f"@e[type=item,{CHUNK}]")
        assert 1 <= n <= 10, n                    # never over the cap (15 summoned)
        assert len(notes(qol, mark, "cap-item")) == 1, "one owner note per kind and chunk, not one per refusal"
    qol.con.run(f"kill @e[type=item,{CHUNK}]")


def build_line(qol, x, z, n=14):
    qol.scene.fill(x, GROUND, z, x + n, GROUND, z, "redstone_wire")


def test_a_runaway_clock_is_paused_but_a_slow_one_is_not(qol, me):
    limits = {"season-guard.redstone.score-per-second": 40, "season-guard.redstone.sustain-seconds": 3,
              "season-guard.redstone.burst": 100000}
    with qol.override(limits):
        # slow, "normal" machine in the next chunk east: a lever-ish toggle every 2 s on a 15-dust line
        nx = X + 16
        qol.scene.clear_area(nx + 8, Z + 8, r=8)
        build_line(qol, nx + 1, Z + 8)
        # runaway machine: two observers watching each other (A faces east = watches B, B faces west = watches A);
        # B's output (its east side) drives a dust line. Placing B is the change A sees: the pair starts ticking.
        qol.scene.fill(X + 4, GROUND, Z + 10, X + 15, GROUND, Z + 10, "redstone_wire")
        mark = qol.con.mark
        qol.scene.set(X + 2, GROUND, Z + 10, "observer[facing=east]")
        qol.scene.set(X + 3, GROUND, Z + 10, "observer[facing=west]")
        me.aim(X + 8, GROUND, Z + 4, at=(X + 8, GROUND, Z + 10))
        t0 = time.time()
        on = False
        while time.time() - t0 < 15:
            on = not on
            qol.scene.set(nx + 1, GROUND, Z + 9, "redstone_block" if on else "air")
            time.sleep(3)
        got = wait_note(qol, mark, "redstone", timeout=5)
        assert all(f"{X + 8} " in g["text"] for g in got), f"only the runaway chunk: {got}"
        assert "guard-redstone" in keys(qol, mark)


def test_one_living_wither_per_player(qol, me):
    before = qol.con.run("difficulty", expect=r"The difficulty is (\w+)").group(1).lower()
    qol.con.run("difficulty easy")
    qol.con.run("gamerule mob_griefing false")         # a wither's skulls must not blow up the second T
    qol.con.run(f"gamemode creative {ME}")
    try:
        qol.scene.give(ME, "wither_skeleton_skull", 6)

        def build(x):
            qol.scene.fill(x - 1, GROUND - 1, Z + 10, x + 1, GROUND + 4, Z + 10, "air")
            qol.scene.set(x, GROUND, Z + 10, "soul_sand")
            qol.scene.fill(x - 1, GROUND + 1, Z + 10, x + 1, GROUND + 1, Z + 10, "soul_sand")
            for sx in (x - 1, x + 1, x):                           # the middle skull last completes it
                for _ in range(3):                                 # under load a click can miss: check, retry
                    mark = qol.con.mark
                    me.aim(sx, GROUND + 3, Z + 7, at=(sx, GROUND + 1, Z + 10), stand_y=GROUND + 3, dy=0.95)
                    me.use()
                    time.sleep(0.5)
                    if sx != x:
                        placed = "skull" in qol.con.block(sx, GROUND + 2, Z + 10)["type"]
                    else:                                          # completed: the T vanishes (wither) or is refused
                        placed = (qol.con.block(x, GROUND, Z + 10)["type"] != "soul_sand"
                                  or notes(qol, mark, "wither"))
                    if placed:
                        break

        qol.scene.fill(X, GROUND + 2, Z + 7, X + 12, GROUND + 2, Z + 7, "glass")     # a ledge to stand on
        mark = qol.con.mark
        build(X + 3)
        time.sleep(1)
        assert count(qol, f"@e[type=wither,{CHUNK}]") == 1, qol.con.logs("SMPGUARD", mark)
        qol.con.run(f"data merge entity @e[type=wither,limit=1,{CHUNK}] {{NoAI:1b}}")   # stays put, attacks nothing
        build(X + 9)
        wait_note(qol, mark, "wither")
        time.sleep(1)
        assert count(qol, f"@e[type=wither,{CHUNK}]") == 1, "a second wither"
        assert "guard-wither" in keys(qol, mark)
    finally:
        qol.con.run("kill @e[type=wither]")
        qol.con.run(f"difficulty {before}")             # peaceful would refill hunger and break later tests
        qol.con.run("gamerule mob_griefing true")
        qol.con.run(f"gamemode survival {ME}")


def test_chat_flood_is_slowed(qol, me):
    with qol.override({"season-guard.chat.messages": 3, "season-guard.chat.per-seconds": 20}):
        mark = qol.con.mark
        for i in range(6):
            me.chat(f"flood {i}")
        time.sleep(1)
        assert len(notes(qol, mark, "chat")) >= 2
        assert "guard-chat" in keys(qol, mark)


def test_an_oversized_book_is_not_saved(qol, me):
    pages = ",".join(['"' + "x" * 50 + '"'] * 60)
    qol.scene.give(ME, f"writable_book[writable_book_content={{pages:[{pages}]}}]")
    mark = qol.con.mark
    me.grab()
    me.use()                                  # open the book (held in the hand)
    time.sleep(1.5)
    me.page.keyboard.type("y")
    time.sleep(0.3)
    # "Done" (BookEditScreen: width/2 + 2, y 196, 98×20 in GUI pixels) sends the book
    _, _, gw, _ = me.gui()
    me.click(me.gui_xy(gw / 2 + 2 + 49, 196 + 10))
    wait_note(qol, mark, "book")
    assert "guard-text" in keys(qol, mark)


def test_lag_watch_lowers_and_restores_the_view_distance_and_tells_the_owner(qol, me):
    fast = {"lag-watch.alert-seconds": 5, "lag-watch.lower-seconds": 5, "lag-watch.raise-seconds": 5,
            "lag-watch.min-view": 2}
    with qol.override(fast):
        base = qol.con.test("state", "lag")["worlds"][WORLD]
        mark = qol.con.mark
        qol.con.test("state", "lag-feed", 70)
        deadline = time.time() + 60
        while qol.con.test("state", "lag")["worlds"][WORLD] > 2:
            assert time.time() < deadline, qol.con.test("state", "lag")
            time.sleep(2)
        lag = wait_note(qol, mark, "lag")
        assert re.search(r"70 ms/tick.*busiest chunk: \d+ entities", lag[0]["text"]), lag
        views = [l for l in qol.con.logs("SMPGUARD", mark) if l.get("kind") == "view"]
        assert all(v["from"] - v["to"] == 1 for v in views), "one step at a time"
        qol.con.test("state", "lag-feed", 10)
        deadline = time.time() + 90
        while qol.con.test("state", "lag")["worlds"][WORLD] < base:
            assert time.time() < deadline, qol.con.test("state", "lag")
            time.sleep(2)
        qol.con.test("state", "lag-feed", "off")
