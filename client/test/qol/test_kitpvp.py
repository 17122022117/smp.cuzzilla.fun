"""KitPvP arena (docs/KITPVP-PLAN.md): the owner's map on its OWN server, reached from the site's /kitpvp/ page.

The stack runs a third Paper (the arena) behind the same gateway + Velocity when the gitignored fixture exists (the
owner's map converted once like ./ops.sh kitpvp-install does: client/test/stack/fixtures/kitpvp). Two real browser
fighters. Kills go through vanilla `/damage ... by <player>` from the console (a real EntityDamageByEntity hit), plus
one real melee swing.
"""
import time

import pytest

from conftest import Game
from qol_fixtures import GUI_SCALE, KITPVP_FIXTURE, KITPVP_PLAYERS, VIEW, Driver

pytestmark = pytest.mark.skipif(not KITPVP_FIXTURE.is_dir(), reason="no KitPvP fixture (the owner's map, not in the repo)")
FIGHTER, RIVAL = KITPVP_PLAYERS[0][1], KITPVP_PLAYERS[1][1]
WORLD = "kitpvp"


def wait_for(cond, what, timeout=15):
    deadline = time.time() + timeout
    while not cond():
        assert time.time() < deadline, what
        time.sleep(0.3)


@pytest.fixture(scope="module")
def arena(qol):
    return qol.stack.kitpvp


@pytest.fixture(scope="module")
def fighters(qol, arena):
    """Two real browsers on /kitpvp/ (the same client files as /game/; the page guard connects to /connect/kitpvp)."""
    out, ctxs = {}, []
    for uid, name in KITPVP_PLAYERS:
        ctx = qol.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]})
        ctx.add_cookies([qol.stack.cookie(uid)])
        g = Game(ctx.new_page(), qol.stack.base)
        g.open("/kitpvp/")
        g.wait_until(lambda: g.in_world, f"{name} in the arena", 240000)
        g.page.wait_for_timeout(2500)
        out[name] = Driver(g, name, arena)
        ctxs.append(ctx)
    yield out
    for c in ctxs:
        c.close()


def state(arena):
    return arena.test("state", "kitpvp")


def me(arena, name):
    return state(arena)["players"][name]


def spawn(arena):
    x, y, z = (float(v) for v in state(arena)["spawn"].split())
    return x, y, z


def outside(arena, dx=0.0):
    """A spot in the arena well outside the safe zone (on the ground: the y of the spawn floor works on this map)."""
    x, y, z = spawn(arena)
    return x + state(arena)["radius"] + 12 + dx, y, z


def put(arena, name, at, face=None):
    x, y, z = at
    arena.run(f"tp {name} {x} {y} {z}" + (f" facing {face[0]} {face[1] + 1.6} {face[2]}" if face else ""))
    time.sleep(0.6)


def kill(arena, victim, by):
    """A killing hit from `by` (vanilla /damage with a source entity = a real player hit for the plugin)."""
    arena.run(f"damage {victim} 1000 minecraft:player_attack by {by}")
    wait_for(lambda: not arena.player(victim)["dead"], f"{victim} respawned (immediate respawn)", 10)
    time.sleep(0.5)


def give_kit(arena, d, slot=0):
    """Right-click the compass, click a kit in the menu (real client input)."""
    d.page.keyboard.press("1")
    d.open_screen(d.use)
    d.click(Driver.container_slot_xy(1, slot))
    wait_for(lambda: me(arena, d.name)["kit"] != "", f"{d.name} got a kit", 10)
    d.page.wait_for_timeout(400)


def test_the_page_lands_on_the_arena_not_the_smp(qol, arena, fighters):
    assert fighters[FIGHTER].g.js("() => window.__minecraftWebServer").endswith("/connect/kitpvp")
    m = arena.run("list", expect=r"There are (\d+) of a max")
    assert int(m.group(1)) == 2
    s = state(arena)
    assert s["installed"] and not s["autosave"], "frozen map"
    assert 170 < s["border"] < 200, "world border around the 173-block arena"
    assert set(s["kits"]) >= {"warrior", "archer", "tank", "axe", "mace", "spear"}
    p = arena.player(FIGHTER)
    assert p["gamemode"] == "ADVENTURE" and p["world"] == WORLD
    fighters[FIGHTER].screenshot("kitpvp-spawn")


def test_spawn_gives_the_compass_and_a_kit_is_needed_to_leave(arena, fighters):
    d = fighters[FIGHTER]
    inv = arena.inv(FIGHTER)
    assert inv["slots"]["0"]["type"] == "compass" and len(inv["slots"]) == 1
    assert me(arena, FIGHTER)["safe"]
    x, y, z = spawn(arena)
    edge = state(arena)["radius"] - 1.5
    put(arena, FIGHTER, (x + edge, y, z), face=(x + edge + 10, y, z))
    d.walk("w", 1500)
    assert me(arena, FIGHTER)["safe"], "walked out without a kit"


def test_the_kit_menu_gives_the_kit(arena, fighters):
    d = fighters[FIGHTER]
    put(arena, FIGHTER, spawn(arena))
    since = arena.mark
    give_kit(arena, d, 0)                                 # warrior
    assert me(arena, FIGHTER)["kit"] == "warrior"
    types = {v["type"] for v in arena.inv(FIGHTER)["slots"].values()}
    assert {"iron_sword", "golden_apple", "iron_chestplate"} <= types and "compass" not in types
    assert any(m["key"] == "kitpvp-kit" for m in arena.logs("SMPMSG", since))
    d.use()                                              # the menu doesn't reopen: the kit is locked in
    assert arena.player(FIGHTER)["open"] != "CHEST"
    give_kit(arena, fighters[RIVAL], 0)


def test_no_fighting_in_the_safe_zone(arena, fighters):
    x, y, z = spawn(arena)
    put(arena, FIGHTER, (x, y, z))
    put(arena, RIVAL, (x + 1, y, z))
    before = arena.player(RIVAL)["health"]
    arena.run(f"damage {RIVAL} 6 minecraft:player_attack by {FIGHTER}")
    time.sleep(0.5)
    assert arena.player(RIVAL)["health"] == before


def test_a_real_hit_then_a_kill_counts(arena, fighters):
    d = fighters[FIGHTER]
    ox, oy, oz = outside(arena)
    put(arena, RIVAL, (ox + 2, oy, oz))
    d.aim(int(ox) - 0, int(oy), int(oz), at=(int(ox) + 2, int(oy), int(oz)), stand_y=oy, dy=1.0)
    before = arena.player(RIVAL)["health"]
    d.attack_hold(200)
    wait_for(lambda: arena.player(RIVAL)["health"] < before, "the swing hurt the rival", 5)
    since = arena.mark
    kill(arena, RIVAL, FIGHTER)
    f, r = me(arena, FIGHTER), me(arena, RIVAL)
    assert f["kills"] == 1 and f["streak"] == 1 and r["deaths"] == 1 and r["kit"] == ""
    assert arena.inv(RIVAL)["slots"]["0"]["type"] == "compass", "back at spawn with the compass"
    assert me(arena, RIVAL)["safe"]
    assert any(m["key"] == "kitpvp-kill" and m["to"] == FIGHTER for m in arena.logs("SMPMSG", since))


def test_streak_rewards_and_the_bounty(arena, fighters):
    since = arena.mark
    for _ in range(4):                                   # 1 already → 5
        put(arena, RIVAL, outside(arena, 3))
        kill(arena, RIVAL, FIGHTER)
    f = me(arena, FIGHTER)
    assert f["streak"] == 5 and f["wanted"] and f["glowing"]
    msgs = arena.logs("SMPMSG", since)
    keys = [m["key"] for m in msgs]
    assert "kitpvp-streak" in keys and "kitpvp-bounty-up" in keys and "kitpvp-reward" in keys
    types = [v["type"] for v in arena.inv(FIGHTER)["slots"].values()]
    assert types.count("golden_apple") >= 1
    # the rival ends it and claims the bounty
    give_kit(arena, fighters[RIVAL], 1)                  # archer
    put(arena, FIGHTER, outside(arena))
    put(arena, RIVAL, outside(arena, 2))
    since = arena.mark
    kill(arena, FIGHTER, RIVAL)
    f, r = me(arena, FIGHTER), me(arena, RIVAL)
    assert f["streak"] == 0 and not f["wanted"] and not f["glowing"] and f["best"] == 5
    assert r["bounties"] == 1 and r["kills"] == 1
    claimed = [m for m in arena.logs("SMPMSG", since) if m["key"] == "kitpvp-bounty-claimed"]
    assert claimed and f"{FIGHTER}'s 5 kill streak" in claimed[0]["plain"]


def test_falling_after_a_hit_is_the_hitters_kill(arena, fighters):
    give_kit(arena, fighters[FIGHTER], 2)                # tank
    put(arena, FIGHTER, outside(arena))
    put(arena, RIVAL, outside(arena, 2))
    arena.run(f"damage {FIGHTER} 1 minecraft:player_attack by {RIVAL}")
    kills = me(arena, RIVAL)["kills"]
    arena.run(f"damage {FIGHTER} 1000 minecraft:fall")
    wait_for(lambda: not arena.player(FIGHTER)["dead"], "respawned", 10)
    assert me(arena, RIVAL)["kills"] == kills + 1


def test_smp_commands_are_gone_and_spawn_resets_the_kit(arena, fighters):
    d = fighters[RIVAL]
    since = arena.mark
    d.chat("/warp")
    assert any(m["key"] == "kitpvp-not-here" for m in arena.logs("SMPMSG", since))
    assert me(arena, RIVAL)["kit"] == "archer"
    put(arena, RIVAL, outside(arena))
    d.chat("/spawn")
    wait_for(lambda: me(arena, RIVAL)["kit"] == "", "/spawn reset the kit", 10)
    assert me(arena, RIVAL)["safe"]


def test_the_map_is_void_outside_and_frozen(arena, fighters):
    assert not arena.block(-943, 3, -99, world=WORLD)["type"].endswith("air"), "the arena's floor"
    for x, z in ((-1300, -90), (-600, -90), (-940, 300)):
        for y in (-60, 0, 3, 40):
            assert arena.block(x, y, z, world=WORLD)["type"] == "air", f"{x} {y} {z} generated"
    assert not state(arena)["autosave"]


def test_stats_reach_the_page(qol, arena, fighters):
    import json
    snap = json.loads(arena.test("state", "stats-export", "now")["json"])
    assert snap["server"] == "kitpvp"
    rows = {p["name"]: p for p in snap["players"]}
    assert rows[FIGHTER]["kills"] >= 5 and rows[FIGHTER]["bestStreak"] == 5 and rows[RIVAL]["bounties"] == 1
    page = fighters[FIGHTER].g.page.context.new_page()
    deadline = time.time() + 120                          # the export posts every minute
    while True:
        page.goto(qol.stack.base + "/stats?s=kitpvp")
        if FIGHTER in page.content():
            break
        assert time.time() < deadline, "kitpvp numbers never reached /stats"
        time.sleep(5)
    assert "best streak" in page.content()
    page.close()


def test_logging_out_mid_fight_is_a_death(arena, fighters):
    if not me(arena, FIGHTER)["kit"]:
        put(arena, FIGHTER, spawn(arena))
        give_kit(arena, fighters[FIGHTER], 0)
    if not me(arena, RIVAL)["kit"]:
        put(arena, RIVAL, spawn(arena))
        give_kit(arena, fighters[RIVAL], 0)
    put(arena, FIGHTER, outside(arena))
    put(arena, RIVAL, outside(arena, 2))
    deaths, kills = me(arena, RIVAL)["deaths"], me(arena, FIGHTER)["kills"]
    arena.run(f"damage {RIVAL} 2 minecraft:player_attack by {FIGHTER}")
    since = arena.mark
    fighters[RIVAL].page.close()                          # rage quit
    wait_for(lambda: RIVAL not in state(arena)["players"], "the rival left", 20)
    assert me(arena, FIGHTER)["kills"] == kills + 1
    assert any(m["key"] == "kitpvp-combat-log" for m in arena.logs("SMPMSG", since))
    assert any(e.get("loggedOut") and e["player"] == RIVAL for e in arena.logs("SMPKITPVP", since))
    import json
    rows = {p["name"]: p for p in json.loads(arena.test("state", "stats-export", "now")["json"])["players"]}
    assert rows[RIVAL]["deaths"] == deaths + 1
