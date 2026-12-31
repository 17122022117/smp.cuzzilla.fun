"""1v1 duels on the KitPvP arena (docs/KITPVP-PLAN.md § Duels), on the real server with real browsers: asking by clicking, the pit,
best of 3, watching from the rim, leaving, both down at once, the server dying in the middle. Rules of a round: DuelTest.
"""
import os
import time

import pytest

from conftest import Game
from qol_fixtures import KITPVP_FIXTURE, KITPVP_PLAYERS, PLAYERS, VIEW, Driver
from qol.test_kitpvp import FIGHTER, RIVAL, WORLD, arena, fighters, give_kit, me, put, spawn, state, wait_for  # noqa: F401 (fixtures)

pytestmark = pytest.mark.skipif(not KITPVP_FIXTURE.is_dir(), reason="no KitPvP fixture (the owner's map, not in the repo)")
THIRD_ID, THIRD = PLAYERS[2]


def duel(arena):  # noqa: F811
    return arena.test("state", "duel")


def events(arena, since, what=None):  # noqa: F811
    return [e for e in arena.logs("SMPDUEL", since) if what is None or e["event"] == what]


def said(arena, since, key, to=None):  # noqa: F811
    return [m for m in arena.logs("SMPMSG", since) if m["key"].startswith(key) and (to is None or m["to"] == to)]


def things(arena, name):  # noqa: F811
    """What somebody carries, without the "watch" eye that comes and goes with a duel."""
    return {k: v for k, v in arena.inv(name)["slots"].items() if v["type"] != "ender_eye"}


def stocked(arena, d, slot):  # noqa: F811
    """A kit with odd counts and worn things in it, still in the spawn: what they must get back to the last arrow."""
    if not me(arena, d.name)["kit"]:
        x, y, z = spawn(arena)
        d.grab()
        look(arena, d.name, (x, y, z - (3 if d.name == FIGHTER else 5)), 180)    # nobody in front: the compass, not a duel
        give_kit(arena, d, slot)
    for c in (f"give {d.name} minecraft:golden_apple 7", f"give {d.name} minecraft:arrow 13",
              f"item replace entity {d.name} weapon.offhand with minecraft:shield[damage=37]",
              f"item replace entity {d.name} hotbar.0 with minecraft:iron_sword[damage=21]"):
        arena.run(c)
    wait_for(lambda: arena.inv(d.name)["slots"].get("0", {}).get("damage") == 21, "stocked", 5)
    have = things(arena, d.name)
    for _ in range(10):                                                   # our combat plugin puts its marks on new swords and shields a moment later
        time.sleep(0.7)
        have, before = things(arena, d.name), have
        if have == before:
            break
    assert sum(v["amount"] for v in have.values() if v["type"] == "arrow") >= 13 and any(v.get("damage") == 37 for v in have.values())
    return have


@pytest.fixture(autouse=True)
def nothing_left_over(arena, fighters):  # noqa: F811
    """A screen or a question from the test before (a failed one) must not decide this one."""
    for d in fighters.values():
        d.close_any_screen()
    arena.clock(31)


def look(arena, name, at, yaw, pitch=0):  # noqa: F811
    """Exact angles (`tp ... facing` aims from the feet: over the other's head)."""
    for _ in range(4):                                                    # capturing the mouse can still turn a fresh browser's view
        arena.run(f"tp {name} {at[0]} {at[1]} {at[2]} {yaw} {pitch}")
        time.sleep(0.6)
        p = arena.player(name)
        if abs((p["yaw"] - yaw + 180) % 360 - 180) < 2 and abs(p["pitch"] - pitch) < 2:
            return
    raise AssertionError(f"{name} doesn't look where told: {p['yaw']} {p['pitch']}")


def side_by_side(arena, fighters):  # noqa: F811
    x, y, z = spawn(arena)
    for d in fighters.values():
        d.grab()                                                          # first: grabbing the mouse can turn the view
    look(arena, FIGHTER, (x - 1, y, z), -90)
    look(arena, RIVAL, (x + 1, y, z), 90)


def ask(arena, d, slot=0):  # noqa: F811
    """Right-click the player in front of them, click a kit: real input."""
    since = arena.mark
    d.grab()
    d.page.wait_for_timeout(200)
    d.open_screen(d.use)
    d.click(d.container_slot_xy(1, slot))
    wait_for(lambda: events(arena, since, "ask"), "the question", 10)


def begin(arena, fighters, slot=0):  # noqa: F811
    side_by_side(arena, fighters)
    ask(arena, fighters[FIGHTER], slot)
    fighters[RIVAL].grab()
    fighters[RIVAL].use()
    wait_for(lambda: duel(arena)["running"], "the yes", 10)


def fight(arena):  # noqa: F811
    wait_for(lambda: duel(arena).get("phase") == "FIGHT", "the round starts", 20)


def down(arena, who, by):  # noqa: F811
    arena.run(f"damage {who} 1000 minecraft:player_attack by {by}")


def over(arena):  # noqa: F811
    wait_for(lambda: not duel(arena)["running"], "everybody back up", 20)


def test_the_pit_is_there_and_nobody_sees_it(arena, fighters):  # noqa: F811
    x, y, z = (int(v) for v in duel(arena)["pit"].split())
    assert y < 0 and arena.block(x, y, z, world=WORLD)["type"] == "gold_block"
    assert all(arena.block(x + dx, 0, z, world=WORLD)["type"] == "bedrock" for dx in (-16, 0, 16)), "the arena's bedrock lies over it"


def test_the_compass_is_for_kits_also_when_you_stand_inside_somebody(arena, fighters):  # noqa: F811
    """Everybody arrives on one spot: the first right-click there must open the kit menu, not a duel with whoever is there (12-30)."""
    x, y, z = spawn(arena)
    d = fighters[FIGHTER]
    d.grab()
    look(arena, RIVAL, (x, y, z), 0)
    look(arena, FIGHTER, (x, y, z), 0)
    since = arena.mark
    give_kit(arena, d, 0)
    assert me(arena, FIGHTER)["kit"] == "warrior" and not events(arena, since, "ask")
    d.use()                                                               # nor the sword: the owner's old rule, the kit is locked in
    assert arena.player(FIGHTER)["open"] != "CHEST"
    d.chat("/spawn")
    wait_for(lambda: not me(arena, FIGHTER)["kit"], "no kit again", 10)


def test_ask_accept_and_best_of_three(arena, fighters):  # noqa: F811
    stocked(arena, fighters[FIGHTER], 2)                                  # a tank who hasn't left the spawn yet
    side_by_side(arena, fighters)
    had = {n: things(arena, n) for n in (FIGHTER, RIVAL)}
    before = {n: me(arena, n) for n in (FIGHTER, RIVAL)}
    at = {n: arena.player(n) for n in (FIGHTER, RIVAL)}
    since = arena.mark
    ask(arena, fighters[FIGHTER], 1)                                      # archer for both
    assert said(arena, since, "duel-ask", RIVAL) and "archer" in said(arena, since, "duel-ask", RIVAL)[0]["plain"]
    fighters[RIVAL].grab()
    fighters[RIVAL].use()                                                 # right-click back = yes, no menu in between
    wait_for(lambda: duel(arena)["running"], "the yes", 10)
    for n in (FIGHTER, RIVAL):
        assert arena.player(n)["y"] < 0 and arena.inv(n)["slots"]["0"]["type"] == "bow"
    # held in place until it starts, and no blow counts yet
    x0 = arena.player(FIGHTER)["x"]
    down(arena, RIVAL, FIGHTER)
    fighters[FIGHTER].walk("w", 800)
    assert abs(arena.player(FIGHTER)["x"] - x0) < 0.5 and duel(arena)["phase"] == "READY" and duel(arena)["wins"] == {FIGHTER: 0, RIVAL: 0}
    fight(arena)
    fighters[FIGHTER].walk("w", 800)
    assert arena.player(FIGHTER)["x"] - x0 > 1, "the way is free now"
    down(arena, RIVAL, FIGHTER)
    wait_for(lambda: duel(arena)["wins"][FIGHTER] == 1, "1:0")
    assert not arena.player(RIVAL)["dead"], "nobody dies in the pit"
    down(arena, FIGHTER, RIVAL)                                           # in the break: nothing
    time.sleep(0.3)
    assert duel(arena)["wins"] == {FIGHTER: 1, RIVAL: 0}
    fight(arena)
    assert arena.player(RIVAL)["health"] == 20 and duel(arena)["round"] == 2
    down(arena, FIGHTER, RIVAL)
    wait_for(lambda: duel(arena)["wins"][RIVAL] == 1, "1:1")
    fight(arena)
    down(arena, RIVAL, FIGHTER)
    over(arena)
    assert events(arena, since, "result")[-1]["winner"] == FIGHTER
    assert said(arena, since, "duel-result")
    for n in (FIGHTER, RIVAL):
        assert things(arena, n) == had[n], f"{n} got something else back"
        now, p = me(arena, n), arena.player(n)
        assert {k: now[k] for k in ("kit", "kills", "deaths", "streak")} == {k: before[n][k] for k in ("kit", "kills", "deaths", "streak")}
        assert abs(p["x"] - at[n]["x"]) < 0.1 and abs(p["z"] - at[n]["z"]) < 0.1 and p["y"] == at[n]["y"], "back where they stood"
    import json
    rows = {p["name"]: p for p in json.loads(arena.test("state", "stats-export", "now")["json"])["players"]}
    assert rows[FIGHTER]["duelWins"] == 1 and rows[RIVAL].get("duelWins", 0) == 0


def test_a_real_hit_counts_down_there(arena, fighters):  # noqa: F811
    begin(arena, fighters)                                                # warrior
    fight(arena)
    x, y, z = (int(v) for v in duel(arena)["pit"].split())
    put(arena, RIVAL, (x + 2.5, y + 1, z + 0.5))
    fighters[FIGHTER].grab()
    look(arena, FIGHTER, (x + 0.5, y + 1, z + 0.5), -90, 12)
    fighters[FIGHTER].attack_hold(200)
    wait_for(lambda: arena.player(RIVAL)["health"] < 20, "the sword hurt them", 5)
    # both go down in one tick: nobody's point, played again
    since = arena.mark
    arena.run("execute as @a run damage @s 1000 minecraft:player_attack")
    wait_for(lambda: events(arena, since, "NEXT_ROUND"), "the next round", 10)
    assert len(events(arena, since, "down")) == 2 and duel(arena)["wins"] == {FIGHTER: 0, RIVAL: 0}
    # giving up takes two /spawn
    fight(arena)
    fighters[FIGHTER].chat("/spawn")
    assert duel(arena)["running"] and said(arena, since, "duel-give-up", FIGHTER)
    fighters[FIGHTER].chat("/spawn")
    over(arena)
    r = events(arena, since, "result")[-1]
    assert r["winner"] == RIVAL and r["left"] and r["counts"], "a round was fought: giving up now counts"


def test_the_time_runs_out(arena, fighters):  # noqa: F811
    begin(arena, fighters)
    fight(arena)
    arena.run(f"damage {FIGHTER} 6 minecraft:magic")
    wait_for(lambda: arena.player(FIGHTER)["health"] < 20, "hurt", 5)
    since = arena.mark
    arena.clock(125)
    wait_for(lambda: events(arena, since, "ROUND_OVER"), "time up", 5)
    assert duel(arena)["wins"] == {FIGHTER: 0, RIVAL: 1}
    fighters[FIGHTER].chat("/spawn")
    fighters[FIGHTER].chat("/spawn")
    over(arena)


def test_a_third_one_watches_and_cannot_meddle(qol, arena, fighters):  # noqa: F811
    ctx = qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]})
    ctx.add_cookies([qol.stack.cookie(THIRD_ID)])
    try:
        g = Game(ctx.new_page(), qol.stack.base)
        g.open("/kitpvp/")
        g.wait_until(lambda: g.in_world, "the third one in the arena", 240000)
        t = Driver(g, THIRD, arena)
        g.page.wait_for_timeout(2500)
        x, y, z = spawn(arena)
        since = arena.mark
        side_by_side(arena, fighters)
        t.grab()
        look(arena, THIRD, (x - 1, y, z - 2), 0)
        t.screenshot("kitpvp-duel-third")
        ask(arena, t)                                                     # their own question, still open when the other two begin
        begin(arena, fighters, 4)                                         # maces: the ones that could fly out
        assert said(arena, since, "duel-busy", THIRD), "the open question isn't dropped without a word"
        had = things(arena, THIRD)
        assert arena.inv(THIRD)["slots"]["8"]["type"] == "ender_eye"
        t.grab()
        t.page.keyboard.press("9")
        t.page.wait_for_timeout(200)
        t.use()
        wait_for(lambda: THIRD in duel(arena)["saved"], "on the rim", 10)
        x, y, z = (int(v) for v in duel(arena)["pit"].split())
        assert arena.player(THIRD)["y"] == y + 5
        t.page.wait_for_timeout(1500)
        t.screenshot("kitpvp-duel-rim")
        fight(arena)
        t.walk("w", 1500)                                                 # against the wall nobody sees
        p = arena.player(THIRD)
        assert p["y"] == y + 5, "fell into the pit"
        health = arena.player(FIGHTER)["health"]
        arena.run(f"damage {FIGHTER} 5 minecraft:player_attack by {THIRD}")
        arena.run(f"damage {THIRD} 5 minecraft:player_attack by {FIGHTER}")
        time.sleep(0.5)
        assert arena.player(FIGHTER)["health"] == health and arena.player(THIRD)["health"] == 20
        # instead of their own numbers: both names' hearts and the rounds
        arena.run(f"damage {FIGHTER} 7 minecraft:magic")
        wait_for(lambda: duel(arena)["boards"] == {THIRD: "6.5 ❤ | 10 ❤ | 0 : 0"}, f"the watcher's sidebar {duel(arena)['boards']}", 5)
        # right-click: through the first fighter's eyes; nobody sees or meets the watcher there; sneak = back on the rim
        t.grab()
        t.page.keyboard.press("1")
        t.page.wait_for_timeout(200)
        t.use()
        wait_for(lambda: duel(arena)["eyes"] == {THIRD: FIGHTER}, "through their eyes", 5)
        fighters[FIGHTER].walk("w", 500)
        t.page.wait_for_timeout(1500)
        t.screenshot("kitpvp-duel-eyes")
        a, p = arena.player(FIGHTER), arena.player(THIRD)
        assert abs(a["x"] - p["x"]) < 1.5 and abs(a["z"] - p["z"]) < 1.5, f"the camera isn't with the fighter: {a} {p}"
        t.page.keyboard.down("Shift")
        t.page.wait_for_timeout(300)
        t.page.keyboard.up("Shift")
        wait_for(lambda: not duel(arena)["eyes"], "sneak ends it", 5)
        t.page.wait_for_timeout(500)
        p = arena.player(THIRD)
        assert p["y"] == y + 5 and THIRD in duel(arena)["saved"], f"back on the rim: {p}"
        t.page.keyboard.press("2")
        t.page.wait_for_timeout(200)
        t.use()
        wait_for(lambda: duel(arena)["eyes"] == {THIRD: RIVAL}, "the other one's eyes", 5)
        t.page.keyboard.down("Shift")
        t.page.wait_for_timeout(300)
        t.page.keyboard.up("Shift")
        wait_for(lambda: not duel(arena)["eyes"], "and back", 5)
        t.screenshot("kitpvp-duel-rim-fight")
        # thrown straight up a mace fighter stays in the pit
        arena.run(f"effect give {FIGHTER} minecraft:levitation 5 40 true")
        fighters[FIGHTER].walk("w", 4000)
        q = arena.player(FIGHTER)
        assert ((q["x"] - x - 0.5) ** 2 + (q["z"] - z - 0.5) ** 2) ** 0.5 < 10 and y < q["y"] < y + 25, f"out of the pit: {q}"
        t.page.keyboard.press("9")
        t.page.wait_for_timeout(200)
        t.use()                                                           # the door
        wait_for(lambda: THIRD not in duel(arena)["saved"], "back up", 10)
        t.page.wait_for_timeout(600)
        assert things(arena, THIRD) == had and arena.player(THIRD)["y"] > 0 and THIRD not in duel(arena)["saved"], "one click, one way"
        assert not duel(arena)["boards"], "their own numbers again"
        # still in somebody's eyes when it ends: back in the spawn like everybody, with what they had
        for key in ("9", "1"):
            t.page.keyboard.press(key)
            t.page.wait_for_timeout(300)
            t.use()
            t.page.wait_for_timeout(900)
        assert duel(arena)["eyes"] == {THIRD: FIGHTER}
        for _ in range(2):
            fighters[RIVAL].chat("/spawn")
        over(arena)
        t.page.wait_for_timeout(600)
        assert things(arena, THIRD) == had and arena.player(THIRD)["y"] > 0 and not duel(arena)["eyes"]
        assert arena.run(f"data get entity {THIRD} playerGameType", expect=r"entity data: (\d)")[1] == "2", "adventure again, not a spectator"
        assert said(arena, since, "duel-free", THIRD), "told when the pit is free"
        assert "8" not in arena.inv(THIRD)["slots"], "the eye goes with the duel"
    finally:
        ctx.close()


def join(qol, uid, name, arena):  # noqa: F811
    ctx = qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]})
    ctx.add_cookies([qol.stack.cookie(uid)])
    g = Game(ctx.new_page(), qol.stack.base)
    g.open("/kitpvp/")
    g.wait_until(lambda: g.in_world, f"{name} in the arena", 240000)
    g.page.wait_for_timeout(2500)
    return Driver(g, name, arena)


def fresh(arena, name):  # noqa: F811
    slots = things(arena, name)
    assert list(slots) == ["0"] and slots["0"]["type"] == "compass", f"{name} came back with {slots}"
    assert me(arena, name)["safe"] and me(arena, name)["kit"] == ""


def test_giving_up_and_five_draws_give_everything_back(arena, fighters):  # noqa: F811
    had = {n: stocked(arena, fighters[n], 0) for n in (FIGHTER, RIVAL)}
    begin(arena, fighters, 1)
    fight(arena)
    assert things(arena, FIGHTER) != had[FIGHTER], "down there they have the duel's kit"
    for _ in range(2):
        fighters[FIGHTER].chat("/spawn")
    over(arena)
    assert {n: things(arena, n) for n in had} == had, "after giving up"
    since = arena.mark
    begin(arena, fighters, 1)
    for _ in range(5):                                                    # 3 rounds + 2 extra, both down in the same tick every time
        fight(arena)
        arena.run("execute as @a run damage @s 1000 minecraft:player_attack")
        wait_for(lambda: duel(arena).get("phase") != "FIGHT", "both down", 5)
    over(arena)
    assert events(arena, since, "result")[-1]["winner"] == ""
    assert {n: things(arena, n) for n in had} == had, "after both went down together five times"


def test_leaving_in_the_middle(qol, arena, fighters):  # noqa: F811
    had = stocked(arena, fighters[FIGHTER], 0)
    begin(arena, fighters)
    fight(arena)
    had_deaths = me(arena, RIVAL)["deaths"]
    since = arena.mark
    arena.run(f"damage {RIVAL} 3 minecraft:player_attack by {FIGHTER}")
    fighters[RIVAL].page.close()
    wait_for(lambda: events(arena, since, "result"), "the result", 20)
    r = events(arena, since, "result")[-1]
    assert r["winner"] == FIGHTER and r["left"] and not r["counts"], "3 of 20 health gone is not a fight yet"
    over(arena)
    fighters[RIVAL] = join(qol, *KITPVP_PLAYERS[1], arena)                # (before the checks: the next tests need them)
    assert arena.player(FIGHTER)["y"] > 0 and things(arena, FIGHTER) == had, "the one who stayed has everything back"
    assert not any(e["event"] == "death" for e in arena.logs("SMPKITPVP", since)), "a duel left is not a death in the arena"
    assert me(arena, RIVAL)["deaths"] == had_deaths
    fresh(arena, RIVAL)


@pytest.mark.parametrize("how", ["stop", "kill -9"])
def test_the_server_goes_in_the_middle(qol, arena, fighters, how):  # noqa: F811
    """In a round: nobody keeps anything of the duel's kit or gets their own twice, nobody wakes up in the pit, and the pit is there again."""
    for d in fighters.values():
        stocked(arena, d, 0)
    begin(arena, fighters, 1)
    fight(arena)
    since = arena.mark
    arena.run("save-all")                                                 # the worst moment: players saved down there
    time.sleep(1)
    assert duel(arena)["phase"] == "FIGHT", "really in the middle"
    proc = qol.stack.procs["kitpvp"]
    if how == "stop":
        proc.stop("stop")
        assert events(arena, since, "end") and not events(arena, since, "result"), "a stop gives everything back and nobody wins"
    else:
        os.kill(proc.p.pid, 9)
        proc.p.wait(30)
    for d in fighters.values():                                           # (only now: closing them first would have ended the duel)
        d.page.close()
    qol.stack.start_kitpvp()
    arena.proc = qol.stack.procs["kitpvp"]
    assert not duel(arena)["running"] and duel(arena)["pit"]
    for uid, name in KITPVP_PLAYERS:
        fighters[name] = join(qol, uid, name, arena)
        fresh(arena, name)
    give_kit(arena, fighters[RIVAL], 0)
    assert not any(v["type"] == "shield" or v.get("damage") for v in things(arena, RIVAL).values()), "a new kit is a new kit"
    begin(arena, fighters)                                                # and it all works again
    for _ in range(2):
        fighters[FIGHTER].chat("/spawn")
    over(arena)
